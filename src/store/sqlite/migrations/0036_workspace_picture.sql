-- A workspace's own picture, a `data:` URI set by an owner. NULL shows the letter.
ALTER TABLE workspaces ADD COLUMN avatar_image TEXT;
