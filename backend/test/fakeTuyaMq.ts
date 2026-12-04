import { createCipheriv, createHash, randomBytes, randomUUID } from 'node:crypto';
import type { AddressInfo } from 'node:net';
import { WebSocketServer, type WebSocket } from 'ws';

/**
 * Local stand-in for Tuya's message service (Pulsar WebSocket consumer API).
 * Auth and encryption are implemented here independently of the app code.
 */
export class FakeTuyaMq {
  readonly acks: string[] = [];
  connectionCount = 0;
  rejectedCount = 0;
  private server!: WebSocketServer;
  private readonly clients = new Set<WebSocket>();
  private ackWaiters: { id: string; resolve: () => void }[] = [];

  constructor(private readonly opts: { accessId: string; accessSecret: string; topic?: string }) {}

  get endpoint(): string {
    return `ws://127.0.0.1:${(this.server.address() as AddressInfo).port}/`;
  }

  async start(): Promise<void> {
    const md5 = (s: string) => createHash('md5').update(s).digest('hex');
    const expectedPassword = md5(this.opts.accessId + md5(this.opts.accessSecret)).substring(8, 24);
    const expectedPath = `/ws/v2/consumer/persistent/${this.opts.accessId}/out/${this.opts.topic ?? 'event'}/${this.opts.accessId}-sub`;

    this.server = new WebSocketServer({
      host: '127.0.0.1',
      port: 0,
      verifyClient: (info, done) => {
        const url = new URL(info.req.url ?? '/', 'http://x');
        const ok =
          url.pathname === expectedPath &&
          url.searchParams.get('subscriptionType') === 'Failover' &&
          info.req.headers.username === this.opts.accessId &&
          info.req.headers.password === expectedPassword;
        if (!ok) this.rejectedCount++;
        done(ok, ok ? undefined : 401);
      },
    });
    this.server.on('connection', (ws) => {
      this.connectionCount++;
      this.clients.add(ws);
      ws.on('close', () => this.clients.delete(ws));
      ws.on('message', (raw) => {
        const { messageId } = JSON.parse(String(raw)) as { messageId: string };
        this.acks.push(messageId);
        this.ackWaiters = this.ackWaiters.filter((w) => (w.id === messageId ? (w.resolve(), false) : true));
      });
    });
    await new Promise<void>((resolve) => this.server.once('listening', () => resolve()));
  }

  get connected(): number {
    return this.clients.size;
  }

  /** Encrypt `body` like Tuya does and push it to every consumer. Resolves with the message id once acked. */
  async publish(body: unknown, mode: 'aes_gcm' | 'aes_ecb' = 'aes_gcm'): Promise<string> {
    const key = Buffer.from(this.opts.accessSecret.substring(8, 24), 'utf8');
    const plain = Buffer.from(JSON.stringify(body), 'utf8');
    let data: string;
    if (mode === 'aes_gcm') {
      const nonce = randomBytes(12);
      const c = createCipheriv('aes-128-gcm', key, nonce);
      const ct = Buffer.concat([c.update(plain), c.final()]);
      data = Buffer.concat([nonce, ct, c.getAuthTag()]).toString('base64');
    } else {
      const c = createCipheriv('aes-128-ecb', key, null);
      data = Buffer.concat([c.update(plain), c.final()]).toString('base64');
    }
    return this.publishRaw({ data, protocol: 4, pv: '2.0', sign: 'unused', t: Date.now() }, mode === 'aes_gcm' ? { em: 'aes_gcm' } : {});
  }

  /** Push an envelope as-is (for malformed-message tests). */
  async publishRaw(envelope: unknown, properties: Record<string, string> = {}): Promise<string> {
    const messageId = randomUUID();
    const frame = JSON.stringify({
      messageId,
      payload: Buffer.from(JSON.stringify(envelope)).toString('base64'),
      properties,
      publishTime: new Date().toISOString(),
    });
    const acked = new Promise<void>((resolve) => this.ackWaiters.push({ id: messageId, resolve }));
    for (const c of this.clients) c.send(frame);
    await acked;
    return messageId;
  }

  /** Drop every consumer connection (simulates a network blip). */
  dropAll(): void {
    for (const c of this.clients) c.terminate();
  }

  async close(): Promise<void> {
    this.dropAll();
    await new Promise<void>((resolve) => this.server.close(() => resolve()));
  }
}

/** Poll until `fn` returns truthy (or time out). */
export async function waitFor<T>(fn: () => T | Promise<T>, timeoutMs = 3000): Promise<T> {
  const start = Date.now();
  for (;;) {
    const v = await fn();
    if (v) return v;
    if (Date.now() - start > timeoutMs) throw new Error('waitFor timed out');
    await new Promise((r) => setTimeout(r, 20));
  }
}
