import { PGlite } from '@electric-sql/pglite';
import { mkdtempSync, copyFileSync, rmSync } from 'fs';
import { tmpdir } from 'os';
import { join } from 'path';
import { listMigrations, MIGRATIONS_DIR, runMigrations } from '../../src/db/migrator';

describe('migrations', () => {
  it('apply in order, are recorded once, and 0002 backfills payers from existing expenses', async () => {
    const pg = new PGlite();
    const ex = {
      exec: async (s: string) => void (await pg.exec(s)),
      query: async <T>(s: string, p?: unknown[]) => (await pg.query<T>(s, p)).rows,
    };
    const first = mkdtempSync(join(tmpdir(), 'mig-'));
    try {
      copyFileSync(join(MIGRATIONS_DIR, '0001_init.sql'), join(first, '0001_init.sql'));
      expect(await runMigrations(ex, first)).toEqual(['0001_init.sql']);
      const u = '00000000-0000-4000-8000-000000000001';
      const g = '00000000-0000-4000-8000-000000000002';
      const m = '00000000-0000-4000-8000-000000000003';
      const e = '00000000-0000-4000-8000-000000000004';
      await pg.exec(`
        INSERT INTO users (id, name) VALUES ('${u}', 'Asha Verma');
        INSERT INTO groups (id, name, request_hash, created_by) VALUES ('${g}', 'Goa', 'h', '${u}');
        INSERT INTO group_members (id, group_id, user_id, display_name, role, position, created_by) VALUES ('${m}', '${g}', '${u}', 'Asha', 'owner', 0, '${u}');
        INSERT INTO expenses (id, group_id, payer_member_id, total_paise, description, expense_date, split_type, request_hash, created_by, updated_by)
          VALUES ('${e}', '${g}', '${m}', 4500, 'Ferry', '2026-12-20', 'equal', 'h', '${u}', '${u}');`);

      const rest = await runMigrations(ex);
      expect(rest).toEqual(listMigrations().map((x) => x.name).filter((n) => n !== '0001_init.sql'));
      expect(await runMigrations(ex)).toEqual([]);
      const payers = await ex.query<{ member_id: string; paid_paise: number }>('SELECT member_id, paid_paise FROM expense_payers');
      expect(payers).toEqual([{ member_id: m, paid_paise: 4500 }]);
      const cols = await ex.query<{ column_name: string }>(
        "SELECT column_name FROM information_schema.columns WHERE table_name = 'expenses' AND column_name = 'payer_member_id'",
      );
      expect(cols).toEqual([]);
    } finally {
      rmSync(first, { recursive: true, force: true });
      await pg.close();
    }
  });

  it('rolls back a failing migration', async () => {
    const pg = new PGlite();
    const dir = mkdtempSync(join(tmpdir(), 'mig-'));
    try {
      const { writeFileSync } = await import('fs');
      writeFileSync(join(dir, '0001_ok.sql'), 'CREATE TABLE a (id int);');
      writeFileSync(join(dir, '0002_bad.sql'), 'CREATE TABLE b (id int); SELECT nope FROM nowhere;');
      const ex = {
        exec: async (s: string) => void (await pg.exec(s)),
        query: async <T>(s: string, p?: unknown[]) => (await pg.query<T>(s, p)).rows,
      };
      await expect(runMigrations(ex, dir)).rejects.toThrow(/0002_bad\.sql/);
      const tables = await ex.query<{ table_name: string }>("SELECT table_name FROM information_schema.tables WHERE table_schema = 'public' ORDER BY 1");
      expect(tables.map((t) => t.table_name)).toEqual(['a', 'schema_migrations']);
    } finally {
      rmSync(dir, { recursive: true, force: true });
      await pg.close();
    }
  });
});
