// Manual account approval (owner order 2026-12-25): Feature
// control key manual-account-approval, default On. On: a Gmail-
// verified account waits, and only the Owner / an admin with
// the approveUsers right (default Off) sees the waiting
// count/list/detail/survey/visits, approves, or receives the
// waiting push alert. Off: a newly Gmail-verified account is
// approved at once; accounts already waiting stay waiting
// (no bulk), and blocked / duplicate / device / rejected
// profile & Gmail-change state is never bypassed. Only the
// Owner can change the control.
// Mock D1 via node:sqlite; no network, no secrets.
// Run: node src/manualapproval.test.mjs   (from backend/)
import { DatabaseSync } from "node:sqlite";
import assert from "node:assert";
import { sha256Hex, hashPassword, hashCode } from "./util.js";
import {
  DEFAULT_PERMISSIONS, effectivePermissions,
  effectiveExtraControlRights, sanitizeExtraControlRights,
  adminStats, adminUsers, adminUserDetail, adminMemberCategories,
  adminVisits, adminApprove, adminMarkEmailVerified,
  adminSetSettings, adminLinkIdentity,
} from "./admin.js";
import {
  FEATURE_KEYS, FEATURE_DEFAULTS, FEATURE_TESTER_DEFAULTS,
  getFeatureStates, manualAccountApprovalOn,
} from "./db.js";
import { register, verify } from "./auth.js";
import { adminTokenRows, adminHasPushPermission, ensurePushTables }
  from "./push.js";
import { ensureEmailChangeTable } from "./accounts.js";
import { ensureProfileChangeTable } from "./profile.js";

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
  presence_state TEXT, status_before_block TEXT, blocked_at TEXT,
  suspended_until TEXT, approved_at TEXT, last_login_at TEXT,
  device_info TEXT DEFAULT '{}');
CREATE TABLE admins (id TEXT PRIMARY KEY, name TEXT DEFAULT '',
  email TEXT UNIQUE, password_hash TEXT, recovery_key_hash TEXT,
  role TEXT, status TEXT DEFAULT 'active',
  must_change_password INTEGER DEFAULT 0, created_at TEXT,
  created_by TEXT, last_login_at TEXT, permissions TEXT,
  linked_user_id TEXT, identity_confirmed_at TEXT,
  identity_confirmed_by TEXT, show_admin_tag INTEGER DEFAULT 0,
  last_seen_at TEXT, presence_visibility TEXT DEFAULT 'everyone',
  presence_state TEXT);
CREATE TABLE sessions (id TEXT PRIMARY KEY, user_id TEXT, role TEXT,
  token_hash TEXT, user_agent TEXT DEFAULT '', created_at TEXT,
  expires_at TEXT);
CREATE TABLE settings (key TEXT PRIMARY KEY, value TEXT, updated_at TEXT);
CREATE TABLE security_events (id TEXT PRIMARY KEY, type TEXT,
  user_id TEXT, ip TEXT, detail TEXT, created_at TEXT);
CREATE TABLE rate_limits (key TEXT, window_start INTEGER,
  count INTEGER, PRIMARY KEY (key, window_start));
CREATE TABLE email_verifications (id TEXT PRIMARY KEY, user_id TEXT,
  code_hash TEXT, attempts INTEGER DEFAULT 0, created_at TEXT,
  sent_at TEXT, expires_at TEXT, consumed_at TEXT);
CREATE TABLE visits (id TEXT PRIMARY KEY, user_id TEXT, device_id TEXT,
  device_name TEXT DEFAULT '', device_company TEXT DEFAULT '',
  os TEXT DEFAULT '', os_version TEXT DEFAULT '',
  app_version TEXT DEFAULT '', language TEXT DEFAULT '',
  path TEXT DEFAULT '', country TEXT DEFAULT '', city TEXT DEFAULT '',
  region TEXT DEFAULT '', visit_date_pk TEXT, visited_at TEXT);
CREATE TABLE tool_events (id TEXT PRIMARY KEY, user_id TEXT, tool TEXT);
`);
const env = { DB: { prepare: (sql) => new Stmt(sqlite, sql) },
  ADMIN_EMAIL: "owner@gmail.com", DEV_RETURN_CODES: "true" };
const now = new Date().toISOString();
const later = new Date(Date.now() + 86400000).toISOString();
const hash = await hashPassword("MemberPass123");
let waSeq = 3000000000;
async function addUser(id, status, opts = {}) {
  waSeq += 1;
  sqlite.prepare(`INSERT INTO users (id,name,email,whatsapp,gender,
    password_hash,status,email_verified_at,approval_requests_blocked,
    created_at,updated_at,device_id,search_text)
    VALUES (?,?,?,?, 'male', ?,?,?,?,?,?,?,?)`)
    .run(id, opts.name || id, opts.email || `${id}@gmail.com`,
      opts.whatsapp || `+92${waSeq}`, hash, status,
      opts.verified === false ? null
        : (status === "unverified" ? null : now),
      opts.approvalBlocked ? 1 : 0, now, now,
      opts.deviceId || null,
      `${(opts.name || id).toLowerCase()}\n${status}`);
  if (opts.code) {
    sqlite.prepare(`INSERT INTO email_verifications
      (id,user_id,code_hash,attempts,created_at,sent_at,expires_at)
      VALUES (?,?,?,0,?,?,?)`)
      .run("code-" + id, id,
        await hashCode(env, `email_verifications:${id}`, opts.code),
        now, now, later);
  }
}
const userRow = (id) => sqlite.prepare(
  "SELECT * FROM users WHERE id = ?").get(id);

const adminDefs = {
  owner: ["a-owner", "owner", null],
  // viewUsers/viewVisits/memberSurvey but NO approveUsers.
  plain: ["a-plain", "admin", JSON.stringify({
    viewUsers: true, viewVisits: true, memberSurvey: true,
    markEmailVerified: true })],
  holder: ["a-holder", "admin", JSON.stringify({
    viewUsers: true, viewVisits: true, memberSurvey: true,
    approveUsers: true })],
  // Delegated Feature control holder: must never move
  // manual account approval (Owner-only).
  legacyExtra: ["a-legacy", "admin", JSON.stringify({
    manageSettings: true, manageFeatureControl: true })],
  disabledHolder: ["a-disabled", "admin", JSON.stringify({
    approveUsers: true })],
};
for (const [id, role, perms] of Object.values(adminDefs)) {
  sqlite.prepare(`INSERT INTO admins
    (id,email,password_hash,role,status,created_at,permissions)
    VALUES (?,?, 'x', ?, ?, ?, ?)`)
    .run(id, id + "@gmail.com", role,
      id === "a-disabled" ? "disabled" : "active", now, perms);
}
async function session(id, role = "admin") {
  const token = "tok-" + id;
  sqlite.prepare(`INSERT INTO sessions (id,user_id,role,token_hash,
    created_at,expires_at) VALUES (?,?,?,?,?,?)`)
    .run("s-" + id, id, role, await sha256Hex(token), now, later);
  return token;
}
const tok = {};
for (const [name, [id]] of Object.entries(adminDefs)) {
  tok[name] = await session(id);
}
function req(token, body) {
  return new Request("https://x.test/", {
    method: "POST",
    headers: { ...(token ? { authorization: "Bearer " + token } : {}),
      "content-type": "application/json" },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
}
const getReq = (token) => new Request("https://x.test/", {
  headers: { authorization: "Bearer " + token } });
async function status(promise) {
  try { return (await promise).status; }
  catch (err) { return err.status || 500; }
}
const json = async (promise) => (await promise).json();

// ---- Defaults: control On, approveUsers right Off ----
assert.ok(FEATURE_KEYS.includes("manual-account-approval"));
assert.equal(FEATURE_DEFAULTS["manual-account-approval"], "on");
assert.equal(
  FEATURE_TESTER_DEFAULTS["manual-account-approval"], false);
assert.equal((await getFeatureStates(env))[
  "manual-account-approval"], "on");
assert.equal(await manualAccountApprovalOn(env), true);
assert.equal(DEFAULT_PERMISSIONS.approveUsers, false);
assert.equal(effectivePermissions(
  { role: "admin", permissions: null }).approveUsers, false);
assert.equal(effectivePermissions(
  { role: "owner", permissions: null }).approveUsers, true);
// (Owner-only change is asserted via adminSetSettings below.)

// ---- On (default): Gmail-verified account waits ----
await addUser("u-wait1", "unverified", { code: "123456" });
let out = await json(verify(req(null,
  { email: "u-wait1@gmail.com", code: "123456" }), env));
assert.equal(out.status, "waiting");
assert.equal(out.manualAccountApproval, true);
assert.equal(userRow("u-wait1").status, "waiting");
assert.ok(userRow("u-wait1").email_verified_at);
assert.equal(userRow("u-wait1").approved_at, null);
// Wrong code never approves or waits a fresh account.
await addUser("u-wrong", "unverified", { code: "111111" });
assert.equal(await status(verify(req(null,
  { email: "u-wrong@gmail.com", code: "999999" }), env)), 400);
assert.equal(userRow("u-wrong").status, "unverified");

await addUser("u-approved", "approved");
await addUser("u-blocked", "blocked");
sqlite.prepare(`INSERT INTO visits (id,user_id,visit_date_pk,visited_at)
  VALUES ('v-wait','u-wait1',date('now','+5 hours'),?)`).run(now);

// ---- Without approveUsers: no waiting anywhere ----
let stats = await json(adminStats(getReq(tok.plain), env));
assert.equal(stats.canApproveUsers, false);
assert.equal(stats.manualAccountApproval, true);
assert.equal(stats.waitingUsers, 0);
assert.equal(stats.pendingUsers, 0);
assert.equal(stats.categories.waiting, 0);
assert.equal(stats.totalUsers,
  stats.approvedUsers + stats.blockedUsers + stats.unverifiedUsers);
assert.equal(await status(adminUsers(getReq(tok.plain), env,
  new URL("https://x.test/?category=waiting"))), 403);
let list = await json(adminUsers(getReq(tok.plain), env,
  new URL("https://x.test/?category=all&search=u-wait1")));
assert.equal(list.total, 0);
list = await json(adminUsers(getReq(tok.plain), env,
  new URL("https://x.test/?category=all")));
assert.ok(!list.users.some((u) => u.status === "waiting"));
assert.equal(await status(
  adminUserDetail(getReq(tok.plain), env, "u-wait1")), 403);
const survey = await json(adminMemberCategories(getReq(tok.plain), env));
const statusGroup = survey.groups.find((g) => g.key === "status");
assert.ok(!statusGroup.options.some((o) => o.value === "waiting"));
const visits = await json(adminVisits(getReq(tok.plain), env,
  new URL("https://x.test/?search=waiting")));
assert.equal(visits.total, 0);
// Approve action itself is denied without the right.
assert.equal(await status(
  adminApprove(req(tok.plain), env, "u-wait1")), 403);
assert.equal(userRow("u-wait1").status, "waiting");

// ---- Holder and Owner see the waiting list/count ----
stats = await json(adminStats(getReq(tok.holder), env));
assert.equal(stats.canApproveUsers, true);
assert.equal(stats.waitingUsers, 1);
list = await json(adminUsers(getReq(tok.holder), env,
  new URL("https://x.test/?category=waiting")));
assert.deepEqual(list.users.map((u) => u.id), ["u-wait1"]);
assert.equal((await json(
  adminUserDetail(getReq(tok.owner), env, "u-wait1"))).user.id,
  "u-wait1");

// ---- Push alert routing: Owner + holders only ----
await ensurePushTables(env);
for (const [name, [id]] of Object.entries(adminDefs)) {
  sqlite.prepare(`INSERT INTO push_tokens
    (id,owner_type,owner_id,app,token,created_at,updated_at)
    VALUES (?,'admin',?,'admin',?,?,?)`)
    .run("pt-" + id, id, "token-" + id, now, now);
}
let rows = await adminTokenRows(env, "approveUsers", "adminAlerts");
assert.deepEqual(rows.map((r) => r.token).sort(),
  ["token-a-holder", "token-a-owner"]);
assert.equal(adminHasPushPermission(
  { role: "admin", status: "active",
    permissions: JSON.stringify({ viewUsers: true }) },
  "approveUsers"), false);
assert.equal(adminHasPushPermission(
  { role: "admin", status: "active", permissions: null },
  "approveUsers"), false);

// ---- Approve guards: no block/Gmail bypass ----
assert.equal(await status(
  adminApprove(req(tok.holder), env, "u-blocked")), 409);
assert.equal(userRow("u-blocked").status, "blocked");
assert.equal(await status(
  adminApprove(req(tok.holder), env, "u-wrong")), 409);
assert.equal(userRow("u-wrong").status, "unverified");
assert.equal(userRow("u-wrong").email_verified_at, null);
assert.equal(await status(
  adminApprove(req(tok.holder), env, "u-approved")), 409);
out = await json(adminApprove(req(tok.holder), env, "u-wait1"));
assert.equal(out.status, "approved");
assert.ok(userRow("u-wait1").approved_at);

// A second waiting account stays for the Off tests below.
await addUser("u-wait2", "waiting");

// ---- Only the Owner can turn the control Off ----
assert.equal(await status(adminSetSettings(req(tok.legacyExtra,
  { featureStates: { "manual-account-approval": "off" } }),
  env)), 403);
assert.equal(await manualAccountApprovalOn(env), true);
out = await json(adminSetSettings(req(tok.owner,
  { featureStates: { "manual-account-approval": "off" } }), env));
assert.equal(out.featureStates["manual-account-approval"], "off");
assert.equal(await manualAccountApprovalOn(env), false);
// A team admin cannot turn it back On either.
assert.equal(await status(adminSetSettings(req(tok.legacyExtra,
  { featureStates: { "manual-account-approval": "on" } }),
  env)), 403);
assert.equal(await manualAccountApprovalOn(env), false);

// ---- Off: existing waiting stays waiting, no bulk ----
assert.equal(userRow("u-wait2").status, "waiting");
out = await json(verify(req(null,
  { email: "u-wait2@gmail.com", code: "123456" }), env));
assert.equal(out.status, "waiting");
assert.equal(userRow("u-wait2").status, "waiting");
stats = await json(adminStats(getReq(tok.holder), env));
assert.equal(stats.waitingUsers, 1);
assert.equal(stats.manualAccountApproval, false);
// The holder can still approve that waiting account by hand.
out = await json(adminApprove(req(tok.holder), env, "u-wait2"));
assert.equal(out.status, "approved");

// ---- Off: new Gmail-verified account approved at once ----
await addUser("u-auto", "unverified",
  { code: "222222", approvalBlocked: true });
await ensureEmailChangeTable(env);
await ensureProfileChangeTable(env);
sqlite.prepare(`INSERT INTO email_change_requests
  (id,user_id,old_email,new_email,status,created_at)
  VALUES ('ec-1','u-auto','u-auto@gmail.com','other@gmail.com',
    'rejected',?)`).run(now);
sqlite.prepare(`INSERT INTO profile_change_requests
  (id,user_id,changes,status,created_at)
  VALUES ('pc-1','u-auto','{}','rejected',?)`).run(now);
out = await json(verify(req(null,
  { email: "u-auto@gmail.com", code: "222222" }), env));
assert.equal(out.status, "approved");
assert.equal(out.manualAccountApproval, false);
assert.ok(userRow("u-auto").approved_at);
// Rejected profile/Gmail-change requests and the approval-
// request block are untouched; the Gmail itself did not move.
assert.equal(sqlite.prepare(
  "SELECT status FROM email_change_requests WHERE id='ec-1'")
  .get().status, "rejected");
assert.equal(sqlite.prepare(
  "SELECT status FROM profile_change_requests WHERE id='pc-1'")
  .get().status, "rejected");
assert.equal(userRow("u-auto").email, "u-auto@gmail.com");
assert.equal(userRow("u-auto").approval_requests_blocked, 1);
assert.ok(sqlite.prepare(`SELECT id FROM security_events
  WHERE type='user_auto_approved' AND user_id='u-auto'`).get());

// ---- Off: blocked account is never auto-approved ----
await addUser("u-blocked2", "blocked",
  { code: "333333", verified: false });
sqlite.prepare(
  "UPDATE users SET email_verified_at=NULL WHERE id='u-blocked2'").run();
assert.equal(await status(verify(req(null,
  { email: "u-blocked2@gmail.com", code: "333333" }), env)), 403);
assert.equal(userRow("u-blocked2").status, "blocked");

// ---- Off: registration still gates on Gmail + duplicates ----
const regBody = (email, whatsapp, deviceId) => ({
  name: "New Member", email, whatsapp, gender: "male",
  password: "MemberPass123", deviceId });
out = await json(register(req(null,
  regBody("fresh@gmail.com", "+923009999991", "dev-1")), env));
assert.equal(out.status, "unverified"); // not approved before Gmail
assert.ok(out.devCode);
out = await json(verify(req(out.token, { code: out.devCode }), env));
assert.equal(out.status, "approved");
assert.equal(await status(register(req(null,
  regBody("fresh@gmail.com", "+923009999992", "dev-2")), env)), 409);
assert.equal(await status(register(req(null,
  regBody("fresh2@gmail.com", "+923009999991", "dev-2")), env)), 409);
// Device limit still applies while Off.
await addUser("u-dev1", "approved", { deviceId: "dev-full" });
await addUser("u-dev2", "approved", { deviceId: "dev-full" });
assert.equal(await status(register(req(null,
  regBody("fresh3@gmail.com", "+923009999993", "dev-full")), env)), 403);

// ---- Mark email verified follows the same control ----
// Off: unverified -> approved; already waiting stays waiting.
await addUser("u-mark1", "unverified");
out = await json(adminMarkEmailVerified(
  req(tok.plain), env, "u-mark1"));
assert.equal(out.status, "approved");
await addUser("u-mark2", "waiting");
out = await json(adminMarkEmailVerified(
  req(tok.plain), env, "u-mark2"));
assert.equal(out.status, "waiting");
// Back On (Owner): unverified -> waiting again.
await json(adminSetSettings(req(tok.owner,
  { featureStates: { "manual-account-approval": "on" } }), env));
await addUser("u-mark3", "unverified");
out = await json(adminMarkEmailVerified(
  req(tok.plain), env, "u-mark3"));
assert.equal(out.status, "waiting");
await addUser("u-wait3", "unverified", { code: "444444" });
out = await json(verify(req(null,
  { email: "u-wait3@gmail.com", code: "444444" }), env));
assert.equal(out.status, "waiting");

// ---- Owner identity linking approves a waiting admin ----
sqlite.prepare(`INSERT INTO admins
  (id,email,password_hash,role,status,created_at,permissions)
  VALUES ('a-new','u-mark3@gmail.com','x','admin','active',?,NULL)`)
  .run(now);
out = await json(adminLinkIdentity(req(tok.owner, {}), env, "a-new"));
assert.equal(userRow("u-mark3").status, "approved");
assert.match(out.message, /waiting and is now approved/);

// Hidden never auto-approves: only an explicit Off does.
await json(adminSetSettings(req(tok.owner,
  { featureStates: { "manual-account-approval": "hidden" } }), env));
assert.equal(await manualAccountApprovalOn(env), true);
await addUser("u-hidden", "unverified", { code: "555555" });
out = await json(verify(req(null,
  { email: "u-hidden@gmail.com", code: "555555" }), env));
assert.equal(out.status, "waiting");
await json(adminSetSettings(req(tok.owner,
  { featureStates: { "manual-account-approval": "on" } }), env));

// Legacy 'pending' rows count and list as waiting, gated
// the same way, and can be approved by the holder.
await addUser("u-legacy-pending", "pending");
stats = await json(adminStats(getReq(tok.plain), env));
assert.equal(stats.waitingUsers, 0);
list = await json(adminUsers(getReq(tok.holder), env,
  new URL("https://x.test/?category=waiting")));
assert.ok(list.users.some((u) => u.id === "u-legacy-pending"));
out = await json(adminApprove(req(tok.holder), env, "u-legacy-pending"));
assert.equal(out.status, "approved");

console.log("manualapproval.test.mjs: all assertions passed");
