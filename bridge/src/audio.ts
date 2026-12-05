import { randomUUID } from 'node:crypto';
import { createServer, type Server } from 'node:http';
import { networkInterfaces } from 'node:os';

/**
 * Serves announcement audio to the speakers over the home network: the speaker is
 * given a URL and fetches the sound itself. Clips are forgotten after a while.
 */
export class AudioServer {
  private readonly clips = new Map<string, { audio: Buffer; contentType: string; timer: NodeJS.Timeout }>();
  private server: Server | null = null;

  constructor(
    private readonly port: number,
    /** The address speakers reach the Pi at; found automatically if not set. */
    private readonly advertiseHost?: string,
    private readonly keepMs = 10 * 60_000,
  ) {}

  start(): Promise<void> {
    const server = createServer((req, res) => {
      const id = /^\/audio\/([0-9a-f-]{36})$/.exec(req.url ?? '')?.[1];
      const clip = id ? this.clips.get(id) : undefined;
      if (!clip || (req.method !== 'GET' && req.method !== 'HEAD')) {
        res.writeHead(404).end();
        return;
      }
      res.writeHead(200, { 'content-type': clip.contentType, 'content-length': clip.audio.length, 'cache-control': 'no-store' });
      res.end(req.method === 'HEAD' ? undefined : clip.audio);
    });
    this.server = server;
    return new Promise((resolve, reject) => {
      server.once('error', reject);
      server.listen(this.port, '0.0.0.0', () => resolve());
    });
  }

  get boundPort(): number {
    const a = this.server?.address();
    return typeof a === 'object' && a ? a.port : this.port;
  }

  /** Adds a clip; returns the URL the given speaker should fetch it from. */
  add(audio: Buffer, contentType: string, forHost: string): string {
    const id = randomUUID();
    const timer = setTimeout(() => this.clips.delete(id), this.keepMs);
    timer.unref();
    this.clips.set(id, { audio, contentType, timer });
    return `http://${this.advertiseHost ?? localAddressFor(forHost)}:${this.boundPort}/audio/${id}`;
  }

  stop() {
    for (const c of this.clips.values()) clearTimeout(c.timer);
    this.clips.clear();
    this.server?.close();
  }
}

const toInt = (ip: string) => ip.split('.').reduce((n, part) => (n << 8) + Number(part), 0) >>> 0;

/** This machine's IPv4 address on the same network as `target`, or its first one. */
export function localAddressFor(target: string, interfaces = networkInterfaces()): string {
  const v4 = Object.values(interfaces)
    .flat()
    .filter((i): i is NonNullable<typeof i> => !!i && i.family === 'IPv4' && !i.internal);
  const t = /^\d+\.\d+\.\d+\.\d+$/.test(target) ? toInt(target) : null;
  const same = t === null ? undefined : v4.find((i) => ((toInt(i.address) ^ t) & toInt(i.netmask)) === 0);
  const pick = same ?? v4[0];
  if (!pick) throw new Error('This machine has no network address the speakers can reach');
  return pick.address;
}
