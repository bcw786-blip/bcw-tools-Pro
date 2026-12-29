// Live Cricket Matches test (2026-12-19): feature gate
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
  formatOvers, ballLabel, englishCommentary, nextStrike, awardedBatRuns,
  matchDelayed, formatOversFor, BLIND_NO_BALL_REASONS,
  BLIND_DISMISSAL_TYPES, DISMISSAL_TYPES, CRICKET_LABEL,
  BLIND_BOWLING_STYLES, BOWLING_STYLES, cleanBowlingStyle,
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
  .run(now, JSON.stringify({ cricketApprove: true }));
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
// B1: only bat runs double; B2/B3/Open normal. Strike uses
// physical crossings, so B1 1 (awarded 2) crosses, B1 2
// (awarded 4) does not.
assert.equal(awardedBatRuns(1, "B1"), 2);
assert.equal(awardedBatRuns(2, "B1"), 4);
assert.equal(awardedBatRuns(4, "B1"), 8);
assert.equal(awardedBatRuns(6, "B1"), 12);
assert.equal(awardedBatRuns(6, "B2"), 6);
assert.equal(awardedBatRuns(6, "B3"), 6);
assert.match(englishCommentary({ label: "0.1", bowler: "B",
  striker: "A", runs: 6, extras: 0, extraType: "None",
  isWicket: false, strikerCategory: "B1" }),
  /SIX, doubled to 12 runs for the B1 batter/);
assert.match(englishCommentary({ label: "0.1", bowler: "B",
  striker: "A", runs: 1, extras: 1, extraType: "No Ball",
  isWicket: false, strikerCategory: "B1" }),
  /no ball, 1 run off the bat, doubled to 2/);
assert.deepEqual(nextStrike({ strikerId: "a", nonStrikerId: "b",
  runs: 1, extras: 0, extraType: "None", overCompleted: false }),
  { strikerId: "b", nonStrikerId: "a" }, "B1 physical single crosses");
assert.deepEqual(nextStrike({ strikerId: "a", nonStrikerId: "b",
  runs: 2, extras: 0, extraType: "None", overCompleted: false }),
  { strikerId: "a", nonStrikerId: "b" }, "B1 physical two does not cross");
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

assert.equal(formatOversFor("t20", "blind"), 20);
assert.equal(formatOversFor("odi", "blind"), 40);
assert.equal(formatOversFor("odi", "open"), 50);
assert.equal(formatOversFor("custom", "open", 12), 12);
assert.ok(BLIND_NO_BALL_REASONS.some((x) => x.includes("Play call")));
assert.ok(BLIND_DISMISSAL_TYPES.includes(
  "Caught (one bounce by B1 fielder)"));
assert.ok(!DISMISSAL_TYPES.includes("Handling the Ball"));
assert.match(englishCommentary({ label: "0.1", bowler: "B",
  striker: "A", runs: 0, extras: 1, extraType: "No Ball",
  isWicket: false, noBallReason: "Front-foot overstep",
  freeHitNext: true }), /No-ball reason: Front-foot overstep\. Free hit/);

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
  defaultOvers: 5,
  rulesDescription: "Win 2 points, tie 1 point. B1 bat runs double.",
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

// Approval before call verification is refused; an admin without
// the cricket approve right cannot see or decide requests.
r = await call("POST", `/api/admin/cricket/requests/${requestId}/decide`,
  { as: "owner1", body: { decision: "approved" } });
assert.equal(r.status, 409);
assert.equal(r.json.error.code, "call_verification_required");
r = await call("POST", `/api/admin/cricket/requests/${requestId}/verify`,
  { as: "cricketadmin",
    body: { note: "Called organiser; match, teams and scorer verified." } });
assert.equal(r.status, 200);
r = await call("POST", `/api/admin/cricket/requests/${requestId}/decide`,
  { as: "plainadmin", body: { decision: "approved" } });
assert.equal(r.status, 403, "no right, no decision");
r = await call("GET", "/api/admin/stats", { as: "plainadmin" });
assert.equal(r.json.pendingCricketRequests, 0,
  "no right, no approvals count");
r = await call("POST", `/api/admin/cricket/requests/${requestId}/decide`,
  { as: "cricketadmin", body: { decision: "approved" } });
assert.equal(r.status, 200, "right holder may approve: " +
  JSON.stringify(r.json));
const eventId = r.json.eventId;
assert.ok(eventId);
r = await call("POST", `/api/admin/cricket/requests/${requestId}/decide`,
  { as: "owner1", body: { decision: "approved" } });
assert.equal(r.status, 400, "duplicate approval refused");

r = await call("GET", "/api/cricket", { as: "member" });
assert.equal(r.json.liveMatches.length, 0);
assert.equal(r.json.events.length, 1);
assert.equal(r.json.events[0].defaultOvers, 5, "approval stores default overs");
assert.equal(r.json.events[0].isManager, false);
assert.equal(r.json.events[0].managers.length, 2);
assert.equal(r.json.upcomingMatches.length, 1);
assert.equal(r.json.upcomingMatches[0].overs, 1, "explicit match overs kept");
assert.equal(r.json.upcomingMatches[0].defaultOvers, 5);
assert.equal(r.json.upcomingMatches[0].scheduleNote, "");
assert.equal(r.json.upcomingMatches[0].endDescription, "");
assert.equal(r.json.upcomingMatches[0].substituteNote, "");
assert.equal(r.json.upcomingMatches[0].isManager, false);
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
assert.match(r.json.commentary, /doubled to 2 runs for the B1 batter/);
assert.equal(r.json.innings[0].runs, 3, "wide 1 + B1 single awarded 2");
assert.equal(r.json.innings[0].strikerName, "Bilal",
  "physical single crosses even though awarded 2");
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
assert.equal(r.json.innings[0].runs, 14);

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
assert.equal(r.json.innings[1].targetRuns, 15);
inningsId = r.json.innings[1].id;
r = await ball({ runsOffBat: 2 });
assert.match(r.json.commentary, /doubled to 4 runs for the B1 batter/);
assert.equal(r.json.innings[1].runs, 4);
assert.equal(r.json.innings[1].strikerName, "Danish",
  "physical two does not cross even though awarded 4");
r = await ball({ runsOffBat: 4 });
assert.match(r.json.commentary, /FOUR, doubled to 8/);
assert.equal(r.json.innings[1].runs, 12);
r = await ball({ runsOffBat: 1 });
assert.equal(r.json.innings[1].runs, 14);
assert.equal(r.json.innings[1].strikerName, "Ehsan");
r = await ball({ runsOffBat: 1 });
assert.equal(r.json.match.status, "completed");
assert.match(r.json.match.resultText, /Karachi won by 10 wickets/);
assert.equal(r.json.balls.length, 11);
const danishCard = r.json.battingCard.find((x) => x.name === "Danish");
assert.equal(danishCard.runs, 14, "B1 scorecard uses awarded runs");
assert.equal(danishCard.fours, 1, "physical four counted once");
assert.equal(danishCard.sixes, 0);

// Undo removes result/points; redo restores once.
r = await call("POST", `/api/cricket/matches/${matchId}/undo-ball`,
  { as: "scorer", body: { inningsId } });
assert.equal(r.json.match.status, "live");
assert.equal(r.json.innings[1].runs, 14);
r = await ball({ runsOffBat: 1 });
assert.equal(r.json.match.status, "completed");
r = await call("GET", `/api/cricket/events/${eventId}`, { as: "member" });
assert.equal(r.json.completedMatches.length, 1,
  "completed match retained inside event");
assert.equal(r.json.liveMatches.length, 0);
const karachi = r.json.teams.find((t) => t.name === "Karachi");
assert.equal(karachi.points, 2, "points awarded once");
assert.equal(r.json.rulesDescription,
  "Win 2 points, tie 1 point. B1 bat runs double.");
assert.equal(r.json.event.rulesDescription, r.json.rulesDescription);
// Automatic points table + NRR from the completed match:
// Karachi 15 off 4 balls, Lahore 14 off 6 balls.
assert.equal(r.json.pointsTable[0].team, "Karachi");
assert.equal(r.json.pointsTable[0].played, 1);
assert.equal(r.json.pointsTable[0].won, 1);
assert.equal(r.json.pointsTable[0].points, 2);
assert.equal(r.json.pointsTable[0].runsFor, 15);
assert.equal(r.json.pointsTable[0].oversFacedText, "0.4");
assert.equal(r.json.pointsTable[0].runsAgainst, 14);
assert.equal(r.json.pointsTable[0].nrr, 8.5);
assert.equal(r.json.pointsTable[0].nrrText, "+8.500");
assert.equal(r.json.pointsTable[1].team, "Lahore");
assert.equal(r.json.pointsTable[1].lost, 1);
assert.equal(r.json.pointsTable[1].points, 0);
assert.equal(r.json.pointsTable[1].nrr, -8.5);
assert.equal(karachi.nrr, 8.5, "team points/NRR derived, not stored");
// Tournament stats/facts from recorded balls only.
assert.equal(r.json.stats.facts.mostRuns.name, "Danish");
assert.equal(r.json.stats.facts.mostRuns.runs, 14);
assert.equal(r.json.stats.facts.mostWickets.name, "Danish");
assert.equal(r.json.stats.facts.mostWickets.wickets, 1);
assert.equal(r.json.stats.facts.highestIndividualScore.name, "Danish");
assert.equal(r.json.stats.facts.highestIndividualScore.runs, 14);
assert.equal(r.json.stats.facts.bestBowlingInnings.name, "Danish");
assert.equal(r.json.stats.facts.bestBowlingInnings.wickets, 1);
assert.equal(r.json.stats.facts.bestBowlingInnings.runsConceded, 14);
assert.equal(r.json.stats.facts.mostFours.name, "Danish");
assert.equal(r.json.stats.facts.mostSixes.name, "Chen");
const danishStats = r.json.stats.players.find((p) => p.name === "Danish");
assert.equal(danishStats.runs, 14);
assert.equal(danishStats.wickets, 1);
assert.equal(danishStats.fours, 1);
const karachiStats = r.json.stats.teams.find((t) => t.team === "Karachi");
assert.equal(karachiStats.runsFor, 15);
assert.equal(karachiStats.runsAgainst, 14);
assert.equal(karachiStats.wicketsTaken, 1);
assert.equal(r.json.suggestedPlayerOfTournament.name, "Danish");
assert.equal(r.json.playerOfTournament, null);
r = await call("GET", "/api/cricket", { as: "member" });
assert.equal(r.json.liveMatches.length, 0);
assert.equal(r.json.events[0].completedCount, 1);

r = await call("GET", `/api/cricket/matches/${matchId}`, { as: "member" });
assert.equal(r.json.managers.length, 2);
assert.ok(r.json.balls.some((b) => b.recordedByName === "Scorer"));
// Automatic match summary object/text.
assert.equal(r.json.summary.innings[0].battingTeam, "Lahore");
assert.equal(r.json.summary.innings[0].runs, 14);
assert.equal(r.json.summary.innings[0].topBatter.name, "Chen");
assert.equal(r.json.summary.innings[0].topBowler.name, "Danish");
assert.equal(r.json.summary.innings[1].runs, 15);
assert.equal(r.json.summary.innings[1].targetRuns, 15);
assert.equal(r.json.summary.innings[1].topBatter.name, "Danish");
assert.equal(r.json.summary.topBatter.name, "Danish");
assert.equal(r.json.summary.topBowler.name, "Danish");
assert.equal(r.json.summary.targetRuns, 15);
const karachiEffect = r.json.summary.pointsEffect
  .find((e) => e.team === "Karachi");
assert.equal(karachiEffect.points, 2);
assert.equal(karachiEffect.matchNrr, 8.5);
assert.match(r.json.summaryText, /Lahore 14\/1 \(1\.0 overs\)/);
assert.match(r.json.summaryText, /Karachi 15\/0 \(0\.4 overs\)\. Target 15\./);
assert.match(r.json.summaryText, /Result: Karachi won/);
assert.match(r.json.summaryText, /Karachi earned 2 points; match NRR \+8\.500\./);
assert.equal(r.json.suggestedPlayerOfMatch.name, "Danish");
assert.equal(r.json.playerOfMatch, null);
assert.equal(r.json.event.rulesDescription,
  "Win 2 points, tie 1 point. B1 bat runs double.");
const auditRows = sqlite.prepare(
  "SELECT actor_id, action FROM cricket_audit WHERE match_id = ?").all(matchId);
assert.ok(auditRows.some((a) => a.actor_id === "manager" && a.action === "match_started"));
assert.ok(auditRows.some((a) => a.actor_id === "scorer" && a.action === "ball_added"));
// ---------- Gaps: lookup, optional schedule, default overs,
// add match, reschedule, manager change, delayed, XI, commentary
// edit, end description / substitute note ----------
assert.equal(matchDelayed("scheduled", "2026-12-19", "10:00",
  Date.parse("2026-12-19T05:00:01Z")), true,
  "10:00 Pakistan is 05:00 UTC");
assert.equal(matchDelayed("scheduled", "2026-12-19", "10:00",
  Date.parse("2026-12-19T04:59:59Z")), false);
assert.equal(matchDelayed("live", "2020-01-01", "10:00"), false,
  "only scheduled matches are delayed");

// Manager lookup: approved only, name + email and nothing else.
sqlite.prepare(`INSERT INTO users (id,name,email,whatsapp,gender,
  password_hash,status,created_at,updated_at)
  VALUES ('pendinguser','Pending User','pending@gmail.com',
  '+923000000009','male','x','pending',?,?)`).run(now, now);
r = await call("POST", "/api/cricket/manager-lookup",
  { as: "member", body: { email: " Scorer@Gmail.com " } });
assert.equal(r.status, 200, JSON.stringify(r.json));
assert.equal(r.json.name, "Scorer");
assert.equal(r.json.email, "scorer@gmail.com");
assert.ok(!("id" in r.json) && !("whatsapp" in r.json)
  && !("phone" in r.json) && !("status" in r.json),
  "lookup returns no other data");
r = await call("POST", "/api/cricket/manager-lookup",
  { as: "member", body: { email: "pending@gmail.com" } });
assert.equal(r.status, 404, "unapproved member not revealed");
r = await call("POST", "/api/cricket/manager-lookup",
  { as: "member", body: { email: "nobody@gmail.com" } });
assert.equal(r.status, 404);
r = await call("POST", "/api/cricket/manager-lookup",
  { as: "member", body: { email: "not-an-email" } });
assert.equal(r.status, 400);

// Default overs range and optional-schedule validation.
for (const defaultOvers of [0, 51]) {
  r = await call("POST", "/api/cricket/requests",
    { as: "member", body: { defaultOvers } });
  assert.equal(r.status, 400);
  assert.equal(r.json.error.code, "default_overs_invalid");
}
r = await call("POST", "/api/cricket/requests",
  { as: "member", body: { matches: "soon" } });
assert.equal(r.status, 400);
assert.equal(r.json.error.code, "matches_invalid");

// Event with no schedule at request time (matches omitted) and
// full 12-player squads for the playing-XI checks.
const squad = (prefix) => Array.from({ length: 12 }, (_, i) => ({
  name: `${prefix} ${i + 1}`, category: ["B1", "B2", "B3"][i % 3],
}));
r = await call("POST", "/api/cricket/requests", { as: "organizer",
  body: {
    eventName: "Delayed Cup", description: "No schedule yet",
    contactPhone: "+923001234567", defaultOvers: 2,
    managerEmails: ["scorer@gmail.com", "manager@gmail.com"],
    teams: [
      { name: "Alpha", players: squad("Alpha") },
      { name: "Beta", players: squad("Beta") },
    ],
  } });
assert.equal(r.status, 201, JSON.stringify(r.json));
assert.equal(r.json.request.defaultOvers, 2);
const request2Id = r.json.request.id;
r = await call("GET", "/api/admin/cricket/requests", { as: "owner1" });
const request2 = r.json.requests.find((x) => x.id === request2Id);
assert.equal(request2.defaultOvers, 2);
assert.equal(request2.matches.length, 0, "schedule optional");
r = await call("POST", `/api/admin/cricket/requests/${request2Id}/verify`,
  { as: "cricketadmin",
    body: { note: "Called organiser; teams and managers verified." } });
assert.equal(r.status, 200);
r = await call("POST", `/api/admin/cricket/requests/${request2Id}/decide`,
  { as: "owner1", body: { decision: "approved" } });
assert.equal(r.status, 200, JSON.stringify(r.json));
const event2Id = r.json.eventId;
r = await call("GET", `/api/cricket/events/${event2Id}`, { as: "member" });
assert.equal(r.json.matches.length, 0);
assert.equal(r.json.defaultOvers, 2);
assert.equal(r.json.event.defaultOvers, 2);
assert.equal(r.json.isManager, false);
assert.equal(r.json.managers.length, 2);
const alphaTeam = r.json.teams.find((t) => t.name === "Alpha");
const betaTeam = r.json.teams.find((t) => t.name === "Beta");

// Add match: manager only, overs optional (event default), a past
// Pakistan date/time is delayed, a future one is not.
r = await call("POST", `/api/cricket/events/${event2Id}/matches`,
  { as: "member", body: { teamAId: alphaTeam.id, teamBId: betaTeam.id,
    date: "2020-01-01", time: "10:00" } });
assert.equal(r.status, 403, "add match is manager only");
r = await call("POST", `/api/cricket/events/${event2Id}/matches`,
  { as: "scorer", body: { teamAId: alphaTeam.id, teamBId: betaTeam.id,
    date: "2020-01-01", time: "10:00", venue: "Old ground" } });
assert.equal(r.status, 201, JSON.stringify(r.json));
assert.equal(r.json.match.overs, 2, "match overs default to event default");
assert.equal(r.json.match.defaultOvers, 2);
assert.equal(r.json.match.delayed, true, "past scheduled match delayed");
assert.equal(r.json.match.isManager, true);
const match2Id = r.json.matchId;
r = await call("POST", `/api/cricket/events/${event2Id}/matches`,
  { as: "manager", body: { teamAId: betaTeam.id, teamBId: alphaTeam.id,
    date: "2099-01-02", time: "09:00", overs: 3, venue: "Future ground" } });
assert.equal(r.status, 201, JSON.stringify(r.json));
assert.equal(r.json.match.delayed, false);
const match3Id = r.json.matchId;
r = await call("POST", `/api/cricket/events/${event2Id}/matches`,
  { as: "scorer", body: { teamAId: alphaTeam.id, teamBId: alphaTeam.id,
    date: "2099-01-02", time: "09:00" } });
assert.equal(r.status, 400, "same team twice refused");

// Reschedule: manager only, scheduled only, note/reason stored.
r = await call("POST", `/api/cricket/matches/${match3Id}/schedule`,
  { as: "member", body: { date: "2099-01-03" } });
assert.equal(r.status, 403);
r = await call("POST", `/api/cricket/matches/${match3Id}/schedule`,
  { as: "manager", body: { date: "2099-01-03", time: "11:30",
    venue: "New ground", overs: 4, scheduleNote: "Ground was busy" } });
assert.equal(r.status, 200, JSON.stringify(r.json));
assert.equal(r.json.match.date, "2099-01-03");
assert.equal(r.json.match.time, "11:30");
assert.equal(r.json.match.venue, "New ground");
assert.equal(r.json.match.overs, 4);
assert.equal(r.json.match.scheduleNote, "Ground was busy");
assert.equal(r.json.match.delayed, false);
r = await call("POST", `/api/cricket/matches/${match3Id}/schedule`,
  { as: "manager", body: { rescheduleReason: "Rain delay" } });
assert.equal(r.json.match.scheduleNote, "Rain delay");
assert.equal(r.json.match.date, "2099-01-03", "partial update keeps date");
r = await call("POST", `/api/cricket/matches/${match3Id}/schedule`,
  { as: "manager", body: { overs: 51 } });
assert.equal(r.status, 400);
r = await call("GET", "/api/cricket", { as: "scorer" });
const event2Summary = r.json.events.find((e) => e.id === event2Id);
assert.equal(event2Summary.defaultOvers, 2);
assert.equal(event2Summary.isManager, true);
assert.equal(event2Summary.managers.length, 2);
assert.equal(event2Summary.delayedCount, 1);
const match2Summary = r.json.upcomingMatches.find((m) => m.id === match2Id);
assert.equal(match2Summary.delayed, true);
assert.equal(match2Summary.isManager, true);

// Manager change: add/remove by email or userId, approved only,
// 1-10 managers, last manager (incl. self) cannot be removed.
r = await call("POST", `/api/cricket/events/${event2Id}/managers`,
  { as: "member", body: { action: "add", email: "member@gmail.com" } });
assert.equal(r.status, 403, "manager change is manager only");
r = await call("POST", `/api/cricket/events/${event2Id}/managers`,
  { as: "scorer", body: { action: "add", email: "member@gmail.com" } });
assert.equal(r.status, 200, JSON.stringify(r.json));
assert.equal(r.json.managers.length, 3);
r = await call("GET", `/api/cricket/events/${event2Id}`, { as: "member" });
assert.equal(r.json.isManager, true);
r = await call("POST", `/api/cricket/events/${event2Id}/managers`,
  { as: "scorer", body: { action: "remove", userId: "member" } });
assert.equal(r.json.managers.length, 2);
r = await call("GET", `/api/cricket/events/${event2Id}`, { as: "member" });
assert.equal(r.json.isManager, false);
r = await call("POST", `/api/cricket/events/${event2Id}/managers`,
  { as: "scorer", body: { action: "add", email: "pending@gmail.com" } });
assert.equal(r.status, 404, "only approved members can be managers");
for (let i = 1; i <= 9; i++) {
  sqlite.prepare(`INSERT INTO users (id,name,email,whatsapp,gender,
    password_hash,status,email_verified_at,created_at,updated_at)
    VALUES (?,?,?,?,'male','x','approved',?,?,?)`)
    .run(`extra${i}`, `Extra ${i}`, `extra${i}@gmail.com`,
      "+923000000001", now, now, now);
}
for (let i = 1; i <= 8; i++) {
  r = await call("POST", `/api/cricket/events/${event2Id}/managers`,
    { as: "scorer", body: { action: "add", email: `extra${i}@gmail.com` } });
  assert.equal(r.status, 200, JSON.stringify(r.json));
}
assert.equal(r.json.managers.length, 10, "ten managers allowed");
r = await call("POST", `/api/cricket/events/${event2Id}/managers`,
  { as: "scorer", body: { action: "add", email: "extra9@gmail.com" } });
assert.equal(r.status, 400, "eleventh manager refused");
assert.equal(r.json.error.code, "too_many_managers");
for (let i = 1; i <= 8; i++) {
  r = await call("POST", `/api/cricket/events/${event2Id}/managers`,
    { as: "scorer", body: { action: "remove", userId: `extra${i}` } });
  assert.equal(r.status, 200, JSON.stringify(r.json));
}
assert.equal(r.json.managers.length, 2);
// Self-removal works while another manager remains, and the
// removed original scorer really loses manager access.
r = await call("POST", `/api/cricket/events/${event2Id}/managers`,
  { as: "scorer", body: { action: "remove", userId: "scorer" } });
assert.equal(r.status, 200, JSON.stringify(r.json));
assert.equal(r.json.isManager, false);
r = await call("POST", `/api/cricket/events/${event2Id}/matches`,
  { as: "scorer", body: { teamAId: alphaTeam.id, teamBId: betaTeam.id,
    date: "2099-02-01", time: "10:00" } });
assert.equal(r.status, 403, "removed manager cannot add matches");
r = await call("POST", `/api/cricket/events/${event2Id}/managers`,
  { as: "manager", body: { action: "add", email: "scorer@gmail.com" } });
assert.equal(r.json.managers.length, 2);
r = await call("POST", `/api/cricket/events/${event2Id}/managers`,
  { as: "manager", body: { action: "remove", userId: "scorer" } });
assert.equal(r.json.managers.length, 1);
r = await call("POST", `/api/cricket/events/${event2Id}/managers`,
  { as: "manager", body: { action: "remove", userId: "manager" } });
assert.equal(r.status, 400, "last manager cannot remove themselves");
assert.equal(r.json.error.code, "last_manager");
r = await call("POST", `/api/cricket/events/${event2Id}/managers`,
  { as: "manager", body: { action: "add", email: "scorer@gmail.com" } });
assert.equal(r.json.managers.length, 2);
const managerAudit = sqlite.prepare(
  "SELECT action FROM cricket_audit WHERE action IN ('manager_added','manager_removed')").all();
assert.ok(managerAudit.length >= 4, "manager changes audited");
const managerSecurity = sqlite.prepare(
  "SELECT type FROM security_events WHERE type IN ('cricket_manager_added','cricket_manager_removed')").all();
assert.ok(managerSecurity.length >= 4, "manager changes security-logged");
// Playing XI: full squads need exactly 11 each, and the striker,
// non-striker, bowler, next batter, next bowler and second-innings
// players must all be in the XI.
r = await call("GET", `/api/cricket/matches/${match2Id}`, { as: "scorer" });
assert.equal(r.json.players.length, 24,
  "full squads shown before setup so the XI can be chosen");
assert.equal(r.json.match.delayed, true);
assert.equal(r.json.isManager, true);
assert.equal(r.json.event.defaultOvers, 2);
assert.equal(r.json.event.managers.length, 2);
const p2 = Object.fromEntries(r.json.players.map((p) => [p.name, p.id]));
const alphaXi = Array.from({ length: 11 }, (_, i) => p2[`Alpha ${i + 1}`]);
const betaXi = Array.from({ length: 11 }, (_, i) => p2[`Beta ${i + 1}`]);
const setup2 = (overrides = {}) => call("POST",
  `/api/cricket/matches/${match2Id}/setup`,
  { as: "scorer", body: { tossWinnerTeamId: alphaTeam.id,
    battingFirstTeamId: alphaTeam.id, strikerId: p2["Alpha 1"],
    nonStrikerId: p2["Alpha 2"], bowlerId: p2["Beta 1"],
    playingPlayerIds: [...alphaXi, ...betaXi], ...overrides } });
r = await setup2({ playingPlayerIds: [...alphaXi.slice(0, 10), ...betaXi] });
assert.equal(r.status, 400, "10 from a full squad refused");
assert.equal(r.json.error.code, "playing_xi_invalid");
r = await setup2({ strikerId: p2["Alpha 12"] });
assert.equal(r.status, 400, "striker outside XI refused");
r = await setup2({ bowlerId: p2["Beta 12"] });
assert.equal(r.status, 400, "bowler outside XI refused");
r = await call("POST", `/api/cricket/matches/${match2Id}/setup`,
  { as: "scorer", body: { tossWinnerTeamId: alphaTeam.id,
    battingFirstTeamId: alphaTeam.id, strikerId: p2["Alpha 1"],
    nonStrikerId: p2["Alpha 2"], bowlerId: p2["Beta 1"] } });
assert.equal(r.status, 400, "XI required for full squads");
r = await setup2();
assert.equal(r.status, 201, JSON.stringify(r.json));
assert.equal(r.json.players.length, 22, "detail players are XI only");
assert.ok(!r.json.players.some((p) => p.name.endsWith(" 12")),
  "excluded squad players not in match detail");
assert.equal(r.json.playingPlayerIds.length, 22);
assert.equal(r.json.match.delayed, false, "live match is not delayed");
let innings2Id = r.json.innings[0].id;
r = await call("POST", `/api/cricket/matches/${match2Id}/schedule`,
  { as: "scorer", body: { date: "2099-01-01" } });
assert.equal(r.status, 400, "live match cannot be rescheduled");

let ball2No = 0;
async function ball2(body, as = "scorer") {
  ball2No++;
  return call("POST", `/api/cricket/matches/${match2Id}/balls`,
    { as, body: { clientBallId: `xi-ball-${ball2No}`,
      inningsId: innings2Id, runsOffBat: 0, extras: 0,
      extraType: "None", isWicket: false, ...body } });
}
r = await ball2({ isWicket: true, wicketType: "Bowled",
  outPlayerId: p2["Alpha 1"], nextBatterId: p2["Alpha 12"] });
assert.equal(r.status, 400, "next batter outside XI refused");
assert.equal(r.json.error.code, "playing_xi_invalid");
r = await ball2({ isWicket: true, wicketType: "Bowled",
  outPlayerId: p2["Alpha 1"], nextBatterId: p2["Alpha 3"] });
assert.equal(r.status, 201, JSON.stringify(r.json));
for (let i = 0; i < 4; i++) {
  r = await ball2({});
  assert.equal(r.status, 201, JSON.stringify(r.json));
}
r = await ball2({ nextBowlerId: p2["Beta 12"] });
assert.equal(r.status, 400, "next bowler outside XI refused");
assert.equal(r.json.error.code, "playing_xi_invalid");
r = await ball2({ nextBowlerId: p2["Beta 2"] });
assert.equal(r.status, 201, JSON.stringify(r.json));
assert.equal(r.json.innings[0].legalBalls, 6);
for (let i = 0; i < 6; i++) {
  r = await ball2({});
  assert.equal(r.status, 201, JSON.stringify(r.json));
}
assert.equal(r.json.match.status, "innings_break");
assert.ok(r.json.battingCard.every((x) => !x.name.endsWith(" 12")),
  "scorecard is XI only");
r = await call("POST", `/api/cricket/matches/${match2Id}/second-innings`,
  { as: "scorer", body: { strikerId: p2["Beta 12"],
    nonStrikerId: p2["Beta 2"], bowlerId: p2["Alpha 2"] } });
assert.equal(r.status, 400, "second-innings batter outside XI refused");
r = await call("POST", `/api/cricket/matches/${match2Id}/second-innings`,
  { as: "scorer", body: { strikerId: p2["Beta 1"],
    nonStrikerId: p2["Beta 2"], bowlerId: p2["Alpha 12"] } });
assert.equal(r.status, 400, "second-innings bowler outside XI refused");
r = await call("POST", `/api/cricket/matches/${match2Id}/second-innings`,
  { as: "scorer", body: { strikerId: p2["Beta 1"],
    nonStrikerId: p2["Beta 2"], bowlerId: p2["Alpha 2"] } });
assert.equal(r.status, 201, JSON.stringify(r.json));
innings2Id = r.json.innings[1].id;
r = await ball2({});
assert.equal(r.status, 201, JSON.stringify(r.json));
const editedBallId = r.json.ballId;

// Commentary edit: manager only, non-undone ball, detail returned.
r = await call("POST",
  `/api/cricket/matches/${match2Id}/balls/${editedBallId}/commentary`,
  { as: "member", body: { customCommentary: "Nope." } });
assert.equal(r.status, 403);
r = await call("POST",
  `/api/cricket/matches/${match2Id}/balls/${editedBallId}/commentary`,
  { as: "manager", body: { customCommentary: "Great defence." } });
assert.equal(r.status, 200, JSON.stringify(r.json));
assert.equal(r.json.balls.find((b) => b.id === editedBallId)
  .customCommentary, "Great defence.");
r = await call("POST",
  `/api/cricket/matches/${match2Id}/balls/no-such-ball/commentary`,
  { as: "manager", body: { customCommentary: "Nope." } });
assert.equal(r.status, 404);
r = await call("POST", `/api/cricket/matches/${match2Id}/undo-ball`,
  { as: "scorer", body: { inningsId: innings2Id } });
assert.equal(r.status, 200, JSON.stringify(r.json));
r = await call("POST",
  `/api/cricket/matches/${match2Id}/balls/${editedBallId}/commentary`,
  { as: "manager", body: { customCommentary: "Too late." } });
assert.equal(r.status, 404, "undone ball commentary cannot be edited");
r = await ball2({});
assert.equal(r.status, 201, JSON.stringify(r.json));
const liveBallId = r.json.ballId;
r = await call("POST",
  `/api/cricket/matches/${match2Id}/balls/${liveBallId}/commentary`,
  { as: "scorer", body: { customCommentary: "Still there." } });
assert.equal(r.json.balls.find((b) => b.id === liveBallId)
  .customCommentary, "Still there.");

// Describe / substitute notes, then abandon stores its description.
r = await call("POST", `/api/cricket/matches/${match2Id}/control`,
  { as: "scorer", body: { action: "describe",
    description: "Close finish expected." } });
assert.equal(r.status, 200, JSON.stringify(r.json));
assert.equal(r.json.match.endDescription, "Close finish expected.");
assert.equal(r.json.match.status, "live");
r = await call("POST", `/api/cricket/matches/${match2Id}/control`,
  { as: "manager", body: { action: "substitute",
    note: "Beta 12 is substitute fielder." } });
assert.equal(r.json.match.substituteNote,
  "Beta 12 is substitute fielder.");
r = await call("POST", `/api/cricket/matches/${match2Id}/control`,
  { as: "scorer", body: { action: "abandon",
    description: "Rain stopped play." } });
assert.equal(r.status, 200, JSON.stringify(r.json));
assert.equal(r.json.match.status, "abandoned");
assert.equal(r.json.match.endDescription, "Rain stopped play.",
  "abandon description stored");
assert.equal(r.json.match.substituteNote,
  "Beta 12 is substitute fielder.", "substitute note kept");
r = await call("POST", `/api/cricket/matches/${match2Id}/control`,
  { as: "scorer", body: { action: "describe",
    endDescription: "Match abandoned due to rain." } });
assert.equal(r.json.match.endDescription,
  "Match abandoned due to rain.");

// Completed match: cannot abandon, but end description, substitute
// note and ball commentary can still be saved.
r = await call("POST", `/api/cricket/matches/${matchId}/control`,
  { as: "scorer", body: { action: "abandon",
    description: "Too late." } });
assert.equal(r.status, 400);
assert.equal(r.json.error.code, "match_completed");
r = await call("POST", `/api/cricket/matches/${matchId}/control`,
  { as: "scorer", body: { action: "describe",
    description: "Karachi chased the target." } });
assert.equal(r.status, 200, JSON.stringify(r.json));
assert.equal(r.json.match.status, "completed");
assert.equal(r.json.match.endDescription,
  "Karachi chased the target.");
r = await call("POST", `/api/cricket/matches/${matchId}/control`,
  { as: "manager", body: { action: "substitute",
    substituteNote: "No substitute used." } });
assert.equal(r.json.match.substituteNote, "No substitute used.");
const completedBallId = r.json.balls[0].id;
r = await call("POST",
  `/api/cricket/matches/${matchId}/balls/${completedBallId}/commentary`,
  { as: "manager", body: { customCommentary: "Winning moment." } });
assert.equal(r.status, 200, JSON.stringify(r.json));
assert.equal(r.json.balls.find((b) => b.id === completedBallId)
  .customCommentary, "Winning moment.");
assert.ok(r.json.summaryText.endsWith("Karachi chased the target."),
  "manager end description appended to summary");
// Player of the Match: manager only, from the XI, shown in summary.
r = await call("POST", `/api/cricket/matches/${matchId}/player-of-match`,
  { as: "member", body: { playerId: players.Danish } });
assert.equal(r.status, 403);
r = await call("POST", `/api/cricket/matches/${match2Id}/player-of-match`,
  { as: "scorer", body: { playerId: p2["Alpha 12"] } });
assert.equal(r.status, 400, "POTM must be from the playing XI");
assert.equal(r.json.error.code, "player_not_in_xi");
r = await call("POST", `/api/cricket/matches/${matchId}/player-of-match`,
  { as: "scorer", body: { playerId: players.Danish,
    reason: "14 runs and a wicket" } });
assert.equal(r.status, 200, JSON.stringify(r.json));
assert.equal(r.json.playerOfMatch.name, "Danish");
assert.equal(r.json.match.playerOfMatch.name, "Danish");
assert.equal(r.json.match.playerOfMatchReason, "14 runs and a wicket");
assert.match(r.json.summaryText,
  /Player of the Match: Danish \(14 runs and a wicket\)\./);
assert.ok(r.json.summaryText.endsWith("Karachi chased the target."),
  "end description still appended last");

// Request-supplied match with overs omitted uses the default.
r = await call("POST", "/api/cricket/requests", { as: "member",
  body: {
    eventName: "Default Overs Cup", contactPhone: "+923001234567",
    defaultOvers: 7, managerEmails: ["scorer@gmail.com"],
    teams: [
      { name: "Gamma", players: [
        { name: "G One", category: "B1" },
        { name: "G Two", category: "B2" }] },
      { name: "Delta", players: [
        { name: "D One", category: "B1" },
        { name: "D Two", category: "B2" }] },
    ],
    matches: [{ date: "2099-03-01", time: "10:00",
      teamA: "Gamma", teamB: "Delta", venue: "Somewhere" }],
  } });
assert.equal(r.status, 201, JSON.stringify(r.json));
const request3Id = r.json.request.id;
r = await call("POST", `/api/admin/cricket/requests/${request3Id}/verify`,
  { as: "cricketadmin",
    body: { note: "Called organiser; default overs verified." } });
assert.equal(r.status, 200);
r = await call("POST", `/api/admin/cricket/requests/${request3Id}/decide`,
  { as: "owner1", body: { decision: "approved" } });
assert.equal(r.status, 200, JSON.stringify(r.json));
const event3Id = r.json.eventId;
r = await call("GET", `/api/cricket/events/${event3Id}`,
  { as: "member" });
assert.equal(r.json.defaultOvers, 7);
assert.equal(r.json.matches[0].overs, 7,
  "request match overs omitted uses default");
assert.equal(r.json.matches[0].delayed, false);
const match4Id = r.json.matches[0].id;
const gammaTeam = r.json.teams.find((t) => t.name === "Gamma");
const deltaTeam = r.json.teams.find((t) => t.name === "Delta");
r = await call("GET", `/api/cricket/matches/${match4Id}`, { as: "scorer" });
const p4 = Object.fromEntries(r.json.players.map((p) => [p.name, p.id]));
r = await call("POST", `/api/cricket/matches/${match4Id}/setup`,
  { as: "scorer", body: { tossWinnerTeamId: gammaTeam.id,
    battingFirstTeamId: gammaTeam.id, strikerId: p4["G One"],
    nonStrikerId: p4["G Two"], bowlerId: p4["D One"],
    playingPlayerIds: [p4["G One"], p4["G Two"], p4["D One"]] } });
assert.equal(r.status, 400, "small match needs every squad player");
r = await call("POST", `/api/cricket/matches/${match4Id}/setup`,
  { as: "scorer", body: { tossWinnerTeamId: gammaTeam.id,
    battingFirstTeamId: gammaTeam.id, strikerId: p4["G One"],
    nonStrikerId: p4["G Two"], bowlerId: p4["D One"] } });
assert.equal(r.status, 201, JSON.stringify(r.json));
assert.equal(r.json.players.length, 4,
  "small match XI is all squad players");

// Abandoned / cancelled (no-result) matches are excluded from the
// points table, while recorded balls still feed tournament stats.
r = await call("POST", `/api/cricket/matches/${match3Id}/control`,
  { as: "manager", body: { action: "cancel",
    description: "No result - rain." } });
assert.equal(r.json.match.status, "cancelled");
r = await call("GET", `/api/cricket/events/${event2Id}`, { as: "member" });
assert.equal(r.json.pointsTable.length, 2);
for (const row of r.json.pointsTable) {
  assert.equal(row.played, 0, "abandoned/cancelled excluded");
  assert.equal(row.points, 0);
  assert.equal(row.nrr, 0);
}
assert.equal(r.json.stats.facts.mostWickets.name, "Beta 1");
assert.equal(r.json.suggestedPlayerOfTournament.name, "Beta 1");
// Event rules + Player of the Tournament: manager only, squad only.
r = await call("POST", `/api/cricket/events/${event2Id}/rules`,
  { as: "member", body: { rulesDescription: "Nope." } });
assert.equal(r.status, 403);
r = await call("POST", `/api/cricket/events/${event2Id}/rules`,
  { as: "scorer",
    body: { rulesDescription: "League rules: 2 points for a win." } });
assert.equal(r.status, 200, JSON.stringify(r.json));
assert.equal(r.json.rulesDescription, "League rules: 2 points for a win.");
r = await call("POST",
  `/api/cricket/events/${event2Id}/player-of-tournament`,
  { as: "member", body: { playerId: p2["Alpha 3"] } });
assert.equal(r.status, 403);
r = await call("POST",
  `/api/cricket/events/${event2Id}/player-of-tournament`,
  { as: "scorer", body: { playerId: players.Danish } });
assert.equal(r.status, 400, "POTT must be from the event squads");
r = await call("POST",
  `/api/cricket/events/${event2Id}/player-of-tournament`,
  { as: "scorer", body: { playerId: p2["Alpha 3"],
    reason: "Manager choice" } });
assert.equal(r.status, 200, JSON.stringify(r.json));
assert.equal(r.json.playerOfTournament.name, "Alpha 3");
assert.equal(r.json.suggestedPlayerOfTournament.name, "Beta 1",
  "suggestion stays stats-based");
r = await call("GET", `/api/cricket/events/${event2Id}`, { as: "member" });
assert.equal(r.json.playerOfTournament.name, "Alpha 3");
assert.equal(r.json.event.playerOfTournament.reason, "Manager choice");
assert.equal(r.json.rulesDescription, "League rules: 2 points for a win.");
r = await call("GET", "/api/cricket", { as: "member" });
const event2Home = r.json.events.find((e) => e.id === event2Id);
assert.equal(event2Home.rulesDescription,
  "League rules: 2 points for a win.");
assert.equal(event2Home.playerOfTournament.name, "Alpha 3");

// Rain revision + all-out NRR + revised target (event 4).
// Match 1: all out counts the full allocation. Match 2: live
// revised overs/target ends the chase immediately, and NRR credits
// the side batting first with revisedTarget-1 off the chase
// allocation.
const rainSquad = (prefix) => Array.from({ length: 11 }, (_, i) => ({
  name: `${prefix}${i + 1}`, category: "B2",
}));
r = await call("POST", "/api/cricket/requests", { as: "organizer",
  body: {
    eventName: "Rain Cup", contactPhone: "+923001234567",
    defaultOvers: 10, rulesDescription: "Rain rules apply.",
    managerEmails: ["scorer@gmail.com", "manager@gmail.com"],
    teams: [
      { name: "Rain Alpha", players: rainSquad("RA") },
      { name: "Rain Beta", players: rainSquad("RB") },
    ],
    matches: [
      { date: "2099-04-01", time: "10:00", teamA: "Rain Alpha",
        teamB: "Rain Beta", overs: 10 },
      { date: "2099-04-02", time: "10:00", teamA: "Rain Alpha",
        teamB: "Rain Beta", overs: 10 },
    ],
  } });
assert.equal(r.status, 201, JSON.stringify(r.json));
const request4Id = r.json.request.id;
r = await call("POST", `/api/admin/cricket/requests/${request4Id}/verify`,
  { as: "cricketadmin",
    body: { note: "Called organiser; rain rules verified." } });
assert.equal(r.status, 200);
r = await call("POST", `/api/admin/cricket/requests/${request4Id}/decide`,
  { as: "owner1", body: { decision: "approved" } });
assert.equal(r.status, 200, JSON.stringify(r.json));
const event4Id = r.json.eventId;
r = await call("GET", `/api/cricket/events/${event4Id}`, { as: "scorer" });
assert.equal(r.json.rulesDescription, "Rain rules apply.");
const rainAlpha = r.json.teams.find((t) => t.name === "Rain Alpha");
const rainBeta = r.json.teams.find((t) => t.name === "Rain Beta");
const rainMatch1 = r.json.matches.find((m) => m.date === "2099-04-01");
const rainMatch2 = r.json.matches.find((m) => m.date === "2099-04-02");
// Adjust validation: note required, target not yet, manager only.
r = await call("POST", `/api/cricket/matches/${rainMatch1.id}/adjust`,
  { as: "member", body: { revisedOvers: 2, note: "Rain" } });
assert.equal(r.status, 403);
r = await call("POST", `/api/cricket/matches/${rainMatch1.id}/adjust`,
  { as: "scorer", body: { revisedOvers: 2 } });
assert.equal(r.status, 400);
assert.equal(r.json.error.code, "revision_note_required");
r = await call("POST", `/api/cricket/matches/${rainMatch1.id}/adjust`,
  { as: "scorer", body: { revisedTarget: 20, note: "Rain" } });
assert.equal(r.status, 400);
assert.equal(r.json.error.code, "target_not_adjustable");
r = await call("POST", `/api/cricket/matches/${rainMatch1.id}/adjust`,
  { as: "scorer", body: { revisedOvers: 2, note: "Rain shortened" } });
assert.equal(r.status, 200, JSON.stringify(r.json));
assert.equal(r.json.match.overs, 2, "effective overs revised");
assert.equal(r.json.match.originalOvers, 10);
assert.equal(r.json.match.revisedOvers, 2);
assert.equal(r.json.match.revisionNote, "Rain shortened");
const rp = Object.fromEntries(r.json.players.map((p) => [p.name, p.id]));
const rainXi = Object.values(rp);
let rainBallNo = 0;
async function rainBall(matchId, inningsId, body) {
  rainBallNo++;
  return call("POST", `/api/cricket/matches/${matchId}/balls`,
    { as: "scorer", body: { clientBallId: `rain-${rainBallNo}`,
      inningsId, runsOffBat: 0, extras: 0, extraType: "None",
      isWicket: false, ...body } });
}
r = await call("POST", `/api/cricket/matches/${rainMatch1.id}/setup`,
  { as: "scorer", body: { tossWinnerTeamId: rainAlpha.id,
    battingFirstTeamId: rainAlpha.id, strikerId: rp.RA1,
    nonStrikerId: rp.RA2, bowlerId: rp.RB1,
    playingPlayerIds: rainXi } });
assert.equal(r.status, 201, JSON.stringify(r.json));
assert.equal(r.json.innings[0].allocatedOvers, 2);
let rainInn = r.json.innings[0].id;
r = await rainBall(rainMatch1.id, rainInn, { runsOffBat: 6 });
assert.equal(r.status, 201, JSON.stringify(r.json));
for (let wicket = 1; wicket <= 10; wicket++) {
  const outName = wicket === 1 ? "RA1" : `RA${wicket + 1}`;
  const body = { isWicket: true, wicketType: "Bowled",
    outPlayerId: rp[outName] };
  if (wicket < 10) body.nextBatterId = rp[`RA${wicket + 2}`];
  if (wicket === 5) body.nextBowlerId = rp.RB2; // over 1 ends
  r = await rainBall(rainMatch1.id, rainInn, body);
  assert.equal(r.status, 201, JSON.stringify(r.json));
}
assert.equal(r.json.match.status, "innings_break");
assert.equal(r.json.innings[0].runs, 6);
assert.equal(r.json.innings[0].wickets, 10);
assert.equal(r.json.innings[0].legalBalls, 11, "all out before 2 overs");
r = await call("POST",
  `/api/cricket/matches/${rainMatch1.id}/second-innings`,
  { as: "scorer", body: { strikerId: rp.RB1,
    nonStrikerId: rp.RB2, bowlerId: rp.RA1 } });
assert.equal(r.status, 201, JSON.stringify(r.json));
rainInn = r.json.innings[1].id;
r = await rainBall(rainMatch1.id, rainInn, { runsOffBat: 6 });
assert.equal(r.status, 201, JSON.stringify(r.json));
r = await rainBall(rainMatch1.id, rainInn, { runsOffBat: 1 });
assert.equal(r.json.match.status, "completed");
const rainBetaEffect1 = r.json.summary.pointsEffect
  .find((e) => e.team === "Rain Beta");
assert.equal(rainBetaEffect1.points, 2);
assert.equal(rainBetaEffect1.matchNrr, 18,
  "all-out innings counts full 2 overs: 7/(2/6) - 6/2");
r = await call("POST", `/api/cricket/matches/${rainMatch1.id}/adjust`,
  { as: "scorer", body: { revisedOvers: 5, note: "Too late" } });
assert.equal(r.status, 400, "completed match cannot be adjusted");

// Match 2: Beta 60/0 in 5 revised overs, Alpha 21/0 in 1 over,
// then a live revised target of 21 ends the match at once.
r = await call("POST", `/api/cricket/matches/${rainMatch2.id}/control`,
  { as: "manager", body: { action: "adjust", revisedOvers: 5,
    note: "Rain shortened" } });
assert.equal(r.status, 200, JSON.stringify(r.json));
assert.equal(r.json.match.revisedOvers, 5);
r = await call("POST", `/api/cricket/matches/${rainMatch2.id}/setup`,
  { as: "scorer", body: { tossWinnerTeamId: rainBeta.id,
    battingFirstTeamId: rainBeta.id, strikerId: rp.RB1,
    nonStrikerId: rp.RB2, bowlerId: rp.RA1,
    playingPlayerIds: rainXi } });
assert.equal(r.status, 201, JSON.stringify(r.json));
rainInn = r.json.innings[0].id;
for (let over = 0; over < 5; over++) {
  for (let ballInOver = 0; ballInOver < 6; ballInOver++) {
    const body = { runsOffBat: 2 };
    if (ballInOver === 5 && over < 4) {
      body.nextBowlerId = over % 2 === 0 ? rp.RA2 : rp.RA1;
    }
    r = await rainBall(rainMatch2.id, rainInn, body);
    assert.equal(r.status, 201, JSON.stringify(r.json));
  }
}
assert.equal(r.json.match.status, "innings_break");
assert.equal(r.json.innings[0].runs, 60);
r = await call("POST",
  `/api/cricket/matches/${rainMatch2.id}/second-innings`,
  { as: "scorer", body: { strikerId: rp.RA1,
    nonStrikerId: rp.RA2, bowlerId: rp.RB1 } });
assert.equal(r.status, 201, JSON.stringify(r.json));
assert.equal(r.json.innings[1].targetRuns, 61);
assert.equal(r.json.innings[1].allocatedOvers, 5);
rainInn = r.json.innings[1].id;
for (const [index, runsOffBat] of [6, 6, 6, 1, 1, 1].entries()) {
  r = await rainBall(rainMatch2.id, rainInn,
    { runsOffBat, ...(index === 5 ? { nextBowlerId: rp.RB2 } : {}) });
  assert.equal(r.status, 201, JSON.stringify(r.json));
}
assert.equal(r.json.innings[1].runs, 21);
r = await call("POST", `/api/cricket/matches/${rainMatch2.id}/adjust`,
  { as: "scorer", body: { revisedOvers: 2, revisedTarget: 21,
    note: "Rain: revised target" } });
assert.equal(r.status, 200, JSON.stringify(r.json));
assert.equal(r.json.match.status, "completed",
  "revised target already reached ends the match");
assert.match(r.json.match.resultText, /Rain Alpha won/);
assert.equal(r.json.match.revisedTarget, 21);
assert.equal(r.json.match.revisionNote, "Rain: revised target");
const rainAlphaEffect2 = r.json.summary.pointsEffect
  .find((e) => e.team === "Rain Alpha");
assert.equal(rainAlphaEffect2.points, 2);
assert.equal(rainAlphaEffect2.matchNrr, 11,
  "21/1 over - (21-1)/2 overs credited");
assert.match(r.json.summaryText, /Revised match: 2 overs, target 21/);
r = await call("POST",
  `/api/cricket/matches/${rainMatch2.id}/player-of-match`,
  { as: "manager", body: { playerId: rp.RA1, reason: "Fast chase" } });
assert.equal(r.status, 200, JSON.stringify(r.json));
assert.equal(r.json.playerOfMatch.name, "RA1");

// Combined table: one win each (2 points each), so NRR decides
// the order; cumulative NRR uses all-out full allocation and the
// revised-target credit.
r = await call("GET", `/api/cricket/events/${event4Id}`, { as: "member" });
assert.equal(r.json.pointsTable[0].team, "Rain Beta");
assert.equal(r.json.pointsTable[0].played, 2);
assert.equal(r.json.pointsTable[0].won, 1);
assert.equal(r.json.pointsTable[0].points, 2);
assert.equal(r.json.pointsTable[0].nrr, 2.571);
assert.equal(r.json.pointsTable[1].team, "Rain Alpha");
assert.equal(r.json.pointsTable[1].won, 1);
assert.equal(r.json.pointsTable[1].points, 2);
assert.equal(r.json.pointsTable[1].runsFor, 27);
assert.equal(r.json.pointsTable[1].oversFacedText, "3.0");
assert.equal(r.json.pointsTable[1].runsAgainst, 27);
assert.equal(r.json.pointsTable[1].oversBowledText, "2.2");
assert.equal(r.json.pointsTable[1].nrr, -2.571);
assert.equal(r.json.stats.facts.mostRuns.name, "RB1");
assert.equal(r.json.stats.facts.mostRuns.runs, 43);
assert.equal(r.json.stats.facts.highestIndividualScore.name, "RB1");
assert.equal(r.json.stats.facts.highestIndividualScore.runs, 36);
assert.equal(r.json.stats.facts.bestBowlingInnings.name, "RB2");
assert.equal(r.json.stats.facts.bestBowlingInnings.wickets, 5);
assert.equal(r.json.stats.facts.bestBowlingInnings.runsConceded, 0);
assert.equal(r.json.stats.facts.mostWickets.name, "RB2");
assert.equal(r.json.stats.facts.mostSixes.name, "RA1");
assert.equal(r.json.stats.facts.mostSixes.sixes, 4);
assert.equal(r.json.stats.facts.mostFours, null);
assert.equal(r.json.suggestedPlayerOfTournament.name, "RB1");
r = await call("POST",
  `/api/cricket/events/${event4Id}/player-of-tournament`,
  { as: "scorer", body: { playerId: rp.RB2,
    reason: "Best bowling" } });
assert.equal(r.status, 200, JSON.stringify(r.json));
assert.equal(r.json.playerOfTournament.name, "RB2");
assert.equal(r.json.suggestedPlayerOfTournament.name, "RB1");

// Live first-innings shortening to the overs already bowled ends
// the innings; a break-time revised target then sets the chase.
r = await call("POST", `/api/cricket/events/${event4Id}/matches`,
  { as: "manager", body: { teamAId: rainAlpha.id,
    teamBId: rainBeta.id, date: "2099-04-03", time: "10:00",
    overs: 2 } });
assert.equal(r.status, 201, JSON.stringify(r.json));
const rainMatch3 = r.json.match;
r = await call("POST", `/api/cricket/matches/${rainMatch3.id}/setup`,
  { as: "scorer", body: { tossWinnerTeamId: rainAlpha.id,
    battingFirstTeamId: rainAlpha.id, strikerId: rp.RA1,
    nonStrikerId: rp.RA2, bowlerId: rp.RB1,
    playingPlayerIds: rainXi } });
assert.equal(r.status, 201, JSON.stringify(r.json));
rainInn = r.json.innings[0].id;
for (let i = 0; i < 6; i++) {
  r = await rainBall(rainMatch3.id, rainInn,
    { runsOffBat: 1, ...(i === 5 ? { nextBowlerId: rp.RB2 } : {}) });
  assert.equal(r.status, 201, JSON.stringify(r.json));
}
r = await call("POST", `/api/cricket/matches/${rainMatch3.id}/adjust`,
  { as: "scorer", body: { revisedOvers: 1, note: "Rain" } });
assert.equal(r.status, 200, JSON.stringify(r.json));
assert.equal(r.json.match.status, "innings_break");
r = await call("POST", `/api/cricket/matches/${rainMatch3.id}/adjust`,
  { as: "manager", body: { revisedOvers: 1, revisedTarget: 5,
    note: "Rain: revised target" } });
assert.equal(r.status, 200, JSON.stringify(r.json));
assert.equal(r.json.match.targetRuns, 5);
r = await call("POST",
  `/api/cricket/matches/${rainMatch3.id}/second-innings`,
  { as: "scorer", body: { strikerId: rp.RB1,
    nonStrikerId: rp.RB2, bowlerId: rp.RA1 } });
assert.equal(r.status, 201, JSON.stringify(r.json));
assert.equal(r.json.innings[1].targetRuns, 5,
  "break revised target overrides total + 1");
assert.equal(r.json.innings[1].allocatedOvers, 1);
rainInn = r.json.innings[1].id;
r = await rainBall(rainMatch3.id, rainInn, { runsOffBat: 4 });
assert.equal(r.status, 201, JSON.stringify(r.json));
r = await rainBall(rainMatch3.id, rainInn, { runsOffBat: 1 });
assert.equal(r.json.match.status, "completed");
assert.equal(r.json.summary.pointsEffect
  .find((e) => e.team === "Rain Beta").matchNrr, 11);

// Tie: 1 point each.
r = await call("POST", `/api/cricket/events/${event4Id}/matches`,
  { as: "manager", body: { teamAId: rainAlpha.id,
    teamBId: rainBeta.id, date: "2099-04-04", time: "10:00",
    overs: 1 } });
const rainMatch4 = r.json.match;
r = await call("POST", `/api/cricket/matches/${rainMatch4.id}/setup`,
  { as: "scorer", body: { tossWinnerTeamId: rainAlpha.id,
    battingFirstTeamId: rainAlpha.id, strikerId: rp.RA1,
    nonStrikerId: rp.RA2, bowlerId: rp.RB1,
    playingPlayerIds: rainXi } });
rainInn = r.json.innings[0].id;
for (let i = 0; i < 6; i++) {
  r = await rainBall(rainMatch4.id, rainInn, { runsOffBat: 1 });
  assert.equal(r.status, 201, JSON.stringify(r.json));
}
r = await call("POST",
  `/api/cricket/matches/${rainMatch4.id}/second-innings`,
  { as: "scorer", body: { strikerId: rp.RB1,
    nonStrikerId: rp.RB2, bowlerId: rp.RA1 } });
rainInn = r.json.innings[1].id;
for (let i = 0; i < 6; i++) {
  r = await rainBall(rainMatch4.id, rainInn, { runsOffBat: 1 });
  assert.equal(r.status, 201, JSON.stringify(r.json));
}
assert.equal(r.json.match.status, "completed");
assert.match(r.json.match.resultText, /tied/);
for (const effect of r.json.summary.pointsEffect) {
  assert.equal(effect.points, 1, "tie gives 1 point each");
  assert.equal(effect.tied, 1);
}


// Sighted cricket: role/profile, normal rules, no categories or
// category awards; format/default overs; no-ball reason/free hit;
// early innings end with description and revised chase.
r = await call("POST", "/api/cricket/requests", { as: "organizer",
  body: { eventName: "Sighted Cup", description: "Open",
    contactPhone: "+923001234567", matchType: "open",
    format: "odi", managerEmails: ["scorer@gmail.com"],
    teams: [
      { name: "Sighted Alpha", players: [
        { name: "SA1", role: "Wicketkeeper-batter",
          battingHand: "Right-hand bat",
          bowlingStyle: "Does not bowl" },
        { name: "SA2", role: "All-rounder",
          battingHand: "Left-hand bat", bowlingStyle: "Leg-spin",
          bowlingAction: "Run-up bowler" }] },
      { name: "Sighted Beta", players: [
        { name: "SB1", role: "Batter",
          battingHand: "Right-hand bat" },
        { name: "SB2", role: "Bowler", bowlingStyle: "Fast",
          bowlingAction: "Standing bowler" }] }],
    matches: [{ teamA: "Sighted Alpha", teamB: "Sighted Beta",
      date: "2099-05-01", time: "10:00", format: "custom",
      overs: 2, stage: "league" }] } });
assert.equal(r.status, 201, JSON.stringify(r.json));
assert.equal(r.json.request.matchType, "open");
assert.equal(r.json.request.defaultOvers, 50);
const sightedRequestId = r.json.request.id;
r = await call("POST",
  `/api/admin/cricket/requests/${sightedRequestId}/verify`,
  { as: "cricketadmin", body: { note: "Verified by call" } });
assert.equal(r.status, 200, JSON.stringify(r.json));
r = await call("POST",
  `/api/admin/cricket/requests/${sightedRequestId}/decide`,
  { as: "owner1", body: { decision: "approved" } });
assert.equal(r.status, 200, JSON.stringify(r.json));
const sightedEventId = r.json.eventId;
r = await call("GET", `/api/cricket/events/${sightedEventId}`,
  { as: "member" });
assert.equal(r.json.event.matchType, "open");
assert.equal(r.json.event.format, "odi");
assert.deepEqual(r.json.playerOfTournamentByCategory, {});
assert.equal(r.json.teams[0].players[0].category, "");
assert.equal(r.json.teams[0].players[0].role,
  "Wicketkeeper-batter");
const sightedMatch = r.json.matches[0];
assert.equal(sightedMatch.format, "custom");
assert.equal(sightedMatch.overs, 2);
const sp = {};
for (const team of r.json.teams) {
  for (const player of team.players) sp[player.name] = player.id;
}
const sightedTeams = Object.fromEntries(
  r.json.teams.map((t) => [t.name, t.id]));
r = await call("POST",
  `/api/cricket/events/${sightedEventId}/player-of-tournament`,
  { as: "scorer", body: { playerId: sp.SA1, category: "B1" } });
assert.equal(r.status, 400);
assert.equal(r.json.error.code, "category_award_not_available");
r = await call("POST", `/api/cricket/matches/${sightedMatch.id}/setup`,
  { as: "scorer", body: {
    tossWinnerTeamId: sightedTeams["Sighted Alpha"],
    battingFirstTeamId: sightedTeams["Sighted Alpha"],
    strikerId: sp.SA1, nonStrikerId: sp.SA2, bowlerId: sp.SB2,
    playingPlayerIds: [sp.SA1, sp.SA2, sp.SB1, sp.SB2] } });
assert.equal(r.status, 201, JSON.stringify(r.json));
assert.equal(r.json.players[0].category, "");
let sightedInn = r.json.innings[0].id;
let ballSeq = 0;
const sightedBall = (body) => call("POST",
  `/api/cricket/matches/${sightedMatch.id}/balls`,
  { as: "scorer", body: { clientBallId: `sighted-${++ballSeq}`,
    inningsId: sightedInn, runsOffBat: 0, extras: 0,
    extraType: "None", isWicket: false, ...body } });
r = await sightedBall({ extraType: "No Ball", extras: 1 });
assert.equal(r.status, 400);
assert.equal(r.json.error.code, "no_ball_reason_required");
r = await sightedBall({ extraType: "No Ball", extras: 1,
  noBallReason: "Front-foot overstep" });
assert.equal(r.status, 201, JSON.stringify(r.json));
assert.match(r.json.commentary,
  /No-ball reason: Front-foot overstep\. Free hit next ball/);
assert.equal(r.json.innings[0].freeHitNext, true);
r = await sightedBall({ isWicket: true, wicketType: "Bowled",
  outPlayerId: sp.SA1, nextBatterId: sp.SA2 });
assert.equal(r.status, 400, "bowled cannot happen on free hit");
r = await sightedBall({ runsOffBat: 4 });
assert.equal(r.status, 201, JSON.stringify(r.json));
assert.equal(r.json.innings[0].runs, 5, "no double runs sighted");
r = await call("POST", `/api/cricket/matches/${sightedMatch.id}/control`,
  { as: "scorer", body: { action: "end_innings",
    description: "Rain ended the innings early.",
    revisedOvers: 1, revisedTarget: 6 } });
assert.equal(r.status, 200, JSON.stringify(r.json));
assert.equal(r.json.match.status, "innings_break");
assert.equal(r.json.innings[0].endedEarly, true);
assert.match(r.json.innings[0].endDescription, /Rain ended/);
r = await call("POST",
  `/api/cricket/matches/${sightedMatch.id}/second-innings`,
  { as: "scorer", body: { strikerId: sp.SB1,
    nonStrikerId: sp.SB2, bowlerId: sp.SA2,
    revisedOvers: 1, revisedTarget: 6,
    inningsDescription: "Rain analysis complete." } });
assert.equal(r.status, 201, JSON.stringify(r.json));
assert.equal(r.json.innings[1].allocatedOvers, 1);
assert.equal(r.json.innings[1].targetRuns, 6);
sightedInn = r.json.innings[1].id;
r = await sightedBall({ runsOffBat: 6 });
assert.equal(r.json.match.status, "completed");
assert.match(r.json.match.resultText, /Sighted Beta won/);
assert.equal(r.json.summary.pointsEffect
  .find((e) => e.team === "Sighted Beta").points, 2);


// International event, host/team countries, planned matches,
// structure, match number and always-available match update.
r = await call("POST", "/api/cricket/requests", { as: "organizer",
  body: { eventName: "Blind World Cup", contactPhone: "+923001234567",
    level: "international", competitionType: "tournament",
    hostName: "Pakistan Blind Cricket", hostCountry: "Pakistan",
    plannedMatches: 3, matchType: "blind", format: "t20",
    managerEmails: ["scorer@gmail.com"],
    teams: [
      { name: "Pakistan", country: "Pakistan", players: [
        { name: "P1", category: "B1", role: "All-rounder",
          bowlingStyle: "Right-arm underarm",
          bowlingAction: "Standing bowler" },
        { name: "P2", category: "B2" }] },
      { name: "India", country: "India", players: [
        { name: "I1", category: "B1" }, { name: "I2", category: "B3" }] }],
    matches: [{ teamA: "Pakistan", teamB: "India",
      date: "2099-06-01", time: "10:00", format: "t20" }] } });
assert.equal(r.status, 201, JSON.stringify(r.json));
assert.equal(r.json.request.level, "international");
assert.equal(r.json.request.plannedMatches, 3);
const intlRequestId = r.json.request.id;
await call("POST", `/api/admin/cricket/requests/${intlRequestId}/verify`,
  { as: "cricketadmin", body: { note: "Host verified by call" } });
r = await call("POST", `/api/admin/cricket/requests/${intlRequestId}/decide`,
  { as: "owner1", body: { decision: "approved" } });
assert.equal(r.status, 200, JSON.stringify(r.json));
r = await call("GET", `/api/cricket/events/${r.json.eventId}`,
  { as: "member" });
assert.equal(r.json.event.level, "international");
assert.equal(r.json.event.hostCountry, "Pakistan");
assert.equal(r.json.teams.find((t) => t.name === "Pakistan").country, "Pakistan");
assert.equal(r.json.matches[0].matchNumber, 1);
const intlMatch = r.json.matches[0];
r = await call("POST", `/api/cricket/matches/${intlMatch.id}/control`,
  { as: "scorer", body: { action: "match_update",
    updateType: "weather", update: "Rain delay, covers are on.",
    weather: "Light rain", groundCondition: "Wet outfield",
    date: "2099-06-02", time: "11:00" } });
assert.equal(r.status, 200, JSON.stringify(r.json));
assert.equal(r.json.match.latestUpdate, "Rain delay, covers are on.");
assert.equal(r.json.match.weather, "Light rain");
assert.equal(r.json.match.date, "2099-06-02");

// Migration columns exist and the new actions were audited.
const eventCols = sqlite.prepare(
  "PRAGMA table_info(cricket_events)").all().map((c) => c.name);
for (const col of ["default_overs", "rules_description",
  "player_of_tournament_id", "player_of_tournament_reason",
  "match_type", "format"]) {
  assert.ok(eventCols.includes(col), `migration column ${col}`);
}
const matchCols = sqlite.prepare(
  "PRAGMA table_info(cricket_matches)").all().map((c) => c.name);
for (const col of ["schedule_note", "end_description",
  "substitute_note", "revised_overs", "revised_target",
  "revision_note", "player_of_match_id", "player_of_match_reason"]) {
  assert.ok(matchCols.includes(col), `migration column ${col}`);
}
const inningsCols = sqlite.prepare(
  "PRAGMA table_info(cricket_innings)").all().map((c) => c.name);
assert.ok(inningsCols.includes("allocated_overs"));
for (const col of ["end_description", "ended_early", "ended_by",
  "free_hit_next"]) assert.ok(inningsCols.includes(col), col);
const auditActions = new Set(sqlite.prepare(
  "SELECT action FROM cricket_audit").all().map((a) => a.action));
for (const action of ["match_added", "match_schedule_updated",
  "ball_commentary_updated", "match_abandoned",
  "match_end_description_updated", "match_substitute_note_updated",
  "match_adjusted", "player_of_match_selected",
  "player_of_tournament_selected", "event_rules_updated",
  "innings_ended_early"]) {
  assert.ok(auditActions.has(action), `audit action ${action}`);
}
// ---- 2026-12-28 owner orders: section name, Blind/Sighted
// inside, blind bowling only, optional planned matches,
// event-name rule told clearly, matches after approval,
// live on top and upcoming separate in order.
assert.equal(CRICKET_LABEL, "Live Cricket Matches");
for (const sighted of ["Fast", "Medium-fast", "Medium",
    "Spinner", "Off-spin", "Leg-spin", "Left-arm orthodox",
    "Left-arm wrist-spin", "Slow left-arm"]) {
  assert.ok(!BLIND_BOWLING_STYLES.includes(sighted),
    `blind styles must not include ${sighted}`);
  assert.ok(BOWLING_STYLES.includes(sighted),
    `sighted styles keep ${sighted}`);
}
assert.deepEqual(BLIND_BOWLING_STYLES, ["Does not bowl",
  "Right-arm underarm", "Left-arm underarm",
  "Other bowling style"]);
assert.equal(cleanBowlingStyle("Fast", "blind"), "",
  "stored sighted style never shown on a blind player");
assert.equal(cleanBowlingStyle("Left-arm underarm", "blind"),
  "Left-arm underarm");
assert.equal(cleanBowlingStyle("Fast", "open"), "Fast");

const req20261228 = (over) => ({
  eventName: "Optional Cup", contactPhone: "+923001234567",
  matchType: "blind", format: "t20",
  managerEmails: ["scorer@gmail.com"],
  teams: [
    { name: "Opt Alpha", players: [
      { name: "OA1", category: "B1",
        bowlingStyle: "Right-arm underarm",
        bowlingAction: "Run-up bowler" },
      { name: "OA2", category: "B2" }] },
    { name: "Opt Beta", players: [
      { name: "OB1", category: "B1" },
      { name: "OB2", category: "B3",
        bowlingStyle: "Left-arm underarm",
        bowlingAction: "Standing bowler" }] }],
  matches: [],
  ...over,
});
// One-letter event name: refused with the rule in the message.
r = await call("POST", "/api/cricket/requests", { as: "taggedadminmember",
  body: req20261228({ eventName: "Z" }) });
assert.equal(r.status, 400, JSON.stringify(r.json));
assert.equal(r.json.error.code, "event_name_required");
assert.match(r.json.error.message, /at least 3 characters/);
// Sighted bowling style in a blind event: refused, rule told.
r = await call("POST", "/api/cricket/requests", { as: "taggedadminmember",
  body: req20261228({ teams: [
    { name: "Opt Alpha", players: [
      { name: "OA1", category: "B1", bowlingStyle: "Fast" },
      { name: "OA2", category: "B2" }] },
    { name: "Opt Beta", players: [
      { name: "OB1", category: "B1" },
      { name: "OB2", category: "B3" }] }] }) });
assert.equal(r.status, 400, JSON.stringify(r.json));
assert.equal(r.json.error.code, "bowling_style_invalid");
assert.match(r.json.error.message, /underarm/);
// Filled-in planned number outside 1-100: refused, optional told.
r = await call("POST", "/api/cricket/requests", { as: "taggedadminmember",
  body: req20261228({ plannedMatches: 101 }) });
assert.equal(r.status, 400, JSON.stringify(r.json));
assert.equal(r.json.error.code, "planned_matches_invalid");
assert.match(r.json.error.message, /optional.*Leave it empty/);
// Optional planned matches: 0 accepted (the friend's case).
r = await call("POST", "/api/cricket/requests", { as: "taggedadminmember",
  body: req20261228({ plannedMatches: 0 }) });
assert.equal(r.status, 201, JSON.stringify(r.json));
assert.equal(r.json.request.plannedMatches, 0);
// Optional planned matches: empty accepted, no matches yet.
r = await call("POST", "/api/cricket/requests", { as: "taggedadminmember",
  body: req20261228({ eventName: "Empty Planned Cup",
    plannedMatches: "" }) });
assert.equal(r.status, 201, JSON.stringify(r.json));
assert.equal(r.json.request.plannedMatches, 0);

// Home: live on top, upcoming separate and in date/time
// order, Blind and Sighted events both inside.
r = await call("GET", "/api/cricket", { as: "member" });
assert.equal(r.status, 200, JSON.stringify(r.json));
assert.equal(r.json.feature, "Live Cricket Matches");
assert.ok(r.json.liveMatches.every((m) =>
  ["live", "innings_break"].includes(m.status)));
assert.ok(r.json.upcomingMatches.length > 0);
assert.ok(r.json.upcomingMatches.every((m) =>
  m.status === "scheduled"));
const upcomingKeys = r.json.upcomingMatches.map((m) =>
  `${m.date} ${m.time}`);
assert.deepEqual(upcomingKeys, [...upcomingKeys].sort(),
  "upcoming matches stay in date and time order");
assert.ok(r.json.events.some((e) => e.matchType === "blind"
  && e.matchTypeLabel === "Blind Cricket"));
assert.ok(r.json.events.some((e) => e.matchType === "open"
  && e.matchTypeLabel === "Sighted Cricket"));

// Matches addable after approval, validation messages clear,
// and the added match appears separately in Upcoming.
r = await call("POST",
  `/api/cricket/events/${sightedEventId}/matches`,
  { as: "scorer", body: { teamAId: sightedTeams["Sighted Alpha"],
    teamBId: sightedTeams["Sighted Beta"],
    date: "25-12-2099", time: "10:00", overs: 2 } });
assert.equal(r.status, 400, JSON.stringify(r.json));
assert.equal(r.json.error.code, "match_date_invalid");
assert.match(r.json.error.message, /2026-12-25/);
r = await call("POST",
  `/api/cricket/events/${sightedEventId}/matches`,
  { as: "scorer", body: { teamAId: sightedTeams["Sighted Alpha"],
    teamBId: sightedTeams["Sighted Beta"],
    date: "2099-12-25", time: "25:00", overs: 2 } });
assert.equal(r.status, 400, JSON.stringify(r.json));
assert.equal(r.json.error.code, "match_time_invalid");
assert.match(r.json.error.message, /24-hour/);
r = await call("POST",
  `/api/cricket/events/${sightedEventId}/matches`,
  { as: "scorer", body: { teamAId: sightedTeams["Sighted Alpha"],
    teamBId: sightedTeams["Sighted Beta"],
    date: "2099-12-25", time: "10:00", overs: 2 } });
assert.equal(r.status, 201, JSON.stringify(r.json));
assert.equal(r.json.match.status, "scheduled");
const addedAfterApprovalId = r.json.match.id;
r = await call("GET", `/api/cricket/events/${sightedEventId}`,
  { as: "member" });
assert.ok(r.json.upcomingMatches.some((m) =>
  m.id === addedAfterApprovalId),
  "match added after approval is in Upcoming");
assert.ok(r.json.completedMatches.length > 0);
const rank = { live: 0, innings_break: 1, scheduled: 2,
  completed: 3, abandoned: 4, cancelled: 5 };
const ranks = r.json.matches.map((m) => rank[m.status]);
assert.deepEqual(ranks, [...ranks].sort((a, b) => a - b),
  "event matches: live first, then upcoming, then completed");

console.log("cricket.test.mjs: all checks passed");
