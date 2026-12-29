// Push notifications (2026-12-19): FCM HTTP v1 sender + device
// token store + notification preferences + trigger helpers.
//
// Sender configuration is Worker secrets ONLY (never in code, D1
// or any response): FIREBASE_PROJECT_ID, FIREBASE_CLIENT_EMAIL,
// FIREBASE_PRIVATE_KEY (the service-account private key; literal
// "\n" escapes are accepted). Until all three are set, every send
// is a quiet no-op ({ configured: false }) and nothing breaks --
// the apps keep their periodic checks.
//
// Client configuration (public identifiers, the same values a
// google-services.json would carry; NOT secrets) is served by
// GET /api/push/config?app=public|admin from FIREBASE_PROJECT_ID,
// FIREBASE_API_KEY, FIREBASE_GCM_SENDER_ID and
// FIREBASE_PUBLIC_APP_ID / FIREBASE_ADMIN_APP_ID. The apps ship
// with Firebase Messaging dormant (manual init, auto-init off, no
// baked-in config): only a complete, enabled config answer makes
// a phone initialise Firebase and register. Until then nothing
// on the phone contacts Firebase at all.
//
// Devices register their Firebase Installation ID (FID, from
// FirebaseMessaging.register() -> onRegistered), carried in the
// existing `token` field and stored in push_tokens.token. Sends
// target it as the FCM v1 `fid` message field, never `token`.
//
// The status shape below is what lets a client stop periodic checks safely: only when FCM is
// configured AND this device's token is registered
// (periodicChecksCanStop). App-open and chat-open fetches always
// stay as the safety net (appOpenCheckRequired /
// chatOpenFetchRequired are always true).
//
// Messages are DATA-ONLY (no FCM notification block) with high
// Android priority, so the app itself builds WhatsApp-style grouped
// notifications: one group per conversation, each line
// "Name: message". Data payload (all strings, per FCM rules):
//   kind    public_chat | admin_thread | admin_reply |
//           message_report | voice_room_report | approval |
//           admin_alert | app_update
//   group   grouping key, e.g. "public-chat", "admin-team",
//           "admin-thread:<userId>", "admin-alerts", "app-update"
//   target  where a tap goes, e.g. "public-chat", "admin-thread",
//           "admin-chat:<userId>", "update", "profile", "home"
//   name    sender/display name ("Owner"/"Admin team" for admin
//           replies -- never a team admin's own name)
//   message the message text (truncated), or "Voice note"
//   title, body  ready-made notification title/body
//   messageId / senderId / createdAt when known
//
// Tokens: push_tokens, one row per device token, owner_type
// user|admin, app public|admin. Registering a token that belonged
// to another account reassigns it (a phone changing hands must not
// keep receiving the previous account's messages). Preferences:
// push_preferences per account+app, every kind default ON
// (public chat included, per owner). Tokens FCM reports as
// unregistered/invalid-for-this-project are deleted at send time.
//
// Sends are batched (PUSH_BATCH_SIZE in flight) and recipient
// queries are capped (PUSH_MAX_RECIPIENTS) so one public-chat
// message cannot explode into unbounded requests. Callers hand the
// send promise to schedulePush(ctx, promise): with a Worker ctx it
// runs in waitUntil after the response; without one (tests, direct
// handler calls) the caller awaits it, which keeps tests exact.
import {
  all, first, run, featureAllowedForUser,
} from "./db.js";
import { ApiError, cleanString, nowIso } from "./util.js";
import { ensurePresenceColumns } from "./presence.js";

export const PUSH_APPS = ["public", "admin"];
export const PUSH_PREFERENCE_KEYS = [
  "publicChat", "adminThread", "adminAlerts", "approvals", "updates",
  "polls", "pollCreated", "pollVote", "pollEnded", "personalMessages",
];
const PREF_COLUMNS = {
  publicChat: "public_chat",
  adminThread: "admin_thread",
  adminAlerts: "admin_alerts",
  approvals: "approvals",
  updates: "updates",
  polls: "polls",
  pollCreated: "poll_created",
  pollVote: "poll_vote",
  pollEnded: "poll_ended",
  personalMessages: "personal_messages",
};
export const PUSH_MAX_TOKENS_PER_ACCOUNT = 10;
export const PUSH_MAX_RECIPIENTS = 5000;
export const PUSH_BATCH_SIZE = 20;

// ---------- Tables (additive; live D1 needs no manual migration) ----------

let pushTablesReady = false;

export async function ensurePushTables(env) {
  if (pushTablesReady) return;
  await run(env, `CREATE TABLE IF NOT EXISTS push_tokens (
    id TEXT PRIMARY KEY,
    owner_type TEXT NOT NULL CHECK (owner_type IN ('user', 'admin')),
    owner_id TEXT NOT NULL,
    app TEXT NOT NULL CHECK (app IN ('public', 'admin')),
    token TEXT NOT NULL UNIQUE,
    platform TEXT NOT NULL DEFAULT 'android',
    device_id TEXT NOT NULL DEFAULT '',
    app_version TEXT NOT NULL DEFAULT '',
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    last_success_at TEXT
  )`);
  await run(env, "CREATE INDEX IF NOT EXISTS idx_push_tokens_owner "
    + "ON push_tokens (owner_type, owner_id, app)");
  await run(env, `CREATE TABLE IF NOT EXISTS push_preferences (
    owner_type TEXT NOT NULL CHECK (owner_type IN ('user', 'admin')),
    owner_id TEXT NOT NULL,
    app TEXT NOT NULL CHECK (app IN ('public', 'admin')),
    public_chat INTEGER NOT NULL DEFAULT 1,
    admin_thread INTEGER NOT NULL DEFAULT 1,
    admin_alerts INTEGER NOT NULL DEFAULT 1,
    approvals INTEGER NOT NULL DEFAULT 1,
    updates INTEGER NOT NULL DEFAULT 1,
    polls INTEGER NOT NULL DEFAULT 1,
    poll_created INTEGER NOT NULL DEFAULT 1,
    poll_vote INTEGER NOT NULL DEFAULT 1,
    poll_ended INTEGER NOT NULL DEFAULT 1,
    personal_messages INTEGER NOT NULL DEFAULT 1,
    updated_at TEXT NOT NULL,
    PRIMARY KEY (owner_type, owner_id, app)
  )`);
  // Additive: live tables made before poll notifications
  // (owner 2026-12-21) gain the polls preference column.
  try {
    await run(env, "ALTER TABLE push_preferences "
      + "ADD COLUMN polls INTEGER NOT NULL DEFAULT 1");
  } catch { /* column already there */ }
  // Per-event poll choices (owner 2026-12-21): created / vote /
  // ended each On/Off. A member who had the old single polls
  // choice Off keeps all three Off after the split.
  for (const col of ["poll_created", "poll_vote", "poll_ended"]) {
    try {
      await run(env, "ALTER TABLE push_preferences ADD COLUMN "
        + col + " INTEGER NOT NULL DEFAULT 1");
      await run(env, "UPDATE push_preferences SET " + col
        + " = polls");
    } catch { /* column already there */ }
  }
  try {
    await run(env, "ALTER TABLE push_preferences "
      + "ADD COLUMN personal_messages INTEGER NOT NULL DEFAULT 1");
  } catch { /* column already there */ }
  pushTablesReady = true;
}

// ---------- Configuration / status ----------

/** True only when all three Firebase secrets are present. */
export function fcmConfigured(env) {
  return Boolean(
    cleanString(env?.FIREBASE_PROJECT_ID, 200)
    && cleanString(env?.FIREBASE_CLIENT_EMAIL, 320)
    && String(env?.FIREBASE_PRIVATE_KEY || "").trim());
}

/**
 * Public client configuration for one app, for manual Firebase
 * initialisation on the phone. These are public identifiers (as
 * in google-services.json), never secrets: the service-account
 * values above are never included. `enabled` is true only when
 * every value for that app is present; while disabled every
 * field is empty so the phone stays dormant and keeps its
 * periodic checks. Each app gets its own applicationId.
 */
export function pushClientConfig(env, app) {
  const kind = cleanString(app, 20).toLowerCase();
  if (!PUSH_APPS.includes(kind)) {
    throw new ApiError(400, "push_config_app_invalid",
      "Choose which app this is for: public or admin.");
  }
  const projectId = cleanString(env?.FIREBASE_PROJECT_ID, 200);
  const apiKey = cleanString(env?.FIREBASE_API_KEY, 200);
  const gcmSenderId = cleanString(env?.FIREBASE_GCM_SENDER_ID, 40);
  const applicationId = cleanString(
    kind === "admin"
      ? env?.FIREBASE_ADMIN_APP_ID
      : env?.FIREBASE_PUBLIC_APP_ID, 200);
  const enabled = Boolean(
    fcmConfigured(env)
    && projectId && apiKey && gcmSenderId && applicationId);
  return enabled
    ? { enabled: true, app: kind, projectId, apiKey,
        gcmSenderId, applicationId }
    : { enabled: false, app: kind, projectId: "", apiKey: "",
        gcmSenderId: "", applicationId: "" };
}

/**
 * Config + registration status for one account. Pass `token` (this
 * device's token) so tokenRegistered means THIS device; without it,
 * any token on the account counts, which must not be used to stop
 * periodic checks on a device that never registered.
 * Never contains secret values.
 */
export async function pushStatus(env, ownerType, ownerId, app, token = "") {
  await ensurePushTables(env);
  const configured = fcmConfigured(env);
  let tokenRegistered = false;
  let tokenCount = 0;
  if (ownerId) {
    const rows = await all(env,
      `SELECT token FROM push_tokens
        WHERE owner_type = ? AND owner_id = ? AND app = ?`,
      ownerType, ownerId, app);
    tokenCount = rows.length;
    tokenRegistered = token
      ? rows.some((r) => r.token === token)
      : tokenCount > 0;
  }
  const canStop = configured && tokenRegistered;
  return {
    configured,
    provider: "fcm",
    app,
    tokenRegistered,
    tokenCount,
    // The client may disable periodic update/chat checks ONLY when
    // this is true. Before Firebase setup or token registration it
    // stays false and polling continues unchanged.
    periodicChecksCanStop: canStop,
    chatPollingCanStop: canStop,
    // Safety net that always stays, push or no push.
    appOpenCheckRequired: true,
    chatOpenFetchRequired: true,
    preferences: ownerId
      ? await getPushPreferences(env, ownerType, ownerId, app)
      : defaultPushPreferences(),
  };
}

export function defaultPushPreferences() {
  return Object.fromEntries(PUSH_PREFERENCE_KEYS.map((k) => [k, true]));
}

export async function getPushPreferences(env, ownerType, ownerId, app) {
  await ensurePushTables(env);
  const row = await first(env,
    `SELECT * FROM push_preferences
      WHERE owner_type = ? AND owner_id = ? AND app = ?`,
    ownerType, ownerId, app);
  const out = defaultPushPreferences();
  if (row) {
    for (const key of PUSH_PREFERENCE_KEYS) {
      out[key] = row[PREF_COLUMNS[key]] === undefined
        ? true : Boolean(row[PREF_COLUMNS[key]]);
    }
    // Legacy single choice for older apps: on only when all
    // three poll events are on.
    out.polls = out.pollCreated && out.pollVote && out.pollEnded;
  }
  return out;
}

/** Save a partial preferences object; returns the full stored set. */
export async function setPushPreferences(env, ownerType, ownerId, app, input) {
  await ensurePushTables(env);
  const current = await getPushPreferences(env, ownerType, ownerId, app);
  if (input && typeof input === "object" && !Array.isArray(input)) {
    const truthy = (v) => v === true || v === 1
      || ["true", "1", "yes", "on"].includes(
        String(v).trim().toLowerCase());
    if (input.polls !== undefined
        && input.pollCreated === undefined
        && input.poll_created === undefined
        && input.pollVote === undefined
        && input.poll_vote === undefined
        && input.pollEnded === undefined
        && input.poll_ended === undefined) {
      current.pollCreated = current.pollVote
        = current.pollEnded = truthy(input.polls);
    }
    for (const key of PUSH_PREFERENCE_KEYS) {
      const snake = PREF_COLUMNS[key];
      const value = input[key] !== undefined ? input[key] : input[snake];
      if (value !== undefined) {
        current[key] = value === true || value === 1
          || ["true", "1", "yes", "on"].includes(
            String(value).trim().toLowerCase());
      }
    }
  }
  await run(env,
    `INSERT INTO push_preferences
       (owner_type, owner_id, app, public_chat, admin_thread,
        admin_alerts, approvals, updates, polls, poll_created,
        poll_vote, poll_ended, personal_messages, updated_at)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
     ON CONFLICT(owner_type, owner_id, app) DO UPDATE SET
       public_chat = excluded.public_chat,
       admin_thread = excluded.admin_thread,
       admin_alerts = excluded.admin_alerts,
       approvals = excluded.approvals,
       updates = excluded.updates,
       polls = excluded.polls,
       poll_created = excluded.poll_created,
       poll_vote = excluded.poll_vote,
       poll_ended = excluded.poll_ended,
       personal_messages = excluded.personal_messages,
       updated_at = excluded.updated_at`,
    ownerType, ownerId, app,
    current.publicChat ? 1 : 0, current.adminThread ? 1 : 0,
    current.adminAlerts ? 1 : 0, current.approvals ? 1 : 0,
    current.updates ? 1 : 0,
    (current.pollCreated && current.pollVote && current.pollEnded)
      ? 1 : 0,
    current.pollCreated ? 1 : 0, current.pollVote ? 1 : 0,
    current.pollEnded ? 1 : 0,
    current.personalMessages ? 1 : 0, nowIso());
  return current;
}

// ---------- Token register / unregister ----------

export function cleanPushToken(value) {
  const token = String(value ?? "").trim();
  if (token.length < 20 || token.length > 4096 || /\s/.test(token)) {
    throw new ApiError(400, "push_token_invalid",
      "Notification token could not be read. Please try again.");
  }
  return token;
}

/**
 * Register (or refresh) one device token for an account. A token
 * previously registered to another account/app is reassigned.
 * Oldest tokens beyond PUSH_MAX_TOKENS_PER_ACCOUNT are dropped.
 */
export async function registerPushToken(env, ownerType, ownerId, app, body = {}) {
  await ensurePushTables(env);
  const token = cleanPushToken(
    body.token ?? body.fid ?? body.pushToken ?? body.fcmToken);
  const now = nowIso();
  await run(env,
    `INSERT INTO push_tokens
       (id, owner_type, owner_id, app, token, platform, device_id,
        app_version, created_at, updated_at)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
     ON CONFLICT(token) DO UPDATE SET
       owner_type = excluded.owner_type,
       owner_id = excluded.owner_id,
       app = excluded.app,
       platform = excluded.platform,
       device_id = excluded.device_id,
       app_version = excluded.app_version,
       updated_at = excluded.updated_at`,
    crypto.randomUUID(), ownerType, ownerId, app, token,
    cleanString(body.platform, 40) || "android",
    cleanString(body.deviceId ?? body.device_id, 200),
    cleanString(body.appVersion ?? body.app_version, 40),
    now, now);
  const rows = await all(env,
    `SELECT id FROM push_tokens
      WHERE owner_type = ? AND owner_id = ? AND app = ?
      ORDER BY updated_at DESC, created_at DESC`,
    ownerType, ownerId, app);
  for (const extra of rows.slice(PUSH_MAX_TOKENS_PER_ACCOUNT)) {
    await run(env, "DELETE FROM push_tokens WHERE id = ?", extra.id);
  }
  if (body.preferences && typeof body.preferences === "object") {
    await setPushPreferences(env, ownerType, ownerId, app, body.preferences);
  }
  return token;
}

/** Remove one of the account's own tokens. Returns true if removed. */
export async function unregisterPushToken(env, ownerType, ownerId, app, token) {
  await ensurePushTables(env);
  const clean = String(token ?? "").trim();
  if (!clean) return false;
  const row = await first(env,
    `SELECT id FROM push_tokens
      WHERE token = ? AND owner_type = ? AND owner_id = ? AND app = ?`,
    clean, ownerType, ownerId, app);
  if (!row) return false;
  await run(env, "DELETE FROM push_tokens WHERE id = ?", row.id);
  return true;
}

// ---------- FCM HTTP v1 sender (OAuth2 JWT, RS256) ----------

let oauthCache = { key: "", token: "", expiresAt: 0 };
export function _resetFcmTokenCacheForTests() {
  oauthCache = { key: "", token: "", expiresAt: 0 };
}

function base64Url(bytes) {
  let bin = "";
  for (const b of bytes) bin += String.fromCharCode(b);
  return btoa(bin).replace(/\+/g, "-").replace(/\//g, "_")
    .replace(/=+$/, "");
}

async function importPrivateKey(pem) {
  const body = String(pem)
    .replace(/\\n/g, "\n")
    .replace(/-----BEGIN [^-]+-----/g, "")
    .replace(/-----END [^-]+-----/g, "")
    .replace(/\s+/g, "");
  const bin = atob(body);
  const bytes = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
  return crypto.subtle.importKey(
    "pkcs8", bytes,
    { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" },
    false, ["sign"]);
}

/** Signed service-account JWT for the OAuth2 token exchange. */
export async function buildServiceAccountJwt(env, nowMs = Date.now()) {
  const iat = Math.floor(nowMs / 1000);
  const header = { alg: "RS256", typ: "JWT" };
  const claims = {
    iss: cleanString(env.FIREBASE_CLIENT_EMAIL, 320),
    sub: cleanString(env.FIREBASE_CLIENT_EMAIL, 320),
    aud: "https://oauth2.googleapis.com/token",
    scope: "https://www.googleapis.com/auth/firebase.messaging",
    iat,
    exp: iat + 3600,
  };
  const enc = new TextEncoder();
  const unsigned = `${base64Url(enc.encode(JSON.stringify(header)))}.`
    + base64Url(enc.encode(JSON.stringify(claims)));
  const key = await importPrivateKey(env.FIREBASE_PRIVATE_KEY);
  const signature = await crypto.subtle.sign(
    "RSASSA-PKCS1-v1_5", key, enc.encode(unsigned));
  return `${unsigned}.${base64Url(new Uint8Array(signature))}`;
}

async function fcmAccessToken(env, fetchImpl, forceRefresh = false) {
  const cacheKey = `${env.FIREBASE_PROJECT_ID}|${env.FIREBASE_CLIENT_EMAIL}`;
  if (!forceRefresh && oauthCache.key === cacheKey && oauthCache.token
      && oauthCache.expiresAt > Date.now() + 60_000) {
    return oauthCache.token;
  }
  const jwt = await buildServiceAccountJwt(env);
  const res = await fetchImpl("https://oauth2.googleapis.com/token", {
    method: "POST",
    headers: { "content-type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams({
      grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer",
      assertion: jwt,
    }).toString(),
  });
  const data = await res.json().catch(() => ({}));
  if (!res.ok || !data.access_token) {
    throw new Error(`fcm oauth failed (${res.status})`);
  }
  oauthCache = {
    key: cacheKey,
    token: data.access_token,
    expiresAt: Date.now() + (Number(data.expires_in) || 3600) * 1000,
  };
  return oauthCache.token;
}

/** Data payload: every value a string, as FCM requires. */
export function pushDataPayload(input = {}) {
  const data = {};
  const fields = {
    kind: input.kind, group: input.group, target: input.target,
    name: input.name, message: input.message,
    title: input.title, body: input.body,
    messageId: input.messageId, senderId: input.senderId,
    chat: input.chat, matchId: input.matchId, seq: input.seq,
    status: input.status, scoreText: input.scoreText,
    commentary: input.commentary,
    createdAt: input.createdAt, version: input.version,
    pollId: input.pollId, pollEvent: input.pollEvent,
    action: input.action, scope: input.scope,
    broadcastId: input.broadcastId,
    conversationId: input.conversationId,
    presenceState: input.presenceState,
    clearAll: input.clearAll,
    flash: input.flash ? "1" : "",
    app: input.app,
  };
  for (const [key, value] of Object.entries(fields)) {
    if (value !== undefined && value !== null && value !== "") {
      data[key] = String(value).slice(0, key === "message" || key === "body"
        ? 500 : 200);
    }
  }
  if (!data.kind) data.kind = "admin_alert";
  if (!data.group) data.group = data.kind;
  if (!data.target) data.target = "home";
  if (!data.title) data.title = data.name || "BCW Tools Pro";
  // Body is the message alone: the sender name travels once in
  // name/title. Prefixing it here made notifications read the
  // name two or three times (owner 2026-12-24).
  if (!data.body) data.body = data.message || "";
  return data;
}

/** True when an FCM error means this token will never work again. */
export function isInvalidTokenError(status, data) {
  const error = data?.error || {};
  const details = Array.isArray(error.details) ? error.details : [];
  const codes = details.map((d) => String(d?.errorCode || ""));
  if (codes.includes("UNREGISTERED")
      || codes.includes("SENDER_ID_MISMATCH")) return true;
  const message = String(error.message || "");
  if (/not a valid FCM registration token/i.test(message)) return true;
  // FID targets: a malformed/dead installation id is named as
  // such; other INVALID_ARGUMENT errors stay payload problems.
  if (/invalid fid|fid is not valid|not a valid fid/i.test(message)) {
    return true;
  }
  // FCM returns 404 UNREGISTERED for dead tokens; a bare 404 with
  // that wording is the same thing. Other INVALID_ARGUMENT errors
  // (payload problems) must NOT delete healthy tokens.
  if (status === 404 && /requested entity was not found/i.test(message)
      && String(error.status || "") === "NOT_FOUND") return true;
  return false;
}

/**
 * Send one data payload to token rows [{id, token}]. Batched,
 * invalid tokens deleted, counts only in the result (never tokens).
 * Not configured -> { configured: false, attempted: 0, ... }.
 */
export async function sendPushToTokens(env, tokenRows, payload, opts = {}) {
  const result = {
    configured: fcmConfigured(env),
    attempted: 0, sent: 0, failed: 0, removedInvalid: 0,
  };
  const rows = (tokenRows || []).filter((r) => r?.token)
    .slice(0, PUSH_MAX_RECIPIENTS);
  if (!result.configured || !rows.length) return result;
  const fetchImpl = opts.fetchImpl || globalThis.fetch;
  const data = pushDataPayload(payload);
  const project = encodeURIComponent(
    cleanString(env.FIREBASE_PROJECT_ID, 200));
  const url = `https://fcm.googleapis.com/v1/projects/${project}/messages:send`;
  let accessToken;
  try {
    accessToken = await fcmAccessToken(env, fetchImpl);
  } catch {
    result.attempted = rows.length;
    result.failed = rows.length;
    return result;
  }
  const sendOne = async (row, retriedAuth = false) => {
    result.attempted += 1;
    try {
      const res = await fetchImpl(url, {
        method: "POST",
        headers: {
          authorization: `Bearer ${accessToken}`,
          "content-type": "application/json",
        },
        body: JSON.stringify({
          message: {
            // Stored value is the device FID (see header).
            fid: row.token,
            data,
            android: {
              priority: "high",
              ttl: opts.ttl || "86400s",
              ...(opts.collapseKey
                ? { collapse_key: opts.collapseKey } : {}),
            },
          },
        }),
      });
      if (res.ok) {
        result.sent += 1;
        if (row.id) {
          await run(env,
            "UPDATE push_tokens SET last_success_at = ? WHERE id = ?",
            nowIso(), row.id).catch(() => {});
        }
        return;
      }
      const errData = await res.json().catch(() => ({}));
      if (res.status === 401 && !retriedAuth) {
        accessToken = await fcmAccessToken(env, fetchImpl, true);
        result.attempted -= 1;
        return sendOne(row, true);
      }
      result.failed += 1;
      if (isInvalidTokenError(res.status, errData)) {
        await run(env, "DELETE FROM push_tokens WHERE token = ?",
          row.token).catch(() => {});
        result.removedInvalid += 1;
      }
    } catch {
      result.failed += 1;
    }
  };
  for (let i = 0; i < rows.length; i += PUSH_BATCH_SIZE) {
    await Promise.all(rows.slice(i, i + PUSH_BATCH_SIZE).map(
      (row) => sendOne(row)));
  }
  return result;
}

/**
 * Hand a send to the Worker's waitUntil when a ctx is available so
 * the response is not delayed; otherwise return the promise for the
 * caller to await (tests / direct calls). Never throws.
 */
export async function schedulePush(ctx, promise) {
  const safe = Promise.resolve(promise).catch(() => null);
  if (ctx && typeof ctx.waitUntil === "function") {
    ctx.waitUntil(safe);
    return null;
  }
  return safe;
}

// ---------- Recipient selection ----------

function prefClause(prefKey) {
  const column = PREF_COLUMNS[prefKey];
  return column ? `COALESCE(p.${column}, 1) = 1` : "1 = 1";
}

/** Public-app tokens of approved members (optionally excluding one). */
export async function publicChatTokenRows(env, excludeUserId = null) {
  await ensurePushTables(env);
  return all(env,
    `SELECT t.id, t.token, t.app_version FROM push_tokens t
      JOIN users u ON u.id = t.owner_id AND u.status = 'approved'
      LEFT JOIN push_preferences p
        ON p.owner_type = 'user' AND p.owner_id = t.owner_id
        AND p.app = 'public'
      WHERE t.owner_type = 'user' AND t.app = 'public'
        AND ${prefClause("publicChat")}
        ${excludeUserId ? "AND t.owner_id != ?" : ""}
      LIMIT ?`,
    ...(excludeUserId ? [excludeUserId] : []), PUSH_MAX_RECIPIENTS);
}

/** One member's public-app tokens, honoring one preference. */
export async function userTokenRows(env, userId, prefKey) {
  await ensurePushTables(env);
  return all(env,
    `SELECT t.id, t.token, t.app_version FROM push_tokens t
      LEFT JOIN push_preferences p
        ON p.owner_type = 'user' AND p.owner_id = t.owner_id
        AND p.app = 'public'
      WHERE t.owner_type = 'user' AND t.owner_id = ? AND t.app = 'public'
        AND ${prefClause(prefKey)}
      LIMIT ?`,
    userId, PUSH_MAX_RECIPIENTS);
}

// Permission defaults for the rights push routing depends on,
// mirroring admin.js DEFAULT_PERMISSIONS (a stored permissions JSON
// missing a key means OFF; no stored JSON means these defaults;
// owner always passes). Kept small and explicit to avoid an import
// cycle (admin.js imports this module for triggers).
const PUSH_PERMISSION_DEFAULTS = {
  // Owner order 2026-12-21: every right defaults OFF.
  chatModeration: false, chatReply: false,
  reportsModeration: false, profileApprovals: false,
  approveUsers: false, communityModeration: false,
  voiceRoomModeration: false, cricketModeration: false,
  cricketApprove: false, passwordHelp: false, emailChange: false,
};
// Granular rights derive from their old broad right on rows
// stored before they existed, exactly as in admin.js.
const PUSH_PERMISSION_PARENTS = {
  profileApprovals: ["approveUsers"],
  chatReply: ["chatModeration"],
  reportsModeration: ["chatModeration", "voiceRoomModeration"],
};
export function adminHasPushPermission(admin, key) {
  if (!admin || admin.status !== "active") return false;
  if (admin.role === "owner") return true;
  let stored = null;
  if (admin.permissions && typeof admin.permissions === "object") {
    stored = admin.permissions;
  } else if (typeof admin.permissions === "string"
      && admin.permissions.trim()) {
    try { stored = JSON.parse(admin.permissions); } catch { stored = null; }
  }
  if (stored) {
    if (key in stored) return Boolean(stored[key]);
    return (PUSH_PERMISSION_PARENTS[key] || [])
      .some((parent) => Boolean(stored[parent]));
  }
  return Boolean(PUSH_PERMISSION_DEFAULTS[key]);
}

/**
 * Admin-app tokens of active admins holding one right (owner
 * always), honoring one preference. excludeAdminId skips the actor.
 */
export async function adminTokenRows(env, permissionKey, prefKey,
                                     excludeAdminId = null) {
  await ensurePushTables(env);
  const prefColumn = PREF_COLUMNS[prefKey];
  const rows = await all(env,
    `SELECT t.id, t.token, a.role, a.status, a.permissions
       ${prefColumn ? `, COALESCE(p.${prefColumn}, 1) AS pref_on` : ""}
       FROM push_tokens t
       JOIN admins a ON a.id = t.owner_id
       LEFT JOIN push_preferences p
         ON p.owner_type = 'admin' AND p.owner_id = t.owner_id
         AND p.app = 'admin'
      WHERE t.owner_type = 'admin' AND t.app = 'admin'
        AND a.status = 'active'
        ${excludeAdminId ? "AND t.owner_id != ?" : ""}
      LIMIT ?`,
    ...(excludeAdminId ? [excludeAdminId] : []), PUSH_MAX_RECIPIENTS);
  return rows.filter((r) => adminHasPushPermission(r, permissionKey)
    // The Owner always receives Admin alerts (owner report
    // 2026-12-21): a notification preference switched off
    // must not silently hide approval/password-help requests
    // from the Owner. Team admins keep their own choice.
    && (r.role === "owner" || !prefColumn || Number(r.pref_on) === 1));
}

/**
 * Every token for one app (update broadcast), honoring
 * 'updates' -- with one exception, proven missing when the
 * Owner did not receive the gone-public notification
 * (2026-12-27): the Owner's own tokens are ALWAYS included,
 * whatever their updates preference says, exactly like Admin
 * alerts (adminTokenRows). Owner rows sort first so the
 * recipient cap can never cut the Owner out. The periodic
 * phone check is no fallback for the Owner either: it stands
 * down while push is active and only notifies a version
 * newer than the installed one, and the Owner is already on
 * the new version when he makes it public.
 */
export async function broadcastTokenRows(env, app) {
  await ensurePushTables(env);
  return all(env,
    `SELECT t.id, t.token, t.app_version,
       CASE WHEN EXISTS (
         SELECT 1 FROM admins a
          WHERE a.role = 'owner' AND a.status = 'active'
            AND ((t.owner_type = 'admin' AND a.id = t.owner_id)
              OR (t.owner_type = 'user'
                AND a.linked_user_id = t.owner_id))
       ) THEN 1 ELSE 0 END AS is_owner_token
      FROM push_tokens t
      LEFT JOIN push_preferences p
        ON p.owner_type = t.owner_type AND p.owner_id = t.owner_id
        AND p.app = t.app
      WHERE t.app = ?
        AND (${prefClause("updates")} OR EXISTS (
          SELECT 1 FROM admins a
           WHERE a.role = 'owner' AND a.status = 'active'
             AND ((t.owner_type = 'admin' AND a.id = t.owner_id)
               OR (t.owner_type = 'user'
                 AND a.linked_user_id = t.owner_id))))
      ORDER BY is_owner_token DESC, t.updated_at DESC
      LIMIT ?`,
    app, PUSH_MAX_RECIPIENTS);
}

/** The Owner's own tokens for one app, preference ignored. */
export async function ownerTokenRows(env, app) {
  await ensurePushTables(env);
  try {
    return await all(env,
      `SELECT t.id, t.token, t.app_version FROM push_tokens t
        JOIN admins a ON a.role = 'owner' AND a.status = 'active'
          AND ((t.owner_type = 'admin' AND a.id = t.owner_id)
            OR (t.owner_type = 'user'
              AND a.linked_user_id = t.owner_id))
        WHERE t.app = ?
        ORDER BY t.updated_at DESC LIMIT ?`,
      app, PUSH_MAX_RECIPIENTS);
  } catch { return []; }
}

// ---------- Trigger helpers (one per event; all best-effort) ----------

function shortMessage(text, fallback = "") {
  const clean = cleanString(text, 220);
  return clean || fallback;
}

export async function notifyPublicChat(env, { sender, text, messageId }, opts = {}) {
  const rows = await publicChatTokenRows(env, sender.id);
  return sendPushToTokens(env, rows, {
    kind: "public_chat", group: "public-chat", target: "public-chat",
    name: sender.name || "Member", message: shortMessage(text),
    title: "Public chat", messageId, senderId: sender.id,
    createdAt: nowIso(), app: "public",
  }, opts);
}

/** Public-app tokens of approved members who keep poll
 *  notifications On (View polls toggle, owner 2026-12-21).
 *  onlyUserIds (feature still Off: Admin-tagged + allowed
 *  testers) restricts the list; null means everyone approved. */
export async function pollTokenRows(env, excludeUserId = null,
                                    onlyUserIds = null,
                                    eventType = null) {
  const prefKey = eventType === "vote" ? "pollVote"
    : eventType === "ended" ? "pollEnded" : "pollCreated";
  await ensurePushTables(env);
  const rows = await all(env,
    `SELECT t.id, t.token, t.owner_id FROM push_tokens t
      JOIN users u ON u.id = t.owner_id AND u.status = 'approved'
      LEFT JOIN push_preferences p
        ON p.owner_type = 'user' AND p.owner_id = t.owner_id
        AND p.app = 'public'
      WHERE t.owner_type = 'user' AND t.app = 'public'
        AND ${prefClause(prefKey)}
        ${excludeUserId ? "AND t.owner_id != ?" : ""}
      LIMIT ?`,
    ...(excludeUserId ? [excludeUserId] : []), PUSH_MAX_RECIPIENTS);
  if (!onlyUserIds) return rows;
  const allowed = new Set(onlyUserIds.map(String));
  return rows.filter((r) => allowed.has(String(r.owner_id)));
}

/** Poll created / vote / ended (owner 2026-12-21). Each event
 *  has its own kind so the phone plays its own BCW poll sound
 *  on its own channel; the vote notice names who voted and
 *  whose poll it was. onlyUserIds gates recipients while the
 *  polls feature is still Off for ordinary members. */
export async function notifyPollEvent(env, event, opts = {}) {
  const kinds = {
    created: "poll_created", vote: "poll_vote",
    ended: "poll_ended",
  };
  const rows = await pollTokenRows(env, event.excludeUserId || null,
    event.onlyUserIds || null, event.type);
  return sendPushToTokens(env, rows, {
    kind: kinds[event.type] || "poll_created",
    group: "polls", target: "polls",
    name: event.actorName || "Member",
    message: shortMessage(event.message),
    title: event.title || "Polls",
    pollId: event.pollId, pollEvent: event.type,
    senderId: event.actorId || "",
    createdAt: nowIso(), app: "public",
  }, opts);
}

export async function notifyAdminThreadFromUser(env, { user, text, voice = false, messageId }, opts = {}) {
  const rows = await adminTokenRows(env, "chatReply", "adminThread");
  return sendPushToTokens(env, rows, {
    kind: "admin_thread", group: `admin-thread:${user.id}`,
    target: `admin-chat:${user.id}`,
    name: user.name || "Member",
    message: voice ? "Voice note" : shortMessage(text),
    // Title is the place; the sender name travels
    // once, in name (owner 2026-12-21).
    title: "Message Admin team",
    messageId, senderId: user.id, createdAt: nowIso(), app: "admin",
  }, opts);
}

export async function notifyAdminReplyToUser(env, { userId, adminRole, text, voice = false, official = false, flash = false, messageId }, opts = {}) {
  const rows = await userTokenRows(env, userId, "adminThread");
  // Owner rule: replies show "Owner" or "Admin team", never a name.
  const name = official ? "Official message from BCW"
    : adminRole === "owner" ? "Owner" : "Admin team";
  return sendPushToTokens(env, rows, {
    kind: "admin_reply", group: "admin-team", target: "admin-thread",
    name, message: voice ? "Voice note" : shortMessage(text),
    title: "Message Admin team", messageId, flash: Boolean(flash),
    createdAt: nowIso(), app: "public",
  }, opts);
}

export async function notifyMessageReport(env, { reporter, authorName, reason, voice = false, personal = false }, opts = {}) {
  // Personal-message reports alert only the Owner and
  // personalReports right holders (default Off).
  const rows = await adminTokenRows(env,
    personal ? "personalReports" : "reportsModeration",
    "adminAlerts");
  const message = `Report by ${reporter.name || "Member"} about `
    + `${authorName || "Member"}: `
    + (shortMessage(reason) || (voice ? "Voice note attached" : ""));
  return sendPushToTokens(env, rows, {
    kind: "message_report", group: "admin-alerts",
    target: `admin-chat:${reporter.id}`,
    name: reporter.name || "Member", message,
    title: "Message report", senderId: reporter.id,
    createdAt: nowIso(), app: "admin",
  }, opts);
}

export async function notifyVoiceRoomReport(env, { reporterName, targetName, reason }, opts = {}) {
  const rows = await adminTokenRows(
    env, "reportsModeration", "adminAlerts");
  return sendPushToTokens(env, rows, {
    kind: "voice_room_report", group: "admin-alerts",
    target: "voice-room-reports",
    name: reporterName || "Member",
    message: `Report about ${targetName || "Member"}: `
      + shortMessage(reason),
    title: "Live Voice Room report",
    createdAt: nowIso(), app: "admin",
  }, opts);
}

/**
 * Admin alert for something waiting for approval (new waiting
 * member, profile request, community submission). permissionKey is
 * the right that can act on it.
 */
export async function notifyAdminApproval(env, { permissionKey, title, message, target }, opts = {}) {
  const rows = await adminTokenRows(env, permissionKey, "adminAlerts");
  return sendPushToTokens(env, rows, {
    kind: "admin_alert", group: "admin-alerts",
    target: target || "approvals",
    name: title, message: shortMessage(message), title,
    createdAt: nowIso(), app: "admin",
  }, opts);
}

/**
 * Owner-only security alert (held audit 2026-12-21): a team admin's
 * sensitive action must reach the Owner at once, not only sit in the
 * activity log until the Owner happens to open it. Only active
 * owner-role admins receive it; the acting admin never does.
 */
export async function notifyOwnerSecurity(env, { title, message, target }, opts = {}) {
  await ensurePushTables(env);
  const rows = await all(env,
    `SELECT t.id, t.token, t.app_version FROM push_tokens t
       JOIN admins a ON a.id = t.owner_id
       LEFT JOIN push_preferences p
         ON p.owner_type = 'admin' AND p.owner_id = t.owner_id
         AND p.app = 'admin'
      WHERE t.owner_type = 'admin' AND t.app = 'admin'
        AND a.role = 'owner' AND a.status = 'active'
      LIMIT ?`, PUSH_MAX_RECIPIENTS);
  return sendPushToTokens(env, rows, {
    kind: "admin_alert", group: "admin-alerts",
    target: target || "admin-activity-log",
    name: title || "Admin security", message: shortMessage(message),
    title: title || "Admin security", createdAt: nowIso(), app: "admin",
  }, opts);
}

/** Decision/result notice to one member (approved, profile, ...). */
export async function notifyUserApproval(env, { userId, title, message, target }, opts = {}) {
  const rows = await userTokenRows(env, userId, "approvals");
  return sendPushToTokens(env, rows, {
    kind: "approval", group: "account", target: target || "home",
    name: title, message: shortMessage(message), title,
    createdAt: nowIso(), app: "public",
  }, opts);
}

/**
 * App-update broadcast to one app's tokens ('updates'
 * preference, Owner always included -- broadcastTokenRows).
 * opts.ownerConfirmation (making an update public): after
 * the broadcast, the Owner ALSO gets a separate confirmation
 * copy on both apps, preference ignored, with its own
 * collapse key. The broadcast alone could silently miss him
 * (updates preference Off, or his still-pending tester push
 * collapsing into the same bcw-app-update key), and he must
 * always hear that the update went public with its What's
 * new, even though his own app is already updated.
 */
export async function notifyAppUpdate(env, { app, version = "", title, message }, opts = {}) {
  const rows = await broadcastTokenRows(env, app);
  const result = await sendPushToTokens(env, rows, {
    kind: "app_update", group: "app-update", target: "update",
    name: title || "BCW Tools Pro update",
    message: shortMessage(message,
      version ? `Version ${version} is available. Please update.`
        : "A new update is available. Please update."),
    title: title || "BCW Tools Pro update",
    version, createdAt: nowIso(), app,
  }, { ttl: "604800s", collapseKey: "bcw-app-update", ...opts });
  if (!opts.ownerConfirmation) return result;
  const confirmTitle = opts.ownerTitle
    || (version
      ? `BCW version ${version} is now public`
      : "BCW update is now public");
  const confirmMessage = shortMessage(
    opts.ownerMessage || message,
    "The update is now public for everyone. "
      + "Open What's new to read what changed.");
  let ownerConfirmation = { attempted: 0, sent: 0, failed: 0 };
  for (const ownerApp of ["public", "admin"]) {
    const ownerRows = await ownerTokenRows(env, ownerApp);
    if (!ownerRows.length) continue;
    const sent = await sendPushToTokens(env, ownerRows, {
      kind: "app_update_public", group: "app-update-public",
      target: "update", name: confirmTitle,
      message: confirmMessage, title: confirmTitle,
      version, createdAt: nowIso(), app: ownerApp,
    }, { ttl: "604800s",
      collapseKey: `bcw-public-release-${version || "latest"}`,
      ...(opts.fetchImpl ? { fetchImpl: opts.fetchImpl } : {}) });
    ownerConfirmation.attempted += sent.attempted;
    ownerConfirmation.sent += sent.sent;
    ownerConfirmation.failed += sent.failed;
  }
  return { ...result, ownerConfirmation };
}


/** Test update notice to one newly-made tester (owner 2026-12-20):
 *  they get the current testers-stage update at once, not next time. */
export async function notifyTestUpdateToUser(env, { userId, version = "" }, opts = {}) {
  await ensurePushTables(env);
  const rows = await all(env,
    `SELECT t.id, t.token, t.app_version FROM push_tokens t
      LEFT JOIN push_preferences p
        ON p.owner_type = t.owner_type AND p.owner_id = t.owner_id
        AND p.app = t.app
      WHERE t.app = 'public' AND t.owner_type = 'user'
        AND t.owner_id = ? AND ${prefClause("updates")}`,
    String(userId));
  return sendPushToTokens(env, rows, {
    kind: "app_update", group: "app-update", target: "update",
    name: "BCW test update",
    message: version
      ? `You are now a BCW update tester. Test version ${version} is ready. Open the app to update.`
      : "You are now a BCW update tester. A test update is ready. Open the app to update.",
    title: "BCW test update", version, createdAt: nowIso(), app: "public",
  }, { ttl: "604800s", collapseKey: "bcw-app-update", ...opts });
}


// ---------- Deleted-message shade removal + personal messages ----------
// A deleted public / official / personal message must also leave
// the notification shade on every phone that was told about it
// (owner order 2026-12-24). The removal push is data-only, carries
// NO message text, and is sent only to app builds that understand
// it (public 2.11.7+, admin 2.10.12+): an older build would show
// it as a stray empty notification, so it is never sent there.
// Notification preferences are ignored on purpose: a member who
// turned a kind off after the message arrived still has the old
// notification in the shade and it must still be removed.
export const DELETION_PUSH_MIN_VERSION = {
  public: "2.11.7", admin: "2.10.12",
};
export function versionAtLeast(value, minimum) {
  const parse = (v) => String(v || "").trim().split(".")
    .map((n) => Number.parseInt(n, 10));
  const a = parse(value), b = parse(minimum);
  if (a.length < 2 || a.some((n) => !Number.isFinite(n))) return false;
  for (let i = 0; i < Math.max(a.length, b.length); i++) {
    const x = a[i] || 0, y = b[i] || 0;
    if (x !== y) return x > y;
  }
  return true;
}
function deletionCapable(rows, app) {
  return (rows || []).filter((r) => versionAtLeast(
    r.app_version, DELETION_PUSH_MIN_VERSION[app]));
}
/** Every approved member's public-app tokens, preferences ignored. */
export async function allApprovedUserTokenRows(env) {
  await ensurePushTables(env);
  return all(env,
    `SELECT t.id, t.token, t.app_version FROM push_tokens t
      JOIN users u ON u.id = t.owner_id AND u.status = 'approved'
      WHERE t.owner_type = 'user' AND t.app = 'public'
      LIMIT ?`, PUSH_MAX_RECIPIENTS);
}
async function userTokensAnyPref(env, userId) {
  await ensurePushTables(env);
  return all(env,
    `SELECT id, token, app_version FROM push_tokens
      WHERE owner_type = 'user' AND owner_id = ? AND app = 'public'
      LIMIT ?`, userId, PUSH_MAX_RECIPIENTS);
}
async function adminTokensAnyPref(env, permissionKey) {
  await ensurePushTables(env);
  const rows = await all(env,
    `SELECT t.id, t.token, t.app_version, a.role, a.status,
       a.permissions FROM push_tokens t
       JOIN admins a ON a.id = t.owner_id
      WHERE t.owner_type = 'admin' AND t.app = 'admin'
        AND a.status = 'active' LIMIT ?`, PUSH_MAX_RECIPIENTS);
  return rows.filter((r) => adminHasPushPermission(r, permissionKey));
}
function deletionPayload(scope, extra = {}) {
  return {
    kind: "message_deleted", action: "delete_notification",
    scope, group: extra.group || scope,
    target: extra.target || "home",
    // No name/message/title text: nothing deleted is repeated.
    messageId: extra.messageId || "",
    broadcastId: extra.broadcastId || "",
    conversationId: extra.conversationId || "",
    clearAll: extra.clearAll ? "1" : "",
    createdAt: nowIso(), app: extra.app || "public",
  };
}
const DELETION_OPTS = { ttl: "604800s" };
/** Public-chat message deleted for everyone / chat cleared. */
export async function notifyDeletedPublicChat(env,
    { messageId = "", clearAll = false } = {}, opts = {}) {
  const rows = deletionCapable(
    await allApprovedUserTokenRows(env), "public");
  return sendPushToTokens(env, rows, deletionPayload("public_chat", {
    messageId, clearAll, group: "public-chat",
    target: "public-chat",
  }), { ...DELETION_OPTS, ...opts });
}
/** Official broadcast deleted: each member's own copy id. */
export async function notifyDeletedOfficial(env,
    { copies = [], broadcastId = "" } = {}, opts = {}) {
  const results = [];
  for (const copy of copies) {
    const rows = deletionCapable(
      await userTokensAnyPref(env, copy.userId), "public");
    results.push(await sendPushToTokens(env, rows,
      deletionPayload("admin_thread", {
        messageId: copy.messageId, broadcastId,
        group: "admin-team", target: "admin-thread",
      }), { ...DELETION_OPTS, ...opts }));
  }
  return results;
}
/** One Admin-team thread message / whole thread cleared. */
export async function notifyDeletedAdminThread(env,
    { userId, messageId = "", clearAll = false } = {}, opts = {}) {
  const payload = deletionPayload("admin_thread", {
    messageId, clearAll, group: "admin-team",
    target: "admin-thread", conversationId: userId,
  });
  const userRows = deletionCapable(
    await userTokensAnyPref(env, userId), "public");
  const adminRows = deletionCapable(
    await adminTokensAnyPref(env, "chatReply"), "admin");
  const adminPayload = { ...payload, app: "admin",
    target: `admin-chat:${userId}` };
  return Promise.all([
    sendPushToTokens(env, userRows, payload,
      { ...DELETION_OPTS, ...opts }),
    sendPushToTokens(env, adminRows, adminPayload,
      { ...DELETION_OPTS, ...opts }),
  ]);
}
/** All Admin-team chats cleared/deleted: every shade entry goes. */
export async function notifyDeletedAllAdminThreads(env, opts = {}) {
  const payload = deletionPayload("admin_thread", {
    clearAll: true, group: "admin-team", target: "admin-thread",
  });
  const userRows = deletionCapable(
    await allApprovedUserTokenRows(env), "public");
  const adminRows = deletionCapable(
    await adminTokensAnyPref(env, "chatReply"), "admin");
  return Promise.all([
    sendPushToTokens(env, userRows, payload,
      { ...DELETION_OPTS, ...opts }),
    sendPushToTokens(env, adminRows,
      { ...payload, app: "admin" }, { ...DELETION_OPTS, ...opts }),
  ]);
}
/** Personal 1-to-1 message to one member (preference honoured). */
export async function notifyPersonalMessage(env,
    { sender, recipientId, text, voice = false,
      messageId, conversationId }, opts = {}) {
  // NOT deletionCapable: that filter is only for shade-removal
  // pushes. Applying it here silently dropped the notification
  // for any token whose stored app_version was missing or
  // older than the deletion-push build, although the message
  // itself arrived (owner report 2026-12-27).
  const rows = await userTokenRows(
    env, recipientId, "personalMessages");
  return sendPushToTokens(env, rows, {
    kind: "personal_message", group: `personal:${conversationId}`,
    target: `personal:${conversationId}`,
    name: sender.name || "Member",
    message: voice ? "Voice note" : shortMessage(text),
    title: "Personal messages", messageId,
    senderId: sender.id, conversationId,
    createdAt: nowIso(), app: "public",
  }, opts);
}
/** Owner clear-all personal messages: every personal shade
 *  entry goes (clearAll payload, no message text). */
export async function notifyDeletedAllPersonal(env, opts = {}) {
  const rows = deletionCapable(
    await allApprovedUserTokenRows(env), "public");
  return sendPushToTokens(env, rows,
    deletionPayload("personal", {
      clearAll: true, group: "personal",
      target: "personal",
    }), { ...DELETION_OPTS, ...opts });
}

/** Friend request sent / accepted (preference honoured). */
export async function notifyFriendEvent(env,
    { sender, recipientId, accepted = false }, opts = {}) {
  // Same fix as notifyPersonalMessage: no deletion-version
  // gate on an ordinary notification.
  const rows = await userTokenRows(
    env, recipientId, "personalMessages");
  return sendPushToTokens(env, rows, {
    kind: accepted ? "friend_accepted" : "friend_request",
    group: "personal-friends", target: "personal-friends",
    name: sender.name || "Member",
    message: accepted
      ? `${sender.name || "A member"} accepted your friend request.`
      : `${sender.name || "A member"} sent you a friend request.`,
    title: "Personal messages",
    senderId: sender.id, conversationId: sender.id,
    createdAt: nowIso(), app: "public",
  }, opts);
}

/** Personal message deleted for everyone: recipient shade removal. */
export async function notifyDeletedPersonal(env,
    { recipientId, messageId, conversationId }, opts = {}) {
  const rows = deletionCapable(
    await userTokensAnyPref(env, recipientId), "public");
  return sendPushToTokens(env, rows,
    deletionPayload("personal", {
      messageId, conversationId,
      group: `personal:${conversationId}`,
      target: `personal:${conversationId}`,
    }), { ...DELETION_OPTS, ...opts });
}

/**
 * Friend online/offline (owner order 2026-12-24 night): a
 * SILENT data push to accepted friends only, on a real
 * presence transition only. It is never a shade
 * notification: the receiving app speaks it through the
 * member's own screen reader while the app is in front
 * (Settings can turn the speaking off) and drops it
 * otherwise. Sent only to builds that understand it
 * (public 2.11.8+); an older build would show unknown kinds
 * in the shade, so it is never sent there. Short TTL +
 * collapse key: a stale "online" must not arrive late.
 * The sender's presence visibility rules: admins/nobody
 * means friends are told nothing. Friend requests feature
 * must be allowed for sender and each recipient.
 */
export const FRIEND_PRESENCE_MIN_VERSION = "2.11.8";
export async function notifyFriendPresence(env,
    { sender, online, visibility = "everyone" }, opts = {}) {
  const skipped = { configured: fcmConfigured(env),
    attempted: 0, sent: 0, failed: 0, removedInvalid: 0,
    recipients: 0 };
  if (!sender?.id || visibility !== "everyone") return skipped;
  if (!(await featureAllowedForUser(
      env, "friend-requests", sender.id))) return skipped;
  let friends;
  try {
    friends = await all(env,
      `SELECT u.id AS user_id FROM personal_friends f
       JOIN users u ON u.id = CASE WHEN f.pair_low = ?
         THEN f.pair_high ELSE f.pair_low END
       WHERE (f.pair_low = ? OR f.pair_high = ?)
         AND f.status = 'accepted' AND u.status = 'approved'
       LIMIT 400`, sender.id, sender.id, sender.id);
  } catch { return skipped; } // friend tables not created yet
  const recipientIds = [];
  for (const f of friends) {
    if (await featureAllowedForUser(
        env, "friend-requests", f.user_id)) {
      recipientIds.push(f.user_id);
    }
  }
  if (!recipientIds.length) return skipped;
  const tokenRows = [];
  for (const id of recipientIds) {
    const rows = await userTokensAnyPref(env, id);
    tokenRows.push(...rows.filter((r) => versionAtLeast(
      r.app_version, FRIEND_PRESENCE_MIN_VERSION)));
  }
  const result = await sendPushToTokens(env, tokenRows, {
    kind: "friend_presence", group: "friend-presence",
    target: "personal-friends",
    name: sender.name || "Member",
    title: "Friend presence", message: "",
    senderId: sender.id, conversationId: sender.id,
    presenceState: online ? "online" : "offline",
    createdAt: nowIso(), app: "public",
  }, { ttl: "120s",
    collapseKey: `friend-presence:${sender.id}`, ...opts });
  return { ...result, recipients: recipientIds.length };
}

// Presence columns ride along with push setup in a few places.
export { ensurePresenceColumns };
