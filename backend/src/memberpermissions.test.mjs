// Member Permissions + notification audit test (2026-12-29):
// Default/Always On/Always Off per member, reset, Owner never
// excluded, strict facilities, attachment/poll gates, new tool
// keys, owner gone-public confirmation, personal-message push
// without the deletion-version gate, official flash data.
// Run: node src/memberpermissions.test.mjs   (from backend/)
import { DatabaseSync } from "node:sqlite";
import assert from "node:assert";
import {
  FEATURE_KEYS, FEATURE_DEFAULTS, FEATURE_TESTER_DEFAULTS,
  MEMBER_PERMISSION_KEYS, getFeatureStates, setFeatureStates,
  getMemberFeatureOverrides, setMemberFeatureOverride,
  resetMemberFeatureOverrides, featureAllowedForUser,
  featureAllowedStrictForUser, assertFeatureOn,
  applyMemberFeatureOverrides,
} from "./db.js";
import { assertAttachmentsAllowed } from "./attachments.js";
import { pollNotifyAudience } from "./polls.js";
import {
  ensurePushTables, broadcastTokenRows, notifyAppUpdate,
  notifyPersonalMessage, pushDataPayload,
  _resetFcmTokenCacheForTests,
} from "./push.js";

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
CREATE TABLE users (id TEXT PRIMARY KEY, name TEXT,
  status TEXT, email_verified_at TEXT);
CREATE TABLE admins (id TEXT PRIMARY KEY, role TEXT,
  status TEXT DEFAULT 'active', show_admin_tag INTEGER DEFAULT 0,
  linked_user_id TEXT, identity_confirmed_at TEXT,
  created_at TEXT);
CREATE TABLE settings (key TEXT PRIMARY KEY, value TEXT,
  updated_at TEXT);
INSERT INTO users VALUES
  ('u1','Member','approved','2026-01-01'),
  ('u2','OwnerMember','approved','2026-01-01'),
  ('u3','TaggedAdmin','approved','2026-01-01');
INSERT INTO admins VALUES
  ('a1','owner','active',1,'u2','2026-01-01','2026-01-01'),
  ('a2','admin','active',1,'u3','2026-01-01','2026-01-02');
`);
const env = { DB: { prepare: (sql) => new Stmt(sqlite, sql) } };

// New tools: Off ordinary, For testers On, in Member Permissions.
for (const key of ["tool:bcw-map", "tool:screen-recorder",
    "tool:app-manager"]) {
  assert.ok(FEATURE_KEYS.includes(key), key + " known");
  assert.equal(FEATURE_DEFAULTS[key], "off", key + " off default");
  assert.equal(FEATURE_TESTER_DEFAULTS[key], true,
    key + " tester default on");
  assert.ok(MEMBER_PERMISSION_KEYS.includes(key));
}
assert.ok(!MEMBER_PERMISSION_KEYS.includes(
  "manual-account-approval"), "account rule not per-member");

// Default follows global: personal-messages Off ordinary.
assert.equal(await featureAllowedForUser(
  env, "personal-messages", "u1"), false);
// Always On opens for this member alone.
await setMemberFeatureOverride(
  env, "u1", "personal-messages", "always-on");
assert.equal(await featureAllowedForUser(
  env, "personal-messages", "u1"), true);
await assertFeatureOn(env, "personal-messages",
  "Personal messages", "u1");
// Other member unchanged; effective states only for u1.
const global = await getFeatureStates(env);
assert.equal(global["personal-messages"], "off");
assert.equal((await applyMemberFeatureOverrides(
  env, global, "u1"))["personal-messages"], "on");
assert.equal((await applyMemberFeatureOverrides(
  env, global, "u3"))["personal-messages"], "off");

// Always Off overrides global On and Admin-tag access.
await setFeatureStates(env, { "public-chat-polls": "on" });
await setMemberFeatureOverride(
  env, "u3", "public-chat-polls", "always-off");
assert.equal(await featureAllowedForUser(
  env, "public-chat-polls", "u3"), false,
  "always-off closes even for Admin-tagged");
await assert.rejects(assertAttachmentsAllowed(
  env, "u3", false, "public-chat-polls"),
  (e) => e.code === "polls_coming_soon");
// Poll audience excludes the Always-Off member.
let audience = await pollNotifyAudience(env);
assert.ok(audience && !audience.includes("u3")
  && audience.includes("u1"), "poll audience honours always-off");

// Attach Always On while global Off.
await setMemberFeatureOverride(
  env, "u1", "chat-files-public", "always-on");
await assertAttachmentsAllowed(env, "u1", false, "chat-files-public");
// Ordinary member without override is refused:
sqlite.prepare(`INSERT INTO users VALUES
  ('u4','Ordinary','approved','2026-01-01')`).run();
await assert.rejects(assertAttachmentsAllowed(
  env, "u4", false, "chat-files-public"),
  (e) => e.code === "attachments_coming_soon");

// Strict facility: Always On opens Find a member for u1 only.
assert.equal(await featureAllowedStrictForUser(
  env, "personal-find-member", "u1"), false);
await setMemberFeatureOverride(
  env, "u1", "personal-find-member", "always-on");
assert.equal(await featureAllowedStrictForUser(
  env, "personal-find-member", "u1"), true);
assert.equal(await featureAllowedStrictForUser(
  env, "personal-find-member", "u3"), false,
  "Admin-tag alone still does not open strict facility");

// Owner never excluded, even with a stored always-off row.
await setMemberFeatureOverride(
  env, "u2", "personal-messages", "always-off");
assert.equal(await featureAllowedForUser(
  env, "personal-messages", "u2"), true, "owner never excluded");
await assertFeatureOn(env, "live-studio", "Live Studio", "u2");

// Default + reset.
await setMemberFeatureOverride(
  env, "u1", "personal-messages", "default");
assert.equal((await getMemberFeatureOverrides(env, "u1"))
  ["personal-messages"], undefined);
await resetMemberFeatureOverrides(env, "u1");
assert.deepEqual(await getMemberFeatureOverrides(env, "u1"), {});
await assert.rejects(setMemberFeatureOverride(
  env, "u1", "manual-account-approval", "always-on"),
  (e) => e.code === "member_permission_invalid");

// ---------- Notifications ----------
await ensurePushTables(env);
const tok = (id) => "fid-" + id + "-1234567890abcdef";
for (const [id, type, owner, app, version] of [
  ["t-owner-pub", "user", "u2", "public", "2.12.3"],
  ["t-owner-adm", "admin", "a1", "admin", "2.11.3"],
  ["t-u1", "user", "u1", "public", ""], // missing app_version
  ["t-u4", "user", "u4", "public", "2.12.3"],
]) {
  sqlite.prepare(`INSERT INTO push_tokens
    (id, owner_type, owner_id, app, token, app_version,
     created_at, updated_at) VALUES (?,?,?,?,?,?,?,?)`)
    .run(id, type, owner, app, tok(id), version, "x", "x");
}
// Owner updates preference Off: still in broadcast, first.
sqlite.prepare(`INSERT INTO push_preferences
  (owner_type, owner_id, app, updates, updated_at)
  VALUES ('user','u2','public',0,'x')`).run();
sqlite.prepare(`INSERT INTO push_preferences
  (owner_type, owner_id, app, updates, updated_at)
  VALUES ('user','u4','public',0,'x')`).run();
const rows = await broadcastTokenRows(env, "public");
assert.equal(rows[0].token, tok("t-owner-pub"),
  "owner first despite updates preference off");
assert.ok(!rows.some((r) => r.token === tok("t-u4")),
  "ordinary member preference still honoured");

// Fake FCM: owner confirmation + personal message.
const keyPair = await crypto.subtle.generateKey(
  { name: "RSASSA-PKCS1-v1_5", modulusLength: 2048,
    publicExponent: new Uint8Array([1, 0, 1]), hash: "SHA-256" },
  true, ["sign", "verify"]);
const pkcs8 = await crypto.subtle.exportKey(
  "pkcs8", keyPair.privateKey);
const pem = "-----BEGIN PRIVATE KEY-----\n"
  + Buffer.from(pkcs8).toString("base64")
    .replace(/(.{64})/g, "$1\n")
  + "\n-----END PRIVATE KEY-----\n";
const fcmEnv = { ...env,
  FIREBASE_PROJECT_ID: "bcw-test",
  FIREBASE_CLIENT_EMAIL: "push@bcw-test.iam.gserviceaccount.com",
  FIREBASE_PRIVATE_KEY: pem };
const calls = [];
const fakeFetch = async (url, opts) => {
  calls.push({ url, opts });
  if (url === "https://oauth2.googleapis.com/token") {
    return { ok: true, status: 200, json: async () => ({
      access_token: "fake", expires_in: 3600 }) };
  }
  return { ok: true, status: 200, json: async () => ({}) };
};
_resetFcmTokenCacheForTests();
const upd = await notifyAppUpdate(fcmEnv, {
  app: "public", version: "2.13.0",
  title: "BCW update available", message: "What's new text",
}, { fetchImpl: fakeFetch, ownerConfirmation: true,
  ownerMessage: "Version 2.13.0 is now public. What's new: X" });
assert.ok(upd.ownerConfirmation.attempted >= 2,
  "owner confirmation on public + admin apps");
const payloads = calls
  .filter((c) => c.url.includes("messages:send"))
  .map((c) => JSON.parse(c.opts.body).message);
const confirm = payloads.filter(
  (m) => m.data.kind === "app_update_public");
assert.ok(confirm.length >= 2, "distinct confirmation kind");
assert.ok(confirm.every(
  (m) => m.android.collapse_key
    === "bcw-public-release-2.13.0"),
  "confirmation has its own collapse key");
assert.ok(confirm.some((m) => m.fid === tok("t-owner-pub")));
assert.ok(confirm.some((m) => m.fid === tok("t-owner-adm")));

// Personal message: token with missing app_version still told.
calls.length = 0;
const personal = await notifyPersonalMessage(fcmEnv, {
  sender: { id: "u4", name: "Ordinary" }, recipientId: "u1",
  text: "Salam", messageId: "m1", conversationId: "c1",
}, { fetchImpl: fakeFetch });
assert.equal(personal.attempted, 1,
  "personal notification not dropped by version gate");
assert.equal(personal.sent, 1);

// Official flash data rides the push payload.
assert.equal(pushDataPayload({
  kind: "admin_reply", flash: true }).flash, "1");
assert.equal(pushDataPayload({
  kind: "admin_reply" }).flash, undefined);

console.log("memberpermissions.test.mjs: all passed");
