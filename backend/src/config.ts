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
  /** Google voice control (see README "Google Assistant"): all three, or none. */
  GOOGLE_CLIENT_ID: z.string().min(1).optional(),
  GOOGLE_CLIENT_SECRET: z.string().min(32, 'GOOGLE_CLIENT_SECRET must be at least 32 characters (npm run gen-secrets)').optional(),
  GOOGLE_PROJECT_ID: z.string().regex(/^[a-z][a-z0-9-]{4,61}[a-z0-9]$/, 'GOOGLE_PROJECT_ID is the Google Cloud project id, e.g. smarthommy-12345').optional(),
  /** Service-account key JSON (or base64 of it) with access to the HomeGraph API: enables Report State and Request Sync. */
  GOOGLE_SERVICE_ACCOUNT_JSON: z.string().min(1).optional(),
  /** Unlocking locks by voice asks for this PIN; without it, Google can lock but not unlock. */
  GOOGLE_UNLOCK_PIN: z.string().regex(/^\d{4,12}$/, 'GOOGLE_UNLOCK_PIN must be 4–12 digits').optional(),
  /** google-services.json for the Android app from the Firebase console (JSON or base64): turns on push notifications. */
  FIREBASE_CONFIG_JSON: z.string().min(1).optional(),
  /** Service-account key allowed to send Firebase messages; defaults to GOOGLE_SERVICE_ACCOUNT_JSON. */
  FIREBASE_SERVICE_ACCOUNT_JSON: z.string().min(1).optional(),
}).superRefine((c, ctx) => {
  if (c.FIREBASE_CONFIG_JSON && !c.FIREBASE_SERVICE_ACCOUNT_JSON && !c.GOOGLE_SERVICE_ACCOUNT_JSON) {
    ctx.addIssue({
      code: 'custom',
      path: ['FIREBASE_SERVICE_ACCOUNT_JSON'],
      message: 'Push notifications need a service-account key: set FIREBASE_SERVICE_ACCOUNT_JSON (or GOOGLE_SERVICE_ACCOUNT_JSON)',
    });
  }
  const set = [c.GOOGLE_CLIENT_ID, c.GOOGLE_CLIENT_SECRET, c.GOOGLE_PROJECT_ID].filter(Boolean).length;
  if (set !== 0 && set !== 3) {
    ctx.addIssue({ code: 'custom', path: ['GOOGLE_CLIENT_ID'], message: 'Set GOOGLE_CLIENT_ID, GOOGLE_CLIENT_SECRET and GOOGLE_PROJECT_ID together' });
  }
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
