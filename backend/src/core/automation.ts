import { z } from 'zod';
import { commandSchema, type Device } from './model.js';

/**
 * Scenes and automations, stored as JSON. Device references are SmartHommy
 * device ids, so they survive renames and work across integrations.
 */

const hm = z.string().regex(/^([01]\d|2[0-3]):[0-5]\d$/, 'time must be HH:MM');
/** 0 = Sunday … 6 = Saturday; empty or missing = every day. */
const days = z.array(z.number().int().min(0).max(6)).max(7);

/** What can be read from a device and compared. Sensor kinds read that sensor. */
export const ATTRIBUTES = [
  'on',
  'brightness',
  'kelvin',
  'position',
  'locked',
  'mode',
  'target',
  'ambient',
  'online',
  'temperature',
  'humidity',
  'pm25',
  'power',
  'motion',
  'contact',
  'battery',
] as const;
export type Attribute = (typeof ATTRIBUTES)[number];

const stateMatch = {
  deviceId: z.string().uuid(),
  attribute: z.enum(ATTRIBUTES),
  op: z.enum(['eq', 'ne', 'gt', 'lt']),
  value: z.union([z.number(), z.boolean(), z.string().max(40)]),
};

export const triggerSchema = z.discriminatedUnion('type', [
  z.object({ type: z.literal('time'), at: hm, days: days.optional() }),
  z.object({
    type: z.literal('sun'),
    event: z.enum(['sunrise', 'sunset']),
    offsetMinutes: z.number().int().min(-240).max(240).default(0),
    days: days.optional(),
  }),
  z.object({
    type: z.literal('device'),
    ...stateMatch,
    /** Only fire once the state has held this long ("no motion for 10 minutes"). */
    forMinutes: z.number().int().min(0).max(1440).default(0),
  }),
  /** The first person gets home (arrive) or the last one leaves (leave), from the phones' geofences. */
  z.object({ type: z.literal('presence'), event: z.enum(['arrive', 'leave']) }),
]);

export const conditionSchema = z.discriminatedUnion('type', [
  z.object({ type: z.literal('state'), ...stateMatch }),
  /** Between two times; wraps past midnight when after > before (22:00–06:00). */
  z.object({ type: z.literal('time'), after: hm, before: hm }),
  z.object({ type: z.literal('days'), days: days.min(1) }),
  z.object({ type: z.literal('sun'), is: z.enum(['up', 'down']) }),
  /** Someone is home, or nobody is. Never holds while no phone reports. */
  z.object({ type: z.literal('presence'), is: z.enum(['home', 'away']) }),
]);

export const deviceActionSchema = z.object({ deviceId: z.string().uuid(), command: commandSchema });

export const actionSchema = z.discriminatedUnion('type', [
  z.object({ type: z.literal('device'), deviceId: z.string().uuid(), command: commandSchema }),
  z.object({ type: z.literal('scene'), sceneId: z.string().uuid() }),
  z.object({ type: z.literal('delay'), seconds: z.number().int().min(1).max(3600) }),
  /** A push notification to every phone with the app. The title defaults to the automation's name. */
  z.object({ type: z.literal('notify'), title: z.string().trim().max(60).optional(), message: z.string().trim().min(1).max(240) }),
  /** Speaks the message on speakers (through the home bridge), at this volume if given. */
  z.object({
    type: z.literal('announce'),
    deviceIds: z.array(z.string().uuid()).min(1).max(20),
    message: z.string().trim().min(1).max(300),
    volume: z.number().int().min(0).max(100).optional(),
  }),
]);

export const sceneInputSchema = z.object({
  name: z.string().trim().min(1).max(60),
  icon: z.string().max(40).nullable().optional(),
  actions: z.array(deviceActionSchema).min(1).max(50),
  sortOrder: z.number().int().optional(),
});

export const automationInputSchema = z.object({
  name: z.string().trim().min(1).max(80),
  enabled: z.boolean().default(true),
  trigger: triggerSchema,
  conditions: z.array(conditionSchema).max(10).default([]),
  actions: z.array(actionSchema).min(1).max(30),
});

export type Trigger = z.infer<typeof triggerSchema>;
export type Condition = z.infer<typeof conditionSchema>;
export type Action = z.infer<typeof actionSchema>;
export type DeviceAction = z.infer<typeof deviceActionSchema>;
export type StateMatch = Pick<Extract<Condition, { type: 'state' }>, 'deviceId' | 'attribute' | 'op' | 'value'>;

export interface Scene {
  id: string;
  name: string;
  icon: string | null;
  actions: DeviceAction[];
  sortOrder: number;
}

export interface Automation {
  id: string;
  name: string;
  enabled: boolean;
  trigger: Trigger;
  conditions: Condition[];
  actions: Action[];
  lastRunAt: string | null;
  lastStatus: 'ok' | 'error' | null;
  lastError: string | null;
}

/** Current value of an attribute, or undefined if the device doesn't have it. */
export function readAttribute(device: Device, attribute: Attribute): number | boolean | string | undefined {
  if (attribute === 'online') return device.online;
  for (const c of device.capabilities) {
    switch (attribute) {
      case 'on':
        if (c.type === 'OnOff') return c.state.on;
        break;
      case 'brightness':
        if (c.type === 'Brightness') return c.state.brightness;
        break;
      case 'kelvin':
        if (c.type === 'ColorTemperature') return c.state.kelvin;
        break;
      case 'position':
        if (c.type === 'OpenClose') return c.state.percent;
        break;
      case 'locked':
        if (c.type === 'Lock') return c.state.locked;
        break;
      case 'mode':
        if (c.type === 'Thermostat') return c.state.mode;
        break;
      case 'target':
        if (c.type === 'Thermostat') return c.state.target;
        break;
      case 'ambient':
        if (c.type === 'Thermostat') return c.state.ambient;
        break;
      default:
        if (c.type === 'Sensor' && c.state.kind === attribute) return c.state.value;
    }
  }
  // A thermostat's room reading counts as its temperature.
  if (attribute === 'temperature') return readAttribute(device, 'ambient');
  return undefined;
}

export function matches(device: Device | undefined, m: StateMatch): boolean {
  if (!device || device.id !== m.deviceId) return false;
  const actual = readAttribute(device, m.attribute);
  if (actual === undefined) return false;
  switch (m.op) {
    case 'eq':
      return actual === m.value;
    case 'ne':
      return actual !== m.value;
    case 'gt':
      return typeof actual === 'number' && typeof m.value === 'number' && actual > m.value;
    case 'lt':
      return typeof actual === 'number' && typeof m.value === 'number' && actual < m.value;
  }
}

/** Device ids an automation or scene refers to. */
export function referencedDevices(items: { trigger?: Trigger; conditions?: Condition[]; actions: (Action | DeviceAction)[] }): string[] {
  const ids = new Set<string>();
  if (items.trigger?.type === 'device') ids.add(items.trigger.deviceId);
  for (const c of items.conditions ?? []) if (c.type === 'state') ids.add(c.deviceId);
  for (const a of items.actions) {
    if ('deviceId' in a) ids.add(a.deviceId);
    if ('deviceIds' in a) for (const id of a.deviceIds) ids.add(id);
  }
  return [...ids];
}
