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
 * checks for an update immediately, push or no push - that
 * app-open check is the safety net. Once push is active
 * (PushClient.isPushActive) this periodic job stands down and
 * update news arrives by push instead; before push setup it
 * remains the fallback. Battery settings can delay
 * the background check further. Respects notification permission:
 * no permission, no notification.
 */
public class UpdateNotify extends JobService {
    private static final int JOB_ID = 4712;
    private static final int NOTIFICATION_ID = 4712;
    // Channel + sound choice live in BcwNotifications
    // (CHANNEL_UPDATES logical channel).
    private static final String LAST_NOTIFIED = "bcw_update_notified_vc";
    private static final long PERIOD_MS = 12L * 60L * 60L * 1000L;

    public static void schedule(Context ctx) {
        if (PushClient.isPushActive(ctx)) {
            cancelPeriodic(ctx);
            return;
        }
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

    /** Cancel only the periodic job (push took over). */
    public static void cancelPeriodic(Context ctx) {
        try {
            JobScheduler scheduler = (JobScheduler)
                ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (scheduler != null) scheduler.cancel(JOB_ID);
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
        if (PushClient.isPushActive(ctx)) return;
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
            BcwNotifications.showSimple(ctx,
                BcwNotifications.CHANNEL_UPDATES, NOTIFICATION_ID,
                appName + " update available",
                (version.isEmpty() ? "" : "Version " + version + ". ")
                    + "Open app to update",
                "update", "");
            ApiClient.prefs(ctx).edit().putLong(LAST_NOTIFIED, vc).apply();
        } catch (Exception ignored) {}
    }
}
