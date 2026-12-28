import { Kysely } from 'kysely';
import type { DB } from '../db/types';
import { conflict } from '../common/errors';

/**
 * What one expense or settlement adds to each member's net balance
 * (paid - share; settlement: payer +amount, payee -amount). Same sign
 * convention as computeNetBalances.
 */
export type BalanceEffect = Map<string, number>;

export function expenseEffect(
  e: { payers: readonly { memberId: string; paidPaise: number }[]; shares: readonly { memberId: string; sharePaise: number }[] } | null | undefined,
): BalanceEffect {
  const out: BalanceEffect = new Map();
  if (!e) return out;
  for (const p of e.payers) out.set(p.memberId, (out.get(p.memberId) ?? 0) + Number(p.paidPaise));
  for (const s of e.shares) out.set(s.memberId, (out.get(s.memberId) ?? 0) - Number(s.sharePaise));
  return out;
}

export function settlementEffect(
  s: { fromMemberId: string; toMemberId: string; amountPaise: number } | null | undefined,
): BalanceEffect {
  const out: BalanceEffect = new Map();
  if (!s) return out;
  out.set(s.fromMemberId, Number(s.amountPaise));
  out.set(s.toMemberId, -Number(s.amountPaise));
  return out;
}

/**
 * Invariant (review A2): a member who has left had a zero balance when they
 * left (removeMember checks it), and nobody can settle with them afterwards.
 * So no later change may move their balance. Called inside the writing
 * transaction with the record's effect before and after the change; refuses
 * with 409 member_left if the change would move any left member's net.
 *
 * Balances are linear in the records, so checking each change's own delta is
 * exact and holds under concurrency: changes that each leave a left member's
 * net alone leave it alone together.
 */
export async function assertLeftMembersUntouched(
  trx: Kysely<DB>,
  groupId: string,
  before: BalanceEffect,
  after: BalanceEffect,
): Promise<void> {
  const moved: string[] = [];
  for (const id of new Set([...before.keys(), ...after.keys()])) {
    if ((after.get(id) ?? 0) !== (before.get(id) ?? 0)) moved.push(id);
  }
  if (moved.length === 0) return;
  const left = await trx
    .selectFrom('groupMembers')
    .select(['id', 'displayName'])
    .where('groupId', '=', groupId)
    .where('id', 'in', moved)
    .where('leftAt', 'is not', null)
    .orderBy('position')
    .execute();
  if (left.length === 0) return;
  throw conflict(
    'member_left',
    `${left.map((m) => m.displayName).join(', ')} left this group with a settled balance; ` +
      'this change would leave money owed by someone who is no longer in the group',
    { memberIds: left.map((m) => m.id) },
  );
}
