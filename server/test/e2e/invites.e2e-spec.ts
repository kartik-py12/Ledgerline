import { randomUUID } from 'crypto';
import { createGroup, createTestApp, TestApp, TestUser } from '../support/app';

describe('invites', () => {
  let t: TestApp;
  let asha: TestUser;
  beforeAll(async () => {
    t = await createTestApp();
    asha = await t.signIn('Asha Verma');
  });
  afterAll(() => t.close());

  it('friend invite makes a friendship once, and lists friends', async () => {
    const inv = await t.http.post('/invites').set(asha.auth).send({ kind: 'friend' });
    expect(inv.status).toBe(201);
    expect(inv.body.url).toBe(`ledgerline://invite/${inv.body.token}`);
    // Only the hash is stored.
    const stored = await t.db.selectFrom('invites').selectAll().where('id', '=', inv.body.id).executeTakeFirstOrThrow();
    expect(JSON.stringify(stored)).not.toContain(inv.body.token);

    const preview = await t.http.get(`/invites/${inv.body.token}`);
    expect(preview.status).toBe(200);
    expect(preview.body).toMatchObject({ kind: 'friend', inviterName: 'Asha Verma', valid: true });

    expect((await t.http.post(`/invites/${inv.body.token}/accept`).set(asha.auth)).body.code).toBe('own_invite');

    const ravi = await t.signIn('Ravi Kumar');
    const acc = await t.http.post(`/invites/${inv.body.token}/accept`).set(ravi.auth);
    expect(acc.status).toBe(200);
    expect(acc.body).toMatchObject({ kind: 'friend', friendUserId: asha.userId, alreadyAccepted: false });
    const again = await t.http.post(`/invites/${inv.body.token}/accept`).set(ravi.auth);
    expect(again.body.alreadyAccepted).toBe(true);

    const friends = await t.http.get('/friends').set(asha.auth);
    expect(friends.body.map((f: { userId: string }) => f.userId)).toEqual([ravi.userId]);
    expect(friends.body[0]).toMatchObject({ name: 'Ravi Kumar', netPaise: 0, groups: [] });
    expect((await t.http.get('/friends').set(ravi.auth)).body[0].userId).toBe(asha.userId);

    expect((await t.http.delete(`/friends/${ravi.userId}`).set(asha.auth)).status).toBe(204);
    expect((await t.http.get('/friends').set(ravi.auth)).body).toEqual([]);
    expect((await t.http.delete(`/friends/${ravi.userId}`).set(asha.auth)).status).toBe(404);
  });

  it('lets a new user claim a placeholder at sign-up, keeping its expenses', async () => {
    const { groupId, ownerMemberId } = await createGroup(t, asha, 'Goa trip');
    const phId = randomUUID();
    await t.http.post(`/groups/${groupId}/members`).set(asha.auth).send({ id: phId, displayName: 'Neha' }).expect(201);
    await t.http
      .post(`/groups/${groupId}/expenses`)
      .set(asha.auth)
      .send({
        id: randomUUID(),
        payerMemberId: ownerMemberId,
        totalPaise: 3000,
        description: 'Scooter rent',
        date: '2026-12-22',
        splitType: 'equal',
        shares: [{ memberId: ownerMemberId }, { memberId: phId }],
      })
      .expect(201);

    const inv = await t.http.post('/invites').set(asha.auth).send({ kind: 'group', groupId, memberId: phId });
    expect(inv.body.maxUses).toBe(1);
    const preview = await t.http.get(`/invites/${inv.body.token}`);
    expect(preview.body).toMatchObject({ kind: 'group', groupName: 'Goa trip', placeholderName: 'Neha', valid: true });

    const neha = await t.signIn('Neha Singh', { inviteToken: inv.body.token });
    expect(neha.body.created).toBe(true);
    expect(neha.body.invite).toMatchObject({ accepted: true, result: { kind: 'group', groupId, memberId: phId } });

    const g = await t.http.get(`/groups/${groupId}`).set(neha.auth);
    expect(g.status).toBe(200);
    expect(g.body.myMemberId).toBe(phId);
    expect(g.body.members.find((m: { id: string }) => m.id === phId)).toMatchObject({
      placeholder: false,
      userId: neha.userId,
      displayName: 'Neha Singh',
    });
    const bal = await t.http.get(`/groups/${groupId}/balances`).set(neha.auth);
    expect(bal.body.members.find((m: { memberId: string }) => m.memberId === phId).netPaise).toBe(-1500);

    // Claiming made them friends, with the group balance on the friend card.
    const friends = await t.http.get('/friends').set(neha.auth);
    expect(friends.body[0]).toMatchObject({ userId: asha.userId, netPaise: -1500 });
    expect(friends.body[0].groups).toEqual([{ groupId, groupName: 'Goa trip', netPaise: -1500 }]);

    // The single-use invite is now spent; the preview says so.
    expect((await t.http.get(`/invites/${inv.body.token}`)).body.valid).toBe(false);
    const late = await t.signIn('Somebody Else', { inviteToken: inv.body.token });
    expect(late.body.invite).toMatchObject({ accepted: false });
    expect(['placeholder_claimed', 'invite_used_up']).toContain(late.body.invite.errorCode);
    expect((await t.http.get(`/groups/${groupId}`).set(late.auth)).status).toBe(404);
  });

  it('rejects expired, revoked, used-up and malformed invites', async () => {
    const { groupId } = await createGroup(t, asha, 'Cricket');
    const make = async (body: object = {}) =>
      (await t.http.post('/invites').set(asha.auth).send({ kind: 'group', groupId, ...body })).body;

    const expired = await make();
    await t.db.updateTable('invites').set({ expiresAt: new Date(Date.now() - 1000) }).where('id', '=', expired.id).execute();
    const u1 = await t.signIn('U1');
    const r1 = await t.http.post(`/invites/${expired.token}/accept`).set(u1.auth);
    expect(r1.status).toBe(409);
    expect(r1.body.code).toBe('invite_expired');

    const revoked = await make();
    expect((await t.http.delete(`/invites/by-id/${revoked.id}`).set(u1.auth)).status).toBe(404);
    expect((await t.http.delete(`/invites/by-id/${revoked.id}`).set(asha.auth)).status).toBe(204);
    expect((await t.http.post(`/invites/${revoked.token}/accept`).set(u1.auth)).status).toBe(404);

    const once = await make({ maxUses: 1 });
    expect((await t.http.post(`/invites/${once.token}/accept`).set(u1.auth)).status).toBe(200);
    const u2 = await t.signIn('U2');
    const r2 = await t.http.post(`/invites/${once.token}/accept`).set(u2.auth);
    expect(r2.status).toBe(409);
    expect(r2.body.code).toBe('invite_used_up');
    // Re-accepting by an existing member is harmless.
    expect((await t.http.post(`/invites/${once.token}/accept`).set(u1.auth)).body.alreadyAccepted).toBe(true);

    expect((await t.http.get('/invites/short')).status).toBe(400);
    expect((await t.http.get(`/invites/${'x'.repeat(43)}`)).status).toBe(404);
    // Non-members cannot create invites for the group.
    expect((await t.http.post('/invites').set(u2.auth).send({ kind: 'group', groupId })).status).toBe(404);
    expect((await t.http.post('/invites').set(asha.auth).send({ kind: 'friend', groupId })).status).toBe(409);
  });
});
