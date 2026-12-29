// Connect YouTube channel integration test. Runs the real
// Worker router against mock D1; Google OAuth/YouTube HTTP is
// stubbed. Fake secrets/tokens/stream names below must never
// appear in responses except the one-time ingestion stream name
// in prepare (asserted separately and never stored in D1).
import { DatabaseSync } from "node:sqlite";
import assert from "node:assert";
import worker from "./index.js";
import { sha256Hex } from "./util.js";
import {
  YOUTUBE_SCOPE, YOUTUBE_FALLBACK_CATEGORIES, liveCommentsOut,
} from "./youtube.js";

assert.equal(YOUTUBE_SCOPE,
  "https://www.googleapis.com/auth/youtube.force-ssl");
assert.ok(YOUTUBE_FALLBACK_CATEGORIES
  .some((c) => c.id === "24"));

class Stmt {
  constructor(db, sql) {
    this.db = db; this.sql = sql; this.params = [];
  }
  bind(...params) {
    this.params = params.map((v) => v === undefined ? null
      : typeof v === "boolean" ? Number(v) : v);
    return this;
  }
  async all() {
    return { results: this.db.prepare(this.sql)
      .all(...this.params), success: true, meta: {} };
  }
  async first() {
    return this.db.prepare(this.sql).get(...this.params)
      || null;
  }
  async run() {
    const info = this.db.prepare(this.sql).run(...this.params);
    return { success: true,
      meta: { changes: Number(info.changes) } };
  }
}
const sqlite = new DatabaseSync(":memory:");
sqlite.exec(`
CREATE TABLE users (id TEXT PRIMARY KEY, name TEXT, email TEXT,
  whatsapp TEXT, gender TEXT, password_hash TEXT, status TEXT,
  email_verified_at TEXT, approval_requests_blocked INTEGER
  DEFAULT 0, created_at TEXT, updated_at TEXT, device_id TEXT,
  device_name TEXT DEFAULT '', device_company TEXT DEFAULT '',
  os TEXT DEFAULT '', os_version TEXT DEFAULT '',
  app_version TEXT DEFAULT '', language TEXT DEFAULT '',
  search_text TEXT DEFAULT '', last_country TEXT DEFAULT '',
  user_city TEXT DEFAULT '');
CREATE TABLE admins (id TEXT PRIMARY KEY, name TEXT,
  email TEXT UNIQUE, password_hash TEXT,
  recovery_key_hash TEXT, role TEXT,
  status TEXT DEFAULT 'active',
  must_change_password INTEGER DEFAULT 0, created_at TEXT,
  created_by TEXT, last_login_at TEXT, permissions TEXT,
  linked_user_id TEXT, show_admin_tag INTEGER DEFAULT 0,
  identity_confirmed_at TEXT, identity_confirmed_by TEXT);
CREATE TABLE sessions (id TEXT PRIMARY KEY, user_id TEXT,
  role TEXT, token_hash TEXT, user_agent TEXT DEFAULT '',
  created_at TEXT, expires_at TEXT);
CREATE TABLE settings (key TEXT PRIMARY KEY, value TEXT,
  updated_at TEXT);
CREATE TABLE security_events (id TEXT PRIMARY KEY, type TEXT,
  user_id TEXT, ip TEXT, detail TEXT, created_at TEXT);
CREATE TABLE rate_limits (key TEXT, window_start INTEGER,
  count INTEGER, PRIMARY KEY (key, window_start));
CREATE TABLE visits (id TEXT PRIMARY KEY, user_id TEXT,
  device_id TEXT, visit_date_pk TEXT, visited_at TEXT);
CREATE TABLE tool_events (id TEXT PRIMARY KEY, user_id TEXT,
  tool TEXT, action TEXT, created_at TEXT);
`);
const now = new Date().toISOString();
const later = new Date(Date.now() + 86400000).toISOString();
const tokens = {};
async function session(id, role) {
  const token = "tok-" + id + "-" + role;
  sqlite.prepare(`INSERT INTO sessions (id,user_id,role,
    token_hash,created_at,expires_at) VALUES (?,?,?,?,?,?)`)
    .run("s-" + id + "-" + role, id, role,
      await sha256Hex(token), now, later);
  tokens[id + ":" + role] = token;
}
for (const [id, name] of [
  ["u0", "Owner Person"], ["u1", "Admin Member"],
  ["u2", "Ordinary Omar"],
]) {
  sqlite.prepare(`INSERT INTO users (id,name,email,whatsapp,
    gender,password_hash,status,email_verified_at,created_at,
    updated_at) VALUES (?,?,?,?,'male','x','approved',?,?,?)`)
    .run(id, name, `${id}@gmail.com`, "+923000000000",
      now, now, now);
  await session(id, "user");
}
sqlite.prepare(`INSERT INTO admins (id,name,email,password_hash,
  role,status,created_at,permissions,linked_user_id,
  show_admin_tag,identity_confirmed_at) VALUES
  ('a-owner','Owner','owner@gmail.com','x','owner','active',?,
   NULL,'u0',1,?),
  ('a-team','Team','team@gmail.com','x','admin','active',?,
   ?,'u1',1,?)`)
  .run(now, now, now, JSON.stringify({}), now);
await session("a-owner", "admin");
await session("a-team", "admin");

const env = {
  DB: { prepare: (sql) => new Stmt(sqlite, sql) },
  ADMIN_EMAIL: "owner@gmail.com",
  CODE_PEPPER: "test-pepper-for-youtube-encryption",
};

// ---- Stub Google ----
const googleCalls = [];
let streamActive = false;
let tokenExpired = false;
globalThis.fetch = async (url, opts = {}) => {
  const u = String(url);
  const method = opts.method || "GET";
  googleCalls.push({ url: u, method,
    body: String(opts.body || ""),
    auth: opts.headers?.authorization || "" });
  const json = (data, status = 200) => new Response(
    JSON.stringify(data), { status,
      headers: { "content-type": "application/json" } });
  if (u === "https://oauth2.googleapis.com/tokeninfo") {
    const params = new URLSearchParams(String(opts.body || ""));
    const token = params.get("access_token") || "";
    if (token === "fake-access-token-wrong-client") {
      return json({ azp: "999999999999-other.apps.googleusercontent.com",
        aud: "999999999999-other.apps.googleusercontent.com",
        scope: YOUTUBE_SCOPE, expires_in: 3600 });
    }
    if (token === "fake-access-token-wrong-scope") {
      return json({ azp: "123456789012-abcdefghijklmnop.apps.googleusercontent.com",
        aud: "123456789012-abcdefghijklmnop.apps.googleusercontent.com",
        scope: "https://www.googleapis.com/auth/youtube.readonly",
        expires_in: 3600 });
    }
    if (!token.startsWith("fake-access-token") || tokenExpired) {
      return json({ error: "invalid_token" }, 400);
    }
    return json({
      azp: "123456789012-abcdefghijklmnop.apps.googleusercontent.com",
      aud: "123456789012-abcdefghijklmnop.apps.googleusercontent.com",
      scope: YOUTUBE_SCOPE, expires_in: 3600 });
  }
  if (u === "https://oauth2.googleapis.com/revoke") {
    const params = new URLSearchParams(String(opts.body || ""));
    assert.ok((params.get("token") || "")
      .startsWith("fake-access-token"));
    return new Response("", { status: 200 });
  }
  assert.match(opts.headers?.authorization || "",
    /^Bearer fake-access-token/);
  if (u.includes("/channels?")) {
    return json({ items: [{
      id: "UCtestchannel123",
      snippet: { title: "BCW Test Channel",
        customUrl: "@bcwtest" },
      status: { longUploadsStatus: "allowed" },
    }] });
  }
  if (u.includes("/videoCategories?")) {
    return json({ items: [
      { id: "27", snippet: { title: "Education",
        assignable: true } },
      { id: "99", snippet: { title: "Hidden",
        assignable: false } },
    ] });
  }
  if (u.includes("/liveBroadcasts?part=snippet,status,contentDetails")
      && method === "POST") {
    const body = JSON.parse(opts.body);
    assert.equal(body.snippet.title, "BCW Live Test");
    assert.equal(body.snippet.description, "Description here");
    assert.equal(body.snippet.categoryId, "27");
    assert.equal(body.status.privacyStatus, "unlisted");
    assert.equal(body.contentDetails.enableAutoStart, false);
    return json({ id: "broadcast123",
      status: { lifeCycleStatus: "created" } });
  }
  if (u.includes("/liveStreams?part=snippet,cdn,contentDetails")
      && method === "POST") {
    const body = JSON.parse(opts.body);
    assert.equal(body.cdn.ingestionType, "rtmp");
    assert.equal(body.cdn.resolution, "720p");
    assert.equal(body.cdn.frameRate, "30fps");
    assert.equal(body.contentDetails.isReusable, false);
    return json({ id: "stream123", cdn: { ingestionInfo: {
      ingestionAddress: "rtmp://a.rtmp.youtube.com/live2",
      rtmpsIngestionAddress:
        "rtmps://a.rtmps.youtube.com/live2",
      streamName: "fake-ingestion-stream-name",
    } } });
  }
  if (u.includes("/liveBroadcasts/bind?")) {
    assert.ok(u.includes("id=broadcast123"));
    assert.ok(u.includes("streamId=stream123"));
    return json({ id: "broadcast123" });
  }
  if (u.includes("/liveStreams?part=id,status")) {
    return json({ items: [{ id: "stream123",
      status: { streamStatus: streamActive
        ? "active" : "inactive" } }] });
  }
  if (u.includes("/liveBroadcasts/transition?")) {
    if (u.includes("broadcastStatus=live")) {
      return json({ id: "broadcast123",
        status: { lifeCycleStatus: "live" } });
    }
    if (u.includes("broadcastStatus=complete")) {
      return json({ id: "broadcast123",
        status: { lifeCycleStatus: "complete" } });
    }
  }
  if (method === "DELETE") return new Response("", { status: 204 });
  return json({ error: { message: "unexpected " + u } }, 404);
};

async function call(method, path, { as, body } = {}) {
  const res = await worker.fetch(new Request(
    `https://api.test${path}`, {
      method,
      headers: {
        "content-type": "application/json",
        ...(as ? { authorization: "Bearer " + tokens[as] } : {}),
      },
      ...(body !== undefined
        ? { body: JSON.stringify(body) } : {}),
    }), env, null);
  const text = await res.text();
  let data = {};
  try { data = JSON.parse(text); } catch { /* ignore */ }
  for (const secret of [
    "fake-access-token",
    "123456789012-abcdefghijklmnop.apps.googleusercontent.com",
  ]) {
    // Android client ID may appear only in Owner Admin settings,
    // never in member responses; checked separately below.
    if (path.startsWith("/api/admin/youtube-settings")
        && secret.includes("apps.googleusercontent.com")) continue;
    assert.ok(!text.includes(secret),
      secret + " leaked in " + path + ": " + text);
  }
  return { status: res.status, data, text };
}

// Ordinary member is behind Hidden Live Studio.
let r = await call("GET", "/api/live-studio/youtube/status",
  { as: "u2:user" });
assert.equal(r.status, 403, JSON.stringify(r.data));
assert.equal(r.data.featureState, "hidden");

// Team admin cannot read/save Owner YouTube settings.
r = await call("GET", "/api/admin/youtube-settings",
  { as: "a-team:admin" });
assert.equal(r.status, 403, JSON.stringify(r.data));

// Owner status before setup: not configured, no secret.
r = await call("GET", "/api/admin/youtube-settings",
  { as: "a-owner:admin" });
assert.equal(r.status, 200, JSON.stringify(r.data));
assert.equal(r.data.youtube.configured, false);
assert.equal(r.data.youtube.mode, "testing");

// Owner saves Testing config: Android client ID only, no secret.
r = await call("POST", "/api/admin/youtube-settings", {
  as: "a-owner:admin",
  body: {
    mode: "testing",
    androidClientId:
      "123456789012-abcdefghijklmnop.apps.googleusercontent.com",
  },
});
assert.equal(r.status, 200, JSON.stringify(r.data));
assert.equal(r.data.youtube.configured, true);
assert.equal(r.data.youtube.androidClientId,
  "123456789012-abcdefghijklmnop.apps.googleusercontent.com");
assert.ok(!("secretSaved" in r.data.youtube));
assert.ok(!("webClientId" in r.data.youtube));
assert.equal(sqlite.prepare(
  "SELECT COUNT(*) AS n FROM settings WHERE key LIKE '%secret%'")
  .get().n, 0);

// Saving mode alone preserves Android client ID.
r = await call("POST", "/api/admin/youtube-settings", {
  as: "a-owner:admin",
  body: { mode: "testing" },
});
assert.equal(r.status, 200, JSON.stringify(r.data));
assert.equal(r.data.youtube.configured, true);

// Owner member status does not expose Android client ID.
r = await call("GET", "/api/live-studio/youtube/status",
  { as: "u0:user" });
assert.equal(r.status, 200, JSON.stringify(r.data));
assert.equal(r.data.configured, true);
assert.equal(r.data.mode, "testing");
assert.match(r.data.testingWarning, /100 test users/);
assert.match(r.data.testingWarning, /does not free a slot/);
assert.equal(r.data.connection, null);

// Wrong-client and wrong-scope tokens are rejected.
r = await call("POST", "/api/live-studio/youtube/connect", {
  as: "u0:user",
  body: { accessToken: "fake-access-token-wrong-client" },
});
assert.equal(r.status, 403, JSON.stringify(r.data));
assert.equal(r.data.error.code, "youtube_client_mismatch");
r = await call("POST", "/api/live-studio/youtube/connect", {
  as: "u0:user",
  body: { accessToken: "fake-access-token-wrong-scope" },
});
assert.equal(r.status, 403, JSON.stringify(r.data));
assert.equal(r.data.error.code, "youtube_scope_missing");

// Connect: channel stored, short-lived access token encrypted only.
r = await call("POST", "/api/live-studio/youtube/connect", {
  as: "u0:user", body: { accessToken: "fake-access-token-1" },
});
assert.equal(r.status, 200, JSON.stringify(r.data));
assert.equal(r.data.connection.channelId, "UCtestchannel123");
assert.equal(r.data.connection.channelTitle, "BCW Test Channel");
assert.ok(r.data.connection.testingExpiresAtApprox);
const connRow = sqlite.prepare(
  "SELECT * FROM youtube_connections WHERE user_id = 'u0'")
  .get();
assert.ok(connRow.access_token_encrypted.includes("AES-GCM"));
assert.ok(!connRow.access_token_encrypted
  .includes("fake-access-token"));
assert.ok(connRow.access_token_expires_at > now);

// Categories: assignable only.
r = await call("GET",
  "/api/live-studio/youtube/categories?regionCode=PK",
  { as: "u0:user" });
assert.equal(r.status, 200, JSON.stringify(r.data));
assert.deepEqual(r.data.categories,
  [{ id: "27", title: "Education" }]);

// Prepare creates/binds; ingestion returned once, not stored.
r = await call("POST",
  "/api/live-studio/youtube/broadcasts/prepare", {
    as: "u0:user",
    body: {
      destinationId: "dest1",
      channelId: "UCtestchannel123",
      title: "BCW Live Test",
      description: "Description here",
      privacy: "unlisted",
      categoryId: "27",
      width: 1280, height: 720, fps: 30,
      accessToken: "fake-access-token-2",
    },
  });
assert.equal(r.status, 200, JSON.stringify(r.data));
assert.equal(r.data.broadcastId, "broadcast123");
assert.equal(r.data.ingestionAddress,
  "rtmps://a.rtmps.youtube.com/live2");
assert.equal(r.data.streamName, "fake-ingestion-stream-name");
const broadcastRow = sqlite.prepare(
  "SELECT * FROM youtube_broadcasts WHERE broadcast_id = ?")
  .get("broadcast123");
assert.ok(!JSON.stringify(broadcastRow)
  .includes("fake-ingestion-stream-name"));

// Start before encoder active: retryable.
r = await call("POST",
  "/api/live-studio/youtube/broadcasts/start", {
    as: "u0:user", body: { broadcastId: "broadcast123",
      accessToken: "fake-access-token-3" },
  });
assert.equal(r.status, 409, JSON.stringify(r.data));
assert.equal(r.data.retryable, true);

// Start when active, then stop/complete. Next stream can reuse
// the same connection/settings (prepare again is allowed by
// design; the stub returns the same IDs here).
streamActive = true;
r = await call("POST",
  "/api/live-studio/youtube/broadcasts/start", {
    as: "u0:user", body: { broadcastId: "broadcast123",
      accessToken: "fake-access-token-4" },
  });
assert.equal(r.status, 200, JSON.stringify(r.data));
assert.equal(r.data.status, "live");
r = await call("POST",
  "/api/live-studio/youtube/broadcasts/stop", {
    as: "u0:user", body: { broadcastId: "broadcast123",
      accessToken: "fake-access-token-5" },
  });
assert.equal(r.status, 200, JSON.stringify(r.data));
assert.equal(r.data.status, "complete");

// Another member cannot stop Owner's broadcast (also gated).
r = await call("POST",
  "/api/live-studio/youtube/broadcasts/stop", {
    as: "u2:user", body: { broadcastId: "broadcast123" },
  });
assert.equal(r.status, 403, JSON.stringify(r.data));

// Mode switch to Production: same endpoints, connection kept.
r = await call("POST", "/api/admin/youtube-settings", {
  as: "a-owner:admin", body: { mode: "production" },
});
assert.equal(r.status, 200, JSON.stringify(r.data));
assert.equal(r.data.youtube.mode, "production");
r = await call("GET", "/api/live-studio/youtube/status",
  { as: "u0:user" });
assert.equal(r.data.mode, "production");
assert.equal(r.data.connection.channelId, "UCtestchannel123");

// Expired stored/supplied token gives clear reconnect message.
tokenExpired = true;
r = await call("POST",
  "/api/live-studio/youtube/broadcasts/prepare", {
    as: "u0:user",
    body: { title: "Again", privacy: "public",
      accessToken: "fake-access-token-old" },
  });
assert.equal(r.status, 401, JSON.stringify(r.data));
assert.match(r.data.message, /Reconnect YouTube channel/);
tokenExpired = false;

// Disconnect revokes and deletes local connection.
r = await call("POST", "/api/live-studio/youtube/disconnect", {
  as: "u0:user", body: {},
});
assert.equal(r.status, 200, JSON.stringify(r.data));
assert.equal(sqlite.prepare(
  "SELECT COUNT(*) AS n FROM youtube_connections").get().n, 0);
assert.ok(googleCalls.some((c) =>
  c.url === "https://oauth2.googleapis.com/revoke"));

// Live comments: oldest first (newest appends at the bottom),
// empty messages dropped, polling never faster than 5 seconds.
const commentsOut = liveCommentsOut({
  nextPageToken: "tok2", pollingIntervalMillis: 1000,
  items: [
    { id: "c2", snippet: { displayMessage: "second",
        publishedAt: "2026-12-29T10:00:02Z" },
      authorDetails: { displayName: "B" } },
    { id: "c1", snippet: { displayMessage: "first",
        publishedAt: "2026-12-29T10:00:01Z" },
      authorDetails: { displayName: "A" } },
    { id: "c3", snippet: { displayMessage: "",
        publishedAt: "2026-12-29T10:00:03Z" },
      authorDetails: { displayName: "C" } },
  ],
});
assert.deepEqual(commentsOut.comments.map((c) => c.id),
  ["c1", "c2"]);
assert.equal(commentsOut.nextPageToken, "tok2");
assert.equal(commentsOut.pollingIntervalMillis, 5000);

console.log("youtube.test.mjs: all checks passed");
