import { Inject, Injectable } from '@nestjs/common';
import { randomUUID } from 'crypto';
import { Kysely, Selectable } from 'kysely';
import { Database, KYSELY } from '../db/database';
import type { DB, UsersTable } from '../db/types';
import { notFound } from '../common/errors';
import type { GoogleIdentity } from '../auth/google-verifier';
import { MeView, PublicUserView, UpdateProfileDto } from './users.dto';
import { containsLongDigitRun } from '../common/validators';

export type UserRow = Selectable<UsersTable>;

@Injectable()
export class UsersService {
  constructor(@Inject(KYSELY) private readonly db: Database) {}

  /** Finds the user for a Google identity, creating them on first sign-in. */
  async upsertFromGoogle(identity: GoogleIdentity): Promise<{ user: UserRow; created: boolean }> {
    const existing = await this.db
      .selectFrom('users')
      .selectAll()
      .where('googleSub', '=', identity.sub)
      .executeTakeFirst();
    if (existing) {
      if (existing.deletedAt) throw notFound('user');
      return { user: existing, created: false };
    }
    const rawName = (identity.name ?? identity.email?.split('@')[0] ?? 'Ledgerline user').slice(0, 60);
    const user = await this.db
      .insertInto('users')
      .values({
        id: randomUUID(),
        googleSub: identity.sub,
        email: identity.emailVerified ? identity.email : null,
        name: containsLongDigitRun(rawName) ? 'Ledgerline user' : rawName,
        avatarUrl: identity.picture?.startsWith('https://') ? identity.picture : null,
      })
      .onConflict((oc) => oc.column('googleSub').doNothing())
      .returningAll()
      .executeTakeFirst();
    if (user) return { user, created: true };
    // Lost a race with a concurrent first sign-in.
    const raced = await this.db.selectFrom('users').selectAll().where('googleSub', '=', identity.sub).executeTakeFirstOrThrow();
    return { user: raced, created: false };
  }

  async get(userId: string, db: Kysely<DB> = this.db): Promise<UserRow> {
    const user = await db.selectFrom('users').selectAll().where('id', '=', userId).where('deletedAt', 'is', null).executeTakeFirst();
    if (!user) throw notFound('user');
    return user;
  }

  async update(userId: string, dto: UpdateProfileDto): Promise<UserRow> {
    await this.get(userId);
    const patch: Partial<Pick<UserRow, 'name' | 'avatarUrl' | 'upiVpa' | 'upiVisible'>> = {};
    if (dto.name !== undefined) patch.name = dto.name.trim();
    if (dto.avatarUrl !== undefined) patch.avatarUrl = dto.avatarUrl;
    if (dto.upiVpa !== undefined) patch.upiVpa = dto.upiVpa === null ? null : dto.upiVpa.trim();
    if (dto.upiVisible !== undefined) patch.upiVisible = dto.upiVisible;
    if (patch.upiVpa === null) patch.upiVisible = false;
    return this.db.transaction().execute(async (trx) => {
      const user = await trx
        .updateTable('users')
        .set({ ...patch, updatedAt: new Date() })
        .where('id', '=', userId)
        .returningAll()
        .executeTakeFirstOrThrow();
      // Group members show the person's current name (placeholders keep theirs until claimed).
      if (patch.name !== undefined) {
        await trx.updateTable('groupMembers').set({ displayName: user.name }).where('userId', '=', userId).execute();
      }
      return user;
    });
  }

  static meView(u: UserRow): MeView {
    return {
      id: u.id,
      name: u.name,
      email: u.email,
      avatarUrl: u.avatarUrl,
      upiVpa: u.upiVpa,
      upiVisible: u.upiVisible,
      createdAt: u.createdAt.toISOString(),
    };
  }

  static publicView(u: Pick<UserRow, 'id' | 'name' | 'avatarUrl' | 'upiVpa' | 'upiVisible'>): PublicUserView {
    return { id: u.id, name: u.name, avatarUrl: u.avatarUrl, upiVpa: u.upiVisible ? u.upiVpa : null };
  }
}
