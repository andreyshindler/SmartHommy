import { z } from 'zod';
import type { Db } from '../db/db.js';
import { isValidTimeZone } from '../core/clock.js';
import { BadRequestError } from './devices.js';

export interface HomeSettings {
  /** IANA name, e.g. "Europe/Berlin". Schedules use this wall clock. */
  timeZone: string;
  /** Needed for sunrise/sunset; null until set. */
  latitude: number | null;
  longitude: number | null;
}

export const settingsPatchSchema = z
  .object({
    timeZone: z.string().min(1).max(64),
    latitude: z.number().min(-90).max(90).nullable(),
    longitude: z.number().min(-180).max(180).nullable(),
  })
  .partial()
  .strict();

/** Home-wide settings in the key/value `settings` table. */
export class SettingsService {
  private cached: HomeSettings | null = null;
  private readonly listeners = new Set<(s: HomeSettings) => void>();

  constructor(
    private readonly db: Db,
    private readonly defaultTimeZone: string,
  ) {}

  async get(): Promise<HomeSettings> {
    if (this.cached) return this.cached;
    const [row] = await this.db.query<{ value: Partial<HomeSettings> }>("SELECT value FROM settings WHERE key = 'home'");
    const v = row?.value ?? {};
    this.cached = {
      timeZone: v.timeZone && isValidTimeZone(v.timeZone) ? v.timeZone : this.defaultTimeZone,
      latitude: v.latitude ?? null,
      longitude: v.longitude ?? null,
    };
    return this.cached;
  }

  async update(patch: z.infer<typeof settingsPatchSchema>): Promise<HomeSettings> {
    if (patch.timeZone !== undefined && !isValidTimeZone(patch.timeZone)) {
      throw new BadRequestError(`Unknown time zone "${patch.timeZone}"`);
    }
    const next = { ...(await this.get()), ...patch };
    if ((next.latitude === null) !== (next.longitude === null)) {
      throw new BadRequestError('Set both latitude and longitude, or neither');
    }
    await this.db.query(
      `INSERT INTO settings (key, value) VALUES ('home', $1)
       ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value, updated_at = now()`,
      [JSON.stringify(next)],
    );
    this.cached = next;
    for (const l of this.listeners) l(next);
    return next;
  }

  onChange(listener: (s: HomeSettings) => void): void {
    this.listeners.add(listener);
  }
}
