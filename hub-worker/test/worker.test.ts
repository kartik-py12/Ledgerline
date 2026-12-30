import { test } from "node:test";
import assert from "node:assert/strict";
import { existsSync, readdirSync } from "node:fs";
import { FakeRuntime, type Script } from "./fakes/fakeRuntime.js";
import { harness, syncSeed, PHONE, RELAY_PHONE, seedPlan, tick, T0 } from "./helpers.js";
import { REGISTER, scopeFor } from "../src/ipc/protocol.js";
import { DEK_ITEM, TOKEN_ITEM } from "../src/crypto/keys.js";
import { cardFromOutcome } from "../src/insights/store.js";

const affordScript: Script = async (c) => {
  const wi = await c.ledger("plan_what_if", { amountPaise: 2990000 });
  const nums = wi.source === "phone"
    ? [{ label: "Price", paise: wi.amountPaise, source: wi.resultId }, { label: "Per day", paise: wi.dailySetAsidePaise, source: wi.resultId }]
    : [{ label: "Price", paise: wi.amountPaise, source: wi.resultId }];
  const r = await c.respond({
    speech: wi.source === "phone" ? "Not today. Put aside ₹420 a day and you'll have it by 11 Feb." : "Not today; it's a plan item.",
    display: { title: "Smart glasses", lines: [], numbers: nums },
    followUp: null,
    sources: [],
    proposals: [],
  });
  assert.equal(r.isError, undefined, r.text);
  (c as any).wi = wi;
};

test("register: hub.register carries a definition the hub accepts (§3.2)", async () => {
  const rt = new FakeRuntime();
  const h = await harness(rt);
  try {
    const reg: any = h.registerParams[0];
    assert.equal(reg.app, "ledgerline");
    assert.deepEqual(reg.proto, [1, 1]);
    assert.deepEqual(reg.routes, { default: ["lan"], optIn: ["relay"] });
    assert.deepEqual(reg.services, ["stt", "tts"]);
    assert.equal(h.worker.registered?.app, "ledgerline");
    // The hub's own rules (bridge/src/hub/apps.ts): no core or hub.* types, valid patterns, and every
    // declared type must be covered by some scope or the hub never delivers it.
    const RESERVED = ["ping", "pong", "ack", "error", "paired", "relay", "revoke", "revoked", "hello", "confirm"];
    const PATTERN = /^[a-z][a-zA-Z0-9]*(\.[a-zA-Z0-9]+)*(\.?\*)?$/;
    const matches = (p: string, t: string) => (p.endsWith("*") ? t.startsWith(p.slice(0, -1)) : p === t);
    const all = Object.values(reg.scopes as Record<string, string[]>).flat();
    for (const t of [...reg.inbound, ...reg.outbound]) {
      assert.ok(PATTERN.test(t), t);
      assert.ok(!RESERVED.includes(t) && !t.startsWith("hub.") && !t.startsWith("device."), `${t} is reserved`);
      assert.ok(all.some((p) => matches(p, t)), `${t} is not covered by any scope`);
    }
    assert.equal(scopeFor("ledger.ask"), "ledger.ask");
    assert.equal(scopeFor("ledger.answer.progress"), "ledger.ask");
    assert.equal(scopeFor("ledger.ops"), "ledger.sync");
    assert.equal(scopeFor("ledger.forgotten"), "ledger.sync");
    assert.equal(scopeFor("agent.state"), "insights.read");
    assert.equal(scopeFor("plan.whatIf.result"), "plan.rpc");
    assert.equal(scopeFor("session.list"), null);
    assert.equal(scopeFor("permission.respond"), null, "never a Wristline message");
    void REGISTER;
  } finally {
    await h.cleanup();
  }
});

test("what-if goes to the phone's plan engine; without a reply it falls back to the plan snapshot", async () => {
  const rt = new FakeRuntime().script(affordScript, affordScript);
  const h = await harness(rt, { devices: [PHONE] });
  try {
    await syncSeed(h);
    h.whatIfReply = (req) => ({ amountPaise: req.amountPaise, lane: "PLAN", dailySetAsidePaise: 42000, byDate: T0 + 45 * 86400_000, freeCashAfterPaise: -1740000, keepsBuffer: false });
    h.deliver(PHONE, { t: "ledger.ask", id: "w1", text: "Can I afford smart glasses?", mode: "voice" });
    const a = await h.waitFor((m) => m.msg.t === "ledger.answer" && m.msg.id === "w1");
    assert.deepEqual(a.msg.display.numbers.map((n: any) => n.paise), [2990000, 42000]);
    assert.ok(h.sent.some((m) => m.msg.t === "plan.whatIf.request" && m.msg.amountPaise === 2990000));
    assert.ok(h.sent.some((m) => m.msg.t === "ledger.answer.progress" && m.msg.stage === "checking plan"));
    h.whatIfReply = () => null; // phone doesn't answer
    h.deliver(PHONE, { t: "ledger.ask", id: "w2", text: "And now?", mode: "text" });
    const b = await h.waitFor((m) => m.msg.t === "ledger.answer" && m.msg.id === "w2");
    assert.deepEqual(b.msg.display.numbers.map((n: any) => n.paise), [2990000]);
    assert.match(b.msg.speech, /plan item/);
  } finally {
    await h.cleanup();
  }
});

test("LAN-only policy: relayed devices get policy_lan_only unless the owner opted in", async () => {
  const rt = new FakeRuntime();
  const h = await harness(rt);
  try {
    h.deliver(RELAY_PHONE, { t: "ledger.ask", id: "r1", text: "hi", mode: "text" });
    assert.equal((await h.waitFor((m) => m.msg.t === "ledger.ask.failed")).msg.code, "policy_lan_only");
    h.deliver(RELAY_PHONE, { t: "ledger.sync.begin", id: "s", schema: 1, fromSeq: 0, snapshot: true });
    assert.equal((await h.waitFor((m) => m.msg.t === "error" && m.msg.id === "s")).msg.code, "policy_lan_only");
    assert.equal(rt.sent.length, 0);
  } finally {
    await h.cleanup();
  }
  const rt2 = new FakeRuntime();
  const h2 = await harness(rt2, { cfg: { allowRelay: true } });
  try {
    await syncSeed(h2, RELAY_PHONE);
    h2.deliver(RELAY_PHONE, { t: "ledger.ask", id: "r2", text: "hi", mode: "text" });
    await h2.waitFor((m) => m.msg.t === "ledger.answer");
    const st = h2.sent.filter((m) => m.msg.t === "agent.state").at(-1)!;
    assert.equal(st.msg.route, "relay");
  } finally {
    await h2.cleanup();
  }
});

test("relay opt-in reported by the hub at register is honoured", async () => {
  const rt = new FakeRuntime();
  const h = await harness(rt);
  try {
    (h.worker.registered as any).relay = true;
    await syncSeed(h, RELAY_PHONE);
    h.deliver(RELAY_PHONE, { t: "ledger.ask", id: "ro", text: "hi", mode: "text" });
    await h.waitFor((m) => m.msg.t === "ledger.answer" && m.msg.id === "ro");
  } finally {
    await h.cleanup();
  }
});

test("scopes and app checks: forbidden, unsupported, foreign app ignored, bad message", async () => {
  const rt = new FakeRuntime();
  const h = await harness(rt);
  try {
    const readOnly = { ...PHONE, id: "ro", scopes: ["insights.read"] };
    h.deliver(readOnly, { t: "ledger.ask", id: "x", text: "hi" });
    assert.equal((await h.waitFor((m) => m.msg.t === "error" && m.deviceId === "ro")).msg.code, "forbidden");
    h.deliver(PHONE, { t: "permission.respond", id: "p", allow: true });
    assert.equal((await h.waitFor((m) => m.msg.t === "error" && m.msg.id === "p")).msg.code, "unsupported");
    const before = h.sent.length;
    h.hub.notify("app.message", { conn: "unknown-conn", deviceId: "w", message: { t: "ledger.ask", id: "y", text: "hi" } });
    await tick();
    await tick();
    assert.equal(h.sent.length, before, "a message on an unknown connection is dropped");
    h.deliver(PHONE, { t: "ledger.ops", ops: "nope" });
    assert.equal((await h.waitFor((m) => m.msg.t === "error" && m.msg.code === "bad_message")).msg.type, "ledger.ops");
  } finally {
    await h.cleanup();
  }
});

test("sync protocol: seq mismatch tells the phone where to resume; watch voice asks arrive as text", async () => {
  const rt = new FakeRuntime();
  const h = await harness(rt);
  try {
    await syncSeed(h);
    h.deliver(PHONE, { t: "ledger.sync.begin", id: "m", schema: 1, fromSeq: 3 });
    const st = await h.waitFor((m) => m.msg.id === "m");
    assert.deepEqual([st.msg.ok, st.msg.error, st.msg.haveSeq], [false, "seq_mismatch", 15]);
    h.deliver(PHONE, { t: "ledger.ask", id: "v1", text: "how am I doing today", mode: "voice", from: "watch", lang: "en-IN" });
    await h.waitFor((m) => m.msg.t === "ledger.answer" && m.msg.id === "v1");
    assert.match(rt.sent[0].text, /spoken on watch/);
  } finally {
    await h.cleanup();
  }
});

test("device connect gets state, sync position and pending insights; ack, log page, notes", async () => {
  const rt = new FakeRuntime();
  const h = await harness(rt);
  try {
    await syncSeed(h);
    const o = h.worker.internals!;
    const card = cardFromOutcome("digest", { card: { speech: "Fine day.", display: { title: "Morning", lines: [], numbers: [] }, followUp: null, sources: [], proposals: [], unverified: false }, proposals: [], durationMs: 1, tools: [] }, T0, 15);
    await o.insights.add(card, T0);
    await o.notes.write("Saving for a trip in March", T0);
    h.connect(PHONE);
    const push = await h.waitFor((m) => m.msg.t === "insights.push");
    assert.equal(push.msg.cards[0].id, card.id);
    assert.ok(h.sent.some((m) => m.msg.t === "agent.state"));
    assert.ok(h.sent.some((m) => m.msg.t === "ledger.sync.state" && m.msg.haveSeq === 15 && m.msg.id === undefined));
    h.disconnect(PHONE);
    h.connect(PHONE);
    await tick();
    assert.equal(h.sent.filter((m) => m.msg.t === "insights.push").length, 1, "delivered once");
    h.deliver(PHONE, { t: "insights.ack", ids: [card.id], action: "seen" });
    h.deliver(PHONE, { t: "insights.list", id: "l1" });
    const list = await h.waitFor((m) => m.msg.t === "insights.list.result");
    assert.equal(list.msg.cards[0].ack, "seen");
    h.deliver(PHONE, { t: "ledger.ask", id: "a", text: "status", mode: "text" });
    await h.waitFor((m) => m.msg.t === "ledger.answer");
    h.deliver(PHONE, { t: "agent.log.page", id: "lp", limit: 5 });
    const page = await h.waitFor((m) => m.msg.t === "agent.log");
    assert.ok(page.msg.entries.some((e: any) => e.kind === "ask" && e.text === "status"));
    h.deliver(PHONE, { t: "ledger.notes.get", id: "n1" });
    assert.equal((await h.waitFor((m) => m.msg.t === "ledger.notes" && m.msg.id === "n1")).msg.notes.length, 1);
    h.deliver(PHONE, { t: "ledger.notes.clear", id: "n2" });
    assert.equal((await h.waitFor((m) => m.msg.t === "ledger.notes" && m.msg.id === "n2")).msg.cleared, 1);
  } finally {
    await h.cleanup();
  }
});

test("device going offline cancels its in-flight ask", async () => {
  const rt = new FakeRuntime();
  rt.fallback = async (c) => {
    for (let i = 0; i < 6; i++) {
      await c.ledger("goals_list");
      await new Promise((r) => setTimeout(r, 10));
    }
  };
  const h = await harness(rt);
  try {
    h.deliver(PHONE, { t: "ledger.ask", id: "o1", text: "slow", mode: "text" });
    await h.waitFor((m) => m.msg.t === "ledger.answer.progress");
    h.disconnect(PHONE);
    await h.waitFor((m) => m.msg.t === "ledger.ask.failed" && m.msg.code === "cancelled");
    assert.equal(rt.interrupts, 1);
  } finally {
    await h.cleanup();
  }
});

test("no token → auth_needed; set-token + admin.reload → working", async () => {
  const rt = new FakeRuntime();
  const h = await harness(rt, { token: null });
  try {
    h.deliver(PHONE, { t: "ledger.ask", id: "t1", text: "hi", mode: "text" });
    assert.equal((await h.waitFor((m) => m.msg.t === "ledger.ask.failed")).msg.code, "auth_needed");
    assert.equal(((await h.worker.status()).state as any).state, "auth_needed");
    await h.secrets.set(TOKEN_ITEM, "sk-ant-oat01-test-token-not-real-1111");
    const r = await h.hub.request<any>("admin.reload");
    assert.equal(r.tokenPresent, true);
    h.deliver(PHONE, { t: "ledger.ask", id: "t2", text: "hi", mode: "text" });
    await h.waitFor((m) => m.msg.t === "ledger.answer" && m.msg.id === "t2");
  } finally {
    await h.cleanup();
  }
});

test("off switch: wipes the Mac copy and Keychain items, gives a receipt, stays off; re-enable resyncs from zero", async () => {
  const rt = new FakeRuntime();
  rt.fallback = async (c) => {
    await c.ledger("memory_write", { markdown: "Prefers short answers" });
    await c.respond({ speech: "Okay.", display: { title: "Okay", lines: [], numbers: [] } });
  };
  const h = await harness(rt);
  try {
    await syncSeed(h);
    h.deliver(PHONE, { t: "ledger.ask", id: "f0", text: "remember that", mode: "text" });
    await h.waitFor((m) => m.msg.t === "ledger.answer");
    const oldDek = await h.secrets.get(DEK_ITEM);
    assert.ok(readdirSync(h.worker.paths.home).length > 3);
    h.deliver(PHONE, { t: "ledger.forget", id: "f1" });
    const r = await h.waitFor((m) => m.msg.t === "ledger.forgotten");
    assert.equal(r.msg.id, "f1");
    assert.ok(r.msg.files >= 4 && r.msg.bytes > 0);
    assert.equal(r.msg.keychainItems, 2);
    assert.equal(existsSync(h.worker.paths.home), false);
    assert.equal(await h.secrets.get(DEK_ITEM), null);
    assert.equal(await h.secrets.get(TOKEN_ITEM), null);
    assert.equal(existsSync(h.cfg.offMarker), true);
    await tick();
    assert.equal(h.sent.filter((m) => m.msg.t === "agent.state").at(-1)!.msg.state, "off");
    h.deliver(PHONE, { t: "ledger.ask", id: "f2", text: "hi", mode: "text" });
    assert.equal((await h.waitFor((m) => m.msg.t === "ledger.ask.failed" && m.msg.id === "f2")).msg.code, "off");
    h.deliver(PHONE, { t: "ledger.forget", id: "f3" });
    assert.equal((await h.waitFor((m) => m.msg.t === "ledger.forgotten" && m.msg.id === "f3")).msg.alreadyOff, true);
    // Restart keeps it off.
    await h.worker.stop();
    const again = await harness(new FakeRuntime(), { dir: h.dir });
    assert.equal(((await again.worker.status()).off), true);
    // Re-enable: a full resync into a fresh, re-keyed replica; the token must be set again.
    again.deliver(PHONE, { t: "ledger.sync.begin", id: "e1", schema: 1, fromSeq: 99, enable: true, snapshot: true });
    const st = await again.waitFor((m) => m.msg.id === "e1");
    assert.deepEqual([st.msg.ok, st.msg.haveSeq, st.msg.enabled], [true, 0, true]);
    assert.notEqual(await again.secrets.get(DEK_ITEM), oldDek);
    assert.equal(existsSync(again.cfg.offMarker), false);
    assert.equal(((await again.worker.status()).state as any).state, "auth_needed", "the token was shredded too");
    assert.deepEqual(await again.worker.internals!.notes.list(), [], "old notes are gone");
    again.deliver(PHONE, { t: "ledger.sync.end", seq: 0, plan: seedPlan() });
    await again.waitFor((m) => m.msg.t === "ledger.sync.state" && m.msg.done);
    assert.equal(((await again.worker.status()).state as any).state, "auth_needed");
    await again.cleanup();
  } finally {
    h.cleanup = async () => {};
  }
});

test("B7: the off switch waits for the assistant's session to finish before deleting, so a late transcript flush can't survive", async () => {
  const { mkdirSync, writeFileSync } = await import("node:fs");
  const { join } = await import("node:path");
  const rt = new FakeRuntime().script(affordScript);
  const h = await harness(rt);
  try {
    await syncSeed(h);
    h.deliver(PHONE, { t: "ledger.ask", id: "w0", text: "can I buy glasses?", mode: "text" });
    await h.waitFor((m) => m.msg.t === "ledger.answer");
    const session = rt.sessions.at(-1)!;
    const close = session.close.bind(session);
    const late = join(h.worker.paths.claudeConfig, "projects", "late.jsonl");
    // Like the CLI flushing its transcript on the way out, after close() was called.
    session.close = () => {
      setTimeout(() => {
        mkdirSync(join(h.worker.paths.claudeConfig, "projects"), { recursive: true });
        writeFileSync(late, "{\"plaintext\":true}\n");
        close();
      }, 50);
    };
    h.deliver(PHONE, { t: "ledger.forget", id: "w1" });
    await h.waitFor((m) => m.msg.t === "ledger.forgotten");
    await new Promise((r) => setTimeout(r, 100));
    assert.equal(existsSync(late), false);
    assert.equal(existsSync(h.worker.paths.home), false);
  } finally {
    await h.cleanup();
  }
});
