import { EventEmitter } from 'node:events';
import { isDeepStrictEqual } from 'node:util';
import type { Log } from '../log.js';
import type { BridgeDevice, MediaState, MediaStatus } from '../protocol.js';
import { CastConnection, NS, RECEIVER, tlsConnector, type Connector, type Incoming } from './connection.js';

/** Google's built-in player for a plain audio URL. */
export const DEFAULT_MEDIA_RECEIVER = 'CC1AD845';
/** The "nothing running" screen apps; not worth reporting as an app. */
const IDLE_APPS = new Set(['E8C28D3C']);

/** Where a speaker is, from mDNS. */
export interface SpeakerInfo {
  id: string;
  name: string;
  model?: string;
  group: boolean;
  host: string;
  port: number;
}

interface RunningApp {
  appId: string;
  name: string;
  sessionId: string;
  transportId: string;
  media: boolean;
}

export interface SpeakerOptions {
  connector?: Connector;
  log: Log;
  /** First wait before reconnecting; doubles up to a minute. */
  retryMs?: number;
  heartbeatMs?: number;
  /** Longest an announcement may take to play. */
  announceTimeoutMs?: number;
}

const playerStatus = (s: unknown): MediaStatus =>
  s === 'PLAYING' ? 'playing' : s === 'PAUSED' ? 'paused' : s === 'BUFFERING' || s === 'LOADING' ? 'buffering' : 'idle';

/**
 * One Cast speaker or speaker group: stays connected, follows its volume and what
 * it plays, and carries out commands. Emits 'change' when what it reports changes.
 */
export class Speaker extends EventEmitter {
  private conn: CastConnection | null = null;
  private online = false;
  private volume = { level: 0, muted: false };
  private media: MediaState = { status: 'idle' };
  private app: RunningApp | null = null;
  private mediaSessionId: number | null = null;
  private retry: NodeJS.Timeout | null = null;
  private retryMs: number;
  private stopped = true;
  private last: BridgeDevice | null = null;

  constructor(
    public info: SpeakerInfo,
    private readonly opts: SpeakerOptions,
  ) {
    super();
    this.retryMs = opts.retryMs ?? 2_000;
  }

  snapshot(): BridgeDevice {
    return {
      id: this.info.id,
      name: this.info.name,
      ...(this.info.model ? { model: this.info.model } : {}),
      group: this.info.group,
      online: this.online,
      volume: { ...this.volume },
      media: { ...this.media },
    };
  }

  start() {
    this.stopped = false;
    void this.connect();
  }

  stop() {
    this.stopped = true;
    if (this.retry) clearTimeout(this.retry);
    this.retry = null;
    this.conn?.close();
  }

  /** mDNS saw it again, perhaps somewhere new. */
  update(info: SpeakerInfo) {
    const moved = info.host !== this.info.host || info.port !== this.info.port;
    const renamed = info.name !== this.info.name;
    this.info = info;
    if (moved && this.conn?.open) this.conn.close(new Error('The speaker moved'));
    else if (moved && !this.conn?.open && this.retry) {
      clearTimeout(this.retry);
      this.retry = null;
      void this.connect();
    }
    if (renamed) this.changed();
  }

  /* ------------------------------ commands ------------------------------ */

  async setVolume(v: { level?: number; muted?: boolean }) {
    const conn = this.need();
    if (v.level !== undefined) {
      await conn.request(NS.receiver, RECEIVER, { type: 'SET_VOLUME', volume: { level: Math.max(0, Math.min(100, v.level)) / 100 } });
    }
    if (v.muted !== undefined) {
      await conn.request(NS.receiver, RECEIVER, { type: 'SET_VOLUME', volume: { muted: v.muted } });
    }
  }

  async mediaAction(action: 'play' | 'pause' | 'stop') {
    const conn = this.need();
    const app = this.app;
    if (action === 'stop') {
      if (app) await conn.request(NS.receiver, RECEIVER, { type: 'STOP', sessionId: app.sessionId });
      return;
    }
    if (!app?.media || this.mediaSessionId === null) throw new Error(`Nothing is playing on ${this.info.name}`);
    conn.join(app.transportId);
    await conn.request(NS.media, app.transportId, { type: action.toUpperCase(), mediaSessionId: this.mediaSessionId });
  }

  /**
   * Plays a sound (an announcement), at this volume if given, and waits for it to
   * finish. Whatever was playing stops; the volume is put back afterwards.
   */
  async play(url: string, contentType: string, volume?: number): Promise<void> {
    const conn = this.need();
    const before = { ...this.volume };
    if (volume !== undefined) await this.setVolume({ level: volume, muted: false });
    try {
      const status = await conn.request(NS.receiver, RECEIVER, { type: 'LAUNCH', appId: DEFAULT_MEDIA_RECEIVER }, 20_000);
      const app = runningApps(status).find((a) => a.appId === DEFAULT_MEDIA_RECEIVER);
      if (!app) throw new Error(`${this.info.name} didn’t start its player`);
      conn.join(app.transportId);
      const finished = this.waitUntilDone(conn, app.transportId);
      try {
        await conn.request(
          NS.media,
          app.transportId,
          {
            type: 'LOAD',
            autoplay: true,
            currentTime: 0,
            media: { contentId: url, contentType, streamType: 'BUFFERED', metadata: { metadataType: 0, title: 'SmartHommy' } },
          },
          20_000,
        );
      } catch (err) {
        finished.cancel();
        throw err;
      }
      await finished.promise;
      await conn.request(NS.receiver, RECEIVER, { type: 'STOP', sessionId: app.sessionId }).catch(() => {});
    } finally {
      if (volume !== undefined && this.conn?.open) {
        await this.setVolume({ level: before.level, muted: before.muted }).catch(() => {});
      }
    }
  }

  /* ------------------------------ internals ----------------------------- */

  private need(): CastConnection {
    if (!this.conn?.open) throw new Error(`${this.info.name} isn’t reachable`);
    return this.conn;
  }

  private waitUntilDone(conn: CastConnection, transportId: string) {
    let cancel = () => {};
    const promise = new Promise<void>((resolve, reject) => {
      let started = false;
      const done = (err?: Error) => {
        clearTimeout(timer);
        conn.off('message', onMessage);
        conn.off('close', onClose);
        if (err) reject(err);
        else resolve();
      };
      const onMessage = (m: Incoming) => {
        if (m.namespace !== NS.media || m.sourceId !== transportId || m.payload.type !== 'MEDIA_STATUS') return;
        const s = (m.payload.status as Record<string, unknown>[] | undefined)?.[0];
        if (!s) return;
        if (s.playerState !== 'IDLE') {
          started = true;
          return;
        }
        if (s.idleReason === 'ERROR') done(new Error(`${this.info.name} couldn’t play the announcement`));
        else if (s.idleReason || started) done();
      };
      const onClose = () => done(new Error(`${this.info.name} disconnected`));
      // Never hang on a speaker that forgets to say it finished.
      const timer = setTimeout(() => done(), this.opts.announceTimeoutMs ?? 60_000);
      conn.on('message', onMessage);
      conn.once('close', onClose);
      cancel = () => done();
    });
    return { promise, cancel: () => cancel() };
  }

  private async connect() {
    if (this.stopped) return;
    const conn = new CastConnection(this.opts.connector ?? tlsConnector, { heartbeatMs: this.opts.heartbeatMs });
    conn.on('message', (m: Incoming) => this.onMessage(m));
    conn.once('close', (err?: Error) => {
      if (this.conn !== conn) return;
      this.conn = null;
      this.online = false;
      this.app = null;
      this.mediaSessionId = null;
      this.media = { status: 'idle' };
      this.changed();
      if (!this.stopped) {
        this.opts.log.debug(`${this.info.name}: disconnected${err ? ` (${err.message})` : ''}`);
        this.schedule();
      }
    });
    try {
      await conn.connect(this.info.host, this.info.port);
    } catch (err) {
      this.opts.log.debug(`${this.info.name}: can't connect to ${this.info.host}:${this.info.port} (${(err as Error).message})`);
      this.schedule();
      return;
    }
    if (this.stopped) {
      conn.close();
      return;
    }
    this.conn = conn;
    this.online = true;
    this.retryMs = this.opts.retryMs ?? 2_000;
    this.opts.log.info(`${this.info.name}: connected (${this.info.host})`);
    this.changed();
    conn.request(NS.receiver, RECEIVER, { type: 'GET_STATUS' }).catch(() => {});
  }

  private schedule() {
    if (this.stopped || this.retry) return;
    this.retry = setTimeout(() => {
      this.retry = null;
      void this.connect();
    }, this.retryMs);
    this.retryMs = Math.min(this.retryMs * 2, 60_000);
  }

  private onMessage(m: Incoming) {
    const p = m.payload;
    if (m.namespace === NS.receiver && p.type === 'RECEIVER_STATUS') {
      const status = (p.status ?? {}) as { volume?: { level?: number; muted?: boolean } };
      if (status.volume) {
        this.volume = {
          level: status.volume.level !== undefined ? Math.round(status.volume.level * 100) : this.volume.level,
          muted: status.volume.muted ?? this.volume.muted,
        };
      }
      const app = runningApps(p).find((a) => !IDLE_APPS.has(a.appId)) ?? null;
      const changedApp = app?.transportId !== this.app?.transportId;
      this.app = app;
      if (!app) {
        this.mediaSessionId = null;
        this.media = { status: 'idle' };
      } else {
        if (changedApp) {
          this.mediaSessionId = null;
          this.media = { status: 'idle', app: app.name };
          if (app.media && this.conn?.open) {
            this.conn.join(app.transportId);
            this.conn.request(NS.media, app.transportId, { type: 'GET_STATUS' }).catch(() => {});
          }
        }
        this.media = { ...this.media, app: app.name };
      }
      this.changed();
    } else if (m.namespace === NS.media && p.type === 'MEDIA_STATUS' && m.sourceId === this.app?.transportId) {
      const s = (p.status as Record<string, unknown>[] | undefined)?.[0];
      if (!s) {
        this.mediaSessionId = null;
        this.media = { status: 'idle', ...(this.app ? { app: this.app.name } : {}) };
      } else {
        if (typeof s.mediaSessionId === 'number') this.mediaSessionId = s.mediaSessionId;
        const meta = ((s.media as Record<string, unknown> | undefined)?.metadata ?? null) as Record<string, unknown> | null;
        const status = playerStatus(s.playerState);
        this.media = {
          status,
          ...(this.app ? { app: this.app.name } : {}),
          // Status updates often leave the metadata out; keep what we had for the same item.
          ...(meta
            ? {
                ...(typeof meta.title === 'string' ? { title: meta.title } : {}),
                ...(typeof meta.artist === 'string' ? { artist: meta.artist } : {}),
              }
            : status === 'idle'
              ? {}
              : { ...(this.media.title ? { title: this.media.title } : {}), ...(this.media.artist ? { artist: this.media.artist } : {}) }),
        };
        if (status === 'idle') this.mediaSessionId = null;
      }
      this.changed();
    }
  }

  private changed() {
    const now = this.snapshot();
    if (isDeepStrictEqual(now, this.last)) return;
    this.last = now;
    this.emit('change', now);
  }
}

function runningApps(payload: Record<string, unknown>): RunningApp[] {
  const apps = ((payload.status as Record<string, unknown> | undefined)?.applications ?? []) as Record<string, unknown>[];
  return apps
    .filter((a) => typeof a.appId === 'string' && typeof a.transportId === 'string')
    .map((a) => ({
      appId: a.appId as string,
      name: (a.displayName as string | undefined) ?? (a.appId as string),
      sessionId: String(a.sessionId ?? ''),
      transportId: a.transportId as string,
      media: ((a.namespaces ?? []) as { name?: string }[]).some((n) => n.name === NS.media),
    }));
}
