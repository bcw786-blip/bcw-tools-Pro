// Personal messages + profile bundle + deletion push
// (owner order 2026-12-24): friend request mandatory, only
// accepted friends message, Coming soon for ordinary members,
// block/report/delete rules, name/Gmail/WhatsApp in one
// profile approval, deletion push carries no message text
// and only reaches deletion-capable app versions, Password
// help WhatsApp right exists and defaults Off.
// Mock D1 via node:sqlite; no network.
import { DatabaseSync } from "node:sqlite";
import assert from "node:assert";
import worker from "./index.js";
import { sha256Hex } from "./util.js";
import {
  FEATURE_DEFAULTS, FEATURE_KEYS, FEATURE_TESTER_DEFAULTS,
  NEW_BUNDLE_FEATURE_KEYS,
} from "./db.js";
import {
  pushDataPayload, versionAtLeast, notifyFriendPresence,
  FRIEND_PRESENCE_MIN_VERSION,
} from "./push.js";
import {
  setUserPresenceState, ensurePresenceColumns,
} from "./presence.js";
import {
  effectivePermissions, sanitizePermissions,
} from "./admin.js";

assert.equal(FEATURE_DEFAULTS["personal-messages"], "off");
// Friend requests: own fourth control, ON ordinary from the
// start, not a new-bundle Off key; testers default On too.
assert.equal(FEATURE_DEFAULTS["friend-requests"], "on");
assert.equal(FEATURE_KEYS.includes("friend-requests"), true);
assert.equal(
  NEW_BUNDLE_FEATURE_KEYS.includes("friend-requests"), false);
assert.equal(FEATURE_TESTER_DEFAULTS["friend-requests"], true);
assert.equal(FRIEND_PRESENCE_MIN_VERSION, "2.11.8");
const presencePayload = pushDataPayload({
  kind: "friend_presence", presenceState: "online",
  senderId: "u1", name: "Ahmad",
});
assert.equal(presencePayload.presenceState, "online");
assert.equal(FEATURE_DEFAULTS["chat-files-personal"], "off");
assert.equal(FEATURE_DEFAULTS["chat-voice-personal"], "off");
assert.equal(FEATURE_KEYS.includes("name-change"), false);
assert.equal(effectivePermissions(
  { role: "admin", permissions: null }).passwordHelpWhatsapp,
  false);
assert.equal(effectivePermissions(
  { role: "owner" }).passwordHelpWhatsapp, true);
// Personal reports right: default Off, Owner grant/take only.
assert.equal(effectivePermissions(
  { role: "admin", permissions: null }).personalReports, false);
assert.equal(sanitizePermissions({ personalReports: true },
  { role: "admin",
    permissions: JSON.stringify({ manageAdmins: true,
      personalReports: true }) }, null).personalReports, false);
assert.equal(sanitizePermissions({ personalReports: true },
  { role: "owner" }, null).personalReports, true);
// Deletion payload: ids only, never the deleted words.
const del = pushDataPayload({
  kind: "message_deleted", action: "delete_notification",
  scope: "public_chat", messageId: "m1",
});
assert.equal(del.messageId, "m1");
assert.equal(del.body, "");
assert.equal(versionAtLeast("2.11.7", "2.11.7"), true);
assert.equal(versionAtLeast("2.11.6", "2.11.7"), false);
assert.equal(versionAtLeast("", "2.11.7"), false);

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
CREATE TABLE admins (id TEXT PRIMARY KEY, email TEXT UNIQUE,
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
const env = { DB: { prepare: (sql) => new Stmt(sqlite, sql) },
  ADMIN_EMAIL: "owner@gmail.com" };
const now = new Date().toISOString();
const later = new Date(Date.now() + 86400000).toISOString();
const tokens = {};
async function session(userId, role) {
  const token = "tok-" + userId;
  sqlite.prepare(`INSERT INTO sessions (id,user_id,role,token_hash,
    created_at,expires_at) VALUES (?,?,?,?,?,?)`)
    .run("s-" + userId, userId, role, await sha256Hex(token),
      now, later);
  tokens[userId] = token;
}
for (const [id, name] of [
  ["u1", "Ahmad Tester"], ["u2", "Bilal Tester"],
  ["u3", "Ordinary Omar"],
]) {
  sqlite.prepare(`INSERT INTO users (id,name,email,whatsapp,gender,
    password_hash,status,email_verified_at,created_at,updated_at)
    VALUES (?,?,?,?,'male','x','approved',?,?,?)`)
    .run(id, name, `${id}@gmail.com`, "+92300000000" + id[1],
      now, now, now);
  await session(id, "user");
}
// u1/u2 are owner-made testers; u3 is ordinary.
sqlite.prepare("INSERT INTO settings (key,value,updated_at) "
  + "VALUES ('update_testers',?,?)")
  .run(JSON.stringify(["u1", "u2"]), now);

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

// Ordinary member: Personal section/inbox opens now (Owner
// text exception, 2026-12-25) but ordinary-to-ordinary
// Personal messages stays Coming soon; Friend requests /
// My friends open. Find a member is Off for ordinary.
let r = await call("GET", "/api/personal/inbox", { as: "u3" });
assert.equal(r.status, 200);
assert.equal(r.data.conversations.length, 0);
assert.equal(r.data.personalMessagesAllowed, false);
assert.equal(r.data.findMemberAllowed, false);
r = await call("GET", "/api/personal/members", { as: "u3" });
assert.equal(r.status, 403);
r = await call("GET", "/api/personal/search?q=Bilal", { as: "u3" });
assert.equal(r.status, 403);
r = await call("GET", "/api/personal/friends", { as: "u3" });
assert.equal(r.status, 200);
assert.equal(r.data.counts.friends, 0);
// Friend request while target offline: refused (online
// profile only while Find a member is Off).
await ensurePresenceColumns(env);
sqlite.prepare(`UPDATE users SET presence_state='offline',
  last_seen_at=? WHERE id='u3'`)
  .run(new Date(Date.now() - 3600000).toISOString());
r = await call("POST", "/api/personal/friends/u3/request",
  { as: "u1", body: { source: "online" } });
assert.equal(r.status, 403);
// The app announces this message in place under Send, so it
// must always carry the real reason, never an empty error.
assert.equal(r.data.error.code, "friend_request_online_only");
assert.match(r.data.error.message, /online right now/);
r = await call("POST", "/api/personal/friends/u3/request",
  { as: "u1", body: { source: "find-member" } });
assert.equal(r.status, 403);
assert.match(r.data.error.message, /online/);
// Tester CAN friend-request an ordinary member who is online.
sqlite.prepare(`UPDATE users SET presence_state='online',
  presence_visibility='everyone', last_seen_at=? WHERE id='u3'`)
  .run(new Date().toISOString());
r = await call("POST", "/api/personal/friends/u3/request",
  { as: "u1", body: { source: "online" } });
assert.equal(r.status, 201);
assert.equal(r.data.relationship.friendFeatureAllowedOther,
  true);
assert.equal(r.data.relationship.featureAllowedOther, false);
assert.equal(r.data.relationship.canMessage, false);
// Ordinary member sees the waiting request in chat summary
// even though Personal messages is Off.
r = await call("GET", "/api/chat/summary", { as: "u3" });
assert.equal(r.data.personalPendingRequests, 1);
assert.equal(r.data.personalUnread, 0);
// Ordinary accepts: friends, but still no messaging either way.
r = await call("POST", "/api/personal/friends/u1/accept",
  { as: "u3", body: {} });
assert.equal(r.status, 200);
assert.equal(r.data.relationship.state, "friends");
assert.equal(r.data.relationship.canMessage, false);
assert.match(r.data.message, /coming soon/i);
r = await call("GET", "/api/personal/friends", { as: "u3" });
assert.equal(r.data.friends.length, 1);
assert.equal(r.data.friends[0].canMessage, false);
r = await call("POST", "/api/personal/conversations/u3/messages",
  { as: "u1", body: { body: "salam" } });
assert.equal(r.status, 403);
r = await call("POST", "/api/personal/conversations/u1/messages",
  { as: "u3", body: { body: "salam" } });
assert.equal(r.status, 403);
// Presence transition: first online is a change, heartbeat
// repeat is not, offline is, repeat offline is not. Silent
// push reaches accepted friends only (counted here; FCM is
// not configured in tests so nothing is attempted).
await ensurePresenceColumns(env);
sqlite.prepare("UPDATE users SET presence_state='offline', "
  + "last_seen_at=? WHERE id='u1'")
  .run(new Date(Date.now() - 3600000).toISOString());
let pres = await setUserPresenceState(env,
  { id: "u1", name: "Ahmad Tester" }, "online");
assert.equal(pres.changed, true);
pres = await setUserPresenceState(env,
  { id: "u1", name: "Ahmad Tester" }, "online");
assert.equal(pres.changed, false);
let fp = await notifyFriendPresence(env, {
  sender: { id: "u1", name: "Ahmad Tester" },
  online: true, visibility: "everyone",
});
assert.equal(fp.recipients, 1); // only u3 so far
fp = await notifyFriendPresence(env, {
  sender: { id: "u1", name: "Ahmad Tester" },
  online: true, visibility: "nobody",
});
assert.equal(fp.recipients, 0);
pres = await setUserPresenceState(env,
  { id: "u1", name: "Ahmad Tester" }, "offline");
assert.equal(pres.changed, true);
pres = await setUserPresenceState(env,
  { id: "u1", name: "Ahmad Tester" }, "offline");
assert.equal(pres.changed, false);
// Message before friendship: refused.
r = await call("POST", "/api/personal/conversations/u2/messages",
  { as: "u1", body: { body: "salam" } });
assert.equal(r.status, 403);
// Friend request (target online), then accept.
sqlite.prepare(`UPDATE users SET presence_state='online',
  presence_visibility='everyone', last_seen_at=? WHERE id='u2'`)
  .run(new Date().toISOString());
r = await call("POST", "/api/personal/friends/u2/request",
  { as: "u1", body: { source: "online" } });
assert.equal(r.status, 201);
assert.equal(r.data.relationship.state, "sent");
r = await call("GET", "/api/personal/friends", { as: "u2" });
assert.equal(r.data.received.length, 1);
assert.equal(r.data.received[0].name, "Ahmad Tester");
assert.equal("email" in r.data.received[0], false);
assert.equal("whatsapp" in r.data.received[0], false);
// Still cannot message before accept.
r = await call("POST", "/api/personal/conversations/u1/messages",
  { as: "u2", body: { body: "salam" } });
assert.equal(r.status, 403);
r = await call("POST", "/api/personal/friends/u1/accept",
  { as: "u2", body: {} });
assert.equal(r.data.relationship.state, "friends");
// Send + unread + first unread.
r = await call("POST", "/api/personal/conversations/u2/messages",
  { as: "u1", body: { body: "Assalam-o-Alaikum" } });
assert.equal(r.status, 201);
const msg1 = r.data.message.id;
r = await call("GET", "/api/personal/inbox", { as: "u2" });
assert.equal(r.data.unreadTotal, 1);
assert.equal(r.data.conversations[0].unread, 1);
r = await call("GET", "/api/personal/conversations/u1",
  { as: "u2" });
assert.equal(r.data.unreadCount, 1);
assert.equal(r.data.firstUnreadId, msg1);
assert.equal(r.data.messages.length, 1);
// Delete for me: only my side.
r = await call("POST",
  `/api/personal/messages/${msg1}/delete-for-me`,
  { as: "u2", body: {} });
assert.equal(r.status, 200);
r = await call("GET", "/api/personal/conversations/u1",
  { as: "u2" });
assert.equal(r.data.messages.length, 0);
r = await call("GET", "/api/personal/conversations/u2",
  { as: "u1" });
assert.equal(r.data.messages.length, 1);
// Delete for everyone: only own message.
r = await call("POST",
  `/api/personal/messages/${msg1}/delete-for-everyone`,
  { as: "u2", body: {} });
assert.equal(r.status, 403);
r = await call("POST",
  `/api/personal/messages/${msg1}/delete-for-everyone`,
  { as: "u1", body: {} });
assert.equal(r.status, 200);
r = await call("GET", "/api/personal/conversations/u2",
  { as: "u1" });
assert.equal(r.data.messages.length, 0);
// Report the friend's message.
r = await call("POST", "/api/personal/conversations/u1/messages",
  { as: "u2", body: { body: "bad words here" } });
const msg2 = r.data.message.id;
r = await call("POST", `/api/personal/messages/${msg2}/report`,
  { as: "u1", body: { reason: "abuse" } });
assert.equal(r.status, 201);
r = await call("POST", `/api/personal/messages/${msg2}/report`,
  { as: "u1", body: { reason: "again" } });
assert.equal(r.data.alreadyReported, true);
// Block ends friendship and messaging.
r = await call("POST", "/api/personal/block/u2",
  { as: "u1", body: {} });
assert.equal(r.data.relationship.state, "blocked_by_me");
r = await call("POST", "/api/personal/conversations/u1/messages",
  { as: "u2", body: { body: "hello?" } });
assert.equal(r.status, 403);
r = await call("GET", "/api/personal/relationship/u1",
  { as: "u2" });
assert.equal(r.data.relationship.state, "unavailable");

// Profile bundle: name + Gmail + WhatsApp in one approval.
r = await call("GET", "/api/me/profile", { as: "u1" });
assert.equal(r.status, 200);
const profile = r.data.profile;
r = await call("POST", "/api/me/profile", { as: "u1", body: {
  ...profile, name: "Ahmad New Name",
  email: "ahmad.new@gmail.com", whatsapp: "+923001112233",
  gender: "male",
} });
assert.equal(r.status, 200, JSON.stringify(r.data));
const pending = r.data.pendingRequest
  || r.data.profile?.pendingRequest;
assert.ok(pending, "pending request expected");
assert.equal(pending.changes.name.new, "Ahmad New Name");
assert.equal(pending.changes.email.new, "ahmad.new@gmail.com");
assert.equal(pending.changes.whatsapp.new, "+923001112233");
// Nothing applied before approval.
const row = sqlite.prepare(
  "SELECT name,email,whatsapp FROM users WHERE id='u1'").get();
assert.equal(row.name, "Ahmad Tester");
assert.equal(row.email, "u1@gmail.com");

console.log("personal.test.mjs: all checks passed");
