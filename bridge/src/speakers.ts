import { EventEmitter } from 'node:events';
import { readFile, writeFile, rename } from 'node:fs/promises';
import type { Connector } from './cast/connection.js';
import { Speaker, type SpeakerInfo } from './cast/speaker.js';
import type { Log } from './log.js';
import type { BridgeDevice } from './protocol.js';

/**
 * Every speaker the bridge knows. Remembered in a file, so after a restart they're
 * back at once, before mDNS answers (and the server doesn't think they're gone).
 * Emits 'list' (BridgeDevice[]) when one is added and 'state' (BridgeDevice) when one changes.
 */
export class Speakers extends EventEmitter {
  private readonly byId = new Map<string, Speaker>();

  constructor(
    private readonly opts: { log: Log; file?: string; connector?: Connector; retryMs?: number; heartbeatMs?: number; announceTimeoutMs?: number },
  ) {
    super();
  }

  async load() {
    if (!this.opts.file) return;
    try {
      const saved = JSON.parse(await readFile(this.opts.file, 'utf8')) as SpeakerInfo[];
      for (const info of saved) this.found(info, false);
      if (saved.length) this.opts.log.info(`Remembered ${saved.length} speaker(s); reconnecting`);
    } catch {
      // First start, or an unreadable file: mDNS will find them.
    }
  }

  found(info: SpeakerInfo, save = true) {
    const known = this.byId.get(info.id);
    if (known) {
      const before = JSON.stringify(known.info);
      known.update(info);
      if (save && before !== JSON.stringify(info)) void this.save();
      return;
    }
    const speaker = new Speaker(info, {
      log: this.opts.log,
      connector: this.opts.connector,
      retryMs: this.opts.retryMs,
      heartbeatMs: this.opts.heartbeatMs,
      announceTimeoutMs: this.opts.announceTimeoutMs,
    });
    this.byId.set(info.id, speaker);
    speaker.on('change', (d: BridgeDevice) => this.emit('state', d));
    this.opts.log.info(`Found ${info.group ? 'speaker group' : 'speaker'} “${info.name}” at ${info.host}`);
    speaker.start();
    if (save) void this.save();
    this.emit('list', this.list());
  }

  get(id: string): Speaker | undefined {
    return this.byId.get(id);
  }

  list(): BridgeDevice[] {
    return [...this.byId.values()].map((s) => s.snapshot()).sort((a, b) => a.name.localeCompare(b.name));
  }

  stop() {
    for (const s of this.byId.values()) s.stop();
  }

  private async save() {
    if (!this.opts.file) return;
    const tmp = `${this.opts.file}.tmp`;
    try {
      await writeFile(tmp, JSON.stringify([...this.byId.values()].map((s) => s.info), null, 2));
      await rename(tmp, this.opts.file);
    } catch (err) {
      this.opts.log.warn(`Couldn't save the speaker list: ${(err as Error).message}`);
    }
  }
}
