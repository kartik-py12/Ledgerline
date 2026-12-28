import { computeNetBalances, computePairwiseDebts } from '../../src/domain/balances';
import { simplifyDebts, UnbalancedError } from '../../src/domain/simplify';
import { computeSplit } from '../../src/domain/split';
import { rng } from '../support/random';

function applyTransfers(order: string[], transfers: { fromMemberId: string; toMemberId: string; amountPaise: number }[]) {
  const m = new Map(order.map((id) => [id, 0]));
  for (const t of transfers) {
    m.set(t.fromMemberId, (m.get(t.fromMemberId) ?? 0) + t.amountPaise);
    m.set(t.toMemberId, (m.get(t.toMemberId) ?? 0) - t.amountPaise);
  }
  return m;
}

describe('debt simplification', () => {
  it('rejects unbalanced or malformed input', () => {
    expect(() => simplifyDebts([{ memberId: 'a', netPaise: 1 }])).toThrow(UnbalancedError);
    expect(() =>
      simplifyDebts([
        { memberId: 'a', netPaise: 1 },
        { memberId: 'a', netPaise: -1 },
      ]),
    ).toThrow(UnbalancedError);
    expect(() => simplifyDebts([{ memberId: 'a', netPaise: 0.5 }, { memberId: 'b', netPaise: -0.5 }])).toThrow(UnbalancedError);
  });

  it('property: simplification preserves every net balance, uses at most n-1 positive transfers', () => {
    const r = rng(7);
    for (let i = 0; i < 1000; i++) {
      const n = r.int(2, 10);
      const order = Array.from({ length: n }, (_, k) => `m${k}`);
      const expenses = Array.from({ length: r.int(0, 15) }, () => {
        const total = r.int(1, 500_000);
        const participants = order.filter(() => r.next() < 0.7);
        if (participants.length === 0) participants.push(order[0]);
        const payerCount = r.next() < 0.25 ? r.int(2, Math.min(3, n)) : 1;
        const payerIds = [...order].sort(() => r.next() - 0.5).slice(0, payerCount);
        let left = total;
        const payers = payerIds.map((memberId, k) => {
          const paidPaise = k === payerIds.length - 1 ? left : r.int(0, left);
          left -= paidPaise;
          return { memberId, paidPaise };
        });
        return {
          payers,
          shares: computeSplit(total, 'equal', participants.map((memberId) => ({ memberId }))),
        };
      });
      const settlements = Array.from({ length: r.int(0, 5) }, () => {
        const from = r.pick(order);
        const to = r.pick(order.filter((x) => x !== from));
        return { fromMemberId: from, toMemberId: to, amountPaise: r.int(1, 100_000) };
      });
      const net = computeNetBalances(order, expenses, settlements);
      expect(net.reduce((a, b) => a + b.netPaise, 0)).toBe(0);

      const transfers = simplifyDebts(net);
      expect(transfers.length).toBeLessThanOrEqual(n - 1);
      transfers.forEach((t) => expect(t.amountPaise).toBeGreaterThan(0));
      // Paying every suggested transfer brings everyone to exactly zero.
      const paid = applyTransfers(order, transfers);
      net.forEach((b) => expect(b.netPaise + (paid.get(b.memberId) ?? 0)).toBe(0));

      // Raw pairwise debts imply the same nets.
      const raw = computePairwiseDebts(order, expenses, settlements);
      const rawPaid = applyTransfers(order, raw);
      net.forEach((b) => expect(b.netPaise + (rawPaid.get(b.memberId) ?? 0)).toBe(0));
    }
  });
});
