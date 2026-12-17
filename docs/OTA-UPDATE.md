# BCW Tools Pro — OTA (over-the-air) web updates

Goal: fix screens, labels and tools **without** making users install a
new APK every time, while the app still works offline. This applies to
both apps: the public BCW Tools Pro APK and the private BCW Admin APK
(each with its own web bundle; the admin bundle is never served as part
of the public app or website).

Status: **implemented in both APKs (2026-12-16)** — native
`OtaUpdater` in each shell checks
`GET /api/app/bundle?app=public|admin` on launch (background), and if
the manifest version is newer than the running web version (bundled
1.1.0) with a `bundleUrl`, downloads the zip, verifies `bundleSha256`,
unzips to staging (zip-slip guarded, `index.html` required), swaps
atomically into `ota/current` keeping `ota/previous` for rollback,
and applies it on the **next launch** via
`Bridge.setServerBasePath`. Any failure keeps the current/bundled
bundle. Version-compare unit-tested; full launch test pending on a
real phone (no emulator/KVM in the build VM).

Publishing a bundle: zip the web folder contents (index.html at zip
root), host the zip at a public HTTPS URL, then owner publishes
{app, version, bundleUrl, bundleSha256} via the admin OTA endpoint.
Until a bundle is published, apps simply use their bundled copy.

## The idea

1. Each APK ships with a bundled copy of its own frontend
   (`frontend/` for BCW Tools Pro; `admin/` + shared assets for
   BCW Admin). First launch and offline use always work from this copy.
   The public bundle must never contain admin screens, strings or
   routes.
2. When the phone is online, the app checks a small file on the
   hosting, for example `https://<hosting>/app/version.json`.
3. If a newer **web bundle** exists and it works with the installed
   native version, the app downloads it in the background, checks it,
   and caches it.
4. The new bundle is used from the **next launch** (never swapped
   mid-session, so a user is not interrupted, and TalkBack focus is
   not lost).
5. If anything fails (no internet, bad download, failed check), the
   app quietly keeps using the last good cached bundle, or the bundled
   copy. The user is never left with a broken or blank app.

## What OTA can and cannot change

| Change | OTA web bundle | New APK / Play update |
| --- | --- | --- |
| Screens, text, labels, translations | ✅ Yes | — |
| Tool logic in HTML/CSS/JS (notepad, calculator, editors UI) | ✅ Yes | — |
| Bug fixes in frontend code | ✅ Yes | — |
| Backend API changes | Deployed on Cloudflare directly (no app update) | — |
| App icon, app name | ❌ No | ✅ Required |
| Android permissions | ❌ No | ✅ Required |
| New native plugin / native feature | ❌ No | ✅ Required |
| App ID (`com.blindcommunicationworld.bcwtoolspro`) | ❌ Never changeable after Play publish | ❌ |
| Admin app screens/labels (BCW Admin bundle) | ✅ Yes, admin bundle only | Manual admin APK reinstall for native changes |
| Signing key | ❌ No | Play process only |

## Version file (planned format)

Hosted next to the web bundle, for example:

```json
{
  "webVersion": "1.2.0",
  "minNativeVersion": "1.0.0",
  "bundleUrl": "https://<hosting>/app/bundle-1.2.0.zip",
  "sha256": "<hex checksum of the zip file>",
  "notes": "Fixed calculator labels"
}
```

Rules:
- `webVersion` only goes up. The app ignores equal or older versions.
- If the installed APK's native version is below `minNativeVersion`,
  the app does **not** apply the bundle; it shows a clear, labelled
  message asking the user to update the app from the Play Store.
- The app verifies the SHA-256 checksum before using a bundle, and
  only downloads over HTTPS from the project's own hosting.
- Keep the previous good bundle cached, so a bad release can be
  rolled back by publishing the older bundle as a new higher
  `webVersion`.

## Publishing a web update (planned steps)

1. Change `frontend/` (public) or `admin/` (private), test locally and
   with TalkBack. Keep the two bundles separate: never put admin files
   in the public bundle.
2. Zip that app's frontend files as `bundle-<webVersion>.zip` and
   compute its SHA-256 checksum.
3. Upload the zip and an updated `version.json` to the hosting
   (Cloudflare Pages) — manually at first, later via `deploy.yml`.
4. Test on one phone: open the app online, close it, reopen, confirm
   the new version is active and login/tools still work.
5. Only then announce the update to users.

## Play Store policy caution

Google Play restricts downloading executable code that changes app
behaviour in ways that bypass review. Updating the app's own web
content (HTML/CSS/JS screens) is a common pattern, but before relying
on OTA for a Play release:

- Keep the bundled version fully functional on its own (it is: tools
  work offline from the bundle).
- Do not use OTA to add a completely different app or hidden features.
- Re-check the current Play policy at submission time, and be ready to
  ship important changes as a normal Play update as well.

## Offline behaviour

- No internet: app opens from the cached/bundled frontend; local tools
  (notepad, calculator, file manager, editors) keep working.
- Login, registration, approval status and (in BCW Admin) admin actions
  need the backend, so they show a clear "no internet" message instead
  of failing silently.
- The update check never blocks opening the app.

## Document Reader + name change (v2.1.1, 2026-12-17)
Native Document Reader (shell/src/DocReader.java + DocParse.java): PDF,
Word docx/doc, Excel xlsx/xls, PowerPoint pptx/ppt, OpenDocument
odt/ods/odp, EPUB, RTF and every text file (txt, csv, html, xml, json,
markdown, log, srt/vtt, ini, code...) with encoding detection
(UTF-8/16, Windows-1252). Public manifest declares VIEW/SEND
intent-filters ONLY for those document/text mime types (text/* plus the
document types), never image/audio/video. Pages in text form,
Previous/Next, Jump to page, Choose any pages (any page numbers; numbers in hints are examples only)
reading list, copy page, last page remembered. Scanned/image PDFs and
legacy doc/xls are best-effort with plain messages; OCR is a later phase.
Full-name change requests: POST/GET /api/me/name-change,
GET /api/admin/name-changes, approve/reject (approveUsers right, owner
always); approve updates users.name so chat shows the new name at once.
