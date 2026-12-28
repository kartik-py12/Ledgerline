import { test } from "node:test";
import assert from "node:assert/strict";
import { STATES, STATE_COPY, DETECTED_BY, deriveState, type WorkerFacts } from "../src/state.js";
import type { SupervisorStatus } from "../src/agent/supervisor.js";
import { T0, ZONE } from "./helpers.js";

const facts = (over: Partial<WorkerFacts> = {}): WorkerFacts => ({ off: false, tokenMissing: false, syncing: false, webDegraded: false, route: "lan", zone: ZONE, now: T0, ...over });
const status = (over: Partial<SupervisorStatus> = {}): SupervisorStatus => ({
  phase: "idle", until: null, queue: 0, inFlightFrom: null, epoch: 1, usageToday: { asks: 0, jobs: 0, inputTokens: 0, outputTokens: 0, costUsd: 0 }, detail: null, ...over,
});

test("every §10 state has phone copy and an owner", () => {
  assert.equal(STATES.length, 19);
  for (const s of STATES) {
    assert.ok(STATE_COPY[s].phone.length > 0, s);
    assert.ok(DETECTED_BY[s], s);
  }
});

test("derive: precedence and copy", () => {
  assert.equal(deriveState(facts({ off: true }), status({ phase: "usage_limited" })).state, "off");
  assert.equal(deriveState(facts({ tokenMissing: true }), status()).state, "auth_needed");
  const lim = deriveState(facts(), status({ phase: "usage_limited", until: T0 + 6.5 * 3600_000 }));
  assert.equal(lim.state, "usage_limited");
  assert.match(lim.phone, /AI resting until 4:30 pm/i);
  assert.match(lim.watch!, /Resting till 4:30 pm/i);
  assert.equal(deriveState(facts({ syncing: true }), status()).state, "syncing");
  assert.equal(deriveState(facts(), status({ phase: "starting" })).state, "agent_starting");
  const busy = deriveState(facts(), status({ phase: "busy", queue: 2, inFlightFrom: "watch" }));
  assert.deepEqual([busy.state, busy.queue, busy.inFlightFrom], ["busy", 2, "watch"]);
  assert.equal(deriveState(facts(), status({ phase: "busy", queue: 0 })).state, "connected_lan", "your own question in flight isn't 'busy'");
  assert.equal(deriveState(facts({ route: "relay" }), status()).state, "connected_relay");
  assert.equal(deriveState(facts({ webDegraded: true }), status()).state, "degraded_web");
  assert.equal(deriveState(facts(), status({ phase: "agent_error", detail: "x" })).state, "agent_error");
  assert.equal(deriveState(facts(), null).state, "agent_starting");
  assert.equal(deriveState(facts(), status({ phase: "budget_paused", until: T0 })).phone, "Daily AI limit reached");
});
