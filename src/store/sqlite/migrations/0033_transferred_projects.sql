-- The people a transferred project brought from the workspaces it left: whoever
-- did something in it or is named there. Its readers know them by it, also
-- when they share no workspace. `at` is the last transfer.
CREATE TABLE project_people (
  project_id TEXT NOT NULL,
  member_id  TEXT NOT NULL,
  at         INTEGER NOT NULL,
  PRIMARY KEY (project_id, member_id)
);
