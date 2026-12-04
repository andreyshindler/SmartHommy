import { timingSafeEqual } from 'node:crypto';
import type { Db } from '../db/db.js';
import { randomToken, sha256Hex, verifyPassword } from '../core/crypto.js';

export const ACCESS_TOKEN_TTL = '15m';
export const REFRESH_TOKEN_TTL_DAYS = 30;

/** Single-user auth: one admin account from the environment, rotating refresh tokens in the DB. */
export class AuthService {
  constructor(
    private readonly db: Db,
    private readonly username: string,
    private readonly passwordHash: string,
  ) {}

  async checkCredentials(username: string, password: string): Promise<boolean> {
    const a = Buffer.from(username);
    const b = Buffer.from(this.username);
    const userOk = a.length === b.length && timingSafeEqual(a, b);
    const passOk = await verifyPassword(password, this.passwordHash);
    return userOk && passOk;
  }

  async issueRefreshToken(): Promise<string> {
    const token = randomToken();
    await this.db.query(
      `INSERT INTO refresh_tokens (token_hash, expires_at) VALUES ($1, now() + ($2 || ' days')::interval)`,
      [sha256Hex(token), String(REFRESH_TOKEN_TTL_DAYS)],
    );
    await this.db.query('DELETE FROM refresh_tokens WHERE expires_at < now()');
    return token;
  }

  /** Consume a refresh token (single use). Returns a new one, or null if invalid/expired. */
  async rotateRefreshToken(token: string): Promise<string | null> {
    const rows = await this.db.query(
      'DELETE FROM refresh_tokens WHERE token_hash = $1 AND expires_at > now() RETURNING token_hash',
      [sha256Hex(token)],
    );
    if (rows.length === 0) return null;
    return this.issueRefreshToken();
  }

  async revokeRefreshToken(token: string): Promise<void> {
    await this.db.query('DELETE FROM refresh_tokens WHERE token_hash = $1', [sha256Hex(token)]);
  }
}
