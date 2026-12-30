import { randomUUID } from 'crypto';
import { createGroup, createTestApp, joinGroup, TestApp, TestUser } from '../support/app';

describe('settlements and settle-up', () => {
  let t: TestApp;
  let asha: TestUser;
  let ravi: TestUser;
  let groupId: string;
  let a: string;
  let r: string;
  const net = async (who: TestUser = asha) => {
    const b = (await t.http.get(`/groups/${groupId}/balances`).set(who.auth)).body;
    return Object.fromEntries(b.members.map((m: { memberId: string; netPaise: number }) => [m.memberId, m.netPaise]));
  };
  const settle = (b: Record<string, unknown>, who: TestUser = ravi) =>
    t.http.post(`/groups/${groupId}/settlements`).set(who.auth).send({ id: randomUUID(), method: 'upi', ...b });

  beforeAll(async () => {
    t = await createTestApp();
    asha = await t.signIn('Asha Verma');
    ravi = await t.signIn('Ravi Kumar');
    ({ groupId, ownerMemberId: a } = await createGroup(t, asha, 'Goa'));
    r = await joinGroup(t, asha, ravi, groupId);
    // Ravi owes Asha 2500.50 rupees.
    await t.http
      .post(`/groups/${groupId}/expenses`)
      .set(asha.auth)
      .send({
        id: randomUUID(),
        payerMemberId: a,
        totalPaise: 500100,
        description: 'Villa booking',
        date: '2026-12-23',
        splitType: 'equal',
        shares: [{ memberId: a }, { memberId: r }],
      })
      .expect(201);
  });
  afterAll(() => t.close());

  it('settle-up needs the payee to have chosen to show a UPI ID', async () => {
    const res = await t.http.get(`/groups/${groupId}/settle-up?toMemberId=${a}`).set(ravi.auth);
    expect(res.status).toBe(409);
    expect(res.body.code).toBe('payee_has_no_upi');
    await t.http.patch('/me').set(asha.auth).send({ upiVpa: 'chai.wala@okaxis', upiVisible: false }).expect(200);
    expect((await t.http.get(`/groups/${groupId}/settle-up?toMemberId=${a}`).set(ravi.auth)).status).toBe(409);
    // Hidden UPI IDs never leak through the group view.
    const g = await t.http.get(`/groups/${groupId}`).set(ravi.auth);
    expect(JSON.stringify(g.body)).not.toContain('chai.wala');
  });

  it('returns a upi://pay link for what you owe; the server moves no money', async () => {
    await t.http.patch('/me').set(asha.auth).send({ upiVisible: true }).expect(200);
    const res = await t.http.get(`/groups/${groupId}/settle-up?toMemberId=${a}`).set(ravi.auth);
    expect(res.status).toBe(200);
    expect(res.body).toMatchObject({ fromMemberId: r, toMemberId: a, amountPaise: 250050, payeeName: 'Asha Verma' });
    expect(res.body.upiUrl).toBe('upi://pay?pa=chai.wala@okaxis&pn=Asha%20Verma&am=2500.50&tn=Ledgerline%3A%20Goa&cu=INR');
    // Nothing was recorded by asking for a link.
    expect((await net())[r]).toBe(-250050);

    const custom = await t.http.get(`/groups/${groupId}/settle-up?toMemberId=${a}&amountPaise=100&note=Part%20payment`).set(ravi.auth);
    expect(custom.body.upiUrl).toBe('upi://pay?pa=chai.wala@okaxis&pn=Asha%20Verma&am=1.00&tn=Part%20payment&cu=INR');

    // Asha owes Ravi nothing, and cannot pay herself.
    await t.http.patch('/me').set(ravi.auth).send({ upiVpa: 'ravi.k@ybl', upiVisible: true }).expect(200);
    const nothing = await t.http.get(`/groups/${groupId}/settle-up?toMemberId=${r}`).set(asha.auth);
    expect(nothing.status).toBe(422);
    expect(nothing.body.code).toBe('nothing_owed');
    expect((await t.http.get(`/groups/${groupId}/settle-up?toMemberId=${a}`).set(asha.auth)).body.code).toBe('same_member');
    expect((await t.http.get(`/groups/${groupId}/settle-up?toMemberId=${a}&note=UTR%20412345678901`).set(ravi.auth)).status).toBe(400);
  });

  it('records settlements, updates balances, notifies the other side', async () => {
    await t.http.post('/devices').set(asha.auth).send({ token: 'asha-phone-token-123', platform: 'android' }).expect(204);
    t.fcm.sent = [];
    const s = await settle({ fromMemberId: r, toMemberId: a, amountPaise: 50, method: 'cash', note: 'Coins', date: '2026-12-25' });
    expect(s.status).toBe(201);
    expect(s.body).toMatchObject({ fromMemberId: r, toMemberId: a, amountPaise: 50, method: 'cash', note: 'Coins', date: '2026-12-25', version: 1 });
    expect(await net()).toEqual({ [a]: 250000, [r]: -250000 });
    expect(t.fcm.sent).toHaveLength(1);
    expect(t.fcm.sent[0].message.body).toBe('Ravi Kumar paid Asha Verma ₹0.50');

    const link = await t.http.get(`/groups/${groupId}/settle-up?toMemberId=${a}`).set(ravi.auth);
    expect(link.body.amountPaise).toBe(250000);
  });

  it('validates settlements', async () => {
    expect((await settle({ fromMemberId: r, toMemberId: r, amountPaise: 10 })).body.code).toBe('same_member');
    expect((await settle({ fromMemberId: r, toMemberId: a, amountPaise: 0 })).status).toBe(400);
    expect((await settle({ fromMemberId: r, toMemberId: a, amountPaise: 10, method: 'bank' })).status).toBe(400);
    expect((await settle({ fromMemberId: r, toMemberId: a, amountPaise: 10, note: 'UTR 412345678901' })).status).toBe(400);
    expect((await settle({ fromMemberId: r, toMemberId: a, amountPaise: 10, utr: '412345678901' })).status).toBe(400);
    expect((await settle({ fromMemberId: r, toMemberId: randomUUID(), amountPaise: 10 })).body.code).toBe('unknown_member');
    const outsider = await t.signIn('Outsider');
    expect((await settle({ fromMemberId: r, toMemberId: a, amountPaise: 10 }, outsider)).status).toBe(404);
  });

  it('is idempotent, versioned on edits, and soft-deleted with history', async () => {
    const id = randomUUID();
    const b = { id, fromMemberId: r, toMemberId: a, amountPaise: 100000, method: 'upi' };
    const first = await t.http.post(`/groups/${groupId}/settlements`).set(ravi.auth).send(b);
    const again = await t.http.post(`/groups/${groupId}/settlements`).set(ravi.auth).send(b);
    expect(again.status).toBe(201);
    expect(again.body).toEqual(first.body);
    expect((await t.http.post(`/groups/${groupId}/settlements`).set(ravi.auth).send({ ...b, amountPaise: 1 })).status).toBe(409);
    expect((await net())[r]).toBe(-150000);

    const url = `/groups/${groupId}/settlements/${id}`;
    const e = await t.http.patch(url).set(asha.auth).send({ version: 1, amountPaise: 120000 });
    expect(e.status).toBe(200);
    expect(e.body.version).toBe(2);
    expect((await net())[r]).toBe(-130000);
    const stale = await t.http.patch(url).set(ravi.auth).send({ version: 1, amountPaise: 1 });
    expect(stale.status).toBe(409);
    expect(stale.body).toMatchObject({ code: 'version_conflict', details: { currentVersion: 2 } });

    expect((await t.http.delete(url).set(ravi.auth)).status).toBe(204);
    expect((await t.http.delete(url).set(ravi.auth)).status).toBe(204);
    expect((await net())[r]).toBe(-250000);
    expect((await t.http.get(`/groups/${groupId}/settlements`).set(asha.auth)).body.map((s: { id: string }) => s.id)).not.toContain(id);
    expect(
      (await t.http.get(`/groups/${groupId}/settlements?includeDeleted=true`).set(asha.auth)).body.map((s: { id: string }) => s.id),
    ).toContain(id);
    const history = await t.http.get(`${url}/history`).set(asha.auth);
    expect(history.body.map((h: { action: string }) => h.action)).toEqual(['create', 'update', 'delete']);
    expect(history.body[1].before.amountPaise).toBe(100000);
    expect(history.body[1].after.amountPaise).toBe(120000);
  });

  it('settling everything lets a member leave', async () => {
    await settle({ fromMemberId: r, toMemberId: a, amountPaise: 250000 }).expect(201);
    expect(await net()).toEqual({ [a]: 0, [r]: 0 });
    const b = (await t.http.get(`/groups/${groupId}/balances`).set(ravi.auth)).body;
    expect(b.transfers).toEqual([]);
    expect((await t.http.delete(`/groups/${groupId}/members/${r}`).set(ravi.auth)).status).toBe(204);
    expect((await t.http.get(`/groups/${groupId}`).set(ravi.auth)).status).toBe(404);
  });
});
