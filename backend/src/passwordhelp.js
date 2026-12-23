// Password help from the Admin team (owner-approved design,
// 2026-12-21). A member who cannot receive the email code can
// request help instead: no email is sent. An admin holding the
// separate passwordHelp right (default off; owner always)
// checks the person's identity themselves, then generates a
// one-time temporary password, shown once on their screen, and
// tells it to the member personally. The member logs in with
// it and must set a new password before the account opens.
// The original password is never shown to anyone: only its
// hash exists. Temporary passwords are stored hashed, expire
// in 24 hours, work once, and every step is logged for the
// owner. Old sessions are revoked when the new password is set.
import {
  ApiError, ok, readBody, normalizeEmail, normalizeWhatsapp,
  cleanString, pick, nowIso, correctWhatsapp, addMinutesIso, hashPassword,
  verifyPassword, validatePassword, clientIp, sha256Hex,
} from "./util.js";
import {
  all, first, run, publicUser, getUserById, createSession,
  deleteUserSessions, rateLimit, logSecurityEvent,
} from "./db.js";
import { requirePermission, maskUserContact, alertOwnerOfAdminAction, ensureAdminsTable } from "./admin.js";
import { notifyAdminApproval, schedulePush } from "./push.js";
import {
  createEmailChangeRequest, emailChangeStateForUser,
  validateGmailAddress,
} from "./accounts.js";
import { hasPermission } from "./admin.js";
import { sendTemporaryPassword, emailStatus } from "./email.js";

let tableReady = false;
export async function ensurePasswordHelpTable(env) {
  if (tableReady) return;
  await run(env, `CREATE TABLE IF NOT EXISTS password_help_requests (
    id TEXT PRIMARY KEY,
    user_id TEXT NOT NULL,
    identifier TEXT NOT NULL DEFAULT '',
    status TEXT NOT NULL DEFAULT 'pending',
    temp_hash TEXT,
    temp_expires_at TEXT,
    temp_token_hash TEXT,
    temp_token_expires_at TEXT,
    created_at TEXT NOT NULL,
    decided_by TEXT,
    decided_at TEXT,
    used_at TEXT,
    new_email TEXT NOT NULL DEFAULT ''
  )`);
  // Recovery Gmail (owner order 2026-12-21): a logged-out
  // member who also lost the old Gmail writes the new Gmail
  // here; it becomes its own Gmail change request when the
  // Admin team approves the password help.
  const cols = await all(env, "PRAGMA table_info(password_help_requests)");
  if (cols.length && !cols.some((c) => c.name === "new_email")) {
    try {
      await run(env, "ALTER TABLE password_help_requests "
        + "ADD COLUMN new_email TEXT NOT NULL DEFAULT ''");
    } catch (err) {
      if (!/duplicate column/i.test(String(err?.message || err))) throw err;
    }
  }
  tableReady = true;
}

export async function pendingPasswordHelpCount(env) {
  await ensurePasswordHelpTable(env);
  const row = await first(env,
    "SELECT COUNT(*) AS n FROM password_help_requests WHERE status = 'pending'");
  return row ? row.n : 0;
}

async function findUser(env, identifier) {
  if (identifier.includes("@")) {
    return first(env, "SELECT * FROM users WHERE email = ?",
      normalizeEmail(identifier));
  }
  const digits = identifier.replace(/\D/g, "");
  const forms = new Set([normalizeWhatsapp(identifier),
    "+" + digits.replace(/^00/, ""), digits]);
  if (digits.startsWith("0")) forms.add("+92" + digits.slice(1));
  for (const form of forms) {
    if (!form) continue;
    const user = await first(env,
      "SELECT * FROM users WHERE whatsapp = ?", form);
    if (user) return user;
  }
  return null;
}

const GENERIC_MESSAGE =
  "If this account exists, a temporary password has been sent "
  + "to its registered email. Check Inbox and Spam. If it does "
  + "not arrive, the Admin team can also help you. "
  + "اگر یہ اکاؤنٹ موجود ہے تو عارضی پاس ورڈ اس کے رجسٹرڈ ای میل "
  + "پر بھیج دیا گیا ہے۔ Inbox اور Spam دیکھیں۔";

/** Member asks the Admin team for password help. No email. */
export async function requestPasswordHelp(request, env, ctx) {
  const body = await readBody(request);
  const identifier = cleanString(
    pick(body, "identifier", "email", "whatsapp", "phone"), 254);
  // Optional new Gmail for the lost-Gmail recovery path.
  // Format is checked now (that reveals nothing about any
  // account); whether it is free is only checked later by
  // the Admin team, never in this generic answer.
  const rawNewEmail = cleanString(
    pick(body, "newEmail", "new_email"), 254);
  const newEmail = rawNewEmail
    ? validateGmailAddress(rawNewEmail) : "";
  if (!identifier) {
    throw new ApiError(400, "identifier_required",
      "Write your email or WhatsApp number. "
      + "اپنا ای میل یا WhatsApp نمبر لکھیں۔");
  }
  await rateLimit(env,
    `password-help:${clientIp(request)}:${identifier.toLowerCase()}`,
    5, 3600);
  await ensurePasswordHelpTable(env);
  const user = await findUser(env, identifier);
  // Generic answer either way: never reveal whether the
  // account exists.
  if (user && user.status !== "blocked") {
    const existing = await first(env,
      `SELECT id FROM password_help_requests
       WHERE user_id = ? AND status IN ('pending', 'approved')
         AND (temp_expires_at IS NULL OR temp_expires_at > ?)
       ORDER BY created_at DESC LIMIT 1`, user.id, nowIso());
    if (existing) {
      // A repeat request while one is already waiting must
      // still alert the Admin team (owner report 2026-12-21:
      // a friend's request brought no notification). Silently
      // swallowing the repeat meant a missed first alert was
      // never repeated. The hourly rate limit above bounds
      // how often this reminder can fire.
      await schedulePush(ctx, notifyAdminApproval(env, {
        permissionKey: "passwordHelp",
        title: "Password help request still waiting",
        message: `${user.name} asked again for password help. `
          + "The earlier request is still waiting.",
        target: "approvals",
      }));
    }
    if (!existing && !newEmail && (await emailStatus(env)).autoPasswordHelp) {
      // Automatic Gmail route (owner order 2026-12-23): temp goes
      // server-side to the REGISTERED email only, so no Admin needs
      // to be online. Lost-Gmail/newEmail still needs Admin identity
      // check below. If email fails, fall through to pending Admin help.
      const temp = generateTempPassword();
      const reqId = crypto.randomUUID();
      await run(env,
        `INSERT INTO password_help_requests
           (id, user_id, identifier, status, temp_hash,
            temp_expires_at, created_at, decided_by, decided_at, new_email)
         VALUES (?, ?, ?, 'approved', ?, ?, ?, 'automatic-email', ?, '')`,
        reqId, user.id, identifier,
        await hashPassword(normalizeTemp(temp)),
        addMinutesIso(24 * 60), nowIso(), nowIso());
      try {
        await sendTemporaryPassword(env, user.email, temp);
        await logSecurityEvent(env, "password_help_approved",
          `Temporary password emailed automatically for ${user.email}`,
          clientIp(request), user.id);
      } catch {
        await run(env, `UPDATE password_help_requests
          SET status='pending', temp_hash=NULL, temp_expires_at=NULL,
              decided_by=NULL, decided_at=NULL WHERE id=?`, reqId);
        await schedulePush(ctx, notifyAdminApproval(env, {
          permissionKey: "passwordHelp",
          title: "Password help request",
          message: `${user.name} asked the Admin team for password help. Email could not be sent automatically.`,
          target: "approvals",
        }));
      }
    } else if (!existing) {
      await run(env,
        `INSERT INTO password_help_requests
           (id, user_id, identifier, status, created_at, new_email)
         VALUES (?, ?, ?, 'pending', ?, ?)`,
        crypto.randomUUID(), user.id, identifier, nowIso(),
        newEmail);
      await logSecurityEvent(env, "password_help_requested",
        `Password help requested for ${user.email}`,
        clientIp(request), user.id);
      await schedulePush(ctx, notifyAdminApproval(env, {
        permissionKey: "passwordHelp",
        title: "Password help request",
        message: `${user.name} asked the Admin team for password help.`,
        target: "approvals",
      }));
    }
  }
  return ok({ message: GENERIC_MESSAGE });
}

/** Admin list: pending first, then recent decided. */
export async function adminPasswordHelpList(request, env) {
  const admin = await requirePermission(request, env, "passwordHelp");
  await ensurePasswordHelpTable(env);
  const rows = await all(env,
    `SELECT r.id, r.status, r.identifier, r.created_at,
            r.decided_by, r.decided_at, r.temp_expires_at,
            r.new_email,
            u.name, u.email, u.whatsapp, u.status AS user_status
       FROM password_help_requests r
       JOIN users u ON u.id = r.user_id
      ORDER BY CASE r.status WHEN 'pending' THEN 0 ELSE 1 END,
               r.created_at DESC
      LIMIT 50`);
  return ok({
    // Contact privacy (held audit 2026-12-21): passwordHelp alone
    // must not reveal email/WhatsApp; each stays masked without
    // its own viewEmail / viewPhone right, identifier included.
    requests: rows.map((r) => {
      const masked = maskUserContact(
        { email: r.email, whatsapp: r.whatsapp }, admin);
      const identifier = String(r.identifier || "").includes("@")
        ? masked.email : masked.whatsapp;
      return {
        id: r.id, status: r.status, identifier,
        // The requested new Gmail is shown only to an admin
        // who may see email or decide Gmail changes.
        newEmail: r.new_email
          ? (hasPermission(admin, "viewEmail")
              || hasPermission(admin, "emailChange")
              ? r.new_email : "Hidden (no permission)")
          : "",
        name: r.name, email: masked.email, whatsapp: masked.whatsapp,
        userStatus: r.user_status, createdAt: r.created_at,
        decidedBy: r.decided_by, decidedAt: r.decided_at,
        tempExpiresAt: r.temp_expires_at,
      };
    }),
    warning: "Confirm this person's identity yourself before "
      + "giving a temporary password. Never give it to anyone "
      + "else. The temporary password is shown only once.",
  });
}

function generateTempPassword() {
  const alphabet = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";
  const bytes = crypto.getRandomValues(new Uint8Array(8));
  let out = "";
  for (let i = 0; i < 8; i++) {
    if (i === 4) out += "-";
    out += alphabet[bytes[i] % alphabet.length];
  }
  return out;
}

export function normalizeTemp(value) {
  return String(value ?? "").toUpperCase().replace(/[^A-Z0-9]/g, "");
}

/**
 * A request for an admin-linked member account (above all the
 * Owner's own) may only be decided by the Owner: anyone can create
 * a request naming that email, so a team admin approving it could
 * take over the account (held audit 2026-12-21).
 */
async function assertNotAdminAccount(env, admin, userId) {
  if (admin.role === "owner") return;
  await ensureAdminsTable(env);
  const linked = await first(env,
    "SELECT role FROM admins WHERE linked_user_id = ? AND status = 'active'",
    userId).catch(() => null);
  if (linked) {
    throw new ApiError(403, "owner_only",
      "This account belongs to the admin team. Only the owner can decide its password help request.");
  }
}

/** Approve: generate the one-time temporary password. */
export async function adminPasswordHelpApprove(request, env, id, ctx) {
  const admin = await requirePermission(request, env, "passwordHelp");
  await ensurePasswordHelpTable(env);
  const row = await first(env,
    `SELECT r.*, u.name, u.email, u.whatsapp, u.last_country FROM password_help_requests r
       JOIN users u ON u.id = r.user_id WHERE r.id = ?`, id);
  if (!row) throw new ApiError(404, "not_found", "Request not found.");
  if (row.status !== "pending") {
    throw new ApiError(409, "already_decided",
      "This request was already decided.");
  }
  await assertNotAdminAccount(env, admin, row.user_id);
  const temp = generateTempPassword();
  const expires = addMinutesIso(24 * 60);
  await run(env,
    `UPDATE password_help_requests
        SET status = 'approved', temp_hash = ?,
            temp_expires_at = ?, decided_by = ?, decided_at = ?
      WHERE id = ?`,
    await hashPassword(normalizeTemp(temp)), expires,
    admin.email, nowIso(), id);
  await logSecurityEvent(env, "password_help_approved",
    `Temporary password given for ${row.email} by ${admin.email}`,
    clientIp(request), row.user_id);
  await alertOwnerOfAdminAction(env, admin,
    `gave a temporary password for ${row.name || row.email}`);
  // Lost-Gmail recovery: the new Gmail becomes its own
  // Gmail change request, decided under the separate
  // emailChange right. The code can only be entered inside
  // the account after the new password is set, so the new
  // Gmail alone can never take the account.
  let emailChange = null;
  if (row.new_email) {
    try {
      const member = await getUserById(env, row.user_id);
      const created = await createEmailChangeRequest(env, member, {
        newEmail: row.new_email, source: "recovery",
        request, ctx,
      });
      emailChange = {
        requested: true, created: true,
        message: "A Gmail change request for the new Gmail "
          + "is now waiting in Approvals, Gmail change "
          + "requests. It needs the Gmail change right.",
      };
    } catch (err) {
      emailChange = {
        requested: true, created: false,
        message: "The new Gmail could not be put into a "
          + "Gmail change request: "
          + (err instanceof ApiError ? err.message
            : "please check the new Gmail with the member."),
      };
    }
  }
  const correctedWa = correctWhatsapp(row.whatsapp || "", row.last_country || "");
  const waAllowed = (admin.role === "owner" || hasPermission(admin, "passwordHelpWhatsapp"))
    && (await emailStatus(env)).whatsappButton;
  let emailed = false;
  try { await sendTemporaryPassword(env, row.email, temp); emailed = true; } catch {}
  const messageText = "Assalam-o-Alaikum " + (row.name || "") + ", your BCW Tools Pro temporary password is: "
    + temp + ". Log in with it within 24 hours and set a new password. It works only once. "
    + "آپ کا عارضی پاس ورڈ یہی ہے، 24 گھنٹے کے اندر لاگ ان کر کے نیا پاس ورڈ بنائیں۔";
  return ok({
    emailChange, emailed,
    temporaryPassword: temp,
    whatsapp: waAllowed && correctedWa.valid ? correctedWa.number : "",
    whatsappValid: waAllowed && correctedWa.valid,
    whatsappWarning: !waAllowed ? "WhatsApp send is off or you do not have the Password help WhatsApp right. Ask the owner." : correctedWa.warning,
    messageText: waAllowed ? messageText : "",
    expiresAt: expires,
    name: row.name,
    message: (emailed
      ? "Temporary password also sent automatically to the member's registered email. "
      : "Email could not be sent automatically. ")
      + "You can also send it on WhatsApp with the button below. "
      + "It is shown only once, works once, and expires in 24 hours.",
  });
}

export async function adminPasswordHelpReject(request, env, id) {
  const admin = await requirePermission(request, env, "passwordHelp");
  await ensurePasswordHelpTable(env);
  const row = await first(env,
    `SELECT r.*, u.email FROM password_help_requests r
       JOIN users u ON u.id = r.user_id WHERE r.id = ?`, id);
  if (!row) throw new ApiError(404, "not_found", "Request not found.");
  if (row.status !== "pending") {
    throw new ApiError(409, "already_decided",
      "This request was already decided.");
  }
  await assertNotAdminAccount(env, admin, row.user_id);
  await run(env,
    `UPDATE password_help_requests
        SET status = 'rejected', decided_by = ?, decided_at = ?
      WHERE id = ?`, admin.email, nowIso(), id);
  await logSecurityEvent(env, "password_help_rejected",
    `Password help rejected for ${row.email} by ${admin.email}`,
    clientIp(request), row.user_id);
  return ok({ message: "Request rejected." });
}

/**
 * Called from login when the normal password did not match.
 * Returns a short-lived token for the set-new-password step,
 * or null. The account does NOT open here.
 */
export async function checkTempPassword(env, user, password) {
  await ensurePasswordHelpTable(env);
  const row = await first(env,
    `SELECT * FROM password_help_requests
      WHERE user_id = ? AND status = 'approved'
        AND temp_expires_at > ?
      ORDER BY created_at DESC LIMIT 1`, user.id, nowIso());
  if (!row || !row.temp_hash) return null;
  const given = normalizeTemp(password);
  if (given.length < 8) return null;
  if (!(await verifyPassword(given, row.temp_hash))) return null;
  const token = crypto.randomUUID() + crypto.randomUUID();
  await run(env,
    `UPDATE password_help_requests
        SET temp_token_hash = ?, temp_token_expires_at = ?
      WHERE id = ?`,
    await sha256Hex(token), addMinutesIso(15), row.id);
  return token;
}

/** Set the new password after temporary-password login. */
export async function setPasswordAfterTemp(request, env) {
  const body = await readBody(request);
  const token = cleanString(pick(body, "tempToken", "token"), 200);
  const newPassword = pick(body, "newPassword", "password");
  validatePassword(newPassword, "New password");
  await ensurePasswordHelpTable(env);
  const row = token ? await first(env,
    `SELECT * FROM password_help_requests
      WHERE temp_token_hash = ? AND status = 'approved'
        AND temp_token_expires_at > ?`,
    await sha256Hex(token), nowIso()) : null;
  if (!row) {
    throw new ApiError(401, "temp_expired",
      "This temporary password has expired or was already "
      + "used. Please log in again or ask the Admin team "
      + "for help again. یہ عارضی پاس ورڈ ختم ہو چکا ہے یا "
      + "استعمال ہو چکا ہے۔");
  }
  const user = await getUserById(env, row.user_id);
  if (!user || user.status === "blocked") {
    throw new ApiError(403, "blocked",
      "This account is blocked. Please contact the admin.");
  }
  await run(env,
    "UPDATE users SET password_hash = ?, updated_at = ? WHERE id = ?",
    await hashPassword(String(newPassword).trim()), nowIso(), user.id);
  await run(env,
    `UPDATE password_help_requests
        SET status = 'used', used_at = ?, temp_hash = NULL,
            temp_token_hash = NULL
      WHERE id = ?`, nowIso(), row.id);
  // Every old session is revoked; this device gets a fresh one.
  await deleteUserSessions(env, user.id);
  await logSecurityEvent(env, "password_help_used",
    `New password set after temporary password for ${user.email}`,
    clientIp(request), user.id);
  const fresh = await getUserById(env, user.id);
  const session = await createSession(env, user.id, "user", request);
  const emailChange = await emailChangeStateForUser(env, user.id);
  return ok({
    token: session,
    emailChange,
    user: { ...publicUser(fresh), emailChange },
    status: fresh.status,
    message: "Your new password is set. Welcome to BCW Tools Pro.",
  });
}
