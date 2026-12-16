// D1 access helpers. The binding must be named DB (see wrangler.toml).
import { ApiError, nowIso, randomToken, sha256Hex, buildSearchText, companyFromModel } from "./util.js";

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

// ---------- Users ----------

export function userSearchFields(u) {
  return [
    u.id, u.name, u.email, u.whatsapp, u.status,
    u.device_id, u.device_name, u.device_company, u.os, u.os_version,
    u.app_version, u.language, u.last_city, u.last_region, u.last_country,
  ];
}

export async function refreshSearchText(env, user) {
  await run(env, "UPDATE users SET search_text = ? WHERE id = ?",
    buildSearchText(userSearchFields(user)), user.id);
}

/** Shape returned to clients. Never includes password_hash or search_text. */
export function publicUser(u) {
  if (!u) return null;
  return {
    id: u.id,
    name: u.name,
    email: u.email,
    whatsapp: u.whatsapp,
    status: u.status,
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
    location: {
      city: u.last_city || "", region: u.last_region || "",
      country: u.last_country || "", timezone: u.location_timezone || "",
      updatedAt: u.location_updated_at || null,
    },
    device: {
      company: u.device_company || companyFromModel(u.device_name), model: u.device_name || "",
      os: u.os || "", osVersion: u.os_version || "",
      language: u.language || "",
    },
    approvedAt: u.approved_at || null,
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
  await run(
    env,
    `INSERT INTO rate_limits (key, window_start, count) VALUES (?, ?, 1)
     ON CONFLICT(key, window_start) DO UPDATE SET count = count + 1`,
    key, windowStart,
  );
  const row = await first(
    env, "SELECT count FROM rate_limits WHERE key = ? AND window_start = ?", key, windowStart);
  // Opportunistic cleanup of old windows for this key.
  await run(env, "DELETE FROM rate_limits WHERE key = ? AND window_start < ?",
    key, windowStart - windowSeconds);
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
