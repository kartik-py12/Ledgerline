/**
 * Secrets behind one interface: the replica DEK (32 random bytes) and the Claude token for the
 * agent. On the Mac they live in the login Keychain (`security` CLI); tests use a file-backed
 * provider in a temp dir. Values are never logged.
 */
import { execFile } from "node:child_process";
import { randomBytes } from "node:crypto";
import { mkdir, readFile, rm, writeFile } from "node:fs/promises";
import { dirname, join } from "node:path";

export const DEK_ITEM = "wristline-ledgerline-dek";
export const TOKEN_ITEM = "wristline-ledgerline-claude";

export interface SecretProvider {
  /** Returns the secret or null when it isn't set. */
  get(item: string): Promise<string | null>;
  set(item: string, value: string): Promise<void>;
  /** Deletes the secret; resolves true when something was deleted. */
  delete(item: string): Promise<boolean>;
  readonly kind: "keychain" | "file" | "memory";
}

/** Loads the DEK, creating one on first use. */
export async function loadOrCreateDek(p: SecretProvider): Promise<Buffer> {
  const have = await p.get(DEK_ITEM);
  if (have) {
    const k = Buffer.from(have, "base64");
    if (k.length === 32) return k;
    throw new Error("Stored Ledgerline DEK is malformed; turn Mac AI off and on to reset it.");
  }
  const k = randomBytes(32);
  await p.set(DEK_ITEM, k.toString("base64"));
  return k;
}

function run(cmd: string, args: string[], timeoutMs = 5000): Promise<{ code: number; stdout: string; stderr: string }> {
  return new Promise((resolve) => {
    execFile(cmd, args, { timeout: timeoutMs, maxBuffer: 1 << 20 }, (err, stdout, stderr) => {
      const code = err ? (typeof (err as NodeJS.ErrnoException & { code?: unknown }).code === "number" ? Number((err as { code: number }).code) : 1) : 0;
      resolve({ code, stdout: String(stdout), stderr: String(stderr) });
    });
  });
}

/** macOS login Keychain via /usr/bin/security. Account name is fixed so items are easy to find. */
export class KeychainSecrets implements SecretProvider {
  readonly kind = "keychain" as const;
  constructor(private account = "ledgerline", private bin = "/usr/bin/security") {}

  async get(item: string): Promise<string | null> {
    const r = await run(this.bin, ["find-generic-password", "-a", this.account, "-s", item, "-w"]);
    const v = r.stdout.trim();
    return r.code === 0 && v ? v : null;
  }

  async set(item: string, value: string): Promise<void> {
    // -U updates an existing item. The value is passed as an argument, which is visible to
    // other processes of the same user for a moment; acceptable for the single-user threat model
    // in hub-architecture.md §3.1 (same macOS user is not a boundary).
    const r = await run(this.bin, ["add-generic-password", "-U", "-a", this.account, "-s", item, "-w", value]);
    if (r.code !== 0) throw new Error(`Keychain write failed for ${item}`);
  }

  async delete(item: string): Promise<boolean> {
    const r = await run(this.bin, ["delete-generic-password", "-a", this.account, "-s", item]);
    return r.code === 0;
  }
}

/** Test / non-mac provider: one 0600 file per item under a directory. */
export class FileSecrets implements SecretProvider {
  readonly kind = "file" as const;
  constructor(private dir: string) {}

  private path(item: string): string {
    if (!/^[a-z0-9.-]+$/i.test(item)) throw new Error("bad secret item name");
    return join(this.dir, item);
  }

  async get(item: string): Promise<string | null> {
    try {
      const v = (await readFile(this.path(item), "utf8")).trim();
      return v || null;
    } catch {
      return null;
    }
  }

  async set(item: string, value: string): Promise<void> {
    const p = this.path(item);
    await mkdir(dirname(p), { recursive: true, mode: 0o700 });
    await writeFile(p, value, { mode: 0o600 });
  }

  async delete(item: string): Promise<boolean> {
    try {
      await rm(this.path(item));
      return true;
    } catch {
      return false;
    }
  }
}

export class MemorySecrets implements SecretProvider {
  readonly kind = "memory" as const;
  private m = new Map<string, string>();
  async get(item: string) {
    return this.m.get(item) ?? null;
  }
  async set(item: string, value: string) {
    this.m.set(item, value);
  }
  async delete(item: string) {
    return this.m.delete(item);
  }
}
