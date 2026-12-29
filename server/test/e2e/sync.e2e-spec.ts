import { randomUUID } from 'crypto';
import { createGroup, createTestApp, joinGroup, TestApp, TestUser } from '../support/app';

/**
 * Review A3: incremental sync with a commit-ordered change sequence.
 * Every money change in a group takes the group row lock and bumps the
 * group's change counter, so sequence numbers are handed out in commit
 * order. A client keeps the highest changeSeq it has seen and asks for
 * changedAfter=<that>; it can never skip a change, including deletes, edits
 * made between pages, and rows that share a timestamp.
 */
describe('incremental sync (changedAfter)', () => {
  let t: TestApp;
  let asha: TestUser, ravi: TestUser;
  let groupId: string, owner: string, raviMember: string;
  beforeAll(async () => {
    t = await createTestApp();
    asha = await t.signIn('Asha');
    ravi = await t.signIn('Ravi');
    ({ groupId, ownerMemberId: owner } = await createGroup(t, asha));
    raviMember = await joinGroup(t, asha, ravi, groupId);
  });
  afterAll(() => t.close());

  const addExpense = async (description: string, totalPaise = 1000) => {
    const id = randomUUID();
    const r = await t.http.post(`/groups/${groupId}/expenses`).set(asha.auth).send({
      id, payerMemberId: owner, totalPaise, description, date: '2026-12-20', splitType: 'equal',
      shares: [{ memberId: owner }, { memberId: raviMember }],
    });
    expect(r.status).toBe(201);
    return r.body as { id: string; version: number; changeSeq: number };
  };

  /** Pulls every change after `cursor`, `limit` at a time, the way the app does. */
  const pullAll = async (path: 'expenses' | 'settlements', cursor: number, limit: number) => {
    const seen: { id: string; changeSeq: number; deletedAt: string | null; description?: string }[] = [];
    for (;;) {
      const r = await t.http.get(`/groups/${groupId}/${path}?changedAfter=${cursor}&limit=${limit}`).set(asha.auth);
      expect(r.status).toBe(200);
      if (r.body.length === 0) return { seen, cursor };
      seen.push(...r.body);
      cursor = r.body[r.body.length - 1].changeSeq;
    }
  };

  it('every expense carries a changeSeq that grows with each change, deletes included', async () => {
    const a = await addExpense('Ferry');
    const b = await addExpense('Fish thali');
    expect(b.changeSeq).toBeGreaterThan(a.changeSeq);
    const edit = await t.http.patch(`/groups/${groupId}/expenses/${a.id}`).set(asha.auth).send({ version: 1, description: 'Ferry to Divar' });
    expect(edit.body.changeSeq).toBeGreaterThan(b.changeSeq);
    expect((await t.http.delete(`/groups/${groupId}/expenses/${b.id}`).set(asha.auth)).status).toBe(204);

    const { seen } = await pullAll('expenses', 0, 50);
    const seqs = seen.map((e) => e.changeSeq);
    expect(seqs).toEqual([...seqs].sort((x, y) => x - y));
    const last = seen.slice(-2);
    expect(last.map((e) => e.id)).toEqual([a.id, b.id]);
    expect(last[1].deletedAt).not.toBeNull();
  });

  it('paging never skips a change made between pages', async () => {
    const start = (await pullAll('expenses', 0, 50)).cursor;
    const made = [];
    for (let i = 0; i < 5; i++) made.push(await addExpense(`Snack ${i}`));
    const first = await t.http.get(`/groups/${groupId}/expenses?changedAfter=${start}&limit=2`).set(asha.auth);
    expect(first.body.map((e: { id: string }) => e.id)).toEqual([made[0].id, made[1].id]);
    // Between pages: edit a row already pulled and add a new one.
    await t.http.patch(`/groups/${groupId}/expenses/${made[0].id}`).set(asha.auth).send({ version: 1, description: 'Snack 0 (corrected)' });
    const extra = await addExpense('Late chai');
    const rest = await pullAll('expenses', first.body[1].changeSeq, 2);
    expect(rest.seen.map((e) => e.id)).toEqual([made[2].id, made[3].id, made[4].id, made[0].id, extra.id]);
    expect(rest.seen[3].description).toBe('Snack 0 (corrected)');
  });

  it('rows that share a timestamp are not skipped (the cursor is unique, not a time)', async () => {
    const start = (await pullAll('expenses', 0, 50)).cursor;
    const made = [await addExpense('A'), await addExpense('B'), await addExpense('C')];
    await t.db
      .updateTable('expenses')
      .set({ updatedAt: new Date('2026-12-21T10:00:00.000Z') })
      .where('id', 'in', made.map((m) => m.id))
      .execute();
    const { seen } = await pullAll('expenses', start, 1);
    expect(seen.map((e) => e.id)).toEqual(made.map((m) => m.id));
  });

  it('settlements sync the same way, on the same group counter', async () => {
    const before = await addExpense('Bus', 2000);
    const sid = randomUUID();
    const s = await t.http.post(`/groups/${groupId}/settlements`).set(ravi.auth).send({
      id: sid, fromMemberId: raviMember, toMemberId: owner, amountPaise: 500, method: 'cash',
    });
    expect(s.status).toBe(201);
    expect(s.body.changeSeq).toBeGreaterThan(before.changeSeq);
    const edited = await t.http.patch(`/groups/${groupId}/settlements/${sid}`).set(asha.auth).send({ version: 1, note: 'at the bus stand' });
    expect(edited.body.changeSeq).toBeGreaterThan(s.body.changeSeq);
    expect((await t.http.delete(`/groups/${groupId}/settlements/${sid}`).set(asha.auth)).status).toBe(204);

    const { seen } = await pullAll('settlements', before.changeSeq, 1);
    expect(seen).toHaveLength(1);
    expect(seen[0].id).toBe(sid);
    expect(seen[0].deletedAt).not.toBeNull();
  });

  it('refuses changedAfter together with offset or updatedSince', async () => {
    expect((await t.http.get(`/groups/${groupId}/expenses?changedAfter=0&offset=5`).set(asha.auth)).status).toBe(400);
    expect(
      (await t.http.get(`/groups/${groupId}/expenses?changedAfter=0&updatedSince=2026-12-01T00:00:00Z`).set(asha.auth)).status,
    ).toBe(400);
    expect((await t.http.get(`/groups/${groupId}/settlements?changedAfter=-1`).set(asha.auth)).status).toBe(400);
  });
});
