import { randomUUID } from 'crypto';
import { createGroup, createTestApp, joinGroup, TestApp, TestUser } from '../support/app';

describe('shared expenses', () => {
  let t: TestApp;
  let asha: TestUser;
  let ravi: TestUser;
  let groupId: string;
  let a: string;
  let r: string;
  let n: string; // placeholder

  const body = (over: Record<string, unknown> = {}) => ({
    id: randomUUID(),
    payerMemberId: a,
    totalPaise: 1000,
    description: 'Dinner at the shack',
    category: 'food',
    date: '2026-12-24',
    splitType: 'equal',
    shares: [{ memberId: a }, { memberId: r }, { memberId: n }],
    ...over,
  });
  const post = (b: object, who: TestUser = asha) => t.http.post(`/groups/${groupId}/expenses`).set(who.auth).send(b);

  beforeAll(async () => {
    t = await createTestApp();
    asha = await t.signIn('Asha Verma');
    ravi = await t.signIn('Ravi Kumar');
    ({ groupId, ownerMemberId: a } = await createGroup(t, asha));
    r = await joinGroup(t, asha, ravi, groupId);
    n = randomUUID();
    await t.http.post(`/groups/${groupId}/members`).set(asha.auth).send({ id: n, displayName: 'Neha' }).expect(201);
  });
  afterAll(() => t.close());

  it('equal split: remainder paise go to the first members in order', async () => {
    const res = await post(body());
    expect(res.status).toBe(201);
    expect(res.body.shares).toEqual([
      { memberId: a, value: null, sharePaise: 334 },
      { memberId: r, value: null, sharePaise: 333 },
      { memberId: n, value: null, sharePaise: 333 },
    ]);
    expect(res.body).toMatchObject({ totalPaise: 1000, version: 1, splitType: 'equal', category: 'food', date: '2026-12-24' });
  });

  it('exact split', async () => {
    const res = await post(body({ splitType: 'exact', shares: [{ memberId: a, value: 700 }, { memberId: r, value: 300 }] }));
    expect(res.status).toBe(201);
    expect(res.body.shares.map((s: { sharePaise: number }) => s.sharePaise)).toEqual([700, 300]);
    const bad = await post(body({ splitType: 'exact', shares: [{ memberId: a, value: 700 }, { memberId: r, value: 200 }] }));
    expect(bad.status).toBe(422);
    expect(bad.body.code).toBe('exact_sum');
  });

  it('percent split in basis points', async () => {
    const res = await post(
      body({
        totalPaise: 100,
        splitType: 'percent',
        shares: [{ memberId: a, value: 3333 }, { memberId: r, value: 3333 }, { memberId: n, value: 3334 }],
      }),
    );
    expect(res.status).toBe(201);
    expect(res.body.shares.map((s: { sharePaise: number }) => s.sharePaise)).toEqual([34, 33, 33]);
    const bad = await post(body({ splitType: 'percent', shares: [{ memberId: a, value: 5000 }, { memberId: r, value: 4000 }] }));
    expect(bad.status).toBe(422);
    expect(bad.body.code).toBe('percent_sum');
  });

  it('shares split', async () => {
    const res = await post(body({ totalPaise: 100, splitType: 'shares', shares: [{ memberId: a, value: 1 }, { memberId: r, value: 2 }] }));
    expect(res.status).toBe(201);
    expect(res.body.shares.map((s: { sharePaise: number }) => s.sharePaise)).toEqual([34, 66]);
    expect((await post(body({ splitType: 'shares', shares: [{ memberId: a, value: 0 }] }))).body.code).toBe('zero_weights');
  });

  it('several payers on one bill', async () => {
    const res = await post(
      body({
        payerMemberId: undefined,
        payers: [{ memberId: a, paidPaise: 50000 }, { memberId: r, paidPaise: 40001 }],
        totalPaise: 90001,
      }),
    );
    expect(res.status).toBe(201);
    expect(res.body.payerMemberId).toBeNull();
    expect(res.body.payers).toEqual([
      { memberId: a, paidPaise: 50000 },
      { memberId: r, paidPaise: 40001 },
    ]);
    const url = `/groups/${groupId}/expenses/${res.body.id}`;
    // Changing the total of a multi-payer bill needs new payers.
    const needs = await t.http.patch(url).set(asha.auth).send({ version: 1, totalPaise: 90000 });
    expect(needs.status).toBe(422);
    expect(needs.body.code).toBe('payers_required');
    const one = await t.http.patch(url).set(asha.auth).send({ version: 1, totalPaise: 90000, payerMemberId: n });
    expect(one.status).toBe(200);
    expect(one.body).toMatchObject({ payerMemberId: n, payers: [{ memberId: n, paidPaise: 90000 }] });
    // Single-payer bills follow the new total automatically.
    const bumped = await t.http.patch(url).set(asha.auth).send({ version: 2, totalPaise: 90003 });
    expect(bumped.body.payers).toEqual([{ memberId: n, paidPaise: 90003 }]);

    for (const [b, code] of [
      [body({ payerMemberId: undefined }), 'bad_payers'],
      [body({ payers: [{ memberId: r, paidPaise: 1000 }] }), 'bad_payers'],
      [body({ payerMemberId: undefined, payers: [{ memberId: r, paidPaise: 999 }] }), 'bad_payers'],
      [body({ payerMemberId: undefined, payers: [{ memberId: r, paidPaise: 500 }, { memberId: r, paidPaise: 500 }] }), 'bad_payers'],
      [body({ payerMemberId: undefined, payers: [{ memberId: randomUUID(), paidPaise: 1000 }] }), 'unknown_member'],
    ] as const) {
      const bad = await post(b);
      expect(bad.status).toBe(422);
      expect(bad.body.code).toBe(code);
    }
  });

  it('validates payload, members and privacy of free text', async () => {
    const outsiderGroup = await createGroup(t, ravi, 'Ravi only');
    const cases: [object, number, string?][] = [
      [body({ totalPaise: 0 }), 400],
      [body({ totalPaise: 10.5 }), 400],
      [body({ date: '24-12-2026' }), 400],
      [body({ date: '2026-02-30' }), 400],
      [body({ splitType: 'weird' }), 400],
      [body({ shares: [] }), 400],
      [body({ id: 'not-a-uuid' }), 400],
      [body({ description: 'Paid UTR 412345678901' }), 400],
      [body({ description: 'from acct 1234-5678-9012' }), 400],
      [body({ utr: '412345678901' }), 400],
      [body({ payerMemberId: randomUUID() }), 422, 'unknown_member'],
      [body({ shares: [{ memberId: outsiderGroup.ownerMemberId }] }), 422, 'unknown_member'],
      [body({ shares: [{ memberId: a }, { memberId: a }] }), 422, 'duplicate_member'],
    ];
    for (const [b, status, code] of cases) {
      const res = await post(b);
      expect({ status: res.status, b }).toEqual({ status, b });
      if (code) expect(res.body.code).toBe(code);
    }
  });

  it('retries with the same id are idempotent; a different body under the same id is refused', async () => {
    const b = body({ description: 'Ferry tickets', totalPaise: 4500 });
    const first = await post(b);
    const results = await Promise.all([post(b), post(b), post(b)]);
    results.forEach((res) => {
      expect(res.status).toBe(201);
      expect(res.body).toEqual(first.body);
    });
    const count = await t.db.selectFrom('expenses').select('id').where('id', '=', b.id).execute();
    expect(count).toHaveLength(1);
    const activity = await t.db.selectFrom('activity').select('id').where('entityId', '=', b.id).execute();
    expect(activity).toHaveLength(1);
    const changed = await post({ ...b, totalPaise: 4600 });
    expect(changed.status).toBe(409);
    expect(changed.body.code).toBe('idempotency_conflict');
    expect((await post(b, ravi)).status).toBe(409);
  });

  it('edits need the current version; a stale edit gets 409 with the current record', async () => {
    const created = (await post(body({ description: 'Breakfast', totalPaise: 900 }))).body;
    const url = `/groups/${groupId}/expenses/${created.id}`;
    const e1 = await t.http.patch(url).set(ravi.auth).send({ version: 1, totalPaise: 1200 });
    expect(e1.status).toBe(200);
    expect(e1.body).toMatchObject({ version: 2, totalPaise: 1200 });
    expect(e1.body.shares.map((s: { sharePaise: number }) => s.sharePaise)).toEqual([400, 400, 400]);

    const stale = await t.http.patch(url).set(asha.auth).send({ version: 1, totalPaise: 999 });
    expect(stale.status).toBe(409);
    expect(stale.body.code).toBe('version_conflict');
    expect(stale.body.details.currentVersion).toBe(2);
    expect(stale.body.details.current.totalPaise).toBe(1200);

    const switched = await t.http
      .patch(url)
      .set(asha.auth)
      .send({ version: 2, splitType: 'exact', shares: [{ memberId: a, value: 200 }, { memberId: r, value: 1000 }] });
    expect(switched.status).toBe(200);
    expect(switched.body.shares).toEqual([
      { memberId: a, value: 200, sharePaise: 200 },
      { memberId: r, value: 1000, sharePaise: 1000 },
    ]);
    const needsShares = await t.http.patch(url).set(asha.auth).send({ version: 3, splitType: 'equal' });
    expect(needsShares.status).toBe(422);
    expect(needsShares.body.code).toBe('shares_required');
    const badTotal = await t.http.patch(url).set(asha.auth).send({ version: 3, totalPaise: 5 });
    expect(badTotal.status).toBe(422);
    expect(badTotal.body.code).toBe('exact_sum');
  });

  it('soft-deletes and restores with an audit trail', async () => {
    const created = (await post(body({ description: 'Taxi', totalPaise: 600 }))).body;
    const url = `/groups/${groupId}/expenses/${created.id}`;
    const before = (await t.http.get(`/groups/${groupId}/balances`).set(asha.auth)).body;

    expect((await t.http.delete(`${url}?version=7`).set(ravi.auth)).status).toBe(409);
    expect((await t.http.delete(url).set(ravi.auth)).status).toBe(204);
    expect((await t.http.delete(url).set(ravi.auth)).status).toBe(204); // idempotent
    expect((await t.http.get(url).set(asha.auth)).status).toBe(404);
    const list = await t.http.get(`/groups/${groupId}/expenses`).set(asha.auth);
    expect(list.body.map((e: { id: string }) => e.id)).not.toContain(created.id);
    const withDeleted = await t.http.get(`/groups/${groupId}/expenses?includeDeleted=true`).set(asha.auth);
    expect(withDeleted.body.find((e: { id: string }) => e.id === created.id).deletedAt).not.toBeNull();
    const afterDelete = (await t.http.get(`/groups/${groupId}/balances`).set(asha.auth)).body;
    expect(afterDelete.members.find((m: { memberId: string }) => m.memberId === a).netPaise).toBe(
      before.members.find((m: { memberId: string }) => m.memberId === a).netPaise - 400,
    );
    // Editing a deleted expense is not possible.
    expect((await t.http.patch(url).set(asha.auth).send({ version: 2, totalPaise: 1 })).status).toBe(404);

    const restored = await t.http.post(`${url}/restore`).set(asha.auth);
    expect(restored.status).toBe(200);
    expect(restored.body).toMatchObject({ deletedAt: null, version: 3 });
    expect((await t.http.get(`/groups/${groupId}/balances`).set(asha.auth)).body.members).toEqual(before.members);

    const history = await t.http.get(`${url}/history`).set(asha.auth);
    expect(history.body.map((h: { action: string }) => h.action)).toEqual(['create', 'delete', 'restore']);
    expect(history.body[1]).toMatchObject({ actorName: 'Ravi Kumar', after: null });
    expect(history.body[1].before.totalPaise).toBe(600);
  });

  it('supports comments and incremental sync', async () => {
    const created = (await post(body({ description: 'Snacks', totalPaise: 300 }))).body;
    const url = `/groups/${groupId}/expenses/${created.id}`;
    const cid = randomUUID();
    const c = await t.http.post(`${url}/comments`).set(ravi.auth).send({ id: cid, body: 'I only had chai' });
    expect(c.status).toBe(201);
    expect(c.body).toMatchObject({ id: cid, authorName: 'Ravi Kumar', body: 'I only had chai' });
    expect((await t.http.post(`${url}/comments`).set(ravi.auth).send({ id: cid, body: 'I only had chai' })).status).toBe(201);
    expect((await t.http.post(`${url}/comments`).set(ravi.auth).send({ id: cid, body: 'edited' })).status).toBe(409);
    expect((await t.http.get(`${url}/comments`).set(asha.auth)).body).toHaveLength(1);

    const since = new Date(Date.now() - 1).toISOString();
    await new Promise((res) => setTimeout(res, 5));
    await t.http.delete(url).set(asha.auth).expect(204);
    const delta = await t.http.get(`/groups/${groupId}/expenses?updatedSince=${encodeURIComponent(since)}`).set(asha.auth);
    expect(delta.body.map((e: { id: string }) => e.id)).toContain(created.id);
    expect(delta.body.find((e: { id: string }) => e.id === created.id).deletedAt).not.toBeNull();
  });

  it('pushes to other members only, and drops dead device tokens', async () => {
    await t.http.post('/devices').set(ravi.auth).send({ token: 'ravi-phone-token-123', platform: 'android' }).expect(204);
    await t.http.post('/devices').set(ravi.auth).send({ token: 'dead-watch-token-123', platform: 'wear' }).expect(204);
    await t.http.post('/devices').set(asha.auth).send({ token: 'asha-phone-token-123', platform: 'android' }).expect(204);
    t.fcm.sent = [];
    await post(body({ description: 'Water sports', totalPaise: 250000 })).expect(201);
    expect(t.fcm.sent.map((s) => s.token)).toEqual(['ravi-phone-token-123']);
    expect(t.fcm.sent[0].message).toMatchObject({
      title: 'New shared expense',
      body: 'Asha Verma added Water sports (₹2500.00)',
      data: { type: 'expense.created', groupId },
    });
    const left = await t.db.selectFrom('deviceTokens').select('token').where('userId', '=', ravi.userId).execute();
    expect(left.map((d) => d.token)).toEqual(['ravi-phone-token-123']);
    await t.http.delete('/devices').set(ravi.auth).send({ token: 'ravi-phone-token-123' }).expect(204);
  });

  it('records an activity feed visible to members', async () => {
    const feed = await t.http.get(`/activity?groupId=${groupId}&limit=5`).set(ravi.auth);
    expect(feed.status).toBe(200);
    expect(feed.body.length).toBe(5);
    expect(feed.body[0].id).toBeGreaterThan(feed.body[4].id);
    const page2 = await t.http.get(`/activity?groupId=${groupId}&limit=5&before=${feed.body[4].id}`).set(ravi.auth);
    expect(page2.body[0].id).toBeLessThan(feed.body[4].id);
    const all = await t.http.get('/activity?limit=200').set(ravi.auth);
    const types = new Set(all.body.map((x: { type: string }) => x.type));
    for (const ty of ['group.created', 'member.joined', 'member.added', 'expense.created', 'expense.updated', 'expense.deleted', 'expense.restored', 'comment.created']) {
      expect(types).toContain(ty);
    }
  });
});
