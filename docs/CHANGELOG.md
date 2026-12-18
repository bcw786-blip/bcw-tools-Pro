# BCW changelog / What's new

The permanent version history users read in both apps:

- **Update screen** ("New update available, version X"): shows the new
  version's release notes, then **"Changes for you in this update"** —
  every changelog entry newer than the user's installed version, newest
  first. A user who skipped 2–3 updates and updates straight to the
  latest sees all the in-between changes together.
- **Account → "What's new / Previous updates"**: full history, newest
  first, any time. Each version is one screen-reader swipe:
  "Version X, date. Changes… Urdu…"
- The update screen also has the same "What's new / Previous updates"
  button for the full history.

## Where the data lives

`backend/src/changelog.js` is the canonical list, served from hosting:

- `GET /api/app/changelog?installed=<versionCode>` → full list +
  `changesSince` (entries newer than that installed build).
- `GET /api/app/apk?app=public|admin&installed=<versionCode>` → update
  info + full `changelog` + cumulative `changesSince`.
- `shell/src/Changelog.java` carries a bundled copy as offline fallback.

Entries are keyed by `versionCode` and a `seq` (release order). The
`INSTALLED_SEQ` map in `changelog.js` records which seq each shipped
APK versionCode already includes — needed because OTA-era entries
(1.4.0 chat, 1.4.1 visitors) shipped between shell vc6 and vc7, so a
vc6 user must still see them when updating straight to latest.

## Rule for every future release

1. Add one entry at the **top** of `CHANGELOG` in
   `backend/src/changelog.js`: version, versionCode, next `seq`, date,
   plain-language `changes` (English) + `changesUr` (Urdu).
2. Add the new versionCode → seq pair to `INSTALLED_SEQ`.
3. Mirror the entry in the bundled fallback in
   `shell/src/Changelog.java`.
4. Bump `VERSION_CODE`/`VERSION_NAME` in `shell/build-apk.py` (single
   source for manifest + code), build both APKs, deploy the backend,
   publish both APKs to the self-update endpoint with release notes
   matching the new entry, push one batched GitHub commit.

Never edit or delete old entries — users on old versions rely on them
for the cumulative list.


## Transparency policy (owner, 2026-12-17)

Tell users everything fair: new features AND bugs fixed are listed
plainly in the public changelog / What's new, as done so far; this
builds trust. Exception: very minor changes, or owner-only /
admin-only internal changes that are not relevant or appropriate for
public users, need not be announced publicly - use judgement. Such
owner items can be noted in admin-facing notes instead. Public
release notes list public-facing changes plainly, including bug
fixes; owner-only items stay out of public notes.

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
