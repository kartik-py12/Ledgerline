/* Applies SQL migrations from server/migrations to DATABASE_URL. */
import { Client } from 'pg';
import { runMigrations } from '../src/db/migrator';

async function main(): Promise<void> {
  const url = process.env.DATABASE_URL;
  if (!url) throw new Error('DATABASE_URL is required');
  const client = new Client({ connectionString: url });
  await client.connect();
  try {
    const applied = await runMigrations({
      exec: async (s) => {
        await client.query(s);
      },
      query: async <T>(s: string, p?: unknown[]) => (await client.query(s, p as unknown[])).rows as T[],
    });
    // eslint-disable-next-line no-console
    console.log(applied.length ? `applied: ${applied.join(', ')}` : 'up to date');
  } finally {
    await client.end();
  }
}

main().catch((err) => {
  // eslint-disable-next-line no-console
  console.error(err);
  process.exit(1);
});
