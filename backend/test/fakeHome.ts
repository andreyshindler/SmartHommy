import { z } from 'zod';
import type { Capability, Command } from '../src/core/model.js';
import type { DiscoveredDevice, Integration, IntegrationContext, IntegrationDefinition } from '../src/integrations/types.js';

/** An in-memory integration for engine tests: a few devices, recorded commands, pushable state. */
export class FakeHome {
  ctx: IntegrationContext | null = null;
  readonly commands: { externalId: string; cmd: Command }[] = [];
  /** Devices whose commands fail. */
  readonly failing = new Set<string>();

  readonly devices: DiscoveredDevice[] = [
    {
      externalId: 'lamp',
      name: 'Floor lamp',
      kind: 'light',
      online: true,
      capabilities: [
        { type: 'OnOff', state: { on: false } },
        { type: 'Brightness', state: { brightness: 50 } },
      ],
    },
    { externalId: 'hall', name: 'Hall light', kind: 'light', online: true, capabilities: [{ type: 'OnOff', state: { on: false } }] },
    { externalId: 'pir', name: 'Hall motion', kind: 'sensor', online: true, capabilities: [{ type: 'Sensor', state: { kind: 'motion', value: false } }] },
    {
      externalId: 'temp',
      name: 'Bedroom sensor',
      kind: 'sensor',
      online: true,
      capabilities: [{ type: 'Sensor', state: { kind: 'temperature', value: 21, unit: '°C' } }],
    },
  ];

  constructor(extra: DiscoveredDevice[] = []) {
    this.devices.push(...extra);
  }

  /** Push a new state, as a real integration would when a device changes. */
  async report(externalId: string, capabilities: Capability[]): Promise<void> {
    await this.ctx!.reportState(externalId, { capabilities });
  }

  readonly definition: IntegrationDefinition<Record<string, never>> = {
    id: 'fake',
    displayName: 'Fake home',
    description: 'Test devices',
    configJsonSchema: { type: 'object', properties: {} },
    configSchema: z.object({}) as unknown as z.ZodType<Record<string, never>>,
    secretFields: [],
    create: (_config, ctx): Integration => {
      this.ctx = ctx;
      return {
        start: async () => {},
        stop: async () => {},
        health: async () => ({ ok: true }),
        discover: async () => this.devices,
        execute: async (device, cmd) => {
          if (this.failing.has(device.externalId)) throw new Error(`${device.externalId} is unreachable`);
          this.commands.push({ externalId: device.externalId, cmd });
        },
      };
    },
  };
}
