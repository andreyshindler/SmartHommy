import type { Fetch, ServiceAccount } from '../google/homegraph.js';
import { GoogleAuthError, ServiceAccountAuth } from '../google/auth.js';

export const ANDROID_PACKAGE = 'com.smarthommy.app';
export const FCM_SCOPE = 'https://www.googleapis.com/auth/firebase.messaging';
export const FCM_URL = 'https://fcm.googleapis.com/v1';

/** What the Android app needs to start Firebase: the public values from google-services.json. */
export interface FirebaseAppConfig {
  projectId: string;
  applicationId: string;
  apiKey: string;
  senderId: string;
}

/**
 * Reads FIREBASE_CONFIG_JSON: the google-services.json Firebase gives you for
 * the Android app (as JSON, or base64 so it fits on one .env line).
 */
export function parseFirebaseConfig(value: string): FirebaseAppConfig {
  const text = value.trim().startsWith('{') ? value : Buffer.from(value, 'base64').toString('utf8');
  let json: any;
  try {
    json = JSON.parse(text);
  } catch {
    throw new Error('FIREBASE_CONFIG_JSON is not JSON or base64-encoded JSON (use google-services.json)');
  }
  const clients: any[] = json?.client ?? [];
  const client = clients.find((c) => c?.client_info?.android_client_info?.package_name === ANDROID_PACKAGE);
  if (!client) {
    throw new Error(`FIREBASE_CONFIG_JSON has no Android app with package name ${ANDROID_PACKAGE}; add one in the Firebase console`);
  }
  const config = {
    projectId: json?.project_info?.project_id,
    senderId: json?.project_info?.project_number,
    applicationId: client.client_info?.mobilesdk_app_id,
    apiKey: client.api_key?.[0]?.current_key,
  };
  for (const [key, v] of Object.entries(config)) {
    if (typeof v !== 'string' || !v) throw new Error(`FIREBASE_CONFIG_JSON is missing ${key}; download google-services.json again`);
  }
  return config as FirebaseAppConfig;
}

export class FcmError extends Error {
  constructor(
    readonly status: number,
    message: string,
  ) {
    super(message);
  }
}

/** Sends data messages through the FCM HTTP v1 API as a service account. */
export class FcmClient {
  private readonly auth: ServiceAccountAuth;

  constructor(
    private readonly projectId: string,
    account: ServiceAccount,
    private readonly fetchImpl: Fetch = (url, init) => fetch(url, init),
  ) {
    this.auth = new ServiceAccountAuth(account, FCM_SCOPE, fetchImpl);
  }

  /**
   * Returns 'gone' when the phone uninstalled the app or the token is no
   * longer valid, so the caller can forget it. Throws on anything else.
   */
  async send(token: string, data: Record<string, string>): Promise<'ok' | 'gone'> {
    let bearer: string;
    try {
      bearer = await this.auth.accessToken();
    } catch (err) {
      if (err instanceof GoogleAuthError) throw new FcmError(err.status, err.message);
      throw err;
    }
    const res = await this.fetchImpl(`${FCM_URL}/projects/${this.projectId}/messages:send`, {
      method: 'POST',
      headers: { authorization: `Bearer ${bearer}`, 'content-type': 'application/json' },
      // Data-only, high priority: the app builds the notification itself, the same way in the foreground and background.
      body: JSON.stringify({ message: { token, data, android: { priority: 'HIGH', ttl: '86400s' } } }),
    });
    if (res.ok) return 'ok';
    const text = await res.text();
    if (res.status === 401) this.auth.reset();
    if (res.status === 404 || text.includes('UNREGISTERED') || (res.status === 400 && /registration token/i.test(text))) return 'gone';
    throw new FcmError(res.status, `Firebase refused the message (${res.status}): ${text.slice(0, 300)}`);
  }
}
