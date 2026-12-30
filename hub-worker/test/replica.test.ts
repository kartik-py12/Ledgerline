import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { sealJson } from "../src/crypto/seal.js";
import { briefing } from "../src/agent/briefing.js";
import { Replica, rowContext, SyncError } from "../src/replica/replica.js";
import { resolvePeriod } from "../src/replica/period.js";
import { dayKey, localParts, localToUtc, startOfLocalDay } from "../src/util/tz.js";
import { key, seedOps, seedPlan, tmp, T0, ZONE, DAY } from "./helpers.js";

function fresh() {
  const t = tmp();
  const k = key();
  const file = join(t.dir, "replica.db");
  return { t, k, file, r: new Replica(file, k, ZONE) };
}

test("sync: snapshot, ops, end; summary excludes failed; plan stored", () => {
  const { t, r } = fresh();
  try {
    r.begin(1, 0, true);
    const ops = seedOps();
    const res = r.apply(ops);
    assert.equal(res.rejected.length, 0);
    const end = r.end(ops.length, seedPlan(), T0, 18);
    assert.equal(end.haveSeq, ops.length);
    assert.equal(end.planAccepted, true);
    const s = r.summary("this_month", "category", T0);
    const food = s.rows.find((x) => x.key === "food")!;
    assert.equal(food.debitPaise, 25000 + 42000 + 18000 + 9000 + 65000);
    assert.equal(s.failedCount, 1);
    assert.ok(!s.rows.some((x) => x.key === "shopping" && x.debitPaise === 349900 + 50000), "failed txn never counts");
    assert.equal(r.getPlan()!.safeToSpendTodayPaise, 85000);
  } finally {
    r.close();
    t.cleanup();
  }
});

test("sync: incremental with seq check, idempotent replays, deletes", () => {
  const { t, r } = fresh();
  try {
    r.begin(1, 0, true);
    r.apply(seedOps());
    r.end(15, null, T0, 18);
    assert.throws(() => r.begin(1, 3, false), (e: unknown) => e instanceof SyncError && e.code === "seq_mismatch" && e.haveSeq === 15);
    assert.throws(() => r.begin(2, 15, false), (e: unknown) => e instanceof SyncError && e.code === "schema_unsupported");
    r.begin(1, 15, false);
    const res = r.apply([
      { seq: 10, op: "upsert", entity: "transaction", data: { id: "dup", ts: T0, amountPaise: 1, direction: "debit" } },
      { seq: 16, op: "delete", entity: "transaction", data: { id: "t1" } },
      { seq: 17, op: "upsert", entity: "nope", data: {} },
    ]);
    assert.equal(res.skipped, 1);
    assert.equal(res.applied, 1);
    assert.deepEqual(res.rejected, [{ seq: 17, reason: "unknown_entity" }]);
    assert.equal(r.has("transaction", "t1"), false);
    assert.equal(r.has("transaction", "dup"), false);
    assert.throws(() => r.end(17, null, T0, 18) && r.apply([]), SyncError);
  } finally {
    r.close();
    t.cleanup();
  }
});

test("everything about a payment is kept; account secrets and raw text are dropped", () => {
  const { t, k, file, r } = fresh();
  try {
    r.begin(1, 0, true);
    const res = r.apply([
      {
        seq: 1,
        op: "upsert",
        entity: "transaction",
        data: {
          id: "x1",
          ts: T0 + 12_345,
          amountPaise: 9900,
          direction: "debit",
          merchant: "pay chai.wala@okaxis now",
          personLabel: "Asha Verma",
          upiId: "chai.wala@okaxis",
          reference: "123456789012",
          upiPin: "0000",
          otp: "111111",
          rawExcerpt: "Rs 99 debited from A/c XX1234",
        },
      },
    ]);
    assert.equal(res.forbiddenDropped, 3);
    r.end(1, null, T0, 18);
    const [row] = r.transactions({ period: "all" }, T0);
    assert.equal(row.ts % 60_000, 0);
    assert.equal(row.merchant, "pay chai.wala@okaxis now");
    assert.equal(row.personLabel, "Asha Verma");
    assert.equal(row.upiId, "chai.wala@okaxis");
    assert.equal(row.reference, "123456789012");
    assert.ok(!("upiPin" in row) && !("otp" in row) && !("rawExcerpt" in row));
    for (const q of ["CHAI.WALA", "123456789012", "asha"]) assert.equal(r.transactions({ merchantContains: q }, T0).length, 1, q);
    r.close();
    // At rest: rows are sealed; nothing payee-written is readable in the file.
    const raw = readFileSync(file).toString("latin1");
    assert.ok(!raw.includes("Asha") && !raw.includes("chai"), "rows are sealed at rest");
    const again = new Replica(file, k, ZONE);
    assert.equal(again.transactions({ period: "all" }, T0).length, 1, "reopens from the sealed file");
    again.close();
  } finally {
    t.cleanup();
  }
});

test("retention: transactions older than the window fold into monthly aggregates", () => {
  const { t, r } = fresh();
  try {
    r.begin(1, 0, true);
    r.apply([
      { seq: 1, op: "upsert", entity: "transaction", data: { id: "old1", ts: T0 - 600 * DAY, amountPaise: 10000, direction: "debit", category: "food" } },
      { seq: 2, op: "upsert", entity: "transaction", data: { id: "old2", ts: T0 - 600 * DAY + 3600_000, amountPaise: 5000, direction: "debit", category: "food" } },
      { seq: 3, op: "upsert", entity: "transaction", data: { id: "new", ts: T0, amountPaise: 700, direction: "debit", category: "food" } },
    ]);
    const end = r.end(3, null, T0, 18);
    assert.equal(end.pruned, 2);
    assert.equal(r.has("transaction", "old1"), false);
    const all = r.summary("all", "category", T0);
    assert.equal(all.rows.find((x) => x.key === "food")!.debitPaise, 15700);
  } finally {
    r.close();
    t.cleanup();
  }
});

test("periods and zone helpers (IST, weeks from Monday)", () => {
  const p = localParts(T0, ZONE);
  assert.deepEqual([p.year, p.month, p.day, p.hour, p.weekday], [2026, 12, 28, 10, 1]);
  assert.equal(dayKey(startOfLocalDay(T0, ZONE), ZONE), "2026-12-28");
  const w = resolvePeriod("this_week", T0, ZONE);
  assert.equal(w.from, localToUtc(2026, 12, 28, 0, 0, ZONE));
  const lm = resolvePeriod("last_month", T0, ZONE);
  assert.equal(dayKey(lm.from, ZONE), "2026-11-01");
  assert.equal(dayKey(lm.to, ZONE), "2026-12-01");
  const y = resolvePeriod("yesterday", T0, ZONE);
  assert.equal(y.to - y.from, DAY);
});

test("B7: a sealed row is bound to its entity and id; swapping blobs on disk is detected", async () => {
  const { t, k, file, r } = fresh();
  try {
    r.begin(1, 0, true);
    r.apply(seedOps());
    r.end(15, null, T0, 18);
    r.close();
    const { DatabaseSync } = await import("node:sqlite");
    const db = new DatabaseSync(file);
    const rows = db.prepare("SELECT entity, id, blob FROM rows WHERE entity = 'transaction' ORDER BY id LIMIT 2").all() as Array<{ id: string; blob: string }>;
    assert.equal(rows.length, 2);
    // Swap two transactions' blobs (an attacker with disk access but not the key).
    db.prepare("UPDATE rows SET blob = ? WHERE entity = 'transaction' AND id = ?").run(rows[1].blob, rows[0].id);
    db.prepare("UPDATE rows SET blob = ? WHERE entity = 'transaction' AND id = ?").run(rows[0].blob, rows[1].id);
    // Or move a goal's blob under a wish row.
    db.close();
    assert.throws(() => new Replica(file, k, ZONE), /authentication|does not match/);
  } finally {
    t.cleanup();
  }
});

test("B7: rows sealed before the binding (purpose-only AAD) still open, once, and are re-sealed", async () => {
  const { t, k, file, r } = fresh();
  try {
    r.begin(1, 0, true);
    r.apply(seedOps());
    r.end(15, null, T0, 18);
    r.close();
    const { DatabaseSync } = await import("node:sqlite");
    const { openJson, sealJson } = await import("../src/crypto/seal.js");
    const db = new DatabaseSync(file);
    const rows = db.prepare("SELECT entity, id, blob FROM rows").all() as Array<{ entity: string; id: string; blob: string }>;
    // Rewrite every row the way older builds sealed it.
    for (const row of rows) {
      const data = openJson(k, "replica", row.blob, `${row.entity}:${row.id}`);
      db.prepare("UPDATE rows SET blob = ? WHERE entity = ? AND id = ?").run(sealJson(k, "replica", data), row.entity, row.id);
    }
    db.close();
    const again = new Replica(file, k, ZONE);
    assert.equal(again.has("transaction", "t1"), true);
    again.close();
    const db2 = new DatabaseSync(file);
    const one = db2.prepare("SELECT entity, id, blob FROM rows WHERE entity = 'transaction' AND id = 't1'").get() as { entity: string; id: string; blob: string };
    db2.close();
    assert.doesNotThrow(() => openJson(k, "replica", one.blob, "transaction:t1"), "re-sealed with the bound AAD");
  } finally {
    t.cleanup();
  }
});

test("B7: identifier-shaped ids (a UTR, a VPA, a masked account) never reach disk or the model", async () => {
  const { t, file, r } = fresh();
  try {
    r.begin(1, 0, true);
    const utr = "412345678901";
    const res = r.apply([
      { seq: 1, op: "upsert", entity: "transaction", data: { id: utr, ts: T0 - 3600_000, amountPaise: 12000, direction: "debit", status: "success" } },
      { seq: 2, op: "upsert", entity: "transaction", data: { id: "txn_chai.wala@okaxis", ts: T0 - 3600_000, amountPaise: 2000, direction: "debit", status: "success" } },
      { seq: 3, op: "upsert", entity: "goal", data: { id: "XX1234", name: "Trip", targetPaise: 100000, savedPaise: 0, priority: 1 } },
      // Ordinary ids are kept: a UUID (even with an all-digit group) and a fingerprint id.
      { seq: 4, op: "upsert", entity: "transaction", data: { id: "12345678-1234-4abc-8def-123456789012", ts: T0 - 3600_000, amountPaise: 1, direction: "debit", status: "success" } },
      { seq: 5, op: "upsert", entity: "transaction", data: { id: "txn_ev_3a9f04c2b1d7e865", ts: T0 - 3600_000, amountPaise: 1, direction: "debit", status: "success" } },
    ]);
    assert.equal(res.applied, 5);
    assert.ok(res.forbiddenDropped >= 3, "each replaced id counts as dropped identifier data");
    assert.equal(r.has("transaction", "12345678-1234-4abc-8def-123456789012"), true);
    assert.equal(r.has("transaction", "txn_ev_3a9f04c2b1d7e865"), true);
    const ids = r.transactions({ limit: 50 }, T0).map((x: { id: string }) => x.id);
    for (const bad of [utr, "txn_chai.wala@okaxis"]) assert.ok(!ids.includes(bad), `${bad} shown`);
    assert.equal(ids.filter((id: string) => id.startsWith("h_")).length, 2);
    // A delete for the same phone id still finds the row.
    r.apply([{ seq: 6, op: "delete", entity: "transaction", data: { id: utr } }]);
    assert.equal(r.transactions({ limit: 50 }, T0).filter((x: { id: string }) => x.id.startsWith("h_")).length, 1);
    r.end(6, null, T0, 18);
    r.close();
    const raw = readFileSync(file).toString("latin1");
    for (const bad of [utr, "okaxis", "XX1234"]) assert.ok(!raw.includes(bad), `${bad} on disk`);
  } finally {
    t.cleanup();
  }
});

test("rows saved by a build with fewer fields open with the new ones filled in", () => {
  const { t, k, file, r } = fresh();
  try {
    r.begin(1, 0, true);
    r.apply([{ seq: 1, op: "upsert", entity: "transaction", data: { id: "o1", ts: T0, amountPaise: 100, direction: "debit" } }]);
    r.end(1, null, T0, 120);
    r.close();
    const db = new DatabaseSync(file);
    const old = { id: "o1", ts: T0, amountPaise: 100, direction: "debit", status: "success", accountAlias: null, category: null, merchant: "Old Shop", tags: [], confidence: 0.7 };
    db.prepare("UPDATE rows SET blob = ? WHERE id = 'o1'").run(sealJson(k, "replica", old, rowContext("transaction", "o1")));
    db.close();
    const again = new Replica(file, k, ZONE);
    assert.deepEqual(again.transaction("o1")!.seenIn, []);
    assert.equal(again.transaction("o1")!.upiId, null);
    assert.equal(briefing(again, T0, ZONE).latestPayments.length, 1);
    again.close();
  } finally {
    t.cleanup();
  }
});
