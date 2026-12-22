-- A deleted workspace keeps its row, so that a restore brings it back and its
-- history still names it. Its slug is free for another once the time to
-- restore it is over, so only the live ones are unique by slug.
CREATE TABLE workspaces_new (
  id         TEXT PRIMARY KEY,
  name       TEXT NOT NULL,
  slug       TEXT NOT NULL,
  created_at INTEGER NOT NULL,
  deleted_at INTEGER
);
INSERT INTO workspaces_new (id, name, slug, created_at)
SELECT id, name, slug, created_at FROM workspaces ORDER BY rowid;
DROP TABLE workspaces;
ALTER TABLE workspaces_new RENAME TO workspaces;
CREATE UNIQUE INDEX workspaces_slug ON workspaces(slug) WHERE deleted_at IS NULL;
