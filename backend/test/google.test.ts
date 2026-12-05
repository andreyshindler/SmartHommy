import { createPublicKey, createVerify, generateKeyPairSync, randomBytes } from 'node:crypto';
import type { FastifyInstance } from 'fastify';
import { afterAll, beforeAll, beforeEach, describe, expect, it } from 'vitest';
import { buildApp } from '../src/app.js';
import { loadConfig } from '../src/config.js';
import { hashPassword } from '../src/core/crypto.js';
import type { Device } from '../src/core/model.js';
import { openDb, type Db } from '../src/db/db.js';
import { migrate } from '../src/db/migrate.js';
import type { Fetch } from '../src/google/homegraph.js';
import { AGENT_USER_ID } from '../src/google/service.js';
import { GoogleError, spectrumToHex, stateFor, toCommands, toGoogleDevice } from '../src/google/traits.js';
import { FakeHome } from './fakeHome.js';

const PROJECT = 'smarthommy-test';
const REDIRECT = `https://oauth-redirect.googleusercontent.com/r/${PROJECT}`;
const CLIENT = { clientId: 'smarthommy-client', clientSecret: 'x'.repeat(40) };
const PIN = '4321';

const device = (over: Partial<Device>): Device => ({
  id: '00000000-0000-4000-8000-000000000001',
  integrationId: 'tuya',
  externalId: 'x',
  name: 'Thing',
  roomId: null,
  kind: 'light',
  capabilities: [],
  online: true,
  favourite: false,
  updatedAt: '',
  ...over,
});

describe('trait mapping', () => {
  const light = device({
    name: 'Ceiling',
    capabilities: [
      { type: 'OnOff', state: { on: true } },
      { type: 'Brightness', state: { brightness: 40 } },
      { type: 'ColorTemperature', state: { kelvin: 3000 }, range: { min: 2700, max: 6500 } },
      { type: 'ColorRgb', state: { hex: '#FF8000' } },
    ],
  });
  const thermostat = device({
    kind: 'thermostat',
    capabilities: [
      {
        type: 'Thermostat',
        state: { mode: 'heat', target: 21, ambient: 19.5 },
        range: { min: 5, max: 30, step: 0.5 },
        modes: ['off', 'heat'],
      },
    ],
  });
  const climate = device({
    kind: 'sensor',
    capabilities: [
      { type: 'Sensor', state: { kind: 'temperature', value: 22.4 } },
      { type: 'Sensor', state: { kind: 'humidity', value: 48.6 } },
      { type: 'Sensor', state: { kind: 'pm25', value: 12 } },
      { type: 'Sensor', state: { kind: 'battery', value: 90 } },
    ],
  });

  it('describes a colour light', () => {
    const g = toGoogleDevice(light, { roomName: 'Living room', willReportState: true, integrationName: 'Tuya Cloud' })!;
    expect(g.type).toBe('action.devices.types.LIGHT');
    expect(g.traits).toEqual([
      'action.devices.traits.OnOff',
      'action.devices.traits.Brightness',
      'action.devices.traits.ColorSetting',
    ]);
    expect(g.attributes).toEqual({ colorModel: 'rgb', colorTemperatureRange: { temperatureMinK: 2700, temperatureMaxK: 6500 } });
    expect(g.roomHint).toBe('Living room');
    expect(g.name.name).toBe('Ceiling');
    expect(stateFor(light)).toEqual({ online: true, on: true, brightness: 40, color: { spectrumRgb: 0xff8000 } });
  });

  it('describes a thermostat and read-only sensors', () => {
    const t = toGoogleDevice(thermostat, { willReportState: false })!;
    expect(t.type).toBe('action.devices.types.THERMOSTAT');
    expect(t.attributes).toMatchObject({
      availableThermostatModes: ['off', 'heat'],
      thermostatTemperatureUnit: 'C',
      thermostatTemperatureRange: { minThresholdCelsius: 5, maxThresholdCelsius: 30 },
    });
    expect(stateFor(thermostat)).toEqual({
      online: true,
      thermostatMode: 'heat',
      thermostatTemperatureSetpoint: 21,
      thermostatTemperatureAmbient: 19.5,
    });

    const c = toGoogleDevice(climate, { willReportState: true })!;
    expect(c.traits).toEqual([
      'action.devices.traits.TemperatureControl',
      'action.devices.traits.HumiditySetting',
      'action.devices.traits.SensorState',
    ]);
    expect(c.attributes).toMatchObject({ queryOnlyTemperatureControl: true, queryOnlyHumiditySetting: true });
    expect(stateFor(climate)).toEqual({
      online: true,
      temperatureAmbientCelsius: 22.4,
      humidityAmbientPercent: 49,
      currentSensorStateData: [{ name: 'PM2.5', rawValue: 12 }],
    });
  });

  it('leaves out devices Google could do nothing with', () => {
    const motionOnly = device({ kind: 'sensor', capabilities: [{ type: 'Sensor', state: { kind: 'motion', value: true } }] });
    expect(toGoogleDevice(motionOnly, { willReportState: true })).toBeNull();
    expect(toGoogleDevice(device({ kind: 'camera', capabilities: [{ type: 'OnOff', state: { on: true } }] }), { willReportState: true })).toBeNull();
  });

  it('translates commands, refusing what the device cannot do', () => {
    const C = 'action.devices.commands.';
    expect(toCommands(light, C + 'ColorAbsolute', { color: { temperature: 4000 } })).toEqual([
      { capability: 'ColorTemperature', params: { kelvin: 4000 } },
    ]);
    expect(toCommands(light, C + 'ColorAbsolute', { color: { spectrumRGB: 0x00ff7f } })).toEqual([
      { capability: 'ColorRgb', params: { hex: '#00FF7F' } },
    ]);
    expect(() => toCommands(light, C + 'ColorAbsolute', { color: { temperature: 9000 } })).toThrow(new GoogleError('valueOutOfRange'));
    expect(toCommands(thermostat, C + 'ThermostatTemperatureSetpoint', { thermostatTemperatureSetpoint: 21.3 })).toEqual([
      { capability: 'Thermostat', params: { target: 21.5 } },
    ]);
    expect(() => toCommands(thermostat, C + 'ThermostatSetMode', { thermostatMode: 'cool' })).toThrow(new GoogleError('notSupported'));
    // "Turn off the heating": a thermostat without OnOff switches through its mode.
    expect(toCommands(thermostat, C + 'OnOff', { on: false })).toEqual([{ capability: 'Thermostat', params: { mode: 'off' } }]);
    expect(toCommands(thermostat, C + 'OnOff', { on: true })).toEqual([{ capability: 'Thermostat', params: { mode: 'heat' } }]);
    expect(() => toCommands(climate, C + 'OnOff', { on: true })).toThrow(new GoogleError('functionNotSupported'));
    expect(spectrumToHex(0x0000ff)).toBe('#0000FF');
  });
});

describe('Google voice control', () => {
  let db: Db;
  let app: FastifyInstance;
  let home: FakeHome;
  let auth: { authorization: string };
  let id: Record<string, string>;
  const { privateKey, publicKey } = generateKeyPairSync('rsa', {
    modulusLength: 2048,
    privateKeyEncoding: { type: 'pkcs8', format: 'pem' },
    publicKeyEncoding: { type: 'spki', format: 'pem' },
  });
  /** Calls to Home Graph (after the service account signed in). */
  const homegraph: { url: string; body: any }[] = [];
  let tokenRequests = 0;

  const fakeGoogle: Fetch = async (url, init) => {
    const json = (status: number, body: unknown) => ({ ok: status < 300, status, text: async () => JSON.stringify(body) });
    if (url === 'https://oauth2.googleapis.com/token') {
      tokenRequests++;
      const assertion = new URLSearchParams(init.body).get('assertion')!;
      const [h, p, sig] = assertion.split('.');
      const valid = createVerify('RSA-SHA256').update(`${h}.${p}`).verify(createPublicKey(publicKey), Buffer.from(sig!, 'base64url'));
      const claims = JSON.parse(Buffer.from(p!, 'base64url').toString());
      if (!valid || claims.scope !== 'https://www.googleapis.com/auth/homegraph' || claims.iss !== 'sa@test.iam') {
        return json(401, { error: 'invalid_grant' });
      }
      return json(200, { access_token: 'hg-token', expires_in: 3600 });
    }
    expect(init.headers.authorization).toBe('Bearer hg-token');
    homegraph.push({ url, body: JSON.parse(init.body) });
    return json(200, {});
  };

  const google = () => app.services.google!;
  /** Sign-ins are rate-limited per client address: give each one its own. */
  let client = 0;
  const form = () => ({ 'content-type': 'application/x-www-form-urlencoded', 'x-forwarded-for': `10.0.0.${++client}` });
  const settle = (ms = 30) => new Promise((r) => setTimeout(r, ms));

  async function link(): Promise<{ access_token: string; refresh_token: string }> {
    const login = await app.inject({
      method: 'POST',
      url: '/oauth/authorize',
      headers: form(),
      payload: new URLSearchParams({
        client_id: CLIENT.clientId,
        redirect_uri: REDIRECT,
        response_type: 'code',
        state: 'xyz',
        username: 'admin',
        password: 'pw',
      }).toString(),
    });
    expect(login.statusCode).toBe(302);
    const location = new URL(login.headers.location as string);
    expect(location.origin + location.pathname).toBe(REDIRECT);
    expect(location.searchParams.get('state')).toBe('xyz');
    const res = await token({ grant_type: 'authorization_code', code: location.searchParams.get('code')!, redirect_uri: REDIRECT });
    expect(res.statusCode).toBe(200);
    return res.json();
  }

  const token = (form: Record<string, string>, basic = false) =>
    app.inject({
      method: 'POST',
      url: '/oauth/token',
      headers: {
        'content-type': 'application/x-www-form-urlencoded',
        ...(basic ? { authorization: `Basic ${Buffer.from(`${CLIENT.clientId}:${CLIENT.clientSecret}`).toString('base64')}` } : {}),
      },
      payload: new URLSearchParams(basic ? form : { client_id: CLIENT.clientId, client_secret: CLIENT.clientSecret, ...form }).toString(),
    });

  const fulfill = async (accessToken: string, intent: string, payload?: unknown) => {
    const res = await app.inject({
      method: 'POST',
      url: '/google/fulfillment',
      headers: { authorization: `Bearer ${accessToken}` },
      payload: { requestId: 'req-1', inputs: [{ intent: `action.devices.${intent}`, ...(payload ? { payload } : {}) }] },
    });
    return { status: res.statusCode, body: res.json() };
  };

  const execute = (accessToken: string, ids: string[], command: string, params: unknown, challenge?: unknown) =>
    fulfill(accessToken, 'EXECUTE', {
      commands: [
        {
          devices: ids.map((i) => ({ id: i })),
          execution: [{ command: `action.devices.commands.${command}`, params, ...(challenge ? { challenge } : {}) }],
        },
      ],
    });

  beforeAll(async () => {
    db = await openDb(process.env.TEST_DATABASE_URL ?? 'pglite://memory');
    if (process.env.TEST_DATABASE_URL) await db.exec('DROP SCHEMA public CASCADE; CREATE SCHEMA public;');
    await migrate(db);
    home = new FakeHome([
      {
        externalId: 'door',
        name: 'Front door',
        kind: 'lock',
        online: true,
        capabilities: [{ type: 'Lock', state: { locked: true } }],
      },
      { externalId: 'garage', name: 'Garage plug', kind: 'plug', online: false, capabilities: [{ type: 'OnOff', state: { on: false } }] },
    ]);
    app = await buildApp({
      db,
      jwtSecret: randomBytes(32).toString('hex'),
      secretsKey: randomBytes(32).toString('base64'),
      adminUsername: 'admin',
      adminPasswordHash: await hashPassword('pw'),
      integrations: [home.definition],
      google: {
        ...CLIENT,
        projectId: PROJECT,
        serviceAccount: { client_email: 'sa@test.iam', private_key: privateKey },
        unlockPin: PIN,
        fetch: fakeGoogle,
      },
    });
    auth = { authorization: `Bearer ${app.jwt.sign({ sub: 'admin' })}` };
    await app.services.integrations.connect('fake', {});
    id = Object.fromEntries((await app.services.devices.list()).map((d) => [d.externalId, d.id]));
    google().reportDelayMs = 5;
    google().syncDelayMs = 5;
    google().start();
  });

  afterAll(async () => {
    await app?.close();
    await db?.close();
  });

  beforeEach(async () => {
    await google().unlink();
    await google().updateSettings({ hiddenDeviceIds: [], hiddenSceneIds: [] });
    await db.query('DELETE FROM scenes');
    await settle();
    homegraph.length = 0;
    home.commands.length = 0;
  });

  describe('account linking', () => {
    it('shows a sign-in page only for Google’s redirect', async () => {
      const ok = await app.inject({
        method: 'GET',
        url: `/oauth/authorize?client_id=${CLIENT.clientId}&redirect_uri=${encodeURIComponent(REDIRECT)}&response_type=code&state=%22%3E%3Cscript%3E`,
      });
      expect(ok.statusCode).toBe(200);
      expect(ok.headers['content-type']).toContain('text/html');
      expect(ok.headers['content-security-policy']).toContain("frame-ancestors 'none'");
      expect(ok.body).toContain('Link with Google');
      expect(ok.body).toContain('value="&quot;&gt;&lt;script&gt;"');
      expect(ok.body).not.toContain('"><script>');

      const evil = await app.inject({
        method: 'GET',
        url: `/oauth/authorize?client_id=${CLIENT.clientId}&redirect_uri=${encodeURIComponent('https://evil.example/r/' + PROJECT)}&response_type=code`,
      });
      expect(evil.statusCode).toBe(400);
      const otherProject = await app.inject({
        method: 'GET',
        url: `/oauth/authorize?client_id=${CLIENT.clientId}&redirect_uri=${encodeURIComponent('https://oauth-redirect.googleusercontent.com/r/someone-else')}&response_type=code`,
      });
      expect(otherProject.statusCode).toBe(400);
    });

    it('refuses a wrong password without issuing a code', async () => {
      const res = await app.inject({
        method: 'POST',
        url: '/oauth/authorize',
        headers: form(),
        payload: `client_id=${CLIENT.clientId}&redirect_uri=${encodeURIComponent(REDIRECT)}&response_type=code&username=admin&password=nope`,
      });
      expect(res.statusCode).toBe(401);
      expect(res.body).toContain('Wrong username or password');
      expect(res.headers.location).toBeUndefined();
    });

    it('exchanges a code once, refreshes, and authenticates the client', async () => {
      const tokens = await link();
      expect(tokens).toMatchObject({ token_type: 'Bearer', expires_in: 3600 });
      expect(tokens.refresh_token).toBeTruthy();
      const status = (await app.inject({ method: 'GET', url: '/api/v1/google', headers: auth })).json();
      expect(status).toMatchObject({ configured: true, linked: true, unlockByVoice: true });
      // The motion-only sensor has nothing Google can show.
      expect(status.unsupportedDeviceIds).toEqual([id.pir]);

      const refreshed = await token({ grant_type: 'refresh_token', refresh_token: tokens.refresh_token }, true);
      expect(refreshed.statusCode).toBe(200);
      expect(refreshed.json().access_token).not.toBe(tokens.access_token);
      expect((await fulfill(refreshed.json().access_token, 'SYNC')).status).toBe(200);

      const wrongSecret = await app.inject({
        method: 'POST',
        url: '/oauth/token',
        headers: { 'content-type': 'application/x-www-form-urlencoded' },
        payload: `grant_type=refresh_token&refresh_token=${tokens.refresh_token}&client_id=${CLIENT.clientId}&client_secret=wrong`,
      });
      expect(wrongSecret.statusCode).toBe(401);
      expect(wrongSecret.json().error).toBe('invalid_client');
      expect((await token({ grant_type: 'refresh_token', refresh_token: 'made-up' })).json().error).toBe('invalid_grant');
      expect((await token({ grant_type: 'password' })).json().error).toBe('unsupported_grant_type');
    });

    it('does not accept a code twice', async () => {
      const login = await app.inject({
        method: 'POST',
        url: '/oauth/authorize',
        headers: form(),
        payload: `client_id=${CLIENT.clientId}&redirect_uri=${encodeURIComponent(REDIRECT)}&response_type=code&username=admin&password=pw`,
      });
      const code = new URL(login.headers.location as string).searchParams.get('code')!;
      expect((await token({ grant_type: 'authorization_code', code })).statusCode).toBe(200);
      const again = await token({ grant_type: 'authorization_code', code });
      expect(again.statusCode).toBe(400);
      expect(again.json().error).toBe('invalid_grant');
    });

    it('needs a valid access token for fulfillment', async () => {
      expect((await fulfill('nope', 'SYNC')).status).toBe(401);
      const jwtForApp = await app.inject({ method: 'POST', url: '/google/fulfillment', headers: auth, payload: {} });
      expect(jwtForApp.statusCode).toBe(401);
    });
  });

  describe('intents', () => {
    it('SYNC lists devices Google can use, rooms and scenes, minus hidden ones', async () => {
      const { access_token } = await link();
      const room = await app.services.rooms.create({ name: 'Hall' });
      await app.services.devices.update(id.hall!, { roomId: room.id });
      const scene = await app.services.scenes.create({ name: 'Movie night', actions: [{ deviceId: id.lamp!, command: { capability: 'OnOff', params: { on: true } } }] });

      const { body } = await fulfill(access_token, 'SYNC');
      expect(body.requestId).toBe('req-1');
      expect(body.payload.agentUserId).toBe(AGENT_USER_ID);
      const byName = Object.fromEntries(body.payload.devices.map((d: any) => [d.name.name, d]));
      expect(Object.keys(byName).sort()).toEqual(['Bedroom sensor', 'Floor lamp', 'Front door', 'Garage plug', 'Hall light', 'Movie night']);
      expect(byName['Hall light']).toMatchObject({ type: 'action.devices.types.LIGHT', roomHint: 'Hall', willReportState: true });
      expect(byName['Movie night']).toMatchObject({ id: `scene:${scene.id}`, type: 'action.devices.types.SCENE', attributes: { sceneReversible: false } });
      expect(byName['Front door'].traits).toEqual(['action.devices.traits.LockUnlock']);

      await app.inject({ method: 'PATCH', url: '/api/v1/google', headers: auth, payload: { hiddenDeviceIds: [id.hall], hiddenSceneIds: [scene.id] } });
      const names = (await fulfill(access_token, 'SYNC')).body.payload.devices.map((d: any) => d.name.name);
      expect(names).not.toContain('Hall light');
      expect(names).not.toContain('Movie night');
      // Hidden devices can't be queried or controlled either.
      const q = await fulfill(access_token, 'QUERY', { devices: [{ id: id.hall }] });
      expect(q.body.payload.devices[id.hall!]).toMatchObject({ status: 'ERROR', errorCode: 'deviceNotFound' });
    });

    it('QUERY returns current states', async () => {
      const { access_token } = await link();
      await home.report('temp', [{ type: 'Sensor', state: { kind: 'temperature', value: 19.5 } }]);
      const { body } = await fulfill(access_token, 'QUERY', { devices: [{ id: id.lamp }, { id: id.temp }, { id: id.garage }] });
      expect(body.payload.devices[id.lamp!]).toEqual({ online: true, on: false, brightness: 50, status: 'SUCCESS' });
      expect(body.payload.devices[id.temp!]).toEqual({ online: true, temperatureAmbientCelsius: 19.5, status: 'SUCCESS' });
      expect(body.payload.devices[id.garage!]).toMatchObject({ online: false, on: false });
    });

    it('EXECUTE controls devices and reports each result', async () => {
      const { access_token } = await link();
      const { body } = await execute(access_token, [id.lamp!, id.hall!, id.garage!, id.temp!], 'OnOff', { on: true });
      const results = body.payload.commands;
      expect(results).toContainEqual({ ids: [id.lamp], status: 'SUCCESS', states: { online: true, on: true, brightness: 50 } });
      expect(results).toContainEqual({ ids: [id.hall], status: 'SUCCESS', states: { online: true, on: true } });
      expect(results).toContainEqual({ ids: [id.garage], status: 'OFFLINE', errorCode: 'deviceOffline' });
      expect(results).toContainEqual({ ids: [id.temp], status: 'ERROR', errorCode: 'functionNotSupported' });
      expect(home.commands.map((c) => c.externalId).sort()).toEqual(['hall', 'lamp']);

      const dim = await execute(access_token, [id.lamp!], 'BrightnessAbsolute', { brightness: 30 });
      expect(dim.body.payload.commands[0].states.brightness).toBe(30);

      home.failing.add('hall');
      const failed = await execute(access_token, [id.hall!], 'OnOff', { on: false });
      expect(failed.body.payload.commands[0]).toEqual({ ids: [id.hall], status: 'ERROR', errorCode: 'hardError' });
      home.failing.clear();

      const unknown = await execute(access_token, ['00000000-0000-4000-8000-00000000dead'], 'OnOff', { on: true });
      expect(unknown.body.payload.commands[0].errorCode).toBe('deviceNotFound');
    });

    it('locks freely but asks for the PIN to unlock', async () => {
      const { access_token } = await link();
      const door = id.door!;
      expect((await execute(access_token, [door], 'LockUnlock', { lock: true })).body.payload.commands[0].status).toBe('SUCCESS');

      const ask = await execute(access_token, [door], 'LockUnlock', { lock: false });
      expect(ask.body.payload.commands[0]).toEqual({ ids: [door], status: 'ERROR', errorCode: 'challengeNeeded', challengeNeeded: { type: 'pinNeeded' } });
      const wrong = await execute(access_token, [door], 'LockUnlock', { lock: false }, { pin: '0000' });
      expect(wrong.body.payload.commands[0].challengeNeeded).toEqual({ type: 'challengeFailedPinNeeded' });
      expect(home.commands.filter((c) => c.cmd.capability === 'Lock').map((c) => c.cmd.params)).toEqual([{ locked: true }]);

      const right = await execute(access_token, [door], 'LockUnlock', { lock: false }, { pin: PIN });
      expect(right.body.payload.commands[0]).toMatchObject({ status: 'SUCCESS', states: { isLocked: false } });
    });

    it('activates scenes', async () => {
      const { access_token } = await link();
      const scene = await app.services.scenes.create({
        name: 'Evening',
        actions: [
          { deviceId: id.lamp!, command: { capability: 'Brightness', params: { brightness: 20 } } },
          { deviceId: id.hall!, command: { capability: 'OnOff', params: { on: true } } },
        ],
      });
      const { body } = await execute(access_token, [`scene:${scene.id}`], 'ActivateScene', { deactivate: false });
      expect(body.payload.commands[0]).toMatchObject({ status: 'SUCCESS' });
      expect(home.commands.map((c) => c.externalId).sort()).toEqual(['hall', 'lamp']);
    });

    it('DISCONNECT revokes the link', async () => {
      const tokens = await link();
      expect(await fulfill(tokens.access_token, 'DISCONNECT')).toEqual({ status: 200, body: {} });
      expect((await fulfill(tokens.access_token, 'SYNC')).status).toBe(401);
      expect((await token({ grant_type: 'refresh_token', refresh_token: tokens.refresh_token })).json().error).toBe('invalid_grant');
      expect((await app.inject({ method: 'GET', url: '/api/v1/google', headers: auth })).json().linked).toBe(false);
    });
  });

  describe('Report State and Request Sync', () => {
    const reports = () => homegraph.filter((c) => c.url.endsWith('devices:reportStateAndNotification'));
    const syncs = () => homegraph.filter((c) => c.url.endsWith('devices:requestSync'));

    it('reports changes once linked, once per change, never for hidden devices', async () => {
      await home.report('lamp', [
        { type: 'OnOff', state: { on: true } },
        { type: 'Brightness', state: { brightness: 11 } },
      ]);
      await settle();
      expect(reports()).toEqual([]); // not linked yet

      await link();
      await home.report('hall', [{ type: 'OnOff', state: { on: false } }]);
      await home.report('lamp', [
        { type: 'OnOff', state: { on: true } },
        { type: 'Brightness', state: { brightness: 70 } },
      ]);
      await settle();
      expect(reports()).toHaveLength(1);
      expect(reports()[0]!.body).toMatchObject({
        agentUserId: AGENT_USER_ID,
        payload: { devices: { states: { [id.hall!]: { online: true, on: false }, [id.lamp!]: { online: true, on: true, brightness: 70 } } } },
      });
      expect(tokenRequests).toBeGreaterThan(0);

      // A change Google can't see (motion) leaves its state the same, so nothing is sent.
      await home.report('lamp', [
        { type: 'OnOff', state: { on: true } },
        { type: 'Brightness', state: { brightness: 70 } },
        { type: 'Sensor', state: { kind: 'motion', value: true } },
      ]);
      await home.report('pir', [{ type: 'Sensor', state: { kind: 'motion', value: true } }]);
      await settle();
      expect(reports()).toHaveLength(1);

      await google().updateSettings({ hiddenDeviceIds: [id.hall!] });
      await home.report('hall', [{ type: 'OnOff', state: { on: true } }]);
      await settle();
      expect(reports()).toHaveLength(1);
    });

    it('asks Google to sync after devices or scenes change', async () => {
      await link();
      homegraph.length = 0;
      await app.services.devices.update(id.lamp!, { name: 'Reading lamp' });
      await app.services.scenes.create({ name: 'Away', actions: [{ deviceId: id.lamp!, command: { capability: 'OnOff', params: { on: false } } }] });
      await settle();
      expect(syncs()).toEqual([{ url: 'https://homegraph.googleapis.com/v1/devices:requestSync', body: { agentUserId: AGENT_USER_ID, async: true } }]);
      await app.services.devices.update(id.lamp!, { name: null });

      // A renamed room changes the room hint.
      const room = await app.services.rooms.create({ name: 'Study' });
      await settle();
      homegraph.length = 0;
      await app.services.rooms.update(room.id, { name: 'Office' });
      await settle();
      expect(syncs()).toHaveLength(1);
      await app.services.rooms.remove(room.id);

      const manual = await app.inject({ method: 'POST', url: '/api/v1/google/sync', headers: auth });
      expect(manual.statusCode).toBe(200);
    });

    it('the app can unlink', async () => {
      const tokens = await link();
      const res = await app.inject({ method: 'DELETE', url: '/api/v1/google/link', headers: auth });
      expect(res.statusCode).toBe(204);
      expect((await fulfill(tokens.access_token, 'QUERY', { devices: [] })).status).toBe(401);
      const sync = await app.inject({ method: 'POST', url: '/api/v1/google/sync', headers: auth });
      expect(sync.json().message).toBe('Link SmartHommy in the Google Home app first');
    });
  });
});

describe('without Google configured', () => {
  it('has no public Google endpoints and says so to the app', async () => {
    const db = await openDb('pglite://memory');
    await migrate(db);
    const app = await buildApp({
      db,
      jwtSecret: randomBytes(32).toString('hex'),
      secretsKey: randomBytes(32).toString('base64'),
      adminUsername: 'admin',
      adminPasswordHash: await hashPassword('pw'),
      integrations: [],
    });
    const auth = { authorization: `Bearer ${app.jwt.sign({ sub: 'admin' })}` };
    expect((await app.inject({ method: 'GET', url: '/oauth/authorize' })).statusCode).toBe(404);
    expect((await app.inject({ method: 'POST', url: '/google/fulfillment', payload: {} })).statusCode).toBe(404);
    expect((await app.inject({ method: 'GET', url: '/api/v1/google', headers: auth })).json()).toMatchObject({ configured: false });
    await app.close();
    await db.close();
  });

  it('needs the three Google settings together', () => {
    const base = {
      JWT_SECRET: 'j'.repeat(40),
      SECRETS_KEY: randomBytes(32).toString('base64'),
      ADMIN_PASSWORD_HASH: 'scrypt:1:1:1:a:b',
    };
    expect(() => loadConfig({ ...base, GOOGLE_CLIENT_ID: 'x' })).toThrow(/together/);
    expect(loadConfig({ ...base, GOOGLE_CLIENT_ID: 'x', GOOGLE_CLIENT_SECRET: 's'.repeat(40), GOOGLE_PROJECT_ID: 'my-home-123' }).GOOGLE_PROJECT_ID).toBe(
      'my-home-123',
    );
  });
});
