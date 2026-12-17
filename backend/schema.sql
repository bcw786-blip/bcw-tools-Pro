-- BCW Tools Pro — Cloudflare D1 schema.
-- Apply:  wrangler d1 execute bcw-tools-pro --remote --file=./schema.sql
-- Safe to re-run: every statement uses IF NOT EXISTS / INSERT OR IGNORE.
-- No secrets are seeded here. Admin password/recovery hashes are written by
-- the one-time admin setup endpoint; the Brevo key is a Worker secret only.

PRAGMA foreign_keys = ON;

-- Users. status: unverified -> waiting (email verified) -> approved | blocked
CREATE TABLE IF NOT EXISTS users (
  id TEXT PRIMARY KEY,
  name TEXT NOT NULL,
  email TEXT NOT NULL UNIQUE,               -- stored lower-cased; new registrations Gmail-only
  whatsapp TEXT NOT NULL UNIQUE,            -- stored normalised, e.g. +923001234567
  gender TEXT CHECK (gender IN ('male', 'female', 'other')),
  -- required at registration since 2026-12-17; NULL for older users
  -- until they set it via POST /api/me/gender. On live databases the
  -- column is added additively by ensureUsersGenderColumn (db.js),
  -- since CREATE TABLE IF NOT EXISTS does not alter existing tables.
  password_hash TEXT NOT NULL,              -- pbkdf2-sha256$iterations$salt$hash
  status TEXT NOT NULL DEFAULT 'unverified'
    CHECK (status IN ('unverified', 'waiting', 'approved', 'blocked')),
  status_before_block TEXT,
  approval_requests_blocked INTEGER NOT NULL DEFAULT 0,
  -- 1 = admin team blocked this user from sending approval requests
  -- (name-change + community submissions); account still works.
  -- On live databases added additively by
  -- ensureUsersApprovalBlockedColumn (db.js).
  email_verified_at TEXT,
  approved_at TEXT,
  blocked_at TEXT,
  device_id TEXT,
  device_name TEXT NOT NULL DEFAULT '',
  device_company TEXT NOT NULL DEFAULT '',
  os TEXT NOT NULL DEFAULT '',
  os_version TEXT NOT NULL DEFAULT '',
  app_version TEXT NOT NULL DEFAULT '',
  language TEXT NOT NULL DEFAULT '',
  device_info TEXT NOT NULL DEFAULT '{}',   -- raw JSON from the client
  search_text TEXT NOT NULL DEFAULT '',     -- lower-cased fields, newline-joined (exact substring search)
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL,
  last_login_at TEXT,
  last_city TEXT NOT NULL DEFAULT '',
  last_region TEXT NOT NULL DEFAULT '',
  last_country TEXT NOT NULL DEFAULT '',
  location_timezone TEXT NOT NULL DEFAULT '',
  location_updated_at TEXT,
  user_city TEXT NOT NULL DEFAULT '',
  gps_city TEXT NOT NULL DEFAULT '',
  gps_lat REAL,
  gps_lng REAL
);
CREATE INDEX IF NOT EXISTS idx_users_status ON users (status, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_users_device ON users (device_id);
CREATE INDEX IF NOT EXISTS idx_users_created ON users (created_at DESC);


-- Admin team. Exactly one owner (created by the one-time setup, id
-- '__admin__'); the owner adds team admins inside BCW Admin afterwards.
-- role: owner | admin. status: active | disabled.
-- must_change_password = 1 while a team admin still has the temporary
-- password the owner gave them; they must set their own on first login.
CREATE TABLE IF NOT EXISTS admins (
  id TEXT PRIMARY KEY,
  email TEXT NOT NULL UNIQUE,               -- stored lower-cased
  password_hash TEXT NOT NULL,              -- pbkdf2-sha256$iterations$salt$hash
  recovery_key_hash TEXT,                   -- nullable; set by the admin themself
  role TEXT NOT NULL DEFAULT 'admin' CHECK (role IN ('owner', 'admin')),
  status TEXT NOT NULL DEFAULT 'active' CHECK (status IN ('active', 'disabled')),
  must_change_password INTEGER NOT NULL DEFAULT 0,
  created_at TEXT NOT NULL,
  created_by TEXT,
  last_login_at TEXT,
  permissions TEXT                          -- JSON per-admin rights; NULL = defaults, owner = all
);
CREATE INDEX IF NOT EXISTS idx_admins_role ON admins (role, status);

-- Bearer sessions. Only the SHA-256 of the token is stored.
-- user_id is a users.id, or an admins.id with role 'admin' (owner id '__admin__').
CREATE TABLE IF NOT EXISTS sessions (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL,
  role TEXT NOT NULL DEFAULT 'user' CHECK (role IN ('user', 'admin')),
  token_hash TEXT NOT NULL UNIQUE,
  user_agent TEXT NOT NULL DEFAULT '',
  created_at TEXT NOT NULL,
  expires_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_sessions_user ON sessions (user_id);
CREATE INDEX IF NOT EXISTS idx_sessions_expires ON sessions (expires_at);

-- 6-digit email verification codes (hashed, 15-minute expiry).
CREATE TABLE IF NOT EXISTS email_verifications (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL REFERENCES users (id) ON DELETE CASCADE,
  code_hash TEXT NOT NULL,
  attempts INTEGER NOT NULL DEFAULT 0,
  created_at TEXT NOT NULL,
  sent_at TEXT NOT NULL,
  expires_at TEXT NOT NULL,
  consumed_at TEXT
);
CREATE INDEX IF NOT EXISTS idx_email_verifications_user
  ON email_verifications (user_id, created_at DESC);

-- 6-digit password reset codes (hashed, 15-minute expiry).
CREATE TABLE IF NOT EXISTS password_resets (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL REFERENCES users (id) ON DELETE CASCADE,
  code_hash TEXT NOT NULL,
  attempts INTEGER NOT NULL DEFAULT 0,
  created_at TEXT NOT NULL,
  sent_at TEXT NOT NULL,
  expires_at TEXT NOT NULL,
  consumed_at TEXT
);
CREATE INDEX IF NOT EXISTS idx_password_resets_user
  ON password_resets (user_id, created_at DESC);

-- Audience visits. visit_date_pk is the calendar date in Pakistan time
-- (Asia/Karachi). Admin visits are never inserted.
CREATE TABLE IF NOT EXISTS visits (
  id TEXT PRIMARY KEY,
  user_id TEXT,
  device_id TEXT,
  device_name TEXT NOT NULL DEFAULT '',
  device_company TEXT NOT NULL DEFAULT '',
  os TEXT NOT NULL DEFAULT '',
  os_version TEXT NOT NULL DEFAULT '',
  app_version TEXT NOT NULL DEFAULT '',
  language TEXT NOT NULL DEFAULT '',
  path TEXT NOT NULL DEFAULT '',
  country TEXT NOT NULL DEFAULT '',
  city TEXT NOT NULL DEFAULT '',
  region TEXT NOT NULL DEFAULT '',
  visit_date_pk TEXT NOT NULL,
  visited_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_visits_date ON visits (visit_date_pk, visited_at DESC);
CREATE INDEX IF NOT EXISTS idx_visits_device ON visits (device_id);

-- Key/value settings: announcement, tool_visibility (JSON), allow_vpn
-- ("1"/"0", default off), app_version (JSON),
-- ota_manifest (JSON), admin_password_hash, admin_recovery_key_hash.
-- Hashes in here must never be returned by any endpoint.
CREATE TABLE IF NOT EXISTS settings (
  key TEXT PRIMARY KEY,
  value TEXT,
  updated_at TEXT NOT NULL
);

-- Audit trail for logins, blocks, recovery attempts, etc.
CREATE TABLE IF NOT EXISTS security_events (
  id TEXT PRIMARY KEY,
  type TEXT NOT NULL,
  user_id TEXT,
  ip TEXT NOT NULL DEFAULT '',
  detail TEXT NOT NULL DEFAULT '',
  created_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_security_events_created ON security_events (created_at DESC);
CREATE INDEX IF NOT EXISTS idx_security_events_type ON security_events (type, created_at DESC);

-- Synced notes for approved users.
CREATE TABLE IF NOT EXISTS notes (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL REFERENCES users (id) ON DELETE CASCADE,
  title TEXT NOT NULL DEFAULT 'Untitled note',
  body TEXT NOT NULL DEFAULT '',
  pinned INTEGER NOT NULL DEFAULT 0,
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_notes_user ON notes (user_id, updated_at DESC);

-- File metadata for approved users. Bytes stay on the device (or future R2);
-- this table syncs the listing: name, type, size, location.
CREATE TABLE IF NOT EXISTS files (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL REFERENCES users (id) ON DELETE CASCADE,
  name TEXT NOT NULL,
  mime_type TEXT NOT NULL DEFAULT '',
  size INTEGER NOT NULL DEFAULT 0,
  storage_key TEXT NOT NULL DEFAULT '',
  url TEXT NOT NULL DEFAULT '',
  tool TEXT NOT NULL DEFAULT '',
  metadata TEXT NOT NULL DEFAULT '{}',
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_files_user ON files (user_id, updated_at DESC);

-- Which tools approved users open/use (admin audience analytics).
CREATE TABLE IF NOT EXISTS tool_events (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL,
  tool TEXT NOT NULL,
  action TEXT NOT NULL DEFAULT 'open',
  created_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_tool_events_user ON tool_events (user_id, tool);
CREATE INDEX IF NOT EXISTS idx_tool_events_tool ON tool_events (tool, created_at DESC);

-- Fixed-window rate limiting (basic abuse brake).
CREATE TABLE IF NOT EXISTS rate_limits (
  key TEXT NOT NULL,
  window_start INTEGER NOT NULL,
  count INTEGER NOT NULL DEFAULT 0,
  PRIMARY KEY (key, window_start)
);

-- Non-secret defaults.
INSERT OR IGNORE INTO settings (key, value, updated_at) VALUES
  ('announcement', '', '1970-01-01T00:00:00.000Z'),
  ('tool_visibility', '{}', '1970-01-01T00:00:00.000Z'),
  ('allow_vpn', '0', '1970-01-01T00:00:00.000Z');

-- Text chat (2026-12-17): public chat for approved users + private
-- admin-team thread per user. Also created additively by chat.js.
CREATE TABLE IF NOT EXISTS chat_messages (
  seq INTEGER PRIMARY KEY AUTOINCREMENT,
  id TEXT NOT NULL UNIQUE,
  user_id TEXT NOT NULL,
  body TEXT NOT NULL,
  created_at TEXT NOT NULL,
  deleted_at TEXT,
  deleted_by TEXT
);
CREATE INDEX IF NOT EXISTS idx_chat_messages_user ON chat_messages (user_id, seq);

CREATE TABLE IF NOT EXISTS chat_mutes (
  user_id TEXT PRIMARY KEY,
  muted_by TEXT NOT NULL DEFAULT '',
  created_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS admin_thread_messages (
  seq INTEGER PRIMARY KEY AUTOINCREMENT,
  id TEXT NOT NULL UNIQUE,
  user_id TEXT NOT NULL,
  sender_type TEXT NOT NULL CHECK (sender_type IN ('user', 'admin')),
  sender_admin_id TEXT,
  sender_name TEXT NOT NULL DEFAULT '',
  body TEXT NOT NULL,
  created_at TEXT NOT NULL,
  read_by_admin_at TEXT,
  read_by_user_at TEXT
);
CREATE INDEX IF NOT EXISTS idx_admin_thread_user ON admin_thread_messages (user_id, seq);

-- Full-name change requests: user asks, admin approves/rejects.
CREATE TABLE IF NOT EXISTS name_change_requests (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL,
  old_name TEXT NOT NULL,
  new_name TEXT NOT NULL,
  status TEXT NOT NULL DEFAULT 'pending'
    CHECK (status IN ('pending', 'approved', 'rejected')),
  created_at TEXT NOT NULL,
  decided_at TEXT,
  decided_by TEXT
);
CREATE INDEX IF NOT EXISTS idx_name_change_status
  ON name_change_requests (status, created_at);

-- Community submissions: WhatsApp groups / YouTube channels submitted
-- by approved users, shown publicly only after admin approval
-- (communityModeration right). Also created additively by
-- ensureCommunityTable in db.js. Section modes live in settings as
-- community_whatsapp_mode / community_youtube_mode
-- (off = visible coming soon, the default; on; hidden).
CREATE TABLE IF NOT EXISTS community_submissions (
  id TEXT PRIMARY KEY,
  type TEXT NOT NULL CHECK (type IN ('whatsapp_group', 'youtube_channel')),
  submitted_name TEXT NOT NULL DEFAULT '',
  verified_name TEXT NOT NULL DEFAULT '',
  link TEXT NOT NULL,
  description TEXT NOT NULL DEFAULT '',
  approx_members INTEGER,
  members_as_of TEXT,
  status TEXT NOT NULL DEFAULT 'pending'
    CHECK (status IN ('pending', 'approved', 'rejected', 'removed')),
  user_id TEXT NOT NULL,
  created_at TEXT NOT NULL,
  reviewed_by TEXT,
  reviewed_at TEXT,
  fail_count INTEGER NOT NULL DEFAULT 0,
  last_checked_at TEXT,
  last_check_ok INTEGER
);
CREATE INDEX IF NOT EXISTS idx_community_status_type
  ON community_submissions (status, type, created_at);
CREATE INDEX IF NOT EXISTS idx_community_user_status
  ON community_submissions (user_id, status);
CREATE INDEX IF NOT EXISTS idx_community_link
  ON community_submissions (link);
INSERT OR IGNORE INTO settings (key, value, updated_at) VALUES
  ('community_whatsapp_mode', 'off', '1970-01-01T00:00:00.000Z'),
  ('community_youtube_mode', 'off', '1970-01-01T00:00:00.000Z');
