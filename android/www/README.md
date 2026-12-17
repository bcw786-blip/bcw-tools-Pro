# BCW Tools Pro — Frontend

Plain HTML/CSS + modular ES modules. **No build step, no dependencies.**
This is the **public** BCW Tools Pro app. It contains **no admin button,
no admin screens, no admin strings and no admin routes** — account
approval is handled in the separate private BCW Admin app (`../admin/`),
which public users never see. Serve the repository root locally and open
`frontend/`; deploy only this folder (it already contains the shared
assets) to public hosting, never the whole repository.

## Configure the backend

Edit one line in `config.js`:

```js
window.BCW_API_BASE = "https://your-backend.example.com"; // "" = same origin
```

No secrets belong in the frontend. Passwords and verification codes are
typed by the user, sent once to the backend, and never stored in the
browser. Only the user session token is kept in `localStorage`
(remembered login on the same phone).

Shared, non-private helpers in this folder (`styles.css`, `config.js`,
`js/ui.js`, `js/i18n.js`, `js/http.js`, `js/device.js`) are also imported
by the private admin app. Admin-only strings live in
`../admin/js/admin-i18n.js` and are registered at admin-app startup, so
they never ship in this public bundle.

## Structure (one file per feature/tool)

```
index.html            shell: header, language selector (no admin UI)
styles.css            large targets, visible focus, RTL-safe logical CSS
config.js             window.BCW_API_BASE
js/main.js            router, remembered login, visit recording, focus return
js/api.js             public backend client; user endpoints only
js/http.js            shared HTTP helper (no endpoint list)
js/i18n.js            en / ur / ar / hi strings; ur+ar switch page to RTL
js/ui.js              DOM helpers, aria-live announcer, copy/download helpers
js/store.js           tokens + pending email (no passwords, ever)
js/device.js          automatic device/OS/model info for register/login/visits
js/screens/auth.js    login, register, code-only verify, waiting (auto-poll),
                      forgot password by email code, reset
js/screens/home.js    Tools (16) first, then YouTube channel, then Account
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
  `Notepad. Write and save very large notes`,
  `Count. Current 12 of 33. Tap to add one.`
- `aria-live` polite announcer for progress, assertive for errors.
- Screen change focuses the heading; **Back returns focus** to the control
  that opened the screen.
- Verification screen has only: instruction, code field, Verify,
  Send a new code. Email/password are never asked again there.
- Languages: English (default), Urdu, Arabic, Hindi. Urdu/Arabic set
  `dir="rtl"`. Tool interiors are mostly English with translated
  names/descriptions and core screens fully translated; untranslated keys
  fall back to English rather than breaking.

## API contract expected by this frontend

Base = `window.BCW_API_BASE`. JSON in/out. Errors: non-2xx with
`{ "error": "human readable message" }` (message is announced as-is).
Auth: `Authorization: Bearer <token>` — the user token. (The private
admin app has its own client and contract; see `../admin/README.md`.)
User object shape (extra fields ignored):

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
- **Announcements:** title/body can be saved via the private admin app's
  settings; showing the announcement to users on Home is **not wired
  yet** (placeholder).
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
code → waiting → approval in BCW Admin → auto-enter, videos,
notes/files) need the backend implementing the contract above to test
end to end. A grep for `admin` over this folder's code
(`*.html`/`*.js`/`*.css`) returns nothing.
