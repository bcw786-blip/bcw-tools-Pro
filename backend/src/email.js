// Email sending server-side, so codes reach users even when the
// owner's phone is off. Provider: Gmail SMTP (owner order 2026-12-23,
// after Brevo's final refusal). The Gmail App Password is entered by
// the Owner himself in BCW Admin and stored in D1 ONLY as AES-GCM
// ciphertext (key derived from CODE_PEPPER via HKDF); it is never
// returned, logged, or sent anywhere except Gmail's SMTP login.
// Brevo is never used and never a fallback. Email carries ONLY
// registration/password codes and the owner's test mail: never APK,
// download or install links (that is what closed the Brevo account).
// Registry is extensible: add Resend here later once a domain exists.
import { ApiError } from "./util.js";
import { getSetting, setSetting } from "./db.js";

export const EMAIL_PROVIDERS = [
  { id: "gmail", label: "Gmail (bcw786@gmail.com)", available: true },
  { id: "resend", label: "Resend (needs own domain, later)", available: false },
];
const PROVIDER_SETTING = "email_provider";
const GMAIL_KEY_SETTING = "gmail_app_password_encrypted";
const SENDER_SETTING = "email_sender_email";
const SENDER_NAME_SETTING = "email_sender_name";
const LOG_SETTING = "email_recent_log";
const encoder = new TextEncoder();
const decoder = new TextDecoder();
const b64 = (bytes) => { let b=""; for (const x of bytes) b+=String.fromCharCode(x); return btoa(b); };
const unb64 = (v) => Uint8Array.from(atob(v), c => c.charCodeAt(0));
export const maskSubject = (v) => String(v||"").replace(/:\s*\d{4,8}\b/g, ": ******").replace(/\b\d{6}\b/g, "******");

async function encryptionKey(env) {
  if (!env.CODE_PEPPER) throw new ApiError(503, "email_key_storage_not_configured", "Email key storage is not configured on the server yet.");
  const material = await crypto.subtle.importKey("raw", encoder.encode(String(env.CODE_PEPPER)), "HKDF", false, ["deriveKey"]);
  return crypto.subtle.deriveKey({ name:"HKDF", hash:"SHA-256", salt:encoder.encode("bcw-tools-pro"), info:encoder.encode("email-secret-encryption-v2") }, material, { name:"AES-GCM", length:256 }, false, ["encrypt","decrypt"]);
}
async function saveSecret(env, setting, value) {
  const iv = crypto.getRandomValues(new Uint8Array(12));
  const data = await crypto.subtle.encrypt({name:"AES-GCM",iv}, await encryptionKey(env), encoder.encode(value));
  await setSetting(env, setting, JSON.stringify({v:2,alg:"AES-GCM",iv:b64(iv),data:b64(new Uint8Array(data))}));
}
async function readSecret(env, setting) {
  const raw = await getSetting(env, setting, null).catch(()=>null);
  if (!raw) return "";
  try { const s=JSON.parse(raw); return decoder.decode(await crypto.subtle.decrypt({name:"AES-GCM",iv:unb64(s.iv)}, await encryptionKey(env), unb64(s.data))); }
  catch { console.error("email_secret_decrypt_failed"); return ""; }
}
export async function saveGmailAppPassword(env, value) {
  const key = String(value||"").replace(/\s+/g,"");
  if (!/^[A-Za-z0-9]{16}$/.test(key)) throw new ApiError(400,"gmail_app_password_invalid","That does not look like a Gmail App Password. It is 16 letters. Create it at https://myaccount.google.com/apppasswords and paste it here.");
  await saveSecret(env, GMAIL_KEY_SETTING, key);
  return emailStatus(env);
}
export async function saveEmailProvider(env, provider) {
  const id = String(provider||"").trim().toLowerCase();
  const found = EMAIL_PROVIDERS.find(p=>p.id===id);
  if (!found) throw new ApiError(400,"email_provider_invalid","Choose a known email provider.");
  if (!found.available) throw new ApiError(400,"email_provider_unavailable", found.label+" is not available yet. Gmail is the working choice now.");
  await setSetting(env, PROVIDER_SETTING, id);
  return emailStatus(env);
}
export async function senderEmail(env) {
  const saved = await getSetting(env, SENDER_SETTING, null).catch(()=>null)
    || await getSetting(env, "brevo_sender_email", null).catch(()=>null);
  return String(saved || env.ADMIN_EMAIL || "bcw786@gmail.com").trim().toLowerCase();
}
export async function saveSenderEmail(env, email) {
  const value = String(email||"").trim().toLowerCase();
  if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(value)) throw new ApiError(400,"sender_email_invalid","Enter a valid sender email address.");
  await setSetting(env, SENDER_SETTING, value);
  return emailStatus(env);
}
export async function saveSenderName(env, name) {
  const value = String(name||"").trim().slice(0,60) || "BCW Tools Pro";
  await setSetting(env, SENDER_NAME_SETTING, value);
  return emailStatus(env);
}
export async function emailStatus(env) {
  const provider = String(await getSetting(env, PROVIDER_SETTING, "gmail").catch(()=>"gmail") || "gmail");
  const key = provider==="gmail" ? await readSecret(env, GMAIL_KEY_SETTING) : "";
  const senderName = String(await getSetting(env, SENDER_NAME_SETTING, "BCW Tools Pro").catch(()=>"BCW Tools Pro") || "BCW Tools Pro");
  const autoPasswordHelp = String(await getSetting(env,"email_auto_password_help","1").catch(()=>"1")) !== "0";
  const whatsappButton = String(await getSetting(env,"email_whatsapp_button","1").catch(()=>"1")) !== "0";
  return { configured: Boolean(key), provider, providers: EMAIL_PROVIDERS, autoPasswordHelp, whatsappButton,
    keySource: key ? "admin_app" : "", senderName, senderEmail: await senderEmail(env) };
}
async function logEmail(env, to, subject, statusLabel) {
  try {
    const raw = await getSetting(env, LOG_SETTING, "[]").catch(()=>"[]");
    let list=[]; try{list=JSON.parse(raw)||[]}catch{}
    list.unshift({recipient:to, subject:maskSubject(subject), status:statusLabel, statusLabel,
      date:new Date().toISOString(),
      timePkt:new Intl.DateTimeFormat("en-GB",{timeZone:"Asia/Karachi",day:"numeric",month:"short",year:"numeric",hour:"numeric",minute:"2-digit",hour12:true}).format(new Date())+" PKT"});
    await setSetting(env, LOG_SETTING, JSON.stringify(list.slice(0,20)));
  } catch {}
}
function mime({fromName,from,to,subject,text,html}) {
  const boundary="bcw-"+crypto.randomUUID();
  const clean=(v)=>String(v||"").replace(/[\r\n]+/g," ").trim();
  const body=[`From: ${clean(fromName)} <${from}>`,`To: <${to}>`,`Reply-To: <${from}>`,
    `Subject: ${clean(subject)}`,`Date: ${new Date().toUTCString()}`,
    `Message-ID: <${crypto.randomUUID()}@bcw786.gmail.com>`,"MIME-Version: 1.0",
    `Content-Type: multipart/alternative; boundary="${boundary}"`,"",
    `--${boundary}`,'Content-Type: text/plain; charset="UTF-8"',"Content-Transfer-Encoding: 8bit","",text||"",
    `--${boundary}`,'Content-Type: text/html; charset="UTF-8"',"Content-Transfer-Encoding: 8bit","",html||text||"",
    `--${boundary}--`,""].join("\r\n");
  return body.replace(/\r\n\./g,"\r\n..");
}
async function gmailSend(env, status, {to,subject,text,html}) {
  const password = await readSecret(env, GMAIL_KEY_SETTING);
  if (!password) throw new ApiError(503,"email_not_configured","Email sending is not set up yet. The owner must save the Gmail App Password in BCW Admin Email settings.");
  const { connect } = await import("cloudflare:sockets");
  const socket = connect({hostname:"smtp.gmail.com",port:465},{secureTransport:"on",allowHalfOpen:false});
  const writer = socket.writable.getWriter();
  const reader = socket.readable.getReader();
  let buf="";
  const readReply = async () => {
    const deadline=Date.now()+15000;
    while (Date.now()<deadline) {
      const lines=buf.split("\r\n");
      for (let i=0;i<lines.length-1;i++) if (/^\d{3} /.test(lines[i])) { const line=lines[i]; buf=lines.slice(i+1).join("\r\n"); return line; }
      const {value,done}=await reader.read();
      if (done) break;
      buf+=decoder.decode(value,{stream:true});
    }
    throw new Error("smtp_timeout");
  };
  const cmd=async(line,expect)=>{ if(line!==null) await writer.write(encoder.encode(line+"\r\n")); const r=await readReply(); if(!expect.includes(r.slice(0,3))) throw new Error("smtp_"+r.slice(0,3)); return r; };
  try {
    await cmd(null,["220"]);
    await cmd("EHLO bcw-tools-pro",["250"]);
    await cmd("AUTH LOGIN",["334"]);
    await cmd(btoa(status.senderEmail),["334"]);
    await cmd(btoa(password),["235"]);
    await cmd(`MAIL FROM:<${status.senderEmail}>`,["250"]);
    await cmd(`RCPT TO:<${to}>`,["250","251"]);
    await cmd("DATA",["354"]);
    await writer.write(encoder.encode(mime({fromName:status.senderName,from:status.senderEmail,to,subject,text,html})+"\r\n.\r\n"));
    const done=await readReply();
    if(!done.startsWith("250")) throw new Error("smtp_"+done.slice(0,3));
    try{await cmd("QUIT",["221"])}catch{}
    return {ok:true,accepted:true,provider:"gmail",messageId:null};
  } catch(e) {
    const code=String(e&&e.message||"");
    console.error("gmail_send_failed", code.slice(0,40));
    if (code==="smtp_535"||code==="smtp_534") throw new ApiError(502,"email_send_failed","Gmail did not accept the App Password. Make a new App Password at https://myaccount.google.com/apppasswords , save it in Email settings, then send a test email again.");
    throw new ApiError(502,"email_send_failed","Email could not be sent right now. Open Email settings and tap Check email delivery.");
  } finally { try{writer.releaseLock()}catch{} try{reader.releaseLock()}catch{} try{await socket.close()}catch{} }
}
export async function sendEmail(env, {to,subject,text,html}) {
  const status=await emailStatus(env);
  if (status.provider!=="gmail") throw new ApiError(503,"email_not_configured","Email provider is not ready yet.");
  try { const r=await gmailSend(env,status,{to,subject,text,html}); await logEmail(env,to,subject,"Accepted by Gmail"); return r; }
  catch(e){ await logEmail(env,to,subject,"Failed"); throw e; }
}
export async function emailDiagnostics(env) {
  const status=await emailStatus(env);
  let recent=[]; try{recent=JSON.parse(await getSetting(env,LOG_SETTING,"[]")||"[]")}catch{}
  recent=(Array.isArray(recent)?recent:[]).slice(0,20).map(e=>({...e,subject:maskSubject(e.subject)}));
  const lines=[status.configured?"Gmail App Password is saved. Codes are sent by the server from "+status.senderEmail+", even when your phone is off.":"No Gmail App Password is saved yet. Codes cannot be sent until you save it.",
    "Email is only for registration codes, password help and your test email. App download links are never sent by email."];
  return {keySaved:status.configured,keySource:status.keySource,senderEmail:status.senderEmail,
    provider:status.provider,recentEmails:recent,recentEvents:recent,lines,
    nextStep:status.configured?"Send a test email, wait one minute, and check Inbox and Spam. Accepted by Gmail is not the same as seen in Inbox.":"Turn on 2-Step Verification, create an App Password at https://myaccount.google.com/apppasswords , paste it above and tap Save."};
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
 * notification email (2026-12-17) to save email quota, so new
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

export function sendTemporaryPassword(env, to, temp) {
  const text = "Assalam-o-Alaikum,\n\nYour BCW Tools Pro temporary password is: " + temp
    + "\n\nLog in with it within 24 hours. You must set a new password before your account opens. "
    + "It works only once. If you did not ask for password help, ignore this email and tell the Admin team.\n\n"
    + "آپ کا عارضی پاس ورڈ اوپر دیا گیا ہے۔ 24 گھنٹے کے اندر اس سے لاگ ان کریں، پھر نیا پاس ورڈ بنائیں۔\n\nBCW";
  return sendEmail(env, { to, subject: "BCW Tools Pro temporary password", text,
    html: "<div style=\"font-family:Arial,sans-serif;font-size:18px;line-height:1.5\"><h1 style=\"font-size:22px\">BCW Tools Pro temporary password</h1><p>Your temporary password is:</p><p style=\"font-size:32px;font-weight:bold;letter-spacing:3px\">" + temp + "</p><p>Log in within 24 hours and set a new password. It works only once.</p><p>BCW</p></div>" });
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
