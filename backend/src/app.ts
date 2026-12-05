import Fastify, { type FastifyError, type FastifyInstance, type FastifyServerOptions } from 'fastify';
import cors from '@fastify/cors';
import jwt from '@fastify/jwt';
import rateLimit from '@fastify/rate-limit';
import websocket from '@fastify/websocket';
import { ZodError } from 'zod';
import type { Db } from './db/db.js';
import { EventBus } from './core/events.js';
import { SecretBox } from './core/crypto.js';
import type { IntegrationDefinition } from './integrations/types.js';
import { AuthService } from './services/auth.js';
import { BadRequestError, DeviceService, NotFoundError, RoomService } from './services/devices.js';
import { IntegrationManager } from './services/integrations.js';
import { SceneService } from './services/scenes.js';
import { AutomationService } from './services/automations.js';
import { SettingsService } from './services/settings.js';
import { authRoutes } from './routes/auth.js';
import { deviceRoutes } from './routes/devices.js';
import { roomRoutes } from './routes/rooms.js';
import { integrationRoutes } from './routes/integrations.js';
import { homeRoutes } from './routes/home.js';
import { wsRoutes } from './routes/ws.js';
import { bridgeRoutes } from './routes/bridge.js';
import { BridgeHub } from './bridge/hub.js';
import { automationRoutes } from './routes/automations.js';
import { googleApiRoutes, googlePublicRoutes } from './routes/google.js';
import { OAuthServer } from './google/oauth.js';
import { HomeGraphClient, type Fetch, type ServiceAccount } from './google/homegraph.js';
import { GoogleService } from './google/service.js';
import { FcmClient, type FirebaseAppConfig } from './push/firebase.js';
import { PushService } from './services/push.js';
import { pushRoutes } from './routes/push.js';
import { PresenceService } from './services/presence.js';
import { presenceRoutes } from './routes/presence.js';

export interface AppOptions {
  db: Db;
  jwtSecret: string;
  secretsKey: string;
  adminUsername: string;
  adminPasswordHash: string;
  integrations: IntegrationDefinition<any>[];
  corsOrigins?: string[];
  /** Schedules use this until a time zone is set in the app. Default: the server's. */
  defaultTimeZone?: string;
  /** Google voice control; off when not given. */
  /** Push notifications through Firebase Cloud Messaging. */
  push?: { firebase: FirebaseAppConfig; serviceAccount: ServiceAccount; fetch?: Fetch };
  google?: {
    clientId: string;
    clientSecret: string;
    projectId: string;
    /** Without it Google polls (QUERY) instead of receiving state changes, and new devices need a re-sync from Google. */
    serviceAccount?: ServiceAccount;
    unlockPin?: string;
    /** For tests: replaces calls to Google's APIs. */
    fetch?: Fetch;
  };
  logger?: FastifyServerOptions['logger'];
}

export interface Services {
  push: PushService;
  presence: PresenceService;
  bus: EventBus;
  auth: AuthService;
  devices: DeviceService;
  rooms: RoomService;
  integrations: IntegrationManager;
  scenes: SceneService;
  automations: AutomationService;
  settings: SettingsService;
  google: GoogleService | null;
  bridges: BridgeHub;
}

declare module 'fastify' {
  interface FastifyInstance {
    services: Services;
    authenticate: (req: import('fastify').FastifyRequest) => Promise<void>;
  }
}

export async function buildApp(opts: AppOptions): Promise<FastifyInstance> {
  const app = Fastify({ logger: opts.logger ?? false, trustProxy: true });

  const bus = new EventBus();
  const bridges = new BridgeHub(app.log);
  const devices = new DeviceService(opts.db, bus);
  const settings = new SettingsService(opts.db, opts.defaultTimeZone ?? Intl.DateTimeFormat().resolvedOptions().timeZone);
  const scenes = new SceneService(opts.db, bus, devices);
  const rooms = new RoomService(opts.db, bus);
  const presence = new PresenceService(opts.db, bus);
  const push = new PushService(
    opts.db,
    opts.push ? new FcmClient(opts.push.firebase.projectId, opts.push.serviceAccount, opts.push.fetch) : null,
    opts.push?.firebase ?? null,
    app.log,
  );
  const g = opts.google;
  const google = g
    ? new GoogleService(
        opts.db,
        bus,
        devices,
        rooms,
        scenes,
        new OAuthServer(opts.db, { clientId: g.clientId, clientSecret: g.clientSecret, projectId: g.projectId }),
        g.serviceAccount ? new HomeGraphClient(g.serviceAccount, g.fetch) : null,
        app.log,
        { unlockPin: g.unlockPin, integrationNames: Object.fromEntries(opts.integrations.map((i) => [i.id, i.displayName])) },
      )
    : null;
  const integrations = new IntegrationManager(opts.db, new SecretBox(opts.secretsKey), bus, devices, app.log, opts.integrations, bridges);
  const services: Services = {
    bus,
    auth: new AuthService(opts.db, opts.adminUsername, opts.adminPasswordHash),
    devices,
    rooms,
    integrations,
    bridges,
    scenes,
    automations: new AutomationService(opts.db, bus, devices, scenes, settings, app.log, push, presence, integrations),
    push,
    presence,
    settings,
    google,
  };
  app.decorate('services', services);

  await app.register(cors, { origin: opts.corsOrigins?.length ? opts.corsOrigins : false });
  await app.register(rateLimit, { global: false });
  await app.register(jwt, { secret: opts.jwtSecret });
  await app.register(websocket);

  app.decorate('authenticate', async (req) => {
    await req.jwtVerify();
  });

  app.setErrorHandler((err: FastifyError, req, reply) => {
    if (err instanceof ZodError) {
      return reply.status(400).send({
        error: 'bad_request',
        message: err.issues.map((i) => `${i.path.join('.') || 'body'}: ${i.message}`).join('; '),
      });
    }
    if (err instanceof NotFoundError) return reply.status(404).send({ error: 'not_found', message: err.message });
    if (err instanceof BadRequestError) return reply.status(400).send({ error: 'bad_request', message: err.message });
    if (err.name === 'UnsupportedCommandError') return reply.status(422).send({ error: 'unsupported', message: err.message });
    if (err.statusCode && err.statusCode < 500) {
      return reply.status(err.statusCode).send({ error: err.code ?? 'error', message: err.message });
    }
    req.log.error({ err }, 'Unhandled error');
    return reply.status(500).send({ error: 'internal', message: 'Internal server error' });
  });

  app.get('/health', async () => ({ ok: true }));

  await app.register(authRoutes, { prefix: '/api/v1' });
  await app.register(
    async (api) => {
      api.addHook('onRequest', app.authenticate);
      await api.register(homeRoutes);
      await api.register(deviceRoutes);
      await api.register(roomRoutes);
      await api.register(integrationRoutes);
      await api.register(automationRoutes);
      await api.register(googleApiRoutes);
      await api.register(pushRoutes);
      await api.register(presenceRoutes);
    },
    { prefix: '/api/v1' },
  );
  await app.register(wsRoutes, { prefix: '/api/v1' });
  await app.register(bridgeRoutes, { prefix: '/api/v1' });
  if (google) await app.register(googlePublicRoutes);

  app.addHook('onClose', async () => {
    services.automations.stop();
    services.google?.stop();
    await services.integrations.stopAll();
  });

  return app;
}
