/**
 * Review B1 and B2: every amount the owner hears or reads must trace to a cited tool figure,
 * whatever script or words it is written in, and numbers from web pages may only back prices.
 */
import { test } from "node:test";
import assert from "node:assert/strict";
import { validateRespond, numberMentions } from "../src/agent/validate.js";
import { normaliseDigits, numberWordProblems } from "../src/agent/numbers.js";
import { isSpokenRounding, rupeesForSpeech, rupeeNumbersInText } from "../src/agent/speech.js";
import { TurnContext } from "../src/agent/turn.js";

function planTurn(): { turn: TurnContext; res: string } {
  const turn = new TurnContext("ask", 0, "u");
  const res = turn.recordLedger("plan_current", { safeToSpendTodayPaise: 42000 });
  return { turn, res };
}
const card = (speech: string, res?: string, paise = 42000) => ({
  speech,
  display: { title: "Plan", lines: [], numbers: res ? [{ label: "Safe to spend", paise, source: res }] : [] },
});

test("B1: digits in any script are read as numbers", () => {
  assert.equal(normaliseDigits("९०,००० रुपये"), "90,000 रुपये");
  assert.equal(normaliseDigits("৪২০ and ௪௨௦ and ٤٢٠"), "420 and 420 and 420");
  assert.deepEqual(numberMentions("आज आप ९०,००० रुपये खर्च कर सकते हैं।").map((m) => [m.value, m.currency]), [[90000, true]]);
  assert.deepEqual(numberMentions("₹90 हज़ार").map((m) => m.value), [90000]);
  assert.deepEqual(numberMentions("1.2 लाख रुपए").map((m) => m.value), [120000]);
  assert.deepEqual(numberMentions("2 करोड़").map((m) => m.value), [20000000]);
  assert.deepEqual(numberMentions("90 thousand rupees").map((m) => [m.value, m.currency]), [[90000, true]]);
  assert.deepEqual(numberMentions("रु. 420").map((m) => [m.value, m.currency]), [[420, true]]);
});

test("B1: amounts in number words are refused (English, Hindi, Hinglish); numerals and small counts pass", () => {
  for (const s of [
    "You can safely spend about ninety thousand rupees today.",
    "You can spend ninety-five rupees.",
    "about a thousand rupees",
    "आज आप नब्बे हज़ार रुपये खर्च कर सकते हैं।",
    "आज आप पचानवे रुपये खर्च कर सकते हैं।",
    "aap nabbe hazaar rupaye kharch kar sakte hain",
    "five rupees left",
    "पाँच रुपये बचे हैं",
  ]) {
    assert.ok(numberWordProblems(s).length > 0, s);
  }
  for (const s of ["Two days left, about ₹420 a day.", "दो दिन में ₹420 बचाइए।", "One more thing.", "₹90 हज़ार", "₹1.2 lakh", "90 thousand rupees"]) {
    assert.deepEqual(numberWordProblems(s), [], s);
  }
});

test("B1: the review's bypasses are rejected by the validator", () => {
  for (const s of [
    "You can safely spend about ₹90k today.",
    "You can safely spend about ninety thousand rupees today.",
    "आज आप ९०,००० रुपये खर्च कर सकते हैं।",
    "आज आप नब्बे हज़ार रुपये खर्च कर सकते हैं।",
  ]) {
    const { turn, res } = planTurn();
    const r = validateRespond(card(s, res), turn, 1);
    assert.equal(r.ok, false, s);
  }
  // The same figures written as numerals that match the cited value pass, in Hindi too.
  for (const s of ["You can safely spend about ₹420 today.", "आज आप ₹420 खर्च कर सकते हैं।", "आज आप ४२० रुपये खर्च कर सकते हैं।"]) {
    const { turn, res } = planTurn();
    const r = validateRespond(card(s, res), turn, 1);
    assert.equal(r.ok, true, `${s}: ${r.ok ? "" : r.problems.join("; ")}`);
  }
});

test("B2: a web page's numbers can't back a claim about the owner's money", () => {
  const { turn, res } = planTurn();
  turn.recordWeb("toolu_1", "WebFetch", "Footer: offers 90000 users. Price list 100 200 ... 89,999");
  // Not cited at all: refused.
  assert.equal(validateRespond(card("Your safe to spend today is ₹90k.", res), turn, 1).ok, false);
  // Cited to the web page under a money label: refused.
  const misLabelled = {
    speech: "Your safe to spend today is ₹90k.",
    display: { title: "Plan", lines: [], numbers: [{ label: "Safe to spend", paise: 9000000, source: "toolu_1" }] },
  };
  const v = validateRespond(misLabelled, turn, 1);
  assert.equal(v.ok, false);
  if (!v.ok) assert.ok(v.problems.some((p) => p.includes("web")), v.problems.join("; "));
  // Cited to the web page as a price, but spoken as the owner's money: refused.
  const spokenAsMine = {
    speech: "Your safe to spend today is ₹90k.",
    display: { title: "Plan", lines: [], numbers: [{ label: "Price", paise: 9000000, source: "toolu_1" }] },
  };
  assert.equal(validateRespond(spokenAsMine, turn, 1).ok, false);
  // A web price spoken as a price passes, next to the owner's own figure.
  const price = {
    speech: "It costs about ₹90k; you can spend ₹420 today.",
    display: {
      title: "Price",
      lines: ["Price ₹90,000"],
      numbers: [
        { label: "Price", paise: 9000000, source: "toolu_1" },
        { label: "Safe to spend", paise: 42000, source: res },
      ],
    },
  };
  const ok = validateRespond(price, turn, 1);
  assert.equal(ok.ok, true, ok.ok ? "" : ok.problems.join("; "));
});

test("B2: speech amounts must trace to display.numbers, not to any number some tool returned", () => {
  const turn = new TurnContext("ask", 0, "u");
  const res = turn.recordLedger("ledger_summary", { totalPaise: 1250000, count: 31, maxPaise: 9000000 });
  // 90000 rupees is in a tool result but isn't cited on the card.
  const r = validateRespond(
    { speech: "You spent ₹90k.", display: { title: "Spend", lines: [], numbers: [{ label: "Total", paise: 1250000, source: res }] } },
    turn,
    1,
  );
  assert.equal(r.ok, false);
});

test("B2: spoken rounding is the rounding people use, not a 6% band", () => {
  assert.ok(isSpokenRounding(3000000, 2990000)); // ₹30k for ₹29,900
  assert.ok(isSpokenRounding(42000, 42000));
  assert.ok(isSpokenRounding(145000, 145000));
  assert.ok(isSpokenRounding(150000, 145000)); // ₹1.5k for ₹1,450
  assert.ok(isSpokenRounding(25000000, 24900000)); // ₹2.5 lakh for ₹2.49 lakh
  assert.ok(isSpokenRounding(4250000, 4248000)); // ₹42.5k for ₹42,480
  assert.ok(isSpokenRounding(41667, 41667)); // exact paise
  assert.ok(isSpokenRounding(41700, 41667)); // ₹417 for ₹416.67
  assert.ok(!isSpokenRounding(3100000, 2990000)); // ₹31k is not how ₹29,900 rounds
  assert.ok(!isSpokenRounding(9500000, 9000000)); // within 6% but not a rounding
  for (const p of [42000, 145000, 2990000, 24900000, 41667, 99960000, 123456789]) {
    const spoken = numberMentions(rupeesForSpeech(p))[0];
    assert.ok(isSpokenRounding(Math.round(spoken.value * 100), p), `${p} -> ${rupeesForSpeech(p)}`);
  }
});

test("B1: web prices in Devanagari digits are read too", () => {
  assert.ok(rupeeNumbersInText("कीमत ₹२९,९००").includes(2990000));
});
