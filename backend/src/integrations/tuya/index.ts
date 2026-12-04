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
import { mqTopicUrl, TUYA_MQ_ENDPOINTS, TuyaRealtime, type RealtimeState, type TuyaMqEvent } from './realtime.js';

export const tuyaConfigSchema = z.object({
  accessId: z.string().min(1),
  accessSecret: z.string().min(1),
  region: z.enum(Object.keys(TUYA_REGIONS) as [TuyaRegion, ...TuyaRegion[]]),
  /** Seconds between state polls while instant updates are unavailable. One API call per 100 devices. */
  pollIntervalSeconds: z.number().int().min(10).max(3600).default(60),
  /** Receive changes instantly through Tuya's message service. */
  realtime: z.boolean().default(true),
  /** Which message-service channel the cloud project publishes to. */
  messageEnvironment: z.enum(['production', 'test']).default('production'),
});
export type TuyaConfig = z.infer<typeof tuyaConfigSchema>;

/** While instant updates work, still reconcile at this interval to catch anything missed. */
export const SAFETY_POLL_SECONDS = 900;
/** At most one automatic re-sync per this many ms (devices added/renamed/removed in Smart Life). */
const SYNC_DEBOUNCE_MS = 30_000;

export interface TuyaDeps {
  fetch?: typeof fetch;
  /** Override the message-service WebSocket base URL (tests). */
  mqEndpoint?: string;
  realtimeBackoffMs?: { min: number; max: number };
}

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
  private readonly realtime: TuyaRealtime | null;
  private pollTimer: NodeJS.Timeout | null = null;
  private refreshTimers = new Map<string, NodeJS.Timeout>();
  /** Last raw DP status per device; messages carry only changed DPs, so they are merged into this. */
  private readonly statusCache = new Map<string, TuyaStatus>();
  private lastError: string | null = null;
  private stopped = true;
  private lastSyncRequest = 0;

  constructor(
    private readonly config: TuyaConfig,
    private readonly ctx: IntegrationContext,
    deps: TuyaDeps = {},
  ) {
    this.client = new TuyaClient({
      accessId: config.accessId,
      accessSecret: config.accessSecret,
      region: config.region,
      fetch: deps.fetch,
    });
    this.realtime = config.realtime
      ? new TuyaRealtime({
          url: mqTopicUrl(deps.mqEndpoint ?? TUYA_MQ_ENDPOINTS[config.region], config.accessId, config.messageEnvironment),
          accessId: config.accessId,
          accessSecret: config.accessSecret,
          log: ctx.log,
          onEvent: (e) => this.handleEvent(e),
          onStateChange: (s) => this.onRealtimeState(s),
          minBackoffMs: deps.realtimeBackoffMs?.min,
          maxBackoffMs: deps.realtimeBackoffMs?.max,
        })
      : null;
  }

  async start(): Promise<void> {
    this.stopped = false;
    this.realtime?.start();
    this.schedulePoll(this.pollIntervalMs());
  }

  async stop(): Promise<void> {
    this.stopped = true;
    this.realtime?.stop();
    if (this.pollTimer) clearTimeout(this.pollTimer);
    this.pollTimer = null;
    for (const t of this.refreshTimers.values()) clearTimeout(t);
    this.refreshTimers.clear();
  }

  async health(): Promise<IntegrationHealth> {
    const details = {
      realtime: this.realtimeState(),
      ...(this.realtime?.lastError && this.realtime.state !== 'connected' ? { realtimeError: this.realtime.lastError } : {}),
      lastMessageAt: this.realtime?.lastMessageAt?.toISOString() ?? null,
      pollIntervalSeconds: this.pollIntervalMs() / 1000,
    };
    return this.lastError ? { ok: false, message: this.lastError, details } : { ok: true, details };
  }

  realtimeState(): RealtimeState {
    return this.realtime?.state ?? 'disabled';
  }

  /** Poll slowly while instant updates are flowing; normally otherwise. */
  pollIntervalMs(): number {
    const base = this.config.pollIntervalSeconds;
    return (this.realtime?.state === 'connected' ? Math.max(base, SAFETY_POLL_SECONDS) : base) * 1000;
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
    this.statusCache.set(device.externalId, {
      ...status,
      ...Object.fromEntries(commands.map((c) => [c.code, c.value])),
    });
    // With instant updates the device's own report confirms the change; otherwise read it back.
    if (this.realtime?.state !== 'connected') this.scheduleRefresh(device.externalId);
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
      if (unknown) this.requestSync(true);
      this.lastError = null;
    } catch (err) {
      this.lastError = err instanceof Error ? err.message : String(err);
      this.ctx.log.warn({ err }, 'Tuya: poll failed');
    }
  }

  /* ---------------------------- instant updates ---------------------------- */

  /** Apply one message-service event. Public for tests. */
  async handleEvent(event: TuyaMqEvent): Promise<void> {
    switch (event.kind) {
      case 'status': {
        const meta = (await this.ctx.getDeviceMeta(event.devId)) as TuyaMeta | undefined;
        if (!meta) {
          this.requestSync();
          return;
        }
        const base = this.statusCache.get(event.devId) ?? (await this.fetchStatus(event.devId));
        const status = { ...base, ...statusMap(event.status) };
        this.statusCache.set(event.devId, status);
        // A device that reports is online.
        await this.ctx.reportState(event.devId, { capabilities: toCapabilities(meta, status), online: true });
        return;
      }
      case 'online':
        await this.ctx.reportState(event.devId, { online: event.online });
        return;
      case 'devicesChanged':
        this.requestSync();
        return;
      case 'ignored':
        return;
    }
  }

  private onRealtimeState(state: RealtimeState): void {
    if (this.stopped) return;
    if (state === 'connected') {
      // Catch up on anything that changed while disconnected, then poll slowly.
      void this.pollOnce();
      this.schedulePoll(this.pollIntervalMs());
    } else if (state === 'disconnected') {
      // Fall back to normal polling right away rather than after the long safety interval.
      this.schedulePoll(this.pollIntervalMs());
    }
  }

  /* ------------------------------ internals ------------------------------ */

  private requestSync(force = false): void {
    const now = Date.now();
    if (!force && now - this.lastSyncRequest < SYNC_DEBOUNCE_MS) return;
    this.lastSyncRequest = now;
    this.ctx.requestSync();
  }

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

  /** (Re)schedule the next poll; replaces any pending one. */
  private schedulePoll(delayMs: number): void {
    if (this.pollTimer) clearTimeout(this.pollTimer);
    this.pollTimer = null;
    if (this.stopped) return;
    this.pollTimer = setTimeout(async () => {
      this.pollTimer = null;
      await this.pollOnce();
      if (!this.pollTimer) this.schedulePoll(this.pollIntervalMs());
    }, delayMs);
  }
}

/** `deps` is injectable so tests can run against a fake Tuya cloud and message service. */
export const createTuyaDefinition = (deps: TuyaDeps = {}): IntegrationDefinition<TuyaConfig> => ({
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
      realtime: {
        type: 'boolean',
        title: 'Instant updates (needs Message Service enabled in the Tuya project)',
        default: true,
      },
      pollIntervalSeconds: {
        type: 'integer',
        title: 'Refresh interval when instant updates are off or unavailable (seconds)',
        minimum: 10,
        maximum: 3600,
        default: 60,
      },
      messageEnvironment: {
        type: 'string',
        title: 'Message Service environment',
        enum: ['production', 'test'],
        default: 'production',
      },
    },
  },
  create: (config, ctx) => new TuyaIntegration(config, ctx, deps),
});

export const tuyaDefinition = createTuyaDefinition();
