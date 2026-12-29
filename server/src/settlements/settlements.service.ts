import { Inject, Injectable } from '@nestjs/common';
import { Kysely, Selectable } from 'kysely';
import { Database, KYSELY } from '../db/database';
import type { DB, SettlementsTable } from '../db/types';
import { requestHash } from '../common/crypto';
import { todayIst } from '../common/dates';
import { badRequest, conflict, idempotencyConflict, notFound, unprocessable, versionConflict } from '../common/errors';
import { isUniqueViolation } from '../common/db-errors';
import { ActivityService } from '../activity/activity.service';
import { NotificationsService } from '../notifications/notifications.service';
import { requireMember } from '../groups/group-access';
import { GroupsService } from '../groups/groups.service';
import { assertLeftMembersUntouched, settlementEffect } from '../groups/left-members';
import { loadGroupLedger, netBalances, pairwise, simplified } from '../groups/ledger';
import { buildUpiLink, formatRupees } from '../domain/upi';
import {
  CreateSettlementDto,
  ListSettlementsQuery,
  SettlementView,
  SettleUpLinkView,
  SettleUpQuery,
  UpdateSettlementDto,
} from './settlements.dto';

type SettlementRow = Selectable<SettlementsTable>;

/**
 * Records of money that changed hands outside the app (UPI, cash). The
 * server never moves money and never stores UTRs: a settlement is only
 * "from, to, amount, method, note".
 */
@Injectable()
export class SettlementsService {
  constructor(
    @Inject(KYSELY) private readonly db: Database,
    private readonly activity: ActivityService,
    private readonly notifications: NotificationsService,
    private readonly groups: GroupsService,
  ) {}

  static toView(s: SettlementRow): SettlementView {
    return {
      id: s.id,
      groupId: s.groupId,
      fromMemberId: s.fromMemberId,
      toMemberId: s.toMemberId,
      amountPaise: Number(s.amountPaise),
      method: s.method,
      note: s.note,
      date: s.settledOn,
      version: s.version,
      changeSeq: Number(s.changeSeq),
      createdBy: s.createdBy,
      createdAt: s.createdAt.toISOString(),
      updatedAt: s.updatedAt.toISOString(),
      deletedAt: s.deletedAt ? s.deletedAt.toISOString() : null,
    };
  }

  async create(userId: string, groupId: string, dto: CreateSettlementDto): Promise<SettlementView> {
    const date = dto.date ?? todayIst();
    // The date default is not part of the hash, so a retry on the next day still replays.
    const hash = requestHash({
      groupId,
      fromMemberId: dto.fromMemberId,
      toMemberId: dto.toMemberId,
      amountPaise: dto.amountPaise,
      method: dto.method,
      note: dto.note ?? null,
      date: dto.date ?? null,
    });
    if (dto.fromMemberId === dto.toMemberId) {
      throw unprocessable('same_member', 'a settlement needs two different members');
    }
    if (await this.checkReplay(dto.id, groupId, userId, hash)) return this.get(userId, groupId, dto.id, true);
    let names: { from: string; to: string; toUserId: string | null; fromUserId: string | null } | undefined;
    try {
      await this.db.transaction().execute(async (trx) => {
        await requireMember(trx, groupId, userId, { lockGroup: true });
        const members = await trx
          .selectFrom('groupMembers')
          .select(['id', 'displayName', 'userId', 'leftAt'])
          .where('groupId', '=', groupId)
          .where('id', 'in', [dto.fromMemberId, dto.toMemberId])
          .execute();
        const byId = new Map(members.map((m) => [m.id, m]));
        for (const id of [dto.fromMemberId, dto.toMemberId]) {
          const m = byId.get(id);
          if (!m || m.leftAt) {
            throw unprocessable('unknown_member', `member ${id} is not an active member of this group`, { memberId: id });
          }
        }
        const from = byId.get(dto.fromMemberId)!;
        const to = byId.get(dto.toMemberId)!;
        names = { from: from.displayName, to: to.displayName, toUserId: to.userId, fromUserId: from.userId };
        const changeSeq = await this.groups.touch(trx, groupId);
        const row = await trx
          .insertInto('settlements')
          .values({
            id: dto.id,
            changeSeq,
            groupId,
            fromMemberId: dto.fromMemberId,
            toMemberId: dto.toMemberId,
            amountPaise: dto.amountPaise,
            method: dto.method,
            note: dto.note?.trim() ?? null,
            settledOn: date,
            requestHash: hash,
            createdBy: userId,
          })
          .returningAll()
          .executeTakeFirstOrThrow();
        await this.activity.record(trx, {
          groupId,
          actorId: userId,
          type: 'settlement.created',
          entityId: dto.id,
          summary: { from: from.displayName, to: to.displayName, amountPaise: dto.amountPaise, method: dto.method },
        });
        await this.activity.audit(trx, userId, 'settlement', dto.id, 'create', null, SettlementsService.toView(row));
      });
    } catch (err) {
      if (isUniqueViolation(err) && (await this.checkReplay(dto.id, groupId, userId, hash))) {
        return this.get(userId, groupId, dto.id, true);
      }
      throw err;
    }
    if (names) {
      const recipients = [names.toUserId, names.fromUserId].filter((u): u is string => !!u && u !== userId);
      await this.notifications.notifyUsers(recipients, {
        title: 'Payment recorded',
        body: `${names.from} paid ${names.to} ₹${formatRupees(dto.amountPaise)}`,
        data: { type: 'settlement.created', groupId, settlementId: dto.id },
      });
    }
    return this.get(userId, groupId, dto.id);
  }

  private async checkReplay(id: string, groupId: string, userId: string, hash: string): Promise<boolean> {
    const existing = await this.db
      .selectFrom('settlements')
      .select(['groupId', 'createdBy', 'requestHash'])
      .where('id', '=', id)
      .executeTakeFirst();
    if (!existing) return false;
    if (existing.groupId === groupId && existing.createdBy === userId && existing.requestHash === hash) return true;
    throw idempotencyConflict('settlement');
  }

  async get(userId: string, groupId: string, id: string, includeDeleted = false): Promise<SettlementView> {
    await requireMember(this.db, groupId, userId);
    const row = await this.db
      .selectFrom('settlements')
      .selectAll()
      .where('id', '=', id)
      .where('groupId', '=', groupId)
      .executeTakeFirst();
    if (!row || (row.deletedAt && !includeDeleted)) throw notFound('settlement');
    return SettlementsService.toView(row);
  }

  async list(userId: string, groupId: string, q: ListSettlementsQuery): Promise<SettlementView[]> {
    await requireMember(this.db, groupId, userId);
    if (q.changedAfter !== undefined) {
      if (q.offset !== undefined || ('updatedSince' in q && q.updatedSince !== undefined)) {
        throw badRequest('bad_cursor', 'changedAfter is a keyset cursor; it does not combine with offset or updatedSince');
      }
      // Sync: keyset on the commit-ordered change counter, deletes included (review A3).
      const rows = await this.db
        .selectFrom('settlements')
        .selectAll()
        .where('groupId', '=', groupId)
        .where('changeSeq', '>', q.changedAfter)
        .orderBy('changeSeq')
        .limit(q.limit ?? 50)
        .execute();
      return rows.map(SettlementsService.toView);
    }
    let query = this.db.selectFrom('settlements').selectAll().where('groupId', '=', groupId);
    if (q.includeDeleted !== 'true') query = query.where('deletedAt', 'is', null);
    const rows = await query
      .orderBy('settledOn', 'desc')
      .orderBy('createdAt', 'desc')
      .orderBy('id')
      .limit(q.limit ?? 50)
      .offset(q.offset ?? 0)
      .execute();
    return rows.map(SettlementsService.toView);
  }

  async update(userId: string, groupId: string, id: string, dto: UpdateSettlementDto): Promise<SettlementView> {
    await this.db.transaction().execute(async (trx) => {
      await requireMember(trx, groupId, userId, { lockGroup: true });
      const row = await this.lockLive(trx, groupId, id);
      const before = SettlementsService.toView(row);
      if (row.version !== dto.version) throw versionConflict('settlement', row.version, before);
      await assertLeftMembersUntouched(
        trx,
        groupId,
        settlementEffect(before),
        settlementEffect({ ...before, amountPaise: dto.amountPaise ?? before.amountPaise }),
      );
      const changeSeq = await this.groups.touch(trx, groupId);
      const after = await trx
        .updateTable('settlements')
        .set({
          changeSeq,
          amountPaise: dto.amountPaise ?? row.amountPaise,
          method: dto.method ?? row.method,
          note: dto.note === undefined ? row.note : (dto.note?.trim() ?? null),
          settledOn: dto.date ?? row.settledOn,
          version: row.version + 1,
          updatedAt: new Date(),
        })
        .where('id', '=', id)
        .returningAll()
        .executeTakeFirstOrThrow();
      await this.activity.record(trx, {
        groupId,
        actorId: userId,
        type: 'settlement.updated',
        entityId: id,
        summary: { amountPaise: Number(after.amountPaise), previousAmountPaise: before.amountPaise },
      });
      await this.activity.audit(trx, userId, 'settlement', id, 'update', before, SettlementsService.toView(after));
    });
    return this.get(userId, groupId, id);
  }

  /** Soft delete; idempotent. */
  async remove(userId: string, groupId: string, id: string, version?: number): Promise<void> {
    await this.db.transaction().execute(async (trx) => {
      await requireMember(trx, groupId, userId, { lockGroup: true });
      const row = await trx
        .selectFrom('settlements')
        .selectAll()
        .where('id', '=', id)
        .where('groupId', '=', groupId)
        .forUpdate()
        .executeTakeFirst();
      if (!row) throw notFound('settlement');
      if (row.deletedAt) return;
      const before = SettlementsService.toView(row);
      if (version !== undefined && version !== row.version) throw versionConflict('settlement', row.version, before);
      await assertLeftMembersUntouched(trx, groupId, settlementEffect(before), new Map());
      const changeSeq = await this.groups.touch(trx, groupId);
      await trx
        .updateTable('settlements')
        .set({ deletedAt: new Date(), deletedBy: userId, version: row.version + 1, updatedAt: new Date(), changeSeq })
        .where('id', '=', id)
        .execute();
      await this.activity.record(trx, {
        groupId,
        actorId: userId,
        type: 'settlement.deleted',
        entityId: id,
        summary: { amountPaise: before.amountPaise },
      });
      await this.activity.audit(trx, userId, 'settlement', id, 'delete', before, null);
    });
  }

  private async lockLive(trx: Kysely<DB>, groupId: string, id: string): Promise<SettlementRow> {
    const row = await trx
      .selectFrom('settlements')
      .selectAll()
      .where('id', '=', id)
      .where('groupId', '=', groupId)
      .where('deletedAt', 'is', null)
      .forUpdate()
      .executeTakeFirst();
    if (!row) throw notFound('settlement');
    return row;
  }

  /**
   * A upi://pay link for the caller (payer) to pay another member from their
   * own UPI app. Needs the payee to have chosen to show a UPI ID.
   */
  async settleUpLink(userId: string, groupId: string, q: SettleUpQuery): Promise<SettleUpLinkView> {
    const me = await requireMember(this.db, groupId, userId);
    if (q.toMemberId === me.id) throw unprocessable('same_member', 'you cannot pay yourself');
    const payee = await this.db
      .selectFrom('groupMembers as m')
      .leftJoin('users as u', 'u.id', 'm.userId')
      .select(['m.id', 'm.displayName', 'm.leftAt', 'u.upiVpa', 'u.upiVisible', 'u.deletedAt'])
      .where('m.id', '=', q.toMemberId)
      .where('m.groupId', '=', groupId)
      .executeTakeFirst();
    if (!payee) throw notFound('member');
    if (!payee.upiVpa || !payee.upiVisible || payee.deletedAt) {
      throw conflict('payee_has_no_upi', `${payee.displayName} has not shared a UPI ID; settle in cash or ask them to add one`);
    }
    let amount = q.amountPaise;
    if (amount === undefined) {
      const g = await this.db.selectFrom('groups').select(['simplifyDebts']).where('id', '=', groupId).executeTakeFirstOrThrow();
      const ledger = await loadGroupLedger(this.db, groupId);
      const transfers = g.simplifyDebts ? simplified(ledger) : pairwise(ledger);
      amount = transfers.find((t) => t.fromMemberId === me.id && t.toMemberId === payee.id)?.amountPaise;
      if (!amount) {
        const myNet = netBalances(ledger).find((b) => b.memberId === me.id)?.netPaise ?? 0;
        throw unprocessable('nothing_owed', `you don't owe ${payee.displayName} anything right now`, { myNetPaise: myNet });
      }
    }
    const group = await this.db.selectFrom('groups').select(['name']).where('id', '=', groupId).executeTakeFirstOrThrow();
    const note = q.note ?? `Ledgerline: ${group.name}`;
    return {
      upiUrl: buildUpiLink({ vpa: payee.upiVpa, payeeName: payee.displayName, amountPaise: amount, note }),
      fromMemberId: me.id,
      toMemberId: payee.id,
      payeeName: payee.displayName,
      amountPaise: amount,
      note: note.slice(0, 50),
      instructions:
        'Open this link in your own UPI app and confirm the payment there. Ledgerline never moves money. Afterwards, record it as a settlement.',
    };
  }
}
