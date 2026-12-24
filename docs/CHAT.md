# BCW Tools Pro — chat (public, Message Admin team, voice notes)

Text chat added 2026-12-17 (OTA 1.4.0). Voice notes, long-press
message options, delete/clear semantics and message reports added
in native v2.2.4 (versionCode 19, unpublished at time of writing).

## Public app (approved users only)

Home → **Chat** → **Public chat** or **Message Admin team**.

- Public chat: every approved member reads/writes under their
  registration name. Each message is ONE screen-reader swipe stop
  ("Name, date time Pakistan time: text. Long press for options.";
  own messages start with "You"). There are no per-message Reply /
  View profile / Delete buttons to swipe past. Long press
  (double-tap-and-hold) opens options: **Reply**, **View profile**,
  **Report message** (other members' messages only), **Copy
  message**, **Delete for me**, **Clear chat for me**.
  Last 50 messages load first, **Load older messages** pages back,
  new messages poll in every 8 seconds and append without moving
  focus.
- Delete for me / clear for me are stored ONLY on the phone
  (prefs: hidden message ids, max 500 per scope, plus the public
  cleared-before seq, scoped to the signed-in email). Zero hosting
  cost, no backend table. Other members still see everything, and
  the messages return on a reinstall or another phone. Members
  have no delete-for-everyone.
- Message Admin team: private thread between the user and the
  admin team. Unread admin replies add a count to the Home **Chat**
  button and to **Message Admin team**. Opening the thread marks
  replies read. Long press a message for **Copy message** and, on
  your own text/voice messages, **Delete for me** (phone only;
  the admin team still sees it). The user cannot clear the thread.
- Voice notes (Message Admin team only, never public chat): tap
  **Record voice note** (microphone permission is asked at that
  moment), focus moves straight to **Send voice note** with
  **Cancel recording** as the next swipe. Send stops the recording
  and uploads at once — recorded at about 24 kbps AAC mono
  (roughly 180 KB per minute, 360 KB for the 2 minute maximum),
  so there is no compress step. The recording time is in the
  status line (updated every second) and announced every
  15 seconds. **Stop recording and preview** remains for anyone
  who wants to listen, re-record or delete before sending. A
  failed send keeps the recording for retry. Received voice notes
  have a **Play** button; delete is in the long-press options.
  Limits: 2 minutes / about 1 MB per note, 20 notes and about
  10 MB per member per Pakistan day.
- A muted user sees a clear notice in public chat and cannot send
  there, but can still message the admin team. A member blocked
  from messaging the admin team cannot send text or voice there;
  admin replies still work.
- Report message: long press another member's public message ->
  **Report message by <name>** opens a screen with the quoted
  reported message + author, a **Reason for report** field, **Send
  report to admin team**, and an optional voice note section (same
  record flow; while recording focus is on Send report and Cancel
  recording is the next swipe). At least one of a written reason /
  a voice note is required. The report lands in the reporter's own
  Message Admin team thread as a `kind='report'` message with the
  quoted snapshot (copied at report time, so it survives the
  original being deleted), the reason and the optional voice
  attachment; it is never shown in public chat. One report per
  member per message (a repeat answers "already reported"), max
  5 reports per member per hour, and a voice attachment counts
  toward the daily voice cap. Reporting stays allowed for muted
  members and members blocked from messaging the admin team; only
  a blocked account is rejected.

## BCW Admin (chatModeration right; owner always)

Dashboard → **Chat** (unread count in the label) →
**Admin team messages** or **Public chat moderation**.

- Admin team messages: one swipe per user thread (name, last
  message time, unread count including any message reports,
  muted/blocked state); tap opens the
  thread (marks read). Reply box + **Send reply**, voice reply
  (same record → Send/Cancel flow), **Block/Unblock … for
  messaging admin team**, **Mute/Unmute in public chat, <name>**,
  and **Clear chat, <name>** (confirm twice). Each message is one
  swipe stop; long press for **Copy message** or **Delete message
  / voice note for everyone**. Voice notes keep a Play button.
- Public chat moderation: each message is one swipe stop; long
  press for **Copy message**, **Delete message for everyone**, or
  **Mute/Unmute in public chat, <name>**. **Clear public chat**
  button (confirm twice). Mute is also on the user detail screen.
- Admin delete/clear removes messages FOR EVERYONE and
  hard-deletes the rows from hosting, including voice audio
  blobs. The right is **Chat: read admin team messages, reply,
  delete and clear chat messages, mute users** in Admin team →
  Rights. Default OFF for team admins; the owner always has it.
  Server enforces it on every endpoint.

## Backend

Tables (created additively by `backend/src/chat.js`, also in
`backend/schema.sql`): `chat_messages`, `chat_mutes`,
`admin_thread_messages` (per-user thread, read markers both ways,
voice audio base64 columns, message-report snapshot columns),
`admin_thread_blocks`. No table for delete-for-me/clear-for-me
(phone prefs only).

Voice audio retention: blobs older than 90 days are removed when
the thread is opened (initial load / load older, not polls; at
most once an hour per thread per isolate). The message row stays
as a text note ("Voice note (audio deleted after 90 days)", caption
kept). Size math at 24 kbps: 24,000 / 8 = 3,000 bytes/second =
180 KB/minute, 360 KB per 2 minute note; stored base64 in D1 is
about a third larger again (~240 KB/minute, ~480 KB per note),
plus small container overhead.

Endpoints: `GET/POST /api/chat/public`,
`POST /api/chat/public/:messageId/report`, `GET/POST
/api/chat/admin-thread`, `POST /api/chat/admin-thread/voice`,
`GET /api/chat/admin-thread/messages/:id/audio`,
`GET /api/chat/summary`, `GET /api/admin/chat/threads`,
`GET /api/admin/chat/threads/:userId`,
`POST /api/admin/chat/threads/:userId/reply|voice|clear`,
`GET /api/admin/chat/threads/:userId/messages/:id/audio`,
`POST /api/admin/chat/threads/:userId/messages/:id/delete`,
`GET /api/admin/chat/public`,
`POST /api/admin/chat/public/:messageId/delete`,
`POST /api/admin/chat/public/clear`,
`POST /api/admin/chat/users/:userId/mute|unmute|thread-block|thread-unblock`.
There is deliberately no member delete/clear endpoint and no
public-chat voice endpoint.
Cursor paging with `?after=<seq>` / `?before=<seq>`, page size 50.
Limits: 1000 characters per message, 15 messages/minute per user
(60/minute for admin replies), 5 message reports/hour per user.
`GET /api/admin/chat/threads` also returns `unreadReports` and
`unreadChatMessages` (plain unread excluding reports), and
`GET /api/admin/stats` returns `unreadMessageReports`; BCW Admin
posts a separate "new message report" notification kind (own
notification ID/baseline in `AdminNotify`), so one report alerts
once as a report, not again as a chat message. Opening the
reporter's thread marks the report read.

Presence (online/last seen on chat messages and profiles) and push
notifications for chat/reports/approvals/updates are documented in
`docs/PRESENCE-PUSH.md`.

## Personal messages (2026-12-24, local, not staged)

1-to-1 chat between accepted friends only (`backend/src/personal.js`,
`shell/src/PersonalMessages.java`). Friend request is mandatory:
profile button states are Send friend request / Request sent (cancel)
/ Accept + Reject + Block / Message. My friends (in My profile) lists
Friends, Sent and Received pending. Inbox is newest first with unread
counts; opening a chat focuses the first unread message and announces
the unread count, same as the other chats.

Feature control (four separate controls): `friend-requests`
(Friend requests / Friends section: requests, My friends, search,
block/settings) is **On for ordinary members from the start** so
people can make friends now, with its own Off-coming soon/Hidden
and For-testers choice; `personal-messages` (the 1-to-1 chats)
stays Off/Coming soon ordinary, Owner/Admin/testers test;
`chat-files-personal` and `chat-voice-personal` (ordinary members
start text-only). Both sides must have the relevant access.
Accepted friends get **no Message button** (profile or My friends)
and no chat access until Personal messages is On for both sides.
My friends sits in My profile, and in Chat while Personal
messages is still Coming soon.

Friend presence: on a real online/offline transition the server
sends a silent `friend_presence` data push to accepted friends
only (sender visibility `everyone` only, friend-requests feature
allowed both sides, public 2.11.8+ only so older builds never
show it). The phone speaks it through the member's own screen
reader only while the app is in front — never a shade
notification — with a Settings On/Off (default On). Initial
friends-list snapshots seed silently; one known-state map
dedupes push against refresh. Privacy: name-only search, email/WhatsApp never in
any response, friend-request setting everyone/nobody, block removes
friendship (unblock does not restore it). Delete for me is server-side
per member; Delete for everyone is own-message only and removes the
friend's shade notification. Reports land in the reporter's Message
Admin team thread as a snapshot. There is deliberately NO Admin/Owner
endpoint to read personal messages; any future review is undecided
and must be disclosed, report-based and logged if ever approved.

Deleted-message shade removal: public/official/admin-thread/personal
deletes send a data-only `message_deleted` push (ids only, no text)
to deletion-capable app versions only (public 2.11.7+, admin
2.10.12+); the phone removes exactly that message from the stacked
notification, reposts the rest silently, and tombstones the id so a
late original push stays out of the shade.

Profile: full name, Gmail and WhatsApp are fields of the one bundled
profile approval (no separate name-change feature). Approving a bundle
with a new Gmail requires the `emailChange` right; the verification
code then goes to the new Gmail and the address changes only when the
member enters it. WhatsApp uniqueness is rechecked at approval.
