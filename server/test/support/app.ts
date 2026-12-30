import { randomUUID } from 'crypto';
import type { NestExpressApplication } from '@nestjs/platform-express';
import request from 'supertest';
type TestAgent = ReturnType<typeof request>;
import { closeApp, createApp } from '../../src/bootstrap';
import { AppConfig, loadConfig } from '../../src/config/config';
import type { Database } from '../../src/db/database';
import type { PGlite } from '@electric-sql/pglite';
import { createTestDb } from './pglite';
import { FakeFcmSender, FakeGoogleVerifier } from './fakes';

export const TEST_SECRET = 'test-secret-that-is-at-least-32-characters-long';

export function testConfig(over: Partial<AppConfig> = {}): AppConfig {
  return {
    ...loadConfig({ JWT_SECRET: TEST_SECRET, NODE_ENV: 'test', LOG_LEVEL: 'silent' }),
    rateLimitPerMinute: 100_000,
    authRateLimitPerMinute: 100_000,
    ...over,
  };
}

export interface TestUser {
  userId: string;
  name: string;
  accessToken: string;
  refreshToken: string;
  auth: { Authorization: string };
}

export interface TestApp {
  app: NestExpressApplication;
  http: TestAgent;
  db: Database;
  pglite: PGlite;
  fcm: FakeFcmSender;
  google: FakeGoogleVerifier;
  config: AppConfig;
  signIn(name: string, opts?: { sub?: string; inviteToken?: string }): Promise<TestUser & { body: any }>;
  close(): Promise<void>;
}

export async function createTestApp(over: Partial<AppConfig> = {}): Promise<TestApp> {
  const { db, pglite } = await createTestDb();
  const fcm = new FakeFcmSender();
  const google = new FakeGoogleVerifier();
  const config = testConfig(over);
  const app = await createApp({ config, db, googleVerifier: google, fcmSender: fcm });
  await app.init();
  const http = request(app.getHttpServer());
  return {
    app,
    http,
    db,
    pglite,
    fcm,
    google,
    config,
    async signIn(name, opts = {}) {
      const sub = opts.sub ?? `sub-${name.toLowerCase().replace(/\W+/g, '-')}-${randomUUID().slice(0, 8)}`;
      const res = await http
        .post('/auth/google')
        .send({ idToken: FakeGoogleVerifier.token({ sub, name }), ...(opts.inviteToken ? { inviteToken: opts.inviteToken } : {}) });
      if (res.status !== 200) throw new Error(`sign-in failed: ${res.status} ${JSON.stringify(res.body)}`);
      return {
        userId: res.body.user.id,
        name,
        accessToken: res.body.tokens.accessToken,
        refreshToken: res.body.tokens.refreshToken,
        auth: { Authorization: `Bearer ${res.body.tokens.accessToken}` },
        body: res.body,
      };
    },
    async close() {
      await closeApp(app);
      // Kysely only closes a driver it has used, so close PGlite ourselves.
      if (!pglite.closed) await pglite.close();
    },
  };
}

/** Creates a group owned by `owner` and returns its id and the owner's member id. */
export async function createGroup(t: TestApp, owner: TestUser, name = 'Goa trip'): Promise<{ groupId: string; ownerMemberId: string }> {
  const id = randomUUID();
  const res = await t.http.post('/groups').set(owner.auth).send({ id, name });
  if (res.status !== 201) throw new Error(`create group failed: ${res.status} ${JSON.stringify(res.body)}`);
  return { groupId: id, ownerMemberId: res.body.myMemberId };
}

/** Invites `user` into the group via a fresh group invite link; returns their member id. */
export async function joinGroup(t: TestApp, inviter: TestUser, user: TestUser, groupId: string): Promise<string> {
  const inv = await t.http.post('/invites').set(inviter.auth).send({ kind: 'group', groupId });
  if (inv.status !== 201) throw new Error(`invite failed: ${inv.status} ${JSON.stringify(inv.body)}`);
  const acc = await t.http.post(`/invites/${inv.body.token}/accept`).set(user.auth);
  if (acc.status !== 200) throw new Error(`accept failed: ${acc.status} ${JSON.stringify(acc.body)}`);
  return acc.body.memberId;
}
