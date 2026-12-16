# BCW Tools Pro — Setup checklist (owner: Muhammad Arslan)

Work through this list in order. Accounts and hosting stay in
Muhammad Arslan's name. **Never type passwords, API keys or recovery
codes into chat or into code files** — only into the official website
or secret box named in each step.

Status key: ☐ = not done yet. Tick items only after testing them.

## 1. GitHub (code)

- ☐ Repository exists: `bcw786-blip/bcw-tools-Pro`
- ☐ This code (`frontend/`, `admin/`, `backend/`, `android/`,
  `android-admin/`, `docs/`) is pushed to the `main` branch
  (`.github/` workflows still blocked: GitHub App lacks the Workflows
  permission)
- ☐ Checked `git status` before pushing: no `.dev.vars`, `.env`,
  keystore, or password files included
- ☐ Two-factor authentication (2FA) is on for the GitHub account

## 2. Cloudflare (hosting + database)

- ☐ Cloudflare account created in Muhammad Arslan's name, 2FA on
- ☐ D1 database created for BCW Tools Pro
- ☐ Database name/ID filled into `backend/wrangler.toml`
  (check with a helper before committing this file)
- ☐ Backend deployed once by hand and its health/login endpoint tested
- ☐ Public frontend (`frontend/` bundle only — never the repo root,
  which would expose `admin/`) deployed to Cloudflare Pages and opened
  in a browser; confirmed no admin UI/routes in the public bundle

## 3. Brevo (email codes)

- ☐ Brevo account created in Muhammad Arslan's name
- ☐ Sender email/domain verified in Brevo (so codes are not spam)
- ☐ Brevo API key created in Brevo, then saved **inside BCW Admin →
  Email Settings** (log in as admin, paste the key in the one large
  field, tap Save, then Send test email). No Cloudflare dashboard is
  needed; the key is stored encrypted in D1 and never shown again.
  Never paste it into chat or code. (A `BREVO_API_KEY` Worker secret
  remains an optional fallback only.)
- ☐ Test: register a test account → code email arrives → code works
- ☐ Test: password reset → code email arrives → new password works
- ☐ Test again with the owner's phone switched off (sending is
  server-side, so it must still work)

## 4. GitHub Actions secrets (for automatic deploy)

Add in GitHub: repo **Settings → Secrets and variables → Actions**.
Values go only into GitHub's secret box:

- ☐ `CLOUDFLARE_API_TOKEN` (created in Cloudflare dashboard, limited
  to Workers/Pages/D1 deploy permissions)
- ☐ `CLOUDFLARE_ACCOUNT_ID`
- ☐ Local deploy tested first, then deploy steps uncommented in
  `.github/workflows/deploy.yml` and the workflow run manually once
- ☐ After a successful manual deploy, decide whether pushes to `main`
  should deploy automatically

## 5. Admin account (private BCW Admin app only)

- ☐ One-time setup code given to the owner once (it is a Worker
  secret, never in GitHub/chat history/docs; useless after setup)
- ☐ Owner opens BCW Admin, sees **First-time admin setup**, enters
  the one-time setup code, his admin email, his own admin password
  (twice) and his own long recovery key (twice), taps
  **Save admin setup**, then logs in normally. After that the setup
  form never appears again and setup is permanently locked.
- ☐ Recovery key saved by the owner in his own safe place
  (no copy in GitHub, chat, or with any assistant)
- ☐ Next after first login: save the Brevo API key inside
  **BCW Admin → Email Settings** and send the test email (section 3)
- ☐ Public app checked: no admin button, screens, strings or routes
- ☐ BCW Admin APK built, installed only on the owner's phone, and a
  backup copy of the APK kept in a safe place for reinstall
- ☐ Admin login + recovery tested in BCW Admin
- ☐ Approve, block, and unblock tested with a test user; change
  reflected immediately in the public app
- ☐ User list shows device/company/OS for the test user

### Adding team admins later (no setup code ever again)

The one-time setup above happens **once, for the owner only**. To grow
the team afterwards, the owner does everything inside BCW Admin:

1. Owner logs in to BCW Admin → **Admin team / ایڈمن ٹیم** → **Add admin**.
2. Type the team member's email and a temporary password (twice), tap
   **Add admin**.
3. Give that person the BCW Admin APK and the temporary password.
4. On first log in they must set their own new password (and may set
   their own recovery key) before the dashboard opens.
5. Team admins can view users/visits and approve/block. Only the owner
   can manage admins, Email Settings (Brevo key), announcements/
   settings and app-version publishing — enforced by the backend.
6. Owner can reset a team admin's password, disable/enable, or remove
   them in **Admin team**. Disabling logs them out everywhere at once.
   The owner account itself can never be removed, disabled or demoted.

## 6. Android APKs (testing)

- ☐ Public app ID confirmed before any Play upload:
  `com.blindcommunicationworld.bcwtoolspro` (cannot change later);
  admin app ID `com.blindcommunicationworld.bcwadmin` (private, never
  Play Store)
- ☐ Debug APKs built (GitHub Actions once Workflows permission is
  granted, otherwise Android Studio — see `android/README.md` and
  `android-admin/README.md`)
- ☐ Public APK installed on a real phone; app opens offline (bundled
  frontend); no admin UI anywhere in it
- ☐ BCW Admin APK installed only on the owner's phone; backup copy kept
- ☐ TalkBack test public app: login, register, waiting, tools — every
  control has a clear spoken label
- ☐ TalkBack test BCW Admin: login, categories (name + count, one
  swipe), user list/detail (plain stops, no per-field copy buttons),
  search, jump-to-page, approve/block, visits, settings, recovery key
- ☐ Generated native projects (`android/android/`,
  `android-admin/android/`) committed after setting the real app icons
  and reviewing permissions in each `AndroidManifest.xml`

## 7. End-to-end acceptance (before switching users over)

- ☐ Register → email code → waiting screen → owner approves in
  BCW Admin → user enters automatically, same mobile remembered
- ☐ Blocked user cannot enter; unblocked user can
- ☐ Notepad, file manager, calculator, audio editor, video editor
  each tested with TalkBack
- ☐ Language selector tested (English, Urdu, Arabic, Hindi)
- ☐ Owner accepts this version; only then does it replace the
  existing Muse artifact as the working version

## 8. Later: Play Store

- ☐ Release keystore created by the owner; two safe backups made;
  passwords kept only by the owner (never committed)
- ☐ Signed AAB built and tested (see commented section in
  `.github/workflows/build-apk.yml`)
- ☐ Privacy policy page published (what data is collected: name,
  WhatsApp number, email, device info — and why)
- ☐ Play Console account, store listing, screenshots, data-safety
  form, permission declarations
- ☐ OTA update plan re-checked against current Play policy
  (see `docs/OTA-UPDATE.md`)

## Local test values reference (names only)

For local backend testing, `backend/.dev.vars` (never committed) may
need variable names such as:

```text
BREVO_API_KEY=
BREVO_SENDER_EMAIL=
```

Use test values locally; the real Brevo key is saved only through
BCW Admin → Email Settings (encrypted in D1).
Check `backend/` code/README for the exact names it expects.
