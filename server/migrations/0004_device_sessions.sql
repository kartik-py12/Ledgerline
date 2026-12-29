-- Push tokens belong to the session that registered them (review A5).
-- Ending a session (logout, theft detection) deletes its push tokens, and a
-- token held by another user's live session can't be taken over.
ALTER TABLE device_tokens ADD COLUMN session_id uuid;
CREATE INDEX device_tokens_session_idx ON device_tokens(session_id);
