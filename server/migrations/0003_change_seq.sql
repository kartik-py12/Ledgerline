-- Incremental sync with a commit-ordered cursor (review A3).
-- Each group has one change counter. Every money write takes the group row
-- lock (FOR UPDATE), bumps groups.change_seq and stamps the expense or
-- settlement it writes with the new value. Because the counter is bumped
-- under a row lock held to commit, values are handed out in commit order per
-- group, so "change_seq > cursor ORDER BY change_seq" never skips a change.
ALTER TABLE groups ADD COLUMN change_seq bigint NOT NULL DEFAULT 0;
ALTER TABLE expenses ADD COLUMN change_seq bigint NOT NULL DEFAULT 0;
ALTER TABLE settlements ADD COLUMN change_seq bigint NOT NULL DEFAULT 0;

-- Backfill: number existing rows per group in the order they last changed.
WITH changes AS (
  SELECT 'e' AS kind, id, group_id, updated_at FROM expenses
  UNION ALL
  SELECT 's' AS kind, id, group_id, updated_at FROM settlements
), numbered AS (
  SELECT kind, id, row_number() OVER (PARTITION BY group_id ORDER BY updated_at, kind, id) AS seq FROM changes
)
UPDATE expenses AS e SET change_seq = n.seq FROM numbered AS n WHERE n.kind = 'e' AND n.id = e.id;

WITH changes AS (
  SELECT 'e' AS kind, id, group_id, updated_at FROM expenses
  UNION ALL
  SELECT 's' AS kind, id, group_id, updated_at FROM settlements
), numbered AS (
  SELECT kind, id, row_number() OVER (PARTITION BY group_id ORDER BY updated_at, kind, id) AS seq FROM changes
)
UPDATE settlements AS s SET change_seq = n.seq FROM numbered AS n WHERE n.kind = 's' AND n.id = s.id;

UPDATE groups AS g SET change_seq = GREATEST(
  COALESCE((SELECT max(change_seq) FROM expenses WHERE group_id = g.id), 0),
  COALESCE((SELECT max(change_seq) FROM settlements WHERE group_id = g.id), 0)
);

CREATE INDEX expenses_change_seq_idx ON expenses(group_id, change_seq);
CREATE INDEX settlements_change_seq_idx ON settlements(group_id, change_seq);
