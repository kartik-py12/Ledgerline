/** Review B6: the worker's data lives in the hub's always-private app folder. */
import { test } from "node:test";
import assert from "node:assert/strict";
import { existsSync, mkdirSync, writeFileSync } from "node:fs";
import { homedir } from "node:os";
import { join } from "node:path";
import { defaultConfig } from "../src/config.js";
import { FakeRuntime } from "./fakes/fakeRuntime.js";
import { harness, syncSeed, PHONE, tmp } from "./helpers.js";

test("B6: home is WRISTLINE_APP_DATA when the hub sets it, else the hub's private root", () => {
  const hub = defaultConfig({ WRISTLINE_APP_DATA: "/Users/asha/.claude-watch/apps/ledgerline" } as NodeJS.ProcessEnv);
  assert.equal(hub.home, "/Users/asha/.claude-watch/apps/ledgerline");
  assert.equal(hub.offMarker, "/Users/asha/.claude-watch/apps/ledgerline.off");
  // No hub variable: the same always-private folder Wristline uses (bridge appsDataRoot).
  assert.equal(defaultConfig({} as NodeJS.ProcessEnv).home, join(homedir(), ".claude-watch", "apps", "ledgerline"));
  // A relative value is not trusted.
  assert.equal(defaultConfig({ WRISTLINE_APP_DATA: "apps/ledgerline" } as NodeJS.ProcessEnv).home, join(homedir(), ".claude-watch", "apps", "ledgerline"));
  // An explicit LEDGERLINE_HOME still wins (tests, custom setups) and then nothing else is touched.
  const own = defaultConfig({ LEDGERLINE_HOME: "/tmp/ll", WRISTLINE_APP_DATA: "/x/apps/ledgerline" } as NodeJS.ProcessEnv);
  assert.equal(own.home, "/tmp/ll");
  assert.deepEqual(own.legacyHomes, []);
  // The folder older builds used is remembered so the off switch removes it too.
  assert.deepEqual(defaultConfig({} as NodeJS.ProcessEnv).legacyHomes, [join(homedir(), ".wristline", "apps", "ledgerline")]);
});

test("B6: the off switch also deletes the folder older builds used", async () => {
  const legacy = tmp("llw-legacy-");
  const old = join(legacy.dir, "ledgerline");
  mkdirSync(join(old, "claude"), { recursive: true });
  writeFileSync(join(old, "claude", "transcript.jsonl"), "{}\n");
  const h = await harness(new FakeRuntime(), { cfg: { legacyHomes: [old] } });
  try {
    await syncSeed(h);
    h.deliver(PHONE, { t: "ledger.forget", id: "f1" });
    const r = await h.waitFor((m) => m.msg.t === "ledger.forgotten");
    assert.ok(r.msg.files >= 1);
    assert.equal(existsSync(old), false);
    assert.equal(existsSync(h.worker.paths.home), false);
  } finally {
    await h.cleanup();
    legacy.cleanup();
  }
});
