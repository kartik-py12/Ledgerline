import { PGlite } from '@electric-sql/pglite';
import { createPGliteDatabase, Database } from '../../src/db/database';
import { runMigrations } from '../../src/db/migrator';

/** A fresh in-process Postgres (PGlite, wasm) with all migrations applied. */
export async function createTestDb(): Promise<{ db: Database; pglite: PGlite }> {
  const pglite = new PGlite();
  await runMigrations({
    exec: async (sql) => {
      await pglite.exec(sql);
    },
    query: async <T>(sql: string, params?: unknown[]) => (await pglite.query<T>(sql, params)).rows,
  });
  return { db: createPGliteDatabase(pglite), pglite };
}
