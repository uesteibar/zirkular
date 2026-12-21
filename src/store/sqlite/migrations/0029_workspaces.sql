-- One instance hosts several workspaces (laws 30 to 33). A projection of the
-- `workspace.*` events.
CREATE TABLE workspaces (
  id         TEXT PRIMARY KEY,
  name       TEXT NOT NULL,
  slug       TEXT NOT NULL UNIQUE,
  created_at INTEGER NOT NULL
);

-- An account in a workspace. A membership that ended keeps its row, so what
-- the member wrote there still has a name.
CREATE TABLE memberships (
  workspace_id TEXT NOT NULL,
  member_id    TEXT NOT NULL,
  role         TEXT NOT NULL CHECK (role IN ('owner', 'member')),
  joined_at    INTEGER NOT NULL,
  ended_at     INTEGER,
  PRIMARY KEY (workspace_id, member_id)
);
CREATE INDEX memberships_member ON memberships(member_id);

-- The workspace each thing belongs to. The backfill in `workspaces.rs` fills
-- them for what is already there.
ALTER TABLE projects ADD COLUMN workspace_id TEXT;
ALTER TABLE deleted_projects ADD COLUMN workspace_id TEXT;
ALTER TABLE labels ADD COLUMN workspace_id TEXT;
-- Null for a pairing code: it signs in a device of an account.
ALTER TABLE codes ADD COLUMN workspace_id TEXT;
-- Set only where no project says it: `workspace.*`, `label.created`,
-- `inbox.marked`, and `project.created`, which says where the project starts.
ALTER TABLE events ADD COLUMN workspace_id TEXT;
