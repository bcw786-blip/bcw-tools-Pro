# BCW Tools Pro

A public, fully labelled, accessible tools app by **Muhammad Arslan**,
featuring his YouTube channel **Blind Communication World**
(@blindcommunicationworld).

Tools include a notepad, a file manager, a calculator, and separate
audio and video editors. Users register with full name, WhatsApp number
and email, verify their email with a code, and wait for approval before
entering.

**Two separate apps, one system** (owner's decision, 2026-12-16):

- **BCW Tools Pro** — the public app, later for the Play Store. It
  contains **no admin button, no admin screens and no admin routes**;
  public users cannot tell an admin panel exists.
- **BCW Admin** — a separate private APK for Muhammad Arslan only,
  never published to the Play Store. The full admin interface (approve,
  block, view users and their devices, visits, settings, recovery key)
  lives there, and future admin features are added there. Keep a backup
  copy of the admin APK so it can be reinstalled if the phone changes.

Both apps talk to the same backend and database, so approve/block and
settings changes in BCW Admin reflect in the public app immediately.
Admin endpoints are still protected by the admin login (email +
separate password + recovery key); hiding the panel is an extra layer,
not the protection itself.

This repository is the GitHub home of the app:
`bcw786-blip/bcw-tools-Pro`. Hosting will be on Cloudflare, in
Muhammad Arslan's own name. The Android app is a Capacitor shell around
the same frontend, so one codebase serves web and APK.

## Folder structure

```text
.
├── frontend/     Public BCW Tools Pro screens (HTML/CSS/JS): login,
│                 register, waiting for approval, tools. No admin code.
│                 Runs in a browser and inside the public Android APK.
│                 Also holds shared helpers (styles, config, ui/i18n/
│                 http/device) imported by both apps.
├── admin/        Private BCW Admin app screens: admin login/recovery,
│                 user categories/lists/detail, approve/block, visits,
│                 settings, recovery key. Owner only, never public.
├── backend/      Cloudflare Worker API + D1 database:
│                 registration, email codes (Brevo), login,
│                 approval/blocking, device info, admin actions.
├── android/      Capacitor shell that wraps frontend/ into the public
│                 APK/AAB. See android/README.md.
├── android-admin/ Capacitor shell that wraps admin/ (+ shared assets)
│                 into the private BCW Admin APK. See
│                 android-admin/README.md.
├── docs/         Architecture, OTA updates, and the setup checklist.
└── .github/      GitHub Actions: build the APK, deploy to Cloudflare.
```

## How to run locally

You need Node.js 20 or newer.

**Frontend only** (screens, no real login): serve the **repository
root** with any static server (the admin app imports shared helpers from
`frontend/`), for example:

```bash
python3 -m http.server 8000
# public app:  http://localhost:8000/frontend/
# admin app:   http://localhost:8000/admin/
```

Never deploy the whole repository root to public hosting — that would
expose `admin/`. The public website bundle must contain only
`frontend/` (plus its shared assets, which already live inside it).

**Backend locally** (Cloudflare Worker + local D1):

```bash
cd backend
npm install
cp .dev.vars.example .dev.vars   # then fill in your own test values
npx wrangler dev
```

`.dev.vars` holds local secrets such as the Brevo API key for testing.
It is in `.gitignore` and must never be committed. If
`.dev.vars.example` does not exist yet, create `.dev.vars` yourself
with the variable names listed in `docs/SETUP-CHECKLIST.md`.

**Android APKs**: public app — see `android/README.md`; private admin
app — see `android-admin/README.md`. GitHub Actions APK building is not
enabled yet (the workflow files could not be pushed; the GitHub App
lacks the Workflows permission), so no APK has been built from this
repo yet.

## How to deploy (Cloudflare)

The backend is deployed on Cloudflare in Muhammad Arslan's name
(Worker `bcw-tools-pro-api`, D1 database `bcw-tools-pro`, API at
`https://bcw-tools-pro-api.bcw786.workers.dev`), and both apps' shared
config points at it. Still pending: the owner saving the Brevo API key
inside BCW Admin → Email Settings (no Cloudflare dashboard needed; the
key is stored encrypted in D1), setting the admin password on the new
backend, hosting the public frontend, and live end-to-end testing. The
full step-by-step list is in `docs/SETUP-CHECKLIST.md`.

## Updates after release (OTA)

The APK contains a bundled copy of the frontend, so it works offline.
When online, the app can check the hosting for a newer web bundle and
cache it for the next launch — screens, labels and tool fixes without
a new APK. App icon, name, permissions and native features still need
a new APK / Play Store update. Details: `docs/OTA-UPDATE.md`.

## What is built, and what is not tested yet (honest status)

| Part | Status |
| --- | --- |
| Public frontend screens and tools | Written; admin code removed 2026-12-16; not yet tested with real users |
| Private BCW Admin app (`admin/`) | Split out 2026-12-16; not yet live-tested against the deployed backend |
| Backend API + D1 schema | Deployed on Cloudflare (Worker + D1); live health/flows not yet verified end to end |
| Brevo email codes (register / password reset) | Key is saved from BCW Admin → Email Settings and stored encrypted in D1; owner has not saved it yet, so codes not yet proven |
| Admin password on new backend | Not yet set by the owner (one-time setup, owner only) |
| Admin team (multi-admin) | Built 2026-12-16: owner adds team admins in BCW Admin → Admin team with a temporary password; forced own-password change on first log in; owner-only Email Settings/admin management enforced by backend |
| Android shells (public + admin) | Config written; no APK has been built or installed from this repo yet (Actions workflows blocked) |
| OTA web-bundle update | Designed in `docs/OTA-UPDATE.md`; not implemented/tested yet |
| Cloudflare deploy workflow | Placeholder only; needs the owner's Cloudflare secrets |
| Play Store release | Later; needs a signed AAB, store listing, privacy policy |

**The existing Muse artifact version of BCW Tools Pro remains the
working version** until this GitHub + Cloudflare + APK version is
tested end to end (register → email code → approval → login → tools →
BCW Admin) and Muhammad Arslan accepts it.

## Security rules

- **Never commit** API keys, passwords, recovery codes, keystore files,
  or `.dev.vars` / `.env` files. `.gitignore` blocks the common ones,
  but always check `git status` before committing.
- Secrets live only in: BCW Admin → Email Settings (Brevo key, stored
  encrypted in D1 with a key derived from the `CODE_PEPPER` Worker
  secret; never shown again), Cloudflare Worker secrets,
  GitHub Actions secrets (Cloudflare token, later the Android signing
  key), and the owner's own safe storage (admin password, recovery
  code, keystore backups). No copy is stored in this repo.
- Accounts (GitHub, Cloudflare, Brevo, Play Console) stay in
  Muhammad Arslan's name, with his admin login protected by his email,
  a separate password, and a recovery code.
- If a secret is ever committed by mistake, treat it as leaked:
  change/rotate it immediately, do not just delete the commit.

## More documents

- `docs/ARCHITECTURE.md` — how the parts fit together
- `docs/OTA-UPDATE.md` — over-the-air web updates vs new APK
- `docs/SETUP-CHECKLIST.md` — owner setup steps, in order
- `admin/README.md` — private BCW Admin app and admin API contract
- `android/README.md` — public APK build steps and permissions
- `android-admin/README.md` — private admin APK build steps
