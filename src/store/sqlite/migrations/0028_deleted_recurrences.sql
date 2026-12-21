-- A deleted recurrence keeps where its count stood (`last_at`, law 29), so a
-- restore does not copy a period again. A projection of the log, rebuilt with
-- the rest.
CREATE TABLE deleted_recurrences (
  id      TEXT PRIMARY KEY,
  last_at INTEGER
);
