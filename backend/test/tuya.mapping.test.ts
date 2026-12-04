import { describe, expect, it } from 'vitest';
import { buildMeta, deviceKind, toCapabilities, toTuyaCommands, UnsupportedCommandError } from '../src/integrations/tuya/mapping.js';
import { sampleDevices } from './fakeTuyaCloud.js';

const fixture = (id: string) => {
  const d = sampleDevices().find((x) => x.id === id)!;
  return { meta: buildMeta(d.category, d.product_name, d.spec), status: d.status };
};

describe('Tuya → capabilities', () => {
  it('maps a tunable RGB bulb in white mode', () => {
    const { meta, status } = fixture('bulb1');
    const caps = toCapabilities(meta, status);
    expect(caps).toEqual([
      { type: 'OnOff', state: { on: true } },
      { type: 'Brightness', state: { brightness: 80 } }, // 802 on 10–1000
      { type: 'ColorTemperature', state: { kelvin: 3840 }, range: { min: 2700, max: 6500 } }, // 30 % warm→cool
      { type: 'ColorRgb', state: { hex: '#00FF00' } },
    ]);
    expect(deviceKind(meta, caps)).toBe('light');
  });

  it('reads brightness from the colour value in colour mode', () => {
    const { meta, status } = fixture('bulb1');
    const caps = toCapabilities(meta, { ...status, work_mode: 'colour' });
    expect(caps.find((c) => c.type === 'Brightness')).toEqual({ type: 'Brightness', state: { brightness: 50 } });
  });

  it('maps a metering plug with scaled power', () => {
    const { meta, status } = fixture('plug1');
    const caps = toCapabilities(meta, status);
    expect(caps).toEqual([
      { type: 'OnOff', state: { on: false } },
      { type: 'Sensor', state: { kind: 'power', value: 64.5, unit: 'W' } },
    ]);
    expect(deviceKind(meta, caps)).toBe('plug');
  });

  it('maps a temperature/humidity sensor', () => {
    const { meta, status } = fixture('th1');
    expect(toCapabilities(meta, status)).toEqual([
      { type: 'Sensor', state: { kind: 'temperature', value: 22.5, unit: '°C' } },
      { type: 'Sensor', state: { kind: 'humidity', value: 46, unit: '%' } },
      { type: 'Sensor', state: { kind: 'battery', value: 80, unit: '%' } },
    ]);
  });

  it('maps a thermostat with a scaled set-point', () => {
    const meta = buildMeta('wk', undefined, {
      functions: [
        { code: 'switch', type: 'Boolean', values: '{}' },
        { code: 'temp_set', type: 'Integer', values: '{"min":50,"max":350,"scale":1,"step":5}' },
      ],
      status: [{ code: 'temp_current', type: 'Integer', values: '{"scale":1}' }],
    });
    const caps = toCapabilities(meta, { switch: true, temp_set: 215, temp_current: 198 });
    expect(caps).toEqual([
      {
        type: 'Thermostat',
        state: { mode: 'heat', target: 21.5, ambient: 19.8 },
        range: { min: 5, max: 35, step: 0.5 },
        modes: ['heat', 'off'],
      },
    ]);
    expect(toTuyaCommands(meta, { switch: true }, { capability: 'Thermostat', params: { target: 22.3 } })).toEqual([
      { code: 'temp_set', value: 225 },
    ]);
    expect(toTuyaCommands(meta, {}, { capability: 'Thermostat', params: { mode: 'off' } })).toEqual([
      { code: 'switch', value: false },
    ]);
    expect(() => toTuyaCommands(meta, {}, { capability: 'Thermostat', params: { mode: 'cool' } })).toThrow(UnsupportedCommandError);
  });

  it('maps curtains with a position', () => {
    const meta = buildMeta('cl', undefined, {
      functions: [
        { code: 'control', type: 'Enum', values: '{"range":["open","stop","close"]}' },
        { code: 'percent_control', type: 'Integer', values: '{"min":0,"max":100}' },
      ],
      status: [{ code: 'percent_state', type: 'Integer', values: '{"min":0,"max":100}' }],
    });
    expect(toCapabilities(meta, { percent_control: 60, percent_state: 55 })).toEqual([{ type: 'OpenClose', state: { percent: 55 } }]);
    expect(toTuyaCommands(meta, {}, { capability: 'OpenClose', params: { percent: 30 } })).toEqual([{ code: 'percent_control', value: 30 }]);
    expect(toTuyaCommands(meta, {}, { capability: 'OpenClose', params: { action: 'stop' } })).toEqual([{ code: 'control', value: 'stop' }]);
  });

  it('falls back to default ranges when the specification is unavailable', () => {
    const meta = buildMeta('dj', undefined, null);
    expect(meta.writable).toBeNull();
    const caps = toCapabilities(meta, { switch_led: true, bright_value: 255 });
    expect(caps).toContainEqual({ type: 'Brightness', state: { brightness: 100 } });
    expect(toTuyaCommands(meta, { switch_led: true, bright_value: 255 }, { capability: 'Brightness', params: { brightness: 0 } })).toEqual([
      { code: 'bright_value', value: 27 }, // 1 % is the lowest "on" level
    ]);
  });
});

describe('capabilities → Tuya commands', () => {
  it('sets brightness in white mode, turning the light on if needed', () => {
    const { meta, status } = fixture('bulb1');
    expect(toTuyaCommands(meta, { ...status, switch_led: false }, { capability: 'Brightness', params: { brightness: 50 } })).toEqual([
      { code: 'switch_led', value: true },
      { code: 'bright_value_v2', value: 505 },
    ]);
  });

  it('changes only the colour value when dimming in colour mode', () => {
    const { meta, status } = fixture('bulb1');
    expect(toTuyaCommands(meta, { ...status, work_mode: 'colour' }, { capability: 'Brightness', params: { brightness: 20 } })).toEqual([
      { code: 'colour_data_v2', value: '{"h":120,"s":1000,"v":200}' },
    ]);
  });

  it('switches to colour mode for a colour and keeps brightness', () => {
    const { meta, status } = fixture('bulb1');
    expect(toTuyaCommands(meta, status, { capability: 'ColorRgb', params: { hex: '#FF0000' } })).toEqual([
      { code: 'work_mode', value: 'colour' },
      { code: 'colour_data_v2', value: '{"h":0,"s":1000,"v":800}' },
    ]);
  });

  it('switches to white mode for a colour temperature', () => {
    const { meta, status } = fixture('bulb1');
    expect(toTuyaCommands(meta, { ...status, work_mode: 'colour' }, { capability: 'ColorTemperature', params: { kelvin: 6500 } })).toEqual([
      { code: 'work_mode', value: 'white' },
      { code: 'temp_value_v2', value: 1000 },
    ]);
  });

  it('refuses commands a device cannot take', () => {
    const { meta, status } = fixture('th1');
    expect(() => toTuyaCommands(meta, status, { capability: 'OnOff', params: { on: true } })).toThrow(UnsupportedCommandError);
  });
});
