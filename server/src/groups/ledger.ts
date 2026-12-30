import { Kysely } from 'kysely';
import type { DB } from '../db/types';
import { computeNetBalances, computePairwiseDebts, ExpenseForBalance, SettlementForBalance } from '../domain/balances';
import { NetBalance, simplifyDebts, Transfer } from '../domain/simplify';

export interface GroupLedger {
  memberOrder: string[];
  memberNames: Map<string, string>;
  expenses: ExpenseForBalance[];
  settlements: SettlementForBalance[];
}

/** Loads every live expense (with shares) and settlement of a group. */
export async function loadGroupLedger(db: Kysely<DB>, groupId: string): Promise<GroupLedger> {
  return (await loadGroupLedgers(db, [groupId])).get(groupId) as GroupLedger;
}

/**
 * Loads the ledgers of several groups with a fixed number of queries (five),
 * however many groups there are (review A5: list endpoints were N+1).
 */
export async function loadGroupLedgers(db: Kysely<DB>, groupIds: readonly string[]): Promise<Map<string, GroupLedger>> {
  const out = new Map<string, GroupLedger>();
  const ids = [...new Set(groupIds)];
  if (ids.length === 0) return out;
  for (const id of ids) out.set(id, { memberOrder: [], memberNames: new Map(), expenses: [], settlements: [] });
  const members = await db
    .selectFrom('groupMembers')
    .select(['id', 'groupId', 'displayName'])
    .where('groupId', 'in', ids)
    .orderBy('groupId')
    .orderBy('position')
    .execute();
  for (const m of members) {
    const l = out.get(m.groupId) as GroupLedger;
    l.memberOrder.push(m.id);
    l.memberNames.set(m.id, m.displayName);
  }
  const expenses = await db
    .selectFrom('expenses')
    .select(['id', 'groupId'])
    .where('groupId', 'in', ids)
    .where('deletedAt', 'is', null)
    .execute();
  const expenseIds = expenses.map((e) => e.id);
  const shares = expenseIds.length
    ? await db
        .selectFrom('expenseShares as s')
        .innerJoin('expenses as e', 'e.id', 's.expenseId')
        .select(['s.expenseId', 's.memberId', 's.sharePaise'])
        .where('e.groupId', 'in', ids)
        .where('e.deletedAt', 'is', null)
        .orderBy('s.expenseId')
        .orderBy('s.position')
        .execute()
    : [];
  const payers = expenseIds.length
    ? await db
        .selectFrom('expensePayers as p')
        .innerJoin('expenses as e', 'e.id', 'p.expenseId')
        .select(['p.expenseId', 'p.memberId', 'p.paidPaise'])
        .where('e.groupId', 'in', ids)
        .where('e.deletedAt', 'is', null)
        .orderBy('p.expenseId')
        .orderBy('p.position')
        .execute()
    : [];
  const payersByExpense = new Map<string, { memberId: string; paidPaise: number }[]>();
  for (const p of payers) {
    const list = payersByExpense.get(p.expenseId) ?? [];
    list.push({ memberId: p.memberId, paidPaise: Number(p.paidPaise) });
    payersByExpense.set(p.expenseId, list);
  }
  const byExpense = new Map<string, { memberId: string; sharePaise: number }[]>();
  for (const s of shares) {
    const list = byExpense.get(s.expenseId) ?? [];
    list.push({ memberId: s.memberId, sharePaise: Number(s.sharePaise) });
    byExpense.set(s.expenseId, list);
  }
  for (const e of expenses) {
    (out.get(e.groupId) as GroupLedger).expenses.push({
      payers: payersByExpense.get(e.id) ?? [],
      shares: byExpense.get(e.id) ?? [],
    });
  }
  const settlements = await db
    .selectFrom('settlements')
    .select(['groupId', 'fromMemberId', 'toMemberId', 'amountPaise'])
    .where('groupId', 'in', ids)
    .where('deletedAt', 'is', null)
    .execute();
  for (const s of settlements) {
    (out.get(s.groupId) as GroupLedger).settlements.push({
      fromMemberId: s.fromMemberId,
      toMemberId: s.toMemberId,
      amountPaise: Number(s.amountPaise),
    });
  }
  return out;
}

export function netBalances(l: GroupLedger): NetBalance[] {
  return computeNetBalances(l.memberOrder, l.expenses, l.settlements);
}

export function pairwise(l: GroupLedger): Transfer[] {
  return computePairwiseDebts(l.memberOrder, l.expenses, l.settlements);
}

export function simplified(l: GroupLedger): Transfer[] {
  return simplifyDebts(netBalances(l));
}
