-- ---------------------------------------------------------------- server (singleton: at most one row, id = 1)
CREATE TABLE IF NOT EXISTS server (
  id           INTEGER PRIMARY KEY CHECK (id = 1),
  name         TEXT NOT NULL,
  port         INTEGER NOT NULL,
  security     TEXT NOT NULL,
  namespaces   TEXT NOT NULL,
  status       TEXT NOT NULL,
  error_text   TEXT,
  alarms       TEXT NOT NULL DEFAULT '{}',
  created_at   TEXT NOT NULL,
  updated_at   TEXT NOT NULL
);

-- ---------------------------------------------------------------- clients
CREATE TABLE IF NOT EXISTS clients (
  name         TEXT PRIMARY KEY,
  endpoint     TEXT NOT NULL,
  config       TEXT NOT NULL,
  status       TEXT NOT NULL,
  last_error   TEXT,
  managed      INTEGER NOT NULL DEFAULT 0,
  created_at   TEXT NOT NULL,
  updated_at   TEXT NOT NULL
);

-- ---------------------------------------------------------------- logs
CREATE TABLE IF NOT EXISTS logs (
  id           INTEGER PRIMARY KEY AUTOINCREMENT,
  target       TEXT NOT NULL,
  level        TEXT NOT NULL,
  message      TEXT NOT NULL,
  created_at   TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS logs_target_idx ON logs(target, id);

-- ---------------------------------------------------------------- history (node values)
CREATE TABLE IF NOT EXISTS node_history (
  id           INTEGER PRIMARY KEY AUTOINCREMENT,
  server_id    INTEGER NOT NULL,
  node_id      TEXT NOT NULL,
  value        TEXT NOT NULL,
  created_at   TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS node_history_server_idx ON node_history(server_id, node_id, id);
-- ---------------------------------------------------------------- server presets
CREATE TABLE IF NOT EXISTS server_presets (
  name         TEXT PRIMARY KEY,
  port         INTEGER NOT NULL,
  security     TEXT NOT NULL,
  namespaces   TEXT NOT NULL,
  alarms       TEXT NOT NULL,
  built_in     INTEGER NOT NULL DEFAULT 0,
  created_at   TEXT NOT NULL,
  updated_at   TEXT NOT NULL
);
