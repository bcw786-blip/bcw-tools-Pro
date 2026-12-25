package __PACKAGE__;

import android.os.Handler;
import android.os.Looper;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import org.json.JSONObject;

/**
 * WhatsApp-style presence text, shared by both apps: "Online",
 * "Last seen today at 3:11 pm", "Last seen yesterday at 9:02 am",
 * "Last seen 17 Dec 2026 at 3:11 pm" (phone's own time zone, like
 * WhatsApp; word before the time and am/pm always, so digits never
 * run together for a screen reader).
 *
 * Backend shape is not final, so every reader here accepts both:
 *   "presence": {"online": true, "lastSeenAt": "2026-12-19T...Z"}
 *   "online": true, "lastSeenAt": "2026-12-19T...Z"   (flattened)
 * and also looks inside a nested sender/author/user/identity/
 * profile object when the outer object carries no presence itself
 * (chat messages, admin-team identity). Aliases lastSeen /
 * lastActiveAt are accepted for the time. Values may be boolean,
 * "true"/"online" strings, 1/0, ISO text, or epoch seconds/millis.
 *
 * Absence means "do not show": when the member's privacy choice
 * (everyone / admins / nobody) hides presence, the backend simply
 * omits it and every label here stays empty. This class never
 * invents "hidden" text, so a hidden member looks exactly like a
 * member the backend sent no presence for.
 */
public final class Presence {
    private Presence() {}

    public static final String EVERYONE = "everyone";
    public static final String ADMINS = "admins";
    public static final String NOBODY = "nobody";

    /** Normalise a presenceVisibility value; default everyone. */
    public static String normalizeVisibility(String value) {
        if (value == null) return EVERYONE;
        String v = value.trim().toLowerCase(Locale.ENGLISH);
        if (v.equals(ADMINS) || v.equals("admin")
                || v.equals("admin_team") || v.equals("admin-team")) {
            return ADMINS;
        }
        if (v.equals(NOBODY) || v.equals("none")
                || v.equals("no_one") || v.equals("no-one")
                || v.equals("private")) {
            return NOBODY;
        }
        return EVERYONE;
    }

    /** "Everyone" / "Admin team only" / "Nobody". */
    public static String visibilityLabel(String value) {
        String v = normalizeVisibility(value);
        if (ADMINS.equals(v)) return "Admin team only";
        if (NOBODY.equals(v)) return "Nobody";
        return "Everyone";
    }

    /**
     * The member's presenceVisibility wherever the backend put it:
     * profile.presenceVisibility, presence.visibility, or
     * visibility.presence. "" when absent.
     */
    public static String visibilityOf(JSONObject obj) {
        if (obj == null) return "";
        String v = ApiClient.s(obj, "presenceVisibility");
        if (!v.isEmpty()) return normalizeVisibility(v);
        JSONObject presence = obj.optJSONObject("presence");
        if (presence != null) {
            v = ApiClient.s(presence, "visibility");
            if (!v.isEmpty()) return normalizeVisibility(v);
        }
        JSONObject vis = obj.optJSONObject("visibility");
        if (vis != null) {
            v = ApiClient.s(vis, "presence");
            if (!v.isEmpty()) return normalizeVisibility(v);
        }
        return "";
    }

    /**
     * Public-chat notification choice wherever the backend put it:
     * publicChatNotifications, or notifications.publicChat.
     * null when absent (caller keeps its default, on).
     */
    public static Boolean publicChatNotificationsOf(JSONObject obj) {
        if (obj == null) return null;
        Boolean b = boolValue(obj, "publicChatNotifications");
        if (b != null) return b;
        JSONObject n = obj.optJSONObject("notifications");
        if (n != null) {
            b = boolValue(n, "publicChat");
            if (b != null) return b;
            b = boolValue(n, "publicChatNotifications");
            if (b != null) return b;
        }
        return null;
    }

    /** True when this object carries any presence information. */
    public static boolean has(JSONObject obj) {
        return onlineOf(obj) != null || lastSeenMillis(obj) > 0;
    }

    /** Boolean online state, or null when the backend sent none. */
    public static Boolean onlineOf(JSONObject obj) {
        if (obj == null) return null;
        JSONObject presence = obj.optJSONObject("presence");
        if (presence != null) {
            Boolean b = boolValue(presence, "online");
            if (b != null) return b;
            b = boolValue(presence, "isOnline");
            if (b != null) return b;
        }
        Boolean b = boolValue(obj, "online");
        if (b != null) return b;
        b = boolValue(obj, "isOnline");
        if (b != null) return b;
        // Nested person object (message sender, linked identity...).
        String[] nested = {"sender", "author", "user", "identity",
            "member", "profile"};
        for (String key : nested) {
            JSONObject inner = obj.optJSONObject(key);
            if (inner != null && inner != obj) {
                b = onlineOf(inner);
                if (b != null) return b;
            }
        }
        return null;
    }

    /** Last-seen time in epoch millis, or 0 when none was sent. */
    public static long lastSeenMillis(JSONObject obj) {
        if (obj == null) return 0;
        JSONObject presence = obj.optJSONObject("presence");
        long t = presence == null ? 0 : timeValue(presence);
        if (t > 0) return t;
        t = timeValue(obj);
        if (t > 0) return t;
        String[] nested = {"sender", "author", "user", "identity",
            "member", "profile"};
        for (String key : nested) {
            JSONObject inner = obj.optJSONObject(key);
            if (inner != null && inner != obj) {
                t = lastSeenMillis(inner);
                if (t > 0) return t;
            }
        }
        return 0;
    }

    private static long timeValue(JSONObject obj) {
        String[] keys = {"lastSeenAt", "lastSeen", "lastActiveAt",
            "lastActive"};
        for (String key : keys) {
            if (!obj.has(key) || obj.isNull(key)) continue;
            long t = parseTime(obj.opt(key));
            if (t > 0) return t;
        }
        return 0;
    }

    /** ISO text or epoch seconds/millis -> epoch millis, else 0. */
    static long parseTime(Object raw) {
        if (raw == null || raw == JSONObject.NULL) return 0;
        if (raw instanceof Number) {
            long n = ((Number) raw).longValue();
            if (n <= 0) return 0;
            // Seconds are ~1.7e9, millis ~1.7e12.
            return n < 100000000000L ? n * 1000L : n;
        }
        String text = String.valueOf(raw).trim();
        if (text.isEmpty() || "null".equals(text)) return 0;
        try {
            long n = Long.parseLong(text);
            return n < 100000000000L ? n * 1000L : n;
        } catch (NumberFormatException ignored) {}
        String[] patterns = {
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd'T'HH:mm:ss.SSSXXX", "yyyy-MM-dd'T'HH:mm:ssXXX",
            "yyyy-MM-dd'T'HH:mm:ss.SSS", "yyyy-MM-dd'T'HH:mm:ss",
            "yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd",
        };
        for (String p : patterns) {
            try {
                SimpleDateFormat f =
                    new SimpleDateFormat(p, Locale.ENGLISH);
                f.setLenient(false);
                if (p.endsWith("'Z'")) {
                    f.setTimeZone(TimeZone.getTimeZone("UTC"));
                }
                Date d = f.parse(text);
                if (d != null) return d.getTime();
            } catch (Exception ignored) {}
        }
        return 0;
    }

    private static Boolean boolValue(JSONObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.isNull(key)) {
            return null;
        }
        Object raw = obj.opt(key);
        if (raw instanceof Boolean) return (Boolean) raw;
        if (raw instanceof Number) {
            return Boolean.valueOf(((Number) raw).intValue() != 0);
        }
        String text = String.valueOf(raw).trim()
            .toLowerCase(Locale.ENGLISH);
        if (text.equals("true") || text.equals("online")
                || text.equals("yes") || text.equals("1")
                || text.equals("on")) {
            return Boolean.TRUE;
        }
        if (text.equals("false") || text.equals("offline")
                || text.equals("no") || text.equals("0")
                || text.equals("off")) {
            return Boolean.FALSE;
        }
        return null;
    }

    /** "Online" / "Last seen ..." / "" (nothing sent / hidden). */
    public static String label(JSONObject obj) {
        return label(obj, System.currentTimeMillis(),
            TimeZone.getDefault());
    }

    static String label(JSONObject obj, long nowMillis,
                        TimeZone zone) {
        Boolean online = onlineOf(obj);
        if (online != null && online.booleanValue()) return "Online";
        long seen = lastSeenMillis(obj);
        if (seen <= 0) return "";
        return lastSeenLabel(seen, nowMillis, zone);
    }

    static String lastSeenLabel(long seenMillis, long nowMillis,
                                TimeZone zone) {
        Calendar seenCal = Calendar.getInstance(zone);
        seenCal.setTimeInMillis(seenMillis);
        Calendar nowCal = Calendar.getInstance(zone);
        nowCal.setTimeInMillis(nowMillis);
        SimpleDateFormat time =
            new SimpleDateFormat("h:mm a", Locale.ENGLISH);
        time.setTimeZone(zone);
        String at = time.format(new Date(seenMillis))
            .replace("AM", "am").replace("PM", "pm");
        if (sameDay(seenCal, nowCal)) {
            return "Last seen today at " + at;
        }
        Calendar yesterday = (Calendar) nowCal.clone();
        yesterday.add(Calendar.DAY_OF_YEAR, -1);
        if (sameDay(seenCal, yesterday)) {
            return "Last seen yesterday at " + at;
        }
        SimpleDateFormat date =
            new SimpleDateFormat("d MMM yyyy", Locale.ENGLISH);
        date.setTimeZone(zone);
        return "Last seen " + date.format(new Date(seenMillis))
            + " at " + at;
    }

    private static boolean sameDay(Calendar a, Calendar b) {
        return a.get(Calendar.YEAR) == b.get(Calendar.YEAR)
            && a.get(Calendar.DAY_OF_YEAR)
                == b.get(Calendar.DAY_OF_YEAR);
    }

    /** ", Online" / ", Last seen ..." / "" for one-swipe rows. */
    public static String suffix(JSONObject obj) {
        String label = label(obj);
        return label.isEmpty() ? "" : ", " + label;
    }

    /** "Name, Online" / "Name, Last seen ..." / plain "Name". */
    public static String withName(String name, JSONObject obj) {
        String who = name == null || name.trim().isEmpty()
            ? "Member" : name.trim();
        return who + suffix(obj);
    }

    // ---------- own presence reporting ----------
    // WhatsApp-style (owner order 2026-12-22): app in the
    // foreground with internet = Online, however long the
    // person stays silent; leaving the app = offline with
    // Last seen at once. Wired from MainActivity onStart /
    // onStop only, never onPause / onResume, so a dialog
    // over the app does not flicker the person offline.
    // One
    // request on opening, one on leaving, and a quiet
    // heartbeat every 10 minutes while in front, well
    // inside the server's roughly 12-minute fallback for a
    // phone that suddenly loses internet or switches off.
    // The heartbeat always sends: skipping it because
    // another request happened a few minutes earlier could
    // stretch the gap past that fallback and show the
    // person offline while the app is still open. Six
    // small requests an hour is the whole cost.
    // Fire and forget throughout: no announcements, no
    // retry loops. Logged out = nothing is sent.
    private static boolean foregroundActive;
    private static Handler heartbeatHandler;
    private static Runnable heartbeat;
    // Latest foreground activity, so the heartbeat never
    // keeps a finished/recreated activity alive or sends
    // through it after the member returns in a new one.
    private static MainActivity foregroundAct;

    public static void onAppForeground(
            final MainActivity act) {
        // Owner order 2026-12-25: returning to the app must
        // show Online promptly. The old early return when
        // foregroundActive was still true (a missed onStop,
        // activity recreation) sent nothing at all, so the
        // server kept the member offline until Close all.
        // Always report online on a foreground return and
        // re-arm exactly one heartbeat; no polling added.
        foregroundActive = true;
        foregroundAct = act;
        send(act, "online");
        if (heartbeatHandler == null) {
            heartbeatHandler =
                new Handler(Looper.getMainLooper());
        }
        if (heartbeat != null) {
            heartbeatHandler.removeCallbacks(heartbeat);
        }
        heartbeat = new Runnable() {
            public void run() {
                if (!foregroundActive) return;
                MainActivity current = foregroundAct;
                if (current != null && !current.isFinishing()) {
                    send(current, "online");
                }
                heartbeatHandler.postDelayed(this,
                    10L * 60L * 1000L);
            }
        };
        heartbeatHandler.postDelayed(heartbeat,
            10L * 60L * 1000L);
    }

    public static void onAppBackground(MainActivity act) {
        if (!foregroundActive) return;
        foregroundActive = false;
        foregroundAct = null;
        if (heartbeatHandler != null && heartbeat != null) {
            heartbeatHandler.removeCallbacks(heartbeat);
        }
        heartbeat = null;
        send(act, "offline");
    }

    private static void send(MainActivity act, String state) {
        if (act == null || ApiClient.token(act).isEmpty()) {
            return;
        }
        ApiClient.post(act,
            ApiClient.isAdmin()
                ? "/api/admin/presence" : "/api/presence",
            ApiClient.body("state", state),
            new ApiClient.Callback() {
                public void onOk(JSONObject data) {}
                public void onError(ApiClient.ApiException e) {}
            });
    }
}
