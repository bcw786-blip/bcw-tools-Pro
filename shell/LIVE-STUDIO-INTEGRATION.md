# BCW Live Studio — integration notes (parent integrates)

New files only (all in `shell/src/`, package `__PACKAGE__`):
`LiveStudio.java` (screens), `LiveStudioEngine.java` (GL
composition, MediaCodec AVC/AAC, mixer, multistream, recording),
`LiveStudioRtmp.java` (pure-Java RTMP/RTMPS publisher, no libs),
`LiveStudioStore.java` (model + AES-256-GCM Keystore-encrypted
state + password backup), `LiveStudioGuests.java` (3–4 guests
over the existing Cloudflare Realtime SFU/TURN),
`LiveStudioReaderMute.java`, `LiveStudioDevice.java`,
`LiveStudioService.java` (foreground service, live/record only).

Nothing else was edited: not MainActivity, FeatureStates, or
manifests.

## Entry points

- Screen: `LiveStudio.screen(act)` → `act.navShowScreen(...)`
  from the Tools list / wherever the owner wants it.
- Forward from MainActivity:
  `LiveStudio.onActivityResult(act, requestCode, resultCode, data)`
  (codes 24101–24105) and
  `LiveStudio.onRequestPermissionsResult(act, requestCode, ...)`
  (code 24110). Both return true when handled; check them before
  other handlers or after, codes do not collide with existing
  REQ_* (1001–1010).
- Feature control (owner orders 2026-12-25):
  - `LiveStudio.FEATURE_KEY = "live-studio"` (canonical, db.js),
    label "BCW Live Studio": **default Hidden** for ordinary
    members, Owner+Admin test first, **For testers Off**
    initially.
  - `LiveStudioGuests.FEATURE_KEY_GUESTS =
    "live-studio-guests"` (canonical, db.js/livestudio.js), label "Live Studio guests":
    **separate control, same defaults** (Hidden ordinary,
    Owner+Admin testing, For testers Off). Gate the "Guests:
    invite people into your stream" button (and guest join) on
    this key; the studio itself on the first key.
  - No fake controls: everything shown is wired; platform
    account sign-in (OAuth) is NOT shown because BCW has no
    platform app review/client IDs yet. Destinations use the
    member's own server address + stream key (YouTube/Facebook/
    Twitch/Kick/X ingest prefilled and editable; TikTok only
    when the account has third-party LIVE access — the screen
    says so plainly).

## Manifest additions needed

Permissions already present: CAMERA, RECORD_AUDIO, INTERNET,
FOREGROUND_SERVICE, FOREGROUND_SERVICE_CAMERA,
FOREGROUND_SERVICE_MICROPHONE. Add:

```xml
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION" />
...
<service
    android:name=".LiveStudioService"
    android:exported="false"
    android:foregroundServiceType="camera|microphone|mediaProjection" />
```

Admin app: same service entry only if Live Studio is also
offered in Admin; otherwise the Admin build must exclude
LiveStudio*.java or the service class will exist undeclared
(harmless, but startForeground will fail gracefully and the
stream then only runs while the app is in front). Decide with
owner; default assumption: public app only, staged
Owner/Admin/Testers per feature control.

## Backend guests (done: backend/src/livestudio.js; streaming needs none)

RTMP goes phone → platform directly, never through BCW hosting.
Guests are a **separate private session/room per programme**,
created by the host for that stream and closed with it — NOT
the public main Live Voice Room. Entry only by join code or
BCW invitation; waiting guests invisible/inaudible until
admitted. Same Cloudflare account and shared first
1000 GB/month free egress as the Voice Room (then ~$0.05/GB,
owner-verified 2026-12-25); BCW hosting carries only
signalling, permissions and session state, all media goes
through SFU/TURN. The usage guard therefore protects the
shared allowance across Voice Room + guests: server accounting
must sum both, block NEW guest sessions at the guard, and
never kill a running stream or the Voice Room. Client aligned to the implemented contract
(documented at the top of `LiveStudioGuests.java`):
`/api/live-studio/guests/host/start|state|admit|mute|remove|
invite|end`, `/join`, `/guest/state|leave`,
`/rtc/publish|subscribe|renegotiate|tracks/close`
(same shapes as `backend/src/voiceroom.js`; track kinds
`host-mic`, `guest-mic`, `guest-cam`). Server must enforce:
join code single-session + expires with session, rate-limited
joins, only admitted guests subscribable, admitted ≤ maxGuests
(hard cap 4), guest token scoped to session, monthly usage
accounting with guard that blocks NEW guest sessions at the
guard (never kills a running stream), usage returned in
start/state. SFU/TURN app `bcw-live-voice` verified existing;
billing is not readable from the app, so the guest UI shows
bitrate-based estimates + warnings at 75/90% of the guard and
the owner hard guard (default 800 GB, UI-capped at 950 GB) sits
before the shared 1000 GB free allowance. Track naming: include guestId in trackName/id if
possible so the host maps remote tracks to guests exactly
(client falls back to rtcSessionId/publisherUserId matching).

## Known risks / must phone-test before claiming

1. **WebRTC native init once per process.** VoiceEngine and
   LiveStudioGuests both call `PeerConnectionFactory.initialize`.
   VoiceEngine documents a native abort on repeat init. Unify
   into one shared init flag (e.g. in BcwApplication or a
   package-private VoiceEngine helper) before release; until
   then, using Voice Room and Guests in one app session is a
   crash risk. Also two factories/ADMs: guests + voice room
   must not run simultaneously.
2. **Host mic sharing.** Host publishes `host-mic` via WebRTC
   while the stream mixer captures the mic with AudioRecord.
   Concurrent capture is phone-dependent (Android 10+ may
   attenuate/silence one). Test on owner's Samsung; fallback
   toggle "Guests can hear me" exists.
3. **Screen capture FGS ordering (Android 14+).** VirtualDisplay
   creation needs the mediaProjection foreground service
   running first; engine starts the service on go-live/record.
   Preview-only screen source before live may fail on some
   phones — error words cover it; test.
4. **Guest camera** frames convert I420→Bitmap capped ~12 fps,
   max 2 camera guests. Heavy; audio-first default. Only claim
   tested capacity (guests/cameras) after phone tests.
5. **Echo** without headphones: host monitor + mic pickup.
   UI warns; monitor volume separate from stream volume.
6. Encoder/GL path, RTMP to real YouTube/Facebook keys,
   multistream upload, recording file, Reader-mute detection
   (accessibility playback configs + focus fallback) all need
   the staged phone test. RTMP protocol core was verified
   against a fake RTMP server on the desktop JVM (handshake,
   connect, createStream, publish, metadata, AVC/AAC sequence
   headers + frames, chunking); no real platform was contacted.

## Battery behaviour (built in)

Nothing runs closed/idle: render loop only for preview-on-screen
or live/record; camera/screen/players/encoders/FGS only then;
guest polling/WebRTC only during a guest session; health screen
updates only while open. While live, battery saver (default on)
steps down preview rate → fade effects → encoder bitrate on
thermal/battery signals and announces each step; profile
Auto/Light/Balanced/High/Custom clamps to encoder capability;
load warning before heavy scenes; same encode reused for all
destinations + recording.

## Guidebook: exact screen-reader labels (main path)

Main screen order: heading "BCW Live Studio"; "Preview and
status"; preview picture description "Live preview picture.
Viewers see exactly this picture, never these controls.";
"Scenes"; "On air scene: <name>" / "Scene: <name>. Tap to
switch"; "Manage scenes"; "Sources in <scene>"; "Scene summary,
spoken"; "Live controls"; "Hold to talk" (description: "Hold to
talk. Press and hold to open your microphone and lower other
sound. Release to return to normal."); "Microphone: open. Tap
to mute" / "Microphone: muted. Tap to open"; "Audio mixer";
"Destinations: <n> saved, <n> switched on, <n> ready"; "Guests:
invite people into your stream"; "Pre-live checklist"; "Go
live" / "Stop live"; "Start recording" / "Stop recording";
"Take snapshot picture"; "Stream health"; "Templates and
ready-made scenes"; "Settings".

Numeric controls everywhere follow one pattern: a line
"<label>: <value> <unit>", then "Decrease <label>, now <value>
<unit>" and "Increase <label>, now <value> <unit>". Choices:
"<label>: <current>. Tap to change". Toggles: "<label>: on/off.
Tap to change".

Guests screen: "Open guest session"; "Join code from the
host"; "Your name, shown to the host and viewers"; "Join with
my camera"; "Join guest session"; host: "Copy invitation
message", "Share invitation", "Invite a BCW member by name",
"Send BCW invitation", "Waiting guests", "Admit <name>",
"Remove <name>", "Admitted guests, in your stream",
"<name> volume in stream", "<name> muted", "Add <name> camera
to on-air scene", "Close guest session"; guest: "My microphone
muted", "Leave guest session".

Destinations: "Add YouTube/Facebook/Twitch/Kick/TikTok/X
(Twitter)/Custom RTMP or RTMPS server"; edit screen fields
"Name", "Server address, rtmp or rtmps", "Stream key, hidden
while typing", "Stream title, for your record", "Description,
for your record", "Privacy, set on the platform page",
"Category, for your record", buttons "Save destination",
"Test connection, does not go live", "Remove destination",
toggle "Use for next stream".
