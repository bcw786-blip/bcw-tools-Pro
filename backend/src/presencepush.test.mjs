// Presence + push test (2026-12-19): visibility privacy matrix,
// throttled last-seen touch, token register/reassign/unregister,
// preferences, periodic-check status gating, FCM HTTP v1 sender
// (OAuth JWT + data payload + invalid-token cleanup) with a fake
// fetch, and the chat/report/broadcast triggers end to end through
// the real router. Mock D1 via node:sqlite; no network, no real
// secrets (a throwaway RSA key is generated in-process).
// Run: node src/presencepush.test.mjs   (from backend/)
import { DatabaseSync } from "node:sqlite";
import assert from "node:assert";
import worker from "./index.js";
import { sha256Hex } from "./util.js";
import {
  presenceOut, isOnline, touchUserPresence,
} from "./presence.js";
import {
  fcmConfigured, pushClientConfig, pushStatus, sendPushToTokens,
  pushDataPayload, isInvalidTokenError,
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
  permissions TEXT);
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
const ago = (sec) => new Date(Date.now() - sec * 1000).toISOString();

async function session(userId, role) {
  const token = "tok-" + userId;
  sqlite.prepare(`INSERT INTO sessions (id,user_id,role,token_hash,
    created_at,expires_at) VALUES (?,?,?,?,?,?)`)
    .run("s-" + userId, userId, role, await sha256Hex(token), now, later);
  return token;
}
const tokens = {};
for (const [id, name, status] of [
  ["u1", "Ahmad Sender", "approved"],
  ["u2", "Bilal Receiver", "approved"],
  ["u3", "Hidden Hina", "approved"],
  ["u4", "Waiting Waqas", "waiting"],
]) {
  sqlite.prepare(`INSERT INTO users (id,name,email,whatsapp,gender,
    password_hash,status,email_verified_at,created_at,updated_at)
    VALUES (?,?,?,?,'male','x',?,?,?,?)`)
    .run(id, name, `${id}@gmail.com`, "+92300000000" + id[1],
      status, now, now, now);
  tokens[id] = await session(id, "user");
}
sqlite.prepare(`INSERT INTO admins (id,email,password_hash,role,created_at)
  VALUES ('owner1','owner@gmail.com','x','owner',?)`).run(now);
sqlite.prepare(`INSERT INTO admins (id,email,password_hash,role,
  created_at,permissions) VALUES ('chatadmin','chat@gmail.com','x',
  'admin',?,?)`).run(now, JSON.stringify({ chatModeration: true }));
sqlite.prepare(`INSERT INTO admins (id,email,password_hash,role,
  created_at,permissions) VALUES ('plainadmin','plain@gmail.com','x',
  'admin',?,?)`).run(now, JSON.stringify({ viewUsers: true }));
for (const id of ["owner1", "chatadmin", "plainadmin"]) {
  tokens[id] = await session(id, "admin");
}

async function call(method, path, { as, body, useEnv, ctx } = {}) {
  const res = await worker.fetch(new Request(`https://api.test${path}`, {
    method,
    headers: { "content-type": "application/json",
      ...(as ? { authorization: "Bearer " + tokens[as] } : {}) },
    ...(body !== undefined ? { body: JSON.stringify(body) } : {}),
  }), useEnv || env, ctx);
  return { status: res.status, json: await res.json().catch(() => ({})) };
}

// ---------- Presence shape / privacy matrix ----------
assert.equal(isOnline(ago(359)), true);
assert.equal(isOnline(ago(360)), true, "online <= 6 minutes");
assert.equal(isOnline(ago(361)), false);
assert.equal(isOnline(null), false);
const seenRow = { last_seen_at: ago(60), presence_visibility: "everyone" };
assert.deepEqual(presenceOut(seenRow, "public"),
  { online: true, lastSeenAt: seenRow.last_seen_at, visible: true });
for (const vis of ["admins", "nobody"]) {
  const row = { last_seen_at: ago(60), presence_visibility: vis };
  assert.deepEqual(presenceOut(row, "public"),
    { online: false, lastSeenAt: null, visible: false },
    `${vis} hidden from members`);
  const adminView = presenceOut(row, "admin");
  assert.equal(adminView.online, true, `${vis} still visible to admin`);
  assert.equal(adminView.visibility, vis);
  assert.equal(presenceOut(row, "self").visibility, vis);
}
// Default (missing/invalid) is everyone -- owner wants visible.
assert.equal(presenceOut({ last_seen_at: ago(10) }, "public").visible, true);
assert.equal(presenceOut(
  { last_seen_at: ago(10), presence_visibility: "bogus" },
  "self").visibility, "everyone");

// ---------- Touch throttle + additive columns ----------
let r = await call("GET", "/api/me", { as: "u1" });
assert.equal(r.status, 200);
assert.equal(r.json.presence.online, true);
assert.equal(r.json.presence.visibility, "everyone");
assert.equal(r.json.push.configured, false);
assert.equal(r.json.push.periodicChecksCanStop, false,
  "no Firebase yet: periodic checks must stay");
const firstSeen = sqlite.prepare(
  "SELECT last_seen_at FROM users WHERE id='u1'").get().last_seen_at;
assert.ok(firstSeen, "touch wrote last_seen_at");
const stale = { id: "u1", last_seen_at: ago(30),
  presence_visibility: "everyone" };
await touchUserPresence(env, stale);
assert.equal(sqlite.prepare(
  "SELECT last_seen_at FROM users WHERE id='u1'").get().last_seen_at,
  firstSeen, "throttled: no second write inside 60s");

// ---------- Visibility endpoint + member profile privacy ----------
r = await call("POST", "/api/me/presence", { as: "u3",
  body: { visibility: "nobody" } });
assert.equal(r.status, 200);
assert.equal(r.json.presence.visibility, "nobody");
r = await call("POST", "/api/me/presence", { as: "u3",
  body: { visibility: "friends" } });
assert.equal(r.status, 400);
sqlite.prepare("UPDATE users SET last_seen_at=? WHERE id='u3'")
  .run(ago(30));
r = await call("GET", "/api/users/u3/profile", { as: "u1" });
assert.deepEqual(r.json.profile.presence,
  { online: false, lastSeenAt: null, visible: false });
r = await call("GET", "/api/users/u1/profile", { as: "u2" });
assert.equal(r.json.profile.presence.visible, true);
assert.equal(r.json.profile.presence.online, true);
// Admin user list/detail carry presence (copy data source).
r = await call("GET", "/api/admin/users?category=approved",
  { as: "owner1" });
const hina = r.json.users.find((u) => u.id === "u3");
assert.equal(hina.presence.visibility, "nobody");
assert.equal(hina.presence.online, true, "admin always sees presence");
r = await call("GET", "/api/admin/users/u3", { as: "owner1" });
assert.equal(r.json.user.presence.visibility, "nobody");
// Admin team list carries admin presence.
r = await call("POST", "/api/admin/me/presence", { as: "chatadmin",
  body: { visibility: "admins" } });
assert.equal(r.json.presence.visibility, "admins");

// ---------- Token register / preferences / status gating ----------
const tok = (n) => `fcm-token-${n}-` + "x".repeat(40);
r = await call("POST", "/api/push/register", { as: "u2",
  body: { token: tok("u2") } });
assert.equal(r.status, 200);
assert.equal(r.json.push.tokenRegistered, true);
assert.equal(r.json.push.configured, false);
assert.equal(r.json.push.periodicChecksCanStop, false,
  "token alone is not enough before Firebase setup");
assert.deepEqual(r.json.push.preferences, {
  publicChat: true, adminThread: true, adminAlerts: true,
  approvals: true, updates: true, polls: true,
  pollCreated: true, pollVote: true, pollEnded: true,
  personalMessages: true },
  "all kinds default on");
r = await call("POST", "/api/push/register", { as: "u2",
  body: { token: "short" } });
assert.equal(r.status, 400);
// Waiting member may register (approval notice must reach them).
r = await call("POST", "/api/push/register", { as: "u4",
  body: { token: tok("u4") } });
assert.equal(r.status, 200);
// Reassign: same token registered by u1 moves to u1.
await call("POST", "/api/push/register", { as: "u1",
  body: { token: tok("shared") } });
await call("POST", "/api/push/register", { as: "u2",
  body: { token: tok("shared") } });
assert.equal(sqlite.prepare(
  "SELECT owner_id FROM push_tokens WHERE token=?").get(tok("shared"))
  .owner_id, "u2", "token reassigned to the new account");
// Unregister only own token.
r = await call("POST", "/api/push/unregister", { as: "u1",
  body: { token: tok("shared") } });
assert.equal(r.json.unregistered, false, "cannot remove another's token");
r = await call("POST", "/api/push/preferences", { as: "u2",
  body: { publicChat: false } });
assert.equal(r.json.preferences.publicChat, false);
await call("POST", "/api/push/preferences", { as: "u2",
  body: { publicChat: true } });

// ---------- Dormant client config endpoint ----------
// No client identifiers set: disabled, every field empty, so a
// phone never initialises Firebase.
r = await call("GET", "/api/push/config?app=public");
assert.equal(r.status, 200);
assert.deepEqual(
  { enabled: r.json.enabled, projectId: r.json.projectId,
    apiKey: r.json.apiKey, gcmSenderId: r.json.gcmSenderId,
    applicationId: r.json.applicationId },
  { enabled: false, projectId: "", apiKey: "", gcmSenderId: "",
    applicationId: "" });
r = await call("GET", "/api/push/config?app=admin");
assert.equal(r.json.enabled, false);
r = await call("GET", "/api/push/config?app=bogus");
assert.equal(r.status, 400, "unknown app rejected");
r = await call("GET", "/api/push/config");
assert.equal(r.status, 400, "missing app rejected");
assert.deepEqual(pushClientConfig({}, "public").enabled, false);
assert.throws(() => pushClientConfig({}, "bogus"));

// ---------- Fake Firebase (throwaway key, fake fetch) ----------
const keyPair = await crypto.subtle.generateKey(
  { name: "RSASSA-PKCS1-v1_5", modulusLength: 2048,
    publicExponent: new Uint8Array([1, 0, 1]), hash: "SHA-256" },
  true, ["sign", "verify"]);
const pkcs8 = await crypto.subtle.exportKey("pkcs8", keyPair.privateKey);
const pemBody = Buffer.from(pkcs8).toString("base64")
  .replace(/(.{64})/g, "$1\n");
const fakePem = `-----BEGIN PRIVATE KEY-----\n${pemBody}\n`
  + "-----END PRIVATE KEY-----\n";
const fcmEnv = { ...env,
  FIREBASE_PROJECT_ID: "bcw-test-project",
  FIREBASE_API_KEY: "test-api-key",
  FIREBASE_GCM_SENDER_ID: "1234567890",
  FIREBASE_PUBLIC_APP_ID: "1:123:android:publicapp",
  FIREBASE_ADMIN_APP_ID: "1:123:android:adminapp",
  FIREBASE_CLIENT_EMAIL: "push@bcw-test-project.iam.gserviceaccount.com",
  // Literal \n escapes, as a Worker secret pasted from JSON has.
  FIREBASE_PRIVATE_KEY: fakePem.replace(/\n/g, "\\n") };
assert.equal(fcmConfigured(env), false);
assert.equal(fcmConfigured(fcmEnv), true);
assert.equal(fcmConfigured({ ...fcmEnv, FIREBASE_PRIVATE_KEY: "" }), false);
// Enabled config: per-app applicationId, public identifiers only.
r = await call("GET", "/api/push/config?app=public",
  { useEnv: fcmEnv });
assert.equal(r.json.enabled, true);
assert.equal(r.json.projectId, "bcw-test-project");
assert.equal(r.json.apiKey, "test-api-key");
assert.equal(r.json.gcmSenderId, "1234567890");
assert.equal(r.json.applicationId, "1:123:android:publicapp");
assert.equal(r.json.FIREBASE_PRIVATE_KEY, undefined);
assert.ok(!JSON.stringify(r.json).includes("PRIVATE KEY"),
  "config answer never carries the service-account key");
r = await call("GET", "/api/push/config?app=admin",
  { useEnv: fcmEnv });
assert.equal(r.json.applicationId, "1:123:android:adminapp",
  "admin app gets its own applicationId");
// One missing value keeps that app dormant.
const partialEnv = { ...fcmEnv, FIREBASE_ADMIN_APP_ID: "" };
assert.equal(pushClientConfig(partialEnv, "admin").enabled, false);
assert.equal(pushClientConfig(partialEnv, "public").enabled, true);
// Public identifiers alone must not wake phones before the sender
// service-account secrets are installed in the Worker.
assert.equal(pushClientConfig(
  { ...fcmEnv, FIREBASE_CLIENT_EMAIL: "", FIREBASE_PRIVATE_KEY: "" },
  "public").enabled, false);

const fetchCalls = [];
let fcmBehaviour = () => ({ ok: true, status: 200, json: async () => ({}) });
const fakeFetch = async (url, opts) => {
  fetchCalls.push({ url, opts });
  if (url === "https://oauth2.googleapis.com/token") {
    return { ok: true, status: 200,
      json: async () => ({ access_token: "fake-access",
        expires_in: 3600 }) };
  }
  return fcmBehaviour(url, opts);
};
// Status now allows stopping periodic checks on THIS device only.
let status = await pushStatus(fcmEnv, "user", "u2", "public", tok("u2"));
assert.equal(status.periodicChecksCanStop, true);
assert.equal(status.chatPollingCanStop, true);
assert.equal(status.appOpenCheckRequired, true);
assert.equal(status.chatOpenFetchRequired, true);
status = await pushStatus(fcmEnv, "user", "u2", "public", tok("other"));
assert.equal(status.tokenRegistered, false,
  "another device's token does not count for this device");
assert.equal(status.periodicChecksCanStop, false);

// Sender: JWT claims, data-only payload, grouping fields.
_resetFcmTokenCacheForTests();
fetchCalls.length = 0;
let result = await sendPushToTokens(fcmEnv,
  [{ id: null, token: tok("dest") }], {
    kind: "public_chat", group: "public-chat", target: "public-chat",
    name: "Ahmad Sender", message: "Assalamualaikum",
    title: "Public chat", messageId: "m1", senderId: "u1",
  }, { fetchImpl: fakeFetch });
assert.deepEqual(result, { configured: true, attempted: 1, sent: 1,
  failed: 0, removedInvalid: 0 });
const oauthCall = fetchCalls.find(
  (c) => c.url === "https://oauth2.googleapis.com/token");
const jwt = new URLSearchParams(oauthCall.opts.body).get("assertion");
const claims = JSON.parse(Buffer.from(
  jwt.split(".")[1], "base64url").toString());
assert.equal(claims.iss, fcmEnv.FIREBASE_CLIENT_EMAIL);
assert.equal(claims.scope,
  "https://www.googleapis.com/auth/firebase.messaging");
assert.equal(claims.aud, "https://oauth2.googleapis.com/token");
const sendCall = fetchCalls.find((c) => c.url.includes("messages:send"));
assert.ok(sendCall.url.includes("/projects/bcw-test-project/"));
assert.equal(sendCall.opts.headers.authorization, "Bearer fake-access");
const sentBody = JSON.parse(sendCall.opts.body);
assert.equal(sentBody.message.notification, undefined,
  "data-only so the app builds grouped notifications");
assert.equal(sentBody.message.fid, tok("dest"),
  "stored device id is targeted as FID");
assert.equal(sentBody.message.token, undefined,
  "never targeted as a registration token");
assert.equal(sentBody.message.android.priority, "high");
assert.equal(sentBody.message.data.name, "Ahmad Sender");
assert.equal(sentBody.message.data.message, "Assalamualaikum");
assert.equal(sentBody.message.data.group, "public-chat");
assert.equal(sentBody.message.data.target, "public-chat");
// Body is the message alone; name travels once (owner 2026-12-24).
assert.equal(sentBody.message.data.body, "Assalamualaikum");
// OAuth token cached: second send does not re-exchange.
fetchCalls.length = 0;
await sendPushToTokens(fcmEnv, [{ token: tok("dest2") }],
  { kind: "app_update" }, { fetchImpl: fakeFetch });
assert.equal(fetchCalls.filter(
  (c) => c.url.includes("oauth2")).length, 0, "access token cached");
// Not configured: quiet no-op, no fetch.
fetchCalls.length = 0;
result = await sendPushToTokens(env, [{ token: tok("dest") }],
  { kind: "public_chat" }, { fetchImpl: fakeFetch });
assert.equal(result.configured, false);
assert.equal(fetchCalls.length, 0);

// Invalid token cleanup; payload errors keep the token.
await call("POST", "/api/push/register", { as: "u1",
  body: { token: tok("dead") } });
fcmBehaviour = () => ({ ok: false, status: 404, json: async () => ({
  error: { status: "NOT_FOUND",
    message: "Requested entity was not found.",
    details: [{ errorCode: "UNREGISTERED" }] } }) });
result = await sendPushToTokens(fcmEnv, [{ token: tok("dead") }],
  { kind: "public_chat" }, { fetchImpl: fakeFetch });
assert.equal(result.removedInvalid, 1);
assert.equal(sqlite.prepare(
  "SELECT COUNT(*) AS n FROM push_tokens WHERE token=?")
  .get(tok("dead")).n, 0, "unregistered token deleted");
assert.equal(isInvalidTokenError(400, { error: {
  status: "INVALID_ARGUMENT", message: "bad payload" } }), false);
assert.equal(isInvalidTokenError(400, { error: {
  status: "INVALID_ARGUMENT", message: "Invalid FID" } }), true,
  "dead FID is cleaned up");
assert.equal(isInvalidTokenError(400, { error: {
  status: "INVALID_ARGUMENT",
  message: "data payload too large" } }), false,
  "payload errors never delete a healthy FID");
fcmBehaviour = () => ({ ok: true, status: 200, json: async () => ({}) });

// ---------- Triggers through the router (waitUntil ctx) ----------
// Swap global fetch so router-triggered sends hit the fake.
const realFetch = globalThis.fetch;
globalThis.fetch = fakeFetch;
try {
  // Register recipients: u2 (member), owner + chat admin (admins).
  await call("POST", "/api/admin/push/register", { as: "owner1",
    body: { token: tok("owner") }, useEnv: fcmEnv });
  await call("POST", "/api/admin/push/register", { as: "chatadmin",
    body: { token: tok("chatadmin") }, useEnv: fcmEnv });
  await call("POST", "/api/admin/push/register", { as: "plainadmin",
    body: { token: tok("plainadmin") }, useEnv: fcmEnv });

  const waitUntilPromises = [];
  const ctx = { waitUntil: (p) => waitUntilPromises.push(p) };
  const sentTokens = () => fetchCalls
    .filter((c) => c.url.includes("messages:send"))
    .map((c) => JSON.parse(c.opts.body).message);
  const drain = async () => {
    await Promise.all(waitUntilPromises.splice(0));
  };

  // Public chat: other approved members only, not sender/waiting.
  fetchCalls.length = 0;
  r = await call("POST", "/api/chat/public", { as: "u1",
    body: { body: "Hello everyone" }, useEnv: fcmEnv, ctx });
  assert.equal(r.status, 201);
  assert.equal(r.json.message.presence.visible, true);
  await drain();
  let messages = sentTokens();
  assert.ok(messages.length >= 1);
  assert.ok(messages.every((m) => m.data.kind === "public_chat"));
  assert.ok(!messages.some((m) => m.fid === tok("u4")),
    "waiting member gets no public chat push");
  // Preference off stops public chat push for u2.
  await call("POST", "/api/push/preferences", { as: "u2",
    body: { publicChat: false }, useEnv: fcmEnv });
  fetchCalls.length = 0;
  await call("POST", "/api/chat/public", { as: "u1",
    body: { body: "Second message" }, useEnv: fcmEnv, ctx });
  await drain();
  assert.ok(!sentTokens().some((m) => m.fid === tok("u2")),
    "publicChat preference off respected");
  await call("POST", "/api/push/preferences", { as: "u2",
    body: { publicChat: true }, useEnv: fcmEnv });

  // Hidden author's presence in public chat list.
  sqlite.prepare("UPDATE users SET last_seen_at=? WHERE id='u3'")
    .run(ago(20));
  await call("POST", "/api/chat/public", { as: "u3",
    body: { body: "from hidden" }, useEnv: fcmEnv, ctx });
  await drain();
  r = await call("GET", "/api/chat/public", { as: "u1", useEnv: fcmEnv });
  const hiddenMsg = r.json.messages.find((m) => m.userId === "u3");
  assert.deepEqual(hiddenMsg.presence,
    { online: false, lastSeenAt: null, visible: false });
  r = await call("GET", "/api/admin/chat/public",
    { as: "chatadmin", useEnv: fcmEnv });
  assert.equal(r.json.messages.find((m) => m.userId === "u3")
    .presence.online, true, "admin public chat sees presence");

  // Member -> admin team: chatModeration admins + owner only.
  fetchCalls.length = 0;
  r = await call("POST", "/api/chat/admin-thread", { as: "u2",
    body: { body: "Please help" }, useEnv: fcmEnv, ctx });
  assert.equal(r.status, 201);
  await drain();
  messages = sentTokens();
  assert.ok(messages.some((m) => m.fid === tok("owner")));
  assert.ok(messages.some((m) => m.fid === tok("chatadmin")));
  assert.ok(!messages.some((m) => m.fid === tok("plainadmin")),
    "admin without chatModeration gets no thread push");
  assert.equal(messages[0].data.target, "admin-chat:u2");
  assert.equal(messages[0].data.group, "admin-thread:u2");

  // Admin reply -> member, labelled Admin team (never a name).
  fetchCalls.length = 0;
  r = await call("POST", "/api/admin/chat/threads/u2/reply",
    { as: "chatadmin", body: { body: "We are here" },
      useEnv: fcmEnv, ctx });
  assert.equal(r.status, 201);
  await drain();
  messages = sentTokens();
  assert.ok(messages.some((m) => m.fid === tok("u2")));
  assert.equal(messages.find((m) => m.fid === tok("u2")).data.name,
    "Admin team");

  // Admin threads list carries member presence.
  r = await call("GET", "/api/admin/chat/threads",
    { as: "chatadmin", useEnv: fcmEnv });
  assert.ok(r.json.threads.find((t) => t.userId === "u2").presence);

  // Broadcast: owner only.
  r = await call("POST", "/api/admin/push/broadcast-update",
    { as: "chatadmin", body: { app: "public", version: "9.9.9" },
      useEnv: fcmEnv, ctx });
  assert.equal(r.status, 403, "broadcast is owner-only");
  fetchCalls.length = 0;
  r = await call("POST", "/api/admin/push/broadcast-update",
    { as: "owner1", body: { app: "public", version: "9.9.9" },
      useEnv: fcmEnv, ctx });
  assert.equal(r.status, 200);
  assert.equal(r.json.configured, true);
  assert.ok(r.json.broadcast.public.sent >= 1);
  assert.ok(sentTokens().every((m) => m.data.kind === "app_update"
    && m.data.target === "update"));
  // Without Firebase the broadcast honestly reports not configured.
  r = await call("POST", "/api/admin/push/broadcast-update",
    { as: "owner1", body: { app: "public" }, ctx });
  assert.equal(r.json.configured, false);
  assert.match(r.json.message, /not set up yet/);
} finally {
  globalThis.fetch = realFetch;
}

// Payload helper truncates and stringifies.
const payload = pushDataPayload({ kind: "public_chat", name: "N",
  message: "x".repeat(900) });
assert.equal(payload.message.length, 500);
assert.equal(payload.group, "public_chat");

console.log("presencepush.test.mjs: all checks passed");
