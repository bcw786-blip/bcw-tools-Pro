# BCW Tools Pro — Architecture

Owner: Muhammad Arslan. Channel: Blind Communication World.
Code: GitHub `bcw786-blip/bcw-tools-Pro`. Hosting: Cloudflare, in the
owner's name (backend deployed 2026-12-16). This document describes the
design of the new GitHub version; see the README for what is built vs
not yet tested.

## Overview

**Two separate apps, one system** (owner's decision, 2026-12-16): the
public **BCW Tools Pro** app (web + Play Store APK) and the private
**BCW Admin** app (owner-only APK, never published). The public app
contains no admin button, screens, strings or routes, so users cannot
tell an admin panel exists. Both apps share one backend API and
database, so approve/block/settings changes in BCW Admin reflect in the
public app immediately. Email codes go through Brevo, sent from the
server, so registration and password reset work even when the owner's
phone is off.

```text
   Browser ───────────► ┌────────────────────────────┐
   Public APK ────────► │  frontend/  BCW Tools Pro  │  (no admin code)
   (Capacitor shell)    │  Cloudflare Pages / bundled│
                        └─────────────┬──────────────┘
   BCW Admin APK ─────► ┌─────────────┴──────────────┐
   (owner only,         │  admin/  BCW Admin         │
    never Play Store)   │  bundled in private APK    │
                        └─────────────┬──────────────┘
                                      │ HTTPS API calls (same backend)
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

### frontend/ (public BCW Tools Pro)
- Plain, fully labelled screens: login, register, waiting for approval,
  home/tools (notepad, file manager, calculator, audio editor, video
  editor), language selector (English default; Urdu, Arabic, Hindi).
- **No admin UI at all**: no Admin Panel button, no admin screens, no
  admin strings, no `/api/admin/*` routes in the public bundle (verified
  by grep). Approval wording is neutral ("waiting for approval").
- Also holds the shared, non-private helpers both apps import:
  `styles.css`, `config.js` (backend address), `js/ui.js`,
  `js/i18n.js` (public strings only; the admin app registers its own
  strings at startup), `js/http.js` (no endpoint list), `js/device.js`.
- Accessibility first: every control has a clear label for TalkBack /
  screen readers; large text must not hide controls.
- Talks to the backend over HTTPS. It never holds secrets: no Brevo
  key, no passwords, nothing sensitive in frontend code, because anyone
  can read frontend files.
- Public hosting must serve **only** this folder's bundle. Never deploy
  the repository root publicly — that would expose `admin/`.

### admin/ (private BCW Admin)
- The full admin interface, moved out of the public app on 2026-12-16:
  admin login (email + password), recovery with the owner's own
  recovery key, user categories (name + count, one swipe), compact
  20-per-page lists, user detail as plain swipe stops with no per-field
  copy buttons, copy full/page/all, exact-contiguous search,
  jump-to-page, approve/block, recent visits, announcements/email
  settings (Brevo key field, Send test email), custom recovery key.
- **Admin team (multi-admin):** exactly one **owner** (created by the
  one-time setup) plus **team admins** the owner adds inside BCW Admin
  → Admin team (email + temporary password; forced own-password change
  on first log in; optional own recovery key). No setup code is ever
  needed again. Owner-only on the server: admin management, Email
  Settings, announcements/settings, OTA publishing. Team admins: users/
  visits, approve/block, search/copy. Disabling a team admin deletes
  their sessions immediately; the owner can never be removed, disabled
  or demoted. Admins live in the D1 `admins` table (hashes only);
  a legacy settings-only owner is migrated into it automatically.
- **Future admin features are added here**, never in `frontend/`.
- Same backend/database as the public app, so changes reflect
  immediately. Admin API endpoints remain protected by the admin login;
  hiding the panel is an extra layer, not the protection itself.
- Never deployed to public hosting and never given to public users.

### backend/
- Cloudflare Worker API. Responsibilities:
  - Registration (full name, WhatsApp number, email) with device
    information attached automatically (device/company/OS as reported
    by the app) to help the admin spot fake accounts.
  - Email verification codes and password-reset codes via Brevo,
    sent server-side. The owner saves the Brevo API key inside
    BCW Admin → Email Settings (no Cloudflare dashboard needed); it is
    stored in D1 only as AES-GCM ciphertext, encrypted with a key
    derived from the `CODE_PEPPER` Worker secret via HKDF, and is never
    returned or logged. A `BREVO_API_KEY` Worker secret, if ever set,
    is only a fallback.
  - Login sessions; remembering the same mobile after approval.
  - Approval state: a registered user sees "waiting for approval"
    until the admin approves, then enters automatically.
  - Admin actions: approve, block/unblock, list users with device,
    company and OS details.
- Data in Cloudflare D1 (SQLite): users, devices, verification codes
  (hashed, expiring), sessions, approval/block status.
- Passwords stored only as strong hashes, never as plain text.

### android/ (public) and android-admin/ (private)
- `android/`: Capacitor shell wrapping `frontend/` into the public
  BCW Tools Pro APK/AAB (app ID
  `com.blindcommunicationworld.bcwtoolspro`; see `android/README.md`).
- `android-admin/`: Capacitor shell wrapping `admin/` plus the shared
  assets it imports into the private **BCW Admin** APK (app ID
  `com.blindcommunicationworld.bcwadmin`, so both apps install side by
  side; see `android-admin/README.md`). `copy-web.mjs` assembles the
  bundle and rewrites shared-asset paths. This APK is installed only on
  the owner's phone, is never published to the Play Store, and a backup
  copy must be kept so it can be reinstalled if the phone changes.
- Each frontend is **bundled in its APK**: first launch and offline use
  work without internet; login/approval/admin actions need the backend
  online.
- OTA: when online, each app can check the hosting for a newer web
  bundle and cache it (see `OTA-UPDATE.md`). Native changes (icon,
  name, permissions, plugins) need a new APK — a Play update for the
  public app, a manual reinstall for BCW Admin.

### .github/workflows/
- `build-apk.yml` — builds a debug APK for testing (manual or on push).
- `deploy.yml` — Cloudflare deploy **placeholder**; manual only, steps
  commented out until the owner's Cloudflare account and secrets exist
  and local testing passes.

## Main flows

1. **Register:** user fills name, WhatsApp number, email → backend
   creates a pending account, attaches device info, emails a code via
   Brevo → user enters the code → account waits for approval.
2. **Approval:** the owner opens the private BCW Admin app, sees the
   pending user with device details, approves or blocks. The public
   app's waiting screen then opens automatically.
3. **Login:** approved user logs in and enters; the same mobile is
   remembered. Blocked users cannot enter.
4. **Password reset:** user requests a code by email (Brevo, from the
   server) and sets a new password. Works while the owner's phone is
   off, because sending is server-side.
5. **Admin login:** only inside the private BCW Admin app; protected by
   the owner's email + separate password + recovery key. No copy of the
   password or recovery key is stored in this repo or with assistants.
   If the phone is lost, reinstall the backed-up admin APK and sign in
   again.

## Where secrets live (names only, never values)

| Secret | Lives in | Never in |
| --- | --- | --- |
| Brevo API key | Saved in BCW Admin → Email Settings; AES-GCM ciphertext in D1 (derived from `CODE_PEPPER`); optional `BREVO_API_KEY` Worker-secret fallback | Git, frontend, chat, API responses |
| `CODE_PEPPER` | Cloudflare Worker secret (already set on the deployed Worker) | Git, frontend, chat |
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

The backend is deployed on Cloudflare (Worker + D1) but live flows are
. The Brevo key is not yet saved in BCW Admin → Email Settings (and
this backend change still needs deploying to the Worker), the admin
password is not yet set on the new backend, the public
frontend is not yet hosted, and the BCW Admin app (split out
2026-12-16) is not yet live-tested. No APK (public or admin) has been
built yet — GitHub Actions workflows are blocked because the GitHub App
lacks the Workflows permission — and OTA is designed but not
implemented. The existing Muse artifact remains the working version
until this version passes end-to-end testing and the owner accepts it.
