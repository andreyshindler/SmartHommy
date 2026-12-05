import { createServer, connect, type Server, type Socket } from 'node:net';
import { NS, RECEIVER, type Connector } from '../src/cast/connection.js';
import { encode, FrameReader } from '../src/cast/message.js';

/** Plain TCP instead of TLS, for talking to the fake device. */
export const tcpConnector: Connector = (host, port) =>
  new Promise((resolve, reject) => {
    const s = connect({ host, port }, () => resolve(s));
    s.once('error', reject);
  });

interface App {
  appId: string;
  displayName: string;
  sessionId: string;
  transportId: string;
  namespaces: { name: string }[];
}

/** A Cast speaker that answers like a real one, enough for the bridge's needs. */
export class FakeCastDevice {
  readonly received: { namespace: string; destinationId: string; payload: Record<string, any> }[] = [];
  volume = { level: 0.4, muted: false };
  apps: App[] = [];
  media: Record<string, any> | null = null;
  /** How long a loaded announcement "plays" before it reports finished. */
  playMs = 30;
  /** Make LOAD fail, like a speaker that can't fetch the URL. */
  failLoad = false;
  /** Stop answering pings, like a speaker that lost power. */
  silent = false;
  private server!: Server;
  private sockets = new Set<Socket>();
  port = 0;

  async start() {
    this.server = createServer((socket) => {
      this.sockets.add(socket);
      const reader = new FrameReader();
      socket.on('data', (chunk: Buffer) => {
        for (const m of reader.push(chunk)) this.handle(socket, m.namespace, m.sourceId, m.destinationId, JSON.parse(m.data));
      });
      socket.on('close', () => this.sockets.delete(socket));
      socket.on('error', () => {});
    });
    await new Promise<void>((r) => this.server.listen(0, '127.0.0.1', () => r()));
    this.port = (this.server.address() as { port: number }).port;
  }

  async stop() {
    for (const s of this.sockets) s.destroy();
    await new Promise<void>((r) => this.server.close(() => r()));
  }

  /** Drops every connection, like a reboot. */
  dropConnections() {
    for (const s of this.sockets) s.destroy();
  }

  /** Something else (e.g. Spotify on a phone) starts playing. */
  startApp(app: App, media: Record<string, any>) {
    this.apps = [app];
    this.media = media;
    this.broadcastReceiver();
  }

  sent(type: string) {
    return this.received.filter((r) => r.payload.type === type);
  }

  private receiverStatus(requestId = 0) {
    return { type: 'RECEIVER_STATUS', requestId, status: { volume: { ...this.volume, controlType: 'master' }, applications: this.apps } };
  }

  private mediaStatus(requestId = 0) {
    return { type: 'MEDIA_STATUS', requestId, status: this.media ? [this.media] : [] };
  }

  private broadcastReceiver() {
    for (const s of this.sockets) this.send(s, NS.receiver, RECEIVER, '*', this.receiverStatus());
  }

  private broadcastMedia() {
    const t = this.apps[0]?.transportId;
    if (t) for (const s of this.sockets) this.send(s, NS.media, t, '*', this.mediaStatus());
  }

  private send(socket: Socket, namespace: string, sourceId: string, destinationId: string, payload: unknown) {
    socket.write(encode({ sourceId, destinationId, namespace, data: JSON.stringify(payload) }));
  }

  private handle(socket: Socket, namespace: string, sourceId: string, destinationId: string, p: Record<string, any>) {
    this.received.push({ namespace, destinationId, payload: p });
    const reply = (ns: string, from: string, payload: unknown) => this.send(socket, ns, from, sourceId, payload);
    if (namespace === NS.heartbeat) {
      if (p.type === 'PING' && !this.silent) reply(NS.heartbeat, destinationId, { type: 'PONG' });
      return;
    }
    if (namespace === NS.receiver) {
      switch (p.type) {
        case 'GET_STATUS':
          return reply(NS.receiver, RECEIVER, this.receiverStatus(p.requestId));
        case 'SET_VOLUME':
          this.volume = { ...this.volume, ...p.volume };
          reply(NS.receiver, RECEIVER, this.receiverStatus(p.requestId));
          return this.broadcastReceiver();
        case 'LAUNCH':
          this.apps = [
            { appId: p.appId, displayName: 'Default Media Receiver', sessionId: 'session-2', transportId: 'transport-2', namespaces: [{ name: NS.media }] },
          ];
          this.media = null;
          return reply(NS.receiver, RECEIVER, this.receiverStatus(p.requestId));
        case 'STOP':
          this.apps = [];
          this.media = null;
          reply(NS.receiver, RECEIVER, this.receiverStatus(p.requestId));
          return this.broadcastReceiver();
      }
    }
    if (namespace === NS.media) {
      const from = this.apps[0]?.transportId ?? destinationId;
      switch (p.type) {
        case 'GET_STATUS':
          return reply(NS.media, from, this.mediaStatus(p.requestId));
        case 'LOAD':
          if (this.failLoad) return reply(NS.media, from, { type: 'LOAD_FAILED', requestId: p.requestId });
          this.media = { mediaSessionId: 7, playerState: 'PLAYING', media: { contentId: p.media.contentId, metadata: p.media.metadata } };
          reply(NS.media, from, this.mediaStatus(p.requestId));
          setTimeout(() => {
            this.media = { mediaSessionId: 7, playerState: 'IDLE', idleReason: 'FINISHED' };
            this.broadcastMedia();
          }, this.playMs);
          return;
        case 'PAUSE':
        case 'PLAY':
          if (this.media) this.media = { ...this.media, playerState: p.type === 'PAUSE' ? 'PAUSED' : 'PLAYING' };
          reply(NS.media, from, this.mediaStatus(p.requestId));
          return this.broadcastMedia();
      }
    }
  }
}
