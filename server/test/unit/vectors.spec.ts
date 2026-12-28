import { existsSync, readFileSync } from 'fs';
import { join } from 'path';
import { computeSplit, SplitError, SplitType } from '../../src/domain/split';
import { simplifyDebts } from '../../src/domain/simplify';
import { computeNetBalances } from '../../src/domain/balances';

/**
 * Runs the shared split vectors. server/test/vectors/splits.json is ours;
 * docs/vectors/splits.json (written by the Kotlin core builder) is run too
 * once it exists in the monorepo, so the two implementations cannot drift.
 */
type Participant = { memberId: string; value?: number | null };
interface SplitCase {
  name: string;
  totalPaise: number;
  type: SplitType;
  participants: Participant[];
  expected?: { memberId: string; sharePaise: number }[];
  error?: string;
}
interface SimplifyCase {
  name: string;
  balances: { memberId: string; netPaise: number }[];
  expected: { fromMemberId: string; toMemberId: string; amountPaise: number }[];
}
interface LedgerCase {
  name: string;
  members: string[];
  expenses: { payerMemberId: string; totalPaise: number; type: SplitType; participants: Participant[] }[];
  settlements: { fromMemberId: string; toMemberId: string; amountPaise: number }[];
  expectedNet: { memberId: string; netPaise: number }[];
  expectedSimplified: SimplifyCase['expected'];
}
interface VectorFile {
  splits?: SplitCase[];
  simplify?: SimplifyCase[];
  ledgers?: LedgerCase[];
}

const files = [
  join(__dirname, '..', 'vectors', 'splits.json'),
  join(__dirname, '..', '..', '..', 'docs', 'vectors', 'splits.json'),
].filter((f) => existsSync(f));

/** Accepts a few spellings the Kotlin side might use, so a naming difference is not a false failure. */
function normaliseSplit(raw: Record<string, any>): SplitCase {
  const participants = (raw.participants ?? raw.shares ?? raw.inputs ?? raw.members ?? []).map((p: any) =>
    typeof p === 'string' ? { memberId: p } : { memberId: p.memberId ?? p.id, value: p.value ?? p.weight ?? null },
  );
  const expected = raw.expected ?? raw.expectedShares;
  return {
    name: raw.name ?? raw.description ?? 'unnamed',
    totalPaise: raw.totalPaise ?? raw.total,
    type: String(raw.type ?? raw.splitType).toLowerCase() as SplitType,
    participants,
    expected: expected?.map((e: any) => ({ memberId: e.memberId ?? e.id, sharePaise: e.sharePaise ?? e.paise ?? e.amountPaise })),
    error: raw.error ?? raw.expectedError,
  };
}

describe.each(files)('split vectors %s', (file) => {
  const data = JSON.parse(readFileSync(file, 'utf8')) as VectorFile & Record<string, any>;
  const splits = ((data.splits ?? data.cases ?? []) as Record<string, any>[]).map(normaliseSplit);
  const simplify = (data.simplify ?? data.simplification ?? []) as SimplifyCase[];
  const ledgers = (data.ledgers ?? []) as LedgerCase[];

  it('has cases', () => {
    expect(splits.length + simplify.length).toBeGreaterThan(0);
  });

  it.each(splits.map((c) => [c.name, c] as const))('split: %s', (_n, c) => {
    if (c.error) {
      let code: string | undefined;
      try {
        computeSplit(c.totalPaise, c.type, c.participants);
      } catch (e) {
        if (e instanceof SplitError) code = e.code;
        else throw e;
      }
      // Codes are compared case-insensitively (Kotlin enums tend to be UPPER_SNAKE).
      expect(code?.toLowerCase()).toBe(c.error.toLowerCase());
    } else {
      expect(computeSplit(c.totalPaise, c.type, c.participants)).toEqual(c.expected);
    }
  });

  if (simplify.length) {
    it.each(simplify.map((c) => [c.name, c] as const))('simplify: %s', (_n, c) => {
      expect(simplifyDebts(c.balances)).toEqual(c.expected);
    });
  }

  if (ledgers.length) {
    it.each(ledgers.map((c) => [c.name, c] as const))('ledger: %s', (_n, c) => {
      const expenses = c.expenses.map((e) => ({
        payerMemberId: e.payerMemberId,
        totalPaise: e.totalPaise,
        shares: computeSplit(e.totalPaise, e.type, e.participants),
      }));
      const net = computeNetBalances(c.members, expenses, c.settlements);
      expect(net).toEqual(c.expectedNet);
      expect(simplifyDebts(net)).toEqual(c.expectedSimplified);
    });
  }
});
