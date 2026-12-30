import { randomUUID } from 'crypto';
import { createGroup, createTestApp, joinGroup, TestApp, TestUser } from '../support/app';

describe('groups', () => {
  let t: TestApp;
  let asha: TestUser;
  let ravi: TestUser;
  let outsider: TestUser;
  beforeAll(async () => {
    t = await createTestApp();
    asha = await t.signIn('Asha Verma');
    ravi = await t.signIn('Ravi Kumar');
    outsider = await t.signIn('Outsider');
  });
  afterAll(() => t.close());

  it('creates, reads, lists, updates and soft-deletes a group', async () => {
    const id = randomUUID();
    const created = await t.http.post('/groups').set(asha.auth).send({ id, name: 'Goa trip' });
    expect(created.status).toBe(201);
    expect(created.body).toMatchObject({ id, name: 'Goa trip', currency: 'INR', simplifyDebts: true, version: 1, myRole: 'owner' });
    expect(created.body.members).toHaveLength(1);
    expect(created.body.members[0]).toMatchObject({ userId: asha.userId, displayName: 'Asha Verma', role: 'owner', position: 0 });

    const list = await t.http.get('/groups').set(asha.auth);
    expect(list.body.map((g: { id: string }) => g.id)).toContain(id);
    expect(list.body.find((g: { id: string }) => g.id === id)).toMatchObject({ memberCount: 1, myNetPaise: 0 });

    const upd = await t.http.patch(`/groups/${id}`).set(asha.auth).send({ version: 1, name: 'Goa trip 2026', simplifyDebts: false });
    expect(upd.status).toBe(200);
    expect(upd.body).toMatchObject({ name: 'Goa trip 2026', simplifyDebts: false, version: 2 });

    const stale = await t.http.patch(`/groups/${id}`).set(asha.auth).send({ version: 1, name: 'Old' });
    expect(stale.status).toBe(409);
    expect(stale.body).toMatchObject({ code: 'version_conflict', details: { currentVersion: 2 } });

    expect((await t.http.delete(`/groups/${id}`).set(asha.auth)).status).toBe(204);
    expect((await t.http.get(`/groups/${id}`).set(asha.auth)).status).toBe(404);
    expect((await t.http.get('/groups').set(asha.auth)).body.map((g: { id: string }) => g.id)).not.toContain(id);
  });

  it('is idempotent on the client id and refuses a reused id with a different body', async () => {
    const id = randomUUID();
    const a = await t.http.post('/groups').set(asha.auth).send({ id, name: 'Flat' });
    const b = await t.http.post('/groups').set(asha.auth).send({ id, name: 'Flat' });
    expect(b.status).toBe(201);
    expect(b.body.id).toBe(a.body.id);
    expect(b.body.members).toHaveLength(1);
    const c = await t.http.post('/groups').set(asha.auth).send({ id, name: 'Different' });
    expect(c.status).toBe(409);
    expect(c.body.code).toBe('idempotency_conflict');
    const d = await t.http.post('/groups').set(ravi.auth).send({ id, name: 'Flat' });
    expect(d.status).toBe(409);
  });

  it('survives concurrent retries of the same create', async () => {
    const id = randomUUID();
    const results = await Promise.all(
      Array.from({ length: 5 }, () => t.http.post('/groups').set(asha.auth).send({ id, name: 'Concurrent' })),
    );
    results.forEach((r) => expect(r.status).toBe(201));
    const rows = await t.db.selectFrom('groupMembers').select('id').where('groupId', '=', id).execute();
    expect(rows).toHaveLength(1);
  });

  it('hides groups from non-members (404) and enforces roles (403)', async () => {
    const { groupId } = await createGroup(t, asha, 'Office lunch');
    const raviMember = await joinGroup(t, asha, ravi, groupId);

    for (const req of [
      t.http.get(`/groups/${groupId}`),
      t.http.get(`/groups/${groupId}/balances`),
      t.http.get(`/groups/${groupId}/expenses`),
      t.http.get(`/groups/${groupId}/settlements`),
      t.http.patch(`/groups/${groupId}`).send({ version: 1, name: 'x' }),
      t.http.post(`/groups/${groupId}/members`).send({ id: randomUUID(), displayName: 'X' }),
      t.http.get(`/activity?groupId=${groupId}`),
    ]) {
      const res = await req.set(outsider.auth);
      expect(res.status).toBe(404);
    }

    // Ravi is a plain member.
    expect((await t.http.patch(`/groups/${groupId}`).set(ravi.auth).send({ version: 1, name: 'x' })).status).toBe(403);
    expect((await t.http.delete(`/groups/${groupId}`).set(ravi.auth)).status).toBe(403);
    // Owner promotes Ravi to admin; now he can rename.
    const promoted = await t.http.patch(`/groups/${groupId}/members/${raviMember}`).set(asha.auth).send({ role: 'admin' });
    expect(promoted.status).toBe(200);
    expect(promoted.body.role).toBe('admin');
    expect((await t.http.patch(`/groups/${groupId}`).set(ravi.auth).send({ version: 1, name: 'Lunch club' })).status).toBe(200);
    // Admins still cannot delete the group or touch the owner.
    expect((await t.http.delete(`/groups/${groupId}`).set(ravi.auth)).status).toBe(403);
    const ownerMember = (await t.http.get(`/groups/${groupId}`).set(asha.auth)).body.myMemberId;
    expect((await t.http.delete(`/groups/${groupId}/members/${ownerMember}`).set(ravi.auth)).status).toBe(403);
  });

  it('adds placeholders and only lets members leave with a zero balance', async () => {
    const { groupId, ownerMemberId } = await createGroup(t, asha, 'Roommates');
    const raviMember = await joinGroup(t, asha, ravi, groupId);
    const phId = randomUUID();
    const ph = await t.http.post(`/groups/${groupId}/members`).set(ravi.auth).send({ id: phId, displayName: 'Neha' });
    expect(ph.status).toBe(201);
    expect(ph.body).toMatchObject({ id: phId, placeholder: true, userId: null, displayName: 'Neha', position: 2 });
    // Replay of the same placeholder add is safe.
    expect((await t.http.post(`/groups/${groupId}/members`).set(ravi.auth).send({ id: phId, displayName: 'Neha' })).status).toBe(201);
    expect((await t.http.get(`/groups/${groupId}`).set(asha.auth)).body.members).toHaveLength(3);

    // Ravi owes Asha 500 -> cannot leave.
    await t.http
      .post(`/groups/${groupId}/expenses`)
      .set(asha.auth)
      .send({
        id: randomUUID(),
        payerMemberId: ownerMemberId,
        totalPaise: 1000,
        description: 'Groceries',
        date: '2026-12-20',
        splitType: 'equal',
        shares: [{ memberId: ownerMemberId }, { memberId: raviMember }],
      })
      .expect(201);
    const blocked = await t.http.delete(`/groups/${groupId}/members/${raviMember}`).set(ravi.auth);
    expect(blocked.status).toBe(409);
    expect(blocked.body).toMatchObject({ code: 'balance_not_settled', details: { netPaise: -500 } });

    // The placeholder has no balance: an admin-free member cannot remove it, the owner can.
    expect((await t.http.delete(`/groups/${groupId}/members/${phId}`).set(ravi.auth)).status).toBe(403);
    expect((await t.http.delete(`/groups/${groupId}/members/${phId}`).set(asha.auth)).status).toBe(204);
    const g = await t.http.get(`/groups/${groupId}`).set(asha.auth);
    expect(g.body.members.find((m: { id: string }) => m.id === phId).active).toBe(false);
  });

  it('computes balances on read, simplified or raw', async () => {
    const { groupId, ownerMemberId: a } = await createGroup(t, asha, 'Trek');
    const r = await joinGroup(t, asha, ravi, groupId);
    const c = randomUUID();
    await t.http.post(`/groups/${groupId}/members`).set(asha.auth).send({ id: c, displayName: 'Chirag' }).expect(201);
    const add = (payer: string, total: number, shares: string[]) =>
      t.http
        .post(`/groups/${groupId}/expenses`)
        .set(asha.auth)
        .send({
          id: randomUUID(),
          payerMemberId: payer,
          totalPaise: total,
          description: 'Stuff',
          date: '2026-12-21',
          splitType: 'equal',
          shares: shares.map((memberId) => ({ memberId })),
        })
        .expect(201);
    // Ravi owes Asha 100 and Chirag owes Ravi 100: simplified, Chirag pays Asha directly.
    await add(a, 200, [a, r]);
    await add(r, 200, [r, c]);
    const bal = await t.http.get(`/groups/${groupId}/balances`).set(ravi.auth);
    expect(bal.body.members).toEqual([
      { memberId: a, displayName: 'Asha Verma', netPaise: 100 },
      { memberId: r, displayName: 'Ravi Kumar', netPaise: 0 },
      { memberId: c, displayName: 'Chirag', netPaise: -100 },
    ]);
    expect(bal.body.simplified).toBe(true);
    expect(bal.body.transfers).toEqual([{ fromMemberId: c, toMemberId: a, amountPaise: 100 }]);
    expect(bal.body.pairwise).toEqual([
      { fromMemberId: r, toMemberId: a, amountPaise: 100 },
      { fromMemberId: c, toMemberId: r, amountPaise: 100 },
    ]);
    await t.http.patch(`/groups/${groupId}`).set(asha.auth).send({ version: 1, simplifyDebts: false }).expect(200);
    const raw = await t.http.get(`/groups/${groupId}/balances`).set(ravi.auth);
    expect(raw.body.transfers).toEqual(raw.body.pairwise);
  });
});

describe('profile names in groups', () => {
  it('a rename shows up on every group the user belongs to', async () => {
    const t = await createTestApp();
    try {
      const asha = await t.signIn('Asha Verma');
      const ravi = await t.signIn('Ravi Kumar');
      const { groupId } = await createGroup(t, asha);
      const r = await joinGroup(t, asha, ravi, groupId);
      await t.http.patch('/me').set(ravi.auth).send({ name: 'Ravi K' }).expect(200);
      const g = await t.http.get(`/groups/${groupId}`).set(asha.auth);
      expect(g.body.members.find((m: { id: string }) => m.id === r).displayName).toBe('Ravi K');
      const bal = await t.http.get(`/groups/${groupId}/balances`).set(asha.auth);
      expect(bal.body.members.find((m: { memberId: string }) => m.memberId === r).displayName).toBe('Ravi K');
    } finally {
      await t.close();
    }
  });
});
