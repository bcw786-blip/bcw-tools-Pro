// D1 access helpers. The binding must be named DB (see wrangler.toml).
import { ApiError, nowIso, randomToken, sha256Hex, buildSearchText, companyFromModel } from "./util.js";
import {
  resolveCountry, countryFields, countryNameForCode, countrySearchTerms,
} from "./country.js";
// Presence shape for publicUser. presence.js imports the D1 helpers
// above; this cycle is safe because neither module calls the other
// during initialisation (same pattern as chat.js <-> admin.js).
import { presenceOut } from "./presence.js";

export const ADMIN_USER_ID = "__admin__";
export const SESSION_DAYS = 90;
export const ADMIN_SESSION_DAYS = 7;

export function db(env) {
  if (!env.DB || typeof env.DB.prepare !== "function") {
    throw new ApiError(
      500,
      "db_not_configured",
      "Database is not configured yet. Bind a D1 database as DB and apply schema.sql.",
    );
  }
  return env.DB;
}

export async function all(env, sql, ...params) {
  const { results } = await db(env).prepare(sql).bind(...params).all();
  return results || [];
}

export async function first(env, sql, ...params) {
  return (await db(env).prepare(sql).bind(...params).first()) || null;
}

export async function run(env, sql, ...params) {
  return db(env).prepare(sql).bind(...params).run();
}

// ---------- Settings (key/value; secrets such as hashes never leave the server) ----------

export async function getSetting(env, key, fallback = null) {
  const row = await first(env, "SELECT value FROM settings WHERE key = ?", key);
  return row ? row.value : fallback;
}

/** Many settings in ONE query (settings screens were ~15-20
 *  sequential round-trips and felt like disconnects on mobile). */
export async function getSettingsMap(env, keys) {
  if (!keys.length) return {};
  const marks = keys.map(() => "?").join(",");
  const rows = await all(env,
    `SELECT key, value FROM settings WHERE key IN (${marks})`, ...keys);
  const out = {};
  for (const r of rows) out[r.key] = r.value;
  return out;
}

export async function setSetting(env, key, value) {
  await run(
    env,
    `INSERT INTO settings (key, value, updated_at) VALUES (?, ?, ?)
     ON CONFLICT(key) DO UPDATE SET value = excluded.value, updated_at = excluded.updated_at`,
    key,
    value === null || value === undefined ? null : String(value),
    nowIso(),
  );
}

export async function getJsonSetting(env, key, fallback) {
  const raw = await getSetting(env, key, null);
  if (raw === null) return fallback;
  try {
    return JSON.parse(raw);
  } catch {
    return fallback;
  }
}

/** Boolean setting stored as "1"/"0" (e.g. allow_vpn, default off). */
export async function getBoolSetting(env, key, fallback = false) {
  const raw = await getSetting(env, key, null);
  if (raw === null || raw === undefined) return fallback;
  return ["1", "true", "yes", "on"].includes(String(raw).trim().toLowerCase());
}

// ---------- Users ----------

// Gender (required at registration since 2026-12-17; existing users may
// have NULL until they set it via POST /api/me/gender).
export const GENDER_VALUES = ["male", "female", "other"];
export const GENDER_URDU = { male: "", female: "", other: "" };

/** "Male" / " female " -> "male" / "female"; anything else -> "". */
export function normalizeGender(value) {
  const g = String(value ?? "").trim().toLowerCase();
  return GENDER_VALUES.includes(g) ? g : "";
}

let usersGenderReady = false;
/**
 * Additive migration, same pattern as admins.permissions: add
 * users.gender once on live databases created before it existed.
 * Must run before any INSERT/UPDATE/SELECT that names the column.
 * (SELECT * and publicUser tolerate the column being absent.)
 */
export async function ensureUsersGenderColumn(env) {
  if (usersGenderReady) return;
  const cols = await all(env, "PRAGMA table_info(users)");
  if (cols.length && !cols.some((c) => c.name === "gender")) {
    try {
      await run(env, "ALTER TABLE users ADD COLUMN gender TEXT");
    } catch (err) {
      // Another isolate may have added it first; that is fine.
      if (!/duplicate column/i.test(String(err?.message || err))) throw err;
    }
  }
  usersGenderReady = true;
}

// Approval-request block (2026-12-17): an admin (approveUsers or
// communityModeration right; owner always) can stop one user from
// sending approval requests -- name-change requests and community
// group/channel submissions. Stored as users.approval_requests_blocked
// (1 = blocked, default 0). The account itself keeps working; this is
// NOT the account block (users.status = 'blocked').
export const APPROVAL_BLOCKED_MESSAGE =
  "You cannot send approval requests. Please contact the admin team. "
  + "آپ منظوری کی درخواستیں نہیں بھیج سکتے۔ براہ کرم ایڈمن ٹیم سے رابطہ کریں۔";

let usersEmailVerifiedReady = false;
/** Additive migration: users.email_verified_at (identity linking
 *  checks it; older databases may not have the column). */
export async function ensureUsersEmailVerifiedColumn(env) {
  if (usersEmailVerifiedReady) return;
  const cols = await all(env, "PRAGMA table_info(users)");
  if (cols.length && !cols.some((c) => c.name === "email_verified_at")) {
    try {
      await run(env,
        "ALTER TABLE users ADD COLUMN email_verified_at TEXT");
    } catch (err) {
      if (!/duplicate column/i.test(String(err?.message || err))) throw err;
    }
  }
  usersEmailVerifiedReady = true;
}

let usersApprovalBlockedReady = false;
/**
 * Additive migration, same pattern as users.gender: add
 * users.approval_requests_blocked once on live databases created
 * before it existed. Must run before any INSERT/UPDATE/SELECT that
 * names the column. (SELECT * and publicUser tolerate it absent.)
 */
export async function ensureUsersApprovalBlockedColumn(env) {
  if (usersApprovalBlockedReady) return;
  const cols = await all(env, "PRAGMA table_info(users)");
  if (cols.length && !cols.some((c) => c.name === "approval_requests_blocked")) {
    try {
      await run(env,
        "ALTER TABLE users ADD COLUMN approval_requests_blocked "
        + "INTEGER NOT NULL DEFAULT 0");
    } catch (err) {
      // Another isolate may have added it first; that is fine.
      if (!/duplicate column/i.test(String(err?.message || err))) throw err;
    }
  }
  usersApprovalBlockedReady = true;
}

/** Current approval-request block state for one user (fresh read). */
export async function approvalBlockedFor(env, userId) {
  await ensureUsersApprovalBlockedColumn(env);
  const row = await first(env,
    "SELECT approval_requests_blocked FROM users WHERE id = ?", userId);
  return Boolean(row?.approval_requests_blocked);
}

/**
 * Gate for approval-request submissions (name change, community):
 * throws the plain English + Urdu notice when the admin team has
 * blocked this user from sending approval requests.
 */
export async function assertApprovalRequestsAllowed(env, user) {
  if (await approvalBlockedFor(env, user.id)) {
    throw new ApiError(403, "approval_blocked", APPROVAL_BLOCKED_MESSAGE);
  }
}

// ---------- Profile (2026-12-17) ----------
// Optional member profile: qualification, about me, date of birth and
// a per-field public/private choice (profile_visibility JSON). City is
// the existing user_city (written by the user) and gender the existing
// gender column. Email and WhatsApp are NEVER public: they have no
// visibility toggle and are never returned by the public profile
// endpoint (profile.js). Defaults: qualification / about me / city
// public (only shown when filled), date of birth and gender private.
// Every shareable profile field has its own public/private toggle.
// Email and WhatsApp are NEVER in this list: no toggle, never public.
// Defaults: optional text fields public (shown only when filled),
// date of birth / gender / student / employed private, and the two
// opt-in signals (available to help, voice chat rooms) public.
export const PROFILE_VISIBILITY_KEYS = [
  "qualification", "aboutMe", "hobbies", "occupation", "country",
  "languages", "favouriteBook", "favouriteMusic", "favouriteFood",
  "favouriteSport", "interests", "skills",
  "isStudent", "isEmployed", "availableToHelp",
  "interestedInVoiceChatRooms",
  "dateOfBirth", "city", "gender",
];
export const PROFILE_VISIBILITY_DEFAULTS = {
  qualification: "public",
  aboutMe: "public",
  hobbies: "public",
  occupation: "public",
  country: "public",
  languages: "public",
  favouriteBook: "public",
  favouriteMusic: "public",
  favouriteFood: "public",
  favouriteSport: "public",
  interests: "public",
  skills: "public",
  isStudent: "private",
  isEmployed: "private",
  availableToHelp: "public",
  interestedInVoiceChatRooms: "public",
  dateOfBirth: "private",
  city: "public",
  gender: "private",
};

// Rich profile categories stored extensibly as JSON in
// users.profile_fields ({key: value}, non-empty entries only), so
// future categories need no new column. Text fields are free text;
// the four yes/no fields store "yes" / "no" / "prefer_not_to_say".
export const PROFILE_JSON_TEXT_FIELDS = [
  "occupation", "country", "languages", "favouriteBook",
  "favouriteMusic", "favouriteFood", "favouriteSport",
  "interests", "skills",
];
export const PROFILE_YES_NO_FIELDS = [
  "isStudent", "isEmployed", "availableToHelp",
  "interestedInVoiceChatRooms",
];
export const PROFILE_JSON_FIELDS = [
  ...PROFILE_JSON_TEXT_FIELDS, ...PROFILE_YES_NO_FIELDS,
];
export const PROFILE_YES_NO_VALUES = ["yes", "no", "prefer_not_to_say"];

/** Stored profile_fields JSON (or object) -> full {key: value} map. */
export function parseProfileFields(raw) {
  let saved = raw;
  if (typeof raw === "string") {
    try { saved = JSON.parse(raw); } catch { saved = null; }
  }
  const out = Object.fromEntries(PROFILE_JSON_FIELDS.map((k) => [k, ""]));
  if (saved && typeof saved === "object" && !Array.isArray(saved)) {
    for (const key of PROFILE_JSON_FIELDS) {
      if (saved[key] !== undefined && saved[key] !== null) {
        out[key] = String(saved[key]);
      }
    }
  }
  return out;
}

/** Full map -> stored JSON with empty entries dropped. */
export function stringifyProfileFields(fields) {
  const out = {};
  for (const key of PROFILE_JSON_FIELDS) {
    const value = String(fields?.[key] ?? "").trim();
    if (value) out[key] = value;
  }
  return JSON.stringify(out);
}

/** Stored JSON (or object) -> full { key: "public"|"private" } map. */
export function parseProfileVisibility(raw) {
  let saved = raw;
  if (typeof raw === "string") {
    try { saved = JSON.parse(raw); } catch { saved = null; }
  }
  const out = { ...PROFILE_VISIBILITY_DEFAULTS };
  if (saved && typeof saved === "object" && !Array.isArray(saved)) {
    // Accept the snake_case / short aliases older clients might send.
    const alias = { about: "aboutMe", about_me: "aboutMe",
      date_of_birth: "dateOfBirth", dob: "dateOfBirth" };
    for (const [key, value] of Object.entries(saved)) {
      const k = alias[key] || key;
      const v = String(value ?? "").trim().toLowerCase();
      if (PROFILE_VISIBILITY_KEYS.includes(k)
          && (v === "public" || v === "private")) out[k] = v;
    }
  }
  return out;
}

const PROFILE_COLUMNS = {
  qualification: "TEXT NOT NULL DEFAULT ''",
  about_me: "TEXT NOT NULL DEFAULT ''",
  hobbies: "TEXT NOT NULL DEFAULT ''",
  profile_fields: "TEXT",
  date_of_birth: "TEXT",
  profile_visibility: "TEXT",
};

let usersProfileReady = false;
/**
 * Additive migration, same pattern as users.gender: add the profile
 * columns once on live databases created before they existed. Must
 * run before any INSERT/UPDATE/SELECT that names them. (SELECT * and
 * publicUser tolerate the columns being absent.)
 */
export async function ensureUsersProfileColumns(env) {
  if (usersProfileReady) return;
  await ensureUsersGenderColumn(env);
  const cols = await all(env, "PRAGMA table_info(users)");
  if (cols.length) {
    for (const [name, def] of Object.entries(PROFILE_COLUMNS)) {
      if (!cols.some((c) => c.name === name)) {
        try {
          await run(env, `ALTER TABLE users ADD COLUMN ${name} ${def}`);
        } catch (err) {
          // Another isolate may have added it first; that is fine.
          if (!/duplicate column/i.test(String(err?.message || err))) throw err;
        }
      }
    }
  }
  usersProfileReady = true;
}

export function userSearchFields(u,
    { includeEmail = true, includeWhatsapp = true } = {}) {
  return [
    u.id, u.name,
    // Admin search without the viewEmail/viewPhone right passes false
    // here so a hidden contact value can never produce a match. The
    // stored search_text always keeps both (internal column only).
    includeEmail ? u.email : "",
    includeWhatsapp ? u.whatsapp : "",
    u.status, u.blocked_at,
    // Gender in English + Urdu, so admin search finds مرد / عورت / دیگر
    // as well as male / female / other.
    u.gender, GENDER_URDU[u.gender] || "",
    // Profile text, so admin search finds a qualification or words
    // from About me (and the city the user wrote on their profile).
    u.qualification, u.about_me, u.hobbies, u.user_city,
    ...Object.values(parseProfileFields(u.profile_fields)),
    u.device_id, u.device_name, u.device_company, u.os, u.os_version,
    u.app_version, u.language, u.last_city, u.last_region, u.last_country,
    // Country name/code/label/aliases (owner rule 2026-12-18), so
    // Admin search finds "Pakistan" / "pak" / "PK" even when the
    // stored country is only the code, or known only from the phone
    // dial code. Country is never masked, so these terms stay even
    // when includeWhatsapp is false; the number itself is still
    // governed by includeWhatsapp above.
    ...countrySearchTerms(resolveCountry({
      connectionCode: u.last_country, whatsapp: u.whatsapp,
    })),
  ];
}

export async function refreshSearchText(env, user) {
  await run(env, "UPDATE users SET search_text = ? WHERE id = ?",
    buildSearchText(userSearchFields(user)), user.id);
}

/** Shape returned to clients. Never includes password_hash or search_text. */
export function publicUser(u) {
  if (!u) return null;
  // Country for BCW Admin (country.js): connection country first,
  // else the WhatsApp dial code, else "not known yet". Computed
  // here, before admin.js masks email/WhatsApp, so a team admin
  // without viewPhone still receives the country -- and only the
  // country. Distinct from `country` below, which is the free-text
  // country the member wrote on their own profile.
  const country = resolveCountry({
    connectionCode: u.last_country, whatsapp: u.whatsapp,
  });
  return {
    id: u.id,
    name: u.name,
    email: u.email,
    whatsapp: u.whatsapp,
    gender: u.gender || "",
    // Profile fields. publicUser is only ever returned to the user
    // themself or to an admin (contact masking still applies there);
    // other members get the filtered shape from profile.js instead.
    qualification: u.qualification || "",
    aboutMe: u.about_me || "",
    hobbies: u.hobbies || "",
    ...parseProfileFields(u.profile_fields),
    dateOfBirth: u.date_of_birth || "",
    profileVisibility: parseProfileVisibility(u.profile_visibility),
    profile: {
      qualification: u.qualification || "",
      aboutMe: u.about_me || "",
      hobbies: u.hobbies || "",
      ...parseProfileFields(u.profile_fields),
      dateOfBirth: u.date_of_birth || "",
      city: u.user_city || "",
      gender: u.gender || "",
      visibility: parseProfileVisibility(u.profile_visibility),
    },
    status: u.status,
    // True when the admin team blocked this user from sending
    // approval requests (name change / community submissions).
    approvalBlocked: Boolean(u.approval_requests_blocked),
    emailVerified: Boolean(u.email_verified_at),
    deviceId: u.device_id || "",
    deviceName: u.device_name || "",
    deviceCompany: u.device_company || companyFromModel(u.device_name),
    os: u.os || "",
    osVersion: u.os_version || "",
    appVersion: u.app_version || "",
    language: u.language || "",
    createdAt: u.created_at,
    updatedAt: u.updated_at,
    lastLoginAt: u.last_login_at || null,
    userCity: u.user_city || "",
    gpsCity: u.gps_city || "",
    ...countryFields(country),
    countryInfo: country,
    location: {
      city: u.last_city || "", region: u.last_region || "",
      // Raw cf code, kept for older clients; countryName is the
      // same connection country as a name ("" when not stored yet).
      country: u.last_country || "",
      countryName: countryNameForCode(u.last_country),
      timezone: u.location_timezone || "",
      updatedAt: u.location_updated_at || null,
    },
    device: {
      company: u.device_company || companyFromModel(u.device_name), model: u.device_name || "",
      os: u.os || "", osVersion: u.os_version || "",
      language: u.language || "",
    },
    approvedAt: u.approved_at || null,
    blockedAt: u.blocked_at || null,
    statusBeforeBlock: u.status_before_block || null,
    // Presence (presence.js): publicUser is only returned to the
    // member themself or to an admin, so the full shape (including
    // the visibility choice) is correct here. Admin copy actions are
    // built from this response, so copy data carries presence too.
    // Other members get the filtered shape (profile.js / chat.js).
    presence: presenceOut(u, "admin"),
    lastSeenAt: u.last_seen_at || null,
  };
}

export async function getUserById(env, id) {
  return first(env, "SELECT * FROM users WHERE id = ?", id);
}

// ---------- Sessions (only the SHA-256 of the token is stored) ----------

export async function createSession(env, userId, role, request, days = SESSION_DAYS) {
  const token = randomToken(32);
  const now = new Date();
  await run(
    env,
    `INSERT INTO sessions (id, user_id, role, token_hash, created_at, expires_at, user_agent)
     VALUES (?, ?, ?, ?, ?, ?, ?)`,
    crypto.randomUUID(),
    userId,
    role,
    await sha256Hex(token),
    now.toISOString(),
    new Date(now.getTime() + days * 86_400_000).toISOString(),
    (request?.headers.get("user-agent") || "").slice(0, 300),
  );
  return token;
}

export async function getSession(env, token) {
  if (!token) return null;
  const session = await first(
    env, "SELECT * FROM sessions WHERE token_hash = ?", await sha256Hex(token));
  if (!session) return null;
  if (session.expires_at <= nowIso()) {
    await run(env, "DELETE FROM sessions WHERE id = ?", session.id);
    return null;
  }
  return session;
}

export async function deleteSession(env, token) {
  if (token) await run(env, "DELETE FROM sessions WHERE token_hash = ?", await sha256Hex(token));
}

export async function deleteUserSessions(env, userId) {
  await run(env, "DELETE FROM sessions WHERE user_id = ?", userId);
}

// ---------- Rate limiting + security events ----------

/**
 * Fixed-window limiter backed by D1. Throws 429 when exceeded.
 * This is a basic abuse brake, not a substitute for Cloudflare rate-limit rules.
 */
export async function rateLimit(env, key, limit, windowSeconds) {
  const now = Math.floor(Date.now() / 1000);
  const windowStart = now - (now % windowSeconds);
  const row = await first(
    env,
    `INSERT INTO rate_limits (key, window_start, count) VALUES (?, ?, 1)
     ON CONFLICT(key, window_start) DO UPDATE SET count = count + 1
     RETURNING count`,
    key, windowStart,
  );
  // Cleanup only on the first hit in a window, not every message.
  if (row?.count === 1) {
    await run(env, "DELETE FROM rate_limits WHERE key = ? AND window_start < ?",
      key, windowStart - windowSeconds);
  }
  if (row && row.count > limit) {
    throw new ApiError(429, "rate_limited", "Too many attempts. Please wait and try again.", {
      retryAfterSeconds: windowStart + windowSeconds - now,
    });
  }
}

export async function logSecurityEvent(env, type, detail = "", ip = "", userId = null) {
  try {
    await run(
      env,
      `INSERT INTO security_events (id, type, user_id, ip, detail, created_at)
       VALUES (?, ?, ?, ?, ?, ?)`,
      crypto.randomUUID(), type, userId, String(ip).slice(0, 64),
      String(detail).slice(0, 500), nowIso(),
    );
  } catch {
    // Logging must never break the request it describes.
  }
}

// ---------- Community submissions (WhatsApp groups / YouTube channels) ----------
// Approved users submit a group/channel link; an admin with the
// communityModeration right approves it before it shows publicly.
// Each section has a mode setting: off (visible, "coming soon",
// submissions closed; the default), on (open), hidden (section and
// list not shown). Table created additively, same pattern as chat /
// name-change tables, so the live database needs no manual migration.

export const COMMUNITY_TYPES = ["whatsapp_group", "youtube_channel",
  "whatsapp_channel"];
export const COMMUNITY_MODES = ["off", "on", "hidden"];
export const COMMUNITY_MODE_KEYS = {
  whatsapp_group: "community_whatsapp_mode",
  youtube_channel: "community_youtube_mode",
  whatsapp_channel: "community_whatsapp_channel_mode",
};

/** "whatsapp" / "youtube" / full type -> full type, else "". */
export function normalizeCommunityType(value) {
  const t = String(value ?? "").trim().toLowerCase();
  if (["whatsapp_group", "whatsapp", "whatsapp-group", "group"].includes(t)) {
    return "whatsapp_group";
  }
  if (["whatsapp_channel", "whatsapp-channel", "wa_channel",
      "wa-channel"].includes(t)) {
    return "whatsapp_channel";
  }
  if (["youtube_channel", "youtube", "youtube-channel", "channel"].includes(t)) {
    return "youtube_channel";
  }
  return "";
}

export function normalizeCommunityMode(value) {
  const m = String(value ?? "").trim().toLowerCase();
  return COMMUNITY_MODES.includes(m) ? m : "off";
}

/** { whatsapp_group, youtube_channel, whatsapp_channel: mode },
 *  default "off" (a new section starts Coming soon). */
export async function getCommunityModes(env) {
  const map = await getSettingsMap(env,
    COMMUNITY_TYPES.map((type) => COMMUNITY_MODE_KEYS[type]));
  const modes = {};
  for (const type of COMMUNITY_TYPES) {
    modes[type] = normalizeCommunityMode(
      map[COMMUNITY_MODE_KEYS[type]] ?? "off");
  }
  return modes;
}

// ---------- Feature control (on / off coming soon / hidden) ----------
// One state per tool and per app feature, set in BCW Admin under
// Announcements and settings, Feature control. "on" is normal, "off"
// stays visible with a Coming soon label, "hidden" is removed from
// lists, counts and search. Defaults: everything on, except the two
// community sections which start off (coming soon). The community
// keys mirror the older community mode settings so submission checks
// in community.js keep working unchanged.
export const FEATURE_STATES = ["on", "off", "hidden"];
export const FEATURE_KEYS = [
  "tool:document-reader", "tool:notepad", "tool:file-manager",
  "tool:calculator", "tool:jumbo-media-editor",
  // Legacy editor keys: older clients only; new Admin shows
  // the single Jumbo control above and mirrors it to these.
  "tool:audio-editor", "tool:video-editor",
  // Legacy Voice Recorder key: older clients only; recording
  // now lives in Jumbo and new Admin does not show it.
  "tool:voice-recorder", "tool:permission-centre", "tool:reader",
  "tool:tasbih-counter", "tool:unit-currency-converter",
  "tool:zakat-percent-calculator", "tool:age-calculator",
  "tool:password-generator", "tool:stopwatch", "tool:cash-reader",
  "public-chat", "public-chat-voice", "chat-attachments", "message-admin-team", "community-whatsapp-groups",
  // Separate file/poll controls per place (owner order
  // 2026-12-22): files in Public chat, files in the Live Voice
  // Room, files in Message Admin team (members and Admin team
  // both governed), and polls in Public chat each have their
  // own On / Off-coming soon / Hidden state and tester toggle.
  // "chat-attachments" above is the legacy combined key: it is
  // kept only so older app builds still read a sensible state
  // and an older Admin build toggling it sets all four.
  "chat-files-public", "chat-files-voiceroom",
  "chat-voice-voiceroom",
  "chat-files-adminteam", "public-chat-polls",
  // Personal 1-to-1 messages (owner order 2026-12-24): new
  // feature, Off / Coming soon for ordinary members, open for
  // Owner/Admin-tagged members and (For testers default On)
  // owner-made testers. Sending files there has its own
  // control like every other chat place.
  "personal-messages", "chat-files-personal",
  // Voice notes there have their own control too (owner
  // order 2026-12-24): ordinary members start text-only.
  "chat-voice-personal",
  // Friend requests / My friends (owner order 2026-12-24
  // night): its OWN fourth control, separate from Personal
  // messages, and ON for ordinary members from the start so
  // people can make friends while Personal messages stays
  // Off / Coming soon. Deliberately NOT in the new bundle
  // below, whose keys default Off.
  "friend-requests",
  // Manual account approval (owner order 2026-12-25): On
  // (the default, today's behaviour) means a Gmail-verified
  // new account waits until the Owner, or an admin holding
  // the Approve users right, approves it. Off approves a new
  // account by itself immediately after Gmail verification;
  // accounts already waiting stay waiting (no bulk approval).
  // Only an explicit Off auto-approves: Hidden, a damaged
  // value, the For-testers toggle and Admin-tagged/tester
  // status never do (manualAccountApprovalOn below reads the
  // saved state only). Only the Owner can change this key
  // (enforced in admin.js), never a delegated admin.
  "manual-account-approval",
  // Owner exception + Find a member (owner order 2026-12-25):
  // texting the Owner personally is open to every approved
  // member by default (no feature key: it is the settled
  // exception, enforced in personal.js), while voice notes to
  // the Owner, files to the Owner and Find a member each have
  // their own control, default Off for ordinary members. The
  // Owner always keeps Find a member and his own sending
  // facilities; these three are deliberately NOT in the new
  // bundle below, so the For-testers toggle does not open
  // them early either (personal.js checks the state itself).
  "personal-find-member", "personal-voice-owner",
  "personal-attach-owner",
  // BCW Live Studio (owner order 2026-12-25): new section,
  // HIDDEN for ordinary members (not Coming soon) until the
  // Owner turns it On; Owner/Admin-tagged members can see
  // and test it, For-testers defaults Off. Deliberately NOT
  // in the new bundle below (whose tester default is On).
  // Streaming runs on the phone, so this delivered state is
  // the server enforcement point; there is no stream action
  // on the server to gate (battery: no server polling).
  "live-studio",
  // Live Studio guests (owner order 2026-12-25): its OWN
  // control, separate from Live Studio itself, so guests can
  // stay closed while the studio opens (or the other way
  // round). HIDDEN for ordinary members by default,
  // Owner/Admin-tagged members test first, For-testers
  // default Off (deliberately NOT in the new bundle below).
  // Unlike the studio itself, guest sessions DO have server
  // actions (livestudio.js signalling/permissions/state), and
  // every one of them enforces this key on the server: while
  // it is Hidden/Off, only Owner/Admin-tagged members (and
  // testers when the owner turns For testers On) can host or
  // join a guest session.
  "live-studio-guests",
  "community-youtube-channels", "community-whatsapp-channels",
  "join-section", "latest-videos",
  // No separate "name-change" feature (owner order
  // 2026-12-24): the name is one field of the bundled
  // profile approval, like Gmail and WhatsApp.
  "better-document-reading",
  // Live Voice Room (voiceroom.js): starts OFF (coming soon) until
  // the owner finishes the voice server setup and turns it on.
  "live-voice-room",
  // Create voice room (owner 2026-12-29): its OWN control for
  // public room creation, separate from entering Live Voice
  // Rooms. New-bundle rule: Off / Coming soon ordinary,
  // Owner/Admin testing, For testers default On; the owner
  // turns it On when making the update public.
  "voice-room-create",
  // Live Blind Cricket Matches: starts OFF (coming soon);
  // Admin-tagged admins test in public app, owner turns On later.
  "live-blind-cricket",
  // Online members list (owner order 2026-12-22): tapping the
  // Home online count opens who is online. Starts OFF (coming
  // soon) for ordinary members; Owner/Admin-tagged open it.
  "online-members-list",
  // New 2026-12-22 bundle (owner rule: every new feature starts
  // Off / Coming soon for ordinary members, open for Owner +
  // Admin-tagged members, with its own For-testers toggle whose
  // default is On so staged testers test the bundle first).
  // Existing tools (File Manager, Notepad, ...) keep their On
  // defaults; only these new keys start Off. These facilities
  // run on the phone, so the settings delivered from here are
  // the enforcement point; there is no server action to gate.
  "tool:media-player", "tool:package-installer",
  "share-open-with",
  // BCW Phone + Help Centre (owner order 2026-12-23): new
  // bundle, Off / Coming soon ordinary, tester default On.
  "tool:bcw-phone", "tool:help-centre",
  // New tools (owner notes 2026-12-27/28): BCW Map, BCW Screen
  // Recorder and BCW App Manager. New-bundle rule: Off / Coming
  // soon for ordinary members, open for Owner/Admin-tagged
  // testing, For testers default On (see NEW_BUNDLE below).
  "tool:bcw-map", "tool:screen-recorder", "tool:app-manager",
];
export const NEW_BUNDLE_FEATURE_KEYS = [
  "tool:media-player", "tool:package-installer",
  "share-open-with", "tool:bcw-phone", "tool:help-centre",
  "tool:bcw-map", "tool:screen-recorder", "tool:app-manager",
  "voice-room-create",
  "personal-messages", "chat-files-personal",
  "chat-voice-personal",
  // WhatsApp Channels list (owner order 2026-12-24): new
  // section, Off / Coming soon ordinary, tester default On.
  "community-whatsapp-channels",
];
export const SPLIT_FEATURE_KEYS = [
  "chat-files-public", "chat-files-voiceroom",
  "chat-files-adminteam", "public-chat-polls",
  "chat-files-personal",
];
export const LEGACY_SPLIT_FEATURE_KEY = "chat-attachments";
export const JUMBO_MEDIA_EDITOR_KEY = "tool:jumbo-media-editor";
export const LEGACY_EDITOR_KEYS = [
  "tool:audio-editor", "tool:video-editor"];
export function restrictiveEditorState(audio, video) {
  const a = normalizeFeatureState(audio, "on");
  const v = normalizeFeatureState(video, "on");
  if (a === "hidden" || v === "hidden") return "hidden";
  if (a === "off" || v === "off") return "off";
  return "on";
}

export const FEATURE_DEFAULTS = Object.fromEntries(
  FEATURE_KEYS.map((k) => [k,
    (k === "live-studio" || k === "live-studio-guests")
      ? "hidden" : (
    k.startsWith("community-") || k === "live-voice-room" || k === "live-blind-cricket" || k === "tool:cash-reader" || k === "public-chat-voice" || k === "chat-attachments" || k === "online-members-list"
      || k === "chat-voice-voiceroom"
      || k === "personal-find-member" || k === "personal-voice-owner" || k === "personal-attach-owner"
      || SPLIT_FEATURE_KEYS.includes(k)
      || NEW_BUNDLE_FEATURE_KEYS.includes(k)
      ? "off" : "on")]));

export function normalizeFeatureState(value, fallback = "on") {
  const v = String(value ?? "").trim().toLowerCase();
  return FEATURE_STATES.includes(v) ? v : fallback;
}

/** Full { key: state } map with defaults and community modes merged. */
export async function getFeatureStates(env) {
  const [saved, modes] = await Promise.all([
    getJsonSetting(env, "feature_states", {}),
    getCommunityModes(env),
  ]);
  const states = { ...FEATURE_DEFAULTS };
  if (saved && typeof saved === "object" && !Array.isArray(saved)) {
    for (const key of FEATURE_KEYS) {
      if (saved[key] !== undefined) {
        states[key] = normalizeFeatureState(saved[key], states[key]);
      }
    }
  }
  // Split file/poll controls inherit the old combined state
  // until the owner sets each one separately, so nothing opens
  // or closes by itself when this update lands. The legacy key
  // then mirrors Public-chat files for older app builds.
  if (saved && typeof saved === "object" && !Array.isArray(saved)) {
    for (const key of SPLIT_FEATURE_KEYS) {
      if (key === "chat-files-personal") continue;
      if (saved[key] === undefined
          && saved[LEGACY_SPLIT_FEATURE_KEY] !== undefined) {
        states[key] = normalizeFeatureState(
          saved[LEGACY_SPLIT_FEATURE_KEY], states[key]);
      }
    }
    if (SPLIT_FEATURE_KEYS.some((k) => saved[k] !== undefined)) {
      states[LEGACY_SPLIT_FEATURE_KEY] = states["chat-files-public"];
    }
  }
  // Jumbo migration: new key authoritative. Until saved, use
  // safest restrictive combination of old Audio/Video states;
  // then mirror it to legacy keys for older clients.
  if (!saved || saved[JUMBO_MEDIA_EDITOR_KEY] === undefined) {
    states[JUMBO_MEDIA_EDITOR_KEY] = restrictiveEditorState(
      states[LEGACY_EDITOR_KEYS[0]], states[LEGACY_EDITOR_KEYS[1]]);
  }
  states[LEGACY_EDITOR_KEYS[0]] = states[JUMBO_MEDIA_EDITOR_KEY];
  states[LEGACY_EDITOR_KEYS[1]] = states[JUMBO_MEDIA_EDITOR_KEY];
  // Community modes are the older setting; they win unless a feature
  // state was explicitly saved for those keys.
  if (!saved || saved["community-whatsapp-groups"] === undefined) {
    states["community-whatsapp-groups"] = modes.whatsapp_group;
  }
  if (!saved || saved["community-youtube-channels"] === undefined) {
    states["community-youtube-channels"] = modes.youtube_channel;
  }
  if (!saved || saved["community-whatsapp-channels"] === undefined) {
    states["community-whatsapp-channels"] = modes.whatsapp_channel;
  }
  return states;
}

/** Feature states for one client. Cash Reader in public builds
 *  before 2.9.1 cannot read notes properly, so those builds are
 *  always told it is Off (coming soon) even if the owner turned
 *  it On for testers on the new build; ordinary members on the
 *  old public version must never open the broken reader. */
export async function getFeatureStatesForClient(env, request) {
  const states = await getFeatureStates(env);
  const client = String(request?.headers?.get("x-bcw-client") || "");
  const m = client.match(/^public\/(\d+)\.(\d+)\.(\d+)$/);
  const okVersion = m && (Number(m[1]) > 2
    || (Number(m[1]) === 2 && Number(m[2]) > 9)
    || (Number(m[1]) === 2 && Number(m[2]) === 9
      && Number(m[3]) >= 1));
  if (!okVersion && !client.startsWith("admin/")) {
    states["tool:cash-reader"] = "off";
  }
  return states;
}

/** Per-feature tester access (owner 2026-12-21): separate from
 *  the On / Off-coming soon / Hidden state for everyone. When a
 *  feature is Off or Hidden for ordinary members, this decides
 *  whether owner-made update testers may still open it to test.
 *  Default: Cash Reader, the online members list and the new
 *  2026-12-22 bundle features are On for testers (staged
 *  testers test the new bundle first while ordinary members
 *  see Coming soon); every other feature is Off for testers
 *  until the owner turns it On in Admin Feature control. The
 *  owner's saved For-testers choice always wins, per feature.
 *  Owner/Admin-tag access is unchanged. */
export const FEATURE_TESTER_DEFAULTS = Object.fromEntries(
  FEATURE_KEYS.map((k) => [k, k === "tool:cash-reader"
    || k === "online-members-list"
    || k === "friend-requests"
    || NEW_BUNDLE_FEATURE_KEYS.includes(k)]));
export async function getFeatureTesterAccess(env) {
  const saved = await getJsonSetting(env, "feature_tester_access", {});
  const out = { ...FEATURE_TESTER_DEFAULTS };
  if (saved && typeof saved === "object" && !Array.isArray(saved)) {
    for (const key of FEATURE_KEYS) {
      if (saved[key] !== undefined) out[key] = saved[key] === true;
    }
    // Split controls inherit the old combined tester toggle
    // until set separately; legacy mirrors Public-chat files.
    for (const key of SPLIT_FEATURE_KEYS) {
      if (key === "chat-files-personal") continue;
      if (saved[key] === undefined
          && saved[LEGACY_SPLIT_FEATURE_KEY] !== undefined) {
        out[key] = saved[LEGACY_SPLIT_FEATURE_KEY] === true;
      }
    }
    if (SPLIT_FEATURE_KEYS.some((k) => saved[k] !== undefined)) {
      out[LEGACY_SPLIT_FEATURE_KEY] = out["chat-files-public"];
    }
    if (saved[JUMBO_MEDIA_EDITOR_KEY] === undefined) {
      out[JUMBO_MEDIA_EDITOR_KEY] =
        out[LEGACY_EDITOR_KEYS[0]] && out[LEGACY_EDITOR_KEYS[1]];
    }
  } else {
    out[JUMBO_MEDIA_EDITOR_KEY] =
      out[LEGACY_EDITOR_KEYS[0]] && out[LEGACY_EDITOR_KEYS[1]];
  }
  out[LEGACY_EDITOR_KEYS[0]] = out[JUMBO_MEDIA_EDITOR_KEY];
  out[LEGACY_EDITOR_KEYS[1]] = out[JUMBO_MEDIA_EDITOR_KEY];
  return out;
}
export async function setFeatureTesterAccess(env, partial) {
  const saved = await getJsonSetting(env, "feature_tester_access", {});
  const next = (saved && typeof saved === "object"
    && !Array.isArray(saved)) ? { ...saved } : {};
  for (const key of Object.keys(next)) {
    if (!FEATURE_KEYS.includes(key)) delete next[key];
  }
  for (const [key, value] of Object.entries(partial || {})) {
    if (FEATURE_KEYS.includes(key)) next[key] = value === true;
  }
  // An older Admin build toggling the combined key sets all
  // four split controls together, as it did before the split.
  if (partial && partial[LEGACY_SPLIT_FEATURE_KEY] !== undefined
      && !SPLIT_FEATURE_KEYS.some((k) => partial[k] !== undefined)) {
    for (const key of SPLIT_FEATURE_KEYS) {
      next[key] = partial[LEGACY_SPLIT_FEATURE_KEY] === true;
    }
  }
  if (partial && partial[JUMBO_MEDIA_EDITOR_KEY] !== undefined) {
    next[LEGACY_EDITOR_KEYS[0]] = next[JUMBO_MEDIA_EDITOR_KEY];
    next[LEGACY_EDITOR_KEYS[1]] = next[JUMBO_MEDIA_EDITOR_KEY];
  } else if (partial && LEGACY_EDITOR_KEYS.some(
      (k) => partial[k] !== undefined)) {
    const current = await getFeatureTesterAccess(env);
    const a = partial[LEGACY_EDITOR_KEYS[0]] !== undefined
      ? partial[LEGACY_EDITOR_KEYS[0]] === true
      : current[LEGACY_EDITOR_KEYS[0]];
    const v = partial[LEGACY_EDITOR_KEYS[1]] !== undefined
      ? partial[LEGACY_EDITOR_KEYS[1]] === true
      : current[LEGACY_EDITOR_KEYS[1]];
    next[JUMBO_MEDIA_EDITOR_KEY] = a && v;
    next[LEGACY_EDITOR_KEYS[0]] = next[JUMBO_MEDIA_EDITOR_KEY];
    next[LEGACY_EDITOR_KEYS[1]] = next[JUMBO_MEDIA_EDITOR_KEY];
  }
  await setSetting(env, "feature_tester_access", JSON.stringify(next));
  return getFeatureTesterAccess(env);
}

/** Save a partial { key: state } map; returns the full merged map. */
export async function setFeatureStates(env, partial) {
  const saved = await getJsonSetting(env, "feature_states", {});
  const next = (saved && typeof saved === "object" && !Array.isArray(saved))
    ? { ...saved } : {};
  // Drop keys for removed features (e.g. tool:text-tools): reads
  // already ignore unknown keys, this cleans the stored map too.
  for (const key of Object.keys(next)) {
    if (!FEATURE_KEYS.includes(key)) delete next[key];
  }
  for (const [key, value] of Object.entries(partial || {})) {
    if (!FEATURE_KEYS.includes(key)) continue;
    next[key] = normalizeFeatureState(value, FEATURE_DEFAULTS[key]);
  }
  if (partial && partial[LEGACY_SPLIT_FEATURE_KEY] !== undefined
      && !SPLIT_FEATURE_KEYS.some((k) => partial[k] !== undefined)) {
    for (const key of SPLIT_FEATURE_KEYS) {
      next[key] = normalizeFeatureState(
        partial[LEGACY_SPLIT_FEATURE_KEY], FEATURE_DEFAULTS[key]);
    }
  }
  if (partial && partial[JUMBO_MEDIA_EDITOR_KEY] !== undefined) {
    next[LEGACY_EDITOR_KEYS[0]] = next[JUMBO_MEDIA_EDITOR_KEY];
    next[LEGACY_EDITOR_KEYS[1]] = next[JUMBO_MEDIA_EDITOR_KEY];
  } else if (partial && LEGACY_EDITOR_KEYS.some(
      (k) => partial[k] !== undefined)) {
    const current = await getFeatureStates(env);
    const a = partial[LEGACY_EDITOR_KEYS[0]] !== undefined
      ? next[LEGACY_EDITOR_KEYS[0]] : current[LEGACY_EDITOR_KEYS[0]];
    const v = partial[LEGACY_EDITOR_KEYS[1]] !== undefined
      ? next[LEGACY_EDITOR_KEYS[1]] : current[LEGACY_EDITOR_KEYS[1]];
    next[JUMBO_MEDIA_EDITOR_KEY] = restrictiveEditorState(a, v);
    next[LEGACY_EDITOR_KEYS[0]] = next[JUMBO_MEDIA_EDITOR_KEY];
    next[LEGACY_EDITOR_KEYS[1]] = next[JUMBO_MEDIA_EDITOR_KEY];
  }
  await setSetting(env, "feature_states", JSON.stringify(next));
  // Keep the older community mode settings in step.
  if (next["community-whatsapp-groups"] !== undefined) {
    await setSetting(env, COMMUNITY_MODE_KEYS.whatsapp_group,
      next["community-whatsapp-groups"]);
  }
  if (next["community-youtube-channels"] !== undefined) {
    await setSetting(env, COMMUNITY_MODE_KEYS.youtube_channel,
      next["community-youtube-channels"]);
  }
  if (next["community-whatsapp-channels"] !== undefined) {
    await setSetting(env, COMMUNITY_MODE_KEYS.whatsapp_channel,
      next["community-whatsapp-channels"]);
  }
  return getFeatureStates(env);
}

/** Owner/Admin-tagged member? Owner is never excluded;
 *  team admins need their tag on. (owner rule 2026-12-18: tagged members
 *  may open/use Off/Hidden tools and features in the public app
 *  for testing before they open for everyone; ordinary members
 *  get Coming soon / nothing. Voice room closed-state mic rule
 *  is separate, in voiceroom.js.) */
export async function isAdminTaggedUser(env, userId) {
  return Boolean(await adminTaggedRole(env, userId));
}

/** Actual role of a tagged member: "owner", "admin", or null. */
export async function adminTaggedRole(env, userId) {
  if (!userId) return null;
  try {
    const row = await first(env,
      `SELECT a.role AS role FROM admins a
        JOIN users u ON u.id = a.linked_user_id
        WHERE a.linked_user_id = ? AND a.status = 'active'
          AND (a.role = 'owner' OR a.show_admin_tag = 1)
          AND a.identity_confirmed_at IS NOT NULL
          AND u.email_verified_at IS NOT NULL`, userId);
    if (!row) return null;
    return row.role === "owner" ? "owner" : "admin";
  } catch { return null; }
}

/** Linked Owner/Admin role whether or not the tag is shown.
 *  Used where the whole Admin team may open a facility that is
 *  still Coming soon for ordinary members (online list). */
export async function linkedAdminRoleForUser(env, userId) {
  if (!userId) return null;
  try {
    const row = await first(env,
      `SELECT a.role AS role FROM admins a
        JOIN users u ON u.id = a.linked_user_id
        WHERE a.linked_user_id = ? AND a.status = 'active'
          AND a.identity_confirmed_at IS NOT NULL
          AND u.email_verified_at IS NOT NULL`, userId);
    if (!row) return null;
    return row.role === "owner" ? "owner" : "admin";
  } catch { return null; }
}

/** Public-app user id of the linked Owner account, or null.
 *  Owner rights belong to this linked account (not to the
 *  Gmail text): a verified Gmail change keeps the same user
 *  id, so the rights follow. Tag visibility does not matter;
 *  the Owner is never excluded. */
export async function ownerUserId(env) {
  try {
    const row = await first(env,
      `SELECT a.linked_user_id AS user_id FROM admins a
        JOIN users u ON u.id = a.linked_user_id
        WHERE a.role = 'owner' AND a.status = 'active'
          AND a.identity_confirmed_at IS NOT NULL
          AND u.email_verified_at IS NOT NULL
          AND u.status = 'approved'
        ORDER BY a.created_at ASC LIMIT 1`);
    return row?.user_id || null;
  } catch { return null; }
}

/** Saved state of one feature only ("on"/"off"/"hidden"),
 *  with NO tagged/tester allowance. Used where the owner
 *  order is literal (Find a member, voice/file to Owner):
 *  while the control is Off, only the Owner passes, never
 *  the Admin team or testers by themselves. */
export async function featureStateOnly(env, key) {
  const saved = await getJsonSetting(env, "feature_states", {});
  return saved && saved[key] !== undefined
    ? normalizeFeatureState(saved[key], FEATURE_DEFAULTS[key])
    : FEATURE_DEFAULTS[key];
}

export const MANUAL_ACCOUNT_APPROVAL_KEY =
  "manual-account-approval";

/** Manual account approval On (the default)? Only an
 *  explicitly saved Off turns it off, so Hidden or a damaged
 *  setting can never auto-approve accounts. No tagged/tester
 *  allowance: this is an account gate, not a member feature. */
export async function manualAccountApprovalOn(env) {
  return (await featureStateOnly(
    env, MANUAL_ACCOUNT_APPROVAL_KEY)) !== "off";
}

/** Owner-made tester + this feature's For-testers toggle On. */
export async function testerFeatureAllowed(env, key, userId) {
  if (!userId) return false;
  try {
    const ids = await getJsonSetting(env, "update_testers", []);
    if (!Array.isArray(ids)
        || !ids.map(String).includes(String(userId))) return false;
    const access = await getFeatureTesterAccess(env);
    return access[key] === true;
  } catch { return false; }
}

// ---------- Member Permissions (Admin-only, per member) ----------
// Owner order 2026-12-27: inside each member's profile in BCW
// Admin, one facility can be turned on for that one person
// without making them a Tester, or turned off for that person
// (e.g. excessive traffic). Model per facility: "default"
// follows global Feature Control, "always-on" overrides a
// global Off/Hidden, "always-off" overrides a global On (and
// Admin-tag/tester testing access), and it can always be
// returned to Default. Stored server-side only in the
// member_feature_overrides setting { userId: { key: value } };
// nothing about it is ever sent to other members (the member
// themself only receives their own effective feature states).
// The linked Owner is never excluded: overrides are refused
// for the Owner account and the gate below passes the Owner
// before looking at any override. Manual account approval is
// an account rule, not a member facility, and legacy keys are
// not offered; everything else in Feature Control is.
export const MEMBER_PERMISSION_VALUES =
  ["default", "always-on", "always-off"];
const MEMBER_PERMISSION_EXCLUDED = new Set([
  "manual-account-approval", "chat-attachments",
  "tool:audio-editor", "tool:video-editor",
  "tool:voice-recorder",
]);
export const MEMBER_PERMISSION_KEYS = FEATURE_KEYS.filter(
  (k) => !MEMBER_PERMISSION_EXCLUDED.has(k));

function cleanOverridesMap(saved) {
  const out = {};
  if (!saved || typeof saved !== "object"
      || Array.isArray(saved)) return out;
  for (const [userId, per] of Object.entries(saved)) {
    if (!per || typeof per !== "object" || Array.isArray(per)) {
      continue;
    }
    const clean = {};
    for (const [key, value] of Object.entries(per)) {
      if (MEMBER_PERMISSION_KEYS.includes(key)
          && (value === "always-on" || value === "always-off")) {
        clean[key] = value;
      }
    }
    if (Object.keys(clean).length) out[String(userId)] = clean;
  }
  return out;
}

/** One member's overrides { key: always-on|always-off }. */
export async function getMemberFeatureOverrides(env, userId) {
  if (!userId) return {};
  const saved = await getJsonSetting(
    env, "member_feature_overrides", {});
  return { ...(cleanOverridesMap(saved)[String(userId)] || {}) };
}

/** Every member's overrides (Admin/poll-audience use only). */
export async function getAllMemberFeatureOverrides(env) {
  return cleanOverridesMap(await getJsonSetting(
    env, "member_feature_overrides", {}));
}

/**
 * Set one member's override, or reset all of theirs.
 * value "default" removes that facility's override.
 * Throws for an unknown facility/value; the caller (Admin
 * endpoint) refuses the Owner account before calling this.
 */
export async function setMemberFeatureOverride(env, userId,
    key, value) {
  if (!MEMBER_PERMISSION_KEYS.includes(key)
      || !MEMBER_PERMISSION_VALUES.includes(value)) {
    throw new ApiError(400, "member_permission_invalid",
      "Choose Default, Always On or Always Off for a known "
      + "tool or feature.");
  }
  const all = cleanOverridesMap(await getJsonSetting(
    env, "member_feature_overrides", {}));
  const per = { ...(all[String(userId)] || {}) };
  if (value === "default") delete per[key];
  else per[key] = value;
  if (Object.keys(per).length) all[String(userId)] = per;
  else delete all[String(userId)];
  await setSetting(env, "member_feature_overrides",
    JSON.stringify(all));
  return { ...per };
}

export async function resetMemberFeatureOverrides(env, userId) {
  const all = cleanOverridesMap(await getJsonSetting(
    env, "member_feature_overrides", {}));
  delete all[String(userId)];
  await setSetting(env, "member_feature_overrides",
    JSON.stringify(all));
  return {};
}

/** "always-on" | "always-off" | null for one member+facility. */
export async function memberFeatureOverride(env, key, userId) {
  if (!userId || !MEMBER_PERMISSION_KEYS.includes(key)) {
    return null;
  }
  const per = await getMemberFeatureOverrides(env, userId);
  return per[key] || null;
}

/**
 * Effective feature states for ONE signed-in member: global
 * states with only their own overrides applied (always-on ->
 * "on"; always-off -> "off", keeping a global "hidden"
 * hidden). Other members and anonymous callers keep the
 * global map, so an override leaves no public trace.
 */
export async function applyMemberFeatureOverrides(env, states,
    userId) {
  if (!userId) return states;
  if ((await adminTaggedRole(env, userId)) === "owner") {
    return states; // Owner: client never excludes; keep global
  }
  const per = await getMemberFeatureOverrides(env, userId);
  const out = { ...states };
  for (const [key, value] of Object.entries(per)) {
    if (value === "always-on") out[key] = "on";
    else if (value === "always-off" && out[key] !== "hidden") {
      out[key] = "off";
    }
  }
  // Jumbo mirrors to the legacy editor keys for older builds.
  if (per[JUMBO_MEDIA_EDITOR_KEY]) {
    out[LEGACY_EDITOR_KEYS[0]] = out[JUMBO_MEDIA_EDITOR_KEY];
    out[LEGACY_EDITOR_KEYS[1]] = out[JUMBO_MEDIA_EDITOR_KEY];
  }
  return out;
}

/** May this member use a feature now (On, tagged, or tester)? */
export async function featureAllowedForUser(env, key, userId) {
  // Owner is never excluded, override or no override.
  if ((await adminTaggedRole(env, userId)) === "owner") {
    return true;
  }
  const override = await memberFeatureOverride(env, key, userId);
  if (override === "always-on") return true;
  if (override === "always-off") return false;
  const states = await getFeatureStates(env);
  if (states[key] === "on") return true;
  if (await isAdminTaggedUser(env, userId)) return true;
  return testerFeatureAllowed(env, key, userId);
}

/**
 * Strict facilities (Find a member, voice/files to Owner):
 * global state On, this member's Always On, or the Owner.
 * Admin-tag/tester access alone never opens them, exactly as
 * before; Always Off closes them for that member.
 */
export async function featureAllowedStrictForUser(env, key,
    userId) {
  if ((await adminTaggedRole(env, userId)) === "owner") {
    return true;
  }
  const override = await memberFeatureOverride(env, key, userId);
  if (override === "always-on") return true;
  if (override === "always-off") return false;
  return (await featureStateOnly(env, key)) === "on";
}

/** Throw a plain coming-soon error when a feature is not on.
 *  Admin-tagged members pass (testing access, see above). */
export async function assertFeatureOn(env, key, label, userId = null) {
  // Owner never excluded; a member override decides before
  // the global state (Always On opens, Always Off closes
  // even for Admin-tagged/tester testing access).
  if (userId) {
    if ((await adminTaggedRole(env, userId)) === "owner") return;
    const override = await memberFeatureOverride(env, key, userId);
    if (override === "always-on") return;
    if (override !== "always-off") {
      // Fast path for chat: one settings read, no
      // community-mode reads.
      const saved = await getJsonSetting(env, "feature_states", {});
      const state = saved && saved[key] !== undefined
        ? normalizeFeatureState(saved[key], FEATURE_DEFAULTS[key])
        : FEATURE_DEFAULTS[key];
      if (state === "on"
          || (await isAdminTaggedUser(env, userId))
          || (await testerFeatureAllowed(env, key, userId))) {
        return;
      }
    }
  } else {
    const saved = await getJsonSetting(env, "feature_states", {});
    const state = saved && saved[key] !== undefined
      ? normalizeFeatureState(saved[key], FEATURE_DEFAULTS[key])
      : FEATURE_DEFAULTS[key];
    if (state === "on") return;
  }
  {
    throw new ApiError(403, "feature_coming_soon",
      `${label} is coming soon. It is not open yet. `
      + "یہ سہولت جلد آ رہی ہے، ابھی کھلی نہیں ہے۔");
  }
}

const COMMUNITY_COLUMNS = {
  id: "TEXT PRIMARY KEY",
  type: "TEXT NOT NULL CHECK (type IN ('whatsapp_group', 'youtube_channel'))",
  submitted_name: "TEXT NOT NULL DEFAULT ''",
  verified_name: "TEXT NOT NULL DEFAULT ''",
  link: "TEXT NOT NULL",
  description: "TEXT NOT NULL DEFAULT ''",
  approx_members: "INTEGER",
  members_as_of: "TEXT",
  status: "TEXT NOT NULL DEFAULT 'pending' "
    + "CHECK (status IN ('pending', 'approved', 'rejected', 'removed'))",
  user_id: "TEXT NOT NULL",
  created_at: "TEXT NOT NULL",
  reviewed_by: "TEXT",
  reviewed_at: "TEXT",
  fail_count: "INTEGER NOT NULL DEFAULT 0",
  last_checked_at: "TEXT",
  last_check_ok: "INTEGER",
};

let communityTableReady = false;
export async function ensureCommunityTable(env) {
  if (communityTableReady) return;
  const colsSql = Object.entries(COMMUNITY_COLUMNS)
    .map(([name, def]) => `${name} ${def}`).join(",\n    ");
  await run(env, `CREATE TABLE IF NOT EXISTS community_submissions (\n    ${colsSql}\n  )`);
  // Additive: if an older/partial table already exists, add any
  // missing column (CHECK constraints cannot be added this way, which
  // is fine — the handlers validate values before writing).
  const cols = await all(env, "PRAGMA table_info(community_submissions)");
  for (const [name, def] of Object.entries(COMMUNITY_COLUMNS)) {
    if (name !== "id" && !cols.some((c) => c.name === name)) {
      try {
        await run(env,
          `ALTER TABLE community_submissions ADD COLUMN ${name} `
          + def.replace(/CHECK \([^)]*\)/, "").replace(/NOT NULL/g, "").trim());
      } catch (err) {
        if (!/duplicate column/i.test(String(err?.message || err))) throw err;
      }
    }
  }
  await run(env, "CREATE INDEX IF NOT EXISTS idx_community_status_type "
    + "ON community_submissions (status, type, created_at)");
  await run(env, "CREATE INDEX IF NOT EXISTS idx_community_user_status "
    + "ON community_submissions (user_id, status)");
  await run(env, "CREATE INDEX IF NOT EXISTS idx_community_link "
    + "ON community_submissions (link)");
  communityTableReady = true;
}
