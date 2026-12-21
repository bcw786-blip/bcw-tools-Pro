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
      "Email sending is not set up yet. Please contact the BCW admin team.",
    );
  }
  if (!status.senderEmail) {
    throw new ApiError(
      503, "email_not_configured",
      "Email sending is not set up yet. Please contact the BCW admin team.",
    );
  }

  const { status: httpStatus, ok, data, networkError } = await brevoRequest(
    key, "/smtp/email", {
      method: "POST",
      body: {
        sender: { name: "BCW Tools Pro", email: status.senderEmail },
        replyTo: { name: "BCW Tools Pro", email: status.senderEmail },
        to: [{ email: to }],
        subject,
        textContent: text,
        htmlContent: html,
      },
    });

  if (networkError) {
    throw new ApiError(502, "email_send_failed",
      "Email could not be sent right now. Please try again in a few minutes.");
  }
  if (!ok) {
    // Report Brevo's actual refusal (code + message) so the owner can act
    // on it, e.g. an unverified sender. The API key is never included.
    const detail = brevoErrorDetail(data);
    console.error("brevo_send_failed", httpStatus, detail);
    throw new ApiError(502, "email_send_failed",
      `The email could not be sent (error ${httpStatus}). ` +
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
      `/smtp/statistics/events?limit=50&days=7`),
    brevoRequest(key,
      `/smtp/emails?limit=50&days=7`),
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
    lines.push("Key is saved and restricted to sending only. That is correct and safe; you do not need a new key.");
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
    lines.push(`Sender: ${status.senderEmail}. Its verification cannot be checked with this restricted key; that is expected.`);
  } else if (!senders.ok) {
    lines.push(`Could not read the sender list from Brevo (HTTP ${senders.status}).`);
  } else if (!mine) {
    lines.push(`Sender ${status.senderEmail} is NOT in Brevo's sender list, so it is not verified. Brevo can accept an email and then not deliver it for this reason.`);
  } else if (!mine.active) {
    lines.push(`Sender ${status.senderEmail} is in Brevo but NOT active yet. Its verification is still pending.`);
  } else {
    lines.push(`Sender ${status.senderEmail} is verified and active in Brevo.`);
  }

  const STATUS_LABELS = {
    delivered: "Delivered", opened: "Opened", clicks: "Opened",
    requests: "Accepted by Brevo, not delivered yet",
    accepted: "Accepted by Brevo, not delivered yet",
    blocked: "Blocked", hardBounces: "Bounced (address refused)",
    softBounces: "Bounced (temporary)", spam: "Marked as spam",
    invalid: "Invalid address", error: "Error", deferred: "Delayed",
    unsubscribed: "Unsubscribed",
  };
  const STATUS_RANK = { spam: 9, blocked: 8, hardBounces: 8, invalid: 8,
    error: 7, softBounces: 6, opened: 5, clicks: 5, delivered: 4,
    deferred: 3, requests: 2, accepted: 2, unsubscribed: 1 };
  const pktTime = (iso) => {
    const d = new Date(iso);
    if (isNaN(d)) return String(iso || "");
    return new Intl.DateTimeFormat("en-GB", { timeZone: "Asia/Karachi",
      day: "numeric", month: "short", year: "numeric",
      hour: "numeric", minute: "2-digit", hour12: true }).format(d) + " PKT";
  };
  const rawEvents = [];
  if (events.ok && Array.isArray(events.data.events)) {
    for (const e of events.data.events) rawEvents.push({
      recipient: String(e.email || ""), date: String(e.date || ""),
      event: String(e.event || ""), subject: String(e.subject || ""),
      reason: String(e.reason || "").slice(0, 200),
      messageId: String(e.messageId || e["message-id"] || ""),
    });
  }
  if (!rawEvents.length && emails.ok && Array.isArray(emails.data.transactionalEmails)) {
    for (const e of emails.data.transactionalEmails) rawEvents.push({
      recipient: String(e.email || ""), date: String(e.date || ""),
      event: "accepted", subject: String(e.subject || ""), reason: "",
      messageId: String(e.messageId || ""),
    });
  }
  // One entry per email: group its events (accepted -> delivered -> opened),
  // keep the most final status and the latest time.
  const grouped = new Map();
  for (const e of rawEvents) {
    const hour = e.date.slice(0, 13);
    const key = e.messageId || `${e.recipient}|${e.subject}|${hour}`;
    const prev = grouped.get(key);
    if (!prev) { grouped.set(key, { ...e }); continue; }
    if ((STATUS_RANK[e.event] || 0) >= (STATUS_RANK[prev.event] || 0)) {
      prev.event = e.event; if (e.reason) prev.reason = e.reason;
    }
    if (e.date > prev.date) prev.date = e.date;
  }
  result.recentEmails = [...grouped.values()]
    .sort((a, b) => (a.date < b.date ? 1 : -1)).slice(0, 20)
    .map((e) => ({ recipient: e.recipient, subject: e.subject,
      status: e.event, statusLabel: STATUS_LABELS[e.event] || e.event || "Unknown",
      date: e.date, timePkt: pktTime(e.date), reason: e.reason }));
  result.recentEvents = result.recentEmails;
  if (!events.ok && !result.recentEmails.length) {
    if (isRestricted(events)) {
      result.keyRestricted = true;
      lines.push("Recent delivery results cannot be read with this restricted key.");
    } else {
      lines.push(`Could not read recent email events from Brevo (HTTP ${events.status}).`);
    }
  } else if (!result.recentEmails.length) {
    lines.push("Brevo has no email events in the last 7 days.");
  }

  const latest = result.recentEmails[0];
  if (result.senderCheckable && (!result.senderFound || !result.senderActive)) {
    result.nextStep =
      `Sender verification is one-time only, not every time. Verify the sender once in Brevo: open https://app.brevo.com/settings/senders , ` +
      `add ${status.senderEmail} as a sender if it is not there, then open the ` +
      `verification email Brevo sends to that Gmail inbox (check Spam too) and ` +
      `tap its confirmation link. Then come back here and tap Check email delivery again.`;
  } else if (latest && ["blocked", "hardBounces", "softBounces", "spam", "invalid", "error"].includes(latest.status)) {
    result.nextStep =
      `Latest email to ${latest.recipient}: ${latest.statusLabel}${latest.reason ? ` (${latest.reason})` : ""}. ` +
      "Ask that person to check Spam and mark BCW mail as not spam, then send a new code.";
  } else if (latest && ["delivered", "opened", "clicks"].includes(latest.status)) {
    result.nextStep =
      "Latest email was delivered. If the person cannot see it, ask them to check Spam, Promotions and All Mail, and search for BCW.";
  } else if (latest && ["requests", "accepted"].includes(latest.status)) {
    result.nextStep =
      "Brevo accepted the latest email but has not delivered it yet. Wait a few minutes, then check again. If it stays like this, the Brevo account may still need activation for sending.";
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

function codeEmail({ heading, intro, code, expiry = "15 minutes" }) {
  const text =
    `${heading}\n\n${intro}\n\nYour code is: ${code}\n\n` +
    `The code expires in ${expiry}. If you did not ask for this, ignore this email.\n\nBCW`;
  const html =
    `<div style="font-family:Arial,sans-serif;font-size:18px;line-height:1.5">` +
    `<h1 style="font-size:22px">${heading}</h1><p>${intro}</p>` +
    `<p>Your code is:</p>` +
    `<p style="font-size:36px;font-weight:bold;letter-spacing:6px">${code}</p>` +
    `<p>The code expires in ${expiry}. If you did not ask for this, ignore this email.</p>` +
    `<p>BCW</p></div>`;
  return { text, html };
}

export function sendEmailChangeCode(env, to, code) {
  return sendEmail(env, {
    to,
    subject: `BCW Tools Pro Gmail change code: ${code}`,
    ...codeEmail({
      heading: "BCW Tools Pro Gmail change code",
      intro: "The Admin team approved your Gmail change. Open BCW Tools Pro, "
        + "tap Enter Gmail change code, and enter this code. "
        + "Admin team ne aap ki Gmail tabdeeli manzoor kar li hai. "
        + "BCW Tools Pro khol kar Enter Gmail change code par tap karein "
        + "aur yeh code likhein.",
      code,
      expiry: "24 hours",
    }),
  });
}

export function sendVerificationCode(env, to, code) {
  return sendEmail(env, {
    to,
    // Code in the subject: findable by searching the mailbox
    // (including Spam/All Mail) and readable from the subject
    // line alone. Owner report 2026-12-21: delivery records
    // show delivered but many Gmail users cannot find the mail.
    subject: `BCW Tools Pro verification code: ${code}`,
    ...codeEmail({
      heading: "BCW Tools Pro verification code",
      intro: "Enter this code in BCW Tools Pro to verify your email address. "
        + "BCW Tools Pro mein yeh code likh kar apna email confirm karein.",
      code,
    }),
  });
}

export function sendPasswordResetCode(env, to, code) {
  return sendEmail(env, {
    to,
    subject: `BCW Tools Pro password reset code: ${code}`,
    ...codeEmail({
      heading: "BCW Tools Pro password reset code",
      intro: "Enter this code in BCW Tools Pro to set a new password. "
        + "BCW Tools Pro mein yeh code likh kar naya password banayein.",
      code,
    }),
  });
}

function escapeHtml(value) {
  return String(value ?? "").replace(/[&<>"']/g, (c) => ({
    "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;",
  }[c]));
}

/**
 * Alert the owner (ADMIN_EMAIL) that a verified user is now waiting for
 * approval. NOT CALLED anywhere: the owner declined approval-
 * notification email (2026-12-17) to save Brevo quota, so new
 * registrations send the owner no mail. Kept unused in case he asks
 * for it back; do not re-wire it without his explicit OK.
 */
export function sendOwnerApprovalAlert(env, user) {
  const to = String(env.ADMIN_EMAIL || "").trim().toLowerCase();
  if (!to) return Promise.resolve({ ok: false, skipped: true });
  const when = new Intl.DateTimeFormat("en-GB", {
    timeZone: "Asia/Karachi", dateStyle: "medium", timeStyle: "short",
  }).format(new Date()) + " PKT";
  const device = [user.device_company, user.device_name,
    [user.os, user.os_version].filter(Boolean).join(" ")]
    .filter((x, i, a) => x && a.indexOf(x) === i).join(", ") || "Unknown device";
  const rows = [
    ["Name", user.name || ""], ["Email", user.email || ""],
    ["WhatsApp", user.whatsapp || ""], ["Device", device], ["Time", when],
  ];
  const instruction =
    "Open BCW Admin, then Waiting for approval, to approve or block this user.";
  const text = "A new user has verified their email and is waiting for approval.\n\n"
    + rows.map(([k, v]) => `${k}: ${v}`).join("\n")
    + `\n\n${instruction}\n\nBCW`;
  const html = `<div style="font-family:Arial,sans-serif;font-size:18px;line-height:1.5">`
    + `<h1 style="font-size:22px">New approval request</h1>`
    + `<p>A new user has verified their email and is waiting for approval.</p>`
    + rows.map(([k, v]) => `<p><strong>${k}:</strong> ${escapeHtml(v)}</p>`).join("")
    + `<p>${instruction}</p><p>BCW</p></div>`;
  return sendEmail(env, {
    to, subject: "BCW Tools Pro: new approval request", text, html,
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
