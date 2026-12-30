/**
 * One turn of the agent: everything the gate and the respond validator need to know about what
 * happened *in this turn only* (tool results for number provenance, search URLs for WebFetch,
 * counters for caps). A fresh TurnContext per ask or job makes "from this turn" checkable.
 */
import { newId } from "../util/ids.js";
import { rupeeNumbersInText } from "./speech.js";

export interface RecordedResult {
  id: string;
  tool: string;
  /** All paise-comparable numbers the result contains. */
  values: Set<number>;
  /** Kind of numbers: ledger tools carry paise; web results carry rupees (stored ×100). */
  origin: "ledger" | "web";
}

export interface Proposal {
  id: string;
  kind: "goal_contribution" | "wish_bucket" | "budget" | "tag_fix";
  payload: Record<string, unknown>;
  title: string;
  why: string | null;
  createdAt: number;
}

export interface AnswerCard {
  speech: string;
  display: { title: string; lines: string[]; numbers: Array<{ label: string; paise: number; source: string }> };
  followUp: string | null;
  sources: Array<{ title: string; url: string }>;
  proposals: string[];
  /** True when the validator had to drop numbers it could not trace to a tool result. */
  unverified: boolean;
}

export class TurnContext {
  readonly id = newId("turn");
  readonly results = new Map<string, RecordedResult>();
  readonly searchUrls = new Set<string>();
  readonly searchHits: Array<{ title: string; url: string }> = [];
  readonly proposals = new Map<string, Proposal>();
  readonly toolsUsed: Array<{ name: string; args: string }> = [];
  webSearches = 0;
  webFetches = 0;
  toolRounds = 0;
  respondAttempts = 0;
  answer: AnswerCard | null = null;
  private seq = 0;

  constructor(readonly kind: "ask" | "job", readonly startedAt: number, readonly uuid: string) {}

  /** Records a ledger tool result; returns the result id the model cites. */
  recordLedger(tool: string, value: unknown): string {
    const id = `res_${++this.seq}`;
    this.results.set(id, { id, tool, values: collectNumbers(value), origin: "ledger" });
    return id;
  }

  /** Records what the turn was told up front (the briefing) under a fixed id. */
  recordGiven(id: string, value: unknown): void {
    this.results.set(id, { id, tool: "briefing", values: collectNumbers(value), origin: "ledger" });
  }

  /** Records a web result (search or fetch) under its tool_use id. */
  recordWeb(toolUseId: string, tool: string, text: string): void {
    this.results.set(toolUseId, { id: toolUseId, tool, values: new Set(rupeeNumbersInText(text)), origin: "web" });
  }

  /** Makes a ledger result also citable by the SDK's tool_use id. */
  alias(toolUseId: string, resultId: string): void {
    const r = this.results.get(resultId);
    if (r) this.results.set(toolUseId, r);
  }

  allValues(): Set<number> {
    const all = new Set<number>();
    for (const r of this.results.values()) for (const v of r.values) all.add(v);
    return all;
  }
}

export function collectNumbers(v: unknown, out = new Set<number>(), depth = 0): Set<number> {
  if (depth > 8) return out;
  if (typeof v === "number" && Number.isFinite(v)) out.add(Math.round(v));
  else if (Array.isArray(v)) for (const x of v) collectNumbers(x, out, depth + 1);
  else if (v && typeof v === "object") for (const x of Object.values(v)) collectNumbers(x, out, depth + 1);
  return out;
}

/** URL identity for "returned by search": https, lowercase host, no fragment, no trailing slash. */
export function normaliseUrl(raw: string): string | null {
  let u: URL;
  try {
    u = new URL(raw);
  } catch {
    return null;
  }
  u.hash = "";
  const path = u.pathname.length > 1 ? u.pathname.replace(/\/+$/, "") : u.pathname;
  return `${u.protocol}//${u.host.toLowerCase()}${path}${u.search}`;
}

export class TurnRef {
  current: TurnContext | null = null;
}
