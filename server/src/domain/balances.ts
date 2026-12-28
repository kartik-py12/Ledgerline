import { NetBalance, simplifyDebts, Transfer } from './simplify';

export interface ExpenseForBalance {
  /** Who put money in; sums to the expense total. Usually one payer. */
  payers: readonly { memberId: string; paidPaise: number }[];
  shares: readonly { memberId: string; sharePaise: number }[];
}

export interface SettlementForBalance {
  fromMemberId: string;
  toMemberId: string;
  amountPaise: number;
}

/**
 * Net balance per member, in the given member order:
 *   net = paid for expenses - own shares + settlements paid - settlements received.
 * Positive means the group owes this member. Always sums to zero.
 * Members that appear in records but not in memberOrder are appended in
 * first-seen order so nothing is silently dropped.
 */
export function computeNetBalances(
  memberOrder: readonly string[],
  expenses: readonly ExpenseForBalance[],
  settlements: readonly SettlementForBalance[],
): NetBalance[] {
  const net = new Map<string, number>();
  for (const id of memberOrder) net.set(id, 0);
  const add = (id: string, v: number) => net.set(id, (net.get(id) ?? 0) + v);
  for (const e of expenses) {
    for (const p of e.payers) add(p.memberId, p.paidPaise);
    for (const s of e.shares) add(s.memberId, -s.sharePaise);
  }
  for (const s of settlements) {
    add(s.fromMemberId, s.amountPaise);
    add(s.toMemberId, -s.amountPaise);
  }
  return [...net.entries()].map(([memberId, netPaise]) => ({ memberId, netPaise }));
}

/**
 * Raw pairwise debts without cross-expense simplification. Within one expense,
 * the people who owe (share above what they paid) pay the people who are owed,
 * by the same greedy rule as simplification; with a single payer that is simply
 * "each sharer owes the payer their share". A settlement from A to B reduces
 * what A owes B. Netted per pair; ordered by member positions.
 */
export function computePairwiseDebts(
  memberOrder: readonly string[],
  expenses: readonly ExpenseForBalance[],
  settlements: readonly SettlementForBalance[],
): Transfer[] {
  const pos = new Map<string, number>();
  memberOrder.forEach((id, i) => pos.set(id, i));
  const posOf = (id: string) => {
    if (!pos.has(id)) pos.set(id, pos.size);
    return pos.get(id) as number;
  };
  // owed[a|b] for a before b in order: positive => a owes b.
  const owed = new Map<string, { a: string; b: string; v: number }>();
  const addDebt = (debtor: string, creditor: string, v: number) => {
    if (debtor === creditor || v === 0) return;
    const [a, b, sign] = posOf(debtor) < posOf(creditor) ? [debtor, creditor, 1] : [creditor, debtor, -1];
    const key = `${a}|${b}`;
    const cur = owed.get(key) ?? { a, b, v: 0 };
    cur.v += sign * v;
    owed.set(key, cur);
  };
  for (const e of expenses) {
    const ids = [...new Set([...e.payers.map((p) => p.memberId), ...e.shares.map((s) => s.memberId)])].sort(
      (x, y) => posOf(x) - posOf(y),
    );
    const own = computeNetBalances(ids, [e], []);
    for (const t of simplifyDebts(own)) addDebt(t.fromMemberId, t.toMemberId, t.amountPaise);
  }
  for (const s of settlements) addDebt(s.fromMemberId, s.toMemberId, -s.amountPaise);
  return [...owed.values()]
    .filter((x) => x.v !== 0)
    .sort((x, y) => posOf(x.a) - posOf(y.a) || posOf(x.b) - posOf(y.b))
    .map((x) =>
      x.v > 0
        ? { fromMemberId: x.a, toMemberId: x.b, amountPaise: x.v }
        : { fromMemberId: x.b, toMemberId: x.a, amountPaise: -x.v },
    );
}
