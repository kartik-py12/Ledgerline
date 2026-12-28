import { SplitError } from './split';

/**
 * Debt simplification (greedy min cash flow). Same algorithm as Kotlin
 * app.ledgerline.core.split; vectors in docs/vectors/splits.json.
 *
 * Input: net balance per member in stable order (positive = is owed money,
 * negative = owes money), summing to zero.
 * Loop until every balance is zero:
 *   creditor = member with the largest positive balance (ties: earliest in order)
 *   debtor   = member with the most negative balance (ties: earliest in order)
 *   amount   = min(creditor balance, -debtor balance)
 *   emit transfer debtor -> creditor of amount; apply it.
 * Each step zeroes at least one member, so there are at most n-1 transfers.
 * Net balances are never changed by simplification.
 */
export interface NetBalance {
  memberId: string;
  netPaise: number;
}

export interface Transfer {
  fromMemberId: string;
  toMemberId: string;
  amountPaise: number;
}

export class UnbalancedError extends SplitError {
  constructor(message: string) {
    super('unbalanced', message);
  }
}

export function simplifyDebts(balances: readonly NetBalance[]): Transfer[] {
  const ids = balances.map((b) => b.memberId);
  const bal = balances.map((b) => b.netPaise);
  if (bal.some((v) => !Number.isSafeInteger(v))) throw new UnbalancedError('balances must be integer paise');
  if (new Set(ids).size !== ids.length) throw new UnbalancedError('duplicate member in balances');
  const sum = bal.reduce((a, b) => a + b, 0);
  if (sum !== 0) throw new UnbalancedError(`balances sum to ${sum}, expected 0`);

  const transfers: Transfer[] = [];
  for (;;) {
    let ci = -1;
    let di = -1;
    for (let i = 0; i < bal.length; i++) {
      if (bal[i] > 0 && (ci === -1 || bal[i] > bal[ci])) ci = i;
      if (bal[i] < 0 && (di === -1 || bal[i] < bal[di])) di = i;
    }
    if (ci === -1 || di === -1) break;
    const amount = Math.min(bal[ci], -bal[di]);
    transfers.push({ fromMemberId: ids[di], toMemberId: ids[ci], amountPaise: amount });
    bal[ci] -= amount;
    bal[di] += amount;
  }
  return transfers;
}
