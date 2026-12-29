import { Inject, Injectable } from '@nestjs/common';
import { JwtService } from '@nestjs/jwt';
import { randomUUID } from 'crypto';
import { APP_CONFIG, AppConfig } from '../config/config';
import { Kysely } from 'kysely';
import { Database, KYSELY } from '../db/database';
import type { DB } from '../db/types';
import { randomToken, sha256 } from '../common/crypto';
import { unauthorized } from '../common/errors';

export interface TokenPair {
  accessToken: string;
  accessTokenExpiresIn: number;
  refreshToken: string;
  refreshTokenExpiresAt: string;
}

interface AccessClaims {
  sub: string;
  /** The session: the refresh-token family this access token was issued with. */
  sid: string;
  typ: 'access';
}

/** Who an access token speaks for, once its session is known to be live. */
export interface AccessSession {
  userId: string;
  sessionId: string;
}

/**
 * Short-lived HS256 access JWTs plus opaque rotating refresh tokens.
 * Refresh tokens are stored only as SHA-256 hashes. Presenting a refresh
 * token that was already used revokes its whole family (theft detection).
 *
 * A refresh-token family is a session. Access tokens carry its id (`sid`) and
 * are accepted only while the session is live and the user exists, so logout,
 * theft detection and account deletion end access at once rather than after
 * the access TTL (review A5).
 */
@Injectable()
export class TokensService {
  constructor(
    private readonly jwt: JwtService,
    @Inject(APP_CONFIG) private readonly config: AppConfig,
    @Inject(KYSELY) private readonly db: Database,
  ) {}

  /** Starts a new session for the user. */
  async issue(userId: string, familyId: string = randomUUID()): Promise<TokenPair> {
    const refresh = await this.insertRefresh(this.db, userId, familyId);
    return this.pair(userId, familyId, refresh);
  }

  private async insertRefresh(
    db: Kysely<DB>,
    userId: string,
    familyId: string,
  ): Promise<{ refreshToken: string; expiresAt: Date }> {
    const refreshToken = randomToken();
    const expiresAt = new Date(Date.now() + this.config.refreshTokenTtlDays * 86_400_000);
    await db
      .insertInto('refreshTokens')
      .values({ id: randomUUID(), userId, familyId, tokenHash: sha256(refreshToken), expiresAt })
      .execute();
    return { refreshToken, expiresAt };
  }

  private pair(userId: string, familyId: string, r: { refreshToken: string; expiresAt: Date }): TokenPair {
    return {
      accessToken: this.signAccess(userId, familyId),
      accessTokenExpiresIn: this.config.accessTokenTtlSeconds,
      refreshToken: r.refreshToken,
      refreshTokenExpiresAt: r.expiresAt.toISOString(),
    };
  }

  signAccess(userId: string, sessionId: string): string {
    const claims: AccessClaims = { sub: userId, sid: sessionId, typ: 'access' };
    return this.jwt.sign(claims, {
      secret: this.config.jwtSecret,
      expiresIn: this.config.accessTokenTtlSeconds,
      issuer: this.config.jwtIssuer,
      algorithm: 'HS256',
    });
  }

  /** Checks the signature and expiry, then that the session is live and the user exists. */
  async verifyAccess(token: string): Promise<AccessSession> {
    let claims: AccessClaims;
    try {
      claims = this.jwt.verify<AccessClaims>(token, {
        secret: this.config.jwtSecret,
        issuer: this.config.jwtIssuer,
        algorithms: ['HS256'],
      });
      if (claims.typ !== 'access' || typeof claims.sub !== 'string' || typeof claims.sid !== 'string') {
        throw new Error('wrong token type');
      }
    } catch {
      throw unauthorized('invalid or expired access token');
    }
    // A family is live while any of its rows is unrevoked (rotation marks rows
    // used, logout and theft detection revoke them all).
    const live = await this.db
      .selectFrom('refreshTokens as r')
      .innerJoin('users as u', 'u.id', 'r.userId')
      .select(['r.id'])
      .where('r.familyId', '=', claims.sid)
      .where('r.userId', '=', claims.sub)
      .where('r.revokedAt', 'is', null)
      .where('u.deletedAt', 'is', null)
      .limit(1)
      .executeTakeFirst();
    if (!live) throw unauthorized('session ended');
    return { userId: claims.sub, sessionId: claims.sid };
  }

  async rotate(refreshToken: string): Promise<{ userId: string; tokens: TokenPair }> {
    const hash = sha256(refreshToken);
    const result = await this.db.transaction().execute(async (trx) => {
      const row = await trx
        .selectFrom('refreshTokens')
        .selectAll()
        .where('tokenHash', '=', hash)
        .forUpdate()
        .executeTakeFirst();
      if (!row) return { error: 'unknown' as const };
      if (row.usedAt || row.revokedAt) {
        await TokensService.endSession(trx, row.familyId);
        return { error: 'reused' as const };
      }
      if (row.expiresAt.getTime() <= Date.now()) return { error: 'expired' as const };
      const user = await trx.selectFrom('users').select(['id']).where('id', '=', row.userId).where('deletedAt', 'is', null).executeTakeFirst();
      if (!user) return { error: 'unknown' as const };
      await trx.updateTable('refreshTokens').set({ usedAt: new Date() }).where('id', '=', row.id).execute();
      // The successor is inserted in the same transaction (review A4): a replay
      // of the old token waits on its row lock and, once it sees usedAt, its
      // family revoke covers the successor too.
      const next = await this.insertRefresh(trx, row.userId, row.familyId);
      return { userId: row.userId, familyId: row.familyId, next };
    });
    if ('error' in result) throw unauthorized('invalid refresh token');
    return { userId: result.userId, tokens: this.pair(result.userId, result.familyId, result.next) };
  }

  async revoke(refreshToken: string): Promise<void> {
    const row = await this.db
      .selectFrom('refreshTokens')
      .select(['familyId'])
      .where('tokenHash', '=', sha256(refreshToken))
      .executeTakeFirst();
    if (!row) return;
    await this.db.transaction().execute((trx) => TokensService.endSession(trx, row.familyId));
  }

  /**
   * Ends a session: revokes every token of the family (its access tokens stop
   * at the next request) and unregisters the push tokens it registered.
   */
  static async endSession(trx: Kysely<DB>, familyId: string): Promise<void> {
    await trx
      .updateTable('refreshTokens')
      .set({ revokedAt: new Date() })
      .where('familyId', '=', familyId)
      .where('revokedAt', 'is', null)
      .execute();
    await trx.deleteFrom('deviceTokens').where('sessionId', '=', familyId).execute();
  }
}
