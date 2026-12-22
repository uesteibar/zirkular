-- What the last `show` for a human and an issue said, so that one that quiet
-- hours left out of date is told from one that is right (law 28): how many
-- items (the newest is `shown_seq`) and which workspace. `stale` says an
-- update is owed, as `due` says something new is.
--
-- What is up before this is taken to be right, so that an upgrade sends
-- nothing for it; the one difference the rows do keep is a newest item that
-- is not the one shown.
ALTER TABLE push_issues ADD COLUMN shown_count INTEGER NOT NULL DEFAULT 0;
ALTER TABLE push_issues ADD COLUMN shown_workspace TEXT NOT NULL DEFAULT '';
ALTER TABLE push_issues ADD COLUMN stale INTEGER NOT NULL DEFAULT 0;
UPDATE push_issues SET
  shown_count = count,
  stale = showing AND newest_seq <> shown_seq,
  shown_workspace = COALESCE((
    SELECT w.slug FROM workspaces w
    JOIN (
      SELECT id, workspace_id FROM projects
      UNION ALL
      SELECT id, workspace_id FROM deleted_projects
    ) p ON p.workspace_id = w.id
    WHERE p.id = substr(push_issues.issue_id, 1, instr(push_issues.issue_id, '/') - 1)
  ), '');
