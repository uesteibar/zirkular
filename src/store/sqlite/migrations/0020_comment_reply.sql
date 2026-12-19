-- A comment can answer an earlier comment of the same issue. The author of
-- that comment is kept beside the id, so a reader needs no second lookup.
ALTER TABLE comments ADD COLUMN reply_to TEXT;
ALTER TABLE comments ADD COLUMN reply_to_author TEXT;
