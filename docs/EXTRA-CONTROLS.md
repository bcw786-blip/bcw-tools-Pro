# Admin Rights and Extra controls

Held bundle, owner order 21 Dec 2026. Nothing here is live until the
combined held update is published by the Owner.

## Rights

- A new team admin starts with **every right off**. The Owner turns
  on only what that admin needs, in Admin team, Rights.
- Granular rights split from the old broad rights:
  `profileApprovals`, `chatReply`, `reportsModeration`,
  `manageAnnouncements`, `manageFeatureControl`,
  `manageExtraControls`.
- A stored row from before these keys existed derives each granular
  right from its old broad right, so nobody loses trusted work until
  the Owner saves that admin's rights again. An explicitly stored
  false is always respected.
- Dangerous things stay Owner-only and are never delegable: admin
  team and rights management, identity linking and Admin tag,
  activity log, email settings and test email, update publishing,
  Make public, update testers, email-verification switch and VPN
  allowance.

## Extra controls delegation

Extra controls are delegated in two steps:

1. Turn on the **Extra controls** right for that admin.
2. The list under it opens; turn each individual control on or off
   for that admin. Every individual control starts off.

The server checks both steps on every change. Master right off
means that admin cannot change any extra control, whatever was
chosen before. A legacy admin who already held the master right
before individual choices existed keeps every control until the
Owner saves their rights again.

Every extra-control change is written to the Owner activity log,
and a team admin's change also alerts the Owner.

## Controls

Account and approvals: new registrations; profile change requests;
community group and channel submissions.

Manual account approval is a Feature control key
(`manual-account-approval`, default On), not an extra control:
Off approves a new account immediately after Gmail verification,
accounts already waiting stay waiting, Hidden never auto-approves,
and only the Owner can change it. While it is On, only the Owner
or an admin holding the Approve users right (default Off) sees
the waiting count, list and detail or receives the waiting push
alert.

Chat: Public chat posting by members; links in Public chat; voice
notes to Admin team; member voice notes per day (0 = no daily count
limit); member voice note size per day in MB (0 = no daily size
limit). Safety reports always still work, and the Owner/Admin team
is never trapped by a member pause.

Live Blind Cricket Matches: new cricket event requests; cricket
scoring changes. Viewing matches and scores always stays open.

Announcement: show or hide the announcement without deleting its
text.

Interface: Home section order; announcement position on Home; Home
welcome text in English and Urdu; Join section heading text; Tools
button text; Community heading text; app accent colour; button
corners; button spacing; app text size; Home hint lines; app
version on Home; latest videos shown on Home (1 to 10).

## Safe remote interface

Interface values are a closed list of fixed choices and short plain
text, validated on the server and whitelisted again on the phone.
Remote configuration can never run code. The phone caches the last
received interface: after it connects once, the new interface
replaces the old one and stays while offline. A damaged or unknown
cached value falls back to the default interface.

Defaults preserve the previous behaviour and interface exactly, so
nothing changes until the Owner deliberately moves a control.
