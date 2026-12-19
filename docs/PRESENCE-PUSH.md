# BCW Tools Pro — presence (online / last seen) + push notifications

Backend plumbing added 2026-12-19 (`backend/src/presence.js`,
`backend/src/push.js`, `backend/src/notifications.js`), and the
Android side the same day: Firebase Messaging 26.0.3 ships in both
apps **dormant** — manual init, auto-init off, no baked-in config.
Nothing breaks before Firebase is set up: every push send is a
quiet no-op until the three Worker secrets exist, phones do not
contact Firebase until the config endpoint below answers
`enabled: true`, and the apps keep their periodic checks until the
status endpoint says they may stop (below).

## Presence

- `users.last_seen_at` / `admins.last_seen_at` (ISO), touched
  centrally on every authenticated member/admin request
  (`auth.requireUser`, `admin.requireAdmin`), throttled to one write
  per 60 seconds per person. Login, registration, verification and
  app-open visits also count as seen.
- **Online = last seen within 6 minutes.**
- `presence_visibility`: `everyone` (**default**, owner wants
  presence visible) | `admins` | `nobody`. Set with
  `POST /api/me/presence {visibility}` (member) or
  `POST /api/admin/me/presence {visibility}` (admin), or as
  `presenceVisibility` in a My profile save. Applies immediately —
  a privacy choice never waits for approval.
- Privacy by viewer:
  - Self and BCW Admin always get the full shape
    `{online, lastSeenAt, visibility, visible: true}`. Choosing
    `admins`/`nobody` hides a member from other **members**, not
    from the admin team; app wording must say exactly that.
  - Other members: `everyone` →
    `{online, lastSeenAt, visible: true}`; `admins`/`nobody` →
    `{online: false, lastSeenAt: null, visible: false}` (the choice
    itself is not revealed).
  - Which admins see presence follows the right of the surface:
    `viewUsers` (user lists/detail/copy data), `viewVisits`
    (visitors), `chatModeration` (chat threads, admin public chat),
    `manageAdmins` (admin team list). No separate presence right.
- Where `presence` appears: public chat messages, member profile,
  My profile, `/api/me`, admin users list/detail (so copy data built
  from those responses carries it), admin visitors (account holders;
  guests get `presence: null`), admin chat threads + thread user,
  admin public chat, admin team list, admin profile approvals,
  `publicUser`/`publicAdmin` generally.
- Columns/tables are created additively on first use and are also in
  `backend/schema.sql`; the live D1 needs no manual migration.

## Push (FCM HTTP v1)

### Server setup (owner, once)

Worker secrets only — never in code, D1, or any response:

```
wrangler secret put FIREBASE_PROJECT_ID
wrangler secret put FIREBASE_CLIENT_EMAIL
wrangler secret put FIREBASE_PRIVATE_KEY
```

All three or none. `FIREBASE_PRIVATE_KEY` is the service-account
private key PEM; literal `\n` escapes (as pasted from the JSON key
file) are accepted. The sender signs an RS256 JWT, exchanges it at
`oauth2.googleapis.com/token` (scope `firebase.messaging`, access
token cached until near expiry), and sends to
`fcm.googleapis.com/v1/projects/<project>/messages:send`.

Client identifiers (public, as in `google-services.json`; not
secrets) for manual Firebase init on the phone:

```
wrangler secret put FIREBASE_API_KEY
wrangler secret put FIREBASE_GCM_SENDER_ID
wrangler secret put FIREBASE_PUBLIC_APP_ID
wrangler secret put FIREBASE_ADMIN_APP_ID
```

(`FIREBASE_PROJECT_ID` above is shared.) `GET
/api/push/config?app=public|admin` returns `{enabled, projectId,
apiKey, gcmSenderId, applicationId}` — `enabled: true` only when
every value for that app is set, otherwise all fields empty. After
login the app fetches this, caches it, initialises Firebase by
hand, switches auto-init on and calls
`FirebaseMessaging.register()`; the Firebase Installation ID (FID)
from `PushService.onRegistered` is posted to the register endpoint
in its `token` field and stored in `push_tokens.token`. Sends
target it as the FCM v1 `fid` field. Logout unregisters both on
the backend and from Firebase. On process start
`BcwApplication` re-initialises Firebase from the cached config
only; with no cache it does nothing.

### Token + preference endpoints

Member (public app; waiting members included so the approval notice
reaches them, blocked members rejected):

- `GET /api/push/config?app=public|admin` (public identifiers, dormant until enabled)
- `POST /api/push/register {token, platform?, deviceId?, appVersion?, preferences?}` (`token` carries the FID)
- `POST /api/push/unregister {token}`
- `GET|POST /api/push/preferences`
- `GET /api/push/status`, `POST /api/push/status {token}`

Admin (BCW Admin app): the same under `/api/admin/push/*`, plus
owner-only `POST /api/admin/push/broadcast-update
{app: public|admin|both, version?, title?, message?}`.

A member token only registers for the public app and an admin token
only for the admin app (taken from the session, never the body).
Registering a token that belonged to another account reassigns it,
so a phone changing hands stops receiving the previous account's
messages. Max 10 tokens per account+app (oldest dropped). Logout
accepts an optional `{pushToken}` and unregisters it.
Preferences (`publicChat`, `adminThread`, `adminAlerts`,
`approvals`, `updates`) are per account+app and **all default ON**,
public chat included.

### When periodic checks may stop

`GET /api/settings` and login/`/api/me` carry `pushConfigured`
(boolean only). The status/register responses carry:

```json
{ "push": {
  "configured": true, "provider": "fcm", "app": "public",
  "tokenRegistered": true, "tokenCount": 1,
  "periodicChecksCanStop": true, "chatPollingCanStop": true,
  "appOpenCheckRequired": true, "chatOpenFetchRequired": true,
  "preferences": { "publicChat": true, "...": true } } }
```

The client may disable periodic update/chat checks **only** when
`periodicChecksCanStop` is true: FCM configured on the server **and
this device's token registered** (pass the token to
`POST /api/push/status`, or use the register response — another
device's token must not stop this device's checks). Before Firebase
setup or token registration it stays false and polling continues
unchanged. App-open checks and chat-open fetches always stay as the
safety net, push or no push.

### Message format (data-only, WhatsApp-style grouping)

Messages are **data-only** (no FCM notification block) with high
Android priority, so the app builds grouped notifications itself:
one group per conversation, each line `Name: message`. Data payload
(all strings): `kind`, `group`, `target`, `name`, `message`,
`title`, `body`, plus `messageId`/`senderId`/`createdAt`/`version`/
`app` when known. Admin replies are named `Owner` or `Admin team`,
never a team admin's own name.

| Event | kind | group | target | Recipients |
| --- | --- | --- | --- | --- |
| Public chat message | `public_chat` | `public-chat` | `public-chat` | other approved members, `publicChat` pref |
| Member → admin team (text/voice) | `admin_thread` | `admin-thread:<userId>` | `admin-chat:<userId>` | admins with `chatModeration` + owner, `adminThread` pref |
| Admin reply (text/voice) | `admin_reply` | `admin-team` | `admin-thread` | that member, `adminThread` pref |
| Message report | `message_report` | `admin-alerts` | `admin-chat:<reporterId>` | `chatModeration` + owner, `adminAlerts` pref |
| Voice room report | `voice_room_report` | `admin-alerts` | `voice-room-reports` | `voiceRoomModeration` + owner, `adminAlerts` pref |
| New waiting member / profile request | `admin_alert` | `admin-alerts` | `waiting-users` / `profile-approvals` | `approveUsers` + owner, `adminAlerts` pref |
| Community submission | `admin_alert` | `admin-alerts` | `community-approvals` | `communityModeration` + owner, `adminAlerts` pref |
| Account/profile/community decision | `approval` | `account` | `home` / `profile` / `community` | that member, `approvals` pref |
| App update broadcast | `app_update` | `app-update` | `update` | chosen app's tokens, `updates` pref |

Sends run in `ctx.waitUntil` after the response (the router passes
the Worker ctx through), are batched 20 in flight, and recipient
queries cap at 5000 tokens, so one public-chat message cannot
explode into unbounded requests. Tokens FCM reports unregistered /
wrong-project are deleted at send time; payload errors never delete
healthy tokens. Results are counts only — tokens are never logged
or returned. Scale note: FCM HTTP v1 sends one request per token,
and those count toward the Worker's per-invocation subrequest
limit, so at much larger member counts public-chat push should move
to an FCM topic (with server-side subscription control) or a queue;
at current community size per-token sends are fine.

App-update push: owner-only broadcast endpoint above, or
`POST /api/admin/app/version` with explicit `notify: true`
(otherwise publishing sends nothing, so routine publishes never
surprise members). APK publishes that write `apk_info_*` settings
directly bypass both; use the broadcast endpoint after publishing.

## Tests

`node src/presencepush.test.mjs` (from `backend/`): privacy matrix,
online boundary, touch throttle, token register/reassign/
unregister, preference defaults, status gating, FCM JWT + payload +
invalid-FID cleanup, dormant/enabled config endpoint, `fid` send
target, with a fake fetch and throwaway key, and the
chat/report/broadcast triggers through the real router.
