import { sql } from 'kysely';
import { createTestApp, TestApp } from '../support/app';
import { buildOpenApi } from '../../src/bootstrap';

/**
 * The sharing server must never hold the owner's personal ledger, evidence,
 * UTRs or account numbers. These checks fail if a column or API field for
 * any of that ever appears.
 */
const FORBIDDEN = /utr|txn|account_?(no|num)|acct|ifsc|evidence|raw_?excerpt|notification|sms|bank|card_?(no|num)|balance/i;

describe('privacy boundary', () => {
  let t: TestApp;
  beforeAll(async () => {
    t = await createTestApp();
  });
  afterAll(() => t.close());

  it('has no table or column for personal-ledger data, and stores no balances', async () => {
    const cols = await sql<{ tableName: string; columnName: string }>`
      select table_name, column_name from information_schema.columns where table_schema = 'public'`.execute(t.db);
    const offenders = cols.rows.filter((c) => FORBIDDEN.test(c.tableName) || FORBIDDEN.test(c.columnName));
    expect(cols.rows.length).toBeGreaterThan(50);
    expect(offenders).toEqual([]);
    const tables = new Set(cols.rows.map((c) => c.tableName));
    expect([...tables].sort()).toEqual(
      [
        'activity',
        'audit_log',
        'device_tokens',
        'expense_comments',
        'expense_payers',
        'expense_shares',
        'expenses',
        'friendships',
        'group_members',
        'groups',
        'invites',
        'refresh_tokens',
        'schema_migrations',
        'settlements',
        'users',
      ].sort(),
    );
  });

  it('accepts no request field for personal-ledger data', () => {
    const doc = buildOpenApi(t.app);
    const fields: string[] = [];
    for (const [name, schema] of Object.entries(doc.components?.schemas ?? {})) {
      if (!/Dto$/.test(name)) continue;
      fields.push(...Object.keys((schema as { properties?: object }).properties ?? {}));
    }
    expect(fields.length).toBeGreaterThan(20);
    expect(fields.filter((f) => FORBIDDEN.test(f))).toEqual([]);
  });
});
