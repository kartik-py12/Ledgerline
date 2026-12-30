/**
 * Worker configuration. Paths follow hub-architecture.md §3.6 / §6.2 / §9:
 * everything lives under one directory so the off switch can delete it in one go.
 */
import { homedir } from "node:os";
import { isAbsolute, join } from "node:path";
import type { EffortLevel } from "./agent/runtime.js";

export interface Caps {
  /** User asks per local day. */
  asksPerDay: number;
  /** WebSearch calls per ask. */
  webSearchesPerAsk: number;
  /** Scheduled jobs per local day (digest, review, event, wish watch). */
  jobsPerDay: number;
  /** Event cards per local day (§8, Q10). */
  eventCardsPerDay: number;
  /** Model round trips (tool rounds) per ask; the worker interrupts past this. */
  maxTurnsPerAsk: number;
  /** Estimated USD per epoch (client-side estimate; a usage proxy on a subscription). */
  maxBudgetUsdPerEpoch: number;
  /** Waiting asks (excluding the one in flight). */
  maxQueue: number;
  /** Payment texts read per local day. */
  readsPerDay: number;
  /** Background runs a day that sort new payments and look for something worth telling the owner. */
  reviewsPerDay: number;
  /** Waiting payment texts; the phone keeps the rest and sends them later. */
  maxReadQueue: number;
}

export interface WorkerConfig {
  /** The hub's private app folder: WRISTLINE_APP_DATA, normally ~/.claude-watch/apps/ledgerline. */
  home: string;
  /** Folders earlier builds used; the off switch deletes them too. */
  legacyHomes?: string[];
  /** Marker kept *outside* home after the off switch, so a restart stays off. */
  offMarker: string;
  zone: string;
  model: string;
  askEffort: EffortLevel;
  jobEffort: EffortLevel;
  jobModel?: string;
  /** Model for the payment reader (quoting facts from one short text). */
  readerModel: string;
  caps: Caps;
  /** Allow ledger.* over the relay (§5, Q4). Default false: LAN only. */
  allowRelay: boolean;
  /** Rotate the main session after this long (§6.6). */
  epochMaxAgeMs: number;
  /** Rotate when the last turn's context reached this many tokens (near auto-compact). */
  epochContextTokens: number;
  /** Keep old epoch transcripts this long, then delete (§6.6). */
  oldEpochRetentionMs: number;
  /** Agent log retention in months (§6.5, Q9). */
  logRetentionMonths: number;
  /** Detailed replica window in months; older transactions fold into monthly aggregates (Q9). */
  replicaDetailMonths: number;
  /** Ask TTL: drop asks older than this (phone "ask when my Mac is back" is 6 h). */
  askTtlMs: number;
  /** How long to wait for the phone's plan.whatIf.result. */
  whatIfTimeoutMs: number;
  /** Optional path to the claude executable (else the SDK's bundled one). */
  claudeBin?: string;
}

export const DEFAULT_CAPS: Caps = {
  asksPerDay: 60,
  webSearchesPerAsk: 3,
  jobsPerDay: 4,
  eventCardsPerDay: 2,
  maxTurnsPerAsk: 14,
  maxBudgetUsdPerEpoch: 20,
  maxQueue: 5,
  readsPerDay: 150,
  reviewsPerDay: 60,
  maxReadQueue: 20,
};

/**
 * Where the worker keeps everything (review B6). The hub passes WRISTLINE_APP_DATA, a folder under
 * its always-private root (Wristline never shows sessions whose config lives there), so the money
 * assistant's Claude session can't surface on the watch even if discovery changes. Without it, the
 * same root is used directly. LEDGERLINE_HOME overrides both (tests, custom setups).
 */
function dataHome(env: NodeJS.ProcessEnv): { home: string; legacyHomes: string[] } {
  if (env.LEDGERLINE_HOME) return { home: env.LEDGERLINE_HOME, legacyHomes: [] };
  const legacyHomes = [join(homedir(), ".wristline", "apps", "ledgerline")];
  const hub = env.WRISTLINE_APP_DATA;
  if (hub && isAbsolute(hub)) return { home: hub, legacyHomes };
  return { home: join(homedir(), ".claude-watch", "apps", "ledgerline"), legacyHomes };
}

export function defaultConfig(env: NodeJS.ProcessEnv = process.env): WorkerConfig {
  const { home: base, legacyHomes } = dataHome(env);
  return {
    home: base,
    legacyHomes,
    offMarker: `${base}.off`,
    zone: env.LEDGERLINE_ZONE || "Asia/Kolkata",
    model: env.LEDGERLINE_MODEL || "sonnet",
    askEffort: (env.LEDGERLINE_EFFORT as EffortLevel) || "medium",
    jobEffort: "medium",
    jobModel: env.LEDGERLINE_JOB_MODEL || undefined,
    readerModel: env.LEDGERLINE_READER_MODEL || "sonnet",
    caps: { ...DEFAULT_CAPS },
    allowRelay: env.LEDGERLINE_ALLOW_RELAY === "1",
    epochMaxAgeMs: 7 * 24 * 3600_000,
    epochContextTokens: 140_000,
    oldEpochRetentionMs: 30 * 24 * 3600_000,
    logRetentionMonths: 12,
    replicaDetailMonths: 120,
    askTtlMs: 6 * 3600_000,
    whatIfTimeoutMs: 4000,
    claudeBin: env.LEDGERLINE_CLAUDE_BIN || undefined,
  };
}

export interface Paths {
  home: string;
  claudeConfig: string;
  work: string;
  replicaDb: string;
  sessions: string;
  log: string;
  notes: string;
  insights: string;
  state: string;
  outbox: string;
}

export function paths(cfg: WorkerConfig): Paths {
  const h = cfg.home;
  return {
    home: h,
    claudeConfig: join(h, "claude"),
    work: join(h, "work"),
    replicaDb: join(h, "replica.db"),
    sessions: join(h, "sessions"),
    log: join(h, "log"),
    notes: join(h, "notes.enc"),
    insights: join(h, "insights.enc"),
    state: join(h, "state.enc"),
    outbox: join(h, "outbox.enc"),
  };
}
