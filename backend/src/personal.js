// Personal 1-to-1 messages (owner orders 2026-12-24/25).
//
// Ordinary member-to-member: friend request is MANDATORY and
// "personal-messages" starts Off/Coming soon for ordinary
// members (open for Owner/Admin-tagged members and owner-made
// Testers), BOTH sides needing access, so a tester can never
// message an ordinary member into a Coming soon screen.
// "friend-requests" is ON for ordinary members so people can
// make friends now, but Find a member is its own control
// ("personal-find-member", default Off): ordinary members
// friend-request only from an online member's profile until
// the Owner turns Find a member On. The Owner always keeps
// Find a member (complete approved list + search, paged).
//
// Owner exception (2026-12-25): the Personal section shows to
// everyone. Every approved member may TEXT the Owner
// personally by default, and the Owner may message any
// approved member with no friend request and no Personal
// messages On needed. Voice notes TO the Owner and files TO
// the Owner are separate controls ("personal-voice-owner" /
// "personal-attach-owner", both default Off, enforced
// literally: state On or the Owner himself sending; Admin
// team/testers do not pass by themselves). The Owner's own
// text/voice/Attach sending stays available. This exception
// is the linked Owner account only, never the Admin team.
//
// Privacy: email/WhatsApp are never in any response here; member
// search is by name only. A member may refuse friend requests
// (setting "nobody"); the refusal message is the same plain words
// as for a block, so neither state can be told apart. Blocking
// removes the friendship and any pending request; unblocking does
// not restore it (a fresh request is needed).
//
// Delete rules (same words everywhere in the app):
//  - Delete for me: hides the message/conversation only for me,
//    on the server, so my other phone agrees. The friend keeps it.
//  - Delete for everyone: only my own sent message; removed from
//    the server and from the friend's notification shade.
// Reports land in the reporter's Message Admin team thread as a
// kind='report' snapshot, exactly like public-chat reports, so the
// snapshot survives the original being deleted.
import {
  ApiError, ok, readBody, cleanString, pick, nowIso,
} from "./util.js";
import {
  all, first, run, rateLimit, logSecurityEvent, getUserById,
  assertFeatureOn, featureAllowedForUser, adminTaggedRole,
  ownerUserId,
  featureAllowedStrictForUser,
} from "./db.js";
import {
  requirePermission, alertOwnerOfAdminAction,
} from "./admin.js";
import { requireApprovedUser } from "./auth.js";
import { presenceOut, ensurePresenceColumns, isOnline } from "./presence.js";
import {
  notifyPersonalMessage, notifyDeletedPersonal, notifyFriendEvent,
  notifyMessageReport, notifyDeletedAllPersonal, schedulePush,
} from "./push.js";
import {
  assertAttachmentsAllowed, assertAttachSize,
  assertAndCountAttachDaily, validateAttachment, cleanContact,
  storeAttachment, attachmentDownload, attachmentOut,
  attachDurationFromRequest, ensureAttachColumns,
  attachmentSummary, deleteAttachmentObject, ATTACH_FEATURE_KEYS,
  bulkStorageConfigured, storeTextArchive, readTextArchive,
  deleteObjectKeys,
} from "./attachments.js";
import {
  cleanBody, cleanVoice, readVoiceUpload, storeVoiceAudio,
  deleteVoiceObjects, voiceAudioBase64, assertVoiceDailyLimit,
  ensureChatTables, CHAT_MAX_LENGTH,
} from "./chat.js";

export const PERSONAL_FEATURE = "personal-messages";
export const FRIEND_FEATURE = "friend-requests";
export const FIND_MEMBER_FEATURE = "personal-find-member";
export const VOICE_OWNER_FEATURE = "personal-voice-owner";
export const ATTACH_OWNER_FEATURE = "personal-attach-owner";
// Bodies longer than this archive to bulk object storage
// when it is bound (the row keeps a short preview); shorter
// bodies stay in the database, where one row is cheaper than
// an object fetch. Captions/text are capped at 1000 chars.
export const BODY_ARCHIVE_MIN_CHARS = 200;
const BODY_PREVIEW_CHARS = 120;
const PAGE = 50;
const UNAVAILABLE = "This member is not receiving personal "
  + "messages from you. یہ ممبر آپ سے ذاتی پیغامات وصول نہیں "
  + "کر رہا۔";

let tablesReady = false;
export async function ensurePersonalTables(env) {
  if (tablesReady) return;
  await run(env, `CREATE TABLE IF NOT EXISTS personal_friends (
    pair_low TEXT NOT NULL, pair_high TEXT NOT NULL,
    requester_id TEXT NOT NULL,
    status TEXT NOT NULL DEFAULT 'pending'
      CHECK (status IN ('pending','accepted','declined','cancelled')),
    created_at TEXT NOT NULL, updated_at TEXT NOT NULL,
    PRIMARY KEY (pair_low, pair_high))`);
  await run(env, `CREATE TABLE IF NOT EXISTS personal_blocks (
    blocker_id TEXT NOT NULL, blocked_id TEXT NOT NULL,
    created_at TEXT NOT NULL,
    PRIMARY KEY (blocker_id, blocked_id))`);
  await run(env, `CREATE TABLE IF NOT EXISTS personal_settings (
    user_id TEXT PRIMARY KEY,
    friend_requests TEXT NOT NULL DEFAULT 'everyone'
      CHECK (friend_requests IN ('everyone','nobody')),
    updated_at TEXT NOT NULL)`);
  await run(env, `CREATE TABLE IF NOT EXISTS personal_messages (
    seq INTEGER PRIMARY KEY AUTOINCREMENT,
    id TEXT NOT NULL UNIQUE,
    pair_low TEXT NOT NULL, pair_high TEXT NOT NULL,
    sender_id TEXT NOT NULL, body TEXT NOT NULL DEFAULT '',
    created_at TEXT NOT NULL, read_at TEXT,
    reply_to_id TEXT NOT NULL DEFAULT '',
    reply_snapshot TEXT NOT NULL DEFAULT '',
    audio_base64 TEXT, audio_key TEXT,
    audio_mime TEXT NOT NULL DEFAULT '',
    audio_duration_ms INTEGER, audio_size_bytes INTEGER,
    attach_kind TEXT NOT NULL DEFAULT '',
    attach_name TEXT NOT NULL DEFAULT '',
    attach_mime TEXT NOT NULL DEFAULT '',
    attach_size INTEGER, attach_duration_ms INTEGER,
    attach_key TEXT, attach_base64 TEXT,
    contact_name TEXT NOT NULL DEFAULT '',
    contact_phone TEXT NOT NULL DEFAULT '')`);
  await run(env, `CREATE INDEX IF NOT EXISTS idx_personal_pair_seq
    ON personal_messages (pair_low, pair_high, seq)`);
  // Conversation names survive Owner clear-all (empty inbox
  // stays, messages go) and an opened-but-empty chat.
  await run(env, `CREATE TABLE IF NOT EXISTS personal_conversations (
    pair_low TEXT NOT NULL, pair_high TEXT NOT NULL,
    created_at TEXT NOT NULL, updated_at TEXT NOT NULL,
    PRIMARY KEY (pair_low, pair_high))`);
  await run(env, `CREATE TABLE IF NOT EXISTS personal_hides (
    user_id TEXT NOT NULL, message_id TEXT NOT NULL,
    PRIMARY KEY (user_id, message_id))`);
  await run(env, `CREATE TABLE IF NOT EXISTS personal_chat_state (
    user_id TEXT NOT NULL, other_id TEXT NOT NULL,
    cleared_before_seq INTEGER NOT NULL DEFAULT 0,
    hidden INTEGER NOT NULL DEFAULT 0,
    muted INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (user_id, other_id))`);
  // Body archive columns (additive): body_key/body_bytes for
  // a body stored in bulk object storage, body_preview the
  // short database copy for inbox labels and quick search.
  await ensureAttachColumns(env, "personal_messages");
  const msgCols = await all(env,
    "PRAGMA table_info(personal_messages)");
  for (const [name, def] of Object.entries({
    body_key: "TEXT",
    body_bytes: "INTEGER",
    body_preview: "TEXT NOT NULL DEFAULT ''",
  })) {
    if (msgCols.length && !msgCols.some((c) => c.name === name)) {
      try {
        await run(env,
          `ALTER TABLE personal_messages ADD COLUMN ${name} ${def}`);
      } catch (err) {
        if (!/duplicate column/i.test(String(err?.message || err))) {
          throw err;
        }
      }
    }
  }
  // Backfill conversation names for chats that already exist
  // (once per isolate; INSERT OR IGNORE keeps it cheap).
  await run(env, `INSERT OR IGNORE INTO personal_conversations
      (pair_low, pair_high, created_at, updated_at)
    SELECT pair_low, pair_high, MIN(created_at), MAX(created_at)
      FROM personal_messages GROUP BY pair_low, pair_high`);
  tablesReady = true;
}

async function touchConversation(env, a, b) {
  const [low, high] = pair(a, b);
  const now = nowIso();
  await run(env,
    `INSERT INTO personal_conversations
       (pair_low, pair_high, created_at, updated_at)
     VALUES (?, ?, ?, ?)
     ON CONFLICT(pair_low, pair_high) DO UPDATE SET
       updated_at = excluded.updated_at`,
    low, high, now, now);
}

function pair(a, b) {
  return String(a) < String(b) ? [String(a), String(b)]
    : [String(b), String(a)];
}

async function friendRow(env, a, b) {
  const [low, high] = pair(a, b);
  return first(env,
    `SELECT * FROM personal_friends
      WHERE pair_low = ? AND pair_high = ?`, low, high);
}
async function blockState(env, a, b) {
  const rows = await all(env,
    `SELECT blocker_id FROM personal_blocks
      WHERE (blocker_id = ? AND blocked_id = ?)
         OR (blocker_id = ? AND blocked_id = ?)`, a, b, b, a);
  return {
    blockedByMe: rows.some((r) => r.blocker_id === a),
    blockedMe: rows.some((r) => r.blocker_id === b),
  };
}

/** Is this pair the Owner exception (one side is the linked
 *  Owner account, the other is a different approved member)? */
export function isOwnerPair(meId, otherId, ownerId) {
  return Boolean(ownerId)
    && String(meId) !== String(otherId)
    && (String(meId) === String(ownerId)
      || String(otherId) === String(ownerId));
}

/** Relationship of me -> other, for profile buttons and lists.
 *  opts.ownerId / opts.states let list callers fetch once. */
export async function relationshipFor(env, meId, otherId, opts = {}) {
  await ensurePersonalTables(env);
  const ownerId = opts.ownerId !== undefined
    ? opts.ownerId : await ownerUserId(env);
  const meIsOwner = Boolean(ownerId)
    && String(meId) === String(ownerId);
  const otherIsOwner = Boolean(ownerId)
    && String(otherId) === String(ownerId);
  if (String(meId) === String(otherId)) {
    return { state: "self", isOwner: meIsOwner,
      otherIsOwner, ownerPair: false, canMessage: false,
      canVoice: false, canAttach: false };
  }
  const [row, blocks, meAllowed, otherAllowed,
    friendMeAllowed, friendOtherAllowed,
    findState, voiceOwnerState, attachOwnerState] =
    await Promise.all([
      friendRow(env, meId, otherId),
      blockState(env, meId, otherId),
      featureAllowedForUser(env, PERSONAL_FEATURE, meId),
      featureAllowedForUser(env, PERSONAL_FEATURE, otherId),
      featureAllowedForUser(env, FRIEND_FEATURE, meId),
      featureAllowedForUser(env, FRIEND_FEATURE, otherId),
      featureAllowedStrictForUser(env, FIND_MEMBER_FEATURE, meId)
        .then((v) => v ? "on" : "off"),
      featureAllowedStrictForUser(env, VOICE_OWNER_FEATURE, meId)
        .then((v) => v ? "on" : "off"),
      featureAllowedStrictForUser(env, ATTACH_OWNER_FEATURE, meId)
        .then((v) => v ? "on" : "off"),
    ]);
  let state = "none";
  if (blocks.blockedByMe) state = "blocked_by_me";
  else if (blocks.blockedMe) state = "unavailable";
  else if (row?.status === "accepted") state = "friends";
  else if (row?.status === "pending") {
    state = row.requester_id === meId ? "sent" : "received";
  }
  const ownerPair = isOwnerPair(meId, otherId, ownerId);
  const blocked = blocks.blockedByMe || blocks.blockedMe;
  const friendChat = state === "friends" && meAllowed && otherAllowed;
  // Text: friend chat, or the Owner exception (open to every
  // approved member by default). A block still stops both.
  const canMessage = !blocked && (friendChat || ownerPair);
  return {
    state,
    isOwner: meIsOwner,
    otherIsOwner,
    ownerPair,
    // featureAllowed* keeps its old meaning: Personal messages.
    featureAllowedMe: meAllowed,
    featureAllowedOther: otherAllowed,
    friendFeatureAllowedMe: friendMeAllowed,
    friendFeatureAllowedOther: friendOtherAllowed,
    findMemberAllowed: meIsOwner || findState === "on",
    canMessage,
    // Voice/Attach buttons: Owner sending always; a member to
    // the Owner only when that separate control is On; friend
    // chat keeps its own voice/file controls (checked again
    // on send, this is the button hint).
    canVoice: canMessage && (meIsOwner
      || (ownerPair && voiceOwnerState === "on")
      || (!ownerPair && friendChat)),
    canAttach: canMessage && (meIsOwner
      || (ownerPair && attachOwnerState === "on")
      || (!ownerPair && friendChat)),
    voiceToOwnerAllowed: voiceOwnerState === "on",
    attachToOwnerAllowed: attachOwnerState === "on",
  };
}

async function approvedPersonalUser(request, env) {
  const { user } = await requireApprovedUser(request, env);
  await ensurePersonalTables(env);
  return user;
}
/** Personal section access: every approved member (the Owner
 *  text exception means the section/inbox is for everyone);
 *  ordinary-to-ordinary chats are still gated per pair. */
async function requirePersonal(request, env) {
  return approvedPersonalUser(request, env);
}
/** Friend-request side only: requests, My friends, block/
 *  unblock and friend settings. Separate control, On for
 *  ordinary members while Personal messages is Off. Find a
 *  member search is NOT part of this any more (own control). */
async function requireFriends(request, env) {
  const { user } = await requireApprovedUser(request, env);
  await ensurePersonalTables(env);
  await assertFeatureOn(env, FRIEND_FEATURE,
    "Friend requests", user.id);
  return user;
}
async function targetUser(env, userId) {
  const target = await getUserById(env, userId);
  if (!target || target.status !== "approved") {
    throw new ApiError(404, "user_not_found", "Member not found.");
  }
  return target;
}
async function requireOtherAccess(env, otherId) {
  if (!(await featureAllowedForUser(env, PERSONAL_FEATURE, otherId))) {
    throw new ApiError(403, "personal_coming_soon_for_member",
      "Personal messages are coming soon for this member. "
      + "They cannot receive personal messages yet. "
      + "اس ممبر کے لیے ذاتی پیغامات جلد آ رہے ہیں، ابھی وہ "
      + "پیغام وصول نہیں کر سکتا۔");
  }
}
async function requireOtherFriendAccess(env, otherId) {
  if (!(await featureAllowedForUser(env, FRIEND_FEATURE, otherId))) {
    throw new ApiError(403, "friends_coming_soon_for_member",
      "Friend requests are coming soon for this member. "
      + "They cannot receive friend requests yet. "
      + "اس ممبر کے لیے دوست درخواستیں جلد آ رہی ہیں، ابھی وہ "
      + "درخواست وصول نہیں کر سکتا۔");
  }
}

/** May I open/read this conversation? Owner pair always;
 *  otherwise Personal messages must be allowed for me (the
 *  settled rule: my access decides my reading; sending also
 *  needs the other side, see requireCanSend). */
async function assertCanOpenConversation(env, user, target, ownerId) {
  if (isOwnerPair(user.id, target.id, ownerId)) return;
  await assertFeatureOn(env, PERSONAL_FEATURE,
    "Personal messages", user.id);
}

const MEMBER_SELECT = `u.id AS user_id, u.name AS name,
  u.last_seen_at AS last_seen_at,
  u.presence_visibility AS presence_visibility,
  u.presence_state AS presence_state,
  (a.id IS NOT NULL) AS admin_tag, a.role AS admin_role`;
const MEMBER_JOIN = `LEFT JOIN admins a ON a.linked_user_id = u.id
  AND a.status = 'active' AND a.show_admin_tag = 1
  AND a.identity_confirmed_at IS NOT NULL
  AND u.email_verified_at IS NOT NULL`;
function memberOut(r, ownerId = null) {
  return {
    userId: r.user_id, name: r.name,
    isOwner: Boolean(ownerId)
      && String(r.user_id) === String(ownerId),
    adminTag: Boolean(r.admin_tag),
    adminTagLabel: r.admin_tag
      ? (r.admin_role === "owner" ? "Owner" : "Admin") : "",
    presence: presenceOut(r, "public"),
  };
}

// ---------- Friend requests ----------

export async function personalRelationship(request, env, otherId) {
  const { user } = await requireApprovedUser(request, env);
  await ensurePersonalTables(env);
  await targetUser(env, otherId);
  return ok({ relationship: await relationshipFor(env, user.id, otherId) });
}

export async function personalSendRequest(request, env, otherId, ctx) {
  const user = await requireFriends(request, env);
  const target = await targetUser(env, otherId);
  if (target.id === user.id) {
    throw new ApiError(400, "friend_self",
      "You cannot send a friend request to yourself.");
  }
  await requireOtherFriendAccess(env, target.id);
  // Route restriction (owner order 2026-12-25): while Find a
  // member is Off, an ordinary member may friend-request only
  // from an online member's profile. The client sends
  // source:"online" | "find-member"; the server cannot see
  // which screen was used, so it enforces what it can prove:
  // a find-member request is refused while the control is
  // Off, and an online-route request (including an older app
  // that sends no source) needs the member online and visible
  // right now. The Owner is never restricted.
  const reqBody = await readBody(request, 4096).catch(() => ({}));
  const source = cleanString(pick(reqBody, "source"), 30)
    .toLowerCase();
  if (source && !["online", "find-member"].includes(source)) {
    throw new ApiError(400, "friend_request_source_invalid",
      "Friend request source must be online or find-member.");
  }
  const ownerId = await ownerUserId(env);
  const meIsOwner = Boolean(ownerId)
    && String(user.id) === String(ownerId);
  if (!meIsOwner
      && !(await featureAllowedStrictForUser(
        env, FIND_MEMBER_FEATURE, user.id))) {
    if (source === "find-member") {
      throw new ApiError(403, "find_member_coming_soon",
        "Find a member is coming soon. You can send a friend "
        + "request from the profile of a member who is online. "
        + "ممبران تلاش کرنا جلد آ رہا ہے۔ آن لائن ممبر کی "
        + "پروفائل سے دوست درخواست بھیج سکتے ہیں۔");
    }
    await ensurePresenceColumns(env);
    const fresh = await getUserById(env, target.id);
    const visibleOnline = fresh
      && (fresh.presence_visibility || "everyone") === "everyone"
      && isOnline(fresh.last_seen_at, Date.now(),
        fresh.presence_state);
    if (!visibleOnline) {
      throw new ApiError(403, "friend_request_online_only",
        "You can send a friend request only from the profile "
        + "of a member who is online right now. "
        + "دوست درخواست صرف اس ممبر کی پروفائل سے بھیج سکتے "
        + "ہیں جو اس وقت آن لائن ہو۔");
    }
  }
  await rateLimit(env, `personal-friend-req:${user.id}`, 20, 86400);
  const blocks = await blockState(env, user.id, target.id);
  if (blocks.blockedByMe) {
    throw new ApiError(403, "personal_blocked_by_me",
      "You have blocked this member. Unblock them first if you "
      + "want to send a friend request. آپ نے اس ممبر کو بلاک "
      + "کیا ہوا ہے۔ پہلے ان بلاک کریں۔");
  }
  if (blocks.blockedMe) {
    throw new ApiError(403, "personal_unavailable", UNAVAILABLE);
  }
  const settings = await first(env,
    "SELECT friend_requests FROM personal_settings WHERE user_id = ?",
    target.id);
  if (settings?.friend_requests === "nobody") {
    throw new ApiError(403, "personal_unavailable", UNAVAILABLE);
  }
  const row = await friendRow(env, user.id, target.id);
  if (row?.status === "accepted") {
    return ok({ relationship: await relationshipFor(env, user.id, target.id),
      message: "You are already friends." });
  }
  if (row?.status === "pending") {
    if (row.requester_id === user.id) {
      return ok({ relationship: await relationshipFor(env, user.id, target.id),
        message: "Friend request already sent." });
    }
    // They already asked me: sending back accepts theirs.
    return acceptRequest(env, user, target, ctx);
  }
  const [low, high] = pair(user.id, target.id);
  const now = nowIso();
  await run(env,
    `INSERT INTO personal_friends
       (pair_low, pair_high, requester_id, status, created_at, updated_at)
     VALUES (?, ?, ?, 'pending', ?, ?)
     ON CONFLICT(pair_low, pair_high) DO UPDATE SET
       requester_id = excluded.requester_id, status = 'pending',
       created_at = excluded.created_at, updated_at = excluded.updated_at`,
    low, high, user.id, now, now);
  await schedulePush(ctx, notifyFriendEvent(env, {
    sender: user, recipientId: target.id, accepted: false,
  }));
  return ok({ relationship: await relationshipFor(env, user.id, target.id),
    message: `Friend request sent to ${target.name}.` }, 201);
}

async function acceptRequest(env, user, target, ctx) {
  const [low, high] = pair(user.id, target.id);
  await run(env,
    `UPDATE personal_friends SET status = 'accepted', updated_at = ?
      WHERE pair_low = ? AND pair_high = ? AND status = 'pending'
        AND requester_id = ?`,
    nowIso(), low, high, target.id);
  await schedulePush(ctx, notifyFriendEvent(env, {
    sender: user, recipientId: target.id, accepted: true,
  }));
  const rel = await relationshipFor(env, user.id, target.id);
  return ok({ relationship: rel,
    message: `You and ${target.name} are now friends. `
      + (rel.canMessage
        ? "You can message each other in Personal messages."
        : "Personal messages are coming soon; you will be "
          + "able to message each other when they open.") });
}

export async function personalAcceptRequest(request, env, otherId, ctx) {
  const user = await requireFriends(request, env);
  const target = await targetUser(env, otherId);
  await requireOtherFriendAccess(env, target.id);
  const row = await friendRow(env, user.id, target.id);
  if (!row || row.status !== "pending" || row.requester_id !== target.id) {
    throw new ApiError(404, "friend_request_not_found",
      "That friend request is no longer waiting.");
  }
  const blocks = await blockState(env, user.id, target.id);
  if (blocks.blockedByMe || blocks.blockedMe) {
    throw new ApiError(403, "personal_unavailable", UNAVAILABLE);
  }
  return acceptRequest(env, user, target, ctx);
}

export async function personalDeclineRequest(request, env, otherId) {
  const user = await requireFriends(request, env);
  const target = await targetUser(env, otherId);
  const [low, high] = pair(user.id, target.id);
  await run(env,
    `UPDATE personal_friends SET status = 'declined', updated_at = ?
      WHERE pair_low = ? AND pair_high = ? AND status = 'pending'
        AND requester_id = ?`,
    nowIso(), low, high, target.id);
  return ok({ relationship: await relationshipFor(env, user.id, target.id),
    message: "Friend request declined." });
}

export async function personalCancelRequest(request, env, otherId) {
  const user = await requireFriends(request, env);
  const target = await targetUser(env, otherId);
  const [low, high] = pair(user.id, target.id);
  await run(env,
    `UPDATE personal_friends SET status = 'cancelled', updated_at = ?
      WHERE pair_low = ? AND pair_high = ? AND status = 'pending'
        AND requester_id = ?`,
    nowIso(), low, high, user.id);
  return ok({ relationship: await relationshipFor(env, user.id, target.id),
    message: "Friend request cancelled." });
}

export async function personalUnfriend(request, env, otherId) {
  const user = await requireFriends(request, env);
  const target = await targetUser(env, otherId);
  const [low, high] = pair(user.id, target.id);
  await run(env,
    `DELETE FROM personal_friends
      WHERE pair_low = ? AND pair_high = ? AND status = 'accepted'`,
    low, high);
  return ok({ relationship: await relationshipFor(env, user.id, target.id),
    message: `${target.name} removed from your friends. `
      + "Old messages stay, but neither of you can send new "
      + "personal messages until you are friends again." });
}

/** My friends: Friends / Sent / Received pending, one response. */
export async function personalFriends(request, env) {
  const user = await requireFriends(request, env);
  await ensurePresenceColumns(env);
  const rows = await all(env,
    `SELECT f.status, f.requester_id, f.created_at, f.updated_at,
       ${MEMBER_SELECT}
     FROM personal_friends f
     JOIN users u ON u.id = CASE WHEN f.pair_low = ?
       THEN f.pair_high ELSE f.pair_low END
     ${MEMBER_JOIN}
     WHERE (f.pair_low = ? OR f.pair_high = ?)
       AND u.status = 'approved'
       AND f.status IN ('accepted','pending')
     ORDER BY f.updated_at DESC LIMIT 400`,
    user.id, user.id, user.id);
  // Message access per friend: Personal messages must be
  // allowed for BOTH sides, so an accepted friend gets no
  // Message button while it is still Coming soon for either.
  const ownerId = await ownerUserId(env);
  const meCanMessage = await featureAllowedForUser(
    env, PERSONAL_FEATURE, user.id);
  const friends = [], sent = [], received = [];
  for (const r of rows) {
    const item = { ...memberOut(r, ownerId), since: r.updated_at,
      requestedAt: r.created_at,
      // Accepted friend + Personal messages both sides, or
      // the Owner pair (text always open).
      canMessage: r.status === "accepted"
        && (isOwnerPair(user.id, r.user_id, ownerId)
          || (meCanMessage && await featureAllowedForUser(
              env, PERSONAL_FEATURE, r.user_id))) };
    if (r.status === "accepted") friends.push(item);
    else if (r.requester_id === user.id) sent.push(item);
    else received.push(item);
  }
  friends.sort((a, b) => a.name.localeCompare(b.name));
  return ok({ friends, sent, received,
    counts: { friends: friends.length, sent: sent.length,
      received: received.length } });
}

/** Find a member gate: the Owner always; anyone else only
 *  while the Find a member control is On (Admin team and
 *  testers do not pass by themselves). */
async function requireFindMember(request, env) {
  const { user } = await requireApprovedUser(request, env);
  await ensurePersonalTables(env);
  const ownerId = await ownerUserId(env);
  const meIsOwner = Boolean(ownerId)
    && String(user.id) === String(ownerId);
  if (!meIsOwner
      && !(await featureAllowedStrictForUser(
        env, FIND_MEMBER_FEATURE, user.id))) {
    throw new ApiError(403, "find_member_coming_soon",
      "Find a member is coming soon. It is not open yet. "
      + "ممبران تلاش کرنا جلد آ رہا ہے، ابھی کھلا نہیں ہے۔");
  }
  return { user, ownerId, meIsOwner };
}

function pageParams(url, defLimit = 50, maxLimit = 100) {
  const rawLimit = Number(url?.searchParams?.get("limit") || 0);
  const limit = Number.isFinite(rawLimit) && rawLimit > 0
    ? Math.min(maxLimit, Math.floor(rawLimit)) : defLimit;
  const rawOffset = Number(url?.searchParams?.get("offset") || 0);
  const offset = Number.isFinite(rawOffset) && rawOffset > 0
    ? Math.floor(rawOffset) : 0;
  return { limit, offset };
}

/** Find a member: complete approved-member list in name
 *  order, paged, with optional name search (never Gmail/
 *  WhatsApp). Empty q = the whole list page by page, so the
 *  Owner can browse everyone, not only search a blank box. */
export async function personalMembers(request, env, url) {
  const { user, ownerId } = await requireFindMember(request, env);
  await ensurePresenceColumns(env);
  const q = cleanString(url?.searchParams?.get("q") || "", 60);
  const { limit, offset } = pageParams(url);
  await rateLimit(env, `personal-members:${user.id}`, 60, 60);
  const like = q
    ? `%${q.replace(/[%_\\]/g, "\\$&")}%` : null;
  const where = `u.status = 'approved' AND u.id != ?
    ${like ? "AND u.name LIKE ? ESCAPE '\\'" : ""}`;
  const params = like ? [user.id, like] : [user.id];
  const totalRow = await first(env,
    `SELECT COUNT(*) AS n FROM users u WHERE ${where}`, ...params);
  const total = Number(totalRow?.n || 0);
  const rows = await all(env,
    `SELECT ${MEMBER_SELECT} FROM users u ${MEMBER_JOIN}
      WHERE ${where}
      ORDER BY u.name COLLATE NOCASE ASC, u.id ASC
      LIMIT ? OFFSET ?`,
    ...params, limit, offset);
  const members = [];
  for (const r of rows) {
    members.push({ ...memberOut(r, ownerId),
      relationship: await relationshipFor(
        env, user.id, r.user_id, { ownerId }) });
  }
  return ok({ members, total, limit, offset,
    hasMore: offset + rows.length < total,
    nextOffset: offset + rows.length < total
      ? offset + rows.length : null });
}

/** Search members by name only (never email/WhatsApp).
 *  Kept for older clients; same Find a member gate. */
export async function personalSearch(request, env, url) {
  const { user, ownerId } = await requireFindMember(request, env);
  await ensurePresenceColumns(env);
  const q = cleanString(url?.searchParams?.get("q") || "", 60);
  if (q.length < 2) {
    throw new ApiError(400, "search_too_short",
      "Write at least 2 letters of the name, then search.");
  }
  await rateLimit(env, `personal-search:${user.id}`, 30, 60);
  const rows = await all(env,
    `SELECT ${MEMBER_SELECT} FROM users u ${MEMBER_JOIN}
      WHERE u.status = 'approved' AND u.id != ?
        AND u.name LIKE ? ESCAPE '\\'
      ORDER BY u.name COLLATE NOCASE ASC LIMIT 30`,
    user.id, `%${q.replace(/[%_\\]/g, "\\$&")}%`);
  const members = [];
  for (const r of rows) {
    members.push({ ...memberOut(r, ownerId),
      relationship: await relationshipFor(
        env, user.id, r.user_id, { ownerId }) });
  }
  return ok({ members });
}

// ---------- Block / settings ----------

export async function personalBlock(request, env, otherId) {
  const user = await requireFriends(request, env);
  const target = await targetUser(env, otherId);
  if (target.id === user.id) {
    throw new ApiError(400, "block_self",
      "You cannot block yourself.");
  }
  const [low, high] = pair(user.id, target.id);
  await run(env,
    `INSERT OR IGNORE INTO personal_blocks
       (blocker_id, blocked_id, created_at) VALUES (?, ?, ?)`,
    user.id, target.id, nowIso());
  await run(env,
    "DELETE FROM personal_friends WHERE pair_low = ? AND pair_high = ?",
    low, high);
  return ok({ relationship: await relationshipFor(env, user.id, target.id),
    message: `${target.name} blocked. They cannot send you friend `
      + "requests or personal messages, and you cannot send to "
      + "them. Unblock does not restore friendship." });
}

export async function personalUnblock(request, env, otherId) {
  const user = await requireFriends(request, env);
  const target = await targetUser(env, otherId);
  await run(env,
    `DELETE FROM personal_blocks
      WHERE blocker_id = ? AND blocked_id = ?`, user.id, target.id);
  return ok({ relationship: await relationshipFor(env, user.id, target.id),
    message: `${target.name} unblocked. Send a friend request `
      + "if you want to message each other again." });
}

export async function personalSettings(request, env) {
  const user = await requireFriends(request, env);
  if (request.method === "POST") {
    const body = await readBody(request, 4096);
    const value = cleanString(pick(body, "friendRequests"), 20);
    if (!["everyone", "nobody"].includes(value)) {
      throw new ApiError(400, "friend_requests_invalid",
        "Choose everyone or nobody for friend requests.");
    }
    await run(env,
      `INSERT INTO personal_settings (user_id, friend_requests, updated_at)
       VALUES (?, ?, ?)
       ON CONFLICT(user_id) DO UPDATE SET
         friend_requests = excluded.friend_requests,
         updated_at = excluded.updated_at`,
      user.id, value, nowIso());
  }
  const row = await first(env,
    "SELECT friend_requests FROM personal_settings WHERE user_id = ?",
    user.id);
  const blocked = await all(env,
    `SELECT ${MEMBER_SELECT} FROM personal_blocks b
     JOIN users u ON u.id = b.blocked_id ${MEMBER_JOIN}
     WHERE b.blocker_id = ? AND u.status = 'approved'
     ORDER BY u.name COLLATE NOCASE ASC LIMIT 200`, user.id);
  return ok({
    friendRequests: row?.friend_requests || "everyone",
    blocked: blocked.map(memberOut),
  });
}

// ---------- Conversations ----------

/** Body text available without an object fetch (full body
 *  when it lives in the database, else the stored preview). */
function bodyText(r) {
  return r.body || r.body_preview || "";
}

/** Fill full bodies for a page of rows: fetch archived bodies
 *  from bulk storage in parallel, and opportunistically
 *  archive older long database bodies now that bulk storage
 *  is bound (gradual migration, no big job, never blocks or
 *  fails the read: on any failure the database copy stays). */
async function hydrateBodies(env, rows) {
  await Promise.all((rows || []).map(async (r) => {
    if (r.body_key && !r.body) {
      const text = await readTextArchive(env, r.body_key);
      if (text !== null) r.body = text;
      else r.bodyUnavailable = true;
    } else if (!r.body_key && r.body
        && r.body.length > BODY_ARCHIVE_MIN_CHARS
        && bulkStorageConfigured(env)) {
      const archived = await storeTextArchive(
        env, `personal-text/${r.id}.txt`, r.body);
      if (archived) {
        try {
          await run(env,
            `UPDATE personal_messages
               SET body = '', body_key = ?, body_bytes = ?,
                   body_preview = ?
             WHERE id = ? AND COALESCE(body_key, '') = ''`,
            archived.key, archived.bytes,
            r.body.slice(0, BODY_PREVIEW_CHARS), r.id);
          r.body_key = archived.key;
          r.body_preview = r.body.slice(0, BODY_PREVIEW_CHARS);
        } catch { /* database copy remains the truth */ }
      }
    }
  }));
  return rows;
}

function messageSummary(r) {
  const text = bodyText(r);
  if (r.attach_kind) {
    return attachmentSummary(r) + (text ? `, ${text}` : "");
  }
  if (r.audio_duration_ms) {
    const secs = Math.round(r.audio_duration_ms / 1000);
    return `Voice note, ${secs} seconds`
      + (text ? `, ${text}` : "");
  }
  return text;
}
function messageOut(r, meId, otherName) {
  const mine = r.sender_id === meId;
  return {
    id: r.id, seq: r.seq, senderId: r.sender_id, mine,
    name: mine ? "You" : otherName,
    body: bodyText(r), createdAt: r.created_at,
    readAt: r.read_at || "",
    replyToId: r.reply_to_id || "",
    replySnapshot: r.reply_snapshot || "",
    hasAudio: Boolean(r.audio_duration_ms),
    audioDurationMs: r.audio_duration_ms || 0,
    voice: r.audio_duration_ms ? {
      durationMs: r.audio_duration_ms,
      sizeBytes: r.audio_size_bytes || 0,
      expired: !(r.audio_key || r.audio_has_bytes),
    } : null,
    attachment: attachmentOut(r),
  };
}
const MSG_COLS = `seq, id, sender_id, body, body_key, body_preview,
  created_at, read_at,
  reply_to_id, reply_snapshot, audio_key, audio_mime,
  audio_duration_ms, audio_size_bytes,
  (audio_base64 IS NOT NULL AND audio_base64 != '') AS audio_has_bytes,
  attach_kind, attach_name, attach_mime, attach_size,
  attach_duration_ms, attach_key,
  (attach_base64 IS NOT NULL AND attach_base64 != '') AS attach_has_bytes,
  contact_name, contact_phone`;

async function chatState(env, meId, otherId) {
  return (await first(env,
    `SELECT * FROM personal_chat_state
      WHERE user_id = ? AND other_id = ?`, meId, otherId))
    || { cleared_before_seq: 0, hidden: 0, muted: 0 };
}

/** One inbox row -> conversation shape (shared by inbox and
 *  inbox search). r carries member columns + latest message
 *  columns (seq may be null for an empty conversation). */
async function conversationOut(env, user, r, ownerId, extra = {}) {
  const [low, high] = pair(user.id, r.user_id);
  const unreadRow = await first(env,
    `SELECT COUNT(*) AS n FROM personal_messages
      WHERE pair_low = ? AND pair_high = ?
        AND sender_id = ? AND read_at IS NULL AND seq > ?
        AND id NOT IN (SELECT message_id FROM personal_hides
          WHERE user_id = ?)`,
    low, high, r.user_id, r.cleared_seq || 0, user.id);
  const hasMessage = r.seq !== null && r.seq !== undefined;
  return {
    ...memberOut(r, ownerId),
    lastMessage: hasMessage
      ? (r.sender_id === user.id ? "You: " : "")
        + messageSummary(r)
      : "",
    lastMessageAt: hasMessage ? r.created_at
      : (r.conversation_updated_at || ""),
    unread: Number(unreadRow?.n || 0),
    muted: Boolean(r.muted),
    relationship: await relationshipFor(
      env, user.id, r.user_id, { ownerId }),
    ...extra,
  };
}

const INBOX_SELECT = `
  SELECT c.pair_low, c.pair_high,
    c.updated_at AS conversation_updated_at,
    m.seq, m.id, m.sender_id, m.body, m.body_preview,
    m.created_at, m.audio_duration_ms, m.attach_kind,
    m.attach_name, m.attach_mime, m.attach_size,
    m.attach_duration_ms, m.attach_key,
    m.contact_name, m.contact_phone,
    (m.attach_base64 IS NOT NULL AND m.attach_base64 != '')
      AS attach_has_bytes,
    ${MEMBER_SELECT},
    COALESCE(s.cleared_before_seq, 0) AS cleared_seq,
    COALESCE(s.hidden, 0) AS hidden,
    COALESCE(s.muted, 0) AS muted
  FROM personal_conversations c
  JOIN users u ON u.id = CASE WHEN c.pair_low = ?
    THEN c.pair_high ELSE c.pair_low END
  ${MEMBER_JOIN}
  LEFT JOIN personal_messages m
    ON m.pair_low = c.pair_low AND m.pair_high = c.pair_high
   AND m.seq = (SELECT MAX(m2.seq) FROM personal_messages m2
     WHERE m2.pair_low = c.pair_low
       AND m2.pair_high = c.pair_high)
  LEFT JOIN personal_chat_state s
    ON s.user_id = ? AND s.other_id = u.id
  WHERE (c.pair_low = ? OR c.pair_high = ?)
    AND u.status = 'approved'`;
// Bind INBOX_SELECT with [userId, userId, userId, userId].

/** Inbox: newest conversation first, unread counted per
 *  chat. Empty conversations stay listed (after Owner
 *  clear-all the names remain). A member without Personal
 *  messages access sees only the Owner conversation. */
export async function personalInbox(request, env) {
  const user = await requirePersonal(request, env);
  await ensurePresenceColumns(env);
  const ownerId = await ownerUserId(env);
  const personalAllowed = await featureAllowedForUser(
    env, PERSONAL_FEATURE, user.id);
  const rows = await all(env,
    `${INBOX_SELECT}
     ORDER BY COALESCE(m.seq, 0) DESC,
       c.updated_at DESC LIMIT 200`,
    user.id, user.id, user.id, user.id);
  const conversations = [];
  let unreadTotal = 0;
  for (const r of rows) {
    if (!personalAllowed
        && !isOwnerPair(user.id, r.user_id, ownerId)) continue;
    const hasMessage = r.seq !== null && r.seq !== undefined;
    if (r.hidden && !hasMessage) continue;
    if (hasMessage && r.seq <= (r.cleared_seq || 0)) continue;
    if (!hasMessage && (r.cleared_seq || 0) > 0) continue;
    const conv = await conversationOut(env, user, r, ownerId);
    unreadTotal += conv.unread;
    conversations.push(conv);
  }
  const pending = await first(env,
    `SELECT COUNT(*) AS n FROM personal_friends
      WHERE status = 'pending' AND requester_id != ?
        AND (pair_low = ? OR pair_high = ?)`,
    user.id, user.id, user.id);
  return ok({ conversations, unreadTotal,
    pendingReceived: Number(pending?.n || 0),
    ownerUserId: ownerId || "",
    personalMessagesAllowed: personalAllowed,
    findMemberAllowed: await featureAllowedStrictForUser(
      env, FIND_MEMBER_FEATURE, user.id) });
}

/** Search chats: only my existing personal conversations,
 *  by member name, message text (including archived bodies,
 *  fetched for my conversations only, bounded) or file/
 *  contact name. Latest matching message is the context. */
export async function personalInboxSearch(request, env, url) {
  const user = await requirePersonal(request, env);
  await ensurePresenceColumns(env);
  const q = cleanString(url?.searchParams?.get("q") || "", 200)
    .trim();
  if (!q) {
    throw new ApiError(400, "search_too_short",
      "Write something to search your personal chats.");
  }
  await rateLimit(env, `personal-inbox-search:${user.id}`, 30, 60);
  const ownerId = await ownerUserId(env);
  const personalAllowed = await featureAllowedForUser(
    env, PERSONAL_FEATURE, user.id);
  const like = `%${q.replace(/[%_\\]/g, "\\$&")}%`;
  const rows = await all(env,
    `${INBOX_SELECT}
     ORDER BY COALESCE(m.seq, 0) DESC,
       c.updated_at DESC LIMIT 200`,
    user.id, user.id, user.id, user.id);
  const visible = rows.filter((r) =>
    (personalAllowed || isOwnerPair(user.id, r.user_id, ownerId))
    && !(r.seq !== null && r.seq !== undefined
      && r.seq <= (r.cleared_seq || 0)));
  const results = [];
  const needle = q.toLowerCase();
  for (const r of visible) {
    if (results.length >= 50) break;
    let matched = null;
    if (String(r.name || "").toLowerCase().includes(needle)) {
      matched = { byName: true };
    } else {
      const [low, high] = pair(user.id, r.user_id);
      const hit = await first(env,
        `SELECT ${MSG_COLS} FROM personal_messages
          WHERE pair_low = ? AND pair_high = ? AND seq > ?
            AND id NOT IN (SELECT message_id FROM personal_hides
              WHERE user_id = ?)
            AND (body LIKE ? ESCAPE '\\'
              OR body_preview LIKE ? ESCAPE '\\'
              OR attach_name LIKE ? ESCAPE '\\'
              OR contact_name LIKE ? ESCAPE '\\')
          ORDER BY seq DESC LIMIT 1`,
        low, high, r.cleared_seq || 0, user.id,
        like, like, like, like);
      if (hit) {
        await hydrateBodies(env, [hit]);
        matched = { message: messageOut(hit, user.id, r.name) };
      } else if (bulkStorageConfigured(env)) {
        // Archived bodies are not in the database text: check
        // this conversation's archived messages (bounded).
        const archived = await all(env,
          `SELECT ${MSG_COLS} FROM personal_messages
            WHERE pair_low = ? AND pair_high = ? AND seq > ?
              AND body_key IS NOT NULL AND body_key != ''
              AND id NOT IN (SELECT message_id FROM personal_hides
                WHERE user_id = ?)
            ORDER BY seq DESC LIMIT 100`,
          low, high, r.cleared_seq || 0, user.id);
        await hydrateBodies(env, archived);
        const found = archived.find((m) =>
          String(m.body || "").toLowerCase().includes(needle));
        if (found) {
          matched = { message: messageOut(found, user.id, r.name) };
        }
      }
    }
    if (matched) {
      results.push(await conversationOut(env, user, r, ownerId, {
        matchedByName: Boolean(matched.byName),
        matchedMessage: matched.message || null,
      }));
    }
  }
  return ok({ query: q, conversations: results });
}

export async function personalMessages(request, env, otherId, url) {
  const user = await requirePersonal(request, env);
  const target = await targetUser(env, otherId);
  const ownerId = await ownerUserId(env);
  await assertCanOpenConversation(env, user, target, ownerId);
  const rel = await relationshipFor(
    env, user.id, target.id, { ownerId });
  // Opening a chat I may message in keeps its name in the
  // inbox even while it is still empty.
  if (rel.canMessage) await touchConversation(env, user.id, target.id);
  const [low, high] = pair(user.id, target.id);
  const state = await chatState(env, user.id, target.id);
  const before = Number(url?.searchParams?.get("before") || 0);
  const after = Number(url?.searchParams?.get("after") || 0);
  const floor = Math.max(state.cleared_before_seq || 0, after);
  const rows = await all(env,
    `SELECT ${MSG_COLS} FROM personal_messages
      WHERE pair_low = ? AND pair_high = ? AND seq > ?
        ${before > 0 ? "AND seq < ?" : ""}
        AND id NOT IN (SELECT message_id FROM personal_hides
          WHERE user_id = ?)
      ORDER BY seq ${after > 0 ? "ASC" : "DESC"} LIMIT ?`,
    ...(before > 0
      ? [low, high, floor, before, user.id, PAGE + 1]
      : [low, high, floor, user.id, PAGE + 1]));
  const hasMore = rows.length > PAGE;
  const page = after > 0 ? rows.slice(0, PAGE)
    : rows.slice(0, PAGE).reverse();
  await hydrateBodies(env, page);
  const firstUnread = page.find(
    (r) => r.sender_id === target.id && !r.read_at);
  const unreadRow = await first(env,
    `SELECT COUNT(*) AS n FROM personal_messages
      WHERE pair_low = ? AND pair_high = ? AND sender_id = ?
        AND read_at IS NULL AND seq > ?`,
    low, high, target.id, state.cleared_before_seq || 0);
  // Opening the chat marks the friend's messages seen.
  await run(env,
    `UPDATE personal_messages SET read_at = ?
      WHERE pair_low = ? AND pair_high = ? AND sender_id = ?
        AND read_at IS NULL`,
    nowIso(), low, high, target.id);
  await ensurePresenceColumns(env);
  const memberRow = await first(env,
    `SELECT ${MEMBER_SELECT} FROM users u ${MEMBER_JOIN}
      WHERE u.id = ?`, target.id);
  return ok({
    member: memberOut(memberRow, ownerId),
    relationship: rel,
    muted: Boolean(state.muted),
    messages: page.map((r) => messageOut(r, user.id, target.name)),
    hasMore, hasOlder: hasMore,
    firstUnreadId: firstUnread ? firstUnread.id : "",
    unreadCount: Number(unreadRow?.n || 0),
  });
}

export async function personalSeen(request, env, otherId) {
  const user = await requirePersonal(request, env);
  const target = await targetUser(env, otherId);
  await assertCanOpenConversation(
    env, user, target, await ownerUserId(env));
  const [low, high] = pair(user.id, target.id);
  await run(env,
    `UPDATE personal_messages SET read_at = ?
      WHERE pair_low = ? AND pair_high = ? AND sender_id = ?
        AND read_at IS NULL`,
    nowIso(), low, high, target.id);
  return ok({ seen: true });
}

/** Sending gate. Returns the relationship (ownerPair etc).
 *  Owner pair: no friend request, no Personal messages On
 *  needed (text exception; voice/Attach to Owner have their
 *  own controls, checked by those senders). Ordinary pair:
 *  accepted friends + Personal messages allowed both sides.
 *  A block stops every pair, Owner pair included. */
async function requireCanSend(env, user, target) {
  const ownerId = await ownerUserId(env);
  const rel = await relationshipFor(
    env, user.id, target.id, { ownerId });
  if (rel.state === "blocked_by_me") {
    throw new ApiError(403, "personal_blocked_by_me",
      "You have blocked this member. Unblock them before "
      + "messaging. آپ نے اس ممبر کو بلاک کیا ہوا ہے۔");
  }
  if (rel.state === "unavailable") {
    throw new ApiError(403, "personal_unavailable", UNAVAILABLE);
  }
  if (rel.ownerPair) return rel;
  await assertFeatureOn(env, PERSONAL_FEATURE,
    "Personal messages", user.id);
  await requireOtherAccess(env, target.id);
  if (rel.state !== "friends") {
    throw new ApiError(403, "personal_not_friends",
      "Only accepted friends can send personal messages. "
      + "Send a friend request from their profile and wait "
      + "for them to accept. صرف قبول شدہ دوست ذاتی پیغام "
      + "بھیج سکتے ہیں۔");
  }
  return rel;
}

async function replySnapshot(env, user, target, replyToId) {
  if (!replyToId) return "";
  const [low, high] = pair(user.id, target.id);
  const row = await first(env,
    `SELECT sender_id, body, body_key, body_preview,
       audio_duration_ms, attach_kind,
       attach_name, attach_mime, attach_size, attach_key,
       contact_name, contact_phone
     FROM personal_messages
     WHERE id = ? AND pair_low = ? AND pair_high = ?`,
    replyToId, low, high);
  if (!row) return "";
  await hydrateBodies(env, [row]);
  const who = row.sender_id === user.id ? "You" : target.name;
  return `${who}: ${messageSummary(row)}`.slice(0, 300);
}

async function insertMessage(env, user, target, fields) {
  const [low, high] = pair(user.id, target.id);
  const id = fields.id || crypto.randomUUID();
  const now = nowIso();
  const fullBody = fields.body || "";
  // Large text archives to bulk object storage when bound;
  // the row keeps preview + metadata. Put failure falls back
  // to the database body, so a message is never lost to
  // storage trouble.
  let storedBody = fullBody, bodyKey = null, bodyBytes = null;
  if (fullBody.length > BODY_ARCHIVE_MIN_CHARS
      && bulkStorageConfigured(env)) {
    const archived = await storeTextArchive(
      env, `personal-text/${id}.txt`, fullBody);
    if (archived) {
      storedBody = "";
      bodyKey = archived.key;
      bodyBytes = archived.bytes;
    }
  }
  const inserted = await first(env,
    `INSERT INTO personal_messages
       (id, pair_low, pair_high, sender_id, body, body_key,
        body_bytes, body_preview, created_at,
        reply_to_id, reply_snapshot,
        audio_base64, audio_key, audio_mime, audio_duration_ms,
        audio_size_bytes, attach_kind, attach_name, attach_mime,
        attach_size, attach_duration_ms, attach_key, attach_base64,
        contact_name, contact_phone)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?,
             ?, ?, ?, ?, ?, ?, ?, ?)
     RETURNING seq`,
    id, low, high, user.id, storedBody, bodyKey, bodyBytes,
    fullBody.slice(0, BODY_PREVIEW_CHARS), now,
    fields.replyToId || "", fields.replySnapshot || "",
    fields.audioBase64 || null, fields.audioKey || null,
    fields.audioMime || "", fields.audioDurationMs || null,
    fields.audioSizeBytes || null,
    fields.attachKind || "", fields.attachName || "",
    fields.attachMime || "", fields.attachSize || null,
    fields.attachDurationMs || null,
    fields.attachKey || null, fields.attachBase64 || null,
    fields.contactName || "", fields.contactPhone || "");
  await touchConversation(env, user.id, target.id);
  // A new message brings a deleted-for-me conversation back.
  await run(env,
    `UPDATE personal_chat_state SET hidden = 0
      WHERE (user_id = ? AND other_id = ?)
         OR (user_id = ? AND other_id = ?)`,
    user.id, target.id, target.id, user.id);
  return { id, seq: inserted?.seq || 0, createdAt: now };
}

async function pushNewMessage(env, ctx, user, target, id, text, voice) {
  const state = await chatState(env, target.id, user.id);
  if (state.muted) return;
  await schedulePush(ctx, notifyPersonalMessage(env, {
    sender: user, recipientId: target.id, text, voice,
    messageId: id, conversationId: user.id,
  }));
}

export async function personalSendText(request, env, otherId, ctx) {
  const user = await requirePersonal(request, env);
  const target = await targetUser(env, otherId);
  await requireCanSend(env, user, target);
  await rateLimit(env, `personal-send:${user.id}`, 30, 60);
  const body = await readBody(request, 8192);
  const text = cleanBody(body);
  const replyToId = cleanString(pick(body, "replyToId"), 80);
  const snap = await replySnapshot(env, user, target, replyToId);
  const { id, seq, createdAt } = await insertMessage(env, user, target, {
    body: text, replyToId: snap ? replyToId : "", replySnapshot: snap,
  });
  await pushNewMessage(env, ctx, user, target, id, text, false);
  return ok({ message: messageOut({
    id, seq, sender_id: user.id, body: text, created_at: createdAt,
    reply_to_id: snap ? replyToId : "", reply_snapshot: snap,
  }, user.id, target.name) }, 201);
}

export async function personalSendVoice(request, env, otherId, ctx) {
  const user = await requirePersonal(request, env);
  const target = await targetUser(env, otherId);
  const rel = await requireCanSend(env, user, target);
  if (rel.ownerPair && !rel.isOwner) {
    // Voice TO the Owner: its own control, default Off,
    // enforced literally (Admin team/testers do not pass).
    if (!(await featureAllowedStrictForUser(
        env, VOICE_OWNER_FEATURE, user.id))) {
      throw new ApiError(403, "voice_to_owner_coming_soon",
        "Voice messages to the Owner are coming soon. You "
        + "can write a text message to the Owner now. "
        + "Owner کو وائس پیغام جلد آ رہا ہے، ابھی لکھ کر "
        + "پیغام بھیج سکتے ہیں۔");
    }
  } else if (!rel.isOwner) {
    await assertFeatureOn(env, "chat-voice-personal",
      "Voice messages in Personal messages", user.id);
  }
  await rateLimit(env, `personal-voice:${user.id}`, 15, 60);
  const privileged = Boolean(await adminTaggedRole(env, user.id));
  const voice = await readVoiceUpload(request, privileged);
  if (!privileged) {
    await ensureChatTables(env);
    await assertVoiceDailyLimit(env, user.id, voice.sizeBytes);
  }
  const id = crypto.randomUUID();
  const stored = await storeVoiceAudio(env, id, voice);
  const { seq, createdAt } = await insertMessage(env, user, target, {
    id, body: voice.caption || "",
    audioBase64: stored.base64, audioKey: stored.key,
    audioMime: voice.mime, audioDurationMs: voice.durationMs,
    audioSizeBytes: voice.sizeBytes,
  });
  await pushNewMessage(env, ctx, user, target, id,
    voice.caption || "Voice note", true);
  return ok({ message: messageOut({
    id, seq, sender_id: user.id, body: voice.caption || "",
    created_at: createdAt, audio_duration_ms: voice.durationMs,
    audio_size_bytes: voice.sizeBytes, audio_key: stored.key,
    audio_has_bytes: Boolean(stored.base64),
  }, user.id, target.name) }, 201);
}

export async function personalSendAttach(request, env, otherId, ctx) {
  const user = await requirePersonal(request, env);
  const target = await targetUser(env, otherId);
  const rel = await requireCanSend(env, user, target);
  const privileged = Boolean(await adminTaggedRole(env, user.id));
  if (rel.ownerPair && !rel.isOwner) {
    // Files TO the Owner: separate control, default Off,
    // enforced literally. Turning voice-to-Owner On never
    // turns this On.
    if (!(await featureAllowedStrictForUser(
        env, ATTACH_OWNER_FEATURE, user.id))) {
      throw new ApiError(403, "attach_to_owner_coming_soon",
        "Sending files to the Owner is coming soon. You can "
        + "write a text message to the Owner now. "
        + "Owner کو فائل بھیجنا جلد آ رہا ہے، ابھی لکھ کر "
        + "پیغام بھیج سکتے ہیں۔");
    }
  } else if (!rel.isOwner) {
    await assertAttachmentsAllowed(env, user.id, false,
      ATTACH_FEATURE_KEYS.personal);
  }
  await rateLimit(env, `personal-attach:${user.id}`, 15, 60);
  const id = crypto.randomUUID();
  const type = (request.headers.get("content-type") || "").toLowerCase();
  let caption = "", cols;
  if (type.includes("application/json")) {
    const body = await readBody(request, 8192);
    const contact = cleanContact(body);
    caption = cleanString(pick(body, "caption", "body"), 1001);
    if (caption.length > CHAT_MAX_LENGTH) {
      throw new ApiError(400, "message_too_long",
        `Caption is too long. Keep it under ${CHAT_MAX_LENGTH} characters.`);
    }
    cols = { attachKind: "contact", contactName: contact.name,
      contactPhone: contact.phone };
  } else {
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
    await assertAndCountAttachDaily(env, user.id, bytes.length,
      privileged);
    const stored = await storeAttachment(env, id, bytes, valid.mime);
    cols = { attachKind: valid.kind, attachName: valid.name,
      attachMime: valid.mime, attachSize: bytes.length,
      attachDurationMs: attachDurationFromRequest(request),
      attachKey: stored.key, attachBase64: stored.base64 };
  }
  const { seq, createdAt } = await insertMessage(env, user, target, {
    id, body: caption, ...cols,
  });
  const summaryRow = {
    attach_kind: cols.attachKind, attach_name: cols.attachName || "",
    attach_mime: cols.attachMime || "",
    attach_size: cols.attachSize || null,
    attach_duration_ms: cols.attachDurationMs || null,
    attach_key: cols.attachKey || null,
    attach_has_bytes: Boolean(cols.attachBase64),
    contact_name: cols.contactName || "",
    contact_phone: cols.contactPhone || "",
  };
  await pushNewMessage(env, ctx, user, target, id,
    attachmentSummary(summaryRow) || "Attachment", false);
  return ok({ message: messageOut({
    id, seq, sender_id: user.id, body: caption,
    created_at: createdAt, ...summaryRow,
  }, user.id, target.name) }, 201);
}

async function ownConversationMessage(env, user, messageId) {
  const row = await first(env,
    `SELECT * FROM personal_messages WHERE id = ?
       AND (pair_low = ? OR pair_high = ?)`,
    messageId, user.id, user.id);
  if (!row) {
    throw new ApiError(404, "message_not_found",
      "That message is no longer available.");
  }
  return row;
}
function otherOf(row, meId) {
  return row.pair_low === meId ? row.pair_high : row.pair_low;
}
/** Message-level access follows conversation access: Owner
 *  pair always, otherwise Personal messages allowed for me. */
async function assertMessageAccess(env, user, row) {
  const otherId = otherOf(row, user.id);
  if (isOwnerPair(user.id, otherId, await ownerUserId(env))) return;
  await assertFeatureOn(env, PERSONAL_FEATURE,
    "Personal messages", user.id);
}

export async function personalVoiceAudio(request, env, messageId) {
  const user = await requirePersonal(request, env);
  const row = await ownConversationMessage(env, user, messageId);
  await assertMessageAccess(env, user, row);
  const base64 = await voiceAudioBase64(env, row);
  if (!base64) {
    throw new ApiError(410, "voice_expired",
      "This voice note is no longer available.");
  }
  return ok({ audioBase64: base64, mimeType: row.audio_mime || "audio/mp4",
    durationMs: row.audio_duration_ms || 0 });
}

export async function personalAttachDownload(request, env, messageId) {
  const user = await requirePersonal(request, env);
  const row = await ownConversationMessage(env, user, messageId);
  await assertMessageAccess(env, user, row);
  if (!row.attach_kind || row.attach_kind === "contact") {
    throw new ApiError(404, "attachment_not_found",
      "That file is no longer available.");
  }
  return attachmentDownload(env, row, request);
}

export async function personalDeleteForMe(request, env, messageId) {
  const user = await requirePersonal(request, env);
  const row = await ownConversationMessage(env, user, messageId);
  await assertMessageAccess(env, user, row);
  await run(env,
    `INSERT OR IGNORE INTO personal_hides (user_id, message_id)
     VALUES (?, ?)`, user.id, messageId);
  return ok({ deletedForMe: true,
    message: "Deleted for you only. Your friend still has it." });
}

export async function personalDeleteForEveryone(request, env, messageId, ctx) {
  const user = await requirePersonal(request, env);
  const row = await ownConversationMessage(env, user, messageId);
  await assertMessageAccess(env, user, row);
  if (row.sender_id !== user.id) {
    throw new ApiError(403, "delete_not_own",
      "You can delete for everyone only your own sent message. "
      + "For your friend's message, use Delete for me.");
  }
  const otherId = otherOf(row, user.id);
  await run(env, "DELETE FROM personal_messages WHERE id = ?", messageId);
  await run(env,
    "DELETE FROM personal_hides WHERE message_id = ?", messageId);
  await deleteVoiceObjects(env, [row.audio_key]);
  await deleteAttachmentObject(env, row);
  await deleteObjectKeys(env, [row.body_key]);
  await schedulePush(ctx, notifyDeletedPersonal(env, {
    recipientId: otherId, messageId, conversationId: user.id,
  }));
  return ok({ deletedForEveryone: true,
    message: "Deleted for everyone." });
}

export async function personalClearForMe(request, env, otherId) {
  const user = await requirePersonal(request, env);
  const target = await targetUser(env, otherId);
  await assertCanOpenConversation(
    env, user, target, await ownerUserId(env));
  const [low, high] = pair(user.id, target.id);
  const max = await first(env,
    `SELECT COALESCE(MAX(seq), 0) AS seq FROM personal_messages
      WHERE pair_low = ? AND pair_high = ?`, low, high);
  const body = await readBody(request, 4096).catch(() => ({}));
  const hide = Boolean(pick(body, "deleteConversation"));
  await run(env,
    `INSERT INTO personal_chat_state
       (user_id, other_id, cleared_before_seq, hidden)
     VALUES (?, ?, ?, ?)
     ON CONFLICT(user_id, other_id) DO UPDATE SET
       cleared_before_seq = excluded.cleared_before_seq,
       hidden = excluded.hidden`,
    user.id, target.id, max.seq || 0, hide ? 1 : 0);
  return ok({ clearedForMe: true,
    message: hide
      ? "Conversation deleted for you only. Your friend still "
        + "has it. A new message will bring it back."
      : "Chat cleared for you only. Your friend still has it." });
}

export async function personalMute(request, env, otherId) {
  const user = await requirePersonal(request, env);
  const target = await targetUser(env, otherId);
  await assertCanOpenConversation(
    env, user, target, await ownerUserId(env));
  const body = await readBody(request, 4096);
  const muted = pick(body, "muted") ? 1 : 0;
  await run(env,
    `INSERT INTO personal_chat_state (user_id, other_id, muted)
     VALUES (?, ?, ?)
     ON CONFLICT(user_id, other_id) DO UPDATE SET
       muted = excluded.muted`,
    user.id, target.id, muted);
  return ok({ muted: Boolean(muted),
    message: muted
      ? `Notifications muted for ${target.name}. Messages still arrive.`
      : `Notifications on for ${target.name}.` });
}

/** Report a friend's personal message to the Admin team. */
export async function personalReport(request, env, messageId, ctx) {
  const user = await requirePersonal(request, env);
  const row = await ownConversationMessage(env, user, messageId);
  await assertMessageAccess(env, user, row);
  if (row.sender_id === user.id) {
    throw new ApiError(400, "report_own_message",
      "You cannot report your own message. Long press it and "
      + "choose Delete for everyone if you do not want it seen.");
  }
  const author = await targetUser(env, row.sender_id);
  await ensureChatTables(env);
  const already = await first(env,
    `SELECT id FROM admin_thread_messages
      WHERE user_id = ? AND kind = 'report' AND report_message_id = ?
      LIMIT 1`, user.id, messageId);
  if (already) {
    return ok({ reported: true, alreadyReported: true,
      message: "You already reported this message. The admin "
        + "team can see your report in Message Admin team." });
  }
  const privileged = Boolean(await adminTaggedRole(env, user.id));
  const body = await readBody(request,
    privileged ? 24_000_000 : 1_700_000);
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
      + "Send report to admin team.");
  }
  const voice = hasVoice
    ? cleanVoice({ ...body, body: reason }, privileged) : null;
  await rateLimit(env, `personal-report:${user.id}`, 5, 3600);
  if (voice && !privileged) {
    await assertVoiceDailyLimit(env, user.id, voice.sizeBytes);
  }
  await hydrateBodies(env, [row]);
  const snapshot = messageSummary(row);
  const reportText = "Personal message report. Reported message by "
    + author.name + ": \"" + snapshot + "\" Reason: "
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
          audio_size_bytes, report_source)
       VALUES (?, ?, 'user', ?, ?, ?, ?, 'report', ?, ?, ?, ?, ?,
         ?, ?, ?, ?, ?, 'personal')`,
      id, user.id, user.name, reportText, now, now, row.id,
      author.id, author.name, snapshot, row.created_at || "",
      stored.base64, stored.key,
      voice ? voice.mime : "",
      voice ? voice.durationMs : null,
      voice ? voice.sizeBytes : null);
  } catch (err) {
    if (/unique|constraint/i.test(String(err?.message || err))) {
      return ok({ reported: true, alreadyReported: true,
        message: "You already reported this message. The admin "
          + "team can see your report in Message Admin team." });
    }
    throw err;
  }
  await logSecurityEvent(env, "personal_message_reported", row.id,
    "", user.id);
  await schedulePush(ctx, notifyMessageReport(env, {
    reporter: user, authorName: author.name, reason,
    voice: Boolean(voice), personal: true,
  }));
  return ok({ reported: true, alreadyReported: false,
    message: "Report sent to the admin team. You can see it in "
      + "Message Admin team, and their reply will appear there." }, 201);
}

/** Remove every personal row for a deleted account. */
export async function deletePersonalDataForUser(env, userId) {
  await ensurePersonalTables(env);
  const rows = await all(env,
    `SELECT id, audio_key, attach_key, body_key
       FROM personal_messages
      WHERE pair_low = ? OR pair_high = ?`, userId, userId);
  await deleteVoiceObjects(env, rows.map((r) => r.audio_key));
  for (const r of rows) await deleteAttachmentObject(env, r);
  await deleteObjectKeys(env, rows.map((r) => r.body_key));
  await run(env,
    `DELETE FROM personal_messages
      WHERE pair_low = ? OR pair_high = ?`, userId, userId);
  await run(env,
    `DELETE FROM personal_friends
      WHERE pair_low = ? OR pair_high = ?`, userId, userId);
  await run(env,
    `DELETE FROM personal_blocks
      WHERE blocker_id = ? OR blocked_id = ?`, userId, userId);
  await run(env,
    "DELETE FROM personal_settings WHERE user_id = ?", userId);
  await run(env,
    `DELETE FROM personal_chat_state
      WHERE user_id = ? OR other_id = ?`, userId, userId);
  await run(env,
    "DELETE FROM personal_hides WHERE user_id = ?", userId);
  await run(env,
    `DELETE FROM personal_conversations
      WHERE pair_low = ? OR pair_high = ?`, userId, userId);
}

// ---------- Storage usage + Owner clear-all ----------
// Owner order 2026-12-25: BCW Admin -> Chat -> More options
// -> Clear all personal messages, with storage usage/counts
// and strong confirmation. Separate right personalClearAll,
// default Off, only Owner gives/takes it. Friends remain,
// empty inbox conversation names remain, submitted reports
// (admin_thread_messages snapshots) are NOT touched, and
// personal notifications are removed from shades.

async function tableStats(env, sql) {
  try {
    const row = await first(env, sql);
    return row || {};
  } catch { return {}; } // table not created yet
}

export async function personalStorageStats(env) {
  await ensurePersonalTables(env);
  const p = await tableStats(env,
    `SELECT COUNT(*) AS messages,
       COUNT(DISTINCT pair_low || ':' || pair_high) AS conversations,
       COALESCE(SUM(LENGTH(body)), 0) AS text_db_chars,
       COALESCE(SUM(LENGTH(body_preview)), 0) AS preview_chars,
       SUM(CASE WHEN body_key IS NOT NULL AND body_key != ''
         THEN 1 ELSE 0 END) AS text_archived,
       COALESCE(SUM(body_bytes), 0) AS text_archived_bytes,
       SUM(CASE WHEN audio_duration_ms IS NOT NULL
         THEN 1 ELSE 0 END) AS voice_notes,
       COALESCE(SUM(audio_size_bytes), 0) AS voice_bytes,
       SUM(CASE WHEN audio_key IS NOT NULL AND audio_key != ''
         THEN 1 ELSE 0 END) AS voice_in_bulk,
       SUM(CASE WHEN audio_base64 IS NOT NULL AND audio_base64 != ''
         THEN 1 ELSE 0 END) AS voice_in_db,
       SUM(CASE WHEN attach_kind != '' AND attach_kind != 'contact'
         THEN 1 ELSE 0 END) AS files,
       COALESCE(SUM(attach_size), 0) AS file_bytes,
       SUM(CASE WHEN attach_key IS NOT NULL AND attach_key != ''
         THEN 1 ELSE 0 END) AS files_in_bulk,
       SUM(CASE WHEN attach_base64 IS NOT NULL AND attach_base64 != ''
         THEN 1 ELSE 0 END) AS files_in_db
     FROM personal_messages`);
  const conv = await tableStats(env,
    "SELECT COUNT(*) AS n FROM personal_conversations");
  const friends = await tableStats(env,
    `SELECT COUNT(*) AS n FROM personal_friends
      WHERE status = 'accepted'`);
  const thread = await tableStats(env,
    `SELECT COUNT(*) AS messages,
       COALESCE(SUM(LENGTH(body)), 0) AS text_db_chars,
       COALESCE(SUM(audio_size_bytes), 0) AS voice_bytes,
       COALESCE(SUM(attach_size), 0) AS file_bytes
     FROM admin_thread_messages`);
  const pub = await tableStats(env,
    `SELECT COUNT(*) AS messages,
       COALESCE(SUM(LENGTH(body)), 0) AS text_db_chars,
       COALESCE(SUM(audio_size_bytes), 0) AS voice_bytes,
       COALESCE(SUM(attach_size), 0) AS file_bytes
     FROM chat_messages`);
  const num = (v) => Number(v || 0);
  const bulkBytes = num(p.text_archived_bytes)
    + num(p.voice_bytes) + num(p.file_bytes);
  return {
    bulkStorageConfigured: bulkStorageConfigured(env),
    // Owner-stated plan sizes (approximate): small database
    // about 500 MB, bulk object storage 10 GB. Counts below
    // are measured; percentages are against those sizes.
    databaseLimitBytesApprox: 500 * 1024 * 1024,
    bulkLimitBytesApprox: 10 * 1024 * 1024 * 1024,
    personal: {
      messages: num(p.messages),
      conversationsWithMessages: num(p.conversations),
      conversationsKept: num(conv.n),
      acceptedFriendships: num(friends.n),
      textInDatabaseChars: num(p.text_db_chars),
      textPreviewChars: num(p.preview_chars),
      textArchivedMessages: num(p.text_archived),
      textArchivedBytes: num(p.text_archived_bytes),
      voiceNotes: num(p.voice_notes),
      voiceBytes: num(p.voice_bytes),
      voiceInBulkStorage: num(p.voice_in_bulk),
      voiceInDatabase: num(p.voice_in_db),
      files: num(p.files),
      fileBytes: num(p.file_bytes),
      filesInBulkStorage: num(p.files_in_bulk),
      filesInDatabase: num(p.files_in_db),
      bulkBytesApprox: bulkBytes,
    },
    adminTeamThread: {
      messages: num(thread.messages),
      textInDatabaseChars: num(thread.text_db_chars),
      voiceBytes: num(thread.voice_bytes),
      fileBytes: num(thread.file_bytes),
    },
    publicChat: {
      messages: num(pub.messages),
      textInDatabaseChars: num(pub.text_db_chars),
      voiceBytes: num(pub.voice_bytes),
      fileBytes: num(pub.file_bytes),
    },
  };
}

/** GET storage counts for the clear-all screen. */
export async function adminPersonalStorage(request, env) {
  await requirePermission(request, env, "personalClearAll");
  return ok({ storage: await personalStorageStats(env) });
}

/** Clear ALL personal messages/files for everyone.
 *  Body must carry { confirm: true } (the app asks first,
 *  with the undownloaded-files warning). */
export async function adminClearAllPersonal(request, env, ctx) {
  const admin = await requirePermission(
    request, env, "personalClearAll");
  await ensurePersonalTables(env);
  const body = await readBody(request, 4096).catch(() => ({}));
  if (pick(body, "confirm") !== true) {
    throw new ApiError(400, "clear_all_confirm_required",
      "Confirmation is required before clearing all personal "
      + "messages. Voice notes and files that members have "
      + "not downloaded yet will be gone and cannot be "
      + "recovered.");
  }
  const before = await personalStorageStats(env);
  const rows = await all(env,
    `SELECT audio_key, attach_key, body_key
       FROM personal_messages
      WHERE (audio_key IS NOT NULL AND audio_key != '')
         OR (attach_key IS NOT NULL AND attach_key != '')
         OR (body_key IS NOT NULL AND body_key != '')`);
  await deleteObjectKeys(env, [
    ...rows.map((r) => r.audio_key),
    ...rows.map((r) => r.attach_key),
    ...rows.map((r) => r.body_key),
  ]);
  await run(env, "DELETE FROM personal_messages");
  await run(env, "DELETE FROM personal_hides");
  // Kept on purpose: personal_friends, personal_conversations
  // (empty inbox names), personal_chat_state (mute/cleared
  // marks), blocks/settings, and every submitted report in
  // admin_thread_messages.
  await logSecurityEvent(env, "personal_messages_cleared_all",
    `${before.personal.messages} personal messages cleared `
    + `by ${admin.email}`, "", null);
  await alertOwnerOfAdminAction(env, admin,
    `cleared all personal messages `
    + `(${before.personal.messages} messages deleted, `
    + `friends and empty inboxes kept)`);
  await schedulePush(ctx, notifyDeletedAllPersonal(env));
  return ok({
    cleared: true,
    deletedMessages: before.personal.messages,
    conversationsKept: before.personal.conversationsKept,
    acceptedFriendshipsKept: before.personal.acceptedFriendships,
    reportsKept: true,
    storageBefore: before,
    storageAfter: await personalStorageStats(env),
    message: "All personal messages and files cleared for "
      + "everyone. Friends and empty inbox names remain. "
      + "Submitted reports were not deleted.",
  });
}
