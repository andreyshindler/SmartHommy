import { z } from 'zod';
import type { Command } from '../../core/model.js';
import type {
  DeviceRef,
  DiscoveredDevice,
  Integration,
  IntegrationContext,
  IntegrationDefinition,
  IntegrationHealth,
} from '../types.js';
import { TUYA_REGIONS, TuyaClient, type TuyaRegion } from './client.js';
import {
  buildMeta,
  deviceKind,
  toCapabilities,
  toTuyaCommands,
  type TuyaMeta,
  type TuyaSpecResponse,
  type TuyaStatus,
} from './mapping.js';

export const tuyaConfigSchema = z.object({
  accessId: z.string().min(1),
  accessSecret: z.string().min(1),
  region: z.enum(Object.keys(TUYA_REGIONS) as [TuyaRegion, ...TuyaRegion[]]),
  /** Seconds between state polls. Each poll costs one API call per 100 devices. */
  pollIntervalSeconds: z.number().int().min(10).max(3600).default(60),
});
export type TuyaConfig = z.infer<typeof tuyaConfigSchema>;

/** Device record as returned by GET /v1.0/iot-01/associated-users/devices. */
interface TuyaDevice {
  id: string;
  name: string;
  category: string;
  product_name?: string;
  online: boolean;
  status?: { code: string; value: unknown }[];
}

interface DeviceListPage {
  devices: TuyaDevice[];
  has_more: boolean;
  last_row_key?: string;
}

function statusMap(list: { code: string; value: unknown }[] | undefined): TuyaStatus {
  return Object.fromEntries((list ?? []).map((s) => [s.code, s.value]));
}

export class TuyaIntegration implements Integration {
  private readonly client: TuyaClient;
  private pollTimer: NodeJS.Timeout | null = null;
  private refreshTimers = new Map<string, NodeJS.Timeout>();
  /** Last raw DP status per device, needed to translate some commands. */
  private readonly statusCache = new Map<string, TuyaStatus>();
  private lastError: string | null = null;
  private stopped = false;

  constructor(
    private readonly config: TuyaConfig,
    private readonly ctx: IntegrationContext,
    fetchFn?: typeof fetch,
  ) {
    this.client = new TuyaClient({
      accessId: config.accessId,
      accessSecret: config.accessSecret,
      region: config.region,
      fetch: fetchFn,
    });
  }

  async start(): Promise<void> {
    this.stopped = false;
    this.schedulePoll(this.config.pollIntervalSeconds * 1000);
  }

  async stop(): Promise<void> {
    this.stopped = true;
    if (this.pollTimer) clearTimeout(this.pollTimer);
    this.pollTimer = null;
    for (const t of this.refreshTimers.values()) clearTimeout(t);
    this.refreshTimers.clear();
  }

  async health(): Promise<IntegrationHealth> {
    return this.lastError ? { ok: false, message: this.lastError } : { ok: true };
  }

  async discover(): Promise<DiscoveredDevice[]> {
    const devices = await this.listDevices();
    const out: DiscoveredDevice[] = [];
    for (const d of devices) {
      let spec: TuyaSpecResponse | null = null;
      try {
        spec = await this.client.request<TuyaSpecResponse>('GET', `/v1.0/iot-03/devices/${d.id}/specification`);
      } catch (err) {
        this.ctx.log.warn({ err, deviceId: d.id }, 'Tuya: could not read device specification, using defaults');
      }
      const meta = buildMeta(d.category, d.product_name, spec);
      const status = statusMap(d.status);
      this.statusCache.set(d.id, status);
      const capabilities = toCapabilities(meta, status);
      out.push({
        externalId: d.id,
        name: d.name,
        kind: deviceKind(meta, capabilities),
        capabilities,
        online: d.online,
        meta,
      });
    }
    this.lastError = null;
    return out;
  }

  async execute(device: DeviceRef, cmd: Command): Promise<void> {
    const meta = device.meta as TuyaMeta;
    const status = this.statusCache.get(device.externalId) ?? (await this.fetchStatus(device.externalId));
    const commands = toTuyaCommands(meta, status, cmd);
    if (commands.length === 0) return;
    await this.client.request('POST', `/v1.0/iot-03/devices/${device.externalId}/commands`, undefined, { commands });
    // Optimistically update the cache, then confirm the real state shortly after.
    this.statusCache.set(device.externalId, {
      ...status,
      ...Object.fromEntries(commands.map((c) => [c.code, c.value])),
    });
    this.scheduleRefresh(device.externalId);
  }

  /* ------------------------------ internals ------------------------------ */

  private async listDevices(): Promise<TuyaDevice[]> {
    const all: TuyaDevice[] = [];
    let lastRowKey: string | undefined;
    for (let page = 0; page < 50; page++) {
      const res = await this.client.request<DeviceListPage>('GET', '/v1.0/iot-01/associated-users/devices', {
        size: 100,
        last_row_key: lastRowKey,
      });
      all.push(...(res.devices ?? []));
      if (!res.has_more || !res.last_row_key) break;
      lastRowKey = res.last_row_key;
    }
    return all;
  }

  private async fetchStatus(deviceId: string): Promise<TuyaStatus> {
    const list = await this.client.request<{ code: string; value: unknown }[]>(
      'GET',
      `/v1.0/iot-03/devices/${deviceId}/status`,
    );
    const status = statusMap(list);
    this.statusCache.set(deviceId, status);
    return status;
  }

  private scheduleRefresh(deviceId: string, delayMs = 2000): void {
    const existing = this.refreshTimers.get(deviceId);
    if (existing) clearTimeout(existing);
    this.refreshTimers.set(
      deviceId,
      setTimeout(async () => {
        this.refreshTimers.delete(deviceId);
        if (this.stopped) return;
        try {
          const meta = (await this.ctx.getDeviceMeta(deviceId)) as TuyaMeta | undefined;
          if (!meta) return;
          const status = await this.fetchStatus(deviceId);
          await this.ctx.reportState(deviceId, { capabilities: toCapabilities(meta, status) });
        } catch (err) {
          this.ctx.log.warn({ err, deviceId }, 'Tuya: refresh after command failed');
        }
      }, delayMs),
    );
  }

  private schedulePoll(delayMs: number): void {
    if (this.stopped) return;
    this.pollTimer = setTimeout(async () => {
      await this.pollOnce();
      this.schedulePoll(this.config.pollIntervalSeconds * 1000);
    }, delayMs);
  }

  /** One polling round: list devices (status included) and report changes. */
  async pollOnce(): Promise<void> {
    try {
      const devices = await this.listDevices();
      let unknown = false;
      for (const d of devices) {
        const meta = (await this.ctx.getDeviceMeta(d.id)) as TuyaMeta | undefined;
        if (!meta) {
          unknown = true;
          continue;
        }
        const status = statusMap(d.status);
        this.statusCache.set(d.id, status);
        await this.ctx.reportState(d.id, { capabilities: toCapabilities(meta, status), online: d.online });
      }
      if (unknown) this.ctx.requestSync();
      this.lastError = null;
    } catch (err) {
      this.lastError = err instanceof Error ? err.message : String(err);
      this.ctx.log.warn({ err }, 'Tuya: poll failed');
    }
  }
}

/** `fetchFn` is injectable so tests can run against a fake Tuya cloud. */
export const createTuyaDefinition = (fetchFn?: typeof fetch): IntegrationDefinition<TuyaConfig> => ({
  id: 'tuya',
  displayName: 'Tuya Cloud',
  description: 'Tuya / Smart Life devices through a Tuya IoT Platform cloud project.',
  configSchema: tuyaConfigSchema as unknown as z.ZodType<TuyaConfig>,
  secretFields: ['accessSecret'],
  configJsonSchema: {
    type: 'object',
    required: ['accessId', 'accessSecret', 'region'],
    properties: {
      accessId: { type: 'string', title: 'Access ID / Client ID' },
      accessSecret: { type: 'string', title: 'Access Secret / Client Secret', format: 'password' },
      region: {
        type: 'string',
        title: 'Data center',
        enum: Object.keys(TUYA_REGIONS),
        default: 'eu',
      },
      pollIntervalSeconds: {
        type: 'integer',
        title: 'Refresh interval (seconds)',
        minimum: 10,
        maximum: 3600,
        default: 60,
      },
    },
  },
  create: (config, ctx) => new TuyaIntegration(config, ctx, fetchFn),
});

export const tuyaDefinition = createTuyaDefinition();
