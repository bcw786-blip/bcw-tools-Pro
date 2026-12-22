package __PACKAGE__;

import android.content.Context;
import org.json.JSONObject;

/**
 * Feature control states, set in BCW Admin under Announcements and
 * settings, Feature control. Every tool and app feature is in one of
 * three states: "on" (normal), "off" (visible with a Coming soon
 * label; tapping shows a plain notice) or "hidden" (removed from
 * lists, counts and search). States come from GET /api/settings and
 * are cached on the phone, so offline tools keep the last known
 * state. Defaults: everything on, except new sections (community,
 * Live Voice Room, Live Blind Cricket Matches) which start
 * off, coming soon, for Admin-tagged testing first.
 */
public final class FeatureStates {
    private FeatureStates() {}

    public static final String ON = "on";
    public static final String OFF = "off";
    public static final String HIDDEN = "hidden";

    /** Better Urdu/English reading (the Kraken engine).
     *  Internal enhancement: off and hidden both mean the
     *  standard engine; there is no coming-soon UI. Joining
     *  wrapped lines into complete sentences (Reflow) is not
     *  gated by this state and always runs. */
    public static final String BETTER_READING =
        "better-document-reading";

    /** All controllable items: {key, label, group}. Tools first. */
    public static final String[][] ITEMS = {
        {"tool:document-reader", "Document Reader", "Tools"},
        {"tool:cash-reader", "Cash Reader", "Tools"},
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
        {"tool:password-generator", "Password Generator", "Tools"},
        {"tool:stopwatch", "Stopwatch", "Tools"},
        {"public-chat", "Public chat", "App features"},
        {"public-chat-voice",
            "Voice messages in Public chat for all members",
            "App features"},
        {"chat-attachments",
            "Send files in Public chat and Voice Room",
            "App features"},
        {"live-voice-room", "Live Voice Room", "App features"},
        {"live-blind-cricket", "Live Blind Cricket Matches",
            "App features"},
        {"message-admin-team", "Message Admin team", "App features"},
        {"online-members-list", "Online members list",
            "App features"},
        {"community-whatsapp-groups", "Public WhatsApp Groups", "App features"},
        {"community-youtube-channels", "YouTube Channels", "App features"},
        {"join-section", "Join Blind Communication World section", "App features"},
        {"latest-videos", "Latest videos", "App features"},
        {"name-change", "Name change request", "App features"},
        {BETTER_READING, "Better reading in Document Reader",
            "App features"},
    };

    private static String prefKey(String key) {
        return "bcw_feature_" + key.replace(':', '_').replace('-', '_');
    }

    public static String defaultState(String key) {
        return key.startsWith("community-")
            || "live-blind-cricket".equals(key)
            || "live-voice-room".equals(key)
            || "public-chat-voice".equals(key)
            || "chat-attachments".equals(key)
            || "online-members-list".equals(key)
            || "tool:cash-reader".equals(key) ? OFF : ON;
    }

    /** Cached state for one item; the default until first fetch. */
    public static String state(Context act, String key) {
        String saved = ApiClient.pref(act, prefKey(key));
        if (ON.equals(saved) || OFF.equals(saved) || HIDDEN.equals(saved)) {
            return saved;
        }
        return defaultState(key);
    }

    /** Admin-tagged member (server-confirmed, saved by
     *  PublicScreens.saveUser): owner rule 2026-12-18, tagged
     *  members may open/use Off/Hidden tools and features in
     *  the public app for testing; ordinary members see
     *  Coming soon / nothing, never the interior. */
    public static boolean adminTagged(Context act) {
        return !ApiClient.isAdmin()
            && ApiClient.prefBool(act, "bcw_admin_tag");
    }

    /** Owner-made update tester (server-confirmed in /api/me):
     *  like Admin-tagged members, testers may open/use Off and
     *  Hidden features for testing. This gives no Admin label
     *  or Admin rights; it is feature-testing access only. */
    public static boolean updateTester(Context act) {
        return !ApiClient.isAdmin()
            && ApiClient.prefBool(act, "bcw_update_tester");
    }

    /** Per-feature tester toggle, set by the owner in Admin
     *  Feature control ("For testers: On/Off" under the main
     *  On/Off-coming soon/Hidden choice) and delivered to
     *  testers in /api/me. Default: Cash Reader On for testers,
     *  everything else Off, until the owner changes it. */
    public static boolean testerAccess(Context act, String key) {
        if (!updateTester(act)) return false;
        String pref = "bcw_tester_feature_"
            + key.replace(':', '_').replace('-', '_');
        if (ApiClient.prefs(act).contains(pref)) {
            return ApiClient.prefBool(act, pref);
        }
        return "tool:cash-reader".equals(key)
            || "online-members-list".equals(key);
    }

    public static boolean isOn(Context act, String key) {
        return adminTagged(act) || ON.equals(state(act, key))
            || testerAccess(act, key);
    }

    public static boolean isHidden(Context act, String key) {
        return !adminTagged(act) && !testerAccess(act, key)
            && HIDDEN.equals(state(act, key));
    }

    /** Raw state ignoring the Admin-tag testing access. */
    public static boolean rawIsOn(Context act, String key) {
        return ON.equals(state(act, key));
    }

    /** Spoken state words, for one-swipe labels. */
    public static String stateWords(String state) {
        if (OFF.equals(state)) return "Off, coming soon";
        if (HIDDEN.equals(state)) return "Hidden";
        return "On";
    }

    /** Plain notice shown when an off, coming-soon item is tapped. */
    public static String comingSoonNotice(String label) {
        return label + " is coming soon. It is not open yet.";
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
                boolean changed = false;
                // Extra controls / interface: cache the new copy
                // so it replaces the old interface now and stays
                // offline. Announcement is cached the same way.
                if (InterfaceConfig.cache(act,
                        ApiClient.obj(data, "extraControls"))) {
                    changed = true;
                }
                if (data.has("announcement")) {
                    String announcement =
                        ApiClient.s(data, "announcement");
                    if (!announcement.equals(
                            ApiClient.pref(act, "bcw_announcement"))) {
                        ApiClient.putPref(act, "bcw_announcement",
                            announcement);
                        changed = true;
                    }
                }
                if (states.length() == 0) {
                    if (changed && onChanged != null) onChanged.run();
                    return;
                }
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
