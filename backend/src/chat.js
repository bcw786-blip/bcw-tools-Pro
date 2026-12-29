// Chat (2026-12-17): public chat for APPROVED users under their
// registration name + a private "Message Admin team" thread per user.
// Voice notes live in the Message Admin team thread, and in
// public chat ONLY for Owner/Admin-tagged admins (owner-approved
// exception 2026-12-20, server-enforced by linked identity;
// ordinary members are text-only in public chat): m4a/AAC audio (recorded at about 24 kbps, roughly
// 180 KB per minute) stored base64 in D1 on the thread message row,
// max 2 minutes / about 1 MB, downloaded through an authenticated
// endpoint (own thread, or admin chatModeration). Audio older than
// 90 days is cleaned up when the thread is opened (the message row
// stays as a text note); deleting a message or clearing a chat
// hard-deletes the row, so its audio blob leaves D1 with it.
// Admin moderation (delete public message, mute/unmute) is gated by
// the chatModeration per-admin right; owner always passes. Tables
// and audio columns are created additively on first use, so the
// live D1 needs no manual migration.
// Message reports (2026-12-17): long press another member's public
// message -> Report. The report lands in the REPORTER's own Message
// Admin team thread as a kind='report' message carrying a quoted
// snapshot of the reported message + author (copied at report time,
// so it survives the original being deleted), the written reason
// and/or an optional voice-note attachment (same audio columns and
// limits as thread voice notes). It is never shown in public chat.
// Reporting stays allowed for muted members and for members blocked
// from messaging the admin team (a safety report must not be
// silenced by those); only a blocked ACCOUNT is rejected, by
// requireApprovedUser. Admins get a separate 'message report'
// notification kind from the unread-report count (threads/stats).
import {
  ApiError, ok, readBody, cleanString, pick, nowIso, pakistanDate,
} from "./util.js";
import { all, first, run, rateLimit, logSecurityEvent, getUserById, assertFeatureOn, getFeatureStates, ownerUserId, featureAllowedForUser, memberFeatureOverride } from "./db.js";
import { requireApprovedUser } from "./auth.js";
import { requirePermission, ensureAdminsTable, alertOwnerOfAdminAction, effectivePermissions, hasPermission } from "./admin.js";
import { resolveCountry, countryFields } from "./country.js";
import { presenceOut, ensurePresenceColumns, onlineWhere, onlineCutoffs } from "./presence.js";
import {
  notifyPublicChat, notifyAdminThreadFromUser,
  notifyAdminReplyToUser, notifyMessageReport, notifyUserApproval,
  notifyDeletedPublicChat, notifyDeletedOfficial,
  notifyDeletedAdminThread, notifyDeletedAllAdminThreads,
  schedulePush,
} from "./push.js";
import {
  assertExtraControlOpen, getExtraControls,
} from "./extracontrols.js";
import {
  assertAttachmentsAllowed, assertPollsAllowed, assertAttachSize,
  assertAndCountAttachDaily, validateAttachment, cleanContact,
  storeAttachment, attachmentDownload, attachmentOut,
  attachDurationFromRequest,
  attachmentSummary, deleteAttachmentObject,
  ensureAttachColumns, cleanupOldAttachments,
} from "./attachments.js";
import {
  cleanPollInput, createPollRows, linkPollMessage, pollOut,
  notifyPollCreated, sweepExpiredPolls,
} from "./polls.js";

export const CHAT_MAX_LENGTH = 1000;
export const VOICE_MAX_DURATION_MS = 120_000; // 2 minutes
export const VOICE_MAX_BYTES = 1024 * 1024; // about 1 MB decoded
// Hosting protection: per member per Pakistan day, voice notes to
// the admin team are capped by count and by total stored size.
export const VOICE_DAILY_MAX_COUNT = 20;
export const VOICE_DAILY_MAX_BYTES = 10 * 1024 * 1024; // 10 MB/day
// Owner/Admin-tagged: NO 2-minute limit and NO daily limit
// anywhere voice is available (owner order 2026-12-20). Only a
// high technical ceiling remains so one stored audio row stays
// manageable; it is disclosed to the owner, never silent.
export const ADMIN_VOICE_MAX_DURATION_MS = 60 * 60_000; // 1 hour
export const ADMIN_VOICE_MAX_BYTES = 16 * 1024 * 1024;
// Voice audio retention: blobs older than this are removed on
// thread access (see cleanupOldVoiceAudio).
export const VOICE_RETENTION_DAYS = 90;
// Hosting / spam protection for reports: per member per hour
// (one report per message per member is also enforced below).
export const REPORT_HOURLY_MAX = 5;
export const ADMIN_THREAD_BLOCKED_MESSAGE =
  "You cannot message the admin team right now. "
  + "آپ ابھی ایڈمن ٹیم کو پیغام نہیں بھیج سکتے۔";
const VOICE_MIME_TYPES = [
  "audio/mp4", "audio/m4a", "audio/x-m4a", "audio/aac",
];
const PAGE = 50;

// Voice-note file storage (owner order 2026-12-18): when the
// BCW_FILES bucket is bound, audio bytes live there and only the
// key stays in D1; without the binding the old D1 base64 path is
// the fallback, so nothing breaks before file storage is enabled.
function b64ToBytes(b64){const bin=atob(b64);const out=new Uint8Array(bin.length);for(let i=0;i<bin.length;i++)out[i]=bin.charCodeAt(i);return out;}
function bytesToB64(bytes){let bin="";const CH=0x8000;for(let i=0;i<bytes.length;i+=CH)bin+=String.fromCharCode.apply(null,bytes.subarray(i,i+CH));return btoa(bin);}
export async function storeVoiceAudio(env,id,voice){
  const bytes=voice.audioBytes || b64ToBytes(voice.audioBase64);
  if(env.BCW_FILES){
    const key=`voice-notes/${id}.m4a`;
    try{await env.BCW_FILES.put(key,bytes,{httpMetadata:{contentType:voice.mime}});return{key,base64:null};}
    catch(e){/* fall through to D1 */}
  }
  return{key:null,base64:voice.audioBase64 || bytesToB64(bytes)};
}
export async function readVoiceUpload(request,unlimited=false){
  const type=(request.headers.get("content-type")||"").toLowerCase();
  if(type.includes("audio/")){
    const bytes=new Uint8Array(await request.arrayBuffer());
    const durationMs=Math.round(Number(request.headers.get("x-bcw-voice-duration-ms")||0));
    if(!bytes.length) throw new ApiError(400,"voice_required","Record a voice note first, then send it.");
    if(!Number.isFinite(durationMs)||durationMs<=0) throw new ApiError(400,"voice_duration_invalid","Voice note length could not be read. Please record it again.");
    const maxDur=ADMIN_VOICE_MAX_DURATION_MS;
    const maxBytes=ADMIN_VOICE_MAX_BYTES;
    if(durationMs>maxDur+2000) throw new ApiError(400,"voice_too_long","Voice note is longer than the 1 hour technical limit. Please send it in two parts.");
    if(bytes.length>maxBytes) throw new ApiError(400,"voice_too_large","Voice note is larger than the technical storage limit. Please send it in two parts.");
    let mime=type.split(";")[0].trim();
    if(mime==="audio/x-m4a"||mime==="audio/m4a")mime="audio/mp4";
    if(!VOICE_MIME_TYPES.includes(mime)) throw new ApiError(400,"voice_type_invalid","Voice note format is not supported.");
    return {audioBytes:bytes,mime,durationMs,sizeBytes:bytes.length,caption:""};
  }
  return cleanVoice(await readBody(request,24_000_000),true);
}
export async function deleteVoiceObjects(env,keys){
  if(!env.BCW_FILES)return;
  for(const k of keys||[]){if(k){try{await env.BCW_FILES.delete(k);}catch(e){}}}
}
export async function voiceAudioBase64(env,row){
  if(row.audio_base64)return row.audio_base64;
  if(row.audio_key&&env.BCW_FILES){
    const obj=await env.BCW_FILES.get(row.audio_key);
    if(obj)return bytesToB64(new Uint8Array(await obj.arrayBuffer()));
  }
  return null;
}

let chatTablesReady = false;
export async function ensureChatTables(env) {
  if (chatTablesReady) return;
  await run(env, `CREATE TABLE IF NOT EXISTS chat_messages (
    seq INTEGER PRIMARY KEY AUTOINCREMENT,
    id TEXT NOT NULL UNIQUE,
    user_id TEXT NOT NULL,
    body TEXT NOT NULL,
    created_at TEXT NOT NULL,
    deleted_at TEXT,
    deleted_by TEXT,
    reply_to_id TEXT,
    reply_to_name TEXT NOT NULL DEFAULT '',
    reply_to_body TEXT NOT NULL DEFAULT ''
  )`);
  // Reply snapshot columns (2026-12-17), additive on live tables:
  // the quoted name/text are copied at send time, so the quote still
  // reads correctly if the original message is later deleted.
  const chatCols = await all(env, "PRAGMA table_info(chat_messages)");
  for (const [name, def] of Object.entries({
    reply_to_id: "TEXT",
    reply_to_name: "TEXT NOT NULL DEFAULT ''",
    reply_to_body: "TEXT NOT NULL DEFAULT ''",
    audio_base64: "TEXT",
    audio_key: "TEXT",
    audio_mime: "TEXT NOT NULL DEFAULT ''",
    audio_duration_ms: "INTEGER",
    audio_size_bytes: "INTEGER",
    // Owner/Admin label forced on messages sent from BCW Admin
    // into Public chat (owner order 2026-12-22): the label shows
    // even when that admin's tag is hidden elsewhere.
    admin_label: "TEXT NOT NULL DEFAULT ''",
    // Clear for users (owner order 2026-12-22): hidden from
    // members, retained on hosting for the Admin team.
    hidden_from_users: "INTEGER NOT NULL DEFAULT 0",
  })) {
    if (chatCols.length && !chatCols.some((c) => c.name === name)) {
      try {
        await run(env,
          `ALTER TABLE chat_messages ADD COLUMN ${name} ${def}`);
      } catch (err) {
        if (!/duplicate column/i.test(String(err?.message || err))) throw err;
      }
    }
  }
  await ensureAttachColumns(env, "chat_messages");
  // Who has Public chat open right now (owner 2026-12-21):
  // touched by chat list polls/sends, counted for 30 seconds.
  await run(env, `CREATE TABLE IF NOT EXISTS public_chat_presence (
    user_id TEXT PRIMARY KEY,
    last_seen_at TEXT NOT NULL
  )`);
  await run(env, "CREATE INDEX IF NOT EXISTS idx_chat_messages_user ON chat_messages (user_id, seq)");
  // Message info receipts (owner 2026-12-21): seen_at only when
  // the message itself received focus on the reader's phone,
  // played_at only when a voice note actually started playing.
  // No delivered state is stored or shown.
  await run(env, `CREATE TABLE IF NOT EXISTS public_message_receipts (
    message_id TEXT NOT NULL,
    user_id TEXT NOT NULL,
    seen_at TEXT,
    played_at TEXT,
    PRIMARY KEY (message_id, user_id)
  )`);
  // Read/unread position on the server, per linked account
  // (owner order 2026-12-22): reading Public chat in BCW Admin
  // clears unread in the public app and the other way round,
  // because both apps read and move this one mark. Rooms:
  // 'public' and 'adminthread' (the member's own thread).
  await run(env, `CREATE TABLE IF NOT EXISTS chat_seen (
    user_id TEXT NOT NULL,
    room TEXT NOT NULL,
    seen_seq INTEGER NOT NULL DEFAULT 0,
    updated_at TEXT NOT NULL,
    PRIMARY KEY (user_id, room)
  )`);
  // The Admin team's own read position in one member thread,
  // per admin account, so it follows the admin across phones.
  await run(env, `CREATE TABLE IF NOT EXISTS chat_seen_admin (
    admin_id TEXT NOT NULL,
    user_id TEXT NOT NULL,
    seen_seq INTEGER NOT NULL DEFAULT 0,
    updated_at TEXT NOT NULL,
    PRIMARY KEY (admin_id, user_id)
  )`);
  await run(env, `CREATE TABLE IF NOT EXISTS chat_mutes (
    user_id TEXT PRIMARY KEY,
    muted_by TEXT NOT NULL DEFAULT '',
    created_at TEXT NOT NULL
  )`);
  await run(env, `CREATE TABLE IF NOT EXISTS admin_thread_messages (
    seq INTEGER PRIMARY KEY AUTOINCREMENT,
    id TEXT NOT NULL UNIQUE,
    user_id TEXT NOT NULL,
    sender_type TEXT NOT NULL CHECK (sender_type IN ('user', 'admin')),
    sender_admin_id TEXT,
    sender_name TEXT NOT NULL DEFAULT '',
    body TEXT NOT NULL,
    created_at TEXT NOT NULL,
    read_by_admin_at TEXT,
    read_by_user_at TEXT,
    kind TEXT NOT NULL DEFAULT '',
    report_message_id TEXT,
    report_author_id TEXT,
    report_author_name TEXT NOT NULL DEFAULT '',
    report_body TEXT NOT NULL DEFAULT '',
    report_message_at TEXT NOT NULL DEFAULT ''
  )`);
  await run(env, "CREATE INDEX IF NOT EXISTS idx_admin_thread_user ON admin_thread_messages (user_id, seq)");
  await ensureAttachColumns(env, "admin_thread_messages");
  // Block from messaging the admin team: separate from the public
  // chat mute and from the account block. The member cannot send
  // text or voice notes; admin replies are still allowed.
  // Inbox names kept after Clear chats (owner order 2026-12-22):
  // clearing removes every message but the member list stays;
  // Delete chats removes these rows too, so the list is empty.
  await run(env, `CREATE TABLE IF NOT EXISTS admin_thread_inboxes (
    user_id TEXT PRIMARY KEY,
    cleared_at TEXT NOT NULL
  )`);
  await run(env, `CREATE TABLE IF NOT EXISTS admin_thread_blocks (
    user_id TEXT PRIMARY KEY,
    blocked_by TEXT NOT NULL DEFAULT '',
    created_at TEXT NOT NULL
  )`);
  // Voice note audio + message-report snapshot columns, additive
  // on live tables.
  const threadCols = await all(env,
    "PRAGMA table_info(admin_thread_messages)");
  for (const [name, def] of Object.entries({
    audio_base64: "TEXT",
    audio_key: "TEXT",
    audio_mime: "TEXT NOT NULL DEFAULT ''",
    audio_duration_ms: "INTEGER",
    audio_size_bytes: "INTEGER",
    kind: "TEXT NOT NULL DEFAULT ''",
    report_message_id: "TEXT",
    report_author_id: "TEXT",
    report_author_name: "TEXT NOT NULL DEFAULT ''",
    report_body: "TEXT NOT NULL DEFAULT ''",
    report_message_at: "TEXT NOT NULL DEFAULT ''",
    report_status: "TEXT NOT NULL DEFAULT ''",
    reply_to_id: "TEXT NOT NULL DEFAULT ''",
    reply_to_name: "TEXT NOT NULL DEFAULT ''",
    reply_to_body: "TEXT NOT NULL DEFAULT ''",
    report_resolved_at: "TEXT",
    report_resolved_by: "TEXT",
    // Broadcast from Admin team feed (owner order 2026-12-24):
    // one copy in every approved member's private thread,
    // shared broadcast_id so the feed shows it once.
    broadcast_id: "TEXT NOT NULL DEFAULT ''",
    // Flash official message: shown at once on the member's
    // phone (client decides presentation); data support only
    // here -- stored per copy, sent in thread output + push.
    flash: "INTEGER NOT NULL DEFAULT 0",
    // Report category (owner order 2026-12-24): '' public
    // message, 'personal' personal-message report. Personal
    // reports are Owner + personalReports right only.
    report_source: "TEXT NOT NULL DEFAULT ''",
    // Audit of hub actions (warn/mute/...): JSON list shown
    // with the resolver. Resolved/dismissed reports are kept
    // until the Owner deletes them (owner order 2026-12-24).
    report_action_log: "TEXT NOT NULL DEFAULT ''",
  })) {
    if (threadCols.length && !threadCols.some((c) => c.name === name)) {
      try {
        await run(env,
          `ALTER TABLE admin_thread_messages ADD COLUMN ${name} ${def}`);
      } catch (err) {
        if (!/duplicate column/i.test(String(err?.message || err))) throw err;
      }
    }
  }
  // Official-message receipts (owner order 2026-12-25):
  // seen/played for a member's own Admin-team thread copy,
  // so official Message info can show read/played states.
  await run(env, `CREATE TABLE IF NOT EXISTS admin_thread_receipts (
    message_id TEXT NOT NULL,
    user_id TEXT NOT NULL,
    seen_at TEXT,
    played_at TEXT,
    PRIMARY KEY (message_id, user_id)
  )`);
  await run(env, `CREATE INDEX IF NOT EXISTS
    idx_admin_thread_broadcast
    ON admin_thread_messages (broadcast_id, seq)`);
  // One report per member per public message (duplicate reports
  // return the already-reported answer instead of stacking rows).
  await run(env, `CREATE UNIQUE INDEX IF NOT EXISTS
    idx_admin_thread_report_once
    ON admin_thread_messages (user_id, report_message_id)
    WHERE kind = 'report' AND report_message_id IS NOT NULL`);
  // Public chat joins admins for the Admin tag; make sure the
  // identity columns exist before any PUBLIC_SELECT runs.
  await ensureAdminsTable(env);
  // PUBLIC_SELECT also names the presence columns.
  await ensurePresenceColumns(env);
  chatTablesReady = true;
}

/** Server read position for one member + room (0 = none yet). */
export async function getSeenSeq(env, userId, room) {
  if (!userId) return 0;
  try {
    const row = await first(env,
      "SELECT seen_seq FROM chat_seen WHERE user_id = ? AND room = ?",
      userId, room);
    return Number(row?.seen_seq || 0);
  } catch { return 0; }
}

/** Move the read mark forward only; never backwards. */
export async function setSeenSeq(env, userId, room, seq) {
  const value = Math.max(0, Math.floor(Number(seq) || 0));
  if (!userId || !value) return getSeenSeq(env, userId, room);
  await run(env,
    `INSERT INTO chat_seen (user_id, room, seen_seq, updated_at)
     VALUES (?, ?, ?, ?)
     ON CONFLICT(user_id, room) DO UPDATE SET
       seen_seq = MAX(seen_seq, excluded.seen_seq),
       updated_at = excluded.updated_at`,
    userId, room, value, nowIso());
  return getSeenSeq(env, userId, room);
}

export async function getAdminSeenSeq(env, adminId, userId) {
  if (!adminId || !userId) return 0;
  try {
    const row = await first(env,
      `SELECT seen_seq FROM chat_seen_admin
        WHERE admin_id = ? AND user_id = ?`, adminId, userId);
    return Number(row?.seen_seq || 0);
  } catch { return 0; }
}

export async function setAdminSeenSeq(env, adminId, userId, seq) {
  const value = Math.max(0, Math.floor(Number(seq) || 0));
  if (!adminId || !userId || !value) {
    return getAdminSeenSeq(env, adminId, userId);
  }
  await run(env,
    `INSERT INTO chat_seen_admin
       (admin_id, user_id, seen_seq, updated_at)
     VALUES (?, ?, ?, ?)
     ON CONFLICT(admin_id, user_id) DO UPDATE SET
       seen_seq = MAX(seen_seq, excluded.seen_seq),
       updated_at = excluded.updated_at`,
    adminId, userId, value, nowIso());
  return getAdminSeenSeq(env, adminId, userId);
}

/** Member moves their read mark (public app). */
export async function chatSeen(request, env) {
  const { user } = await requireApprovedUser(request, env);
  await ensureChatTables(env);
  const body = await readBody(request, 4096);
  const room = cleanString(pick(body, "room"), 20);
  if (room !== "public" && room !== "adminthread") {
    throw new ApiError(400, "seen_room_invalid",
      "Unknown chat room.");
  }
  await rateLimit(env, `chat-seen:${user.id}`, 240, 3600);
  const seenSeq = await setSeenSeq(env, user.id, room, body.seq);
  return ok({ room, seenSeq });
}

/** Admin moves the read mark: Public chat moves the linked
 *  member account's mark (same person, both apps agree); a
 *  member thread moves this admin's own mark for that thread. */
export async function adminChatSeen(request, env) {
  const admin = await requireChatAdmin(request, env, "read");
  const body = await readBody(request, 4096);
  const room = cleanString(pick(body, "room"), 20);
  await rateLimit(env, `chat-seen-admin:${admin.id}`, 240, 3600);
  if (room === "public") {
    if (!admin.linked_user_id) return ok({ room, seenSeq: 0 });
    const seenSeq = await setSeenSeq(
      env, admin.linked_user_id, "public", body.seq);
    return ok({ room, seenSeq });
  }
  if (room === "thread") {
    const userId = cleanString(pick(body, "userId", "user_id"), 80);
    if (!userId) {
      throw new ApiError(400, "seen_user_required",
        "Which member thread?");
    }
    const seenSeq = await setAdminSeenSeq(
      env, admin.id, userId, body.seq);
    return ok({ room, seenSeq });
  }
  throw new ApiError(400, "seen_room_invalid", "Unknown chat room.");
}

async function isAdminThreadBlocked(env, userId) {
  const row = await first(env,
    "SELECT user_id FROM admin_thread_blocks WHERE user_id = ?", userId);
  return Boolean(row);
}

async function assertAdminThreadNotBlocked(env, userId) {
  if (await isAdminThreadBlocked(env, userId)) {
    throw new ApiError(403, "admin_thread_blocked",
      ADMIN_THREAD_BLOCKED_MESSAGE);
  }
}

async function isMuted(env, userId) {
  const cols = await all(env, "PRAGMA table_info(chat_mutes)");
  if (cols.length && !cols.some((c) => c.name === "mute_until")) {
    await run(env,
      "ALTER TABLE chat_mutes ADD COLUMN mute_until TEXT")
      .catch(() => {});
  }
  const row = await first(env,
    "SELECT mute_until FROM chat_mutes WHERE user_id = ?", userId);
  if (!row) return false;
  if (row.mute_until && row.mute_until <= nowIso()) {
    await run(env, "DELETE FROM chat_mutes WHERE user_id = ?",
      userId).catch(() => {});
    return false;
  }
  return true;
}

export function cleanBody(body) {
  const text = cleanString(pick(body, "body", "text", "message"), CHAT_MAX_LENGTH + 1);
  if (!text) throw new ApiError(400, "message_required", "Write a message first.");
  if (text.length > CHAT_MAX_LENGTH) {
    throw new ApiError(400, "message_too_long",
      `Message is too long. Keep it under ${CHAT_MAX_LENGTH} characters.`);
  }
  return text;
}

function publicOut(row, meId, viewer = "public") {
  const replyToId = row.reply_to_id || "";
  return {
    id: row.id, seq: row.seq, userId: row.user_id,
    name: row.name || "Member", body: row.body,
    adminTag: Boolean(row.admin_tag) || Boolean(row.admin_label),
    adminRole: row.admin_label
      ? (row.admin_label === "Owner" ? "owner" : "admin")
      : row.admin_tag
        ? (row.admin_role === "owner" ? "owner" : "admin") : null,
    hiddenFromUsers: Boolean(row.hidden_from_users),
    adminTagLabel: row.admin_label
      || (row.admin_tag
        ? (row.admin_role === "owner" ? "Owner" : "Admin") : ""),
    // Author presence. Members see the public shape (hidden when
    // the author chose admins/nobody); the BCW Admin public-chat
    // list passes viewer "admin" and always sees it.
    presence: presenceOut(row, row.user_id === meId ? "self" : viewer),
    createdAt: row.created_at, mine: row.user_id === meId,
    muted: Boolean(row.muted),
    // Reply quote snapshot (empty strings when not a reply).
    replyToId,
    replyToName: row.reply_to_name || "",
    replyToBody: row.reply_to_body || "",
    kind: (row.audio_base64 || row.audio_key) ? "voice" : "",
    type: (row.audio_base64 || row.audio_key) ? "voice" : "text",
    hasAudio: Boolean(row.audio_base64 || row.audio_key),
    audioDurationMs: row.audio_duration_ms || 0,
    durationMs: row.audio_duration_ms || 0,
    attachment: attachmentOut(row),
    replyTo: replyToId ? {
      id: replyToId,
      name: row.reply_to_name || "",
      body: row.reply_to_body || "",
    } : null,
  };
}

// admin_tag: owner-confirmed identity link with the Admin tag ON.
// Admin-team thread replies are untouched: they still show only as
// "Admin team" (owner rule 2026-12-18).
const PUBLIC_SELECT = `SELECT m.seq, m.id, m.user_id, m.body, m.created_at,
    m.audio_base64, m.audio_key, m.audio_mime, m.audio_duration_ms,
    m.reply_to_id, m.reply_to_name, m.reply_to_body,
    m.attach_kind, m.attach_name, m.attach_mime, m.attach_size,
    m.attach_duration_ms,
    m.attach_key, m.contact_name, m.contact_phone, m.poll_id,
    m.admin_label, m.hidden_from_users,
    (m.attach_base64 IS NOT NULL AND m.attach_base64 != '')
      AS attach_has_bytes,
    u.name AS name, u.last_seen_at AS last_seen_at,
    u.presence_visibility AS presence_visibility,
    u.presence_state AS presence_state,
    (mu.user_id IS NOT NULL) AS muted,
    (a.id IS NOT NULL) AS admin_tag, a.role AS admin_role
  FROM chat_messages m
  JOIN users u ON u.id = m.user_id
  LEFT JOIN chat_mutes mu ON mu.user_id = m.user_id
  LEFT JOIN admins a ON a.linked_user_id = m.user_id
    AND a.status = 'active' AND a.show_admin_tag = 1
    AND a.identity_confirmed_at IS NOT NULL
    AND u.email_verified_at IS NOT NULL
  WHERE m.deleted_at IS NULL`;

// ---------- Public chat (approved users) ----------


/** Touch + count people with Public chat open now. Privacy:
 *  members who chose presence visibility admins/nobody are not
 *  counted for ordinary members (their choice is respected);
 *  they still count for themselves and for Admin-tagged
 *  members, matching the presence rules. */
async function publicChatOnlineCount(env, user) {
  const now = nowIso();
  try {
    await run(env,
      `INSERT INTO public_chat_presence (user_id, last_seen_at)
       VALUES (?, ?)
       ON CONFLICT(user_id) DO UPDATE SET
         last_seen_at = excluded.last_seen_at`, user.id, now);
  } catch { /* count is best-effort */ }
  const cutoff = new Date(Date.now() - 30_000).toISOString();
  const role = await linkedAdminRole(env, user);
  const row = await first(env,
    `SELECT COUNT(*) AS n FROM public_chat_presence p
      JOIN users u ON u.id = p.user_id
      WHERE p.last_seen_at >= ? AND u.status = 'approved'
        AND (? = 1 OR p.user_id = ?
          OR COALESCE(u.presence_visibility, 'everyone')
             = 'everyone')`,
    cutoff, role ? 1 : 0, user.id);
  return Number(row?.n || 0);
}

export async function publicChatList(request, env, url) {
  const { user } = await requireApprovedUser(request, env);
  await assertFeatureOn(env, "public-chat", "Public chat", user.id);
  await ensureChatTables(env);
  await cleanupOldAttachments(env, "chat_messages");
  await ensureAdminsTable(env);
  const after = Number.parseInt(url.searchParams.get("after") || "", 10);
  const before = Number.parseInt(url.searchParams.get("before") || "", 10);
  let rows;
  if (Number.isFinite(after) && after > 0) {
    rows = await all(env, `${PUBLIC_SELECT} AND COALESCE(m.hidden_from_users,0) = 0 AND m.seq > ? ORDER BY m.seq ASC LIMIT 100`, after);
  } else if (Number.isFinite(before) && before > 0) {
    rows = await all(env, `${PUBLIC_SELECT} AND COALESCE(m.hidden_from_users,0) = 0 AND m.seq < ? ORDER BY m.seq DESC LIMIT ?`, before, PAGE);
    rows.reverse();
  } else {
    rows = await all(env, `${PUBLIC_SELECT} AND COALESCE(m.hidden_from_users,0) = 0 ORDER BY m.seq DESC LIMIT ?`, PAGE);
    rows.reverse();
  }
  let hasOlder = false;
  if (rows.length) {
    const older = await first(env,
      "SELECT seq FROM chat_messages WHERE deleted_at IS NULL AND seq < ? LIMIT 1", rows[0].seq);
    hasOlder = Boolean(older);
  }
  return ok({
    messages: rows.map((r) => publicOut(r, user.id)),
    muted: await isMuted(env, user.id),
    hasOlder,
    maxLength: CHAT_MAX_LENGTH,
    seenSeq: await getSeenSeq(env, user.id, "public"),
    onlineInChat: await publicChatOnlineCount(env, user),
  });
}

export async function publicChatSend(request, env, ctx) {
  const { user } = await requireApprovedUser(request, env);
  await ensureChatTables(env);
  const [, muted] = await Promise.all([
    assertFeatureOn(env, "public-chat", "Public chat", user.id),
    isMuted(env, user.id),
    rateLimit(env, `chat-public:${user.id}`, 15, 60),
  ]);
  if (muted) {
    throw new ApiError(403, "chat_muted",
      "You are muted in public chat by the admin team. You can "
      + "still message the admin team. آپ Public chat میں خاموش "
      + "کر دیے گئے ہیں، مگر ایڈمن ٹیم کو پیغام بھیج سکتے ہیں۔");
  }
  const body = await readBody(request, 8192);
  const text = cleanBody(body);
  // Extra controls: member posting / links can be paused without
  // an update. Owner/Admin-tagged members are never trapped.
  if (!(await linkedAdminRole(env, user))) {
    const controls = await getExtraControls(env);
    if (!controls.publicChatPostingOpen) {
      await assertExtraControlOpen(env, "publicChatPostingOpen");
    }
    if (!controls.publicChatLinksOpen
        && /(?:https?:\/\/|www\.)\S+/i.test(text)) {
      await assertExtraControlOpen(env, "publicChatLinksOpen");
    }
  }
  // Optional reply: the target must be a live public message; its
  // author name and text are snapshotted onto the reply.
  const replyToId = cleanString(
    pick(body, "replyToId", "reply_to_id", "replyTo"), 100);
  let replyToName = "", replyToBody = "";
  if (replyToId) {
    const target = await first(env,
      `SELECT m.id, m.body, u.name AS name FROM chat_messages m
       JOIN users u ON u.id = m.user_id
       WHERE m.id = ? AND m.deleted_at IS NULL`, replyToId);
    if (!target) {
      throw new ApiError(400, "reply_not_found",
        "The message you are replying to was not found. "
        + "Cancel the reply and send your message again.");
    }
    replyToName = target.name || "Member";
    replyToBody = String(target.body || "").slice(0, 300);
  }
  const id = crypto.randomUUID();
  const now = nowIso();
  const inserted = await first(env,
    `INSERT INTO chat_messages
       (id, user_id, body, created_at, reply_to_id, reply_to_name,
        reply_to_body)
     VALUES (?, ?, ?, ?, ?, ?, ?) RETURNING seq`,
    id, user.id, text, now, replyToId || null, replyToName, replyToBody);
  // Push to other approved members (publicChat preference, default
  // on), grouped as "Public chat" with "Name: message" lines.
  await schedulePush(ctx, notifyPublicChat(env,
    { sender: user, text, messageId: id }));
  return ok({ message: {
    id, seq: inserted?.seq || 0, userId: user.id, name: user.name,
    body: text, createdAt: now, mine: true, muted: false, presence: presenceOut(user, "self"),
    replyToId, replyToName, replyToBody,
  } }, 201);
}


async function linkedAdminRole(env, user) {
  if (!user?.id || !user.email_verified_at) return null;
  const row = await first(env,
    `SELECT a.role AS role FROM admins a
     JOIN users u ON u.id = a.linked_user_id
     WHERE a.linked_user_id = ? AND a.status = 'active'
       AND a.identity_confirmed_at IS NOT NULL
       AND u.email_verified_at IS NOT NULL`, user.id);
  return row ? (row.role === "owner" ? "owner" : "admin") : null;
}

/** Public chat voice note: Owner/Admin-tagged only, server-enforced. */
export async function publicChatVoiceSend(request, env, ctx) {
  const { user } = await requireApprovedUser(request, env);
  await ensureChatTables(env);
  const role = await linkedAdminRole(env, user);
  // Member Permissions: Always On lets this one member send
  // public-chat voice while it is closed for members; Always
  // Off closes it for them even if they are Admin-tagged
  // (the Owner is never excluded).
  const voiceOverride = await memberFeatureOverride(
    env, "public-chat-voice", user.id);
  const voiceAllowed = role === "owner"
    || voiceOverride === "always-on"
    || (voiceOverride !== "always-off" && (Boolean(role)
      || await featureAllowedForUser(
        env, "public-chat-voice", user.id)));
  if (!voiceAllowed) {
    throw new ApiError(403, "public_voice_admin_only",
      "Voice messages in Public chat are only for the Owner "
      + "and Admin team. Members can write text here, and send "
      + "voice notes in Message Admin team.");
  }
  const [, muted, voice] = await Promise.all([
    assertFeatureOn(env, "public-chat", "Public chat", user.id),
    isMuted(env, user.id),
    readVoiceUpload(request, true),
    rateLimit(env, `chat-public-voice:${user.id}`, 15, 60),
  ]);
  if (muted) {
    throw new ApiError(403, "chat_muted",
      "You are muted in public chat by the admin team.");
  }
  if (!role) await assertExtraControlOpen(env, "publicChatPostingOpen");
  const id = crypto.randomUUID();
  const now = nowIso();
  const stored = await storeVoiceAudio(env, id, voice);
  const inserted = await first(env,
    `INSERT INTO chat_messages
       (id, user_id, body, created_at, audio_base64, audio_key,
        audio_mime, audio_duration_ms, audio_size_bytes)
     VALUES (?, ?, '', ?, ?, ?, ?, ?, ?) RETURNING seq`,
    id, user.id, now, stored.base64, stored.key, voice.mime,
    voice.durationMs, voice.sizeBytes);
  await schedulePush(ctx, notifyPublicChat(env,
    { sender: user, text: "Voice note", messageId: id }));
  return ok({ message: {
    id, seq: inserted?.seq || 0, userId: user.id, name: user.name,
    body: "", kind: "voice", type: "voice", hasAudio: true,
    audioDurationMs: voice.durationMs,
    durationMs: voice.durationMs, createdAt: now, mine: true,
    adminTag: true, adminRole: role,
    adminTagLabel: role === "owner" ? "Owner" : "Admin",
  } }, 201);
}

export async function publicChatVoiceAudio(request, env, messageId) {
  const { user } = await requireApprovedUser(request, env);
  await ensureChatTables(env);
  const row = await first(env,
    `SELECT id, audio_base64, audio_key, audio_mime,
       audio_duration_ms, audio_size_bytes
     FROM chat_messages
     WHERE id = ? AND deleted_at IS NULL
       AND ((audio_base64 IS NOT NULL AND audio_base64 != '')
         OR (audio_key IS NOT NULL AND audio_key != ''))`,
    messageId);
  if (!row) {
    throw new ApiError(404, "voice_not_found", "Voice note not found.");
  }
  return audioOut(env, row);
}



/** Read one Attach upload (file bytes + headers, or contact JSON)
 *  into attachment columns. The file keeps the exact name it had
 *  on the sender's phone (path/control characters stripped). */
async function readAttachCols(request, env, id, privileged,
    dailyUserId) {
  const type = (request.headers.get("content-type") || "")
    .toLowerCase();
  let caption = "";
  if (type.includes("application/json")) {
    const body = await readBody(request, 8192);
    const contact = cleanContact(body);
    caption = cleanString(pick(body, "caption", "body"), 1001);
    if (caption.length > CHAT_MAX_LENGTH) {
      throw new ApiError(400, "message_too_long",
        `Caption is too long. Keep it under ${CHAT_MAX_LENGTH} characters.`);
    }
    return { caption, cols: {
      attach_kind: "contact", attach_name: "", attach_mime: "",
      attach_size: null, attach_duration_ms: null,
      attach_key: null, attach_base64: null,
      contact_name: contact.name, contact_phone: contact.phone,
    } };
  }
  const bytes = new Uint8Array(await request.arrayBuffer());
  assertAttachSize(bytes.length, privileged);
  let fileName = "";
  try {
    fileName = decodeURIComponent(
      request.headers.get("x-bcw-file-name") || "");
  } catch { fileName = ""; }
  try {
    caption = cleanString(decodeURIComponent(
      request.headers.get("x-bcw-caption") || ""), 1001);
  } catch { caption = ""; }
  if (caption.length > CHAT_MAX_LENGTH) {
    throw new ApiError(400, "message_too_long",
      `Caption is too long. Keep it under ${CHAT_MAX_LENGTH} characters.`);
  }
  const valid = validateAttachment(fileName, bytes,
      request.headers.get("x-bcw-as-document") === "1");
  if (dailyUserId) {
    await assertAndCountAttachDaily(env, dailyUserId,
      bytes.length, privileged);
  }
  const stored = await storeAttachment(env, id, bytes, valid.mime);
  return { caption, cols: {
    attach_kind: valid.kind, attach_name: valid.name,
    attach_mime: valid.mime, attach_size: bytes.length,
    attach_duration_ms: attachDurationFromRequest(request),
    attach_key: stored.key, attach_base64: stored.base64,
    contact_name: "", contact_phone: "",
  } };
}

const ATTACH_INSERT_COLS = "attach_kind, attach_name, attach_mime,"
  + " attach_size, attach_duration_ms, attach_key, attach_base64,"
  + " contact_name, contact_phone";
function attachInsertValues(cols) {
  return [cols.attach_kind, cols.attach_name, cols.attach_mime,
    cols.attach_size, cols.attach_duration_ms ?? null,
    cols.attach_key, cols.attach_base64,
    cols.contact_name, cols.contact_phone];
}

/** Attach in Message Admin team (member side). Same feature
 *  control, limits and file-name rule as Public chat. */
export async function adminThreadAttachSend(request, env, ctx) {
  const { user } = await requireApprovedUser(request, env);
  await ensureChatTables(env);
  const role = await linkedAdminRole(env, user);
  await Promise.all([
    assertFeatureOn(env, "message-admin-team",
      "Message Admin team", user.id),
    assertAdminThreadNotBlocked(env, user.id),
    assertAttachmentsAllowed(env, user.id, Boolean(role),
      "chat-files-adminteam", role || ""),
    rateLimit(env, `chat-admin-thread-attach:${user.id}`, 15, 60),
  ]);
  const id = crypto.randomUUID(); const now = nowIso();
  const { caption, cols } = await readAttachCols(request, env, id,
    Boolean(role), user.id);
  const inserted = await first(env,
    `INSERT INTO admin_thread_messages
       (id, user_id, sender_type, sender_name, body, created_at,
        read_by_user_at, ${ATTACH_INSERT_COLS})
     VALUES (?, ?, 'user', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
     RETURNING seq`,
    id, user.id, user.name, caption, now, now,
    ...attachInsertValues(cols));
  const summary = attachmentSummary(cols);
  await markThreadReadByUser(env, user.id);
  await schedulePush(ctx, notifyAdminThreadFromUser(env,
    { user, text: summary || "Attachment", messageId: id }));
  return ok({ message: threadOut({
    seq: inserted?.seq || 0, id, user_id: user.id,
    sender_type: "user", sender_name: user.name, body: caption,
    created_at: now, ...cols,
    attach_has_bytes: Boolean(cols.attach_base64),
  }) }, 201);
}

/** Download an attachment from my own Message Admin team thread. */
export async function adminThreadAttachDownload(request, env,
    messageId) {
  const { user } = await requireApprovedUser(request, env);
  await ensureChatTables(env);
  const row = await first(env,
    `SELECT attach_kind, attach_name, attach_mime, attach_size,
       attach_duration_ms,
       attach_key, attach_base64, contact_name, contact_phone
     FROM admin_thread_messages
     WHERE id = ? AND user_id = ?
       AND attach_kind != '' AND attach_kind != 'contact'`,
    messageId, user.id);
  if (!row) {
    throw new ApiError(404, "attachment_not_found",
      "This file was not found.");
  }
  return attachmentDownload(env, row, request);
}

/** Attach reply from BCW Admin into a member's thread. */
export async function adminChatAttachReply(request, env, userId,
    ctx) {
  const admin = await requireChatAdmin(request, env, "reply");
  await ensureChatTables(env);
  const target = await getUserById(env, userId);
  if (!target) throw new ApiError(404, "user_not_found", "User not found.");
  // Message Admin team files govern the Admin team too (owner
  // order 2026-12-22); only the Owner passes while Off/Hidden.
  await assertAttachmentsAllowed(env, admin.linked_user_id || null,
    true, "chat-files-adminteam", admin.role || "");
  await rateLimit(env, `chat-admin-attach:${admin.id}`, 30, 60);
  const id = crypto.randomUUID(); const now = nowIso();
  const { caption, cols } = await readAttachCols(request, env, id,
    true, null);
  const inserted = await first(env,
    `INSERT INTO admin_thread_messages
       (id, user_id, sender_type, sender_admin_id, sender_name,
        body, created_at, read_by_admin_at, ${ATTACH_INSERT_COLS})
     VALUES (?, ?, 'admin', ?, 'Admin team', ?, ?, ?,
             ?, ?, ?, ?, ?, ?, ?, ?, ?)
     RETURNING seq`,
    id, userId, admin.id, caption, now, now,
    ...attachInsertValues(cols));
  const summary = attachmentSummary(cols);
  await markThreadReadByAdmin(env, userId);
  await schedulePush(ctx, notifyAdminReplyToUser(env, {
    userId, adminRole: admin.role,
    text: summary || "Attachment", messageId: id,
  }));
  return ok({ message: threadOut({
    seq: inserted?.seq || 0, id, user_id: userId,
    sender_type: "admin", sender_admin_role: admin.role,
    body: caption, created_at: now, ...cols,
    attach_has_bytes: Boolean(cols.attach_base64),
  }) }, 201);
}

/** Download a thread attachment from BCW Admin (reply right). */
export async function adminChatAttachDownload(request, env,
    userId, messageId) {
  await requireChatAdmin(request, env, "reply");
  await ensureChatTables(env);
  const row = await first(env,
    `SELECT attach_kind, attach_name, attach_mime, attach_size,
       attach_duration_ms,
       attach_key, attach_base64, contact_name, contact_phone
     FROM admin_thread_messages
     WHERE id = ? AND user_id = ?
       AND attach_kind != '' AND attach_kind != 'contact'`,
    messageId, userId);
  if (!row) {
    throw new ApiError(404, "attachment_not_found",
      "This file was not found.");
  }
  return attachmentDownload(env, row, request);
}

/** Public chat Search (More options > Search): a word, sentence
 *  or name finds messages and attached files by their real file
 *  name. Exact text anywhere in the message, sender name, file
 *  name or contact name; newest first, capped. */
export async function publicChatSearch(request, env, url) {
  const { user } = await requireApprovedUser(request, env);
  await ensureChatTables(env);
  await assertFeatureOn(env, "public-chat", "Public chat", user.id);
  const q = cleanString(url.searchParams.get("q") || "", 200)
    .trim();
  if (q.length < 2) {
    throw new ApiError(400, "search_too_short",
      "Write at least two letters to search.");
  }
  const like = "%" + q.replace(/[%_\\]/g, "\\$&") + "%";
  const rows = await all(env,
    `${PUBLIC_SELECT}
       AND COALESCE(m.hidden_from_users,0) = 0
       AND (m.body LIKE ? ESCAPE '\\'
         OR u.name LIKE ? ESCAPE '\\'
         OR m.attach_name LIKE ? ESCAPE '\\'
         OR m.contact_name LIKE ? ESCAPE '\\')
     ORDER BY m.seq DESC LIMIT 50`,
    like, like, like, like);
  return ok({
    query: q,
    messages: rows.map((row) => publicOut(row, user.id)),
  });
}

/** Public chat attachment (owner 2026-12-21): document / photo /
 *  video / audio file as raw bytes with x-bcw-file-name and an
 *  optional x-bcw-caption header, or a chosen contact as JSON.
 *  Feature control + tester toggle, mute, type, size and daily
 *  limits are all enforced in attachments.js / here. */
export async function publicChatAttachSend(request, env, ctx) {
  const { user } = await requireApprovedUser(request, env);
  await ensureChatTables(env);
  const role = await linkedAdminRole(env, user);
  const [, muted] = await Promise.all([
    assertFeatureOn(env, "public-chat", "Public chat", user.id),
    isMuted(env, user.id),
    assertAttachmentsAllowed(env, user.id, Boolean(role),
      "chat-files-public", role || ""),
    rateLimit(env, `chat-public-attach:${user.id}`, 15, 60),
  ]);
  if (muted) {
    throw new ApiError(403, "chat_muted",
      "You are muted in public chat by the admin team. You can "
      + "still message the admin team.");
  }
  if (!role) await assertExtraControlOpen(env, "publicChatPostingOpen");
  const type = (request.headers.get("content-type") || "")
    .toLowerCase();
  const id = crypto.randomUUID();
  const now = nowIso();
  let caption = "";
  let cols;
  if (type.includes("application/json")) {
    const body = await readBody(request, 8192);
    const contact = cleanContact(body);
    caption = cleanString(pick(body, "caption", "body"), 1001);
    if (caption.length > CHAT_MAX_LENGTH) {
      throw new ApiError(400, "message_too_long",
        `Caption is too long. Keep it under ${CHAT_MAX_LENGTH} characters.`);
    }
    cols = {
      attach_kind: "contact", attach_name: "", attach_mime: "",
      attach_size: null, attach_duration_ms: null,
      attach_key: null, attach_base64: null,
      contact_name: contact.name, contact_phone: contact.phone,
    };
  } else {
    const bytes = new Uint8Array(await request.arrayBuffer());
    assertAttachSize(bytes.length, Boolean(role));
    let fileName = "";
    try {
      fileName = decodeURIComponent(
        request.headers.get("x-bcw-file-name") || "");
    } catch { fileName = ""; }
    try {
      caption = cleanString(decodeURIComponent(
        request.headers.get("x-bcw-caption") || ""), 1001);
    } catch { caption = ""; }
    if (caption.length > CHAT_MAX_LENGTH) {
      throw new ApiError(400, "message_too_long",
        `Caption is too long. Keep it under ${CHAT_MAX_LENGTH} characters.`);
    }
    const valid = validateAttachment(fileName, bytes,
      request.headers.get("x-bcw-as-document") === "1");
    await assertAndCountAttachDaily(env, user.id, bytes.length,
      Boolean(role));
    const stored = await storeAttachment(env, id, bytes, valid.mime);
    cols = {
      attach_kind: valid.kind, attach_name: valid.name,
      attach_mime: valid.mime, attach_size: bytes.length,
      attach_duration_ms: attachDurationFromRequest(request),
      attach_key: stored.key, attach_base64: stored.base64,
      contact_name: "", contact_phone: "",
    };
  }
  const inserted = await first(env,
    `INSERT INTO chat_messages
       (id, user_id, body, created_at, attach_kind, attach_name,
        attach_mime, attach_size, attach_duration_ms, attach_key,
        attach_base64, contact_name, contact_phone)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) RETURNING seq`,
    id, user.id, caption, now, cols.attach_kind, cols.attach_name,
    cols.attach_mime, cols.attach_size,
    cols.attach_duration_ms ?? null, cols.attach_key,
    cols.attach_base64, cols.contact_name, cols.contact_phone);
  const summary = attachmentSummary(cols);
  await schedulePush(ctx, notifyPublicChat(env,
    { sender: user, text: summary || "Attachment", messageId: id }));
  return ok({ message: {
    id, seq: inserted?.seq || 0, userId: user.id, name: user.name,
    body: caption, createdAt: now, mine: true, muted: false,
    attachment: attachmentOut(cols),
    adminTag: Boolean(role), adminRole: role,
    adminTagLabel: role === "owner" ? "Owner"
      : role === "admin" ? "Admin" : "",
  } }, 201);
}


/** Public chat poll (More options > Create poll): creates the poll and its
 *  chat message. Same feature/mute gates as attachments. */
export async function publicChatPollSend(request, env, ctx) {
  const { user } = await requireApprovedUser(request, env);
  await ensureChatTables(env);
  const role = await linkedAdminRole(env, user);
  const [, muted] = await Promise.all([
    assertFeatureOn(env, "public-chat", "Public chat", user.id),
    isMuted(env, user.id),
    assertPollsAllowed(env, user.id, Boolean(role)),
    rateLimit(env, `chat-public-poll:${user.id}`, 10, 3600),
  ]);
  if (muted) {
    throw new ApiError(403, "chat_muted",
      "You are muted in public chat by the admin team.");
  }
  if (!role) await assertExtraControlOpen(env, "publicChatPostingOpen");
  const input = cleanPollInput(await readBody(request, 8192));
  const poll = await createPollRows(env, "public", user.id,
    user.name, input);
  const id = crypto.randomUUID();
  const now = nowIso();
  const inserted = await first(env,
    `INSERT INTO chat_messages
       (id, user_id, body, created_at, attach_kind, attach_name,
        poll_id)
     VALUES (?, ?, ?, ?, 'poll', ?, ?) RETURNING seq`,
    id, user.id, input.description, now, input.title, poll.id);
  await linkPollMessage(env, poll.id, id);
  // Poll creation has its own sound/notification (owner
  // 2026-12-21), separate from ordinary public-chat messages,
  // and honours the View polls notification On/Off choice.
  await sweepExpiredPolls(env, ctx);
  await notifyPollCreated(env, ctx,
    { id: poll.id, title: input.title }, user);
  return ok({
    message: {
      id, seq: inserted?.seq || 0, userId: user.id,
      name: user.name, body: input.description, createdAt: now,
      mine: true, muted: false,
      attachment: { kind: "poll", pollId: poll.id,
        name: input.title },
      adminTag: Boolean(role), adminRole: role,
      adminTagLabel: role === "owner" ? "Owner"
        : role === "admin" ? "Admin" : "",
    },
    poll: await pollOut(env,
      await first(env, "SELECT * FROM polls WHERE id = ?", poll.id),
      user.id),
  }, 201);
}

/** Admin app: voice audio of one public-chat message.
 *  (Admin Public Chat Play; route added 2026-12-22 bundle.) */
export async function adminPublicChatVoiceAudio(request, env,
    messageId) {
  await requireChatAdmin(request, env, "read");
  await ensureChatTables(env);
  const row = await first(env,
    `SELECT id, audio_base64, audio_key, audio_mime,
       audio_duration_ms, audio_size_bytes
     FROM chat_messages
     WHERE id = ? AND deleted_at IS NULL
       AND ((audio_base64 IS NOT NULL AND audio_base64 != '')
         OR (audio_key IS NOT NULL AND audio_key != ''))`,
    messageId);
  if (!row) {
    throw new ApiError(404, "voice_not_found", "Voice note not found.");
  }
  return audioOut(env, row);
}

/** Admin app: download one public-chat attachment. */
export async function adminPublicChatAttachDownload(request, env,
    messageId) {
  await requireChatAdmin(request, env, "read");
  await ensureChatTables(env);
  const row = await first(env,
    `SELECT attach_kind, attach_name, attach_mime, attach_size,
       attach_duration_ms,
       attach_key, attach_base64, contact_name, contact_phone
     FROM chat_messages
     WHERE id = ? AND deleted_at IS NULL
       AND attach_kind != '' AND attach_kind != 'contact'`,
    messageId);
  if (!row) {
    throw new ApiError(404, "attachment_not_found",
      "This file was not found.");
  }
  return attachmentDownload(env, row, request);
}

/** Download one public-chat attachment (approved members). */
export async function publicChatAttachDownload(request, env, messageId) {
  await requireApprovedUser(request, env);
  await ensureChatTables(env);
  const row = await first(env,
    `SELECT attach_kind, attach_name, attach_mime, attach_size,
       attach_duration_ms,
       attach_key, attach_base64, contact_name, contact_phone
     FROM chat_messages
     WHERE id = ? AND deleted_at IS NULL
       AND attach_kind != '' AND attach_kind != 'contact'`,
    messageId);
  if (!row) {
    throw new ApiError(404, "attachment_not_found",
      "This file was not found.");
  }
  return attachmentDownload(env, row, request);
}

// ---------- Report a public message to the admin team ----------

/** "17 Dec 2026, 3:49 pm Pakistan time" for the report snapshot. */
function pakistanDateTime(iso) {
  const d = new Date(iso || "");
  if (Number.isNaN(d.getTime())) return "";
  try {
    const parts = new Intl.DateTimeFormat("en-GB", {
      timeZone: "Asia/Karachi", day: "numeric", month: "short",
      year: "numeric", hour: "numeric", minute: "2-digit",
      hour12: true,
    }).formatToParts(d);
    const get = (type) =>
      parts.find((x) => x.type === type)?.value || "";
    return `${get("day")} ${get("month")} ${get("year")}, `
      + `${get("hour")}:${get("minute")} `
      + `${get("dayPeriod").toLowerCase()} Pakistan time`;
  } catch {
    return "";
  }
}

/**
 * Report one public message. Lands in the reporter's own Message
 * Admin team thread as a kind='report' message: quoted snapshot of
 * the reported message + author, the reason, and an optional voice
 * attachment. Deliberately NO public-chat mute check, NO
 * admin-thread block check and NO feature toggle check: a muted or
 * thread-blocked member can still report abuse. Only a blocked
 * account is rejected (requireApprovedUser). One report per member
 * per message; REPORT_HOURLY_MAX per hour; a voice attachment
 * counts toward the same daily voice cap as thread voice notes.
 * At least one of a written reason / a voice note is required.
 */
export async function publicChatReport(request, env, messageId, ctx) {
  const { user } = await requireApprovedUser(request, env);
  await ensureChatTables(env);
  const target = await first(env,
    `SELECT m.id, m.user_id, m.body, m.created_at, u.name AS name,
       m.attach_kind, m.attach_name, m.attach_mime, m.attach_size,
    m.attach_duration_ms,
       m.attach_key, m.contact_name, m.contact_phone, m.poll_id,
       (m.attach_base64 IS NOT NULL AND m.attach_base64 != '')
         AS attach_has_bytes
     FROM chat_messages m JOIN users u ON u.id = m.user_id
     WHERE m.id = ?`, messageId);
  if (!target) {
    throw new ApiError(404, "report_message_not_found",
      "That message is no longer available. It may already have "
      + "been removed by the admin team. یہ پیغام اب موجود نہیں۔ "
      + "ممکن ہے ایڈمن ٹیم نے اسے پہلے ہی ہٹا دیا ہو۔");
  }
  if (target.user_id === user.id) {
    throw new ApiError(400, "report_own_message",
      "You cannot report your own message. Long press it and "
      + "choose Delete for me if you do not want to see it. "
      + "آپ اپنے پیغام کی رپورٹ نہیں کر سکتے۔");
  }
  const already = await first(env,
    `SELECT id FROM admin_thread_messages
     WHERE user_id = ? AND kind = 'report' AND report_message_id = ?
     LIMIT 1`, user.id, messageId);
  if (already) {
    return ok({
      reported: true, alreadyReported: true,
      message: "You already reported this message. The admin team "
        + "can see your report in Message Admin team. آپ اس پیغام "
        + "کی رپورٹ پہلے ہی کر چکے ہیں۔",
    });
  }
  const unlimited = Boolean(await linkedAdminRole(env, user));
  const body = await readBody(request,
    unlimited ? 24_000_000 : 1_700_000);
  const reason = cleanString(
    pick(body, "reason", "body", "text", "message"),
    CHAT_MAX_LENGTH + 1);
  if (reason.length > CHAT_MAX_LENGTH) {
    throw new ApiError(400, "message_too_long",
      `Reason is too long. Keep it under ${CHAT_MAX_LENGTH} characters.`);
  }
  const hasVoice = Boolean(String(
    pick(body, "audioBase64", "audio_base64", "audio") ?? "").trim());
  if (!reason && !hasVoice) {
    throw new ApiError(400, "report_reason_required",
      "Write a reason or record a voice note first, then tap "
      + "Send report to admin team. پہلے وجہ لکھیں یا وائس نوٹ "
      + "ریکارڈ کریں، پھر Send report to admin team پر ٹیپ کریں۔");
  }
  // Reuse the voice-note validation (format, 2 minutes, about
  // 1 MB); the reason rides along as its caption.
  const voice = hasVoice
    ? cleanVoice({ ...body, body: reason }, unlimited) : null;
  await rateLimit(env, `chat-report:${user.id}`,
    REPORT_HOURLY_MAX, 3600);
  if (voice && !unlimited) {
    await assertVoiceDailyLimit(env, user.id, voice.sizeBytes);
  }
  const authorName = target.name || "Member";
  const when = pakistanDateTime(target.created_at);
  const attachNote = attachmentSummary(target);
  const reportText = "Message report. Reported message by "
    + authorName + (when ? ", " + when : "") + ": \""
    + String(target.body || "")
    + (attachNote ? " [" + attachNote + "]" : "")
    + "\" Reason: "
    + (reason || "given in the attached voice note.")
    + (voice && reason ? " Voice note attached." : "");
  const id = crypto.randomUUID();
  const now = nowIso();
  const stored = voice ? await storeVoiceAudio(env, id, voice)
    : { key: null, base64: null };
  try {
    await run(env,
      `INSERT INTO admin_thread_messages
         (id, user_id, sender_type, sender_name, body, created_at,
          read_by_user_at, kind, report_message_id, report_author_id,
          report_author_name, report_body, report_message_at,
          audio_base64, audio_key, audio_mime, audio_duration_ms,
          audio_size_bytes)
       VALUES (?, ?, 'user', ?, ?, ?, ?, 'report', ?, ?, ?, ?, ?,
         ?, ?, ?, ?, ?)`,
      id, user.id, user.name, reportText, now, now, target.id,
      target.user_id, authorName, String(target.body || ""),
      target.created_at || "",
      stored.base64, stored.key,
      voice ? voice.mime : "",
      voice ? voice.durationMs : null,
      voice ? voice.sizeBytes : null);
  } catch (err) {
    // Concurrent duplicate: the unique report index caught it.
    if (/unique|constraint/i.test(String(err?.message || err))) {
      return ok({
        reported: true, alreadyReported: true,
        message: "You already reported this message. The admin "
          + "team can see your report in Message Admin team. آپ اس "
          + "پیغام کی رپورٹ پہلے ہی کر چکے ہیں۔",
      });
    }
    throw err;
  }
  await logSecurityEvent(env, "message_reported", target.id, "",
    user.id);
  await schedulePush(ctx, notifyMessageReport(env, {
    reporter: user, authorName, reason, voice: Boolean(voice),
  }));
  const row = await first(env,
    `SELECT ${THREAD_COLS} FROM admin_thread_messages WHERE id = ?`,
    id);
  return ok({
    reported: true, alreadyReported: false,
    message: "Report sent to the admin team. You can see it in "
      + "Message Admin team, and their reply will appear there. "
      + "رپورٹ ایڈمن ٹیم کو بھیج دی گئی ہے۔ یہ آپ کے Message "
      + "Admin team میں نظر آئے گی۔",
    report: threadOut(row),
  }, 201);
}

// ---------- Private thread with the admin team (approved users) ----------

// List selects never carry the base64 audio itself.
const THREAD_COLS = "seq, id, user_id, sender_type, sender_admin_id, "
  + "sender_name, body, created_at, read_by_admin_at, read_by_user_at, "
  + "(SELECT role FROM admins WHERE id = sender_admin_id) "
  + "AS sender_admin_role, "
  + "audio_mime, audio_duration_ms, audio_size_bytes, "
  + "kind, report_status, report_source, report_message_id, report_author_id, report_author_name, "
  + "reply_to_id, reply_to_name, reply_to_body, broadcast_id, flash, "
  + "report_body, report_message_at, "
  + "attach_kind, attach_name, attach_mime, attach_size, "
  + "attach_duration_ms, "
  + "attach_key, contact_name, contact_phone, "
  + "(attach_base64 IS NOT NULL AND attach_base64 != '') "
  + "AS attach_has_bytes, "
  + "((audio_base64 IS NOT NULL AND audio_base64 != '') OR (audio_key IS NOT NULL AND audio_key != '')) AS has_audio";

function threadOut(row) {
  const hasAudio = Boolean(row.has_audio)
    || Boolean(row.audio_base64);
  return {
    id: row.id, seq: row.seq, senderType: row.sender_type,
    // Owner rule 2026-12-18: the owner's own replies show "Owner";
    // every other admin reply shows only "Admin team" (never a name).
    // Broadcast label (owner order 2026-12-24): members see
    // "Official message from BCW", never a personal name.
    // A per-member reply shows only Owner or Admin team.
    senderLabel: row.sender_type === "admin"
      ? (row.broadcast_id ? "Official message from BCW"
        : row.sender_admin_role === "owner" ? "Owner"
        : "Admin team")
      : (row.sender_name || ""),
    senderName: row.sender_type === "admin"
      ? (row.broadcast_id ? "Official message from BCW"
        : row.sender_admin_role === "owner" ? "Owner"
        : "Admin team")
      : (row.sender_name || ""),
    body: row.body, createdAt: row.created_at,
    type: hasAudio ? "voice" : "text",
    hasAudio,
    audioMime: row.audio_mime || "",
    audioDurationMs: row.audio_duration_ms || 0,
    durationMs: row.audio_duration_ms || 0,
    audioSizeBytes: row.audio_size_bytes || 0,
    // Message report snapshot (kind '' / isReport false normally).
    // The readable report text is in body; these fields carry the
    // quoted original separately for any client that wants it.
    kind: row.kind || "",
    broadcast: Boolean(row.broadcast_id),
    broadcastId: row.broadcast_id || "",
    flash: Boolean(row.flash),
    isReport: row.kind === "report",
    reportMessageId: row.report_message_id || "",
    reportAuthorId: row.report_author_id || "",
    reportAuthorName: row.report_author_name || "",
    reportBody: row.report_body || "",
    reportMessageAt: row.report_message_at || "",
    // Reporter-facing status: sent until an admin opens the
    // thread, then seen (a seen message + push also go out).
    reportStatus: row.kind === "report"
      ? (row.report_status === "resolved" ? "resolved"
        : row.read_by_admin_at ? "seen" : "sent") : "",
    replyToId: row.reply_to_id || "",
    replyToName: row.reply_to_name || "",
    replyToBody: row.reply_to_body || "",
    attachment: attachmentOut(row),
    reportSeenAt: row.kind === "report"
      ? (row.read_by_admin_at || null) : null,
  };
}

/** Personal-message reports: Owner + personalReports only. */
export function canSeePersonalReports(admin) {
  return Boolean(admin) && (admin.role === "owner"
    || hasPermission(admin, "personalReports"));
}
function isPersonalReport(row) {
  return row && row.kind === "report"
    && row.report_source === "personal";
}

/** Unread message reports for the admin team (notification kind). */
export async function unreadReportCount(env, admin = null) {
  await ensureChatTables(env);
  const row = await first(env,
    `SELECT COUNT(*) AS n FROM admin_thread_messages
     WHERE kind = 'report' AND sender_type = 'user'
       AND read_by_admin_at IS NULL
       ${canSeePersonalReports(admin)
         ? "" : "AND COALESCE(report_source,'') != 'personal'"}`);
  return Number(row?.n) || 0;
}

/** Validate a voice-note upload body; plain errors over the limits. */
export function cleanVoice(body, unlimited = false) {
  const audioBase64 = String(
    pick(body, "audioBase64", "audio_base64", "audio") ?? "")
    .replace(/\s+/g, "");
  if (!audioBase64) {
    throw new ApiError(400, "voice_required",
      "Record a voice note first, then send it. "
      + "پہلے وائس نوٹ ریکارڈ کریں، پھر بھیجیں۔");
  }
  const durationMs = Math.round(Number(
    pick(body, "durationMs", "duration_ms") ?? 0));
  if (!Number.isFinite(durationMs) || durationMs <= 0) {
    throw new ApiError(400, "voice_duration_invalid",
      "Voice note length could not be read. Please record it again.");
  }
  if (durationMs > ADMIN_VOICE_MAX_DURATION_MS + 2000) {
    throw new ApiError(400, "voice_too_long",
      "Voice note is longer than the 1 hour technical limit. "
        + "Please send it in two parts.");
  }
  let mime = cleanString(
    pick(body, "mimeType", "audioMime", "mime") ?? "audio/mp4", 60)
    .toLowerCase();
  if (!VOICE_MIME_TYPES.includes(mime)) {
    throw new ApiError(400, "voice_type_invalid",
      "Voice note format is not supported. Please record it in the app.");
  }
  if (mime === "audio/x-m4a" || mime === "audio/m4a") mime = "audio/mp4";
  if (!/^[A-Za-z0-9+/]+={0,2}$/.test(audioBase64)
      || audioBase64.length % 4 !== 0) {
    throw new ApiError(400, "voice_invalid",
      "Voice note could not be read. Please record it again.");
  }
  const padding = audioBase64.endsWith("==") ? 2
    : audioBase64.endsWith("=") ? 1 : 0;
  const sizeBytes = (audioBase64.length / 4) * 3 - padding;
  if (sizeBytes > ADMIN_VOICE_MAX_BYTES) {
    throw new ApiError(400, "voice_too_large",
      "Voice note is larger than the technical storage limit. "
        + "Please send it in two parts.");
  }
  // Optional caption text, same limit as a text message.
  let caption = "";
  const rawCaption = pick(body, "body", "text", "message");
  if (rawCaption !== undefined) {
    caption = cleanString(rawCaption, CHAT_MAX_LENGTH + 1);
    if (caption.length > CHAT_MAX_LENGTH) {
      throw new ApiError(400, "message_too_long",
        `Message is too long. Keep it under ${CHAT_MAX_LENGTH} characters.`);
    }
  }
  return { audioBase64, mime, durationMs, sizeBytes, caption };
}

// Last 90-day cleanup per thread in this isolate, so opening or
// paging a thread does not run the UPDATE on every poll.
const voiceCleanupAt = new Map();

/**
 * Remove voice audio blobs older than VOICE_RETENTION_DAYS from one
 * thread. The message row stays as a readable text note (caption
 * kept, with a plain note that the audio was deleted); only the
 * base64 audio, mime and size leave D1. Runs on thread access
 * (initial open / load older, not on `after` polls), at most once
 * an hour per thread per isolate.
 */
export async function cleanupOldVoiceAudio(env, userId) {
  const last = voiceCleanupAt.get(userId) || 0;
  if (Date.now() - last < 60 * 60 * 1000) return;
  voiceCleanupAt.set(userId, Date.now());
  const cutoff = new Date(
    Date.now() - VOICE_RETENTION_DAYS * 24 * 60 * 60 * 1000,
  ).toISOString();
  const oldRows = await all(env,
    `SELECT audio_key FROM admin_thread_messages
     WHERE user_id = ? AND audio_key IS NOT NULL AND audio_key != ''
       AND created_at < ?`, userId, cutoff);
  await deleteVoiceObjects(env, oldRows.map((r) => r.audio_key));
  await run(env,
    `UPDATE admin_thread_messages
     SET audio_base64 = NULL, audio_key = NULL, audio_mime = '', audio_size_bytes = NULL,
       body = CASE
         WHEN TRIM(body) = ''
           THEN 'Voice note (audio deleted after 90 days)'
         ELSE body || ' (voice note audio deleted after 90 days)'
       END
     WHERE user_id = ? AND ((audio_base64 IS NOT NULL
       AND audio_base64 != '') OR (audio_key IS NOT NULL
       AND audio_key != '')) AND created_at < ?`,
    userId, cutoff);
}

export async function adminThreadList(request, env, url) {
  const { user } = await requireApprovedUser(request, env);
  await ensureChatTables(env);
  const after = Number.parseInt(url.searchParams.get("after") || "", 10);
  const before = Number.parseInt(url.searchParams.get("before") || "", 10);
  if (!(Number.isFinite(after) && after > 0)) {
    await cleanupOldVoiceAudio(env, user.id);
  }
  let rows;
  if (Number.isFinite(after) && after > 0) {
    rows = await all(env,
      `SELECT ${THREAD_COLS} FROM admin_thread_messages WHERE user_id = ? AND seq > ?
       ORDER BY seq ASC LIMIT 100`, user.id, after);
  } else if (Number.isFinite(before) && before > 0) {
    rows = await all(env,
      `SELECT ${THREAD_COLS} FROM admin_thread_messages WHERE user_id = ? AND seq < ?
       ORDER BY seq DESC LIMIT ?`, user.id, before, PAGE);
    rows.reverse();
  } else {
    rows = await all(env,
      `SELECT ${THREAD_COLS} FROM admin_thread_messages WHERE user_id = ?
       ORDER BY seq DESC LIMIT ?`, user.id, PAGE);
    rows.reverse();
  }
  // Opening/reading the thread marks admin replies as read by the user.
  await run(env,
    `UPDATE admin_thread_messages SET read_by_user_at = ?
     WHERE user_id = ? AND sender_type = 'admin' AND read_by_user_at IS NULL`,
    nowIso(), user.id);
  let hasOlder = false;
  if (rows.length) {
    const older = await first(env,
      "SELECT seq FROM admin_thread_messages WHERE user_id = ? AND seq < ? LIMIT 1",
      user.id, rows[0].seq);
    hasOlder = Boolean(older);
  }
  const blocked = await isAdminThreadBlocked(env, user.id);
  return ok({
    messages: rows.map(threadOut), hasOlder,
    maxLength: CHAT_MAX_LENGTH,
    seenSeq: await getSeenSeq(env, user.id, "adminthread"),
    adminThreadBlocked: blocked,
    ...(blocked ? { notice: ADMIN_THREAD_BLOCKED_MESSAGE } : {}),
  });
}

/** Search own Message Admin team thread / one member thread
 *  (admin). Exact text in body, sender name, file or contact. */
async function threadSearch(env, userId, q, withSource = false) {
  const like = "%" + q.replace(/[%_\\]/g, "\\$&") + "%";
  const rows = await all(env,
    `SELECT ${THREAD_COLS} FROM admin_thread_messages
     WHERE user_id = ?
       AND (body LIKE ? ESCAPE '\\'
         OR sender_name LIKE ? ESCAPE '\\'
         OR attach_name LIKE ? ESCAPE '\\'
         OR contact_name LIKE ? ESCAPE '\\')
     ORDER BY seq DESC LIMIT 50`,
    userId, like, like, like, like);
  return rows.map((r) => withSource
    ? { ...threadOut(r), reportSource: r.report_source || "" }
    : threadOut(r));
}
export async function adminThreadSearch(request, env, url) {
  const { user } = await requireApprovedUser(request, env);
  await ensureChatTables(env);
  const q = cleanString(url.searchParams.get("q") || "", 200).trim();
  if (q.length < 2) throw new ApiError(400, "search_too_short",
    "Write at least two letters to search.");
  return ok({ query: q, messages: await threadSearch(env, user.id, q) });
}
export async function adminChatThreadSearch(request, env, url, userId) {
  const admin = await requireChatAdmin(request, env, "reply");
  await ensureChatTables(env);
  const q = cleanString(url.searchParams.get("q") || "", 200).trim();
  if (q.length < 2) throw new ApiError(400, "search_too_short",
    "Write at least two letters to search.");
  return ok({ query: q, messages: await threadSearch(env, userId, q) });
}

export async function adminThreadSend(request, env, ctx) {
  const { user } = await requireApprovedUser(request, env);
  await ensureChatTables(env);
  await Promise.all([
    assertFeatureOn(env, "message-admin-team", "Message Admin team", user.id),
    assertAdminThreadNotBlocked(env, user.id),
    rateLimit(env, `chat-admin-thread:${user.id}`, 15, 60),
  ]);
  const text = cleanBody(await readBody(request, 8192));
  const id = crypto.randomUUID(); const now = nowIso();
  const inserted = await first(env,
    `INSERT INTO admin_thread_messages
       (id, user_id, sender_type, sender_name, body, created_at, read_by_user_at)
     VALUES (?, ?, 'user', ?, ?, ?, ?) RETURNING seq`,
    id, user.id, user.name, text, now, now);
  await markThreadReadByUser(env, user.id);
  await schedulePush(ctx, notifyAdminThreadFromUser(env,
    { user, text, messageId: id }));
  return ok({ message: threadOut({seq:inserted?.seq||0,id,user_id:user.id,sender_type:"user",sender_name:user.name,body:text,created_at:now}) }, 201);
}

/** Unread admin-team replies + mute state, for the Home chat button label. */
/** Whole-app online total for Home: count only, never a list.
 *  Privacy: members who chose admins/nobody are not counted for
 *  ordinary members; they count for themselves and Admin-tagged
 *  members, matching presence rules. Rides the existing Home
 *  summary request (open/resume/push refresh), no polling. */
async function appOnlineCount(env, user) {
  await ensurePresenceColumns(env);
  const role = await linkedAdminRole(env, user);
  const row = await first(env,
    `SELECT COUNT(*) AS n FROM users u
      WHERE u.status = 'approved' AND ${onlineWhere("u")}
        AND (? = 1 OR u.id = ?
          OR COALESCE(u.presence_visibility, 'everyone')
             = 'everyone')`,
    ...onlineCutoffs(), role ? 1 : 0, user.id);
  return Number(row?.n || 0);
}

export async function publicChatReceipt(request, env, messageId) {
  const { user } = await requireApprovedUser(request, env);
  await ensureChatTables(env);
  const body = await readBody(request, 2048);
  const kind = cleanString(pick(body, "kind"), 20);
  if (kind !== "seen" && kind !== "played") {
    throw new ApiError(400, "receipt_kind_invalid",
      "Receipt kind must be seen or played.");
  }
  const msg = await first(env,
    `SELECT id, user_id, audio_base64, audio_key
       FROM chat_messages
      WHERE id = ? AND deleted_at IS NULL`, messageId);
  if (!msg) throw new ApiError(404, "message_not_found",
    "Message not found.");
  if (msg.user_id === user.id) return ok({ recorded: false });
  const isVoice = Boolean(msg.audio_base64 || msg.audio_key);
  if (kind === "played" && !isVoice) {
    throw new ApiError(400, "not_voice",
      "Only a voice note can be marked played.");
  }
  const now = nowIso();
  await run(env,
    `INSERT INTO public_message_receipts
       (message_id, user_id, seen_at, played_at)
     VALUES (?, ?, ?, ?)
     ON CONFLICT(message_id, user_id) DO UPDATE SET
       seen_at = COALESCE(public_message_receipts.seen_at,
         excluded.seen_at),
       played_at = COALESCE(public_message_receipts.played_at,
         excluded.played_at)`,
    messageId, user.id, now, kind === "played" ? now : null);
  return ok({ recorded: true, kind });
}

export async function publicChatMessageInfo(request, env, messageId) {
  const { user } = await requireApprovedUser(request, env);
  await ensureChatTables(env);
  const msg = await first(env,
    `SELECT id, user_id, body, created_at,
            audio_base64, audio_key
       FROM chat_messages
      WHERE id = ? AND deleted_at IS NULL`, messageId);
  if (!msg) throw new ApiError(404, "message_not_found",
    "Message not found.");
  if (msg.user_id !== user.id) {
    throw new ApiError(403, "not_your_message",
      "Message info is only for your own message.");
  }
  const rows = await all(env,
    `SELECT u.name AS name, r.seen_at, r.played_at
       FROM public_message_receipts r
       JOIN users u ON u.id = r.user_id
      WHERE r.message_id = ? AND r.user_id != ?
      ORDER BY COALESCE(r.played_at, r.seen_at) ASC`,
    messageId, user.id);
  const isVoice = Boolean(msg.audio_base64 || msg.audio_key);
  const seen = rows.filter((r) => r.seen_at)
    .map((r) => ({ name: r.name || "Member", at: r.seen_at }));
  const played = rows.filter((r) => r.played_at)
    .map((r) => ({ name: r.name || "Member", at: r.played_at }));
  return ok({
    messageId, isVoice, createdAt: msg.created_at,
    // Text: readBy. Voice: seenBy + playedBy. No delivered list.
    ...(isVoice ? { seenBy: seen, playedBy: played }
      : { readBy: seen }),
  });
}

/** Member receipt for their own Admin-team thread copy
 *  (official voice played / message seen on focus). Only the
 *  copy in my own thread; never another member's. */
export async function adminThreadReceipt(request, env, messageId) {
  const { user } = await requireApprovedUser(request, env);
  await ensureChatTables(env);
  const body = await readBody(request, 2048);
  const kind = cleanString(pick(body, "kind"), 20);
  if (kind !== "seen" && kind !== "played") {
    throw new ApiError(400, "receipt_kind_invalid",
      "Receipt kind must be seen or played.");
  }
  const msg = await first(env,
    `SELECT id, audio_base64, audio_key
       FROM admin_thread_messages
      WHERE id = ? AND user_id = ?`, messageId, user.id);
  if (!msg) throw new ApiError(404, "message_not_found",
    "Message not found.");
  const isVoice = Boolean(msg.audio_base64 || msg.audio_key);
  if (kind === "played" && !isVoice) {
    throw new ApiError(400, "not_voice",
      "Only a voice note can be marked played.");
  }
  const now = nowIso();
  await run(env,
    `INSERT INTO admin_thread_receipts
       (message_id, user_id, seen_at, played_at)
     VALUES (?, ?, ?, ?)
     ON CONFLICT(message_id, user_id) DO UPDATE SET
       seen_at = COALESCE(admin_thread_receipts.seen_at,
         excluded.seen_at),
       played_at = COALESCE(admin_thread_receipts.played_at,
         excluded.played_at)`,
    messageId, user.id, now, kind === "played" ? now : null);
  if (kind === "seen") {
    await run(env,
      `UPDATE admin_thread_messages SET read_by_user_at = ?
        WHERE id = ? AND user_id = ?
          AND read_by_user_at IS NULL`,
      now, messageId, user.id);
  }
  return ok({ recorded: true, kind });
}

/** Official (broadcast) message info for BCW Admin long
 *  press. Accepts a broadcastId OR any copy's message id.
 *  Only a Send-to-all (chatBroadcast) right holder / Owner:
 *  read states name members, so a chatReply-only admin does
 *  not get them. No email/WhatsApp in the response. */
export async function adminBroadcastMessageInfo(request, env, idOrBroadcastId) {
  const admin = await requireChatAdmin(request, env, "broadcast");
  let broadcastId = idOrBroadcastId;
  let rep = await first(env,
    `SELECT ${THREAD_COLS} FROM admin_thread_messages
      WHERE broadcast_id = ? ORDER BY seq ASC LIMIT 1`,
    broadcastId);
  if (!rep) {
    const copy = await first(env,
      `SELECT broadcast_id FROM admin_thread_messages
        WHERE id = ?`, idOrBroadcastId);
    if (copy?.broadcast_id) {
      broadcastId = copy.broadcast_id;
      rep = await first(env,
        `SELECT ${THREAD_COLS} FROM admin_thread_messages
          WHERE broadcast_id = ? ORDER BY seq ASC LIMIT 1`,
        broadcastId);
    }
  }
  if (!rep) {
    throw new ApiError(404, "official_message_not_found",
      "That official message is no longer available.");
  }
  const rows = await all(env,
    `SELECT m.user_id, m.read_by_user_at, u.name AS name,
       r.seen_at, r.played_at
     FROM admin_thread_messages m
     JOIN users u ON u.id = m.user_id
     LEFT JOIN admin_thread_receipts r
       ON r.message_id = m.id AND r.user_id = m.user_id
     WHERE m.broadcast_id = ?
     ORDER BY u.name COLLATE NOCASE ASC LIMIT 1000`,
    broadcastId);
  const totals = await first(env,
    `SELECT COUNT(*) AS recipients,
       SUM(CASE WHEN read_by_user_at IS NOT NULL
         THEN 1 ELSE 0 END) AS read_count
     FROM admin_thread_messages WHERE broadcast_id = ?`,
    broadcastId);
  const isVoice = Boolean(rep.has_audio);
  const readBy = rows.filter((r) => r.read_by_user_at)
    .map((r) => ({ name: r.name || "Member",
      at: r.read_by_user_at }))
    .sort((a, b) => String(a.at).localeCompare(String(b.at)));
  const unreadMembers = rows.filter((r) => !r.read_by_user_at)
    .map((r) => ({ name: r.name || "Member" }));
  const playedBy = rows.filter((r) => r.played_at)
    .map((r) => ({ name: r.name || "Member", at: r.played_at }))
    .sort((a, b) => String(a.at).localeCompare(String(b.at)));
  const playedTotals = await first(env,
    `SELECT COUNT(*) AS n FROM admin_thread_receipts r
      JOIN admin_thread_messages m ON m.id = r.message_id
      WHERE m.broadcast_id = ? AND r.played_at IS NOT NULL`,
    broadcastId);
  const recipients = Number(totals?.recipients || 0);
  const readCount = Number(totals?.read_count || 0);
  return ok({
    broadcastId,
    message: threadOut(rep),
    isVoice,
    createdAt: rep.created_at,
    senderLabel: rep.sender_admin_role === "owner"
      ? "Owner" : "Admin team",
    recipients,
    readCount,
    unreadCount: Math.max(0, recipients - readCount),
    playedCount: Number(playedTotals?.n || 0),
    readBy,
    unreadMembers,
    ...(isVoice ? { playedBy } : {}),
    listsCappedAt: 1000,
  });
}

export async function chatSummary(request, env) {
  const { user } = await requireApprovedUser(request, env);
  await ensureChatTables(env);
  // Parallel, not one-after-another (owner phone test
  // 2026-12-22: online count arrived long after Home).
  const [row, blocked, membersOnline, muted] = await Promise.all([
    first(env,
      `SELECT COUNT(*) AS n FROM admin_thread_messages
       WHERE user_id = ? AND sender_type = 'admin' AND read_by_user_at IS NULL`, user.id),
    isAdminThreadBlocked(env, user.id),
    appOnlineCount(env, user),
    isMuted(env, user.id),
  ]);
  let personalUnread = 0, personalPending = 0;
  try {
    const { featureAllowedForUser } = await import("./db.js");
    // Separate controls: unread chats need Personal messages,
    // waiting friend requests need Friend requests (On for
    // ordinary members while Personal messages is Off).
    if (await featureAllowedForUser(env, "personal-messages", user.id)) {
      const pu = await first(env,
        `SELECT COUNT(*) AS n FROM personal_messages
          WHERE sender_id != ? AND read_at IS NULL
            AND (pair_low = ? OR pair_high = ?)`,
        user.id, user.id, user.id);
      personalUnread = Number(pu?.n || 0);
    } else {
      // Owner exception (2026-12-25): an ordinary member's
      // unread Owner messages still count on Home.
      const ownerId = await ownerUserId(env);
      if (ownerId && String(ownerId) !== String(user.id)) {
        const pu = await first(env,
          `SELECT COUNT(*) AS n FROM personal_messages
            WHERE sender_id = ? AND read_at IS NULL
              AND (pair_low = ? OR pair_high = ?)`,
          ownerId, user.id, user.id);
        personalUnread = Number(pu?.n || 0);
      }
    }
    if (await featureAllowedForUser(env, "friend-requests", user.id)) {
      const pp = await first(env,
        `SELECT COUNT(*) AS n FROM personal_friends
          WHERE status = 'pending' AND requester_id != ?
            AND (pair_low = ? OR pair_high = ?)`,
        user.id, user.id, user.id);
      personalPending = Number(pp?.n || 0);
    }
  } catch { /* personal tables not created yet */ }
  // Live Studio guest invitation on Home (owner decision
  // 2026-12-25): an invited ordinary member must find the
  // simple guest screen even while Live Studio is Hidden.
  // Piggybacks this existing Home summary request; no polling.
  let guestInvites = 0, guestInviteHost = "";
  try {
    const rows = await all(env,
      `SELECT s.host_name, s.last_seen_at
         FROM live_studio_invites i
         JOIN live_studio_sessions s ON s.id = i.session_id
        WHERE i.member_user_id = ? AND i.status = 'invited'
          AND s.status = 'open' AND s.expires_at > ?
        ORDER BY i.created_at DESC LIMIT 20`,
      user.id, new Date().toISOString());
    const live = rows.filter((r) =>
      Date.now() - Date.parse(r.last_seen_at || "") <= 15 * 60_000);
    guestInvites = live.length;
    guestInviteHost = live[0]?.host_name || "";
  } catch { /* guest tables not created yet */ }
  return ok({
    guestInvites, guestInviteHost,
    personalUnread, personalPendingRequests: personalPending,
    unreadAdminReplies: row?.n || 0,
    membersOnline,
    muted,
    adminThreadBlocked: blocked,
    ...(blocked ? { notice: ADMIN_THREAD_BLOCKED_MESSAGE } : {}),
  });
}

// ---------- Admin side (chatModeration right; owner always) ----------
// Contact privacy: these admin views return name/status only -- no
// email or WhatsApp number -- so there is nothing for the viewEmail /
// viewPhone rights to mask here. If a contact field is ever added to
// a chat response, pass it through maskUserContact (admin.js) first.

async function requireChatAdmin(request, env, mode = "moderation") {
  // Granular rights: chatReply reads threads and replies;
  // chatModeration deletes, clears, mutes and blocks. Legacy
  // chatModeration rows derive chatReply in admin.js.
  const admin = mode === "broadcast"
    ? await requirePermission(request, env, "chatBroadcast")
    : mode === "reply"
    ? await requirePermission(request, env, "chatReply")
    : mode === "read"
      ? await requirePermission(request, env, "chatReply",
          "chatModeration", "reportsModeration")
      : await requirePermission(request, env, "chatModeration");
  await ensureChatTables(env);
  return admin;
}

/** Tell a reporter their report was seen: a thread message so
 *  it stays readable, plus a push. Shared by the per-member
 *  thread open and the combined feed open, so reading a
 *  report in either place sends the same notice once (the
 *  read mark below is what stops it repeating). */
async function notifyReportsSeen(env, admin, target, count, ctx) {
  const seenText = "Your report has been seen by the admin "
    + "team. Action will be taken as needed, and the outcome "
    + "will be told here. \u0622\u067e \u06a9\u06cc \u0631\u067e\u0648\u0631\u0679 \u0627\u06cc\u0688\u0645\u0646 \u0679\u06cc\u0645 \u0646\u06d2 \u062f\u06cc\u06a9\u06be \u0644\u06cc "
    + "\u06c1\u06d2\u06d4 \u06a9\u0627\u0631\u0631\u0648\u0627\u0626\u06cc \u06c1\u0648\u06af\u06cc \u0627\u0648\u0631 \u0646\u062a\u06cc\u062c\u06c1 \u06cc\u06c1\u06cc\u06ba "
    + "\u0628\u062a\u0627\u06cc\u0627 \u062c\u0627\u0626\u06d2 \u06af\u0627\u06d4";
  await run(env,
    `INSERT INTO admin_thread_messages
       (id, user_id, sender_type, sender_admin_id, sender_name,
        body, created_at, read_by_admin_at)
     VALUES (?, ?, 'admin', ?, 'Admin team', ?, ?, ?)`,
    crypto.randomUUID(), target.id, admin.id, seenText,
    nowIso(), nowIso());
  await schedulePush(ctx, notifyUserApproval(env, {
    userId: target.id, title: "Report seen",
    message: "Your report has been seen by the admin team. "
      + "Action will be taken as needed.",
    target: "admin-thread",
  }));
  await logSecurityEvent(env, "message_report_seen",
    `${count} report(s) of ${target.name} `
    + `<${target.email}> by ${admin.email}`, "", target.id);
}

/** Replying in a member's thread means the member's messages
 *  there have been read (owner fault 2026-12-29: unread stayed
 *  after read/reply). Reports are left for the thread/feed
 *  open, which sends the report-seen notice above. */
export async function markThreadReadByAdmin(env, userId) {
  await run(env,
    `UPDATE admin_thread_messages SET read_by_admin_at = ?
     WHERE user_id = ? AND sender_type = 'user'
       AND read_by_admin_at IS NULL
       AND COALESCE(kind, '') != 'report'`,
    nowIso(), userId);
}

/** Member writing in Message Admin team has read the Admin
 *  team's replies there; clear their unread at once. */
export async function markThreadReadByUser(env, userId) {
  await run(env,
    `UPDATE admin_thread_messages SET read_by_user_at = ?
     WHERE user_id = ? AND sender_type = 'admin'
       AND read_by_user_at IS NULL`,
    nowIso(), userId);
}

/** Reading the combined Admin-team feed marks the shown
 *  member messages read (owner fault 2026-12-29: the feed
 *  never marked anything, so Admin unread stayed after
 *  reading and after replying from the feed; only opening
 *  one member's own thread cleared it). Only the seq range
 *  actually returned is marked, so older unread beyond the
 *  loaded page stays unread until Load older shows it.
 *  Personal-message reports stay unread for admins who may
 *  not see them, exactly as in the per-member thread. The
 *  caller builds its response from the pre-mark rows, so
 *  first-unread focus still lands on the first unread. */
export async function markAdminFeedRead(env, admin, rows, ctx) {
  if (!rows || !rows.length) return;
  const seqs = rows.map((r) => Number(r.seq) || 0)
    .filter((n) => n > 0);
  if (!seqs.length) return;
  const seePersonal = canSeePersonalReports(admin);
  const reportCounts = new Map();
  for (const r of rows) {
    if (r.kind === "report" && r.sender_type === "user"
        && !r.read_by_admin_at
        && (seePersonal || r.report_source !== "personal")) {
      reportCounts.set(r.user_id,
        (reportCounts.get(r.user_id) || 0) + 1);
    }
  }
  await run(env,
    `UPDATE admin_thread_messages SET read_by_admin_at = ?
     WHERE sender_type = 'user' AND read_by_admin_at IS NULL
       AND seq >= ? AND seq <= ?
       ${seePersonal ? ""
         : "AND NOT (kind = 'report' AND COALESCE(report_source,'') = 'personal')"}`,
    nowIso(), Math.min(...seqs), Math.max(...seqs));
  for (const [userId, count] of reportCounts) {
    const target = await getUserById(env, userId);
    if (target) {
      await notifyReportsSeen(env, admin, target, count, ctx);
    }
  }
}

export async function adminChatThreads(request, env) {
  const admin = await requireChatAdmin(request, env, "reply");
  const rows = await all(env,
    `SELECT u.id AS user_id, u.name AS name, u.status AS status,
       u.last_country AS last_country, u.whatsapp AS whatsapp,
       u.last_seen_at AS last_seen_at,
       u.presence_visibility AS presence_visibility,
       u.presence_state AS presence_state,
       MAX(m.seq) AS last_seq, MAX(m.created_at) AS last_at,
       SUM(CASE WHEN m.sender_type = 'user' AND m.read_by_admin_at IS NULL THEN 1 ELSE 0 END) AS unread,
       SUM(CASE WHEN m.kind = 'report' AND m.sender_type = 'user' AND m.read_by_admin_at IS NULL THEN 1 ELSE 0 END) AS unread_reports,
       (mu.user_id IS NOT NULL) AS muted,
       (tb.user_id IS NOT NULL) AS thread_blocked
     FROM users u
     JOIN (SELECT user_id FROM admin_thread_messages
           UNION SELECT user_id FROM admin_thread_inboxes) ids
       ON ids.user_id = u.id
     LEFT JOIN admin_thread_messages m ON m.user_id = u.id
     LEFT JOIN chat_mutes mu ON mu.user_id = u.id
     LEFT JOIN admin_thread_blocks tb ON tb.user_id = u.id
     GROUP BY u.id, u.name, u.status, u.last_country, u.whatsapp,
       u.last_seen_at, u.presence_visibility, u.presence_state,
       mu.user_id, tb.user_id
     ORDER BY last_seq DESC LIMIT 200`);
  const unreadTotal = rows.reduce((a, r) => a + (Number(r.unread) || 0), 0);
  // Separate 'message report' count for the admin notification
  // kind: unread reports are a subset of unreadTotal, so the plain
  // chat count excludes them and one report never alerts twice.
  const unreadReports = await unreadReportCount(env, admin);
  return ok({
    threads: rows.map((r) => ({
      userId: r.user_id, name: r.name, status: r.status,
      // Member presence (chatModeration surface; admin shape).
      presence: presenceOut(r, "admin"),
      // Country only (never the number; see country.js).
      ...countryFields(resolveCountry({
        connectionCode: r.last_country, whatsapp: r.whatsapp,
      })),
      lastMessageAt: r.last_at, unread: Number(r.unread) || 0,
      unreadReports: Number(r.unread_reports) || 0,
      muted: Boolean(r.muted),
      adminThreadBlocked: Boolean(r.thread_blocked),
    })),
    unreadTotal,
    unreadReports,
    unreadChatMessages: Math.max(0, unreadTotal - unreadReports),
  });
}

export async function adminChatThread(request, env, url, userId, ctx) {
  const admin = await requireChatAdmin(request, env, "reply");
  const target = await getUserById(env, userId);
  if (!target) throw new ApiError(404, "user_not_found", "User not found.");
  const after = Number.parseInt(url.searchParams.get("after") || "", 10);
  const before = Number.parseInt(url.searchParams.get("before") || "", 10);
  if (!(Number.isFinite(after) && after > 0)) {
    await cleanupOldVoiceAudio(env, userId);
  }
  let rows;
  if (Number.isFinite(after) && after > 0) {
    rows = await all(env,
      `SELECT ${THREAD_COLS} FROM admin_thread_messages WHERE user_id = ? AND seq > ?
       ORDER BY seq ASC LIMIT 100`, userId, after);
  } else if (Number.isFinite(before) && before > 0) {
    rows = await all(env,
      `SELECT ${THREAD_COLS} FROM admin_thread_messages WHERE user_id = ? AND seq < ?
       ORDER BY seq DESC LIMIT ?`, userId, before, PAGE);
    rows.reverse();
  } else {
    rows = await all(env,
      `SELECT ${THREAD_COLS} FROM admin_thread_messages WHERE user_id = ?
       ORDER BY seq DESC LIMIT ?`, userId, PAGE);
    rows.reverse();
  }
  const seePersonal = canSeePersonalReports(admin);
  const unseenReports = await all(env,
    `SELECT id FROM admin_thread_messages
     WHERE user_id = ? AND kind = 'report'
       AND sender_type = 'user' AND read_by_admin_at IS NULL
       ${seePersonal ? ""
         : "AND COALESCE(report_source,'') != 'personal'"}`,
    userId);
  await run(env,
    `UPDATE admin_thread_messages SET read_by_admin_at = ?
     WHERE user_id = ? AND sender_type = 'user' AND read_by_admin_at IS NULL
       ${seePersonal ? ""
         : "AND NOT (kind = 'report' AND COALESCE(report_source,'') = 'personal')"}`,
    nowIso(), userId);
  if (unseenReports.length) {
    // Tell the reporter their report was seen; resolution/
    // action wording follows in the admin reply itself.
    await notifyReportsSeen(env, admin, target,
      unseenReports.length, ctx);
  }
  let hasOlder = false;
  if (rows.length) {
    const older = await first(env,
      "SELECT seq FROM admin_thread_messages WHERE user_id = ? AND seq < ? LIMIT 1",
      userId, rows[0].seq);
    hasOlder = Boolean(older);
  }
  return ok({
    user: { id: target.id, name: target.name, status: target.status,
      presence: presenceOut(target, "admin") },
    muted: await isMuted(env, userId),
    adminThreadBlocked: await isAdminThreadBlocked(env, userId),
    messages: rows
      .filter((r) => seePersonal || !isPersonalReport(r))
      .map(threadOut),
    hasOlder, maxLength: CHAT_MAX_LENGTH,
    seenSeq: await getAdminSeenSeq(env, admin.id, userId),
  });
}

export async function adminChatReply(request, env, userId, ctx) {
  const admin = await requireChatAdmin(request, env, "reply");
  const [target, body] = await Promise.all([
    getUserById(env, userId), readBody(request, 8192),
    rateLimit(env, `chat-admin-reply:${admin.id}`, 60, 60),
  ]);
  if (!target) throw new ApiError(404, "user_not_found", "User not found.");
  const text = cleanBody(body);
  // Quoted reply from the combined feed (owner order
  // 2026-12-22): the quoted message must belong to THIS
  // member's private thread; the reply can only ever go to
  // this member, never to everyone.
  let quote = { id: "", name: "", body: "" };
  const replyToId = cleanString(pick(body, "replyToId"), 100);
  if (replyToId) {
    const orig = await first(env,
      `SELECT id, body, sender_name, sender_type
        FROM admin_thread_messages
        WHERE id = ? AND user_id = ?`, replyToId, userId);
    if (!orig) {
      throw new ApiError(400, "reply_target_invalid",
        "That message does not belong to this member. "
        + "Reply was not sent.");
    }
    quote = {
      id: orig.id,
      name: orig.sender_type === "admin" ? "Admin team"
        : (orig.sender_name || target.name),
      body: String(orig.body || "").slice(0, 300),
    };
  }
  const id = crypto.randomUUID();
  const now = nowIso();
  const inserted = await first(env,
    `INSERT INTO admin_thread_messages
       (id, user_id, sender_type, sender_admin_id, sender_name, body, created_at, read_by_admin_at, reply_to_id, reply_to_name, reply_to_body)
     VALUES (?, ?, 'admin', ?, 'Admin team', ?, ?, ?, ?, ?, ?) RETURNING seq`,
    id, userId, admin.id, text, now, now,
    quote.id, quote.name, quote.body);
  const row = {seq:inserted?.seq||0,id,user_id:userId,sender_type:"admin",sender_admin_role:admin.role,body:text,created_at:now,reply_to_id:quote.id,reply_to_name:quote.name,reply_to_body:quote.body};
  await markThreadReadByAdmin(env, userId);
  const logPromise = logSecurityEvent(env, "chat_admin_reply",
    `to ${target.name} <${target.email}> by ${admin.email}: ${text.slice(0, 200)}`,
    "", userId);
  if (ctx?.waitUntil) ctx.waitUntil(logPromise); else await logPromise;
  await schedulePush(ctx, notifyAdminReplyToUser(env, {
    userId, adminRole: admin.role, text, messageId: id,
  }));
  return ok({ message: threadOut(row) }, 201);
}


/** Insert one official copy per approved member.
 *  Sender exclusion (verified 2026-12-25): the sender's own
 *  linked public account still gets its copy (so the official
 *  message is in their Message Admin team thread), but that
 *  copy starts read and NO push is sent to the sender, so
 *  their own bell does not ring for their own message.
 *  Returns { sent, notified, representative } where
 *  representative is the feed row (lowest seq) for the
 *  immediate local display in BCW Admin. */
async function insertBroadcastCopies(env, admin, broadcastId,
    now, bodyText, extra = {}) {
  const users = await all(env,
    "SELECT id FROM users WHERE status = 'approved' ORDER BY id");
  const extraCols = Object.keys(extra);
  const sent = [];
  let representative = null;
  for (const u of users) {
    const id = crypto.randomUUID();
    const ownCopy = admin.linked_user_id
      && String(u.id) === String(admin.linked_user_id);
    const inserted = await first(env,
      `INSERT INTO admin_thread_messages
         (id, user_id, sender_type, sender_admin_id, sender_name,
          body, created_at, read_by_admin_at, read_by_user_at,
          broadcast_id${extraCols.length
            ? ", " + extraCols.join(", ") : ""})
       VALUES (?, ?, 'admin', ?, 'Admin team', ?, ?, ?, ?, ?
         ${extraCols.map(() => ", ?").join("")})
       RETURNING seq`,
      id, u.id, admin.id, bodyText, now, now,
      ownCopy ? now : null, broadcastId,
      ...extraCols.map((c) => extra[c]));
    const entry = { userId: u.id, messageId: id,
      seq: inserted?.seq || 0, ownCopy: Boolean(ownCopy) };
    sent.push(entry);
    if (!representative) representative = entry;
  }
  return { sent,
    notified: sent.filter((r) => !r.ownCopy),
    representative };
}

/** Flash flag from a broadcast request: JSON body flash:true
 *  (text) or x-bcw-flash: 1 header (voice/attachment uploads). */
function flashRequested(request, body = null) {
  if (body && (body.flash === true || body.flash === 1
      || body.flash === "1")) return true;
  return request.headers.get("x-bcw-flash") === "1";
}
function broadcastMessageOut(admin, broadcastId, now, bodyText,
    representative, extra = {}) {
  return threadOut({
    seq: representative?.seq || 0,
    id: representative?.messageId || "",
    user_id: representative?.userId || "",
    sender_type: "admin", sender_admin_role: admin.role,
    body: bodyText, created_at: now,
    broadcast_id: broadcastId, ...extra,
  });
}

/** Direct send from the Admin team feed (owner order
 *  2026-12-24): the writing box at the bottom sends to ALL
 *  approved users, one copy in each member's private Message
 *  Admin team thread. Long-press Reply still goes only to
 *  that member (adminChatReply). Server validates the
 *  chatBroadcast right (default Off, only Owner grants it);
 *  recipients are chosen here, never by the client. */
export async function adminChatBroadcast(request, env, ctx) {
  const admin = await requireChatAdmin(request, env, "broadcast");
  const body = await readBody(request, 8192);
  await rateLimit(env, `chat-admin-broadcast:${admin.id}`, 10, 3600);
  const text = cleanBody(body);
  const flash = flashRequested(request, body);
  const broadcastId = crypto.randomUUID();
  const now = nowIso();
  const { sent, notified, representative } =
    await insertBroadcastCopies(
      env, admin, broadcastId, now, text,
      flash ? { flash: 1 } : {});
  const logPromise = logSecurityEvent(env, "chat_admin_broadcast",
    `to ${sent.length} approved users by ${admin.email}: `
    + text.slice(0, 200), "", null);
  if (ctx?.waitUntil) ctx.waitUntil(logPromise); else await logPromise;
  await schedulePush(ctx, Promise.all(notified.map((r) =>
    notifyAdminReplyToUser(env, {
      userId: r.userId, adminRole: admin.role, text,
      official: true, flash, messageId: r.messageId,
    }).catch(() => {}))));
  return ok({ sent: true, recipients: sent.length,
    notified: notified.length, broadcastId,
    flash,
    message: broadcastMessageOut(
      admin, broadcastId, now, text, representative,
      flash ? { flash: 1 } : {}) }, 201);
}


/** Broadcast voice note to all approved users (same writing
 *  box environment as online chat; owner order 2026-12-24).
 *  Audio stored once; every member row shares it. */
export async function adminChatBroadcastVoice(request, env, ctx) {
  const admin = await requireChatAdmin(request, env, "broadcast");
  await rateLimit(env, `chat-admin-broadcast:${admin.id}`, 10, 3600);
  const voice = await readVoiceUpload(request, true);
  const flash = flashRequested(request);
  const broadcastId = crypto.randomUUID();
  const now = nowIso();
  const stored = await storeVoiceAudio(env, broadcastId, voice);
  const extra = {
    ...(flash ? { flash: 1 } : {}),
    audio_base64: stored.base64, audio_key: stored.key,
    audio_mime: voice.mime,
    audio_duration_ms: voice.durationMs,
    audio_size_bytes: voice.sizeBytes,
  };
  const { sent, notified, representative } =
    await insertBroadcastCopies(
      env, admin, broadcastId, now, voice.caption, extra);
  await schedulePush(ctx, Promise.all(notified.map((r) =>
    notifyAdminReplyToUser(env, {
      userId: r.userId, adminRole: admin.role, voice: true,
      official: true, flash,
      messageId: r.messageId,
    }).catch(() => {}))));
  return ok({ sent: true, recipients: sent.length,
    notified: notified.length, broadcastId,
    flash,
    message: broadcastMessageOut(admin, broadcastId, now,
      voice.caption, representative,
      { ...extra, has_audio: 1 }) }, 201);
}

/** Broadcast attachment to all approved users. File stored
 *  once; every member row shares it. */
export async function adminChatBroadcastAttach(request, env, ctx) {
  const admin = await requireChatAdmin(request, env, "broadcast");
  await assertAttachmentsAllowed(env, admin.linked_user_id || null,
    true, "chat-files-adminteam", admin.role || "");
  await rateLimit(env, `chat-admin-broadcast:${admin.id}`, 10, 3600);
  const broadcastId = crypto.randomUUID();
  const flash = flashRequested(request);
  const { caption, cols } = await readAttachCols(request, env,
    broadcastId, true, null);
  if (flash) cols.flash = 1;
  const now = nowIso();
  const { sent, notified, representative } =
    await insertBroadcastCopies(
      env, admin, broadcastId, now, caption, cols);
  const summary = attachmentSummary(cols);
  await schedulePush(ctx, Promise.all(notified.map((r) =>
    notifyAdminReplyToUser(env, {
      userId: r.userId, adminRole: admin.role, official: true,
      flash, text: summary || "Attachment",
      messageId: r.messageId,
    }).catch(() => {}))));
  return ok({ sent: true, recipients: sent.length,
    notified: notified.length, broadcastId,
    flash,
    message: broadcastMessageOut(admin, broadcastId, now,
      caption, representative,
      { ...cols,
        attach_has_bytes: Boolean(cols.attach_base64) }) }, 201);
}

/** Admin view of public chat (same messages, plus author mute state). */
export async function adminPublicChatList(request, env, url) {
  const admin = await requireChatAdmin(request, env, "read");
  const after = Number.parseInt(url.searchParams.get("after") || "", 10);
  const before = Number.parseInt(url.searchParams.get("before") || "", 10);
  let rows;
  if (Number.isFinite(after) && after > 0) {
    rows = await all(env, `${PUBLIC_SELECT} AND m.seq > ? ORDER BY m.seq ASC LIMIT 100`, after);
  } else if (Number.isFinite(before) && before > 0) {
    rows = await all(env, `${PUBLIC_SELECT} AND m.seq < ? ORDER BY m.seq DESC LIMIT ?`, before, PAGE);
    rows.reverse();
  } else {
    rows = await all(env, `${PUBLIC_SELECT} ORDER BY m.seq DESC LIMIT ?`, PAGE);
    rows.reverse();
  }
  let hasOlder = false;
  if (rows.length) {
    const older = await first(env,
      "SELECT seq FROM chat_messages WHERE deleted_at IS NULL AND seq < ? LIMIT 1", rows[0].seq);
    hasOlder = Boolean(older);
  }
  // Same header matters as public app (owner order 2026-12-22):
  // online count of people with Public chat open. The admin
  // viewing from BCW Admin counts through their linked account.
  let onlineInChat = 0;
  try {
    if (admin.linked_user_id) {
      await run(env,
        `INSERT INTO public_chat_presence (user_id, last_seen_at)
         VALUES (?, ?)
         ON CONFLICT(user_id) DO UPDATE SET
           last_seen_at = excluded.last_seen_at`,
        admin.linked_user_id, nowIso());
    }
    const cutoff = new Date(Date.now() - 30_000).toISOString();
    const row = await first(env,
      `SELECT COUNT(*) AS n FROM public_chat_presence p
        JOIN users u ON u.id = p.user_id
        WHERE p.last_seen_at >= ? AND u.status = 'approved'`,
      cutoff);
    onlineInChat = Number(row?.n || 0);
  } catch { /* count is best-effort */ }
  return ok({
    messages: rows.map((r) =>
      publicOut(r, admin.linked_user_id || "", "admin")),
    hasOlder,
    seenSeq: await getSeenSeq(env, admin.linked_user_id, "public"),
    onlineInChat,
  });
}

/** Search Public chat from BCW Admin (More options > Search). */
export async function adminPublicChatSearch(request, env, url) {
  const admin = await requireChatAdmin(request, env, "read");
  const q = cleanString(url.searchParams.get("q") || "", 200);
  if (q.length < 2) {
    throw new ApiError(400, "search_too_short",
      "Write at least two letters to search.");
  }
  const like = "%" + q.replace(/[%_\\]/g, "\\$&") + "%";
  const rows = await all(env,
    `${PUBLIC_SELECT} AND (m.body LIKE ? ESCAPE '\\'
       OR u.name LIKE ? ESCAPE '\\'
       OR m.attach_name LIKE ? ESCAPE '\\')
     ORDER BY m.seq DESC LIMIT 50`, like, like, like);
  return ok({
    messages: rows.map((r) =>
      publicOut(r, admin.linked_user_id || "", "admin")),
  });
}

/** Send an attachment into Public chat from BCW Admin, under the
 *  admin's linked name with Owner/Admin label. Same type, size
 *  and daily limits as the public app (admin limits). */
export async function adminPublicChatAttachSend(request, env, ctx) {
  const admin = await requireChatAdmin(request, env, "reply");
  const user = await requireLinkedMember(env, admin);
  await rateLimit(env, `chat-admin-public-attach:${admin.id}`, 15, 60);
  const type = (request.headers.get("content-type") || "")
    .toLowerCase();
  const id = crypto.randomUUID();
  const now = nowIso();
  let caption = "";
  let cols;
  if (type.includes("application/json")) {
    const body = await readBody(request, 8192);
    const contact = cleanContact(body);
    caption = cleanString(pick(body, "caption", "body"), 1001);
    if (caption.length > CHAT_MAX_LENGTH) {
      throw new ApiError(400, "message_too_long",
        `Caption is too long. Keep it under ${CHAT_MAX_LENGTH} characters.`);
    }
    cols = {
      attach_kind: "contact", attach_name: "", attach_mime: "",
      attach_size: null, attach_duration_ms: null,
      attach_key: null, attach_base64: null,
      contact_name: contact.name, contact_phone: contact.phone,
    };
  } else {
    const bytes = new Uint8Array(await request.arrayBuffer());
    assertAttachSize(bytes.length, true);
    let fileName = "";
    try {
      fileName = decodeURIComponent(
        request.headers.get("x-bcw-file-name") || "");
    } catch { fileName = ""; }
    try {
      caption = cleanString(decodeURIComponent(
        request.headers.get("x-bcw-caption") || ""), 1001);
    } catch { caption = ""; }
    if (caption.length > CHAT_MAX_LENGTH) {
      throw new ApiError(400, "message_too_long",
        `Caption is too long. Keep it under ${CHAT_MAX_LENGTH} characters.`);
    }
    const valid = validateAttachment(fileName, bytes,
      request.headers.get("x-bcw-as-document") === "1");
    await assertAndCountAttachDaily(env, user.id, bytes.length, true);
    const stored = await storeAttachment(env, id, bytes, valid.mime);
    cols = {
      attach_kind: valid.kind, attach_name: valid.name,
      attach_mime: valid.mime, attach_size: bytes.length,
      attach_duration_ms: attachDurationFromRequest(request),
      attach_key: stored.key, attach_base64: stored.base64,
      contact_name: "", contact_phone: "",
    };
  }
  const inserted = await first(env,
    `INSERT INTO chat_messages
       (id, user_id, body, created_at, attach_kind, attach_name,
        attach_mime, attach_size, attach_duration_ms, attach_key,
        attach_base64, contact_name, contact_phone, admin_label)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
     RETURNING seq`,
    id, user.id, caption, now, cols.attach_kind, cols.attach_name,
    cols.attach_mime, cols.attach_size,
    cols.attach_duration_ms ?? null, cols.attach_key,
    cols.attach_base64, cols.contact_name, cols.contact_phone,
    adminLabelOf(admin));
  const summary = attachmentSummary(cols);
  await schedulePush(ctx, notifyPublicChat(env,
    { sender: user, text: summary || "Attachment", messageId: id }));
  return ok({ message: adminPublicMessageOut(
    admin, user, id, inserted?.seq, caption,
    { attachment: attachmentOut({ ...cols, poll_id: null }) }) }, 201);
}

/**
 * Admin deletes one public message FOR EVERYONE: the row is
 * hard-deleted from hosting. Reply quotes keep their copied
 * name/text snapshot, so replies still read fine. Members have no
 * delete-for-everyone; their delete-for-me/clear-for-me is
 * stored only on their phone (prefs), with no backend table.
 */
export async function adminDeletePublicMessage(request, env, messageId, ctx) {
  const admin = await requireChatAdmin(request, env);
  const row = await first(env,
    "SELECT id, user_id, audio_key, attach_key FROM chat_messages WHERE id = ?", messageId);
  if (!row) throw new ApiError(404, "message_not_found", "Message not found.");
  await deleteVoiceObjects(env, [row.audio_key]);
  await deleteAttachmentObject(env, row);
  await run(env, "DELETE FROM chat_messages WHERE id = ?", messageId);
  const author = await getUserById(env, row.user_id).catch(() => null);
  await logSecurityEvent(env, "chat_message_deleted",
    `A public chat message by ${author?.name || "a member"} `
    + `was deleted by ${admin.email}`, "", row.user_id);
  // The shade notification for this message is removed on
  // every member phone too (owner order 2026-12-24).
  await schedulePush(ctx, notifyDeletedPublicChat(env,
    { messageId }));
  return ok({ deleted: true, message: "Message deleted." });
}

/**
 * Clear public chat FOR EVERYONE (admin, chatModeration):
 * hard-delete every public message row from hosting. Mutes and
 * (Members' delete-for-me/clear-for-me marks live only in
 * phone prefs, never on hosting.)
 */
export async function adminClearPublicChat(request, env, ctx) {
  const admin = await requireChatAdmin(request, env);
  const count = await first(env,
    "SELECT COUNT(*) AS n FROM chat_messages");
  const fileRows = await all(env,
    "SELECT audio_key, attach_key FROM chat_messages "
    + "WHERE audio_key IS NOT NULL OR attach_key IS NOT NULL");
  await deleteVoiceObjects(env, fileRows.map((r) => r.audio_key));
  for (const r of fileRows) await deleteAttachmentObject(env, r);
  await run(env, "DELETE FROM chat_messages");
  const deleted = Number(count?.n) || 0;
  await logSecurityEvent(env, "chat_public_cleared",
    `${deleted} messages by ${admin.email}`, "", null);
  await alertOwnerOfAdminAction(env, admin,
    `cleared the whole public chat (${deleted} messages deleted)`);
  await schedulePush(ctx, notifyDeletedPublicChat(env,
    { clearAll: true }));
  return ok({
    cleared: true, deletedMessages: deleted,
    message: "Public chat cleared. All messages deleted.",
  });
}

export async function adminSetMute(request, env, userId, muted) {
  const admin = await requireChatAdmin(request, env);
  const target = await getUserById(env, userId);
  if (!target) throw new ApiError(404, "user_not_found", "User not found.");
  if (muted) {
    await run(env,
      `INSERT INTO chat_mutes (user_id, muted_by, created_at) VALUES (?, ?, ?)
       ON CONFLICT(user_id) DO UPDATE SET muted_by = excluded.muted_by,
         created_at = excluded.created_at`,
      userId, admin.id, nowIso());
  } else {
    await run(env, "DELETE FROM chat_mutes WHERE user_id = ?", userId);
  }
  await logSecurityEvent(env, muted ? "chat_user_muted" : "chat_user_unmuted",
    `${target.name} <${target.email}> by ${admin.email}`, "", userId);
  return ok({
    muted, userId,
    message: muted
      ? `${target.name} is muted in public chat. They can still message the admin team.`
      : `${target.name} can write in public chat again.`,
  });
}

// ---------- Voice notes (Message Admin team thread ONLY) ----------
// No public-chat voice endpoint exists on purpose.

async function insertVoice(env, userId, senderType, senderAdminId,
                           senderName, voice, readColumn, ctx, notify) {
  const id = crypto.randomUUID();
  const now = nowIso();
  const stored = await storeVoiceAudio(env, id, voice);
  const inserted = await first(env,
    `INSERT INTO admin_thread_messages
       (id, user_id, sender_type, sender_admin_id, sender_name, body,
        created_at, ${readColumn}, audio_base64, audio_key, audio_mime,
        audio_duration_ms, audio_size_bytes)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) RETURNING seq`,
    id, userId, senderType, senderAdminId, senderName, voice.caption,
    now, now, stored.base64, stored.key, voice.mime, voice.durationMs,
    voice.sizeBytes);
  const row = {seq:inserted?.seq||0,id,user_id:userId,sender_type:senderType,sender_name:senderName,body:voice.caption,created_at:now,audio_mime:voice.mime,audio_duration_ms:voice.durationMs,audio_size_bytes:voice.sizeBytes,has_audio:1};
  if (senderType === "admin") {
    await markThreadReadByAdmin(env, userId);
  } else {
    await markThreadReadByUser(env, userId);
  }
  if (notify) await schedulePush(ctx, notify(id));
  return ok({ message: threadOut(row) }, 201);
}

/**
 * Per-member daily voice hosting cap, shared by thread voice notes
 * and report voice attachments (both store audio on thread rows
 * sent by the member, so one query covers both).
 */
export async function assertVoiceDailyLimit(env, userId, sizeBytes) {
  const controls = await getExtraControls(env);
  const maxCount = controls.voiceNotesDailyLimit;
  const maxBytes = controls.voiceNotesDailyMb * 1024 * 1024;
  if (maxCount === 0 && maxBytes === 0) return;
  const today = await first(env,
    `SELECT COUNT(*) AS n,
       COALESCE(SUM(audio_size_bytes), 0) AS bytes
     FROM admin_thread_messages
     WHERE user_id = ? AND sender_type = 'user'
       AND ((audio_base64 IS NOT NULL AND audio_base64 != '')
         OR (audio_key IS NOT NULL AND audio_key != ''))
       AND date(created_at, '+5 hours') = ?`,
    userId, pakistanDate());
  // Personal-message voice notes share the same daily cap, so
  // splitting across chats cannot bypass hosting protection.
  try {
    const personal = await first(env,
      `SELECT COUNT(*) AS n,
         COALESCE(SUM(audio_size_bytes), 0) AS bytes
       FROM personal_messages
       WHERE sender_id = ?
         AND ((audio_base64 IS NOT NULL AND audio_base64 != '')
           OR (audio_key IS NOT NULL AND audio_key != ''))
         AND date(created_at, '+5 hours') = ?`,
      userId, pakistanDate());
    if (personal) {
      today.n = (today.n || 0) + (personal.n || 0);
      today.bytes = (today.bytes || 0) + (personal.bytes || 0);
    }
  } catch { /* personal table not created yet */ }
  if ((maxCount > 0 && (today?.n || 0) >= maxCount)
      || (maxBytes > 0
        && (today?.bytes || 0) + sizeBytes > maxBytes)) {
    const parts = [];
    if (maxCount > 0) parts.push(`${maxCount} voice notes`);
    if (maxBytes > 0) {
      parts.push(`about ${controls.voiceNotesDailyMb} MB`);
    }
    throw new ApiError(429, "voice_daily_limit",
      "You have reached today's voice note limit "
      + `(${parts.join(", ")} in one day). `
      + "Please write a text message, or send a voice note "
      + "tomorrow. آج کی وائس نوٹ حد مکمل ہو گئی ہے۔");
  }
}

/** Member sends a voice note to the admin team. */
export async function adminThreadVoiceSend(request, env, ctx) {
  const { user } = await requireApprovedUser(request, env);
  await ensureChatTables(env);
  const unlimited = Boolean(await linkedAdminRole(env, user));
  const [, , , voice] = await Promise.all([
    assertFeatureOn(env, "message-admin-team", "Message Admin team", user.id),
    assertAdminThreadNotBlocked(env, user.id),
    rateLimit(env, `chat-admin-voice:${user.id}`, 15, 60),
    readVoiceUpload(request, unlimited),
  ]);
  if (!unlimited) {
    await assertExtraControlOpen(env, "adminTeamVoiceNotesOpen");
    await assertVoiceDailyLimit(env, user.id, voice.sizeBytes);
  }
  return insertVoice(env, user.id, "user", null, user.name, voice,
    "read_by_user_at", ctx, (messageId) => notifyAdminThreadFromUser(
      env, { user, voice: true, messageId }));
}

/** Admin replies with a voice note in one member's thread. */
export async function adminChatVoiceReply(request, env, userId, ctx) {
  const admin = await requireChatAdmin(request, env, "reply");
  const [target, , voice] = await Promise.all([
    getUserById(env, userId),
    rateLimit(env, `chat-admin-voice-reply:${admin.id}`, 60, 60),
    readVoiceUpload(request, true),
  ]);
  if (!target) throw new ApiError(404, "user_not_found", "User not found.");
  const logPromise = logSecurityEvent(env, "chat_admin_voice_reply",
    `voice note to ${target.name} <${target.email}> by ${admin.email}`,
    "", userId);
  if (ctx?.waitUntil) ctx.waitUntil(logPromise); else await logPromise;
  return insertVoice(env, userId, "admin", admin.id, "Admin team",
    voice, "read_by_admin_at", ctx, (messageId) =>
      notifyAdminReplyToUser(env, {
        userId, adminRole: admin.role, voice: true, messageId,
      }));
}

async function audioOut(env, row) {
  const audioBase64 = await voiceAudioBase64(env, row);
  if (!audioBase64) {
    throw new ApiError(404, "voice_not_found", "Voice note not found.");
  }
  return ok({
    id: row.id,
    audioBase64,
    mimeType: row.audio_mime || "audio/mp4",
    audioMime: row.audio_mime || "audio/mp4",
    durationMs: row.audio_duration_ms || 0,
    sizeBytes: row.audio_size_bytes || 0,
  });
}

/** Member downloads voice audio from their OWN thread only. */
export async function adminThreadVoiceAudio(request, env, messageId) {
  const { user } = await requireApprovedUser(request, env);
  await ensureChatTables(env);
  const row = await first(env,
    `SELECT id, audio_base64, audio_key, audio_mime, audio_duration_ms,
       audio_size_bytes
     FROM admin_thread_messages
     WHERE id = ? AND user_id = ?
       AND ((audio_base64 IS NOT NULL AND audio_base64 != '')
         OR (audio_key IS NOT NULL AND audio_key != ''))`,
    messageId, user.id);
  if (!row) {
    throw new ApiError(404, "voice_not_found", "Voice note not found.");
  }
  return audioOut(env, row);
}

/** Admin downloads voice audio (chatModeration right). */
export async function adminChatVoiceAudio(request, env, userId,
                                          messageId) {
  await requireChatAdmin(request, env, "reply");
  const row = await first(env,
    `SELECT id, audio_base64, audio_key, audio_mime, audio_duration_ms,
       audio_size_bytes
     FROM admin_thread_messages
     WHERE id = ? AND user_id = ?
       AND ((audio_base64 IS NOT NULL AND audio_base64 != '')
         OR (audio_key IS NOT NULL AND audio_key != ''))`,
    messageId, userId);
  if (!row) {
    throw new ApiError(404, "voice_not_found", "Voice note not found.");
  }
  return audioOut(env, row);
}

export async function adminChatDeleteThreadMessage(request, env,
                                                   userId, messageId, ctx) {
  // Rights (owner 2026-12-24): an official broadcast message is
  // deleted everywhere only by a Send-to-all (chatBroadcast)
  // right holder, Owner initially; any other single inbox
  // message needs the chat delete (chatModeration) right.
  // Owner always passes.
  await ensureChatTables(env);
  const row = await first(env,
    "SELECT id, audio_key, attach_key, broadcast_id, "
    + "((audio_base64 IS NOT NULL AND audio_base64 != '') "
    + "OR (audio_key IS NOT NULL AND audio_key != '')) "
    + "AS has_audio FROM admin_thread_messages "
    + "WHERE id = ? AND user_id = ?",
    messageId, userId);
  if (!row) {
    throw new ApiError(404, "message_not_found", "Message not found.");
  }
  const broadcastId = row.broadcast_id || "";
  const admin = broadcastId
    ? await requirePermission(request, env, "chatBroadcast")
    : await requirePermission(request, env, "chatModeration");
  let deleted = 1;
  let deletedCopies = [];
  if (broadcastId) {
    const copies = await all(env,
      "SELECT id, user_id, audio_key, attach_key "
      + "FROM admin_thread_messages WHERE broadcast_id = ?",
      broadcastId);
    deletedCopies = copies;
    deleted = copies.length;
    const audioKeys = [...new Set(copies.map((r) => r.audio_key)
      .filter(Boolean))];
    const attachKeys = [...new Set(copies.map((r) => r.attach_key)
      .filter(Boolean))];
    await run(env,
      "DELETE FROM admin_thread_messages WHERE broadcast_id = ?",
      broadcastId);
    for (const key of audioKeys) {
      const shared = await first(env,
        "SELECT COUNT(*) AS n FROM admin_thread_messages "
        + "WHERE audio_key = ?", key);
      if (!shared || Number(shared.n) === 0) {
        await deleteVoiceObjects(env, [key]);
      }
    }
    for (const key of attachKeys) {
      const shared = await first(env,
        "SELECT COUNT(*) AS n FROM admin_thread_messages "
        + "WHERE attach_key = ?", key);
      if (!shared || Number(shared.n) === 0) {
        await deleteAttachmentObject(env, { attach_key: key });
      }
    }
  } else {
    const shared = row.audio_key ? await first(env,
      `SELECT COUNT(*) AS n FROM admin_thread_messages
        WHERE audio_key = ? AND id != ?`, row.audio_key, messageId)
      : null;
    if (!shared || Number(shared.n) === 0) {
      await deleteVoiceObjects(env, [row.audio_key]);
    }
    if (row.attach_key) {
      const sharedAttach = await first(env,
        `SELECT COUNT(*) AS n FROM admin_thread_messages
          WHERE attach_key = ? AND id != ?`,
        row.attach_key, messageId);
      if (!sharedAttach || Number(sharedAttach.n) === 0) {
        await deleteAttachmentObject(env, row);
      }
    }
    await run(env, "DELETE FROM admin_thread_messages WHERE id = ?",
      messageId);
  }
  const member = await getUserById(env, userId).catch(() => null);
  // Shade removal: an official message leaves every member's
  // notification shade; a single thread message leaves that
  // member's (and the Admin team's) shade.
  if (broadcastId) {
    await schedulePush(ctx, notifyDeletedOfficial(env, {
      copies: deletedCopies.map((c) => ({
        userId: c.user_id, messageId: c.id })),
      broadcastId,
    }));
  } else {
    await schedulePush(ctx, notifyDeletedAdminThread(env,
      { userId, messageId }));
  }
  await logSecurityEvent(env, "chat_thread_message_deleted",
    broadcastId
      ? `An official message was deleted for all users by ${admin.email}`
      : `A message in ${member?.name || "a member"}'s thread `
        + `was deleted by ${admin.email}`, "", userId);
  return ok({
    deleted: true, deletedCount: deleted,
    audioDeleted: Boolean(row.has_audio),
    message: broadcastId
      ? "Official message deleted for all users."
      : "Message deleted.",
  });
}

/**
 * Clear one member's admin thread (admin only, chatModeration):
 * hard-delete every message row in the thread, including all voice
 * note audio blobs, so the hosting space is freed at once. The
 * member cannot clear their own thread.
 */
export async function adminClearThread(request, env, userId, ctx) {
  const admin = await requireChatAdmin(request, env);
  const target = await getUserById(env, userId);
  if (!target) throw new ApiError(404, "user_not_found", "User not found.");
  const count = await first(env,
    `SELECT COUNT(*) AS n,
       SUM(CASE WHEN (audio_base64 IS NOT NULL AND audio_base64 != '')
         OR (audio_key IS NOT NULL AND audio_key != '')
         THEN 1 ELSE 0 END) AS voice
     FROM admin_thread_messages WHERE user_id = ?`, userId);
  const keyRows = await all(env,
    `SELECT audio_key FROM admin_thread_messages
     WHERE user_id = ? AND audio_key IS NOT NULL AND audio_key != ''`,
    userId);
  for (const r of keyRows) {
    const shared = await first(env,
      `SELECT COUNT(*) AS n FROM admin_thread_messages
        WHERE audio_key = ? AND user_id != ?`,
      r.audio_key, userId);
    if (!shared || Number(shared.n) === 0) {
      await deleteVoiceObjects(env, [r.audio_key]);
    }
  }
  await run(env,
    "DELETE FROM admin_thread_messages WHERE user_id = ?", userId);
  const deleted = Number(count?.n) || 0;
  const voice = Number(count?.voice) || 0;
  await logSecurityEvent(env, "chat_thread_cleared",
    `${deleted} messages, ${voice} voice notes, thread of `
    + `${target.name} <${target.email}> by ${admin.email}`, "", userId);
  await alertOwnerOfAdminAction(env, admin,
    `cleared ${target.name}'s admin thread (${deleted} messages deleted)`);
  await schedulePush(ctx, notifyDeletedAdminThread(env,
    { userId, clearAll: true }));
  return ok({
    cleared: true, deletedMessages: deleted, deletedVoiceNotes: voice,
    message: "Chat cleared. All messages and voice notes deleted.",
  });
}

/** Delete every Admin-team thread message row plus its stored
 *  voice/file objects. Returns counts. Shared by Clear chats
 *  (inbox names kept) and Delete chats (names removed too). */
async function deleteAllThreadMessages(env) {
  const count = await first(env,
    `SELECT COUNT(*) AS n, COUNT(DISTINCT user_id) AS inboxes
     FROM admin_thread_messages`);
  const fileRows = await all(env,
    `SELECT audio_key, attach_key FROM admin_thread_messages
     WHERE (audio_key IS NOT NULL AND audio_key != '')
        OR (attach_key IS NOT NULL AND attach_key != '')`);
  await deleteVoiceObjects(env, fileRows.map((r) => r.audio_key));
  for (const r of fileRows) await deleteAttachmentObject(env, r);
  await run(env, "DELETE FROM admin_thread_messages");
  return {
    deleted: Number(count?.n) || 0,
    inboxes: Number(count?.inboxes) || 0,
  };
}

/**
 * Combined Admin-team feed (owner order 2026-12-22): every
 * member's messages to the Admin team in one ordered feed,
 * like Public Chat. Member side is unchanged: each member
 * still has only their own private thread. There is no
 * Direct send from the feed writing box broadcasts to all
 * approved users (adminChatBroadcast); long-press Reply goes
 * through the per-member thread endpoint, only to that member.
 */
export async function adminChatFeed(request, env, url, ctx) {
  const admin = await requireChatAdmin(request, env, "read");
  const after = Number.parseInt(url.searchParams.get("after") || "", 10);
  const before = Number.parseInt(url.searchParams.get("before") || "", 10);
  const cols = THREAD_COLS.split(", ").map((c) =>
    c.includes(" AS ") || c.startsWith("(") ? c : "m." + c)
    .join(", ");
  const select = `SELECT ${cols}, u.name AS member_name,
      u.last_seen_at AS member_last_seen_at,
      u.presence_visibility AS member_presence_visibility,
      u.presence_state AS member_presence_state,
      u.last_country AS member_country, u.whatsapp AS member_whatsapp,
      (SELECT COUNT(*) FROM admin_thread_messages b
        WHERE b.broadcast_id = m.broadcast_id
          AND COALESCE(m.broadcast_id,'') != '')
        AS broadcast_recipients,
      (SELECT COUNT(*) FROM admin_thread_messages b
        WHERE b.broadcast_id = m.broadcast_id
          AND COALESCE(m.broadcast_id,'') != ''
          AND b.read_by_user_at IS NOT NULL)
        AS broadcast_read
    FROM admin_thread_messages m
    JOIN users u ON u.id = m.user_id
    WHERE (COALESCE(m.broadcast_id,'') = ''
      OR m.seq = (SELECT MIN(seq) FROM admin_thread_messages
                   WHERE broadcast_id = m.broadcast_id))
      ${canSeePersonalReports(admin) ? ""
        : "AND NOT (m.kind = 'report' AND COALESCE(m.report_source,'') = 'personal')"}`;
  let rows;
  if (Number.isFinite(after) && after > 0) {
    rows = await all(env,
      `${select} AND m.seq > ? ORDER BY m.seq ASC LIMIT 100`,
      after);
  } else if (Number.isFinite(before) && before > 0) {
    rows = await all(env,
      `${select} AND m.seq < ? ORDER BY m.seq DESC LIMIT ?`,
      before, PAGE);
    rows.reverse();
  } else {
    rows = await all(env,
      `${select} ORDER BY m.seq DESC LIMIT ?`, PAGE);
    rows.reverse();
  }
  let hasOlder = false;
  if (rows.length) {
    const older = await first(env,
      "SELECT seq FROM admin_thread_messages WHERE seq < ? LIMIT 1",
      rows[0].seq);
    hasOlder = Boolean(older);
  }
  // Reading the feed is reading these messages: clear their
  // unread now (response below still carries the pre-mark
  // unread flags for first-unread focus).
  await markAdminFeedRead(env, admin, rows, ctx);
  return ok({
    messages: rows.map((r) => {
      const official = Boolean(r.broadcast_id);
      return {
        ...threadOut(r),
        // An official message belongs to all members, never
        // to the representative row's member (owner fault
        // 2026-12-25: "View conversation with <one member>"
        // on an official message). No single userId/name.
        userId: official ? "" : r.user_id,
        memberName: official ? "All approved members"
          : r.member_name,
        ...(official ? {
          recipients: Number(r.broadcast_recipients || 0),
          readCount: Number(r.broadcast_read || 0),
        } : {}),
        unread: r.sender_type === "user" && !r.read_by_admin_at,
        presence: official
          ? { online: false, lastSeenAt: null, visible: false }
          : presenceOut({
            last_seen_at: r.member_last_seen_at,
            presence_visibility: r.member_presence_visibility,
            presence_state: r.member_presence_state,
          }, "admin"),
        ...(official ? {} : countryFields(resolveCountry({
          connectionCode: r.member_country,
          whatsapp: r.member_whatsapp,
        }))),
      };
    }),
    hasOlder,
  });
}

/**
 * Clear Public chat FOR USERS (admin, chatModeration; owner
 * order 2026-12-22): messages disappear from members' side
 * for privacy but remain on hosting for the Admin team.
 * Clear from hosting (adminClearPublicChat) deletes fully.
 * Ordinary members only ever have Clear chat for me.
 */
export async function adminClearPublicChatForUsers(request, env, ctx) {
  const admin = await requireChatAdmin(request, env);
  const count = await first(env,
    `SELECT COUNT(*) AS n FROM chat_messages
      WHERE COALESCE(hidden_from_users,0) = 0`);
  await run(env,
    "UPDATE chat_messages SET hidden_from_users = 1 "
    + "WHERE COALESCE(hidden_from_users,0) = 0");
  const hidden = Number(count?.n) || 0;
  await logSecurityEvent(env, "chat_public_cleared_for_users",
    `${hidden} messages hidden from users by ${admin.email}`,
    "", null);
  await alertOwnerOfAdminAction(env, admin,
    `cleared Public chat for users (${hidden} messages hidden, `
    + "kept on hosting)");
  await schedulePush(ctx, notifyDeletedPublicChat(env,
    { clearAll: true }));
  return ok({
    cleared: true, hiddenMessages: hidden,
    message: "Public chat cleared for users. Messages are "
      + "hidden from members and kept on hosting.",
  });
}

/**
 * Clear chats (admin, chatModeration; owner order 2026-12-22):
 * every message inside every Admin-team inbox is deleted,
 * including voice/file objects, but the inbox name list stays.
 */
export async function adminClearAllThreads(request, env, ctx) {
  const admin = await requireChatAdmin(request, env);
  const now = nowIso();
  await run(env,
    `INSERT OR REPLACE INTO admin_thread_inboxes (user_id, cleared_at)
     SELECT DISTINCT user_id, ? FROM admin_thread_messages`, now);
  const { deleted, inboxes } = await deleteAllThreadMessages(env);
  await logSecurityEvent(env, "chat_threads_cleared",
    `${deleted} messages in ${inboxes} inboxes by ${admin.email}`,
    "", null);
  await alertOwnerOfAdminAction(env, admin,
    `cleared all Admin team chats (${deleted} messages deleted, `
    + "inbox list kept)");
  await schedulePush(ctx, notifyDeletedAllAdminThreads(env));
  return ok({
    cleared: true, deletedMessages: deleted, inboxesKept: inboxes,
    message: "Chats cleared. All messages deleted; "
      + "the inbox list stays.",
  });
}

/**
 * Delete chats (admin, chatDeleteAll right, default off, only
 * Owner may grant it; owner order 2026-12-22): chats are removed
 * with their messages and stored voice/file objects, so hosting
 * storage is freed and the inbox list becomes empty. Permanent.
 */
export async function adminDeleteAllThreads(request, env, ctx) {
  const admin = await requirePermission(request, env, "chatDeleteAll");
  await ensureChatTables(env);
  const { deleted, inboxes } = await deleteAllThreadMessages(env);
  const kept = await first(env,
    "SELECT COUNT(*) AS n FROM admin_thread_inboxes");
  await run(env, "DELETE FROM admin_thread_inboxes");
  const removed = inboxes + (Number(kept?.n) || 0);
  await logSecurityEvent(env, "chat_threads_deleted",
    `${deleted} messages, inboxes removed, by ${admin.email}`,
    "", null);
  await alertOwnerOfAdminAction(env, admin,
    `deleted all Admin team chats permanently `
    + `(${deleted} messages deleted)`);
  await schedulePush(ctx, notifyDeletedAllAdminThreads(env));
  return ok({
    deleted: true, deletedMessages: deleted,
    message: "Chats deleted permanently, with all messages, "
      + "voice notes and files.",
  });
}

/** The admin's linked public-app account, or a plain refusal.
 *  Messages from BCW Admin into Public chat appear under this
 *  person's own name with their Owner/Admin label (owner order
 *  2026-12-22). Identity comes from the server-side link only. */
async function requireLinkedMember(env, admin) {
  if (!admin.linked_user_id) {
    throw new ApiError(403, "admin_not_linked",
      "Your Admin account is not linked to a member account yet. "
      + "Ask the Owner to link your account first, then you can "
      + "write in Public chat from BCW Admin.");
  }
  const user = await getUserById(env, admin.linked_user_id);
  if (!user || user.status !== "approved") {
    throw new ApiError(403, "admin_not_linked",
      "Your linked member account is not approved. Ask the Owner "
      + "to check your account link.");
  }
  return user;
}
function adminLabelOf(admin) {
  return admin.role === "owner" ? "Owner" : "Admin";
}
function adminPublicMessageOut(admin, user, id, seq, body, extra = {}) {
  return {
    id, seq: seq || 0, userId: user.id, name: user.name,
    body, createdAt: nowIso(), mine: true, muted: false,
    adminTag: true,
    adminRole: admin.role === "owner" ? "owner" : "admin",
    adminTagLabel: adminLabelOf(admin),
    ...extra,
  };
}

/** Send text into Public chat from BCW Admin (chatReply right;
 *  owner always). Appears under the admin's own linked name with
 *  the Owner/Admin label always shown. */
export async function adminPublicChatSend(request, env, ctx) {
  const admin = await requireChatAdmin(request, env, "reply");
  const user = await requireLinkedMember(env, admin);
  const text = cleanBody(await readBody(request, 8192));
  await rateLimit(env, `chat-admin-public:${admin.id}`, 60, 60);
  const id = crypto.randomUUID();
  const inserted = await first(env,
    `INSERT INTO chat_messages
       (id, user_id, body, created_at, admin_label)
     VALUES (?, ?, ?, ?, ?) RETURNING seq`,
    id, user.id, text, nowIso(), adminLabelOf(admin));
  await schedulePush(ctx, notifyPublicChat(env,
    { sender: user, text, messageId: id }));
  return ok({ message: adminPublicMessageOut(
    admin, user, id, inserted?.seq, text) }, 201);
}

/** Send a voice note into Public chat from BCW Admin. */
export async function adminPublicChatVoiceSend(request, env, ctx) {
  const admin = await requireChatAdmin(request, env, "reply");
  const user = await requireLinkedMember(env, admin);
  const voice = await readVoiceUpload(request, true);
  await rateLimit(env, `chat-admin-public-voice:${admin.id}`, 30, 60);
  const id = crypto.randomUUID();
  const stored = await storeVoiceAudio(env, id, voice);
  const inserted = await first(env,
    `INSERT INTO chat_messages
       (id, user_id, body, created_at, audio_base64, audio_key,
        audio_mime, audio_duration_ms, audio_size_bytes, admin_label)
     VALUES (?, ?, '', ?, ?, ?, ?, ?, ?, ?) RETURNING seq`,
    id, user.id, nowIso(), stored.base64, stored.key, voice.mime,
    voice.durationMs, voice.sizeBytes, adminLabelOf(admin));
  await schedulePush(ctx, notifyPublicChat(env,
    { sender: user, text: "Voice note", messageId: id }));
  return ok({ message: adminPublicMessageOut(
    admin, user, id, inserted?.seq, "",
    { kind: "voice", type: "voice", hasAudio: true,
      audioDurationMs: voice.durationMs,
      durationMs: voice.durationMs }) }, 201);
}

/** Create a poll in Public chat from BCW Admin: Owner only
 *  (owner order 2026-12-22), server-enforced. */
export async function adminPublicChatPollSend(request, env, ctx) {
  const admin = await requireChatAdmin(request, env, "reply");
  if (admin.role !== "owner") {
    throw new ApiError(403, "poll_owner_only",
      "Creating a poll from BCW Admin is for the Owner only. "
      + "You can create a poll from the BCW Tools Pro app.");
  }
  const user = await requireLinkedMember(env, admin);
  await rateLimit(env, `chat-admin-public-poll:${admin.id}`, 10, 3600);
  const input = cleanPollInput(await readBody(request, 8192));
  // Owner order 2026-12-22: a poll created by the Owner from
  // BCW Admin is the official poll - pinned at the top, no
  // 48-hour auto-end, only the Owner ends or deletes it.
  const poll = await createPollRows(env, "public", user.id,
    user.name, input, true);
  const id = crypto.randomUUID();
  const inserted = await first(env,
    `INSERT INTO chat_messages
       (id, user_id, body, created_at, attach_kind, attach_name,
        poll_id, admin_label)
     VALUES (?, ?, ?, ?, 'poll', ?, ?, ?) RETURNING seq`,
    id, user.id, input.description, nowIso(), input.title, poll.id,
    adminLabelOf(admin));
  await linkPollMessage(env, poll.id, id);
  await sweepExpiredPolls(env, ctx);
  await notifyPollCreated(env, ctx,
    { id: poll.id, title: input.title }, user);
  return ok({
    message: adminPublicMessageOut(
      admin, user, id, inserted?.seq, input.description,
      { attachment: { kind: "poll", pollId: poll.id,
          name: input.title } }),
    poll: await pollOut(env,
      await first(env, "SELECT * FROM polls WHERE id = ?", poll.id),
      user.id),
  }, 201);
}

/** View polls from BCW Admin (same list as public app). */
export async function adminPublicPollsList(request, env, url, match, ctx) {
  const admin = await requireChatAdmin(request, env, "read");
  const user = await requireLinkedMember(env, admin);
  await sweepExpiredPolls(env, ctx);
  const { listPolls } = await import("./polls.js");
  return ok({ polls: await listPolls(env, "public", user.id) });
}
export async function adminPollDetail(request, env, pollId, ctx) {
  const admin = await requireChatAdmin(request, env, "read");
  const user = await requireLinkedMember(env, admin);
  const { getPoll } = await import("./polls.js");
  const poll = await getPoll(env, pollId);
  await sweepExpiredPolls(env, ctx);
  return ok({ poll: await pollOut(env, poll, user.id) });
}
export async function adminPollVote(request, env, pollId, ctx) {
  const admin = await requireChatAdmin(request, env, "reply");
  const user = await requireLinkedMember(env, admin);
  const { getPoll, voteOnPoll, notifyPoll } =
    await import("./polls.js");
  const poll = await getPoll(env, pollId);
  if (poll.scope !== "public") {
    throw new ApiError(403, "poll_room_only",
      "Vote in this poll from inside the Live Voice Room.");
  }
  const body = await readBody(request, 4096);
  const optionId = cleanString(pick(body, "optionId", "option_id"), 100);
  const fresh = await voteOnPoll(env, poll, user.id, optionId);
  if (fresh.voteAnnounce) {
    await notifyPoll(env, ctx, {
      type: "vote", pollId: poll.id,
      actorId: user.id, actorName: user.name || "Member",
      excludeUserId: user.id,
      title: "Poll vote",
      message: `${user.name || "Member"} voted on `
        + `${poll.creator_name || "Member"}'s poll `
        + `"${poll.title}"`
        + (fresh.voteAnnounce.optionText
          ? `: ${fresh.voteAnnounce.optionText}` : "") + ".",
    });
  }
  delete fresh.voteAnnounce;
  return ok({ poll: fresh, message: "Vote saved." });
}
export async function adminPollClose(request, env, pollId, ctx) {
  const admin = await requireChatAdmin(request, env, "reply");
  const user = await requireLinkedMember(env, admin);
  const { getPoll, notifyPollEnded } = await import("./polls.js");
  const poll = await getPoll(env, pollId);
  if (poll.official && admin.role !== "owner") {
    throw new ApiError(403, "poll_official_owner_only",
      "This is an official poll. Only the Owner can end it.");
  }
  if (poll.creator_id !== user.id && admin.role !== "owner"
      && !effectivePermissions(admin).chatModeration) {
    throw new ApiError(403, "poll_close_not_allowed",
      "Only the member who made this poll, or the Admin team "
      + "with chat moderation, can close it.");
  }
  if (!poll.closed_at) {
    await run(env,
      `UPDATE polls SET closed_at = ?, closed_by = ?,
         end_notified_at = ? WHERE id = ?`,
      nowIso(), user.id, nowIso(), pollId);
    poll.closed_at = nowIso();
    await notifyPollEnded(env, ctx, poll, user);
  }
  return ok({
    poll: await pollOut(env, poll, user.id),
    message: "Poll closed. Results stay visible.",
  });
}

/** Delete a poll from BCW Admin (owner order 2026-12-22):
 *  Owner always; a team admin needs the pollDelete right
 *  (default off, only Owner grants it). An official Owner poll
 *  can never be deleted by a team admin. */
export async function adminPollDelete(request, env, pollId) {
  const admin = await requirePermission(request, env,
    "pollDelete", "chatReply");
  await ensureChatTables(env);
  const { getPoll, deletePollRows } = await import("./polls.js");
  const poll = await getPoll(env, pollId);
  if (poll.official && admin.role !== "owner") {
    throw new ApiError(403, "poll_official_owner_only",
      "This is an official poll. Only the Owner can delete it.");
  }
  if (admin.role !== "owner"
      && !effectivePermissions(admin).pollDelete) {
    throw new ApiError(403, "poll_delete_not_allowed",
      "Deleting polls needs the Delete polls right, "
      + "which the Owner gives.");
  }
  await deletePollRows(env, poll);
  return ok({ deleted: true, message: "Poll deleted." });
}

/** Pin / unpin the official poll (Owner only, 2026-12-22).
 *  Unpinning an ended official poll drops it to its end-time
 *  place in the list; pinning puts it back on top. */
export async function adminPollPin(request, env, pollId, pinned) {
  const admin = await requireChatAdmin(request, env, "reply");
  if (admin.role !== "owner") {
    throw new ApiError(403, "poll_official_owner_only",
      "Only the Owner can pin or unpin the official poll.");
  }
  const user = await requireLinkedMember(env, admin);
  const { getPoll, pollOut } = await import("./polls.js");
  const poll = await getPoll(env, pollId);
  if (!poll.official) {
    throw new ApiError(400, "poll_not_official",
      "Only an official poll can be pinned at the top.");
  }
  await run(env, "UPDATE polls SET pinned = ? WHERE id = ?",
    pinned ? 1 : 0, pollId);
  poll.pinned = pinned ? 1 : 0;
  return ok({
    poll: await pollOut(env, poll, user.id),
    message: pinned
      ? "Official poll pinned at the top."
      : "Official poll unpinned. It now sits in the list "
        + "by the time it ended.",
  });
}

/**
 * Online members list from BCW Admin (owner order 2026-12-22):
 * same unified public-app presence; profiles are clickable in
 * the Admin app only. viewUsers right; Owner always.
 */
export async function adminOnlineMembersList(request, env) {
  await requirePermission(request, env, "viewUsers");
  await ensureChatTables(env);
  await ensurePresenceColumns(env);
  const rows = await all(env,
    `SELECT u.id AS user_id, u.name AS name, u.email AS email,
       u.status AS status,
       u.last_seen_at AS last_seen_at,
       u.presence_visibility AS presence_visibility,
       u.presence_state AS presence_state,
       u.last_country AS last_country, u.whatsapp AS whatsapp,
       (a.id IS NOT NULL) AS admin_tag, a.role AS admin_role
     FROM users u
     LEFT JOIN admins a ON a.linked_user_id = u.id
       AND a.status = 'active' AND a.show_admin_tag = 1
       AND a.identity_confirmed_at IS NOT NULL
       AND u.email_verified_at IS NOT NULL
     WHERE u.status = 'approved' AND ${onlineWhere("u")}
     ORDER BY u.name COLLATE NOCASE ASC LIMIT 200`,
    ...onlineCutoffs());
  return ok({
    members: rows.map((r) => ({
      id: r.user_id, userId: r.user_id, name: r.name,
      email: r.email, status: r.status,
      adminTag: Boolean(r.admin_tag),
      adminTagLabel: r.admin_tag
        ? (r.admin_role === "owner" ? "Owner" : "Admin") : "",
      presence: presenceOut(r, "admin"),
      ...countryFields(resolveCountry({
        connectionCode: r.last_country, whatsapp: r.whatsapp,
      })),
    })),
  });
}

/**
 * Online members list (owner order 2026-12-22): tapping the
 * Home online count. Feature control "online-members-list"
 * starts Off/Coming soon for ordinary members; Owner and
 * Admin-tagged members open it (assertFeatureOn). Presence
 * privacy: ordinary viewers see only members whose choice is
 * "everyone" (plus themselves); Owner/Admin-tagged viewers
 * see everyone, as in BCW Admin. Profiles open from the list;
 * email/WhatsApp are never in this response.
 */
export async function onlineMembersList(request, env) {
  const { user } = await requireApprovedUser(request, env);
  await ensureChatTables(env);
  const role = await linkedAdminRole(env, user);
  if (!role) {
    // Owner-made Testers see the list without Coming soon
    // (owner order 2026-12-22), like Owner/Admin team.
    let isTester = false;
    try {
      const { getJsonSetting } = await import("./db.js");
      const ids = await getJsonSetting(env, "update_testers", []);
      isTester = Array.isArray(ids)
        && ids.map(String).includes(String(user.id));
    } catch { isTester = false; }
    if (!isTester) {
      await assertFeatureOn(env, "online-members-list",
        "Online members list", user.id);
    }
  }
  await ensurePresenceColumns(env);
  const rows = await all(env,
    `SELECT u.id AS user_id, u.name AS name,
       u.last_seen_at AS last_seen_at,
       u.presence_visibility AS presence_visibility,
       u.presence_state AS presence_state,
       u.last_country AS last_country, u.whatsapp AS whatsapp,
       (a.id IS NOT NULL) AS admin_tag, a.role AS admin_role
     FROM users u
     LEFT JOIN admins a ON a.linked_user_id = u.id
       AND a.status = 'active' AND a.show_admin_tag = 1
       AND a.identity_confirmed_at IS NOT NULL
       AND u.email_verified_at IS NOT NULL
     WHERE u.status = 'approved' AND ${onlineWhere("u")}
       AND (? = 1 OR u.id = ?
         OR COALESCE(u.presence_visibility, 'everyone')
            = 'everyone')
     ORDER BY u.name COLLATE NOCASE ASC LIMIT 200`,
    ...onlineCutoffs(), role ? 1 : 0, user.id);
  return ok({
    // Every member who can see this list may tap a name to
    // open that profile (owner order 2026-12-24, for friend
    // requests); email/WhatsApp are never shown there.
    canOpenProfiles: true,
    members: rows.map((r) => ({
      userId: r.user_id, name: r.name,
      adminTag: Boolean(r.admin_tag),
      adminTagLabel: r.admin_tag
        ? (r.admin_role === "owner" ? "Owner" : "Admin") : "",
      presence: presenceOut(r, role ? "admin" : "public"),
      ...countryFields(resolveCountry({
        connectionCode: r.last_country, whatsapp: r.whatsapp,
      })),
      mine: r.user_id === user.id,
    })),
  });
}

/**
 * Block/unblock a member from messaging the admin team (thread
 * button in BCW Admin). Separate from the public chat mute and from
 * the account block: the member's text and voice sends are rejected
 * with a plain notice, while admin replies remain allowed.
 */
export async function adminSetAdminThreadBlock(request, env, userId,
                                               blocked) {
  const admin = await requireChatAdmin(request, env);
  const target = await getUserById(env, userId);
  if (!target) throw new ApiError(404, "user_not_found", "User not found.");
  if (blocked) {
    await run(env,
      `INSERT INTO admin_thread_blocks (user_id, blocked_by, created_at)
       VALUES (?, ?, ?)
       ON CONFLICT(user_id) DO UPDATE SET
         blocked_by = excluded.blocked_by,
         created_at = excluded.created_at`,
      userId, admin.id, nowIso());
  } else {
    await run(env, "DELETE FROM admin_thread_blocks WHERE user_id = ?",
      userId);
  }
  await logSecurityEvent(env,
    blocked ? "admin_thread_blocked" : "admin_thread_unblocked",
    `${target.name} <${target.email}> by ${admin.email}`, "", userId);
  return ok({
    adminThreadBlocked: blocked, userId,
    message: blocked
      ? `${target.name} is blocked from messaging the admin team. `
        + "You can still reply to them."
      : `${target.name} can message the admin team again.`,
  });
}

// ---------- Reports hub (Admin Chat area) ----------
// All report categories together (owner order 2026-12-24):
// Personal message, Public message, Live Voice Room, and any
// future category. Personal reports are Owner + the
// personalReports right only (default Off); public/voice
// reports follow reportsModeration (voice also
// voiceRoomModeration, so the old Room reports screen could
// connect here instead of duplicating). Status sent/seen/
// resolved; decisions are logged and the reporter notified.
// Per-mic audio evidence is NOT built; voice reports carry a
// text snapshot only.
async function requireReportsAdmin(request, env) {
  const admin = await requirePermission(request, env,
    "reportsModeration", "personalReports",
    "voiceRoomModeration");
  await ensureChatTables(env);
  return admin;
}
function reportAccess(admin) {
  const owner = admin.role === "owner";
  return {
    personal: owner || hasPermission(admin, "personalReports"),
    public: owner || hasPermission(admin, "reportsModeration"),
    voice: owner || hasPermission(admin, "reportsModeration")
      || hasPermission(admin, "voiceRoomModeration"),
  };
}

export async function adminReports(request, env) {
  const admin = await requireReportsAdmin(request, env);
  const access = reportAccess(admin);
  const msgRows = (access.personal || access.public)
    ? await all(env,
    `SELECT m.id, m.user_id, m.sender_name, m.body, m.created_at,
       m.read_by_admin_at, m.report_status, m.report_resolved_at,
       m.report_author_name, m.report_body, m.report_source,
       m.report_author_id, m.report_message_id,
       m.report_resolved_by, m.report_action_log
     FROM admin_thread_messages m
     WHERE m.kind = 'report' AND m.sender_type = 'user'
       ${access.personal && access.public ? ""
         : access.personal
           ? "AND COALESCE(m.report_source,'') = 'personal'"
           : "AND COALESCE(m.report_source,'') != 'personal'"}
     ORDER BY m.seq DESC LIMIT 200`)
    : [];
  let voiceRows = [];
  if (access.voice) {
    try {
      voiceRows = await all(env,
        `SELECT * FROM voice_room_reports
         ORDER BY created_at DESC LIMIT 200`);
    } catch { voiceRows = []; }
  }
  const reports = [
    ...msgRows.map((r) => ({
      id: r.id,
      type: r.report_source === "personal"
        ? "personal" : "message",
      category: r.report_source === "personal"
        ? "Personal message" : "Public message",
      reporterId: r.user_id, reporterName: r.sender_name || "",
      targetId: r.report_author_id || "",
      targetName: r.report_author_name || "",
      reportedMessageId: r.report_message_id || "",
      resolvedBy: r.report_resolved_by || "",
      actionLog: r.report_action_log || "",
      detail: r.body || "", snapshotBody: r.report_body || "",
      status: r.report_status === "resolved" ? "resolved"
        : r.report_status === "dismissed" ? "dismissed"
        : r.read_by_admin_at ? "seen" : "sent",
      createdAt: r.created_at,
      seenAt: r.read_by_admin_at || null,
      resolvedAt: r.report_resolved_at || null,
    })),
    ...voiceRows.map((r) => ({
      id: r.id, type: "voice-room",
      category: "Live Voice Room",
      reporterId: r.reporter_id, reporterName: r.reporter_name || "",
      targetId: r.target_id || "",
      targetName: r.target_name || "",
      reportedMessageId: r.message_id || "",
      resolvedBy: r.resolved_by || "",
      actionLog: r.action_log || "",
      detail: r.reason || "", snapshotBody: r.snapshot_body || "",
      status: r.status === "resolved" ? "resolved"
        : r.status === "dismissed" ? "dismissed"
        : r.read_by_admin_at ? "seen" : "sent",
      createdAt: r.created_at,
      seenAt: r.read_by_admin_at || null,
      resolvedAt: r.resolved_at || null,
    })),
  ].sort((a, b) =>
    String(b.createdAt).localeCompare(String(a.createdAt)));
  // Reported content kind so Admin can play/open it in the
  // small Admin environment (owner order 2026-12-24).
  // Batched lookups: no per-report query (smooth hub).
  for (const r of reports) {
    r.reportedKind = "text";
    r.reportedName = "";
  }
  const personalIds = reports
    .filter((r) => r.type === "personal" && r.reportedMessageId)
    .map((r) => r.reportedMessageId);
  const publicIds = reports
    .filter((r) => r.type === "message" && r.reportedMessageId)
    .map((r) => r.reportedMessageId);
  try {
    if (personalIds.length) {
      const marks = personalIds.map(() => "?").join(",");
      const rows = await all(env,
        `SELECT id, kind, attach_kind, attach_name
           FROM personal_messages WHERE id IN (${marks})`,
        ...personalIds);
      const byId = new Map(rows.map((x) => [x.id, x]));
      for (const r of reports) {
        const orig = byId.get(r.reportedMessageId);
        if (orig && r.type === "personal") {
          r.reportedKind = orig.kind || "text";
          r.reportedName = orig.attach_name || "";
        }
      }
    }
    if (publicIds.length) {
      const marks = publicIds.map(() => "?").join(",");
      const rows = await all(env,
        `SELECT id, attach_kind, attach_name,
           (audio_base64 IS NOT NULL
             OR audio_key IS NOT NULL) AS has_audio
           FROM chat_messages WHERE id IN (${marks})`,
        ...publicIds);
      const byId = new Map(rows.map((x) => [x.id, x]));
      for (const r of reports) {
        const orig = byId.get(r.reportedMessageId);
        if (orig && r.type === "message") {
          r.reportedKind = orig.attach_kind ? "attach"
            : orig.has_audio ? "voice" : "text";
          r.reportedName = orig.attach_name || "";
        }
      }
    }
  } catch { /* originals may be gone; snapshots remain */ }
  // Previous reports about the same member (audit context).
  const byTarget = {};
  for (const r of reports) {
    if (r.targetId) byTarget[r.targetId] =
      (byTarget[r.targetId] || 0) + 1;
  }
  for (const r of reports) {
    r.previousReports = r.targetId
      ? Math.max(0, (byTarget[r.targetId] || 1) - 1) : 0;
  }
  const categories = {};
  for (const r of reports) {
    categories[r.category] = (categories[r.category] || 0) + 1;
  }
  return ok({ reports, total: reports.length, categories,
    open: reports.filter((r) => r.status !== "resolved"
      && r.status !== "dismissed").length,
    canDeleteReports: admin.role === "owner" });
}

const REPORT_ACTIONS = ["seen", "resolve", "dismiss", "warn",
  "delete-message", "mute", "suspend", "ban"];

async function appendReportLog(env, type, id, entry) {
  const table = type === "voice-room"
    ? "voice_room_reports" : "admin_thread_messages";
  const col = type === "voice-room"
    ? "action_log" : "report_action_log";
  try {
    const cols = await all(env, `PRAGMA table_info(${table})`);
    if (cols.length && !cols.some((c) => c.name === col)) {
      await run(env, `ALTER TABLE ${table} ADD COLUMN ${col} `
        + "TEXT NOT NULL DEFAULT ''");
    }
    const row = await first(env,
      `SELECT ${col} AS log FROM ${table} WHERE id = ?`, id);
    let list = [];
    try { list = JSON.parse(row?.log || "[]"); } catch { list = []; }
    if (!Array.isArray(list)) list = [];
    list.push(entry);
    await run(env, `UPDATE ${table} SET ${col} = ? WHERE id = ?`,
      JSON.stringify(list.slice(-30)), id);
  } catch { /* audit column is additive; never block the action */ }
}

async function ensureSuspendColumn(env) {
  const cols = await all(env, "PRAGMA table_info(users)");
  if (cols.length
      && !cols.some((c) => c.name === "suspended_until")) {
    await run(env,
      "ALTER TABLE users ADD COLUMN suspended_until TEXT")
      .catch(() => {});
  }
}

export async function adminReportAction(request, env, type, id,
    action, ctx) {
  const admin = await requireReportsAdmin(request, env);
  if (!REPORT_ACTIONS.includes(action)) {
    throw new ApiError(400, "report_action_invalid",
      "Unknown report action.");
  }
  const body = await readBody(request, 4096).catch(() => ({}));
  const days = Math.min(365, Math.max(1,
    Number(pick(body, "days")) || 7));
  const access = reportAccess(admin);
  let reporterId = "", targetId = "", targetName = "";
  let label = "", reportedMessageId = "", personal = false;
  if (type === "message" || type === "personal") {
    const row = await first(env,
      `SELECT * FROM admin_thread_messages
       WHERE id = ? AND kind = 'report'`, id);
    if (!row) throw new ApiError(404, "report_not_found",
      "Report not found.");
    personal = isPersonalReport(row);
    if (personal ? !access.personal : !access.public) {
      throw new ApiError(403, "permission_denied",
        "You do not have permission for this report. "
        + "Ask the owner to turn it on in Admin team, Rights.");
    }
    reporterId = row.user_id;
    targetId = row.report_author_id || "";
    targetName = row.report_author_name || "";
    reportedMessageId = row.report_message_id || "";
    label = personal ? "Personal message report"
      : "Public message report";
  } else if (type === "voice-room") {
    if (!access.voice) {
      throw new ApiError(403, "permission_denied",
        "You do not have permission for this report.");
    }
    let row = null;
    try {
      row = await first(env,
        "SELECT * FROM voice_room_reports WHERE id = ?", id);
    } catch { row = null; }
    if (!row) throw new ApiError(404, "report_not_found",
      "Report not found.");
    reporterId = row.reporter_id;
    targetId = row.target_id || "";
    targetName = row.target_name || "";
    reportedMessageId = row.message_id || "";
    label = "Live Voice Room report";
  } else {
    throw new ApiError(404, "report_not_found", "Report not found.");
  }

  // Rights per action (owner always): warn/delete/mute need
  // chat moderation (personal reports: the personalReports
  // right itself); suspend/ban need the deleteUsers right.
  const canModerate = admin.role === "owner"
    || hasPermission(admin, "chatModeration")
    || (personal && access.personal);
  const canBan = admin.role === "owner"
    || hasPermission(admin, "deleteUsers");
  if (["warn", "delete-message", "mute"].includes(action)
      && !canModerate) {
    throw new ApiError(403, "permission_denied",
      "You do not have permission for this action. "
      + "Ask the owner to turn it on in Admin team, Rights.");
  }
  if (["suspend", "ban"].includes(action) && !canBan) {
    throw new ApiError(403, "permission_denied",
      "Suspending or banning needs the delete-users right. "
      + "Ask the owner.");
  }
  if (action !== "seen" && action !== "resolve"
      && action !== "dismiss" && !targetId) {
    throw new ApiError(400, "report_target_missing",
      "This report has no member to act on.");
  }
  // Never suspend/ban the Owner or an admin's linked account
  // from a report (same protection as member block).
  if (["suspend", "ban"].includes(action)
      && admin.role !== "owner") {
    await ensureAdminsTable(env);
    const linked = await first(env,
      `SELECT role FROM admins WHERE linked_user_id = ?
         AND status = 'active'`, targetId).catch(() => null);
    if (linked) {
      throw new ApiError(403, "admin_protected",
        "This member account belongs to the admin team. "
        + "Only the owner can suspend or ban it.");
    }
  }

  const now = nowIso();
  let outcome = "";
  if (action === "warn") {
    const text = "Warning from the admin team: a message of "
      + "yours was reported and checked. Please follow the "
      + "community rules, or stronger action may be taken. "
      + "ایڈمن ٹیم کی تنبیہ: آپ کے پیغام کی رپورٹ جانچی گئی "
      + "ہے۔ براہ کرم اصولوں کی پابندی کریں۔";
    await run(env,
      `INSERT INTO admin_thread_messages
         (id, user_id, sender_type, sender_admin_id, sender_name,
          body, created_at, read_by_admin_at)
       VALUES (?, ?, 'admin', ?, 'Admin team', ?, ?, ?)`,
      crypto.randomUUID(), targetId, admin.id, text, now, now);
    outcome = `Warning sent to ${targetName || "the member"}.`;
  } else if (action === "delete-message") {
    if (!reportedMessageId) {
      throw new ApiError(400, "report_message_missing",
        "This report has no message to delete.");
    }
    if (personal) {
      const msg = await first(env,
        "SELECT * FROM personal_messages WHERE id = ?",
        reportedMessageId).catch(() => null);
      if (msg) {
        await run(env,
          "DELETE FROM personal_messages WHERE id = ?",
          reportedMessageId);
        const { notifyDeletedPersonal } =
          await import("./push.js");
        await schedulePush(ctx, notifyDeletedPersonal(env, {
          recipientId: msg.sender_id === targetId
            ? msg.recipient_id : msg.sender_id,
          otherId: targetId, messageId: reportedMessageId,
        }));
      }
    } else if (type === "message") {
      const msg = await first(env,
        `SELECT id FROM chat_messages WHERE id = ?
           AND deleted_at IS NULL`, reportedMessageId);
      if (msg) {
        await run(env,
          `UPDATE chat_messages SET deleted_at = ?,
             deleted_by = ? WHERE id = ?`,
          now, admin.id, reportedMessageId);
        await schedulePush(ctx, notifyDeletedPublicChat(env,
          { messageIds: [reportedMessageId] }));
      }
    } else {
      throw new ApiError(400, "report_message_missing",
        "Voice Room reports have no stored message to delete.");
    }
    outcome = "The reported message has been deleted.";
  } else if (action === "mute") {
    await isMuted(env, targetId); // ensures mute_until column
    const until = new Date(Date.now() + days * 86400000)
      .toISOString();
    await run(env,
      `INSERT INTO chat_mutes (user_id, muted_by, created_at,
         mute_until) VALUES (?, ?, ?, ?)
       ON CONFLICT(user_id) DO UPDATE SET
         muted_by = excluded.muted_by,
         created_at = excluded.created_at,
         mute_until = excluded.mute_until`,
      targetId, admin.id, now, until);
    outcome = `${targetName || "The member"} is muted in `
      + `public chat for ${days} day(s).`;
  } else if (action === "suspend" || action === "ban") {
    await ensureSuspendColumn(env);
    const target = await getUserById(env, targetId);
    if (!target) throw new ApiError(404, "user_not_found",
      "Member not found.");
    const until = action === "suspend"
      ? new Date(Date.now() + days * 86400000).toISOString()
      : null;
    await run(env,
      `UPDATE users SET status = 'blocked',
         status_before_block = CASE WHEN status = 'blocked'
           THEN status_before_block ELSE status END,
         blocked_at = ?, suspended_until = ?, updated_at = ?
       WHERE id = ?`, now, until, now, targetId);
    outcome = action === "suspend"
      ? `${targetName || "The member"} is suspended for `
        + `${days} day(s).`
      : `${targetName || "The member"} is banned.`;
  }

  // Status + audit. Resolved/dismissed reports are retained
  // until the Owner deletes them; admins cannot delete/clear.
  const status = action === "resolve" ? "resolved"
    : action === "dismiss" ? "dismissed" : "";
  if (type === "voice-room") {
    if (status) {
      await run(env,
        `UPDATE voice_room_reports SET status = ?,
           resolved_at = ?, resolved_by = ?,
           read_by_admin_at = COALESCE(read_by_admin_at, ?)
         WHERE id = ?`, status, now, admin.email, now, id);
    } else {
      await run(env,
        `UPDATE voice_room_reports
         SET read_by_admin_at = COALESCE(read_by_admin_at, ?)
         WHERE id = ?`, now, id);
    }
  } else if (status) {
    await run(env,
      `UPDATE admin_thread_messages
       SET report_status = ?, report_resolved_at = ?,
           report_resolved_by = ?,
           read_by_admin_at = COALESCE(read_by_admin_at, ?)
       WHERE id = ?`, status, now, admin.email, now, id);
  } else {
    await run(env,
      `UPDATE admin_thread_messages
       SET read_by_admin_at = COALESCE(read_by_admin_at, ?)
       WHERE id = ?`, now, id);
  }
  await appendReportLog(env, type, id, {
    action, by: admin.email, at: now,
    ...(action === "mute" || action === "suspend"
      ? { days } : {}),
  });
  await logSecurityEvent(env, `report_${action}`,
    `${label} ${id} target ${targetName} by ${admin.email}`,
    "", reporterId);
  if (admin.role !== "owner"
      && ["warn", "delete-message", "mute", "suspend", "ban"]
        .includes(action)) {
    await alertOwnerOfAdminAction(env, admin,
      `${action} from a report on ${targetName || "a member"}`);
  }

  // Tell the reporter for seen/resolve/dismiss (settled).
  if (["seen", "resolve", "dismiss"].includes(action)) {
    const text = action === "resolve"
      ? "Your report has been resolved. Action has been taken "
        + "as needed. Thank you for reporting. آپ کی رپورٹ حل "
        + "ہو گئی ہے۔ ضرورت کے مطابق کارروائی ہو گئی ہے۔"
      : action === "dismiss"
        ? "Your report has been checked and closed. Thank you "
          + "for reporting. آپ کی رپورٹ جانچ کر بند کر دی "
          + "گئی ہے۔ رپورٹ کرنے کا شکریہ۔"
        : "Your report has been seen by the admin team. Action "
          + "will be taken as needed, and the outcome will be "
          + "told here. آپ کی رپورٹ ایڈمن ٹیم نے دیکھ لی ہے۔";
    if (type !== "voice-room") {
      await run(env,
        `INSERT INTO admin_thread_messages
           (id, user_id, sender_type, sender_admin_id, sender_name,
            body, created_at, read_by_admin_at)
         VALUES (?, ?, 'admin', ?, 'Admin team', ?, ?, ?)`,
        crypto.randomUUID(), reporterId, admin.id, text,
        now, now);
    }
    await schedulePush(ctx, notifyUserApproval(env, {
      userId: reporterId,
      title: action === "resolve" ? "Report resolved"
        : action === "dismiss" ? "Report closed"
        : "Report seen",
      message: action === "resolve"
        ? `Your ${label} has been resolved. Action has been `
          + "taken as needed. Thank you for reporting."
        : action === "dismiss"
          ? `Your ${label} has been checked and closed. `
            + "Thank you for reporting."
          : `Your ${label} has been seen by the admin team. `
            + "Action will be taken as needed.",
      target: type === "voice-room" ? "voice-room"
        : "admin-thread",
    }));
    outcome = action === "resolve"
      ? "Report marked resolved. The reporter has been told."
      : action === "dismiss"
        ? "Report dismissed. The reporter has been told."
        : "Report marked seen. The reporter has been told.";
  }
  return ok({ message: outcome, action });
}

/** Owner-only: delete one retained report from hosting. */
export async function adminReportDelete(request, env, type, id) {
  const admin = await requirePermission(request, env,
    "reportsModeration");
  if (admin.role !== "owner") {
    throw new ApiError(403, "owner_only",
      "Only the Owner can delete reports.");
  }
  await ensureChatTables(env);
  if (type === "voice-room") {
    await run(env,
      "DELETE FROM voice_room_reports WHERE id = ?", id)
      .catch(() => {});
  } else {
    await run(env,
      `DELETE FROM admin_thread_messages
       WHERE id = ? AND kind = 'report'`, id);
  }
  await logSecurityEvent(env, "report_deleted",
    `${type} report ${id} deleted by owner`, "", "");
  return ok({ message: "Report deleted from hosting." });
}

/** Owner-only: clear all resolved/dismissed reports. */
export async function adminReportsClearResolved(request, env) {
  const admin = await requirePermission(request, env,
    "reportsModeration");
  if (admin.role !== "owner") {
    throw new ApiError(403, "owner_only",
      "Only the Owner can clear reports.");
  }
  await ensureChatTables(env);
  const a = await run(env,
    `DELETE FROM admin_thread_messages
     WHERE kind = 'report'
       AND report_status IN ('resolved', 'dismissed')`);
  let b = null;
  try {
    b = await run(env,
      `DELETE FROM voice_room_reports
       WHERE status IN ('resolved', 'dismissed')`);
  } catch { b = null; }
  const n = Number(a?.meta?.changes || 0)
    + Number(b?.meta?.changes || 0);
  await logSecurityEvent(env, "reports_cleared",
    `${n} resolved/dismissed reports cleared by owner`, "", "");
  return ok({ message: `${n} resolved report(s) cleared `
    + "from hosting.", cleared: n });
}

/** Admin plays/opens the reported content itself (small Admin
 *  environment; documents/images open with a chooser in the
 *  app). Rights follow the report category. */
export async function adminReportMedia(request, env, type, id) {
  const admin = await requireReportsAdmin(request, env);
  const access = reportAccess(admin);
  const row = await first(env,
    `SELECT * FROM admin_thread_messages
     WHERE id = ? AND kind = 'report'`, id);
  if (!row) throw new ApiError(404, "report_not_found",
    "Report not found.");
  const personal = isPersonalReport(row);
  if (personal ? !access.personal : !access.public) {
    throw new ApiError(403, "permission_denied",
      "You do not have permission for this report.");
  }
  const messageId = row.report_message_id;
  const orig = personal
    ? await first(env,
      "SELECT * FROM personal_messages WHERE id = ?",
      messageId).catch(() => null)
    : await first(env,
      "SELECT * FROM chat_messages WHERE id = ?",
      messageId).catch(() => null);
  if (!orig) {
    throw new ApiError(404, "reported_message_gone",
      "The reported message is no longer available. "
      + "Its written snapshot stays in the report.");
  }
  if (orig.attach_kind) {
    return attachmentDownload(env, orig, request);
  }
  return audioOut(env, orig);
}
