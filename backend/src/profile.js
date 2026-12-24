// Member profile (2026-12-17, approval flow added same release):
// qualification, about me, hobbies, city, date of birth, gender and
// full name, each shareable field with the member's own
// public/private choice. Registration is unchanged; the profile is
// filled in later from "My profile" on Home.
//
// Profile approval rule: edits to name / gender / qualification /
// about me / hobbies / date of birth / city do NOT apply and are NOT
// public until an admin approves them. One bundled pending request
// per member (profile_change_requests, changes JSON
// {field: {old, new}}); submitting again replaces the submitted
// fields in that same request. Approve applies every field at once,
// reject applies none. Two exceptions apply immediately:
//  - public/private visibility choices (privacy: making a field
//    private must never wait for approval), and
//  - the first-ever gender (registration / one-time gender gate),
//    which is not a change.
// Old pending name_change_requests are migrated into the bundled
// request on read (see migrateLegacyNameChanges); the old
// /api/me/name-change endpoint now creates/updates the name field of
// the same bundle (namechange.js).
//
// Privacy rules:
//  - Email and WhatsApp are NEVER public. They have no toggle and are
//    never included in the other-member profile response.
//  - Defaults: qualification / about me / hobbies / city public
//    (shown only when filled), date of birth and gender private. The
//    member can change every one of those choices; the admin team
//    sees all fields in BCW Admin regardless of the choice.
//  - The public city is only the city the member wrote themself
//    (users.user_city), never the GPS or connection city.
import {
  ApiError, ok, readBody, nowIso, pakistanDate,
  correctWhatsapp, isValidWhatsapp, normalizeWhatsapp,
} from "./util.js";
import {
  validateGmailAddress, assertEmailAvailable,
  approveProfileEmailChange,
} from "./accounts.js";
import {
  all, first, run, publicUser, getUserById, rateLimit,
  refreshSearchText, ensureUsersProfileColumns, parseProfileVisibility,
  PROFILE_VISIBILITY_KEYS, normalizeGender, logSecurityEvent,
  PROFILE_JSON_FIELDS, PROFILE_JSON_TEXT_FIELDS, PROFILE_YES_NO_FIELDS,
  PROFILE_YES_NO_VALUES, parseProfileFields, stringifyProfileFields,
  approvalBlockedFor, APPROVAL_BLOCKED_MESSAGE,
} from "./db.js";
import { requireApprovedUser } from "./auth.js";
import { requirePermission, hasPermission, maskUserContact, recognizedAdminForUser, adminTagForUser, adminRoleForUser, tagLabelForRole } from "./admin.js";
import { resolveCountry, countryFields } from "./country.js";
import {
  presenceOut, ensurePresenceColumns, isPresenceVisibility,
  setUserPresenceVisibility,
} from "./presence.js";
import {
  notifyAdminApproval, notifyUserApproval, schedulePush,
  getPushPreferences, setPushPreferences,
} from "./push.js";
import { assertExtraControlOpen } from "./extracontrols.js";

export const QUALIFICATION_MAX = 120;
export const ABOUT_ME_MAX = 500;
export const HOBBIES_MAX = 300;
export const CITY_MAX = 100;
export const PROFILE_TEXT_MAX = {
  occupation: 120, country: 100, languages: 200,
  favouriteBook: 200, favouriteMusic: 200, favouriteFood: 200,
  favouriteSport: 200, interests: 300, skills: 300,
};
export const PROFILE_FIELD_LABELS = {
  occupation: "Occupation", country: "Country",
  languages: "Languages", favouriteBook: "Favourite book",
  favouriteMusic: "Favourite music", favouriteFood: "Favourite food",
  favouriteSport: "Favourite sport", interests: "Interests",
  skills: "Skills", isStudent: "Student", isEmployed: "Employed",
  availableToHelp: "Available to help others",
  interestedInVoiceChatRooms: "Interested in voice chat rooms",
};
export const NAME_MAX = 80;

// Bundled-approval fields, in display order, with the users column
// each one writes on approval.
export const PROFILE_CHANGE_FIELDS = [
  // Name, Gmail and WhatsApp are ordinary fields of this one
  // bundled approval (owner order 2026-12-24). No separate
  // name-change feature or section exists any more. Gmail is
  // special only at the end: approval sends a verification
  // code to the new Gmail and the address changes only when
  // the member enters that code.
  "name", "email", "whatsapp",
  "gender", "qualification", "aboutMe", "hobbies",
  ...PROFILE_JSON_FIELDS,
  "dateOfBirth", "city",
];
const FIELD_COLUMNS = {
  name: "name",
  whatsapp: "whatsapp",
  gender: "gender",
  qualification: "qualification",
  aboutMe: "about_me",
  hobbies: "hobbies",
  dateOfBirth: "date_of_birth",
  city: "user_city",
};

/** Current (approved) profile values, all as strings. */
export function currentProfileValues(user) {
  return {
    name: user.name || "",
    email: user.email || "",
    whatsapp: user.whatsapp || "",
    gender: user.gender || "",
    qualification: user.qualification || "",
    aboutMe: user.about_me || "",
    hobbies: user.hobbies || "",
    ...parseProfileFields(user.profile_fields),
    dateOfBirth: user.date_of_birth || "",
    city: user.user_city || "",
  };
}

/** Own profile: everything, including the private contact fields. */
function myProfileOut(user, pendingRequest = null, adminTag = false,
    publicChatNotifications = true) {
  const visibility = parseProfileVisibility(user.profile_visibility);
  return {
    id: user.id,
    name: user.name,
    // Shown to the member themself only; never public, no toggle.
    email: user.email,
    whatsapp: user.whatsapp,
    gender: user.gender || "",
    city: user.user_city || "",
    qualification: user.qualification || "",
    aboutMe: user.about_me || "",
    hobbies: user.hobbies || "",
    ...parseProfileFields(user.profile_fields),
    dateOfBirth: user.date_of_birth || "",
    visibility,
    profileVisibility: visibility,
    // Tag shows the actual role: Owner for owner, Admin for team.
    adminTag: Boolean(adminTag),
    adminRole: adminTag === "owner" || adminTag === "admin"
      ? adminTag : (adminTag ? "admin" : null),
    adminTagLabel: tagLabelForRole(
      adminTag === "owner" || adminTag === "admin" ? adminTag
        : (adminTag ? "admin" : null)),
    // Own presence + visibility choice (everyone|admins|nobody).
    presence: presenceOut(user, "self"),
    presenceVisibility: presenceOut(user, "self").visibility,
    publicChatNotifications: Boolean(publicChatNotifications),
    // Bundled changes waiting for admin approval, or null. The
    // fields above are the current approved values, not these.
    pendingRequest,
  };
}

/**
 * What another approved member may see: the name always, plus only
 * the fields the member marked public AND actually filled in.
 * Never email or WhatsApp. Pending (unapproved) values never show.
 */
function publicProfileOut(user, adminTag = false) {
  const visibility = parseProfileVisibility(user.profile_visibility);
  const out = { id: user.id, name: user.name, isSelf: false,
    adminTag: Boolean(adminTag),
    adminRole: adminTag === "owner" || adminTag === "admin"
      ? adminTag : (adminTag ? "admin" : null),
    adminTagLabel: tagLabelForRole(
      adminTag === "owner" || adminTag === "admin" ? adminTag
        : (adminTag ? "admin" : null)),
    // Presence under the member's own choice: hidden (visible:
    // false, no last-seen) when they chose admins or nobody.
    presence: presenceOut(user, "public") };
  const fields = {
    qualification: user.qualification || "",
    aboutMe: user.about_me || "",
    hobbies: user.hobbies || "",
    ...parseProfileFields(user.profile_fields),
    dateOfBirth: user.date_of_birth || "",
    city: user.user_city || "",
    gender: user.gender || "",
  };
  for (const key of PROFILE_VISIBILITY_KEYS) {
    const value = String(fields[key] ?? "").trim();
    // "Prefer not to say" is an answer for the member/admin, never
    // something other members are shown.
    if (visibility[key] === "public" && value
        && value !== "prefer_not_to_say") {
      out[key] = fields[key];
    }
  }
  return out;
}

async function freshUser(env, userId) {
  await ensureUsersProfileColumns(env);
  await ensurePresenceColumns(env);
  return (await getUserById(env, userId)) || null;
}

// ---------- Bundled profile change requests ----------

let profileChangeTableReady = false;
export async function ensureProfileChangeTable(env) {
  if (profileChangeTableReady) return;
  await run(env, `CREATE TABLE IF NOT EXISTS profile_change_requests (
    id TEXT PRIMARY KEY,
    user_id TEXT NOT NULL,
    changes TEXT NOT NULL DEFAULT '{}',
    status TEXT NOT NULL DEFAULT 'pending'
      CHECK (status IN ('pending', 'approved', 'rejected')),
    created_at TEXT NOT NULL,
    updated_at TEXT,
    decided_at TEXT,
    decided_by TEXT
  )`);
  await run(env, "CREATE INDEX IF NOT EXISTS idx_profile_change_status "
    + "ON profile_change_requests (status, created_at)");
  // One bundled pending request per member, enforced by the database.
  await run(env, "CREATE UNIQUE INDEX IF NOT EXISTS "
    + "idx_profile_change_one_pending "
    + "ON profile_change_requests (user_id) WHERE status = 'pending'");
  profileChangeTableReady = true;
}

/** Stored changes JSON -> {field: {old, new}} with known fields only. */
export function parseProfileChanges(raw) {
  let saved = raw;
  if (typeof raw === "string") {
    try { saved = JSON.parse(raw); } catch { saved = null; }
  }
  const out = {};
  if (saved && typeof saved === "object" && !Array.isArray(saved)) {
    for (const field of PROFILE_CHANGE_FIELDS) {
      const entry = saved[field];
      if (entry && typeof entry === "object"
          && entry.new !== undefined && entry.new !== null) {
        out[field] = {
          old: String(entry.old ?? ""),
          new: String(entry.new),
        };
      }
    }
  }
  return out;
}

function pendingOut(row) {
  if (!row) return null;
  return {
    id: row.id,
    userId: row.user_id,
    status: row.status,
    changes: parseProfileChanges(row.changes),
    createdAt: row.created_at,
    updatedAt: row.updated_at || row.created_at,
    decidedAt: row.decided_at || null,
  };
}

async function rawPendingRow(env, userId) {
  await ensureProfileChangeTable(env);
  return first(env,
    "SELECT * FROM profile_change_requests "
    + "WHERE user_id = ? AND status = 'pending'", userId);
}

/**
 * Migrate old pending name_change_requests into the bundled profile
 * request (merge the name into any bundle already waiting, newest
 * name wins), then remove the migrated legacy row. Decided legacy
 * rows stay as history. Runs on read paths; after migration there
 * are no pending legacy rows left, so this is one cheap SELECT.
 */
export async function migrateLegacyNameChanges(env, onlyUserId = null) {
  await ensureProfileChangeTable(env);
  // The legacy table may not exist on a fresh database yet.
  await run(env, `CREATE TABLE IF NOT EXISTS name_change_requests (
    id TEXT PRIMARY KEY,
    user_id TEXT NOT NULL,
    old_name TEXT NOT NULL,
    new_name TEXT NOT NULL,
    status TEXT NOT NULL DEFAULT 'pending'
      CHECK (status IN ('pending', 'approved', 'rejected')),
    created_at TEXT NOT NULL,
    decided_at TEXT,
    decided_by TEXT
  )`);
  const rows = onlyUserId
    ? await all(env,
        `SELECT r.*, u.name AS current_name
         FROM name_change_requests r JOIN users u ON u.id = r.user_id
         WHERE r.status = 'pending' AND r.user_id = ?
         ORDER BY r.created_at ASC`, onlyUserId)
    : await all(env,
        `SELECT r.*, u.name AS current_name
         FROM name_change_requests r JOIN users u ON u.id = r.user_id
         WHERE r.status = 'pending' ORDER BY r.created_at ASC LIMIT 500`);
  for (const legacy of rows) {
    const pending = await rawPendingRow(env, legacy.user_id);
    const changes = pending ? parseProfileChanges(pending.changes) : {};
    const bundleAt = pending
      ? (pending.updated_at || pending.created_at) : "";
    // Keep whichever name request was submitted later.
    if (!changes.name || legacy.created_at >= bundleAt) {
      if (legacy.new_name === legacy.current_name) {
        delete changes.name;
      } else {
        changes.name = { old: legacy.current_name, new: legacy.new_name };
      }
    }
    const now = nowIso();
    if (Object.keys(changes).length === 0) {
      if (pending) {
        await run(env,
          "DELETE FROM profile_change_requests WHERE id = ?", pending.id);
      }
    } else if (pending) {
      await run(env,
        "UPDATE profile_change_requests SET changes = ?, updated_at = ? "
        + "WHERE id = ?",
        JSON.stringify(changes), now, pending.id);
    } else {
      try {
        await run(env,
          "INSERT INTO profile_change_requests (id, user_id, changes, "
          + "status, created_at, updated_at) "
          + "VALUES (?, ?, ?, 'pending', ?, ?)",
          crypto.randomUUID(), legacy.user_id, JSON.stringify(changes),
          legacy.created_at, now);
      } catch (err) {
        // Another isolate created the bundle first; merge into it.
        if (!/unique|constraint/i.test(String(err?.message || err))) throw err;
        const raced = await rawPendingRow(env, legacy.user_id);
        if (raced) {
          const merged = { ...changes, ...parseProfileChanges(raced.changes) };
          if (changes.name) merged.name = changes.name;
          await run(env,
            "UPDATE profile_change_requests SET changes = ?, "
            + "updated_at = ? WHERE id = ?",
            JSON.stringify(merged), now, raced.id);
        }
      }
    }
    await run(env, "DELETE FROM name_change_requests WHERE id = ?",
      legacy.id);
  }
}

/** The member's bundled pending request (migrating legacy first). */
export async function pendingProfileRequest(env, userId) {
  await migrateLegacyNameChanges(env, userId);
  return pendingOut(await rawPendingRow(env, userId));
}

/**
 * Create or update the member's one bundled pending request.
 * `submitted` holds only the fields present in this submission
 * ({field: newValue}); fields not submitted keep any pending entry
 * they already had (so the separate name-change send and the My
 * profile send update the same bundle without wiping each other),
 * while a submitted field replaces its pending entry, and a field
 * submitted back at its current value is withdrawn. Returns
 * { request, withdrew } — request is null when nothing is waiting.
 */
export async function submitProfileChanges(env, user, submitted, ctx) {
  await ensureUsersProfileColumns(env);
  await migrateLegacyNameChanges(env, user.id);
  const current = currentProfileValues(
    (await getUserById(env, user.id)) || user);
  for (let attempt = 0; attempt < 2; attempt++) {
    const pending = await rawPendingRow(env, user.id);
    const changes = pending ? parseProfileChanges(pending.changes) : {};
    // Refresh stale entries: old is always the current value, and an
    // entry whose new value is already current is no longer a change.
    for (const field of Object.keys(changes)) {
      if (changes[field].new === current[field]) delete changes[field];
      else changes[field] = { old: current[field], new: changes[field].new };
    }
    for (const [field, value] of Object.entries(submitted)) {
      if (!PROFILE_CHANGE_FIELDS.includes(field)) continue;
      const next = String(value ?? "");
      if (next === current[field]) delete changes[field];
      else changes[field] = { old: current[field], new: next };
    }
    const now = nowIso();
    if (Object.keys(changes).length === 0) {
      if (pending) {
        await run(env,
          "DELETE FROM profile_change_requests WHERE id = ?", pending.id);
      }
      return { request: null, withdrew: Boolean(pending) };
    }
    if (pending) {
      await run(env,
        "UPDATE profile_change_requests SET changes = ?, updated_at = ? "
        + "WHERE id = ? AND status = 'pending'",
        JSON.stringify(changes), now, pending.id);
      // Editing a waiting request still alerts, so a missed
      // first notification is not the end of it.
      await schedulePush(ctx, notifyAdminApproval(env, {
        permissionKey: "profileApprovals",
        title: "Profile approval still waiting",
        message: `${user.name || "A member"} updated profile `
          + "changes that are still waiting for approval.",
        target: "profile-approvals",
      }));
      return {
        request: pendingOut(await rawPendingRow(env, user.id)),
        withdrew: false,
      };
    }
    try {
      const id = crypto.randomUUID();
      await run(env,
        "INSERT INTO profile_change_requests (id, user_id, changes, "
        + "status, created_at, updated_at) "
        + "VALUES (?, ?, ?, 'pending', ?, ?)",
        id, user.id, JSON.stringify(changes), now, now);
      // New bundled request (not an edit of a waiting one): alert
      // admins who can approve. Push is a no-op until FCM is set up.
      await schedulePush(ctx, notifyAdminApproval(env, {
        permissionKey: "profileApprovals",
        title: "Profile approval waiting",
        message: `${user.name || "A member"} sent profile changes `
          + "for approval.",
        target: "profile-approvals",
      }));
      return {
        request: pendingOut(await rawPendingRow(env, user.id)),
        withdrew: false,
      };
    } catch (err) {
      // Lost a race with the one-pending unique index: retry as update.
      if (attempt === 0
          && /unique|constraint/i.test(String(err?.message || err))) {
        continue;
      }
      throw err;
    }
  }
  return { request: pendingOut(await rawPendingRow(env, user.id)),
    withdrew: false };
}

/** Pending bundled requests, total and those containing a name change. */
export async function pendingProfileApprovalCounts(env) {
  try {
    await migrateLegacyNameChanges(env);
    const rows = await all(env,
      "SELECT changes FROM profile_change_requests "
      + "WHERE status = 'pending'");
    return {
      total: rows.length,
      withNameChange: rows.filter(
        (r) => parseProfileChanges(r.changes).name).length,
    };
  } catch {
    return { total: 0, withNameChange: 0 };
  }
}

/**
 * Apply profile values at once (the approve half of the bundled
 * flow). `values` is {field: newValue}. Returns fields applied.
 */
export async function applyProfileValues(env, target, values) {
  await ensureUsersProfileColumns(env);
  const sets = [];
  const params = [];
  const jsonFields = parseProfileFields(target.profile_fields);
  let jsonChanged = false;
  const applied = [];
  for (const field of PROFILE_CHANGE_FIELDS) {
    if (!(field in values)) continue;
    // Gmail never applies here: approval only sends the
    // verification code to the new Gmail; entering the code
    // is what accepts the new address (accounts.js).
    if (field === "email") continue;
    if (PROFILE_JSON_FIELDS.includes(field)) {
      let value = String(values[field] ?? "").trim();
      if (PROFILE_YES_NO_FIELDS.includes(field)
          && value && !PROFILE_YES_NO_VALUES.includes(value)) continue;
      if (PROFILE_TEXT_MAX[field]) {
        value = value.slice(0, PROFILE_TEXT_MAX[field]);
      }
      jsonFields[field] = value;
      jsonChanged = true;
      applied.push(field);
      continue;
    }
    let value = String(values[field] ?? "");
    if (field === "name") value = value.trim().slice(0, NAME_MAX);
    if (field === "gender") value = normalizeGender(value);
    if ((field === "name" && value.length < 2)
        || (field === "gender" && !value)) continue;
    sets.push(`${FIELD_COLUMNS[field]} = ?`);
    params.push(field === "dateOfBirth" && !value ? null : value);
    applied.push(field);
  }
  if (jsonChanged) {
    sets.push("profile_fields = ?");
    params.push(stringifyProfileFields(jsonFields));
  }
  if (sets.length) {
    await run(env,
      `UPDATE users SET ${sets.join(", ")}, updated_at = ? WHERE id = ?`,
      ...params, nowIso(), target.id);
    await refreshSearchText(env, await getUserById(env, target.id));
  }
  return applied;
}

/**
 * Auto-approve a recognized admin's own changes (Admin tag ON only;
 * owner rule 2026-12-18). Merges any bundle already waiting so
 * nothing pending is lost, applies everything at once, clears the
 * bundle, and writes an audit event. Returns applied field names.
 */
export async function autoApproveOwnProfileChanges(env, user, submitted, admin, ctx = null) {
  await migrateLegacyNameChanges(env, user.id);
  const pending = await rawPendingRow(env, user.id);
  const values = {};
  if (pending) {
    for (const [field, entry] of
        Object.entries(parseProfileChanges(pending.changes))) {
      values[field] = entry.new;
    }
  }
  Object.assign(values, submitted);
  const target = (await getUserById(env, user.id)) || user;
  if (values.whatsapp && values.whatsapp !== target.whatsapp) {
    const taken = await first(env,
      "SELECT id FROM users WHERE whatsapp = ? AND id != ?",
      values.whatsapp, user.id);
    if (taken) {
      throw new ApiError(409, "whatsapp_taken",
        "This WhatsApp number is already used by another BCW "
        + "account. Use a different number.");
    }
  }
  const applied = await applyProfileValues(env, target, values);
  if (values.email && values.email !== target.email) {
    // Even for Owner/Admin, the new Gmail is accepted only
    // after its verification code is entered.
    await approveProfileEmailChange(env,
      { email: admin.email, role: admin.role }, target,
      values.email, ctx);
    applied.push("emailCodeSent");
  }
  if (pending) {
    await run(env,
      `UPDATE profile_change_requests SET status = 'approved',
         decided_at = ?, decided_by = ? WHERE id = ?`,
      nowIso(), `auto:${admin.email}`, pending.id);
  }
  await logSecurityEvent(env, "admin_identity_profile_auto_approved",
    `${user.name} (${applied.join(", ") || "none"}) via Admin tag`,
    "", user.id);
  return applied;
}

// ---------- Own profile ----------

export async function myProfile(request, env) {
  const { user } = await requireApprovedUser(request, env);
  const fresh = await freshUser(env, user.id);
  const pendingRequest = await pendingProfileRequest(env, user.id);
  return ok({
    profile: myProfileOut(fresh, pendingRequest,
      await adminRoleForUser(env, user.id),
      (await getPushPreferences(env, "user", user.id, "public"))
        .publicChat),
    user: publicUser(fresh),
    pendingRequest,
    approvalBlocked: await approvalBlockedFor(env, user.id),
  });
}

/** Present text field -> trimmed value, or undefined when absent. */
function textField(body, names, max, label) {
  for (const name of names) {
    if (body[name] !== undefined && body[name] !== null) {
      const value = String(body[name]).trim();
      if (value.length > max) {
        throw new ApiError(400, "profile_field_too_long",
          `${label} is too long. Keep it under ${max} characters.`);
      }
      return value; // empty string clears the field (on approval)
    }
  }
  return undefined;
}

/** Present DOB -> "YYYY-MM-DD" or "" (clear), undefined when absent. */
function dateOfBirthField(body) {
  let raw;
  for (const name of ["dateOfBirth", "date_of_birth", "dob"]) {
    if (body[name] !== undefined && body[name] !== null) {
      raw = String(body[name]).trim();
      break;
    }
  }
  if (raw === undefined) return undefined;
  if (!raw) return ""; // optional: empty clears it (on approval)
  const bad = () => new ApiError(400, "date_of_birth_invalid",
    "Date of birth must be written like 1990-05-17 "
    + "(year, month, day), and must be a real date in the past. "
    + "Leave it empty if you do not want to add it.");
  const m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(raw);
  if (!m) throw bad();
  const year = Number(m[1]), month = Number(m[2]), day = Number(m[3]);
  const date = new Date(Date.UTC(year, month - 1, day));
  if (year < 1900
      || date.getUTCFullYear() !== year
      || date.getUTCMonth() !== month - 1
      || date.getUTCDate() !== day
      || raw >= pakistanDate()) {
    throw bad();
  }
  return raw;
}

function visibilityField(body, currentRaw) {
  const saved = body.visibility !== undefined
    ? body.visibility : body.profileVisibility;
  const out = parseProfileVisibility(currentRaw);
  if (saved === undefined || saved === null) return out;
  if (typeof saved !== "object" || Array.isArray(saved)) {
    throw new ApiError(400, "visibility_invalid",
      "Profile privacy choices could not be read. Please try again.");
  }
  const alias = { about: "aboutMe", about_me: "aboutMe",
    date_of_birth: "dateOfBirth", dob: "dateOfBirth" };
  for (const [key, value] of Object.entries(saved)) {
    const k = alias[key] || key;
    if (!PROFILE_VISIBILITY_KEYS.includes(k)) continue;
    // Accept "public"/"private" and plain true/false (true = public).
    const v = value === true ? "public"
      : value === false ? "private"
      : String(value ?? "").trim().toLowerCase();
    if (v !== "public" && v !== "private") {
      throw new ApiError(400, "visibility_invalid",
        "Each profile field must be public or private.");
    }
    out[k] = v;
  }
  return out;
}

/**
 * Send own profile for approval (PUT or POST). Only the fields
 * present in the body are submitted; they replace those fields in
 * the one bundled pending request and apply only after admin
 * approval. Visibility choices in the same body apply immediately.
 * A first-ever gender also applies immediately (not a change).
 */
export async function saveMyProfile(request, env, ctx) {
  const { user } = await requireApprovedUser(request, env);
  await rateLimit(env, `profile:${user.id}`, 60, 3600);
  const current = await freshUser(env, user.id);
  const body = await readBody(request, 16384);
  const currentValues = currentProfileValues(current);

  const submitted = {};
  const qualification = textField(body, ["qualification"],
    QUALIFICATION_MAX, "Qualification");
  if (qualification !== undefined) submitted.qualification = qualification;
  const aboutMe = textField(body, ["aboutMe", "about_me", "about"],
    ABOUT_ME_MAX, "About me");
  if (aboutMe !== undefined) submitted.aboutMe = aboutMe;
  const hobbies = textField(body, ["hobbies"], HOBBIES_MAX, "Hobbies");
  if (hobbies !== undefined) submitted.hobbies = hobbies;
  for (const field of PROFILE_JSON_TEXT_FIELDS) {
    const value = textField(body, [field], PROFILE_TEXT_MAX[field],
      PROFILE_FIELD_LABELS[field]);
    if (value !== undefined) submitted[field] = value;
  }
  for (const field of PROFILE_YES_NO_FIELDS) {
    if (body[field] === undefined || body[field] === null) continue;
    const raw = String(body[field]).trim().toLowerCase()
      .replace(/[\s-]+/g, "_");
    const value = raw === "true" ? "yes" : raw === "false" ? "no" : raw;
    if (value && !PROFILE_YES_NO_VALUES.includes(value)) {
      throw new ApiError(400, "profile_yes_no_invalid",
        `${PROFILE_FIELD_LABELS[field]} must be Yes, No or `
        + "Prefer not to say.");
    }
    submitted[field] = value; // empty clears the answer, on approval
  }
  const city = textField(body, ["city", "userCity", "user_city"],
    CITY_MAX, "City");
  if (city !== undefined) submitted.city = city;
  const dateOfBirth = dateOfBirthField(body);
  if (dateOfBirth !== undefined) submitted.dateOfBirth = dateOfBirth;

  // Name is part of the same bundled request when sent here; the
  // separate POST /api/me/name-change updates the same bundle.
  const name = textField(body, ["name", "newName"], NAME_MAX, "Name");
  if (name !== undefined) {
    if (name.length < 2) {
      throw new ApiError(400, "name_required",
        "Write your full name first.");
    }
    submitted.name = name;
  }

  // Gmail + WhatsApp: same bundled approval. Both are needed
  // for login / verification code / password help, so neither
  // can be cleared to empty.
  const emailInput = textField(body, ["email", "newEmail"], 254,
    "Gmail");
  if (emailInput !== undefined) {
    if (!emailInput) {
      throw new ApiError(400, "email_required",
        "Write your Gmail address. It cannot be left empty, "
        + "because your verification code and password help "
        + "need it.");
    }
    const email = validateGmailAddress(emailInput);
    if (email !== currentValues.email) {
      await assertEmailAvailable(env, email, user.id);
    }
    submitted.email = email;
  }
  const whatsappInput = textField(body,
    ["whatsapp", "whatsApp", "phone"], 32, "WhatsApp number");
  if (whatsappInput !== undefined) {
    if (!whatsappInput) {
      throw new ApiError(400, "whatsapp_required",
        "Write your real WhatsApp number with country code. "
        + "It cannot be left empty, because password help "
        + "may need to contact you on it.");
    }
    const corrected = correctWhatsapp(whatsappInput,
      current.last_country || "");
    const whatsapp = corrected.valid ? corrected.number
      : normalizeWhatsapp(whatsappInput);
    if (!corrected.valid || !isValidWhatsapp(whatsapp)) {
      throw new ApiError(400, "whatsapp_invalid",
        "Enter a valid WhatsApp number with country code, "
        + "for example +92 300 1234567.");
    }
    if (whatsapp !== currentValues.whatsapp) {
      const taken = await first(env,
        "SELECT id FROM users WHERE whatsapp = ? AND id != ?",
        whatsapp, user.id);
      if (taken) {
        throw new ApiError(409, "whatsapp_taken",
          "This WhatsApp number is already used by another "
          + "BCW account. Use a different number.");
      }
    }
    submitted.whatsapp = whatsapp;
  }

  // Gender: an absent/empty value keeps the current one (it is
  // required at registration, so it is never cleared back to empty).
  let initialGender = "";
  if (body.gender !== undefined && body.gender !== null
      && String(body.gender).trim()) {
    const gender = normalizeGender(body.gender);
    if (!gender) {
      throw new ApiError(400, "gender_invalid",
        "Please select your gender: Male, Female or Other.");
    }
    if (!currentValues.gender) initialGender = gender; // first set: now
    else submitted.gender = gender; // a change: needs approval
  }

  const visibility = visibilityField(body, current.profile_visibility);
  // Presence visibility is a privacy choice: applies at once in
  // applyImmediate below, never waits for profile approval.
  const presenceVisibilityInput = body.presenceVisibility !== undefined
    ? body.presenceVisibility : body.presence_visibility;
  const publicChatNotificationsInput =
    body.publicChatNotifications !== undefined
      ? body.publicChatNotifications
      : body.public_chat_notifications;
  if (publicChatNotificationsInput !== undefined
      && typeof publicChatNotificationsInput !== "boolean") {
    throw new ApiError(400, "notification_choice_invalid",
      "Choose On or Off for public chat notifications.");
  }
  if (presenceVisibilityInput !== undefined
      && !isPresenceVisibility(presenceVisibilityInput)) {
    throw new ApiError(400, "presence_visibility_invalid",
      "Choose who can see when you are online: everyone, admins "
      + "or nobody.");
  }
  const hasChanges = Object.entries(submitted)
    .some(([field, value]) => value !== currentValues[field]);

  // Any profile change follows the approval-request block.
  // Visibility (privacy) is saved first either way, so making
  // a field private is never held up by the gate.
  const applyImmediate = async () => {
    await run(env,
      `UPDATE users SET profile_visibility = ?,
         gender = COALESCE(NULLIF(?, ''), gender), updated_at = ?
       WHERE id = ?`,
      JSON.stringify(visibility), initialGender, nowIso(), user.id);
    if (presenceVisibilityInput !== undefined) {
      await setUserPresenceVisibility(env, user.id,
        String(presenceVisibilityInput).trim().toLowerCase());
    }
    if (publicChatNotificationsInput !== undefined) {
      await setPushPreferences(env, "user", user.id, "public",
        { publicChat: publicChatNotificationsInput });
    }
  };
  // Recognized admin (owner-confirmed link + Admin tag ON): own
  // changes apply at once, no self-approval loop, and the
  // approval-request block does not hold them. Tag OFF (ordinary
  // member) means the normal approval flow below, unchanged.
  const recognizedAdmin = hasChanges
    ? await recognizedAdminForUser(env, current) : null;
  if (hasChanges && !recognizedAdmin) {
    try {
      await assertExtraControlOpen(env, "profileChangeRequestsOpen");
    } catch (err) {
      await applyImmediate();
      throw err;
    }
  }
  if (hasChanges && !recognizedAdmin
      && await approvalBlockedFor(env, user.id)) {
    await applyImmediate();
    throw new ApiError(403, "approval_blocked",
      APPROVAL_BLOCKED_MESSAGE
      + " Your public/private choices were saved.");
  }

  await applyImmediate();
  let pendingRequest = null;
  let withdrew = false;
  if (recognizedAdmin) {
    await autoApproveOwnProfileChanges(env, current, submitted,
      recognizedAdmin, ctx);
  } else {
    ({ request: pendingRequest, withdrew } =
      await submitProfileChanges(env, current, submitted, ctx));
  }
  const fresh = await getUserById(env, user.id);
  if (initialGender) await refreshSearchText(env, fresh);
  const message = recognizedAdmin
    ? "Profile saved. Your changes are showing now. "
      + "پروفائل محفوظ ہو گئی اور تبدیلیاں اب نظر آ رہی ہیں۔"
    : pendingRequest
    ? "Profile sent for approval. Your changes will show only after "
      + "the admin approves them. Your public/private choices are "
      + "saved now. پروفائل منظوری کے لیے بھیج دی گئی ہے۔ تبدیلیاں "
      + "ایڈمن کی منظوری کے بعد نظر آئیں گی۔"
    : withdrew
      ? "Pending profile changes withdrawn. Your profile stays as "
        + "it was, and your public/private choices are saved now."
      : "Profile saved. No changes are waiting for approval. "
        + "Your public/private choices are saved now. "
        + "پروفائل محفوظ ہو گئی۔";
  return ok({
    profile: myProfileOut(fresh, pendingRequest,
      await adminRoleForUser(env, user.id),
      (await getPushPreferences(env, "user", user.id, "public"))
        .publicChat),
    user: publicUser(fresh),
    pendingRequest,
    message,
  });
}

// ---------- Another member's public profile ----------

export async function memberProfile(request, env, userId) {
  const { user } = await requireApprovedUser(request, env);
  const target = await freshUser(env, userId);
  // Only approved members have a public profile; anything else is
  // reported the same as "not found" so account state is not leaked.
  if (!target || target.status !== "approved") {
    throw new ApiError(404, "user_not_found", "Member not found.");
  }
  const profile = publicProfileOut(target,
    await adminRoleForUser(env, target.id));
  profile.isSelf = target.id === user.id;
  // Friend-request state for the profile button (owner order
  // 2026-12-24); never any contact detail.
  try {
    const { relationshipFor } = await import("./personal.js");
    profile.relationship = await relationshipFor(env, user.id, target.id);
  } catch { profile.relationship = { state: "none" }; }
  if (profile.isSelf) profile.presence = presenceOut(target, "self");
  return ok({ profile });
}

// ---------- Admin: profile approvals (approveUsers right) ----------

export async function adminProfileApprovals(request, env) {
  const admin = await requirePermission(request, env, "profileApprovals");
  await ensureUsersProfileColumns(env);
  await ensurePresenceColumns(env);
  await migrateLegacyNameChanges(env);
  const rows = await all(env,
    `SELECT r.*, u.name AS current_name, u.email AS email,
       u.whatsapp AS whatsapp, u.last_country AS last_country,
       u.last_seen_at AS last_seen_at,
       u.presence_visibility AS presence_visibility,
       u.presence_state AS presence_state
     FROM profile_change_requests r JOIN users u ON u.id = r.user_id
     WHERE r.status = 'pending' ORDER BY r.created_at ASC LIMIT 200`);
  return ok({
    // Email/WhatsApp masked unless the admin holds viewEmail/viewPhone.
    requests: rows.map((r) => {
      const out = pendingOut(r);
      // The new Gmail/WhatsApp inside the bundle follow the
      // same contact rights as the current ones, except the
      // Gmail-change right holder may see the new Gmail they
      // are being asked to approve (as in the Gmail queue).
      const perms = {
        email: hasPermission(admin, "viewEmail")
          || hasPermission(admin, "emailChange"),
        whatsapp: hasPermission(admin, "viewPhone"),
      };
      for (const field of ["email", "whatsapp"]) {
        if (out.changes[field] && !perms[field]) {
          out.changes[field] = {
            old: "Hidden (no permission)",
            new: "Hidden (no permission)",
          };
        }
      }
      return maskUserContact({
      ...out,
      name: r.current_name,
      currentName: r.current_name,
      email: r.email,
      whatsapp: r.whatsapp,
      // Country (not masked; computed before masking, country only).
      ...countryFields(resolveCountry({
        connectionCode: r.last_country, whatsapp: r.whatsapp,
      })),
      presence: presenceOut(r, "admin"),
      }, admin);
    }),
    pendingCount: rows.length,
  });
}

async function decideProfileApproval(request, env, id, approve, ctx) {
  const admin = await requirePermission(request, env, "profileApprovals");
  await ensureUsersProfileColumns(env);
  await migrateLegacyNameChanges(env);
  const row = await first(env,
    "SELECT * FROM profile_change_requests WHERE id = ?", id);
  if (!row) {
    throw new ApiError(404, "not_found", "This request was not found.");
  }
  if (row.status !== "pending") {
    throw new ApiError(409, "already_decided",
      "This request was already " + row.status + ".");
  }
  const target = await getUserById(env, row.user_id);
  if (!target) {
    throw new ApiError(404, "user_not_found", "Member not found.");
  }
  const changes = parseProfileChanges(row.changes);
  const now = nowIso();
  if (approve && changes.email
      && changes.email.new !== target.email
      && !hasPermission(admin, "emailChange")) {
    // One bundled request, but approving a Gmail change
    // still needs the separate Gmail-change right. The
    // request stays waiting; nothing is applied.
    throw new ApiError(403, "email_change_right_required",
      "This profile request includes a Gmail change. "
      + "Approving it needs the Gmail change right. Ask the "
      + "Owner, or an admin with that right. The request "
      + "stays waiting and nothing was changed.");
  }
  if (approve && changes.whatsapp
      && changes.whatsapp.new !== target.whatsapp) {
    const taken = await first(env,
      "SELECT id FROM users WHERE whatsapp = ? AND id != ?",
      changes.whatsapp.new, target.id);
    if (taken) {
      throw new ApiError(409, "whatsapp_taken",
        "This WhatsApp number is now used by another BCW "
        + "account, so this request cannot be approved as "
        + "it is. It stays waiting; ask the member to send "
        + "a different number.");
    }
  }
  let emailCodeSent = false;
  if (approve) {
    // Apply every bundled field at once; reject applies
    // none. Gmail is the one exception: approval sends the
    // verification code to the new Gmail, and the address
    // is accepted only when the member enters that code.
    const values = {};
    for (const [field, entry] of Object.entries(changes)) {
      values[field] = entry.new;
    }
    if (values.email && values.email !== target.email) {
      await approveProfileEmailChange(env, admin, target,
        values.email, ctx);
      emailCodeSent = true;
    }
    await applyProfileValues(env, target, values);
  }
  await run(env,
    "UPDATE profile_change_requests SET status = ?, decided_at = ?, "
    + "decided_by = ? WHERE id = ? AND status = 'pending'",
    approve ? "approved" : "rejected", now, admin.email, id);
  const fields = Object.keys(changes).join(", ") || "none";
  await logSecurityEvent(env,
    approve ? "profile_approval_approved" : "profile_approval_rejected",
    `${target.name} (${fields}) by ${admin.email}`, "", row.user_id);
  await schedulePush(ctx, notifyUserApproval(env, {
    userId: row.user_id,
    title: approve ? "Profile approved" : "Profile request rejected",
    message: approve
      ? emailCodeSent
        ? "Your profile changes are approved. A verification "
          + "code was sent to your new Gmail; your Gmail "
          + "changes only after you enter that code."
        : "Your profile changes are approved and now showing."
      : "Your profile request was rejected. Your profile stays "
        + "as it was.",
    target: "profile",
  }));
  return ok({
    message: approve
      ? `Profile approved for ${changes.name ? changes.name.new : target.name}. `
        + (emailCodeSent
          ? "A verification code was sent to the new Gmail; "
            + "the Gmail changes only after the member enters "
            + "that code. Other changes now show."
          : "All the changes now show on the profile.")
      : `Profile request rejected for ${target.name}. `
        + "The profile stays as it was.",
  });
}
export function adminApproveProfileApproval(request, env, id, ctx) {
  return decideProfileApproval(request, env, id, true, ctx);
}
export function adminRejectProfileApproval(request, env, id, ctx) {
  return decideProfileApproval(request, env, id, false, ctx);
}
