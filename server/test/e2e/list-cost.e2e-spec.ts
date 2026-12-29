import { randomUUID } from 'crypto';
import { createGroup, createTestApp, joinGroup, TestApp, TestUser } from '../support/app';

/**
 * Review A5: GET /groups and GET /friends must not load every group's ledger
 * one group at a time. The number of SQL statements per request stays the
 * same however many groups the caller is in, and the numbers stay right.
 */
describe('list endpoints cost a fixed number of queries', () => {
  let t: TestApp;
  let asha: TestUser, ravi: TestUser, meera: TestUser;
  beforeAll(async () => {
    t = await createTestApp();
    asha = await t.signIn('Asha');
    ravi = await t.signIn('Ravi');
    meera = await t.signIn('Meera');
  });
  afterAll(() => t.close());

  const addGroupWithExpense = async (paise: number) => {
    const { groupId, ownerMemberId } = await createGroup(t, asha, `Trip ${randomUUID().slice(0, 4)}`);
    const raviMember = await joinGroup(t, asha, ravi, groupId);
    const meeraMember = await joinGroup(t, asha, meera, groupId);
    const r = await t.http.post(`/groups/${groupId}/expenses`).set(asha.auth).send({
      id: randomUUID(), payerMemberId: ownerMemberId, totalPaise: paise, description: 'Dinner', date: '2026-12-20',
      splitType: 'equal', shares: [{ memberId: ownerMemberId }, { memberId: raviMember }, { memberId: meeraMember }],
    });
    expect(r.status).toBe(201);
    const s = await t.http.post(`/groups/${groupId}/settlements`).set(ravi.auth).send({
      id: randomUUID(), fromMemberId: raviMember, toMemberId: ownerMemberId, amountPaise: 100, method: 'cash',
    });
    expect(s.status).toBe(201);
    return groupId;
  };

  const countQueries = async (path: string, user: TestUser) => {
    const spy = jest.spyOn(t.pglite, 'query');
    try {
      const r = await t.http.get(path).set(user.auth);
      expect(r.status).toBe(200);
      return { n: spy.mock.calls.length, body: r.body };
    } finally {
      spy.mockRestore();
    }
  };

  it('GET /groups and GET /friends do not grow with the number of groups', async () => {
    await addGroupWithExpense(3000);
    const groupsSmall = await countQueries('/groups', asha);
    const friendsSmall = await countQueries('/friends', asha);
    for (let i = 0; i < 4; i++) await addGroupWithExpense(3000 + i * 300);
    const groupsBig = await countQueries('/groups', asha);
    const friendsBig = await countQueries('/friends', asha);
    expect(groupsBig.body).toHaveLength(5);
    expect(groupsBig.n).toBe(groupsSmall.n);
    expect(friendsBig.n).toBe(friendsSmall.n);
  });

  it('the list numbers match each group\'s own balances', async () => {
    const groups = (await t.http.get('/groups').set(asha.auth)).body as { id: string; myMemberId: string; myNetPaise: number; memberCount: number }[];
    let raviNetToAsha = 0;
    for (const g of groups) {
      const b = (await t.http.get(`/groups/${g.id}/balances`).set(asha.auth)).body;
      const mine = b.members.find((m: { memberId: string }) => m.memberId === g.myMemberId);
      expect(g.myNetPaise).toBe(mine.netPaise);
      expect(g.memberCount).toBe(3);
      const raviGroups = (await t.http.get('/groups').set(ravi.auth)).body as { id: string; myMemberId: string }[];
      const raviMember = raviGroups.find((x) => x.id === g.id)!.myMemberId;
      for (const tr of b.transfers) {
        if (tr.fromMemberId === raviMember && tr.toMemberId === g.myMemberId) raviNetToAsha += tr.amountPaise;
      }
    }
    const friends = (await t.http.get('/friends').set(asha.auth)).body as { userId: string; netPaise: number; groups: unknown[] }[];
    const r = friends.find((f) => f.userId === ravi.userId)!;
    expect(r.groups).toHaveLength(groups.length);
    expect(r.netPaise).toBe(raviNetToAsha);
  });
});
