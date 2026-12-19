-- Files attached to an issue, and to a comment of it. Metadata only: the bytes
-- live on disk under `issue-files/<sha256>` beside the database. Projected from
-- attachment.added, attachment.removed, attachment.restored, comment.created,
-- issue.deleted, issue.restored and their project kin. Data from before this
-- version has none.
CREATE TABLE issue_attachments (
  id         TEXT PRIMARY KEY,
  seq        INTEGER NOT NULL,
  issue_key  TEXT NOT NULL,
  comment_id TEXT,
  name       TEXT NOT NULL,
  size       INTEGER NOT NULL,
  type       TEXT NOT NULL,
  sha256     TEXT NOT NULL,
  by_id      TEXT NOT NULL,
  at         INTEGER NOT NULL
);
CREATE INDEX issue_attachments_issue ON issue_attachments(issue_key, seq);
CREATE INDEX issue_attachments_sha ON issue_attachments(sha256);
