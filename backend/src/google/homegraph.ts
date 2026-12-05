import { randomUUID } from 'node:crypto';
import { GoogleAuthError, ServiceAccountAuth } from './auth.js';

/** The fields of a Google service-account key file that are needed here. */
export interface ServiceAccount {
  client_email: string;
  private_key: string;
  token_uri?: string;
}

export const HOMEGRAPH_URL = 'https://homegraph.googleapis.com/v1';
export const HOMEGRAPH_SCOPE = 'https://www.googleapis.com/auth/homegraph';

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

/** Reads a service-account key: the key file's JSON, or the same base64-encoded so it fits on one .env line. */
export function parseServiceAccount(value: string, variable = 'GOOGLE_SERVICE_ACCOUNT_JSON'): ServiceAccount {
  const text = value.trim().startsWith('{') ? value : Buffer.from(value, 'base64').toString('utf8');
  let parsed: Partial<ServiceAccount>;
  try {
    parsed = JSON.parse(text) as Partial<ServiceAccount>;
  } catch {
    throw new Error(`${variable} is not JSON or base64-encoded JSON`);
  }
  if (!parsed.client_email || !parsed.private_key) {
    throw new Error(`${variable} needs client_email and private_key (use the key file Google gives you)`);
  }
  return { client_email: parsed.client_email, private_key: parsed.private_key, token_uri: parsed.token_uri };
}

/**
 * Home Graph API client: Report State and Request Sync, authenticated as a
 * service account.
 */
export class HomeGraphClient {
  private readonly auth: ServiceAccountAuth;

  constructor(
    account: ServiceAccount,
    private readonly fetchImpl: Fetch = (url, init) => fetch(url, init),
  ) {
    this.auth = new ServiceAccountAuth(account, HOMEGRAPH_SCOPE, fetchImpl);
  }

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
    let token: string;
    try {
      token = await this.auth.accessToken();
    } catch (err) {
      if (err instanceof GoogleAuthError) throw new HomeGraphError(err.status, err.message);
      throw err;
    }
    const res = await this.fetchImpl(`${HOMEGRAPH_URL}${path}`, {
      method: 'POST',
      headers: { authorization: `Bearer ${token}`, 'content-type': 'application/json' },
      body: JSON.stringify(body),
    });
    if (res.status === 401) this.auth.reset();
    if (!res.ok) throw new HomeGraphError(res.status, `Home Graph ${path} failed (${res.status}): ${(await res.text()).slice(0, 300)}`);
  }
}
