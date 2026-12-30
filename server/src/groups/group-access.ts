import { Kysely } from 'kysely';
import type { DB, GroupMembersTable, RoleDb } from '../db/types';
import { forbidden, notFound } from '../common/errors';
import type { Selectable } from 'kysely';

export type MemberRow = Selectable<GroupMembersTable>;

/**
 * Loads the caller's active membership in a live group. Non-members get
 * 404 (not 403) so group ids don't leak.
 */
export async function requireMember(
  db: Kysely<DB>,
  groupId: string,
  userId: string,
  opts: { lockGroup?: boolean; shareGroup?: boolean } = {},
): Promise<MemberRow> {
  let gq = db.selectFrom('groups').select(['id']).where('id', '=', groupId).where('deletedAt', 'is', null);
  // lockGroup (FOR UPDATE): membership/structure changes and every money write. Money writes
  // bump the group's change counter (GroupsService.touch), so they must hold the row lock
  // exclusively: two writers holding FOR SHARE and then both updating the row deadlock, and
  // the exclusive lock is what hands out change_seq values in commit order (review A3).
  // shareGroup (FOR SHARE): writes that don't touch the group row (comments).
  if (opts.lockGroup) gq = gq.forUpdate();
  else if (opts.shareGroup) gq = gq.forShare();
  const group = await gq.executeTakeFirst();
  if (!group) throw notFound('group');
  const member = await db
    .selectFrom('groupMembers')
    .selectAll()
    .where('groupId', '=', groupId)
    .where('userId', '=', userId)
    .where('leftAt', 'is', null)
    .executeTakeFirst();
  if (!member) throw notFound('group');
  return member;
}

const RANK: Record<RoleDb, number> = { member: 0, admin: 1, owner: 2 };

export function requireRole(member: MemberRow, role: RoleDb): void {
  if (RANK[member.role] < RANK[role]) throw forbidden(`requires ${role} role in this group`);
}

export function isAtLeast(member: MemberRow, role: RoleDb): boolean {
  return RANK[member.role] >= RANK[role];
}
