/**
 * The worker's own small state, sealed with the DEK (state.enc): session epoch, daily usage
 * counters, limit/pause flags and the scheduler's last-run times. Saved after every change.
 */
import { createHash } from "node:crypto";
import { SealedFile } from "./sealedFile.js";

const DEFAULT_LIMIT_MS = 60 * 60_000;

export interface EpochState {
  epoch: number;
  sessionId: string | null;
  startedAt: number;
  /** The epoch's system prompt, kept so a resume sees the same seed. */
  systemPrompt: string | null;
  model: string | null;
  lastContextTokens: number;
  costUsd: number;
  compacted: boolean;
  /** Session ids of earlier epochs, kept encrypted for 30 days then swept. */
  previous: Array<{ sessionId: string; endedAt: number }>;
}

export interface DailyUsage {
  day: string;
  asks: number;
  jobs: number;
  /** Background runs over new payments ({@link PersistedState.reviewed}). */
  reviews: number;
  eventCards: number;
  /** Payment texts read (the only trace a read leaves). */
  reads: number;
  inputTokens: number;
  outputTokens: number;
  costUsd: number;
}

export interface PersistedState {
  epoch: EpochState;
  usage: DailyUsage;
  limitedUntil: number | null;
  limitKind: string | null;
  authNeeded: boolean;
  /** Fingerprint of the token Claude refused, so a different token clears the flag. */
  authFailedFor: string | null;
  budgetPausedUntil: number | null;
  lastRun: Record<string, number>;
  lastTickAt: number | null;
  /** Payments the assistant has gone through (a payment whose payee became known counts as new). */
  reviewed: string[];
  /** Categories it chose, by payment, until the phone's ledger shows one. */
  assigned: Record<string, string>;
}

export function initialState(): PersistedState {
  return {
    epoch: { epoch: 0, sessionId: null, startedAt: 0, systemPrompt: null, model: null, lastContextTokens: 0, costUsd: 0, compacted: false, previous: [] },
    usage: { day: "", asks: 0, jobs: 0, reviews: 0, eventCards: 0, reads: 0, inputTokens: 0, outputTokens: 0, costUsd: 0 },
    limitedUntil: null,
    limitKind: null,
    authNeeded: false,
    authFailedFor: null,
    budgetPausedUntil: null,
    lastRun: {},
    lastTickAt: null,
    reviewed: [],
    assigned: {},
  };
}

export class WorkerStateStore {
  private file: SealedFile<PersistedState>;
  private cur: PersistedState | null = null;
  private chain: Promise<unknown> = Promise.resolve();
  private tokenId: string | null = null;

  constructor(path: string, dek: Buffer) {
    this.file = new SealedFile<PersistedState>(path, dek, "state", initialState);
  }

  async load(): Promise<PersistedState> {
    if (!this.cur) {
      const s = await this.file.load();
      this.cur = { ...initialState(), ...s, epoch: { ...initialState().epoch, ...s.epoch }, usage: { ...initialState().usage, ...s.usage } };
    }
    return this.cur;
  }

  get(): PersistedState {
    if (!this.cur) throw new Error("worker state not loaded");
    return this.cur;
  }

  /** Mutates and saves (serialised). */
  update(fn: (s: PersistedState) => void): Promise<void> {
    fn(this.get());
    const snapshot = structuredClone(this.get());
    const p = this.chain.then(() => this.file.save(snapshot));
    this.chain = p.catch(() => {});
    return p;
  }

  /** Daily counters for local day `day`, reset when the day changes. */
  usageFor(day: string): DailyUsage {
    const s = this.get();
    if (s.usage.day !== day) s.usage = { day, asks: 0, jobs: 0, reviews: 0, eventCards: 0, reads: 0, inputTokens: 0, outputTokens: 0, costUsd: 0 };
    return s.usage;
  }

  /** Call once per start with the stored token. A sign-in failure only holds for the token that failed. */
  async useToken(token: string | null): Promise<void> {
    this.tokenId = token ? createHash("sha256").update(token).digest("hex").slice(0, 16) : null;
    const s = this.get();
    if (s.authNeeded && this.tokenId && s.authFailedFor !== this.tokenId) await this.update((x) => void (x.authNeeded = false));
  }

  markAuthNeeded(): Promise<void> {
    return this.update((s) => {
      s.authNeeded = true;
      s.authFailedFor = this.tokenId;
    });
  }

  /**
   * Records a usage limit and returns when it ends. Without a reset time from Claude, a limit that
   * is still running keeps its end; one that already passed says nothing about the new one.
   */
  async markLimited(now: number, resetsAt?: number, kind?: string): Promise<number> {
    const s = this.get();
    const running = s.limitedUntil && s.limitedUntil > now ? s.limitedUntil : null;
    const until = resetsAt ?? running ?? now + DEFAULT_LIMIT_MS;
    await this.update((x) => {
      x.limitKind = kind ?? (running ? x.limitKind : null) ?? "usage";
      x.limitedUntil = until;
    });
    return until;
  }

  async flush(): Promise<void> {
    await this.chain;
  }
}
