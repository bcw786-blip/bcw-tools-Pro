# BCW Tools Pro — Architecture

Owner: Muhammad Arslan. Channel: Blind Communication World.
Code: GitHub `bcw786-blip/bcw-tools-Pro`. Hosting: Cloudflare, in the
owner's name (to be set up). This document describes the design of the
new GitHub version; see the README for what is built vs not yet tested.

## Overview

One frontend serves both the web and the Android APK. One backend API
serves both. Email codes go through Brevo, sent from the server, so
registration and password reset work even when the owner's phone is off.

```text
                        ┌────────────────────────────┐
   Browser ───────────► │  Frontend (static files)   │
                        │  Cloudflare Pages hosting  │
   Android APK ───────► │  same files bundled in APK │
   (Capacitor shell,    └─────────────┬──────────────┘
    cached offline,                   │ HTTPS API calls
    OTA web bundle)                   ▼
                        ┌────────────────────────────┐
                        │  Backend API               │
                        │  Cloudflare Worker         │
                        └──────┬──────────────┬──────┘
                               │              │
                               ▼              ▼
                        ┌────────────┐  ┌────────────┐
                        │ D1 database│  │ Brevo email│
                        │ users,     │  │ verification│
                        │ devices,   │  │ + reset    │
                        │ approvals  │  │ codes      │
                        └────────────┘  └────────────┘
```

## Parts

### frontend/
- Plain, fully labelled screens: login, register, waiting for approval,
  home/tools (notepad, file manager, calculator, audio editor, video
  editor), language selector (English default; Urdu, Arabic, Hindi),
  and the admin panel.
- The **Admin Panel button is always visible**, including in the APK,
  so the admin can log in from any mobile with the same admin login.
- Accessibility first: every control has a clear label for TalkBack /
  screen readers; large text must not hide controls.
- Talks to the backend over HTTPS. It never holds secrets: no Brevo
  key, no admin password, nothing sensitive in frontend code, because
  anyone can read frontend files.

### backend/
- Cloudflare Worker API. Responsibilities:
  - Registration (full name, WhatsApp number, email) with device
    information attached automatically (device/company/OS as reported
    by the app) to help the admin spot fake accounts.
  - Email verification codes and password-reset codes via Brevo,
    sent server-side. The Brevo API key is a Cloudflare Worker secret.
  - Login sessions; remembering the same mobile after approval.
  - Approval state: a registered user sees "waiting for approval"
    until the admin approves, then enters automatically.
  - Admin actions: approve, block/unblock, list users with device,
    company and OS details.
- Data in Cloudflare D1 (SQLite): users, devices, verification codes
  (hashed, expiring), sessions, approval/block status.
- Passwords stored only as strong hashes, never as plain text.

### android/
- Capacitor shell wrapping `frontend/` (see `android/README.md`).
- The frontend is **bundled in the APK**: first launch and offline use
  work without internet; login/approval/admin need the backend online.
- OTA: when online, the app checks the hosting for a newer web bundle
  and caches it (see `OTA-UPDATE.md`). Native changes (icon, name,
  permissions, plugins) need a new APK / Play update.

### .github/workflows/
- `build-apk.yml` — builds a debug APK for testing (manual or on push).
- `deploy.yml` — Cloudflare deploy **placeholder**; manual only, steps
  commented out until the owner's Cloudflare account and secrets exist
  and local testing passes.

## Main flows

1. **Register:** user fills name, WhatsApp number, email → backend
   creates a pending account, attaches device info, emails a code via
   Brevo → user enters the code → account waits for approval.
2. **Approval:** admin opens the Admin Panel (web or APK), sees the
   pending user with device details, approves or blocks.
3. **Login:** approved user logs in and enters; the same mobile is
   remembered. Blocked users cannot enter.
4. **Password reset:** user requests a code by email (Brevo, from the
   server) and sets a new password. Works while the owner's phone is
   off, because sending is server-side.
5. **Admin login:** same admin account everywhere; protected by the
   owner's email + separate password + recovery code. No copy of the
   password or recovery code is stored in this repo or with assistants.

## Where secrets live (names only, never values)

| Secret | Lives in | Never in |
| --- | --- | --- |
| `BREVO_API_KEY` | Cloudflare Worker secret (`wrangler secret put`) | Git, frontend, chat |
| `CLOUDFLARE_API_TOKEN`, `CLOUDFLARE_ACCOUNT_ID` | GitHub Actions secrets | Git, frontend, chat |
| Admin password + recovery code | Owner's own safe storage only | Git, chat, assistants |
| Android release keystore + passwords | Owner's backups; later GitHub Actions secrets for release builds | Git (`.gitignore` blocks `*.keystore`/`*.jks`) |
| Local test values | `backend/.dev.vars` on the developer's machine | Git (`.gitignore` blocks it) |

## Trust and safety notes

- The frontend and APK are public: assume anyone can read them.
  All real checks (approval, blocking, code expiry, admin rights)
  must be enforced again in the backend, never only in the app.
- Device information helps the admin judge fake accounts, but it is
  reported by the device, so treat it as a signal, not proof.
- Keep Android permissions minimal (see `android/README.md`); use the
  system file picker instead of broad storage permission.
- Backups: export the D1 database regularly once live, and keep
  keystore backups in two safe places.

## Honest status

Frontend and backend in this repo are newly written and not yet
live-tested with real users, a real Brevo sender, or a real D1
database. No APK has been built from this shell yet, OTA is designed
but not implemented, and the deploy workflow is a placeholder. The
existing Muse artifact remains the working version until this version
passes end-to-end testing and the owner accepts it.
