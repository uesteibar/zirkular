-- Two workspaces may each have a ZIR-1 (law 11), so a row says which issue it
-- is about with the issue's id, `<project_id>/<key>`.
--
-- The keys stay in every table: after a rollback an older binary still reads
-- and writes them, and it writes no ids. The start of this version fills every
-- id that is missing, from the log (`workspaces::repair`).
CREATE TABLE issues_new (
  key              TEXT NOT NULL,
  project_id       TEXT NOT NULL,
  number           INTEGER NOT NULL,
  epic_id          TEXT,
  title            TEXT NOT NULL,
  description      TEXT NOT NULL,
  status           TEXT NOT NULL CHECK (status IN
                     ('backlog', 'todo', 'in_progress', 'waiting', 'in_review', 'done', 'canceled')),
  assignee_id      TEXT,
  rank             TEXT NOT NULL,
  creator_id       TEXT NOT NULL,
  created_at       INTEGER NOT NULL,
  updated_at       INTEGER NOT NULL,
  paused_by        TEXT,
  paused_at        INTEGER,
  claim_member     TEXT,
  claim_session    TEXT,
  claim_label      TEXT,
  claim_expires_at INTEGER,
  claim_at         INTEGER,
  due_date         TEXT,
  complexity       TEXT,
  claim_url        TEXT,
  recurrence_id    TEXT,
  occurrence_at    INTEGER,
  id               TEXT GENERATED ALWAYS AS (project_id || '/' || key) VIRTUAL
);
INSERT INTO issues_new
  (key, project_id, number, epic_id, title, description, status, assignee_id, rank, creator_id,
   created_at, updated_at, paused_by, paused_at, claim_member, claim_session, claim_label,
   claim_expires_at, claim_at, due_date, complexity, claim_url, recurrence_id, occurrence_at)
SELECT
   key, project_id, number, epic_id, title, description, status, assignee_id, rank, creator_id,
   created_at, updated_at, paused_by, paused_at, claim_member, claim_session, claim_label,
   claim_expires_at, claim_at, due_date, complexity, claim_url, recurrence_id, occurrence_at
FROM issues;
DROP TABLE issues;
ALTER TABLE issues_new RENAME TO issues;
CREATE UNIQUE INDEX issues_id ON issues(id);
CREATE INDEX issues_key ON issues(key);
CREATE UNIQUE INDEX issues_project_number ON issues(project_id, number);
CREATE INDEX issues_lane ON issues(project_id, status, rank);
CREATE INDEX issues_assignee ON issues(assignee_id) WHERE assignee_id IS NOT NULL;
CREATE INDEX issues_recurrence ON issues(recurrence_id) WHERE recurrence_id IS NOT NULL;

ALTER TABLE events ADD COLUMN issue_id TEXT
  GENERATED ALWAYS AS (scope || '/' || issue_key) VIRTUAL;
CREATE INDEX events_issue_id ON events(issue_id, seq) WHERE issue_id IS NOT NULL;

ALTER TABLE comments ADD COLUMN issue_id TEXT;
CREATE INDEX comments_issue_id ON comments(issue_id, seq);

ALTER TABLE requests ADD COLUMN issue_id TEXT;
CREATE INDEX requests_issue_id ON requests(issue_id, seq);

ALTER TABLE issue_attachments ADD COLUMN issue_id TEXT;
CREATE INDEX issue_attachments_issue_id ON issue_attachments(issue_id, seq);

CREATE TABLE issue_labels_new (
  issue_key TEXT NOT NULL,
  label     TEXT NOT NULL COLLATE NOCASE,
  issue_id  TEXT
);
INSERT INTO issue_labels_new (issue_key, label) SELECT issue_key, label FROM issue_labels;
DROP TABLE issue_labels;
ALTER TABLE issue_labels_new RENAME TO issue_labels;
CREATE UNIQUE INDEX issue_labels_id ON issue_labels(issue_id, label);
CREATE INDEX issue_labels_key ON issue_labels(issue_key);

ALTER TABLE involvement ADD COLUMN issue_id TEXT;
DROP INDEX involvement_permanent;
CREATE UNIQUE INDEX involvement_permanent
  ON involvement(COALESCE(issue_id, issue_key), member_id)
  WHERE reason = 'permanent';
CREATE INDEX involvement_issue ON involvement(issue_id, member_id);
CREATE INDEX involvement_member_issue ON involvement(member_id, issue_id);

CREATE TABLE issue_links_new (
  kind     TEXT NOT NULL CHECK (kind IN ('blocks', 'relates', 'duplicate_of', 'parent')),
  from_key TEXT NOT NULL,
  to_key   TEXT NOT NULL,
  seq      INTEGER NOT NULL,
  from_id  TEXT,
  to_id    TEXT
);
INSERT INTO issue_links_new (kind, from_key, to_key, seq)
SELECT kind, from_key, to_key, seq FROM issue_links;
DROP TABLE issue_links;
ALTER TABLE issue_links_new RENAME TO issue_links;
CREATE UNIQUE INDEX issue_links_once
  ON issue_links(kind, COALESCE(from_id, from_key), COALESCE(to_id, to_key));
CREATE INDEX issue_links_from_id ON issue_links(from_id);
CREATE INDEX issue_links_to_id ON issue_links(to_id);
CREATE INDEX issue_links_to ON issue_links(to_key);

-- `to_key` is what the text says. It means the issue with that key in the
-- workspace of `from_id`, which may not exist yet (law 11).
CREATE TABLE issue_mentions_new (
  from_key   TEXT NOT NULL,
  to_key     TEXT NOT NULL,
  comment_id TEXT NOT NULL DEFAULT '',
  actor      TEXT NOT NULL,
  at         INTEGER NOT NULL,
  seq        INTEGER NOT NULL,
  from_id    TEXT
);
INSERT INTO issue_mentions_new (from_key, to_key, comment_id, actor, at, seq)
SELECT from_key, to_key, comment_id, actor, at, seq FROM issue_mentions;
DROP TABLE issue_mentions;
ALTER TABLE issue_mentions_new RENAME TO issue_mentions;
CREATE UNIQUE INDEX issue_mentions_once
  ON issue_mentions(COALESCE(from_id, from_key), to_key, comment_id);
CREATE INDEX issue_mentions_from_id ON issue_mentions(from_id);
CREATE INDEX issue_mentions_to ON issue_mentions(to_key);

CREATE TABLE issue_pull_requests_new (
  issue_key TEXT NOT NULL,
  position  INTEGER NOT NULL,
  url       TEXT NOT NULL,
  issue_id  TEXT
);
INSERT INTO issue_pull_requests_new (issue_key, position, url)
SELECT issue_key, position, url FROM issue_pull_requests;
DROP TABLE issue_pull_requests;
ALTER TABLE issue_pull_requests_new RENAME TO issue_pull_requests;
CREATE UNIQUE INDEX issue_pull_requests_id ON issue_pull_requests(issue_id, position);
CREATE INDEX issue_pull_requests_key ON issue_pull_requests(issue_key);
CREATE INDEX issue_pull_requests_url ON issue_pull_requests(url);

-- An older binary keeps one row per member and key here (`ON CONFLICT`). So
-- when a member has the same key in two workspaces, only the first row keeps
-- the key and the other has just its id.
CREATE TABLE inbox_marks_new (
  member_id        TEXT NOT NULL,
  issue_key        TEXT,
  read_through     INTEGER NOT NULL,
  archived_through INTEGER NOT NULL,
  issue_id         TEXT,
  UNIQUE (member_id, issue_key)
);
INSERT INTO inbox_marks_new (member_id, issue_key, read_through, archived_through)
SELECT member_id, issue_key, read_through, archived_through FROM inbox_marks;
DROP TABLE inbox_marks;
ALTER TABLE inbox_marks_new RENAME TO inbox_marks;
CREATE UNIQUE INDEX inbox_marks_id ON inbox_marks(member_id, issue_id);

CREATE TABLE push_issues_new (
  member_id  TEXT NOT NULL,
  issue_key  TEXT,
  count      INTEGER NOT NULL,
  newest_seq INTEGER NOT NULL,
  due        INTEGER NOT NULL,
  showing    INTEGER NOT NULL,
  shown_at   INTEGER,
  shown_seq  INTEGER NOT NULL,
  issue_id   TEXT,
  UNIQUE (member_id, issue_key)
);
INSERT INTO push_issues_new
  (member_id, issue_key, count, newest_seq, due, showing, shown_at, shown_seq)
SELECT member_id, issue_key, count, newest_seq, due, showing, shown_at, shown_seq
FROM push_issues;
DROP TABLE push_issues;
ALTER TABLE push_issues_new RENAME TO push_issues;
CREATE UNIQUE INDEX push_issues_id ON push_issues(member_id, issue_id);
CREATE INDEX push_issues_open ON push_issues(issue_id) WHERE count > 0;
