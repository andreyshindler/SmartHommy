import WebSocket from 'ws';
import type { AudioServer } from './audio.js';
import type { Log } from './log.js';
import { PROTOCOL_VERSION, type BridgeMessage, type ServerMessage } from './protocol.js';
import type { Speakers } from './speakers.js';
import type { Tts } from './tts.js';

export interface LinkOptions {
  serverUrl: string;
  token: string;
  name: string;
  version: string;
  speakers: Speakers;
  tts: Tts;
  audio: AudioServer;
  log: Log;
  /** Called with the pairing state each time the server tells it. */
  onPaired?: (paired: boolean) => void;
  retryMs?: number;
}

/** wss://host/api/v1/bridge from whatever form of the server's address was given. */
export function bridgeUrl(serverUrl: string): string {
  const u = new URL(serverUrl.includes('://') ? serverUrl : `https://${serverUrl}`);
  u.protocol = u.protocol === 'http:' || u.protocol === 'ws:' ? 'ws:' : 'wss:';
  u.pathname = `${u.pathname.replace(/\/+$/, '').replace(/\/api\/v1$/, '')}/api/v1/bridge`;
  u.search = '';
  return u.toString();
}

/** Keeps a WebSocket open to the SmartHommy server and does what it asks. */
export class ServerLink {
  private ws: WebSocket | null = null;
  private retry: NodeJS.Timeout | null = null;
  private retryMs: number;
  private stopped = false;
  private paired: boolean | null = null;

  constructor(private readonly opts: LinkOptions) {
    this.retryMs = opts.retryMs ?? 1_000;
    opts.speakers.on('list', () => this.send({ type: 'devices', devices: opts.speakers.list() }));
    opts.speakers.on('state', (device) => this.send({ type: 'state', device }));
  }

  start() {
    this.stopped = false;
    this.connect();
  }

  stop() {
    this.stopped = true;
    if (this.retry) clearTimeout(this.retry);
    this.ws?.close();
  }

  private connect() {
    const url = bridgeUrl(this.opts.serverUrl);
    const ws = new WebSocket(url, { headers: { authorization: `Bearer ${this.opts.token}` }, handshakeTimeout: 15_000 });
    this.ws = ws;
    ws.on('open', () => {
      this.opts.log.info(`Connected to ${url}`);
      this.retryMs = this.opts.retryMs ?? 1_000;
      this.send({ type: 'hello', name: this.opts.name, version: this.opts.version, protocol: PROTOCOL_VERSION });
      this.send({ type: 'devices', devices: this.opts.speakers.list() });
    });
    ws.on('message', (raw) => {
      let m: ServerMessage;
      try {
        m = JSON.parse(String(raw));
      } catch {
        return;
      }
      void this.handle(m);
    });
    ws.on('unexpected-response', (_req, res) => {
      this.opts.log.warn(
        res.statusCode === 401
          ? 'The server refused the bridge token'
          : `The server answered ${res.statusCode}; is SERVER_URL right and SmartHommy up to date?`,
      );
    });
    ws.on('error', (err) => this.opts.log.debug(`Server connection: ${err.message}`));
    ws.on('close', () => {
      if (this.ws !== ws) return;
      this.ws = null;
      if (this.stopped) return;
      this.opts.log.warn(`Lost the server; trying again in ${Math.round(this.retryMs / 1000)} s`);
      this.retry = setTimeout(() => {
        this.retry = null;
        this.connect();
      }, this.retryMs);
      this.retryMs = Math.min(this.retryMs * 2, 60_000);
    });
  }

  private send(m: BridgeMessage) {
    if (this.ws?.readyState === WebSocket.OPEN) this.ws.send(JSON.stringify(m));
  }

  /** Exposed for tests. */
  async handle(m: ServerMessage): Promise<void> {
    if (m.type === 'paired') {
      if (m.paired !== this.paired) this.opts.onPaired?.(m.paired);
      this.paired = m.paired;
      return;
    }
    try {
      if (m.type === 'command') await this.command(m.deviceId, m.command);
      else if (m.type === 'announce') await this.announce(m.deviceIds, m.message, m.volume);
      else return;
      this.send({ type: 'result', id: m.id, ok: true });
    } catch (err) {
      this.opts.log.warn(`${m.type === 'announce' ? 'Announcement' : 'Command'} failed: ${(err as Error).message}`);
      this.send({ type: 'result', id: m.id, ok: false, error: (err as Error).message });
    }
  }

  private speaker(id: string) {
    const s = this.opts.speakers.get(id);
    if (!s) throw new Error('The bridge doesn’t know that speaker');
    return s;
  }

  private async command(deviceId: string, cmd: Extract<ServerMessage, { type: 'command' }>['command']) {
    const s = this.speaker(deviceId);
    if (cmd.capability === 'Volume') await s.setVolume(cmd.params);
    else if (cmd.capability === 'Media') await s.mediaAction(cmd.params.action);
    else throw new Error('Speakers can’t do that');
  }

  private async announce(deviceIds: string[], message: string, volume?: number) {
    const speakers = deviceIds.map((id) => this.speaker(id));
    const { audio, contentType } = await this.opts.tts.speak(message);
    const results = await Promise.allSettled(
      speakers.map((s) => s.play(this.opts.audio.add(audio, contentType, s.info.host), contentType, volume)),
    );
    const failed = results.flatMap((r, i) => (r.status === 'rejected' ? [`${speakers[i]!.info.name}: ${(r.reason as Error).message}`] : []));
    if (failed.length === results.length) throw new Error((results[0] as PromiseRejectedResult).reason.message);
    if (failed.length) throw new Error(`Not heard everywhere. ${failed.join('; ')}`);
  }
}
