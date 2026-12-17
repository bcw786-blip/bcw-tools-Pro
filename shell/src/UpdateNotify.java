package __PACKAGE__;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import org.json.JSONObject;

/**
 * Update-available notification (both apps, no email, no FCM):
 * periodic JobService checks the self-update endpoint and posts ONE
 * notification per new version: "BCW Tools Pro update available,
 * open app to update". Tapping opens the app, whose update screen
 * shows the cumulative changelog. The background check runs every
 * 12 hours (owner decision 2026-12-17) to protect the free hosting
 * request budget: 15 minutes meant about 96 requests a day from
 * every phone, 12 hours means about 2. Opening the app still
 * checks for an update immediately. Battery settings can delay
 * the background check further. Respects notification permission:
 * no permission, no notification.
 */
public class UpdateNotify extends JobService {
    private static final int JOB_ID = 4712;
    private static final int NOTIFICATION_ID = 4712;
    private static final String CHANNEL_ID = "bcw_updates";
    private static final String LAST_NOTIFIED = "bcw_update_notified_vc";
    private static final long PERIOD_MS = 12L * 60L * 60L * 1000L;

    public static void schedule(Context ctx) {
        try {
            JobScheduler scheduler = (JobScheduler)
                ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (scheduler == null) return;
            JobInfo pending = scheduler.getPendingJob(JOB_ID);
            // Older versions scheduled this job every 15 minutes.
            // Replace that job so the 12-hour interval really applies
            // after updating, instead of keeping the old schedule.
            if (pending != null && pending.getIntervalMillis() == PERIOD_MS) return;
            scheduler.schedule(new JobInfo.Builder(JOB_ID,
                    new ComponentName(ctx, UpdateNotify.class))
                .setPeriodic(PERIOD_MS)
                .setPersisted(true)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .build());
        } catch (Exception ignored) {}
    }

    @Override
    public boolean onStartJob(final JobParameters params) {
        new Thread(new Runnable() {
            public void run() {
                try { checkNow(UpdateNotify.this); }
                catch (Exception ignored) {}
                jobFinished(params, false);
            }
        }, "bcw-update-notify").start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) { return true; }

    static void checkNow(Context ctx) {
        if (!AdminNotify.notificationsAllowed(ctx)) return;
        try {
            JSONObject info = ApiClient.request(ctx, "GET",
                "/api/app/apk?app=" + (ApiClient.isAdmin() ? "admin" : "public")
                    + "&installed=" + ApiClient.installedVersionCode(ctx),
                null, false);
            long vc = info.optLong("versionCode", 0);
            if (vc <= ApiClient.installedVersionCode(ctx)) return;
            long last = ApiClient.prefs(ctx).getLong(LAST_NOTIFIED, 0);
            if (vc <= last) return; // once per version, no spam
            String appName = ApiClient.isAdmin() ? "BCW Admin" : "BCW Tools Pro";
            String version = ApiClient.s(info, "versionName");
            NotificationManager nm = (NotificationManager)
                ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(new NotificationChannel(
                    CHANNEL_ID, "App updates",
                    NotificationManager.IMPORTANCE_DEFAULT));
            }
            Intent open = new Intent(ctx, MainActivity.class);
            open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT
                | (Build.VERSION.SDK_INT >= 23
                    ? PendingIntent.FLAG_IMMUTABLE : 0);
            PendingIntent pi = PendingIntent.getActivity(ctx, 0, open, flags);
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(ctx, CHANNEL_ID)
                : new Notification.Builder(ctx);
            b.setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle(appName + " update available")
                .setContentText((version.isEmpty() ? "" : "Version " + version + ". ")
                    + "Open app to update")
                .setContentIntent(pi)
                .setAutoCancel(true);
            nm.notify(NOTIFICATION_ID, b.build());
            ApiClient.prefs(ctx).edit().putLong(LAST_NOTIFIED, vc).apply();
        } catch (Exception ignored) {}
    }
}
