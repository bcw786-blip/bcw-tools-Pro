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
  return {
    userAgent: ua, platform, os, model,
    language: navigator.language || "",
    screen: `${window.screen.width}x${window.screen.height}`,
    timezone: (Intl.DateTimeFormat().resolvedOptions().timeZone) || "",
  };
}
export function deviceSummary(d) {
  if (!d) return "";
  if (typeof d === "string") return d;
  return [d.model, d.os, d.platform].filter(Boolean).join(", ") || d.userAgent || "";
}
