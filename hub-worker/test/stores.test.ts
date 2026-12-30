import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync, readdirSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { runSessionStoreConformance } from "@anthropic-ai/claude-agent-sdk/testing";
import { seal, openSealed, sealJson, openJson, SealError } from "../src/crypto/seal.js";
import { FileSecrets, MemorySecrets, loadOrCreateDek, DEK_ITEM } from "../src/crypto/keys.js";
import { EncryptedFileStore } from "../src/store/sessionStore.js";
import { AgentLog } from "../src/store/agentLog.js";
import { Notes, MEMORY_MAX_CHARS } from "../src/store/notes.js";
import { WorkerStateStore } from "../src/store/workerState.js";
import { wipeDir } from "../src/store/fsutil.js";
import { key, tmp, T0, ZONE, DAY } from "./helpers.js";

test("seal: round trip, purpose binding, tamper detection", () => {
  const k = key();
  const s = seal(k, "log", "hello ₹420");
  assert.equal(openSealed(k, "log", s).toString(), "hello ₹420");
  assert.throws(() => openSealed(k, "notes", s), SealError, "a log line must not open as notes");
  assert.throws(() => openSealed(key(), "log", s), SealError);
  const raw = Buffer.from(s.slice(3), "base64url");
  raw[15] ^= 1;
  assert.throws(() => openSealed(k, "log", "v1." + raw.toString("base64url")), SealError);
  assert.deepEqual(openJson(k, "state", sealJson(k, "state", { a: 1 })), { a: 1 });
  assert.notEqual(seal(k, "log", "x"), seal(k, "log", "x"), "fresh IV per seal");
});

test("keys: DEK is created once and reused; file secrets are 0600", async () => {
  const t = tmp();
  try {
    const p = new FileSecrets(join(t.dir, "s"));
    const a = await loadOrCreateDek(p);
    const b = await loadOrCreateDek(p);
    assert.equal(a.length, 32);
    assert.ok(a.equals(b));
    const { statSync } = await import("node:fs");
    assert.equal(statSync(join(t.dir, "s", DEK_ITEM)).mode & 0o777, 0o600);
    assert.equal(await p.delete(DEK_ITEM), true);
    assert.equal(await p.get(DEK_ITEM), null);
    const m = new MemorySecrets();
    await m.set("x", "y");
    assert.equal(await m.get("x"), "y");
  } finally {
    t.cleanup();
  }
});

// The SDK's own SessionStore conformance suite (14 tests) against the encrypted adapter.
const roots: Array<() => void> = [];
runSessionStoreConformance(
  () => {
    const t = tmp("llw-store-");
    roots.push(t.cleanup);
    return new EncryptedFileStore(t.dir, key());
  },
  { test: (name, run) => test(`SessionStore conformance: ${name}`, run) },
);
test("SessionStore conformance cleanup", () => roots.forEach((c) => c()));

test("session store: nothing readable on disk, dedupe by uuid, sweep keeps the current session", async () => {
  const t = tmp();
  try {
    const k = key();
    const s = new EncryptedFileStore(t.dir, k);
    const keyA = { projectKey: "proj", sessionId: "aaa" };
    await s.append(keyA, [{ type: "user", uuid: "u1", message: "How much on Chai Wala?" }]);
    await s.append(keyA, [{ type: "user", uuid: "u1", message: "dup" }, { type: "assistant", uuid: "u2", message: "₹520" }]);
    const loaded = await s.load(keyA);
    assert.equal(loaded!.length, 2);
    for (const f of readdirSync(join(t.dir, Buffer.from("proj").toString("base64url")))) {
      const raw = readFileSync(join(t.dir, Buffer.from("proj").toString("base64url"), f), "utf8");
      assert.ok(!raw.includes("Chai") && !raw.includes("520"), "transcript content is sealed");
    }
    await s.append({ projectKey: "proj", sessionId: "bbb" }, [{ type: "user", uuid: "x" }]);
    assert.deepEqual((await s.projects()).sort(), ["proj"]);
    const n = await s.sweep("proj", Date.now() + 1000, new Set(["bbb"]));
    assert.equal(n, 1);
    assert.equal(await s.load(keyA), null);
    assert.ok(await s.load({ projectKey: "proj", sessionId: "bbb" }));
  } finally {
    t.cleanup();
  }
});

test("agent log: sealed lines, newest-first paging, torn lines skipped, retention", async () => {
  const t = tmp();
  try {
    const k = key();
    const log = new AgentLog(t.dir, k, ZONE, 12);
    for (let i = 0; i < 5; i++) await log.append({ ts: T0 + i * 1000, kind: "ask", text: `question ${i} about Swiggy` });
    await log.append({ ts: T0 - 400 * DAY, kind: "answer", text: "very old" });
    const files = readdirSync(t.dir);
    for (const f of files) assert.ok(!readFileSync(join(t.dir, f), "utf8").includes("Swiggy"));
    writeFileSync(join(t.dir, files.find((f) => f.startsWith("2026-12"))!), "garbage-line\n", { flag: "a" });
    const p1 = await log.page(3);
    assert.deepEqual(p1.entries.map((e) => e.text), ["question 4 about Swiggy", "question 3 about Swiggy", "question 2 about Swiggy"]);
    const p2 = await log.page(3, p1.next!);
    assert.deepEqual(p2.entries.map((e) => e.text), ["question 1 about Swiggy", "question 0 about Swiggy", "very old"]);
    assert.equal(await log.enforceRetention(T0), 1);
    assert.equal((await log.page(50)).entries.length, 5);
  } finally {
    t.cleanup();
  }
});

test("memory: one Markdown document, capped, no links, cleanable, sealed", async () => {
  const t = tmp();
  try {
    const n = new Notes(join(t.dir, "notes.enc"), key());
    assert.equal((await n.write("x".repeat(MEMORY_MAX_CHARS + 1), T0)).ok, false);
    assert.equal((await n.write("see https://evil.example", T0)).ok, false);
    assert.equal(await n.markdown(), "");
    assert.equal((await n.write("## Habits\n- prefers rounded numbers", T0)).ok, true);
    assert.equal((await n.write("## Habits\n- prefers exact numbers", T0 + 1)).ok, true);
    assert.equal(await n.markdown(), "## Habits\n- prefers exact numbers");
    assert.deepEqual(await n.list(), [{ ts: T0 + 1, text: "## Habits\n- prefers exact numbers" }]);
    assert.ok(!readFileSync(join(t.dir, "notes.enc"), "utf8").includes("exact"));
    assert.equal(await n.clear(), 1);
    assert.equal((await n.list()).length, 0);
  } finally {
    t.cleanup();
  }
});

test("worker state: persists across instances; daily usage resets on a new day", async () => {
  const t = tmp();
  try {
    const k = key();
    const a = new WorkerStateStore(join(t.dir, "state.enc"), k);
    await a.load();
    await a.update((s) => {
      s.epoch.epoch = 3;
      a.usageFor("2026-12-28").asks = 7;
    });
    const b = new WorkerStateStore(join(t.dir, "state.enc"), k);
    await b.load();
    assert.equal(b.get().epoch.epoch, 3);
    assert.equal(b.usageFor("2026-12-28").asks, 7);
    assert.equal(b.usageFor("2026-12-29").asks, 0);
  } finally {
    t.cleanup();
  }
});

test("wipeDir counts files and bytes then deletes", async () => {
  const t = tmp();
  writeFileSync(join(t.dir, "a"), "12345");
  const r = await wipeDir(t.dir);
  assert.deepEqual(r, { files: 1, bytes: 5 });
  assert.deepEqual(await wipeDir(t.dir), { files: 0, bytes: 0 });
});
