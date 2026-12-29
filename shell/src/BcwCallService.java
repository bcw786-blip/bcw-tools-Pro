package __PACKAGE__;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.media.AudioRecord;
import android.media.MediaPlayer;
import android.media.MediaRecorder;
import android.media.RingtoneManager;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.AutomaticGainControl;
import android.media.audiofx.NoiseSuppressor;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.telecom.Call;
import android.telecom.CallAudioState;
import android.telecom.InCallService;
import android.telecom.PhoneAccountHandle;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityManager;
import java.io.File;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * BCW Phone in-call service (default dialer). Incoming call:
 * full screen when the phone is locked/idle, small banner below
 * the status bar while another app is open (Android decides from
 * the full-screen intent), call announcer over a ducked ringtone,
 * quick-reply SIM message. Recording: direct only where the phone
 * permits it; otherwise speaker + microphone with strong offline
 * cleanup. No root, no exploit, no earpiece interception.
 */
public class BcwCallService extends InCallService {
    public static BcwCallService instance;
    public static final List<Call> calls = new ArrayList<Call>();
    private static final int NOTIF_ID = 8801;
    private TextToSpeech tts;
    private boolean ttsReady;
    private MediaPlayer ringPlayer;
    private AudioManager audioManager;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private Runnable announceRunnable;
    private Runnable announceFinishRunnable;
    private Call announceCall;
    private String announceText;
    private int announceRepeats;
    private int announceGapSeconds;
    private int announceCount;
    private int announceWaits;
    private int announceGeneration;
    private boolean announcerDuckHeld;
    // Ringtone duck coordination (owner order 2026-12-25):
    // full ringtone for the first user gap, then duck
    // ONLY while accessibility speech is actually playing
    // (AudioPlaybackCallback, API 26+), with the duration
    // estimate as fallback when no such audio is seen
    // (older Android, or a screen reader whose voice does
    // not use the accessibility usage). Focus ducking on
    // the call screen goes through the same gate, so it
    // can neither cut the first full ring nor fight the
    // announcer's own duck/release.
    private long ringFullUntil;
    private boolean accessibilityAudioActive;
    private boolean seenAccessibilityAudio;
    private boolean announcerAwaitingEnd;
    private int awaitingGeneration;
    // Announcement speech identification (owner report
    // 2026-12-26: second announcement disturbed the ring
    // volume). Accessibility audio is global: it cannot say
    // WHICH speech is playing. The old code armed the
    // end-detector the moment an announcement was sent, so
    // the end of other speech already playing/queued ahead
    // of it (focus speech, notification, phone system) was
    // taken as the announcement ending: ring rose, the real
    // announcement then spoke and ducked again, and the
    // next repeat was timed from the false end. Now an
    // announcement is only sent into quiet (brief deferral
    // while other accessibility speech plays), and only
    // audio seen STARTING after it was sent counts as its
    // speech; only that speech ending finishes it.
    private boolean announceSpeechSeen;
    private long announceEstimateMs;
    private int announceDeferCount;
    private String lastNotificationSignature = "";
    // Ringing notification posted once per ringing call:
    // a details refinement (SIM slot or contact name
    // resolving after the first post) must not re-post it,
    // because each update is a fresh notification event
    // the screen reader may speak again over the announcer.
    private Call ringingNotifiedFor;
    // Accessibility-speech duck hold: speech audio can stop
    // briefly between sentences of one announcement.
    // Raising the ringtone in that gap and ducking again
    // for the next sentence is the repeated ducking
    // disturbance; hold the duck briefly across the gap
    // so one announcement ducks and rises exactly once.
    private long accessibilityDuckUntil;
    private long focusFallbackUntil;
    private Runnable announceFallbackRunnable;
    private Runnable announceGraceRunnable;
    private Runnable focusFallbackRunnable;
    private Object playbackCallback;
    private String currentUtteranceId;
    private int currentUtteranceGeneration;
    private boolean quickReplyOpen;
    private CallRecorder recorder;
    private Call ringingFor;
    private boolean recordingWanted;

    @Override public void onCreate() {
        super.onCreate();
        instance = this;
        audioManager = (AudioManager) getSystemService(AUDIO_SERVICE);
        ensureChannel(this);
        // Warm the direct announcer voice now, so it can speak
        // with the first ring instead of after engine start-up.
        // Only with NO screen reader running: with one, the
        // announcer goes through the screen reader itself and
        // a direct engine must never also speak (owner heard
        // Google female over his Eloquence screen reader).
        if (!screenReaderEnabled()) ensureTts();
    }
    @Override public void onDestroy() {
        stopRinging();
        stopAnnouncer();
        // Mic must never outlive the call service
        // (battery/crash audit 2026-12-25).
        stopRecording();
        if (tts != null) { tts.stop(); tts.shutdown(); }
        if (instance == this) instance = null;
        super.onDestroy();
    }
    public static void ensureChannel(Context ctx) {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager)
            ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm.getNotificationChannel("bcw_calls_v2") == null) {
            NotificationChannel channel = new NotificationChannel(
                "bcw_calls_v2", "BCW Phone calls",
                NotificationManager.IMPORTANCE_HIGH);
            // Silent: BCW Phone plays the one chosen ringtone
            // itself (IN_CALL_SERVICE_RINGING). A channel sound
            // here would be a second bell over it.
            channel.setSound(null, null);
            channel.setDescription("Incoming and ongoing BCW Phone calls");
            channel.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            nm.createNotificationChannel(channel);
        }
        // SIM message tones: BCW's own tone or the phone tone,
        // chosen in BCW Phone settings. Separate channels
        // because a channel sound cannot change after creation.
        if (nm.getNotificationChannel("bcw_sms_bcw2") == null) {
            NotificationChannel sms = new NotificationChannel(
                "bcw_sms_bcw2", "BCW Phone SIM messages",
                NotificationManager.IMPORTANCE_HIGH);
            int resId = ctx.getResources().getIdentifier(
                "bcw_sms_tone", "raw", ctx.getPackageName());
            if (resId != 0) {
                sms.setSound(Uri.parse("android.resource://"
                    + ctx.getPackageName() + "/" + resId),
                    new android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes
                            .USAGE_NOTIFICATION)
                        .setContentType(android.media.AudioAttributes
                            .CONTENT_TYPE_SONIFICATION)
                        .build());
            }
            nm.createNotificationChannel(sms);
        }
        if (nm.getNotificationChannel("bcw_sms_phone") == null) {
            NotificationChannel sms = new NotificationChannel(
                "bcw_sms_phone", "BCW Phone SIM messages, phone tone",
                NotificationManager.IMPORTANCE_HIGH);
            nm.createNotificationChannel(sms);
        }
        if (nm.getNotificationChannel("bcw_phone") == null) {
            NotificationChannel channel = new NotificationChannel(
                "bcw_phone", "BCW Phone",
                NotificationManager.IMPORTANCE_DEFAULT);
            nm.createNotificationChannel(channel);
        }
    }

    @Override public void onCallAdded(Call call) {
        super.onCallAdded(call);
        // Register the callback only for a call seen for
        // the first time. Re-registering the same callback
        // on a call already tracked can deliver every state
        // change twice, and each duplicate ringing report
        // restarted the ringtone and the announcer.
        if (!calls.contains(call)) {
            calls.add(call);
            call.registerCallback(callback);
        }
        int state = call.getState();
        if (state == Call.STATE_RINGING) {
            onRinging(call);
        } else {
            showCallUi();
            maybeAutoRecord(call);
        }
        refreshNotification();
    }
    @Override public void onCallRemoved(Call call) {
        super.onCallRemoved(call);
        call.unregisterCallback(callback);
        calls.remove(call);
        if (ringingFor == call && !calls.isEmpty()) {
            // The ringing call ended while another call
            // remains (call waiting declined/expired): its
            // ringtone and announcer must stop too, not keep
            // repeating and ducking over the remaining call,
            // and the stale guard must not block a later
            // ringing call.
            stopRinging();
            stopAnnouncer();
        }
        if (calls.isEmpty()) {
            stopRinging();
            stopAnnouncer();
            stopRecording();
            cancelNotification();
        } else {
            refreshNotification();
        }
        BcwCallActivity.refresh();
    }

    private final Call.Callback callback = new Call.Callback() {
        @Override public void onStateChanged(Call call, int state) {
            if (state == Call.STATE_RINGING) {
                onRinging(call);
            } else if (state == Call.STATE_ACTIVE
                    || state == Call.STATE_DIALING
                    || state == Call.STATE_CONNECTING) {
                // Only the ringing call leaving RINGING stops
                // the ringtone/announcer. Another call's state
                // change must not kill (or, via a later ringing
                // re-report, restart) this call's announcement.
                if (ringingFor == null || ringingFor == call) {
                    stopRinging();
                    stopAnnouncer();
                }
                showCallUi();
                maybeAutoRecord(call);
            } else if (state == Call.STATE_DISCONNECTED
                    || state == Call.STATE_DISCONNECTING) {
                if (ringingFor == null || ringingFor == call) {
                    stopRinging();
                    stopAnnouncer();
                }
            }
            refreshNotification();
            BcwCallActivity.refresh();
        }
        @Override public void onDetailsChanged(Call call,
                Call.Details details) {
            refreshNotification();
            BcwCallActivity.refresh();
        }
    };

    public static Call ringingCall() {
        for (Call c : calls) {
            if (c.getState() == Call.STATE_RINGING) return c;
        }
        return null;
    }
    public static Call primaryCall() {
        Call ringing = ringingCall();
        if (ringing != null) return ringing;
        for (Call c : calls) {
            if (c.getState() == Call.STATE_ACTIVE) return c;
        }
        return calls.isEmpty() ? null : calls.get(0);
    }
    public static String numberOf(Call call) {
        try {
            Uri handle = call.getDetails().getHandle();
            if (handle == null) return "";
            String ssp = handle.getSchemeSpecificPart();
            return ssp == null ? "" : Uri.decode(ssp);
        } catch (Exception e) { return ""; }
    }
    public static int slotOf(Context ctx, Call call) {
        try {
            PhoneAccountHandle handle =
                call.getDetails().getAccountHandle();
            return BcwPhone.slotForHandle(ctx, handle);
        } catch (Exception e) { return 0; }
    }

    private void onRinging(Call call) {
        // onCallAdded and the state callback can both report the
        // same ringing call; ring and announce only once for it.
        // Do not show the screen or re-post the notification
        // again either: re-launching the activity rebuilt the
        // incoming screen and re-focused its heading, so the
        // screen reader spoke "Incoming call" again over the
        // announcer, and each notification update could be
        // announced again by the phone system.
        // The guard is ringingFor alone, never ringPlayer:
        // if the player failed to start, a duplicate report
        // must still not restart the announcer (resetting
        // its repeat count and gap, so extra announcements
        // duck the ringtone again). Proven root cause of
        // the guard never holding: startRinging() called
        // stopRinging(), which cleared ringingFor, so every
        // duplicate report passed this check. startRinging
        // now preserves it (see there).
        if (ringingFor == call) {
            return;
        }
        ringingFor = call;
        quickReplyOpen = false;
        // Screen first, then ring and announcer together;
        // notification last (its contact lookup must not
        // delay the incoming screen).
        showCallUi();
        startRinging();
        startAnnouncer(call);
        refreshNotification();
    }
    private void showCallUi() {
        try {
            Intent intent = new Intent(this, BcwCallActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            startActivity(intent);
        } catch (Exception ignored) {}
    }

    // ---------- ringtone + ducking ----------
    private void startRinging() {
        // Preserve ringingFor across the internal stop:
        // stopRinging() clears it, which silently disarmed
        // the duplicate-ringing guard in onRinging, so a
        // second report of the same call restarted the
        // ringtone from the beginning and reset the
        // announcer. Only a call actually leaving RINGING
        // (answered, ended, removed) clears the guard.
        Call keepRingingFor = ringingFor;
        stopRinging();
        ringingFor = keepRingingFor;
        try {
            Uri uri;
            if ("bcw".equals(BcwPhone.pref(this, "ringtone", "bcw"))) {
                int resId = getResources().getIdentifier(
                    "bcw_ringtone", "raw", getPackageName());
                uri = resId == 0
                    ? RingtoneManager.getDefaultUri(
                        RingtoneManager.TYPE_RINGTONE)
                    : Uri.parse("android.resource://" + getPackageName()
                        + "/" + resId);
            } else if ("phone_custom".equals(
                    BcwPhone.pref(this, "ringtone", "bcw"))
                    && !BcwPhone.pref(this, "ringtone_uri", "")
                        .isEmpty()) {
                uri = Uri.parse(
                    BcwPhone.pref(this, "ringtone_uri", ""));
            } else {
                uri = RingtoneManager.getDefaultUri(
                    RingtoneManager.TYPE_RINGTONE);
            }
            ringPlayer = new MediaPlayer();
            ringPlayer.setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build());
            ringPlayer.setDataSource(this, uri);
            ringPlayer.setLooping(true);
            ringPlayer.prepare();
            ringPlayer.start();
            registerPlaybackCallback();
            applyRingVolume();
        } catch (Exception ignored) {}
    }
    public void stopRinging() {
        ringingFor = null;
        unregisterPlaybackCallback();
        accessibilityAudioActive = false;
        accessibilityDuckUntil = 0;
        announcerAwaitingEnd = false;
        announceSpeechSeen = false;
        announceDeferCount = 0;
        // No stale focus-duck estimate may leak into the
        // next call and duck its first ring.
        focusFallbackUntil = 0;
        if (focusFallbackRunnable != null) {
            handler.removeCallbacks(focusFallbackRunnable);
            focusFallbackRunnable = null;
        }
        ringFullUntil = 0;
        if (ringPlayer != null) {
            try { ringPlayer.stop(); } catch (Exception ignored) {}
            ringPlayer.release();
            ringPlayer = null;
        }
    }
    /**
     * One place decides ringtone volume from every duck
     * reason, so reasons can never unduck each other:
     * quick replies open, announcer actually speaking
     * (or its estimate fallback), accessibility speech
     * actually playing after the first full-ring gap, or
     * a focus-speech estimate fallback. Otherwise full.
     */
    private void applyRingVolume() {
        if (ringPlayer == null) return;
        long now = System.currentTimeMillis();
        boolean duck = quickReplyOpen
            || announcerDuckHeld
            || ((accessibilityAudioActive
                    || now < accessibilityDuckUntil)
                && now >= ringFullUntil)
            || (now < focusFallbackUntil
                && now >= ringFullUntil);
        try {
            float volume = duck ? 0.08f : 1f;
            ringPlayer.setVolume(volume, volume);
        } catch (Exception ignored) {}
    }
    /** Legacy entry kept for callers: a plain duck request
     *  is treated as focus speech with a short estimate,
     *  still gated by the first full-ring gap. */
    public void duckRing(boolean duck) {
        if (duck) {
            noteFocusSpeech(2500);
        } else {
            focusFallbackUntil = 0;
            applyRingVolume();
        }
    }
    /**
     * Call-screen accessibility focus landed and the
     * screen reader is about to speak this stop. During
     * the first full-ring gap nothing ducks. After it,
     * actual accessibility audio (playback callback)
     * drives the duck; the estimate is only a fallback
     * when such audio has never been seen on this call
     * (API below 26, or a voice on another usage).
     */
    public void noteFocusSpeech(long estimateMs) {
        if (ringPlayer == null) return;
        long now = System.currentTimeMillis();
        if (seenAccessibilityAudio
                && Build.VERSION.SDK_INT >= 26) {
            // Trust the callback: speech starting will duck
            // the moment it actually plays (and the first
            // full-ring gap still applies in applyRingVolume).
            applyRingVolume();
            return;
        }
        // Estimate fallback (no accessibility audio ever
        // seen: older Android or a voice on another usage).
        // Remember it even inside the first full-ring gap:
        // applyRingVolume gates it until the gap ends, so
        // focus speech still playing across the boundary
        // ducks from the boundary instead of being lost.
        long bounded = Math.max(600, Math.min(5000, estimateMs));
        focusFallbackUntil = now + bounded;
        applyRingVolume();
        if (focusFallbackRunnable != null) {
            handler.removeCallbacks(focusFallbackRunnable);
        }
        focusFallbackRunnable = new Runnable() {
            public void run() {
                focusFallbackRunnable = null;
                focusFallbackUntil = 0;
                applyRingVolume();
            }
        };
        handler.postDelayed(focusFallbackRunnable, bounded);
    }
    public void setQuickReplyOpen(boolean open) {
        quickReplyOpen = open;
        applyRingVolume();
    }
    // ---------- actual accessibility-audio detection ----------
    private void registerPlaybackCallback() {
        if (Build.VERSION.SDK_INT < 26
                || playbackCallback != null
                || audioManager == null) return;
        try {
            AudioManager.AudioPlaybackCallback callback =
                new AudioManager.AudioPlaybackCallback() {
                @Override public void onPlaybackConfigChanged(
                        List<AudioPlaybackConfiguration> configs) {
                    boolean active = false;
                    if (configs != null) {
                        for (AudioPlaybackConfiguration config
                                : configs) {
                            try {
                                if (config.getAudioAttributes()
                                        .getUsage()
                                        == AudioAttributes
                                            .USAGE_ASSISTANCE_ACCESSIBILITY) {
                                    active = true;
                                    break;
                                }
                            } catch (Exception ignored) {}
                        }
                    }
                    onAccessibilityAudioChanged(active);
                }
            };
            playbackCallback = callback;
            audioManager.registerAudioPlaybackCallback(
                callback, handler);
        } catch (Exception ignored) {
            playbackCallback = null;
        }
    }
    private void unregisterPlaybackCallback() {
        if (playbackCallback == null || audioManager == null) {
            playbackCallback = null;
            return;
        }
        if (Build.VERSION.SDK_INT >= 26) {
            try {
                audioManager.unregisterAudioPlaybackCallback(
                    (AudioManager.AudioPlaybackCallback)
                        playbackCallback);
            } catch (Exception ignored) {}
        }
        playbackCallback = null;
    }
    private void onAccessibilityAudioChanged(boolean active) {
        if (active) seenAccessibilityAudio = true;
        boolean was = accessibilityAudioActive;
        accessibilityAudioActive = active;
        if (active && announceGraceRunnable != null) {
            // Speech resumed inside the grace window (next
            // queued sentence): not the end yet.
            handler.removeCallbacks(announceGraceRunnable);
            announceGraceRunnable = null;
        }
        if (active && !was && announcerAwaitingEnd
                && !announceSpeechSeen) {
            // First accessibility speech starting after the
            // announcement was sent into quiet: this is the
            // announcement speaking. The estimate timers must
            // no longer finish it mid-speech (they fired
            // while slow/queued speech was still playing,
            // raising the ring over it and timing the next
            // repeat to overlap it). Only this speech ending
            // finishes it, with a long safety cap in case
            // other speech keeps the audio active after it.
            announceSpeechSeen = true;
            if (announceFallbackRunnable != null) {
                handler.removeCallbacks(announceFallbackRunnable);
                announceFallbackRunnable = null;
            }
            scheduleAnnouncementFinish(awaitingGeneration,
                announceEstimateMs + 6000);
        }
        if (was && !active) {
            // Hold the duck briefly across a possible
            // between-sentence gap in the same speech, so
            // the ringtone does not blast up and duck again
            // mid-announcement. If no speech resumes, the
            // delayed re-apply raises it once, still well
            // before the announcer's own finish grace ends.
            accessibilityDuckUntil =
                System.currentTimeMillis() + 500;
            handler.postDelayed(new Runnable() {
                public void run() { applyRingVolume(); }
            }, 550);
        }
        applyRingVolume();
        if (was && !active && announcerAwaitingEnd
                && announceSpeechSeen) {
            // Announcement speech actually ended. Short
            // grace for a queued continuation, then finish
            // (ring back full, next repeat after the gap).
            // An end with no speech seen since sending is
            // some other speech ending before the
            // announcement started; it must not finish it.
            final int generation = awaitingGeneration;
            if (announceGraceRunnable != null) {
                handler.removeCallbacks(announceGraceRunnable);
            }
            announceGraceRunnable = new Runnable() {
                public void run() {
                    announceGraceRunnable = null;
                    if (!accessibilityAudioActive
                            && announcerAwaitingEnd
                            && generation
                                == awaitingGeneration) {
                        announcerAwaitingEnd = false;
                        finishAnnouncement(generation);
                    }
                }
            };
            handler.postDelayed(announceGraceRunnable, 1000);
        }
    }
    public boolean isQuickReplyOpen() { return quickReplyOpen; }

    // ---------- call announcer ----------
    /**
     * One voice only (owner phone test 2026-12-24: he heard
     * Google female AND his Eloquence screen reader together).
     * Cause: the announcer spoke through a direct TextToSpeech
     * on TTS_DEFAULT_SYNTH, while the running screen reader
     * also spoke the incoming screen in its own voice setup.
     * Fix: with a screen reader running, announce ONLY as an
     * accessibility announcement, so the running screen
     * reader speaks it in its own default route (Eloquence /
     * Easy Voice switching exactly as the member set it) and
     * no direct engine is even started. Direct default TTS is
     * the fallback only when no screen reader is running.
     * Ringtone is FULL for the first user gap (owner
     * order 2026-12-25), then ducks only while speech is
     * actually playing: utterance callback for direct
     * TTS, AudioPlaybackCallback accessibility audio for
     * the screen-reader route, duration estimate only as
     * fallback when no such audio is detected. Settled
     * repeats (2-4) and gap (4-5 seconds of full ring
     * before the first announcement and between repeats)
     * are unchanged.
     */
    private void startAnnouncer(final Call call) {
        stopAnnouncer();
        if (!BcwPhone.prefBool(this, "announcer", true)) {
            // No announcer: no first-gap hold, focus speech
            // may duck straight away as before.
            ringFullUntil = 0;
            return;
        }
        final String number = numberOf(call);
        final String name = BcwPhone.contactNameFor(this, number);
        final int slot = slotOf(this, call);
        final boolean announceSim =
            BcwPhone.prefBool(this, "announcer_sim", true);
        announceCall = call;
        announceText = (announceSim && slot > 0
                ? "Incoming call SIM " + slot + ". " : "Incoming call. ")
            + BcwPhone.identity(this, name, number);
        announceRepeats = Math.max(2, Math.min(4,
            BcwPhone.prefInt(this, "announcer_repeat", 3)));
        announceGapSeconds = Math.max(4, Math.min(5,
            BcwPhone.prefInt(this, "announcer_gap", 5)));
        announceCount = 0;
        announceWaits = 0;
        announceDeferCount = 0;
        announceSpeechSeen = false;
        seenAccessibilityAudio = false;
        if (!screenReaderEnabled()) ensureTts();
        // Full ringtone first: the first announcement
        // waits the user's own gap, exactly like the gap
        // between repeats. Nothing ducks before then.
        ringFullUntil = System.currentTimeMillis()
            + announceGapSeconds * 1000L;
        applyRingVolume();
        // Speech already playing across the gap boundary
        // produces no new callback then; re-apply volume
        // at the boundary so it ducks from that moment.
        handler.postDelayed(new Runnable() {
            public void run() { applyRingVolume(); }
        }, announceGapSeconds * 1000L + 50);
        scheduleAnnouncement(announceGeneration,
            announceGapSeconds * 1000L);
    }
    private void scheduleAnnouncement(final int generation,
            long delayMs) {
        if (announceRunnable != null) {
            handler.removeCallbacks(announceRunnable);
        }
        announceRunnable = new Runnable() {
            public void run() { runAnnouncement(generation); }
        };
        handler.postDelayed(announceRunnable, delayMs);
    }
    private void runAnnouncement(int generation) {
        if (generation != announceGeneration) return;
        if (announceCall == null
                || announceCall.getState() != Call.STATE_RINGING
                || announceCount >= announceRepeats) {
            releaseAnnouncerDuck();
            return;
        }
        if (accessibilityAudioActive
                && announceDeferCount < 20) {
            // Other speech is actually playing now (the
            // member swiping the call screen, a notification,
            // or the phone's own caller readout). Sending
            // the announcement into it queues two speeches
            // in the screen reader and makes the global
            // audio end impossible to attribute. Wait for
            // quiet instead; the settled gap is a minimum,
            // no repeat is used up, and the ring stays
            // ducked for the speech that is playing. The
            // cap (20 x 400 ms) guarantees the announcement
            // is still sent on a busy screen.
            announceDeferCount++;
            scheduleAnnouncement(generation, 400);
            return;
        }
        announceDeferCount = 0;
        if (screenReaderEnabled()) {
            // Screen-reader route only. Stop any direct engine
            // left from before the screen reader was turned on,
            // so two voices can never overlap.
            currentUtteranceId = null;
            if (tts != null) tts.stop();
            announceCount++;
            // No duck yet: duck only when accessibility
            // speech is actually playing (starting now --
            // the playback callback applies it). If none is
            // detected shortly, the estimate fallback ducks
            // instead, so a voice on another usage is still
            // heard. Speech seen starting after this send
            // is what marks the announcement as speaking;
            // if the deferral cap sent it into other speech
            // anyway, that speech counts as speaking so its
            // end still finishes the announcement.
            announcerAwaitingEnd = true;
            awaitingGeneration = generation;
            announceSpeechSeen = accessibilityAudioActive;
            final long estimate = estimateSpeechMs(announceText)
                + (announceCount == 1 ? 700 : 0);
            announceEstimateMs = estimate;
            sendAccessibilityAnnouncement(announceText);
            applyRingVolume();
            if (announceFallbackRunnable != null) {
                handler.removeCallbacks(announceFallbackRunnable);
            }
            announceFallbackRunnable = new Runnable() {
                public void run() {
                    announceFallbackRunnable = null;
                    if (generation != announceGeneration
                            || !announcerAwaitingEnd) return;
                    // Only when no announcement speech was
                    // ever seen: speech that already played
                    // and ended inside these 900 ms must not
                    // be re-ducked here until the estimate.
                    if (!accessibilityAudioActive
                            && !announceSpeechSeen) {
                        holdAnnouncerDuck();
                        scheduleAnnouncementFinish(generation,
                            Math.max(800, estimate - 900));
                    }
                }
            };
            handler.postDelayed(announceFallbackRunnable, 900);
            // Safety cap only: actual speech end normally
            // finishes far sooner via the callback above,
            // and speech starting replaces this with a
            // longer cap so it cannot cut real speech.
            scheduleAnnouncementFinish(generation,
                estimate + 6000);
            return;
        }
        // No screen reader: direct default TTS fallback.
        ensureTts();
        if (!ttsReady || tts == null) {
            // Engine still starting: wait briefly without
            // ducking or using up a repeat, so the first
            // announcement is not silently lost.
            if (announceWaits < 8) {
                announceWaits++;
                scheduleAnnouncement(generation, 600);
            } else if (announceCount + 1 < announceRepeats) {
                announceCount++;
                announceWaits = 0;
                scheduleAnnouncement(generation,
                    announceGapSeconds * 1000L);
            }
            return;
        }
        announceWaits = 0;
        announceCount++;
        // Duck in onStart, when speech actually begins,
        // not while the engine is still preparing it.
        currentUtteranceGeneration = generation;
        currentUtteranceId = "bcw_call_announcer_" + generation
            + "_" + announceCount;
        int result = tts.speak(announceText,
            TextToSpeech.QUEUE_FLUSH, null, currentUtteranceId);
        if (result == TextToSpeech.ERROR) {
            finishAnnouncement(generation);
        } else {
            // Safety only: the utterance callback normally
            // restores the ringtone the moment speech ends.
            scheduleAnnouncementFinish(generation,
                estimateSpeechMs(announceText) + 4000);
        }
    }
    private void scheduleAnnouncementFinish(final int generation,
            long delayMs) {
        if (announceFinishRunnable != null) {
            handler.removeCallbacks(announceFinishRunnable);
        }
        announceFinishRunnable = new Runnable() {
            public void run() { finishAnnouncement(generation); }
        };
        handler.postDelayed(announceFinishRunnable, delayMs);
    }
    /** Speech ended: ringtone back up at once, next repeat
     *  after the settled gap, ducking again then. */
    private void finishAnnouncement(int generation) {
        if (generation != announceGeneration) return;
        if (announceFinishRunnable != null) {
            handler.removeCallbacks(announceFinishRunnable);
            announceFinishRunnable = null;
        }
        if (announceFallbackRunnable != null) {
            handler.removeCallbacks(announceFallbackRunnable);
            announceFallbackRunnable = null;
        }
        if (announceGraceRunnable != null) {
            handler.removeCallbacks(announceGraceRunnable);
            announceGraceRunnable = null;
        }
        announcerAwaitingEnd = false;
        announceSpeechSeen = false;
        announceDeferCount = 0;
        currentUtteranceId = null;
        releaseAnnouncerDuck();
        if (announceCall != null
                && announceCall.getState() == Call.STATE_RINGING
                && announceCount < announceRepeats) {
            scheduleAnnouncement(generation,
                announceGapSeconds * 1000L);
        }
    }
    private void holdAnnouncerDuck() {
        announcerDuckHeld = true;
        applyRingVolume();
    }
    private void releaseAnnouncerDuck() {
        announcerDuckHeld = false;
        applyRingVolume();
    }
    /** Best estimate of spoken length: ordinary words plus
     *  extra for digits, which are spoken one by one. */
    private static long estimateSpeechMs(String text) {
        if (text == null) return 2000;
        int digits = 0;
        for (int i = 0; i < text.length(); i++) {
            if (Character.isDigit(text.charAt(i))) digits++;
        }
        long estimate = 600 + text.length() * 45L + digits * 120L;
        return Math.max(2000, Math.min(6500, estimate));
    }
    /** True when a spoken-feedback accessibility service
     *  (TalkBack, CSR, Jieshuo and the like) is running, or
     *  touch exploration is on. A magnifier alone does not
     *  count, so sighted members keep the direct announcer. */
    private boolean screenReaderEnabled() {
        try {
            AccessibilityManager am = (AccessibilityManager)
                getSystemService(ACCESSIBILITY_SERVICE);
            if (am == null || !am.isEnabled()) return false;
            if (am.isTouchExplorationEnabled()) return true;
            List<AccessibilityServiceInfo> spoken =
                am.getEnabledAccessibilityServiceList(
                    AccessibilityServiceInfo.FEEDBACK_SPOKEN);
            return spoken != null && !spoken.isEmpty();
        } catch (Exception e) {
            return false;
        }
    }
    /** Announce through the running screen reader, which
     *  speaks it in the member's own voice/switching setup.
     *  Never falls back to direct TTS here: that second voice
     *  over the screen reader is the fault being fixed. */
    private void sendAccessibilityAnnouncement(String text) {
        try {
            AccessibilityManager am = (AccessibilityManager)
                getSystemService(ACCESSIBILITY_SERVICE);
            if (am == null) return;
            AccessibilityEvent event = AccessibilityEvent.obtain(
                AccessibilityEvent.TYPE_ANNOUNCEMENT);
            event.setPackageName(getPackageName());
            event.setClassName(getClass().getName());
            event.getText().add(text);
            am.sendAccessibilityEvent(event);
        } catch (Exception ignored) {}
    }
    /**
     * Direct announcer voice, fallback only with no screen
     * reader: the user's own default text-to-speech engine,
     * never forced to Google. Google is only the fallback
     * when no default engine is set or it fails to start.
     */
    private void ensureTts() {
        if (tts != null) return;
        String engine = null;
        try {
            engine = Settings.Secure.getString(
                getContentResolver(), Settings.Secure.TTS_DEFAULT_SYNTH);
        } catch (Exception ignored) {}
        TextToSpeech.OnInitListener listener =
            new TextToSpeech.OnInitListener() {
            public void onInit(int status) {
                ttsReady = status == TextToSpeech.SUCCESS;
                if (!ttsReady && tts != null) {
                    // Chosen engine failed: fall back to Google.
                    try { tts.shutdown(); } catch (Exception ignored) {}
                    tts = makeTts("com.google.android.tts",
                        new TextToSpeech.OnInitListener() {
                        public void onInit(int s2) {
                            ttsReady = s2 == TextToSpeech.SUCCESS;
                        }
                    });
                }
            }
        };
        if (engine != null && !engine.isEmpty()) {
            tts = makeTts(engine, listener);
        } else {
            tts = makeTts("com.google.android.tts", listener);
        }
    }
    private TextToSpeech makeTts(String engine,
            TextToSpeech.OnInitListener listener) {
        TextToSpeech engineTts =
            new TextToSpeech(this, listener, engine);
        // Restore the ringtone the moment the announcement
        // actually ends (or errors), not on a fixed timer.
        engineTts.setOnUtteranceProgressListener(
            new UtteranceProgressListener() {
            @Override public void onStart(String utteranceId) {
                if (utteranceId != null
                        && utteranceId.equals(currentUtteranceId)) {
                    handler.post(new Runnable() {
                        public void run() { holdAnnouncerDuck(); }
                    });
                }
            }
            @Override public void onDone(String utteranceId) {
                utteranceEnded(utteranceId);
            }
            @Override public void onError(String utteranceId) {
                utteranceEnded(utteranceId);
            }
            @Override public void onStop(String utteranceId,
                    boolean interrupted) {
                utteranceEnded(utteranceId);
            }
            private void utteranceEnded(String utteranceId) {
                if (utteranceId == null
                        || !utteranceId.equals(currentUtteranceId)) {
                    return;
                }
                final int generation = currentUtteranceGeneration;
                handler.post(new Runnable() {
                    public void run() {
                        finishAnnouncement(generation);
                    }
                });
            }
        });
        return engineTts;
    }
    private void stopAnnouncer() {
        // Invalidate every pending repeat/finish/utterance
        // callback first, so nothing speaks or re-ducks for a
        // call that has already been answered or ended.
        announceGeneration++;
        if (announceRunnable != null) {
            handler.removeCallbacks(announceRunnable);
            announceRunnable = null;
        }
        if (announceFinishRunnable != null) {
            handler.removeCallbacks(announceFinishRunnable);
            announceFinishRunnable = null;
        }
        if (announceFallbackRunnable != null) {
            handler.removeCallbacks(announceFallbackRunnable);
            announceFallbackRunnable = null;
        }
        if (announceGraceRunnable != null) {
            handler.removeCallbacks(announceGraceRunnable);
            announceGraceRunnable = null;
        }
        announcerAwaitingEnd = false;
        announceSpeechSeen = false;
        announceDeferCount = 0;
        currentUtteranceId = null;
        announceCall = null;
        if (tts != null) tts.stop();
        releaseAnnouncerDuck();
    }

    // ---------- notification (banner / full screen) ----------
    private void refreshNotification() {
        Call call = primaryCall();
        if (call == null) { cancelNotification(); return; }
        String number = numberOf(call);
        String name = BcwPhone.contactNameFor(this, number);
        int slot = slotOf(this, call);
        boolean ringing = call.getState() == Call.STATE_RINGING;
        // One ringing notification per ringing call, full
        // stop: even a genuine details refinement (SIM slot
        // or contact name arriving after the first post)
        // must not re-post while this call is still ringing,
        // or the screen reader speaks the updated
        // notification as a second announcement. Name and
        // slot are read synchronously before the first post,
        // so the one notification already carries the settled
        // identity. Leaving RINGING clears the guard so the
        // ongoing-call notification can replace it.
        if (ringing && ringingNotifiedFor == call) {
            return;
        }
        if (!ringing) ringingNotifiedFor = null;
        String title = ringing
            ? "Incoming call" + (slot > 0 ? " SIM " + slot : "")
            : "BCW Phone call";
        String text = BcwPhone.identity(this, name, number);
        // Post once per call state/identity. This used to
        // re-post on every state/details/duplicate-ringing
        // callback; onlyAlertOnce stops the sound, but each
        // update is a fresh notification event the phone
        // system / screen reader may announce again over
        // the announcer. The one posted notification keeps
        // its shade text and full-screen intent unchanged.
        String signature = number + "|" + call.getState()
            + "|" + slot + "|" + title + "|" + text;
        if (signature.equals(lastNotificationSignature)) {
            return;
        }
        lastNotificationSignature = signature;
        Intent open = new Intent(this, BcwCallActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent openIntent = PendingIntent.getActivity(this, 1,
            open, PendingIntent.FLAG_UPDATE_CURRENT
                | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
            ? new Notification.Builder(this, "bcw_calls_v2")
            : new Notification.Builder(this);
        builder.setSmallIcon(android.R.drawable.sym_call_incoming)
            .setContentTitle(title)
            .setContentText(text)
            .setCategory(Notification.CATEGORY_CALL)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSound(null)
            .setContentIntent(openIntent);
        if (Build.VERSION.SDK_INT >= 21) {
            builder.setPriority(Notification.PRIORITY_HIGH);
        }
        if (ringing) {
            builder.setFullScreenIntent(openIntent, true);
            builder.addAction(actionIntent("Decline", "decline", 2));
            builder.addAction(actionIntent("Message", "message", 3));
            builder.addAction(actionIntent("Answer", "answer", 4));
        }
        NotificationManager nm = (NotificationManager)
            getSystemService(Context.NOTIFICATION_SERVICE);
        nm.notify(NOTIF_ID, builder.build());
        if (ringing) ringingNotifiedFor = call;
    }
    private Notification.Action actionIntent(String label, String action,
            int requestCode) {
        Intent intent = new Intent(this, BcwCallActivity.class);
        intent.setAction("com.blindcommunicationworld.CALL_" + action);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent pending = PendingIntent.getActivity(this,
            requestCode, intent, PendingIntent.FLAG_UPDATE_CURRENT
                | PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Action.Builder(
            android.R.drawable.sym_call_incoming, label, pending).build();
    }
    private void cancelNotification() {
        lastNotificationSignature = "";
        ringingNotifiedFor = null;
        NotificationManager nm = (NotificationManager)
            getSystemService(Context.NOTIFICATION_SERVICE);
        nm.cancel(NOTIF_ID);
    }
    public static void notifyPlain(Context ctx, String title, String text) {
        ensureChannel(ctx);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
            ? new Notification.Builder(ctx, "bcw_phone")
            : new Notification.Builder(ctx);
        builder.setSmallIcon(android.R.drawable.sym_call_incoming)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(new Notification.BigTextStyle().bigText(text))
            .setAutoCancel(true);
        NotificationManager nm = (NotificationManager)
            ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        nm.notify((int) (System.currentTimeMillis() % 100000),
            builder.build());
    }

    // ---------- audio route ----------
    public boolean isSpeakerOn() {
        CallAudioState state = getCallAudioState();
        return state != null
            && state.getRoute() == CallAudioState.ROUTE_SPEAKER;
    }
    public void setSpeaker(boolean on) {
        try {
            setAudioRoute(on ? CallAudioState.ROUTE_SPEAKER
                : CallAudioState.ROUTE_EARPIECE);
        } catch (Exception ignored) {}
        try {
            if (audioManager != null) audioManager.setSpeakerphoneOn(on);
        } catch (Exception ignored) {}
    }
    public boolean isMuted() {
        CallAudioState state = getCallAudioState();
        return state != null && state.isMuted();
    }
    public void setMutedCall(boolean muted) {
        try { setMuted(muted); } catch (Exception ignored) {}
    }

    // ---------- recording ----------
    private void maybeAutoRecord(Call call) {
        if (call.getState() != Call.STATE_ACTIVE) return;
        String auto = BcwPhone.pref(this, "auto_record", "off");
        if ("all".equals(auto)) {
            startRecording(call);
        } else if ("unknown".equals(auto)) {
            String number = numberOf(call);
            if (BcwPhone.contactNameFor(this, number).isEmpty()) {
                startRecording(call);
            }
        }
    }
    public boolean isRecording() {
        return recorder != null && recorder.isRunning();
    }
    public String recordingMode() {
        return recorder == null ? "" : recorder.mode;
    }
    public void toggleRecording() {
        if (isRecording()) {
            stopRecording();
        } else {
            Call call = primaryCall();
            if (call != null) startRecording(call);
        }
        BcwCallActivity.refresh();
    }
    public void startRecording(Call call) {
        if (isRecording()) return;
        String number = numberOf(call);
        String name = BcwPhone.contactNameFor(this, number);
        recorder = new CallRecorder(this, name, number,
            BcwPhone.pref(this, "record_cleanup", "strong"),
            BcwPhone.prefBool(this, "record_fallback", true));
        boolean started = recorder.start();
        recordingWanted = started;
        if (started && "speaker".equals(recorder.mode)) {
            setSpeaker(true);
        }
        if (started && "direct".equals(recorder.mode)) {
            watchDirectRecording(call);
        }
        notifyPlain(this, started ? "Recording call" : "Recording failed",
            started
                ? ("speaker".equals(recorder.mode)
                    ? "Speaker is on and BCW Phone is recording with "
                        + "the microphone and cleanup."
                    : "BCW Phone is recording this call.")
                : "This phone did not allow recording.");
    }
    /**
     * Some phones (Samsung included) let direct recording
     * "start" but write silence. If the direct recording is
     * still silent after a few seconds, switch to speaker +
     * microphone so the file actually contains the voices.
     */
    private void watchDirectRecording(final Call call) {
        final long startedAt = System.currentTimeMillis();
        final int[] loudest = {0};
        Runnable check = new Runnable() {
            public void run() {
                if (recorder == null
                        || !"direct".equals(recorder.mode)) return;
                loudest[0] = Math.max(loudest[0],
                    recorder.maxAmplitude());
                if (System.currentTimeMillis() - startedAt < 3500) {
                    handler.postDelayed(this, 500);
                    return;
                }
                if (loudest[0] >= 120) return; // real voice, keep
                if (!BcwPhone.prefBool(BcwCallService.this,
                        "record_fallback", true)) return;
                String number = numberOf(call);
                String name = BcwPhone.contactNameFor(
                    BcwCallService.this, number);
                recorder.discard();
                recorder = new CallRecorder(BcwCallService.this,
                    name, number,
                    BcwPhone.pref(BcwCallService.this,
                        "record_cleanup", "strong"), true);
                setSpeaker(true);
                if (recorder.startSpeakerOnly()) {
                    notifyPlain(BcwCallService.this,
                        "Recording with speaker",
                        "This phone gave a silent direct "
                            + "recording, so BCW Phone turned "
                            + "the speaker on and is recording "
                            + "with the microphone and cleanup.");
                } else {
                    recorder = null;
                    notifyPlain(BcwCallService.this,
                        "Recording failed",
                        "This phone did not allow recording.");
                }
                BcwCallActivity.refresh();
            }
        };
        handler.postDelayed(check, 500);
    }
    private String recorderLevelWords = "";
    public void stopRecording() {
        if (recorder != null) {
            recorderLevelWords = "speaker".equals(recorder.mode)
                ? (recorder.peakLevel < 0.0015
                    ? " Warning: the microphone level stayed "
                        + "silent on this phone."
                    : " Microphone level was heard through the "
                        + recorder.sourceName + ".")
                : "";
            boolean silent = recorder.allSourcesSilent
                || ("speaker".equals(recorder.mode)
                    && recorder.peakLevel < 0.0015);
            File saved = recorder.stop();
            recorder = null;
            if (silent) {
                if (saved != null) saved.delete();
                notifyPlain(this, "Recording not possible",
                    "This phone blocks recording during a call: "
                        + "the microphone stayed silent on every "
                        + "source, so no silent file was saved. "
                        + "Only the phone company's own recorder, "
                        + "where the phone provides one, can "
                        + "record this call.");
                BcwCallActivity.refresh();
                return;
            }
            recordingWanted = false;
            if (saved != null) {
                String level = recorderLevelWords;
                notifyPlain(this, "Recording saved",
                    saved.getName() + " in Music, BCW Phone "
                        + "recordings." + level);
            }
        }
    }

    /**
     * Direct recording only where the phone permits it
     * (VOICE_CALL). Otherwise speaker + microphone: the far voice
     * comes from the loudspeaker and the near voice from the mic,
     * both in one time-aligned stream, then offline cleanup:
     * phone noise suppression / echo canceller / gain where the
     * phone offers them, high-pass, spectral noise reduction
     * with a tracked room-noise floor, voice-band lift, gentle
     * compression and limiting. This is the best achievable on a
     * phone that blocks direct recording; it is not identical
     * to a direct recording and is never claimed to be.
     */
    static final class CallRecorder {
        private final Context ctx;
        private final String name;
        private final String number;
        private final String cleanup;
        private final boolean fallbackAllowed;
        String mode = "";
        private MediaRecorder direct;
        private File file;
        private long startedAt;
        private volatile boolean running;
        private Thread thread;
        private AudioRecord audioRecord;
        volatile double peakLevel;
        volatile String sourceName = "";
        volatile boolean allSourcesSilent;

        CallRecorder(Context ctx, String name, String number,
                String cleanup, boolean fallbackAllowed) {
            this.ctx = ctx;
            this.name = name;
            this.number = number;
            this.cleanup = cleanup;
            this.fallbackAllowed = fallbackAllowed;
        }
        boolean isRunning() { return running; }
        int maxAmplitude() {
            try {
                return direct == null ? 0 : direct.getMaxAmplitude();
            } catch (Exception e) { return 0; }
        }
        void discard() {
            running = false;
            if (direct != null) {
                try { direct.stop(); } catch (Exception ignored) {}
                releaseDirect();
            }
            if (file != null) file.delete();
            mode = "";
        }
        boolean startSpeakerOnly() {
            startedAt = System.currentTimeMillis();
            return startSpeaker();
        }

        boolean start() {
            startedAt = System.currentTimeMillis();
            File dir = BcwPhone.recordingsDir(ctx);
            String base = BcwPhone.recordingFileName(name, number);
            // Direct attempt first, where the phone permits it.
            try {
                file = new File(dir, base);
                direct = new MediaRecorder();
                direct.setAudioSource(MediaRecorder.AudioSource.VOICE_CALL);
                direct.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
                direct.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
                direct.setAudioSamplingRate(16000);
                direct.setAudioEncodingBitRate(64000);
                direct.setOutputFile(file.getAbsolutePath());
                direct.prepare();
                direct.start();
                mode = "direct";
                running = true;
                return true;
            } catch (Exception e) {
                releaseDirect();
                if (file != null) file.delete();
            }
            if (!fallbackAllowed) return false;
            return startSpeaker();
        }
        // Mic sources tried in order for speaker recording.
        // During a carrier call some phones (Samsung tested
        // 2026-12-23) feed plain MIC silence because telecom
        // owns the microphone; VOICE_COMMUNICATION / CAMCORDER
        // may still receive room audio. The record loop
        // measures the real level and switches source when a
        // source stays silent, instead of writing silence.
        // Android 10+ silences the microphone during a carrier
        // call for ordinary apps on many phones (Samsung
        // measured peak 0, owner test 2026-12-24 still silent
        // in v2.11.2). No source order can defeat that wall;
        // these are every lawful source, tried in turn, and if
        // all stay silent the app now says so plainly instead
        // of saving a silent file as if it worked.
        private static final int[] MIC_SOURCES = {
            MediaRecorder.AudioSource.UNPROCESSED,
            MediaRecorder.AudioSource.MIC,
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            MediaRecorder.AudioSource.CAMCORDER,
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.VOICE_CALL,
        };
        private static String sourceLabel(int source) {
            switch (source) {
                case MediaRecorder.AudioSource.UNPROCESSED:
                    return "raw microphone";
                case MediaRecorder.AudioSource.VOICE_CALL:
                    return "call audio";
                case MediaRecorder.AudioSource.MIC:
                    return "microphone";
                case MediaRecorder.AudioSource.VOICE_COMMUNICATION:
                    return "voice communication microphone";
                case MediaRecorder.AudioSource.CAMCORDER:
                    return "camcorder microphone";
                default:
                    return "voice recognition microphone";
            }
        }
        private AudioRecord openSource(int source, int sampleRate) {
            int minBuffer = AudioRecord.getMinBufferSize(sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT);
            if (minBuffer <= 0) return null;
            try {
                AudioRecord rec = new AudioRecord(source, sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    Math.max(minBuffer, sampleRate));
                if (rec.getState()
                        != AudioRecord.STATE_INITIALIZED) {
                    rec.release();
                    return null;
                }
                rec.startRecording();
                if (rec.getRecordingState()
                        != AudioRecord.RECORDSTATE_RECORDING) {
                    rec.release();
                    return null;
                }
                sourceName = sourceLabel(source);
                return rec;
            } catch (Exception e) {
                return null;
            }
        }
        private boolean startSpeaker() {
            // Speaker + microphone fallback with cleanup.
            // No echo canceller / noise suppressor: those treat
            // the speaker voice as echo to remove.
            try {
                File dir = BcwPhone.recordingsDir(ctx);
                String base = BcwPhone.recordingFileName(name, number);
                String wavBase = base.replace(".m4a", ".wav");
                file = new File(dir, wavBase);
                final int sampleRate = 16000;
                audioRecord = openSource(MIC_SOURCES[0], sampleRate);
                if (audioRecord == null) {
                    for (int i = 1; i < MIC_SOURCES.length; i++) {
                        audioRecord = openSource(MIC_SOURCES[i],
                            sampleRate);
                        if (audioRecord != null) break;
                    }
                }
                if (audioRecord == null) return false;
                mode = "speaker";
                running = true;
                thread = new Thread(new Runnable() {
                    public void run() { recordLoop(sampleRate); }
                }, "bcw-call-recorder");
                thread.start();
                return true;
            } catch (Exception e) {
                running = false;
                return false;
            }
        }

        private void recordLoop(int sampleRate) {
            CleanupProcessor processor = new CleanupProcessor(cleanup);
            FileOutputStream out = null;
            long dataBytes = 0;
            try {
                out = new FileOutputStream(file);
                writeWavHeader(out, sampleRate, 0);
                short[] buffer = new short[1024];
                int sourceIndex = 0;
                long windowStart = System.currentTimeMillis();
                double windowPeak = 0;
                while (running) {
                    if (audioRecord == null) break;
                    int read = audioRecord.read(buffer, 0, buffer.length);
                    if (read <= 0) {
                        // Silent/erroring source: switch sooner.
                        if (System.currentTimeMillis() - windowStart
                                > 1500
                                && sourceIndex + 1
                                    < MIC_SOURCES.length) {
                            sourceIndex++;
                            try { audioRecord.stop(); }
                            catch (Exception ignored) {}
                            try { audioRecord.release(); }
                            catch (Exception ignored) {}
                            audioRecord = openSource(
                                MIC_SOURCES[sourceIndex], sampleRate);
                            windowStart = System.currentTimeMillis();
                            windowPeak = 0;
                        }
                        continue;
                    }
                    float[] samples = new float[read];
                    double rawPeak = 0;
                    for (int i = 0; i < read; i++) {
                        samples[i] = buffer[i] / 32768f;
                        rawPeak = Math.max(rawPeak,
                            Math.abs(samples[i]));
                    }
                    windowPeak = Math.max(windowPeak, rawPeak);
                    peakLevel = Math.max(peakLevel, rawPeak);
                    // Source stayed silent for 2.5 seconds while
                    // a call is active: this phone is feeding
                    // this source silence. Try the next source
                    // in the same file (owner phone test
                    // 2026-12-23: speaker on, file made, neither
                    // voice in it).
                    if (System.currentTimeMillis() - windowStart
                            > 1500) {
                        if (windowPeak < 0.0015
                                && sourceIndex + 1
                                    >= MIC_SOURCES.length
                                && peakLevel < 0.0015) {
                            // Every lawful source silent: this
                            // phone blocks recording during a
                            // call. Stop; do not save silence.
                            allSourcesSilent = true;
                            running = false;
                            break;
                        }
                        if (windowPeak < 0.0015
                                && sourceIndex + 1
                                    < MIC_SOURCES.length) {
                            sourceIndex++;
                            try { audioRecord.stop(); }
                            catch (Exception ignored) {}
                            try { audioRecord.release(); }
                            catch (Exception ignored) {}
                            AudioRecord next = openSource(
                                MIC_SOURCES[sourceIndex], sampleRate);
                            if (next != null) audioRecord = next;
                        }
                        windowStart = System.currentTimeMillis();
                        windowPeak = 0;
                    }
                    float[] cleaned = processor.process(samples);
                    // Cleanup must never erase the voices: if it
                    // made this chunk far quieter than the raw
                    // microphone, write the raw chunk instead.
                    double cleanPeak = 0;
                    for (float v : cleaned) {
                        cleanPeak = Math.max(cleanPeak, Math.abs(v));
                    }
                    if (rawPeak > 0.01 && cleanPeak < rawPeak * 0.15) {
                        cleaned = samples;
                    }
                    byte[] bytes = new byte[cleaned.length * 2];
                    for (int i = 0; i < cleaned.length; i++) {
                        int value = Math.max(-32768, Math.min(32767,
                            Math.round(cleaned[i] * 32767f)));
                        bytes[i * 2] = (byte) (value & 0xff);
                        bytes[i * 2 + 1] = (byte) ((value >> 8) & 0xff);
                    }
                    out.write(bytes);
                    dataBytes += bytes.length;
                }
                float[] tail = processor.flush();
                byte[] bytes = new byte[tail.length * 2];
                for (int i = 0; i < tail.length; i++) {
                    int value = Math.max(-32768, Math.min(32767,
                        Math.round(tail[i] * 32767f)));
                    bytes[i * 2] = (byte) (value & 0xff);
                    bytes[i * 2 + 1] = (byte) ((value >> 8) & 0xff);
                }
                out.write(bytes);
                dataBytes += bytes.length;
            } catch (Exception ignored) {
            } finally {
                try { if (out != null) out.close(); }
                catch (Exception ignored) {}
                patchWavHeader(file, sampleRate, dataBytes);
            }
            if (allSourcesSilent
                    && ctx instanceof BcwCallService) {
                final BcwCallService svc = (BcwCallService) ctx;
                svc.handler.post(new Runnable() {
                    public void run() {
                        if (svc.recorder != null
                                && svc.recorder.allSourcesSilent) {
                            svc.stopRecording();
                        }
                    }
                });
            }
        }
        private void writeWavHeader(FileOutputStream out, int sampleRate,
                long dataBytes) throws Exception {
            byte[] header = new byte[44];
            putAscii(header, 0, "RIFF");
            putInt(header, 4, (int) (36 + dataBytes));
            putAscii(header, 8, "WAVEfmt ");
            putInt(header, 16, 16);
            putShort(header, 20, 1);
            putShort(header, 22, 1);
            putInt(header, 24, sampleRate);
            putInt(header, 28, sampleRate * 2);
            putShort(header, 32, 2);
            putShort(header, 34, 16);
            putAscii(header, 36, "data");
            putInt(header, 40, (int) dataBytes);
            out.write(header);
        }
        private void patchWavHeader(File file, int sampleRate,
                long dataBytes) {
            try {
                RandomAccessFile raf = new RandomAccessFile(file, "rw");
                byte[] size = new byte[4];
                putInt(size, 0, (int) (36 + dataBytes));
                raf.seek(4); raf.write(size);
                putInt(size, 0, (int) dataBytes);
                raf.seek(40); raf.write(size);
                raf.close();
            } catch (Exception ignored) {}
        }
        private static void putAscii(byte[] b, int off, String s) {
            for (int i = 0; i < s.length(); i++) b[off + i] = (byte) s.charAt(i);
        }
        private static void putInt(byte[] b, int off, int v) {
            b[off] = (byte) (v & 0xff);
            b[off + 1] = (byte) ((v >> 8) & 0xff);
            b[off + 2] = (byte) ((v >> 16) & 0xff);
            b[off + 3] = (byte) ((v >> 24) & 0xff);
        }
        private static void putShort(byte[] b, int off, int v) {
            b[off] = (byte) (v & 0xff);
            b[off + 1] = (byte) ((v >> 8) & 0xff);
        }

        File stop() {
            running = false;
            if (direct != null) {
                try { direct.stop(); } catch (Exception ignored) {}
                releaseDirect();
            }
            if (audioRecord != null) {
                try { audioRecord.stop(); } catch (Exception ignored) {}
                audioRecord.release();
                audioRecord = null;
            }
            if (thread != null) {
                try { thread.join(2000); } catch (Exception ignored) {}
                thread = null;
            }
            if (file == null || !file.exists() || file.length() < 200) {
                if (file != null) file.delete();
                return null;
            }
            // Final name: saved contact = name + date + time;
            // unsaved = number + date + time + duration.
            long seconds = Math.max(1,
                (System.currentTimeMillis() - startedAt) / 1000);
            String ext = file.getName().endsWith(".wav") ? ".wav" : ".m4a";
            String stamp = new java.text.SimpleDateFormat(
                "yyyy-MM-dd HH-mm", Locale.ENGLISH)
                .format(new java.util.Date(startedAt));
            String who = name != null && !name.trim().isEmpty()
                ? name.trim() : number;
            who = who.replaceAll("[^A-Za-z0-9 +\\-\\u0600-\\u06FF]", "")
                .trim();
            if (who.isEmpty()) who = "Unknown";
            String finalName = who + " " + stamp
                + (name == null || name.trim().isEmpty()
                    ? " " + BcwPhone.durationText(seconds) : "")
                + ext;
            File renamed = new File(file.getParentFile(), finalName);
            if (!renamed.equals(file) && file.renameTo(renamed)) {
                file = renamed;
            }
            return file;
        }
        private void releaseDirect() {
            if (direct != null) {
                try { direct.release(); } catch (Exception ignored) {}
                direct = null;
            }
        }
    }

    /**
     * Offline cleanup for speaker recordings: high-pass to cut
     * handling/rumble, spectral subtraction against a tracked
     * room-noise floor (voice kept, environment pushed down,
     * like voice over music), voice-band presence lift, slow
     * automatic gain so both voices sit at a clear level, and a
     * soft limiter. Strong/medium/off from settings.
     */
    static final class CleanupProcessor {
        private static final int FRAME = 512;
        private static final int HOP = 256;
        private final double alpha;
        private final double gainFloor;
        private final boolean enabled;
        private float hpPrevIn, hpPrevOut;
        private final float[] inBuffer = new float[FRAME];
        private int inFilled;
        private final float[] overlap = new float[FRAME];
        private final double[] noisePsd = new double[FRAME / 2 + 1];
        private final double[] smoothedGain = new double[FRAME / 2 + 1];
        private double gain = 1.0;
        private boolean noiseInit;

        CleanupProcessor(String strength) {
            enabled = !"off".equals(strength);
            if ("medium".equals(strength)) {
                alpha = 1.2; gainFloor = 0.30;
            } else {
                alpha = 1.8; gainFloor = 0.22;
            }
            for (int i = 0; i < smoothedGain.length; i++) {
                smoothedGain[i] = 1.0;
            }
        }
        float[] process(float[] samples) {
            if (!enabled) return samples;
            List<Float> out = new ArrayList<Float>();
            for (float sample : samples) {
                // One-pole high-pass around 110 Hz at 16 kHz.
                float hp = 0.957f * (hpPrevOut + sample - hpPrevIn);
                hpPrevIn = sample;
                hpPrevOut = hp;
                inBuffer[inFilled++] = hp;
                if (inFilled == FRAME) {
                    float[] frameOut = processFrame(inBuffer);
                    for (int i = 0; i < HOP; i++) out.add(frameOut[i]);
                    System.arraycopy(inBuffer, HOP, inBuffer, 0,
                        FRAME - HOP);
                    inFilled = FRAME - HOP;
                }
            }
            float[] result = new float[out.size()];
            for (int i = 0; i < out.size(); i++) result[i] = out.get(i);
            return applyGain(result);
        }
        float[] flush() {
            if (!enabled) return new float[0];
            float[] frameOut = processFrame(inBuffer);
            float[] result = new float[HOP];
            System.arraycopy(frameOut, 0, result, 0, HOP);
            return applyGain(result);
        }
        private float[] applyGain(float[] samples) {
            if (samples.length == 0) return samples;
            double sum = 0;
            for (float s : samples) sum += s * s;
            double rms = Math.sqrt(sum / samples.length);
            if (rms > 0.004) {
                double target = 0.22 / rms;
                target = Math.max(0.5, Math.min(4.0, target));
                gain += (target - gain) * 0.08;
            }
            float[] out = new float[samples.length];
            for (int i = 0; i < samples.length; i++) {
                double v = samples[i] * gain;
                // Soft limiter.
                v = Math.tanh(v * 1.4) / Math.tanh(1.4);
                out[i] = (float) Math.max(-0.98, Math.min(0.98, v));
            }
            return out;
        }
        private float[] processFrame(float[] frame) {
            double[] re = new double[FRAME];
            double[] im = new double[FRAME];
            double energy = 0;
            for (int i = 0; i < FRAME; i++) {
                double window = 0.5 - 0.5 * Math.cos(
                    2 * Math.PI * i / (FRAME - 1));
                re[i] = frame[i] * window;
                energy += frame[i] * frame[i];
            }
            fft(re, im, false);
            double frameRms = Math.sqrt(energy / FRAME);
            for (int bin = 0; bin <= FRAME / 2; bin++) {
                double power = re[bin] * re[bin] + im[bin] * im[bin];
                if (!noiseInit) {
                    // Never learn the "room" from a frame that
                    // already contains voice, or the voice
                    // itself gets subtracted away.
                    noisePsd[bin] = frameRms < 0.02 ? power : 0;
                } else if (frameRms < 0.02) {
                    // Quiet moment: learn the room.
                    noisePsd[bin] = noisePsd[bin] * 0.92 + power * 0.08;
                } else {
                    // Slow minimum tracking during speech.
                    noisePsd[bin] = Math.min(noisePsd[bin] * 1.002,
                        noisePsd[bin] * 0.995 + power * 0.005);
                }
                double gainBin;
                if (power <= 0) {
                    gainBin = gainFloor;
                } else {
                    gainBin = Math.max(gainFloor,
                        1.0 - alpha * noisePsd[bin] / power);
                }
                // Voice band presence lift (300 Hz - 3.4 kHz at
                // 16 kHz, bins 10..109), cut rumble and hiss ends.
                if (bin < 4) gainBin *= 0.25;
                else if (bin >= 10 && bin <= 109) {
                    gainBin = Math.min(1.35, gainBin * 1.18);
                } else if (bin > 180) gainBin *= 0.55;
                smoothedGain[bin] += (gainBin - smoothedGain[bin]) * 0.45;
                double g = smoothedGain[bin];
                re[bin] *= g; im[bin] *= g;
                if (bin > 0 && bin < FRAME / 2) {
                    re[FRAME - bin] *= g;
                    im[FRAME - bin] *= g;
                }
            }
            noiseInit = true;
            fft(re, im, true);
            float[] out = new float[FRAME];
            for (int i = 0; i < FRAME; i++) {
                double window = 0.5 - 0.5 * Math.cos(
                    2 * Math.PI * i / (FRAME - 1));
                out[i] = (float) (re[i] * window + overlap[i]);
            }
            System.arraycopy(out, HOP, overlap, 0, FRAME - HOP);
            for (int i = FRAME - HOP; i < FRAME; i++) overlap[i] = 0;
            // Hann overlap-add at 50% sums to 1; scale is right.
            float[] hop = new float[FRAME];
            System.arraycopy(out, 0, hop, 0, FRAME);
            return hop;
        }
        private static void fft(double[] re, double[] im, boolean inverse) {
            int n = re.length;
            for (int i = 1, j = 0; i < n; i++) {
                int bit = n >> 1;
                for (; (j & bit) != 0; bit >>= 1) j ^= bit;
                j ^= bit;
                if (i < j) {
                    double t = re[i]; re[i] = re[j]; re[j] = t;
                    t = im[i]; im[i] = im[j]; im[j] = t;
                }
            }
            for (int len = 2; len <= n; len <<= 1) {
                double angle = 2 * Math.PI / len * (inverse ? 1 : -1);
                double wRe = Math.cos(angle), wIm = Math.sin(angle);
                for (int i = 0; i < n; i += len) {
                    double curRe = 1, curIm = 0;
                    for (int j = 0; j < len / 2; j++) {
                        int a = i + j, b = i + j + len / 2;
                        double tRe = re[b] * curRe - im[b] * curIm;
                        double tIm = re[b] * curIm + im[b] * curRe;
                        re[b] = re[a] - tRe;
                        im[b] = im[a] - tIm;
                        re[a] += tRe;
                        im[a] += tIm;
                        double nextRe = curRe * wRe - curIm * wIm;
                        curIm = curRe * wIm + curIm * wRe;
                        curRe = nextRe;
                    }
                }
            }
            if (inverse) {
                for (int i = 0; i < n; i++) {
                    re[i] /= n;
                    im[i] /= n;
                }
            }
        }
    }
}
