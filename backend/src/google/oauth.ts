import { randomUUID, timingSafeEqual } from 'node:crypto';
import type { Db } from '../db/db.js';
import { randomToken, sha256Hex } from '../core/crypto.js';

export const CODE_TTL_SECONDS = 300;
export const ACCESS_TTL_SECONDS = 3600;

export interface OAuthClient {
  clientId: string;
  clientSecret: string;
  /** Google project id: redirects are only allowed to Google's account-linking pages for it. */
  projectId: string;
}

export interface TokenResponse {
  token_type: 'Bearer';
  access_token: string;
  refresh_token?: string;
  expires_in: number;
}

/** OAuth errors as RFC 6749 names them; the token endpoint returns `{ error }` with status 400 (401 for the client). */
export class OAuthError extends Error {
  constructor(
    readonly error: 'invalid_request' | 'invalid_client' | 'invalid_grant' | 'unsupported_grant_type',
    message: string,
  ) {
    super(message);
  }
}

const safeEqual = (a: string, b: string) => {
  const x = Buffer.from(a);
  const y = Buffer.from(b);
  return x.length === y.length && timingSafeEqual(x, y);
};

/**
 * The OAuth 2.0 authorization-code flow Google uses to link a SmartHommy home
 * (https://developers.home.google.com/cloud-to-cloud/project/authorization).
 * One client (Google), one user (the admin). Refresh tokens last until revoked.
 */
export class OAuthServer {
  now: () => Date = () => new Date();

  constructor(
    private readonly db: Db,
    readonly client: OAuthClient,
  ) {}

  /** Google's account-linking pages for this project; nothing else may receive a code. */
  isAllowedRedirect(uri: string): boolean {
    const id = encodeURIComponent(this.client.projectId);
    return (
      uri === `https://oauth-redirect.googleusercontent.com/r/${id}` ||
      uri === `https://oauth-redirect-sandbox.googleusercontent.com/r/${id}`
    );
  }

  /** Throws if the authorize request isn't from our client to an allowed redirect. */
  checkAuthorizeRequest(p: { client_id?: string; redirect_uri?: string; response_type?: string }): void {
    if (!p.client_id || !safeEqual(p.client_id, this.client.clientId)) throw new OAuthError('invalid_client', 'Unknown client');
    if (!p.redirect_uri || !this.isAllowedRedirect(p.redirect_uri)) throw new OAuthError('invalid_request', 'Redirect not allowed');
    if (p.response_type !== 'code') throw new OAuthError('invalid_request', 'Only response_type=code is supported');
  }

  async issueCode(redirectUri: string): Promise<string> {
    const code = randomToken();
    await this.db.query('DELETE FROM oauth_codes WHERE expires_at < $1', [this.now()]);
    await this.db.query('INSERT INTO oauth_codes (code_hash, client_id, redirect_uri, expires_at) VALUES ($1, $2, $3, $4)', [
      sha256Hex(code),
      this.client.clientId,
      redirectUri,
      new Date(this.now().getTime() + CODE_TTL_SECONDS * 1000),
    ]);
    return code;
  }

  checkClient(clientId: string | undefined, clientSecret: string | undefined): void {
    if (!clientId || !clientSecret || !safeEqual(clientId, this.client.clientId) || !safeEqual(clientSecret, this.client.clientSecret)) {
      throw new OAuthError('invalid_client', 'Client authentication failed');
    }
  }

  /** grant_type=authorization_code: the code is used up; a new grant (link) is created. */
  async exchangeCode(code: string, redirectUri: string | undefined): Promise<TokenResponse> {
    const [row] = await this.db.query<{ redirect_uri: string; expires_at: Date | string }>(
      'DELETE FROM oauth_codes WHERE code_hash = $1 RETURNING redirect_uri, expires_at',
      [sha256Hex(code)],
    );
    if (!row || new Date(row.expires_at) < this.now()) throw new OAuthError('invalid_grant', 'Code is invalid or expired');
    if (redirectUri !== undefined && redirectUri !== row.redirect_uri) throw new OAuthError('invalid_grant', 'Redirect does not match');
    const refresh = randomToken();
    const grantId = randomUUID();
    await this.db.query('INSERT INTO oauth_grants (id, client_id, refresh_token_hash, last_used_at) VALUES ($1, $2, $3, $4)', [
      grantId,
      this.client.clientId,
      sha256Hex(refresh),
      this.now(),
    ]);
    return { ...(await this.issueAccess(grantId)), refresh_token: refresh };
  }

  /** grant_type=refresh_token: a new access token; the refresh token stays the same. */
  async refresh(refreshToken: string): Promise<TokenResponse> {
    const [grant] = await this.db.query<{ id: string }>(
      'UPDATE oauth_grants SET last_used_at = $2 WHERE refresh_token_hash = $1 RETURNING id',
      [sha256Hex(refreshToken), this.now()],
    );
    if (!grant) throw new OAuthError('invalid_grant', 'Refresh token is invalid or revoked');
    return this.issueAccess(grant.id);
  }

  /** The grant an access token belongs to, or null if it is unknown, expired or revoked. */
  async verifyAccess(token: string): Promise<string | null> {
    const [row] = await this.db.query<{ grant_id: string }>(
      'SELECT grant_id FROM oauth_access_tokens WHERE token_hash = $1 AND expires_at > $2',
      [sha256Hex(token), this.now()],
    );
    return row?.grant_id ?? null;
  }

  async isLinked(): Promise<{ linked: boolean; linkedAt: string | null; lastUsedAt: string | null }> {
    const [row] = await this.db.query<{ created_at: Date | string; last_used_at: Date | string | null }>(
      'SELECT created_at, last_used_at FROM oauth_grants ORDER BY created_at DESC LIMIT 1',
    );
    return {
      linked: !!row,
      linkedAt: row ? new Date(row.created_at).toISOString() : null,
      lastUsedAt: row?.last_used_at ? new Date(row.last_used_at).toISOString() : null,
    };
  }

  /** Unlinks: every token stops working. With an id, only that grant. */
  async revoke(grantId?: string): Promise<void> {
    if (grantId) await this.db.query('DELETE FROM oauth_grants WHERE id = $1', [grantId]);
    else await this.db.query('DELETE FROM oauth_grants');
  }

  private async issueAccess(grantId: string): Promise<TokenResponse> {
    const token = randomToken();
    await this.db.query('DELETE FROM oauth_access_tokens WHERE expires_at < $1', [this.now()]);
    await this.db.query('INSERT INTO oauth_access_tokens (token_hash, grant_id, expires_at) VALUES ($1, $2, $3)', [
      sha256Hex(token),
      grantId,
      new Date(this.now().getTime() + ACCESS_TTL_SECONDS * 1000),
    ]);
    return { token_type: 'Bearer', access_token: token, expires_in: ACCESS_TTL_SECONDS };
  }
}
