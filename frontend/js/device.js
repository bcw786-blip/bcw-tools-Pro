// device.js - automatic device information sent with register/login/visits,
// so device/company/OS are known and duplicate registrations can be spotted.
// Only what the browser itself reports; nothing is guessed beyond parsing.
export function deviceInfo() {
  const ua = navigator.userAgent || "";
  const platform = (navigator.userAgentData && navigator.userAgentData.platform) || navigator.platform || "";
  let os = "Unknown";
  if (/Android/i.test(ua)) os = "Android" + ((ua.match(/Android ([\d.]+)/) || [])[1] ? " " + ua.match(/Android ([\d.]+)/)[1] : "");
  else if (/iPhone|iPad|iPod/i.test(ua)) os = "iOS";
  else if (/Windows/i.test(ua)) os = "Windows";
  else if (/Mac OS/i.test(ua)) os = "macOS";
  else if (/Linux/i.test(ua)) os = "Linux";
  // Android model is often in the UA, e.g. "; SM-A125F Build/..."
  let model = "";
  const m = ua.match(/;\s*([^;)]+?)\s+Build\//);
  if (m) model = m[1].trim();
  const company =
    /^SM-|^GT-|Galaxy/i.test(model) ? "Samsung" :
    /Redmi|Xiaomi|POCO|^Mi\b/i.test(model) ? "Xiaomi" :
    /OPPO|^CPH/i.test(model) ? "OPPO" :
    /vivo|^V\d{4}/i.test(model) ? "vivo" :
    /realme|^RMX/i.test(model) ? "realme" :
    /Infinix/i.test(model) ? "Infinix" :
    /TECNO|Spark|Camon/i.test(model) ? "TECNO" :
    /Pixel/i.test(model) ? "Google" :
    /iPhone|iPad/i.test(model) ? "Apple" : "";
  return {
    userAgent: ua, platform, os, model, company,
    osVersion: (os.match(/Android\s+([\d.]+)/i) || [])[1] || "",
    language: navigator.language || "",
    screen: `${window.screen.width}x${window.screen.height}`,
    timezone: (Intl.DateTimeFormat().resolvedOptions().timeZone) || "",
  };
}
export function deviceSummary(d) {
  if (!d) return "";
  if (typeof d === "string") return d;
  return [d.company, d.model, d.os].filter(Boolean).join(", ") || d.userAgent || "";
}

// Location choice is asked ONCE (register screen), remembered here.
// Declining never blocks the app; approximate connection city is used.
export function locationChoice() {
  try { return localStorage.getItem("bcw_location_choice") || ""; } catch { return ""; }
}
export function storedGps() {
  try { return JSON.parse(localStorage.getItem("bcw_gps") || "null"); } catch { return null; }
}
export async function requestGpsOnce() {
  try { localStorage.setItem("bcw_location_choice", "asked"); } catch {}
  if (window.BCWNative && BCWNative.requestPermission) {
    try { BCWNative.requestPermission("android.permission.ACCESS_FINE_LOCATION"); } catch {}
    await new Promise((r) => setTimeout(r, 1200));
  }
  const pos = await new Promise((resolve, reject) => {
    if (!navigator.geolocation) return reject(new Error("no geolocation"));
    navigator.geolocation.getCurrentPosition(resolve, reject,
      { timeout: 15000, maximumAge: 600000 });
  });
  const lat = Math.round(pos.coords.latitude * 100) / 100;
  const lng = Math.round(pos.coords.longitude * 100) / 100;
  let city = "";
  try {
    const r = await fetch(`https://api.bigdatacloud.net/data/reverse-geocode-client?latitude=${lat}&longitude=${lng}&localityLanguage=en`);
    const j = await r.json();
    city = j.city || j.locality || j.principalSubdivision || "";
  } catch {}
  const gps = { gpsCity: city, gpsLat: lat, gpsLng: lng };
  try {
    localStorage.setItem("bcw_gps", JSON.stringify(gps));
    localStorage.setItem("bcw_location_choice", "granted");
  } catch {}
  return gps;
}
export function declineLocation() {
  try { localStorage.setItem("bcw_location_choice", "declined"); } catch {}
}

// WhatsApp dial-code hint for the register screen: guess the country
// from the device timezone first, then the language region, so the
// example number starts with the right code. It is only an example —
// the user always types their full number with country code.
// Default +92 (Pakistan, most members).
const DIAL_BY_COUNTRY = {
  PK: "+92", IN: "+91", BD: "+880", AE: "+971", SA: "+966",
  GB: "+44", US: "+1",
};
const COUNTRY_BY_TIMEZONE = {
  "Asia/Karachi": "PK",
  "Asia/Kolkata": "IN", "Asia/Calcutta": "IN",
  "Asia/Dhaka": "BD",
  "Asia/Dubai": "AE",
  "Asia/Riyadh": "SA",
  "Europe/London": "GB",
  "America/New_York": "US", "America/Chicago": "US",
  "America/Denver": "US", "America/Phoenix": "US",
  "America/Los_Angeles": "US", "America/Anchorage": "US",
  "Pacific/Honolulu": "US", "America/Detroit": "US",
};
export function detectDialCode(timeZone, language) {
  const tz = timeZone !== undefined ? timeZone
    : (typeof Intl !== "undefined"
      ? Intl.DateTimeFormat().resolvedOptions().timeZone : "");
  const lang = language !== undefined ? language
    : (typeof navigator !== "undefined" ? navigator.language : "");
  const byTz = COUNTRY_BY_TIMEZONE[String(tz || "")];
  if (byTz) return DIAL_BY_COUNTRY[byTz];
  const region = String(lang || "").split(/[-_]/)[1]?.toUpperCase() || "";
  return DIAL_BY_COUNTRY[region] || "+92";
}
