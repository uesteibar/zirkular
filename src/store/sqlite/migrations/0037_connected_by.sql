-- Who made the connect code an agent first came in with. NULL when unknown, and
-- for humans.
ALTER TABLE members ADD COLUMN connected_by TEXT;
