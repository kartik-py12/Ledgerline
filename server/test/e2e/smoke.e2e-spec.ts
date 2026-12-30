import { createTestApp, TestApp } from '../support/app';

describe('smoke', () => {
  let t: TestApp;
  beforeAll(async () => {
    t = await createTestApp();
  });
  afterAll(() => t.close());

  it('health and sign-in', async () => {
    const h = await t.http.get('/health');
    expect(h.status).toBe(200);
    expect(h.body).toMatchObject({ status: 'ok', db: 'ok' });
    const asha = await t.signIn('Asha Verma');
    const me = await t.http.get('/me').set(asha.auth);
    expect(me.status).toBe(200);
    expect(me.body.name).toBe('Asha Verma');
  });
});
