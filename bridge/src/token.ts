import { randomBytes } from 'node:crypto';
import { mkdir, readFile, writeFile } from 'node:fs/promises';
import { dirname } from 'node:path';

export const TOKEN_PATTERN = /^[A-Za-z0-9_-]{32,128}$/;

/**
 * The bridge's token: BRIDGE_TOKEN if set, else the one saved in the data folder,
 * else a new one, saved there. Pasting it into SmartHommy pairs the bridge.
 */
export async function loadToken(file: string, fromEnv?: string): Promise<string> {
  if (fromEnv) {
    if (!TOKEN_PATTERN.test(fromEnv)) throw new Error('BRIDGE_TOKEN must be 32–128 letters, digits, - or _');
    return fromEnv;
  }
  try {
    const saved = (await readFile(file, 'utf8')).trim();
    if (TOKEN_PATTERN.test(saved)) return saved;
  } catch {
    // None yet.
  }
  const token = randomBytes(32).toString('base64url');
  await mkdir(dirname(file), { recursive: true });
  await writeFile(file, `${token}\n`, { mode: 0o600 });
  return token;
}
