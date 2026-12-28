import { Inject, Injectable } from '@nestjs/common';
import { Kysely } from 'kysely';
import { Database, jsonb, KYSELY } from '../db/database';
import type { DB } from '../db/types';

export type ActivityType =
  | 'group.created'
  | 'group.updated'
  | 'group.deleted'
  | 'member.added'
  | 'member.joined'
  | 'member.claimed'
  | 'member.removed'
  | 'member.role_changed'
  | 'expense.created'
  | 'expense.updated'
  | 'expense.deleted'
  | 'expense.restored'
  | 'comment.created'
  | 'settlement.created'
  | 'settlement.deleted'
  | 'friend.added';

export interface ActivityRecord {
  groupId?: string | null;
  subjectUserId?: string | null;
  actorId: string;
  type: ActivityType;
  entityId?: string | null;
  summary?: Record<string, unknown>;
}

export interface ActivityView {
  id: number;
  groupId: string | null;
  type: string;
  actorId: string;
  actorName: string;
  entityId: string | null;
  summary: Record<string, unknown>;
  createdAt: string;
}

/** Activity feed (user facing) and audit log (before/after for every change). */
@Injectable()
export class ActivityService {
  constructor(@Inject(KYSELY) private readonly db: Database) {}

  async record(trx: Kysely<DB>, rec: ActivityRecord): Promise<void> {
    await trx
      .insertInto('activity')
      .values({
        groupId: rec.groupId ?? null,
        subjectUserId: rec.subjectUserId ?? null,
        actorId: rec.actorId,
        type: rec.type,
        entityId: rec.entityId ?? null,
        summary: jsonb(rec.summary ?? {}),
      })
      .execute();
  }

  async audit(
    trx: Kysely<DB>,
    actorId: string,
    entityType: string,
    entityId: string,
    action: string,
    before: unknown,
    after: unknown,
  ): Promise<void> {
    await trx
      .insertInto('auditLog')
      .values({ actorId, entityType, entityId, action, before: jsonb(before ?? null), after: jsonb(after ?? null) })
      .execute();
  }

  async auditTrail(entityType: string, entityId: string) {
    return this.db
      .selectFrom('auditLog')
      .selectAll()
      .where('entityType', '=', entityType)
      .where('entityId', '=', entityId)
      .orderBy('id')
      .execute();
  }

  /**
   * Feed for a user: events in groups they are an active member of, plus
   * events addressed to them (friend added). Newest first, cursor = last id seen.
   */
  async feed(userId: string, opts: { groupId?: string; before?: number; limit: number }): Promise<ActivityView[]> {
    let q = this.db
      .selectFrom('activity as a')
      .innerJoin('users as u', 'u.id', 'a.actorId')
      .select([
        'a.id',
        'a.groupId',
        'a.type',
        'a.actorId',
        'u.name as actorName',
        'a.entityId',
        'a.summary',
        'a.createdAt',
      ]);
    if (opts.groupId) {
      q = q.where('a.groupId', '=', opts.groupId);
    } else {
      q = q.where((eb) =>
        eb.or([
          eb(
            'a.groupId',
            'in',
            eb
              .selectFrom('groupMembers as m')
              .innerJoin('groups as g', 'g.id', 'm.groupId')
              .select('m.groupId')
              .where('m.userId', '=', userId)
              .where('m.leftAt', 'is', null)
              .where('g.deletedAt', 'is', null),
          ),
          eb('a.subjectUserId', '=', userId),
        ]),
      );
    }
    if (opts.before !== undefined) q = q.where('a.id', '<', opts.before);
    const rows = await q.orderBy('a.id', 'desc').limit(opts.limit).execute();
    return rows.map((r) => ({
      id: Number(r.id),
      groupId: r.groupId,
      type: r.type,
      actorId: r.actorId,
      actorName: r.actorName,
      entityId: r.entityId,
      summary: r.summary,
      createdAt: r.createdAt.toISOString(),
    }));
  }
}
