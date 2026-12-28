import { CamelCasePlugin, Kysely, PostgresDialect, sql, RawBuilder } from 'kysely';
import { Pool, types } from 'pg';
import type { DB } from './types';
import { PGliteDialect, PGliteLike } from './pglite-dialect';

export const KYSELY = Symbol('KYSELY');
export type Database = Kysely<DB>;

// bigint (int8) -> number. Paise totals stay far below 2^53.
types.setTypeParser(20, (v: string) => Number(v));
// date -> 'YYYY-MM-DD' string (no timezone shifting).
types.setTypeParser(1082, (v: string) => v);

export function createPgDatabase(connectionString: string): Database {
  const pool = new Pool({ connectionString, max: 10 });
  return new Kysely<DB>({ dialect: new PostgresDialect({ pool }), plugins: [new CamelCasePlugin()] });
}

export function createPGliteDatabase(pglite: PGliteLike): Database {
  return new Kysely<DB>({ dialect: new PGliteDialect(pglite), plugins: [new CamelCasePlugin()] });
}

/** Portable jsonb parameter: bound as text then cast, so pg and PGlite agree. */
export function jsonb(value: unknown): RawBuilder<unknown> {
  return sql`cast(cast(${JSON.stringify(value ?? null)} as text) as jsonb)`;
}
