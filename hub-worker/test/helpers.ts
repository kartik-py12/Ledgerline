/** Shared test fixtures. Synthetic data only (fake names, VPAs, numbers). */
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { randomBytes } from "node:crypto";
import type { Clock } from "../src/util/clock.js";
import { defaultConfig, type WorkerConfig } from "../src/config.js";
import { localToUtc } from "../src/util/tz.js";
import { memoryPair } from "../src/ipc/transport.js";
import { RpcPeer } from "../src/ipc/jsonrpc.js";
import { FileSecrets, TOKEN_ITEM } from "../src/crypto/keys.js";
import { LedgerlineWorker } from "../src/worker.js";
import type { AgentRuntime } from "../src/agent/runtime.js";
import type { DeviceInfo } from "../src/ipc/protocol.js";
import type { Op } from "../src/replica/replica.js";

export const ZONE = "Asia/Kolkata";
/** Mon 28 Dec 2026, 10:00 IST. */
export const T0 = localToUtc(2026, 12, 28, 10, 0, ZONE);
export const DAY = 24 * 3600_000;

export function tmp(prefix = "llw-"): { dir: string; cleanup: () => void } {
  const dir = mkdtempSync(join(tmpdir(), prefix));
  return { dir, cleanup: () => rmSync(dir, { recursive: true, force: true }) };
}

export function key(): Buffer {
  return randomBytes(32);
}

export class FakeClock implements Clock {
  private timers: Array<{ at: number; fn: () => void; id: number }> = [];
  private nextId = 1;
  constructor(public t = T0) {}
  now(): number {
    return this.t;
  }
  setTimeout(fn: () => void, ms: number): unknown {
    const id = this.nextId++;
    this.timers.push({ at: this.t + ms, fn, id });
    return id;
  }
  clearTimeout(h: unknown): void {
    this.timers = this.timers.filter((x) => x.id !== h);
  }
  /** Moves time forward and fires due timers in order. */
  advance(ms: number): void {
    const target = this.t + ms;
    for (;;) {
      this.timers.sort((a, b) => a.at - b.at);
      const next = this.timers[0];
      if (!next || next.at > target) break;
      this.timers.shift();
      this.t = Math.max(this.t, next.at);
      next.fn();
    }
    this.t = target;
  }
  /** Jumps without firing timers (a sleeping Mac). */
  jump(ms: number): void {
    this.t += ms;
  }
  pending(): number {
    return this.timers.length;
  }
}

export function testConfig(home: string, over: Partial<WorkerConfig> = {}): WorkerConfig {
  const base = defaultConfig({ LEDGERLINE_HOME: home } as NodeJS.ProcessEnv);
  return { ...base, zone: ZONE, model: "opus", whatIfTimeoutMs: 300, ...over, caps: { ...base.caps, maxTurnsPerAsk: 8, maxBudgetUsdPerEpoch: 5, ...(over.caps ?? {}) } };
}

export const PHONE: DeviceInfo = {
  id: "phone-1",
  app: "ledgerline",
  scopes: ["ledger.sync", "ledger.ask", "insights.read", "plan.rpc", "voice.stt"],
  route: "lan",
  kind: "phone",
  name: "Test S23",
};

export const RELAY_PHONE: DeviceInfo = { ...PHONE, id: "phone-relay", route: "relay" };

/** Synthetic replica ops for the owner: a few weeks of spending, goals, wishes, balances. */
export function seedOps(now = T0): Op[] {
  let seq = 0;
  const ops: Op[] = [];
  const tx = (daysAgo: number, amountRupees: number, merchant: string, category: string, extra: Record<string, unknown> = {}) =>
    ops.push({
      seq: ++seq,
      op: "upsert",
      entity: "transaction",
      data: {
        id: `t${seq}`,
        ts: now - daysAgo * DAY - 3600_000,
        amountPaise: Math.round(amountRupees * 100),
        direction: "debit",
        status: "success",
        accountAlias: "Slice",
        category,
        merchant,
        method: "upi",
        ...extra,
      },
    });
  tx(0, 250, "Chai Wala", "food");
  tx(0, 420, "Swiggy", "food");
  tx(1, 1200, "Metro Card", "transport");
  tx(1, 180, "Chai Wala", "food");
  tx(2, 3499, "Decathlon", "shopping");
  tx(3, 90, "Chai Wala", "food");
  tx(5, 650, "Swiggy", "food");
  tx(8, 1500, "Asha Verma", "people", { personLabel: "Asha Verma", merchant: null });
  tx(9, 999, "Netflix", "subscriptions");
  tx(2, 75000, "Salary", "income", { direction: "credit", merchant: "Acme Payroll Test" });
  tx(1, 500, "Failed Shop", "shopping", { status: "failed" });
  ops.push({ seq: ++seq, op: "upsert", entity: "goal", data: { id: "g1", name: "Emergency fund", targetPaise: 10000000, savedPaise: 2500000, priority: 5, reason: "Six months of rent", dailySetAsidePaise: 42000 } });
  ops.push({ seq: ++seq, op: "upsert", entity: "wish", data: { id: "w1", name: "Smart glasses", pricePaise: 2990000, wantLevel: 4, lane: "PLAN", planDailyPaise: 42000, planByDate: now + 45 * DAY } });
  ops.push({ seq: ++seq, op: "upsert", entity: "account", data: { id: "a1", alias: "Slice", kind: "card", balancePaise: 1834500, asOf: now } });
  ops.push({ seq: ++seq, op: "upsert", entity: "split_balance", data: { id: "s1", personLabel: "Asha Verma", netPaise: 75000 } });
  return ops;
}

export function seedPlan(now = T0) {
  return {
    asOf: now,
    safeToSpendTodayPaise: 85000,
    saveTodayPaise: 42000,
    spentTodayPaise: 67000,
    freeCashAfterBillsPaise: 1250000,
    bufferPaise: 500000,
    nextIncomeAt: now + 4 * DAY,
    streakDays: 6,
    buyNowMaxPaise: 750000,
    somedayAbovePaise: 30000000,
    dailySavePacePaise: 42000,
    bills: [{ name: "Rent", amountPaise: 1800000, dueAt: now + 3 * DAY }],
    smallWins: ["No-spend Sunday"],
  };
}

export interface Harness {
  worker: LedgerlineWorker;
  hub: RpcPeer;
  sent: Array<{ deviceId: string; msg: any }>;
  notes: Array<{ method: string; params: any }>;
  /** Sends a device message (connecting the device first if needed), as the hub does. */
  deliver(device: DeviceInfo, msg: unknown): void;
  connect(device: DeviceInfo): void;
  disconnect(device: DeviceInfo): void;
  waitFor(pred: (m: { deviceId: string; msg: any }) => boolean, ms?: number): Promise<{ deviceId: string; msg: any }>;
  /** Replies the phone's plan engine gives to plan.whatIf.request (null = no reply). */
  whatIfReply: ((req: any) => unknown) | null;
  cfg: WorkerConfig;
  registerParams: unknown[];
  secrets: FileSecrets;
  dir: string;
  cleanup(): Promise<void>;
}

export async function harness(runtime: AgentRuntime, opts: { cfg?: Partial<WorkerConfig>; token?: string | null; clock?: Clock; devices?: DeviceInfo[]; runTimeoutMs?: number; dir?: string } = {}): Promise<Harness> {
  const t = opts.dir ? { dir: opts.dir, cleanup: () => {} } : tmp();
  const cfg = testConfig(join(t.dir, "home"), opts.cfg);
  const secrets = new FileSecrets(join(t.dir, "secrets"));
  if (opts.token !== null && !(opts.dir && opts.token === undefined)) await secrets.set(TOKEN_ITEM, opts.token ?? "sk-ant-oat01-test-token-not-real-0000");
  const [hubEnd, workerEnd] = memoryPair();
  const hub = new RpcPeer(hubEnd);
  const sent: Harness["sent"] = [];
  const notes: Harness["notes"] = [];
  const watchers: Array<{ pred: (m: any) => boolean; resolve: (m: any) => void }> = [];
  const h: Partial<Harness> = { whatIfReply: null };
  const registerParams: unknown[] = [];
  const connected = new Set<string>();
  const connect = (d: DeviceInfo) => {
    connected.add(d.id);
    hub.notify("app.connected", { conn: `${d.id}-c1`, deviceId: d.id, deviceName: d.name ?? null, scopes: d.scopes, proto: 1, features: [], route: d.route });
  };
  hub.handle("hub.register", (params: any) => {
    registerParams.push(params);
    return { hub: { version: 2, features: [] }, app: params.app, relay: false, devices: (opts.devices ?? []).map((d) => ({ deviceId: d.id, deviceName: d.name, scopes: d.scopes, conns: [] })) };
  });
  hub.handle("hub.send", (params: { deviceId: string; message: any }) => {
    const p = { deviceId: params.deviceId, msg: params.message };
    sent.push(p);
    for (const w of [...watchers]) if (w.pred(p)) {
      watchers.splice(watchers.indexOf(w), 1);
      w.resolve(p);
    }
    if (p.msg?.t === "plan.whatIf.request" && h.whatIfReply) {
      const result = h.whatIfReply(p.msg);
      if (result !== null) queueMicrotask(() => hub.notify("app.message", { conn: `${p.deviceId}-c1`, deviceId: p.deviceId, message: { t: "plan.whatIf.result", id: p.msg.id, result } }));
    }
    return { delivered: 1 };
  });
  hub.onNotify("hub.log", (p) => notes.push({ method: "log", params: p }));
  const worker = new LedgerlineWorker({ cfg, transport: workerEnd, secrets, runtimeFactory: () => runtime, clock: opts.clock, runTimeoutMs: opts.runTimeoutMs });
  await worker.start();
  Object.assign(h, {
    worker,
    hub,
    sent,
    notes,
    cfg,
    secrets,
    dir: t.dir,
    registerParams,
    connect,
    disconnect: (d: DeviceInfo) => {
      connected.delete(d.id);
      hub.notify("app.disconnected", { conn: `${d.id}-c1`, deviceId: d.id });
    },
    deliver: (device: DeviceInfo, msg: unknown) => {
      if (!connected.has(device.id)) connect(device);
      hub.notify("app.message", { conn: `${device.id}-c1`, deviceId: device.id, message: msg });
    },
    waitFor: (pred: (m: any) => boolean, ms = 3000) => {
      const hit = sent.find(pred);
      if (hit) return Promise.resolve(hit);
      return new Promise((resolve, reject) => {
        const timer = setTimeout(() => reject(new Error("waitFor timed out; sent: " + JSON.stringify(sent.map((s) => s.msg.t)))), ms);
        watchers.push({ pred, resolve: (m) => (clearTimeout(timer), resolve(m)) });
      });
    },
    cleanup: async () => {
      await worker.stop();
      t.cleanup();
    },
  });
  return h as Harness;
}

/** Runs a full sync of the seed data through the worker, as the phone would. */
export async function syncSeed(h: Harness, device = PHONE, now = T0): Promise<void> {
  const ops = seedOps(now);
  h.deliver(device, { t: "ledger.sync.begin", id: "s1", schema: 1, fromSeq: 0, snapshot: true });
  await h.waitFor((m) => m.msg.t === "ledger.sync.state" && m.msg.id === "s1");
  h.deliver(device, { t: "ledger.ops", ops });
  h.deliver(device, { t: "ledger.sync.end", seq: ops.length, plan: seedPlan(now) });
  await h.waitFor((m) => m.msg.t === "ledger.sync.state" && m.msg.done === true);
}

export const tick = () => new Promise((r) => setImmediate(r));
