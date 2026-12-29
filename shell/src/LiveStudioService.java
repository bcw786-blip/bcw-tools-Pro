package __PACKAGE__;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.IBinder;
import android.provider.Settings;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;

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
 * (camera/microphone FGS permissions already exist), plus
 * SYSTEM_ALERT_WINDOW for the optional floating line.
 */
public final class LiveStudioService extends Service {

    public static final String ACTION_STOP =
        "bcw.live.STOP";
    public static final String ACTION_MUTE =
        "bcw.live.MUTE";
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
            hideFloating(this);
            LiveStudioEngine.get(this)
                .stopAll("Stopped from the notification.");
            stopForeground(true);
            stopSelf();
            running = false;
            return START_NOT_STICKY;
        }
        if (intent != null && ACTION_MUTE.equals(
                intent.getAction())) {
            toggleMicMuted(this);
            // Refresh the shade line so Mute/Unmute is truthful.
            try {
                NotificationManager nm = (NotificationManager)
                    getSystemService(
                        Context.NOTIFICATION_SERVICE);
                if (nm != null) {
                    nm.notify(NOTIFICATION_ID,
                        buildNotification());
                }
            } catch (Throwable ignored) {}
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
        hideFloating(this);
        super.onDestroy();
    }

    /** Toggle the saved mic mute (same setting as the Live now
     *  Mic button), used by the notification and floating line. */
    public static boolean toggleMicMuted(Context ctx) {
        try {
            LiveStudioStore.State st = LiveStudioStore.load(ctx);
            st.settings.micMuted = !st.settings.micMuted;
            LiveStudioStore.save(ctx, st);
            LiveStudioEngine.get(ctx).updateState(st);
            return st.settings.micMuted;
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean micMuted(Context ctx) {
        try {
            return LiveStudioStore.load(ctx).settings.micMuted;
        } catch (Throwable t) {
            return false;
        }
    }

    // ------------------------------------ floating essential line
    // ONE top line over other apps while live, essential
    // buttons only, never overflowing: Hold / Mute / Screen /
    // Comments / Stop / Open, equal width, short labels, full
    // TalkBack descriptions. Needs the Android "display over
    // other apps" permission (manifest SYSTEM_ALERT_WINDOW +
    // the member's grant in Settings); without it Hide still
    // works through the notification shade, and the UI says
    // so honestly.
    private static View floatingView;
    private static WindowManager floatingWm;

    public static boolean canFloat(Context ctx) {
        return Build.VERSION.SDK_INT < 23
            || Settings.canDrawOverlays(ctx);
    }

    private static Button floatButton(Context app, String text,
            String description) {
        Button b = new Button(app);
        b.setText(text);
        b.setContentDescription(description);
        b.setSingleLine(true);
        b.setTextSize(13);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        int pad = (int) (2 * app.getResources()
            .getDisplayMetrics().density);
        b.setPadding(pad, pad, pad, pad);
        return b;
    }

    private static LinearLayout.LayoutParams floatParams() {
        return new LinearLayout.LayoutParams(0,
            LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
    }

    private static void toast(Context app, String message) {
        try {
            android.widget.Toast.makeText(app, message,
                android.widget.Toast.LENGTH_LONG).show();
        } catch (Throwable ignored) {}
    }

    public static boolean showFloating(final Context ctx) {
        if (floatingView != null) return true;
        if (!canFloat(ctx)) return false;
        try {
            final Context app = ctx.getApplicationContext();
            final LiveStudioEngine engine =
                LiveStudioEngine.get(app);
            floatingWm = (WindowManager) app.getSystemService(
                Context.WINDOW_SERVICE);
            LinearLayout row = new LinearLayout(app);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setBackgroundColor(0xE6111111);
            int pad = (int) (4 * app.getResources()
                .getDisplayMetrics().density);
            row.setPadding(pad, pad, pad, pad);

            final Button hold = floatButton(app, "Hold",
                "Hold to talk. Press and hold to open your "
                + "microphone. Release to return to normal.");
            hold.setOnTouchListener(new View.OnTouchListener() {
                public boolean onTouch(View v, MotionEvent e) {
                    int a = e.getActionMasked();
                    if (a == MotionEvent.ACTION_DOWN) {
                        HoldTalkSounds.playOpenThen(app,
                            new Runnable() {
                                public void run() {
                                    engine.setHoldTalk(true);
                                }
                            });
                        hold.setText("Talking");
                        return true;
                    }
                    if (a == MotionEvent.ACTION_UP
                            || a == MotionEvent.ACTION_CANCEL) {
                        engine.setHoldTalk(false);
                        HoldTalkSounds.playClose(app);
                        hold.setText("Hold");
                        return true;
                    }
                    return false;
                }
            });
            row.addView(hold, floatParams());

            final Button mute = floatButton(app,
                micMuted(app) ? "Unmute" : "Mute",
                micMuted(app)
                    ? "Microphone muted. Tap to open"
                    : "Microphone open. Tap to mute");
            mute.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    boolean muted = toggleMicMuted(app);
                    mute.setText(muted ? "Unmute" : "Mute");
                    mute.setContentDescription(muted
                        ? "Microphone muted. Tap to open"
                        : "Microphone open. Tap to mute");
                }
            });
            row.addView(mute, floatParams());

            // Show screen anywhere: phone screen full-frame in
            // the stream; tap again (Remove screen) returns
            // the selected scene. Capture consent must already
            // be granted this session (Show screen button in
            // Live Studio asks Android); without it this opens
            // BCW so consent can be given there.
            final Button screenBtn = floatButton(app,
                engine.isPhoneScreenShown()
                    ? "Remove" : "Screen",
                engine.isPhoneScreenShown()
                    ? "Remove phone screen from the stream, "
                        + "return to the selected scene"
                    : "Show screen. Show this phone screen in "
                        + "the stream");
            screenBtn.setOnClickListener(
                new View.OnClickListener() {
                public void onClick(View v) {
                    if (engine.isPhoneScreenShown()) {
                        engine.setPhoneScreenShown(false);
                        screenBtn.setText("Screen");
                        screenBtn.setContentDescription(
                            "Show screen. Show this phone "
                            + "screen in the stream");
                        toast(app, "Phone screen removed. "
                            + "Back to your selected scene.");
                        return;
                    }
                    if (!engine.isScreenConsentReady()) {
                        toast(app, "Android capture permission "
                            + "is needed first. Opening BCW: "
                            + "tap Show phone screen in the "
                            + "stream and allow it.");
                        openApp(app);
                        return;
                    }
                    engine.setPhoneScreenShown(true);
                    screenBtn.setText("Remove");
                    screenBtn.setContentDescription(
                        "Remove phone screen from the stream, "
                        + "return to the selected scene");
                    toast(app, "Phone screen showing in the "
                        + "stream. Everything on screen is "
                        + "visible to viewers.");
                }
            });
            row.addView(screenBtn, floatParams());

            Button comments = floatButton(app, "Comments",
                "Live comments. Open the comments section "
                + "inside the live screen");
            comments.setOnClickListener(
                new View.OnClickListener() {
                public void onClick(View v) {
                    LiveStudio.openCommentsOnReturn();
                    openApp(app);
                }
            });
            row.addView(comments, floatParams());

            Button stop = floatButton(app, "Stop", "Stop live");
            stop.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    hideFloating(app);
                    engine.stopAll(
                        "Stopped from the floating controls.");
                }
            });
            row.addView(stop, floatParams());

            Button open = floatButton(app, "Open",
                "Open BCW Live Studio controls");
            open.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { openApp(app); }
            });
            row.addView(open, floatParams());

            WindowManager.LayoutParams params =
                new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    Build.VERSION.SDK_INT >= 26
                        ? WindowManager.LayoutParams
                            .TYPE_APPLICATION_OVERLAY
                        : WindowManager.LayoutParams.TYPE_PHONE,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                    PixelFormat.TRANSLUCENT);
            params.gravity = Gravity.TOP | Gravity.CENTER;
            params.y = pad * 2;
            floatingWm.addView(row, params);
            floatingView = row;
            return true;
        } catch (Throwable t) {
            floatingView = null;
            return false;
        }
    }

    private static void openApp(Context app) {
        hideFloating(app);
        Intent intent = new Intent(app, MainActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK
            | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        app.startActivity(intent);
    }

    public static void hideFloating(Context ctx) {
        try {
            if (floatingView != null && floatingWm != null) {
                floatingWm.removeView(floatingView);
            }
        } catch (Throwable ignored) {}
        floatingView = null;
        floatingWm = null;
        try {
            LiveStudioEngine.get(ctx).setHoldTalk(false);
        } catch (Throwable ignored) {}
    }

    public static boolean isFloating() {
        return floatingView != null;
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
        Intent muteIntent = new Intent(this,
            LiveStudioService.class);
        muteIntent.setAction(ACTION_MUTE);
        PendingIntent mutePending = PendingIntent.getService(this,
            3, muteIntent,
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
            .setContentText("Live or recording in the "
                + "background. Tap to return to Live Studio "
                + "controls, or use Mute or Stop here.")
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setContentIntent(openPending)
            .addAction(android.R.drawable.ic_media_pause,
                micMuted(this) ? "Unmute mic" : "Mute mic",
                mutePending)
            .addAction(android.R.drawable.ic_media_pause, "Stop",
                stopPending)
            .setOngoing(true)
            .build();
    }
}
