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
 * Foreground service for BCW Live Studio. It exists ONLY while
 * live or recording (owner battery order: nothing runs when the
 * studio is closed or idle), keeps Android from killing the
 * stream when the member switches apps, and carries a Stop
 * action in the notification shade.
 *
 * Manifest (parent integrates): declare this service with
 * foregroundServiceType="camera|microphone|mediaProjection"
 * and the FOREGROUND_SERVICE_MEDIA_PROJECTION permission
 * (camera/microphone FGS permissions already exist).
 */
public final class LiveStudioService extends Service {

    public static final String ACTION_STOP =
        "bcw.live.STOP";
    private static final String CHANNEL_ID = "bcw_live_studio";
    private static final int NOTIFICATION_ID = 4711;
    private static volatile boolean running;

    public static boolean isRunning() { return running; }

    public static void start(Context ctx, boolean screenCapture) {
        Intent intent = new Intent(ctx, LiveStudioService.class);
        intent.putExtra("screenCapture", screenCapture);
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                ctx.startForegroundService(intent);
            } else {
                ctx.startService(intent);
            }
        } catch (Throwable ignored) {
            // If the system refuses (background start limits),
            // the stream still runs while the app is in front;
            // the health screen shows the service state.
        }
    }

    public static void stop(Context ctx) {
        try {
            ctx.stopService(new Intent(ctx,
                LiveStudioService.class));
        } catch (Throwable ignored) {}
        running = false;
    }

    public IBinder onBind(Intent intent) { return null; }

    public int onStartCommand(Intent intent, int flags,
                              int startId) {
        if (intent != null && ACTION_STOP.equals(
                intent.getAction())) {
            LiveStudioEngine.get(this)
                .stopAll("Stopped from the notification.");
            stopForeground(true);
            stopSelf();
            running = false;
            return START_NOT_STICKY;
        }
        boolean screenCapture = intent != null
            && intent.getBooleanExtra("screenCapture", false);
        Notification notification = buildNotification();
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                int types = ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
                    | ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
                if (screenCapture && Build.VERSION.SDK_INT >= 29) {
                    types |= ServiceInfo
                        .FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION;
                }
                startForeground(NOTIFICATION_ID, notification,
                    types);
            } else {
                startForeground(NOTIFICATION_ID, notification);
            }
            running = true;
        } catch (Throwable t) {
            // Missing manifest type/permission: keep the stream
            // alive in-app and let integration fix the manifest.
            running = false;
        }
        return START_NOT_STICKY;
    }

    public void onDestroy() {
        running = false;
        super.onDestroy();
    }

    private Notification buildNotification() {
        NotificationManager nm = (NotificationManager)
            getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26 && nm != null) {
            NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID, "BCW Live Studio",
                NotificationManager.IMPORTANCE_LOW);
            channel.setDescription(
                "Shown only while you are live or recording");
            nm.createNotificationChannel(channel);
        }
        Intent stopIntent = new Intent(this,
            LiveStudioService.class);
        stopIntent.setAction(ACTION_STOP);
        PendingIntent stopPending = PendingIntent.getService(this,
            1, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT
                | PendingIntent.FLAG_IMMUTABLE);
        Intent openIntent = new Intent(this, MainActivity.class);
        openIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent openPending = PendingIntent.getActivity(this,
            2, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT
                | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
            ? new Notification.Builder(this, CHANNEL_ID)
            : new Notification.Builder(this);
        return builder
            .setContentTitle("BCW Live Studio")
            .setContentText("Live or recording. Tap to open, "
                + "or use Stop.")
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setContentIntent(openPending)
            .addAction(android.R.drawable.ic_media_pause, "Stop",
                stopPending)
            .setOngoing(true)
            .build();
    }
}
