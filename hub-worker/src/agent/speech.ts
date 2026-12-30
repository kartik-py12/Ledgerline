/**
 * Shaping answers for speech (§7): three sentences, ≤60 words, rounded amounts, no markdown,
 * and parsing of currency amounts so the validator can check them against tool results.
 */
import { sentenceCount, wordCount } from "../util/text.js";
import { foldText } from "./numbers.js";

export const SPEECH_MAX_WORDS = 60;
export const SPEECH_MAX_SENTENCES = 3;

/** "₹420", "₹2.5k", "₹30k", "₹1.2 lakh", "₹3 crore". Rounded the way people say it. */
export function rupeesForSpeech(paise: number): string {
  const r = Math.abs(paise) / 100;
  const sign = paise < 0 ? "minus " : "";
  const trim = (n: number) => (Number.isInteger(n) ? String(n) : n.toFixed(1).replace(/\.0$/, ""));
  if (r < 100) return `${sign}₹${Math.round(r)}`;
  if (r < 1000) return `${sign}₹${Math.round(r / 10) * 10}`;
  if (r < 10_000) return `${sign}₹${trim(Math.round(r / 100) / 10)}k`;
  if (r < 100_000) return `${sign}₹${Math.round(r / 1000)}k`;
  if (r < 10_000_000) return `${sign}₹${trim(Math.round(r / 10_000) / 10)} lakh`;
  return `${sign}₹${trim(Math.round(r / 1_000_000) / 10)} crore`;
}

/** Exact display form for cards: "₹29,900" (Indian grouping), "₹416.67" when paise matter. */
export function rupeesExact(paise: number): string {
  const neg = paise < 0;
  const abs = Math.abs(paise);
  const whole = Math.floor(abs / 100);
  const frac = abs % 100;
  const s = String(whole);
  const last3 = s.slice(-3);
  const rest = s.slice(0, -3).replace(/\B(?=(\d{2})+(?!\d))/g, ",");
  const grouped = rest ? `${rest},${last3}` : last3;
  return `${neg ? "-" : ""}₹${grouped}${frac ? "." + String(frac).padStart(2, "0") : ""}`;
}

const MD_RE = /(\*\*|__|`|^#{1,6}\s|^\s*[-*•]\s|\[[^\]]*\]\([^)]*\)|https?:\/\/)/m;

export function hasMarkdownOrLinks(s: string): boolean {
  return MD_RE.test(s);
}

export function stripMarkdown(s: string): string {
  return s
    .replace(/\[([^\]]*)\]\([^)]*\)/g, "$1")
    .replace(/https?:\/\/\S+/g, "")
    .replace(/(\*\*|__|`)/g, "")
    .replace(/^#{1,6}\s+/gm, "")
    .replace(/^\s*[-*•]\s+/gm, "")
    .replace(/\s+/g, " ")
    .trim();
}

export function speechProblems(s: string): string[] {
  const out: string[] = [];
  if (!s.trim()) out.push("speech is empty");
  if (wordCount(s) > SPEECH_MAX_WORDS) out.push(`speech has ${wordCount(s)} words; at most ${SPEECH_MAX_WORDS}`);
  if (sentenceCount(s) > SPEECH_MAX_SENTENCES) out.push(`speech has ${sentenceCount(s)} sentences; at most ${SPEECH_MAX_SENTENCES}`);
  if (hasMarkdownOrLinks(s)) out.push("speech must be plain words: no markdown, lists or links");
  return out;
}

/** Cuts to the first three sentences and 60 words; used only on the final, lenient attempt. */
export function trimSpeech(s: string): string {
  const plain = stripMarkdown(s);
  const sentences = plain.split(/(?<=[.!?।])\s+/).filter(Boolean).slice(0, SPEECH_MAX_SENTENCES).join(" ");
  const words = sentences.split(/\s+/);
  if (words.length <= SPEECH_MAX_WORDS) return sentences;
  return words.slice(0, SPEECH_MAX_WORDS).join(" ").replace(/[,;:]$/, "") + ".";
}

/**
 * Currency amounts written in text, in paise: "₹30k", "₹ 29,900", "Rs. 420", "INR 1.2 lakh",
 * "30,000 rupees". Plain numbers without a currency marker are ignored (counts, dates, days).
 */
export function parseAmounts(text: string): number[] {
  const s = foldText(text);
  const out: number[] = [];
  const mult = (unit: string | undefined): number => {
    const u = (unit ?? "").toLowerCase();
    if (u === "k") return 1_000;
    if (u === "l" || u === "lakh" || u === "lakhs" || u === "lac") return 100_000;
    if (u === "cr" || u === "crore" || u === "crores") return 10_000_000;
    return 1;
  };
  const num = (t: string) => Number(t.replace(/,/g, ""));
  const pre = /(?:₹|\bRs\.?|\bINR)\s?(\d[\d,]*(?:\.\d+)?)\s?(k|K|lakhs?|lac|L|cr|crores?)?\b/g;
  for (const m of s.matchAll(pre)) out.push(Math.round(num(m[1]) * mult(m[2]) * 100));
  const post = /(\d[\d,]*(?:\.\d+)?)\s?(k|K|lakhs?|lac|cr|crores?)?\s?(?:rupees|rs\b|inr\b)/gi;
  for (const m of s.matchAll(post)) out.push(Math.round(num(m[1]) * mult(m[2]) * 100));
  return out;
}

/** Every plain number in a text, read as rupees (for web results: "₹29,900", "29900", "29,990.00"). */
export function rupeeNumbersInText(text: string): number[] {
  const s = foldText(text);
  const out = new Set<number>(parseAmounts(s));
  for (const m of s.matchAll(/\d{1,3}(?:,\d{2,3})+(?:\.\d+)?|\d+(?:\.\d+)?/g)) {
    const v = Number(m[0].replace(/,/g, ""));
    if (Number.isFinite(v) && v > 0 && v < 1e11) out.add(Math.round(v * 100));
  }
  return [...out];
}

/** True when a spoken/rounded amount is close enough to a verified value to be its rounding. */
export function isRoundingOf(spokenPaise: number, verified: Iterable<number>, tolerance = 0.06): boolean {
  for (const v of verified) {
    if (v === spokenPaise) return true;
    const a = Math.abs(v);
    if (a === 0) continue;
    if (Math.abs(Math.abs(spokenPaise) - a) <= Math.max(a * tolerance, 100)) return true;
  }
  return false;
}

/**
 * True when `spokenPaise` is `truePaise` exactly or rounded to a whole decimal unit (₹1, ₹10,
 * ₹100, …) no coarser than a tenth of the value: ₹30k for ₹29,900, ₹42.5k for ₹42,480, ₹2.5 lakh
 * for ₹2.49 lakh, ₹417 for ₹416.67. That covers every form rupeesForSpeech produces and the
 * other ways people round, with at most 5% error, and nothing else (review B2: the old 6% band
 * accepted ₹95k for ₹90k).
 */
export function isSpokenRounding(spokenPaise: number, truePaise: number): boolean {
  if (spokenPaise === truePaise) return true;
  const s = Math.abs(spokenPaise);
  const v = Math.abs(truePaise);
  if (v === 0) return false;
  for (let unit = 100; unit <= Math.max(100, v / 10); unit *= 10) {
    if (Math.round(v / unit) * unit === s) return true;
  }
  return false;
}
