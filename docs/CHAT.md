# BCW Tools Pro — text chat

Added 2026-12-17, delivered by OTA 1.4.0 (no new APK; text only, voice
notes are a later phase).

## Public app (approved users only)

Home → **Chat** → **Public chat** or **Message Admin team**.

- Public chat: every approved member reads/writes under their registration
  name. Each message is one screen-reader swipe stop
  ("Name, date time Pakistan time: text"; own messages start with "You").
  Last 50 messages load first, **Load older messages** pages back, new
  messages poll in every 8 seconds and append without moving focus.
- Message Admin team: private thread between the user and the admin team.
  Unread admin replies add a count to the Home **Chat** button and to
  **Message Admin team**. Opening the thread marks replies read.
- A muted user sees a clear notice in public chat and cannot send there,
  but can still message the admin team.
- Labels in English, Urdu, Arabic and Hindi.

## BCW Admin (chatModeration right; owner always)

Dashboard → **Chat** (unread count in the label) →
**Admin team messages** or **Public chat moderation**.

- Admin team messages: one swipe per user thread (name, last message
  time, unread count, muted state); tap opens the thread (marks read),
  reply box **Reply to <name>** + **Send reply**, plus
  **Mute/Unmute in public chat, <name>**.
- Public chat moderation: every message with **Delete message from
  <name>** (tap twice to confirm) and **Mute/Unmute in public chat,
  <name>**. Mute is also on the user detail screen.
- The right is **Chat: read admin team messages, reply, delete public
  messages, mute users** in Admin team → Rights. Default OFF for team
  admins; the owner always has it. Server enforces it on every endpoint.

## Backend

Tables (created additively by `backend/src/chat.js`, also in
`backend/schema.sql`): `chat_messages` (soft delete), `chat_mutes`,
`admin_thread_messages` (per-user thread, read markers both ways).

Endpoints: `GET/POST /api/chat/public`, `GET/POST /api/chat/admin-thread`,
`GET /api/chat/summary`, `GET /api/admin/chat/threads`,
`GET /api/admin/chat/threads/:userId`,
`POST /api/admin/chat/threads/:userId/reply`,
`GET /api/admin/chat/public`,
`POST /api/admin/chat/public/:messageId/delete`,
`POST /api/admin/chat/users/:userId/mute|unmute`.
Cursor paging with `?after=<seq>` / `?before=<seq>`, page size 50.
Limits: 1000 characters per message, 15 messages/minute per user
(60/minute for admin replies).
