// Community auto-deletion regression (owner phone test
// 2026-12-22 night): a member's WhatsApp group AND YouTube
// channel vanished without owner/admin deleting them. Cause:
// the lazy recheck auto-set status='removed' on a failed /
// blocked link fetch, a name difference, or community-link
// wording. Rechecks must now only flag for the Admin team,
// and deletion must stay per-item by its own id.
import { readFileSync } from "node:fs";
const src = readFileSync(new URL("./community.js",
  import.meta.url), "utf8");
const recheck = src.slice(src.indexOf("async function recheckRow"),
  src.indexOf("async function recheckRow") + 4000);
if (/status\s*=\s*'removed'/.test(recheck)
    || /status='removed'/.test(recheck)) {
  throw new Error("recheck must never auto-remove");
}
if (!recheck.includes("removed: false")
    && !recheck.includes("const removed = false")) {
  throw new Error("recheck must report removed:false");
}
// Admin remove touches only the one submission id.
if (!/WHERE id = \?/.test(src)) {
  throw new Error("admin delete must be by single id");
}
console.log("community.test.mjs: all checks passed");

// Strict per-type link validation (owner order 2026-12-24):
// each list takes only its own link type; junk is refused.
const { validateCommunityLink } = await import("./community.js");
const okLink = (type, link, want) => {
  const got = validateCommunityLink(type, link);
  if (got !== want) throw new Error(`${type} ${link} -> ${got}`);
};
const badLink = (type, link) => {
  try { validateCommunityLink(type, link); }
  catch { return; }
  throw new Error(`${type} accepted junk: ${link}`);
};
okLink("whatsapp_group",
  "https://chat.whatsapp.com/GdiPEZUJaSeK3O4hQbQaeU",
  "https://chat.whatsapp.com/GdiPEZUJaSeK3O4hQbQaeU");
okLink("whatsapp_channel",
  "https://whatsapp.com/channel/0029VaC4LCD4dTnG7AWQlS2a",
  "https://whatsapp.com/channel/0029VaC4LCD4dTnG7AWQlS2a");
okLink("youtube_channel", "https://www.youtube.com/@blindcommunicationworld",
  "https://www.youtube.com/@blindcommunicationworld");
badLink("whatsapp_group",
  "https://whatsapp.com/channel/0029VaC4LCD4dTnG7AWQlS2a");
badLink("whatsapp_channel",
  "https://chat.whatsapp.com/GdiPEZUJaSeK3O4hQbQaeU");
badLink("youtube_channel",
  "https://whatsapp.com/channel/0029VaC4LCD4dTnG7AWQlS2a");
badLink("whatsapp_channel", "https://www.youtube.com/@somechannel");
badLink("youtube_channel", "https://youtu.be/abcdefghijk");
badLink("youtube_channel", "https://www.youtube.com/watch?v=abcdefghijk");
badLink("whatsapp_group", "https://chat.whatsapp.com/short");
badLink("whatsapp_channel", "https://whatsapp.com/channel/abc");
badLink("whatsapp_group", "join my group https://chat.whatsapp.com/GdiPEZUJaSeK3O4hQbQaeU");
badLink("youtube_channel", "https://example.com/@somechannel");
console.log("community link validation: all checks passed");
