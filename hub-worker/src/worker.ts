/**
 * The Ledgerline worker: the hub-facing glue (hub-architecture.md §3.2, §4, §5, §9, §10).
 *
 * Registers with the hub, receives scope-checked device messages, and runs:
 *   replica sync (ledger.sync.*), asks (ledger.ask*), what-if RPC to the phone (plan.whatIf.*),
 *   insights (insights.*), the agent log and notes, agent.state, and the off switch (ledger.forget).
 * Scopes and the LAN-only policy are checked again here (defence in depth: the hub checks first).
 */
import { existsSync } from "node:fs";
import { mkdir, rm, writeFile } from "node:fs/promises";
import { dirname, join } from "node:path";
import type { WorkerConfig, Paths } from "./config.js";
import { paths as pathsFor } from "./config.js";
import { systemClock, type Clock } from "./util/clock.js";
import { newId } from "./util/ids.js";
import type { Transport } from "./ipc/transport.js";
import { RpcPeer, AppError } from "./ipc/jsonrpc.js";
import {
  APP, AppConnectedSchema, CaptureReadMsg, AskCancelMsg, AskMsg, DeviceInfoSchema, ForgetMsg, InsightsAckMsg, InsightsListMsg, LogPageMsg,
  NotesClearMsg, NotesGetMsg, OpsMsg, REGISTER, SyncBeginMsg, SyncEndMsg, WhatIfResultMsg, scopeFor,
  type DeviceInfo, type RegisterResult, type Route,
} from "./ipc/protocol.js";
import { DEK_ITEM, TOKEN_ITEM, loadOrCreateDek, type SecretProvider } from "./crypto/keys.js";
import { Replica, SyncError } from "./replica/replica.js";
import { REPLICA_SCHEMA, WhatIfSchema, type WhatIf } from "./replica/schema.js";
import { AgentLog } from "./store/agentLog.js";
import { Notes } from "./store/notes.js";
import { EncryptedFileStore } from "./store/sessionStore.js";
import { WorkerStateStore } from "./store/workerState.js";
import { ensureDir, wipeDir } from "./store/fsutil.js";
import type { AgentRuntime } from "./agent/runtime.js";
import { TurnRef } from "./agent/turn.js";
import { buildTools, TOOL_NAMES } from "./agent/tools.js";
import { ToolGateImpl } from "./agent/gate.js";
import { Supervisor, type FailCode, type Outcome, type Requester } from "./agent/supervisor.js";
import { PaymentReader } from "./capture/reader.js";
import { InsightStore, type InsightCard } from "./insights/store.js";
import { Scheduler } from "./insights/scheduler.js";
import { Reviewer } from "./insights/reviewer.js";
import type { JobKind } from "./agent/prompt.js";
import { deriveState, type AgentStateMsg } from "./state.js";

export interface RuntimeContext {
  token: string;
  paths: Paths;
  sessionStore: EncryptedFileStore;
}

export interface WorkerDeps {
  cfg: WorkerConfig;
  transport: Transport;
  secrets: SecretProvider;
  runtimeFactory: (ctx: RuntimeContext) => AgentRuntime;
  clock?: Clock;
  /** Start the scheduler's timers (false in tests, which call tick() directly). */
  schedule?: boolean;
  /** Per-run wall-clock limit for the supervisor. */
  runTimeoutMs?: number;
  /** false for the local CLI (status, wipe): no hub to register with. */
  register?: boolean;
  /** Called after app.shutdown was answered (main exits the process). */
  onShutdown?: () => void;
}

interface Opened {
  dek: Buffer;
  replica: Replica;
  log: AgentLog;
  notes: Notes;
  insights: InsightStore;
  state: WorkerStateStore;
  sessions: EncryptedFileStore;
  turns: TurnRef;
  gate: ToolGateImpl;
  supervisor: Supervisor;
  reader: PaymentReader;
  scheduler: Scheduler;
  reviewer: Reviewer;
  token: string | null;
}

export interface WipeReceipt {
  files: number;
  bytes: number;
  keychainItems: number;
  at: number;
}

export class LedgerlineWorker {
  readonly rpc: RpcPeer;
  readonly paths: Paths;
  private clock: Clock;
  private o: Opened | null = null;
  private off = false;
  /** Connected devices by deviceId (latest connection) and by connection id. */
  private devices = new Map<string, DeviceInfo>();
  private conns = new Map<string, DeviceInfo>();
  private ready: Promise<void> = Promise.resolve();
  private sendFailures = 0;
  private whatIfs = new Map<string, (r: WhatIf | null) => void>();
  private syncWaiters: Array<() => void> = [];
  private syncOwner: { deviceId: string; since: number } | null = null;
  private webDegraded = false;
  private lastState = "";
  private stateQueued = false;
  private maintenanceTimer: NodeJS.Timeout | null = null;
  registered: RegisterResult | null = null;
  /** Set when the hub refused hub.register (wrong id or definition): main exits non-zero. */
  registerRefused: string | null = null;

  constructor(private d: WorkerDeps) {
    this.clock = d.clock ?? systemClock;
    this.paths = pathsFor(d.cfg);
    this.rpc = new RpcPeer(d.transport);
    // Hub → worker (Wristline hub/worker-interface): device lifecycle and messages.
    this.rpc.onNotify("app.connected", (p) => this.onConnected(p));
    this.rpc.onNotify("app.disconnected", (p) => this.onDisconnected(p));
    this.rpc.onNotify("app.message", (p) => this.onAppMessage(p));
    this.rpc.onNotify("app.devicePaired", () => undefined);
    this.rpc.onNotify("app.deviceRemoved", (p) => this.onOffline(p?.deviceId));
    this.rpc.handle("app.health", () => ({ ok: true, state: this.stateMsg(null).state }));
    this.rpc.handle("app.shutdown", async () => {
      await this.stop();
      if (d.onShutdown) setTimeout(d.onShutdown, 20);
      return { ok: true };
    });
    // Worker-local admin (the `ledgerline-worker` CLI, or a hub that forwards these).
    this.rpc.handle("admin.status", () => this.status());
    this.rpc.handle("admin.wipe", () => this.wipe("admin"));
    this.rpc.handle("admin.reload", () => this.reload());
  }

  // ---------- lifecycle ----------

  /**
   * Registers first (the hub kills a worker that hasn't registered within 10 s, and the first
   * Keychain read can wait on a macOS prompt), then opens the encrypted stores. Device messages
   * that arrive meanwhile wait for the stores.
   */
  async start(): Promise<RegisterResult | null> {
    this.off = existsSync(this.d.cfg.offMarker);
    const registering = this.d.register === false ? Promise.resolve(null) : this.rpc.request<RegisterResult>("hub.register", REGISTER, 10_000).then(
      (r) => (this.registered = r ?? {}),
      (e) => {
        const code = (e as { rpc?: { code?: number } }).rpc?.code;
        if (code === -32602 || code === -32600) this.registerRefused = (e as Error).message;
        process.stderr.write(`ledgerline-worker: hub.register failed: ${(e as Error).message}\n`);
        return null;
      },
    );
    this.ready = this.off ? Promise.resolve() : this.open();
    await Promise.all([registering, this.ready]);
    this.emitState(true);
    return this.registered;
  }

  async stop(): Promise<void> {
    if (this.maintenanceTimer) clearInterval(this.maintenanceTimer);
    this.maintenanceTimer = null;
    await this.close();
  }

  private async open(): Promise<void> {
    const p = this.paths;
    for (const dir of [p.home, p.claudeConfig, p.work, p.sessions, p.log]) await ensureDir(dir);
    const dek = await loadOrCreateDek(this.d.secrets);
    const replica = new Replica(p.replicaDb, dek, this.d.cfg.zone);
    const log = new AgentLog(p.log, dek, this.d.cfg.zone, this.d.cfg.logRetentionMonths);
    const notes = new Notes(p.notes, dek);
    const insights = new InsightStore(p.insights, dek);
    const state = new WorkerStateStore(p.state, dek);
    await state.load();
    const sessions = new EncryptedFileStore(p.sessions, dek);
    const token = await this.d.secrets.get(TOKEN_ITEM);
    await state.useToken(token);
    const turns = new TurnRef();
    const tools = buildTools({
      replica, notes, log, turns, clock: this.clock, zone: this.d.cfg.zone,
      whatIf: (amount, byDate) => this.whatIf(amount, byDate),
      categorise: async (items) => {
        await state.update((s) => items.forEach((i) => void (s.assigned[i.id] = i.category)));
        for (const dev of this.devices.values()) this.sendCategories(dev);
      },
    });
    const gate = new ToolGateImpl(turns, [...TOOL_NAMES], { webSearchesPerTurn: this.d.cfg.caps.webSearchesPerAsk, maxToolRounds: this.d.cfg.caps.maxTurnsPerAsk });
    const runtime = this.d.runtimeFactory({ token: token ?? "", paths: p, sessionStore: sessions });
    const supervisor = new Supervisor({
      cfg: this.d.cfg, runtime, tools, gate, turns, clock: this.clock, state, log, notes, replica,
      runTimeoutMs: this.d.runTimeoutMs,
      syncIdle: () => this.syncIdle(),
      clearLocalTranscripts: () => rm(join(p.claudeConfig, "projects"), { recursive: true, force: true }),
      hooks: {
        progress: (rs, stage) => this.toRequesters(rs, (r) => ({ t: "ledger.answer.progress", id: r.askId, stage })),
        answer: (rs, o) => this.deliverAnswer(rs, o),
        failed: (rs, code, detail) => this.failAsk(rs, code, detail),
        stateChanged: () => this.emitState(),
        webHealth: (ok) => {
          if (this.webDegraded === !ok) return;
          this.webDegraded = !ok;
          this.emitState();
        },
      },
    });
    const reader = new PaymentReader({
      cfg: this.d.cfg, runtime, clock: this.clock, state, runTimeoutMs: this.d.runTimeoutMs,
      hooks: {
        result: (r, items) => this.send(r.deviceId, { t: "capture.read.result", id: r.id, items }),
        failed: (r, code, until) => this.send(r.deviceId, { t: "capture.read.failed", id: r.id, code, until: until ?? null }),
        stateChanged: () => this.emitState(),
      },
    });
    const runJob = (k: JobKind, prompt: string) => (this.o?.token ? supervisor.runJob(k, prompt) : Promise.resolve(null));
    const enabled = () => !this.off && !!this.o?.token;
    const reviewer = new Reviewer({ clock: this.clock, zone: this.d.cfg.zone, replica, state, insights, runJob, publish: (card) => this.publish(card), enabled,
      onError: (e) => void log.append({ ts: this.clock.now(), kind: "error", code: "review", text: e instanceof Error ? e.message : "review failed" }) });
    const scheduler = new Scheduler({
      clock: this.clock, zone: this.d.cfg.zone, state, insights, log,
      runJob,
      publish: (card) => this.publish(card),
      seq: () => replica.syncState().haveSeq,
      enabled,
      hasPayments: () => replica.allTransactions().length > 0,
      review: () => void reviewer.kick(),
    });
    this.o = { dek, replica, log, notes, insights, state, sessions, turns, gate, supervisor, reader, scheduler, reviewer, token };
    await this.maintenance();
    if (this.d.schedule) {
      scheduler.start();
      void scheduler.tick(); // catch up anything missed while the Mac slept or the worker was off
      this.maintenanceTimer = setInterval(() => void this.maintenance(), 6 * 3600_000);
      this.maintenanceTimer.unref?.();
    }
  }

  private async close(): Promise<void> {
    const o = this.o;
    if (!o) return;
    this.o = null;
    o.scheduler.stop();
    o.reviewer.stop();
    await Promise.all([o.supervisor.shutdown(), o.reader.shutdown()]);
    await o.insights.flush();
    await o.state.flush();
    o.replica.close();
    for (const [, r] of this.whatIfs) r(null);
    this.whatIfs.clear();
  }

  /** Re-reads the token and clears sticky errors (after `ledgerline-worker set-token`). */
  async reload(): Promise<{ ok: boolean; tokenPresent: boolean }> {
    if (this.off) return { ok: false, tokenPresent: false };
    await this.close();
    await this.open();
    await this.o!.supervisor.resetErrors();
    this.emitState(true);
    return { ok: true, tokenPresent: !!this.o!.token };
  }

  /** Retention (§6.5, §6.6, Q9): log months, old epoch transcripts, local plaintext copies. */
  async maintenance(): Promise<void> {
    const o = this.o;
    if (!o) return;
    const now = this.clock.now();
    try {
      await o.log.enforceRetention(now);
      const keep = new Set<string>(o.state.get().epoch.sessionId ? [o.state.get().epoch.sessionId!] : []);
      for (const pk of await o.sessions.projects()) await o.sessions.sweep(pk, now - this.d.cfg.oldEpochRetentionMs, keep);
    } catch (e) {
      this.hubLog("warn", `maintenance: ${(e as Error).message}`);
    }
  }

  // ---------- hub → worker ----------

  private onConnected(raw: unknown): void {
    const p = AppConnectedSchema.safeParse(raw);
    if (!p.success) return;
    const c = p.data;
    const dev: DeviceInfo = { id: c.deviceId, app: APP, scopes: c.scopes, route: c.route, conn: c.conn, name: c.deviceName ?? undefined };
    this.conns.set(c.conn, dev);
    this.devices.set(dev.id, dev);
    void this.ready.then(() => this.greet(dev));
  }

  private onDisconnected(raw: unknown): void {
    const p = raw as { conn?: unknown; deviceId?: unknown } | null;
    if (typeof p?.conn === "string") this.conns.delete(p.conn);
    const id = typeof p?.deviceId === "string" ? p.deviceId : null;
    if (!id) return;
    const other = [...this.conns.values()].find((d) => d.id === id);
    if (other) this.devices.set(id, other);
    else this.onOffline(id);
  }

  private onAppMessage(raw: unknown): void {
    const p = raw as { conn?: unknown; deviceId?: unknown; message?: unknown } | null;
    const dev = typeof p?.conn === "string" ? this.conns.get(p.conn) : undefined;
    if (!dev || dev.id !== p?.deviceId) return; // unknown connection: nothing to answer to
    void this.onDeliver({ device: dev, msg: p.message });
  }

  /** First messages a connection gets: agent.state, the replica position, pending insights. */
  private greet(dev: DeviceInfo): void {
    if (!this.allowedRoute(dev)) {
      this.send(dev.id, { t: "error", code: "policy_lan_only", message: "Ledgerline AI works on home Wi-Fi only." });
      return;
    }
    this.send(dev.id, this.stateMsg(dev.route));
    if (this.o && dev.scopes.includes("ledger.sync")) this.send(dev.id, { t: "ledger.sync.state", haveSeq: this.o.replica.syncState().haveSeq, schema: REPLICA_SCHEMA });
    this.sendCategories(dev);
    void this.flushInsights(dev);
  }

  private onOffline(deviceId: unknown): void {
    if (typeof deviceId !== "string") return;
    this.devices.delete(deviceId);
    void this.o?.supervisor.cancelDevice(deviceId);
    if (this.syncOwner?.deviceId === deviceId) this.releaseSync();
  }

  /** LAN always; the relay only when the owner opted in (`wristline apps relay ledgerline on`, reported in hub.register). */
  private allowedRoute(dev: DeviceInfo): boolean {
    return dev.route === "lan" || this.registered?.relay === true || this.d.cfg.allowRelay;
  }

  async onDeliver(p: unknown): Promise<void> {
    await this.ready;
    const params = p as { device?: unknown; msg?: unknown } | null;
    const dp = DeviceInfoSchema.safeParse(params?.device);
    if (!dp.success || dp.data.app !== APP) return; // not ours: the hub routed wrongly; drop silently
    const dev = dp.data;
    if (!this.devices.has(dev.id)) this.devices.set(dev.id, dev);
    const msg = params?.msg as { t?: unknown; id?: unknown } | null;
    const t = typeof msg?.t === "string" ? msg.t : "";
    const replyId = typeof msg?.id === "string" ? msg.id : undefined;
    const scope = scopeFor(t);
    if (!scope) return this.send(dev.id, { t: "error", code: "unsupported", type: t.slice(0, 40), id: replyId });
    if (!dev.scopes.includes(scope)) return this.send(dev.id, { t: "error", code: "forbidden", type: t, id: replyId });
    if (!this.allowedRoute(dev)) {
      if (t === "ledger.ask") return this.send(dev.id, { t: "ledger.ask.failed", id: replyId, code: "policy_lan_only" });
      if (t === "capture.read") return this.send(dev.id, { t: "capture.read.failed", id: replyId, code: "policy_lan_only", until: null });
      return this.send(dev.id, { t: "error", code: "policy_lan_only", type: t, id: replyId });
    }
    try {
      await this.dispatch(dev, t, msg);
    } catch (e) {
      if (e instanceof AppError) return this.send(dev.id, { t: "error", code: e.code, type: t, id: replyId, ...(e.extra ?? {}) });
      this.hubLog("error", `${t}: ${(e as Error).message}`);
      this.send(dev.id, { t: "error", code: "internal", type: t, id: replyId });
    }
  }

  private parse<T>(schema: { safeParse(v: unknown): { success: true; data: T } | { success: false } }, msg: unknown): T {
    const r = schema.safeParse(msg);
    if (!r.success) throw new AppError("bad_message");
    return r.data;
  }

  private async dispatch(dev: DeviceInfo, t: string, msg: unknown): Promise<void> {
    if (this.off) {
      const begin = t === "ledger.sync.begin" ? SyncBeginMsg.safeParse(msg) : null;
      if (begin?.success && begin.data.enable) return this.reenable(dev, begin.data);
      if (t === "ledger.ask") return this.send(dev.id, { t: "ledger.ask.failed", id: (msg as { id?: string }).id, code: "off" });
      if (t === "capture.read") return this.send(dev.id, { t: "capture.read.failed", id: (msg as { id?: string }).id, code: "off", until: null });
      if (t === "ledger.forget") return this.send(dev.id, { t: "ledger.forgotten", id: (msg as { id?: string }).id, files: 0, bytes: 0, keychainItems: 0, at: this.clock.now(), alreadyOff: true });
      throw new AppError("off", "Mac AI is off");
    }
    const o = this.o!;
    switch (t) {
      case "ledger.sync.begin": {
        const m = this.parse(SyncBeginMsg, msg);
        try {
          const st = o.replica.begin(m.schema, m.fromSeq, !!m.snapshot);
          this.syncOwner = { deviceId: dev.id, since: this.clock.now() };
          this.send(dev.id, { t: "ledger.sync.state", id: m.id, haveSeq: st.haveSeq, schema: REPLICA_SCHEMA, ok: true });
          this.emitState();
        } catch (e) {
          if (e instanceof SyncError) return this.send(dev.id, { t: "ledger.sync.state", id: m.id, haveSeq: e.haveSeq, schema: REPLICA_SCHEMA, ok: false, error: e.code });
          throw e;
        }
        return;
      }
      case "ledger.ops": {
        const m = this.parse(OpsMsg, msg);
        try {
          const r = o.replica.apply(m.ops);
          this.send(dev.id, { t: "ledger.sync.state", haveSeq: r.haveSeq, applied: r.applied, skipped: r.skipped, rejected: r.rejected.slice(0, 20), forbiddenDropped: r.forbiddenDropped, ok: true });
        } catch (e) {
          if (e instanceof SyncError) return this.send(dev.id, { t: "ledger.sync.state", haveSeq: e.haveSeq, ok: false, error: e.code });
          throw e;
        }
        return;
      }
      case "ledger.sync.end": {
        const m = this.parse(SyncEndMsg, msg);
        try {
          const r = o.replica.end(m.seq, m.plan, this.clock.now(), this.d.cfg.replicaDetailMonths);
          this.send(dev.id, { t: "ledger.sync.state", haveSeq: r.haveSeq, planAccepted: r.planAccepted, pruned: r.pruned, ok: true, done: true });
        } catch (e) {
          if (e instanceof SyncError) return this.send(dev.id, { t: "ledger.sync.state", haveSeq: e.haveSeq, ok: false, error: e.code });
          throw e;
        } finally {
          this.releaseSync();
        }
        await this.settleCategories();
        this.sendCategories(dev);
        if (m.anomalies?.length) void o.scheduler.onAnomalies(m.anomalies);
        if (this.d.schedule) void o.reviewer.kick();
        return;
      }
      case "ledger.ask": {
        const m = this.parse(AskMsg, msg);
        return this.ask(dev, { ...m, mode: m.mode ?? "text", from: m.from ?? "phone" });
      }
      case "ledger.ask.cancel": {
        const m = this.parse(AskCancelMsg, msg);
        await o.supervisor.cancel(m.id, dev.id);
        return;
      }
      case "capture.read": {
        const m = this.parse(CaptureReadMsg, msg);
        if (!o.token) return this.send(dev.id, { t: "capture.read.failed", id: m.id, code: "auth_needed", until: null });
        o.reader.enqueue({ id: m.id, deviceId: dev.id, kind: m.kind, app: m.app, text: m.text, seenAt: m.seenAt });
        return;
      }
      case "plan.whatIf.result": {
        const m = this.parse(WhatIfResultMsg, msg);
        const r = this.whatIfs.get(m.id);
        if (!r) return;
        this.whatIfs.delete(m.id);
        const parsed = m.error ? null : WhatIfSchema.safeParse(m.result);
        r(parsed && parsed.success ? parsed.data : null);
        return;
      }
      case "insights.list": {
        const m = this.parse(InsightsListMsg, msg);
        const cards = await o.insights.list(m.limit ?? 20, this.clock.now());
        this.send(dev.id, { t: "insights.list.result", id: m.id, cards });
        return;
      }
      case "insights.ack": {
        const m = this.parse(InsightsAckMsg, msg);
        const r = await o.insights.ack(m.ids, m.action ?? "seen");
        for (const p of r.accepted) await o.log.append({ ts: this.clock.now(), kind: "proposal", code: "accepted", text: `${p.kind}: ${p.title}` });
        return;
      }
      case "agent.log.page": {
        const m = this.parse(LogPageMsg, msg);
        const page = await o.log.page(m.limit ?? 30, m.before);
        this.send(dev.id, { t: "agent.log", id: m.id, entries: page.entries, next: page.next });
        return;
      }
      case "ledger.notes.get": {
        const m = this.parse(NotesGetMsg, msg);
        this.send(dev.id, { t: "ledger.notes", id: m.id, notes: await o.notes.list() });
        return;
      }
      case "ledger.notes.clear": {
        const m = this.parse(NotesClearMsg, msg);
        const n = await o.notes.clear();
        await o.log.append({ ts: this.clock.now(), kind: "notes", code: "cleared", text: `${n} notes cleared by the owner` });
        this.send(dev.id, { t: "ledger.notes", id: m.id, notes: [], cleared: n });
        return;
      }
      case "ledger.forget": {
        const m = this.parse(ForgetMsg, msg);
        const receipt = await this.wipe(`device ${dev.id}`);
        this.send(dev.id, { t: "ledger.forgotten", id: m.id, ...receipt });
        return;
      }
      default:
        throw new AppError("unsupported");
    }
  }

  private ask(dev: DeviceInfo, a: { id: string; text: string; mode: "voice" | "text"; from: "phone" | "watch"; lang?: string; askedAt?: number; kind?: "ask" | "whatif" }): void {
    const o = this.o!;
    if (!o.token) return this.send(dev.id, { t: "ledger.ask.failed", id: a.id, code: "auth_needed" });
    const pos = o.supervisor.enqueue({ ...a, deviceId: dev.id });
    if (pos) this.send(dev.id, { t: "ledger.ask.queued", id: a.id, position: pos.position, etaMs: pos.etaMs });
  }

  // ---------- worker → devices ----------

  /** hub.send to every connection of the device. The hub checks the type against the device's scopes. */
  private send(deviceId: string, msg: object): void {
    this.rpc.request("hub.send", { deviceId, message: msg }).catch(() => {
      this.sendFailures++;
    });
  }

  private toRequesters(rs: Requester[], mk: (r: Requester) => Record<string, unknown>): void {
    for (const r of rs) this.send(r.deviceId, mk(r));
  }

  private deliverAnswer(rs: Requester[], o: Outcome): void {
    const seq = this.o?.replica.syncState().haveSeq ?? 0;
    this.toRequesters(rs, (r) => ({
      t: "ledger.answer",
      id: r.askId,
      speech: o.card.speech,
      display: o.card.display,
      followUp: o.card.followUp,
      sources: o.card.sources,
      proposals: o.proposals.filter((p) => o.card.proposals.includes(p.id)),
      unverified: o.card.unverified,
      durationMs: o.durationMs,
      asOf: this.clock.now(),
      basedOnSeq: seq,
    }));
  }

  private failAsk(rs: Requester[], code: FailCode, detail?: { until?: number; message?: string }): void {
    this.toRequesters(rs, (r) => ({ t: "ledger.ask.failed", id: r.askId, code, until: detail?.until ?? null }));
    if (code === "usage_limited" || code === "auth_needed" || code === "budget_paused" || code === "agent_error") this.emitState();
  }

  /** The chosen categories the phone's ledger doesn't show yet. Repeated until it does, so none is lost while it is away. */
  private sendCategories(dev: DeviceInfo): void {
    const o = this.o;
    if (!o || !dev.scopes.includes("ledger.sync") || !this.allowedRoute(dev)) return;
    const items = Object.entries(o.state.get().assigned).map(([id, category]) => ({ id, category }));
    if (items.length) this.send(dev.id, { t: "ledger.sync.categories", items: items.slice(0, 500) });
  }

  /** Forgets choices whose payment now has a category (ours or the owner's) or is gone. */
  private async settleCategories(): Promise<void> {
    const o = this.o;
    if (!o) return;
    const settled = Object.keys(o.state.get().assigned).filter((id) => o.replica.transaction(id)?.category !== null);
    if (settled.length) await o.state.update((s) => settled.forEach((id) => delete s.assigned[id]));
  }

  private publish(card: InsightCard): void {
    for (const dev of this.devices.values()) {
      if (!dev.scopes.includes("insights.read") || !this.allowedRoute(dev)) continue;
      void this.flushInsights(dev);
    }
    void card;
  }

  private async flushInsights(dev: DeviceInfo): Promise<void> {
    const o = this.o;
    if (!o || !dev.scopes.includes("insights.read") || !this.allowedRoute(dev)) return;
    const pending = await o.insights.pendingFor(dev.id);
    if (!pending.length) return;
    this.send(dev.id, { t: "insights.push", cards: pending });
    await o.insights.markDelivered(pending.map((c) => c.id), dev.id);
  }

  /** Hub → phone RPC so what-if math runs in the one plan engine (§4). */
  whatIf(amountPaise: number, byDate: number | null): Promise<WhatIf | null> {
    const phone = [...this.devices.values()].find((d) => d.scopes.includes("plan.rpc") && this.allowedRoute(d));
    if (!phone) return Promise.resolve(null);
    const id = newId("wi");
    return new Promise((resolve) => {
      const timer = setTimeout(() => {
        if (this.whatIfs.delete(id)) resolve(null);
      }, this.d.cfg.whatIfTimeoutMs);
      timer.unref?.();
      this.whatIfs.set(id, (r) => {
        clearTimeout(timer);
        resolve(r);
      });
      this.send(phone.id, { t: "plan.whatIf.request", id, amountPaise, byDate });
    });
  }

  // ---------- sync gate ----------

  private syncIdle(): Promise<void> {
    if (!this.syncOwner) return Promise.resolve();
    if (this.clock.now() - this.syncOwner.since > 60_000) {
      this.releaseSync();
      return Promise.resolve();
    }
    return new Promise((r) => this.syncWaiters.push(r));
  }

  private releaseSync(): void {
    this.syncOwner = null;
    for (const w of this.syncWaiters.splice(0)) w();
    this.emitState();
  }

  // ---------- state ----------

  private stateMsg(route: Route | null): AgentStateMsg {
    const o = this.o;
    return deriveState(
      { off: this.off, tokenMissing: !!o && !o.token, syncing: !!this.syncOwner, webDegraded: this.webDegraded, route, zone: this.d.cfg.zone, now: this.clock.now() },
      o ? o.supervisor.status() : null,
    );
  }

  /** Pushes agent.state to every connected device when it changed (coalesced per tick). */
  emitState(force = false): void {
    if (this.stateQueued) return;
    this.stateQueued = true;
    queueMicrotask(() => {
      this.stateQueued = false;
      const base = this.stateMsg(null);
      const key = JSON.stringify({ ...base, asOf: 0, usageToday: 0 });
      if (!force && key === this.lastState) return;
      const changed = this.lastState === "" || JSON.parse(this.lastState).state !== base.state;
      this.lastState = key;
      if (changed) this.hubLog("info", `state ${base.state}`);
      for (const dev of this.devices.values()) if (this.allowedRoute(dev)) this.send(dev.id, this.stateMsg(dev.route));
    });
  }

  async status(): Promise<Record<string, unknown>> {
    const o = this.o;
    return {
      app: APP,
      off: this.off,
      home: this.paths.home,
      tokenPresent: !!o?.token,
      state: this.stateMsg(null),
      replica: o ? { ...o.replica.syncState(), counts: o.replica.counts() } : null,
      devices: [...this.devices.values()].map((d) => ({ id: d.id, kind: d.kind, route: d.route })),
      epoch: o ? { epoch: o.state.get().epoch.epoch, startedAt: o.state.get().epoch.startedAt } : null,
    };
  }

  // ---------- off switch (§9) ----------

  /** Stops the agent, deletes its data folder (and any older build's) and the Keychain items, stays off. */
  async wipe(by: string): Promise<WipeReceipt> {
    await this.close();
    let { files, bytes } = await wipeDir(this.paths.home);
    // Belt and braces: anything a child process wrote while the first pass ran goes too.
    const again = await wipeDir(this.paths.home);
    files += again.files;
    bytes += again.bytes;
    for (const old of this.d.cfg.legacyHomes ?? []) {
      if (old === this.paths.home) continue;
      const r = await wipeDir(old);
      files += r.files;
      bytes += r.bytes;
    }
    let keychainItems = 0;
    if (await this.d.secrets.delete(DEK_ITEM)) keychainItems++;
    if (await this.d.secrets.delete(TOKEN_ITEM)) keychainItems++;
    const at = this.clock.now();
    await mkdir(dirname(this.d.cfg.offMarker), { recursive: true, mode: 0o700 });
    await writeFile(this.d.cfg.offMarker, JSON.stringify({ off: true, at }) + "\n", { mode: 0o600 });
    this.off = true;
    this.syncOwner = null;
    this.hubLog("info", `Mac AI turned off by ${by}; ${files} files, ${bytes} bytes and ${keychainItems} keychain items deleted`);
    this.emitState(true);
    return { files, bytes, keychainItems, at };
  }

  private async reenable(dev: DeviceInfo, m: { id?: string; schema: number; snapshot?: boolean }): Promise<void> {
    await rm(this.d.cfg.offMarker, { force: true });
    this.off = false;
    await this.open();
    const st = this.o!.replica.begin(m.schema, 0, true);
    this.syncOwner = { deviceId: dev.id, since: this.clock.now() };
    this.send(dev.id, { t: "ledger.sync.state", id: m.id, haveSeq: st.haveSeq, schema: REPLICA_SCHEMA, ok: true, enabled: true });
    this.emitState(true);
  }

  private hubLog(level: "info" | "warn" | "error", msg: string): void {
    // Metadata only: never amounts, merchants or questions.
    this.rpc.notify("hub.log", { level, message: msg });
  }

  /** For tests. */
  get internals(): Opened | null {
    return this.o;
  }
}
