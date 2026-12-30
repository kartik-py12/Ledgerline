/** Named periods in the owner's zone. Weeks start on Monday. */
import { addLocalDays, localParts, localToUtc } from "../util/tz.js";
import { z } from "zod";

export const PERIODS = ["today", "yesterday", "this_week", "last_week", "this_month", "last_month", "last_30d", "last_90d", "this_year", "all"] as const;
export type PeriodName = (typeof PERIODS)[number];

export const PeriodInput = z.union([
  z.enum(PERIODS),
  z.object({ from: z.number().int(), to: z.number().int() }).refine((p) => p.to > p.from, "to must be after from"),
]);
export type PeriodInput = z.infer<typeof PeriodInput>;

export interface Range {
  from: number;
  to: number;
  label: string;
}

export function resolvePeriod(p: PeriodInput, now: number, zone: string): Range {
  if (typeof p !== "string") return { from: p.from, to: p.to, label: "custom" };
  const l = localParts(now, zone);
  const day = (y: number, m: number, d: number) => localToUtc(y, m, d, 0, 0, zone);
  const today = day(l.year, l.month, l.day);
  const shift = (n: number) => {
    const d = addLocalDays(l.year, l.month, l.day, n);
    return day(d.year, d.month, d.day);
  };
  const mondayDelta = (l.weekday + 6) % 7;
  switch (p) {
    case "today":
      return { from: today, to: shift(1), label: "today" };
    case "yesterday":
      return { from: shift(-1), to: today, label: "yesterday" };
    case "this_week":
      return { from: shift(-mondayDelta), to: shift(1), label: "this week" };
    case "last_week":
      return { from: shift(-mondayDelta - 7), to: shift(-mondayDelta), label: "last week" };
    case "this_month":
      return { from: day(l.year, l.month, 1), to: shift(1), label: "this month" };
    case "last_month": {
      const pm = l.month === 1 ? { y: l.year - 1, m: 12 } : { y: l.year, m: l.month - 1 };
      return { from: day(pm.y, pm.m, 1), to: day(l.year, l.month, 1), label: "last month" };
    }
    case "last_30d":
      return { from: shift(-29), to: shift(1), label: "last 30 days" };
    case "last_90d":
      return { from: shift(-89), to: shift(1), label: "last 90 days" };
    case "this_year":
      return { from: day(l.year, 1, 1), to: shift(1), label: "this year" };
    case "all":
      return { from: 0, to: shift(1), label: "all time" };
  }
}
