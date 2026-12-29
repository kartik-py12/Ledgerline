import { canonicalJson, requestHash } from '../../src/common/crypto';
import { containsLongDigitRun } from '../../src/common/validators';
import { loadConfig } from '../../src/config/config';
import { todayIst } from '../../src/common/dates';
import { redactUrl } from '../../src/app.module';

describe('privacy guard on free text', () => {
  it.each(['UTR 412345678901', 'acct 1234 5678 9012', '123-456-789', 'ref:123456789'])('rejects %s', (s) => {
    expect(containsLongDigitRun(s)).toBe(true);
  });
  it.each(['Dinner for 4 on 28/12', 'Rs 12345678', 'Flat 12B, 2 nights', 'XX1234'])('allows %s', (s) => {
    expect(containsLongDigitRun(s)).toBe(false);
  });
});

describe('request hashing', () => {
  it('is independent of key order and ignores undefined', () => {
    expect(canonicalJson({ b: 1, a: [1, { d: 2, c: 3 }], u: undefined })).toBe('{"a":[1,{"c":3,"d":2}],"b":1}');
    expect(requestHash({ x: 1, y: 2 })).toBe(requestHash({ y: 2, x: 1 }));
    expect(requestHash({ x: 1 })).not.toBe(requestHash({ x: 2 }));
  });
});

describe('config', () => {
  it('requires a long JWT secret', () => {
    expect(() => loadConfig({})).toThrow(/JWT_SECRET/);
    expect(() => loadConfig({ JWT_SECRET: 'short' })).toThrow(/JWT_SECRET/);
  });
  it('parses env', () => {
    const c = loadConfig({
      JWT_SECRET: 'x'.repeat(32),
      PORT: '8080',
      CORS_ORIGINS: 'https://a.test, https://b.test',
      GOOGLE_CLIENT_IDS: 'id1.apps.googleusercontent.com',
    });
    expect(c.port).toBe(8080);
    expect(c.corsOrigins).toEqual(['https://a.test', 'https://b.test']);
    expect(c.googleClientIds).toEqual(['id1.apps.googleusercontent.com']);
    expect(c.accessTokenTtlSeconds).toBe(900);
    expect(() => loadConfig({ JWT_SECRET: 'x'.repeat(32), PORT: 'abc' })).toThrow(/PORT/);
  });
  it('makes TRUST_PROXY an explicit choice in production (review A5)', () => {
    const base = { JWT_SECRET: 'x'.repeat(32) };
    // Unset in production: every client behind the reverse proxy would share one rate-limit bucket.
    expect(() => loadConfig({ ...base, NODE_ENV: 'production' })).toThrow(/TRUST_PROXY/);
    expect(loadConfig({ ...base, NODE_ENV: 'production', TRUST_PROXY: 'false' }).trustProxy).toBe(false);
    expect(loadConfig({ ...base }).trustProxy).toBe(false);
    expect(loadConfig({ ...base, TRUST_PROXY: 'true' }).trustProxy).toBe(true);
    expect(loadConfig({ ...base, TRUST_PROXY: '1' }).trustProxy).toBe(1);
    expect(loadConfig({ ...base, TRUST_PROXY: 'loopback, 172.16.0.0/12' }).trustProxy).toEqual(['loopback', '172.16.0.0/12']);
    expect(() => loadConfig({ ...base, TRUST_PROXY: 'yes please' })).toThrow(/TRUST_PROXY/);
    expect(() => loadConfig({ ...base, TRUST_PROXY: '10.0.0.0/99' })).toThrow(/TRUST_PROXY/);
  });
});

describe('misc', () => {
  it('todayIst rolls over at IST midnight', () => {
    expect(todayIst(new Date('2026-12-28T18:29:00Z'))).toBe('2026-12-28');
    expect(todayIst(new Date('2026-12-28T18:31:00Z'))).toBe('2026-12-29');
  });
  it('redacts invite tokens from logged URLs', () => {
    expect(redactUrl('/invites/abcdefghijklmnopqrstuvwxyz012345/accept')).toBe('/invites/[token]/accept');
    expect(redactUrl('/invites/by-id/0b1c')).toBe('/invites/by-id/0b1c');
    expect(redactUrl('/groups')).toBe('/groups');
  });
});

describe('Google verifier', () => {
  it('refuses to verify when no client IDs are configured (no network call)', async () => {
    const { GoogleAuthLibraryVerifier } = await import('../../src/auth/google-verifier');
    await expect(new GoogleAuthLibraryVerifier([]).verify('anything')).rejects.toMatchObject({ status: 401 });
  });
});
