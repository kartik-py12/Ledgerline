/**
 * Split engine. Must stay byte-for-byte equivalent to the Kotlin
 * app.ledgerline.core.split implementation; both run docs/vectors/splits.json.
 *
 * Rounding rule (all non-exact types):
 *   1. Each participant with weight w gets floor(total * w / W) paise, where
 *      W is the sum of weights (equal: every weight is 1; percent: weights are
 *      basis points and W must be 10000; shares: integer share counts).
 *   2. The remainder R = total - sum(floors) is always < number of weighted
 *      participants. It is handed out 1 paisa each to the first R participants
 *      with weight > 0, in the order the participants were given (stable order).
 *   Exact splits take the given paise as-is and must sum to the total.
 */
export type SplitType = 'equal' | 'exact' | 'percent' | 'shares';

export const SPLIT_TYPES: readonly SplitType[] = ['equal', 'exact', 'percent', 'shares'];
export const MAX_TOTAL_PAISE = 1_000_000_000_000; // 1e12 paise = 1e10 rupees
export const MAX_SHARE_WEIGHT = 1_000_000;
export const PERCENT_BASIS = 10_000; // basis points: 100.00% == 10000

export interface SplitInput {
  memberId: string;
  /** exact: paise; percent: basis points (1/100 of a percent); shares: integer weight; equal: unused. */
  value?: number | null;
}

export interface SplitShare {
  memberId: string;
  sharePaise: number;
}

export type SplitErrorCode =
  | 'invalid_total'
  | 'no_participants'
  | 'duplicate_participant'
  | 'invalid_value'
  | 'exact_sum_mismatch'
  | 'percent_sum_mismatch'
  | 'zero_total_weight';

export class SplitError extends Error {
  constructor(
    readonly code: SplitErrorCode,
    message: string,
  ) {
    super(message);
  }
}

function isNonNegInt(v: unknown): v is number {
  return typeof v === 'number' && Number.isSafeInteger(v) && v >= 0;
}

export function computeSplit(totalPaise: number, type: SplitType, inputs: readonly SplitInput[]): SplitShare[] {
  if (!Number.isSafeInteger(totalPaise) || totalPaise <= 0 || totalPaise > MAX_TOTAL_PAISE) {
    throw new SplitError('invalid_total', `total must be an integer in 1..${MAX_TOTAL_PAISE} paise`);
  }
  if (inputs.length === 0) throw new SplitError('no_participants', 'at least one participant is required');
  const seen = new Set<string>();
  for (const p of inputs) {
    if (seen.has(p.memberId)) throw new SplitError('duplicate_participant', `participant ${p.memberId} listed twice`);
    seen.add(p.memberId);
  }

  if (type === 'exact') {
    let sum = 0;
    for (const p of inputs) {
      if (!isNonNegInt(p.value) || p.value > MAX_TOTAL_PAISE) {
        throw new SplitError('invalid_value', 'exact shares must be non-negative integer paise');
      }
      sum += p.value;
    }
    if (sum !== totalPaise) {
      throw new SplitError('exact_sum_mismatch', `exact shares sum to ${sum}, total is ${totalPaise}`);
    }
    return inputs.map((p) => ({ memberId: p.memberId, sharePaise: p.value as number }));
  }

  let weights: number[];
  if (type === 'equal') {
    weights = inputs.map(() => 1);
  } else {
    const max = type === 'percent' ? PERCENT_BASIS : MAX_SHARE_WEIGHT;
    weights = inputs.map((p) => {
      if (!isNonNegInt(p.value) || p.value > max) {
        throw new SplitError('invalid_value', `${type} values must be integers in 0..${max}`);
      }
      return p.value;
    });
  }
  const totalWeight = weights.reduce((a, b) => a + b, 0);
  if (type === 'percent' && totalWeight !== PERCENT_BASIS) {
    throw new SplitError('percent_sum_mismatch', `percentages sum to ${totalWeight} basis points, need 10000`);
  }
  if (totalWeight === 0) throw new SplitError('zero_total_weight', 'at least one share must be positive');

  const T = BigInt(totalPaise);
  const W = BigInt(totalWeight);
  const shares = weights.map((w) => Number((T * BigInt(w)) / W));
  let remainder = totalPaise - shares.reduce((a, b) => a + b, 0);
  for (let i = 0; i < shares.length && remainder > 0; i++) {
    if (weights[i] > 0) {
      shares[i] += 1;
      remainder -= 1;
    }
  }
  return inputs.map((p, i) => ({ memberId: p.memberId, sharePaise: shares[i] }));
}
