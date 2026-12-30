/**
 * Scheduled insights (hub-architecture.md §8, Q10), in the owner's zone:
 *   digest      daily 08:00
 *   weekly      Sunday 19:00
 *   wish_watch  Saturday 11:00
 *   event       after a sync whose deterministic anomaly flag fired; at most 2 event cards a day
 *
 * Catch-up: a MacBook sleeps for hours, and timers don't fire while it does. Every tick compares
 * each job's most recent scheduled time with its lastRun and runs a missed job ONCE, if it is
 * still within that job's catch-up window. Ticks run on a timer (at most 15 min apart) and on
 * wake, which shows up as a timer firing far later than asked.
 */
import type { Clock } from "../util/clock.js";
import { addLocalDays, dayKey, localParts, localToUtc, startOfLocalDay } from "../util/tz.js";
import type { WorkerStateStore } from "../store/workerState.js";
import type { AgentLog } from "../store/agentLog.js";
import type { JobKind } from "../agent/prompt.js";
import { jobPrompt } from "../agent/prompt.js";
import type { Outcome } from "../agent/supervisor.js";
import { cardFromOutcome, isNothingNew, type InsightCard, type InsightKind, type InsightStore } from "./store.js";

export interface ScheduledJob {
  key: Exclude<JobKind, "event">;
  /** Local weekday 0-6 (Sunday 0), or null for daily. */
  weekday: number | null;
  hour: number;
  minute: number;
  /** How late a missed run may still be caught up. */
  catchUpMs: number;
  kind: InsightKind;
  ttlHours: number;
}

export const JOBS: ScheduledJob[] = [
  { key: "digest", weekday: null, hour: 8, minute: 0, catchUpMs: 12 * 3600_000, kind: "digest", ttlHours: 18 },
  { key: "weekly", weekday: 0, hour: 19, minute: 0, catchUpMs: 3 * 24 * 3600_000, kind: "trend", ttlHours: 72 },
  { key: "wish_watch", weekday: 6, hour: 11, minute: 0, catchUpMs: 7 * 24 * 3600_000, kind: "wish", ttlHours: 72 },
];

export const MAX_EVENT_CARDS_PER_DAY = 2;
const MAX_TICK_GAP_MS = 15 * 60_000;
const WAKE_SLACK_MS = 2 * 60_000;

/** Most recent scheduled instant at or before `now`. */
export function lastScheduled(job: ScheduledJob, now: number, zone: string): number {
  const l = localParts(now, zone);
  for (let back = 0; back <= 7; back++) {
    const d = addLocalDays(l.year, l.month, l.day, -back);
    const at = localToUtc(d.year, d.month, d.day, job.hour, job.minute, zone);
    if (at > now) continue;
    if (job.weekday === null) return at;
    if (localParts(at, zone).weekday === job.weekday) return at;
  }
  return 0;
}

/** Next scheduled instant strictly after `now`. */
export function nextScheduled(job: ScheduledJob, now: number, zone: string): number {
  const l = localParts(now, zone);
  for (let fwd = 0; fwd <= 8; fwd++) {
    const d = addLocalDays(l.year, l.month, l.day, fwd);
    const at = localToUtc(d.year, d.month, d.day, job.hour, job.minute, zone);
    if (at <= now) continue;
    if (job.weekday === null || localParts(at, zone).weekday === job.weekday) return at;
  }
  return now + 24 * 3600_000;
}

export interface SchedulerDeps {
  clock: Clock;
  zone: string;
  state: WorkerStateStore;
  insights: InsightStore;
  log: AgentLog;
  runJob(kind: JobKind, prompt: string): Promise<Outcome | null>;
  /** Called with every new card (the worker pushes it to connected phones). */
  publish(card: InsightCard): void;
  /** Current replica seq for basedOnSeq. */
  seq(): number;
  /** False while Mac AI is off or not ready; ticks then do nothing. */
  enabled(): boolean;
  hasPayments(): boolean;
  /** Goes through new payments that a failed or skipped run left behind. */
  review?(): void;
}

export class Scheduler {
  private timer: unknown = null;
  private expectedAt = 0;
  private busy: Promise<void> = Promise.resolve();
  private running = false;

  constructor(private d: SchedulerDeps) {}

  start(): void {
    this.running = true;
    this.arm();
  }

  stop(): void {
    this.running = false;
    if (this.timer !== null) this.d.clock.clearTimeout(this.timer);
    this.timer = null;
  }

  private arm(): void {
    if (!this.running) return;
    const now = this.d.clock.now();
    const next = Math.min(...JOBS.map((j) => nextScheduled(j, now, this.d.zone)), now + MAX_TICK_GAP_MS);
    const delay = Math.max(1000, next - now + 500);
    this.expectedAt = now + delay;
    this.timer = this.d.clock.setTimeout(() => {
      const late = this.d.clock.now() - this.expectedAt;
      if (late > WAKE_SLACK_MS) void this.d.log.append({ ts: this.d.clock.now(), kind: "epoch", code: "wake", text: `woke ${Math.round(late / 60_000)} min late` });
      void this.tick().finally(() => this.arm());
    }, delay);
  }

  /** Runs every due job once (catch-up included). Serialised. Returns the job keys that ran. */
  tick(): Promise<string[]> {
    const p = this.busy.then(() => this.tickInner());
    this.busy = p.then(() => {}, () => {});
    return p;
  }

  private async tickInner(): Promise<string[]> {
    // Before the first payments arrive a brief could only say that there is nothing to say.
    if (!this.d.enabled() || !this.d.hasPayments()) return [];
    const ran: string[] = [];
    const now = this.d.clock.now();
    for (const job of JOBS) {
      const at = lastScheduled(job, now, this.d.zone);
      const last = this.d.state.get().lastRun[job.key] ?? 0;
      if (!at || last >= at) continue;
      if (now - at > job.catchUpMs) {
        // Too late to be useful; skip this occurrence but remember it was considered.
        await this.d.state.update((s) => void (s.lastRun[job.key] = now));
        continue;
      }
      // Mark first so a crash or a slow job never runs the same occurrence twice.
      await this.d.state.update((s) => void (s.lastRun[job.key] = now));
      const out = await this.d.runJob(job.key, jobPrompt(job.key));
      ran.push(job.key);
      if (out && !isNothingNew(out)) await this.emit(cardFromOutcome(job.kind, out, this.d.clock.now(), this.d.seq(), {}, job.ttlHours));
    }
    await this.d.state.update((s) => void (s.lastTickAt = now));
    this.d.review?.();
    return ran;
  }

  /** §8 event explain, after a sync where the phone's anomaly flag fired. */
  async onAnomalies(anomalies: Array<{ category: string; ratio: number }>): Promise<boolean> {
    if (!this.d.enabled()) return false;
    const flagged = anomalies.filter((a) => a.ratio > 2).slice(0, 3);
    if (!flagged.length) return false;
    const now = this.d.clock.now();
    const today = startOfLocalDay(now, this.d.zone);
    if ((await this.d.insights.countKindSince("alert", today)) >= MAX_EVENT_CARDS_PER_DAY) return false;
    const key = `event:${dayKey(now, this.d.zone)}:${flagged.map((a) => a.category).sort().join(",")}`;
    if (this.d.state.get().lastRun[key]) return false;
    await this.d.state.update((s) => {
      s.lastRun[key] = now;
      // forget event keys older than a week
      for (const k of Object.keys(s.lastRun)) if (k.startsWith("event:") && now - s.lastRun[k] > 7 * 24 * 3600_000) delete s.lastRun[k];
    });
    const out = await this.d.runJob("event", jobPrompt("event", { anomalies: flagged }));
    if (!out || isNothingNew(out)) return false;
    // Re-check the cap: another event may have landed while this one ran.
    if ((await this.d.insights.countKindSince("alert", today)) >= MAX_EVENT_CARDS_PER_DAY) return false;
    await this.emit(cardFromOutcome("alert", out, this.d.clock.now(), this.d.seq(), { categories: flagged.map((a) => a.category) }, 24));
    return true;
  }

  private async emit(card: InsightCard): Promise<void> {
    await this.d.insights.add(card, this.d.clock.now());
    this.d.publish(card);
  }
}
