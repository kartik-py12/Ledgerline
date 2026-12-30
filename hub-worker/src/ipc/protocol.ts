/**
 * Worker ⇄ hub contract (hub-architecture.md §3.2), carried as JSON-RPC 2.0 over Node IPC.
 * See docs/worker-api.md for the full method list and the open points for reconciliation with
 * the hub-side spec (Wristline docs/HUB-WORKER-API.md).
 */
import { z } from "zod";

export const APP = "ledgerline";
export const PROTO: [number, number] = [1, 1];

/** The §3.2 register payload, sent as the params of the `register` request. */
/**
 * The `hub.register` params (§3.2, and the hub's validateAppDefinition): message type patterns
 * per direction, scopes → patterns (each outbound type must be covered by a scope the device
 * holds, or the hub refuses to deliver it), LAN by default with the relay as an owner opt-in, and
 * the hub's speech services (to text and from text). Core types (error, ping, ...) are never declared: the hub owns them.
 */
export const REGISTER = {
  app: APP,
  version: "0.1.0",
  proto: PROTO,
  inbound: [
    "ledger.sync.begin", "ledger.ops", "ledger.sync.end", "ledger.ask", "ledger.ask.cancel", "ledger.forget",
    "ledger.notes.get", "ledger.notes.clear", "plan.whatIf.result", "insights.list", "insights.ack", "agent.log.page",
    "capture.read",
    // The hub's Deepgram services handle these themselves; they never reach the worker (HUB-WORKER-API.md §8).
    "stt.*", "tts.*",
  ],
  outbound: [
    "ledger.sync.state", "ledger.sync.categories", "ledger.ask.queued", "ledger.answer", "ledger.answer.progress", "ledger.ask.failed",
    "ledger.forgotten", "ledger.notes", "plan.whatIf.request", "insights.push", "insights.list.result",
    "agent.state", "agent.log", "capture.read.result", "capture.read.failed", "stt.*", "tts.*",
  ],
  scopes: {
    "ledger.sync": ["ledger.sync.*", "ledger.ops", "ledger.forget", "ledger.forgotten", "ledger.notes*"],
    "ledger.ask": ["ledger.ask*", "ledger.answer*"],
    "insights.read": ["insights.*", "agent.*"],
    "plan.rpc": ["plan.whatIf.*"],
    "capture.read": ["capture.read*"],
    // Named when it only covered listening; speaking joined it so phones already paired need no new pairing.
    "voice.stt": ["stt.*", "tts.*"],
  } as Record<string, string[]>,
  routes: { default: ["lan"], optIn: ["relay"] },
  services: ["stt", "tts"],
  features: ["insights", "whatIf", "agentLog", "captureRead"],
};

export type Route = "lan" | "relay";

/** One connected device of this app, as the worker tracks it (from app.connected). */
export interface DeviceInfo {
  id: string;
  app: string;
  scopes: string[];
  route: Route;
  conn?: string;
  kind?: "phone" | "watch" | "watch-direct";
  name?: string;
}

export const DeviceInfoSchema = z.object({
  id: z.string().min(1).max(128),
  app: z.string(),
  scopes: z.array(z.string()),
  route: z.enum(["lan", "relay"]),
  conn: z.string().max(128).optional(),
  kind: z.enum(["phone", "watch", "watch-direct"]).optional(),
  name: z.string().max(80).optional(),
});

/** Hub → worker `app.connected` params (one per authenticated, negotiated connection). */
export const AppConnectedSchema = z.object({
  conn: z.string().min(1).max(128),
  deviceId: z.string().min(1).max(128),
  deviceName: z.string().max(200).nullish(),
  scopes: z.array(z.string()).max(50),
  proto: z.number().int().nullish(),
  features: z.array(z.string()).nullish(),
  client: z.unknown().optional(),
  route: z.enum(["lan", "relay"]),
});
export type AppConnected = z.infer<typeof AppConnectedSchema>;

/** `hub.register` result. */
export interface RegisterResult {
  hub?: { version: number; features: string[] };
  app?: string;
  /** Whether the owner opted this app into the relay. */
  relay?: boolean;
  /** Paired devices of this app (connected ones also arrive as app.connected). */
  devices?: Array<{ deviceId: string; deviceName?: string; scopes?: string[]; conns?: string[] }>;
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

/** One payment email, screen or notification for the reader. The phone redacts it first (§9.1). */
export const CaptureReadMsg = z.object({
  t: z.literal("capture.read"),
  id,
  kind: z.enum(["email", "screen", "notification"]),
  app: z.string().min(1).max(120),
  text: z.string().min(1).max(6000),
  seenAt: z.number().int(),
});
