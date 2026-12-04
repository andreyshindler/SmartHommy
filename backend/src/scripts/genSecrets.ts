import { randomBytes } from 'node:crypto';

/** Usage: npm run gen-secrets   → prints fresh JWT_SECRET and SECRETS_KEY lines for .env */
console.log(`JWT_SECRET=${randomBytes(48).toString('base64url')}`);
console.log(`SECRETS_KEY=${randomBytes(32).toString('base64')}`);
