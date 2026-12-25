package __PACKAGE__;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/**
 * Foreground service that keeps the Live Voice Room alive while the
 * member uses other parts of the app or turns the screen off.
 * Started as media-playback only while listening; restarted with
 * the microphone type as well once a mic seat is taken (Android 14
 * requires the RECORD_AUDIO permission for that type, and the room
 * screen asks for it before claiming a seat). The notification is
 * plain and TalkBack-readable, and tapping it returns to the app.
 * It holds no audio itself: VoiceEngine owns the peer connection.
 */
public class VoiceRoomService extends Service {
    private static final String CHANNEL = "bcw_voice_room";
    private static final int NOTIFICATION_ID = 4711;
    static final String EXTRA_MIC = "mic";
    static final String EXTRA_TEXT = "text";

    public static void start(Context ctx, boolean mic, String text) {
        try {
            Intent intent = new Intent(ctx, VoiceRoomService.class);
            intent.putExtra(EXTRA_MIC, mic);
            intent.putExtra(EXTRA_TEXT, text == null ? "" : text);
            if (Build.VERSION.SDK_INT >= 26) {
                ctx.startForegroundService(intent);
            } else {
                ctx.startService(intent);
            }
        } catch (Throwable ignored) {
            // The room still works in the foreground without it;
            // never crash the room screen over the notification.
        }
    }

    public static void stop(Context ctx) {
        try {
            ctx.stopService(new Intent(ctx, VoiceRoomService.class));
        } catch (Throwable ignored) {}
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
      try { return onStartCommandInner(intent, flags, startId); }
      catch (Throwable t) {
        // Never let the service take the app down with it.
        android.util.Log.e("BCW-VOICE", "service failed", t);
        try { stopSelf(); } catch (Throwable ignored) {}
        return START_NOT_STICKY;
      }
    }
    private int onStartCommandInner(Intent intent, int flags,
                                    int startId) {
        if (intent == null) {
            // Restarted by the system after the process died:
            // the engine (and the room) died with it, so there
            // is nothing to keep alive. Stop instead of leaving
            // a stuck "listening" notification with no room.
            stopSelf();
            return START_NOT_STICKY;
        }
        boolean mic = intent.getBooleanExtra(EXTRA_MIC, false);
        String text = intent == null ? ""
            : intent.getStringExtra(EXTRA_TEXT);
        if (text == null || text.isEmpty()) {
            text = mic
                ? "You are in the Live Voice Room with a mic seat."
                : "You are listening in the Live Voice Room.";
        }
        NotificationManager nm = (NotificationManager)
            getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null && Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = new NotificationChannel(
                CHANNEL, "Live Voice Room",
                NotificationManager.IMPORTANCE_LOW);
            channel.setDescription(
                "Shown while you are in the Live Voice Room.");
            nm.createNotificationChannel(channel);
        }
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP
            | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) {
            piFlags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent pending = PendingIntent.getActivity(
            this, 0, open, piFlags);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
            ? new Notification.Builder(this, CHANNEL)
            : new Notification.Builder(this);
        Notification notification = builder
            .setContentTitle("BCW Live Voice Room")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(pending)
            .setOngoing(true)
            .build();
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                int type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK;
                if (mic) {
                    type |= ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
                }
                startForeground(NOTIFICATION_ID, notification, type);
            } else {
                startForeground(NOTIFICATION_ID, notification);
            }
        } catch (Throwable e) {
            // E.g. microphone type refused: fall back to playback
            // type so listening at least stays alive.
            try {
                if (Build.VERSION.SDK_INT >= 29) {
                    startForeground(NOTIFICATION_ID, notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
                } else {
                    startForeground(NOTIFICATION_ID, notification);
                }
            } catch (Throwable ignored) {
                stopSelf();
            }
        }
        // Not sticky: the peer connection lives in this process,
        // so a system restart after process death could only
        // resurrect an empty notification (see above). While
        // the process lives, the foreground service itself is
        // what keeps the room running in the background.
        return START_NOT_STICKY;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // Member swiped the app away: leave the room properly
        // (mic gate closed, seat/heartbeat end server-side by
        // TTL) instead of holding mic/service with no UI.
        try { VoiceEngine.get().leave(); } catch (Throwable ignored) {}
        stopSelf();
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
