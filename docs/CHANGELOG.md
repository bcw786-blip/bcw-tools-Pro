# BCW changelog / What's new

The permanent version history users read in both apps:

- **Update screen** ("Update required, version X"): **"Changes for you
  in this update"** — ONLY the pending entries the installed build has
  not seen yet, up to the update being offered, newest first, each
  once. A user who skipped 2–3 updates and updates straight to the
  latest sees all the missed changes together. It never shows the
  whole history, and never a release that has not been offered to
  this app. The offered update's own entry is part of that list, so
  release notes are not repeated separately.
- **Account → "What's new and previous updates"**: full history,
  newest first, any time. Each version is one screen-reader swipe:
  "Version X, date. Changes… Urdu…"
- The update screen's "What's new in this update" button opens the
  same pending-only list, not the full history.

## Where the data lives

`backend/src/changelog.js` is the canonical list, served from hosting:

- `GET /api/app/changelog?app=public|admin&installed=<versionCode>` →
  full list + `changesSince` (pending entries for that app's
  installed build).
- `GET /api/app/apk?app=public|admin&installed=<versionCode>` → update
  info + full `changelog` + pending `changesSince`, capped at the
  update being offered to that app.
- `shell/src/Changelog.java` carries a bundled copy as offline
  fallback, with text identical to the backend **public** list.

## Two audiences: tester notes vs public notes (owner, 2026-12-21)

`changes`/`changesUr` are the **public** notes: clean, no tester or
admin-team-testing wording, no admin-only detail. A real user feature
that mentions the Admin team (Message Admin team, password help) may
stay. Optional `testerChanges`/`testerChangesUr` hold the staged
wording and are served **only** to an authenticated admin or an
authenticated Owner/Admin-tagged member or update tester, and only
while the update is staged for testers. The moment the owner presses
Make public (stage `all`), `/api/app/apk` serves the public notes to
everyone, tester included — no rebuild. The same applies to the
short release notes: publish `releaseNotes`/`releaseNotesUr` (public)
plus `testerReleaseNotes`/`testerReleaseNotesUr` (staged only); the
Make-public notification uses the public text. Tester fields are
stripped from every public response and never bundled into the APK.

Entries are keyed by `versionCode` and a `seq` (release order).
`changesSince(installed, app, target)` compares seq, not raw
versionCode. The per-app `INSTALLED_SEQ` maps in `changelog.js`
(mirrored in `Changelog.java`) record which seq each shipped APK
versionCode already includes **for that app** — the apps have
separate versionCodes, so the same number is a different release in
each app (Admin vc34 = 2.5.9, public vc34 = 2.5.6; reading an Admin
install with public numbers showed already-seen versions, fixed
2026-12-19). The maps also cover OTA-era entries (1.4.0 chat, 1.4.1
visitors) that shipped between shell vc6 and vc7, so a vc6 user must
still see them when updating straight to latest. A missing installed
versionCode returns an empty pending list, never the full history.

## Feature parts: closed features stay out of public notes (owner, 2026-12-21)

An entry may carry `parts`: each part is tagged with the feature key
it belongs to (`feature: "tool:cash-reader"`), or untagged for
everyone, with `text`/`textUr` and optional
`testerText`/`testerTextUr`. Parts joined with spaces must equal
`changes`/`changesUr` (and the tester pair) — the test enforces it.

- **Tester notes** always show every part.
- **Public notes** (update screen and What's new) are composed
  against the live feature states: only parts whose feature is **On**
  for ordinary members show. A part about an Off / Hidden / Coming
  soon feature drops out by itself — people are never told about
  improvements to a feature they cannot open (e.g. Document Reader
  or Cash Reader while closed). An entry left with no public part is
  not shown to the public at all. The offline bundled list applies
  the same removal with the phone's cached states (Admin app shows
  everything); its `FEATURE_PARTS` table mirrors the tagged parts.
- **When the owner turns the feature On** in Feature control, its
  parts return to What's new by themselves, and an opening
  announcement is built from the tagged parts not yet announced
  (`feature_note_announced` marks the seq already told): "X is now
  open for everyone." + those parts, English + Urdu, served ahead of
  the owner's announcement for 14 days while the feature stays On,
  plus a push notification. The old update is never sent again.
  Turning it On again later announces only newer parts.
- Parts were added to 2.8.5 onward (Cash Reader, Document Reader,
  Live Voice Room). Older entries were already public history while
  their features were open and stay as written. Every future entry
  mentioning a feature that can be Off/Hidden **must** split that
  mention into a tagged part, and a new feature key needs a name in
  `FEATURE_NOTE_NAMES` in `changelog.js` for its opening note.

## Rule for every future release

1. Add one entry at the **top** of `CHANGELOG` in
   `backend/src/changelog.js`: version, versionCode, next `seq`, date,
   plain-language public `changes` (English) + `changesUr` (Urdu),
   following the wording rule below, plus `testerChanges` +
   `testerChangesUr` when the staged note differs.
2. Add the new versionCode → seq pair to `INSTALLED_SEQ` **for the
   app that changed**, and mirror that pair in `Changelog.java`.
3. Mirror the entry's **public** text, identical, in the bundled fallback in
   `shell/src/Changelog.java`.
4. Bump only the changed app in `VERSIONS` in `shell/build-apk.py`
   (single source for manifest + code), build that app, rebuild
   `backend/dist/worker.js`, deploy the backend, publish that app's
   APK to the self-update endpoint with release notes matching the
   new entry, push one batched GitHub commit.
5. Run `node backend/src/changelog.test.mjs` — it checks pending-list
   behaviour per app, backend/bundled text consistency, and that no
   entry carries internal wording.

Never delete or reorder old entries, and never change their version,
date or seq — users on old versions rely on them for the cumulative
list. Wording may be cleaned to the plain problem/fix rule above,
preserving the honest user-visible facts.


## Transparency policy (owner, 2026-12-17)

Tell users everything fair: new features AND problems fixed are
listed plainly in the public changelog / What's new; this builds
trust. Wording rule (owner, 2026-12-19, applied to previous entries
too): state plainly what problem users faced or could face and that
it is fixed, like other apps' update notes — no internal, provider,
method, code or server detail, and nothing that teaches outsiders
how BCW is built. Keep the honest user-visible facts: limits that
remain, features paused or coming soon, download sizes, privacy
facts in plain words ("BCW's own system", data not going out).
Exception: very minor changes, or owner-only / admin-only internal
changes that are not relevant or appropriate for public users, need
not be announced publicly — use judgement. Such owner items can be
noted in admin-facing notes instead; admin-rights changes stay
hidden so admins are not embarrassed.

## Per-app updates (owner rule, 2026-12-17)

Admin gets an update ONLY when Admin itself changed; the public app
only when it changed. `shell/build-apk.py` keeps separate
`VERSIONS["public"]` / `VERSIONS["admin"]`: bump only the app that
changed, build only that app, and publish only that app's
`apk_info_<app>` (plus its APK bytes/parts) on the server. The other
app's versionCode stays where it was, so its users see no update
prompt and no forced update. Public changelog notes describe public
changes only; Admin-only internal changes stay out of public notes.

## APK parts size rule (learned 2026-12-18, v2.5.0)

The self-update APK is hosted as base64 text parts in this repo
(`release-vXXX-p1200/partNN.txt`) and `/api/app/apk-file` fetches
every part server-side. Cloudflare's free plan allows only 50
subrequests per request, so the part count must stay well under 50:
v2.5.0 public at 51 parts of 600,000 chars failed with HTTP 500,
while 26 parts of 1,200,000 chars works. Use 1,200,000-char parts
(or larger as the APK grows) and always download-verify the
published APK hash after publishing. GitHub push batches must stay
around 2.4 MB total (4 x 600k or 2 x 1.2M); larger pushes fail
with HTTP 413.
