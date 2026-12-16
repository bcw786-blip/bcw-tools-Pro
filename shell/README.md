# BCW native shell (plain Activity + WebView)

Both APKs are built from this shell since versionCode 3 (1.2). The previous
Capacitor/AndroidX/Kotlin shells (v1, v2) crashed silently on launch on the
owner's Samsung SM-A235F — v1 was missing the app/Capacitor classes entirely,
and v2, assembled by a hand-written Gradle replacement (Maven resolution,
manifest merge, library resource overlay, multidex), still did not open.
Rather than debug that merge further, the shell was rewritten with **zero
libraries**: one `Activity`, one `WebView`, platform theme only.

## How it works

- `src/MainActivity.java` — template; `__PACKAGE__` / `__MANIFEST_URL__`
  substituted per app at build time.
- Web bundle (`frontend/` for public, `admin/` + shared `frontend/` assets
  for admin) is packaged under `assets/public/` and served at
  `https://appassets.androidplatform.net/` via `shouldInterceptRequest`,
  giving a secure context for mic/camera web APIs.
- `src/OtaUpdater.java` — same OTA logic as before: background manifest
  check against `/api/app/bundle?app=public|admin`, SHA-256 verified zip,
  atomic swap, previous bundle kept for rollback, applied next launch.
  When an OTA bundle is active it is served instead of bundled assets.
- `BCWNative` JS bridge: `checkPermission` / `requestPermission` for any
  pre-declared manifest permission, `shellInfo()`.
- File chooser, WebView mic/camera permission requests mapped to Android
  runtime permissions, external links (YouTube/tel/mailto/WhatsApp) open in
  their apps, back button navigates WebView history first.
- Startup exceptions are caught and shown on screen (TalkBack-readable)
  instead of the app silently closing.
- Manifests: `AndroidManifest-public.xml` (maximal permissions, see
  `docs/PERMISSIONS.md`), `AndroidManifest-admin.xml` (minimal).
  minSdk 24 (Android 7), targetSdk 35, versionCode 3 / 1.2.

## Build

```sh
python3 shell/build-apk.py both   # or: public | admin
```

Needs only `aapt2`, `javac`, `d8`, `zipalign`, `apksigner` from the Android
SDK build-tools — no Gradle. Env overrides: `ANDROID_SDK`, `JAVA_HOME`,
`BCW_KEYSTORE`. Output: `~/workspace/your_files/bcw-tools-pro.apk` and
`bcw-admin.apk`, signed with the same debug keystore as v1/v2 (Play Store
will need a proper release keystore later).

## Trade-offs vs Capacitor

- No Capacitor plugins: native features beyond WebView (filesystem access to
  whole phone, contacts data, etc.) need small hand-written bridges here.
  Permission *requests* already work via `BCWNative`; data access does not.
- In exchange: 8 dex classes instead of 5,288, ~50–70 KB APKs instead of
  ~3.4 MB, and no dependency/resource-merge step that can break launch.
- The old `android/` and `android-admin/` Capacitor projects remain in the
  repo for reference but are no longer used to build APKs.
