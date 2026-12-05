import { randomBytes } from 'node:crypto';
import type { FastifyInstance } from 'fastify';
import { afterAll, beforeAll, beforeEach, describe, expect, it } from 'vitest';
import { buildApp } from '../src/app.js';
import { hashPassword } from '../src/core/crypto.js';
import { openDb, type Db } from '../src/db/db.js';
import { migrate } from '../src/db/migrate.js';
import type { HomeEvent } from '../src/core/events.js';
import { sunTimes } from '../src/core/sun.js';
import type { AutomationService } from '../src/services/automations.js';
import { FakeHome } from './fakeHome.js';

const BERLIN = { latitude: 52.52, longitude: 13.405 };
const min = 60_000;

let db: Db;
let app: FastifyInstance;
let home: FakeHome;
let engine: AutomationService;
let auth: { authorization: string };
let id: Record<string, string>;
const events: HomeEvent[] = [];

const api = async (method: 'GET' | 'POST' | 'PATCH' | 'DELETE', url: string, payload?: unknown) => {
  const res = await app.inject({ method, url: `/api/v1${url}`, headers: auth, payload: payload as any });
  return { status: res.statusCode, body: res.body ? res.json() : undefined };
};

const on = (deviceId: string, value = true) => ({ type: 'device', deviceId, command: { capability: 'OnOff', params: { on: value } } });
const motion = (value: boolean) => home.report('pir', [{ type: 'Sensor', state: { kind: 'motion', value } }]);
const lamp = (value: boolean) =>
  home.report('lamp', [
    { type: 'OnOff', state: { on: value } },
    { type: 'Brightness', state: { brightness: 50 } },
  ]);
const sent = () => home.commands.map((c) => `${c.externalId}:${JSON.stringify(c.cmd.params)}`);

async function create(body: Record<string, unknown>) {
  const res = await api('POST', '/automations', { name: 'Test', actions: [on(id.hall!)], ...body });
  expect(res.status, JSON.stringify(res.body)).toBe(201);
  return res.body;
}

beforeAll(async () => {
  db = await openDb(process.env.TEST_DATABASE_URL ?? 'pglite://memory');
  if (process.env.TEST_DATABASE_URL) await db.exec('DROP SCHEMA public CASCADE; CREATE SCHEMA public;');
  await migrate(db);
  home = new FakeHome();
  app = await buildApp({
    db,
    jwtSecret: randomBytes(32).toString('hex'),
    secretsKey: randomBytes(32).toString('base64'),
    adminUsername: 'admin',
    adminPasswordHash: await hashPassword('pw'),
    integrations: [home.definition],
    defaultTimeZone: 'Europe/Berlin',
  });
  auth = { authorization: `Bearer ${app.jwt.sign({ sub: 'admin' })}` };
  await app.services.integrations.connect('fake', {});
  id = Object.fromEntries((await app.services.devices.list()).map((d) => [d.externalId, d.id]));
  engine = app.services.automations;
  await engine.start({ ticks: false });
  app.services.bus.subscribe((e) => events.push(e));
});

afterAll(async () => {
  await app?.close();
  await db?.close();
});

beforeEach(async () => {
  await db.query('DELETE FROM automations');
  await db.query('DELETE FROM scenes');
  await app.services.settings.update({ timeZone: 'Europe/Berlin', latitude: null, longitude: null });
  engine.now = () => new Date('2026-12-05T10:00:00Z'); // Saturday, 11:00 in Berlin
  await motion(false);
  await lamp(false);
  await engine.reload();
  home.commands.length = 0;
  home.failing.clear();
  events.length = 0;
});

describe('scenes', () => {
  it('validates devices and commands', async () => {
    const unknown = await api('POST', '/scenes', { name: 'X', actions: [on('00000000-0000-4000-8000-000000000000')] });
    expect(unknown.status).toBe(400);
    const unsupported = await api('POST', '/scenes', { name: 'X', actions: [on(id.temp!)] });
    expect(unsupported.status).toBe(400);
    expect(unsupported.body.message).toContain('does not support OnOff');
  });

  it('runs every command, even when one device fails', async () => {
    const scene = await api('POST', '/scenes', {
      name: 'Evening',
      actions: [
        { deviceId: id.lamp, command: { capability: 'Brightness', params: { brightness: 30 } } },
        on(id.hall!),
      ],
    });
    expect(scene.status).toBe(201);
    home.failing.add('hall');

    const run = await api('POST', `/scenes/${scene.body.id}/run`);
    expect(run.body.ok).toBe(false);
    expect(run.body.results).toEqual([
      { deviceId: id.lamp, ok: true },
      { deviceId: id.hall, ok: false, error: 'hall is unreachable' },
    ]);
    expect(sent()).toEqual(['lamp:{"brightness":30}']);
    expect(events.some((e) => e.type === 'scene.ran' && e.sceneId === scene.body.id)).toBe(true);
    expect((await api('GET', '/scenes')).body.scenes).toHaveLength(1);
  });

  it('sends commands for one device in order', async () => {
    const scene = await api('POST', '/scenes', {
      name: 'Reading',
      actions: [
        on(id.lamp!),
        { deviceId: id.lamp, command: { capability: 'Brightness', params: { brightness: 80 } } },
        on(id.hall!, false),
      ],
    });
    expect((await api('POST', `/scenes/${scene.body.id}/run`)).body.ok).toBe(true);
    const lampCommands = sent().filter((c) => c.startsWith('lamp'));
    expect(lampCommands).toEqual(['lamp:{"on":true}', 'lamp:{"brightness":80}']);
  });

  it("can't be deleted while an automation uses it", async () => {
    const scene = await api('POST', '/scenes', { name: 'Night', actions: [on(id.hall!, false)] });
    await create({ name: 'Bedtime', trigger: { type: 'time', at: '23:00' }, actions: [{ type: 'scene', sceneId: scene.body.id }] });
    const del = await api('DELETE', `/scenes/${scene.body.id}`);
    expect(del.status).toBe(400);
    expect(del.body.message).toContain('Bedtime');
  });
});

describe('time and sun triggers', () => {
  it('fires at the set time on the chosen weekdays, once', async () => {
    const a = await create({ trigger: { type: 'time', at: '07:30', days: [1, 2, 3, 4, 5] } });
    expect(a.nextRunAt).toBe('2026-12-07T06:30:00.000Z'); // Monday 07:30 Berlin

    await engine.tick(new Date('2026-12-05T06:30:00Z')); // Saturday: not a chosen day
    await engine.tick(new Date('2026-12-07T06:29:00Z'));
    await engine.idle();
    expect(sent()).toEqual([]);

    await engine.tick(new Date('2026-12-07T06:30:00Z'));
    await engine.tick(new Date('2026-12-07T06:30:30Z')); // same minute again
    await engine.idle();
    expect(sent()).toEqual(['hall:{"on":true}']);

    const after = await api('GET', `/automations/${a.id}`);
    expect(after.body.lastStatus).toBe('ok');
    expect(events.some((e) => e.type === 'automation.ran' && e.automationId === a.id && e.source === 'trigger')).toBe(true);
  });

  it('fires relative to sunset once the home location is set', async () => {
    const a = await create({ trigger: { type: 'sun', event: 'sunset', offsetMinutes: -15 } });
    expect(a.problems).toEqual(['Set your home location in Settings to use sunrise and sunset.']);
    expect(a.nextRunAt).toBeNull();

    expect((await api('PATCH', '/settings', BERLIN)).status).toBe(200);
    const sunset = sunTimes(2026, 12, 5, BERLIN.latitude, BERLIN.longitude).sunset!;
    const expected = new Date(Math.floor(sunset.getTime() / min) * min - 15 * min);
    const view = (await api('GET', `/automations/${a.id}`)).body;
    expect(view.problems).toEqual([]);
    expect(view.nextRunAt).toBe(expected.toISOString());
    expect(expected.toISOString()).toMatch(/^2026-12-05T14:/); // about 15:35 in Berlin

    await engine.tick(new Date(expected.getTime() - min));
    await engine.idle();
    expect(sent()).toEqual([]);
    await engine.tick(expected);
    await engine.idle();
    expect(sent()).toEqual(['hall:{"on":true}']);
  });

  it('does nothing while disabled', async () => {
    const a = await create({ trigger: { type: 'time', at: '12:00' } });
    const off = await api('PATCH', `/automations/${a.id}`, { enabled: false });
    expect(off.body.enabled).toBe(false);
    expect(off.body.nextRunAt).toBeNull();
    await engine.tick(new Date('2026-12-05T11:00:00Z'));
    await engine.idle();
    expect(sent()).toEqual([]);
  });
});

describe('device triggers', () => {
  it('fires when the state changes into the match, not while it stays', async () => {
    await create({ trigger: { type: 'device', deviceId: id.pir, attribute: 'motion', op: 'eq', value: true } });
    await motion(true);
    await engine.idle();
    await home.report('temp', [{ type: 'Sensor', state: { kind: 'temperature', value: 22, unit: '°C' } }]);
    await engine.idle();
    expect(sent()).toHaveLength(1);

    await motion(false);
    await motion(true);
    await engine.idle();
    expect(sent()).toHaveLength(2);
  });

  it('ignores other changes while the state still matches', async () => {
    await create({ trigger: { type: 'device', deviceId: id.lamp, attribute: 'on', op: 'eq', value: true } });
    await lamp(true);
    await engine.idle();
    // Dimmed while on, then renamed: still "on", so no new run.
    await home.report('lamp', [
      { type: 'OnOff', state: { on: true } },
      { type: 'Brightness', state: { brightness: 20 } },
    ]);
    await api('PATCH', `/devices/${id.lamp}`, { name: 'Reading lamp' });
    await engine.idle();
    expect(sent()).toHaveLength(1);
  });

  it('can wait until a state has held for some minutes', async () => {
    const t0 = new Date('2026-12-05T10:00:00Z').getTime();
    // Motion is already clear when the automation is made: the wait starts now.
    await create({ trigger: { type: 'device', deviceId: id.pir, attribute: 'motion', op: 'eq', value: false, forMinutes: 5 } });
    await engine.tick(new Date(t0 + 4 * min));
    await engine.idle();
    expect(sent()).toEqual([]);
    await engine.tick(new Date(t0 + 5 * min));
    await engine.tick(new Date(t0 + 6 * min));
    await engine.idle();
    expect(sent()).toEqual(['hall:{"on":true}']);

    // Motion again resets the wait.
    engine.now = () => new Date(t0 + 10 * min);
    await motion(true);
    await motion(false);
    engine.now = () => new Date(t0 + 12 * min);
    await motion(true);
    await engine.tick(new Date(t0 + 16 * min));
    await engine.idle();
    expect(sent()).toHaveLength(1);
  });

  it('compares numbers', async () => {
    await create({ trigger: { type: 'device', deviceId: id.temp, attribute: 'temperature', op: 'lt', value: 18 } });
    await home.report('temp', [{ type: 'Sensor', state: { kind: 'temperature', value: 17.5, unit: '°C' } }]);
    await engine.idle();
    expect(sent()).toHaveLength(1);
  });
});

describe('conditions', () => {
  it('checks state, time windows across midnight and the sun', async () => {
    await create({
      trigger: { type: 'device', deviceId: id.pir, attribute: 'motion', op: 'eq', value: true },
      conditions: [
        { type: 'time', after: '22:00', before: '06:00' },
        { type: 'state', deviceId: id.lamp, attribute: 'on', op: 'eq', value: true },
      ],
    });
    engine.now = () => new Date('2026-12-05T22:00:00Z'); // 23:00 Berlin
    await motion(true); // lamp is off
    await engine.idle();
    expect(sent()).toEqual([]);

    await motion(false);
    await lamp(true);
    await motion(true);
    await engine.idle();
    expect(sent()).toEqual(['hall:{"on":true}']);

    engine.now = () => new Date('2026-12-05T11:00:00Z'); // noon
    await motion(false);
    await motion(true);
    await engine.idle();
    expect(sent()).toHaveLength(1);

    await app.services.settings.update(BERLIN);
    expect(await engine.conditionsHold([{ type: 'sun', is: 'up' }])).toBe(true);
    engine.now = () => new Date('2026-12-05T22:00:00Z');
    expect(await engine.conditionsHold([{ type: 'sun', is: 'down' }])).toBe(true);
    expect(await engine.conditionsHold([{ type: 'days', days: [0] }])).toBe(false); // Saturday
  });
});

describe('running', () => {
  it('keeps going after a failed step and records the run', async () => {
    const a = await create({
      actions: [on(id.hall!), { type: 'delay', seconds: 1 }, on(id.lamp!)],
      trigger: { type: 'time', at: '05:00' },
    });
    home.failing.add('hall');
    const run = await api('POST', `/automations/${a.id}/run`);
    expect(run.body).toMatchObject({
      source: 'manual',
      ok: false,
      error: 'hall is unreachable',
      steps: [{ action: 'device', ok: false }, { action: 'delay', ok: true }, { action: 'device', ok: true }],
    });
    expect(sent()).toEqual(['lamp:{"on":true}']);

    const view = (await api('GET', `/automations/${a.id}`)).body;
    expect(view).toMatchObject({ lastStatus: 'error', lastError: 'hall is unreachable' });
    expect((await api('GET', `/automations/${a.id}/runs`)).body.runs).toHaveLength(1);
  });

  it('pauses an automation that runs too often', async () => {
    const a = await create({ trigger: { type: 'time', at: '05:00' } });
    for (let i = 0; i < 20; i++) expect((await api('POST', `/automations/${a.id}/run`)).status).toBe(200);
    const blocked = await api('POST', `/automations/${a.id}/run`);
    expect(blocked.status).toBe(400);
    const runs = (await api('GET', `/automations/${a.id}/runs`)).body.runs;
    expect(runs[0].error).toContain('Paused: ran 20 times in 10 minutes');
  });

  it('validates what it refers to', async () => {
    const bad = await api('POST', '/automations', {
      name: 'X',
      trigger: { type: 'time', at: '25:00' },
      actions: [on(id.hall!)],
    });
    expect(bad.status).toBe(400);
    const noScene = await api('POST', '/automations', {
      name: 'X',
      trigger: { type: 'time', at: '07:00' },
      actions: [{ type: 'scene', sceneId: '00000000-0000-4000-8000-000000000000' }],
    });
    expect(noScene.status).toBe(400);
    expect((await api('PATCH', '/settings', { timeZone: 'Mars/Base' })).status).toBe(400);
    expect((await api('PATCH', '/settings', { latitude: 52 })).status).toBe(400);
  });
});

describe('arrive and leave home', () => {
  const PHONE_A = '11111111-1111-4111-8111-111111111111';
  const PHONE_B = '22222222-2222-4222-8222-222222222222';
  const report = (phone: string, home: boolean, name = phone === PHONE_A ? 'Alex' : 'Sam') =>
    app.inject({ method: 'PUT', url: `/api/v1/presence/phones/${phone}`, headers: auth, payload: { name, home } });

  beforeEach(async () => {
    await db.query('DELETE FROM presence');
  });

  it('tracks who is home', async () => {
    expect((await api('GET', '/presence')).body).toEqual({ anyoneHome: null, phones: [] });
    const res = await report(PHONE_A, true);
    expect(res.statusCode).toBe(200);
    expect(res.json()).toMatchObject({ anyoneHome: true, phones: [{ id: PHONE_A, name: 'Alex', home: true }] });
    await report(PHONE_B, false);
    expect((await api('GET', '/presence')).body.anyoneHome).toBe(true);
    await report(PHONE_A, false);
    expect((await api('GET', '/presence')).body.anyoneHome).toBe(false);

    expect((await app.inject({ method: 'PUT', url: '/api/v1/presence/phones/not-a-uuid', headers: auth, payload: { name: 'x', home: true } })).statusCode).toBe(400);
    expect((await api('DELETE', `/presence/phones/${PHONE_B}`)).body.phones).toHaveLength(1);
    expect((await api('DELETE', `/presence/phones/${PHONE_B}`)).status).toBe(404);
  });

  it('"arrive" runs when the first person gets home, "leave" when the last one goes', async () => {
    const arrive = await create({ name: 'Welcome', trigger: { type: 'presence', event: 'arrive' }, actions: [on(id.hall!)] });
    await create({ name: 'Bye', trigger: { type: 'presence', event: 'leave' }, actions: [on(id.lamp!, false)] });
    // Nobody reports yet: the app says why it can't run.
    expect(arrive.problems).toEqual(['No phone reports arriving and leaving yet. Turn it on in the app: Settings → Arrive & leave.']);

    // Presence becoming known isn't an arrival.
    await report(PHONE_A, true);
    await report(PHONE_B, true);
    await engine.idle();
    expect(sent()).toEqual([]);

    // One of two leaves: still someone home.
    await report(PHONE_A, false);
    await engine.idle();
    expect(sent()).toEqual([]);
    // The last one leaves.
    await report(PHONE_B, false);
    await engine.idle();
    expect(sent()).toEqual(['lamp:{"on":false}']);
    // Reporting the same again changes nothing.
    await report(PHONE_B, false);
    await engine.idle();
    expect(sent()).toHaveLength(1);

    await report(PHONE_A, true);
    await engine.idle();
    expect(sent()).toEqual(['lamp:{"on":false}', 'hall:{"on":true}']);
    // A second person arriving isn't "the first".
    await report(PHONE_B, true);
    await engine.idle();
    expect(sent()).toHaveLength(2);
    expect((await api('GET', `/automations/${arrive.id}`)).body.problems).toEqual([]);
  });

  it('removing a phone is not a departure', async () => {
    await create({ trigger: { type: 'presence', event: 'leave' } });
    await report(PHONE_A, true);
    await api('DELETE', `/presence/phones/${PHONE_A}`);
    await engine.idle();
    expect(sent()).toEqual([]);
  });

  it('"someone home" and "nobody home" conditions', async () => {
    await create({
      name: 'Motion while away',
      trigger: { type: 'device', deviceId: id.pir, attribute: 'motion', op: 'eq', value: true },
      conditions: [{ type: 'presence', is: 'away' }],
    });
    // Unknown presence: the condition doesn't hold.
    await motion(true);
    await engine.idle();
    await motion(false);
    expect(sent()).toEqual([]);

    await report(PHONE_A, true);
    await motion(true);
    await engine.idle();
    await motion(false);
    expect(sent()).toEqual([]);

    await report(PHONE_A, false);
    await motion(true);
    await engine.idle();
    expect(sent()).toEqual(['hall:{"on":true}']);
  });
});
