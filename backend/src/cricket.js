// Live Blind Cricket Matches (owner order 2026-12-19).
// Members request an event/series; only the Owner approves, after a
// recorded call verification. Appointed event managers/scorers (approved BCW
// members) record ball by ball; commentary is English. History is
// retained so completed matches stay readable. Feature control key
// "live-blind-cricket" starts OFF (coming soon) until the owner
// turns it on after phone testing.
import {
  ApiError, ok, readBody, cleanString, pick, nowIso, clientIp,
  normalizeEmail, normalizeWhatsapp, isValidWhatsapp,
} from "./util.js";
import {
  all, first, run, rateLimit, logSecurityEvent, assertFeatureOn,
  assertApprovalRequestsAllowed,
} from "./db.js";
import { requireApprovedUser } from "./auth.js";
import { requireAdmin, requireOwner, requirePermission } from "./admin.js";
import {
  schedulePush, sendPushToTokens, userTokenRows, adminTokenRows,
  ensurePushTables,
} from "./push.js";

export const CRICKET_FEATURE_KEY = "live-blind-cricket";
export const CRICKET_LABEL = "Live Blind Cricket Matches";
const WICKET_TYPES = ["Bowled", "Caught", "LBW", "Run Out", "Stumped",
  "Hit Wicket", "Retired Hurt", "Retired Out"];
const EXTRA_TYPES = ["None", "Wide", "No Ball", "Bye", "Leg Bye"];

let tablesReady = false;
export async function ensureCricketTables(env) {
  if (tablesReady) return;
  const stmts = [
    `CREATE TABLE IF NOT EXISTS cricket_requests (
      id TEXT PRIMARY KEY, requester_id TEXT NOT NULL,
      contact_phone TEXT NOT NULL, event_name TEXT NOT NULL,
      description TEXT NOT NULL DEFAULT '', scorer_user_id TEXT NOT NULL,
      payload_json TEXT NOT NULL,
      status TEXT NOT NULL DEFAULT 'pending'
        CHECK (status IN ('pending','approved','rejected','changes_requested','cancelled')),
      verified_by TEXT, verified_at TEXT, verification_note TEXT,
      rejection_reason TEXT, reviewed_by TEXT, reviewed_at TEXT,
      event_id TEXT, created_at TEXT NOT NULL, updated_at TEXT NOT NULL)`,
    `CREATE TABLE IF NOT EXISTS cricket_events (
      id TEXT PRIMARY KEY, request_id TEXT, name TEXT NOT NULL,
      description TEXT NOT NULL DEFAULT '', organizer_id TEXT NOT NULL,
      status TEXT NOT NULL DEFAULT 'active'
        CHECK (status IN ('active','completed','cancelled')),
      created_at TEXT NOT NULL, updated_at TEXT NOT NULL)`,
    `CREATE TABLE IF NOT EXISTS cricket_event_managers (
      event_id TEXT NOT NULL, user_id TEXT NOT NULL,
      role TEXT NOT NULL DEFAULT 'manager_scorer',
      created_at TEXT NOT NULL, PRIMARY KEY (event_id, user_id))`,
    `CREATE TABLE IF NOT EXISTS cricket_teams (
      id TEXT PRIMARY KEY, event_id TEXT NOT NULL, name TEXT NOT NULL,
      points INTEGER NOT NULL DEFAULT 0, created_at TEXT NOT NULL)`,
    `CREATE TABLE IF NOT EXISTS cricket_players (
      id TEXT PRIMARY KEY, team_id TEXT NOT NULL, name TEXT NOT NULL,
      category TEXT NOT NULL DEFAULT '', created_at TEXT NOT NULL)`,
    `CREATE TABLE IF NOT EXISTS cricket_matches (
      id TEXT PRIMARY KEY, event_id TEXT NOT NULL,
      team_a_id TEXT NOT NULL, team_b_id TEXT NOT NULL,
      match_date TEXT NOT NULL, match_time TEXT NOT NULL,
      venue TEXT NOT NULL DEFAULT '', overs INTEGER NOT NULL,
      scorer_user_id TEXT NOT NULL,
      toss_winner_team_id TEXT, batting_first_team_id TEXT,
      status TEXT NOT NULL DEFAULT 'scheduled'
        CHECK (status IN ('scheduled','live','innings_break','completed','abandoned','cancelled')),
      result_text TEXT NOT NULL DEFAULT '', winner_team_id TEXT,
      points_awarded INTEGER NOT NULL DEFAULT 0,
      version INTEGER NOT NULL DEFAULT 1,
      created_at TEXT NOT NULL, updated_at TEXT NOT NULL)`,
    `CREATE TABLE IF NOT EXISTS cricket_match_players (
      match_id TEXT NOT NULL, team_id TEXT NOT NULL, player_id TEXT NOT NULL,
      PRIMARY KEY (match_id, player_id))`,
    `CREATE TABLE IF NOT EXISTS cricket_innings (
      id TEXT PRIMARY KEY, match_id TEXT NOT NULL,
      innings_number INTEGER NOT NULL CHECK (innings_number IN (1,2)),
      batting_team_id TEXT NOT NULL, bowling_team_id TEXT NOT NULL,
      total_runs INTEGER NOT NULL DEFAULT 0,
      team_wickets INTEGER NOT NULL DEFAULT 0,
      legal_balls INTEGER NOT NULL DEFAULT 0, target_runs INTEGER,
      striker_id TEXT, non_striker_id TEXT, current_bowler_id TEXT,
      last_completed_bowler_id TEXT,
      is_completed INTEGER NOT NULL DEFAULT 0,
      created_at TEXT NOT NULL, updated_at TEXT NOT NULL,
      UNIQUE (match_id, innings_number))`,
    `CREATE TABLE IF NOT EXISTS cricket_balls (
      id TEXT PRIMARY KEY, seq INTEGER NOT NULL,
      client_ball_id TEXT NOT NULL, match_id TEXT NOT NULL,
      innings_id TEXT NOT NULL, over_number INTEGER NOT NULL,
      ball_label TEXT NOT NULL, bowler_id TEXT NOT NULL,
      striker_id TEXT NOT NULL, non_striker_id TEXT NOT NULL,
      runs_off_bat INTEGER NOT NULL DEFAULT 0,
      extras INTEGER NOT NULL DEFAULT 0,
      extra_type TEXT NOT NULL DEFAULT 'None',
      is_legal INTEGER NOT NULL DEFAULT 1,
      is_wicket INTEGER NOT NULL DEFAULT 0, wicket_type TEXT,
      out_player_id TEXT, next_batter_id TEXT, next_bowler_id TEXT,
      commentary_en TEXT NOT NULL, custom_commentary TEXT NOT NULL DEFAULT '',
      is_undone INTEGER NOT NULL DEFAULT 0,
      recorded_by TEXT NOT NULL, created_at TEXT NOT NULL,
      UNIQUE (match_id, client_ball_id))`,
    `CREATE TABLE IF NOT EXISTS cricket_followers (
      match_id TEXT NOT NULL, user_id TEXT NOT NULL,
      created_at TEXT NOT NULL, PRIMARY KEY (match_id, user_id))`,
    `CREATE TABLE IF NOT EXISTS cricket_audit (
      id TEXT PRIMARY KEY, match_id TEXT, actor_id TEXT NOT NULL,
      action TEXT NOT NULL, detail TEXT NOT NULL DEFAULT '',
      created_at TEXT NOT NULL)`,
    "CREATE INDEX IF NOT EXISTS idx_cricket_matches_event ON cricket_matches(event_id, match_date, match_time)",
    "CREATE INDEX IF NOT EXISTS idx_cricket_balls_match ON cricket_balls(match_id, seq DESC)",
    "CREATE INDEX IF NOT EXISTS idx_cricket_requests_status ON cricket_requests(status, created_at DESC)",
  ];
  for (const sql of stmts) await run(env, sql);
  tablesReady = true;
}

async function gate(env, userId) {
  await ensureCricketTables(env);
  await assertFeatureOn(env, CRICKET_FEATURE_KEY, CRICKET_LABEL, userId);
}
function bad(code, message) { throw new ApiError(400, code, message); }
function intIn(value, min, max, code, message) {
  const n = Number(value);
  if (!Number.isInteger(n) || n < min || n > max) bad(code, message);
  return n;
}
export function formatOvers(legalBalls) {
  return `${Math.floor(legalBalls / 6)}.${legalBalls % 6}`;
}
export function ballLabel(legalBallsBefore, isLegal) {
  const over = Math.floor(legalBallsBefore / 6);
  const ball = isLegal ? (legalBallsBefore % 6) + 1 : legalBallsBefore % 6;
  return `${over}.${ball}`;
}
export function englishCommentary({ label, bowler, striker, runs, extras,
  extraType, isWicket, wicketType, outName }) {
  if (isWicket) {
    return `${label} overs, ${bowler} to ${striker}, OUT ${wicketType}`
      + ` (${outName || striker})`
      + (extraType !== "None" ? `, ${extraType.toLowerCase()} ${extras}` : "")
      + ".";
  }
  if (extraType === "Wide") return `${label} overs, ${bowler} to ${striker}, wide ball, ${extras} run${extras === 1 ? "" : "s"}.`;
  if (extraType === "No Ball") return `${label} overs, ${bowler} to ${striker}, no ball${runs ? `, ${runs} run${runs === 1 ? "" : "s"} off the bat` : ""}.`;
  if (extraType === "Bye" || extraType === "Leg Bye") {
    return `${label} overs, ${bowler} to ${striker}, ${extras} ${extraType.toLowerCase()}${extras === 1 ? "" : "s"}.`;
  }
  if (runs === 0) return `${label} overs, ${bowler} to ${striker}, no run.`;
  if (runs === 4) return `${label} overs, ${bowler} to ${striker}, FOUR.`;
  if (runs === 6) return `${label} overs, ${bowler} to ${striker}, SIX.`;
  return `${label} overs, ${bowler} to ${striker}, ${runs} run${runs === 1 ? "" : "s"}.`;
}
export function nextStrike({ strikerId, nonStrikerId, runs, extras,
  extraType, overCompleted }) {
  let swap = false;
  if (extraType === "None") swap = runs % 2 === 1;
  else if (extraType === "Bye" || extraType === "Leg Bye") swap = extras % 2 === 1;
  // Wide: the wide itself is not a crossing; only runs beyond the
  // first wide run cross the batters. No Ball: bat runs cross, and
  // bye/leg-bye runs beyond the penalty are carried in extras-1.
  else if (extraType === "Wide") swap = (extras - 1) % 2 === 1;
  else if (extraType === "No Ball") swap = (runs + Math.max(0, extras - 1)) % 2 === 1;
  let s = strikerId, ns = nonStrikerId;
  if (swap) [s, ns] = [ns, s];
  if (overCompleted) [s, ns] = [ns, s];
  return { strikerId: s, nonStrikerId: ns };
}

function validatePayload(body) {
  const eventName = cleanString(pick(body, "eventName", "seriesName", "name"), 160);
  const description = cleanString(body.description, 2000);
  const contactPhone = normalizeWhatsapp(pick(body, "contactPhone", "phone"));
  const managerEmailsIn = Array.isArray(body.managerEmails) ? body.managerEmails
    : Array.isArray(body.scorerEmails) ? body.scorerEmails
    : String(pick(body, "managerEmails", "scorerEmails", "scorerEmail") || "")
        .split(/[\n,;]+/);
  const managerEmails = [...new Set(managerEmailsIn
    .map((e) => normalizeEmail(e)).filter(Boolean))];
  const teamsIn = Array.isArray(body.teams) ? body.teams : [];
  const matchesIn = Array.isArray(body.matches) ? body.matches : [];
  if (eventName.length < 3) bad("event_name_required", "Enter the event or series name.");
  if (!isValidWhatsapp(contactPhone)) bad("contact_phone_invalid", "Enter a valid contact number with country code.");
  if (!managerEmails.length || managerEmails.length > 10) bad("manager_emails_required", "Enter between 1 and 10 event manager or scorer BCW account emails, one on each line.");
  if (teamsIn.length < 2 || teamsIn.length > 16) bad("teams_invalid", "Add between 2 and 16 teams.");
  if (matchesIn.length < 1 || matchesIn.length > 100) bad("matches_invalid", "Add between 1 and 100 matches.");
  const teamNames = new Set();
  const teams = teamsIn.map((t) => {
    const name = cleanString(t?.name, 120);
    if (!name || teamNames.has(name.toLowerCase())) bad("team_name_invalid", "Every team needs a different name.");
    teamNames.add(name.toLowerCase());
    const playersIn = Array.isArray(t?.players) ? t.players : [];
    if (playersIn.length < 2 || playersIn.length > 30) {
      bad("players_invalid", `Add between 2 and 30 players for ${name}.`);
    }
    const seen = new Set();
    const players = playersIn.map((p) => {
      const pname = cleanString(typeof p === "string" ? p : p?.name, 120);
      const category = cleanString(typeof p === "string" ? "" : p?.category, 10).toUpperCase();
      if (!pname || seen.has(pname.toLowerCase())) bad("player_name_invalid", `Every player in ${name} needs a different name.`);
      if (category && !["B1", "B2", "B3", "OPEN"].includes(category)) bad("player_category_invalid", "Player category must be B1, B2, B3 or Open.");
      seen.add(pname.toLowerCase());
      return { name: pname, category };
    });
    return { name, players };
  });
  const matches = matchesIn.map((m) => {
    const date = cleanString(pick(m, "date", "matchDate"), 10);
    const time = cleanString(pick(m, "time", "matchTime"), 5);
    const venue = cleanString(m?.venue, 160);
    const overs = intIn(m?.overs, 1, 50, "overs_invalid", "Overs must be between 1 and 50.");
    const teamA = cleanString(pick(m, "teamA", "team_a"), 120);
    const teamB = cleanString(pick(m, "teamB", "team_b"), 120);
    if (!/^\d{4}-\d{2}-\d{2}$/.test(date) || Number.isNaN(Date.parse(`${date}T00:00:00Z`))) bad("match_date_invalid", "Match date must be YYYY-MM-DD.");
    if (!/^([01]\d|2[0-3]):[0-5]\d$/.test(time)) bad("match_time_invalid", "Match time must be HH:MM.");
    if (!teamNames.has(teamA.toLowerCase()) || !teamNames.has(teamB.toLowerCase())
        || teamA.toLowerCase() === teamB.toLowerCase()) {
      bad("match_teams_invalid", "Every match needs two different teams from the team list.");
    }
    return { date, time, venue, overs, teamA, teamB };
  });
  return { eventName, description, contactPhone, managerEmails, scorerEmail: managerEmails[0], teams, matches };
}

async function audit(env, matchId, actorId, action, detail = "") {
  await run(env,
    "INSERT INTO cricket_audit (id, match_id, actor_id, action, detail, created_at) VALUES (?, ?, ?, ?, ?, ?)",
    crypto.randomUUID(), matchId, actorId, action,
    String(detail).slice(0, 500), nowIso()).catch(() => {});
}

async function notifyFollowers(env, match, title, message, ctx) {
  try {
    await ensurePushTables(env);
    const rows = await all(env,
      `SELECT t.id, t.token FROM cricket_followers f
         JOIN push_tokens t ON t.owner_type = 'user'
          AND t.owner_id = f.user_id AND t.app = 'public'
         JOIN users u ON u.id = f.user_id AND u.status = 'approved'
        WHERE f.match_id = ? LIMIT 5000`, match.id);
    await schedulePush(ctx, sendPushToTokens(env, rows, {
      kind: "cricket", group: `cricket:${match.id}`,
      target: "cricket", chat: match.id, name: title,
      message: cleanString(message, 220), title,
      matchId: match.id, version: String(match.version || ""),
      createdAt: nowIso(), app: "public",
    }, { collapseKey: `bcw-cricket-${match.id}` }));
  } catch { /* push is best-effort; live screen also refreshes */ }
}

function matchSummary(m) {
  return {
    id: m.id, eventId: m.event_id, eventName: m.event_name || "",
    teamAId: m.team_a_id, teamBId: m.team_b_id,
    teamA: m.team_a_name || "", teamB: m.team_b_name || "",
    date: m.match_date, time: m.match_time, venue: m.venue || "",
    overs: Number(m.overs), status: m.status,
    resultText: m.result_text || "", version: Number(m.version),
    scorerUserId: m.scorer_user_id,
    inningsNumber: m.innings_number ? Number(m.innings_number) : null,
    battingTeamId: m.batting_team_id || null,
    battingTeam: m.batting_team_name || "",
    runs: m.total_runs === null || m.total_runs === undefined ? null : Number(m.total_runs),
    wickets: m.team_wickets === null || m.team_wickets === undefined ? null : Number(m.team_wickets),
    legalBalls: m.legal_balls === null || m.legal_balls === undefined ? null : Number(m.legal_balls),
    oversText: m.legal_balls === null || m.legal_balls === undefined ? "" : formatOvers(Number(m.legal_balls)),
    targetRuns: m.target_runs ? Number(m.target_runs) : null,
    updatedAt: m.updated_at,
  };
}
const MATCH_SELECT = `
  SELECT m.*, e.name AS event_name, ta.name AS team_a_name,
         tb.name AS team_b_name, i.innings_number, i.batting_team_id,
         bt.name AS batting_team_name, i.total_runs, i.team_wickets,
         i.legal_balls, i.target_runs
    FROM cricket_matches m
    JOIN cricket_events e ON e.id = m.event_id
    JOIN cricket_teams ta ON ta.id = m.team_a_id
    JOIN cricket_teams tb ON tb.id = m.team_b_id
    LEFT JOIN cricket_innings i ON i.match_id = m.id
      AND i.innings_number = (SELECT MAX(innings_number)
        FROM cricket_innings WHERE match_id = m.id)
    LEFT JOIN cricket_teams bt ON bt.id = i.batting_team_id`;
function statusRank(s) {
  return { live: 0, innings_break: 1, scheduled: 2, completed: 3,
    abandoned: 4, cancelled: 5 }[s] ?? 6;
}
function sortMatches(list) {
  return list.sort((a, b) => statusRank(a.status) - statusRank(b.status)
    || (a.status === "completed"
      ? `${b.date} ${b.time}`.localeCompare(`${a.date} ${a.time}`)
      : `${a.date} ${a.time}`.localeCompare(`${b.date} ${b.time}`)));
}

// ---------- Member: events / matches / history ----------
export async function cricketHome(request, env) {
  const { user } = await requireApprovedUser(request, env);
  await gate(env, user.id);
  const events = await all(env,
    `SELECT e.*, COUNT(m.id) AS match_count,
       SUM(CASE WHEN m.status IN ('live','innings_break') THEN 1 ELSE 0 END) AS live_count,
       SUM(CASE WHEN m.status = 'scheduled' THEN 1 ELSE 0 END) AS upcoming_count,
       SUM(CASE WHEN m.status = 'completed' THEN 1 ELSE 0 END) AS completed_count,
       MIN(m.match_date) AS first_date, MAX(m.match_date) AS last_date
     FROM cricket_events e LEFT JOIN cricket_matches m ON m.event_id = e.id
     WHERE e.status != 'cancelled'
     GROUP BY e.id ORDER BY live_count DESC, first_date ASC, e.created_at DESC
     LIMIT 100`);
  const matches = sortMatches((await all(env,
    `${MATCH_SELECT} WHERE m.status != 'cancelled'
     ORDER BY m.match_date ASC, m.match_time ASC LIMIT 200`)).map(matchSummary));
  const mine = await all(env,
    "SELECT id, event_name, status, rejection_reason, event_id, created_at FROM cricket_requests WHERE requester_id = ? ORDER BY created_at DESC LIMIT 20",
    user.id);
  const managed = await all(env,
    "SELECT event_id FROM cricket_event_managers WHERE user_id = ?", user.id);
  const managedEvents = new Set(managed.map((r) => r.event_id));
  const scorerMatches = matches.filter((m) =>
    (m.scorerUserId === user.id || managedEvents.has(m.eventId))
    && ["scheduled", "live", "innings_break"].includes(m.status));
  return ok({
    feature: CRICKET_LABEL,
    liveMatches: matches.filter((m) => ["live", "innings_break"].includes(m.status)),
    upcomingMatches: matches.filter((m) => m.status === "scheduled"),
    completedMatches: matches.filter((m) => m.status === "completed"),
    events: events.map((e) => ({
      id: e.id, name: e.name, description: e.description || "",
      status: e.status, matchCount: Number(e.match_count || 0),
      liveCount: Number(e.live_count || 0),
      upcomingCount: Number(e.upcoming_count || 0),
      completedCount: Number(e.completed_count || 0),
      firstDate: e.first_date || "", lastDate: e.last_date || "",
    })),
    myRequests: mine.map((r) => ({
      id: r.id, eventName: r.event_name, status: r.status,
      rejectionReason: r.rejection_reason || "", eventId: r.event_id || null,
      createdAt: r.created_at,
    })),
    scorerMatches,
  });
}

export async function cricketEvent(request, env, eventId) {
  const { user } = await requireApprovedUser(request, env);
  await gate(env, user.id);
  const event = await first(env,
    "SELECT * FROM cricket_events WHERE id = ? AND status != 'cancelled'", eventId);
  if (!event) throw new ApiError(404, "event_not_found", "Event not found.");
  const matches = sortMatches((await all(env,
    `${MATCH_SELECT} WHERE m.event_id = ?`, eventId)).map(matchSummary));
  const teams = await all(env,
    "SELECT id, name, points FROM cricket_teams WHERE event_id = ? ORDER BY points DESC, name ASC",
    eventId);
  const players = await all(env,
    `SELECT p.id, p.team_id, p.name, p.category FROM cricket_players p
       JOIN cricket_teams t ON t.id = p.team_id WHERE t.event_id = ?
      ORDER BY t.name ASC, p.name ASC`, eventId);
  const managers = await all(env,
    `SELECT u.id, u.name FROM cricket_event_managers em
       JOIN users u ON u.id = em.user_id WHERE em.event_id = ?
      ORDER BY u.name ASC`, eventId);
  return ok({
    managers: managers.map((m) => ({ id: m.id, name: m.name })),
    event: { id: event.id, name: event.name,
      description: event.description || "", status: event.status },
    liveMatches: matches.filter((m) => ["live", "innings_break"].includes(m.status)),
    upcomingMatches: matches.filter((m) => m.status === "scheduled"),
    completedMatches: matches.filter((m) => m.status === "completed"),
    matches,
    teams: teams.map((t) => ({ id: t.id, name: t.name,
      points: Number(t.points || 0),
      players: players.filter((p) => p.team_id === t.id)
        .map((p) => ({ id: p.id, name: p.name, category: p.category || "" })) })),
  });
}

async function matchDetail(env, matchId, userId, afterSeq = 0) {
  const row = await first(env, `${MATCH_SELECT} WHERE m.id = ?`, matchId);
  if (!row) throw new ApiError(404, "match_not_found", "Match not found.");
  const innings = await all(env,
    `SELECT i.*, bt.name AS batting_team_name, bw.name AS bowling_team_name,
            ps.name AS striker_name, pn.name AS non_striker_name,
            pb.name AS bowler_name
       FROM cricket_innings i
       JOIN cricket_teams bt ON bt.id = i.batting_team_id
       JOIN cricket_teams bw ON bw.id = i.bowling_team_id
       LEFT JOIN cricket_players ps ON ps.id = i.striker_id
       LEFT JOIN cricket_players pn ON pn.id = i.non_striker_id
       LEFT JOIN cricket_players pb ON pb.id = i.current_bowler_id
      WHERE i.match_id = ? ORDER BY i.innings_number ASC`, matchId);
  const balls = await all(env,
    `SELECT b.*, u.name AS recorded_by_name FROM cricket_balls b
       LEFT JOIN users u ON u.id = b.recorded_by
      WHERE b.match_id = ? AND b.is_undone = 0
       AND b.seq > ? ORDER BY b.seq DESC LIMIT 300`, matchId, afterSeq);
  const managers = await all(env,
    `SELECT u.id, u.name FROM cricket_event_managers em
       JOIN users u ON u.id = em.user_id WHERE em.event_id = ?
      ORDER BY u.name ASC`, row.event_id);
  const players = await all(env,
    `SELECT p.id, p.team_id, p.name, p.category FROM cricket_players p
      WHERE p.team_id IN (?, ?) ORDER BY p.name ASC`,
    row.team_a_id, row.team_b_id);
  const playing = await all(env,
    "SELECT player_id FROM cricket_match_players WHERE match_id = ?", matchId);
  const following = userId ? await first(env,
    "SELECT 1 AS yes FROM cricket_followers WHERE match_id = ? AND user_id = ?",
    matchId, userId) : null;
  // Scorecards from retained balls.
  const allBalls = afterSeq
    ? await all(env, "SELECT * FROM cricket_balls WHERE match_id = ? AND is_undone = 0 ORDER BY seq ASC", matchId)
    : [...balls].reverse();
  const bat = new Map(), bowl = new Map();
  for (const p of players) {
    bat.set(p.id, { playerId: p.id, name: p.name, teamId: p.team_id,
      runs: 0, balls: 0, fours: 0, sixes: 0, dismissal: "" });
    bowl.set(p.id, { playerId: p.id, name: p.name, teamId: p.team_id,
      legalBalls: 0, runsConceded: 0, wickets: 0 });
  }
  for (const b of allBalls) {
    const batter = bat.get(b.striker_id);
    if (batter) {
      if (b.extra_type !== "Wide") batter.balls++;
      if (b.extra_type === "None" || b.extra_type === "No Ball") {
        batter.runs += Number(b.runs_off_bat);
        if (Number(b.runs_off_bat) === 4) batter.fours++;
        if (Number(b.runs_off_bat) === 6) batter.sixes++;
      }
    }
    if (b.is_wicket && b.out_player_id && bat.has(b.out_player_id)) {
      bat.get(b.out_player_id).dismissal = b.wicket_type || "Out";
    }
    const bowler = bowl.get(b.bowler_id);
    if (bowler) {
      if (b.is_legal) bowler.legalBalls++;
      if (b.extra_type === "None" || b.extra_type === "No Ball") {
        bowler.runsConceded += Number(b.runs_off_bat) + Number(b.extras);
      } else if (b.extra_type === "Wide") {
        bowler.runsConceded += Number(b.extras);
      }
      if (b.is_wicket && !["Run Out", "Retired Hurt", "Retired Out"]
        .includes(b.wicket_type)) bowler.wickets++;
    }
  }
  return {
    match: matchSummary(row),
    event: { id: row.event_id, name: row.event_name || "" },
    innings: innings.map((i) => ({
      id: i.id, number: Number(i.innings_number),
      battingTeamId: i.batting_team_id, battingTeam: i.batting_team_name,
      bowlingTeamId: i.bowling_team_id, bowlingTeam: i.bowling_team_name,
      runs: Number(i.total_runs), wickets: Number(i.team_wickets),
      legalBalls: Number(i.legal_balls), oversText: formatOvers(Number(i.legal_balls)),
      targetRuns: i.target_runs ? Number(i.target_runs) : null,
      strikerId: i.striker_id, strikerName: i.striker_name || "",
      nonStrikerId: i.non_striker_id, nonStrikerName: i.non_striker_name || "",
      bowlerId: i.current_bowler_id, bowlerName: i.bowler_name || "",
      completed: Boolean(i.is_completed),
    })),
    balls: balls.map((b) => ({
      id: b.id, seq: Number(b.seq), inningsId: b.innings_id,
      label: b.ball_label, commentary: b.commentary_en,
      customCommentary: b.custom_commentary || "",
      runsOffBat: Number(b.runs_off_bat), extras: Number(b.extras),
      extraType: b.extra_type, isWicket: Boolean(b.is_wicket),
      wicketType: b.wicket_type || "", createdAt: b.created_at,
      recordedBy: b.recorded_by, recordedByName: b.recorded_by_name || "",
    })),
    players: players.map((p) => ({ id: p.id, teamId: p.team_id,
      name: p.name, category: p.category || "" })),
    playingPlayerIds: playing.map((p) => p.player_id),
    battingCard: [...bat.values()].filter((x) => x.balls || x.dismissal),
    bowlingCard: [...bowl.values()].filter((x) => x.legalBalls || x.wickets)
      .map((x) => ({ ...x, oversText: formatOvers(x.legalBalls) })),
    following: Boolean(following),
    managers: managers.map((m) => ({ id: m.id, name: m.name })),
    isScorer: row.scorer_user_id === userId
      || managers.some((m) => m.id === userId),
    isManager: managers.some((m) => m.id === userId),
    serverTime: nowIso(),
  };
}

export async function cricketMatch(request, env, matchId, url) {
  const { user } = await requireApprovedUser(request, env);
  await gate(env, user.id);
  const afterSeq = Math.max(0,
    Number.parseInt(url?.searchParams?.get("after_seq") || "0", 10) || 0);
  return ok(await matchDetail(env, matchId, user.id, afterSeq));
}

export async function cricketFollow(request, env, matchId) {
  const { user } = await requireApprovedUser(request, env);
  await gate(env, user.id);
  const body = await readBody(request);
  const match = await first(env, "SELECT id FROM cricket_matches WHERE id = ?", matchId);
  if (!match) throw new ApiError(404, "match_not_found", "Match not found.");
  if (body.following === false) {
    await run(env, "DELETE FROM cricket_followers WHERE match_id = ? AND user_id = ?",
      matchId, user.id);
    return ok({ following: false, message: "You will no longer get live updates for this match." });
  }
  await run(env,
    "INSERT OR IGNORE INTO cricket_followers (match_id, user_id, created_at) VALUES (?, ?, ?)",
    matchId, user.id, nowIso());
  return ok({ following: true, message: "Live updates on for this match." });
}

// ---------- Member: request an event ----------
export async function cricketRequestCreate(request, env, ctx) {
  const { user } = await requireApprovedUser(request, env);
  await gate(env, user.id);
  await assertApprovalRequestsAllowed(env, user);
  await rateLimit(env, `cricket-request:${user.id}`, 5, 86400);
  const body = await readBody(request, 200_000);
  const data = validatePayload(body);
  const managers = [];
  for (const email of data.managerEmails) {
    const manager = await first(env,
      "SELECT id, name, email, status FROM users WHERE lower(email) = ?",
      email);
    if (!manager || manager.status !== "approved") {
      bad("manager_not_found",
        "Every event manager or scorer must be an approved BCW member. Check every email.");
    }
    managers.push(manager);
  }
  const scorer = managers[0];
  const pending = await first(env,
    "SELECT COUNT(*) AS n FROM cricket_requests WHERE requester_id = ? AND status = 'pending'",
    user.id);
  if (Number(pending?.n || 0) >= 3) {
    bad("too_many_pending", "You already have 3 cricket requests waiting. Please wait for the Owner decision.");
  }
  const id = crypto.randomUUID();
  const now = nowIso();
  await run(env,
    `INSERT INTO cricket_requests
       (id, requester_id, contact_phone, event_name, description,
        scorer_user_id, payload_json, status, created_at, updated_at)
     VALUES (?, ?, ?, ?, ?, ?, ?, 'pending', ?, ?)`,
    id, user.id, data.contactPhone, data.eventName, data.description,
    scorer.id, JSON.stringify({ teams: data.teams, matches: data.matches, managers: managers.map((m) => ({ id: m.id, name: m.name, email: m.email })) }),
    now, now);
  await logSecurityEvent(env, "cricket_request_created",
    `Cricket event request ${data.eventName} by ${user.name}`,
    clientIp(request), user.id);
  try {
    const rows = await adminTokenRows(env, "cricketModeration", "adminAlerts");
    await schedulePush(ctx, sendPushToTokens(env, rows, {
      kind: "admin_alert", group: "admin-alerts",
      target: "cricket-requests", chat: "", name: "Live Blind Cricket Matches",
      message: `New event request: ${data.eventName}`,
      title: "Live Blind Cricket Matches",
      createdAt: now, app: "admin",
    }));
  } catch { /* best effort */ }
  return ok({ request: { id, eventName: data.eventName, status: "pending",
      scorerName: scorer.name, managers: managers.map((m) => ({ id: m.id, name: m.name })) },
    message: "Request sent. The Owner will verify by call before approval." }, 201);
}

// ---------- Admin / Owner ----------
function requestOut(r, isOwner) {
  let payload = {};
  try { payload = JSON.parse(r.payload_json || "{}"); } catch { payload = {}; }
  return {
    id: r.id, eventName: r.event_name, description: r.description || "",
    status: r.status, requesterId: r.requester_id,
    requesterName: r.requester_name || "",
    contactPhone: isOwner ? r.contact_phone : "Hidden (Owner only)",
    scorerUserId: r.scorer_user_id, scorerName: r.scorer_name || "",
    teams: payload.teams || [], matches: payload.matches || [], managers: payload.managers || [],
    verifiedBy: r.verified_by || null, verifiedAt: r.verified_at || null,
    verificationNote: r.verification_note || "",
    rejectionReason: r.rejection_reason || "",
    eventId: r.event_id || null, createdAt: r.created_at,
  };
}
export async function adminCricketRequests(request, env) {
  const admin = await requirePermission(request, env, "cricketModeration");
  await ensureCricketTables(env);
  const rows = await all(env,
    `SELECT r.*, u.name AS requester_name, s.name AS scorer_name
       FROM cricket_requests r
       LEFT JOIN users u ON u.id = r.requester_id
       LEFT JOIN users s ON s.id = r.scorer_user_id
      ORDER BY CASE r.status WHEN 'pending' THEN 0 ELSE 1 END,
               r.created_at DESC LIMIT 100`);
  return ok({ requests: rows.map((r) => requestOut(r, admin.role === "owner")),
    isOwner: admin.role === "owner" });
}
export async function adminCricketVerify(request, env, requestId) {
  const admin = await requirePermission(request, env, "cricketModeration");
  await ensureCricketTables(env);
  const body = await readBody(request);
  const note = cleanString(pick(body, "note", "verificationNote"), 1000);
  if (note.length < 5) bad("verification_note_required",
    "Write what was verified on the call.");
  const row = await first(env, "SELECT * FROM cricket_requests WHERE id = ?", requestId);
  if (!row) throw new ApiError(404, "request_not_found", "Request not found.");
  if (row.status !== "pending") bad("request_not_pending", "This request is no longer waiting.");
  await run(env,
    `UPDATE cricket_requests SET verified_by = ?, verified_at = ?,
       verification_note = ?, updated_at = ? WHERE id = ?`,
    admin.id, nowIso(), note, nowIso(), requestId);
  await logSecurityEvent(env, "cricket_request_verified",
    `Cricket request ${row.event_name} call-verified by ${admin.email}`,
    clientIp(request));
  return ok({ verified: true, message: "Call verification recorded." });
}
export async function adminCricketDecide(request, env, requestId, ctx) {
  const owner = await requireOwner(request, env);
  await ensureCricketTables(env);
  const body = await readBody(request);
  const decision = cleanString(body.decision, 30).toLowerCase();
  if (!["approved", "rejected", "changes_requested"].includes(decision)) {
    bad("decision_invalid", "Choose approved, rejected, or changes requested.");
  }
  const row = await first(env, "SELECT * FROM cricket_requests WHERE id = ?", requestId);
  if (!row) throw new ApiError(404, "request_not_found", "Request not found.");
  if (row.status !== "pending") bad("request_not_pending", "This request was already decided.");
  if (decision === "approved" && !row.verified_at) {
    throw new ApiError(409, "call_verification_required",
      "Record the call verification before approving.");
  }
  const reason = cleanString(pick(body, "reason", "rejectionReason"), 1000);
  if (decision !== "approved" && reason.length < 3) {
    bad("reason_required", "Write the reason for the requester.");
  }
  let eventId = null;
  if (decision === "approved") {
    const payload = JSON.parse(row.payload_json || "{}");
    eventId = crypto.randomUUID();
    const now = nowIso();
    await run(env,
      `INSERT INTO cricket_events (id, request_id, name, description,
         organizer_id, status, created_at, updated_at)
       VALUES (?, ?, ?, ?, ?, 'active', ?, ?)`,
      eventId, row.id, row.event_name, row.description || "",
      row.requester_id, now, now);
    const managerRows = Array.isArray(payload.managers) && payload.managers.length
      ? payload.managers : [{ id: row.scorer_user_id }];
    for (const manager of managerRows) {
      const approved = await first(env,
        "SELECT id FROM users WHERE id = ? AND status = 'approved'", manager.id);
      if (!approved) bad("manager_not_approved", "An appointed manager is no longer an approved member.");
      await run(env,
        "INSERT OR IGNORE INTO cricket_event_managers (event_id, user_id, role, created_at) VALUES (?, ?, 'manager_scorer', ?)",
        eventId, manager.id, now);
    }
    const teamIds = new Map();
    for (const team of payload.teams || []) {
      const teamId = crypto.randomUUID();
      teamIds.set(team.name.toLowerCase(), teamId);
      await run(env,
        "INSERT INTO cricket_teams (id, event_id, name, points, created_at) VALUES (?, ?, ?, 0, ?)",
        teamId, eventId, team.name, now);
      for (const player of team.players || []) {
        await run(env,
          "INSERT INTO cricket_players (id, team_id, name, category, created_at) VALUES (?, ?, ?, ?, ?)",
          crypto.randomUUID(), teamId, player.name, player.category || "", now);
      }
    }
    for (const match of payload.matches || []) {
      await run(env,
        `INSERT INTO cricket_matches
           (id, event_id, team_a_id, team_b_id, match_date, match_time,
            venue, overs, scorer_user_id, status, created_at, updated_at)
         VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'scheduled', ?, ?)`,
        crypto.randomUUID(), eventId,
        teamIds.get(match.teamA.toLowerCase()),
        teamIds.get(match.teamB.toLowerCase()),
        match.date, match.time, match.venue || "", match.overs,
        row.scorer_user_id, now, now);
    }
  }
  await run(env,
    `UPDATE cricket_requests SET status = ?, rejection_reason = ?,
       reviewed_by = ?, reviewed_at = ?, event_id = ?, updated_at = ?
     WHERE id = ? AND status = 'pending'`,
    decision, decision === "approved" ? null : reason, owner.id,
    nowIso(), eventId, nowIso(), requestId);
  await logSecurityEvent(env, `cricket_request_${decision}`,
    `Cricket request ${row.event_name} ${decision} by Owner`,
    clientIp(request));
  try {
    const rows = await userTokenRows(env, row.requester_id, "approvals");
    await schedulePush(ctx, sendPushToTokens(env, rows, {
      kind: "approval", group: "account", target: "cricket",
      name: "Live Blind Cricket Matches",
      message: decision === "approved"
        ? `${row.event_name} is approved.`
        : `${row.event_name}: ${reason}`,
      title: "Live Blind Cricket Matches",
      createdAt: nowIso(), app: "public",
    }));
  } catch { /* best effort */ }
  return ok({ status: decision, eventId,
    message: decision === "approved" ? "Event approved and created."
      : "Decision saved." });
}

// ---------- Scorer ----------
async function scorerMatch(env, matchId, userId) {
  const match = await first(env, "SELECT * FROM cricket_matches WHERE id = ?", matchId);
  if (!match) throw new ApiError(404, "match_not_found", "Match not found.");
  if (match.scorer_user_id !== userId) {
    const manager = await first(env,
      "SELECT 1 AS yes FROM cricket_event_managers WHERE event_id = ? AND user_id = ?",
      match.event_id, userId);
    if (!manager) throw new ApiError(403, "not_scorer", "Only an appointed event manager or scorer can manage or score this match.");
  }
  return match;
}
async function playerInTeam(env, playerId, teamId) {
  return first(env,
    "SELECT * FROM cricket_players WHERE id = ? AND team_id = ?",
    playerId, teamId);
}
export async function cricketMatchSetup(request, env, matchId, ctx) {
  const { user } = await requireApprovedUser(request, env);
  await gate(env, user.id);
  const match = await scorerMatch(env, matchId, user.id);
  if (!["scheduled", "live"].includes(match.status)) {
    bad("match_not_startable", "This match cannot be started now.");
  }
  const existing = await first(env,
    "SELECT id FROM cricket_innings WHERE match_id = ? AND innings_number = 1", matchId);
  if (existing) bad("match_already_started", "This match has already started.");
  const body = await readBody(request, 100_000);
  const tossWinner = cleanString(pick(body, "tossWinnerTeamId"), 80);
  const battingFirst = cleanString(pick(body, "battingFirstTeamId"), 80);
  const strikerId = cleanString(pick(body, "strikerId"), 80);
  const nonStrikerId = cleanString(pick(body, "nonStrikerId"), 80);
  const bowlerId = cleanString(pick(body, "bowlerId"), 80);
  const playingIds = Array.isArray(body.playingPlayerIds)
    ? [...new Set(body.playingPlayerIds.map((x) => cleanString(x, 80)).filter(Boolean))]
    : [];
  if (![match.team_a_id, match.team_b_id].includes(tossWinner)
      || ![match.team_a_id, match.team_b_id].includes(battingFirst)) {
    bad("toss_invalid", "Choose the toss winner and batting team from this match.");
  }
  const bowlingFirst = battingFirst === match.team_a_id
    ? match.team_b_id : match.team_a_id;
  if (strikerId === nonStrikerId) bad("batters_invalid", "Striker and non-striker must be different players.");
  if (!await playerInTeam(env, strikerId, battingFirst)
      || !await playerInTeam(env, nonStrikerId, battingFirst)
      || !await playerInTeam(env, bowlerId, bowlingFirst)) {
    bad("players_invalid", "Batters must be from the batting team and the bowler from the bowling team.");
  }
  if (playingIds.length) {
    for (const pid of playingIds) {
      const p = await first(env,
        "SELECT team_id FROM cricket_players WHERE id = ? AND team_id IN (?, ?)",
        pid, match.team_a_id, match.team_b_id);
      if (!p) bad("playing_xi_invalid", "A playing player is not in either team.");
      await run(env,
        "INSERT OR IGNORE INTO cricket_match_players (match_id, team_id, player_id) VALUES (?, ?, ?)",
        matchId, p.team_id, pid);
    }
  }
  const now = nowIso();
  const inningsId = crypto.randomUUID();
  await run(env,
    `INSERT INTO cricket_innings
       (id, match_id, innings_number, batting_team_id, bowling_team_id,
        striker_id, non_striker_id, current_bowler_id, created_at, updated_at)
     VALUES (?, ?, 1, ?, ?, ?, ?, ?, ?, ?)`,
    inningsId, matchId, battingFirst, bowlingFirst, strikerId,
    nonStrikerId, bowlerId, now, now);
  await run(env,
    `UPDATE cricket_matches SET toss_winner_team_id = ?,
       batting_first_team_id = ?, status = 'live',
       version = version + 1, updated_at = ? WHERE id = ?`,
    tossWinner, battingFirst, now, matchId);
  await audit(env, matchId, user.id, "match_started");
  const detail = await matchDetail(env, matchId, user.id);
  await notifyFollowers(env, detail.match, "Live Blind Cricket Matches",
    `${detail.match.teamA} vs ${detail.match.teamB} is live.`, ctx);
  return ok({ ...detail, message: "Match started." }, 201);
}

export async function cricketSecondInnings(request, env, matchId, ctx) {
  const { user } = await requireApprovedUser(request, env);
  await gate(env, user.id);
  const match = await scorerMatch(env, matchId, user.id);
  if (match.status !== "innings_break") bad("not_innings_break", "The first innings is not complete yet.");
  const firstInn = await first(env,
    "SELECT * FROM cricket_innings WHERE match_id = ? AND innings_number = 1", matchId);
  const body = await readBody(request);
  const strikerId = cleanString(body.strikerId, 80);
  const nonStrikerId = cleanString(body.nonStrikerId, 80);
  const bowlerId = cleanString(body.bowlerId, 80);
  if (strikerId === nonStrikerId
      || !await playerInTeam(env, strikerId, firstInn.bowling_team_id)
      || !await playerInTeam(env, nonStrikerId, firstInn.bowling_team_id)
      || !await playerInTeam(env, bowlerId, firstInn.batting_team_id)) {
    bad("players_invalid", "Choose two different batters and a bowler from the correct teams.");
  }
  const now = nowIso();
  await run(env,
    `INSERT INTO cricket_innings
       (id, match_id, innings_number, batting_team_id, bowling_team_id,
        target_runs, striker_id, non_striker_id, current_bowler_id,
        created_at, updated_at)
     VALUES (?, ?, 2, ?, ?, ?, ?, ?, ?, ?, ?)`,
    crypto.randomUUID(), matchId, firstInn.bowling_team_id,
    firstInn.batting_team_id, Number(firstInn.total_runs) + 1,
    strikerId, nonStrikerId, bowlerId, now, now);
  await run(env,
    "UPDATE cricket_matches SET status = 'live', version = version + 1, updated_at = ? WHERE id = ?",
    now, matchId);
  await audit(env, matchId, user.id, "second_innings_started");
  const detail = await matchDetail(env, matchId, user.id);
  await notifyFollowers(env, detail.match, "Live Blind Cricket Matches",
    `Second innings started. Target ${Number(firstInn.total_runs) + 1}.`, ctx);
  return ok({ ...detail, message: "Second innings started." }, 201);
}

async function finalize(env, match, inn, runs, wickets) {
  const batting = await first(env, "SELECT name FROM cricket_teams WHERE id = ?", inn.batting_team_id);
  const bowling = await first(env, "SELECT name FROM cricket_teams WHERE id = ?", inn.bowling_team_id);
  let winnerId = null, result = "";
  if (runs >= Number(inn.target_runs)) {
    winnerId = inn.batting_team_id;
    const left = 10 - wickets;
    result = `${batting.name} won by ${left} wicket${left === 1 ? "" : "s"}.`;
  } else if (runs === Number(inn.target_runs) - 1) {
    result = "Match tied.";
  } else {
    winnerId = inn.bowling_team_id;
    const margin = Number(inn.target_runs) - 1 - runs;
    result = `${bowling.name} won by ${margin} run${margin === 1 ? "" : "s"}.`;
  }
  if (!match.points_awarded) {
    if (winnerId) {
      await run(env, "UPDATE cricket_teams SET points = points + 2 WHERE id = ?", winnerId);
    } else {
      await run(env, "UPDATE cricket_teams SET points = points + 1 WHERE id IN (?, ?)",
        inn.batting_team_id, inn.bowling_team_id);
    }
  }
  await run(env,
    `UPDATE cricket_matches SET status = 'completed', result_text = ?,
       winner_team_id = ?, points_awarded = 1, version = version + 1,
       updated_at = ? WHERE id = ?`,
    result, winnerId, nowIso(), match.id);
  return result;
}

export async function cricketBallCreate(request, env, matchId, ctx) {
  const { user } = await requireApprovedUser(request, env);
  await gate(env, user.id);
  await rateLimit(env, `cricket-ball:${user.id}`, 600, 3600);
  const match = await scorerMatch(env, matchId, user.id);
  const body = await readBody(request, 20_000);
  const clientBallId = cleanString(pick(body, "clientBallId"), 80);
  const inningsId = cleanString(pick(body, "inningsId"), 80);
  const runs = intIn(body.runsOffBat ?? 0, 0, 6, "runs_invalid", "Runs off the bat must be between 0 and 6.");
  let extras = intIn(body.extras ?? 0, 0, 10, "extras_invalid", "Extras must be between 0 and 10.");
  const extraType = cleanString(body.extraType || "None", 20);
  const isWicket = Boolean(body.isWicket);
  const wicketType = cleanString(body.wicketType, 30);
  const outPlayerId = cleanString(body.outPlayerId, 80) || null;
  const nextBatterId = cleanString(body.nextBatterId, 80) || null;
  const nextBowlerId = cleanString(body.nextBowlerId, 80) || null;
  const custom = cleanString(body.customCommentary, 500);
  if (!clientBallId || !inningsId) bad("ball_fields_required", "Ball details are incomplete.");
  if (!EXTRA_TYPES.includes(extraType)) bad("extra_type_invalid", "Choose a valid extra type.");
  if (isWicket && !WICKET_TYPES.includes(wicketType)) bad("wicket_type_invalid", "Choose a valid wicket type.");
  if ((extraType === "Wide" || extraType === "Bye" || extraType === "Leg Bye") && runs !== 0) {
    bad("ball_combination_invalid", "Bat runs cannot be added with this extra type.");
  }
  if (extraType === "None" && extras !== 0) bad("ball_combination_invalid", "Extras need an extra type.");
  if ((extraType === "Bye" || extraType === "Leg Bye") && extras < 1) bad("extras_required", "Enter the bye or leg bye runs.");
  if (isWicket && extraType === "No Ball"
      && !["Run Out", "Retired Hurt", "Retired Out"].includes(wicketType)) {
    bad("wicket_combination_invalid", "That wicket cannot happen on a no ball.");
  }
  if (isWicket && extraType === "Wide"
      && !["Run Out", "Stumped", "Retired Hurt", "Retired Out"].includes(wicketType)) {
    bad("wicket_combination_invalid", "That wicket cannot happen on a wide ball.");
  }
  const duplicate = await first(env,
    "SELECT id, seq, commentary_en FROM cricket_balls WHERE match_id = ? AND client_ball_id = ?",
    matchId, clientBallId);
  if (duplicate) {
    return ok({ duplicate: true, ball: duplicate,
      ...(await matchDetail(env, matchId, user.id)),
      message: "This ball was already saved." });
  }
  if (match.status !== "live") bad("match_not_live", "This match is not live.");
  const inn = await first(env,
    "SELECT * FROM cricket_innings WHERE id = ? AND match_id = ? AND is_completed = 0",
    inningsId, matchId);
  if (!inn) bad("innings_not_active", "This innings is not active.");
  const isLegal = extraType !== "Wide" && extraType !== "No Ball";
  if ((extraType === "Wide" || extraType === "No Ball") && extras === 0) extras = 1;
  const maxBalls = Number(match.overs) * 6;
  if (isLegal && Number(inn.legal_balls) >= maxBalls) bad("innings_complete", "The overs are complete.");
  const overCompleted = isLegal && (Number(inn.legal_balls) + 1) % 6 === 0;
  const countsWicket = isWicket && wicketType !== "Retired Hurt";
  const newWickets = Number(inn.team_wickets) + (countsWicket ? 1 : 0);
  const newRuns = Number(inn.total_runs) + runs + extras;
  const newLegal = Number(inn.legal_balls) + (isLegal ? 1 : 0);
  const inningsEnds = newLegal >= maxBalls || newWickets >= 10
    || (Number(inn.innings_number) === 2 && inn.target_runs
      && newRuns >= Number(inn.target_runs));
  if (overCompleted && !inningsEnds) {
    if (!nextBowlerId) bad("next_bowler_required", "Choose the bowler for the next over.");
    if (nextBowlerId === inn.current_bowler_id) bad("consecutive_over", "The same bowler cannot bowl two overs in a row.");
    if (!await playerInTeam(env, nextBowlerId, inn.bowling_team_id)) bad("next_bowler_invalid", "Choose the next bowler from the bowling team.");
  }
  if (isWicket) {
    if (!outPlayerId || ![inn.striker_id, inn.non_striker_id].includes(outPlayerId)) {
      bad("out_player_invalid", "Choose the batter who is out.");
    }
    if (!inningsEnds && newWickets < 10) {
      if (!nextBatterId) bad("next_batter_required", "Choose the next batter.");
      if (!await playerInTeam(env, nextBatterId, inn.batting_team_id)
          || [inn.striker_id, inn.non_striker_id].includes(nextBatterId)) {
        bad("next_batter_invalid", "Choose a new batter from the batting team.");
      }
      const alreadyOut = await first(env,
        `SELECT id FROM cricket_balls WHERE innings_id = ? AND is_undone = 0
           AND is_wicket = 1 AND wicket_type != 'Retired Hurt'
           AND out_player_id = ?`, inningsId, nextBatterId);
      if (alreadyOut) bad("next_batter_invalid", "That batter is already out.");
    }
  }
  const names = await all(env,
    "SELECT id, name FROM cricket_players WHERE id IN (?, ?, ?)",
    inn.current_bowler_id, inn.striker_id, outPlayerId || inn.striker_id);
  const nameOf = (id) => names.find((p) => p.id === id)?.name || "Player";
  const label = ballLabel(Number(inn.legal_balls), isLegal);
  const commentary = englishCommentary({
    label, bowler: nameOf(inn.current_bowler_id),
    striker: nameOf(inn.striker_id), runs, extras, extraType,
    isWicket, wicketType, outName: outPlayerId ? nameOf(outPlayerId) : "",
  });
  const seqRow = await first(env,
    "SELECT COALESCE(MAX(seq), 0) + 1 AS seq FROM cricket_balls WHERE match_id = ?",
    matchId);
  const ballId = crypto.randomUUID();
  await run(env,
    `INSERT INTO cricket_balls
       (id, seq, client_ball_id, match_id, innings_id, over_number,
        ball_label, bowler_id, striker_id, non_striker_id, runs_off_bat,
        extras, extra_type, is_legal, is_wicket, wicket_type,
        out_player_id, next_batter_id, next_bowler_id, commentary_en,
        custom_commentary, recorded_by, created_at)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
    ballId, Number(seqRow.seq), clientBallId, matchId, inningsId,
    Math.floor(Number(inn.legal_balls) / 6), label, inn.current_bowler_id,
    inn.striker_id, inn.non_striker_id, runs, extras, extraType,
    isLegal ? 1 : 0, isWicket ? 1 : 0, isWicket ? wicketType : null,
    outPlayerId, nextBatterId, nextBowlerId, commentary, custom,
    user.id, nowIso());
  let strike = nextStrike({
    strikerId: inn.striker_id, nonStrikerId: inn.non_striker_id,
    runs, extras, extraType, overCompleted,
  });
  if (isWicket && nextBatterId) {
    if (outPlayerId === strike.strikerId) strike.strikerId = nextBatterId;
    else strike.nonStrikerId = nextBatterId;
  }
  await run(env,
    `UPDATE cricket_innings SET total_runs = ?, team_wickets = ?,
       legal_balls = ?, striker_id = ?, non_striker_id = ?,
       current_bowler_id = ?, last_completed_bowler_id = ?,
       is_completed = ?, updated_at = ? WHERE id = ?`,
    newRuns, newWickets, newLegal, strike.strikerId, strike.nonStrikerId,
    overCompleted && nextBowlerId ? nextBowlerId : inn.current_bowler_id,
    overCompleted ? inn.current_bowler_id : inn.last_completed_bowler_id,
    inningsEnds ? 1 : 0, nowIso(), inningsId);
  let resultText = "";
  if (inningsEnds && Number(inn.innings_number) === 1) {
    await run(env,
      "UPDATE cricket_matches SET status = 'innings_break', version = version + 1, updated_at = ? WHERE id = ?",
      nowIso(), matchId);
  } else if (inningsEnds) {
    resultText = await finalize(env, match, inn, newRuns, newWickets);
  } else {
    await run(env,
      "UPDATE cricket_matches SET version = version + 1, updated_at = ? WHERE id = ?",
      nowIso(), matchId);
  }
  await audit(env, matchId, user.id, "ball_added", commentary);
  const detail = await matchDetail(env, matchId, user.id);
  const announcement = resultText || (isWicket
    ? `Wicket. ${detail.match.battingTeam} ${newRuns}/${newWickets}.`
    : runs === 6 ? `Six. ${detail.match.battingTeam} ${newRuns}/${newWickets}.`
    : commentary);
  await notifyFollowers(env, detail.match, "Live Blind Cricket Matches",
    announcement, ctx);
  return ok({ ...detail, ballId, commentary,
    message: resultText || "Ball saved." }, 201);
}

export async function cricketUndoBall(request, env, matchId, ctx) {
  const { user } = await requireApprovedUser(request, env);
  await gate(env, user.id);
  const match = await scorerMatch(env, matchId, user.id);
  const body = await readBody(request);
  const inningsId = cleanString(body.inningsId, 80);
  const inn = await first(env,
    "SELECT * FROM cricket_innings WHERE id = ? AND match_id = ?",
    inningsId, matchId);
  if (!inn) bad("innings_not_found", "Innings not found.");
  const later = await first(env,
    "SELECT id FROM cricket_innings WHERE match_id = ? AND innings_number > ?",
    matchId, inn.innings_number);
  if (later) bad("undo_not_allowed", "The next innings has started, so this ball cannot be undone.");
  const last = await first(env,
    `SELECT * FROM cricket_balls WHERE match_id = ? AND innings_id = ?
       AND is_undone = 0 ORDER BY seq DESC LIMIT 1`, matchId, inningsId);
  if (!last) bad("no_ball_to_undo", "There is no ball to undo.");
  await run(env, "UPDATE cricket_balls SET is_undone = 1 WHERE id = ?", last.id);
  const stats = await first(env,
    `SELECT COALESCE(SUM(runs_off_bat + extras), 0) AS runs,
       COALESCE(SUM(CASE WHEN is_wicket = 1 AND wicket_type != 'Retired Hurt' THEN 1 ELSE 0 END), 0) AS wickets,
       COALESCE(SUM(is_legal), 0) AS legal_balls
     FROM cricket_balls WHERE innings_id = ? AND is_undone = 0`, inningsId);
  await run(env,
    `UPDATE cricket_innings SET total_runs = ?, team_wickets = ?,
       legal_balls = ?, striker_id = ?, non_striker_id = ?,
       current_bowler_id = ?, is_completed = 0, updated_at = ?
     WHERE id = ?`,
    Number(stats.runs), Number(stats.wickets), Number(stats.legal_balls),
    last.striker_id, last.non_striker_id, last.bowler_id, nowIso(), inningsId);
  if (match.points_awarded && match.winner_team_id) {
    await run(env, "UPDATE cricket_teams SET points = MAX(0, points - 2) WHERE id = ?",
      match.winner_team_id);
  } else if (match.points_awarded) {
    await run(env, "UPDATE cricket_teams SET points = MAX(0, points - 1) WHERE id IN (?, ?)",
      match.team_a_id, match.team_b_id);
  }
  await run(env,
    `UPDATE cricket_matches SET status = 'live', result_text = '',
       winner_team_id = NULL, points_awarded = 0,
       version = version + 1, updated_at = ? WHERE id = ?`,
    nowIso(), matchId);
  await audit(env, matchId, user.id, "ball_undone", last.commentary_en);
  const detail = await matchDetail(env, matchId, user.id);
  await notifyFollowers(env, detail.match, "Live Blind Cricket Matches",
    "Score corrected. Please check the latest score.", ctx);
  return ok({ ...detail, message: "Last ball undone. Score corrected." });
}

export async function cricketMatchControl(request, env, matchId, ctx) {
  const { user } = await requireApprovedUser(request, env);
  await gate(env, user.id);
  const match = await scorerMatch(env, matchId, user.id);
  const body = await readBody(request);
  const action = cleanString(body.action, 30).toLowerCase();
  if (!["abandon", "cancel"].includes(action)) bad("action_invalid", "Choose abandon or cancel.");
  if (match.status === "completed") bad("match_completed", "A completed match cannot be changed here.");
  const status = action === "abandon" ? "abandoned" : "cancelled";
  await run(env,
    "UPDATE cricket_matches SET status = ?, version = version + 1, updated_at = ? WHERE id = ?",
    status, nowIso(), matchId);
  await audit(env, matchId, user.id, `match_${status}`);
  const detail = await matchDetail(env, matchId, user.id);
  await notifyFollowers(env, detail.match, "Live Blind Cricket Matches",
    `Match ${status}.`, ctx);
  return ok({ ...detail, message: `Match ${status}.` });
}

export async function pendingCricketRequestCount(env) {
  await ensureCricketTables(env);
  const row = await first(env,
    "SELECT COUNT(*) AS n FROM cricket_requests WHERE status = 'pending'");
  return Number(row?.n || 0);
}
