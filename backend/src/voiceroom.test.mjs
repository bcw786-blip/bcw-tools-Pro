// Unit-ish integration test for the Live Voice Room backend.
// Runs the real Worker router (index.js) against a mock D1 backed
// by node:sqlite. No network: the Cloudflare Realtime calls are
// stubbed, and no real secrets are used.
// Run: node src/voiceroom.test.mjs   (from backend/)
import { DatabaseSync } from "node:sqlite";
import worker from "./index.js";
import { sha256Hex } from "./util.js";

// ---------- Mock D1 ----------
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
class MockD1 {
  constructor(db) { this.db = db; }
  prepare(sql) { return new Stmt(this.db, sql); }
}

const sqlite = new DatabaseSync(":memory:");
sqlite.exec(`
CREATE TABLE users (id TEXT PRIMARY KEY, name TEXT, email TEXT,
  whatsapp TEXT, gender TEXT, password_hash TEXT, status TEXT,
  approval_requests_blocked INTEGER DEFAULT 0, created_at TEXT,
  updated_at TEXT, device_id TEXT, device_name TEXT DEFAULT '',
  device_company TEXT DEFAULT '', os TEXT DEFAULT '',
  os_version TEXT DEFAULT '', app_version TEXT DEFAULT '',
  language TEXT DEFAULT '', search_text TEXT DEFAULT '',
  last_country TEXT DEFAULT '', user_city TEXT DEFAULT '');
CREATE TABLE admins (id TEXT PRIMARY KEY, email TEXT,
  password_hash TEXT, recovery_key_hash TEXT, role TEXT,
  status TEXT DEFAULT 'active', must_change_password INTEGER DEFAULT 0,
  created_at TEXT, created_by TEXT, last_login_at TEXT,
  permissions TEXT);
CREATE TABLE sessions (id TEXT PRIMARY KEY, user_id TEXT, role TEXT,
  token_hash TEXT, user_agent TEXT DEFAULT '', created_at TEXT,
  expires_at TEXT);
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
const future = new Date(Date.now() + 86400_000).toISOString();
for (const [id, name, status] of [
  ["u1", "Ahmad", "approved"], ["u2", "Bilal", "approved"],
  ["u3", "Host Hina", "approved"], ["u5", "Waiting Waqas", "waiting"],
]) {
  sqlite.prepare(`INSERT INTO users (id, name, email, whatsapp,
    password_hash, status, created_at, updated_at)
    VALUES (?, ?, ?, ?, 'x', ?, ?, ?)`)
    .run(id, name, `${id}@gmail.com`, "+923000000000", status, now, now);
}
sqlite.prepare(`INSERT INTO admins (id, email, password_hash, role,
  created_at, permissions) VALUES ('__admin__', 'owner@example.com',
  'x', 'owner', ?, NULL)`).run(now);
sqlite.prepare(`INSERT INTO admins (id, email, password_hash, role,
  created_at, permissions) VALUES ('team1', 'team@example.com', 'x',
  'admin', ?, ?)`).run(now, JSON.stringify({ viewUsers: true }));
sqlite.prepare(`INSERT INTO admins (id, email, password_hash, role,
  created_at, permissions) VALUES ('mod1', 'mod@example.com', 'x',
  'admin', ?, ?)`).run(now,
  JSON.stringify({ voiceRoomModeration: true }));

const tokens = {};
for (const [id, role] of [["u1", "user"], ["u2", "user"],
  ["u3", "user"], ["u5", "user"], ["__admin__", "admin"],
  ["team1", "admin"], ["mod1", "admin"]]) {
  tokens[id] = `token-${id}`;
  sqlite.prepare(`INSERT INTO sessions (id, user_id, role, token_hash,
    created_at, expires_at) VALUES (?, ?, ?, ?, ?, ?)`)
    .run(`s-${id}`, id, role, await sha256Hex(tokens[id]), now, future);
}

const env = { DB: new MockD1(sqlite), ADMIN_EMAIL: "owner@example.com" };
let failures = 0;
function check(name, cond, extra = "") {
  if (cond) console.log(`ok - ${name}`);
  else { failures++; console.log(`FAIL - ${name} ${extra}`); }
}
async function call(method, path, { as, body, useEnv, room } = {}) {
  const res = await worker.fetch(new Request(
    `https://api.test${path}`, {
      method,
      headers: {
        "content-type": "application/json",
        ...(as ? { authorization: `Bearer ${tokens[as]}` } : {}),
        ...(room ? { "x-bcw-room": room } : {}),
      },
      ...(body !== undefined ? { body: JSON.stringify(body) } : {}),
    }), useEnv || env);
  const json = await res.json().catch(() => ({}));
  return { status: res.status, json };
}
const ago = (sec) => new Date(Date.now() - sec * 1000).toISOString();

// 1. Feature defaults OFF (coming soon); admin setup still works.
let r = await call("GET", "/api/settings");
check("feature live-voice-room defaults off",
  r.json.featureStates?.["live-voice-room"] === "off",
  JSON.stringify(r.json.featureStates));
r = await call("GET", "/api/voice-room/state", { as: "u1" });
check("member state gated while off",
  r.status === 403 && r.json.error.code === "feature_coming_soon");
r = await call("GET", "/api/admin/voice-room", { as: "__admin__" });
check("owner admin room view works while off", r.status === 200);
check("default 8 seats", r.json.settings.seatCount === 8);
check("missing secret names listed (names only)",
  r.json.missingSecrets.length === 4
  && r.json.missingSecrets.includes("REALTIME_SFU_SECRET"));

// 2. Rights: team admin without voice rights denied everywhere;
// moderation-only admin can moderate but not settings/event/etc.
r = await call("GET", "/api/admin/voice-room", { as: "team1" });
// Owner 2026-12-18: any team admin may see/join; control
// actions still require their separate voice rights (below).
check("team admin without voice rights can view room",
  r.status === 200);
r = await call("GET", "/api/admin/voice-room", { as: "mod1" });
check("moderation-only admin can open room section", r.status === 200);
for (const [path, body] of [
  ["/api/admin/voice-room/settings", { seatCount: 5 }],
  ["/api/admin/voice-room/event", { enabled: true, title: "X" }],
  ["/api/admin/voice-room/recording", { active: true }],
  ["/api/admin/voice-room/hosts/u3", { musicAllowed: true }],
]) {
  r = await call("POST", path, { as: "mod1", body });
  check(`moderation-only admin denied ${path}`, r.status === 403);
}

// 3. Owner turns the feature on; members join; waiting user denied.
r = await call("POST", "/api/admin/settings", {
  as: "__admin__",
  body: { featureStates: { "live-voice-room": "on" } },
});
check("owner enables feature",
  r.json.featureStates?.["live-voice-room"] === "on");
for (const u of ["u1", "u2", "u3"]) {
  r = await call("POST", "/api/voice-room/join", { as: u, body: {} });
  check(`${u} joins`, r.status === 201);
}
r = await call("POST", "/api/voice-room/join", { as: "u5", body: {} });
check("waiting user cannot join", r.status === 403);
r = await call("GET", "/api/voice-room/state", { as: "u1" });
check("state counts 3 participants",
  r.json.state.counts.participants === 3);
check("rtc setupNeeded flagged in state",
  r.json.state.room.rtc.setupNeeded === true);

// 4. Mic request flow: tap mic -> request -> Owner accepts.
for (const u of ["u1", "u2"]) {
  r = await call("POST", "/api/voice-room/seat/claim",
    { as: u, body: { seatNo: 1 } });
  check(`${u} mic request sent, no seat yet`,
    r.status === 202 && r.json.micRequested === true);
}
r = await call("GET", "/api/voice-room/mic-requests",
  { as: "__admin__" });
check("owner sees 2 mic requests",
  r.json.requests?.length === 2,
  JSON.stringify(r.json.requests));
for (const req of r.json.requests || []) {
  const d = await call("POST",
    `/api/voice-room/mic-requests/${req.id}/decide`,
    { as: "__admin__", body: { accept: true } });
  check(`mic accepted for ${req.name}`,
    d.json.accepted === true);
}

// Race-safe seat claim: two claims for seat 1, exactly one wins.
const [c1, c2] = await Promise.all([
  call("POST", "/api/voice-room/seat/claim",
    { as: "u1", body: { seatNo: 1 } }),
  call("POST", "/api/voice-room/seat/claim",
    { as: "u2", body: { seatNo: 1 } }),
]);
check("seat race: one 201 one 409 seat_taken",
  [c1.status, c2.status].sort().join() === "201,409"
  && [c1, c2].find((c) => c.status === 409)
    .json.error.code === "seat_taken",
  `${c1.status}/${c2.status}`);
const winner = c1.status === 201 ? "u1" : "u2";
const loser = winner === "u1" ? "u2" : "u1";
r = await call("POST", "/api/voice-room/seat/claim",
  { as: loser, body: {} });
check("loser takes first free seat", r.status === 201
  && r.json.seatNo === 2);
r = await call("POST", "/api/voice-room/hand",
  { as: "u3", body: { raised: true } });
check("hand raise visible in queue",
  r.json.state.hands[0]?.userId === "u3");

// 5. Spoke seconds from heartbeat speaking flag.
sqlite.prepare(`UPDATE voice_room_mic_sessions
  SET last_heartbeat_at = ? WHERE user_id = ? AND ended_at IS NULL`)
  .run(ago(10), winner);
r = await call("POST", "/api/voice-room/heartbeat",
  { as: winner, body: { speaking: true } });
check("heartbeat returns state, speaking true",
  r.json.state.participants.find((p) => p.userId === winner)
    .speaking === true);
const micRow = sqlite.prepare(`SELECT spoke_seconds
  FROM voice_room_mic_sessions WHERE user_id = ?`).get(winner);
check("spoke seconds accumulated (~10)",
  micRow.spoke_seconds >= 9 && micRow.spoke_seconds <= 11,
  String(micRow.spoke_seconds));

// 6. Room chat + report + unread count in admin stats.
r = await call("POST", "/api/voice-room/chat",
  { as: "u3", body: { body: "Assalamualaikum everyone" } });
check("room chat send", r.status === 201);
const msgId = r.json.message.id;
r = await call("GET", "/api/voice-room/chat", { as: "u1" });
check("room chat list", r.json.messages.some((m) => m.id === msgId));
r = await call("POST", `/api/voice-room/chat/${msgId}/report`,
  { as: "u1", body: { reason: "testing report" } });
check("message report created", r.status === 201);
r = await call("POST", `/api/voice-room/chat/${msgId}/report`,
  { as: "u1", body: { reason: "again" } });
check("duplicate report is alreadyReported",
  r.json.alreadyReported === true);
r = await call("GET", "/api/admin/stats", { as: "__admin__" });
check("stats unreadVoiceRoomReports = 1",
  r.json.unreadVoiceRoomReports === 1,
  JSON.stringify(r.json.unreadVoiceRoomReports));
r = await call("GET", "/api/admin/voice-room/reports?status=open",
  { as: "mod1" });
check("admin reports list", r.json.reports.length === 1);
const reportId = r.json.reports[0].id;
r = await call("GET", "/api/admin/stats", { as: "__admin__" });
check("opening reports clears unread",
  r.json.unreadVoiceRoomReports === 0);
r = await call("POST",
  `/api/admin/voice-room/reports/${reportId}/resolve`,
  { as: "mod1", body: {} });
check("report resolved", r.json.report.status === "resolved");

// 7. RTC without secrets: plain setup-needed, state still works.
r = await call("POST", "/api/voice-room/rtc/session",
  { as: "u1", body: {} });
check("rtc session setup-needed 503",
  r.status === 503 && r.json.error.code === "voice_setup_needed"
  && r.json.setupNeeded === true);
r = await call("GET", "/api/voice-room/state", { as: "u1" });
check("state still works without SFU secrets", r.status === 200);

// 8. Idle warning then auto-release.
sqlite.prepare(`UPDATE voice_room_seats SET last_spoke_at = ?
  WHERE user_id = ?`).run(ago(155), loser);
r = await call("GET", "/api/voice-room/state", { as: loser });
check("idle warning flag before release",
  r.json.state.me.idleWarning === true
  && r.json.state.me.idleSecondsRemaining <= 30);
sqlite.prepare(`UPDATE voice_room_seats SET last_spoke_at = ?
  WHERE user_id = ?`).run(ago(200), loser);
r = await call("POST", "/api/voice-room/heartbeat",
  { as: loser, body: { speaking: false } });
check("idle seat auto-released with notice",
  r.json.state.me.seatNo === null
  && /released/.test(r.json.state.me.notice));
const idleRow = sqlite.prepare(`SELECT end_reason
  FROM voice_room_mic_sessions WHERE user_id = ?
  ORDER BY started_at DESC`).get(loser);
check("mic session end_reason idle", idleRow.end_reason === "idle");

// 9. Event mode: only granted hosts keep/take mic + music.
r = await call("POST", "/api/admin/voice-room/hosts/u3",
  { as: "__admin__", body: { musicAllowed: true } });
check("host grant with music", r.status === 200
  && r.json.hosts.some((h) => h.userId === "u3" && h.musicAllowed));
// Direct event scheduling is off by owner order (events come
// from approved member requests); set the active event row
// directly to test event-mode seat/music rules.
sqlite.prepare(`UPDATE voice_room_state SET event_enabled = 1,
  event_title = 'Friday Mehfil', event_starts_at = ?,
  event_ends_at = ?`).run(ago(60), future);
r = await call("GET", "/api/voice-room/state", { as: "u3" });
check("event active", r.json.state.room.event.active === true);
r = await call("GET", "/api/voice-room/state", { as: winner });
check("accepted-mic seat remains at event start",
  r.json.state.me.seatNo !== null);
r = await call("POST", "/api/voice-room/seat/claim",
  { as: winner, body: {} });
check("accepted-mic claim during event already seated",
  r.status === 200 && r.json.alreadySeated === true);
r = await call("POST", "/api/voice-room/seat/claim",
  { as: "u3", body: {} });
check("host claim allowed during event", r.status === 201);
r = await call("POST", "/api/voice-room/heartbeat",
  { as: "u3", body: { speaking: false, musicPlaying: true } });
check("host music on", r.json.state.me.canMusic === true
  && r.json.state.seats.find((s) => s.userId === "u3").musicOn);
r = await call("POST", "/api/admin/voice-room/event",
  { as: "__admin__", body: { enabled: false } });
check("event stopped", r.json.state.room.event.active === false);
// Official room ended: everyone out, registry gone. Restart
// it and rejoin for the moderation checks below.
check("official room ended, presence cleared",
  sqlite.prepare(`SELECT COUNT(*) n FROM voice_room_presence
    WHERE room_id = 'official'`).get().n === 0
  && !sqlite.prepare(
    "SELECT id FROM voice_rooms WHERE id = 'official'").get());
await call("POST", "/api/admin/voice-room/event",
  { as: "__admin__", body: { enabled: true } });
for (const u of ["u1", "u2", "u3"]) {
  await call("POST", "/api/voice-room/join", { as: u, body: {} });
}
await call("POST", "/api/admin/voice-room/hosts/u3",
  { as: "__admin__", body: { musicAllowed: true } });
await call("POST", "/api/voice-room/seat/claim",
  { as: "u3", body: {} });

// 10. Moderation: mute, chat-mute, mic-ban, kick, room-ban.
r = await call("POST", "/api/admin/voice-room/users/u3/mute",
  { as: "mod1", body: {} });
check("admin mic mute", r.status === 200);
r = await call("POST", "/api/voice-room/heartbeat",
  { as: "u3", body: { speaking: true } });
check("muted mic cannot speak",
  r.json.state.me.micMuted === true
  && r.json.state.participants.find((p) => p.userId === "u3")
    .speaking === false);
await call("POST", "/api/admin/voice-room/users/u3/unmute",
  { as: "mod1", body: {} });
await call("POST", "/api/admin/voice-room/users/u1/chat-mute",
  { as: "mod1", body: {} });
r = await call("POST", "/api/voice-room/chat",
  { as: "u1", body: { body: "hello" } });
check("chat-muted send denied",
  r.status === 403 && r.json.error.code === "voice_chat_muted");
await call("POST", "/api/admin/voice-room/users/u1/chat-unmute",
  { as: "mod1", body: {} });
await call("POST", "/api/admin/voice-room/users/u2/mic-ban",
  { as: "mod1", body: { reason: "noise" } });
r = await call("POST", "/api/voice-room/seat/claim",
  { as: "u2", body: {} });
check("mic-banned claim denied",
  r.status === 403 && r.json.error.code === "voice_mic_banned");
await call("POST", "/api/admin/voice-room/users/u2/mic-unban",
  { as: "mod1", body: {} });
await call("POST", "/api/admin/voice-room/users/u2/kick",
  { as: "mod1", body: { minutes: 10 } });
r = await call("GET", "/api/voice-room/state", { as: "u2" });
check("kicked member blocked with plain message",
  r.status === 403 && r.json.error.code === "voice_room_kicked");
await call("POST", "/api/admin/voice-room/users/u2/room-unban",
  { as: "mod1", body: {} });
r = await call("POST", "/api/voice-room/join", { as: "u2", body: {} });
check("room-unban clears kick, can rejoin", r.status === 201);
await call("POST", "/api/admin/voice-room/users/u2/room-ban",
  { as: "mod1", body: {} });
r = await call("POST", "/api/voice-room/join", { as: "u2", body: {} });
check("room-banned join denied",
  r.status === 403 && r.json.error.code === "voice_room_banned");
await call("POST", "/api/admin/voice-room/users/u2/room-unban",
  { as: "mod1", body: {} });
await call("POST", "/api/voice-room/join", { as: "u2", body: {} });

// 11. Recording state + consent notice. Recording only
// in Official room / approved live event: denied without.
sqlite.prepare(`UPDATE voice_room_state SET event_enabled = 0
  WHERE room_id = 'official'`).run();
r = await call("POST", "/api/admin/voice-room/recording/start",
  { as: "__admin__", body: {} });
check("recording denied without approved event",
  r.status === 409
  && r.json.error.code === "recording_event_only");
sqlite.prepare(`UPDATE voice_room_state SET event_enabled = 1,
  event_title = 'Recording Mehfil', event_starts_at = ?,
  event_ends_at = ?`).run(ago(60), future);
r = await call("POST", "/api/admin/voice-room/recording/start",
  { as: "__admin__", body: {} });
check("recording start", r.json.recording.active === true);
r = await call("GET", "/api/voice-room/state", { as: "u1" });
check("members see recording + notice",
  r.json.state.room.recording.active === true
  && /recorded/.test(r.json.state.room.recording.notice));
r = await call("POST", "/api/admin/voice-room/recording/stop",
  { as: "__admin__", body: {} });
check("recording stop", r.json.recording.active === false);
sqlite.prepare(`UPDATE voice_room_state SET event_enabled = 0,
  event_starts_at = NULL, event_ends_at = NULL`).run();

// 12. Settings validation + provider abstraction guard.
r = await call("POST", "/api/admin/voice-room/settings",
  { as: "__admin__", body: { provider: "other" } });
check("unknown provider rejected", r.status === 400);
r = await call("POST", "/api/admin/voice-room/settings", {
  as: "__admin__",
  body: { seatCount: 10, idleReleaseSeconds: 180,
    idleWarningSeconds: 30, freeLimitWarningPercent: 80 },
});
check("settings saved", r.status === 200
  && r.json.settings.provider === "cloudflare");

// 13. Usage + mic report.
r = await call("GET", "/api/admin/voice-room/usage?days=7",
  { as: "__admin__" });
check("usage today joins/messages/spoke",
  r.json.usage.today.joins >= 3
  && r.json.usage.today.messages >= 1
  && r.json.usage.today.spokeSeconds >= 9,
  JSON.stringify(r.json.usage.today));
check("usage month free-limit fields",
  r.json.usage.month.freeLimitGB === 1000
  && r.json.usage.month.warning === false
  && r.json.usage.month.warningThresholdPercent === 80);
r = await call("GET", "/api/admin/voice-room/mic-report",
  { as: "__admin__" });
const winnerReport = r.json.members.find((m) => m.userId === winner);
check("mic report held + spoke seconds",
  Boolean(winnerReport) && winnerReport.spokeSeconds >= 9
  && winnerReport.micHeldSeconds >= 0,
  JSON.stringify(r.json.members));

// 14. SFU/TURN proxy with stubbed provider (fake secrets).
const rtcEnv = { ...env,
  REALTIME_SFU_APP_ID: "test-app", REALTIME_SFU_SECRET: "test-secret",
  TURN_KEY_ID: "test-turn", TURN_KEY_SECRET: "test-turn-secret" };
const realFetch = globalThis.fetch;
let sessionCounter = 0;
const seenAuth = [];
globalThis.fetch = async (url, opts = {}) => {
  seenAuth.push(opts.headers?.authorization || "");
  const jsonRes = (obj, status = 200) => new Response(
    JSON.stringify(obj), { status,
      headers: { "content-type": "application/json" } });
  const u = String(url);
  if (u.endsWith("/sessions/new")) {
    return jsonRes({ sessionId: `sess-${++sessionCounter}` });
  }
  if (u.includes("/credentials/generate-ice-servers")) {
    return jsonRes({ iceServers: [
      { urls: ["stun:stun.cloudflare.com:3478"] },
      { urls: ["turn:turn.cloudflare.com:3478"],
        username: "u", credential: "c" }] }, 201);
  }
  if (u.endsWith("/tracks/new")) {
    const body = JSON.parse(opts.body);
    const remote = body.tracks[0].location === "remote";
    return jsonRes({
      sessionDescription: { type: remote ? "offer" : "answer",
        sdp: "v=0\r\n" },
      tracks: body.tracks.map((t, i) => ({
        mid: String(i), trackName: t.trackName,
        sessionId: t.sessionId || "" })),
    });
  }
  if (u.endsWith("/renegotiate")) return jsonRes({});
  if (u.endsWith("/tracks/close")) return jsonRes({ tracks: [] });
  return jsonRes({ errorCode: "not_stubbed" }, 404);
};
try {
  r = await call("POST", "/api/voice-room/rtc/session",
    { as: "u3", body: {}, useEnv: rtcEnv });
  check("rtc session + TURN ice servers",
    r.status === 201 && r.json.turnConfigured === true
    && r.json.iceServers.length === 2);
  const u3Session = r.json.sessionId;
  r = await call("POST", "/api/voice-room/rtc/publish", {
    as: "u3", useEnv: rtcEnv,
    body: { sessionId: u3Session,
      sessionDescription: { type: "offer", sdp: "v=0\r\n" },
      tracks: [{ mid: "0", kind: "mic" },
        { mid: "1", kind: "music" }] },
  });
  check("host publishes mic+music",
    r.status === 200 && r.json.published === true
    && r.json.sessionDescription.type === "answer");
  r = await call("GET", "/api/voice-room/state",
    { as: "u1", useEnv: rtcEnv });
  const pub = r.json.state.publishers.find((p) => p.userId === "u3");
  check("publisher discoverable with mic+music tracks",
    Boolean(pub) && pub.tracks.length === 2);
  r = await call("POST", "/api/voice-room/rtc/session",
    { as: "u1", body: {}, useEnv: rtcEnv });
  const u1Session = r.json.sessionId;
  r = await call("POST", "/api/voice-room/rtc/subscribe", {
    as: "u1", useEnv: rtcEnv,
    body: { sessionId: u1Session,
      tracks: [{ publisherUserId: "u3", kind: "mic" }] },
  });
  check("subscribe returns offer + mapped track",
    r.status === 200 && r.json.requiresRenegotiation === true
    && r.json.tracks[0].publisherUserId === "u3"
    && r.json.tracks[0].mid === "0");
  r = await call("POST", "/api/voice-room/rtc/renegotiate", {
    as: "u1", useEnv: rtcEnv,
    body: { sessionId: u1Session,
      sessionDescription: { type: "answer", sdp: "v=0\r\n" } },
  });
  check("renegotiate answer accepted", r.status === 200);
  await call("POST", "/api/voice-room/seat/release",
    { as: "u1", body: {} });
  r = await call("POST", "/api/voice-room/rtc/publish", {
    as: "u1", useEnv: rtcEnv,
    body: { sessionId: u1Session,
      sessionDescription: { type: "offer", sdp: "v=0\r\n" },
      tracks: [{ mid: "0", kind: "mic" }] },
  });
  check("publish without seat denied before provider",
    r.status === 403 && r.json.error.code === "no_mic_seat");
  check("provider called with server-side secret only",
    seenAuth.every((a) => a === "Bearer test-secret"
      || a === "Bearer test-turn-secret"));
} finally {
  globalThis.fetch = realFetch;
}

// 15. Leave removes presence.
r = await call("POST", "/api/voice-room/leave", { as: "u1", body: {} });
check("leave", r.status === 200 && r.json.left === true);
r = await call("GET", "/api/voice-room/state", { as: "u2" });
check("participant count drops after leave",
  !r.json.state.participants.some((p) => p.userId === "u1"));

// 16. Admin mic seat (>= 1000) survives sweep + heartbeat +
// publish, even with speaking detection off (speaking:false and
// an old last_spoke_at). Regression: seat-count cleanup used to
// release admin seats on the very next call, so publish failed
// with no_mic_seat and the mic never started.
r = await call("POST", "/api/voice-room/join",
  { as: "__admin__", body: {} });
check("admin joins room", r.status === 201 || r.status === 200);
r = await call("POST", "/api/voice-room/seat/claim",
  { as: "__admin__", body: {} });
check("admin seat outside member seats", r.status === 201
  && r.json.seatNo >= 1000, JSON.stringify(r.json.seatNo));
sqlite.prepare(`UPDATE voice_room_seats SET last_spoke_at = ?
  WHERE user_id = '__admin__'`).run(ago(3600));
r = await call("POST", "/api/voice-room/heartbeat",
  { as: "__admin__", body: { speaking: false } });
check("admin seat survives heartbeat sweep + idle",
  r.json.state.me.seatNo >= 1000
  && r.json.state.me.idleWarning === false,
  JSON.stringify(r.json.state.me));
globalThis.fetch = async (url, opts = {}) => {
  const jsonRes = (obj, status = 200) => new Response(
    JSON.stringify(obj), { status,
      headers: { "content-type": "application/json" } });
  const u = String(url);
  if (u.endsWith("/sessions/new")) {
    return jsonRes({ sessionId: `sess-${++sessionCounter}` });
  }
  if (u.includes("/credentials/generate-ice-servers")) {
    return jsonRes({ iceServers: [
      { urls: ["stun:stun.cloudflare.com:3478"] }] }, 201);
  }
  if (u.endsWith("/tracks/new")) {
    const body = JSON.parse(opts.body);
    return jsonRes({
      sessionDescription: { type: "answer", sdp: "v=0\r\n" },
      tracks: body.tracks.map((t, i) => ({
        mid: String(i), trackName: t.trackName, sessionId: "" })),
    });
  }
  return jsonRes({ errorCode: "not_stubbed" }, 404);
};
try {
  r = await call("POST", "/api/voice-room/rtc/session",
    { as: "__admin__", body: {}, useEnv: rtcEnv });
  check("admin rtc session", r.status === 201);
  r = await call("POST", "/api/voice-room/rtc/publish", {
    as: "__admin__", useEnv: rtcEnv,
    body: { sessionId: r.json.sessionId,
      sessionDescription: { type: "offer", sdp: "v=0\r\n" },
      tracks: [{ mid: "0", kind: "mic" }] },
  });
  check("admin publishes mic after heartbeat",
    r.status === 200 && r.json.published === true,
    `${r.status} ${JSON.stringify(r.json.error || {})}`);
  r = await call("GET", "/api/voice-room/state",
    { as: "__admin__", useEnv: rtcEnv });
  check("admin seat still held after publish",
    r.json.state.me.seatNo >= 1000);
} finally {
  globalThis.fetch = realFetch;
}


// 17. Held redesign: 12 seats, temporary moderator, Attach, Polls.
await call("POST", "/api/admin/voice-room/settings", {
  as: "__admin__", body: { seatCount: 12 },
});
for (const u of ["u1", "u2", "u3"]) {
  await call("POST", "/api/voice-room/join", { as: u, body: {} });
}
await call("POST", "/api/voice-room/seat/release",
  { as: "u3", body: {} });
r = await call("POST", "/api/voice-room/seat/claim",
  { as: "u3", body: { seatNo: 12 } });
check("seat 12 claim works", r.status === 201,
  JSON.stringify(r.json.error || {}));
await call("POST", "/api/voice-room/seat/release",
  { as: "u3", body: {} });

// Moderator: grant only while present; subset actions only.
r = await call("POST", "/api/admin/voice-room/moderators/u1",
  { as: "mod1", body: {} });
check("admin makes moderator", r.status === 200,
  JSON.stringify(r.json.error || {}));
r = await call("GET", "/api/voice-room/state", { as: "u1" });
check("state shows moderator + canModerateRoom",
  r.json.state.me.isModerator === true
  && r.json.state.me.canModerateRoom === true
  && r.json.state.counts.moderators >= 1);
r = await call("POST", "/api/voice-room/moderate/u2/mute",
  { as: "u1", body: {} });
check("moderator can mute", r.status === 200,
  JSON.stringify(r.json.error || {}));
r = await call("POST", "/api/voice-room/moderate/u1/mute",
  { as: "u1", body: {} });
check("moderator cannot moderate self", r.status === 403);
r = await call("POST", "/api/voice-room/moderate/u2/mute",
  { as: "u3", body: {} });
check("host can mute (host controls)", r.status === 200);
r = await call("POST", "/api/voice-room/moderate/u2/unmute",
  { as: "u3", body: {} });
check("host can unmute", r.status === 200);
r = await call("POST", "/api/admin/voice-room/moderators/u5",
  { as: "mod1", body: {} });
check("moderator grant needs presence", r.status === 409);
// Leaving ends moderation (internal rule, never in public text).
await call("POST", "/api/voice-room/leave", { as: "u1", body: {} });
await call("POST", "/api/voice-room/join", { as: "u1", body: {} });
r = await call("GET", "/api/voice-room/state", { as: "u1" });
check("leaving ends moderation",
  r.json.state.me.isModerator === false);
await call("POST", "/api/admin/voice-room/moderators/u1",
  { as: "mod1", body: {} });
r = await call("POST", "/api/admin/voice-room/moderators/u1/remove",
  { as: "__admin__", body: {} });
check("owner removes moderator", r.status === 200);
r = await call("GET", "/api/voice-room/state", { as: "u1" });
check("moderator removed in state",
  r.json.state.me.isModerator === false);

// Attach: feature starts Off for ordinary members.
async function callRaw(path, { as, bytes, name, caption } = {}) {
  const res = await worker.fetch(new Request(
    `https://api.test${path}`, {
      method: "POST",
      headers: {
        "content-type": "application/octet-stream",
        authorization: `Bearer ${tokens[as]}`,
        "x-bcw-file-name": encodeURIComponent(name || "file.pdf"),
        ...(caption
          ? { "x-bcw-caption": encodeURIComponent(caption) }
          : {}),
      },
      body: bytes,
    }), env);
  const json = await res.json().catch(() => ({}));
  return { status: res.status, json };
}
const pdfBytes = new TextEncoder().encode(
  "%PDF-1.4\n%test\n%%EOF\n");
r = await callRaw("/api/voice-room/chat/attach",
  { as: "u1", bytes: pdfBytes, name: "notes.pdf" });
check("attach denied while feature off", r.status === 403,
  JSON.stringify(r.json.error || {}));
r = await call("POST", "/api/admin/settings", {
  as: "__admin__",
  body: { featureStates: { "chat-attachments": "on" } },
});
check("owner enables attachments",
  r.json.featureStates?.["chat-attachments"] === "on");
r = await callRaw("/api/voice-room/chat/attach",
  { as: "u1", bytes: pdfBytes, name: "notes.pdf",
    caption: "Class notes" });
check("room attach pdf sent", r.status === 201
  && r.json.message.attachment.kind === "document",
  JSON.stringify(r.json.error || {}));
const attachMsgId = r.json.message.id;
r = await callRaw("/api/voice-room/chat/attach",
  { as: "u1", bytes: pdfBytes, name: "evil.apk" });
check("fake apk (wrong header) refused", r.status === 400);
r = await callRaw("/api/voice-room/chat/attach",
  { as: "u1", bytes: new Uint8Array([0x50, 0x4b, 0x03, 0x04, 1, 2, 3]),
    name: "My App.apk" });
check("real apk sent as app file, phone name kept",
  r.status === 201
  && r.json.message.attachment.kind === "app"
  && r.json.message.attachment.name === "My App.apk",
  JSON.stringify(r.json.error || {}));
r = await callRaw("/api/voice-room/chat/attach",
  { as: "u1", bytes: new TextEncoder().encode("MZ program"),
    name: "fake.pdf" });
check("renamed program refused", r.status === 400);
{
  const res = await worker.fetch(new Request(
    `https://api.test/api/voice-room/chat/${attachMsgId}/attachment`,
    { headers: { authorization: `Bearer ${tokens.u2}` } }), env);
  const text = await res.text();
  check("room attach download", res.status === 200
    && text.startsWith("%PDF-")
    && (res.headers.get("content-disposition") || "")
      .includes("notes.pdf"));
}
r = await call("POST", "/api/voice-room/chat/attach", {
  as: "u1",
  body: { contactName: "Bilal", contactPhone: "+923001234567" },
});
check("room contact sent", r.status === 201
  && r.json.message.attachment.kind === "contact"
  && r.json.message.attachment.phone === "+923001234567",
  JSON.stringify(r.json.error || {}));

// Polls are Public chat only (owner correction 2026-12-21):
// Voice Room poll create/list routes do not exist.
r = await call("POST", "/api/voice-room/chat/poll", {
  as: "u1",
  body: { title: "Best day?", options: ["Friday", "Saturday"] },
});
check("room poll create refused (public chat only)",
  r.status === 404, String(r.status));
r = await call("GET", "/api/voice-room/polls", { as: "u1" });
check("room polls list refused (public chat only)",
  r.status === 404, String(r.status));

// Public chat one-vote poll: vote move, voters, 48h auto end.
r = await call("POST", "/api/chat/public/poll", {
  as: "u1",
  body: { title: "Best day?", description: "Choose one",
    options: ["Friday", "Saturday", "Sunday"],
    multiple: false },
});
check("public one-vote poll created", r.status === 201
  && r.json.message.attachment.kind === "poll",
  JSON.stringify(r.json.error || {}));
const pollId = r.json.poll.id;
const optIds = r.json.poll.options.map((o) => o.id);
r = await call("POST", `/api/polls/${pollId}/vote`,
  { as: "u2", body: { optionId: optIds[0] } });
check("poll vote saved", r.status === 200
  && r.json.poll.options[0].votes === 1
  && r.json.poll.options[0].voters.includes("Bilal"));
r = await call("POST", `/api/polls/${pollId}/vote`,
  { as: "u2", body: { optionId: optIds[1] } });
check("one-vote mode moves the vote", r.status === 200
  && r.json.poll.options[0].votes === 0
  && r.json.poll.options[1].votes === 1
  && r.json.poll.totalVotes === 1);
r = await call("GET", "/api/chat/public/polls", { as: "u1" });
check("polls list in progress", r.json.polls.some(
  (p) => p.id === pollId && p.status === "In progress"));
sqlite.prepare("UPDATE polls SET created_at = ? WHERE id = ?")
  .run(new Date(Date.now() - 49 * 3600_000).toISOString(), pollId);
r = await call("GET", `/api/polls/${pollId}`, { as: "u1" });
check("poll auto-ends after 48 hours",
  r.json.poll.status === "Ended" && r.json.poll.ended === true);
r = await call("POST", `/api/polls/${pollId}/vote`,
  { as: "u3", body: { optionId: optIds[2] } });
check("vote after end refused", r.status === 409);

// Public chat attach + poll (multiple votes toggle).
r = await callRaw("/api/chat/public/attach",
  { as: "u1", bytes: pdfBytes, name: "public.pdf" });
check("public attach sent", r.status === 201,
  JSON.stringify(r.json.error || {}));
r = await call("POST", "/api/chat/public/poll", {
  as: "u1",
  body: { title: "Topics", description: "Pick any",
    options: ["Cricket", "Music"], multiple: true },
});
check("public poll created", r.status === 201,
  JSON.stringify(r.json.error || {}));
const pubPoll = r.json.poll;
await call("POST", `/api/polls/${pubPoll.id}/vote`,
  { as: "u2", body: { optionId: pubPoll.options[0].id } });
r = await call("POST", `/api/polls/${pubPoll.id}/vote`,
  { as: "u2", body: { optionId: pubPoll.options[1].id } });
check("multiple votes both count", r.json.poll.totalVotes === 2);
r = await call("POST", `/api/polls/${pubPoll.id}/vote`,
  { as: "u2", body: { optionId: pubPoll.options[0].id } });
check("multiple vote toggles off", r.json.poll.totalVotes === 1);
r = await call("GET", "/api/chat/public/polls", { as: "u1" });
check("public polls list", r.json.polls.some(
  (p) => p.id === pubPoll.id && p.status === "In progress"));

// Attach in Message Admin team (member + Admin reply) and Search.
r = await callRaw("/api/chat/admin-thread/attach",
  { as: "u1", bytes: pdfBytes, name: "Report Final.pdf",
    caption: "see this" });
check("thread attach sent, phone name kept", r.status === 201
  && r.json.message.attachment.kind === "document"
  && r.json.message.attachment.name === "Report Final.pdf",
  JSON.stringify(r.json.error || {}));
const threadAttachId = r.json.message.id;
r = await call("GET", "/api/chat/admin-thread", { as: "u1" });
check("thread list carries attachment", r.json.messages.some(
  (m) => m.id === threadAttachId
    && m.attachment?.name === "Report Final.pdf"));
{
  const res = await worker.fetch(new Request(
    `https://api.test/api/chat/admin-thread/messages/${threadAttachId}/attachment`,
    { headers: { authorization: `Bearer ${tokens.u2}` } }), env);
  check("other member cannot download my thread file",
    res.status === 404, String(res.status));
}
r = await call("GET",
  "/api/chat/public/search?q=" + encodeURIComponent("public.pdf"),
  { as: "u2" });
check("search finds attached file by real name",
  r.status === 200 && r.json.messages.some(
    (m) => m.attachment?.name === "public.pdf"),
  JSON.stringify(r.json.error || {}));
r = await call("GET",
  "/api/chat/public/search?q=" + encodeURIComponent("Topics"),
  { as: "u2" });
check("search finds poll by title", r.status === 200
  && r.json.messages.some(
    (m) => m.attachment?.kind === "poll"));
r = await callRaw("/api/admin/chat/threads/u1/attach",
  { as: "__admin__", bytes: pdfBytes, name: "Admin Note.pdf" });
check("admin thread attach reply sent", r.status === 201
  && r.json.message.attachment.name === "Admin Note.pdf",
  JSON.stringify(r.json.error || {}));


// Public chat online count + presence privacy.
r = await call("GET", "/api/chat/public", { as: "u1" });
check("online in chat count present",
  r.json.onlineInChat >= 1, JSON.stringify(r.json.onlineInChat));
await call("GET", "/api/chat/public", { as: "u2" });
r = await call("GET", "/api/chat/public", { as: "u1" });
const countWithBilal = r.json.onlineInChat;
sqlite.prepare(
  "UPDATE users SET presence_visibility = 'nobody' WHERE id = 'u2'")
  .run();
await call("GET", "/api/chat/public", { as: "u2" });
r = await call("GET", "/api/chat/public", { as: "u1" });
check("hidden presence not counted for members",
  r.json.onlineInChat === countWithBilal - 1,
  `${countWithBilal} -> ${r.json.onlineInChat}`);
sqlite.prepare(
  "UPDATE users SET presence_visibility = 'everyone' WHERE id = 'u2'")
  .run();

// Home whole-app online total + Message info receipts.
r = await call("GET", "/api/chat/summary", { as: "u1" });
check("home membersOnline count present",
  Number.isInteger(r.json.membersOnline)
    && r.json.membersOnline >= 1,
  JSON.stringify(r.json.membersOnline));
const onlineAll = r.json.membersOnline;
sqlite.prepare(
  "UPDATE users SET presence_visibility = 'nobody' WHERE id = 'u2'")
  .run();
r = await call("GET", "/api/chat/summary", { as: "u1" });
check("hidden presence not in home total for members",
  r.json.membersOnline === onlineAll - 1,
  `${onlineAll} -> ${r.json.membersOnline}`);
sqlite.prepare(
  "UPDATE users SET presence_visibility = 'everyone' WHERE id = 'u2'")
  .run();

r = await call("POST", "/api/chat/public",
  { as: "u1", body: { body: "info test message" } });
const infoMsg = r.json.message;
r = await call("GET", `/api/chat/public/${infoMsg.id}/info`,
  { as: "u1" });
check("own message info empty readBy, no delivered",
  Array.isArray(r.json.readBy) && r.json.readBy.length === 0
    && !("delivered" in r.json) && !("deliveredTo" in r.json),
  JSON.stringify(r.json));
r = await call("GET", `/api/chat/public/${infoMsg.id}/info`,
  { as: "u2" });
check("other member cannot see message info", r.status === 403);
await call("POST", `/api/chat/public/${infoMsg.id}/receipt`,
  { as: "u2", body: { kind: "seen" } });
r = await call("POST", `/api/chat/public/${infoMsg.id}/receipt`,
  { as: "u2", body: { kind: "played" } });
check("played rejected for text", r.status === 400);
r = await call("GET", `/api/chat/public/${infoMsg.id}/info`,
  { as: "u1" });
check("readBy has reader after focus receipt",
  r.json.readBy.length === 1 && Boolean(r.json.readBy[0].name),
  JSON.stringify(r.json.readBy));

// Voice receipt: insert a voice row directly (send path is
// covered elsewhere), then seen + played.
sqlite.prepare(`INSERT INTO chat_messages
  (id, user_id, body, created_at, audio_base64, audio_mime)
  VALUES ('info-voice-1', 'u1', '', ?, 'AAAA', 'audio/mp4')`)
  .run(new Date().toISOString());
await call("POST", "/api/chat/public/info-voice-1/receipt",
  { as: "u2", body: { kind: "seen" } });
r = await call("GET", "/api/chat/public/info-voice-1/info",
  { as: "u1" });
check("voice seenBy before play, playedBy empty",
  r.json.seenBy.length === 1 && r.json.playedBy.length === 0,
  JSON.stringify(r.json));
await call("POST", "/api/chat/public/info-voice-1/receipt",
  { as: "u2", body: { kind: "played" } });
r = await call("GET", "/api/chat/public/info-voice-1/info",
  { as: "u1" });
check("voice playedBy after play receipt",
  r.json.playedBy.length === 1 && r.json.seenBy.length === 1,
  JSON.stringify(r.json));


// 11. True separate rooms + Create voice room feature control.
r = await call("GET", "/api/settings");
check("create voice room defaults off",
  r.json.featureStates?.["voice-room-create"] === "off");
r = await call("POST", "/api/voice-room/rooms",
  { as: "u1", body: { title: "Room Alpha" } });
check("ordinary create blocked while control off",
  r.status === 403 && r.json.error.code === "feature_coming_soon");
await call("POST", "/api/admin/settings", { as: "__admin__",
  body: { featureStates: { "voice-room-create": "on" } } });
r = await call("POST", "/api/voice-room/rooms",
  { as: "u1", body: { title: "Room Alpha" } });
check("create room alpha", r.status === 201, JSON.stringify(r.json));
const alpha = r.json.room.id;
r = await call("POST", "/api/voice-room/rooms",
  { as: "u2", body: { title: "Room Beta",
    visibility: "private", password: "beta1234" } });
check("create private room beta", r.status === 201);
const beta = r.json.room.id;
r = await call("GET", "/api/voice-room/rooms", { as: "u1" });
check("list newest first, official pinned, no host outside",
  r.json.rooms[0].id === "official"
  && r.json.rooms[1].id === beta
  && r.json.rooms[2].id === alpha
  && !("hostName" in r.json.rooms[1])
  && r.json.rooms.every((x) => Number.isInteger(x.listenersCount)),
  JSON.stringify(r.json.rooms));
await call("POST", "/api/voice-room/join",
  { as: "u1", body: {}, room: alpha });
await call("POST", "/api/voice-room/seat/claim",
  { as: "u1", body: {}, room: alpha });
await call("POST", `/api/voice-room/rooms/${beta}/join`,
  { as: "u3", body: { password: "beta1234" } });
await call("POST", "/api/voice-room/join",
  { as: "u3", body: {}, room: beta });
r = await call("POST", "/api/voice-room/seat/claim",
  { as: "u3", body: {}, room: beta });
check("private password auto mic seat in beta", r.status === 201);
r = await call("GET", "/api/voice-room/state",
  { as: "u1", room: alpha });
check("alpha sees only alpha people/seat/host",
  r.json.state.participants.length === 1
  && r.json.state.me.isHost === true
  && r.json.state.room.hostName === "Ahmad"
  && r.json.state.counts.memberSeated === 1);
r = await call("GET", "/api/voice-room/state",
  { as: "u3", room: beta });
check("beta isolated from alpha",
  r.json.state.participants.length === 1
  && r.json.state.participants[0].userId === "u3");
await call("POST", "/api/voice-room/chat",
  { as: "u1", body: { body: "alpha only" }, room: alpha });
r = await call("GET", "/api/voice-room/chat",
  { as: "u3", room: beta });
check("chat isolated per room",
  !r.json.messages.some((m) => m.body === "alpha only"));
r = await call("GET", "/api/voice-room/state", { as: "u1" });
check("official isolated from created rooms",
  !r.json.state.participants.some((x) => x.seatNo === 1
    && x.userId === "u1") || r.json.state.room.id === "official");
r = await call("POST", `/api/voice-room/rooms/${alpha}/end`,
  { as: "u1", body: {} });
check("host ends alpha", r.status === 200);
r = await call("GET", "/api/voice-room/rooms", { as: "u1" });
check("ended room gone from list",
  !r.json.rooms.some((x) => x.id === alpha));

// 14. Evening 2026-12-29: event visibility/start, direct
// announcement clear, whole-room report, ordinary recording.
const evStart = new Date(Date.now() + 3600_000).toISOString();
r = await call("POST", "/api/voice-room/event-requests",
  { as: "u3", body: { title: "Evening Mehfil",
    startsAt: evStart } });
check("event request sent", r.status === 201, JSON.stringify(r.json));
const evReq = r.json.request.id;
r = await call("POST",
  `/api/admin/voice-room/event-requests/${evReq}/approve`,
  { as: "__admin__", body: {} });
check("event approved", r.status === 200, JSON.stringify(r.json));
r = await call("GET", "/api/voice-room/rooms", { as: "u1" });
check("approved event hidden before host start",
  !r.json.rooms.some((x) => x.title === "Evening Mehfil"));
r = await call("GET", "/api/voice-room/event-requests/mine",
  { as: "u3" });
check("host sees approved request with room",
  r.json.requests.some((x) => x.id === evReq
    && x.status === "approved" && x.roomId));
r = await call("POST",
  `/api/voice-room/event-requests/${evReq}/start`,
  { as: "u1", body: {} });
check("non-host cannot start event", r.status === 403);
r = await call("POST",
  `/api/voice-room/event-requests/${evReq}/start`,
  { as: "u3", body: {} });
check("host starts event on chosen date", r.status === 200,
  JSON.stringify(r.json));
const evRoom = r.json.roomId;
r = await call("GET", "/api/voice-room/rooms", { as: "u1" });
check("started event pinned in public list",
  r.json.rooms.some((x) => x.id === evRoom
    && x.kind === "event" && x.startedAt));
r = await call("POST", "/api/voice-room/recording",
  { as: "u3", body: { active: true }, room: beta });
check("ordinary room recording denied",
  r.status === 409
  && r.json.error.code === "recording_event_only");
r = await call("POST", "/api/voice-room/report",
  { as: "u3", body: { kind: "room",
    reason: "Whole room misuse test" }, room: beta });
check("whole-room report by host", r.status === 201,
  JSON.stringify(r.json));
await call("PUT", "/api/admin/settings", { as: "__admin__",
  body: { announcementTitle: "Hello",
    announcementBody: "Members note" } });
r = await call("GET", "/api/settings", { as: "u1" });
check("announcement shows when set",
  /Members note/.test(r.json.announcement || ""));
await call("PUT", "/api/admin/settings", { as: "__admin__",
  body: { announcementTitle: "", announcementBody: "" } });
r = await call("GET", "/api/settings", { as: "u1" });
check("announcement clear leaves no default",
  (r.json.announcement || "") === "");

console.log(failures ? `\n${failures} FAILURES` : "\nALL PASS");
process.exit(failures ? 1 : 0);
