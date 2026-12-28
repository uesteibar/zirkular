-- Saved views (ZIR-366): a name, filters and a display that a project keeps.
CREATE TABLE views (
  id         TEXT PRIMARY KEY,
  project_id TEXT NOT NULL,
  name       TEXT NOT NULL,
  -- JSON: the list of filters, as the wire contract writes them.
  filters    TEXT NOT NULL,
  -- JSON: the whole display.
  display    TEXT NOT NULL,
  -- Fractional index; the order of a project's views.
  rank       TEXT NOT NULL,
  maker_id   TEXT NOT NULL,
  created_at INTEGER NOT NULL
);
CREATE INDEX views_project ON views (project_id, rank);
