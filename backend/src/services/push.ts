import { createHash } from 'node:crypto';
import type { FastifyBaseLogger } from 'fastify';
import type { Db } from '../db/db.js';
import type { FcmClient, FirebaseAppConfig } from '../push/firebase.js';
import { BadRequestError, NotFoundError } from './devices.js';

export interface PushDevice {
  /** A short hash of the token, so the token itself never leaves the server again. */
  id: string;
  name: string;
  createdAt: string;
  lastSeenAt: string;
}

export interface Notification {
  title: string;
  body: string;
  /** Notifications with the same tag replace each other on the phone. */
  tag?: string;
}

const idOf = (token: string) => createHash('sha256').update(token).digest('hex').slice(0, 16);

/** Push notifications to the phones that run the app. */
export class PushService {
  constructor(
    private readonly db: Db,
    private readonly fcm: FcmClient | null,
    readonly firebase: FirebaseAppConfig | null,
    private readonly log: FastifyBaseLogger,
  ) {}

  get configured(): boolean {
    return this.fcm !== null && this.firebase !== null;
  }

  async devices(): Promise<PushDevice[]> {
    const rows = await this.db.query<{ token: string; name: string; created_at: Date | string; last_seen_at: Date | string }>(
      'SELECT token, name, created_at, last_seen_at FROM push_devices ORDER BY created_at',
    );
    return rows.map((r) => ({
      id: idOf(r.token),
      name: r.name,
      createdAt: new Date(r.created_at).toISOString(),
      lastSeenAt: new Date(r.last_seen_at).toISOString(),
    }));
  }

  /** A phone's current token; called on every app start, so last_seen_at says which phones are still in use. */
  async register(token: string, name: string): Promise<PushDevice> {
    if (!this.configured) throw new BadRequestError('Push notifications aren’t set up on the server');
    await this.db.query(
      `INSERT INTO push_devices (token, name) VALUES ($1, $2)
       ON CONFLICT (token) DO UPDATE SET name = EXCLUDED.name, last_seen_at = now()`,
      [token, name],
    );
    return (await this.devices()).find((d) => d.id === idOf(token))!;
  }

  async unregisterToken(token: string): Promise<void> {
    await this.db.query('DELETE FROM push_devices WHERE token = $1', [token]);
  }

  async remove(id: string): Promise<void> {
    const rows = await this.db.query<{ token: string }>('SELECT token FROM push_devices');
    const token = rows.find((r) => idOf(r.token) === id)?.token;
    if (!token) throw new NotFoundError('Phone not found');
    await this.unregisterToken(token);
  }

  /** Sends to every phone. Throws when nothing could be delivered, with a reason a person can act on. */
  async notify(n: Notification): Promise<{ sent: number }> {
    if (!this.fcm) throw new BadRequestError('Push notifications aren’t set up on the server');
    const rows = await this.db.query<{ token: string; name: string }>('SELECT token, name FROM push_devices');
    if (rows.length === 0) throw new BadRequestError('No phone has notifications turned on. Open SmartHommy on your phone and allow them.');
    let sent = 0;
    const errors: string[] = [];
    const data = { title: n.title, body: n.body, ...(n.tag ? { tag: n.tag } : {}) };
    for (const row of rows) {
      try {
        if ((await this.fcm.send(row.token, data)) === 'gone') {
          this.log.info({ phone: row.name }, 'Phone no longer takes notifications; forgetting it');
          await this.unregisterToken(row.token);
        } else {
          sent++;
        }
      } catch (err) {
        errors.push((err as Error).message);
      }
    }
    if (sent === 0) {
      throw new BadRequestError(errors[0] ?? 'No phone takes notifications any more. Open SmartHommy on your phone to turn them on again.');
    }
    if (errors.length) this.log.warn({ errors }, 'Some notifications were not delivered');
    return { sent };
  }
}
