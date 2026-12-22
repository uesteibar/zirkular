-- Project keys and label names are unique inside a workspace (law 11).
--
-- `workspace_id` may be null: an older binary writes such rows after a
-- rollback, and the next start gives them a workspace (`workspaces::repair`).
CREATE TABLE projects_new (
  id                TEXT PRIMARY KEY,
  key               TEXT NOT NULL,
  name              TEXT NOT NULL,
  next_number       INTEGER NOT NULL DEFAULT 1,
  created_at        INTEGER NOT NULL,
  owner_id          TEXT REFERENCES members(id),
  agents_restricted INTEGER NOT NULL DEFAULT 0,
  icon              TEXT,
  workspace_id      TEXT
);
INSERT INTO projects_new
  (id, key, name, next_number, created_at, owner_id, agents_restricted, icon, workspace_id)
SELECT id, key, name, next_number, created_at, owner_id, agents_restricted, icon, workspace_id
FROM projects;
DROP TABLE projects;
ALTER TABLE projects_new RENAME TO projects;
CREATE UNIQUE INDEX projects_workspace_key ON projects(workspace_id, key);
CREATE INDEX projects_key ON projects(key);

CREATE TABLE labels_new (
  name         TEXT NOT NULL COLLATE NOCASE,
  created_at   INTEGER NOT NULL,
  workspace_id TEXT
);
INSERT INTO labels_new (name, created_at, workspace_id)
SELECT name, created_at, workspace_id FROM labels;
DROP TABLE labels;
ALTER TABLE labels_new RENAME TO labels;
CREATE UNIQUE INDEX labels_workspace_name ON labels(workspace_id, name);
CREATE INDEX labels_name ON labels(name);
