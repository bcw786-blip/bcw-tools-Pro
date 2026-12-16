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

export async function emailStatus(env) {
  const { key, source } = await resolveBrevoApiKey(env);
  return {
    configured: Boolean(key),
    provider: "brevo",
    // Where the key came from ("admin_app" = saved in BCW Admin). The key
    // itself is never included.
    keySource: source,
    senderName: "BCW",
    senderEmail: env.BREVO_SENDER_EMAIL || env.ADMIN_EMAIL || "",
  };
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

  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), 10_000);
  let response;
  try {
    response = await fetch("https://api.brevo.com/v3/smtp/email", {
      method: "POST",
      signal: controller.signal,
      headers: {
        "content-type": "application/json",
        accept: "application/json",
        "api-key": key,
      },
      body: JSON.stringify({
        sender: { name: "BCW", email: status.senderEmail },
        to: [{ email: to }],
        subject,
        textContent: text,
        htmlContent: html,
      }),
    });
  } catch {
    throw new ApiError(502, "email_send_failed",
      "Email could not be sent right now. Please try again in a few minutes.");
  } finally {
    clearTimeout(timer);
  }

  if (!response.ok) {
    // Do not echo Brevo's body to clients; it can contain account details.
    console.error("brevo_send_failed", response.status);
    throw new ApiError(502, "email_send_failed",
      "Email could not be sent right now. Please try again in a few minutes.");
  }
  const data = await response.json().catch(() => ({}));
  return { ok: true, messageId: data.messageId || null };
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
