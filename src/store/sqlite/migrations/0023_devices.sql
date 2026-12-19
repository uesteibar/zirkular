-- A human's signed-in devices, such as a phone (law 26). The `zkd_` token is
-- kept only as its hash. Like sessions and tokens, not derived from the log:
-- credentials stay out of it, and devices survive a projection rebuild. A
-- revoked device keeps its row with `revoked_at` set; its token is dead.
-- `last_used_at` moves at most once every five minutes. Push registration will
-- add its own columns in a later migration.
CREATE TABLE devices (
  id           TEXT PRIMARY KEY,
  member_id    TEXT NOT NULL REFERENCES members(id),
  name         TEXT NOT NULL,
  platform     TEXT NOT NULL,
  secret_hash  TEXT NOT NULL UNIQUE,
  created_at   INTEGER NOT NULL,
  last_used_at INTEGER NOT NULL,
  revoked_at   INTEGER
);
CREATE INDEX devices_member ON devices(member_id);

-- Pairing codes live in `codes` beside invite and connect codes. SQLite cannot
-- change a CHECK, so `codes` is rebuilt with the wider one. Nothing points at
-- it (no foreign key, index, trigger or view), so the copy keeps every row.
CREATE TABLE codes_new (
  code_hash  TEXT PRIMARY KEY,
  kind       TEXT NOT NULL CHECK (kind IN ('invite', 'connect', 'pair')),
  created_by TEXT NOT NULL,
  created_at INTEGER NOT NULL,
  expires_at INTEGER NOT NULL,
  used_at    INTEGER
);
INSERT INTO codes_new (code_hash, kind, created_by, created_at, expires_at, used_at)
  SELECT code_hash, kind, created_by, created_at, expires_at, used_at FROM codes;
DROP TABLE codes;
ALTER TABLE codes_new RENAME TO codes;
