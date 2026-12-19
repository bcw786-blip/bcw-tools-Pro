// Changelog pending-list + wording test (2026-12-19).
// Run: node backend/src/changelog.test.mjs   (from repo root)
//      node src/changelog.test.mjs             (from backend/)
//
// Guards the owner rules: the update screen shows ONLY the pending
// entries the installed build has not seen yet (per-app versionCodes,
// skipped versions cumulative, each once, capped at the offered
// update, never the whole history), Account keeps the full list, and
// every entry old and new is plain problem/fix wording in English +
// Urdu with no internal/provider/method/code/server detail. The
// bundled copy in shell/src/Changelog.java must match this list
// exactly, including the per-app seq maps.
import assert from "node:assert";
import { readFileSync } from "node:fs";
import { CHANGELOG, INSTALLED_SEQ, changesSince, installedSeq }
  from "./changelog.js";

const versions = (list) => list.map((e) => e.version);

// --- pending list, per app ---
// Admin vc34 is 2.5.9: updating to Admin vc38 (2.6.0) shows only 2.6.0,
// even though public vc34 is the older 2.5.6.
assert.deepEqual(versions(changesSince(34, "admin", 38)), ["2.6.0"]);
// Admin who skipped 2.5.7-2.5.9 sees them all together, once each.
assert.deepEqual(versions(changesSince(31, "admin", 38)),
  ["2.6.0", "2.5.9", "2.5.8", "2.5.7"]);
// Already on the offered update: nothing pending.
assert.deepEqual(changesSince(38, "admin", 38), []);
assert.deepEqual(changesSince(37, "public", 37), []);
// Public vc36 -> vc37 shows only 2.5.9, never the Admin-only 2.6.0
// entry that sits above it in the shared history.
assert.deepEqual(versions(changesSince(36, "public", 37)), ["2.5.9"]);
// Public skipped versions stay cumulative.
assert.deepEqual(versions(changesSince(34, "public", 37)),
  ["2.5.9", "2.5.8", "2.5.7"]);
// Same versionCode, different release per app.
assert.equal(installedSeq(34, "admin"), 34);
assert.equal(installedSeq(34, "public"), 31);
assert.equal(installedSeq(24, "admin"), 23); // Admin 2.4.0
assert.equal(installedSeq(23, "admin"), 20); // Admin 2.3.0
// OTA-era: vc6 has only seen 1.3, so 1.4.0/1.4.1 still show.
assert.ok(versions(changesSince(6, "public", 37)).includes("1.4.0"));
assert.ok(versions(changesSince(6, "public", 37)).includes("1.4.1"));
// Missing/unusable installed versionCode: empty, never full history.
assert.deepEqual(changesSince(null, "admin", 38), []);
assert.deepEqual(changesSince(undefined, "public"), []);
assert.deepEqual(changesSince(0, "admin", 38), []);
assert.deepEqual(changesSince("x", "public", 37), []);
// No duplicates, newest first, in every pending list.
for (const app of ["public", "admin"]) {
  for (let vc = 5; vc <= 38; vc++) {
    const list = changesSince(vc, app, 38);
    const seqs = list.map((e) => e.seq);
    assert.equal(new Set(seqs).size, seqs.length, `${app} vc${vc} dup`);
    assert.deepEqual(seqs, [...seqs].sort((a, b) => b - a),
      `${app} vc${vc} order`);
  }
}

// --- entry shape + plain wording ---
const BANNED = [
  /server/i, /engine/i, /transceiver/i, /negotiat/i, /shrink/i,
  /\bR8\b/, /hardware/i, /kraken/i, /tesseract/i, /cloudflare/i,
  /firebase/i, /base64/i, /hosting/i, /\bcache/i, /ocr/i,
  /code protection/i, /background thread/i, /object/i,
  /(^|\s)سرور(\s|۔|،)/, /انجن/, /ہارڈویئر/, /ماڈل/,
];
const seqs = CHANGELOG.map((e) => e.seq);
assert.deepEqual(seqs, [...seqs].sort((a, b) => b - a), "newest first");
assert.equal(new Set(seqs).size, seqs.length, "unique seq");
for (const e of CHANGELOG) {
  assert.ok(e.version && e.date && e.changes && e.changesUr,
    `entry ${e.seq} complete`);
  assert.ok(/[؀-ۿ]/.test(e.changesUr), `entry ${e.seq} Urdu script`);
  for (const re of BANNED) {
    assert.ok(!re.test(e.changes), `entry ${e.version} EN banned ${re}`);
    assert.ok(!re.test(e.changesUr), `entry ${e.version} UR banned ${re}`);
  }
}

// --- bundled Java copy matches exactly (text + seq maps) ---
const java = readFileSync(new URL(
  "../../shell/src/Changelog.java", import.meta.url), "utf8");
const str = '"(?:[^"\\\\]|\\\\.)*"';
const entryRe = new RegExp(
  `a\\.put\\(entry\\((${str}), (\\d+), (${str}),\\s*\\n\\s*(${str}),`
  + `\\s*\\n\\s*(${str})\\)\\);`, "g");
const bundled = [...java.matchAll(entryRe)].map((m) => ({
  version: JSON.parse(m[1]), seq: Number(m[2]), date: JSON.parse(m[3]),
  changes: JSON.parse(m[4]), changesUr: JSON.parse(m[5]),
}));
assert.equal(bundled.length, CHANGELOG.length, "bundled entry count");
for (let i = 0; i < CHANGELOG.length; i++) {
  const e = CHANGELOG[i], b = bundled[i];
  assert.deepEqual(
    [b.version, b.seq, b.date, b.changes, b.changesUr],
    [e.version, e.seq, e.date, e.changes, e.changesUr],
    `bundled mirror seq ${e.seq}`);
}
for (const [app, name] of [["public", "PUBLIC_SEQ"],
                           ["admin", "ADMIN_SEQ"]]) {
  const block = java.match(new RegExp(
    `${name} = \\{([\\s\\S]*?)\\};`))[1];
  const pairs = {};
  for (const m of block.matchAll(/\{(\d+), (\d+)\}/g)) {
    pairs[Number(m[1])] = Number(m[2]);
  }
  assert.deepEqual(pairs, INSTALLED_SEQ[app], `${name} mirror`);
}

console.log("changelog.test.mjs: all checks passed ("
  + CHANGELOG.length + " entries)");
