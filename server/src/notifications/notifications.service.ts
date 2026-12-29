import { Inject, Injectable, Logger } from '@nestjs/common';
import { randomUUID } from 'crypto';
import { Kysely } from 'kysely';
import { Database, KYSELY } from '../db/database';
import type { DB } from '../db/types';
import { FCM_SENDER, FcmSender, PushMessage } from './fcm-sender';

@Injectable()
export class NotificationsService {
  private readonly logger = new Logger(NotificationsService.name);

  constructor(
    @Inject(KYSELY) private readonly db: Database,
    @Inject(FCM_SENDER) private readonly sender: FcmSender,
  ) {}

  /**
   * Registers a push token for the caller's session. A token already held by
   * another user moves only once that user's session there has ended (logout
   * deletes it anyway), so knowing someone's FCM token isn't enough to pull
   * their pushes away (review A5). The refusal is silent (204), so the
   * endpoint doesn't confirm that a token exists.
   */
  async registerDevice(
    user: { userId: string; sessionId: string },
    token: string,
    platform: 'android' | 'wear' | 'ios' | 'web',
  ): Promise<void> {
    await this.db.transaction().execute(async (trx) => {
      const existing = await trx
        .selectFrom('deviceTokens')
        .select(['id', 'userId', 'sessionId'])
        .where('token', '=', token)
        .forUpdate()
        .executeTakeFirst();
      if (!existing) {
        await trx
          .insertInto('deviceTokens')
          .values({ id: randomUUID(), userId: user.userId, sessionId: user.sessionId, token, platform })
          .onConflict((oc) => oc.column('token').doNothing())
          .execute();
        return;
      }
      if (existing.userId !== user.userId && (await NotificationsService.holderLive(trx, existing))) return;
      await trx
        .updateTable('deviceTokens')
        .set({ userId: user.userId, sessionId: user.sessionId, platform, lastSeenAt: new Date() })
        .where('id', '=', existing.id)
        .execute();
    });
  }

  /** True while the session that holds a push token can still be used. */
  private static async holderLive(trx: Kysely<DB>, holder: { userId: string; sessionId: string | null }): Promise<boolean> {
    let q = trx
      .selectFrom('refreshTokens')
      .select(['id'])
      .where('userId', '=', holder.userId)
      .where('revokedAt', 'is', null)
      .where('expiresAt', '>', new Date());
    // Rows from before migration 0004 have no session: any live session of the holder counts.
    if (holder.sessionId) q = q.where('familyId', '=', holder.sessionId);
    return (await q.limit(1).executeTakeFirst()) !== undefined;
  }

  async unregisterDevice(userId: string, token: string): Promise<void> {
    await this.db.deleteFrom('deviceTokens').where('userId', '=', userId).where('token', '=', token).execute();
  }

  /** Best effort: never throws. Removes tokens FCM reports as invalid. */
  async notifyUsers(userIds: string[], message: PushMessage): Promise<void> {
    if (userIds.length === 0) return;
    try {
      const devices = await this.db
        .selectFrom('deviceTokens')
        .select(['id', 'token'])
        .where('userId', 'in', userIds)
        .execute();
      for (const d of devices) {
        const outcome = await this.sender.send(d.token, message).catch(() => 'failed' as const);
        if (outcome === 'invalid_token') {
          await this.db.deleteFrom('deviceTokens').where('id', '=', d.id).execute();
        }
      }
    } catch (err) {
      this.logger.warn(`push failed: ${(err as Error).message}`);
    }
  }

  /** Push to every active, claimed member of a group except the actor. */
  async notifyGroup(groupId: string, exceptUserId: string, message: PushMessage): Promise<void> {
    try {
      const rows = await this.db
        .selectFrom('groupMembers')
        .select(['userId'])
        .where('groupId', '=', groupId)
        .where('leftAt', 'is', null)
        .where('userId', 'is not', null)
        .where('userId', '!=', exceptUserId)
        .execute();
      await this.notifyUsers(
        rows.map((r) => r.userId as string),
        message,
      );
    } catch (err) {
      this.logger.warn(`push failed: ${(err as Error).message}`);
    }
  }
}
