-- An epic can say what it is for. Projected from epic.created and epic.updated.
ALTER TABLE epics ADD COLUMN description TEXT NOT NULL DEFAULT '';
