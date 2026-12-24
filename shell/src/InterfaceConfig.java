package __PACKAGE__;

import android.content.Context;
import org.json.JSONObject;

/**
 * Safe remote interface configuration (Extra controls, owner
 * order 2026-12-21). The server sends only fixed choices and
 * plain text -- never code. The last received copy is cached in
 * preferences, so after the phone connects once the new
 * interface replaces the old one and stays while offline.
 * Every getter whitelists its value again on the phone, so a
 * damaged or unexpected cached value falls back to the default
 * interface instead of breaking a screen.
 */
public final class InterfaceConfig {
    private InterfaceConfig() {}

    private static final String PREF = "bcw_extra_controls";
    // Parsed once and reused (owner phone test 2026-12-22: Home
    // took time to appear; re-parsing this JSON on every getter,
    // per button, was part of the delay).
    private static String memoRaw;
    private static JSONObject memo;

    /** Cache a fresh copy; returns true when it changed.
     *  Compared value by value, not as raw JSON text: key
     *  order or number formatting in the copy must never
     *  count as a change and rebuild Home under the member. */
    public static boolean cache(Context act, JSONObject controls) {
        if (controls == null || controls.length() == 0) return false;
        JSONObject before = cached(act);
        boolean same = before.length() == controls.length();
        if (same) {
            java.util.Iterator<String> keys = controls.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                if (!before.has(key)
                        || !String.valueOf(before.opt(key)).equals(
                            String.valueOf(controls.opt(key)))) {
                    same = false;
                    break;
                }
            }
        }
        if (same) return false;
        ApiClient.putPref(act, PREF, controls.toString());
        memoRaw = null; memo = null;
        return true;
    }

    private static JSONObject cached(Context act) {
        String raw = ApiClient.pref(act, PREF);
        if (raw == null) raw = "";
        if (memo != null && raw.equals(memoRaw)) return memo;
        JSONObject parsed;
        if (raw.isEmpty()) parsed = new JSONObject();
        else {
            try { parsed = new JSONObject(raw); }
            catch (Exception e) { parsed = new JSONObject(); }
        }
        memoRaw = raw; memo = parsed;
        return parsed;
    }

    private static String choice(Context act, String key,
                                 String fallback, String... allowed) {
        String value = ApiClient.s(cached(act), key);
        for (String option : allowed) {
            if (option.equals(value)) return value;
        }
        return fallback;
    }

    private static String text(Context act, String key, int max) {
        String value = ApiClient.s(cached(act), key).trim();
        if (value.length() > max) value = value.substring(0, max);
        return value;
    }

    private static boolean bool(Context act, String key,
                                boolean fallback) {
        JSONObject c = cached(act);
        return c.has(key) ? c.optBoolean(key, fallback) : fallback;
    }

    public static String homeSectionOrder(Context act) {
        return choice(act, "homeSectionOrder", "default",
            "default", "chatFirst", "toolsFirst",
            "communityFirst", "videosFirst");
    }
    public static String announcementPosition(Context act) {
        return choice(act, "announcementPosition", "top",
            "top", "afterProfile", "afterJoin");
    }
    public static String homeWelcomeText(Context act) {
        return text(act, "homeWelcomeText", 160);
    }
    public static String homeWelcomeTextUr(Context act) {
        return text(act, "homeWelcomeTextUr", 160);
    }
    public static String joinHeadingText(Context act) {
        return text(act, "joinHeadingText", 80);
    }
    public static String toolsButtonText(Context act) {
        return text(act, "toolsButtonText", 60);
    }
    public static String communityHeadingText(Context act) {
        return text(act, "communityHeadingText", 80);
    }
    public static String interfaceAccent(Context act) {
        return choice(act, "interfaceAccent", "default",
            "default", "green", "blue", "purple", "orange");
    }
    public static String buttonCorners(Context act) {
        return choice(act, "buttonCorners", "rounded",
            "rounded", "square", "pill");
    }
    public static String buttonDensity(Context act) {
        return choice(act, "buttonDensity", "comfortable",
            "comfortable", "compact");
    }
    public static String textSize(Context act) {
        return choice(act, "homeTextSize", "normal",
            "normal", "large");
    }
    public static boolean showHomeHints(Context act) {
        return bool(act, "showHomeHints", true);
    }
    public static boolean showVersionOnHome(Context act) {
        return bool(act, "showVersionOnHome", true);
    }
    public static int latestVideosCount(Context act) {
        int n = cached(act).optInt("latestVideosCount", 10);
        return Math.max(1, Math.min(10, n));
    }
    /** Live Voice Room mic layout variant (Extra controls). */
    public static String voiceRoomMicLayout(Context act) {
        return choice(act, "voiceRoomMicLayout", "grid4",
            "grid4", "grid3", "list");
    }
    public static boolean registrationsOpen(Context act) {
        return bool(act, "registrationsOpen", true);
    }
}
