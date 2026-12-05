import { z } from 'zod';

/**
 * Canonical device model. Every integration translates its vendor devices into
 * these shapes, so the app never needs to know where a device comes from.
 * Capability names deliberately mirror Google smart-home traits.
 */

export type ThermostatMode = 'heat' | 'cool' | 'auto' | 'off';
export type SensorKind =
  | 'temperature'
  | 'humidity'
  | 'pm25'
  | 'power'
  | 'motion'
  | 'contact'
  | 'battery';

export type Capability =
  | { type: 'OnOff'; state: { on: boolean } }
  | { type: 'Brightness'; state: { brightness: number } } // 0–100
  | { type: 'ColorTemperature'; state: { kelvin: number }; range: { min: number; max: number } }
  | { type: 'ColorRgb'; state: { hex: string } }
  | {
      type: 'Thermostat';
      state: { mode: ThermostatMode; target: number; ambient?: number };
      range: { min: number; max: number; step: number };
      modes: ThermostatMode[];
    }
  | { type: 'OpenClose'; state: { percent: number } } // 0 = closed, 100 = fully open
  | { type: 'Lock'; state: { locked: boolean } }
  | { type: 'Sensor'; state: { kind: SensorKind; value: number | boolean; unit?: string } }
  | { type: 'Volume'; state: { level: number; muted: boolean } } // 0–100
  | { type: 'Media'; state: MediaState };

export type MediaStatus = 'playing' | 'paused' | 'buffering' | 'idle';

/** What a speaker is doing; app, title and artist only while something is loaded. */
export interface MediaState {
  status: MediaStatus;
  app?: string;
  title?: string;
  artist?: string;
}

export type CapabilityType = Capability['type'];

export const DEVICE_KINDS = [
  'light',
  'switch',
  'plug',
  'thermostat',
  'lock',
  'blinds',
  'sensor',
  'camera',
  'speaker',
  'purifier',
  'fan',
  'other',
] as const;
export type DeviceKind = (typeof DEVICE_KINDS)[number];

export interface Device {
  id: string;
  integrationId: string;
  externalId: string;
  name: string;
  roomId: string | null;
  kind: DeviceKind;
  capabilities: Capability[];
  online: boolean;
  favourite: boolean;
  updatedAt: string;
}

export interface Room {
  id: string;
  name: string;
  icon: string | null;
  sortOrder: number;
}

/* ----------------------------- Commands ----------------------------- */

const pct = z.number().min(0).max(100);

export const commandSchema = z.discriminatedUnion('capability', [
  z.object({ capability: z.literal('OnOff'), params: z.object({ on: z.boolean() }) }),
  z.object({ capability: z.literal('Brightness'), params: z.object({ brightness: pct }) }),
  z.object({
    capability: z.literal('ColorTemperature'),
    params: z.object({ kelvin: z.number().int().min(1000).max(10000) }),
  }),
  z.object({
    capability: z.literal('ColorRgb'),
    params: z.object({ hex: z.string().regex(/^#[0-9a-fA-F]{6}$/) }),
  }),
  z.object({
    capability: z.literal('Thermostat'),
    params: z
      .object({
        target: z.number().min(-50).max(100).optional(),
        mode: z.enum(['heat', 'cool', 'auto', 'off']).optional(),
      })
      .refine((p) => p.target !== undefined || p.mode !== undefined, {
        message: 'target or mode is required',
      }),
  }),
  z.object({
    capability: z.literal('OpenClose'),
    params: z
      .object({ percent: pct.optional(), action: z.enum(['open', 'close', 'stop']).optional() })
      .refine((p) => p.percent !== undefined || p.action !== undefined, {
        message: 'percent or action is required',
      }),
  }),
  z.object({ capability: z.literal('Lock'), params: z.object({ locked: z.boolean() }) }),
  z.object({
    capability: z.literal('Volume'),
    params: z
      .object({ level: pct.optional(), muted: z.boolean().optional() })
      .refine((p) => p.level !== undefined || p.muted !== undefined, { message: 'level or muted is required' }),
  }),
  z.object({ capability: z.literal('Media'), params: z.object({ action: z.enum(['play', 'pause', 'stop']) }) }),
]);

export type Command = z.infer<typeof commandSchema>;

export function findCapability<T extends CapabilityType>(
  caps: Capability[],
  type: T,
): Extract<Capability, { type: T }> | undefined {
  return caps.find((c) => c.type === type) as Extract<Capability, { type: T }> | undefined;
}

/**
 * Optimistically apply a command to a capability list, so the UI reflects the
 * change immediately; the integration's next state report confirms or corrects it.
 */
export function applyCommand(caps: Capability[], cmd: Command): Capability[] {
  return caps.map((c): Capability => {
    if (cmd.capability === 'OnOff' && c.type === 'OnOff') return { ...c, state: { on: cmd.params.on } };
    if (cmd.capability === 'Brightness') {
      if (c.type === 'Brightness') return { ...c, state: { brightness: Math.round(cmd.params.brightness) } };
      if (c.type === 'OnOff') return { ...c, state: { on: true } };
    }
    if (cmd.capability === 'ColorTemperature') {
      if (c.type === 'ColorTemperature') return { ...c, state: { kelvin: cmd.params.kelvin } };
      if (c.type === 'OnOff') return { ...c, state: { on: true } };
    }
    if (cmd.capability === 'ColorRgb') {
      if (c.type === 'ColorRgb') return { ...c, state: { hex: cmd.params.hex.toUpperCase() } };
      if (c.type === 'OnOff') return { ...c, state: { on: true } };
    }
    if (cmd.capability === 'Thermostat' && c.type === 'Thermostat') {
      return {
        ...c,
        state: {
          ...c.state,
          ...(cmd.params.mode !== undefined ? { mode: cmd.params.mode } : {}),
          ...(cmd.params.target !== undefined ? { target: cmd.params.target } : {}),
        },
      };
    }
    if (cmd.capability === 'OpenClose' && c.type === 'OpenClose') {
      const p = cmd.params;
      const percent = p.percent ?? (p.action === 'open' ? 100 : p.action === 'close' ? 0 : c.state.percent);
      return { ...c, state: { percent } };
    }
    if (cmd.capability === 'Lock' && c.type === 'Lock') return { ...c, state: { locked: cmd.params.locked } };
    if (cmd.capability === 'Volume' && c.type === 'Volume') {
      return {
        ...c,
        state: {
          level: cmd.params.level !== undefined ? Math.round(cmd.params.level) : c.state.level,
          // Turning the volume up unmutes, as on the speaker itself.
          muted: cmd.params.muted ?? (cmd.params.level !== undefined && cmd.params.level > 0 ? false : c.state.muted),
        },
      };
    }
    if (cmd.capability === 'Media' && c.type === 'Media') {
      const a = cmd.params.action;
      if (a === 'stop') return { ...c, state: { status: 'idle' } };
      if (c.state.status === 'idle') return c; // nothing loaded to play or pause
      return { ...c, state: { ...c.state, status: a === 'play' ? 'playing' : 'paused' } };
    }
    return c;
  });
}
