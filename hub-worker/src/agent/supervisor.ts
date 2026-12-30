/**
 * The agent supervisor (hub-architecture.md §6.2, §6.6, §6.8): one agent identity.
 *
 * - One in-flight turn at a time across asks and scheduled jobs. A priority queue (P0 voice,
 *   P1 typed, P2 what-if box, P3 scheduled job), at most `maxQueue` waiting, coalescing of the
 *   same question from phone and watch within 10 s, cancel → interrupt().
 * - The main session is one long-lived streaming query, resumed from the encrypted store after a
 *   crash and rotated into a new *epoch* weekly, near the compaction threshold, after a compaction
 *   or a model change. Every question carries the current briefing and memory.
 * - Scheduled jobs run in separate ephemeral sessions (nothing persisted) with the same locked
 *   configuration.
 * - Guardrails: per-ask step limit, per-run timeout, daily ask/job caps, per-epoch budget,
 *   usage-limit and auth detection from error results, a startup tool assertion that refuses to
 *   run on anything but the locked toolset.
 */
import type { WorkerConfig } from "../config.js";
import type { Clock } from "../util/clock.js";
import { newUuid } from "../util/ids.js";
import { cleanLine, normaliseQuestion } from "../util/text.js";
import { dayKey, startOfLocalDay } from "../util/tz.js";
import type { AgentLog } from "../store/agentLog.js";
import type { Notes } from "../store/notes.js";
import type { WorkerStateStore } from "../store/workerState.js";
import type { Replica } from "../replica/replica.js";
import type { AgentEvent, AgentRuntime, AgentSession, SessionSpec, ToolDef } from "./runtime.js";
import { mcpName } from "./runtime.js";
import { assertToolset, BUILTIN_ALLOWED, ToolsetError, type ToolGateImpl } from "./gate.js";
import { TurnContext, type AnswerCard, type Proposal, type TurnRef } from "./turn.js";
import { askMessage, epochSystemPrompt, JOB_RULES, RULES, withContext, type JobKind } from "./prompt.js";
import { briefing, BRIEFING_ID } from "./briefing.js";
import { isAuthText, isUsageLimitText } from "./limits.js";

export type Priority = 0 | 1 | 2 | 3;

export interface Requester {
  askId: string;
  deviceId: string;
  from: "phone" | "watch";
}

export interface AskRequest {
  id: string;
  deviceId: string;
  text: string;
  mode: "voice" | "text";
  from: "phone" | "watch";
  lang?: string;
  kind?: "ask" | "whatif";
  askedAt?: number;
}

export type FailCode =
  | "off" | "usage_limited" | "auth_needed" | "budget_paused" | "agent_error" | "queue_full" | "expired"
  | "cancelled" | "too_many_steps" | "timeout" | "no_answer" | "agent_restarting" | "duplicate";

export interface Outcome {
  card: AnswerCard;
  proposals: Proposal[];
  durationMs: number;
  tools: Array<{ name: string; args: string }>;
}

export interface SupervisorHooks {
  progress(r: Requester[], stage: "thinking" | "searching" | "checking plan"): void;
  answer(r: Requester[], o: Outcome): void;
  failed(r: Requester[], code: FailCode, detail?: { until?: number; message?: string }): void;
  stateChanged(): void;
  /** WebSearch health from the last search result (drives degraded_web). */
  webHealth?(ok: boolean): void;
}

export type Phase = "idle" | "starting" | "busy" | "usage_limited" | "budget_paused" | "auth_needed" | "agent_error";

export interface SupervisorStatus {
  phase: Phase;
  until: number | null;
  queue: number;
  inFlightFrom: "phone" | "watch" | "job" | null;
  epoch: number;
  usageToday: { asks: number; jobs: number; inputTokens: number; outputTokens: number; costUsd: number };
  detail: string | null;
}

export interface SupervisorDeps {
  cfg: WorkerConfig;
  runtime: AgentRuntime;
  tools: ToolDef[];
  gate: ToolGateImpl;
  turns: TurnRef;
  clock: Clock;
  state: WorkerStateStore;
  log: AgentLog;
  notes: Notes;
  replica: Replica;
  /** Resolves once no phone sync session is open (answers wait for sync end, §10 `syncing`). */
  syncIdle?: () => Promise<void>;
  /** Deletes the SDK's local plaintext transcripts (dual-write copy) when no session is open. */
  clearLocalTranscripts?: () => Promise<void>;
  hooks: SupervisorHooks;
  /** Per-run wall-clock limit. */
  runTimeoutMs?: number;
}

interface QueueItem {
  seq: number;
  priority: Priority;
  enqueuedAt: number;
  norm: string;
  req?: AskRequest;
  requesters: Requester[];
  job?: { kind: JobKind; prompt: string; resolve: (v: Outcome | null) => void };
  /** Already asked again once, in a new conversation. */
  retried?: boolean;
}

interface Run {
  item: QueueItem;
  turn: TurnContext;
  uuid: string;
  session: AgentSession;
  isMain: boolean;
  cancelled: boolean;
  retry?: boolean;
  failure: { code: FailCode; detail?: { until?: number; message?: string } } | null;
  toolNames: Map<string, string>;
  done: (e: Extract<AgentEvent, { type: "result" }> | null) => void;
}

const COALESCE_MS = 10_000;
const CRASH_WINDOW_MS = 10 * 60_000;
const CRASH_LIMIT = 5;

export class Supervisor {
  private queue: QueueItem[] = [];
  private seq = 0;
  private running: Run | null = null;
  /** The item taken off the queue (set before its session is ready, unlike `running`). */
  private active: QueueItem | null = null;
  private main: { session: AgentSession; asserted: boolean; pump: Promise<void> } | null = null;
  private starting = false;
  private pumping = false;
  private crashes: number[] = [];
  private fatal: string | null = null;
  private avgMs = 6000;
  /** Sessions whose init passed the tool assertion. */
  private verified = new WeakSet<AgentSession>();
  /**
   * The SDK's total_cost_usd is cumulative per query(), i.e. per session object, and starts at 0
   * for a resumed session. This is the last value seen per session, so each result adds only
   * what that session spent since (review B3).
   */
  private sessionCost = new WeakMap<AgentSession, number>();
  /** The briefing and memory each session last saw, so an unchanged one isn't repeated. */
  private told = new WeakMap<AgentSession, { briefing: string; memory: string }>();
  /** Sessions opened from an earlier conversation that haven't come up yet. */
  private resuming = new WeakSet<AgentSession>();
  private stopped = false;
  readonly required: string[];

  constructor(private d: SupervisorDeps) {
    this.required = [mcpName("respond")];
  }

  // ---------- status ----------

  status(): SupervisorStatus {
    const s = this.d.state.get();
    const now = this.d.clock.now();
    const u = this.d.state.usageFor(dayKey(now, this.d.cfg.zone));
    let phase: Phase = "idle";
    let until: number | null = null;
    let detail: string | null = null;
    if (this.fatal) {
      phase = "agent_error";
      detail = this.fatal;
    } else if (s.authNeeded) phase = "auth_needed";
    else if (s.limitedUntil && s.limitedUntil > now) {
      phase = "usage_limited";
      until = s.limitedUntil;
      detail = s.limitKind;
    } else if (s.budgetPausedUntil && s.budgetPausedUntil > now) {
      phase = "budget_paused";
      until = s.budgetPausedUntil;
    } else if (this.starting) phase = "starting";
    else if (this.active || this.queue.length) phase = "busy";
    const inFlightFrom = this.active ? (this.active.job ? "job" : this.active.requesters[0]?.from ?? "phone") : null;
    return {
      phase,
      until,
      queue: this.queue.filter((q) => !q.job).length,
      inFlightFrom,
      epoch: s.epoch.epoch,
      usageToday: { asks: u.asks, jobs: u.jobs, inputTokens: u.inputTokens, outputTokens: u.outputTokens, costUsd: Math.round(u.costUsd * 1e4) / 1e4 },
      detail,
    };
  }

  /** Waiting asks (excluding the one in flight). */
  waitingAsks(): number {
    return this.queue.filter((q) => !q.job).length;
  }

  // ---------- asks ----------

  /** Queues an ask. Returns its position (1 = next) or fails it through hooks.failed. */
  enqueue(req: AskRequest): { position: number; etaMs: number } | null {
    const now = this.d.clock.now();
    const rq: Requester = { askId: req.id, deviceId: req.deviceId, from: req.from };
    const block = this.blocked(now, "ask");
    if (block) {
      this.d.hooks.failed([rq], block.code, block.detail);
      return null;
    }
    if (req.askedAt && now - req.askedAt > this.d.cfg.askTtlMs) {
      this.d.hooks.failed([rq], "expired");
      return null;
    }
    const norm = normaliseQuestion(req.text);
    // Coalesce: same question from another device within 10 s → one run, answer to both.
    const twin = [this.active, ...this.queue].find(
      (q) => q && !q.job && q.norm === norm && now - q.enqueuedAt <= COALESCE_MS,
    );
    if (twin) {
      if (twin.requesters.some((r) => r.askId === rq.askId && r.deviceId === rq.deviceId)) return this.positionOf(twin);
      twin.requesters.push(rq);
      return this.positionOf(twin);
    }
    if (this.waitingAsks() >= this.d.cfg.caps.maxQueue) {
      this.d.hooks.failed([rq], "queue_full");
      return null;
    }
    const priority: Priority = req.kind === "whatif" ? 2 : req.mode === "voice" ? 0 : 1;
    const item: QueueItem = { seq: ++this.seq, priority, enqueuedAt: now, norm, req, requesters: [rq] };
    this.insert(item);
    this.d.hooks.stateChanged();
    // The owner is waiting: going through new payments can wait (the reviewer tries again).
    if (this.running?.item.job?.kind === "review" && !this.running.cancelled) {
      this.running.cancelled = true;
      void this.running.session.interrupt().catch(() => {});
    }
    void this.pump();
    return this.positionOf(item);
  }

  /** Cancels one requester's ask. Interrupts the run when nobody else waits for it. */
  async cancel(askId: string, deviceId: string): Promise<boolean> {
    const match = (r: Requester) => r.askId === askId && r.deviceId === deviceId;
    for (const q of this.queue) {
      const r = q.requesters.find(match);
      if (r) {
        q.requesters = q.requesters.filter((x) => x !== r);
        if (!q.requesters.length) this.queue = this.queue.filter((x) => x !== q);
        this.d.hooks.failed([r], "cancelled");
        this.d.hooks.stateChanged();
        return true;
      }
    }
    const item = this.active;
    const r = item && !item.job ? item.requesters.find(match) : undefined;
    if (item && r) {
      item.requesters = item.requesters.filter((x) => x !== r);
      this.d.hooks.failed([r], "cancelled");
      const run = this.running;
      if (!item.requesters.length && run && run.item === item) {
        run.cancelled = true;
        await run.session.interrupt().catch(() => {});
      }
      return true;
    }
    return false;
  }

  /** A device went away: cancel everything it was waiting for (§6.8). */
  async cancelDevice(deviceId: string): Promise<void> {
    const ids = [...(this.active ? [this.active] : []), ...this.queue].flatMap((q) => q.requesters.filter((r) => r.deviceId === deviceId).map((r) => r.askId));
    for (const id of ids) await this.cancel(id, deviceId);
  }

  // ---------- jobs ----------

  /** Runs a scheduled job in an ephemeral session when no ask is waiting. Null when skipped or failed. */
  runJob(kind: JobKind, prompt: string): Promise<Outcome | null> {
    const now = this.d.clock.now();
    if (this.blocked(now, kind === "review" ? "review" : "job")) return Promise.resolve(null);
    return new Promise((resolve) => {
      this.insert({ seq: ++this.seq, priority: 3, enqueuedAt: now, norm: "", requesters: [], job: { kind, prompt, resolve } });
      void this.pump();
    });
  }

  // ---------- lifecycle ----------

  async shutdown(): Promise<void> {
    this.stopped = true;
    for (const q of this.queue.splice(0)) {
      if (q.job) q.job.resolve(null);
      else this.d.hooks.failed(q.requesters, "agent_restarting");
    }
    if (this.running) {
      this.running.cancelled = true;
      await this.running.session.interrupt().catch(() => {});
    }
    // Wait (bounded) for the main session's event stream to end: the CLI may still flush its
    // transcript after close(), and the off switch must delete after that, not before (review B7).
    const pump = this.main?.pump;
    this.closeMain();
    if (pump) await withTimeout(pump.catch(() => {}), SHUTDOWN_WAIT_MS);
    await this.d.state.flush();
  }

  /** Clears the sticky agent_error and auth flags (after the owner fixed the setup). */
  async resetErrors(): Promise<void> {
    this.fatal = null;
    this.crashes = [];
    await this.d.state.update((s) => {
      s.authNeeded = false;
    });
    this.d.hooks.stateChanged();
  }

  /** Forces the next ask onto a fresh epoch (model change, manual reset). */
  async rotateEpoch(reason: string): Promise<void> {
    this.closeMain();
    await this.endEpoch(reason);
  }

  // ---------- internals ----------

  private blocked(now: number, what: "ask" | "job" | "review"): { code: FailCode; detail?: { until?: number; message?: string } } | null {
    const s = this.d.state.get();
    if (this.stopped) return { code: "agent_restarting" };
    if (this.fatal) return { code: "agent_error", detail: { message: this.fatal } };
    if (s.authNeeded) return { code: "auth_needed" };
    if (s.limitedUntil && s.limitedUntil > now) return { code: "usage_limited", detail: { until: s.limitedUntil } };
    if (s.budgetPausedUntil && s.budgetPausedUntil > now) return { code: "budget_paused", detail: { until: s.budgetPausedUntil } };
    const u = this.d.state.usageFor(dayKey(now, this.d.cfg.zone));
    if (what === "ask" && u.asks >= this.d.cfg.caps.asksPerDay) return { code: "budget_paused", detail: { until: this.nextLocalMidnight(now) } };
    if (what === "job" && u.jobs >= this.d.cfg.caps.jobsPerDay) return { code: "budget_paused", detail: { until: this.nextLocalMidnight(now) } };
    if (what === "review" && u.reviews >= this.d.cfg.caps.reviewsPerDay) return { code: "budget_paused", detail: { until: this.nextLocalMidnight(now) } };
    return null;
  }

  private nextLocalMidnight(now: number): number {
    return startOfLocalDay(startOfLocalDay(now, this.d.cfg.zone) + 36 * 3600_000, this.d.cfg.zone);
  }

  private insert(item: QueueItem): void {
    this.queue.push(item);
    this.queue.sort((a, b) => a.priority - b.priority || a.seq - b.seq);
  }

  /** 1 = running now or next; 2 = one run ahead of it; and so on. */
  private positionOf(item: QueueItem): { position: number; etaMs: number } {
    if (this.active === item) return { position: 1, etaMs: this.avgMs };
    const idx = this.queue.indexOf(item);
    const position = idx + 1 + (this.active ? 1 : 0);
    return { position, etaMs: position * this.avgMs };
  }

  private async pump(): Promise<void> {
    if (this.pumping) return;
    this.pumping = true;
    try {
      while (!this.stopped && !this.running && this.queue.length) {
        const item = this.queue.shift()!;
        const now = this.d.clock.now();
        const block = this.blocked(now, item.job ? (item.job.kind === "review" ? "review" : "job") : "ask");
        if (block) {
          if (item.job) item.job.resolve(null);
          else this.d.hooks.failed(item.requesters, block.code, block.detail);
          continue;
        }
        if (!item.job && !item.requesters.length) continue;
        this.active = item;
        try {
          if (!item.job && this.d.syncIdle) await withTimeout(this.d.syncIdle(), 20_000);
          if (!item.job && !item.requesters.length) continue; // cancelled while waiting for sync
          await this.execute(item);
        } finally {
          this.active = null;
        }
      }
    } finally {
      this.pumping = false;
      this.d.hooks.stateChanged();
    }
  }

  private async execute(item: QueueItem): Promise<void> {
    const now = this.d.clock.now();
    const turn = new TurnContext(item.job ? "job" : "ask", now, newUuid());
    let session: AgentSession;
    let isMain = false;
    try {
      if (item.job) {
        session = this.openJobSession();
      } else {
        session = await this.ensureMain();
        isMain = true;
      }
    } catch (e) {
      this.fail(item, e instanceof ToolsetError ? "agent_error" : "agent_restarting", { message: (e as Error).message });
      return;
    }
    const day = dayKey(now, this.d.cfg.zone);
    await this.d.state.update((s) => {
      const u = this.d.state.usageFor(day);
      if (item.job?.kind === "review") u.reviews++;
      else if (item.job) u.jobs++;
      else u.asks++;
      void s;
    });
    if (!item.job) await this.d.log.append({ ts: now, kind: "ask", device: item.requesters[0]?.from, text: item.req!.text, askId: item.req!.id });

    const facts = briefing(this.d.replica, now, this.d.cfg.zone);
    turn.recordGiven(BRIEFING_ID, facts);
    const memory = await this.d.notes.markdown();
    const { now: at, ...lasting } = facts;
    const cur = { briefing: JSON.stringify(lasting), memory };
    const seen = this.told.get(session);
    this.told.set(session, cur);
    const context = { briefing: seen?.briefing === cur.briefing ? null : JSON.stringify({ now: at, ...lasting }), memory: seen?.memory === memory ? null : memory };

    this.d.turns.current = turn;
    this.d.gate.ready = this.verified.has(session);
    const result = await new Promise<Extract<AgentEvent, { type: "result" }> | null>((resolve) => {
      let timer: unknown = null;
      let settled = false;
      const run: Run = {
        item, turn, uuid: turn.uuid, session, isMain, cancelled: false, failure: null, toolNames: new Map(),
        done: (e) => {
          if (settled) return;
          settled = true;
          if (timer !== null) this.d.clock.clearTimeout(timer);
          resolve(e);
        },
      };
      this.running = run;
      this.d.hooks.stateChanged();
      timer = this.d.clock.setTimeout(() => {
        if (this.running !== run) return;
        run.failure = run.failure ?? { code: "timeout" };
        void session.interrupt().catch(() => {});
        // If the runtime never answers the interrupt, give up on the session.
        setTimeout(() => {
          if (!settled) {
            if (isMain) this.closeMain();
            run.done(null);
          }
        }, 5000).unref?.();
      }, this.d.runTimeoutMs ?? 120_000);
      const message = item.job
        ? item.job.prompt
        : askMessage({ text: item.req!.text, mode: item.req!.mode, from: item.req!.from, lang: item.req!.lang, now, zone: this.d.cfg.zone, kind: item.req!.kind });
      if (!isMain) void this.consume(session, false);
      session.send({ uuid: turn.uuid, text: withContext(message, context) });
    });
    const run = this.running!;
    this.running = null;
    this.d.turns.current = null;
    this.d.gate.ready = false;
    if (!isMain) session.close();
    await this.finish(run, result);
    if (isMain) await this.maybeRotate();
  }

  private fail(item: QueueItem, code: FailCode, detail?: { until?: number; message?: string }): void {
    if (item.job) item.job.resolve(null);
    else this.d.hooks.failed(item.requesters, code, detail);
  }

  private async finish(run: Run, e: Extract<AgentEvent, { type: "result" }> | null): Promise<void> {
    if (run.retry && !run.cancelled) return this.insert(run.item);
    const now = this.d.clock.now();
    const durationMs = now - run.turn.startedAt;
    if (e) await this.recordUsage(run, e);
    let failure = run.failure;
    if (!failure && run.cancelled) failure = { code: "cancelled" };
    if (!failure && e?.isError) failure = await this.classifyError(e, run.isMain);
    if (!failure && !e) failure = { code: "agent_restarting" };
    if (!failure && !run.turn.answer) failure = { code: "no_answer" };
    const tools = run.turn.toolsUsed.slice(0, 20);
    if (failure) {
      if (failure.code === "usage_limited" || failure.code === "auth_needed" || failure.code === "budget_paused") await this.d.log.append({ ts: now, kind: "limit", code: failure.code, askId: run.item.req?.id });
      else if (failure.code !== "cancelled") await this.d.log.append({ ts: now, kind: "error", code: failure.code, askId: run.item.req?.id, tools });
      this.fail(run.item, failure.code, failure.detail);
      // A sticky block also fails everything still waiting.
      if (failure.code === "usage_limited" || failure.code === "auth_needed") {
        for (const q of this.queue.splice(0)) this.fail(q, failure.code, failure.detail);
      }
      return;
    }
    this.avgMs = Math.round(this.avgMs * 0.7 + durationMs * 0.3);
    const outcome: Outcome = { card: run.turn.answer!, proposals: [...run.turn.proposals.values()], durationMs, tools };
    await this.d.log.append({
      ts: now,
      kind: run.item.job ? "insight" : "answer",
      device: run.item.requesters[0]?.from,
      text: outcome.card.speech,
      tools,
      snapshotSeq: this.d.replica.syncState().haveSeq,
      tokens: e ? e.inputTokens + e.outputTokens : undefined,
      durationMs,
      askId: run.item.req?.id,
    });
    for (const p of outcome.proposals) await this.d.log.append({ ts: now, kind: "proposal", text: `${p.kind}: ${p.title}` });
    if (run.item.job) run.item.job.resolve(outcome);
    else if (run.item.requesters.length) this.d.hooks.answer(run.item.requesters, outcome);
  }

  private async classifyError(e: Extract<AgentEvent, { type: "result" }>, isMain: boolean): Promise<{ code: FailCode; detail?: { until?: number; message?: string } }> {
    const texts = [e.text, ...e.errors];
    if (texts.some(isUsageLimitText)) {
      const until = await this.d.state.markLimited(this.d.clock.now());
      return { code: "usage_limited", detail: { until } };
    }
    if (texts.some(isAuthText)) {
      await this.d.state.markAuthNeeded();
      return { code: "auth_needed" };
    }
    if (e.subtype === "error_max_budget_usd") {
      // A job session hit its own small cap: that job fails, the assistant carries on.
      if (!isMain) return { code: "budget_paused" };
      const until = this.nextLocalMidnight(this.d.clock.now());
      void this.d.state.update((s) => {
        s.budgetPausedUntil = until;
        // The SDK enforced the epoch's remaining budget: the epoch is spent, so it rotates.
        s.epoch.costUsd = Math.max(s.epoch.costUsd, this.d.cfg.caps.maxBudgetUsdPerEpoch);
      });
      return { code: "budget_paused", detail: { until } };
    }
    if (e.subtype === "error_max_turns") return { code: "too_many_steps" };
    return { code: "agent_restarting", detail: { message: cleanLine(e.errors[0] ?? e.text, 120) } };
  }

  private async recordUsage(run: Run, e: Extract<AgentEvent, { type: "result" }>): Promise<void> {
    const day = dayKey(this.d.clock.now(), this.d.cfg.zone);
    await this.d.state.update((s) => {
      const u = this.d.state.usageFor(day);
      u.inputTokens += e.inputTokens;
      u.outputTokens += e.outputTokens;
      if (run.isMain) {
        const seen = this.sessionCost.get(run.session) ?? 0;
        const delta = Math.max(0, e.costUsd - seen);
        this.sessionCost.set(run.session, Math.max(seen, e.costUsd));
        u.costUsd += delta;
        s.epoch.costUsd += delta;
        s.epoch.lastContextTokens = e.contextTokens;
        if (e.sessionId) s.epoch.sessionId = e.sessionId;
      } else {
        u.costUsd += e.costUsd;
      }
      // The epoch's budget is spent: pause until local midnight; maybeRotate then ends the epoch,
      // so the next day starts a fresh, seeded session with a full budget (review B4).
      if (run.isMain && this.budgetSpent(s.epoch.costUsd)) s.budgetPausedUntil = this.nextLocalMidnight(this.d.clock.now());
    });
  }

  private budgetSpent(epochCostUsd: number): boolean {
    return epochCostUsd >= this.d.cfg.caps.maxBudgetUsdPerEpoch - 1e-9;
  }

  // ---------- event pump ----------

  private async consume(session: AgentSession, isMain: boolean): Promise<void> {
    for await (const ev of session.events()) {
      const run = this.running && this.running.session === session ? this.running : null;
      switch (ev.type) {
        case "init":
          try {
            assertToolset(ev.tools, this.d.gate.allowed, this.required);
            this.verified.add(session);
            this.resuming.delete(session);
            if (run) this.d.gate.ready = true;
            if (isMain && this.main?.session === session) this.main.asserted = true;
          } catch (err) {
            this.d.gate.ready = false;
            this.verified.delete(session);
            this.fatal = (err as Error).message;
            if (run) run.failure = { code: "agent_error", detail: { message: this.fatal } };
            if (isMain) this.closeMain();
            else session.close();
            run?.done(null);
            await this.d.log.append({ ts: this.d.clock.now(), kind: "error", code: "toolset", text: this.fatal });
            this.d.hooks.stateChanged();
            return;
          }
          if (isMain) await this.d.state.update((s) => void (s.epoch.sessionId = ev.sessionId));
          break;
        case "tool_use":
          if (run) {
            run.toolNames.set(ev.id, ev.name);
            run.turn.toolsUsed.push({ name: ev.name.replace(/^mcp__ledger__/, ""), args: argSummary(ev.input) });
            const stage = ev.name === "WebSearch" || ev.name === "WebFetch" ? "searching" : ev.name === mcpName("plan_what_if") ? "checking plan" : "thinking";
            if (!run.item.job && run.item.requesters.length) this.d.hooks.progress(run.item.requesters, stage);
            // Backstop for a model that keeps calling denied tools: the gate already refuses past the cap.
            if (run.turn.toolsUsed.length > this.d.cfg.caps.maxTurnsPerAsk * 2 + 4 && !run.failure) {
              run.failure = { code: "too_many_steps" };
              void session.interrupt().catch(() => {});
            }
          }
          break;
        case "tool_result":
          if (run && run.toolNames.get(ev.toolUseId) === "WebSearch") this.d.hooks.webHealth?.(!ev.isError);
          break;
        case "rate_limit":
          if (ev.status === "rejected") {
            const until = await this.d.state.markLimited(this.d.clock.now(), ev.resetsAt, ev.rateLimitType);
            if (run && !run.failure) run.failure = { code: "usage_limited", detail: { until } };
            this.d.hooks.stateChanged();
          }
          break;
        case "api_error":
          if (ev.error === "authentication_failed" || ev.error === "oauth_org_not_allowed") {
            await this.d.state.markAuthNeeded();
            if (run && !run.failure) run.failure = { code: "auth_needed" };
            this.d.hooks.stateChanged();
          } else if (ev.error === "rate_limit" || ev.error === "billing_error") {
            const until = await this.d.state.markLimited(this.d.clock.now(), undefined, ev.error);
            if (run && !run.failure) run.failure = { code: "usage_limited", detail: { until } };
          }
          break;
        case "compact":
          if (isMain) await this.d.state.update((s) => void (s.epoch.compacted = true));
          break;
        case "result":
          // An error before the session ever came up: the earlier conversation could not be opened.
          if (isMain && ev.isError && this.resuming.has(session) && !this.isAccountProblem(ev)) {
            this.resuming.delete(session);
            await this.replaceLostConversation(run);
            this.closeMain();
            run?.done(null);
            return;
          }
          if (run && (ev.uuids.length === 0 || ev.uuids.includes(run.uuid))) run.done(ev);
          break;
        case "closed":
          if (isMain && this.main?.session === session) {
            this.main = null;
            if (ev.error && this.resuming.has(session)) await this.replaceLostConversation(run);
            if (ev.error) this.noteCrash(ev.error);
          }
          if (run) {
            if (!run.failure && ev.error && isUsageLimitText(ev.error)) run.failure = { code: "usage_limited", detail: { until: await this.d.state.markLimited(this.d.clock.now()) } };
            run.done(null);
          }
          return;
        default:
          break;
      }
    }
  }

  /**
   * The old conversation can't be opened any more: start a new one (it is told the memory and the recent
   * log) and ask the same question there, instead of failing every question from now on.
   */
  private async replaceLostConversation(run: Run | null): Promise<void> {
    await this.d.state.update((s) => void (s.epoch.sessionId = null));
    if (run && !run.item.retried) run.retry = run.item.retried = true;
  }

  private isAccountProblem(e: Extract<AgentEvent, { type: "result" }>): boolean {
    return [e.text, ...e.errors].some((t) => isUsageLimitText(t) || isAuthText(t));
  }

  private noteCrash(error: string): void {
    const now = this.d.clock.now();
    this.crashes = [...this.crashes.filter((t) => now - t < CRASH_WINDOW_MS), now];
    void this.d.log.append({ ts: now, kind: "error", code: "session_closed", text: cleanLine(error, 200) });
    if (this.crashes.length >= CRASH_LIMIT) this.fatal = `assistant crashed ${CRASH_LIMIT} times in 10 minutes`;
  }

  // ---------- sessions & epochs ----------

  private baseSpec(kind: "main" | "job"): Omit<SessionSpec, "systemPrompt" | "persist" | "model" | "effort"> {
    return {
      kind,
      tools: this.d.tools,
      gate: this.d.gate,
      builtinTools: [...BUILTIN_ALLOWED],
      maxTurns: this.d.cfg.caps.maxTurnsPerAsk + 2,
    };
  }

  private openJobSession(): AgentSession {
    const session = this.d.runtime.open({
      ...this.baseSpec("job"),
      systemPrompt: JOB_RULES,
      persist: false,
      model: this.d.cfg.jobModel ?? this.d.cfg.model,
      effort: this.d.cfg.jobEffort,
      maxBudgetUsd: Math.max(0.05, this.d.cfg.caps.maxBudgetUsdPerEpoch / 20),
    });
    return session;
  }

  private needsRotation(now: number): string | null {
    const ep = this.d.state.get().epoch;
    if (!ep.sessionId && ep.epoch === 0) return "first";
    if (ep.startedAt && now - ep.startedAt >= this.d.cfg.epochMaxAgeMs) return "age";
    if (ep.lastContextTokens >= this.d.cfg.epochContextTokens) return "context";
    if (ep.compacted) return "compacted";
    if (ep.model && ep.model !== this.d.cfg.model) return "model";
    // An update changed how the assistant works: a conversation started under the old rules would keep them.
    if (ep.sessionId && ep.systemPrompt && !ep.systemPrompt.startsWith(RULES)) return "rules";
    if (ep.sessionId && this.budgetSpent(ep.costUsd)) return "budget";
    return null;
  }

  private async maybeRotate(): Promise<void> {
    const why = this.needsRotation(this.d.clock.now());
    if (why && why !== "first") {
      this.closeMain();
      await this.endEpoch(why);
    }
  }

  /** Closes the current epoch; the next ask starts a new, seeded one. */
  private async endEpoch(reason: string): Promise<void> {
    const now = this.d.clock.now();
    await this.d.state.update((s) => {
      if (s.epoch.sessionId) s.epoch.previous.push({ sessionId: s.epoch.sessionId, endedAt: now });
      s.epoch.previous = s.epoch.previous.filter((p) => now - p.endedAt < this.d.cfg.oldEpochRetentionMs);
      s.epoch.sessionId = null;
      s.epoch.systemPrompt = null;
      s.epoch.startedAt = 0;
      s.epoch.lastContextTokens = 0;
      s.epoch.costUsd = 0;
      s.epoch.compacted = false;
    });
    await this.d.log.append({ ts: now, kind: "epoch", code: reason, text: `epoch ${this.d.state.get().epoch.epoch} ended` });
    this.d.hooks.stateChanged();
  }

  private async ensureMain(): Promise<AgentSession> {
    if (this.main) {
      const why = this.needsRotation(this.d.clock.now());
      if (!why || why === "first") return this.main.session;
      this.closeMain();
      await this.endEpoch(why);
    }
    this.starting = true;
    this.d.hooks.stateChanged();
    try {
      const now = this.d.clock.now();
      const why = this.needsRotation(now);
      if (why && why !== "first") await this.endEpoch(why);
      const st = this.d.state.get();
      let resume: string | undefined = st.epoch.sessionId ?? undefined;
      let systemPrompt = st.epoch.systemPrompt;
      if (!resume || !systemPrompt) {
        resume = undefined;
        const log = await this.d.log.recent(40);
        const epoch = st.epoch.epoch + 1;
        systemPrompt = epochSystemPrompt({ log, zone: this.d.cfg.zone, epoch });
        await this.d.state.update((s) => {
          s.epoch.epoch = epoch;
          s.epoch.startedAt = now;
          s.epoch.systemPrompt = systemPrompt;
          s.epoch.model = this.d.cfg.model;
          s.epoch.sessionId = null;
          s.epoch.costUsd = 0;
          s.epoch.lastContextTokens = 0;
          s.epoch.compacted = false;
        });
        await this.d.log.append({ ts: now, kind: "epoch", code: "start", text: `epoch ${epoch} started` });
      }
      // A resumed session's SDK cost counter starts at 0, so it may spend only what the epoch has
      // left, not the whole cap again (review B3).
      const left = this.d.cfg.caps.maxBudgetUsdPerEpoch - this.d.state.get().epoch.costUsd;
      const session = this.d.runtime.open({
        ...this.baseSpec("main"),
        systemPrompt,
        resume,
        persist: true,
        model: this.d.cfg.model,
        effort: this.d.cfg.askEffort,
        maxBudgetUsd: Math.max(0.01, Math.round(left * 1e4) / 1e4),
      });
      if (resume) this.resuming.add(session);
      this.sessionCost.set(session, 0);
      const holder = { session, asserted: false, pump: Promise.resolve() };
      this.main = holder;
      holder.pump = this.consume(session, true);
      return session;
    } finally {
      this.starting = false;
      this.d.hooks.stateChanged();
    }
  }

  private closeMain(): void {
    const m = this.main;
    this.main = null;
    if (m) {
      m.session.close();
      void this.d.clearLocalTranscripts?.().catch(() => {});
    }
  }
}

function argSummary(input: unknown): string {
  if (!input || typeof input !== "object") return "";
  const o = input as Record<string, unknown>;
  const pick = ["query", "url", "period", "groupBy", "amountPaise", "kind", "category"].filter((k) => k in o).map((k) => `${k}=${typeof o[k] === "object" ? "custom" : String(o[k])}`);
  return cleanLine(pick.join(" "), 80);
}

/** How long shutdown waits for the assistant's session to end before going on. */
const SHUTDOWN_WAIT_MS = 5_000;

async function withTimeout(p: Promise<void>, ms: number): Promise<void> {
  let t: NodeJS.Timeout | undefined;
  await Promise.race([p, new Promise<void>((r) => (t = setTimeout(r, ms)))]);
  if (t) clearTimeout(t);
}
