// Email sending through Brevo, server-side, so codes reach users even when
// the admin's phone is off.
//
// The API key comes ONLY from the Worker secret BREVO_API_KEY
// (`wrangler secret put BREVO_API_KEY`). It is never committed to Git,
// never stored in D1, and never returned by any endpoint.
// Sender name is always "BCW". The sender address is BREVO_SENDER_EMAIL
// (falling back to ADMIN_EMAIL) and must be a verified sender/domain in Brevo.
import { ApiError } from "./util.js";

export function emailStatus(env) {
  return {
    configured: Boolean(env.BREVO_API_KEY),
    provider: "brevo",
    senderName: "BCW",
    senderEmail: env.BREVO_SENDER_EMAIL || env.ADMIN_EMAIL || "",
  };
}

export async function sendEmail(env, { to, subject, text, html }) {
  const status = emailStatus(env);
  if (!status.configured) {
    throw new ApiError(
      503, "email_not_configured",
      "Email sending is not configured yet (BREVO_API_KEY secret is missing).",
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
        "api-key": env.BREVO_API_KEY,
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
