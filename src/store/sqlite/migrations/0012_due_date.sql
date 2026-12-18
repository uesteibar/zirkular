-- An optional calendar date, `YYYY-MM-DD`, no time and no time zone. Projected from issue.created and issue.updated.
ALTER TABLE issues ADD COLUMN due_date TEXT;
