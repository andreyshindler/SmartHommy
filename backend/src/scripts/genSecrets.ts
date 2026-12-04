import { randomBytes } from 'node:crypto';

/** Usage: npm run gen-secrets   → prints fresh JWT_SECRET, SECRETS_KEY and Google client lines for .env */
console.log(`JWT_SECRET=${randomBytes(48).toString('base64url')}`);
console.log(`SECRETS_KEY=${randomBytes(32).toString('base64')}`);
console.log('# Only for Google voice control: enter the same two values in the Google Home Developer Console');
console.log(`GOOGLE_CLIENT_ID=smarthommy-${randomBytes(6).toString('hex')}`);
console.log(`GOOGLE_CLIENT_SECRET=${randomBytes(32).toString('base64url')}`);
