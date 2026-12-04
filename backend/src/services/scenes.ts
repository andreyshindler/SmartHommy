import { randomUUID } from 'node:crypto';
import type { z } from 'zod';
import type { Db } from '../db/db.js';
import type { EventBus } from '../core/events.js';
import type { DeviceAction, Scene, sceneInputSchema } from '../core/automation.js';
import { BadRequestError, NotFoundError, type DeviceService } from './devices.js';

interface SceneRow {
  id: string;
  name: string;
  icon: string | null;
  actions: DeviceAction[];
  sort_order: number;
}

const toScene = (r: SceneRow): Scene => ({ id: r.id, name: r.name, icon: r.icon, actions: r.actions, sortOrder: r.sort_order });

export type SceneInput = z.infer<typeof sceneInputSchema>;

export interface ActionResult {
  deviceId: string;
  ok: boolean;
  error?: string;
}

export interface SceneRunResult {
  sceneId: string;
  ok: boolean;
  results: ActionResult[];
}

const errorMessage = (err: unknown) => (err instanceof Error ? err.message : String(err));

export class SceneService {
  /** Called with the ids of automations that use a scene; set by AutomationService. */
  usedBy: (sceneId: string) => Promise<string[]> = async () => [];
  private readonly listeners = new Set<() => void>();

  constructor(
    private readonly db: Db,
    private readonly bus: EventBus,
    private readonly devices: DeviceService,
  ) {}

  async list(): Promise<Scene[]> {
    const rows = await this.db.query<SceneRow>('SELECT * FROM scenes ORDER BY sort_order, name');
    return rows.map(toScene);
  }

  async get(id: string): Promise<Scene> {
    const [row] = await this.db.query<SceneRow>('SELECT * FROM scenes WHERE id = $1', [id]);
    if (!row) throw new NotFoundError('Scene not found');
    return toScene(row);
  }

  async create(input: SceneInput): Promise<Scene> {
    await this.validate(input.actions);
    const [row] = await this.db.query<SceneRow>(
      'INSERT INTO scenes (id, name, icon, actions, sort_order) VALUES ($1, $2, $3, $4, $5) RETURNING *',
      [randomUUID(), input.name, input.icon ?? null, JSON.stringify(input.actions), input.sortOrder ?? 0],
    );
    this.changed();
    return toScene(row!);
  }

  async update(id: string, patch: Partial<SceneInput>): Promise<Scene> {
    const current = await this.get(id);
    if (patch.actions) await this.validate(patch.actions);
    const [row] = await this.db.query<SceneRow>(
      `UPDATE scenes SET name = $2, icon = $3, actions = $4, sort_order = $5, updated_at = now() WHERE id = $1 RETURNING *`,
      [
        id,
        patch.name ?? current.name,
        patch.icon === undefined ? current.icon : patch.icon,
        JSON.stringify(patch.actions ?? current.actions),
        patch.sortOrder ?? current.sortOrder,
      ],
    );
    this.changed();
    return toScene(row!);
  }

  async remove(id: string): Promise<void> {
    await this.get(id);
    const users = await this.usedBy(id);
    if (users.length) throw new BadRequestError(`This scene is used by ${users.join(', ')}. Remove it there first.`);
    await this.db.query('DELETE FROM scenes WHERE id = $1', [id]);
    this.changed();
  }

  /** Called after a scene is created, changed or deleted (Google re-reads the list). */
  onChange(listener: () => void): () => void {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  }

  private changed() {
    for (const l of this.listeners) l();
  }

  /**
   * Devices change in parallel; several commands for one device (on, then 30%, then warm white)
   * go in order. One failing device doesn't stop the others.
   */
  async run(id: string): Promise<SceneRunResult> {
    const scene = await this.get(id);
    const results: ActionResult[] = scene.actions.map((a) => ({ deviceId: a.deviceId, ok: true }));
    const byDevice = new Map<string, number[]>();
    scene.actions.forEach((a, i) => byDevice.set(a.deviceId, [...(byDevice.get(a.deviceId) ?? []), i]));
    await Promise.all(
      [...byDevice.values()].map(async (indexes) => {
        for (const i of indexes) {
          const a = scene.actions[i]!;
          try {
            await this.devices.execute(a.deviceId, a.command);
          } catch (err) {
            results[i] = { deviceId: a.deviceId, ok: false, error: errorMessage(err) };
          }
        }
      }),
    );
    const result = { sceneId: id, ok: results.every((r) => r.ok), results };
    this.bus.publish({ type: 'scene.ran', ...result });
    return result;
  }

  /** Every device must exist and support the command it is given. */
  private async validate(actions: DeviceAction[]): Promise<void> {
    for (const a of actions) {
      const device = await this.devices.get(a.deviceId).catch(() => null);
      if (!device) throw new BadRequestError(`Device ${a.deviceId} not found`);
      if (!device.capabilities.some((c) => c.type === a.command.capability)) {
        throw new BadRequestError(`${device.name} does not support ${a.command.capability}`);
      }
    }
  }
}
