import type { Capability, Command, Device, DeviceKind, ThermostatMode } from '../core/model.js';

/**
 * Translation between SmartHommy's canonical devices and Google smart-home
 * device types and traits (https://developers.home.google.com/cloud-to-cloud/traits).
 * Pure functions: the fulfillment service does the I/O.
 */

const T = 'action.devices.traits.';
const TYPE = 'action.devices.types.';
const CMD = 'action.devices.commands.';

/** A failure Google understands, e.g. `deviceOffline`, with an optional challenge. */
export class GoogleError extends Error {
  constructor(
    readonly errorCode: string,
    readonly challenge?: 'pinNeeded' | 'challengeFailedPinNeeded',
  ) {
    super(errorCode);
  }
}

export interface GoogleDevice {
  id: string;
  type: string;
  traits: string[];
  name: { name: string; defaultNames: string[]; nicknames: string[] };
  willReportState: boolean;
  roomHint?: string;
  attributes: Record<string, unknown>;
  deviceInfo: { manufacturer: string; model: string; hwVersion: string; swVersion: string };
}

const KIND_TYPES: Record<DeviceKind, string | null> = {
  light: 'LIGHT',
  switch: 'SWITCH',
  plug: 'OUTLET',
  thermostat: 'THERMOSTAT',
  lock: 'LOCK',
  blinds: 'BLINDS',
  sensor: 'SENSOR',
  speaker: 'SPEAKER',
  purifier: 'AIRPURIFIER',
  fan: 'FAN',
  camera: null, // needs CameraStream, which SmartHommy can't serve yet
  other: 'SWITCH',
};

const find = <K extends Capability['type']>(d: Device, type: K) =>
  d.capabilities.find((c): c is Extract<Capability, { type: K }> => c.type === type);
const sensor = (d: Device, kind: string) =>
  d.capabilities.find((c): c is Extract<Capability, { type: 'Sensor' }> => c.type === 'Sensor' && c.state.kind === kind);

/** Google's thermostat modes for ours; ours are a subset with the same names. */
const toGoogleMode = (m: ThermostatMode) => m;

export function hexToSpectrum(hex: string): number {
  return parseInt(hex.replace('#', ''), 16);
}

export function spectrumToHex(n: number): string {
  return `#${Math.max(0, Math.min(0xffffff, Math.round(n))).toString(16).padStart(6, '0').toUpperCase()}`;
}

/** Traits and their attributes; an empty list means Google can't do anything useful with the device. */
export function traitsFor(d: Device): { traits: string[]; attributes: Record<string, unknown> } {
  const traits: string[] = [];
  const attributes: Record<string, unknown> = {};
  const add = (trait: string, attrs: Record<string, unknown> = {}) => {
    if (!traits.includes(T + trait)) traits.push(T + trait);
    Object.assign(attributes, attrs);
  };

  if (find(d, 'OnOff')) add('OnOff');
  if (find(d, 'Brightness')) add('Brightness');
  const ct = find(d, 'ColorTemperature');
  const rgb = find(d, 'ColorRgb');
  if (ct || rgb) {
    add('ColorSetting', {
      ...(rgb ? { colorModel: 'rgb' } : {}),
      ...(ct ? { colorTemperatureRange: { temperatureMinK: ct.range.min, temperatureMaxK: ct.range.max } } : {}),
    });
  }
  const thermostat = find(d, 'Thermostat');
  if (thermostat) {
    add('TemperatureSetting', {
      availableThermostatModes: thermostat.modes.map(toGoogleMode),
      thermostatTemperatureUnit: 'C',
      thermostatTemperatureRange: { minThresholdCelsius: thermostat.range.min, maxThresholdCelsius: thermostat.range.max },
    });
  }
  if (find(d, 'OpenClose')) add('OpenClose', { discreteOnlyOpenClose: false });
  else if (sensor(d, 'contact')) add('OpenClose', { discreteOnlyOpenClose: true, queryOnlyOpenClose: true });
  if (find(d, 'Lock')) add('LockUnlock');
  if (sensor(d, 'temperature') && !thermostat) {
    add('TemperatureControl', {
      queryOnlyTemperatureControl: true,
      temperatureUnitForUX: 'C',
      temperatureRange: { minThresholdCelsius: -40, maxThresholdCelsius: 80 },
    });
  }
  if (sensor(d, 'humidity')) add('HumiditySetting', { queryOnlyHumiditySetting: true });
  if (sensor(d, 'pm25')) {
    add('SensorState', {
      sensorStatesSupported: [{ name: 'PM2.5', numericCapabilities: { rawValueUnit: 'MICROGRAMS_PER_CUBIC_METER' } }],
    });
  }
  return { traits, attributes };
}

/** The SYNC entry for a device, or null if Google can't use it. */
export function toGoogleDevice(d: Device, opts: { roomName?: string; willReportState: boolean; integrationName?: string }): GoogleDevice | null {
  const type = KIND_TYPES[d.kind];
  const { traits, attributes } = traitsFor(d);
  if (!type || traits.length === 0) return null;
  // "other" devices are only useful as switches.
  if (d.kind === 'other' && !find(d, 'OnOff')) return null;
  return {
    id: d.id,
    type: TYPE + type,
    traits,
    name: { name: d.name, defaultNames: [], nicknames: [] },
    willReportState: opts.willReportState,
    ...(opts.roomName ? { roomHint: opts.roomName } : {}),
    attributes,
    deviceInfo: { manufacturer: opts.integrationName ?? d.integrationId, model: d.kind, hwVersion: '', swVersion: '' },
  };
}

/** Current state in Google's terms, as QUERY and Report State send it. */
export function stateFor(d: Device): Record<string, unknown> {
  const s: Record<string, unknown> = { online: d.online };
  const onOff = find(d, 'OnOff');
  if (onOff) s.on = onOff.state.on;
  const brightness = find(d, 'Brightness');
  if (brightness) s.brightness = Math.round(brightness.state.brightness);
  const rgb = find(d, 'ColorRgb');
  const ct = find(d, 'ColorTemperature');
  if (rgb) s.color = { spectrumRgb: hexToSpectrum(rgb.state.hex) };
  else if (ct) s.color = { temperatureK: ct.state.kelvin };
  const thermostat = find(d, 'Thermostat');
  if (thermostat) {
    s.thermostatMode = toGoogleMode(thermostat.state.mode);
    s.thermostatTemperatureSetpoint = thermostat.state.target;
    const ambient = thermostat.state.ambient ?? sensorNumber(d, 'temperature');
    if (ambient !== undefined) s.thermostatTemperatureAmbient = ambient;
  }
  const openClose = find(d, 'OpenClose');
  if (openClose) s.openPercent = openClose.state.percent;
  else if (sensor(d, 'contact')) s.openPercent = sensor(d, 'contact')!.state.value === true ? 100 : 0;
  const lock = find(d, 'Lock');
  if (lock) {
    s.isLocked = lock.state.locked;
    s.isJammed = false;
  }
  const temperature = sensorNumber(d, 'temperature');
  if (temperature !== undefined && !thermostat) s.temperatureAmbientCelsius = temperature;
  const humidity = sensorNumber(d, 'humidity');
  if (humidity !== undefined) s.humidityAmbientPercent = Math.round(humidity);
  const pm25 = sensorNumber(d, 'pm25');
  if (pm25 !== undefined) s.currentSensorStateData = [{ name: 'PM2.5', rawValue: pm25 }];
  return s;
}

function sensorNumber(d: Device, kind: string): number | undefined {
  const v = sensor(d, kind)?.state.value;
  return typeof v === 'number' ? v : undefined;
}

/** Google's command name without the `action.devices.commands.` prefix. */
export const commandName = (command: string) => command.replace(CMD, '');

/**
 * SmartHommy commands for one Google command on one device. Throws GoogleError
 * with Google's error code when it can't be done.
 */
export function toCommands(d: Device, command: string, params: Record<string, any> = {}): Command[] {
  const name = commandName(command);
  const thermostat = find(d, 'Thermostat');
  switch (name) {
    case 'OnOff': {
      if (typeof params.on !== 'boolean') throw new GoogleError('protocolError');
      if (find(d, 'OnOff')) return [{ capability: 'OnOff', params: { on: params.on } }];
      // A thermostat turns "off" through its mode.
      if (thermostat?.modes.includes('off')) {
        const mode = params.on ? (thermostat.modes.find((m) => m !== 'off') ?? 'heat') : 'off';
        return [{ capability: 'Thermostat', params: { mode } }];
      }
      break;
    }
    case 'BrightnessAbsolute':
      if (find(d, 'Brightness') && typeof params.brightness === 'number') {
        return [{ capability: 'Brightness', params: { brightness: Math.max(0, Math.min(100, Math.round(params.brightness))) } }];
      }
      break;
    case 'ColorAbsolute': {
      const color = (params.color ?? {}) as { temperature?: number; temperatureK?: number; spectrumRGB?: number; spectrumRgb?: number };
      const kelvin = color.temperature ?? color.temperatureK;
      const spectrum = color.spectrumRGB ?? color.spectrumRgb;
      const ct = find(d, 'ColorTemperature');
      if (typeof kelvin === 'number' && ct) {
        if (kelvin < ct.range.min || kelvin > ct.range.max) throw new GoogleError('valueOutOfRange');
        return [{ capability: 'ColorTemperature', params: { kelvin: Math.round(kelvin) } }];
      }
      if (typeof spectrum === 'number' && find(d, 'ColorRgb')) return [{ capability: 'ColorRgb', params: { hex: spectrumToHex(spectrum) } }];
      break;
    }
    case 'ThermostatTemperatureSetpoint': {
      const target = params.thermostatTemperatureSetpoint;
      if (thermostat && typeof target === 'number') {
        if (target < thermostat.range.min || target > thermostat.range.max) throw new GoogleError('valueOutOfRange');
        const step = thermostat.range.step || 0.5;
        const snapped = Math.round((thermostat.range.min + Math.round((target - thermostat.range.min) / step) * step) * 100) / 100;
        return [{ capability: 'Thermostat', params: { target: snapped } }];
      }
      break;
    }
    case 'ThermostatSetMode': {
      const mode = params.thermostatMode as ThermostatMode;
      if (thermostat) {
        if (!thermostat.modes.includes(mode)) throw new GoogleError('notSupported');
        return [{ capability: 'Thermostat', params: { mode } }];
      }
      break;
    }
    case 'OpenClose':
      if (find(d, 'OpenClose') && typeof params.openPercent === 'number') {
        return [{ capability: 'OpenClose', params: { percent: Math.max(0, Math.min(100, Math.round(params.openPercent))) } }];
      }
      break;
    case 'LockUnlock':
      if (find(d, 'Lock') && typeof params.lock === 'boolean') return [{ capability: 'Lock', params: { locked: params.lock } }];
      break;
  }
  throw new GoogleError('functionNotSupported');
}
