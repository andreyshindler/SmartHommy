import { createSign } from 'node:crypto';
import type { Fetch, ServiceAccount } from './homegraph.js';

const DEFAULT_TOKEN_URI = 'https://oauth2.googleapis.com/token';
const b64url = (v: string | Buffer) => Buffer.from(v).toString('base64url');

export class GoogleAuthError extends Error {
  constructor(
    readonly status: number,
    message: string,
  ) {
    super(message);
  }
}

/**
 * Access tokens for a Google service account: a signed JWT exchanged for a
 * token with the given scope, cached until a minute before it expires.
 */
export class ServiceAccountAuth {
  private token: { value: string; expiresAt: number } | null = null;
  now: () => number = () => Date.now();

  constructor(
    private readonly account: ServiceAccount,
    private readonly scope: string,
    private readonly fetchImpl: Fetch,
  ) {}

  /** Forget the cached token, e.g. after a 401. */
  reset(): void {
    this.token = null;
  }

  async accessToken(): Promise<string> {
    if (this.token && this.token.expiresAt - 60_000 > this.now()) return this.token.value;
    const tokenUri = this.account.token_uri ?? DEFAULT_TOKEN_URI;
    const iat = Math.floor(this.now() / 1000);
    const unsigned = `${b64url(JSON.stringify({ alg: 'RS256', typ: 'JWT' }))}.${b64url(
      JSON.stringify({ iss: this.account.client_email, scope: this.scope, aud: tokenUri, iat, exp: iat + 3600 }),
    )}`;
    const signature = createSign('RSA-SHA256').update(unsigned).sign(this.account.private_key);
    const res = await this.fetchImpl(tokenUri, {
      method: 'POST',
      headers: { 'content-type': 'application/x-www-form-urlencoded' },
      body: new URLSearchParams({
        grant_type: 'urn:ietf:params:oauth:grant-type:jwt-bearer',
        assertion: `${unsigned}.${b64url(signature)}`,
      }).toString(),
    });
    const text = await res.text();
    if (!res.ok) throw new GoogleAuthError(res.status, `Google sign-in for the service account failed (${res.status}): ${text.slice(0, 300)}`);
    const json = JSON.parse(text) as { access_token: string; expires_in?: number };
    this.token = { value: json.access_token, expiresAt: this.now() + (json.expires_in ?? 3600) * 1000 };
    return this.token.value;
  }
}
