// Admin security audit held fixes (2026-12-21): team management,
// OTA publishing and email settings are Owner-only on the server
// (a delegated right could add a sock-puppet admin, reset another
// admin's password and inherit their rights, or publish a bundle
// the apps run); tester list is Owner-only; password-help contacts
// stay masked without viewEmail/viewPhone and admin-linked accounts
// are Owner-decided; a team admin cannot block an admin-linked
// member; email-verification/VPN switches are Owner-only; the
// Owner activity log shows previously hidden sensitive events.
// Mock D1 via node:sqlite; no network, no secrets.
// Run: node src/adminsecurity.test.mjs   (from backend/)
import { DatabaseSync } from "node:sqlite";
import assert from "node:assert";
import { sha256Hex } from "./util.js";
import {
  adminListAdmins, adminAddAdmin, adminResetAdminPassword,
  adminSetAdminStatus, adminRemoveAdmin, adminSetAdminPermissions,
  adminSetAppVersion, adminGetEmailSettings, adminSaveEmailSettings,
  adminTestEmail, adminListTesters, adminSetSettings,
  adminBlock, adminUnblock, adminActivityLog,
} from "./admin.js";
import {
  adminPasswordHelpList, adminPasswordHelpApprove,
} from "./passwordhelp.js";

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
  user_city TEXT DEFAULT '', status_before_block TEXT, blocked_at TEXT, approved_at TEXT);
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
const allRights = JSON.stringify({
  viewUsers: true, approveUsers: true, blockUsers: true,
  manageSettings: true, emailSettings: true, otaPublish: true,
  manageAdmins: true, passwordHelp: true, cricketApprove: true,
  // deliberately NOT viewPhone / viewEmail
});
sqlite.prepare(`INSERT INTO users (id,name,email,whatsapp,status,
  email_verified_at,created_at,updated_at) VALUES
  ('u-owner','Owner Member','ownermember@gmail.com','+923001111111',
   'approved',?, ?, ?),
  ('u-member','Ordinary Member','member@gmail.com','+923002222222',
   'approved',?, ?, ?)`).run(now, now, now, now, now, now);
sqlite.prepare(`INSERT INTO admins (id,email,password_hash,role,status,
  created_at,permissions) VALUES
  ('a-owner','owner@gmail.com','x','owner','active',?,NULL),
  ('a-rogue','rogue@gmail.com','x','admin','active',?,?)`)
  .run(now, now, allRights);
async function session(id) {
  const token = "tok-" + id;
  sqlite.prepare(`INSERT INTO sessions (id,user_id,role,token_hash,
    created_at,expires_at) VALUES (?,?,?,?,?,?)`)
    .run("s-" + id, id, "admin", await sha256Hex(token), now, later);
  return token;
}
const ownerTok = await session("a-owner");
const rogueTok = await session("a-rogue");
function req(token, body) {
  return new Request("https://x.test/", {
    method: "POST",
    headers: { authorization: "Bearer " + token,
      "content-type": "application/json" },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
}
async function status(promise) {
  try { const res = await promise; return res.status; }
  catch (e) { if (!e.status) console.error(e); return e.status || 500; }
}
// Link owner admin to owner member account.
sqlite.exec("ALTER TABLE admins ADD COLUMN linked_user_id TEXT");
sqlite.exec("ALTER TABLE admins ADD COLUMN admin_tag INTEGER DEFAULT 1");
sqlite.exec("ALTER TABLE admins ADD COLUMN name TEXT DEFAULT ''");
sqlite.prepare("UPDATE admins SET linked_user_id='u-owner' WHERE id='a-owner'").run();

// 1. Team management: rogue with manageAdmins is refused everywhere.
assert.equal(await status(adminListAdmins(req(rogueTok), env)), 403);
assert.equal(await status(adminAddAdmin(req(rogueTok,
  { email: "sock@gmail.com", name: "Sock",
    temporaryPassword: "TempPass123" }), env)), 403);
assert.equal(await status(adminResetAdminPassword(req(rogueTok,
  { temporaryPassword: "TempPass123" }), env, "a-owner")), 403);
assert.equal(await status(adminSetAdminStatus(req(rogueTok),
  env, "a-owner", "disabled")), 403);
assert.equal(await status(adminRemoveAdmin(req(rogueTok),
  env, "a-owner")), 403);
assert.equal(await status(adminSetAdminPermissions(req(rogueTok,
  { permissions: { viewEmail: true } }), env, "a-rogue")), 403);
// Owner can add an admin (also covers the adminName fix).
assert.equal(await status(adminAddAdmin(req(ownerTok,
  { email: "newadmin@gmail.com", name: "New Admin",
    temporaryPassword: "TempPass123" }), env)), 201);

// 2. OTA publishing and email settings: Owner only.
assert.equal(await status(adminSetAppVersion(req(rogueTok,
  { version: "9.9.9", bundleUrl: "https://evil.test/x.zip" }), env)), 403);
assert.equal(await status(adminSetAppVersion(req(ownerTok,
  { version: "2.9.3" }), env)), 200);
assert.equal(await status(adminGetEmailSettings(req(rogueTok), env)), 403);
assert.equal(await status(adminSaveEmailSettings(req(rogueTok,
  { brevoApiKey: "x" }), env)), 403);
assert.equal(await status(adminTestEmail(req(rogueTok,
  { to: "someone@gmail.com" }), env)), 403);
assert.equal(await status(adminTestEmail(req(ownerTok,
  { to: "someone@gmail.com" }), env)), 403);

// 3. Tester list (member emails): Owner only.
assert.equal(await status(adminListTesters(req(rogueTok), env,
  new URL("https://x.test/?q=member"))), 403);
assert.equal(await status(adminListTesters(req(ownerTok), env,
  new URL("https://x.test/?q=member"))), 200);

// 4. Settings: verification/VPN Owner-only, announcement allowed.
assert.equal(await status(adminSetSettings(req(rogueTok,
  { emailVerificationEnabled: false }), env)), 403);
assert.equal(await status(adminSetSettings(req(rogueTok,
  { allowVpn: true }), env)), 403);
assert.equal(await status(adminSetSettings(req(rogueTok,
  { announcement: "hello" }), env)), 200);

// 5. Blocking: admin-linked member protected, ordinary allowed.
assert.equal(await status(adminBlock(req(rogueTok), env, "u-owner")), 403);
assert.equal(await status(adminBlock(req(rogueTok), env, "u-member")), 200);
assert.equal(await status(adminUnblock(req(ownerTok), env, "u-member")), 200);

// 6. Password help: contacts masked, admin account Owner-decided.
sqlite.exec(`CREATE TABLE password_help_requests (
  id TEXT PRIMARY KEY, user_id TEXT, identifier TEXT,
  status TEXT DEFAULT 'pending', temp_hash TEXT,
  temp_expires_at TEXT, temp_used_at TEXT, decided_by TEXT,
  decided_at TEXT, created_at TEXT)`);
sqlite.prepare(`INSERT INTO password_help_requests
  (id,user_id,identifier,status,created_at) VALUES
  ('ph-owner','u-owner','ownermember@gmail.com','pending',?),
  ('ph-member','u-member','member@gmail.com','pending',?)`)
  .run(now, now);
const listRes = await adminPasswordHelpList(req(rogueTok), env);
const list = await listRes.json();
const memberReq = list.requests.find((r) => r.id === "ph-member");
assert.ok(!String(memberReq.email).includes("member@gmail.com"),
  "email must be masked without viewEmail");
assert.ok(!String(memberReq.whatsapp).includes("2222222"),
  "whatsapp must be masked without viewPhone");
assert.ok(!String(memberReq.identifier).includes("member@gmail.com"),
  "identifier must be masked without viewEmail");
assert.equal(await status(adminPasswordHelpApprove(req(rogueTok),
  env, "ph-owner")), 403);
assert.equal(await status(adminPasswordHelpApprove(req(rogueTok),
  env, "ph-member")), 200);

// 7. Owner log shows previously hidden sensitive events.
for (const type of ["admin_disabled", "update_stage_all",
    "update_tester_added", "ota_version_published"]) {
  sqlite.prepare(`INSERT INTO security_events
    (id,type,detail,created_at) VALUES (?,?,?,?)`)
    .run("ev-" + type, type, "test by rogue@gmail.com", now);
}
const logRes = await adminActivityLog(req(ownerTok), env,
  new URL("https://x.test/?page=1"));
const log = await logRes.json();
const seen = new Set(log.entries.map((e) => e.rawType));
for (const type of ["admin_disabled", "update_stage_all",
    "update_tester_added", "ota_version_published"]) {
  assert.ok(seen.has(type), `activity log must show ${type}`);
}
assert.equal(await status(adminActivityLog(req(rogueTok), env,
  new URL("https://x.test/?page=1"))), 403);

console.log("adminsecurity.test.mjs: all checks passed");
