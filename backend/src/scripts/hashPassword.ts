import { createInterface } from 'node:readline/promises';
import { hashPassword } from '../core/crypto.js';

/** Usage: npm run hash-password   (prompts; or pass the password as the first argument) */
async function main() {
  let password = process.argv[2];
  if (!password) {
    const rl = createInterface({ input: process.stdin, output: process.stdout });
    password = await rl.question('Admin password: ');
    rl.close();
  }
  if (!password || password.length < 10) {
    console.error('Use a password of at least 10 characters.');
    process.exit(1);
  }
  console.log(`ADMIN_PASSWORD_HASH=${await hashPassword(password)}`);
}

void main();
