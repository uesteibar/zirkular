-- A request can be withdrawn by its asker. SQLite cannot change a CHECK, so the
-- table is rebuilt. Projected from request.created, request.answered and request.resolved.
CREATE TABLE requests_new (
  id         TEXT PRIMARY KEY,
  seq        INTEGER NOT NULL,
  issue_key  TEXT NOT NULL,
  from_id    TEXT NOT NULL,
  to_id      TEXT NOT NULL,
  kind       TEXT NOT NULL CHECK (kind IN ('question', 'choice', 'approval')),
  title      TEXT NOT NULL,
  body       TEXT NOT NULL,
  options    TEXT NOT NULL CHECK (json_valid(options)),
  state      TEXT NOT NULL CHECK (state IN ('pending', 'answered', 'withdrawn')),
  answer     TEXT CHECK (answer IS NULL OR json_valid(answer)),
  created_at INTEGER NOT NULL,
  withdrawal TEXT CHECK (withdrawal IS NULL OR json_valid(withdrawal))
);
INSERT INTO requests_new (id, seq, issue_key, from_id, to_id, kind, title, body, options, state, answer, created_at)
  SELECT id, seq, issue_key, from_id, to_id, kind, title, body, options, state, answer, created_at FROM requests;
DROP TABLE requests;
ALTER TABLE requests_new RENAME TO requests;
CREATE INDEX requests_issue ON requests(issue_key, seq);
CREATE INDEX requests_to ON requests(to_id, state);
