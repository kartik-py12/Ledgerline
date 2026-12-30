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
  const members = await db
    .selectFrom('groupMembers')
    .select(['id', 'displayName'])
    .where('groupId', '=', groupId)
    .orderBy('position')
    .execute();
  const expenses = await db
    .selectFrom('expenses')
    .select(['id', 'totalPaise'])
    .where('groupId', '=', groupId)
    .where('deletedAt', 'is', null)
    .execute();
  const shares = expenses.length
    ? await db
        .selectFrom('expenseShares')
        .select(['expenseId', 'memberId', 'sharePaise'])
        .where(
          'expenseId',
          'in',
          expenses.map((e) => e.id),
        )
        .orderBy('expenseId')
        .orderBy('position')
        .execute()
    : [];
  const payers = expenses.length
    ? await db
        .selectFrom('expensePayers')
        .select(['expenseId', 'memberId', 'paidPaise'])
        .where(
          'expenseId',
          'in',
          expenses.map((e) => e.id),
        )
        .orderBy('expenseId')
        .orderBy('position')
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
  const settlements = await db
    .selectFrom('settlements')
    .select(['fromMemberId', 'toMemberId', 'amountPaise'])
    .where('groupId', '=', groupId)
    .where('deletedAt', 'is', null)
    .execute();
  return {
    memberOrder: members.map((m) => m.id),
    memberNames: new Map(members.map((m) => [m.id, m.displayName])),
    expenses: expenses.map((e) => ({
      payers: payersByExpense.get(e.id) ?? [],
      shares: byExpense.get(e.id) ?? [],
    })),
    settlements: settlements.map((s) => ({ ...s, amountPaise: Number(s.amountPaise) })),
  };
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
