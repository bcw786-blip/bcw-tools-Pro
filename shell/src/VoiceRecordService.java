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
import android.os.PowerManager;

/**
 * Foreground microphone service for a LOCKED (double-tap)
 * voice recording only (owner order 2026-12-24). It holds no
 * audio itself: VoiceNote / the Voice Recorder tool own the
 * MediaRecorder. Its job is that Android keeps the microphone
 * alive when the screen times out or the member turns the
 * screen off by hand during a long locked recording, instead
 * of feeding silence for the rest of the note. A partial wake
 * lock keeps the CPU running with the screen off; the window
 * FLAG_KEEP_SCREEN_ON in the recorder stops the screen timing
 * out by itself, but a manual screen-off is the member's
 * choice and recording continues under this service.
 * Press-and-hold recording does not use this service and is
 * unchanged. Started only while the app is in the foreground
 * with RECORD_AUDIO already allowed, stopped the moment the
 * recording stops, is cancelled, or is discarded.
 */
public class VoiceRecordService extends Service {
    private static final String CHANNEL = "bcw_voice_recording";
    private static final int NOTIFICATION_ID = 4712;
    private PowerManager.WakeLock wakeLock;

    public static void start(Context ctx) {
        try {
            Intent intent = new Intent(ctx,
                VoiceRecordService.class);
            if (Build.VERSION.SDK_INT >= 26) {
                ctx.startForegroundService(intent);
            } else {
                ctx.startService(intent);
            }
        } catch (Throwable ignored) {
            // Recording still works in the foreground without
            // it; never break the recording over the service.
        }
    }

    public static void stop(Context ctx) {
        try {
            ctx.stopService(new Intent(ctx,
                VoiceRecordService.class));
        } catch (Throwable ignored) {}
    }

    @Override
    public int onStartCommand(Intent intent, int flags,
            int startId) {
        try {
            NotificationManager nm = (NotificationManager)
                getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null && Build.VERSION.SDK_INT >= 26) {
                NotificationChannel channel =
                    new NotificationChannel(CHANNEL,
                        "Voice recording",
                        NotificationManager.IMPORTANCE_LOW);
                channel.setDescription(
                    "Shown while a voice note is recording.");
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
            Notification.Builder builder =
                Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(this, CHANNEL)
                    : new Notification.Builder(this);
            Notification notification = builder
                .setContentTitle("BCW voice recording")
                .setContentText("Recording a voice note. "
                    + "Tap to return and send or cancel it.")
                .setSmallIcon(
                    android.R.drawable.ic_btn_speak_now)
                .setContentIntent(pending)
                .setOngoing(true)
                .build();
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIFICATION_ID, notification,
                    ServiceInfo
                        .FOREGROUND_SERVICE_TYPE_MICROPHONE);
            } else {
                startForeground(NOTIFICATION_ID, notification);
            }
            if (wakeLock == null) {
                PowerManager pm = (PowerManager)
                    getSystemService(Context.POWER_SERVICE);
                if (pm != null) {
                    wakeLock = pm.newWakeLock(
                        PowerManager.PARTIAL_WAKE_LOCK,
                        "BCW:voice-recording");
                    wakeLock.setReferenceCounted(false);
                }
            }
            if (wakeLock != null && !wakeLock.isHeld()) {
                // Safety ceiling only (the 1 hour note limit);
                // stop() releases it as soon as recording ends.
                wakeLock.acquire(65L * 60L * 1000L);
            }
        } catch (Throwable t) {
            android.util.Log.e("BCW-VOICE",
                "record service failed", t);
            try { stopSelf(); } catch (Throwable ignored) {}
            return START_NOT_STICKY;
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) {
                wakeLock.release();
            }
        } catch (Throwable ignored) {}
        wakeLock = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
