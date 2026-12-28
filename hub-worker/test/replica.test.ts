import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { join } from "node:path";
import { Replica, SyncError } from "../src/replica/replica.js";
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

test("minimisation: forbidden keys dropped, identifiers redacted, minute precision", () => {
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
          personLabel: "Ref 123456789012",
          utr: "123456789012",
          vpa: "chai.wala@okaxis",
          accountNumber: "XX1234",
          rawExcerpt: "Rs 99 debited from A/c XX1234",
        },
      },
    ]);
    assert.equal(res.forbiddenDropped, 4);
    r.end(1, null, T0, 18);
    const [row] = r.transactions({ period: "all" }, T0);
    assert.equal(row.ts % 60_000, 0);
    assert.equal(row.merchant, "pay [redacted] now");
    assert.equal(row.personLabel, "Ref [redacted]");
    assert.ok(!("utr" in row) && !("vpa" in row) && !("rawExcerpt" in row));
    r.close();
    // At rest: rows are sealed; nothing payee-written is readable in the file.
    const raw = readFileSync(file).toString("latin1");
    assert.ok(!raw.includes("redacted") && !raw.includes("chai"), "rows are sealed at rest");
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
