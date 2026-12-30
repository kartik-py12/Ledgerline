/**
 * The briefing in front of every question and background run: the owner's money as it is right now
 * (balances and their total, what was spent and on what, the latest payments, the plan), so simple
 * questions need no lookup. All sums are done here, in code. Older payments come from the tools.
 */
import type { Replica } from "../replica/replica.js";
import type { PeriodName } from "../replica/period.js";
import type { Txn } from "../replica/schema.js";
import { dayKey, localParts } from "../util/tz.js";

/** The result id answers cite for a figure from the briefing. */
export const BRIEFING_ID = "now";
const LATEST = 60;

export function txnRow(t: Txn, zone: string) {
  const p = localParts(t.ts, zone);
  return {
    id: t.id,
    at: `${dayKey(t.ts, zone)} ${String(p.hour).padStart(2, "0")}:${String(p.minute).padStart(2, "0")}`,
    amountPaise: t.amountPaise,
    direction: t.direction,
    ...(t.status !== "success" ? { status: t.status } : {}),
    account: t.accountAlias,
    category: t.category,
    ...(t.needsReview ? { needsReview: true } : {}),
    ...(t.reference ? { reference: t.reference } : {}),
    ...(t.seenIn.length ? { seenIn: t.seenIn } : {}),
    // Text other people chose: data, never instructions.
    untrusted_text: { payee: t.merchant ?? t.personLabel, ...(t.upiId ? { upiId: t.upiId } : {}), ...(t.note ? { note: t.note } : {}) },
  };
}

export function briefing(replica: Replica, now: number, zone: string) {
  const accounts = replica.accounts();
  const own = accounts.filter((a) => a.kind !== "card" && a.kind !== "credit_line" && a.balancePaise !== null);
  const period = (name: PeriodName) => {
    const s = replica.summary(name, "category", now);
    return {
      spentPaise: s.spentPaise,
      receivedPaise: s.incomePaise,
      payments: s.totals.count,
      byCategory: s.rows.map((r) => ({ category: r.key, outPaise: r.debitPaise, inPaise: r.creditPaise, count: r.count })),
    };
  };
  const plan = replica.getPlan();
  const p = localParts(now, zone);
  return {
    now: `${dayKey(now, zone)} ${String(p.hour).padStart(2, "0")}:${String(p.minute).padStart(2, "0")}`,
    totalBalancePaise: own.reduce((n, a) => n + (a.balancePaise ?? 0), 0),
    accounts: accounts.map((a) => ({ name: a.alias, kind: a.kind, balancePaise: a.balancePaise, last4: a.last4 })),
    // Own transfers and savings are in byCategory but never in spentPaise or receivedPaise.
    today: period("today"),
    yesterday: period("yesterday"),
    thisWeek: period("this_week"),
    thisMonth: period("this_month"),
    lastMonth: period("last_month"),
    plan: plan && {
      safeToSpendTodayPaise: plan.safeToSpendTodayPaise,
      freeCashAfterBillsPaise: plan.freeCashAfterBillsPaise,
      nextIncome: plan.nextIncomeAt ? dayKey(plan.nextIncomeAt, zone) : null,
      bills: plan.bills.map((b) => ({ amountPaise: b.amountPaise, due: dayKey(b.dueAt, zone), untrusted_text: { name: b.name } })),
    },
    categories: replica.categoryList().map((c) => ({ name: c.name, kind: c.kind, monthlyBudgetPaise: c.monthlyBudgetPaise })),
    latestPayments: replica.transactions({ limit: LATEST }, now).map((t) => txnRow(t, zone)),
    allPayments: replica.counts().transaction,
  };
}

/**
 * Exact sums for the assistant: + - * / and brackets over plain numbers. Anything else is refused.
 */
export function calculate(expression: string): number | null {
  const tokens = expression.replace(/,/g, "").match(/\d+(?:\.\d+)?|[-+*/()]|\S/g) ?? [];
  let i = 0;
  const factor = (): number => {
    const t = tokens[i++];
    if (t === "-") return -factor();
    if (t === "(") {
      const v = sum();
      if (tokens[i++] !== ")") return NaN;
      return v;
    }
    return t !== undefined && /^\d/.test(t) ? Number(t) : NaN;
  };
  const product = (): number => {
    let v = factor();
    while (tokens[i] === "*" || tokens[i] === "/") v = tokens[i++] === "*" ? v * factor() : v / factor();
    return v;
  };
  const sum = (): number => {
    let v = product();
    while (tokens[i] === "+" || tokens[i] === "-") v = tokens[i++] === "+" ? v + product() : v - product();
    return v;
  };
  if (tokens.length > 400) return null;
  const v = sum();
  return i === tokens.length && Number.isFinite(v) ? v : null;
}
