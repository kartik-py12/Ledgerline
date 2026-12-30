import { test } from "node:test";
import assert from "node:assert/strict";
import { join } from "node:path";
import { Scheduler, JOBS, lastScheduled, nextScheduled, MAX_EVENT_CARDS_PER_DAY } from "../src/insights/scheduler.js";
import { InsightStore } from "../src/insights/store.js";
import { WorkerStateStore } from "../src/store/workerState.js";
import { AgentLog } from "../src/store/agentLog.js";
import { localToUtc, dayKey, localParts } from "../src/util/tz.js";
import type { Outcome } from "../src/agent/supervisor.js";
import type { JobKind } from "../src/agent/prompt.js";
import { FakeClock, key, tmp, ZONE, DAY } from "./helpers.js";

const at = (y: number, m: number, d: number, h: number, min = 0) => localToUtc(y, m, d, h, min, ZONE);
const digest = JOBS.find((j) => j.key === "digest")!;
const weekly = JOBS.find((j) => j.key === "weekly")!;

function outcome(title = "Yesterday ₹1.2k"): Outcome {
  return { card: { speech: "You spent about ₹1.2k yesterday.", display: { title, lines: ["Food ₹840"], numbers: [{ label: "Yesterday", paise: 120000, source: "res_1" }] }, followUp: null, sources: [], proposals: [], unverified: false }, proposals: [], durationMs: 10, tools: [] };
}

async function setup(start: number, results: (k: JobKind) => Outcome | null = () => outcome()) {
  const t = tmp();
  const k = key();
  const clock = new FakeClock(start);
  const state = new WorkerStateStore(join(t.dir, "state.enc"), k);
  await state.load();
  const insights = new InsightStore(join(t.dir, "ins.enc"), k);
  const log = new AgentLog(join(t.dir, "log"), k, ZONE, 12);
  const runs: JobKind[] = [];
  const published: string[] = [];
  const s = new Scheduler({
    clock, zone: ZONE, state, insights, log,
    runJob: async (kind) => {
      runs.push(kind);
      return results(kind);
    },
    publish: (c) => published.push(c.kind),
    seq: () => 42,
    enabled: () => true,
    hasPayments: () => true,
  });
  return { t, clock, state, insights, s, runs, published };
}

test("schedule math: last/next occurrences in IST, weekly on Sunday 19:00", () => {
  const mon10 = at(2026, 12, 28, 10);
  assert.equal(lastScheduled(digest, mon10, ZONE), at(2026, 12, 28, 8));
  assert.equal(nextScheduled(digest, mon10, ZONE), at(2026, 12, 29, 8));
  assert.equal(lastScheduled(weekly, mon10, ZONE), at(2026, 12, 27, 19));
  assert.equal(nextScheduled(weekly, mon10, ZONE), at(2027, 1, 3, 19));
  assert.equal(localParts(nextScheduled(weekly, mon10, ZONE), ZONE).weekday, 0);
  assert.equal(lastScheduled(digest, at(2026, 12, 28, 7, 59), ZONE), at(2026, 12, 27, 8));
});

test("tick runs a due job once; a second tick does nothing", async () => {
  const x = await setup(at(2026, 12, 28, 8, 5));
  try {
    await x.state.update((s) => {
      s.lastRun = { digest: at(2026, 12, 27, 8, 1), weekly: at(2026, 12, 27, 19, 1), wish_watch: at(2026, 12, 26, 11, 1) };
    });
    assert.deepEqual(await x.s.tick(), ["digest"]);
    assert.deepEqual(await x.s.tick(), []);
    const cards = await x.insights.list(10, x.clock.now());
    assert.equal(cards.length, 1);
    assert.equal(cards[0].kind, "digest");
    assert.equal(cards[0].basedOnSeq, 42);
    assert.deepEqual(x.published, ["digest"]);
  } finally {
    x.t.cleanup();
  }
});

test("Mac asleep for days: each missed job is caught up ONCE, stale ones are skipped", async () => {
  // Last ran Thu 24 Dec. Mac sleeps until Mon 28 Dec 10:00: four digests, one weekly and one wish watch were missed.
  const x = await setup(at(2026, 12, 24, 9));
  try {
    await x.state.update((s) => {
      s.lastRun = { digest: at(2026, 12, 24, 8, 1), weekly: at(2026, 12, 20, 19, 1), wish_watch: at(2026, 12, 19, 11, 1) };
    });
    x.clock.jump(at(2026, 12, 28, 10) - x.clock.now());
    const ran = await x.s.tick();
    assert.deepEqual(ran.sort(), ["digest", "weekly", "wish_watch"]);
    assert.equal(x.runs.filter((r) => r === "digest").length, 1, "one digest, not four");
    assert.deepEqual(await x.s.tick(), []);
    // Wake on Monday at 21:00: today's 08:00 digest is 13 h old → too late, skipped.
    const y = await setup(at(2026, 12, 27, 9));
    await y.state.update((s) => {
      s.lastRun = { digest: at(2026, 12, 27, 8, 1), weekly: at(2026, 12, 27, 19, 1), wish_watch: at(2026, 12, 26, 11, 1) };
    });
    y.clock.jump(at(2026, 12, 28, 21) - y.clock.now());
    assert.deepEqual(await y.s.tick(), []);
    assert.ok(y.state.get().lastRun.digest >= at(2026, 12, 28, 8), "the skipped occurrence is not retried");
    y.t.cleanup();
  } finally {
    x.t.cleanup();
  }
});

test("timer: start() arms for the next occurrence and runs it when time passes", async () => {
  const x = await setup(at(2026, 12, 29, 7, 59));
  try {
    await x.state.update((s) => {
      s.lastRun = { digest: at(2026, 12, 28, 8, 1), weekly: at(2026, 12, 27, 19, 1), wish_watch: at(2026, 12, 26, 11, 1) };
    });
    x.s.start();
    assert.equal(x.clock.pending(), 1);
    x.clock.advance(2 * 60_000);
    for (let i = 0; i < 200 && !x.runs.length; i++) await new Promise((r) => setTimeout(r, 5));
    assert.deepEqual(x.runs, ["digest"]);
    for (let i = 0; i < 200 && x.clock.pending() === 0; i++) await new Promise((r) => setTimeout(r, 5));
    assert.equal(x.clock.pending(), 1, "re-armed for the next occurrence");
    assert.equal(dayKey(x.state.get().lastRun.digest, ZONE), "2026-12-29");
    x.s.stop();
    assert.equal(x.clock.pending(), 0);
  } finally {
    x.t.cleanup();
  }
});

test("event cards: at most two a day, only for ratio > 2, deduped per category set", async () => {
  const x = await setup(at(2026, 12, 28, 12));
  try {
    assert.equal(await x.s.onAnomalies([{ category: "food", ratio: 1.8 }]), false);
    assert.equal(x.runs.length, 0);
    assert.equal(await x.s.onAnomalies([{ category: "food", ratio: 2.4 }]), true);
    assert.equal(await x.s.onAnomalies([{ category: "food", ratio: 2.6 }]), false, "same category set, same day");
    assert.equal(await x.s.onAnomalies([{ category: "shopping", ratio: 3 }]), true);
    assert.equal(await x.s.onAnomalies([{ category: "transport", ratio: 5 }]), false, "cap reached");
    assert.equal((await x.insights.list(10, x.clock.now())).filter((c) => c.kind === "alert").length, MAX_EVENT_CARDS_PER_DAY);
    x.clock.jump(DAY);
    assert.equal(await x.s.onAnomalies([{ category: "transport", ratio: 5 }]), true, "a new day");
  } finally {
    x.t.cleanup();
  }
});

test("'Nothing new' results make no card; insight acks are idempotent", async () => {
  const x = await setup(at(2026, 12, 28, 8, 5), () => outcome("Nothing new"));
  try {
    await x.state.update((s) => {
      s.lastRun = { weekly: at(2026, 12, 27, 19, 1), wish_watch: at(2026, 12, 26, 11, 1) };
    });
    await x.s.tick();
    assert.equal((await x.insights.list(10, x.clock.now())).length, 0);
    const card = { ...(await import("../src/insights/store.js")).cardFromOutcome("tip", outcome(), x.clock.now(), 1) };
    await x.insights.add(card, x.clock.now());
    assert.equal((await x.insights.pendingFor("p")).length, 1);
    await x.insights.markDelivered([card.id], "p");
    assert.equal((await x.insights.pendingFor("p")).length, 0);
    assert.equal((await x.insights.ack([card.id], "dismiss")).updated, 1);
    assert.equal((await x.insights.ack([card.id], "dismiss")).updated, 0);
    assert.equal((await x.insights.ack([card.id], "seen")).updated, 0, "seen never downgrades dismiss");
    assert.equal((await x.insights.list(10, x.clock.now())).length, 0);
  } finally {
    x.t.cleanup();
  }
});
