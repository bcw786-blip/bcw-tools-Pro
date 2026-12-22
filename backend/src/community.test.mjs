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
