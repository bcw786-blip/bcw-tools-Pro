package __PACKAGE__;

import android.content.Context;
import android.content.SharedPreferences;
import com.google.android.gms.tasks.OnCompleteListener;
import com.google.android.gms.tasks.Task;
import com.google.firebase.FirebaseApp;
import com.google.firebase.FirebaseOptions;
import com.google.firebase.crashlytics.FirebaseCrashlytics;
import com.google.firebase.messaging.FirebaseMessaging;
import java.util.Map;
import org.json.JSONObject;

/**
 * Push registration with Firebase Messaging, dormant by design.
 *
 * The APK carries the Firebase Messaging library but NO Firebase
 * configuration and auto-init is off in the manifest
 * (firebase_messaging_auto_init_enabled=false,
 * firebase_messaging_installation_id_enabled=true). Nothing
 * contacts Firebase until the backend answers
 * GET /api/push/config?app=public|admin with enabled=true and
 * the public identifiers (projectId, apiKey, gcmSenderId,
 * applicationId). Only then is the config cached on the phone,
 * Firebase initialised by hand with those options, auto-init
 * switched on and FirebaseMessaging.register() called; the
 * Firebase Installation ID (FID) arrives in
 * PushService.onRegistered and is posted to the existing
 * register endpoint in its `token` field. On later process
 * starts BcwApplication re-initialises Firebase from the cached
 * config only, so an incoming message can be handled; with no
 * cached config it does nothing at all.
 *
 * Owner rule (2026-12-19): once push really works, periodic
 * checks stop. "Really works" means all of: config enabled,
 * Firebase initialised, an FID obtained, and the backend
 * accepted it (POST /api/push/register or
 * /api/admin/push/register {token: fid}) and answered
 * periodicChecksCanStop. Only then is the push-active flag set,
 * the periodic jobs are cancelled, and chat polling while a
 * screen is open slows to a safety interval. App-open checks
 * always stay (update check on launch, dashboard and chat fetch
 * on open/resume), push or no push. Config disabled, fetch or
 * registration failure all leave the flag off and the periodic
 * fallback running; registration retries on next boot, login,
 * or FID refresh.
 *
 * Crashlytics (owner order 2026-12-26) rides on this
 * same manual init: the Crashlytics and Sessions
 * components are eager in the default app, so the
 * FirebaseApp.initializeApp below also starts automatic
 * crash reporting to the owner's Firebase console --
 * cause/stack, app version, device and Android version,
 * with no member action and no notification to tap.
 * No name, phone, email, message or file content is
 * attached and no user ID is set. Collection is On by
 * default; the member can turn it Off in Settings,
 * Privacy (setCrashReports below). Until a config has
 * been fetched and cached (first run, before login, or
 * push config disabled on the backend) Firebase is not
 * initialised at all, so a crash in that window cannot
 * be reported; from the next process start after the
 * config is cached, BcwApplication initialises Firebase
 * in Application.onCreate and crashes are covered.
 *
 * Call sites: register(Context) on boot (MainActivity, boot
 * receiver) and on login (ApiClient.setToken with a real token);
 * unregister on logout (ApiClient.setToken clearing), which
 * posts /api/push/unregister or /api/admin/push/unregister
 * {token: fid} and unregisters from Firebase. Display,
 * grouping, channels and tap routing live in BcwNotifications /
 * MainActivity; PushService is a thin delegate to here.
 */
public final class PushClient {
    private PushClient() {}

public interface ChatPushHandler {
        boolean apply(Map<String, String> data);
    }
    private static ChatPushHandler chatPushHandler;
    public static void registerChatPush(ChatPushHandler h) {
        chatPushHandler = h;
    }
    public static void unregisterChatPush(ChatPushHandler h) {
        if (chatPushHandler == h) chatPushHandler = null;
    }
    private static boolean applyChatPush(Map<String, String> data) {
        try {
            return chatPushHandler != null
                && chatPushHandler.apply(data);
        } catch (Exception e) { return false; }
    }

    private static final String PREF_ACTIVE = "bcw_push_active";
    private static final String PREF_TOKEN = "bcw_push_token";
    // Cached public client config (identifiers, not secrets).
    private static final String PREF_CFG_PROJECT =
        "bcw_push_cfg_project_id";
    private static final String PREF_CFG_API_KEY =
        "bcw_push_cfg_api_key";
    private static final String PREF_CFG_SENDER =
        "bcw_push_cfg_gcm_sender_id";
    private static final String PREF_CFG_APP_ID =
        "bcw_push_cfg_application_id";

    private static String tokenPath(String action) {
        return (ApiClient.isAdmin() ? "/api/admin/push/" : "/api/push/")
            + action;
    }

    private static boolean registering;

    private static String[] cachedConfig(Context ctx) {
        SharedPreferences p = ApiClient.prefs(ctx);
        String[] cfg = new String[] {
            p.getString(PREF_CFG_PROJECT, ""),
            p.getString(PREF_CFG_API_KEY, ""),
            p.getString(PREF_CFG_SENDER, ""),
            p.getString(PREF_CFG_APP_ID, ""),
        };
        for (String v : cfg) {
            if (v == null || v.trim().isEmpty()) return null;
        }
        return cfg;
    }

    private static void cacheConfig(Context ctx, String[] cfg) {
        ApiClient.prefs(ctx).edit()
            .putString(PREF_CFG_PROJECT, cfg[0])
            .putString(PREF_CFG_API_KEY, cfg[1])
            .putString(PREF_CFG_SENDER, cfg[2])
            .putString(PREF_CFG_APP_ID, cfg[3])
            .apply();
    }

    private static void clearCachedConfig(Context ctx) {
        ApiClient.prefs(ctx).edit()
            .remove(PREF_CFG_PROJECT).remove(PREF_CFG_API_KEY)
            .remove(PREF_CFG_SENDER).remove(PREF_CFG_APP_ID)
            .apply();
    }

    /**
     * Initialise Firebase by hand from the cached config, if one
     * is cached. Called by BcwApplication on every process start
     * and by PushService before handling an intent. With no
     * cached config (push never enabled) this is a quiet no-op:
     * Firebase stays dormant. Never throws.
     */
    public static synchronized boolean initFromCache(Context ctx) {
        if (ctx == null) return false;
        try {
            if (!FirebaseApp.getApps(ctx).isEmpty()) return true;
            String[] cfg = cachedConfig(ctx);
            if (cfg == null) return false;
            return initWith(ctx, cfg);
        } catch (Throwable t) {
            return false;
        }
    }

    private static synchronized boolean initWith(Context ctx,
                                                 String[] cfg) {
        try {
            if (!FirebaseApp.getApps(ctx).isEmpty()) {
                // Already initialised in this process (a config
                // change applies from the next process start,
                // when BcwApplication reads the new cache).
                return true;
            }
            FirebaseOptions options = new FirebaseOptions.Builder()
                .setProjectId(cfg[0])
                .setApiKey(cfg[1])
                .setGcmSenderId(cfg[2])
                .setApplicationId(cfg[3])
                .build();
            FirebaseApp.initializeApp(
                ctx.getApplicationContext(), options);
            applyCrashReportsChoice(ctx);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    // Crash reports choice (Settings, Privacy): On by
    // default, member can turn Off. This saved choice is
    // the single source of truth; it is re-applied to
    // Crashlytics on every Firebase init and whenever
    // the member changes it.
    private static final String PREF_CRASH_REPORTS =
        "bcw_crash_reports";

    public static boolean crashReportsOn(Context ctx) {
        return ApiClient.prefs(ctx)
            .getBoolean(PREF_CRASH_REPORTS, true);
    }

    public static void setCrashReports(Context ctx,
                                       boolean on) {
        ApiClient.prefs(ctx).edit()
            .putBoolean(PREF_CRASH_REPORTS, on).apply();
        applyCrashReportsChoice(ctx);
        if (!on) {
            // Honour the opt-out for reports already
            // stored on this phone but not yet sent.
            try {
                if (firebaseInitialised(ctx)) {
                    FirebaseCrashlytics.getInstance()
                        .deleteUnsentReports();
                }
            } catch (Throwable ignored) {}
        }
    }

    private static void applyCrashReportsChoice(
            Context ctx) {
        // Never let Crashlytics setup break push or app
        // start; the manifest default (collection On)
        // stands if this fails.
        try {
            if (firebaseInitialised(ctx)) {
                FirebaseCrashlytics.getInstance()
                    .setCrashlyticsCollectionEnabled(
                        crashReportsOn(ctx));
            }
        } catch (Throwable ignored) {}
    }

    /** A complete client config is cached on this phone. */
    public static boolean isConfigured(Context ctx) {
        if (ctx == null) return false;
        try {
            return cachedConfig(ctx) != null;
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean firebaseInitialised(Context ctx) {
        try {
            return !FirebaseApp.getApps(ctx).isEmpty();
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * The status flag everything else reads: config cached,
     * Firebase initialised in this process, this phone's FID was
     * accepted by the backend, and the user is still logged in.
     * Periodic jobs and fast chat polling stand down only while
     * this is true.
     */
    public static boolean isPushActive(Context ctx) {
        if (ctx == null) return false;
        if (ApiClient.token(ctx).isEmpty()) return false;
        if (!ApiClient.prefs(ctx).getBoolean(PREF_ACTIVE, false)) {
            return false;
        }
        if (ApiClient.pref(ctx, PREF_TOKEN).isEmpty()) return false;
        return isConfigured(ctx) && firebaseInitialised(ctx);
    }

    /**
     * Chat polling interval while the screen is open: normal
     * speed without push; a slow safety poll with push (new
     * messages arrive by push, the poll only heals a missed one
     * and refreshes presence). Fetch on open/resume is unchanged
     * either way.
     */
    public static long chatPollIntervalMs(Context ctx,
                                          long normalMs) {
        return pollIntervalMs(isPushActive(ctx), normalMs);
    }

    static long pollIntervalMs(boolean pushActive, long normalMs) {
        if (!pushActive) return normalMs;
        // Push payload is primary; one catch-up fetch only if
        // nothing arrived for 90 seconds.
        return 90000L;
    }

    private static void standDownToPeriodic(Context ctx) {
        ApiClient.prefs(ctx).edit()
            .putBoolean(PREF_ACTIVE, false).apply();
        AdminNotify.schedule(ctx);
        UpdateNotify.schedule(ctx);
    }

    /**
     * Register this phone for push. Safe to call on every boot
     * and login: no login, push not enabled on the server, or
     * any failure all leave the periodic fallback running
     * untouched. The config fetch runs off the calling thread.
     */
    public static void register(final Context ctx) {
        if (ctx == null || ApiClient.token(ctx).isEmpty()) return;
        synchronized (PushClient.class) {
            if (registering) return;
            registering = true;
        }
        final Context app = ctx.getApplicationContext();
        new Thread(new Runnable() {
            public void run() {
                try {
                    registerBlocking(app);
                } catch (Throwable t) {
                    /* never let push setup break boot or login */
                    try { standDownToPeriodic(app); }
                    catch (Throwable ignored) {}
                } finally {
                    synchronized (PushClient.class) {
                        registering = false;
                    }
                }
            }
        }, "bcw-push-config").start();
    }

    private static void registerBlocking(final Context ctx) {
        JSONObject config = null;
        try {
            config = ApiClient.request(ctx, "GET",
                "/api/push/config?app=" + ApiClient.APP_KIND,
                null, true);
        } catch (Exception e) {
            // Offline / backend unreachable: fall through to the
            // cached config if there is one; the FID post below
            // will fail too and keep the periodic fallback on.
            config = null;
        }
        String[] cfg = null;
        if (config != null) {
            if (!config.optBoolean("enabled", false)) {
                // Push is off on the server: stay dormant, drop
                // any stale cache and stop Firebase auto-init.
                clearCachedConfig(ctx);
                disableFirebase(ctx);
                standDownToPeriodic(ctx);
                return;
            }
            cfg = new String[] {
                ApiClient.s(config, "projectId"),
                ApiClient.s(config, "apiKey"),
                ApiClient.s(config, "gcmSenderId"),
                ApiClient.s(config, "applicationId"),
            };
            for (String v : cfg) {
                if (v.trim().isEmpty()) cfg = null;
            }
            if (cfg == null) {
                standDownToPeriodic(ctx);
                return;
            }
            cacheConfig(ctx, cfg);
        } else {
            cfg = cachedConfig(ctx);
            if (cfg == null) {
                // Never enabled and cannot ask: dormant.
                standDownToPeriodic(ctx);
                return;
            }
        }
        if (!initWith(ctx, cfg)) {
            standDownToPeriodic(ctx);
            return;
        }
        try {
            FirebaseMessaging messaging =
                FirebaseMessaging.getInstance();
            messaging.setAutoInitEnabled(true);
            messaging.register()
                .addOnCompleteListener(new OnCompleteListener<Void>() {
                    public void onComplete(Task<Void> task) {
                        if (task.isSuccessful()) {
                            // The FID itself arrives in
                            // PushService.onRegistered. If this
                            // phone already has one stored (repeat
                            // boot/login), re-post it so backend
                            // acceptance is re-checked even if
                            // onRegistered does not fire again.
                            String fid = ApiClient.pref(
                                ctx, PREF_TOKEN);
                            if (!fid.isEmpty()) {
                                onRegistered(ctx, fid);
                            }
                        } else {
                            standDownToPeriodic(ctx);
                        }
                    }
                });
        } catch (Throwable t) {
            standDownToPeriodic(ctx);
        }
    }

    /** FID from PushService.onRegistered (or a stored repeat). */
    public static void onRegistered(Context ctx, String fid) {
        onNewToken(ctx, fid);
    }

    /**
     * New/refreshed FID. Posted to the existing register
     * endpoint in its `token` field; the push-active flag (and
     * periodic stand-down) follows the backend's answer only.
     */
    public static void onNewToken(final Context ctx,
                                  final String token) {
        if (ctx == null || token == null || token.trim().isEmpty()) {
            return;
        }
        if (ApiClient.token(ctx).isEmpty()) return;
        final String clean = token.trim();
        new Thread(new Runnable() {
            public void run() {
                try {
                    JSONObject result = ApiClient.request(ctx, "POST",
                        tokenPath("register"),
                        ApiClient.body("token", clean,
                            "app", ApiClient.APP_KIND,
                            "appVersion",
                            ApiClient.VERSION_NAME), true);
                    ApiClient.putPref(ctx, PREF_TOKEN, clean);
                    JSONObject push = ApiClient.obj(result, "push");
                    boolean canStop = push.optBoolean(
                        "periodicChecksCanStop", false);
                    ApiClient.prefs(ctx).edit()
                        .putBoolean(PREF_ACTIVE, canStop).apply();
                    if (canStop) {
                        // Server confirms FCM is configured and
                        // this device is registered: periodic
                        // checks stand down. App-open safety
                        // checks keep running.
                        AdminNotify.cancelPeriodic(ctx);
                        UpdateNotify.cancelPeriodic(ctx);
                    } else {
                        AdminNotify.schedule(ctx);
                        UpdateNotify.schedule(ctx);
                    }
                } catch (Exception e) {
                    // Backend not ready / offline: flag stays off,
                    // periodic fallback stays scheduled.
                    standDownToPeriodic(ctx);
                }
            }
        }, "bcw-push-register").start();
    }

    /**
     * Firebase says this FID is unregistered. If it is the one
     * stored here, push is no longer active on this phone and
     * the periodic fallback resumes; the next boot/login
     * register() re-registers. No immediate re-register here,
     * so an unregister/register loop cannot form.
     */
    public static void onUnregistered(Context ctx, String fid) {
        if (ctx == null || fid == null) return;
        if (!fid.trim().equals(ApiClient.pref(ctx, PREF_TOKEN))) {
            return;
        }
        ApiClient.putPref(ctx, PREF_TOKEN, "");
        standDownToPeriodic(ctx);
    }

    private static void disableFirebase(Context ctx) {
        try {
            if (firebaseInitialised(ctx)) {
                FirebaseMessaging messaging =
                    FirebaseMessaging.getInstance();
                messaging.setAutoInitEnabled(false);
                messaging.unregister();
            }
        } catch (Throwable ignored) {}
    }

    /**
     * Unregister on logout. authToken is the session token being
     * cleared (captured before ApiClient drops it), so the
     * backend call still authenticates. Local state clears at
     * once, Firebase is unregistered and auto-init switched off;
     * the network call is best-effort in the background. The
     * cached public config stays, so the next login can
     * re-register without waiting for a fresh fetch to succeed.
     */
    public static void unregister(final Context ctx,
                                  final String authToken) {
        if (ctx == null) return;
        FriendPresence.clear();
        final String pushToken = ApiClient.pref(ctx, PREF_TOKEN);
        ApiClient.prefs(ctx).edit()
            .putBoolean(PREF_ACTIVE, false).apply();
        ApiClient.putPref(ctx, PREF_TOKEN, "");
        disableFirebase(ctx);
        // Update notifications need no login: with push gone the
        // periodic update check resumes. Admin alerts reschedule
        // on next admin login (they need an admin token).
        UpdateNotify.schedule(ctx);
        if (pushToken.isEmpty() || authToken == null
                || authToken.isEmpty()) {
            return;
        }
        new Thread(new Runnable() {
            public void run() {
                JSONObject body = ApiClient.body("token", pushToken,
                    "app", ApiClient.APP_KIND);
                try {
                    ApiClient.requestWithToken(ctx, "POST",
                        tokenPath("unregister"), body, authToken);
                } catch (Exception ignored) {}
            }
        }, "bcw-push-unregister").start();
    }

    // Deleted-message tombstones (owner order 2026-12-24):
    // ids only, never message text, capped. A deletion push
    // can arrive before the original message push; the late
    // original must then stay out of the shade.
    private static final String PREF_DELETED_IDS =
        "bcw_deleted_message_ids";
    private static void rememberDeleted(Context ctx, String id) {
        if (id == null || id.isEmpty()) return;
        String saved = ApiClient.pref(ctx, PREF_DELETED_IDS);
        java.util.List<String> ids =
            new java.util.ArrayList<String>();
        if (!saved.isEmpty()) {
            for (String v : saved.split(",")) {
                if (!v.isEmpty() && !v.equals(id)) ids.add(v);
            }
        }
        ids.add(id);
        while (ids.size() > 200) ids.remove(0);
        StringBuilder sb = new StringBuilder();
        for (String v : ids) {
            if (sb.length() > 0) sb.append(",");
            sb.append(v);
        }
        ApiClient.putPref(ctx, PREF_DELETED_IDS, sb.toString());
    }
    private static boolean wasDeleted(Context ctx, String id) {
        if (id == null || id.isEmpty()) return false;
        String saved = ApiClient.pref(ctx, PREF_DELETED_IDS);
        if (saved.isEmpty()) return false;
        for (String v : saved.split(",")) {
            if (id.equals(v)) return true;
        }
        return false;
    }
    private static void rememberCleared(Context ctx, String scope) {
        ApiClient.prefs(ctx).edit().putLong(
            "bcw_cleared_" + scope, System.currentTimeMillis())
            .apply();
    }
    private static boolean clearedBefore(Context ctx, String scope,
            long whenMillis) {
        long cleared = ApiClient.prefs(ctx).getLong(
            "bcw_cleared_" + scope, 0);
        return cleared > 0 && whenMillis > 0
            && whenMillis <= cleared;
    }

    /**
     * Display one incoming push data payload. Called by
     * PushService.onMessageReceived; keys accepted:
     * type, section, chat/chatId/threadId/userId, title,
     * body/text/message, sender/name, conversation.
     */
    public static void handlePushData(Context ctx,
                                      Map<String, String> data) {
        if (ctx == null || data == null) return;
        String type = first(data, "type", "kind");
        String section = first(data, "section", "target");
        String chat = first(data, "chat", "chatId", "threadId",
            "userId");
        String group = first(data, "group");
        if (chat.isEmpty() && group.startsWith("admin-thread:")) {
            chat = group.substring("admin-thread:".length());
        }
        if (chat.isEmpty() && section.startsWith("admin-chat:")) {
            chat = section.substring("admin-chat:".length());
        }
        String title = first(data, "title", "conversation");
        String body = first(data, "body", "text", "message");
        String sender = first(data, "sender", "name");
        long when = System.currentTimeMillis();
        String sentAt = first(data, "sentAt", "createdAt");
        long parsed = Presence.parseTime(sentAt);
        if (parsed > 0) when = parsed;

        String messageId = first(data, "messageId");
        // Waiting-user alerts belong only to the Owner and
        // Admins with the approveUsers Right, and only while
        // Manual account approval is On (owner order
        // 2026-12-25). The server sends them the same way;
        // this drop also covers a Right taken away, or
        // approval turned Off, after the push was queued.
        if (ApiClient.isAdmin()
                && ("waiting-users".equals(section)
                    || type.contains("waiting"))
                && !(ApiClient.can(ctx, "approveUsers")
                    && FeatureStates.manualApprovalOn(ctx))) {
            return;
        }
        if ("message_deleted".equals(type)
                || "delete_notification".equals(
                    first(data, "action"))) {
            String scope = first(data, "scope");
            boolean clearAll = "1".equals(first(data, "clearAll"));
            rememberDeleted(ctx, messageId);
            if (clearAll) rememberCleared(ctx, scope);
            BcwNotifications.removeDeletedMessage(ctx, scope,
                messageId, first(data, "conversationId"), clearAll);
            // An open chat screen refreshes itself too.
            applyChatPush(data);
            return;
        }
        if ("friend_presence".equals(type)) {
            // Silent: spoken by the member's own screen reader
            // while the app is in front, dropped otherwise.
            // Never a shade notification (owner 2026-12-24).
            FriendPresence.onPush(ctx,
                first(data, "senderId", "conversationId"),
                sender, "online".equals(
                    first(data, "presenceState")));
            return;
        }
        if (wasDeleted(ctx, messageId)) return;
        String scope = "public_chat".equals(type) ? "public_chat"
            : "personal_message".equals(type) ? "personal"
            : type.startsWith("admin_") ? "admin_thread" : "";
        if (!scope.isEmpty() && clearedBefore(ctx, scope, when)) {
            return;
        }
        if (applyChatPush(data)) return;
        if ("personal_message".equals(type)
                || "friend_request".equals(type)
                || "friend_accepted".equals(type)) {
            if (!ApiClient.prefs(ctx).getBoolean(
                    "bcw_personal_notifications", true)) {
                return;
            }
        }
        if ("personal_message".equals(type)) {
            String other = first(data, "conversationId", "senderId");
            BcwNotifications.showPersonalMessage(ctx, other,
                sender.isEmpty() ? "Member" : sender, body, when,
                messageId);
            return;
        }
        if ("friend_request".equals(type)
                || "friend_accepted".equals(type)) {
            BcwNotifications.showSimple(ctx,
                BcwNotifications.CHANNEL_PERSONAL_MESSAGES,
                BcwNotifications.notificationId(
                    "personal-friends/" + first(data, "senderId")),
                "Personal messages", body, "personal-friends",
                first(data, "senderId"));
            return;
        }
        if (type.startsWith("poll_")) {
            BcwNotifications.showPoll(ctx,
                first(data, "pollEvent").isEmpty()
                    ? type.substring("poll_".length())
                        .replace("created", "created")
                    : first(data, "pollEvent"),
                title, body, first(data, "pollId"));
            return;
        }
        if (type.contains("public") && type.contains("chat")) {
            BcwNotifications.showPublicChatMessage(ctx,
                sender.isEmpty() ? "Member" : sender, body, when,
                messageId);
            return;
        }
        if (type.contains("admin") && (type.contains("message")
                || type.contains("thread") || type.contains("reply")
                || type.contains("chat"))) {
            if (ApiClient.isAdmin()) {
                // Title is the place, sender is the name:
                // each once (owner 2026-12-21), never the
                // member's name as both title and sender.
                BcwNotifications.showAdminMessage(ctx,
                    chat.isEmpty() ? "admin" : chat,
                    "Message Admin team",
                    sender, body, "chat-thread", chat, when,
                    messageId);
            } else {
                BcwNotifications.showAdminMessage(ctx, "admin-team",
                    "Message Admin team",
                    sender.isEmpty() ? "Admin team" : sender, body,
                    "admin-thread", "admin-team", when, messageId);
            }
            return;
        }
        if ("cricket".equals(type)
                || "cricket".equals(section)) {
            // Live screen showing: refresh silently, no shade
            // notification. Otherwise show one grouped notice;
            // tapping opens the match (section cricket, chat id).
            if (!ApiClient.isAdmin() && Cricket.onPush(chat, data)) {
                return;
            }
            BcwNotifications.showSimple(ctx,
                BcwNotifications.CHANNEL_GENERAL,
                BcwNotifications.notificationId(
                    "cricket/" + chat),
                title.isEmpty() ? "Live Cricket Matches" : title,
                body, "cricket", chat);
            return;
        }
        if ("live-studio-guests".equals(section)) {
            // Tapping opens the simple guest screen (section
            // live-studio-guests), even while Live Studio is
            // Hidden for ordinary members.
            BcwNotifications.showSimple(ctx,
                BcwNotifications.CHANNEL_GENERAL,
                BcwNotifications.notificationId(
                    "live-studio-guests"),
                title.isEmpty()
                    ? "Live Studio guest invitation" : title,
                body, "live-studio-guests", "");
            return;
        }
        if (type.contains("update")) {
            BcwNotifications.showSimple(ctx,
                BcwNotifications.CHANNEL_UPDATES, 4712,
                title.isEmpty()
                    ? (ApiClient.isAdmin() ? "BCW Admin"
                        : "BCW Tools Pro") + " update available"
                    : title,
                body.isEmpty() ? "Open app to update" : body,
                "update", "");
            return;
        }
        // A message report opens the reporter's own thread
        // directly (its target is admin-chat:<user id>), never
        // the section list (owner fault 2026-12-29). This must
        // come before the generic admin-alert branch below,
        // which used the raw target as a section name that no
        // screen answers to.
        if (ApiClient.isAdmin()
                && "message_report".equals(type)
                && !chat.isEmpty()) {
            String reportText = body.isEmpty() ? title
                : title.isEmpty() || body.startsWith(title)
                    ? body : title + ": " + body;
            BcwNotifications.showAdminAlert(ctx,
                BcwNotifications.notificationId(
                    "message-report/" + chat),
                "chat-thread", chat, reportText);
            return;
        }
        if (ApiClient.isAdmin() && (type.contains("alert")
                || type.contains("waiting")
                || type.contains("approval")
                || type.contains("report")
                || type.contains("submission"))) {
            // Same stable id per section: a repeated Save
            // updates the same pending notification instead of
            // stacking a new one (owner 2026-12-24).
            String alertText = body.isEmpty() ? title
                : title.isEmpty() || body.startsWith(title)
                    ? body : title + ": " + body;
            BcwNotifications.showAdminAlert(ctx,
                BcwNotifications.notificationId(
                    "admin-alert/" + section),
                section.isEmpty() ? "chat" : section,
                alertText);
            return;
        }
        BcwNotifications.showSimple(ctx,
            BcwNotifications.CHANNEL_GENERAL,
            BcwNotifications.notificationId(
                "general/" + section + "/" + chat + "/" + title),
            title.isEmpty()
                ? (ApiClient.isAdmin() ? "BCW Admin"
                    : "BCW Tools Pro")
                : title,
            body, section, chat);
    }

    private static String first(Map<String, String> data,
                                String... keys) {
        for (String key : keys) {
            String value = data.get(key);
            if (value != null && !value.trim().isEmpty()) {
                return value.trim();
            }
        }
        return "";
    }

}
