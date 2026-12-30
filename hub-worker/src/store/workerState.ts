/**
 * The worker's own small state, sealed with the DEK (state.enc): session epoch, daily usage
 * counters, limit/pause flags and the scheduler's last-run times. Saved after every change.
 */
import { SealedFile } from "./sealedFile.js";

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
  eventCards: number;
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
  budgetPausedUntil: number | null;
  lastRun: Record<string, number>;
  lastTickAt: number | null;
}

export function initialState(): PersistedState {
  return {
    epoch: { epoch: 0, sessionId: null, startedAt: 0, systemPrompt: null, model: null, lastContextTokens: 0, costUsd: 0, compacted: false, previous: [] },
    usage: { day: "", asks: 0, jobs: 0, eventCards: 0, inputTokens: 0, outputTokens: 0, costUsd: 0 },
    limitedUntil: null,
    limitKind: null,
    authNeeded: false,
    budgetPausedUntil: null,
    lastRun: {},
    lastTickAt: null,
  };
}

export class WorkerStateStore {
  private file: SealedFile<PersistedState>;
  private cur: PersistedState | null = null;
  private chain: Promise<unknown> = Promise.resolve();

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
    if (s.usage.day !== day) s.usage = { day, asks: 0, jobs: 0, eventCards: 0, inputTokens: 0, outputTokens: 0, costUsd: 0 };
    return s.usage;
  }

  async flush(): Promise<void> {
    await this.chain;
  }
}
