package __PACKAGE__;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

/**
 * Foreground media-playback service for received voice
 * messages (owner order 2026-12-29): consecutive voice
 * messages play one after another by themselves, also in
 * the background and with the screen off, until a text,
 * file or other item breaks the run. This service holds
 * no audio itself: VoiceNote owns the MediaPlayer and the
 * queue. Its job is only that Android keeps the process
 * (and therefore the playing message, the next-message
 * download and the autoplay step) alive screen-off,
 * exactly like VoiceRecordService does for a locked
 * recording and MediaPlayer.PlaybackService does for BCW
 * Player. Started from the foreground when the member
 * taps Play, updated as each next message starts, and
 * stopped the moment the run ends, the member taps Stop
 * here, or the member leaves the chat. A partial wake
 * lock is held only while a message is actually playing
 * (never while paused), refreshed for each message, and
 * always released when playback ends.
 *
 * The notification deliberately names no sender and no
 * message: lock-screen text stays "BCW voice messages"
 * with plain Playing / Paused state and Pause or Play
 * plus Stop actions. The media session gives the same
 * plain Play / Pause / Stop controls to headsets and the
 * system media controls. No audio focus is requested:
 * the existing voice playback never took it, and taking
 * it here would mute a Live Voice Room mic seat or pause
 * BCW Player in the same app.
 */
public class VoicePlayService extends Service {
    private static final String CHANNEL =
        "bcw_voice_playback";
    // Distinct from MediaPlayer / VoiceRecordService (4712)
    // and VoiceRoomService / LiveStudioService (4711), so
    // a voice message never replaces their notification.
    private static final int NOTIFICATION_ID = 47121;
    static final String ACTION_TOGGLE =
        "bcw.voiceplay.TOGGLE";
    static final String ACTION_STOP =
        "bcw.voiceplay.STOP";
    private static final String EXTRA_PLAYING = "playing";

    private PowerManager.WakeLock wakeLock;
    private MediaSession session;
    private boolean playing;

    /** Start or update the service. playing=false keeps
     *  the service (so Play from the notification or a
     *  headset still resumes screen-off) but releases the
     *  wake lock. Safe to call for every message. */
    public static void start(Context ctx, boolean playing) {
        try {
            Intent intent = new Intent(ctx,
                VoicePlayService.class);
            intent.putExtra(EXTRA_PLAYING, playing);
            if (Build.VERSION.SDK_INT >= 26) {
                ctx.startForegroundService(intent);
            } else {
                ctx.startService(intent);
            }
        } catch (Throwable ignored) {
            // Playback still works in the foreground
            // without it; never break Play over the
            // service.
        }
    }

    public static void stop(Context ctx) {
        try {
            ctx.stopService(new Intent(ctx,
                VoicePlayService.class));
        } catch (Throwable ignored) {}
        try {
            NotificationManager nm = (NotificationManager)
                ctx.getSystemService(
                    Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(NOTIFICATION_ID);
        } catch (Throwable ignored) {}
    }

    @Override
    public int onStartCommand(Intent intent, int flags,
            int startId) {
        String action = intent == null
            ? null : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            // Stop control: end the whole run, not just
            // this message. VoiceNote stops the service
            // itself; stopSelf covers a stale notification
            // after playback already ended.
            VoiceNote.stopPlaying();
            stopSelf();
            return START_NOT_STICKY;
        }
        if (ACTION_TOGGLE.equals(action)) {
            VoiceNote.togglePlaying();
            // Refresh from inside the running service:
            // starting it again from the background may
            // be refused, and the notification must show
            // the new plain state either way. Nothing
            // playing means the run ended.
            if (VoiceNote.playbackActive()) {
                playing = VoiceNote.playingNow();
                refreshForeground();
            } else {
                stopSelf();
            }
            return START_NOT_STICKY;
        }
        playing = intent == null
            || intent.getBooleanExtra(EXTRA_PLAYING, true);
        try {
            NotificationManager nm = (NotificationManager)
                getSystemService(
                    Context.NOTIFICATION_SERVICE);
            if (nm != null
                    && Build.VERSION.SDK_INT >= 26) {
                NotificationChannel channel =
                    new NotificationChannel(CHANNEL,
                        "Voice messages",
                        NotificationManager
                            .IMPORTANCE_LOW);
                channel.setDescription(
                    "Shown while a BCW voice message "
                        + "is playing.");
                nm.createNotificationChannel(channel);
            }
            refreshForeground();
        } catch (Throwable t) {
            android.util.Log.e("BCW-VOICE",
                "voice play service failed", t);
            try { stopSelf(); } catch (Throwable ignored) {}
            return START_NOT_STICKY;
        }
        // Not sticky: the player and queue live in this
        // process, so a system restart after process death
        // could only resurrect an empty notification.
        return START_NOT_STICKY;
    }

    /** Show the current plain state and hold/release
     *  the wake lock to match. */
    private void refreshForeground() {
        try {
            ensureSession();
            Notification notification =
                buildNotification();
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIFICATION_ID,
                    notification,
                    ServiceInfo
                        .FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            } else {
                startForeground(NOTIFICATION_ID,
                    notification);
            }
            updateWakeLock();
            updateSession();
        } catch (Throwable ignored) {}
    }

    private void ensureSession() {
        if (session != null) return;
        try {
            session = new MediaSession(this,
                "BCW voice messages");
            session.setCallback(
                new MediaSession.Callback() {
                public void onPlay() {
                    VoiceNote.resumePlaying();
                    playing = VoiceNote.playingNow();
                    refreshForeground();
                }
                public void onPause() {
                    VoiceNote.pauseCurrent();
                    playing = VoiceNote.playingNow();
                    refreshForeground();
                }
                public void onStop() {
                    VoiceNote.stopPlaying();
                    stopSelf();
                }
            });
            session.setMetadata(
                new MediaMetadata.Builder()
                    .putString(
                        MediaMetadata.METADATA_KEY_TITLE,
                        "BCW voice messages")
                    .build());
            session.setActive(true);
        } catch (Throwable ignored) {
            session = null;
        }
    }

    private void updateSession() {
        if (session == null) return;
        try {
            session.setPlaybackState(
                new PlaybackState.Builder()
                    .setState(playing
                            ? PlaybackState.STATE_PLAYING
                            : PlaybackState.STATE_PAUSED,
                        PlaybackState
                            .PLAYBACK_POSITION_UNKNOWN,
                        playing ? 1.0f : 0.0f)
                    .setActions(PlaybackState.ACTION_PLAY
                        | PlaybackState.ACTION_PAUSE
                        | PlaybackState.ACTION_PLAY_PAUSE
                        | PlaybackState.ACTION_STOP)
                    .build());
        } catch (Throwable ignored) {}
    }

    private void updateWakeLock() {
        try {
            if (!playing) {
                releaseWakeLock();
                return;
            }
            if (wakeLock == null) {
                PowerManager pm = (PowerManager)
                    getSystemService(
                        Context.POWER_SERVICE);
                if (pm != null) {
                    wakeLock = pm.newWakeLock(
                        PowerManager.PARTIAL_WAKE_LOCK,
                        "BCW:voice-playback");
                    wakeLock.setReferenceCounted(false);
                }
            }
            if (wakeLock != null) {
                // Safety ceiling only, refreshed by every
                // message start (one note is at most
                // 1 hour); the run ending, Pause, Stop or
                // leaving the chat releases it at once.
                wakeLock.acquire(65L * 60L * 1000L);
            }
        } catch (Throwable ignored) {}
    }

    private void releaseWakeLock() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) {
                wakeLock.release();
            }
        } catch (Throwable ignored) {}
    }

    private PendingIntent actionIntent(String action,
            int requestCode) {
        Intent intent = new Intent(this,
            VoicePlayService.class);
        intent.setAction(action);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        return PendingIntent.getService(this, requestCode,
            intent, flags);
    }

    private Notification buildNotification() {
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP
            | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) {
            piFlags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent pending = PendingIntent.getActivity(
            this, NOTIFICATION_ID, open, piFlags);
        Notification.Builder builder =
            Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        builder.setContentTitle("BCW voice messages")
            .setContentText(playing
                ? "Playing voice message. "
                    + "Tap to return to the chat."
                : "Paused voice message. "
                    + "Tap to return to the chat.")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(pending)
            .setOngoing(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(playing
                    ? android.R.drawable.ic_media_pause
                    : android.R.drawable.ic_media_play,
                playing ? "Pause" : "Play",
                actionIntent(ACTION_TOGGLE, 1))
            .addAction(
                android.R.drawable
                    .ic_menu_close_clear_cancel,
                "Stop", actionIntent(ACTION_STOP, 2));
        if (session != null) {
            try {
                builder.setStyle(
                    new Notification.MediaStyle()
                        .setMediaSession(
                            session.getSessionToken())
                        .setShowActionsInCompactView(0, 1));
            } catch (Throwable ignored) {}
        }
        return builder.build();
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // Member swiped the app away: end the run instead
        // of holding the wake lock and service with no UI.
        try { VoiceNote.stopPlaying(); }
        catch (Throwable ignored) {}
        stopSelf();
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        releaseWakeLock();
        wakeLock = null;
        try {
            if (session != null) {
                session.setActive(false);
                session.release();
            }
        } catch (Throwable ignored) {}
        session = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
