// Live Studio guests + attachment duration/Range integration
// test. Runs the real Worker router (index.js) against a mock
// D1 (node:sqlite). Cloudflare Realtime/TURN HTTP is stubbed;
// the fake secret values below must never appear in any API
// response. No network, no real secrets.
// Run: node src/livestudio.test.mjs   (from backend/)
import { DatabaseSync } from "node:sqlite";
import assert from "node:assert";
import worker from "./index.js";
import { sha256Hex, pakistanDate } from "./util.js";
import {
  FEATURE_DEFAULTS, FEATURE_TESTER_DEFAULTS,
} from "./db.js";
import {
  parseByteRange, cleanAttachDurationMs, attachmentOut,
} from "./attachments.js";
import {
  cleanUsageGuardGb, guestVideoKbps,
  LIVE_STUDIO_GUESTS_FEATURE_KEY,
} from "./livestudio.js";

// ---- Feature defaults: Hidden ordinary, For testers Off ----
assert.equal(LIVE_STUDIO_GUESTS_FEATURE_KEY,
  "live-studio-guests");
assert.equal(FEATURE_DEFAULTS["live-studio-guests"], "hidden");
assert.equal(FEATURE_TESTER_DEFAULTS["live-studio-guests"],
  false);
assert.equal(FEATURE_DEFAULTS["live-studio"], "hidden");

// ---- Guard clamp: always before the shared 1000 GB ----
assert.equal(cleanUsageGuardGb(800), 800);
assert.equal(cleanUsageGuardGb(2000), 950);
assert.equal(cleanUsageGuardGb(-5), 0);
assert.equal(cleanUsageGuardGb("x"), null);
assert.equal(guestVideoKbps(720), 1200);
assert.equal(guestVideoKbps(360), 400);

// ---- Range parsing unit checks ----
assert.deepEqual(parseByteRange("bytes=2-5", 10),
  { start: 2, end: 5 });
assert.deepEqual(parseByteRange("bytes=8-", 10),
  { start: 8, end: 9 });
assert.deepEqual(parseByteRange("bytes=-3", 10),
  { start: 7, end: 9 });
assert.deepEqual(parseByteRange("bytes=0-99", 10),
  { start: 0, end: 9 });
assert.equal(parseByteRange("bytes=10-", 10), "unsatisfiable");
assert.equal(parseByteRange("bytes=abc", 10), null);
assert.equal(parseByteRange("bytes=0-1,3-4", 10), null);
assert.equal(parseByteRange("bytes=5-2", 10), null);
assert.equal(parseByteRange("", 10), null);
assert.equal(cleanAttachDurationMs("65432"), 65432);
assert.equal(cleanAttachDurationMs(""), null);
assert.equal(cleanAttachDurationMs("-1"), null);
assert.equal(cleanAttachDurationMs("99999999999"), null);
assert.equal(attachmentOut({
  attach_kind: "video", attach_name: "c.mp4",
  attach_mime: "video/mp4", attach_size: 10,
  attach_duration_ms: 65432, attach_base64: "x",
}).durationMs, 65432);

// ---- Mock D1 ----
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
  ["u2", "Ordinary Omar"], ["u3", "Guest Three"],
  ["u4", "Guest Four"], ["u5", "Tester Tara"],
  ["u10", "Same Name"], ["u11", "Same Name"],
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

const DB = { prepare: (sql) => new Stmt(sqlite, sql) };
const envNoSfu = { DB, ADMIN_EMAIL: "owner@gmail.com" };
const env = {
  DB, ADMIN_EMAIL: "owner@gmail.com",
  REALTIME_SFU_APP_ID: "app-test-id",
  REALTIME_SFU_SECRET: "sfu-secret-test-value",
  TURN_KEY_ID: "turn-test-id",
  TURN_KEY_SECRET: "turn-secret-test-value",
};

// ---- Stub Cloudflare Realtime + TURN ----
let sfuSeq = 0;
const providerCalls = [];
globalThis.fetch = async (url, opts = {}) => {
  const u = String(url);
  const body = opts.body ? JSON.parse(opts.body) : {};
  providerCalls.push({ url: u, method: opts.method || "GET",
    auth: opts.headers?.authorization || "", body });
  const json = (data) => new Response(JSON.stringify(data), {
    status: 200,
    headers: { "content-type": "application/json" } });
  if (u.endsWith("/sessions/new")) {
    return json({ sessionId: `sfu-session-${++sfuSeq}` });
  }
  if (u.includes("/credentials/generate-ice-servers")) {
    return json({ iceServers: [{
      urls: ["turn:turn.cloudflare.com:3478"],
      username: "turn-user", credential: "turn-cred",
    }] });
  }
  const trackMatch = u.match(/\/sessions\/([^/]+)\/tracks\/new$/);
  if (trackMatch) {
    const own = decodeURIComponent(trackMatch[1]);
    if (body.sessionDescription) {
      return json({
        sessionDescription: { type: "answer", sdp: "v=0 a" },
        tracks: body.tracks.map((t) => ({
          mid: t.mid, trackName: t.trackName, sessionId: own,
        })),
      });
    }
    return json({
      sessionDescription: { type: "offer", sdp: "v=0 o" },
      tracks: body.tracks.map((t, i) => ({
        mid: String(i), trackName: t.trackName,
        sessionId: t.sessionId,
      })),
    });
  }
  if (u.endsWith("/renegotiate")) return json({});
  if (u.endsWith("/tracks/close")) {
    return json({ tracks: (body.tracks || []).map((t) => ({
      mid: t.mid, trackName: "", sessionId: "",
    })) });
  }
  return new Response("{}", { status: 404 });
};

async function call(method, path,
    { as, body, useEnv, headers, rawBody } = {}) {
  const res = await worker.fetch(new Request(
    `https://api.test${path}`, {
      method,
      headers: {
        ...(rawBody !== undefined ? {}
          : { "content-type": "application/json" }),
        ...(as ? { authorization: "Bearer " + tokens[as] } : {}),
        ...(headers || {}),
      },
      ...(rawBody !== undefined ? { body: rawBody }
        : body !== undefined
          ? { body: JSON.stringify(body) } : {}),
    }), useEnv || env, null);
  const text = await res.text();
  let data = {};
  try { data = JSON.parse(text); } catch { /* html */ }
  assert.ok(!text.includes("sfu-secret-test-value"),
    "SFU secret leaked in response " + path);
  assert.ok(!text.includes("turn-secret-test-value"),
    "TURN secret leaked in response " + path);
  return { status: res.status, data, text, headers: res.headers };
}
const sdp = (type) => ({ type, sdp: "v=0 test" });
function setSetting(key, value) {
  sqlite.prepare(`INSERT INTO settings (key,value,updated_at)
    VALUES (?,?,?) ON CONFLICT(key) DO UPDATE
    SET value=excluded.value`)
    .run(key, JSON.stringify(value), now);
}

// Settings deliver the Hidden default.
let r = await call("GET", "/api/settings");
assert.equal(r.data.featureStates["live-studio-guests"],
  "hidden");

// Ordinary member cannot host while Hidden.
r = await call("POST", "/api/live-studio/guests/host/start",
  { as: "u2:user", body: {} });
assert.equal(r.status, 403, JSON.stringify(r.data));
assert.equal(r.data.featureState, "hidden");

// Owner host, SFU not configured: plain setup-needed, names only.
r = await call("POST", "/api/live-studio/guests/host/start",
  { as: "u0:user", body: {}, useEnv: envNoSfu });
assert.equal(r.status, 503, JSON.stringify(r.data));
assert.equal(r.data.error.code, "voice_setup_needed");
assert.deepEqual([...r.data.missingSecrets].sort(), [
  "REALTIME_SFU_APP_ID", "REALTIME_SFU_SECRET",
  "TURN_KEY_ID", "TURN_KEY_SECRET",
]);

// Owner opens session A (caps clamp, guard set by Owner).
r = await call("POST", "/api/live-studio/guests/host/start", {
  as: "u0:user",
  body: { maxGuests: 2, guestVideoAllowed: true,
    guestVideoHeight: 999, usageGuardGb: 900 },
});
assert.equal(r.status, 201, JSON.stringify(r.data));
const A = r.data;
// Only BCW members can be invited: no join code, no link.
assert.equal(A.joinCode, undefined);
assert.equal(A.joinUrl, undefined);
assert.equal(A.guestVideoHeight, 720);
assert.equal(A.usage.guardGb, 900);
assert.equal(A.usage.blocked, false);
assert.equal(A.turnConfigured, true);
assert.ok(A.iceServers[0].urls[0].startsWith("turn:"));

// Second start while fresh: conflict, no second session.
r = await call("POST", "/api/live-studio/guests/host/start",
  { as: "u0:user", body: {} });
assert.equal(r.status, 409);

// No external join route and no guest link route exist.
r = await call("POST", "/api/live-studio/guests/join", {
  as: "u2:user", body: { joinCode: "ABCD-2345" },
});
assert.equal(r.status, 404);
r = await call("GET", "/api/live-studio/guests/link/anything");
assert.equal(r.status, 404);

// Admin-tagged BCW member invited, accepts with camera:
// waiting, inaudible.
r = await call("POST", "/api/live-studio/guests/host/invite", {
  as: "u0:user",
  body: { sessionId: A.sessionId, memberUserId: "u1" },
});
assert.equal(r.status, 201, JSON.stringify(r.data));
const invite1 = r.data.invite;
r = await call("POST",
  "/api/live-studio/guests/invites/accept", {
    as: "u1:user",
    body: { inviteId: invite1.inviteId, camera: true },
  });
assert.equal(r.status, 201, JSON.stringify(r.data));
const g1 = r.data;
assert.equal(g1.state, "waiting");
assert.equal(g1.videoAllowed, true);
assert.equal(g1.videoHeight, 720);
assert.ok(g1.guestToken.length >= 32);

r = await call("POST", "/api/live-studio/guests/guest/state",
  { as: "u1:user", body: { guestToken: g1.guestToken } });
assert.equal(r.data.state, "waiting");
assert.deepEqual(r.data.publishers, []);

// Guest publishes mic+camera while waiting (track disabled on
// the phone; nobody can subscribe yet).
r = await call("POST", "/api/live-studio/guests/rtc/publish", {
  as: "u1:user",
  body: { sessionId: g1.rtcSessionId,
    sessionDescription: sdp("offer"),
    tracks: [{ mid: "0", kind: "guest-mic" },
      { mid: "1", kind: "guest-cam" }] },
});
assert.equal(r.status, 200, JSON.stringify(r.data));
assert.equal(r.data.tracks[0].trackName,
  `guest-mic-${g1.guestId}`);
assert.equal(r.data.sessionDescription.type, "answer");

// Waiting guest cannot subscribe.
r = await call("POST", "/api/live-studio/guests/rtc/subscribe", {
  as: "u1:user",
  body: { sessionId: g1.rtcSessionId,
    tracks: [{ publisherUserId: "u0", kind: "host-mic" }] },
});
assert.equal(r.status, 403);

// Host publishes host-mic; host cannot publish a guest track.
r = await call("POST", "/api/live-studio/guests/rtc/publish", {
  as: "u0:user",
  body: { sessionId: A.rtcSessionId,
    sessionDescription: sdp("offer"),
    tracks: [{ mid: "0", kind: "guest-mic" }] },
});
assert.equal(r.status, 403);
r = await call("POST", "/api/live-studio/guests/rtc/publish", {
  as: "u0:user",
  body: { sessionId: A.rtcSessionId,
    sessionDescription: sdp("offer"),
    tracks: [{ mid: "0", kind: "host-mic" }] },
});
assert.equal(r.status, 200, JSON.stringify(r.data));

// Host state shows the waiting guest with both tracks.
r = await call("POST", "/api/live-studio/guests/host/state",
  { as: "u0:user", body: { sessionId: A.sessionId } });
assert.equal(r.data.guests.length, 1);
assert.equal(r.data.guests[0].state, "waiting");
assert.equal(r.data.guests[0].cameraOn, true);
assert.equal(r.data.guests[0].tracks.length, 2);
assert.equal(r.data.rtc.configured, true);
assert.equal(r.data.rtc.turnConfigured, true);

// Invite ordinary member by name. The invitation itself is
// the authorisation: they can accept the simple guest screen
// even while Live Studio/Guests are Hidden for ordinary
// members (owner decision 2026-12-25).
r = await call("POST", "/api/live-studio/guests/host/invite", {
  as: "u0:user",
  body: { sessionId: A.sessionId, memberName: "Ordinary Omar" },
});
assert.equal(r.status, 201, JSON.stringify(r.data));
const invite2 = r.data.invite;
r = await call("GET", "/api/live-studio/guests/invites/mine",
  { as: "u2:user" });
assert.equal(r.data.invites.length, 1);
assert.equal(r.data.invites[0].hostName, "Owner Person");
r = await call("GET", "/api/chat/summary", { as: "u2:user" });
assert.equal(r.data.guestInvites, 1);
assert.equal(r.data.guestInviteHost, "Owner Person");
r = await call("POST",
  "/api/live-studio/guests/invites/accept", {
    as: "u2:user",
    body: { inviteId: invite2.inviteId, camera: false },
  });
assert.equal(r.status, 201, JSON.stringify(r.data));
const g2 = r.data;
assert.equal(g2.state, "waiting");
assert.equal(g2.programmeName, "Owner Person programme");
// Publishing as the invited guest also works while Hidden.
r = await call("POST", "/api/live-studio/guests/rtc/publish", {
  as: "u2:user",
  body: { sessionId: g2.rtcSessionId,
    sessionDescription: sdp("offer"),
    tracks: [{ mid: "0", kind: "guest-mic" }] },
});
assert.equal(r.status, 200);

// Camera publish refused when joined audio-only.
r = await call("POST", "/api/live-studio/guests/rtc/publish", {
  as: "u2:user",
  body: { sessionId: g2.rtcSessionId,
    sessionDescription: sdp("offer"),
    tracks: [{ mid: "1", kind: "guest-cam" }] },
});
assert.equal(r.status, 403);

// Admit both; a third guest hits the session cap (max 2).
for (const g of [g1, g2]) {
  r = await call("POST", "/api/live-studio/guests/host/admit", {
    as: "u0:user",
    body: { sessionId: A.sessionId, guestId: g.guestId },
  });
  assert.equal(r.status, 200, JSON.stringify(r.data));
  assert.equal(r.data.admitted, true);
}
r = await call("POST", "/api/live-studio/guests/host/invite", {
  as: "u0:user",
  body: { sessionId: A.sessionId, memberUserId: "u3" },
});
assert.equal(r.status, 201);
const invite3 = r.data.invite;
r = await call("POST",
  "/api/live-studio/guests/invites/accept", {
    as: "u3:user",
    body: { inviteId: invite3.inviteId, camera: false },
  });
assert.equal(r.status, 201);
const g3 = r.data;
await call("POST", "/api/live-studio/guests/rtc/publish", {
  as: "u3:user",
  body: { sessionId: g3.rtcSessionId,
    sessionDescription: sdp("offer"),
    tracks: [{ mid: "0", kind: "guest-mic" }] },
});
r = await call("POST", "/api/live-studio/guests/host/admit", {
  as: "u0:user",
  body: { sessionId: A.sessionId, guestId: g3.guestId },
});
assert.equal(r.status, 409);
assert.equal(r.data.error.code, "guest_limit_reached");

// Host subscribes to admitted guest mic+camera; waiting guest
// can never be subscribed.
r = await call("POST", "/api/live-studio/guests/rtc/subscribe", {
  as: "u0:user",
  body: { sessionId: A.rtcSessionId, tracks: [
    { publisherUserId: "u1", kind: "guest-mic" },
    { publisherUserId: "u1", kind: "guest-cam" },
  ] },
});
assert.equal(r.status, 200, JSON.stringify(r.data));
assert.equal(r.data.sessionDescription.type, "offer");
assert.equal(r.data.tracks[1].kind, "guest-cam");
r = await call("POST",
  "/api/live-studio/guests/rtc/renegotiate", {
    as: "u0:user",
    body: { sessionId: A.rtcSessionId,
      sessionDescription: sdp("answer") },
  });
assert.equal(r.status, 200);
r = await call("POST", "/api/live-studio/guests/rtc/subscribe", {
  as: "u0:user",
  body: { sessionId: A.rtcSessionId, tracks: [
    { publisherUserId: "u3", kind: "guest-mic" }] },
});
assert.equal(r.status, 409);

// Admitted guest hears host + other admitted guest.
r = await call("POST", "/api/live-studio/guests/guest/state",
  { as: "u1:user", body: { guestToken: g1.guestToken } });
assert.equal(r.data.state, "admitted");
assert.equal(r.data.publishers.length, 2);
r = await call("POST", "/api/live-studio/guests/rtc/subscribe", {
  as: "u1:user",
  body: { sessionId: g1.rtcSessionId, tracks: [
    { publisherUserId: "u0", kind: "host-mic" },
    { publisherUserId: "u2", kind: "guest-mic" },
  ] },
});
assert.equal(r.status, 200, JSON.stringify(r.data));

// Host mute is stored and delivered to the guest.
r = await call("POST", "/api/live-studio/guests/host/mute", {
  as: "u0:user",
  body: { sessionId: A.sessionId, guestId: g1.guestId,
    muted: true },
});
assert.equal(r.data.muted, true);
r = await call("POST", "/api/live-studio/guests/guest/state",
  { as: "u1:user", body: { guestToken: g1.guestToken } });
assert.equal(r.data.mutedByHost, true);

// Ambiguous invite name, invite by id, decline.
r = await call("POST", "/api/live-studio/guests/host/invite", {
  as: "u0:user",
  body: { sessionId: A.sessionId, memberName: "Same Name" },
});
assert.equal(r.status, 409);
assert.equal(r.data.candidates.length, 2);
r = await call("POST", "/api/live-studio/guests/host/invite", {
  as: "u0:user",
  body: { sessionId: A.sessionId, memberUserId: "u10" },
});
assert.equal(r.status, 201);
const invite10 = r.data.invite;
r = await call("POST",
  "/api/live-studio/guests/invites/decline", {
    as: "u10:user", body: { inviteId: invite10.inviteId },
  });
assert.equal(r.data.declined, true);
r = await call("POST", "/api/live-studio/guests/host/invite", {
  as: "u0:user",
  body: { sessionId: A.sessionId, memberName: "Nobody Here" },
});
assert.equal(r.status, 404);

// Guest token is bound to its account.
r = await call("POST", "/api/live-studio/guests/guest/state",
  { as: "u2:user", body: { guestToken: g1.guestToken } });
assert.equal(r.status, 401);

// Usage accrues from host polls (backdate last accrual).
sqlite.prepare(`UPDATE live_studio_sessions
  SET last_usage_at = ? WHERE id = ?`)
  .run(new Date(Date.now() - 10000).toISOString(), A.sessionId);
r = await call("POST", "/api/live-studio/guests/host/state",
  { as: "u0:user", body: { sessionId: A.sessionId } });
assert.ok(r.data.usage.monthGb > 0,
  "guest usage estimate accrued");
assert.ok(r.data.usage.liveStudioGuestsMonthGb > 0);

// Host removes g2: hard stop; the old invitation cannot be
// accepted again.
r = await call("POST", "/api/live-studio/guests/host/remove", {
  as: "u0:user",
  body: { sessionId: A.sessionId, guestId: g2.guestId },
});
assert.equal(r.data.removed, true);
r = await call("POST", "/api/live-studio/guests/guest/state",
  { as: "u2:user", body: { guestToken: g2.guestToken } });
assert.equal(r.data.state, "removed");
r = await call("POST",
  "/api/live-studio/guests/invites/accept", {
    as: "u2:user",
    body: { inviteId: invite2.inviteId, camera: false },
  });
assert.equal(r.status, 404);

// Shared usage warning + hard guard (Voice Room estimate
// counts toward the same allowance).
sqlite.exec(`CREATE TABLE IF NOT EXISTS
  voice_room_usage_daily (date_pk TEXT, room_id TEXT,
  egress_bytes_estimate REAL)`);
const setVoiceUsageGb = (gb) => {
  sqlite.prepare(`DELETE FROM voice_room_usage_daily`).run();
  sqlite.prepare(`INSERT INTO voice_room_usage_daily
    (date_pk, room_id, egress_bytes_estimate, updated_at)
    VALUES (?, 'main', ?, ?)`).run(pakistanDate(), gb * 1e9, now);
};
setVoiceUsageGb(800); // guard 900, warning from 720
r = await call("POST", "/api/live-studio/guests/usage",
  { as: "u0:user", body: {} });
assert.equal(r.data.usage.warning, true);
assert.equal(r.data.usage.blocked, false);
assert.ok(r.data.usage.voiceRoomMonthGb >= 800);
assert.deepEqual(r.data.rtc.missingSecrets, []);

// End A; at/over guard a NEW session is refused, none created.
r = await call("POST", "/api/live-studio/guests/host/end",
  { as: "u0:user", body: { sessionId: A.sessionId } });
assert.equal(r.data.ended, true);
r = await call("GET", "/api/live-studio/guests/invites/mine",
  { as: "u3:user" });
assert.equal(r.data.invites.length, 0);

setVoiceUsageGb(901);
const sessionsBefore = sqlite.prepare(
  "SELECT COUNT(*) AS n FROM live_studio_sessions").get().n;
r = await call("POST", "/api/live-studio/guests/host/start",
  { as: "u0:user", body: { maxGuests: 3 } });
assert.equal(r.status, 200);
assert.equal(r.data.blocked, true);
assert.equal(r.data.usage.blocked, true);
assert.equal(r.data.sessionId, "");
assert.equal(sqlite.prepare(
  "SELECT COUNT(*) AS n FROM live_studio_sessions").get().n,
  sessionsBefore);

// Non-owner cannot move the guard; Owner can, clamped to 950.
r = await call("POST",
  "/api/live-studio/guests/host/usage-guard",
  { as: "u1:user", body: { usageGuardGb: 950 } });
assert.equal(r.status, 403);
r = await call("POST",
  "/api/live-studio/guests/host/usage-guard",
  { as: "u0:user", body: { usageGuardGb: 2000 } });
assert.equal(r.data.usage.guardGb, 950);
r = await call("POST", "/api/live-studio/guests/host/start",
  { as: "u0:user", body: { maxGuests: 3 } });
assert.equal(r.status, 201, JSON.stringify(r.data));
const B = r.data;
r = await call("POST", "/api/live-studio/guests/host/end",
  { as: "u0:user", body: { sessionId: B.sessionId } });
assert.equal(r.data.ended, true);
setVoiceUsageGb(0);
await call("POST", "/api/live-studio/guests/host/usage-guard",
  { as: "u0:user", body: { usageGuardGb: 800 } });

// Camera cap: at most 2 admitted camera guests.
r = await call("POST", "/api/live-studio/guests/host/start", {
  as: "u0:user",
  body: { maxGuests: 4, guestVideoAllowed: true,
    guestVideoHeight: 360 },
});
assert.equal(r.status, 201);
const C = r.data;
const camGuests = [];
for (const uid of ["u1", "u3", "u4"]) {
  const inv = await call("POST",
    "/api/live-studio/guests/host/invite", {
      as: "u0:user",
      body: { sessionId: C.sessionId, memberUserId: uid },
    });
  assert.equal(inv.status, 201, JSON.stringify(inv.data));
  const jr = await call("POST",
    "/api/live-studio/guests/invites/accept", {
      as: uid + ":user",
      body: { inviteId: inv.data.invite.inviteId,
        camera: true },
    });
  assert.equal(jr.status, 201, JSON.stringify(jr.data));
  camGuests.push(jr.data);
  await call("POST", "/api/live-studio/guests/rtc/publish", {
    as: uid + ":user",
    body: { sessionId: jr.data.rtcSessionId,
      sessionDescription: sdp("offer"),
      tracks: [{ mid: "0", kind: "guest-mic" },
        { mid: "1", kind: "guest-cam" }] },
  });
}
for (const g of camGuests.slice(0, 2)) {
  r = await call("POST", "/api/live-studio/guests/host/admit", {
    as: "u0:user",
    body: { sessionId: C.sessionId, guestId: g.guestId },
  });
  assert.equal(r.status, 200);
}
r = await call("POST", "/api/live-studio/guests/host/admit", {
  as: "u0:user",
  body: { sessionId: C.sessionId,
    guestId: camGuests[2].guestId },
});
assert.equal(r.status, 409);
assert.equal(r.data.error.code, "guest_camera_limit_reached");
await call("POST", "/api/live-studio/guests/host/end",
  { as: "u0:user", body: { sessionId: C.sessionId } });

// For testers Off by default; Owner turning it On lets a
// tester host while ordinary members stay Hidden out.
setSetting("feature_states", { "live-studio-guests": "hidden" });
setSetting("update_testers", ["u5"]);
r = await call("POST", "/api/live-studio/guests/host/start",
  { as: "u5:user", body: {} });
assert.equal(r.status, 403);
setSetting("feature_tester_access",
  { "live-studio-guests": true });
r = await call("POST", "/api/live-studio/guests/host/start",
  { as: "u5:user", body: { usageGuardGb: 950 } });
assert.equal(r.status, 201, JSON.stringify(r.data));
assert.equal(r.data.usage.guardGb, 800,
  "non-owner guard value ignored");
await call("POST", "/api/live-studio/guests/host/end",
  { as: "u5:user", body: { sessionId: r.data.sessionId } });

// Provider calls carried the secret server-side only.
assert.ok(providerCalls.some((c) =>
  c.auth === "Bearer sfu-secret-test-value"));
assert.ok(providerCalls.some((c) =>
  c.auth === "Bearer turn-secret-test-value"));

// ---- Attachment duration + Range (public chat) ----
setSetting("feature_states", {
  "live-studio-guests": "on", "chat-files-public": "on",
  "personal-attach-owner": "on",
});
const mp4 = new Uint8Array(64);
mp4.set([0, 0, 0, 24], 0);
mp4.set([... "ftyp"].map((c) => c.charCodeAt(0)), 4);
for (let i = 8; i < 64; i++) mp4[i] = i;
r = await call("POST", "/api/chat/public/attach", {
  as: "u2:user", rawBody: mp4,
  headers: {
    "content-type": "application/octet-stream",
    "x-bcw-file-name": "clip.mp4",
    "x-bcw-media-duration-ms": "65432",
  },
});
assert.equal(r.status, 201, JSON.stringify(r.data));
assert.equal(r.data.message.attachment.durationMs, 65432);
const msgId = r.data.message.id;
r = await call("GET", "/api/chat/public", { as: "u3:user" });
const listed = r.data.messages.find((m) => m.id === msgId);
assert.equal(listed.attachment.durationMs, 65432);

const dl = (headers) => call("GET",
  `/api/chat/public/messages/${msgId}/attachment`,
  { as: "u3:user", headers });
r = await dl();
assert.equal(r.status, 200);
assert.equal(r.headers.get("accept-ranges"), "bytes");
assert.equal(r.headers.get("content-length"), "64");
r = await dl({ range: "bytes=2-5" });
assert.equal(r.status, 206);
assert.equal(r.headers.get("content-range"), "bytes 2-5/64");
assert.equal(r.headers.get("content-length"), "4");
r = await dl({ range: "bytes=-4" });
assert.equal(r.status, 206);
assert.equal(r.headers.get("content-range"), "bytes 60-63/64");
r = await dl({ range: "bytes=60-" });
assert.equal(r.status, 206);
assert.equal(r.headers.get("content-range"), "bytes 60-63/64");
r = await dl({ range: "bytes=9999-" });
assert.equal(r.status, 416);
assert.equal(r.headers.get("content-range"), "bytes */64");
r = await dl({ range: "bytes=abc" });
assert.equal(r.status, 200);
r = await dl({ range: "bytes=0-1,3-4" });
assert.equal(r.status, 200);

// ---- Attachment duration + Range (personal, to Owner) ----
const mp3 = new Uint8Array(32);
mp3.set([... "ID3"].map((c) => c.charCodeAt(0)), 0);
for (let i = 3; i < 32; i++) mp3[i] = i;
r = await call("POST", "/api/personal/conversations/u0/attach", {
  as: "u2:user", rawBody: mp3,
  headers: {
    "content-type": "application/octet-stream",
    "x-bcw-file-name": "song.mp3",
    "x-bcw-media-duration-ms": "12345",
  },
});
assert.equal(r.status, 201, JSON.stringify(r.data));
assert.equal(r.data.message.attachment.durationMs, 12345);
const pMsgId = r.data.message.id;
r = await call("GET",
  `/api/personal/messages/${pMsgId}/attachment`, {
    as: "u0:user", headers: { range: "bytes=0-9" },
  });
assert.equal(r.status, 206);
assert.equal(r.headers.get("content-range"), "bytes 0-9/32");

console.log("livestudio.test.mjs: all checks passed");
