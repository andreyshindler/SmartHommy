import { randomUUID } from 'node:crypto';
import { isDeepStrictEqual } from 'node:util';
import type { Db } from '../db/db.js';
import type { EventBus } from '../core/events.js';
import { applyCommand, type Capability, type Command, type Device, type DeviceKind, type Room } from '../core/model.js';
import type { DiscoveredDevice, StatePatch } from '../integrations/types.js';

interface DeviceRow {
  id: string;
  integration_id: string;
  external_id: string;
  vendor_name: string;
  custom_name: string | null;
  room_id: string | null;
  kind: string;
  capabilities: Capability[];
  meta: Record<string, unknown>;
  online: boolean;
  favourite: boolean;
  updated_at: Date | string;
}

const toDevice = (r: DeviceRow): Device => ({
  id: r.id,
  integrationId: r.integration_id,
  externalId: r.external_id,
  name: r.custom_name ?? r.vendor_name,
  roomId: r.room_id,
  kind: r.kind as DeviceKind,
  capabilities: r.capabilities,
  online: r.online,
  favourite: r.favourite,
  updatedAt: new Date(r.updated_at).toISOString(),
});

export class NotFoundError extends Error {}
export class BadRequestError extends Error {}

/** Executes a command through the owning integration (provided by IntegrationManager). */
export type CommandExecutor = (device: DeviceRow, cmd: Command) => Promise<void>;

export class DeviceService {
  private executor: CommandExecutor | null = null;

  constructor(
    private readonly db: Db,
    private readonly bus: EventBus,
  ) {}

  setExecutor(executor: CommandExecutor): void {
    this.executor = executor;
  }

  /* ------------------------------ Queries ------------------------------ */

  async list(filter: { roomId?: string } = {}): Promise<Device[]> {
    const rows = filter.roomId
      ? await this.db.query<DeviceRow>('SELECT * FROM devices WHERE room_id = $1 ORDER BY vendor_name', [filter.roomId])
      : await this.db.query<DeviceRow>('SELECT * FROM devices ORDER BY vendor_name');
    return rows.map(toDevice);
  }

  async get(id: string): Promise<Device> {
    return toDevice(await this.getRow(id));
  }

  async getRow(id: string): Promise<DeviceRow> {
    if (!/^[0-9a-f-]{36}$/i.test(id)) throw new NotFoundError('Device not found');
    const [row] = await this.db.query<DeviceRow>('SELECT * FROM devices WHERE id = $1', [id]);
    if (!row) throw new NotFoundError('Device not found');
    return row;
  }

  async getMeta(integrationId: string, externalId: string): Promise<Record<string, unknown> | undefined> {
    const [row] = await this.db.query<{ meta: Record<string, unknown> }>(
      'SELECT meta FROM devices WHERE integration_id = $1 AND external_id = $2',
      [integrationId, externalId],
    );
    return row?.meta;
  }

  async countByIntegration(): Promise<Record<string, number>> {
    const rows = await this.db.query<{ integration_id: string; n: number | string }>(
      'SELECT integration_id, count(*) AS n FROM devices GROUP BY integration_id',
    );
    return Object.fromEntries(rows.map((r) => [r.integration_id, Number(r.n)]));
  }

  /* ------------------------- Integration updates ------------------------ */

  /** Upsert the full device list from a discovery; devices no longer reported go offline. */
  async syncDiscovered(integrationId: string, discovered: DiscoveredDevice[]): Promise<void> {
    const seen = new Set<string>();
    for (const d of discovered) {
      seen.add(d.externalId);
      const [existing] = await this.db.query<DeviceRow>(
        'SELECT * FROM devices WHERE integration_id = $1 AND external_id = $2',
        [integrationId, d.externalId],
      );
      if (!existing) {
        const [row] = await this.db.query<DeviceRow>(
          `INSERT INTO devices (id, integration_id, external_id, vendor_name, kind, capabilities, meta, online)
           VALUES ($1, $2, $3, $4, $5, $6, $7, $8) RETURNING *`,
          [
            randomUUID(),
            integrationId,
            d.externalId,
            d.name,
            d.kind,
            JSON.stringify(d.capabilities),
            JSON.stringify(d.meta ?? {}),
            d.online,
          ],
        );
        this.bus.publish({ type: 'device.added', device: toDevice(row!) });
      } else {
        const [row] = await this.db.query<DeviceRow>(
          `UPDATE devices SET vendor_name = $2, kind = $3, capabilities = $4, meta = $5, online = $6, updated_at = now()
           WHERE id = $1 RETURNING *`,
          [existing.id, d.name, d.kind, JSON.stringify(d.capabilities), JSON.stringify(d.meta ?? {}), d.online],
        );
        this.bus.publish({ type: 'device.updated', device: toDevice(row!) });
      }
    }
    const stale = await this.db.query<DeviceRow>(
      'SELECT * FROM devices WHERE integration_id = $1 AND online = true',
      [integrationId],
    );
    for (const s of stale.filter((r) => !seen.has(r.external_id))) {
      await this.reportState(integrationId, s.external_id, { online: false });
    }
  }

  /** Apply a state report; emits device.state only when something actually changed. */
  async reportState(integrationId: string, externalId: string, patch: StatePatch): Promise<void> {
    const [row] = await this.db.query<DeviceRow>(
      'SELECT * FROM devices WHERE integration_id = $1 AND external_id = $2',
      [integrationId, externalId],
    );
    if (!row) return;
    const capabilities = patch.capabilities ?? row.capabilities;
    const online = patch.online ?? row.online;
    // Compare structurally: Postgres jsonb does not preserve object key order.
    if (isDeepStrictEqual(capabilities, row.capabilities) && online === row.online) return;
    await this.saveState(row, capabilities, online);
  }

  private async saveState(row: DeviceRow, capabilities: Capability[], online: boolean): Promise<Device> {
    const [updated] = await this.db.query<DeviceRow>(
      'UPDATE devices SET capabilities = $2, online = $3, updated_at = now() WHERE id = $1 RETURNING *',
      [row.id, JSON.stringify(capabilities), online],
    );
    const device = toDevice(updated!);
    this.bus.publish({ type: 'device.state', device });
    return device;
  }

  async removeAllForIntegration(integrationId: string): Promise<void> {
    const rows = await this.db.query<{ id: string }>(
      'DELETE FROM devices WHERE integration_id = $1 RETURNING id',
      [integrationId],
    );
    for (const r of rows) this.bus.publish({ type: 'device.removed', deviceId: r.id });
  }

  /* ------------------------------ Commands ------------------------------ */

  async execute(id: string, cmd: Command): Promise<Device> {
    const row = await this.getRow(id);
    if (!row.capabilities.some((c) => c.type === cmd.capability)) {
      throw new BadRequestError(`Device does not support ${cmd.capability}`);
    }
    if (cmd.capability === 'Thermostat' && cmd.params.mode) {
      const t = row.capabilities.find((c) => c.type === 'Thermostat');
      if (t?.type === 'Thermostat' && !t.modes.includes(cmd.params.mode)) {
        throw new BadRequestError(`Thermostat does not support mode "${cmd.params.mode}"`);
      }
    }
    if (!this.executor) throw new Error('No command executor configured');
    try {
      await this.executor(row, cmd);
      await this.audit('device.command', row.id, cmd, true, null);
    } catch (err) {
      const message = err instanceof Error ? err.message : String(err);
      await this.audit('device.command', row.id, cmd, false, message);
      throw err;
    }
    return this.saveState(row, applyCommand(row.capabilities, cmd), row.online);
  }

  private async audit(action: string, deviceId: string, detail: unknown, ok: boolean, error: string | null) {
    await this.db.query('INSERT INTO audit_log (action, device_id, detail, ok, error) VALUES ($1, $2, $3, $4, $5)', [
      action,
      deviceId,
      JSON.stringify(detail),
      ok,
      error,
    ]);
  }

  /* ---------------------------- User edits ----------------------------- */

  async update(
    id: string,
    patch: { name?: string | null; roomId?: string | null; favourite?: boolean },
  ): Promise<Device> {
    const row = await this.getRow(id);
    if (patch.roomId) {
      const [room] = await this.db.query('SELECT id FROM rooms WHERE id = $1', [patch.roomId]);
      if (!room) throw new BadRequestError('Room not found');
    }
    const [updated] = await this.db.query<DeviceRow>(
      `UPDATE devices SET custom_name = $2, room_id = $3, favourite = $4, updated_at = now() WHERE id = $1 RETURNING *`,
      [
        row.id,
        patch.name === undefined ? row.custom_name : patch.name,
        patch.roomId === undefined ? row.room_id : patch.roomId,
        patch.favourite ?? row.favourite,
      ],
    );
    const device = toDevice(updated!);
    this.bus.publish({ type: 'device.updated', device });
    return device;
  }
}

/* --------------------------------- Rooms --------------------------------- */

interface RoomRow {
  id: string;
  name: string;
  icon: string | null;
  sort_order: number;
}
const toRoom = (r: RoomRow): Room => ({ id: r.id, name: r.name, icon: r.icon, sortOrder: r.sort_order });

export class RoomService {
  constructor(
    private readonly db: Db,
    private readonly bus?: EventBus,
  ) {}

  async list(): Promise<Room[]> {
    return (await this.db.query<RoomRow>('SELECT * FROM rooms ORDER BY sort_order, name')).map(toRoom);
  }

  async create(input: { name: string; icon?: string | null; sortOrder?: number }): Promise<Room> {
    // New rooms go last unless placed explicitly.
    const sortOrder =
      input.sortOrder ??
      ((await this.db.query<{ next: number }>('SELECT COALESCE(MAX(sort_order) + 1, 0)::int AS next FROM rooms'))[0]?.next ?? 0);
    const [row] = await this.db.query<RoomRow>(
      'INSERT INTO rooms (id, name, icon, sort_order) VALUES ($1, $2, $3, $4) RETURNING *',
      [randomUUID(), input.name, input.icon ?? null, sortOrder],
    );
    await this.changed();
    return toRoom(row!);
  }

  async update(id: string, input: { name?: string; icon?: string | null; sortOrder?: number }): Promise<Room> {
    const [existing] = await this.db.query<RoomRow>('SELECT * FROM rooms WHERE id = $1', [id]);
    if (!existing) throw new NotFoundError('Room not found');
    const [row] = await this.db.query<RoomRow>(
      'UPDATE rooms SET name = $2, icon = $3, sort_order = $4 WHERE id = $1 RETURNING *',
      [id, input.name ?? existing.name, input.icon === undefined ? existing.icon : input.icon, input.sortOrder ?? existing.sort_order],
    );
    await this.changed();
    return toRoom(row!);
  }

  /** Puts rooms in this order; `ids` must name every room exactly once. */
  async reorder(ids: string[]): Promise<Room[]> {
    const current = await this.list();
    const known = new Set(current.map((r) => r.id));
    if (ids.length !== current.length || new Set(ids).size !== ids.length || !ids.every((id) => known.has(id))) {
      throw new BadRequestError('List every room exactly once');
    }
    await this.db.transaction(async (tx) => {
      for (const [i, id] of ids.entries()) await tx.query('UPDATE rooms SET sort_order = $2 WHERE id = $1', [id, i]);
    });
    return this.changed();
  }

  async remove(id: string): Promise<void> {
    const rows = await this.db.query('DELETE FROM rooms WHERE id = $1 RETURNING id', [id]);
    if (rows.length === 0) throw new NotFoundError('Room not found');
    await this.changed();
  }

  private async changed(): Promise<Room[]> {
    const rooms = await this.list();
    this.bus?.publish({ type: 'rooms.changed', rooms });
    return rooms;
  }
}
