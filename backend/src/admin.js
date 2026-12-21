// Admin team: ONE owner (created by the one-time setup) plus team admins
// the owner adds inside BCW Admin. Every team admin has per-permission
// rights the owner sets at creation and can edit later (checkboxes in
// Admin team). The owner always has every permission and can never be
// restricted, disabled, demoted or removed. Permissions are enforced
// here on the server on every endpoint, never only by hiding UI.
// Also: login, recovery-key reset, stats, user categories/search,
// approve/block/unblock, visits, settings, test email, OTA publishing.
import {
  ApiError, ok, readBody, normalizeEmail, isValidEmail, cleanString, pick,
  nowIso, pakistanDate, hashPassword, verifyPassword, validatePassword,
  validateRecoveryKey, clientIp, bearerToken, normalizeSearch, timingSafeEqual, sha256Hex,
  exactSubstringMatch,
} from "./util.js";
import {
  all, first, run, publicUser, getUserById, createSession, getSession,
  deleteUserSessions, rateLimit, logSecurityEvent, getSetting, setSetting,
  getJsonSetting, getBoolSetting, getSettingsMap, ensureUsersGenderColumn,
  ensureUsersApprovalBlockedColumn, ensureUsersProfileColumns,
  ensureUsersEmailVerifiedColumn,
  getCommunityModes, normalizeCommunityMode, COMMUNITY_MODES,
  getFeatureStates, setFeatureStates, FEATURE_KEYS, FEATURE_STATES,
  getFeatureTesterAccess, setFeatureTesterAccess,
  ADMIN_USER_ID, ADMIN_SESSION_DAYS, userSearchFields,
} from "./db.js";
import { buildSearchText } from "./util.js";
import {
  resolveCountry, countryFields, countrySearchSql,
} from "./country.js";
import { emailStatus, emailDiagnostics, saveBrevoApiKey, saveSenderEmail, sendTestEmail, sendEmail } from "./email.js";
import {
  presenceOut, touchAdminPresence, ensurePresenceColumns,
} from "./presence.js";
import {
  notifyUserApproval, notifyAppUpdate, notifyTestUpdateToUser, schedulePush, pushStatus,
} from "./push.js";

function adminEmail(env) {
  return normalizeEmail(env.ADMIN_EMAIL || "");
}

// ---------- Per-admin permission rights ----------
// Stored as JSON in admins.permissions. Owner: always all true.
// Existing team admins with no stored value migrate to the defaults.
export const PERMISSION_KEYS = [
  "viewUsers", "viewPhone", "viewEmail", "approveUsers", "blockUsers",
  "copyUsers", "viewVisits",
  "markEmailVerified", "manageSettings", "emailSettings", "otaPublish",
  "manageAdmins", "chatModeration", "communityModeration",
  // Live Voice Room (voiceroom.js): five separate rights so the
  // owner can delegate room moderation, events, recording, host
  // grants and room settings independently.
  "voiceRoomModeration", "voiceRoomEvent", "voiceRoomRecording",
  "voiceRoomHostGrant", "voiceRoomSettings",
  // Cricket: legacy verify-only key kept for stored rows; the
  // live right is cricketApprove (see below).
  "cricketModeration",
  // Cricket approval (owner order 2026-12-20): holder may see
  // requests, record call verification and approve / reject /
  // ask for changes. Without it requests are not visible at
  // all (list, count, notification), enforced server-side.
  // Contact phone stays Owner-only regardless.
  "cricketApprove",
  // Password help (owner-approved 2026-12-21): holder may see
  // password help requests and generate a one-time temporary
  // password. Default OFF; owner always. Only the Owner may
  // give or take this right (see sanitizePermissions).
  "passwordHelp",
];
export const DEFAULT_PERMISSIONS = Object.freeze({
  viewUsers: true, approveUsers: true, blockUsers: true, copyUsers: true,
  viewVisits: true, markEmailVerified: false, manageSettings: false,
  emailSettings: false, otaPublish: false, manageAdmins: false,
  chatModeration: false,
  // Community: approve WhatsApp groups and YouTube channels.
  // Default OFF for team admins; owner always has it. A stored
  // permissions JSON from before this key existed lacks it, and a
  // missing key means OFF, so existing team admins stay off.
  communityModeration: false,
  // Live Voice Room rights: default OFF for team admins; owner
  // always has all five. Stored permissions JSON written before
  // these keys existed lacks them, and a missing key means OFF, so
  // existing team admins stay off until the owner turns each on.
  voiceRoomModeration: false, voiceRoomEvent: false,
  voiceRoomRecording: false, voiceRoomHostGrant: false,
  voiceRoomSettings: false,
  cricketModeration: false,
  cricketApprove: false,
  passwordHelp: false,
  // Contact privacy: team admins see NO phone/email unless the owner
  // turns each right on separately. Owner always has both (see
  // effectivePermissions). A stored permissions JSON written before
  // these keys existed lacks them, and a missing key means OFF there
  // too, so existing team admins default to hidden.
  viewPhone: false, viewEmail: false,
});
export function effectivePermissions(admin) {
  if (!admin) return { ...DEFAULT_PERMISSIONS };
  if (admin.role === "owner") {
    return Object.fromEntries(PERMISSION_KEYS.map((k) => [k, true]));
  }
  let stored = null;
  if (admin.permissions && typeof admin.permissions === "object") stored = admin.permissions;
  else if (typeof admin.permissions === "string" && admin.permissions.trim()) {
    try { stored = JSON.parse(admin.permissions); } catch { stored = null; }
  }
  const out = {};
  for (const k of PERMISSION_KEYS) {
    // Stored rights are complete: a missing key means OFF. Only a
    // legacy row with nothing stored gets the defaults.
    out[k] = stored ? Boolean(stored[k]) : DEFAULT_PERMISSIONS[k];
  }
  return out;
}
export function hasPermission(admin, key) {
  return Boolean(effectivePermissions(admin)[key]);
}

// ---------- User contact privacy (viewPhone / viewEmail) ----------
// Masking happens HERE, in the server response, so every client (native
// Admin, web admin, copy-to-clipboard built from the response) only ever
// receives the masked value without the right. The two rights are
// independent: viewPhone covers the WhatsApp/phone number only,
// viewEmail covers the email only.
export const HIDDEN_CONTACT = "Hidden (no permission)";
export function maskContact(value, allowed) {
  return allowed ? (value || "") : HIDDEN_CONTACT;
}
/**
 * Copy of a user-shaped object ({email, whatsapp, ...}) with each
 * contact field masked unless the admin holds that field's right.
 * Only fields already present are touched; nothing is added.
 */
export function maskUserContact(obj, admin) {
  if (!obj) return obj;
  // countryCode/countryName/countrySource/countryLabel (country.js)
  // are deliberately NOT masked: the owner rule is that Admin always
  // shows the user's country. They were computed from the stored
  // connection country / phone dial code before this masking, and
  // carry the country only -- never the number or email.
  const perms = effectivePermissions(admin);
  const out = { ...obj };
  if ("email" in out) out.email = maskContact(out.email, perms.viewEmail);
  if ("whatsapp" in out) out.whatsapp = maskContact(out.whatsapp, perms.viewPhone);
  if ("phone" in out) out.phone = maskContact(out.phone, perms.viewPhone);
  return out;
}
/**
 * Clean a permissions object from the owner. Unknown keys dropped.
 * A non-owner manager can never grant a permission they do not hold
 * themselves (no privilege escalation); the owner can grant anything.
 */
export function sanitizePermissions(input, actor, current) {
  // Missing keys keep the target's current value when editing
  // (an older client that does not know a newer right must not
  // silently switch it off); new admins start from defaults.
  const out = { ...DEFAULT_PERMISSIONS,
    ...(current ? effectivePermissions(current) : {}) };
  if (input && typeof input === "object" && !Array.isArray(input)) {
    for (const k of PERMISSION_KEYS) {
      if (k in input) out[k] = Boolean(input[k]);
    }
  }
  if (actor && actor.role !== "owner") {
    const mine = effectivePermissions(actor);
    for (const k of PERMISSION_KEYS) if (!mine[k]) out[k] = false;
    // Cricket approval right: only the Owner may give or take
    // it (owner order 2026-12-20). A non-owner saving rights
    // leaves the target's current value untouched.
    out.cricketApprove = current
      ? Boolean(effectivePermissions(current).cricketApprove)
      : false;
    out.passwordHelp = current
      ? Boolean(effectivePermissions(current).passwordHelp)
      : false;
  }
  return out;
}

async function storedAdminHash(env) {
  return (await getSetting(env, "admin_password_hash", null)) || env.ADMIN_PASSWORD_HASH || null;
}

// ---------- Admins table (additive; safe on the live database) ----------

let adminsTableReady = false;
export async function ensureAdminsTable(env) {
  await ensureUsersEmailVerifiedColumn(env);
  await ensurePresenceColumns(env);
  if (adminsTableReady) return;
  await run(env, `CREATE TABLE IF NOT EXISTS admins (
    id TEXT PRIMARY KEY,
    email TEXT NOT NULL UNIQUE,
    password_hash TEXT NOT NULL,
    recovery_key_hash TEXT,
    role TEXT NOT NULL DEFAULT 'admin' CHECK (role IN ('owner', 'admin')),
    status TEXT NOT NULL DEFAULT 'active' CHECK (status IN ('active', 'disabled')),
    must_change_password INTEGER NOT NULL DEFAULT 0,
    created_at TEXT NOT NULL,
    created_by TEXT,
    last_login_at TEXT,
    permissions TEXT
  )`);
  // Migration for live databases created before per-admin rights:
  // add the column once; existing rows keep NULL = default rights.
  const cols = await all(env, "PRAGMA table_info(admins)");
  if (!cols.some((c) => c.name === "permissions")) {
    await run(env, "ALTER TABLE admins ADD COLUMN permissions TEXT");
  }
  // Admin identity linking (owner order 2026-12-18): an admin's
  // public-app member account (same verified Gmail) can be linked
  // by the owner. show_admin_tag decides whether other members see
  // an "Admin" tag; while the tag is on, that admin's own profile
  // changes auto-approve. Turning the tag off, unlinking, disabling
  // or removing the admin revokes that at once.
  for (const [name, def] of Object.entries({
    name: "TEXT",
    linked_user_id: "TEXT",
    identity_confirmed_at: "TEXT",
    identity_confirmed_by: "TEXT",
    show_admin_tag: "INTEGER NOT NULL DEFAULT 0",
  })) {
    if (!cols.some((c) => c.name === name)) {
      try {
        await run(env, `ALTER TABLE admins ADD COLUMN ${name} ${def}`);
      } catch (err) {
        if (!/duplicate column/i.test(String(err?.message || err))) throw err;
      }
    }
  }
  await run(env, "CREATE UNIQUE INDEX IF NOT EXISTS "
    + "idx_admins_linked_user ON admins (linked_user_id) "
    + "WHERE linked_user_id IS NOT NULL");
  await run(env, "CREATE INDEX IF NOT EXISTS idx_admins_role ON admins (role, status)");
  adminsTableReady = true;
}

export function adminDisplayName(a) {
  // Owner order 2026-12-20: full name first, Gmail after, never
  // Gmail alone. Name from the linked public member identity,
  // otherwise the admin account's own name.
  const name = String(a?.linked_member_name || a?.name || "").trim();
  if (name) return name;
  return a?.role === "owner" ? "Owner" : "Admin team member";
}
export function publicAdmin(a) {
  if (!a) return null;
  return {
    id: a.id, name: adminDisplayName(a),
    displayName: `${adminDisplayName(a)} (${a.email})`,
    email: a.email, role: a.role, status: a.status,
    mustChangePassword: Boolean(a.must_change_password),
    recoveryKeySet: Boolean(a.recovery_key_hash),
    createdAt: a.created_at, createdBy: a.created_by || null,
    lastLoginAt: a.last_login_at || null,
    // Presence: publicAdmin is only returned inside BCW Admin
    // (manageAdmins / own adminMe), so the full admin shape with
    // the visibility choice is correct here. Person-level: the
    // latest of Admin-app use and linked member-account use, so
    // an admin who opened only the public app still shows seen.
    presence: presenceOut({
      last_seen_at: [a.last_seen_at, a.linked_last_seen_at]
        .filter(Boolean).sort().pop() || null,
      presence_visibility: a.presence_visibility,
    }, "admin"),
    lastSeenAt: [a.last_seen_at, a.linked_last_seen_at]
      .filter(Boolean).sort().pop() || null,
    permissions: effectivePermissions(a),
    // Identity link state (Admin app only; never sent to members).
    identity: {
      linked: Boolean(a.linked_user_id && a.identity_confirmed_at),
      linkedUserId: a.linked_user_id || null,
      linkedMemberName: a.linked_member_name || "",
      linkedMemberStatus: a.linked_member_status || "",
      linkedMemberEmail: a.linked_member_email || "",
      showAdminTag: Boolean(a.show_admin_tag),
      // Tag wording follows the actual role: Owner for the owner,
      // Admin for team admins. No custom tags.
      tagLabel: a.role === "owner" ? "Owner" : "Admin",
      confirmedAt: a.identity_confirmed_at || null,
      confirmedBy: a.identity_confirmed_by || null,
    },
  };
}

/**
 * The recognized admin behind a public member account, or null.
 * Recognition needs ALL of: owner-confirmed link to this exact
 * user, admin still active, Admin tag on, and that member email
 * verified. The member email may differ from the admin email when
 * the owner manually selected that member. Any change (tag off,
 * unlink, disable, remove) revokes it.
 */
export async function recognizedAdminForUser(env, user) {
  if (!user || !user.id || !user.email_verified_at) return null;
  await ensureAdminsTable(env);
  const row = await first(env,
    `SELECT * FROM admins
     WHERE linked_user_id = ? AND status = 'active'
       AND show_admin_tag = 1 AND identity_confirmed_at IS NOT NULL`,
    user.id);
  return row || null;
}

/** Whether members see the tag for this member account. */
export async function adminTagForUser(env, userId) {
  return Boolean(await adminRoleForUser(env, userId));
}

/**
 * Actual role behind a tagged member account: "owner" for the
 * owner, "admin" for a team admin, null when no tag shows. The
 * public tag wording is this role (Owner/Admin), never a fixed
 * "Admin" for everyone and never a custom tag.
 */
export async function adminRoleForUser(env, userId) {
  await ensureAdminsTable(env);
  const row = await first(env,
    `SELECT a.role AS role FROM admins a
     JOIN users u ON u.id = a.linked_user_id
     WHERE a.linked_user_id = ? AND a.status = 'active'
       AND a.show_admin_tag = 1 AND a.identity_confirmed_at IS NOT NULL
       AND u.email_verified_at IS NOT NULL`,
    userId);
  if (!row) return null;
  return row.role === "owner" ? "owner" : "admin";
}

export function tagLabelForRole(role) {
  return role === "owner" ? "Owner" : role === "admin" ? "Admin" : "";
}

async function getAdminById(env, id) {
  await ensureAdminsTable(env);
  return first(env, "SELECT * FROM admins WHERE id = ?", id);
}
async function getAdminByEmail(env, email) {
  await ensureAdminsTable(env);
  return first(env, "SELECT * FROM admins WHERE email = ?", email);
}
async function getOwner(env) {
  await ensureAdminsTable(env);
  return first(env, "SELECT * FROM admins WHERE role = 'owner' ORDER BY created_at ASC LIMIT 1");
}

/**
 * Legacy single-admin installs kept the owner's hashes in settings.
 * If that owner exists but has no admins row yet, create the owner row
 * from settings so login/setup-status/team features work unchanged.
 * Returns the owner row, or null while first-time setup is still open.
 */
async function ensureOwner(env) {
  await ensureAdminsTable(env);
  const owner = await getOwner(env);
  if (owner) return owner;
  const hash = await storedAdminHash(env);
  if (!hash || !adminEmail(env)) return null;
  const recoveryHash = await getSetting(env, "admin_recovery_key_hash", null);
  await run(env,
    `INSERT OR IGNORE INTO admins
       (id, email, password_hash, recovery_key_hash, role, status,
        must_change_password, created_at, created_by)
     VALUES (?, ?, ?, ?, 'owner', 'active', 0, ?, NULL)`,
    ADMIN_USER_ID, adminEmail(env), hash, recoveryHash, nowIso());
  return getOwner(env);
}

/** Keep the legacy settings copies in sync when the OWNER changes secrets. */
async function syncOwnerSettings(env, admin) {
  if (admin.role !== "owner") return;
  await setSetting(env, "admin_password_hash", admin.password_hash);
  if (admin.recovery_key_hash) {
    await setSetting(env, "admin_recovery_key_hash", admin.recovery_key_hash);
  }
}

/**
 * Authenticate an admin session. Returns the admin row (with .session).
 * A team admin still on a temporary password is blocked from everything
 * except changing that password (allowMustChange) until they set their own.
 */
export async function requireAdmin(request, env, { allowMustChange = false } = {}) {
  const session = await getSession(env, bearerToken(request));
  if (!session || session.role !== "admin") {
    throw new ApiError(401, "admin_login_required", "Please log in to the Admin Panel.");
  }
  await ensureOwner(env);
  const admin = await getAdminById(env, session.user_id);
  if (!admin || admin.status !== "active") {
    await deleteUserSessions(env, session.user_id);
    throw new ApiError(401, "admin_login_required", "Please log in to the Admin Panel.");
  }
  if (admin.must_change_password && !allowMustChange) {
    throw new ApiError(403, "must_change_password",
      "Please set your own new password first, then the Admin Panel will open.",
      { mustChangePassword: true, email: admin.email, role: admin.role });
  }
  // Central presence touch: every authenticated admin request
  // refreshes last-seen (throttled inside, best-effort).
  await touchAdminPresence(env, admin);
  admin.session = session;
  return admin;
}

/** Owner-only gate: team admins get 403 even if they call the API directly. */
export async function requireOwner(request, env) {
  const admin = await requireAdmin(request, env);
  if (admin.role !== "owner") {
    throw new ApiError(403, "owner_only",
      "Only the owner admin can do this. Ask the owner if you need a change here.");
  }
  return admin;
}

/** Permission gate: owner always passes; team admin needs the right. */
export async function requirePermission(request, env, ...keys) {
  const admin = await requireAdmin(request, env);
  if (admin.role === "owner") return admin;
  const perms = effectivePermissions(admin);
  if (!keys.some((k) => perms[k])) {
    throw new ApiError(403, "permission_denied",
      "You do not have permission for this. Ask the owner to turn it on in Admin team, Rights.");
  }
  return admin;
}

/** Who am I (used by BCW Admin to show/hide sections by rights). */
export async function adminMe(request, env) {
  const admin = await requireAdmin(request, env, { allowMustChange: true });
  // App-open safety check carries push status too, so BCW Admin
  // knows whether its periodic checks may stop (see push.js).
  let push = null;
  try {
    push = await pushStatus(env, "admin", admin.id, "admin");
  } catch { /* null = keep periodic checks */ }
  return ok({ admin: publicAdmin(admin), email: admin.email, role: admin.role,
    permissions: effectivePermissions(admin),
    presence: presenceOut(admin, "self"),
    push,
    mustChangePassword: Boolean(admin.must_change_password) });
}

/**
 * One-time setup, only while no owner exists. Requires the
 * ADMIN_SETUP_TOKEN secret so a stranger cannot claim a fresh deployment.
 * This happens ONCE for the owner; team admins are added later inside
 * BCW Admin (Admin team section) and never need this setup or code.
 * The owner chooses the password and recovery key here; neither is ever
 * returned by the API or stored anywhere except as a PBKDF2 hash in D1.
 */
/** Public status for the BCW Admin first screen: setup section or login. */
export async function adminSetupStatus(request, env) {
  await rateLimit(env, `admin-setup-status:${clientIp(request)}`, 60, 3600);
  const owner = await ensureOwner(env);
  const needsSetup = !owner;
  return ok({ needsSetup, adminEmail: needsSetup ? adminEmail(env) : "" });
}

function validateRecoveryKeyDistinct(recoveryKey, password, email) {
  const key = String(recoveryKey ?? "");
  const squashed = key.toLowerCase().replace(/[^a-z0-9]/g, "");
  const emailSquashed = String(email || "").toLowerCase().replace(/[^a-z0-9]/g, "");
  if (key === password || key.toLowerCase() === String(email || "").toLowerCase() ||
      (squashed && squashed === emailSquashed)) {
    throw new ApiError(400, "weak_recovery_key",
      "Recovery key must be different from your admin password and admin email.");
  }
}

export async function adminSetup(request, env) {
  await rateLimit(env, `admin-setup:${clientIp(request)}`, 5, 3600);
  if (await ensureOwner(env)) {
    throw new ApiError(409, "admin_already_setup",
      "Admin is already set up. Log in, or use the recovery key to reset the password.");
  }
  if (!env.ADMIN_SETUP_TOKEN) {
    throw new ApiError(503, "setup_not_configured",
      "Set the ADMIN_SETUP_TOKEN secret before first admin setup.");
  }
  const body = await readBody(request);
  const givenToken = cleanString(pick(body, "setupToken", "setup_token", "setupCode", "setup_code"), 300);
  const tokenMatches = timingSafeEqual(
    await sha256Hex(givenToken), await sha256Hex(String(env.ADMIN_SETUP_TOKEN)));
  if (!tokenMatches) {
    await logSecurityEvent(env, "admin_setup_failed", "", clientIp(request));
    throw new ApiError(403, "setup_token_wrong", "Setup token is wrong.");
  }
  const email = normalizeEmail(pick(body, "email"));
  const adminName = cleanString(pick(body, "name"), 120);
  if (!adminEmail(env) || email !== adminEmail(env)) {
    throw new ApiError(403, "admin_email_mismatch", "Use the admin email configured for this app.");
  }
  const password = pick(body, "password");
  const recoveryKey = pick(body, "recoveryKey", "recovery_key");
  validatePassword(password, "Admin password");
  validateRecoveryKey(recoveryKey);
  validateRecoveryKeyDistinct(recoveryKey, password, email);
  const passwordHash = await hashPassword(password);
  const recoveryHash = await hashPassword(String(recoveryKey));
  await run(env,
    `INSERT INTO admins
       (id, email, password_hash, recovery_key_hash, role, status,
        must_change_password, created_at, created_by, last_login_at)
     VALUES (?, ?, ?, ?, 'owner', 'active', 0, ?, NULL, ?)`,
    ADMIN_USER_ID, email, passwordHash, recoveryHash, nowIso(), nowIso());
  await setSetting(env, "admin_password_hash", passwordHash);
  await setSetting(env, "admin_recovery_key_hash", recoveryHash);
  await logSecurityEvent(env, "admin_setup", email, clientIp(request));
  const token = await createSession(env, ADMIN_USER_ID, "admin", request, ADMIN_SESSION_DAYS);
  return ok({ token, role: "owner", email, mustChangePassword: false,
    message: "Admin setup complete. Keep your recovery key somewhere safe; it is not stored anywhere you can read it back." }, 201);
}

export async function adminLogin(request, env) {
  const body = await readBody(request);
  const email = normalizeEmail(pick(body, "email", "identifier"));
  const password = pick(body, "password");
  await rateLimit(env, `admin-login:${clientIp(request)}`, 10, 900);
  const owner = await ensureOwner(env);
  if (!owner) {
    throw new ApiError(503, "admin_not_setup",
      "Admin is not set up yet. Complete the one-time admin setup first.",
      { needsSetup: true });
  }
  const admin = email ? await getAdminByEmail(env, email) : null;
  if (!admin || admin.status !== "active" || !password ||
      !(await verifyPassword(password, admin.password_hash))) {
    await logSecurityEvent(env, "admin_login_failed", email, clientIp(request));
    throw new ApiError(401, "admin_login_failed", "Admin email or password is wrong.");
  }
  await run(env, "UPDATE admins SET last_login_at = ? WHERE id = ?", nowIso(), admin.id);
  await logSecurityEvent(env, "admin_login", admin.email, clientIp(request));
  await touchAdminPresence(env, admin);
  const token = await createSession(env, admin.id, "admin", request, ADMIN_SESSION_DAYS);
  const mustChange = Boolean(admin.must_change_password);
  return ok({ token, role: admin.role, email: admin.email,
    permissions: effectivePermissions(admin),
    mustChangePassword: mustChange,
    message: mustChange
      ? "Welcome. Please set your own new password first."
      : "Welcome to the Admin Panel." });
}

/** Reset an admin password with that admin's own recovery key. */
export async function adminRecover(request, env) {
  await rateLimit(env, `admin-recover:${clientIp(request)}`, 5, 3600);
  const body = await readBody(request);
  const email = normalizeEmail(pick(body, "email", "identifier"));
  const recoveryKey = String(pick(body, "recoveryKey", "recovery_key", "code") ?? "");
  const newPassword = pick(body, "newPassword", "new_password", "password");
  validatePassword(newPassword, "New admin password");
  await ensureOwner(env);
  const admin = email ? await getAdminByEmail(env, email) : null;
  if (!admin || admin.status !== "active" || !admin.recovery_key_hash ||
      !(await verifyPassword(recoveryKey, admin.recovery_key_hash))) {
    await logSecurityEvent(env, "admin_recovery_failed", email, clientIp(request));
    throw new ApiError(401, "recovery_failed",
      "Admin email or recovery key is wrong. Team admins without a recovery key: ask the owner to reset your password.");
  }
  admin.password_hash = await hashPassword(newPassword);
  admin.must_change_password = 0;
  await run(env,
    "UPDATE admins SET password_hash = ?, must_change_password = 0 WHERE id = ?",
    admin.password_hash, admin.id);
  await syncOwnerSettings(env, admin);
  await deleteUserSessions(env, admin.id);
  await logSecurityEvent(env, "admin_password_reset", email, clientIp(request));
  return ok({ message: "Admin password changed. Please log in with your new password." });
}

/** Set/replace YOUR OWN recovery key (current password required). */
export async function adminSetRecoveryKey(request, env) {
  const admin = await requireAdmin(request, env);
  await rateLimit(env, `admin-recovery-key:${clientIp(request)}`, 10, 3600);
  const body = await readBody(request);
  const currentPassword = pick(body, "currentPassword", "current_password", "password");
  const recoveryKey = pick(body, "recoveryKey", "recovery_key", "newRecoveryKey", "customKey", "key");
  if (!currentPassword || !(await verifyPassword(currentPassword, admin.password_hash))) {
    await logSecurityEvent(env, "admin_recovery_key_failed", admin.email, clientIp(request));
    throw new ApiError(401, "current_password_wrong", "Current admin password is wrong.");
  }
  validateRecoveryKey(recoveryKey);
  validateRecoveryKeyDistinct(recoveryKey, currentPassword, admin.email);
  admin.recovery_key_hash = await hashPassword(String(recoveryKey));
  await run(env, "UPDATE admins SET recovery_key_hash = ? WHERE id = ?",
    admin.recovery_key_hash, admin.id);
  await syncOwnerSettings(env, admin);
  await logSecurityEvent(env, "admin_recovery_key_changed", admin.email, clientIp(request));
  return ok({ message: "Recovery key saved. Keep it somewhere safe; it cannot be shown again." });
}

/**
 * Change YOUR OWN password. Also the forced first-login step for a team
 * admin on a temporary password; they may set their own recovery key in
 * the same step (optional). New password must differ from the current one.
 */
export async function adminChangePassword(request, env) {
  const admin = await requireAdmin(request, env, { allowMustChange: true });
  await rateLimit(env, `admin-change-password:${clientIp(request)}`, 10, 3600);
  const body = await readBody(request);
  const currentPassword = pick(body, "currentPassword", "current_password", "temporaryPassword");
  const newPassword = pick(body, "newPassword", "new_password");
  const recoveryKey = pick(body, "recoveryKey", "recovery_key");
  validatePassword(newPassword, "New admin password");
  if (!currentPassword || !(await verifyPassword(currentPassword, admin.password_hash))) {
    throw new ApiError(401, "current_password_wrong", "Current admin password is wrong.");
  }
  if (newPassword === currentPassword) {
    throw new ApiError(400, "password_same",
      "New password must be different from the temporary password.");
  }
  if (recoveryKey !== undefined && String(recoveryKey).trim() !== "") {
    validateRecoveryKey(recoveryKey);
    validateRecoveryKeyDistinct(recoveryKey, newPassword, admin.email);
    admin.recovery_key_hash = await hashPassword(String(recoveryKey));
  }
  admin.password_hash = await hashPassword(newPassword);
  admin.must_change_password = 0;
  await run(env,
    `UPDATE admins SET password_hash = ?, recovery_key_hash = ?,
       must_change_password = 0 WHERE id = ?`,
    admin.password_hash, admin.recovery_key_hash, admin.id);
  await syncOwnerSettings(env, admin);
  await deleteUserSessions(env, admin.id);
  const token = await createSession(env, admin.id, "admin", request, ADMIN_SESSION_DAYS);
  await logSecurityEvent(env, "admin_password_changed", admin.email, clientIp(request));
  return ok({ token, role: admin.role, email: admin.email,
    mustChangePassword: false, message: "Admin password changed." });
}

// ---------- Admin team management (OWNER ONLY) ----------
// The owner adds team members here — no setup code, no Cloudflare.
// Give the new admin the BCW Admin APK and the temporary password;
// on first login they must set their own password before the dashboard.

export async function adminListAdmins(request, env) {
  await requirePermission(request, env, "manageAdmins");
  const rows = await all(env,
    `SELECT a.*, u.name AS linked_member_name,
       u.status AS linked_member_status, u.email AS linked_member_email,
       u.last_seen_at AS linked_last_seen_at
     FROM admins a LEFT JOIN users u ON u.id = a.linked_user_id
     ORDER BY CASE a.role WHEN 'owner' THEN 0 ELSE 1 END,
       a.created_at ASC`);
  return ok({ admins: rows.map(publicAdmin), total: rows.length });
}

export async function adminAddAdmin(request, env) {
  const owner = await requirePermission(request, env, "manageAdmins");
  await rateLimit(env, `admin-add-admin:${clientIp(request)}`, 20, 3600);
  const body = await readBody(request);
  const email = normalizeEmail(pick(body, "email"));
  const temporaryPassword =
    pick(body, "temporaryPassword", "temporary_password", "password");
  if (!isValidEmail(email)) {
    throw new ApiError(400, "email_invalid", "Enter the team member's valid email address.");
  }
  validatePassword(temporaryPassword, "Temporary password");
  if (await getAdminByEmail(env, email)) {
    throw new ApiError(409, "admin_exists",
      "This email is already an admin. Reset their password or enable them instead.");
  }
  const permissions = sanitizePermissions(pick(body, "permissions"), owner);
  const id = crypto.randomUUID();
  await run(env,
    `INSERT INTO admins
       (id, name, email, password_hash, recovery_key_hash, role, status,
        must_change_password, created_at, created_by, permissions)
     VALUES (?, ?, ?, ?, NULL, 'admin', 'active', 1, ?, ?, ?)`,
    id, adminName || null, email,
    await hashPassword(temporaryPassword), nowIso(), owner.email,
    JSON.stringify(permissions));
  await logSecurityEvent(env, "admin_added",
    `${email} by ${owner.email}`, clientIp(request));
  const created = await getAdminById(env, id);
  return ok({ admin: publicAdmin(created),
    message: `Admin added: ${adminName || "Admin team member"} (${email}). Give them the BCW Admin app and this temporary password. On first log in they will set their own password.` }, 201);
}

async function loadTeamAdmin(env, id) {
  const target = await getAdminById(env, id);
  if (!target) throw new ApiError(404, "admin_not_found", "Admin not found.");
  if (target.role === "owner") {
    throw new ApiError(403, "owner_protected",
      "The owner admin cannot be removed, disabled or demoted.");
  }
  return target;
}

export async function adminResetAdminPassword(request, env, id) {
  const actor = await requirePermission(request, env, "manageAdmins");
  await rateLimit(env, `admin-reset-admin:${clientIp(request)}`, 20, 3600);
  const target = await loadTeamAdmin(env, id);
  if (actor.id === target.id) {
    throw new ApiError(403, "self_protected", "Use Change password for your own password.");
  }
  const body = await readBody(request);
  const temporaryPassword =
    pick(body, "temporaryPassword", "temporary_password", "newPassword", "password");
  validatePassword(temporaryPassword, "Temporary password");
  await run(env,
    `UPDATE admins SET password_hash = ?, must_change_password = 1,
       status = 'active' WHERE id = ?`,
    await hashPassword(temporaryPassword), target.id);
  await deleteUserSessions(env, target.id);
  await logSecurityEvent(env, "admin_password_reset_by_owner", target.email, clientIp(request));
  return ok({ admin: publicAdmin(await getAdminById(env, target.id)),
    message: `Temporary password set for ${target.email}. They will set their own password on next log in.` });
}

export async function adminSetAdminStatus(request, env, id, status) {
  const actor = await requirePermission(request, env, "manageAdmins");
  const target = await loadTeamAdmin(env, id);
  if (actor.id === target.id) {
    throw new ApiError(403, "self_protected", "You cannot disable or enable yourself.");
  }
  await run(env,
    "UPDATE admins SET status = ?, "
    + "show_admin_tag = CASE WHEN ? = 'disabled' THEN 0 "
    + "ELSE show_admin_tag END WHERE id = ?",
    status, status, target.id);
  if (status === "disabled") await deleteUserSessions(env, target.id);
  await logSecurityEvent(env,
    status === "disabled" ? "admin_disabled" : "admin_enabled",
    target.email, clientIp(request));
  return ok({ admin: publicAdmin(await getAdminById(env, target.id)),
    message: status === "disabled"
      ? `Admin disabled: ${target.email}. They are logged out everywhere.`
      : `Admin enabled: ${target.email}.` });
}
export function adminDisableAdmin(request, env, id) {
  return adminSetAdminStatus(request, env, id, "disabled");
}
export function adminEnableAdmin(request, env, id) {
  return adminSetAdminStatus(request, env, id, "active");
}

export async function adminRemoveAdmin(request, env, id) {
  const actor = await requirePermission(request, env, "manageAdmins");
  const target = await loadTeamAdmin(env, id);
  if (actor.id === target.id) {
    throw new ApiError(403, "self_protected", "You cannot remove yourself.");
  }
  await deleteUserSessions(env, target.id);
  await run(env, "DELETE FROM admins WHERE id = ?", target.id);
  await logSecurityEvent(env, "admin_removed", target.email, clientIp(request));
  return ok({ removed: true, email: target.email,
    message: `Admin removed: ${target.email}.` });
}

/** Edit one team admin's rights (owner, or a manager who cannot grant
 *  rights they do not hold and can never edit their own rights). */
export async function adminSetAdminPermissions(request, env, id) {
  const actor = await requirePermission(request, env, "manageAdmins");
  const target = await loadTeamAdmin(env, id); // owner target -> 403
  if (actor.id === target.id) {
    throw new ApiError(403, "self_protected",
      "You cannot change your own rights. Ask the owner.");
  }
  const body = await readBody(request);
  const permissions = sanitizePermissions(pick(body, "permissions") ?? body, actor, target);
  await run(env, "UPDATE admins SET permissions = ? WHERE id = ?",
    JSON.stringify(permissions), target.id);
  const on = PERMISSION_KEYS.filter((k) => permissions[k]).join(", ") || "none";
  await logSecurityEvent(env, "admin_permissions_changed",
    `${target.email} rights: ${on} (by ${actor.email})`, clientIp(request));
  return ok({ admin: publicAdmin(await getAdminById(env, target.id)),
    message: `Rights saved for ${target.email}.` });
}

/** Owner may promote a team admin to owner; an owner can never be demoted. */
export async function adminSetAdminRole(request, env, id) {
  await requireOwner(request, env);
  const target = await loadTeamAdmin(env, id); // owner target -> 403 owner_protected
  const body = await readBody(request);
  const role = cleanString(pick(body, "role"), 20).toLowerCase();
  if (!["owner", "admin"].includes(role)) {
    throw new ApiError(400, "role_invalid", "Role must be owner or admin.");
  }
  await run(env, "UPDATE admins SET role = ? WHERE id = ?", role, target.id);
  await logSecurityEvent(env, "admin_role_changed",
    `${target.email} -> ${role}`, clientIp(request));
  return ok({ admin: publicAdmin(await getAdminById(env, target.id)),
    message: `${target.email} is now ${role === "owner" ? "an owner" : "a team admin"}.` });
}

// ---------- Admin identity linking (OWNER ONLY) ----------
// Same-email linking remains the quick path. The owner may instead
// search and manually select a verified member whose email differs;
// that manual choice needs an explicit confirmation after the app
// shows the member name, email and status. Team admins cannot link.

async function adminWithIdentity(env, id) {
  const row = await first(env,
    `SELECT a.*, u.name AS linked_member_name,
       u.status AS linked_member_status, u.email AS linked_member_email,
       u.last_seen_at AS linked_last_seen_at
     FROM admins a LEFT JOIN users u ON u.id = a.linked_user_id
     WHERE a.id = ?`, id);
  return publicAdmin(row);
}

export async function adminIdentityCandidates(request, env, id, url) {
  await requireOwner(request, env);
  await rateLimit(env, `admin-link-identity:${clientIp(request)}`, 60, 3600);
  const target = await getAdminById(env, id);
  if (!target) throw new ApiError(404, "admin_not_found", "Admin not found.");
  const q = cleanString(url?.searchParams?.get("q") || "", 120).toLowerCase();
  const rows = q
    ? await all(env,
      `SELECT u.id, u.name, u.email, u.status, u.email_verified_at,
         a.email AS linked_admin_email
       FROM users u LEFT JOIN admins a ON a.linked_user_id = u.id
       WHERE lower(u.name) LIKE ? OR lower(u.email) LIKE ?
       ORDER BY CASE WHEN lower(u.email) = ? THEN 0 ELSE 1 END,
         lower(u.name) ASC LIMIT 20`,
      `%${q}%`, `%${q}%`, normalizeEmail(target.email))
    : await all(env,
      `SELECT u.id, u.name, u.email, u.status, u.email_verified_at,
         a.email AS linked_admin_email
       FROM users u LEFT JOIN admins a ON a.linked_user_id = u.id
       WHERE lower(u.email) = ? LIMIT 20`,
      normalizeEmail(target.email));
  return ok({ candidates: rows.map((u) => ({
    id: u.id, name: u.name || "", email: u.email || "",
    status: u.status || "", emailVerified: Boolean(u.email_verified_at),
    linkedAdminEmail: u.linked_admin_email || "",
    sameEmail: normalizeEmail(u.email) === normalizeEmail(target.email),
  })) });
}

export async function adminLinkIdentity(request, env, id) {
  const owner = await requireOwner(request, env);
  await rateLimit(env, `admin-link-identity:${clientIp(request)}`, 30, 3600);
  const target = await getAdminById(env, id);
  if (!target) throw new ApiError(404, "admin_not_found", "Admin not found.");
  if (target.status !== "active") {
    throw new ApiError(409, "admin_disabled",
      "This admin is disabled. Enable the admin first, then link.");
  }
  const body = await readBody(request).catch(() => ({}));
  const selectedId = cleanString(
    pick(body, "userId", "memberUserId", "linkedUserId"), 100);
  const member = selectedId
    ? await first(env, "SELECT * FROM users WHERE id = ?", selectedId)
    : await first(env,
      "SELECT * FROM users WHERE lower(email) = ?",
      normalizeEmail(target.email));
  if (!member) {
    throw new ApiError(404, "member_not_found", selectedId
      ? "That member account was not found. Search again and select the member."
      : "No public member account uses this admin email yet. "
        + "Use Link a member account to search by name or email, "
        + "or ask them to register with the same Gmail.");
  }
  const manual = normalizeEmail(member.email) !== normalizeEmail(target.email);
  if (manual && pick(body, "confirm") !== true) {
    throw new ApiError(409, "confirmation_required",
      `Confirm this member first: ${member.name}, ${member.email}, ${member.status}.`);
  }
  if (!member.email_verified_at) {
    throw new ApiError(409, "member_email_unverified",
      "That member account's email is not verified yet. "
      + "The link needs a verified email, so it cannot be made now.");
  }
  if (member.status === "blocked") {
    throw new ApiError(409, "member_blocked",
      "That member account is blocked, so it cannot be linked.");
  }
  const other = await first(env,
    "SELECT id, email FROM admins WHERE linked_user_id = ? AND id != ?",
    member.id, target.id);
  if (other) {
    throw new ApiError(409, "member_already_linked",
      "That member account is already linked to another admin. "
      + "Unlink it there first.");
  }
  const now = nowIso();
  await run(env,
    `UPDATE admins SET linked_user_id = ?, identity_confirmed_at = ?,
       identity_confirmed_by = ?, show_admin_tag = 1 WHERE id = ?`,
    member.id, now, owner.email, target.id);
  let approvedNow = false;
  if (member.status === "pending") {
    await run(env,
      "UPDATE users SET status = 'approved', updated_at = ? WHERE id = ?",
      now, member.id);
    approvedNow = true;
  }
  await logSecurityEvent(env, "admin_identity_linked",
    `${target.email} linked to member ${member.name} <${member.email}> `
      + `(${manual ? "manual owner selection" : "same email"}) by ${owner.email}`,
    clientIp(request), member.id);
  return ok({
    admin: await adminWithIdentity(env, target.id),
    message: `Linked: ${member.name} (${member.email}) is now recognized as this admin. `
      + `The tag is on, so members see ${target.role === "owner" ? "Owner" : "Admin"} with the name and `
      + "this admin's own profile changes apply at once. Turn the tag "
      + "off any time to show an ordinary member instead."
      + (approvedNow ? " The member account was waiting and is now approved." : ""),
  });
}

export async function adminSetAdminTag(request, env, id) {
  const owner = await requireOwner(request, env);
  const target = await getAdminById(env, id);
  if (!target) throw new ApiError(404, "admin_not_found", "Admin not found.");
  if (!target.linked_user_id || !target.identity_confirmed_at) {
    throw new ApiError(409, "identity_not_linked",
      "Link this admin to their member account first, then set the tag.");
  }
  const body = await readBody(request);
  const show = Boolean(pick(body, "showAdminTag", "show_admin_tag", "show"));
  await run(env, "UPDATE admins SET show_admin_tag = ? WHERE id = ?",
    show ? 1 : 0, target.id);
  await logSecurityEvent(env,
    show ? "admin_tag_shown" : "admin_tag_hidden",
    `${target.email} by ${owner.email}`, clientIp(request),
    target.linked_user_id);
  return ok({
    admin: await adminWithIdentity(env, target.id),
    message: show
      ? `Tag is on. Members see ${target.role === "owner" ? "Owner" : "Admin"} with this name, and this `
        + "admin's own profile changes apply at once."
      : "Admin tag is off. This admin now shows as an ordinary "
        + "member, and their profile changes need approval again.",
  });
}

export async function adminUnlinkIdentity(request, env, id) {
  const owner = await requireOwner(request, env);
  const target = await getAdminById(env, id);
  if (!target) throw new ApiError(404, "admin_not_found", "Admin not found.");
  await run(env,
    `UPDATE admins SET linked_user_id = NULL,
       identity_confirmed_at = NULL, identity_confirmed_by = NULL,
       show_admin_tag = 0 WHERE id = ?`, target.id);
  await logSecurityEvent(env, "admin_identity_unlinked",
    `${target.email} by ${owner.email}`, clientIp(request),
    target.linked_user_id);
  return ok({
    admin: await adminWithIdentity(env, target.id),
    message: "Identity link removed. The Admin tag is gone and "
      + "profile changes need approval again.",
  });
}


// ---------- Admin activity log (OWNER ONLY) ----------
// Reads the security_events audit rows admin actions already write
// (approvals, blocks, rights, identity, feature/settings changes,
// chat moderation, community decisions, voice-room actions, admin
// replies/logins). No delete endpoint exists for anyone, team
// admins get 403 from requireOwner, and rows older than one year
// are pruned when the owner opens the log (sensible retention).
const ACTIVITY_TYPES = [
  "admin_login", "admin_login_failed", "admin_added",
  "admin_removed", "admin_permissions_changed",
  "admin_role_changed", "admin_password_reset_by_owner",
  "admin_identity_linked", "admin_tag_shown", "admin_tag_hidden",
  "admin_identity_unlinked", "user_approve", "user_block",
  "user_unblock", "email_marked_verified",
  "approval_requests_blocked", "approval_requests_unblocked",
  "profile_approval_approved", "profile_approval_rejected",
  "community_approved", "community_rejected", "community_removed",
  "community_members_set", "community_mode_changed",
  "feature_states_changed", "allow_vpn_changed",
  "announcement_settings_changed", "brevo_key_saved",
  "brevo_sender_saved", "chat_admin_reply", "chat_admin_voice_reply",
  "chat_message_deleted", "chat_public_cleared", "chat_user_muted",
  "chat_user_unmuted", "chat_thread_message_deleted",
  "chat_thread_cleared", "admin_thread_blocked",
  "admin_thread_unblocked", "push_update_broadcast",
  "report_seen", "report_resolved", "message_report_seen",
  "admin_activity_log_cleared",
  "password_help_requested", "password_help_approved",
  "password_help_rejected", "password_help_used",
];
export async function adminClearActivityLog(request, env) {
  const owner = await requireOwner(request, env);
  const marks = ACTIVITY_TYPES.map(() => "?").join(",");
  await run(env,
    `DELETE FROM security_events
     WHERE type IN (${marks}) OR type LIKE 'voice_room_%' OR type LIKE 'cricket_%'`,
    ...ACTIVITY_TYPES);
  await logSecurityEvent(env, "admin_activity_log_cleared",
    `Admin activity log cleared by ${owner.email}`,
    clientIp(request));
  return ok({ cleared: true,
    message: "Admin activity log cleared. This clearing is "
      + "recorded as the first new entry." });
}


// Human wording for the owner (2026-12-20): log entries must read
// like plain sentences -- who did what to whom -- never raw type
// codes or long message/user IDs read aloud by TalkBack.
const ACTIVITY_LABELS = {
  admin_login: "Admin signed in",
  admin_login_failed: "Admin sign-in failed",
  admin_added: "Admin added",
  admin_removed: "Admin removed",
  admin_permissions_changed: "Admin rights changed",
  admin_role_changed: "Admin role changed",
  admin_password_reset_by_owner: "Admin password reset by owner",
  admin_identity_linked: "Admin identity linked to a member account",
  admin_tag_shown: "Admin tag shown",
  admin_tag_hidden: "Admin tag hidden",
  admin_identity_unlinked: "Admin identity link removed",
  user_approve: "Member approved",
  user_block: "Member blocked",
  user_unblock: "Member unblocked",
  email_marked_verified: "Email marked verified",
  approval_requests_blocked: "Approval requests blocked",
  approval_requests_unblocked: "Approval requests unblocked",
  profile_approval_approved: "Profile change approved",
  profile_approval_rejected: "Profile change rejected",
  community_approved: "Community submission approved",
  community_rejected: "Community submission rejected",
  community_removed: "Community submission removed",
  community_members_set: "Community member count set",
  community_mode_changed: "Community section setting changed",
  feature_states_changed: "Feature control changed",
  allow_vpn_changed: "VPN allowance changed",
  announcement_settings_changed: "Announcement settings changed",
  brevo_key_saved: "Email sending key saved",
  brevo_sender_saved: "Email sender saved",
  chat_admin_reply: "Admin replied to a member",
  chat_admin_voice_reply: "Admin sent a voice reply to a member",
  chat_message_deleted: "Public chat message deleted",
  chat_public_cleared: "Public chat cleared",
  chat_user_muted: "Member muted in chat",
  chat_user_unmuted: "Member unmuted in chat",
  chat_thread_message_deleted: "Message deleted from a member thread",
  chat_thread_cleared: "Member thread cleared",
  admin_thread_blocked: "Member blocked from messaging Admin team",
  admin_thread_unblocked: "Member unblocked for Admin team messages",
  push_update_broadcast: "Update notification sent",
  report_seen: "Report seen",
  report_resolved: "Report resolved",
  message_report_seen: "Message report seen",
  admin_activity_log_cleared: "Admin activity log cleared",
  password_help_requested: "Password help requested",
  password_help_approved: "Temporary password given",
  password_help_rejected: "Password help rejected",
  password_help_used: "New password set after temporary password",
};
function humanActivity(type, detail, memberName) {
  let text = String(detail || "");
  // Strip UUIDs and other long ID tokens wherever they appear.
  text = text.replace(
    /[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}/gi,
    "").replace(/\b[0-9a-f]{24,}\b/gi, "")
    .replace(/\s{2,}/g, " ").replace(/^\s*by\s+/i, "by ").trim();
  const label = ACTIVITY_LABELS[type]
    || String(type || "").replace(/_/g, " ")
        .replace(/^./, (c) => c.toUpperCase());
  if (type === "chat_thread_message_deleted"
      && !/thread/i.test(text)) {
    const who = memberName || "a member";
    const by = text.replace(/^by\s+/i, "");
    return { label, detail:
      `A message in ${who}'s thread was deleted`
      + (by ? ` by ${by}` : "") };
  }
  if (type === "chat_message_deleted" && !/message/i.test(text)) {
    const by = text.replace(/^by\s+/i, "");
    return { label, detail:
      `A public chat message was deleted`
      + (by ? ` by ${by}` : "") };
  }
  return { label, detail: text };
}

export async function adminActivityLog(request, env, url) {
  await requireOwner(request, env);
  const page = Math.max(1,
    Number.parseInt(url?.searchParams?.get("page") || "1", 10) || 1);
  const perPage = 50;
  try {
    await run(env,
      "DELETE FROM security_events WHERE created_at < datetime('now', '-365 days')");
  } catch { /* retention prune is best-effort */ }
  const marks = ACTIVITY_TYPES.map(() => "?").join(",");
  const where = `(type IN (${marks}) OR type LIKE 'voice_room_%' OR type LIKE 'cricket_%')`;
  const totalRow = await first(env,
    `SELECT COUNT(*) AS n FROM security_events WHERE ${where}`,
    ...ACTIVITY_TYPES);
  const rows = await all(env,
    `SELECT id, type, detail, user_id, created_at FROM security_events
     WHERE ${where} ORDER BY created_at DESC, id DESC
     LIMIT ? OFFSET ?`,
    ...ACTIVITY_TYPES, perPage, (page - 1) * perPage);
  const adminRows = await all(env,
    `SELECT a.email, a.name, a.role, u.name AS linked_member_name
       FROM admins a LEFT JOIN users u ON u.id = a.linked_user_id`)
    .catch(() => []);
  const adminByEmail = new Map(adminRows.map((a) =>
    [String(a.email || "").toLowerCase(),
     `${adminDisplayName(a)} (${a.email})`]));
  const names = new Map();
  for (const r of rows) {
    if (r.user_id && !names.has(r.user_id)) {
      const u = await getUserById(env, r.user_id).catch(() => null);
      names.set(r.user_id, u?.name || "");
    }
  }
  return ok({
    entries: rows.map((r) => {
      const human = humanActivity(r.type, r.detail,
        names.get(r.user_id) || "");
      human.detail = human.detail.replace(
        /[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}/g,
        (em) => adminByEmail.get(em.toLowerCase()) || em);
      return {
        id: r.id, type: human.label, rawType: r.type,
        detail: human.detail, createdAt: r.created_at,
      };
    }),
    page, perPage, total: Number(totalRow?.n) || 0,
    retentionDays: 365,
  });
}

// ---------- Stats / users ----------

export async function adminStats(request, env) {
  const me = await requirePermission(request, env, "viewUsers", "viewVisits");
  const today = pakistanDate();
  // Independent counts in parallel: sequential round-trips made
  // the dashboard/approvals refresh crawl on mobile data.
  const [counts, visitsToday, visitsTotal, accountVisits,
      guestVisits, tools, registeredTodayRow] = await Promise.all([
    all(env, `SELECT status, COUNT(*) AS n FROM users GROUP BY status`),
    first(env,
      `SELECT COUNT(*) AS n, COUNT(DISTINCT device_id) AS devices
       FROM visits WHERE visit_date_pk = ?`, today),
    first(env, "SELECT COUNT(*) AS n FROM visits"),
    // Owner's definition: a visitor is an account holder reopening
    // the app. Guest opens are counted separately, never mixed in.
    first(env,
      `SELECT COUNT(*) AS n,
         SUM(CASE WHEN visit_date_pk = ? THEN 1 ELSE 0 END) AS today
       FROM visits WHERE user_id IS NOT NULL`, today),
    first(env,
      `SELECT COUNT(*) AS n,
         SUM(CASE WHEN visit_date_pk = ? THEN 1 ELSE 0 END) AS today
       FROM visits WHERE user_id IS NULL`, today),
    all(env,
      `SELECT tool, COUNT(*) AS n FROM tool_events GROUP BY tool ORDER BY n DESC LIMIT 50`),
    first(env,
      "SELECT COUNT(*) AS n FROM users WHERE date(created_at, '+5 hours') = ?",
      today),
  ]);
  const byStatus = Object.fromEntries(counts.map((r) => [r.status, r.n]));
  const total = Object.values(byStatus).reduce((a, b) => a + b, 0);
  const waiting = byStatus.waiting || 0;
  const registeredToday = registeredTodayRow?.n || 0;
  // Approvals hub total: profile approvals + community submissions.
  // Waiting new users are NOT in the hub; they stay in their own
  // Users / Waiting for approval section (categories.waiting).
  // All approval/report counts in ONE parallel round: these used
  // to run one after another, so the dashboard refresh crawled.
  const safe = (fn) => fn().catch(() => 0);
  const [profileCounts, pendingCommunity, unreadMessageReports,
      unreadVoiceRoomReports, pendingEventRequests,
      pendingCricketRequests] = await Promise.all([
    (await import("./profile.js")).pendingProfileApprovalCounts(env),
    (await import("./community.js")).pendingCommunityCounts(env),
    safe(async () => (await import("./chat.js")).unreadReportCount(env)),
    safe(async () => (await import("./voiceroom.js"))
      .unreadVoiceRoomReportCount(env)),
    safe(async () => (await import("./voiceroom.js"))
      .pendingEventRequestCount(env)),
    // No cricketApprove right = requests do not exist for this
    // admin: no count in the hub total either (owner rule).
    hasPermission(me, "cricketApprove")
      ? safe(async () => (await import("./cricket.js"))
          .pendingCricketRequestCount(env))
      : Promise.resolve(0),
  ]);
  const pendingPasswordHelp = hasPermission(me, "passwordHelp")
    ? await safe(async () => (await import("./passwordhelp.js"))
        .pendingPasswordHelpCount(env))
    : 0;
  const pendingProfileApprovals = profileCounts.total;
  const pendingNameChanges = profileCounts.withNameChange;
  return ok({
    totalUsers: total,
    registeredUsers: total,
    waitingUsers: waiting,
    pendingUsers: waiting,
    approvedUsers: byStatus.approved || 0,
    blockedUsers: byStatus.blocked || 0,
    unverifiedUsers: byStatus.unverified || 0,
    registeredToday,
    today: registeredToday,
    categories: {
      registered: total, waiting, pending: waiting,
      approved: byStatus.approved || 0, blocked: byStatus.blocked || 0,
      unverified: byStatus.unverified || 0, today: registeredToday,
    },
    visitsToday: visitsToday?.n || 0,
    uniqueDevicesToday: visitsToday?.devices || 0,
    visitsTotal: visitsTotal?.n || 0,
    accountHolderVisitsTotal: accountVisits?.n || 0,
    accountHolderVisitsToday: accountVisits?.today || 0,
    guestVisitsTotal: guestVisits?.n || 0,
    guestVisitsToday: guestVisits?.today || 0,
    todayPk: today,
    toolUsage: tools.map((t) => ({ tool: t.tool, count: t.n })),
    pendingProfileApprovals,
    pendingNameChanges,
    unreadMessageReports,
    unreadVoiceRoomReports,
    pendingCommunityWhatsapp: pendingCommunity.whatsapp_group,
    pendingCommunityYoutube: pendingCommunity.youtube_channel,
    pendingCommunity: pendingCommunity.total,
    pendingEventRequests,
    pendingCricketRequests,
    pendingPasswordHelp,
    // Hub total excludes waiting new users (own Users section).
    pendingApprovalsTotal: pendingProfileApprovals
      + pendingCommunity.total + pendingEventRequests
      + pendingCricketRequests + pendingPasswordHelp,
    approvalsHub: {
      profileApprovals: pendingProfileApprovals,
      whatsappGroups: pendingCommunity.whatsapp_group,
      youtubeChannels: pendingCommunity.youtube_channel,
      eventRequests: pendingEventRequests,
      cricketRequests: pendingCricketRequests,
      passwordHelp: pendingPasswordHelp,
      total: pendingProfileApprovals + pendingCommunity.total
        + pendingEventRequests + pendingCricketRequests
        + pendingPasswordHelp,
    },
    email: hasPermission(me, "emailSettings") ? await emailStatus(env) : null,
  });
}

const CATEGORIES = {
  all: null, registered: null, total: null,
  waiting: "waiting", pending: "waiting",
  approved: "approved", blocked: "blocked", unverified: "unverified",
  today: "today", // registered today (Pakistan date)
};


// Full user objects for lists and single-user detail: public fields plus
// tools used, visit count/last visit and duplicate-device flag.
async function enrichUsers(env, rows, admin) {
  const ids = rows.map((u) => u.id);
  const toolsByUser = {};
  const deviceCounts = {};
  const visitsByUser = {};
  if (ids.length) {
    const marks = ids.map(() => "?").join(",");
    for (const t of await all(env,
      `SELECT DISTINCT user_id, tool FROM tool_events WHERE user_id IN (${marks})`, ...ids)) {
      (toolsByUser[t.user_id] ||= []).push(t.tool);
    }
    for (const v of await all(env,
      `SELECT user_id, COUNT(*) AS n, MAX(visited_at) AS last_at FROM visits
       WHERE user_id IN (${marks}) GROUP BY user_id`, ...ids)) {
      visitsByUser[v.user_id] = { count: v.n, lastAt: v.last_at };
    }
    const deviceIds = [...new Set(rows.map((u) => u.device_id).filter(Boolean))];
    if (deviceIds.length) {
      const dMarks = deviceIds.map(() => "?").join(",");
      for (const d of await all(env,
        `SELECT device_id, COUNT(*) AS n FROM users WHERE device_id IN (${dMarks}) GROUP BY device_id`,
        ...deviceIds)) {
        deviceCounts[d.device_id] = d.n;
      }
    }
  }
  const mutedIds = new Set();
  if (ids.length) {
    try {
      const marks2 = ids.map(() => "?").join(",");
      for (const m of await all(env,
        `SELECT user_id FROM chat_mutes WHERE user_id IN (${marks2})`, ...ids)) {
        mutedIds.add(m.user_id);
      }
    } catch { /* chat tables not created yet = nobody muted */ }
  }
  return rows.map((u) => ({
    // Contact fields masked per the requesting admin's rights; copy
    // actions are built from this response, so they copy the mask too.
    ...maskUserContact(publicUser(u), admin),
    chatMuted: mutedIds.has(u.id),
    toolsUsed: toolsByUser[u.id] || [],
    visits: visitsByUser[u.id]?.count || 0,
    lastVisitAt: visitsByUser[u.id]?.lastAt || null,
    accountsOnDevice: u.device_id ? deviceCounts[u.device_id] || 1 : null,
    duplicateDevice: Boolean(u.device_id && (deviceCounts[u.device_id] || 1) > 1),
  }));
}

// One user's full detail, same shape as the user lists. Used when the
// owner taps an account-holder visitor in Recent visits. Either the
// viewUsers or the viewVisits right is enough to open it.
export async function adminUserDetail(request, env, userId) {
  const admin = await requirePermission(request, env, "viewUsers", "viewVisits");
  await ensureUsersGenderColumn(env);
  // Detail carries approvalBlocked (via publicUser); make sure the
  // column exists so the value is the real stored state.
  await ensureUsersApprovalBlockedColumn(env);
  await ensureUsersProfileColumns(env);
  await ensurePresenceColumns(env);
  const user = await getUserById(env, userId);
  if (!user) throw new ApiError(404, "user_not_found", "User not found.");
  const [full] = await enrichUsers(env, [user], admin);
  return ok({ user: full });
}

export async function adminUsers(request, env, url) {
  const admin = await requirePermission(request, env, "viewUsers");
  const perms = effectivePermissions(admin);
  // The search below names users.gender; add the column first on
  // live databases created before it existed.
  await ensureUsersGenderColumn(env);
  // List rows feed the user-detail screen, including approvalBlocked
  // and the profile fields (qualification / about me / hobbies).
  await ensureUsersApprovalBlockedColumn(env);
  await ensureUsersProfileColumns(env);
  await ensurePresenceColumns(env);
  const category = (url.searchParams.get("category") || "all").toLowerCase();
  if (!(category in CATEGORIES)) {
    throw new ApiError(400, "category_invalid",
      "Category must be registered, waiting, approved, blocked, unverified or today.");
  }
  const search = normalizeSearch(url.searchParams.get("search") || "");
  const page = Math.max(1, Number.parseInt(url.searchParams.get("page") || "1", 10) || 1);
  const pageSize = 20;

  const where = [];
  const params = [];
  if (category === "today") {
    where.push("date(created_at, '+5 hours') = ?"); params.push(pakistanDate());
  } else if (CATEGORIES[category]) {
    where.push("status = ?"); params.push(CATEGORIES[category]);
  }
  // Exact contiguous substring: instr() finds the whole query inside the
  // lower-cased search_text; fields are newline-joined so matches cannot
  // span fields. No tokenising, no fuzzy matching.
  // Country search (owner rule 2026-12-18): "Pakistan" / "pak" /
  // "PK" must find the user even when search_text predates country
  // names, the stored country is only the code, or the country is
  // known only from the phone dial code. countrySearchSql matches
  // the stored code or the dial prefix; it can only be triggered by
  // a country name/code/alias, never by the number itself, so it is
  // safe with or without the viewPhone right (country is not masked).
  const countryClause = search
    ? countrySearchSql(search, {
        codeColumns: ["last_country"], whatsappColumn: "whatsapp",
      })
    : null;
  if (search && perms.viewPhone && perms.viewEmail) {
    // search_text already carries gender + مرد/عورت/دیگر for rows written
    // since 2026-12-17; the gender clauses also find older rows whose
    // search_text predates the column.
    where.push(`(instr(search_text, ?) > 0
      OR instr(lower(coalesce(gender, '')), ?) > 0
      OR instr(CASE gender WHEN 'male' THEN 'مرد' WHEN 'female' THEN 'عورت'
             WHEN 'other' THEN 'دیگر' ELSE '' END, ?) > 0
      ${countryClause ? `OR ${countryClause.sql}` : ""})`);
    params.push(search, search, search, ...(countryClause?.params || []));
  } else if (search) {
    // Contact privacy: search_text contains email + WhatsApp, so it
    // must NOT be searched when either right is off -- a match (or the
    // result count) would leak the hidden value. Search the allowed
    // fields explicitly instead, newline-joined like search_text so a
    // match still cannot span fields. Same field list as
    // userSearchFields in db.js, minus the hidden contact field(s).
    const cols = [
      "id", "name",
      ...(perms.viewEmail ? ["email"] : []),
      ...(perms.viewPhone ? ["whatsapp"] : []),
      "status", "gender", "qualification", "about_me", "hobbies",
      "user_city", "profile_fields",
      `CASE gender WHEN 'male' THEN 'مرد' WHEN 'female' THEN 'عورت'
         WHEN 'other' THEN 'دیگر' ELSE '' END`,
      "device_id", "device_name", "device_company", "os", "os_version",
      "app_version", "language", "last_city", "last_region", "last_country",
    ];
    where.push(`(instr(lower(${cols
      .map((c) => `coalesce(${c}, '')`).join(" || char(10) || ")}), ?) > 0
      ${countryClause ? `OR ${countryClause.sql}` : ""})`);
    params.push(search, ...(countryClause?.params || []));
  }
  const whereSql = where.length ? `WHERE ${where.join(" AND ")}` : "";

  const totalRow = await first(env, `SELECT COUNT(*) AS n FROM users ${whereSql}`, ...params);
  const total = totalRow?.n || 0;
  let rows = await all(
    env,
    `SELECT * FROM users ${whereSql} ORDER BY created_at DESC LIMIT ? OFFSET ?`,
    ...params, pageSize, (page - 1) * pageSize,
  );
  // Belt-and-braces: re-check with the JS helper so semantics stay exact
  // even if search_text is stale for a row.
  if (search) {
    rows = rows.filter((u) => exactSubstringMatch(
      userSearchFields(u, {
        includeEmail: perms.viewEmail, includeWhatsapp: perms.viewPhone,
      }), search));
  }

  return ok({
    users: await enrichUsers(env, rows, admin),
    category, search, page, pageSize, total,
    totalPages: Math.max(1, Math.ceil(total / pageSize)),
  });
}

async function setUserStatus(request, env, userId, action, ctx) {
  const actor = await requirePermission(request, env,
    action === "approve" ? "approveUsers" : "blockUsers");
  const user = await getUserById(env, userId);
  if (!user) throw new ApiError(404, "user_not_found", "User not found.");
  const now = nowIso();
  if (action === "approve") {
    // Admin approval also marks the email verified (manual override).
    await run(env,
      `UPDATE users SET status = 'approved', approved_at = ?,
         email_verified_at = COALESCE(email_verified_at, ?), updated_at = ? WHERE id = ?`,
      now, now, now, userId);
  } else if (action === "block") {
    if (user.status !== "blocked") {
      await run(env,
        `UPDATE users SET status = 'blocked', status_before_block = ?, blocked_at = ?,
           updated_at = ? WHERE id = ?`,
        user.status, now, now, userId);
    }
  } else if (action === "unblock") {
    const restore = ["approved", "waiting", "unverified"].includes(user.status_before_block)
      ? user.status_before_block : "approved";
    await run(env,
      "UPDATE users SET status = ?, status_before_block = NULL, blocked_at = NULL, updated_at = ? WHERE id = ?",
      restore, now, userId);
  }
  const fresh = await getUserById(env, userId);
  await run(env, "UPDATE users SET search_text = ? WHERE id = ?",
    buildSearchText(userSearchFields(fresh)), userId);
  await logSecurityEvent(env, `user_${action}`,
    `${user.email} by ${actor.email}`, clientIp(request), userId);
  if (action === "approve") {
    await schedulePush(ctx, notifyUserApproval(env, {
      userId,
      title: "Account approved",
      message: "Your BCW Tools Pro account is approved. "
        + "Open the app to enter.",
      target: "home",
    }));
  }
  const messages = {
    approve: "User approved. Their app will enter automatically on its next check.",
    block: "User blocked.",
    unblock: "User unblocked.",
  };
  return ok({ user: maskUserContact(publicUser(fresh), actor),
    status: fresh.status, message: messages[action] });
}

export function adminApprove(request, env, userId, ctx) { return setUserStatus(request, env, userId, "approve", ctx); }
export function adminBlock(request, env, userId, ctx) { return setUserStatus(request, env, userId, "block", ctx); }
export function adminUnblock(request, env, userId, ctx) { return setUserStatus(request, env, userId, "unblock", ctx); }

/**
 * Manual email verification override: for a user whose code email never
 * arrived. Owner always; team admin only if the owner turned on their
 * "Mark email verified" right (default OFF). Moves the user to waiting
 * for approval; approval itself is still a separate step.
 */
export async function adminMarkEmailVerified(request, env, userId) {
  const actor = await requirePermission(request, env, "markEmailVerified");
  const user = await getUserById(env, userId);
  if (!user) throw new ApiError(404, "user_not_found", "User not found.");
  if (user.status === "blocked") {
    throw new ApiError(409, "user_blocked",
      "This user is blocked. Unblock them first, then mark the email verified.");
  }
  const now = nowIso();
  const nextStatus = user.status === "approved" ? "approved" : "waiting";
  await run(env,
    `UPDATE users SET status = ?,
       email_verified_at = COALESCE(email_verified_at, ?), updated_at = ?
     WHERE id = ?`,
    nextStatus, now, now, userId);
  await run(env, "DELETE FROM email_verifications WHERE user_id = ?", userId);
  const fresh = await getUserById(env, userId);
  await run(env, "UPDATE users SET search_text = ? WHERE id = ?",
    buildSearchText(userSearchFields(fresh)), userId);
  await logSecurityEvent(env, "email_marked_verified",
    `${user.email} by ${actor.email}`, clientIp(request), userId);
  return ok({ user: maskUserContact(publicUser(fresh), actor), status: fresh.status,
    message: nextStatus === "approved"
      ? "Email marked verified. This user is already approved."
      : "Email marked verified. This user is now waiting for approval." });
}

/**
 * Approval-request block: stop (or re-allow) one user sending
 * approval requests -- profile approvals (including name
 * changes) and community
 * group/channel submissions. The account itself keeps working.
 * POST /api/admin/users/:id/approval-block { blocked: true|false }
 * Either the approveUsers OR the communityModeration right is
 * enough (requirePermission takes any-of keys); owner always passes.
 */
export async function adminSetApprovalBlock(request, env, userId) {
  const actor = await requirePermission(request, env,
    "approveUsers", "communityModeration");
  const body = await readBody(request);
  const raw = pick(body, "blocked", "approvalBlocked");
  if (raw === undefined || raw === null || raw === "") {
    throw new ApiError(400, "blocked_required",
      "Send blocked true to block approval requests, or blocked false to unblock.");
  }
  const blocked = raw === true || raw === 1
    || ["true", "1", "yes"].includes(String(raw).trim().toLowerCase());
  await ensureUsersApprovalBlockedColumn(env);
  const user = await getUserById(env, userId);
  if (!user) throw new ApiError(404, "user_not_found", "User not found.");
  await run(env,
    "UPDATE users SET approval_requests_blocked = ?, updated_at = ? WHERE id = ?",
    blocked ? 1 : 0, nowIso(), userId);
  const fresh = await getUserById(env, userId);
  await logSecurityEvent(env,
    blocked ? "approval_requests_blocked" : "approval_requests_unblocked",
    `${user.email} by ${actor.email}`, clientIp(request), userId);
  return ok({
    user: maskUserContact(publicUser(fresh), actor),
    approvalBlocked: blocked,
    blocked,
    message: blocked
      ? `Approval requests blocked for ${user.name}. They cannot send `
        + "name change or community approval requests."
      : `Approval requests unblocked for ${user.name}. They can send `
        + "approval requests again.",
  });
}

// ---------- Visits ----------

export async function adminVisits(request, env, url) {
  const admin = await requirePermission(request, env, "viewVisits");
  await ensurePresenceColumns(env);
  const perms = effectivePermissions(admin);
  const page = Math.max(1, Number.parseInt(url.searchParams.get("page") || "1", 10) || 1);
  const pageSize = 20;
  const date = cleanString(url.searchParams.get("date") || "", 10);
  // Exact contiguous substring across every shown field, same rule as
  // the user sections. Fields are newline-joined so a match cannot span
  // two fields; "guest" finds guest rows, "account holder" the rest.
  const search = normalizeSearch(url.searchParams.get("search") || "");
  const conditions = [];
  const params = [];
  if (date) { conditions.push("v.visit_date_pk = ?"); params.push(date); }
  if (search) {
    // Without viewEmail the email column is left out of the search
    // text entirely, so searching an email cannot match (or count)
    // a visitor. Visits carry no WhatsApp number, so viewPhone has
    // nothing to hide here; the phone is masked in user detail.
    const emailPart = perms.viewEmail
      ? "coalesce(u.email,'') || char(10) || " : "";
    // Country search, same rule as the user sections: "Pakistan"
    // finds visits stored with only the code PK, and account-holder
    // visits whose country is known from the phone dial code. The
    // clause triggers only on a country name/code/alias, so the
    // hidden number itself can never be searched or leaked.
    const countryClause = countrySearchSql(search, {
      codeColumns: ["v.country", "u.last_country"],
      whatsappColumn: "u.whatsapp",
    });
    conditions.push(`(instr(lower(
      coalesce(u.name,'') || char(10) || ${emailPart}
      coalesce(u.status,'') || char(10) ||
      CASE WHEN v.user_id IS NULL THEN 'guest no account' ELSE 'account holder' END || char(10) ||
      coalesce(v.device_company,'') || char(10) || coalesce(v.device_name,'') || char(10) ||
      coalesce(v.os,'') || char(10) || coalesce(v.os_version,'') || char(10) ||
      coalesce(v.language,'') || char(10) || coalesce(v.city,'') || char(10) ||
      coalesce(v.region,'') || char(10) || coalesce(v.country,'') || char(10) ||
      coalesce(v.app_version,'') || char(10) || coalesce(v.visited_at,'') || char(10) ||
      coalesce(u.created_at,'')), ?) > 0
      ${countryClause ? `OR ${countryClause.sql}` : ""})`);
    params.push(search, ...(countryClause?.params || []));
  }
  const where = conditions.length ? `WHERE ${conditions.join(" AND ")}` : "";
  const totalRow = await first(env,
    `SELECT COUNT(*) AS n FROM visits v LEFT JOIN users u ON u.id = v.user_id ${where}`,
    ...params);
  const rows = await all(env,
    `SELECT v.*, u.name AS user_name, u.email AS user_email, u.status AS user_status, u.created_at AS user_created_at,
            u.whatsapp AS user_whatsapp, u.last_country AS user_last_country,
            u.last_seen_at AS user_last_seen_at,
            u.presence_visibility AS user_presence_visibility
     FROM visits v LEFT JOIN users u ON u.id = v.user_id
     ${where}
     ORDER BY v.visited_at DESC LIMIT ? OFFSET ?`,
    ...params, pageSize, (page - 1) * pageSize);
  const byDate = await all(env,
    `SELECT visit_date_pk AS date, COUNT(*) AS visits, COUNT(DISTINCT device_id) AS devices
     FROM visits GROUP BY visit_date_pk ORDER BY visit_date_pk DESC LIMIT 30`);
  const today = pakistanDate();
  const todayRow = await first(env,
    `SELECT COUNT(*) AS n, COUNT(DISTINCT device_id) AS devices FROM visits WHERE visit_date_pk = ?`,
    today);
  return ok({
    visits: rows.map((v) => ({
      id: v.id, userId: v.user_id, deviceId: v.device_id || "",
      deviceName: v.device_name || "", deviceCompany: v.device_company || "",
      os: v.os || "", osVersion: v.os_version || "", appVersion: v.app_version || "",
      language: v.language || "",
      // Raw cf code for older clients, plus the resolved country
      // (countryCode/Name/Source/Label): this visit's connection
      // country first, then the account holder's stored country,
      // then their phone dial code; guests with no cf country are
      // honestly "not known yet". The number itself never leaves.
      country: v.country || "",
      ...countryFields(resolveCountry({
        connectionCode: v.country || v.user_last_country || "",
        whatsapp: v.user_whatsapp || "",
      })),
      city: v.city || "", region: v.region || "",
      name: v.user_name || "",
      // Guests have no email (stays ""); account holders' email is
      // masked without viewEmail, so copy built from this is masked.
      email: v.user_id ? maskContact(v.user_email || "", perms.viewEmail) : "",
      userStatus: v.user_status || "", registeredAt: v.user_created_at || "",
      // Presence for account holders (viewVisits surface; admin
      // shape). Guests have no account, so no presence.
      presence: v.user_id ? presenceOut({
        last_seen_at: v.user_last_seen_at,
        presence_visibility: v.user_presence_visibility,
      }, "admin") : null,
      datePk: v.visit_date_pk, visitedAt: v.visited_at,
    })),
    page, pageSize, total: totalRow?.n || 0,
    totalPages: Math.max(1, Math.ceil((totalRow?.n || 0) / pageSize)),
    todayPk: today, visitsToday: todayRow?.n || 0,
    uniqueDevicesToday: todayRow?.devices || 0,
    byDate: byDate.map((d) => ({ date: d.date, visits: d.visits, devices: d.devices })),
  });
}

// ---------- Settings / email / OTA publishing ----------

export async function adminGetSettings(request, env) {
  const actor = await requirePermission(request, env, "manageSettings", "emailSettings");
  // One batched settings read + parallel extras. This endpoint
  // used to run ~15-20 sequential database round-trips, which on
  // mobile data felt like the server kept disconnecting.
  const [map, email, communityModes, featureStates, featureTesterAccess, owner] =
    await Promise.all([
      getSettingsMap(env, ["announcement", "announcement_title",
        "announcement_body", "email_verification_enabled",
        "allow_vpn", "tool_visibility", "app_version"]),
      emailStatus(env),
      getCommunityModes(env),
      getFeatureStates(env),
      getFeatureTesterAccess(env),
      getOwner(env),
    ]);
  const announcementTitle = map.announcement_title || "";
  const announcementBody = map.announcement_body || "";
  const emailVerificationEnabled =
    (map.email_verification_enabled ?? "1") !== "0";
  const allowVpn = ["1", "true", "yes", "on"]
    .includes(String(map.allow_vpn || "").trim().toLowerCase());
  const communityWhatsappMode = communityModes.whatsapp_group;
  const communityYoutubeMode = communityModes.youtube_channel;
  const parseJson = (raw, fallback) => {
    if (raw === undefined || raw === null) return fallback;
    try { return JSON.parse(raw); } catch { return fallback; }
  };
  return ok({
    announcement: map.announcement || "",
    allowVpn,
    communityWhatsappMode,
    communityYoutubeMode,
    communityModes,
    settings: { announcementTitle, announcementBody, emailVerificationEnabled, allowVpn,
      communityWhatsappMode, communityYoutubeMode },
    toolVisibility: parseJson(map.tool_visibility, {}),
    featureStates,
    featureTesterAccess,
    email: hasPermission(actor, "emailSettings") ? email : null, // status only; key never returned
    recoveryKeySet: Boolean(owner?.recovery_key_hash),
    appVersion: parseJson(map.app_version, null),
  });
}

export async function adminSetSettings(request, env) {
  const actor = await requirePermission(request, env, "manageSettings", "emailSettings");
  const body = await readBody(request);
  const wantsSettings = ["announcement", "announcementTitle", "announcementBody",
    "emailVerificationEnabled", "allowVpn", "allow_vpn",
    "communityWhatsappMode", "community_whatsapp_mode",
    "communityYoutubeMode", "community_youtube_mode",
    "toolVisibility", "tool_visibility", "tools",
    "featureStates", "feature_states", "featureTesterAccess"]
    .some((k) => body[k] !== undefined);
  if (wantsSettings && !hasPermission(actor, "manageSettings")) {
    throw new ApiError(403, "permission_denied",
      "You do not have permission for announcements and settings. Ask the owner.");
  }
  const brevoKeyEarly = pick(body, "brevoApiKey", "brevo_api_key");
  if (typeof brevoKeyEarly === "string" && brevoKeyEarly.trim() &&
      !hasPermission(actor, "emailSettings")) {
    throw new ApiError(403, "permission_denied",
      "You do not have permission for email settings. Ask the owner.");
  }
  if (body.announcement !== undefined) {
    await setSetting(env, "announcement", cleanString(body.announcement, 2000));
  }
  if (body.announcementTitle !== undefined) {
    await setSetting(env, "announcement_title", cleanString(body.announcementTitle, 200));
  }
  if (body.announcementBody !== undefined) {
    await setSetting(env, "announcement_body", cleanString(body.announcementBody, 2000));
  }
  if (body.announcementTitle !== undefined || body.announcementBody !== undefined) {
    const title = cleanString(body.announcementTitle ?? await getSetting(env, "announcement_title", ""), 200);
    const text = cleanString(body.announcementBody ?? await getSetting(env, "announcement_body", ""), 2000);
    await setSetting(env, "announcement", [title, text].filter(Boolean).join("\n"));
  }
  if (body.emailVerificationEnabled !== undefined) {
    await setSetting(env, "email_verification_enabled",
      body.emailVerificationEnabled ? "1" : "0");
  }
  const allowVpnInput = body.allowVpn !== undefined ? body.allowVpn : body.allow_vpn;
  if (allowVpnInput !== undefined) {
    const on = allowVpnInput === true || allowVpnInput === 1 ||
      ["1", "true", "yes", "on"].includes(String(allowVpnInput).trim().toLowerCase());
    await setSetting(env, "allow_vpn", on ? "1" : "0");
    await logSecurityEvent(env, "allow_vpn_changed",
      `${on ? "on" : "off"} by ${actor.email}`, clientIp(request));
  }
  // Community modes need the manageSettings right (checked above via
  // wantsSettings); owner always passes.
  for (const [field, snake, key] of [
    ["communityWhatsappMode", "community_whatsapp_mode", "community_whatsapp_mode"],
    ["communityYoutubeMode", "community_youtube_mode", "community_youtube_mode"],
  ]) {
    const value = body[field] !== undefined ? body[field] : body[snake];
    if (value !== undefined) {
      const mode = String(value).trim().toLowerCase();
      if (!COMMUNITY_MODES.includes(mode)) {
        throw new ApiError(400, "community_mode_invalid",
          "Community mode must be off, on or hidden. "
          + "Off shows coming soon, on opens submissions, hidden hides the section.");
      }
      await setSetting(env, key, normalizeCommunityMode(mode));
      await logSecurityEvent(env, "community_mode_changed",
        `${key}=${mode} by ${actor.email}`, clientIp(request));
    }
  }
  // Feature control: partial { key: on|off|hidden } map, manageSettings
  // right checked above. Community keys also update the older modes.
  const featureInput = body.featureStates !== undefined
    ? body.featureStates : body.feature_states;
  if (featureInput !== undefined) {
    if (!featureInput || typeof featureInput !== "object"
        || Array.isArray(featureInput)) {
      throw new ApiError(400, "feature_states_invalid",
        "Feature states must be an object like "
        + "{\"tool:calculator\": \"off\"}.");
    }
    for (const [key, value] of Object.entries(featureInput)) {
      if (!FEATURE_KEYS.includes(key)
          || !FEATURE_STATES.includes(String(value).trim().toLowerCase())) {
        throw new ApiError(400, "feature_states_invalid",
          "Each feature state must be on, off or hidden, for a known "
          + "tool or feature. Off shows coming soon, hidden removes it.");
      }
    }
    await setFeatureStates(env, featureInput);
    await logSecurityEvent(env, "feature_states_changed",
      Object.entries(featureInput).map(([k, v]) => `${k}=${v}`).join(", ")
        .slice(0, 400) + ` by ${actor.email}`, clientIp(request));
  }
  // Per-feature tester access: partial { key: true|false } map.
  if (body.featureTesterAccess !== undefined) {
    const input = body.featureTesterAccess;
    if (!input || typeof input !== "object" || Array.isArray(input)) {
      throw new ApiError(400, "feature_tester_access_invalid",
        "Tester access must be an object like "
        + "{\"tool:cash-reader\": true}.");
    }
    for (const [key, value] of Object.entries(input)) {
      if (!FEATURE_KEYS.includes(key) || typeof value !== "boolean") {
        throw new ApiError(400, "feature_tester_access_invalid",
          "Each tester access value must be true or false, for a "
          + "known tool or feature.");
      }
    }
    await setFeatureTesterAccess(env, input);
    await logSecurityEvent(env, "feature_states_changed",
      Object.entries(input).map(([k, v]) => `${k}=testers:${v ? "on" : "off"}`)
        .join(", ").slice(0, 400) + ` by ${actor.email}`,
      clientIp(request));
  }
  // A Brevo key typed in settings is stored encrypted (see email.js).
  // An empty field must never erase the saved key.
  const brevoKey = pick(body, "brevoApiKey", "brevo_api_key");
  if (typeof brevoKey === "string" && brevoKey.trim()) {
    await saveBrevoApiKey(env, brevoKey);
    await logSecurityEvent(env, "brevo_key_saved", "", clientIp(request));
  }
  if (body.announcement !== undefined
      || body.announcementTitle !== undefined
      || body.announcementBody !== undefined
      || body.emailVerificationEnabled !== undefined) {
    await logSecurityEvent(env, "announcement_settings_changed",
      `by ${actor.email}`, clientIp(request));
  }
  const tools = pick(body, "toolVisibility", "tool_visibility", "tools");
  if (tools !== undefined) {
    if (!tools || typeof tools !== "object" || Array.isArray(tools)) {
      throw new ApiError(400, "tools_invalid", "Tool visibility must be an object like {\"calculator\": true}.");
    }
    const clean = {};
    for (const [k, v] of Object.entries(tools).slice(0, 100)) {
      clean[cleanString(k, 80)] = Boolean(v);
    }
    await setSetting(env, "tool_visibility", JSON.stringify(clean));
  }
  return adminGetSettings(request, env);
}

// ---------- Email settings (Brevo key saved from BCW Admin) ----------
// The owner pastes the Brevo API key once in the private BCW Admin app;
// no Cloudflare dashboard access is needed. The key is stored encrypted
// in D1 (see email.js), never returned, and an empty field never erases it.

export async function adminGetEmailSettings(request, env) {
  await requirePermission(request, env, "emailSettings");
  const email = await emailStatus(env);
  return ok({
    email,
    message: email.configured
      ? "Email verification is on. The key is saved. Now send a test email; it will go to your admin email."
      : "Email is not set up yet. Paste your Brevo API key and tap Save.",
  });
}

export async function adminSaveEmailSettings(request, env) {
  await requirePermission(request, env, "emailSettings");
  await rateLimit(env, `admin-email-settings:${clientIp(request)}`, 20, 3600);
  const body = await readBody(request);
  const brevoKey = pick(body, "brevoApiKey", "brevo_api_key", "apiKey", "key");
  const sender = pick(body, "senderEmail", "sender_email");
  // Optional owner-chosen sender address; default stays as configured.
  // Changing it is always the owner's explicit choice, never automatic.
  if (typeof sender === "string" && sender.trim()) {
    await saveSenderEmail(env, sender);
    await logSecurityEvent(env, "brevo_sender_saved", "", clientIp(request));
  }
  if (typeof brevoKey !== "string" || !brevoKey.trim()) {
    // Empty key field: keep whatever is already saved, erase nothing.
    const email = await emailStatus(env);
    return ok({
      email,
      message: email.configured
        ? `Saved. Mail will be sent from ${email.senderEmail}. The saved key was kept.`
        : "Paste your Brevo API key first, then tap Save.",
    });
  }
  const email = await saveBrevoApiKey(env, brevoKey);
  await logSecurityEvent(env, "brevo_key_saved", "", clientIp(request));
  return ok({
    email,
    message: `The key is saved. Mail will be sent from ${email.senderEmail}. Now send a test email; it will go to your admin email.`,
  });
}

export async function adminTestEmail(request, env) {
  await requirePermission(request, env, "emailSettings");
  await rateLimit(env, `admin-test-email:${clientIp(request)}`, 10, 3600);
  const body = await readBody(request).catch(() => ({}));
  const to = normalizeEmail(pick(body, "to", "email") || adminEmail(env));
  if (!isValidEmail(to)) throw new ApiError(400, "email_invalid", "Enter a valid email address.");
  const result = await sendTestEmail(env, to);
  // Brevo HTTP 201 = accepted for sending, NOT proof of delivery. Say so,
  // and point at the delivery check instead of claiming success.
  return ok({ sent: true, accepted: true, to, messageId: result.messageId,
    brevoStatus: result.brevoStatus,
    message: `Brevo accepted the test email for ${to}. Accepted is not the same as delivered. ` +
      "Wait one minute, check the inbox and Spam, then tap Check email delivery to see what Brevo did with it." });
}

/** Owner-only: why is email not arriving? (key, sender verification, events) */
export async function adminEmailDiagnostics(request, env) {
  await requirePermission(request, env, "emailSettings");
  await rateLimit(env, `admin-email-diagnostics:${clientIp(request)}`, 20, 3600);
  const diagnostics = await emailDiagnostics(env);
  // Store ONLY the latest report, overwriting the same settings key every
  // time (no history rows, capped at 20 emails, no key/code), so the
  // assistant can read it from D1 without the owner sending a screenshot.
  try {
    await setSetting(env, "email_diagnostics_latest", JSON.stringify({
      checkedAt: nowIso(),
      senderEmail: diagnostics.senderEmail,
      keySaved: diagnostics.keySaved,
      keyRestricted: diagnostics.keyRestricted,
      lines: diagnostics.lines,
      nextStep: diagnostics.nextStep,
      recentEmails: (diagnostics.recentEmails || []).slice(0, 20),
    }));
  } catch { /* diagnostics still return even if storing fails */ }
  return ok({ diagnostics,
    message: [...diagnostics.lines, diagnostics.nextStep].filter(Boolean).join(" ") });
}

/**
 * Publish OTA version info / bundle manifest (see README "OTA design").
 * Push: only when the body explicitly says notify: true (or
 * broadcastPush: true) does publishing also send the app-update
 * notification, so routine publishes never surprise members. The
 * owner-only POST /api/admin/push/broadcast-update sends it on its
 * own, e.g. after an APK publish that bypasses this endpoint.
 */
export async function adminSetAppVersion(request, env, ctx) {
  await requirePermission(request, env, "otaPublish");
  const body = await readBody(request);
  const version = cleanString(pick(body, "version"), 40);
  if (!version) throw new ApiError(400, "version_required", "Enter the new app version.");
  const info = {
    version,
    build: Number(pick(body, "build")) || null,
    minSupportedVersion: cleanString(pick(body, "minSupportedVersion", "min_supported_version"), 40) || null,
    minNativeVersion: cleanString(pick(body, "minNativeVersion", "min_native_version"), 40) || null,
    bundleUrl: cleanString(pick(body, "bundleUrl", "bundle_url"), 1000) || null,
    bundleSha256: cleanString(pick(body, "bundleSha256", "bundle_sha256"), 128) || null,
    mandatory: Boolean(pick(body, "mandatory")),
    releaseNotes: cleanString(pick(body, "releaseNotes", "release_notes"), 2000),
    publishedAt: nowIso(),
  };
  const app = pick(body, "app") === "admin" ? "admin" : "public";
  await setSetting(env, app === "admin" ? "app_version_admin" : "app_version", JSON.stringify(info));
  if (body.manifest && typeof body.manifest === "object") {
    await setSetting(env, app === "admin" ? "ota_manifest_admin" : "ota_manifest",
      JSON.stringify(body.manifest).slice(0, 200_000));
  }
  let push = null;
  if (body.notify === true || body.broadcastPush === true) {
    push = await notifyAppUpdate(env, {
      app, version,
      title: cleanString(pick(body, "pushTitle", "title"), 120),
      message: cleanString(pick(body, "pushMessage"), 500)
        || info.releaseNotes,
    });
  }
  void ctx;
  return ok({ appVersion: info, push,
    message: `Version ${version} published.` });
}

// ---------- Staged update release (owner 2026-12-20) ----------
// A new APK is published with stage "testers": only Owner/Admin-tag
// testers are offered it, ordinary users keep their installed version
// with no update screen. Making it public (stage "all") is the
// owner's OK: everyone is notified and the mandatory update screen
// appears on app open, as before.
export async function adminGetUpdateStage(request, env) {
  await requireAdmin(request, env);
  const out = {};
  for (const app of ["public", "admin"]) {
    const info = await getJsonSetting(env, `apk_info_${app}`, null) || {};
    out[app] = { versionName: info.versionName || "",
      versionCode: info.versionCode || null,
      stage: info.stage === "testers" ? "testers" : "all",
      mandatory: Boolean(info.mandatory) };
  }
  return ok({ updateStage: out });
}
export async function adminSetUpdateStage(request, env, ctx) {
  const admin = await requireAdmin(request, env);
  if (admin.role !== "owner") {
    throw new ApiError(403, "owner_only",
      "Only the owner can make an update public.");
  }
  const body = await readBody(request);
  const app = pick(body, "app") === "admin" ? "admin" : "public";
  const stage = pick(body, "stage") === "testers" ? "testers" : "all";
  const info = await getJsonSetting(env, `apk_info_${app}`, null);
  if (!info) throw new ApiError(404, "apk_not_published",
    "No APK update is published yet.");
  info.stage = stage;
  if (stage === "all") info.mandatory = true;
  await setSetting(env, `apk_info_${app}`, JSON.stringify(info));
  await logSecurityEvent(env, "update_stage_" + stage, app, clientIp(request));
  let push = null;
  if (stage === "testers" && app === "public") {
    // Clicking "send to testers only" again re-notifies every
    // tester, so a tester still on an old version gets the
    // download message without needing the Admin app.
    push = await notifyAllTesters(env, info);
  }
  if (stage === "all") {
    push = await notifyAppUpdate(env, { app,
      version: info.versionName || "",
      title: "BCW update available",
      message: info.releaseNotes || "A new BCW update is ready. Open the app to update." });
  }
  void ctx;
  return ok({ app, stage, versionName: info.versionName || "", push,
    message: stage === "all"
      ? "Update is now public. Everyone has been notified and will see the update screen when they open the app."
      : "Update is now for testers only. Ordinary users will not see it." });
}

// ---------- Update testers (owner 2026-12-20) ----------
// Separate testers besides Owner/Admin-tag: only they (plus
// Owner/Admin-tag) are offered a testers-stage update.
async function testerIds(env) {
  const v = await getJsonSetting(env, "update_testers", []);
  return Array.isArray(v) ? v.map(String) : [];
}
export async function isUpdateTester(env, userId) {
  return (await testerIds(env)).includes(String(userId));
}

// First tester update for a member still on an old public version:
// that old app's update check does not identify the member, so a
// testers-only update cannot appear inside it, and a non-admin
// tester has no Admin install button. The secure route is a
// message to the tester's own Gmail with BCW's download link plus
// the in-app notice (see auth.me); after installing that one
// version, later test updates arrive inside the app by themselves.
async function emailTesterFirstUpdate(env, user, info) {
  const version = info?.versionName || "";
  const link = "https://bcw-tools-pro-api.bcw786.workers.dev"
    + "/api/app/apk-file?app=public";
  const text = [
    "Assalam-o-Alaikum " + (user.name || "") + ",",
    "",
    "You are now a BCW update tester. Test version " + version
      + " of BCW Tools Pro is ready for you.",
    "",
    "Your installed app is an older version, so this first test "
      + "update cannot appear inside it. Please download it from "
      + "this BCW link:",
    link,
    "",
    "Open the downloaded file and tap Install. If the phone asks, "
      + "allow installing from your browser. Install it over your "
      + "present BCW Tools Pro; your account and data stay as they "
      + "are. After this one install, later test updates will "
      + "arrive inside the app by themselves.",
    "",
    "آپ اب BCW اپڈیٹ ٹیسٹر ہیں۔ ٹیسٹ ورژن " + version
      + " آپ کے لیے تیار ہے۔ آپ کی موجودہ ایپ پرانا ورژن ہے، اس لیے "
      + "یہ پہلی ٹیسٹ اپڈیٹ ایپ کے اندر نہیں آ سکتی۔ اوپر دیے گئے "
      + "BCW لنک سے ڈاؤن لوڈ کریں، ڈاؤن لوڈ شدہ فائل کھول کر Install "
      + "دبائیں۔ اگر فون پوچھے تو براؤزر سے انسٹال کی اجازت دیں۔ "
      + "موجودہ BCW Tools Pro کے اوپر ہی انسٹال کریں؛ آپ کا اکاؤنٹ "
      + "اور ڈیٹا ویسا ہی رہے گا۔ اس ایک انسٹال کے بعد اگلی ٹیسٹ "
      + "اپڈیٹس ایپ کے اندر خود آئیں گی۔",
    "",
    "Blind Communication World",
  ].join("\n");
  try {
    await sendEmail(env, { to: user.email,
      subject: "BCW test update " + version + " for you",
      text, html: "<p>" + text.replace(/&/g, "&amp;")
        .replace(/</g, "&lt;").replace(/\n/g, "<br>") + "</p>" });
    return { sent: true };
  } catch (e) {
    return { sent: false, error: String(e?.message || e).slice(0, 200) };
  }
}
async function notifyAllTesters(env, info) {
  const ids = await testerIds(env);
  let pushed = 0, emailed = 0;
  for (const id of ids.slice(0, 50)) {
    const user = await getUserById(env, id);
    if (!user || !user.email) continue;
    try {
      await notifyTestUpdateToUser(env,
        { userId: id, version: info?.versionName || "" });
      pushed++;
    } catch { /* push is best-effort; email still goes */ }
    const r = await emailTesterFirstUpdate(env, user, info);
    if (r.sent) emailed++;
  }
  return { testers: ids.length, pushed, emailed };
}

export async function adminListTesters(request, env, url) {
  await requireAdmin(request, env);
  const ids = await testerIds(env);
  let testers = [];
  if (ids.length) {
    const rows = await all(env,
      `SELECT id, name, email, status FROM users WHERE id IN (${ids.map(() => "?").join(",")})`,
      ...ids);
    testers = rows.map((u) => ({ id: u.id, name: u.name || "",
      email: u.email || "", status: u.status || "" }));
  }
  const q = cleanString(url?.searchParams?.get("q") || "", 120).toLowerCase();
  let candidates = [];
  if (q) {
    const rows = await all(env,
      `SELECT id, name, email, status FROM users
       WHERE lower(name) LIKE ? OR lower(email) LIKE ?
       ORDER BY lower(name) ASC LIMIT 20`, `%${q}%`, `%${q}%`);
    candidates = rows.map((u) => ({ id: u.id, name: u.name || "",
      email: u.email || "", status: u.status || "",
      isTester: ids.includes(String(u.id)) }));
  }
  return ok({ testers, candidates });
}
export async function adminSetTester(request, env) {
  const admin = await requireAdmin(request, env);
  if (admin.role !== "owner") throw new ApiError(403, "owner_only",
    "Only the owner can change update testers.");
  const body = await readBody(request);
  const userId = cleanString(pick(body, "userId", "user_id"), 80);
  const make = pick(body, "make") !== false;
  const user = await getUserById(env, userId);
  if (!user) throw new ApiError(404, "user_not_found", "Member not found.");
  let ids = await testerIds(env);
  if (make && !ids.includes(String(userId))) ids.push(String(userId));
  if (!make) ids = ids.filter((x) => x !== String(userId));
  await setSetting(env, "update_testers", JSON.stringify(ids));
  await logSecurityEvent(env, make ? "update_tester_added" : "update_tester_removed",
    user.email || "", clientIp(request));
  let push = null;
  let email = null;
  if (make) {
    const info = await getJsonSetting(env, "apk_info_public", null) || {};
    if (info.stage === "testers") {
      push = await notifyTestUpdateToUser(env,
        { userId, version: info.versionName || "" });
      email = await emailTesterFirstUpdate(env, user, info);
    }
  }
  return ok({ userId, isTester: make, name: user.name || "", push, email,
    message: make ? `${user.name || user.email} is now an update tester. Test updates will go to them.`
      : `${user.name || user.email} is no longer an update tester.` });
}
