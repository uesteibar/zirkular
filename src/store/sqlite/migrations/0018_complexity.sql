-- An optional complexity, `trivial`, `mid` or `deep`: how much thought the issue needs. Projected from issue.created and issue.updated.
ALTER TABLE issues ADD COLUMN complexity TEXT;
