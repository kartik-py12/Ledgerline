/**
 * Split engine. Must stay equivalent to the Kotlin app.ledgerline.core.split.Splits; both
 * run docs/vectors/splits.json (and server/test/vectors/splits.json). Error codes are the
 * Kotlin SplitError names in lower case.
 *
 * Rules:
 *   - Money is integer paise; weights are integers. A weight missing for a listed member is 0.
 *     shares: 0..1_000_000; percent: basis points 0..10000 summing to exactly 10000;
 *     exact: paise summing to the total; equal: every member weighs 1.
 *   - Weighted part = floor(total * w / W). The leftover paise go one each to the first
 *     members, in member order, whose weight is above zero.
 *   - Validation order: members empty, duplicate members, negative total, total above cap,
 *     unknown member in weights, negative weight, weight above max, then the method's sum check.
 */
export type SplitType = 'equal' | 'exact' | 'percent' | 'shares';

export const SPLIT_TYPES: readonly SplitType[] = ['equal', 'exact', 'percent', 'shares'];
/** ₹100 crore, same cap as Kotlin Splits.MAX_TOTAL_PAISE. */
export const MAX_TOTAL_PAISE = 100_000_000_000;
export const MAX_SHARE_WEIGHT = 1_000_000;
export const PERCENT_BASIS = 10_000; // basis points: 100.00% == 10000

export interface SplitInput {
  memberId: string;
  /** exact: paise; percent: basis points; shares: integer weight; equal: unused. Missing = 0. */
  value?: number | null;
}

export interface SplitShare {
  memberId: string;
  sharePaise: number;
}

export interface PayerInput {
  memberId: string;
  paidPaise: number;
}

export type SplitErrorCode =
  | 'empty_members'
  | 'duplicate_member'
  | 'negative_total'
  | 'negative_weight'
  | 'zero_weights'
  | 'percent_sum'
  | 'exact_sum'
  | 'unknown_member'
  | 'overflow'
  | 'unbalanced'
  | 'bad_payers'
  /** Server only: a non-integer number (Kotlin's Long cannot express one). */
  | 'invalid_value';

export class SplitError extends Error {
  constructor(
    readonly code: SplitErrorCode,
    message: string = code,
  ) {
    super(message);
  }
}

function checkInteger(v: number, what: string): void {
  if (!Number.isSafeInteger(v)) throw new SplitError('invalid_value', `${what} must be an integer`);
}

/** Same contract as Kotlin Splits.allocate(totalPaise, members, method). */
export function allocate(
  totalPaise: number,
  members: readonly string[],
  type: SplitType,
  weights: Readonly<Record<string, number>> = {},
): SplitShare[] {
  if (members.length === 0) throw new SplitError('empty_members', 'at least one member is required');
  if (new Set(members).size !== members.length) throw new SplitError('duplicate_member', 'a member is listed twice');
  checkInteger(totalPaise, 'total');
  if (totalPaise < 0) throw new SplitError('negative_total', 'total must not be negative');
  if (totalPaise > MAX_TOTAL_PAISE) throw new SplitError('overflow', `total must be at most ${MAX_TOTAL_PAISE} paise`);

  const weightsFor = (max: number): number[] => {
    const listed = new Set(members);
    const unknown = Object.keys(weights).find((k) => !listed.has(k));
    if (unknown !== undefined) throw new SplitError('unknown_member', `weight given for ${unknown}, who is not in the split`);
    const w = members.map((m) => weights[m] ?? 0);
    w.forEach((v) => checkInteger(v, 'weight'));
    if (w.some((v) => v < 0)) throw new SplitError('negative_weight', 'weights must not be negative');
    if (w.some((v) => v > max)) throw new SplitError('overflow', `weights must be at most ${max}`);
    return w;
  };

  switch (type) {
    case 'equal':
      return weighted(totalPaise, members, members.map(() => 1));
    case 'shares':
      return weighted(totalPaise, members, weightsFor(MAX_SHARE_WEIGHT));
    case 'percent': {
      const w = weightsFor(PERCENT_BASIS);
      const sum = w.reduce((a, b) => a + b, 0);
      if (sum !== PERCENT_BASIS) throw new SplitError('percent_sum', `percentages sum to ${sum} basis points, need 10000`);
      return weighted(totalPaise, members, w);
    }
    case 'exact': {
      const w = weightsFor(MAX_TOTAL_PAISE);
      const sum = w.reduce((a, b) => a + b, 0);
      if (sum !== totalPaise) throw new SplitError('exact_sum', `exact amounts sum to ${sum}, total is ${totalPaise}`);
      return members.map((memberId, i) => ({ memberId, sharePaise: w[i] }));
    }
    default:
      throw new SplitError('invalid_value', `unknown split type ${String(type)}`);
  }
}

function weighted(total: number, members: readonly string[], w: number[]): SplitShare[] {
  const sum = w.reduce((a, b) => a + b, 0);
  if (sum <= 0) throw new SplitError('zero_weights', 'at least one weight must be above zero');
  const T = BigInt(total);
  const W = BigInt(sum);
  const base = w.map((x) => Number((T * BigInt(x)) / W));
  let rem = total - base.reduce((a, b) => a + b, 0);
  for (let i = 0; i < w.length && rem > 0; i++) {
    if (w[i] > 0) {
      base[i] += 1;
      rem -= 1;
    }
  }
  return members.map((memberId, i) => ({ memberId, sharePaise: base[i] }));
}

/** List form used by the API: participants in stable order, each with an optional value. */
export function computeSplit(totalPaise: number, type: SplitType, inputs: readonly SplitInput[]): SplitShare[] {
  const weights: Record<string, number> = {};
  for (const p of inputs) if (p.value !== undefined && p.value !== null) weights[p.memberId] = p.value;
  return allocate(
    totalPaise,
    inputs.map((p) => p.memberId),
    type,
    type === 'equal' ? {} : weights,
  );
}

/** Payers must be non-empty, distinct, non-negative and sum exactly to the total (Kotlin BAD_PAYERS). */
export function validatePayers(totalPaise: number, payers: readonly PayerInput[]): void {
  if (payers.length === 0) throw new SplitError('bad_payers', 'at least one payer is required');
  if (new Set(payers.map((p) => p.memberId)).size !== payers.length) {
    throw new SplitError('bad_payers', 'a payer is listed twice');
  }
  for (const p of payers) {
    if (!Number.isSafeInteger(p.paidPaise) || p.paidPaise < 0) throw new SplitError('bad_payers', 'paid amounts must be non-negative paise');
  }
  const sum = payers.reduce((a, p) => a + p.paidPaise, 0);
  if (sum !== totalPaise) throw new SplitError('bad_payers', `payers paid ${sum}, total is ${totalPaise}`);
}
