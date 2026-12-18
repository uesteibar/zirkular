-- An agent's own picture, a data URI of at most 32 KB. Projected from member.joined and member.updated.
ALTER TABLE members ADD COLUMN avatar_image TEXT;
