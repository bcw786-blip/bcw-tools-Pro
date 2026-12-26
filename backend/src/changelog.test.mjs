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
import { CHANGELOG, INSTALLED_SEQ,
  changelogFor, changesSince, installedSeq, featureOpeningNote }
  from "./changelog.js";
import { FEATURE_KEYS, FEATURE_DEFAULTS, FEATURE_TESTER_DEFAULTS,
  NEW_BUNDLE_FEATURE_KEYS } from "./db.js";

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

// --- two audiences: tester notes never reach the public ---
const TESTING_WORDING = [
  /while the admin team tests/i, /Coming soon for testing/i,
  /first tested by the admin team/i, /tester/i,
  /ایڈمن ٹیم[^۔]*جانچ/, /جانچ کے لیے ابھی Coming soon/,
  /جانچ کے دوران Coming soon/, /ٹیسٹر/,
];
for (const e of changelogFor("public")) {
  assert.ok(!("testerChanges" in e) && !("testerChangesUr" in e),
    `public seq ${e.seq} tester fields stripped`);
  for (const re of TESTING_WORDING) {
    assert.ok(!re.test(e.changes), `public ${e.version} EN ${re}`);
    assert.ok(!re.test(e.changesUr), `public ${e.version} UR ${re}`);
  }
}
// Tester audience keeps the staged wording where an entry has it,
// and falls back to the public text where it does not.
const testerList = changelogFor("tester", null, "admin");
for (let i = 0; i < CHANGELOG.length; i++) {
  assert.equal(testerList[i].changes,
    CHANGELOG[i].testerChanges || CHANGELOG[i].changes);
  assert.equal(testerList[i].changesUr,
    CHANGELOG[i].testerChangesUr || CHANGELOG[i].changesUr);
  assert.ok(!("testerChanges" in testerList[i]));
  // Tester fields come as an EN+UR pair or not at all.
  assert.equal(Boolean(CHANGELOG[i].testerChanges),
    Boolean(CHANGELOG[i].testerChangesUr),
    `tester pair seq ${CHANGELOG[i].seq}`);
}
assert.ok(testerList.some((e) => /while the admin team tests/i
  .test(e.changes)), "tester wording retained for testers");
// Pending list honours audience: staged tester vs made-public.
const staged = changesSince(47, "public", 53, "tester");
const madePublic = changesSince(47, "public", 53, "public");
assert.ok(staged.some((e) => /while the admin team tests/i
  .test(e.changes)), "staged pending shows tester notes");
for (const e of madePublic) {
  for (const re of TESTING_WORDING) {
    assert.ok(!re.test(e.changes + e.changesUr),
      `made-public ${e.version} clean`);
  }
}
// Real Admin-team user features stay in the public notes.
assert.ok(changelogFor("public").some((e) =>
  /Message Admin team/.test(e.changes)), "Message Admin team stays");
assert.ok(changelogFor("public").some((e) =>
  /request password help from the Admin team/.test(e.changes)),
  "password help stays");

// --- feature parts: closed features stay out of public notes ---
// Parts join back to the full public/tester text exactly, every
// tagged feature has an opening-note name, and tester fields pair.
import { FEATURE_NOTE_NAMES } from "./changelog.js";
for (const e of CHANGELOG) {
  if (!e.parts) continue;
  assert.equal(e.parts.map((p) => p.text).join(" "), e.changes,
    `parts join EN seq ${e.seq}`);
  assert.equal(e.parts.map((p) => p.textUr).join(" "), e.changesUr,
    `parts join UR seq ${e.seq}`);
  assert.equal(
    e.parts.map((p) => p.testerText || p.text).join(" "),
    e.testerChanges || e.changes, `parts join tester EN ${e.seq}`);
  assert.equal(
    e.parts.map((p) => p.testerTextUr || p.textUr).join(" "),
    e.testerChangesUr || e.changesUr, `parts join tester UR ${e.seq}`);
  for (const p of e.parts) {
    if (p.feature) assert.ok(FEATURE_NOTE_NAMES[p.feature],
      `opening name for ${p.feature}`);
    assert.ok(!("parts" in changelogFor("public")[0]));
  }
}
// Cash + Document Reader closed, Voice Room open: public pending
// for a 2.8.6 user keeps only the general parts, no Cash/Document
// Reader mention, and cash-only entries vanish entirely.
const closed = { "tool:cash-reader": "off",
  "tool:document-reader": "hidden", "live-voice-room": "on" };
const pubPending = changesSince(47, "public", 54, "public", closed);
assert.deepEqual(versions(pubPending),
  ["2.9.3", "2.9.2", "2.8.9", "2.8.8"]);
for (const e of pubPending) {
  assert.ok(!/Cash Reader|Document Reader/.test(e.changes),
    `closed feature out of public ${e.version}`);
  assert.ok(!/Cash Reader|Document Reader/.test(e.changesUr),
    `closed feature out of public UR ${e.version}`);
}
assert.ok(/Forgot password/.test(pubPending[0].changes),
  "general part stays");
assert.ok(/Registration:/.test(pubPending[1].changes),
  "general part stays 2.9.2");
// Tester pending still sees every part, with tester wording.
const testerPending = changesSince(47, "public", 54, "tester", closed);
assert.deepEqual(versions(testerPending),
  ["2.9.3", "2.9.2", "2.9.1", "2.9.0", "2.8.9", "2.8.8", "2.8.7"]);
assert.ok(/Cash Reader/.test(testerPending[0].changes));
assert.ok(/while the admin team tests/.test(testerPending[1].changes));
// Turning a feature On brings its parts back by itself.
const open = { ...closed, "tool:cash-reader": "on",
  "tool:document-reader": "on" };
const openPending = changesSince(47, "public", 54, "public", open);
assert.deepEqual(versions(openPending),
  ["2.9.3", "2.9.2", "2.9.1", "2.9.0", "2.8.9", "2.8.8", "2.8.7"]);
assert.ok(/Document Reader problems fixed/.test(openPending[1].changes));
for (const e of openPending) {
  for (const re of TESTING_WORDING) {
    assert.ok(!re.test(e.changes + e.changesUr),
      `open public ${e.version} clean`);
  }
}
// No state map = full public text (bundled mirror behaviour).
assert.ok(changelogFor("public").every((e) =>
  e.app !== "admin" && !(e.seq >= 62 && e.seq % 2 === 0)),
  "Admin entries out of public What's new");
assert.equal(changelogFor("public", null, "admin").length,
  CHANGELOG.length);
// Opening note: unannounced parts once, then only the short line.
const cashNote = featureOpeningNote("tool:cash-reader", 0);
assert.ok(cashNote.text.startsWith(
  "Cash Reader is now open for everyone."));
assert.ok(/counting now gives a full summary/.test(cashNote.text));
assert.ok(/اب سب کے لیے کھل گیا ہے/.test(cashNote.textUr));
assert.equal(cashNote.seq, 51);
const cashAgain = featureOpeningNote("tool:cash-reader", cashNote.seq);
assert.equal(cashAgain.parts, 0);
assert.equal(cashAgain.text, "Cash Reader is now open for everyone.");
const docNote = featureOpeningNote("tool:document-reader", 0);
assert.ok(/Document Reader problems fixed/.test(docNote.text));
assert.equal(featureOpeningNote("tool:calculator", 0), null);

// --- v2.11.1 entry: active, staged testers-only ---
const NEXT_CHANGELOG_ENTRY = CHANGELOG.find((e) => e.version === "2.11.1");
assert.equal(NEXT_CHANGELOG_ENTRY.version, "2.11.1");
assert.ok(versions(changelogFor("tester")).includes("2.11.1"),
  "2.11.1 served to testers");
assert.equal(NEXT_CHANGELOG_ENTRY.parts.map((p) => p.text)
  .join(" "), NEXT_CHANGELOG_ENTRY.changes,
  "next parts join EN");
assert.equal(NEXT_CHANGELOG_ENTRY.parts.map((p) => p.textUr)
  .join(" "), NEXT_CHANGELOG_ENTRY.changesUr,
  "next parts join UR");
assert.equal(NEXT_CHANGELOG_ENTRY.parts
  .map((p) => p.testerText || p.text).join(" "),
  NEXT_CHANGELOG_ENTRY.testerChanges, "next parts join tester EN");
assert.equal(NEXT_CHANGELOG_ENTRY.parts
  .map((p) => p.testerTextUr || p.textUr).join(" "),
  NEXT_CHANGELOG_ENTRY.testerChangesUr,
  "next parts join tester UR");
for (const part of NEXT_CHANGELOG_ENTRY.parts) {
  if (part.feature) {
    assert.ok(FEATURE_NOTE_NAMES[part.feature],
      `next opening name for ${part.feature}`);
    assert.ok(FEATURE_KEYS.includes(part.feature),
      `next part feature is a real key: ${part.feature}`);
  }
}
for (const re of BANNED) {
  assert.ok(!re.test(NEXT_CHANGELOG_ENTRY.changes),
    `next EN banned ${re}`);
  assert.ok(!re.test(NEXT_CHANGELOG_ENTRY.changesUr),
    `next UR banned ${re}`);
}
for (const re of TESTING_WORDING) {
  assert.ok(!re.test(NEXT_CHANGELOG_ENTRY.changes),
    "next public text clean of tester wording");
}
// Bundled Java copy carries the same prepared public text, also
// outside its served list (the mirror count above proves that).
assert.ok(java.includes(JSON.stringify(NEXT_CHANGELOG_ENTRY.changes)),
  "java next changes mirror");
assert.ok(java.includes(
  JSON.stringify(NEXT_CHANGELOG_ENTRY.changesUr)),
  "java next changesUr mirror");

// --- new bundle feature defaults (owner rule 2026-12-22) ---
for (const key of NEW_BUNDLE_FEATURE_KEYS) {
  assert.ok(FEATURE_KEYS.includes(key), `${key} is a feature key`);
  assert.equal(FEATURE_DEFAULTS[key], "off",
    `${key} starts Off for ordinary members`);
  assert.equal(FEATURE_TESTER_DEFAULTS[key], true,
    `${key} starts On for testers`);
}
// Existing working tools keep their defaults.
for (const key of ["tool:file-manager", "tool:notepad",
    "tool:document-reader", "tool:calculator"]) {
  assert.equal(FEATURE_DEFAULTS[key], "on", `${key} stays On`);
}

console.log("changelog.test.mjs: all checks passed ("
  + CHANGELOG.length + " entries)");
