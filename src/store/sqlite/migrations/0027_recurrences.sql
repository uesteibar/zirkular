-- Recurring issues (law 29). A recurrence belongs to one project; each of its
-- periods becomes one issue, a copy. `counts_from` and `last_at` say where
-- its count stands: no period before `counts_from` (moved on by a resume, a
-- restore or a new rule) and none at or before `last_at` (the latest period
-- copied, even when that copy was deleted since) is ever created. Both are
-- projections of the log, rebuilt with the rest.
CREATE TABLE recurrences (
  id          TEXT PRIMARY KEY,
  project_id  TEXT NOT NULL,
  text        TEXT NOT NULL,
  rule        TEXT NOT NULL,
  rule_kind   TEXT NOT NULL,
  sentence    TEXT NOT NULL,
  tz          TEXT NOT NULL,
  starts_at   INTEGER NOT NULL,
  title       TEXT NOT NULL,
  description TEXT NOT NULL,
  labels      TEXT NOT NULL,
  assignee_id TEXT,
  epic_id     TEXT,
  complexity  TEXT,
  paused      INTEGER NOT NULL DEFAULT 0,
  maker_id    TEXT NOT NULL,
  created_at  INTEGER NOT NULL,
  updated_at  INTEGER NOT NULL,
  counts_from INTEGER NOT NULL,
  last_at     INTEGER
);
CREATE INDEX recurrences_project ON recurrences(project_id);

ALTER TABLE issues ADD COLUMN recurrence_id TEXT;
ALTER TABLE issues ADD COLUMN occurrence_at INTEGER;
CREATE INDEX issues_recurrence ON issues(recurrence_id) WHERE recurrence_id IS NOT NULL;
