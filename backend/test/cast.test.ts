import { randomBytes } from 'node:crypto';
import type { AddressInfo } from 'node:net';
import type { FastifyInstance } from 'fastify';
import { afterAll, beforeAll, describe, expect, it } from 'vitest';
import WebSocket from 'ws';
import { buildApp } from '../src/app.js';
import type { BridgeDevice, ServerMessage } from '../src/bridge/protocol.js';
import { hashPassword } from '../src/core/crypto.js';
import { applyCommand, type Capability } from '../src/core/model.js';
import { openDb, type Db } from '../src/db/db.js';
import { migrate } from '../src/db/migrate.js';
import { createCastDefinition } from '../src/integrations/cast/index.js';
import { FakeHome } from './fakeHome.js';

/** A home bridge as the Pi runs it, scripted by the test. */
class FakeBridge {
  readonly received: ServerMessage[] = [];
  /** How to answer requests; ok by default. */
  answer: (m: ServerMessage) => string | null = () => null;
  private ws!: WebSocket;
  private waiters: (() => void)[] = [];

  constructor(
    private readonly url: string,
    readonly token: string,
  ) {}

  open(): Promise<number | null> {
    return new Promise((resolve) => {
      this.ws = new WebSocket(this.url, { headers: { authorization: `Bearer ${this.token}` } });
      this.ws.on('open', () => resolve(null));
      this.ws.on('unexpected-response', (_req, res) => resolve(res.statusCode ?? 0));
      this.ws.on('message', (raw) => {
        const m = JSON.parse(String(raw)) as ServerMessage;
        this.received.push(m);
        if ('id' in m) {
          const error = this.answer(m);
          this.send({ type: 'result', id: m.id, ok: error === null, ...(error ? { error } : {}) });
        }
        for (const w of this.waiters.splice(0)) w();
      });
    });
  }

  send(m: unknown) {
    this.ws.send(JSON.stringify(m));
  }

  close(): Promise<void> {
    if (this.ws.readyState === WebSocket.CLOSED) return Promise.resolve();
    return new Promise((resolve) => {
      this.ws.once('close', () => resolve());
      this.ws.close();
    });
  }

  /** Waits until a message matching the test arrives. */
  async waitFor<T extends ServerMessage['type']>(type: T, test: (m: Extract<ServerMessage, { type: T }>) => boolean = () => true) {
    for (let i = 0; i < 100; i++) {
      const m = this.received.find((x) => x.type === type && test(x as Extract<ServerMessage, { type: T }>));
      if (m) return m as Extract<ServerMessage, { type: T }>;
      await new Promise<void>((r) => {
        this.waiters.push(r);
        setTimeout(r, 50);
      });
    }
    throw new Error(`No ${type} message arrived`);
  }
}

const kitchen: BridgeDevice = {
  id: 'cast-kitchen',
  name: 'Kitchen speaker',
  model: 'Nest Mini',
  group: false,
  online: true,
  volume: { level: 40, muted: false },
  media: { status: 'idle' },
};
const downstairs: BridgeDevice = { id: 'cast-group', name: 'Downstairs', model: 'Google Cast Group', group: true, online: true };

const until = async (check: () => Promise<boolean>) => {
  for (let i = 0; i < 100; i++) {
    if (await check()) return;
    await new Promise((r) => setTimeout(r, 30));
  }
  throw new Error('Timed out');
};

describe('Google Cast speakers through the home bridge', () => {
  let db: Db;
  let app: FastifyInstance;
  let auth: { authorization: string };
  let url: string;
  let bridge: FakeBridge;
  const home = new FakeHome();

  const api = async (method: 'GET' | 'POST' | 'DELETE', path: string, payload?: unknown) => {
    const res = await app.inject({ method, url: `/api/v1${path}`, headers: auth, payload: payload as any });
    return { status: res.statusCode, body: res.body ? res.json() : undefined };
  };
  const speaker = async (externalId: string) =>
    (await app.services.devices.list()).find((d) => d.integrationId === 'cast' && d.externalId === externalId);

  beforeAll(async () => {
    db = await openDb(process.env.TEST_DATABASE_URL ?? 'pglite://memory');
    if (process.env.TEST_DATABASE_URL) await db.exec('DROP SCHEMA public CASCADE; CREATE SCHEMA public;');
    await migrate(db);
    app = await buildApp({
      db,
      jwtSecret: randomBytes(32).toString('hex'),
      secretsKey: randomBytes(32).toString('base64'),
      adminUsername: 'admin',
      adminPasswordHash: await hashPassword('pw'),
      integrations: [home.definition, createCastDefinition({ connectWaitMs: 300 })],
    });
    auth = { authorization: `Bearer ${app.jwt.sign({ sub: 'admin' })}` };
    await app.listen({ port: 0, host: '127.0.0.1' });
    url = `ws://127.0.0.1:${(app.server.address() as AddressInfo).port}/api/v1/bridge`;
    await app.services.integrations.connect('fake', {});
    bridge = new FakeBridge(url, randomBytes(24).toString('base64url'));
  });

  afterAll(async () => {
    await bridge.close().catch(() => {});
    await app.close();
    await db.close();
  });

  it('refuses a missing or short token', async () => {
    expect(await new FakeBridge(url, 'short').open()).toBe(401);
  });

  it('can’t be connected before the bridge is running', async () => {
    const res = await api('POST', '/integrations/cast/connect', { bridgeToken: 'x'.repeat(40) });
    expect(res.status).toBe(400);
    expect(res.body.message).toMatch(/No home bridge with this token is connected/);
    expect((await api('POST', '/integrations/cast/connect', { bridgeToken: 'too-short' })).body.message).toMatch(/whole token/);
  });

  it('pairs with a running bridge and shows its speakers', async () => {
    expect(await bridge.open()).toBeNull();
    await bridge.waitFor('paired', (m) => !m.paired);
    bridge.send({ type: 'hello', name: 'raspberrypi', version: '0.1.0', protocol: 1 });
    bridge.send({ type: 'devices', devices: [kitchen, downstairs] });
    await until(async () => app.services.bridges.unpaired().some((b) => b.name === 'raspberrypi' && b.devices === 2));

    const res = await api('POST', '/integrations/cast/connect', { bridgeToken: bridge.token });
    expect(res.status, JSON.stringify(res.body)).toBe(200);
    expect(res.body.config.bridgeToken).toBe('••••••••');
    expect(res.body.health).toMatchObject({ ok: true, message: 'Bridge “raspberrypi” connected' });
    await bridge.waitFor('paired', (m) => m.paired);

    const k = await speaker('cast-kitchen');
    expect(k).toMatchObject({ name: 'Kitchen speaker', kind: 'speaker', online: true });
    expect(k!.capabilities).toEqual([
      { type: 'Volume', state: { level: 40, muted: false } },
      { type: 'Media', state: { status: 'idle' } },
    ]);
    expect((await speaker('cast-group'))!.capabilities[0]).toEqual({ type: 'Volume', state: { level: 0, muted: false } });
  });

  it('sends volume and playback commands to the bridge', async () => {
    const k = (await speaker('cast-kitchen'))!;
    const res = await api('POST', `/devices/${k.id}/commands`, { capability: 'Volume', params: { level: 25 } });
    expect(res.status, JSON.stringify(res.body)).toBe(200);
    expect(res.body.capabilities[0]).toEqual({ type: 'Volume', state: { level: 25, muted: false } });
    const sent = await bridge.waitFor('command');
    expect(sent).toMatchObject({ deviceId: 'cast-kitchen', command: { capability: 'Volume', params: { level: 25 } } });

    bridge.answer = (m) => (m.type === 'command' ? 'Kitchen speaker isn’t reachable' : null);
    const failed = await api('POST', `/devices/${k.id}/commands`, { capability: 'Media', params: { action: 'pause' } });
    expect(failed).toMatchObject({ status: 502, body: { message: 'Kitchen speaker isn’t reachable' } });
    bridge.answer = () => null;

    // Speakers can't be switched like lights.
    expect((await api('POST', `/devices/${k.id}/commands`, { capability: 'OnOff', params: { on: true } })).status).toBe(400);
  });

  it('follows what the speaker reports', async () => {
    bridge.send({
      type: 'state',
      device: { ...kitchen, volume: { level: 60, muted: true }, media: { status: 'playing', app: 'Spotify', title: 'Blue in Green', artist: 'Miles Davis' } },
    });
    await until(async () => (await speaker('cast-kitchen'))!.capabilities[1]!.type === 'Media' &&
      ((await speaker('cast-kitchen'))!.capabilities[1] as Extract<Capability, { type: 'Media' }>).state.status === 'playing');
    expect((await speaker('cast-kitchen'))!.capabilities).toEqual([
      { type: 'Volume', state: { level: 60, muted: true } },
      { type: 'Media', state: { status: 'playing', app: 'Spotify', title: 'Blue in Green', artist: 'Miles Davis' } },
    ]);
  });

  it('announces, and says why it couldn’t', async () => {
    const k = (await speaker('cast-kitchen'))!;
    const g = (await speaker('cast-group'))!;
    const res = await api('POST', '/devices/announce', { deviceIds: [k.id, g.id], message: 'Dinner is ready', volume: 70 });
    expect(res.status, JSON.stringify(res.body)).toBe(204);
    expect(await bridge.waitFor('announce')).toMatchObject({ deviceIds: ['cast-kitchen', 'cast-group'], message: 'Dinner is ready', volume: 70 });

    bridge.answer = () => 'Couldn’t make the speech: no internet';
    expect(await api('POST', '/devices/announce', { deviceIds: [k.id], message: 'Hi' })).toMatchObject({
      status: 502,
      body: { message: 'Couldn’t make the speech: no internet' },
    });
    bridge.answer = () => null;

    const lamp = (await app.services.devices.list()).find((d) => d.externalId === 'lamp')!;
    expect(await api('POST', '/devices/announce', { deviceIds: [lamp.id], message: 'Hi' })).toMatchObject({
      status: 400,
      body: { message: 'Floor lamp can\'t make announcements' },
    });
  });

  it('runs Announce steps in automations', async () => {
    const k = (await speaker('cast-kitchen'))!;
    const lamp = (await app.services.devices.list()).find((d) => d.externalId === 'lamp')!;
    const step = { type: 'announce', deviceIds: [k.id], message: 'The washing is done', volume: 50 };
    const bad = await api('POST', '/automations', {
      name: 'Wrong',
      trigger: { type: 'time', at: '07:00' },
      actions: [{ ...step, deviceIds: [lamp.id] }],
    });
    expect(bad).toMatchObject({ status: 400, body: { message: 'Floor lamp can\'t make announcements' } });

    const created = await api('POST', '/automations', { name: 'Washing', trigger: { type: 'time', at: '07:00' }, actions: [step] });
    expect(created.status, JSON.stringify(created.body)).toBe(201);
    const run = await api('POST', `/automations/${created.body.id}/run`);
    expect(run.status, JSON.stringify(run.body)).toBe(200);
    expect(await bridge.waitFor('announce', (m) => m.message === 'The washing is done')).toMatchObject({ volume: 50 });
  });

  it('adds speakers that appear and marks them offline when the bridge goes', async () => {
    bridge.send({ type: 'devices', devices: [kitchen, downstairs, { ...kitchen, id: 'cast-bedroom', name: 'Bedroom speaker' }] });
    await until(async () => (await speaker('cast-bedroom')) !== undefined);

    await bridge.close();
    await until(async () => (await speaker('cast-kitchen'))!.online === false);
    expect((await speaker('cast-bedroom'))!.online).toBe(false);
    const info = await api('GET', '/integrations');
    expect(info.body.integrations.find((i: { id: string }) => i.id === 'cast').health).toMatchObject({
      ok: false,
      message: 'The home bridge isn’t connected',
    });
  });
});

describe('speaker commands applied optimistically', () => {
  const caps: Capability[] = [
    { type: 'Volume', state: { level: 30, muted: true } },
    { type: 'Media', state: { status: 'playing', title: 'Song' } },
  ];
  it('turning up unmutes; pausing keeps what is loaded; stopping clears it', () => {
    expect(applyCommand(caps, { capability: 'Volume', params: { level: 50 } })[0]).toEqual({ type: 'Volume', state: { level: 50, muted: false } });
    expect(applyCommand(caps, { capability: 'Volume', params: { muted: false } })[0]).toEqual({ type: 'Volume', state: { level: 30, muted: false } });
    expect(applyCommand(caps, { capability: 'Media', params: { action: 'pause' } })[1]).toEqual({ type: 'Media', state: { status: 'paused', title: 'Song' } });
    expect(applyCommand(caps, { capability: 'Media', params: { action: 'stop' } })[1]).toEqual({ type: 'Media', state: { status: 'idle' } });
    const idle: Capability[] = [{ type: 'Media', state: { status: 'idle' } }];
    expect(applyCommand(idle, { capability: 'Media', params: { action: 'play' } })).toEqual(idle);
  });
});
