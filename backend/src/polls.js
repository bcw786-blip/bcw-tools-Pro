// Polls in Public chat only (owner orders 2026-12-21, held
// bundle): More options > Create poll / View polls. Title, short
// description, as many options as the creator wants (2-20), and
// a multiple-votes toggle.
//
// - One-vote mode: voting for another option moves the vote
//   (the old vote is removed, the new one counts), so a mistaken
//   tap can be corrected by opening the poll again and tapping
//   the right option.
// - Multiple mode: each option toggles on/off for that member.
// - The poll also appears as a chat message, and every poll is
//   listed under More options > View polls so it is not lost when the
//   chat fills up.
// - Own feature gate ("public-chat-polls", owner order
//   2026-12-22; starts Off-coming soon for ordinary members,
//   tester toggle in Admin Feature control). Nothing about
//   polls goes in public update
//   notes while the feature is Off (feature-tagged changelog).
// - Results carry counts and percentages for accessible labels.
// - Creator can close their poll; Admin team can close any poll
//   in its chat. A closed poll keeps its results, no new votes.
import { ApiError, ok, readBody, cleanString, pick, nowIso }
  from "./util.js";
import { all, first, run, rateLimit, assertFeatureOn,
  getFeatureStates, getFeatureTesterAccess, getJsonSetting,
  getAllMemberFeatureOverrides }
  from "./db.js";
import { notifyPollEvent, schedulePush } from "./push.js";
import { requireApprovedUser } from "./auth.js";
import { assertPollsAllowed } from "./attachments.js";

export const POLL_MAX_OPTIONS = 20;
export const POLL_TITLE_MAX = 120;
export const POLL_DESC_MAX = 300;
export const POLL_OPTION_MAX = 100;
// Owner order 2026-12-21: every poll ends by itself 48 hours
// after it was created. Results stay visible after that.
export const POLL_LIFETIME_MS = 48 * 3600_000;

// Official Owner poll (owner order 2026-12-22): created only by
// the Owner from BCW Admin. It is pinned at the top of the polls
// list, never ends by itself after 48 hours (only the Owner ends
// it), stays pinned after ending until the Owner unpins it, and
// then takes its place by end time. No Admin can delete it.
export function pollIsOfficial(poll) {
  return Boolean(poll && poll.official);
}
export function pollEndsAt(poll) {
  if (pollIsOfficial(poll)) return "";
  const created = Date.parse(poll.created_at || "");
  return Number.isFinite(created)
    ? new Date(created + POLL_LIFETIME_MS).toISOString() : "";
}
export function pollIsEnded(poll, nowMs = Date.now()) {
  if (poll.closed_at) return true;
  if (pollIsOfficial(poll)) return false;
  const created = Date.parse(poll.created_at || "");
  return Number.isFinite(created)
    && nowMs >= created + POLL_LIFETIME_MS;
}

let pollsReady = false;
export async function ensurePollTables(env) {
  if (pollsReady) return;
  await run(env, `CREATE TABLE IF NOT EXISTS polls (
    id TEXT PRIMARY KEY,
    scope TEXT NOT NULL CHECK (scope IN ('public', 'voice')),
    message_id TEXT,
    creator_id TEXT NOT NULL,
    creator_name TEXT NOT NULL DEFAULT '',
    title TEXT NOT NULL,
    description TEXT NOT NULL DEFAULT '',
    multiple INTEGER NOT NULL DEFAULT 0,
    created_at TEXT NOT NULL,
    closed_at TEXT,
    closed_by TEXT,
    end_notified_at TEXT,
    official INTEGER NOT NULL DEFAULT 0,
    pinned INTEGER NOT NULL DEFAULT 0
  )`);
  await run(env, `CREATE TABLE IF NOT EXISTS poll_options (
    id TEXT PRIMARY KEY,
    poll_id TEXT NOT NULL,
    position INTEGER NOT NULL,
    text TEXT NOT NULL
  )`);
  await run(env, `CREATE TABLE IF NOT EXISTS poll_votes (
    poll_id TEXT NOT NULL,
    option_id TEXT NOT NULL,
    user_id TEXT NOT NULL,
    created_at TEXT NOT NULL,
    PRIMARY KEY (poll_id, option_id, user_id)
  )`);
  await run(env, "CREATE INDEX IF NOT EXISTS idx_polls_scope "
    + "ON polls (scope, created_at)");
  for (const col of ["end_notified_at TEXT",
      "official INTEGER NOT NULL DEFAULT 0",
      "pinned INTEGER NOT NULL DEFAULT 0"]) {
    try {
      await run(env, "ALTER TABLE polls ADD COLUMN " + col);
    } catch { /* column already there */ }
  }
  pollsReady = true;
}


/** Who may hear poll notifications right now: everyone when
 *  the feature is On; while it is Off/Hidden only Admin-tagged
 *  members and testers the Owner allowed (same gate as using
 *  polls). Returns null for everyone. */
export async function pollNotifyAudience(env) {
  const states = await getFeatureStates(env);
  if (states["public-chat-polls"] === "on") {
    // Everyone, except a member set Always Off for polls:
    // then the audience is every approved member but them.
    const overrides = await getAllMemberFeatureOverrides(env)
      .catch(() => ({}));
    const off = Object.entries(overrides)
      .filter(([, per]) =>
        per["public-chat-polls"] === "always-off")
      .map(([id]) => id);
    if (!off.length) return null;
    try {
      const rows = await all(env,
        `SELECT id FROM users WHERE status = 'approved'`);
      const offSet = new Set(off);
      return rows.map((r) => String(r.id))
        .filter((id) => !offSet.has(id));
    } catch { return null; }
  }
  const ids = new Set();
  try {
    const tagged = await all(env,
      `SELECT a.linked_user_id AS id FROM admins a
        JOIN users u ON u.id = a.linked_user_id
        WHERE a.status = 'active'
          AND (a.role = 'owner' OR a.show_admin_tag = 1)
          AND a.identity_confirmed_at IS NOT NULL
          AND u.email_verified_at IS NOT NULL
          AND u.status = 'approved'`);
    for (const r of tagged) if (r.id) ids.add(String(r.id));
  } catch { /* admins table shape differs in some tests */ }
  const access = await getFeatureTesterAccess(env);
  if (access["public-chat-polls"] === true) {
    const testers = await getJsonSetting(env, "update_testers", []);
    if (Array.isArray(testers)) {
      for (const id of testers) ids.add(String(id));
    }
  }
  // Member Permissions: Always On hears poll notices while
  // polls are closed for everyone else; Always Off never does.
  const overrides = await getAllMemberFeatureOverrides(env)
    .catch(() => ({}));
  for (const [id, per] of Object.entries(overrides)) {
    if (per["public-chat-polls"] === "always-on") ids.add(id);
    if (per["public-chat-polls"] === "always-off") ids.delete(id);
  }
  return [...ids];
}

export async function notifyPoll(env, ctx, event) {
  const onlyUserIds = await pollNotifyAudience(env);
  await schedulePush(ctx, notifyPollEvent(env,
    { ...event, onlyUserIds }));
}

/** Poll created notice (own sound on the phone). */
export async function notifyPollCreated(env, ctx, poll, creator) {
  await notifyPoll(env, ctx, {
    type: "created", pollId: poll.id,
    actorId: creator.id, actorName: creator.name || "Member",
    excludeUserId: creator.id,
    title: "New poll",
    message: `${creator.name || "Member"} created a poll: `
      + poll.title,
  });
}

export async function notifyPollEnded(env, ctx, poll, actor) {
  await notifyPoll(env, ctx, {
    type: "ended", pollId: poll.id,
    actorId: actor?.id || "", actorName: actor?.name || "",
    excludeUserId: actor?.id || null,
    title: "Poll ended",
    message: `The poll by ${poll.creator_name || "Member"} `
      + `has ended: ${poll.title}. Open View polls to see `
      + "the results.",
  });
}

/** 48-hour auto-end notices. There is no server clock job, so
 *  expired polls are swept (once each, marked first so nobody
 *  is told twice) whenever polls are listed, opened, voted on
 *  or created. A poll ended by hand notifies at once. */
export async function sweepExpiredPolls(env, ctx) {
  await ensurePollTables(env);
  const cutoff = new Date(
    Date.now() - POLL_LIFETIME_MS).toISOString();
  const rows = await all(env,
    `SELECT * FROM polls WHERE scope = 'public'
      AND COALESCE(official, 0) = 0
      AND closed_at IS NULL AND end_notified_at IS NULL
      AND created_at <= ? LIMIT 20`, cutoff);
  for (const poll of rows) {
    await run(env,
      "UPDATE polls SET end_notified_at = ? WHERE id = ?",
      nowIso(), poll.id);
    await notifyPollEnded(env, ctx, poll, null);
  }
  return rows.length;
}

/** Validate a create-poll body. Returns clean fields. */
export function cleanPollInput(body) {
  const title = cleanString(pick(body, "title", "name"),
    POLL_TITLE_MAX + 1);
  if (!title) {
    throw new ApiError(400, "poll_title_required",
      "Write the poll title first.");
  }
  if (title.length > POLL_TITLE_MAX) {
    throw new ApiError(400, "poll_title_too_long",
      `Poll title is too long. Keep it under ${POLL_TITLE_MAX} characters.`);
  }
  const description = cleanString(
    pick(body, "description", "desc"), POLL_DESC_MAX + 1);
  if (description.length > POLL_DESC_MAX) {
    throw new ApiError(400, "poll_description_too_long",
      `Poll description is too long. Keep it under ${POLL_DESC_MAX} characters.`);
  }
  const rawOptions = Array.isArray(body?.options)
    ? body.options : [];
  const options = [];
  const seen = new Set();
  for (const raw of rawOptions) {
    const text = cleanString(raw, POLL_OPTION_MAX + 1);
    if (!text) continue;
    if (text.length > POLL_OPTION_MAX) {
      throw new ApiError(400, "poll_option_too_long",
        `One option is too long. Keep each option under ${POLL_OPTION_MAX} characters.`);
    }
    const key = text.toLowerCase();
    if (seen.has(key)) continue;
    seen.add(key);
    options.push(text);
  }
  if (options.length < 2) {
    throw new ApiError(400, "poll_options_required",
      "Write at least 2 options for the poll.");
  }
  if (options.length > POLL_MAX_OPTIONS) {
    throw new ApiError(400, "poll_too_many_options",
      `A poll can have at most ${POLL_MAX_OPTIONS} options.`);
  }
  const multiple = body?.multiple === true
    || body?.multiple === 1 || body?.multiple === "1"
    || body?.multipleVotes === true;
  return { title, description, options, multiple };
}

/** Create poll + options rows. The caller inserts the chat
 *  message carrying attach_kind='poll' and this poll id. */
export async function createPollRows(env, scope, creatorId,
    creatorName, input, official = false) {
  await ensurePollTables(env);
  const id = crypto.randomUUID();
  const now = nowIso();
  await run(env,
    `INSERT INTO polls
       (id, scope, creator_id, creator_name, title, description,
        multiple, created_at, official, pinned)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
    id, scope, creatorId, creatorName, input.title,
    input.description, input.multiple ? 1 : 0, now,
    official ? 1 : 0, official ? 1 : 0);
  for (let i = 0; i < input.options.length; i++) {
    await run(env,
      `INSERT INTO poll_options (id, poll_id, position, text)
       VALUES (?, ?, ?, ?)`,
      crypto.randomUUID(), id, i, input.options[i]);
  }
  return { id, createdAt: now };
}

export async function linkPollMessage(env, pollId, messageId) {
  await run(env, "UPDATE polls SET message_id = ? WHERE id = ?",
    messageId, pollId);
}

/** Full poll with results for one viewer. */
export async function pollOut(env, poll, viewerId) {
  const options = await all(env,
    `SELECT o.id, o.position, o.text,
       (SELECT COUNT(*) FROM poll_votes v
         WHERE v.option_id = o.id) AS votes,
       EXISTS (SELECT 1 FROM poll_votes v
         WHERE v.option_id = o.id AND v.user_id = ?) AS mine
     FROM poll_options o WHERE o.poll_id = ?
     ORDER BY o.position ASC`, viewerId || "", poll.id);
  const totalVotes = options.reduce(
    (sum, o) => sum + Number(o.votes || 0), 0);
  const voterRows = await all(env,
    `SELECT v.option_id, v.user_id,
       COALESCE(u.name, '') AS user_name
     FROM poll_votes v
     LEFT JOIN users u ON u.id = v.user_id
     WHERE v.poll_id = ? ORDER BY v.created_at ASC`, poll.id);
  const votersByOption = new Map();
  for (const v of voterRows) {
    if (!votersByOption.has(v.option_id)) {
      votersByOption.set(v.option_id, []);
    }
    votersByOption.get(v.option_id).push(
      v.user_name || "Member");
  }
  const votersRow = await first(env,
    `SELECT COUNT(DISTINCT user_id) AS n FROM poll_votes
      WHERE poll_id = ?`, poll.id);
  return {
    id: poll.id, scope: poll.scope,
    messageId: poll.message_id || "",
    creatorId: poll.creator_id,
    creatorName: poll.creator_name || "Member",
    mine: poll.creator_id === viewerId,
    title: poll.title, description: poll.description || "",
    multiple: Boolean(poll.multiple),
    official: pollIsOfficial(poll),
    pinned: Boolean(poll.pinned),
    closed: pollIsEnded(poll),
    ended: pollIsEnded(poll),
    status: pollIsEnded(poll) ? "Ended" : "In progress",
    endsAt: pollEndsAt(poll),
    createdAt: poll.created_at,
    totalVotes, totalVoters: Number(votersRow?.n || 0),
    options: options.map((o) => ({
      id: o.id, text: o.text,
      votes: Number(o.votes || 0),
      percent: totalVotes > 0
        ? Math.round((Number(o.votes || 0) / totalVotes) * 100)
        : 0,
      myVote: Boolean(o.mine),
      voters: votersByOption.get(o.id) || [],
    })),
  };
}

export async function getPoll(env, pollId) {
  await ensurePollTables(env);
  const poll = await first(env,
    "SELECT * FROM polls WHERE id = ?", pollId);
  if (!poll) {
    throw new ApiError(404, "poll_not_found",
      "This poll was not found.");
  }
  return poll;
}

/** List polls of one scope (More options > Polls): a pinned
 *  official Owner poll stays first; every other poll keeps
 *  creation-time order, except an unpinned official poll, which
 *  takes its place by the time it ended (owner 2026-12-22). */
export async function listPolls(env, scope, viewerId) {
  await ensurePollTables(env);
  const rows = await all(env,
    `SELECT * FROM polls WHERE scope = ?
      ORDER BY COALESCE(pinned, 0) DESC,
        CASE WHEN COALESCE(official, 0) = 1
               AND COALESCE(pinned, 0) = 0
               AND closed_at IS NOT NULL
             THEN closed_at ELSE created_at END DESC
      LIMIT 50`, scope);
  const polls = [];
  for (const row of rows) polls.push(await pollOut(env, row, viewerId));
  return polls;
}

/** Cast / move / toggle one vote. Returns the fresh poll. */
export async function voteOnPoll(env, poll, viewerId, optionId) {
  if (pollIsEnded(poll)) {
    throw new ApiError(409, "poll_closed",
      "This poll has ended. Voting has ended, but you can "
      + "still see the results.");
  }
  const option = await first(env,
    "SELECT id FROM poll_options WHERE id = ? AND poll_id = ?",
    optionId, poll.id);
  if (!option) {
    throw new ApiError(400, "poll_option_not_found",
      "That option was not found in this poll.");
  }
  const optionRow = await first(env,
    "SELECT text FROM poll_options WHERE id = ?", optionId);
  const existing = await first(env,
    `SELECT option_id FROM poll_votes
      WHERE poll_id = ? AND option_id = ? AND user_id = ?`,
    poll.id, optionId, viewerId);
  if (poll.multiple) {
    if (existing) {
      await run(env,
        `DELETE FROM poll_votes
          WHERE poll_id = ? AND option_id = ? AND user_id = ?`,
        poll.id, optionId, viewerId);
    } else {
      await run(env,
        `INSERT OR IGNORE INTO poll_votes
           (poll_id, option_id, user_id, created_at)
         VALUES (?, ?, ?, ?)`,
        poll.id, optionId, viewerId, nowIso());
    }
  } else {
    if (!existing) {
      // One-vote mode: the vote moves. Old vote removed first,
      // so a mistaken tap is corrected by tapping the right
      // option; the member never has two votes.
      await run(env,
        "DELETE FROM poll_votes WHERE poll_id = ? AND user_id = ?",
        poll.id, viewerId);
      await run(env,
        `INSERT INTO poll_votes
           (poll_id, option_id, user_id, created_at)
         VALUES (?, ?, ?, ?)`,
        poll.id, optionId, viewerId, nowIso());
    }
  }
  const fresh = await pollOut(env, poll, viewerId);
  // A removed vote (multiple mode toggle off) is not announced;
  // a new or moved vote is.
  const votedNow = fresh.options.some(
    (o) => o.id === optionId && o.myVote);
  fresh.voteAnnounce = votedNow && !existing
    ? { optionText: optionRow?.text || "" } : null;
  return fresh;
}

// ---------- Public-chat poll endpoints ----------

export async function publicPollsList(request, env, url, match, ctx) {
  const { user } = await requireApprovedUser(request, env);
  await assertFeatureOn(env, "public-chat", "Public chat", user.id);
  await assertPollsAllowed(env, user.id);
  await sweepExpiredPolls(env, ctx);
  return ok({ polls: await listPolls(env, "public", user.id) });
}

export async function pollDetail(request, env, pollId, ctx) {
  const { user } = await requireApprovedUser(request, env);
  const poll = await getPoll(env, pollId);
  if (poll.scope === "public") {
    await assertFeatureOn(env, "public-chat", "Public chat", user.id);
    await assertPollsAllowed(env, user.id);
  } else {
    // Voice-room polls are read through the room endpoints,
    // which check room membership; this generic detail is only
    // for public polls and the creator.
    if (poll.creator_id !== user.id) {
      throw new ApiError(403, "poll_room_only",
        "Open this poll from inside the Live Voice Room.");
    }
  }
  await sweepExpiredPolls(env, ctx);
  return ok({ poll: await pollOut(env, poll, user.id) });
}

export async function pollVote(request, env, pollId, ctx) {
  const { user } = await requireApprovedUser(request, env);
  const poll = await getPoll(env, pollId);
  if (poll.scope !== "public") {
    throw new ApiError(403, "poll_room_only",
      "Vote in this poll from inside the Live Voice Room.");
  }
  await assertFeatureOn(env, "public-chat", "Public chat", user.id);
  await assertPollsAllowed(env, user.id);
  await rateLimit(env, `poll-vote:${user.id}`, 30, 60);
  const body = await readBody(request, 4096);
  const optionId = cleanString(pick(body, "optionId", "option_id"), 100);
  const fresh = await voteOnPoll(env, poll, user.id, optionId);
  if (fresh.voteAnnounce) {
    // Owner order: the notification announces who voted and
    // on whose poll (and for which option).
    await notifyPoll(env, ctx, {
      type: "vote", pollId: poll.id,
      actorId: user.id, actorName: user.name || "Member",
      excludeUserId: user.id,
      title: "Poll vote",
      message: `${user.name || "Member"} voted on `
        + `${poll.creator_name || "Member"}'s poll `
        + `"${poll.title}"`
        + (fresh.voteAnnounce.optionText
          ? `: ${fresh.voteAnnounce.optionText}` : "") + ".",
    });
  }
  delete fresh.voteAnnounce;
  return ok({ poll: fresh, message: "Vote saved." });
}

export async function pollClose(request, env, pollId, ctx) {
  const { user } = await requireApprovedUser(request, env);
  const poll = await getPoll(env, pollId);
  const { adminTaggedRole } = await import("./db.js");
  const role = await adminTaggedRole(env, user.id);
  // Official Owner poll: only its creator (the Owner's linked
  // account) ends it; an Admin tag never ends it (2026-12-22).
  if (pollIsOfficial(poll) && poll.creator_id !== user.id) {
    throw new ApiError(403, "poll_official_owner_only",
      "This is an official poll. Only the Owner can end it.");
  }
  if (poll.creator_id !== user.id && !role) {
    throw new ApiError(403, "poll_close_not_allowed",
      "Only the member who made this poll, or the Admin team, "
      + "can close it.");
  }
  if (!poll.closed_at) {
    await run(env,
      `UPDATE polls SET closed_at = ?, closed_by = ?,
         end_notified_at = ? WHERE id = ?`,
      nowIso(), user.id, nowIso(), pollId);
    poll.closed_at = nowIso();
    await notifyPollEnded(env, ctx, poll, user);
  }
  return ok({
    poll: await pollOut(env, poll, user.id),
    message: "Poll closed. Results stay visible.",
  });
}

/** Delete one poll with its options, votes and chat message. */
export async function deletePollRows(env, poll) {
  await ensurePollTables(env);
  await run(env, "DELETE FROM poll_votes WHERE poll_id = ?",
    poll.id);
  await run(env, "DELETE FROM poll_options WHERE poll_id = ?",
    poll.id);
  try {
    await run(env,
      "DELETE FROM chat_messages WHERE poll_id = ?", poll.id);
  } catch { /* chat table shape differs in some tests */ }
  await run(env, "DELETE FROM polls WHERE id = ?", poll.id);
}

/** Member-side delete (owner order 2026-12-22): the creator may
 *  delete their own ordinary poll, matching the end-early rule.
 *  An official Owner poll can never be deleted from here. */
export async function pollDelete(request, env, pollId) {
  const { user } = await requireApprovedUser(request, env);
  const poll = await getPoll(env, pollId);
  if (pollIsOfficial(poll)) {
    throw new ApiError(403, "poll_official_owner_only",
      "This is an official poll. Only the Owner can delete it.");
  }
  if (poll.creator_id !== user.id) {
    throw new ApiError(403, "poll_delete_not_allowed",
      "Only the member who made this poll can delete it here.");
  }
  await deletePollRows(env, poll);
  return ok({ deleted: true, message: "Poll deleted." });
}
