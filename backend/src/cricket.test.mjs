// Live Blind Cricket Matches test (2026-12-19): feature gate
// (Off public, Admin-tagged testing), request, call verification,
// Owner-only approval, scorer setup, ball-by-ball English
// commentary, extras/strike, wicket, duplicate guard, undo,
// second innings, result/points and retained history.
// Run: node src/cricket.test.mjs   (from backend/)
import { DatabaseSync } from "node:sqlite";
import assert from "node:assert";
import worker from "./index.js";
import { sha256Hex } from "./util.js";
import {
  formatOvers, ballLabel, englishCommentary, nextStrike,
} from "./cricket.js";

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
  permissions TEXT, linked_user_id TEXT,
  show_admin_tag INTEGER DEFAULT 0, identity_confirmed_at TEXT);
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
async function session(userId, role) {
  const token = "tok-" + userId;
  sqlite.prepare(`INSERT INTO sessions (id,user_id,role,token_hash,
    created_at,expires_at) VALUES (?,?,?,?,?,?)`)
    .run("s-" + userId, userId, role, await sha256Hex(token), now, later);
  return token;
}
const tokens = {};
for (const [id, name] of [
  ["organizer", "Organizer"], ["scorer", "Scorer"],
  ["member", "Member"], ["ownermember", "Owner Member"], ["manager", "Manager Two"], ["taggedadminmember", "Tagged Admin Member"],
]) {
  sqlite.prepare(`INSERT INTO users (id,name,email,whatsapp,gender,
    password_hash,status,email_verified_at,created_at,updated_at)
    VALUES (?,?,?,?,'male','x','approved',?,?,?)`)
    .run(id, name, `${id}@gmail.com`, "+923000000001", now, now, now);
  tokens[id] = await session(id, "user");
}
sqlite.prepare(`INSERT INTO admins
  (id,email,password_hash,role,created_at,linked_user_id,
   show_admin_tag,identity_confirmed_at)
  VALUES ('owner1','owner@gmail.com','x','owner',?,'ownermember',0,?)`)
  .run(now, now);
sqlite.prepare(`INSERT INTO admins
  (id,email,password_hash,role,created_at,permissions)
  VALUES ('cricketadmin','cricket@gmail.com','x','admin',?,?)`)
  .run(now, JSON.stringify({ cricketModeration: true }));
sqlite.prepare(`INSERT INTO admins
  (id,email,password_hash,role,created_at,permissions)
  VALUES ('plainadmin','plain@gmail.com','x','admin',?,?)`)
  .run(now, JSON.stringify({ viewUsers: true }));
sqlite.prepare(`INSERT INTO admins
  (id,email,password_hash,role,created_at,linked_user_id,
   show_admin_tag,identity_confirmed_at)
  VALUES ('taggedadmin','tagged@gmail.com','x','admin',?,'taggedadminmember',1,?)`)
  .run(now, now);
for (const id of ["owner1", "cricketadmin", "plainadmin"]) {
  tokens[id] = await session(id, "admin");
}
async function call(method, path, { as, body } = {}) {
  const res = await worker.fetch(new Request(`https://api.test${path}`, {
    method,
    headers: { "content-type": "application/json",
      ...(as ? { authorization: "Bearer " + tokens[as] } : {}) },
    ...(body !== undefined ? { body: JSON.stringify(body) } : {}),
  }), env, null);
  return { status: res.status, json: await res.json().catch(() => ({})) };
}

// Pure cricket rules.
assert.equal(formatOvers(0), "0.0");
assert.equal(formatOvers(6), "1.0");
assert.equal(ballLabel(5, true), "0.6");
assert.equal(ballLabel(6, false), "1.0");
assert.match(englishCommentary({ label: "0.1", bowler: "B",
  striker: "A", runs: 4, extras: 0, extraType: "None",
  isWicket: false }), /FOUR/);
assert.deepEqual(nextStrike({ strikerId: "a", nonStrikerId: "b",
  runs: 0, extras: 1, extraType: "Wide", overCompleted: false }),
  { strikerId: "a", nonStrikerId: "b" }, "wide alone does not cross");
assert.deepEqual(nextStrike({ strikerId: "a", nonStrikerId: "b",
  runs: 0, extras: 2, extraType: "Wide", overCompleted: false }),
  { strikerId: "b", nonStrikerId: "a" }, "wide plus one crosses");
assert.deepEqual(nextStrike({ strikerId: "a", nonStrikerId: "b",
  runs: 1, extras: 1, extraType: "No Ball", overCompleted: true }),
  { strikerId: "a", nonStrikerId: "b" },
  "single plus over end returns strike");

// Standing rule: new feature Off public, Admin-tagged testing.
let r = await call("GET", "/api/settings");
assert.equal(r.json.featureStates["live-blind-cricket"], "off");
r = await call("GET", "/api/cricket", { as: "member" });
assert.equal(r.status, 403, "ordinary member blocked while off");
assert.equal(r.json.error.code, "feature_coming_soon");
r = await call("GET", "/api/cricket", { as: "ownermember" });
assert.equal(r.status, 200, "Owner member may test even if Owner tag hidden");
r = await call("GET", "/api/cricket", { as: "taggedadminmember" });
assert.equal(r.status, 200, "Admin-tagged member may test");

// Turn on for the rest of the flow (Owner does this in Admin app
// after phone testing in real use).
sqlite.prepare("INSERT INTO settings (key,value,updated_at) VALUES (?,?,?)")
  .run("feature_states",
    JSON.stringify({ "live-blind-cricket": "on" }), now);

const payload = {
  eventName: "Blind Cricket Cup",
  description: "Test series",
  contactPhone: "+923001234567",
  managerEmails: ["scorer@gmail.com", "manager@gmail.com"],
  teams: [
    { name: "Lahore", players: [
      { name: "Ali", category: "B1" }, { name: "Bilal", category: "B2" },
      { name: "Chen", category: "B3" }] },
    { name: "Karachi", players: [
      { name: "Danish", category: "B1" },
      { name: "Ehsan", category: "B2" },
      { name: "Farhan", category: "B3" }] },
  ],
  matches: [{ date: "2026-12-25", time: "10:00", teamA: "Lahore",
    teamB: "Karachi", overs: 1, venue: "Main ground" }],
};
r = await call("POST", "/api/cricket/requests",
  { as: "organizer", body: payload });
assert.equal(r.status, 201, JSON.stringify(r.json));
const requestId = r.json.request.id;

r = await call("GET", "/api/admin/cricket/requests",
  { as: "plainadmin" });
assert.equal(r.status, 403, "right required");
r = await call("GET", "/api/admin/cricket/requests",
  { as: "cricketadmin" });
assert.equal(r.status, 200);
assert.equal(r.json.requests[0].contactPhone, "Hidden (Owner only)");
r = await call("GET", "/api/admin/cricket/requests", { as: "owner1" });
assert.equal(r.json.requests[0].contactPhone, "+923001234567");

// Approval before call verification is refused; team admin cannot
// approve at all.
r = await call("POST", `/api/admin/cricket/requests/${requestId}/decide`,
  { as: "owner1", body: { decision: "approved" } });
assert.equal(r.status, 409);
assert.equal(r.json.error.code, "call_verification_required");
r = await call("POST", `/api/admin/cricket/requests/${requestId}/verify`,
  { as: "cricketadmin",
    body: { note: "Called organiser; match, teams and scorer verified." } });
assert.equal(r.status, 200);
r = await call("POST", `/api/admin/cricket/requests/${requestId}/decide`,
  { as: "cricketadmin", body: { decision: "approved" } });
assert.equal(r.status, 403, "approval Owner only");
r = await call("POST", `/api/admin/cricket/requests/${requestId}/decide`,
  { as: "owner1", body: { decision: "approved" } });
assert.equal(r.status, 200, JSON.stringify(r.json));
const eventId = r.json.eventId;
assert.ok(eventId);
r = await call("POST", `/api/admin/cricket/requests/${requestId}/decide`,
  { as: "owner1", body: { decision: "approved" } });
assert.equal(r.status, 400, "duplicate approval refused");

r = await call("GET", "/api/cricket", { as: "member" });
assert.equal(r.json.liveMatches.length, 0);
assert.equal(r.json.events.length, 1);
assert.equal(r.json.upcomingMatches.length, 1);
const matchId = r.json.upcomingMatches[0].id;
r = await call("GET", `/api/cricket/events/${eventId}`, { as: "member" });
assert.equal(r.json.upcomingMatches.length, 1);
assert.equal(r.json.completedMatches.length, 0);

r = await call("GET", `/api/cricket/matches/${matchId}`, { as: "scorer" });
assert.equal(r.json.isScorer, true);
const players = Object.fromEntries(
  r.json.players.map((p) => [p.name, p.id]));
const teamA = r.json.match.teamAId, teamB = r.json.match.teamBId;
r = await call("POST", `/api/cricket/matches/${matchId}/follow`,
  { as: "member", body: { following: true } });
assert.equal(r.json.following, true);

// Only appointed scorer starts/scores.
r = await call("POST", `/api/cricket/matches/${matchId}/setup`,
  { as: "member", body: { tossWinnerTeamId: teamA,
    battingFirstTeamId: teamA, strikerId: players.Ali,
    nonStrikerId: players.Bilal, bowlerId: players.Danish } });
assert.equal(r.status, 403);
r = await call("GET", "/api/cricket", { as: "manager" });
assert.equal(r.json.scorerMatches.length, 1, "second manager sees match");
r = await call("POST", `/api/cricket/matches/${matchId}/setup`,
  { as: "manager", body: { tossWinnerTeamId: teamA,
    battingFirstTeamId: teamA, strikerId: players.Ali,
    nonStrikerId: players.Bilal, bowlerId: players.Danish,
    playingPlayerIds: Object.values(players) } });
assert.equal(r.status, 201, JSON.stringify(r.json));
assert.equal(r.json.match.status, "live");
let inningsId = r.json.innings[0].id;

let ballNo = 0;
async function ball(body, as = "scorer") {
  ballNo++;
  return call("POST", `/api/cricket/matches/${matchId}/balls`,
    { as, body: { clientBallId: `ball-${ballNo}`, inningsId,
      runsOffBat: 0, extras: 0, extraType: "None",
      isWicket: false, ...body } });
}
r = await ball({ extraType: "Wide", extras: 1 });
assert.equal(r.status, 201, JSON.stringify(r.json));
assert.match(r.json.commentary, /wide ball/);
assert.equal(r.json.innings[0].runs, 1);
assert.equal(r.json.innings[0].legalBalls, 0);
assert.equal(r.json.innings[0].strikerName, "Ali");
r = await ball({ runsOffBat: 1 });
assert.equal(r.json.innings[0].strikerName, "Bilal");
r = await ball({ isWicket: true, wicketType: "Bowled",
  outPlayerId: players.Bilal, nextBatterId: players.Chen });
assert.equal(r.status, 201, JSON.stringify(r.json));
assert.match(r.json.commentary, /OUT Bowled/);
assert.equal(r.json.innings[0].wickets, 1);
r = await ball({ runsOffBat: 4 });
assert.match(r.json.commentary, /FOUR/);
r = await ball({ runsOffBat: 6 });
assert.match(r.json.commentary, /SIX/);
r = await ball({ runsOffBat: 0 });
assert.equal(r.json.innings[0].legalBalls, 5);
r = await ball({ runsOffBat: 1 });
assert.equal(r.json.match.status, "innings_break");
assert.equal(r.json.innings[0].runs, 13);

// Duplicate client ball id does not double-count.
const dupBody = { clientBallId: "ball-7", inningsId, runsOffBat: 1,
  extras: 0, extraType: "None", isWicket: false };
r = await call("POST", `/api/cricket/matches/${matchId}/balls`,
  { as: "scorer", body: dupBody });
assert.equal(r.json.duplicate, true);

r = await call("POST", `/api/cricket/matches/${matchId}/second-innings`,
  { as: "scorer", body: { strikerId: players.Danish,
    nonStrikerId: players.Ehsan, bowlerId: players.Ali } });
assert.equal(r.status, 201, JSON.stringify(r.json));
assert.equal(r.json.innings[1].targetRuns, 14);
inningsId = r.json.innings[1].id;
r = await ball({ runsOffBat: 6 });
r = await ball({ runsOffBat: 6 });
r = await ball({ runsOffBat: 2 });
assert.equal(r.json.match.status, "completed");
assert.match(r.json.match.resultText, /Karachi won by 10 wickets/);
assert.equal(r.json.balls.length, 10);

// Undo removes result/points; redo restores once.
r = await call("POST", `/api/cricket/matches/${matchId}/undo-ball`,
  { as: "scorer", body: { inningsId } });
assert.equal(r.json.match.status, "live");
assert.equal(r.json.innings[1].runs, 12);
r = await ball({ runsOffBat: 2 });
assert.equal(r.json.match.status, "completed");
r = await call("GET", `/api/cricket/events/${eventId}`, { as: "member" });
assert.equal(r.json.completedMatches.length, 1,
  "completed match retained inside event");
assert.equal(r.json.liveMatches.length, 0);
const karachi = r.json.teams.find((t) => t.name === "Karachi");
assert.equal(karachi.points, 2, "points awarded once");
r = await call("GET", "/api/cricket", { as: "member" });
assert.equal(r.json.liveMatches.length, 0);
assert.equal(r.json.events[0].completedCount, 1);

r = await call("GET", `/api/cricket/matches/${matchId}`, { as: "member" });
assert.equal(r.json.managers.length, 2);
assert.ok(r.json.balls.some((b) => b.recordedByName === "Scorer"));
const auditRows = sqlite.prepare(
  "SELECT actor_id, action FROM cricket_audit WHERE match_id = ?").all(matchId);
assert.ok(auditRows.some((a) => a.actor_id === "manager" && a.action === "match_started"));
assert.ok(auditRows.some((a) => a.actor_id === "scorer" && a.action === "ball_added"));
console.log("cricket.test.mjs: all checks passed");
