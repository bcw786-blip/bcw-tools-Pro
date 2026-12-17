package __PACKAGE__;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONObject;

/**
 * BCW Admin alerts without email (owner rule, 2026-12-17): a periodic
 * JobService checks for new waiting users, new name change requests
 * and new admin chat messages, and posts ONE notification when a
 * count has grown since the last check. Android's minimum periodic
 * job interval is 15 minutes, so alerts can be up to about 15 minutes
 * late; that is an Android limit, not a setting.
 *
 * Declared in both manifests (same shell sources), but schedule()
 * only ever runs in the Admin app with an admin token present, so the
 * public app never schedules or posts anything. Categories respect
 * the admin's rights: waiting users need viewUsers or approveUsers,
 * name changes need approveUsers, chat needs chatModeration; the
 * owner has every right (ApiClient.can).
 */
public class AdminNotify extends JobService {
    private static final int JOB_ID = 4711;
    private static final int NOTIFICATION_ID = 4711;
    private static final String CHANNEL_ID = "bcw_admin_alerts";
    private static final long PERIOD_MS = 15L * 60L * 1000L; // Android minimum

    private static final String LAST_WAITING = "bcw_notify_last_waiting";
    private static final String LAST_NAMES = "bcw_notify_last_name_changes";
    private static final String LAST_CHAT = "bcw_notify_last_chat_unread";

    /** Schedule the periodic check (admin app + logged in only). */
    public static void schedule(Context ctx) {
        if (!ApiClient.isAdmin() || ApiClient.token(ctx).isEmpty()) return;
        try {
            JobScheduler scheduler = (JobScheduler)
                ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (scheduler == null) return;
            if (scheduler.getPendingJob(JOB_ID) != null) return;
            JobInfo job = new JobInfo.Builder(JOB_ID,
                    new ComponentName(ctx, AdminNotify.class))
                .setPeriodic(PERIOD_MS)
                .setPersisted(true)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .build();
            scheduler.schedule(job);
        } catch (Exception ignored) {
            /* alerts are best-effort; the dashboard still shows counts */
        }
    }

    /** Stop alerts and forget the baseline (admin log out). */
    public static void cancel(Context ctx) {
        try {
            JobScheduler scheduler = (JobScheduler)
                ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (scheduler != null) scheduler.cancel(JOB_ID);
        } catch (Exception ignored) {}
        ApiClient.prefs(ctx).edit()
            .remove(LAST_WAITING).remove(LAST_NAMES).remove(LAST_CHAT)
            .apply();
    }

    /**
     * The admin has just seen these counts on the dashboard, so they
     * become the baseline: only increases after this alert. -1 = skip
     * (count not present in the answer, e.g. no stats right).
     */
    public static void seedBaseline(Context ctx, int waiting, int names,
                                    int chatUnread) {
        if (!ApiClient.isAdmin()) return;
        android.content.SharedPreferences.Editor e =
            ApiClient.prefs(ctx).edit();
        if (waiting >= 0) e.putInt(LAST_WAITING, waiting);
        if (names >= 0) e.putInt(LAST_NAMES, names);
        if (chatUnread >= 0) e.putInt(LAST_CHAT, chatUnread);
        e.apply();
    }

    /** True when a notification would actually be shown. */
    public static boolean notificationsAllowed(Context ctx) {
        try {
            NotificationManager nm = (NotificationManager)
                ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null || !nm.areNotificationsEnabled()) return false;
            if (Build.VERSION.SDK_INT >= 33) {
                return ctx.checkSelfPermission(
                        "android.permission.POST_NOTIFICATIONS")
                    == PackageManager.PERMISSION_GRANTED;
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** Reschedule after reboot / app update (persisted job backup). */
    public static class BootReceiver extends BroadcastReceiver {
        @Override
        public void onReceive(Context context, Intent intent) {
            schedule(context);
            UpdateNotify.schedule(context);
        }
    }

    @Override
    public boolean onStartJob(final JobParameters params) {
        new Thread(new Runnable() {
            public void run() {
                try { checkNow(AdminNotify.this); }
                catch (Exception ignored) {}
                jobFinished(params, false);
            }
        }, "bcw-admin-notify").start();
        return true; // work continues on the thread above
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return true; // reschedule: a missed check runs again later
    }

    /**
     * Blocking check on the job thread. First ever check only records
     * the baseline, so old waiting users never trigger an alert.
     */
    static void checkNow(Context ctx) {
        if (!ApiClient.isAdmin() || ApiClient.token(ctx).isEmpty()) return;
        boolean wantWaiting = ApiClient.can(ctx, "viewUsers")
            || ApiClient.can(ctx, "approveUsers");
        boolean wantNames = ApiClient.can(ctx, "approveUsers");
        boolean wantChat = ApiClient.can(ctx, "chatModeration");
        if (!wantWaiting && !wantNames && !wantChat) return;

        Integer waiting = null;
        Integer names = null;
        Integer chat = null;
        if (wantWaiting || wantNames) {
            try {
                JSONObject stats = ApiClient.request(
                    ctx, "GET", "/api/admin/stats", null, true);
                JSONObject cats = ApiClient.obj(stats, "categories");
                if (wantWaiting) {
                    waiting = Integer.valueOf(cats.has("waiting")
                        ? cats.optInt("waiting", 0)
                        : stats.optInt("waitingUsers", 0));
                }
                if (wantNames) {
                    names = Integer.valueOf(
                        stats.optInt("pendingNameChanges", 0));
                }
            } catch (Exception ignored) {
                /* offline / no stats right: retry next period */
            }
        }
        if (wantChat) {
            try {
                JSONObject threads = ApiClient.request(
                    ctx, "GET", "/api/admin/chat/threads", null, true);
                chat = Integer.valueOf(threads.optInt("unreadTotal", 0));
            } catch (Exception ignored) {
                /* retry next period */
            }
        }

        List<String> parts = new ArrayList<String>();
        addPart(ctx, parts, LAST_WAITING, waiting,
            "new user waiting for approval",
            "new users waiting for approval");
        addPart(ctx, parts, LAST_NAMES, names,
            "new name change request waiting",
            "new name change requests waiting");
        addPart(ctx, parts, LAST_CHAT, chat,
            "new chat message", "new chat messages");

        if (!parts.isEmpty() && !notificationsAllowed(ctx)) {
            // Permission not granted yet: keep the old baseline so the
            // alert is still waiting once notifications are allowed.
            return;
        }
        if (!parts.isEmpty()) postNotification(ctx, join(parts));
        saveBaseline(ctx, LAST_WAITING, waiting);
        saveBaseline(ctx, LAST_NAMES, names);
        saveBaseline(ctx, LAST_CHAT, chat);
    }

    private static void addPart(Context ctx, List<String> parts, String key,
                                Integer current, String singular,
                                String plural) {
        if (current == null) return;
        int last = ApiClient.prefs(ctx).getInt(key, -1);
        if (last < 0) return; // first check: baseline only, no alert
        int delta = current.intValue() - last;
        if (delta > 0) {
            parts.add(delta + " " + (delta == 1 ? singular : plural));
        }
    }

    private static void saveBaseline(Context ctx, String key, Integer current) {
        if (current == null) return;
        ApiClient.prefs(ctx).edit().putInt(key, current.intValue()).apply();
    }

    private static String join(List<String> parts) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) sb.append(i == parts.size() - 1 ? " and " : ", ");
            sb.append(parts.get(i));
        }
        String text = sb.toString();
        return Character.toUpperCase(text.charAt(0)) + text.substring(1) + ".";
    }

    private static void postNotification(Context ctx, String text) {
        NotificationManager nm = (NotificationManager)
            ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID, "BCW Admin alerts",
                NotificationManager.IMPORTANCE_DEFAULT);
            channel.setDescription(
                "New users waiting for approval, name change requests "
                    + "and admin chat messages.");
            nm.createNotificationChannel(channel);
        }
        Intent open = new Intent(ctx, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK
            | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent tap = PendingIntent.getActivity(ctx, 0, open, flags);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
            ? new Notification.Builder(ctx, CHANNEL_ID)
            : new Notification.Builder(ctx);
        Notification notification = builder
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("BCW Admin")
            .setContentText(text)
            .setStyle(new Notification.BigTextStyle().bigText(text))
            .setContentIntent(tap)
            .setAutoCancel(true)
            .build();
        nm.notify(NOTIFICATION_ID, notification);
    }
}
