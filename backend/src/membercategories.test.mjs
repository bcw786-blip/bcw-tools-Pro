// Members by category / survey (held, owner order 2026-12-21):
// Select country lists only countries members come from with
// counts, a new country appears by itself; status/gender/city/
// device/Android/app/joined/online/language/email-verified;
// memberSurvey right default off, Owner-granted only, viewUsers
// also required; phone/email masked without their own rights.
// Mock D1 via node:sqlite; no network, no secrets.
// Run: node src/membercategories.test.mjs   (from backend/)
import { DatabaseSync } from "node:sqlite";
import assert from "node:assert";
import { sha256Hex } from "./util.js";
import {
  effectivePermissions, sanitizePermissions, adminUsers,
  adminMemberCategories, buildMemberCategories,
} from "./admin.js";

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
CREATE TABLE visits (id TEXT PRIMARY KEY, user_id TEXT, visited_at TEXT);
CREATE TABLE tool_events (id TEXT PRIMARY KEY, user_id TEXT, tool TEXT);
`);
const env = { DB: { prepare: (sql) => new Stmt(sqlite, sql) },
  ADMIN_EMAIL: "owner@gmail.com" };
const now = new Date().toISOString();
const later = new Date(Date.now() + 86400000).toISOString();
const surveyRights = JSON.stringify({
  viewUsers: true, memberSurvey: true, manageAdmins: true,
  // approveUsers so the waiting member is in this admin's
  // survey (without it waiting accounts are hidden entirely).
  approveUsers: true,
  // deliberately NOT viewPhone / viewEmail
});
const viewOnly = JSON.stringify({ viewUsers: true, manageAdmins: true });
const surveyOnly = JSON.stringify({ memberSurvey: true });
sqlite.prepare(`INSERT INTO admins (id,email,password_hash,role,
  status,created_at,permissions) VALUES
  ('a-owner','owner@gmail.com','x','owner','active',?,NULL),
  ('a-survey','survey@gmail.com','x','admin','active',?,?),
  ('a-view','view@gmail.com','x','admin','active',?,?),
  ('a-only','only@gmail.com','x','admin','active',?,?)`)
  .run(now, now, surveyRights, now, viewOnly, now, surveyOnly);
async function session(id) {
  const token = "tok-" + id;
  sqlite.prepare(`INSERT INTO sessions (id,user_id,role,token_hash,
    created_at,expires_at) VALUES (?,?,?,?,?,?)`)
    .run("s-" + id, id, "admin", await sha256Hex(token), now, later);
  return token;
}
const ownerTok = await session("a-owner");
const surveyTok = await session("a-survey");
const viewTok = await session("a-view");
const onlyTok = await session("a-only");
const req = (token) => new Request("https://x.test/", {
  headers: { authorization: "Bearer " + token },
});
async function status(promise) {
  try { const res = await promise; return res.status; }
  catch (e) { if (!e.status) console.error(e); return e.status || 500; }
}
function addUser(u) {
  sqlite.prepare(`INSERT INTO users (id,name,email,whatsapp,gender,
    password_hash,status,email_verified_at,created_at,updated_at,
    device_name,device_company,os,os_version,app_version,language,
    search_text,last_country,last_city,user_city,last_seen_at,
    presence_visibility) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)`)
    .run(u.id, u.name, u.email, u.whatsapp, u.gender || "", "x",
      u.status || "approved", u.verified ? now : null,
      u.created || now, now, u.model || "", u.company || "",
      u.os || "Android", u.android || "", u.app || "",
      u.language || "", (u.name + "\n" + u.email).toLowerCase(),
      u.country || "", u.lastCity || "", u.city || "",
      u.lastSeen || null, u.presence || "everyone");
}
addUser({ id: "u1", name: "Pak One", email: "one@gmail.com",
  whatsapp: "+923001111111", gender: "male", verified: true,
  country: "PK", city: "Layyah", company: "Samsung",
  model: "SM-A235F", android: "14", app: "2.9.2", language: "ur",
  lastSeen: now });
addUser({ id: "u2", name: "Pak Two", email: "two@gmail.com",
  whatsapp: "+923002222222", gender: "female", country: "PK",
  city: "layyah", model: "SM-A235F", android: "14", app: "2.9.2",
  language: "ur", status: "waiting",
  lastSeen: new Date(Date.now() - 3600e3).toISOString() });
addUser({ id: "u3", name: "India One", email: "three@gmail.com",
  whatsapp: "+919876543210", gender: "other", verified: true,
  city: "Delhi", company: "Xiaomi", model: "Redmi Note",
  android: "13", app: "2.8.6", language: "en", status: "blocked",
  presence: "nobody", lastSeen: now });
addUser({ id: "u4", name: "No Country", email: "four@gmail.com",
  whatsapp: "03004444444" });

// 1. Right: default off, owner all, non-owner cannot grant/take.
assert.equal(effectivePermissions(
  { role: "admin", permissions: null }).memberSurvey, false);
assert.equal(effectivePermissions({ role: "owner" }).memberSurvey, true);
const actor = { role: "admin", permissions: surveyRights };
assert.equal(sanitizePermissions(
  { memberSurvey: true }, actor, null).memberSurvey, false);
assert.equal(sanitizePermissions({ memberSurvey: false }, actor,
  { role: "admin", permissions: surveyRights }).memberSurvey, true);

// 2. Both rights required; owner always.
assert.equal(await status(adminMemberCategories(req(viewTok), env)), 403);
assert.equal(await status(adminMemberCategories(req(onlyTok), env)), 403);
assert.equal(await status(adminMemberCategories(req(surveyTok), env)), 200);
assert.equal(await status(adminMemberCategories(req(ownerTok), env)), 200);
const surveyUrl = new URL(
  "https://x.test/api/admin/users?group=country&value=PK");
assert.equal(await status(
  adminUsers(req(viewTok), env, surveyUrl)), 403);

// 3. Country list: only real countries + unknown, counts right.
//    India comes from the phone dial code (no stored country).
const res = await adminMemberCategories(req(surveyTok), env);
const data = await res.json();
assert.equal(data.totalMembers, 4);
const group = (key) => data.groups.find((g) => g.key === key);
assert.equal(group("country").selectLabel, "Select country");
assert.deepEqual(group("country").options.map(
  (o) => [o.value, o.label, o.count]),
  [["PK", "Pakistan", 2], ["IN", "India", 1],
   ["unknown", "Country not known yet", 1]]);
assert.deepEqual(group("status").options.map((o) => [o.value, o.count]),
  [["approved", 2], ["blocked", 1], ["waiting", 1]]);
assert.ok(group("gender").options.some(
  (o) => o.value === "female" && o.count === 1));
assert.ok(group("city").options.some(
  (o) => o.value === "layyah" && o.count === 2), "city case-insensitive");
assert.ok(group("deviceCompany").options.some(
  (o) => o.label === "Samsung" && o.count === 2),
  "company from model when not stored");
assert.ok(group("deviceModel").options.some(
  (o) => o.count === 2 && /SM-A235F/i.test(o.label)));
assert.ok(group("androidVersion").options.some(
  (o) => o.label === "Android 14" && o.count === 2));
assert.ok(group("appVersion").options.some(
  (o) => o.value === "2.9.2" && o.count === 2));
assert.equal(group("joined").options.reduce(
  (a, o) => a + o.count, 0), 4);
assert.ok(group("language").options.some(
  (o) => o.value === "ur" && o.count === 2));
assert.ok(group("emailVerified").options.some(
  (o) => o.value === "yes" && o.count === 2));
// Presence hidden from team admin, real for owner.
assert.ok(group("online").options.some(
  (o) => o.value === "hidden" && o.count === 1));
const ownerData = await (await adminMemberCategories(
  req(ownerTok), env)).json();
const ownerOnline = ownerData.groups.find((g) => g.key === "online");
assert.ok(ownerOnline.options.some(
  (o) => o.value === "online" && o.count === 2));
assert.ok(!ownerOnline.options.some((o) => o.value === "hidden"));

// 4. New country appears by itself.
addUser({ id: "u5", name: "Bangla One", email: "five@gmail.com",
  whatsapp: "+8801711111111", country: "BD", city: "Dhaka" });
const data2 = await (await adminMemberCategories(
  req(surveyTok), env)).json();
assert.ok(data2.groups.find((g) => g.key === "country").options.some(
  (o) => o.value === "BD" && o.label === "Bangladesh" && o.count === 1),
  "new country auto-added");

// 5. Selecting a country lists its members; contact masked
//    without viewPhone/viewEmail, search exact within the list.
const list = await (await adminUsers(req(surveyTok), env,
  new URL("https://x.test/api/admin/users?group=country&value=PK")))
  .json();
assert.equal(list.total, 2);
assert.deepEqual(list.users.map((u) => u.name).sort(),
  ["Pak One", "Pak Two"]);
for (const u of list.users) {
  assert.equal(u.email, "Hidden (no permission)");
  assert.equal(u.whatsapp, "Hidden (no permission)");
  assert.equal(u.countryName, "Pakistan");
}
const searched = await (await adminUsers(req(surveyTok), env,
  new URL("https://x.test/api/admin/users?group=country&value=PK"
    + "&search=two"))).json();
assert.equal(searched.total, 1);
assert.equal(searched.users[0].name, "Pak Two");
// Hidden email cannot be found by search either.
const leaked = await (await adminUsers(req(surveyTok), env,
  new URL("https://x.test/api/admin/users?group=country&value=PK"
    + "&search=one@gmail.com"))).json();
assert.equal(leaked.total, 0);
// Owner sees contact normally.
const ownerList = await (await adminUsers(req(ownerTok), env,
  new URL("https://x.test/api/admin/users?group=country&value=IN")))
  .json();
assert.equal(ownerList.total, 1);
assert.equal(ownerList.users[0].email, "three@gmail.com");
// Unknown group refused.
assert.equal(await status(adminUsers(req(ownerTok), env,
  new URL("https://x.test/api/admin/users?group=nope&value=x"))), 400);

// 6. Pure builder: joined month is Pakistan date.
const built = buildMemberCategories([{
  created_at: "2026-12-31T20:00:00.000Z", status: "approved",
}], { role: "owner" });
assert.equal(built.find((g) => g.key === "joined").options[0].value,
  "2027-01");

console.log("membercategories.test.mjs ALL PASS");
