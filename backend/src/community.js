// Community sections (2026-12-17): approved users submit WhatsApp
// group invite links and YouTube channel links; nothing shows
// publicly until an admin with the communityModeration right (owner
// always) approves it. Each section is controlled by a mode setting
// (off = visible "coming soon", submissions closed, the default;
// on = open; hidden = section/list not shown). The server fetches the
// submitted link's og:title to learn the real group/channel name
// (verified_name); if that fetch fails the name stays empty and the
// submitter gets a warning flag — a name is never invented. Approved
// items are rechecked lazily on the public list (older than 24h, max
// 3 per request) and on demand by an admin; 2 failed checks in a row
// remove the item, and so does a name change: if the link's og:title
// no longer matches the approved verified_name (group or channel
// renamed), the item is removed at once and must be resubmitted for
// approval. Table: ensureCommunityTable in db.js.
import {
  ApiError, ok, readBody, cleanString, pick, nowIso, clientIp,
} from "./util.js";
import {
  all, first, run, rateLimit, logSecurityEvent, ensureCommunityTable,
  getCommunityModes, normalizeCommunityType, COMMUNITY_TYPES,
  ensureUsersApprovalBlockedColumn, approvalBlockedFor,
  assertApprovalRequestsAllowed, isAdminTaggedUser,
} from "./db.js";
import { requireApprovedUser } from "./auth.js";
import { requirePermission, maskUserContact, alertOwnerOfAdminAction } from "./admin.js";
import { resolveCountry, countryFields } from "./country.js";
import {
  notifyAdminApproval, notifyUserApproval, schedulePush,
} from "./push.js";
import { presenceOut, ensurePresenceColumns } from "./presence.js";
import { assertExtraControlOpen } from "./extracontrols.js";

export const MAX_PENDING_PER_USER = 3;
const RECHECK_AFTER_MS = 24 * 60 * 60 * 1000;
const LAZY_RECHECK_MAX = 3;
const FETCH_TIMEOUT_MS = 6000;
const FETCH_MAX_BYTES = 512 * 1024;

const COMING_SOON_MESSAGE =
  "This section is coming soon. Submissions are not open yet. "
  + "یہ سیکشن جلد آ رہا ہے۔ ابھی جمع کرانا شروع نہیں ہوا۔";

function out(row) {
  return {
    id: row.id,
    type: row.type,
    submittedName: row.submitted_name || "",
    verifiedName: row.verified_name || "",
    // Display name: the verified real name when we have it, else what
    // the submitter wrote. Clients should label verifiedName as the
    // checked name and never present submittedName as verified.
    name: row.verified_name || row.submitted_name || "",
    link: row.link,
    description: row.description || "",
    approxMembers: row.approx_members === null
      || row.approx_members === undefined ? null : Number(row.approx_members),
    membersAsOf: row.members_as_of || null,
    status: row.status,
    userId: row.user_id,
    createdAt: row.created_at,
    reviewedBy: row.reviewed_by || null,
    reviewedAt: row.reviewed_at || null,
    failCount: Number(row.fail_count || 0),
    lastCheckedAt: row.last_checked_at || null,
    lastCheckOk: row.last_check_ok === null
      || row.last_check_ok === undefined ? null : Boolean(row.last_check_ok),
  };
}

// ---------- Link validation ----------

const WHATSAPP_HOSTS = new Set(["chat.whatsapp.com"]);
const YOUTUBE_HOSTS = new Set([
  "youtube.com", "www.youtube.com", "m.youtube.com", "youtu.be",
]);

/**
 * Validate + normalise a submitted link for its type. Returns the
 * cleaned link string, or throws a plain 400. Host must match the
 * type exactly; YouTube video/watch links are refused because the
 * section lists channels, not videos.
 */
export function validateCommunityLink(type, rawLink) {
  const raw = cleanString(rawLink, 1000);
  let url;
  try {
    url = new URL(raw);
  } catch {
    throw new ApiError(400, "link_invalid",
      type === "whatsapp_group"
        ? "Paste the full WhatsApp group invite link, like https://chat.whatsapp.com/..."
        : "Paste the full YouTube channel link, like https://www.youtube.com/@channelname");
  }
  if (url.protocol !== "https:") {
    throw new ApiError(400, "link_invalid",
      "The link must start with https://");
  }
  const host = url.hostname.toLowerCase();
  const path = url.pathname.replace(/\/+$/, "");
  if (type === "whatsapp_group") {
    // Channel links are a different thing and are refused with a
    // clear message. A Community invite link, however, uses the
    // exact same chat.whatsapp.com/<code> shape as a group invite
    // and its public page carries the same "WhatsApp Group
    // Invite" description (checked 2026-12-20), so no link or
    // metadata check can tell them apart with certainty; the
    // submitter confirmation + admin check below are the guard.
    if ((host === "whatsapp.com" || host === "www.whatsapp.com")
        && path.startsWith("/channel")) {
      throw new ApiError(400, "link_is_channel",
        "This is a WhatsApp Channel link, not a group link. "
        + "This section is only for WhatsApp groups. Open your "
        + "group, tap Invite link, and paste that group link. "
        + "یہ WhatsApp Channel کا لنک ہے، گروپ کا نہیں۔ یہاں صرف "
        + "WhatsApp گروپ کا لنک دیں۔");
    }
    if (!WHATSAPP_HOSTS.has(host)) {
      throw new ApiError(400, "link_host_invalid",
        "This must be a WhatsApp group invite link from chat.whatsapp.com. "
        + "Open the group, tap Invite link, and copy that link.");
    }
    const code = path.slice(1);
    if (!/^[A-Za-z0-9_-]{8,}$/.test(code)) {
      throw new ApiError(400, "link_invalid",
        "This WhatsApp invite link looks incomplete. Copy the full invite link from the group.");
    }
    return `https://chat.whatsapp.com/${code}`;
  }
  if (!YOUTUBE_HOSTS.has(host)) {
    throw new ApiError(400, "link_host_invalid",
      "This must be a YouTube channel link from youtube.com. "
      + "Open the channel and copy its link.");
  }
  if (host === "youtu.be") {
    if (!/^\/[A-Za-z0-9_-]{4,}$/.test(path)) {
      throw new ApiError(400, "link_invalid",
        "This YouTube link looks incomplete. Copy the full channel link.");
    }
    return `https://youtu.be${path}`;
  }
  if (/^\/(watch|shorts|live|results|feed|playlist|embed|v)(\/|$)/.test(path)) {
    throw new ApiError(400, "link_not_channel",
      "This is a video link, not a channel link. Open the channel page "
      + "and copy the channel link, like https://www.youtube.com/@channelname");
  }
  if (!/^\/(@[^/]+|channel\/[^/]+|c\/[^/]+|user\/[^/]+)$/.test(path)) {
    throw new ApiError(400, "link_not_channel",
      "Copy the channel link, like https://www.youtube.com/@channelname "
      + "or https://www.youtube.com/channel/...");
  }
  return `https://www.youtube.com${path}`;
}

function hostAllowed(type, host) {
  return (type === "whatsapp_group" ? WHATSAPP_HOSTS : YOUTUBE_HOSTS)
    .has(String(host || "").toLowerCase());
}

// ---------- Verified name from og:title ----------

function decodeEntities(text) {
  return String(text || "")
    .replace(/&#x([0-9a-fA-F]+);/g,
      (_, h) => String.fromCodePoint(parseInt(h, 16)))
    .replace(/&#(\d+);/g, (_, d) => String.fromCodePoint(Number(d)))
    .replace(/&quot;/g, '"').replace(/&#39;|&apos;/g, "'")
    .replace(/&lt;/g, "<").replace(/&gt;/g, ">")
    .replace(/&amp;/g, "&")
    .replace(/\s+/g, " ").trim();
}

function metaContent(html, property) {
  const patterns = [
    new RegExp(`<meta[^>]+(?:property|name)=["']${property}["'][^>]*`
      + `content=["']([^"']*)["']`, "i"),
    new RegExp(`<meta[^>]+content=["']([^"']*)["'][^>]*`
      + `(?:property|name)=["']${property}["']`, "i"),
  ];
  for (const re of patterns) {
    const m = html.match(re);
    if (m && m[1].trim()) return decodeEntities(m[1]);
  }
  return "";
}

// Generic page titles that mean the link did not resolve to a real
// group/channel (expired invite, consent wall, block page). Treating
// these as a verified name would be faking it, so they count as a
// failed check.
const GENERIC_TITLES = new Set([
  "whatsapp", "whatsapp group invite", "whatsapp group",
  "youtube", "- youtube", "sign in", "before you continue",
]);

/**
 * Fetch the link and read og:title (WhatsApp: the group name;
 * YouTube: the channel name), falling back to twitter:title and the
 * <title> tag. Returns { ok, name } — ok:false with an empty name on
 * any failure; the caller decides what a failure means. Never throws.
 */
export async function fetchVerifiedName(type, link) {
  try {
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), FETCH_TIMEOUT_MS);
    let res;
    try {
      res = await fetch(link, {
        redirect: "follow",
        signal: controller.signal,
        headers: {
          accept: "text/html",
          "accept-language": "en",
          "user-agent": "Mozilla/5.0 (Linux; Android 13) "
            + "AppleWebKit/537.36 (KHTML, like Gecko) "
            + "Chrome/120.0 Mobile Safari/537.36",
        },
      });
    } finally {
      clearTimeout(timer);
    }
    if (!res.ok) return { ok: false, name: "" };
    // A redirect off the expected host (login wall, shortener hop)
    // means the title would not be the group/channel name.
    try {
      if (!hostAllowed(type, new URL(res.url).hostname)) {
        return { ok: false, name: "" };
      }
    } catch { /* res.url unparsable: fall through to title checks */ }
    // Read only the head of the page; og tags live there and YouTube
    // pages are large.
    let html = "";
    if (res.body && typeof res.body.getReader === "function") {
      const reader = res.body.getReader();
      const decoder = new TextDecoder();
      let bytes = 0;
      while (bytes < FETCH_MAX_BYTES) {
        const { done, value } = await reader.read();
        if (done) break;
        bytes += value.byteLength;
        html += decoder.decode(value, { stream: true });
        if (html.includes("</head>")) break;
      }
      try { await reader.cancel(); } catch { /* already closed */ }
    } else {
      html = (await res.text()).slice(0, FETCH_MAX_BYTES);
    }
    let name = metaContent(html, "og:title")
      || metaContent(html, "twitter:title");
    const description = cleanString(
      metaContent(html, "og:description")
        || metaContent(html, "twitter:description")
        || metaContent(html, "description"), 500);
    if (!name) {
      const m = html.match(/<title[^>]*>([\s\S]*?)<\/title>/i);
      name = m ? decodeEntities(m[1]) : "";
    }
    if (type === "youtube_channel") {
      name = name.replace(/\s*-\s*YouTube\s*$/i, "").trim();
    }
    name = cleanString(name, 200);
    if (!name || GENERIC_TITLES.has(name.toLowerCase())) {
      return { ok: false, name: "", description: "" };
    }
    return { ok: true, name, description };
  } catch {
    return { ok: false, name: "" };
  }
}

function sameName(a, b) {
  const norm = (v) => String(v || "").replace(/\s+/g, " ").trim().toLowerCase();
  return norm(a) === norm(b);
}

/**
 * Recheck one row's link and persist the result. Success with the
 * same name: verified name refreshed, fail_count reset. Success
 * with a DIFFERENT name on an approved item (group/channel renamed
 * since approval): removed immediately (logged, old verified_name
 * kept on the row) — it must be resubmitted and approved again
 * under the new name. Pending items simply take the new name, since
 * an admin has not approved any name yet. An approved item whose
 * verified_name was empty (fetch failed at submission) just gains
 * the name. Failure: fail_count + 1, and at 2 fails a
 * pending/approved item becomes removed (logged). Returns
 * { row (fresh), checkOk, removed, nameChanged, newName }.
 */
async function recheckRow(env, row, actorEmail = "") {
  const check = await fetchVerifiedName(row.type, row.link);
  const now = nowIso();
  // If the link's own wording identifies it as a Community,
  // remove it from pending/approved automatically. (Today a
  // Community page carries the same wording as a group page,
  // so this only fires if that wording ever distinguishes it;
  // the admin check remains the real guard.)
  if (row.type === "whatsapp_group" && check.ok
      && /community/i.test(check.description || "")
      && ["pending", "approved"].includes(row.status)) {
    await run(env,
      `UPDATE community_submissions
          SET status = 'removed', last_checked_at = ?,
              last_check_ok = 0
        WHERE id = ?`, now, row.id);
    await logSecurityEvent(env, "community_link_removed",
      `${row.type} ${row.link} identified as a WhatsApp `
      + "Community link; removed automatically", "", row.user_id);
    const fresh = await first(env,
      "SELECT * FROM community_submissions WHERE id = ?", row.id);
    return { row: fresh, checkOk: false, removed: true,
      nameChanged: false, newName: "" };
  }
  let removed = false;
  let nameChanged = false;
  if (check.ok && row.status === "approved" && row.verified_name
      && !sameName(check.name, row.verified_name)) {
    nameChanged = true;
    removed = true;
    await run(env,
      `UPDATE community_submissions
          SET status = 'removed', last_checked_at = ?, last_check_ok = 0
        WHERE id = ?`,
      now, row.id);
    await logSecurityEvent(env, "community_name_changed_removed",
      `${row.type} ${row.link} name changed `
      + `"${row.verified_name}" -> "${check.name}"; removed, `
      + "resubmit for approval"
      + (actorEmail ? ` (recheck by ${actorEmail})` : " (lazy recheck)"),
      "", row.user_id);
  } else if (check.ok) {
    await run(env,
      `UPDATE community_submissions
         SET verified_name = ?, fail_count = 0,
             last_checked_at = ?, last_check_ok = 1
       WHERE id = ?`,
      check.name, now, row.id);
  } else {
    const failCount = Number(row.fail_count || 0) + 1;
    removed = failCount >= 2 && ["pending", "approved"].includes(row.status);
    await run(env,
      `UPDATE community_submissions
         SET fail_count = ?, last_checked_at = ?, last_check_ok = 0
             ${removed ? ", status = 'removed'" : ""}
       WHERE id = ?`,
      failCount, now, row.id);
    if (removed) {
      await logSecurityEvent(env, "community_auto_removed",
        `${row.type} ${row.link} removed after ${failCount} failed checks`
        + (actorEmail ? ` (recheck by ${actorEmail})` : " (lazy recheck)"),
        "", row.user_id);
    }
  }
  const fresh = await first(env,
    "SELECT * FROM community_submissions WHERE id = ?", row.id);
  return {
    row: fresh,
    checkOk: check.ok && !nameChanged,
    removed, nameChanged,
    newName: nameChanged ? check.name : "",
  };
}

// ---------- Public / user side ----------

async function approvedItems(env, type) {
  const rows = await all(env,
    `SELECT * FROM community_submissions
      WHERE type = ? AND status = 'approved'
      ORDER BY created_at ASC LIMIT 500`, type);
  return rows.map(out);
}

/**
 * GET /api/community?type=whatsapp_group|youtube_channel
 * Public list of approved items plus the section mode. Without a
 * type, both sections are returned. mode "hidden" returns no items;
 * mode "off" still returns approved items (submissions closed) with
 * comingSoon true so the client can show the coming-soon section.
 * Lazily rechecks up to 3 approved items older than 24h (awaited, so
 * a dead link removed by the recheck is already gone from this list).
 */
export async function listCommunity(request, env, url) {
  await ensureCommunityTable(env);
  const rawType = url.searchParams.get("type");
  const type = rawType ? normalizeCommunityType(rawType) : "";
  if (rawType && !type) {
    throw new ApiError(400, "type_invalid",
      "Type must be whatsapp_group or youtube_channel.");
  }
  const modes = await getCommunityModes(env);
  const types = type ? [type] : COMMUNITY_TYPES;

  const staleBefore = new Date(Date.now() - RECHECK_AFTER_MS).toISOString();
  const stale = await all(env,
    `SELECT * FROM community_submissions
      WHERE status = 'approved'
        AND type IN (${types.map(() => "?").join(",")})
        AND (last_checked_at IS NULL OR last_checked_at < ?)
      ORDER BY COALESCE(last_checked_at, created_at) ASC LIMIT ?`,
    ...types, staleBefore, LAZY_RECHECK_MAX);
  for (const row of stale) {
    if (modes[row.type] === "hidden") continue;
    await recheckRow(env, row);
  }

  const sections = {};
  for (const t of types) {
    sections[t] = {
      type: t,
      mode: modes[t],
      comingSoon: modes[t] === "off",
      items: modes[t] === "hidden" ? [] : await approvedItems(env, t),
    };
  }
  if (type) {
    return ok({ ...sections[type], modes });
  }
  return ok({
    modes,
    whatsapp: sections.whatsapp_group,
    youtube: sections.youtube_channel,
    sections,
  });
}

function parseApproxMembers(value) {
  if (value === undefined || value === null || value === "") return null;
  const n = Number(value);
  if (!Number.isFinite(n) || n < 0 || n > 1_000_000_000) {
    throw new ApiError(400, "members_invalid",
      "Approximate members must be a number, like 250. "
      + "Leave it empty if you do not know.");
  }
  return Math.round(n);
}

/**
 * POST /api/community — approved user submits a group/channel.
 * Only while that section's mode is "on"; otherwise 403 coming soon
 * (English + Urdu). Max 3 pending submissions per user.
 */
export async function submitCommunity(request, env, ctx) {
  const { user } = await requireApprovedUser(request, env);
  // Approval-request block: plain English + Urdu rejection, before
  // rate limiting so a blocked user hears this message, not 429.
  await assertApprovalRequestsAllowed(env, user);
  if (!(await isAdminTaggedUser(env, user.id))) {
    await assertExtraControlOpen(env, "communitySubmissionsOpen");
  }
  await ensureCommunityTable(env);
  await rateLimit(env, `community-submit:${user.id}`, 10, 3600);
  const body = await readBody(request);
  const type = normalizeCommunityType(pick(body, "type", "kind"));
  if (!type) {
    throw new ApiError(400, "type_invalid",
      "Choose WhatsApp group or YouTube channel first.");
  }
  const modes = await getCommunityModes(env);
  if (modes[type] !== "on"
      && !(await isAdminTaggedUser(env, user.id))) {
    throw new ApiError(403, "community_coming_soon", COMING_SOON_MESSAGE,
      { mode: modes[type], type });
  }
  const link = validateCommunityLink(type,
    pick(body, "link", "url", "inviteLink", "channelLink"));
  const submittedName = cleanString(
    pick(body, "submittedName", "submitted_name", "name", "title"), 200);
  const description = cleanString(pick(body, "description", "about"), 500);
  const approxMembers = parseApproxMembers(
    pick(body, "approxMembers", "approx_members", "members"));

  const pending = await first(env,
    `SELECT COUNT(*) AS n FROM community_submissions
      WHERE user_id = ? AND status = 'pending'`, user.id);
  if ((pending?.n || 0) >= MAX_PENDING_PER_USER) {
    throw new ApiError(409, "too_many_pending",
      `You already have ${MAX_PENDING_PER_USER} submissions waiting for `
      + "approval. Please wait for the admin to check them first.");
  }
  const duplicate = await first(env,
    `SELECT id, status FROM community_submissions
      WHERE link = ? AND status IN ('pending', 'approved') LIMIT 1`, link);
  if (duplicate) {
    throw new ApiError(409, "already_submitted",
      duplicate.status === "approved"
        ? "This link is already in the list."
        : "This link was already submitted and is waiting for approval.");
  }

  // Learn the real name from the link itself. Failure is not fatal:
  // verified_name stays empty and the response carries a warning so
  // the client can tell the user the name could not be checked.
  // Submitter must confirm it is a group, not a Community:
  // the two invite links cannot be told apart from the link
  // itself (same host, same shape, same public page wording).
  if (type === "whatsapp_group"
      && pick(body, "confirmGroup", "confirm_group") !== true) {
    throw new ApiError(400, "confirm_group_required",
      "Please confirm this is a WhatsApp group link, not a "
      + "WhatsApp Community link. Community links cannot be "
      + "added here; only group invite links. "
      + "براہ کرم تصدیق کریں کہ یہ WhatsApp گروپ کا لنک ہے، "
      + "Community کا نہیں۔ یہاں صرف گروپ کا لنک شامل ہو سکتا ہے۔");
  }
  const check = await fetchVerifiedName(type, link);
  // If the link's own public wording ever identifies it as a
  // Community, refuse it outright.
  if (type === "whatsapp_group" && check.ok
      && /community/i.test(check.description || "")) {
    throw new ApiError(400, "link_is_community",
      "This is a WhatsApp Community link, not a group link. "
      + "Community links cannot be added here. Open your group, "
      + "tap Invite link, and paste that group link. "
      + "یہ WhatsApp Community کا لنک ہے، گروپ کا نہیں۔ یہاں صرف "
      + "گروپ کا لنک دیں۔");
  }
  if (!submittedName && !check.ok) {
    throw new ApiError(400, "name_required",
      type === "youtube_channel"
        ? "We could not read the channel name from this link. "
          + "Check the link, or write the channel name in the "
          + "optional name field and send again."
        : "Write the group name. We could not read it from the link.");
  }
  // YouTube form is link-only: description comes from the link
  // itself when the submitter left it empty.
  const finalDescription = description
    || (type === "youtube_channel" && check.ok
      ? (check.description || "") : "");
  const now = nowIso();
  const id = crypto.randomUUID();
  await run(env,
    `INSERT INTO community_submissions
       (id, type, submitted_name, verified_name, link, description,
        approx_members, members_as_of, status, user_id, created_at,
        fail_count, last_checked_at, last_check_ok)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'pending', ?, ?, 0, ?, ?)`,
    id, type, submittedName, check.ok ? check.name : "", link,
    finalDescription,
    approxMembers, approxMembers === null ? null : now,
    user.id, now, now, check.ok ? 1 : 0);
  await logSecurityEvent(env, "community_submitted",
    `${type} ${link} by ${user.email}`, clientIp(request), user.id);
  await schedulePush(ctx, notifyAdminApproval(env, {
    permissionKey: "communityModeration",
    title: type === "youtube_channel"
      ? "YouTube channel waiting for approval"
      : "WhatsApp group waiting for approval",
    message: `${user.name || "A member"} submitted `
      + `${check.ok ? check.name : (submittedName || "a link")} `
      + "for approval.",
    target: "community-approvals",
  }));
  const row = await first(env,
    "SELECT * FROM community_submissions WHERE id = ?", id);
  return ok({
    submission: out(row),
    verified: check.ok,
    warning: !check.ok,
    warningMessage: check.ok ? "" :
      "We could not read the name from this link, so it is saved "
      + "without a verified name. The admin will check the link. "
      + "اس لنک سے نام نہیں پڑھا جا سکا، اس لیے تصدیق شدہ نام کے بغیر محفوظ ہوا ہے۔ منتظم لنک کی جانچ کرے گا۔",
    message: "Submitted. It will appear in the list after the admin "
      + "approves it. جمع ہو گیا ہے۔ منتظم کی منظوری کے بعد فہرست میں نظر آئے گا۔",
  }, 201);
}

/** GET /api/me/community — the user's own submissions and statuses. */
export async function myCommunity(request, env) {
  const { user } = await requireApprovedUser(request, env);
  await ensureCommunityTable(env);
  const rows = await all(env,
    `SELECT * FROM community_submissions WHERE user_id = ?
      ORDER BY created_at DESC LIMIT 100`, user.id);
  return ok({
    submissions: rows.map(out),
    // Submit form shows the notice + disables sending when true.
    approvalBlocked: await approvalBlockedFor(env, user.id),
    modes: await getCommunityModes(env),
    pendingCount: rows.filter((r) => r.status === "pending").length,
    maxPending: MAX_PENDING_PER_USER,
  });
}

// ---------- Admin side (communityModeration right; owner always) ----------

const ADMIN_STATUSES = ["pending", "approved", "rejected", "removed", "all"];

/**
 * GET /api/admin/community?status=pending&type=whatsapp_group
 * Default status pending (the approvals queue). Submitter email and
 * phone are masked unless the admin holds viewEmail / viewPhone.
 */
export async function adminListCommunity(request, env, url) {
  const admin = await requirePermission(request, env, "communityModeration");
  await ensureCommunityTable(env);
  // The join below names users.approval_requests_blocked.
  await ensureUsersApprovalBlockedColumn(env);
  await ensurePresenceColumns(env);
  const status = cleanString(url.searchParams.get("status") || "pending", 20)
    .toLowerCase();
  if (!ADMIN_STATUSES.includes(status)) {
    throw new ApiError(400, "status_invalid",
      "Status must be pending, approved, rejected, removed or all.");
  }
  const rawType = url.searchParams.get("type");
  const type = rawType ? normalizeCommunityType(rawType) : "";
  if (rawType && !type) {
    throw new ApiError(400, "type_invalid",
      "Type must be whatsapp_group or youtube_channel.");
  }
  const where = [];
  const params = [];
  if (status !== "all") { where.push("c.status = ?"); params.push(status); }
  if (type) { where.push("c.type = ?"); params.push(type); }
  const rows = await all(env,
    `SELECT c.*, u.name AS submitter_name, u.email AS submitter_email,
            u.whatsapp AS submitter_whatsapp,
            u.last_country AS submitter_last_country,
            u.last_seen_at AS submitter_last_seen_at,
            u.presence_visibility AS submitter_presence_visibility,
            u.presence_state AS submitter_presence_state,
            u.approval_requests_blocked AS submitter_approval_blocked
       FROM community_submissions c
       LEFT JOIN users u ON u.id = c.user_id
      ${where.length ? `WHERE ${where.join(" AND ")}` : ""}
      ORDER BY c.created_at ASC LIMIT 500`, ...params);
  const counts = await pendingCommunityCounts(env);
  return ok({
    submissions: rows.map((r) => {
      const masked = maskUserContact({
        ...out(r),
        submitterName: r.submitter_name || "",
        email: r.submitter_email || "",
        whatsapp: r.submitter_whatsapp || "",
        phone: r.submitter_whatsapp || "",
        // Submitter's approval-request block state, so the
        // moderation item can show Block/Unblock approval requests.
        presence: presenceOut({
          last_seen_at: r.submitter_last_seen_at,
          presence_visibility: r.submitter_presence_visibility,
          presence_state: r.submitter_presence_state,
        }, "admin"),
        submitterApprovalBlocked: Boolean(r.submitter_approval_blocked),
        approvalBlocked: Boolean(r.submitter_approval_blocked),
        // Submitter country (not masked; country only, see country.js).
        ...countryFields(resolveCountry({
          connectionCode: r.submitter_last_country,
          whatsapp: r.submitter_whatsapp || "",
        }), "submitter"),
      }, admin);
      // Aliases the native Admin detail reads; copied from the
      // already-masked values so contact privacy still holds.
      masked.submitterEmail = masked.email;
      masked.submitterWhatsapp = masked.whatsapp;
      return masked;
    }),
    status,
    type: type || "all",
    modes: await getCommunityModes(env),
    pendingWhatsapp: counts.whatsapp_group,
    pendingYoutube: counts.youtube_channel,
    pendingTotal: counts.total,
  });
}

async function loadSubmission(env, id) {
  await ensureCommunityTable(env);
  const row = await first(env,
    "SELECT * FROM community_submissions WHERE id = ?", id);
  if (!row) {
    throw new ApiError(404, "not_found", "This submission was not found.");
  }
  return row;
}

async function adminDecide(request, env, id, action, ctx) {
  const admin = await requirePermission(request, env, "communityModeration");
  const row = await loadSubmission(env, id);
  const next = { approve: "approved", reject: "rejected", remove: "removed" }[action];
  if (row.status === next) {
    throw new ApiError(409, "already_decided",
      `This submission is already ${next}.`);
  }
  if (action === "reject" && row.status === "removed") {
    throw new ApiError(409, "already_decided",
      "This submission was already removed.");
  }
  const now = nowIso();
  await run(env,
    `UPDATE community_submissions
        SET status = ?, reviewed_by = ?, reviewed_at = ?
            ${action === "approve" ? ", fail_count = 0" : ""}
      WHERE id = ?`,
    next, admin.email, now, id);
  await logSecurityEvent(env, `community_${next}`,
    `${row.type} ${row.link} by ${admin.email}`,
    clientIp(request), row.user_id);
  await alertOwnerOfAdminAction(env, admin,
    `${next} a community submission: ${row.verified_name || row.submitted_name || row.link}`);
  if (action === "approve" || action === "reject") {
    const label = row.verified_name || row.submitted_name || row.link;
    await schedulePush(ctx, notifyUserApproval(env, {
      userId: row.user_id,
      title: action === "approve"
        ? "Submission approved" : "Submission rejected",
      message: action === "approve"
        ? `${label} is approved and now shows in the list.`
        : `${label} was rejected and will not be shown.`,
      target: "community",
    }));
  }
  const fresh = await first(env,
    "SELECT * FROM community_submissions WHERE id = ?", id);
  const label = row.verified_name || row.submitted_name || row.link;
  const messages = {
    approve: `Approved: ${label}. It now shows in the public list.`,
    reject: `Rejected: ${label}. It will not be shown.`,
    remove: `Removed: ${label}. It no longer shows in the public list.`,
  };
  return ok({ submission: out(fresh), message: messages[action] });
}
export function adminApproveCommunity(request, env, id, ctx) {
  return adminDecide(request, env, id, "approve", ctx);
}
export function adminRejectCommunity(request, env, id, ctx) {
  return adminDecide(request, env, id, "reject", ctx);
}
export function adminRemoveCommunity(request, env, id, ctx) {
  return adminDecide(request, env, id, "remove", ctx);
}

/**
 * PATCH /api/admin/community/:id/members { approxMembers }
 * Sets/clears the approximate member/subscriber count shown with the
 * item; members_as_of records when the number was set.
 */
export async function adminSetCommunityMembers(request, env, id) {
  const admin = await requirePermission(request, env, "communityModeration");
  const row = await loadSubmission(env, id);
  const body = await readBody(request);
  const value = body.approxMembers !== undefined ? body.approxMembers
    : body.approx_members !== undefined ? body.approx_members
    : body.members;
  if (value === undefined) {
    throw new ApiError(400, "members_required",
      "Send approxMembers, or null to clear the count.");
  }
  const approxMembers = parseApproxMembers(value);
  await run(env,
    `UPDATE community_submissions
        SET approx_members = ?, members_as_of = ? WHERE id = ?`,
    approxMembers, approxMembers === null ? null : nowIso(), id);
  await logSecurityEvent(env, "community_members_set",
    `${row.type} ${row.link} members=${approxMembers ?? "cleared"} `
    + `by ${admin.email}`, clientIp(request), row.user_id);
  const fresh = await first(env,
    "SELECT * FROM community_submissions WHERE id = ?", id);
  return ok({
    submission: out(fresh),
    message: approxMembers === null
      ? "Member count cleared."
      : `Approximate members saved: ${approxMembers}.`,
  });
}

/**
 * POST /api/admin/community/:id/recheck — fetch the link again now.
 * Success updates the verified name and resets fail_count, unless an
 * approved item's name has changed, which removes it at once for
 * resubmission; failure increments fail_count, and 2 fails remove
 * the item (logged).
 */
export async function adminRecheckCommunity(request, env, id) {
  const admin = await requirePermission(request, env, "communityModeration");
  await rateLimit(env, `community-recheck:${admin.id}`, 60, 3600);
  const row = await loadSubmission(env, id);
  const { row: fresh, checkOk, removed, nameChanged, newName } =
    await recheckRow(env, row, admin.email);
  await logSecurityEvent(env, "community_rechecked",
    `${row.type} ${row.link} ok=${checkOk ? 1 : 0} by ${admin.email}`,
    clientIp(request), row.user_id);
  return ok({
    submission: out(fresh),
    checkOk,
    removed,
    nameChanged,
    newName,
    message: nameChanged
      ? `The name has changed from "${row.verified_name}" to `
        + `"${newName}", so this item has been removed. It must be `
        + "submitted again and approved under the new name."
      : checkOk
        ? `Link checked. Verified name: ${fresh.verified_name}.`
        : removed
          ? "The link failed again, so this item has been removed from the list."
          : "The link could not be checked this time. "
            + "One more failed check will remove it.",
  });
}

/** Pending counts by type for admin stats / approvals hub. */
export async function pendingCommunityCounts(env) {
  try {
    await ensureCommunityTable(env);
    const rows = await all(env,
      `SELECT type, COUNT(*) AS n FROM community_submissions
        WHERE status = 'pending' GROUP BY type`);
    const counts = { whatsapp_group: 0, youtube_channel: 0, total: 0 };
    for (const r of rows) {
      if (r.type in counts) counts[r.type] = r.n;
      counts.total += r.n;
    }
    return counts;
  } catch {
    return { whatsapp_group: 0, youtube_channel: 0, total: 0 };
  }
}
