import { timingSafeEqual } from 'node:crypto';
import { z } from 'zod';
import type { FastifyBaseLogger } from 'fastify';
import type { Db } from '../db/db.js';
import type { EventBus } from '../core/events.js';
import type { Device } from '../core/model.js';
import type { DeviceService, RoomService } from '../services/devices.js';
import type { SceneService } from '../services/scenes.js';
import type { OAuthServer } from './oauth.js';
import { HomeGraphError, type HomeGraphClient } from './homegraph.js';
import { GoogleError, stateFor, toCommands, toGoogleDevice, type GoogleDevice } from './traits.js';

/** One home, one Google user. Must stay the same for the link's lifetime. */
export const AGENT_USER_ID = 'smarthommy-home';
const SCENE_PREFIX = 'scene:';

export interface GoogleSettings {
  /** Devices and scenes Google doesn't see. */
  hiddenDeviceIds: string[];
  hiddenSceneIds: string[];
}

export const googleSettingsPatchSchema = z
  .object({
    hiddenDeviceIds: z.array(z.string().uuid()).max(500),
    hiddenSceneIds: z.array(z.string().uuid()).max(500),
  })
  .partial()
  .strict();

const executionSchema = z.object({
  command: z.string(),
  params: z.record(z.string(), z.any()).optional(),
  challenge: z.object({ pin: z.string().optional(), ack: z.boolean().optional() }).optional(),
});

const requestSchema = z.object({
  requestId: z.string(),
  inputs: z
    .array(
      z.object({
        intent: z.string(),
        payload: z
          .object({
            devices: z.array(z.object({ id: z.string() })).optional(),
            commands: z
              .array(z.object({ devices: z.array(z.object({ id: z.string() })), execution: z.array(executionSchema) }))
              .optional(),
          })
          .optional(),
      }),
    )
    .min(1),
});

interface CommandResult {
  ids: string[];
  status: 'SUCCESS' | 'OFFLINE' | 'ERROR';
  states?: Record<string, unknown>;
  errorCode?: string;
  challengeNeeded?: { type: string };
}

/**
 * Google smart-home fulfillment (SYNC, QUERY, EXECUTE, DISCONNECT) plus Report
 * State and Request Sync, so "Hey Google" and the Google Home app control
 * every SmartHommy device and scene.
 */
export class GoogleService {
  private readonly pendingStates = new Map<string, Record<string, unknown>>();
  private readonly lastReported = new Map<string, string>();
  private reportTimer: NodeJS.Timeout | null = null;
  private syncTimer: NodeJS.Timeout | null = null;
  private reportAllTimer: NodeJS.Timeout | null = null;
  private unsubscribe: (() => void) | null = null;
  private settingsCache: GoogleSettings | null = null;
  /** Delays, shortened in tests. */
  reportDelayMs = 500;
  syncDelayMs = 2000;

  constructor(
    private readonly db: Db,
    private readonly bus: EventBus,
    private readonly devices: DeviceService,
    private readonly rooms: RoomService,
    private readonly scenes: SceneService,
    readonly oauth: OAuthServer,
    private readonly homegraph: HomeGraphClient | null,
    private readonly log: FastifyBaseLogger,
    private readonly opts: { unlockPin?: string; integrationNames?: Record<string, string> } = {},
  ) {}

  get reportsState(): boolean {
    return this.homegraph !== null;
  }

  start(): void {
    this.unsubscribe?.();
    const offBus = this.bus.subscribe((e) => {
      if (e.type === 'device.state') void this.queueState(e.device);
      else if (e.type === 'device.added' || e.type === 'device.removed' || e.type === 'device.updated' || e.type === 'rooms.changed') {
        // Room names are Google's room hints.
        this.scheduleSync();
      }
    });
    const offScenes = this.scenes.onChange(() => this.scheduleSync());
    this.unsubscribe = () => {
      offBus();
      offScenes();
    };
  }

  stop(): void {
    this.unsubscribe?.();
    this.unsubscribe = null;
    if (this.reportTimer) clearTimeout(this.reportTimer);
    if (this.syncTimer) clearTimeout(this.syncTimer);
    if (this.reportAllTimer) clearTimeout(this.reportAllTimer);
    this.reportTimer = this.syncTimer = this.reportAllTimer = null;
  }

  /* ----------------------------- Settings ------------------------------ */

  async settings(): Promise<GoogleSettings> {
    if (this.settingsCache) return this.settingsCache;
    const [row] = await this.db.query<{ value: Partial<GoogleSettings> }>("SELECT value FROM settings WHERE key = 'google'");
    this.settingsCache = { hiddenDeviceIds: row?.value.hiddenDeviceIds ?? [], hiddenSceneIds: row?.value.hiddenSceneIds ?? [] };
    return this.settingsCache;
  }

  async updateSettings(patch: z.infer<typeof googleSettingsPatchSchema>): Promise<GoogleSettings> {
    const next = { ...(await this.settings()), ...patch };
    await this.db.query(
      `INSERT INTO settings (key, value) VALUES ('google', $1)
       ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value, updated_at = now()`,
      [JSON.stringify(next)],
    );
    this.settingsCache = next;
    this.scheduleSync();
    return next;
  }

  async status() {
    // Devices Google has no device type or trait for (cameras, motion-only sensors…).
    const unsupportedDeviceIds = (await this.devices.list())
      .filter((d) => toGoogleDevice(d, { willReportState: false }) === null)
      .map((d) => d.id);
    return {
      ...(await this.oauth.isLinked()),
      reportState: this.reportsState,
      unlockByVoice: !!this.opts.unlockPin,
      ...(await this.settings()),
      unsupportedDeviceIds,
    };
  }

  /** Unlink from the app: Google's tokens stop working and it asks to link again. */
  async unlink(): Promise<void> {
    await this.oauth.revoke();
    this.lastReported.clear();
  }

  /* ---------------------------- Fulfillment ---------------------------- */

  async fulfill(body: unknown, grantId: string): Promise<Record<string, unknown>> {
    const req = requestSchema.parse(body);
    const input = req.inputs[0]!;
    switch (input.intent) {
      case 'action.devices.SYNC':
        return { requestId: req.requestId, payload: { agentUserId: AGENT_USER_ID, devices: await this.sync() } };
      case 'action.devices.QUERY':
        return { requestId: req.requestId, payload: { devices: await this.query((input.payload?.devices ?? []).map((d) => d.id)) } };
      case 'action.devices.EXECUTE':
        return { requestId: req.requestId, payload: { commands: await this.execute(input.payload?.commands ?? []) } };
      case 'action.devices.DISCONNECT':
        // Unlinked in the Google Home app: forget this link's tokens.
        await this.oauth.revoke(grantId);
        this.lastReported.clear();
        return {};
      default:
        return { requestId: req.requestId, payload: { errorCode: 'notSupported' } };
    }
  }

  /** Devices and scenes Google may see. */
  async sync(): Promise<GoogleDevice[]> {
    const settings = await this.settings();
    const hidden = new Set(settings.hiddenDeviceIds);
    const roomNames = new Map((await this.rooms.list()).map((r) => [r.id, r.name]));
    const devices = (await this.devices.list())
      .filter((d) => !hidden.has(d.id))
      .map((d) =>
        toGoogleDevice(d, {
          roomName: d.roomId ? roomNames.get(d.roomId) : undefined,
          willReportState: this.reportsState,
          integrationName: this.opts.integrationNames?.[d.integrationId],
        }),
      )
      .filter((d): d is GoogleDevice => d !== null);
    const hiddenScenes = new Set(settings.hiddenSceneIds);
    const scenes: GoogleDevice[] = (await this.scenes.list())
      .filter((s) => !hiddenScenes.has(s.id))
      .map((s) => ({
        id: SCENE_PREFIX + s.id,
        type: 'action.devices.types.SCENE',
        traits: ['action.devices.traits.Scene'],
        name: { name: s.name, defaultNames: [], nicknames: [] },
        willReportState: false,
        attributes: { sceneReversible: false },
        deviceInfo: { manufacturer: 'SmartHommy', model: 'scene', hwVersion: '', swVersion: '' },
      }));
    // Google re-reads everything after SYNC; send fresh states so it starts current.
    this.lastReported.clear();
    if (this.reportAllTimer) clearTimeout(this.reportAllTimer);
    this.reportAllTimer = setTimeout(() => void this.reportAll(), 0);
    return [...devices, ...scenes];
  }

  async query(ids: string[]): Promise<Record<string, Record<string, unknown>>> {
    const out: Record<string, Record<string, unknown>> = {};
    for (const id of ids) {
      if (id.startsWith(SCENE_PREFIX)) {
        out[id] = { online: true, status: 'SUCCESS' };
        continue;
      }
      const device = await this.visibleDevice(id);
      out[id] = device ? { ...stateFor(device), status: 'SUCCESS' } : { online: false, status: 'ERROR', errorCode: 'deviceNotFound' };
    }
    return out;
  }

  async execute(commands: { devices: { id: string }[]; execution: z.infer<typeof executionSchema>[] }[]): Promise<CommandResult[]> {
    const results: CommandResult[] = [];
    for (const group of commands) {
      for (const { id } of group.devices) {
        results.push(await this.executeOn(id, group.execution));
      }
    }
    return results;
  }

  private async executeOn(id: string, executions: z.infer<typeof executionSchema>[]): Promise<CommandResult> {
    try {
      if (id.startsWith(SCENE_PREFIX)) {
        const sceneId = id.slice(SCENE_PREFIX.length);
        if ((await this.settings()).hiddenSceneIds.includes(sceneId)) throw new GoogleError('deviceNotFound');
        for (const ex of executions) {
          if (!ex.command.endsWith('.ActivateScene')) throw new GoogleError('functionNotSupported');
          if (ex.params?.deactivate) throw new GoogleError('actionNotAvailable');
          const run = await this.scenes.run(sceneId).catch(() => {
            throw new GoogleError('deviceNotFound');
          });
          if (!run.ok && run.results.every((r) => !r.ok)) throw new GoogleError('hardError');
        }
        return { ids: [id], status: 'SUCCESS', states: { online: true } };
      }

      let device = await this.visibleDevice(id);
      if (!device) throw new GoogleError('deviceNotFound');
      if (!device.online) return { ids: [id], status: 'OFFLINE', errorCode: 'deviceOffline' };
      for (const ex of executions) {
        const cmds = toCommands(device, ex.command, ex.params);
        if (cmds.some((c) => c.capability === 'Lock' && c.params.locked === false)) this.checkUnlockPin(ex.challenge?.pin);
        for (const cmd of cmds) device = await this.devices.execute(device.id, cmd);
      }
      return { ids: [id], status: 'SUCCESS', states: stateFor(device) };
    } catch (err) {
      if (err instanceof GoogleError) {
        return {
          ids: [id],
          status: 'ERROR',
          errorCode: err.challenge ? 'challengeNeeded' : err.errorCode,
          ...(err.challenge ? { challengeNeeded: { type: err.challenge } } : {}),
        };
      }
      this.log.warn({ err, deviceId: id }, 'Google command failed');
      return { ids: [id], status: 'ERROR', errorCode: 'hardError' };
    }
  }

  /** Unlocking by voice needs GOOGLE_UNLOCK_PIN, which Google asks the user to say. */
  private checkUnlockPin(pin: string | undefined): void {
    const expected = this.opts.unlockPin;
    if (!expected) throw new GoogleError('remoteSetDisabled');
    if (pin === undefined) throw new GoogleError('challengeNeeded', 'pinNeeded');
    const a = Buffer.from(pin);
    const b = Buffer.from(expected);
    if (a.length !== b.length || !timingSafeEqual(a, b)) throw new GoogleError('challengeNeeded', 'challengeFailedPinNeeded');
  }

  private async visibleDevice(id: string): Promise<Device | null> {
    if ((await this.settings()).hiddenDeviceIds.includes(id)) return null;
    return this.devices.get(id).catch(() => null);
  }

  /* ------------------------ Report State & Sync ------------------------ */

  private async queueState(device: Device): Promise<void> {
    if (!this.homegraph) return;
    if ((await this.settings()).hiddenDeviceIds.includes(device.id)) return;
    if (!toGoogleDevice(device, { willReportState: true })) return;
    const state = stateFor(device);
    const key = JSON.stringify(state);
    if (this.lastReported.get(device.id) === key) return;
    this.pendingStates.set(device.id, state);
    this.reportTimer ??= setTimeout(() => void this.flushStates(), this.reportDelayMs);
  }

  /** Sends queued states in one call. Exposed for tests. */
  async flushStates(): Promise<void> {
    this.reportTimer = null;
    if (!this.homegraph || this.pendingStates.size === 0) return;
    const states = Object.fromEntries(this.pendingStates);
    this.pendingStates.clear();
    if (!(await this.oauth.isLinked()).linked) return;
    try {
      await this.homegraph.reportState(AGENT_USER_ID, states);
      for (const [id, s] of Object.entries(states)) this.lastReported.set(id, JSON.stringify(s));
    } catch (err) {
      this.logHomeGraph(err, 'Report State failed');
    }
  }

  private async reportAll(): Promise<void> {
    this.reportAllTimer = null;
    if (!this.homegraph || this.unsubscribe === null) return;
    for (const d of await this.devices.list()) await this.queueState(d);
  }

  scheduleSync(): void {
    if (!this.homegraph) return;
    if (this.syncTimer) clearTimeout(this.syncTimer);
    this.syncTimer = setTimeout(() => void this.requestSync(), this.syncDelayMs);
  }

  /** Asks Google to fetch the device list again. Returns an error message, or null. */
  async requestSync(): Promise<string | null> {
    this.syncTimer = null;
    if (!this.homegraph) return 'Set GOOGLE_SERVICE_ACCOUNT_JSON on the server first';
    if (!(await this.oauth.isLinked()).linked) return 'Link SmartHommy in the Google Home app first';
    try {
      await this.homegraph.requestSync(AGENT_USER_ID);
      return null;
    } catch (err) {
      this.logHomeGraph(err, 'Request Sync failed');
      return err instanceof Error ? err.message : String(err);
    }
  }

  private logHomeGraph(err: unknown, msg: string) {
    // 404: Google doesn't know this user (yet), e.g. linking hasn't finished.
    if (err instanceof HomeGraphError && err.status === 404) this.log.debug({ err }, msg);
    else this.log.warn({ err }, msg);
  }
}
