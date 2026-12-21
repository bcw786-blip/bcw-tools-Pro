# BCW security rules (owner order 2026-12-21)

Held with the combined update. Nothing here is live until the
Owner orders the final work.

## Protected sounds

The three final poll sounds (create: door + bell, vote: ballot
drop, ended: shutter) ship only inside
`assets/bcw_sounds.pack`, AES-256-GCM sealed per sound
(`shell/pack-poll-sounds.mjs`). No plain audio file for them
exists in the APK; `shell/build-apk.py` refuses to build while
plain poll `.ogg` files sit in `res/raw`. `ProtectedSounds.java`
opens a sound in memory only, checks its SHA-256 against the
final value, and plays it from memory: fully offline, no plain
copy written to storage, and clearing app data or reinstalling
changes nothing because the pack is part of the app itself.

Poll notification channels are silent (`_bcw2`); the app plays
the event's own sound itself when the notification arrives,
only when the member's channel settings allow a sound. Each
poll event (created / vote / ended) has its own On/Off choice
in View polls, saved on the phone and on the server
(`poll_created` / `poll_vote` / `poll_ended` preferences); the
vote notice names who voted on whose poll in the notification
shade only, never announced aloud in the app.

Honest limit: the app must be able to play its own sounds, so
a determined expert with the APK can still recover them, and
anyone can record them. This stops casual extraction and
makes tampering fail the integrity check (silence, never a
substitute sound). It is not, and cannot be, 100% theft-proof.

## Paid / ad-unlocked features (future)

The phone never decides. `backend/src/entitlements.js` is the
checked foundation:

1. The server records an entitlement only after the server
   itself has proof: payment verified with the provider, ad
   reward verified with the ad network, or an Owner grant.
   Nothing the phone sends is proof by itself.
2. Every server route for such a feature calls
   `assertEntitlement()` first. No record, expired, or
   revoked all refuse, whatever a modified app claims.
3. Offline paid content ships in a sealed pack; the server
   hands the opening key only to an entitled account. The key
   is never inside the APK.
4. Owner/Admin-tagged members pass for testing, as with
   feature control.

## Standing rules already in force

- Feature control (On / Off-coming soon / Hidden, plus
  per-feature tester access) is enforced on the server for
  server features, not only hidden in the app.
- Admin actions are checked against Rights on the server;
  dangerous actions are Owner-only.
- Passwords are one-way hashes; temporary-password help only.
- TamperCheck refuses a re-signed modified APK; R8 obfuscates
  the code. Neither stops an expert opening the file on a PC,
  which is why server-side checks above are the real gate.
