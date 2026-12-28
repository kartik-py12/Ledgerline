import { Inject, Injectable } from '@nestjs/common';
import { JwtService } from '@nestjs/jwt';
import { randomUUID } from 'crypto';
import { APP_CONFIG, AppConfig } from '../config/config';
import { Database, KYSELY } from '../db/database';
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
  typ: 'access';
}

/**
 * Short-lived HS256 access JWTs plus opaque rotating refresh tokens.
 * Refresh tokens are stored only as SHA-256 hashes. Presenting a refresh
 * token that was already used revokes its whole family (theft detection).
 */
@Injectable()
export class TokensService {
  constructor(
    private readonly jwt: JwtService,
    @Inject(APP_CONFIG) private readonly config: AppConfig,
    @Inject(KYSELY) private readonly db: Database,
  ) {}

  async issue(userId: string, familyId: string = randomUUID()): Promise<TokenPair> {
    const refreshToken = randomToken();
    const expiresAt = new Date(Date.now() + this.config.refreshTokenTtlDays * 86_400_000);
    await this.db
      .insertInto('refreshTokens')
      .values({ id: randomUUID(), userId, familyId, tokenHash: sha256(refreshToken), expiresAt })
      .execute();
    return {
      accessToken: this.signAccess(userId),
      accessTokenExpiresIn: this.config.accessTokenTtlSeconds,
      refreshToken,
      refreshTokenExpiresAt: expiresAt.toISOString(),
    };
  }

  signAccess(userId: string): string {
    const claims: AccessClaims = { sub: userId, typ: 'access' };
    return this.jwt.sign(claims, {
      secret: this.config.jwtSecret,
      expiresIn: this.config.accessTokenTtlSeconds,
      issuer: this.config.jwtIssuer,
      algorithm: 'HS256',
    });
  }

  verifyAccess(token: string): string {
    try {
      const claims = this.jwt.verify<AccessClaims>(token, {
        secret: this.config.jwtSecret,
        issuer: this.config.jwtIssuer,
        algorithms: ['HS256'],
      });
      if (claims.typ !== 'access' || typeof claims.sub !== 'string') throw new Error('wrong token type');
      return claims.sub;
    } catch {
      throw unauthorized('invalid or expired access token');
    }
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
        await trx
          .updateTable('refreshTokens')
          .set({ revokedAt: new Date() })
          .where('familyId', '=', row.familyId)
          .where('revokedAt', 'is', null)
          .execute();
        return { error: 'reused' as const };
      }
      if (row.expiresAt.getTime() <= Date.now()) return { error: 'expired' as const };
      const user = await trx.selectFrom('users').select(['id']).where('id', '=', row.userId).where('deletedAt', 'is', null).executeTakeFirst();
      if (!user) return { error: 'unknown' as const };
      await trx.updateTable('refreshTokens').set({ usedAt: new Date() }).where('id', '=', row.id).execute();
      return { userId: row.userId, familyId: row.familyId };
    });
    if ('error' in result) throw unauthorized('invalid refresh token');
    return { userId: result.userId, tokens: await this.issue(result.userId, result.familyId) };
  }

  async revoke(refreshToken: string): Promise<void> {
    const row = await this.db
      .selectFrom('refreshTokens')
      .select(['familyId'])
      .where('tokenHash', '=', sha256(refreshToken))
      .executeTakeFirst();
    if (!row) return;
    await this.db
      .updateTable('refreshTokens')
      .set({ revokedAt: new Date() })
      .where('familyId', '=', row.familyId)
      .where('revokedAt', 'is', null)
      .execute();
  }
}
