-- A due date may have a clock time in a zone, and the moment the two make.
ALTER TABLE issues ADD COLUMN due_time TEXT;
ALTER TABLE issues ADD COLUMN due_tz TEXT;
ALTER TABLE issues ADD COLUMN due_at INTEGER;
