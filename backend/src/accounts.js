// Account safety (owner order 2026-12-21, held bundle):
// complete account deletion (member themself + Admin with the
// separate deleteUsers right), Gmail change with Admin approval
// BEFORE any code is sent, and the logged-out recovery path
// that joins password help to a Gmail change.
//
// Gmail change flow: member requests from My profile -> an
// admin holding the separate emailChange right approves ->
// only then a 6-digit code goes to the NEW Gmail and a push
// tells the member. The code is valid 24 hours (BCW's own
// system decides this; the email sender only sends), 5 wrong
// tries burn it, resend (60-second cooldown) kills the old
// code, and the approval itself lasts 7 days. The state lives
// on the server, so closing the app loses nothing: on reopen
// /api/me carries it and Home shows "Enter Gmail change code".
//
// Recovery: a logged-out member who lost the old Gmail and
// forgot the password uses Forgot password, writes the
// WhatsApp number and the new Gmail. Password help (identity
// checked by the Admin team) gives the temporary password;
// the Gmail change waits as its own request for an admin with
// the emailChange right. The code alone never opens anything:
// it can only be entered inside the logged-in account, after
// the new password is set.
import {
  ApiError, ok, readBody, normalizeEmail, isValidEmail,
  cleanString, pick, nowIso, addMinutesIso, randomCode,
  hashCode, timingSafeEqual, clientIp, bearerToken,
  verifyPassword,
} from "./util.js";
import {
  all, first, run, publicUser, getUserById, getSession,
  rateLimit, logSecurityEvent, getJsonSetting, setSetting,
  refreshSearchText,
} from "./db.js";
import {
  requirePermission, maskUserContact, alertOwnerOfAdminAction,
  ensureAdminsTable,
} from "./admin.js";
import { sendEmailChangeCode } from "./email.js";
import {
  notifyAdminApproval, notifyUserApproval, schedulePush,
} from "./push.js";

export const EMAIL_CHANGE_CODE_HOURS = 24;
export const EMAIL_CHANGE_APPROVAL_DAYS = 7;
export const EMAIL_CHANGE_MAX_ATTEMPTS = 5;
export const EMAIL_CHANGE_RESEND_COOLDOWN_SECONDS = 60;

let tableReady = false;
export async function ensureEmailChangeTable(env) {
  if (tableReady) return;
  await run(env, `CREATE TABLE IF NOT EXISTS email_change_requests (
    id TEXT PRIMARY KEY,
    user_id TEXT NOT NULL,
    old_email TEXT NOT NULL DEFAULT '',
    new_email TEXT NOT NULL,
    reason TEXT NOT NULL DEFAULT '',
    source TEXT NOT NULL DEFAULT 'profile',
    status TEXT NOT NULL DEFAULT 'pending',
    code_hash TEXT,
    code_attempts INTEGER NOT NULL DEFAULT 0,
    code_sent_at TEXT,
    code_expires_at TEXT,
    approved_expires_at TEXT,
    created_at TEXT NOT NULL,
    decided_by TEXT,
    decided_at TEXT,
    completed_at TEXT
  )`);
  await run(env, "CREATE INDEX IF NOT EXISTS "
    + "idx_email_change_user ON email_change_requests "
    + "(user_id, created_at DESC)");
  await run(env, "CREATE INDEX IF NOT EXISTS "
    + "idx_email_change_status ON email_change_requests "
    + "(status, created_at DESC)");
  tableReady = true;
}

export async function pendingEmailChangeCount(env) {
  await ensureEmailChangeTable(env);
  const row = await first(env,
    "SELECT COUNT(*) AS n FROM email_change_requests "
    + "WHERE status = 'pending'");
  return row ? row.n : 0;
}

// ---------- member session (local, avoids an auth.js cycle) ----------

async function requireMember(request, env, { allowBlocked = false } = {}) {
  const session = await getSession(env, bearerToken(request));
  if (!session || session.role !== "user") {
    throw new ApiError(401, "not_logged_in",
      "Please log in again. براہ کرم دوبارہ لاگ ان کریں۔");
  }
  const user = await getUserById(env, session.user_id);
  if (!user) {
    throw new ApiError(401, "not_logged_in",
      "Please log in again. براہ کرم دوبارہ لاگ ان کریں۔");
  }
  if (user.status === "blocked" && !allowBlocked) {
    throw new ApiError(403, "blocked",
      "This account is blocked. یہ اکاؤنٹ بلاک ہے۔",
      { status: "blocked" });
  }
  return { session, user };
}

// ---------- Gmail validation / availability ----------

export function validateGmailAddress(value) {
  const email = normalizeEmail(value);
  if (!isValidEmail(email) || !email.endsWith("@gmail.com")) {
    throw new ApiError(400, "gmail_only",
      "Please use a Gmail address ending in @gmail.com. "
      + "براہ کرم @gmail.com پر ختم ہونے والا Gmail ایڈریس لکھیں۔");
  }
  return email;
}

export async function assertEmailAvailable(env, newEmail, userId) {
  const taken = await first(env,
    "SELECT id FROM users WHERE email = ? AND id != ?",
    newEmail, userId);
  if (taken) {
    throw new ApiError(409, "email_taken",
      "This Gmail is already used by another BCW account. "
      + "Use a different Gmail. یہ Gmail کسی اور BCW اکاؤنٹ "
      + "پر پہلے سے استعمال ہو رہی ہے۔ دوسری Gmail لکھیں۔");
  }
  // A Gmail belonging to an Admin account may only move to the
  // member account already linked to that admin; otherwise a
  // later identity link could attach to the wrong person.
  try {
    await ensureAdminsTable(env);
    const adminRow = await first(env,
      `SELECT id, linked_user_id FROM admins
        WHERE email = ? AND status = 'active'`, newEmail);
    if (adminRow && adminRow.linked_user_id !== userId) {
      throw new ApiError(409, "email_taken",
        "This Gmail cannot be used for this account. "
        + "Use a different Gmail. یہ Gmail اس اکاؤنٹ کے لیے "
        + "استعمال نہیں ہو سکتی۔ دوسری Gmail لکھیں۔");
    }
  } catch (err) {
    if (err instanceof ApiError) throw err;
    /* admins table not built yet: nothing to protect */
  }
  await ensureEmailChangeTable(env);
  const reserved = await first(env,
    `SELECT id FROM email_change_requests
      WHERE new_email = ? AND user_id != ?
        AND status IN ('pending', 'approved')`,
    newEmail, userId);
  if (reserved) {
    throw new ApiError(409, "email_taken",
      "This Gmail is already in a Gmail change request. "
      + "Use a different Gmail. یہ Gmail پہلے سے ایک Gmail "
      + "تبدیلی کی درخواست میں ہے۔ دوسری Gmail لکھیں۔");
  }
}

async function activeRequest(env, userId) {
  await ensureEmailChangeTable(env);
  return first(env,
    `SELECT * FROM email_change_requests
      WHERE user_id = ? AND status IN ('pending', 'approved')
      ORDER BY created_at DESC LIMIT 1`, userId);
}

async function latestRequest(env, userId) {
  await ensureEmailChangeTable(env);
  return first(env,
    `SELECT * FROM email_change_requests
      WHERE user_id = ? ORDER BY created_at DESC LIMIT 1`,
    userId);
}

function publicState(row) {
  if (!row) return null;
  // An approval older than 7 days is finished even if nobody
  // touched it; say so plainly instead of showing a code
  // screen that can never succeed.
  let status = row.status;
  if (status === "approved" && row.approved_expires_at
      && row.approved_expires_at <= nowIso()) {
    status = "expired";
  }
  return {
    id: row.id,
    status,
    newEmail: row.new_email,
    source: row.source || "profile",
    createdAt: row.created_at,
    decidedAt: row.decided_at || null,
    codeExpiresAt: row.code_expires_at || null,
    approvalExpiresAt: row.approved_expires_at || null,
    codeHours: EMAIL_CHANGE_CODE_HOURS,
  };
}

/** Carried in login / /api/me so reopening the app is clear. */
export async function emailChangeStateForUser(env, userId) {
  try {
    const row = await activeRequest(env, userId)
      || await latestRequest(env, userId);
    if (!row) return null;
    const state = publicState(row);
    // Old finished requests are not news on every login.
    if (["completed", "cancelled"].includes(state.status)) {
      return null;
    }
    return state;
  } catch {
    return null;
  }
}

async function assertNotAdminAccount(env, admin, userId, what) {
  if (admin.role === "owner") return;
  await ensureAdminsTable(env);
  const linked = await first(env,
    `SELECT role FROM admins
      WHERE linked_user_id = ? AND status = 'active'`,
    userId).catch(() => null);
  if (linked) {
    throw new ApiError(403, "owner_only",
      `This account belongs to the admin team. Only the owner can decide its ${what}.`);
  }
}

// ---------- create request (profile + recovery share this) ----------

export async function createEmailChangeRequest(env, user, {
  newEmail, reason = "", source = "profile", request = null, ctx = null,
} = {}) {
  const email = validateGmailAddress(newEmail);
  if (email === normalizeEmail(user.email)) {
    throw new ApiError(400, "email_same",
      "This is already your Gmail. Write the new Gmail. "
      + "یہ پہلے سے آپ کی Gmail ہے۔ نئی Gmail لکھیں۔");
  }
  await assertEmailAvailable(env, email, user.id);
  const existing = await activeRequest(env, user.id);
  if (existing) {
    if (existing.new_email === email) {
      // Repeat of a waiting request still alerts (same
      // missed-notification fix as password help).
      await schedulePush(ctx, notifyAdminApproval(env, {
        permissionKey: "emailChange",
        title: "Gmail change request still waiting",
        message: `${user.name || "A member"} asked again to `
          + "change their Gmail. The earlier request is "
          + "still waiting.",
        target: "approvals",
      }));
      return existing;
    }
    throw new ApiError(409, "email_change_active",
      "You already have a Gmail change request waiting. "
      + "Cancel it first if you want a different Gmail. "
      + "آپ کی ایک Gmail تبدیلی کی درخواست پہلے سے موجود "
      + "ہے۔ دوسری Gmail چاہیے تو پہلے وہ منسوخ کریں۔");
  }
  const id = crypto.randomUUID();
  await run(env,
    `INSERT INTO email_change_requests
       (id, user_id, old_email, new_email, reason, source,
        status, created_at)
     VALUES (?, ?, ?, ?, ?, ?, 'pending', ?)`,
    id, user.id, user.email, email,
    cleanString(reason, 500), source, nowIso());
  await logSecurityEvent(env, "email_change_requested",
    `${user.name || "Member"} asked to change Gmail`
      + (source === "recovery" ? " (account recovery)" : ""),
    request ? clientIp(request) : "", user.id);
  await schedulePush(ctx, notifyAdminApproval(env, {
    permissionKey: "emailChange",
    title: "Gmail change request",
    message: `${user.name || "A member"} asked to change their Gmail.`,
    target: "approvals",
  }));
  return first(env,
    "SELECT * FROM email_change_requests WHERE id = ?", id);
}

export async function requestEmailChange(request, env, ctx) {
  const { user } = await requireMember(request, env);
  await rateLimit(env, `email-change:${user.id}`, 10, 3600);
  const body = await readBody(request);
  const row = await createEmailChangeRequest(env, user, {
    newEmail: pick(body, "newEmail", "email"),
    reason: pick(body, "reason"),
    source: "profile", request, ctx,
  });
  return ok({
    emailChange: publicState(row),
    message: "Your Gmail change request has been sent to "
      + "the Admin team. No code has been sent yet. When the "
      + "Admin team approves, a code will go to your new "
      + "Gmail and you will get a notification. You can close "
      + "the app; when you open it again, Enter Gmail change "
      + "code will be waiting on Home. آپ کی Gmail تبدیلی کی "
      + "درخواست ایڈمن ٹیم کو بھیج دی گئی ہے۔ ابھی کوئی کوڈ "
      + "نہیں بھیجا گیا۔ منظوری کے بعد کوڈ نئی Gmail پر جائے "
      + "گا اور آپ کو اطلاع ملے گی۔",
  });
}

export async function myEmailChange(request, env) {
  const { user } = await requireMember(request, env);
  const row = await activeRequest(env, user.id)
    || await latestRequest(env, user.id);
  return ok({ emailChange: publicState(row) });
}

export async function cancelEmailChange(request, env) {
  const { user } = await requireMember(request, env);
  const row = await activeRequest(env, user.id);
  if (!row) {
    return ok({ emailChange: null,
      message: "No Gmail change request is waiting." });
  }
  await run(env,
    `UPDATE email_change_requests
        SET status = 'cancelled', code_hash = NULL
      WHERE id = ?`, row.id);
  await logSecurityEvent(env, "email_change_cancelled",
    `${user.name || "Member"} cancelled their Gmail change request`,
    clientIp(request), user.id);
  return ok({ emailChange: null,
    message: "Gmail change request cancelled. "
      + "Gmail تبدیلی کی درخواست منسوخ ہو گئی۔" });
}

// ---------- code issue / resend / verify ----------

async function issueCode(env, row) {
  const code = randomCode();
  const now = nowIso();
  await run(env,
    `UPDATE email_change_requests
        SET code_hash = ?, code_attempts = 0,
            code_sent_at = ?, code_expires_at = ?
      WHERE id = ?`,
    await hashCode(env, `email-change:${row.id}`, code),
    now, addMinutesIso(EMAIL_CHANGE_CODE_HOURS * 60), row.id);
  let emailSent = true;
  let emailError = null;
  try {
    await sendEmailChangeCode(env, row.new_email, code);
  } catch (err) {
    emailSent = false;
    emailError = err instanceof ApiError
      ? err.message : "Email could not be sent.";
  }
  return {
    emailSent, emailError,
    ...(env.DEV_RETURN_CODES === "true" ? { devCode: code } : {}),
  };
}

export async function resendEmailChangeCode(request, env) {
  const { user } = await requireMember(request, env);
  await rateLimit(env, `email-change-resend:${user.id}`, 10, 3600);
  const row = await activeRequest(env, user.id);
  if (!row || row.status !== "approved") {
    throw new ApiError(409, "not_approved_yet",
      "Your Gmail change is not approved yet. The code is "
      + "sent only after Admin approval. آپ کی Gmail تبدیلی "
      + "ابھی منظور نہیں ہوئی۔ کوڈ منظوری کے بعد ہی بھیجا "
      + "جائے گا۔");
  }
  if (row.approved_expires_at
      && row.approved_expires_at <= nowIso()) {
    throw new ApiError(409, "approval_expired",
      "This Gmail change approval has ended. Please send a "
      + "new Gmail change request from My profile. اس Gmail "
      + "تبدیلی کی منظوری ختم ہو گئی ہے۔ My profile سے نئی "
      + "درخواست بھیجیں۔");
  }
  if (row.code_sent_at) {
    const wait = EMAIL_CHANGE_RESEND_COOLDOWN_SECONDS
      - Math.floor((Date.now()
        - Date.parse(row.code_sent_at)) / 1000);
    if (wait > 0) {
      throw new ApiError(429, "resend_cooldown",
        `Please wait ${wait} seconds before asking for a new code. `
        + "نیا کوڈ مانگنے سے پہلے تھوڑا انتظار کریں۔",
        { retryAfterSeconds: wait });
    }
  }
  await assertEmailAvailable(env, row.new_email, user.id);
  const sent = await issueCode(env, row);
  await logSecurityEvent(env, "email_change_code_resent",
    `${user.name || "Member"} asked for a new Gmail change code`,
    clientIp(request), user.id);
  const fresh = await first(env,
    "SELECT * FROM email_change_requests WHERE id = ?", row.id);
  return ok({
    emailChange: publicState(fresh), ...sent,
    message: sent.emailSent
      ? "A new code was sent to your new Gmail. It is valid "
        + "for 24 hours. The old code no longer works. Check "
        + "Spam and All Mail, and search for BCW, if you "
        + "cannot find it. نیا کوڈ آپ کی نئی Gmail پر بھیج "
        + "دیا گیا ہے۔ یہ 24 گھنٹے کارآمد ہے۔ پرانا کوڈ اب "
        + "نہیں چلے گا۔"
      : "The code email could not be sent just now. Please "
        + "tap Resend code again in a little while.",
  });
}

export async function verifyEmailChange(request, env) {
  const { session, user } = await requireMember(request, env);
  await rateLimit(env, `email-change-verify:${user.id}`, 30, 3600);
  const body = await readBody(request);
  const code = String(pick(body, "code") ?? "").replace(/\D/g, "");
  if (code.length !== 6) {
    throw new ApiError(400, "code_required",
      "Enter the 6-digit code from your new Gmail. "
      + "اپنی نئی Gmail سے آیا ہوا 6 ہندسوں کا کوڈ لکھیں۔");
  }
  const row = await activeRequest(env, user.id);
  if (!row || row.status !== "approved") {
    throw new ApiError(409, "not_approved_yet",
      "Your Gmail change is not approved yet. آپ کی Gmail "
      + "تبدیلی ابھی منظور نہیں ہوئی۔");
  }
  if (row.approved_expires_at
      && row.approved_expires_at <= nowIso()) {
    throw new ApiError(409, "approval_expired",
      "This Gmail change approval has ended. Please send a "
      + "new Gmail change request from My profile.");
  }
  if (!row.code_hash || !row.code_expires_at
      || row.code_expires_at <= nowIso()) {
    throw new ApiError(400, "code_expired",
      "This code has expired. Tap Resend code to get a new "
      + "one. یہ کوڈ ختم ہو گیا ہے۔ نیا کوڈ لینے کے لیے "
      + "Resend code پر ٹیپ کریں۔");
  }
  if (row.code_attempts >= EMAIL_CHANGE_MAX_ATTEMPTS) {
    throw new ApiError(429, "too_many_attempts",
      "Too many wrong codes. Tap Resend code to get a new "
      + "one. بہت زیادہ غلط کوڈ لکھے گئے۔ نیا کوڈ لینے کے "
      + "لیے Resend code پر ٹیپ کریں۔");
  }
  const expected = await hashCode(
    env, `email-change:${row.id}`, code);
  if (!timingSafeEqual(expected, row.code_hash)) {
    const attempts = row.code_attempts + 1;
    await run(env,
      "UPDATE email_change_requests SET code_attempts = ? WHERE id = ?",
      attempts, row.id);
    const left = Math.max(
      0, EMAIL_CHANGE_MAX_ATTEMPTS - attempts);
    throw new ApiError(400, "code_wrong",
      left > 0
        ? `Wrong code. ${left} ${left === 1 ? "try" : "tries"} left. `
          + "کوڈ غلط ہے۔ نئی Gmail والا کوڈ دوبارہ دیکھ کر لکھیں۔"
        : "Wrong code. Tap Resend code to get a new one. "
          + "کوڈ غلط ہے۔ نیا کوڈ لینے کے لیے Resend code پر ٹیپ کریں۔",
      { attemptsLeft: left });
  }
  await assertEmailAvailable(env, row.new_email, user.id);
  const now = nowIso();
  const nextStatus = user.status === "unverified"
    ? "waiting" : user.status;
  await run(env,
    `UPDATE users SET email = ?, status = ?,
       email_verified_at = ?, updated_at = ? WHERE id = ?`,
    row.new_email, nextStatus, now, now, user.id);
  await run(env,
    `UPDATE email_change_requests
        SET status = 'completed', code_hash = NULL,
            completed_at = ? WHERE id = ?`, now, row.id);
  const fresh = await getUserById(env, user.id);
  await refreshSearchText(env, fresh);
  // Other phones must log in again with the new Gmail; this
  // phone stays signed in.
  await run(env,
    `DELETE FROM sessions
      WHERE user_id = ? AND role = 'user' AND id != ?`,
    user.id, session.id);
  await logSecurityEvent(env, "email_change_completed",
    `${user.name || "Member"} changed their Gmail`,
    clientIp(request), user.id);
  return ok({
    user: publicUser(fresh), status: fresh.status,
    emailChange: null,
    message: "Your Gmail has been changed. From now on, log "
      + "in with your new Gmail. آپ کی Gmail بدل گئی ہے۔ اب "
      + "سے نئی Gmail سے لاگ ان کریں۔",
  });
}

// ---------- Admin: Gmail change queue ----------

export async function adminEmailChangeList(request, env) {
  const admin = await requirePermission(request, env, "emailChange");
  await ensureEmailChangeTable(env);
  const rows = await all(env,
    `SELECT r.*, u.name, u.email AS current_email, u.whatsapp,
            u.status AS user_status
       FROM email_change_requests r
       JOIN users u ON u.id = r.user_id
      ORDER BY CASE r.status WHEN 'pending' THEN 0
               WHEN 'approved' THEN 1 ELSE 2 END,
               r.created_at DESC
      LIMIT 50`);
  return ok({
    requests: rows.map((r) => {
      // Holding emailChange inherently means seeing the NEW
      // Gmail being approved. The current email / WhatsApp
      // stay masked without their own rights.
      const masked = maskUserContact(
        { email: r.current_email, whatsapp: r.whatsapp }, admin);
      return {
        id: r.id, status: publicState(r).status,
        name: r.name, email: masked.email,
        whatsapp: masked.whatsapp, newEmail: r.new_email,
        reason: r.reason || "", source: r.source || "profile",
        userStatus: r.user_status, createdAt: r.created_at,
        decidedBy: r.decided_by, decidedAt: r.decided_at,
        codeExpiresAt: r.code_expires_at,
      };
    }),
    warning: "Approve only when you are sure this is the "
      + "member's own new Gmail. The code then goes to the "
      + "new Gmail and is valid for 24 hours.",
  });
}

export async function adminEmailChangeApprove(request, env, id, ctx) {
  const admin = await requirePermission(request, env, "emailChange");
  await ensureEmailChangeTable(env);
  const row = await first(env,
    `SELECT r.*, u.name, u.email AS current_email
       FROM email_change_requests r
       JOIN users u ON u.id = r.user_id WHERE r.id = ?`, id);
  if (!row) throw new ApiError(404, "not_found", "Request not found.");
  if (row.status !== "pending") {
    throw new ApiError(409, "already_decided",
      "This request was already decided.");
  }
  await assertNotAdminAccount(env, admin, row.user_id, "Gmail change");
  await assertEmailAvailable(env, row.new_email, row.user_id);
  const now = nowIso();
  await run(env,
    `UPDATE email_change_requests
        SET status = 'approved', decided_by = ?, decided_at = ?,
            approved_expires_at = ?
      WHERE id = ?`,
    admin.email, now,
    addMinutesIso(EMAIL_CHANGE_APPROVAL_DAYS * 24 * 60), id);
  const fresh = await first(env,
    "SELECT * FROM email_change_requests WHERE id = ?", id);
  const sent = await issueCode(env, fresh);
  await logSecurityEvent(env, "email_change_approved",
    `Gmail change approved for ${row.name || "member"} by ${admin.email}`,
    clientIp(request), row.user_id);
  await alertOwnerOfAdminAction(env, admin,
    `approved a Gmail change for ${row.name || "a member"}`);
  await schedulePush(ctx, notifyUserApproval(env, {
    userId: row.user_id,
    title: "Gmail change approved",
    message: "Your Gmail change is approved. A code was sent "
      + "to your new Gmail. Open BCW Tools Pro and tap Enter "
      + "Gmail change code. The code is valid for 24 hours.",
    target: "email-change",
  }));
  return ok({
    emailSent: sent.emailSent,
    message: sent.emailSent
      ? "Approved. A code was sent to the member's new Gmail, "
        + "valid for 24 hours, and the member was notified. "
        + "When they open the app, Enter Gmail change code "
        + "will be waiting on Home."
      : "Approved, but the code email could not be sent just "
        + "now. The member was notified and can tap Resend "
        + "code inside the app.",
  });
}

/**
 * Profile-approval Gmail change (owner order 2026-12-24): the
 * Gmail is one field of the bundled profile request. When that
 * bundle is approved by an admin who also holds the emailChange
 * right (checked by the caller), the change moves to the code
 * stage here: a 6-digit code goes to the NEW Gmail and the
 * address is accepted only when the member enters that code
 * (verifyEmailChange). The old Gmail keeps working until then.
 */
export async function approveProfileEmailChange(env, admin, user,
                                                newEmail, ctx) {
  const email = validateGmailAddress(newEmail);
  await assertNotAdminAccount(env, admin, user.id, "Gmail change");
  await assertEmailAvailable(env, email, user.id);
  const existing = await activeRequest(env, user.id);
  const now = nowIso();
  let row;
  if (existing && existing.new_email === email
      && existing.status === "approved") {
    return { alreadyApproved: true, emailSent: true };
  }
  if (existing && existing.new_email !== email) {
    throw new ApiError(409, "email_change_active",
      "This member already has a different Gmail change "
      + "waiting. That request must finish or be cancelled "
      + "first; this profile request stays waiting.");
  }
  if (existing) {
    await run(env,
      `UPDATE email_change_requests
          SET status = 'approved', decided_by = ?, decided_at = ?,
              approved_expires_at = ?
        WHERE id = ?`,
      admin.email, now,
      addMinutesIso(EMAIL_CHANGE_APPROVAL_DAYS * 24 * 60),
      existing.id);
    row = await first(env,
      "SELECT * FROM email_change_requests WHERE id = ?",
      existing.id);
  } else {
    const id = crypto.randomUUID();
    await run(env,
      `INSERT INTO email_change_requests
         (id, user_id, old_email, new_email, reason, source,
          status, created_at, decided_by, decided_at,
          approved_expires_at)
       VALUES (?, ?, ?, ?, '', 'profile', 'approved', ?, ?, ?, ?)`,
      id, user.id, user.email, email, now, admin.email, now,
      addMinutesIso(EMAIL_CHANGE_APPROVAL_DAYS * 24 * 60));
    row = await first(env,
      "SELECT * FROM email_change_requests WHERE id = ?", id);
  }
  const sent = await issueCode(env, row);
  await logSecurityEvent(env, "email_change_approved",
    `Gmail change approved in profile approval for `
    + `${user.name || "member"} by ${admin.email}`, "", user.id);
  await schedulePush(ctx, notifyUserApproval(env, {
    userId: user.id,
    title: "Gmail change approved",
    message: "Your profile is approved. A verification code "
      + "was sent to your new Gmail. Open BCW Tools Pro and "
      + "tap Enter Gmail change code. Your Gmail changes "
      + "only after you enter that code. It is valid for "
      + "24 hours.",
    target: "email-change",
  }));
  return { alreadyApproved: false, emailSent: sent.emailSent };
}

export async function adminEmailChangeReject(request, env, id, ctx) {
  const admin = await requirePermission(request, env, "emailChange");
  await ensureEmailChangeTable(env);
  const row = await first(env,
    `SELECT r.*, u.name FROM email_change_requests r
       JOIN users u ON u.id = r.user_id WHERE r.id = ?`, id);
  if (!row) throw new ApiError(404, "not_found", "Request not found.");
  if (!["pending", "approved"].includes(row.status)) {
    throw new ApiError(409, "already_decided",
      "This request was already decided.");
  }
  await assertNotAdminAccount(env, admin, row.user_id, "Gmail change");
  await run(env,
    `UPDATE email_change_requests
        SET status = 'rejected', code_hash = NULL,
            decided_by = ?, decided_at = ?
      WHERE id = ?`, admin.email, nowIso(), id);
  await logSecurityEvent(env, "email_change_rejected",
    `Gmail change rejected for ${row.name || "member"} by ${admin.email}`,
    clientIp(request), row.user_id);
  await schedulePush(ctx, notifyUserApproval(env, {
    userId: row.user_id,
    title: "Gmail change request",
    message: "Your Gmail change request was not approved. "
      + "Please contact the Admin team.",
    target: "email-change",
  }));
  return ok({ message: "Gmail change request rejected." });
}

// ---------- complete account deletion ----------

async function tableNames(env) {
  const rows = await all(env,
    "SELECT name FROM sqlite_master WHERE type = 'table'");
  return new Set(rows.map((r) => r.name));
}

async function columnNames(env, table) {
  const rows = await all(env, `PRAGMA table_info(${table})`);
  return new Set(rows.map((r) => r.name));
}

/**
 * Delete the member account and its personal data. Public
 * historical records that are not personal (a cricket match
 * score) stay, with the member's identity removed from them;
 * everything that identifies or belongs to the member goes.
 * Sessions and push tokens die with the account, the email
 * and WhatsApp number are freed, and only a minimal audit
 * line (former name + who deleted + when) remains in the
 * Owner log, with no email, WhatsApp or user id.
 */
export async function deleteAccountData(env, user, {
  actorLabel, request = null,
} = {}) {
  const userId = user.id;
  const tables = await tableNames(env);
  const has = (t) => tables.has(t);
  const del = async (table, where, ...params) => {
    if (has(table)) {
      await run(env, `DELETE FROM ${table} WHERE ${where}`, ...params);
    }
  };
  const upd = async (table, set, where, ...params) => {
    if (has(table)) {
      await run(env, `UPDATE ${table} SET ${set} WHERE ${where}`,
        ...params);
    }
  };

  // Stored voice/file objects (R2) belonging to the member.
  const objectKeys = [];
  for (const [table, column, where] of [
    ["chat_messages", "audio_key", "user_id = ?"],
    ["admin_thread_messages", "audio_key", "user_id = ?"],
    ["files", "storage_key", "user_id = ?"],
    ["personal_messages", "audio_key",
      "pair_low = ? OR pair_high = ?"],
    ["personal_messages", "attach_key",
      "pair_low = ? OR pair_high = ?"],
  ]) {
    if (!has(table)) continue;
    const cols = await columnNames(env, table);
    if (!cols.has(column)) continue;
    const rows = await all(env,
      `SELECT ${column} AS k FROM ${table} WHERE ${where}`,
      ...(where.includes("pair_low") ? [userId, userId] : [userId]));
    for (const r of rows) if (r.k) objectKeys.push(r.k);
  }

  // Reply quotes of the member's public messages in other
  // people's messages lose the name and quoted text.
  if (has("chat_messages")) {
    await run(env,
      `UPDATE chat_messages
          SET reply_to_name = 'Deleted member', reply_to_body = ''
        WHERE reply_to_id IN
          (SELECT id FROM chat_messages WHERE user_id = ?)`,
      userId);
  }
  // Reports other members made about this member carry a
  // snapshot of their words/name: delete those rows too.
  if (has("admin_thread_messages")) {
    const cols = await columnNames(env, "admin_thread_messages");
    if (cols.has("report_author_id")) {
      await del("admin_thread_messages",
        "report_author_id = ?", userId);
    }
  }

  // Cricket: personal rows go; match history stays anonymous.
  await del("cricket_followers", "user_id = ?", userId);
  await del("cricket_event_managers", "user_id = ?", userId);
  if (has("cricket_requests")) {
    await del("cricket_requests",
      "(requester_id = ? OR scorer_user_id = ?) "
      + "AND status != 'approved'", userId, userId);
    await upd("cricket_requests",
      "contact_phone = '', payload_json = '{}', "
      + "verification_note = '', rejection_reason = '', "
      + "requester_id = CASE WHEN requester_id = ? "
      + "THEN 'deleted' ELSE requester_id END, "
      + "scorer_user_id = CASE WHEN scorer_user_id = ? "
      + "THEN 'deleted' ELSE scorer_user_id END",
      "requester_id = ? OR scorer_user_id = ?",
      userId, userId, userId, userId);
  }
  await upd("cricket_events", "organizer_id = 'deleted'",
    "organizer_id = ?", userId);
  await upd("cricket_matches", "scorer_user_id = 'deleted'",
    "scorer_user_id = ?", userId);
  await upd("cricket_balls", "recorded_by = 'deleted'",
    "recorded_by = ?", userId);
  await upd("cricket_audit", "actor_id = 'deleted', detail = ''",
    "actor_id = ?", userId);

  // Voice room.
  for (const t of [
    "voice_room_presence", "voice_room_seats",
    "voice_room_hosts", "voice_room_bans",
    "voice_room_messages", "voice_room_mic_sessions",
    "voice_room_event_requests",
  ]) await del(t, "user_id = ?", userId);
  await del("voice_room_reports",
    "reporter_id = ? OR target_user_id = ?", userId, userId);

  await del("public_message_receipts",
    "message_id IN (SELECT id FROM chat_messages WHERE user_id = ?)",
    userId);
  // Personal 1-to-1 messages, friends, blocks, settings.
  for (const [t, where] of [
    ["personal_messages", "pair_low = ? OR pair_high = ?"],
    ["personal_friends", "pair_low = ? OR pair_high = ?"],
    ["personal_blocks", "blocker_id = ? OR blocked_id = ?"],
    ["personal_chat_state", "user_id = ? OR other_id = ?"],
  ]) {
    if (has(t)) await run(env, `DELETE FROM ${t} WHERE ${where}`,
      userId, userId);
  }
  await del("personal_settings", "user_id = ?", userId);
  await del("personal_hides", "user_id = ?", userId);
  // Chat, community, requests, private data.
  for (const [t, where] of [
    ["chat_messages", "user_id = ?"],
    ["public_message_receipts", "user_id = ?"],
    ["chat_mutes", "user_id = ?"],
    ["admin_thread_messages", "user_id = ?"],
    ["admin_thread_blocks", "user_id = ?"],
    ["community_submissions", "user_id = ?"],
    ["name_change_requests", "user_id = ?"],
    ["profile_change_requests", "user_id = ?"],
    ["notes", "user_id = ?"],
    ["files", "user_id = ?"],
    ["tool_events", "user_id = ?"],
    ["visits", "user_id = ?"],
    ["email_verifications", "user_id = ?"],
    ["password_resets", "user_id = ?"],
    ["password_help_requests", "user_id = ?"],
    ["email_change_requests", "user_id = ?"],
    ["sessions", "user_id = ? AND role = 'user'"],
  ]) await del(t, where, userId);
  await del("push_tokens",
    "owner_type = 'user' AND owner_id = ?", userId);
  await del("push_preferences",
    "owner_type = 'user' AND owner_id = ?", userId);

  // Admin identity link and update-tester membership.
  if (has("admins")) {
    const cols = await columnNames(env, "admins");
    if (cols.has("linked_user_id")) {
      await run(env,
        `UPDATE admins SET linked_user_id = NULL,
           identity_confirmed_at = NULL,
           identity_confirmed_by = NULL, show_admin_tag = 0
         WHERE linked_user_id = ?`, userId);
    }
  }
  try {
    const ids = await getJsonSetting(env, "update_testers", []);
    if (Array.isArray(ids)
        && ids.map(String).includes(String(userId))) {
      await setSetting(env, "update_testers", JSON.stringify(
        ids.filter((x) => String(x) !== String(userId))));
    }
  } catch { /* tester list is best-effort */ }

  // Prior audit rows and rate-limit keys naming the member.
  await del("security_events", "user_id = ?", userId);
  if (has("security_events")) {
    for (const needle of [user.email, user.whatsapp]) {
      if (needle) {
        await run(env,
          "DELETE FROM security_events WHERE instr(detail, ?) > 0",
          needle);
      }
    }
  }
  if (has("rate_limits")) {
    for (const needle of [userId, user.email, user.whatsapp]) {
      if (needle) {
        await run(env,
          "DELETE FROM rate_limits WHERE instr(key, ?) > 0",
          String(needle).toLowerCase());
      }
    }
  }

  await run(env, "DELETE FROM users WHERE id = ?", userId);

  if (env.BCW_FILES) {
    for (const key of objectKeys) {
      try { await env.BCW_FILES.delete(key); } catch { /* gone */ }
    }
  }
  await logSecurityEvent(env,
    actorLabel === "member"
      ? "account_deleted_by_member"
      : "account_deleted_by_admin",
    actorLabel === "member"
      ? `${user.name || "Member"} deleted their own account`
      : `${user.name || "Member"} deleted by ${actorLabel}`,
    request ? clientIp(request) : "", null);
}

/** Member deletes their own account (Play requirement). */
export async function deleteMyAccount(request, env) {
  const { user } = await requireMember(
    request, env, { allowBlocked: true });
  await rateLimit(env, `delete-account:${user.id}`, 5, 3600);
  const body = await readBody(request);
  const password = pick(body, "password");
  const confirm = cleanString(pick(body, "confirm"), 20)
    .toUpperCase();
  if (confirm !== "DELETE") {
    throw new ApiError(400, "confirm_required",
      "Type DELETE to confirm. This cannot be undone. "
      + "تصدیق کے لیے DELETE لکھیں۔ یہ واپس نہیں ہو سکتا۔");
  }
  const passwordOk = password && (await verifyPassword(
      password, user.password_hash)
    || await verifyPassword(
      String(password).trim(), user.password_hash));
  if (!passwordOk) {
    throw new ApiError(401, "password_wrong",
      "Password is wrong. Your account was not deleted. "
      + "پاس ورڈ غلط ہے۔ آپ کا اکاؤنٹ حذف نہیں ہوا۔");
  }
  await deleteAccountData(env, user,
    { actorLabel: "member", request });
  return ok({
    deleted: true,
    message: "Your account and your personal data have been "
      + "deleted. آپ کا اکاؤنٹ اور آپ کی ذاتی معلومات حذف "
      + "کر دی گئی ہیں۔",
  });
}

/** Admin deletes a member account (separate deleteUsers right). */
export async function adminDeleteUser(request, env, userId) {
  const admin = await requirePermission(request, env, "deleteUsers");
  const body = await readBody(request).catch(() => ({}));
  const confirm = cleanString(pick(body, "confirm"), 20)
    .toUpperCase();
  if (confirm !== "DELETE") {
    throw new ApiError(400, "confirm_required",
      "Confirm the deletion first. It cannot be undone.");
  }
  const user = await getUserById(env, userId);
  if (!user) throw new ApiError(404, "user_not_found", "User not found.");
  // Admin-team member accounts: a team admin can never delete
  // one; the Owner's own member account cannot be deleted
  // from Admin at all (the Owner may delete it themself from
  // My profile with their password).
  await ensureAdminsTable(env);
  const linked = await first(env,
    `SELECT role FROM admins
      WHERE linked_user_id = ? AND status = 'active'`,
    userId).catch(() => null);
  if (linked && linked.role === "owner") {
    throw new ApiError(403, "owner_protected",
      "This is the owner's member account. It cannot be "
      + "deleted from BCW Admin.");
  }
  if (linked && admin.role !== "owner") {
    throw new ApiError(403, "owner_only",
      "This account belongs to the admin team. Only the "
      + "owner can delete it.");
  }
  const name = user.name || "Member";
  await deleteAccountData(env, user,
    { actorLabel: admin.email, request });
  await alertOwnerOfAdminAction(env, admin,
    `deleted member account ${name}`);
  return ok({
    deleted: true,
    message: `${name}'s account and personal data have been `
      + "deleted. This cannot be undone.",
  });
}

