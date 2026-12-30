import { existsSync, readdirSync, readFileSync } from 'fs';
import { join } from 'path';

/** The two operations the runner needs; implemented for pg and for PGlite. */
export interface MigrationExecutor {
  /** Runs a multi-statement SQL script. */
  exec(sql: string): Promise<void>;
  /** Runs one parameterised statement and returns rows. */
  query<T>(sql: string, params?: unknown[]): Promise<T[]>;
}

/** server/migrations, found from both src/db (ts-node, jest) and dist/src/db (build). */
export const MIGRATIONS_DIR: string =
  process.env.MIGRATIONS_DIR ??
  [join(__dirname, '..', '..', 'migrations'), join(__dirname, '..', '..', '..', 'migrations')].find((d) =>
    existsSync(d),
  ) ??
  join(__dirname, '..', '..', 'migrations');

export function listMigrations(dir = MIGRATIONS_DIR): { name: string; sql: string }[] {
  return readdirSync(dir)
    .filter((f) => /^\d{4}_.+\.sql$/.test(f))
    .sort()
    .map((name) => ({ name, sql: readFileSync(join(dir, name), 'utf8') }));
}

/**
 * Applies pending SQL migrations in filename order, each in its own
 * transaction, recording them in schema_migrations. Returns applied names.
 */
export async function runMigrations(ex: MigrationExecutor, dir = MIGRATIONS_DIR): Promise<string[]> {
  await ex.exec(
    'CREATE TABLE IF NOT EXISTS schema_migrations (name text PRIMARY KEY, applied_at timestamptz NOT NULL DEFAULT now())',
  );
  const done = new Set(
    (await ex.query<{ name: string }>('SELECT name FROM schema_migrations')).map((r) => r.name),
  );
  const applied: string[] = [];
  for (const m of listMigrations(dir)) {
    if (done.has(m.name)) continue;
    await ex.exec('BEGIN');
    try {
      await ex.exec(m.sql);
      await ex.query('INSERT INTO schema_migrations (name) VALUES ($1)', [m.name]);
      await ex.exec('COMMIT');
    } catch (err) {
      await ex.exec('ROLLBACK');
      throw new Error(`migration ${m.name} failed: ${(err as Error).message}`);
    }
    applied.push(m.name);
  }
  return applied;
}
