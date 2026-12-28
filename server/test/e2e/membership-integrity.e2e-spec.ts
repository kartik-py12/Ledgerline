import { randomUUID } from 'crypto';
import { createGroup, createTestApp, joinGroup, TestApp, TestUser } from '../support/app';

/**
 * Review findings A1 and A2: leaving or being removed is final for that
 * member row. A removed member can't walk back in on a link they made, and
 * no later money change may move a left member's balance (it was zero when
 * they left, and nobody can settle with them any more).
 */
describe('membership integrity', () => {
  let t: TestApp;
  let asha: TestUser, ravi: TestUser, mallory: TestUser, neha: TestUser;
  beforeAll(async () => {
    t = await createTestApp();
    asha = await t.signIn('Asha');
    ravi = await t.signIn('Ravi');
    mallory = await t.signIn('Mallory');
    neha = await t.signIn('Neha');
  });
  afterAll(() => t.close());

  const dinner = (groupId: string, payer: string, members: string[], totalPaise = 10000) =>
    ({
      id: randomUUID(),
      payerMemberId: payer,
      totalPaise,
      description: 'Dinner',
      date: '2026-12-20',
      splitType: 'equal',
      shares: members.map((memberId) => ({ memberId })),
    }) as const;

  const balanceOf = async (groupId: string, memberId: string): Promise<number> => {
    const b = await t.http.get(`/groups/${groupId}/balances`).set(asha.auth);
    return (b.body.members as { memberId: string; netPaise: number }[]).find((m) => m.memberId === memberId)?.netPaise ?? 0;
  };

  describe('A1: removed members cannot rejoin on their own links', () => {
    it('removing a member revokes the links they made; their old link no longer opens the group', async () => {
      const { groupId } = await createGroup(t, asha);
      const malloryMember = await joinGroup(t, asha, mallory, groupId);
      const inv = await t.http.post('/invites').set(mallory.auth).send({ kind: 'group', groupId });
      expect(inv.status).toBe(201);
      expect((await t.http.delete(`/groups/${groupId}/members/${malloryMember}`).set(asha.auth)).status).toBe(204);

      const acc = await t.http.post(`/invites/${inv.body.token}/accept`).set(mallory.auth);
      expect(acc.status).toBe(404);
      expect((await t.http.get(`/groups/${groupId}`).set(mallory.auth)).status).toBe(404);
      // Nor can she hand the link to someone else.
      expect((await t.http.post(`/invites/${inv.body.token}/accept`).set(neha.auth)).status).toBe(404);
      expect((await t.http.get(`/invites/${inv.body.token}`)).body.valid).toBe(false);
    });

    it('a link from someone who has since left stops working, even when it was not revoked by removal', async () => {
      const { groupId } = await createGroup(t, asha);
      const raviMember = await joinGroup(t, asha, ravi, groupId);
      const inv = await t.http.post('/invites').set(ravi.auth).send({ kind: 'group', groupId });
      // Simulate a link that survived (e.g. made before this fix): un-revoke it after Ravi leaves.
      expect((await t.http.delete(`/groups/${groupId}/members/${raviMember}`).set(ravi.auth)).status).toBe(204);
      await t.db.updateTable('invites').set({ revokedAt: null }).where('id', '=', inv.body.id).execute();

      expect((await t.http.post(`/invites/${inv.body.token}/accept`).set(neha.auth)).status).toBe(404);
      expect((await t.http.post(`/invites/${inv.body.token}/accept`).set(ravi.auth)).status).toBe(404);
      expect((await t.http.get(`/invites/${inv.body.token}`)).body.valid).toBe(false);
    });

    it('a removed member can still come back on a fresh link from someone still in the group', async () => {
      const { groupId } = await createGroup(t, asha);
      const malloryMember = await joinGroup(t, asha, mallory, groupId);
      expect((await t.http.delete(`/groups/${groupId}/members/${malloryMember}`).set(asha.auth)).status).toBe(204);
      const back = await joinGroup(t, asha, mallory, groupId);
      expect(back).not.toBe(malloryMember);
      expect((await t.http.get(`/groups/${groupId}`).set(mallory.auth)).status).toBe(200);
    });

    it('links made by members who stay keep working after someone else is removed', async () => {
      const { groupId } = await createGroup(t, asha);
      const malloryMember = await joinGroup(t, asha, mallory, groupId);
      const ashaLink = await t.http.post('/invites').set(asha.auth).send({ kind: 'group', groupId });
      expect((await t.http.delete(`/groups/${groupId}/members/${malloryMember}`).set(asha.auth)).status).toBe(204);
      expect((await t.http.post(`/invites/${ashaLink.body.token}/accept`).set(neha.auth)).status).toBe(200);
    });
  });

  describe('A2: money changes may not move a left member\'s balance', () => {
    it('restoring a deleted expense that a left member was on is refused (409 member_left)', async () => {
      const { groupId, ownerMemberId } = await createGroup(t, asha);
      const raviMember = await joinGroup(t, asha, ravi, groupId);
      const e = dinner(groupId, ownerMemberId, [ownerMemberId, raviMember]);
      expect((await t.http.post(`/groups/${groupId}/expenses`).set(asha.auth).send(e)).status).toBe(201);
      expect((await t.http.delete(`/groups/${groupId}/expenses/${e.id}`).set(asha.auth)).status).toBe(204);
      expect((await t.http.delete(`/groups/${groupId}/members/${raviMember}`).set(ravi.auth)).status).toBe(204);

      const r = await t.http.post(`/groups/${groupId}/expenses/${e.id}/restore`).set(asha.auth);
      expect(r.status).toBe(409);
      expect(r.body.code).toBe('member_left');
      expect(r.body.details.memberIds).toEqual([raviMember]);
      expect(await balanceOf(groupId, raviMember)).toBe(0);
    });

    it('deleting or editing a settlement with a left member is refused; editing its note is fine', async () => {
      const { groupId, ownerMemberId } = await createGroup(t, asha);
      const raviMember = await joinGroup(t, asha, ravi, groupId);
      await t.http.post(`/groups/${groupId}/expenses`).set(asha.auth).send(dinner(groupId, ownerMemberId, [ownerMemberId, raviMember]));
      const sid = randomUUID();
      const s = await t.http.post(`/groups/${groupId}/settlements`).set(ravi.auth).send({
        id: sid, fromMemberId: raviMember, toMemberId: ownerMemberId, amountPaise: 5000, method: 'cash',
      });
      expect(s.status).toBe(201);
      expect((await t.http.delete(`/groups/${groupId}/members/${raviMember}`).set(ravi.auth)).status).toBe(204);

      const d = await t.http.delete(`/groups/${groupId}/settlements/${sid}`).set(asha.auth);
      expect(d.status).toBe(409);
      expect(d.body.code).toBe('member_left');
      const amt = await t.http.patch(`/groups/${groupId}/settlements/${sid}`).set(asha.auth).send({ version: 1, amountPaise: 4000 });
      expect(amt.status).toBe(409);
      expect(amt.body.code).toBe('member_left');
      const note = await t.http.patch(`/groups/${groupId}/settlements/${sid}`).set(asha.auth).send({ version: 1, note: 'cash at the station' });
      expect(note.status).toBe(200);
      expect(await balanceOf(groupId, raviMember)).toBe(0);
    });

    it('editing amounts on an expense a left member is on is refused; description edits still work', async () => {
      const { groupId, ownerMemberId } = await createGroup(t, asha);
      const raviMember = await joinGroup(t, asha, ravi, groupId);
      const nehaMember = await joinGroup(t, asha, neha, groupId);
      const e = dinner(groupId, ownerMemberId, [ownerMemberId, raviMember, nehaMember], 9000);
      await t.http.post(`/groups/${groupId}/expenses`).set(asha.auth).send(e);
      await t.http.post(`/groups/${groupId}/settlements`).set(ravi.auth).send({
        id: randomUUID(), fromMemberId: raviMember, toMemberId: ownerMemberId, amountPaise: 3000, method: 'upi',
      });
      expect((await t.http.delete(`/groups/${groupId}/members/${raviMember}`).set(ravi.auth)).status).toBe(204);

      const total = await t.http.patch(`/groups/${groupId}/expenses/${e.id}`).set(asha.auth).send({ version: 1, totalPaise: 12000 });
      expect(total.status).toBe(409);
      expect(total.body.code).toBe('member_left');
      // Dropping Ravi from the split would also move his balance.
      const drop = await t.http.patch(`/groups/${groupId}/expenses/${e.id}`).set(asha.auth).send({
        version: 1, splitType: 'equal', shares: [{ memberId: ownerMemberId }, { memberId: nehaMember }],
      });
      expect(drop.status).toBe(409);
      // Deleting it would too.
      const del = await t.http.delete(`/groups/${groupId}/expenses/${e.id}`).set(asha.auth);
      expect(del.status).toBe(409);
      expect(del.body.code).toBe('member_left');

      const desc = await t.http.patch(`/groups/${groupId}/expenses/${e.id}`).set(asha.auth).send({ version: 1, description: 'Dinner at the shack' });
      expect(desc.status).toBe(200);
      // Re-splitting between the active members only, with Ravi's share unchanged, is allowed.
      const resplit = await t.http.patch(`/groups/${groupId}/expenses/${e.id}`).set(asha.auth).send({
        version: 2, splitType: 'exact',
        shares: [{ memberId: ownerMemberId, value: 2000 }, { memberId: raviMember, value: 3000 }, { memberId: nehaMember, value: 4000 }],
      });
      expect(resplit.status).toBe(200);
      expect(await balanceOf(groupId, raviMember)).toBe(0);
    });

    it('money changes between active members are unaffected', async () => {
      const { groupId, ownerMemberId } = await createGroup(t, asha);
      const raviMember = await joinGroup(t, asha, ravi, groupId);
      const nehaMember = await joinGroup(t, asha, neha, groupId);
      expect((await t.http.delete(`/groups/${groupId}/members/${raviMember}`).set(ravi.auth)).status).toBe(204);
      const e = dinner(groupId, ownerMemberId, [ownerMemberId, nehaMember]);
      expect((await t.http.post(`/groups/${groupId}/expenses`).set(asha.auth).send(e)).status).toBe(201);
      expect((await t.http.delete(`/groups/${groupId}/expenses/${e.id}`).set(asha.auth)).status).toBe(204);
      expect((await t.http.post(`/groups/${groupId}/expenses/${e.id}/restore`).set(asha.auth)).status).toBe(200);
    });
  });
});
