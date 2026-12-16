# BCW Tools Pro

A public, fully labelled, accessible tools app by **Muhammad Arslan**,
featuring his YouTube channel **Blind Communication World**
(@blindcommunicationworld).

Tools include a notepad, a file manager, a calculator, and separate
audio and video editors. Users register with full name, WhatsApp number
and email, verify their email with a code, and wait for admin approval
before entering. The admin panel (approve, block, view users and their
devices) is inside the app and uses the same admin login on any mobile.

This repository is the GitHub home of the app:
`bcw786-blip/bcw-tools-Pro`. Hosting will be on Cloudflare, in
Muhammad Arslan's own name. The Android app is a Capacitor shell around
the same frontend, so one codebase serves web and APK.

## Folder structure

```text
.
├── frontend/     The app screens (HTML/CSS/JS): login, register,
│                 waiting for approval, tools, admin panel.
│                 Runs in a browser and inside the Android APK.
├── backend/      Cloudflare Worker API + D1 database:
│                 registration, email codes (Brevo), login,
│                 approval/blocking, device info, admin actions.
├── android/      Capacitor shell that wraps frontend/ into an APK/AAB.
│                 See android/README.md.
├── docs/         Architecture, OTA updates, and the setup checklist.
└── .github/      GitHub Actions: build the APK, deploy to Cloudflare.
```

## How to run locally

You need Node.js 20 or newer.

**Frontend only** (screens, no real login): serve the folder with any
static server, for example:

```bash
cd frontend
npx serve .
```

Then open the local address it prints in your browser.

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

**Android APK**: see `android/README.md`. Easiest way: GitHub repo →
**Actions** → **Build Android APK (debug)** → **Run workflow**, then
download the APK artifact and install it on a phone for testing.

## How to deploy (Cloudflare)

Deployment is **not live yet**. The full step-by-step list is in
`docs/SETUP-CHECKLIST.md`. In short:

1. Create the Cloudflare account and D1 database in Muhammad Arslan's name.
2. Set backend secrets in Cloudflare (for example `BREVO_API_KEY` with
   `npx wrangler secret put BREVO_API_KEY` inside `backend/`).
3. Add `CLOUDFLARE_API_TOKEN` and `CLOUDFLARE_ACCOUNT_ID` as GitHub
   Actions secrets.
4. Test everything locally first, then enable the deploy steps in
   `.github/workflows/deploy.yml` (they are commented out on purpose)
   and run that workflow manually.

## Updates after release (OTA)

The APK contains a bundled copy of the frontend, so it works offline.
When online, the app can check the hosting for a newer web bundle and
cache it for the next launch — screens, labels and tool fixes without
a new APK. App icon, name, permissions and native features still need
a new APK / Play Store update. Details: `docs/OTA-UPDATE.md`.

## What is built, and what is not tested yet (honest status)

| Part | Status |
| --- | --- |
| Frontend screens and tools | Newly written for this repo; not yet tested with real users |
| Backend API + D1 schema | Newly written; not yet live-tested against a real D1 database |
| Brevo email codes (register / password reset) | Designed and wired in code; not yet tested with a real Brevo account and sender |
| Android shell config + APK workflow | Written; no APK has been built or installed from this repo yet |
| OTA web-bundle update | Designed in `docs/OTA-UPDATE.md`; not implemented/tested yet |
| Cloudflare deploy workflow | Placeholder only; needs the owner's Cloudflare secrets |
| Play Store release | Later; needs a signed AAB, store listing, privacy policy |

**The existing Muse artifact version of BCW Tools Pro remains the
working version** until this GitHub + Cloudflare + APK version is
tested end to end (register → email code → approval → login → tools →
admin panel) and Muhammad Arslan accepts it.

## Security rules

- **Never commit** API keys, passwords, recovery codes, keystore files,
  or `.dev.vars` / `.env` files. `.gitignore` blocks the common ones,
  but always check `git status` before committing.
- Secrets live only in: Cloudflare Worker secrets (Brevo key),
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
- `android/README.md` — APK build steps and permissions
