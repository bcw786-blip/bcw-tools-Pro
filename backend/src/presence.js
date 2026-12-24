// Presence (2026-12-19): last-seen + online state for members and
// admins, with a per-person visibility choice.
//
//   users.last_seen_at / admins.last_seen_at          (ISO text)
//   users.presence_visibility / admins.presence_visibility
//     'everyone' (default) | 'admins' | 'nobody'
//
// The owner wants presence visible by default, so existing rows and
// new accounts start at 'everyone'; the choice is the member's own
// and applies at once (a privacy choice never waits for approval).
//
// Online, WhatsApp-style (owner order 2026-12-22): the app in
// the foreground with internet is online however long it stays
// silent. The app says so once when it comes to the front, once
// when it leaves (offline + last seen at that moment), and with
// a quiet heartbeat about every ten minutes only while silent.
// Ordinary authenticated requests refresh last_seen_at centrally
// (auth.requireUser / admin.requireAdmin), throttled to one write
// per PRESENCE_TOUCH_SECONDS per person. presence_state holds
// the app's own word: 'online' while in front, 'offline' after
// leaving. A sudden internet/phone-off cannot say goodbye, so
// 'online' also needs a contact within PRESENCE_ONLINE_SECONDS
// (heartbeat window); after that the person shows offline with
// last seen = last contact. Rows from older app builds have no
// state yet: for them the old six-minute activity window rules,
// so nobody on the old build changes behaviour.
//
// Privacy, by viewer:
//   self   -> { online, lastSeenAt, visibility, visible: true }
//   admin  -> same full shape. The Admin app always shows presence
//             (operational need, like the country rule); choosing
//             'admins' or 'nobody' hides a member from other
//             MEMBERS, not from the admin team. Client wording must
//             say exactly that. Which admins see it is governed by
//             the right of the surface they are on (viewUsers for
//             user lists/detail, viewVisits for visitors,
//             chatModeration for chat threads/public chat,
//             manageAdmins for the admin team list) -- no separate
//             presence right is needed.
//   public -> 'everyone': { online, lastSeenAt, visible: true }
//             'admins'/'nobody': { online: false, lastSeenAt: null,
//             visible: false } -- the choice itself is not revealed.
//
// Columns are added additively on first use, same pattern as
// users.gender, so the live D1 needs no manual migration. They are
// also in schema.sql for fresh databases.
import { all, first, run } from "./db.js";
import { nowIso } from "./util.js";

export const PRESENCE_VISIBILITIES = ["everyone", "admins", "nobody"];
export const PRESENCE_ONLINE_SECONDS = 720; // heartbeat window
export const PRESENCE_LEGACY_ONLINE_SECONDS = 360; // old builds
export const PRESENCE_TOUCH_SECONDS = 60;

export function normalizePresenceVisibility(value, fallback = "everyone") {
  const v = String(value ?? "").trim().toLowerCase();
  return PRESENCE_VISIBILITIES.includes(v) ? v : fallback;
}

/** True when the value is one of the three choices (for validation). */
export function isPresenceVisibility(value) {
  return PRESENCE_VISIBILITIES.includes(
    String(value ?? "").trim().toLowerCase());
}

let presenceColumnsReady = false;

async function addColumns(env, table, columns) {
  const cols = await all(env, `PRAGMA table_info(${table})`);
  if (!cols.length) return; // table itself not created yet
  for (const [name, def] of Object.entries(columns)) {
    if (!cols.some((c) => c.name === name)) {
      try {
        await run(env, `ALTER TABLE ${table} ADD COLUMN ${name} ${def}`);
      } catch (err) {
        // Another isolate may have added it first; that is fine.
        if (!/duplicate column/i.test(String(err?.message || err))) throw err;
      }
    }
  }
}

/** Add last_seen_at + presence_visibility to users and admins once. */
export async function ensurePresenceColumns(env) {
  if (presenceColumnsReady) return;
  const columns = {
    last_seen_at: "TEXT",
    presence_visibility: "TEXT NOT NULL DEFAULT 'everyone'",
    presence_state: "TEXT",
  };
  await addColumns(env, "users", columns);
  await addColumns(env, "admins", columns);
  presenceColumnsReady = true;
}

/** Online right now? lastSeenAt is ISO text (or null); state is
 *  the app's own 'online'/'offline' word, or null on old builds. */
export function isOnline(lastSeenAt, nowMs = Date.now(), state = null) {
  if (state === "offline") return false;
  const t = Date.parse(lastSeenAt || "");
  if (!Number.isFinite(t)) return false;
  const ageMs = nowMs - t;
  const windowMs = (state === "online"
    ? PRESENCE_ONLINE_SECONDS : PRESENCE_LEGACY_ONLINE_SECONDS) * 1000;
  return ageMs >= -PRESENCE_TOUCH_SECONDS * 1000
    && ageMs <= windowMs;
}

/** SQL cutoff matching isOnline for list queries: a row is in
 *  the online list when it said online and contacted us within
 *  the heartbeat window, or (old build, no state) was active
 *  within the legacy window. `alias` prefixes the columns. */
export function onlineWhere(alias = "") {
  const a = alias ? alias + "." : "";
  return `((COALESCE(${a}presence_state, '') = 'online'`
    + ` AND ${a}last_seen_at >= ?)`
    + ` OR (COALESCE(${a}presence_state, '') = ''`
    + ` AND ${a}last_seen_at >= ?))`;
}
export function onlineCutoffs(nowMs = Date.now()) {
  return [
    new Date(nowMs - PRESENCE_ONLINE_SECONDS * 1000).toISOString(),
    new Date(nowMs - PRESENCE_LEGACY_ONLINE_SECONDS * 1000)
      .toISOString(),
  ];
}

/**
 * Presence shape for one row. `row` may be a users/admins row
 * (last_seen_at + presence_visibility) or a joined row with
 * presence_last_seen_at / presence_visibility aliases. `viewer` is
 * 'self' | 'admin' | 'public'. See the privacy rules at the top.
 */
export function presenceOut(row, viewer = "public", nowMs = Date.now()) {
  const lastSeenAt = row?.last_seen_at
    ?? row?.presence_last_seen_at ?? null;
  const visibility = normalizePresenceVisibility(
    row?.presence_visibility);
  if (viewer === "public" && visibility !== "everyone") {
    return { online: false, lastSeenAt: null, visible: false };
  }
  const out = {
    online: isOnline(lastSeenAt, nowMs,
      row?.presence_state ?? row?.presence_state_value ?? null),
    lastSeenAt: lastSeenAt || null,
    visible: true,
  };
  if (viewer === "self" || viewer === "admin") out.visibility = visibility;
  return out;
}

async function touch(env, table, row) {
  if (!row?.id) return row;
  try {
    await ensurePresenceColumns(env);
    // The app said it left: background fetches (push wake-ups,
    // retries) must not move last seen or revive online. The
    // next foreground "online" word starts it again.
    if (row.presence_state === "offline") return row;
    const now = Date.now();
    const last = Date.parse(row.last_seen_at || "");
    if (Number.isFinite(last)
        && now - last < PRESENCE_TOUCH_SECONDS * 1000) {
      return row; // throttled: a recent touch already covers this
    }
    const iso = new Date(now).toISOString();
    await run(env,
      `UPDATE ${table} SET last_seen_at = ? WHERE id = ?
        AND COALESCE(presence_state, '') != 'offline'`,
      iso, row.id);
    row.last_seen_at = iso;
    // One unified presence across both apps (owner order
    // 2026-12-22): activity in the public app also marks the
    // linked Admin account online, and activity in BCW Admin
    // also marks the linked member account online, so nobody
    // shows offline in one app while online in the other.
    // Visibility choices stay as each person set them; this
    // only refreshes the time, throttled the same way.
    const staleBefore = new Date(
      now - PRESENCE_TOUCH_SECONDS * 1000).toISOString();
    if (table === "users") {
      await run(env,
        `UPDATE admins SET last_seen_at = ?
          WHERE linked_user_id = ? AND status = 'active'
            AND COALESCE(presence_state, '') != 'offline'
            AND (last_seen_at IS NULL OR last_seen_at < ?)`,
        iso, row.id, staleBefore);
    } else if (table === "admins" && row.linked_user_id) {
      await run(env,
        `UPDATE users SET last_seen_at = ?
          WHERE id = ?
            AND COALESCE(presence_state, '') != 'offline'
            AND (last_seen_at IS NULL OR last_seen_at < ?)`,
        iso, row.linked_user_id, staleBefore);
    }
    if (!row.presence_visibility) row.presence_visibility = "everyone";
  } catch {
    // Presence bookkeeping must never break the request it rides on.
  }
  return row;
}

/** Throttled last-seen touch for a member row (mutates the row). */
export function touchUserPresence(env, user) {
  return touch(env, "users", user);
}

/** Throttled last-seen touch for an admin row (mutates the row). */
export function touchAdminPresence(env, admin) {
  return touch(env, "admins", admin);
}

/** Set one member's visibility choice; returns the stored value. */
export async function setUserPresenceVisibility(env, userId, visibility) {
  await ensurePresenceColumns(env);
  const value = normalizePresenceVisibility(visibility);
  await run(env,
    "UPDATE users SET presence_visibility = ?, last_seen_at = ?, "
    + "updated_at = ? WHERE id = ?",
    value, nowIso(), nowIso(), userId);
  return value;
}

/** Set one admin's visibility choice; returns the stored value. */
export async function setAdminPresenceVisibility(env, adminId, visibility) {
  await ensurePresenceColumns(env);
  const value = normalizePresenceVisibility(visibility);
  await run(env,
    "UPDATE admins SET presence_visibility = ?, last_seen_at = ? "
    + "WHERE id = ?",
    value, nowIso(), adminId);
  return value;
}

/** The app's own word (owner order 2026-12-22): foreground =
 *  online, leaving = offline with last seen at that moment.
 *  One request on open, one on leave, heartbeat while silent.
 *  Linked member/Admin rows move together, so both apps agree. */
export async function setUserPresenceState(env, user, state) {
  await ensurePresenceColumns(env);
  const value = state === "online" ? "online" : "offline";
  const iso = nowIso();
  // Effective state BEFORE this word, heartbeat window and
  // all: a repeated "online" heartbeat is not a transition,
  // and "online" after the window expired is one. Friend
  // presence announcements ride only real transitions.
  const before = await first(env,
    `SELECT name, last_seen_at, presence_state,
       presence_visibility FROM users WHERE id = ?`, user.id);
  const wasOnline = isOnline(before?.last_seen_at,
    Date.now(), before?.presence_state ?? null);
  await run(env,
    "UPDATE users SET presence_state = ?, last_seen_at = ? "
    + "WHERE id = ?", value, iso, user.id);
  await run(env,
    `UPDATE admins SET presence_state = ?, last_seen_at = ?
      WHERE linked_user_id = ? AND status = 'active'`,
    value, iso, user.id);
  const online = value === "online";
  return { online, lastSeenAt: iso,
    changed: wasOnline !== online,
    userId: user.id, name: before?.name || user.name || "",
    visibility: normalizePresenceVisibility(
      before?.presence_visibility) };
}

export async function setAdminPresenceState(env, admin, state) {
  await ensurePresenceColumns(env);
  const value = state === "online" ? "online" : "offline";
  const iso = nowIso();
  // Friend announcements follow the linked MEMBER identity
  // and that member row's visibility choice.
  const before = admin.linked_user_id ? await first(env,
    `SELECT name, last_seen_at, presence_state,
       presence_visibility FROM users WHERE id = ?`,
    admin.linked_user_id) : null;
  const wasOnline = before ? isOnline(before.last_seen_at,
    Date.now(), before.presence_state ?? null) : false;
  await run(env,
    "UPDATE admins SET presence_state = ?, last_seen_at = ? "
    + "WHERE id = ?", value, iso, admin.id);
  if (admin.linked_user_id) {
    await run(env,
      "UPDATE users SET presence_state = ?, last_seen_at = ? "
      + "WHERE id = ?", value, iso, admin.linked_user_id);
  }
  const online = value === "online";
  return { online, lastSeenAt: iso,
    changed: Boolean(before) && wasOnline !== online,
    userId: admin.linked_user_id || "",
    name: before?.name || "",
    visibility: normalizePresenceVisibility(
      before?.presence_visibility) };
}
