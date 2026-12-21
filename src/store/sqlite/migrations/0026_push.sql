-- Web Push (law 28). A subscription is where a human's pushes go. Like
-- sessions and devices it is kept beside the log, never in it, and survives a
-- projection rebuild. A phone's subscription belongs to its device and a
-- browser's to the session that registered it: revoking the device or signing
-- out takes it along. One endpoint is one subscription, whoever registered it.
CREATE TABLE push_subscriptions (
  id           TEXT PRIMARY KEY,
  member_id    TEXT NOT NULL REFERENCES members(id),
  endpoint     TEXT NOT NULL UNIQUE,
  p256dh       BLOB NOT NULL,
  auth         BLOB NOT NULL,
  device_id    TEXT UNIQUE REFERENCES devices(id) ON DELETE CASCADE,
  session_hash TEXT REFERENCES sessions(secret_hash) ON DELETE CASCADE,
  name         TEXT,
  created_at   INTEGER NOT NULL,
  CHECK ((device_id IS NULL) <> (session_hash IS NULL))
);
CREATE INDEX push_subscriptions_member ON push_subscriptions(member_id);
CREATE INDEX push_subscriptions_session ON push_subscriptions(session_hash);

-- What the notifier last worked out for a human and an issue: how many open
-- items, the seq of the newest, whether something new still waits to be shown
-- (quiet hours hold it: `due` survives a restart), whether their devices show
-- a notification for it now, and when it last sent a `show`. Bookkeeping of
-- what was sent, not a projection: a rebuild keeps it.
CREATE TABLE push_issues (
  member_id  TEXT NOT NULL,
  issue_key  TEXT NOT NULL,
  count      INTEGER NOT NULL,
  newest_seq INTEGER NOT NULL,
  due        INTEGER NOT NULL,
  showing    INTEGER NOT NULL,
  shown_at   INTEGER,
  shown_seq  INTEGER NOT NULL,
  PRIMARY KEY (member_id, issue_key)
);
CREATE INDEX push_issues_open ON push_issues(issue_key) WHERE count > 0;

-- The last event the notifier has read. It starts at the head: pushes are for
-- what happens from now on.
CREATE TABLE push_cursor (
  id  INTEGER PRIMARY KEY CHECK (id = 1),
  seq INTEGER NOT NULL
);
INSERT INTO push_cursor (id, seq) SELECT 1, COALESCE(MAX(seq), 0) FROM events;

-- A human's notification settings, folded from their own private
-- `notifications.updated` events (law 1): the whole object, as JSON.
CREATE TABLE notification_settings (
  member_id TEXT PRIMARY KEY,
  settings  TEXT NOT NULL
);
