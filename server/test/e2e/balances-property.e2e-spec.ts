import { randomUUID } from 'crypto';
import { createGroup, createTestApp, joinGroup, TestApp, TestUser } from '../support/app';
import { rng } from '../support/random';

/**
 * Seeded random operations through the HTTP API (creates, edits, stale
 * edits, deletes, restores, settlements, retries), then the server's
 * balances must equal a brute-force recomputation from (a) an independent
 * in-test model and (b) the raw records listed back from the API.
 */
type SplitType = 'equal' | 'exact' | 'percent' | 'shares';
interface ModelExpense {
  id: string;
  version: number;
  payers: Map<string, number>;
  total: number;
  shares: Map<string, number>;
  deleted: boolean;
  body: Record<string, unknown>;
}
interface ModelSettlement {
  id: string;
  version: number;
  from: string;
  to: string;
  amount: number;
  deleted: boolean;
}

/** Independent split oracle: whole paise handed out one at a time, by weight then order. */
function oracleSplit(total: number, type: SplitType, parts: { memberId: string; value?: number }[]): Map<string, number> {
  const out = new Map<string, number>();
  if (type === 'exact') {
    parts.forEach((p) => out.set(p.memberId, p.value!));
    return out;
  }
  const w = parts.map((p) => (type === 'equal' ? 1 : p.value!));
  const W = w.reduce((x, y) => x + y, 0);
  let given = 0;
  parts.forEach((p, i) => {
    const s = Number((BigInt(total) * BigInt(w[i])) / BigInt(W));
    out.set(p.memberId, s);
    given += s;
  });
  for (const [i, p] of parts.entries()) {
    if (given === total) break;
    if (w[i] > 0) {
      out.set(p.memberId, out.get(p.memberId)! + 1);
      given++;
    }
  }
  return out;
}

describe('balances under random operations', () => {
  let t: TestApp;
  const users: TestUser[] = [];
  let groupId: string;
  const memberIds: string[] = [];

  beforeAll(async () => {
    t = await createTestApp();
    for (const name of ['Asha Verma', 'Ravi Kumar', 'Neha Singh', 'Kabir Rao']) users.push(await t.signIn(name));
    const g = await createGroup(t, users[0], 'Random ops');
    groupId = g.groupId;
    memberIds.push(g.ownerMemberId);
    for (const u of users.slice(1)) memberIds.push(await joinGroup(t, users[0], u, groupId));
    for (const name of ['Placeholder P', 'Placeholder Q']) {
      const id = randomUUID();
      await t.http.post(`/groups/${groupId}/members`).set(users[0].auth).send({ id, displayName: name }).expect(201);
      memberIds.push(id);
    }
  });
  afterAll(() => t.close());

  it.each([11, 2024, 90210])('seed %d', async (seed) => {
    const r = rng(seed);
    const expenses: ModelExpense[] = [];
    const settlements: ModelSettlement[] = [];
    const actor = () => r.pick(users);
    const baseUrl = `/groups/${groupId}`;

    const randomPayers = (total: number) => {
      if (r.next() < 0.7) {
        const p = r.pick(memberIds);
        return { fields: { payerMemberId: p }, map: new Map([[p, total]]) };
      }
      const ids = [...memberIds].sort(() => r.next() - 0.5).slice(0, r.int(2, 3));
      let left = total;
      const payers = ids
        .map((memberId, i) => {
          const paidPaise = i === ids.length - 1 ? left : r.int(0, left);
          left -= paidPaise;
          return { memberId, paidPaise };
        })
        .filter((p) => p.paidPaise > 0);
      return { fields: { payers }, map: new Map(payers.map((p) => [p.memberId, p.paidPaise])) };
    };

    const randomSplit = (total: number) => {
      const type = r.pick<SplitType>(['equal', 'exact', 'percent', 'shares']);
      const pool = memberIds.filter(() => r.next() < 0.6);
      const parts = (pool.length ? pool : [r.pick(memberIds)]).map((memberId) => ({ memberId, value: undefined as number | undefined }));
      if (type === 'exact') {
        let left = total;
        parts.forEach((p, i) => {
          p.value = i === parts.length - 1 ? left : r.int(0, left);
          left -= p.value;
        });
      } else if (type === 'percent') {
        let left = 10000;
        parts.forEach((p, i) => {
          p.value = i === parts.length - 1 ? left : r.int(0, left);
          left -= p.value;
        });
      } else if (type === 'shares') {
        parts.forEach((p) => (p.value = r.int(0, 5)));
        if (!parts.some((p) => p.value! > 0)) parts[0].value = 1;
      }
      return { type, parts };
    };

    for (let step = 0; step < 120; step++) {
      const roll = r.next();
      const live = expenses.filter((e) => !e.deleted);
      if (roll < 0.35 || expenses.length === 0) {
        const total = r.int(1, 2_000_000);
        const { type, parts } = randomSplit(total);
        const payers = randomPayers(total);
        const body = {
          id: randomUUID(),
          ...payers.fields,
          totalPaise: total,
          description: `Item ${step}`,
          date: `2026-12-${String(r.int(1, 28)).padStart(2, '0')}`,
          splitType: type,
          shares: parts.map((p) => (p.value === undefined ? { memberId: p.memberId } : p)),
        };
        const res = await t.http.post(`${baseUrl}/expenses`).set(actor().auth).send(body);
        expect(res.status).toBe(201);
        const shares = oracleSplit(total, type, parts);
        expect(new Map(res.body.shares.map((s: { memberId: string; sharePaise: number }) => [s.memberId, s.sharePaise]))).toEqual(shares);
        expenses.push({ id: body.id, version: 1, payers: payers.map, total, shares, deleted: false, body });
      } else if (roll < 0.5 && live.length) {
        const e = r.pick(live);
        const stale = r.next() < 0.2;
        const total = r.int(1, 2_000_000);
        const { type, parts } = randomSplit(total);
        const payers = randomPayers(total);
        const patch = {
          version: stale ? e.version - 1 || 99 : e.version,
          totalPaise: total,
          ...payers.fields,
          splitType: type,
          shares: parts.map((p) => (p.value === undefined ? { memberId: p.memberId } : p)),
        };
        const res = await t.http.patch(`${baseUrl}/expenses/${e.id}`).set(actor().auth).send(patch);
        if (stale) {
          expect(res.status).toBe(409);
        } else {
          expect(res.status).toBe(200);
          e.version++;
          e.total = total;
          e.payers = payers.map;
          e.shares = oracleSplit(total, type, parts);
        }
      } else if (roll < 0.6 && live.length) {
        const e = r.pick(live);
        await t.http.delete(`${baseUrl}/expenses/${e.id}`).set(actor().auth).expect(204);
        e.deleted = true;
        e.version++;
      } else if (roll < 0.65 && expenses.some((e) => e.deleted)) {
        const e = r.pick(expenses.filter((x) => x.deleted));
        await t.http.post(`${baseUrl}/expenses/${e.id}/restore`).set(actor().auth).expect(200);
        e.deleted = false;
        e.version++;
      } else if (roll < 0.7) {
        // Retry an earlier create: must change nothing.
        const e = r.pick(expenses);
        const creator = (await t.db.selectFrom('expenses').select('createdBy').where('id', '=', e.id).executeTakeFirstOrThrow()).createdBy;
        const u = users.find((x) => x.userId === creator)!;
        expect((await t.http.post(`${baseUrl}/expenses`).set(u.auth).send(e.body)).status).toBe(201);
      } else if (roll < 0.88) {
        const from = r.pick(memberIds);
        const to = r.pick(memberIds.filter((m) => m !== from));
        const s = { id: randomUUID(), fromMemberId: from, toMemberId: to, amountPaise: r.int(1, 500_000), method: r.pick(['upi', 'cash', 'other']) };
        await t.http.post(`${baseUrl}/settlements`).set(actor().auth).send(s).expect(201);
        settlements.push({ id: s.id, version: 1, from, to, amount: s.amountPaise, deleted: false });
      } else if (roll < 0.94 && settlements.some((s) => !s.deleted)) {
        const s = r.pick(settlements.filter((x) => !x.deleted));
        const amount = r.int(1, 500_000);
        await t.http.patch(`${baseUrl}/settlements/${s.id}`).set(actor().auth).send({ version: s.version, amountPaise: amount }).expect(200);
        s.version++;
        s.amount = amount;
      } else if (settlements.some((s) => !s.deleted)) {
        const s = r.pick(settlements.filter((x) => !x.deleted));
        await t.http.delete(`${baseUrl}/settlements/${s.id}`).set(actor().auth).expect(204);
        s.deleted = true;
      }
    }

    const viewer = r.pick(users);
    const bal = (await t.http.get(`${baseUrl}/balances`).set(viewer.auth)).body;
    const serverNet = new Map<string, number>(bal.members.map((m: { memberId: string; netPaise: number }) => [m.memberId, m.netPaise]));

    // Brute force from every live record listed back through the API.
    const listAll = async (path: string) => {
      const out: any[] = [];
      for (let offset = 0; ; offset += 200) {
        const page = (await t.http.get(`${baseUrl}/${path}?limit=200&offset=${offset}`).set(viewer.auth)).body;
        out.push(...page);
        if (page.length < 200) return out;
      }
    };
    const apiNet = new Map(memberIds.map((m) => [m, 0]));
    const add = (m: string, v: number) => apiNet.set(m, (apiNet.get(m) ?? 0) + v);
    for (const e of await listAll('expenses')) {
      expect(e.payers.reduce((x: number, p: { paidPaise: number }) => x + p.paidPaise, 0)).toBe(e.totalPaise);
      for (const p of e.payers) add(p.memberId, p.paidPaise);
      expect(e.shares.reduce((x: number, s: { sharePaise: number }) => x + s.sharePaise, 0)).toBe(e.totalPaise);
      for (const s of e.shares) add(s.memberId, -s.sharePaise);
    }
    for (const s of await listAll('settlements')) {
      add(s.fromMemberId, s.amountPaise);
      add(s.toMemberId, -s.amountPaise);
    }
    expect(serverNet).toEqual(apiNet);

    // The model of this seed's operations explains the change since the last seed's end state.
    const modelNet = new Map(memberIds.map((m) => [m, 0]));
    const madd = (m: string, v: number) => modelNet.set(m, modelNet.get(m)! + v);
    for (const e of expenses.filter((x) => !x.deleted)) {
      for (const [m, v] of e.payers) madd(m, v);
      for (const [m, s] of e.shares) madd(m, -s);
    }
    for (const s of settlements.filter((x) => !x.deleted)) {
      madd(s.from, s.amount);
      madd(s.to, -s.amount);
    }
    const ownIds = new Set([...expenses.map((e) => e.id), ...settlements.map((s) => s.id)]);
    const otherNet = new Map(memberIds.map((m) => [m, 0]));
    for (const e of await listAll('expenses')) {
      if (ownIds.has(e.id)) continue;
      for (const p of e.payers) otherNet.set(p.memberId, otherNet.get(p.memberId)! + p.paidPaise);
      for (const s of e.shares) otherNet.set(s.memberId, otherNet.get(s.memberId)! - s.sharePaise);
    }
    for (const s of await listAll('settlements')) {
      if (ownIds.has(s.id)) continue;
      otherNet.set(s.fromMemberId, otherNet.get(s.fromMemberId)! + s.amountPaise);
      otherNet.set(s.toMemberId, otherNet.get(s.toMemberId)! - s.amountPaise);
    }
    for (const m of memberIds) expect(serverNet.get(m)).toBe(modelNet.get(m)! + otherNet.get(m)!);

    // Net sums to zero; suggested transfers settle everyone exactly.
    expect([...serverNet.values()].reduce((x, y) => x + y, 0)).toBe(0);
    const after = new Map(serverNet);
    for (const tr of bal.transfers) {
      expect(tr.amountPaise).toBeGreaterThan(0);
      after.set(tr.fromMemberId, after.get(tr.fromMemberId)! + tr.amountPaise);
      after.set(tr.toMemberId, after.get(tr.toMemberId)! - tr.amountPaise);
    }
    for (const v of after.values()) expect(v).toBe(0);
    expect(bal.transfers.length).toBeLessThanOrEqual(memberIds.length - 1);

    // Each user's group card agrees.
    for (const [i, u] of users.entries()) {
      const card = (await t.http.get('/groups').set(u.auth)).body.find((g: { id: string }) => g.id === groupId);
      expect(card.myNetPaise).toBe(serverNet.get(memberIds[i]));
    }
  });
});
