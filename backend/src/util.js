// Shared helpers: responses, validation, hashing (WebCrypto), tokens,
// exact-substring search, and Pakistan-time dates. No secrets live here.
import { normalizeCountryCode } from "./country.js";

export class ApiError extends Error {
  constructor(status, code, message, extra = {}) {
    super(message);
    this.status = status;
    this.code = code;
    this.extra = extra;
  }
}

export function json(data, status = 200, extraHeaders = {}) {
  return new Response(JSON.stringify(data), {
    status,
    headers: { "content-type": "application/json; charset=utf-8", ...extraHeaders },
  });
}

export function ok(data = {}, status = 200, extraHeaders = {}) {
  return json({ ok: true, ...data }, status, extraHeaders);
}

export function fail(err) {
  const status = err instanceof ApiError ? err.status : 500;
  const code = err instanceof ApiError ? err.code : "internal_error";
  const message =
    err instanceof ApiError ? err.message : "Something went wrong. Please try again later.";
  const extra = err instanceof ApiError ? err.extra : {};
  if (status >= 500) console.error("api_error", code, err && err.message);
  // `message` is duplicated at top level so simple clients can read it directly.
  return json({ ok: false, error: { code, message }, message, ...extra }, status);
}

export async function readBody(request, maxBytes = 1_100_000) {
  const text = await request.text();
  if (!text) return {};
  if (text.length > maxBytes) {
    throw new ApiError(413, "body_too_large", "The request is too large.");
  }
  try {
    const parsed = JSON.parse(text);
    if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
      throw new Error("not an object");
    }
    return parsed;
  } catch {
    throw new ApiError(400, "invalid_json", "Request body must be a JSON object.");
  }
}

// ---------- Normalisation / validation ----------

export function normalizeEmail(value) {
  return String(value ?? "").trim().toLowerCase();
}

export function isValidEmail(email) {
  return /^[^\s@]+@[^\s@]+\.[^\s@]{2,}$/.test(email) && email.length <= 254;
}

/** Keep a leading + and digits only, e.g. "+92 300-1234567" -> "+923001234567". */
export function normalizeWhatsapp(value) {
  const raw = String(value ?? "").trim();
  const digits = raw.replace(/\D/g, "");
  if (!digits) return "";
  return (raw.startsWith("+") || raw.startsWith("00") ? "+" : "") + digits.replace(/^00/, "");
}

const DIAL_BY_COUNTRY = {PK:"92",IN:"91",BD:"880",AF:"93",NP:"977",LK:"94",AE:"971",SA:"966",QA:"974",KW:"965",OM:"968",BH:"973",GB:"44",US:"1",CA:"1"};
/** Correct a WhatsApp number using known country. Returns
 * {number:"+923...", digits:"923...", valid, warning}. Never guesses
 * when country/length is ambiguous. */
export function correctWhatsapp(value, countryCode="") {
  const raw=String(value??"").trim();
  let digits=raw.replace(/\D/g,"");
  const dial=DIAL_BY_COUNTRY[String(countryCode||"").toUpperCase()]||"";
  const bad=(warning)=>({number:"",digits:"",valid:false,warning});
  if(!digits) return bad("WhatsApp number is empty.");
  if(raw.startsWith("+")||digits.startsWith("00")) {
    digits=digits.replace(/^00/,"");
    // trunk 0 written after dial code, e.g. +92 0300...
    if(dial&&digits.startsWith(dial+"0")) digits=dial+digits.slice(dial.length+1);
    if(digits.length<10||digits.length>15) return bad("WhatsApp number length looks wrong: +"+digits+". Check it before opening WhatsApp.");
    return {number:"+"+digits,digits,valid:true,warning:""};
  }
  if(dial&&digits.startsWith(dial)&&digits.length>=dial.length+9&&digits.length<=dial.length+11) {
    let d=digits; if(d.startsWith(dial+"0")) d=dial+d.slice(dial.length+1);
    return {number:"+"+d,digits:d,valid:true,warning:""};
  }
  if(digits.startsWith("0")) {
    if(!dial) return bad("WhatsApp number starts with 0 but the member country is not known, so the country code cannot be added safely.");
    const sub=digits.slice(1);
    if(sub.length<9||sub.length>11) return bad("WhatsApp number length looks wrong: "+raw+". Check it before opening WhatsApp.");
    const d=dial+sub; return {number:"+"+d,digits:d,valid:true,warning:""};
  }
  if(dial&&digits.length>=9&&digits.length<=11) {
    const d=dial+digits; return {number:"+"+d,digits:d,valid:true,warning:""};
  }
  if(digits.length>=11&&digits.length<=15) return {number:"+"+digits,digits,valid:true,warning:""};
  return bad("WhatsApp number looks incomplete or ambiguous: "+raw+". Check it before opening WhatsApp.");
}
export function isValidWhatsapp(whatsapp) {
  const digits = whatsapp.replace(/\D/g, "");
  return digits.length >= 10 && digits.length <= 15;
}

export function cleanString(value, max = 500) {
  return String(value ?? "").trim().slice(0, max);
}

/** Accept camelCase or snake_case keys from different clients. */
export function pick(body, ...names) {
  for (const name of names) {
    if (body[name] !== undefined && body[name] !== null && body[name] !== "") return body[name];
  }
  return undefined;
}

export function deviceFields(body) {
  const info =
    body.deviceInfo && typeof body.deviceInfo === "object"
      ? body.deviceInfo
      : body.device && typeof body.device === "object"
        ? body.device
        : {};
  const get = (...names) => cleanString(pick(body, ...names) ?? pick(info, ...names) ?? "", 300);
  const deviceName = get("deviceName", "device_name", "model", "deviceModel");
  const os = get("os", "operatingSystem", "platform");
  return {
    deviceId: get("deviceId", "device_id"),
    deviceName,
    deviceCompany: get("deviceCompany", "device_company", "company", "brand", "manufacturer")
      || companyFromModel(deviceName),
    os,
    osVersion: get("osVersion", "os_version") || ((os.match(/Android\s+([\d.]+)/i) || [])[1] || ""),
    appVersion: get("appVersion", "app_version"),
    language: get("language", "lang"),
    infoJson: JSON.stringify(info).slice(0, 4000),
  };
}

// ---------- Exact contiguous substring search ----------
// Search is deliberately NOT tokenised/fuzzy: the whole query must appear,
// character for character (case-insensitively), inside one field.
// "ahmad khan" matches "Ahmad Khan" but not "Ahmad ... Khan" with words between,
// and "khan ahmad" does not match "Ahmad Khan".

export function normalizeSearch(value) {
  return String(value ?? "").toLowerCase().replace(/\s+/g, " ").trim();
}

export function exactSubstringMatch(fields, query) {
  const q = normalizeSearch(query);
  if (!q) return true;
  return fields.some((f) => normalizeSearch(f).includes(q));
}

/**
 * One lower-cased search column per user. Fields are joined with "\n" so a
 * query can never match across a field boundary. SQL uses instr(search_text, ?)
 * with the JS-normalised query, which is an exact contiguous substring test.
 */
export function buildSearchText(fields) {
  return fields.map((f) => normalizeSearch(f)).filter(Boolean).join("\n");
}

// ---------- Dates ----------

export function nowIso() {
  return new Date().toISOString();
}

/** Calendar date (YYYY-MM-DD) in Pakistan time, regardless of server timezone. */
export function pakistanDate(date = new Date()) {
  return new Intl.DateTimeFormat("en-CA", {
    timeZone: "Asia/Karachi",
    year: "numeric",
    month: "2-digit",
    day: "2-digit",
  }).format(date);
}

export function addMinutesIso(minutes) {
  return new Date(Date.now() + minutes * 60_000).toISOString();
}

// ---------- Crypto (WebCrypto) ----------

const enc = new TextEncoder();

function toBase64Url(bytes) {
  let bin = "";
  for (const b of bytes) bin += String.fromCharCode(b);
  return btoa(bin).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

function fromBase64Url(str) {
  const b64 = str.replace(/-/g, "+").replace(/_/g, "/") + "=".repeat((4 - (str.length % 4)) % 4);
  const bin = atob(b64);
  return Uint8Array.from(bin, (c) => c.charCodeAt(0));
}

export function randomToken(bytes = 32) {
  return toBase64Url(crypto.getRandomValues(new Uint8Array(bytes)));
}

export function randomCode() {
  // Rejection sampling so every 6-digit code is equally likely.
  const limit = Math.floor(0xffffffff / 1_000_000) * 1_000_000;
  const buf = new Uint32Array(1);
  do {
    crypto.getRandomValues(buf);
  } while (buf[0] >= limit);
  return String(buf[0] % 1_000_000).padStart(6, "0");
}

export async function sha256Hex(text) {
  const digest = await crypto.subtle.digest("SHA-256", enc.encode(text));
  return [...new Uint8Array(digest)].map((b) => b.toString(16).padStart(2, "0")).join("");
}

/** Hash of a short-lived 6-digit code. CODE_PEPPER is an optional Worker secret. */
export async function hashCode(env, scope, code) {
  return sha256Hex(`${scope}:${code}:${env.CODE_PEPPER || ""}`);
}

const PBKDF2_ITERATIONS = 100_000; // stored per-hash, so it can be raised later

export async function hashPassword(password) {
  const salt = crypto.getRandomValues(new Uint8Array(16));
  const key = await crypto.subtle.importKey("raw", enc.encode(password), "PBKDF2", false, [
    "deriveBits",
  ]);
  const bits = await crypto.subtle.deriveBits(
    { name: "PBKDF2", hash: "SHA-256", salt, iterations: PBKDF2_ITERATIONS },
    key,
    256,
  );
  return `pbkdf2-sha256$${PBKDF2_ITERATIONS}$${toBase64Url(salt)}$${toBase64Url(new Uint8Array(bits))}`;
}

export function timingSafeEqual(a, b) {
  const x = enc.encode(String(a));
  const y = enc.encode(String(b));
  if (x.length !== y.length) return false;
  let diff = 0;
  for (let i = 0; i < x.length; i++) diff |= x[i] ^ y[i];
  return diff === 0;
}

export async function verifyPassword(password, stored) {
  if (!stored || typeof stored !== "string") return false;
  const parts = stored.split("$");
  if (parts.length !== 4 || parts[0] !== "pbkdf2-sha256") return false;
  const iterations = Number(parts[1]);
  if (!Number.isInteger(iterations) || iterations < 1_000 || iterations > 2_000_000) return false;
  let salt, expected;
  try {
    salt = fromBase64Url(parts[2]);
    expected = fromBase64Url(parts[3]);
  } catch {
    return false;
  }
  const key = await crypto.subtle.importKey("raw", enc.encode(password), "PBKDF2", false, [
    "deriveBits",
  ]);
  const bits = await crypto.subtle.deriveBits(
    { name: "PBKDF2", hash: "SHA-256", salt, iterations },
    key,
    expected.length * 8,
  );
  return timingSafeEqual(toBase64Url(new Uint8Array(bits)), parts[3]);
}

export function validatePassword(password, label = "Password") {
  if (typeof password !== "string" || password.length < 8) {
    throw new ApiError(400, "weak_password",
      `${label} must be at least 8 characters long. `
      + "پاس ورڈ کم از کم 8 حروف کا ہونا چاہیے۔");
  }
  if (password.length > 200) {
    throw new ApiError(400, "weak_password", `${label} is too long.`);
  }
}

/**
 * Admin recovery key rules: a long memorable phrase is welcome, but it must
 * not be guessable from the app/channel name and must not be trivially weak.
 */
export function validateRecoveryKey(key) {
  const value = String(key ?? "");
  const squashed = value.toLowerCase().replace(/[^a-z0-9]/g, "");
  const banned = ["bcwtoolspro", "bcwtools", "blindcommunicationworld", "bcw", "password", "admin"];
  const weak =
    value.length < 12 ||
    value.length > 200 ||
    banned.some((b) => squashed === b || (squashed.startsWith(b) && squashed.length < b.length + 6)) ||
    /^(.)\1+$/.test(value) ||
    new Set(value.toLowerCase()).size < 6 ||
    !(/[0-9]/.test(value) || /[^A-Za-z0-9 ]/.test(value) || value.length >= 20);
  if (weak) {
    throw new ApiError(
      400,
      "weak_recovery_key",
      "Recovery key is too weak. Use at least 12 characters (a long memorable phrase is fine), " +
        "include a number or symbol unless it is 20+ characters, and do not base it on the app name.",
    );
  }
}

export function clientIp(request) {
  return (
    request.headers.get("cf-connecting-ip") ||
    (request.headers.get("x-forwarded-for") || "").split(",")[0].trim() ||
    "unknown"
  );
}

export function bearerToken(request) {
  const header = request.headers.get("authorization") || "";
  const match = header.match(/^Bearer\s+(.+)$/i);
  return match ? match[1].trim() : "";
}

// Brand from model name when the WebView does not report a company.
export function companyFromModel(model) {
  const m = String(model || "");
  if (/^(SM-|GT-|Galaxy)/i.test(m)) return "Samsung";
  if (/^(Redmi|Mi\b|Xiaomi|POCO|M2\d|22\d)/i.test(m)) return "Xiaomi";
  if (/^(CPH|OPPO|A\d{2}\b)/i.test(m)) return "OPPO";
  if (/^(V\d{4}|vivo)/i.test(m)) return "vivo";
  if (/^(RMX|realme)/i.test(m)) return "realme";
  if (/^(Infinix|X\d{3})/i.test(m)) return "Infinix";
  if (/^(TECNO|Spark|Camon)/i.test(m)) return "TECNO";
  if (/^(HUAWEI|Honor|HLK|JNY)/i.test(m)) return "Huawei";
  if (/^(Pixel)/i.test(m)) return "Google";
  if (/^(OnePlus|CPH2|LE2|NE2)/i.test(m)) return "OnePlus";
  if (/^(Nokia|TA-)/i.test(m)) return "Nokia";
  if (/^(iPhone|iPad)/i.test(m)) return "Apple";
  return "";
}
// Approximate location from the internet connection (Cloudflare cf).
// City/region/country only: no GPS, no exact location, no permission.
// cf.country is a 2-letter ISO code ("PK"); it is stored on the user
// (users.last_country) and the visit (visits.country) at register /
// login / visit, and BCW Admin shows it as the country name (see
// country.js). Tor/unknown codes (T1/XX) normalise to "" so Admin
// honestly falls back to the phone dial code, then "not known yet".
export function locationFields(request) {
  const cf = (request && request.cf) || {};
  return {
    city: cleanString(cf.city || "", 100),
    region: cleanString(cf.region || "", 100),
    country: normalizeCountryCode(cf.country || ""),
    timezone: cleanString(cf.timezone || "", 60),
  };
}

export function gpsFields(body) {
  const lat = Number(body.gpsLat), lng = Number(body.gpsLng);
  const ok = Number.isFinite(lat) && Number.isFinite(lng)
    && Math.abs(lat) <= 90 && Math.abs(lng) <= 180 && (lat || lng);
  return {
    userCity: cleanString(pick(body, "city", "userCity", "user_city") ?? "", 100),
    gpsCity: cleanString(pick(body, "gpsCity", "gps_city") ?? "", 100),
    gpsLat: ok ? Math.round(lat * 100) / 100 : null,
    gpsLng: ok ? Math.round(lng * 100) / 100 : null,
  };
}
