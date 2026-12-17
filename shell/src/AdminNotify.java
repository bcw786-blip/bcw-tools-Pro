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
import org.json.JSONObject;

/**
 * BCW Admin alerts without email (owner rule, 2026-12-17): a periodic
 * JobService checks each kind separately and posts a SEPARATE
 * notification per kind, with its own notification ID and wording,
 * when that count has grown since the last check:
 *  - "1 new user waiting for approval"      -> Users, waiting
 *  - "1 profile approval waiting"           -> Profile approvals
 *  - "2 new chat messages"                  -> Chat
 *  - "1 new message report"                 -> Chat (reports are
 *    counted separately from plain chat messages, so one report
 *    alerts once as a report, not again as a chat message)
 *  - "1 WhatsApp group submission waiting"  -> WhatsApp groups
 *  - "1 YouTube channel submission waiting" -> YouTube channels
 * Tapping a notification opens that section (intent extra
 * "bcw_admin_section", handled in MainActivity/AdminScreens).
 * Android's minimum periodic job interval is 15 minutes, so alerts
 * can be up to about 15 minutes late; that is an Android limit.
 *
 * Declared in both manifests (same shell sources), but schedule()
 * only ever runs in the Admin app with an admin token present, so the
 * public app never schedules or posts anything. Categories respect
 * the admin's rights: waiting users need viewUsers or approveUsers,
 * profile approvals need approveUsers, WhatsApp/YouTube submissions
 * need communityModeration, chat needs chatModeration; the owner
 * has every right (ApiClient.can).
 */
public class AdminNotify extends JobService {
    private static final int JOB_ID = 4711;
    private static final String CHANNEL_ID = "bcw_admin_alerts";
    private static final long PERIOD_MS = 15L * 60L * 1000L; // Android minimum

    public static final String EXTRA_SECTION = "bcw_admin_section";

    // Separate notification ID per kind, so they never replace
    // each other in the notification shade.
    private static final int ID_WAITING = 4712;
    private static final int ID_PROFILE = 4713;
    private static final int ID_CHAT = 4714;
    private static final int ID_WHATSAPP = 4715;
    private static final int ID_YOUTUBE = 4716;
    private static final int ID_REPORT = 4717;

    private static final String LAST_WAITING = "bcw_notify_last_waiting";
    private static final String LAST_PROFILE =
        "bcw_notify_last_profile_approvals";
    private static final String LAST_CHAT = "bcw_notify_last_chat_unread";
    private static final String LAST_WHATSAPP =
        "bcw_notify_last_whatsapp_submissions";
    private static final String LAST_YOUTUBE =
        "bcw_notify_last_youtube_submissions";
    private static final String LAST_REPORT =
        "bcw_notify_last_message_reports";
    // Old combined-alert baseline key, cleared on cancel.
    private static final String LAST_NAMES_OLD =
        "bcw_notify_last_name_changes";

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

    /** Stop alerts and forget the baselines (admin log out). */
    public static void cancel(Context ctx) {
        try {
            JobScheduler scheduler = (JobScheduler)
                ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (scheduler != null) scheduler.cancel(JOB_ID);
        } catch (Exception ignored) {}
        ApiClient.prefs(ctx).edit()
            .remove(LAST_WAITING).remove(LAST_PROFILE).remove(LAST_CHAT)
            .remove(LAST_WHATSAPP).remove(LAST_YOUTUBE)
            .remove(LAST_REPORT).remove(LAST_NAMES_OLD)
            .apply();
    }

    /**
     * The admin has just seen these counts on the dashboard, so they
     * become the baseline: only increases after this alert. -1 = skip
     * (count not present in the answer, e.g. no stats right).
     */
    public static void seedBaseline(Context ctx, int waiting,
                                    int profileApprovals, int chatUnread,
                                    int whatsapp, int youtube,
                                    int messageReports) {
        if (!ApiClient.isAdmin()) return;
        android.content.SharedPreferences.Editor e =
            ApiClient.prefs(ctx).edit();
        if (waiting >= 0) e.putInt(LAST_WAITING, waiting);
        if (profileApprovals >= 0) e.putInt(LAST_PROFILE, profileApprovals);
        if (chatUnread >= 0) e.putInt(LAST_CHAT, chatUnread);
        if (whatsapp >= 0) e.putInt(LAST_WHATSAPP, whatsapp);
        if (youtube >= 0) e.putInt(LAST_YOUTUBE, youtube);
        if (messageReports >= 0) {
            e.putInt(LAST_REPORT, messageReports);
        }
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
     * the baselines, so old waiting items never trigger an alert.
     * Each kind that grew posts its own notification.
     */
    static void checkNow(Context ctx) {
        if (!ApiClient.isAdmin() || ApiClient.token(ctx).isEmpty()) return;
        boolean wantWaiting = ApiClient.can(ctx, "viewUsers")
            || ApiClient.can(ctx, "approveUsers");
        boolean wantProfile = ApiClient.can(ctx, "approveUsers");
        boolean wantCommunity = ApiClient.can(ctx, "communityModeration");
        boolean wantChat = ApiClient.can(ctx, "chatModeration");
        if (!wantWaiting && !wantProfile && !wantCommunity
                && !wantChat) return;

        Integer waiting = null;
        Integer profile = null;
        Integer whatsapp = null;
        Integer youtube = null;
        Integer chat = null;
        Integer reports = null;
        if (wantWaiting || wantProfile || wantCommunity) {
            try {
                JSONObject stats = ApiClient.request(
                    ctx, "GET", "/api/admin/stats", null, true);
                JSONObject cats = ApiClient.obj(stats, "categories");
                if (wantWaiting) {
                    waiting = Integer.valueOf(cats.has("waiting")
                        ? cats.optInt("waiting", 0)
                        : stats.optInt("waitingUsers", 0));
                }
                if (wantProfile) {
                    profile = Integer.valueOf(
                        stats.optInt("pendingProfileApprovals", 0));
                }
                if (wantCommunity) {
                    whatsapp = Integer.valueOf(
                        stats.optInt("pendingCommunityWhatsapp", 0));
                    youtube = Integer.valueOf(
                        stats.optInt("pendingCommunityYoutube", 0));
                }
            } catch (Exception ignored) {
                /* offline / no stats right: retry next period */
            }
        }
        if (wantChat) {
            try {
                JSONObject threads = ApiClient.request(
                    ctx, "GET", "/api/admin/chat/threads", null, true);
                // Plain chat excludes reports (they alert as their
                // own kind below); older backends only send the
                // total, which then stays the chat count.
                chat = Integer.valueOf(threads.has("unreadChatMessages")
                    ? threads.optInt("unreadChatMessages", 0)
                    : threads.optInt("unreadTotal", 0));
                if (threads.has("unreadReports")) {
                    reports = Integer.valueOf(
                        threads.optInt("unreadReports", 0));
                }
            } catch (Exception ignored) {
                /* retry next period */
            }
        }

        boolean allowed = notificationsAllowed(ctx);
        // If notifications are not allowed yet, keep the old
        // baselines so the alerts are still waiting once they are.
        checkKind(ctx, allowed, LAST_WAITING, waiting, ID_WAITING,
            "waiting-users",
            "new user waiting for approval",
            "new users waiting for approval");
        checkKind(ctx, allowed, LAST_PROFILE, profile, ID_PROFILE,
            "profile-approvals",
            "profile approval waiting",
            "profile approvals waiting");
        checkKind(ctx, allowed, LAST_CHAT, chat, ID_CHAT,
            "chat",
            "new chat message", "new chat messages");
        checkKind(ctx, allowed, LAST_WHATSAPP, whatsapp, ID_WHATSAPP,
            "whatsapp-groups",
            "WhatsApp group submission waiting",
            "WhatsApp group submissions waiting");
        checkKind(ctx, allowed, LAST_YOUTUBE, youtube, ID_YOUTUBE,
            "youtube-channels",
            "YouTube channel submission waiting",
            "YouTube channel submissions waiting");
        checkKind(ctx, allowed, LAST_REPORT, reports, ID_REPORT,
            "chat",
            "new message report", "new message reports");
    }

    private static void checkKind(Context ctx, boolean allowed,
                                  String key, Integer current,
                                  int notificationId, String section,
                                  String singular, String plural) {
        if (current == null) return;
        int last = ApiClient.prefs(ctx).getInt(key, -1);
        if (last >= 0) {
            int delta = current.intValue() - last;
            if (delta > 0) {
                if (!allowed) return; // keep baseline, alert later
                postNotification(ctx, notificationId, section,
                    delta + " " + (delta == 1 ? singular : plural));
            }
        }
        ApiClient.prefs(ctx).edit()
            .putInt(key, current.intValue()).apply();
    }

    private static void postNotification(Context ctx, int id,
                                         String section, String text) {
        NotificationManager nm = (NotificationManager)
            ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID, "BCW Admin alerts",
                NotificationManager.IMPORTANCE_DEFAULT);
            channel.setDescription(
                "New users waiting for approval, profile approvals, "
                    + "WhatsApp group and YouTube channel submissions, "
                    + "admin chat messages and message reports. "
                    + "Each kind has its own notification.");
            nm.createNotificationChannel(channel);
        }
        Intent open = new Intent(ctx, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK
            | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        open.putExtra(EXTRA_SECTION, section);
        // A data URI per section keeps each PendingIntent distinct.
        open.setData(android.net.Uri.parse("bcwadmin://section/"
            + section));
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent tap = PendingIntent.getActivity(
            ctx, id, open, flags);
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
        nm.notify(id, notification);
    }
}
