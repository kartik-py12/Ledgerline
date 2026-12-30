/**
 * Goes through payments as they arrive, without being asked: gives the ones without a category a
 * category, keeps the assistant's memory current, and tells the owner only when something is worth
 * telling (hub-architecture.md §8). Runs after every sync that brought something new; a run that
 * failed, was interrupted by a question or hit a limit is tried again later.
 */
import { createHash } from "node:crypto";
import type { Clock } from "../util/clock.js";
import { startOfLocalDay } from "../util/tz.js";
import type { Replica } from "../replica/replica.js";
import type { Txn } from "../replica/schema.js";
import type { WorkerStateStore } from "../store/workerState.js";
import type { JobKind } from "../agent/prompt.js";
import { jobPrompt } from "../agent/prompt.js";
import type { Outcome } from "../agent/supervisor.js";
import { cardFromOutcome, isNothingNew, type InsightCard, type InsightStore } from "./store.js";

export const REVIEW_BATCH = 40;
export const MAX_REVIEW_CARDS_PER_DAY = 5;
const RETRY_MS = 60_000;

export interface ReviewerDeps {
  clock: Clock;
  zone: string;
  replica: Replica;
  state: WorkerStateStore;
  insights: InsightStore;
  runJob(kind: JobKind, prompt: string): Promise<Outcome | null>;
  publish(card: InsightCard): void;
  enabled(): boolean;
  /** A background run must never take the assistant down; the next sync tries again. */
  onError(e: unknown): void;
}

/** A payment counts as new again once its payee is known: that is when it can be sorted. */
export function reviewKey(t: Txn): string {
  return createHash("sha256").update([t.id, t.merchant ?? "", t.personLabel ?? "", t.upiId ?? "", t.note ?? ""].join("\u0000")).digest("hex").slice(0, 16);
}

export class Reviewer {
  private running: Promise<void> | null = null;
  private again = false;
  private retry: unknown = null;
  private stopped = false;

  constructor(private d: ReviewerDeps) {}

  /** Something may be new. Runs overlap into one. */
  kick(): Promise<void> {
    this.again = true;
    this.running ??= this.loop()
      .catch((e: unknown) => this.d.onError(e))
      .finally(() => (this.running = null));
    return this.running;
  }

  stop(): void {
    this.stopped = true;
    if (this.retry !== null) this.d.clock.clearTimeout(this.retry);
  }

  private async loop(): Promise<void> {
    while (this.again && !this.stopped) {
      this.again = false;
      // Without the owner's categories (the first sync hasn't come yet) nothing could be sorted.
      if (!this.d.enabled() || !this.d.replica.categoryList().length) return;
      const all = this.d.replica.allTransactions();
      const keys = new Map(all.map((t) => [t.id, reviewKey(t)]));
      const done = new Set(this.d.state.get().reviewed);
      const fresh = all.filter((t) => !done.has(keys.get(t.id)!)).slice(0, REVIEW_BATCH);
      if (!fresh.length) return;
      const out = await this.d.runJob("review", jobPrompt("review", { payments: fresh, zone: this.d.zone }));
      if (this.stopped) return;
      if (!out) {
        this.retry ??= this.d.clock.setTimeout(() => {
          this.retry = null;
          void this.kick();
        }, RETRY_MS);
        return;
      }
      const current = new Set(keys.values());
      await this.d.state.update((s) => void (s.reviewed = [...s.reviewed.filter((k) => current.has(k)), ...fresh.map((t) => keys.get(t.id)!)]));
      if (!isNothingNew(out)) await this.tell(out, fresh);
      if (fresh.length === REVIEW_BATCH) this.again = true;
    }
  }

  private async tell(out: Outcome, about: Txn[]): Promise<void> {
    const now = this.d.clock.now();
    if ((await this.d.insights.countKindSince("tip", startOfLocalDay(now, this.d.zone))) >= MAX_REVIEW_CARDS_PER_DAY) return;
    const card = cardFromOutcome("tip", out, now, this.d.replica.syncState().haveSeq, { txnIds: about.slice(0, 10).map((t) => t.id) }, 48);
    await this.d.insights.add(card, now);
    this.d.publish(card);
  }
}
