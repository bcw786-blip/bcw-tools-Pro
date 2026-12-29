// BCW Live Studio -> Connect YouTube channel.
//
// Android uses Google's AuthorizationClient client-side access:
// no Web application client, no client secret and no billing are
// needed. Google identifies the Android app by package name and
// signing certificate. The phone receives a short-lived access
// token for exactly one scope (youtube.force-ssl) and sends it
// to BCW over authenticated HTTPS when connecting and when a
// fresh token is needed. This Worker validates the token with
// Google tokeninfo (scope, expiry and Android client ID), stores
// it only as AES-256-GCM ciphertext bound to the BCW account,
// and uses it for YouTube Live API calls. The token is never
// returned or logged. The one exception is the per-broadcast
// YouTube ingestion stream name: prepare returns it once over
// authenticated HTTPS so the phone can publish RTMP; it is not
// stored here and the phone keeps it in memory only.
//
// Access tokens expire in about an hour. While the Google grant
// remains valid the phone silently asks AuthorizationClient for
// a fresh token before prepare/start/stop; no refresh token or
// client secret exists. In Google Testing the grant itself
// expires about 7 days after consent, so the member reconnects.
//
// The same endpoints/button serve Google Testing and verified
// Production. The Owner switches only the mode recorded here
// after publishing/verifying the Google project; no app rebuild
// and no replacement button. Reconnect only if Google asks.
import {
  ApiError, ok, readBody, cleanString, pick, nowIso, clientIp,
} from "./util.js";
import {
  first, run, getSetting, setSetting, rateLimit,
  featureAllowedForUser, getFeatureStates,
} from "./db.js";
import { requireApprovedUser } from "./auth.js";
import { requireOwner } from "./admin.js";

export const YOUTUBE_FEATURE_KEY = "live-studio";
export const YOUTUBE_SCOPE =
  "https://www.googleapis.com/auth/youtube.force-ssl";
export const YOUTUBE_PACKAGE =
  "com.blindcommunicationworld.bcwtoolspro";

const MODE_SETTING = "youtube_connect_mode";
const CLIENT_ID_SETTING = "youtube_android_client_id";
const TOKENINFO_URL = "https://oauth2.googleapis.com/tokeninfo";
const REVOKE_URL = "https://oauth2.googleapis.com/revoke";
const YT = "https://www.googleapis.com/youtube/v3";
const YT_ALT = "https://youtube.googleapis.com/youtube/v3";

const encoder = new TextEncoder();
const decoder = new TextDecoder();
const b64 = (bytes) => {
  let s = "";
  for (const x of bytes) s += String.fromCharCode(x);
  return btoa(s);
};
const unb64 = (v) => Uint8Array.from(atob(v), (c) => c.charCodeAt(0));

let tablesReady = false;
export async function ensureYouTubeTables(env) {
  if (tablesReady) return;
  await run(env, `CREATE TABLE IF NOT EXISTS youtube_connections (
    user_id TEXT PRIMARY KEY,
    channel_id TEXT NOT NULL,
    channel_title TEXT NOT NULL DEFAULT '',
    channel_handle TEXT NOT NULL DEFAULT '',
    channels_json TEXT NOT NULL DEFAULT '[]',
    access_token_encrypted TEXT NOT NULL DEFAULT '',
    access_token_expires_at TEXT NOT NULL DEFAULT '', 
    scope TEXT NOT NULL DEFAULT '',
    mode_at_connect TEXT NOT NULL DEFAULT 'testing',
    connected_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    last_error_code TEXT NOT NULL DEFAULT ''
  )`);
  await run(env, `CREATE TABLE IF NOT EXISTS youtube_broadcasts (
    broadcast_id TEXT PRIMARY KEY,
    stream_id TEXT NOT NULL DEFAULT '',
    user_id TEXT NOT NULL,
    destination_id TEXT NOT NULL DEFAULT '',
    channel_id TEXT NOT NULL DEFAULT '',
    status TEXT NOT NULL DEFAULT 'prepared',
    title TEXT NOT NULL DEFAULT '',
    privacy TEXT NOT NULL DEFAULT 'public',
    category_id TEXT NOT NULL DEFAULT '',
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    started_at TEXT,
    ended_at TEXT
  )`);
  await run(env, `CREATE INDEX IF NOT EXISTS
    idx_youtube_broadcasts_user
    ON youtube_broadcasts (user_id, created_at)`);
  tablesReady = true;
}

// ---------- encrypted secret storage ----------

async function encryptionKey(env) {
  if (!env.CODE_PEPPER) {
    throw new ApiError(503, "youtube_key_storage_not_configured",
      "YouTube connection storage is not configured on the server yet. "
      + "The Owner must finish the server setup first.");
  }
  const material = await crypto.subtle.importKey(
    "raw", encoder.encode(String(env.CODE_PEPPER)), "HKDF", false,
    ["deriveKey"]);
  return crypto.subtle.deriveKey({
    name: "HKDF", hash: "SHA-256",
    salt: encoder.encode("bcw-tools-pro"),
    info: encoder.encode("youtube-connect-encryption-v1"),
  }, material, { name: "AES-GCM", length: 256 }, false,
  ["encrypt", "decrypt"]);
}

async function encryptSecret(env, value, aad) {
  const iv = crypto.getRandomValues(new Uint8Array(12));
  const data = await crypto.subtle.encrypt({
    name: "AES-GCM", iv,
    additionalData: encoder.encode(aad),
  }, await encryptionKey(env), encoder.encode(value));
  return JSON.stringify({
    v: 1, alg: "AES-GCM", iv: b64(iv),
    data: b64(new Uint8Array(data)),
  });
}

async function decryptSecret(env, raw, aad) {
  if (!raw) return "";
  try {
    const s = JSON.parse(raw);
    const plain = await crypto.subtle.decrypt({
      name: "AES-GCM", iv: unb64(s.iv),
      additionalData: encoder.encode(aad),
    }, await encryptionKey(env), unb64(s.data));
    return decoder.decode(plain);
  } catch {
    console.error("youtube_secret_decrypt_failed");
    return "";
  }
}

// ---------- Owner configuration ----------

function cleanMode(value) {
  return String(value || "").trim().toLowerCase() === "production"
    ? "production" : "testing";
}

async function readConfig(env) {
  const [modeRaw, clientIdRaw] = await Promise.all([
    getSetting(env, MODE_SETTING, "testing").catch(() => "testing"),
    getSetting(env, CLIENT_ID_SETTING, "").catch(() => ""),
  ]);
  const mode = cleanMode(modeRaw);
  const androidClientId = cleanString(clientIdRaw, 300);
  return {
    mode,
    androidClientId,
    // The Android client ID is not a secret and the phone does
    // not need it. It is kept only in Owner settings so the
    // server can prove an access token was issued to BCW's
    // Android OAuth client, not to some other app.
    configured: Boolean(androidClientId && env.CODE_PEPPER),
    keyStorageConfigured: Boolean(env.CODE_PEPPER),
    scope: YOUTUBE_SCOPE,
    packageName: YOUTUBE_PACKAGE,
  };
}

function configOut(config) {
  return {
    mode: config.mode,
    androidClientId: config.androidClientId,
    configured: config.configured,
    keyStorageConfigured: config.keyStorageConfigured,
    scope: config.scope,
    packageName: config.packageName,
    testingWarning: config.mode === "testing"
      ? "Google Testing: only test users added by the Owner in "
        + "Google Cloud can connect. A connection expires about "
        + "7 days after consent and must be reconnected. The "
        + "project allows 100 test users in its whole lifetime; "
        + "removing a test user does not free a slot."
      : "Google Production: use this only after the Google "
        + "project is published and verified. The same Connect "
        + "YouTube channel button keeps working; reconnect only "
        + "if Google asks.",
  };
}

export async function adminGetYouTubeSettings(request, env) {
  await requireOwner(request, env);
  const config = await readConfig(env);
  return ok({
    youtube: configOut(config),
    message: config.configured
      ? "YouTube Connect is configured in " + config.mode
        + " mode. No Web client, client secret or billing is "
        + "needed; Google recognises the Android app by its "
        + "package name and signing certificate."
      : "YouTube Connect needs one last Owner step: paste the "
        + "Android OAuth client ID from Google Cloud Console "
        + "here and tap Save. No Web client, client secret or "
        + "billing is needed.",
  });
}

export async function adminSaveYouTubeSettings(request, env) {
  await requireOwner(request, env);
  await rateLimit(env,
    `admin-youtube-settings:${clientIp(request)}`, 20, 3600);
  const body = await readBody(request);
  const before = await readConfig(env);
  const mode = pick(body, "mode", "youtubeMode");
  if (mode !== undefined) {
    const value = String(mode).trim().toLowerCase();
    if (!["testing", "production"].includes(value)) {
      throw new ApiError(400, "youtube_mode_invalid",
        "Choose Testing or Production.");
    }
    await setSetting(env, MODE_SETTING, value);
  }
  const clientId = pick(body, "androidClientId", "clientId",
    "youtubeAndroidClientId");
  let clientChanged = false;
  if (typeof clientId === "string" && clientId.trim()) {
    const value = clientId.trim();
    if (!/^[A-Za-z0-9._-]+\.apps\.googleusercontent\.com$/
        .test(value) || value.length > 300) {
      throw new ApiError(400, "youtube_client_id_invalid",
        "That does not look like a Google Android OAuth client "
        + "ID. It ends with .apps.googleusercontent.com.");
    }
    clientChanged = value !== before.androidClientId;
    await setSetting(env, CLIENT_ID_SETTING, value);
  }
  const config = await readConfig(env);
  return ok({
    youtube: configOut(config),
    message: (config.configured
      ? "Saved. YouTube Connect is configured in " + config.mode
        + " mode. No client secret is stored anywhere."
      : "Saved, but YouTube Connect is not complete yet. Paste "
        + "the Android OAuth client ID and tap Save.")
      + (clientChanged && before.androidClientId
        ? " The Android client ID changed, so people already "
          + "connected may need to reconnect."
        : ""),
  });
}

// ---------- member gate / connection status ----------

async function requireYouTubeMember(request, env) {
  const { user } = await requireApprovedUser(request, env);
  if (!(await featureAllowedForUser(
      env, YOUTUBE_FEATURE_KEY, user.id))) {
    const states = await getFeatureStates(env);
    throw new ApiError(403, "feature_coming_soon",
      "BCW Live Studio is not open yet. "
      + "BCW Live Studio ابھی کھلا نہیں ہے۔",
      { featureState: states[YOUTUBE_FEATURE_KEY] || "hidden" });
  }
  await ensureYouTubeTables(env);
  return user;
}

async function connectionRow(env, userId) {
  return first(env,
    `SELECT * FROM youtube_connections WHERE user_id = ?`,
    userId);
}

function parseChannels(row) {
  try {
    const list = JSON.parse(row?.channels_json || "[]");
    return Array.isArray(list) ? list : [];
  } catch { return []; }
}

function connectionOut(row, config) {
  if (!row) return null;
  const connectedAt = row.connected_at || "";
  const testingExpiry = row.mode_at_connect === "testing"
      && connectedAt
    ? new Date(Date.parse(connectedAt)
        + 7 * 24 * 60 * 60 * 1000).toISOString() : "";
  return {
    connected: true,
    channelId: row.channel_id,
    channelTitle: row.channel_title || "",
    channelHandle: row.channel_handle || "",
    channels: parseChannels(row),
    modeAtConnect: row.mode_at_connect || "testing",
    connectedAt,
    testingExpiresAtApprox: testingExpiry,
    lastErrorCode: row.last_error_code || "",
    needsReconnect: Boolean(row.last_error_code),
    warning: config.mode === "testing"
      ? "Testing connection: Google expires it about 7 days "
        + "after consent. If Go live says reconnect, tap "
        + "Reconnect YouTube channel and allow again."
      : "",
  };
}

export async function youtubeStatus(request, env) {
  const user = await requireYouTubeMember(request, env);
  const [config, row] = await Promise.all([
    readConfig(env), connectionRow(env, user.id),
  ]);
  return ok({
    configured: config.configured,
    mode: config.mode,
    scope: YOUTUBE_SCOPE,
    connection: connectionOut(row, config),
    testingWarning: config.mode === "testing"
      ? configOut(config).testingWarning : "",
    message: !config.configured
      ? "Connect YouTube channel needs one last Owner setup "
        + "step in BCW Admin. The stream-key destination still "
        + "works."
      : row
        ? "Connected to " + (row.channel_title || "your YouTube channel") + "."
        : "Not connected yet. Tap Connect YouTube channel and "
          + "choose the Google or Brand Account that owns the "
          + "channel.",
  });
}

// ---------- Google HTTP helpers ----------

function googleError(data, fallback) {
  const err = data && typeof data === "object" ? data.error : null;
  if (typeof err === "string") return { code: err, message: data.error_description || fallback };
  const firstErr = err && Array.isArray(err.errors)
    ? err.errors[0] : null;
  return {
    code: String(firstErr?.reason || err?.status || "google_error"),
    message: String(err?.message || fallback),
  };
}

async function googleJson(url, options = {}) {
  let response;
  try {
    response = await fetch(url, options);
  } catch {
    throw new ApiError(502, "youtube_network_failed",
      "YouTube could not be reached. Check the internet and try again.");
  }
  const text = await response.text().catch(() => "");
  let data = {};
  try { data = text ? JSON.parse(text) : {}; } catch { data = {}; }
  return { response, data };
}

function plainGoogleMessage(code, fallback) {
  const known = {
    invalid_grant: "Your YouTube connection has expired or was "
      + "revoked. Tap Reconnect YouTube channel and allow again. "
      + "In Google Testing this happens about every 7 days.",
    access_denied: "Google permission was not allowed. If "
      + "Google said access is blocked or only test users can "
      + "continue, this Gmail is not in the Owner's Google "
      + "test list yet. Ask the Owner to add this Gmail, tap "
      + "Connect YouTube channel again and allow the YouTube "
      + "permission, or use Add YouTube stream key instead.",
    insufficientPermissions: "This YouTube channel is not allowed "
      + "to go live through BCW yet. Check that live streaming is "
      + "enabled for the channel in YouTube Studio.",
    insufficientLivePermissions: "This YouTube channel is not "
      + "allowed to go live yet. Enable live streaming for the "
      + "channel in YouTube Studio, wait until YouTube says it "
      + "is ready, then try again.",
    livePermissionBlocked: "YouTube has blocked live streaming "
      + "for this channel. Check the channel status in YouTube Studio.",
    liveStreamingNotEnabled: "Live streaming is not enabled for "
      + "this YouTube channel yet. Enable it in YouTube Studio "
      + "and wait until YouTube says it is ready.",
    quotaExceeded: "YouTube's daily API limit for BCW has been "
      + "reached. Try again later, or use a stream-key destination.",
    rateLimitExceeded: "YouTube asked BCW to slow down. Wait a "
      + "little and try again.",
    backendError: "YouTube had a temporary problem. Try again.",
  };
  return known[code] || fallback;
}

async function validateAccessToken(env, config, accessToken) {
  const token = cleanString(accessToken, 4000);
  if (!token) {
    throw new ApiError(401, "youtube_reconnect_needed",
      "Your YouTube connection needs a fresh Google permission. "
      + "Tap Reconnect YouTube channel and allow again. In "
      + "Google Testing this happens about every 7 days.");
  }
  const { response, data } = await googleJson(TOKENINFO_URL, {
    method: "POST",
    headers: { "content-type":
      "application/x-www-form-urlencoded" },
    body: new URLSearchParams({ access_token: token }).toString(),
  });
  const expiresIn = Number(data.expires_in || 0);
  const scopes = String(data.scope || "").split(/\s+/);
  const issuedTo = String(data.azp || data.aud
    || data.issued_to || data.audience || "");
  if (!response.ok || !expiresIn || expiresIn <= 0) {
    throw new ApiError(401, "youtube_reconnect_needed",
      "Your YouTube connection has expired or was revoked. Tap "
      + "Reconnect YouTube channel and allow again. In Google "
      + "Testing this happens about every 7 days.");
  }
  if (!scopes.includes(YOUTUBE_SCOPE)) {
    throw new ApiError(403, "youtube_scope_missing",
      "The YouTube permission BCW needs was not allowed. Tap "
      + "Reconnect YouTube channel and allow the YouTube "
      + "permission.");
  }
  if (!config.androidClientId
      || issuedTo !== config.androidClientId) {
    throw new ApiError(403, "youtube_client_mismatch",
      "Google issued this permission to a different app client. "
      + "The Owner must check the Android OAuth client ID in "
      + "BCW Admin YouTube Connect settings.");
  }
  return {
    accessToken: token,
    scope: scopes.join(" "),
    expiresAt: new Date(Date.now()
      + Math.max(0, expiresIn - 60) * 1000).toISOString(),
  };
}

async function storeAccessToken(env, userId, validated) {
  await run(env,
    `UPDATE youtube_connections
        SET access_token_encrypted = ?,
            access_token_expires_at = ?,
            scope = ?, updated_at = ?, last_error_code = ''
      WHERE user_id = ?`,
    await encryptSecret(env, validated.accessToken,
      "youtube-access:" + userId),
    validated.expiresAt, validated.scope, nowIso(), userId);
}

async function youtubeApi(accessToken, url, options = {}) {
  const { response, data } = await googleJson(url, {
    ...options,
    headers: {
      authorization: "Bearer " + accessToken,
      "content-type": "application/json",
      ...(options.headers || {}),
    },
  });
  if (!response.ok) {
    const err = googleError(data, "YouTube request failed.");
    const status = response.status === 401 ? 401
      : response.status === 403 ? 403 : 502;
    throw new ApiError(status, "youtube_" + err.code,
      plainGoogleMessage(err.code,
        "YouTube could not complete this. Check the channel in "
        + "YouTube Studio, then try again."));
  }
  return data;
}

async function fetchChannels(accessToken) {
  const data = await youtubeApi(accessToken,
    YT_ALT + "/channels?part=id,snippet,status&mine=true");
  const items = Array.isArray(data.items) ? data.items : [];
  return items.map((item) => ({
    channelId: String(item.id || ""),
    title: String(item.snippet?.title || ""),
    handle: String(item.snippet?.customUrl || ""),
    longUploadsStatus: String(
      item.status?.longUploadsStatus || ""),
  })).filter((c) => c.channelId);
}

/** Fresh token supplied by the phone wins; otherwise use the
 *  encrypted stored token while it is still valid. There is no
 *  refresh token in the no-secret Android flow, so an expired
 *  stored token asks the phone to authorize again. */
async function accessTokenFor(env, userId, suppliedToken = "") {
  const [config, row] = await Promise.all([
    readConfig(env), connectionRow(env, userId),
  ]);
  if (!config.configured) {
    throw new ApiError(503, "youtube_not_configured",
      "Connect YouTube channel needs one last Owner setup step "
      + "in BCW Admin. The stream-key destination still works.");
  }
  if (!row) {
    throw new ApiError(409, "youtube_not_connected",
      "Connect your YouTube channel first, then go live.");
  }
  try {
    if (suppliedToken) {
      const validated = await validateAccessToken(
        env, config, suppliedToken);
      const channels = await fetchChannels(validated.accessToken);
      if (!channels.some((c) => c.channelId === row.channel_id)) {
        throw new ApiError(409, "youtube_channel_choice_needed",
          "That Google account does not own the connected "
          + "channel. Tap Reconnect YouTube channel and choose "
          + "the Google or Brand Account that owns it.");
      }
      await storeAccessToken(env, userId, validated);
      return { config, row, accessToken: validated.accessToken };
    }
    const expiresAt = Date.parse(row.access_token_expires_at || "");
    if (!expiresAt || expiresAt <= Date.now()) {
      throw new ApiError(401, "youtube_reconnect_needed",
        "Your YouTube connection needs a fresh Google "
        + "permission. Tap Reconnect YouTube channel and allow "
        + "again. In Google Testing this happens about every "
        + "7 days.");
    }
    const accessToken = await decryptSecret(env,
      row.access_token_encrypted, "youtube-access:" + userId);
    if (!accessToken) {
      throw new ApiError(401, "youtube_reconnect_needed",
        "Your saved YouTube connection cannot be opened. Tap "
        + "Reconnect YouTube channel and allow again.");
    }
    if (row.last_error_code) {
      await run(env,
        `UPDATE youtube_connections
            SET last_error_code = '', updated_at = ?
          WHERE user_id = ?`, nowIso(), userId);
    }
    return { config, row, accessToken };
  } catch (err) {
    const code = err instanceof ApiError ? err.code : "youtube_error";
    await run(env,
      `UPDATE youtube_connections
          SET last_error_code = ?, updated_at = ?
        WHERE user_id = ?`, code, nowIso(), userId).catch(() => {});
    throw err;
  }
}

// ---------- connect / disconnect ----------

export async function youtubeConnect(request, env) {
  const user = await requireYouTubeMember(request, env);
  await rateLimit(env, `youtube-connect:${user.id}`, 10, 3600);
  const body = await readBody(request, 20000);
  const suppliedToken = cleanString(
    pick(body, "accessToken", "googleAccessToken"), 4000);
  if (!suppliedToken) {
    throw new ApiError(400, "youtube_token_missing",
      "Google did not return permission. Tap Connect YouTube "
      + "channel and try again.");
  }
  const config = await readConfig(env);
  if (!config.configured) {
    throw new ApiError(503, "youtube_not_configured",
      "Connect YouTube channel needs one last Owner setup step "
      + "in BCW Admin. The stream-key destination still works.");
  }
  const validated = await validateAccessToken(
    env, config, suppliedToken);
  const channels = await fetchChannels(validated.accessToken);
  if (!channels.length) {
    throw new ApiError(409, "youtube_channel_missing",
      "No YouTube channel was found for that Google account. "
      + "Choose the Google or Brand Account that owns the "
      + "channel, or create the channel in YouTube first.");
  }
  const channel = channels[0];
  const now = nowIso();
  await run(env,
    `INSERT INTO youtube_connections
       (user_id, channel_id, channel_title, channel_handle,
        channels_json, access_token_encrypted,
        access_token_expires_at, scope,
        mode_at_connect, connected_at, updated_at, last_error_code)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, '')
     ON CONFLICT(user_id) DO UPDATE SET
       channel_id = excluded.channel_id,
       channel_title = excluded.channel_title,
       channel_handle = excluded.channel_handle,
       channels_json = excluded.channels_json,
       access_token_encrypted =
         excluded.access_token_encrypted,
       access_token_expires_at =
         excluded.access_token_expires_at,
       scope = excluded.scope,
       mode_at_connect = excluded.mode_at_connect,
       connected_at = excluded.connected_at,
       updated_at = excluded.updated_at,
       last_error_code = ''`,
    user.id, channel.channelId, channel.title, channel.handle,
    JSON.stringify(channels),
    await encryptSecret(env, validated.accessToken,
      "youtube-access:" + user.id),
    validated.expiresAt, validated.scope, config.mode, now, now);
  const row = await connectionRow(env, user.id);
  return ok({
    configured: true,
    mode: config.mode,
    connection: connectionOut(row, config),
    channels,
    message: "Connected to " + (channel.title || "your YouTube channel")
      + ". Title, description, privacy and category set in BCW "
      + "will be used for the next live. "
      + (config.mode === "testing"
        ? "Testing connection: Google expires it about 7 days "
          + "after consent, then reconnect."
        : ""),
  });
}

export async function youtubeDisconnect(request, env) {
  const user = await requireYouTubeMember(request, env);
  await rateLimit(env, `youtube-disconnect:${user.id}`, 20, 3600);
  const row = await connectionRow(env, user.id);
  if (row) {
    const accessToken = await decryptSecret(env,
      row.access_token_encrypted, "youtube-access:" + user.id);
    if (accessToken) {
      // Best effort revoke at Google; local deletion happens even
      // if Google is unreachable, so Disconnect always disconnects.
      await googleJson(REVOKE_URL, {
        method: "POST",
        headers: { "content-type":
          "application/x-www-form-urlencoded" },
        body: new URLSearchParams({
          token: accessToken,
        }).toString(),
      }).catch(() => null);
    }
    await run(env,
      `DELETE FROM youtube_connections WHERE user_id = ?`,
      user.id);
  }
  return ok({
    disconnected: true,
    message: "YouTube channel disconnected. BCW can no longer "
      + "create a live on that channel until you connect again. "
      + "Stream-key destinations were not changed.",
  });
}

// ---------- categories ----------

export const YOUTUBE_FALLBACK_CATEGORIES = [
  ["24", "Entertainment"], ["22", "People & Blogs"],
  ["27", "Education"], ["28", "Science & Technology"],
  ["25", "News & Politics"], ["17", "Sports"],
  ["10", "Music"], ["20", "Gaming"], ["23", "Comedy"],
  ["26", "Howto & Style"], ["19", "Travel & Events"],
  ["1", "Film & Animation"], ["2", "Autos & Vehicles"],
  ["15", "Pets & Animals"], ["29", "Nonprofits & Activism"],
].map(([id, title]) => ({ id, title }));

let categoryCache = { at: 0, region: "", categories: null };

export async function youtubeCategories(request, env, url) {
  const user = await requireYouTubeMember(request, env);
  await rateLimit(env, `youtube-categories:${user.id}`, 60, 3600);
  const region = cleanString(
    url?.searchParams?.get("regionCode") || "PK", 2)
    .toUpperCase() || "PK";
  if (categoryCache.categories
      && categoryCache.region === region
      && Date.now() - categoryCache.at < 24 * 60 * 60 * 1000) {
    return ok({ categories: categoryCache.categories,
      source: "youtube" });
  }
  const row = await connectionRow(env, user.id);
  if (!row) {
    return ok({ categories: YOUTUBE_FALLBACK_CATEGORIES,
      source: "fallback" });
  }
  try {
    const { accessToken } = await accessTokenFor(env, user.id);
    const data = await youtubeApi(accessToken,
      YT_ALT + "/videoCategories?part=snippet&regionCode="
      + encodeURIComponent(region));
    const categories = (Array.isArray(data.items)
      ? data.items : [])
      .filter((item) => item.snippet?.assignable)
      .map((item) => ({
        id: String(item.id || ""),
        title: String(item.snippet?.title || ""),
      }))
      .filter((c) => c.id && c.title);
    if (categories.length) {
      categoryCache = { at: Date.now(), region, categories };
      return ok({ categories, source: "youtube" });
    }
  } catch { /* honest fallback below */ }
  return ok({ categories: YOUTUBE_FALLBACK_CATEGORIES,
    source: "fallback" });
}

// ---------- broadcast prepare / start / stop ----------

function cleanPrivacy(value) {
  const v = String(value || "public").trim().toLowerCase();
  return ["public", "unlisted", "private"].includes(v)
    ? v : null;
}

function resolutionWords(height) {
  const h = Math.round(Number(height) || 720);
  if (h >= 2160) return "2160p";
  if (h >= 1440) return "1440p";
  if (h >= 1080) return "1080p";
  if (h >= 720) return "720p";
  if (h >= 480) return "480p";
  if (h >= 360) return "360p";
  if (h >= 240) return "240p";
  return "144p";
}

async function deleteQuiet(accessToken, url) {
  await googleJson(url, {
    method: "DELETE",
    headers: { authorization: "Bearer " + accessToken },
  }).catch(() => null);
}

export async function youtubePrepareBroadcast(request, env) {
  const user = await requireYouTubeMember(request, env);
  await rateLimit(env, `youtube-prepare:${user.id}`, 20, 3600);
  const body = await readBody(request, 30000);
  const title = cleanString(pick(body, "title"), 100);
  const description = String(pick(body, "description") ?? "")
    .slice(0, 5000);
  const privacy = cleanPrivacy(pick(body, "privacy"));
  const categoryId = cleanString(
    pick(body, "categoryId", "category"), 20);
  const destinationId = cleanString(
    pick(body, "destinationId"), 100);
  const selectedChannelId = cleanString(
    pick(body, "channelId"), 100);
  if (!title) {
    throw new ApiError(400, "youtube_title_required",
      "Write a stream title for YouTube first.");
  }
  if (!privacy) {
    throw new ApiError(400, "youtube_privacy_invalid",
      "Choose Public, Unlisted or Private for YouTube.");
  }
  if (categoryId && !/^\d+$/.test(categoryId)) {
    throw new ApiError(400, "youtube_category_invalid",
      "Choose a YouTube category from the list.");
  }
  const { row, accessToken } = await accessTokenFor(env, user.id,
    cleanString(pick(body, "accessToken"), 4000));
  if (selectedChannelId
      && selectedChannelId !== row.channel_id) {
    throw new ApiError(409, "youtube_channel_choice_needed",
      "That channel is not the Google or Brand Account currently "
      + "connected. Tap Reconnect YouTube channel and choose "
      + "that account in Google's account chooser.");
  }
  let broadcastId = "";
  let streamId = "";
  try {
    const broadcast = await youtubeApi(accessToken,
      YT + "/liveBroadcasts?part=snippet,status,contentDetails", {
        method: "POST",
        body: JSON.stringify({
          snippet: {
            title,
            description,
            scheduledStartTime: new Date().toISOString(),
            ...(categoryId ? { categoryId } : {}),
          },
          status: { privacyStatus: privacy },
          contentDetails: {
            enableAutoStart: false,
            enableAutoStop: false,
            enableDvr: true,
            recordFromStart: true,
            monitorStream: {
              enableMonitorStream: false,
              broadcastStreamDelayMs: 0,
            },
          },
        }),
      });
    broadcastId = String(broadcast.id || "");
    if (!broadcastId) throw new Error("broadcast id missing");
    const stream = await youtubeApi(accessToken,
      YT + "/liveStreams?part=snippet,cdn,contentDetails", {
        method: "POST",
        body: JSON.stringify({
          snippet: { title, description },
          cdn: {
            ingestionType: "rtmp",
            resolution: resolutionWords(body.height),
            frameRate: Number(body.fps) >= 50
              ? "60fps" : "30fps",
          },
          contentDetails: { isReusable: false },
        }),
      });
    streamId = String(stream.id || "");
    const ingestion = stream.cdn?.ingestionInfo || {};
    const ingestionAddress = String(
      ingestion.rtmpsIngestionAddress
      || ingestion.ingestionAddress || "");
    const streamName = String(ingestion.streamName || "");
    if (!streamId || !ingestionAddress || !streamName) {
      throw new ApiError(502, "youtube_ingestion_missing",
        "YouTube did not give BCW a place to send this live. "
        + "Try again, or use a stream-key destination.");
    }
    await youtubeApi(accessToken,
      YT + "/liveBroadcasts/bind?id="
      + encodeURIComponent(broadcastId)
      + "&streamId=" + encodeURIComponent(streamId)
      + "&part=id,snippet,contentDetails,status",
      { method: "POST" });
    const now = nowIso();
    await run(env,
      `INSERT INTO youtube_broadcasts
         (broadcast_id, stream_id, user_id, destination_id,
          channel_id, status, title, privacy, category_id,
          created_at, updated_at)
       VALUES (?, ?, ?, ?, ?, 'prepared', ?, ?, ?, ?, ?)
       ON CONFLICT(broadcast_id) DO UPDATE SET
         stream_id = excluded.stream_id,
         status = 'prepared', updated_at = excluded.updated_at`,
      broadcastId, streamId, user.id, destinationId,
      row.channel_id, title, privacy, categoryId, now, now);
    return ok({
      broadcastId,
      streamId,
      channelId: row.channel_id,
      channelTitle: row.channel_title || "",
      // Returned once to the authenticated phone for immediate
      // RTMP publishing. Never stored in D1 or logged.
      ingestionAddress,
      streamName,
      watchUrl: "https://www.youtube.com/watch?v="
        + encodeURIComponent(broadcastId),
      message: "YouTube live created for "
        + (row.channel_title || "your channel")
        + ". BCW is starting the stream now.",
    });
  } catch (err) {
    if (broadcastId) {
      await deleteQuiet(accessToken,
        YT + "/liveBroadcasts?id="
        + encodeURIComponent(broadcastId));
    }
    if (streamId) {
      await deleteQuiet(accessToken,
        YT + "/liveStreams?id="
        + encodeURIComponent(streamId));
    }
    throw err;
  }
}

async function ownedBroadcast(env, userId, broadcastId) {
  const row = await first(env,
    `SELECT * FROM youtube_broadcasts
      WHERE broadcast_id = ? AND user_id = ?`,
    broadcastId, userId);
  if (!row) {
    throw new ApiError(404, "youtube_broadcast_not_found",
      "This YouTube live was not found for your account.");
  }
  return row;
}

const sleep = (ms) => new Promise((resolve) =>
  setTimeout(resolve, ms));

export async function youtubeStartBroadcast(request, env) {
  const user = await requireYouTubeMember(request, env);
  await rateLimit(env, `youtube-start:${user.id}`, 60, 3600);
  const body = await readBody(request, 10000);
  const broadcastId = cleanString(pick(body, "broadcastId"), 100);
  if (!broadcastId) {
    throw new ApiError(400, "youtube_broadcast_required",
      "No YouTube live was given to start.");
  }
  const row = await ownedBroadcast(env, user.id, broadcastId);
  if (row.status === "live") {
    return ok({ broadcastId, status: "live",
      message: "YouTube live is already live." });
  }
  if (row.status === "complete") {
    throw new ApiError(409, "youtube_broadcast_complete",
      "This YouTube live has already ended. Go live again to "
      + "create a new one.");
  }
  const { accessToken } = await accessTokenFor(env, user.id,
    cleanString(pick(body, "accessToken"), 4000));
  const streamData = await youtubeApi(accessToken,
    YT + "/liveStreams?part=id,status&id="
    + encodeURIComponent(row.stream_id));
  const streamStatus = String(
    streamData.items?.[0]?.status?.streamStatus || "");
  if (streamStatus !== "active") {
    throw new ApiError(409, "youtube_stream_not_active",
      "YouTube has not received the stream yet. BCW will keep "
      + "trying for a short time.",
      { retryable: true, streamStatus });
  }
  const transitioned = await youtubeApi(accessToken,
    YT + "/liveBroadcasts/transition?broadcastStatus=live&id="
    + encodeURIComponent(broadcastId) + "&part=id,status",
    { method: "POST" });
  let life = String(
    transitioned.status?.lifeCycleStatus || "liveStarting");
  for (let i = 0; i < 5
      && !["live", "complete", "revoked"].includes(life); i++) {
    await sleep(1000);
    const data = await youtubeApi(accessToken,
      YT_ALT + "/liveBroadcasts?part=id,status&id="
      + encodeURIComponent(broadcastId)).catch(() => null);
    life = String(data?.items?.[0]?.status?.lifeCycleStatus
      || life);
  }
  const now = nowIso();
  await run(env,
    `UPDATE youtube_broadcasts
        SET status = ?, started_at = COALESCE(started_at, ?),
            updated_at = ?
      WHERE broadcast_id = ? AND user_id = ?`,
    life === "live" ? "live" : "starting", now, now,
    broadcastId, user.id);
  return ok({
    broadcastId,
    status: life,
    watchUrl: "https://www.youtube.com/watch?v="
      + encodeURIComponent(broadcastId),
    message: life === "live"
      ? "YouTube live is now live."
      : "YouTube is starting the live. It can take a few seconds.",
  });
}

export async function youtubeStopBroadcast(request, env) {
  const user = await requireYouTubeMember(request, env);
  await rateLimit(env, `youtube-stop:${user.id}`, 60, 3600);
  const body = await readBody(request, 10000);
  const broadcastId = cleanString(pick(body, "broadcastId"), 100);
  if (!broadcastId) {
    throw new ApiError(400, "youtube_broadcast_required",
      "No YouTube live was given to stop.");
  }
  const row = await ownedBroadcast(env, user.id, broadcastId);
  if (row.status === "complete") {
    return ok({ broadcastId, status: "complete",
      message: "YouTube live has already ended." });
  }
  const { accessToken } = await accessTokenFor(env, user.id,
    cleanString(pick(body, "accessToken"), 4000));
  try {
    await youtubeApi(accessToken,
      YT + "/liveBroadcasts/transition?broadcastStatus=complete&id="
      + encodeURIComponent(broadcastId) + "&part=id,status",
      { method: "POST" });
  } catch (err) {
    // A prepared broadcast that never received video may not be
    // transitionable. Delete it so no empty scheduled live is
    // left behind; if that also fails, surface the real error.
    if (row.status === "prepared" || row.status === "starting") {
      const deleted = await googleJson(
        YT + "/liveBroadcasts?id="
        + encodeURIComponent(broadcastId), {
          method: "DELETE",
          headers: { authorization: "Bearer " + accessToken },
        }).catch(() => null);
      if (!deleted || !deleted.response.ok) throw err;
    } else {
      throw err;
    }
  }
  const now = nowIso();
  await run(env,
    `UPDATE youtube_broadcasts
        SET status = 'complete', ended_at = ?, updated_at = ?
      WHERE broadcast_id = ? AND user_id = ?`,
    now, now, broadcastId, user.id);
  return ok({
    broadcastId,
    status: "complete",
    message: "YouTube live ended. The same connection and "
      + "destination settings are saved for the next stream.",
  });
}

// ---------- live comments (connected channel only) ----------
// A stream key alone gives BCW no way to read comments: only a
// connected YouTube channel (OAuth, youtube.force-ssl) can read
// the live chat of its own broadcast. The phone polls with the
// pageToken; comments return oldest first so new ones append at
// the bottom of the swipe list. Quota: liveChatMessages.list is
// a small read; pollingIntervalMillis from YouTube is honoured
// by the phone (never faster than 5 seconds there).
export function liveCommentsOut(data) {
  const items = Array.isArray(data?.items) ? data.items : [];
  const comments = items.map((item) => ({
    id: String(item.id || ""),
    author: String(
      item.authorDetails?.displayName || "Viewer"),
    message: String(
      item.snippet?.displayMessage
      || item.snippet?.textMessageDetails?.messageText || ""),
    publishedAt: String(item.snippet?.publishedAt || ""),
    isOwner: Boolean(item.authorDetails?.isChatOwner),
    isModerator: Boolean(item.authorDetails?.isChatModerator),
  })).filter((c) => c.id && c.message);
  comments.sort((a, b) =>
    a.publishedAt.localeCompare(b.publishedAt));
  return {
    comments,
    nextPageToken: String(data?.nextPageToken || ""),
    pollingIntervalMillis:
      Math.max(5000, Number(data?.pollingIntervalMillis) || 5000),
  };
}

export async function youtubeLiveComments(request, env) {
  const user = await requireYouTubeMember(request, env);
  await rateLimit(env, `youtube-comments:${user.id}`, 600, 3600);
  const body = await readBody(request, 10000);
  let broadcastId = cleanString(pick(body, "broadcastId"), 100);
  const pageToken = cleanString(pick(body, "pageToken"), 500);
  if (!broadcastId) {
    const row = await first(env,
      `SELECT broadcast_id FROM youtube_broadcasts
        WHERE user_id = ? AND status IN ('live','starting')
        ORDER BY created_at DESC LIMIT 1`, user.id);
    broadcastId = row?.broadcast_id || "";
  }
  if (!broadcastId) {
    throw new ApiError(409, "youtube_no_live_broadcast",
      "No connected YouTube live is running, so there are no "
      + "comments to read. Live comments work only with a "
      + "connected YouTube channel; a stream key alone cannot "
      + "read comments.");
  }
  await ownedBroadcast(env, user.id, broadcastId);
  const { accessToken } = await accessTokenFor(env, user.id,
    cleanString(pick(body, "accessToken"), 4000));
  const broadcast = await youtubeApi(accessToken,
    YT + "/liveBroadcasts?part=snippet&id="
    + encodeURIComponent(broadcastId));
  const liveChatId = String(
    broadcast.items?.[0]?.snippet?.liveChatId || "");
  if (!liveChatId) {
    return ok({
      broadcastId, comments: [], viewerCount: null,
      nextPageToken: pageToken,
      pollingIntervalMillis: 10000,
      message: "YouTube has not opened live chat for this "
        + "stream yet. Comments will appear here when it does.",
    });
  }
  // Live viewers (owner 2026-12-29 evening): concurrent
  // viewers from the broadcast video, best-effort; null
  // when YouTube does not give a count yet.
  let viewerCount = null;
  try {
    const video = await youtubeApi(accessToken,
      YT + "/videos?part=liveStreamingDetails&id="
      + encodeURIComponent(broadcastId));
    const raw = video.items?.[0]?.liveStreamingDetails
      ?.concurrentViewers;
    if (raw !== undefined && raw !== null && raw !== "") {
      const n = Number(raw);
      if (Number.isFinite(n)) viewerCount = n;
    }
  } catch { viewerCount = null; }
  const data = await youtubeApi(accessToken,
    YT + "/liveChat/messages?part=snippet,authorDetails"
    + "&liveChatId=" + encodeURIComponent(liveChatId)
    + "&maxResults=200"
    + (pageToken
      ? "&pageToken=" + encodeURIComponent(pageToken) : ""));
  return ok({ broadcastId, viewerCount,
    ...liveCommentsOut(data) });
}
