# BCW Tools Pro — declared permissions

Owner decision (2026-12-16): declare a maximal permission set in the
public APK now, so future OTA tools can request what they need at use
time without rebuilding the APK. Runtime (dangerous) permissions are
**never requested at launch** — only when a tool actually calls for
them (Permission Centre or the tool itself). Users can deny/revoke any
of them in Android Settings; tools must handle denial gracefully.

Minimum Android: 7.0 (API 24). Target: Android 15 (API 35).

## Public app (BCW Tools Pro) — 71 declared

Normal (auto-granted, no prompt): INTERNET, ACCESS_NETWORK_STATE,
ACCESS_WIFI_STATE, CHANGE_WIFI_STATE, CHANGE_NETWORK_STATE, VIBRATE,
FLASHLIGHT, WAKE_LOCK, MODIFY_AUDIO_SETTINGS, FOREGROUND_SERVICE,
FOREGROUND_SERVICE_MEDIA_PLAYBACK, FOREGROUND_SERVICE_MICROPHONE,
FOREGROUND_SERVICE_CAMERA, FOREGROUND_SERVICE_LOCATION,
FOREGROUND_SERVICE_CONNECTED_DEVICE, FOREGROUND_SERVICE_DATA_SYNC,
RECEIVE_BOOT_COMPLETED, REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
USE_BIOMETRIC, USE_FINGERPRINT (≤API 28), NFC, TRANSMIT_IR,
SET_WALLPAPER, EXPAND_STATUS_BAR, KILL_BACKGROUND_PROCESSES,
REORDER_TASKS, SET_ALARM, USE_EXACT_ALARM, SCHEDULE_EXACT_ALARM,
DISABLE_KEYGUARD, TURN_SCREEN_ON.

Dangerous (runtime prompt when a tool needs it): CAMERA, RECORD_AUDIO,
READ_MEDIA_IMAGES, READ_MEDIA_VIDEO, READ_MEDIA_AUDIO,
READ_MEDIA_VISUAL_USER_SELECTED, READ_EXTERNAL_STORAGE (≤API 32),
WRITE_EXTERNAL_STORAGE (≤API 29), ACCESS_COARSE_LOCATION,
ACCESS_FINE_LOCATION, READ_CONTACTS, WRITE_CONTACTS, GET_ACCOUNTS,
READ_CALENDAR, WRITE_CALENDAR, READ_PHONE_STATE, CALL_PHONE,
ANSWER_PHONE_CALLS, ADD_VOICEMAIL, USE_SIP, PROCESS_OUTGOING_CALLS
(≤API 29), BODY_SENSORS, BODY_SENSORS_BACKGROUND,
ACTIVITY_RECOGNITION, BLUETOOTH (≤API 30), BLUETOOTH_ADMIN (≤API 30),
BLUETOOTH_CONNECT, BLUETOOTH_SCAN, BLUETOOTH_ADVERTISE,
NEARBY_WIFI_DEVICES, UWB_RANGING, POST_NOTIFICATIONS,
ACCESS_NOTIFICATION_POLICY, READ_SMS, SEND_SMS, RECEIVE_SMS,
RECEIVE_MMS, RECEIVE_WAP_PUSH, READ_CALL_LOG, WRITE_CALL_LOG.

⚠️ **Play Store warning:** Google Play restricts SMS and call-log
permissions to default-handler apps. Before Play submission the
SMS/call-log group (READ_SMS, SEND_SMS, RECEIVE_SMS, RECEIVE_MMS,
RECEIVE_WAP_PUSH, READ_CALL_LOG, WRITE_CALL_LOG) must be removed or a
policy declaration approved, and other sensitive permissions
(location, contacts, phone, body sensors) will need declarations
explaining the tool that uses them. The permission list shown to
users at install will look very long. For direct APK sharing this set
works as-is.

## Deliberately NOT declared

- Signature/system-only permissions Android never grants third-party
  apps (e.g. INSTALL_PACKAGES, WRITE_SETTINGS is special-access,
  BIND_ACCESSIBILITY_SERVICE, BIND_DEVICE_ADMIN, BIND_VPN_SERVICE,
  SYSTEM_ALERT_WINDOW overlay, MANAGE_EXTERNAL_STORAGE all-files
  access, REQUEST_INSTALL_PACKAGES). These are special-access settings
  screens, not manifest runtime permissions; a future tool needing one
  requires a new APK + the user enabling it in Settings.
- ACCESS_BACKGROUND_LOCATION: Play-restricted and privacy-heavy;
  foreground location covers planned tools. Add later only with a
  concrete tool + declaration.

## Admin app (BCW Admin) — minimal

INTERNET, ACCESS_NETWORK_STATE, POST_NOTIFICATIONS only.

## Requesting at runtime

Permission Centre and tools request via web APIs inside the WebView
(getUserMedia for camera/microphone, geolocation, Notification),
which Capacitor's Bridge maps to the declared Android permissions.
Media/storage/contacts/calendar/phone/sensors/Bluetooth permissions
have no generic web API: a future OTA tool using them needs a native
Capacitor plugin in the shell (new APK) or a generic permission bridge
added to the shell. Declaring them now means the *permission* never
blocks an OTA tool; the *native bridge* is the remaining piece.
