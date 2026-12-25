// Admin identity linking test (2026-12-18): owner-confirmed link by
// verified email match, Admin tag toggle, auto-approve ONLY while
// the tag is on, ordinary-member approval when off, Owner/Admin team
// thread labels. Mock D1 via node:sqlite; no network, no secrets.
// Run: node src/adminidentity.test.mjs   (from backend/)
import { DatabaseSync } from "node:sqlite";
import assert from "node:assert";
import { sha256Hex } from "./util.js";
import {
  adminLinkIdentity, adminIdentityCandidates, adminSetAdminTag, adminUnlinkIdentity,
  recognizedAdminForUser, adminTagForUser,
} from "./admin.js";
import { saveMyProfile, memberProfile } from "./profile.js";
import { publicChatList, adminThreadList } from "./chat.js";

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
  user_city TEXT DEFAULT '', approved_at TEXT);
CREATE TABLE admins (id TEXT PRIMARY KEY, email TEXT UNIQUE,
  password_hash TEXT, recovery_key_hash TEXT, role TEXT,
  status TEXT DEFAULT 'active', must_change_password INTEGER DEFAULT 0,
  created_at TEXT, created_by TEXT, last_login_at TEXT,
  permissions TEXT);
CREATE TABLE sessions (id TEXT PRIMARY KEY, user_id TEXT, role TEXT,
  token_hash TEXT, user_agent TEXT DEFAULT '', created_at TEXT,
  expires_at TEXT);
CREATE TABLE settings (key TEXT PRIMARY KEY, value TEXT, updated_at TEXT);
CREATE TABLE security_events (id TEXT PRIMARY KEY, type TEXT,
  user_id TEXT, ip TEXT, detail TEXT, created_at TEXT);
CREATE TABLE rate_limits (key TEXT, window_start INTEGER,
  count INTEGER, PRIMARY KEY (key, window_start));
`);
const env = { DB: { prepare: (sql) => new Stmt(sqlite, sql) },
  ADMIN_EMAIL: "owner@gmail.com" };
const now = new Date().toISOString();
const later = new Date(Date.now() + 86400000).toISOString();
async function session(userId, role) {
  const token = "tok-" + userId;
  sqlite.prepare(`INSERT INTO sessions (id,user_id,role,token_hash,
    created_at,expires_at) VALUES (?,?,?,?,?,?)`)
    .run("s-" + userId, userId, role, await sha256Hex(token), now, later);
  return token;
}
function req(token, body) {
  return new Request("https://x.test/", {
    method: "POST",
    headers: { authorization: "Bearer " + token,
      "content-type": "application/json" },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
}
const json = async (res) => res.json();

sqlite.prepare(`INSERT INTO admins (id,email,password_hash,role,created_at)
  VALUES ('owner1','owner@gmail.com','x','owner',?)`).run(now);
sqlite.prepare(`INSERT INTO admins (id,email,password_hash,role,created_at)
  VALUES ('admin1','team@gmail.com','x','admin',?)`).run(now);
sqlite.prepare(`INSERT INTO users (id,name,email,whatsapp,gender,status,
  email_verified_at,created_at,updated_at)
  VALUES ('u1','Team Member','team@gmail.com','+92300','male','pending',?,?,?)`)
  .run(now, now, now);
sqlite.prepare(`INSERT INTO users (id,name,email,whatsapp,gender,status,
  email_verified_at,created_at,updated_at)
  VALUES ('u2','Other Member','other@gmail.com','+92301','female','approved',?,?,?)`)
  .run(now, now, now);
const ownerTok = await session("owner1", "admin");
const teamAdminTok = await session("admin1", "admin");
const userTok = await session("u1", "user");
const otherTok = await session("u2", "user");

// Team admin cannot link (owner only).
await assert.rejects(
  () => adminLinkIdentity(req(teamAdminTok, {}), env, "admin1"),
  /Only the owner/);
// Owner links: tag on, pending member approved.
let data = await json(await adminLinkIdentity(req(ownerTok, {}), env, "admin1"));
assert.equal(data.admin.identity.linked, true);
assert.equal(data.admin.identity.showAdminTag, true);
assert.equal(sqlite.prepare("SELECT status FROM users WHERE id='u1'")
  .get().status, "approved");
assert.equal(await adminTagForUser(env, "u1"), true);
const u1 = sqlite.prepare("SELECT * FROM users WHERE id='u1'").get();
assert.ok(await recognizedAdminForUser(env, u1));

// Tag on: own profile change auto-approves, no pending bundle.
data = await json(await saveMyProfile(
  req(userTok, { name: "Team Member Renamed" }), env));
assert.match(data.message, /showing now/);
assert.equal(data.pendingRequest, null);
assert.equal(sqlite.prepare("SELECT name FROM users WHERE id='u1'")
  .get().name, "Team Member Renamed");

// Member profile + public chat show the tag.
data = await json(await memberProfile(req(otherTok), env, "u1"));
assert.equal(data.profile.adminTag, true);
sqlite.exec(`CREATE TABLE IF NOT EXISTS chat_messages (
  seq INTEGER PRIMARY KEY AUTOINCREMENT, id TEXT, user_id TEXT,
  body TEXT, created_at TEXT, deleted_at TEXT)`);
sqlite.prepare(`INSERT INTO chat_messages (id,user_id,body,created_at)
  VALUES ('m1','u1','hello',?)`).run(now);
data = await json(await publicChatList(req(otherTok), env,
  new URL("https://x.test/api/chat/public")));
assert.equal(data.messages[0].adminTag, true);

// Tag off: ordinary member, normal approval, no auto.
data = await json(await adminSetAdminTag(
  req(ownerTok, { showAdminTag: false }), env, "admin1"));
assert.equal(data.admin.identity.showAdminTag, false);
assert.equal(await adminTagForUser(env, "u1"), false);
assert.equal(await recognizedAdminForUser(env,
  sqlite.prepare("SELECT * FROM users WHERE id='u1'").get()), null);
data = await json(await saveMyProfile(
  req(userTok, { name: "Should Wait" }), env));
assert.ok(data.pendingRequest);
assert.equal(sqlite.prepare("SELECT name FROM users WHERE id='u1'")
  .get().name, "Team Member Renamed");

// Tag back on: next change auto-approves and clears the waiting bundle.
await adminSetAdminTag(req(ownerTok, { showAdminTag: true }), env, "admin1");
data = await json(await saveMyProfile(
  req(userTok, { qualification: "Teacher" }), env));
assert.equal(data.pendingRequest, null);
assert.equal(sqlite.prepare("SELECT name FROM users WHERE id='u1'")
  .get().name, "Should Wait");

// Thread labels: owner reply = Owner, team admin reply = Admin team.
sqlite.exec(`CREATE TABLE IF NOT EXISTS admin_thread_messages (
  seq INTEGER PRIMARY KEY AUTOINCREMENT, id TEXT, user_id TEXT,
  sender_type TEXT, sender_admin_id TEXT, sender_name TEXT, body TEXT,
  created_at TEXT, read_by_admin_at TEXT, read_by_user_at TEXT)`);
sqlite.prepare(`INSERT INTO admin_thread_messages
  (id,user_id,sender_type,sender_admin_id,sender_name,body,created_at)
  VALUES ('t1','u2','admin','owner1','Admin team','from owner',?)`).run(now);
sqlite.prepare(`INSERT INTO admin_thread_messages
  (id,user_id,sender_type,sender_admin_id,sender_name,body,created_at)
  VALUES ('t2','u2','admin','admin1','Admin team','from team',?)`).run(now);
data = await json(await adminThreadList(req(otherTok), env,
  new URL("https://x.test/api/chat/admin-thread")));
assert.deepEqual(data.messages.map((m) => m.senderLabel),
  ["Owner", "Admin team"]);

// Unlink revokes everything.
await adminUnlinkIdentity(req(ownerTok, {}), env, "admin1");
assert.equal(await adminTagForUser(env, "u1"), false);

// Audit events written.
const types = sqlite.prepare(
  "SELECT type FROM security_events").all().map((r) => r.type);
for (const t of ["admin_identity_linked", "admin_tag_hidden",
  "admin_tag_shown", "admin_identity_unlinked",
  "admin_identity_profile_auto_approved"]) {
  assert.ok(types.includes(t), "missing audit " + t);
}

// Manual owner link: different member email, search + confirmation.
let cand = await json(await adminIdentityCandidates(
  req(ownerTok), env, "admin1",
  new URL("https://x.test/?q=other%40gmail.com")));
assert.equal(cand.candidates[0].id, "u2");
assert.equal(cand.candidates[0].sameEmail, false);
await assert.rejects(
  () => adminIdentityCandidates(req(teamAdminTok), env, "admin1",
    new URL("https://x.test/?q=other")),
  /Only the owner/);
await assert.rejects(
  () => adminLinkIdentity(req(ownerTok, { userId: "u2" }), env, "admin1"),
  /Confirm this member first: Other Member, other@gmail.com, approved/);
data = await json(await adminLinkIdentity(
  req(ownerTok, { userId: "u2", confirm: true }), env, "admin1"));
assert.equal(data.admin.identity.linked, true);
assert.equal(data.admin.identity.linkedMemberEmail, "other@gmail.com");
assert.equal(await adminTagForUser(env, "u2"), true);
assert.ok(await recognizedAdminForUser(env,
  sqlite.prepare("SELECT * FROM users WHERE id='u2'").get()));
data = await json(await memberProfile(req(userTok), env, "u2"));
assert.equal(data.profile.adminTag, true);
sqlite.prepare(`INSERT INTO chat_messages (id,user_id,body,created_at)
  VALUES ('m2','u2','manual hello',?)`).run(now);
data = await json(await publicChatList(req(userTok), env,
  new URL("https://x.test/api/chat/public")));
assert.equal(data.messages.find((m) => m.id === "m2").adminTag, true);
await adminUnlinkIdentity(req(ownerTok, {}), env, "admin1");
assert.equal(await adminTagForUser(env, "u2"), false);
const manualAudit = sqlite.prepare(
  "SELECT detail FROM security_events WHERE type='admin_identity_linked'")
  .all().map((r) => r.detail).join("\n");
assert.match(manualAudit, /manual owner selection/);

console.log("adminidentity.test.mjs: all checks passed");
