import { Inject, Injectable } from '@nestjs/common';
import { Kysely, Selectable } from 'kysely';
import { Database, KYSELY } from '../db/database';
import type { DB, ExpensesTable } from '../db/types';
import { requestHash } from '../common/crypto';
import { badRequest, idempotencyConflict, notFound, unprocessable, versionConflict } from '../common/errors';
import { isUniqueViolation } from '../common/db-errors';
import { ActivityService } from '../activity/activity.service';
import { NotificationsService } from '../notifications/notifications.service';
import { requireMember } from '../groups/group-access';
import { GroupsService } from '../groups/groups.service';
import { assertLeftMembersUntouched, expenseEffect } from '../groups/left-members';
import { computeSplit, PayerInput, SplitError, SplitShare, SplitType, validatePayers } from '../domain/split';
import { formatRupees } from '../domain/upi';
import {
  CommentView,
  CreateCommentDto,
  CreateExpenseDto,
  ExpenseView,
  ListExpensesQuery,
  ShareInputDto,
  UpdateExpenseDto,
} from './expenses.dto';

interface SplitPlan {
  payers: PayerInput[];
  totalPaise: number;
  splitType: SplitType;
  inputs: ShareInputDto[];
}

@Injectable()
export class ExpensesService {
  constructor(
    @Inject(KYSELY) private readonly db: Database,
    private readonly activity: ActivityService,
    private readonly notifications: NotificationsService,
    private readonly groups: GroupsService,
  ) {}

  private static hashOf(groupId: string, dto: CreateExpenseDto): string {
    return requestHash({
      groupId,
      payerMemberId: dto.payerMemberId ?? null,
      payers: dto.payers?.map((p) => ({ memberId: p.memberId, paidPaise: p.paidPaise })) ?? null,
      totalPaise: dto.totalPaise,
      description: dto.description,
      category: dto.category ?? null,
      date: dto.date,
      splitType: dto.splitType,
      shares: dto.shares.map((s) => ({ memberId: s.memberId, value: s.value ?? null })),
    });
  }

  async create(userId: string, groupId: string, dto: CreateExpenseDto): Promise<ExpenseView> {
    const hash = ExpensesService.hashOf(groupId, dto);
    if (await this.checkReplay(dto.id, groupId, userId, hash)) return this.get(userId, groupId, dto.id, true);
    let me: { displayName: string } | undefined;
    try {
      await this.db.transaction().execute(async (trx) => {
        me = await requireMember(trx, groupId, userId, { lockGroup: true });
        const shares = await this.planShares(
          trx,
          groupId,
          {
            payers: ExpensesService.resolvePayers(dto.totalPaise, dto.payerMemberId, dto.payers),
            totalPaise: dto.totalPaise,
            splitType: dto.splitType,
            inputs: dto.shares,
          },
          new Set(),
        );
        const changeSeq = await this.groups.touch(trx, groupId);
        await trx
          .insertInto('expenses')
          .values({
            id: dto.id,
            changeSeq,
            groupId,
            totalPaise: dto.totalPaise,
            description: dto.description.trim(),
            category: dto.category?.trim() ?? null,
            expenseDate: dto.date,
            splitType: dto.splitType,
            requestHash: hash,
            createdBy: userId,
            updatedBy: userId,
          })
          .execute();
        await this.insertShares(trx, dto.id, dto.shares, shares);
        await this.insertPayers(trx, dto.id, ExpensesService.resolvePayers(dto.totalPaise, dto.payerMemberId, dto.payers));
        await this.activity.record(trx, {
          groupId,
          actorId: userId,
          type: 'expense.created',
          entityId: dto.id,
          summary: { description: dto.description.trim(), totalPaise: dto.totalPaise },
        });
        await this.activity.audit(trx, userId, 'expense', dto.id, 'create', null, await this.viewOf(trx, dto.id));
      });
    } catch (err) {
      if (isUniqueViolation(err) && (await this.checkReplay(dto.id, groupId, userId, hash))) {
        return this.get(userId, groupId, dto.id, true);
      }
      throw err;
    }
    await this.notifications.notifyGroup(groupId, userId, {
      title: 'New shared expense',
      body: `${me?.displayName ?? 'Someone'} added ${dto.description.trim()} (₹${formatRupees(dto.totalPaise)})`,
      data: { type: 'expense.created', groupId, expenseId: dto.id },
    });
    return this.get(userId, groupId, dto.id);
  }

  private async checkReplay(id: string, groupId: string, userId: string, hash: string): Promise<boolean> {
    const existing = await this.db
      .selectFrom('expenses')
      .select(['groupId', 'createdBy', 'requestHash'])
      .where('id', '=', id)
      .executeTakeFirst();
    if (!existing) return false;
    if (existing.groupId === groupId && existing.createdBy === userId && existing.requestHash === hash) return true;
    throw idempotencyConflict('expense');
  }

  /**
   * Validates that payer and participants belong to the group (active, or
   * already on this expense) and computes shares with the shared split engine.
   */
  private async planShares(
    trx: Kysely<DB>,
    groupId: string,
    plan: SplitPlan,
    alreadyReferenced: Set<string>,
  ): Promise<SplitShare[]> {
    try {
      validatePayers(plan.totalPaise, plan.payers);
    } catch (err) {
      if (err instanceof SplitError) throw unprocessable(err.code, err.message);
      throw err;
    }
    const ids = [...new Set([...plan.payers.map((p) => p.memberId), ...plan.inputs.map((s) => s.memberId)])];
    const members = await trx
      .selectFrom('groupMembers')
      .select(['id', 'leftAt'])
      .where('groupId', '=', groupId)
      .where('id', 'in', ids)
      .execute();
    const known = new Map(members.map((m) => [m.id, m]));
    for (const id of ids) {
      const m = known.get(id);
      if (!m || (m.leftAt && !alreadyReferenced.has(id))) {
        throw unprocessable('unknown_member', `member ${id} is not an active member of this group`, { memberId: id });
      }
    }
    try {
      return computeSplit(plan.totalPaise, plan.splitType, plan.inputs);
    } catch (err) {
      if (err instanceof SplitError) throw unprocessable(err.code, err.message);
      throw err;
    }
  }

  private async insertShares(
    trx: Kysely<DB>,
    expenseId: string,
    inputs: ShareInputDto[],
    shares: SplitShare[],
  ): Promise<void> {
    await trx
      .insertInto('expenseShares')
      .values(
        shares.map((s, i) => ({
          expenseId,
          memberId: s.memberId,
          position: i,
          inputValue: inputs[i].value ?? null,
          sharePaise: s.sharePaise,
        })),
      )
      .execute();
  }

  /** Exactly one of payerMemberId (pays the whole total) or payers. */
  private static resolvePayers(totalPaise: number, payerMemberId?: string, payers?: { memberId: string; paidPaise: number }[]): PayerInput[] {
    if ((payerMemberId === undefined) === (payers === undefined)) {
      throw unprocessable('bad_payers', 'give either payerMemberId or payers');
    }
    return payers ? payers.map((p) => ({ memberId: p.memberId, paidPaise: p.paidPaise })) : [{ memberId: payerMemberId as string, paidPaise: totalPaise }];
  }

  private async insertPayers(trx: Kysely<DB>, expenseId: string, payers: PayerInput[]): Promise<void> {
    await trx
      .insertInto('expensePayers')
      .values(payers.map((p, position) => ({ expenseId, memberId: p.memberId, position, paidPaise: p.paidPaise })))
      .execute();
  }

  async get(userId: string, groupId: string, expenseId: string, includeDeleted = false): Promise<ExpenseView> {
    await requireMember(this.db, groupId, userId);
    const view = await this.viewOf(this.db, expenseId);
    if (!view || view.groupId !== groupId || (view.deletedAt && !includeDeleted)) throw notFound('expense');
    return view;
  }

  async viewOf(db: Kysely<DB>, expenseId: string): Promise<ExpenseView | undefined> {
    const e = await db.selectFrom('expenses').selectAll().where('id', '=', expenseId).executeTakeFirst();
    if (!e) return undefined;
    const shares = await db
      .selectFrom('expenseShares')
      .select(['memberId', 'inputValue', 'sharePaise'])
      .where('expenseId', '=', expenseId)
      .orderBy('position')
      .execute();
    const payers = await db
      .selectFrom('expensePayers')
      .select(['memberId', 'paidPaise'])
      .where('expenseId', '=', expenseId)
      .orderBy('position')
      .execute();
    return ExpensesService.toView(e, shares, payers);
  }

  private static toView(
    e: {
      id: string;
      groupId: string;
      totalPaise: number;
      description: string;
      category: string | null;
      expenseDate: string;
      splitType: string;
      version: number;
      changeSeq: number;
      createdBy: string;
      createdAt: Date;
      updatedAt: Date;
      deletedAt: Date | null;
    },
    shares: { memberId: string; inputValue: number | null; sharePaise: number }[],
    payers: { memberId: string; paidPaise: number }[],
  ): ExpenseView {
    return {
      id: e.id,
      groupId: e.groupId,
      payerMemberId: payers.length === 1 ? payers[0].memberId : null,
      payers: payers.map((p) => ({ memberId: p.memberId, paidPaise: Number(p.paidPaise) })),
      totalPaise: Number(e.totalPaise),
      description: e.description,
      category: e.category,
      date: e.expenseDate,
      splitType: e.splitType,
      shares: shares.map((s) => ({
        memberId: s.memberId,
        value: s.inputValue === null ? null : Number(s.inputValue),
        sharePaise: Number(s.sharePaise),
      })),
      version: e.version,
      changeSeq: Number(e.changeSeq),
      createdBy: e.createdBy,
      createdAt: e.createdAt.toISOString(),
      updatedAt: e.updatedAt.toISOString(),
      deletedAt: e.deletedAt ? e.deletedAt.toISOString() : null,
    };
  }

  async list(userId: string, groupId: string, q: ListExpensesQuery): Promise<ExpenseView[]> {
    await requireMember(this.db, groupId, userId);
    if (q.changedAfter !== undefined) {
      if (q.offset !== undefined || ('updatedSince' in q && q.updatedSince !== undefined)) {
        throw badRequest('bad_cursor', 'changedAfter is a keyset cursor; it does not combine with offset or updatedSince');
      }
      // Sync: keyset on the commit-ordered change counter, deletes included (review A3).
      const rows = await this.db
        .selectFrom('expenses')
        .selectAll()
        .where('groupId', '=', groupId)
        .where('changeSeq', '>', q.changedAfter)
        .orderBy('changeSeq')
        .limit(q.limit ?? 50)
        .execute();
      return this.viewsOf(rows);
    }
    let query = this.db.selectFrom('expenses').selectAll().where('groupId', '=', groupId);
    if (q.updatedSince) {
      query = query.where('updatedAt', '>', new Date(q.updatedSince));
    } else if (q.includeDeleted !== 'true') {
      query = query.where('deletedAt', 'is', null);
    }
    const rows = await query
      .orderBy('expenseDate', 'desc')
      .orderBy('createdAt', 'desc')
      .orderBy('id')
      .limit(q.limit ?? 50)
      .offset(q.offset ?? 0)
      .execute();
    return this.viewsOf(rows);
  }

  private async viewsOf(rows: Selectable<ExpensesTable>[]): Promise<ExpenseView[]> {
    if (rows.length === 0) return [];
    const shares = await this.db
      .selectFrom('expenseShares')
      .select(['expenseId', 'memberId', 'inputValue', 'sharePaise'])
      .where(
        'expenseId',
        'in',
        rows.map((r) => r.id),
      )
      .orderBy('position')
      .execute();
    const payers = await this.db
      .selectFrom('expensePayers')
      .select(['expenseId', 'memberId', 'paidPaise'])
      .where(
        'expenseId',
        'in',
        rows.map((r) => r.id),
      )
      .orderBy('position')
      .execute();
    return rows.map((r) =>
      ExpensesService.toView(
        r,
        shares.filter((s) => s.expenseId === r.id),
        payers.filter((p) => p.expenseId === r.id),
      ),
    );
  }

  async update(userId: string, groupId: string, expenseId: string, dto: UpdateExpenseDto): Promise<ExpenseView> {
    let me: { displayName: string } | undefined;
    let description = '';
    await this.db.transaction().execute(async (trx) => {
      me = await requireMember(trx, groupId, userId, { lockGroup: true });
      const row = await trx
        .selectFrom('expenses')
        .selectAll()
        .where('id', '=', expenseId)
        .where('groupId', '=', groupId)
        .where('deletedAt', 'is', null)
        .forUpdate()
        .executeTakeFirst();
      if (!row) throw notFound('expense');
      const before = (await this.viewOf(trx, expenseId)) as ExpenseView;
      if (row.version !== dto.version) throw versionConflict('expense', row.version, before);
      if (dto.splitType && dto.splitType !== row.splitType && !dto.shares) {
        throw unprocessable('shares_required', 'changing splitType requires the full shares list');
      }
      const totalPaise = dto.totalPaise ?? Number(row.totalPaise);
      let payers: PayerInput[];
      if (dto.payers !== undefined || dto.payerMemberId !== undefined) {
        payers = ExpensesService.resolvePayers(totalPaise, dto.payerMemberId, dto.payers);
      } else if (before.payers.length === 1) {
        payers = [{ memberId: before.payers[0].memberId, paidPaise: totalPaise }];
      } else if (totalPaise === before.totalPaise) {
        payers = before.payers;
      } else {
        throw unprocessable('payers_required', 'this expense has several payers; send payers with the new total');
      }
      const plan: SplitPlan = {
        payers,
        totalPaise,
        splitType: (dto.splitType ?? row.splitType) as SplitType,
        inputs:
          dto.shares ??
          before.shares.map((s) => ({ memberId: s.memberId, ...(s.value === null ? {} : { value: s.value }) })),
      };
      const referenced = new Set([...before.payers.map((p) => p.memberId), ...before.shares.map((s) => s.memberId)]);
      const shares = await this.planShares(trx, groupId, plan, referenced);
      await assertLeftMembersUntouched(trx, groupId, expenseEffect(before), expenseEffect({ payers: plan.payers, shares }));
      description = dto.description?.trim() ?? row.description;
      const changeSeq = await this.groups.touch(trx, groupId);
      await trx
        .updateTable('expenses')
        .set({
          changeSeq,
          totalPaise: plan.totalPaise,
          splitType: plan.splitType,
          description,
          category: dto.category === undefined ? row.category : (dto.category?.trim() ?? null),
          expenseDate: dto.date ?? row.expenseDate,
          version: row.version + 1,
          updatedBy: userId,
          updatedAt: new Date(),
        })
        .where('id', '=', expenseId)
        .execute();
      await trx.deleteFrom('expenseShares').where('expenseId', '=', expenseId).execute();
      await this.insertShares(trx, expenseId, plan.inputs, shares);
      await trx.deleteFrom('expensePayers').where('expenseId', '=', expenseId).execute();
      await this.insertPayers(trx, expenseId, plan.payers);
      const after = (await this.viewOf(trx, expenseId)) as ExpenseView;
      await this.activity.record(trx, {
        groupId,
        actorId: userId,
        type: 'expense.updated',
        entityId: expenseId,
        summary: { description, totalPaise: after.totalPaise, previousTotalPaise: before.totalPaise },
      });
      await this.activity.audit(trx, userId, 'expense', expenseId, 'update', before, after);
    });
    await this.notifications.notifyGroup(groupId, userId, {
      title: 'Shared expense edited',
      body: `${me?.displayName ?? 'Someone'} edited ${description}`,
      data: { type: 'expense.updated', groupId, expenseId },
    });
    return this.get(userId, groupId, expenseId);
  }

  /** Soft delete; idempotent. The row and its audit trail stay. */
  async remove(userId: string, groupId: string, expenseId: string, version?: number): Promise<void> {
    let deleted = false;
    let description = '';
    let actorName = '';
    await this.db.transaction().execute(async (trx) => {
      const me = await requireMember(trx, groupId, userId, { lockGroup: true });
      actorName = me.displayName;
      const row = await trx
        .selectFrom('expenses')
        .selectAll()
        .where('id', '=', expenseId)
        .where('groupId', '=', groupId)
        .forUpdate()
        .executeTakeFirst();
      if (!row) throw notFound('expense');
      if (row.deletedAt) return;
      if (version !== undefined && version !== row.version) {
        throw versionConflict('expense', row.version, await this.viewOf(trx, expenseId));
      }
      const before = await this.viewOf(trx, expenseId);
      await assertLeftMembersUntouched(trx, groupId, expenseEffect(before), new Map());
      const changeSeq = await this.groups.touch(trx, groupId);
      await trx
        .updateTable('expenses')
        .set({ deletedAt: new Date(), deletedBy: userId, version: row.version + 1, updatedAt: new Date(), updatedBy: userId, changeSeq })
        .where('id', '=', expenseId)
        .execute();
      await this.activity.record(trx, {
        groupId,
        actorId: userId,
        type: 'expense.deleted',
        entityId: expenseId,
        summary: { description: row.description, totalPaise: Number(row.totalPaise) },
      });
      await this.activity.audit(trx, userId, 'expense', expenseId, 'delete', before, null);
      deleted = true;
      description = row.description;
    });
    if (deleted) {
      await this.notifications.notifyGroup(groupId, userId, {
        title: 'Shared expense deleted',
        body: `${actorName} deleted ${description}`,
        data: { type: 'expense.deleted', groupId, expenseId },
      });
    }
  }

  async restore(userId: string, groupId: string, expenseId: string): Promise<ExpenseView> {
    await this.db.transaction().execute(async (trx) => {
      await requireMember(trx, groupId, userId, { lockGroup: true });
      const row = await trx
        .selectFrom('expenses')
        .selectAll()
        .where('id', '=', expenseId)
        .where('groupId', '=', groupId)
        .forUpdate()
        .executeTakeFirst();
      if (!row) throw notFound('expense');
      if (!row.deletedAt) return;
      await assertLeftMembersUntouched(trx, groupId, new Map(), expenseEffect(await this.viewOf(trx, expenseId)));
      const changeSeq = await this.groups.touch(trx, groupId);
      await trx
        .updateTable('expenses')
        .set({ deletedAt: null, deletedBy: null, version: row.version + 1, updatedAt: new Date(), updatedBy: userId, changeSeq })
        .where('id', '=', expenseId)
        .execute();
      await this.activity.record(trx, {
        groupId,
        actorId: userId,
        type: 'expense.restored',
        entityId: expenseId,
        summary: { description: row.description, totalPaise: Number(row.totalPaise) },
      });
      await this.activity.audit(trx, userId, 'expense', expenseId, 'restore', null, await this.viewOf(trx, expenseId));
    });
    return this.get(userId, groupId, expenseId);
  }

  async addComment(userId: string, groupId: string, expenseId: string, dto: CreateCommentDto): Promise<CommentView> {
    const hash = requestHash({ expenseId, body: dto.body });
    const existing = await this.db
      .selectFrom('expenseComments')
      .select(['authorId', 'requestHash'])
      .where('id', '=', dto.id)
      .executeTakeFirst();
    if (existing && (existing.authorId !== userId || existing.requestHash !== hash)) throw idempotencyConflict('comment');
    if (!existing) {
      await this.db.transaction().execute(async (trx) => {
        await requireMember(trx, groupId, userId, { shareGroup: true });
        const e = await trx
          .selectFrom('expenses')
          .select(['id'])
          .where('id', '=', expenseId)
          .where('groupId', '=', groupId)
          .where('deletedAt', 'is', null)
          .executeTakeFirst();
        if (!e) throw notFound('expense');
        await trx
          .insertInto('expenseComments')
          .values({ id: dto.id, expenseId, authorId: userId, body: dto.body.trim(), requestHash: hash })
          .execute();
        await this.activity.record(trx, {
          groupId,
          actorId: userId,
          type: 'comment.created',
          entityId: expenseId,
          summary: { commentId: dto.id },
        });
      });
    }
    const comments = await this.comments(userId, groupId, expenseId);
    return comments.find((c) => c.id === dto.id) as CommentView;
  }

  async comments(userId: string, groupId: string, expenseId: string): Promise<CommentView[]> {
    await this.get(userId, groupId, expenseId, true);
    const rows = await this.db
      .selectFrom('expenseComments as c')
      .innerJoin('users as u', 'u.id', 'c.authorId')
      .select(['c.id', 'c.expenseId', 'c.authorId', 'u.name as authorName', 'c.body', 'c.createdAt'])
      .where('c.expenseId', '=', expenseId)
      .where('c.deletedAt', 'is', null)
      .orderBy('c.createdAt')
      .orderBy('c.id')
      .execute();
    return rows.map((r) => ({ ...r, createdAt: r.createdAt.toISOString() }));
  }
}
