import {
  CompiledQuery,
  DatabaseConnection,
  Dialect,
  Driver,
  Kysely,
  PostgresAdapter,
  PostgresIntrospector,
  PostgresQueryCompiler,
  QueryResult,
} from 'kysely';

/**
 * Minimal structural type for an in-process PGlite instance, so the
 * production build does not depend on @electric-sql/pglite (a dev/test dependency).
 */
export interface PGliteLike {
  query<T>(
    sql: string,
    params?: unknown[],
    options?: { parsers?: Record<number, (v: string) => unknown> },
  ): Promise<{ rows: T[]; affectedRows?: number }>;
  exec(sql: string): Promise<unknown>;
  close(): Promise<void>;
}

/** DATE (oid 1082) stays a YYYY-MM-DD string, matching the pg driver setup. */
const PARSERS: Record<number, (v: string) => unknown> = { 1082: (v) => v };

class PGliteConnection implements DatabaseConnection {
  constructor(private readonly db: PGliteLike) {}

  async executeQuery<R>(compiled: CompiledQuery): Promise<QueryResult<R>> {
    const res = await this.db.query<R>(compiled.sql, [...compiled.parameters], { parsers: PARSERS });
    return {
      rows: res.rows,
      numAffectedRows: res.affectedRows !== undefined ? BigInt(res.affectedRows) : undefined,
    };
  }

  // eslint-disable-next-line require-yield
  async *streamQuery<R>(): AsyncIterableIterator<QueryResult<R>> {
    throw new Error('streaming is not supported by the PGlite driver');
  }
}

/**
 * PGlite is a single session, so connections are handed out one at a time
 * behind a promise-chain mutex. Transactions therefore serialise, exactly
 * like a pool of size 1.
 */
class PGliteDriver implements Driver {
  private tail: Promise<void> = Promise.resolve();
  private releaseCurrent: (() => void) | undefined;
  private readonly connection: PGliteConnection;

  constructor(private readonly db: PGliteLike) {
    this.connection = new PGliteConnection(db);
  }

  async init(): Promise<void> {}

  async acquireConnection(): Promise<DatabaseConnection> {
    const previous = this.tail;
    let release!: () => void;
    this.tail = new Promise<void>((resolve) => (release = resolve));
    await previous;
    this.releaseCurrent = release;
    return this.connection;
  }

  async beginTransaction(): Promise<void> {
    await this.db.exec('BEGIN');
  }

  async commitTransaction(): Promise<void> {
    await this.db.exec('COMMIT');
  }

  async rollbackTransaction(): Promise<void> {
    await this.db.exec('ROLLBACK');
  }

  async releaseConnection(): Promise<void> {
    const release = this.releaseCurrent;
    this.releaseCurrent = undefined;
    release?.();
  }

  async destroy(): Promise<void> {
    await this.db.close();
  }
}

export class PGliteDialect implements Dialect {
  constructor(private readonly db: PGliteLike) {}
  createAdapter() {
    return new PostgresAdapter();
  }
  createDriver() {
    return new PGliteDriver(this.db);
  }
  createQueryCompiler() {
    return new PostgresQueryCompiler();
  }
  createIntrospector(db: Kysely<any>) {
    return new PostgresIntrospector(db);
  }
}
