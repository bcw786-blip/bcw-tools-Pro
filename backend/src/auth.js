// User auth: register -> email code -> waiting for approval ->
// approved. With the Manual account approval feature control Off,
// the Gmail-verified account is approved immediately instead;
// accounts already waiting stay waiting (no bulk approval).
// Also login, forgot/reset password, /api/me (waiting-state poll) and visits.
import {
  ApiError, ok, readBody, normalizeEmail, isValidEmail, normalizeWhatsapp, correctWhatsapp,
  isValidWhatsapp, cleanString, pick, deviceFields, nowIso, addMinutesIso,
  pakistanDate, hashPassword, verifyPassword, validatePassword, randomCode,
  hashCode, timingSafeEqual, clientIp, bearerToken, buildSearchText, locationFields, gpsFields,
} from "./util.js";
import {
  all, first, run, publicUser, getUserById, createSession, getSession,
  deleteSession, deleteUserSessions, rateLimit, logSecurityEvent,
  userSearchFields, refreshSearchText, getJsonSetting, getSetting, getBoolSetting,
  ensureUsersGenderColumn, normalizeGender, ADMIN_USER_ID,
  manualAccountApprovalOn,
} from "./db.js";
// Brevo mail is ONLY for verification codes and password-reset codes
// (plus the admin test email). No email is sent to the owner for new
// registrations: the owner declined approval-notification email
// (2026-12-17), so sendOwnerApprovalAlert is deliberately not called.
import { sendVerificationCode, sendPasswordResetCode } from "./email.js";
import { touchUserPresence, presenceOut } from "./presence.js";
import { fcmConfigured } from "./push.js";
import { checkTempPassword } from "./passwordhelp.js";
import { emailChangeStateForUser } from "./accounts.js";
import {
  assertExtraControlOpen, getExtraControls, publicExtraControls,
} from "./extracontrols.js";

export const GMAIL_ONLY_MESSAGE =
  "Please use a Gmail address ending in @gmail.com. " +
  "براہ کرم @gmail.com پر ختم ہونے والا Gmail ایڈریس استعمال کریں۔";
export const GENDER_REQUIRED_MESSAGE =
  "Please select your gender: Male, Female or Other. " +
  "براہ کرم اپنی جنس منتخب کریں: Male، Female یا Other۔";

export const CODE_TTL_MINUTES = 15;
export const RESEND_COOLDOWN_SECONDS = 60;
export const MAX_CODE_ATTEMPTS = 5;
export const MAX_ACCOUNTS_PER_DEVICE = 2;

// ---------- Session guards (shared with index.js / admin.js) ----------

export async function requireUser(request, env) {
  const session = await getSession(env, bearerToken(request));
  if (!session || session.role !== "user") {
    throw new ApiError(401, "not_logged_in", "Please log in again. براہ کرم دوبارہ لاگ ان کریں۔");
  }
  const user = await getUserById(env, session.user_id);
  if (!user) throw new ApiError(401, "not_logged_in", "Please log in again. براہ کرم دوبارہ لاگ ان کریں۔");
  // Central presence touch: every authenticated member request
  // refreshes last-seen (throttled inside, best-effort).
  await touchUserPresence(env, user);
  return { session, user };
}

export async function requireApprovedUser(request, env) {
  const { session, user } = await requireUser(request, env);
  // Temporary suspension from a report expires by itself.
  if (user.status === "blocked" && user.suspended_until
      && user.suspended_until <= new Date().toISOString()) {
    const restore = ["approved", "waiting", "unverified"]
      .includes(user.status_before_block)
      ? user.status_before_block : "approved";
    await run(env,
      `UPDATE users SET status = ?, status_before_block = NULL,
         blocked_at = NULL, suspended_until = NULL,
         updated_at = ? WHERE id = ?`,
      restore, new Date().toISOString(), user.id).catch(() => {});
    user.status = restore;
    user.suspended_until = null;
  }
  if (user.status === "blocked") {
    throw new ApiError(403, "blocked", "This account is blocked. یہ اکاؤنٹ بلاک ہے۔", { status: user.status });
  }
  if (user.status !== "approved") {
    throw new ApiError(403, "not_approved",
      "Your account is waiting for admin approval. "
      + "آپ کا اکاؤنٹ ایڈمن کی منظوری کا انتظار کر رہا ہے۔", { status: user.status });
  }
  return { session, user };
}

async function publicSettings(env) {
  const controls = await getExtraControls(env);
  return {
    announcement: controls.announcementVisible
      ? (await getSetting(env, "announcement", "")) || "" : "",
    extraControls: publicExtraControls(controls),
    toolVisibility: await getJsonSetting(env, "tool_visibility", {}),
    // Owner toggle (Admin settings), default false. This only tells the
    // client whether VPN use is allowed; the server does not detect VPNs.
    allowVpn: await getBoolSetting(env, "allow_vpn", false),
    // Push: only whether FCM is set up on the server (never secret
    // values). The client may stop periodic checks only when this
    // is true AND this device's token is registered -- see
    // POST /api/push/status (notifications.js).
    pushConfigured: fcmConfigured(env),
  };
}

function devCodeField(env, code) {
  // Local development only. Never set DEV_RETURN_CODES in production:
  // it returns the email code in the API response.
  return env.DEV_RETURN_CODES === "true" ? { devCode: code } : {};
}

// ---------- Email codes ----------

async function issueCode(env, table, user, sendFn) {
  const code = randomCode();
  const now = nowIso();
  // Only one live code per user per table.
  await run(env, `UPDATE ${table} SET consumed_at = ? WHERE user_id = ? AND consumed_at IS NULL`,
    now, user.id);
  await run(
    env,
    `INSERT INTO ${table} (id, user_id, code_hash, attempts, created_at, sent_at, expires_at)
     VALUES (?, ?, ?, 0, ?, ?, ?)`,
    crypto.randomUUID(), user.id, await hashCode(env, `${table}:${user.id}`, code),
    now, now, addMinutesIso(CODE_TTL_MINUTES),
  );
  let emailSent = true;
  let emailError = null;
  try {
    await sendFn(env, user.email, code);
  } catch (err) {
    emailSent = false;
    emailError = err instanceof ApiError ? err.message : "Email could not be sent.";
  }
  return { code, emailSent, emailError };
}

async function checkCooldown(env, table, userId) {
  const last = await first(
    env, `SELECT sent_at FROM ${table} WHERE user_id = ? ORDER BY sent_at DESC LIMIT 1`, userId);
  if (!last) return;
  const wait = RESEND_COOLDOWN_SECONDS - Math.floor((Date.now() - Date.parse(last.sent_at)) / 1000);
  if (wait > 0) {
    throw new ApiError(429, "resend_cooldown",
      `Please wait ${wait} seconds before asking for a new code. `
        + "نیا کوڈ مانگنے سے پہلے تھوڑا انتظار کریں۔",
      { retryAfterSeconds: wait });
  }
}

/** Verify a code row; increments attempts on a wrong code. Returns the row. */
async function verifyCode(env, table, user, code) {
  const clean = String(code ?? "").replace(/\D/g, "");
  if (clean.length !== 6) {
    throw new ApiError(400, "code_required",
      "Enter the 6-digit code from your email. "
      + "اپنے ای میل سے آیا ہوا 6 ہندسوں کا کوڈ لکھیں۔");
  }
  const row = await first(
    env,
    `SELECT * FROM ${table} WHERE user_id = ? AND consumed_at IS NULL
     ORDER BY created_at DESC LIMIT 1`,
    user.id,
  );
  if (!row) {
    throw new ApiError(400, "code_not_found",
      "No active code. Tap “Send a new code” to get one. "
      + "کوئی کوڈ موجود نہیں۔ نیا کوڈ لینے کے لیے Send a new code پر ٹیپ کریں۔");
  }
  if (row.expires_at <= nowIso()) {
    throw new ApiError(400, "code_expired",
      "This code has expired. Tap “Send a new code” to get a "
      + "new one. یہ کوڈ ختم ہو گیا ہے۔ نیا کوڈ لینے کے لیے "
      + "Send a new code پر ٹیپ کریں۔");
  }
  if (row.attempts >= MAX_CODE_ATTEMPTS) {
    throw new ApiError(429, "too_many_attempts",
      "Too many wrong codes. Tap “Send a new code” to get a "
      + "new one. بہت زیادہ غلط کوڈ لکھے گئے۔ نیا کوڈ لینے کے "
      + "لیے Send a new code پر ٹیپ کریں۔");
  }
  const expected = await hashCode(env, `${table}:${user.id}`, clean);
  if (!timingSafeEqual(expected, row.code_hash)) {
    const attempts = row.attempts + 1;
    await run(env, `UPDATE ${table} SET attempts = ? WHERE id = ?`, attempts, row.id);
    const left = Math.max(0, MAX_CODE_ATTEMPTS - attempts);
    throw new ApiError(400, "code_wrong",
      left > 0
        ? `Wrong code. ${left} ${left === 1 ? "try" : "tries"} `
          + "left. کوڈ غلط ہے۔ ای میل والا کوڈ دوبارہ دیکھ کر لکھیں۔"
        : "Wrong code. Tap “Send a new code” to get a new one. "
          + "کوڈ غلط ہے۔ نیا کوڈ لینے کے لیے Send a new code پر "
          + "ٹیپ کریں۔",
      { attemptsLeft: left });
  }
  await run(env, `UPDATE ${table} SET consumed_at = ? WHERE id = ?`, nowIso(), row.id);
  return row;
}

async function findUserByEmail(env, email) {
  return first(env, "SELECT * FROM users WHERE email = ?", email);
}

// ---------- Endpoints ----------

export async function register(request, env) {
  await assertExtraControlOpen(env, "registrationsOpen");
  const ip = clientIp(request);
  await rateLimit(env, `register:${ip}`, 5, 3600);
  const body = await readBody(request);
  const name = cleanString(pick(body, "name", "fullName", "full_name"), 120);
  const email = normalizeEmail(pick(body, "email"));
  const locEarly = locationFields(request);
  const correctedWa = correctWhatsapp(pick(body, "whatsapp", "whatsApp", "phone"), locEarly.country);
  const whatsapp = correctedWa.valid ? correctedWa.number : normalizeWhatsapp(pick(body, "whatsapp", "whatsApp", "phone"));
  const gender = normalizeGender(pick(body, "gender"));
  const password = pick(body, "password");
  const device = deviceFields(body);

  if (name.length < 2) throw new ApiError(400, "name_required",
    "Enter your full name. اپنا مکمل نام لکھیں۔");
  if (!isValidEmail(email)) throw new ApiError(400, "email_invalid",
    "Enter a valid email address. درست ای میل ایڈریس لکھیں۔");
  // Registration is Gmail-only (owner rule, 2026-12-17). Existing
  // accounts and login are unaffected; this check is register-only.
  if (!email.endsWith("@gmail.com")) {
    throw new ApiError(400, "gmail_only", GMAIL_ONLY_MESSAGE);
  }
  if (!gender) {
    throw new ApiError(400, "gender_required", GENDER_REQUIRED_MESSAGE);
  }
  if (!correctedWa.valid || !isValidWhatsapp(whatsapp)) {
    throw new ApiError(400, "whatsapp_invalid",
      "Enter a valid WhatsApp number with country code. "
      + "ملک کے کوڈ کے ساتھ درست WhatsApp نمبر لکھیں۔");
  }
  validatePassword(password);

  const emailTaken = await findUserByEmail(env, email);
  if (emailTaken) {
    throw new ApiError(409, "email_taken",
      emailTaken.status === "unverified"
        ? "This email is already registered but not verified. "
          + "Use “Send a new code” on the verification page, or "
          + "log in. یہ ای میل پہلے سے رجسٹرڈ ہے مگر تصدیق نہیں "
          + "ہوئی۔ نیا کوڈ مانگیں یا لاگ ان کریں۔"
        : "This email is already registered. Please log in. "
          + "یہ ای میل پہلے سے رجسٹرڈ ہے۔ براہ کرم لاگ ان کریں۔",
      { status: emailTaken.status });
  }
  const whatsappTaken = await first(env, "SELECT id, status FROM users WHERE whatsapp = ?", whatsapp);
  if (whatsappTaken) {
    throw new ApiError(409, "whatsapp_taken",
      "This WhatsApp number is already registered. Please log "
      + "in. یہ WhatsApp نمبر پہلے سے رجسٹرڈ ہے۔ براہ کرم لاگ "
      + "ان کریں۔",
      { status: whatsappTaken.status });
  }

  // At most 2 accounts per device (when the client sends a device id).
  if (device.deviceId) {
    const rows = await all(env, "SELECT COUNT(*) AS n FROM users WHERE device_id = ?", device.deviceId);
    if (rows[0] && rows[0].n >= MAX_ACCOUNTS_PER_DEVICE) {
      await logSecurityEvent(env, "device_limit", device.deviceId, ip);
      throw new ApiError(403, "device_limit",
        "The maximum of 2 accounts on this device has been "
        + "reached. Please log in with an existing account. "
        + "اس فون پر زیادہ سے زیادہ 2 اکاؤنٹس بن سکتے ہیں۔ "
        + "موجودہ اکاؤنٹ سے لاگ ان کریں۔");
    }
  }

  // The INSERT below names users.gender; add the column first on
  // live databases created before it existed.
  await ensureUsersGenderColumn(env);
  const now = nowIso();
  const loc = locationFields(request);
  const gps = gpsFields(body);
  const user = {
    id: crypto.randomUUID(),
    name, email, whatsapp, gender,
    status: "unverified",
    device_id: device.deviceId || null,
    device_name: device.deviceName, device_company: device.deviceCompany,
    os: device.os, os_version: device.osVersion,
    app_version: device.appVersion, language: device.language,
    // So the first search_text already carries city/country (the
    // INSERT below stores the same values); without this a waiting
    // user was unfindable by country until their first login.
    last_city: loc.city, last_region: loc.region,
    last_country: loc.country, user_city: gps.userCity,
  };
  await run(
    env,
    `INSERT INTO users (id, name, email, whatsapp, gender, password_hash, status,
       device_id, device_name, device_company, os, os_version, app_version,
       language, device_info, search_text, created_at, updated_at,
       last_city, last_region, last_country, location_timezone, location_updated_at,
       user_city, gps_city, gps_lat, gps_lng)
     VALUES (?, ?, ?, ?, ?, ?, 'unverified', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
    user.id, name, email, whatsapp, gender, await hashPassword(String(password).trim()),
    user.device_id, device.deviceName, device.deviceCompany, device.os,
    device.osVersion, device.appVersion, device.language, device.infoJson,
    buildSearchText(userSearchFields(user)), now, now,
    loc.city, loc.region, loc.country, loc.timezone, now,
    gps.userCity, gps.gpsCity, gps.gpsLat, gps.gpsLng,
  );

  const { code, emailSent, emailError } = await issueCode(
    env, "email_verifications", user, sendVerificationCode);
  // A session now lets the app poll /api/me through verify + waiting states.
  const token = await createSession(env, user.id, "user", request);
  const fresh = await getUserById(env, user.id);
  await touchUserPresence(env, fresh);
  return ok({
    token,
    user: publicUser(fresh),
    status: fresh.status,
    emailSent,
    ...(emailError ? { emailError } : {}),
    message: emailSent
      ? "We sent a 6-digit code to your email. Enter it to "
        + "verify your account. ہم نے آپ کے ای میل پر 6 ہندسوں "
        + "کا کوڈ بھیجا ہے۔ اکاؤنٹ کی تصدیق کے لیے وہ کوڈ لکھیں۔"
      : "Account created, but the verification email could not "
        + "be sent. Tap “Send a new code” to try again. اکاؤنٹ "
        + "بن گیا مگر تصدیقی ای میل نہیں بھیجی جا سکی۔ دوبارہ "
        + "کوشش کے لیے Send a new code پر ٹیپ کریں۔",
    ...devCodeField(env, code),
  }, 201);
}

export async function verify(request, env, ctx) {
  await rateLimit(env, `verify:${clientIp(request)}`, 30, 900);
  const body = await readBody(request);
  const email = normalizeEmail(pick(body, "email"));
  let user = null;
  const token = bearerToken(request);
  if (token) {
    const session = await getSession(env, token);
    if (session && session.role === "user") user = await getUserById(env, session.user_id);
  }
  if (!user && email) user = await findUserByEmail(env, email);
  if (!user) throw new ApiError(404, "user_not_found", "Account not found. Please register first. "
      + "اکاؤنٹ نہیں ملا۔ پہلے رجسٹر کریں۔");
  if (user.status === "blocked") {
    throw new ApiError(403, "blocked", "This account is blocked. یہ اکاؤنٹ بلاک ہے۔", { status: "blocked" });
  }
  if (user.email_verified_at && user.status !== "unverified") {
    // Already verified: the status stands exactly as it is.
    // In particular an account already waiting stays waiting
    // even when Manual account approval was later turned Off;
    // turning it Off never bulk-approves the waiting list.
    return ok({ user: publicUser(user), status: user.status,
      manualAccountApproval: await manualAccountApprovalOn(env),
      message: "Your email is already verified. "
        + "آپ کے ای میل کی تصدیق پہلے سے ہو چکی ہے۔" });
  }
  await verifyCode(env, "email_verifications", user, pick(body, "code"));
  const now = nowIso();
  const manual = await manualAccountApprovalOn(env);
  // Only a newly Gmail-verified (unverified) account moves:
  // waiting while Manual account approval is On, approved at
  // once while it is Off. An account already waiting or
  // approved keeps that status, so re-verifying can neither
  // demote an approved member nor sneak a waiting account
  // past the waiting list. Blocked accounts never reach here
  // (403 above), and registration's duplicate email/WhatsApp
  // and device checks already ran before the code was issued:
  // auto-approval bypasses none of them, and it touches no
  // profile, community or Gmail-change request.
  const nextStatus = user.status === "unverified"
    ? (manual ? "waiting" : "approved")
    : user.status;
  await run(env,
    `UPDATE users SET status = ?, email_verified_at = ?,
       approved_at = CASE WHEN ? = 'approved'
         THEN COALESCE(approved_at, ?) ELSE approved_at END,
       updated_at = ? WHERE id = ?`,
    nextStatus, now, nextStatus, now, now, user.id);
  const fresh = await getUserById(env, user.id);
  await run(env, "UPDATE users SET search_text = ? WHERE id = ?",
    buildSearchText(userSearchFields(fresh)), user.id);
  if (nextStatus === "approved" && user.status === "unverified") {
    await logSecurityEvent(env, "user_auto_approved",
      `${fresh.email} approved automatically after Gmail `
        + "verification (manual account approval off)",
      clientIp(request), user.id).catch(() => {});
  }
  // No owner notification email here (owner declined it, 2026-12-17):
  // new waiting users are seen in BCW Admin, not by Brevo mail.
  // Push alert only for a newly waiting account, and only to
  // the Owner and admins holding the Approve users right
  // (push.js routes by that right; no-op until FCM is set up).
  // An auto-approved account sends no waiting alert to anyone.
  if (nextStatus === "waiting" && user.status === "unverified") {
    try {
      const push = await import("./push.js");
      await push.schedulePush(ctx, push.notifyAdminApproval(env, {
        permissionKey: "approveUsers",
        title: "New member waiting for approval",
        message: `${fresh.name} is waiting for approval.`,
        target: "waiting-users",
      }));
    } catch { /* push must never break verification */ }
  }
  const sessionToken = token || (await createSession(env, user.id, "user", request));
  return ok({
    token: sessionToken,
    user: publicUser(fresh),
    status: fresh.status,
    manualAccountApproval: manual,
    message: fresh.status === "approved"
      ? "Email verified. Your account is approved. "
        + "ای میل کی تصدیق ہو گئی۔ آپ کا اکاؤنٹ منظور ہو گیا ہے۔"
      : "Email verified. Your account is waiting for admin "
        + "approval. ای میل کی تصدیق ہو گئی۔ اکاؤنٹ ایڈمن کی "
        + "منظوری کا انتظار کر رہا ہے۔",
  });
}

export async function resend(request, env) {
  await rateLimit(env, `resend:${clientIp(request)}`, 10, 3600);
  const body = await readBody(request);
  const email = normalizeEmail(pick(body, "email"));
  let user = null;
  const token = bearerToken(request);
  if (token) {
    const session = await getSession(env, token);
    if (session && session.role === "user") user = await getUserById(env, session.user_id);
  }
  if (!user && email) user = await findUserByEmail(env, email);
  if (!user) throw new ApiError(404, "user_not_found", "Account not found. Please register first. "
      + "اکاؤنٹ نہیں ملا۔ پہلے رجسٹر کریں۔");
  if (user.email_verified_at && user.status !== "unverified") {
    return ok({ status: user.status, message: "Your email is already verified. "
        + "آپ کے ای میل کی تصدیق پہلے سے ہو چکی ہے۔" });
  }
  await checkCooldown(env, "email_verifications", user.id);
  const { code, emailSent, emailError } = await issueCode(
    env, "email_verifications", user, sendVerificationCode);
  if (!emailSent) {
    throw new ApiError(502, "email_send_failed",
      emailError || "The code email could not be sent. Please try again in a few minutes.");
  }
  return ok({
    status: user.status,
    emailSent: true,
    message: "A new 6-digit code was sent to your email. "
      + "نیا 6 ہندسوں کا کوڈ آپ کے ای میل پر بھیجا گیا ہے۔",
    ...devCodeField(env, code),
  });
}

export async function login(request, env) {
  const body = await readBody(request);
  const identifier = cleanString(
    pick(body, "identifier", "login", "email", "whatsapp", "phone"), 254);
  const password = pick(body, "password");
  await rateLimit(env, `login:${clientIp(request)}:${identifier.toLowerCase()}`, 20, 900);
  if (!identifier || !password) {
    throw new ApiError(400, "login_required",
      "Enter your email or WhatsApp number and your password. "
      + "اپنا ای میل یا WhatsApp نمبر اور پاس ورڈ لکھیں۔");
  }
  let user = null;
  if (identifier.includes("@")) {
    user = await findUserByEmail(env, normalizeEmail(identifier));
  } else {
    // WhatsApp login must accept the same number written the
    // ways people actually write it on another phone:
    // +923001234567, 923001234567, 00923001234567 and the
    // local 03001234567 form. Registration stores the + form
    // (the field is prefilled with the country code), so a
    // local-form login previously found no account and said
    // "password is wrong" (owner report 2026-12-21).
    const digits = identifier.replace(/\D/g, "");
    const forms = new Set([normalizeWhatsapp(identifier),
      "+" + digits.replace(/^00/, ""), digits]);
    if (digits.startsWith("0")) forms.add("+92" + digits.slice(1));
    for (const form of forms) {
      if (!form) continue;
      user = await first(env,
        "SELECT * FROM users WHERE whatsapp = ?", form);
      if (user) break;
    }
  }
  // Passwords are stored trimmed; also accept a login typed
  // with a stray leading/trailing space from another phone's
  // keyboard, which previously failed as "password is wrong"
  // while the first phone stayed logged in by its session.
  const passwordOk = user && (await verifyPassword(password,
      user.password_hash)
    || await verifyPassword(String(password).trim(),
      user.password_hash));
  // Temporary password from the Admin team: the account does
  // not open; the member must set a new password first.
  if (user && !passwordOk && user.status !== "blocked"
      && user.status !== "unverified") {
    const tempToken = await checkTempPassword(env, user, password)
      .catch(() => null);
    if (tempToken) {
      return ok({
        mustSetNewPassword: true,
        tempToken,
        message: "Temporary password accepted. Type your new "
          + "password twice. Your account will open after the "
          + "new password is set. عارضی پاس ورڈ قبول ہو گیا۔ "
          + "اپنا نیا پاس ورڈ دو بار لکھیں۔",
      });
    }
  }
  // Same message whether the account or the password is wrong.
  if (!user || !passwordOk) {
    await logSecurityEvent(env, "login_failed", identifier, clientIp(request), user?.id || null);
    throw new ApiError(401, "login_failed",
      "Email/WhatsApp number or password is wrong. "
      + "ای میل یا WhatsApp نمبر یا پاس ورڈ غلط ہے۔");
  }
  if (user.status === "blocked") {
    throw new ApiError(403, "blocked",
      "This account is blocked. Please contact the admin. "
      + "یہ اکاؤنٹ بلاک ہے۔ براہ کرم ایڈمن سے رابطہ کریں۔",
      { status: "blocked" });
  }
  if (user.status === "unverified") {
    throw new ApiError(403, "email_not_verified",
      "Your email is not verified yet. Enter the code sent to "
      + "your email, or ask for a new code. آپ کے ای میل کی "
      + "تصدیق ابھی نہیں ہوئی۔ ای میل پر آیا ہوا کوڈ لکھیں یا "
      + "نیا کوڈ مانگیں۔",
      { status: "unverified", email: user.email });
  }

  // Refresh device details so the admin sees the current device.
  const device = deviceFields(body);
  const loc = locationFields(request);
  const gps = gpsFields(body);
  const now = nowIso();
  await run(
    env,
    `UPDATE users SET last_login_at = ?, updated_at = ?,
       last_city = COALESCE(NULLIF(?, ''), last_city),
       last_region = COALESCE(NULLIF(?, ''), last_region),
       last_country = COALESCE(NULLIF(?, ''), last_country),
       location_timezone = COALESCE(NULLIF(?, ''), location_timezone),
       location_updated_at = ?,
       device_id = COALESCE(NULLIF(?, ''), device_id),
       device_name = COALESCE(NULLIF(?, ''), device_name),
       device_company = COALESCE(NULLIF(?, ''), device_company),
       os = COALESCE(NULLIF(?, ''), os),
       os_version = COALESCE(NULLIF(?, ''), os_version),
       app_version = COALESCE(NULLIF(?, ''), app_version),
       language = COALESCE(NULLIF(?, ''), language),
       gps_city = COALESCE(NULLIF(?, ''), gps_city),
       gps_lat = COALESCE(?, gps_lat), gps_lng = COALESCE(?, gps_lng)
     WHERE id = ?`,
    now, now, loc.city, loc.region, loc.country, loc.timezone, now,
    device.deviceId, device.deviceName, device.deviceCompany,
    device.os, device.osVersion, device.appVersion, device.language,
    gps.gpsCity, gps.gpsLat, gps.gpsLng, user.id,
  );
  const fresh = await getUserById(env, user.id);
  await touchUserPresence(env, fresh);
  await run(env, "UPDATE users SET search_text = ? WHERE id = ?",
    buildSearchText(userSearchFields(fresh)), user.id);
  const token = await createSession(env, user.id, "user", request);
  const emailChange = await emailChangeStateForUser(env, user.id);
  return ok({
    token,
    emailChange,
    user: { ...publicUser(fresh), emailChange },
    status: fresh.status, // "waiting" -> waiting screen + poll /api/me; "approved" -> enter app
    ...(await publicSettings(env)),
    message: fresh.status === "approved"
      ? "Welcome to BCW Tools Pro."
      : "Your account is waiting for admin approval. "
        + "آپ کا اکاؤنٹ ایڈمن کی منظوری کا انتظار کر رہا ہے۔",
  });
}

export async function forgot(request, env) {
  await rateLimit(env, `forgot:${clientIp(request)}`, 10, 3600);
  const body = await readBody(request);
  const email = normalizeEmail(pick(body, "email", "identifier"));
  const generic = ok({
    message: "If an account exists for this email, a 6-digit "
      + "reset code has been sent to it. اگر اس ای میل کا اکاؤنٹ "
      + "موجود ہے تو نیا پاس ورڈ بنانے کا کوڈ بھیج دیا گیا ہے۔",
  });
  if (!isValidEmail(email)) return generic;
  const user = await findUserByEmail(env, email);
  if (!user || user.status === "blocked") return generic;
  try {
    await checkCooldown(env, "password_resets", user.id);
  } catch {
    return generic; // do not reveal account existence through cooldown errors
  }
  const { code } = await issueCode(env, "password_resets", user, sendPasswordResetCode);
  if (env.DEV_RETURN_CODES === "true") {
    return ok({
      message: "If an account exists for this email, a 6-digit "
        + "reset code has been sent to it. اگر اس ای میل کا اکاؤنٹ "
        + "موجود ہے تو نیا پاس ورڈ بنانے کا کوڈ بھیج دیا گیا ہے۔",
      devCode: code,
    });
  }
  return generic;
}

export async function reset(request, env) {
  await rateLimit(env, `reset:${clientIp(request)}`, 20, 900);
  const body = await readBody(request);
  const email = normalizeEmail(pick(body, "email", "identifier"));
  const newPassword = pick(body, "newPassword", "new_password", "password");
  validatePassword(newPassword, "New password");
  const user = email ? await findUserByEmail(env, email) : null;
  if (!user) throw new ApiError(400, "code_wrong",
    "Wrong or expired code. Ask for a new code. "
    + "کوڈ غلط ہے یا ختم ہو گیا ہے۔ نیا کوڈ مانگیں۔");
  if (user.status === "blocked") {
    throw new ApiError(403, "blocked", "This account is blocked. یہ اکاؤنٹ بلاک ہے۔", { status: "blocked" });
  }
  await verifyCode(env, "password_resets", user, pick(body, "code"));
  await run(env, "UPDATE users SET password_hash = ?, updated_at = ? WHERE id = ?",
    await hashPassword(String(newPassword).trim()), nowIso(), user.id);
  await deleteUserSessions(env, user.id); // old logins no longer work
  await logSecurityEvent(env, "password_reset", user.email, clientIp(request), user.id);
  return ok({ status: user.status,
    message: "Password changed. Please log in with your new "
      + "password. پاس ورڈ بدل گیا ہے۔ نئے پاس ورڈ سے لاگ ان کریں۔" });
}

export async function me(request, env) {
  const { user } = await requireUser(request, env);
  const { adminTaggedRole } = await import("./db.js");
  // App-open safety check: also carries push status so the client
  // knows whether periodic checks may stop (configured + a token
  // registered; this-device exactness is POST /api/push/status).
  let push = null;
  try {
    push = await (await import("./push.js"))
      .pushStatus(env, "user", user.id, "public");
  } catch { /* status stays null; client keeps periodic checks */ }
  const adminRole = await adminTaggedRole(env, user.id);
  const linkedAdminRole = await (await import("./db.js"))
    .linkedAdminRoleForUser(env, user.id);
  let isTester = false;
  try {
    const ids = await getJsonSetting(env, "update_testers", []);
    isTester = Array.isArray(ids)
      && ids.map(String).includes(String(user.id));
  } catch { isTester = false; }
  const settings = await publicSettings(env);
  // Tester on an old public version: that app's update check
  // cannot identify them, so no test update appears inside it.
  // Tell only that member, on Home, to ask the owner/Admin team
  // for the first test update. Download links are NEVER emailed
  // (Brevo refusal 2026-12-23). Ordinary members never see this.
  try {
    const info = await getJsonSetting(env, "apk_info_public", null);
    const client = String(request.headers.get("x-bcw-client") || "");
    const m = client.match(/^public\/(\d+)\.(\d+)\.(\d+)$/);
    const t = String(info?.versionName || "")
      .match(/^(\d+)\.(\d+)\.(\d+)$/);
    if (info?.stage === "testers" && m && t) {
      const cur = m.slice(1).map(Number);
      const next = t.slice(1).map(Number);
      const older = cur[0] !== next[0] ? cur[0] < next[0]
        : cur[1] !== next[1] ? cur[1] < next[1]
        : cur[2] < next[2];
      if (older && (isTester || adminRole)) {
        const notice = "BCW test update " + info.versionName
          + " is ready for you. Your installed app is an older "
          + "version, so this first test update cannot appear "
          + "inside it. Please ask the owner or Admin team for "
          + "this first test update. After that, test updates "
          + "will arrive inside the app by themselves. "
          + "آپ کے لیے BCW ٹیسٹ اپڈیٹ "
          + info.versionName + " تیار ہے۔ آپ کی موجودہ ایپ پرانا "
          + "ورژن ہے، اس لیے یہ پہلی ٹیسٹ اپڈیٹ ایپ کے اندر نہیں "
          + "آ سکتی۔ یہ پہلی ٹیسٹ اپڈیٹ مالک یا Admin ٹیم سے "
          + "مانگیں۔ اس کے بعد ٹیسٹ اپڈیٹس ایپ کے اندر خود "
          + "آئیں گی۔";
        // Separate field, never mixed into the owner's
        // announcement (owner 2026-12-29 evening: a tester
        // notice inside Announcement read as a default
        // announcement he could not clear).
        settings.testerUpdateNotice = notice;
      }
    }
  } catch { /* notice is best-effort; /api/me must still answer */ }
  const emailChange = await emailChangeStateForUser(env, user.id);
  return ok({
    emailChange,
    user: { ...publicUser(user), emailChange,
      adminTag: Boolean(adminRole), adminRole,
      linkedAdmin: Boolean(linkedAdminRole),
      adminTagLabel: adminRole === "owner" ? "Owner"
        : adminRole === "admin" ? "Admin" : "",
      updateTester: isTester,
      testerFeatureAccess: isTester
        ? await (await import("./db.js"))
            .getFeatureTesterAccess(env) : {} },
    presence: presenceOut(user, "self"),
    push,
    status: user.status, // waiting screen polls this until "approved"
    ...settings,
  });
}

/**
 * One-time gender gate for existing users (registered before gender
 * was required): the first set applies immediately, it is not a
 * change. Changing an already-set gender goes into the bundled
 * profile approval request instead (profile.js), like My profile.
 */
export async function updateGender(request, env) {
  const { user } = await requireUser(request, env);
  if (user.status === "blocked") {
    throw new ApiError(403, "blocked", "This account is blocked. یہ اکاؤنٹ بلاک ہے۔", { status: "blocked" });
  }
  await rateLimit(env, `gender:${user.id}`, 30, 3600);
  const body = await readBody(request);
  const gender = normalizeGender(pick(body, "gender"));
  if (!gender) {
    throw new ApiError(400, "gender_required", GENDER_REQUIRED_MESSAGE);
  }
  await ensureUsersGenderColumn(env);
  const current = normalizeGender(user.gender);
  if (current && current !== gender) {
    if (user.status !== "approved") {
      throw new ApiError(403, "not_approved",
        "Your account is waiting for admin approval. "
      + "آپ کا اکاؤنٹ ایڈمن کی منظوری کا انتظار کر رہا ہے۔",
        { status: user.status });
    }
    const { submitProfileChanges } = await import("./profile.js");
    const { request: pendingRequest } =
      await submitProfileChanges(env, user, { gender });
    return ok({
      user: publicUser(user),
      status: user.status,
      pendingRequest,
      message: "Gender change sent for profile approval. It will "
        + "change only after the admin approves it.",
    });
  }
  await run(env, "UPDATE users SET gender = ?, updated_at = ? WHERE id = ?",
    gender, nowIso(), user.id);
  const fresh = await getUserById(env, user.id);
  await run(env, "UPDATE users SET search_text = ? WHERE id = ?",
    buildSearchText(userSearchFields(fresh)), user.id);
  return ok({
    user: publicUser(fresh),
    status: fresh.status,
    message: "Gender saved. جنس محفوظ ہو گئی۔",
  });
}

export async function updateCity(request, env) {
  const { user } = await requireUser(request, env);
  const body = await readBody(request);
  const gps = gpsFields(body);
  // GPS city only. The profile city the member wrote (user_city)
  // changes only through My profile + admin approval, never here.
  await run(env,
    `UPDATE users SET gps_city = COALESCE(NULLIF(?, ''), gps_city),
       gps_lat = COALESCE(?, gps_lat), gps_lng = COALESCE(?, gps_lng),
       updated_at = ? WHERE id = ?`,
    gps.gpsCity, gps.gpsLat, gps.gpsLng, nowIso(), user.id);
  const fresh = await getUserById(env, user.id);
  return ok({ user: publicUser(fresh), message: "City saved." });
}

export async function logout(request, env) {
  // Optional { pushToken }: stop notifications to this phone for
  // this account at logout, so a shared phone goes quiet at once.
  try {
    const body = await readBody(request, 16384).catch(() => ({}));
    const token = pick(body, "pushToken", "token", "fcmToken");
    const session = await getSession(env, bearerToken(request));
    if (token && session && session.role === "user") {
      await (await import("./push.js")).unregisterPushToken(
        env, "user", session.user_id, "public", token);
    }
  } catch { /* logout must always succeed */ }
  await deleteSession(env, bearerToken(request));
  return ok({ message: "Logged out." });
}

// ---------- Visits ----------

export async function recordVisit(request, env) {
  await rateLimit(env, `visit:${clientIp(request)}`, 120, 3600);
  const body = await readBody(request).catch(() => ({}));
  // Admin visits are excluded from audience counts.
  const token = bearerToken(request);
  if (token) {
    const session = await getSession(env, token);
    if (session && (session.role === "admin" || session.user_id === ADMIN_USER_ID)) {
      return ok({ recorded: false, reason: "admin" });
    }
    if (session && session.role === "user") {
      const user = await getUserById(env, session.user_id);
      if (user && env.ADMIN_EMAIL && user.email === normalizeEmail(env.ADMIN_EMAIL)) {
        return ok({ recorded: false, reason: "admin" });
      }
    }
  }
  const device = deviceFields(body);
  let userId = null;
  if (token) {
    const session = await getSession(env, token);
    if (session && session.role === "user") userId = session.user_id;
  }
  const loc = locationFields(request);
  // Never store a filename/path (the shell's page is /index.html and that
  // must never be spoken to the admin). Only a plain screen word is kept.
  const rawPath = cleanString(pick(body, "path", "screen", "tool"), 200);
  const safePath = /^[a-z][a-z-]{0,40}$/.test(rawPath) ? rawPath : "";
  await run(
    env,
    `INSERT INTO visits (id, user_id, device_id, device_name, device_company, os,
       os_version, app_version, language, path, country, city, region, visit_date_pk, visited_at)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
    crypto.randomUUID(), userId, device.deviceId || null, device.deviceName,
    device.deviceCompany, device.os, device.osVersion, device.appVersion,
    device.language, safePath,
    loc.country, loc.city, loc.region, pakistanDate(), nowIso(),
  );
  if (userId && (loc.city || loc.country)) {
    // Populate/refresh the stored connection country (and city) so
    // BCW Admin shows "Country: Pakistan" from the next opening,
    // even when the city is missing.
    await run(env,
      `UPDATE users SET last_city = COALESCE(NULLIF(?, ''), last_city),
         last_region = COALESCE(NULLIF(?, ''), last_region),
         last_country = COALESCE(NULLIF(?, ''), last_country),
         location_timezone = COALESCE(NULLIF(?, ''), location_timezone),
         location_updated_at = ?,
         device_name = COALESCE(NULLIF(?, ''), device_name),
         device_company = COALESCE(NULLIF(?, ''), device_company),
         os = COALESCE(NULLIF(?, ''), os),
         gps_city = COALESCE(NULLIF(?, ''), gps_city),
         gps_lat = COALESCE(?, gps_lat), gps_lng = COALESCE(?, gps_lng)
       WHERE id = ?`,
      loc.city, loc.region, loc.country, loc.timezone, nowIso(),
      device.deviceName, device.deviceCompany, device.os,
      gpsFields(body).gpsCity, gpsFields(body).gpsLat, gpsFields(body).gpsLng, userId);
  }
  if (userId) {
    // App open counts as seen (throttled, best-effort).
    try {
      const seenUser = await getUserById(env, userId);
      if (seenUser) await touchUserPresence(env, seenUser);
    } catch { /* presence is best-effort */ }
    // Keep search_text current (country name/code terms included),
    // so Admin country search works for users who only ever open
    // the app and never log in again. Best-effort: a visit must
    // never fail because of search bookkeeping.
    try {
      const fresh = await getUserById(env, userId);
      if (fresh) await refreshSearchText(env, fresh);
    } catch { /* search refresh is best-effort */ }
  }
  return ok({ recorded: true, datePk: pakistanDate() }, 201);
}
