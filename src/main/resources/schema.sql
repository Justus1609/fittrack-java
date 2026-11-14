-- =====================================================================
-- FitTrack – Datenbankschema (SQLite)
--
-- Prinzip der Verschlüsselung:
--   * Spalten, die zum Suchen/Sortieren gebraucht werden (IDs, Datum, Typ,
--     Status), stehen im Klartext. Sie enthalten keine Gesundheitswerte.
--   * Alle Inhalte (Namen, Messwerte, Trainingsdetails, Mahlzeiten) liegen
--     in "*_enc"-Spalten, verschlüsselt mit AES-256-GCM.
--   * Passwörter werden mit scrypt gehasht (nicht umkehrbar).
-- =====================================================================

PRAGMA foreign_keys = ON;

-- ---------------------------------------------------------------------
-- Nutzer & Anmeldung
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS users (
  id            INTEGER PRIMARY KEY,
  email_hash    TEXT NOT NULL UNIQUE,      -- HMAC der E-Mail, nur für die Suche beim Login
  email_enc     TEXT NOT NULL,             -- E-Mail (verschlüsselt)
  password_hash TEXT NOT NULL,             -- scrypt-Hash
  profile_enc   TEXT NOT NULL,             -- Name, Geburtsdatum, Geschlecht, Größe, Aktivität, Ziel
  consent_at    TEXT NOT NULL,             -- Zeitpunkt der Einwilligung (DSGVO Art. 9)
  role          TEXT NOT NULL DEFAULT 'user',    -- user | admin
  ai_status     TEXT NOT NULL DEFAULT 'pending', -- pending | approved | rejected | revoked (Freigabe durch Admin)
  ai_status_at  TEXT,                      -- Zeitpunkt der letzten Admin-Entscheidung
  token_limit   INTEGER,                   -- eigenes Monatslimit (NULL = Standard aus .env)
  calendar_token_hash TEXT,                -- Kalender-Abo: HMAC des geheimen Abo-Tokens (NULL = kein Abo)
  calendar_created_at TEXT,
  totp_secret_enc TEXT,                    -- Zwei-Faktor-Anmeldung: TOTP-Geheimnis (verschlüsselt), NULL = nicht eingerichtet
  totp_enabled  INTEGER NOT NULL DEFAULT 0,
  created_at    TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ', 'now')),
  updated_at    TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ', 'now'))
);

CREATE TABLE IF NOT EXISTS sessions (
  token_hash   TEXT PRIMARY KEY,           -- SHA-256 des Cookie-Tokens (Token selbst wird nie gespeichert)
  user_id      INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  device       TEXT,                       -- Browser und System aus dem User-Agent, z. B. "Chrome · macOS"
  last_used_at TEXT,
  created_at   TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ', 'now')),
  expires_at   TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_sessions_user ON sessions(user_id);

-- Wiederherstellungscodes für "Passwort vergessen" (nur als HMAC gespeichert, jeder Code gilt einmal)
CREATE TABLE IF NOT EXISTS recovery_codes (
  id         INTEGER PRIMARY KEY,
  user_id    INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  code_hash  TEXT NOT NULL,
  used_at    TEXT,
  created_at TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ', 'now'))
);
CREATE INDEX IF NOT EXISTS idx_recovery_codes_user ON recovery_codes(user_id);

-- Zweiter Schritt der Anmeldung (Passwort war richtig, TOTP-Code steht noch aus), gültig 5 Minuten
CREATE TABLE IF NOT EXISTS login_challenges (
  token_hash TEXT PRIMARY KEY,
  user_id    INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  created_at TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ', 'now')),
  expires_at TEXT NOT NULL
);

-- Tägliche Kurzmeldung des Coaches, wenn sie von der KI formuliert wurde (ein Eintrag pro Tag spart Tokens)
CREATE TABLE IF NOT EXISTS daily_briefings (
  user_id    INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  date       TEXT NOT NULL,
  data_enc   TEXT NOT NULL,
  created_at TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ', 'now')),
  PRIMARY KEY (user_id, date)
);

CREATE TABLE IF NOT EXISTS user_settings (
  user_id    INTEGER PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
  dashboard  TEXT NOT NULL,                -- JSON: Widget-Layout (keine sensiblen Daten)
  updated_at TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ', 'now'))
);

-- ---------------------------------------------------------------------
-- Körperdaten (manuell oder aus Apple Health)
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS body_metrics (
  id         INTEGER PRIMARY KEY,
  user_id    INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  date       TEXT NOT NULL,                -- YYYY-MM-DD
  type       TEXT NOT NULL,                -- weight, body_fat, resting_hr, hrv, vo2max, sleep_hours, steps, active_kcal
  source     TEXT NOT NULL DEFAULT 'manual', -- manual | apple_health
  value_enc  TEXT NOT NULL,                -- Messwert (verschlüsselt)
  created_at TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ', 'now')),
  UNIQUE (user_id, type, date)
);

-- ---------------------------------------------------------------------
-- Trainingspläne & Einheiten
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS training_plans (
  id         INTEGER PRIMARY KEY,
  user_id    INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  goal_type  TEXT NOT NULL,                -- half, marathon, tri_sprint, … oder custom
  origin     TEXT NOT NULL,                -- manual | ai
  status     TEXT NOT NULL DEFAULT 'active', -- active | archived
  start_date TEXT NOT NULL,
  end_date   TEXT NOT NULL,
  event_date TEXT,                         -- Wettkampftermin (optional)
  data_enc   TEXT NOT NULL,                -- Titel, Beschreibung, Phasen, Parameter, Prüfergebnis
  created_at TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ', 'now')),
  updated_at TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ', 'now'))
);
CREATE INDEX IF NOT EXISTS idx_plans_user ON training_plans(user_id, status);

CREATE TABLE IF NOT EXISTS plan_sessions (
  id         INTEGER PRIMARY KEY,
  plan_id    INTEGER NOT NULL REFERENCES training_plans(id) ON DELETE CASCADE,
  user_id    INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  date       TEXT NOT NULL,
  sport      TEXT NOT NULL,
  status     TEXT NOT NULL DEFAULT 'planned', -- planned | done | skipped
  data_enc   TEXT NOT NULL,                -- Titel, Typ, Dauer, Distanz, Intensität, Ablauf
  created_at TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ', 'now')),
  updated_at TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ', 'now'))
);
CREATE INDEX IF NOT EXISTS idx_plan_sessions_plan ON plan_sessions(plan_id, date);
CREATE INDEX IF NOT EXISTS idx_plan_sessions_user ON plan_sessions(user_id, date);

-- Absolvierte Trainings (manuell, aus einem Plan abgehakt oder importiert)
CREATE TABLE IF NOT EXISTS workouts (
  id         INTEGER PRIMARY KEY,
  user_id    INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  date       TEXT NOT NULL,
  sport      TEXT NOT NULL,
  source     TEXT NOT NULL,                -- manual | plan | apple_health
  session_id INTEGER REFERENCES plan_sessions(id) ON DELETE SET NULL,
  import_key TEXT,                         -- verhindert doppelte Importe
  data_enc   TEXT NOT NULL,                -- Dauer, Distanz, kcal, Puls, Notiz
  created_at TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ', 'now'))
);
CREATE INDEX IF NOT EXISTS idx_workouts_user_date ON workouts(user_id, date);
CREATE UNIQUE INDEX IF NOT EXISTS idx_workouts_import ON workouts(user_id, import_key) WHERE import_key IS NOT NULL;

-- ---------------------------------------------------------------------
-- Ernährung
-- ---------------------------------------------------------------------
-- Öffentliche Lebensmitteldaten aus der Lebensmittel-API (nicht personenbezogen)
CREATE TABLE IF NOT EXISTS food_cache (
  provider    TEXT NOT NULL,
  provider_id TEXT NOT NULL,
  data        TEXT NOT NULL,               -- JSON
  fetched_at  TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ', 'now')),
  PRIMARY KEY (provider, provider_id)
);

-- Eigene Lebensmittel eines Nutzers
CREATE TABLE IF NOT EXISTS custom_foods (
  id         INTEGER PRIMARY KEY,
  user_id    INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  data_enc   TEXT NOT NULL,
  created_at TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ', 'now'))
);
CREATE INDEX IF NOT EXISTS idx_custom_foods_user ON custom_foods(user_id);

-- Ernährungstagebuch
CREATE TABLE IF NOT EXISTS food_log (
  id         INTEGER PRIMARY KEY,
  user_id    INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  date       TEXT NOT NULL,
  meal       TEXT NOT NULL,                -- breakfast | lunch | dinner | snack
  data_enc   TEXT NOT NULL,                -- Lebensmittel, Menge, Nährwerte
  created_at TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ', 'now'))
);
CREATE INDEX IF NOT EXISTS idx_food_log_user_date ON food_log(user_id, date);

CREATE TABLE IF NOT EXISTS meal_plans (
  id         INTEGER PRIMARY KEY,
  user_id    INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  start_date TEXT NOT NULL,
  end_date   TEXT NOT NULL,
  origin     TEXT NOT NULL,                -- ai
  data_enc   TEXT NOT NULL,
  created_at TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ', 'now'))
);
CREATE INDEX IF NOT EXISTS idx_meal_plans_user ON meal_plans(user_id, start_date);

-- ---------------------------------------------------------------------
-- KI-Nutzung: Anzahl Anfragen und verbrauchte Tokens (für Limits und Kosten)
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS ai_usage (
  id            INTEGER PRIMARY KEY,
  user_id       INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  kind          TEXT NOT NULL,             -- training_plan | meal_plan | chat
  model         TEXT,                      -- z. B. claude-sonnet-5 (NULL = ohne KI)
  input_tokens  INTEGER NOT NULL DEFAULT 0,
  output_tokens INTEGER NOT NULL DEFAULT 0,
  created_at    TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ', 'now'))
);
CREATE INDEX IF NOT EXISTS idx_ai_usage_user ON ai_usage(user_id, created_at);

-- ---------------------------------------------------------------------
-- Profilbild, Avatar und freigeschaltete Objekte
-- ---------------------------------------------------------------------
-- Hochgeladenes Profilbild (verschlüsselt wie alle Inhalte). Die Avatar-Einstellungen
-- (Hautfarbe, Frisur, Objekte, …) stehen im Profil des Nutzers (users.profile_enc).
CREATE TABLE IF NOT EXISTS profile_photos (
  user_id    INTEGER PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
  data_enc   TEXT NOT NULL,                -- Bildtyp und Bilddaten (Base64)
  updated_at TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ', 'now'))
);

-- Per Serie (Streak) freigeschaltete Avatar-Objekte. Einmal verdient, bleiben sie erhalten,
-- auch wenn die Serie später reißt. Admins haben unabhängig davon alle Objekte.
CREATE TABLE IF NOT EXISTS avatar_unlocks (
  user_id     INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  item_id     TEXT NOT NULL,               -- Schlüssel aus AvatarCatalog, z. B. cap
  unlocked_at TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ', 'now')),
  PRIMARY KEY (user_id, item_id)
);

-- ---------------------------------------------------------------------
-- Telegram: Essensplan zu den gewünschten Zeiten zuschicken
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS telegram_settings (
  user_id         INTEGER PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
  enabled         INTEGER NOT NULL DEFAULT 0, -- Nachrichten eingeschaltet
  times           TEXT NOT NULL,              -- JSON: Uhrzeit je Mahlzeit, z. B. {"breakfast":"07:30","snack":null} (keine sensiblen Daten)
  chat_enc        TEXT,                       -- verbundener Telegram-Chat (ID, Name), verschlüsselt. NULL = nicht verbunden
  chat_hash       TEXT,                       -- HMAC der Chat-ID, um eingehende Nachrichten (/stop) zuzuordnen
  link_code_hash  TEXT,                       -- HMAC des Verbindungscodes (der Code selbst steht nur im Link)
  link_expires_at TEXT,
  last_error      TEXT,                       -- letzte Ablehnung durch Telegram, z. B. Bot blockiert
  updated_at      TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ', 'now'))
);
CREATE INDEX IF NOT EXISTS idx_telegram_chat ON telegram_settings(chat_hash);

-- Was schon verschickt wurde: höchstens eine Nachricht pro Nutzer, Tag und Mahlzeit
CREATE TABLE IF NOT EXISTS telegram_deliveries (
  user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  date    TEXT NOT NULL,                      -- JJJJ-MM-TT
  meal    TEXT NOT NULL,                      -- breakfast, lunch, dinner, snack oder notice (Hinweis: kein Essensplan)
  sent_at TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ', 'now')),
  PRIMARY KEY (user_id, date, meal)
);

-- ---------------------------------------------------------------------
-- Trinken: Wasser, Kaffee, Tee … mit Menge, Koffein und Uhrzeit
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS drink_log (
  id         INTEGER PRIMARY KEY,
  user_id    INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  date       TEXT NOT NULL,                -- JJJJ-MM-TT
  data_enc   TEXT NOT NULL,                -- Getränk, Menge (ml), Koffein (mg), Uhrzeit (verschlüsselt)
  created_at TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ', 'now'))
);
CREATE INDEX IF NOT EXISTS idx_drink_log_user_date ON drink_log(user_id, date);
