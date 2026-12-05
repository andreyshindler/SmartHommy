import type { FastifyBaseLogger } from 'fastify';
import type { Db } from '../db/db.js';
import type { SecretBox } from '../core/crypto.js';
import type { EventBus, IntegrationStatus } from '../core/events.js';
import type { BridgeHub } from '../bridge/hub.js';
import type { Integration, IntegrationContext, IntegrationDefinition, IntegrationHealth } from '../integrations/types.js';
import { BadRequestError, NotFoundError, type DeviceService } from './devices.js';

interface IntegrationRow {
  id: string;
  config_enc: string;
  status: IntegrationStatus;
  error: string | null;
  last_sync_at: Date | string | null;
}

export interface IntegrationInfo {
  id: string;
  displayName: string;
  status: IntegrationStatus;
  error: string | null;
  deviceCount: number;
  lastSyncAt: string | null;
  /** Live status from the running integration (null when not running). */
  health: IntegrationHealth | null;
  /** Config with secret fields masked. */
  config: Record<string, unknown>;
}

/** Owns the lifecycle of every connected integration. */
export class IntegrationManager {
  private readonly defs: Map<string, IntegrationDefinition<any>>;
  private readonly running = new Map<string, Integration>();
  private readonly syncing = new Set<string>();

  constructor(
    private readonly db: Db,
    private readonly secrets: SecretBox,
    private readonly bus: EventBus,
    private readonly devices: DeviceService,
    private readonly log: FastifyBaseLogger,
    definitions: IntegrationDefinition<any>[],
    private readonly bridges: BridgeHub,
  ) {
    this.defs = new Map(definitions.map((d) => [d.id, d]));
    devices.setExecutor(async (row, cmd) => {
      const instance = this.running.get(row.integration_id);
      if (!instance) throw new BadRequestError(`Integration "${row.integration_id}" is not running`);
      await instance.execute({ externalId: row.external_id, meta: row.meta, capabilities: row.capabilities }, cmd);
    });
  }

  available() {
    return [...this.defs.values()].map((d) => ({
      id: d.id,
      displayName: d.displayName,
      description: d.description,
      configSchema: d.configJsonSchema,
    }));
  }

  async list(): Promise<IntegrationInfo[]> {
    const rows = await this.db.query<IntegrationRow>('SELECT * FROM integrations ORDER BY id');
    const counts = await this.devices.countByIntegration();
    return Promise.all(rows.map((r) => this.toInfo(r, counts[r.id] ?? 0)));
  }

  /** Start every stored integration. Failures are recorded, never fatal. */
  async startAll(): Promise<void> {
    const rows = await this.db.query<IntegrationRow>('SELECT * FROM integrations');
    for (const row of rows) {
      const def = this.defs.get(row.id);
      if (!def) {
        this.log.warn({ integration: row.id }, 'Stored integration has no plugin; skipping');
        continue;
      }
      try {
        const config = def.configSchema.parse(this.secrets.decryptJson(row.config_enc));
        const instance = def.create(config, this.context(def.id));
        this.running.set(def.id, instance);
        await instance.start();
        await this.setStatus(def.id, 'connected', null);
        void this.sync(def.id).catch(() => {});
      } catch (err) {
        await this.setStatus(def.id, 'error', errorMessage(err));
      }
    }
  }

  async stopAll(): Promise<void> {
    for (const instance of this.running.values()) await instance.stop().catch(() => {});
    this.running.clear();
  }

  /** Validate credentials by running a discovery, then persist and start. */
  async connect(id: string, rawConfig: unknown): Promise<IntegrationInfo> {
    const def = this.defs.get(id);
    if (!def) throw new NotFoundError(`Unknown integration "${id}"`);
    const parsed = def.configSchema.safeParse(rawConfig);
    if (!parsed.success) throw new BadRequestError(`Invalid config: ${parsed.error.issues.map((i) => `${i.path.join('.')}: ${i.message}`).join('; ')}`);

    const instance = def.create(parsed.data, this.context(id));
    let discovered;
    try {
      discovered = await instance.discover();
    } catch (err) {
      throw new BadRequestError(`Could not connect to ${def.displayName}: ${errorMessage(err)}`);
    }

    await this.running.get(id)?.stop();
    await this.db.query(
      `INSERT INTO integrations (id, config_enc, status, error, last_sync_at) VALUES ($1, $2, 'connected', NULL, now())
       ON CONFLICT (id) DO UPDATE SET config_enc = EXCLUDED.config_enc, status = 'connected', error = NULL,
         last_sync_at = now(), updated_at = now()`,
      [id, this.secrets.encryptJson(parsed.data)],
    );
    await this.devices.syncDiscovered(id, discovered);
    this.running.set(id, instance);
    await instance.start();
    this.bus.publish({ type: 'integration.status', integrationId: id, status: 'connected', error: null });
    return this.info(id);
  }

  async sync(id: string): Promise<IntegrationInfo> {
    const instance = this.running.get(id);
    if (!instance) throw new NotFoundError(`Integration "${id}" is not connected`);
    if (this.syncing.has(id)) return this.info(id);
    this.syncing.add(id);
    try {
      const discovered = await instance.discover();
      await this.devices.syncDiscovered(id, discovered);
      await this.db.query('UPDATE integrations SET last_sync_at = now() WHERE id = $1', [id]);
      await this.setStatus(id, 'connected', null);
    } catch (err) {
      await this.setStatus(id, 'error', errorMessage(err));
      throw new BadRequestError(`Sync failed: ${errorMessage(err)}`);
    } finally {
      this.syncing.delete(id);
    }
    return this.info(id);
  }

  async disconnect(id: string): Promise<void> {
    await this.running.get(id)?.stop();
    this.running.delete(id);
    await this.devices.removeAllForIntegration(id);
    const rows = await this.db.query('DELETE FROM integrations WHERE id = $1 RETURNING id', [id]);
    if (rows.length === 0) throw new NotFoundError(`Integration "${id}" is not connected`);
  }

  /**
   * Speaks a message on speakers, grouped by the integration they belong to.
   * Throws a BadRequestError if a device can't announce.
   */
  async announce(deviceIds: string[], message: string, volume?: number): Promise<void> {
    const rows = await Promise.all(deviceIds.map((id) => this.devices.getRow(id)));
    const byIntegration = new Map<string, typeof rows>();
    for (const row of rows) {
      const instance = this.running.get(row.integration_id);
      if (!instance?.announce) throw new BadRequestError(`${row.custom_name ?? row.vendor_name} can't make announcements`);
      byIntegration.set(row.integration_id, [...(byIntegration.get(row.integration_id) ?? []), row]);
    }
    const results = await Promise.allSettled(
      [...byIntegration].map(([id, list]) =>
        this.running.get(id)!.announce!(
          list.map((r) => ({ externalId: r.external_id, meta: r.meta, capabilities: r.capabilities })),
          message,
          volume,
        ),
      ),
    );
    const failed = results.find((r): r is PromiseRejectedResult => r.status === 'rejected');
    if (failed) throw failed.reason;
  }

  async info(id: string): Promise<IntegrationInfo> {
    const [row] = await this.db.query<IntegrationRow>('SELECT * FROM integrations WHERE id = $1', [id]);
    if (!row) throw new NotFoundError(`Integration "${id}" is not connected`);
    const counts = await this.devices.countByIntegration();
    return this.toInfo(row, counts[id] ?? 0);
  }

  /* ------------------------------ internals ------------------------------ */

  private context(id: string): IntegrationContext {
    return {
      log: this.log.child({ integration: id }),
      reportState: (externalId, patch) => this.devices.reportState(id, externalId, patch),
      getDeviceMeta: (externalId) => this.devices.getMeta(id, externalId),
      requestSync: () => {
        if (this.running.has(id)) void this.sync(id).catch(() => {});
      },
      bridges: this.bridges,
    };
  }

  private async setStatus(id: string, status: IntegrationStatus, error: string | null) {
    await this.db.query('UPDATE integrations SET status = $2, error = $3, updated_at = now() WHERE id = $1', [id, status, error]);
    this.bus.publish({ type: 'integration.status', integrationId: id, status, error });
  }

  private async toInfo(row: IntegrationRow, deviceCount: number): Promise<IntegrationInfo> {
    const def = this.defs.get(row.id);
    let config: Record<string, unknown> = {};
    try {
      config = this.secrets.decryptJson<Record<string, unknown>>(row.config_enc);
      for (const f of def?.secretFields ?? []) if (f in config) config[f] = '••••••••';
    } catch {
      config = {};
    }
    return {
      id: row.id,
      displayName: def?.displayName ?? row.id,
      status: row.status,
      error: row.error,
      deviceCount,
      lastSyncAt: row.last_sync_at ? new Date(row.last_sync_at).toISOString() : null,
      health: (await this.running.get(row.id)?.health().catch(() => null)) ?? null,
      config,
    };
  }
}

function errorMessage(err: unknown): string {
  return err instanceof Error ? err.message : String(err);
}
