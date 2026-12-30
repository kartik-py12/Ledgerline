-- Ledgerline sharing server: initial schema.
-- Privacy boundary: this database holds ONLY what users choose to share
-- (profiles, groups, shared expenses, settlements). It never holds the owner's
-- personal ledger, evidence, UTRs, bank account numbers or raw notification text.
-- Money is always bigint paise. Balances are never stored; they are computed
-- from expenses and settlements on read.

CREATE TABLE users (
  id            uuid PRIMARY KEY,
  google_sub    text UNIQUE,
  email         text,
  name          text NOT NULL,
  avatar_url    text,
  upi_vpa       text,
  upi_visible   boolean NOT NULL DEFAULT false,
  created_at    timestamptz NOT NULL DEFAULT now(),
  updated_at    timestamptz NOT NULL DEFAULT now(),
  deleted_at    timestamptz
);

CREATE TABLE refresh_tokens (
  id            uuid PRIMARY KEY,
  user_id       uuid NOT NULL REFERENCES users(id),
  family_id     uuid NOT NULL,
  token_hash    text NOT NULL UNIQUE,
  expires_at    timestamptz NOT NULL,
  created_at    timestamptz NOT NULL DEFAULT now(),
  used_at       timestamptz,
  revoked_at    timestamptz
);
CREATE INDEX refresh_tokens_family_idx ON refresh_tokens(family_id);

CREATE TABLE friendships (
  user_low      uuid NOT NULL REFERENCES users(id),
  user_high     uuid NOT NULL REFERENCES users(id),
  created_at    timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (user_low, user_high),
  CHECK (user_low < user_high)
);
CREATE INDEX friendships_high_idx ON friendships(user_high);

CREATE TABLE groups (
  id              uuid PRIMARY KEY,
  name            text NOT NULL,
  currency        text NOT NULL DEFAULT 'INR',
  simplify_debts  boolean NOT NULL DEFAULT true,
  version         integer NOT NULL DEFAULT 1,
  request_hash    text NOT NULL,
  created_by      uuid NOT NULL REFERENCES users(id),
  created_at      timestamptz NOT NULL DEFAULT now(),
  updated_at      timestamptz NOT NULL DEFAULT now(),
  deleted_at      timestamptz,
  deleted_by      uuid REFERENCES users(id)
);

CREATE TABLE group_members (
  id            uuid PRIMARY KEY,
  group_id      uuid NOT NULL REFERENCES groups(id),
  user_id       uuid REFERENCES users(id),
  display_name  text NOT NULL,
  role          text NOT NULL CHECK (role IN ('owner', 'admin', 'member')),
  position      integer NOT NULL,
  created_by    uuid NOT NULL REFERENCES users(id),
  joined_at     timestamptz NOT NULL DEFAULT now(),
  claimed_at    timestamptz,
  left_at       timestamptz,
  UNIQUE (group_id, position)
);
CREATE INDEX group_members_group_idx ON group_members(group_id);
CREATE INDEX group_members_user_idx ON group_members(user_id);
-- A user holds at most one active membership per group.
CREATE UNIQUE INDEX group_members_active_user_uq
  ON group_members(group_id, user_id) WHERE user_id IS NOT NULL AND left_at IS NULL;

CREATE TABLE invites (
  id            uuid PRIMARY KEY,
  token_hash    text NOT NULL UNIQUE,
  kind          text NOT NULL CHECK (kind IN ('friend', 'group')),
  group_id      uuid REFERENCES groups(id),
  member_id     uuid REFERENCES group_members(id),
  created_by    uuid NOT NULL REFERENCES users(id),
  expires_at    timestamptz NOT NULL,
  max_uses      integer NOT NULL CHECK (max_uses > 0),
  use_count     integer NOT NULL DEFAULT 0,
  revoked_at    timestamptz,
  created_at    timestamptz NOT NULL DEFAULT now(),
  CHECK ((kind = 'group') = (group_id IS NOT NULL)),
  CHECK (member_id IS NULL OR kind = 'group')
);

CREATE TABLE expenses (
  id               uuid PRIMARY KEY,
  group_id         uuid NOT NULL REFERENCES groups(id),
  payer_member_id  uuid NOT NULL REFERENCES group_members(id),
  total_paise      bigint NOT NULL CHECK (total_paise > 0),
  description      text NOT NULL,
  category         text,
  expense_date     date NOT NULL,
  split_type       text NOT NULL CHECK (split_type IN ('equal', 'exact', 'percent', 'shares')),
  version          integer NOT NULL DEFAULT 1,
  request_hash     text NOT NULL,
  created_by       uuid NOT NULL REFERENCES users(id),
  updated_by       uuid NOT NULL REFERENCES users(id),
  created_at       timestamptz NOT NULL DEFAULT now(),
  updated_at       timestamptz NOT NULL DEFAULT now(),
  deleted_at       timestamptz,
  deleted_by       uuid REFERENCES users(id)
);
CREATE INDEX expenses_group_idx ON expenses(group_id, expense_date DESC);

CREATE TABLE expense_shares (
  expense_id    uuid NOT NULL REFERENCES expenses(id),
  member_id     uuid NOT NULL REFERENCES group_members(id),
  position      integer NOT NULL,
  input_value   bigint,
  share_paise   bigint NOT NULL CHECK (share_paise >= 0),
  PRIMARY KEY (expense_id, member_id),
  UNIQUE (expense_id, position)
);

CREATE TABLE expense_comments (
  id            uuid PRIMARY KEY,
  expense_id    uuid NOT NULL REFERENCES expenses(id),
  author_id     uuid NOT NULL REFERENCES users(id),
  body          text NOT NULL,
  request_hash  text NOT NULL,
  created_at    timestamptz NOT NULL DEFAULT now(),
  deleted_at    timestamptz
);
CREATE INDEX expense_comments_expense_idx ON expense_comments(expense_id, created_at);

CREATE TABLE settlements (
  id              uuid PRIMARY KEY,
  group_id        uuid NOT NULL REFERENCES groups(id),
  from_member_id  uuid NOT NULL REFERENCES group_members(id),
  to_member_id    uuid NOT NULL REFERENCES group_members(id),
  amount_paise    bigint NOT NULL CHECK (amount_paise > 0),
  method          text NOT NULL CHECK (method IN ('upi', 'cash', 'other')),
  note            text,
  settled_on      date NOT NULL,
  version         integer NOT NULL DEFAULT 1,
  request_hash    text NOT NULL,
  created_by      uuid NOT NULL REFERENCES users(id),
  created_at      timestamptz NOT NULL DEFAULT now(),
  updated_at      timestamptz NOT NULL DEFAULT now(),
  deleted_at      timestamptz,
  deleted_by      uuid REFERENCES users(id),
  CHECK (from_member_id <> to_member_id)
);
CREATE INDEX settlements_group_idx ON settlements(group_id, settled_on DESC);

-- User-facing activity feed.
CREATE TABLE activity (
  id               bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  group_id         uuid REFERENCES groups(id),
  subject_user_id  uuid REFERENCES users(id),
  actor_id         uuid NOT NULL REFERENCES users(id),
  type             text NOT NULL,
  entity_id        uuid,
  summary          jsonb NOT NULL DEFAULT '{}'::jsonb,
  created_at       timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX activity_group_idx ON activity(group_id, id DESC);
CREATE INDEX activity_subject_idx ON activity(subject_user_id, id DESC);

-- Append-only audit trail of every change to shared records (before/after).
CREATE TABLE audit_log (
  id           bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  actor_id     uuid NOT NULL REFERENCES users(id),
  entity_type  text NOT NULL,
  entity_id    uuid NOT NULL,
  action       text NOT NULL,
  before       jsonb,
  after        jsonb,
  created_at   timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX audit_log_entity_idx ON audit_log(entity_type, entity_id, id);

CREATE TABLE device_tokens (
  id            uuid PRIMARY KEY,
  user_id       uuid NOT NULL REFERENCES users(id),
  token         text NOT NULL UNIQUE,
  platform      text NOT NULL CHECK (platform IN ('android', 'wear', 'ios', 'web')),
  created_at    timestamptz NOT NULL DEFAULT now(),
  last_seen_at  timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX device_tokens_user_idx ON device_tokens(user_id);
