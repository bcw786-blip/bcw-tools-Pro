// Email sending through Brevo, server-side, so codes reach users even when
// the admin's phone is off.
//
// The Brevo API key is set by the logged-in admin inside the private
// BCW Admin app (Email Settings) and stored in D1 ONLY as AES-GCM
// ciphertext: the encryption key is derived from the CODE_PEPPER Worker
// secret via HKDF, so the plaintext key is never stored, logged or
// returned by any endpoint. The owner therefore never needs the
// Cloudflare dashboard to paste the key. A BREVO_API_KEY Worker secret,
// if one is ever set, is used as a fallback when no key is saved in D1.
// Sender name is always "BCW". The sender address is BREVO_SENDER_EMAIL
// (falling back to ADMIN_EMAIL) and must be a verified sender/domain in Brevo.
import { ApiError } from "./util.js";
import { getSetting, setSetting } from "./db.js";

const BREVO_KEY_SETTING = "brevo_api_key_encrypted";
const encoder = new TextEncoder();
const decoder = new TextDecoder();

function bytesToBase64(bytes) {
  let binary = "";
  for (const b of bytes) binary += String.fromCharCode(b);
  return btoa(binary);
}
function base64ToBytes(base64) {
  const binary = atob(base64);
  return Uint8Array.from(binary, (c) => c.charCodeAt(0));
}

async function encryptionKey(env) {
  if (!env.CODE_PEPPER) {
    throw new ApiError(503, "email_key_storage_not_configured",
      "Email key storage is not configured on the server yet.");
  }
  const material = await crypto.subtle.importKey(
    "raw", encoder.encode(String(env.CODE_PEPPER)), "HKDF", false, ["deriveKey"]);
  return crypto.subtle.deriveKey(
    {
      name: "HKDF", hash: "SHA-256",
      salt: encoder.encode("bcw-tools-pro"),
      info: encoder.encode("brevo-api-key-encryption-v1"),
    },
    material,
    { name: "AES-GCM", length: 256 },
    false,
    ["encrypt", "decrypt"],
  );
}

/** Encrypt and store the Brevo key. Plaintext is never persisted or logged. */
export async function saveBrevoApiKey(env, apiKey) {
  const key = String(apiKey || "").trim();
  if (!/^xkeysib-[A-Za-z0-9_-]{16,}$/.test(key)) {
    throw new ApiError(400, "brevo_key_invalid",
      "That does not look like a Brevo API key. Paste the full key from Brevo and try again.");
  }
  const iv = crypto.getRandomValues(new Uint8Array(12));
  const ciphertext = await crypto.subtle.encrypt(
    { name: "AES-GCM", iv }, await encryptionKey(env), encoder.encode(key));
  await setSetting(env, BREVO_KEY_SETTING, JSON.stringify({
    v: 1, alg: "AES-GCM",
    iv: bytesToBase64(iv),
    data: bytesToBase64(new Uint8Array(ciphertext)),
  }));
  return emailStatus(env);
}

async function storedBrevoApiKey(env) {
  const raw = await getSetting(env, BREVO_KEY_SETTING, null);
  if (!raw) return "";
  try {
    const stored = JSON.parse(raw);
    const plaintext = await crypto.subtle.decrypt(
      { name: "AES-GCM", iv: base64ToBytes(stored.iv) },
      await encryptionKey(env),
      base64ToBytes(stored.data),
    );
    return decoder.decode(plaintext);
  } catch {
    // Never log the stored value or any key material.
    console.error("brevo_key_decrypt_failed");
    return "";
  }
}

/** DB-stored key first; BREVO_API_KEY Worker secret as fallback. */
async function resolveBrevoApiKey(env) {
  const stored = await storedBrevoApiKey(env).catch(() => "");
  if (stored) return { key: stored, source: "admin_app" };
  if (env.BREVO_API_KEY) return { key: env.BREVO_API_KEY, source: "worker_secret" };
  return { key: "", source: "" };
}

const SENDER_SETTING = "brevo_sender_email";

/** Owner-chosen sender (Email Settings), else the configured default. */
export async function senderEmail(env) {
  const saved = await getSetting(env, SENDER_SETTING, null).catch(() => null);
  return String(saved || env.BREVO_SENDER_EMAIL || env.ADMIN_EMAIL || "").trim().toLowerCase();
}

/** Owner-only: change which address mail is sent FROM. Never automatic. */
export async function saveSenderEmail(env, email) {
  const value = String(email || "").trim().toLowerCase();
  if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(value)) {
    throw new ApiError(400, "sender_email_invalid",
      "Enter a valid sender email address.");
  }
  await setSetting(env, SENDER_SETTING, value);
  return emailStatus(env);
}

export async function emailStatus(env) {
  const { key, source } = await resolveBrevoApiKey(env);
  return {
    configured: Boolean(key),
    provider: "brevo",
    // Where the key came from ("admin_app" = saved in BCW Admin). The key
    // itself is never included.
    keySource: source,
    senderName: "BCW",
    senderEmail: await senderEmail(env),
  };
}

/** One Brevo API call. Returns status + parsed body; never throws on HTTP errors. */
async function brevoRequest(key, path, { method = "GET", body } = {}) {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), 10_000);
  try {
    const response = await fetch(`https://api.brevo.com/v3${path}`, {
      method,
      signal: controller.signal,
      headers: {
        "content-type": "application/json",
        accept: "application/json",
        "api-key": key,
      },
      body: body ? JSON.stringify(body) : undefined,
    });
    const data = await response.json().catch(() => ({}));
    return { status: response.status, ok: response.ok, data };
  } catch {
    return { status: 0, ok: false, data: {}, networkError: true };
  } finally {
    clearTimeout(timer);
  }
}

/** Brevo's own error wording, trimmed and with anything key-like removed. */
function brevoErrorDetail(data) {
  const code = String((data && data.code) || "").slice(0, 60);
  const message = String((data && data.message) || "")
    .replace(/xkeysib-[A-Za-z0-9_-]+/g, "[key]")
    .slice(0, 300);
  if (code && message) return `${code}: ${message}`;
  return message || code || "";
}

export async function sendEmail(env, { to, subject, text, html }) {
  const status = await emailStatus(env);
  const { key } = await resolveBrevoApiKey(env);
  if (!key) {
    throw new ApiError(
      503, "email_not_configured",
      "Email sending is not configured yet. Save the Brevo API key in BCW Admin, Email Settings.",
    );
  }
  if (!status.senderEmail) {
    throw new ApiError(
      503, "email_not_configured",
      "Email sender is not configured yet (set BREVO_SENDER_EMAIL or ADMIN_EMAIL).",
    );
  }

  const { status: httpStatus, ok, data, networkError } = await brevoRequest(
    key, "/smtp/email", {
      method: "POST",
      body: {
        sender: { name: "BCW", email: status.senderEmail },
        to: [{ email: to }],
        subject,
        textContent: text,
        htmlContent: html,
      },
    });

  if (networkError) {
    throw new ApiError(502, "email_send_failed",
      "Email could not be sent right now. The server could not reach Brevo. Please try again in a few minutes.");
  }
  if (!ok) {
    // Report Brevo's actual refusal (code + message) so the owner can act
    // on it, e.g. an unverified sender. The API key is never included.
    const detail = brevoErrorDetail(data);
    console.error("brevo_send_failed", httpStatus, detail);
    throw new ApiError(502, "email_send_failed",
      `Brevo did not accept the email (HTTP ${httpStatus})${detail ? `: ${detail}` : ""}. ` +
      "Open Email settings and tap Check email delivery for the reason.",
      { brevoStatus: httpStatus, brevoError: detail });
  }
  // HTTP 201 from Brevo means ACCEPTED for sending, not delivered.
  return { ok: true, accepted: true, brevoStatus: httpStatus, messageId: data.messageId || null };
}

/**
 * Owner-only delivery diagnostics using the saved Brevo key. Answers, in
 * plain words: is a key saved, does Brevo accept it, is the sender address
 * verified/active in Brevo, and what happened to recent emails to the
 * admin address (delivered / blocked / bounced / spam / only requested).
 * The key itself is never returned.
 */
export async function emailDiagnostics(env) {
  const status = await emailStatus(env);
  const { key } = await resolveBrevoApiKey(env);
  const lines = [];
  const result = {
    keySaved: Boolean(key),
    keySource: status.keySource,
    senderEmail: status.senderEmail,
    brevoReachable: false,
    accountOk: false,
    // The owner was instructed to create a RESTRICTED Brevo key (Transactional
    // email only). Such a key correctly gets HTTP 403 permission_denied on
    // /account, /senders etc. That is the safe, expected setup — NOT a wrong
    // or expired key — and diagnostics must say so, never advise a new key.
    keyRestricted: false,
    senderCheckable: false,
    senderFound: false,
    senderActive: false,
    senders: [],
    recentEvents: [],
    lines,
    nextStep: "",
  };
  if (!key) {
    lines.push("No Brevo API key is saved yet.");
    result.nextStep = "Paste your Brevo API key above and tap Save.";
    return result;
  }
  lines.push("Brevo API key is saved.");

  const adminEmail = (env.ADMIN_EMAIL || status.senderEmail || "").toLowerCase();
  const isRestricted = (r) =>
    r.status === 403 &&
    String((r.data && r.data.code) || "").toLowerCase().includes("permission_denied");
  const [account, senders, events, emails] = await Promise.all([
    brevoRequest(key, "/account"),
    brevoRequest(key, "/senders"),
    brevoRequest(key,
      `/smtp/statistics/events?limit=20&days=7&email=${encodeURIComponent(adminEmail)}`),
    brevoRequest(key,
      `/smtp/emails?limit=10&days=7&email=${encodeURIComponent(adminEmail)}`),
  ]);

  result.brevoReachable = [account, senders, events, emails].some((r) => r.status !== 0);
  if (!result.brevoReachable) {
    lines.push("The server could not reach Brevo right now.");
    result.nextStep = "Check again in a few minutes.";
    return result;
  }
  if (account.ok) {
    result.accountOk = true;
    const plans = Array.isArray(account.data.plan) ? account.data.plan : [];
    const planText = plans.map((p) => `${p.type || "plan"}${p.credits !== undefined ? `, ${p.credits} credits left` : ""}`).join("; ");
    lines.push(`Brevo account is reachable and the key works${planText ? ` (${planText})` : ""}.`);
  } else if (isRestricted(account)) {
    result.keyRestricted = true;
    lines.push(
      "Your Brevo key is restricted to sending email only. That is correct " +
      "and safe, exactly as it was set up. The key is not wrong or expired, " +
      "and you do not need a new key.");
  } else if (account.status === 401) {
    const detail = brevoErrorDetail(account.data);
    lines.push(`Brevo did not accept the saved API key (HTTP 401)${detail ? `: ${detail}` : ""}.`);
    result.nextStep = "The key may be wrong, expired or deleted. Generate a new API key in Brevo, paste it above and tap Save.";
    return result;
  } else {
    lines.push(`Brevo account details could not be read (HTTP ${account.status}). This alone does not mean the key is wrong.`);
  }

  const senderList = senders.ok && Array.isArray(senders.data.senders) ? senders.data.senders : [];
  result.senders = senderList.map((s) => ({
    name: String(s.name || ""), email: String(s.email || ""), active: Boolean(s.active),
  }));
  const mine = result.senders.find(
    (s) => s.email.toLowerCase() === String(status.senderEmail).toLowerCase());
  result.senderFound = Boolean(mine);
  result.senderActive = Boolean(mine && mine.active);
  result.senderCheckable = senders.ok;
  if (!senders.ok && isRestricted(senders)) {
    result.keyRestricted = true;
    lines.push(
      `Sender verification for ${status.senderEmail} cannot be checked with ` +
      "this restricted key. That is expected. To see it, open " +
      "https://app.brevo.com/settings/senders in Brevo.");
  } else if (!senders.ok) {
    lines.push(`Could not read the sender list from Brevo (HTTP ${senders.status}).`);
  } else if (!mine) {
    lines.push(`Sender ${status.senderEmail} is NOT in Brevo's sender list, so it is not verified. Brevo can accept an email and then not deliver it for this reason.`);
  } else if (!mine.active) {
    lines.push(`Sender ${status.senderEmail} is in Brevo but NOT active yet. Its verification is still pending.`);
  } else {
    lines.push(`Sender ${status.senderEmail} is verified and active in Brevo.`);
  }

  const eventList = events.ok && Array.isArray(events.data.events) ? events.data.events : [];
  result.recentEvents = eventList.slice(0, 10).map((e) => ({
    date: String(e.date || ""), event: String(e.event || ""),
    subject: String(e.subject || ""), reason: String(e.reason || "").slice(0, 200),
    from: String(e.from || ""),
  }));
  // Fallback: transactional email list, which a sending-only key may allow
  // even when statistics events are forbidden.
  if (!result.recentEvents.length && emails.ok && Array.isArray(emails.data.transactionalEmails)) {
    result.recentEvents = emails.data.transactionalEmails.slice(0, 10).map((e) => ({
      date: String(e.date || ""), event: "accepted",
      subject: String(e.subject || ""), reason: "", from: String(e.from || ""),
    }));
  }
  if (!events.ok && !result.recentEvents.length) {
    if (isRestricted(events)) {
      result.keyRestricted = true;
      lines.push(
        "Recent delivery results cannot be read with this restricted key. " +
        "That is expected; the key can send email but cannot read reports.");
    } else {
      lines.push(`Could not read recent email events from Brevo (HTTP ${events.status}).`);
    }
  } else if (!result.recentEvents.length) {
    lines.push(`Brevo has no email events for ${adminEmail} in the last 7 days. If a test email was accepted but no event exists, Brevo did not actually send it.`);
  } else {
    for (const e of result.recentEvents.slice(0, 5)) {
      lines.push(`Recent email: ${e.event || "unknown"}${e.subject ? `, subject "${e.subject}"` : ""}${e.date ? `, ${e.date}` : ""}${e.reason ? `, reason: ${e.reason}` : ""}.`);
    }
  }

  const latest = result.recentEvents[0];
  if (result.senderCheckable && (!result.senderFound || !result.senderActive)) {
    result.nextStep =
      `Sender verification is one-time only, not every time. Verify the sender once in Brevo: open https://app.brevo.com/settings/senders , ` +
      `add ${status.senderEmail} as a sender if it is not there, then open the ` +
      `verification email Brevo sends to that Gmail inbox (check Spam too) and ` +
      `tap its confirmation link. Then come back here and tap Check email delivery again.`;
  } else if (latest && ["blocked", "hardBounces", "softBounces", "spam", "invalid", "error"].includes(latest.event)) {
    result.nextStep =
      `Brevo reports the last email as ${latest.event}${latest.reason ? ` (${latest.reason})` : ""}. ` +
      "Check the Spam folder in Gmail and mark BCW mail as not spam, then send a test email again.";
  } else if (latest && latest.event === "delivered") {
    result.nextStep =
      "Brevo says the email was delivered. Check Gmail Inbox, Spam, Promotions and All Mail, and search for BCW test email.";
  } else if (latest && latest.event === "requests") {
    result.nextStep =
      "Brevo accepted the email but has not delivered it yet. Wait a few minutes, check Spam, then tap Check email delivery again. If it stays like this, the Brevo account may still need activation for sending.";
  } else if (!result.senderCheckable) {
    result.nextStep =
      `Do not make a new key. First check Gmail Spam, Promotions and All Mail for BCW test email. ` +
      `If it is not there, the likely reason is the sender is not verified in Brevo yet. ` +
      `Verification is one-time only: open https://app.brevo.com/settings/senders and confirm ` +
      `${status.senderEmail} is listed as a sender and active; if Brevo sent a ` +
      `verification email to that Gmail inbox, tap its confirmation link once, ` +
      `and all future mail will work. Then send a test email again.`;
  } else {
    result.nextStep = "Send a test email, wait one minute, then tap Check email delivery again.";
  }
  return result;
}

function codeEmail({ heading, intro, code }) {
  const text =
    `${heading}\n\n${intro}\n\nYour code is: ${code}\n\n` +
    "The code expires in 15 minutes. If you did not ask for this, ignore this email.\n\nBCW";
  const html =
    `<div style="font-family:Arial,sans-serif;font-size:18px;line-height:1.5">` +
    `<h1 style="font-size:22px">${heading}</h1><p>${intro}</p>` +
    `<p>Your code is:</p>` +
    `<p style="font-size:36px;font-weight:bold;letter-spacing:6px">${code}</p>` +
    `<p>The code expires in 15 minutes. If you did not ask for this, ignore this email.</p>` +
    `<p>BCW</p></div>`;
  return { text, html };
}

export function sendVerificationCode(env, to, code) {
  return sendEmail(env, {
    to,
    subject: "BCW verification code",
    ...codeEmail({
      heading: "BCW verification code",
      intro: "Enter this code in BCW Tools Pro to verify your email address.",
      code,
    }),
  });
}

export function sendPasswordResetCode(env, to, code) {
  return sendEmail(env, {
    to,
    subject: "BCW password reset code",
    ...codeEmail({
      heading: "BCW password reset code",
      intro: "Enter this code in BCW Tools Pro to set a new password.",
      code,
    }),
  });
}

export function sendTestEmail(env, to) {
  return sendEmail(env, {
    to,
    subject: "BCW test email",
    text: "This is a test email from BCW Tools Pro. Email sending is working.\n\nBCW",
    html:
      `<div style="font-family:Arial,sans-serif;font-size:18px;line-height:1.5">` +
      `<h1 style="font-size:22px">BCW test email</h1>` +
      `<p>This is a test email from BCW Tools Pro. Email sending is working.</p><p>BCW</p></div>`,
  });
}
