import { mkdir } from 'node:fs/promises';
import { loadConfig } from './config.js';
import { openDb } from './db/db.js';
import { migrate } from './db/migrate.js';
import { buildApp } from './app.js';
import { builtInIntegrations } from './integrations/registry.js';
import { parseServiceAccount } from './google/homegraph.js';
import { parseFirebaseConfig } from './push/firebase.js';

async function main() {
  const config = loadConfig();

  if (config.DATABASE_URL.startsWith('pglite://') && config.DATABASE_URL !== 'pglite://memory') {
    await mkdir(config.DATABASE_URL.slice('pglite://'.length), { recursive: true });
  }
  const db = await openDb(config.DATABASE_URL);
  const applied = await migrate(db);

  const app = await buildApp({
    db,
    jwtSecret: config.JWT_SECRET,
    secretsKey: config.SECRETS_KEY,
    adminUsername: config.ADMIN_USERNAME,
    adminPasswordHash: config.ADMIN_PASSWORD_HASH,
    integrations: builtInIntegrations,
    defaultTimeZone: config.TZ,
    google:
      config.GOOGLE_CLIENT_ID && config.GOOGLE_CLIENT_SECRET && config.GOOGLE_PROJECT_ID
        ? {
            clientId: config.GOOGLE_CLIENT_ID,
            clientSecret: config.GOOGLE_CLIENT_SECRET,
            projectId: config.GOOGLE_PROJECT_ID,
            serviceAccount: config.GOOGLE_SERVICE_ACCOUNT_JSON ? parseServiceAccount(config.GOOGLE_SERVICE_ACCOUNT_JSON) : undefined,
            unlockPin: config.GOOGLE_UNLOCK_PIN,
          }
        : undefined,
    push: config.FIREBASE_CONFIG_JSON
      ? {
          firebase: parseFirebaseConfig(config.FIREBASE_CONFIG_JSON),
          serviceAccount: config.FIREBASE_SERVICE_ACCOUNT_JSON
            ? parseServiceAccount(config.FIREBASE_SERVICE_ACCOUNT_JSON, 'FIREBASE_SERVICE_ACCOUNT_JSON')
            : parseServiceAccount(config.GOOGLE_SERVICE_ACCOUNT_JSON!),
        }
      : undefined,
    corsOrigins: config.CORS_ORIGINS?.split(',').map((s) => s.trim()).filter(Boolean),
    logger: {
      level: config.LOG_LEVEL,
      redact: [
        'req.headers.authorization',
        'req.body.password',
        'req.body.accessSecret',
        'req.body.client_secret',
        'req.body.code',
        'req.body.refresh_token',
        'req.body.token',
      ],
    },
  });
  if (applied.length) app.log.info({ applied }, 'Database migrations applied');

  await app.services.integrations.startAll();
  await app.services.automations.start();
  app.services.google?.start();
  if (app.services.google) {
    app.log.info({ reportState: app.services.google.reportsState }, 'Google voice control is on');
  }
  if (app.services.push.configured) app.log.info('Push notifications are on');
  await app.listen({ host: config.HOST, port: config.PORT });

  const shutdown = async (signal: string) => {
    app.log.info({ signal }, 'Shutting down');
    await app.close();
    await db.close();
    process.exit(0);
  };
  process.on('SIGINT', () => void shutdown('SIGINT'));
  process.on('SIGTERM', () => void shutdown('SIGTERM'));
}

main().catch((err) => {
  console.error(err instanceof Error ? err.message : err);
  process.exit(1);
});
