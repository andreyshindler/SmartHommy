import { createCipheriv, createHash } from 'node:crypto';
import pino from 'pino';
import { BridgeHub } from '../src/bridge/hub.js';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { TuyaIntegration, type TuyaConfig } from '../src/integrations/tuya/index.js';
import {
  decryptMessageData,
  interpretMessage,
  mqPassword,
  mqTopicUrl,
  TuyaRealtime,
  type TuyaMqEvent,
} from '../src/integrations/tuya/realtime.js';
import type { IntegrationContext } from '../src/integrations/types.js';
import { FakeTuyaCloud, sampleDevices } from './fakeTuyaCloud.js';
import { FakeTuyaMq, waitFor } from './fakeTuyaMq.js';

const creds = { accessId: 'acc-id-123', accessSecret: '0123456789abcdefghijklmnopqrstuv' };
const silent = pino({ level: 'silent' });
const cleanups: (() => unknown)[] = [];
afterEach(async () => {
  for (const c of cleanups.splice(0).reverse()) await c();
});

async function fakeMq(opts: Partial<ConstructorParameters<typeof FakeTuyaMq>[0]> = {}) {
  const mq = new FakeTuyaMq({ ...creds, ...opts });
  await mq.start();
  cleanups.push(() => mq.close());
  return mq;
}

describe('message service protocol', () => {
  it('derives the password and topic URL like Tuya’s SDKs', () => {
    const md5 = (s: string) => createHash('md5').update(s).digest('hex');
    expect(mqPassword(creds.accessId, creds.accessSecret)).toBe(md5(creds.accessId + md5(creds.accessSecret)).slice(8, 24));
    expect(mqTopicUrl('wss://mqe.tuyaeu.com:8285/', 'AID', 'production')).toBe(
      'wss://mqe.tuyaeu.com:8285/ws/v2/consumer/persistent/AID/out/event/AID-sub?ackTimeoutMillis=3000&subscriptionType=Failover',
    );
    expect(mqTopicUrl('wss://h:1', 'AID', 'test')).toContain('/out/event-test/AID-sub');
  });

  it('decrypts AES-ECB data (the default) and AES-GCM data', () => {
    const key = Buffer.from(creds.accessSecret.slice(8, 24));
    const text = '{"devId":"d1","status":[]}';
    const ecb = createCipheriv('aes-128-ecb', key, null);
    const ecbData = Buffer.concat([ecb.update(text), ecb.final()]).toString('base64');
    expect(decryptMessageData(ecbData, creds.accessSecret)).toBe(text);
    expect(decryptMessageData(ecbData, creds.accessSecret, 'aes_ecb')).toBe(text);

    const nonce = Buffer.alloc(12, 7);
    const gcm = createCipheriv('aes-128-gcm', key, nonce);
    const ct = Buffer.concat([gcm.update(text), gcm.final()]);
    const gcmData = Buffer.concat([nonce, ct, gcm.getAuthTag()]);
    expect(decryptMessageData(gcmData.toString('base64'), creds.accessSecret, 'aes_gcm')).toBe(text);

    gcmData[14]! ^= 1; // tampered ciphertext must fail authentication
    expect(() => decryptMessageData(gcmData.toString('base64'), creds.accessSecret, 'aes_gcm')).toThrow();
  });

  it('interprets status, online/offline and device-list messages', () => {
    const status = [{ code: 'switch_led', value: false, t: 1 }];
    expect(interpretMessage({ devId: 'd1', status, productKey: 'p' })).toEqual({ kind: 'status', devId: 'd1', status });
    expect(interpretMessage({ bizCode: 'online', devId: 'd1', bizData: {} })).toEqual({ kind: 'online', devId: 'd1', online: true });
    expect(interpretMessage({ bizCode: 'offline', bizData: { devId: 'd1' } })).toEqual({ kind: 'online', devId: 'd1', online: false });
    expect(interpretMessage({ bizCode: 'devicePropertyMessage', bizData: { devId: 'd1', properties: status } })).toEqual({
      kind: 'status',
      devId: 'd1',
      status,
    });
    expect(interpretMessage({ bizCode: 'nameUpdate', devId: 'd1', bizData: { name: 'x' } })).toMatchObject({ kind: 'devicesChanged' });
    expect(interpretMessage({ bizCode: 'somethingNew' })).toMatchObject({ kind: 'ignored' });
    expect(interpretMessage({ foo: 1 })).toMatchObject({ kind: 'ignored' });
  });
});

describe('TuyaRealtime connection', () => {
  function client(mq: FakeTuyaMq, onEvent: (e: TuyaMqEvent) => Promise<void>, secret = creds.accessSecret) {
    const rt = new TuyaRealtime({
      url: mqTopicUrl(mq.endpoint, creds.accessId, 'production'),
      accessId: creds.accessId,
      accessSecret: secret,
      log: silent,
      onEvent,
      minBackoffMs: 20,
      maxBackoffMs: 50,
    });
    cleanups.push(() => rt.stop());
    return rt;
  }

  it('connects, delivers decrypted events and acks them (GCM and ECB)', async () => {
    const mq = await fakeMq();
    const events: TuyaMqEvent[] = [];
    const rt = client(mq, async (e) => void events.push(e));
    rt.start();
    await waitFor(() => rt.state === 'connected');

    const gcmId = await mq.publish({ devId: 'd1', status: [{ code: 'switch_led', value: true }] }, 'aes_gcm');
    const ecbId = await mq.publish({ bizCode: 'offline', devId: 'd1', bizData: {} }, 'aes_ecb');
    expect(mq.acks).toEqual([gcmId, ecbId]);
    expect(events).toEqual([
      { kind: 'status', devId: 'd1', status: [{ code: 'switch_led', value: true }] },
      { kind: 'online', devId: 'd1', online: false },
    ]);
    expect(rt.messagesReceived).toBe(2);
  });

  it('acks messages it cannot decrypt, and keeps going', async () => {
    const mq = await fakeMq();
    const events: TuyaMqEvent[] = [];
    const rt = client(mq, async (e) => void events.push(e));
    rt.start();
    await waitFor(() => rt.state === 'connected');
    const bad = await mq.publishRaw({ data: 'bm90IGVuY3J5cHRlZA==' }, { em: 'aes_gcm' });
    expect(mq.acks).toContain(bad);
    await mq.publish({ devId: 'd2', status: [] });
    expect(events).toHaveLength(1);
  });

  it('reconnects after the connection drops', async () => {
    const mq = await fakeMq();
    const rt = client(mq, async () => {});
    rt.start();
    await waitFor(() => rt.state === 'connected');
    mq.dropAll();
    await waitFor(() => mq.connectionCount === 2 && rt.state === 'connected');
  });

  it('reports a clear error when the credentials are refused', async () => {
    const mq = await fakeMq();
    const rt = client(mq, async () => {}, 'ffffffffffffffffffffffffffffffff');
    rt.start();
    await waitFor(() => mq.rejectedCount >= 1 && rt.lastError);
    expect(rt.state).not.toBe('connected');
    expect(rt.lastError).toMatch(/HTTP 401.*Message Service enabled/);
  });
});

describe('TuyaIntegration with instant updates', () => {
  async function setup() {
    const cloud = new FakeTuyaCloud({ ...creds, devices: sampleDevices() });
    const mq = await fakeMq();
    const metas = new Map<string, Record<string, unknown>>();
    const ctx: IntegrationContext = {
      log: silent,
      reportState: vi.fn(async () => {}),
      getDeviceMeta: async (id) => metas.get(id),
      requestSync: vi.fn(),
      bridges: new BridgeHub(pino({ level: 'silent' })),
    };
    const config: TuyaConfig = { ...creds, region: 'eu', pollIntervalSeconds: 60, realtime: true, messageEnvironment: 'production' };
    const integration = new TuyaIntegration(config, ctx, {
      fetch: cloud.fetch,
      mqEndpoint: mq.endpoint,
      realtimeBackoffMs: { min: 20, max: 50 },
    });
    cleanups.push(() => integration.stop());
    for (const d of await integration.discover()) metas.set(d.externalId, d.meta!);
    return { cloud, mq, ctx, integration, metas };
  }

  it('applies partial status reports on top of the known state', async () => {
    const { mq, ctx, integration } = await setup();
    await integration.start();
    await waitFor(() => integration.realtimeState() === 'connected');
    vi.mocked(ctx.reportState).mockClear();

    await mq.publish({ devId: 'bulb1', status: [{ code: 'bright_value_v2', value: 10, t: 1 }] });

    expect(ctx.reportState).toHaveBeenCalledWith('bulb1', {
      capabilities: [
        { type: 'OnOff', state: { on: true } }, // unchanged DPs come from the cache
        { type: 'Brightness', state: { brightness: 0 } },
        { type: 'ColorTemperature', state: { kelvin: 3840 }, range: { min: 2700, max: 6500 } },
        { type: 'ColorRgb', state: { hex: '#00FF00' } },
      ],
      online: true,
    });
  });

  it('handles online/offline and asks for a sync for unknown or changed devices', async () => {
    const { mq, ctx, integration } = await setup();
    await integration.start();
    await waitFor(() => integration.realtimeState() === 'connected');

    await mq.publish({ bizCode: 'offline', devId: 'plug1', bizData: { time: 1 } });
    expect(ctx.reportState).toHaveBeenCalledWith('plug1', { online: false });

    vi.mocked(ctx.requestSync).mockClear();
    await mq.publish({ devId: 'brand-new', status: [{ code: 'switch_1', value: true }] });
    await mq.publish({ bizCode: 'nameUpdate', devId: 'plug1', bizData: { name: 'Kettle' } });
    expect(ctx.requestSync).toHaveBeenCalledTimes(1); // debounced
  });

  it('polls slowly while connected, normally when not, and catches up on reconnect', async () => {
    const { mq, cloud, integration } = await setup();
    expect(integration.pollIntervalMs()).toBe(60_000);
    await integration.start();
    await waitFor(() => integration.realtimeState() === 'connected');
    expect(integration.pollIntervalMs()).toBe(900_000);

    const listCalls = () => cloud.requests.filter((r) => r.path === '/v1.0/iot-01/associated-users/devices').length;
    const before = listCalls();
    mq.dropAll();
    await waitFor(() => integration.realtimeState() !== 'connected', 1000);
    expect(integration.pollIntervalMs()).toBe(60_000);
    await waitFor(() => integration.realtimeState() === 'connected');
    await waitFor(() => listCalls() > before); // reconcile after reconnect

    const health = await integration.health();
    expect(health).toMatchObject({ ok: true, details: { realtime: 'connected', pollIntervalSeconds: 900 } });
  });

  it('does not poll the device after a command when instant updates are connected', async () => {
    const { cloud, integration, metas } = await setup();
    await integration.start();
    await waitFor(() => integration.realtimeState() === 'connected');
    const statusCalls = () => cloud.requests.filter((r) => r.path.endsWith('/status')).length;
    const before = statusCalls();
    await integration.execute({ externalId: 'plug1', meta: metas.get('plug1')!, capabilities: [] }, { capability: 'OnOff', params: { on: true } });
    await new Promise((r) => setTimeout(r, 2300));
    expect(statusCalls()).toBe(before);
  });

  it('can be turned off', async () => {
    const cloud = new FakeTuyaCloud({ ...creds, devices: sampleDevices() });
    const integration = new TuyaIntegration(
      { ...creds, region: 'eu', pollIntervalSeconds: 60, realtime: false, messageEnvironment: 'production' },
      { log: silent, reportState: async () => {}, getDeviceMeta: async () => undefined, requestSync: () => {}, bridges: new BridgeHub(pino({ level: 'silent' })) },
      { fetch: cloud.fetch },
    );
    await integration.start();
    cleanups.push(() => integration.stop());
    expect(integration.realtimeState()).toBe('disabled');
    expect((await integration.health()).details).toMatchObject({ realtime: 'disabled', pollIntervalSeconds: 60 });
  });
});
