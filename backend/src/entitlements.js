// Server-side entitlements (owner security order 2026-12-21).
//
// If a BCW feature ever becomes paid, or opens after watching
// an ad, the phone must never be the thing that decides: a
// modified app could simply claim "paid" or "ad watched".
// The rule for every such feature, now and later:
//
//   1. The server records the entitlement (this table) only
//      after the server itself has proof: a payment verified
//      with the payment provider, an ad reward verified with
//      the ad network, or the Owner granting it in BCW Admin.
//      Nothing the phone sends is proof by itself.
//   2. Every server route for that feature calls
//      assertEntitlement() before doing anything. Deny by
//      default: no row, an expired row, or a revoked row all
//      refuse, whatever the app claims.
//   3. A feature that must work offline ships its content in
//      a sealed pack (like ProtectedSounds) and the server
//      hands the opening key only to an entitled account;
//      the key is never inside the APK. Without the server
//      key the pack stays shut on a modified phone too.
//   4. Owner and Admin-tagged members pass for testing, the
//      same as feature control; ordinary members do not.
//
// No paid or ad feature exists yet; this is the checked
// foundation they must be built on, with tests, so the safe
// path is the only path when the day comes.
import { all, first, run, adminTaggedRole } from "./db.js";
import { ApiError, cleanString, nowIso } from "./util.js";

let ready = false;

export async function ensureEntitlementTables(env) {
  if (ready) return;
  await run(env, `CREATE TABLE IF NOT EXISTS user_entitlements (
    user_id TEXT NOT NULL,
    entitlement_key TEXT NOT NULL,
    source TEXT NOT NULL DEFAULT 'owner',
    granted_at TEXT NOT NULL,
    expires_at TEXT,
    revoked_at TEXT,
    PRIMARY KEY (user_id, entitlement_key)
  )`);
  ready = true;
}

export function cleanEntitlementKey(value) {
  const key = cleanString(value, 80).toLowerCase();
  if (!/^[a-z0-9][a-z0-9:_-]*$/.test(key)) {
    throw new ApiError(400, "entitlement_key_invalid",
      "That feature name is not valid.");
  }
  return key;
}

/** Grant (or renew) one entitlement. Server-side callers only:
 *  verified payment, verified ad reward, or Owner grant. */
export async function grantEntitlement(env, userId, key,
    { source = "owner", expiresAt = null } = {}) {
  await ensureEntitlementTables(env);
  const cleanKey = cleanEntitlementKey(key);
  await run(env,
    `INSERT INTO user_entitlements
       (user_id, entitlement_key, source, granted_at,
        expires_at, revoked_at)
     VALUES (?, ?, ?, ?, ?, NULL)
     ON CONFLICT(user_id, entitlement_key) DO UPDATE SET
       source = excluded.source,
       granted_at = excluded.granted_at,
       expires_at = excluded.expires_at,
       revoked_at = NULL`,
    userId, cleanKey, cleanString(source, 40) || "owner",
    nowIso(), expiresAt || null);
  return entitlementState(env, userId, cleanKey);
}

export async function revokeEntitlement(env, userId, key) {
  await ensureEntitlementTables(env);
  await run(env,
    `UPDATE user_entitlements SET revoked_at = ?
      WHERE user_id = ? AND entitlement_key = ?`,
    nowIso(), userId, cleanEntitlementKey(key));
  return entitlementState(env, userId, key);
}

/** { entitled, source, expiresAt } from the server record. */
export async function entitlementState(env, userId, key) {
  await ensureEntitlementTables(env);
  const cleanKey = cleanEntitlementKey(key);
  if (await adminTaggedRole(env, userId)) {
    return { entitled: true, source: "admin-testing",
      expiresAt: null };
  }
  const row = await first(env,
    `SELECT source, expires_at, revoked_at
       FROM user_entitlements
      WHERE user_id = ? AND entitlement_key = ?`,
    userId, cleanKey);
  if (!row || row.revoked_at) {
    return { entitled: false, source: null, expiresAt: null };
  }
  if (row.expires_at && row.expires_at <= nowIso()) {
    return { entitled: false, source: row.source,
      expiresAt: row.expires_at };
  }
  return { entitled: true, source: row.source,
    expiresAt: row.expires_at || null };
}

/**
 * The gate every paid / ad-unlocked server route must call.
 * Throws unless the server record says this member is
 * entitled right now. The app claiming anything changes
 * nothing here.
 */
export async function assertEntitlement(env, userId, key,
    label = "This feature") {
  const state = await entitlementState(env, userId, key);
  if (!state.entitled) {
    throw new ApiError(403, "entitlement_required",
      `${label} is not open on your account yet. `
      + "یہ سہولت ابھی آپ کے اکاؤنٹ پر کھلی نہیں ہے۔");
  }
  return state;
}

/** All entitlement keys currently open for one member. */
export async function entitledKeys(env, userId) {
  await ensureEntitlementTables(env);
  const rows = await all(env,
    `SELECT entitlement_key FROM user_entitlements
      WHERE user_id = ? AND revoked_at IS NULL
        AND (expires_at IS NULL OR expires_at > ?)`,
    userId, nowIso());
  return rows.map((r) => r.entitlement_key);
}
