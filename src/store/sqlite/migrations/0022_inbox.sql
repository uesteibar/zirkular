-- Each member's read and archive marks on the issues of their Inbox: the seq
-- of the newest notification each covers. Kept when an issue is deleted, so a
-- restore brings its row back as it was.
CREATE TABLE inbox_marks (
  member_id TEXT NOT NULL,
  issue_key TEXT NOT NULL,
  read_through INTEGER NOT NULL,
  archived_through INTEGER NOT NULL,
  PRIMARY KEY (member_id, issue_key)
);

-- The Inbox reads its notifications from the log by kind.
CREATE INDEX events_kind ON events(kind);
