/**
 * Wall-clock helpers for one IANA zone (Asia/Kolkata for this owner), without a date library.
 * Intl gives us the zone's local parts for an instant; converting local → UTC uses the offset
 * at a nearby instant and corrects once (enough for zones with or without DST).
 */

export interface LocalParts {
  year: number;
  month: number; // 1-12
  day: number;
  hour: number;
  minute: number;
  weekday: number; // 0 = Sunday
}

const fmtCache = new Map<string, Intl.DateTimeFormat>();

function fmt(zone: string): Intl.DateTimeFormat {
  let f = fmtCache.get(zone);
  if (!f) {
    f = new Intl.DateTimeFormat("en-US", {
      timeZone: zone,
      hourCycle: "h23",
      year: "numeric",
      month: "2-digit",
      day: "2-digit",
      hour: "2-digit",
      minute: "2-digit",
      second: "2-digit",
      weekday: "short",
    });
    fmtCache.set(zone, f);
  }
  return f;
}

const WD: Record<string, number> = { Sun: 0, Mon: 1, Tue: 2, Wed: 3, Thu: 4, Fri: 5, Sat: 6 };

export function localParts(ms: number, zone: string): LocalParts {
  const parts = fmt(zone).formatToParts(new Date(ms));
  const get = (t: string) => parts.find((p) => p.type === t)?.value ?? "0";
  return {
    year: Number(get("year")),
    month: Number(get("month")),
    day: Number(get("day")),
    hour: Number(get("hour")) % 24,
    minute: Number(get("minute")),
    weekday: WD[get("weekday")] ?? 0,
  };
}

/** Offset of `zone` from UTC at instant `ms`, in milliseconds (local = utc + offset). */
export function zoneOffsetMs(ms: number, zone: string): number {
  const p = localParts(ms, zone);
  const asUtc = Date.UTC(p.year, p.month - 1, p.day, p.hour, p.minute);
  const floored = Math.floor(ms / 60_000) * 60_000;
  return asUtc - floored;
}

/** UTC instant of a local wall-clock time in `zone`. */
export function localToUtc(year: number, month: number, day: number, hour: number, minute: number, zone: string): number {
  const guess = Date.UTC(year, month - 1, day, hour, minute);
  let off = zoneOffsetMs(guess, zone);
  let utc = guess - off;
  const off2 = zoneOffsetMs(utc, zone);
  if (off2 !== off) utc = guess - off2;
  return utc;
}

/** Local calendar day key, e.g. "2026-12-28", for daily caps and event-card budgets. */
export function dayKey(ms: number, zone: string): string {
  const p = localParts(ms, zone);
  return `${p.year}-${String(p.month).padStart(2, "0")}-${String(p.day).padStart(2, "0")}`;
}

/** Local month key, e.g. "2026-12". */
export function monthKey(ms: number, zone: string): string {
  return dayKey(ms, zone).slice(0, 7);
}

/** Start of the local day containing `ms`, as a UTC instant. */
export function startOfLocalDay(ms: number, zone: string): number {
  const p = localParts(ms, zone);
  return localToUtc(p.year, p.month, p.day, 0, 0, zone);
}

/** Adds whole local days to a local date (handles month ends via Date.UTC normalisation). */
export function addLocalDays(year: number, month: number, day: number, delta: number): { year: number; month: number; day: number } {
  const d = new Date(Date.UTC(year, month - 1, day + delta));
  return { year: d.getUTCFullYear(), month: d.getUTCMonth() + 1, day: d.getUTCDate() };
}

/** "9:40 AM"-style label in the zone (12-hour, as the owner's locale uses). */
export function clockLabel(ms: number, zone: string): string {
  return new Intl.DateTimeFormat("en-IN", { timeZone: zone, hour: "numeric", minute: "2-digit", hour12: true }).format(new Date(ms));
}
