/**
 * The answer contract (hub-architecture.md §6.7) and its validator.
 *
 * Strict schema, then provenance: every amount the card or the speech mentions must trace to a
 * tool result recorded in *this* turn: numbers[].paise exactly, in the result it cites; amounts in
 * text (in any script, never as number words) as one of those cited figures or its spoken rounding.
 * Web results back prices only: a web-cited figure needs a price label and can't be spoken as the
 * owner's money (review B1, B2). Sources must be this turn's search results;
 * proposals must have been made in this turn.
 *
 * The first attempts are strict: problems go back to the model as a tool error so it fixes them.
 * The final attempt is lenient: untraceable items are dropped and the card is marked unverified,
 * so the user still gets an answer that contains only checked numbers.
 */
import { z } from "zod";
import { cleanLine } from "../util/text.js";
import { foldText, numberMentions, numberWordProblems } from "./numbers.js";
import { isRoundingOf, isSpokenRounding, speechProblems, trimSpeech } from "./speech.js";
import { normaliseUrl, type AnswerCard, type TurnContext } from "./turn.js";

export const RESPOND_MAX_ATTEMPTS = 3;
export const UNVERIFIED_SPEECH = "I couldn't double-check the numbers for that, so I've left them off. The card shows what I could verify.";

export const RespondShape = {
  speech: z.string().min(1).max(600).describe("What the watch or phone says aloud: at most 3 sentences and 60 words, no lists, no links, no markdown."),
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
              source: z.string().min(1).max(64).describe("\"now\" for a figure from the briefing, or the resultId (res_N) of the tool result in THIS turn that contains this exact paise value"),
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

export { numberMentions } from "./numbers.js";
export type { Mention } from "./numbers.js";

/** A display.numbers entry that checked out against the result it cites. */
interface Cited {
  paise: number;
  origin: "ledger" | "web";
}

/** Labels a web figure may carry: prices of things, never the owner's own money. */
const PRICE_LABEL_RE = /\b(price|prices|priced|cost|costs|mrp|deal|offer|sale|fare|fee|fees|rent|rate|quote|retail|listed|listing)\b|कीमत|दाम|मूल्य|\b(daam|keemat|kimat)\b/i;

/** Words that make an amount a claim about the owner's money (plan, balance, spending, goals). */
const OWN_MONEY_RE =
  /\b(safe|spend|spent|spending|balance|budget|budgets|left|remaining|save|saved|saving|savings|goal|goals|owe|owed|owes|income|salary|earn|earned|available|free|have|has|afford|account|wallet|bank|streak|plan)\b|बचत|बजट|खर्च|बाकी|बचा|बचे|बचाइए|बचाएं|पास|कमाई|सैलरी|लक्ष्य|योजना|\b(kharch|bachat|baaki|bacha|bache|paas|kamai)\b/iu;

/** The few words before a mention, within its clause. */
function leadIn(folded: string, index: number): string {
  const clause = folded.slice(0, index).split(/[.;:!?।,(]|\s[-–—]\s/).pop() ?? "";
  return clause.trim().split(/\s+/).slice(-5).join(" ");
}

/** Problems with the amounts in one piece of text (speech, title, a line, the follow-up). */
function textProblems(text: string, cited: readonly Cited[], ledgerValues: Set<number>): string[] {
  const problems = numberWordProblems(text);
  if (/\b(million|billion|mn|bn)s?\b/i.test(text)) problems.push("amounts use thousand, lakh and crore, never million or billion");
  const folded = foldText(text);
  const untraced: string[] = [];
  const asOwnMoney: string[] = [];
  for (const m of numberMentions(text)) {
    const v = m.value;
    if (!m.currency && Number.isInteger(v) && (v <= FREE_NUMBER_MAX || (v >= 1900 && v <= 2100))) continue; // counts, years
    const paise = Math.round(v * 100);
    const matches = cited.filter((c) => isSpokenRounding(paise, c.paise));
    if (matches.some((c) => c.origin === "ledger")) continue;
    if (matches.length) {
      // Only a web page backs this figure: it may be a price, never the owner's money (§6.9).
      if (OWN_MONEY_RE.test(leadIn(folded, m.index))) asOwnMoney.push(m.raw);
      continue;
    }
    // A plain count, day or percentage from a ledger tool ("31 payments").
    if (!m.currency && isRoundingOf(Math.round(v), ledgerValues, 0.06)) continue;
    untraced.push(m.raw);
  }
  if (untraced.length) problems.push(`mentions numbers that aren't in display.numbers (cited from a tool this turn): ${untraced.join(", ")}`);
  if (asOwnMoney.length) problems.push(`uses a web figure as the owner's money (web figures can only be prices): ${asOwnMoney.join(", ")}`);
  return problems;
}

/** Which display.numbers entries hold up, and why the others don't. */
function checkNumbers(
  numbers: RespondInput["display"]["numbers"],
  turn: TurnContext,
): { cited: Cited[]; ok: boolean[]; problems: string[] } {
  const cited: Cited[] = [];
  const ok: boolean[] = [];
  const problems: string[] = [];
  numbers.forEach((n, i) => {
    const res = turn.results.get(n.source);
    let problem: string | null = null;
    if (!res) problem = `display.numbers[${i}].source ${n.source} is not a tool result from this turn`;
    else if (!res.values.has(n.paise)) problem = `display.numbers[${i}].paise ${n.paise} is not in result ${n.source}`;
    else if (res.origin === "web" && !PRICE_LABEL_RE.test(n.label)) {
      problem = `display.numbers[${i}] cites a web result: web figures can only be prices, labelled as one ("Price")`;
    }
    ok.push(problem === null);
    if (problem) problems.push(problem);
    else cited.push({ paise: n.paise, origin: res!.origin });
  });
  return { cited, ok, problems };
}

/** Values of this turn's ledger results (counts and days the model may repeat as plain numbers). */
function ledgerValues(turn: TurnContext): Set<number> {
  const out = new Set<number>();
  for (const r of turn.results.values()) if (r.origin === "ledger") for (const v of r.values) out.add(v);
  return out;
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
  const ledger = ledgerValues(turn);
  const problems: string[] = [];

  for (const p of speechProblems(r.speech)) problems.push(p);
  const nums = checkNumbers(r.display.numbers, turn);
  problems.push(...nums.problems);
  const where = (label: string, text: string) => textProblems(text, nums.cited, ledger).map((p) => `${label} ${p}`);
  problems.push(...where("speech", r.speech));
  problems.push(...where("title", r.display.title));
  r.display.lines.forEach((l, i) => problems.push(...where(`display.lines[${i}]`, l)));

  if (r.followUp) {
    if ((r.followUp.match(/\?/g) ?? []).length > 1) problems.push("followUp must be one question");
    problems.push(...where("followUp", r.followUp));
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
  return { ok: true, card: lenient(r, turn, ledger) };
}

function toCard(r: RespondInput, unverified: boolean): AnswerCard {
  return {
    speech: cleanLine(r.speech, 600),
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

function lenient(r: RespondInput, turn: TurnContext, ledger: Set<number>): AnswerCard {
  let dropped = false;
  const keep = <T>(xs: T[], ok: (x: T, i: number) => boolean): T[] => {
    const out = xs.filter(ok);
    if (out.length !== xs.length) dropped = true;
    return out;
  };
  const nums = checkNumbers(r.display.numbers, turn);
  const clean = (text: string) => textProblems(text, nums.cited, ledger).length === 0;
  let speech = trimSpeech(r.speech);
  if (!speech || !clean(speech)) {
    speech = UNVERIFIED_SPEECH;
    dropped = true;
  }
  const title = clean(r.display.title) ? r.display.title : ((dropped = true), "Here's what I could check");
  const card = toCard(
    {
      speech,
      display: {
        title,
        lines: keep(r.display.lines, (l) => clean(l)),
        numbers: keep(r.display.numbers, (_n, i) => nums.ok[i]),
      },
      followUp: r.followUp && clean(r.followUp) && (r.followUp.match(/\?/g) ?? []).length <= 1 ? r.followUp : null,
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
  const ledger = ledgerValues(turn);
  const clean = (text: string) => textProblems(text, [], ledger).length === 0;
  const title = typeof o.display?.title === "string" && clean(o.display.title) ? cleanLine(o.display.title, 40) : "Here's what I could check";
  let speech = typeof o.speech === "string" ? trimSpeech(o.speech) : "";
  if (!speech || !clean(speech)) speech = UNVERIFIED_SPEECH;
  return { ok: true, card: { speech, display: { title, lines: [], numbers: [] }, followUp: null, sources: [], proposals: [], unverified: true } };
}
