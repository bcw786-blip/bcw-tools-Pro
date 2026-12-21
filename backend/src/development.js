// Submit your development (owner order 2026-12-21, held bundle).
//
// A team admin who holds the submitDevelopment right (default OFF,
// only the Owner may give or take it) can submit a feature/code
// package from BCW Admin for the Owner to review. Safety boundary,
// enforced here on the server:
// - Submitted code is NEVER run on the server or in the live app,
//   and approving a submission never makes it live. Approval only
//   means "accepted for review": the Owner downloads the file,
//   has it checked and adapted to BCW's structure (rights, extra
//   controls, feature control), and only then is anything built
//   into the main system by hand, when the Owner says so.
// - Files are quarantined: stored like attachments (file storage
//   when bound, database fallback), downloadable by the Owner
//   only, served as an attachment with no-sniff. The submitter
//   can see their own submissions and the scan report, nothing
//   of anyone else's, and no member data, secrets or settings
//   are reachable from a submission.
// - Every submission gets a static security scan (this file):
//   file inventory, hashes, requested Android permissions,
//   network destinations, data access, dynamic/hidden code,
//   executables and other dangerous patterns. Honest limit: a
//   static scan cannot prove a package is clean and is not a
//   full antivirus; it flags what must be checked by a person
//   before anything is adapted or built in.
import {
  ApiError, ok, readBody, cleanString, pick, nowIso, clientIp,
  randomToken,
} from "./util.js";
import { all, first, run, logSecurityEvent } from "./db.js";
import {
  requireAdmin, requireOwner, hasPermission, adminDisplayName,
  alertOwnerOfAdminAction,
} from "./admin.js";
import { cleanFileName } from "./attachments.js";

export const DEV_RIGHT = "submitDevelopment";
export const DEV_MAX_FILES = 10;
export const DEV_MAX_FILE_BYTES = 5 * 1024 * 1024;
export const DEV_MAX_TOTAL_BYTES = 10 * 1024 * 1024;
export const DEV_MAX_PENDING = 3;
export const DEV_DAILY_SUBMISSIONS = 5;

// Source, documents and archives a developer would hand over.
// Programs/installers are accepted only as quarantined review
// material (flagged high risk, never previewed or run), because
// the Owner asked to see exactly what was made; anything else
// (media, unknown binaries) is refused.
const ALLOWED_EXT = new Set((
  "java kt kts xml gradle properties pro json js mjs cjs ts tsx jsx "
  + "html htm css scss py rb php go rs c h cpp hpp cs swift m mm "
  + "sh bash zsh bat cmd ps1 sql md txt csv yml yaml toml ini cfg "
  + "zip tar gz tgz 7z rar apk aab jar dex class exe dll so dylib "
  + "bin pdf png jpg jpeg webp gif svg"
).split(" "));
const EXECUTABLE_EXT = new Set((
  "apk aab jar dex class exe dll so dylib bin sh bash zsh bat cmd ps1"
).split(" "));
const TEXT_EXT = new Set((
  "java kt kts xml gradle properties pro json js mjs cjs ts tsx jsx "
  + "html htm css scss py rb php go rs c h cpp hpp cs swift m mm "
  + "sh bash zsh bat cmd ps1 sql md txt csv yml yaml toml ini cfg svg"
).split(" "));

let tablesReady = false;
export async function ensureDevelopmentTables(env) {
  if (tablesReady) return;
  await run(env, `CREATE TABLE IF NOT EXISTS dev_submissions (
    id TEXT PRIMARY KEY,
    admin_id TEXT NOT NULL,
    admin_email TEXT NOT NULL,
    admin_name TEXT NOT NULL DEFAULT '',
    title TEXT NOT NULL,
    description TEXT NOT NULL DEFAULT '',
    requested_access TEXT NOT NULL DEFAULT '',
    status TEXT NOT NULL DEFAULT 'draft'
      CHECK (status IN ('draft','pending','approved_for_review',
        'rejected')),
    scan_json TEXT,
    risk TEXT NOT NULL DEFAULT '',
    owner_note TEXT NOT NULL DEFAULT '',
    decided_by TEXT,
    decided_at TEXT,
    created_at TEXT NOT NULL,
    submitted_at TEXT,
    updated_at TEXT NOT NULL
  )`);
  await run(env, `CREATE TABLE IF NOT EXISTS dev_submission_files (
    id TEXT PRIMARY KEY,
    submission_id TEXT NOT NULL,
    name TEXT NOT NULL,
    ext TEXT NOT NULL DEFAULT '',
    size_bytes INTEGER NOT NULL DEFAULT 0,
    sha256 TEXT NOT NULL DEFAULT '',
    storage_key TEXT,
    base64 TEXT,
    created_at TEXT NOT NULL
  )`);
  await run(env, "CREATE INDEX IF NOT EXISTS "
    + "idx_dev_submissions_admin ON dev_submissions "
    + "(admin_id, status, created_at)");
  await run(env, "CREATE INDEX IF NOT EXISTS "
    + "idx_dev_files_submission ON dev_submission_files "
    + "(submission_id)");
  tablesReady = true;
}

// ---------- small helpers ----------

function extOf(name) {
  const dot = String(name || "").lastIndexOf(".");
  return dot > 0 ? name.slice(dot + 1).toLowerCase() : "";
}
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
export async function sha256BytesHex(bytes) {
  const digest = await crypto.subtle.digest("SHA-256", bytes);
  return [...new Uint8Array(digest)]
    .map((b) => b.toString(16).padStart(2, "0")).join("");
}
function decodeText(bytes, maxChars = 2_000_000) {
  try {
    return new TextDecoder("utf-8", { fatal: false })
      .decode(bytes.subarray(0, maxChars));
  } catch { return ""; }
}
function looksBinary(bytes) {
  const n = Math.min(bytes.length, 4096);
  let nul = 0;
  for (let i = 0; i < n; i++) if (bytes[i] === 0) nul++;
  return nul > 8;
}

// ---------- static security scan ----------

const SCAN_RULES = [
  // [category, severity, label, regex]
  ["network", "medium", "Opens network connections",
    /\b(fetch|XMLHttpRequest|WebSocket|HttpURLConnection|OkHttp|Retrofit|Socket|URL\(|requests\.|urllib|http\.client|curl_exec|axios)\b/],
  ["network", "high", "Sends data out (POST/upload/beacon)",
    /\b(sendBeacon|multipart|FormData|upload|exfiltrat|POST\b.{0,40}(http|url|server))/i],
  ["data", "high", "Reads contacts",
    /(READ_CONTACTS|ContactsContract|content:\/\/contacts|getContacts)/],
  ["data", "high", "Reads or sends SMS",
    /(READ_SMS|SEND_SMS|RECEIVE_SMS|SmsManager|content:\/\/sms)/],
  ["data", "high", "Reads call log or phone state",
    /(READ_CALL_LOG|READ_PHONE_STATE|CallLog)/],
  ["data", "medium", "Uses location",
    /(ACCESS_FINE_LOCATION|ACCESS_COARSE_LOCATION|LocationManager|getLastKnownLocation|Geolocation)/],
  ["data", "medium", "Uses camera or microphone",
    /(android\.permission\.CAMERA|RECORD_AUDIO|MediaRecorder|CameraManager|getUserMedia)/],
  ["data", "medium", "Reads broad storage/files",
    /(READ_EXTERNAL_STORAGE|WRITE_EXTERNAL_STORAGE|MANAGE_EXTERNAL_STORAGE|Environment\.getExternalStorage)/],
  ["data", "high", "Touches passwords, tokens or secrets",
    /(password|passwd|api[_-]?key|secret|access[_-]?token|private[_-]?key|Authorization\s*[:=])/i],
  ["code", "high", "Runs code dynamically (eval/exec/reflection)",
    /\b(eval|exec|Function\s*\(|DexClassLoader|PathClassLoader|Class\.forName|getMethod|invoke\(|os\.system|subprocess|child_process|Runtime\.getRuntime)/],
  ["code", "high", "Downloads and runs more code",
    /(download|fetch|http).{0,80}(eval|exec|DexClassLoader|install|apk)/is],
  ["code", "medium", "Installs packages or asks to install apps",
    /(REQUEST_INSTALL_PACKAGES|ACTION_INSTALL_PACKAGE|PackageInstaller)/],
  ["system", "high", "Accessibility service (can read/control the screen)",
    /(AccessibilityService|BIND_ACCESSIBILITY_SERVICE)/],
  ["system", "high", "Device admin or overlay over other apps",
    /(DeviceAdminReceiver|BIND_DEVICE_ADMIN|SYSTEM_ALERT_WINDOW|TYPE_APPLICATION_OVERLAY)/],
  ["system", "high", "Root or shell commands",
    /(\bsu\b\s*-c|Runtime\.exec|ProcessBuilder|\/system\/bin\/sh|magisk|rooted)/],
  ["system", "medium", "Starts at boot or runs in background services",
    /(RECEIVE_BOOT_COMPLETED|BOOT_COMPLETED|startForegroundService|WorkManager)/],
  ["system", "medium", "Reads device identifiers",
    /(getDeviceId|getImei|ANDROID_ID|getSerial|Build\.SERIAL|advertisingId)/],
  ["hidden", "medium", "Long encoded blob (possible hidden code/data)",
    /[A-Za-z0-9+/=]{400,}/],
  ["hidden", "medium", "Decodes encoded text at runtime",
    /(atob|Base64\.decode|fromCharCode|String\.fromCharCode|unescape\(|decodeURIComponent\(escape)/],
  ["hidden", "low", "Minified/obfuscated-looking lines",
    /^.{600,}$/m],
  ["money", "high", "Crypto mining or wallet material",
    /(coinhive|cryptonight|stratum\+|mining|seed phrase|mnemonic|wallet\.dat)/i],
  ["money", "medium", "Payments or premium SMS",
    /(premium sms|shortcode|in-app purchase|BillingClient|stripe|paypal)/i],
  ["network", "high", "Raw socket / reverse-connection pattern",
    /(reverse.?shell|bind.?shell|nc\s+-e|netcat|\/dev\/tcp\/)/i],
];

function findUrls(text) {
  const urls = new Set();
  const re = /https?:\/\/[^\s"'<>)\\\]]{4,200}/gi;
  let m;
  while ((m = re.exec(text)) && urls.size < 40) {
    urls.add(m[0].replace(/[.,;]+$/, ""));
  }
  return [...urls];
}
function findPermissions(text) {
  const perms = new Set();
  const re = /android\.permission\.([A-Z_]+)/g;
  let m;
  while ((m = re.exec(text)) && perms.size < 60) perms.add(m[1]);
  return [...perms].sort();
}

/** ZIP inventory from the central directory, without extracting
 *  anything to disk. Entry text is read in memory only, capped,
 *  for the pattern scan; nothing is executed. */
export async function scanZipEntries(bytes) {
  const out = { entries: [], findings: [], texts: [] };
  const view = new DataView(bytes.buffer, bytes.byteOffset,
    bytes.byteLength);
  // Find End Of Central Directory.
  let eocd = -1;
  for (let i = bytes.length - 22; i >= 0
      && i > bytes.length - 66000; i--) {
    if (view.getUint32(i, true) === 0x06054b50) { eocd = i; break; }
  }
  if (eocd < 0) {
    out.findings.push({ severity: "medium", category: "archive",
      label: "ZIP structure could not be read; treat as unknown",
      where: "" });
    return out;
  }
  const count = view.getUint16(eocd + 10, true);
  let p = view.getUint32(eocd + 16, true);
  let totalUncompressed = 0;
  for (let n = 0; n < count && n < 500; n++) {
    if (p + 46 > bytes.length
        || view.getUint32(p, true) !== 0x02014b50) break;
    const method = view.getUint16(p + 10, true);
    const flags = view.getUint16(p + 8, true);
    const compSize = view.getUint32(p + 20, true);
    const size = view.getUint32(p + 24, true);
    const nameLen = view.getUint16(p + 28, true);
    const extraLen = view.getUint16(p + 30, true);
    const commentLen = view.getUint16(p + 32, true);
    const localOff = view.getUint32(p + 42, true);
    const name = decodeText(bytes.subarray(p + 46, p + 46 + nameLen),
      500);
    totalUncompressed += size;
    out.entries.push({ name, sizeBytes: size });
    const ext = extOf(name);
    if (name.includes("..") || name.startsWith("/")
        || /^[a-zA-Z]:/.test(name)) {
      out.findings.push({ severity: "high", category: "archive",
        label: "Archive entry path escapes its folder",
        where: name });
    }
    if (flags & 1) {
      out.findings.push({ severity: "medium", category: "archive",
        label: "Encrypted archive entry (cannot be scanned)",
        where: name });
    }
    if (EXECUTABLE_EXT.has(ext)) {
      out.findings.push({ severity: "high", category: "executable",
        label: `Executable/program inside archive (.${ext})`,
        where: name });
    }
    if (["zip", "tar", "gz", "tgz", "7z", "rar"].includes(ext)) {
      out.findings.push({ severity: "medium", category: "archive",
        label: "Nested archive inside archive", where: name });
    }
    // Read small text entries in memory for the pattern scan.
    if (TEXT_EXT.has(ext) && size > 0 && size <= 512 * 1024
        && out.texts.length < 60 && !(flags & 1)
        && localOff + 30 <= bytes.length
        && view.getUint32(localOff, true) === 0x04034b50) {
      const lName = view.getUint16(localOff + 26, true);
      const lExtra = view.getUint16(localOff + 28, true);
      const dataAt = localOff + 30 + lName + lExtra;
      const comp = bytes.subarray(dataAt, dataAt + compSize);
      try {
        let raw = comp;
        if (method === 8
            && typeof DecompressionStream !== "undefined") {
          const stream = new Blob([comp]).stream()
            .pipeThrough(new DecompressionStream("deflate-raw"));
          raw = new Uint8Array(
            await new Response(stream).arrayBuffer());
        } else if (method !== 0) {
          raw = null;
        }
        if (raw && raw.length <= 1024 * 1024) {
          out.texts.push({ name, text: decodeText(raw) });
        }
      } catch { /* unscannable entry: inventory still reported */ }
    }
    p += 46 + nameLen + extraLen + commentLen;
  }
  if (count > 500) {
    out.findings.push({ severity: "medium", category: "archive",
      label: `Archive has ${count} entries; only first 500 listed`,
      where: "" });
  }
  if (totalUncompressed > 100 * 1024 * 1024
      || (bytes.length > 0
        && totalUncompressed / bytes.length > 100)) {
    out.findings.push({ severity: "high", category: "archive",
      label: "Archive expands very large (possible zip bomb)",
      where: `${Math.round(totalUncompressed / 1048576)} MB inside` });
  }
  out.totalUncompressed = totalUncompressed;
  return out;
}

/** TAR inventory (headers only, capped). */
export function scanTarEntries(bytes) {
  const entries = [];
  const findings = [];
  let p = 0;
  while (p + 512 <= bytes.length && entries.length < 500) {
    const name = decodeText(bytes.subarray(p, p + 100), 100)
      .replace(/\0.*$/, "");
    if (!name) break;
    const sizeText = decodeText(bytes.subarray(p + 124, p + 136), 12)
      .replace(/\0.*$/, "").trim();
    const size = parseInt(sizeText, 8) || 0;
    entries.push({ name, sizeBytes: size });
    if (name.includes("..") || name.startsWith("/")) {
      findings.push({ severity: "high", category: "archive",
        label: "Archive entry path escapes its folder", where: name });
    }
    if (EXECUTABLE_EXT.has(extOf(name))) {
      findings.push({ severity: "high", category: "executable",
        label: `Executable/program inside archive (.${extOf(name)})`,
        where: name });
    }
    p += 512 + Math.ceil(size / 512) * 512;
  }
  return { entries, findings, texts: [] };
}

function scanText(name, text, acc) {
  for (const [category, severity, label, re] of SCAN_RULES) {
    if (re.test(text)) {
      acc.findings.push({ severity, category, label, where: name });
    }
  }
  for (const u of findUrls(text)) acc.urls.add(u);
  for (const perm of findPermissions(text)) acc.permissions.add(perm);
}

/** Scan one file's bytes. Pure/static: nothing is executed. */
export async function scanDevelopmentFile(name, bytes) {
  const ext = extOf(name);
  const acc = { findings: [], urls: new Set(),
    permissions: new Set(), entries: [] };
  if (EXECUTABLE_EXT.has(ext)) {
    acc.findings.push({ severity: "high", category: "executable",
      label: `Program/installer file (.${ext}) — quarantined, `
        + "never run or previewed", where: name });
  }
  if (bytes.length >= 2 && bytes[0] === 0x4d && bytes[1] === 0x5a
      && ext !== "exe" && ext !== "dll") {
    acc.findings.push({ severity: "high", category: "executable",
      label: "Windows program hidden under another name",
      where: name });
  }
  if (bytes.length >= 4 && bytes[0] === 0x7f && bytes[1] === 0x45
      && bytes[2] === 0x4c && bytes[3] === 0x46 && ext !== "so") {
    acc.findings.push({ severity: "high", category: "executable",
      label: "Native program hidden under another name",
      where: name });
  }
  if (ext === "zip" || ext === "apk" || ext === "aab"
      || ext === "jar") {
    const z = await scanZipEntries(bytes);
    acc.entries = z.entries;
    acc.findings.push(...z.findings);
    for (const t of z.texts) scanText(t.name, t.text, acc);
    if (ext === "apk" || ext === "aab") {
      acc.findings.push({ severity: "high", category: "executable",
        label: "Android app package — permissions inside cannot "
          + "be fully read here; check before any use",
        where: name });
    }
  } else if (ext === "tar") {
    const t = scanTarEntries(bytes);
    acc.entries = t.entries;
    acc.findings.push(...t.findings);
  } else if (["gz", "tgz", "7z", "rar"].includes(ext)) {
    acc.findings.push({ severity: "medium", category: "archive",
      label: "Compressed archive whose contents cannot be "
        + "listed here; Owner must open it in review",
      where: name });
  } else if (TEXT_EXT.has(ext) || !looksBinary(bytes)) {
    scanText(name, decodeText(bytes), acc);
  } else if (!["png", "jpg", "jpeg", "webp", "gif", "pdf"]
      .includes(ext)) {
    acc.findings.push({ severity: "medium", category: "unknown",
      label: "Binary content that cannot be read as code",
      where: name });
  }
  return {
    findings: acc.findings,
    urls: [...acc.urls].slice(0, 40),
    permissions: [...acc.permissions].sort(),
    entries: acc.entries.slice(0, 200),
  };
}

const RISK_ORDER = { low: 1, medium: 2, high: 3 };
export function riskOf(findings) {
  let risk = "low";
  for (const f of findings) {
    if ((RISK_ORDER[f.severity] || 0) > RISK_ORDER[risk]) {
      risk = f.severity;
    }
  }
  return risk;
}

// ---------- storage ----------

async function storeFile(env, submissionId, fileId, bytes) {
  if (env.BCW_FILES) {
    const key = `development/${submissionId}/${fileId}`;
    try {
      await env.BCW_FILES.put(key, bytes, {
        httpMetadata: { contentType: "application/octet-stream" },
      });
      return { key, base64: null };
    } catch { /* database fallback below */ }
  }
  return { key: null, base64: bytesToB64(bytes) };
}
async function readFileBytes(env, row) {
  if (row.base64) return b64ToBytes(row.base64);
  if (row.storage_key && env.BCW_FILES) {
    const obj = await env.BCW_FILES.get(row.storage_key);
    if (obj) return new Uint8Array(await obj.arrayBuffer());
  }
  return null;
}
async function deleteStored(env, row) {
  if (row?.storage_key && env.BCW_FILES) {
    try { await env.BCW_FILES.delete(row.storage_key); } catch {}
  }
}

// ---------- shapes / access ----------

function submissionOut(row, files, scan) {
  return {
    id: row.id,
    title: row.title,
    description: row.description,
    requestedAccess: row.requested_access,
    status: row.status,
    risk: row.risk || "",
    submittedBy: row.admin_name
      ? `${row.admin_name} (${row.admin_email})` : row.admin_email,
    submittedByEmail: row.admin_email,
    ownerNote: row.owner_note || "",
    decidedBy: row.decided_by || "",
    decidedAt: row.decided_at || "",
    createdAt: row.created_at,
    submittedAt: row.submitted_at || "",
    files: (files || []).map((f) => ({
      id: f.id, name: f.name, ext: f.ext,
      sizeBytes: Number(f.size_bytes || 0),
      sha256: f.sha256 || "",
      previewable: TEXT_EXT.has(f.ext)
        && !EXECUTABLE_EXT.has(f.ext),
    })),
    scan: scan || null,
    // Said plainly in every response so no client can mistake
    // approval for going live.
    live: false,
    note: "Approval only accepts this for Owner review. "
      + "Nothing here runs in the live app or on the server.",
  };
}
async function loadSubmission(env, id) {
  await ensureDevelopmentTables(env);
  const row = await first(env,
    "SELECT * FROM dev_submissions WHERE id = ?", id);
  if (!row) {
    throw new ApiError(404, "submission_not_found",
      "This development submission was not found.");
  }
  const files = await all(env,
    `SELECT id, submission_id, name, ext, size_bytes, sha256,
       storage_key, created_at
     FROM dev_submission_files WHERE submission_id = ?
     ORDER BY created_at ASC`, id);
  let scan = null;
  try { scan = row.scan_json ? JSON.parse(row.scan_json) : null; }
  catch { scan = null; }
  return { row, files, scan };
}
function assertCanSee(admin, row) {
  if (admin.role === "owner" || row.admin_id === admin.id) return;
  throw new ApiError(403, "permission_denied",
    "You can only see your own development submissions.");
}
export async function requireSubmitter(request, env) {
  const admin = await requireAdmin(request, env);
  if (admin.role !== "owner" && !hasPermission(admin, DEV_RIGHT)) {
    throw new ApiError(403, "permission_denied",
      "You do not have the Submit your development right. "
      + "Ask the owner to turn it on in Admin team, Rights.");
  }
  return admin;
}

// ---------- endpoints ----------

export async function developmentList(request, env) {
  const admin = await requireSubmitter(request, env);
  await ensureDevelopmentTables(env);
  const rows = admin.role === "owner"
    ? await all(env,
      `SELECT * FROM dev_submissions
       ORDER BY (status = 'pending') DESC, created_at DESC
       LIMIT 100`)
    : await all(env,
      `SELECT * FROM dev_submissions WHERE admin_id = ?
       ORDER BY created_at DESC LIMIT 100`, admin.id);
  const out = [];
  for (const row of rows) {
    const files = await all(env,
      `SELECT id, name, ext, size_bytes, sha256
       FROM dev_submission_files WHERE submission_id = ?`, row.id);
    out.push(submissionOut(row, files, null));
  }
  return ok({ submissions: out,
    pending: out.filter((s) => s.status === "pending").length });
}

export async function developmentCreate(request, env) {
  const admin = await requireSubmitter(request, env);
  await ensureDevelopmentTables(env);
  const body = await readBody(request);
  const title = cleanString(pick(body, "title", "name"), 120);
  const description = cleanString(
    pick(body, "description", "details"), 4000);
  const requestedAccess = cleanString(pick(body,
    "requestedAccess", "requested_access", "access"), 2000);
  if (!title || !description) {
    throw new ApiError(400, "submission_incomplete",
      "Write the feature name and what it does first.");
  }
  const dayAgo = new Date(Date.now() - 86400_000).toISOString();
  const recent = await first(env,
    `SELECT COUNT(*) AS n FROM dev_submissions
     WHERE admin_id = ? AND created_at > ?`, admin.id, dayAgo);
  if (Number(recent?.n || 0) >= DEV_DAILY_SUBMISSIONS
      && admin.role !== "owner") {
    throw new ApiError(429, "submission_daily_limit",
      "You have started enough development submissions today. "
      + "Please finish those first.");
  }
  const id = randomToken(18);
  const now = nowIso();
  await run(env,
    `INSERT INTO dev_submissions
       (id, admin_id, admin_email, admin_name, title, description,
        requested_access, status, created_at, updated_at)
     VALUES (?, ?, ?, ?, ?, ?, ?, 'draft', ?, ?)`,
    id, admin.id, admin.email, adminDisplayName(admin), title,
    description, requestedAccess, now, now);
  await logSecurityEvent(env, "development_submission_started",
    `${title} by ${admin.email}`, clientIp(request));
  const { row, files } = await loadSubmission(env, id);
  return ok({ submission: submissionOut(row, files, null),
    message: "Draft started. Add your code files, then submit "
      + "for Owner review. Nothing runs live." }, 201);
}

export async function developmentUploadFile(request, env, id, url) {
  const admin = await requireSubmitter(request, env);
  const { row, files } = await loadSubmission(env, id);
  assertCanSee(admin, row);
  if (row.status !== "draft") {
    throw new ApiError(409, "submission_locked",
      "Files can only be added before submitting. Start a new "
      + "submission for a changed version.");
  }
  const rawName = url?.searchParams?.get("name")
    || request.headers.get("x-bcw-file-name") || "";
  let name = rawName;
  try { name = decodeURIComponent(rawName); } catch {}
  name = cleanFileName(name);
  const ext = extOf(name);
  if (!name || !ALLOWED_EXT.has(ext)) {
    throw new ApiError(400, "development_file_type",
      "Send source code, documents or one archive (zip/tar). "
      + "This kind of file cannot be submitted here.");
  }
  if (files.length >= DEV_MAX_FILES) {
    throw new ApiError(400, "development_too_many_files",
      `One submission can hold at most ${DEV_MAX_FILES} files. `
      + "Put the rest in one zip archive.");
  }
  const bytes = new Uint8Array(await request.arrayBuffer());
  if (!bytes.length) {
    throw new ApiError(400, "development_file_empty",
      "The chosen file is empty. Please choose it again.");
  }
  if (bytes.length > DEV_MAX_FILE_BYTES) {
    throw new ApiError(413, "development_file_too_large",
      "One file can be at most 5 MB here. Send a smaller "
      + "package or split it into parts.");
  }
  const total = files.reduce(
    (sum, f) => sum + Number(f.size_bytes || 0), 0);
  if (total + bytes.length > DEV_MAX_TOTAL_BYTES) {
    throw new ApiError(413, "development_total_too_large",
      "One submission can hold at most 10 MB in total.");
  }
  const fileId = randomToken(18);
  const stored = await storeFile(env, id, fileId, bytes);
  await run(env,
    `INSERT INTO dev_submission_files
       (id, submission_id, name, ext, size_bytes, sha256,
        storage_key, base64, created_at)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)`,
    fileId, id, name, ext, bytes.length,
    await sha256BytesHex(bytes), stored.key, stored.base64,
    nowIso());
  await run(env,
    "UPDATE dev_submissions SET updated_at = ? WHERE id = ?",
    nowIso(), id);
  const fresh = await loadSubmission(env, id);
  return ok({ submission: submissionOut(
      fresh.row, fresh.files, null),
    message: `File added: ${name}. It is quarantined for `
      + "review and will not run anywhere live." }, 201);
}

/** Scan a draft's files and move it to pending Owner review.
 *  Shared by the Admin-app submit and the hosted coding tool's
 *  Submit to Owner, so both get the identical scan, log and
 *  Owner alert. Approval still never makes anything live. */
export async function finalizeSubmission(env, admin, row, files,
    ip, ctx) {
  const id = row.id;
  if (!files.length) {
    throw new ApiError(400, "submission_no_files",
      "Add at least one code file before submitting.");
  }
  const pending = await first(env,
    `SELECT COUNT(*) AS n FROM dev_submissions
     WHERE admin_id = ? AND status = 'pending'`, admin.id);
  if (Number(pending?.n || 0) >= DEV_MAX_PENDING
      && admin.role !== "owner") {
    throw new ApiError(429, "submission_pending_limit",
      "Three of your submissions are already waiting for "
      + "Owner review. Please wait for a decision first.");
  }
  // Static scan of every file, in memory only.
  const findings = [];
  const urls = new Set();
  const permissions = new Set();
  const fileReports = [];
  for (const f of files) {
    const full = await first(env,
      "SELECT * FROM dev_submission_files WHERE id = ?", f.id);
    const bytes = await readFileBytes(env, full);
    if (!bytes) {
      findings.push({ severity: "medium", category: "storage",
        label: "File bytes could not be read for scanning",
        where: f.name });
      continue;
    }
    const report = await scanDevelopmentFile(f.name, bytes);
    findings.push(...report.findings);
    report.urls.forEach((u) => urls.add(u));
    report.permissions.forEach((p) => permissions.add(p));
    fileReports.push({ name: f.name, sizeBytes: f.size_bytes,
      sha256: f.sha256, entries: report.entries });
  }
  // Declared access vs found access: anything found but not
  // declared is called out for the Owner.
  const declared = `${row.description} ${row.requested_access}`
    .toLowerCase();
  for (const perm of permissions) {
    if (!declared.includes(perm.toLowerCase())
        && !declared.includes("permission")) {
      findings.push({ severity: "medium", category: "declared",
        label: `Uses Android permission ${perm} that was not `
          + "declared in the submission text", where: "" });
    }
  }
  if (urls.size && !/http|internet|network|online|server|api/
      .test(declared)) {
    findings.push({ severity: "medium", category: "declared",
      label: "Contacts internet addresses that were not "
        + "declared in the submission text", where: "" });
  }
  const risk = riskOf(findings);
  const scan = {
    scannedAt: nowIso(),
    risk,
    findings,
    urls: [...urls].slice(0, 40),
    permissions: [...permissions].sort(),
    files: fileReports,
    limits: "Static scan only. It flags dangerous patterns, "
      + "hidden code, executables, network destinations and "
      + "data access, but it cannot prove a package is clean "
      + "and is not a full antivirus. A person must check the "
      + "code before anything is adapted or built in.",
  };
  const now = nowIso();
  await run(env,
    `UPDATE dev_submissions
     SET status = 'pending', scan_json = ?, risk = ?,
         submitted_at = ?, updated_at = ?
     WHERE id = ?`,
    JSON.stringify(scan), risk, now, now, id);
  await logSecurityEvent(env, "development_submission_sent",
    `${row.title} by ${admin.email}, risk ${risk}, `
    + `${files.length} file(s)`, ip || "");
  if (admin.role !== "owner") {
    const alert = alertOwnerOfAdminAction(env, admin,
      `submitted development for review: ${row.title} `
      + `(scan risk ${risk})`);
    if (ctx?.waitUntil) ctx.waitUntil(alert);
    else await alert;
  }
  return { scan, risk };
}

export async function developmentSubmit(request, env, id, ctx) {
  const admin = await requireSubmitter(request, env);
  const { row, files } = await loadSubmission(env, id);
  assertCanSee(admin, row);
  if (row.status !== "draft") {
    throw new ApiError(409, "submission_locked",
      "This submission has already been sent for review.");
  }
  const { scan, risk } = await finalizeSubmission(
    env, admin, row, files, clientIp(request), ctx);
  const fresh = await loadSubmission(env, id);
  return ok({ submission: submissionOut(
      fresh.row, fresh.files, scan),
    message: "Submitted for Owner review. The security scan "
      + `risk is ${risk}. Approval would only accept it for `
      + "review; nothing goes live by itself." });
}

/** Create a submission directly from in-memory files (hosted
 *  coding tool Submit to Owner). Same limits, quarantine, scan,
 *  log and Owner alert as an uploaded package. The developer
 *  gets no download/export of the submitted copy; only the
 *  Owner can download it for checking. */
export async function submitPackage(env, admin, input, ip, ctx) {
  await ensureDevelopmentTables(env);
  const title = cleanString(input.title, 120);
  const description = cleanString(input.description, 4000);
  const requestedAccess = cleanString(input.requestedAccess, 2000);
  const files = Array.isArray(input.files) ? input.files : [];
  if (!title || !description) {
    throw new ApiError(400, "submission_incomplete",
      "Write the feature name and what it does first.");
  }
  if (!files.length || files.length > DEV_MAX_FILES) {
    throw new ApiError(400, "submission_files",
      `A submission needs between 1 and ${DEV_MAX_FILES} files. `
      + "Choose the main files of the project.");
  }
  let total = 0;
  for (const f of files) {
    total += f.bytes.length;
    if (f.bytes.length > DEV_MAX_FILE_BYTES) {
      throw new ApiError(413, "development_file_too_large",
        "One file can be at most 5 MB in a submission.");
    }
    if (!ALLOWED_EXT.has(extOf(f.name))) {
      throw new ApiError(400, "development_file_type",
        "This kind of file cannot be submitted: " + f.name);
    }
  }
  if (total > DEV_MAX_TOTAL_BYTES) {
    throw new ApiError(413, "development_total_too_large",
      "One submission can hold at most 10 MB in total.");
  }
  const id = randomToken(18);
  const now = nowIso();
  await run(env,
    `INSERT INTO dev_submissions
       (id, admin_id, admin_email, admin_name, title, description,
        requested_access, status, created_at, updated_at)
     VALUES (?, ?, ?, ?, ?, ?, ?, 'draft', ?, ?)`,
    id, admin.id, admin.email, adminDisplayName(admin), title,
    description, requestedAccess, now, now);
  for (const f of files) {
    const fileId = randomToken(18);
    const stored = await storeFile(env, id, fileId, f.bytes);
    await run(env,
      `INSERT INTO dev_submission_files
         (id, submission_id, name, ext, size_bytes, sha256,
          storage_key, base64, created_at)
       VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)`,
      fileId, id, cleanFileName(f.name), extOf(f.name),
      f.bytes.length, await sha256BytesHex(f.bytes),
      stored.key, stored.base64, nowIso());
  }
  const loaded = await loadSubmission(env, id);
  const { scan, risk } = await finalizeSubmission(
    env, admin, loaded.row, loaded.files, ip, ctx);
  const fresh = await loadSubmission(env, id);
  return { submission: submissionOut(fresh.row, fresh.files, scan),
    risk };
}


export async function developmentDetail(request, env, id) {
  const admin = await requireSubmitter(request, env);
  const { row, files, scan } = await loadSubmission(env, id);
  assertCanSee(admin, row);
  return ok({ submission: submissionOut(row, files, scan) });
}

/** Safe preview material for the Admin app sandbox. Only small
 *  text/web files; the app renders HTML in an isolated WebView
 *  with no bridge, no file/content access and all network
 *  blocked, and shows other code as plain text. Executables
 *  and archives are never previewed. */
export async function developmentPreview(request, env, id, fileId) {
  const admin = await requireSubmitter(request, env);
  const { row } = await loadSubmission(env, id);
  assertCanSee(admin, row);
  const file = await first(env,
    `SELECT * FROM dev_submission_files
     WHERE id = ? AND submission_id = ?`, fileId, id);
  if (!file) {
    throw new ApiError(404, "submission_file_not_found",
      "This file was not found in the submission.");
  }
  if (!TEXT_EXT.has(file.ext) || EXECUTABLE_EXT.has(file.ext)) {
    throw new ApiError(400, "preview_not_available",
      "This kind of file is never previewed or run. The Owner "
      + "can download it for checking.");
  }
  const bytes = await readFileBytes(env, file);
  if (!bytes) {
    throw new ApiError(410, "submission_file_gone",
      "This file is no longer stored.");
  }
  const text = decodeText(bytes, 512 * 1024);
  return ok({ name: file.name, ext: file.ext,
    kind: ["html", "htm"].includes(file.ext) ? "html" : "text",
    text,
    sandbox: "Preview only: no BCW account, data, secrets or "
      + "internet access, and nothing is installed or made live." });
}

/** Owner-only download, so the Owner can hand the exact file to
 *  Muse for checking. Served quarantined: attachment + no-sniff. */
export async function developmentDownload(request, env, id, fileId) {
  const owner = await requireOwner(request, env);
  const { row } = await loadSubmission(env, id);
  const file = await first(env,
    `SELECT * FROM dev_submission_files
     WHERE id = ? AND submission_id = ?`, fileId, id);
  if (!file) {
    throw new ApiError(404, "submission_file_not_found",
      "This file was not found in the submission.");
  }
  const bytes = await readFileBytes(env, file);
  if (!bytes) {
    throw new ApiError(410, "submission_file_gone",
      "This file is no longer stored.");
  }
  await logSecurityEvent(env, "development_file_downloaded",
    `${row.title}: ${file.name} downloaded by ${owner.email}`,
    clientIp(request));
  const name = cleanFileName(file.name) || "submission-file";
  return new Response(bytes, {
    headers: {
      "content-type": "application/octet-stream",
      "content-length": String(bytes.length),
      "content-disposition":
        `attachment; filename*=UTF-8''${encodeURIComponent(name)}`,
      "x-content-type-options": "nosniff",
      "cache-control": "private, no-store",
    },
  });
}

async function decide(request, env, id, approve) {
  const owner = await requireOwner(request, env);
  const { row, files, scan } = await loadSubmission(env, id);
  if (row.status !== "pending") {
    throw new ApiError(409, "submission_not_pending",
      "Only a submission waiting for review can be decided.");
  }
  const body = await readBody(request).catch(() => ({}));
  const note = cleanString(pick(body, "note", "reason"), 1000);
  const now = nowIso();
  await run(env,
    `UPDATE dev_submissions
     SET status = ?, owner_note = ?, decided_by = ?,
         decided_at = ?, updated_at = ?
     WHERE id = ?`,
    approve ? "approved_for_review" : "rejected", note,
    owner.email, now, now, id);
  await logSecurityEvent(env,
    approve ? "development_submission_approved_for_review"
      : "development_submission_rejected",
    `${row.title} by ${row.admin_email}, decided by ${owner.email}`
    + (note ? `: ${note}` : ""), clientIp(request));
  const fresh = await loadSubmission(env, id);
  return ok({ submission: submissionOut(fresh.row, files, scan),
    message: approve
      ? "Accepted for review only. This does not make anything "
        + "live. Download the file, have it checked and adapted "
        + "to BCW's structure first."
      : "Submission rejected. Nothing was made live." });
}
export function developmentApprove(request, env, id) {
  return decide(request, env, id, true);
}
export function developmentReject(request, env, id) {
  return decide(request, env, id, false);
}

export async function developmentDelete(request, env, id) {
  const admin = await requireSubmitter(request, env);
  const { row } = await loadSubmission(env, id);
  assertCanSee(admin, row);
  if (admin.role !== "owner"
      && row.status === "approved_for_review") {
    throw new ApiError(403, "permission_denied",
      "An accepted submission can only be deleted by the Owner.");
  }
  const stored = await all(env,
    "SELECT * FROM dev_submission_files WHERE submission_id = ?",
    id);
  for (const f of stored) await deleteStored(env, f);
  await run(env,
    "DELETE FROM dev_submission_files WHERE submission_id = ?", id);
  await run(env, "DELETE FROM dev_submissions WHERE id = ?", id);
  await logSecurityEvent(env, "development_submission_deleted",
    `${row.title} by ${row.admin_email}, deleted by ${admin.email}`,
    clientIp(request));
  if (admin.role !== "owner") {
    await alertOwnerOfAdminAction(env, admin,
      `deleted a development submission: ${row.title}`);
  }
  return ok({ deleted: true,
    message: "Submission and its files are deleted." });
}
