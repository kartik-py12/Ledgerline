/**
 * Entities of the minimised replica (hub-architecture.md §9 "Sent"). Anything else the phone
 * might send is dropped by the schema (zod strips unknown keys); identifier-shaped text inside
 * allowed fields (VPAs, long digit runs, masked account numbers) is redacted on the way in.
 * Money is integer paise; time is epoch millis UTC.
 */
import { z } from "zod";
import { cleanLine, redactIdentifiers } from "../util/text.js";

export const REPLICA_SCHEMA = 1;

/** Field names that §9 says never leave the phone. Their presence is counted and reported. */
export const FORBIDDEN_KEYS = new Set([
  "utr", "vpa", "upiId", "accountNumber", "account_number", "accountNo", "last4", "accountLast4", "ifsc",
  "phone", "phoneNumber", "mobile", "email", "rawExcerpt", "raw", "rawText", "notificationText", "screenText",
  "evidence", "evidenceIds", "sourceRef", "gmail", "location", "lat", "lng", "contactId",
]);

const paise = z.number().int().min(-1e13).max(1e13);
const posPaise = z.number().int().min(0).max(1e13);
const ms = z.number().int().min(0).max(8.64e15);

/** Text from the phone that might carry payee-chosen content: one line, capped, identifiers redacted. */
const text = (max: number) => z.preprocess((v) => (typeof v === "string" ? cleanLine(redactIdentifiers(v), max) : v), z.string().max(max + 1));
const optText = (max: number) => text(max).nullish().transform((v) => (v ? v : null));

export const TransactionSchema = z.object({
  id: z.string().min(1).max(64),
  /** Minute precision is enforced on ingest. */
  ts: ms,
  amountPaise: posPaise,
  direction: z.enum(["debit", "credit"]),
  status: z.enum(["success", "failed", "pending"]).default("success"),
  accountAlias: optText(24),
  category: optText(32),
  merchant: optText(40),
  merchantKind: optText(24),
  personLabel: optText(40),
  method: optText(16),
  tags: z.array(text(24)).max(8).default([]),
  confidence: z.number().min(0).max(1).default(0.7),
  splitId: z.string().max(64).nullish().transform((v) => v ?? null),
});
export type Txn = z.infer<typeof TransactionSchema>;

export const GoalSchema = z.object({
  id: z.string().min(1).max(64),
  name: text(40),
  targetPaise: posPaise,
  savedPaise: posPaise.default(0),
  targetDate: ms.nullish().transform((v) => v ?? null),
  priority: z.number().int().min(0).max(100).default(0),
  reason: optText(120),
  /** Deterministic daily set-aside from the phone's planner. */
  dailySetAsidePaise: posPaise.nullish().transform((v) => v ?? null),
});
export type Goal = z.infer<typeof GoalSchema>;

export const WishSchema = z.object({
  id: z.string().min(1).max(64),
  name: text(60),
  pricePaise: posPaise,
  wantLevel: z.number().int().min(1).max(5).default(3),
  goalId: z.string().max(64).nullish().transform((v) => v ?? null),
  link: z
    .string()
    .max(300)
    .nullish()
    .transform((v) => (v && /^https:\/\/[^\s@]+$/i.test(v) ? v : null)),
  /** Planner lane computed on the phone (BUY_NOW / PLAN / SOMEDAY). */
  lane: z.enum(["BUY_NOW", "PLAN", "SOMEDAY"]).nullish().transform((v) => v ?? null),
  planDailyPaise: posPaise.nullish().transform((v) => v ?? null),
  planByDate: ms.nullish().transform((v) => v ?? null),
});
export type Wish = z.infer<typeof WishSchema>;

export const AccountSchema = z.object({
  id: z.string().min(1).max(64),
  alias: text(24),
  kind: z.enum(["bank", "card", "wallet", "credit_line", "cash"]).default("bank"),
  balancePaise: paise.nullish().transform((v) => v ?? null),
  asOf: ms.nullish().transform((v) => v ?? null),
});
export type Account = z.infer<typeof AccountSchema>;

export const PocketSchema = z.object({
  id: z.string().min(1).max(64),
  name: text(32),
  balancePaise: paise,
});
export type Pocket = z.infer<typeof PocketSchema>;

export const SplitBalanceSchema = z.object({
  id: z.string().min(1).max(64),
  personLabel: text(40),
  /** Positive: they owe the owner. Negative: the owner owes them. */
  netPaise: paise,
});
export type SplitBalance = z.infer<typeof SplitBalanceSchema>;

export const MonthAggSchema = z.object({
  id: z.string().min(1).max(64),
  month: z.string().regex(/^\d{4}-\d{2}$/),
  category: text(32),
  debitPaise: posPaise,
  creditPaise: posPaise.default(0),
  count: z.number().int().min(0).default(0),
});
export type MonthAgg = z.infer<typeof MonthAggSchema>;

export const ENTITY_SCHEMAS = {
  transaction: TransactionSchema,
  goal: GoalSchema,
  wish: WishSchema,
  account: AccountSchema,
  pocket: PocketSchema,
  split_balance: SplitBalanceSchema,
  month_agg: MonthAggSchema,
} as const;
export type EntityName = keyof typeof ENTITY_SCHEMAS;

export function isEntity(e: string): e is EntityName {
  return Object.prototype.hasOwnProperty.call(ENTITY_SCHEMAS, e);
}

/** The phone's deterministic plan block (§6.4 plan_current). The worker never computes these. */
export const PlanSchema = z.object({
  asOf: ms,
  safeToSpendTodayPaise: paise,
  saveTodayPaise: paise,
  spentTodayPaise: posPaise,
  freeCashAfterBillsPaise: paise,
  bufferPaise: posPaise,
  nextIncomeAt: ms.nullish().transform((v) => v ?? null),
  streakDays: z.number().int().min(0).max(10_000).default(0),
  /** Largest amount that fits BUY_NOW today (keeps the buffer). Lets the worker classify by comparison only. */
  buyNowMaxPaise: posPaise.nullish().transform((v) => v ?? null),
  /** Amounts above this are SOMEDAY (> 6 months of current savings pace). */
  somedayAbovePaise: posPaise.nullish().transform((v) => v ?? null),
  dailySavePacePaise: posPaise.nullish().transform((v) => v ?? null),
  bills: z
    .array(z.object({ name: text(32), amountPaise: posPaise, dueAt: ms }))
    .max(50)
    .default([]),
  smallWins: z.array(text(60)).max(10).default([]),
});
export type Plan = z.infer<typeof PlanSchema>;

/** The phone's what-if answer (plan.whatIf.result). */
export const WhatIfSchema = z.object({
  amountPaise: posPaise,
  lane: z.enum(["BUY_NOW", "PLAN", "SOMEDAY"]),
  dailySetAsidePaise: posPaise.nullish().transform((v) => v ?? null),
  byDate: ms.nullish().transform((v) => v ?? null),
  freeCashAfterPaise: paise.nullish().transform((v) => v ?? null),
  keepsBuffer: z.boolean().nullish().transform((v) => v ?? null),
});
export type WhatIf = z.infer<typeof WhatIfSchema>;

/** Collects forbidden keys present anywhere in a value (one level of nesting is enough for ops). */
export function forbiddenKeysIn(v: unknown, depth = 0): string[] {
  if (!v || typeof v !== "object" || depth > 3) return [];
  const out: string[] = [];
  for (const [k, val] of Object.entries(v as Record<string, unknown>)) {
    if (FORBIDDEN_KEYS.has(k)) out.push(k);
    out.push(...forbiddenKeysIn(val, depth + 1));
  }
  return out;
}
