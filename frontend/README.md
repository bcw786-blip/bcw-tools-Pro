# BCW Tools Pro — Frontend

Plain HTML/CSS + modular ES modules. **No build step, no dependencies.**
Serve this folder with any static host (GitHub Pages, Netlify, the backend
itself) and open `index.html`.

## Configure the backend

Edit one line in `config.js`:

```js
window.BCW_API_BASE = "https://your-backend.example.com"; // "" = same origin
```

No secrets belong in the frontend. Passwords, verification codes and the
admin recovery key are typed by the user, sent once to the backend, and
never stored in the browser. Only session tokens are kept in
`localStorage` (remembered login on the same phone).

## Structure (one file per feature/tool)

```
index.html            shell: header, language selector, Admin Panel button
styles.css            large targets, visible focus, RTL-safe logical CSS
config.js             window.BCW_API_BASE
js/main.js            router, remembered login, visit recording, focus return
js/api.js             the ONLY backend client; every endpoint lives here
js/i18n.js            en / ur / ar / hi strings; ur+ar switch page to RTL
js/ui.js              DOM helpers, aria-live announcer, copy/download helpers
js/store.js           tokens + pending email (no passwords, ever)
js/device.js          automatic device/OS/model info for register/login/visits
js/screens/auth.js    login, register, code-only verify, waiting (auto-poll),
                      forgot password by email code, reset
js/screens/home.js    Tools (16) first, then YouTube channel, then Account
js/screens/admin-login.js  admin email+password, recovery-key recovery
js/screens/admin.js   categories, user list/detail, visits, settings, recovery key
js/tools/registry.js  the 16 tools in Home order (+ translated names/descriptions)
js/tools/*.js         one file per tool (see below)
```

Tools (16): notepad, file-manager, calculator, audio-editor, video-editor,
voice-recorder, permission-centre, reader (TTS), whatsapp-link, tasbih,
converter (unit/currency), zakat (zakat/percent), age, text-tools,
password-generator, stopwatch.

## Accessibility contract

- Clean heading clusters; logical swipe order matches visual order.
- One control = one swipe stop. Labels carry name + count/state, e.g.
  `Waiting for approval users, 5`, `Notepad. Write and save very large notes`,
  `Count. Current 12 of 33. Tap to add one.`
- `aria-live` polite announcer for progress, assertive for errors.
- Screen change focuses the heading; **Back returns focus** to the control
  that opened the screen.
- Admin user detail: each field is its own plain swipe stop, **no per-field
  copy buttons**; one `Copy full details` button. Lists also have
  `Copy this page` and `Copy all users in this category`.
- Verification screen has only: instruction, code field, Verify,
  Send a new code. Email/password are never asked again there.
- Languages: English (default), Urdu, Arabic, Hindi. Urdu/Arabic set
  `dir="rtl"`. Tool interiors are mostly English with translated
  names/descriptions and core screens fully translated; untranslated keys
  fall back to English rather than breaking.

## API contract expected by this frontend

Base = `window.BCW_API_BASE`. JSON in/out. Errors: non-2xx with
`{ "error": "human readable message" }` (message is announced as-is).
Auth: `Authorization: Bearer <token>` — user token for user endpoints,
admin token for `/api/admin/*`. User object shape (extra fields ignored,
shown in admin detail when present):

```json
{ "id": "...", "name": "...", "email": "...", "whatsapp": "...",
  "status": "waiting|approved|blocked|unverified",
  "createdAt": "ISO date", "emailVerified": true, "lastLoginAt": "ISO",
  "language": "en", "ip": "...", "toolsUsed": ["notepad"],
  "device": { "model": "...", "os": "Android 13", "platform": "...",
              "userAgent": "...", "language": "...", "screen": "1080x2400",
              "timezone": "Asia/Karachi" } }
```

### Auth

| Endpoint | Body | Success response |
|---|---|---|
| `POST /api/auth/register` | `{name,email,whatsapp,password,device,language}` | `{token,user}` (status `unverified`); frontend then shows code screen |
| `POST /api/auth/verify` | `{email,code}` | `{token,user}` (status `waiting` or `approved`). Wrong code: error + optional `attemptsRemaining`; expired/locked likewise |
| `POST /api/auth/resend` | `{email}` | `{message}`; too soon: error + optional `retryAfterSeconds` |
| `POST /api/auth/login` | `{email,password,device,language}` | `{token,user}` — frontend routes by `user.status` (approved→Home, waiting→waiting screen, unverified→code screen, blocked→message) |
| `POST /api/auth/forgot` | `{email}` | `{message}` — sends reset code |
| `POST /api/auth/reset` | `{email,code,password}` | `{token,user}` or `{message}` (then login) |
| `GET /api/me` | — | `{user}` (or the user object). 401 = remembered login expired |
| `POST /api/visits` | `{device,language,path}` | any 2xx; sent once per browser session, failures ignored |

Waiting screen polls `GET /api/me` every 5 seconds and opens the app
automatically on approval.

### Content / user data

| Endpoint | Notes |
|---|---|
| `GET /api/videos` | `{videos:[{id,title,url?,publishedAt?}]}` latest first. On error/empty the frontend falls back to linking `https://www.youtube.com/@blindcommunicationworld/videos`. Subscribe button links to the channel with `?sub_confirmation=1` |
| `GET /api/notes` | `{notes:[{id,title,body,updatedAt}]}` |
| `POST /api/notes` | `{title,body}` → `{note}` |
| `PUT /api/notes/:id` | `{title,body}` → `{note}` |
| `DELETE /api/notes/:id` | any 2xx |
| `GET /api/files` | `{files:[{id,name,size,createdAt}]}` |
| `POST /api/files` | `multipart/form-data`, field name `file` (one file per request) |
| `GET /api/files/:id/download` | file download (linked directly) |
| `DELETE /api/files/:id` | any 2xx |

### Admin

| Endpoint | Notes |
|---|---|
| `POST /api/admin/login` | `{email,password}` → `{token}` |
| `POST /api/admin/recover` | `{email,recoveryKey,newPassword}` → `{token}` or `{message}`. *(Needed by the recovery form; in addition to the core list.)* |
| `GET /api/admin/stats` | `{waiting,registered,approved,blocked,today,visits,visitsToday?}` counts shown in category button labels |
| `GET /api/admin/users?category&search&page` | `category` ∈ `waiting,registered,approved,blocked,today`; 20 per page; → `{users:[...],total,totalPages}`. **`search` must be exact contiguous substring across all fields** (typing `534` matches only fields containing `534` together). The frontend also re-filters the returned page the same way, so fuzzy backend matches never leak through |
| `POST /api/admin/users/:id/approve` | `{}` → any 2xx |
| `POST /api/admin/users/:id/block` | `{blocked:true|false}` (false = unblock) |
| `GET /api/admin/visits?page` | `{visits:[{createdAt,name?,email?,device,language,path}],totalPages}` |
| `GET /api/admin/settings` | `{settings:{announcementTitle,announcementBody,emailVerificationEnabled}}` — never return a saved Brevo key |
| `PUT /api/admin/settings` | `{announcementTitle,announcementBody,emailVerificationEnabled,brevoApiKey?}` — key sent only when newly typed |
| `POST /api/admin/settings/test-email` | `{}` → `{message}`. *(Settings screen's Send test email button.)* |
| `POST /api/admin/recovery-key` | `{currentPassword,recoveryKey}` — admin sets their own long memorable key inside the panel; frontend enforces ≥12 chars + confirmation, clears fields, stores nothing |

## Honest stubs / browser limits (not faked)

- **Audio editor:** load, trim, volume, speed, play selection and WAV export
  are real (WebAudio). Multi-track mixing/effects: **not implemented**.
- **Video editor:** preview, trim, loop-play selection, clip list and frame
  capture are real. Trimmed export uses `canvas.captureStream` +
  `MediaRecorder` (WebM) where supported and says plainly when it is not.
  Joining clips/effects/captions: **not implemented**.
- **File manager:** system file picker + account files. A web page cannot
  browse the whole phone; full storage access needs the Play Store app.
- **Permission centre:** microphone/camera/location/notifications/clipboard
  are real. Phone storage/contacts cannot be granted to a web page — stated
  on screen.
- **Currency converter:** rate is entered by the user; **no live rates**
  are fetched or pretended. Zakat nisab is likewise user-entered.
- **Announcements:** admin can save title/body via settings; showing the
  announcement to users on Home is **not wired yet** (placeholder).
- **Voice recorder / reader / tasbih / stopwatch / calculator / text tools /
  password generator / age / WhatsApp link / notepad:** fully working
  client-side (notepad also syncs to `/api/notes` when the backend is up,
  and always keeps a device copy).

## Checks

```sh
for f in $(find . -name '*.js'); do node --check "$f" || exit 1; done
python3 -m http.server 8000   # then open http://localhost:8000
```

All JS files pass `node --check`. Backend-dependent flows (register →
code → waiting → approve → auto-enter, admin lists, videos, notes/files)
need the backend implementing the contract above to test end to end.
