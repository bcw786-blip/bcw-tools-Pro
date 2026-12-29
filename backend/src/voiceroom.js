// BCW Live Voice Room (2026-12-18): ONE room ("main") for approved
// members, built on polling (no Durable Objects). Presence, mic
// seats, hand raises, room text chat, moderation, event mode,
// recording state and usage all live in D1 and are read through
// GET /api/voice-room/state (poll every few seconds) plus
// POST /api/voice-room/heartbeat, which returns the same state.
//
// Audio itself never touches D1: the Worker proxies SDP to the
// Cloudflare Realtime SFU using Worker secrets set by the owner:
//   REALTIME_SFU_APP_ID / REALTIME_SFU_SECRET  (SFU app)
//   TURN_KEY_ID / TURN_KEY_SECRET              (TURN key)
// Secrets are read from env only, never stored in D1, never returned
// to a client and never logged. When the SFU secrets are absent the
// room state/chat/seats still work and only the /rtc/* endpoints
// answer a plain "setup needed" error. When only TURN is absent,
// voice still connects with STUN and the state carries a setup
// warning (TURN is a relay fallback, not a hard requirement).
//
// Provider abstraction: voice_room_state.provider names the media
// provider ("cloudflare" today). PROVIDERS below is the seam for a
// second provider later: each provider implements createSession,
// publish, subscribe, renegotiate, closeTracks and iceServers with
// the same shapes, so the room logic and the native client contract
// do not change when another provider is added.
//
// Feature control: "live-voice-room" defaults OFF (coming soon) in
// db.js. Approved members are gated by it; an admin-token actor
// bypasses the gate so the owner can set up and test before launch.
// Admin rights (admin.js, team default OFF, owner always):
// voiceRoomModeration, voiceRoomEvent, voiceRoomRecording,
// voiceRoomHostGrant, voiceRoomSettings. Enforced here on the
// server on every admin endpoint, never only by hiding UI.
//
// Recording: the Admin phone records locally. The server only holds
// the recording state flag + the consent notice every client must
// announce/show while recording is active. No audio is uploaded.
import {
  ApiError, ok, readBody, cleanString, pick, nowIso, pakistanDate,
  bearerToken, sha256Hex,
} from "./util.js";
import {
  all, first, run, getSession, getUserById, rateLimit,
  logSecurityEvent, assertFeatureOn, getFeatureStates,
  featureAllowedForUser,
  getSetting, setSetting,
} from "./db.js";
import { requireApprovedUser } from "./auth.js";
import { requireAdmin, requirePermission, effectivePermissions,
  ensureAdminsTable, adminTagForUser, adminRoleForUser,
  tagLabelForRole }
  from "./admin.js";
import { notifyVoiceRoomReport, notifyUserApproval,
  schedulePush } from "./push.js";
import {
  assertAttachmentsAllowed, assertAttachSize,
  assertAndCountAttachDaily, validateAttachment, cleanContact,
  storeAttachment, attachmentDownload, attachmentOut,
  attachDurationFromRequest, byteRangeResponse,
  readAttachmentBytes,
  attachmentSummary, deleteAttachmentObject,
  ensureAttachColumns, cleanupOldAttachments,
} from "./attachments.js";

export const VOICE_ROOM_ID = "official";
export const OFFICIAL_ROOM_ID = "official";
export const CREATE_ROOM_FEATURE_KEY = "voice-room-create";
// True multi-room (owner phone-test fail 2026-12-29): every
// created/official/event room is isolated. The room id travels
// on a per-request scoped env clone (prototype = real env, so
// bindings/secrets resolve normally; the shared env object is
// never mutated, so concurrent rooms cannot leak into each
// other). All presence/seats/chat/RTC/host/ban/report queries
// below key on roomIdOf(env).
export function roomIdOf(env) {
  return (env && env.__bcwRoomId) || OFFICIAL_ROOM_ID;
}
export function scopedEnv(env, roomId) {
  const e = Object.create(env || {});
  e.__bcwRoomId = roomId || OFFICIAL_ROOM_ID;
  return e;
}
function requestRoomId(request) {
  try {
    const u = new URL(request.url);
    const q = u.searchParams.get("room")
      || u.searchParams.get("roomId");
    if (q) return q;
  } catch {}
  const h = request.headers
    && request.headers.get("x-bcw-room");
  return h || "";
}
async function scopedRequestEnv(request, env, forcedId) {
  await ensureVoiceRoomTables(env);
  const id = cleanString(forcedId || requestRoomId(request), 80)
    || OFFICIAL_ROOM_ID;
  if (!/^[A-Za-z0-9_-]{1,80}$/.test(id)) {
    throw new ApiError(400, "room_id_invalid", "Room not found.");
  }
  if (id !== OFFICIAL_ROOM_ID) {
    const reg = await first(env,
      "SELECT id FROM voice_rooms WHERE id = ?", id);
    if (!reg) throw new ApiError(404, "room_not_found",
      "That room was not found. It may have ended.");
  }
  return scopedEnv(env, id);
}
export const VOICE_FEATURE_KEY = "live-voice-room";
export const VOICE_CHAT_MAX_LENGTH = 1000;
// Presence is poll-based: no heartbeat/state poll for this long
// means the member is gone (seat released, presence removed).
export const PRESENCE_TTL_SECONDS = 60;
// A speaking flag older than this is shown as not speaking.
export const SPEAKING_FRESH_SECONDS = 15;
// Heartbeat deltas are capped so a long gap cannot inflate the
// spoke-seconds report or the usage estimate.
const MAX_HEARTBEAT_DELTA_SECONDS = 20;
export const DEFAULT_SEAT_COUNT = 8;
export const DEFAULT_IDLE_RELEASE_SECONDS = 180;
export const DEFAULT_IDLE_WARNING_SECONDS = 30;
export const DEFAULT_AUDIO_BITRATE_KBPS = 32;
export const DEFAULT_FREE_LIMIT_WARNING_PERCENT = 80;
// Cloudflare Realtime SFU free egress allowance used for the
// warning estimate only; Cloudflare billing stays authoritative.
export const FREE_EGRESS_LIMIT_GB = 1000;
export const RECORDING_NOTICE =
  "This live voice room is being recorded by the admin team. "
  + "By speaking here you agree to the recording. "
  + "یہ لائیو وائس روم ایڈمن ٹیم ریکارڈ کر رہی ہے۔ "
  + "یہاں بولنے سے آپ ریکارڈنگ پر رضامند سمجھے جائیں گے۔";
export const SETUP_NEEDED_MESSAGE =
  "Live voice is not set up on the server yet. "
  + "The room, seats and chat work, but voice needs the owner to "
  + "finish the server setup first. Please try again later. "
  + "لائیو آواز ابھی سرور پر تیار نہیں ہے۔ براہ کرم بعد میں دوبارہ کوشش کریں۔";

// ---------- Small helpers ----------

function boolVal(value) {
  return value === true || value === 1
    || ["1", "true", "yes", "on"].includes(
      String(value ?? "").trim().toLowerCase());
}

function intIn(value, min, max, fallback) {
  const n = Math.round(Number(value));
  if (!Number.isFinite(n)) return fallback;
  return Math.min(max, Math.max(min, n));
}

function parseIso(value) {
  const s = cleanString(value, 60);
  if (!s) return null;
  const d = new Date(s);
  return Number.isNaN(d.getTime()) ? undefined : d.toISOString();
}

function secondsSince(iso, nowMs = Date.now()) {
  const t = Date.parse(iso || "");
  if (!Number.isFinite(t)) return Infinity;
  return Math.max(0, (nowMs - t) / 1000);
}

function isAdminActorId(userId) {
  return String(userId || "").startsWith("admin:");
}

// ---------- Tables (additive; live D1 needs no manual migration) ----------

let voiceTablesReady = false;
export async function ensureVoiceRoomTables(env) {
  if (voiceTablesReady) return;
  await run(env, `CREATE TABLE IF NOT EXISTS voice_room_state (
    room_id TEXT PRIMARY KEY,
    provider TEXT NOT NULL DEFAULT 'cloudflare',
    title TEXT NOT NULL DEFAULT 'Live Voice Room',
    seat_count INTEGER NOT NULL DEFAULT ${DEFAULT_SEAT_COUNT},
    idle_release_seconds INTEGER NOT NULL
      DEFAULT ${DEFAULT_IDLE_RELEASE_SECONDS},
    idle_warning_seconds INTEGER NOT NULL
      DEFAULT ${DEFAULT_IDLE_WARNING_SECONDS},
    audio_bitrate_kbps INTEGER NOT NULL
      DEFAULT ${DEFAULT_AUDIO_BITRATE_KBPS},
    free_limit_warning_percent INTEGER NOT NULL
      DEFAULT ${DEFAULT_FREE_LIMIT_WARNING_PERCENT},
    event_enabled INTEGER NOT NULL DEFAULT 0,
    event_title TEXT NOT NULL DEFAULT '',
    event_starts_at TEXT,
    event_ends_at TEXT,
    recording_active INTEGER NOT NULL DEFAULT 0,
    recording_started_by TEXT,
    recording_started_at TEXT,
    updated_at TEXT NOT NULL,
    updated_by TEXT
  )`);
  await run(env, `CREATE TABLE IF NOT EXISTS voice_room_presence (
    room_id TEXT NOT NULL,
    user_id TEXT NOT NULL,
    name TEXT NOT NULL DEFAULT '',
    is_admin INTEGER NOT NULL DEFAULT 0,
    joined_at TEXT NOT NULL,
    last_seen_at TEXT NOT NULL,
    hand_raised_at TEXT,
    speaking INTEGER NOT NULL DEFAULT 0,
    last_speaking_at TEXT,
    sfu_session_id TEXT,
    sfu_session_at TEXT,
    notice TEXT NOT NULL DEFAULT '',
    PRIMARY KEY (room_id, user_id)
  )`);
  // One row per occupied mic seat. PRIMARY KEY (room, seat) plus
  // UNIQUE (room, user) is what makes seat claiming race-safe: two
  // members claiming the same seat at the same moment cannot both
  // insert, and one member can never hold two seats.
  await run(env, `CREATE TABLE IF NOT EXISTS voice_room_seats (
    room_id TEXT NOT NULL,
    seat_no INTEGER NOT NULL,
    user_id TEXT NOT NULL,
    claimed_at TEXT NOT NULL,
    last_spoke_at TEXT NOT NULL,
    mic_muted INTEGER NOT NULL DEFAULT 0,
    music_on INTEGER NOT NULL DEFAULT 0,
    published_mic INTEGER NOT NULL DEFAULT 0,
    published_music INTEGER NOT NULL DEFAULT 0,
    mic_session_id TEXT,
    PRIMARY KEY (room_id, seat_no),
    UNIQUE (room_id, user_id)
  )`);
  // One row per mic-seat hold, for the admin mic report (held
  // duration + actually-spoke seconds from heartbeat flags).
  await run(env, `CREATE TABLE IF NOT EXISTS voice_room_mic_sessions (
    id TEXT PRIMARY KEY,
    room_id TEXT NOT NULL,
    user_id TEXT NOT NULL,
    name TEXT NOT NULL DEFAULT '',
    seat_no INTEGER NOT NULL,
    started_at TEXT NOT NULL,
    ended_at TEXT,
    end_reason TEXT NOT NULL DEFAULT '',
    spoke_seconds REAL NOT NULL DEFAULT 0,
    last_heartbeat_at TEXT
  )`);
  await run(env, "CREATE INDEX IF NOT EXISTS idx_voice_mic_user "
    + "ON voice_room_mic_sessions (user_id, started_at)");
  await run(env, `CREATE TABLE IF NOT EXISTS voice_room_hosts (
    room_id TEXT NOT NULL,
    user_id TEXT NOT NULL,
    music_allowed INTEGER NOT NULL DEFAULT 0,
    granted_by TEXT NOT NULL DEFAULT '',
    granted_at TEXT NOT NULL,
    expires_at TEXT,
    PRIMARY KEY (room_id, user_id)
  )`);
  // kind: room (cannot enter), mic (cannot take a seat / publish),
  // mic_mute (seat allowed, mic forced muted), chat_mute (cannot
  // write room chat), kick (temporary room removal).
  // expires_at NULL = until an admin removes it.
  await run(env, `CREATE TABLE IF NOT EXISTS voice_room_bans (
    room_id TEXT NOT NULL,
    user_id TEXT NOT NULL,
    kind TEXT NOT NULL,
    reason TEXT NOT NULL DEFAULT '',
    banned_by TEXT NOT NULL DEFAULT '',
    created_at TEXT NOT NULL,
    expires_at TEXT,
    PRIMARY KEY (room_id, user_id, kind)
  )`);
  await run(env, `CREATE TABLE IF NOT EXISTS voice_room_messages (
    seq INTEGER PRIMARY KEY AUTOINCREMENT,
    id TEXT NOT NULL UNIQUE,
    room_id TEXT NOT NULL,
    user_id TEXT NOT NULL,
    name TEXT NOT NULL DEFAULT '',
    body TEXT NOT NULL,
    created_at TEXT NOT NULL,
    deleted_at TEXT,
    deleted_by TEXT
  )`);
  await run(env, "CREATE INDEX IF NOT EXISTS idx_voice_msg_room "
    + "ON voice_room_messages (room_id, seq)");
  await ensureAttachColumns(env, "voice_room_messages");
  await run(env, `CREATE TABLE IF NOT EXISTS voice_room_reports (
    id TEXT PRIMARY KEY,
    room_id TEXT NOT NULL,
    reporter_id TEXT NOT NULL,
    reporter_name TEXT NOT NULL DEFAULT '',
    target_user_id TEXT NOT NULL,
    target_name TEXT NOT NULL DEFAULT '',
    kind TEXT NOT NULL DEFAULT 'user',
    message_id TEXT,
    snapshot_body TEXT NOT NULL DEFAULT '',
    reason TEXT NOT NULL DEFAULT '',
    status TEXT NOT NULL DEFAULT 'open',
    created_at TEXT NOT NULL,
    read_by_admin_at TEXT,
    resolved_at TEXT,
    resolved_by TEXT
  )`);
  await run(env, "CREATE INDEX IF NOT EXISTS idx_voice_reports_status "
    + "ON voice_room_reports (status, created_at)");
  await run(env, `CREATE UNIQUE INDEX IF NOT EXISTS
    idx_voice_report_once ON voice_room_reports (reporter_id, message_id)
    WHERE message_id IS NOT NULL`);
  await run(env, `CREATE TABLE IF NOT EXISTS voice_room_usage_daily (
    date_pk TEXT NOT NULL,
    room_id TEXT NOT NULL,
    provider TEXT NOT NULL DEFAULT 'cloudflare',
    participant_seconds REAL NOT NULL DEFAULT 0,
    mic_seconds REAL NOT NULL DEFAULT 0,
    spoke_seconds REAL NOT NULL DEFAULT 0,
    egress_bytes_estimate REAL NOT NULL DEFAULT 0,
    peak_participants INTEGER NOT NULL DEFAULT 0,
    peak_seats INTEGER NOT NULL DEFAULT 0,
    joins INTEGER NOT NULL DEFAULT 0,
    messages INTEGER NOT NULL DEFAULT 0,
    updated_at TEXT NOT NULL,
    PRIMARY KEY (date_pk, room_id)
  )`);
  await run(env, `CREATE TABLE IF NOT EXISTS voice_room_event_requests (
    id TEXT PRIMARY KEY,
    room_id TEXT NOT NULL,
    user_id TEXT NOT NULL,
    user_name TEXT NOT NULL DEFAULT '',
    title TEXT NOT NULL,
    description TEXT NOT NULL DEFAULT '',
    starts_at TEXT NOT NULL,
    ends_at TEXT,
    status TEXT NOT NULL DEFAULT 'pending',
    decided_by TEXT,
    decided_at TEXT,
    created_at TEXT NOT NULL
  )`);
  // Temporary room moderators (owner order 2026-12-21): granted
  // by the Owner/Admin team to a member who is in the room now.
  // The row is presence-bound: leaving the room or going offline
  // (presence expiry in sweepRoom) deletes it, and the Owner/Admin
  // team can remove it at any time. That expiry is an internal
  // rule only; public UI and update notes never describe it.
  await run(env, `CREATE TABLE IF NOT EXISTS voice_room_moderators (
    room_id TEXT NOT NULL,
    user_id TEXT NOT NULL,
    granted_by TEXT NOT NULL DEFAULT '',
    granted_at TEXT NOT NULL,
    PRIMARY KEY (room_id, user_id)
  )`);
  // Member-created rooms (owner note: everyone can create a
  // room). Registry + host standing; see voiceRoomCreateRoom.
  await run(env, `CREATE TABLE IF NOT EXISTS voice_mic_requests (
    id TEXT PRIMARY KEY,
    room_id TEXT NOT NULL,
    user_id TEXT NOT NULL,
    name TEXT NOT NULL DEFAULT '',
    seat_no INTEGER,
    status TEXT NOT NULL DEFAULT 'pending',
    created_at TEXT NOT NULL,
    decided_at TEXT,
    decided_by TEXT
  )`);
  await run(env, `CREATE TABLE IF NOT EXISTS voice_rooms (
    id TEXT PRIMARY KEY,
    title TEXT NOT NULL,
    description TEXT NOT NULL DEFAULT '',
    host_user_id TEXT NOT NULL,
    host_name TEXT NOT NULL DEFAULT '',
    created_at TEXT NOT NULL
  )`);
  for (const col of [
      "visibility TEXT NOT NULL DEFAULT 'public'",
      "password_hash TEXT NOT NULL DEFAULT ''",
      "kind TEXT NOT NULL DEFAULT 'member'",
      "ended_at TEXT",
      // Event visibility (owner 2026-12-29 evening): an
      // approved event room exists for its host from approval,
      // but reaches the public list only when the host starts
      // it on the chosen date (started_at set then).
      "started_at TEXT"]) {
    await run(env,
      `ALTER TABLE voice_rooms ADD COLUMN ${col}`)
      .catch(() => {});
  }
  // Old permanent room ended (owner 2026-12-29): clear its
  // live presence/seats so nobody is left inside it; history
  // rows (messages/reports) stay for Admin records.
  for (const t of ["voice_room_presence", "voice_room_seats",
      "voice_room_hosts", "voice_room_moderators",
      "voice_mic_requests"]) {
    await run(env, `DELETE FROM ${t} WHERE room_id = 'main'`)
      .catch(() => {});
  }
  // Default 8 mics per room (owner 2026-12-29, was 12).
  // One-time move to 8; after this the Owner/Admin
  // seat-count setting is respected exactly.
  if ((await getSetting(env, "voice_seats_8_done", "")) !== "1") {
    await run(env,
      `UPDATE voice_room_state SET seat_count = 8
        WHERE room_id = ?`, OFFICIAL_ROOM_ID);
    await setSetting(env, "voice_seats_8_done", "1");
    await setSetting(env, "voice_seats_12_done", "1");
  }
  voiceTablesReady = true;
}

async function roomRow(env) {
  await ensureVoiceRoomTables(env);
  const id = roomIdOf(env);
  await run(env,
    `INSERT OR IGNORE INTO voice_room_state
       (room_id, title, seat_count, updated_at)
     VALUES (?, ?, 8, ?)`, id,
    id === OFFICIAL_ROOM_ID ? "Official room" : "Voice room",
    nowIso());
  return first(env,
    "SELECT * FROM voice_room_state WHERE room_id = ?", id);
}

// ---------- Actors (approved member OR admin token) ----------

/**
 * The room accepts two kinds of actor: an approved member (public
 * app token) and an admin (BCW Admin token, e.g. the owner joining
 * or recording from the Admin phone). An admin participant is shown
 * as "Admin team" -- the admin email is never exposed to members.
 */
async function requireRoomActor(request, env) {
  const session = await getSession(env, bearerToken(request));
  if (session && session.role === "admin") {
    const admin = await requireAdmin(request, env);
    return {
      kind: "admin", id: `admin:${admin.id}`, name: "Admin team",
      admin, permissions: effectivePermissions(admin),
    };
  }
  const { user } = await requireApprovedUser(request, env);
  // Admin-tagged member: own name + Admin tag, and listen access
  // while the room is closed for the public. NO room admin rights
  // come with the tag; full rights exist only for an Admin-panel
  // session (kind "admin" above). The tag's only other right is
  // auto-approving their own profile changes (profile.js).
  const adminRole = await adminRoleForUser(env, user.id)
    .catch(() => null);
  return { kind: "user", id: user.id, name: user.name || "Member",
    user, adminTag: Boolean(adminRole), adminRole };
}

async function assertRoomOpenFor(env, actor) {
  // Admin-panel actors: room always open, full rights.
  // Admin-tagged members (public app): may enter and listen while
  // the room is Off/Coming soon for the public, but mic use in
  // that closed state is Admin-app only (listenOnly, enforced in
  // assertCanTakeSeat and publish checks).
  // Ordinary members: plain coming-soon answer while off.
  if (actor.kind === "admin") return;
  // Per-member Member Permissions win over global/Admin/tester.
  if (await featureAllowedForUser(env, VOICE_FEATURE_KEY,
      actor.id)) return;
  const states = await getFeatureStates(env);
  if ((states[VOICE_FEATURE_KEY] || "off") === "on") {
    await assertFeatureOn(env, VOICE_FEATURE_KEY,
      "Live Voice Room", actor.id);
    return;
  }
  // Owner final order 2026-12-20: Owner/Admin-tagged members in
  // the public app (linked identity) have mic + music at all
  // times, even while the room is Off for ordinary members.
  if (actor.adminTag) {
    await assertFeatureOn(env, VOICE_FEATURE_KEY,
      "Live Voice Room", actor.id);
    return;
  }
  await assertFeatureOn(env, VOICE_FEATURE_KEY, "Live Voice Room", actor.id);
}

// ---------- Bans / hosts ----------

async function activeBan(env, userId, kind) {
  const row = await first(env,
    `SELECT * FROM voice_room_bans
      WHERE room_id = ? AND user_id = ? AND kind = ?`,
    roomIdOf(env), userId, kind);
  if (!row) return null;
  if (row.expires_at && row.expires_at <= nowIso()) {
    await run(env,
      `DELETE FROM voice_room_bans
        WHERE room_id = ? AND user_id = ? AND kind = ?`,
      roomIdOf(env), userId, kind);
    return null;
  }
  return row;
}

async function banMap(env, userId) {
  const out = {};
  for (const kind of ["room", "kick", "mic", "mic_mute", "chat_mute"]) {
    out[kind] = await activeBan(env, userId, kind);
  }
  return out;
}

async function hostRow(env, userId) {
  const row = await first(env,
    `SELECT * FROM voice_room_hosts WHERE room_id = ? AND user_id = ?`,
    roomIdOf(env), userId);
  if (!row) return null;
  if (row.expires_at && row.expires_at <= nowIso()) {
    await run(env,
      "DELETE FROM voice_room_hosts WHERE room_id = ? AND user_id = ?",
      roomIdOf(env), userId);
    return null;
  }
  return row;
}

async function moderatorRow(env, userId) {
  return first(env,
    `SELECT * FROM voice_room_moderators
      WHERE room_id = ? AND user_id = ?`, roomIdOf(env), userId);
}

async function clearModerator(env, userId) {
  await run(env,
    "DELETE FROM voice_room_moderators WHERE room_id = ? AND user_id = ?",
    roomIdOf(env), userId);
}

/**
 * Host standing for one actor. Admin actors are implicit hosts;
 * music for an admin actor needs the owner or one of the voice
 * rights that run the room (event / host grant / recording /
 * settings / moderation) -- a plain team admin without any voice
 * right can listen and talk on a seat but not play music.
 */
export async function musicMembersAllowed(env) {
  // Ordinary-member music: Admin/Owner backend switch, default OFF.
  return (await getSetting(env, "voice_music_members", "off")) === "on";
}

/** Admin mic seat counted in the seated total? Default NO:
 *  admin mics (seat_no >= 1000) never take a member seat and
 *  are not counted unless the Owner/Admin turns this on. */
/** Official room mic requests allowed? Owner-host control,
 *  default ON. Public-room hosts cannot disable mic requests
 *  fully: outside the Official room requests always work. */
export async function officialMicRequestsAllowed(env) {
  return (await getSetting(env,
    "voice_official_mic_requests", "on")) === "on";
}

/** Owner default mic for Admin panel: when On, Admin panel
 *  gets a Take mic button; when Off Admin panel is listener
 *  only and seat is taken from the public app. Owner always
 *  has Take mic in every room. Default Off. */
export async function adminDefaultMic(env) {
  return (await getSetting(env,
    "voice_admin_default_mic", "off")) === "on";
}

export async function adminSeatCounted(env) {
  return (await getSetting(env, "voice_admin_seat_counted", "off"))
    === "on";
}

async function hostStanding(env, actor) {
  // Owner final order 2026-12-20: music ON. Owner/Admin always
  // (Admin app directly, or public app with linked Admin tag),
  // event hosts with music grant always, ordinary members only
  // when the Admin/Owner switch is on (default off).
  if (actor.kind === "admin") {
    return { isHost: true, musicAllowed: true, host: null };
  }
  if (actor.adminRole === "owner") {
    return { isHost: true, musicAllowed: true, host: null };
  }
  if (actor.adminTag && roomIdOf(env) === OFFICIAL_ROOM_ID) {
    return { isHost: true, musicAllowed: true, host: null };
  }
  // Creator is host of their own room (transfer updates
  // voice_rooms.host_user_id, so this follows the transfer).
  const reg = await first(env,
    "SELECT host_user_id FROM voice_rooms WHERE id = ?",
    roomIdOf(env)).catch(() => null);
  if (reg && reg.host_user_id === actor.id) {
    return { isHost: true, musicAllowed: true, host: null,
      creator: true };
  }
  const host = await hostRow(env, actor.id);
  const granted = Boolean(host && host.music_allowed);
  return {
    isHost: Boolean(host),
    musicAllowed: granted || await musicMembersAllowed(env),
    host,
  };
}

// ---------- Event / recording state ----------

function eventState(room, nowMs = Date.now()) {
  const enabled = Boolean(room.event_enabled);
  const startsAt = room.event_starts_at || null;
  const endsAt = room.event_ends_at || null;
  const started = !startsAt || Date.parse(startsAt) <= nowMs;
  const ended = Boolean(endsAt) && Date.parse(endsAt) <= nowMs;
  return {
    enabled,
    active: enabled && started && !ended,
    scheduled: enabled && !started && !ended,
    ended: enabled && ended,
    title: room.event_title || "",
    startsAt, endsAt,
  };
}

function recordingState(room, nowMs = Date.now()) {
  // A forgotten recording flag clears itself after 12 hours so
  // members are never told "recording" forever by mistake.
  const startedAt = room.recording_started_at || null;
  const stale = startedAt
    && nowMs - Date.parse(startedAt) > 12 * 3600_000;
  const active = Boolean(room.recording_active) && !stale;
  return {
    active,
    startedAt: active ? startedAt : null,
    notice: RECORDING_NOTICE,
  };
}

// ---------- Seat release / sweeps ----------

async function closeMicSession(env, micSessionId, reason) {
  if (!micSessionId) return;
  await run(env,
    `UPDATE voice_room_mic_sessions
        SET ended_at = ?, end_reason = ?
      WHERE id = ? AND ended_at IS NULL`,
    nowIso(), reason, micSessionId);
}

/** Release one seat row (closes its mic-report session). */
async function releaseSeatRow(env, seat, reason, notice = "") {
  await closeMicSession(env, seat.mic_session_id, reason);
  await run(env,
    "DELETE FROM voice_room_seats WHERE room_id = ? AND seat_no = ?",
    roomIdOf(env), seat.seat_no);
  if (notice) {
    await run(env,
      `UPDATE voice_room_presence SET notice = ?, speaking = 0
        WHERE room_id = ? AND user_id = ?`,
      notice, roomIdOf(env), seat.user_id);
  }
}

async function seatOf(env, userId) {
  return first(env,
    "SELECT * FROM voice_room_seats WHERE room_id = ? AND user_id = ?",
    roomIdOf(env), userId);
}

async function presenceOf(env, userId) {
  return first(env,
    "SELECT * FROM voice_room_presence WHERE room_id = ? AND user_id = ?",
    roomIdOf(env), userId);
}

/**
 * Lazy housekeeping run on state/heartbeat/join/claim and admin
 * reads (polling architecture, no cron/DO): expired presence is
 * removed with its seat, idle mics are auto-released after the
 * admin-set silence limit, and when an event becomes active any
 * non-host seat is released (only granted hosts keep mic/music).
 */
async function sweepRoom(env, room) {
  const nowMs = Date.now();
  const event = eventState(room, nowMs);
  const presences = await all(env,
    "SELECT * FROM voice_room_presence WHERE room_id = ?", roomIdOf(env));
  const seats = await all(env,
    "SELECT * FROM voice_room_seats WHERE room_id = ?", roomIdOf(env));
  const seatByUser = new Map(seats.map((s) => [s.user_id, s]));
  for (const p of presences) {
    if (secondsSince(p.last_seen_at, nowMs) > PRESENCE_TTL_SECONDS) {
      const seat = seatByUser.get(p.user_id);
      if (seat) await releaseSeatRow(env, seat, "disconnected");
      await run(env,
        "DELETE FROM voice_room_presence WHERE room_id = ? AND user_id = ?",
        roomIdOf(env), p.user_id);
      seatByUser.delete(p.user_id);
    }
  }
  // Moderation is presence-bound: anyone no longer present
  // (left, kicked, or presence expired above) stops being a
  // moderator at once.
  const presentIds = new Set(
    presences.filter((p) =>
      secondsSince(p.last_seen_at, nowMs) <= PRESENCE_TTL_SECONDS)
      .map((p) => p.user_id));
  const moderators = await all(env,
    "SELECT user_id FROM voice_room_moderators WHERE room_id = ?",
    roomIdOf(env));
  for (const m of moderators) {
    if (!presentIds.has(m.user_id)) {
      await clearModerator(env, m.user_id);
    }
  }
  for (const seat of [...seatByUser.values()]) {
    // Admin mics live at seat_no >= 1000, outside the member seat
    // count: the seat-count cleanup and the silence auto-release
    // must never remove them (speaking detection may be off, so
    // last_spoke_at does not move). Presence TTL above still
    // cleans up a disconnected admin.
    if (seat.seat_no >= 1000) continue;
    if (seat.seat_no > room.seat_count) {
      await releaseSeatRow(env, seat, "seat_removed",
        "Your mic seat was removed by the admin team. "
        + "آپ کی مائیک سیٹ ایڈمن ٹیم نے ختم کر دی ہے۔");
      continue;
    }
    if (event.active && !isAdminActorId(seat.user_id)) {
      const host = await hostRow(env, seat.user_id);
      if (!host) {
        await releaseSeatRow(env, seat, "event_started",
          "The event has started. Only granted hosts can use the mic "
          + "during the event. ایونٹ شروع ہو گیا ہے۔ ایونٹ کے دوران "
          + "صرف مقررہ میزبان مائیک استعمال کر سکتے ہیں۔");
        continue;
      }
    }
    const idleFor = secondsSince(seat.last_spoke_at, nowMs);
    if (idleFor > room.idle_release_seconds) {
      await releaseSeatRow(env, seat, "idle",
        "Your mic seat was released because the mic was silent for "
        + "a long time. You can take a seat again when you want to "
        + "speak. خاموشی کی وجہ سے آپ کی مائیک سیٹ خالی کر دی گئی ہے۔ "
        + "بولنا ہو تو دوبارہ سیٹ لے سکتے ہیں۔");
    }
  }
  // Empty room auto-ends (owner 2026-12-29): when nobody
  // is present, the Official/event room ends by itself and
  // must be recreated; mic requests are cleared.
  // Grace: a just-created Official/event room is empty
  // until the Owner/host joins; never sweep it in its
  // first 15 minutes.
  let emptyGrace = false;
  if (presentIds.size === 0 && event.enabled) {
    const reg = await first(env,
      "SELECT created_at, started_at FROM voice_rooms "
      + "WHERE id = ?", roomIdOf(env)).catch(() => null);
    const since = Date.parse(reg?.started_at
      || reg?.created_at || "");
    emptyGrace = Number.isFinite(since)
      && nowMs - since < 15 * 60_000;
  }
  if (presentIds.size === 0 && event.enabled && !emptyGrace) {
    await run(env,
      `UPDATE voice_room_state SET event_enabled = 0,
          recording_active = 0, updated_at = ?
        WHERE room_id = ?`, nowIso(), roomIdOf(env));
    room.event_enabled = 0;
    room.recording_active = 0;
    await run(env, "DELETE FROM voice_rooms WHERE id = ?",
      roomIdOf(env)).catch(() => {});
    await run(env,
      `UPDATE voice_mic_requests SET status = 'rejected',
          decided_at = ?
        WHERE room_id = ? AND status = 'pending'`,
      nowIso(), roomIdOf(env)).catch(() => {});
    await run(env,
      `DELETE FROM voice_room_bans
        WHERE room_id = ? AND kind = 'kick'`,
      roomIdOf(env));
  }
  // Expired event / recording flags tidy themselves.
  if (event.ended) {
    await run(env,
      `UPDATE voice_room_state SET event_enabled = 0, updated_at = ?
        WHERE room_id = ?`, nowIso(), roomIdOf(env));
    room.event_enabled = 0;
  }
  if (room.recording_active
      && !recordingState(room, nowMs).active) {
    await run(env,
      `UPDATE voice_room_state SET recording_active = 0,
         recording_started_by = NULL, recording_started_at = NULL,
         updated_at = ? WHERE room_id = ?`,
      nowIso(), roomIdOf(env));
    room.recording_active = 0;
    room.recording_started_at = null;
  }
}

// ---------- Usage (daily counters + egress estimate) ----------

async function addUsage(env, room, delta = {}) {
  const now = nowIso();
  await run(env,
    `INSERT INTO voice_room_usage_daily
       (date_pk, room_id, provider, participant_seconds, mic_seconds,
        spoke_seconds, egress_bytes_estimate, peak_participants,
        peak_seats, joins, messages, updated_at)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
     ON CONFLICT(date_pk, room_id) DO UPDATE SET
       provider = excluded.provider,
       participant_seconds = participant_seconds
         + excluded.participant_seconds,
       mic_seconds = mic_seconds + excluded.mic_seconds,
       spoke_seconds = spoke_seconds + excluded.spoke_seconds,
       egress_bytes_estimate = egress_bytes_estimate
         + excluded.egress_bytes_estimate,
       peak_participants = MAX(peak_participants,
         excluded.peak_participants),
       peak_seats = MAX(peak_seats, excluded.peak_seats),
       joins = joins + excluded.joins,
       messages = messages + excluded.messages,
       updated_at = excluded.updated_at`,
    pakistanDate(), roomIdOf(env), room.provider || "cloudflare",
    delta.participantSeconds || 0, delta.micSeconds || 0,
    delta.spokeSeconds || 0, delta.egressBytes || 0,
    delta.peakParticipants || 0, delta.peakSeats || 0,
    delta.joins || 0, delta.messages || 0, now);
}

function usageOut(row) {
  if (!row) {
    return {
      datePk: pakistanDate(), provider: "cloudflare",
      participantSeconds: 0, micSeconds: 0, spokeSeconds: 0,
      egressBytesEstimate: 0, egressGBEstimate: 0,
      peakParticipants: 0, peakSeats: 0, joins: 0, messages: 0,
    };
  }
  const egress = Number(row.egress_bytes_estimate) || 0;
  return {
    datePk: row.date_pk, provider: row.provider,
    participantSeconds: Math.round(row.participant_seconds || 0),
    micSeconds: Math.round(row.mic_seconds || 0),
    spokeSeconds: Math.round(row.spoke_seconds || 0),
    egressBytesEstimate: Math.round(egress),
    egressGBEstimate: Math.round((egress / 1e9) * 1000) / 1000,
    peakParticipants: row.peak_participants || 0,
    peakSeats: row.peak_seats || 0,
    joins: row.joins || 0, messages: row.messages || 0,
  };
}

async function usageSummary(env, room, days = 30) {
  await ensureVoiceRoomTables(env);
  const today = pakistanDate();
  const monthPrefix = today.slice(0, 7);
  const rows = await all(env,
    `SELECT * FROM voice_room_usage_daily
      WHERE room_id = ? ORDER BY date_pk DESC LIMIT ?`,
    roomIdOf(env), Math.min(366, Math.max(1, days)));
  const month = await first(env,
    `SELECT COALESCE(SUM(participant_seconds), 0) AS participant_seconds,
       COALESCE(SUM(mic_seconds), 0) AS mic_seconds,
       COALESCE(SUM(spoke_seconds), 0) AS spoke_seconds,
       COALESCE(SUM(egress_bytes_estimate), 0) AS egress_bytes_estimate,
       COALESCE(SUM(joins), 0) AS joins,
       COALESCE(SUM(messages), 0) AS messages
     FROM voice_room_usage_daily
     WHERE room_id = ? AND date_pk LIKE ?`,
    roomIdOf(env), `${monthPrefix}-%`);
  const egressGB = (Number(month?.egress_bytes_estimate) || 0) / 1e9;
  const percent = Math.round(
    (egressGB / FREE_EGRESS_LIMIT_GB) * 1000) / 10;
  const threshold = room.free_limit_warning_percent
    ?? DEFAULT_FREE_LIMIT_WARNING_PERCENT;
  return {
    today: usageOut(rows.find((r) => r.date_pk === today) || null),
    month: {
      monthPk: monthPrefix,
      participantSeconds: Math.round(month?.participant_seconds || 0),
      micSeconds: Math.round(month?.mic_seconds || 0),
      spokeSeconds: Math.round(month?.spoke_seconds || 0),
      egressBytesEstimate:
        Math.round(Number(month?.egress_bytes_estimate) || 0),
      egressGBEstimate: Math.round(egressGB * 1000) / 1000,
      freeLimitGB: FREE_EGRESS_LIMIT_GB,
      percentOfFreeLimit: percent,
      warningThresholdPercent: threshold,
      warning: percent >= threshold,
      joins: month?.joins || 0, messages: month?.messages || 0,
    },
    daily: rows.map(usageOut),
    estimateNote:
      "Estimate only: heartbeat time multiplied by speaking "
      + "publishers and the configured audio bitrate. Cloudflare "
      + "billing is the authoritative figure.",
  };
}

// ---------- Provider seam (Cloudflare Realtime SFU + TURN) ----------

function sfuConfigured(env) {
  return Boolean(cleanString(env.REALTIME_SFU_APP_ID, 200)
    && cleanString(env.REALTIME_SFU_SECRET, 500));
}
function turnConfigured(env) {
  return Boolean(cleanString(env.TURN_KEY_ID, 200)
    && cleanString(env.TURN_KEY_SECRET, 500));
}
/** Names only (never values), for the Admin setup view. */
function missingSecretNames(env) {
  const missing = [];
  if (!cleanString(env.REALTIME_SFU_APP_ID, 200)) {
    missing.push("REALTIME_SFU_APP_ID");
  }
  if (!cleanString(env.REALTIME_SFU_SECRET, 500)) {
    missing.push("REALTIME_SFU_SECRET");
  }
  if (!cleanString(env.TURN_KEY_ID, 200)) missing.push("TURN_KEY_ID");
  if (!cleanString(env.TURN_KEY_SECRET, 500)) {
    missing.push("TURN_KEY_SECRET");
  }
  return missing;
}

function assertSfuConfigured(env) {
  if (!sfuConfigured(env)) {
    throw new ApiError(503, "voice_setup_needed", SETUP_NEEDED_MESSAGE,
      { setupNeeded: true, provider: "cloudflare" });
  }
}

async function providerFetch(env, path, { method = "POST", body } = {}) {
  assertSfuConfigured(env);
  const appId = encodeURIComponent(
    cleanString(env.REALTIME_SFU_APP_ID, 200));
  let res;
  try {
    res = await fetch(
      `https://rtc.live.cloudflare.com/v1/apps/${appId}${path}`, {
        method,
        headers: {
          authorization: `Bearer ${env.REALTIME_SFU_SECRET}`,
          ...(body !== undefined
            ? { "content-type": "application/json" } : {}),
        },
        ...(body !== undefined ? { body: JSON.stringify(body) } : {}),
        signal: AbortSignal.timeout(8_000),
      });
  } catch {
    throw new ApiError(502, "voice_provider_error",
      "The voice service could not be reached. Please try again. "
      + "آواز کی سروس سے رابطہ نہیں ہو سکا۔ دوبارہ کوشش کریں۔");
  }
  const text = await res.text().catch(() => "");
  let data = null;
  try { data = text ? JSON.parse(text) : {}; } catch { data = null; }
  if (!res.ok) {
    // Log status/code only: never SDP, never secrets.
    console.error("voice_provider_error", res.status,
      data?.errorCode || "");
    if (res.status === 410) {
      throw new ApiError(410, "voice_session_expired",
        "The voice connection expired. Please reconnect. "
        + "آواز کا رابطہ ختم ہو گیا ہے۔ دوبارہ جوڑیں۔",
        { providerStatus: res.status });
    }
    throw new ApiError(502, "voice_provider_error",
      "The voice service returned an error. Please try again. "
      + "آواز کی سروس میں خرابی آئی ہے۔ دوبارہ کوشش کریں۔",
      { providerStatus: res.status,
        providerErrorCode: data?.errorCode || "" });
  }
  return data || {};
}

const PROVIDERS = {
  cloudflare: {
    async createSession(env) {
      const data = await providerFetch(env, "/sessions/new");
      if (!data.sessionId) {
        throw new ApiError(502, "voice_provider_error",
          "The voice service returned an error. Please try again.");
      }
      return { sessionId: String(data.sessionId) };
    },
    publish(env, sessionId, sessionDescription, tracks) {
      return providerFetch(env,
        `/sessions/${encodeURIComponent(sessionId)}/tracks/new`,
        { body: { sessionDescription, tracks } });
    },
    subscribe(env, sessionId, tracks) {
      return providerFetch(env,
        `/sessions/${encodeURIComponent(sessionId)}/tracks/new`,
        { body: { tracks } });
    },
    renegotiate(env, sessionId, sessionDescription) {
      return providerFetch(env,
        `/sessions/${encodeURIComponent(sessionId)}/renegotiate`,
        { method: "PUT", body: { sessionDescription } });
    },
    closeTracks(env, sessionId, tracks) {
      return providerFetch(env,
        `/sessions/${encodeURIComponent(sessionId)}/tracks/close`,
        { method: "PUT", body: { tracks, force: true } });
    },
    async iceServers(env, actor) {
      const stun = [{ urls: ["stun:stun.cloudflare.com:3478"] }];
      if (!turnConfigured(env)) {
        return { iceServers: stun, turnConfigured: false };
      }
      let res;
      try {
        res = await fetch(
          "https://rtc.live.cloudflare.com/v1/turn/keys/"
          + `${encodeURIComponent(cleanString(env.TURN_KEY_ID, 200))}`
          + "/credentials/generate-ice-servers", {
            method: "POST",
            headers: {
              authorization: `Bearer ${env.TURN_KEY_SECRET}`,
              "content-type": "application/json",
            },
            body: JSON.stringify({
              ttl: 14_400, // 4 hours, refreshed by the client
              customIdentifier: String(actor.id)
                .replace(/[^A-Za-z0-9_-]/g, "-").slice(0, 32),
            }),
            signal: AbortSignal.timeout(8_000),
          });
      } catch {
        return { iceServers: stun, turnConfigured: false };
      }
      const data = await res.json().catch(() => null);
      if (!res.ok || !data) {
        console.error("voice_turn_error", res.status);
        return { iceServers: stun, turnConfigured: false };
      }
      // generate-ice-servers returns an array; the older generate
      // shape is one object. Normalise both to an array.
      const raw = data.iceServers;
      const list = Array.isArray(raw) ? raw
        : raw && typeof raw === "object" ? [raw] : [];
      const iceServers = list
        .filter((s) => s && (s.urls || s.url))
        .map((s) => ({
          urls: Array.isArray(s.urls) ? s.urls : [s.urls || s.url],
          ...(s.username ? { username: s.username } : {}),
          ...(s.credential ? { credential: s.credential } : {}),
        }));
      return {
        iceServers: iceServers.length ? iceServers : stun,
        turnConfigured: iceServers.length > 0,
      };
    },
  },
};

function providerFor(room) {
  const provider = PROVIDERS[room.provider || "cloudflare"];
  if (!provider) {
    throw new ApiError(503, "voice_setup_needed", SETUP_NEEDED_MESSAGE,
      { setupNeeded: true, provider: room.provider || "" });
  }
  return provider;
}

function rtcStatus(env, room) {
  const configured = sfuConfigured(env);
  const turn = turnConfigured(env);
  return {
    provider: room.provider || "cloudflare",
    configured,
    turnConfigured: turn,
    setupNeeded: !configured,
    message: !configured ? SETUP_NEEDED_MESSAGE
      : !turn
        ? "Voice is ready. Some networks may not connect yet."
        : "",
  };
}

// ---------- Shared RTC provider seam (Live Studio guests) ----------
// livestudio.js guest sessions reuse THIS provider (same
// Cloudflare account, same SFU app + TURN key, same shared
// first-1000-GB/month free egress) instead of duplicating the
// SDP proxy. Only these narrow helpers are exported: secret
// values never leave this module, and callers get configured /
// setup-needed status plus names of missing secrets only.

export function rtcSfuConfigured(env) {
  return sfuConfigured(env);
}
export function rtcTurnConfigured(env) {
  return turnConfigured(env);
}
export function rtcMissingSecretNames(env) {
  return missingSecretNames(env);
}
export function rtcAssertSfuConfigured(env) {
  assertSfuConfigured(env);
}
/** The one media provider object (createSession / publish /
 *  subscribe / renegotiate / closeTracks / iceServers). */
export function rtcProvider() {
  return PROVIDERS.cloudflare;
}
export function rtcStatusOut(env) {
  return rtcStatus(env, { provider: "cloudflare" });
}

/**
 * Shared monthly egress estimate across BOTH consumers of the
 * one Cloudflare allowance: the Live Voice Room
 * (voice_room_usage_daily) and Live Studio guest sessions
 * (live_studio_usage_daily, written by livestudio.js; absent
 * until the first guest session, counted as zero). Estimate
 * only -- Cloudflare billing stays authoritative.
 */
export async function sharedRtcUsageMonth(env) {
  await ensureVoiceRoomTables(env);
  const monthPrefix = pakistanDate().slice(0, 7);
  const voice = await first(env,
    `SELECT COALESCE(SUM(egress_bytes_estimate), 0) AS bytes
       FROM voice_room_usage_daily WHERE date_pk LIKE ?`,
    `${monthPrefix}-%`);
  let guestBytes = 0;
  try {
    const guest = await first(env,
      `SELECT COALESCE(SUM(egress_bytes_estimate), 0) AS bytes
         FROM live_studio_usage_daily WHERE date_pk LIKE ?`,
      `${monthPrefix}-%`);
    guestBytes = Number(guest?.bytes) || 0;
  } catch { guestBytes = 0; }
  const voiceBytes = Number(voice?.bytes) || 0;
  const monthBytes = voiceBytes + guestBytes;
  return {
    monthPk: monthPrefix,
    voiceRoomBytesEstimate: Math.round(voiceBytes),
    liveStudioGuestBytesEstimate: Math.round(guestBytes),
    monthBytesEstimate: Math.round(monthBytes),
    monthGb: Math.round((monthBytes / 1e9) * 1000) / 1000,
    freeLimitGb: FREE_EGRESS_LIMIT_GB,
  };
}

// ---------- Room state (the polling contract) ----------

async function buildState(env, room, actor) {
  const nowMs = Date.now();
  const event = eventState(room, nowMs);
  const presences = await all(env,
    `SELECT * FROM voice_room_presence WHERE room_id = ?
      ORDER BY joined_at ASC`, roomIdOf(env));
  const seats = await all(env,
    `SELECT * FROM voice_room_seats WHERE room_id = ?
      ORDER BY seat_no ASC`, roomIdOf(env));
  const hosts = await all(env,
    `SELECT * FROM voice_room_hosts WHERE room_id = ?
       AND (expires_at IS NULL OR expires_at > ?)`,
    roomIdOf(env), nowIso());
  // Admin-tagged members (owner-confirmed identity link, tag ON):
  // shown as own name plus Admin tag, name never replaced.
  await ensureAdminsTable(env);
  const taggedRows = await all(env,
    `SELECT a.linked_user_id AS user_id, a.role AS role FROM admins a
     JOIN users u ON u.id = a.linked_user_id
     WHERE a.status = 'active' AND a.show_admin_tag = 1
       AND a.identity_confirmed_at IS NOT NULL
          AND u.email_verified_at IS NOT NULL`);
  const taggedUsers = new Map(taggedRows.map((r) =>
    [r.user_id, r.role === "owner" ? "owner" : "admin"]));
  const hostByUser = new Map(hosts.map((h) => [h.user_id, h]));
  const moderatorRows = await all(env,
    "SELECT user_id FROM voice_room_moderators WHERE room_id = ?",
    roomIdOf(env));
  const moderatorIds = new Set(moderatorRows.map((m) => m.user_id));
  const presenceByUser = new Map(presences.map((p) => [p.user_id, p]));
  const seatByUser = new Map(seats.map((s) => [s.user_id, s]));
  const speakingOf = (p) => Boolean(p && p.speaking
    && secondsSince(p.last_speaking_at, nowMs)
      <= SPEAKING_FRESH_SECONDS);
  const idleOf = (seat) => {
    if (seat.seat_no >= 1000) {
      return { idleSecondsRemaining: null, idleWarning: false };
    }
    const remaining = Math.max(0, Math.round(
      room.idle_release_seconds
        - secondsSince(seat.last_spoke_at, nowMs)));
    return {
      idleSecondsRemaining: remaining,
      idleWarning: remaining <= room.idle_warning_seconds,
    };
  };
  // Admin/Owner from Admin panel: hidden in the listener
  // list for everyone else, but sees the full list. Public
  // app presence is normal/visible.
  const registryHostId = (await first(env,
    "SELECT host_user_id FROM voice_rooms WHERE id = ?",
    roomIdOf(env)).catch(() => null))?.host_user_id || null;
  const visiblePresences = presences.filter((p) =>
    !p.is_admin || actor.kind === "admin"
    || p.user_id === actor.id
    || seatByUser.has(p.user_id));
  const participants = visiblePresences.map((p) => {
    const seat = seatByUser.get(p.user_id);
    const host = hostByUser.get(p.user_id);
    return {
      userId: p.user_id, name: p.name || "Member",
      isAdmin: Boolean(p.is_admin),
      adminTag: taggedUsers.has(p.user_id),
      adminRole: taggedUsers.get(p.user_id) || null,
      adminTagLabel: tagLabelForRole(taggedUsers.get(p.user_id)),
      joinedAt: p.joined_at,
      seatNo: seat ? seat.seat_no : null,
      adminMic: Boolean(seat && seat.seat_no >= 1000),
      handRaised: Boolean(p.hand_raised_at),
      handRaisedAt: p.hand_raised_at || null,
      speaking: speakingOf(p),
      isHost: Boolean(p.is_admin) || Boolean(host)
        || p.user_id === registryHostId,
      isModerator: moderatorIds.has(p.user_id),
      musicAllowed: Boolean(host && host.music_allowed),
      musicOn: Boolean(seat && seat.music_on),
      micMuted: Boolean(seat && seat.mic_muted),
    };
  });
  const seatList = [];
  for (let seatNo = 1; seatNo <= room.seat_count; seatNo++) {
    const seat = seats.find((s) => s.seat_no === seatNo);
    if (!seat) {
      seatList.push({
        seatNo, occupied: false, userId: null, name: "",
        speaking: false, micMuted: false, musicOn: false,
        publishedMic: false, publishedMusic: false,
        publisherSessionId: null, idleWarning: false,
        idleSecondsRemaining: null,
      });
      continue;
    }
    const p = presenceByUser.get(seat.user_id);
    seatList.push({
      seatNo, occupied: true, userId: seat.user_id,
      name: p?.name || "Member",
      isAdmin: Boolean(p?.is_admin),
      adminTag: taggedUsers.has(seat.user_id),
      adminRole: taggedUsers.get(seat.user_id) || null,
      adminTagLabel: tagLabelForRole(taggedUsers.get(seat.user_id)),
      isModerator: moderatorIds.has(seat.user_id),
      claimedAt: seat.claimed_at,
      speaking: speakingOf(p),
      micMuted: Boolean(seat.mic_muted),
      musicOn: Boolean(seat.music_on),
      publishedMic: Boolean(seat.published_mic),
      publishedMusic: Boolean(seat.published_music),
      // Subscribers need the publisher session id + track names;
      // the proxy still validates every subscribe target.
      publisherSessionId: p?.sfu_session_id || null,
      ...idleOf(seat),
    });
  }
  // Admin mics (seat_no >= 1000) are listed after member seats so
  // their audio publishes/subscribes like everyone else, while
  // member seat counts below exclude them.
  for (const seat of seats.filter((x) => x.seat_no >= 1000)) {
    const p = presenceByUser.get(seat.user_id);
    seatList.push({
      seatNo: seat.seat_no, adminMic: true, occupied: true,
      userId: seat.user_id, name: p?.name || "Admin team",
      isAdmin: true, adminTag: false,
      claimedAt: seat.claimed_at, speaking: speakingOf(p),
      micMuted: Boolean(seat.mic_muted),
      musicOn: Boolean(seat.music_on),
      publishedMic: Boolean(seat.published_mic),
      publishedMusic: Boolean(seat.published_music),
      publisherSessionId: p?.sfu_session_id || null,
      ...idleOf(seat),
    });
  }
  const memberSeats = seats.filter((x) => x.seat_no < 1000);
  const publishers = seatList
    .filter((s) => s.occupied && s.publisherSessionId
      && (s.publishedMic || s.publishedMusic))
    .map((s) => ({
      userId: s.userId, name: s.name, seatNo: s.seatNo,
      sessionId: s.publisherSessionId,
      speaking: s.speaking, musicOn: s.musicOn,
      tracks: [
        ...(s.publishedMic ? [{ kind: "mic", trackName: "mic" }] : []),
        ...(s.publishedMusic
          ? [{ kind: "music", trackName: "music" }] : []),
      ],
    }));
  const hands = participants
    .filter((p) => p.handRaised)
    .sort((a, b) => String(a.handRaisedAt)
      .localeCompare(String(b.handRaisedAt)))
    .map((p) => ({ userId: p.userId, name: p.name,
      handRaisedAt: p.handRaisedAt, seatNo: p.seatNo }));
  // My own standing.
  const myPresence = presenceByUser.get(actor.id) || null;
  const mySeat = seatByUser.get(actor.id) || null;
  const standing = await hostStanding(env, actor);
  const bans = actor.kind === "admin"
    ? {} : await banMap(env, actor.id);
  const micMuted = Boolean(mySeat?.mic_muted) || Boolean(bans.mic_mute);
  const adminPanelTakeMic = actor.kind === "admin"
    && (actor.admin?.role === "owner"
      || await adminDefaultMic(env));
  const canMic = !actor.listenOnly && !bans.mic && !micMuted
    && (!event.active || standing.isHost)
    && (actor.kind !== "admin" || adminPanelTakeMic
      || Boolean(mySeat));
  const latestChat = await first(env,
    `SELECT COALESCE(MAX(seq), 0) AS seq FROM voice_room_messages
      WHERE room_id = ? AND deleted_at IS NULL`, roomIdOf(env));
  const featureStates = await getFeatureStates(env);
  const registry = await first(env,
    "SELECT * FROM voice_rooms WHERE id = ?",
    roomIdOf(env)).catch(() => null);
  return {
    room: {
      id: roomIdOf(env),
      title: registry?.title || room.title || "Live Voice Room",
      kind: registry?.kind || (roomIdOf(env) === OFFICIAL_ROOM_ID
        ? "official" : "member"),
      visibility: registry?.visibility || "public",
      // Host name is known inside the room only.
      hostName: registry?.host_name || "",
      hostUserId: registry?.host_user_id || null,
      createdAt: registry?.created_at || null,
      provider: room.provider || "cloudflare",
      featureState: featureStates[VOICE_FEATURE_KEY] || "off",
      seatCount: room.seat_count,
      seatsTaken: memberSeats.length,
      seatsFree: Math.max(0, room.seat_count - memberSeats.length),
      idleReleaseSeconds: room.idle_release_seconds,
      idleWarningSeconds: room.idle_warning_seconds,
      audioBitrateKbps: room.audio_bitrate_kbps,
      musicMembersAllowed: await musicMembersAllowed(env),
      adminSeatCounted: await adminSeatCounted(env),
      officialMicRequestsAllowed: await officialMicRequestsAllowed(env),
      event, recording: recordingState(room, nowMs),
      rtc: rtcStatus(env, room),
      serverTime: new Date(nowMs).toISOString(),
      pollSeconds: 4, heartbeatSeconds: 5,
    },
    me: {
      userId: actor.id, name: actor.name, isAdmin: actor.kind === "admin",
      adminTag: Boolean(actor.adminTag),
      adminRole: actor.adminRole || null,
      adminTagLabel: tagLabelForRole(actor.adminRole),
      listenOnly: Boolean(actor.listenOnly),
      joined: Boolean(myPresence),
      seatNo: mySeat ? mySeat.seat_no : null,
      handRaised: Boolean(myPresence?.hand_raised_at),
      isHost: standing.isHost, musicAllowed: standing.musicAllowed,
      isModerator: moderatorIds.has(actor.id),
      canModerateRoom: moderatorIds.has(actor.id)
        || (actor.kind === "admin"
          && Boolean(actor.permissions?.voiceRoomModeration)),
      micMuted, chatMuted: Boolean(bans.chat_mute),
      micBanned: Boolean(bans.mic),
      canMic, canMusic: standing.musicAllowed && canMic,
      // Admin panel Take mic: Owner always, Admin only when
      // Owner turned Admin default mic On.
      adminPanelTakeMic,
      canChat: !bans.chat_mute,
      ...(mySeat ? idleOf(mySeat)
        : { idleWarning: false, idleSecondsRemaining: null }),
      notice: myPresence?.notice || "",
    },
    participants,
    seats: seatList,
    publishers,
    hands,
    counts: {
      participants: participants.length,
      seated: (await adminSeatCounted(env))
        ? seats.length : memberSeats.length,
      memberSeated: memberSeats.length,
      adminMics: seats.length - memberSeats.length,
      listening: Math.max(0, participants.filter(
        (p) => !p.seatNo).length),
      handsRaised: hands.length,
      moderators: moderatorIds.size,
    },
    chat: {
      muted: Boolean(bans.chat_mute),
      latestSeq: latestChat?.seq || 0,
      maxLength: VOICE_CHAT_MAX_LENGTH,
    },
  };
}

async function stateResponse(env, room, actor, status = 200) {
  return ok({ state: await buildState(env, room, actor) }, status);
}

/**
 * Refresh my presence from a poll/heartbeat and accumulate usage
 * for the elapsed (capped) delta. Returns the presence row or null.
 */
async function touchPresence(env, room, actor, { speaking } = {}) {
  const presence = await presenceOf(env, actor.id);
  if (!presence) return null;
  const nowMs = Date.now();
  const delta = Math.min(
    secondsSince(presence.last_seen_at, nowMs),
    MAX_HEARTBEAT_DELTA_SECONDS);
  const seat = await seatOf(env, actor.id);
  // Egress estimate: streams I receive = fresh-speaking publishers
  // other than me, at the configured audio bitrate.
  let egressBytes = 0;
  if (delta > 0) {
    const speakingPublishers = await first(env,
      `SELECT COUNT(*) AS n FROM voice_room_seats s
         JOIN voice_room_presence p
           ON p.room_id = s.room_id AND p.user_id = s.user_id
        WHERE s.room_id = ? AND s.user_id != ?
          AND p.speaking = 1 AND p.last_speaking_at > ?`,
      roomIdOf(env), actor.id,
      new Date(nowMs - SPEAKING_FRESH_SECONDS * 1000).toISOString());
    const streams = Number(speakingPublishers?.n) || 0;
    egressBytes = delta * streams
      * ((room.audio_bitrate_kbps || DEFAULT_AUDIO_BITRATE_KBPS)
        * 1000 / 8);
    const counts = await first(env,
      `SELECT (SELECT COUNT(*) FROM voice_room_presence
                WHERE room_id = ?) AS participants,
              (SELECT COUNT(*) FROM voice_room_seats
                WHERE room_id = ?) AS seats`,
      roomIdOf(env), roomIdOf(env));
    await addUsage(env, room, {
      participantSeconds: delta,
      micSeconds: seat ? delta : 0,
      egressBytes,
      peakParticipants: counts?.participants || 0,
      peakSeats: counts?.seats || 0,
    });
  }
  const now = nowIso();
  if (speaking !== undefined) {
    await run(env,
      `UPDATE voice_room_presence
          SET last_seen_at = ?, speaking = ?,
              last_speaking_at = CASE WHEN ? THEN ? ELSE last_speaking_at END
        WHERE room_id = ? AND user_id = ?`,
      now, speaking ? 1 : 0, speaking ? 1 : 0, now,
      roomIdOf(env), actor.id);
  } else {
    await run(env,
      `UPDATE voice_room_presence SET last_seen_at = ?
        WHERE room_id = ? AND user_id = ?`,
      now, roomIdOf(env), actor.id);
  }
  return presence;
}

async function assertNotRoomBanned(env, actor) {
  if (actor.kind === "admin") return;
  const roomBan = await activeBan(env, actor.id, "room");
  if (roomBan) {
    throw new ApiError(403, "voice_room_banned",
      "You are not allowed to enter the Live Voice Room. "
      + "Please contact the admin team. "
      + "آپ کو لائیو وائس روم میں آنے کی اجازت نہیں ہے۔ "
      + "براہ کرم ایڈمن ٹیم سے رابطہ کریں۔",
      { bannedUntil: roomBan.expires_at || null });
  }
  const kick = await activeBan(env, actor.id, "kick");
  if (kick) {
    throw new ApiError(403, "voice_room_kicked",
      "You were removed from the Live Voice Room by the admin team. "
      + "Please wait and try again later. "
      + "ایڈمن ٹیم نے آپ کو لائیو وائس روم سے نکال دیا ہے۔ "
      + "کچھ دیر بعد دوبارہ کوشش کریں۔",
      { bannedUntil: kick.expires_at || null });
  }
}

/** Common entry: actor + feature gate + room row + sweep. */
async function roomContext(request, env, { gate = true } = {}) {
  env = await scopedRequestEnv(request, env);
  const actor = await requireRoomActor(request, env);
  if (gate) await assertRoomOpenFor(env, actor);
  const room = await roomRow(env);
  await sweepRoom(env, room);
  return { actor, room, env };
}

// ---------- Member endpoints ----------

export async function voiceRoomState(request, env) {
  const __ctx = await roomContext(request, env); env = __ctx.env; const { actor, room } = __ctx;
  await assertNotRoomBanned(env, actor);
  // Polling the state also keeps presence alive.
  await touchPresence(env, room, actor);
  return stateResponse(env, room, actor);
}

export async function voiceRoomJoin(request, env) {
  const __ctx = await roomContext(request, env); env = __ctx.env; const { actor, room } = __ctx;
  await assertNotRoomBanned(env, actor);
  await rateLimit(env, `voice-join:${actor.id}`, 30, 60);
  const existing = await presenceOf(env, actor.id);
  const now = nowIso();
  if (existing) {
    await run(env,
      `UPDATE voice_room_presence SET last_seen_at = ?, name = ?
        WHERE room_id = ? AND user_id = ?`,
      now, actor.name, roomIdOf(env), actor.id);
  } else {
    await run(env,
      `INSERT INTO voice_room_presence
         (room_id, user_id, name, is_admin, joined_at, last_seen_at)
       VALUES (?, ?, ?, ?, ?, ?)`,
      roomIdOf(env), actor.id, actor.name,
      actor.kind === "admin" ? 1 : 0, now, now);
    const counts = await first(env,
      `SELECT (SELECT COUNT(*) FROM voice_room_presence
                WHERE room_id = ?) AS participants,
              (SELECT COUNT(*) FROM voice_room_seats
                WHERE room_id = ?) AS seats`,
      roomIdOf(env), roomIdOf(env));
    await addUsage(env, room, {
      joins: 1,
      peakParticipants: counts?.participants || 0,
      peakSeats: counts?.seats || 0,
    });
  }
  const state = await buildState(env, room, actor);
  return ok({ joined: true, state }, existing ? 200 : 201);
}

export async function voiceRoomLeave(request, env) {
  const __ctx = await roomContext(request, env); env = __ctx.env; const { actor, room } = __ctx;
  const seat = await seatOf(env, actor.id);
  if (seat) await releaseSeatRow(env, seat, "left");
  await clearModerator(env, actor.id);
  await run(env,
    "DELETE FROM voice_room_presence WHERE room_id = ? AND user_id = ?",
    roomIdOf(env), actor.id);
  return ok({ left: true, message: "You left the Live Voice Room." });
}

/**
 * Heartbeat (every ~5 s while in the room): speaking flag from the
 * on-device voice detection, musicPlaying for a music host. Returns
 * the full state, so one call drives both presence and polling.
 * Spoke seconds accumulate here for the admin mic report.
 */
export async function voiceRoomHeartbeat(request, env) {
  const __ctx = await roomContext(request, env); env = __ctx.env; const { actor, room } = __ctx;
  await assertNotRoomBanned(env, actor);
  const body = await readBody(request, 4096);
  const presence = await presenceOf(env, actor.id);
  if (!presence) {
    throw new ApiError(409, "not_joined",
      "Join the Live Voice Room first. "
      + "پہلے لائیو وائس روم میں شامل ہوں۔");
  }
  const seat = await seatOf(env, actor.id);
  const bans = actor.kind === "admin" ? {} : await banMap(env, actor.id);
  const micMuted = Boolean(seat?.mic_muted) || Boolean(bans.mic_mute);
  const event = eventState(room);
  const standing = await hostStanding(env, actor);
  const maySpeak = Boolean(seat) && !micMuted && !bans.mic
    && (!event.active || standing.isHost);
  const speaking = maySpeak && boolVal(pick(body, "speaking"));
  const musicPlaying = Boolean(seat) && standing.musicAllowed
    && boolVal(pick(body, "musicPlaying", "music_playing"));
  // Spoke-seconds accumulation from the gap since my last heartbeat.
  if (seat && seat.mic_session_id) {
    const mic = await first(env,
      "SELECT * FROM voice_room_mic_sessions WHERE id = ?",
      seat.mic_session_id);
    if (mic && !mic.ended_at) {
      const delta = Math.min(
        secondsSince(mic.last_heartbeat_at || mic.started_at),
        MAX_HEARTBEAT_DELTA_SECONDS);
      const spokeDelta = speaking ? delta : 0;
      await run(env,
        `UPDATE voice_room_mic_sessions
            SET spoke_seconds = spoke_seconds + ?,
                last_heartbeat_at = ?
          WHERE id = ?`,
        spokeDelta, nowIso(), mic.id);
      if (spokeDelta > 0) {
        await addUsage(env, room, { spokeSeconds: spokeDelta });
      }
    }
  }
  if (speaking || musicPlaying) {
    await run(env,
      `UPDATE voice_room_seats SET last_spoke_at = ?,
          music_on = CASE WHEN ? THEN 1 ELSE music_on END
        WHERE room_id = ? AND user_id = ?`,
      nowIso(), musicPlaying ? 1 : 0, roomIdOf(env), actor.id);
  }
  if (body.musicPlaying !== undefined && seat && !musicPlaying) {
    await run(env,
      `UPDATE voice_room_seats SET music_on = 0
        WHERE room_id = ? AND user_id = ?`,
      roomIdOf(env), actor.id);
  }
  await touchPresence(env, room, actor, { speaking });
  // A notice (idle release, event start, ...) is delivered once.
  const state = await buildState(env, room, actor);
  if (state.me.notice) {
    await run(env,
      `UPDATE voice_room_presence SET notice = ''
        WHERE room_id = ? AND user_id = ?`,
      roomIdOf(env), actor.id);
  }
  return ok({ state });
}

async function assertCanTakeSeat(env, room, actor) {
  if (actor.listenOnly) {
    throw new ApiError(403, "voice_listen_only",
      "The Live Voice Room is not open for the public yet. "
      + "With your Admin tag you can enter and listen here; "
      + "to speak, join from the BCW Admin app. "
      + "لائیو وائس روم ابھی عوام کے لیے نہیں کھلا۔ Admin ٹیگ کے ساتھ "
      + "آپ یہاں آ کر سن سکتے ہیں؛ بولنے کے لیے BCW Admin ایپ سے شامل ہوں۔");
  }
  await assertNotRoomBanned(env, actor);
  const presence = await presenceOf(env, actor.id);
  if (!presence) {
    throw new ApiError(409, "not_joined",
      "Join the Live Voice Room first. "
      + "پہلے لائیو وائس روم میں شامل ہوں۔");
  }
  if (actor.kind !== "admin") {
    if (await activeBan(env, actor.id, "mic")) {
      throw new ApiError(403, "voice_mic_banned",
        "You are not allowed to use the mic in the Live Voice Room. "
        + "You can still listen and write in chat. "
        + "آپ کو لائیو وائس روم میں مائیک کی اجازت نہیں ہے۔ "
        + "آپ سن سکتے ہیں اور چیٹ میں لکھ سکتے ہیں۔");
    }
  }
  const event = eventState(room);
  if (event.active) {
    const standing = await hostStanding(env, actor);
    if (!standing.isHost) {
      throw new ApiError(403, "event_hosts_only",
        "An event is running. Only granted hosts can use the mic "
        + "and music during the event. You can listen, write in "
        + "chat and raise your hand. "
        + "ایونٹ چل رہا ہے۔ ایونٹ کے دوران صرف مقررہ میزبان مائیک "
        + "اور موسیقی استعمال کر سکتے ہیں۔");
    }
  }
}

/**
 * Claim a mic seat. Body { seatNo } for a chosen seat, or {} for
 * the first free seat. Race-safe: the seat table's keys decide the
 * winner; the loser gets 409 seat_taken / room_full with state.
 */
export async function voiceRoomSeatClaim(request, env) {
  const __ctx = await roomContext(request, env); env = __ctx.env; const { actor, room } = __ctx;
  // Mic request flow (owner 2026-12-29), Official and public
  // rooms alike: tapping a mic sends a request to the
  // Owner/host at once; the mic opens only on accept.
  // Owner/Admin-tagged/hosts (Admins join from the public app
  // with the same Gmail; Owner grants Rights/mic there) take
  // a seat directly, Official room mics remain for them.
  const standing0 = await hostStanding(env, actor);
  if (actor.kind === "admin"
      && actor.admin?.role !== "owner"
      && !(await adminDefaultMic(env))
      && !(await seatOf(env, actor.id))) {
    throw new ApiError(403, "admin_panel_listener_only",
      "Admin panel is listener only. Take a mic seat from "
      + "the public app with the same Gmail. The Owner can "
      + "turn on Admin default mic to allow Take mic here.");
  }
  if (actor.kind !== "admin" && !standing0.isHost
      && !(await seatOf(env, actor.id))) {
    await assertNotRoomBanned(env, actor);
    if (!(await presenceOf(env, actor.id))) {
      throw new ApiError(409, "not_joined",
        "Join the voice room first.");
    }
    if (await activeBan(env, actor.id, "mic")) {
      throw new ApiError(403, "voice_mic_banned",
        "You are not allowed to use the mic in this room. "
        + "You can still listen and write in chat.");
    }
    if (eventState(room).active
        && !(await officialMicRequestsAllowed(env))) {
      throw new ApiError(403, "official_listeners_only",
        "The Official room is listeners only right now. "
        + "Mic requests are off. You can listen and write "
        + "in chat.");
    }
    await ensureVoiceRoomTables(env);
    const pending = await first(env,
      `SELECT id FROM voice_mic_requests
        WHERE room_id = ? AND user_id = ?
          AND status = 'pending' LIMIT 1`,
      roomIdOf(env), actor.id);
    if (!pending) {
      await run(env,
        `INSERT INTO voice_mic_requests
           (id, room_id, user_id, name, status, created_at)
         VALUES (?, ?, ?, ?, 'pending', ?)`,
        crypto.randomUUID(), roomIdOf(env), actor.id,
        actor.name, nowIso());
    }
    await run(env,
      `UPDATE voice_room_presence
          SET hand_raised_at = COALESCE(hand_raised_at, ?),
              last_seen_at = ?
        WHERE room_id = ? AND user_id = ?`,
      nowIso(), nowIso(), roomIdOf(env), actor.id);
    return ok({
      micRequested: true,
      message: "Mic request sent to the Owner/host. "
        + "Your mic will open only if it is accepted. "
        + "You can listen and write in chat meanwhile.",
      state: await buildState(env, room, actor),
    }, 202);
  }
  await assertCanTakeSeat(env, room, actor);
  await rateLimit(env, `voice-seat:${actor.id}`, 30, 60);
  const body = await readBody(request, 4096);
  const wantedRaw = pick(body, "seatNo", "seat_no", "seat");
  const wanted = wantedRaw === undefined ? null
    : Math.round(Number(wantedRaw));
  if (actor.kind !== "admin" && wanted !== null
      && (!Number.isFinite(wanted) || wanted < 1
        || wanted > room.seat_count)) {
    throw new ApiError(400, "seat_invalid",
      `Choose a mic seat between 1 and ${room.seat_count}.`);
  }
  const mine = await seatOf(env, actor.id);
  if (mine) {
    if (wanted === null || wanted === mine.seat_no) {
      return ok({
        seatNo: mine.seat_no, alreadySeated: true,
        state: await buildState(env, room, actor),
      });
    }
    throw new ApiError(409, "already_seated",
      `You already have mic seat ${mine.seat_no}. `
      + "Release it first if you want another seat.",
      { seatNo: mine.seat_no });
  }
  const micMuted = actor.kind !== "admin"
    && Boolean(await activeBan(env, actor.id, "mic_mute"));
  // Admin-panel actors always get their own mic OUTSIDE the
  // member seat count: admin seats live at seat_no >= 1000, so
  // all member seats stay free for members even when every
  // admin joins together. A tagged member in the public app is
  // an ordinary member here and uses a normal member seat.
  const candidates = actor.kind === "admin"
    ? Array.from({ length: 100 }, (_, i) => 1000 + i)
    : wanted !== null ? [wanted]
    : Array.from({ length: room.seat_count }, (_, i) => i + 1);
  for (const seatNo of candidates) {
    const micSessionId = crypto.randomUUID();
    const now = nowIso();
    const result = await run(env,
      `INSERT OR IGNORE INTO voice_room_seats
         (room_id, seat_no, user_id, claimed_at, last_spoke_at,
          mic_muted, mic_session_id)
       VALUES (?, ?, ?, ?, ?, ?, ?)`,
      roomIdOf(env), seatNo, actor.id, now, now,
      micMuted ? 1 : 0, micSessionId);
    const inserted = Number(result?.meta?.changes ?? 0) > 0;
    if (inserted) {
      await run(env,
        `INSERT INTO voice_room_mic_sessions
           (id, room_id, user_id, name, seat_no, started_at,
            last_heartbeat_at)
         VALUES (?, ?, ?, ?, ?, ?, ?)`,
        micSessionId, roomIdOf(env), actor.id, actor.name,
        seatNo, now, now);
      // Taking a seat answers a raised hand.
      await run(env,
        `UPDATE voice_room_presence
            SET hand_raised_at = NULL, last_seen_at = ?, notice = ''
          WHERE room_id = ? AND user_id = ?`,
        now, roomIdOf(env), actor.id);
      const counts = await first(env,
        "SELECT COUNT(*) AS n FROM voice_room_seats WHERE room_id = ?",
        roomIdOf(env));
      await addUsage(env, room, { peakSeats: counts?.n || 0 });
      return ok({
        seatNo, alreadySeated: false,
        state: await buildState(env, room, actor),
      }, 201);
    }
    // Lost the race for this seat (or a parallel claim by me).
    const nowMine = await seatOf(env, actor.id);
    if (nowMine) {
      return ok({
        seatNo: nowMine.seat_no, alreadySeated: true,
        state: await buildState(env, room, actor),
      });
    }
  }
  const state = await buildState(env, room, actor);
  if (wanted !== null) {
    throw new ApiError(409, "seat_taken",
      `Mic seat ${wanted} was just taken. Please choose another `
      + "seat, or raise your hand. یہ مائیک سیٹ ابھی کسی اور نے "
      + "لے لی ہے۔ کوئی اور سیٹ چنیں یا ہاتھ اٹھائیں۔",
      { state });
  }
  throw new ApiError(409, "room_full",
    "All mic seats are taken. You can listen, write in chat and "
    + "raise your hand. تمام مائیک سیٹیں بھری ہوئی ہیں۔ آپ سن سکتے "
    + "ہیں، چیٹ میں لکھ سکتے ہیں اور ہاتھ اٹھا سکتے ہیں۔",
    { state });
}

export async function voiceRoomSeatRelease(request, env) {
  const __ctx = await roomContext(request, env); env = __ctx.env; const { actor, room } = __ctx;
  const seat = await seatOf(env, actor.id);
  if (seat) await releaseSeatRow(env, seat, "released");
  await touchPresence(env, room, actor, { speaking: false });
  return ok({
    released: Boolean(seat),
    seatNo: seat ? seat.seat_no : null,
    state: await buildState(env, room, actor),
  });
}

export async function voiceRoomHand(request, env) {
  const __ctx = await roomContext(request, env); env = __ctx.env; const { actor, room } = __ctx;
  await assertNotRoomBanned(env, actor);
  const body = await readBody(request, 4096);
  const raised = body.raised === undefined
    ? true : boolVal(body.raised);
  const presence = await presenceOf(env, actor.id);
  if (!presence) {
    throw new ApiError(409, "not_joined",
      "Join the Live Voice Room first. "
      + "پہلے لائیو وائس روم میں شامل ہوں۔");
  }
  await run(env,
    `UPDATE voice_room_presence SET hand_raised_at = ?,
        last_seen_at = ?
      WHERE room_id = ? AND user_id = ?`,
    raised ? (presence.hand_raised_at || nowIso()) : null,
    nowIso(), roomIdOf(env), actor.id);
  return ok({
    handRaised: raised,
    state: await buildState(env, room, actor),
  });
}

// ---------- Room text chat (same patterns as public chat) ----------

function roomMessageOut(row, meId) {
  return {
    id: row.id, seq: row.seq, userId: row.user_id,
    name: row.name || "Member", body: row.body,
    createdAt: row.created_at, mine: row.user_id === meId,
    isAdmin: isAdminActorId(row.user_id),
    attachment: attachmentOut(row),
  };
}

const ROOM_CHAT_SELECT = `SELECT seq, id, user_id, name, body, created_at,
    attach_kind, attach_name, attach_mime, attach_size,
    attach_duration_ms, attach_key,
    contact_name, contact_phone, poll_id,
    (attach_base64 IS NOT NULL AND attach_base64 != '')
      AS attach_has_bytes
  FROM voice_room_messages
  WHERE room_id = ? AND deleted_at IS NULL`;

export async function voiceRoomChatList(request, env, url) {
  const __ctx = await roomContext(request, env); env = __ctx.env; const { actor, room } = __ctx;
  await cleanupOldAttachments(env, "voice_room_messages");
  await assertNotRoomBanned(env, actor);
  const after = Number.parseInt(url.searchParams.get("after") || "", 10);
  const before = Number.parseInt(url.searchParams.get("before") || "", 10);
  let rows;
  if (Number.isFinite(after) && after > 0) {
    rows = await all(env,
      `${ROOM_CHAT_SELECT} AND seq > ? ORDER BY seq ASC LIMIT 100`,
      roomIdOf(env), after);
  } else if (Number.isFinite(before) && before > 0) {
    rows = await all(env,
      `${ROOM_CHAT_SELECT} AND seq < ? ORDER BY seq DESC LIMIT 50`,
      roomIdOf(env), before);
    rows.reverse();
  } else {
    rows = await all(env,
      `${ROOM_CHAT_SELECT} ORDER BY seq DESC LIMIT 50`, roomIdOf(env));
    rows.reverse();
  }
  let hasOlder = false;
  if (rows.length) {
    const older = await first(env,
      `SELECT seq FROM voice_room_messages
        WHERE room_id = ? AND deleted_at IS NULL AND seq < ? LIMIT 1`,
      roomIdOf(env), rows[0].seq);
    hasOlder = Boolean(older);
  }
  const chatMuted = actor.kind !== "admin"
    && Boolean(await activeBan(env, actor.id, "chat_mute"));
  return ok({
    messages: rows.map((r) => roomMessageOut(r, actor.id)),
    hasOlder, muted: chatMuted, chatMuted,
    maxLength: VOICE_CHAT_MAX_LENGTH,
  });
}

export async function voiceRoomChatSend(request, env) {
  const __ctx = await roomContext(request, env); env = __ctx.env; const { actor, room } = __ctx;
  await assertNotRoomBanned(env, actor);
  if (!(await presenceOf(env, actor.id))) {
    throw new ApiError(409, "not_joined",
      "Join the Live Voice Room first. "
      + "پہلے لائیو وائس روم میں شامل ہوں۔");
  }
  if (actor.kind !== "admin"
      && await activeBan(env, actor.id, "chat_mute")) {
    throw new ApiError(403, "voice_chat_muted",
      "You are muted in the Live Voice Room chat by the admin "
      + "team. You can still listen. "
      + "ایڈمن ٹیم نے آپ کو وائس روم چیٹ میں خاموش کر دیا ہے۔ "
      + "آپ سن سکتے ہیں۔");
  }
  await rateLimit(env, `voice-chat:${actor.id}`, 15, 60);
  const body = await readBody(request, 8192);
  const text = cleanString(pick(body, "body", "text", "message"),
    VOICE_CHAT_MAX_LENGTH + 1);
  if (!text) {
    throw new ApiError(400, "message_required", "Write a message first.");
  }
  if (text.length > VOICE_CHAT_MAX_LENGTH) {
    throw new ApiError(400, "message_too_long",
      `Message is too long. Keep it under ${VOICE_CHAT_MAX_LENGTH} `
      + "characters.");
  }
  const id = crypto.randomUUID();
  await run(env,
    `INSERT INTO voice_room_messages
       (id, room_id, user_id, name, body, created_at)
     VALUES (?, ?, ?, ?, ?, ?)`,
    id, roomIdOf(env), actor.id, actor.name, text, nowIso());
  await addUsage(env, room, { messages: 1 });
  await touchPresence(env, room, actor);
  // Next-1: first message after a report joins its snapshot
  // (report window 2 min before + 1 after = 3 total).
  try {
    const recent = await all(env,
      `SELECT id, snapshot_body FROM voice_room_reports
        WHERE status = 'open' AND created_at > ?
          AND snapshot_body NOT LIKE '%[Next message]%'
        ORDER BY created_at DESC LIMIT 20`,
      new Date(Date.now() - 60_000).toISOString());
    for (const rep of recent) {
      await run(env,
        `UPDATE voice_room_reports SET snapshot_body = ?
          WHERE id = ?`,
        String(rep.snapshot_body || "")
          + `\n[Next message] ${actor.name}: `
          + text.slice(0, 500), rep.id);
    }
  } catch { /* chat must still send */ }
  const row = await first(env,
    `${ROOM_CHAT_SELECT} AND id = ?`, roomIdOf(env), id);
  return ok({ message: roomMessageOut(row, actor.id) }, 201);
}


/** Room chat attachment (owner 2026-12-21): same Attach rules as
 *  Public chat. Mic seat is NOT needed; joined listeners can send.
 *  Chat mute and room ban still block it. */
export async function voiceRoomChatAttachSend(request, env) {
  const __ctx = await roomContext(request, env); env = __ctx.env; const { actor, room } = __ctx;
  await assertNotRoomBanned(env, actor);
  if (!(await presenceOf(env, actor.id))) {
    throw new ApiError(409, "not_joined",
      "Join the Live Voice Room first. "
      + "پہلے لائیو وائس روم میں شامل ہوں۔");
  }
  if (actor.kind !== "admin"
      && await activeBan(env, actor.id, "chat_mute")) {
    throw new ApiError(403, "voice_chat_muted",
      "You are muted in the Live Voice Room chat by the admin "
      + "team. You can still listen.");
  }
  const privileged = actor.kind === "admin";
  await assertAttachmentsAllowed(env,
    privileged ? null : actor.id, privileged,
    "chat-files-voiceroom");
  await rateLimit(env, `voice-chat-attach:${actor.id}`, 15, 60);
  const type = (request.headers.get("content-type") || "")
    .toLowerCase();
  const id = crypto.randomUUID();
  let caption = "";
  let cols;
  if (type.includes("application/json")) {
    const body = await readBody(request, 8192);
    const contact = cleanContact(body);
    caption = cleanString(pick(body, "caption", "body"),
      VOICE_CHAT_MAX_LENGTH + 1);
    if (caption.length > VOICE_CHAT_MAX_LENGTH) {
      throw new ApiError(400, "message_too_long",
        "Caption is too long.");
    }
    cols = {
      attach_kind: "contact", attach_name: "", attach_mime: "",
      attach_size: null, attach_duration_ms: null,
      attach_key: null, attach_base64: null,
      contact_name: contact.name, contact_phone: contact.phone,
    };
  } else {
    const bytes = new Uint8Array(await request.arrayBuffer());
    assertAttachSize(bytes.length, privileged);
    let fileName = "";
    try {
      fileName = decodeURIComponent(
        request.headers.get("x-bcw-file-name") || "");
    } catch { fileName = ""; }
    try {
      caption = cleanString(decodeURIComponent(
        request.headers.get("x-bcw-caption") || ""),
        VOICE_CHAT_MAX_LENGTH + 1);
    } catch { caption = ""; }
    if (caption.length > VOICE_CHAT_MAX_LENGTH) {
      throw new ApiError(400, "message_too_long",
        "Caption is too long.");
    }
    const valid = validateAttachment(fileName, bytes,
      request.headers.get("x-bcw-as-document") === "1");
    await assertAndCountAttachDaily(env, actor.id, bytes.length,
      privileged);
    const stored = await storeAttachment(env, id, bytes, valid.mime);
    cols = {
      attach_kind: valid.kind, attach_name: valid.name,
      attach_mime: valid.mime, attach_size: bytes.length,
      attach_duration_ms: attachDurationFromRequest(request),
      attach_key: stored.key, attach_base64: stored.base64,
      contact_name: "", contact_phone: "",
    };
  }
  await run(env,
    `INSERT INTO voice_room_messages
       (id, room_id, user_id, name, body, created_at, attach_kind,
        attach_name, attach_mime, attach_size, attach_duration_ms,
        attach_key, attach_base64, contact_name, contact_phone)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
    id, roomIdOf(env), actor.id, actor.name, caption, nowIso(),
    cols.attach_kind, cols.attach_name, cols.attach_mime,
    cols.attach_size, cols.attach_duration_ms ?? null,
    cols.attach_key, cols.attach_base64,
    cols.contact_name, cols.contact_phone);
  await addUsage(env, room, { messages: 1 });
  await touchPresence(env, room, actor);
  const row = await first(env,
    `${ROOM_CHAT_SELECT} AND id = ?`, roomIdOf(env), id);
  return ok({ message: roomMessageOut(row, actor.id) }, 201);
}


// Polls are Public chat only for now (owner correction
// 2026-12-21 13:44): no Voice Room poll create/list/vote routes.

/** Voice message in a room chat. Follows Feature Control
 *  "chat-voice-voiceroom" (Off now; when On, people in all
 *  rooms get it). Stored as an audio attachment so Play,
 *  download, delete and reports work the settled way. */
export async function voiceRoomChatVoiceSend(request, env) {
  const __ctx = await roomContext(request, env); env = __ctx.env; const { actor, room } = __ctx;
  await assertNotRoomBanned(env, actor);
  if (!(await presenceOf(env, actor.id))) {
    throw new ApiError(409, "not_joined",
      "Join the voice room first.");
  }
  if (actor.kind !== "admin") {
    await assertFeatureOn(env, "chat-voice-voiceroom",
      "Voice messages in Voice Rooms", actor.id);
    if (await activeBan(env, actor.id, "chat_mute")) {
      throw new ApiError(403, "voice_chat_muted",
        "You are muted in the voice room chat by the admin "
        + "team. You can still listen.");
    }
  }
  await rateLimit(env, `voice-chat-voice:${actor.id}`, 15, 60);
  const bytes = new Uint8Array(await request.arrayBuffer());
  const privileged = actor.kind === "admin";
  assertAttachSize(bytes.length, privileged);
  const valid = validateAttachment("voice-message.m4a", bytes,
    false);
  await assertAndCountAttachDaily(env, actor.id, bytes.length,
    privileged);
  const id = crypto.randomUUID();
  const stored = await storeAttachment(env, id, bytes,
    valid.mime);
  await run(env,
    `INSERT INTO voice_room_messages
       (id, room_id, user_id, name, body, created_at, attach_kind,
        attach_name, attach_mime, attach_size, attach_duration_ms,
        attach_key, attach_base64, contact_name, contact_phone)
     VALUES (?, ?, ?, ?, '', ?, 'audio', ?, ?, ?, ?, ?, ?, '', '')`,
    id, roomIdOf(env), actor.id, actor.name, nowIso(),
    valid.name, valid.mime, bytes.length,
    attachDurationFromRequest(request),
    stored.key, stored.base64);
  await addUsage(env, room, { messages: 1 });
  await touchPresence(env, room, actor);
  const row = await first(env,
    `${ROOM_CHAT_SELECT} AND id = ?`, roomIdOf(env), id);
  return ok({ message: roomMessageOut(row, actor.id) }, 201);
}

/** Download one room-chat attachment (room members/admins). */
export async function voiceRoomChatAttachDownload(request, env,
    messageId) {
  const __ctx = await roomContext(request, env); env = __ctx.env; const { actor } = __ctx;
  await assertNotRoomBanned(env, actor);
  const row = await first(env,
    `SELECT attach_kind, attach_name, attach_mime, attach_size,
       attach_duration_ms,
       attach_key, attach_base64, contact_name, contact_phone
     FROM voice_room_messages
     WHERE id = ? AND room_id = ? AND deleted_at IS NULL
       AND attach_kind != '' AND attach_kind != 'contact'`,
    messageId, roomIdOf(env));
  if (!row) {
    throw new ApiError(404, "attachment_not_found",
      "This file was not found.");
  }
  return attachmentDownload(env, row, request);
}

/** Play one room-chat audio attachment in place (2026-12-22
 *  bundle: voice-style Play for audio files in the room). */
export async function voiceRoomChatAudio(request, env, messageId) {
  const __ctx = await roomContext(request, env); env = __ctx.env; const { actor } = __ctx;
  await assertNotRoomBanned(env, actor);
  const row = await first(env,
    `SELECT attach_kind, attach_name, attach_mime, attach_size,
       attach_duration_ms,
       attach_key, attach_base64, contact_name, contact_phone
     FROM voice_room_messages
     WHERE id = ? AND room_id = ? AND deleted_at IS NULL
       AND attach_kind = 'audio'`,
    messageId, roomIdOf(env));
  if (!row) {
    throw new ApiError(404, "voice_not_found",
      "This audio was not found.");
  }
  const bytes = await readAttachmentBytes(env, row);
  if (!bytes) {
    throw new ApiError(404, "voice_not_found",
      "This audio was not found.");
  }
  return byteRangeResponse(request, bytes, {
    "content-type": row.attach_mime || "audio/mpeg",
    "cache-control": "private, max-age=86400",
  });
}

/** Delete my own room message (admins use the admin endpoint). */
export async function voiceRoomChatDelete(request, env, messageId) {
  const __ctx = await roomContext(request, env); env = __ctx.env; const { actor } = __ctx;
  const row = await first(env,
    `SELECT * FROM voice_room_messages
      WHERE id = ? AND room_id = ? AND deleted_at IS NULL`,
    messageId, roomIdOf(env));
  if (!row) {
    throw new ApiError(404, "message_not_found", "Message not found.");
  }
  if (row.user_id !== actor.id && actor.kind !== "admin") {
    throw new ApiError(403, "not_your_message",
      "You can only delete your own message. "
      + "آپ صرف اپنا پیغام حذف کر سکتے ہیں۔");
  }
  await deleteAttachmentObject(env, row);
  await run(env,
    `UPDATE voice_room_messages SET deleted_at = ?, deleted_by = ?,
       attach_base64 = NULL, attach_key = NULL
      WHERE id = ?`, nowIso(), actor.id, messageId);
  return ok({ deleted: true, message: "Message deleted." });
}

// ---------- Reports (message / member / mic behaviour) ----------

/**
 * Report a room message (POST /chat/:id/report) or a member
 * (POST /report { targetUserId, kind, reason }). The snapshot is
 * copied at report time so it survives deletion. Like public-chat
 * reports, reporting is never silenced by a mute or ban: only a
 * blocked account is rejected, by the auth guard. One report per
 * member per message; 5 reports per hour.
 */
export async function voiceRoomReport(request, env, messageId = null, ctx) {
  // No feature gate: a safety report must work even if the room was
  // just switched off.
  const __ctx = await roomContext(request, env, { gate: false }); env = __ctx.env; const { actor } = __ctx;
  const body = await readBody(request, 8192);
  const reason = cleanString(pick(body, "reason", "body", "text"),
    VOICE_CHAT_MAX_LENGTH + 1);
  if (reason.length > VOICE_CHAT_MAX_LENGTH) {
    throw new ApiError(400, "message_too_long",
      "Reason is too long. Keep it under "
      + `${VOICE_CHAT_MAX_LENGTH} characters.`);
  }
  let targetUserId = cleanString(
    pick(body, "targetUserId", "target_user_id", "userId"), 100);
  let targetName = "";
  let snapshotBody = "";
  let kind = cleanString(pick(body, "kind"), 20).toLowerCase();
  const msgId = messageId
    || cleanString(pick(body, "messageId", "message_id"), 100) || null;
  if (msgId) {
    const target = await first(env,
      `SELECT * FROM voice_room_messages
        WHERE id = ? AND room_id = ?`, msgId, roomIdOf(env));
    if (!target) {
      throw new ApiError(404, "report_message_not_found",
        "That message is no longer available. "
        + "یہ پیغام اب موجود نہیں ہے۔");
    }
    targetUserId = target.user_id;
    targetName = target.name || "Member";
    snapshotBody = String(target.body || "")
      + (attachmentSummary(target)
        ? " [" + attachmentSummary(target) + "]" : "");
    kind = "message";
  } else if (kind === "room") {
    // Whole-room report (owner 2026-12-29): anyone in the
    // room, host included, and Admin monitoring, can report
    // the room itself with written matter. Evidence snapshot
    // below keeps room title/kind and recent messages.
    const reg = await first(env,
      "SELECT * FROM voice_rooms WHERE id = ?", roomIdOf(env))
      .catch(() => null);
    targetUserId = reg?.host_user_id || "room";
    targetName = reg ? `${reg.title} (${reg.kind || "room"})`
      : "Voice room";
    snapshotBody = `Whole voice room report: ${targetName}`;
  } else {
    if (!["user", "mic"].includes(kind)) kind = "user";
    if (!targetUserId) {
      throw new ApiError(400, "target_required",
        "Choose the member you want to report.");
    }
    const presence = await presenceOf(env, targetUserId);
    const user = isAdminActorId(targetUserId) ? null
      : await getUserById(env, targetUserId);
    if (!presence && !user && !isAdminActorId(targetUserId)) {
      throw new ApiError(404, "user_not_found", "User not found.");
    }
    targetName = presence?.name || user?.name || "Admin team";
  }
  if (kind !== "room" && targetUserId === actor.id) {
    throw new ApiError(400, "report_own_message",
      "You cannot report yourself. آپ اپنی رپورٹ نہیں کر سکتے۔");
  }
  if (!reason) {
    throw new ApiError(400, "report_reason_required",
      "Write a reason first, then send the report. "
      + "پہلے وجہ لکھیں، پھر رپورٹ بھیجیں۔");
  }
  if (msgId) {
    const already = await first(env,
      `SELECT id FROM voice_room_reports
        WHERE reporter_id = ? AND message_id = ? LIMIT 1`,
      actor.id, msgId);
    if (already) {
      return ok({
        reported: true, alreadyReported: true,
        message: "You already reported this message. The admin "
          + "team can see your report. "
          + "آپ اس پیغام کی رپورٹ پہلے ہی کر چکے ہیں۔",
      });
    }
  }
  if (!msgId) {
    const recent = await first(env,
      `SELECT id FROM voice_room_reports
        WHERE reporter_id = ? AND target_user_id = ?
          AND kind = ? AND status = 'open'
          AND created_at > ? LIMIT 1`,
      actor.id, targetUserId, kind,
      new Date(Date.now() - 3600_000).toISOString());
    if (recent) {
      return ok({
        reported: true, alreadyReported: true,
        message: "You already reported this member. The "
          + "admin team can see your report.",
      });
    }
  }
  // Context snapshot for the admin team: event state, target
  // presence/seat and the last few room messages, copied now
  // so it survives deletion or the member leaving.
  try {
    const room = await roomRow(env);
    const event = eventState(room);
    const seat = await first(env,
      `SELECT seat_no FROM voice_room_seats
        WHERE room_id = ? AND user_id = ?`,
      roomIdOf(env), targetUserId);
    const recentMsgs = await all(env,
      `SELECT name, body FROM voice_room_messages
        WHERE room_id = ? AND deleted_at IS NULL
        ORDER BY seq DESC LIMIT 5`, roomIdOf(env));
    const context = [
      "Report window: 2 minutes before + 1 minute after "
        + "= 3 minutes total; previous 5 room messages "
        + "below, next 1 message is added when it arrives. "
        + "Audio files are per-mic only where a recording "
        + "was running (event/Official room, host phone); "
        + "no silent always-on recording is kept.",
      event.active ? "Official room/event running: "
        + (event.title || "Official room") : "No event running",
      seat ? "Target on mic seat " + seat.seat_no
        : "Target not on a mic seat",
      "Recent room messages: " + recentMsgs.reverse()
        .map((m) => `${m.name}: ${String(m.body || "")
          .slice(0, 200)}`).join(" | "),
    ].join(". ");
    snapshotBody = (snapshotBody
      ? snapshotBody + "\n" : "") + "[Context] " + context;
  } catch { /* report must still send without context */ }
  await rateLimit(env, `voice-report:${actor.id}`, 5, 3600);
  const id = crypto.randomUUID();
  try {
    await run(env,
      `INSERT INTO voice_room_reports
         (id, room_id, reporter_id, reporter_name, target_user_id,
          target_name, kind, message_id, snapshot_body, reason,
          status, created_at)
       VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'open', ?)`,
      id, roomIdOf(env), actor.id, actor.name, targetUserId,
      targetName, kind, msgId, snapshotBody, reason, nowIso());
  } catch (err) {
    if (/unique|constraint/i.test(String(err?.message || err))) {
      return ok({
        reported: true, alreadyReported: true,
        message: "You already reported this message. The admin "
          + "team can see your report. "
          + "آپ اس پیغام کی رپورٹ پہلے ہی کر چکے ہیں۔",
      });
    }
    throw err;
  }
  await logSecurityEvent(env, "voice_room_reported",
    `${kind}:${targetUserId}`, "", actor.kind === "user" ? actor.id : null);
  await schedulePush(ctx, notifyVoiceRoomReport(env, {
    reporterName: actor.name, targetName, reason,
  }));
  return ok({
    reported: true, alreadyReported: false, reportId: id,
    message: "Report sent to the admin team. "
      + "رپورٹ ایڈمن ٹیم کو بھیج دی گئی ہے۔",
  }, 201);
}

/** Unread (open, never read by an admin) reports, for admin stats. */
export async function unreadVoiceRoomReportCount(env) {
  await ensureVoiceRoomTables(env);
  const row = await first(env,
    `SELECT COUNT(*) AS n FROM voice_room_reports
      WHERE status = 'open' AND read_by_admin_at IS NULL`);
  return Number(row?.n) || 0;
}

// ---------- RTC / SDP proxy (provider secrets stay server-side) ----------

function cleanSdp(body, expectedType) {
  const sd = pick(body, "sessionDescription", "session_description")
    || body;
  const type = cleanString(sd?.type, 20).toLowerCase();
  const sdp = typeof sd?.sdp === "string" ? sd.sdp : "";
  if (type !== expectedType || !sdp.includes("v=0")
      || sdp.length > 200_000) {
    throw new ApiError(400, "sdp_invalid",
      "The voice connection offer could not be read. "
      + "Please reconnect. آواز کا رابطہ پڑھا نہیں جا سکا۔ "
      + "دوبارہ جوڑیں۔");
  }
  return { type, sdp };
}

async function requireOwnSfuSession(env, actor, body) {
  const sessionId = cleanString(
    pick(body, "sessionId", "session_id"), 200);
  const presence = await presenceOf(env, actor.id);
  if (!presence) {
    throw new ApiError(409, "not_joined",
      "Join the Live Voice Room first. "
      + "پہلے لائیو وائس روم میں شامل ہوں۔");
  }
  if (!sessionId || presence.sfu_session_id !== sessionId) {
    throw new ApiError(409, "voice_session_mismatch",
      "The voice connection is out of date. Please reconnect. "
      + "آواز کا رابطہ پرانا ہو گیا ہے۔ دوبارہ جوڑیں۔");
  }
  return { sessionId, presence };
}

/** Shared SDP validation for guest sessions (livestudio.js). */
export function cleanRtcSdp(body, expectedType) {
  return cleanSdp(body, expectedType);
}

/** Shared provider-track shape for guest sessions. */
export function rtcProviderTracksOut(data) {
  return providerTracksOut(data);
}

function providerTracksOut(data) {
  const tracks = Array.isArray(data?.tracks) ? data.tracks : [];
  return tracks.map((t) => ({
    mid: t.mid ?? null,
    trackName: t.trackName || "",
    sessionId: t.sessionId || "",
    ...(t.errorCode ? { errorCode: t.errorCode } : {}),
    ...(t.errorDescription
      ? { errorDescription: String(t.errorDescription).slice(0, 300) }
      : {}),
  }));
}

/**
 * Create one SFU session for my single PeerConnection (publish and
 * subscribe share it) and return ICE servers (short-lived TURN
 * credentials when TURN is set up, STUN otherwise).
 */
export async function voiceRoomRtcSession(request, env) {
  const __ctx = await roomContext(request, env); env = __ctx.env; const { actor, room } = __ctx;
  await assertNotRoomBanned(env, actor);
  if (!(await presenceOf(env, actor.id))) {
    throw new ApiError(409, "not_joined",
      "Join the Live Voice Room first. "
      + "پہلے لائیو وائس روم میں شامل ہوں۔");
  }
  await rateLimit(env, `voice-rtc-session:${actor.id}`, 20, 60);
  assertSfuConfigured(env);
  const provider = providerFor(room);
  const { sessionId } = await provider.createSession(env);
  await run(env,
    `UPDATE voice_room_presence SET sfu_session_id = ?,
        sfu_session_at = ?, last_seen_at = ?
      WHERE room_id = ? AND user_id = ?`,
    sessionId, nowIso(), nowIso(), roomIdOf(env), actor.id);
  // A fresh session has published nothing yet.
  await run(env,
    `UPDATE voice_room_seats SET published_mic = 0,
        published_music = 0, music_on = 0
      WHERE room_id = ? AND user_id = ?`,
    roomIdOf(env), actor.id);
  const ice = await provider.iceServers(env, actor);
  return ok({
    provider: room.provider || "cloudflare",
    sessionId,
    iceServers: ice.iceServers,
    turnConfigured: ice.turnConfigured,
    ...(ice.turnConfigured ? {} : {
      setupWarning:
        "Some networks may not connect yet. Voice still works "
        + "on most connections.",
    }),
  }, 201);
}

export async function voiceRoomRtcIceServers(request, env) {
  const __ctx = await roomContext(request, env); env = __ctx.env; const { actor, room } = __ctx;
  await assertNotRoomBanned(env, actor);
  assertSfuConfigured(env);
  const ice = await providerFor(room).iceServers(env, actor);
  return ok({
    provider: room.provider || "cloudflare",
    iceServers: ice.iceServers,
    turnConfigured: ice.turnConfigured,
  });
}

/**
 * Publish my mic and/or music track. Body:
 * { sessionId, sessionDescription: {type:"offer", sdp},
 *   tracks: [{ mid, kind: "mic"|"music" }] }
 * Server checks seat, mic mute/ban, event host rule and the music
 * grant before any SDP reaches the provider. Track names are fixed
 * by the server ("mic" / "music") so subscribers can rely on them.
 */
export async function voiceRoomRtcPublish(request, env) {
  const __ctx = await roomContext(request, env); env = __ctx.env; const { actor, room } = __ctx;
  await assertNotRoomBanned(env, actor);
  const body = await readBody(request, 262_144);
  const { sessionId } = await requireOwnSfuSession(env, actor, body);
  await rateLimit(env, `voice-rtc-publish:${actor.id}`, 60, 60);
  const seat = await seatOf(env, actor.id);
  if (!seat) {
    throw new ApiError(403, "no_mic_seat",
      "Take a mic seat first, then turn on your mic. "
      + "پہلے مائیک سیٹ لیں، پھر مائیک آن کریں۔");
  }
  const bans = actor.kind === "admin" ? {} : await banMap(env, actor.id);
  if (bans.mic) {
    throw new ApiError(403, "voice_mic_banned",
      "You are not allowed to use the mic in the Live Voice Room. "
      + "آپ کو لائیو وائس روم میں مائیک کی اجازت نہیں ہے۔");
  }
  const event = eventState(room);
  const standing = await hostStanding(env, actor);
  if (event.active && !standing.isHost) {
    throw new ApiError(403, "event_hosts_only",
      "An event is running. Only granted hosts can use the mic "
      + "and music during the event. "
      + "ایونٹ چل رہا ہے۔ صرف مقررہ میزبان مائیک اور موسیقی "
      + "استعمال کر سکتے ہیں۔");
  }
  const rawTracks = Array.isArray(body.tracks) ? body.tracks : [];
  if (!rawTracks.length || rawTracks.length > 2) {
    throw new ApiError(400, "tracks_invalid",
      "Publish the mic track, the music track, or both.");
  }
  const tracks = [];
  const kinds = new Set();
  for (const t of rawTracks) {
    const kind = cleanString(t?.kind || t?.trackName, 20).toLowerCase();
    const mid = cleanString(t?.mid, 20);
    if (!["mic", "music"].includes(kind) || !mid || kinds.has(kind)) {
      throw new ApiError(400, "tracks_invalid",
        "Each track needs a mid and kind mic or music, once each.");
    }
    kinds.add(kind);
    if (kind === "mic" && (seat.mic_muted || bans.mic_mute)) {
      throw new ApiError(403, "voice_mic_muted",
        "Your mic is muted by the admin team. "
        + "ایڈمن ٹیم نے آپ کا مائیک خاموش کر دیا ہے۔");
    }
    if (kind === "music" && !standing.musicAllowed) {
      throw new ApiError(403, "music_not_granted",
        "Music is only for hosts the admin team has granted. "
        + "موسیقی صرف ان میزبانوں کے لیے ہے جنہیں ایڈمن ٹیم نے "
        + "اجازت دی ہے۔");
    }
    tracks.push({ location: "local", mid, trackName: kind });
  }
  const sessionDescription = cleanSdp(body, "offer");
  const data = await providerFor(room).publish(
    env, sessionId, sessionDescription, tracks);
  const outTracks = providerTracksOut(data).map((t, i) => ({
    ...t, kind: tracks[i]?.trackName || t.trackName,
  }));
  for (const t of outTracks) {
    if (t.errorCode) continue;
    if (t.kind === "mic") {
      await run(env,
        `UPDATE voice_room_seats SET published_mic = 1
          WHERE room_id = ? AND user_id = ?`,
        roomIdOf(env), actor.id);
    }
    if (t.kind === "music") {
      await run(env,
        `UPDATE voice_room_seats SET published_music = 1
          WHERE room_id = ? AND user_id = ?`,
        roomIdOf(env), actor.id);
    }
  }
  await touchPresence(env, room, actor);
  return ok({
    provider: room.provider || "cloudflare",
    sessionId,
    sessionDescription: data.sessionDescription || null,
    tracks: outTracks,
    published: outTracks.some((t) => !t.errorCode),
  });
}

/**
 * Subscribe to seated publishers. Body:
 * { sessionId, tracks: [{ publisherUserId, kind }] }
 * (publisherSessionId + trackName also accepted.) Every target is
 * validated against the current seated publishers, so a client
 * cannot subscribe to arbitrary provider sessions. The provider
 * answer is an offer: apply it, create an answer, then POST
 * /rtc/renegotiate. Map received tracks by mid.
 */
export async function voiceRoomRtcSubscribe(request, env) {
  const __ctx = await roomContext(request, env); env = __ctx.env; const { actor, room } = __ctx;
  await assertNotRoomBanned(env, actor);
  const body = await readBody(request, 65_536);
  const { sessionId } = await requireOwnSfuSession(env, actor, body);
  await rateLimit(env, `voice-rtc-subscribe:${actor.id}`, 120, 60);
  const rawTracks = Array.isArray(body.tracks) ? body.tracks : [];
  if (!rawTracks.length || rawTracks.length > 24) {
    throw new ApiError(400, "tracks_invalid",
      "Choose at least one publisher track to listen to.");
  }
  const seats = await all(env,
    `SELECT s.*, p.sfu_session_id, p.name
       FROM voice_room_seats s
       JOIN voice_room_presence p
         ON p.room_id = s.room_id AND p.user_id = s.user_id
      WHERE s.room_id = ? AND p.sfu_session_id IS NOT NULL`,
    roomIdOf(env));
  const wanted = [];
  for (const t of rawTracks) {
    const kind = cleanString(t?.kind || t?.trackName, 20).toLowerCase();
    const publisherUserId = cleanString(
      t?.publisherUserId || t?.userId, 100);
    const publisherSessionId = cleanString(
      t?.publisherSessionId || t?.sessionId, 200);
    if (!["mic", "music"].includes(kind)
        || (!publisherUserId && !publisherSessionId)) {
      throw new ApiError(400, "tracks_invalid",
        "Each track needs publisherUserId and kind mic or music.");
    }
    const seat = seats.find((s) => publisherUserId
      ? s.user_id === publisherUserId
      : s.sfu_session_id === publisherSessionId);
    const published = seat && (kind === "mic"
      ? seat.published_mic : seat.published_music);
    if (!seat || !published) {
      throw new ApiError(409, "publisher_not_available",
        "That speaker is no longer publishing. Refresh the room "
        + "and try again. وہ مقرر اب نشر نہیں کر رہا۔ روم تازہ کر "
        + "کے دوبارہ کوشش کریں۔",
        { publisherUserId: publisherUserId || seat?.user_id || "" });
    }
    wanted.push({
      location: "remote",
      sessionId: seat.sfu_session_id,
      trackName: kind,
      publisherUserId: seat.user_id,
      kind,
    });
  }
  const data = await providerFor(room).subscribe(
    env, sessionId,
    wanted.map(({ location, sessionId: sid, trackName }) =>
      ({ location, sessionId: sid, trackName })));
  const outTracks = providerTracksOut(data).map((t, i) => {
    const match = wanted.find((w) =>
      w.sessionId === t.sessionId && w.kind === t.trackName)
      || wanted[i] || {};
    return {
      ...t,
      kind: match.kind || t.trackName,
      publisherUserId: match.publisherUserId || "",
    };
  });
  await touchPresence(env, room, actor);
  return ok({
    provider: room.provider || "cloudflare",
    sessionId,
    // Provider offer; answer it via /rtc/renegotiate. Null when the
    // provider needed no renegotiation for these tracks.
    sessionDescription: data.sessionDescription || null,
    requiresRenegotiation: Boolean(data.sessionDescription),
    tracks: outTracks,
  });
}

export async function voiceRoomRtcRenegotiate(request, env) {
  const __ctx = await roomContext(request, env); env = __ctx.env; const { actor, room } = __ctx;
  await assertNotRoomBanned(env, actor);
  const body = await readBody(request, 262_144);
  const { sessionId } = await requireOwnSfuSession(env, actor, body);
  await rateLimit(env, `voice-rtc-renegotiate:${actor.id}`, 120, 60);
  const sessionDescription = cleanSdp(body, "answer");
  const data = await providerFor(room).renegotiate(
    env, sessionId, sessionDescription);
  await touchPresence(env, room, actor);
  return ok({
    provider: room.provider || "cloudflare",
    sessionId, renegotiated: true,
    sessionDescription: data.sessionDescription || null,
  });
}

/**
 * Close tracks on my session. Body { sessionId, tracks: [{mid,
 * kind?}] }. Closing my mic/music kind also clears the published
 * flag so other clients stop subscribing to it.
 */
export async function voiceRoomRtcCloseTracks(request, env) {
  const __ctx = await roomContext(request, env); env = __ctx.env; const { actor, room } = __ctx;
  const body = await readBody(request, 65_536);
  const { sessionId } = await requireOwnSfuSession(env, actor, body);
  const rawTracks = Array.isArray(body.tracks) ? body.tracks : [];
  if (!rawTracks.length || rawTracks.length > 24) {
    throw new ApiError(400, "tracks_invalid",
      "Choose at least one track to close.");
  }
  const tracks = [];
  const kinds = [];
  for (const t of rawTracks) {
    const mid = cleanString(t?.mid, 20);
    if (!mid) {
      throw new ApiError(400, "tracks_invalid",
        "Each track to close needs its mid.");
    }
    tracks.push({ mid });
    const kind = cleanString(t?.kind || t?.trackName, 20).toLowerCase();
    if (["mic", "music"].includes(kind)) kinds.push(kind);
  }
  const data = await providerFor(room).closeTracks(
    env, sessionId, tracks);
  for (const kind of kinds) {
    await run(env,
      `UPDATE voice_room_seats SET
         published_mic = CASE WHEN ? = 'mic' THEN 0
           ELSE published_mic END,
         published_music = CASE WHEN ? = 'music' THEN 0
           ELSE published_music END,
         music_on = CASE WHEN ? = 'music' THEN 0 ELSE music_on END
       WHERE room_id = ? AND user_id = ?`,
      kind, kind, kind, roomIdOf(env), actor.id);
  }
  return ok({
    provider: room.provider || "cloudflare",
    sessionId, closed: true,
    tracks: providerTracksOut(data),
    sessionDescription: data.sessionDescription || null,
  });
}

// ---------- Admin endpoints (separate voice rights) ----------

const VOICE_RIGHTS = [
  "voiceRoomModeration", "voiceRoomEvent", "voiceRoomRecording",
  "voiceRoomHostGrant", "voiceRoomSettings",
];

async function adminRoomContext(request, env, ...rights) {
  env = await scopedRequestEnv(request, env);
  const admin = await requirePermission(request, env,
    ...(rights.length ? rights : VOICE_RIGHTS));
  const room = await roomRow(env);
  await sweepRoom(env, room);
  return { admin, room, env };
}

function adminActor(admin) {
  return {
    kind: "admin", id: `admin:${admin.id}`, name: "Admin team",
    admin, permissions: effectivePermissions(admin),
  };
}

async function adminStatePayload(env, room, admin) {
  const actor = adminActor(admin);
  const state = await buildState(env, room, actor);
  const hosts = await all(env,
    `SELECT h.*, u.name AS user_name FROM voice_room_hosts h
       LEFT JOIN users u ON u.id = h.user_id
      WHERE h.room_id = ?
        AND (h.expires_at IS NULL OR h.expires_at > ?)
      ORDER BY h.granted_at ASC`, roomIdOf(env), nowIso());
  const bans = await all(env,
    `SELECT b.*, u.name AS user_name FROM voice_room_bans b
       LEFT JOIN users u ON u.id = b.user_id
      WHERE b.room_id = ?
        AND (b.expires_at IS NULL OR b.expires_at > ?)
      ORDER BY b.created_at DESC`, roomIdOf(env), nowIso());
  return {
    state,
    settings: {
      provider: room.provider || "cloudflare",
      supportedProviders: Object.keys(PROVIDERS),
      title: room.title || "Live Voice Room",
      seatCount: room.seat_count,
      idleReleaseSeconds: room.idle_release_seconds,
      idleWarningSeconds: room.idle_warning_seconds,
      audioBitrateKbps: room.audio_bitrate_kbps,
      freeLimitWarningPercent: room.free_limit_warning_percent,
      musicMembersAllowed: await musicMembersAllowed(env),
      adminSeatCounted: await adminSeatCounted(env),
      officialMicRequestsAllowed: await officialMicRequestsAllowed(env),
      adminDefaultMic: await adminDefaultMic(env),
      featureState: state.room.featureState,
    },
    hosts: hosts.map((h) => ({
      userId: h.user_id, name: h.user_name || "Member",
      musicAllowed: Boolean(h.music_allowed),
      grantedBy: h.granted_by, grantedAt: h.granted_at,
      expiresAt: h.expires_at || null,
    })),
    bans: bans.map((b) => ({
      userId: b.user_id, name: b.user_name || "Member",
      kind: b.kind, reason: b.reason || "",
      bannedBy: b.banned_by, createdAt: b.created_at,
      expiresAt: b.expires_at || null,
    })),
    moderators: (await all(env,
      `SELECT m.*, u.name AS user_name FROM voice_room_moderators m
         LEFT JOIN users u ON u.id = m.user_id
        WHERE m.room_id = ? ORDER BY m.granted_at ASC`,
      roomIdOf(env))).map((m) => ({
        userId: m.user_id, name: m.user_name || "Member",
        grantedBy: m.granted_by, grantedAt: m.granted_at,
      })),
    usage: await usageSummary(env, room, 7),
    unreadReports: await unreadVoiceRoomReportCount(env),
    // Setup guidance: names of missing Worker secrets only.
    missingSecrets: missingSecretNames(env),
    permissions: effectivePermissions(admin),
  };
}

/** Admin room overview: state + settings + hosts + bans + usage. */
export async function adminVoiceRoom(request, env) {
  // Any team admin may see/join (owner 2026-12-18); control
  // actions below still require their separate voice rights.
  const admin = await requireAdmin(request, env);
  const room = await roomRow(env);
  await sweepRoom(env, room);
  const payload = await adminStatePayload(env, room, admin);
  const perms = effectivePermissions(admin);
  if (!perms.voiceRoomModeration && !perms.voiceRoomSettings
      && admin.role !== "owner") {
    payload.hosts = [];
    payload.bans = [];
    payload.moderators = [];
    payload.missingSecrets = [];
  }
  return ok(payload);
}

export async function adminVoiceRoomSettings(request, env) {
  const __ctx = await adminRoomContext(
    request, env, "voiceRoomSettings"); env = __ctx.env; const { admin, room } = __ctx;
  const body = await readBody(request, 8192);
  const provider = body.provider === undefined
    ? room.provider
    : cleanString(body.provider, 40).toLowerCase();
  if (!PROVIDERS[provider]) {
    throw new ApiError(400, "provider_not_available",
      "That voice provider is not available yet. "
      + `Available: ${Object.keys(PROVIDERS).join(", ")}.`);
  }
  const seatCount = body.seatCount === undefined
    ? room.seat_count
    : intIn(body.seatCount, 1, 50, room.seat_count);
  const idleRelease = body.idleReleaseSeconds === undefined
    ? room.idle_release_seconds
    : intIn(body.idleReleaseSeconds, 30, 3600,
      room.idle_release_seconds);
  const idleWarning = body.idleWarningSeconds === undefined
    ? Math.min(room.idle_warning_seconds, idleRelease)
    : intIn(body.idleWarningSeconds, 5, idleRelease,
      Math.min(room.idle_warning_seconds, idleRelease));
  const bitrate = body.audioBitrateKbps === undefined
    ? room.audio_bitrate_kbps
    : intIn(body.audioBitrateKbps, 8, 128, room.audio_bitrate_kbps);
  const warningPercent = body.freeLimitWarningPercent === undefined
    ? room.free_limit_warning_percent
    : intIn(body.freeLimitWarningPercent, 1, 100,
      room.free_limit_warning_percent);
  const title = body.title === undefined
    ? room.title : cleanString(body.title, 120) || room.title;
  if (body.musicMembersAllowed !== undefined) {
    await setSetting(env, "voice_music_members",
      boolVal(body.musicMembersAllowed) ? "on" : "off");
  }
  if (body.officialMicRequestsAllowed !== undefined) {
    if (admin.role !== "owner") {
      throw new ApiError(403, "official_room_owner_only",
        "Only the Owner can allow or disallow mic requests "
        + "in the Official room.");
    }
    await setSetting(env, "voice_official_mic_requests",
      boolVal(body.officialMicRequestsAllowed)
        ? "on" : "off");
  }
  if (body.adminSeatCounted !== undefined) {
    await setSetting(env, "voice_admin_seat_counted",
      boolVal(body.adminSeatCounted) ? "on" : "off");
  }
  if (body.adminDefaultMic !== undefined) {
    if (admin.role !== "owner") {
      throw new ApiError(403, "admin_default_mic_owner_only",
        "Only the Owner can turn Admin default mic on or off.");
    }
    await setSetting(env, "voice_admin_default_mic",
      boolVal(body.adminDefaultMic) ? "on" : "off");
  }
  await run(env,
    `UPDATE voice_room_state SET provider = ?, title = ?,
        seat_count = ?, idle_release_seconds = ?,
        idle_warning_seconds = ?, audio_bitrate_kbps = ?,
        free_limit_warning_percent = ?, updated_at = ?,
        updated_by = ?
      WHERE room_id = ?`,
    provider, title, seatCount, idleRelease, idleWarning, bitrate,
    warningPercent, nowIso(), admin.id, roomIdOf(env));
  const fresh = await roomRow(env);
  await sweepRoom(env, fresh); // releases seats above a shrunk count
  await logSecurityEvent(env, "voice_room_settings_changed",
    `seats=${seatCount} idle=${idleRelease} provider=${provider} `
    + `by ${admin.email}`, "");
  return ok({
    ...(await adminStatePayload(env, fresh, admin)),
    message: "Live Voice Room settings saved.",
  });
}

/**
 * Event mode: { enabled, title, startsAt, endsAt }. While the
 * event is active only granted hosts (and admin actors) can take a
 * seat, publish mic or play music; everyone else listens, chats
 * and raises a hand. A future startsAt schedules the event without
 * restricting the room until it begins.
 */
export async function adminVoiceRoomEvent(request, env) {
  const __ctx = await adminRoomContext(
    request, env, "voiceRoomEvent"); env = __ctx.env; const { admin } = __ctx;
  env = scopedEnv(env, OFFICIAL_ROOM_ID);
  const room = await roomRow(env);
  const body = await readBody(request, 8192);
  const enabled = body.enabled === undefined
    ? true : boolVal(body.enabled);
  const title = enabled ? "Official room"
    : cleanString(pick(body, "title"), 160);
  const startsAt = parseIso(pick(body, "startsAt", "starts_at"));
  const endsAt = parseIso(pick(body, "endsAt", "ends_at"));
  if (startsAt === undefined || endsAt === undefined) {
    throw new ApiError(400, "event_time_invalid",
      "Event start and end must be valid dates and times.");
  }
  // Owner order 2026-12-29: the Official room is made only
  // by the Owner from the Admin panel, is named "Official
  // room" (never the Owner's name), and the Owner can end it
  // any time. Admins make normal public rooms like everyone.
  // Member event requests are still approved in Approvals.
  if (admin.role !== "owner") {
    throw new ApiError(403, "official_room_owner_only",
      "Only the Owner can start or end the Official room. "
      + "Admins can create a normal public room like "
      + "everyone else.");
  }
  if (enabled && !title) {
    throw new ApiError(400, "event_title_required",
      "Write the event title first.");
  }
  if (startsAt && endsAt && endsAt <= startsAt) {
    throw new ApiError(400, "event_time_invalid",
      "Event end must be after the event start.");
  }
  if (enabled && endsAt && endsAt <= nowIso()) {
    throw new ApiError(400, "event_time_invalid",
      "Event end is already past. Choose a future end time.");
  }
  await run(env,
    `UPDATE voice_room_state SET event_enabled = ?,
        event_title = ?, event_starts_at = ?, event_ends_at = ?,
        recording_active = 0,
        updated_at = ?, updated_by = ?
      WHERE room_id = ?`,
    enabled ? 1 : 0, enabled ? title : (title || room.event_title || ""),
    enabled ? startsAt : null, enabled ? endsAt : null,
    nowIso(), admin.id, roomIdOf(env));
  if (enabled) {
    await run(env,
      `INSERT INTO voice_rooms
         (id, title, description, host_user_id, host_name,
          created_at, visibility, password_hash, kind,
          started_at)
       VALUES (?, 'Official room', '', ?, 'Official BCW room',
          ?, 'public', '', 'official', ?)
       ON CONFLICT(id) DO UPDATE SET title = 'Official room',
         kind = 'official', ended_at = NULL,
         started_at = excluded.created_at`,
      OFFICIAL_ROOM_ID, `admin:${admin.id}`, nowIso(),
      nowIso());
  } else {
    for (const t of ["voice_room_presence", "voice_room_seats",
        "voice_room_hosts", "voice_room_moderators",
        "voice_mic_requests"]) {
      await run(env, `DELETE FROM ${t} WHERE room_id = ?`,
        OFFICIAL_ROOM_ID);
    }
    await run(env, "DELETE FROM voice_rooms WHERE id = ?",
      OFFICIAL_ROOM_ID);
  }
  const fresh = await roomRow(env);
  await sweepRoom(env, fresh); // releases non-host seats if active
  await logSecurityEvent(env,
    enabled ? "voice_room_event_set" : "voice_room_event_stopped",
    `${title} by ${admin.email}`, "");
  const payload = await adminStatePayload(env, fresh, admin);
  return ok({
    ...payload,
    message: !enabled ? "Event mode stopped. The room is open to all."
      : payload.state.room.event.active
        ? `Event "${title}" is live. Only granted hosts can use `
          + "the mic and music."
        : `Event "${title}" is scheduled. The room stays open `
          + "until it starts.",
  });
}

/** Grant/update a host: { musicAllowed, minutes? | expiresAt? }. */
export async function adminVoiceRoomHostGrant(request, env, userId) {
  const __ctx = await adminRoomContext(
    request, env, "voiceRoomHostGrant"); env = __ctx.env; const { admin, room } = __ctx;
  const target = await getUserById(env, userId);
  if (!target) throw new ApiError(404, "user_not_found", "User not found.");
  const body = await readBody(request, 8192);
  const musicAllowed = boolVal(
    pick(body, "musicAllowed", "music_allowed"));
  let expiresAt = parseIso(pick(body, "expiresAt", "expires_at"));
  if (expiresAt === undefined) {
    throw new ApiError(400, "expiry_invalid",
      "Host expiry must be a valid date and time.");
  }
  const minutes = Number(pick(body, "minutes"));
  if (!expiresAt && Number.isFinite(minutes) && minutes > 0) {
    expiresAt = new Date(Date.now()
      + Math.min(minutes, 60 * 24 * 30) * 60_000).toISOString();
  }
  await run(env,
    `INSERT INTO voice_room_hosts
       (room_id, user_id, music_allowed, granted_by, granted_at,
        expires_at)
     VALUES (?, ?, ?, ?, ?, ?)
     ON CONFLICT(room_id, user_id) DO UPDATE SET
       music_allowed = excluded.music_allowed,
       granted_by = excluded.granted_by,
       granted_at = excluded.granted_at,
       expires_at = excluded.expires_at`,
    roomIdOf(env), userId, musicAllowed ? 1 : 0, admin.id,
    nowIso(), expiresAt || null);
  await logSecurityEvent(env, "voice_room_host_granted",
    `${target.name} music=${musicAllowed ? "on" : "off"} `
    + `by ${admin.email}`, "", userId);
  return ok({
    ...(await adminStatePayload(env, room, admin)),
    message: `${target.name} is now a host`
      + `${musicAllowed ? " with music allowed" : ""}.`,
  });
}

export async function adminVoiceRoomHostRevoke(request, env, userId) {
  const __ctx = await adminRoomContext(
    request, env, "voiceRoomHostGrant"); env = __ctx.env; const { admin, room } = __ctx;
  const target = await getUserById(env, userId);
  if (!target) throw new ApiError(404, "user_not_found", "User not found.");
  await run(env,
    "DELETE FROM voice_room_hosts WHERE room_id = ? AND user_id = ?",
    roomIdOf(env), userId);
  // During an active event a revoked host also loses the seat.
  const fresh = await roomRow(env);
  await sweepRoom(env, fresh);
  await logSecurityEvent(env, "voice_room_host_revoked",
    `${target.name} by ${admin.email}`, "", userId);
  return ok({
    ...(await adminStatePayload(env, fresh, admin)),
    message: `${target.name} is no longer a host.`,
  });
}

/**
 * Recording state only: the Admin phone records locally and the
 * file stays there until the admin downloads/shares it. The server
 * flag makes every client announce the consent notice.
 * Body { active: true|false } (start/stop aliases in the router).
 */
export async function adminVoiceRoomRecording(request, env, forced) {
  const __ctx = await adminRoomContext(
    request, env, "voiceRoomRecording"); env = __ctx.env; const { admin, room } = __ctx;
  const body = forced === undefined
    ? await readBody(request, 4096) : {};
  const active = forced !== undefined ? forced
    : boolVal(pick(body, "active", "recording"));
  if (active && !eventState(room).active) {
    throw new ApiError(409, "recording_event_only",
      "Recording is only during an approved event. No "
      + "approved event is live right now, so recording "
      + "cannot start.");
  }
  await run(env,
    `UPDATE voice_room_state SET recording_active = ?,
        recording_started_by = ?, recording_started_at = ?,
        updated_at = ?, updated_by = ?
      WHERE room_id = ?`,
    active ? 1 : 0, active ? admin.id : null,
    active ? nowIso() : null, nowIso(), admin.id, roomIdOf(env));
  const fresh = await roomRow(env);
  await logSecurityEvent(env,
    active ? "voice_room_recording_started"
      : "voice_room_recording_stopped",
    `by ${admin.email}`, "");
  return ok({
    ...(await adminStatePayload(env, fresh, admin)),
    recording: recordingState(fresh),
    message: active
      ? "Recording state is ON. Everyone in the room is told the "
        + "room is being recorded. Record on this phone and save "
        + "the file here; nothing is uploaded to hosting."
      : "Recording state is OFF.",
  });
}

/**
 * Moderation actions on one member (voiceRoomModeration):
 * mute/unmute (mic), chat-mute/chat-unmute, kick (temporary
 * removal, body minutes, default 10), room-ban/room-unban,
 * mic-ban/mic-unban (bans: body minutes optional, empty =
 * permanent until removed; reason kept admin-side only),
 * seat-release, hand-clear.
 */
async function applyModeration(env, room, by, userId, action, body) {
  if (isAdminActorId(userId)) {
    throw new ApiError(403, "admin_protected",
      "Admin team members cannot be muted, kicked or banned here.");
  }
  const target = await getUserById(env, userId);
  if (!target) throw new ApiError(404, "user_not_found", "User not found.");
  const reason = cleanString(pick(body, "reason"), 500);
  const minutesRaw = Number(pick(body, "minutes"));
  const expiry = (defaultMinutes) => {
    const minutes = Number.isFinite(minutesRaw) && minutesRaw > 0
      ? Math.min(minutesRaw, 60 * 24 * 365) : defaultMinutes;
    return minutes
      ? new Date(Date.now() + minutes * 60_000).toISOString() : null;
  };
  const setBan = async (kind, expiresAt) => {
    await run(env,
      `INSERT INTO voice_room_bans
         (room_id, user_id, kind, reason, banned_by, created_at,
          expires_at)
       VALUES (?, ?, ?, ?, ?, ?, ?)
       ON CONFLICT(room_id, user_id, kind) DO UPDATE SET
         reason = excluded.reason, banned_by = excluded.banned_by,
         created_at = excluded.created_at,
         expires_at = excluded.expires_at`,
      roomIdOf(env), userId, kind, reason, by.id, nowIso(),
      expiresAt);
  };
  const clearBan = async (kind) => {
    await run(env,
      `DELETE FROM voice_room_bans
        WHERE room_id = ? AND user_id = ? AND kind = ?`,
      roomIdOf(env), userId, kind);
  };
  const removeFromRoom = async (seatReason, notice) => {
    const seat = await seatOf(env, userId);
    if (seat) await releaseSeatRow(env, seat, seatReason);
    await run(env,
      "DELETE FROM voice_room_presence WHERE room_id = ? AND user_id = ?",
      roomIdOf(env), userId);
    await clearModerator(env, userId);
    void notice;
  };
  let message = "";
  switch (action) {
    case "mute": {
      await setBan("mic_mute", expiry(null));
      await run(env,
        `UPDATE voice_room_seats SET mic_muted = 1, published_mic = 0
          WHERE room_id = ? AND user_id = ?`,
        roomIdOf(env), userId);
      await run(env,
        `UPDATE voice_room_presence SET speaking = 0, notice = ?
          WHERE room_id = ? AND user_id = ?`,
        "Your mic was muted by the admin team. "
        + "ایڈمن ٹیم نے آپ کا مائیک خاموش کر دیا ہے۔",
        roomIdOf(env), userId);
      message = `${target.name}'s mic is muted.`;
      break;
    }
    case "unmute": {
      await clearBan("mic_mute");
      await run(env,
        `UPDATE voice_room_seats SET mic_muted = 0
          WHERE room_id = ? AND user_id = ?`,
        roomIdOf(env), userId);
      message = `${target.name}'s mic is unmuted.`;
      break;
    }
    case "chat-mute":
      await setBan("chat_mute", expiry(null));
      message = `${target.name} is muted in room chat.`;
      break;
    case "chat-unmute":
      await clearBan("chat_mute");
      message = `${target.name} can write in room chat again.`;
      break;
    case "kick": {
      // Kick bans from this room until it ends; a new room
      // can be joined again (owner 2026-12-29). Cleared on
      // End room / empty-room auto-end.
      await setBan("kick", null);
      await removeFromRoom("kicked");
      message = `${target.name} was removed from the room `
        + "and cannot rejoin this room. A new room can be "
        + "joined again.";
      break;
    }
    case "room-ban": {
      await setBan("room", expiry(null));
      await removeFromRoom("room_banned");
      message = `${target.name} is banned from the Live Voice Room.`;
      break;
    }
    case "room-unban":
      await clearBan("room");
      await clearBan("kick");
      message = `${target.name} can enter the Live Voice Room again.`;
      break;
    case "mic-ban": {
      await setBan("mic", expiry(null));
      const seat = await seatOf(env, userId);
      if (seat) {
        await releaseSeatRow(env, seat, "mic_banned",
          "You are not allowed to use the mic in the Live Voice "
          + "Room. You can still listen and write in chat. "
          + "آپ کو مائیک کی اجازت نہیں ہے۔");
      }
      message = `${target.name} is banned from the mic. `
        + "They can still listen and chat.";
      break;
    }
    case "mic-unban":
      await clearBan("mic");
      message = `${target.name} can use the mic again.`;
      break;
    case "seat-release": {
      const seat = await seatOf(env, userId);
      if (seat) {
        await releaseSeatRow(env, seat, "released_by_admin",
          "Your mic seat was released by the admin team. "
          + "ایڈمن ٹیم نے آپ کی مائیک سیٹ خالی کر دی ہے۔");
      }
      message = seat
        ? `${target.name}'s mic seat ${seat.seat_no} was released.`
        : `${target.name} has no mic seat.`;
      break;
    }
    case "hand-clear":
      await run(env,
        `UPDATE voice_room_presence SET hand_raised_at = NULL
          WHERE room_id = ? AND user_id = ?`,
        roomIdOf(env), userId);
      message = `${target.name}'s raised hand was cleared.`;
      break;
    default:
      throw new ApiError(400, "action_invalid", "Unknown action.");
  }
  await logSecurityEvent(env, `voice_room_${action.replace(/-/g, "_")}`,
    `${target.name}${reason ? ` reason=${reason}` : ""} `
    + `by ${by.label}`, "", userId);
  return { message, target };
}

export async function adminVoiceRoomModerate(request, env, userId, action) {
  const __ctx = await adminRoomContext(
    request, env, "voiceRoomModeration"); env = __ctx.env; const { admin, room } = __ctx;
  const body = await readBody(request, 8192).catch(() => ({}));
  const { message } = await applyModeration(env, room,
    { id: admin.id, label: admin.email }, userId, action, body);
  return ok({
    ...(await adminStatePayload(env, room, admin)),
    action, userId, message,
  });
}

/**
 * Make a present member a temporary room moderator, or remove
 * that standing (voiceRoomModeration right; Owner always). The
 * member must be in the room now. Moderation ends by itself
 * when they leave or go offline; that rule is internal and is
 * never described in public UI or update notes.
 */
export async function adminVoiceRoomModerator(request, env, userId,
    remove) {
  const __ctx = await adminRoomContext(
    request, env, "voiceRoomModeration"); env = __ctx.env; const { admin, room } = __ctx;
  if (isAdminActorId(userId)) {
    throw new ApiError(403, "admin_protected",
      "Admin team members already run the room.");
  }
  const target = await getUserById(env, userId);
  if (!target) throw new ApiError(404, "user_not_found", "User not found.");
  if (remove) {
    await clearModerator(env, userId);
    await logSecurityEvent(env, "voice_room_moderator_removed",
      `${target.name} by ${admin.email}`, "", userId);
    return ok({
      ...(await adminStatePayload(env, room, admin)),
      message: `${target.name} is no longer a room moderator.`,
    });
  }
  const presence = await presenceOf(env, userId);
  if (!presence
      || secondsSince(presence.last_seen_at) > PRESENCE_TTL_SECONDS) {
    throw new ApiError(409, "not_in_room",
      `${target.name} is not in the voice room right now. `
      + "A moderator can be made only while they are in the room.");
  }
  await run(env,
    `INSERT INTO voice_room_moderators
       (room_id, user_id, granted_by, granted_at) VALUES (?, ?, ?, ?)
     ON CONFLICT(room_id, user_id) DO UPDATE SET
       granted_by = excluded.granted_by,
       granted_at = excluded.granted_at`,
    roomIdOf(env), userId, admin.id, nowIso());
  await run(env,
    `UPDATE voice_room_presence SET notice = ?
      WHERE room_id = ? AND user_id = ?`,
    "You are now a moderator in this voice room. "
    + "آپ اب اس وائس روم کے ماڈریٹر ہیں۔",
    roomIdOf(env), userId);
  await logSecurityEvent(env, "voice_room_moderator_granted",
    `${target.name} by ${admin.email}`, "", userId);
  return ok({
    ...(await adminStatePayload(env, room, admin)),
    message: `${target.name} is now a room moderator.`,
  });
}

const MODERATOR_ACTIONS = [
  "mute", "unmute", "chat-mute", "chat-unmute", "kick",
  "seat-release", "hand-clear",
];

/**
 * A temporary moderator moderating from the public app. Subset
 * only: no bans, no granting moderation, and never against the
 * Admin team, an Admin-tagged member, another moderator or
 * themselves. Standing is checked on the server every call and
 * is already gone if they left or went offline (sweepRoom).
 */
export async function voiceRoomModerate(request, env, userId, action) {
  const __ctx = await roomContext(request, env); env = __ctx.env; const { actor, room } = __ctx;
  if (!MODERATOR_ACTIONS.includes(action)) {
    throw new ApiError(403, "moderator_action_not_allowed",
      "That action is for the Admin team only.");
  }
  const adminActor = actor.kind === "admin"
    && Boolean(actor.permissions?.voiceRoomModeration);
  const standing = await hostStanding(env, actor);
  if (!adminActor && !standing.isHost
      && !(await moderatorRow(env, actor.id))) {
    throw new ApiError(403, "not_moderator",
      "Only the host, a room moderator or the Admin team "
      + "can do that.");
  }
  if (userId === actor.id) {
    throw new ApiError(403, "moderator_self",
      "You cannot moderate yourself. Use your own mic controls.");
  }
  if (!adminActor) {
    if (await moderatorRow(env, userId)) {
      throw new ApiError(403, "moderator_protected",
        "Another moderator cannot be moderated here. "
        + "Ask the Admin team.");
    }
    const role = await adminRoleForUser(env, userId).catch(() => null);
    if (role) {
      throw new ApiError(403, "admin_protected",
        "Admin team members cannot be muted or removed here.");
    }
  }
  const body = await readBody(request, 8192).catch(() => ({}));
  const by = adminActor
    ? { id: actor.admin.id, label: actor.admin.email }
    : { id: `host:${actor.id}`,
        label: `host ${actor.name}` };
  const { message } = await applyModeration(
    env, room, by, userId, action, body);
  return ok({
    action, userId, message,
    state: await buildState(env, room, actor),
  });
}

function reportOut(row) {
  return {
    id: row.id, kind: row.kind, roomId: row.room_id,
    reporterId: row.reporter_id, reporterName: row.reporter_name,
    targetUserId: row.target_user_id, targetName: row.target_name,
    messageId: row.message_id || "",
    snapshotBody: row.snapshot_body || "",
    reason: row.reason || "", status: row.status,
    createdAt: row.created_at,
    readByAdminAt: row.read_by_admin_at || null,
    resolvedAt: row.resolved_at || null,
    resolvedBy: row.resolved_by || null,
  };
}

/** Reports list; opening it marks open reports read (not resolved). */
export async function adminVoiceRoomReports(request, env, url, ctx) {
  const __ctx = await adminRoomContext(
    request, env, "voiceRoomModeration"); env = __ctx.env; const { admin } = __ctx;
  const status = cleanString(url.searchParams.get("status"), 20)
    .toLowerCase();
  const rows = ["open", "resolved"].includes(status)
    ? await all(env,
      `SELECT * FROM voice_room_reports WHERE status = ?
        ORDER BY created_at DESC LIMIT 200`, status)
    : await all(env,
      `SELECT * FROM voice_room_reports
        ORDER BY created_at DESC LIMIT 200`);
  const unseen = await all(env,
    `SELECT reporter_id FROM voice_room_reports
     WHERE status = 'open' AND read_by_admin_at IS NULL`);
  await run(env,
    `UPDATE voice_room_reports SET read_by_admin_at = ?
      WHERE status = 'open' AND read_by_admin_at IS NULL`,
    nowIso());
  for (const reporterId of [...new Set(
      unseen.map((r) => r.reporter_id))]) {
    await schedulePush(ctx, notifyUserApproval(env, {
      userId: reporterId, title: "Report seen",
      message: "Your Live Voice Room report has been seen by "
        + "the admin team. Action will be taken as needed.",
      target: "voice-room",
    }));
  }
  void admin;
  return ok({
    reports: rows.map(reportOut),
    unreadReports: 0,
    openReports: rows.filter((r) => r.status === "open").length,
  });
}

export async function adminVoiceRoomReportResolve(request, env, id, resolve, ctx) {
  const __ctx = await adminRoomContext(
    request, env, "voiceRoomModeration"); env = __ctx.env; const { admin } = __ctx;
  const row = await first(env,
    "SELECT * FROM voice_room_reports WHERE id = ?", id);
  if (!row) throw new ApiError(404, "report_not_found", "Report not found.");
  if (resolve) {
    await run(env,
      `UPDATE voice_room_reports SET status = 'resolved',
          resolved_at = ?, resolved_by = ?,
          read_by_admin_at = COALESCE(read_by_admin_at, ?)
        WHERE id = ?`,
      nowIso(), admin.id, nowIso(), id);
  } else {
    await run(env,
      `UPDATE voice_room_reports
          SET read_by_admin_at = COALESCE(read_by_admin_at, ?)
        WHERE id = ?`, nowIso(), id);
  }
  const fresh = await first(env,
    "SELECT * FROM voice_room_reports WHERE id = ?", id);
  await schedulePush(ctx, notifyUserApproval(env, {
    userId: row.reporter_id,
    title: resolve ? "Report resolved" : "Report seen",
    message: resolve
      ? "Your Live Voice Room report has been resolved. "
        + "Action has been taken as needed. Thank you for "
        + "reporting."
      : "Your Live Voice Room report has been seen by the "
        + "admin team. Action will be taken as needed.",
    target: "voice-room",
  }));
  await logSecurityEvent(env,
    resolve ? "voice_room_report_resolved"
      : "voice_room_report_seen",
    `report ${id} by ${admin.email}`, "", row.reporter_id);
  return ok({
    report: reportOut(fresh),
    unreadReports: await unreadVoiceRoomReportCount(env),
    message: resolve ? "Report marked resolved." : "Report marked read.",
  });
}

export async function adminVoiceRoomUsage(request, env, url) {
  const __ctx = await adminRoomContext(request, env); env = __ctx.env; const { room } = __ctx;
  const days = intIn(url.searchParams.get("days"), 1, 366, 30);
  return ok({ usage: await usageSummary(env, room, days) });
}

/**
 * Mic report: per member, mic-seat held seconds and actually-spoke
 * seconds (heartbeat speaking flag) for a Pakistan-date range.
 * ?date=YYYY-MM-DD, or ?from=YYYY-MM-DD&to=YYYY-MM-DD (default
 * today). Open sessions count up to now.
 */
export async function adminVoiceRoomMicReport(request, env, url) {
  env = (await adminRoomContext(
    request, env, "voiceRoomModeration", "voiceRoomSettings")).env;
  const today = pakistanDate();
  const dateOk = (s) => /^\d{4}-\d{2}-\d{2}$/.test(s || "") ? s : null;
  const from = dateOk(url.searchParams.get("from"))
    || dateOk(url.searchParams.get("date")) || today;
  const to = dateOk(url.searchParams.get("to"))
    || dateOk(url.searchParams.get("date")) || from;
  const rows = await all(env,
    `SELECT user_id, MAX(name) AS name, COUNT(*) AS sessions,
       SUM((julianday(COALESCE(ended_at, ?))
            - julianday(started_at)) * 86400) AS held_seconds,
       SUM(spoke_seconds) AS spoke_seconds,
       MIN(started_at) AS first_at, MAX(started_at) AS last_at
     FROM voice_room_mic_sessions
     WHERE room_id = ?
       AND date(started_at, '+5 hours') BETWEEN ? AND ?
     GROUP BY user_id
     ORDER BY spoke_seconds DESC, held_seconds DESC
     LIMIT 500`,
    nowIso(), roomIdOf(env), from, to);
  const members = rows.map((r) => ({
    userId: r.user_id, name: r.name || "Member",
    sessions: r.sessions || 0,
    micHeldSeconds: Math.max(0, Math.round(r.held_seconds || 0)),
    spokeSeconds: Math.round(r.spoke_seconds || 0),
    firstAt: r.first_at, lastAt: r.last_at,
  }));
  return ok({
    from, to, members,
    totals: {
      members: members.length,
      sessions: members.reduce((a, m) => a + m.sessions, 0),
      micHeldSeconds: members.reduce((a, m) => a + m.micHeldSeconds, 0),
      spokeSeconds: members.reduce((a, m) => a + m.spokeSeconds, 0),
    },
  });
}

// ---------- Admin room chat moderation ----------

export async function adminVoiceRoomChatList(request, env, url) {
  env = (await adminRoomContext(request, env, "voiceRoomModeration")).env;
  const before = Number.parseInt(url.searchParams.get("before") || "", 10);
  let rows;
  if (Number.isFinite(before) && before > 0) {
    rows = await all(env,
      `${ROOM_CHAT_SELECT} AND seq < ? ORDER BY seq DESC LIMIT 50`,
      roomIdOf(env), before);
    rows.reverse();
  } else {
    rows = await all(env,
      `${ROOM_CHAT_SELECT} ORDER BY seq DESC LIMIT 50`, roomIdOf(env));
    rows.reverse();
  }
  return ok({
    messages: rows.map((r) => roomMessageOut(r, "")),
    maxLength: VOICE_CHAT_MAX_LENGTH,
  });
}

export async function adminVoiceRoomChatDelete(request, env, messageId) {
  const __ctx = await adminRoomContext(
    request, env, "voiceRoomModeration"); env = __ctx.env; const { admin } = __ctx;
  const row = await first(env,
    `SELECT * FROM voice_room_messages
      WHERE id = ? AND room_id = ? AND deleted_at IS NULL`,
    messageId, roomIdOf(env));
  if (!row) {
    throw new ApiError(404, "message_not_found", "Message not found.");
  }
  await deleteAttachmentObject(env, row);
  await run(env,
    `UPDATE voice_room_messages SET deleted_at = ?, deleted_by = ?,
       attach_base64 = NULL, attach_key = NULL
      WHERE id = ?`, nowIso(), `admin:${admin.id}`, messageId);
  await logSecurityEvent(env, "voice_room_chat_deleted",
    messageId, "", isAdminActorId(row.user_id) ? null : row.user_id);
  return ok({ deleted: true, message: "Room message deleted." });
}

export async function adminVoiceRoomChatClear(request, env) {
  const __ctx = await adminRoomContext(
    request, env, "voiceRoomModeration"); env = __ctx.env; const { admin } = __ctx;
  const count = await first(env,
    `SELECT COUNT(*) AS n FROM voice_room_messages
      WHERE room_id = ? AND deleted_at IS NULL`, roomIdOf(env));
  const fileRows = await all(env,
    `SELECT attach_key FROM voice_room_messages
      WHERE room_id = ? AND deleted_at IS NULL
        AND attach_key IS NOT NULL`, roomIdOf(env));
  for (const r of fileRows) await deleteAttachmentObject(env, r);
  await run(env,
    `UPDATE voice_room_messages SET deleted_at = ?, deleted_by = ?,
       attach_base64 = NULL, attach_key = NULL
      WHERE room_id = ? AND deleted_at IS NULL`,
    nowIso(), `admin:${admin.id}`, roomIdOf(env));
  await logSecurityEvent(env, "voice_room_chat_cleared",
    `${count?.n || 0} messages by ${admin.email}`, "");
  return ok({
    cleared: true, deletedMessages: count?.n || 0,
    message: "Room chat cleared.",
  });
}

// ---------- Member event requests ----------
// Member requests an event inside the room; admin/owner with the
// voiceRoomEvent right approves or rejects in Approvals. Approval
// schedules the event and makes the requester a host for it.
// Server auto-recording is NOT possible with current recording
// infrastructure (recording is Admin-phone only, no server egress
// recorder), so approval does not fake it: recording stays the
// existing Admin-phone recording, ended early with the event.
function eventRequestOut(r) {
  return {
    id: r.id, userId: r.user_id, userName: r.user_name || "",
    title: r.title, description: r.description || "",
    startsAt: r.starts_at, endsAt: r.ends_at || null,
    status: r.status, roomId: r.room_id || null,
    decidedBy: r.decided_by || null,
    decidedAt: r.decided_at || null, createdAt: r.created_at,
  };
}

export async function voiceRoomEventRequestCreate(request, env, ctx) {
  const actor = await requireRoomActor(request, env);
  if (actor.kind !== "user") {
    throw new ApiError(403, "member_only",
      "Event requests are sent from a member account.");
  }
  await ensureVoiceRoomTables(env);
  await rateLimit(env, `event-request:${actor.id}`, 5, 86400);
  const body = await readBody(request, 8192);
  const title = cleanString(pick(body, "title"), 160);
  const description = cleanString(
    pick(body, "description", "details"), 2000);
  const startsAt = parseIso(pick(body, "startsAt", "starts_at"));
  const endsAt = parseIso(pick(body, "endsAt", "ends_at"));
  if (!title) throw new ApiError(400, "event_title_required",
    "Write the event title first.");
  if (!startsAt || startsAt === undefined || endsAt === undefined) {
    throw new ApiError(400, "event_time_invalid",
      "Choose the event start date and time.");
  }
  if (startsAt <= nowIso()) {
    throw new ApiError(400, "event_time_invalid",
      "Event start must be in the future.");
  }
  if (endsAt && endsAt <= startsAt) {
    throw new ApiError(400, "event_time_invalid",
      "Event end must be after the event start.");
  }
  const id = crypto.randomUUID();
  await run(env,
    `INSERT INTO voice_room_event_requests
       (id, room_id, user_id, user_name, title, description,
        starts_at, ends_at, status, created_at)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'pending', ?)`,
    id, roomIdOf(env), actor.id, actor.name, title, description,
    startsAt, endsAt, nowIso());
  await logSecurityEvent(env, "voice_room_event_requested",
    `${title} by ${actor.name}`, "", actor.id);
  const { notifyAdminApproval } = await import("./push.js");
  await schedulePush(ctx, notifyAdminApproval(env, {
    permissionKey: "voiceRoomEvent",
    title: "Event request waiting",
    message: `${actor.name} requested event "${title}".`,
    target: "approvals",
  }));
  const row = await first(env,
    "SELECT * FROM voice_room_event_requests WHERE id = ?", id);
  return ok({ request: eventRequestOut(row),
    message: "Event request sent. It is waiting for approval. "
      + "You will be told the decision. ایونٹ کی درخواست بھیج "
      + "دی گئی ہے۔ یہ منظوری کے انتظار میں ہے۔" }, 201);
}

export async function voiceRoomMyEventRequests(request, env) {
  const actor = await requireRoomActor(request, env);
  await ensureVoiceRoomTables(env);
  const rows = actor.kind === "user" ? await all(env,
    `SELECT * FROM voice_room_event_requests WHERE user_id = ?
     ORDER BY created_at DESC LIMIT 50`, actor.id) : [];
  return ok({ requests: rows.map(eventRequestOut) });
}

export async function pendingEventRequestCount(env) {
  try {
    await ensureVoiceRoomTables(env);
    const row = await first(env,
      `SELECT COUNT(*) AS n FROM voice_room_event_requests
       WHERE status = 'pending'`);
    return Number(row?.n) || 0;
  } catch { return 0; }
}

export async function adminEventRequests(request, env) {
  env = (await adminRoomContext(request, env, "voiceRoomEvent")).env;
  const rows = await all(env,
    `SELECT * FROM voice_room_event_requests
     ORDER BY CASE status WHEN 'pending' THEN 0 ELSE 1 END,
       created_at DESC LIMIT 200`);
  return ok({ requests: rows.map(eventRequestOut),
    pending: rows.filter((r) => r.status === "pending").length });
}

export async function adminEventRequestDecide(request, env, id,
    approve, ctx) {
  const __ctx = await adminRoomContext(
    request, env, "voiceRoomEvent"); env = __ctx.env; const { admin, room } = __ctx;
  const row = await first(env,
    "SELECT * FROM voice_room_event_requests WHERE id = ?", id);
  if (!row) throw new ApiError(404, "event_request_not_found",
    "Event request not found.");
  if (row.status !== "pending") {
    throw new ApiError(409, "already_decided",
      `This event request is already ${row.status}.`);
  }
  const now = nowIso();
  if (approve) {
    if (row.starts_at <= now && row.ends_at && row.ends_at <= now) {
      throw new ApiError(400, "event_time_invalid",
        "This event time has already passed.");
    }
    const eventRoomId = crypto.randomUUID();
    await run(env,
      `INSERT INTO voice_rooms
         (id, title, description, host_user_id, host_name,
          created_at, visibility, password_hash, kind)
       VALUES (?, ?, ?, ?, ?, ?, 'public', '', 'event')`,
      eventRoomId, row.title, row.description || "",
      row.user_id, row.user_name || "", now);
    env = scopedEnv(env, eventRoomId);
    await roomRow(env);
    await run(env,
      `UPDATE voice_room_state SET event_enabled = 0,
         event_title = ?, event_starts_at = ?, event_ends_at = ?,
         title = ?, updated_at = ?, updated_by = ?
       WHERE room_id = ?`,
      row.title, row.starts_at, row.ends_at, row.title,
      now, admin.id, eventRoomId);
    await run(env,
      "UPDATE voice_room_event_requests SET room_id = ? WHERE id = ?",
      eventRoomId, id);
    // Requester hosts their approved event (mic and music).
    await run(env,
      `INSERT INTO voice_room_hosts
         (room_id, user_id, music_allowed, granted_by, granted_at,
          expires_at)
       VALUES (?, ?, 1, ?, ?, ?)
       ON CONFLICT(room_id, user_id) DO UPDATE SET
         music_allowed = 1,
         granted_by = excluded.granted_by,
         granted_at = excluded.granted_at,
         expires_at = excluded.expires_at`,
      roomIdOf(env), row.user_id, admin.id, now,
      row.ends_at || new Date(Date.parse(row.starts_at)
        + 12 * 3600_000).toISOString());
    const fresh = await roomRow(env);
    await sweepRoom(env, fresh);
    void room;
  }
  await run(env,
    `UPDATE voice_room_event_requests
     SET status = ?, decided_by = ?, decided_at = ? WHERE id = ?`,
    approve ? "approved" : "rejected", admin.email, now, id);
  await logSecurityEvent(env,
    approve ? "voice_room_event_approved"
      : "voice_room_event_rejected",
    `${row.title} requested by ${row.user_name}, decided by `
    + admin.email, "", row.user_id);
  await schedulePush(ctx, notifyUserApproval(env, {
    userId: row.user_id,
    title: approve ? "Event approved" : "Event request rejected",
    message: approve
      ? `Your event "${row.title}" is approved and scheduled. `
        + "You will host it."
      : `Your event request "${row.title}" was not approved.`,
    target: "voice-room",
  }));
  const freshRow = await first(env,
    "SELECT * FROM voice_room_event_requests WHERE id = ?", id);
  return ok({ request: eventRequestOut(freshRow),
    message: approve
      ? `Event "${row.title}" approved. It stays hidden `
        + "from the public list until the host starts it on "
        + "the chosen date."
      : `Event request "${row.title}" rejected. `
        + "The member has been told." });
}

/** Host starts an approved event on/after its chosen date
 *  (Pakistan date). Only then: event live, listeners-only for
 *  the public, pinned in the rooms list, recording allowed. */
export async function voiceRoomEventStart(request, env, id) {
  const actor = await requireRoomActor(request, env);
  await ensureVoiceRoomTables(env);
  const row = await first(env,
    "SELECT * FROM voice_room_event_requests WHERE id = ?", id);
  if (!row || row.status !== "approved" || !row.room_id) {
    throw new ApiError(404, "event_not_approved",
      "This event is not approved yet.");
  }
  if (row.user_id !== actor.id && actor.kind !== "admin") {
    throw new ApiError(403, "event_host_only",
      "Only the approved event host can start this event.");
  }
  const pkDate = (iso) => new Intl.DateTimeFormat("en-CA", {
    timeZone: "Asia/Karachi", year: "numeric",
    month: "2-digit", day: "2-digit",
  }).format(new Date(iso));
  if (pkDate(nowIso()) < pkDate(row.starts_at)) {
    throw new ApiError(409, "event_date_not_reached",
      "This event can be started on its chosen date, "
      + pkDate(row.starts_at) + ". It stays hidden from "
      + "the public list until you start it.");
  }
  if (row.ends_at && row.ends_at <= nowIso()) {
    throw new ApiError(409, "event_time_passed",
      "This event time has already passed.");
  }
  const now = nowIso();
  await run(env,
    "UPDATE voice_rooms SET started_at = ? WHERE id = ?",
    now, row.room_id);
  env = scopedEnv(env, row.room_id);
  await roomRow(env);
  await run(env,
    `UPDATE voice_room_state SET event_enabled = 1,
       event_title = ?, event_starts_at = ?, event_ends_at = ?,
       title = ?, updated_at = ?, updated_by = ?
     WHERE room_id = ?`,
    row.title, now, row.ends_at, row.title, now, actor.id,
    row.room_id);
  await logSecurityEvent(env, "voice_room_event_started",
    `${row.title} by ${actor.name}`, "", actor.id);
  return ok({ started: true, roomId: row.room_id,
    title: row.title,
    message: `Event "${row.title}" is now live in Live `
      + "Voice Rooms. Listeners can join and listen; only "
      + "you as host use the mic." });
}

// ---------- Member-created rooms + event-host recording ----------
// True separate rooms: presence, seats, chat, RTC publishers,
// hosts, bans, music and reports are all keyed by the scoped
// room id, so rooms run simultaneously without hearing or
// seeing each other. The old permanent main room is ended.
function createdRoomOut(r) {
  return {
    id: r.id, title: r.title,
    description: r.description || "",
    kind: r.kind || "member",
    visibility: r.visibility || "public",
    isPrivate: (r.visibility || "public") === "private",
    createdAt: r.created_at,
    startedAt: r.started_at || null,
    eventStartsAt: r.event_starts_at || null,
    eventEndsAt: r.event_ends_at || null,
    requestId: r.request_id || null,
  };
}

export async function voiceRoomCreateRoom(request, env) {
  const actor = await requireRoomActor(request, env);
  await ensureVoiceRoomTables(env);
  await assertRoomOpenFor(env, actor);
  if (actor.kind !== "admin") {
    await assertFeatureOn(env, CREATE_ROOM_FEATURE_KEY,
      "Create voice room", actor.id);
  }
  await rateLimit(env, `create-room:${actor.id}`, 10, 86400);
  const body = await readBody(request, 8192);
  const title = cleanString(pick(body, "title", "name"), 120);
  const description = cleanString(pick(body, "description"), 1000);
  const visibility = cleanString(pick(body, "visibility"), 20)
    .toLowerCase() === "private" ? "private" : "public";
  const password = String(pick(body, "password") || "");
  if (visibility === "private" && password.length < 4) {
    throw new ApiError(400, "room_password_required",
      "A private room needs a password of at least "
      + "4 characters. Members entering with the password "
      + "get the mic automatically.");
  }
  if (title.length < 3) {
    throw new ApiError(400, "room_title_required",
      "Write a room name of at least 3 characters first.");
  }
  const id = crypto.randomUUID();
  await run(env,
    `INSERT INTO voice_rooms
       (id, title, description, host_user_id, host_name,
        created_at, visibility, password_hash)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?)`,
    id, title, description, actor.id, actor.name, nowIso(),
    visibility,
    visibility === "private"
      ? await sha256Hex(`room:${id}:${password}`) : "");
  env = scopedEnv(env, id);
  await roomRow(env);
  await run(env,
    `UPDATE voice_room_state SET title = ? WHERE room_id = ?`,
    title, id);
  await run(env,
    `INSERT OR REPLACE INTO voice_room_hosts
       (room_id, user_id, music_allowed, granted_by, granted_at,
        expires_at) VALUES (?, ?, 1, 'creator', ?, NULL)`,
    id, actor.id, nowIso());
  await logSecurityEvent(env, "voice_room_created",
    `${title} by ${actor.name}`, "", actor.id);
  const row = await first(env,
    "SELECT * FROM voice_rooms WHERE id = ?", id);
  return ok({
    room: createdRoomOut(row),
    message: `Room "${title}" created. You are its host.`,
  }, 201);
}

export async function voiceRoomMyRooms(request, env) {
  const actor = await requireRoomActor(request, env);
  await ensureVoiceRoomTables(env);
  const rows = await all(env,
    `SELECT r.*, st.event_starts_at, st.event_ends_at,
       (SELECT er.id FROM voice_room_event_requests er
         WHERE er.room_id = r.id AND er.status = 'approved'
         ORDER BY er.created_at DESC LIMIT 1) AS request_id,
       (SELECT COUNT(*) FROM voice_room_presence p
         WHERE p.room_id = r.id AND p.is_admin = 0)
         AS listeners_count
     FROM voice_rooms r
     LEFT JOIN voice_room_state st ON st.room_id = r.id
     WHERE r.host_user_id = ?
       AND r.ended_at IS NULL
     ORDER BY r.created_at DESC LIMIT 50`, actor.id);
  return ok({ rooms: rows.map((r) => ({
    ...createdRoomOut(r),
    listenersCount: Number(r.listeners_count || 0) })) });
}

export async function voiceRoomAllRooms(request, env) {
  const actor = await requireRoomActor(request, env);
  await ensureVoiceRoomTables(env);
  await assertRoomOpenFor(env, actor);
  const rows = await all(env,
    `SELECT r.*, st.event_starts_at, st.event_ends_at,
       (SELECT COUNT(*) FROM voice_room_presence p
         WHERE p.room_id = r.id AND p.is_admin = 0)
         AS listeners_count
     FROM voice_rooms r
     LEFT JOIN voice_room_state st ON st.room_id = r.id
     WHERE r.ended_at IS NULL
       AND (? = 1 OR r.kind <> 'event'
         OR r.started_at IS NOT NULL)
     ORDER BY CASE WHEN r.kind IN ('official','event')
       THEN 0 ELSE 1 END, r.created_at DESC LIMIT 100`,
    actor.kind === "admin" ? 1 : 0);
  const rooms = rows.map((r) => ({
    ...createdRoomOut(r),
    listenersCount: Number(r.listeners_count || 0) }));
  return ok({
    rooms,
    totalListeners: rooms.reduce(
      (n, r) => n + r.listenersCount, 0),
    pinnedEvent: rooms.find(
      (r) => r.kind === "official" || r.kind === "event")
      || null,
  });
}

/** Host: Leave (own exit, room continues) or End room
 *  (everyone out, seats/presence cleared, event off).
 *  Owner/host/Admin-tagged only. */
export async function voiceRoomEndRoom(request, env) {
  const __ctx = await roomContext(request, env); env = __ctx.env; const { actor, room } = __ctx;
  const standing = await hostStanding(env, actor);
  if (actor.kind !== "admin" && !standing.isHost) {
    throw new ApiError(403, "end_room_host_only",
      "Only the host can end the room. You can leave "
      + "the room yourself with Leave.");
  }
  await run(env,
    "DELETE FROM voice_room_seats WHERE room_id = ?",
    roomIdOf(env));
  await run(env,
    `UPDATE voice_room_presence
        SET notice = 'The host ended the room.'
      WHERE room_id = ?`, roomIdOf(env));
  await run(env,
    "DELETE FROM voice_room_presence WHERE room_id = ?",
    roomIdOf(env));
  await run(env,
    `DELETE FROM voice_room_bans
      WHERE room_id = ? AND kind = 'kick'`, roomIdOf(env));
  await run(env,
    `UPDATE voice_mic_requests SET status = 'rejected',
        decided_at = ?, decided_by = ?
      WHERE room_id = ? AND status = 'pending'`,
    nowIso(), actor.id, roomIdOf(env)).catch(() => {});
  await run(env,
    `UPDATE voice_room_state SET event_enabled = 0,
        recording_active = 0, updated_at = ?, updated_by = ?
      WHERE room_id = ?`,
    nowIso(), actor.id, roomIdOf(env));
  await run(env, "DELETE FROM voice_rooms WHERE id = ?",
    roomIdOf(env)).catch(() => {});
  await logSecurityEvent(env, "voice_room_ended",
    `by ${actor.name}`, "", actor.kind === "user"
      ? actor.id : null);
  return ok({ ended: true,
    message: "Room ended. Everyone has been taken out." });
}

/** Enter a created room. Private: password entry gives the
 *  mic automatically (host standing, tap mic takes seat);
 *  when all 8 mics are full, entry is blocked. Public rooms
 *  use the normal mic-request flow. */
export async function voiceRoomJoinCreatedRoom(request, env,
    roomId) {
  const actor = await requireRoomActor(request, env);
  env = await scopedRequestEnv(request, env, roomId);
  const row = await first(env,
    "SELECT * FROM voice_rooms WHERE id = ?", roomId);
  if (!row) {
    throw new ApiError(404, "room_not_found",
      "That room was not found.");
  }
  await assertRoomOpenFor(env, actor);
  if ((row.kind || "") === "event" && !row.started_at
      && row.host_user_id !== actor.id
      && actor.kind !== "admin") {
    throw new ApiError(403, "event_not_started",
      "This event has not started yet. It will appear in "
      + "Live Voice Rooms when the host starts it on the "
      + "chosen date.");
  }
  const body = await readBody(request, 4096).catch(() => ({}));
  const isPrivate = (row.visibility || "public") === "private";
  if (isPrivate && row.host_user_id !== actor.id
      && actor.kind !== "admin") {
    const password = String(pick(body, "password") || "");
    const hash = await sha256Hex(`room:${roomId}:${password}`);
    if (!password || hash !== row.password_hash) {
      throw new ApiError(403, "room_password_wrong",
        "Wrong room password. Ask the host for the "
        + "private room password.");
    }
    const room = await roomRow(env);
    const seated = await first(env,
      `SELECT COUNT(*) AS n FROM voice_room_seats
        WHERE room_id = ? AND seat_no < 1000`,
      roomIdOf(env));
    if (Number(seated?.n || 0) >= Number(room.seat_count || 8)
        && !(await seatOf(env, actor.id))) {
      throw new ApiError(409, "room_mics_full",
        `All ${room.seat_count || 8} mics are full, so `
        + "entry to this private room is blocked right now. "
        + "Try again when a mic is free.");
    }
    // Auto mic: host standing without music, 12 hours.
    await run(env,
      `INSERT INTO voice_room_hosts
         (room_id, user_id, music_allowed, granted_by,
          granted_at, expires_at)
       VALUES (?, ?, 0, ?, ?, ?)
       ON CONFLICT(room_id, user_id) DO UPDATE SET
         expires_at = excluded.expires_at`,
      roomIdOf(env), actor.id, `private-room:${roomId}`,
      nowIso(),
      new Date(Date.now() + 12 * 3600_000).toISOString());
    return ok({ joined: true, autoMic: true,
      message: `Entered private room "${row.title}". `
        + "Your mic is automatic: tap a mic seat to speak." });
  }
  return ok({ joined: true, autoMic: false,
    message: `Entered room "${row.title}". Tap a mic to `
      + "request it from the host." });
}

/** End a created room (its host, or Owner/Admin). */
export async function voiceRoomEndCreatedRoom(request, env,
    roomId) {
  const actor = await requireRoomActor(request, env);
  env = await scopedRequestEnv(request, env, roomId);
  const row = await first(env,
    "SELECT * FROM voice_rooms WHERE id = ?", roomId);
  if (!row) {
    throw new ApiError(404, "room_not_found",
      "That room was not found.");
  }
  const standing = await hostStanding(env, actor);
  if (row.host_user_id !== actor.id
      && actor.kind !== "admin" && !standing.isHost) {
    throw new ApiError(403, "end_room_host_only",
      "Only the room host can end this room.");
  }
  for (const t of ["voice_room_presence", "voice_room_seats",
      "voice_room_hosts", "voice_room_moderators",
      "voice_mic_requests"]) {
    await run(env, `DELETE FROM ${t} WHERE room_id = ?`, roomId);
  }
  await run(env, "DELETE FROM voice_rooms WHERE id = ?",
    roomId);
  return ok({ ended: true,
    message: `Room "${row.title}" ended and removed.` });
}

/** Host transfer to a present person: irreversible. Room
 *  goes in the new host's name; outside only the room name
 *  shows, host is known inside only. */
export async function voiceRoomTransferHost(request, env) {
  const __ctx = await roomContext(request, env); env = __ctx.env; const { actor } = __ctx;
  const standing = await hostStanding(env, actor);
  if (actor.kind === "admin" || !standing.isHost) {
    throw new ApiError(403, "transfer_host_only",
      "Only the current host can transfer hosting.");
  }
  const body = await readBody(request, 4096);
  const targetId = cleanString(pick(body, "userId", "user_id"), 200);
  if (!targetId || targetId === actor.id) {
    throw new ApiError(400, "transfer_target_required",
      "Choose a present person to transfer hosting to.");
  }
  const target = await presenceOf(env, targetId);
  if (!target) {
    throw new ApiError(409, "transfer_target_not_present",
      "That person is not in the room now. Hosting can "
      + "only be transferred to a present person.");
  }
  await run(env,
    `INSERT INTO voice_room_hosts
       (room_id, user_id, music_allowed, granted_by,
        granted_at, expires_at)
     VALUES (?, ?, 1, ?, ?, ?)
     ON CONFLICT(room_id, user_id) DO UPDATE SET
       music_allowed = 1, expires_at = excluded.expires_at`,
    roomIdOf(env), targetId, `transfer:${actor.id}`,
    nowIso(),
    new Date(Date.now() + 12 * 3600_000).toISOString());
  // Irreversible: old host standing ends.
  await run(env,
    `DELETE FROM voice_room_hosts
      WHERE room_id = ? AND user_id = ?`,
    roomIdOf(env), actor.id);
  await run(env,
    `UPDATE voice_rooms SET host_user_id = ?, host_name = ?
      WHERE id = ?`,
    targetId, target.name || "Member", roomIdOf(env))
    .catch(() => {});
  await run(env,
    `UPDATE voice_room_presence SET notice = ?
      WHERE room_id = ? AND user_id = ?`,
    "Hosting was transferred to you. You are now the host.",
    roomIdOf(env), targetId);
  await logSecurityEvent(env, "voice_host_transferred",
    `${actor.name} -> ${target.name}`, "", actor.id);
  return ok({ transferred: true,
    message: `Hosting transferred to ${target.name}. `
      + "This cannot be undone. The room is now in the "
      + "new host's name." });
}

/** Pending mic requests, for Owner/host/Admin-tagged. */
export async function voiceRoomMicRequests(request, env) {
  const __ctx = await roomContext(request, env); env = __ctx.env; const { actor } = __ctx;
  const standing = await hostStanding(env, actor);
  if (actor.kind !== "admin" && !standing.isHost) {
    throw new ApiError(403, "mic_requests_host_only",
      "Only the Owner or host can see mic requests.");
  }
  await ensureVoiceRoomTables(env);
  const rows = await all(env,
    `SELECT id, user_id, name, created_at
       FROM voice_mic_requests
      WHERE room_id = ? AND status = 'pending'
      ORDER BY created_at ASC LIMIT 50`, roomIdOf(env));
  return ok({ requests: rows.map((r) => ({
    id: r.id, userId: r.user_id, name: r.name,
    createdAt: r.created_at })) });
}

/** Accept/reject a mic request. Accept grants mic (host
 *  standing without music; music permission is granted
 *  separately by the host) for 12 hours and tells the member
 *  to tap the mic again to take the seat. */
export async function voiceRoomMicRequestDecide(request, env,
    requestId) {
  const __ctx = await roomContext(request, env); env = __ctx.env; const { actor } = __ctx;
  const standing = await hostStanding(env, actor);
  if (actor.kind !== "admin" && !standing.isHost) {
    throw new ApiError(403, "mic_requests_host_only",
      "Only the Owner or host can decide mic requests.");
  }
  const body = await readBody(request, 4096);
  const accept = boolVal(pick(body, "accept", "accepted"));
  const withMusic = boolVal(pick(body, "music", "musicAllowed"));
  await ensureVoiceRoomTables(env);
  const row = await first(env,
    `SELECT * FROM voice_mic_requests
      WHERE id = ? AND room_id = ? AND status = 'pending'`,
    requestId, roomIdOf(env));
  if (!row) {
    throw new ApiError(404, "mic_request_not_found",
      "That mic request is no longer waiting.");
  }
  await run(env,
    `UPDATE voice_mic_requests
        SET status = ?, decided_at = ?, decided_by = ?
      WHERE id = ?`,
    accept ? "accepted" : "rejected", nowIso(), actor.id,
    requestId);
  if (accept) {
    const expires = new Date(Date.now() + 12 * 3600_000)
      .toISOString();
    await run(env,
      `INSERT INTO voice_room_hosts
         (room_id, user_id, music_allowed, granted_by,
          granted_at, expires_at)
       VALUES (?, ?, ?, ?, ?, ?)
       ON CONFLICT(room_id, user_id) DO UPDATE SET
         music_allowed = MAX(music_allowed,
           excluded.music_allowed),
         granted_by = excluded.granted_by,
         granted_at = excluded.granted_at,
         expires_at = excluded.expires_at`,
      roomIdOf(env), row.user_id, withMusic ? 1 : 0,
      actor.id, nowIso(), expires);
  }
  await run(env,
    `UPDATE voice_room_presence SET notice = ?
      WHERE room_id = ? AND user_id = ?`,
    accept
      ? "Your mic request was accepted. Tap a mic seat "
        + "to take it and speak."
      : "Your mic request was not accepted this time. "
        + "You can listen and write in chat.",
    roomIdOf(env), row.user_id);
  return ok({ decided: true, accepted: accept,
    message: accept
      ? `Mic accepted for ${row.name}. They tap a mic seat `
        + "to take it."
      : `Mic request rejected for ${row.name}.` });
}

/**
 * Recording by the approved event's host on their own phone.
 * Same server flag/announcement as admin recording: every
 * client announces "Recording has started" and shows the
 * consent notice; the file stays on the host phone. Only
 * while the approved event is actually live, only a granted
 * host (or admin-tagged member) may start it.
 */
export async function voiceRoomRecording(request, env) {
  const __ctx = await roomContext(request, env); env = __ctx.env; const { actor, room } = __ctx;
  const body = await readBody(request, 4096);
  const active = boolVal(pick(body, "active", "recording"));
  if (active) {
    if (!eventState(room).active) {
      throw new ApiError(409, "recording_event_only",
        "Recording is only during an approved event. No "
        + "approved event is live right now, so recording "
        + "cannot start.");
    }
    const standing = await hostStanding(env, actor);
    if (!standing.isHost) {
      throw new ApiError(403, "recording_host_only",
        "Only the approved event host can start recording "
        + "on their phone.");
    }
  }
  await run(env,
    `UPDATE voice_room_state SET recording_active = ?,
        recording_started_by = ?, recording_started_at = ?,
        updated_at = ?, updated_by = ?
      WHERE room_id = ?`,
    active ? 1 : 0, active ? actor.id : null,
    active ? nowIso() : null, nowIso(), actor.id, roomIdOf(env));
  const fresh = await roomRow(env);
  await logSecurityEvent(env,
    active ? "voice_room_recording_started"
      : "voice_room_recording_stopped",
    `event host ${actor.name}`, "", actor.id);
  return ok({
    state: await buildState(env, fresh, actor),
    recording: recordingState(fresh),
    message: active
      ? "Recording has started. The whole room has been told. "
        + "The file saves on this phone only."
      : "Recording stopped.",
  });
}
