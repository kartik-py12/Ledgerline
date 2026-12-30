/**
 * Usage-limit and auth detection from error results (§6.3: "limit hits are detected from error
 * results"). The SDK publishes the CLI's own message prefixes; we match on those, plus the
 * structured signals (rate_limit_event rejected, assistant error "rate_limit", api_retry usage_limit).
 */
import { USAGE_LIMIT_ERROR_PREFIXES } from "@anthropic-ai/claude-agent-sdk";

const FALLBACK_PREFIXES = ["You've hit your", "You've reached your", "You're out of usage credits", "Claude AI usage limit reached"];
export const USAGE_PREFIXES: readonly string[] = [...new Set([...(USAGE_LIMIT_ERROR_PREFIXES ?? []), ...FALLBACK_PREFIXES])];

const AUTH_RE = /\b(authentication_failed|invalid api key|oauth token (has )?expired|please run \/login|not logged in|invalid bearer token|401\b|oauth_org_not_allowed)/i;

export function isUsageLimitText(s: string | undefined | null): boolean {
  if (!s) return false;
  const t = s.trim();
  return USAGE_PREFIXES.some((p) => t.startsWith(p) || t.includes(p));
}

export function isAuthText(s: string | undefined | null): boolean {
  return !!s && AUTH_RE.test(s);
}

/** "resets 4:30pm" style hints are not parseable reliably; callers pass resetsAt when known. */
export function normaliseResetsAt(v: number | undefined | null): number | undefined {
  if (typeof v !== "number" || !Number.isFinite(v) || v <= 0) return undefined;
  return v < 1e12 ? v * 1000 : v; // seconds → ms
}
