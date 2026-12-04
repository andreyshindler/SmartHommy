import { hexToHsv, hsvToHex } from '../../core/color.js';
import type { Capability, Command, DeviceKind, SensorKind, ThermostatMode } from '../../core/model.js';

/**
 * Translates Tuya "data points" (DPs: code + value) into SmartHommy capabilities
 * and back. Mapping is driven by the DP codes a device exposes (from its
 * specification), not only by category, so unusual devices still work.
 */

export interface DpSpec {
  type: string; // Boolean | Integer | Enum | Json | String | Bitmap
  min?: number;
  max?: number;
  scale?: number;
  step?: number;
  unit?: string;
  range?: string[];
}

export interface TuyaMeta {
  [key: string]: unknown;
  category: string;
  productName?: string;
  dps: Record<string, DpSpec>;
  /** DP codes the device accepts commands for; null = unknown (spec unavailable), assume all. */
  writable: string[] | null;
}

export type TuyaStatus = Record<string, unknown>;
export interface TuyaCommand {
  code: string;
  value: unknown;
}

export interface TuyaSpecResponse {
  category?: string;
  functions?: { code: string; type: string; values?: string }[];
  status?: { code: string; type: string; values?: string }[];
}

/* ----------------------------- Categories ----------------------------- */

const CATEGORY_KIND: Record<string, DeviceKind> = {};
const assign = (kind: DeviceKind, cats: string[]) => cats.forEach((c) => (CATEGORY_KIND[c] = kind));
assign('light', ['dj', 'dd', 'xdd', 'fwd', 'dc', 'tgq', 'tgkg', 'sxd', 'gyd', 'tyndj']);
assign('plug', ['cz', 'pc']);
assign('switch', ['kg', 'tdq', 'dlq', 'qjdcz']);
assign('blinds', ['cl', 'clkg']);
assign('thermostat', ['wk', 'wkf']);
assign('sensor', ['wsdcg', 'pir', 'mcs', 'ywbj', 'rqbj', 'sj', 'ldcg', 'hps', 'co2bj', 'jqbj', 'pm2.5', 'zd']);
assign('purifier', ['kj']);
assign('fan', ['fs', 'fsd']);
assign('lock', ['ms', 'jtmspro']);
assign('camera', ['sp']);

/* --------------------------- DP code groups --------------------------- */

const SWITCH_CODES = ['switch_led', 'switch', 'switch_1'];
const BRIGHT_CODES = ['bright_value_v2', 'bright_value', 'bright_value_1'];
const TEMP_CODES = ['temp_value_v2', 'temp_value'];
const COLOUR_CODES = ['colour_data_v2', 'colour_data'];

/** Used when a device's specification could not be fetched. */
const DEFAULT_SPECS: Record<string, DpSpec> = {
  bright_value_v2: { type: 'Integer', min: 10, max: 1000, scale: 0, step: 1 },
  bright_value: { type: 'Integer', min: 25, max: 255, scale: 0, step: 1 },
  bright_value_1: { type: 'Integer', min: 10, max: 1000, scale: 0, step: 1 },
  temp_value_v2: { type: 'Integer', min: 0, max: 1000, scale: 0, step: 1 },
  temp_value: { type: 'Integer', min: 0, max: 255, scale: 0, step: 1 },
  percent_control: { type: 'Integer', min: 0, max: 100, scale: 0, step: 1 },
  percent_state: { type: 'Integer', min: 0, max: 100, scale: 0, step: 1 },
  va_temperature: { type: 'Integer', scale: 1, unit: '°C' },
  va_humidity: { type: 'Integer', scale: 0, unit: '%' },
  humidity_value: { type: 'Integer', scale: 0, unit: '%' },
  cur_power: { type: 'Integer', scale: 1, unit: 'W' },
  temp_set: { type: 'Integer', min: 5, max: 35, scale: 0, step: 1 },
  temp_current: { type: 'Integer', scale: 0, unit: '°C' },
};

/** Tuya does not expose kelvin; this is the usual range for its tunable-white bulbs. */
export const KELVIN_RANGE = { min: 2700, max: 6500 };

/* ------------------------------- Meta -------------------------------- */

function parseSpecValues(type: string, values: string | undefined): DpSpec {
  const spec: DpSpec = { type };
  if (!values) return spec;
  try {
    const v = JSON.parse(values) as Record<string, unknown>;
    if (typeof v.min === 'number') spec.min = v.min;
    if (typeof v.max === 'number') spec.max = v.max;
    if (typeof v.scale === 'number') spec.scale = v.scale;
    if (typeof v.step === 'number') spec.step = v.step;
    if (typeof v.unit === 'string' && v.unit) spec.unit = v.unit;
    if (Array.isArray(v.range)) spec.range = v.range.map(String);
  } catch {
    // Some devices return non-JSON values; keep the type only.
  }
  return spec;
}

export function buildMeta(category: string, productName: string | undefined, spec?: TuyaSpecResponse | null): TuyaMeta {
  const dps: Record<string, DpSpec> = {};
  for (const s of spec?.status ?? []) dps[s.code] = parseSpecValues(s.type, s.values);
  for (const f of spec?.functions ?? []) dps[f.code] = { ...dps[f.code], ...parseSpecValues(f.type, f.values) };
  return {
    category,
    ...(productName ? { productName } : {}),
    dps,
    writable: spec?.functions ? spec.functions.map((f) => f.code) : null,
  };
}

export function deviceKind(meta: TuyaMeta, caps: Capability[]): DeviceKind {
  const byCategory = CATEGORY_KIND[meta.category];
  if (byCategory) return byCategory;
  if (caps.some((c) => c.type === 'Brightness')) return 'light';
  if (caps.some((c) => c.type === 'OnOff')) return 'switch';
  if (caps.some((c) => c.type === 'Sensor')) return 'sensor';
  return 'other';
}

/* ----------------------------- Helpers ------------------------------ */

function specFor(meta: TuyaMeta, code: string): DpSpec {
  return { ...DEFAULT_SPECS[code], ...meta.dps[code] } as DpSpec;
}

function canWrite(meta: TuyaMeta, code: string): boolean {
  return meta.writable === null ? true : meta.writable.includes(code);
}

/** First code from `codes` that the device has (in its spec, or in its current status). */
function pick(meta: TuyaMeta, status: TuyaStatus, codes: string[], writable = false): string | undefined {
  return codes.find((c) => (c in meta.dps || c in status) && (!writable || canWrite(meta, c)));
}

function scaled(meta: TuyaMeta, code: string, raw: unknown): number | undefined {
  if (typeof raw !== 'number') return undefined;
  const scale = specFor(meta, code).scale ?? 0;
  return raw / 10 ** scale;
}

function toPercent(spec: DpSpec, raw: number): number {
  const min = spec.min ?? 0;
  const max = spec.max ?? 100;
  if (max <= min) return 0;
  return Math.round(Math.max(0, Math.min(100, ((raw - min) / (max - min)) * 100)));
}

function fromPercent(spec: DpSpec, percent: number): number {
  const min = spec.min ?? 0;
  const max = spec.max ?? 100;
  const step = spec.step && spec.step > 0 ? spec.step : 1;
  const raw = min + ((max - min) * percent) / 100;
  return Math.max(min, Math.min(max, Math.round(raw / step) * step));
}

interface Hsv {
  h: number;
  s: number; // 0–1
  v: number; // 0–1
}

function colourMax(code: string): number {
  return code.endsWith('_v2') ? 1000 : 255;
}

function parseColour(code: string, raw: unknown): Hsv | undefined {
  let obj: unknown = raw;
  if (typeof raw === 'string') {
    try {
      obj = JSON.parse(raw);
    } catch {
      return undefined;
    }
  }
  if (!obj || typeof obj !== 'object') return undefined;
  const { h, s, v } = obj as Record<string, unknown>;
  if (typeof h !== 'number' || typeof s !== 'number' || typeof v !== 'number') return undefined;
  const m = colourMax(code);
  return { h, s: s / m, v: v / m };
}

function encodeColour(code: string, hsv: Hsv): string {
  const m = colourMax(code);
  return JSON.stringify({
    h: Math.round(hsv.h),
    s: Math.round(Math.max(0, Math.min(1, hsv.s)) * m),
    v: Math.round(Math.max(0.01, Math.min(1, hsv.v)) * m),
  });
}

/* ------------------------ Status → capabilities ----------------------- */

export function toCapabilities(meta: TuyaMeta, status: TuyaStatus): Capability[] {
  const caps: Capability[] = [];
  const workMode = status.work_mode;

  const thermostatSet = pick(meta, status, ['temp_set']);
  const switchCode = pick(meta, status, SWITCH_CODES);

  if (thermostatSet) {
    const spec = specFor(meta, thermostatSet);
    const div = 10 ** (spec.scale ?? 0);
    const on = switchCode ? status[switchCode] !== false : true;
    caps.push({
      type: 'Thermostat',
      state: {
        mode: on ? 'heat' : 'off',
        target: scaled(meta, thermostatSet, status[thermostatSet]) ?? (spec.min ?? 0) / div,
        ...(typeof status.temp_current === 'number' ? { ambient: scaled(meta, 'temp_current', status.temp_current)! } : {}),
      },
      range: { min: (spec.min ?? 5) / div, max: (spec.max ?? 35) / div, step: (spec.step ?? 1) / div },
      modes: switchCode ? ['heat', 'off'] : ['heat'],
    });
  } else if (switchCode) {
    caps.push({ type: 'OnOff', state: { on: status[switchCode] === true } });
  }

  const colourCode = pick(meta, status, COLOUR_CODES);
  const colour = colourCode ? parseColour(colourCode, status[colourCode]) : undefined;

  const brightCode = pick(meta, status, BRIGHT_CODES);
  if (brightCode || colourCode) {
    let brightness: number | undefined;
    if (workMode === 'colour' && colour) brightness = Math.round(colour.v * 100);
    else if (brightCode && typeof status[brightCode] === 'number') {
      brightness = toPercent(specFor(meta, brightCode), status[brightCode] as number);
    }
    if (brightCode || brightness !== undefined) caps.push({ type: 'Brightness', state: { brightness: brightness ?? 100 } });
  }

  const tempCode = pick(meta, status, TEMP_CODES);
  if (tempCode) {
    const raw = status[tempCode];
    const pctWarmToCool = typeof raw === 'number' ? toPercent(specFor(meta, tempCode), raw) : 50;
    caps.push({
      type: 'ColorTemperature',
      state: { kelvin: Math.round(KELVIN_RANGE.min + ((KELVIN_RANGE.max - KELVIN_RANGE.min) * pctWarmToCool) / 100) },
      range: { ...KELVIN_RANGE },
    });
  }

  if (colourCode) {
    caps.push({ type: 'ColorRgb', state: { hex: colour ? hsvToHex(colour.h, colour.s, 1) : '#FFFFFF' } });
  }

  const percentCode = pick(meta, status, ['percent_control']);
  if (percentCode) {
    const raw = status.percent_state ?? status[percentCode];
    caps.push({ type: 'OpenClose', state: { percent: typeof raw === 'number' ? Math.round(raw) : 0 } });
  } else if (pick(meta, status, ['control']) && (meta.category === 'cl' || meta.category === 'clkg')) {
    const c = status.control;
    caps.push({ type: 'OpenClose', state: { percent: c === 'open' ? 100 : c === 'close' ? 0 : 50 } });
  }

  const sensor = (kind: SensorKind, value: number | boolean | undefined, unit?: string) => {
    if (value !== undefined) caps.push({ type: 'Sensor', state: { kind, value, ...(unit ? { unit } : {}) } });
  };
  const tempSensor = pick(meta, status, ['va_temperature']) ?? (thermostatSet ? undefined : pick(meta, status, ['temp_current']));
  if (tempSensor) sensor('temperature', scaled(meta, tempSensor, status[tempSensor]), '°C');
  const hum = pick(meta, status, ['va_humidity', 'humidity_value']);
  if (hum) sensor('humidity', scaled(meta, hum, status[hum]), '%');
  const pm = pick(meta, status, ['pm25_value', 'pm25']);
  if (pm) sensor('pm25', scaled(meta, pm, status[pm]), 'µg/m³');
  if ('cur_power' in status || 'cur_power' in meta.dps) sensor('power', scaled(meta, 'cur_power', status.cur_power), 'W');
  if ('pir' in status) sensor('motion', status.pir === 'pir');
  if (typeof status.doorcontact_state === 'boolean') sensor('contact', status.doorcontact_state);
  if (typeof status.battery_percentage === 'number') sensor('battery', status.battery_percentage, '%');

  return caps;
}

/* ------------------------ Command → Tuya DPs ------------------------- */

export class UnsupportedCommandError extends Error {}

export function toTuyaCommands(meta: TuyaMeta, status: TuyaStatus, cmd: Command): TuyaCommand[] {
  const out: TuyaCommand[] = [];
  const switchCode = pick(meta, status, SWITCH_CODES, true);
  const turnOn = () => {
    if (switchCode && status[switchCode] !== true) out.push({ code: switchCode, value: true });
  };
  const setWorkMode = (mode: 'white' | 'colour') => {
    if (('work_mode' in meta.dps || 'work_mode' in status) && canWrite(meta, 'work_mode') && status.work_mode !== mode) {
      out.push({ code: 'work_mode', value: mode });
    }
  };
  const fail = (why: string): never => {
    throw new UnsupportedCommandError(why);
  };

  switch (cmd.capability) {
    case 'OnOff': {
      if (!switchCode) fail('Device has no writable on/off data point');
      out.push({ code: switchCode!, value: cmd.params.on });
      break;
    }
    case 'Brightness': {
      const colourCode = pick(meta, status, COLOUR_CODES, true);
      const colour = colourCode ? parseColour(colourCode, status[colourCode]) : undefined;
      const percent = Math.max(1, cmd.params.brightness);
      turnOn();
      if (status.work_mode === 'colour' && colourCode && colour) {
        out.push({ code: colourCode, value: encodeColour(colourCode, { ...colour, v: percent / 100 }) });
      } else {
        const brightCode = pick(meta, status, BRIGHT_CODES, true) ?? fail('Device has no writable brightness');
        out.push({ code: brightCode, value: fromPercent(specFor(meta, brightCode), percent) });
      }
      break;
    }
    case 'ColorTemperature': {
      const tempCode = pick(meta, status, TEMP_CODES, true) ?? fail('Device has no writable colour temperature');
      const pct = ((cmd.params.kelvin - KELVIN_RANGE.min) / (KELVIN_RANGE.max - KELVIN_RANGE.min)) * 100;
      turnOn();
      setWorkMode('white');
      out.push({ code: tempCode, value: fromPercent(specFor(meta, tempCode), Math.max(0, Math.min(100, pct))) });
      break;
    }
    case 'ColorRgb': {
      const colourCode = pick(meta, status, COLOUR_CODES, true) ?? fail('Device has no writable colour');
      const target = hexToHsv(cmd.params.hex);
      // Keep the current brightness; the hex only chooses hue and saturation.
      const current = toCapabilities(meta, status).find((c) => c.type === 'Brightness');
      const v = current?.type === 'Brightness' ? Math.max(1, current.state.brightness) / 100 : 1;
      turnOn();
      setWorkMode('colour');
      out.push({ code: colourCode, value: encodeColour(colourCode, { h: target.h, s: target.s, v }) });
      break;
    }
    case 'Thermostat': {
      const { mode, target } = cmd.params;
      if (mode !== undefined) {
        const supported: ThermostatMode[] = switchCode ? ['heat', 'off'] : ['heat'];
        if (!supported.includes(mode)) fail(`Mode "${mode}" is not supported by this thermostat`);
        if (switchCode) out.push({ code: switchCode, value: mode !== 'off' });
      }
      if (target !== undefined) {
        const setCode = pick(meta, status, ['temp_set'], true) ?? fail('Device has no writable target temperature');
        const spec = specFor(meta, setCode);
        const mult = 10 ** (spec.scale ?? 0);
        const step = spec.step && spec.step > 0 ? spec.step : 1;
        const raw = Math.round((target * mult) / step) * step;
        out.push({ code: setCode, value: Math.max(spec.min ?? raw, Math.min(spec.max ?? raw, raw)) });
      }
      break;
    }
    case 'OpenClose': {
      const { percent, action } = cmd.params;
      const percentCode = pick(meta, status, ['percent_control'], true);
      const controlCode = pick(meta, status, ['control'], true);
      if (action && controlCode) out.push({ code: controlCode, value: action });
      else if (percent !== undefined && percentCode) out.push({ code: percentCode, value: Math.round(percent) });
      else if (action && percentCode && action !== 'stop') out.push({ code: percentCode, value: action === 'open' ? 100 : 0 });
      else if (percent !== undefined && controlCode) out.push({ code: controlCode, value: percent >= 50 ? 'open' : 'close' });
      else fail('Device has no writable position or open/close control');
      break;
    }
    case 'Lock':
      // Tuya lock control requires the separate password-ticket API; not supported yet.
      fail('Locking Tuya locks from the cloud is not supported yet');
      break;
  }
  return out;
}
