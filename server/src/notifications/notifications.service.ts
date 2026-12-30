import { Inject, Injectable, Logger } from '@nestjs/common';
import { randomUUID } from 'crypto';
import { Database, KYSELY } from '../db/database';
import { FCM_SENDER, FcmSender, PushMessage } from './fcm-sender';

@Injectable()
export class NotificationsService {
  private readonly logger = new Logger(NotificationsService.name);

  constructor(
    @Inject(KYSELY) private readonly db: Database,
    @Inject(FCM_SENDER) private readonly sender: FcmSender,
  ) {}

  async registerDevice(userId: string, token: string, platform: 'android' | 'wear' | 'ios' | 'web'): Promise<void> {
    await this.db
      .insertInto('deviceTokens')
      .values({ id: randomUUID(), userId, token, platform })
      .onConflict((oc) => oc.column('token').doUpdateSet({ userId, platform, lastSeenAt: new Date() }))
      .execute();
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
