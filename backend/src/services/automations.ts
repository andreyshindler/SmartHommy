import { randomUUID } from 'node:crypto';
import { isDeepStrictEqual } from 'node:util';
import type { FastifyBaseLogger } from 'fastify';
import type { PushService } from './push.js';
import type { PresenceService } from './presence.js';
import type { z } from 'zod';
import type { Db } from '../db/db.js';
import type { EventBus, HomeEvent } from '../core/events.js';
import type { Device } from '../core/model.js';
import {
  matches,
  referencedDevices,
  type Action,
  type Automation,
  type automationInputSchema,
  type Condition,
  type Trigger,
} from '../core/automation.js';
import { addDays, localTime, minuteOfDay, parseHm, zonedTime } from '../core/clock.js';
import { isSunUp, sunTimes } from '../core/sun.js';
import { BadRequestError, NotFoundError, type DeviceService } from './devices.js';
import type { SceneService } from './scenes.js';
import type { HomeSettings, SettingsService } from './settings.js';

interface AutomationRow {
  id: string;
  name: string;
  enabled: boolean;
  trigger: Trigger;
  conditions: Condition[];
  actions: Action[];
  last_run_at: Date | string | null;
  last_status: 'ok' | 'error' | null;
  last_error: string | null;
}

const toAutomation = (r: AutomationRow): Automation => ({
  id: r.id,
  name: r.name,
  enabled: r.enabled,
  trigger: r.trigger,
  conditions: r.conditions,
  actions: r.actions,
  lastRunAt: r.last_run_at ? new Date(r.last_run_at).toISOString() : null,
  lastStatus: r.last_status,
  lastError: r.last_error,
});

export type AutomationInput = z.infer<typeof automationInputSchema>;

/** What the API returns: the stored automation plus things the app shows. */
export interface AutomationView extends Automation {
  nextRunAt: string | null;
  /** Reasons it can't run as configured, in plain words. */
  problems: string[];
}

export interface RunStep {
  action: Action['type'];
  ok: boolean;
  error?: string;
}

export interface AutomationRun {
  id: string;
  at: string;
  source: 'trigger' | 'manual';
  ok: boolean;
  error: string | null;
  steps: RunStep[];
}

/** Device-trigger bookkeeping: fire on the change into the matching state, optionally after it has held. */
interface DeviceTriggerState {
  trigger: Trigger;
  matched: boolean;
  /** When it started matching, while waiting out `forMinutes`. */
  since: number | null;
}

const MAX_RUNS_PER_WINDOW = 20;
const RUN_WINDOW_MS = 10 * 60_000;
const RUNS_KEPT = 50;
const NO_LOCATION = 'Set your home location in Settings to use sunrise and sunset.';

const errorMessage = (err: unknown) => (err instanceof Error ? err.message : String(err));

/**
 * Stores automations and runs them. A minute tick handles time and sun
 * triggers (and "for N minutes" device triggers); device triggers react to
 * the event bus. Single process, so state lives in memory; a pending
 * "for N minutes" restarts its wait after a server restart.
 */
/** Speaks messages on speakers; the integration manager in the app. */
export interface Announcer {
  announce(deviceIds: string[], message: string, volume?: number): Promise<void>;
}

/** A device announcements can go to: one with playback, i.e. a speaker. */
export const isSpeaker = (d: Device) => d.capabilities.some((c) => c.type === 'Media');

export class AutomationService {
  /** Injected for tests. */
  now: () => Date = () => new Date();

  private enabled: Automation[] = [];
  private deviceStates = new Map<string, DeviceTriggerState>();
  private firedMinute = new Map<string, number>();
  private running = new Set<string>();
  private recentRuns = new Map<string, number[]>();
  private throttled = new Set<string>();
  private settings: HomeSettings | null = null;
  private timer: NodeJS.Timeout | null = null;
  private unsubscribe: (() => void) | null = null;
  private stopped = true;
  private readonly sleepers = new Set<() => void>();
  private readonly inflight = new Set<Promise<unknown>>();

  constructor(
    private readonly db: Db,
    private readonly bus: EventBus,
    private readonly devices: DeviceService,
    private readonly scenes: SceneService,
    private readonly settingsService: SettingsService,
    private readonly log: FastifyBaseLogger,
    private readonly push?: PushService,
    private readonly presence?: PresenceService,
    private readonly announcer?: Announcer,
  ) {
    scenes.usedBy = async (sceneId) =>
      (await this.list()).filter((a) => a.actions.some((x) => x.type === 'scene' && x.sceneId === sceneId)).map((a) => a.name);
    settingsService.onChange((s) => {
      this.settings = s;
    });
  }

  /* ------------------------------ Storage ------------------------------ */

  async list(): Promise<AutomationView[]> {
    const rows = await this.db.query<AutomationRow>('SELECT * FROM automations ORDER BY name');
    return this.views(rows.map(toAutomation));
  }

  async get(id: string): Promise<AutomationView> {
    return (await this.views([await this.getStored(id)]))[0]!;
  }

  async create(input: AutomationInput): Promise<AutomationView> {
    await this.validate(input);
    const [row] = await this.db.query<AutomationRow>(
      `INSERT INTO automations (id, name, enabled, trigger, conditions, actions) VALUES ($1, $2, $3, $4, $5, $6) RETURNING *`,
      [randomUUID(), input.name, input.enabled, JSON.stringify(input.trigger), JSON.stringify(input.conditions), JSON.stringify(input.actions)],
    );
    await this.reload();
    return this.get(row!.id);
  }

  async update(id: string, patch: Partial<AutomationInput>): Promise<AutomationView> {
    const current = await this.getStored(id);
    const next = { ...current, ...patch };
    if (patch.trigger || patch.conditions || patch.actions) await this.validate(next);
    await this.db.query(
      `UPDATE automations SET name = $2, enabled = $3, trigger = $4, conditions = $5, actions = $6, updated_at = now() WHERE id = $1`,
      [id, next.name, next.enabled, JSON.stringify(next.trigger), JSON.stringify(next.conditions), JSON.stringify(next.actions)],
    );
    await this.reload();
    return this.get(id);
  }

  async remove(id: string): Promise<void> {
    await this.getStored(id);
    await this.db.query('DELETE FROM automations WHERE id = $1', [id]);
    await this.reload();
  }

  async runs(id: string): Promise<AutomationRun[]> {
    await this.getStored(id);
    const rows = await this.db.query<{ id: string; at: Date | string; source: 'trigger' | 'manual'; ok: boolean; error: string | null; steps: RunStep[] }>(
      'SELECT * FROM automation_runs WHERE automation_id = $1 ORDER BY at DESC, id DESC LIMIT $2',
      [id, RUNS_KEPT],
    );
    return rows.map((r) => ({ id: String(r.id), at: new Date(r.at).toISOString(), source: r.source, ok: r.ok, error: r.error, steps: r.steps }));
  }

  private async getStored(id: string): Promise<Automation> {
    const [row] = await this.db.query<AutomationRow>('SELECT * FROM automations WHERE id = $1', [id]);
    if (!row) throw new NotFoundError('Automation not found');
    return toAutomation(row);
  }

  private async validate(a: Pick<AutomationInput, 'trigger' | 'conditions' | 'actions'>): Promise<void> {
    for (const id of referencedDevices(a)) {
      if (!(await this.devices.get(id).catch(() => null))) throw new BadRequestError(`Device ${id} not found`);
    }
    for (const action of a.actions) {
      if (action.type === 'scene') await this.scenes.get(action.sceneId).catch(() => {
        throw new BadRequestError(`Scene ${action.sceneId} not found`);
      });
      if (action.type === 'announce') {
        for (const id of action.deviceIds) {
          const device = await this.devices.get(id);
          if (!isSpeaker(device)) throw new BadRequestError(`${device.name} can't make announcements`);
        }
      }
      if (action.type === 'device') {
        const device = await this.devices.get(action.deviceId);
        if (!device.capabilities.some((c) => c.type === action.command.capability)) {
          throw new BadRequestError(`${device.name} does not support ${action.command.capability}`);
        }
      }
    }
    if (a.conditions.some((c) => c.type === 'time' && c.after === c.before)) {
      throw new BadRequestError('A time window needs different start and end times');
    }
  }

  private async views(list: Automation[]): Promise<AutomationView[]> {
    const settings = await this.settingsService.get();
    const deviceIds = new Set((await this.devices.list()).map((d) => d.id));
    const sceneIds = new Set((await this.scenes.list()).map((s) => s.id));
    const notifies = list.some((a) => a.actions.some((x) => x.type === 'notify'));
    const pushProblem = !notifies
      ? null
      : !this.push?.configured
        ? 'Sends a notification, but push notifications aren’t set up on the server.'
        : (await this.push.devices()).length === 0
          ? 'Sends a notification, but no phone has notifications turned on.'
          : null;
    const usesPresence = (a: Automation) => a.trigger.type === 'presence' || a.conditions.some((c) => c.type === 'presence');
    const nobodyReports = list.some(usesPresence) && (await this.presence?.anyoneHome()) == null;
    const now = this.now();
    return list.map((a) => {
      const problems: string[] = [];
      const usesSun = a.trigger.type === 'sun' || a.conditions.some((c) => c.type === 'sun');
      if (usesSun && settings.latitude === null) problems.push(NO_LOCATION);
      if (referencedDevices(a).some((id) => !deviceIds.has(id))) problems.push('Uses a device that is no longer connected.');
      if (a.actions.some((x) => x.type === 'scene' && !sceneIds.has(x.sceneId))) problems.push('Uses a scene that was deleted.');
      if (pushProblem && a.actions.some((x) => x.type === 'notify')) problems.push(pushProblem);
      if (nobodyReports && usesPresence(a)) problems.push('No phone reports arriving and leaving yet. Turn it on in the app: Settings → Arrive & leave.');
      const next = a.enabled ? nextRun(a.trigger, now, settings) : null;
      return { ...a, nextRunAt: next?.toISOString() ?? null, problems };
    });
  }

  /* ------------------------------ Engine ------------------------------- */

  /** [ticks]: false lets tests drive time through tick(). */
  async start({ ticks = true }: { ticks?: boolean } = {}): Promise<void> {
    this.stopped = false;
    this.settings = await this.settingsService.get();
    await this.reload();
    this.unsubscribe = this.bus.subscribe((e) => this.onEvent(e));
    if (ticks) this.scheduleTick();
  }

  /** Resolves when no triggered run is in progress. For tests. */
  async idle(): Promise<void> {
    while (this.inflight.size) await Promise.allSettled([...this.inflight]);
  }

  stop(): void {
    this.stopped = true;
    this.unsubscribe?.();
    this.unsubscribe = null;
    if (this.timer) clearTimeout(this.timer);
    this.timer = null;
    for (const wake of this.sleepers) wake();
  }

  /** Re-read enabled automations; keeps device-trigger progress for unchanged triggers. */
  async reload(): Promise<void> {
    const rows = await this.db.query<AutomationRow>('SELECT * FROM automations WHERE enabled');
    this.enabled = rows.map(toAutomation);
    const states = new Map<string, DeviceTriggerState>();
    for (const a of this.enabled) {
      if (a.trigger.type !== 'device') continue;
      const previous = this.deviceStates.get(a.id);
      if (previous && isDeepStrictEqual(previous.trigger, a.trigger)) {
        states.set(a.id, previous);
        continue;
      }
      // Start from the current state, so an existing state doesn't fire at once;
      // a "for N minutes" trigger that already matches starts its wait now.
      const device = await this.devices.get(a.trigger.deviceId).catch(() => undefined);
      const matched = matches(device, a.trigger);
      states.set(a.id, { trigger: a.trigger, matched, since: matched && a.trigger.forMinutes > 0 ? this.now().getTime() : null });
    }
    this.deviceStates = states;
  }

  private scheduleTick(): void {
    if (this.stopped) return;
    const ms = this.now().getTime();
    this.timer = setTimeout(() => {
      void this.tick(this.now()).finally(() => this.scheduleTick());
    }, 60_000 - (ms % 60_000) + 250);
    this.timer.unref?.();
  }

  /** Once a minute: time and sun triggers, and device triggers that have held long enough. Public for tests. */
  async tick(at: Date): Promise<void> {
    const settings = this.settings ?? (await this.settingsService.get());
    const minute = Math.floor(at.getTime() / 60_000);
    for (const a of this.enabled) {
      const t = a.trigger;
      let due = false;
      if (t.type === 'device') {
        const st = this.deviceStates.get(a.id);
        if (st?.matched && st.since !== null && at.getTime() - st.since >= t.forMinutes * 60_000) {
          st.since = null;
          due = true;
        }
      } else {
        const next = nextRun(t, new Date((minute - 1) * 60_000 + 59_999), settings);
        due = next !== null && Math.floor(next.getTime() / 60_000) === minute;
      }
      if (!due || this.firedMinute.get(a.id) === minute) continue;
      this.firedMinute.set(a.id, minute);
      this.track(this.fire(a, 'trigger'));
    }
  }

  private onEvent(e: HomeEvent): void {
    if (e.type === 'presence.changed') return this.onPresence(e.wasAnyoneHome, e.anyoneHome);
    if (e.type !== 'device.state' && e.type !== 'device.updated' && e.type !== 'device.added') return;
    this.onDevice(e.device);
  }

  /** "Arrive" when the first person gets home, "leave" when the last one goes; not when presence first becomes known. */
  private onPresence(was: boolean | null, now: boolean | null): void {
    const event = was === false && now === true ? 'arrive' : was === true && now === false ? 'leave' : null;
    if (!event) return;
    for (const a of this.enabled) {
      if (a.trigger.type === 'presence' && a.trigger.event === event) this.track(this.fire(a, 'trigger'));
    }
  }

  private onDevice(device: Device): void {
    for (const a of this.enabled) {
      const t = a.trigger;
      if (t.type !== 'device' || t.deviceId !== device.id) continue;
      const st = this.deviceStates.get(a.id);
      if (!st) continue;
      const now = matches(device, t);
      if (now && !st.matched) {
        st.matched = true;
        if (t.forMinutes === 0) this.track(this.fire(a, 'trigger'));
        else st.since = this.now().getTime();
      } else if (!now) {
        st.matched = false;
        st.since = null;
      }
    }
  }

  private track(p: Promise<unknown>): void {
    this.inflight.add(p);
    void p.finally(() => this.inflight.delete(p));
  }

  /** Check conditions, then run. Returns whether it ran. */
  private async fire(a: Automation, source: 'trigger'): Promise<boolean> {
    try {
      if (!(await this.conditionsHold(a.conditions))) return false;
      return (await this.execute(a, source)) !== null;
    } catch (err) {
      this.log.error({ err, automation: a.id }, 'Automation failed');
      return false;
    }
  }

  async conditionsHold(conditions: Condition[]): Promise<boolean> {
    const settings = this.settings ?? (await this.settingsService.get());
    const now = this.now();
    const local = localTime(now, settings.timeZone);
    for (const c of conditions) {
      switch (c.type) {
        case 'state': {
          const device = await this.devices.get(c.deviceId).catch(() => undefined);
          if (!matches(device, c)) return false;
          break;
        }
        case 'time': {
          const m = minuteOfDay(local);
          const after = parseHm(c.after);
          const before = parseHm(c.before);
          const inside = after < before ? m >= after && m < before : m >= after || m < before;
          if (!inside) return false;
          break;
        }
        case 'days':
          if (!c.days.includes(local.weekday)) return false;
          break;
        case 'sun': {
          if (settings.latitude === null || settings.longitude === null) return false;
          if (isSunUp(now, settings.latitude, settings.longitude) !== (c.is === 'up')) return false;
          break;
        }
        case 'presence': {
          const home = (await this.presence?.anyoneHome()) ?? null;
          if (home === null || home !== (c.is === 'home')) return false;
          break;
        }
      }
    }
    return true;
  }

  /** "Run now" from the app: skips the trigger and conditions. */
  async runNow(id: string): Promise<AutomationRun> {
    const a = await this.getStored(id);
    const run = await this.execute(a, 'manual');
    if (!run) throw new BadRequestError(`${a.name} is already running or ran too often in the last 10 minutes`);
    return run;
  }

  private async execute(a: Automation, source: 'trigger' | 'manual'): Promise<AutomationRun | null> {
    if (this.running.has(a.id)) return null;
    // Loop guard: an automation whose actions keep re-triggering it stops itself.
    const now = this.now().getTime();
    const recent = (this.recentRuns.get(a.id) ?? []).filter((t) => now - t < RUN_WINDOW_MS);
    if (recent.length >= MAX_RUNS_PER_WINDOW) {
      if (!this.throttled.has(a.id)) {
        this.throttled.add(a.id);
        await this.record(a, source, [], `Paused: ran ${MAX_RUNS_PER_WINDOW} times in 10 minutes. Check whether its actions trigger it again.`);
      }
      return null;
    }
    this.throttled.delete(a.id);
    recent.push(now);
    this.recentRuns.set(a.id, recent);

    this.running.add(a.id);
    const steps: RunStep[] = [];
    try {
      for (const action of a.actions) {
        if (this.stopped && source === 'trigger') break;
        try {
          switch (action.type) {
            case 'device':
              await this.devices.execute(action.deviceId, action.command);
              break;
            case 'scene': {
              const r = await this.scenes.run(action.sceneId);
              const failed = r.results.filter((x) => !x.ok).length;
              if (failed) throw new Error(`${failed} of ${r.results.length} scene devices failed`);
              break;
            }
            case 'delay':
              await this.sleep(action.seconds * 1000);
              break;
            case 'announce':
              if (!this.announcer) throw new Error('Announcements aren’t available');
              await this.announcer.announce(action.deviceIds, action.message, action.volume);
              break;
            case 'notify':
              if (!this.push) throw new Error('Push notifications aren’t available');
              await this.push.notify({ title: action.title || a.name, body: action.message, tag: `automation:${a.id}` });
              break;
          }
          steps.push({ action: action.type, ok: true });
        } catch (err) {
          // Keep going: one unreachable device shouldn't cancel the rest.
          steps.push({ action: action.type, ok: false, error: errorMessage(err) });
        }
      }
    } finally {
      this.running.delete(a.id);
    }
    const failed = steps.filter((s) => !s.ok);
    const error = failed.length ? failed.map((s) => s.error).join('; ') : null;
    return this.record(a, source, steps, error);
  }

  private async record(a: Automation, source: 'trigger' | 'manual', steps: RunStep[], error: string | null): Promise<AutomationRun> {
    const ok = error === null;
    const [row] = await this.db.query<{ id: string; at: Date | string }>(
      'INSERT INTO automation_runs (automation_id, source, ok, error, steps) VALUES ($1, $2, $3, $4, $5) RETURNING id, at',
      [a.id, source, ok, error, JSON.stringify(steps)],
    );
    await this.db.query('UPDATE automations SET last_run_at = $2, last_status = $3, last_error = $4 WHERE id = $1', [
      a.id,
      row!.at,
      ok ? 'ok' : 'error',
      error,
    ]);
    await this.db.query(
      `DELETE FROM automation_runs WHERE automation_id = $1 AND id NOT IN
         (SELECT id FROM automation_runs WHERE automation_id = $1 ORDER BY at DESC, id DESC LIMIT ${RUNS_KEPT})`,
      [a.id],
    );
    const at = new Date(row!.at).toISOString();
    this.bus.publish({ type: 'automation.ran', automationId: a.id, ok, error, at, source });
    return { id: String(row!.id), at, source, ok, error, steps };
  }

  private sleep(ms: number): Promise<void> {
    return new Promise((resolve) => {
      const wake = () => {
        clearTimeout(t);
        this.sleepers.delete(wake);
        resolve();
      };
      const t = setTimeout(wake, ms);
      this.sleepers.add(wake);
    });
  }
}

/** Next time a time or sun trigger fires after [after], or null (device triggers, no location). */
export function nextRun(trigger: Trigger, after: Date, settings: HomeSettings): Date | null {
  if (trigger.type === 'device' || trigger.type === 'presence') return null;
  const tz = settings.timeZone;
  const today = localTime(after, tz);
  const dayOk = (at: Date) => !trigger.days?.length || trigger.days.includes(localTime(at, tz).weekday);
  for (let i = trigger.type === 'sun' ? -1 : 0; i <= 8; i++) {
    const d = addDays(today.year, today.month, today.day, i);
    let at: Date | null;
    if (trigger.type === 'time') {
      at = zonedTime(d.year, d.month, d.day, parseHm(trigger.at), tz);
    } else {
      if (settings.latitude === null || settings.longitude === null) return null;
      const times = sunTimes(d.year, d.month, d.day, settings.latitude, settings.longitude);
      const base = trigger.event === 'sunrise' ? times.sunrise : times.sunset;
      at = base ? new Date(Math.floor(base.getTime() / 60_000) * 60_000 + trigger.offsetMinutes * 60_000) : null;
    }
    if (at && at.getTime() > after.getTime() && dayOk(at)) return at;
  }
  return null;
}
