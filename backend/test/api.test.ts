import { randomBytes, randomUUID } from 'node:crypto';
import type { FastifyInstance } from 'fastify';
import { afterAll, beforeAll, describe, expect, it } from 'vitest';
import { buildApp } from '../src/app.js';
import { hashPassword } from '../src/core/crypto.js';
import { openDb, type Db } from '../src/db/db.js';
import { migrate } from '../src/db/migrate.js';
import { createTuyaDefinition } from '../src/integrations/tuya/index.js';
import { FakeTuyaCloud, sampleDevices } from './fakeTuyaCloud.js';
import { FakeTuyaMq, waitFor } from './fakeTuyaMq.js';

const creds = { accessId: 'acc-id', accessSecret: 'secretsecret0123456789abcdefghij' };
const secretsKey = randomBytes(32).toString('base64');
const jwtSecret = randomBytes(32).toString('hex');

let db: Db;
let app: FastifyInstance;
let cloud: FakeTuyaCloud;
let mq: FakeTuyaMq;
let passwordHash: string;
let auth: { authorization: string };
let refreshToken: string;

const makeApp = () =>
  buildApp({
    db,
    jwtSecret,
    secretsKey,
    adminUsername: 'admin',
    adminPasswordHash: passwordHash,
    integrations: [createTuyaDefinition({ fetch: cloud.fetch, mqEndpoint: mq.endpoint, realtimeBackoffMs: { min: 20, max: 50 } })],
  });

beforeAll(async () => {
  db = await openDb(process.env.TEST_DATABASE_URL ?? 'pglite://memory');
  if (process.env.TEST_DATABASE_URL) await db.exec('DROP SCHEMA public CASCADE; CREATE SCHEMA public;');
  await migrate(db);
  passwordHash = await hashPassword('correct horse battery');
  cloud = new FakeTuyaCloud({ ...creds, devices: sampleDevices() });
  mq = new FakeTuyaMq(creds);
  await mq.start();
  app = await makeApp();
});

afterAll(async () => {
  await app?.close();
  await mq?.close();
  await db?.close();
});

const devicesByExternal = async () => {
  const res = await app.inject({ method: 'GET', url: '/api/v1/devices', headers: auth });
  return Object.fromEntries((res.json().devices as any[]).map((d) => [d.externalId, d]));
};

describe('auth', () => {
  it('rejects unauthenticated requests', async () => {
    const res = await app.inject({ method: 'GET', url: '/api/v1/devices' });
    expect(res.statusCode).toBe(401);
  });

  it('rejects a wrong password', async () => {
    const res = await app.inject({ method: 'POST', url: '/api/v1/auth/login', payload: { username: 'admin', password: 'nope' } });
    expect(res.statusCode).toBe(401);
  });

  it('logs in and rotates refresh tokens', async () => {
    const login = await app.inject({
      method: 'POST',
      url: '/api/v1/auth/login',
      payload: { username: 'admin', password: 'correct horse battery' },
    });
    expect(login.statusCode).toBe(200);
    const first = login.json();

    const refreshed = await app.inject({ method: 'POST', url: '/api/v1/auth/refresh', payload: { refreshToken: first.refreshToken } });
    expect(refreshed.statusCode).toBe(200);
    const reused = await app.inject({ method: 'POST', url: '/api/v1/auth/refresh', payload: { refreshToken: first.refreshToken } });
    expect(reused.statusCode).toBe(401);

    auth = { authorization: `Bearer ${refreshed.json().accessToken}` };
    refreshToken = refreshed.json().refreshToken;
    expect((await app.inject({ method: 'GET', url: '/api/v1/devices', headers: auth })).statusCode).toBe(200);
  });
});

describe('Tuya integration end to end', () => {
  it('lists Tuya as available with a config form', async () => {
    const res = await app.inject({ method: 'GET', url: '/api/v1/integrations/available', headers: auth });
    const tuya = res.json().integrations.find((i: any) => i.id === 'tuya');
    expect(tuya.displayName).toBe('Tuya Cloud');
    expect(tuya.configSchema.required).toEqual(['accessId', 'accessSecret', 'region']);
  });

  it('rejects invalid config and wrong credentials', async () => {
    const bad = await app.inject({ method: 'POST', url: '/api/v1/integrations/tuya/connect', headers: auth, payload: { accessId: 'x' } });
    expect(bad.statusCode).toBe(400);
    const wrong = await app.inject({
      method: 'POST',
      url: '/api/v1/integrations/tuya/connect',
      headers: auth,
      payload: { ...creds, accessSecret: 'wrong', region: 'eu' },
    });
    expect(wrong.statusCode).toBe(400);
    expect(wrong.json().message).toMatch(/Could not connect to Tuya Cloud/);
  });

  it('connects, imports devices and masks the secret', async () => {
    const res = await app.inject({ method: 'POST', url: '/api/v1/integrations/tuya/connect', headers: auth, payload: { ...creds, region: 'eu' } });
    expect(res.statusCode).toBe(200);
    expect(res.json()).toMatchObject({ id: 'tuya', status: 'connected', deviceCount: 3 });
    expect(res.json().config).toMatchObject({ accessId: 'acc-id', accessSecret: '••••••••', region: 'eu', pollIntervalSeconds: 60, realtime: true });

    const raw = await db.query<{ config_enc: string }>('SELECT config_enc FROM integrations');
    expect(raw[0]!.config_enc).not.toContain(creds.accessSecret);

    const devices = await devicesByExternal();
    expect(devices.bulb1).toMatchObject({ name: 'Ceiling light', kind: 'light', online: true, integrationId: 'tuya' });
    expect(devices.plug1.kind).toBe('plug');
    expect(devices.th1.kind).toBe('sensor');
    expect(devices.bulb1.meta).toBeUndefined(); // integration-private data stays on the server
  });

  it('sends commands to Tuya and pushes the new state over WebSocket', async () => {
    const { bulb1 } = await devicesByExternal();
    const ws = await app.injectWS('/api/v1/ws', { headers: auth });
    const messages: any[] = [];
    ws.on('message', (m) => messages.push(JSON.parse(String(m))));

    const res = await app.inject({
      method: 'POST',
      url: `/api/v1/devices/${bulb1.id}/commands`,
      headers: auth,
      payload: { capability: 'Brightness', params: { brightness: 50 } },
    });
    expect(res.statusCode).toBe(200);
    expect(res.json().capabilities).toContainEqual({ type: 'Brightness', state: { brightness: 50 } });
    expect(cloud.commands.at(-1)).toEqual({ deviceId: 'bulb1', commands: [{ code: 'bright_value_v2', value: 505 }] });

    const stateEvent = await waitFor(() => messages.find((m) => m.type === 'device.state' && m.device.id === bulb1.id));
    expect(stateEvent.device.capabilities).toContainEqual({ type: 'Brightness', state: { brightness: 50 } });
    ws.terminate();
  });

  it('pushes changes made outside SmartHommy instantly (Tuya message service → app WebSocket)', async () => {
    await waitFor(async () => {
      const res = await app.inject({ method: 'GET', url: '/api/v1/integrations', headers: auth });
      return res.json().integrations[0]?.health?.details?.realtime === 'connected';
    });
    const { plug1 } = await devicesByExternal();
    const ws = await app.injectWS('/api/v1/ws', { headers: auth });
    const messages: any[] = [];
    ws.on('message', (m) => messages.push(JSON.parse(String(m))));

    // Someone switches the plug on in the Smart Life app: Tuya's cloud state changes and it publishes the change.
    cloud.device('plug1').status.switch_1 = true;
    await mq.publish({ devId: 'plug1', status: [{ code: 'switch_1', value: true, t: Date.now() }] });

    const event = await waitFor(() => messages.find((m) => m.type === 'device.state' && m.device.id === plug1.id));
    expect(event.device.capabilities).toContainEqual({ type: 'OnOff', state: { on: true } });
    ws.terminate();
  });

  it('does not emit events when a poll finds nothing changed', async () => {
    const events: any[] = [];
    const off = app.services.bus.subscribe((e) => events.push(e));
    await app.inject({ method: 'POST', url: '/api/v1/integrations/tuya/sync', headers: auth });
    const states = () => events.filter((e) => e.type === 'device.state');
    const afterSync = states().length;
    const tuyaInstance = (app.services.integrations as any).running.get('tuya');
    await tuyaInstance.pollOnce();
    await tuyaInstance.pollOnce();
    expect(states().slice(afterSync)).toEqual([]); // shows the unexpected events if any
    off();
  });

  it('rejects WebSocket connections without a token', async () => {
    await expect(app.injectWS('/api/v1/ws')).rejects.toThrow();
  });

  it('validates commands', async () => {
    const { th1, bulb1 } = await devicesByExternal();
    const unsupported = await app.inject({
      method: 'POST',
      url: `/api/v1/devices/${th1.id}/commands`,
      headers: auth,
      payload: { capability: 'OnOff', params: { on: true } },
    });
    expect(unsupported.statusCode).toBe(400);
    const malformed = await app.inject({
      method: 'POST',
      url: `/api/v1/devices/${bulb1.id}/commands`,
      headers: auth,
      payload: { capability: 'Brightness', params: { brightness: 300 } },
    });
    expect(malformed.statusCode).toBe(400);
    const missing = await app.inject({
      method: 'POST',
      url: '/api/v1/devices/00000000-0000-0000-0000-000000000000/commands',
      headers: auth,
      payload: { capability: 'OnOff', params: { on: true } },
    });
    expect(missing.statusCode).toBe(404);
  });

  it('picks up changes made outside SmartHommy on sync', async () => {
    cloud.device('plug1').status.switch_1 = true;
    cloud.device('plug1').online = false;
    const res = await app.inject({ method: 'POST', url: '/api/v1/integrations/tuya/sync', headers: auth });
    expect(res.statusCode).toBe(200);
    const { plug1 } = await devicesByExternal();
    expect(plug1.capabilities).toContainEqual({ type: 'OnOff', state: { on: true } });
    expect(plug1.online).toBe(false);
    cloud.device('plug1').online = true;
    await app.inject({ method: 'POST', url: '/api/v1/integrations/tuya/sync', headers: auth });
  });
});

describe('rooms and home summary', () => {
  it('creates rooms, assigns devices and summarises the home', async () => {
    const room = await app.inject({ method: 'POST', url: '/api/v1/rooms', headers: auth, payload: { name: 'Living room' } });
    expect(room.statusCode).toBe(201);
    const roomId = room.json().id;

    const { th1 } = await devicesByExternal();
    const patched = await app.inject({
      method: 'PATCH',
      url: `/api/v1/devices/${th1.id}`,
      headers: auth,
      payload: { roomId, name: 'Sofa sensor', favourite: true },
    });
    expect(patched.json()).toMatchObject({ name: 'Sofa sensor', roomId, favourite: true });

    const inRoom = await app.inject({ method: 'GET', url: `/api/v1/devices?room=${roomId}`, headers: auth });
    expect(inRoom.json().devices.map((d: any) => d.externalId)).toEqual(['th1']);

    const home = await app.inject({ method: 'GET', url: '/api/v1/home', headers: auth });
    expect(home.json().summary).toEqual({ temperature: 22.5, humidity: 46, powerWatts: 64.5, devicesOnline: 3, devicesTotal: 3 });
    expect(home.json().rooms).toHaveLength(1);

    // Deleting a room leaves its devices unassigned.
    await app.inject({ method: 'DELETE', url: `/api/v1/rooms/${roomId}`, headers: auth });
    const after = await devicesByExternal();
    expect(after.th1.roomId).toBeNull();
  });
});

describe('room editing', () => {
  it('adds rooms last, reorders them and tells live clients', async () => {
    const events: any[] = [];
    const off = app.services.bus.subscribe((e) => events.push(e));
    const create = async (name: string) =>
      (await app.inject({ method: 'POST', url: '/api/v1/rooms', headers: auth, payload: { name } })).json();
    const kitchen = await create('Kitchen');
    const bedroom = await create('Bedroom');
    const hall = await create('Hall');
    expect([kitchen.sortOrder, bedroom.sortOrder, hall.sortOrder]).toEqual([0, 1, 2]);

    const order = await app.inject({ method: 'PUT', url: '/api/v1/rooms/order', headers: auth, payload: { ids: [hall.id, kitchen.id, bedroom.id] } });
    expect(order.statusCode).toBe(200);
    expect(order.json().rooms.map((r: any) => r.name)).toEqual(['Hall', 'Kitchen', 'Bedroom']);
    const listed = await app.inject({ method: 'GET', url: '/api/v1/rooms', headers: auth });
    expect(listed.json().rooms.map((r: any) => r.name)).toEqual(['Hall', 'Kitchen', 'Bedroom']);

    // Every room, once each.
    for (const ids of [[hall.id, kitchen.id], [hall.id, hall.id, kitchen.id], [hall.id, kitchen.id, bedroom.id, randomUUID()]]) {
      const bad = await app.inject({ method: 'PUT', url: '/api/v1/rooms/order', headers: auth, payload: { ids } });
      expect(bad.statusCode).toBe(400);
    }

    await app.inject({ method: 'PATCH', url: `/api/v1/rooms/${kitchen.id}`, headers: auth, payload: { name: 'Kitchen & dining', icon: 'kitchen' } });
    await app.inject({ method: 'DELETE', url: `/api/v1/rooms/${hall.id}`, headers: auth });
    off();

    const changes = events.filter((e) => e.type === 'rooms.changed');
    expect(changes).toHaveLength(6);
    expect(changes.at(-1).rooms.map((r: any) => [r.name, r.icon])).toEqual([
      ['Kitchen & dining', 'kitchen'],
      ['Bedroom', null],
    ]);
  });
});

describe('restart and disconnect', () => {
  it('restores integrations from the encrypted config after a restart', async () => {
    await app.close();
    app = await makeApp();
    await app.services.integrations.startAll();
    const res = await app.inject({ method: 'GET', url: '/api/v1/integrations', headers: auth });
    expect(res.json().integrations).toMatchObject([{ id: 'tuya', status: 'connected', deviceCount: 3 }]);

    const { plug1 } = await devicesByExternal();
    const cmd = await app.inject({
      method: 'POST',
      url: `/api/v1/devices/${plug1.id}/commands`,
      headers: auth,
      payload: { capability: 'OnOff', params: { on: false } },
    });
    expect(cmd.statusCode).toBe(200);
    expect(cloud.device('plug1').status.switch_1).toBe(false);
  });

  it('disconnects and removes devices', async () => {
    const res = await app.inject({ method: 'DELETE', url: '/api/v1/integrations/tuya', headers: auth });
    expect(res.statusCode).toBe(204);
    expect(Object.keys(await devicesByExternal())).toHaveLength(0);
  });

  it('logs out', async () => {
    const res = await app.inject({ method: 'POST', url: '/api/v1/auth/logout', headers: auth, payload: { refreshToken } });
    expect(res.statusCode).toBe(204);
    const again = await app.inject({ method: 'POST', url: '/api/v1/auth/refresh', payload: { refreshToken } });
    expect(again.statusCode).toBe(401);
  });
});
