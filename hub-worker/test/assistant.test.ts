/** The assistant knows the whole ledger, does its own sums, sorts new payments and remembers (all data made up). */
import { test } from "node:test";
import assert from "node:assert/strict";
import { FakeRuntime } from "./fakes/fakeRuntime.js";
import { harness, seedOps, syncSeed, PHONE, T0, FakeClock } from "./helpers.js";
import { calculate } from "../src/agent/briefing.js";

const nothing = { speech: "Nothing new.", display: { title: "Nothing new", lines: [], numbers: [] } };

test("calculate: exact sums, and nothing but sums", () => {
  assert.equal(calculate("1789787 + 1360167 + 41348"), 3191302);
  assert.equal(calculate("(50,000 - 32,000) / 12"), 1500);
  assert.equal(calculate("-3 * -(2 + 1)"), 9);
  for (const bad of ["", "1 +", "2 / 0", "process.exit()", "1; 2", "(1", "1 2", "1e9"]) assert.equal(calculate(bad), null, bad);
});

test("'what is my total?' is answered from the briefing, without a tool call", async () => {
  const rt = new FakeRuntime();
  rt.script(async (c) => {
    const b = JSON.parse(c.text.match(/<briefing[^>]*>\n(.*)\n<\/briefing>/)![1]);
    assert.equal(b.totalBalancePaise, 1500050);
    assert.equal(b.today.spentPaise, 67000);
    assert.equal(b.latestPayments.length, 11);
    const r = await c.respond({ speech: "You have ₹15,000 across your accounts.", display: { title: "Total balance", lines: [], numbers: [{ label: "Total", paise: b.totalBalancePaise, source: "now" }] } });
    assert.ok(!r.isError, JSON.stringify(r));
  });
  const h = await harness(rt, { clock: new FakeClock(T0) });
  try {
    await syncSeed(h);
    const o = h.worker.internals!;
    o.replica.begin(1, 15, false);
    o.replica.apply([
      { seq: 16, op: "upsert", entity: "account", data: { id: "b1", alias: "SBI", kind: "bank", balancePaise: 1000050 } },
      { seq: 17, op: "upsert", entity: "account", data: { id: "b2", alias: "Pot", kind: "wallet", balancePaise: 500000 } },
    ]);
    o.replica.end(17, null, T0, 120);
    h.deliver(PHONE, { t: "ledger.ask", id: "q", text: "What's the total I have?", mode: "voice" });
    const a = await h.waitFor((m) => m.msg.t === "ledger.answer" || m.msg.t === "ledger.ask.failed");
    assert.equal(a.msg.t, "ledger.answer", JSON.stringify(a.msg));
    assert.equal(a.msg.unverified, false);
    assert.equal(a.msg.display.numbers[0].paise, 1500050);
  } finally {
    await h.cleanup();
  }
});

test("new payments: sorted into the owner's categories once, sent until the phone shows them, and only news is told", async () => {
  const rt = new FakeRuntime();
  const reviewed: string[][] = [];
  let answer: any = nothing;
  rt.fallback = async (c) => {
    const list = JSON.parse(c.text.split("The new payments:\n")[1]);
    reviewed.push(list.map((p: any) => p.id));
    const blank = list.filter((p: any) => p.category === null).map((p: any) => p.id);
    if (blank.length) {
      const r = await c.ledger("categorise", { items: [{ id: blank[0], category: "Food & drinks" }, { id: "t1", category: "Food & drinks" }, { id: blank[0], category: "Made up" }] });
      assert.equal(r.saved, 1);
      assert.equal(r.refused.length, 2, "a payment that has a category, and a category that doesn't exist");
    }
    await c.ledger("memory_write", { markdown: "- Chai most mornings" });
    await c.respond(answer);
  };
  const h = await harness(rt);
  try {
    h.connect(PHONE);
    await syncSeed(h);
    const o = h.worker.internals!;
    await o.reviewer.kick();
    assert.equal(reviewed.length, 0, "waits for the owner's categories");
    const first = seedOps().length;
    const add = async (seq: number, data: any) => {
      h.deliver(PHONE, { t: "ledger.sync.begin", id: `b${seq}`, schema: 1, fromSeq: seq - 1 });
      await h.waitFor((m) => m.msg.id === `b${seq}`);
      h.deliver(PHONE, { t: "ledger.ops", ops: [{ seq, op: "upsert", ...data }] });
      h.deliver(PHONE, { t: "ledger.sync.end", seq });
      await h.waitFor((m) => m.msg.t === "ledger.sync.state" && m.msg.done && m.msg.haveSeq === seq);
      await o.reviewer.kick();
    };
    await add(first + 1, { entity: "category", data: { id: "c1", name: "Food & drinks", kind: "SPEND" } });
    assert.equal(reviewed.length, 1);
    await o.reviewer.kick();
    assert.equal(reviewed.length, 1, "nothing new to go through");
    const pay = { id: "n1", ts: T0, amountPaise: 2000, direction: "debit", merchant: "Test Stall", upiId: "stall@okaxis" };
    answer = { speech: "You bought chai twice today.", display: { title: "Second chai", lines: [], numbers: [] } };
    await add(first + 2, { entity: "transaction", data: pay });
    assert.deepEqual(reviewed[1], ["n1"]);
    assert.deepEqual(h.sent.findLast((m) => m.msg.t === "ledger.sync.categories")?.msg.items, [{ id: "n1", category: "Food & drinks" }]);
    assert.ok(h.sent.some((m) => m.msg.t === "insights.push" && m.msg.cards[0].title === "Second chai"));
    assert.equal(await o.notes.markdown(), "- Chai most mornings");
    // The phone's ledger now shows it: stop sending. The same payment isn't gone through twice.
    await add(first + 3, { entity: "transaction", data: { ...pay, category: "Food & drinks" } });
    assert.deepEqual(o.state.get().assigned, {});
    assert.equal(reviewed.length, 2);
    // A new category: only what is still unsorted is looked at again.
    await add(first + 4, { entity: "transaction", data: { ...pay, id: "n2" } });
    await add(first + 5, { entity: "category", data: { id: "c2", name: "Transport", kind: "SPEND" } });
    assert.deepEqual(reviewed.slice(2), [["n2"], ["n2"]]);
  } finally {
    await h.cleanup();
  }
});

test("a review gives way to a question and is done afterwards", async () => {
  const rt = new FakeRuntime();
  let runs = 0;
  rt.fallback = async (c) => {
    if (!c.text.includes("The new payments:")) return void (await c.respond({ speech: "Yes.", display: { title: "Yes", lines: [], numbers: [] } }));
    runs++;
    if (runs === 1) for (let i = 0; i < 5; i++) { await c.ledger("goals_list"); await new Promise((r) => setTimeout(r, 20)); }
    await c.respond(nothing);
  };
  const h = await harness(rt);
  try {
    await syncSeed(h);
    const o = h.worker.internals!;
    o.replica.begin(1, 15, false);
    o.replica.apply([{ seq: 16, op: "upsert", entity: "category", data: { id: "c1", name: "Food & drinks", kind: "SPEND" } }]);
    o.replica.end(16, null, T0, 120);
    const review = o.reviewer.kick();
    await new Promise((r) => setTimeout(r, 30));
    h.deliver(PHONE, { t: "ledger.ask", id: "q", text: "Quick one?", mode: "voice" });
    await h.waitFor((m) => m.msg.t === "ledger.answer" && m.msg.id === "q");
    await review;
    assert.equal(o.state.get().reviewed.length, 0, "an interrupted run counts for nothing");
    await o.reviewer.kick();
    assert.ok(o.state.get().reviewed.length > 0);
  } finally {
    await h.cleanup();
  }
});
