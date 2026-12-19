-- Files uploaded before the issue that will hold them exists (law 24). Metadata
-- only: the bytes are in `issue-files/<sha256>` like every other file. Not
-- projected from events and not part of a replay: the row goes when
-- `create_issue` links the file (it becomes a file.added), when its uploader
-- deletes it, or when the sweep finds it unlinked after a day.
CREATE TABLE pending_files (
  id     TEXT PRIMARY KEY,
  name   TEXT NOT NULL,
  size   INTEGER NOT NULL,
  type   TEXT NOT NULL,
  sha256 TEXT NOT NULL,
  by_id  TEXT NOT NULL,
  at     INTEGER NOT NULL
);
CREATE INDEX pending_files_at ON pending_files(at);
CREATE INDEX pending_files_sha ON pending_files(sha256);
