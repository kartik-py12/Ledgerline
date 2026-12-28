import { existsSync, readFileSync } from 'fs';
import { join } from 'path';
import { allocate, computeSplit, SplitError, SplitType, validatePayers } from '../../src/domain/split';
import { simplifyDebts } from '../../src/domain/simplify';
import { computeNetBalances } from '../../src/domain/balances';

/**
 * Shared split vectors. Two files, two formats, one algorithm:
 *  - server/test/vectors/splits.json (this package): splits / simplify / ledgers.
 *  - docs/vectors/splits.json (written by the Kotlin core, app.ledgerline.core.split.Splits):
 *    allocations / groups. Run automatically once it exists in the monorepo checkout.
 * Error codes are compared case-insensitively (Kotlin uses UPPER_SNAKE enum names).
 */
const OWN = join(__dirname, '..', 'vectors', 'splits.json');
const KOTLIN = process.env.KOTLIN_SPLIT_VECTORS ?? join(__dirname, '..', '..', '..', 'docs', 'vectors', 'splits.json');

function errorCode(fn: () => unknown): string | undefined {
  try {
    fn();
  } catch (e) {
    if (e instanceof SplitError) return e.code;
    throw e;
  }
  return undefined;
}

type Participant = { memberId: string; value?: number | null };
type Transfer = { fromMemberId: string; toMemberId: string; amountPaise: number };

describe('server split vectors', () => {
  const data = JSON.parse(readFileSync(OWN, 'utf8')) as {
    splits: { name: string; totalPaise: number; type: SplitType; participants: Participant[]; expected?: { memberId: string; sharePaise: number }[]; error?: string }[];
    simplify: { name: string; balances: { memberId: string; netPaise: number }[]; expected: Transfer[] }[];
    ledgers: {
      name: string;
      members: string[];
      expenses: { payerMemberId?: string; payers?: { memberId: string; paidPaise: number }[]; totalPaise: number; type: SplitType; participants: Participant[] }[];
      settlements: Transfer[];
      expectedNet: { memberId: string; netPaise: number }[];
      expectedSimplified: Transfer[];
    }[];
  };

  it.each(data.splits.map((c) => [c.name, c] as const))('split: %s', (_n, c) => {
    if (c.error) expect(errorCode(() => computeSplit(c.totalPaise, c.type, c.participants))).toBe(c.error);
    else expect(computeSplit(c.totalPaise, c.type, c.participants)).toEqual(c.expected);
  });

  it.each(data.simplify.map((c) => [c.name, c] as const))('simplify: %s', (_n, c) => {
    expect(simplifyDebts(c.balances)).toEqual(c.expected);
  });

  it.each(data.ledgers.map((c) => [c.name, c] as const))('ledger: %s', (_n, c) => {
    const expenses = c.expenses.map((e) => ({
      payers: e.payers ?? [{ memberId: e.payerMemberId as string, paidPaise: e.totalPaise }],
      shares: computeSplit(e.totalPaise, e.type, e.participants),
    }));
    const net = computeNetBalances(c.members, expenses, c.settlements);
    expect(net).toEqual(c.expectedNet);
    expect(simplifyDebts(net)).toEqual(c.expectedSimplified);
  });
});

interface KotlinAllocation {
  name: string;
  totalPaise: number;
  members: string[];
  method: SplitType;
  weights?: Record<string, number>;
  expected?: { memberId: string; paise: number }[];
  expectedError?: string;
}
interface KotlinGroup {
  name: string;
  members: string[];
  expenses: { id?: string; totalPaise: number; paidBy: Record<string, number>; members: string[]; method: SplitType; weights?: Record<string, number> }[];
  settlements?: { from: string; to: string; amountPaise: number }[];
  expectedBalances?: Record<string, number>;
  expectedTransfers?: { from: string; to: string; amountPaise: number }[];
  expectedError?: string;
}

const kotlinDescribe = existsSync(KOTLIN) ? describe : describe.skip;

kotlinDescribe('Kotlin core split vectors (docs/vectors/splits.json)', () => {
  const data = existsSync(KOTLIN)
    ? (JSON.parse(readFileSync(KOTLIN, 'utf8')) as { allocations?: KotlinAllocation[]; groups?: KotlinGroup[] })
    : {};
  const allocations = data.allocations ?? [];
  const groups = data.groups ?? [];

  it('has cases', () => {
    expect(allocations.length + groups.length).toBeGreaterThan(0);
  });

  it.each(allocations.map((c) => [c.name, c] as const))('allocation: %s', (_n, c) => {
    const run = () => allocate(c.totalPaise, c.members, c.method, c.weights ?? {});
    if (c.expectedError) {
      expect(errorCode(run)?.toUpperCase()).toBe(c.expectedError.toUpperCase());
    } else {
      expect(run().map((s) => ({ memberId: s.memberId, paise: s.sharePaise }))).toEqual(c.expected);
    }
  });

  it.each(groups.map((c) => [c.name, c] as const))('group: %s', (_n, g) => {
    const run = () => {
      const expenses = g.expenses.map((e) => {
        const payers = Object.entries(e.paidBy).map(([memberId, paidPaise]) => ({ memberId, paidPaise }));
        validatePayers(e.totalPaise, payers);
        return { payers, shares: allocate(e.totalPaise, e.members, e.method, e.weights ?? {}) };
      });
      const settlements = (g.settlements ?? []).map((s) => ({ fromMemberId: s.from, toMemberId: s.to, amountPaise: s.amountPaise }));
      const net = computeNetBalances(g.members, expenses, settlements);
      return { net, transfers: simplifyDebts(net) };
    };
    if (g.expectedError) {
      expect(errorCode(run)?.toUpperCase()).toBe(g.expectedError.toUpperCase());
      return;
    }
    const { net, transfers } = run();
    if (g.expectedBalances) expect(Object.fromEntries(net.map((b) => [b.memberId, b.netPaise]))).toEqual(g.expectedBalances);
    if (g.expectedTransfers) {
      expect(transfers.map((t) => ({ from: t.fromMemberId, to: t.toMemberId, amountPaise: t.amountPaise }))).toEqual(g.expectedTransfers);
    }
  });
});
