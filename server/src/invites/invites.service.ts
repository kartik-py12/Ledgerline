import { Inject, Injectable } from '@nestjs/common';
import { randomUUID } from 'crypto';
import { Kysely } from 'kysely';
import { APP_CONFIG, AppConfig } from '../config/config';
import { Database, KYSELY } from '../db/database';
import type { DB } from '../db/types';
import { randomToken, sha256 } from '../common/crypto';
import { conflict, notFound } from '../common/errors';
import { ActivityService } from '../activity/activity.service';
import { ensureFriendship } from '../friends/friendships';
import { GroupsService } from '../groups/groups.service';
import { requireMember } from '../groups/group-access';
import { CreateInviteDto, InviteAcceptedView, InviteCreatedView, InvitePreviewView } from './invites.dto';

/** True while the invite's creator is an active member of the group. */
async function inviterStillMember(db: Kysely<DB>, groupId: string, userId: string): Promise<boolean> {
  const row = await db
    .selectFrom('groupMembers')
    .select(['id'])
    .where('groupId', '=', groupId)
    .where('userId', '=', userId)
    .where('leftAt', 'is', null)
    .executeTakeFirst();
  return row !== undefined;
}

/**
 * Invite links. The token is random (256 bits), returned once, stored only
 * as a hash. A group invite may point at a placeholder member, which the
 * invitee claims on accept (including right at sign-up).
 */
@Injectable()
export class InvitesService {
  constructor(
    @Inject(KYSELY) private readonly db: Database,
    @Inject(APP_CONFIG) private readonly config: AppConfig,
    private readonly groups: GroupsService,
    private readonly activity: ActivityService,
  ) {}

  async create(userId: string, dto: CreateInviteDto): Promise<InviteCreatedView> {
    if (dto.kind === 'group') {
      await requireMember(this.db, dto.groupId as string, userId);
      if (dto.memberId) {
        const ph = await this.db
          .selectFrom('groupMembers')
          .select(['userId', 'leftAt'])
          .where('id', '=', dto.memberId)
          .where('groupId', '=', dto.groupId as string)
          .executeTakeFirst();
        if (!ph || ph.leftAt) throw notFound('placeholder member');
        if (ph.userId) throw conflict('placeholder_claimed', 'this member already has an account');
      }
    } else if (dto.memberId || dto.groupId) {
      throw conflict('invalid_invite', 'friend invites take no group or member');
    }
    const token = randomToken();
    const maxUses = dto.memberId ? 1 : (dto.maxUses ?? 25);
    const expiresAt = new Date(Date.now() + (dto.ttlHours ?? this.config.inviteTtlHours) * 3_600_000);
    const id = randomUUID();
    await this.db
      .insertInto('invites')
      .values({
        id,
        tokenHash: sha256(token),
        kind: dto.kind,
        groupId: dto.kind === 'group' ? (dto.groupId as string) : null,
        memberId: dto.memberId ?? null,
        createdBy: userId,
        expiresAt,
        maxUses,
      })
      .execute();
    return {
      id,
      token,
      url: `${this.config.inviteBaseUrl}${token}`,
      expiresAt: expiresAt.toISOString(),
      maxUses,
    };
  }

  async revoke(userId: string, inviteId: string): Promise<void> {
    const res = await this.db
      .updateTable('invites')
      .set({ revokedAt: new Date() })
      .where('id', '=', inviteId)
      .where('createdBy', '=', userId)
      .executeTakeFirst();
    if (Number(res.numUpdatedRows) === 0) throw notFound('invite');
  }

  /** What the invite is for, so the app can show "Asha invited you to Goa trip". */
  async preview(token: string): Promise<InvitePreviewView> {
    const inv = await this.db
      .selectFrom('invites as i')
      .innerJoin('users as u', 'u.id', 'i.createdBy')
      .leftJoin('groups as g', 'g.id', 'i.groupId')
      .leftJoin('groupMembers as m', 'm.id', 'i.memberId')
      .select([
        'i.kind',
        'i.expiresAt',
        'i.revokedAt',
        'i.useCount',
        'i.maxUses',
        'u.name as inviterName',
        'g.name as groupName',
        'g.deletedAt as groupDeletedAt',
        'm.displayName as placeholderName',
        'm.userId as placeholderUserId',
        'i.groupId',
        'i.createdBy',
      ])
      .where('i.tokenHash', '=', sha256(token))
      .executeTakeFirst();
    if (!inv) throw notFound('invite');
    const inviterIn = inv.kind !== 'group' || (await inviterStillMember(this.db, inv.groupId as string, inv.createdBy));
    const valid =
      inviterIn &&
      !inv.revokedAt &&
      inv.expiresAt.getTime() > Date.now() &&
      inv.useCount < inv.maxUses &&
      !inv.groupDeletedAt &&
      !inv.placeholderUserId;
    return {
      kind: inv.kind,
      inviterName: inv.inviterName,
      groupName: inv.groupName ?? null,
      placeholderName: inv.placeholderName ?? null,
      expiresAt: inv.expiresAt.toISOString(),
      valid,
    };
  }

  async accept(token: string, userId: string): Promise<InviteAcceptedView> {
    return this.db.transaction().execute((trx) => this.acceptIn(trx, token, userId));
  }

  async acceptIn(trx: Kysely<DB>, token: string, userId: string): Promise<InviteAcceptedView> {
    const inv = await trx
      .selectFrom('invites')
      .selectAll()
      .where('tokenHash', '=', sha256(token))
      .forUpdate()
      .executeTakeFirst();
    if (!inv || inv.revokedAt) throw notFound('invite');
    if (inv.expiresAt.getTime() <= Date.now()) throw conflict('invite_expired', 'this invite has expired');

    if (inv.kind === 'friend') {
      if (inv.createdBy === userId) throw conflict('own_invite', 'you cannot accept your own invite');
      const fresh = await ensureFriendship(trx, inv.createdBy, userId);
      if (fresh) {
        if (inv.useCount >= inv.maxUses) throw conflict('invite_used_up', 'this invite has been used up');
        await trx.updateTable('invites').set({ useCount: inv.useCount + 1 }).where('id', '=', inv.id).execute();
        for (const subject of [inv.createdBy, userId]) {
          await this.activity.record(trx, {
            subjectUserId: subject,
            actorId: userId,
            type: 'friend.added',
            entityId: subject === userId ? inv.createdBy : userId,
          });
        }
      }
      return { kind: 'friend', groupId: null, memberId: null, friendUserId: inv.createdBy, alreadyAccepted: !fresh };
    }

    const groupId = inv.groupId as string;
    // A group link speaks for the member who made it. Once they have left or
    // been removed it opens nothing, so a removed member can't walk back in on
    // a link they kept (review A1). Same 404 as a revoked link.
    if (!(await inviterStillMember(trx, groupId, inv.createdBy))) throw notFound('invite');
    const existing = await trx
      .selectFrom('groupMembers')
      .select(['id'])
      .where('groupId', '=', groupId)
      .where('userId', '=', userId)
      .where('leftAt', 'is', null)
      .executeTakeFirst();
    if (!existing && inv.useCount >= inv.maxUses) throw conflict('invite_used_up', 'this invite has been used up');
    const res = await this.groups.join(trx, groupId, userId, inv.memberId);
    if (!res.alreadyMember) {
      await trx.updateTable('invites').set({ useCount: inv.useCount + 1 }).where('id', '=', inv.id).execute();
    }
    return { kind: 'group', groupId, memberId: res.memberId, friendUserId: null, alreadyAccepted: res.alreadyMember };
  }
}
