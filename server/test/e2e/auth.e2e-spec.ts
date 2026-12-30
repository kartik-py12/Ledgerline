import { JwtService } from '@nestjs/jwt';
import { createTestApp, TestApp, TEST_SECRET } from '../support/app';
import { FakeGoogleVerifier } from '../support/fakes';

describe('auth', () => {
  let t: TestApp;
  beforeAll(async () => {
    t = await createTestApp({ corsOrigins: ['https://app.ledgerline.test'] });
  });
  afterAll(() => t.close());

  it('signs up on first Google sign-in and signs in afterwards', async () => {
    const token = FakeGoogleVerifier.token({ sub: 'g-asha', name: 'Asha Verma', email: 'asha@example.test' });
    const first = await t.http.post('/auth/google').send({ idToken: token });
    expect(first.status).toBe(200);
    expect(first.body.created).toBe(true);
    expect(first.body.user).toMatchObject({ name: 'Asha Verma', email: 'asha@example.test', upiVpa: null, upiVisible: false });
    expect(first.body.tokens.accessTokenExpiresIn).toBe(900);
    const second = await t.http.post('/auth/google').send({ idToken: token });
    expect(second.body.created).toBe(false);
    expect(second.body.user.id).toBe(first.body.user.id);
  });

  it('does not store an unverified email', async () => {
    const res = await t.http
      .post('/auth/google')
      .send({ idToken: FakeGoogleVerifier.token({ sub: 'g-unverified', name: 'Ravi', emailVerified: false }) });
    expect(res.body.user.email).toBeNull();
  });

  it('rejects a bad Google token', async () => {
    const res = await t.http.post('/auth/google').send({ idToken: 'not-a-real-google-token' });
    expect(res.status).toBe(401);
    expect(res.body.code).toBe('unauthorized');
  });

  it('requires a valid access token on private routes', async () => {
    expect((await t.http.get('/me')).status).toBe(401);
    expect((await t.http.get('/me').set('Authorization', 'Bearer nope')).status).toBe(401);
    const jwt = new JwtService();
    const expired = jwt.sign({ sub: 'x', typ: 'access' }, { secret: TEST_SECRET, issuer: t.config.jwtIssuer, expiresIn: -10 });
    expect((await t.http.get('/me').set('Authorization', `Bearer ${expired}`)).status).toBe(401);
    const wrongKey = jwt.sign({ sub: 'x', typ: 'access' }, { secret: 'y'.repeat(40), issuer: t.config.jwtIssuer });
    expect((await t.http.get('/me').set('Authorization', `Bearer ${wrongKey}`)).status).toBe(401);
    const wrongType = jwt.sign({ sub: 'x', typ: 'refresh' }, { secret: TEST_SECRET, issuer: t.config.jwtIssuer });
    expect((await t.http.get('/me').set('Authorization', `Bearer ${wrongType}`)).status).toBe(401);
  });

  it('rotates refresh tokens and revokes the family when an old one is replayed', async () => {
    const u = await t.signIn('Meera');
    const r1 = await t.http.post('/auth/refresh').send({ refreshToken: u.refreshToken });
    expect(r1.status).toBe(200);
    expect(r1.body.refreshToken).not.toBe(u.refreshToken);
    const me = await t.http.get('/me').set('Authorization', `Bearer ${r1.body.accessToken}`);
    expect(me.body.id).toBe(u.userId);

    // Replaying the first token (theft) kills the whole session family.
    expect((await t.http.post('/auth/refresh').send({ refreshToken: u.refreshToken })).status).toBe(401);
    expect((await t.http.post('/auth/refresh').send({ refreshToken: r1.body.refreshToken })).status).toBe(401);
  });

  it('logout revokes the refresh token', async () => {
    const u = await t.signIn('Kabir');
    expect((await t.http.post('/auth/logout').send({ refreshToken: u.refreshToken })).status).toBe(204);
    expect((await t.http.post('/auth/refresh').send({ refreshToken: u.refreshToken })).status).toBe(401);
  });

  it('updates the profile and only shows UPI when chosen', async () => {
    const u = await t.signIn('Asha');
    const res = await t.http.patch('/me').set(u.auth).send({ upiVpa: 'chai.wala@okaxis', upiVisible: true, name: 'Asha V' });
    expect(res.status).toBe(200);
    expect(res.body).toMatchObject({ upiVpa: 'chai.wala@okaxis', upiVisible: true, name: 'Asha V' });
    const cleared = await t.http.patch('/me').set(u.auth).send({ upiVpa: null });
    expect(cleared.body).toMatchObject({ upiVpa: null, upiVisible: false });
  });

  it('validates input and rejects unknown fields', async () => {
    const u = await t.signIn('Dev');
    const bad = await t.http.patch('/me').set(u.auth).send({ upiVpa: 'not a vpa' });
    expect(bad.status).toBe(400);
    expect(bad.body.code).toBe('validation_failed');
    const digits = await t.http.patch('/me').set(u.auth).send({ name: 'Acct 123456789012' });
    expect(digits.status).toBe(400);
    const extra = await t.http.patch('/me').set(u.auth).send({ name: 'Dev', accountNumber: 'XX1234' });
    expect(extra.status).toBe(400);
    expect(JSON.stringify(extra.body)).toContain('accountNumber');
  });

  it('sets security headers and honours the CORS allow-list', async () => {
    const res = await t.http.get('/health').set('Origin', 'https://app.ledgerline.test');
    expect(res.headers['x-content-type-options']).toBe('nosniff');
    expect(res.headers['x-powered-by']).toBeUndefined();
    expect(res.headers['access-control-allow-origin']).toBe('https://app.ledgerline.test');
    const other = await t.http.get('/health').set('Origin', 'https://evil.test');
    expect(other.headers['access-control-allow-origin']).toBeUndefined();
  });
});

describe('rate limiting', () => {
  let t: TestApp;
  beforeAll(async () => {
    t = await createTestApp({ authRateLimitPerMinute: 3, rateLimitPerMinute: 5 });
  });
  afterAll(() => t.close());

  it('limits sign-in attempts per IP', async () => {
    const codes: number[] = [];
    for (let i = 0; i < 5; i++) {
      codes.push((await t.http.post('/auth/google').send({ idToken: 'bad-token-xxxxxxxx' })).status);
    }
    expect(codes.slice(0, 3)).toEqual([401, 401, 401]);
    expect(codes.slice(3)).toEqual([429, 429]);
  });

  it('limits general API use per user, and never limits /health', async () => {
    // A fresh app so the auth bucket above does not interfere.
    const t2 = await createTestApp({ rateLimitPerMinute: 3 });
    try {
      const u = await t2.signIn('Zoya');
      const codes: number[] = [];
      for (let i = 0; i < 5; i++) codes.push((await t2.http.get('/me').set(u.auth)).status);
      expect(codes).toEqual([200, 200, 200, 429, 429]);
      for (let i = 0; i < 5; i++) expect((await t2.http.get('/health')).status).toBe(200);
    } finally {
      await t2.close();
    }
  });
});

describe('rate limiting behind a reverse proxy (review A5)', () => {
  it('keys the auth limit on the forwarded client address only when the proxy is trusted', async () => {
    const attempt = (t: TestApp, ip: string) =>
      t.http.post('/auth/google').set('X-Forwarded-For', ip).send({ idToken: 'bad-token-xxxxxxxx' });
    const trusted = await createTestApp({ authRateLimitPerMinute: 2, trustProxy: ['loopback'] });
    try {
      // Two clients behind the proxy each get their own bucket.
      expect((await attempt(trusted, '203.0.113.7')).status).toBe(401);
      expect((await attempt(trusted, '203.0.113.7')).status).toBe(401);
      expect((await attempt(trusted, '203.0.113.7')).status).toBe(429);
      expect((await attempt(trusted, '198.51.100.9')).status).toBe(401);
    } finally {
      await trusted.close();
    }
    const untrusted = await createTestApp({ authRateLimitPerMinute: 2, trustProxy: false });
    try {
      // Not trusted: X-Forwarded-For is ignored, so it can't be used to dodge the limit.
      expect((await attempt(untrusted, '203.0.113.7')).status).toBe(401);
      expect((await attempt(untrusted, '198.51.100.1')).status).toBe(401);
      expect((await attempt(untrusted, '198.51.100.2')).status).toBe(429);
    } finally {
      await untrusted.close();
    }
  });
});
