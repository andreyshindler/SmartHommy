import { mkdir } from 'node:fs/promises';
import { loadConfig } from './config.js';
import { openDb } from './db/db.js';
import { migrate } from './db/migrate.js';
import { buildApp } from './app.js';
import { builtInIntegrations } from './integrations/registry.js';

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
    corsOrigins: config.CORS_ORIGINS?.split(',').map((s) => s.trim()).filter(Boolean),
    logger: {
      level: config.LOG_LEVEL,
      redact: ['req.headers.authorization', 'req.body.password', 'req.body.accessSecret'],
    },
  });
  if (applied.length) app.log.info({ applied }, 'Database migrations applied');

  await app.services.integrations.startAll();
  await app.services.automations.start();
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
