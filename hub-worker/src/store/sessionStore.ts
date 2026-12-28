/**
 * EncryptedFileStore: the Agent SDK SessionStore adapter (hub-architecture.md §6.2).
 * One file per transcript, one AES-GCM sealed line per entry, deduplicated by entry.uuid.
 * Layout: <root>/<b64url(projectKey)>/<b64url(sessionId)>[~<b64url(subpath)>].jsonl.enc
 * ("~" is outside the base64url alphabet, so main and subagent files never collide).
 * Structurally compatible with the SDK's `SessionStore` type (checked in sdkRuntime.ts).
 */
import { readFile, readdir, rm, stat } from "node:fs/promises";
import { join } from "node:path";
import { openJson, sealJson } from "../crypto/seal.js";
import { appendLine, ensureDir } from "./fsutil.js";

export interface StoreKey {
  projectKey: string;
  sessionId: string;
  subpath?: string;
}

export interface StoreEntry {
  type: string;
  uuid?: string;
  timestamp?: string;
  [k: string]: unknown;
}

const enc = (s: string) => Buffer.from(s, "utf8").toString("base64url");
const dec = (s: string) => Buffer.from(s, "base64url").toString("utf8");
const SUFFIX = ".jsonl.enc";
const SUB = "~";

export class EncryptedFileStore {
  private uuids = new Map<string, Set<string>>();
  private locks = new Map<string, Promise<unknown>>();

  constructor(private root: string, private dek: Buffer) {}

  private dir(projectKey: string): string {
    return join(this.root, enc(projectKey));
  }

  private file(k: StoreKey): string {
    if (k.subpath === "") throw new Error("empty subpath is invalid");
    const name = enc(k.sessionId) + (k.subpath ? SUB + enc(k.subpath) : "") + SUFFIX;
    return join(this.dir(k.projectKey), name);
  }

  private async readEntries(file: string): Promise<StoreEntry[] | null> {
    let raw: string;
    try {
      raw = await readFile(file, "utf8");
    } catch (e) {
      if ((e as NodeJS.ErrnoException).code === "ENOENT") return null;
      throw e;
    }
    const out: StoreEntry[] = [];
    for (const line of raw.split("\n")) {
      if (!line) continue;
      try {
        out.push(openJson<StoreEntry>(this.dek, "session", line));
      } catch {
        // torn last line after a crash: skip
      }
    }
    return out;
  }

  private async seen(file: string): Promise<Set<string>> {
    let s = this.uuids.get(file);
    if (!s) {
      s = new Set((await this.readEntries(file))?.flatMap((e) => (typeof e.uuid === "string" ? [e.uuid] : [])) ?? []);
      this.uuids.set(file, s);
    }
    return s;
  }

  private serial<T>(file: string, fn: () => Promise<T>): Promise<T> {
    const prev = this.locks.get(file) ?? Promise.resolve();
    const p = prev.then(fn, fn);
    this.locks.set(file, p.catch(() => {}));
    return p;
  }

  async append(key: StoreKey, entries: StoreEntry[]): Promise<void> {
    const file = this.file(key);
    await this.serial(file, async () => {
      await ensureDir(this.dir(key.projectKey));
      const seen = await this.seen(file);
      const lines: string[] = [];
      for (const e of entries) {
        if (typeof e.uuid === "string") {
          if (seen.has(e.uuid)) continue;
          seen.add(e.uuid);
        }
        lines.push(sealJson(this.dek, "session", e));
      }
      if (lines.length) await appendLine(file, lines.join("\n"));
    });
  }

  async load(key: StoreKey): Promise<StoreEntry[] | null> {
    const file = this.file(key);
    return this.serial(file, () => this.readEntries(file));
  }

  async listSessions(projectKey: string): Promise<Array<{ sessionId: string; mtime: number }>> {
    let names: string[];
    try {
      names = await readdir(this.dir(projectKey));
    } catch {
      return [];
    }
    const out: Array<{ sessionId: string; mtime: number }> = [];
    for (const n of names) {
      if (!n.endsWith(SUFFIX)) continue;
      const base = n.slice(0, -SUFFIX.length);
      if (base.includes(SUB)) continue; // subagent file
      const s = await stat(join(this.dir(projectKey), n));
      out.push({ sessionId: dec(base), mtime: Math.floor(s.mtimeMs) });
    }
    return out;
  }

  async listSubkeys(key: { projectKey: string; sessionId: string }): Promise<string[]> {
    let names: string[];
    try {
      names = await readdir(this.dir(key.projectKey));
    } catch {
      return [];
    }
    const prefix = enc(key.sessionId) + SUB;
    return names.filter((n) => n.startsWith(prefix) && n.endsWith(SUFFIX)).map((n) => dec(n.slice(prefix.length, -SUFFIX.length)));
  }

  /** Deletes a transcript; deleting the main key also deletes its subagent transcripts. */
  async delete(key: StoreKey): Promise<void> {
    const targets = [this.file(key)];
    if (!key.subpath) for (const sp of await this.listSubkeys(key)) targets.push(this.file({ ...key, subpath: sp }));
    for (const f of targets) {
      await this.serial(f, async () => {
        await rm(f, { force: true });
        this.uuids.delete(f);
      });
    }
  }

  /** Project keys that have transcripts (the SDK derives them from the session cwd). */
  async projects(): Promise<string[]> {
    try {
      return (await readdir(this.root, { withFileTypes: true })).filter((d) => d.isDirectory()).map((d) => dec(d.name));
    } catch {
      return [];
    }
  }

  /** Retention: deletes sessions of `projectKey` not modified since `olderThan`, except `keep`. */
  async sweep(projectKey: string, olderThan: number, keep: Set<string>): Promise<number> {
    let n = 0;
    for (const s of await this.listSessions(projectKey)) {
      if (keep.has(s.sessionId) || s.mtime >= olderThan) continue;
      await this.delete({ projectKey, sessionId: s.sessionId });
      n++;
    }
    return n;
  }
}
