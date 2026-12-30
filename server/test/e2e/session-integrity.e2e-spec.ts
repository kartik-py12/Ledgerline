import { TokensService } from '../../src/auth/tokens.service';
import { createTestApp, TestApp } from '../support/app';

/**
 * Review A4 and A5 (sessions): an access token belongs to a refresh-token
 * family (its session). Ending the session (logout, theft detection, account
 * deletion) ends the access token too, rotation can't leak a token past theft
 * detection, and a push token can't be pulled away from another live session.
 */
describe('session integrity', () => {
  let t: TestApp;
  beforeAll(async () => {
    t = await createTestApp();
  });
  afterAll(() => t.close());

  it('an access token stops working when its session logs out', async () => {
    const u = await t.signIn('Kabir');
    expect((await t.http.get('/me').set(u.auth)).status).toBe(200);
    const r = await t.http.post('/auth/refresh').send({ refreshToken: u.refreshToken });
    expect(r.status).toBe(200);
    expect((await t.http.post('/auth/logout').send({ refreshToken: r.body.refreshToken })).status).toBe(204);
    // Both the first access token and the rotated one belong to the ended session.
    expect((await t.http.get('/me').set(u.auth)).status).toBe(401);
    expect((await t.http.get('/me').set('Authorization', `Bearer ${r.body.accessToken}`)).status).toBe(401);
  });

  it('logging out one session leaves the user\'s other sessions signed in', async () => {
    const phone = await t.signIn('Meera', { sub: 'g-meera-two-devices' });
    const watch = await t.signIn('Meera', { sub: 'g-meera-two-devices' });
    expect(watch.userId).toBe(phone.userId);
    await t.http.post('/auth/logout').send({ refreshToken: phone.refreshToken });
    expect((await t.http.get('/me').set(phone.auth)).status).toBe(401);
    expect((await t.http.get('/me').set(watch.auth)).status).toBe(200);
  });

  it('theft detection ends the access tokens of the family too', async () => {
    const u = await t.signIn('Dev');
    const r = await t.http.post('/auth/refresh').send({ refreshToken: u.refreshToken });
    expect((await t.http.post('/auth/refresh').send({ refreshToken: u.refreshToken })).status).toBe(401);
    expect((await t.http.get('/me').set('Authorization', `Bearer ${r.body.accessToken}`)).status).toBe(401);
  });

  it('a deleted user\'s access token stops working', async () => {
    const u = await t.signIn('Zoya');
    await t.db.updateTable('users').set({ deletedAt: new Date() }).where('id', '=', u.userId).execute();
    expect((await t.http.get('/me').set(u.auth)).status).toBe(401);
  });

  it('a replay landing between rotation and the new token\'s insert still kills the new token (A4)', async () => {
    const u = await t.signIn('Ravi');
    const tokens = t.app.get(TokensService);
    let replayed = false;
    const replay = async () => {
      replayed = true;
      expect((await t.http.post('/auth/refresh').send({ refreshToken: u.refreshToken })).status).toBe(401);
    };
    // If rotation issues the new refresh token after its transaction, the
    // replay runs in exactly the window the review describes.
    const original = tokens.issue.bind(tokens);
    const spy = jest.spyOn(tokens, 'issue').mockImplementation(async (...args) => {
      if (!replayed) await replay();
      return original(...args);
    });
    try {
      const r = await t.http.post('/auth/refresh').send({ refreshToken: u.refreshToken });
      expect(r.status).toBe(200);
      if (!replayed) await replay();
      expect((await t.http.post('/auth/refresh').send({ refreshToken: r.body.refreshToken })).status).toBe(401);
    } finally {
      spy.mockRestore();
    }
  });

  it('a push token held by another live session is not reassigned', async () => {
    const asha = await t.signIn('Asha');
    const mallory = await t.signIn('Mallory');
    const token = 'fcm-token-asha-phone-0001';
    expect((await t.http.post('/devices').set(asha.auth).send({ token, platform: 'android' })).status).toBe(204);
    expect((await t.http.post('/devices').set(mallory.auth).send({ token, platform: 'android' })).status).toBe(204);
    const rows = await t.db.selectFrom('deviceTokens').select(['userId']).where('token', '=', token).execute();
    expect(rows).toEqual([{ userId: asha.userId }]);
  });

  it('after a logout the same phone can register its push token for the next user', async () => {
    const asha = await t.signIn('Asha');
    const ravi = await t.signIn('Ravi');
    const token = 'fcm-token-shared-phone-0002';
    await t.http.post('/devices').set(asha.auth).send({ token, platform: 'android' });
    await t.http.post('/auth/logout').send({ refreshToken: asha.refreshToken });
    // Logging out unregisters the session's devices, so Asha's pushes stop on this phone.
    expect(await t.db.selectFrom('deviceTokens').select(['userId']).where('token', '=', token).execute()).toEqual([]);
    expect((await t.http.post('/devices').set(ravi.auth).send({ token, platform: 'android' })).status).toBe(204);
    const rows = await t.db.selectFrom('deviceTokens').select(['userId']).where('token', '=', token).execute();
    expect(rows).toEqual([{ userId: ravi.userId }]);
  });
});
