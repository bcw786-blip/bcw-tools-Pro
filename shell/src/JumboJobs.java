package __PACKAGE__;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;
import java.util.ArrayList;
import java.util.List;

/**
 * Background processing for BCW Jumbo Media Editor.
 *
 * Export work itself stays on the editor's worker thread (the
 * existing PCM/Media3 pipeline). This class owns the part the
 * member can see while using the rest of the app or the Home
 * screen: one foreground-service notification with percent
 * progress and a Cancel action, replaced in place by the
 * completion/failure notification. Tapping it opens the app
 * with EXTRA_JOB_ID; MediaEditors.processingScreen() shows
 * the same job, and the parent integration only has to route
 * that extra to it (see MediaEditors.jumboJobScreen).
 *
 * Battery rule: the service exists only while a job runs.
 * Progress notifications are throttled by the caller to at
 * most one per second and only when the percent changes.
 * No wake lock is held by this class; the foreground service
 * is the Android-sanctioned way to keep user-started media
 * processing alive, with the Android 15 mediaProcessing
 * type (dataSync fallback on older Android).
 */
public final class JumboJobs {
    private JumboJobs() {}

    public static final String EXTRA_JOB_ID = "bcw_jumbo_job_id";
    private static final String CHANNEL = "bcw_jumbo_processing";
    private static final int NOTIFICATION_ID = 4812;
    private static final String ACTION_CANCEL =
        "bcw.jumbo.CANCEL_PROCESSING";

    public interface CancelAction {
        void cancel();
    }

    /** One processing job, running or finished. */
    public static final class Job {
        public final long id;
        public String title = "";
        public volatile int percent;
        public volatile boolean running = true;
        public volatile boolean cancelled;
        public volatile String result = "";
        public volatile String error = "";
        public volatile Uri resultUri;
        public volatile String resultName = "";
        public volatile String resultMime = "";
        public final long startedAt = System.currentTimeMillis();
        CancelAction cancelAction;

        Job(long id, String title, CancelAction cancelAction) {
            this.id = id;
            this.title = title == null ? "" : title;
            this.cancelAction = cancelAction;
        }

        public String words() {
            if (running) {
                return title + ", " + percent
                    + " percent done. You can hide this and use "
                    + "the rest of the app; progress stays in "
                    + "the notification shade.";
            }
            if (!error.isEmpty()) return error;
            return result.isEmpty()
                ? title + " finished." : result;
        }
    }

    private static final List<Job> JOBS = new ArrayList<Job>();
    private static long nextId = 1;
    private static Context appContext;

    public static synchronized Job start(Context ctx, String title,
            CancelAction cancelAction) {
        appContext = ctx.getApplicationContext();
        Job job = new Job(nextId++, title, cancelAction);
        JOBS.add(job);
        while (JOBS.size() > 8) JOBS.remove(0);
        startService(ctx, job);
        notifyJob(ctx, job);
        return job;
    }

    public static synchronized Job latest() {
        return JOBS.isEmpty() ? null : JOBS.get(JOBS.size() - 1);
    }

    public static synchronized Job byId(long id) {
        for (Job job : JOBS) {
            if (job.id == id) return job;
        }
        return latest();
    }

    public static synchronized boolean anyRunning() {
        for (Job job : JOBS) {
            if (job.running) return true;
        }
        return false;
    }

    public static void progress(Context ctx, Job job, int percent) {
        if (job == null || !job.running) return;
        int value = Math.max(0, Math.min(100, percent));
        if (value == job.percent && value != 0) return;
        job.percent = value;
        notifyJob(ctx, job);
    }

    public static void finish(Context ctx, Job job, String result,
            Uri resultUri, String resultName, String resultMime) {
        if (job == null) return;
        job.running = false;
        job.percent = 100;
        job.result = result == null ? "" : result;
        job.resultUri = resultUri;
        job.resultName = resultName == null ? "" : resultName;
        job.resultMime = resultMime == null ? "" : resultMime;
        notifyJob(ctx, job);
        stopServiceIfIdle(ctx);
    }

    public static void fail(Context ctx, Job job, String error) {
        if (job == null) return;
        job.running = false;
        job.error = error == null || error.isEmpty()
            ? "Processing failed." : error;
        notifyJob(ctx, job);
        stopServiceIfIdle(ctx);
    }

    public static void cancel(Job job) {
        if (job == null || !job.running) return;
        job.cancelled = true;
        CancelAction action = job.cancelAction;
        if (action != null) {
            try { action.cancel(); } catch (Throwable ignored) {}
        }
    }

    public static void dismiss(Context ctx, Job job) {
        if (job != null && job.running) return;
        synchronized (JumboJobs.class) {
            if (job != null) JOBS.remove(job);
        }
        try {
            NotificationManager nm = (NotificationManager)
                ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(NOTIFICATION_ID);
        } catch (Throwable ignored) {}
    }

    private static void startService(Context ctx, Job job) {
        try {
            Intent intent = new Intent(ctx, ProcessingService.class);
            intent.putExtra(EXTRA_JOB_ID, job.id);
            if (Build.VERSION.SDK_INT >= 26) {
                ctx.startForegroundService(intent);
            } else {
                ctx.startService(intent);
            }
        } catch (Throwable ignored) {
            // The plain progress notification below still shows;
            // never crash an export over the service start.
        }
    }

    private static void stopServiceIfIdle(Context ctx) {
        if (anyRunning()) return;
        try {
            ctx.stopService(new Intent(ctx, ProcessingService.class));
        } catch (Throwable ignored) {}
    }

    private static Notification buildNotification(Context ctx,
            Job job) {
        NotificationManager nm = (NotificationManager)
            ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null && Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = new NotificationChannel(
                CHANNEL, "Media processing",
                NotificationManager.IMPORTANCE_LOW);
            channel.setDescription("Progress while BCW Jumbo "
                + "Media Editor exports audio or video.");
            nm.createNotificationChannel(channel);
        }
        Intent open = new Intent(ctx, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP
            | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        open.putExtra(EXTRA_JOB_ID, job.id);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent content = PendingIntent.getActivity(
            ctx, 4812, open, flags);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
            ? new Notification.Builder(ctx, CHANNEL)
            : new Notification.Builder(ctx);
        builder.setContentTitle("BCW Jumbo Media Editor")
            .setContentText(job.words())
            .setStyle(new Notification.BigTextStyle()
                .bigText(job.words()))
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentIntent(content)
            .setOngoing(job.running)
            .setAutoCancel(!job.running)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC);
        if (job.running) {
            builder.setProgress(100, job.percent, false);
            Intent cancel = new Intent(ctx, ProcessingService.class);
            cancel.setAction(ACTION_CANCEL);
            cancel.putExtra(EXTRA_JOB_ID, job.id);
            PendingIntent cancelPending = PendingIntent.getService(
                ctx, 4813, cancel, flags);
            builder.addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "Cancel processing", cancelPending);
        } else {
            builder.setProgress(0, 0, false);
        }
        return builder.build();
    }

    private static void notifyJob(Context ctx, Job job) {
        try {
            NotificationManager nm = (NotificationManager)
                ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.notify(NOTIFICATION_ID,
                    buildNotification(ctx, job));
            }
        } catch (Throwable ignored) {}
    }

    /**
     * Foreground service declared in both manifests as
     * .JumboJobs$ProcessingService with foregroundServiceType
     * dataSync|mediaProcessing. It holds no work itself; the
     * editor thread owns the export and this service only
     * keeps the process alive and shows the notification.
     */
    public static class ProcessingService extends Service {
        @Override
        public int onStartCommand(Intent intent, int flags,
                int startId) {
            try {
                if (intent != null
                        && ACTION_CANCEL.equals(intent.getAction())) {
                    long id = intent.getLongExtra(EXTRA_JOB_ID, -1);
                    Job job = byId(id);
                    cancel(job);
                    if (job != null && appContext != null) {
                        notifyJob(appContext, job);
                    }
                    return START_NOT_STICKY;
                }
                Job job = intent == null ? latest()
                    : byId(intent.getLongExtra(EXTRA_JOB_ID, -1));
                if (job == null || !job.running) {
                    stopSelf();
                    return START_NOT_STICKY;
                }
                Notification notification =
                    buildNotification(this, job);
                if (Build.VERSION.SDK_INT >= 35) {
                    startForeground(NOTIFICATION_ID, notification,
                        ServiceInfo
                            .FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING);
                } else if (Build.VERSION.SDK_INT >= 29) {
                    startForeground(NOTIFICATION_ID, notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
                } else {
                    startForeground(NOTIFICATION_ID, notification);
                }
            } catch (Throwable t) {
                try { stopSelf(); } catch (Throwable ignored) {}
                return START_NOT_STICKY;
            }
            // Not sticky: if the process dies the export dies
            // with it, so a restarted empty service would only
            // leave a stuck notification.
            return START_NOT_STICKY;
        }

        @Override
        public void onTimeout(int startId, int fgsType) {
            // Android 15 mediaProcessing/dataSync time limit:
            // cancel cleanly instead of being killed mid-file.
            Job job = latest();
            if (job != null && job.running) {
                cancel(job);
                fail(this, job, "Processing stopped because "
                    + "Android reached its background processing "
                    + "time limit. Please export again.");
            }
            stopSelf();
        }

        @Override
        public IBinder onBind(Intent intent) { return null; }
    }
}
