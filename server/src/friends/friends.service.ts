import { ApiProperty } from '@nestjs/swagger';
import { Inject, Injectable } from '@nestjs/common';
import { Database, KYSELY } from '../db/database';
import { notFound } from '../common/errors';
import { GroupLedger, loadGroupLedgers, pairwise } from '../groups/ledger';

export class FriendGroupBalanceView {
  @ApiProperty() groupId: string;
  @ApiProperty() groupName: string;
  @ApiProperty({ description: 'Positive: they owe you. Negative: you owe them (raw pairwise, before simplification).' })
  netPaise: number;
}

export class FriendView {
  @ApiProperty() userId: string;
  @ApiProperty() name: string;
  @ApiProperty({ nullable: true, type: String }) avatarUrl: string | null;
  @ApiProperty({ description: 'Has a visible UPI ID.' }) upiAvailable: boolean;
  @ApiProperty({ description: 'Sum over shared groups. Positive: they owe you.' }) netPaise: number;
  @ApiProperty({ type: [FriendGroupBalanceView] }) groups: FriendGroupBalanceView[];
  @ApiProperty() since: string;
}

@Injectable()
export class FriendsService {
  constructor(@Inject(KYSELY) private readonly db: Database) {}

  async list(userId: string): Promise<FriendView[]> {
    const rows = await this.db
      .selectFrom('friendships as f')
      .innerJoin('users as u', (j) =>
        j.on((eb) =>
          eb.or([
            eb.and([eb('f.userLow', '=', userId), eb('u.id', '=', eb.ref('f.userHigh'))]),
            eb.and([eb('f.userHigh', '=', userId), eb('u.id', '=', eb.ref('f.userLow'))]),
          ]),
        ),
      )
      .select(['u.id', 'u.name', 'u.avatarUrl', 'u.upiVpa', 'u.upiVisible', 'f.createdAt'])
      .where('u.deletedAt', 'is', null)
      .orderBy('u.name')
      .execute();
    if (rows.length === 0) return [];

    // Groups where I am an active member, with every claimed member's id.
    const shared = await this.db
      .selectFrom('groupMembers as mine')
      .innerJoin('groups as g', 'g.id', 'mine.groupId')
      .innerJoin('groupMembers as other', 'other.groupId', 'mine.groupId')
      .select(['g.id as groupId', 'g.name as groupName', 'mine.id as myMemberId', 'other.id as otherMemberId', 'other.userId as otherUserId'])
      .where('mine.userId', '=', userId)
      .where('mine.leftAt', 'is', null)
      .where('g.deletedAt', 'is', null)
      .where('other.userId', 'in', rows.map((r) => r.id))
      .execute();

    const perFriend = new Map<string, FriendGroupBalanceView[]>();
    // Every shared group's ledger in a fixed number of queries (review A5).
    const loaded = await loadGroupLedgers(this.db, shared.map((s) => s.groupId));
    const ledgers = new Map<string, ReturnType<typeof pairwise>>();
    for (const s of shared) {
      if (!ledgers.has(s.groupId)) ledgers.set(s.groupId, pairwise(loaded.get(s.groupId) as GroupLedger));
      const debts = ledgers.get(s.groupId)!;
      let net = 0;
      for (const d of debts) {
        if (d.fromMemberId === s.otherMemberId && d.toMemberId === s.myMemberId) net += d.amountPaise;
        if (d.fromMemberId === s.myMemberId && d.toMemberId === s.otherMemberId) net -= d.amountPaise;
      }
      const list = perFriend.get(s.otherUserId as string) ?? [];
      list.push({ groupId: s.groupId, groupName: s.groupName, netPaise: net });
      perFriend.set(s.otherUserId as string, list);
    }

    return rows.map((r) => {
      const groups = perFriend.get(r.id) ?? [];
      return {
        userId: r.id,
        name: r.name,
        avatarUrl: r.avatarUrl,
        upiAvailable: Boolean(r.upiVisible && r.upiVpa),
        netPaise: groups.reduce((a, g) => a + g.netPaise, 0),
        groups,
        since: r.createdAt.toISOString(),
      };
    });
  }

  /** Removes the friendship only; shared groups and their history stay. */
  async remove(userId: string, friendId: string): Promise<void> {
    const [userLow, userHigh] = userId < friendId ? [userId, friendId] : [friendId, userId];
    const res = await this.db
      .deleteFrom('friendships')
      .where('userLow', '=', userLow)
      .where('userHigh', '=', userHigh)
      .executeTakeFirst();
    if (Number(res.numDeletedRows) === 0) throw notFound('friend');
  }
}
