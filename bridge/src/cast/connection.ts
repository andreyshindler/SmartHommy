import { EventEmitter } from 'node:events';
import type { Duplex } from 'node:stream';
import { connect as tlsConnect } from 'node:tls';
import { encode, FrameReader, type CastMessage } from './message.js';

export const NS = {
  connection: 'urn:x-cast:com.google.cast.tp.connection',
  heartbeat: 'urn:x-cast:com.google.cast.tp.heartbeat',
  receiver: 'urn:x-cast:com.google.cast.receiver',
  media: 'urn:x-cast:com.google.cast.media',
} as const;

export const RECEIVER = 'receiver-0';

/** Opens the byte stream to a device; TLS in real life, plain TCP to a fake device in tests. */
export type Connector = (host: string, port: number) => Promise<Duplex>;

/** Cast devices use self-signed certificates, so there's nothing to verify against. */
export const tlsConnector: Connector = (host, port) =>
  new Promise((resolve, reject) => {
    const socket = tlsConnect({ host, port, rejectUnauthorized: false }, () => {
      socket.off('error', reject);
      resolve(socket);
    });
    socket.once('error', reject);
    socket.setTimeout(10_000, () => socket.destroy(new Error(`Timed out connecting to ${host}:${port}`)));
  });

export interface Incoming {
  namespace: string;
  sourceId: string;
  payload: Record<string, unknown> & { type?: string; requestId?: number };
}

interface Waiter {
  resolve: (p: Incoming['payload']) => void;
  reject: (e: Error) => void;
  timer: NodeJS.Timeout;
}

/**
 * One connection to one Cast device: framing, the virtual connections to the
 * receiver and to apps, heartbeats, and request/response matching by requestId.
 * Emits 'message' (Incoming) and 'close' (Error | undefined).
 */
export class CastConnection extends EventEmitter {
  private socket: Duplex | null = null;
  private readonly reader = new FrameReader();
  private nextRequestId = 1;
  private readonly waiting = new Map<number, Waiter>();
  private readonly connected = new Set<string>();
  private heartbeat: NodeJS.Timeout | null = null;
  private lastHeard = Date.now();
  /** Our id as a sender; one per connection so apps can tell us apart. */
  readonly senderId = `sender-${Math.random().toString(36).slice(2, 10)}`;

  constructor(
    private readonly connector: Connector = tlsConnector,
    private readonly opts: { heartbeatMs?: number; requestTimeoutMs?: number } = {},
  ) {
    super();
  }

  get open() {
    return this.socket !== null;
  }

  async connect(host: string, port: number): Promise<void> {
    const socket = await this.connector(host, port);
    (socket as Duplex & { setTimeout?: (ms: number) => void }).setTimeout?.(0);
    this.socket = socket;
    this.lastHeard = Date.now();
    socket.on('data', (chunk: Buffer) => {
      let messages: CastMessage[];
      try {
        messages = this.reader.push(chunk);
      } catch (err) {
        this.close(err as Error);
        return;
      }
      for (const m of messages) this.receive(m);
    });
    socket.on('error', (err) => this.close(err));
    socket.on('close', () => this.close());
    this.join(RECEIVER);
    const every = this.opts.heartbeatMs ?? 5_000;
    this.heartbeat = setInterval(() => {
      // Three missed pongs: the device is gone (switched off, Wi-Fi dropped).
      if (Date.now() - this.lastHeard > every * 3) {
        this.close(new Error('The speaker stopped answering'));
        return;
      }
      this.send(NS.heartbeat, RECEIVER, { type: 'PING' });
    }, every);
  }

  /** Opens a virtual connection to the receiver or an app's transport, once. */
  join(destinationId: string) {
    if (this.connected.has(destinationId)) return;
    this.connected.add(destinationId);
    this.send(NS.connection, destinationId, { type: 'CONNECT', origin: {}, userAgent: 'SmartHommy bridge', senderInfo: { sdkType: 2, version: '15.605.1.3', browserVersion: '44.0.2403.30', platform: 4, systemVersion: 'Linux', connectionType: 1 } });
  }

  send(namespace: string, destinationId: string, payload: Record<string, unknown>) {
    if (!this.socket) throw new Error('Not connected to the speaker');
    this.socket.write(encode({ sourceId: this.senderId, destinationId, namespace, data: JSON.stringify(payload) }));
  }

  /** Sends with a requestId and resolves with the reply carrying it. */
  request(namespace: string, destinationId: string, payload: Record<string, unknown>, timeoutMs?: number): Promise<Incoming['payload']> {
    const requestId = this.nextRequestId++;
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        this.waiting.delete(requestId);
        reject(new Error('The speaker didn’t answer'));
      }, timeoutMs ?? this.opts.requestTimeoutMs ?? 10_000);
      this.waiting.set(requestId, { resolve, reject, timer });
      try {
        this.send(namespace, destinationId, { ...payload, requestId });
      } catch (err) {
        clearTimeout(timer);
        this.waiting.delete(requestId);
        reject(err as Error);
      }
    });
  }

  close(err?: Error) {
    if (!this.socket) return;
    const socket = this.socket;
    this.socket = null;
    if (this.heartbeat) clearInterval(this.heartbeat);
    this.heartbeat = null;
    this.connected.clear();
    for (const [id, w] of this.waiting) {
      clearTimeout(w.timer);
      w.reject(err ?? new Error('The connection to the speaker closed'));
      this.waiting.delete(id);
    }
    socket.destroy();
    this.emit('close', err);
  }

  private receive(m: CastMessage) {
    this.lastHeard = Date.now();
    let payload: Incoming['payload'];
    try {
      payload = JSON.parse(m.data);
    } catch {
      return;
    }
    if (m.namespace === NS.heartbeat) {
      if (payload.type === 'PING') this.send(NS.heartbeat, m.sourceId, { type: 'PONG' });
      return;
    }
    if (m.namespace === NS.connection && payload.type === 'CLOSE') {
      // The device closed our virtual connection (e.g. the app quit); rejoin when needed.
      this.connected.delete(m.sourceId);
      return;
    }
    const id = typeof payload.requestId === 'number' ? payload.requestId : 0;
    const waiter = id ? this.waiting.get(id) : undefined;
    if (waiter) {
      clearTimeout(waiter.timer);
      this.waiting.delete(id);
      const failed = ['LAUNCH_ERROR', 'LOAD_FAILED', 'LOAD_CANCELLED', 'INVALID_REQUEST', 'INVALID_PLAYER_STATE'].includes(payload.type ?? '');
      if (failed) waiter.reject(new Error(castError(payload)));
      else waiter.resolve(payload);
    }
    // Status replies are also news for everyone listening.
    this.emit('message', { namespace: m.namespace, sourceId: m.sourceId, payload } satisfies Incoming);
  }
}

function castError(p: Incoming['payload']): string {
  const reason = typeof p.reason === 'string' ? p.reason : undefined;
  switch (p.type) {
    case 'LOAD_FAILED':
      return 'The speaker couldn’t play the sound';
    case 'LAUNCH_ERROR':
      return `The speaker couldn’t start playing${reason ? ` (${reason.toLowerCase().replace(/_/g, ' ')})` : ''}`;
    default:
      return `The speaker refused: ${String(p.type).toLowerCase().replace(/_/g, ' ')}${reason ? ` (${reason})` : ''}`;
  }
}
