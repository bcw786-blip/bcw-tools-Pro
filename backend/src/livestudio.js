// BCW Live Studio guests (owner order 2026-12-25): 3-4 invited
// people join the host's stream with mic and optional camera,
// mixed into the ONE outgoing stream on the host phone.
//
// Each programme gets its OWN private guest session, created by
// the host for that stream and closed with it. This is NOT the
// public main Live Voice Room: nobody can wander in, entry is
// only by a BCW invitation to an approved BCW member,
// or a BCW member invitation from the host, and waiting guests
// are invisible and inaudible until the host admits them (only
// admitted guests' tracks can be subscribed, enforced here).
//
// Media never touches BCW hosting. Guest/host audio+video go
// through the same Cloudflare Realtime SFU + TURN as the Live
// Voice Room (voiceroom.js provider seam, same account, same
// shared first-1000-GB/month free egress), proxied here so no
// SFU/TURN secret ever reaches a phone. BCW hosting carries
// only signalling (SDP proxy), permissions and session state
// (small JSON in D1). The host's outgoing stream goes phone ->
// platform directly and is not a server concern at all.
//
// Feature control: "live-studio-guests" defaults HIDDEN for
// ordinary members, For testers Off (db.js). Every action that
// opens anything (host start, join, invite accept, admit, RTC
// publish/subscribe) enforces it on the server: while Hidden/
// Off only Owner/Admin-tagged members, an Admin-app actor, and
// (when the owner turns For testers On) owner-made testers can
// use guests. Wind-down actions (state polls, mute, remove,
// end, leave, renegotiate, close tracks) stay available to the
// people already in a session so turning the feature Off
// mid-stream never traps a host or guest.
//
// Usage guard: egress is ESTIMATED from admitted guests,
// cameras and poll time (audio 32 kbps, camera by height cap),
// summed with the Live Voice Room estimate because both share
// one Cloudflare allowance (voiceroom.js sharedRtcUsageMonth).
// The estimate is not billing: Cloudflare billing stays
// authoritative and this server does not read it. The Owner
// controls a hard guard (default 800 GB, maximum 950 GB, i.e.
// always before the shared 1000 GB free allowance): at the
// guard, NEW guest sessions are refused; a running session and
// the Voice Room are never killed by the guard. A warning flag
// is returned from 80% of the guard.
//
// Audio-first caps, all server-enforced: at most 4 admitted
// guests, at most 2 admitted camera guests, guest video height
// capped at 720 (default 360), one open session per host, a
// waiting-room cap, rate-limited invites, and the guest
// token stored only as a SHA-256 hash and expiring
// with the session (12 hours at most, sooner when the host
// stops polling or ends it).
import {
  ApiError, ok, readBody, cleanString, pick, nowIso, clientIp,
  bearerToken, randomToken, sha256Hex, pakistanDate,
} from "./util.js";
import {
  all, first, run, getSession, rateLimit, getSetting, setSetting,
  getFeatureStates, featureAllowedForUser, adminTaggedRole,
  getUserById,
} from "./db.js";
import { requireApprovedUser } from "./auth.js";
import { requireAdmin } from "./admin.js";
import { notifyUserApproval, schedulePush } from "./push.js";
import {
  rtcProvider, rtcSfuConfigured, rtcTurnConfigured,
  rtcMissingSecretNames, rtcAssertSfuConfigured, rtcStatusOut,
  cleanRtcSdp, rtcProviderTracksOut, sharedRtcUsageMonth,
  FREE_EGRESS_LIMIT_GB, SETUP_NEEDED_MESSAGE,
} from "./voiceroom.js";

export const LIVE_STUDIO_GUESTS_FEATURE_KEY = "live-studio-guests";
export const GUEST_HARD_MAX = 4;
export const GUEST_CAMERA_MAX = 2;
export const GUEST_WAITING_MAX = 8;
export const GUEST_VIDEO_HEIGHTS = [144, 180, 240, 360, 480, 720];
export const GUEST_VIDEO_HEIGHT_DEFAULT = 360;
export const GUEST_AUDIO_KBPS = 32;
export const SESSION_TTL_HOURS = 12;
// Host polls every few seconds while a session is open; no host
// poll for this long means the host app is gone and the private
// session (and its invitations) dies with it.
export const HOST_STALE_SECONDS = 15 * 60;
export const GUEST_STALE_SECONDS = 120;
export const USAGE_GUARD_DEFAULT_GB = 800;
export const USAGE_GUARD_MAX_GB = 950;
export const USAGE_WARNING_PERCENT = 80;
const USAGE_GUARD_SETTING = "live_studio_usage_guard_gb";
// One usage accrual step is capped so a long polling gap (host
// phone asleep) cannot inflate the estimate.
const MAX_USAGE_DELTA_SECONDS = 20;

const NOT_OPEN_MESSAGE =
  "Live Studio guests are not open yet. "
  + "Live Studio guests ابھی کھلے نہیں ہیں۔";
const SESSION_ENDED_MESSAGE =
  "This guest session has ended. Ask the host for a new BCW "
  + "invitation. یہ guest session ختم ہو گیا ہے۔ میزبان سے نئی BCW دعوت لیں۔";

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

function secondsSince(iso, nowMs = Date.now()) {
  const t = Date.parse(iso || "");
  if (!Number.isFinite(t)) return Infinity;
  return Math.max(0, (nowMs - t) / 1000);
}

function videoHeightCap(value) {
  const wanted = intIn(value, 144, 720, GUEST_VIDEO_HEIGHT_DEFAULT);
  let cap = GUEST_VIDEO_HEIGHTS[0];
  for (const h of GUEST_VIDEO_HEIGHTS) {
    if (h <= wanted) cap = h;
  }
  return cap;
}

/** Camera bitrate estimate by height cap (matches the phone's
 *  sender caps in LiveStudioGuests.java). */
export function guestVideoKbps(height) {
  if (height >= 720) return 1200;
  if (height >= 480) return 700;
  return 400;
}

// ---------- Tables (additive; live D1 needs no migration) ----------

let tablesReady = false;
export async function ensureLiveStudioTables(env) {
  if (tablesReady) return;
  await run(env, `CREATE TABLE IF NOT EXISTS live_studio_sessions (
    id TEXT PRIMARY KEY,
    host_user_id TEXT,
    host_admin_id TEXT,
    host_name TEXT NOT NULL DEFAULT '',
    join_code_hash TEXT NOT NULL,
    link_token_hash TEXT NOT NULL,
    status TEXT NOT NULL DEFAULT 'open',
    max_guests INTEGER NOT NULL DEFAULT 3,
    guest_video_allowed INTEGER NOT NULL DEFAULT 0,
    guest_video_height INTEGER NOT NULL DEFAULT 360,
    host_rtc_session_id TEXT,
    host_published_mic INTEGER NOT NULL DEFAULT 0,
    host_mic_mid TEXT,
    created_at TEXT NOT NULL,
    expires_at TEXT NOT NULL,
    last_seen_at TEXT NOT NULL,
    last_usage_at TEXT,
    ended_at TEXT,
    end_reason TEXT NOT NULL DEFAULT ''
  )`);
  await run(env, `CREATE INDEX IF NOT EXISTS
    idx_live_studio_join_code
    ON live_studio_sessions (join_code_hash, status)`);
  await run(env, `CREATE INDEX IF NOT EXISTS
    idx_live_studio_host
    ON live_studio_sessions (host_user_id, status)`);
  await run(env, `CREATE TABLE IF NOT EXISTS live_studio_guests (
    id TEXT PRIMARY KEY,
    session_id TEXT NOT NULL,
    user_id TEXT NOT NULL,
    name TEXT NOT NULL DEFAULT '',
    state TEXT NOT NULL DEFAULT 'waiting',
    camera_on INTEGER NOT NULL DEFAULT 0,
    mic_on INTEGER NOT NULL DEFAULT 1,
    muted_by_host INTEGER NOT NULL DEFAULT 0,
    rtc_session_id TEXT,
    published_mic INTEGER NOT NULL DEFAULT 0,
    published_cam INTEGER NOT NULL DEFAULT 0,
    mic_mid TEXT,
    cam_mid TEXT,
    guest_token_hash TEXT NOT NULL,
    invite_id TEXT,
    joined_at TEXT NOT NULL,
    last_seen_at TEXT NOT NULL,
    admitted_at TEXT,
    removed_at TEXT,
    left_at TEXT,
    UNIQUE (session_id, user_id)
  )`);
  await run(env, `CREATE INDEX IF NOT EXISTS
    idx_live_studio_guests_session
    ON live_studio_guests (session_id, state)`);
  await run(env, `CREATE INDEX IF NOT EXISTS
    idx_live_studio_guests_token
    ON live_studio_guests (guest_token_hash)`);
  await run(env, `CREATE TABLE IF NOT EXISTS live_studio_invites (
    id TEXT PRIMARY KEY,
    session_id TEXT NOT NULL,
    member_user_id TEXT NOT NULL,
    member_name TEXT NOT NULL DEFAULT '',
    status TEXT NOT NULL DEFAULT 'invited',
    created_at TEXT NOT NULL,
    expires_at TEXT NOT NULL,
    responded_at TEXT,
    guest_id TEXT,
    UNIQUE (session_id, member_user_id)
  )`);
  await run(env, `CREATE INDEX IF NOT EXISTS
    idx_live_studio_invites_member
    ON live_studio_invites (member_user_id, status)`);
  await run(env, `CREATE TABLE IF NOT EXISTS
    live_studio_usage_daily (
    date_pk TEXT PRIMARY KEY,
    egress_bytes_estimate REAL NOT NULL DEFAULT 0,
    guest_seconds REAL NOT NULL DEFAULT 0,
    sessions_started INTEGER NOT NULL DEFAULT 0,
    peak_guests INTEGER NOT NULL DEFAULT 0,
    updated_at TEXT NOT NULL
  )`);
  tablesReady = true;
}

// ---------- Actors + feature gate ----------

/**
 * A guest-session actor is an approved BCW member (public app)
 * or an admin (BCW Admin token). The admin's linked member id,
 * when present, is the same person in both apps, so a session
 * hosted from one app can be controlled from the other.
 */
async function requireActor(request, env) {
  const session = await getSession(env, bearerToken(request));
  if (session && session.role === "admin") {
    const admin = await requireAdmin(request, env);
    let name = admin.role === "owner" ? "Owner" : "Admin team";
    if (admin.linked_user_id) {
      const linked = await getUserById(env, admin.linked_user_id)
        .catch(() => null);
      if (linked?.name) name = linked.name;
    }
    return {
      kind: "admin", id: `admin:${admin.id}`, adminId: admin.id,
      userId: admin.linked_user_id || null, name,
      role: admin.role, taggedRole: admin.role, admin,
    };
  }
  const { user } = await requireApprovedUser(request, env);
  const taggedRole = await adminTaggedRole(env, user.id)
    .catch(() => null);
  return {
    kind: "user", id: user.id, adminId: null, userId: user.id,
    name: user.name || "Member", role: taggedRole, taggedRole,
    user,
  };
}

async function assertGuestsAllowed(env, actor) {
  if (actor.kind === "admin") return;
  if (await featureAllowedForUser(
      env, LIVE_STUDIO_GUESTS_FEATURE_KEY, actor.userId)) return;
  const states = await getFeatureStates(env).catch(() => ({}));
  throw new ApiError(403, "feature_coming_soon", NOT_OPEN_MESSAGE, {
    featureKey: LIVE_STUDIO_GUESTS_FEATURE_KEY,
    featureState: states[LIVE_STUDIO_GUESTS_FEATURE_KEY]
      || "hidden",
  });
}

function isOwnerActor(actor) {
  return actor.role === "owner" || actor.taggedRole === "owner";
}

// ---------- Usage estimate + owner hard guard ----------

export function cleanUsageGuardGb(value) {
  if (value === null || value === undefined || value === "") {
    return null;
  }
  const n = Number(value);
  if (!Number.isFinite(n)) return null;
  return Math.min(USAGE_GUARD_MAX_GB, Math.max(0, n));
}

async function storedUsageGuardGb(env) {
  const raw = await getSetting(env, USAGE_GUARD_SETTING, null);
  const clean = cleanUsageGuardGb(raw);
  return clean === null ? USAGE_GUARD_DEFAULT_GB : clean;
}

/**
 * The guard is Owner-controlled: only the Owner (linked Owner
 * account or Owner Admin session) may move it, and never past
 * 950 GB, so it always stops new guest sessions before the
 * shared 1000 GB free allowance. A value sent by anyone else
 * is ignored and the stored guard applies.
 */
async function maybeUpdateUsageGuard(env, actor, value) {
  const clean = cleanUsageGuardGb(value);
  if (clean !== null && isOwnerActor(actor)) {
    await setSetting(env, USAGE_GUARD_SETTING, String(clean));
    return clean;
  }
  return storedUsageGuardGb(env);
}

async function usageOut(env, guardGb = null) {
  const guard = guardGb === null
    ? await storedUsageGuardGb(env) : guardGb;
  const shared = await sharedRtcUsageMonth(env);
  const monthGb = shared.monthGb;
  const blocked = monthGb >= guard;
  const warning = !blocked && guard > 0
    && monthGb >= guard * (USAGE_WARNING_PERCENT / 100);
  return {
    monthGb,
    guardGb: guard,
    blocked,
    warning,
    warningPercent: USAGE_WARNING_PERCENT,
    percentOfGuard: guard > 0
      ? Math.round((monthGb / guard) * 1000) / 10 : 100,
    freeLimitGb: FREE_EGRESS_LIMIT_GB,
    percentOfFreeLimit:
      Math.round((monthGb / FREE_EGRESS_LIMIT_GB) * 1000) / 10,
    voiceRoomMonthGb:
      Math.round((shared.voiceRoomBytesEstimate / 1e9) * 1000)
        / 1000,
    liveStudioGuestsMonthGb:
      Math.round(
        (shared.liveStudioGuestBytesEstimate / 1e9) * 1000) / 1000,
    monthPk: shared.monthPk,
    estimateNote:
      "Estimate only, shared by the Live Voice Room and Live "
      + "Studio guests. Cloudflare billing is authoritative "
      + "and is not read by the BCW server.",
    ...(warning ? {
      warningMessage:
        "Shared live usage is near the Owner guard. New guest "
        + "sessions will pause at the guard; a running stream "
        + "is never stopped by it.",
    } : {}),
    ...(blocked ? {
      blockedMessage:
        "Guest sessions are paused: this month's shared usage "
        + "guard is reached. Your own stream still works "
        + "without guests.",
    } : {}),
  };
}

async function addGuestUsage(env, delta = {}) {
  await ensureLiveStudioTables(env);
  await run(env,
    `INSERT INTO live_studio_usage_daily
       (date_pk, egress_bytes_estimate, guest_seconds,
        sessions_started, peak_guests, updated_at)
     VALUES (?, ?, ?, ?, ?, ?)
     ON CONFLICT(date_pk) DO UPDATE SET
       egress_bytes_estimate = egress_bytes_estimate
         + excluded.egress_bytes_estimate,
       guest_seconds = guest_seconds + excluded.guest_seconds,
       sessions_started = sessions_started
         + excluded.sessions_started,
       peak_guests = MAX(peak_guests, excluded.peak_guests),
       updated_at = excluded.updated_at`,
    pakistanDate(), delta.egressBytes || 0,
    delta.guestSeconds || 0, delta.sessionsStarted || 0,
    delta.peakGuests || 0, nowIso());
}

/**
 * Accrue the egress estimate for one session from the host's
 * poll (single accruer, so host+guest polls cannot double
 * count). Egress = every subscriber receiving every admitted
 * publisher: the host receives each admitted guest, each
 * admitted guest receives the host and the other admitted
 * guests. Audio 32 kbps; camera by the session height cap.
 */
async function accrueUsage(env, sessionRow) {
  const nowMs = Date.now();
  const last = sessionRow.last_usage_at || sessionRow.created_at;
  const delta = Math.min(secondsSince(last, nowMs),
    MAX_USAGE_DELTA_SECONDS);
  await run(env,
    `UPDATE live_studio_sessions SET last_usage_at = ?
      WHERE id = ?`, nowIso(), sessionRow.id);
  sessionRow.last_usage_at = nowIso();
  if (!(delta > 0)) return;
  const admitted = await all(env,
    `SELECT * FROM live_studio_guests
      WHERE session_id = ? AND state = 'admitted'`,
    sessionRow.id);
  if (!admitted.length) return;
  const camKbps = guestVideoKbps(sessionRow.guest_video_height);
  const guestKbps = admitted.map((g) =>
    (g.published_mic ? GUEST_AUDIO_KBPS : 0)
    + (g.published_cam && g.camera_on ? camKbps : 0));
  const hostKbps = sessionRow.host_published_mic
    ? GUEST_AUDIO_KBPS : 0;
  const totalGuestKbps = guestKbps.reduce((a, b) => a + b, 0);
  // Host receives all guests; each guest receives host + others.
  let egressKbps = totalGuestKbps;
  for (const own of guestKbps) {
    egressKbps += hostKbps + (totalGuestKbps - own);
  }
  await addGuestUsage(env, {
    egressBytes: delta * egressKbps * 1000 / 8,
    guestSeconds: delta * admitted.length,
    peakGuests: admitted.length,
  });
}

// ---------- Session lifecycle ----------

function sessionIsLive(row, nowMs = Date.now()) {
  return Boolean(row) && row.status === "open"
    && Date.parse(row.expires_at) > nowMs
    && secondsSince(row.last_seen_at, nowMs) <= HOST_STALE_SECONDS;
}

async function closeRtcTracks(env, rtcSessionId, mids) {
  const list = [...new Set((mids || []).filter(Boolean))];
  if (!rtcSessionId || !list.length || !rtcSfuConfigured(env)) {
    return;
  }
  try {
    await rtcProvider().closeTracks(env, rtcSessionId,
      list.map((mid) => ({ mid })));
  } catch { /* SFU session expires on its own; never block */ }
}

/** End one session row: guests become removed, invites expire,
 *  invitations expire, published tracks close. */
async function endSessionRow(env, row, reason) {
  if (!row || row.status !== "open") return row;
  await accrueUsage(env, row).catch(() => {});
  const now = nowIso();
  await run(env,
    `UPDATE live_studio_sessions
        SET status = 'ended', ended_at = ?, end_reason = ?,
            host_published_mic = 0
      WHERE id = ?`, now, reason, row.id);
  const guests = await all(env,
    `SELECT * FROM live_studio_guests WHERE session_id = ?
       AND state IN ('waiting', 'admitted')`, row.id);
  await run(env,
    `UPDATE live_studio_guests
        SET state = 'removed', removed_at = ?,
            published_mic = 0, published_cam = 0
      WHERE session_id = ? AND state IN ('waiting', 'admitted')`,
    now, row.id);
  await run(env,
    `UPDATE live_studio_invites SET status = 'expired'
      WHERE session_id = ? AND status = 'invited'`, row.id);
  await Promise.all([
    closeRtcTracks(env, row.host_rtc_session_id,
      [row.host_mic_mid]),
    ...guests.map((g) => closeRtcTracks(env, g.rtc_session_id,
      [g.mic_mid, g.cam_mid])),
  ]);
  row.status = "ended";
  row.ended_at = now;
  row.end_reason = reason;
  return row;
}

/** Lazy sweep: an open row past expiry or host-stale is ended. */
async function sweepSession(env, row) {
  if (!row || row.status !== "open") return row;
  if (sessionIsLive(row)) return row;
  const reason = Date.parse(row.expires_at) <= Date.now()
    ? "expired" : "host_gone";
  return endSessionRow(env, row, reason);
}

async function sweepStaleGuests(env, sessionId) {
  const cutoff = new Date(
    Date.now() - GUEST_STALE_SECONDS * 1000).toISOString();
  const stale = await all(env,
    `SELECT * FROM live_studio_guests
      WHERE session_id = ? AND state IN ('waiting', 'admitted')
        AND last_seen_at < ?`, sessionId, cutoff);
  for (const g of stale) {
    await run(env,
      `UPDATE live_studio_guests
          SET state = 'left', left_at = ?,
              published_mic = 0, published_cam = 0
        WHERE id = ?`, nowIso(), g.id);
    await closeRtcTracks(env, g.rtc_session_id,
      [g.mic_mid, g.cam_mid]);
  }
  return stale.length;
}

function isHostOf(actor, row) {
  return Boolean(row) && (
    (row.host_user_id && actor.userId
      && String(row.host_user_id) === String(actor.userId))
    || (row.host_admin_id && actor.adminId
      && String(row.host_admin_id) === String(actor.adminId)));
}

async function sessionById(env, sessionId) {
  await ensureLiveStudioTables(env);
  const id = cleanString(sessionId, 80);
  if (!id) return null;
  return first(env,
    "SELECT * FROM live_studio_sessions WHERE id = ?", id);
}

/** Host-owned session from a host command body. With
 *  allowEnded, an ended own session is returned (idempotent
 *  end); otherwise ended/expired answers 410. */
async function requireHostSession(env, actor, body,
    { allowEnded = false } = {}) {
  const row = await sessionById(env,
    pick(body, "sessionId", "session_id"));
  if (!row || !isHostOf(actor, row)) {
    throw new ApiError(404, "guest_session_not_found",
      "This guest session was not found. "
      + "یہ guest session نہیں ملا۔");
  }
  await sweepSession(env, row);
  if (row.status !== "open" && !allowEnded) {
    throw new ApiError(410, "guest_session_ended",
      SESSION_ENDED_MESSAGE);
  }
  return row;
}

async function touchHost(env, row) {
  const now = nowIso();
  await run(env,
    "UPDATE live_studio_sessions SET last_seen_at = ? WHERE id = ?",
    now, row.id);
  row.last_seen_at = now;
}

function guestTracksOut(g, sessionRow) {
  const tracks = [];
  if (g.published_mic) {
    tracks.push({ kind: "guest-mic",
      trackName: `guest-mic-${g.id}` });
  }
  if (g.published_cam && g.camera_on
      && sessionRow.guest_video_allowed) {
    tracks.push({ kind: "guest-cam",
      trackName: `guest-cam-${g.id}` });
  }
  return tracks;
}

function guestOut(g, sessionRow) {
  return {
    guestId: g.id,
    userId: g.user_id,
    name: g.name || "Guest",
    state: g.state,
    micOn: Boolean(g.mic_on),
    cameraOn: Boolean(g.camera_on),
    mutedByHost: Boolean(g.muted_by_host),
    publisherUserId: g.user_id,
    rtcSessionId: g.rtc_session_id || "",
    tracks: guestTracksOut(g, sessionRow),
    invited: Boolean(g.invite_id),
    joinedAt: g.joined_at,
    lastSeenAt: g.last_seen_at,
  };
}

function inviteOut(inv) {
  return {
    inviteId: inv.id,
    memberUserId: inv.member_user_id,
    memberName: inv.member_name || "Member",
    status: inv.status,
    createdAt: inv.created_at,
    expiresAt: inv.expires_at,
    guestId: inv.guest_id || "",
  };
}

async function hostStatePayload(env, row) {
  await sweepStaleGuests(env, row.id);
  const guests = await all(env,
    `SELECT * FROM live_studio_guests
      WHERE session_id = ? AND state IN ('waiting', 'admitted')
      ORDER BY joined_at ASC`, row.id);
  const invites = await all(env,
    `SELECT * FROM live_studio_invites WHERE session_id = ?
      ORDER BY created_at ASC`, row.id);
  return {
    sessionId: row.id,
    status: row.status,
    hostName: row.host_name || "Host",
    maxGuests: row.max_guests,
    hardMaxGuests: GUEST_HARD_MAX,
    maxCameraGuests: GUEST_CAMERA_MAX,
    guestVideoAllowed: Boolean(row.guest_video_allowed),
    guestVideoHeight: row.guest_video_height,
    audioKbps: GUEST_AUDIO_KBPS,
    expiresAt: row.expires_at,
    guests: guests.map((g) => guestOut(g, row)),
    invites: invites.map(inviteOut),
    usage: await usageOut(env),
    rtc: {
      ...rtcStatusOut(env),
      missingSecrets: rtcMissingSecretNames(env),
    },
  };
}

function setupNeededError(env) {
  return new ApiError(503, "voice_setup_needed",
    SETUP_NEEDED_MESSAGE, {
      setupNeeded: true,
      provider: "cloudflare",
      sfuConfigured: rtcSfuConfigured(env),
      turnConfigured: rtcTurnConfigured(env),
      // Names only, never values.
      missingSecrets: rtcMissingSecretNames(env),
    });
}

// ---------- Host endpoints ----------

/**
 * Open one private guest session for this programme.
 * Body { maxGuests, guestVideoAllowed, guestVideoHeight,
 * usageGuardGb } -> { sessionId, rtcSessionId, iceServers,
 * turnConfigured, usage,
 * caps... }. At the usage guard no session is created and the
 * answer carries usage.blocked (the phone shows its plain
 * paused message; the host's own stream is unaffected).
 */
export async function liveStudioHostStart(request, env) {
  const actor = await requireActor(request, env);
  await assertGuestsAllowed(env, actor);
  await ensureLiveStudioTables(env);
  await rateLimit(env, `live-guests-start:${actor.id}`, 10, 3600);
  const body = await readBody(request, 8192);
  const guardGb = await maybeUpdateUsageGuard(env, actor,
    pick(body, "usageGuardGb", "usage_guard_gb"));
  const usage = await usageOut(env, guardGb);
  if (usage.blocked) {
    return ok({
      blocked: true, sessionId: "", rtcSessionId: "",
      iceServers: [], usage,
      message: usage.blockedMessage,
    });
  }
  if (!rtcSfuConfigured(env)) throw setupNeededError(env);

  // One open session per host. A fresh one conflicts; a stale
  // one (host app restarted) is ended and replaced, because
  // its invitations belong to the old session.
  const existing = await all(env,
    `SELECT * FROM live_studio_sessions
      WHERE status = 'open'
        AND ((host_user_id IS NOT NULL AND host_user_id = ?)
          OR (host_admin_id IS NOT NULL AND host_admin_id = ?))`,
    actor.userId || "", actor.adminId || "");
  for (const old of existing) {
    await sweepSession(env, old);
    if (old.status !== "open") continue;
    if (secondsSince(old.last_seen_at) < 90) {
      throw new ApiError(409, "guest_session_already_open",
        "A guest session is already open. Close it first, "
        + "then open a new one. "
        + "ایک guest session پہلے سے کھلا ہے۔ پہلے اسے بند کریں۔",
        { sessionId: old.id });
    }
    await endSessionRow(env, old, "replaced");
  }

  const maxGuests = intIn(pick(body, "maxGuests", "max_guests"),
    1, GUEST_HARD_MAX, 3);
  const videoAllowed = boolVal(pick(body,
    "guestVideoAllowed", "guest_video_allowed", "videoAllowed"));
  const videoHeight = videoHeightCap(pick(body,
    "guestVideoHeight", "guest_video_height", "videoHeight"));

  const provider = rtcProvider();
  const { sessionId: rtcSessionId } =
    await provider.createSession(env);
  const ice = await provider.iceServers(env, actor);

  const id = crypto.randomUUID();
  const now = nowIso();
  const expiresAt = new Date(
    Date.now() + SESSION_TTL_HOURS * 3600_000).toISOString();
  // Only BCW members can be invited (owner decision
  // 2026-12-25): no external link and no join code are created
  // or returned. The two legacy hash columns are NOT NULL in
  // existing databases, so they hold hashes of random values
  // that are never shown and grant nothing.
  const joinCodeHash = await sha256Hex(
    `live-studio-unused:${randomToken(32)}`);
  const linkTokenHash = await sha256Hex(
    `live-studio-unused-link:${randomToken(32)}`);
  await run(env,
    `INSERT INTO live_studio_sessions
       (id, host_user_id, host_admin_id, host_name,
        join_code_hash, link_token_hash, status, max_guests,
        guest_video_allowed, guest_video_height,
        host_rtc_session_id, created_at, expires_at,
        last_seen_at, last_usage_at)
     VALUES (?, ?, ?, ?, ?, ?, 'open', ?, ?, ?, ?, ?, ?, ?, ?)`,
    id, actor.userId, actor.adminId, actor.name,
    joinCodeHash, linkTokenHash, maxGuests,
    videoAllowed ? 1 : 0, videoHeight, rtcSessionId,
    now, expiresAt, now, now);
  await addGuestUsage(env, { sessionsStarted: 1 });
  return ok({
    blocked: false,
    sessionId: id,
    rtcSessionId,
    expiresAt,
    hostName: actor.name,
    maxGuests,
    hardMaxGuests: GUEST_HARD_MAX,
    maxCameraGuests: GUEST_CAMERA_MAX,
    guestVideoAllowed: videoAllowed,
    guestVideoHeight: videoHeight,
    audioKbps: GUEST_AUDIO_KBPS,
    iceServers: ice.iceServers,
    turnConfigured: ice.turnConfigured,
    ...(ice.turnConfigured ? {} : {
      setupWarning:
        "Some networks may not connect yet. Guest voice still "
        + "works on most connections.",
    }),
    usage,
    rtc: {
      ...rtcStatusOut(env),
      missingSecrets: rtcMissingSecretNames(env),
    },
  }, 201);
}

export async function liveStudioHostState(request, env) {
  const actor = await requireActor(request, env);
  const body = await readBody(request, 8192);
  const row = await requireHostSession(env, actor, body);
  await accrueUsage(env, row);
  await touchHost(env, row);
  return ok(await hostStatePayload(env, row));
}

async function requireGuestRow(env, sessionId, guestId) {
  const id = cleanString(guestId, 80);
  const guest = id ? await first(env,
    `SELECT * FROM live_studio_guests
      WHERE id = ? AND session_id = ?`, id, sessionId) : null;
  if (!guest) {
    throw new ApiError(404, "guest_not_found",
      "This guest was not found in the session. "
      + "یہ guest session میں نہیں ملا۔");
  }
  return guest;
}

export async function liveStudioHostAdmit(request, env) {
  const actor = await requireActor(request, env);
  await assertGuestsAllowed(env, actor);
  const body = await readBody(request, 8192);
  const row = await requireHostSession(env, actor, body);
  await touchHost(env, row);
  const guest = await requireGuestRow(env, row.id,
    pick(body, "guestId", "guest_id"));
  if (guest.state === "admitted") {
    return ok({ admitted: true, guest: guestOut(guest, row),
      ...(await hostStatePayload(env, row)) });
  }
  if (guest.state !== "waiting") {
    throw new ApiError(409, "guest_not_waiting",
      "This guest is no longer waiting. They must join again "
      + "with a BCW invitation. "
      + "یہ guest اب انتظار میں نہیں ہے۔");
  }
  const counts = await first(env,
    `SELECT
       SUM(CASE WHEN state = 'admitted' THEN 1 ELSE 0 END)
         AS admitted,
       SUM(CASE WHEN state = 'admitted' AND camera_on = 1
         THEN 1 ELSE 0 END) AS cameras
     FROM live_studio_guests WHERE session_id = ?`, row.id);
  const admitted = Number(counts?.admitted) || 0;
  const cameras = Number(counts?.cameras) || 0;
  if (admitted >= Math.min(row.max_guests, GUEST_HARD_MAX)) {
    throw new ApiError(409, "guest_limit_reached",
      `Guest limit reached: ${row.max_guests} admitted. `
      + "Remove someone first. "
      + "guest حد پوری ہو گئی ہے۔ پہلے کسی کو ہٹائیں۔",
      { maxGuests: row.max_guests, admitted });
  }
  if (guest.camera_on && cameras >= GUEST_CAMERA_MAX) {
    throw new ApiError(409, "guest_camera_limit_reached",
      `Camera guest limit reached: ${GUEST_CAMERA_MAX} cameras `
      + "at once keeps the phone and usage safe. This guest "
      + "can join audio-only. "
      + "camera guest حد پوری ہو گئی ہے۔",
      { maxCameraGuests: GUEST_CAMERA_MAX, cameras });
  }
  await run(env,
    `UPDATE live_studio_guests
        SET state = 'admitted', admitted_at = ?
      WHERE id = ? AND state = 'waiting'`, nowIso(), guest.id);
  guest.state = "admitted";
  guest.admitted_at = nowIso();
  return ok({ admitted: true, guest: guestOut(guest, row),
    ...(await hostStatePayload(env, row)) });
}

export async function liveStudioHostMute(request, env) {
  const actor = await requireActor(request, env);
  const body = await readBody(request, 8192);
  const row = await requireHostSession(env, actor, body);
  await touchHost(env, row);
  const guest = await requireGuestRow(env, row.id,
    pick(body, "guestId", "guest_id"));
  const muted = boolVal(pick(body, "muted", "mute"));
  await run(env,
    "UPDATE live_studio_guests SET muted_by_host = ? WHERE id = ?",
    muted ? 1 : 0, guest.id);
  guest.muted_by_host = muted ? 1 : 0;
  return ok({ muted, guest: guestOut(guest, row),
    ...(await hostStatePayload(env, row)) });
}

export async function liveStudioHostRemove(request, env) {
  const actor = await requireActor(request, env);
  const body = await readBody(request, 8192);
  const row = await requireHostSession(env, actor, body);
  await touchHost(env, row);
  const guest = await requireGuestRow(env, row.id,
    pick(body, "guestId", "guest_id"));
  if (guest.state !== "removed") {
    await run(env,
      `UPDATE live_studio_guests
          SET state = 'removed', removed_at = ?,
              published_mic = 0, published_cam = 0
        WHERE id = ?`, nowIso(), guest.id);
    // Hard stop at the SFU: a removed guest's media ends even
    // if their phone ignores the removed state.
    await closeRtcTracks(env, guest.rtc_session_id,
      [guest.mic_mid, guest.cam_mid]);
    guest.state = "removed";
    guest.published_mic = 0;
    guest.published_cam = 0;
  }
  return ok({ removed: true, guest: guestOut(guest, row),
    ...(await hostStatePayload(env, row)) });
}

/**
 * Invite a BCW member by exact name (or memberUserId when the
 * name is ambiguous). The invite is state on this session only;
 * the member accepts inside BCW (invites/mine + invites/accept)
 * and still waits for the host to admit them. No join code is
 * sent in the push.
 */
export async function liveStudioHostInvite(request, env, ctx) {
  const actor = await requireActor(request, env);
  await assertGuestsAllowed(env, actor);
  const body = await readBody(request, 8192);
  const row = await requireHostSession(env, actor, body);
  await touchHost(env, row);
  await rateLimit(env, `live-guests-invite:${actor.id}`, 30, 3600);
  const memberUserId = cleanString(
    pick(body, "memberUserId", "member_user_id", "userId"), 80);
  const memberName = cleanString(
    pick(body, "memberName", "member_name", "name"), 120);
  let member = null;
  if (memberUserId) {
    member = await getUserById(env, memberUserId);
    if (member && member.status !== "approved") member = null;
  } else if (memberName) {
    const rows = await all(env,
      `SELECT * FROM users
        WHERE status = 'approved'
          AND lower(trim(name)) = lower(trim(?))
        ORDER BY created_at ASC LIMIT 6`, memberName);
    if (rows.length > 1) {
      throw new ApiError(409, "member_name_ambiguous",
        "More than one approved member has this name. "
        + "Please choose the exact member. "
        + "اس نام کے ایک سے زیادہ member ہیں۔",
        { candidates: rows.map((u) => ({
            userId: u.id, name: u.name })) });
    }
    member = rows[0] || null;
  }
  if (!member) {
    throw new ApiError(404, "member_not_found",
      "No approved BCW member with this exact name was found. "
      + "Only BCW members can be invited as guests. "
      + "اس نام کا approved member نہیں ملا۔ صرف BCW ممبر کو مہمان بلایا جا سکتا ہے۔");
  }
  if (actor.userId && String(member.id) === String(actor.userId)) {
    throw new ApiError(400, "cannot_invite_self",
      "You are the host of this session.");
  }
  const now = nowIso();
  const existing = await first(env,
    `SELECT * FROM live_studio_invites
      WHERE session_id = ? AND member_user_id = ?`,
    row.id, member.id);
  let invite = existing;
  if (!invite) {
    invite = {
      id: crypto.randomUUID(), session_id: row.id,
      member_user_id: member.id, member_name: member.name,
      status: "invited", created_at: now,
      expires_at: row.expires_at, guest_id: null,
    };
    await run(env,
      `INSERT INTO live_studio_invites
         (id, session_id, member_user_id, member_name, status,
          created_at, expires_at)
       VALUES (?, ?, ?, ?, 'invited', ?, ?)`,
      invite.id, row.id, member.id, member.name, now,
      row.expires_at);
  } else if (invite.status !== "invited") {
    await run(env,
      `UPDATE live_studio_invites
          SET status = 'invited', created_at = ?,
              expires_at = ?, responded_at = NULL
        WHERE id = ?`, now, row.expires_at, invite.id);
    invite = { ...invite, status: "invited", created_at: now,
      expires_at: row.expires_at };
  }
  await schedulePush(ctx, notifyUserApproval(env, {
    userId: member.id,
    title: "Live Studio guest invitation",
    message: `${row.host_name || "The host"} invited you to `
      + "join a BCW Live Studio stream as a guest. Tap this "
      + "notification to open the simple guest screen and "
      + "accept. You will wait until the host admits you.",
    target: "live-studio-guests",
  }).catch(() => {}));
  return ok({ invited: true, invite: inviteOut(invite),
    ...(await hostStatePayload(env, row)) }, existing ? 200 : 201);
}

export async function liveStudioHostEnd(request, env) {
  const actor = await requireActor(request, env);
  const body = await readBody(request, 8192);
  const row = await requireHostSession(env, actor, body,
    { allowEnded: true });
  await endSessionRow(env, row, "host_ended");
  return ok({
    ended: true, sessionId: row.id, status: row.status,
    usage: await usageOut(env),
  });
}

/** Owner-only hard guard control. Body { usageGuardGb }. */
export async function liveStudioUsageGuard(request, env) {
  const actor = await requireActor(request, env);
  if (!isOwnerActor(actor)) {
    throw new ApiError(403, "owner_only",
      "Only the Owner can change the Live Studio usage guard.");
  }
  const body = await readBody(request, 8192);
  const guardGb = await maybeUpdateUsageGuard(env, actor,
    pick(body, "usageGuardGb", "usage_guard_gb"));
  return ok({ usage: await usageOut(env, guardGb) });
}

/** Usage estimate + RTC setup status (names only, no values).
 *  Missing-secret names are shown only to Owner/Admin-tagged
 *  actors; other allowed members see configured flags only. */
export async function liveStudioUsage(request, env) {
  const actor = await requireActor(request, env);
  await assertGuestsAllowed(env, actor);
  await ensureLiveStudioTables(env);
  const privileged = actor.kind === "admin"
    || Boolean(actor.taggedRole);
  return ok({
    usage: await usageOut(env),
    rtc: {
      ...rtcStatusOut(env),
      ...(privileged
        ? { missingSecrets: rtcMissingSecretNames(env) } : {}),
    },
    caps: {
      hardMaxGuests: GUEST_HARD_MAX,
      maxCameraGuests: GUEST_CAMERA_MAX,
      videoHeights: GUEST_VIDEO_HEIGHTS,
      audioKbps: GUEST_AUDIO_KBPS,
    },
  });
}

// ---------- Guest endpoints ----------

/**
 * Put one invited approved member into one session's waiting
 * area (or refresh their waiting/admitted row on rejoin:
 * token and SFU session rotate, state is kept).
 */
async function joinSessionAsGuest(env, actor, row, body,
    invite = null) {
  if (!actor.userId) {
    throw new ApiError(403, "guest_requires_member_account",
      "Only an invited BCW member can join as a guest, from "
      + "the BCW Tools Pro app with their member account.");
  }
  if (isHostOf(actor, row)) {
    throw new ApiError(409, "host_cannot_join_as_guest",
      "You are the host of this session.");
  }
  if (!rtcSfuConfigured(env)) throw setupNeededError(env);
  await sweepStaleGuests(env, row.id);
  const existing = await first(env,
    `SELECT * FROM live_studio_guests
      WHERE session_id = ? AND user_id = ?`, row.id, actor.userId);
  if (existing && existing.state === "removed") {
    const reinvited = invite && existing.removed_at
      && invite.created_at > existing.removed_at;
    if (!reinvited) {
      throw new ApiError(403, "guest_removed",
        "The host removed you from this guest session. "
        + "میزبان نے آپ کو اس guest session سے ہٹا دیا ہے۔");
    }
  }
  if (!existing || existing.state === "left"
      || existing.state === "removed") {
    const counts = await first(env,
      `SELECT
         SUM(CASE WHEN state = 'waiting' THEN 1 ELSE 0 END)
           AS waiting,
         SUM(CASE WHEN state = 'admitted' THEN 1 ELSE 0 END)
           AS admitted
       FROM live_studio_guests WHERE session_id = ?`, row.id);
    const waiting = Number(counts?.waiting) || 0;
    const admitted = Number(counts?.admitted) || 0;
    if (waiting >= GUEST_WAITING_MAX
        || waiting + admitted
          >= GUEST_WAITING_MAX + GUEST_HARD_MAX) {
      throw new ApiError(409, "guest_waiting_full",
        "The waiting area for this stream is full. "
        + "Please try again later. "
        + "اس stream کا waiting area بھرا ہوا ہے۔");
    }
  }
  const name = cleanString(pick(body, "name", "guestName"), 80)
    || actor.name;
  const wantsCamera = boolVal(pick(body, "camera", "cameraOn"));
  const cameraOn = wantsCamera
    && Boolean(row.guest_video_allowed);
  const provider = rtcProvider();
  const { sessionId: rtcSessionId } =
    await provider.createSession(env);
  const ice = await provider.iceServers(env, actor);
  const guestToken = randomToken(32);
  const guestTokenHash = await sha256Hex(
    `live-studio-guest:${guestToken}`);
  const now = nowIso();
  let guest;
  if (existing) {
    const keepState = existing.state === "admitted"
      ? "admitted" : "waiting";
    await closeRtcTracks(env, existing.rtc_session_id,
      [existing.mic_mid, existing.cam_mid]);
    await run(env,
      `UPDATE live_studio_guests
          SET name = ?, state = ?, camera_on = ?, mic_on = 1,
              rtc_session_id = ?, published_mic = 0,
              published_cam = 0, mic_mid = NULL, cam_mid = NULL,
              guest_token_hash = ?,
              invite_id = COALESCE(?, invite_id),
              last_seen_at = ?, removed_at = NULL, left_at = NULL
        WHERE id = ?`,
      name, keepState, cameraOn ? 1 : 0, rtcSessionId,
      guestTokenHash, invite?.id || null, now, existing.id);
    guest = { ...existing, name, state: keepState,
      camera_on: cameraOn ? 1 : 0, rtc_session_id: rtcSessionId,
      published_mic: 0, published_cam: 0 };
  } else {
    guest = {
      id: crypto.randomUUID(), session_id: row.id,
      user_id: actor.userId, name, state: "waiting",
      camera_on: cameraOn ? 1 : 0, mic_on: 1, muted_by_host: 0,
      rtc_session_id: rtcSessionId, published_mic: 0,
      published_cam: 0, invite_id: invite?.id || null,
      joined_at: now, last_seen_at: now,
    };
    await run(env,
      `INSERT INTO live_studio_guests
         (id, session_id, user_id, name, state, camera_on,
          rtc_session_id, guest_token_hash, invite_id,
          joined_at, last_seen_at)
       VALUES (?, ?, ?, ?, 'waiting', ?, ?, ?, ?, ?, ?)`,
      guest.id, row.id, actor.userId, name,
      cameraOn ? 1 : 0, rtcSessionId, guestTokenHash,
      invite?.id || null, now, now);
  }
  if (invite) {
    await run(env,
      `UPDATE live_studio_invites
          SET status = 'accepted', responded_at = ?, guest_id = ?
        WHERE id = ?`, now, guest.id, invite.id);
  }
  return ok({
    sessionId: row.id,
    rtcSessionId,
    guestId: guest.id,
    guestToken,
    state: guest.state,
    hostName: row.host_name || "Host",
    programmeName: `${row.host_name || "Host"} programme`,
    videoAllowed: Boolean(row.guest_video_allowed),
    videoHeight: row.guest_video_height,
    cameraOn,
    maxGuests: row.max_guests,
    hardMaxGuests: GUEST_HARD_MAX,
    maxCameraGuests: GUEST_CAMERA_MAX,
    audioKbps: GUEST_AUDIO_KBPS,
    expiresAt: row.expires_at,
    iceServers: ice.iceServers,
    turnConfigured: ice.turnConfigured,
    ...(ice.turnConfigured ? {} : {
      setupWarning:
        "Some networks may not connect yet. Guest voice still "
        + "works on most connections.",
    }),
  }, existing ? 200 : 201);
}

/** My pending BCW guest invitations (live sessions only). */
export async function liveStudioMyInvites(request, env) {
  const actor = await requireActor(request, env);
  await ensureLiveStudioTables(env);
  if (!actor.userId) return ok({ invites: [] });
  const rows = await all(env,
    `SELECT i.*, s.host_name, s.guest_video_allowed,
            s.guest_video_height, s.max_guests, s.expires_at
            AS session_expires_at, s.status AS session_status,
            s.last_seen_at AS host_last_seen_at
       FROM live_studio_invites i
       JOIN live_studio_sessions s ON s.id = i.session_id
      WHERE i.member_user_id = ? AND i.status = 'invited'
      ORDER BY i.created_at DESC LIMIT 20`, actor.userId);
  const invites = [];
  for (const r of rows) {
    const live = r.session_status === "open"
      && Date.parse(r.session_expires_at) > Date.now()
      && secondsSince(r.host_last_seen_at) <= HOST_STALE_SECONDS;
    if (!live) continue;
    invites.push({
      ...inviteOut(r),
      hostName: r.host_name || "Host",
      programmeName: `${r.host_name || "Host"} programme`,
      videoAllowed: Boolean(r.guest_video_allowed),
      videoHeight: r.guest_video_height,
      maxGuests: r.max_guests,
    });
  }
  return ok({ invites });
}

/** Accept a BCW invitation. Body { inviteId, name, camera }.
 * The invitation itself is the authorisation: an invited
 * ordinary member can accept and use the simple guest screen
 * even while Live Studio/Guests are Hidden for ordinary
 * members. Hosting still needs the Guests feature control. */
export async function liveStudioInviteAccept(request, env) {
  const actor = await requireActor(request, env);
  await ensureLiveStudioTables(env);
  await rateLimit(env, `live-guests-accept:${actor.id}`, 10, 600);
  const body = await readBody(request, 8192);
  const inviteId = cleanString(
    pick(body, "inviteId", "invite_id"), 80);
  const invite = inviteId ? await first(env,
    `SELECT * FROM live_studio_invites
      WHERE id = ? AND member_user_id = ?`,
    inviteId, actor.userId || "") : null;
  if (!invite || invite.status !== "invited") {
    throw new ApiError(404, "invite_not_found",
      "This invitation was not found or has expired. "
      + "یہ دعوت نہیں ملی یا ختم ہو گئی ہے۔");
  }
  const row = await sessionById(env, invite.session_id);
  if (!row) {
    throw new ApiError(410, "guest_session_ended",
      SESSION_ENDED_MESSAGE);
  }
  await sweepSession(env, row);
  if (row.status !== "open") {
    throw new ApiError(410, "guest_session_ended",
      SESSION_ENDED_MESSAGE);
  }
  return joinSessionAsGuest(env, actor, row, body, invite);
}

/** Decline a BCW invitation. Body { inviteId }. */
export async function liveStudioInviteDecline(request, env) {
  const actor = await requireActor(request, env);
  await ensureLiveStudioTables(env);
  const body = await readBody(request, 8192);
  const inviteId = cleanString(
    pick(body, "inviteId", "invite_id"), 80);
  const invite = inviteId ? await first(env,
    `SELECT * FROM live_studio_invites
      WHERE id = ? AND member_user_id = ?`,
    inviteId, actor.userId || "") : null;
  if (!invite) {
    throw new ApiError(404, "invite_not_found",
      "This invitation was not found.");
  }
  if (invite.status === "invited") {
    await run(env,
      `UPDATE live_studio_invites
          SET status = 'declined', responded_at = ?
        WHERE id = ?`, nowIso(), invite.id);
    invite.status = "declined";
  }
  return ok({ declined: true, invite: inviteOut(invite) });
}

async function guestByToken(env, actor, body) {
  const token = cleanString(
    pick(body, "guestToken", "guest_token"), 200);
  if (!token) {
    throw new ApiError(401, "guest_token_required",
      "Join the guest session first.");
  }
  const hash = await sha256Hex(`live-studio-guest:${token}`);
  const guest = await first(env,
    "SELECT * FROM live_studio_guests WHERE guest_token_hash = ?",
    hash);
  // The token is scoped to its session AND bound to the BCW
  // account that joined: another account cannot use it.
  if (!guest || !actor.userId
      || String(guest.user_id) !== String(actor.userId)) {
    throw new ApiError(401, "guest_token_invalid",
      "This guest session is no longer valid. "
      + "Please accept a new BCW invitation from the host.");
  }
  const row = await sessionById(env, guest.session_id);
  return { guest, row };
}

export async function liveStudioGuestState(request, env) {
  const actor = await requireActor(request, env);
  await ensureLiveStudioTables(env);
  const body = await readBody(request, 8192);
  const { guest, row } = await guestByToken(env, actor, body);
  if (!row) {
    return ok({ state: "removed", sessionEnded: true,
      mutedByHost: Boolean(guest.muted_by_host),
      publishers: [] });
  }
  await sweepSession(env, row);
  const now = nowIso();
  await run(env,
    "UPDATE live_studio_guests SET last_seen_at = ? WHERE id = ?",
    now, guest.id);
  guest.last_seen_at = now;
  if (row.status !== "open") {
    return ok({
      state: "removed", sessionEnded: true,
      hostName: row.host_name || "Host",
      programmeName: `${row.host_name || "Host"} programme`,
      mutedByHost: Boolean(guest.muted_by_host),
      publishers: [],
    });
  }
  const state = guest.state === "left" ? "removed" : guest.state;
  const publishers = [];
  if (state === "admitted") {
    if (row.host_published_mic && row.host_rtc_session_id) {
      publishers.push({
        publisherUserId: row.host_user_id || "host",
        guestId: "",
        name: row.host_name || "Host",
        isHost: true,
        rtcSessionId: row.host_rtc_session_id,
        tracks: [{ kind: "host-mic", trackName: "host-mic" }],
      });
    }
    const others = await all(env,
      `SELECT * FROM live_studio_guests
        WHERE session_id = ? AND state = 'admitted' AND id != ?
        ORDER BY joined_at ASC`, row.id, guest.id);
    for (const other of others) {
      const tracks = guestTracksOut(other, row);
      if (!tracks.length || !other.rtc_session_id) continue;
      publishers.push({
        publisherUserId: other.user_id,
        guestId: other.id,
        name: other.name || "Guest",
        isHost: false,
        rtcSessionId: other.rtc_session_id,
        tracks,
      });
    }
  }
  return ok({
    sessionId: row.id,
    guestId: guest.id,
    state,
    sessionEnded: false,
    hostName: row.host_name || "Host",
    programmeName: `${row.host_name || "Host"} programme`,
    mutedByHost: Boolean(guest.muted_by_host),
    cameraOn: Boolean(guest.camera_on),
    videoAllowed: Boolean(row.guest_video_allowed),
    videoHeight: row.guest_video_height,
    maxGuests: row.max_guests,
    expiresAt: row.expires_at,
    publishers,
  });
}

export async function liveStudioGuestLeave(request, env) {
  const actor = await requireActor(request, env);
  await ensureLiveStudioTables(env);
  const body = await readBody(request, 8192);
  const { guest } = await guestByToken(env, actor, body);
  if (guest.state === "waiting" || guest.state === "admitted") {
    await run(env,
      `UPDATE live_studio_guests
          SET state = 'left', left_at = ?,
              published_mic = 0, published_cam = 0
        WHERE id = ?`, nowIso(), guest.id);
    await closeRtcTracks(env, guest.rtc_session_id,
      [guest.mic_mid, guest.cam_mid]);
  }
  return ok({ left: true });
}

// ---------- RTC signalling (SDP proxy, secrets server-side) ----------

/**
 * Who is calling an /rtc/* endpoint? The phone sends its own
 * SFU session id (body.sessionId); it must belong to the host
 * of a live session (and the caller must be that host) or to a
 * guest in a live session (and the caller must be that guest's
 * BCW account). Returns { row, guest|null, isHost }.
 */
async function requireRtcParticipant(env, actor, body) {
  await ensureLiveStudioTables(env);
  const rtcSessionId = cleanString(
    pick(body, "sessionId", "session_id", "rtcSessionId"), 200);
  if (!rtcSessionId) {
    throw new ApiError(400, "rtc_session_required",
      "The guest connection is out of date. Please reconnect.");
  }
  const guest = await first(env,
    `SELECT * FROM live_studio_guests WHERE rtc_session_id = ?
      ORDER BY joined_at DESC LIMIT 1`, rtcSessionId);
  if (guest) {
    if (!actor.userId
        || String(guest.user_id) !== String(actor.userId)) {
      throw new ApiError(403, "rtc_session_mismatch",
        "The guest connection is out of date. Please reconnect.");
    }
    const row = await sessionById(env, guest.session_id);
    if (!row) {
      throw new ApiError(410, "guest_session_ended",
        SESSION_ENDED_MESSAGE);
    }
    await sweepSession(env, row);
    if (row.status !== "open") {
      throw new ApiError(410, "guest_session_ended",
        SESSION_ENDED_MESSAGE);
    }
    return { row, guest, isHost: false, rtcSessionId };
  }
  const row = await first(env,
    `SELECT * FROM live_studio_sessions
      WHERE host_rtc_session_id = ?
      ORDER BY created_at DESC LIMIT 1`, rtcSessionId);
  if (row && isHostOf(actor, row)) {
    await sweepSession(env, row);
    if (row.status !== "open") {
      throw new ApiError(410, "guest_session_ended",
        SESSION_ENDED_MESSAGE);
    }
    return { row, guest: null, isHost: true, rtcSessionId };
  }
  throw new ApiError(409, "rtc_session_mismatch",
    "The guest connection is out of date. Please reconnect. "
    + "guest رابطہ پرانا ہو گیا ہے۔ دوبارہ جوڑیں۔");
}

/**
 * Publish my track(s). Host: host-mic only. Guest: guest-mic,
 * plus guest-cam only when the session allows video and this
 * guest joined with camera. Track names are fixed here
 * (host-mic / guest-mic-<guestId> / guest-cam-<guestId>) so
 * subscribers and the host mixer map them exactly. A waiting
 * guest may publish (their phone keeps the track disabled);
 * nobody can subscribe until the host admits them.
 */
export async function liveStudioRtcPublish(request, env) {
  const actor = await requireActor(request, env);
  const body = await readBody(request, 262_144);
  const { row, guest, isHost, rtcSessionId } =
    await requireRtcParticipant(env, actor, body);
  // An invited guest participant may publish even while the
  // studio is Hidden for ordinary members; the host still
  // needs the Guests feature control.
  if (isHost) await assertGuestsAllowed(env, actor);
  await rateLimit(env, `live-guests-publish:${actor.id}`, 30, 60);
  if (!isHost && guest.state !== "waiting"
      && guest.state !== "admitted") {
    throw new ApiError(403, "guest_not_in_session",
      "You are no longer in this guest session.");
  }
  const rawTracks = Array.isArray(body.tracks) ? body.tracks : [];
  if (!rawTracks.length || rawTracks.length > 2) {
    throw new ApiError(400, "tracks_invalid",
      "Publish the mic track, the camera track, or both.");
  }
  const tracks = [];
  const kinds = new Set();
  for (const t of rawTracks) {
    const kind = cleanString(t?.kind || t?.trackName, 30)
      .toLowerCase();
    const mid = cleanString(t?.mid, 20);
    if (!mid || kinds.has(kind)) {
      throw new ApiError(400, "tracks_invalid",
        "Each track needs a mid and one kind, once each.");
    }
    kinds.add(kind);
    if (isHost) {
      if (kind !== "host-mic") {
        throw new ApiError(403, "track_not_allowed",
          "The host can publish only the host mic here.");
      }
      tracks.push({ location: "local", mid,
        trackName: "host-mic", kind });
    } else if (kind === "guest-mic") {
      tracks.push({ location: "local", mid,
        trackName: `guest-mic-${guest.id}`, kind });
    } else if (kind === "guest-cam") {
      if (!row.guest_video_allowed || !guest.camera_on) {
        throw new ApiError(403, "guest_camera_not_allowed",
          "Camera is not allowed in this guest session. "
          + "You can join audio-only. "
          + "اس guest session میں camera کی اجازت نہیں ہے۔");
      }
      tracks.push({ location: "local", mid,
        trackName: `guest-cam-${guest.id}`, kind });
    } else {
      throw new ApiError(403, "track_not_allowed",
        "Guests can publish only guest mic and guest camera.");
    }
  }
  const sessionDescription = cleanRtcSdp(body, "offer");
  const data = await rtcProvider().publish(
    env, rtcSessionId, sessionDescription,
    tracks.map(({ location, mid, trackName }) =>
      ({ location, mid, trackName })));
  const outTracks = rtcProviderTracksOut(data).map((t, i) => ({
    ...t,
    kind: tracks[i]?.kind || t.trackName,
    trackName: tracks[i]?.trackName || t.trackName,
    guestId: guest?.id || "",
  }));
  for (const [i, t] of outTracks.entries()) {
    if (t.errorCode) continue;
    const mid = tracks[i].mid;
    if (isHost) {
      await run(env,
        `UPDATE live_studio_sessions
            SET host_published_mic = 1, host_mic_mid = ?
          WHERE id = ?`, mid, row.id);
    } else if (t.kind === "guest-mic") {
      await run(env,
        `UPDATE live_studio_guests
            SET published_mic = 1, mic_mid = ?, mic_on = 1
          WHERE id = ?`, mid, guest.id);
    } else if (t.kind === "guest-cam") {
      await run(env,
        `UPDATE live_studio_guests
            SET published_cam = 1, cam_mid = ?
          WHERE id = ?`, mid, guest.id);
    }
  }
  if (isHost) await touchHost(env, row);
  return ok({
    sessionId: rtcSessionId,
    guestSessionId: row.id,
    sessionDescription: data.sessionDescription || null,
    tracks: outTracks,
    published: outTracks.some((t) => !t.errorCode),
  });
}

/**
 * Subscribe to admitted publishers. Body { sessionId (own SFU
 * session), tracks: [{ publisherUserId, kind }] } with kinds
 * host-mic / guest-mic / guest-cam. Every target is validated
 * against this session's admitted, published guests (waiting
 * or removed guests can never be subscribed), so a client
 * cannot reach arbitrary provider sessions. The provider
 * answer is an offer: answer it via /rtc/renegotiate.
 */
export async function liveStudioRtcSubscribe(request, env) {
  const actor = await requireActor(request, env);
  const body = await readBody(request, 65_536);
  const { row, guest, isHost, rtcSessionId } =
    await requireRtcParticipant(env, actor, body);
  if (isHost) await assertGuestsAllowed(env, actor);
  await rateLimit(env, `live-guests-subscribe:${actor.id}`,
    120, 60);
  if (!isHost && guest.state !== "admitted") {
    throw new ApiError(403, "guest_not_admitted",
      "The host must admit you before you can hear the stream. "
      + "میزبان کے admit کرنے کے بعد ہی آپ سن سکیں گے۔");
  }
  const rawTracks = Array.isArray(body.tracks) ? body.tracks : [];
  if (!rawTracks.length
      || rawTracks.length > GUEST_HARD_MAX * 2 + 1) {
    throw new ApiError(400, "tracks_invalid",
      "Choose at least one guest track to listen to.");
  }
  const admitted = await all(env,
    `SELECT * FROM live_studio_guests
      WHERE session_id = ? AND state = 'admitted'`, row.id);
  const wanted = [];
  for (const t of rawTracks) {
    const kind = cleanString(t?.kind || t?.trackName, 30)
      .toLowerCase();
    const publisherUserId = cleanString(
      t?.publisherUserId || t?.userId, 100);
    const publisherGuestId = cleanString(t?.guestId, 80);
    if (kind === "host-mic") {
      if (isHost || !row.host_published_mic
          || !row.host_rtc_session_id) {
        throw new ApiError(409, "publisher_not_available",
          "The host mic is not available right now.");
      }
      wanted.push({
        location: "remote", sessionId: row.host_rtc_session_id,
        trackName: "host-mic", kind,
        publisherUserId: row.host_user_id || "host",
        guestId: "",
      });
      continue;
    }
    if (kind !== "guest-mic" && kind !== "guest-cam") {
      throw new ApiError(400, "tracks_invalid",
        "Each track needs kind host-mic, guest-mic or guest-cam.");
    }
    const target = admitted.find((g) =>
      (publisherGuestId && g.id === publisherGuestId)
      || (publisherUserId
        && String(g.user_id) === publisherUserId));
    const published = target && (kind === "guest-mic"
      ? target.published_mic
      : target.published_cam && target.camera_on
        && row.guest_video_allowed);
    if (!target || !published || !target.rtc_session_id) {
      throw new ApiError(409, "publisher_not_available",
        "That guest is no longer publishing. Refresh and try "
        + "again. وہ guest اب نشر نہیں کر رہا۔",
        { publisherUserId });
    }
    if (!isHost && target.id === guest.id) {
      throw new ApiError(400, "tracks_invalid",
        "You cannot subscribe to your own track.");
    }
    wanted.push({
      location: "remote", sessionId: target.rtc_session_id,
      trackName: `${kind}-${target.id}`, kind,
      publisherUserId: target.user_id, guestId: target.id,
    });
  }
  const uniqueWanted = [...new Map(wanted.map((w) =>
    [`${w.sessionId}/${w.trackName}`, w])).values()];
  const data = await rtcProvider().subscribe(
    env, rtcSessionId,
    uniqueWanted.map(({ location, sessionId, trackName }) =>
      ({ location, sessionId, trackName })));
  const outTracks = rtcProviderTracksOut(data).map((t, i) => {
    const match = uniqueWanted.find((w) =>
      w.sessionId === t.sessionId && w.trackName === t.trackName)
      || uniqueWanted[i] || {};
    return {
      ...t,
      kind: match.kind || t.trackName,
      trackName: match.trackName || t.trackName,
      publisherUserId: match.publisherUserId || "",
      guestId: match.guestId || "",
    };
  });
  if (isHost) await touchHost(env, row);
  return ok({
    sessionId: rtcSessionId,
    guestSessionId: row.id,
    sessionDescription: data.sessionDescription || null,
    requiresRenegotiation: Boolean(data.sessionDescription),
    tracks: outTracks,
  });
}

export async function liveStudioRtcRenegotiate(request, env) {
  const actor = await requireActor(request, env);
  const body = await readBody(request, 262_144);
  const { row, isHost, rtcSessionId } =
    await requireRtcParticipant(env, actor, body);
  await rateLimit(env, `live-guests-renegotiate:${actor.id}`,
    120, 60);
  const sessionDescription = cleanRtcSdp(body, "answer");
  const data = await rtcProvider().renegotiate(
    env, rtcSessionId, sessionDescription);
  if (isHost) await touchHost(env, row);
  return ok({
    sessionId: rtcSessionId,
    guestSessionId: row.id,
    renegotiated: true,
    sessionDescription: data.sessionDescription || null,
  });
}

/** Close tracks on my SFU session. Body { sessionId,
 *  tracks: [{ mid, kind? }] }. */
export async function liveStudioRtcCloseTracks(request, env) {
  const actor = await requireActor(request, env);
  const body = await readBody(request, 65_536);
  const { row, guest, isHost, rtcSessionId } =
    await requireRtcParticipant(env, actor, body);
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
    const kind = cleanString(t?.kind || t?.trackName, 30)
      .toLowerCase();
    if (["host-mic", "guest-mic", "guest-cam"].includes(kind)) {
      kinds.push(kind);
    }
  }
  const data = await rtcProvider().closeTracks(
    env, rtcSessionId, tracks);
  for (const kind of kinds) {
    if (isHost && kind === "host-mic") {
      await run(env,
        `UPDATE live_studio_sessions SET host_published_mic = 0
          WHERE id = ?`, row.id);
    } else if (!isHost && kind === "guest-mic") {
      await run(env,
        `UPDATE live_studio_guests SET published_mic = 0
          WHERE id = ?`, guest.id);
    } else if (!isHost && kind === "guest-cam") {
      await run(env,
        `UPDATE live_studio_guests SET published_cam = 0
          WHERE id = ?`, guest.id);
    }
  }
  return ok({
    sessionId: rtcSessionId,
    guestSessionId: row.id,
    closed: true,
    tracks: rtcProviderTracksOut(data),
    sessionDescription: data.sessionDescription || null,
  });
}
