// Live Cricket Matches (owner order 2026-12-19).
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
  assertApprovalRequestsAllowed, getSetting, setSetting,
} from "./db.js";
import { requireApprovedUser } from "./auth.js";
import { requireAdmin, requireOwner, requirePermission, alertOwnerOfAdminAction } from "./admin.js";
import {
  schedulePush, sendPushToTokens, userTokenRows, adminTokenRows,
  ensurePushTables,
} from "./push.js";
import { assertExtraControlOpen } from "./extracontrols.js";

export const CRICKET_FEATURE_KEY = "live-blind-cricket";
export const CRICKET_LABEL = "Live Cricket Matches";
export const DISMISSAL_TYPES = ["Bowled", "Caught", "LBW", "Run Out",
  "Stumped", "Hit Wicket", "Obstructing the Field", "Hit the Ball Twice",
  "Timed Out", "Retired Out", "Retired Hurt"];
export const BLIND_DISMISSAL_TYPES = ["Bowled", "Caught",
  "Caught (one bounce by B1 fielder)", "LBW", "Run Out", "Stumped",
  "Hit Wicket", "Handling the Ball", "Obstructing the Field",
  "Hit the Ball Twice", "Timed Out", "Retired Out", "Retired Hurt"];
const WICKET_TYPES = [...new Set([...DISMISSAL_TYPES,
  ...BLIND_DISMISSAL_TYPES])];
const NO_BOWLER_WICKET = ["Run Out", "Retired Hurt", "Retired Out",
  "Obstructing the Field", "Hit the Ball Twice", "Timed Out",
  "Handling the Ball"];
export const NO_BALL_REASONS = ["Front-foot overstep",
  "Back foot outside the return crease", "Dangerous high full toss",
  "Illegal bowling action (throwing)",
  "Ball bounced more than once or rolled before the crease",
  "Fielder or wicketkeeper infringement", "Other no-ball reason"];
export const BLIND_NO_BALL_REASONS = ["Front-foot overstep (free hit)",
  "Not underarm, or arm at or above the shoulder",
  "Ball did not bounce once on each side of the mid-pitch line",
  "Ball bounced in or on the popping crease",
  "Bowled with both hands",
  "Ready, Yes or Play call missing, early or late",
  "Direction call after the batter was ready",
  "Fielder diving or lying down without a genuine fielding attempt",
  "B1 fielder inside the five-yard exclusion zone",
  "Deliberate delay between Ready and delivery",
  "Delivery struck a fielder before reaching the batter",
  "Bowler did not notify over or round the wicket and bowling hand",
  "Other no-ball reason"];
const EXTRA_TYPES = ["None", "Wide", "No Ball", "Bye", "Leg Bye"];
export const PLAYER_ROLES = ["Batter", "Bowler", "All-rounder",
  "Wicketkeeper", "Wicketkeeper-batter"];
export const BATTING_HANDS = ["Right-hand bat", "Left-hand bat"];
// Sighted bowling styles. Blind Cricket bowling is underarm
// (arm below the shoulder), so Fast / spin styles never occur
// there and must not be offered or accepted in a blind event
// (owner order 2026-12-28). Blind bowlers differ by bowling
// hand and by run-up or standing action, both of which do
// occur in blind cricket.
export const BOWLING_STYLES = ["Does not bowl", "Fast", "Medium-fast",
  "Medium", "Spinner", "Off-spin", "Leg-spin", "Left-arm orthodox",
  "Left-arm wrist-spin", "Slow left-arm", "Other bowling style"];
export const BLIND_BOWLING_STYLES = ["Does not bowl",
  "Right-arm underarm", "Left-arm underarm", "Other bowling style"];
export const BOWLING_ACTIONS = ["Run-up bowler", "Standing bowler"];
export function bowlingStylesFor(matchType) {
  return matchType === "open" ? BOWLING_STYLES : BLIND_BOWLING_STYLES;
}
/** A stored style that does not belong to this cricket type
 *  (e.g. Fast saved on a blind player before 2026-12-28) is
 *  never shown again; the row itself is left untouched. */
export function cleanBowlingStyle(style, matchType) {
  const value = String(style || "");
  return bowlingStylesFor(matchType).includes(value) ? value : "";
}
function playerProfile(p, matchType, strict = true) {
  const role = cleanString(pick(p, "role", "playerRole"), 40);
  const battingHand = cleanString(pick(p, "battingHand",
    "batting_hand"), 40);
  const bowlingStyle = cleanString(pick(p, "bowlingStyle",
    "bowling_style"), 40);
  const bowlingAction = cleanString(pick(p, "bowlingAction",
    "bowling_action"), 40);
  if (role && !PLAYER_ROLES.includes(role)) bad("player_role_invalid",
    "Choose Batter, Bowler, All-rounder, Wicketkeeper, or Wicketkeeper-batter.");
  if (battingHand && !BATTING_HANDS.includes(battingHand)) {
    bad("batting_hand_invalid", "Choose Right-hand bat or Left-hand bat.");
  }
  const styles = bowlingStylesFor(matchType);
  if (bowlingStyle && !styles.includes(bowlingStyle)) {
    // Approving an older pending request must not fail because
    // it was filled in when sighted styles were offered for a
    // blind event: that style is dropped, never stored.
    if (!strict) return { role, battingHand, bowlingStyle: "",
      bowlingAction: BOWLING_ACTIONS.includes(bowlingAction)
        ? bowlingAction : "" };
    bad("bowling_style_invalid", matchType === "open"
      ? "Choose a valid bowling style."
      : "In Blind Cricket bowling is underarm. Choose Does not "
        + "bowl, Right-arm underarm, Left-arm underarm or Other "
        + "bowling style.");
  }
  if (bowlingAction && !BOWLING_ACTIONS.includes(bowlingAction)) {
    bad("bowling_action_invalid",
      "Choose Run-up bowler or Standing bowler.");
  }
  return { role, battingHand, bowlingStyle, bowlingAction };
}
export function normalizeMatchType(value) {
  const raw = cleanString(value, 30).toLowerCase().replace(/[\s/-]+/g, "_");
  if (!raw || raw === "blind") return "blind";
  if (["open", "sighted", "open_category"].includes(raw)) return "open";
  bad("match_type_invalid", "Choose Blind Cricket or Sighted Cricket.");
}
export function normalizeFormat(value, fallback = "custom") {
  const raw = cleanString(value, 30).toLowerCase().replace(/[\s/-]+/g, "_");
  if (!raw) return fallback;
  if (["t20", "twenty20", "twenty_20"].includes(raw)) return "t20";
  if (["odi", "one_day", "oneday"].includes(raw)) return "odi";
  if (raw === "custom") return "custom";
  bad("format_invalid", "Choose T20, ODI, or Custom overs.");
}
export function formatOversFor(format, matchType, customOvers, code = "overs_invalid") {
  if (format === "t20") return 20;
  // World Blind Cricket ODI is 40 overs a side; open ODI is 50.
  if (format === "odi") return matchType === "blind" ? 40 : 50;
  return intIn(customOvers, 1, 50, code,
    "Custom overs must be between 1 and 50.");
}
export function normalizeEventLevel(value) {
  const raw = cleanString(value, 30).toLowerCase();
  if (!raw || raw === "local") return "local";
  if (["international", "domestic", "local"].includes(raw)) return raw;
  bad("event_level_invalid",
    "Choose International, Domestic, or Local.");
}
export function normalizeCompetitionType(value) {
  const raw = cleanString(value, 30).toLowerCase();
  if (!raw || raw === "tournament") return "tournament";
  if (["tournament", "series"].includes(raw)) return raw;
  bad("competition_type_invalid", "Choose Tournament or Series.");
}
export function competitionStructure(teamCount, competitionType) {
  if (competitionType === "series" || teamCount <= 2) {
    return "Series matches, then a final if the organiser chooses one";
  }
  if (teamCount <= 4) return "League or Group matches, then Final";
  if (teamCount <= 8) {
    return "League or Group matches, Semi-finals, then Final";
  }
  return "Group matches, Quarter-finals, Semi-finals, then Final";
}
function formatLabel(format, overs) {
  return format === "t20" ? "T20"
    : format === "odi" ? `ODI (${overs} overs)` : `Custom (${overs} overs)`;
}

let tablesReady = false;
export async function ensureCricketTables(env) {
  if (tablesReady) return;
  // Schema is already built on the live database; re-running ~50
  // sequential DDL checks on every cold start made the first
  // cricket request crawl past the app timeout ("check your
  // internet"). One flag read replaces all of it.
  try {
    if (await getSetting(env, "cricket_schema_v3") === "done") {
      tablesReady = true;
      return;
    }
  } catch { /* fall through and build */ }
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
      default_overs INTEGER NOT NULL DEFAULT 20,
      rules_description TEXT NOT NULL DEFAULT '',
      player_of_tournament_id TEXT,
      player_of_tournament_reason TEXT NOT NULL DEFAULT '',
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
      schedule_note TEXT NOT NULL DEFAULT '',
      end_description TEXT NOT NULL DEFAULT '',
      substitute_note TEXT NOT NULL DEFAULT '',
      revised_overs INTEGER, revised_target INTEGER,
      revision_note TEXT NOT NULL DEFAULT '',
      player_of_match_id TEXT,
      player_of_match_reason TEXT NOT NULL DEFAULT '',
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
      allocated_overs INTEGER,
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
      physical_runs_off_bat INTEGER NOT NULL DEFAULT 0,
      striker_category TEXT NOT NULL DEFAULT '',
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
  // Existing v2.8 databases: add B1 scoring columns in place.
  const cols = await all(env, "PRAGMA table_info(cricket_balls)");
  const names = new Set(cols.map((c) => c.name));
  if (!names.has("physical_runs_off_bat")) {
    await run(env, "ALTER TABLE cricket_balls ADD COLUMN physical_runs_off_bat INTEGER NOT NULL DEFAULT 0");
    await run(env, "UPDATE cricket_balls SET physical_runs_off_bat = runs_off_bat");
  }
  if (!names.has("striker_category")) {
    await run(env, "ALTER TABLE cricket_balls ADD COLUMN striker_category TEXT NOT NULL DEFAULT ''");
  }
  // Additive migrations for existing databases (no data is rewritten
  // except the column defaults): event default overs and the match
  // schedule / end / substitute notes.
  const addColumn = async (table, column, definition) => {
    const existing = await all(env, `PRAGMA table_info(${table})`);
    if (!existing.some((c) => c.name === column)) {
      await run(env, `ALTER TABLE ${table} ADD COLUMN ${column} ${definition}`);
    }
  };
  await addColumn("cricket_events", "default_overs",
    "INTEGER NOT NULL DEFAULT 20");
  await addColumn("cricket_matches", "schedule_note",
    "TEXT NOT NULL DEFAULT ''");
  await addColumn("cricket_matches", "end_description",
    "TEXT NOT NULL DEFAULT ''");
  await addColumn("cricket_matches", "substitute_note",
    "TEXT NOT NULL DEFAULT ''");
  await addColumn("cricket_events", "rules_description",
    "TEXT NOT NULL DEFAULT ''");
  await addColumn("cricket_events", "player_of_tournament_id", "TEXT");
  await addColumn("cricket_events", "player_of_tournament_reason",
    "TEXT NOT NULL DEFAULT ''");
  await addColumn("cricket_events", "pot_b1_id", "TEXT");
  await addColumn("cricket_events", "pot_b1_reason",
    "TEXT NOT NULL DEFAULT ''");
  await addColumn("cricket_events", "pot_b2_id", "TEXT");
  await addColumn("cricket_events", "pot_b2_reason",
    "TEXT NOT NULL DEFAULT ''");
  await addColumn("cricket_events", "pot_b3_id", "TEXT");
  await addColumn("cricket_events", "pot_b3_reason",
    "TEXT NOT NULL DEFAULT ''");
  await addColumn("cricket_matches", "stage",
    "TEXT NOT NULL DEFAULT 'league'");
  await addColumn("cricket_matches", "revised_overs", "INTEGER");
  await addColumn("cricket_matches", "revised_target", "INTEGER");
  await addColumn("cricket_matches", "revision_note",
    "TEXT NOT NULL DEFAULT ''");
  await addColumn("cricket_matches", "player_of_match_id", "TEXT");
  await addColumn("cricket_matches", "player_of_match_reason",
    "TEXT NOT NULL DEFAULT ''");
  // Per-innings allocation snapshot: a rain revision during the
  // chase must not rewrite the first innings' allocation for NRR.
  await addColumn("cricket_innings", "allocated_overs", "INTEGER");
  await addColumn("cricket_events", "match_type",
    "TEXT NOT NULL DEFAULT 'blind'");
  await addColumn("cricket_events", "format",
    "TEXT NOT NULL DEFAULT 'custom'");
  await addColumn("cricket_matches", "format",
    "TEXT NOT NULL DEFAULT 'custom'");
  await addColumn("cricket_innings", "end_description",
    "TEXT NOT NULL DEFAULT ''");
  await addColumn("cricket_innings", "ended_early",
    "INTEGER NOT NULL DEFAULT 0");
  await addColumn("cricket_innings", "ended_by", "TEXT");
  await addColumn("cricket_innings", "ended_at", "TEXT");
  await addColumn("cricket_innings", "free_hit_next",
    "INTEGER NOT NULL DEFAULT 0");
  await addColumn("cricket_balls", "no_ball_reason",
    "TEXT NOT NULL DEFAULT ''");
  await addColumn("cricket_balls", "free_hit",
    "INTEGER NOT NULL DEFAULT 0");
  await addColumn("cricket_players", "role",
    "TEXT NOT NULL DEFAULT ''");
  await addColumn("cricket_players", "batting_hand",
    "TEXT NOT NULL DEFAULT ''");
  await addColumn("cricket_players", "bowling_style",
    "TEXT NOT NULL DEFAULT ''");
  await addColumn("cricket_players", "bowling_action",
    "TEXT NOT NULL DEFAULT ''");
  await addColumn("cricket_events", "level",
    "TEXT NOT NULL DEFAULT 'local'");
  await addColumn("cricket_events", "host_name",
    "TEXT NOT NULL DEFAULT ''");
  await addColumn("cricket_events", "host_country",
    "TEXT NOT NULL DEFAULT ''");
  await addColumn("cricket_events", "competition_type",
    "TEXT NOT NULL DEFAULT 'tournament'");
  await addColumn("cricket_events", "planned_matches",
    "INTEGER NOT NULL DEFAULT 0");
  await addColumn("cricket_teams", "country",
    "TEXT NOT NULL DEFAULT ''");
  await addColumn("cricket_matches", "match_number",
    "INTEGER NOT NULL DEFAULT 0");
  await addColumn("cricket_matches", "update_type",
    "TEXT NOT NULL DEFAULT ''");
  await addColumn("cricket_matches", "latest_update",
    "TEXT NOT NULL DEFAULT ''");
  await addColumn("cricket_matches", "weather",
    "TEXT NOT NULL DEFAULT ''");
  await addColumn("cricket_matches", "ground_condition",
    "TEXT NOT NULL DEFAULT ''");
  tablesReady = true;
  try { await setSetting(env, "cricket_schema_v3", "done"); }
  catch { /* next cold start retries */ }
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
function validDate(value) {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(value)) return false;
  const [y, m, d] = value.split("-").map(Number);
  const dt = new Date(Date.UTC(y, m - 1, d));
  return dt.getUTCFullYear() === y && dt.getUTCMonth() === m - 1
    && dt.getUTCDate() === d;
}
function validTime(value) {
  return /^([01]\d|2[0-3]):[0-5]\d$/.test(value);
}
// Match date/time are Pakistan local time (UTC+5, no daylight saving).
export function matchDelayed(status, date, time, nowMs = Date.now()) {
  if (status !== "scheduled" || !validDate(String(date || ""))
      || !validTime(String(time || ""))) return false;
  return Date.parse(`${date}T${time}:00+05:00`) < nowMs;
}
function defaultOversOf(value) {
  const n = Number(value);
  return Number.isInteger(n) && n >= 1 && n <= 50 ? n : 20;
}
function optionalOvers(value, fallback) {
  if (value === undefined || value === null || value === "") {
    return defaultOversOf(fallback);
  }
  return intIn(value, 1, 50, "overs_invalid",
    "Overs must be between 1 and 50.");
}
export function formatOvers(legalBalls) {
  return `${Math.floor(legalBalls / 6)}.${legalBalls % 6}`;
}
export function ballLabel(legalBallsBefore, isLegal) {
  const over = Math.floor(legalBallsBefore / 6);
  const ball = isLegal ? (legalBallsBefore % 6) + 1 : legalBallsBefore % 6;
  return `${over}.${ball}`;
}
export function awardedBatRuns(physicalRuns, strikerCategory) {
  const runs = Number(physicalRuns) || 0;
  return String(strikerCategory || "").toUpperCase() === "B1"
    ? runs * 2 : runs;
}
export function englishCommentary({ label, bowler, striker, runs, extras,
  extraType, isWicket, wicketType, outName, strikerCategory,
  awardedRuns, noBallReason = "", freeHit = false,
  freeHitNext = false }) {
  const awarded = awardedRuns === undefined
    ? awardedBatRuns(runs, strikerCategory) : awardedRuns;
  const b1 = String(strikerCategory || "").toUpperCase() === "B1"
    && runs > 0;
  const doubled = b1 ? `, doubled to ${awarded} runs for the B1 batter` : "";
  if (isWicket) {
    return `${label} overs, ${bowler} to ${striker}, OUT ${wicketType}`
      + ` (${outName || striker})`
      + (runs ? `, ${runs} run${runs === 1 ? "" : "s"} off the bat${doubled}` : "")
      + (extraType !== "None" ? `, ${extraType.toLowerCase()} ${extras}` : "")
      + (extraType === "No Ball" && noBallReason
        ? `. No-ball reason: ${noBallReason}` : "")
      + (freeHitNext ? ". Free hit next ball" : "") + ".";
  }
  if (extraType === "Wide") return `${label} overs, ${bowler} to ${striker}, wide ball, ${extras} run${extras === 1 ? "" : "s"}.`;
  if (extraType === "No Ball") return `${label} overs, ${bowler} to ${striker}, no ball${runs ? `, ${runs} run${runs === 1 ? "" : "s"} off the bat${doubled}` : ""}${noBallReason ? `. No-ball reason: ${noBallReason}` : ""}${freeHitNext ? ". Free hit next ball" : ""}.`;
  if (extraType === "Bye" || extraType === "Leg Bye") {
    return `${label} overs, ${bowler} to ${striker}, ${extras} ${extraType.toLowerCase()}${extras === 1 ? "" : "s"}.`;
  }
  if (runs === 0) return `${label} overs, ${bowler} to ${striker}, no run.`;
  if (runs === 4) return `${label} overs, ${bowler} to ${striker}, FOUR${doubled}.`;
  if (runs === 6) return `${label} overs, ${bowler} to ${striker}, SIX${doubled}.`;
  return `${label} overs, ${bowler} to ${striker}, ${runs} run${runs === 1 ? "" : "s"}${doubled}.`;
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
  const rulesDescription = cleanString(
    pick(body, "rulesDescription", "rules_description", "eventRules",
      "rules"), 5000);
  const contactPhone = normalizeWhatsapp(pick(body, "contactPhone", "phone"));
  const managerEmailsIn = Array.isArray(body.managerEmails) ? body.managerEmails
    : Array.isArray(body.scorerEmails) ? body.scorerEmails
    : String(pick(body, "managerEmails", "scorerEmails", "scorerEmail") || "")
        .split(/[\n,;]+/);
  const managerEmails = [...new Set(managerEmailsIn
    .map((e) => normalizeEmail(e)).filter(Boolean))];
  const teamsIn = Array.isArray(body.teams) ? body.teams : [];
  // The schedule is optional at request time: managers can add
  // matches later. 0 to 100 matches may be supplied up front.
  if (body.matches !== undefined && body.matches !== null
      && !Array.isArray(body.matches)) {
    bad("matches_invalid", "Matches must be a list.");
  }
  const matchesIn = Array.isArray(body.matches) ? body.matches : [];
  const level = normalizeEventLevel(pick(body, "level", "eventLevel"));
  const competitionType = normalizeCompetitionType(
    pick(body, "competitionType", "competition_type"));
  const hostName = cleanString(pick(body, "hostName", "host"), 160);
  const hostCountry = cleanString(pick(body, "hostCountry",
    "host_country"), 120);
  const plannedRaw = pick(body, "plannedMatches", "numberOfMatches",
    "matchCount");
  // Optional means optional (owner order 2026-12-28): empty,
  // missing or 0 all mean "not decided yet" and are accepted;
  // only a filled-in number must be 1 to 100.
  const plannedMatches = plannedRaw === undefined
      || plannedRaw === null || plannedRaw === ""
      || plannedRaw === 0 || plannedRaw === "0"
    ? 0 : intIn(plannedRaw, 1, 100, "planned_matches_invalid",
        "Number of matches planned is optional. Leave it empty, "
        + "or write a number between 1 and 100.");
  if (level === "international" && !hostCountry) {
    bad("host_country_required",
      "For an international event, write the host country.");
  }
  const matchType = normalizeMatchType(
    pick(body, "matchType", "match_type", "categoryType"));
  const format = normalizeFormat(pick(body, "format", "matchFormat"),
    pick(body, "defaultOvers", "default_overs") === undefined
      ? "t20" : "custom");
  const defaultOversRaw = pick(body, "defaultOvers", "default_overs",
    "customOvers");
  const defaultOvers = formatOversFor(format, matchType,
    defaultOversRaw === undefined ? 20 : defaultOversRaw,
    "default_overs_invalid");
  if (eventName.length < 3) bad("event_name_required",
    "Write the event or series name, at least 3 characters.");
  if (!isValidWhatsapp(contactPhone)) bad("contact_phone_invalid", "Enter a valid contact number with country code.");
  if (!managerEmails.length || managerEmails.length > 10) bad("manager_emails_required", "Enter between 1 and 10 event manager or scorer BCW account emails, one on each line.");
  if (teamsIn.length < 2 || teamsIn.length > 16) bad("teams_invalid", "Add between 2 and 16 teams.");
  if (matchesIn.length > 100) bad("matches_invalid", "Add at most 100 matches.");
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
      const rawCategory = cleanString(typeof p === "string" ? "" : p?.category, 10).toUpperCase();
      const category = matchType === "open" ? "OPEN" : rawCategory;
      if (!pname || seen.has(pname.toLowerCase())) bad("player_name_invalid", `Every player in ${name} needs a different name.`);
      if (matchType === "blind" && !["B1", "B2", "B3"].includes(category)) bad("player_category_invalid", "Every player in a blind match needs category B1, B2 or B3, so B1 double runs are applied correctly.");
      seen.add(pname.toLowerCase());
      return { name: pname, category,
        ...playerProfile(typeof p === "string" ? {} : p, matchType) };
    });
    const country = cleanString(t?.country, 120);
    if (level === "international" && !country) {
      bad("team_country_required",
        `For an international event, write the country for ${name}.`);
    }
    return { name, country, players };
  });
  const matches = matchesIn.map((m) => {
    const date = cleanString(pick(m, "date", "matchDate"), 10);
    const time = cleanString(pick(m, "time", "matchTime"), 5);
    const venue = cleanString(m?.venue, 160);
    const matchFormat = normalizeFormat(
      pick(m, "format", "matchFormat"), format);
    const overs = formatOversFor(matchFormat, matchType,
      m?.overs === undefined || m?.overs === "" ? defaultOvers : m.overs);
    const scheduleNote = cleanString(
      pick(m, "scheduleNote", "schedule_note", "rescheduleReason"), 1000);
    const teamA = cleanString(pick(m, "teamA", "team_a"), 120);
    const teamB = cleanString(pick(m, "teamB", "team_b"), 120);
    if (!validDate(date)) bad("match_date_invalid", "Write the match date like 2026-12-25, year, month, day.");
    if (!validTime(time)) bad("match_time_invalid", "Write the match time like 10:00, 24-hour clock.");
    if (!teamNames.has(teamA.toLowerCase()) || !teamNames.has(teamB.toLowerCase())
        || teamA.toLowerCase() === teamB.toLowerCase()) {
      bad("match_teams_invalid", "Every match needs two different teams from the team list.");
    }
    return { date, time, venue, overs, format: matchFormat,
      scheduleNote, teamA, teamB, stage: normalizeStage(m?.stage) };
  });
  return { eventName, description, rulesDescription, contactPhone, managerEmails, scorerEmail: managerEmails[0], level, competitionType, hostName, hostCountry, plannedMatches,
    structure: competitionStructure(teams.length, competitionType),
    matchType, format, defaultOvers, teams, matches };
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
    const latest = await first(env,
      `SELECT seq, commentary_en, custom_commentary FROM cricket_balls
        WHERE match_id = ? AND is_undone = 0 ORDER BY seq DESC LIMIT 1`,
      match.id).catch(() => null);
    const scoreText = match.battingTeam
      ? `${match.battingTeam} ${match.runs ?? 0}/${match.wickets ?? 0}`
        + `, overs ${match.oversText || "0.0"}`
        + (match.targetRuns ? `, target ${match.targetRuns}` : "")
      : (match.resultText || "");
    await schedulePush(ctx, sendPushToTokens(env, rows, {
      kind: "cricket", group: `cricket:${match.id}`,
      target: "cricket", chat: match.id, name: title,
      message: cleanString(message, 220), title,
      matchId: match.id, version: String(match.version || ""),
      seq: latest ? String(latest.seq) : "",
      status: match.status || "", scoreText,
      commentary: latest
        ? cleanString(latest.commentary_en
          + (latest.custom_commentary
            ? ` ${latest.custom_commentary}` : ""), 400) : "",
      createdAt: nowIso(), app: "public",
    }, { collapseKey: `bcw-cricket-${match.id}` }));
  } catch { /* push is best-effort; live screen also refreshes */ }
}

const STAGES = { league: "League or Group", group: "League or Group",
  semi_final: "Semi-final", semifinal: "Semi-final",
  final: "Final", friendly: "Friendly or Series",
  series: "Friendly or Series" };
function normalizeStage(value) {
  const raw = cleanString(value, 30).toLowerCase()
    .replace(/[\s/-]+/g, "_");
  if (!raw) return "league";
  if (raw === "group") return "league";
  if (raw === "semifinal") return "semi_final";
  if (raw === "series") return "friendly";
  if (["league", "semi_final", "final", "friendly"].includes(raw)) {
    return raw;
  }
  bad("stage_invalid",
    "Choose League or Group, Semi-final, Final, or Friendly or Series.");
}
function stageLabel(stage) {
  return STAGES[normalizeStage(stage)] || "League or Group";
}
function matchSummary(m, isManager = false) {
  return {
    id: m.id, eventId: m.event_id, eventName: m.event_name || "",
    teamAId: m.team_a_id, teamBId: m.team_b_id,
    teamA: m.team_a_name || "", teamB: m.team_b_name || "",
    date: m.match_date, time: m.match_time, venue: m.venue || "",
    stage: normalizeStage(m.stage), stageLabel: stageLabel(m.stage),
    matchType: normalizeMatchType(m.event_match_type),
    matchTypeLabel: normalizeMatchType(m.event_match_type) === "open"
      ? "Sighted Cricket" : "Blind Cricket",
    format: normalizeFormat(m.format),
    formatLabel: formatLabel(normalizeFormat(m.format),
      Number(m.overs)),
    matchNumber: Number(m.match_number || 0),
    eventLevel: normalizeEventLevel(m.event_level),
    competitionType: normalizeCompetitionType(
      m.event_competition_type),
    updateType: m.update_type || "",
    latestUpdate: m.latest_update || "",
    weather: m.weather || "",
    groundCondition: m.ground_condition || "",
    // overs is the effective allocation (revised when rain-shortened).
    overs: Number(m.revised_overs || m.overs),
    originalOvers: Number(m.overs),
    revisedOvers: m.revised_overs ? Number(m.revised_overs) : null,
    revisedTarget: m.revised_target ? Number(m.revised_target) : null,
    revisionNote: m.revision_note || "",
    defaultOvers: defaultOversOf(m.event_default_overs),
    rulesDescription: m.event_rules_description || "",
    scheduleNote: m.schedule_note || "",
    endDescription: m.end_description || "",
    substituteNote: m.substitute_note || "",
    playerOfMatchId: m.player_of_match_id || null,
    playerOfMatchReason: m.player_of_match_reason || "",
    playerOfMatch: m.player_of_match_id ? {
      id: m.player_of_match_id, playerId: m.player_of_match_id,
      name: m.player_of_match_name || "",
      reason: m.player_of_match_reason || "",
    } : null,
    delayed: matchDelayed(m.status, m.match_date, m.match_time),
    isManager: Boolean(isManager),
    status: m.status,
    resultText: m.result_text || "", version: Number(m.version),
    scorerUserId: m.scorer_user_id,
    inningsNumber: m.innings_number ? Number(m.innings_number) : null,
    battingTeamId: m.batting_team_id || null,
    battingTeam: m.batting_team_name || "",
    runs: m.total_runs === null || m.total_runs === undefined ? null : Number(m.total_runs),
    wickets: m.team_wickets === null || m.team_wickets === undefined ? null : Number(m.team_wickets),
    legalBalls: m.legal_balls === null || m.legal_balls === undefined ? null : Number(m.legal_balls),
    oversText: m.legal_balls === null || m.legal_balls === undefined ? "" : formatOvers(Number(m.legal_balls)),
    targetRuns: m.target_runs ? Number(m.target_runs)
      : m.revised_target ? Number(m.revised_target) : null,
    updatedAt: m.updated_at,
  };
}
const MATCH_SELECT = `
  SELECT m.*, e.name AS event_name, e.default_overs AS event_default_overs,
         e.match_type AS event_match_type, e.format AS event_format,
         e.level AS event_level,
         e.competition_type AS event_competition_type,
         e.rules_description AS event_rules_description,
         e.player_of_tournament_id, e.player_of_tournament_reason,
         pot.name AS player_of_tournament_name,
         pom.name AS player_of_match_name,
         ta.name AS team_a_name,
         tb.name AS team_b_name, i.innings_number, i.batting_team_id,
         bt.name AS batting_team_name, i.total_runs, i.team_wickets,
         i.legal_balls, i.target_runs, i.allocated_overs
    FROM cricket_matches m
    JOIN cricket_events e ON e.id = m.event_id
    JOIN cricket_teams ta ON ta.id = m.team_a_id
    JOIN cricket_teams tb ON tb.id = m.team_b_id
    LEFT JOIN cricket_players pom ON pom.id = m.player_of_match_id
    LEFT JOIN cricket_players pot ON pot.id = e.player_of_tournament_id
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

function officialPlayer(id, name, reason) {
  return id ? { id, playerId: id, name: name || "",
    reason: reason || "" } : null;
}
async function tournamentAwards(env, event, stats) {
  const out = {};
  for (const cat of ["B1", "B2", "B3"]) {
    const id = event[`pot_${cat.toLowerCase()}_id`];
    let name = "";
    if (id) {
      const row = await first(env,
        "SELECT name FROM cricket_players WHERE id = ?", id)
        .catch(() => null);
      name = row?.name || "";
    }
    const official = officialPlayer(id, name,
      event[`pot_${cat.toLowerCase()}_reason`]);
    out[cat] = { category: cat, ...(official || {}),
      suggestion: stats?.suggestedPlayerOfTournamentByCategory
        ?.[cat] || null };
  }
  return out;
}
async function managersList(env, eventId) {
  const rows = await all(env,
    `SELECT u.id, u.name FROM cricket_event_managers em
       JOIN users u ON u.id = em.user_id WHERE em.event_id = ?
      ORDER BY u.name ASC`, eventId);
  return rows.map((m) => ({ id: m.id, name: m.name }));
}

// ---------- Points table, NRR, stats (derived, never stored) ----------
// Points: win 2, tie 1, loss 0. Only completed matches count;
// abandoned / cancelled (no-result) matches are excluded entirely.
// NRR = runsFor/oversFaced - runsAgainst/oversBowled. An all-out
// innings counts the full allocated overs. With a revised target,
// the side batting first is credited with revisedTarget-1 runs off
// the chase allocation (the standard DLS NRR treatment), while the
// chasing side's actual runs and overs (all-out = revised
// allocation) count as recorded.
function allocatedOversFor(match, inn) {
  return Number(inn?.allocated_overs || match.revised_overs
    || match.overs) || 20;
}
function inningsCredit(match, inn, inningsList) {
  const allocated = allocatedOversFor(match, inn);
  let runs = Number(inn.total_runs);
  let balls = Number(inn.legal_balls);
  if (Number(inn.team_wickets) >= 10) balls = allocated * 6;
  if (Number(inn.innings_number) === 1 && match.revised_target) {
    const chase = inningsList.find(
      (i) => Number(i.innings_number) === 2);
    const chaseAllocated = chase
      ? allocatedOversFor(match, chase)
      : Number(match.revised_overs || match.overs) || allocated;
    runs = Number(match.revised_target) - 1;
    balls = chaseAllocated * 6;
  }
  return { battingTeamId: inn.batting_team_id,
    bowlingTeamId: inn.bowling_team_id, runs, balls };
}
function nrrValue(runsFor, ballsFaced, runsAgainst, ballsBowled) {
  if (!ballsFaced || !ballsBowled) return 0;
  return runsFor / (ballsFaced / 6) - runsAgainst / (ballsBowled / 6);
}
function round3(n) { return Math.round(n * 1000) / 1000; }
function nrrText(n) {
  const r = round3(n);
  return `${r > 0 ? "+" : ""}${r.toFixed(3)}`;
}
function blankTableRow(team) {
  return { teamId: team.id, team: team.name, name: team.name,
    played: 0, won: 0, lost: 0, tied: 0, points: 0,
    runsFor: 0, ballsFaced: 0, runsAgainst: 0, ballsBowled: 0 };
}
function finishTableRow(row) {
  const nrr = nrrValue(row.runsFor, row.ballsFaced,
    row.runsAgainst, row.ballsBowled);
  return { ...row, oversFaced: formatOvers(row.ballsFaced),
    oversFacedText: formatOvers(row.ballsFaced),
    oversBowled: formatOvers(row.ballsBowled),
    oversBowledText: formatOvers(row.ballsBowled),
    nrr: round3(nrr), nrrText: nrrText(nrr) };
}
async function pointsTable(env, eventId, teams) {
  const rows = new Map(teams.map((t) => [t.id, blankTableRow(t)]));
  const matches = await all(env,
    `SELECT * FROM cricket_matches
      WHERE event_id = ? AND status = 'completed'
        AND (stage IS NULL OR stage = '' OR stage = 'league')`,
    eventId);
  if (matches.length) {
    const innings = await all(env,
      `SELECT i.* FROM cricket_innings i
         JOIN cricket_matches m ON m.id = i.match_id
        WHERE m.event_id = ? AND m.status = 'completed'
          AND (m.stage IS NULL OR m.stage = ''
            OR m.stage = 'league')
        ORDER BY i.match_id, i.innings_number`, eventId);
    const byMatch = new Map();
    for (const inn of innings) {
      if (!byMatch.has(inn.match_id)) byMatch.set(inn.match_id, []);
      byMatch.get(inn.match_id).push(inn);
    }
    for (const match of matches) {
      const a = rows.get(match.team_a_id);
      const b = rows.get(match.team_b_id);
      if (!a || !b) continue;
      a.played++; b.played++;
      if (match.winner_team_id === match.team_a_id) {
        a.won++; a.points += 2; b.lost++;
      } else if (match.winner_team_id === match.team_b_id) {
        b.won++; b.points += 2; a.lost++;
      } else {
        a.tied++; b.tied++; a.points += 1; b.points += 1;
      }
      const list = byMatch.get(match.id) || [];
      for (const inn of list) {
        const credit = inningsCredit(match, inn, list);
        const batting = rows.get(credit.battingTeamId);
        const bowling = rows.get(credit.bowlingTeamId);
        if (!batting || !bowling) continue;
        batting.runsFor += credit.runs;
        batting.ballsFaced += credit.balls;
        bowling.runsAgainst += credit.runs;
        bowling.ballsBowled += credit.balls;
      }
    }
  }
  return [...rows.values()].map(finishTableRow).sort((x, y) =>
    y.points - x.points || y.nrr - x.nrr || y.won - x.won
    || x.team.localeCompare(y.team));
}
// One completed match's points/NRR effect, for the match summary.
function matchPointsEffect(match, inningsList, teamNames) {
  if (match.status !== "completed"
      || normalizeStage(match.stage) !== "league") return [];
  const rows = new Map([match.team_a_id, match.team_b_id].map((id) =>
    [id, blankTableRow({ id, name: teamNames.get(id) || "" })]));
  for (const row of rows.values()) row.played = 1;
  const a = rows.get(match.team_a_id), b = rows.get(match.team_b_id);
  if (match.winner_team_id === match.team_a_id) {
    a.won = 1; a.points = 2; b.lost = 1;
  } else if (match.winner_team_id === match.team_b_id) {
    b.won = 1; b.points = 2; a.lost = 1;
  } else {
    a.tied = 1; b.tied = 1; a.points = 1; b.points = 1;
  }
  for (const inn of inningsList) {
    const credit = inningsCredit(match, inn, inningsList);
    const batting = rows.get(credit.battingTeamId);
    const bowling = rows.get(credit.bowlingTeamId);
    if (!batting || !bowling) continue;
    batting.runsFor += credit.runs;
    batting.ballsFaced += credit.balls;
    bowling.runsAgainst += credit.runs;
    bowling.ballsBowled += credit.balls;
  }
  return [...rows.values()].map((row) => {
    const finished = finishTableRow(row);
    return { ...finished, matchNrr: finished.nrr,
      matchNrrText: finished.nrrText };
  });
}
function playerSuggestion(players, scope) {
  // Transparent heuristic: runs + 20 per wicket + boundary bonus.
  let best = null;
  for (const p of players) {
    const score = p.runs + p.wickets * 20 + p.fours + p.sixes * 2;
    if (score <= 0) continue;
    const candidate = { playerId: p.playerId, name: p.name,
      teamId: p.teamId, team: p.team, score,
      runs: p.runs, wickets: p.wickets, fours: p.fours,
      sixes: p.sixes,
      reason: `${p.runs} runs, ${p.wickets} wicket${p.wickets === 1 ? "" : "s"}, ${p.fours} fours and ${p.sixes} sixes ${scope}.` };
    if (!best || candidate.score > best.score
        || (candidate.score === best.score
          && (candidate.runs > best.runs
            || (candidate.runs === best.runs
              && candidate.name.localeCompare(best.name) < 0)))) {
      best = candidate;
    }
  }
  return best;
}
// Tournament stats/facts from recorded (non-undone) balls only.
async function eventStats(env, eventId, teams, matchType = "blind") {
  const balls = await all(env,
    `SELECT b.*, i.innings_number,
            sp.name AS striker_name, sp.team_id AS striker_team_id,
            sp.category AS striker_category_player,
            st.name AS striker_team_name,
            bp.name AS bowler_name, bp.team_id AS bowler_team_id,
            bp.category AS bowler_category,
            bt.name AS bowler_team_name,
            op.name AS out_name, op.team_id AS out_team_id,
            ot.name AS out_team_name, op.category AS out_category
       FROM cricket_balls b
       JOIN cricket_matches m ON m.id = b.match_id
       JOIN cricket_innings i ON i.id = b.innings_id
       LEFT JOIN cricket_players sp ON sp.id = b.striker_id
       LEFT JOIN cricket_teams st ON st.id = sp.team_id
       LEFT JOIN cricket_players bp ON bp.id = b.bowler_id
       LEFT JOIN cricket_teams bt ON bt.id = bp.team_id
       LEFT JOIN cricket_players op ON op.id = b.out_player_id
       LEFT JOIN cricket_teams ot ON ot.id = op.team_id
      WHERE m.event_id = ? AND b.is_undone = 0
      ORDER BY b.match_id, b.seq`, eventId);
  const players = new Map();
  const ensurePlayer = (id, name, teamId, team, category) => {
    if (!id) return null;
    if (!players.has(id)) {
      players.set(id, { playerId: id, name: name || "Player",
        teamId: teamId || null, team: team || "",
        category: category || "", matches: new Set(),
        battingInnings: new Set(), runs: 0, ballsFaced: 0,
        fours: 0, sixes: 0, dismissals: 0, highestScore: 0,
        wickets: 0, legalBallsBowled: 0, runsConceded: 0 });
    }
    return players.get(id);
  };
  const teamRows = new Map(teams.map((t) => [t.id, {
    teamId: t.id, team: t.name, name: t.name, matches: new Set(),
    runsFor: 0, runsAgainst: 0, wicketsLost: 0, wicketsTaken: 0,
    fours: 0, sixes: 0, ballsFaced: 0, ballsBowled: 0 }]));
  const battingInnings = new Map(); // innings|player -> entry
  const bowlingInnings = new Map();
  for (const ball of balls) {
    const batter = ensurePlayer(ball.striker_id, ball.striker_name,
      ball.striker_team_id, ball.striker_team_name,
      ball.striker_category_player);
    const bowler = ensurePlayer(ball.bowler_id, ball.bowler_name,
      ball.bowler_team_id, ball.bowler_team_name, ball.bowler_category);
    const physical = ball.physical_runs_off_bat === null
      || ball.physical_runs_off_bat === undefined
      ? Number(ball.runs_off_bat) : Number(ball.physical_runs_off_bat);
    const batRuns = (ball.extra_type === "None"
      || ball.extra_type === "No Ball") ? Number(ball.runs_off_bat) : 0;
    const countsWicket = ball.is_wicket
      && ball.wicket_type !== "Retired Hurt";
    const bowlerWicket = ball.is_wicket
      && !NO_BOWLER_WICKET.includes(ball.wicket_type);
    let conceded = 0;
    if (ball.extra_type === "None" || ball.extra_type === "No Ball") {
      conceded = Number(ball.runs_off_bat) + Number(ball.extras);
    } else if (ball.extra_type === "Wide") {
      conceded = Number(ball.extras);
    }
    if (batter) {
      batter.matches.add(ball.match_id);
      batter.battingInnings.add(ball.innings_id);
      batter.runs += batRuns;
      if (ball.extra_type !== "Wide") batter.ballsFaced++;
      if (physical === 4 && batRuns) batter.fours++;
      if (physical === 6 && batRuns) batter.sixes++;
      const key = `${ball.innings_id}|${batter.playerId}`;
      if (!battingInnings.has(key)) {
        battingInnings.set(key, { playerId: batter.playerId,
          name: batter.name, teamId: batter.teamId, team: batter.team,
          matchId: ball.match_id,
          inningsNumber: Number(ball.innings_number),
          runs: 0, balls: 0, fours: 0, sixes: 0 });
      }
      const entry = battingInnings.get(key);
      entry.runs += batRuns;
      if (ball.extra_type !== "Wide") entry.balls++;
      if (physical === 4 && batRuns) entry.fours++;
      if (physical === 6 && batRuns) entry.sixes++;
    }
    if (ball.is_wicket && ball.out_player_id) {
      const out = ensurePlayer(ball.out_player_id, ball.out_name,
        ball.out_team_id, ball.out_team_name, ball.out_category);
      if (out) {
        out.matches.add(ball.match_id);
        out.battingInnings.add(ball.innings_id);
        if (countsWicket) out.dismissals++;
      }
    }
    if (bowler) {
      bowler.matches.add(ball.match_id);
      if (ball.is_legal) bowler.legalBallsBowled++;
      bowler.runsConceded += conceded;
      if (bowlerWicket) bowler.wickets++;
      const key = `${ball.innings_id}|${bowler.playerId}`;
      if (!bowlingInnings.has(key)) {
        bowlingInnings.set(key, { playerId: bowler.playerId,
          name: bowler.name, teamId: bowler.teamId, team: bowler.team,
          matchId: ball.match_id,
          inningsNumber: Number(ball.innings_number),
          wickets: 0, runsConceded: 0, legalBalls: 0 });
      }
      const entry = bowlingInnings.get(key);
      if (bowlerWicket) entry.wickets++;
      entry.runsConceded += conceded;
      if (ball.is_legal) entry.legalBalls++;
    }
    const battingTeam = teamRows.get(ball.striker_team_id);
    const bowlingTeam = teamRows.get(ball.bowler_team_id);
    if (battingTeam) {
      battingTeam.matches.add(ball.match_id);
      battingTeam.runsFor += Number(ball.runs_off_bat)
        + Number(ball.extras);
      if (countsWicket) battingTeam.wicketsLost++;
      if (physical === 4 && batRuns) battingTeam.fours++;
      if (physical === 6 && batRuns) battingTeam.sixes++;
      if (ball.is_legal) battingTeam.ballsFaced++;
    }
    if (bowlingTeam) {
      bowlingTeam.matches.add(ball.match_id);
      bowlingTeam.runsAgainst += Number(ball.runs_off_bat)
        + Number(ball.extras);
      if (bowlerWicket) bowlingTeam.wicketsTaken++;
      if (ball.is_legal) bowlingTeam.ballsBowled++;
    }
  }
  for (const entry of battingInnings.values()) {
    const p = players.get(entry.playerId);
    if (p && entry.runs > p.highestScore) p.highestScore = entry.runs;
  }
  const playerList = [...players.values()].map((p) => ({
    playerId: p.playerId, name: p.name, teamId: p.teamId,
    team: p.team, category: matchType === "open" ? "" : p.category,
    matches: p.matches.size,
    runs: p.runs, ballsFaced: p.ballsFaced, fours: p.fours,
    sixes: p.sixes, dismissals: p.dismissals,
    highestScore: p.highestScore,
    battingInnings: p.battingInnings.size,
    notOuts: Math.max(0, p.battingInnings.size - p.dismissals),
    battingAverage: p.dismissals
      ? round3(p.runs / p.dismissals) : null,
    strikeRate: p.ballsFaced
      ? round3(p.runs / p.ballsFaced * 100) : null,
    wickets: p.wickets, legalBallsBowled: p.legalBallsBowled,
    oversBowled: formatOvers(p.legalBallsBowled),
    runsConceded: p.runsConceded,
    bowlingAverage: p.wickets
      ? round3(p.runsConceded / p.wickets) : null,
    economy: p.legalBallsBowled
      ? round3(p.runsConceded / (p.legalBallsBowled / 6)) : null,
  })).sort((x, y) => y.runs - x.runs || y.wickets - x.wickets
    || x.name.localeCompare(y.name));
  const pickFact = (list, value, tie) => {
    let best = null;
    for (const item of list) {
      if (!value(item)) continue;
      if (!best || value(item) > value(best)
          || (value(item) === value(best) && tie(item, best) < 0)) {
        best = item;
      }
    }
    return best;
  };
  const byName = (x, y) => x.name.localeCompare(y.name);
  const facts = {
    mostRuns: pickFact(playerList, (p) => p.runs,
      (x, y) => x.ballsFaced - y.ballsFaced || byName(x, y)),
    mostWickets: pickFact(playerList, (p) => p.wickets,
      (x, y) => x.runsConceded - y.runsConceded || byName(x, y)),
    highestIndividualScore: pickFact([...battingInnings.values()],
      (e) => e.runs, (x, y) => x.balls - y.balls || byName(x, y)),
    bestBowlingInnings: pickFact([...bowlingInnings.values()],
      (e) => e.wickets,
      (x, y) => x.runsConceded - y.runsConceded
        || x.legalBalls - y.legalBalls || byName(x, y)),
    mostFours: pickFact(playerList, (p) => p.fours,
      (x, y) => x.ballsFaced - y.ballsFaced || byName(x, y)),
    mostSixes: pickFact(playerList, (p) => p.sixes,
      (x, y) => x.ballsFaced - y.ballsFaced || byName(x, y)),
  };
  if (facts.bestBowlingInnings) {
    facts.bestBowlingInnings = { ...facts.bestBowlingInnings,
      oversText: formatOvers(facts.bestBowlingInnings.legalBalls) };
  }
  return {
    facts,
    players: playerList,
    teams: [...teamRows.values()].map((t) => ({ ...t,
      matches: t.matches.size,
      oversFaced: formatOvers(t.ballsFaced),
      oversBowled: formatOvers(t.ballsBowled) })),
    suggestedPlayerOfTournament:
      playerSuggestion(playerList, "in the tournament"),
    suggestedPlayerOfTournamentByCategory: matchType === "open" ? {} : {
      B1: playerSuggestion(
        playerList.filter((p) => p.category === "B1"),
        "in the tournament, B1 category"),
      B2: playerSuggestion(
        playerList.filter((p) => p.category === "B2"),
        "in the tournament, B2 category"),
      B3: playerSuggestion(
        playerList.filter((p) => p.category === "B3"),
        "in the tournament, B3 category"),
    },
  };
}

// ---------- Member: events / matches / history ----------
export async function cricketHome(request, env) {
  const { user } = await requireApprovedUser(request, env);
  await gate(env, user.id);
  const events = await all(env,
    `SELECT e.*, pot.name AS player_of_tournament_name,
       COUNT(m.id) AS match_count,
       SUM(CASE WHEN m.status IN ('live','innings_break') THEN 1 ELSE 0 END) AS live_count,
       SUM(CASE WHEN m.status = 'scheduled' THEN 1 ELSE 0 END) AS upcoming_count,
       SUM(CASE WHEN m.status = 'completed' THEN 1 ELSE 0 END) AS completed_count,
       MIN(m.match_date) AS first_date, MAX(m.match_date) AS last_date
     FROM cricket_events e LEFT JOIN cricket_matches m ON m.event_id = e.id
     LEFT JOIN cricket_players pot ON pot.id = e.player_of_tournament_id
     WHERE e.status != 'cancelled'
     GROUP BY e.id, pot.name
     ORDER BY live_count DESC, first_date ASC, e.created_at DESC
     LIMIT 100`);
  const mine = await all(env,
    "SELECT id, event_name, status, rejection_reason, event_id, created_at FROM cricket_requests WHERE requester_id = ? ORDER BY created_at DESC LIMIT 20",
    user.id);
  const managed = await all(env,
    "SELECT event_id FROM cricket_event_managers WHERE user_id = ?", user.id);
  const managedEvents = new Set(managed.map((r) => r.event_id));
  const matchRows = await all(env,
    `${MATCH_SELECT} WHERE m.status != 'cancelled'
     ORDER BY m.match_date ASC, m.match_time ASC LIMIT 200`);
  const matches = sortMatches(matchRows.map((m) =>
    matchSummary(m, managedEvents.has(m.event_id))));
  const managerRows = await all(env,
    `SELECT em.event_id, u.id, u.name FROM cricket_event_managers em
       JOIN users u ON u.id = em.user_id
       JOIN cricket_events e ON e.id = em.event_id
      WHERE e.status != 'cancelled' ORDER BY u.name ASC LIMIT 1000`);
  const managersByEvent = new Map();
  for (const r of managerRows) {
    if (!managersByEvent.has(r.event_id)) managersByEvent.set(r.event_id, []);
    managersByEvent.get(r.event_id).push({ id: r.id, name: r.name });
  }
  // Manager-row membership is the authority, so a removed manager
  // (even the original scorer) no longer sees scorer matches.
  const scorerMatches = matches.filter((m) => m.isManager
    && ["scheduled", "live", "innings_break"].includes(m.status));
  return ok({
    feature: CRICKET_LABEL,
    liveMatches: matches.filter((m) => ["live", "innings_break"].includes(m.status)),
    upcomingMatches: matches.filter((m) => m.status === "scheduled"),
    completedMatches: matches.filter((m) => m.status === "completed"),
    events: events.map((e) => ({
      id: e.id, name: e.name, description: e.description || "",
      status: e.status,
      defaultOvers: defaultOversOf(e.default_overs),
      matchType: normalizeMatchType(e.match_type),
      matchTypeLabel: normalizeMatchType(e.match_type) === "open"
        ? "Sighted Cricket" : "Blind Cricket",
      format: normalizeFormat(e.format),
      formatLabel: formatLabel(normalizeFormat(e.format),
        defaultOversOf(e.default_overs)),
      level: normalizeEventLevel(e.level),
      hostName: e.host_name || "", hostCountry: e.host_country || "",
      competitionType: normalizeCompetitionType(e.competition_type),
      plannedMatches: Number(e.planned_matches || 0),
      rulesDescription: e.rules_description || "",
      playerOfTournament: officialPlayer(e.player_of_tournament_id,
        e.player_of_tournament_name, e.player_of_tournament_reason),
      isManager: managedEvents.has(e.id),
      managers: managersByEvent.get(e.id) || [],
      matchCount: Number(e.match_count || 0),
      liveCount: Number(e.live_count || 0),
      upcomingCount: Number(e.upcoming_count || 0),
      delayedCount: matches.filter((m) => m.eventId === e.id && m.delayed).length,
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
    `SELECT e.*, pot.name AS player_of_tournament_name
       FROM cricket_events e
       LEFT JOIN cricket_players pot
         ON pot.id = e.player_of_tournament_id
      WHERE e.id = ? AND e.status != 'cancelled'`, eventId);
  if (!event) throw new ApiError(404, "event_not_found", "Event not found.");
  const managers = await managersList(env, eventId);
  const isManager = managers.some((m) => m.id === user.id);
  const matches = sortMatches((await all(env,
    `${MATCH_SELECT} WHERE m.event_id = ?`, eventId))
    .map((m) => matchSummary(m, isManager)));
  const teams = await all(env,
    "SELECT id, name, country, points FROM cricket_teams WHERE event_id = ? ORDER BY points DESC, name ASC",
    eventId);
  const players = await all(env,
    `SELECT p.id, p.team_id, p.name, p.category, p.role,
            p.batting_hand, p.bowling_style, p.bowling_action FROM cricket_players p
       JOIN cricket_teams t ON t.id = p.team_id WHERE t.event_id = ?
      ORDER BY t.name ASC, p.name ASC`, eventId);
  const table = await pointsTable(env, eventId, teams);
  const tableByTeam = new Map(table.map((row) => [row.teamId, row]));
  const matchType = normalizeMatchType(event.match_type);
  const eventLevel = normalizeEventLevel(event.level);
  const competitionType = normalizeCompetitionType(
    event.competition_type);
  const stats = await eventStats(env, eventId, teams, matchType);
  const playerOfTournament = officialPlayer(
    event.player_of_tournament_id, event.player_of_tournament_name,
    event.player_of_tournament_reason);
  const playerOfTournamentByCategory = matchType === "open" ? {}
    : await tournamentAwards(env, event, stats);
  return ok({
    managers,
    isManager,
    defaultOvers: defaultOversOf(event.default_overs),
    matchType, level: eventLevel,
    hostName: event.host_name || "",
    hostCountry: event.host_country || "",
    competitionType,
    plannedMatches: Number(event.planned_matches || 0),
    structure: competitionStructure(teams.length, competitionType),
    matchTypeLabel: matchType === "open"
      ? "Sighted Cricket" : "Blind Cricket",
    format: normalizeFormat(event.format),
    formatLabel: formatLabel(normalizeFormat(event.format),
      defaultOversOf(event.default_overs)),
    rulesDescription: event.rules_description || "",
    pointsTable: table,
    stats,
    playerOfTournament,
    playerOfTournamentByCategory,
    suggestedPlayerOfTournament: stats.suggestedPlayerOfTournament,
    suggestedPlayerOfTournamentByCategory:
      stats.suggestedPlayerOfTournamentByCategory,
    event: { id: event.id, name: event.name,
      description: event.description || "", status: event.status,
      defaultOvers: defaultOversOf(event.default_overs),
      matchType, level: eventLevel,
    hostName: event.host_name || "",
    hostCountry: event.host_country || "",
    competitionType,
    plannedMatches: Number(event.planned_matches || 0),
    structure: competitionStructure(teams.length, competitionType),
    matchTypeLabel: matchType === "open"
        ? "Sighted Cricket" : "Blind Cricket",
      format: normalizeFormat(event.format),
      formatLabel: formatLabel(normalizeFormat(event.format),
        defaultOversOf(event.default_overs)),
      rulesDescription: event.rules_description || "",
      playerOfTournament,
      playerOfTournamentByCategory,
      suggestedPlayerOfTournament: stats.suggestedPlayerOfTournament,
      suggestedPlayerOfTournamentByCategory:
        stats.suggestedPlayerOfTournamentByCategory,
      pointsTable: table,
      isManager, managers },
    liveMatches: matches.filter((m) => ["live", "innings_break"].includes(m.status)),
    upcomingMatches: matches.filter((m) => m.status === "scheduled"),
    completedMatches: matches.filter((m) => m.status === "completed"),
    matches,
    teams: teams.map((t) => {
      const row = tableByTeam.get(t.id);
      return { id: t.id, name: t.name, country: t.country || "",
        // Points are derived from completed matches, not the
        // stored counter, so the table can never drift.
        points: row ? row.points : 0,
        played: row?.played || 0, won: row?.won || 0,
        lost: row?.lost || 0, tied: row?.tied || 0,
        nrr: row?.nrr || 0, nrrText: row?.nrrText || "0.000",
        players: players.filter((p) => p.team_id === t.id)
          .map((p) => ({ id: p.id, name: p.name,
            category: matchType === "open" ? "" : (p.category || ""),
            role: p.role || "", battingHand: p.batting_hand || "",
            bowlingStyle: cleanBowlingStyle(p.bowling_style,
              matchType),
            bowlingAction: p.bowling_action || "" })) };
    }),
  });
}

async function matchDetail(env, matchId, userId, afterSeq = 0) {
  const row = await first(env, `${MATCH_SELECT} WHERE m.id = ?`, matchId);
  if (!row) throw new ApiError(404, "match_not_found", "Match not found.");
  const innings = await all(env,
    `SELECT i.*, bt.name AS batting_team_name, bw.name AS bowling_team_name,
            ps.name AS striker_name, ps.category AS striker_category,
            pn.name AS non_striker_name, pn.category AS non_striker_category,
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
  const managers = await managersList(env, row.event_id);
  const isManager = managers.some((m) => m.id === userId);
  const squadPlayers = await all(env,
    `SELECT p.id, p.team_id, p.name, p.category, p.role,
            p.batting_hand, p.bowling_style, p.bowling_action FROM cricket_players p
      WHERE p.team_id IN (?, ?) ORDER BY p.name ASC`,
    row.team_a_id, row.team_b_id);
  const playing = await all(env,
    "SELECT player_id FROM cricket_match_players WHERE match_id = ?", matchId);
  // Before setup there is no XI yet, so the full squads are shown
  // for selection. Once an XI is selected, players (and therefore
  // the scorecards built from them) are the XI only.
  const playingIds = new Set(playing.map((p) => p.player_id));
  const players = playingIds.size
    ? squadPlayers.filter((p) => playingIds.has(p.id)) : squadPlayers;
  const following = userId ? await first(env,
    "SELECT 1 AS yes FROM cricket_followers WHERE match_id = ? AND user_id = ?",
    matchId, userId) : null;
  // Scorecards from retained balls.
  const allBalls = afterSeq
    ? await all(env, "SELECT * FROM cricket_balls WHERE match_id = ? AND is_undone = 0 ORDER BY seq ASC", matchId)
    : [...balls].reverse();
  const bat = new Map(), bowl = new Map();
  for (const p of players) {
    bat.set(p.id, { playerId: p.id, name: p.name,
      category: normalizeMatchType(row.event_match_type) === "open"
        ? "" : (p.category || ""), teamId: p.team_id,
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
        const physical = b.physical_runs_off_bat === null
          || b.physical_runs_off_bat === undefined
          ? Number(b.runs_off_bat) : Number(b.physical_runs_off_bat);
        if (physical === 4) batter.fours++;
        if (physical === 6) batter.sixes++;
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
      if (b.is_wicket && !NO_BOWLER_WICKET.includes(b.wicket_type)) bowler.wickets++;
    }
  }
  // Automatic summary from recorded balls/scorecard: innings
  // totals, top batter/bowler per innings and match, result,
  // target, points/NRR effect when completed, official Player of
  // the Match, and the manager end description appended last.
  const squadById = new Map(squadPlayers.map((p) => [p.id, p]));
  const teamNames = new Map([[row.team_a_id, row.team_a_name || ""],
    [row.team_b_id, row.team_b_name || ""]]);
  const perInnings = new Map(); // inningsId -> {bat:Map, bowl:Map}
  const matchPlayers = new Map();
  const ensureMatchPlayer = (id) => {
    if (!matchPlayers.has(id)) {
      const p = squadById.get(id);
      matchPlayers.set(id, { playerId: id, name: p?.name || "Player",
        teamId: p?.team_id || null,
        team: teamNames.get(p?.team_id) || "",
        runs: 0, ballsFaced: 0, fours: 0, sixes: 0,
        wickets: 0, legalBallsBowled: 0, runsConceded: 0 });
    }
    return matchPlayers.get(id);
  };
  for (const b of allBalls) {
    if (!perInnings.has(b.innings_id)) {
      perInnings.set(b.innings_id, { bat: new Map(), bowl: new Map() });
    }
    const group = perInnings.get(b.innings_id);
    const batRuns = (b.extra_type === "None" || b.extra_type === "No Ball")
      ? Number(b.runs_off_bat) : 0;
    const physical = b.physical_runs_off_bat === null
      || b.physical_runs_off_bat === undefined
      ? Number(b.runs_off_bat) : Number(b.physical_runs_off_bat);
    let conceded = 0;
    if (b.extra_type === "None" || b.extra_type === "No Ball") {
      conceded = Number(b.runs_off_bat) + Number(b.extras);
    } else if (b.extra_type === "Wide") conceded = Number(b.extras);
    const bowlerWicket = b.is_wicket
      && !NO_BOWLER_WICKET.includes(b.wicket_type);
    for (const [map, id] of [[group.bat, b.striker_id],
      [group.bowl, b.bowler_id]]) {
      if (!map.has(id)) {
        const p = squadById.get(id);
        map.set(id, { playerId: id, name: p?.name || "Player",
          teamId: p?.team_id || null,
          team: teamNames.get(p?.team_id) || "",
          runs: 0, balls: 0, fours: 0, sixes: 0,
          wickets: 0, runsConceded: 0, legalBalls: 0 });
      }
    }
    const batterEntry = group.bat.get(b.striker_id);
    batterEntry.runs += batRuns;
    if (b.extra_type !== "Wide") batterEntry.balls++;
    if (physical === 4 && batRuns) batterEntry.fours++;
    if (physical === 6 && batRuns) batterEntry.sixes++;
    const bowlerEntry = group.bowl.get(b.bowler_id);
    if (b.is_legal) bowlerEntry.legalBalls++;
    bowlerEntry.runsConceded += conceded;
    if (bowlerWicket) bowlerEntry.wickets++;
    const batterAgg = ensureMatchPlayer(b.striker_id);
    batterAgg.runs += batRuns;
    if (b.extra_type !== "Wide") batterAgg.ballsFaced++;
    if (physical === 4 && batRuns) batterAgg.fours++;
    if (physical === 6 && batRuns) batterAgg.sixes++;
    const bowlerAgg = ensureMatchPlayer(b.bowler_id);
    if (b.is_legal) bowlerAgg.legalBallsBowled++;
    bowlerAgg.runsConceded += conceded;
    if (bowlerWicket) bowlerAgg.wickets++;
  }
  const topBatterOf = (entries) => [...entries]
    .filter((e) => e.balls > 0)
    .sort((x, y) => y.runs - x.runs || x.balls - y.balls
      || x.name.localeCompare(y.name))[0] || null;
  const topBowlerOf = (entries) => [...entries]
    .filter((e) => e.legalBalls > 0 || e.wickets > 0)
    .sort((x, y) => y.wickets - x.wickets
      || x.runsConceded - y.runsConceded
      || x.legalBalls - y.legalBalls
      || x.name.localeCompare(y.name))
    .map((e) => ({ ...e, oversText: formatOvers(e.legalBalls) }))[0]
    || null;
  const matchSummaryObj = matchSummary(row, isManager);
  const matchType = matchSummaryObj.matchType;
  const pointsEffect = matchPointsEffect(row, innings, teamNames);
  const playerOfMatch = officialPlayer(row.player_of_match_id,
    row.player_of_match_name, row.player_of_match_reason);
  const suggestedPlayerOfMatch = playerSuggestion(
    [...matchPlayers.values()], "in this match");
  const summaryInnings = innings.map((i) => {
    const group = perInnings.get(i.id) || { bat: new Map(), bowl: new Map() };
    return {
      number: Number(i.innings_number),
      battingTeamId: i.batting_team_id, battingTeam: i.batting_team_name,
      bowlingTeamId: i.bowling_team_id, bowlingTeam: i.bowling_team_name,
      runs: Number(i.total_runs), wickets: Number(i.team_wickets),
      legalBalls: Number(i.legal_balls),
      oversText: formatOvers(Number(i.legal_balls)),
      allocatedOvers: allocatedOversFor(row, i),
      targetRuns: i.target_runs ? Number(i.target_runs) : null,
      endDescription: i.end_description || "",
      endedEarly: Boolean(i.ended_early),
      topBatter: topBatterOf(group.bat.values()),
      topBowler: topBowlerOf(group.bowl.values()),
    };
  });
  const summaryTopBatter = topBatterOf([...matchPlayers.values()]
    .map((p) => ({ ...p, balls: p.ballsFaced })));
  const summaryTopBowler = topBowlerOf([...matchPlayers.values()]
    .map((p) => ({ ...p, legalBalls: p.legalBallsBowled })));
  const summaryLines = [];
  if (!innings.length) {
    summaryLines.push(
      `${row.team_a_name} vs ${row.team_b_name}, ${matchSummaryObj.overs} overs per side, on ${row.match_date} at ${row.match_time}`
      + (row.venue ? ` at ${row.venue}` : "") + ".");
    if (matchSummaryObj.delayed) {
      summaryLines.push("This match is delayed.");
    }
    if (row.schedule_note) {
      summaryLines.push(`Schedule note: ${row.schedule_note}`);
    }
  }
  for (const inn of summaryInnings) {
    let line = `${inn.battingTeam} ${inn.runs}/${inn.wickets} (${inn.oversText} overs).`;
    if (inn.targetRuns) line += ` Target ${inn.targetRuns}.`;
    if (inn.endDescription) line += ` ${inn.endDescription}`;
    if (inn.topBatter) {
      line += ` Top batter: ${inn.topBatter.name} ${inn.topBatter.runs} off ${inn.topBatter.balls} balls.`;
    }
    if (inn.topBowler) {
      line += ` Top bowler: ${inn.topBowler.name} ${inn.topBowler.wickets}/${inn.topBowler.runsConceded} in ${inn.topBowler.oversText} overs.`;
    }
    summaryLines.push(line);
  }
  if (row.revised_target || row.revised_overs) {
    summaryLines.push("Revised match:"
      + (row.revised_overs ? ` ${row.revised_overs} overs` : "")
      + (row.revised_target ? `, target ${row.revised_target}` : "")
      + (row.revision_note ? `. ${row.revision_note}` : "."));
  }
  if (row.result_text) summaryLines.push(`Result: ${row.result_text}`);
  else if (row.status === "abandoned") summaryLines.push("Match abandoned.");
  else if (row.status === "cancelled") summaryLines.push("Match cancelled.");
  if (pointsEffect.length) {
    summaryLines.push(pointsEffect.map((e) =>
      `${e.team} earned ${e.points} point${e.points === 1 ? "" : "s"}; match NRR ${e.matchNrrText}.`)
      .join(" "));
  }
  if (playerOfMatch) {
    summaryLines.push(`Player of the Match: ${playerOfMatch.name}`
      + (playerOfMatch.reason ? ` (${playerOfMatch.reason})` : "") + ".");
  }
  if (row.substitute_note) {
    summaryLines.push(`Substitute note: ${row.substitute_note}`);
  }
  if (row.end_description) summaryLines.push(row.end_description);
  const summary = {
    text: summaryLines.join("\n"),
    status: row.status,
    resultText: row.result_text || "",
    targetRuns: matchSummaryObj.targetRuns,
    revisedOvers: matchSummaryObj.revisedOvers,
    revisedTarget: matchSummaryObj.revisedTarget,
    revisionNote: row.revision_note || "",
    innings: summaryInnings,
    topBatter: summaryTopBatter,
    topBowler: summaryTopBowler,
    pointsEffect,
    nrrEffect: pointsEffect,
    playerOfMatch,
    suggestedPlayerOfMatch,
    endDescription: row.end_description || "",
    substituteNote: row.substitute_note || "",
  };
  return {
    match: matchSummaryObj,
    summary,
    summaryText: summary.text,
    playerOfMatch,
    suggestedPlayerOfMatch,
    pointsEffect,
    defaultOvers: defaultOversOf(row.event_default_overs),
    rulesDescription: row.event_rules_description || "",
    event: { id: row.event_id, name: row.event_name || "",
      defaultOvers: defaultOversOf(row.event_default_overs),
      matchType, format: normalizeFormat(row.event_format),
      rulesDescription: row.event_rules_description || "",
      playerOfTournament: officialPlayer(row.player_of_tournament_id,
        row.player_of_tournament_name, row.player_of_tournament_reason),
      isManager, managers },
    innings: innings.map((i) => ({
      id: i.id, number: Number(i.innings_number),
      battingTeamId: i.batting_team_id, battingTeam: i.batting_team_name,
      bowlingTeamId: i.bowling_team_id, bowlingTeam: i.bowling_team_name,
      runs: Number(i.total_runs), wickets: Number(i.team_wickets),
      legalBalls: Number(i.legal_balls), oversText: formatOvers(Number(i.legal_balls)),
      allocatedOvers: allocatedOversFor(row, i),
      targetRuns: i.target_runs ? Number(i.target_runs) : null,
      strikerId: i.striker_id, strikerName: i.striker_name || "",
      strikerCategory: matchType === "open" ? "" : (i.striker_category || ""),
      nonStrikerId: i.non_striker_id, nonStrikerName: i.non_striker_name || "",
      nonStrikerCategory: matchType === "open" ? "" : (i.non_striker_category || ""),
      bowlerId: i.current_bowler_id, bowlerName: i.bowler_name || "",
      completed: Boolean(i.is_completed),
      endDescription: i.end_description || "",
      endedEarly: Boolean(i.ended_early),
      endedBy: i.ended_by || null, endedAt: i.ended_at || null,
      freeHitNext: Boolean(i.free_hit_next),
    })),
    balls: balls.map((b) => ({
      id: b.id, seq: Number(b.seq), inningsId: b.innings_id,
      label: b.ball_label, commentary: b.commentary_en,
      customCommentary: b.custom_commentary || "",
      runsOffBat: Number(b.runs_off_bat),
      physicalRunsOffBat: Number(b.physical_runs_off_bat ?? b.runs_off_bat),
      strikerCategory: matchType === "open" ? "" : (b.striker_category || ""),
      extras: Number(b.extras),
      extraType: b.extra_type, isWicket: Boolean(b.is_wicket),
      wicketType: b.wicket_type || "",
      noBallReason: b.no_ball_reason || "",
      freeHit: Boolean(b.free_hit), createdAt: b.created_at,
      recordedBy: b.recorded_by, recordedByName: b.recorded_by_name || "",
    })),
    players: players.map((p) => ({ id: p.id, teamId: p.team_id,
      name: p.name,
      category: matchType === "open" ? "" : (p.category || ""),
      role: p.role || "", battingHand: p.batting_hand || "",
      bowlingStyle: cleanBowlingStyle(p.bowling_style, matchType),
      bowlingAction: p.bowling_action || "" })),
    playingPlayerIds: playing.map((p) => p.player_id),
    battingCard: [...bat.values()].filter((x) => x.balls || x.dismissal),
    bowlingCard: [...bowl.values()].filter((x) => x.legalBalls || x.wickets)
      .map((x) => ({ ...x, oversText: formatOvers(x.legalBalls) })),
    following: Boolean(following),
    managers,
    isScorer: isManager,
    isManager,
    serverTime: nowIso(),
  };
}

export async function cricketMatch(request, env, matchId, url) {
  const { user } = await requireApprovedUser(request, env);
  await gate(env, user.id);
  const afterSeq = Math.max(0,
    Number.parseInt(url?.searchParams?.get("after_seq") || "0", 10) || 0);
  const knownVersion = Number.parseInt(
    url?.searchParams?.get("known_version") || "0", 10) || 0;
  if (url?.searchParams?.get("manual") === "1") {
    // Manual refresh guard: at most once per 30 seconds per
    // member per match; the app shows its cached score meanwhile.
    await rateLimit(env,
      `cricket-manual-refresh:${user.id}:${matchId}`, 1, 30);
  }
  if (knownVersion > 0) {
    const row = await first(env,
      "SELECT version FROM cricket_matches WHERE id = ?", matchId);
    if (!row) throw new ApiError(404, "match_not_found", "Match not found.");
    if (Number(row.version) === knownVersion) {
      return ok({ unchanged: true, version: knownVersion });
    }
  }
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

// ---------- Member: manager lookup + request an event ----------
// Exact-email lookup so a requester/manager can confirm who an
// appointed manager email belongs to. Approved members only, and
// only name + email are ever returned (no phone or other data).
export async function cricketManagerLookup(request, env) {
  const { user } = await requireApprovedUser(request, env);
  await gate(env, user.id);
  await rateLimit(env, `cricket-manager-lookup:${user.id}`, 30, 3600);
  await rateLimit(env,
    `cricket-manager-lookup-ip:${clientIp(request)}`, 120, 3600);
  const body = await readBody(request);
  const email = normalizeEmail(pick(body, "email", "managerEmail"));
  if (!email || !email.includes("@")) {
    bad("email_invalid", "Enter the manager's BCW account email.");
  }
  const found = await first(env,
    "SELECT name, email FROM users WHERE lower(email) = ? AND status = 'approved'",
    email);
  if (!found) {
    throw new ApiError(404, "manager_not_found",
      "No approved BCW member was found with that email.");
  }
  return ok({ name: found.name, email: found.email });
}

export async function cricketRequestCreate(request, env, ctx) {
  const { user } = await requireApprovedUser(request, env);
  await gate(env, user.id);
  await assertExtraControlOpen(env, "cricketMatchRequestsOpen");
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
    scorer.id, JSON.stringify({ level: data.level, competitionType: data.competitionType, hostName: data.hostName, hostCountry: data.hostCountry, plannedMatches: data.plannedMatches, structure: data.structure, matchType: data.matchType, format: data.format, defaultOvers: data.defaultOvers, rulesDescription: data.rulesDescription, teams: data.teams, matches: data.matches, managers: managers.map((m) => ({ id: m.id, name: m.name, email: m.email })) }),
    now, now);
  await logSecurityEvent(env, "cricket_request_created",
    `Cricket event request ${data.eventName} by ${user.name}`,
    clientIp(request), user.id);
  try {
    const rows = await adminTokenRows(env, "cricketApprove", "adminAlerts");
    await schedulePush(ctx, sendPushToTokens(env, rows, {
      kind: "admin_alert", group: "admin-alerts",
      target: "cricket-requests", chat: "", name: "Live Cricket Matches",
      message: `New event request: ${data.eventName}`,
      title: "Live Cricket Matches",
      createdAt: now, app: "admin",
    }));
  } catch { /* best effort */ }
  return ok({ request: { id, eventName: data.eventName, status: "pending",
      level: data.level, competitionType: data.competitionType,
      hostName: data.hostName, hostCountry: data.hostCountry,
      plannedMatches: data.plannedMatches, structure: data.structure,
      matchType: data.matchType, format: data.format,
      defaultOvers: data.defaultOvers,
      rulesDescription: data.rulesDescription,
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
    level: normalizeEventLevel(payload.level),
    competitionType: normalizeCompetitionType(payload.competitionType),
    hostName: payload.hostName || "",
    hostCountry: payload.hostCountry || "",
    plannedMatches: Number(payload.plannedMatches || 0),
    structure: payload.structure || "",
    matchType: normalizeMatchType(payload.matchType),
    format: normalizeFormat(payload.format),
    defaultOvers: defaultOversOf(payload.defaultOvers),
    rulesDescription: payload.rulesDescription || "",
    teams: payload.teams || [], matches: payload.matches || [], managers: payload.managers || [],
    verifiedBy: r.verified_by || null, verifiedAt: r.verified_at || null,
    verificationNote: r.verification_note || "",
    rejectionReason: r.rejection_reason || "",
    eventId: r.event_id || null, createdAt: r.created_at,
  };
}
export async function adminCricketRequests(request, env) {
  const admin = await requirePermission(request, env, "cricketApprove");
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
  const admin = await requirePermission(request, env, "cricketApprove");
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
  // Owner always; a team admin only with the cricketApprove
  // right the owner granted (default off).
  const owner = await requirePermission(request, env, "cricketApprove");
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
    // Older pending requests have no defaultOvers; 20 applies, and a
    // match without overs falls back to the event default.
    const defaultOvers = defaultOversOf(payload.defaultOvers);
    const matchType = normalizeMatchType(payload.matchType);
    const format = normalizeFormat(payload.format);
    const level = normalizeEventLevel(payload.level);
    const competitionType = normalizeCompetitionType(
      payload.competitionType);
    const managerRows = Array.isArray(payload.managers) && payload.managers.length
      ? payload.managers : [{ id: row.scorer_user_id }];
    for (const manager of managerRows) {
      const approved = await first(env,
        "SELECT id FROM users WHERE id = ? AND status = 'approved'", manager.id);
      if (!approved) bad("manager_not_approved", "An appointed manager is no longer an approved member.");
    }
    eventId = crypto.randomUUID();
    const now = nowIso();
    await run(env,
      `INSERT INTO cricket_events (id, request_id, name, description,
         organizer_id, default_overs, match_type, format, level,
         host_name, host_country, competition_type, planned_matches,
         rules_description, status, created_at, updated_at)
       VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'active', ?, ?)`,
      eventId, row.id, row.event_name, row.description || "",
      row.requester_id, defaultOvers, matchType, format, level,
      cleanString(payload.hostName, 160),
      cleanString(payload.hostCountry, 120), competitionType,
      Number(payload.plannedMatches || 0),
      cleanString(payload.rulesDescription, 5000), now, now);
    for (const manager of managerRows) {
      await run(env,
        "INSERT OR IGNORE INTO cricket_event_managers (event_id, user_id, role, created_at) VALUES (?, ?, 'manager_scorer', ?)",
        eventId, manager.id, now);
    }
    const teamIds = new Map();
    for (const team of payload.teams || []) {
      const teamId = crypto.randomUUID();
      teamIds.set(team.name.toLowerCase(), teamId);
      await run(env,
        "INSERT INTO cricket_teams (id, event_id, name, country, points, created_at) VALUES (?, ?, ?, ?, 0, ?)",
        teamId, eventId, team.name,
        cleanString(team.country, 120), now);
      for (const player of team.players || []) {
        const profile = playerProfile(player, matchType, false);
        await run(env,
          `INSERT INTO cricket_players
             (id, team_id, name, category, role, batting_hand,
              bowling_style, bowling_action, created_at)
           VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)`,
          crypto.randomUUID(), teamId, player.name,
          player.category || "", profile.role, profile.battingHand,
          profile.bowlingStyle, profile.bowlingAction, now);
      }
    }
    let matchNumber = 0;
    for (const match of payload.matches || []) {
      matchNumber++;
      await run(env,
        `INSERT INTO cricket_matches
           (id, event_id, team_a_id, team_b_id, match_date, match_time,
            venue, overs, format, match_number, schedule_note,
            scorer_user_id, status, stage, created_at, updated_at)
         VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'scheduled', ?, ?, ?)`,
        crypto.randomUUID(), eventId,
        teamIds.get(match.teamA.toLowerCase()),
        teamIds.get(match.teamB.toLowerCase()),
        match.date, match.time, match.venue || "",
        optionalOvers(match.overs, defaultOvers),
        normalizeFormat(match.format, format), matchNumber,
        cleanString(match.scheduleNote, 1000),
        row.scorer_user_id, normalizeStage(match.stage), now, now);
    }
  }
  await run(env,
    `UPDATE cricket_requests SET status = ?, rejection_reason = ?,
       reviewed_by = ?, reviewed_at = ?, event_id = ?, updated_at = ?
     WHERE id = ? AND status = 'pending'`,
    decision, decision === "approved" ? null : reason, owner.id,
    nowIso(), eventId, nowIso(), requestId);
  await logSecurityEvent(env, `cricket_request_${decision}`,
    `Cricket request ${row.event_name} ${decision} by ${owner.email}`
      + (owner.role === "owner" ? " (Owner)" : " (cricket approval right)"),
    clientIp(request));
  await alertOwnerOfAdminAction(env, owner,
    `${decision} cricket request ${row.event_name}`);
  try {
    const rows = await userTokenRows(env, row.requester_id, "approvals");
    await schedulePush(ctx, sendPushToTokens(env, rows, {
      kind: "approval", group: "account", target: "cricket",
      name: "Live Cricket Matches",
      message: decision === "approved"
        ? `${row.event_name} is approved.`
        : `${row.event_name}: ${reason}`,
      title: "Live Cricket Matches",
      createdAt: nowIso(), app: "public",
    }));
  } catch { /* best effort */ }
  return ok({ status: decision, eventId,
    message: decision === "approved" ? "Event approved and created."
      : "Decision saved." });
}

// ---------- Scorer / event managers ----------
// Manager-row membership is the only authority: scorer_user_id is a
// historical record of who was appointed first, so removing a
// manager really removes their access.
async function scorerMatch(env, matchId, userId) {
  const match = await first(env, "SELECT * FROM cricket_matches WHERE id = ?", matchId);
  if (!match) throw new ApiError(404, "match_not_found", "Match not found.");
  const manager = await first(env,
    "SELECT 1 AS yes FROM cricket_event_managers WHERE event_id = ? AND user_id = ?",
    match.event_id, userId);
  if (!manager) throw new ApiError(403, "not_scorer", "Only an appointed event manager or scorer can manage or score this match.");
  return match;
}
async function managerEvent(env, eventId, userId) {
  const event = await first(env,
    "SELECT * FROM cricket_events WHERE id = ?", eventId);
  if (!event) throw new ApiError(404, "event_not_found", "Event not found.");
  const manager = await first(env,
    "SELECT 1 AS yes FROM cricket_event_managers WHERE event_id = ? AND user_id = ?",
    eventId, userId);
  if (!manager) throw new ApiError(403, "not_manager",
    "Only an appointed event manager can do this.");
  return event;
}
async function playingXiIds(env, matchId) {
  const rows = await all(env,
    "SELECT player_id FROM cricket_match_players WHERE match_id = ?", matchId);
  return new Set(rows.map((r) => r.player_id));
}

export async function cricketEventMatchAdd(request, env, eventId) {
  const { user } = await requireApprovedUser(request, env);
  await gate(env, user.id);
  await assertExtraControlOpen(env, "cricketScoringOpen");
  await rateLimit(env, `cricket-add-match:${user.id}`, 60, 3600);
  const event = await managerEvent(env, eventId, user.id);
  if (event.status !== "active") {
    bad("event_not_active", "Matches can only be added to an active event.");
  }
  const body = await readBody(request);
  const teamAId = cleanString(pick(body, "teamAId", "team_a_id"), 80);
  const teamBId = cleanString(pick(body, "teamBId", "team_b_id"), 80);
  const date = cleanString(pick(body, "date", "matchDate", "match_date"), 10);
  const time = cleanString(pick(body, "time", "matchTime", "match_time"), 5);
  const venue = cleanString(body.venue, 160);
  const matchType = normalizeMatchType(event.match_type);
  const format = normalizeFormat(pick(body, "format", "matchFormat"),
    normalizeFormat(event.format));
  const overs = formatOversFor(format, matchType,
    body.overs === undefined || body.overs === ""
      ? event.default_overs : body.overs);
  const scheduleNote = cleanString(
    pick(body, "scheduleNote", "schedule_note", "rescheduleReason"), 1000);
  const stage = normalizeStage(body.stage);
  if (!validDate(date)) bad("match_date_invalid", "Write the match date like 2026-12-25, year, month, day.");
  if (!validTime(time)) bad("match_time_invalid", "Write the match time like 10:00, 24-hour clock.");
  if (!teamAId || !teamBId || teamAId === teamBId) {
    bad("match_teams_invalid", "Choose two different teams.");
  }
  const teams = await all(env,
    "SELECT id, name FROM cricket_teams WHERE event_id = ? AND id IN (?, ?)",
    eventId, teamAId, teamBId);
  if (teams.length !== 2) {
    bad("match_teams_invalid", "Both teams must belong to this event.");
  }
  const count = await first(env,
    "SELECT COUNT(*) AS n FROM cricket_matches WHERE event_id = ?", eventId);
  if (Number(count?.n || 0) >= 100) {
    bad("too_many_matches", "This event already has 100 matches.");
  }
  const matchId = crypto.randomUUID();
  const matchNumber = Number(count?.n || 0) + 1;
  const now = nowIso();
  await run(env,
    `INSERT INTO cricket_matches
       (id, event_id, team_a_id, team_b_id, match_date, match_time,
        venue, overs, format, match_number, schedule_note,
        scorer_user_id, status, stage, created_at, updated_at)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'scheduled', ?, ?, ?)`,
    matchId, eventId, teamAId, teamBId, date, time, venue, overs,
    format, matchNumber, scheduleNote, user.id, stage, now, now);
  const teamName = (id) => teams.find((t) => t.id === id)?.name || "";
  await audit(env, matchId, user.id, "match_added",
    `${teamName(teamAId)} vs ${teamName(teamBId)} ${date} ${time} ${formatLabel(format, overs)}`);
  const row = await first(env, `${MATCH_SELECT} WHERE m.id = ?`, matchId);
  return ok({ matchId, eventId, match: matchSummary(row, true),
    isManager: true, managers: await managersList(env, eventId),
    message: "Match added." }, 201);
}

export async function cricketEventManagers(request, env, eventId) {
  const { user } = await requireApprovedUser(request, env);
  await gate(env, user.id);
  await assertExtraControlOpen(env, "cricketScoringOpen");
  await rateLimit(env, `cricket-managers:${user.id}`, 60, 3600);
  const event = await managerEvent(env, eventId, user.id);
  if (event.status === "cancelled") {
    bad("event_cancelled", "This event is cancelled.");
  }
  const body = await readBody(request);
  const action = cleanString(body.action, 20).toLowerCase();
  if (!["add", "remove"].includes(action)) {
    bad("action_invalid", "Choose add or remove.");
  }
  const email = normalizeEmail(pick(body, "email", "managerEmail"));
  const targetUserId = cleanString(pick(body, "userId", "user_id"), 80);
  if (!email && !targetUserId) {
    bad("manager_required", "Enter the manager's email or user id.");
  }
  // Adding requires an approved member. Removing must also work for
  // a manager whose account is no longer approved, so removal looks
  // the user up without the status filter.
  const target = targetUserId
    ? await first(env, "SELECT id, name, email, status FROM users WHERE id = ?",
      targetUserId)
    : await first(env,
      "SELECT id, name, email, status FROM users WHERE lower(email) = ?", email);
  if (!target || (action === "add" && target.status !== "approved")) {
    throw new ApiError(404, "manager_not_found",
      "No approved BCW member was found for that manager.");
  }
  const current = await managersList(env, eventId);
  const already = current.some((m) => m.id === target.id);
  if (action === "add") {
    if (!already && current.length >= 10) {
      bad("too_many_managers", "An event can have at most 10 managers.");
    }
    if (!already) {
      await run(env,
        "INSERT OR IGNORE INTO cricket_event_managers (event_id, user_id, role, created_at) VALUES (?, ?, 'manager_scorer', ?)",
        eventId, target.id, nowIso());
    }
  } else {
    if (!already) bad("not_a_manager", "That member is not a manager of this event.");
    // Never leave an event managerless; this also stops the last
    // manager removing themselves. Self-removal is allowed when
    // another manager remains.
    if (current.length <= 1) {
      bad("last_manager", "The last manager cannot be removed. Add another manager first.");
    }
    await run(env,
      "DELETE FROM cricket_event_managers WHERE event_id = ? AND user_id = ?",
      eventId, target.id);
  }
  const auditAction = action === "add" ? "manager_added" : "manager_removed";
  await audit(env, null, user.id, auditAction,
    `event ${eventId} ${target.name} (${target.id})`);
  await logSecurityEvent(env, `cricket_${auditAction}`,
    `Cricket event ${event.name}: ${target.name} ${action === "add" ? "added as" : "removed as"} manager by ${user.name}`,
    clientIp(request), user.id);
  const managers = await managersList(env, eventId);
  return ok({ eventId, managers,
    isManager: managers.some((m) => m.id === user.id),
    message: action === "add" ? "Manager added." : "Manager removed." });
}

export async function cricketMatchSchedule(request, env, matchId) {
  const { user } = await requireApprovedUser(request, env);
  await gate(env, user.id);
  await assertExtraControlOpen(env, "cricketScoringOpen");
  await rateLimit(env, `cricket-schedule:${user.id}`, 300, 3600);
  const match = await scorerMatch(env, matchId, user.id);
  if (match.status !== "scheduled") {
    bad("match_not_scheduled",
      "Only a scheduled match can be rescheduled.");
  }
  const body = await readBody(request);
  const has = (key) => Object.prototype.hasOwnProperty.call(body, key);
  const date = has("date") || has("matchDate") || has("match_date")
    ? cleanString(pick(body, "date", "matchDate", "match_date"), 10)
    : match.match_date;
  const time = has("time") || has("matchTime") || has("match_time")
    ? cleanString(pick(body, "time", "matchTime", "match_time"), 5)
    : match.match_time;
  const venue = has("venue") ? cleanString(body.venue, 160) : match.venue;
  const event = await first(env,
    "SELECT default_overs, match_type, format FROM cricket_events WHERE id = ?", match.event_id);
  const format = has("format") || has("matchFormat")
    ? normalizeFormat(pick(body, "format", "matchFormat"))
    : normalizeFormat(match.format, normalizeFormat(event?.format));
  const overs = has("overs") || has("format") || has("matchFormat")
    ? formatOversFor(format, normalizeMatchType(event?.match_type),
        has("overs") ? body.overs : event?.default_overs)
    : Number(match.overs);
  const noteKey = ["scheduleNote", "schedule_note", "rescheduleReason",
    "reason", "note"].find((k) => has(k));
  const scheduleNote = noteKey
    ? cleanString(body[noteKey], 1000) : (match.schedule_note || "");
  const stage = has("stage") ? normalizeStage(body.stage)
    : normalizeStage(match.stage);
  if (!validDate(date)) bad("match_date_invalid", "Write the match date like 2026-12-25, year, month, day.");
  if (!validTime(time)) bad("match_time_invalid", "Write the match time like 10:00, 24-hour clock.");
  await run(env,
    // Setting overs through the schedule replaces any earlier
    // rain revision for this still-scheduled match.
    `UPDATE cricket_matches SET match_date = ?, match_time = ?,
       venue = ?, overs = ?, format = ?, schedule_note = ?, stage = ?,
       revised_overs = CASE WHEN ? THEN NULL ELSE revised_overs END,
       revision_note = CASE WHEN ? THEN '' ELSE revision_note END,
       version = version + 1, updated_at = ? WHERE id = ?`,
    date, time, venue, overs, format, scheduleNote, stage,
    (has("overs") || has("format") || has("matchFormat")) ? 1 : 0,
    (has("overs") || has("format") || has("matchFormat")) ? 1 : 0,
    nowIso(), matchId);
  await audit(env, matchId, user.id, "match_schedule_updated",
    `${match.match_date} ${match.match_time} -> ${date} ${time}, ${overs} overs`
    + (scheduleNote ? `: ${scheduleNote}` : ""));
  const detail = await matchDetail(env, matchId, user.id);
  return ok({ ...detail, message: "Match schedule updated." });
}

export async function cricketBallCommentary(request, env, matchId, ballId) {
  const { user } = await requireApprovedUser(request, env);
  await gate(env, user.id);
  await assertExtraControlOpen(env, "cricketScoringOpen");
  await rateLimit(env, `cricket-commentary:${user.id}`, 300, 3600);
  await scorerMatch(env, matchId, user.id);
  const body = await readBody(request);
  if (!Object.prototype.hasOwnProperty.call(body, "customCommentary")
      && !Object.prototype.hasOwnProperty.call(body, "custom_commentary")) {
    bad("commentary_required", "Enter the custom commentary.");
  }
  const custom = cleanString(
    pick(body, "customCommentary", "custom_commentary") ?? "", 500);
  const ball = await first(env,
    "SELECT id, ball_label FROM cricket_balls WHERE id = ? AND match_id = ? AND is_undone = 0",
    ballId, matchId);
  if (!ball) {
    throw new ApiError(404, "ball_not_found",
      "That ball was not found, or it was undone.");
  }
  await run(env,
    "UPDATE cricket_balls SET custom_commentary = ? WHERE id = ? AND match_id = ? AND is_undone = 0",
    custom, ballId, matchId);
  await run(env,
    "UPDATE cricket_matches SET version = version + 1, updated_at = ? WHERE id = ?",
    nowIso(), matchId);
  await audit(env, matchId, user.id, "ball_commentary_updated",
    `${ball.ball_label} ${custom}`);
  const detail = await matchDetail(env, matchId, user.id);
  return ok({ ...detail, ballId, message: "Commentary updated." });
}
async function playerInTeam(env, playerId, teamId) {
  return first(env,
    "SELECT * FROM cricket_players WHERE id = ? AND team_id = ?",
    playerId, teamId);
}
export async function cricketMatchSetup(request, env, matchId, ctx) {
  const { user } = await requireApprovedUser(request, env);
  await gate(env, user.id);
  await assertExtraControlOpen(env, "cricketScoringOpen");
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
  // Playing XI: when both squads have at least 11 players, exactly
  // 11 from each team must be selected. In a small match (either
  // squad under 11) every squad player plays; omitting the list
  // selects them all.
  const squad = await all(env,
    `SELECT id, team_id FROM cricket_players
      WHERE team_id IN (?, ?)`, match.team_a_id, match.team_b_id);
  const squadById = new Map(squad.map((p) => [p.id, p]));
  const squadCount = (teamId) =>
    squad.filter((p) => p.team_id === teamId).length;
  const bothFullSquads = squadCount(match.team_a_id) >= 11
    && squadCount(match.team_b_id) >= 11;
  let xiIds = playingIds;
  if (!xiIds.length && !bothFullSquads) xiIds = squad.map((p) => p.id);
  for (const pid of xiIds) {
    if (!squadById.has(pid)) {
      bad("playing_xi_invalid", "A playing player is not in either team.");
    }
  }
  const xiCount = (teamId) =>
    xiIds.filter((pid) => squadById.get(pid).team_id === teamId).length;
  if (bothFullSquads) {
    if (xiCount(match.team_a_id) !== 11
        || xiCount(match.team_b_id) !== 11) {
      bad("playing_xi_invalid",
        "Select exactly 11 playing players from each team.");
    }
  } else if (xiIds.length !== squad.length) {
    bad("playing_xi_invalid",
      "In a small match every squad player must be in the playing team.");
  }
  const xi = new Set(xiIds);
  if (!xi.has(strikerId) || !xi.has(nonStrikerId) || !xi.has(bowlerId)) {
    bad("playing_xi_invalid",
      "The striker, non-striker and bowler must be in the playing XI.");
  }
  await run(env,
    "DELETE FROM cricket_match_players WHERE match_id = ?", matchId);
  for (const pid of xiIds) {
    await run(env,
      "INSERT OR IGNORE INTO cricket_match_players (match_id, team_id, player_id) VALUES (?, ?, ?)",
      matchId, squadById.get(pid).team_id, pid);
  }
  const now = nowIso();
  const inningsId = crypto.randomUUID();
  await run(env,
    `INSERT INTO cricket_innings
       (id, match_id, innings_number, batting_team_id, bowling_team_id,
        allocated_overs, striker_id, non_striker_id, current_bowler_id,
        created_at, updated_at)
     VALUES (?, ?, 1, ?, ?, ?, ?, ?, ?, ?, ?)`,
    inningsId, matchId, battingFirst, bowlingFirst,
    Number(match.revised_overs || match.overs), strikerId,
    nonStrikerId, bowlerId, now, now);
  await run(env,
    `UPDATE cricket_matches SET toss_winner_team_id = ?,
       batting_first_team_id = ?, status = 'live',
       version = version + 1, updated_at = ? WHERE id = ?`,
    tossWinner, battingFirst, now, matchId);
  await audit(env, matchId, user.id, "match_started");
  const detail = await matchDetail(env, matchId, user.id);
  await notifyFollowers(env, detail.match, "Live Cricket Matches",
    `${detail.match.teamA} vs ${detail.match.teamB} is live.`, ctx);
  return ok({ ...detail, message: "Match started." }, 201);
}

export async function cricketSecondInnings(request, env, matchId, ctx) {
  const { user } = await requireApprovedUser(request, env);
  await gate(env, user.id);
  await assertExtraControlOpen(env, "cricketScoringOpen");
  const match = await scorerMatch(env, matchId, user.id);
  if (match.status !== "innings_break") bad("not_innings_break", "The first innings is not complete yet.");
  const firstInn = await first(env,
    "SELECT * FROM cricket_innings WHERE match_id = ? AND innings_number = 1", matchId);
  const body = await readBody(request);
  const strikerId = cleanString(body.strikerId, 80);
  const nonStrikerId = cleanString(body.nonStrikerId, 80);
  const bowlerId = cleanString(body.bowlerId, 80);
  const has = (k) => Object.prototype.hasOwnProperty.call(body, k);
  const revisedOvers = has("revisedOvers") || has("adjustedOvers")
      || has("overs")
    ? intIn(pick(body, "revisedOvers", "adjustedOvers", "overs"),
        1, 50, "overs_invalid", "Revised overs must be between 1 and 50.")
    : (match.revised_overs ? Number(match.revised_overs) : null);
  const revisedTarget = has("revisedTarget") || has("adjustedTarget")
      || has("targetRuns") || has("target")
    ? intIn(pick(body, "revisedTarget", "adjustedTarget", "targetRuns",
        "target"), 1, 1000, "target_invalid",
        "Revised target must be between 1 and 1000.")
    : (match.revised_target ? Number(match.revised_target) : null);
  const revisionNote = cleanString(pick(body, "revisionNote",
    "adjustmentNote", "reason", "note"), 1000)
    || match.revision_note || "";
  const inningsDescription = cleanString(pick(body,
    "inningsDescription", "description", "analysis"), 2000);
  if (strikerId === nonStrikerId
      || !await playerInTeam(env, strikerId, firstInn.bowling_team_id)
      || !await playerInTeam(env, nonStrikerId, firstInn.bowling_team_id)
      || !await playerInTeam(env, bowlerId, firstInn.batting_team_id)) {
    bad("players_invalid", "Choose two different batters and a bowler from the correct teams.");
  }
  const xi = await playingXiIds(env, matchId);
  if (xi.size && (!xi.has(strikerId) || !xi.has(nonStrikerId)
      || !xi.has(bowlerId))) {
    bad("playing_xi_invalid",
      "The striker, non-striker and bowler must be in the playing XI.");
  }
  const now = nowIso();
  // A manager-entered revised target (rain) overrides first
  // innings total + 1; revised overs set the chase allocation.
  const targetRuns = revisedTarget || Number(firstInn.total_runs) + 1;
  if (inningsDescription) {
    await run(env,
      "UPDATE cricket_innings SET end_description = ?, updated_at = ? WHERE id = ?",
      inningsDescription, now, firstInn.id);
  }
  await run(env,
    `UPDATE cricket_matches SET revised_overs = ?, revised_target = ?,
       revision_note = ? WHERE id = ?`,
    revisedOvers, revisedTarget, revisionNote, matchId);
  await run(env,
    `INSERT INTO cricket_innings
       (id, match_id, innings_number, batting_team_id, bowling_team_id,
        target_runs, allocated_overs, striker_id, non_striker_id,
        current_bowler_id, created_at, updated_at)
     VALUES (?, ?, 2, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
    crypto.randomUUID(), matchId, firstInn.bowling_team_id,
    firstInn.batting_team_id, targetRuns,
    Number(revisedOvers || match.overs),
    strikerId, nonStrikerId, bowlerId, now, now);
  await run(env,
    "UPDATE cricket_matches SET status = 'live', version = version + 1, updated_at = ? WHERE id = ?",
    now, matchId);
  await audit(env, matchId, user.id, "second_innings_started",
    `target ${targetRuns}, ${revisedOvers || match.overs} overs`
    + (revisionNote ? `: ${revisionNote}` : "")
    + (inningsDescription ? `; ${inningsDescription}` : ""));
  const detail = await matchDetail(env, matchId, user.id);
  await notifyFollowers(env, detail.match, "Live Cricket Matches",
    `Second innings started. Target ${targetRuns}.`, ctx);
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
  await assertExtraControlOpen(env, "cricketScoringOpen");
  await rateLimit(env, `cricket-ball:${user.id}`, 600, 3600);
  const match = await scorerMatch(env, matchId, user.id);
  const body = await readBody(request, 20_000);
  const clientBallId = cleanString(pick(body, "clientBallId"), 80);
  const inningsId = cleanString(pick(body, "inningsId"), 80);
  const runs = intIn(body.runsOffBat ?? 0, 0, 6, "runs_invalid", "Runs off the bat must be between 0 and 6. Enter the runs actually made; B1 runs are doubled by the server.");
  let extras = intIn(body.extras ?? 0, 0, 10, "extras_invalid", "Extras must be between 0 and 10.");
  const extraType = cleanString(body.extraType || "None", 20);
  const isWicket = Boolean(body.isWicket);
  const wicketType = cleanString(body.wicketType, 30);
  const outPlayerId = cleanString(body.outPlayerId, 80) || null;
  const nextBatterId = cleanString(body.nextBatterId, 80) || null;
  const nextBowlerId = cleanString(body.nextBowlerId, 80) || null;
  const custom = cleanString(body.customCommentary, 500);
  const eventRow = await first(env,
    "SELECT match_type FROM cricket_events WHERE id = ?", match.event_id);
  const matchType = normalizeMatchType(eventRow?.match_type);
  const dismissalTypes = matchType === "blind"
    ? BLIND_DISMISSAL_TYPES : DISMISSAL_TYPES;
  const noBallReasons = matchType === "blind"
    ? BLIND_NO_BALL_REASONS : NO_BALL_REASONS;
  let noBallReason = cleanString(pick(body, "noBallReason",
    "no_ball_reason", "reason"), 200);
  const noBallReasonOther = cleanString(pick(body,
    "noBallReasonOther", "otherReason"), 200);
  if (!clientBallId || !inningsId) bad("ball_fields_required", "Ball details are incomplete.");
  if (!EXTRA_TYPES.includes(extraType)) bad("extra_type_invalid", "Choose a valid extra type.");
  if (isWicket && !dismissalTypes.includes(wicketType)) bad("wicket_type_invalid", "Choose a valid dismissal type for this match.");
  if (extraType === "No Ball") {
    if (!noBallReason) bad("no_ball_reason_required",
      "Choose the no-ball reason.");
    if (!noBallReasons.includes(noBallReason)
        && noBallReason !== "Other") {
      bad("no_ball_reason_invalid", "Choose a valid no-ball reason.");
    }
    if (noBallReason === "Other" || noBallReason === "Other no-ball reason") {
      if (!noBallReasonOther) bad("no_ball_reason_required",
        "Write the other no-ball reason.");
      noBallReason = noBallReasonOther;
    }
  } else noBallReason = "";
  if ((extraType === "Wide" || extraType === "Bye" || extraType === "Leg Bye") && runs !== 0) {
    bad("ball_combination_invalid", "Bat runs cannot be added with this extra type.");
  }
  if (extraType === "None" && extras !== 0) bad("ball_combination_invalid", "Extras need an extra type.");
  if ((extraType === "Bye" || extraType === "Leg Bye") && extras < 1) bad("extras_required", "Enter the bye or leg bye runs.");
  const noBallDismissals = ["Run Out", "Obstructing the Field",
    "Hit the Ball Twice", "Handling the Ball", "Retired Hurt",
    "Retired Out"];
  if (isWicket && extraType === "No Ball"
      && !noBallDismissals.includes(wicketType)) {
    bad("wicket_combination_invalid", "That dismissal cannot happen on a no ball.");
  }
  if (isWicket && extraType === "Wide"
      && !["Run Out", "Stumped", "Hit Wicket",
        "Obstructing the Field", "Retired Hurt", "Retired Out"]
        .includes(wicketType)) {
    bad("wicket_combination_invalid", "That dismissal cannot happen on a wide ball.");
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
  const freeHit = Boolean(inn.free_hit_next);
  if (freeHit && isWicket && extraType !== "No Ball"
      && !["Run Out", "Obstructing the Field", "Hit the Ball Twice",
        "Handling the Ball", "Retired Hurt", "Retired Out"]
        .includes(wicketType)) {
    bad("wicket_combination_invalid",
      "That dismissal cannot happen on a free hit.");
  }
  const freeHitNext = extraType === "No Ball"
    && (matchType === "open"
      || noBallReason.startsWith("Front-foot overstep"))
    || (freeHit && (extraType === "No Ball" || extraType === "Wide"));
  const xi = await playingXiIds(env, matchId);
  const inXi = (playerId) => !xi.size || xi.has(playerId);
  const isLegal = extraType !== "Wide" && extraType !== "No Ball";
  if ((extraType === "Wide" || extraType === "No Ball") && extras === 0) extras = 1;
  const maxBalls = allocatedOversFor(match, inn) * 6;
  if (isLegal && Number(inn.legal_balls) >= maxBalls) bad("innings_complete", "The overs are complete.");
  if (Number(inn.innings_number) === 2 && inn.target_runs
      && Number(inn.total_runs) >= Number(inn.target_runs)) {
    bad("innings_complete", "The target has already been reached.");
  }
  const overCompleted = isLegal && (Number(inn.legal_balls) + 1) % 6 === 0;
  const countsWicket = isWicket && wicketType !== "Retired Hurt";
  const newWickets = Number(inn.team_wickets) + (countsWicket ? 1 : 0);
  const strikerRow = await first(env,
    "SELECT category FROM cricket_players WHERE id = ?", inn.striker_id);
  const strikerCategory = matchType === "blind"
    ? String(strikerRow?.category || "").toUpperCase() : "";
  const awardedRuns = awardedBatRuns(runs, strikerCategory);
  const newRuns = Number(inn.total_runs) + awardedRuns + extras;
  const newLegal = Number(inn.legal_balls) + (isLegal ? 1 : 0);
  const inningsEnds = newLegal >= maxBalls || newWickets >= 10
    || (Number(inn.innings_number) === 2 && inn.target_runs
      && newRuns >= Number(inn.target_runs));
  if (overCompleted && !inningsEnds) {
    if (!nextBowlerId) bad("next_bowler_required", "Choose the bowler for the next over.");
    if (nextBowlerId === inn.current_bowler_id) bad("consecutive_over", "The same bowler cannot bowl two overs in a row.");
    if (!await playerInTeam(env, nextBowlerId, inn.bowling_team_id)) bad("next_bowler_invalid", "Choose the next bowler from the bowling team.");
    if (!inXi(nextBowlerId)) bad("playing_xi_invalid", "The next bowler must be in the playing XI.");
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
      if (!inXi(nextBatterId)) bad("playing_xi_invalid", "The next batter must be in the playing XI.");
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
    strikerCategory, awardedRuns, noBallReason, freeHit, freeHitNext,
  });
  const seqRow = await first(env,
    "SELECT COALESCE(MAX(seq), 0) + 1 AS seq FROM cricket_balls WHERE match_id = ?",
    matchId);
  const ballId = crypto.randomUUID();
  await run(env,
    `INSERT INTO cricket_balls
       (id, seq, client_ball_id, match_id, innings_id, over_number,
        ball_label, bowler_id, striker_id, non_striker_id, runs_off_bat,
        physical_runs_off_bat, striker_category,
        extras, extra_type, is_legal, is_wicket, wicket_type,
        out_player_id, next_batter_id, next_bowler_id, commentary_en,
        custom_commentary, no_ball_reason, free_hit, recorded_by,
        created_at)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
    ballId, Number(seqRow.seq), clientBallId, matchId, inningsId,
    Math.floor(Number(inn.legal_balls) / 6), label, inn.current_bowler_id,
    inn.striker_id, inn.non_striker_id, awardedRuns, runs, strikerCategory, extras, extraType,
    isLegal ? 1 : 0, isWicket ? 1 : 0, isWicket ? wicketType : null,
    outPlayerId, nextBatterId, nextBowlerId, commentary, custom,
    noBallReason, freeHit ? 1 : 0, user.id, nowIso());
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
       is_completed = ?, free_hit_next = ?, updated_at = ? WHERE id = ?`,
    newRuns, newWickets, newLegal, strike.strikerId, strike.nonStrikerId,
    overCompleted && nextBowlerId ? nextBowlerId : inn.current_bowler_id,
    overCompleted ? inn.current_bowler_id : inn.last_completed_bowler_id,
    inningsEnds ? 1 : 0, inningsEnds ? 0 : (freeHitNext ? 1 : 0),
    nowIso(), inningsId);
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
  await notifyFollowers(env, detail.match, "Live Cricket Matches",
    announcement, ctx);
  return ok({ ...detail, ballId, commentary,
    message: resultText || "Ball saved." }, 201);
}

export async function cricketUndoBall(request, env, matchId, ctx) {
  const { user } = await requireApprovedUser(request, env);
  await gate(env, user.id);
  await assertExtraControlOpen(env, "cricketScoringOpen");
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
       current_bowler_id = ?, is_completed = 0, free_hit_next = 0,
       updated_at = ?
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
  await notifyFollowers(env, detail.match, "Live Cricket Matches",
    "Score corrected. Please check the latest score.", ctx);
  return ok({ ...detail, message: "Last ball undone. Score corrected." });
}

// Rain-shortened / revised match adjustment. Scheduled, live or
// innings-break matches only; a note is required with any overs or
// target change. A revised target is only meaningful once the
// first innings is complete (break or live chase) and overrides
// the chase target. If the adjustment itself ends the innings or
// match (overs already bowled, target already reached), that
// transition happens immediately and points are awarded once.
async function adjustMatch(env, match, user, body, ctx) {
  if (!["scheduled", "live", "innings_break"].includes(match.status)) {
    bad("match_not_adjustable",
      "Only a scheduled, live or innings-break match can be adjusted.");
  }
  const has = (key) => Object.prototype.hasOwnProperty.call(body, key);
  const oversKey = ["adjustedOvers", "revisedOvers", "overs",
    "adjusted_overs", "revised_overs"].find((k) => has(k));
  const targetKey = ["revisedTarget", "adjustedTarget", "targetRuns",
    "target", "revised_target"].find((k) => has(k));
  const noteKey = ["revisionNote", "adjustmentNote", "note", "reason",
    "revision_note"].find((k) => has(k));
  const note = noteKey ? cleanString(body[noteKey], 1000) : null;
  if (!oversKey && !targetKey && note === null) {
    bad("adjustment_required",
      "Enter adjusted overs, a revised target, or a revision note.");
  }
  if ((oversKey || targetKey) && !note) {
    bad("revision_note_required",
      "Write the reason for the adjustment, for example rain.");
  }
  const revisedOvers = oversKey
    ? intIn(body[oversKey], 1, 50, "overs_invalid",
      "Adjusted overs must be between 1 and 50.")
    : (match.revised_overs ? Number(match.revised_overs) : null);
  const revisedTarget = targetKey
    ? intIn(body[targetKey], 1, 1000, "target_invalid",
      "Revised target must be between 1 and 1000.")
    : (match.revised_target ? Number(match.revised_target) : null);
  const inningsList = await all(env,
    `SELECT * FROM cricket_innings WHERE match_id = ?
      ORDER BY innings_number ASC`, match.id);
  const inn1 = inningsList.find((i) => Number(i.innings_number) === 1);
  const inn2 = inningsList.find((i) => Number(i.innings_number) === 2);
  const current = inn2 || inn1 || null;
  if (targetKey && !(match.status === "innings_break"
      || (match.status === "live" && inn2))) {
    bad("target_not_adjustable",
      "A revised target can only be set at the innings break or during the chase.");
  }
  if (oversKey && match.status === "live" && current
      && revisedOvers * 6 < Number(current.legal_balls)) {
    bad("adjusted_overs_too_small",
      "Adjusted overs cannot be less than the overs already bowled.");
  }
  // Preserve the first innings allocation before a chase revision
  // overwrites the match-level revised overs (legacy innings may
  // have no snapshot yet).
  if (inn1 && (inn2 || match.status === "innings_break")
      && !inn1.allocated_overs) {
    await run(env,
      "UPDATE cricket_innings SET allocated_overs = ? WHERE id = ?",
      Number(match.revised_overs || match.overs), inn1.id);
    inn1.allocated_overs = Number(match.revised_overs || match.overs);
  }
  await run(env,
    `UPDATE cricket_matches SET revised_overs = ?, revised_target = ?,
       revision_note = ?, version = version + 1, updated_at = ?
     WHERE id = ?`,
    revisedOvers, revisedTarget,
    note === null ? (match.revision_note || "") : note,
    nowIso(), match.id);
  let message = "Match adjusted.";
  let resultText = "";
  if (match.status === "live" && current && oversKey) {
    await run(env,
      "UPDATE cricket_innings SET allocated_overs = ?, updated_at = ? WHERE id = ?",
      revisedOvers, nowIso(), current.id);
    current.allocated_overs = revisedOvers;
  }
  if (match.status === "live" && inn2 && targetKey) {
    await run(env,
      "UPDATE cricket_innings SET target_runs = ?, updated_at = ? WHERE id = ?",
      revisedTarget, nowIso(), inn2.id);
    inn2.target_runs = revisedTarget;
  }
  if (match.status === "live" && inn1 && !inn2 && oversKey
      && Number(inn1.legal_balls) >= revisedOvers * 6) {
    await run(env,
      "UPDATE cricket_innings SET is_completed = 1, updated_at = ? WHERE id = ?",
      nowIso(), inn1.id);
    await run(env,
      "UPDATE cricket_matches SET status = 'innings_break', version = version + 1, updated_at = ? WHERE id = ?",
      nowIso(), match.id);
    message = "Match adjusted. First innings complete.";
  } else if (match.status === "live" && inn2) {
    const target = Number(inn2.target_runs || revisedTarget || 0);
    const oversDone = oversKey
      && Number(inn2.legal_balls) >= revisedOvers * 6;
    if ((target && Number(inn2.total_runs) >= target) || oversDone) {
      await run(env,
        "UPDATE cricket_innings SET is_completed = 1, updated_at = ? WHERE id = ?",
        nowIso(), inn2.id);
      const freshMatch = await first(env,
        "SELECT * FROM cricket_matches WHERE id = ?", match.id);
      resultText = await finalize(env, freshMatch, inn2,
        Number(inn2.total_runs), Number(inn2.team_wickets));
      message = resultText;
    }
  }
  await audit(env, match.id, user.id, "match_adjusted",
    `overs ${match.revised_overs || match.overs} -> ${revisedOvers || match.overs}`
    + (revisedTarget ? `, target ${revisedTarget}` : "")
    + (note ? `: ${note}` : ""));
  const detail = await matchDetail(env, match.id, user.id);
  if (resultText || message.includes("First innings complete")) {
    await notifyFollowers(env, detail.match,
      "Live Cricket Matches", message, ctx);
  }
  return { detail, message };
}
export async function cricketMatchAdjust(request, env, matchId, ctx) {
  const { user } = await requireApprovedUser(request, env);
  await gate(env, user.id);
  await assertExtraControlOpen(env, "cricketScoringOpen");
  await rateLimit(env, `cricket-adjust:${user.id}`, 300, 3600);
  const match = await scorerMatch(env, matchId, user.id);
  const body = await readBody(request);
  const { detail, message } = await adjustMatch(env, match, user, body, ctx);
  return ok({ ...detail, message });
}

async function selectPlayerOfMatch(env, match, user, body) {
  const has = (key) => Object.prototype.hasOwnProperty.call(body, key);
  const playerKey = ["playerId", "player_id",
    "playerOfMatchId"].find((k) => has(k));
  if (!playerKey) bad("player_required", "Choose the Player of the Match.");
  const playerId = cleanString(body[playerKey], 80) || null;
  const reason = cleanString(
    pick(body, "reason", "playerOfMatchReason", "note"), 1000);
  let player = null;
  if (playerId) {
    if (["scheduled", "cancelled"].includes(match.status)) {
      bad("match_not_played",
        "Player of the Match can be chosen once the match has started.");
    }
    const xi = await playingXiIds(env, match.id);
    if (!xi.size) {
      bad("playing_xi_required",
        "The playing XI has not been selected for this match.");
    }
    if (!xi.has(playerId)) {
      bad("player_not_in_xi",
        "Player of the Match must be from the playing XI.");
    }
    player = await first(env,
      "SELECT id, name FROM cricket_players WHERE id = ?", playerId);
    if (!player) bad("player_not_found", "Player not found.");
  }
  await run(env,
    `UPDATE cricket_matches SET player_of_match_id = ?,
       player_of_match_reason = ?, version = version + 1,
       updated_at = ? WHERE id = ?`,
    playerId, playerId ? reason : "", nowIso(), match.id);
  await audit(env, match.id, user.id, "player_of_match_selected",
    player ? `${player.name}${reason ? `: ${reason}` : ""}` : "cleared");
  const detail = await matchDetail(env, match.id, user.id);
  return { detail,
    message: player ? "Player of the Match saved."
      : "Player of the Match cleared." };
}
export async function cricketPlayerOfMatch(request, env, matchId) {
  const { user } = await requireApprovedUser(request, env);
  await gate(env, user.id);
  await assertExtraControlOpen(env, "cricketScoringOpen");
  await rateLimit(env, `cricket-potm:${user.id}`, 300, 3600);
  const match = await scorerMatch(env, matchId, user.id);
  const body = await readBody(request);
  const { detail, message } =
    await selectPlayerOfMatch(env, match, user, body);
  return ok({ ...detail, message });
}

export async function cricketPlayerOfTournament(request, env, eventId) {
  const { user } = await requireApprovedUser(request, env);
  await gate(env, user.id);
  await assertExtraControlOpen(env, "cricketScoringOpen");
  await rateLimit(env, `cricket-pott:${user.id}`, 300, 3600);
  const event = await managerEvent(env, eventId, user.id);
  if (event.status === "cancelled") {
    bad("event_cancelled", "This event is cancelled.");
  }
  const body = await readBody(request);
  const has = (key) => Object.prototype.hasOwnProperty.call(body, key);
  const playerKey = ["playerId", "player_id",
    "playerOfTournamentId"].find((k) => has(k));
  if (!playerKey) {
    bad("player_required", "Choose the Player of the Tournament.");
  }
  const playerId = cleanString(body[playerKey], 80) || null;
  const reason = cleanString(
    pick(body, "reason", "playerOfTournamentReason", "note"), 1000);
  const category = cleanString(body.category, 10).toUpperCase();
  if (normalizeMatchType(event.match_type) === "open" && category) {
    bad("category_award_not_available",
      "Open matches have one Player of the Tournament, without category awards.");
  }
  if (category && !["B1", "B2", "B3"].includes(category)) {
    bad("category_invalid", "Choose B1, B2 or B3.");
  }
  let player = null;
  if (playerId) {
    player = await first(env,
      `SELECT p.id, p.name, p.category FROM cricket_players p
         JOIN cricket_teams t ON t.id = p.team_id
        WHERE p.id = ? AND t.event_id = ?`, playerId, eventId);
    if (!player) {
      bad("player_not_in_event",
        "Player of the Tournament must be from this event's squads.");
    }
    if (category && player.category !== category) {
      bad("player_category_mismatch",
        `The ${category} Player of the Tournament must be a `
        + `${category} player.`);
    }
  }
  if (category) {
    const col = `pot_${category.toLowerCase()}`;
    await run(env,
      `UPDATE cricket_events SET ${col}_id = ?,
         ${col}_reason = ?, updated_at = ? WHERE id = ?`,
      playerId, playerId ? reason : "", nowIso(), eventId);
  } else {
    await run(env,
      `UPDATE cricket_events SET player_of_tournament_id = ?,
         player_of_tournament_reason = ?, updated_at = ? WHERE id = ?`,
      playerId, playerId ? reason : "", nowIso(), eventId);
  }
  await audit(env, null, user.id, "player_of_tournament_selected",
    `event ${eventId} ${player ? player.name : "cleared"}`
    + (reason ? `: ${reason}` : ""));
  await logSecurityEvent(env, "cricket_player_of_tournament_selected",
    `Cricket event ${event.name}: Player of the Tournament ${player ? player.name : "cleared"} by ${user.name}`,
    clientIp(request), user.id);
  const teams = await all(env,
    "SELECT id, name FROM cricket_teams WHERE event_id = ?", eventId);
  const stats = await eventStats(env, eventId, teams,
    normalizeMatchType(event.match_type));
  const fresh = await first(env,
    "SELECT * FROM cricket_events WHERE id = ?", eventId);
  return ok({ eventId, category: category || null,
    playerOfTournament: officialPlayer(playerId, player?.name, reason),
    playerOfTournamentByCategory:
      normalizeMatchType(event.match_type) === "open" ? {}
        : await tournamentAwards(env, fresh || event, stats),
    suggestedPlayerOfTournament: stats.suggestedPlayerOfTournament,
    suggestedPlayerOfTournamentByCategory:
      stats.suggestedPlayerOfTournamentByCategory,
    isManager: true,
    message: player ? (category ? `${category} Player of the Tournament saved.` : "Player of the Tournament saved.")
      : "Player of the Tournament cleared." });
}

export async function cricketEventRules(request, env, eventId) {
  const { user } = await requireApprovedUser(request, env);
  await gate(env, user.id);
  await assertExtraControlOpen(env, "cricketScoringOpen");
  await rateLimit(env, `cricket-rules:${user.id}`, 300, 3600);
  const event = await managerEvent(env, eventId, user.id);
  if (event.status === "cancelled") {
    bad("event_cancelled", "This event is cancelled.");
  }
  const body = await readBody(request);
  const has = (key) => Object.prototype.hasOwnProperty.call(body, key);
  const key = ["rulesDescription", "rules_description", "eventRules",
    "rules"].find((k) => has(k));
  if (!key) bad("rules_required", "Enter the event rules description.");
  const rulesDescription = cleanString(body[key], 5000);
  await run(env,
    "UPDATE cricket_events SET rules_description = ?, updated_at = ? WHERE id = ?",
    rulesDescription, nowIso(), eventId);
  await audit(env, null, user.id, "event_rules_updated",
    `event ${eventId}: ${rulesDescription.slice(0, 200)}`);
  return ok({ eventId, rulesDescription, isManager: true,
    managers: await managersList(env, eventId),
    message: "Event rules saved." });
}

// Manager ends the current innings early (rain, light, agreement),
// with an optional description/analysis/reason. For the first
// innings the next innings can then start with revised overs and
// target; for the chase an optional revised target decides the
// result. Points/NRR use the stored revised target and the chase
// allocation (see inningsCredit).
async function endInnings(env, match, user, body, ctx) {
  if (match.status !== "live") {
    bad("match_not_live", "Only a live innings can be ended early.");
  }
  const inn = await first(env,
    `SELECT * FROM cricket_innings WHERE match_id = ?
      AND is_completed = 0 ORDER BY innings_number DESC LIMIT 1`,
    match.id);
  if (!inn) bad("innings_not_active", "There is no active innings.");
  const has = (k) => Object.prototype.hasOwnProperty.call(body, k);
  const description = cleanString(pick(body, "inningsDescription",
    "description", "analysis", "reason", "note"), 2000);
  const nextOvers = has("revisedOvers") || has("adjustedOvers")
      || has("nextOvers") || has("overs")
    ? intIn(pick(body, "revisedOvers", "adjustedOvers", "nextOvers",
        "overs"), 1, 50, "overs_invalid",
        "Revised overs must be between 1 and 50.") : null;
  let revisedTarget = has("revisedTarget") || has("adjustedTarget")
      || has("nextTarget") || has("targetRuns") || has("target")
    ? intIn(pick(body, "revisedTarget", "adjustedTarget", "nextTarget",
        "targetRuns", "target"), 1, 1000, "target_invalid",
        "Revised target must be between 1 and 1000.") : null;
  const now = nowIso();
  await run(env,
    `UPDATE cricket_innings SET is_completed = 1, free_hit_next = 0,
       end_description = ?, ended_early = 1, ended_by = ?,
       ended_at = ?, updated_at = ? WHERE id = ?`,
    description || inn.end_description || "", user.id, now, now, inn.id);
  let message = "";
  if (Number(inn.innings_number) === 1) {
    // If overs are cut but no target is entered, the target stays
    // first-innings total + 1; storing it makes NRR credit the
    // first innings against the shortened chase allocation.
    if (nextOvers && !revisedTarget) {
      revisedTarget = Number(inn.total_runs) + 1;
    }
    await run(env,
      `UPDATE cricket_matches SET status = 'innings_break',
         revised_overs = ?, revised_target = ?, revision_note = ?,
         version = version + 1, updated_at = ? WHERE id = ?`,
      nextOvers ?? (match.revised_overs || null),
      revisedTarget ?? (match.revised_target || null),
      description || match.revision_note || "", now, match.id);
    message = "Innings ended early. Start the next innings when ready"
      + (nextOvers ? ` with ${nextOvers} overs` : "")
      + (revisedTarget ? ` and target ${revisedTarget}` : "") + ".";
  } else {
    if (revisedTarget) {
      await run(env,
        "UPDATE cricket_innings SET target_runs = ? WHERE id = ?",
        revisedTarget, inn.id);
      inn.target_runs = revisedTarget;
      await run(env,
        `UPDATE cricket_matches SET revised_target = ?,
           revision_note = ? WHERE id = ?`,
        revisedTarget, description || match.revision_note || "",
        match.id);
    }
    const fresh = await first(env,
      "SELECT * FROM cricket_matches WHERE id = ?", match.id);
    message = await finalize(env, fresh, inn,
      Number(inn.total_runs), Number(inn.team_wickets));
  }
  await audit(env, match.id, user.id, "innings_ended_early",
    `innings ${inn.innings_number} ${inn.total_runs}/${inn.team_wickets}`
    + (nextOvers ? `, next overs ${nextOvers}` : "")
    + (revisedTarget ? `, revised target ${revisedTarget}` : "")
    + (description ? `: ${description}` : ""));
  const detail = await matchDetail(env, match.id, user.id);
  await notifyFollowers(env, detail.match,
    "Live Cricket Matches", message, ctx);
  return { detail, message };
}
async function describeInnings(env, match, user, body) {
  const description = cleanString(pick(body, "inningsDescription",
    "description", "analysis", "reason", "note"), 2000);
  const number = body.inningsNumber
    ? intIn(body.inningsNumber, 1, 2, "innings_invalid",
        "Choose innings 1 or 2.") : null;
  const inn = number
    ? await first(env,
        "SELECT * FROM cricket_innings WHERE match_id = ? AND innings_number = ?",
        match.id, number)
    : await first(env,
        `SELECT * FROM cricket_innings WHERE match_id = ?
          ORDER BY innings_number DESC LIMIT 1`, match.id);
  if (!inn) bad("innings_not_found", "Innings not found.");
  await run(env,
    "UPDATE cricket_innings SET end_description = ?, updated_at = ? WHERE id = ?",
    description, nowIso(), inn.id);
  await run(env,
    "UPDATE cricket_matches SET version = version + 1, updated_at = ? WHERE id = ?",
    nowIso(), match.id);
  await audit(env, match.id, user.id, "innings_description_updated",
    `innings ${inn.innings_number}: ${description}`);
  const detail = await matchDetail(env, match.id, user.id);
  return { detail, message: "Innings description saved." };
}

async function matchUpdate(env, match, user, body, ctx) {
  const type = cleanString(pick(body, "updateType", "type"), 40)
    .toLowerCase().replace(/[\s-]+/g, "_");
  const types = ["update", "weather", "ground", "delay", "postpone",
    "reschedule", "no_result", "cancel"];
  if (!types.includes(type)) {
    bad("update_type_invalid",
      "Choose update, weather, ground, delay, postpone, reschedule, no result, or cancel.");
  }
  const text = cleanString(pick(body, "update", "commentary",
    "description", "reason", "note"), 2000);
  if (!text) bad("update_required", "Write the match update.");
  const weather = cleanString(body.weather, 500);
  const ground = cleanString(pick(body, "groundCondition",
    "ground"), 500);
  const date = cleanString(pick(body, "date", "matchDate"), 10);
  const time = cleanString(pick(body, "time", "matchTime"), 5);
  if ((date && !validDate(date)) || (time && !validTime(time))) {
    bad("schedule_invalid", "New date must be YYYY-MM-DD and time HH:MM.");
  }
  if (["delay", "postpone", "reschedule"].includes(type)
      && match.status !== "scheduled") {
    bad("match_not_scheduled",
      "Only a scheduled match can be delayed, postponed or rescheduled.");
  }
  if (type === "cancel" && match.status === "completed") {
    bad("match_completed", "A completed match cannot be cancelled.");
  }
  let status = match.status;
  let resultText = match.result_text || "";
  if (type === "no_result") {
    if (match.status === "completed") {
      bad("match_completed", "A completed match cannot become no result.");
    }
    status = "abandoned";
    resultText = "No result.";
  }
  if (type === "cancel") status = "cancelled";
  await run(env,
    `UPDATE cricket_matches SET status = ?, result_text = ?,
       match_date = ?, match_time = ?, schedule_note = ?,
       update_type = ?, latest_update = ?, weather = ?,
       ground_condition = ?, version = version + 1,
       updated_at = ? WHERE id = ?`,
    status, resultText, date || match.match_date,
    time || match.match_time,
    ["delay", "postpone", "reschedule"].includes(type)
      ? text : (match.schedule_note || ""),
    type, text, weather || match.weather || "",
    ground || match.ground_condition || "", nowIso(), match.id);
  await audit(env, match.id, user.id, `match_update_${type}`,
    text + (weather ? `; weather: ${weather}` : "")
    + (ground ? `; ground: ${ground}` : ""));
  const detail = await matchDetail(env, match.id, user.id);
  await notifyFollowers(env, detail.match,
    "Live Cricket Matches", text, ctx);
  return { detail, message: "Match update saved." };
}

export async function cricketMatchControl(request, env, matchId, ctx) {
  const { user } = await requireApprovedUser(request, env);
  await gate(env, user.id);
  await assertExtraControlOpen(env, "cricketScoringOpen");
  await rateLimit(env, `cricket-control:${user.id}`, 300, 3600);
  const match = await scorerMatch(env, matchId, user.id);
  const body = await readBody(request);
  const rawAction = cleanString(body.action, 40).toLowerCase()
    .replace(/[-\s]+/g, "_");
  const action = {
    abandon: "abandon", abandoned: "abandon",
    cancel: "cancel", cancelled: "cancel",
    describe: "describe", description: "describe",
    end_description: "describe", add_description: "describe",
    substitute: "substitute", substitute_note: "substitute",
    add_substitute_note: "substitute",
    adjust: "adjust", revise: "adjust", revision: "adjust",
    end_innings: "end_innings", end_innings_early: "end_innings",
    innings_description: "innings_description",
    describe_innings: "innings_description",
    match_update: "match_update", update: "match_update",
    commentary: "match_update",
    player_of_match: "player_of_match", potm: "player_of_match",
  }[rawAction];
  if (!action) {
    bad("action_invalid",
      "Choose abandon, cancel, describe, substitute, adjust, end_innings, innings_description, or player_of_match.");
  }
  if (action === "adjust") {
    const { detail, message } =
      await adjustMatch(env, match, user, body, ctx);
    return ok({ ...detail, message });
  }
  if (action === "end_innings") {
    const { detail, message } =
      await endInnings(env, match, user, body, ctx);
    return ok({ ...detail, message });
  }
  if (action === "innings_description") {
    const { detail, message } =
      await describeInnings(env, match, user, body);
    return ok({ ...detail, message });
  }
  if (action === "match_update") {
    const { detail, message } =
      await matchUpdate(env, match, user, body, ctx);
    return ok({ ...detail, message });
  }
  if (action === "player_of_match") {
    const { detail, message } =
      await selectPlayerOfMatch(env, match, user, body);
    return ok({ ...detail, message });
  }
  const has = (key) => Object.prototype.hasOwnProperty.call(body, key);
  const textFrom = (keys) => {
    const key = keys.find((k) => has(k));
    return key ? cleanString(body[key], 2000) : null;
  };
  const description = textFrom(
    ["description", "endDescription", "end_description", "reason", "note"]);
  const substituteNote = textFrom(
    ["substituteNote", "substitute_note", "note", "description"]);

  // Notes can be added or corrected on any match, including a
  // completed, abandoned or cancelled one.
  if (action === "describe" || action === "substitute") {
    const value = action === "describe" ? description : substituteNote;
    if (value === null) {
      bad(action === "describe" ? "description_required" : "note_required",
        action === "describe"
          ? "Enter the end description."
          : "Enter the substitute note.");
    }
    const column = action === "describe"
      ? "end_description" : "substitute_note";
    await run(env,
      `UPDATE cricket_matches SET ${column} = ?,
         version = version + 1, updated_at = ? WHERE id = ?`,
      value, nowIso(), matchId);
    await audit(env, matchId, user.id,
      action === "describe"
        ? "match_end_description_updated" : "match_substitute_note_updated",
      value);
    const detail = await matchDetail(env, matchId, user.id);
    return ok({ ...detail,
      message: action === "describe"
        ? "End description saved." : "Substitute note saved." });
  }

  if (match.status === "completed") {
    bad("match_completed",
      "A completed match cannot be abandoned or cancelled. Its end description and substitute note can still be saved.");
  }
  if (["abandoned", "cancelled"].includes(match.status)) {
    bad("match_ended", "This match has already ended.");
  }
  const status = action === "abandon" ? "abandoned" : "cancelled";
  // The reason given for abandoning/cancelling is kept as the
  // match end description (an existing one is kept if none given);
  // a substitute note supplied at the same time is kept too.
  await run(env,
    `UPDATE cricket_matches SET status = ?, end_description = ?,
       substitute_note = ?, version = version + 1, updated_at = ?
     WHERE id = ?`,
    status,
    description === null ? (match.end_description || "") : description,
    substituteNote === null || !has("substituteNote")
        && !has("substitute_note")
      ? (match.substitute_note || "") : substituteNote,
    nowIso(), matchId);
  await audit(env, matchId, user.id, `match_${status}`,
    description || "");
  const detail = await matchDetail(env, matchId, user.id);
  await notifyFollowers(env, detail.match, "Live Cricket Matches",
    `Match ${status}.`, ctx);
  return ok({ ...detail, message: `Match ${status}.` });
}

export async function pendingCricketRequestCount(env) {
  await ensureCricketTables(env);
  const row = await first(env,
    "SELECT COUNT(*) AS n FROM cricket_requests WHERE status = 'pending'");
  return Number(row?.n || 0);
}
