import { Inject, Injectable } from '@nestjs/common';
import { randomUUID } from 'crypto';
import { Kysely } from 'kysely';
import { Database, KYSELY } from '../db/database';
import type { DB } from '../db/types';
import { requestHash } from '../common/crypto';
import { conflict, forbidden, idempotencyConflict, notFound, versionConflict } from '../common/errors';
import { isUniqueViolation } from '../common/db-errors';
import { ActivityService } from '../activity/activity.service';
import { ensureFriendship } from '../friends/friendships';
import { MemberRow, requireMember, requireRole } from './group-access';
import {
  AddMemberDto,
  BalancesView,
  CreateGroupDto,
  GroupSummaryView,
  GroupView,
  MemberView,
  UpdateGroupDto,
  UpdateMemberDto,
} from './groups.dto';
import { GroupLedger, loadGroupLedger, loadGroupLedgers, netBalances, pairwise, simplified } from './ledger';

@Injectable()
export class GroupsService {
  constructor(
    @Inject(KYSELY) private readonly db: Database,
    private readonly activity: ActivityService,
  ) {}

  async create(userId: string, dto: CreateGroupDto): Promise<GroupView> {
    const hash = requestHash({ name: dto.name, simplifyDebts: dto.simplifyDebts ?? true });
    const replay = await this.checkReplay(dto.id, userId, hash);
    if (replay) return this.get(userId, dto.id);
    try {
      await this.db.transaction().execute(async (trx) => {
        const user = await trx.selectFrom('users').select(['name']).where('id', '=', userId).executeTakeFirstOrThrow();
        await trx
          .insertInto('groups')
          .values({
            id: dto.id,
            name: dto.name.trim(),
            simplifyDebts: dto.simplifyDebts ?? true,
            requestHash: hash,
            createdBy: userId,
          })
          .execute();
        await trx
          .insertInto('groupMembers')
          .values({
            id: randomUUID(),
            groupId: dto.id,
            userId,
            displayName: user.name,
            role: 'owner',
            position: 0,
            createdBy: userId,
            claimedAt: new Date(),
          })
          .execute();
        await this.activity.record(trx, {
          groupId: dto.id,
          actorId: userId,
          type: 'group.created',
          entityId: dto.id,
          summary: { name: dto.name.trim() },
        });
        await this.activity.audit(trx, userId, 'group', dto.id, 'create', null, { name: dto.name.trim() });
      });
    } catch (err) {
      if (isUniqueViolation(err) && (await this.checkReplay(dto.id, userId, hash))) return this.get(userId, dto.id);
      throw err;
    }
    return this.get(userId, dto.id);
  }

  private async checkReplay(id: string, userId: string, hash: string): Promise<boolean> {
    const existing = await this.db
      .selectFrom('groups')
      .select(['createdBy', 'requestHash'])
      .where('id', '=', id)
      .executeTakeFirst();
    if (!existing) return false;
    if (existing.createdBy === userId && existing.requestHash === hash) return true;
    throw idempotencyConflict('group');
  }

  async list(userId: string): Promise<GroupSummaryView[]> {
    const rows = await this.db
      .selectFrom('groupMembers as m')
      .innerJoin('groups as g', 'g.id', 'm.groupId')
      .select([
        'g.id',
        'g.name',
        'g.currency',
        'g.simplifyDebts',
        'g.version',
        'g.updatedAt',
        'm.id as myMemberId',
      ])
      .where('m.userId', '=', userId)
      .where('m.leftAt', 'is', null)
      .where('g.deletedAt', 'is', null)
      .orderBy('g.updatedAt', 'desc')
      .execute();
    if (rows.length === 0) return [];
    // Fixed query count however many groups (review A5).
    const groupIds = rows.map((r) => r.id);
    const ledgers = await loadGroupLedgers(this.db, groupIds);
    const counts = await this.db
      .selectFrom('groupMembers')
      .select((eb) => ['groupId', eb.fn.countAll<number>().as('n')])
      .where('groupId', 'in', groupIds)
      .where('leftAt', 'is', null)
      .groupBy('groupId')
      .execute();
    const countOf = new Map(counts.map((c) => [c.groupId, Number(c.n)]));
    const out: GroupSummaryView[] = [];
    for (const r of rows) {
      const ledger = ledgers.get(r.id) as GroupLedger;
      const net = netBalances(ledger).find((b) => b.memberId === r.myMemberId)?.netPaise ?? 0;
      out.push({
        id: r.id,
        name: r.name,
        currency: r.currency,
        simplifyDebts: r.simplifyDebts,
        version: r.version,
        memberCount: countOf.get(r.id) ?? 0,
        myMemberId: r.myMemberId,
        myNetPaise: net,
        updatedAt: r.updatedAt.toISOString(),
      });
    }
    return out;
  }

  async get(userId: string, groupId: string, db: Kysely<DB> = this.db): Promise<GroupView> {
    const me = await requireMember(db, groupId, userId);
    const g = await db.selectFrom('groups').selectAll().where('id', '=', groupId).executeTakeFirstOrThrow();
    return {
      id: g.id,
      name: g.name,
      currency: g.currency,
      simplifyDebts: g.simplifyDebts,
      version: g.version,
      createdAt: g.createdAt.toISOString(),
      updatedAt: g.updatedAt.toISOString(),
      myMemberId: me.id,
      myRole: me.role,
      members: await this.members(db, groupId),
    };
  }

  async members(db: Kysely<DB>, groupId: string): Promise<MemberView[]> {
    const rows = await db
      .selectFrom('groupMembers as m')
      .leftJoin('users as u', 'u.id', 'm.userId')
      .select([
        'm.id',
        'm.userId',
        'm.displayName',
        'm.role',
        'm.position',
        'm.leftAt',
        'u.avatarUrl',
        'u.upiVpa',
        'u.upiVisible',
      ])
      .where('m.groupId', '=', groupId)
      .orderBy('m.position')
      .execute();
    return rows.map((r) => ({
      id: r.id,
      userId: r.userId,
      displayName: r.displayName,
      avatarUrl: r.avatarUrl ?? null,
      role: r.role,
      placeholder: r.userId === null,
      active: r.leftAt === null,
      upiAvailable: Boolean(r.upiVisible && r.upiVpa),
      position: r.position,
    }));
  }

  async update(userId: string, groupId: string, dto: UpdateGroupDto): Promise<GroupView> {
    await this.db.transaction().execute(async (trx) => {
      const me = await requireMember(trx, groupId, userId, { lockGroup: true });
      requireRole(me, 'admin');
      const before = await trx.selectFrom('groups').selectAll().where('id', '=', groupId).executeTakeFirstOrThrow();
      if (before.version !== dto.version) throw versionConflict('group', before.version);
      const patch = {
        name: dto.name?.trim() ?? before.name,
        simplifyDebts: dto.simplifyDebts ?? before.simplifyDebts,
      };
      await trx
        .updateTable('groups')
        .set({ ...patch, version: before.version + 1, updatedAt: new Date() })
        .where('id', '=', groupId)
        .execute();
      await this.activity.record(trx, { groupId, actorId: userId, type: 'group.updated', entityId: groupId, summary: patch });
      await this.activity.audit(
        trx,
        userId,
        'group',
        groupId,
        'update',
        { name: before.name, simplifyDebts: before.simplifyDebts },
        patch,
      );
    });
    return this.get(userId, groupId);
  }

  async remove(userId: string, groupId: string): Promise<void> {
    await this.db.transaction().execute(async (trx) => {
      const me = await requireMember(trx, groupId, userId, { lockGroup: true });
      requireRole(me, 'owner');
      await trx
        .updateTable('groups')
        .set({ deletedAt: new Date(), deletedBy: userId, updatedAt: new Date() })
        .where('id', '=', groupId)
        .execute();
      await this.activity.record(trx, { groupId, actorId: userId, type: 'group.deleted', entityId: groupId });
      await this.activity.audit(trx, userId, 'group', groupId, 'delete', null, null);
    });
  }

  private async nextPosition(trx: Kysely<DB>, groupId: string): Promise<number> {
    const r = await trx
      .selectFrom('groupMembers')
      .select((eb) => eb.fn.max('position').as('p'))
      .where('groupId', '=', groupId)
      .executeTakeFirst();
    return r?.p === null || r?.p === undefined ? 0 : Number(r.p) + 1;
  }

  async addPlaceholder(userId: string, groupId: string, dto: AddMemberDto): Promise<MemberView> {
    const existing = await this.db.selectFrom('groupMembers').selectAll().where('id', '=', dto.id).executeTakeFirst();
    if (existing) {
      if (existing.groupId === groupId && existing.createdBy === userId && existing.displayName === dto.displayName.trim()) {
        await requireMember(this.db, groupId, userId);
        return (await this.members(this.db, groupId)).find((m) => m.id === dto.id) as MemberView;
      }
      throw idempotencyConflict('member');
    }
    await this.db.transaction().execute(async (trx) => {
      await requireMember(trx, groupId, userId, { lockGroup: true });
      const position = await this.nextPosition(trx, groupId);
      await trx
        .insertInto('groupMembers')
        .values({
          id: dto.id,
          groupId,
          userId: null,
          displayName: dto.displayName.trim(),
          role: 'member',
          position,
          createdBy: userId,
        })
        .execute();
      await this.touch(trx, groupId);
      await this.activity.record(trx, {
        groupId,
        actorId: userId,
        type: 'member.added',
        entityId: dto.id,
        summary: { displayName: dto.displayName.trim() },
      });
      await this.activity.audit(trx, userId, 'member', dto.id, 'create', null, { displayName: dto.displayName.trim() });
    });
    return (await this.members(this.db, groupId)).find((m) => m.id === dto.id) as MemberView;
  }

  async updateRole(userId: string, groupId: string, memberId: string, dto: UpdateMemberDto): Promise<MemberView> {
    await this.db.transaction().execute(async (trx) => {
      const me = await requireMember(trx, groupId, userId, { lockGroup: true });
      requireRole(me, 'owner');
      const target = await this.activeMember(trx, groupId, memberId);
      if (target.role === 'owner') throw forbidden('the owner role cannot be changed');
      if (!target.userId) throw conflict('placeholder_member', 'a placeholder cannot hold a role; invite them first');
      await trx.updateTable('groupMembers').set({ role: dto.role }).where('id', '=', memberId).execute();
      await this.activity.record(trx, {
        groupId,
        actorId: userId,
        type: 'member.role_changed',
        entityId: memberId,
        summary: { role: dto.role },
      });
      await this.activity.audit(trx, userId, 'member', memberId, 'role', { role: target.role }, { role: dto.role });
    });
    return (await this.members(this.db, groupId)).find((m) => m.id === memberId) as MemberView;
  }

  /** Removes a member (admins) or leaves (self). Their net balance must be zero. */
  async removeMember(userId: string, groupId: string, memberId: string): Promise<void> {
    await this.db.transaction().execute(async (trx) => {
      const me = await requireMember(trx, groupId, userId, { lockGroup: true });
      const target = await this.activeMember(trx, groupId, memberId);
      if (target.id !== me.id) requireRole(me, 'admin');
      if (target.role === 'owner') throw forbidden('the owner cannot leave or be removed');
      if (target.role === 'admin' && me.role !== 'owner' && target.id !== me.id) {
        throw forbidden('only the owner can remove an admin');
      }
      const ledger = await loadGroupLedger(trx, groupId);
      const net = netBalances(ledger).find((b) => b.memberId === memberId)?.netPaise ?? 0;
      if (net !== 0) {
        throw conflict('balance_not_settled', 'settle this member\'s balance before removing them', { netPaise: net });
      }
      await trx.updateTable('groupMembers').set({ leftAt: new Date() }).where('id', '=', memberId).execute();
      if (target.userId) {
        // Their group links stop working with them (review A1).
        await trx
          .updateTable('invites')
          .set({ revokedAt: new Date() })
          .where('groupId', '=', groupId)
          .where('createdBy', '=', target.userId)
          .where('revokedAt', 'is', null)
          .execute();
      }
      await this.touch(trx, groupId);
      await this.activity.record(trx, {
        groupId,
        actorId: userId,
        type: 'member.removed',
        entityId: memberId,
        summary: { displayName: target.displayName, self: target.id === me.id },
      });
      await this.activity.audit(trx, userId, 'member', memberId, 'remove', { displayName: target.displayName }, null);
    });
  }

  async activeMember(db: Kysely<DB>, groupId: string, memberId: string): Promise<MemberRow> {
    const m = await db
      .selectFrom('groupMembers')
      .selectAll()
      .where('id', '=', memberId)
      .where('groupId', '=', groupId)
      .where('leftAt', 'is', null)
      .executeTakeFirst();
    if (!m) throw notFound('member');
    return m;
  }

  /**
   * Adds a signed-in user to a group (new member row) or lets them claim a
   * placeholder. Befriends every other claimed member. Runs in the caller's
   * transaction (invite acceptance).
   */
  async join(
    trx: Kysely<DB>,
    groupId: string,
    userId: string,
    placeholderId: string | null,
  ): Promise<{ memberId: string; alreadyMember: boolean }> {
    const group = await trx
      .selectFrom('groups')
      .select(['id'])
      .where('id', '=', groupId)
      .where('deletedAt', 'is', null)
      .forUpdate()
      .executeTakeFirst();
    if (!group) throw notFound('group');
    const current = await trx
      .selectFrom('groupMembers')
      .selectAll()
      .where('groupId', '=', groupId)
      .where('userId', '=', userId)
      .where('leftAt', 'is', null)
      .executeTakeFirst();
    const user = await trx.selectFrom('users').select(['name']).where('id', '=', userId).executeTakeFirstOrThrow();
    let memberId: string;
    if (placeholderId) {
      const ph = await trx
        .selectFrom('groupMembers')
        .selectAll()
        .where('id', '=', placeholderId)
        .where('groupId', '=', groupId)
        .executeTakeFirst();
      if (!ph || ph.leftAt) throw notFound('placeholder member');
      if (ph.userId === userId) return { memberId: ph.id, alreadyMember: true };
      if (ph.userId) throw conflict('placeholder_claimed', 'this spot was already claimed');
      if (current) throw conflict('already_member', 'you are already a member of this group');
      await trx
        .updateTable('groupMembers')
        .set({ userId, claimedAt: new Date(), displayName: user.name })
        .where('id', '=', ph.id)
        .execute();
      memberId = ph.id;
      await this.activity.record(trx, {
        groupId,
        actorId: userId,
        type: 'member.claimed',
        entityId: ph.id,
        summary: { placeholderName: ph.displayName, displayName: user.name },
      });
      await this.activity.audit(trx, userId, 'member', ph.id, 'claim', { userId: null }, { userId });
    } else {
      if (current) return { memberId: current.id, alreadyMember: true };
      memberId = randomUUID();
      await trx
        .insertInto('groupMembers')
        .values({
          id: memberId,
          groupId,
          userId,
          displayName: user.name,
          role: 'member',
          position: await this.nextPosition(trx, groupId),
          createdBy: userId,
          claimedAt: new Date(),
        })
        .execute();
      await this.activity.record(trx, {
        groupId,
        actorId: userId,
        type: 'member.joined',
        entityId: memberId,
        summary: { displayName: user.name },
      });
      await this.activity.audit(trx, userId, 'member', memberId, 'join', null, { userId });
    }
    const others = await trx
      .selectFrom('groupMembers')
      .select(['userId'])
      .where('groupId', '=', groupId)
      .where('leftAt', 'is', null)
      .where('userId', 'is not', null)
      .execute();
    for (const o of others) await ensureFriendship(trx, userId, o.userId as string);
    await this.touch(trx, groupId);
    return { memberId, alreadyMember: false };
  }

  async balances(userId: string, groupId: string): Promise<BalancesView> {
    await requireMember(this.db, groupId, userId);
    const g = await this.db.selectFrom('groups').select(['simplifyDebts']).where('id', '=', groupId).executeTakeFirstOrThrow();
    const ledger = await loadGroupLedger(this.db, groupId);
    const raw = pairwise(ledger);
    return {
      groupId,
      simplified: g.simplifyDebts,
      members: netBalances(ledger).map((b) => ({
        memberId: b.memberId,
        displayName: ledger.memberNames.get(b.memberId) ?? '',
        netPaise: b.netPaise,
      })),
      transfers: g.simplifyDebts ? simplified(ledger) : raw,
      pairwise: raw,
    };
  }

  /**
   * Bumps updated_at (group lists sort by recent activity) and the group's
   * change counter, returning the new counter value. Callers that write an
   * expense or settlement stamp it with that value (sync cursor, review A3).
   * The UPDATE holds the group row lock to commit, so values are handed out
   * in commit order per group.
   */
  async touch(trx: Kysely<DB>, groupId: string): Promise<number> {
    const row = await trx
      .updateTable('groups')
      .set((eb) => ({ updatedAt: new Date(), changeSeq: eb('changeSeq', '+', 1) }))
      .where('id', '=', groupId)
      .returning(['changeSeq'])
      .executeTakeFirstOrThrow();
    return Number(row.changeSeq);
  }
}
