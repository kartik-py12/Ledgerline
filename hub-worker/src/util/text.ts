/**
 * Text hygiene for anything that came from outside the worker (payee names, web pages,
 * the model's own notes). The goal is containment, not prettiness: strip control and
 * bidi-override characters, collapse whitespace, cap length.
 */

// C0/C1 controls, zero-width and bidi override/isolate characters.
const CONTROL_RE = /[\u0000-\u001f\u007f-\u009f\u200b-\u200f\u202a-\u202e\u2066-\u2069\ufeff]/g;

export function stripControl(s: string): string {
  return s.replace(CONTROL_RE, " ");
}

/** Single line, control chars removed, whitespace collapsed, at most `max` characters. */
export function cleanLine(s: unknown, max: number): string {
  if (typeof s !== "string") return "";
  const t = stripControl(s).replace(/\s+/g, " ").trim();
  return t.length > max ? t.slice(0, Math.max(0, max - 1)).trimEnd() + "…" : t;
}

/** Looks like a UPI VPA (handle@psp). Never allowed into the replica. */
export const VPA_RE = /[a-z0-9._-]{2,}@[a-z][a-z0-9]{1,}/i;
/** Runs of 6+ digits (account numbers, UTRs, phone numbers), allowing spaces/dashes inside. */
export const LONG_DIGITS_RE = /\d(?:[\s-]?\d){5,}/;
/** Masked account fragments such as XX1234 or ****1234. */
export const MASKED_ACCOUNT_RE = /(?:x{2,}|\*{2,})\s?\d{3,}/i;

/** Redacts identifiers that §9 says must never reach the Mac. */
export function redactIdentifiers(s: string): string {
  return s
    .replace(new RegExp(VPA_RE.source, "gi"), "[redacted]")
    .replace(new RegExp(MASKED_ACCOUNT_RE.source, "gi"), "[redacted]")
    .replace(new RegExp(LONG_DIGITS_RE.source, "g"), "[redacted]");
}

/** Normalises a question for coalescing (same question from phone and watch). */
export function normaliseQuestion(s: string): string {
  return stripControl(s)
    .toLowerCase()
    .replace(/[^\p{L}\p{N}\s]/gu, " ")
    .replace(/\s+/g, " ")
    .trim();
}

export function wordCount(s: string): number {
  const t = s.trim();
  return t ? t.split(/\s+/).length : 0;
}

export function sentenceCount(s: string): number {
  const parts = s
    .split(/(?<=[.!?।])\s+/)
    .map((p) => p.trim())
    .filter((p) => /[\p{L}\p{N}]/u.test(p));
  return parts.length;
}
