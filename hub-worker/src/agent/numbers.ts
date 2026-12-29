/**
 * Reading numbers out of model text, in every form the owner could hear them (review B1).
 *
 * The respond validator (§6.7) promises that every amount the owner hears traces to a tool result.
 * That only holds if the validator sees every amount. So:
 *  - digits in any script (Devanagari ९०, Bengali, Tamil, Arabic-Indic…) are mapped to ASCII first;
 *  - numerals may carry magnitude words in English or Hindi ("90 thousand", "₹90 हज़ार", "1.2 लाख");
 *  - amounts written as number words ("ninety thousand rupees", "नब्बे हज़ार रुपये", "nabbe hazaar")
 *    are refused outright rather than parsed: the model writes amounts as numerals and the phone's
 *    TTS reads them in the owner's language. Small counts in words ("two days", "दो दिन") stay fine.
 */

/** Maps every Unicode decimal digit (\p{Nd}) to its ASCII digit. Built once from the Unicode data. */
const DIGIT_VALUE: Map<number, number> = (() => {
  const out = new Map<number, number>();
  const nd = /\p{Nd}/u;
  let runStart = -1;
  for (let cp = 0x30; cp <= 0x1fbff; cp++) {
    if (cp >= 0xd800 && cp <= 0xdfff) continue;
    if (nd.test(String.fromCodePoint(cp))) {
      if (runStart < 0) runStart = cp;
      if (cp >= 0x80) out.set(cp, (cp - runStart) % 10);
    } else runStart = -1;
  }
  return out;
})();

/** NFKC, then every decimal digit in any script as ASCII. */
export function normaliseDigits(s: string): string {
  let out = "";
  for (const ch of s.normalize("NFKC")) {
    const v = DIGIT_VALUE.get(ch.codePointAt(0)!);
    out += v === undefined ? ch : String(v);
  }
  return out;
}

/** Devanagari spelling variants folded: nukta dropped, chandrabindu as anusvara, lower case. */
function foldWord(w: string): string {
  return w.normalize("NFC").replace(/\u093c/g, "").replace(/\u0901/g, "\u0902").toLowerCase();
}

/** Letters (any script) with combining marks. A word boundary is "not one of these". */
const L = "\\p{L}\\p{M}";
const NOT_WORD_BEFORE = `(?<![${L}\\p{N}])`;
const NOT_WORD_AFTER = `(?![${L}\\p{N}])`;

const MAGNITUDES: Record<string, number> = {
  k: 1e3,
  thousand: 1e3,
  thousands: 1e3,
  hundred: 1e2,
  hundreds: 1e2,
  lakh: 1e5,
  lakhs: 1e5,
  lac: 1e5,
  lacs: 1e5,
  l: 1e5,
  cr: 1e7,
  crore: 1e7,
  crores: 1e7,
  million: 1e6,
  mn: 1e6,
  billion: 1e9,
  bn: 1e9,
  sau: 1e2,
  hazaar: 1e3,
  hazar: 1e3,
  hajar: 1e3,
  hajaar: 1e3,
  karod: 1e7,
  karor: 1e7,
  "सौ": 1e2,
  "हजार": 1e3,
  "लाख": 1e5,
  "करोड": 1e7,
};
const CURRENCY_WORDS = ["rupees", "rupee", "rs", "inr", "rupaye", "rupaiye", "rupay", "rupiya", "rupaiya", "bucks", "रुपये", "रुपए", "रुपया", "रुपयों", "रुपयो", "रु", "रू"];
const CURRENCY_PREFIX = "₹|rs\\.?|inr|रु\\.?|रू\\.?";

const MAG_ALT = Object.keys(MAGNITUDES)
  .sort((a, b) => b.length - a.length)
  .map((k) => k.replace(/\./g, "\\."))
  .join("|");
const CUR_ALT = CURRENCY_WORDS.sort((a, b) => b.length - a.length).join("|");

/** One number as written, magnitude applied. `value` is rupees when `currency` is true. */
export interface Mention {
  raw: string;
  value: number;
  currency: boolean;
  /** Character offset of the mention in the normalised text. */
  index: number;
}

const MENTION_RE = new RegExp(
  `(?:${NOT_WORD_BEFORE}(${CURRENCY_PREFIX})\\s?)?(\\d[\\d,]*(?:\\.\\d+)?)(?:\\s?(${MAG_ALT})${NOT_WORD_AFTER})?(?:\\s?(${CUR_ALT})${NOT_WORD_AFTER})?`,
  "giu",
);

/** Every numeral in a text (any script), with English/Hindi magnitude words applied. */
export function numberMentions(text: string): Mention[] {
  const s = foldText(text);
  const out: Mention[] = [];
  for (const m of s.matchAll(MENTION_RE)) {
    const n = Number(m[2].replace(/,/g, ""));
    if (!Number.isFinite(n)) continue;
    const mult = m[3] ? (MAGNITUDES[m[3].toLowerCase()] ?? 1) : 1;
    out.push({ raw: m[0].trim(), value: n * mult, currency: !!(m[1] || m[4]), index: m.index ?? 0 });
  }
  return out;
}

/** Digits to ASCII and Devanagari variants folded, so one set of patterns reads every form. */
export function foldText(text: string): string {
  return normaliseDigits(text).replace(/\u093c/g, "").replace(/\u0901/g, "\u0902");
}

const EN_UNITS = ["zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen"];
const EN_TENS: Record<string, number> = { twenty: 20, thirty: 30, forty: 40, fourty: 40, fifty: 50, sixty: 60, seventy: 70, eighty: 80, ninety: 90 };
/** Hindi 1–99 in Devanagari (folded spellings), with common variants. */
const HI_NUMBERS: Record<string, number> = {};
[
  "एक", "दो", "तीन", "चार", "पांच", "छह", "सात", "आठ", "नौ", "दस",
  "ग्यारह", "बारह", "तेरह", "चौदह", "पंद्रह", "सोलह", "सत्रह", "अठारह", "उन्नीस", "बीस",
  "इक्कीस", "बाईस", "तेईस", "चौबीस", "पच्चीस", "छब्बीस", "सत्ताईस", "अट्ठाईस", "उनतीस", "तीस",
  "इकतीस", "बत्तीस", "तैंतीस", "चौंतीस", "पैंतीस", "छत्तीस", "सैंतीस", "अडतीस", "उनतालीस", "चालीस",
  "इकतालीस", "बयालीस", "तैंतालीस", "चवालीस", "पैंतालीस", "छियालीस", "सैंतालीस", "अडतालीस", "उनचास", "पचास",
  "इक्यावन", "बावन", "तिरेपन", "चौवन", "पचपन", "छप्पन", "सत्तावन", "अट्ठावन", "उनसठ", "साठ",
  "इकसठ", "बासठ", "तिरसठ", "चौंसठ", "पैंसठ", "छियासठ", "सडसठ", "अडसठ", "उनहत्तर", "सत्तर",
  "इकहत्तर", "बहत्तर", "तिहत्तर", "चौहत्तर", "पचहत्तर", "छिहत्तर", "सतहत्तर", "अठहत्तर", "उन्यासी", "अस्सी",
  "इक्यासी", "बयासी", "तिरासी", "चौरासी", "पचासी", "छियासी", "सत्तासी", "अट्ठासी", "नवासी", "नब्बे",
  "इक्यानवे", "बानवे", "तिरानवे", "चौरानवे", "पचानवे", "छियानवे", "सत्तानवे", "अट्ठानवे", "निन्यानवे",
].forEach((w, i) => (HI_NUMBERS[foldWord(w)] = i + 1));
for (const [w, v] of Object.entries({ "पन्द्रह": 15, "छः": 6, "छे": 6, "छै": 6, "अड़तीस": 38, "अड़तालीस": 48, "सड़सठ": 67, "अड़सठ": 68 })) HI_NUMBERS[foldWord(w)] = v;
/** Romanised Hindi (Hinglish). Ambiguous spellings that are common words ("saath" = with) are left out. */
const HINGLISH: Record<string, number> = {
  ek: 1, teen: 3, chaar: 4, char: 4, paanch: 5, panch: 5, chhe: 6, chhah: 6, aath: 8, nau: 9,
  gyarah: 11, baarah: 12, barah: 12, terah: 13, chaudah: 14, pandrah: 15, solah: 16, satrah: 17, atharah: 18,
  unnees: 19, bees: 20, pachees: 25, pachchees: 25, pachis: 25, tees: 30, chalis: 40, chaalis: 40, chaalees: 40,
  pachas: 50, pachaas: 50, sattar: 70, assi: 80, assee: 80, nabbe: 90, nabbey: 90,
};

function numberWordValue(word: string): number | undefined {
  const w = foldWord(word);
  const i = EN_UNITS.indexOf(w);
  if (i >= 0) return i;
  return EN_TENS[w] ?? HI_NUMBERS[w] ?? HINGLISH[w];
}

const FREE_WORD_MAX = 12;
/** Short magnitude forms that are ordinary letters or words on their own. */
const ABBREVIATIONS = new Set(["k", "l", "cr", "mn", "bn"]);
const WORD_RE = new RegExp(`[${L}]+`, "gu");
const CURRENCY_AFTER_RE = new RegExp(`^[\\s-]*(?:${CUR_ALT})${NOT_WORD_AFTER}`, "iu");
const CURRENCY_BEFORE_RE = new RegExp(`(?:${CURRENCY_PREFIX})\\s*$`, "iu");
const NUMERAL_BEFORE_RE = /\d(?:\.\d+)?\s?$/;

/**
 * Amounts written in words instead of numerals. Refused because they can't be checked against
 * tool results with any confidence: a magnitude word without a numeral ("ninety thousand",
 * "नब्बे हज़ार", "a lakh"), a number word above 12, or any number word next to a currency word.
 */
export function numberWordProblems(text: string): string[] {
  const s = foldText(text);
  const found: string[] = [];
  for (const m of s.matchAll(WORD_RE)) {
    const word = m[0];
    const at = m.index ?? 0;
    const before = s.slice(0, at);
    const after = s.slice(at + word.length);
    const w = foldWord(word);
    // Magnitude words are fine right after a numeral ("90 thousand", "₹1.2 लाख"); "k"/"l"/"cr"
    // only ever count as magnitudes there.
    if (w in MAGNITUDES && !ABBREVIATIONS.has(w) && !NUMERAL_BEFORE_RE.test(before)) {
      found.push(word);
      continue;
    }
    const v = numberWordValue(word);
    if (v === undefined) continue;
    if (v > FREE_WORD_MAX || CURRENCY_AFTER_RE.test(after) || CURRENCY_BEFORE_RE.test(before)) found.push(word);
  }
  return found.length ? [`amounts must be written as numerals (e.g. ₹90k, ₹90 हज़ार), not words: ${[...new Set(found)].join(", ")}`] : [];
}
