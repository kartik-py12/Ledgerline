/**
 * Worker ⇄ hub contract (hub-architecture.md §3.2), carried as JSON-RPC 2.0 over Node IPC.
 * See docs/worker-api.md for the full method list and the open points for reconciliation with
 * the hub-side spec (Wristline docs/HUB-WORKER-API.md).
 */
import { z } from "zod";

export const APP = "ledgerline";
export const PROTO: [number, number] = [1, 1];
export const WORKER_API_VERSION = 1;

/** The §3.2 register payload, sent as the params of the `register` request. */
export const REGISTER = {
  app: APP,
  workerApi: WORKER_API_VERSION,
  proto: PROTO,
  inbound: ["ledger.*", "insights.list", "insights.ack", "plan.whatIf.result", "agent.log.page", "stt.final"],
  outbound: ["ledger.*", "insights.push", "insights.list.result", "plan.whatIf.request", "agent.*", "error"],
  scopes: {
    // §3.2 lists the first five keys; ledger.forget / notes / log are added here (reconcile).
    "ledger.sync": ["ledger.sync.*", "ledger.ops", "ledger.forget", "ledger.notes.*"],
    "ledger.ask": ["ledger.ask*", "stt.final"],
    "insights.read": ["insights.*", "agent.log.page"],
    "plan.rpc": ["plan.whatIf.*"],
    "voice.stt": ["stt.*"],
  } as Record<string, string[]>,
  routes: { default: ["lan"], optIn: ["relay"] },
  services: ["stt"],
};

export type Route = "lan" | "relay";

export interface DeviceInfo {
  id: string;
  app: string;
  scopes: string[];
  route: Route;
  kind?: "phone" | "watch" | "watch-direct";
  name?: string;
}

export const DeviceInfoSchema = z.object({
  id: z.string().min(1).max(128),
  app: z.string(),
  scopes: z.array(z.string()),
  route: z.enum(["lan", "relay"]),
  kind: z.enum(["phone", "watch", "watch-direct"]).optional(),
  name: z.string().max(80).optional(),
});

export interface RegisterResult {
  ok: boolean;
  hubVersion?: string;
  /** Negotiated ledgerline protocol version; absent or null = no common version. */
  proto?: number | null;
  features?: string[];
  /** Devices of this app that are connected right now. */
  devices?: DeviceInfo[];
  /** Whether the relay is configured for this app (policy is still enforced here). */
  relayOptIn?: boolean;
}

/** Returns the scope key that grants message type `t`, or null. Mirrors the hub's check. */
export function scopeFor(t: string): string | null {
  for (const [scope, patterns] of Object.entries(REGISTER.scopes)) {
    for (const p of patterns) {
      if (p.endsWith(".*") ? t.startsWith(p.slice(0, -1)) : p.endsWith("*") ? t.startsWith(p.slice(0, -1)) : t === p) return scope;
    }
  }
  return null;
}

// ---- Device → worker messages (inside the hub's encrypted channel) ----

const id = z.string().min(1).max(64);

export const AskMsg = z.object({
  t: z.literal("ledger.ask"),
  id,
  uuid: z.string().max(64).optional(),
  text: z.string().min(1).max(500),
  mode: z.enum(["voice", "text"]).default("text"),
  from: z.enum(["phone", "watch"]).default("phone"),
  lang: z.string().max(16).optional(),
  /** When the user asked (phone clock); used for the 6 h TTL of deferred asks. */
  askedAt: z.number().int().optional(),
  /** P2: the phone UI's what-if box. */
  kind: z.enum(["ask", "whatif"]).optional(),
});
export type AskMsg = z.infer<typeof AskMsg>;

export const AskCancelMsg = z.object({ t: z.literal("ledger.ask.cancel"), id });

export const SyncBeginMsg = z.object({
  t: z.literal("ledger.sync.begin"),
  id: id.optional(),
  schema: z.number().int(),
  fromSeq: z.number().int().min(0),
  /** true = full snapshot: the replica is cleared first. */
  snapshot: z.boolean().optional(),
  /** Re-enable after the off switch (§9: re-enabling starts from a full resync). */
  enable: z.boolean().optional(),
});

export const OpsMsg = z.object({
  t: z.literal("ledger.ops"),
  ops: z.array(z.object({ seq: z.number().int().min(1), op: z.enum(["upsert", "delete"]), entity: z.string().max(32), data: z.unknown() })).max(5000),
});

export const SyncEndMsg = z.object({
  t: z.literal("ledger.sync.end"),
  seq: z.number().int().min(0),
  plan: z.unknown().optional(),
  /** Deterministic anomaly flags from the phone (§8 event explain). */
  anomalies: z.array(z.object({ category: z.string().max(40), ratio: z.number(), periodPaise: z.number().int().optional() })).max(10).optional(),
});

export const ForgetMsg = z.object({ t: z.literal("ledger.forget"), id: id.optional() });
export const InsightsListMsg = z.object({ t: z.literal("insights.list"), id: id.optional(), limit: z.number().int().min(1).max(50).optional() });
export const InsightsAckMsg = z.object({
  t: z.literal("insights.ack"),
  ids: z.array(z.string().max(64)).max(100),
  action: z.enum(["seen", "dismiss", "accept"]).optional(),
});
export const WhatIfResultMsg = z.object({ t: z.literal("plan.whatIf.result"), id, result: z.unknown().optional(), error: z.string().max(80).optional() });
export const LogPageMsg = z.object({ t: z.literal("agent.log.page"), id: id.optional(), before: z.number().int().optional(), limit: z.number().int().min(1).max(100).optional() });
export const NotesGetMsg = z.object({ t: z.literal("ledger.notes.get"), id: id.optional() });
export const NotesClearMsg = z.object({ t: z.literal("ledger.notes.clear"), id: id.optional() });
/** Optional voice hook: the hub forwards the final transcript of a stream the phone tagged for Ledgerline. */
export const SttFinalMsg = z.object({
  t: z.literal("stt.final"),
  streamId: z.string().max(64),
  askId: id,
  text: z.string().min(1).max(500),
  lang: z.string().max(16).optional(),
  from: z.enum(["phone", "watch"]).default("phone"),
});
