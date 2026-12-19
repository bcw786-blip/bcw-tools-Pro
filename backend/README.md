# BCW Tools Pro — Backend (Cloudflare Workers + D1)

Plain-JavaScript API for BCW Tools Pro. No framework, no build step, no
runtime dependencies. Email codes are sent server-side through Brevo, so
registration and password-reset codes reach users even when the admin's
phone is off.

## Files

| File | Purpose |
| --- | --- |
| `src/index.js` | Router, CORS, public settings, YouTube videos, notes/files metadata CRUD, tool events, OTA version + bundle manifest |
| `src/auth.js` | Register, verify, resend, login, forgot/reset, `/api/me`, visits |
| `src/admin.js` | Admin setup (once, owner)/login/recovery, admin team management (owner-only add/reset/disable/remove; team admins forced to set own password first log in), stats, users, approve/block/unblock, visits, settings (owner-only), recovery key, test email (owner-only), OTA publishing (owner-only) |
| `src/email.js` | Brevo sending. Key saved by the admin in BCW Admin → Email Settings, stored AES-GCM-encrypted in D1 (derived from `CODE_PEPPER`); `BREVO_API_KEY` Worker secret is fallback only; sender name always `BCW` |
| `src/db.js` | D1 helpers, settings, sessions, rate limiting, security events |
| `src/presence.js` | Online/last-seen presence + visibility choice (everyone default / admins / nobody) |
| `src/push.js` | FCM HTTP v1 sender (OAuth JWT), device tokens, notification preferences, trigger helpers |
| `src/notifications.js` | Presence + push HTTP endpoints (register/unregister/preferences/status, owner update broadcast) |
| `src/util.js` | PBKDF2 hashing (WebCrypto), tokens, validation, exact-substring search helpers, Pakistan-time dates |
| `schema.sql` | D1 schema (safe to re-run) |
| `wrangler.toml` | Worker config template — placeholders only, **no secrets** |
| `.dev.vars.example` | Local-dev secret names — copy to `.dev.vars` (git-ignored), never commit real values |
| `package.json` | `check`, `dev`, `deploy`, schema scripts |

## Setup

```sh
cd backend
npm run check                       # node --check on every source file

npx wrangler d1 create bcw-tools-pro
# put the returned database_id into wrangler.toml, and set ADMIN_EMAIL +
# BREVO_SENDER_EMAIL (a verified sender/domain in Brevo) + YOUTUBE_CHANNEL_ID

npm run db:schema:remote            # apply schema.sql to D1

npx wrangler secret put ADMIN_SETUP_TOKEN   # long random value, used once
npx wrangler secret put CODE_PEPPER         # required: encrypts the saved Brevo key
# No BREVO_API_KEY secret needed: the owner saves the Brevo key inside
# BCW Admin -> Email Settings (encrypted in D1). Setting the secret is
# only an optional fallback.

npm run deploy
```

Then do the **one-time admin setup** (only works while no admin password
exists, and only with the setup token). The admin chooses the password and a
long memorable recovery key; both are stored only as PBKDF2 hashes in D1
`settings` and can never be read back from the API:

```sh
curl -X POST https://<worker>/api/admin/setup -H 'content-type: application/json' \
  -d '{"email":"<ADMIN_EMAIL>","password":"...","recoveryKey":"...","setupToken":"..."}'
```

After setup, the setup token is no longer accepted for anything; it can be
deleted (`wrangler secret delete ADMIN_SETUP_TOKEN`).

Local development: `cp .dev.vars.example .dev.vars`, fill in local values,
`npm run db:schema:local`, `npm run dev`. Setting `DEV_RETURN_CODES=true`
in `.dev.vars` returns email codes in API responses for local testing —
**never set it in production**.

## Conventions

- JSON everywhere. Success: `{ "ok": true, ... }`. Error:
  `{ "ok": false, "error": { "code", "message" }, "message" }` with a proper
  HTTP status. `message` is written to be shown/spoken to the user as-is.
- Auth: `Authorization: Bearer <token>`. Tokens are random; only their
  SHA-256 is stored. User sessions last 90 days, admin sessions 7 days.
- User status flow: `unverified` → (email code) → `waiting` → (admin
  approves) → `approved`; `blocked` can be set/unset by admin (unblock
  restores the previous status). The waiting screen polls `GET /api/me`
  with the register/login token and enters automatically once `approved`.
- Passwords and the admin recovery key: PBKDF2-SHA256 via WebCrypto
  (100,000 iterations, per-hash salt; iteration count stored with the hash).
- Basic fixed-window rate limits per IP/identifier on auth and admin
  endpoints (D1-backed). Add Cloudflare rate-limit rules on top for real
  abuse; this is a brake, not a wall.
- CORS: `ALLOWED_ORIGINS` var, default `*` (Bearer tokens, no cookies).

## Endpoints

### Auth & user

| Method & path | Body / notes | Returns |
| --- | --- | --- |
| `POST /api/auth/register` | `name, email, whatsapp, password, deviceId, deviceInfo{model,brand,os,osVersion,appVersion,language}`. Unique email + WhatsApp; max 2 accounts per `deviceId`; sends 6-digit code | `201 {token, user, status:"unverified", emailSent}` — if email fails the account still exists and `emailSent:false` + `emailError` say to use resend |
| `POST /api/auth/verify` | `code` (+ Bearer token or `email`). 15-min expiry, 5 attempts | `{token, user, status:"waiting"}`; wrong code returns `attemptsLeft` |
| `POST /api/auth/resend` | Bearer token or `email`. 60-second cooldown | `{emailSent:true}` or `429 {retryAfterSeconds}` |
| `POST /api/auth/login` | `identifier` (email **or** WhatsApp) + `password`, optional device info | `{token, user, status, announcement, toolVisibility}`; `403` with `status:"blocked"` or `status:"unverified"`; waiting users get a token for polling |
| `POST /api/auth/forgot` | `email`. Always the same generic reply (no account enumeration) | reset code emailed if the account exists |
| `POST /api/auth/reset` | `email, code, newPassword`. Invalidates all sessions | `{status, message}` |
| `POST /api/auth/logout` | Bearer token | `{message}` |
| `GET /api/me` | Bearer token | `{user, status, announcement, toolVisibility}` |
| `POST /api/visits` | device info, `path/screen/tool`; auth optional | `{recorded, datePk}`. Date is Pakistan time (`Asia/Karachi`); admin-token and admin-email visits return `{recorded:false, reason:"admin"}` and are not stored |
| `GET /api/settings` | — | `{announcement, toolVisibility}` |
| `GET /api/health` | — | `{service, time}` |

### Admin (Bearer admin token unless noted)

| Method & path | Body / notes | Returns |
| --- | --- | --- |
| `GET /api/admin/setup-status` | — | `{needsSetup, adminEmail}` (email only while setup is open) |
| `POST /api/admin/setup` | one-time, see Setup | `{token, role:"admin"}`; locked forever after first success |
| `POST /api/admin/login` | `email` (= `ADMIN_EMAIL`) + `password` | `{token, role:"admin"}`; `503 {needsSetup:true}` before setup |
| `POST /api/admin/recover` (alias `/reset-password`) | `email, recoveryKey, newPassword` | resets admin password, kills admin sessions |
| `POST /api/admin/recovery-key` | `currentPassword, recoveryKey` — admin's own long memorable key, hashed; weak/app-name-based keys rejected | `{message}` (key never echoed) |
| `POST /api/admin/change-password` | `currentPassword, newPassword` | `{token}` (fresh session) |
| `GET /api/admin/stats` | — | totals per category (`registered/waiting/pending/approved/blocked/unverified`), `visitsToday` + `uniqueDevicesToday` (Pakistan date), `visitsTotal`, `toolUsage`, email status |
| `GET /api/admin/users?category&search&page` | category: `registered\|waiting\|approved\|blocked\|unverified\|today` (registered today, Pakistan date); **exact contiguous substring** search (whole query must appear inside one field — name/email/WhatsApp/device/OS/language/status/id; no tokenising, no fuzzy); 20 per page, newest first | `{users:[…publicUser, toolsUsed, accountsOnDevice, duplicateDevice], page, pageSize:20, total, totalPages}` |
| `POST /api/admin/users/:id/approve` | also marks email verified (admin override) | `{user, status}` |
| `POST /api/admin/users/:id/block` / `/unblock` | unblock restores pre-block status | `{user, status}` |
| `GET /api/admin/visits?date&page` | 20 per page | `{visits, visitsToday, uniqueDevicesToday, byDate[30 days], total, totalPages}` |
| `GET /api/admin/settings` | — | `{announcement, settings:{announcementTitle, announcementBody, emailVerificationEnabled}, toolVisibility, email:{configured, keySource, provider, senderName:"BCW", senderEmail}, recoveryKeySet, appVersion}` — never the Brevo key or any hash |
| `POST`/`PUT /api/admin/settings` | `{announcement?, announcementTitle?, announcementBody?, emailVerificationEnabled?, brevoApiKey?, toolVisibility?}` — empty `brevoApiKey` never erases the saved key | updated settings |
| `GET /api/admin/email-settings` | — | `{email:{configured, keySource, senderName:"BCW", senderEmail}, message}` — never the key |
| `POST`/`PUT /api/admin/email-settings` | `{brevoApiKey}` from BCW Admin; stored AES-GCM-encrypted in D1; empty keeps saved key | `{email, message}` |
| `POST /api/admin/test-email` (alias `/api/admin/settings/test-email`) | `{to?}` defaults to admin email | `{sent, to, messageId, message}` |
| `POST /api/admin/app/version` | `{version, build?, minSupportedVersion?, minNativeVersion?, bundleUrl?, bundleSha256?, mandatory?, releaseNotes?, manifest?, notify?}` | publishes OTA info; `notify:true` also sends the app-update push |
| `POST /api/push/register` / `/unregister`, `GET\|POST /api/push/preferences`, `GET\|POST /api/push/status`, `POST /api/me/presence` | member push token/preferences/status + presence visibility; admin equivalents under `/api/admin/push/*` and `/api/admin/me/presence`; owner-only `POST /api/admin/push/broadcast-update` | see `docs/PRESENCE-PUSH.md` — periodic checks may stop only when `periodicChecksCanStop` is true |

### Content (approved users) & public

| Method & path | Notes |
| --- | --- |
| `GET /api/videos` | Latest videos for **@blindcommunicationworld** from YouTube RSS (`YOUTUBE_CHANNEL_ID` var or `YOUTUBE_RSS_URL` override; no API key). 30-min in-memory cache. Any failure or missing channel ID → `{videos: [], source:"fallback"}` |
| `GET/POST /api/notes`, `GET/PUT/PATCH/DELETE /api/notes/:id` | `{title, body/content, pinned}`; body up to 1,000,000 chars |
| `GET/POST /api/files`, `GET/PUT/PATCH/DELETE /api/files/:id` | **Metadata only** (`name, mimeType, size, storageKey/path, url, tool, metadata`). File bytes stay on the device (or a future R2 bucket); D1 syncs the listing |
| `POST /api/tool-events` | `{tool, action?}` — feeds admin `toolUsage` and per-user `toolsUsed` |
| `GET /api/app/version` | OTA version info (admin-published, else env defaults) |
| `GET /app/bundle` (alias `/api/app/bundle`) | OTA bundle manifest, see below |

## OTA design

The native shell ships once (Play Store). Web-bundle updates are published
as a static bundle (R2 / Cloudflare Pages / GitHub release) plus a manifest:

1. Client calls `GET /api/app/version`; if `version` is newer than its own
   and `minNativeVersion` is satisfied, it fetches `GET /app/bundle`.
2. Manifest: `{version, build, minNativeVersion, entry:"index.html",
   bundleUrl, bundleSha256, files:[{path, url, sha256, size}], generatedAt}`.
   Publish it via `POST /api/admin/app/version` (with `manifest` for the
   per-file form), or set `OTA_BUNDLE_URL`/`OTA_BUNDLE_SHA256` vars.
3. Client downloads to a temp folder, verifies the bundle/per-file SHA-256
   hashes, then swaps atomically and keeps the previous bundle for rollback
   if the new one fails to boot.
4. Only web assets update this way — never native code (Play policy). A
   bundle needing new native features must raise `minNativeVersion` and go
   through a Play Store release.

## Security notes

- `ADMIN_SETUP_TOKEN` and `CODE_PEPPER` exist only as Worker secrets /
  local `.dev.vars`. The Brevo key is saved through BCW Admin and stored
  in D1 only as AES-GCM ciphertext (HKDF-derived from `CODE_PEPPER`);
  plaintext is never stored, logged or returned. Nothing secret is in
  Git or settings responses. Brevo error bodies are not echoed.
- The Brevo sender address must be a verified sender/domain in Brevo or
  sends will fail; sender name is fixed to `BCW` in `src/email.js`.
- Email codes: 6 digits, hashed at rest, 15-minute expiry, 5 attempts,
  60-second resend cooldown, one live code per user per purpose.
- Device limit (2 accounts) applies when the client sends a stable
  `deviceId`; a client that sends none is not device-limited.
- `security_events` records logins, blocks, recovery attempts, etc.

## Built vs untested

**Built and locally verified**

- All endpoints above; schema; CORS; JSON error shape; rate-limit basics.
- `node --check` passes on all six source files (`npm run check`).
- A 56-case local smoke test (in-memory SQLite standing in for D1,
  `DEV_RETURN_CODES=true`, no Brevo key) passed: register/duplicate/device
  limit, wrong-code attempts, resend cooldown, verify→waiting→approve→
  `/api/me`, WhatsApp login, admin setup/weak-key rejection/login/stats,
  exact-substring search (including reversed-phrase and `%` non-matches),
  notes/files CRUD, tool events, Pakistan-date visits with admin exclusion,
  settings, block/unblock, recovery-key change + recovery, OTA publish,
  forgot/reset with session invalidation, CORS preflight, videos fallback.

**Not tested (needs the real deployment)**

- The Email Settings key-saving flow was unit-tested locally with an
  in-memory D1 mock (ciphertext-only storage, empty-field keeps key,
  invalid/unauthenticated rejected, DB key used with sender `BCW`, env
  fallback). It still needs deploying to the live Worker and a real
  Brevo send — whether codes reach another person while the admin's
  phone is off is unproven until tested end-to-end.
- No live YouTube RSS fetch (channel ID not yet configured); only the
  empty-list fallback was exercised.
- PBKDF2 at 100,000 iterations under real Worker CPU limits, D1 behaviour
  under concurrency, and Brevo free-tier limits/branding are unverified.
- Frontend integration (exact field names the app sends) — handlers accept
  common camelCase/snake_case aliases, but the contract above is the source
  of truth to align the app against.
