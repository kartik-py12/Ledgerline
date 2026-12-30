-- Several people can pay one bill (Kotlin Expense.paidBy). Payers move out of
-- expenses.payer_member_id into their own table, so there is one source of truth.
CREATE TABLE expense_payers (
  expense_id    uuid NOT NULL REFERENCES expenses(id),
  member_id     uuid NOT NULL REFERENCES group_members(id),
  position      integer NOT NULL,
  paid_paise    bigint NOT NULL CHECK (paid_paise > 0),
  PRIMARY KEY (expense_id, member_id),
  UNIQUE (expense_id, position)
);

INSERT INTO expense_payers (expense_id, member_id, position, paid_paise)
  SELECT id, payer_member_id, 0, total_paise FROM expenses;

ALTER TABLE expenses DROP COLUMN payer_member_id;

-- Totals follow the shared cap (Kotlin Splits.MAX_TOTAL_PAISE, ₹100 crore).
ALTER TABLE expenses ADD CONSTRAINT expenses_total_cap CHECK (total_paise <= 100000000000);
