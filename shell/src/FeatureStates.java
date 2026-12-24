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
 *
 * Owner rule for every NEW feature (2026-12-22 bundle): it
 * starts Off / Coming soon for ordinary members, open for
 * Owner + Admin-tagged members, with its own "For testers"
 * toggle in Admin Feature control (default On for the new
 * bundle, so staged testers can test it; the owner can turn
 * that off per feature). Existing tools keep their current
 * defaults: File Manager, Notepad and the rest stay On, so
 * nothing already working closes by itself.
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

    /** Send-files controls, split by place (owner order
     *  2026-12-22): each chat has its own On/Off/Hidden and
     *  For-testers choice, instead of the one old
     *  "chat-attachments" control for everywhere. Polls in
     *  Public chat got their own control at the same time;
     *  before, polls were tied to chat-attachments. */
    public static final String CHAT_FILES_PUBLIC =
        "chat-files-public";
    public static final String CHAT_FILES_VOICEROOM =
        "chat-files-voiceroom";
    public static final String CHAT_FILES_ADMINTEAM =
        "chat-files-adminteam";
    public static final String PUBLIC_CHAT_POLLS =
        "public-chat-polls";
    /** Personal 1-to-1 messages (owner order 2026-12-24):
     *  Off / Coming soon ordinary, Owner/Admin/testers test.
     *  Sending files and voice notes there each have their
     *  own control; ordinary members start text-only. */
    public static final String PERSONAL_MESSAGES =
        "personal-messages";
    public static final String CHAT_FILES_PERSONAL =
        "chat-files-personal";
    public static final String CHAT_VOICE_PERSONAL =
        "chat-voice-personal";
    /** Friend requests / My friends (owner order 2026-12-24
     *  night): its OWN fourth control, separate from Personal
     *  messages, and ON for ordinary members from the start
     *  so people can make friends while Personal messages
     *  stays Off / Coming soon. Not a new-bundle key (those
     *  default Off); defaultState below leaves it On. */
    public static final String FRIEND_REQUESTS =
        "friend-requests";
    /** The old single control, kept only so a phone that has
     *  not fetched the new keys yet falls back to the state
     *  the owner last set for sending files. */
    public static final String LEGACY_CHAT_ATTACHMENTS =
        "chat-attachments";

    /** New tools/facilities of the 2026-12-22 bundle. Each is
     *  its own Feature control item, Off / Coming soon for
     *  ordinary members until the owner turns it On. */
    public static final String MEDIA_PLAYER = "tool:media-player";
    public static final String PACKAGE_INSTALLER =
        "tool:package-installer";
    /** Opening/sharing files with BCW from other apps (and
     *  BCW appearing in Android's Open with / Share choices).
     *  Gate every incoming file/share intent and every
     *  outgoing share entry point with isOn(act, SHARE_OPEN_WITH)
     *  before showing BCW as a choice. */
    public static final String SHARE_OPEN_WITH = "share-open-with";
    /** BCW Phone + Help Centre (owner order 2026-12-23): new
     *  bundle, Off / Coming soon ordinary, open Owner/Admin and
     *  staged testers by default. */
    public static final String BCW_PHONE = "tool:bcw-phone";
    public static final String HELP_CENTRE = "tool:help-centre";

    /** True for the new-bundle keys that start Off for ordinary
     *  members but On for update testers by default. */
    public static boolean isNewBundleKey(String key) {
        return MEDIA_PLAYER.equals(key)
            || PACKAGE_INSTALLER.equals(key)
            || SHARE_OPEN_WITH.equals(key)
            || BCW_PHONE.equals(key)
            || HELP_CENTRE.equals(key)
            // WhatsApp Channels list (owner order 2026-12-24):
            // new section, tester default On like the bundle.
            || "community-whatsapp-channels".equals(key)
            || PERSONAL_MESSAGES.equals(key)
            || CHAT_FILES_PERSONAL.equals(key)
            || CHAT_VOICE_PERSONAL.equals(key);
    }

    private static boolean isSplitChatKey(String key) {
        return CHAT_FILES_PUBLIC.equals(key)
            || CHAT_FILES_VOICEROOM.equals(key)
            || CHAT_FILES_ADMINTEAM.equals(key)
            || PUBLIC_CHAT_POLLS.equals(key);
    }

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
        {MEDIA_PLAYER, "BCW Player", "Tools"},
        {PACKAGE_INSTALLER, "Package Installer", "Tools"},
        {BCW_PHONE, "BCW Phone", "Tools"},
        {HELP_CENTRE, "Help Centre", "Tools"},
        {"public-chat", "Public chat", "App features"},
        {SHARE_OPEN_WITH, "Share and Open with BCW",
            "App features"},
        {"public-chat-voice",
            "Voice messages in Public chat for all members",
            "App features"},
        {CHAT_FILES_PUBLIC, "Send files in Public chat",
            "App features"},
        {PUBLIC_CHAT_POLLS, "Polls in Public chat",
            "App features"},
        {"live-voice-room", "Live Voice Room", "App features"},
        {CHAT_FILES_VOICEROOM, "Send files in Live Voice Room",
            "App features"},
        {"live-blind-cricket", "Live Blind Cricket Matches",
            "App features"},
        {"message-admin-team", "Message Admin team", "App features"},
        {CHAT_FILES_ADMINTEAM,
            "Send files in Message Admin team", "App features"},
        {"online-members-list", "Online members list",
            "App features"},
        {"community-whatsapp-groups", "Public WhatsApp Groups", "App features"},
        {"community-youtube-channels", "YouTube Channels", "App features"},
        {"community-whatsapp-channels", "WhatsApp Channels", "App features"},
        {"join-section", "Join Blind Communication World section", "App features"},
        {"latest-videos", "Latest videos", "App features"},
        {PERSONAL_MESSAGES, "Personal messages", "App features"},
        {CHAT_FILES_PERSONAL, "Send files in Personal messages",
            "App features"},
        {CHAT_VOICE_PERSONAL, "Voice messages in Personal messages",
            "App features"},
        {FRIEND_REQUESTS, "Friend requests / Friends section",
            "App features"},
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
            || isSplitChatKey(key)
            || LEGACY_CHAT_ATTACHMENTS.equals(key)
            || "online-members-list".equals(key)
            || isNewBundleKey(key)
            || "tool:cash-reader".equals(key) ? OFF : ON;
    }

    /** Cached state for one item; the default until first fetch.
     *  A split chat key with no saved state yet falls back to
     *  the old single chat-attachments state, so an update
     *  never silently turns sending files or polls off (or
     *  on) before the first settings fetch. */
    public static String state(Context act, String key) {
        String saved = ApiClient.pref(act, prefKey(key));
        if (ON.equals(saved) || OFF.equals(saved) || HIDDEN.equals(saved)) {
            return saved;
        }
        if (isSplitChatKey(key)) {
            String legacy = ApiClient.pref(act,
                prefKey(LEGACY_CHAT_ATTACHMENTS));
            if (ON.equals(legacy) || OFF.equals(legacy)
                    || HIDDEN.equals(legacy)) {
                return legacy;
            }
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
     *  testers in /api/me. Default: Cash Reader, the online
     *  members list and the new 2026-12-22 bundle features On
     *  for testers (staged testers test the new bundle first),
     *  everything else Off, until the owner changes it. The
     *  owner's saved For-testers choice always wins over this
     *  default, per feature. */
    public static boolean testerAccess(Context act, String key) {
        if (!updateTester(act)) return false;
        String pref = "bcw_tester_feature_"
            + key.replace(':', '_').replace('-', '_');
        if (ApiClient.prefs(act).contains(pref)) {
            return ApiClient.prefBool(act, pref);
        }
        // Split chat keys: until the server sends the new
        // per-place tester choices, keep the old single
        // chat-attachments tester choice.
        if (isSplitChatKey(key)) {
            String legacyPref = "bcw_tester_feature_"
                + LEGACY_CHAT_ATTACHMENTS.replace('-', '_');
            if (ApiClient.prefs(act).contains(legacyPref)) {
                return ApiClient.prefBool(act, legacyPref);
            }
        }
        return "tool:cash-reader".equals(key)
            || "online-members-list".equals(key)
            || FRIEND_REQUESTS.equals(key)
            || isNewBundleKey(key);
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
     * Everything Home/Tools paint from the cached settings:
     * each feature's effective state, the announcement and the
     * extra-controls copy. A screen captures this when it is
     * built and compares after a refresh; equal means the
     * screen already shows the fresh data, so it must NOT be
     * rebuilt under the member's TalkBack focus (owner report
     * 2026-12-24: Home rebuilt itself about 400 ms after
     * opening and threw swiping back to the top).
     */
    public static String signature(Context act) {
        StringBuilder sb = new StringBuilder();
        for (String[] item : ITEMS) {
            sb.append(item[0]).append('=')
              .append(state(act, item[0])).append('\n');
        }
        sb.append("announcement=")
          .append(ApiClient.pref(act, "bcw_announcement"))
          .append('\n');
        sb.append("extraControls=")
          .append(ApiClient.pref(act, "bcw_extra_controls"));
        return sb.toString();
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
                    // Write only a real change: rewriting every
                    // state on every fetch made the cached copy
                    // look new even when nothing had moved.
                    if (!value.equals(
                            ApiClient.pref(act, prefKey(key)))) {
                        ApiClient.putPref(act, prefKey(key), value);
                    }
                }
                if (changed && onChanged != null) onChanged.run();
            }
            public void onError(ApiClient.ApiException e) {
                /* offline: keep the cached states */
            }
        });
    }
}
