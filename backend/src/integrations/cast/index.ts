import { z } from 'zod';
import type { BridgeChannel, ChannelEvent } from '../../bridge/hub.js';
import { BRIDGE_TOKEN_PATTERN } from '../../bridge/hub.js';
import type { BridgeDevice } from '../../bridge/protocol.js';
import type { Capability, Command } from '../../core/model.js';
import type { DeviceRef, DiscoveredDevice, Integration, IntegrationContext, IntegrationDefinition, IntegrationHealth } from '../types.js';

export const castConfigSchema = z.object({
  bridgeToken: z.string().trim().regex(BRIDGE_TOKEN_PATTERN, 'Paste the whole token from the bridge’s log'),
});
export type CastConfig = z.infer<typeof castConfigSchema>;

/** How long connecting waits for the bridge to show up. */
const CONNECT_WAIT_MS = 8_000;
/** An announcement waits for the speech to finish (and the volume to go back). */
const ANNOUNCE_TIMEOUT_MS = 90_000;

export function toCapabilities(d: BridgeDevice): Capability[] {
  return [
    { type: 'Volume', state: d.volume ?? { level: 0, muted: false } },
    { type: 'Media', state: d.media ?? { status: 'idle' } },
  ];
}

export function toDiscovered(d: BridgeDevice): DiscoveredDevice {
  return {
    externalId: d.id,
    name: d.name,
    kind: 'speaker',
    online: d.online,
    capabilities: toCapabilities(d),
    meta: { model: d.model ?? null, group: d.group },
  };
}

export class CastIntegration implements Integration {
  private readonly channel: BridgeChannel;
  private detach: (() => void) | null = null;
  private known = new Set<string>();

  constructor(
    config: CastConfig,
    private readonly ctx: IntegrationContext,
    private readonly connectWaitMs = CONNECT_WAIT_MS,
  ) {
    this.channel = ctx.bridges.channel(config.bridgeToken);
  }

  async start(): Promise<void> {
    this.detach?.();
    this.detach = this.channel.attach((e) => void this.onEvent(e).catch((err) => this.ctx.log.warn({ err }, 'Cast update failed')));
  }

  async stop(): Promise<void> {
    this.detach?.();
    this.detach = null;
  }

  async discover(): Promise<DiscoveredDevice[]> {
    if (!(await this.channel.waitForConnection(this.connectWaitMs))) {
      throw new Error(
        'No home bridge with this token is connected. Check that it runs on your Raspberry Pi and that its SERVER_URL points here.',
      );
    }
    const devices = this.channel.devices.map(toDiscovered);
    this.known = new Set(devices.map((d) => d.externalId));
    return devices;
  }

  async execute(device: DeviceRef, cmd: Command): Promise<void> {
    if (cmd.capability !== 'Volume' && cmd.capability !== 'Media') throw new Error(`Speakers can't do ${cmd.capability}`);
    await this.channel.request({ type: 'command', deviceId: device.externalId, command: cmd });
  }

  async announce(devices: DeviceRef[], message: string, volume?: number): Promise<void> {
    await this.channel.request(
      { type: 'announce', deviceIds: devices.map((d) => d.externalId), message, ...(volume !== undefined ? { volume } : {}) },
      ANNOUNCE_TIMEOUT_MS,
    );
  }

  async health(): Promise<IntegrationHealth> {
    const c = this.channel;
    return {
      ok: c.connected,
      message: c.connected ? `Bridge “${c.name ?? 'home bridge'}” connected` : 'The home bridge isn’t connected',
      details: {
        bridgeConnected: c.connected,
        bridgeName: c.name,
        bridgeVersion: c.version,
        lastSeenAt: c.lastSeenAt?.toISOString() ?? null,
      },
    };
  }

  private async onEvent(e: ChannelEvent) {
    switch (e.type) {
      case 'devices': {
        const ids = new Set(e.devices.map((d) => d.id));
        const changed = ids.size !== this.known.size || [...ids].some((id) => !this.known.has(id));
        if (changed) this.ctx.requestSync();
        else for (const d of e.devices) await this.report(d);
        break;
      }
      case 'state':
        if (!this.known.has(e.device.id)) this.ctx.requestSync();
        else await this.report(e.device);
        break;
      case 'disconnected':
        // Without the bridge nothing can reach the speakers.
        for (const id of this.known) await this.ctx.reportState(id, { online: false });
        break;
      case 'connected':
        break;
    }
  }

  private report(d: BridgeDevice) {
    return this.ctx.reportState(d.id, { online: d.online, capabilities: toCapabilities(d) });
  }
}

export const createCastDefinition = (opts: { connectWaitMs?: number } = {}): IntegrationDefinition<CastConfig> => ({
  id: 'cast',
  displayName: 'Google Cast speakers',
  description:
    'Nest and other Google Cast speakers, through the SmartHommy home bridge on your home network (e.g. a Raspberry Pi). ' +
    'Start the bridge, then paste the token it prints.',
  configJsonSchema: {
    type: 'object',
    required: ['bridgeToken'],
    properties: {
      bridgeToken: {
        type: 'string',
        title: 'Bridge token',
        description: 'Printed by the bridge when it starts: docker compose logs bridge',
        format: 'password',
        minLength: 32,
      },
    },
  },
  configSchema: castConfigSchema,
  secretFields: ['bridgeToken'],
  create: (config, ctx) => new CastIntegration(config, ctx, opts.connectWaitMs),
});

export const castDefinition = createCastDefinition();
