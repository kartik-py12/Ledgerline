/**
 * The real entry point as the hub runs it: a child process speaking NDJSON JSON-RPC on
 * stdin/stdout. No agent turn is run (that would need the Claude CLI and a token).
 */
import { test } from "node:test";
import assert from "node:assert/strict";
import { spawn, execFileSync } from "node:child_process";
import { createInterface } from "node:readline";
import { join, dirname } from "node:path";
import { fileURLToPath } from "node:url";
import { existsSync } from "node:fs";
import { tmp } from "./helpers.js";

const MAIN = join(dirname(fileURLToPath(import.meta.url)), "..", "src", "main.js");

test("main: registers on stdout, syncs, answers health, shuts down cleanly; stdout carries only JSON-RPC", async () => {
  const t = tmp();
  try {
    const env = { PATH: process.env.PATH ?? "", HOME: t.dir, LEDGERLINE_HOME: join(t.dir, "home"), LEDGERLINE_SECRETS_DIR: join(t.dir, "secrets") };
    const child = spawn(process.execPath, ["--disable-warning=ExperimentalWarning", MAIN], { env, stdio: ["pipe", "pipe", "pipe"] });
    const lines: any[] = [];
    const waiters: Array<{ pred: (m: any) => boolean; resolve: (m: any) => void }> = [];
    let stderr = "";
    child.stderr.on("data", (d) => (stderr += d));
    createInterface({ input: child.stdout }).on("line", (l) => {
      const m = JSON.parse(l); // throws (fails the test) if anything but JSON reaches stdout
      lines.push(m);
      for (const w of [...waiters]) if (w.pred(m)) {
        waiters.splice(waiters.indexOf(w), 1);
        w.resolve(m);
      }
    });
    const wait = (pred: (m: any) => boolean) =>
      new Promise<any>((resolve, reject) => {
        const hit = lines.find(pred);
        if (hit) return resolve(hit);
        const timer = setTimeout(() => reject(new Error("timeout; stderr: " + stderr)), 8000);
        waiters.push({ pred, resolve: (m) => (clearTimeout(timer), resolve(m)) });
      });
    const write = (o: unknown) => child.stdin.write(JSON.stringify(o) + "\n");

    const reg = await wait((m) => m.method === "hub.register");
    assert.equal(reg.params.app, "ledgerline");
    write({ jsonrpc: "2.0", id: reg.id, result: { hub: { version: 2, features: [] }, app: "ledgerline", relay: false, devices: [] } });
    write({ jsonrpc: "2.0", method: "app.connected", params: { conn: "c1", deviceId: "phone-1", scopes: ["ledger.sync", "ledger.ask", "insights.read", "plan.rpc"], route: "lan", proto: 1 } });
    write({ jsonrpc: "2.0", method: "app.message", params: { conn: "c1", deviceId: "phone-1", message: { t: "ledger.sync.begin", id: "s1", schema: 1, fromSeq: 0, snapshot: true } } });
    const st = await wait((m) => m.method === "hub.send" && m.params.message.t === "ledger.sync.state" && m.params.message.id === "s1");
    assert.equal(st.params.deviceId, "phone-1");
    write({ jsonrpc: "2.0", id: st.id, result: { delivered: 1 } });
    // No token stored: an ask fails cleanly with auth_needed.
    write({ jsonrpc: "2.0", method: "app.message", params: { conn: "c1", deviceId: "phone-1", message: { t: "ledger.ask", id: "a1", text: "hi" } } });
    const failed = await wait((m) => m.method === "hub.send" && m.params.message.t === "ledger.ask.failed");
    assert.equal(failed.params.message.code, "auth_needed");
    write({ jsonrpc: "2.0", id: 900, method: "app.health", params: {} });
    const health = await wait((m) => m.id === 900);
    assert.equal(health.result.ok, true);
    assert.equal(health.result.state, "auth_needed");
    const exited = new Promise<number | null>((r) => child.on("exit", (code) => r(code)));
    write({ jsonrpc: "2.0", id: 901, method: "app.shutdown", params: {} });
    assert.equal((await wait((m) => m.id === 901)).result.ok, true);
    child.stdin.end();
    assert.equal(await exited, 0);
    assert.ok(existsSync(join(t.dir, "home", "replica.db")));

    // Local CLI: status, then the off switch from the Mac.
    const status = JSON.parse(execFileSync(process.execPath, ["--disable-warning=ExperimentalWarning", MAIN, "status"], { env, stdio: ["ignore", "pipe", "pipe"] }).toString());
    assert.equal(status.off, false);
    assert.equal(status.tokenPresent, false);
    const out = execFileSync(process.execPath, ["--disable-warning=ExperimentalWarning", MAIN, "wipe"], { env, stdio: ["ignore", "pipe", "pipe"] }).toString();
    assert.match(out, /Mac AI is off/);
    assert.equal(existsSync(join(t.dir, "home")), false);
    assert.equal(existsSync(join(t.dir, "home.off")), true);
  } finally {
    t.cleanup();
  }
});
