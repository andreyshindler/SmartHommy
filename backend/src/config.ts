import { z } from 'zod';

const envSchema = z.object({
  NODE_ENV: z.enum(['development', 'production', 'test']).default('development'),
  HOST: z.string().default('0.0.0.0'),
  PORT: z.coerce.number().int().default(8080),
  LOG_LEVEL: z.enum(['fatal', 'error', 'warn', 'info', 'debug', 'trace']).default('info'),
  /** postgres://… in production, pglite://./data/db for local development. */
  DATABASE_URL: z.string().min(1).default('pglite://./data/db'),
  JWT_SECRET: z.string().min(32, 'JWT_SECRET must be at least 32 characters'),
  /** 32 random bytes, base64. Encrypts integration credentials at rest. */
  SECRETS_KEY: z.string().min(40, 'SECRETS_KEY must be 32 bytes, base64-encoded'),
  ADMIN_USERNAME: z.string().min(1).default('admin'),
  /** Output of `npm run hash-password`. */
  ADMIN_PASSWORD_HASH: z.string().startsWith('scrypt:', 'ADMIN_PASSWORD_HASH must come from `npm run hash-password`'),
  /** Comma-separated origins allowed for browser clients (the Android app does not need this). */
  CORS_ORIGINS: z.string().optional(),
  /** Default home time zone (IANA name) until one is set in the app. */
  TZ: z.string().optional(),
});

export type Config = z.infer<typeof envSchema>;

export function loadConfig(env: NodeJS.ProcessEnv = process.env): Config {
  const parsed = envSchema.safeParse(env);
  if (!parsed.success) {
    const issues = parsed.error.issues.map((i) => `  - ${i.path.join('.')}: ${i.message}`).join('\n');
    throw new Error(`Invalid configuration:\n${issues}\nSee backend/.env.example.`);
  }
  return parsed.data;
}
