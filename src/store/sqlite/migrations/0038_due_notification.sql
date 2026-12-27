-- ZIR-357: a notification at an issue's due time (law 28).

-- The due moment of the reminder up for a human and an issue, or NULL.
ALTER TABLE push_issues ADD COLUMN reminder_at INTEGER;

-- How far the notifier has looked at due times (ms). Nothing due before this
-- migration notifies.
ALTER TABLE push_cursor ADD COLUMN looked_at INTEGER NOT NULL DEFAULT 0;
UPDATE push_cursor SET looked_at = CAST((julianday('now') - 2440587.5) * 86400000 AS INTEGER);

CREATE INDEX issues_due ON issues(due_at) WHERE due_at IS NOT NULL;
