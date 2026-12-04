import { createHash, createHmac } from 'node:crypto';

/**
 * A small in-memory stand-in for the Tuya Cloud OpenAPI. It checks request
 * signatures independently of the client code, so a signing bug fails tests.
 */

export interface FakeDevice {
  id: string;
  name: string;
  category: string;
  product_name?: string;
  online: boolean;
  status: Record<string, unknown>;
  spec?: { functions: { code: string; type: string; values: string }[]; status: { code: string; type: string; values: string }[] };
}

export interface FakeTuyaOptions {
  accessId: string;
  accessSecret: string;
  devices: FakeDevice[];
}

export class FakeTuyaCloud {
  readonly commands: { deviceId: string; commands: { code: string; value: unknown }[] }[] = [];
  readonly requests: { method: string; path: string; headers: Record<string, string> }[] = [];
  tokenCount = 0;
  private validTokens = new Set<string>();

  constructor(private readonly opts: FakeTuyaOptions) {}

  device(id: string): FakeDevice {
    const d = this.opts.devices.find((x) => x.id === id);
    if (!d) throw new Error(`no fake device ${id}`);
    return d;
  }

  /** Invalidate all issued tokens (simulates expiry on Tuya's side). */
  expireTokens(): void {
    this.validTokens.clear();
  }

  fetch: typeof fetch = async (input, init) => {
    const url = new URL(String(input));
    const method = (init?.method ?? 'GET').toUpperCase();
    const headers = Object.fromEntries(Object.entries((init?.headers ?? {}) as Record<string, string>));
    const body = typeof init?.body === 'string' ? init.body : '';
    const urlPath = url.pathname + url.search;
    this.requests.push({ method, path: url.pathname, headers });

    // --- Independent signature check ---
    const contentHash = createHash('sha256').update(body).digest('hex');
    const sts = `${method}\n${contentHash}\n\n${urlPath}`;
    const token = headers.access_token ?? '';
    const expected = createHmac('sha256', this.opts.accessSecret)
      .update(this.opts.accessId + token + headers.t + headers.nonce + sts)
      .digest('hex')
      .toUpperCase();
    if (headers.client_id !== this.opts.accessId || headers.sign !== expected || headers.sign_method !== 'HMAC-SHA256') {
      return json({ success: false, code: 1004, msg: 'sign invalid' });
    }

    if (url.pathname === '/v1.0/token') {
      if (url.searchParams.get('grant_type') !== '1') return json({ success: false, code: 1100, msg: 'bad grant' });
      this.tokenCount++;
      const access = `tok-${this.tokenCount}`;
      this.validTokens.add(access);
      return json({ success: true, result: { access_token: access, refresh_token: `ref-${this.tokenCount}`, expire_time: 7200, uid: 'u1' } });
    }

    if (!this.validTokens.has(token)) return json({ success: false, code: 1010, msg: 'token invalid' });

    if (method === 'GET' && url.pathname === '/v1.0/iot-01/associated-users/devices') {
      return json({
        success: true,
        result: {
          devices: this.opts.devices.map((d) => ({
            id: d.id,
            name: d.name,
            category: d.category,
            product_name: d.product_name,
            online: d.online,
            status: Object.entries(d.status).map(([code, value]) => ({ code, value })),
          })),
          has_more: false,
          last_row_key: '',
        },
      });
    }

    let m = url.pathname.match(/^\/v1\.0\/iot-03\/devices\/([^/]+)\/(specification|status|commands)$/);
    if (m) {
      const device = this.opts.devices.find((d) => d.id === m![1]);
      if (!device) return json({ success: false, code: 2001, msg: 'device not found' });
      if (m[2] === 'specification') {
        if (!device.spec) return json({ success: false, code: 2009, msg: 'not support' });
        return json({ success: true, result: { category: device.category, ...device.spec } });
      }
      if (m[2] === 'status') {
        return json({ success: true, result: Object.entries(device.status).map(([code, value]) => ({ code, value })) });
      }
      if (m[2] === 'commands' && method === 'POST') {
        const parsed = JSON.parse(body) as { commands: { code: string; value: unknown }[] };
        this.commands.push({ deviceId: device.id, commands: parsed.commands });
        for (const c of parsed.commands) device.status[c.code] = c.value;
        return json({ success: true, result: true });
      }
    }
    return json({ success: false, code: 1108, msg: `uri path invalid: ${method} ${url.pathname}` });
  };
}

function json(body: unknown): Response {
  return new Response(JSON.stringify(body), { status: 200, headers: { 'content-type': 'application/json' } });
}

/* ------------------------------ Fixtures ------------------------------ */

const spec = (code: string, type: string, values: Record<string, unknown> = {}) => ({ code, type, values: JSON.stringify(values) });

export function sampleDevices(): FakeDevice[] {
  return [
    {
      id: 'bulb1',
      name: 'Ceiling light',
      category: 'dj',
      product_name: 'RGBCW bulb',
      online: true,
      status: {
        switch_led: true,
        work_mode: 'white',
        bright_value_v2: 802,
        temp_value_v2: 300,
        colour_data_v2: '{"h":120,"s":1000,"v":500}',
      },
      spec: {
        functions: [
          spec('switch_led', 'Boolean'),
          spec('work_mode', 'Enum', { range: ['white', 'colour', 'scene', 'music'] }),
          spec('bright_value_v2', 'Integer', { min: 10, max: 1000, scale: 0, step: 1 }),
          spec('temp_value_v2', 'Integer', { min: 0, max: 1000, scale: 0, step: 1 }),
          spec('colour_data_v2', 'Json', { h: { min: 0, max: 360 }, s: { min: 0, max: 1000 }, v: { min: 0, max: 1000 } }),
        ],
        status: [],
      },
    },
    {
      id: 'plug1',
      name: 'TV plug',
      category: 'cz',
      online: true,
      status: { switch_1: false, cur_power: 645, cur_voltage: 2301 },
      spec: {
        functions: [spec('switch_1', 'Boolean')],
        status: [
          spec('switch_1', 'Boolean'),
          spec('cur_power', 'Integer', { unit: 'W', min: 0, max: 99999, scale: 1, step: 1 }),
          spec('cur_voltage', 'Integer', { unit: 'V', min: 0, max: 5000, scale: 1, step: 1 }),
        ],
      },
    },
    {
      id: 'th1',
      name: 'Living room sensor',
      category: 'wsdcg',
      online: true,
      status: { va_temperature: 225, va_humidity: 46, battery_percentage: 80 },
      spec: {
        functions: [],
        status: [
          spec('va_temperature', 'Integer', { unit: '℃', min: -200, max: 600, scale: 1, step: 1 }),
          spec('va_humidity', 'Integer', { unit: '%', min: 0, max: 100, scale: 0, step: 1 }),
          spec('battery_percentage', 'Integer', { unit: '%', min: 0, max: 100, scale: 0, step: 1 }),
        ],
      },
    },
  ];
}
