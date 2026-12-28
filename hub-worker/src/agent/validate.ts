/**
 * The answer contract (hub-architecture.md §6.7) and its validator.
 *
 * Strict schema, then provenance: every amount the card or the speech mentions must trace to a
 * tool result recorded in *this* turn (numbers[].paise exactly, in the result it cites; amounts
 * in text as an exact value or its spoken rounding). Sources must be this turn's search results;
 * proposals must have been made in this turn.
 *
 * The first attempts are strict: problems go back to the model as a tool error so it fixes them.
 * The final attempt is lenient: untraceable items are dropped and the card is marked unverified,
 * so the user still gets an answer that contains only checked numbers.
 */
import { z } from "zod";
import { cleanLine } from "../util/text.js";
import { isRoundingOf, speechProblems, trimSpeech } from "./speech.js";
import { normaliseUrl, type AnswerCard, type TurnContext } from "./turn.js";

export const RESPOND_MAX_ATTEMPTS = 3;
export const UNVERIFIED_SPEECH = "I couldn't double-check the numbers for that, so I've left them off. The card shows what I could verify.";

export const RespondShape = {
  speech: z.string().min(1).max(400).describe("What the watch or phone says aloud: at most 2 sentences and 35 words, amounts rounded (₹30k, ₹420), no lists, no links, no markdown."),
  display: z
    .object({
      title: z.string().min(1).max(40),
      lines: z.array(z.string().max(60)).max(6).default([]),
      numbers: z
        .array(
          z
            .object({
              label: z.string().min(1).max(30),
              paise: z.number().int(),
              source: z.string().min(1).max(64).describe("resultId (res_N) or tool_use id of the tool result in THIS turn that contains this exact paise value"),
            })
            .strict(),
        )
        .max(6)
        .default([]),
    })
    .strict(),
  followUp: z.string().max(120).nullish().describe("At most one short follow-up question."),
  sources: z.array(z.object({ title: z.string().max(120), url: z.string().max(500) }).strict()).max(3).default([]),
  proposals: z.array(z.string().max(64)).max(3).default([]),
};
export const RespondSchema = z.object(RespondShape).strict();
export type RespondInput = z.infer<typeof RespondSchema>;

export type ValidateResult = { ok: true; card: AnswerCard } | { ok: false; problems: string[] };

/** Numbers below this are treated as small counts and need no citation ("2 days", "one"). */
const FREE_NUMBER_MAX = 12;

interface Mention {
  raw: string;
  /** Value as written (rupees when a currency marker is present). */
  value: number;
  currency: boolean;
}

/** Every number written in a text, with k / lakh / crore multipliers applied. */
export function numberMentions(s: string): Mention[] {
  const out: Mention[] = [];
  const re = /(₹|\bRs\.?\s?|\bINR\s?)?(\d[\d,]*(?:\.\d+)?)\s?(k|K|lakhs?|lac|L\b|cr\b|crores?)?(\s?(?:rupees|rs\b|inr\b))?/gi;
  for (const m of s.matchAll(re)) {
    const n = Number(m[2].replace(/,/g, ""));
    if (!Number.isFinite(n)) continue;
    const u = (m[3] ?? "").toLowerCase();
    const mult = u === "k" ? 1e3 : u.startsWith("lakh") || u === "lac" || u === "l" ? 1e5 : u.startsWith("cr") ? 1e7 : 1;
    out.push({ raw: m[0].trim(), value: n * mult, currency: !!(m[1] || m[4]) });
  }
  return out;
}

/** True when a written number is traceable to this turn's tool results (or is harmless). */
export function mentionTraceable(m: Mention, verified: Set<number>): boolean {
  const v = m.value;
  if (!m.currency) {
    if (Number.isInteger(v) && v <= FREE_NUMBER_MAX) return true;
    if (Number.isInteger(v) && v >= 1900 && v <= 2100) return true; // years
  }
  // As rupees → paise, exact or a spoken rounding.
  if (isRoundingOf(Math.round(v * 100), verified)) return true;
  // As a raw value (counts, days, percentages from a tool).
  if (!m.currency && isRoundingOf(Math.round(v), verified, 0.06)) return true;
  return false;
}

function untracedIn(text: string, verified: Set<number>): string[] {
  return numberMentions(text)
    .filter((m) => !mentionTraceable(m, verified))
    .map((m) => m.raw);
}

export function validateRespond(raw: unknown, turn: TurnContext, attempt: number): ValidateResult {
  const final = attempt >= RESPOND_MAX_ATTEMPTS;
  const parsed = RespondSchema.safeParse(raw);
  if (!parsed.success) {
    const problems = parsed.error.issues.slice(0, 6).map((i) => `${i.path.join(".") || "input"}: ${i.message}`);
    if (!final) return { ok: false, problems };
    return lenientFromRaw(raw, turn);
  }
  const r = parsed.data;
  const verified = turn.allValues();
  const problems: string[] = [];

  for (const p of speechProblems(r.speech)) problems.push(p);
  const speechBad = untracedIn(r.speech, verified);
  if (speechBad.length) problems.push(`speech mentions numbers no tool returned this turn: ${speechBad.join(", ")}`);

  const titleBad = untracedIn(r.display.title, verified);
  if (titleBad.length) problems.push(`title mentions untraceable numbers: ${titleBad.join(", ")}`);
  r.display.lines.forEach((l, i) => {
    const bad = untracedIn(l, verified);
    if (bad.length) problems.push(`display.lines[${i}] mentions untraceable numbers: ${bad.join(", ")}`);
  });

  r.display.numbers.forEach((n, i) => {
    const res = turn.results.get(n.source);
    if (!res) problems.push(`display.numbers[${i}].source ${n.source} is not a tool result from this turn`);
    else if (!res.values.has(n.paise)) problems.push(`display.numbers[${i}].paise ${n.paise} is not in result ${n.source}`);
  });

  if (r.followUp) {
    if ((r.followUp.match(/\?/g) ?? []).length > 1) problems.push("followUp must be one question");
    const bad = untracedIn(r.followUp, verified);
    if (bad.length) problems.push(`followUp mentions untraceable numbers: ${bad.join(", ")}`);
  }

  r.sources.forEach((s, i) => {
    const n = normaliseUrl(s.url);
    if (!n || !turn.searchUrls.has(n)) problems.push(`sources[${i}] is not a WebSearch result from this turn`);
  });
  r.proposals.forEach((p, i) => {
    if (!turn.proposals.has(p)) problems.push(`proposals[${i}] ${p} was not proposed in this turn`);
  });

  if (!problems.length) return { ok: true, card: toCard(r, false) };
  if (!final) return { ok: false, problems };
  return { ok: true, card: lenient(r, turn, verified) };
}

function toCard(r: RespondInput, unverified: boolean): AnswerCard {
  return {
    speech: cleanLine(r.speech, 400),
    display: {
      title: cleanLine(r.display.title, 40),
      lines: r.display.lines.map((l) => cleanLine(l, 60)).filter(Boolean),
      numbers: r.display.numbers.map((n) => ({ label: cleanLine(n.label, 30), paise: n.paise, source: n.source })),
    },
    followUp: r.followUp ? cleanLine(r.followUp, 120) : null,
    sources: r.sources.map((s) => ({ title: cleanLine(s.title, 80), url: normaliseUrl(s.url)! })),
    proposals: [...r.proposals],
    unverified,
  };
}

function lenient(r: RespondInput, turn: TurnContext, verified: Set<number>): AnswerCard {
  let dropped = false;
  const keep = <T>(xs: T[], ok: (x: T) => boolean): T[] => {
    const out = xs.filter(ok);
    if (out.length !== xs.length) dropped = true;
    return out;
  };
  let speech = trimSpeech(r.speech);
  if (untracedIn(speech, verified).length || !speech) {
    speech = UNVERIFIED_SPEECH;
    dropped = true;
  }
  const title = untracedIn(r.display.title, verified).length ? ((dropped = true), "Here's what I could check") : r.display.title;
  const card = toCard(
    {
      speech,
      display: {
        title,
        lines: keep(r.display.lines, (l) => !untracedIn(l, verified).length),
        numbers: keep(r.display.numbers, (n) => !!turn.results.get(n.source)?.values.has(n.paise)),
      },
      followUp: r.followUp && !untracedIn(r.followUp, verified).length && (r.followUp.match(/\?/g) ?? []).length <= 1 ? r.followUp : null,
      sources: keep(r.sources, (s) => {
        const n = normaliseUrl(s.url);
        return !!n && turn.searchUrls.has(n);
      }),
      proposals: keep(r.proposals, (p) => turn.proposals.has(p)),
    },
    false,
  );
  card.unverified = dropped;
  return card;
}

/** Final attempt with a malformed input: salvage nothing numeric. */
function lenientFromRaw(raw: unknown, turn: TurnContext): ValidateResult {
  const o = (raw && typeof raw === "object" ? raw : {}) as Record<string, any>;
  const verified = turn.allValues();
  const title = typeof o.display?.title === "string" && !untracedIn(o.display.title, verified).length ? cleanLine(o.display.title, 40) : "Here's what I could check";
  let speech = typeof o.speech === "string" ? trimSpeech(o.speech) : "";
  if (!speech || untracedIn(speech, verified).length) speech = UNVERIFIED_SPEECH;
  return { ok: true, card: { speech, display: { title, lines: [], numbers: [] }, followUp: null, sources: [], proposals: [], unverified: true } };
}
