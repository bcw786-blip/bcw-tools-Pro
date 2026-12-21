// Account safety held bundle (2026-12-21): separate dangerous
// rights (unblock/delete/Gmail change) default off and only
// Owner-granted; Gmail code only after Admin approval, 24h,
// resend kills old code; logged-out recovery joins password
// help to a Gmail change; blocked exact search + history;
// complete self/Admin account deletion removes personal data.
// Mock D1 via node:sqlite; no network, no secrets.
// Run: node src/accounts.test.mjs   (from backend/)
import { DatabaseSync } from "node:sqlite";
import assert from "node:assert";
import { sha256Hex, hashPassword, hashCode } from "./util.js";
import {
  effectivePermissions, sanitizePermissions, adminUsers,
  adminUserDetail, adminBlock, adminUnblock, adminActivityLog,
} from "./admin.js";
import {
  requestEmailChange, myEmailChange, verifyEmailChange,
  resendEmailChangeCode, adminEmailChangeList,
  adminEmailChangeApprove, deleteMyAccount, adminDeleteUser,
  emailChangeStateForUser,
} from "./accounts.js";
import {
  requestPasswordHelp, adminPasswordHelpApprove,
  setPasswordAfterTemp,
} from "./passwordhelp.js";
import { login } from "./auth.js";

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
  last_city TEXT DEFAULT '', last_region TEXT DEFAULT '',
  location_timezone TEXT DEFAULT '', location_updated_at TEXT,
  user_city TEXT DEFAULT '', qualification TEXT DEFAULT '',
  about_me TEXT DEFAULT '', hobbies TEXT DEFAULT '',
  profile_fields TEXT, date_of_birth TEXT, profile_visibility TEXT,
  gps_city TEXT DEFAULT '', gps_lat REAL, gps_lng REAL,
  last_seen_at TEXT, presence_visibility TEXT DEFAULT 'everyone',
  status_before_block TEXT, blocked_at TEXT, approved_at TEXT,
  last_login_at TEXT);
CREATE TABLE admins (id TEXT PRIMARY KEY, email TEXT UNIQUE,
  password_hash TEXT, recovery_key_hash TEXT, role TEXT,
  status TEXT DEFAULT 'active', must_change_password INTEGER DEFAULT 0,
  created_at TEXT, created_by TEXT, last_login_at TEXT,
  permissions TEXT, name TEXT DEFAULT '', linked_user_id TEXT,
  identity_confirmed_at TEXT, identity_confirmed_by TEXT,
  show_admin_tag INTEGER DEFAULT 0, last_seen_at TEXT,
  presence_visibility TEXT DEFAULT 'everyone');
CREATE TABLE sessions (id TEXT PRIMARY KEY, user_id TEXT, role TEXT,
  token_hash TEXT, user_agent TEXT DEFAULT '', created_at TEXT,
  expires_at TEXT);
CREATE TABLE settings (key TEXT PRIMARY KEY, value TEXT, updated_at TEXT);
CREATE TABLE security_events (id TEXT PRIMARY KEY, type TEXT,
  user_id TEXT, ip TEXT, detail TEXT, created_at TEXT);
CREATE TABLE rate_limits (key TEXT, window_start INTEGER,
  count INTEGER, PRIMARY KEY (key, window_start));
CREATE TABLE chat_messages (id TEXT PRIMARY KEY, user_id TEXT,
  body TEXT, reply_to_id TEXT, reply_to_name TEXT DEFAULT '',
  reply_to_body TEXT DEFAULT '', audio_key TEXT);
CREATE TABLE admin_thread_messages (id TEXT PRIMARY KEY,
  user_id TEXT, body TEXT, report_author_id TEXT, audio_key TEXT);
CREATE TABLE notes (id TEXT PRIMARY KEY, user_id TEXT, body TEXT);
CREATE TABLE push_tokens (id TEXT PRIMARY KEY, owner_type TEXT,
  owner_id TEXT, app TEXT, token TEXT);
CREATE TABLE push_preferences (owner_type TEXT, owner_id TEXT,
  app TEXT, PRIMARY KEY (owner_type, owner_id, app));
CREATE TABLE visits (id TEXT PRIMARY KEY, user_id TEXT, visited_at TEXT);
CREATE TABLE tool_events (id TEXT PRIMARY KEY, user_id TEXT, tool TEXT);
`);
const env = { DB: { prepare: (sql) => new Stmt(sqlite, sql) },
  ADMIN_EMAIL: "owner@gmail.com", DEV_RETURN_CODES: "true" };
const now = new Date().toISOString();
const later = new Date(Date.now() + 86400000).toISOString();
const memberHash = await hashPassword("MemberPass123");
const allAccountRights = JSON.stringify({
  viewUsers: true, approveUsers: true, blockUsers: true,
  unblockUsers: true, deleteUsers: true, emailChange: true,
  passwordHelp: true, manageAdmins: true,
  // deliberately NOT viewPhone / viewEmail
});
const noAccountRights = JSON.stringify({
  viewUsers: true, approveUsers: true, blockUsers: true,
  manageAdmins: true, passwordHelp: true,
});
sqlite.prepare(`INSERT INTO users (id,name,email,whatsapp,
  password_hash,status,email_verified_at,created_at,updated_at,
  search_text) VALUES
  ('u-owner','Owner Member','ownermember@gmail.com','+923001111111',
   ?,'approved',?,?,?,'owner member'),
  ('u-member','Ordinary Member','member@gmail.com','+923002222222',
   ?,'approved',?,?,?,'ordinary member
member@gmail.com
+923002222222
approved'),
  ('u-lost','Lost Gmail Member','lostold@gmail.com','+923003333333',
   ?,'approved',?,?,?,'lost gmail member'),
  ('u-delete','Delete Me','deleteme@gmail.com','+923004444444',
   ?,'approved',?,?,?,'delete me')`)
  .run(memberHash, now, now, now, memberHash, now, now, now,
    memberHash, now, now, now, memberHash, now, now, now);
sqlite.prepare(`INSERT INTO admins (id,email,password_hash,role,
  status,created_at,permissions,linked_user_id) VALUES
  ('a-owner','owner@gmail.com','x','owner','active',?,NULL,'u-owner'),
  ('a-helper','helper@gmail.com','x','admin','active',?,?,NULL),
  ('a-plain','plain@gmail.com','x','admin','active',?,?,NULL)`)
  .run(now, now, allAccountRights, now, noAccountRights);
async function session(id, role) {
  const token = "tok-" + id;
  sqlite.prepare(`INSERT INTO sessions (id,user_id,role,token_hash,
    created_at,expires_at) VALUES (?,?,?,?,?,?)`)
    .run("s-" + id, id, role, await sha256Hex(token), now, later);
  return token;
}
const ownerTok = await session("a-owner", "admin");
const helperTok = await session("a-helper", "admin");
const plainTok = await session("a-plain", "admin");
const memberTok = await session("u-member", "user");
const deleteTok = await session("u-delete", "user");
function req(token, body) {
  return new Request("https://x.test/", {
    method: "POST",
    headers: { ...(token
      ? { authorization: "Bearer " + token } : {}),
      "content-type": "application/json" },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
}
async function status(promise) {
  try { const res = await promise; return res.status; }
  catch (e) { if (!e.status) console.error(e); return e.status || 500; }
}
const one = (sql, ...p) => sqlite.prepare(sql).get(...p);

// 1. Rights: default off, owner all, non-owner cannot grant.
for (const k of ["unblockUsers", "deleteUsers", "emailChange"]) {
  assert.equal(effectivePermissions(
    { role: "admin", permissions: null })[k], false, k);
  assert.equal(effectivePermissions({ role: "owner" })[k], true, k);
  const actor = { role: "admin", permissions: allAccountRights };
  assert.equal(sanitizePermissions(
    { [k]: true }, actor, null)[k], false, `grant ${k}`);
}

// 2. Blocked exact search + history + separate unblock right.
assert.equal(await status(adminBlock(req(plainTok), env, "u-member")), 200);
assert.equal(one("SELECT status FROM users WHERE id='u-member'").status,
  "blocked");
assert.ok(one("SELECT blocked_at FROM users WHERE id='u-member'")
  .blocked_at, "blocked_at stored");
// plain has blockUsers but NOT unblockUsers: cannot reopen.
assert.equal(await status(adminUnblock(req(plainTok), env, "u-member")), 403);
const blockedList = await (await adminUsers(req(ownerTok), env,
  new URL("https://x.test/?category=blocked&search=Ordinary%20Member")))
  .json();
assert.equal(blockedList.total, 1, "exact search in blocked list");
const noMatch = await (await adminUsers(req(ownerTok), env,
  new URL("https://x.test/?category=blocked&search=Member%20Ordinary")))
  .json();
assert.equal(noMatch.total, 0, "exact search is not fuzzy");
const detail = await (await adminUserDetail(
  req(ownerTok), env, "u-member")).json();
assert.ok(detail.user.blockedAt, "detail shows blocked date");
assert.equal(detail.user.blockHistory[0].action, "blocked");
assert.equal(await status(adminUnblock(req(helperTok), env, "u-member")), 200);
const detail2 = await (await adminUserDetail(
  req(ownerTok), env, "u-member")).json();
assert.equal(detail2.user.blockHistory[0].action, "unblocked");
assert.equal(detail2.user.blockHistory.length, 2);

// 3. Gmail change: no code before approval; rights enforced.
const reqRes = await requestEmailChange(req(memberTok,
  { newEmail: "membernew@gmail.com", reason: "old lost" }), env, null);
assert.equal(reqRes.status, 200);
let row = one("SELECT * FROM email_change_requests WHERE user_id='u-member'");
assert.equal(row.status, "pending");
assert.equal(row.code_hash, null, "no code before approval");
assert.equal((await emailChangeStateForUser(env, "u-member")).status,
  "pending");
assert.equal(await status(verifyEmailChange(req(memberTok,
  { code: "123456" }), env)), 409, "cannot verify before approval");
assert.equal(await status(adminEmailChangeList(req(plainTok), env)), 403);
const list = await (await adminEmailChangeList(req(helperTok), env)).json();
const listed = list.requests.find((r) => r.id === row.id);
assert.equal(listed.newEmail, "membernew@gmail.com");
assert.ok(!String(listed.email).includes("member@gmail.com"),
  "current email masked without viewEmail");
assert.ok(!String(listed.whatsapp).includes("2222222"),
  "whatsapp masked without viewPhone");
// Taken Gmail refused at request time.
assert.equal(await status(requestEmailChange(req(deleteTok,
  { newEmail: "membernew@gmail.com" }), env, null)), 409);

assert.equal(await status(adminEmailChangeApprove(
  req(helperTok), env, row.id, null)), 200);
row = one("SELECT * FROM email_change_requests WHERE id=?", row.id);
assert.equal(row.status, "approved");
assert.ok(row.code_hash, "code issued after approval");
const codeHours = (Date.parse(row.code_expires_at)
  - Date.parse(row.code_sent_at)) / 3600000;
assert.ok(Math.abs(codeHours - 24) < 0.01, "code valid 24 hours");
assert.equal((await emailChangeStateForUser(env, "u-member")).status,
  "approved", "reopen state carries approved code screen");
// Wrong code counts attempts.
assert.equal(await status(verifyEmailChange(req(memberTok,
  { code: "000000" }), env)), 400);
// Expired code refused; resend (after cooldown) kills old code.
sqlite.prepare(`UPDATE email_change_requests
  SET code_expires_at=?, code_sent_at=? WHERE id=?`)
  .run(new Date(Date.now() - 60000).toISOString(),
    new Date(Date.now() - 120000).toISOString(), row.id);
assert.equal(await status(verifyEmailChange(req(memberTok,
  { code: "123456" }), env)), 400, "expired code refused");
const resend = await (await resendEmailChangeCode(
  req(memberTok, {}), env)).json();
assert.ok(resend.devCode, "dev code returned in test env");
assert.equal(await status(verifyEmailChange(req(memberTok,
  { code: resend.devCode === "000000" ? "111111" : "000000" }),
  env)), 400);
const verified = await verifyEmailChange(req(memberTok,
  { code: resend.devCode }), env);
assert.equal(verified.status, 200);
assert.equal(one("SELECT email FROM users WHERE id='u-member'").email,
  "membernew@gmail.com");
assert.equal(await emailChangeStateForUser(env, "u-member"), null);

// 4. Recovery: logged out + old Gmail lost + password forgotten.
const helpRes = await requestPasswordHelp(req(null, {
  identifier: "03003333333", newEmail: "lostnew@gmail.com",
}), env, null);
assert.equal(helpRes.status, 200);
const help = one(
  "SELECT * FROM password_help_requests WHERE user_id='u-lost'");
assert.equal(help.new_email, "lostnew@gmail.com");
// plain has passwordHelp but not emailChange: temp password
// is given, Gmail change waits in its own queue.
const approvedHelp = await (await adminPasswordHelpApprove(
  req(plainTok), env, help.id, null)).json();
assert.ok(approvedHelp.temporaryPassword);
assert.equal(approvedHelp.emailChange.created, true);
let lostRow = one(
  "SELECT * FROM email_change_requests WHERE user_id='u-lost'");
assert.equal(lostRow.status, "pending");
assert.equal(lostRow.source, "recovery");
assert.equal(lostRow.code_hash, null, "recovery code not sent early");
// Temp login does not open account; new password first.
const loginRes = await (await login(req(null, {
  identifier: "+923003333333",
  password: approvedHelp.temporaryPassword,
}), env)).json();
assert.equal(loginRes.mustSetNewPassword, true);
const setRes = await (await setPasswordAfterTemp(req(null, {
  tempToken: loginRes.tempToken, newPassword: "NewPass12345",
}), env)).json();
assert.ok(setRes.token);
assert.equal(setRes.emailChange.status, "pending");
// Gmail-change right holder approves; code completes change.
assert.equal(await status(adminEmailChangeApprove(
  req(helperTok), env, lostRow.id, null)), 200);
sqlite.prepare(`UPDATE email_change_requests
  SET code_sent_at=? WHERE id=?`)
  .run(new Date(Date.now() - 120000).toISOString(), lostRow.id);
const lostResend = await (await resendEmailChangeCode(
  req(setRes.token, {}), env)).json();
assert.equal(await status(verifyEmailChange(req(setRes.token,
  { code: lostResend.devCode }), env)), 200);
assert.equal(one("SELECT email FROM users WHERE id='u-lost'").email,
  "lostnew@gmail.com");

// 5. Admin-linked protection for Gmail change + delete.
sqlite.prepare(`INSERT INTO email_change_requests
  (id,user_id,old_email,new_email,status,created_at)
  VALUES ('ec-owner','u-owner','ownermember@gmail.com',
          'ownernew@gmail.com','pending',?)`).run(now);
assert.equal(await status(adminEmailChangeApprove(
  req(helperTok), env, "ec-owner", null)), 403);
assert.equal(await status(adminDeleteUser(req(helperTok,
  { confirm: "DELETE" }), env, "u-owner")), 403);
assert.equal(await status(adminDeleteUser(req(ownerTok,
  { confirm: "DELETE" }), env, "u-owner")), 403,
  "owner member not deletable from Admin");
assert.equal(await status(adminDeleteUser(req(plainTok,
  { confirm: "DELETE" }), env, "u-delete")), 403,
  "deleteUsers right required");

// 6. Self-delete: wrong password keeps account; right
// password + DELETE removes account and personal data.
sqlite.exec(`
INSERT INTO chat_messages VALUES
  ('m1','u-delete','my secret message',NULL,'','',NULL),
  ('m2','u-member','reply','m1','Delete Me','my secret message',NULL);
INSERT INTO admin_thread_messages VALUES
  ('t1','u-delete','private',NULL,NULL),
  ('t2','u-member','report snapshot','u-delete',NULL);
INSERT INTO notes VALUES ('n1','u-delete','note');
INSERT INTO push_tokens VALUES
  ('p1','user','u-delete','public','token-x');
INSERT INTO visits VALUES ('v1','u-delete','2026-12-21T00:00:00.000Z');
INSERT INTO tool_events VALUES ('e1','u-delete','calculator');
INSERT INTO settings VALUES ('update_testers','["u-delete"]','${now}');
`);
assert.equal(await status(deleteMyAccount(req(deleteTok,
  { password: "WrongPass123", confirm: "DELETE" }), env)), 401);
assert.ok(one("SELECT id FROM users WHERE id='u-delete'"));
assert.equal(await status(deleteMyAccount(req(deleteTok,
  { password: "MemberPass123", confirm: "delete" }), env)), 200);
assert.equal(one("SELECT id FROM users WHERE id='u-delete'"), undefined);
assert.equal(one("SELECT id FROM sessions WHERE user_id='u-delete'"),
  undefined);
assert.equal(one("SELECT id FROM chat_messages WHERE id='m1'"), undefined);
const reply = one("SELECT * FROM chat_messages WHERE id='m2'");
assert.equal(reply.reply_to_name, "Deleted member");
assert.equal(reply.reply_to_body, "");
assert.equal(one("SELECT id FROM admin_thread_messages WHERE id='t1'"),
  undefined);
assert.equal(one("SELECT id FROM admin_thread_messages WHERE id='t2'"),
  undefined, "report snapshot about deleted member removed");
assert.equal(one("SELECT id FROM notes WHERE user_id='u-delete'"), undefined);
assert.equal(one("SELECT id FROM push_tokens WHERE owner_id='u-delete'"),
  undefined);
assert.equal(one("SELECT value FROM settings WHERE key='update_testers'")
  .value, "[]");
const deleteLog = one(`SELECT * FROM security_events
  WHERE type='account_deleted_by_member'`);
assert.ok(deleteLog, "deletion in owner log");
assert.ok(!deleteLog.detail.includes("deleteme@gmail.com"));
assert.ok(!deleteLog.detail.includes("4444444"));
assert.equal(deleteLog.user_id, null);

// 7. Admin delete ordinary member + owner log visibility.
assert.equal(await status(adminDeleteUser(req(helperTok,
  { confirm: "DELETE" }), env, "u-lost")), 200);
assert.equal(one("SELECT id FROM users WHERE id='u-lost'"), undefined);
const log = await (await adminActivityLog(req(ownerTok), env,
  new URL("https://x.test/?page=1"))).json();
const types = new Set(log.entries.map((e) => e.rawType));
for (const t of ["account_deleted_by_member",
    "account_deleted_by_admin", "email_change_requested",
    "email_change_approved", "email_change_completed",
    "user_block", "user_unblock"]) {
  assert.ok(types.has(t), `owner log shows ${t}`);
}

console.log("accounts.test.mjs: all checks passed");
