-- The status `waiting`: blocked by something that is not the assignee. SQLite
-- cannot change a CHECK, so `issues` is rebuilt with the wider one. Nothing
-- points at it (no foreign key, trigger or view), so the copy keeps every row,
-- rank and column as it was. Column order is the order the earlier migrations
-- left behind, so the copy is by name.
CREATE TABLE issues_new (
  key              TEXT PRIMARY KEY,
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
  due_date         TEXT
);
INSERT INTO issues_new
  (key, project_id, number, epic_id, title, description, status, assignee_id, rank,
   creator_id, created_at, updated_at, paused_by, paused_at, claim_member, claim_session,
   claim_label, claim_expires_at, claim_at, due_date)
SELECT
   key, project_id, number, epic_id, title, description, status, assignee_id, rank,
   creator_id, created_at, updated_at, paused_by, paused_at, claim_member, claim_session,
   claim_label, claim_expires_at, claim_at, due_date
FROM issues;
DROP TABLE issues;
ALTER TABLE issues_new RENAME TO issues;
CREATE UNIQUE INDEX issues_project_number ON issues(project_id, number);
-- Not unique: a status change swaps the status before the new rank arrives.
CREATE INDEX issues_lane ON issues(project_id, status, rank);
CREATE INDEX issues_assignee ON issues(assignee_id) WHERE assignee_id IS NOT NULL;
