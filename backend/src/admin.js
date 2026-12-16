// Admin: login (ADMIN_EMAIL env + password hash in settings), one-time setup,
// recovery-key reset, stats, user categories/search, approve/block/unblock,
// visits, settings, recovery-key change, test email, OTA version publishing.
import {
  ApiError, ok, readBody, normalizeEmail, isValidEmail, cleanString, pick,
  nowIso, pakistanDate, hashPassword, verifyPassword, validatePassword,
  validateRecoveryKey, clientIp, bearerToken, normalizeSearch, timingSafeEqual, sha256Hex,
  exactSubstringMatch,
} from "./util.js";
import {
  all, first, run, publicUser, getUserById, createSession, getSession,
  deleteUserSessions, rateLimit, logSecurityEvent, getSetting, setSetting,
  getJsonSetting, ADMIN_USER_ID, ADMIN_SESSION_DAYS, userSearchFields,
} from "./db.js";
import { buildSearchText } from "./util.js";
import { emailStatus, saveBrevoApiKey, sendTestEmail } from "./email.js";

export async function requireAdmin(request, env) {
  const session = await getSession(env, bearerToken(request));
  if (!session || session.role !== "admin") {
    throw new ApiError(401, "admin_login_required", "Please log in to the Admin Panel.");
  }
  return session;
}

function adminEmail(env) {
  return normalizeEmail(env.ADMIN_EMAIL || "");
}

async function storedAdminHash(env) {
  return (await getSetting(env, "admin_password_hash", null)) || env.ADMIN_PASSWORD_HASH || null;
}

/**
 * One-time setup, only while no admin password exists. Requires the
 * ADMIN_SETUP_TOKEN secret so a stranger cannot claim a fresh deployment.
 * The admin chooses the password and recovery key here; neither is ever
 * returned by the API or stored anywhere except as a PBKDF2 hash in D1.
 */
/** Public status for the BCW Admin first screen: setup section or login. */
export async function adminSetupStatus(request, env) {
  await rateLimit(env, `admin-setup-status:${clientIp(request)}`, 60, 3600);
  const needsSetup = !(await storedAdminHash(env));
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
  if (await storedAdminHash(env)) {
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
  if (!adminEmail(env) || email !== adminEmail(env)) {
    throw new ApiError(403, "admin_email_mismatch", "Use the admin email configured for this app.");
  }
  const password = pick(body, "password");
  const recoveryKey = pick(body, "recoveryKey", "recovery_key");
  validatePassword(password, "Admin password");
  validateRecoveryKey(recoveryKey);
  validateRecoveryKeyDistinct(recoveryKey, password, email);
  await setSetting(env, "admin_password_hash", await hashPassword(password));
  await setSetting(env, "admin_recovery_key_hash", await hashPassword(String(recoveryKey)));
  await logSecurityEvent(env, "admin_setup", email, clientIp(request));
  const token = await createSession(env, ADMIN_USER_ID, "admin", request, ADMIN_SESSION_DAYS);
  return ok({ token, role: "admin", email,
    message: "Admin setup complete. Keep your recovery key somewhere safe; it is not stored anywhere you can read it back." }, 201);
}

export async function adminLogin(request, env) {
  const body = await readBody(request);
  const email = normalizeEmail(pick(body, "email", "identifier"));
  const password = pick(body, "password");
  await rateLimit(env, `admin-login:${clientIp(request)}`, 10, 900);
  const hash = await storedAdminHash(env);
  if (!hash) {
    throw new ApiError(503, "admin_not_setup",
      "Admin is not set up yet. Complete the one-time admin setup first.",
      { needsSetup: true });
  }
  if (!adminEmail(env) || email !== adminEmail(env) || !password ||
      !(await verifyPassword(password, hash))) {
    await logSecurityEvent(env, "admin_login_failed", email, clientIp(request));
    throw new ApiError(401, "admin_login_failed", "Admin email or password is wrong.");
  }
  // Persist an env-bootstrapped hash into settings on first successful login.
  if (!(await getSetting(env, "admin_password_hash", null))) {
    await setSetting(env, "admin_password_hash", hash);
  }
  const token = await createSession(env, ADMIN_USER_ID, "admin", request, ADMIN_SESSION_DAYS);
  return ok({ token, role: "admin", email, message: "Welcome to the Admin Panel." });
}

/** Reset the admin password with the recovery key (forgot-password path). */
export async function adminRecover(request, env) {
  await rateLimit(env, `admin-recover:${clientIp(request)}`, 5, 3600);
  const body = await readBody(request);
  const email = normalizeEmail(pick(body, "email", "identifier"));
  const recoveryKey = String(pick(body, "recoveryKey", "recovery_key", "code") ?? "");
  const newPassword = pick(body, "newPassword", "new_password", "password");
  validatePassword(newPassword, "New admin password");
  const recoveryHash = await getSetting(env, "admin_recovery_key_hash", null);
  if (!recoveryHash) {
    throw new ApiError(503, "recovery_not_setup",
      "No recovery key has been set yet. Log in and set one in the Admin Panel.");
  }
  if (!adminEmail(env) || email !== adminEmail(env) ||
      !(await verifyPassword(recoveryKey, recoveryHash))) {
    await logSecurityEvent(env, "admin_recovery_failed", email, clientIp(request));
    throw new ApiError(401, "recovery_failed", "Admin email or recovery key is wrong.");
  }
  await setSetting(env, "admin_password_hash", await hashPassword(newPassword));
  await deleteUserSessions(env, ADMIN_USER_ID);
  await logSecurityEvent(env, "admin_password_reset", email, clientIp(request));
  return ok({ message: "Admin password changed. Please log in with your new password." });
}

/** Set/replace the recovery key from inside the panel (current password required). */
export async function adminSetRecoveryKey(request, env) {
  await requireAdmin(request, env);
  await rateLimit(env, `admin-recovery-key:${clientIp(request)}`, 10, 3600);
  const body = await readBody(request);
  const currentPassword = pick(body, "currentPassword", "current_password", "password");
  const recoveryKey = pick(body, "recoveryKey", "recovery_key", "newRecoveryKey", "customKey", "key");
  const hash = await storedAdminHash(env);
  if (!currentPassword || !hash || !(await verifyPassword(currentPassword, hash))) {
    await logSecurityEvent(env, "admin_recovery_key_failed", "", clientIp(request));
    throw new ApiError(401, "current_password_wrong", "Current admin password is wrong.");
  }
  validateRecoveryKey(recoveryKey);
  await setSetting(env, "admin_recovery_key_hash", await hashPassword(String(recoveryKey)));
  await logSecurityEvent(env, "admin_recovery_key_changed", "", clientIp(request));
  return ok({ message: "Recovery key saved. Keep it somewhere safe; it cannot be shown again." });
}

export async function adminChangePassword(request, env) {
  await requireAdmin(request, env);
  const body = await readBody(request);
  const currentPassword = pick(body, "currentPassword", "current_password");
  const newPassword = pick(body, "newPassword", "new_password");
  validatePassword(newPassword, "New admin password");
  const hash = await storedAdminHash(env);
  if (!currentPassword || !hash || !(await verifyPassword(currentPassword, hash))) {
    throw new ApiError(401, "current_password_wrong", "Current admin password is wrong.");
  }
  await setSetting(env, "admin_password_hash", await hashPassword(newPassword));
  await deleteUserSessions(env, ADMIN_USER_ID);
  const token = await createSession(env, ADMIN_USER_ID, "admin", request, ADMIN_SESSION_DAYS);
  return ok({ token, message: "Admin password changed." });
}

// ---------- Stats / users ----------

export async function adminStats(request, env) {
  await requireAdmin(request, env);
  const counts = await all(env,
    `SELECT status, COUNT(*) AS n FROM users GROUP BY status`);
  const byStatus = Object.fromEntries(counts.map((r) => [r.status, r.n]));
  const total = Object.values(byStatus).reduce((a, b) => a + b, 0);
  const today = pakistanDate();
  const visitsToday = await first(env,
    `SELECT COUNT(*) AS n, COUNT(DISTINCT device_id) AS devices
     FROM visits WHERE visit_date_pk = ?`, today);
  const visitsTotal = await first(env, "SELECT COUNT(*) AS n FROM visits");
  const tools = await all(env,
    `SELECT tool, COUNT(*) AS n FROM tool_events GROUP BY tool ORDER BY n DESC LIMIT 50`);
  const waiting = byStatus.waiting || 0;
  const registeredToday = (await first(env,
    "SELECT COUNT(*) AS n FROM users WHERE date(created_at, '+5 hours') = ?",
    today))?.n || 0;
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
    todayPk: today,
    toolUsage: tools.map((t) => ({ tool: t.tool, count: t.n })),
    email: await emailStatus(env),
  });
}

const CATEGORIES = {
  all: null, registered: null, total: null,
  waiting: "waiting", pending: "waiting",
  approved: "approved", blocked: "blocked", unverified: "unverified",
  today: "today", // registered today (Pakistan date)
};

export async function adminUsers(request, env, url) {
  await requireAdmin(request, env);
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
  if (search) { where.push("instr(search_text, ?) > 0"); params.push(search); }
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
  if (search) rows = rows.filter((u) => exactSubstringMatch(userSearchFields(u), search));

  const ids = rows.map((u) => u.id);
  const toolsByUser = {};
  const deviceCounts = {};
  if (ids.length) {
    const marks = ids.map(() => "?").join(",");
    for (const t of await all(env,
      `SELECT DISTINCT user_id, tool FROM tool_events WHERE user_id IN (${marks})`, ...ids)) {
      (toolsByUser[t.user_id] ||= []).push(t.tool);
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

  return ok({
    users: rows.map((u) => ({
      ...publicUser(u),
      toolsUsed: toolsByUser[u.id] || [],
      accountsOnDevice: u.device_id ? deviceCounts[u.device_id] || 1 : null,
      duplicateDevice: Boolean(u.device_id && (deviceCounts[u.device_id] || 1) > 1),
    })),
    category, search, page, pageSize, total,
    totalPages: Math.max(1, Math.ceil(total / pageSize)),
  });
}

async function setUserStatus(request, env, userId, action) {
  await requireAdmin(request, env);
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
  await logSecurityEvent(env, `user_${action}`, user.email, clientIp(request), userId);
  const messages = {
    approve: "User approved. Their app will enter automatically on its next check.",
    block: "User blocked.",
    unblock: "User unblocked.",
  };
  return ok({ user: publicUser(fresh), status: fresh.status, message: messages[action] });
}

export function adminApprove(request, env, userId) { return setUserStatus(request, env, userId, "approve"); }
export function adminBlock(request, env, userId) { return setUserStatus(request, env, userId, "block"); }
export function adminUnblock(request, env, userId) { return setUserStatus(request, env, userId, "unblock"); }

// ---------- Visits ----------

export async function adminVisits(request, env, url) {
  await requireAdmin(request, env);
  const page = Math.max(1, Number.parseInt(url.searchParams.get("page") || "1", 10) || 1);
  const pageSize = 20;
  const date = cleanString(url.searchParams.get("date") || "", 10);
  const where = date ? "WHERE visit_date_pk = ?" : "";
  const params = date ? [date] : [];
  const totalRow = await first(env, `SELECT COUNT(*) AS n FROM visits ${where}`, ...params);
  const rows = await all(env,
    `SELECT * FROM visits ${where} ORDER BY visited_at DESC LIMIT ? OFFSET ?`,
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
      language: v.language || "", path: v.path || "", country: v.country || "",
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
  await requireAdmin(request, env);
  const email = await emailStatus(env);
  const announcementTitle = (await getSetting(env, "announcement_title", "")) || "";
  const announcementBody = (await getSetting(env, "announcement_body", "")) || "";
  const emailVerificationEnabled =
    (await getSetting(env, "email_verification_enabled", "1")) !== "0";
  return ok({
    announcement: (await getSetting(env, "announcement", "")) || "",
    settings: { announcementTitle, announcementBody, emailVerificationEnabled },
    toolVisibility: await getJsonSetting(env, "tool_visibility", {}),
    email, // status only: configured/source/sender; the key is never returned
    recoveryKeySet: Boolean(await getSetting(env, "admin_recovery_key_hash", null)),
    appVersion: await getJsonSetting(env, "app_version", null),
  });
}

export async function adminSetSettings(request, env) {
  await requireAdmin(request, env);
  const body = await readBody(request);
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
  // A Brevo key typed in settings is stored encrypted (see email.js).
  // An empty field must never erase the saved key.
  const brevoKey = pick(body, "brevoApiKey", "brevo_api_key");
  if (typeof brevoKey === "string" && brevoKey.trim()) {
    await saveBrevoApiKey(env, brevoKey);
    await logSecurityEvent(env, "brevo_key_saved", "", clientIp(request));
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
  await requireAdmin(request, env);
  const email = await emailStatus(env);
  return ok({
    email,
    message: email.configured
      ? "Email verification is on. The key is saved. Now send a test email; it will go to your admin email."
      : "Email is not set up yet. Paste your Brevo API key and tap Save.",
  });
}

export async function adminSaveEmailSettings(request, env) {
  await requireAdmin(request, env);
  await rateLimit(env, `admin-email-settings:${clientIp(request)}`, 20, 3600);
  const body = await readBody(request);
  const brevoKey = pick(body, "brevoApiKey", "brevo_api_key", "apiKey", "key");
  if (typeof brevoKey !== "string" || !brevoKey.trim()) {
    // Empty field: keep whatever is already saved, erase nothing.
    const email = await emailStatus(env);
    return ok({
      email,
      message: email.configured
        ? "No new key was entered, so the saved key was kept. Email verification is on."
        : "Paste your Brevo API key first, then tap Save.",
    });
  }
  const email = await saveBrevoApiKey(env, brevoKey);
  await logSecurityEvent(env, "brevo_key_saved", "", clientIp(request));
  return ok({
    email,
    message: "The key is saved. Email verification is on. Now send a test email; it will go to your admin email.",
  });
}

export async function adminTestEmail(request, env) {
  await requireAdmin(request, env);
  await rateLimit(env, `admin-test-email:${clientIp(request)}`, 10, 3600);
  const body = await readBody(request).catch(() => ({}));
  const to = normalizeEmail(pick(body, "to", "email") || adminEmail(env));
  if (!isValidEmail(to)) throw new ApiError(400, "email_invalid", "Enter a valid email address.");
  const result = await sendTestEmail(env, to);
  return ok({ sent: true, to, messageId: result.messageId,
    message: `Test email sent to ${to}.` });
}

/** Publish OTA version info / bundle manifest (see README "OTA design"). */
export async function adminSetAppVersion(request, env) {
  await requireAdmin(request, env);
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
  await setSetting(env, "app_version", JSON.stringify(info));
  if (body.manifest && typeof body.manifest === "object") {
    await setSetting(env, "ota_manifest", JSON.stringify(body.manifest).slice(0, 200_000));
  }
  return ok({ appVersion: info, message: `Version ${version} published.` });
}
