/**
 * The replica of the phone's ledger (hub-architecture.md §4, §9).
 *
 * At rest: a node:sqlite file whose rows are AES-GCM sealed with the DEK (one blob per entity
 * row). node:sqlite has no SQLCipher, so encryption is per row rather than per page; only the
 * entity name and id are plaintext. On open, rows are decrypted into an in-memory database that
 * serves the read tools. The hub never writes the phone's ledger; this is a one-way copy.
 *
 * Review B7: each blob's AAD names its entity and id, so rows can't be swapped on disk, and an id
 * that looks like an identifier (a UTR, phone or account number, a VPA, a masked account) is
 * replaced by a keyed hash before it is stored or shown to the model.
 */
import { DatabaseSync } from "node:sqlite";
import { mkdirSync } from "node:fs";
import { dirname } from "node:path";
import { createHmac } from "node:crypto";
import { openJson, sealJson, SealError } from "../crypto/seal.js";
import { normaliseDigits } from "../agent/numbers.js";
import { MASKED_ACCOUNT_RE, VPA_RE } from "../util/text.js";
import { monthKey } from "../util/tz.js";
import {
  ENTITY_SCHEMAS, PlanSchema, REPLICA_SCHEMA, forbiddenKeysIn, isEntity,
  type Account, type Category, type EntityName, type Goal, type MonthAgg, type Plan, type Pocket, type SplitBalance, type Txn, type Wish,
} from "./schema.js";
import { resolvePeriod, type PeriodInput } from "./period.js";

export interface Op {
  seq: number;
  op: "upsert" | "delete";
  entity: string;
  data: unknown;
}

export interface ApplyResult {
  applied: number;
  skipped: number;
  rejected: Array<{ seq: number; reason: string }>;
  forbiddenDropped: number;
  haveSeq: number;
}

export interface SyncState {
  haveSeq: number;
  schema: number;
  /** Seq that the current sync session started from; null when no session is open. */
  sessionFrom: number | null;
  snapshot: boolean;
  lastSyncAt: number | null;
}

export type GroupBy = "category" | "merchant" | "account" | "day" | "week" | "method" | "person";

export interface SummaryRow {
  key: string;
  debitPaise: number;
  creditPaise: number;
  count: number;
}

const MINUTE = 60_000;

const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/**
 * True when a row id carries an identifier §9 keeps on the phone: a VPA, a masked account, or a
 * part (between separators) made only of 6+ digits (UTRs, phone and account numbers). Canonical
 * UUIDs are random, so an all-digit group in one is not an identifier.
 */
export function idLooksLikeIdentifier(id: string): boolean {
  if (UUID_RE.test(id)) return false;
  const s = normaliseDigits(id);
  if (VPA_RE.test(s) || MASKED_ACCOUNT_RE.test(s)) return true;
  return s.split(/[^\p{L}\p{N}]+/u).some((part) => part.length >= 6 && /^\d+$/.test(part));
}

/** Row context for the blob's AAD. */
export const rowContext = (entity: string, id: string) => `${entity}:${id}`;
const metaContext = (k: string) => `meta:${k}`;

export class SyncError extends Error {
  constructor(public code: "schema_unsupported" | "seq_mismatch" | "no_session", public haveSeq: number) {
    super(code);
  }
}

export class Replica {
  private disk: DatabaseSync;
  private mem: DatabaseSync;
  private maps = {
    goal: new Map<string, Goal>(),
    wish: new Map<string, Wish>(),
    account: new Map<string, Account>(),
    pocket: new Map<string, Pocket>(),
    split_balance: new Map<string, SplitBalance>(),
    month_agg: new Map<string, MonthAgg>(),
    category: new Map<string, Category>(),
  };
  private plan: Plan | null = null;
  private state: SyncState = { haveSeq: 0, schema: REPLICA_SCHEMA, sessionFrom: null, snapshot: false, lastSyncAt: null };

  private readonly idKey: Buffer;

  constructor(private file: string, private dek: Buffer, private zone: string) {
    this.idKey = createHmac("sha256", dek).update("ledgerline:replica-id").digest();
    if (file !== ":memory:") mkdirSync(dirname(file), { recursive: true, mode: 0o700 });
    this.disk = new DatabaseSync(file);
    this.disk.exec(`
      PRAGMA journal_mode=WAL;
      PRAGMA secure_delete=ON;
      CREATE TABLE IF NOT EXISTS rows (entity TEXT NOT NULL, id TEXT NOT NULL, blob TEXT NOT NULL, PRIMARY KEY (entity, id));
      CREATE TABLE IF NOT EXISTS meta (k TEXT PRIMARY KEY, blob TEXT NOT NULL);
    `);
    this.mem = new DatabaseSync(":memory:");
    this.mem.exec(`
      CREATE TABLE txn (id TEXT PRIMARY KEY, ts INTEGER, amount INTEGER, direction TEXT, status TEXT,
        account TEXT, category TEXT, merchant TEXT, kind TEXT, person TEXT, method TEXT, data TEXT);
      CREATE INDEX txn_ts ON txn(ts);
    `);
    this.load();
  }

  // ---------- loading / persistence ----------

  private load(): void {
    const rows = this.disk.prepare("SELECT entity, id, blob FROM rows").all() as Array<{ entity: string; id: string; blob: string }>;
    const reseal: Array<{ entity: string; oldId: string; data: { id: string } }> = [];
    for (const r of rows) {
      if (!isEntity(r.entity)) continue;
      let data: { id: string };
      let legacy = false;
      try {
        data = openJson(this.dek, "replica", r.blob, rowContext(r.entity, r.id));
      } catch (e) {
        if (!(e instanceof SealError)) throw e;
        // Sealed by an older build (purpose-only AAD): accepted only if the blob is this row's.
        data = openJson(this.dek, "replica", r.blob);
        legacy = true;
      }
      if (data?.id !== r.id) throw new SealError(`replica row ${r.entity} does not match its entity and id`);
      const clean = this.withSafeIds(r.entity, data);
      if (legacy || clean.replaced) reseal.push({ entity: r.entity, oldId: r.id, data });
      // Saved by a build with fewer fields: the schema fills in what it didn't know.
      const full = ENTITY_SCHEMAS[r.entity].safeParse(clean.data);
      this.putMem(r.entity, (full.success ? full.data : clean.data) as never);
    }
    const st = this.disk.prepare("SELECT blob FROM meta WHERE k = 'state'").get() as { blob: string } | undefined;
    if (st) this.state = { ...this.state, ...this.openMeta<SyncState>("state", st.blob), sessionFrom: null };
    const pl = this.disk.prepare("SELECT blob FROM meta WHERE k = 'plan'").get() as { blob: string } | undefined;
    if (pl) this.plan = this.openMeta<Plan>("plan", pl.blob);
    if (reseal.length) {
      // Re-seal migrated rows under the bound AAD and re-key any identifier-shaped id.
      const del = this.disk.prepare("DELETE FROM rows WHERE entity = ? AND id = ?");
      const put = this.disk.prepare("INSERT OR REPLACE INTO rows (entity, id, blob) VALUES (?,?,?)");
      this.disk.exec("BEGIN");
      try {
        for (const x of reseal) {
          const clean = this.withSafeIds(x.entity, x.data);
          del.run(x.entity, x.oldId);
          put.run(x.entity, clean.id, sealJson(this.dek, "replica", clean.data, rowContext(x.entity, clean.id)));
        }
        this.disk.exec("COMMIT");
      } catch (e) {
        this.disk.exec("ROLLBACK");
        throw e;
      }
    }
  }

  private openMeta<T>(k: string, blob: string): T {
    try {
      return openJson<T>(this.dek, "replica", blob, metaContext(k));
    } catch (e) {
      if (!(e instanceof SealError)) throw e;
      const v = openJson<T>(this.dek, "replica", blob); // older build; re-sealed on the next save
      this.disk.prepare("INSERT OR REPLACE INTO meta (k, blob) VALUES (?, ?)").run(k, sealJson(this.dek, "replica", v, metaContext(k)));
      return v;
    }
  }

  /** The id under which the replica keeps a phone id: itself, or a keyed hash if it looks like an identifier. */
  safeId(id: string): string {
    if (!idLooksLikeIdentifier(id)) return id;
    return "h_" + createHmac("sha256", this.idKey).update(id).digest("hex").slice(0, 24);
  }

  /** The row with its own id and its references (goalId, splitId) made safe. Counts replacements. */
  private withSafeIds(_entity: string, data: { id: string; [k: string]: unknown }): { id: string; data: any; replaced: number } {
    let replaced = 0;
    const out: Record<string, unknown> = { ...data };
    for (const k of ["id", "goalId", "splitId"]) {
      const v = out[k];
      if (typeof v === "string" && v) {
        const safe = this.safeId(v);
        if (safe !== v) {
          out[k] = safe;
          replaced++;
        }
      }
    }
    return { id: out.id as string, data: out, replaced };
  }

  private putMem(entity: EntityName, data: any): void {
    if (entity === "transaction") {
      const t = data as Txn;
      this.mem
        .prepare(`INSERT OR REPLACE INTO txn (id, ts, amount, direction, status, account, category, merchant, kind, person, method, data)
                  VALUES (?,?,?,?,?,?,?,?,?,?,?,?)`)
        .run(t.id, t.ts, t.amountPaise, t.direction, t.status, t.accountAlias, t.category, t.merchant, t.merchantKind, t.personLabel, t.method, JSON.stringify(t));
    } else {
      (this.maps[entity] as Map<string, unknown>).set(data.id, data);
    }
  }

  private delMem(entity: EntityName, id: string): void {
    if (entity === "transaction") this.mem.prepare("DELETE FROM txn WHERE id = ?").run(id);
    else this.maps[entity].delete(id);
  }

  private saveState(): void {
    const { sessionFrom: _s, ...persist } = this.state;
    this.disk.prepare("INSERT OR REPLACE INTO meta (k, blob) VALUES ('state', ?)").run(sealJson(this.dek, "replica", persist, metaContext("state")));
  }

  private clearAll(): void {
    this.disk.exec("DELETE FROM rows; DELETE FROM meta;");
    this.mem.exec("DELETE FROM txn;");
    for (const m of Object.values(this.maps)) m.clear();
    this.plan = null;
  }

  close(): void {
    try {
      this.disk.close();
    } catch {}
    try {
      this.mem.close();
    } catch {}
  }

  // ---------- sync (§4) ----------

  syncState(): SyncState {
    return { ...this.state };
  }

  /** ledger.sync.begin. Throws SyncError with the seq the phone must resend from. */
  begin(schema: number, fromSeq: number, snapshot: boolean): SyncState {
    if (schema !== REPLICA_SCHEMA) throw new SyncError("schema_unsupported", this.state.haveSeq);
    if (snapshot) {
      this.clearAll();
      this.state = { haveSeq: 0, schema, sessionFrom: 0, snapshot: true, lastSyncAt: this.state.lastSyncAt };
      this.saveState();
      return this.syncState();
    }
    if (fromSeq !== this.state.haveSeq) throw new SyncError("seq_mismatch", this.state.haveSeq);
    this.state.sessionFrom = fromSeq;
    this.state.snapshot = false;
    return this.syncState();
  }

  /** ledger.ops batch. Idempotent: ops at or below haveSeq are skipped. */
  apply(ops: Op[]): ApplyResult {
    if (this.state.sessionFrom === null) throw new SyncError("no_session", this.state.haveSeq);
    const res: ApplyResult = { applied: 0, skipped: 0, rejected: [], forbiddenDropped: 0, haveSeq: this.state.haveSeq };
    const upsert = this.disk.prepare("INSERT OR REPLACE INTO rows (entity, id, blob) VALUES (?,?,?)");
    const del = this.disk.prepare("DELETE FROM rows WHERE entity = ? AND id = ?");
    let last = this.state.snapshot ? 0 : this.state.haveSeq;
    this.disk.exec("BEGIN");
    try {
      for (const op of ops) {
        if (!this.state.snapshot && op.seq <= last) {
          res.skipped++;
          continue;
        }
        if (this.state.snapshot && op.seq < last) {
          res.rejected.push({ seq: op.seq, reason: "out_of_order" });
          continue;
        }
        last = op.seq;
        if (!isEntity(op.entity)) {
          res.rejected.push({ seq: op.seq, reason: "unknown_entity" });
          continue;
        }
        if (op.op === "delete") {
          const raw = typeof (op.data as { id?: unknown })?.id === "string" ? (op.data as { id: string }).id : null;
          const id = raw ? this.safeId(raw) : null;
          if (!id) {
            res.rejected.push({ seq: op.seq, reason: "missing_id" });
            continue;
          }
          del.run(op.entity, id);
          this.delMem(op.entity, id);
          res.applied++;
          continue;
        }
        res.forbiddenDropped += forbiddenKeysIn(op.data).length;
        const parsed = ENTITY_SCHEMAS[op.entity].safeParse(op.data);
        if (!parsed.success) {
          res.rejected.push({ seq: op.seq, reason: "invalid_" + op.entity });
          continue;
        }
        const safe = this.withSafeIds(op.entity, parsed.data as { id: string });
        res.forbiddenDropped += safe.replaced;
        let data: any = safe.data;
        if (op.entity === "transaction") data = { ...data, ts: Math.floor(data.ts / MINUTE) * MINUTE };
        upsert.run(op.entity, data.id, sealJson(this.dek, "replica", data, rowContext(op.entity, data.id)));
        this.putMem(op.entity, data);
        res.applied++;
      }
      if (!this.state.snapshot) this.state.haveSeq = Math.max(this.state.haveSeq, last);
      this.saveState();
      this.disk.exec("COMMIT");
    } catch (e) {
      this.disk.exec("ROLLBACK");
      throw e;
    }
    res.haveSeq = this.state.haveSeq;
    return res;
  }

  /** ledger.sync.end: stores the plan block, closes the session, prunes beyond the window. */
  end(seq: number, plan: unknown, now: number, detailMonths: number): { haveSeq: number; planAccepted: boolean; pruned: number } {
    if (this.state.sessionFrom === null) throw new SyncError("no_session", this.state.haveSeq);
    let planAccepted = false;
    if (plan !== undefined && plan !== null) {
      const p = PlanSchema.safeParse(plan);
      if (p.success) {
        this.plan = p.data;
        this.disk.prepare("INSERT OR REPLACE INTO meta (k, blob) VALUES ('plan', ?)").run(sealJson(this.dek, "replica", p.data, metaContext("plan")));
        planAccepted = true;
      }
    }
    this.state.haveSeq = this.state.snapshot ? seq : Math.max(this.state.haveSeq, seq);
    this.state.sessionFrom = null;
    this.state.snapshot = false;
    this.state.lastSyncAt = now;
    this.saveState();
    const pruned = this.prune(now, detailMonths);
    return { haveSeq: this.state.haveSeq, planAccepted, pruned };
  }

  /** Folds transactions older than the detail window into monthly aggregates (Q9). */
  prune(now: number, detailMonths: number): number {
    const d = new Date(now);
    const cutoff = Date.UTC(d.getUTCFullYear(), d.getUTCMonth() - detailMonths, d.getUTCDate());
    const old = this.mem.prepare("SELECT data FROM txn WHERE ts < ?").all(cutoff) as Array<{ data: string }>;
    if (!old.length) return 0;
    const upsert = this.disk.prepare("INSERT OR REPLACE INTO rows (entity, id, blob) VALUES (?,?,?)");
    const del = this.disk.prepare("DELETE FROM rows WHERE entity = 'transaction' AND id = ?");
    this.disk.exec("BEGIN");
    try {
      for (const r of old) {
        const t = JSON.parse(r.data) as Txn;
        if (t.status === "success") {
          const month = monthKey(t.ts, this.zone);
          const category = t.category ?? "uncategorised";
          const id = `${month}:${category}`.slice(0, 64);
          const cur = this.maps.month_agg.get(id) ?? { id, month, category, debitPaise: 0, creditPaise: 0, count: 0 };
          const next: MonthAgg = {
            ...cur,
            debitPaise: cur.debitPaise + (t.direction === "debit" ? t.amountPaise : 0),
            creditPaise: cur.creditPaise + (t.direction === "credit" ? t.amountPaise : 0),
            count: cur.count + 1,
          };
          this.maps.month_agg.set(id, next);
          upsert.run("month_agg", id, sealJson(this.dek, "replica", next, rowContext("month_agg", id)));
        }
        del.run(t.id);
        this.mem.prepare("DELETE FROM txn WHERE id = ?").run(t.id);
      }
      this.disk.exec("COMMIT");
    } catch (e) {
      this.disk.exec("ROLLBACK");
      throw e;
    }
    return old.length;
  }

  // ---------- reads for the agent's tools (§6.4) ----------

  getPlan(): Plan | null {
    return this.plan;
  }

  counts(): Record<string, number> {
    const n = (this.mem.prepare("SELECT COUNT(*) AS n FROM txn").get() as { n: number }).n;
    return { transaction: n, ...Object.fromEntries(Object.entries(this.maps).map(([k, m]) => [k, m.size])) };
  }

  summary(period: PeriodInput, groupBy: GroupBy, now: number): { range: { from: number; to: number; label: string }; rows: SummaryRow[]; totals: SummaryRow; pendingPaise: number; failedCount: number; spentPaise: number; incomePaise: number } {
    const range = resolvePeriod(period, now, this.zone);
    const rows = this.mem
      .prepare("SELECT data FROM txn WHERE ts >= ? AND ts < ?")
      .all(range.from, range.to) as Array<{ data: string }>;
    const groups = new Map<string, SummaryRow>();
    const totals: SummaryRow = { key: "total", debitPaise: 0, creditPaise: 0, count: 0 };
    let pendingPaise = 0;
    let failedCount = 0;
    let spentPaise = 0;
    let incomePaise = 0;
    for (const r of rows) {
      const t = JSON.parse(r.data) as Txn;
      if (t.status === "failed") {
        failedCount++;
        continue; // FAILED never counts in totals (BUILD-SPEC)
      }
      if (t.status === "pending") {
        if (t.direction === "debit") pendingPaise += t.amountPaise;
        continue;
      }
      const key = this.groupKey(t, groupBy);
      const g = groups.get(key) ?? { key, debitPaise: 0, creditPaise: 0, count: 0 };
      if (this.isSpending(t)) spentPaise += t.amountPaise;
      if (this.isIncome(t)) incomePaise += t.amountPaise;
      if (t.direction === "debit") {
        g.debitPaise += t.amountPaise;
        totals.debitPaise += t.amountPaise;
      } else {
        g.creditPaise += t.amountPaise;
        totals.creditPaise += t.amountPaise;
      }
      g.count++;
      totals.count++;
      groups.set(key, g);
    }
    // Monthly aggregates cover months beyond the detail window (category grouping only).
    if (groupBy === "category" || groupBy === "week" || groupBy === "day") {
      for (const a of this.maps.month_agg.values()) {
        const [y, m] = a.month.split("-").map(Number);
        const start = Date.UTC(y, m - 1, 1);
        if (start < range.from || start >= range.to) continue;
        const key = groupBy === "category" ? a.category : a.month;
        const g = groups.get(key) ?? { key, debitPaise: 0, creditPaise: 0, count: 0 };
        g.debitPaise += a.debitPaise;
        g.creditPaise += a.creditPaise;
        g.count += a.count;
        totals.debitPaise += a.debitPaise;
        totals.creditPaise += a.creditPaise;
        totals.count += a.count;
        groups.set(key, g);
      }
    }
    const out = [...groups.values()].sort((a, b) => b.debitPaise - a.debitPaise || b.creditPaise - a.creditPaise || a.key.localeCompare(b.key));
    return { range, rows: out, totals, pendingPaise, failedCount, spentPaise, incomePaise };
  }

  private kindOf(t: Txn): Category["kind"] | null {
    return t.category ? ([...this.maps.category.values()].find((c) => c.name === t.category)?.kind ?? null) : null;
  }

  /** Money that left for good: not a move between the owner's own accounts, not savings. */
  isSpending(t: Txn): boolean {
    const k = this.kindOf(t);
    return t.status === "success" && t.direction === "debit" && k !== "TRANSFER" && k !== "SAVING";
  }

  isIncome(t: Txn): boolean {
    return t.status === "success" && t.direction === "credit" && this.kindOf(t) !== "TRANSFER";
  }

  private groupKey(t: Txn, g: GroupBy): string {
    switch (g) {
      case "category":
        return t.category ?? "uncategorised";
      case "merchant":
        return t.merchant ?? t.personLabel ?? "unknown";
      case "account":
        return t.accountAlias ?? "unknown";
      case "method":
        return t.method ?? "unknown";
      case "person":
        return t.personLabel ?? "none";
      case "day": {
        return new Date(t.ts + this.offset(t.ts)).toISOString().slice(0, 10);
      }
      case "week": {
        const local = new Date(t.ts + this.offset(t.ts));
        const dow = (local.getUTCDay() + 6) % 7;
        const monday = new Date(Date.UTC(local.getUTCFullYear(), local.getUTCMonth(), local.getUTCDate() - dow));
        return "wk " + monday.toISOString().slice(0, 10);
      }
    }
  }

  private offset(ms: number): number {
    // local = utc + offset; cheap path through Intl via monthKey's helper
    const p = new Intl.DateTimeFormat("en-US", { timeZone: this.zone, hourCycle: "h23", year: "numeric", month: "2-digit", day: "2-digit", hour: "2-digit", minute: "2-digit" }).formatToParts(new Date(ms));
    const g = (t: string) => Number(p.find((x) => x.type === t)?.value ?? 0);
    return Date.UTC(g("year"), g("month") - 1, g("day"), g("hour") % 24, g("minute")) - Math.floor(ms / MINUTE) * MINUTE;
  }

  transactions(f: {
    period?: PeriodInput;
    category?: string;
    merchantContains?: string;
    direction?: "debit" | "credit";
    status?: "success" | "failed" | "pending";
    minPaise?: number;
    maxPaise?: number;
    limit?: number;
  }, now: number): Txn[] {
    const range = resolvePeriod(f.period ?? "all", now, this.zone);
    const where: string[] = ["ts >= ?", "ts < ?"];
    const args: Array<string | number> = [range.from, range.to];
    if (f.category) {
      where.push("lower(category) = lower(?)");
      args.push(f.category);
    }
    if (f.merchantContains) {
      // Anything the owner might call it: the shop or person, the UPI id, the reference or their own note.
      where.push("instr(lower(ifnull(merchant,'') || ' ' || ifnull(person,'') || ' ' || ifnull(json_extract(data,'$.upiId'),'') || ' ' || ifnull(json_extract(data,'$.reference'),'') || ' ' || ifnull(json_extract(data,'$.note'),'')), lower(?)) > 0");
      args.push(f.merchantContains);
    }
    if (f.direction) {
      where.push("direction = ?");
      args.push(f.direction);
    }
    if (f.status) {
      where.push("status = ?");
      args.push(f.status);
    }
    if (f.minPaise !== undefined) {
      where.push("amount >= ?");
      args.push(f.minPaise);
    }
    if (f.maxPaise !== undefined) {
      where.push("amount <= ?");
      args.push(f.maxPaise);
    }
    const limit = Math.min(Math.max(f.limit ?? 20, 1), 200);
    const rows = this.mem.prepare(`SELECT data FROM txn WHERE ${where.join(" AND ")} ORDER BY ts DESC LIMIT ${limit}`).all(...args) as Array<{ data: string }>;
    return rows.map((r) => JSON.parse(r.data) as Txn);
  }

  /** Every payment, oldest first. */
  allTransactions(): Txn[] {
    const rows = this.mem.prepare("SELECT data FROM txn ORDER BY ts").all() as Array<{ data: string }>;
    return rows.map((r) => JSON.parse(r.data) as Txn);
  }

  transaction(id: string): Txn | null {
    const r = this.mem.prepare("SELECT data FROM txn WHERE id = ?").get(id) as { data: string } | undefined;
    return r ? (JSON.parse(r.data) as Txn) : null;
  }

  categoryList(): Category[] {
    return [...this.maps.category.values()].sort((a, b) => a.name.localeCompare(b.name));
  }

  goals(): Goal[] {
    return [...this.maps.goal.values()].sort((a, b) => b.priority - a.priority || a.name.localeCompare(b.name));
  }

  wishes(): Wish[] {
    return [...this.maps.wish.values()].sort((a, b) => b.wantLevel - a.wantLevel || a.pricePaise - b.pricePaise);
  }

  accounts(): Account[] {
    return [...this.maps.account.values()];
  }

  pockets(): Pocket[] {
    return [...this.maps.pocket.values()];
  }

  splitBalances(): SplitBalance[] {
    return [...this.maps.split_balance.values()];
  }

  has(entity: EntityName, id: string): boolean {
    if (entity === "transaction") return !!this.mem.prepare("SELECT 1 FROM txn WHERE id = ?").get(id);
    return this.maps[entity].has(id);
  }

  categories(): string[] {
    return (this.mem.prepare("SELECT DISTINCT category FROM txn WHERE category IS NOT NULL").all() as Array<{ category: string }>).map((r) => r.category);
  }
}
