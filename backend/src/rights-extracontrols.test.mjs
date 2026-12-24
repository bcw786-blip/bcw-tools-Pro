// Rights + Extra controls held build (owner order 2026-12-21):
// every right defaults OFF; granular rights derive from old broad
// rights on legacy rows; Extra controls need the master right AND
// the individual control; interface values are fixed choices and
// plain text only; closed controls block the member action.
// Mock D1 via node:sqlite; no network, no secrets.
// Run: node src/rights-extracontrols.test.mjs   (from backend/)
import { DatabaseSync } from "node:sqlite";
import assert from "node:assert";
import { sha256Hex } from "./util.js";
import {
  DEFAULT_PERMISSIONS, PERMISSION_KEYS, effectivePermissions,
  effectiveExtraControlRights, sanitizePermissions,
  sanitizeExtraControlRights, adminSetSettings, adminGetSettings,
} from "./admin.js";
import {
  EXTRA_CONTROL_KEYS, cleanExtraControlValue,
  publicExtraControls, extraControlDefaults, getExtraControls,
} from "./extracontrols.js";
import { register } from "./auth.js";
import { adminProfileApprovals } from "./profile.js";
import { adminChatThreads, adminReports } from "./chat.js";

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
  user_city TEXT DEFAULT '', profile_visibility TEXT,
  profile_fields TEXT);
CREATE TABLE admins (id TEXT PRIMARY KEY, name TEXT, email TEXT UNIQUE,
  password_hash TEXT, recovery_key_hash TEXT, role TEXT,
  status TEXT DEFAULT 'active', must_change_password INTEGER DEFAULT 0,
  created_at TEXT, created_by TEXT, last_login_at TEXT,
  permissions TEXT, linked_user_id TEXT,
  identity_confirmed_at TEXT, show_admin_tag INTEGER DEFAULT 0);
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
const admins = {
  owner: ["a-owner", "owner", null],
  legacy: ["a-legacy", "admin", JSON.stringify({
    approveUsers: true, chatModeration: true, manageSettings: true })],
  extra: ["a-extra", "admin", JSON.stringify({
    manageExtraControls: true,
    extraControlRights: { registrationsOpen: true,
      homeSectionOrder: true } })],
  reply: ["a-reply", "admin", JSON.stringify({ chatReply: true })],
  reports: ["a-reports", "admin",
    JSON.stringify({ reportsModeration: true })],
  profile: ["a-profile", "admin",
    JSON.stringify({ profileApprovals: true })],
  broadOnly: ["a-broad", "admin", JSON.stringify({
    approveUsers: true, profileApprovals: false,
    chatModeration: true, chatReply: false,
    reportsModeration: false, manageSettings: true,
    manageAnnouncements: false, manageFeatureControl: false,
    manageExtraControls: false })],
};
for (const [id, role, perms] of Object.values(admins)) {
  sqlite.prepare(`INSERT INTO admins
    (id,email,password_hash,role,status,created_at,permissions)
    VALUES (?,?, 'x', ?, 'active', ?, ?)`)
    .run(id, id + "@gmail.com", role, now, perms);
}
async function session(id) {
  const token = "tok-" + id;
  sqlite.prepare(`INSERT INTO sessions (id,user_id,role,token_hash,
    created_at,expires_at) VALUES (?,?,?,?,?,?)`)
    .run("s-" + id, id, "admin", await sha256Hex(token), now, later);
  return token;
}
const tok = {};
for (const [name, [id]] of Object.entries(admins)) {
  tok[name] = await session(id);
}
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

// 1. Defaults: every right OFF except Chat reply, which the
// owner set default On for all Admins (2026-12-24); Send to
// all users stays Off. Individual controls all OFF.
assert.ok(PERMISSION_KEYS.every((k) =>
  DEFAULT_PERMISSIONS[k] === (k === "chatReply")));
const fresh = sanitizePermissions(null, { role: "owner" });
assert.ok(PERMISSION_KEYS.every((k) =>
  fresh[k] === (k === "chatReply")));
const freshExtra = sanitizeExtraControlRights(null, { role: "owner" });
assert.ok(EXTRA_CONTROL_KEYS.every((k) => freshExtra[k] === false));

// 2. Legacy broad rights derive granular rights + all controls.
const legacyRow = { role: "admin", permissions: admins.legacy[2] };
const legacyPerms = effectivePermissions(legacyRow);
assert.equal(legacyPerms.profileApprovals, true);
assert.equal(legacyPerms.chatReply, true);
assert.equal(legacyPerms.reportsModeration, true);
assert.equal(legacyPerms.manageAnnouncements, true);
assert.equal(legacyPerms.manageFeatureControl, true);
assert.equal(legacyPerms.manageExtraControls, true);
assert.ok(EXTRA_CONTROL_KEYS.every(
  (k) => effectiveExtraControlRights(legacyRow)[k] === true));

// 3. Explicit stored granular false is respected.
const broadPerms = effectivePermissions(
  { role: "admin", permissions: admins.broadOnly[2] });
assert.equal(broadPerms.profileApprovals, false);
assert.equal(broadPerms.chatReply, false);
assert.equal(broadPerms.reportsModeration, false);
assert.equal(broadPerms.manageExtraControls, false);

// 4. Individual extra-control delegation.
const extraRights = effectiveExtraControlRights(
  { role: "admin", permissions: admins.extra[2] });
assert.equal(extraRights.registrationsOpen, true);
assert.equal(extraRights.homeSectionOrder, true);
assert.equal(extraRights.publicChatPostingOpen, false);
assert.equal(extraRights.interfaceAccent, false);
// Master off means no control, whatever was chosen before.
assert.ok(EXTRA_CONTROL_KEYS.every((k) =>
  effectiveExtraControlRights({ role: "admin", permissions:
    JSON.stringify({ manageExtraControls: false,
      extraControlRights: { registrationsOpen: true } }) })[k]
    === false));

// 5. Interface values: fixed choices and plain text only.
assert.equal(cleanExtraControlValue("homeSectionOrder", "toolsFirst"),
  "toolsFirst");
assert.equal(cleanExtraControlValue("homeSectionOrder", "runCode"),
  undefined);
assert.equal(cleanExtraControlValue("interfaceAccent", "blue"), "blue");
assert.equal(cleanExtraControlValue("interfaceAccent", "#fff"), undefined);
assert.equal(cleanExtraControlValue("homeWelcomeText", "  Hello   BCW "),
  "Hello BCW");
assert.equal(cleanExtraControlValue("homeWelcomeText", "x".repeat(161)),
  undefined);
assert.equal(cleanExtraControlValue("voiceNotesDailyLimit", 0), 0);
assert.equal(cleanExtraControlValue("voiceNotesDailyLimit", 201), undefined);
const pub = publicExtraControls(extraControlDefaults());
assert.equal(pub.homeSectionOrder, "default");
assert.equal(pub.announcementVisible, true);
assert.ok(!("voiceNotesDailyLimit" in pub),
  "daily limits stay server-side, not in the public copy");

// 6. Settings endpoint: per-control right enforced.
assert.equal(await status(adminSetSettings(req(tok.extra,
  { extraControls: { publicChatPostingOpen: false } }), env)), 403);
assert.equal(await status(adminSetSettings(req(tok.extra,
  { extraControls: { registrationsOpen: false } }), env)), 200);
assert.equal((await getExtraControls(env)).registrationsOpen, false);
// Closed registration blocks the member action with a plain error.
assert.equal(await status(register(new Request("https://x.test/", {
  method: "POST", headers: { "content-type": "application/json" },
  body: JSON.stringify({ name: "New Member",
    email: "newmember@gmail.com", whatsapp: "+923001234567",
    gender: "male", password: "Password123" }),
}), env)), 403);
assert.equal(await status(adminSetSettings(req(tok.extra,
  { extraControls: { registrationsOpen: true,
    homeSectionOrder: "toolsFirst" } }), env)), 200);
assert.equal((await getExtraControls(env)).homeSectionOrder, "toolsFirst");
// Announcement / feature fields need their own rights.
assert.equal(await status(adminSetSettings(req(tok.extra,
  { announcement: "hello" }), env)), 403);
assert.equal(await status(adminSetSettings(req(tok.broadOnly,
  { announcement: "hello" }), env)), 403);
assert.equal(await status(adminSetSettings(req(tok.legacy,
  { announcement: "hello" }), env)), 200);
assert.equal(await status(adminSetSettings(req(tok.owner,
  { extraControls: { homeSectionOrder: "evil" } }), env)), 400);
// Settings read shows definitions + this admin's individual rights.
const settingsRes = await adminGetSettings(req(tok.extra), env);
const settings = await settingsRes.json();
assert.equal(settings.extraControlDefinitions.length,
  EXTRA_CONTROL_KEYS.length);
assert.equal(settings.extraControlRights.registrationsOpen, true);
assert.equal(settings.extraControlRights.publicChatPostingOpen, false);

// 7. Granular endpoints: profile, chat reply, reports.
assert.equal(await status(adminProfileApprovals(req(tok.profile), env)),
  200);
assert.equal(await status(adminProfileApprovals(req(tok.broadOnly), env)),
  403);
assert.equal(await status(adminChatThreads(req(tok.reply), env)), 200);
// Chat reply default On (owner 2026-12-24): threads open.
assert.equal(await status(adminChatThreads(req(tok.reports), env)), 200);
assert.equal(await status(adminReports(req(tok.reports), env)), 200);
assert.equal(await status(adminReports(req(tok.reply), env)), 403);
assert.equal(await status(adminReports(req(tok.broadOnly), env)), 403);
assert.equal(await status(adminReports(req(tok.owner), env)), 200);

// 8. Owner log records the extra-control change.
const events = sqlite.prepare(
  "SELECT type, detail FROM security_events").all();
assert.ok(events.some((e) => e.type === "extra_controls_changed"
  && e.detail.includes("registrationsOpen")),
  "extra control change must be in the Owner activity log");

console.log("rights-extracontrols.test.mjs: all checks passed");
