# BCW Admin — private owner app

This is the **private admin app** for BCW Tools Pro, for Muhammad Arslan
only. It is a completely separate app from the public BCW Tools Pro:

- The public app (`../frontend/`) contains **no admin button, no admin
  screens and no admin routes** — public users cannot tell an admin panel
  exists or where approval happens.
- This folder (`admin/`) holds the full admin interface: admin login
  (email + password), recovery with the owner's own recovery key, user
  categories and lists, approve/block, recent visits, announcements,
  **First-time admin setup** (shown only until the owner sets his
  admin password + recovery key with the one-time setup code, then
  permanently locked), **Email Settings** (one large Brevo API key field, Save, Send test
  email — so the owner never needs the Cloudflare dashboard to paste
  the key), and setting a custom recovery key.
- Both apps talk to the **same backend and database** (Cloudflare Worker
  + D1), so approving, blocking or changing a setting here reflects in
  the public app immediately.
- Future admin features are added **here**, never in the public app.
- The Android shell for this app is `../android-admin/` (app name
  **BCW Admin**, app ID `com.blindcommunicationworld.bcwadmin`). It is
  installed only on the owner's phone and is **never published to the
  Play Store**. Keep a backup copy of the admin APK in a safe place so it
  can be reinstalled if the phone is changed or lost; then sign in again
  with the admin email and password.
- Security does not rely on hiding: every admin API endpoint still
  requires the admin login (email + separate password, recovery key for
  password recovery). Hiding the panel from the public app is an extra
  layer, not the protection itself.

## Run locally

Serve the **repository root** (this app imports shared, non-private
helpers — styles, config, `ui`/`i18n`/`http`/`device` — from
`../frontend/`), then open the `admin/` path:

```bash
# from the repository root
python3 -m http.server 8000
# open http://localhost:8000/admin/
```

Do **not** deploy this folder to public hosting. The public website/APK
bundle must contain only `frontend/` (plus shared assets); see
`../docs/ARCHITECTURE.md`.

Backend address: shared `../frontend/config.js`
(`window.BCW_API_BASE`, currently
`https://bcw-tools-pro-api.bcw786.workers.dev`). No secrets belong in
this folder: the admin password, recovery key and Brevo key are typed by
the owner, sent once to the backend, and never stored in the browser.
Only the admin session token is kept in `localStorage`.

## Structure

```text
index.html                 shell: header, language selector
js/main.js                 router; remembered admin login opens dashboard
js/api.js                  admin endpoints only (same backend as public app)
js/store.js                admin session token only
js/admin-i18n.js           admin-only strings (en/ur/ar/hi), registered
                           into the shared i18n at startup
js/screens/admin-login.js  admin email+password, recovery-key recovery
js/screens/admin.js        categories, user list/detail, visits,
                           announcements/settings, recovery key
```

Shared code lives in `../frontend/` (`styles.css`, `config.js`,
`js/ui.js`, `js/i18n.js`, `js/http.js`, `js/device.js`) and is imported
by both apps. The public bundle therefore contains only shared helpers
and public screens — no admin screens, strings or routes.
`../android-admin/copy-web.mjs` assembles this app plus those shared
assets into the admin APK's `www/` bundle.

## Accessibility contract (unchanged from the in-app panel)

- Each category is **one swipe stop**: `Waiting for approval users, 5`.
- Compact user lists, **20 names per page**; each row speaks name,
  registration date/time and status together; tapping opens the detail.
- User detail: every field is its own plain swipe stop so a single field
  can be focused and copied with TalkBack/Jieshuo/CSR. **No per-field
  copy buttons**; one `Copy full details` button after the fields.
- `Copy this page` and `Copy all users in this category` on every page;
  copy success/failure is announced.
- **Exact-contiguous search** across all user details: typing `534`
  matches only where `534` appears together, never scattered digits.
- Jump-to-page by number; previous/next page; back returns focus to the
  row/control that opened the screen.
- `aria-live` announcements for progress and errors; every control has a
  clear label. Languages: English (default), Urdu, Arabic, Hindi.

## Admin API contract

Base = `window.BCW_API_BASE`. JSON in/out. Errors: non-2xx with
`{ "error": "human readable message" }`. Auth:
`Authorization: Bearer <admin token>` for all endpoints except
login/recover.

| Endpoint | Notes |
|---|---|
| `POST /api/admin/login` | `{email,password}` → `{token}` |
| `POST /api/admin/recover` | `{email,recoveryKey,newPassword}` → `{token}` or `{message}` |
| `GET /api/admin/stats` | `{waiting,registered,approved,blocked,today,visits,visitsToday?}` counts shown in category button labels |
| `GET /api/admin/users?category&search&page` | `category` ∈ `waiting,registered,approved,blocked,today`; 20 per page; → `{users:[...],total,totalPages}`. **`search` must be exact contiguous substring across all fields**; the frontend also re-filters the returned page the same way |
| `POST /api/admin/users/:id/approve` | `{}` → any 2xx |
| `POST /api/admin/users/:id/block` | `{blocked:true|false}` (false = unblock) |
| `GET /api/admin/visits?page` | `{visits:[{createdAt,name?,email?,device,language,path}],totalPages}` |
| `GET /api/admin/settings` | `{settings:{announcementTitle,announcementBody,emailVerificationEnabled}}` — never return a saved Brevo key |
| `PUT /api/admin/settings` | `{announcementTitle,announcementBody,emailVerificationEnabled,brevoApiKey?}` — key sent only when newly typed; empty never erases |
| `GET /api/admin/email-settings` | → `{email:{configured,keySource,senderName:"BCW",senderEmail},message}` — never the key |
| `POST /api/admin/email-settings` | `{brevoApiKey}` — stored AES-GCM-encrypted in D1 (key derived from `CODE_PEPPER`); empty field keeps the saved key; result message announced beside the buttons |
| `POST /api/admin/test-email` | `{}` → `{message}`; test email goes to the admin email |
| `POST /api/admin/recovery-key` | `{currentPassword,recoveryKey}` — owner sets their own long memorable key; frontend enforces ≥12 chars + confirmation, clears fields, stores nothing |

## Honest status

- This split was made on 2026-12-16 by moving the existing admin screens
  out of the public frontend. The admin app has **not yet been
  live-tested** against the deployed backend, and **no BCW Admin APK has
  been built yet** (APK building still depends on the GitHub Actions
  workflows, which are not yet enabled for this repo).
- The admin password has **not yet been set** on the new Cloudflare
  backend, and the Brevo key has **not yet been saved** in Email
  Settings, so admin login and email codes on the new backend are not
  yet proven end to end. Saving the key needs no Cloudflare dashboard:
  log in to BCW Admin → Email Settings → paste key → Save → Send test
  email. The backend change must be deployed to the Worker first.
- The existing Muse artifact version of BCW Tools Pro (which still has
  its in-app Admin Panel) remains the working version until this
  GitHub + Cloudflare + two-APK version is tested end to end and
  Muhammad Arslan accepts it.
