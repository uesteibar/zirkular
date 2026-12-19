-- An archived epic is hidden from lists and pickers and keeps its issues.
-- Projected from epic.updated, epic.restored and project.restored.
ALTER TABLE epics ADD COLUMN archived INTEGER NOT NULL DEFAULT 0;
