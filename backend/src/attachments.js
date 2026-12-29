// Chat attachments (owner order 2026-12-21, held bundle): Attach
// button in Public chat and in the Live Voice Room chat.
// Document, image, video, audio files, and a contact the sender
// personally chooses (only that one chosen contact is sent; the
// app never reads or uploads the address book).
//
// Safety / storage rules, all server-enforced:
// - Feature control per place (owner order 2026-12-22): files
//   in Public chat, files in the Live Voice Room, files in
//   Message Admin team and polls in Public chat each have their
//   own On / Off-coming soon / Hidden state plus tester toggle.
//   They start Off-coming soon; the owner turns each On (or On
//   for testers) from Admin when ready. Owner/Admin-tagged
//   members can always test. Message Admin team files are
//   governed for BOTH members and the Admin team: while that
//   control is Off/Hidden a team admin cannot send files there
//   either (the Owner is never excluded).
// - Only whitelisted file types (document/image/video/audio, and
//   an Android app file .apk as kind "app": never auto-installed,
//   the app shows a clear warning before download, and the same
//   feature control / report / moderation applies. Other
//   programs (exe, ...) are refused. The file
//   header bytes must match the claimed type for the main formats,
//   so a renamed program cannot slip through as a document.
// - One file: up to 10 MB for members, 25 MB for Owner/Admin team.
// - Per member per Pakistan day: 20 files and 50 MB total, so
//   storage cannot be filled by one account. Owner/Admin exempt.
// - Files live in file storage when bound, else in the database
//   (same fallback as voice notes). Deleting the message deletes
//   the file. Attachment bytes are removed after 90 days; the
//   message row stays and says the file has expired.
// - Download needs a signed-in approved account; the file is
//   served with a safe name and a no-sniff header.
// - Reporting/moderation reuse the existing message report and
//   delete paths; the report snapshot names the attachment.
import { ApiError, cleanString, pakistanDate } from "./util.js";
import {
  all, first, run, featureAllowedForUser, getFeatureStates,
  adminTaggedRole, memberFeatureOverride,
} from "./db.js";

export const ATTACH_FEATURE_KEY = "chat-files-public";
export const ATTACH_FEATURE_KEYS = {
  public: "chat-files-public",
  voiceroom: "chat-files-voiceroom",
  adminteam: "chat-files-adminteam",
  polls: "public-chat-polls",
  personal: "chat-files-personal",
  // Files TO the Owner personally (owner order 2026-12-25):
  // separate control, default Off; enforced literally in
  // personal.js (state On, or the Owner himself sending).
  personalOwner: "personal-attach-owner",
};
export const ATTACH_MAX_BYTES = 10 * 1024 * 1024; // member, one file
export const ATTACH_ADMIN_MAX_BYTES = 25 * 1024 * 1024;
export const ATTACH_DAILY_MAX_COUNT = 20;
export const ATTACH_DAILY_MAX_BYTES = 50 * 1024 * 1024;
export const ATTACH_RETENTION_DAYS = 90;
// Media duration the sender's phone measured for an audio/video
// attachment (X-BCW-Media-Duration-Ms header on upload, stored
// as attach_duration_ms, returned as attachment.durationMs).
// It is display metadata only (length shown before download /
// streaming), never trusted for limits: an absent, unreadable
// or absurd value is stored as NULL and reported as 0, and the
// upload itself is never refused because of it.
export const ATTACH_DURATION_MAX_MS = 24 * 60 * 60 * 1000;

/** Clean one media-duration value (header text or number).
 *  Returns whole milliseconds, or null when absent/invalid. */
export function cleanAttachDurationMs(value) {
  if (value === null || value === undefined || value === "") {
    return null;
  }
  const n = Math.round(Number(value));
  if (!Number.isFinite(n) || n <= 0
      || n > ATTACH_DURATION_MAX_MS) return null;
  return n;
}

/** Duration from an upload request's header, or null. */
export function attachDurationFromRequest(request) {
  try {
    return cleanAttachDurationMs(
      request?.headers?.get("x-bcw-media-duration-ms"));
  } catch { return null; }
}

// extension -> { kind, mime }. The stored mime is ours, never the
// client's word alone.
const TYPES = {
  pdf: ["document", "application/pdf"],
  doc: ["document", "application/msword"],
  docx: ["document",
    "application/vnd.openxmlformats-officedocument.wordprocessingml.document"],
  odt: ["document", "application/vnd.oasis.opendocument.text"],
  rtf: ["document", "application/rtf"],
  txt: ["document", "text/plain"],
  xls: ["document", "application/vnd.ms-excel"],
  xlsx: ["document",
    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"],
  ods: ["document", "application/vnd.oasis.opendocument.spreadsheet"],
  ppt: ["document", "application/vnd.ms-powerpoint"],
  pptx: ["document",
    "application/vnd.openxmlformats-officedocument.presentationml.presentation"],
  odp: ["document", "application/vnd.oasis.opendocument.presentation"],
  csv: ["document", "text/csv"],
  epub: ["document", "application/epub+zip"],
  zip: ["document", "application/zip"],
  apk: ["app", "application/vnd.android.package-archive"],
  jpg: ["image", "image/jpeg"],
  jpeg: ["image", "image/jpeg"],
  png: ["image", "image/png"],
  webp: ["image", "image/webp"],
  gif: ["image", "image/gif"],
  mp3: ["audio", "audio/mpeg"],
  m4a: ["audio", "audio/mp4"],
  aac: ["audio", "audio/aac"],
  ogg: ["audio", "audio/ogg"],
  opus: ["audio", "audio/opus"],
  wav: ["audio", "audio/wav"],
  amr: ["audio", "audio/amr"],
  mp4: ["video", "video/mp4"],
  m4v: ["video", "video/mp4"],
  "3gp": ["video", "video/3gpp"],
  mov: ["video", "video/quicktime"],
  webm: ["video", "video/webm"],
  mkv: ["video", "video/x-matroska"],
};

export function attachKindLabel(kind) {
  return {
    document: "document", image: "photo", video: "video",
    audio: "audio file", contact: "contact",
    app: "app file (APK)",
  }[kind] || "file";
}

function startsWith(bytes, sig, offset = 0) {
  if (bytes.length < offset + sig.length) return false;
  for (let i = 0; i < sig.length; i++) {
    if (bytes[offset + i] !== sig[i]) return false;
  }
  return true;
}
function ascii(bytes, offset, len) {
  let s = "";
  for (let i = 0; i < len && offset + i < bytes.length; i++) {
    s += String.fromCharCode(bytes[offset + i]);
  }
  return s;
}

/** Header-byte check for the main formats. Returns true when the
 *  bytes plausibly are the claimed extension. Text formats
 *  (txt/csv/rtf) only refuse obvious binary/program headers. */
function headerMatches(ext, bytes) {
  switch (ext) {
    case "pdf": return ascii(bytes, 0, 5) === "%PDF-";
    case "jpg": case "jpeg":
      return startsWith(bytes, [0xff, 0xd8, 0xff]);
    case "png":
      return startsWith(bytes,
        [0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]);
    case "gif": return ascii(bytes, 0, 4) === "GIF8";
    case "webp":
      return ascii(bytes, 0, 4) === "RIFF"
        && ascii(bytes, 8, 4) === "WEBP";
    case "wav":
      return ascii(bytes, 0, 4) === "RIFF"
        && ascii(bytes, 8, 4) === "WAVE";
    case "ogg": case "opus":
      return ascii(bytes, 0, 4) === "OggS";
    case "mp3":
      return ascii(bytes, 0, 3) === "ID3"
        || (bytes[0] === 0xff && (bytes[1] & 0xe0) === 0xe0);
    case "amr": return ascii(bytes, 0, 6) === "#!AMR\n"
      || ascii(bytes, 0, 5) === "#!AMR";
    case "webm": case "mkv":
      return startsWith(bytes, [0x1a, 0x45, 0xdf, 0xa3]);
    case "mp4": case "m4v": case "m4a": case "mov": case "3gp":
      return ascii(bytes, 4, 4) === "ftyp";
    case "apk": case "docx": case "xlsx": case "pptx": case "odt":
    case "ods": case "odp": case "epub": case "zip":
      return startsWith(bytes, [0x50, 0x4b, 0x03, 0x04])
        || startsWith(bytes, [0x50, 0x4b, 0x05, 0x06]);
    case "doc": case "xls": case "ppt":
      return startsWith(bytes,
        [0xd0, 0xcf, 0x11, 0xe0, 0xa1, 0xb1, 0x1a, 0xe1]);
    case "rtf": return ascii(bytes, 0, 5) === "{\\rtf";
    case "txt": case "csv": {
      // Plain text: refuse program/archive headers and NUL bytes
      // in the first block.
      if (startsWith(bytes, [0x4d, 0x5a])
          || startsWith(bytes, [0x7f, 0x45, 0x4c, 0x46])
          || startsWith(bytes, [0x50, 0x4b, 0x03, 0x04])) {
        return false;
      }
      const n = Math.min(bytes.length, 1024);
      for (let i = 0; i < n; i++) if (bytes[i] === 0) return false;
      return true;
    }
    case "aac":
      return bytes[0] === 0xff && (bytes[1] & 0xf0) === 0xf0;
    default: return false;
  }
}

/** Safe display file name: keep the sender's name, strip paths and
 *  control characters, cap the length. */
export function cleanFileName(raw) {
  let name = String(raw || "").split(/[\\/]/).pop() || "";
  name = name.replace(/[\u0000-\u001f\u007f"]/g, "").trim();
  if (name.length > 120) {
    const dot = name.lastIndexOf(".");
    const ext = dot > 0 ? name.slice(dot) : "";
    name = name.slice(0, 120 - ext.length) + ext;
  }
  return name;
}

/** Validate one uploaded file. Returns { kind, mime, name, ext }
 *  or throws a plain error the member can act on. */
export function validateAttachment(rawName, bytes, asDocument = false) {
  const name = cleanFileName(rawName);
  const dot = name.lastIndexOf(".");
  const ext = dot > 0 ? name.slice(dot + 1).toLowerCase() : "";
  const type = TYPES[ext];
  // Owner order 2026-12-22: Document sends ANY file type as a
  // document/file (video, audio, APK, anything). It is stored
  // and presented as a document; the recipient downloads it and
  // the phone asks which app opens it. Unknown kinds get a
  // neutral mime so nothing auto-opens as something else.
  if (asDocument) {
    if (!name) {
      throw new ApiError(400, "attachment_type_not_allowed",
        "This file has no name and cannot be sent.");
    }
    if (!bytes || !bytes.length) {
      throw new ApiError(400, "attachment_empty",
        "The chosen file is empty. Please choose another file.");
    }
    return { kind: "document",
      mime: type ? type[1] : "application/octet-stream",
      name, ext };
  }
  if (!name || !type) {
    throw new ApiError(400, "attachment_type_not_allowed",
      "This kind of file cannot be sent here. You can send a "
      + "document, photo, video, audio file, or an Android app "
      + "file (APK). Other programs are not allowed. "
      + "اس قسم کی فائل یہاں نہیں بھیجی جا سکتی۔ دستاویز، تصویر، "
      + "ویڈیو یا آڈیو فائل بھیج سکتے ہیں۔");
  }
  if (!bytes || !bytes.length) {
    throw new ApiError(400, "attachment_empty",
      "The chosen file is empty. Please choose another file.");
  }
  if (!headerMatches(ext, bytes)) {
    throw new ApiError(400, "attachment_type_mismatch",
      "This file does not look like the kind of file its name "
      + "says. It cannot be sent. Please choose the original "
      + "file again.");
  }
  return { kind: type[0], mime: type[1], name, ext };
}

export function assertAttachSize(sizeBytes, privileged) {
  const max = privileged
    ? ATTACH_ADMIN_MAX_BYTES : ATTACH_MAX_BYTES;
  if (sizeBytes > max) {
    const mb = Math.round(max / (1024 * 1024));
    throw new ApiError(400, "attachment_too_large",
      `This file is larger than ${mb} MB and cannot be sent `
      + "here. Please send a smaller file, or send it in "
      + "parts. یہ فائل بہت بڑی ہے، چھوٹی فائل بھیجیں۔");
  }
}

/** Feature gate for one place: On for everyone, or tester
 *  toggle On for an owner-made tester, or Owner/Admin-tagged
 *  testing access. Admin-app actors pass in Public chat and
 *  the Voice Room (moderation/testing as before); in Message
 *  Admin team the control governs the Admin team too, so only
 *  the Owner passes while it is Off/Hidden. */
export async function assertAttachmentsAllowed(env, userId,
    adminActor = false, featureKey = ATTACH_FEATURE_KEY,
    adminRole = "") {
  const key = Object.values(ATTACH_FEATURE_KEYS).includes(featureKey)
    ? featureKey : ATTACH_FEATURE_KEY;
  if (adminActor && key !== ATTACH_FEATURE_KEYS.adminteam) return;
  if (adminActor && adminRole === "owner") return;
  // Central gate: global state, Owner/Admin-tag/tester access
  // and this member's Member Permissions override (Always On
  // opens for this one member, Always Off closes for them).
  if (!adminActor) {
    if (await featureAllowedForUser(env, key, userId)) return;
  } else {
    // Admin-app actor in Message Admin team: governed through
    // their linked member account, but tester access alone
    // never opened this place and still does not.
    const override = await memberFeatureOverride(
      env, key, userId);
    if (override === "always-on") return;
    if (override !== "always-off") {
      const states = await getFeatureStates(env);
      if (states[key] === "on") return;
      if (userId && await adminTaggedRole(env, userId)) return;
    }
  }
  const polls = key === ATTACH_FEATURE_KEYS.polls;
  throw new ApiError(403,
    polls ? "polls_coming_soon" : "attachments_coming_soon",
    polls
      ? "Polls in Public chat are coming soon. They are not "
        + "open yet. پول جلد آ رہے ہیں، ابھی کھلے نہیں ہیں۔"
      : "Sending files here is coming soon. It is not open yet. "
        + "فائلیں بھیجنے کی سہولت جلد آ رہی ہے، ابھی کھلی نہیں ہے۔");
}

/** Polls gate: the separate "Polls in Public chat" control. */
export function assertPollsAllowed(env, userId, adminActor = false) {
  return assertAttachmentsAllowed(env, userId, adminActor,
    ATTACH_FEATURE_KEYS.polls);
}

/** Daily count/size cap for ordinary members (both chats share
 *  one counter, so splitting across chats cannot bypass it). */
export async function assertAndCountAttachDaily(env, userId,
    sizeBytes, privileged) {
  if (privileged) return;
  await run(env, `CREATE TABLE IF NOT EXISTS attachment_usage (
    user_id TEXT NOT NULL, day TEXT NOT NULL,
    file_count INTEGER NOT NULL DEFAULT 0,
    total_bytes INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (user_id, day))`);
  const day = pakistanDate();
  const row = await first(env,
    "SELECT file_count, total_bytes FROM attachment_usage "
    + "WHERE user_id = ? AND day = ?", userId, day);
  const count = Number(row?.file_count || 0);
  const total = Number(row?.total_bytes || 0);
  if (count >= ATTACH_DAILY_MAX_COUNT
      || total + sizeBytes > ATTACH_DAILY_MAX_BYTES) {
    throw new ApiError(429, "attachment_daily_limit",
      "You have reached today's file limit here (20 files or "
      + "50 MB in one day). You can send more files tomorrow. "
      + "آج کی فائل حد پوری ہو گئی ہے، کل مزید فائلیں بھیج "
      + "سکیں گے۔");
  }
  await run(env,
    `INSERT INTO attachment_usage
       (user_id, day, file_count, total_bytes) VALUES (?, ?, 1, ?)
     ON CONFLICT(user_id, day) DO UPDATE SET
       file_count = file_count + 1,
       total_bytes = total_bytes + excluded.total_bytes`,
    userId, day, sizeBytes);
}

// ---- storage (file storage when bound, database fallback) ----
function b64ToBytes(b64) {
  const bin = atob(b64);
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
  return out;
}
function bytesToB64(bytes) {
  let bin = "";
  const CH = 0x8000;
  for (let i = 0; i < bytes.length; i += CH) {
    bin += String.fromCharCode.apply(null, bytes.subarray(i, i + CH));
  }
  return btoa(bin);
}

export async function storeAttachment(env, id, bytes, mime) {
  const key = await storeObjectBytes(
    env, `attachments/${id}`, bytes, mime);
  if (key) return { key, base64: null };
  return { key: null, base64: bytesToB64(bytes) };
}

export async function readAttachmentBytes(env, row) {
  if (row.attach_base64) return b64ToBytes(row.attach_base64);
  if (row.attach_key) {
    const bytes = await readObjectBytes(env, row.attach_key);
    if (bytes) return bytes;
  }
  return null;
}

export async function deleteAttachmentObject(env, row) {
  await deleteObjectKeys(env, [row?.attach_key]);
}

// ---- bulk object storage (R2 when bound) ----
// The BCW_FILES binding is the 10 GB object store (owner
// order 2026-12-25): large bytes and archived message text
// live there, the small database keeps records/indexes only.
// Nothing here ever returns a public bucket link: every read
// goes back through an authenticated BCW endpoint. Until the
// bucket is enabled/bound, callers fall back to the existing
// database storage, so nothing breaks meanwhile.
export function bulkStorageConfigured(env) {
  return Boolean(env?.BCW_FILES
    && typeof env.BCW_FILES.put === "function"
    && typeof env.BCW_FILES.get === "function");
}

/** Store bytes under key in bulk storage. Returns the key, or
 *  null when bulk storage is not bound or the put failed
 *  (caller then keeps the bytes in the database). */
export async function storeObjectBytes(env, key, bytes, mime) {
  if (!bulkStorageConfigured(env)) return null;
  try {
    await env.BCW_FILES.put(key, bytes,
      { httpMetadata: { contentType: mime || "application/octet-stream" } });
    return key;
  } catch { return null; }
}

export async function readObjectBytes(env, key) {
  if (!key || !bulkStorageConfigured(env)) return null;
  try {
    const obj = await env.BCW_FILES.get(key);
    if (!obj) return null;
    return new Uint8Array(await obj.arrayBuffer());
  } catch { return null; }
}

/** Delete many objects; best-effort, never throws. R2 accepts
 *  an array of keys; older/mocked bindings may not, so fall
 *  back to one-by-one. */
export async function deleteObjectKeys(env, keys) {
  const list = [...new Set((keys || []).filter(Boolean))];
  if (!list.length || !env?.BCW_FILES) return 0;
  let deleted = 0;
  for (let i = 0; i < list.length; i += 500) {
    const chunk = list.slice(i, i + 500);
    try {
      await env.BCW_FILES.delete(chunk);
      deleted += chunk.length;
    } catch {
      for (const key of chunk) {
        try { await env.BCW_FILES.delete(key); deleted++; }
        catch { /* already gone */ }
      }
    }
  }
  return deleted;
}

/** Archive one message body as UTF-8 text in bulk storage.
 *  Returns { key, bytes } or null (keep the body in the
 *  database instead). The database row keeps a short preview
 *  plus metadata/search state; the full body is fetched back
 *  through the server when the conversation/search opens. */
export async function storeTextArchive(env, key, text) {
  const bytes = new TextEncoder().encode(String(text || ""));
  const stored = await storeObjectBytes(
    env, key, bytes, "text/plain; charset=utf-8");
  return stored ? { key: stored, bytes: bytes.length } : null;
}

export async function readTextArchive(env, key) {
  const bytes = await readObjectBytes(env, key);
  return bytes ? new TextDecoder().decode(bytes) : null;
}

/** Additive attachment columns for a chat table. */
export async function ensureAttachColumns(env, table) {
  const cols = await all(env, `PRAGMA table_info(${table})`);
  if (!cols.length) return;
  for (const [name, def] of Object.entries({
    attach_kind: "TEXT NOT NULL DEFAULT ''",
    attach_name: "TEXT NOT NULL DEFAULT ''",
    attach_mime: "TEXT NOT NULL DEFAULT ''",
    attach_size: "INTEGER",
    attach_duration_ms: "INTEGER",
    attach_key: "TEXT",
    attach_base64: "TEXT",
    contact_name: "TEXT NOT NULL DEFAULT ''",
    contact_phone: "TEXT NOT NULL DEFAULT ''",
    poll_id: "TEXT",
  })) {
    if (!cols.some((c) => c.name === name)) {
      try {
        await run(env,
          `ALTER TABLE ${table} ADD COLUMN ${name} ${def}`);
      } catch (err) {
        if (!/duplicate column/i.test(String(err?.message || err))) {
          throw err;
        }
      }
    }
  }
}

/** Public shape of an attachment on a message (never the bytes). */
export function attachmentOut(row) {
  const kind = row.attach_kind || "";
  if (!kind) return null;
  if (kind === "poll") {
    return {
      kind, pollId: row.poll_id || "",
      name: row.attach_name || "",
    };
  }
  if (kind === "contact") {
    return {
      kind, name: row.contact_name || "",
      phone: row.contact_phone || "",
    };
  }
  return {
    kind,
    name: row.attach_name || "",
    mime: row.attach_mime || "",
    sizeBytes: Number(row.attach_size || 0),
    // Sender-measured audio/video length (0 = not known, e.g.
    // files sent before this column existed or by old builds).
    durationMs: Number(row.attach_duration_ms || 0),
    expired: !(row.attach_key || row.attach_base64
      || row.attach_has_bytes),
  };
}

/** One-line description used in labels and report snapshots. */
export function attachmentSummary(row) {
  const a = attachmentOut(row);
  if (!a) return "";
  if (a.kind === "poll") return `Poll: ${a.name}`;
  if (a.kind === "contact") {
    return `Contact: ${a.name}, ${a.phone}`;
  }
  const mb = a.sizeBytes >= 1024 * 1024
    ? (a.sizeBytes / (1024 * 1024)).toFixed(1) + " MB"
    : Math.max(1, Math.round(a.sizeBytes / 1024)) + " KB";
  return `${attachKindLabel(a.kind)}: ${a.name}, ${mb}`
    + (a.expired ? " (file expired)" : "");
}

/** Validate a chosen-contact payload. Only the name and number
 *  the sender chose are kept; nothing else from the phone. */
export function cleanContact(body) {
  const name = cleanString(
    body?.contactName ?? body?.name, 80);
  const phone = cleanString(
    body?.contactPhone ?? body?.phone, 32)
    .replace(/[^\d+]/g, "");
  if (!name || phone.replace(/\D/g, "").length < 7) {
    throw new ApiError(400, "contact_invalid",
      "Choose a contact with a name and phone number first.");
  }
  return { name, phone };
}

/**
 * Parse one HTTP Range header against a known size.
 * Returns { start, end } (inclusive) for a single satisfiable
 * range, "unsatisfiable" for a well-formed range outside the
 * file (answer 416), or null when the header is absent/invalid/
 * multi-range and must be ignored (serve the whole file, 200).
 * Multi-range is deliberately not served: no BCW client needs
 * it, and ignoring it is always safe.
 */
export function parseByteRange(header, size) {
  const total = Number(size);
  if (!header || !Number.isFinite(total) || total < 0) return null;
  const m = String(header).trim().match(/^bytes=(\d*)-(\d*)$/i);
  if (!m || (m[1] === "" && m[2] === "")) return null;
  if (total === 0) return "unsatisfiable";
  if (m[1] === "") {
    // Suffix range: last N bytes. "-0" is invalid: ignore.
    const suffix = Number(m[2]);
    if (!Number.isSafeInteger(suffix) || suffix <= 0) return null;
    return { start: Math.max(0, total - suffix), end: total - 1 };
  }
  const start = Number(m[1]);
  if (!Number.isSafeInteger(start)) return null;
  if (start >= total) return "unsatisfiable";
  if (m[2] === "") return { start, end: total - 1 };
  const end = Number(m[2]);
  if (!Number.isSafeInteger(end) || end < start) return null;
  return { start, end: Math.min(end, total - 1) };
}

/**
 * Whole-file or single-range (206) response for bytes already
 * in memory. `request` may be null (plain download). An
 * If-Range header we cannot validate (we issue no ETag) makes
 * us ignore Range and serve the whole file, per RFC 7233.
 */
export function byteRangeResponse(request, bytes, headers = {}) {
  const total = bytes.length;
  const base = {
    ...headers,
    "accept-ranges": "bytes",
    "x-content-type-options": "nosniff",
  };
  const rangeHeader = request?.headers?.get("range");
  const ifRange = request?.headers?.get("if-range");
  const range = rangeHeader && !ifRange
    ? parseByteRange(rangeHeader, total) : null;
  if (range === "unsatisfiable") {
    return new Response(null, {
      status: 416,
      headers: {
        ...base,
        "content-range": `bytes */${total}`,
        "content-length": "0",
      },
    });
  }
  if (!range) {
    return new Response(bytes, {
      headers: { ...base, "content-length": String(total) },
    });
  }
  const slice = bytes.subarray(range.start, range.end + 1);
  return new Response(slice, {
    status: 206,
    headers: {
      ...base,
      "content-range":
        `bytes ${range.start}-${range.end}/${total}`,
      "content-length": String(slice.length),
    },
  });
}

/** Read only [start, end] from bulk storage when possible, so
 *  a streaming seek does not load the whole file. Returns null
 *  when ranged read is unavailable or returns the wrong length
 *  (caller then reads the whole file and slices). */
async function readAttachmentRange(env, row, start, end) {
  if (!row.attach_key || row.attach_base64
      || !bulkStorageConfigured(env)) return null;
  try {
    const obj = await env.BCW_FILES.get(row.attach_key, {
      range: { offset: start, length: end - start + 1 },
    });
    if (!obj) return null;
    const bytes = new Uint8Array(await obj.arrayBuffer());
    return bytes.length === end - start + 1 ? bytes : null;
  } catch { return null; }
}

/**
 * Download response with safe headers. With the originating
 * `request`, a single Range is honoured (206 + Content-Range,
 * 416 when outside the file) so audio/video attachments can
 * stream and seek before the whole file arrives; without a
 * Range (or an invalid/multi-range one) the whole file is
 * served exactly as before. Callers still enforce who may
 * download before calling this: Range never widens access.
 */
export async function attachmentDownload(env, row, request = null) {
  const name = cleanFileName(row.attach_name) || "file";
  const headers = {
    "content-type": row.attach_mime || "application/octet-stream",
    "content-disposition":
      `attachment; filename*=UTF-8''${encodeURIComponent(name)}`,
    "cache-control": "private, no-store",
  };
  const knownSize = Number(row.attach_size || 0);
  const rangeHeader = request?.headers?.get("range");
  const ifRange = request?.headers?.get("if-range");
  if (rangeHeader && !ifRange && knownSize > 0) {
    const range = parseByteRange(rangeHeader, knownSize);
    if (range === "unsatisfiable") {
      return new Response(null, {
        status: 416,
        headers: {
          ...headers,
          "accept-ranges": "bytes",
          "x-content-type-options": "nosniff",
          "content-range": `bytes */${knownSize}`,
          "content-length": "0",
        },
      });
    }
    if (range) {
      const slice = await readAttachmentRange(
        env, row, range.start, range.end);
      if (slice) {
        return new Response(slice, {
          status: 206,
          headers: {
            ...headers,
            "accept-ranges": "bytes",
            "x-content-type-options": "nosniff",
            "content-range":
              `bytes ${range.start}-${range.end}/${knownSize}`,
            "content-length": String(slice.length),
          },
        });
      }
      // Fall through: whole read + slice below.
    }
  }
  const bytes = await readAttachmentBytes(env, row);
  if (!bytes) {
    throw new ApiError(410, "attachment_expired",
      "This file is no longer available. Files are kept for "
      + `${ATTACH_RETENTION_DAYS} days. Please ask the sender `
      + "to send it again. یہ فائل اب موجود نہیں ہے۔");
  }
  return byteRangeResponse(request, bytes, headers);
}

/** Remove attachment bytes older than the retention window from
 *  one chat table (message rows stay). Called on list reads. */
export async function cleanupOldAttachments(env, table) {
  try {
    const cutoff = new Date(
      Date.now() - ATTACH_RETENTION_DAYS * 86400_000).toISOString();
    const rows = await all(env,
      `SELECT id, attach_key FROM ${table}
        WHERE created_at < ?
          AND ((attach_base64 IS NOT NULL AND attach_base64 != '')
            OR (attach_key IS NOT NULL AND attach_key != ''))
        LIMIT 50`, cutoff);
    for (const row of rows) {
      await deleteAttachmentObject(env, row);
      await run(env,
        `UPDATE ${table} SET attach_base64 = NULL,
           attach_key = NULL WHERE id = ?`, row.id);
    }
  } catch { /* cleanup is best-effort, never blocks chat */ }
}
