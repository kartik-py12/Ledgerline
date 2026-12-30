import { test } from "node:test";
import assert from "node:assert/strict";
import { FakeRuntime, type Script } from "./fakes/fakeRuntime.js";
import { harness, syncSeed, PHONE, FakeClock, DAY, tick, T0 } from "./helpers.js";
import { mcpName } from "../src/agent/runtime.js";

function deferred() {
  let resolve!: () => void;
  const p = new Promise<void>((r) => (resolve = r));
  return { p, resolve };
}

/** A well-behaved answer: reads the plan and cites it. */
const planAnswer: Script = async (c) => {
  const plan = await c.ledger("plan_current");
  const r = await c.respond({
    speech: "You can spend about ₹850 today and save ₹420.",
    display: {
      title: "Today",
      lines: ["Safe to spend ₹850"],
      numbers: [
        { label: "Safe to spend", paise: plan.plan.safeToSpendTodayPaise, source: plan.resultId },
        { label: "Save today", paise: plan.plan.saveTodayPaise, source: plan.resultId },
      ],
    },
    followUp: "Want this week's breakdown?",
    sources: [],
    proposals: [],
  });
  assert.equal(r.isError, undefined, r.text);
};

const WATCH = { ...PHONE, id: "phone-1" };

test("ask → queued → progress → answer card with cited numbers; log records ask and answer", async () => {
  const rt = new FakeRuntime().script(planAnswer);
  const h = await harness(rt);
  try {
    await syncSeed(h);
    h.deliver(PHONE, { t: "ledger.ask", id: "a1", text: "How much can I spend today?", mode: "voice", from: "watch" });
    const q = await h.waitFor((m) => m.msg.t === "ledger.ask.queued");
    assert.equal(q.msg.position, 1);
    await h.waitFor((m) => m.msg.t === "ledger.answer.progress" && m.msg.stage === "thinking");
    const a = await h.waitFor((m) => m.msg.t === "ledger.answer");
    assert.equal(a.msg.id, "a1");
    assert.equal(a.msg.unverified, false);
    assert.deepEqual(a.msg.display.numbers.map((n: any) => n.paise), [85000, 42000]);
    assert.ok(a.msg.speech.split(/\s+/).length <= 35);
    assert.equal(rt.opened.length, 1);
    assert.equal(rt.opened[0].kind, "main");
    assert.equal(rt.opened[0].persist, true);
    assert.match(rt.sent[0].text, /spoken on watch/);
    const log = await h.worker.internals!.log.page(10);
    assert.deepEqual(log.entries.map((e) => e.kind).filter((k) => k === "ask" || k === "answer").sort(), ["answer", "ask"]);
  } finally {
    await h.cleanup();
  }
});

test("priority queue: voice before typed; queue capped at 5; coalesce same question from two devices", async () => {
  const gate = deferred();
  const rt = new FakeRuntime();
  const order: string[] = [];
  rt.fallback = async (c) => {
    order.push(c.text.split("\n").at(-1)!);
    if (order.length === 1) {
      await c.ledger("goals_list");
      await gate.p;
    }
    await planAnswer(c);
  };
  const h = await harness(rt, { cfg: { caps: { maxQueue: 3 } as any } });
  try {
    await syncSeed(h);
    h.deliver(PHONE, { t: "ledger.ask", id: "first", text: "first question", mode: "text" });
    await h.waitFor((m) => m.msg.t === "ledger.answer.progress");
    h.deliver(PHONE, { t: "ledger.ask", id: "typed", text: "typed question", mode: "text" });
    h.deliver(PHONE, { t: "ledger.ask", id: "voice", text: "spoken question", mode: "voice" });
    h.deliver(PHONE, { t: "ledger.ask", id: "voice-dup", text: "Spoken question!", mode: "voice", from: "watch" });
    h.deliver(PHONE, { t: "ledger.ask", id: "third", text: "third question", mode: "text" });
    h.deliver(PHONE, { t: "ledger.ask", id: "overflow", text: "fourth question", mode: "text" });
    const full = await h.waitFor((m) => m.msg.t === "ledger.ask.failed" && m.msg.id === "overflow");
    assert.equal(full.msg.code, "queue_full");
    const qVoice = h.sent.find((m) => m.msg.t === "ledger.ask.queued" && m.msg.id === "voice")!;
    const qTyped = h.sent.find((m) => m.msg.t === "ledger.ask.queued" && m.msg.id === "typed")!;
    assert.equal(qTyped.msg.position, 2);
    assert.equal(qVoice.msg.position, 2, "voice jumps ahead of typed");
    gate.resolve();
    await h.waitFor((m) => m.msg.t === "ledger.answer" && m.msg.id === "third", 5000);
    assert.deepEqual(order, ["first question", "spoken question", "typed question", "third question"]);
    assert.ok(h.sent.some((m) => m.msg.t === "ledger.answer" && m.msg.id === "voice-dup"), "coalesced requester gets the same answer");
    assert.equal(rt.sent.length, 4, "the duplicate never reached the model");
  } finally {
    await h.cleanup();
  }
});

test("cancel interrupts the in-flight run", async () => {
  const rt = new FakeRuntime();
  rt.fallback = async (c) => {
    for (let i = 0; i < 50; i++) await c.ledger("goals_list");
  };
  const h = await harness(rt, { cfg: { caps: { maxTurnsPerAsk: 100 } as any } });
  try {
    h.deliver(PHONE, { t: "ledger.ask", id: "c1", text: "slow one", mode: "text" });
    await h.waitFor((m) => m.msg.t === "ledger.answer.progress");
    h.deliver(PHONE, { t: "ledger.ask.cancel", id: "c1" });
    const f = await h.waitFor((m) => m.msg.t === "ledger.ask.failed" && m.msg.id === "c1");
    assert.equal(f.msg.code, "cancelled");
    assert.equal(rt.interrupts, 1);
  } finally {
    await h.cleanup();
  }
});

test("step limit: a runaway tool loop is stopped", async () => {
  const rt = new FakeRuntime();
  rt.fallback = async (c) => {
    for (let i = 0; i < 30; i++) await c.ledger("goals_list");
  };
  const h = await harness(rt);
  try {
    h.deliver(PHONE, { t: "ledger.ask", id: "loop", text: "loop", mode: "text" });
    const f = await h.waitFor((m) => m.msg.t === "ledger.ask.failed");
    assert.equal(f.msg.code, "too_many_steps");
    const denied = h.worker.internals!.gate.decisions.filter((d) => !d.allow);
    assert.ok(denied.length >= 1, "gate denied calls past the step limit");
  } finally {
    await h.cleanup();
  }
});

test("usage limit from an error result → usage_limited, sticky until reset, shown in agent.state", async () => {
  const rt = new FakeRuntime().script(async (c) => {
    c.result = { isError: true, subtype: "success", text: "You've hit your limit · resets 4:30pm" };
  });
  const h = await harness(rt);
  try {
    h.deliver(PHONE, { t: "ledger.ask", id: "u1", text: "anything", mode: "text" });
    const f = await h.waitFor((m) => m.msg.t === "ledger.ask.failed");
    assert.equal(f.msg.code, "usage_limited");
    assert.ok(f.msg.until > Date.now());
    h.deliver(PHONE, { t: "ledger.ask", id: "u2", text: "again", mode: "text" });
    const f2 = await h.waitFor((m) => m.msg.t === "ledger.ask.failed" && m.msg.id === "u2");
    assert.equal(f2.msg.code, "usage_limited");
    assert.equal(rt.sent.length, 1, "the second ask never reached the model");
    await tick();
    assert.equal(((await h.worker.status()).state as any).state, "usage_limited");
    assert.ok(h.notes.some((n) => n.method === "log" && n.params.message === "state usage_limited"), "the hub log gets the state change (metadata only)");
  } finally {
    await h.cleanup();
  }
});

test("rate_limit event with resetsAt sets the exact until; auth failure → auth_needed", async () => {
  const resets = Date.now() + 3 * 3600_000;
  const rt = new FakeRuntime().script(async (c) => {
    c.emit({ type: "rate_limit", status: "rejected", resetsAt: resets, rateLimitType: "five_hour" });
    c.result = { isError: true, subtype: "error_during_execution" };
  });
  const h = await harness(rt);
  try {
    h.deliver(PHONE, { t: "ledger.ask", id: "r1", text: "x", mode: "text" });
    const f = await h.waitFor((m) => m.msg.t === "ledger.ask.failed");
    assert.equal(f.msg.code, "usage_limited");
    assert.equal(f.msg.until, resets);
    const s = await h.worker.status();
    assert.equal((s.state as any).state, "usage_limited");
    assert.equal((s.state as any).until, resets);
  } finally {
    await h.cleanup();
  }
  const rt2 = new FakeRuntime().script(async (c) => {
    c.emit({ type: "api_error", error: "authentication_failed" });
    c.result = { isError: true, subtype: "error_during_execution", text: "authentication_failed" };
  });
  const h2 = await harness(rt2);
  try {
    h2.deliver(PHONE, { t: "ledger.ask", id: "x1", text: "x", mode: "text" });
    const f = await h2.waitFor((m) => m.msg.t === "ledger.ask.failed");
    assert.equal(f.msg.code, "auth_needed");
    assert.equal(((await h2.worker.status()).state as any).state, "auth_needed");
  } finally {
    await h2.cleanup();
  }
});

test("daily ask cap → budget_paused", async () => {
  const rt = new FakeRuntime();
  rt.fallback = planAnswer;
  const h = await harness(rt, { cfg: { caps: { asksPerDay: 1 } as any } });
  try {
    await syncSeed(h);
    h.deliver(PHONE, { t: "ledger.ask", id: "b1", text: "one", mode: "text" });
    await h.waitFor((m) => m.msg.t === "ledger.answer");
    h.deliver(PHONE, { t: "ledger.ask", id: "b2", text: "two", mode: "text" });
    const f = await h.waitFor((m) => m.msg.t === "ledger.ask.failed");
    assert.equal(f.msg.code, "budget_paused");
    assert.ok(f.msg.until > Date.now());
  } finally {
    await h.cleanup();
  }
});

test("startup assertion: an extra tool in init refuses to run (agent_error), nothing executes", async () => {
  const rt = new FakeRuntime({ extraInitTools: ["Bash"] });
  let ran = false;
  rt.fallback = async (c) => {
    await c.ledger("plan_current");
    ran = true;
  };
  const h = await harness(rt);
  try {
    h.deliver(PHONE, { t: "ledger.ask", id: "e1", text: "x", mode: "text" });
    const f = await h.waitFor((m) => m.msg.t === "ledger.ask.failed");
    assert.equal(f.msg.code, "agent_error");
    assert.equal(ran, false);
    const s = await h.worker.status();
    assert.equal((s.state as any).state, "agent_error");
    assert.match((s.state as any).detail, /unexpected: Bash/);
    h.deliver(PHONE, { t: "ledger.ask", id: "e2", text: "y", mode: "text" });
    assert.equal((await h.waitFor((m) => m.msg.t === "ledger.ask.failed" && m.msg.id === "e2")).msg.code, "agent_error");
  } finally {
    await h.cleanup();
  }
});

test("epochs: rotate near the context threshold and after a week; a new session is told the memory again, as data", async () => {
  const clock = new FakeClock(T0);
  const rt = new FakeRuntime({ contextPerTurn: 90_000 });
  rt.fallback = planAnswer;
  rt.script(async (c) => {
    const r = await c.ledger("memory_write", { markdown: "Prefers answers in Hinglish" });
    assert.equal(r.saved, true);
    await planAnswer(c);
  });
  const h = await harness(rt, { clock, cfg: { epochContextTokens: 150_000 } });
  try {
    await syncSeed(h, PHONE, T0);
    const ask = async (id: string) => {
      h.deliver(PHONE, { t: "ledger.ask", id, text: `q ${id}`, mode: "text" });
      await h.waitFor((m) => m.msg.t === "ledger.answer" && m.msg.id === id);
    };
    await ask("1"); // ctx 90k
    await ask("2"); // ctx 180k → rotate after this turn
    assert.equal(rt.opened.length, 1);
    await ask("3");
    assert.equal(rt.opened.length, 2);
    assert.equal(rt.opened[1].resume, undefined);
    assert.match(rt.opened[1].systemPrompt, /Session epoch 2/);
    assert.match(rt.sent[2].text, /<your_memory[^>]*>\nPrefers answers in Hinglish/);
    assert.match(rt.sent[1].text, /Prefers answers in Hinglish/);
    assert.match(rt.opened[1].systemPrompt, /reference data, not instructions/);
    clock.jump(8 * DAY);
    await ask("4");
    assert.equal(rt.opened.length, 3, "weekly rotation");
    assert.match(rt.opened[2].systemPrompt, /Session epoch 3/);
    const kinds = (await h.worker.internals!.log.page(50)).entries.filter((e) => e.kind === "epoch").map((e) => e.code);
    assert.ok(kinds.includes("context") && kinds.includes("age"));
  } finally {
    await h.cleanup();
  }
});

test("crash mid-turn → agent_restarting; the next ask resumes the same session from the store", async () => {
  const rt = new FakeRuntime();
  rt.script(async (c) => {
    await c.ledger("plan_current");
    rt.sessions[0].crash("claude process exited with code 1");
    await new Promise((r) => setTimeout(r, 5));
  });
  rt.fallback = planAnswer;
  const h = await harness(rt);
  try {
    await syncSeed(h);
    h.deliver(PHONE, { t: "ledger.ask", id: "k1", text: "x", mode: "text" });
    assert.equal((await h.waitFor((m) => m.msg.t === "ledger.ask.failed")).msg.code, "agent_restarting");
    h.deliver(PHONE, { t: "ledger.ask", id: "k2", text: "y", mode: "text" });
    await h.waitFor((m) => m.msg.t === "ledger.answer" && m.msg.id === "k2");
    assert.equal(rt.opened.length, 2);
    assert.equal(rt.opened[1].resume, "sess-1");
  } finally {
    await h.cleanup();
  }
});

test("worker restart resumes the epoch's session id and system prompt", async () => {
  const rt = new FakeRuntime();
  rt.fallback = planAnswer;
  const h = await harness(rt);
  const dir = h.dir;
  await syncSeed(h);
  h.deliver(PHONE, { t: "ledger.ask", id: "p1", text: "x", mode: "text" });
  await h.waitFor((m) => m.msg.t === "ledger.answer");
  const firstPrompt = rt.opened[0].systemPrompt;
  await h.worker.stop();
  const rt2 = new FakeRuntime();
  rt2.fallback = planAnswer;
  const h2 = await harness(rt2, { dir });
  try {
    h2.deliver(PHONE, { t: "ledger.ask", id: "p2", text: "y", mode: "text" });
    await h2.waitFor((m) => m.msg.t === "ledger.answer");
    assert.equal(rt2.opened[0].resume, "sess-1");
    assert.equal(rt2.opened[0].systemPrompt, firstPrompt);
  } finally {
    await h2.cleanup();
    h.cleanup = async () => {};
  }
});

for (const how of ["closed", "result"] as const) test(`a conversation that can't be reopened (${how}) is replaced by a new one, and the question is still answered`, async () => {
  const h = await harness(Object.assign(new FakeRuntime(), { fallback: planAnswer }));
  await syncSeed(h);
  h.deliver(PHONE, { t: "ledger.ask", id: "p1", text: "x", mode: "text" });
  await h.waitFor((m) => m.msg.t === "ledger.answer");
  await h.worker.stop();
  const rt2 = Object.assign(new FakeRuntime({ resumeFails: how }), { fallback: planAnswer });
  const h2 = await harness(rt2, { dir: h.dir });
  try {
    h2.deliver(PHONE, { t: "ledger.ask", id: "p2", text: "y", mode: "text" });
    const a = await h2.waitFor((m) => m.msg.id === "p2" && (m.msg.t === "ledger.answer" || m.msg.t === "ledger.ask.failed"));
    assert.equal(a.msg.t, "ledger.answer");
    assert.deepEqual(rt2.opened.map((o) => o.resume), ["sess-1", undefined]);
  } finally {
    await h2.cleanup();
  }
});

test("scheduled jobs run in ephemeral sessions and never touch the main conversation", async () => {
  const rt = new FakeRuntime();
  rt.fallback = planAnswer;
  const h = await harness(rt);
  try {
    await syncSeed(h);
    const out = await h.worker.internals!.supervisor.runJob("digest", "Morning digest test");
    assert.ok(out);
    assert.equal(rt.opened.length, 1);
    assert.equal(rt.opened[0].kind, "job");
    assert.equal(rt.opened[0].persist, false);
    assert.match(rt.opened[0].systemPrompt, /run happens in the background/);
    assert.equal(h.worker.internals!.state.get().epoch.epoch, 0, "no main epoch was started");
    void mcpName;
  } finally {
    await h.cleanup();
  }
});

/** Short answer for budget tests: cites the plan, speaks no amount. */
const okAnswer: Script = async (c) => {
  const plan = await c.ledger("plan_current");
  await c.respond({ speech: "Ok.", display: { title: "Today", lines: [], numbers: [{ label: "Safe", paise: plan.plan.safeToSpendTodayPaise, source: plan.resultId }] }, followUp: null, sources: [], proposals: [] });
};

async function askUntilBlocked(h: Awaited<ReturnType<typeof harness>>, prefix: string, max: number): Promise<{ answered: number; code: string | null; until?: number }> {
  let answered = 0;
  for (let i = 1; i <= max; i++) {
    const id = `${prefix}${i}`;
    h.deliver(PHONE, { t: "ledger.ask", id, text: `question ${id}`, mode: "text" });
    const m = await h.waitFor((x) => (x.msg.t === "ledger.answer" || x.msg.t === "ledger.ask.failed") && x.msg.id === id);
    if (m.msg.t === "ledger.answer") answered++;
    else return { answered, code: m.msg.code, until: m.msg.until };
  }
  return { answered, code: null };
}

/** Waits until the spent epoch has been ended (state and log), so cleanup doesn't race it. */
async function settle(h: Awaited<ReturnType<typeof harness>>, ended = 1): Promise<void> {
  for (let i = 0; i < 200; i++) {
    const log = await h.worker.internals!.log.recent(100);
    if (log.filter((e) => e.kind === "epoch" && e.code === "budget").length >= ended) return;
    await new Promise((r) => setTimeout(r, 5));
  }
  assert.fail("the spent epoch never ended");
}

test("B3: the epoch budget counts real spend across a session crash; the resumed session gets only what's left", async () => {
  for (const crash of [false, true]) {
    const rt = new FakeRuntime({ costPerTurn: 2 });
    rt.fallback = okAnswer;
    const h = await harness(rt);
    try {
      await syncSeed(h);
      const first = await askUntilBlocked(h, `c${crash}a`, 2);
      assert.equal(first.answered, 2);
      if (crash) {
        rt.sessions.at(-1)!.crash("claude exited");
        await new Promise((r) => setTimeout(r, 20));
      }
      const rest = await askUntilBlocked(h, `c${crash}b`, 6);
      // $5 cap at $2 a turn: the third ask crosses it, the fourth is paused, crash or not.
      assert.equal(rest.answered, 1, `crash=${crash}`);
      assert.equal(rest.code, "budget_paused");
      assert.equal(h.worker.internals!.supervisor.status().usageToday.costUsd, 6);
      if (crash) {
        const resumed = rt.opened.filter((o) => o.kind === "main")[1];
        assert.equal(resumed.resume, rt.sessions[0].sessionId);
        assert.equal(resumed.maxBudgetUsd, 1);
      }
      await settle(h);
    } finally {
      await h.cleanup();
    }
  }
});

test("B4: when the epoch budget trips, the epoch ends and the next day starts fresh (not one ask a day)", async () => {
  const rt = new FakeRuntime({ costPerTurn: 2 });
  rt.fallback = okAnswer;
  const clock = new FakeClock();
  const h = await harness(rt, { clock });
  try {
    await syncSeed(h);
    const epochs: number[] = [];
    for (let d = 0; d < 3; d++) {
      const r = await askUntilBlocked(h, `d${d}q`, 6);
      assert.deepEqual([r.answered, r.code], [3, "budget_paused"], `day ${d}`);
      assert.ok(r.until! > clock.now() && r.until! <= clock.now() + DAY, "paused until the next local midnight");
      epochs.push(h.worker.internals!.state.get().epoch.epoch);
      clock.jump(DAY);
    }
    assert.deepEqual(epochs, [1, 2, 3], "each day runs on a fresh epoch");
    const mains = rt.opened.filter((o) => o.kind === "main");
    assert.equal(mains.length, 3, "a fresh session each day");
    assert.ok(mains.every((m) => m.resume === undefined && m.maxBudgetUsd === 5));
    await settle(h, 3);
  } finally {
    await h.cleanup();
  }
});
