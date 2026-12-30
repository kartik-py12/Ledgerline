#!/usr/bin/env node
/**
 * ledgerline-worker entry point.
 *
 *   ledgerline-worker            run under the hub (Node IPC from child_process.fork), or with
 *                                newline-delimited JSON-RPC on stdin/stdout when started by hand
 *   ledgerline-worker set-token  store the `claude setup-token` output (read from stdin) in the Keychain
 *   ledgerline-worker clear-token
 *   ledgerline-worker status     print local status (no hub needed)
 *   ledgerline-worker wipe       the off switch, from the Mac (same as the phone's "Turn off Mac AI")
 */
import { homedir, platform } from "node:os";
import { existsSync } from "node:fs";
import type { SessionStore } from "@anthropic-ai/claude-agent-sdk";
import { defaultConfig, paths } from "./config.js";
import { FileSecrets, KeychainSecrets, TOKEN_ITEM, type SecretProvider } from "./crypto/keys.js";
import { NodeIpcTransport, StdioTransport, memoryPair, type Transport } from "./ipc/transport.js";
import { SdkRuntime } from "./agent/sdkRuntime.js";
import { LedgerlineWorker, type RuntimeContext } from "./worker.js";

function secrets(): SecretProvider {
  if (process.env.LEDGERLINE_SECRETS_DIR) return new FileSecrets(process.env.LEDGERLINE_SECRETS_DIR);
  if (platform() === "darwin") return new KeychainSecrets();
  throw new Error("No secret store: on macOS the Keychain is used; elsewhere set LEDGERLINE_SECRETS_DIR (development only).");
}

function runtimeFactory(ctx: RuntimeContext) {
  const store: SessionStore = ctx.sessionStore; // compile-time check that the adapter fits the SDK type
  return new SdkRuntime({
    claudeConfigDir: ctx.paths.claudeConfig,
    workDir: ctx.paths.work,
    oauthToken: ctx.token,
    path: process.env.PATH ?? "/usr/bin:/bin",
    home: homedir(),
    claudeBin: defaultConfig().claudeBin,
    sessionStore: store,
  });
}

async function readStdin(): Promise<string> {
  const chunks: Buffer[] = [];
  for await (const c of process.stdin) chunks.push(c as Buffer);
  return Buffer.concat(chunks).toString("utf8").trim();
}

async function main(): Promise<void> {
  const cmd = process.argv[2] ?? "run";
  const cfg = defaultConfig();
  switch (cmd) {
    case "set-token": {
      if (process.stdin.isTTY) process.stderr.write("Paste the token from `claude setup-token`, then press Ctrl-D:\n");
      const token = await readStdin();
      if (!/^[A-Za-z0-9._\-]{20,}$/.test(token)) throw new Error("That doesn't look like a setup token (expected one line, no spaces).");
      await secrets().set(TOKEN_ITEM, token);
      process.stdout.write("Stored. Run `wristline apps restart ledgerline` so the worker picks it up.\n");
      return;
    }
    case "clear-token": {
      const deleted = await secrets().delete(TOKEN_ITEM);
      process.stdout.write(deleted ? "Token removed.\n" : "No token was stored.\n");
      return;
    }
    case "status":
    case "wipe": {
      // Local-only: a detached worker with an in-memory transport (no hub, no agent runs).
      const [a] = memoryPair();
      const w = new LedgerlineWorker({ cfg, transport: a, secrets: secrets(), runtimeFactory, register: false });
      await w.start().catch(() => null);
      if (cmd === "status") {
        const s = await w.status();
        process.stdout.write(JSON.stringify({ ...s, offMarker: existsSync(cfg.offMarker), dataDir: paths(cfg).home }, null, 2) + "\n");
      } else {
        const r = await w.wipe("mac cli");
        process.stdout.write(`Mac AI is off. Deleted ${r.files} files (${r.bytes} bytes) and ${r.keychainItems} Keychain items.\n`);
      }
      await w.stop();
      process.exit(0);
      return;
    }
    case "run": {
      const transport: Transport = typeof process.send === "function" ? new NodeIpcTransport() : new StdioTransport();
      const w = new LedgerlineWorker({ cfg, transport, secrets: secrets(), runtimeFactory, schedule: true, onShutdown: () => process.exit(0) });
      transport.onClose(() => void w.stop().finally(() => process.exit(0)));
      for (const sig of ["SIGTERM", "SIGINT"] as const) process.on(sig, () => void w.stop().finally(() => process.exit(0)));
      await w.start();
      if (w.registerRefused) {
        process.stderr.write(`ledgerline-worker: the hub refused registration: ${w.registerRefused}\n`);
        await w.stop();
        process.exit(1);
      }
      return;
    }
    default:
      process.stderr.write(`unknown command ${cmd}\n`);
      process.exit(2);
  }
}

main().catch((e) => {
  process.stderr.write(`ledgerline-worker: ${(e as Error).message}\n`);
  process.exit(1);
});
