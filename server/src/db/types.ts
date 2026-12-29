import type { ColumnType, Generated } from 'kysely';

/** Columns with a server default: optional on insert. */
type Defaulted<T> = ColumnType<T, T | undefined, T>;
type Ts = ColumnType<Date, Date | string | undefined, Date | string>;

export type SplitTypeDb = 'equal' | 'exact' | 'percent' | 'shares';
export type RoleDb = 'owner' | 'admin' | 'member';
export type MethodDb = 'upi' | 'cash' | 'other';

export interface UsersTable {
  id: string;
  googleSub: string | null;
  email: string | null;
  name: string;
  avatarUrl: string | null;
  upiVpa: string | null;
  upiVisible: Defaulted<boolean>;
  createdAt: Ts;
  updatedAt: Ts;
  deletedAt: Date | null;
}

export interface RefreshTokensTable {
  id: string;
  userId: string;
  familyId: string;
  tokenHash: string;
  expiresAt: Date;
  createdAt: Ts;
  usedAt: Date | null;
  revokedAt: Date | null;
}

export interface FriendshipsTable {
  userLow: string;
  userHigh: string;
  createdAt: Ts;
}

export interface GroupsTable {
  id: string;
  name: string;
  currency: Defaulted<string>;
  simplifyDebts: Defaulted<boolean>;
  version: Defaulted<number>;
  requestHash: string;
  createdBy: string;
  createdAt: Ts;
  updatedAt: Ts;
  deletedAt: Date | null;
  deletedBy: string | null;
  /** The group's change counter; bumped under the group row lock (migration 0003). */
  changeSeq: Defaulted<number>;
}

export interface GroupMembersTable {
  id: string;
  groupId: string;
  userId: string | null;
  displayName: string;
  role: RoleDb;
  position: number;
  createdBy: string;
  joinedAt: Ts;
  claimedAt: Date | null;
  leftAt: Date | null;
}

export interface InvitesTable {
  id: string;
  tokenHash: string;
  kind: 'friend' | 'group';
  groupId: string | null;
  memberId: string | null;
  createdBy: string;
  expiresAt: Date;
  maxUses: number;
  useCount: Defaulted<number>;
  revokedAt: Date | null;
  createdAt: Ts;
}

export interface ExpensesTable {
  id: string;
  groupId: string;
  totalPaise: number;
  description: string;
  category: string | null;
  /** ISO date string YYYY-MM-DD. */
  expenseDate: string;
  splitType: SplitTypeDb;
  version: Defaulted<number>;
  /** The group counter value of this row's last change. Required on every write. */
  changeSeq: number;
  requestHash: string;
  createdBy: string;
  updatedBy: string;
  createdAt: Ts;
  updatedAt: Ts;
  deletedAt: Date | null;
  deletedBy: string | null;
}

export interface ExpenseSharesTable {
  expenseId: string;
  memberId: string;
  position: number;
  inputValue: number | null;
  sharePaise: number;
}

export interface ExpensePayersTable {
  expenseId: string;
  memberId: string;
  position: number;
  paidPaise: number;
}

export interface ExpenseCommentsTable {
  id: string;
  expenseId: string;
  authorId: string;
  body: string;
  requestHash: string;
  createdAt: Ts;
  deletedAt: Date | null;
}

export interface SettlementsTable {
  id: string;
  groupId: string;
  fromMemberId: string;
  toMemberId: string;
  amountPaise: number;
  method: MethodDb;
  note: string | null;
  settledOn: string;
  version: Defaulted<number>;
  /** The group counter value of this row's last change. Required on every write. */
  changeSeq: number;
  requestHash: string;
  createdBy: string;
  createdAt: Ts;
  updatedAt: Ts;
  deletedAt: Date | null;
  deletedBy: string | null;
}

export interface ActivityTable {
  id: Generated<number>;
  groupId: string | null;
  subjectUserId: string | null;
  actorId: string;
  type: string;
  entityId: string | null;
  summary: ColumnType<Record<string, unknown>, unknown, unknown>;
  createdAt: Ts;
}

export interface AuditLogTable {
  id: Generated<number>;
  actorId: string;
  entityType: string;
  entityId: string;
  action: string;
  before: ColumnType<Record<string, unknown> | null, unknown, unknown>;
  after: ColumnType<Record<string, unknown> | null, unknown, unknown>;
  createdAt: Ts;
}

export interface DeviceTokensTable {
  id: string;
  userId: string;
  token: string;
  platform: 'android' | 'wear' | 'ios' | 'web';
  /** The session (refresh-token family) that registered it; null on rows from before 0004. */
  sessionId: string | null;
  createdAt: Ts;
  lastSeenAt: Ts;
}

export interface DB {
  users: UsersTable;
  refreshTokens: RefreshTokensTable;
  friendships: FriendshipsTable;
  groups: GroupsTable;
  groupMembers: GroupMembersTable;
  invites: InvitesTable;
  expenses: ExpensesTable;
  expenseShares: ExpenseSharesTable;
  expensePayers: ExpensePayersTable;
  expenseComments: ExpenseCommentsTable;
  settlements: SettlementsTable;
  activity: ActivityTable;
  auditLog: AuditLogTable;
  deviceTokens: DeviceTokensTable;
}
