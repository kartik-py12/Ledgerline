/**
 * The agent's own log (hub-architecture.md §6.5): append-only JSONL, one AES-GCM sealed line per
 * entry, one file per month (YYYY-MM.jsonl.enc), kept `retentionMonths`. Readers: the phone
 * (agent.log.page) and the agent (log_recent). Full tool results are never logged.
 */
import { readFile, readdir, rm } from "node:fs/promises";
import { join } from "node:path";
import { openJson, sealJson } from "../crypto/seal.js";
import { monthKey } from "../util/tz.js";
import { appendLine, ensureDir } from "./fsutil.js";
import { cleanLine } from "../util/text.js";

export type LogKind = "ask" | "answer" | "insight" | "proposal" | "tool" | "limit" | "error" | "epoch" | "notes" | "wipe";

export interface LogEntry {
  ts: number;
  kind: LogKind;
  device?: string;
  /** The question or the spoken answer; capped at 300 chars. */
  text?: string;
  tools?: Array<{ name: string; args: string }>;
  snapshotSeq?: number;
  tokens?: number;
  durationMs?: number;
  code?: string;
  askId?: string;
}

const FILE_RE = /^(\d{4}-\d{2})\.jsonl\.enc$/;

export class AgentLog {
  private chain: Promise<unknown> = Promise.resolve();

  constructor(private dir: string, private dek: Buffer, private zone: string, private retentionMonths: number) {}

  append(e: LogEntry): Promise<void> {
    const entry: LogEntry = { ...e, text: e.text === undefined ? undefined : cleanLine(e.text, 300) };
    const file = join(this.dir, `${monthKey(entry.ts, this.zone)}.jsonl.enc`);
    const p = this.chain.then(async () => {
      await ensureDir(this.dir);
      await appendLine(file, sealJson(this.dek, "log", entry));
    });
    this.chain = p.catch(() => {});
    return p;
  }

  private async files(): Promise<string[]> {
    try {
      return (await readdir(this.dir)).filter((f) => FILE_RE.test(f)).sort();
    } catch {
      return [];
    }
  }

  /** Newest first, entries strictly older than `before` (ms), at most `limit`. Bad lines are skipped. */
  async page(limit: number, before = Number.POSITIVE_INFINITY): Promise<{ entries: LogEntry[]; next: number | null }> {
    await this.chain;
    const out: LogEntry[] = [];
    const files = (await this.files()).reverse();
    for (const f of files) {
      const lines = (await readFile(join(this.dir, f), "utf8")).split("\n").filter(Boolean).reverse();
      for (const l of lines) {
        try {
          const e = openJson<LogEntry>(this.dek, "log", l);
          if (e.ts < before) out.push(e);
        } catch {
          // a torn or foreign line: skip it, never fail the page
        }
      }
      if (out.length >= limit + 1) break;
    }
    out.sort((a, b) => b.ts - a.ts);
    const page = out.slice(0, limit);
    return { entries: page, next: out.length > limit ? page[page.length - 1].ts : null };
  }

  async recent(n: number): Promise<LogEntry[]> {
    return (await this.page(n)).entries;
  }

  /** Deletes month files older than the retention window. Returns the number deleted. */
  async enforceRetention(now: number): Promise<number> {
    const d = new Date(now);
    const keepFrom = new Date(Date.UTC(d.getUTCFullYear(), d.getUTCMonth() - (this.retentionMonths - 1), 1)).toISOString().slice(0, 7);
    let n = 0;
    for (const f of await this.files()) {
      const m = FILE_RE.exec(f)![1];
      if (m < keepFrom) {
        await rm(join(this.dir, f), { force: true });
        n++;
      }
    }
    return n;
  }
}
