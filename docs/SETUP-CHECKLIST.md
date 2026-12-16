# BCW Tools Pro — Setup checklist (owner: Muhammad Arslan)

Work through this list in order. Accounts and hosting stay in
Muhammad Arslan's name. **Never type passwords, API keys or recovery
codes into chat or into code files** — only into the official website
or secret box named in each step.

Status key: ☐ = not done yet. Tick items only after testing them.

## 1. GitHub (code)

- ☐ Repository exists: `bcw786-blip/bcw-tools-Pro`
- ☐ This code (`frontend/`, `backend/`, `android/`, `docs/`,
  `.github/`) is pushed to the `main` branch
- ☐ Checked `git status` before pushing: no `.dev.vars`, `.env`,
  keystore, or password files included
- ☐ Two-factor authentication (2FA) is on for the GitHub account

## 2. Cloudflare (hosting + database)

- ☐ Cloudflare account created in Muhammad Arslan's name, 2FA on
- ☐ D1 database created for BCW Tools Pro
- ☐ Database name/ID filled into `backend/wrangler.toml`
  (check with a helper before committing this file)
- ☐ Backend deployed once by hand and its health/login endpoint tested
- ☐ Frontend deployed to Cloudflare Pages and opened in a browser

## 3. Brevo (email codes)

- ☐ Brevo account created in Muhammad Arslan's name
- ☐ Sender email/domain verified in Brevo (so codes are not spam)
- ☐ Brevo API key created in Brevo, then set **only** as a Cloudflare
  Worker secret, from inside `backend/`:
  `npx wrangler secret put BREVO_API_KEY`
  (paste the key only into that terminal prompt)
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

## 5. Admin account

- ☐ Admin account created with the owner's email
- ☐ Separate strong admin password set by the owner himself
- ☐ Recovery code saved by the owner in his own safe place
  (no copy in GitHub, chat, or with any assistant)
- ☐ Admin Panel button visible in web and APK; admin login tested
  from a second mobile
- ☐ Approve, block, and unblock tested with a test user
- ☐ User list shows device/company/OS for the test user

## 6. Android APK (testing)

- ☐ App ID confirmed before any Play upload:
  `com.blindcommunicationworld.bcwtoolspro` (cannot change later)
- ☐ Debug APK built via GitHub Actions
  (**Actions → Build Android APK (debug) → Run workflow**)
- ☐ APK installed on a real phone; app opens offline (bundled frontend)
- ☐ TalkBack test: login, register, waiting, tools, admin panel —
  every control has a clear spoken label
- ☐ Generated native project (`android/android/`) committed after
  setting the real app icon and reviewing permissions in
  `AndroidManifest.xml` (see `android/README.md`)

## 7. End-to-end acceptance (before switching users over)

- ☐ Register → email code → waiting screen → admin approves →
  user enters automatically, same mobile remembered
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

Use test values locally; real values live only in Cloudflare secrets.
Check `backend/` code/README for the exact names it expects.
