/** Review B7: a proposal's amount must come from the specific ledger result it cites. */
import { test } from "node:test";
import assert from "node:assert/strict";
import { FakeRuntime, fakeWeb } from "./fakes/fakeRuntime.js";
import { harness, syncSeed, PHONE } from "./helpers.js";

test("B7: propose amounts trace to the cited ledger result, never to web pages, timestamps or counts", async () => {
  const web = fakeWeb();
  web.results["glasses price"] = [{ title: "Shop", url: "https://shop.example.in/g", snippet: "" }];
  web.pages["https://shop.example.in/g"] = "Price ₹29,900. Join 50,000 happy buyers.";
  const rt = new FakeRuntime({ web });
  const tried: Record<string, any> = {};
  rt.script(async (c) => {
    const goals = await c.ledger("goals_list");
    const plan = await c.ledger("plan_current");
    await c.call("WebSearch", { query: "glasses price" });
    const page = await c.call("WebFetch", { url: "https://shop.example.in/g" });
    void page;
    const pageId = "toolu_4"; // the WebFetch call above
    // 5,000,000 paise (₹50,000) only appears on the web page.
    tried.fromWeb = await c.ledger("propose", { kind: "goal_contribution", payload: { goalId: "g1", amountPaise: 5000000 }, title: "Save", source: pageId });
    // The safe-to-spend figure, but cited to the goals result, which doesn't contain it.
    tried.wrongResult = await c.ledger("propose", { kind: "goal_contribution", payload: { goalId: "g1", amountPaise: plan.plan.safeToSpendTodayPaise }, title: "Save", source: goals.resultId });
    // No source at all.
    tried.noSource = await c.ledger("propose", { kind: "goal_contribution", payload: { goalId: "g1", amountPaise: plan.plan.saveTodayPaise }, title: "Save" });
    // Right: the plan's save-today figure, cited to the plan result.
    tried.ok = await c.ledger("propose", { kind: "goal_contribution", payload: { goalId: "g1", amountPaise: plan.plan.saveTodayPaise }, title: "Save today's amount", source: plan.resultId });
    // Kinds without an amount need no source.
    tried.tag = await c.ledger("propose", { kind: "wish_bucket", payload: { wishId: "w1", lane: "SOMEDAY" }, title: "Later" });
    await c.respond({ speech: "Done.", display: { title: "Ideas", lines: [], numbers: [] }, followUp: null, sources: [], proposals: [tried.ok.proposalId, tried.tag.proposalId].filter(Boolean) });
  });
  const h = await harness(rt, { cfg: { caps: { maxTurnsPerAsk: 12 } as any } });
  try {
    await syncSeed(h);
    h.deliver(PHONE, { t: "ledger.ask", id: "p1", text: "help me save", mode: "text" });
    await h.waitFor((m) => (m.msg.t === "ledger.answer" || m.msg.t === "ledger.ask.failed") && m.msg.id === "p1");
    assert.match(tried.fromWeb.error ?? "", /ledger result/, JSON.stringify(tried.fromWeb));
    assert.match(tried.wrongResult.error ?? "", /not in result/, JSON.stringify(tried.wrongResult));
    assert.match(tried.noSource.error ?? "", /source/, JSON.stringify(tried.noSource));
    assert.ok(tried.ok.proposalId, JSON.stringify(tried.ok));
    assert.ok(tried.tag.proposalId, JSON.stringify(tried.tag));
  } finally {
    await h.cleanup();
  }
});
