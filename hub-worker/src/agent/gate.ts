/**
 * The tool gate (hub-architecture.md §6.2 hooks.PreToolUse / PostToolUse, §6.9).
 *
 * - Allowlist again, on every call: WebSearch, WebFetch and our own mcp__ledger__* tools.
 * - WebFetch only to https URLs that WebSearch returned earlier in the *same turn*, with no
 *   userinfo and a query string of at most 200 characters.
 * - Per-turn caps: web searches, tool rounds.
 * - PostToolUse records web results so the respond validator can trace numbers and sources.
 *
 * The startup assertion (`assertToolset`) turns a misconfigured session into a loud failure.
 */
import type { GateDecision, ToolGate } from "./runtime.js";
import { MCP_SERVER, mcpName } from "./runtime.js";
import { normaliseUrl, type TurnRef } from "./turn.js";
import { redactIdentifiers } from "../util/text.js";

export const BUILTIN_ALLOWED = ["WebSearch", "WebFetch"] as const;
export const MAX_FETCH_QUERY = 200;

export interface GateLimits {
  webSearchesPerTurn: number;
  maxToolRounds: number;
}

export class ToolGateImpl implements ToolGate {
  readonly allowed: ReadonlySet<string>;
  /** Every decision, for the injection tests and the log (name + allow only). */
  readonly decisions: Array<{ tool: string; allow: boolean; reason?: string }> = [];
  /**
   * False until the session running the current turn passed the startup tool assertion. While
   * false, every tool call is denied, so nothing runs on an unverified session.
   */
  ready = false;

  constructor(private turns: TurnRef, ledgerToolNames: string[], private limits: GateLimits) {
    this.allowed = new Set<string>([...BUILTIN_ALLOWED, ...ledgerToolNames.map(mcpName)]);
  }

  preToolUse(toolName: string, input: unknown, _toolUseId: string): GateDecision {
    const d = this.decide(toolName, input);
    this.decisions.push({ tool: toolName, allow: d.allow, reason: d.reason });
    return d;
  }

  private decide(toolName: string, input: unknown): GateDecision {
    const turn = this.turns.current;
    if (!turn) return { allow: false, reason: "no turn in progress" };
    if (!this.ready) return { allow: false, reason: "assistant tool list not verified yet" };
    if (!this.allowed.has(toolName)) return { allow: false, reason: `tool ${toolName} is not available to this assistant` };
    // respond is always reachable (its own attempts are capped), so a long turn can still answer.
    if (toolName === mcpName("respond")) return { allow: true };
    turn.toolRounds++;
    if (turn.toolRounds > this.limits.maxToolRounds) return { allow: false, reason: "step limit for this question reached; call respond now" };
    if (toolName === "WebSearch") {
      if (turn.webSearches >= this.limits.webSearchesPerTurn) return { allow: false, reason: `at most ${this.limits.webSearchesPerTurn} web searches per question` };
      // The assistant knows UPI ids, references and account digits; a search engine must never get one.
      const query = (input as { query?: unknown } | null)?.query;
      if (typeof query === "string" && redactIdentifiers(query) !== query) return { allow: false, reason: "a web search can't contain a UPI id, account, phone or reference number" };
      turn.webSearches++;
      return { allow: true };
    }
    if (toolName === "WebFetch") {
      const url = (input as { url?: unknown } | null)?.url;
      const why = fetchProblem(typeof url === "string" ? url : "", turn.searchUrls);
      if (why) return { allow: false, reason: why };
      turn.webFetches++;
      return { allow: true };
    }
    return { allow: true };
  }

  postToolUse(toolName: string, _input: unknown, response: unknown, toolUseId: string): void {
    const turn = this.turns.current;
    if (!turn) return;
    if (toolName === "WebSearch") {
      const text = responseText(response);
      for (const hit of extractHits(response)) {
        const n = normaliseUrl(hit.url);
        if (!n || !n.startsWith("https://")) continue;
        if (!turn.searchUrls.has(n)) {
          turn.searchUrls.add(n);
          turn.searchHits.push({ title: hit.title, url: n });
        }
      }
      turn.recordWeb(toolUseId, "WebSearch", text);
    } else if (toolName === "WebFetch") {
      turn.recordWeb(toolUseId, "WebFetch", responseText(response));
    } else if (toolName.startsWith(`mcp__${MCP_SERVER}__`)) {
      // Our tools put their result id in the JSON; let the model cite either id.
      const m = /"resultId"\s*:\s*"(res_\d+)"/.exec(responseText(response));
      if (m) turn.alias(toolUseId, m[1]);
    }
  }
}

/** Why a WebFetch URL is refused, or null when it may be fetched. */
export function fetchProblem(raw: string, searchUrls: ReadonlySet<string>): string | null {
  let u: URL;
  try {
    u = new URL(raw);
  } catch {
    return "WebFetch needs a full https URL from this turn's search results";
  }
  if (u.protocol !== "https:") return "WebFetch is limited to https";
  if (u.username || u.password) return "WebFetch URLs may not carry credentials";
  if (u.search.length > MAX_FETCH_QUERY) return "WebFetch URL query is too long";
  const n = normaliseUrl(raw);
  if (!n || !searchUrls.has(n)) return "WebFetch is limited to pages returned by WebSearch in this turn";
  return null;
}

/** Flattens a tool response (string, MCP content array, or object) into text. */
export function responseText(r: unknown): string {
  if (typeof r === "string") return r;
  if (Array.isArray(r)) return r.map(responseText).join("\n");
  if (r && typeof r === "object") {
    const o = r as Record<string, unknown>;
    if (typeof o.text === "string" && Object.keys(o).length <= 3) return o.text;
    if (Array.isArray(o.content)) return responseText(o.content);
    try {
      return JSON.stringify(r);
    } catch {
      return "";
    }
  }
  return r === undefined || r === null ? "" : String(r);
}

/**
 * Search hits from a WebSearch response, taken only from its structured results (§6.2, review B5):
 * the SDK's WebSearchOutput `results[]` entries `{tool_use_id, content: [{title, url}]}` (or a
 * bare `{title, url}` entry). Commentary strings and snippets are page-derived text that an
 * attacker can fill with URLs, so a URL written there never becomes fetchable.
 */
export function extractHits(r: unknown, _text?: string): Array<{ title: string; url: string }> {
  let v = r;
  if (typeof v === "string") {
    try {
      v = JSON.parse(v);
    } catch {
      return [];
    }
  }
  const results = v && typeof v === "object" && Array.isArray((v as { results?: unknown }).results) ? (v as { results: unknown[] }).results : [];
  const out: Array<{ title: string; url: string }> = [];
  const seen = new Set<string>();
  const add = (hit: unknown): void => {
    if (!hit || typeof hit !== "object" || Array.isArray(hit)) return;
    const o = hit as Record<string, unknown>;
    if (typeof o.url !== "string" || !/^https:\/\//i.test(o.url) || seen.has(o.url)) return;
    seen.add(o.url);
    out.push({ title: typeof o.title === "string" ? o.title.slice(0, 120) : o.url, url: o.url });
  };
  for (const entry of results) {
    if (!entry || typeof entry !== "object" || Array.isArray(entry)) continue; // commentary text
    const content = (entry as { content?: unknown }).content;
    if (Array.isArray(content)) content.forEach(add);
    else add(entry);
  }
  return out;
}

export class ToolsetError extends Error {
  constructor(public extra: string[], public missing: string[]) {
    super(
      `Assistant tool list is not the locked set` +
        (extra.length ? `; unexpected: ${extra.join(", ")}` : "") +
        (missing.length ? `; missing: ${missing.join(", ")}` : ""),
    );
  }
}

/**
 * Startup assertion over the `system/init` message (§6.2): every tool the session exposes must be
 * in the allowlist, and the respond tool must be present. Throws ToolsetError otherwise.
 */
export function assertToolset(initTools: string[], allowed: ReadonlySet<string>, required: string[]): void {
  const extra = initTools.filter((t) => !allowed.has(t));
  const missing = required.filter((t) => !initTools.includes(t));
  if (extra.length || missing.length) throw new ToolsetError(extra, missing);
}
