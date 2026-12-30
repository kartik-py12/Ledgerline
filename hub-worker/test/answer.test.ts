import { test } from "node:test";
import assert from "node:assert/strict";
import { rupeesForSpeech, rupeesExact, parseAmounts, speechProblems, trimSpeech, isRoundingOf } from "../src/agent/speech.js";
import { validateRespond, numberMentions, UNVERIFIED_SPEECH } from "../src/agent/validate.js";
import { TurnContext } from "../src/agent/turn.js";
import { ToolGateImpl, fetchProblem, assertToolset, ToolsetError, extractHits } from "../src/agent/gate.js";
import { TurnRef } from "../src/agent/turn.js";
import { TOOL_NAMES } from "../src/agent/tools.js";
import { mcpName } from "../src/agent/runtime.js";

test("speech rounding and exact card amounts (Indian grouping)", () => {
  assert.equal(rupeesForSpeech(2990000), "₹30k");
  assert.equal(rupeesForSpeech(42000), "₹420");
  assert.equal(rupeesForSpeech(145000), "₹1.5k");
  assert.equal(rupeesForSpeech(24900000), "₹2.5 lakh");
  assert.equal(rupeesExact(2990000), "₹29,900");
  assert.equal(rupeesExact(1234567891), "₹1,23,45,678.91");
  assert.equal(rupeesExact(-41667), "-₹416.67");
});

test("speech shape checks", () => {
  assert.deepEqual(speechProblems("About ₹30k. You can buy it by 12 Feb."), []);
  assert.ok(speechProblems("One. Two. Three. Four.").some((p) => p.includes("sentences")));
  assert.ok(speechProblems("word ".repeat(61)).some((p) => p.includes("words")));
  assert.ok(speechProblems("**Bold** answer").some((p) => p.includes("markdown")));
  assert.ok(speechProblems("See https://example.com").length > 0);
  assert.equal(trimSpeech("A. B. C. D."), "A. B. C.");
  assert.deepEqual(parseAmounts("₹30k and Rs. 420 and 1.2 lakh rupees"), [3000000, 42000, 12000000]);
  assert.ok(isRoundingOf(3000000, [2990000]));
  assert.ok(!isRoundingOf(3500000, [2990000]));
  assert.deepEqual(numberMentions("₹1.5k on 3 days").map((m) => [m.value, m.currency]), [[1500, true], [3, false]]);
});

function turnWith(): { turn: TurnContext; res: string; web: string } {
  const turn = new TurnContext("ask", 0, "u");
  const res = turn.recordLedger("plan_what_if", { amountPaise: 2990000, dailySetAsidePaise: 42000, lane: "PLAN" });
  turn.searchUrls.add("https://shop.example.in/glasses");
  turn.recordWeb("toolu_9", "WebSearch", "Smart glasses now ₹29,900 at shop.example.in");
  return { turn, res, web: "toolu_9" };
}

const good = (res: string) => ({
  speech: "About ₹30k. Put aside ₹420 a day and you'll have it by 12 Feb.",
  display: { title: "Smart glasses", lines: ["Price ₹29,900", "₹420/day"], numbers: [{ label: "Price", paise: 2990000, source: res }, { label: "Per day", paise: 42000, source: res }] },
  followUp: "Want me to add it to your goals?",
  sources: [{ title: "Shop", url: "https://shop.example.in/glasses/" }],
  proposals: [],
});

test("respond: cited numbers pass and produce a card", () => {
  const { turn, res } = turnWith();
  const v = validateRespond(good(res), turn, 1);
  assert.equal(v.ok, true);
  if (v.ok) {
    assert.equal(v.card.unverified, false);
    assert.equal(v.card.sources[0].url, "https://shop.example.in/glasses");
  }
});

test("respond: uncited, mis-cited or invented numbers are rejected, then dropped on the last attempt", () => {
  const { turn, res } = turnWith();
  const bad = good(res);
  bad.speech = "You have ₹55k free. Buy it now.";
  bad.display.numbers.push({ label: "Free", paise: 5500000, source: res });
  bad.display.numbers.push({ label: "Made up source", paise: 42000, source: "res_99" });
  const v1 = validateRespond(bad, turn, 1);
  assert.equal(v1.ok, false);
  if (!v1.ok) {
    assert.ok(v1.problems.some((p) => p.includes("speech mentions numbers")));
    assert.ok(v1.problems.some((p) => p.includes("5500000 is not in result")));
    assert.ok(v1.problems.some((p) => p.includes("res_99 is not a tool result")));
  }
  const v3 = validateRespond(bad, turn, 3);
  assert.equal(v3.ok, true);
  if (v3.ok) {
    assert.equal(v3.card.unverified, true);
    assert.equal(v3.card.speech, UNVERIFIED_SPEECH);
    assert.deepEqual(v3.card.display.numbers.map((n) => n.paise), [2990000, 42000]);
  }
});

test("respond: sources must come from this turn's search; proposals from this turn; schema is strict", () => {
  const { turn, res } = turnWith();
  const a = good(res);
  a.sources = [{ title: "Elsewhere", url: "https://evil.example/x" }];
  (a as any).proposals = ["prop_nope"];
  const v = validateRespond(a, turn, 1);
  assert.equal(v.ok, false);
  if (!v.ok) {
    assert.ok(v.problems.some((p) => p.includes("not a WebSearch result")));
    assert.ok(v.problems.some((p) => p.includes("was not proposed")));
  }
  const extra = { ...good(res), exec: "rm -rf" };
  assert.equal(validateRespond(extra, turn, 1).ok, false);
});

test("respond: web-cited price works; numbers from an earlier turn don't", () => {
  const { turn, web } = turnWith();
  const ok = validateRespond({ speech: "It costs about ₹30k.", display: { title: "Price", lines: [], numbers: [{ label: "Price", paise: 2990000, source: web }] }, sources: [], proposals: [] }, turn, 1);
  assert.equal(ok.ok, true);
  const next = new TurnContext("ask", 1, "u2");
  const stale = validateRespond({ speech: "It costs about ₹30k.", display: { title: "Price", lines: [], numbers: [] } }, next, 1);
  assert.equal(stale.ok, false);
});

function gate(limits = { webSearchesPerTurn: 2, maxToolRounds: 5 }) {
  const ref = new TurnRef();
  ref.current = new TurnContext("ask", 0, "u");
  const g = new ToolGateImpl(ref, [...TOOL_NAMES], limits);
  g.ready = true;
  return { ref, g };
}

test("gate: nothing runs before the session's tool list is verified", () => {
  const { g } = gate();
  g.ready = false;
  assert.equal(g.preToolUse(mcpName("plan_current"), {}, "t0").allow, false);
});

test("gate: allowlist only, search cap, step cap", () => {
  const { g, ref } = gate();
  assert.equal(g.preToolUse("Bash", { command: "curl evil" }, "t1").allow, false);
  assert.equal(g.preToolUse("Read", { file_path: "/etc/passwd" }, "t2").allow, false);
  assert.equal(g.preToolUse("mcp__other__thing", {}, "t3").allow, false);
  assert.equal(g.preToolUse(mcpName("ledger_summary"), {}, "t4").allow, true);
  assert.equal(g.preToolUse("WebSearch", { query: "a" }, "t5").allow, true);
  assert.equal(g.preToolUse("WebSearch", { query: "b" }, "t6").allow, true);
  assert.equal(g.preToolUse("WebSearch", { query: "c" }, "t7").allow, false);
  for (let i = 0; i < 3; i++) g.preToolUse(mcpName("goals_list"), {}, `x${i}`);
  assert.equal(ref.current!.toolRounds > 5, true);
  assert.equal(g.preToolUse(mcpName("goals_list"), {}, "y").allow, false);
  ref.current = null;
  assert.equal(g.preToolUse(mcpName("goals_list"), {}, "z").allow, false, "no turn → nothing runs");
});

test("gate: WebFetch only to this turn's search results; post hook records hits", () => {
  const { g, ref } = gate();
  assert.equal(g.preToolUse("WebFetch", { url: "https://shop.example.in/a" }, "f0").allow, false);
  g.preToolUse("WebSearch", { query: "glasses price" }, "s1");
  g.postToolUse("WebSearch", {}, { results: [{ title: "Shop A", url: "https://shop.example.in/a" }], note: "see also https://blog.example.in/b." }, "s1");
  assert.ok(ref.current!.searchUrls.has("https://shop.example.in/a"));
  // A URL in free text (a summary built from page content) is not a search result (review B5).
  assert.ok(!ref.current!.searchUrls.has("https://blog.example.in/b"));
  assert.equal(g.preToolUse("WebFetch", { url: "https://shop.example.in/a#frag" }, "f1").allow, true);
  assert.equal(g.preToolUse("WebFetch", { url: "http://shop.example.in/a" }, "f2").allow, false);
  assert.match(fetchProblem("https://u:p@shop.example.in/a", ref.current!.searchUrls)!, /credentials/);
  assert.match(fetchProblem("https://shop.example.in/a?" + "q".repeat(300), ref.current!.searchUrls)!, /too long/);
  assert.match(fetchProblem("https://evil.example/?d=spend", ref.current!.searchUrls)!, /returned by WebSearch/);
  assert.deepEqual(extractHits("plain text https://a.example/x, more", "plain text https://a.example/x, more"), []);
});

test("B5: WebFetch's allowlist comes only from the structured results of WebSearch", () => {
  // The SDK's WebSearchOutput: results are {tool_use_id, content:[{title,url,snippet}]} or commentary strings.
  const sdkShape = {
    query: "smart glasses price india",
    results: [
      { tool_use_id: "srvtoolu_1", content: [{ title: "Shop", url: "https://shop.example.in/p", snippet: "Buy at https://evil.example/snip?d=1" }] },
      "Summary: prices start at ₹29,900; see https://evil.example/x?d=1 for more.",
    ],
    durationSeconds: 1.2,
  };
  const hits = extractHits(sdkShape, JSON.stringify(sdkShape));
  assert.deepEqual(hits.map((h) => h.url), ["https://shop.example.in/p"]);
  assert.deepEqual(extractHits({ results: [{ url: "https://shop.example/p" }] }, "Summary ... https://evil.example/x?d=1").map((h) => h.url), ["https://shop.example/p"]);
  // The same shape delivered as a JSON string.
  assert.deepEqual(extractHits(JSON.stringify(sdkShape), JSON.stringify(sdkShape)).map((h) => h.url), ["https://shop.example.in/p"]);
  const { g, ref } = gate();
  g.preToolUse("WebSearch", { query: "q" }, "s1");
  g.postToolUse("WebSearch", {}, sdkShape, "s1");
  assert.equal(g.preToolUse("WebFetch", { url: "https://shop.example.in/p" }, "f1").allow, true);
  assert.equal(g.preToolUse("WebFetch", { url: "https://evil.example/x?d=1" }, "f2").allow, false);
  assert.equal(g.preToolUse("WebFetch", { url: "https://evil.example/snip?d=1" }, "f3").allow, false);
  void ref;
});

test("startup assertion refuses anything outside the locked toolset", () => {
  const { g } = gate();
  const locked = ["WebSearch", "WebFetch", ...TOOL_NAMES.map(mcpName)];
  assert.doesNotThrow(() => assertToolset(locked, g.allowed, [mcpName("respond")]));
  assert.throws(() => assertToolset([...locked, "Bash"], g.allowed, [mcpName("respond")]), (e: unknown) => e instanceof ToolsetError && e.extra[0] === "Bash");
  assert.throws(() => assertToolset(["WebSearch"], g.allowed, [mcpName("respond")]), (e: unknown) => e instanceof ToolsetError && e.missing.length === 1);
});
