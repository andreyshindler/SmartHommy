import { EventEmitter } from 'node:events';
import makeMdns from 'multicast-dns';
import type { SpeakerInfo } from './cast/speaker.js';
import type { Log } from './log.js';

export const CAST_SERVICE = '_googlecast._tcp.local';
/** What a speaker group calls itself in its TXT record. */
const GROUP_MODEL = 'Google Cast Group';

/** The parts of an mDNS record the parser uses. */
export interface MdnsRecord {
  name: string;
  type: string;
  data: unknown;
}

function txt(data: unknown): Record<string, string> {
  const parts = Array.isArray(data) ? data : [data];
  const out: Record<string, string> = {};
  for (const p of parts) {
    const s = Buffer.isBuffer(p) ? p.toString('utf8') : String(p ?? '');
    const eq = s.indexOf('=');
    if (eq > 0) out[s.slice(0, eq)] = s.slice(eq + 1);
  }
  return out;
}

/** Cast devices in one mDNS response (answers and additional records together). */
export function parseCastRecords(records: MdnsRecord[]): SpeakerInfo[] {
  const instances = records.filter((r) => r.type === 'PTR' && r.name === CAST_SERVICE).map((r) => String(r.data));
  const out: SpeakerInfo[] = [];
  for (const instance of new Set(instances)) {
    const srv = records.find((r) => r.type === 'SRV' && r.name === instance)?.data as { port?: number; target?: string } | undefined;
    const t = txt(records.find((r) => r.type === 'TXT' && r.name === instance)?.data);
    if (!srv?.port || !srv.target || !t.id) continue;
    const host = records.find((r) => r.type === 'A' && r.name === srv.target)?.data;
    if (typeof host !== 'string') continue;
    out.push({
      id: t.id,
      name: t.fn || instance.replace(`.${CAST_SERVICE}`, ''),
      ...(t.md ? { model: t.md } : {}),
      group: t.md === GROUP_MODEL,
      host,
      port: srv.port,
    });
  }
  return out;
}

/** Asks the network for Cast devices now and then; emits 'found' (SpeakerInfo) for each answer. */
export class Discovery extends EventEmitter {
  private mdns: ReturnType<typeof makeMdns> | null = null;
  private timer: NodeJS.Timeout | null = null;

  constructor(
    private readonly log: Log,
    private readonly everyMs = 30_000,
  ) {
    super();
  }

  start() {
    const mdns = makeMdns();
    this.mdns = mdns;
    mdns.on('response', (packet) => {
      const records = [...packet.answers, ...(packet.additionals ?? [])] as MdnsRecord[];
      for (const found of parseCastRecords(records)) this.emit('found', found);
    });
    mdns.on('error', (err: Error) => this.log.warn(`mDNS: ${err.message}`));
    const ask = () => mdns.query({ questions: [{ name: CAST_SERVICE, type: 'PTR' }] });
    ask();
    // A few quick asks at the start: answers get lost on busy Wi-Fi.
    setTimeout(ask, 1_000);
    setTimeout(ask, 3_000);
    this.timer = setInterval(ask, this.everyMs);
  }

  stop() {
    if (this.timer) clearInterval(this.timer);
    this.mdns?.destroy();
    this.mdns = null;
  }
}
