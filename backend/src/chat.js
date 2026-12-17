// Text chat (2026-12-17): public chat for APPROVED users under their
// registration name + a private "Message Admin team" thread per user.
// Admin moderation (delete public message, mute/unmute) is gated by the
// chatModeration per-admin right; owner always passes. Text only for now
// (voice notes are a later phase). Tables are created additively on first
// use, like the admins table, so the live D1 needs no manual migration.
import { ApiError, ok, readBody, cleanString, pick, nowIso } from "./util.js";
import { all, first, run, rateLimit, logSecurityEvent, getUserById, assertFeatureOn } from "./db.js";
import { requireApprovedUser } from "./auth.js";
import { requirePermission } from "./admin.js";

export const CHAT_MAX_LENGTH = 1000;
const PAGE = 50;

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
    deleted_by TEXT
  )`);
  await run(env, "CREATE INDEX IF NOT EXISTS idx_chat_messages_user ON chat_messages (user_id, seq)");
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
    read_by_user_at TEXT
  )`);
  await run(env, "CREATE INDEX IF NOT EXISTS idx_admin_thread_user ON admin_thread_messages (user_id, seq)");
  chatTablesReady = true;
}

async function isMuted(env, userId) {
  const row = await first(env, "SELECT user_id FROM chat_mutes WHERE user_id = ?", userId);
  return Boolean(row);
}

function cleanBody(body) {
  const text = cleanString(pick(body, "body", "text", "message"), CHAT_MAX_LENGTH + 1);
  if (!text) throw new ApiError(400, "message_required", "Write a message first.");
  if (text.length > CHAT_MAX_LENGTH) {
    throw new ApiError(400, "message_too_long",
      `Message is too long. Keep it under ${CHAT_MAX_LENGTH} characters.`);
  }
  return text;
}

function publicOut(row, meId) {
  return {
    id: row.id, seq: row.seq, userId: row.user_id,
    name: row.name || "Member", body: row.body,
    createdAt: row.created_at, mine: row.user_id === meId,
    muted: Boolean(row.muted),
  };
}

const PUBLIC_SELECT = `SELECT m.seq, m.id, m.user_id, m.body, m.created_at,
    u.name AS name, (mu.user_id IS NOT NULL) AS muted
  FROM chat_messages m
  JOIN users u ON u.id = m.user_id
  LEFT JOIN chat_mutes mu ON mu.user_id = m.user_id
  WHERE m.deleted_at IS NULL`;

// ---------- Public chat (approved users) ----------

export async function publicChatList(request, env, url) {
  const { user } = await requireApprovedUser(request, env);
  await ensureChatTables(env);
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
  return ok({
    messages: rows.map((r) => publicOut(r, user.id)),
    muted: await isMuted(env, user.id),
    hasOlder,
    maxLength: CHAT_MAX_LENGTH,
  });
}

export async function publicChatSend(request, env) {
  const { user } = await requireApprovedUser(request, env);
  await assertFeatureOn(env, "public-chat", "Public chat");
  await ensureChatTables(env);
  if (await isMuted(env, user.id)) {
    throw new ApiError(403, "chat_muted",
      "You are muted in public chat by the admin team. You can still message the admin team.");
  }
  await rateLimit(env, `chat-public:${user.id}`, 15, 60);
  const text = cleanBody(await readBody(request, 8192));
  const id = crypto.randomUUID();
  const now = nowIso();
  await run(env,
    "INSERT INTO chat_messages (id, user_id, body, created_at) VALUES (?, ?, ?, ?)",
    id, user.id, text, now);
  const row = await first(env, `${PUBLIC_SELECT} AND m.id = ?`, id);
  return ok({ message: publicOut(row, user.id) }, 201);
}

// ---------- Private thread with the admin team (approved users) ----------

function threadOut(row) {
  return {
    id: row.id, seq: row.seq, senderType: row.sender_type,
    senderName: row.sender_name || (row.sender_type === "admin" ? "Admin team" : ""),
    body: row.body, createdAt: row.created_at,
  };
}

export async function adminThreadList(request, env, url) {
  const { user } = await requireApprovedUser(request, env);
  await ensureChatTables(env);
  const after = Number.parseInt(url.searchParams.get("after") || "", 10);
  const before = Number.parseInt(url.searchParams.get("before") || "", 10);
  let rows;
  if (Number.isFinite(after) && after > 0) {
    rows = await all(env,
      `SELECT * FROM admin_thread_messages WHERE user_id = ? AND seq > ?
       ORDER BY seq ASC LIMIT 100`, user.id, after);
  } else if (Number.isFinite(before) && before > 0) {
    rows = await all(env,
      `SELECT * FROM admin_thread_messages WHERE user_id = ? AND seq < ?
       ORDER BY seq DESC LIMIT ?`, user.id, before, PAGE);
    rows.reverse();
  } else {
    rows = await all(env,
      `SELECT * FROM admin_thread_messages WHERE user_id = ?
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
  return ok({ messages: rows.map(threadOut), hasOlder, maxLength: CHAT_MAX_LENGTH });
}

export async function adminThreadSend(request, env) {
  const { user } = await requireApprovedUser(request, env);
  await assertFeatureOn(env, "message-admin-team", "Message Admin team");
  await ensureChatTables(env);
  // Muted users may still message the admin team (by design).
  await rateLimit(env, `chat-admin-thread:${user.id}`, 15, 60);
  const text = cleanBody(await readBody(request, 8192));
  const id = crypto.randomUUID();
  await run(env,
    `INSERT INTO admin_thread_messages
       (id, user_id, sender_type, sender_name, body, created_at, read_by_user_at)
     VALUES (?, ?, 'user', ?, ?, ?, ?)`,
    id, user.id, user.name, text, nowIso(), nowIso());
  const row = await first(env, "SELECT * FROM admin_thread_messages WHERE id = ?", id);
  return ok({ message: threadOut(row) }, 201);
}

/** Unread admin-team replies + mute state, for the Home chat button label. */
export async function chatSummary(request, env) {
  const { user } = await requireApprovedUser(request, env);
  await ensureChatTables(env);
  const row = await first(env,
    `SELECT COUNT(*) AS n FROM admin_thread_messages
     WHERE user_id = ? AND sender_type = 'admin' AND read_by_user_at IS NULL`, user.id);
  return ok({ unreadAdminReplies: row?.n || 0, muted: await isMuted(env, user.id) });
}

// ---------- Admin side (chatModeration right; owner always) ----------
// Contact privacy: these admin views return name/status only -- no
// email or WhatsApp number -- so there is nothing for the viewEmail /
// viewPhone rights to mask here. If a contact field is ever added to
// a chat response, pass it through maskUserContact (admin.js) first.

async function requireChatAdmin(request, env) {
  const admin = await requirePermission(request, env, "chatModeration");
  await ensureChatTables(env);
  return admin;
}

export async function adminChatThreads(request, env) {
  await requireChatAdmin(request, env);
  const rows = await all(env,
    `SELECT u.id AS user_id, u.name AS name, u.status AS status,
       MAX(m.seq) AS last_seq, MAX(m.created_at) AS last_at,
       SUM(CASE WHEN m.sender_type = 'user' AND m.read_by_admin_at IS NULL THEN 1 ELSE 0 END) AS unread,
       (mu.user_id IS NOT NULL) AS muted
     FROM admin_thread_messages m
     JOIN users u ON u.id = m.user_id
     LEFT JOIN chat_mutes mu ON mu.user_id = m.user_id
     GROUP BY u.id, u.name, u.status, mu.user_id
     ORDER BY last_seq DESC LIMIT 200`);
  const unreadTotal = rows.reduce((a, r) => a + (Number(r.unread) || 0), 0);
  return ok({
    threads: rows.map((r) => ({
      userId: r.user_id, name: r.name, status: r.status,
      lastMessageAt: r.last_at, unread: Number(r.unread) || 0,
      muted: Boolean(r.muted),
    })),
    unreadTotal,
  });
}

export async function adminChatThread(request, env, url, userId) {
  await requireChatAdmin(request, env);
  const target = await getUserById(env, userId);
  if (!target) throw new ApiError(404, "user_not_found", "User not found.");
  const after = Number.parseInt(url.searchParams.get("after") || "", 10);
  const before = Number.parseInt(url.searchParams.get("before") || "", 10);
  let rows;
  if (Number.isFinite(after) && after > 0) {
    rows = await all(env,
      `SELECT * FROM admin_thread_messages WHERE user_id = ? AND seq > ?
       ORDER BY seq ASC LIMIT 100`, userId, after);
  } else if (Number.isFinite(before) && before > 0) {
    rows = await all(env,
      `SELECT * FROM admin_thread_messages WHERE user_id = ? AND seq < ?
       ORDER BY seq DESC LIMIT ?`, userId, before, PAGE);
    rows.reverse();
  } else {
    rows = await all(env,
      `SELECT * FROM admin_thread_messages WHERE user_id = ?
       ORDER BY seq DESC LIMIT ?`, userId, PAGE);
    rows.reverse();
  }
  await run(env,
    `UPDATE admin_thread_messages SET read_by_admin_at = ?
     WHERE user_id = ? AND sender_type = 'user' AND read_by_admin_at IS NULL`,
    nowIso(), userId);
  let hasOlder = false;
  if (rows.length) {
    const older = await first(env,
      "SELECT seq FROM admin_thread_messages WHERE user_id = ? AND seq < ? LIMIT 1",
      userId, rows[0].seq);
    hasOlder = Boolean(older);
  }
  return ok({
    user: { id: target.id, name: target.name, status: target.status },
    muted: await isMuted(env, userId),
    messages: rows.map(threadOut), hasOlder, maxLength: CHAT_MAX_LENGTH,
  });
}

export async function adminChatReply(request, env, userId) {
  const admin = await requireChatAdmin(request, env);
  const target = await getUserById(env, userId);
  if (!target) throw new ApiError(404, "user_not_found", "User not found.");
  await rateLimit(env, `chat-admin-reply:${admin.id}`, 60, 60);
  const text = cleanBody(await readBody(request, 8192));
  const id = crypto.randomUUID();
  const now = nowIso();
  await run(env,
    `INSERT INTO admin_thread_messages
       (id, user_id, sender_type, sender_admin_id, sender_name, body, created_at, read_by_admin_at)
     VALUES (?, ?, 'admin', ?, 'Admin team', ?, ?, ?)`,
    id, userId, admin.id, text, now, now);
  const row = await first(env, "SELECT * FROM admin_thread_messages WHERE id = ?", id);
  return ok({ message: threadOut(row) }, 201);
}

/** Admin view of public chat (same messages, plus author mute state). */
export async function adminPublicChatList(request, env, url) {
  await requireChatAdmin(request, env);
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
  return ok({ messages: rows.map((r) => publicOut(r, "")), hasOlder });
}

export async function adminDeletePublicMessage(request, env, messageId) {
  const admin = await requireChatAdmin(request, env);
  const row = await first(env,
    "SELECT id, user_id FROM chat_messages WHERE id = ? AND deleted_at IS NULL", messageId);
  if (!row) throw new ApiError(404, "message_not_found", "Message not found.");
  await run(env,
    "UPDATE chat_messages SET deleted_at = ?, deleted_by = ? WHERE id = ?",
    nowIso(), admin.id, messageId);
  await logSecurityEvent(env, "chat_message_deleted", messageId, "", row.user_id);
  return ok({ deleted: true, message: "Message deleted." });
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
  await logSecurityEvent(env, muted ? "chat_user_muted" : "chat_user_unmuted", "", "", userId);
  return ok({
    muted, userId,
    message: muted
      ? `${target.name} is muted in public chat. They can still message the admin team.`
      : `${target.name} can write in public chat again.`,
  });
}
