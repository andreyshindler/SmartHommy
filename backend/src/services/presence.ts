import type { Db } from '../db/db.js';
import type { EventBus } from '../core/events.js';
import { NotFoundError } from './devices.js';

export interface PhonePresence {
  id: string;
  name: string;
  home: boolean;
  updatedAt: string;
}

export interface PresenceStatus {
  /** Someone is home; null while no phone reports. */
  anyoneHome: boolean | null;
  phones: PhonePresence[];
}

/** Who's home, from the phones' geofences. */
export class PresenceService {
  constructor(
    private readonly db: Db,
    private readonly bus: EventBus,
  ) {}

  async status(): Promise<PresenceStatus> {
    const rows = await this.db.query<{ phone_id: string; name: string; home: boolean; updated_at: Date | string }>(
      'SELECT phone_id, name, home, updated_at FROM presence ORDER BY name, phone_id',
    );
    const phones = rows.map((r) => ({ id: r.phone_id, name: r.name, home: r.home, updatedAt: new Date(r.updated_at).toISOString() }));
    return { anyoneHome: phones.length ? phones.some((p) => p.home) : null, phones };
  }

  async anyoneHome(): Promise<boolean | null> {
    return (await this.status()).anyoneHome;
  }

  /** A phone entered or left the home area (or said where it is when the geofence was set up). */
  async report(id: string, name: string, home: boolean): Promise<PresenceStatus> {
    const before = await this.status();
    const previous = before.phones.find((p) => p.id === id);
    await this.db.query(
      `INSERT INTO presence (phone_id, name, home) VALUES ($1, $2, $3)
       ON CONFLICT (phone_id) DO UPDATE SET name = EXCLUDED.name, home = EXCLUDED.home, updated_at = now()`,
      [id, name, home],
    );
    const after = await this.status();
    if (previous?.home !== home) {
      this.bus.publish({ type: 'presence.changed', anyoneHome: after.anyoneHome, wasAnyoneHome: before.anyoneHome, phone: { id, name, home } });
    }
    return after;
  }

  /**
   * A phone that stopped reporting (arrive & leave turned off, or an old phone).
   * Not an arrival or departure, so no automation runs.
   */
  async remove(id: string): Promise<PresenceStatus> {
    const rows = await this.db.query('DELETE FROM presence WHERE phone_id = $1 RETURNING phone_id', [id]);
    if (rows.length === 0) throw new NotFoundError('Phone not found');
    return this.status();
  }
}
