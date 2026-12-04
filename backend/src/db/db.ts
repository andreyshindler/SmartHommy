import pg from 'pg';

/** Minimal database interface: plain parameterised SQL, Postgres dialect. */
export interface Db {
  query<T = Record<string, unknown>>(sql: string, params?: unknown[]): Promise<T[]>;
  /** Run several statements (no parameters). Used for migrations. */
  exec(sql: string): Promise<void>;
  transaction<T>(fn: (tx: Db) => Promise<T>): Promise<T>;
  close(): Promise<void>;
}

class PgDb implements Db {
  constructor(private readonly pool: pg.Pool) {}

  async query<T>(sql: string, params: unknown[] = []): Promise<T[]> {
    const res = await this.pool.query(sql, params);
    return res.rows as T[];
  }

  async exec(sql: string): Promise<void> {
    await this.pool.query(sql);
  }

  async transaction<T>(fn: (tx: Db) => Promise<T>): Promise<T> {
    const client = await this.pool.connect();
    const tx: Db = {
      query: async <R>(sql: string, params: unknown[] = []) => (await client.query(sql, params)).rows as R[],
      exec: async (sql: string) => {
        await client.query(sql);
      },
      transaction: (inner) => inner(tx),
      close: async () => {},
    };
    try {
      await client.query('BEGIN');
      const out = await fn(tx);
      await client.query('COMMIT');
      return out;
    } catch (err) {
      await client.query('ROLLBACK');
      throw err;
    } finally {
      client.release();
    }
  }

  async close(): Promise<void> {
    await this.pool.end();
  }
}

class PgliteDb implements Db {
  // Typed loosely so the PGlite import stays lazy (it is only needed for dev/tests).
  constructor(private readonly pglite: {
    query: (sql: string, params?: unknown[]) => Promise<{ rows: unknown[] }>;
    exec: (sql: string) => Promise<unknown>;
    transaction: <T>(fn: (tx: { query: (sql: string, params?: unknown[]) => Promise<{ rows: unknown[] }>; exec: (sql: string) => Promise<unknown> }) => Promise<T>) => Promise<T>;
    close: () => Promise<void>;
  }) {}

  async query<T>(sql: string, params: unknown[] = []): Promise<T[]> {
    return (await this.pglite.query(sql, params)).rows as T[];
  }

  async exec(sql: string): Promise<void> {
    await this.pglite.exec(sql);
  }

  transaction<T>(fn: (tx: Db) => Promise<T>): Promise<T> {
    return this.pglite.transaction(async (t) => {
      const tx: Db = {
        query: async <R>(sql: string, params: unknown[] = []) => (await t.query(sql, params)).rows as R[],
        exec: async (sql: string) => {
          await t.exec(sql);
        },
        transaction: (inner) => inner(tx),
        close: async () => {},
      };
      return fn(tx);
    });
  }

  close(): Promise<void> {
    return this.pglite.close();
  }
}

/**
 * DATABASE_URL forms:
 *   postgres://user:pass@host:5432/db   → PostgreSQL (production)
 *   pglite://./data/db                  → embedded Postgres in a local folder (dev)
 *   pglite://memory                     → in-memory (tests)
 */
export async function openDb(url: string): Promise<Db> {
  if (url.startsWith('pglite://')) {
    const { PGlite } = await import('@electric-sql/pglite');
    const target = url.slice('pglite://'.length);
    const instance = target === 'memory' ? new PGlite() : new PGlite(target);
    return new PgliteDb(instance as unknown as ConstructorParameters<typeof PgliteDb>[0]);
  }
  return new PgDb(new pg.Pool({ connectionString: url, max: 10 }));
}
