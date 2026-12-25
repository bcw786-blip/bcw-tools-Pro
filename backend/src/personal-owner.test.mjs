// Owner exception + Find a member + inbox search + R2 text
// archive + official broadcast info/sender exclusion +
// Owner clear-all (owner order 2026-12-25).
// Mock D1 via node:sqlite, mock R2 bucket; no network.
import { DatabaseSync } from "node:sqlite";
import assert from "node:assert";
import worker from "./index.js";
import { sha256Hex } from "./util.js";
import {
  FEATURE_DEFAULTS, FEATURE_TESTER_DEFAULTS,
} from "./db.js";
import {
  effectivePermissions, sanitizePermissions,
} from "./admin.js";

// Feature defaults.
assert.equal(FEATURE_DEFAULTS["personal-messages"], "off");
assert.equal(FEATURE_DEFAULTS["personal-find-member"], "off");
assert.equal(FEATURE_DEFAULTS["personal-voice-owner"], "off");
assert.equal(FEATURE_DEFAULTS["personal-attach-owner"], "off");
assert.equal(FEATURE_TESTER_DEFAULTS["personal-find-member"], false);
assert.equal(FEATURE_TESTER_DEFAULTS["personal-voice-owner"], false);
assert.equal(FEATURE_TESTER_DEFAULTS["personal-attach-owner"], false);
// Live Studio: Hidden ordinary, For testers Off initially.
assert.equal(FEATURE_DEFAULTS["live-studio"], "hidden");
assert.equal(FEATURE_TESTER_DEFAULTS["live-studio"], false);
// Clear-all right: default Off, only Owner grants it.
assert.equal(effectivePermissions(
  { role: "admin", permissions: null }).personalClearAll, false);
assert.equal(effectivePermissions(
  { role: "owner" }).personalClearAll, true);
assert.equal(sanitizePermissions({ personalClearAll: true },
  { role: "admin",
    permissions: JSON.stringify({ manageAdmins: true,
      personalClearAll: true }) }, null).personalClearAll, false);
assert.equal(sanitizePermissions({ personalClearAll: true },
  { role: "owner" }, null).personalClearAll, true);
// Broadcast right stays default Off / Owner-granted.
assert.equal(effectivePermissions(
  { role: "admin", permissions: null }).chatBroadcast, false);

class Stmt {
  constructor(db, sql) { this.db = db; this.sql = sql; this.params = []; }
  bind(...params) {
    this.params = params.map((v) => v === undefined ? null
      : typeof v === "boolean" ? Number(v) : v);
    return this;
  }
  async all() {
    return { results: this.db.prepare(this.sql).all(...this.params),
      success: true, meta: {} };
  }
  async first() {
    return this.db.prepare(this.sql).get(...this.params) || null;
  }
  async run() {
    const info = this.db.prepare(this.sql).run(...this.params);
    return { success: true, meta: { changes: Number(info.changes) } };
  }
}
const sqlite = new DatabaseSync(":memory:");
sqlite.exec(`
CREATE TABLE users (id TEXT PRIMARY KEY, name TEXT, email TEXT,
  whatsapp TEXT, gender TEXT, password_hash TEXT, status TEXT,
  email_verified_at TEXT, approval_requests_blocked INTEGER DEFAULT 0,
  created_at TEXT, updated_at TEXT, device_id TEXT,
  device_name TEXT DEFAULT '', device_company TEXT DEFAULT '',
  os TEXT DEFAULT '', os_version TEXT DEFAULT '',
  app_version TEXT DEFAULT '', language TEXT DEFAULT '',
  search_text TEXT DEFAULT '', last_country TEXT DEFAULT '',
  user_city TEXT DEFAULT '');
CREATE TABLE admins (id TEXT PRIMARY KEY, name TEXT, email TEXT UNIQUE,
  password_hash TEXT, recovery_key_hash TEXT, role TEXT,
  status TEXT DEFAULT 'active', must_change_password INTEGER DEFAULT 0,
  created_at TEXT, created_by TEXT, last_login_at TEXT,
  permissions TEXT, linked_user_id TEXT,
  show_admin_tag INTEGER DEFAULT 0, identity_confirmed_at TEXT,
  identity_confirmed_by TEXT);
CREATE TABLE sessions (id TEXT PRIMARY KEY, user_id TEXT, role TEXT,
  token_hash TEXT, user_agent TEXT DEFAULT '', created_at TEXT,
  expires_at TEXT);
CREATE TABLE settings (key TEXT PRIMARY KEY, value TEXT, updated_at TEXT);
CREATE TABLE security_events (id TEXT PRIMARY KEY, type TEXT,
  user_id TEXT, ip TEXT, detail TEXT, created_at TEXT);
CREATE TABLE rate_limits (key TEXT, window_start INTEGER,
  count INTEGER, PRIMARY KEY (key, window_start));
CREATE TABLE visits (id TEXT PRIMARY KEY, user_id TEXT,
  device_id TEXT, device_name TEXT DEFAULT '',
  device_company TEXT DEFAULT '', os TEXT DEFAULT '',
  os_version TEXT DEFAULT '', app_version TEXT DEFAULT '',
  language TEXT DEFAULT '', path TEXT DEFAULT '',
  country TEXT DEFAULT '', city TEXT DEFAULT '',
  region TEXT DEFAULT '', visit_date_pk TEXT, visited_at TEXT);
CREATE TABLE tool_events (id TEXT PRIMARY KEY, user_id TEXT,
  tool TEXT, action TEXT, created_at TEXT);
`);
// Mock bulk object storage (R2-shaped).
const bucket = new Map();
const BCW_FILES = {
  async put(key, bytes) {
    bucket.set(key, new Uint8Array(bytes));
  },
  async get(key) {
    const bytes = bucket.get(key);
    if (!bytes) return null;
    return { arrayBuffer: async () =>
      bytes.buffer.slice(bytes.byteOffset,
        bytes.byteOffset + bytes.byteLength) };
  },
  async delete(keyOrKeys) {
    for (const k of [].concat(keyOrKeys)) bucket.delete(k);
  },
};
const env = { DB: { prepare: (sql) => new Stmt(sqlite, sql) },
  ADMIN_EMAIL: "owner@gmail.com", BCW_FILES };
const now = new Date().toISOString();
const later = new Date(Date.now() + 86400000).toISOString();
const tokens = {};
async function session(id, role) {
  const token = "tok-" + id + "-" + role;
  sqlite.prepare(`INSERT INTO sessions (id,user_id,role,token_hash,
    created_at,expires_at) VALUES (?,?,?,?,?,?)`)
    .run("s-" + id + "-" + role, id, role,
      await sha256Hex(token), now, later);
  tokens[id + ":" + role] = token;
}
for (const [id, name] of [
  ["u0", "Owner Person"], ["u3", "Ordinary Omar"],
  ["u4", "Admin Member"], ["u5", "Second Member"],
]) {
  sqlite.prepare(`INSERT INTO users (id,name,email,whatsapp,gender,
    password_hash,status,email_verified_at,created_at,updated_at)
    VALUES (?,?,?,?,'male','x','approved',?,?,?)`)
    .run(id, name, `${id}@gmail.com`, "+92300000000" + id[1],
      now, now, now);
  await session(id, "user");
}
sqlite.prepare(`INSERT INTO admins (id,name,email,password_hash,role,
  status,created_at,permissions,linked_user_id,show_admin_tag,
  identity_confirmed_at) VALUES
  ('a-owner','Owner','owner@gmail.com','x','owner','active',?,
   NULL,'u0',1,?),
  ('a-team','Team','team@gmail.com','x','admin','active',?,
   ?,'u4',1,?)`)
  .run(now, now, now,
    JSON.stringify({ chatReply: true }), now);
await session("a-owner", "admin");
await session("a-team", "admin");

async function call(method, path, { as, body } = {}) {
  const res = await worker.fetch(new Request(
    `https://api.test${path}`, {
      method,
      headers: { "content-type": "application/json",
        ...(as ? { authorization: "Bearer " + tokens[as] } : {}) },
      ...(body !== undefined
        ? { body: JSON.stringify(body) } : {}),
    }), env, null);
  const data = await res.json().catch(() => ({}));
  return { status: res.status, data };
}
const voiceBody = {
  audioBase64: Buffer.from("fake-audio-bytes").toString("base64"),
  durationMs: 3000, mimeType: "audio/mp4",
};

// Ordinary member texts the Owner: open by default.
let r = await call("POST", "/api/personal/conversations/u0/messages",
  { as: "u3:user", body: { body: "Salam Owner" } });
assert.equal(r.status, 201, JSON.stringify(r.data));
// Owner messages any approved member, no friend request,
// member offline.
r = await call("POST", "/api/personal/conversations/u5/messages",
  { as: "u0:user", body: { body: "Salam from Owner" } });
assert.equal(r.status, 201, JSON.stringify(r.data));
// Ordinary-to-ordinary still Off.
r = await call("POST", "/api/personal/conversations/u5/messages",
  { as: "u3:user", body: { body: "hello" } });
assert.equal(r.status, 403);
// Voice / Attach TO Owner default Off (separate controls).
r = await call("POST", "/api/personal/conversations/u0/voice",
  { as: "u3:user", body: voiceBody });
assert.equal(r.status, 403);
assert.equal(r.data.error?.code || r.data.code,
  "voice_to_owner_coming_soon");
r = await call("POST", "/api/personal/conversations/u0/attach",
  { as: "u3:user",
    body: { contactName: "Someone", contactPhone: "+923001112233" } });
assert.equal(r.status, 403);
// Admin team member also cannot voice the Owner while Off.
r = await call("POST", "/api/personal/conversations/u0/voice",
  { as: "u4:user", body: voiceBody });
assert.equal(r.status, 403);
// Owner's own voice + Attach stay available.
r = await call("POST", "/api/personal/conversations/u3/voice",
  { as: "u0:user", body: voiceBody });
assert.equal(r.status, 201, JSON.stringify(r.data));
r = await call("POST", "/api/personal/conversations/u3/attach",
  { as: "u0:user",
    body: { contactName: "Office Contact",
      contactPhone: "+923009998887" } });
assert.equal(r.status, 201, JSON.stringify(r.data));
// Turning voice-to-Owner On opens voice, not Attach.
sqlite.prepare(`INSERT INTO settings (key,value,updated_at)
  VALUES ('feature_states',?,?)
  ON CONFLICT(key) DO UPDATE SET value=excluded.value`)
  .run(JSON.stringify({ "personal-voice-owner": "on" }), now);
r = await call("POST", "/api/personal/conversations/u0/voice",
  { as: "u3:user", body: voiceBody });
assert.equal(r.status, 201, JSON.stringify(r.data));
r = await call("POST", "/api/personal/conversations/u0/attach",
  { as: "u3:user",
    body: { contactName: "Someone", contactPhone: "+923001112233" } });
assert.equal(r.status, 403);
sqlite.prepare("DELETE FROM settings WHERE key='feature_states'")
  .run();

// Relationship contract for profile Message button.
r = await call("GET", "/api/personal/relationship/u0",
  { as: "u3:user" });
assert.equal(r.data.relationship.otherIsOwner, true);
assert.equal(r.data.relationship.ownerPair, true);
assert.equal(r.data.relationship.canMessage, true);
assert.equal(r.data.relationship.canVoice, false);
assert.equal(r.data.relationship.canAttach, false);
assert.equal(r.data.relationship.findMemberAllowed, false);

// Find a member: Owner complete paged list + search;
// ordinary and Admin team denied while Off.
r = await call("GET", "/api/personal/members?limit=2&offset=0",
  { as: "u0:user" });
assert.equal(r.status, 200, JSON.stringify(r.data));
assert.equal(r.data.total, 3);
assert.equal(r.data.members.length, 2);
assert.equal(r.data.hasMore, true);
assert.equal(r.data.nextOffset, 2);
assert.equal("email" in r.data.members[0], false);
r = await call("GET", "/api/personal/members?q=Second",
  { as: "u0:user" });
assert.equal(r.data.members.length, 1);
assert.equal(r.data.members[0].name, "Second Member");
r = await call("GET", "/api/personal/members", { as: "u3:user" });
assert.equal(r.status, 403);
r = await call("GET", "/api/personal/members", { as: "u4:user" });
assert.equal(r.status, 403);

// Long text archives to bulk storage; read + search still work.
const longText = "archivedword " + "x".repeat(300);
r = await call("POST", "/api/personal/conversations/u0/messages",
  { as: "u3:user", body: { body: longText } });
assert.equal(r.status, 201);
const longId = r.data.message.id;
const longRow = sqlite.prepare(
  "SELECT body, body_key, body_preview FROM personal_messages "
  + "WHERE id=?").get(longId);
assert.equal(longRow.body, "");
assert.ok(longRow.body_key.startsWith("personal-text/"));
assert.ok(bucket.has(longRow.body_key));
assert.ok(longRow.body_preview.length <= 120);
r = await call("GET", "/api/personal/conversations/u0",
  { as: "u3:user" });
assert.equal(r.status, 200);
assert.ok(r.data.messages.some((m) => m.body === longText));
// Inbox: ordinary sees only the Owner conversation.
r = await call("GET", "/api/personal/inbox", { as: "u3:user" });
assert.equal(r.data.conversations.length, 1);
assert.equal(r.data.conversations[0].userId, "u0");
assert.equal(r.data.conversations[0].isOwner, true);
// Inbox search by content (archived), by name, by contact.
r = await call("GET",
  "/api/personal/inbox/search?q=archivedword", { as: "u3:user" });
assert.equal(r.data.conversations.length, 1);
assert.equal(r.data.conversations[0].matchedMessage.id, longId);
r = await call("GET", "/api/personal/inbox/search?q=Owner%20Person",
  { as: "u3:user" });
assert.equal(r.data.conversations[0].matchedByName, true);
r = await call("GET", "/api/personal/inbox/search?q=Office%20Contact",
  { as: "u3:user" });
assert.equal(r.data.conversations.length, 1);
// Chat summary counts unread Owner messages for ordinary.
r = await call("GET", "/api/chat/summary", { as: "u5:user" });
assert.equal(r.data.personalUnread, 1);

// Official broadcast: sender copy read, sender not notified.
r = await call("POST", "/api/admin/chat/feed/send",
  { as: "a-owner:admin", body: { body: "Official hello" } });
assert.equal(r.status, 201, JSON.stringify(r.data));
assert.equal(r.data.recipients, 4);
assert.equal(r.data.notified, 3);
assert.ok(r.data.broadcastId);
assert.equal(r.data.message.broadcast, true);
assert.equal(r.data.message.broadcastId, r.data.broadcastId);
const broadcastId = r.data.broadcastId;
const ownCopy = sqlite.prepare(
  `SELECT read_by_user_at FROM admin_thread_messages
    WHERE broadcast_id=? AND user_id='u0'`).get(broadcastId);
assert.ok(ownCopy.read_by_user_at);
// Feed row belongs to all members, not one member.
r = await call("GET", "/api/admin/chat/feed",
  { as: "a-owner:admin" });
const feedRow = r.data.messages.find(
  (m) => m.broadcastId === broadcastId);
assert.ok(feedRow);
assert.equal(feedRow.userId, "");
assert.equal(feedRow.memberName, "All approved members");
assert.equal(feedRow.recipients, 4);
// Member opens thread (read) + receipt; info shows states.
r = await call("GET", "/api/chat/admin-thread", { as: "u3:user" });
const copy = r.data.messages.find(
  (m) => m.broadcastId === broadcastId);
assert.ok(copy);
r = await call("POST",
  `/api/chat/admin-thread/messages/${copy.id}/receipt`,
  { as: "u3:user", body: { kind: "seen" } });
assert.equal(r.status, 200);
r = await call("GET",
  `/api/admin/chat/feed/${broadcastId}/info`,
  { as: "a-owner:admin" });
assert.equal(r.status, 200, JSON.stringify(r.data));
assert.equal(r.data.recipients, 4);
assert.ok(r.data.readBy.some((x) => x.name === "Ordinary Omar"));
assert.ok(r.data.readBy.some((x) => x.name === "Owner Person"));
assert.ok(r.data.unreadMembers.some(
  (x) => x.name === "Second Member"));
assert.equal(JSON.stringify(r.data).includes("@gmail.com"), false);
// chatReply-only admin: no broadcast, no info.
r = await call("POST", "/api/admin/chat/feed/send",
  { as: "a-team:admin", body: { body: "nope" } });
assert.equal(r.status, 403);
r = await call("GET",
  `/api/admin/chat/feed/${broadcastId}/info`,
  { as: "a-team:admin" });
assert.equal(r.status, 403);

// Storage counts + clear-all (right, confirm, preservation).
sqlite.prepare(`INSERT INTO personal_friends
  (pair_low,pair_high,requester_id,status,created_at,updated_at)
  VALUES ('u3','u5','u3','accepted',?,?)`).run(now, now);
sqlite.prepare(`INSERT INTO admin_thread_messages
  (id,user_id,sender_type,sender_name,body,created_at,kind,
   report_source) VALUES ('rep1','u3','user','Ordinary Omar',
   'report snapshot',?,'report','personal')`).run(now);
r = await call("GET", "/api/admin/personal/storage",
  { as: "a-team:admin" });
assert.equal(r.status, 403);
r = await call("GET", "/api/admin/personal/storage",
  { as: "a-owner:admin" });
assert.equal(r.status, 200, JSON.stringify(r.data));
assert.equal(r.data.storage.bulkStorageConfigured, true);
assert.ok(r.data.storage.personal.messages >= 5);
assert.equal(r.data.storage.personal.textArchivedMessages, 1);
r = await call("POST", "/api/admin/personal/clear-all",
  { as: "a-owner:admin", body: {} });
assert.equal(r.status, 400);
const bucketBefore = bucket.size;
assert.ok(bucketBefore > 0);
r = await call("POST", "/api/admin/personal/clear-all",
  { as: "a-owner:admin", body: { confirm: true } });
assert.equal(r.status, 200, JSON.stringify(r.data));
assert.ok(r.data.deletedMessages >= 5);
assert.equal(r.data.reportsKept, true);
assert.equal(sqlite.prepare(
  "SELECT COUNT(*) AS n FROM personal_messages").get().n, 0);
assert.equal(sqlite.prepare(
  "SELECT COUNT(*) AS n FROM personal_friends "
  + "WHERE status='accepted'").get().n, 1);
assert.equal(sqlite.prepare(
  "SELECT COUNT(*) AS n FROM admin_thread_messages "
  + "WHERE id='rep1'").get().n, 1);
assert.equal(bucket.has(longRow.body_key), false);
// Empty inbox name remains for the ordinary member.
r = await call("GET", "/api/personal/inbox", { as: "u3:user" });
assert.equal(r.data.conversations.length, 1);
assert.equal(r.data.conversations[0].userId, "u0");
assert.equal(r.data.conversations[0].lastMessage, "");
assert.equal(r.data.unreadTotal, 0);

console.log("personal-owner.test.mjs: all checks passed");
