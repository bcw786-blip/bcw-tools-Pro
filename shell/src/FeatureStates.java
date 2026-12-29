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
    public static final String CHAT_VOICE_VOICEROOM =
        "chat-voice-voiceroom";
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
    /** Find a member (owner order 2026-12-25): Owner-only
     *  for now in the public app. This control starts Off /
     *  Coming soon for ordinary members (hidden from them in
     *  Personal messages until the owner turns it On); the
     *  linked Owner account always has it. Turning it On
     *  later also lets ordinary members send a friend
     *  request from a searched member's profile. */
    public static final String FIND_MEMBER =
        "personal-find-member";
    /** Message Owner exception (owner order 2026-12-25):
     *  while ordinary-to-ordinary Personal messages stays
     *  Off, a member may still personal-message the Owner
     *  by text; that text exception is settled and open by
     *  default, so it has no feature key (the server
     *  enforces it). Voice notes and Attach/files to the
     *  Owner are separate controls, Off by default, until
     *  the owner turns each On. The Owner can always
     *  message any approved member. None of these three
     *  keys is a new-bundle key: the For-testers toggle
     *  does not open them early either. */
    public static final String MESSAGE_OWNER_VOICE =
        "personal-voice-owner";
    public static final String MESSAGE_OWNER_FILES =
        "personal-attach-owner";
    /** BCW Live Studio (owner order 2026-12-25): HIDDEN
     *  for ordinary members by default (not Coming soon),
     *  Owner + Admin-tagged members see and test it, and
     *  For testers starts Off (not a new-bundle key, whose
     *  tester default is On). Streaming runs on the phone
     *  and costs battery, so nothing here polls or wakes
     *  the app for it: this state is only read when a
     *  screen paints, and the delivered server state is
     *  the enforcement point. */
    public static final String LIVE_STUDIO = "live-studio";
    /** Live Studio guests (owner order 2026-12-25): its
     *  OWN control, separate from Live Studio itself, so
     *  guests can stay closed while the studio opens (or
     *  the other way round). HIDDEN for ordinary members
     *  by default (not Coming soon), Owner + Admin-tagged
     *  members see and test it, For testers starts Off
     *  (not a new-bundle key). Guest streaming also costs
     *  phone battery: nothing polls or wakes the app for
     *  it; this state is only read when a screen paints. */
    public static final String LIVE_STUDIO_GUESTS =
        "live-studio-guests";
    /** Manual account approval (owner order 2026-12-25):
     *  ON by default, like today: a new account waits after
     *  email verification until the Owner, or an Admin with
     *  the approveUsers Right, approves it. OFF means new
     *  accounts are approved automatically after email
     *  verification; accounts already waiting stay waiting
     *  until approved, they are never approved by turning
     *  this Off. This is an account rule, not a member
     *  feature: there is no Coming soon label and no
     *  For-testers choice, and the raw state is what counts
     *  (manualApprovalOn below), never the Admin-tag/tester
     *  testing access in isOn. Hidden, if ever set outside
     *  this app, works like Off. The server enforces the
     *  same key on registration and on the waiting list. */
    public static final String MANUAL_ACCOUNT_APPROVAL =
        "manual-account-approval";
    /** The old single control, kept only so a phone that has
     *  not fetched the new keys yet falls back to the state
     *  the owner last set for sending files. */
    public static final String LEGACY_CHAT_ATTACHMENTS =
        "chat-attachments";

    /** Media Editor (owner order 2026-12-26): the old Audio
     *  Editor and Video Editor tools became one Media Editor
     *  entry that opens the audio interface for an audio file
     *  and the video interface for a video file. One server key now controls the whole editor in
     *  Admin Feature control. The old keys remain only for
     *  migration and older app versions; before the new key
     *  arrives the safest restrictive old combination is
     *  used. Every Jumbo route gates on the new key. */
    public static final String JUMBO_MEDIA_EDITOR =
        "tool:jumbo-media-editor";
    public static final String MEDIA_EDITOR = JUMBO_MEDIA_EDITOR;
    public static final String LEGACY_MEDIA_EDITOR =
        "tool:media-editor";
    public static final String AUDIO_EDITOR = "tool:audio-editor";
    public static final String VIDEO_EDITOR = "tool:video-editor";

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
    /** BCW Map, BCW Screen Recorder, BCW App Manager (owner
     *  notes 2026-12-27/28): new-bundle rule -- Off / Coming
     *  soon for ordinary members, open for Owner/Admin-tagged
     *  testing, For testers default On. */
    public static final String BCW_MAP = "tool:bcw-map";
    public static final String SCREEN_RECORDER =
        "tool:screen-recorder";
    public static final String APP_MANAGER = "tool:app-manager";
    /** Create voice room: own Feature control, Off / Coming
     *  soon ordinary, Owner/Admin + testers test first. */
    public static final String VOICE_ROOM_CREATE =
        "voice-room-create";

    /** True for the new-bundle keys that start Off for ordinary
     *  members but On for update testers by default. */
    public static boolean isNewBundleKey(String key) {
        return MEDIA_PLAYER.equals(key)
            || PACKAGE_INSTALLER.equals(key)
            || SHARE_OPEN_WITH.equals(key)
            || BCW_PHONE.equals(key)
            || HELP_CENTRE.equals(key)
            || BCW_MAP.equals(key)
            || SCREEN_RECORDER.equals(key)
            || APP_MANAGER.equals(key)
            || VOICE_ROOM_CREATE.equals(key)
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
        {"tool:document-reader", "BCW Document Reader", "Tools"},
        {"tool:cash-reader", "BCW Cash Reader", "Tools"},
        {"tool:notepad", "BCW Notepad", "Tools"},
        {"tool:file-manager", "BCW File Manager", "Tools"},
        {"tool:calculator", "BCW Calculator", "Tools"},
        {"tool:jumbo-media-editor", "BCW Jumbo Media Editor", "Tools"},
        {"tool:permission-centre", "BCW Permission Centre", "Tools"},
        {"tool:reader", "BCW Reader", "Tools"},
        {"tool:tasbih-counter", "BCW Tasbih Counter", "Tools"},
        {"tool:unit-currency-converter", "BCW Unit and Currency Converter", "Tools"},
        {"tool:zakat-percent-calculator", "BCW Zakat and Percent Calculator", "Tools"},
        {"tool:age-calculator", "BCW Age Calculator", "Tools"},
        {"tool:password-generator", "BCW Password Generator", "Tools"},
        {"tool:stopwatch", "BCW Stopwatch", "Tools"},
        {MEDIA_PLAYER, "BCW Player", "Tools"},
        {PACKAGE_INSTALLER, "BCW Package Installer", "Tools"},
        {BCW_PHONE, "BCW Phone", "Tools"},
        {HELP_CENTRE, "BCW Help Centre", "Tools"},
        {BCW_MAP, "BCW Map", "Tools"},
        {SCREEN_RECORDER, "BCW Screen Recorder", "Tools"},
        {APP_MANAGER, "BCW App Manager", "Tools"},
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
        {VOICE_ROOM_CREATE, "Create voice room", "App features"},
        {CHAT_FILES_VOICEROOM, "Send files in Voice Rooms",
            "App features"},
        {CHAT_VOICE_VOICEROOM,
            "Voice messages in Voice Rooms", "App features"},
        {"live-blind-cricket", "Live Cricket Matches",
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
        {FIND_MEMBER, "Find a member in Personal messages",
            "App features"},
        {MESSAGE_OWNER_VOICE, "Voice messages to Owner",
            "App features"},
        {MESSAGE_OWNER_FILES, "Send files to Owner",
            "App features"},
        {LIVE_STUDIO, "BCW Live Studio", "App features"},
        {LIVE_STUDIO_GUESTS, "BCW Live Studio guests",
            "App features"},
        {MANUAL_ACCOUNT_APPROVAL, "Manual account approval",
            "App features"},
        {BETTER_READING, "Better reading in BCW Document Reader",
            "App features"},
    };

    private static String prefKey(String key) {
        return "bcw_feature_" + key.replace(':', '_').replace('-', '_');
    }

    public static String defaultState(String key) {
        // Manual approval is how accounts have always worked:
        // On until the owner turns it Off in Feature control.
        if (MANUAL_ACCOUNT_APPROVAL.equals(key)) return ON;
        if (LIVE_STUDIO.equals(key)
                || LIVE_STUDIO_GUESTS.equals(key)) {
            return HIDDEN;
        }
        return key.startsWith("community-")
            || FIND_MEMBER.equals(key)
            || MESSAGE_OWNER_VOICE.equals(key)
            || MESSAGE_OWNER_FILES.equals(key)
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
        if (JUMBO_MEDIA_EDITOR.equals(key)) {
            String saved = ApiClient.pref(act, prefKey(key));
            if (ON.equals(saved) || OFF.equals(saved)
                    || HIDDEN.equals(saved)) return saved;
            // Restrictive migration from the two old editors:
            // never open Jumbo if either was Off/Hidden.
            String audio = state(act, AUDIO_EDITOR);
            String video = state(act, VIDEO_EDITOR);
            if (HIDDEN.equals(audio) || HIDDEN.equals(video)) {
                return HIDDEN;
            }
            if (OFF.equals(audio) || OFF.equals(video)) return OFF;
            return ON;
        }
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
        if (JUMBO_MEDIA_EDITOR.equals(key)) {
            String pref = "bcw_tester_feature_"
                + key.replace(':', '_').replace('-', '_');
            if (ApiClient.prefs(act).contains(pref)) {
                return ApiClient.prefBool(act, pref);
            }
            return testerAccess(act, AUDIO_EDITOR)
                && testerAccess(act, VIDEO_EDITOR);
        }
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

    /** Member Permissions override for THIS member, delivered
     *  only to them in /api/settings (memberFeatureOverrides)
     *  and cached: "always-on", "always-off" or "" (Default).
     *  Set in BCW Admin inside the member's profile; never
     *  shown to other members. */
    public static String memberOverride(Context act, String key) {
        if (ApiClient.isAdmin()) return "";
        String value = ApiClient.pref(act,
            "bcw_member_override_"
                + key.replace(':', '_').replace('-', '_'));
        return "always-on".equals(value)
            || "always-off".equals(value) ? value : "";
    }

    public static boolean isOn(Context act, String key) {
        // The linked Owner account is never excluded from
        // any feature, even a Hidden one (Live Studio).
        if (publicOwner(act)) return true;
        // Member Permissions: Always On opens this facility
        // for this member alone; Always Off closes it for
        // them even if Admin-tag/tester access would open it.
        String override = memberOverride(act, key);
        if ("always-on".equals(override)) return true;
        if ("always-off".equals(override)) return false;
        return adminTagged(act)
            || ON.equals(state(act, key))
            || testerAccess(act, key);
    }

    public static boolean isHidden(Context act, String key) {
        if (publicOwner(act)) return false;
        String override = memberOverride(act, key);
        if ("always-on".equals(override)) return false;
        if ("always-off".equals(override)) {
            // Closed for this member: Coming soon, unless the
            // global state already hides it from everyone.
            return HIDDEN.equals(state(act, key));
        }
        return !adminTagged(act)
            && !testerAccess(act, key)
            && HIDDEN.equals(state(act, key));
    }

    /** Raw state ignoring the Admin-tag testing access. */
    public static boolean rawIsOn(Context act, String key) {
        return ON.equals(state(act, key));
    }

    /** Manual account approval on? Raw state only: an
     *  Admin-tagged member or tester must never turn manual
     *  approval on or off by opening the app, and the Owner
     *  is governed by the same choice he set. Off (or
     *  Hidden) = new accounts approved automatically after
     *  email verification; already-waiting accounts remain
     *  waiting until approved. Default On. */
    public static boolean manualApprovalOn(Context act) {
        return rawIsOn(act, MANUAL_ACCOUNT_APPROVAL);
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

    /** Linked Owner account in the PUBLIC app (server
     *  confirms it in /api/me; saved by
     *  PublicScreens.saveUser). Distinct from the Admin
     *  app's bcw_admin_role. */
    public static boolean publicOwner(Context act) {
        return !ApiClient.isAdmin()
            && ApiClient.prefBool(act, "bcw_is_owner");
    }

    /** Find a member visible? Owner always; ordinary
     *  members only when the owner has turned the control
     *  On (raw state: Admin-tag/tester testing access does
     *  not open member search by itself). */
    public static boolean findMemberVisible(Context act) {
        return publicOwner(act) || rawIsOn(act, FIND_MEMBER);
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
        for (String[] item : ITEMS) {
            String override = memberOverride(act, item[0]);
            if (!override.isEmpty()) {
                sb.append("override:").append(item[0])
                  .append('=').append(override).append('\n');
            }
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
        // Authenticated when signed in: the server then sends
        // this member's own effective states + Member
        // Permissions overrides; signed out it stays global.
        ApiClient.get(act, "/api/settings", true, new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                JSONObject states = ApiClient.obj(data, "featureStates");
                boolean changed = false;
                if (data.has("memberFeatureOverrides")
                        && !ApiClient.isAdmin()) {
                    JSONObject overrides = ApiClient.obj(data,
                        "memberFeatureOverrides");
                    for (String[] item : ITEMS) {
                        String value = ApiClient.s(overrides,
                            item[0]);
                        if (!"always-on".equals(value)
                                && !"always-off".equals(value)) {
                            value = "";
                        }
                        String pref = "bcw_member_override_"
                            + item[0].replace(':', '_')
                                .replace('-', '_');
                        if (!value.equals(
                                ApiClient.pref(act, pref))) {
                            changed = true;
                            ApiClient.putPref(act, pref, value);
                        }
                    }
                }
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
