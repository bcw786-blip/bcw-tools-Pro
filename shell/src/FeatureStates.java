package __PACKAGE__;

import org.json.JSONObject;

/**
 * Feature control states, set in BCW Admin under Announcements and
 * settings, Feature control. Every tool and app feature is in one of
 * three states: "on" (normal), "off" (visible with a Coming soon
 * label; tapping shows a plain notice) or "hidden" (removed from
 * lists, counts and search). States come from GET /api/settings and
 * are cached on the phone, so offline tools keep the last known
 * state. Defaults: everything on, except the two community sections
 * which start off, coming soon.
 */
public final class FeatureStates {
    private FeatureStates() {}

    public static final String ON = "on";
    public static final String OFF = "off";
    public static final String HIDDEN = "hidden";

    /** All controllable items: {key, label, group}. Tools first. */
    public static final String[][] ITEMS = {
        {"tool:document-reader", "Document Reader", "Tools"},
        {"tool:notepad", "Notepad", "Tools"},
        {"tool:file-manager", "File Manager", "Tools"},
        {"tool:calculator", "Calculator", "Tools"},
        {"tool:audio-editor", "Audio Editor", "Tools"},
        {"tool:video-editor", "Video Editor", "Tools"},
        {"tool:voice-recorder", "Voice Recorder", "Tools"},
        {"tool:permission-centre", "Permission Centre", "Tools"},
        {"tool:reader", "Reader", "Tools"},
        {"tool:tasbih-counter", "Tasbih Counter", "Tools"},
        {"tool:unit-currency-converter", "Unit and Currency Converter", "Tools"},
        {"tool:zakat-percent-calculator", "Zakat and Percent Calculator", "Tools"},
        {"tool:age-calculator", "Age Calculator", "Tools"},
        {"tool:text-tools", "Text Tools", "Tools"},
        {"tool:password-generator", "Password Generator", "Tools"},
        {"tool:stopwatch", "Stopwatch", "Tools"},
        {"public-chat", "Public chat", "App features"},
        {"message-admin-team", "Message Admin team", "App features"},
        {"community-whatsapp-groups", "Public WhatsApp Groups", "App features"},
        {"community-youtube-channels", "YouTube Channels", "App features"},
        {"join-section", "Join Blind Communication World section", "App features"},
        {"latest-videos", "Latest videos", "App features"},
        {"name-change", "Name change request", "App features"},
    };

    private static String prefKey(String key) {
        return "bcw_feature_" + key.replace(':', '_').replace('-', '_');
    }

    public static String defaultState(String key) {
        return key.startsWith("community-") ? OFF : ON;
    }

    /** Cached state for one item; the default until first fetch. */
    public static String state(MainActivity act, String key) {
        String saved = ApiClient.pref(act, prefKey(key));
        if (ON.equals(saved) || OFF.equals(saved) || HIDDEN.equals(saved)) {
            return saved;
        }
        return defaultState(key);
    }

    public static boolean isOn(MainActivity act, String key) {
        return ON.equals(state(act, key));
    }

    public static boolean isHidden(MainActivity act, String key) {
        return HIDDEN.equals(state(act, key));
    }

    /** Spoken state words, for one-swipe labels. */
    public static String stateWords(String state) {
        if (OFF.equals(state)) return "off, coming soon";
        if (HIDDEN.equals(state)) return "hidden";
        return "on";
    }

    /** Plain notice shown when an off, coming-soon item is tapped. */
    public static String comingSoonNotice(String label) {
        return label + " is coming soon. It is not open yet. "
            + "\u06cc\u06c1 \u0633\u06c1\u0648\u0644\u062a "
            + "\u062c\u0644\u062f \u0622 \u0631\u06c1\u06cc "
            + "\u06c1\u06d2\u060c \u0627\u0628\u06be\u06cc "
            + "\u06a9\u06be\u0644\u06cc \u0646\u06c1\u06cc\u06ba "
            + "\u06c1\u06d2\u06d4";
    }

    /**
     * Fetch the latest states and cache them. Calls onChanged only
     * when something actually changed, so screens can rebuild once.
     */
    public static void refresh(final MainActivity act,
            final Runnable onChanged) {
        ApiClient.get(act, "/api/settings", false, new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                JSONObject states = ApiClient.obj(data, "featureStates");
                if (states.length() == 0) return;
                boolean changed = false;
                for (String[] item : ITEMS) {
                    String key = item[0];
                    String value = ApiClient.s(states, key);
                    if (!ON.equals(value) && !OFF.equals(value)
                            && !HIDDEN.equals(value)) continue;
                    if (!value.equals(state(act, key))) changed = true;
                    ApiClient.putPref(act, prefKey(key), value);
                }
                if (changed && onChanged != null) onChanged.run();
            }
            public void onError(ApiClient.ApiException e) {
                /* offline: keep the cached states */
            }
        });
    }
}
