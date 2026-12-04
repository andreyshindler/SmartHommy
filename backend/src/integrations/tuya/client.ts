import { createHash, createHmac, randomUUID } from 'node:crypto';

/**
 * Minimal Tuya Cloud OpenAPI client (HMAC-SHA256 request signing, token management).
 * Docs: Tuya Developer Platform → Cloud Development → API Reference → Signature method.
 */

export const TUYA_REGIONS = {
  cn: 'https://openapi.tuyacn.com',
  us: 'https://openapi.tuyaus.com',
  'us-east': 'https://openapi-ueaz.tuyaus.com',
  eu: 'https://openapi.tuyaeu.com',
  'eu-west': 'https://openapi-weaz.tuyaeu.com',
  in: 'https://openapi.tuyain.com',
} as const;
export type TuyaRegion = keyof typeof TUYA_REGIONS;

export interface TuyaClientOptions {
  accessId: string;
  accessSecret: string;
  region: TuyaRegion;
  fetch?: typeof fetch;
  now?: () => number;
}

interface TuyaEnvelope<T> {
  success: boolean;
  result?: T;
  code?: number;
  msg?: string;
  t?: number;
}

interface TokenResult {
  access_token: string;
  refresh_token: string;
  expire_time: number; // seconds
  uid: string;
}

export class TuyaApiError extends Error {
  constructor(
    message: string,
    readonly code: number | undefined,
    readonly path: string,
  ) {
    super(message);
    this.name = 'TuyaApiError';
  }
}

// Tuya codes meaning the token is no longer valid.
const TOKEN_INVALID_CODES = new Set([1010, 1011]);

const EMPTY_BODY_SHA256 = createHash('sha256').update('').digest('hex');

/** Path plus query sorted by key, exactly as it is signed and sent. */
export function buildUrlPath(path: string, query?: Record<string, string | number | undefined>): string {
  const entries = Object.entries(query ?? {}).filter(([, v]) => v !== undefined) as [string, string | number][];
  if (entries.length === 0) return path;
  entries.sort(([a], [b]) => (a < b ? -1 : a > b ? 1 : 0));
  return `${path}?${entries.map(([k, v]) => `${encodeURIComponent(k)}=${encodeURIComponent(String(v))}`).join('&')}`;
}

export function stringToSign(method: string, urlPath: string, body: string): string {
  const contentHash = body ? createHash('sha256').update(body).digest('hex') : EMPTY_BODY_SHA256;
  // Method \n Content-SHA256 \n Signature-Headers (none) \n URL
  return [method.toUpperCase(), contentHash, '', urlPath].join('\n');
}

export function sign(parts: {
  accessId: string;
  accessSecret: string;
  accessToken?: string;
  t: string;
  nonce: string;
  stringToSign: string;
}): string {
  const str = parts.accessId + (parts.accessToken ?? '') + parts.t + parts.nonce + parts.stringToSign;
  return createHmac('sha256', parts.accessSecret).update(str, 'utf8').digest('hex').toUpperCase();
}

export class TuyaClient {
  private readonly baseUrl: string;
  private readonly fetchFn: typeof fetch;
  private readonly now: () => number;
  private token: { access: string; refresh: string; expiresAt: number; uid: string } | null = null;
  private tokenPromise: Promise<void> | null = null;

  constructor(private readonly opts: TuyaClientOptions) {
    this.baseUrl = TUYA_REGIONS[opts.region];
    if (!this.baseUrl) throw new Error(`Unknown Tuya region: ${opts.region}`);
    this.fetchFn = opts.fetch ?? fetch;
    this.now = opts.now ?? Date.now;
  }

  async request<T>(
    method: 'GET' | 'POST' | 'PUT' | 'DELETE',
    path: string,
    query?: Record<string, string | number | undefined>,
    body?: unknown,
    retried = false,
  ): Promise<T> {
    await this.ensureToken();
    try {
      return await this.raw<T>(method, path, query, body, this.token!.access);
    } catch (err) {
      if (!retried && err instanceof TuyaApiError && err.code !== undefined && TOKEN_INVALID_CODES.has(err.code)) {
        this.token = null;
        return this.request<T>(method, path, query, body, true);
      }
      throw err;
    }
  }

  private async ensureToken(): Promise<void> {
    const marginMs = 60_000;
    if (this.token && this.token.expiresAt - marginMs > this.now()) return;
    if (!this.tokenPromise) {
      this.tokenPromise = this.fetchToken().finally(() => {
        this.tokenPromise = null;
      });
    }
    await this.tokenPromise;
  }

  private async fetchToken(): Promise<void> {
    let result: TokenResult;
    if (this.token?.refresh) {
      try {
        result = await this.raw<TokenResult>('GET', `/v1.0/token/${this.token.refresh}`);
      } catch {
        result = await this.raw<TokenResult>('GET', '/v1.0/token', { grant_type: 1 });
      }
    } else {
      result = await this.raw<TokenResult>('GET', '/v1.0/token', { grant_type: 1 });
    }
    this.token = {
      access: result.access_token,
      refresh: result.refresh_token,
      expiresAt: this.now() + result.expire_time * 1000,
      uid: result.uid,
    };
  }

  private async raw<T>(
    method: string,
    path: string,
    query?: Record<string, string | number | undefined>,
    body?: unknown,
    accessToken?: string,
  ): Promise<T> {
    const urlPath = buildUrlPath(path, query);
    const bodyStr = body === undefined ? '' : JSON.stringify(body);
    const t = String(this.now());
    const nonce = randomUUID();
    const signature = sign({
      accessId: this.opts.accessId,
      accessSecret: this.opts.accessSecret,
      accessToken,
      t,
      nonce,
      stringToSign: stringToSign(method, urlPath, bodyStr),
    });
    const headers: Record<string, string> = {
      client_id: this.opts.accessId,
      sign: signature,
      sign_method: 'HMAC-SHA256',
      t,
      nonce,
      'Content-Type': 'application/json',
    };
    if (accessToken) headers.access_token = accessToken;

    const res = await this.fetchFn(this.baseUrl + urlPath, {
      method,
      headers,
      body: bodyStr || undefined,
      signal: AbortSignal.timeout(15_000),
    });
    if (!res.ok) throw new TuyaApiError(`HTTP ${res.status} from Tuya`, undefined, path);
    const json = (await res.json()) as TuyaEnvelope<T>;
    if (!json.success) {
      throw new TuyaApiError(`Tuya error ${json.code ?? '?'}: ${json.msg ?? 'unknown error'}`, json.code, path);
    }
    return json.result as T;
  }
}
