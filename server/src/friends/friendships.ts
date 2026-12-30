import { Kysely } from 'kysely';
import type { DB } from '../db/types';

/** Idempotently records a friendship between two distinct users. Returns true if new. */
export async function ensureFriendship(db: Kysely<DB>, a: string, b: string): Promise<boolean> {
  if (a === b) return false;
  const [userLow, userHigh] = a < b ? [a, b] : [b, a];
  const res = await db
    .insertInto('friendships')
    .values({ userLow, userHigh })
    .onConflict((oc) => oc.columns(['userLow', 'userHigh']).doNothing())
    .executeTakeFirst();
  return Number(res.numInsertedOrUpdatedRows ?? 0) > 0;
}
