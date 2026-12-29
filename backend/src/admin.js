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
  exactSubstringMatch, companyFromModel,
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
  MEMBER_PERMISSION_KEYS, getMemberFeatureOverrides,
  setMemberFeatureOverride, resetMemberFeatureOverrides,
  ownerUserId,
  manualAccountApprovalOn, MANUAL_ACCOUNT_APPROVAL_KEY,
  ADMIN_USER_ID, ADMIN_SESSION_DAYS, userSearchFields,
} from "./db.js";
import { buildSearchText } from "./util.js";
import {
  resolveCountry, countryFields, countrySearchSql,
} from "./country.js";
import { emailStatus, emailDiagnostics, saveGmailAppPassword, saveEmailProvider, saveSenderEmail, saveSenderName, sendTestEmail } from "./email.js";
import {
  presenceOut, touchAdminPresence, ensurePresenceColumns,
  isOnline, onlineWhere, onlineCutoffs,
} from "./presence.js";
import {
  notifyUserApproval, notifyAppUpdate, notifyTestUpdateToUser, schedulePush, pushStatus,
  notifyOwnerSecurity,
} from "./push.js";
import { featureOpeningNote, FEATURE_NOTE_NAMES } from "./changelog.js";
import {
  PUBLIC_DOWNLOAD_KEY, publicDownloadSnapshot,
} from "./publicdownload.js";
import {
  EXTRA_CONTROL_DEFS, EXTRA_CONTROL_KEYS, getExtraControls,
  setExtraControls, extraControlDefinitions, cleanExtraControlValue,
} from "./extracontrols.js";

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
  // Granular rights split from the broad rights above (owner order
  // 2026-12-21). Every one defaults OFF for a new team admin; the
  // Owner turns on only what that admin needs. A stored row from
  // before these keys existed derives each from its old broad
  // right (see effectivePermissions), so nobody loses work they
  // were already trusted with until the Owner edits their rights.
  "profileApprovals", "chatReply", "reportsModeration",
  "manageAnnouncements", "manageFeatureControl",
  "manageExtraControls",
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
  "passwordHelp", "passwordHelpWhatsapp",
  // Account safety (owner order 2026-12-21): unblocking,
  // deleting a member account and approving a Gmail change
  // are separate dangerous rights. All default OFF, owner
  // always, and only the Owner may give or take them.
  "unblockUsers", "deleteUsers", "emailChange",
  // Submit your development (owner order 2026-12-21): holder may
  // submit feature/code packages for Owner review in a quarantine.
  // Default OFF; only the Owner may give or take it. It never runs
  // code live and approval never publishes anything.
  "submitDevelopment",
  // Members by category / survey (owner order 2026-12-21):
  // counts and member lists by country, city, gender, device
  // and more. Default OFF, owner always, only the Owner may
  // give or take it; viewUsers is also required, and phone /
  // email stay governed by their own rights.
  "memberSurvey",
  // Delete all Admin-team chats (owner order 2026-12-22): bulk
  // delete of every inbox with its messages and stored voice/file
  // objects. Default OFF, owner always, only the Owner may give
  // or take it. Clearing messages while keeping the inbox list
  // stays under chatModeration.
  "chatDeleteAll",
  // Delete polls (owner order 2026-12-22): holder may delete
  // ordinary polls from BCW Admin. Default OFF, owner always,
  // only the Owner may give or take it. An official Owner poll
  // can never be deleted by a team admin, right or no right.
  "pollDelete",
  // Broadcast to all users from Admin team messages (owner
  // order 2026-12-24): direct send in the combined feed goes
  // to every approved user. Owner only at first; this right
  // defaults OFF for every admin and only the Owner may give
  // or take it. Without it the writing box is not shown.
  "chatBroadcast",
  // Personal-message reports (owner order 2026-12-24): view
  // and handle reports about personal 1-to-1 messages in the
  // Reports hub. Default OFF for every admin; otherwise Owner
  // only. Only the Owner may give or take it.
  "personalReports",
  // Clear all personal messages (owner order 2026-12-25):
  // holder may see personal storage counts and clear every
  // personal message/file from the server for everyone
  // (friends and empty inbox names stay; submitted reports
  // stay). Default OFF for every admin, Owner always, and
  // only the Owner may give or take it.
  "personalClearAll",
];
export const DEFAULT_PERMISSIONS = Object.freeze(
  // Owner order 2026-12-21: a new team admin starts with NO
  // rights, except Chat reply, which defaults ON for every
  // admin (owner order 2026-12-24; the Owner can still turn
  // it off per admin). Broadcast to all users defaults OFF.
  Object.fromEntries(PERMISSION_KEYS.map(
    (k) => [k, k === "chatReply"])));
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
    // legacy row with nothing stored gets the defaults (all off).
    out[k] = stored ? Boolean(stored[k]) : DEFAULT_PERMISSIONS[k];
  }
  if (stored) {
    // Granular rights added 2026-12-21: a row stored before they
    // existed has no key for them. Derive each from the broad
    // right it was split from, so an admin already trusted with
    // the broad right keeps that part of the work. Once the Owner
    // saves rights from a current client every key is stored and
    // this derivation no longer applies.
    const derive = (key, parents) => {
      if (!(key in stored)) {
        out[key] = parents.some((parent) => Boolean(stored[parent]));
      }
    };
    derive("profileApprovals", ["approveUsers"]);
    // Chat reply defaults ON for every admin (2026-12-24):
    // a stored row with no chatReply key gets it on; an
    // explicitly stored false (Owner turned it off) stays off.
    if (!("chatReply" in stored)) out.chatReply = true;
    derive("reportsModeration",
      ["chatModeration", "voiceRoomModeration"]);
    derive("manageAnnouncements", ["manageSettings"]);
    derive("manageFeatureControl", ["manageSettings"]);
    derive("manageExtraControls", ["manageSettings"]);
  }
  return out;
}
export function hasPermission(admin, key) {
  return Boolean(effectivePermissions(admin)[key]);
}

// Extra controls are delegated in two steps (owner order
// 2026-12-21): first the manageExtraControls right, then, under
// it, each individual control on or off for that admin. The
// individual choices live inside the permissions JSON as
// extraControlRights, so no new table is needed. A row stored
// before individual choices existed, whose admin already held
// the master right, keeps every control until the Owner saves
// rights again; a new admin starts with every control off.
export function effectiveExtraControlRights(admin) {
  const all = (v) => Object.fromEntries(
    EXTRA_CONTROL_KEYS.map((k) => [k, v]));
  if (!admin) return all(false);
  if (admin.role === "owner") return all(true);
  if (!hasPermission(admin, "manageExtraControls")) return all(false);
  let stored = null;
  if (admin.permissions && typeof admin.permissions === "object") {
    stored = admin.permissions;
  } else if (typeof admin.permissions === "string"
      && admin.permissions.trim()) {
    try { stored = JSON.parse(admin.permissions); } catch { stored = null; }
  }
  const chosen = stored && typeof stored.extraControlRights === "object"
    && !Array.isArray(stored.extraControlRights)
    ? stored.extraControlRights : null;
  if (!chosen) return all(true); // legacy master-right holder
  return Object.fromEntries(EXTRA_CONTROL_KEYS.map(
    (k) => [k, Boolean(chosen[k])]));
}
export function hasExtraControlRight(admin, key) {
  return Boolean(effectiveExtraControlRights(admin)[key]);
}
export function sanitizeExtraControlRights(input, actor, current) {
  const out = current
    ? { ...effectiveExtraControlRights(current) }
    : Object.fromEntries(EXTRA_CONTROL_KEYS.map((k) => [k, false]));
  // A legacy holder with no stored choices reads as all-on above;
  // when the Owner now saves an explicit list, that list wins.
  if (input && typeof input === "object" && !Array.isArray(input)) {
    for (const k of EXTRA_CONTROL_KEYS) {
      if (k in input) out[k] = Boolean(input[k]);
    }
  }
  if (actor && actor.role !== "owner") {
    const mine = effectiveExtraControlRights(actor);
    for (const k of EXTRA_CONTROL_KEYS) if (!mine[k]) out[k] = false;
  }
  return out;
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
    out.passwordHelpWhatsapp = current
      ? Boolean(effectivePermissions(current).passwordHelpWhatsapp)
      : false;
    // Dangerous account rights are Owner-granted only, even
    // if the non-owner manager personally holds one.
    for (const k of ["unblockUsers", "deleteUsers", "emailChange",
      "submitDevelopment", "memberSurvey", "chatDeleteAll",
      "pollDelete", "chatBroadcast", "personalReports",
      "personalClearAll"]) {
      out[k] = current
        ? Boolean(effectivePermissions(current)[k]) : false;
    }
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
      presence_state: a.presence_state
        || a.linked_presence_state || null,
    }, "admin"),
    lastSeenAt: [a.last_seen_at, a.linked_last_seen_at]
      .filter(Boolean).sort().pop() || null,
    permissions: effectivePermissions(a),
    extraControlRights: effectiveExtraControlRights(a),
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

/**
 * Owner alert for a team admin's sensitive action (held audit
 * 2026-12-21). Best-effort push; the activity log remains the record.
 * The Owner's own actions never alert the Owner.
 */
export async function alertOwnerOfAdminAction(env, actor, message) {
  if (!actor || actor.role === "owner") return;
  try {
    await notifyOwnerSecurity(env, {
      title: "Admin security",
      message: `${actor.email}: ${message}`,
      target: "admin-activity-log",
    });
  } catch { /* log entry already written */ }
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
    extraControlRights: effectiveExtraControlRights(admin),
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
    extraControlRights: effectiveExtraControlRights(admin),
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
  // Owner-only (held audit 2026-12-21): a delegated manageAdmins
  // holder could add a sock-puppet admin that survives their own
  // removal, or reset another admin's password and sign in with
  // that admin's rights (including owner-granted passwordHelp /
  // cricketApprove). Team management is therefore the Owner's alone;
  // the manageAdmins right no longer opens it on the server.
  await requireOwner(request, env);
  const rows = await all(env,
    `SELECT a.*, u.name AS linked_member_name,
       u.status AS linked_member_status, u.email AS linked_member_email,
       u.last_seen_at AS linked_last_seen_at,
       u.presence_state AS linked_presence_state
     FROM admins a LEFT JOIN users u ON u.id = a.linked_user_id
     ORDER BY CASE a.role WHEN 'owner' THEN 0 ELSE 1 END,
       a.created_at ASC`);
  return ok({ admins: rows.map(publicAdmin), total: rows.length });
}

export async function adminAddAdmin(request, env) {
  const owner = await requireOwner(request, env);
  await rateLimit(env, `admin-add-admin:${clientIp(request)}`, 20, 3600);
  const body = await readBody(request);
  const email = normalizeEmail(pick(body, "email"));
  const adminName = cleanString(pick(body, "name"), 120);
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
  permissions.extraControlRights = sanitizeExtraControlRights(
    pick(body, "extraControlRights")
      ?? pick(body, "permissions")?.extraControlRights, owner);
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
  const actor = await requireOwner(request, env);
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
  const actor = await requireOwner(request, env);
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
  const actor = await requireOwner(request, env);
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

/** Edit one team admin's rights (Owner only; see adminListAdmins). */
export async function adminSetAdminPermissions(request, env, id) {
  const actor = await requireOwner(request, env);
  const target = await loadTeamAdmin(env, id); // owner target -> 403
  if (actor.id === target.id) {
    throw new ApiError(403, "self_protected",
      "You cannot change your own rights. Ask the owner.");
  }
  const body = await readBody(request);
  const permissions = sanitizePermissions(pick(body, "permissions") ?? body, actor, target);
  permissions.extraControlRights = sanitizeExtraControlRights(
    pick(body, "extraControlRights")
      ?? pick(body, "permissions")?.extraControlRights
      ?? body.extraControlRights, actor, target);
  await run(env, "UPDATE admins SET permissions = ? WHERE id = ?",
    JSON.stringify(permissions), target.id);
  const on = PERMISSION_KEYS.filter((k) => permissions[k]).join(", ") || "none";
  const extraOn = EXTRA_CONTROL_KEYS
    .filter((k) => permissions.extraControlRights[k]).join(", ") || "none";
  await logSecurityEvent(env, "admin_permissions_changed",
    `${target.email} rights: ${on}; extra controls: ${extraOn} (by ${actor.email})`, clientIp(request));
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
       u.last_seen_at AS linked_last_seen_at,
       u.presence_state AS linked_presence_state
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
  // Owner-only linking of a Gmail-verified, unblocked member
  // (both checked above) approves a waiting account (legacy
  // rows may still say 'pending'): the Owner has personally
  // confirmed this admin.
  if (member.status === "waiting" || member.status === "pending") {
    await run(env,
      `UPDATE users SET status = 'approved',
         approved_at = COALESCE(approved_at, ?), updated_at = ?
       WHERE id = ?`,
      now, now, member.id);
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
  "admin_removed", "admin_disabled", "admin_enabled",
  "admin_permissions_changed",
  "admin_role_changed", "admin_password_reset_by_owner",
  "admin_identity_linked", "admin_tag_shown", "admin_tag_hidden",
  "admin_identity_unlinked", "user_approve", "user_auto_approved",
  "user_block",
  "user_unblock", "email_marked_verified",
  "approval_requests_blocked", "approval_requests_unblocked",
  "profile_approval_approved", "profile_approval_rejected",
  "community_approved", "community_rejected", "community_removed",
  "community_members_set", "community_mode_changed",
  "feature_states_changed", "member_permissions_changed",
  "allow_vpn_changed",
  "announcement_settings_changed", "extra_controls_changed",
  "email_key_saved",
  "email_sender_saved", "chat_admin_reply", "chat_admin_voice_reply",
  "chat_message_deleted", "chat_public_cleared", "chat_user_muted",
  "chat_user_unmuted", "chat_thread_message_deleted",
  "chat_thread_cleared", "admin_thread_blocked",
  "admin_thread_unblocked", "push_update_broadcast",
  "report_seen", "report_resolved", "message_report_seen",
  "admin_activity_log_cleared",
  "password_help_requested", "password_help_approved",
  "password_help_rejected", "password_help_used",
  // Held audit 2026-12-21: these sensitive actions were logged but
  // never shown in the Owner's log (missing from this list).
  "update_stage_all", "update_stage_testers",
  "update_tester_added", "update_tester_removed",
  "ota_version_published", "admin_password_changed",
  "admin_password_reset", "admin_recovery_key_changed",
  "community_rechecked", "tool_visibility_changed",
  "account_deleted_by_admin", "account_deleted_by_member",
  "email_change_requested", "email_change_approved",
  "email_change_rejected", "email_change_completed",
  "email_change_code_resent", "email_change_cancelled",
  "development_submission_started", "development_submission_sent",
  "development_file_downloaded",
  "development_submission_approved_for_review",
  "development_submission_rejected",
  "development_submission_deleted", "development_tool_opened",
  "development_project_deleted",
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
  admin_disabled: "Admin disabled",
  admin_enabled: "Admin enabled",
  admin_permissions_changed: "Admin rights changed",
  admin_role_changed: "Admin role changed",
  admin_password_reset_by_owner: "Admin password reset by owner",
  admin_identity_linked: "Admin identity linked to a member account",
  admin_tag_shown: "Admin tag shown",
  admin_tag_hidden: "Admin tag hidden",
  admin_identity_unlinked: "Admin identity link removed",
  user_approve: "Member approved",
  user_auto_approved: "Member approved automatically after Gmail verification",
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
  member_permissions_changed: "Member Permissions changed",
  allow_vpn_changed: "VPN allowance changed",
  announcement_settings_changed: "Announcement settings changed",
  extra_controls_changed: "Extra controls changed",
  email_key_saved: "Email sending key saved",
  email_sender_saved: "Email sender saved",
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
  update_stage_all: "Update made public",
  update_stage_testers: "Update kept for testers only",
  update_tester_added: "Update tester added",
  update_tester_removed: "Update tester removed",
  ota_version_published: "App update published",
  admin_password_changed: "Admin password changed",
  admin_password_reset: "Admin password reset with recovery key",
  admin_recovery_key_changed: "Admin recovery key changed",
  community_rechecked: "Community link rechecked",
  tool_visibility_changed: "Tool visibility changed",
  account_deleted_by_admin: "Member account deleted by Admin",
  account_deleted_by_member: "Member deleted own account",
  email_change_requested: "Gmail change requested",
  email_change_approved: "Gmail change approved",
  email_change_rejected: "Gmail change rejected",
  email_change_completed: "Gmail changed",
  email_change_code_resent: "Gmail change code resent",
  email_change_cancelled: "Gmail change cancelled",
  development_submission_started: "Development submission started",
  development_submission_sent: "Development submitted for review",
  development_file_downloaded: "Development file downloaded by Owner",
  development_submission_approved_for_review:
    "Development accepted for review only",
  development_submission_rejected: "Development submission rejected",
  development_submission_deleted: "Development submission deleted",
  development_tool_opened: "Coding tool opened",
  development_project_deleted: "Coding tool project deleted",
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
  // Waiting accounts exist only for the Owner and admins
  // holding the Approve users right (default Off): without
  // that right there is no waiting count, and the totals
  // below exclude waiting accounts so their number cannot
  // be worked out by subtraction either.
  const canApproveUsers = hasPermission(me, "approveUsers");
  // Legacy rows may still carry status 'pending' for waiting.
  const waitingAll = (byStatus.waiting || 0) + (byStatus.pending || 0);
  const waiting = canApproveUsers ? waitingAll : 0;
  const visibleTotal = canApproveUsers ? total : total - waitingAll;
  let registeredToday = registeredTodayRow?.n || 0;
  if (!canApproveUsers) {
    const waitingToday = await first(env,
      `SELECT COUNT(*) AS n FROM users
        WHERE status IN ('waiting', 'pending')
          AND date(created_at, '+5 hours') = ?`, today)
      .catch(() => null);
    registeredToday = Math.max(0,
      registeredToday - (waitingToday?.n || 0));
  }
  // Approvals hub total: profile approvals + community submissions.
  // Waiting new users are NOT in the hub; they stay in their own
  // Users / Waiting for approval section (categories.waiting).
  // All approval/report counts in ONE parallel round: these used
  // to run one after another, so the dashboard refresh crawled.
  const safe = (fn) => fn().catch(() => 0);
  const [profileCounts, pendingCommunity, unreadMessageReports,
      unreadVoiceRoomReports, pendingEventRequests,
      pendingCricketRequests] = await Promise.all([
    hasPermission(me, "profileApprovals")
      ? (await import("./profile.js")).pendingProfileApprovalCounts(env)
      : Promise.resolve({ total: 0, withNameChange: 0 }),
    hasPermission(me, "communityModeration")
      ? (await import("./community.js")).pendingCommunityCounts(env)
      : Promise.resolve({ whatsapp_group: 0, youtube_channel: 0,
          whatsapp_channel: 0, total: 0 }),
    hasPermission(me, "reportsModeration")
      ? safe(async () => (await import("./chat.js")).unreadReportCount(env))
      : Promise.resolve(0),
    hasPermission(me, "reportsModeration")
      || hasPermission(me, "voiceRoomModeration")
      ? safe(async () => (await import("./voiceroom.js"))
          .unreadVoiceRoomReportCount(env))
      : Promise.resolve(0),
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
  const pendingEmailChange = hasPermission(me, "emailChange")
    ? await safe(async () => (await import("./accounts.js"))
        .pendingEmailChangeCount(env))
    : 0;
  const pendingDevelopment = hasPermission(me, "submitDevelopment")
    ? await safe(async () => {
        const dev = await import("./development.js");
        await dev.ensureDevelopmentTables(env);
        const row = me.role === "owner"
          ? await first(env, "SELECT COUNT(*) AS n FROM dev_submissions WHERE status = 'pending'")
          : await first(env, "SELECT COUNT(*) AS n FROM dev_submissions WHERE status = 'pending' AND admin_id = ?", me.id);
        return Number(row?.n || 0);
      })
    : 0;
  // Members online in the public app right now (owner order
  // 2026-12-22): shown on the BCW Admin opening screen like
  // public Home. Public-app presence only, never Admin-app.
  const membersOnline = await safe(async () => {
    await ensurePresenceColumns(env);
    const row = await first(env,
      `SELECT COUNT(*) AS n FROM users
        WHERE status = 'approved' AND ${onlineWhere()}`,
      ...onlineCutoffs());
    return Number(row?.n || 0);
  });
  const pendingProfileApprovals = profileCounts.total;
  const pendingNameChanges = profileCounts.withNameChange;
  return ok({
    membersOnline,
    // So BCW Admin can show/hide the Waiting section and say
    // whether new accounts approve themselves; the server
    // enforces both regardless of what the client shows.
    canApproveUsers,
    manualAccountApproval: await manualAccountApprovalOn(env),
    totalUsers: visibleTotal,
    registeredUsers: visibleTotal,
    waitingUsers: waiting,
    pendingUsers: waiting,
    approvedUsers: byStatus.approved || 0,
    blockedUsers: byStatus.blocked || 0,
    unverifiedUsers: byStatus.unverified || 0,
    registeredToday,
    today: registeredToday,
    categories: {
      registered: visibleTotal, waiting, pending: waiting,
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
    pendingCommunityWhatsappChannel: pendingCommunity.whatsapp_channel,
    pendingCommunity: pendingCommunity.total,
    pendingEventRequests,
    pendingCricketRequests,
    pendingPasswordHelp,
    pendingEmailChange,
    pendingDevelopment,
    // Hub total excludes waiting new users (own Users section).
    pendingApprovalsTotal: pendingProfileApprovals
      + pendingCommunity.total + pendingEventRequests
      + pendingCricketRequests + pendingPasswordHelp
      + pendingEmailChange,
    approvalsHub: {
      profileApprovals: pendingProfileApprovals,
      whatsappGroups: pendingCommunity.whatsapp_group,
      youtubeChannels: pendingCommunity.youtube_channel,
      whatsappChannels: pendingCommunity.whatsapp_channel,
      eventRequests: pendingEventRequests,
      cricketRequests: pendingCricketRequests,
      passwordHelp: pendingPasswordHelp,
      emailChange: pendingEmailChange,
      total: pendingProfileApprovals + pendingCommunity.total
        + pendingEventRequests + pendingCricketRequests
        + pendingPasswordHelp + pendingEmailChange,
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
  // A waiting account's detail (and its Approve action in
  // the client) is only for the Owner / Approve users right.
  if ((user.status === "waiting" || user.status === "pending")
      && !hasPermission(admin, "approveUsers")) {
    throw new ApiError(403, "permission_denied",
      "You do not have permission for waiting accounts. "
      + "Ask the owner to turn on Approve users in Admin team, Rights.");
  }
  const [full] = await enrichUsers(env, [user], admin);
  // Blocked history for this member (owner order 2026-12-21):
  // latest block/unblock events, newest first. The Blocked
  // users list itself keeps the same exact search as every
  // other user list; this gives the history inside the member.
  let blockHistory = [];
  try {
    const events = await all(env,
      `SELECT type, detail, created_at FROM security_events
        WHERE user_id = ? AND type IN ('user_block', 'user_unblock')
        ORDER BY created_at DESC, id DESC LIMIT 20`, userId);
    blockHistory = events.map((e) => ({
      action: e.type === "user_block" ? "blocked" : "unblocked",
      detail: String(e.detail || ""),
      createdAt: e.created_at,
    }));
  } catch { /* history is best-effort; detail still opens */ }
  return ok({ user: { ...full, blockHistory } });
}

// ---------- Member Permissions (Admin-only, per member) ----------
// Inside each member's profile in BCW Admin (owner order
// 2026-12-27): Default follows global Feature Control, Always
// On opens that one facility for this one member, Always Off
// closes it for them, reset returns everything to Default.
// Server-enforced in db.js featureAllowedForUser /
// assertFeatureOn / featureAllowedStrictForUser and the
// attachment/poll/public-voice gates. Nothing here is ever
// sent to other members; the member only receives their own
// effective feature states. Right: manageFeatureControl
// (Owner always). The Owner account can never be restricted:
// overrides for it are refused outright.
async function requireMemberPermissions(request, env, userId) {
  const admin = await requirePermission(
    request, env, "manageFeatureControl");
  const user = await getUserById(env, userId);
  if (!user) {
    throw new ApiError(404, "user_not_found", "Member not found.");
  }
  const ownerId = await ownerUserId(env);
  const isOwner = Boolean(ownerId)
    && String(user.id) === String(ownerId);
  return { admin, user, isOwner };
}
async function memberPermissionsOut(env, user, isOwner) {
  const [overrides, featureStates] = await Promise.all([
    getMemberFeatureOverrides(env, user.id),
    getFeatureStates(env),
  ]);
  return {
    userId: user.id, name: user.name || "", isOwner,
    // Only facilities that can be set per member; the Admin
    // screen labels them from FeatureStates.ITEMS.
    keys: MEMBER_PERMISSION_KEYS,
    overrides, featureStates,
  };
}
export async function adminGetMemberPermissions(
    request, env, userId) {
  const { user, isOwner } = await requireMemberPermissions(
    request, env, userId);
  return ok(await memberPermissionsOut(env, user, isOwner));
}
export async function adminSetMemberPermissions(
    request, env, userId) {
  const { admin, user, isOwner } =
    await requireMemberPermissions(request, env, userId);
  if (isOwner) {
    throw new ApiError(403, "owner_never_excluded",
      "The Owner is never excluded from any facility, so "
      + "Member Permissions cannot be set on the Owner account.");
  }
  const body = await readBody(request, 8192);
  let detail;
  if (body.resetAll === true || body.reset_all === true) {
    await resetMemberFeatureOverrides(env, user.id);
    detail = "all reset to Default";
  } else {
    const key = cleanString(
      pick(body, "featureKey", "feature_key", "key"), 80);
    const value = cleanString(pick(body, "value"), 20)
      .toLowerCase();
    // setMemberFeatureOverride validates key + value.
    await setMemberFeatureOverride(env, user.id, key, value);
    detail = `${key}=${value}`;
  }
  await logSecurityEvent(env, "member_permissions_changed",
    `${user.email || user.id}: ${detail} by ${admin.email}`,
    clientIp(request));
  await alertOwnerOfAdminAction(env, admin,
    `changed Member Permissions for ${user.name || user.email}`);
  const out = await memberPermissionsOut(env, user, isOwner);
  return ok({ ...out,
    message: body.resetAll === true || body.reset_all === true
      ? `Member Permissions for ${user.name || "this member"} `
        + "are back to Default. Global Feature Control "
        + "decides everything again."
      : "Member Permission saved. It applies to this member "
        + "only and is not shown to other members." });
}

// ---------- Members by category / survey ----------
// Owner order 2026-12-21: Admin panel survey. Select country
// lists only countries members actually come from, with counts;
// a member from a new country adds that country by itself
// because the list is built from the members table every time,
// never from a fixed list. Same for status, gender, city,
// device company/model, Android version, app version, joined
// month, online state, language and email verified.
// Rights: memberSurvey (default off, Owner-granted only) AND
// viewUsers are both required. Phone/email in the member lists
// stay masked by viewPhone/viewEmail exactly as elsewhere.
export const MEMBER_CATEGORY_GROUPS = [
  { key: "country", label: "Country", selectLabel: "Select country" },
  { key: "status", label: "Status", selectLabel: "Select status" },
  { key: "gender", label: "Gender", selectLabel: "Select gender" },
  { key: "city", label: "City", selectLabel: "Select city" },
  { key: "deviceCompany", label: "Device company",
    selectLabel: "Select device company" },
  { key: "deviceModel", label: "Device model",
    selectLabel: "Select device model" },
  { key: "androidVersion", label: "Android version",
    selectLabel: "Select Android version" },
  { key: "appVersion", label: "App version",
    selectLabel: "Select app version" },
  { key: "joined", label: "Joined month",
    selectLabel: "Select joined month" },
  { key: "online", label: "Online now", selectLabel: "Select online state" },
  { key: "language", label: "App language",
    selectLabel: "Select app language" },
  { key: "emailVerified", label: "Email verified",
    selectLabel: "Select email verified" },
];
const MEMBER_CATEGORY_KEYS = new Set(
  MEMBER_CATEGORY_GROUPS.map((g) => g.key));
const MONTH_NAMES = ["January", "February", "March", "April", "May",
  "June", "July", "August", "September", "October", "November",
  "December"];
function cleanCatText(value) {
  return String(value ?? "").replace(/\s+/g, " ").trim();
}
/** { value, label } of one member in one category group. */
export function memberCategoryValue(user, group, admin = null,
    nowMs = Date.now()) {
  const unknown = (label) => ({ value: "unknown", label });
  switch (group) {
    case "country": {
      const c = resolveCountry({
        connectionCode: user.last_country, whatsapp: user.whatsapp,
      });
      return c.code ? { value: c.code, label: c.name }
        : unknown("Country not known yet");
    }
    case "status": {
      const raw = cleanCatText(user.status).toLowerCase();
      const v = raw === "pending" ? "waiting" : raw || "waiting";
      const labels = { approved: "Approved",
        waiting: "Waiting for approval", blocked: "Blocked",
        unverified: "Email not verified" };
      return { value: v, label: labels[v] || v };
    }
    case "gender": {
      const v = cleanCatText(user.gender).toLowerCase();
      const labels = { male: "Male", female: "Female",
        other: "Other" };
      return labels[v] ? { value: v, label: labels[v] }
        : unknown("Gender not given");
    }
    case "city": {
      const city = cleanCatText(user.user_city)
        || cleanCatText(user.gps_city) || cleanCatText(user.last_city);
      return city ? { value: city.toLowerCase(), label: city }
        : unknown("City not known yet");
    }
    case "deviceCompany": {
      const company = cleanCatText(user.device_company)
        || cleanCatText(companyFromModel(user.device_name));
      return company
        ? { value: company.toLowerCase(), label: company }
        : unknown("Device company not known yet");
    }
    case "deviceModel": {
      const model = cleanCatText(user.device_name);
      return model ? { value: model.toLowerCase(), label: model }
        : unknown("Device model not known yet");
    }
    case "androidVersion": {
      const v = cleanCatText(user.os_version)
        || ((cleanCatText(user.os).match(/Android\s+([\d.]+)/i) || [])[1] || "");
      return v ? { value: v, label: `Android ${v}` }
        : unknown("Android version not known yet");
    }
    case "appVersion": {
      const v = cleanCatText(user.app_version);
      return v ? { value: v, label: `App version ${v}` }
        : unknown("App version not known yet");
    }
    case "joined": {
      const t = Date.parse(user.created_at || "");
      if (!Number.isFinite(t)) return unknown("Joined date not known");
      // Pakistan date, like Registered today elsewhere.
      const d = new Date(t + 5 * 3600 * 1000);
      const value = `${d.getUTCFullYear()}-${
        String(d.getUTCMonth() + 1).padStart(2, "0")}`;
      return { value,
        label: `${MONTH_NAMES[d.getUTCMonth()]} ${d.getUTCFullYear()}` };
    }
    case "online": {
      // A member who hid presence from everyone is not put in
      // Online/Offline for a team admin; the Owner still sees
      // the real state (operational need, as in user detail).
      if (admin && admin.role !== "owner"
          && cleanCatText(user.presence_visibility).toLowerCase()
            === "nobody") {
        return { value: "hidden", label: "Presence hidden" };
      }
      const t = Date.parse(user.last_seen_at || "");
      if (!Number.isFinite(t)) {
        return unknown("Online state not known yet");
      }
      return isOnline(user.last_seen_at, nowMs, user.presence_state)
        ? { value: "online", label: "Online now" }
        : { value: "offline", label: "Offline" };
    }
    case "language": {
      const v = cleanCatText(user.language);
      return v ? { value: v.toLowerCase(), label: v }
        : unknown("App language not known yet");
    }
    case "emailVerified":
      return user.email_verified_at
        ? { value: "yes", label: "Email verified" }
        : { value: "no", label: "Email not verified" };
    default:
      return unknown("Not known");
  }
}
/** Survey groups with counts, built from the members themselves. */
export function buildMemberCategories(users, admin = null,
    nowMs = Date.now(), versionContext = {}) {
  return MEMBER_CATEGORY_GROUPS.map((group) => {
    const byValue = new Map();
    for (const user of users) {
      const { value, label } = memberCategoryValue(
        user, group.key, admin, nowMs);
      const row = byValue.get(value) || { value, label, count: 0 };
      row.count += 1;
      byValue.set(value, row);
    }
    // Sort (owner audit 2026-12-24): app/Android versions
    // newest version first, joined newest month first; every
    // other category count descending, then name. Not-known
    // always last.
    const versionParts = (v) => String(v).split(".")
      .map((n) => Number.parseInt(n, 10) || 0);
    const compareVersionDesc = (a, b) => {
      const pa = versionParts(a.value);
      const pb = versionParts(b.value);
      for (let i = 0; i < Math.max(pa.length, pb.length); i++) {
        const diff = (pb[i] || 0) - (pa[i] || 0);
        if (diff) return diff;
      }
      return 0;
    };
    let options = [...byValue.values()];
    if (group.key === "appVersion") {
      const current = cleanCatText(
        versionContext.currentPublicVersion);
      const staged = cleanCatText(
        versionContext.stagedVersion);
      for (const o of options) {
        if (o.value === current) {
          o.label = `App version ${o.value}, current public version`;
          o.versionKind = "current-public";
        } else if (o.value === staged && staged !== current) {
          o.label = `App version ${o.value}, staged tester version, not public yet`;
          o.versionKind = "staged-tester";
        } else if (o.value !== "unknown") {
          o.versionKind = "older";
        }
      }
    }
    options = options.sort((a, b) => {
      const rank = (o) => (o.value === "unknown" ? 1 : 0);
      if (rank(a) !== rank(b)) return rank(a) - rank(b);
      if (a.value === "unknown") return 0;
      if (group.key === "joined") {
        return b.value.localeCompare(a.value);
      }
      if (group.key === "appVersion") {
        // Current public first, then any clearly labelled
        // staged tester version, then older versions in
        // numeric descending order (never string order).
        const kindRank = (o) => o.versionKind === "current-public"
          ? 0 : o.versionKind === "staged-tester" ? 1 : 2;
        return kindRank(a) - kindRank(b)
          || compareVersionDesc(a, b)
          || b.count - a.count
          || a.label.localeCompare(b.label);
      }
      if (group.key === "androidVersion") {
        return compareVersionDesc(a, b)
          || b.count - a.count
          || a.label.localeCompare(b.label);
      }
      return b.count - a.count
        || a.label.localeCompare(b.label);
    });
    return { ...group, total: users.length, options };
  });
}
async function requireMemberSurvey(request, env) {
  const admin = await requirePermission(request, env, "viewUsers");
  if (admin.role !== "owner" && !hasPermission(admin, "memberSurvey")) {
    throw new ApiError(403, "permission_denied",
      "You do not have permission for Members by category. "
      + "Ask the owner to turn it on in Admin team, Rights.");
  }
  return admin;
}
async function memberCategoryRows(env, admin = null) {
  await ensureUsersGenderColumn(env);
  await ensureUsersApprovalBlockedColumn(env);
  await ensureUsersProfileColumns(env);
  await ensurePresenceColumns(env);
  // Without the Approve users right, waiting accounts are
  // not in the survey at all: no status count, no list.
  const hideWaiting = admin && !hasPermission(admin, "approveUsers");
  return all(env, `SELECT * FROM users
    ${hideWaiting ? "WHERE status NOT IN ('waiting', 'pending')" : ""}
    ORDER BY created_at DESC`);
}
export async function adminMemberCategories(request, env) {
  const admin = await requireMemberSurvey(request, env);
  const users = await memberCategoryRows(env, admin);
  const [snapshot, currentInfo] = await Promise.all([
    getJsonSetting(env, PUBLIC_DOWNLOAD_KEY, null),
    getJsonSetting(env, "apk_info_public", null),
  ]);
  const publicInfo = publicDownloadSnapshot(snapshot)
    || (currentInfo && currentInfo.stage !== "testers"
      ? currentInfo : null);
  const versionContext = {
    currentPublicVersion: publicInfo?.versionName || "",
    stagedVersion: currentInfo?.stage === "testers"
      ? currentInfo.versionName || "" : "",
  };
  return ok({
    totalMembers: users.length,
    registeredMembers: users.length,
    approvedMembers: users.filter(
      (u) => cleanCatText(u.status).toLowerCase() === "approved")
      .length,
    groups: buildMemberCategories(users, admin, Date.now(), versionContext),
  });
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
  // The waiting list is only for the Owner and admins with
  // the Approve users right (default Off). Without it there
  // is no waiting list, and waiting accounts are excluded
  // from every other list and search below as well.
  const canApproveUsers = hasPermission(admin, "approveUsers");
  if ((category === "waiting" || category === "pending")
      && !canApproveUsers) {
    throw new ApiError(403, "permission_denied",
      "You do not have permission for waiting accounts. "
      + "Ask the owner to turn on Approve users in Admin team, Rights.");
  }
  const search = normalizeSearch(url.searchParams.get("search") || "");
  const page = Math.max(1, Number.parseInt(url.searchParams.get("page") || "1", 10) || 1);
  const pageSize = 20;
  // Members by category / survey list: ?group=country&value=PK.
  // Same member rows, masking and exact search as every list;
  // the extra memberSurvey right is required on top of viewUsers.
  const group = (url.searchParams.get("group") || "").trim();
  if (group) {
    if (!MEMBER_CATEGORY_KEYS.has(group)) {
      throw new ApiError(400, "group_invalid",
        "Unknown member category.");
    }
    if (admin.role !== "owner" && !perms.memberSurvey) {
      throw new ApiError(403, "permission_denied",
        "You do not have permission for Members by category. "
        + "Ask the owner to turn it on in Admin team, Rights.");
    }
    const value = url.searchParams.get("value") || "";
    const nowMs = Date.now();
    let matched = (await memberCategoryRows(env, admin)).filter((u) =>
      memberCategoryValue(u, group, admin, nowMs).value === value);
    if (search) {
      matched = matched.filter((u) => exactSubstringMatch(
        userSearchFields(u, {
          includeEmail: perms.viewEmail,
          includeWhatsapp: perms.viewPhone,
        }), search));
    }
    const total = matched.length;
    const rows = matched.slice((page - 1) * pageSize,
      page * pageSize);
    return ok({
      users: await enrichUsers(env, rows, admin),
      category, group, value, search, page, pageSize, total,
      totalPages: Math.max(1, Math.ceil(total / pageSize)),
    });
  }

  const where = [];
  const params = [];
  if (!canApproveUsers) {
    where.push("status NOT IN ('waiting', 'pending')");
  }
  if (category === "today") {
    where.push("date(created_at, '+5 hours') = ?"); params.push(pakistanDate());
  } else if (CATEGORIES[category] === "waiting") {
    where.push("status IN ('waiting', 'pending')");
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
      OR instr(CASE gender WHEN 'male' THEN 'male' WHEN 'female' THEN 'female'
             WHEN 'other' THEN 'other' ELSE '' END, ?) > 0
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
      "status", "blocked_at", "gender", "qualification", "about_me", "hobbies",
      "user_city", "profile_fields",
      `CASE gender WHEN 'male' THEN 'male' WHEN 'female' THEN 'female'
         WHEN 'other' THEN 'other' ELSE '' END`,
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
    action === "approve" ? "approveUsers"
      : action === "unblock" ? "unblockUsers" : "blockUsers");
  const user = await getUserById(env, userId);
  if (!user) throw new ApiError(404, "user_not_found", "User not found.");
  if (action !== "approve" && actor.role !== "owner") {
    // A team admin must not block/unblock the Owner's or another
    // admin's linked member account (held audit 2026-12-21).
    await ensureAdminsTable(env);
    const linked = await first(env,
      "SELECT role FROM admins WHERE linked_user_id = ? AND status = 'active'",
      userId).catch(() => null);
    if (linked) {
      throw new ApiError(403, "admin_protected",
        "This member account belongs to the admin team. Only the owner can block or unblock it.");
    }
  }
  const now = nowIso();
  if (action === "approve") {
    // Only a waiting (Gmail-verified) account can be approved.
    // Approving must never bypass a block, Gmail verification
    // or an already-approved state: unblock first (the account
    // returns to waiting), and an unverified account needs its
    // Gmail code or the separate Mark email verified right.
    if (user.status !== "waiting" && user.status !== "pending") {
      throw new ApiError(409, "not_waiting",
        user.status === "blocked"
          ? "This account is blocked. Unblock it first; it will "
            + "return to waiting, then it can be approved."
          : user.status === "unverified"
            ? "This account's Gmail is not verified yet, so it "
              + "cannot be approved. The member must enter the "
              + "Gmail code, or an admin with the Mark email "
              + "verified right must mark it verified first."
            : "This account is already approved.");
    }
    await run(env,
      `UPDATE users SET status = 'approved', approved_at = ?,
                  updated_at = ? WHERE id = ?
           AND status IN ('waiting', 'pending')`,
      now, now, userId);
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
  // The Owner hears about a team admin's approve/block/
  // unblock at once, not only in the activity log.
  await alertOwnerOfAdminAction(env, actor,
    `${action === "approve" ? "approved"
      : action === "block" ? "blocked" : "unblocked"} member ${user.name || user.email}`);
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
 * "Mark email verified" right (default OFF). This is the manual
 * equivalent of Gmail verification, so it follows the Manual
 * account approval control exactly like the code path: On moves
 * an unverified user to waiting (and alerts the Owner / Approve
 * users right holders), Off approves them at once. An account
 * already waiting stays waiting; approved stays approved.
 */
export async function adminMarkEmailVerified(request, env, userId, ctx) {
  const actor = await requirePermission(request, env, "markEmailVerified");
  const user = await getUserById(env, userId);
  if (!user) throw new ApiError(404, "user_not_found", "User not found.");
  if (user.status === "blocked") {
    throw new ApiError(409, "user_blocked",
      "This user is blocked. Unblock them first, then mark the email verified.");
  }
  const now = nowIso();
  const manual = await manualAccountApprovalOn(env);
  const nextStatus = user.status === "unverified"
    ? (manual ? "waiting" : "approved")
    : user.status;
  await run(env,
    `UPDATE users SET status = ?,
       email_verified_at = COALESCE(email_verified_at, ?),
       approved_at = CASE WHEN ? = 'approved'
         THEN COALESCE(approved_at, ?) ELSE approved_at END,
       updated_at = ?
     WHERE id = ?`,
    nextStatus, now, nextStatus, now, now, userId);
  await run(env, "DELETE FROM email_verifications WHERE user_id = ?", userId);
  const fresh = await getUserById(env, userId);
  await run(env, "UPDATE users SET search_text = ? WHERE id = ?",
    buildSearchText(userSearchFields(fresh)), userId);
  await logSecurityEvent(env, "email_marked_verified",
    `${user.email} by ${actor.email}`, clientIp(request), userId);
  if (nextStatus === "waiting" && user.status === "unverified") {
    try {
      const push = await import("./push.js");
      await push.schedulePush(ctx, push.notifyAdminApproval(env, {
        permissionKey: "approveUsers",
        title: "New member waiting for approval",
        message: `${fresh.name} is waiting for approval.`,
        target: "waiting-users",
      }));
    } catch { /* push must never break the override */ }
  }
  return ok({ user: maskUserContact(publicUser(fresh), actor), status: fresh.status,
    manualAccountApproval: manual,
    message: nextStatus === "approved"
      ? (user.status === "approved"
          ? "Email marked verified. This user is already approved."
          : "Email marked verified. Manual account approval is "
            + "off, so this user is approved now.")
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
  // Waiting accounts (and a "waiting" search matching them)
  // are only for the Owner / Approve users right holders.
  if (!perms.approveUsers) {
    conditions.push(
      "(u.id IS NULL OR u.status NOT IN ('waiting', 'pending'))");
  }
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
            u.presence_state AS user_presence_state,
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
        presence_state: v.user_presence_state,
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
  const actor = await requirePermission(request, env, "manageSettings",
    "manageAnnouncements", "manageFeatureControl",
    "manageExtraControls", "emailSettings");
  // One batched settings read + parallel extras. This endpoint
  // used to run ~15-20 sequential database round-trips, which on
  // mobile data felt like the server kept disconnecting.
  const [map, email, communityModes, featureStates, featureTesterAccess,
      owner, extraControls] =
    await Promise.all([
      getSettingsMap(env, ["announcement", "announcement_title",
        "announcement_body", "email_verification_enabled",
        "allow_vpn", "tool_visibility", "app_version"]),
      emailStatus(env),
      getCommunityModes(env),
      getFeatureStates(env),
      getFeatureTesterAccess(env),
      getOwner(env),
      getExtraControls(env),
    ]);
  const announcementTitle = map.announcement_title || "";
  const announcementBody = map.announcement_body || "";
  const emailVerificationEnabled =
    (map.email_verification_enabled ?? "1") !== "0";
  const allowVpn = ["1", "true", "yes", "on"]
    .includes(String(map.allow_vpn || "").trim().toLowerCase());
  const communityWhatsappMode = communityModes.whatsapp_group;
  const communityYoutubeMode = communityModes.youtube_channel;
  const communityWhatsappChannelMode = communityModes.whatsapp_channel;
  const parseJson = (raw, fallback) => {
    if (raw === undefined || raw === null) return fallback;
    try { return JSON.parse(raw); } catch { return fallback; }
  };
  return ok({
    announcement: map.announcement || "",
    allowVpn,
    communityWhatsappMode,
    communityYoutubeMode,
    communityWhatsappChannelMode,
    communityModes,
    settings: { announcementTitle, announcementBody, emailVerificationEnabled, allowVpn,
      communityWhatsappMode, communityYoutubeMode,
      communityWhatsappChannelMode },
    toolVisibility: parseJson(map.tool_visibility, {}),
    featureStates,
    featureTesterAccess,
    extraControls,
    extraControlDefinitions: extraControlDefinitions(),
    extraControlRights: effectiveExtraControlRights(actor),
    email: hasPermission(actor, "emailSettings") ? email : null, // status only; key never returned
    recoveryKeySet: Boolean(owner?.recovery_key_hash),
    appVersion: parseJson(map.app_version, null),
  });
}

export async function adminSetSettings(request, env, ctx) {
  const actor = await requirePermission(request, env, "manageSettings",
    "manageAnnouncements", "manageFeatureControl",
    "manageExtraControls", "emailSettings");
  const body = await readBody(request);
  // Each field group follows its own granular right (owner order
  // 2026-12-21). All checks run before any write, so a denied
  // part never leaves a half-saved settings change behind.
  const deny = (what) => {
    throw new ApiError(403, "permission_denied",
      `You do not have permission for ${what}. Ask the owner.`);
  };
  if (["announcement", "announcementTitle", "announcementBody"]
        .some((k) => body[k] !== undefined)
      && !hasPermission(actor, "manageAnnouncements")) {
    deny("announcements");
  }
  if (["communityWhatsappMode", "community_whatsapp_mode",
        "communityYoutubeMode", "community_youtube_mode",
        "communityWhatsappChannelMode", "community_whatsapp_channel_mode",
        "toolVisibility", "tool_visibility", "tools",
        "featureStates", "feature_states", "featureTesterAccess"]
        .some((k) => body[k] !== undefined)
      && !hasPermission(actor, "manageFeatureControl")) {
    deny("feature control");
  }
  // Manual account approval is Owner-only to change, like the
  // VPN allowance: turning it Off auto-approves every new
  // Gmail-verified account, so no delegated Feature control
  // right may move it. Checked here, before any write.
  const featureInputEarly = body.featureStates !== undefined
    ? body.featureStates : body.feature_states;
  if (featureInputEarly && typeof featureInputEarly === "object"
      && !Array.isArray(featureInputEarly)
      && featureInputEarly[MANUAL_ACCOUNT_APPROVAL_KEY] !== undefined
      && actor.role !== "owner") {
    const wanted = String(
      featureInputEarly[MANUAL_ACCOUNT_APPROVAL_KEY])
      .trim().toLowerCase();
    const current = (await getFeatureStates(env))[
      MANUAL_ACCOUNT_APPROVAL_KEY];
    if (wanted !== current) {
      throw new ApiError(403, "owner_only",
        "Only the owner can change Manual account approval.");
    }
  }
  let extraChanged = {};
  if (body.extraControls !== undefined) {
    if (!hasPermission(actor, "manageExtraControls")) {
      deny("extra controls");
    }
    const input = body.extraControls;
    if (!input || typeof input !== "object" || Array.isArray(input)) {
      throw new ApiError(400, "extra_controls_invalid",
        "Extra controls must be sent as named values.");
    }
    const current = await getExtraControls(env);
    for (const [key, value] of Object.entries(input)) {
      const clean = cleanExtraControlValue(key, value);
      if (clean === undefined) {
        const def = EXTRA_CONTROL_DEFS.find((d) => d.key === key);
        throw new ApiError(400, "extra_controls_invalid",
          def ? `${def.label} has a value that is not allowed.`
            : "One extra control name is not known.");
      }
      if (current[key] !== clean) {
        if (!hasExtraControlRight(actor, key)) {
          const def = EXTRA_CONTROL_DEFS.find((d) => d.key === key);
          deny(`the extra control: ${def ? def.label : key}`);
        }
        extraChanged[key] = clean;
      }
    }
  }
  const wantsSettings = ["announcement", "announcementTitle", "announcementBody",
    "emailVerificationEnabled", "allowVpn", "allow_vpn",
    "communityWhatsappMode", "community_whatsapp_mode",
    "communityYoutubeMode", "community_youtube_mode",
    "communityWhatsappChannelMode", "community_whatsapp_channel_mode",
    "toolVisibility", "tool_visibility", "tools",
    "featureStates", "feature_states", "featureTesterAccess",
    "extraControls"]
    .some((k) => body[k] !== undefined);
  const emailSecretEarly = pick(body, "gmailAppPassword", "gmail_app_password", "brevoApiKey", "brevo_api_key");
  if ((typeof emailSecretEarly === "string" && emailSecretEarly.trim()
      || body.emailProvider !== undefined || body.senderEmail !== undefined)
      && actor.role !== "owner") {
    throw new ApiError(403, "owner_only",
      "Only the owner can change email sending settings.");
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
    if (!title && !text) {
      // Direct clear (owner 2026-12-29 evening): no default
      // announcement may remain behind. Feature opening
      // notes are wiped too so nothing reappears on Home.
      await setSetting(env, "feature_opening_notes", "{}");
    }
  }
  if (body.emailVerificationEnabled !== undefined
      && actor.role !== "owner") {
    // Turning verification off lets anyone register unverified:
    // Owner only (held audit 2026-12-21).
    throw new ApiError(403, "owner_only",
      "Only the owner can change email verification.");
  }
  if (body.emailVerificationEnabled !== undefined) {
    await setSetting(env, "email_verification_enabled",
      body.emailVerificationEnabled ? "1" : "0");
  }
  const allowVpnInput = body.allowVpn !== undefined ? body.allowVpn : body.allow_vpn;
  if (allowVpnInput !== undefined && actor.role !== "owner") {
    throw new ApiError(403, "owner_only",
      "Only the owner can change the VPN allowance.");
  }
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
    ["communityWhatsappChannelMode", "community_whatsapp_channel_mode",
      "community_whatsapp_channel_mode"],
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
    const beforeStates = await getFeatureStates(env);
    await setFeatureStates(env, featureInput);
    // Feature opening note (owner 2026-12-21): turning a feature On
    // announces the improvements made while it was closed, built
    // from its tagged changelog parts people have not been told yet
    // (feature_note_announced marks the seq already announced), so
    // the old update is never sent again. The note is served ahead
    // of the owner's announcement for 14 days while the feature
    // stays On (index.js publicSettings), and a push goes out.
    try {
      const opened = Object.entries(featureInput)
        .filter(([key, value]) =>
          String(value).trim().toLowerCase() === "on"
          && beforeStates[key] !== "on"
          && FEATURE_NOTE_NAMES[key])
        .map(([key]) => key);
      if (opened.length) {
        const announced = await getJsonSetting(
          env, "feature_note_announced", {});
        const notes = await getJsonSetting(
          env, "feature_opening_notes", {});
        const nextAnnounced = { ...(announced || {}) };
        const nextNotes = { ...(notes || {}) };
        for (const key of opened) {
          const note = featureOpeningNote(
            key, Number(nextAnnounced[key]) || 0);
          if (!note) continue;
          nextNotes[key] = { text: note.text, textUr: note.textUr,
            at: nowIso() };
          nextAnnounced[key] = note.seq;
          await schedulePush(ctx, notifyAppUpdate(env, {
            app: "public",
            title: `${FEATURE_NOTE_NAMES[key][0]} is now open`,
            message: note.text,
          }));
        }
        await setSetting(env, "feature_opening_notes",
          JSON.stringify(nextNotes));
        await setSetting(env, "feature_note_announced",
          JSON.stringify(nextAnnounced));
      }
    } catch { /* opening note is best-effort; the toggle stands */ }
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
  if (Object.keys(extraChanged).length) {
    await setExtraControls(env, extraChanged);
    await logSecurityEvent(env, "extra_controls_changed",
      Object.entries(extraChanged).map(([k, v]) =>
        `${k}=${typeof v === "string" && v.length > 40
          ? v.slice(0, 40) + "..." : v}`).join(", ").slice(0, 400)
        + ` by ${actor.email}`, clientIp(request));
  }
  // Gmail App Password typed in settings is stored encrypted.
  // An empty field must never erase the saved password.
  const gmailKey = pick(body, "gmailAppPassword", "gmail_app_password");
  if (typeof gmailKey === "string" && gmailKey.trim()) {
    await saveGmailAppPassword(env, gmailKey);
    await logSecurityEvent(env, "email_key_saved", "", clientIp(request));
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
    await logSecurityEvent(env, "tool_visibility_changed",
      `by ${actor.email}`, clientIp(request));
  }
  if (wantsSettings) {
    await alertOwnerOfAdminAction(env, actor,
      Object.keys(extraChanged).length
        ? "changed extra controls"
        : "changed announcements, feature control or settings");
  }
  return adminGetSettings(request, env);
}

// ---------- Email settings (Gmail App Password, Owner only) ----------
// Owner enters the App Password himself in BCW Admin; stored encrypted
// in D1, never returned, empty field never erases it. Team admins
// cannot save it even with the emailSettings right.

export async function adminGetEmailSettings(request, env) {
  await requireOwner(request, env);
  const email = await emailStatus(env);
  return ok({ email, message: email.configured
    ? "Gmail email is set up. Codes are sent by the server from " + email.senderEmail + ", even when your phone is off. Now send a test email; it will go to your admin email."
    : "Email is not set up yet. Create a Gmail App Password, paste it here and tap Save. Codes will then be sent by the server, even when your phone is off." });
}

export async function adminSaveEmailSettings(request, env) {
  await requireOwner(request, env);
  await rateLimit(env, `admin-email-settings:${clientIp(request)}`, 20, 3600);
  const body = await readBody(request);
  const provider = pick(body, "emailProvider", "provider");
  if (typeof provider === "string" && provider.trim()) await saveEmailProvider(env, provider);
  const sender = pick(body, "senderEmail", "sender_email");
  if (typeof sender === "string" && sender.trim()) {
    await saveSenderEmail(env, sender);
    await logSecurityEvent(env, "email_sender_saved", "", clientIp(request));
  }
  const senderName = pick(body, "senderName", "sender_name");
  if (typeof senderName === "string" && senderName.trim()) await saveSenderName(env, senderName);
  if (body.autoPasswordHelp !== undefined) await setSetting(env, "email_auto_password_help", body.autoPasswordHelp ? "1" : "0");
  if (body.whatsappButton !== undefined) await setSetting(env, "email_whatsapp_button", body.whatsappButton ? "1" : "0");
  const key = pick(body, "gmailAppPassword", "gmail_app_password", "appPassword");
  if (typeof key !== "string" || !key.trim()) {
    const email = await emailStatus(env);
    return ok({ email, message: email.configured
      ? `Saved. Mail will be sent from ${email.senderEmail}. The saved App Password was kept.`
      : "Paste your Gmail App Password first, then tap Save." });
  }
  const email = await saveGmailAppPassword(env, key);
  await logSecurityEvent(env, "email_key_saved", "", clientIp(request));
  return ok({ email, message: `The App Password is saved. Mail will be sent from ${email.senderEmail}, even when your phone is off. Now send a test email; it will go to your admin email.` });
}

export async function adminTestEmail(request, env) {
  await requireOwner(request, env);
  await rateLimit(env, `admin-test-email:${clientIp(request)}`, 10, 3600);
  const body = await readBody(request).catch(() => ({}));
  const to = normalizeEmail(pick(body, "to", "email") || adminEmail(env));
  if (!isValidEmail(to)) throw new ApiError(400, "email_invalid", "Enter a valid email address.");
  if (adminEmail(env) && to !== adminEmail(env)) {
    throw new ApiError(403, "test_email_owner_only", "Test email can only be sent to the owner admin email.");
  }
  const result = await sendTestEmail(env, to);
  return ok({ sent: true, accepted: true, to, messageId: result.messageId,
    message: `Gmail accepted the test email for ${to}. Accepted is not the same as seen in Inbox. Wait one minute, check Inbox and Spam.` });
}

/** Owner-only: why is email not arriving? (key, sender verification, events) */
export async function adminEmailDiagnostics(request, env) {
  await requireOwner(request, env);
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
      provider: diagnostics.provider,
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
  // Owner-only (held audit 2026-12-21): this endpoint sets the
  // bundle URL the apps download and run; its checksum proves the
  // file matches the publisher's hash, not that the Owner approved
  // it. Like Make public, publishing is the Owner's alone.
  const actor = await requireOwner(request, env);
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
  await logSecurityEvent(env, "ota_version_published",
    `${app} version ${version} by ${actor.email}`, clientIp(request));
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
  // Permanent public download link: only an owner-made-public
  // Tools Pro build becomes the public snapshot. Staging testers
  // (or any Admin build) never touches it, so the shareable link
  // keeps serving the previous public APK (publicdownload.js).
  if (stage === "all" && app === "public") {
    const snapshot = publicDownloadSnapshot(info);
    if (snapshot) {
      await setSetting(env, PUBLIC_DOWNLOAD_KEY, JSON.stringify(snapshot));
    }
  }
  await logSecurityEvent(env, "update_stage_" + stage, app, clientIp(request));
  let push = null;
  if (stage === "testers" && app === "public") {
    // Clicking "send to testers only" again re-notifies every
    // tester, so a tester still on an old version gets the
    // download message without needing the Admin app.
    // Tester notification is best-effort: the stage is already
    // saved, so a push/email failure must not turn this into
    // "Something went wrong" for the owner (2026-12-21).
    try { push = await notifyAllTesters(env, info); }
    catch { push = { testers: 0, pushed: 0, emailed: 0,
      notifyFailed: true }; }
  }
  if (stage === "all") {
    // Everyone is notified, and the Owner separately gets a
    // gone-public confirmation with the What's new on both
    // apps (preference ignored, own collapse key), even
    // though his own app is already on this version.
    const whatsNew = info.releaseNotes
      || "A new BCW update is ready. Open the app to update.";
    push = await notifyAppUpdate(env, { app,
      version: info.versionName || "",
      title: "BCW update available",
      message: whatsNew },
      { ownerConfirmation: true,
        ownerMessage: `Version ${info.versionName || ""} `
          + "is now public for everyone. What's new: "
          + whatsNew });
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

// Tester notice is PUSH ONLY (owner order 2026-12-23). Email must
// never carry APK/download/install links; that closed Brevo.
export async function notifyAllTesters(env, info) {
  const ids = await testerIds(env);
  // Owner/Admin-tagged linked member accounts are offered the
  // staged update too, so they must be notified too (they were
  // missing: only separate testers were notified).
  try {
    await ensureAdminsTable(env);
    const linked = await all(env,
      `SELECT a.linked_user_id AS id FROM admins a
       JOIN users u ON u.id = a.linked_user_id
       WHERE a.linked_user_id IS NOT NULL AND a.status = 'active'
         AND a.show_admin_tag = 1
         AND a.identity_confirmed_at IS NOT NULL
         AND u.email_verified_at IS NOT NULL`);
    for (const row of linked) {
      if (row.id && !ids.includes(String(row.id))) {
        ids.push(String(row.id));
      }
    }
  } catch { /* tester notice stays best-effort */ }
  let pushed = 0;
  for (const id of ids.slice(0, 200)) {
    const user = await getUserById(env, id);
    if (!user) continue;
    try { await notifyTestUpdateToUser(env, { userId: id, version: info?.versionName || "" }); pushed++; }
    catch { /* push is best-effort */ }
  }
  return { testers: ids.length, pushed, emailed: 0 };
}

export async function notifyAdminUpdate(env, info) {
  return notifyAppUpdate(env, { app: "admin",
    version: info?.versionName || "",
    title: "BCW Admin update available",
    message: "A new BCW Admin update is ready. Open BCW Admin to update." });
}

export async function adminListTesters(request, env, url) {
  // Owner-only: the list and candidate search return member emails,
  // which a team admin without viewEmail must not receive.
  await requireOwner(request, env);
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
      email = null; // push only; never email download links
    }
  }
  return ok({ userId, isTester: make, name: user.name || "", push, email,
    message: make ? `${user.name || user.email} is now an update tester. Test updates will go to them.`
      : `${user.name || user.email} is no longer an update tester.` });
}
