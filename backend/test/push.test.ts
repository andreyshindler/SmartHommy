import { createPublicKey, createVerify, generateKeyPairSync, randomBytes } from 'node:crypto';
import type { FastifyInstance } from 'fastify';
import { afterAll, beforeAll, beforeEach, describe, expect, it } from 'vitest';
import { buildApp } from '../src/app.js';
import { loadConfig } from '../src/config.js';
import { hashPassword } from '../src/core/crypto.js';
import { openDb, type Db } from '../src/db/db.js';
import { migrate } from '../src/db/migrate.js';
import type { Fetch } from '../src/google/homegraph.js';
import { parseFirebaseConfig } from '../src/push/firebase.js';
import { FakeHome } from './fakeHome.js';

/** A trimmed google-services.json as the Firebase console gives it. */
const GOOGLE_SERVICES = {
  project_info: { project_number: '123456789012', project_id: 'smarthommy-push', storage_bucket: 'smarthommy-push.appspot.com' },
  client: [
    {
      client_info: { mobilesdk_app_id: '1:123456789012:android:other', android_client_info: { package_name: 'com.example.other' } },
      api_key: [{ current_key: 'other-key' }],
    },
    {
      client_info: { mobilesdk_app_id: '1:123456789012:android:abc123', android_client_info: { package_name: 'com.smarthommy.app' } },
      oauth_client: [],
      api_key: [{ current_key: 'AIzaTestKey' }],
    },
  ],
  configuration_version: '1',
};
const FIREBASE = { projectId: 'smarthommy-push', applicationId: '1:123456789012:android:abc123', apiKey: 'AIzaTestKey', senderId: '123456789012' };
const PHONE_TOKEN = 'phone-token-' + 'a'.repeat(140);

describe('Firebase settings', () => {
  it('reads the Android app from google-services.json, as JSON or base64', () => {
    expect(parseFirebaseConfig(JSON.stringify(GOOGLE_SERVICES))).toEqual(FIREBASE);
    expect(parseFirebaseConfig(Buffer.from(JSON.stringify(GOOGLE_SERVICES)).toString('base64'))).toEqual(FIREBASE);
  });

  it('explains what is wrong', () => {
    expect(() => parseFirebaseConfig('nope')).toThrow(/not JSON/);
    expect(() => parseFirebaseConfig(JSON.stringify({ ...GOOGLE_SERVICES, client: [GOOGLE_SERVICES.client[0]] }))).toThrow(
      /package name com\.smarthommy\.app/,
    );
    const noKey = structuredClone(GOOGLE_SERVICES);
    noKey.client[1]!.api_key = [];
    expect(() => parseFirebaseConfig(JSON.stringify(noKey))).toThrow(/missing apiKey/);
  });

  it('needs a service account to send', () => {
    const base = {
      JWT_SECRET: 'j'.repeat(40),
      SECRETS_KEY: randomBytes(32).toString('base64'),
      DATABASE_URL: 'postgres://x',
      ADMIN_PASSWORD_HASH: 'scrypt:x',
      FIREBASE_CONFIG_JSON: JSON.stringify(GOOGLE_SERVICES),
    };
    expect(() => loadConfig(base)).toThrow(/FIREBASE_SERVICE_ACCOUNT_JSON/);
    expect(() => loadConfig({ ...base, GOOGLE_SERVICE_ACCOUNT_JSON: '{}' })).not.toThrow();
  });
});

describe('push notifications', () => {
  let db: Db;
  let app: FastifyInstance;
  let auth: { authorization: string };
  const { privateKey, publicKey } = generateKeyPairSync('rsa', {
    modulusLength: 2048,
    privateKeyEncoding: { type: 'pkcs8', format: 'pem' },
    publicKeyEncoding: { type: 'spki', format: 'pem' },
  });
  const sent: { token: string; data: Record<string, string>; priority: string }[] = [];
  /** How FCM answers for a token; anything else is delivered. */
  const answers = new Map<string, { status: number; body: unknown }>();

  const fakeGoogle: Fetch = async (url, init) => {
    const json = (status: number, body: unknown) => ({ ok: status < 300, status, text: async () => JSON.stringify(body) });
    if (url === 'https://oauth2.googleapis.com/token') {
      const assertion = new URLSearchParams(init.body).get('assertion')!;
      const [h, p, sig] = assertion.split('.');
      const valid = createVerify('RSA-SHA256').update(`${h}.${p}`).verify(createPublicKey(publicKey), Buffer.from(sig!, 'base64url'));
      const claims = JSON.parse(Buffer.from(p!, 'base64url').toString());
      if (!valid || claims.scope !== 'https://www.googleapis.com/auth/firebase.messaging') return json(401, { error: 'invalid_grant' });
      return json(200, { access_token: 'fcm-token', expires_in: 3600 });
    }
    expect(url).toBe('https://fcm.googleapis.com/v1/projects/smarthommy-push/messages:send');
    expect(init.headers.authorization).toBe('Bearer fcm-token');
    const { message } = JSON.parse(init.body);
    const answer = answers.get(message.token);
    if (answer) return json(answer.status, answer.body);
    sent.push({ token: message.token, data: message.data, priority: message.android.priority });
    return json(200, { name: 'projects/smarthommy-push/messages/1' });
  };

  const register = (token: string, name = 'Pixel 9') =>
    app.inject({ method: 'POST', url: '/api/v1/push/devices', headers: auth, payload: { token, name } });

  beforeAll(async () => {
    db = await openDb(process.env.TEST_DATABASE_URL ?? 'pglite://memory');
    if (process.env.TEST_DATABASE_URL) await db.exec('DROP SCHEMA public CASCADE; CREATE SCHEMA public;');
    await migrate(db);
    const home = new FakeHome();
    app = await buildApp({
      db,
      jwtSecret: randomBytes(32).toString('hex'),
      secretsKey: randomBytes(32).toString('base64'),
      adminUsername: 'admin',
      adminPasswordHash: await hashPassword('pw'),
      integrations: [home.definition],
      push: { firebase: FIREBASE, serviceAccount: { client_email: 'sa@test.iam', private_key: privateKey }, fetch: fakeGoogle },
    });
    auth = { authorization: `Bearer ${app.jwt.sign({ sub: 'admin' })}` };
    await app.services.integrations.connect('fake', {});
  });

  afterAll(async () => {
    await app?.close();
    await db?.close();
  });

  beforeEach(async () => {
    sent.length = 0;
    answers.clear();
    await db.query('DELETE FROM push_devices');
    await db.query('DELETE FROM automations');
  });

  it('gives the app its Firebase settings and lists phones without their tokens', async () => {
    const empty = (await app.inject({ method: 'GET', url: '/api/v1/push', headers: auth })).json();
    expect(empty).toEqual({ configured: true, firebase: FIREBASE, devices: [] });

    const phone = await register(PHONE_TOKEN);
    expect(phone.statusCode).toBe(200);
    expect(phone.json()).toMatchObject({ name: 'Pixel 9', id: expect.stringMatching(/^[0-9a-f]{16}$/) });
    // Registering again (every app start) updates the same phone.
    await register(PHONE_TOKEN, 'Work phone');
    const listed = await app.inject({ method: 'GET', url: '/api/v1/push', headers: auth });
    expect(listed.json().devices).toEqual([expect.objectContaining({ id: phone.json().id, name: 'Work phone' })]);
    expect(listed.body).not.toContain(PHONE_TOKEN);

    expect((await app.inject({ method: 'GET', url: '/api/v1/push' })).statusCode).toBe(401);
  });

  it('sends a test to every phone, as a high-priority data message', async () => {
    const none = await app.inject({ method: 'POST', url: '/api/v1/push/test', headers: auth });
    expect(none.statusCode).toBe(400);
    expect(none.json().message).toMatch(/No phone has notifications turned on/);

    await register(PHONE_TOKEN);
    await register('tablet-token-' + 'b'.repeat(140), 'Tablet');
    const res = await app.inject({ method: 'POST', url: '/api/v1/push/test', headers: auth });
    expect(res.json()).toEqual({ sent: 2 });
    expect(sent[0]).toEqual({
      token: PHONE_TOKEN,
      data: { title: 'SmartHommy', body: 'Notifications work. Automations can now tell you things.', tag: 'test' },
      priority: 'HIGH',
    });
  });

  it('forgets phones that uninstalled the app, and reports other failures', async () => {
    const gone = 'gone-token-' + 'c'.repeat(140);
    await register(PHONE_TOKEN);
    await register(gone, 'Old phone');
    answers.set(gone, { status: 404, body: { error: { status: 'NOT_FOUND', details: [{ errorCode: 'UNREGISTERED' }] } } });
    expect((await app.inject({ method: 'POST', url: '/api/v1/push/test', headers: auth })).json()).toEqual({ sent: 1 });
    expect((await app.services.push.devices()).map((d) => d.name)).toEqual(['Pixel 9']);

    answers.set(PHONE_TOKEN, { status: 403, body: { error: { status: 'PERMISSION_DENIED', message: 'SenderId mismatch' } } });
    const failed = await app.inject({ method: 'POST', url: '/api/v1/push/test', headers: auth });
    expect(failed.statusCode).toBe(400);
    expect(failed.json().message).toMatch(/Firebase refused the message \(403\).*SenderId mismatch/);
    // A refusal that isn't about the token keeps the phone.
    expect(await app.services.push.devices()).toHaveLength(1);
  });

  it('a phone can remove itself, or be removed from another', async () => {
    const phone = (await register(PHONE_TOKEN)).json();
    await register('tablet-token-' + 'b'.repeat(140), 'Tablet');
    const self = await app.inject({ method: 'POST', url: '/api/v1/push/devices/unregister', headers: auth, payload: { token: PHONE_TOKEN } });
    expect(self.statusCode).toBe(204);
    const [tablet] = await app.services.push.devices();
    expect(tablet!.name).toBe('Tablet');
    expect((await app.inject({ method: 'DELETE', url: `/api/v1/push/devices/${tablet!.id}`, headers: auth })).statusCode).toBe(204);
    expect((await app.inject({ method: 'DELETE', url: `/api/v1/push/devices/${phone.id}`, headers: auth })).statusCode).toBe(404);
    expect(await app.services.push.devices()).toEqual([]);
  });

  it('automations can send a notification', async () => {
    const created = await app.inject({
      method: 'POST',
      url: '/api/v1/automations',
      headers: auth,
      payload: {
        name: 'Door left open',
        trigger: { type: 'time', at: '23:00' },
        actions: [{ type: 'notify', message: 'The front door is still open' }],
      },
    });
    expect(created.statusCode).toBe(201);
    // Nothing to send to yet: the app shows why.
    expect(created.json().problems).toEqual(['Sends a notification, but no phone has notifications turned on.']);
    const failedRun = await app.inject({ method: 'POST', url: `/api/v1/automations/${created.json().id}/run`, headers: auth });
    expect(failedRun.json()).toMatchObject({ ok: false, error: expect.stringMatching(/No phone has notifications turned on/) });

    await register(PHONE_TOKEN);
    const listed = await app.inject({ method: 'GET', url: `/api/v1/automations/${created.json().id}`, headers: auth });
    expect(listed.json().problems).toEqual([]);
    const run = await app.inject({ method: 'POST', url: `/api/v1/automations/${created.json().id}/run`, headers: auth });
    expect(run.json()).toMatchObject({ ok: true, steps: [{ action: 'notify', ok: true }] });
    // The title defaults to the automation's name; one notification per automation on the phone.
    expect(sent).toEqual([
      {
        token: PHONE_TOKEN,
        data: { title: 'Door left open', body: 'The front door is still open', tag: `automation:${created.json().id}` },
        priority: 'HIGH',
      },
    ]);
  });
});

describe('without push configured', () => {
  it('says so, and automations that notify show the problem', async () => {
    const db = await openDb('pglite://memory');
    await migrate(db);
    const home = new FakeHome();
    const app = await buildApp({
      db,
      jwtSecret: randomBytes(32).toString('hex'),
      secretsKey: randomBytes(32).toString('base64'),
      adminUsername: 'admin',
      adminPasswordHash: await hashPassword('pw'),
      integrations: [home.definition],
    });
    const auth = { authorization: `Bearer ${app.jwt.sign({ sub: 'admin' })}` };
    expect((await app.inject({ method: 'GET', url: '/api/v1/push', headers: auth })).json()).toEqual({
      configured: false,
      firebase: null,
      devices: [],
    });
    const reg = await app.inject({ method: 'POST', url: '/api/v1/push/devices', headers: auth, payload: { token: PHONE_TOKEN, name: 'Pixel' } });
    expect(reg.statusCode).toBe(400);
    const a = await app.inject({
      method: 'POST',
      url: '/api/v1/automations',
      headers: auth,
      payload: { name: 'Hello', trigger: { type: 'time', at: '08:00' }, actions: [{ type: 'notify', title: 'Hi', message: 'Morning' }] },
    });
    expect(a.json().problems).toEqual(['Sends a notification, but push notifications aren’t set up on the server.']);
    await app.close();
    await db.close();
  });
});
