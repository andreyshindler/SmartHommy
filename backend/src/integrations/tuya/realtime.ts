import { createDecipheriv, createHash } from 'node:crypto';
import type { FastifyBaseLogger } from 'fastify';
import WebSocket from 'ws';
import type { TuyaRegion } from './client.js';

/**
 * Tuya Cloud message service ("Device Status Notification"): a customised
 * Apache Pulsar, consumed here through Pulsar's WebSocket API.
 *
 * Protocol details follow Tuya's official SDKs (tuya-connector-python
 * openpulsar.py, tuya-pulsar-sdk-python, tuya-pulsar-sdk-java):
 *  - URL   {endpoint}ws/v2/consumer/persistent/{accessId}/out/{env}/{accessId}-sub?ackTimeoutMillis=3000&subscriptionType=Failover
 *  - auth  headers username = accessId, password = md5(accessId + md5(accessSecret))[8:24]
 *  - frame {"messageId", "payload": base64(JSON {"data": base64(ciphertext), "protocol", ...}), "properties": {"em": "aes_gcm"?}}
 *  - data  AES-128 with key accessSecret[8:24]: GCM when properties.em === "aes_gcm"
 *          (12-byte nonce first, 16-byte tag last), otherwise ECB with PKCS#7 padding
 *  - ack   {"messageId": "<id>"} sent back on the same socket
 */

/** Tuya publishes one message-service host per data-center family. */
export const TUYA_MQ_ENDPOINTS: Record<TuyaRegion, string> = {
  cn: 'wss://mqe.tuyacn.com:8285/',
  us: 'wss://mqe.tuyaus.com:8285/',
  'us-east': 'wss://mqe.tuyaus.com:8285/',
  eu: 'wss://mqe.tuyaeu.com:8285/',
  'eu-west': 'wss://mqe.tuyaeu.com:8285/',
  in: 'wss://mqe.tuyain.com:8285/',
};

export type MessageEnvironment = 'production' | 'test';
const TOPIC: Record<MessageEnvironment, string> = { production: 'event', test: 'event-test' };

const md5Hex = (s: string) => createHash('md5').update(s, 'utf8').digest('hex');

export function mqPassword(accessId: string, accessSecret: string): string {
  return md5Hex(accessId + md5Hex(accessSecret)).slice(8, 24);
}

export function mqTopicUrl(endpoint: string, accessId: string, env: MessageEnvironment): string {
  const base = endpoint.endsWith('/') ? endpoint : `${endpoint}/`;
  return `${base}ws/v2/consumer/persistent/${accessId}/out/${TOPIC[env]}/${accessId}-sub?ackTimeoutMillis=3000&subscriptionType=Failover`;
}

export function decryptMessageData(data: string, accessSecret: string, mode?: string): string {
  const key = Buffer.from(accessSecret.slice(8, 24), 'utf8');
  const raw = Buffer.from(data, 'base64');
  if (mode === 'aes_gcm') {
    if (raw.length < 12 + 16) throw new Error('GCM message too short');
    const decipher = createDecipheriv('aes-128-gcm', key, raw.subarray(0, 12));
    decipher.setAuthTag(raw.subarray(raw.length - 16));
    return Buffer.concat([decipher.update(raw.subarray(12, raw.length - 16)), decipher.final()]).toString('utf8');
  }
  const decipher = createDecipheriv('aes-128-ecb', key, null);
  decipher.setAutoPadding(false);
  let out = Buffer.concat([decipher.update(raw), decipher.final()]);
  const pad = out[out.length - 1] ?? 0;
  if (pad > 0 && pad <= 16 && out.subarray(out.length - pad).every((b) => b === pad)) {
    out = out.subarray(0, out.length - pad);
  }
  // Tuya's Python SDK also strips stray control characters; harmless for JSON.
  return out.toString('utf8').replace(/[\r\n\f]/g, '');
}

/* ----------------------------- Messages ----------------------------- */

export type TuyaMqEvent =
  | { kind: 'status'; devId: string; status: { code: string; value: unknown }[] }
  | { kind: 'online'; devId: string; online: boolean }
  /** Something about the device list changed (added, removed, renamed…): re-sync. */
  | { kind: 'devicesChanged'; devId?: string; bizCode: string }
  | { kind: 'ignored'; reason: string };

interface Frame {
  messageId?: string;
  payload?: string;
  properties?: Record<string, string>;
}

const ONLINE_CODES: Record<string, boolean> = { online: true, offline: false, deviceOnline: true, deviceOffline: false };
const LIST_CHANGE_CODES = new Set([
  'delete',
  'bindUser',
  'nameUpdate',
  'dpNameUpdate',
  'deviceDelete',
  'deviceBind',
  'deviceNameUpdate',
  'deviceDpNameUpdate',
]);

const isStatusList = (x: unknown): x is { code: string; value: unknown }[] =>
  Array.isArray(x) && x.every((s) => s && typeof s === 'object' && typeof (s as { code?: unknown }).code === 'string');

/** Interpret a decrypted message body. Handles Tuya's classic and newer bizCode formats. */
export function interpretMessage(body: Record<string, unknown>): TuyaMqEvent {
  // Classic status report (protocol 4): {"devId", "status":[{code, value, t}]}
  if (typeof body.devId === 'string' && isStatusList(body.status)) {
    return { kind: 'status', devId: body.devId, status: body.status };
  }
  const bizCode = typeof body.bizCode === 'string' ? body.bizCode : undefined;
  if (bizCode) {
    const bizData = (body.bizData && typeof body.bizData === 'object' ? body.bizData : {}) as Record<string, unknown>;
    const devId =
      typeof body.devId === 'string' ? body.devId : typeof bizData.devId === 'string' ? bizData.devId : undefined;
    if (bizCode in ONLINE_CODES && devId) return { kind: 'online', devId, online: ONLINE_CODES[bizCode]! };
    if (bizCode === 'devicePropertyMessage' && devId) {
      const list = bizData.properties ?? bizData.status;
      if (isStatusList(list)) return { kind: 'status', devId, status: list };
    }
    if (LIST_CHANGE_CODES.has(bizCode)) return { kind: 'devicesChanged', devId, bizCode };
    return { kind: 'ignored', reason: `bizCode ${bizCode}` };
  }
  return { kind: 'ignored', reason: 'unrecognised message' };
}

/** Parse one WebSocket frame into its message id and event. Throws on undecryptable data. */
export function parseFrame(text: string, accessSecret: string): { messageId?: string; event: TuyaMqEvent } {
  const frame = JSON.parse(text) as Frame;
  if (!frame.payload) return { messageId: frame.messageId, event: { kind: 'ignored', reason: 'no payload' } };
  const envelope = JSON.parse(Buffer.from(frame.payload, 'base64').toString('utf8')) as { data?: unknown };
  if (typeof envelope.data !== 'string') {
    return { messageId: frame.messageId, event: { kind: 'ignored', reason: 'no data' } };
  }
  const body = JSON.parse(decryptMessageData(envelope.data, accessSecret, frame.properties?.em)) as Record<string, unknown>;
  return { messageId: frame.messageId, event: interpretMessage(body) };
}

/* ----------------------------- Connection ---------------------------- */

export type RealtimeState = 'disabled' | 'connecting' | 'connected' | 'disconnected';

export interface TuyaRealtimeOptions {
  url: string;
  accessId: string;
  accessSecret: string;
  log: FastifyBaseLogger;
  onEvent: (event: TuyaMqEvent) => Promise<void>;
  onStateChange?: (state: RealtimeState) => void;
  /** Backoff bounds for reconnects, in ms. */
  minBackoffMs?: number;
  maxBackoffMs?: number;
  pingIntervalMs?: number;
}

/** Keeps one consumer connection open: reconnects with backoff, pings, acks every message. */
export class TuyaRealtime {
  state: RealtimeState = 'disconnected';
  lastError: string | null = null;
  lastMessageAt: Date | null = null;
  messagesReceived = 0;

  private ws: WebSocket | null = null;
  private stopped = true;
  private backoffMs: number;
  private reconnectTimer: NodeJS.Timeout | null = null;
  private pingTimer: NodeJS.Timeout | null = null;
  private awaitingPong = false;

  constructor(private readonly opts: TuyaRealtimeOptions) {
    this.backoffMs = opts.minBackoffMs ?? 1000;
  }

  start(): void {
    if (!this.stopped) return;
    this.stopped = false;
    this.connect();
  }

  stop(): void {
    this.stopped = true;
    if (this.reconnectTimer) clearTimeout(this.reconnectTimer);
    this.reconnectTimer = null;
    this.clearPing();
    this.ws?.removeAllListeners();
    this.ws?.on('error', () => {});
    this.ws?.terminate();
    this.ws = null;
    this.setState('disconnected');
  }

  private setState(state: RealtimeState): void {
    if (this.state === state) return;
    this.state = state;
    this.opts.onStateChange?.(state);
  }

  private connect(): void {
    this.setState('connecting');
    const ws = new WebSocket(this.opts.url, {
      headers: { username: this.opts.accessId, password: mqPassword(this.opts.accessId, this.opts.accessSecret) },
      handshakeTimeout: 10_000,
    });
    this.ws = ws;
    let handshakeRejected = false;

    ws.on('open', () => {
      this.backoffMs = this.opts.minBackoffMs ?? 1000;
      this.lastError = null;
      this.opts.log.info('Tuya: message service connected');
      this.setState('connected');
      this.startPing(ws);
    });

    ws.on('unexpected-response', (_req, res) => {
      handshakeRejected = true;
      this.lastError =
        res.statusCode === 401 || res.statusCode === 403
          ? `Message service refused the connection (HTTP ${res.statusCode}). Is Message Service enabled for this cloud project?`
          : `Message service returned HTTP ${res.statusCode}`;
      ws.terminate();
    });

    ws.on('message', (data) => void this.handleFrame(ws, data.toString()));
    ws.on('pong', () => {
      this.awaitingPong = false;
    });
    ws.on('error', (err) => {
      // Keep the clearer handshake error rather than the follow-up socket error.
      if (!handshakeRejected) this.lastError = err.message;
    });
    ws.on('close', () => {
      this.clearPing();
      if (this.ws === ws) this.ws = null;
      if (this.stopped) return;
      this.setState('disconnected');
      this.opts.log.warn({ error: this.lastError, retryInMs: this.backoffMs }, 'Tuya: message service disconnected');
      this.reconnectTimer = setTimeout(() => {
        this.reconnectTimer = null;
        if (!this.stopped) this.connect();
      }, this.backoffMs);
      this.backoffMs = Math.min(this.backoffMs * 2, this.opts.maxBackoffMs ?? 60_000);
    });
  }

  private async handleFrame(ws: WebSocket, text: string): Promise<void> {
    let messageId: string | undefined;
    try {
      const parsed = parseFrame(text, this.opts.accessSecret);
      messageId = parsed.messageId;
      this.lastMessageAt = new Date();
      this.messagesReceived++;
      if (parsed.event.kind === 'ignored') {
        this.opts.log.debug({ reason: parsed.event.reason }, 'Tuya: message ignored');
      } else {
        await this.opts.onEvent(parsed.event);
      }
    } catch (err) {
      this.opts.log.warn({ err }, 'Tuya: could not process message');
      if (!messageId) {
        try {
          messageId = (JSON.parse(text) as Frame).messageId;
        } catch {
          // not JSON; nothing to ack
        }
      }
    }
    // Always ack (as Tuya's SDKs do): a message we cannot handle would otherwise be redelivered forever.
    if (messageId && ws.readyState === WebSocket.OPEN) ws.send(JSON.stringify({ messageId }));
  }

  private startPing(ws: WebSocket): void {
    this.clearPing();
    this.awaitingPong = false;
    this.pingTimer = setInterval(() => {
      if (this.awaitingPong) {
        this.lastError = 'No response to ping';
        ws.terminate();
        return;
      }
      this.awaitingPong = true;
      ws.ping();
    }, this.opts.pingIntervalMs ?? 30_000);
  }

  private clearPing(): void {
    if (this.pingTimer) clearInterval(this.pingTimer);
    this.pingTimer = null;
  }
}
