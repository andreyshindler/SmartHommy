import { createSign, randomUUID } from 'node:crypto';

/** The fields of a Google service-account key file that are needed here. */
export interface ServiceAccount {
  client_email: string;
  private_key: string;
  token_uri?: string;
}

export const HOMEGRAPH_URL = 'https://homegraph.googleapis.com/v1';
export const HOMEGRAPH_SCOPE = 'https://www.googleapis.com/auth/homegraph';
const DEFAULT_TOKEN_URI = 'https://oauth2.googleapis.com/token';

export type Fetch = (url: string, init: { method: string; headers: Record<string, string>; body: string }) => Promise<{
  ok: boolean;
  status: number;
  text(): Promise<string>;
}>;

export class HomeGraphError extends Error {
  constructor(
    readonly status: number,
    message: string,
  ) {
    super(message);
  }
}

/** Reads GOOGLE_SERVICE_ACCOUNT_JSON: the key file's JSON, or the same base64-encoded so it fits on one .env line. */
export function parseServiceAccount(value: string): ServiceAccount {
  const text = value.trim().startsWith('{') ? value : Buffer.from(value, 'base64').toString('utf8');
  let parsed: Partial<ServiceAccount>;
  try {
    parsed = JSON.parse(text) as Partial<ServiceAccount>;
  } catch {
    throw new Error('GOOGLE_SERVICE_ACCOUNT_JSON is not JSON or base64-encoded JSON');
  }
  if (!parsed.client_email || !parsed.private_key) {
    throw new Error('GOOGLE_SERVICE_ACCOUNT_JSON needs client_email and private_key (use the key file Google gives you)');
  }
  return { client_email: parsed.client_email, private_key: parsed.private_key, token_uri: parsed.token_uri };
}

const b64url = (v: string | Buffer) => Buffer.from(v).toString('base64url');

/**
 * Home Graph API client: Report State and Request Sync, authenticated as a
 * service account (signed JWT exchanged for an access token, cached ~1 hour).
 */
export class HomeGraphClient {
  private token: { value: string; expiresAt: number } | null = null;
  now: () => number = () => Date.now();

  constructor(
    private readonly account: ServiceAccount,
    private readonly fetchImpl: Fetch = (url, init) => fetch(url, init),
  ) {}

  async reportState(agentUserId: string, states: Record<string, Record<string, unknown>>): Promise<void> {
    await this.post('/devices:reportStateAndNotification', {
      requestId: randomUUID(),
      agentUserId,
      payload: { devices: { states } },
    });
  }

  /** Asks Google to send SYNC again, e.g. after devices were added or renamed. */
  async requestSync(agentUserId: string): Promise<void> {
    await this.post('/devices:requestSync', { agentUserId, async: true });
  }

  private async post(path: string, body: unknown): Promise<void> {
    const res = await this.fetchImpl(`${HOMEGRAPH_URL}${path}`, {
      method: 'POST',
      headers: { authorization: `Bearer ${await this.accessToken()}`, 'content-type': 'application/json' },
      body: JSON.stringify(body),
    });
    if (res.status === 401) this.token = null;
    if (!res.ok) throw new HomeGraphError(res.status, `Home Graph ${path} failed (${res.status}): ${(await res.text()).slice(0, 300)}`);
  }

  private async accessToken(): Promise<string> {
    if (this.token && this.token.expiresAt - 60_000 > this.now()) return this.token.value;
    const tokenUri = this.account.token_uri ?? DEFAULT_TOKEN_URI;
    const iat = Math.floor(this.now() / 1000);
    const unsigned = `${b64url(JSON.stringify({ alg: 'RS256', typ: 'JWT' }))}.${b64url(
      JSON.stringify({ iss: this.account.client_email, scope: HOMEGRAPH_SCOPE, aud: tokenUri, iat, exp: iat + 3600 }),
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
    if (!res.ok) throw new HomeGraphError(res.status, `Google sign-in for the service account failed (${res.status}): ${text.slice(0, 300)}`);
    const json = JSON.parse(text) as { access_token: string; expires_in?: number };
    this.token = { value: json.access_token, expiresAt: this.now() + (json.expires_in ?? 3600) * 1000 };
    return this.token.value;
  }
}
