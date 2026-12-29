package __PACKAGE__;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.location.Address;
import android.location.Geocoder;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.telephony.TelephonyManager;
import android.graphics.Typeface;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Public app native screens (BCW Tools Pro): login, register, email code,
 * waiting for approval, forgot/reset, home, public chat, Message Admin
 * team, and the one-time optional location ask. Tools are native
 * (NativeTools / NativeTools2 / FileManager); the audio/video
 * editors still open in the WebView bundle until phase 2.
 * Labels match the web screens so users hear the same words.
 */
public final class PublicScreens {
    private PublicScreens() {}

    private static final String CHANNEL_URL =
        "https://www.youtube.com/@blindcommunicationworld";

    // Shown (and sending disabled) when the admin team blocked
    // this user from sending approval requests. Same words the
    // server returns with code approval_blocked.
    private static final String APPROVAL_BLOCKED_NOTICE =
        "You cannot send approval requests. "
        + "Please contact the admin team. "
        + "\u0622\u067E \u0645\u0646\u0638\u0648\u0631\u06CC \u06A9\u06CC \u062F\u0631\u062E\u0648\u0627\u0633\u062A\u06CC\u06BA \u0646\u06C1\u06CC\u06BA \u0628\u06BE\u06CC\u062C \u0633\u06A9\u062A\u06D2\u06D4 \u0628\u0631\u0627\u06C1 \u06A9\u0631\u0645 \u0627\u06CC\u0688\u0645\u0646 \u0679\u06CC\u0645 \u0633\u06D2 \u0631\u0627\u0628\u0637\u06C1 \u06A9\u0631\u06CC\u06BA\u06D4";


    // ---------- chat links (owner order 2026-12-27) ----------
    // Every chat message is first read whole, links included,
    // as one swipe stop; each link then gets its own swipe
    // stop below the message, separately clickable, like
    // WhatsApp. Own messages included.
    private static final java.util.regex.Pattern LINK_PATTERN =
        java.util.regex.Pattern.compile(
            "(?i)\\b(?:https?://|www\\.)[^\\s<>\\[\\]{}'\"]+"
            + "|(?<![A-Za-z0-9@])(?:[a-z0-9-]+\\.)+"
            + "(?:com|org|net|pk|io|me|info|edu|gov|co|tv|"
            + "app|site|online|xyz|link|be|gl|ly)"
            + "(?:/[^\\s<>\\[\\]{}'\"]*)?");

    static java.util.List<String> linksIn(String text) {
        java.util.List<String> out = new ArrayList<String>();
        if (text == null || text.isEmpty()) return out;
        java.util.regex.Matcher matcher =
            LINK_PATTERN.matcher(text);
        while (matcher.find() && out.size() < 10) {
            String link = matcher.group();
            // Sentence punctuation after a link is not part
            // of it; an unmatched closing bracket neither.
            while (!link.isEmpty()
                    && ".,;:!?".indexOf(
                        link.charAt(link.length() - 1)) >= 0) {
                link = link.substring(0, link.length() - 1);
            }
            while (link.endsWith(")")
                    && link.replace("(", "").length()
                        > link.replace(")", "").length()) {
                link = link.substring(0, link.length() - 1);
            }
            if (link.isEmpty()) continue;
            String url = link.toLowerCase(Locale.ENGLISH)
                    .startsWith("http://")
                || link.toLowerCase(Locale.ENGLISH)
                    .startsWith("https://")
                ? link : "https://" + link;
            out.add(url);
        }
        return out;
    }

    /** One clickable swipe stop per link, in message order,
     *  added to parent directly below the whole message. */
    static int addLinkStops(final MainActivity act,
            final Ui.Screen screen,
            android.widget.LinearLayout parent, String text) {
        java.util.List<String> links = linksIn(text);
        for (int i = 0; i < links.size(); i++) {
            final String url = links.get(i);
            String label = links.size() > 1
                ? "Open link " + (i + 1) + " of "
                    + links.size() + ": " + url
                : "Open link: " + url;
            Button btn = Ui.makeButton(act, label, 0,
                new Ui.Action() {
                    public void run() {
                        openExternal(act, url);
                    }
                });
            parent.addView(btn, bodyLineParams(act));
        }
        return links.size();
    }

    /** Wrap a finished message view with its link stops.
     *  No links: the view is returned exactly as built, so
     *  settled message layout never changes. */
    static View wrapWithLinks(final MainActivity act,
            final Ui.Screen screen, View view, String text,
            View[] holder) {
        if (linksIn(text).isEmpty()) {
            if (holder != null) holder[0] = view;
            return view;
        }
        android.widget.LinearLayout block =
            new android.widget.LinearLayout(act);
        block.setOrientation(
            android.widget.LinearLayout.VERTICAL);
        block.addView(view, bodyLineParams(act));
        addLinkStops(act, screen, block, text);
        if (holder != null) holder[0] = block;
        return block;
    }

    // ---------- unread clears immediately ----------
    // Reading a chat marks it read on the server, but the
    // Home Chat button and the Chat list paint first from a
    // cached summary that still carries the old count, and
    // focus returns to that button before the fresh summary
    // lands (owner fault 2026-12-27: "2 unread" spoken after
    // reading). Remember how many were just read, briefly,
    // and subtract them from any summary paint in that
    // window; a new message push cancels the subtraction at
    // once, and the fresh server count takes over after it.
    private static int adminUnreadJustRead;
    private static long adminUnreadJustReadAt;
    private static int personalUnreadJustRead;
    private static long personalUnreadJustReadAt;
    private static final long UNREAD_CLEAR_WINDOW_MS = 20000L;

    static void noteAdminChatRead(int unreadCount) {
        if (unreadCount > 0) {
            adminUnreadJustRead = unreadCount;
        }
        adminUnreadJustReadAt = System.currentTimeMillis();
    }

    public static void notePersonalChatRead(int unreadCount) {
        if (unreadCount > 0) {
            personalUnreadJustRead += unreadCount;
        }
        personalUnreadJustReadAt = System.currentTimeMillis();
    }

    /** A genuinely new message cancels the just-read
     *  subtraction for its section, so it is never hidden. */
    static void noteChatPushArrived(String kind) {
        if ("admin_reply".equals(kind)) {
            adminUnreadJustRead = 0;
            adminUnreadJustReadAt = 0;
        } else if ("personal_message".equals(kind)) {
            personalUnreadJustRead = 0;
            personalUnreadJustReadAt = 0;
        }
    }

    static int adjustedAdminUnread(int raw) {
        if (adminUnreadJustRead > 0
                && System.currentTimeMillis()
                    - adminUnreadJustReadAt
                    < UNREAD_CLEAR_WINDOW_MS) {
            return Math.max(0, raw - adminUnreadJustRead);
        }
        return raw;
    }

    static int adjustedPersonalUnread(int raw) {
        if (personalUnreadJustRead > 0
                && System.currentTimeMillis()
                    - personalUnreadJustReadAt
                    < UNREAD_CLEAR_WINDOW_MS) {
            return Math.max(0, raw - personalUnreadJustRead);
        }
        return raw;
    }

    // ---------- official message flash ----------
    // Owner order 2026-12-29: a text official message flashes
    // once on the first app open after it is sent (after any
    // mandatory update screen, never before it), in its full
    // message structure, with Copy below, links as their own
    // swipe stops, and Tap to continue to dismiss it. Audio,
    // video and file official messages never flash. The
    // message itself stays in Message Admin team afterwards.
    private static boolean officialFlashChecking;
    private static boolean officialFlashDoneThisProcess;

    static void checkOfficialFlash(final MainActivity act,
            final Ui.Screen homeScreen, int unreadAdminReplies) {
        if (officialFlashChecking
                || officialFlashDoneThisProcess) return;
        if (ApiClient.token(act).isEmpty()) return;
        boolean neverChecked = ApiClient.pref(act,
            "bcw_official_flash_checked").isEmpty();
        if (!neverChecked && unreadAdminReplies <= 0) return;
        officialFlashChecking = true;
        ApiClient.get(act, "/api/chat/admin-thread", true,
            new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                officialFlashChecking = false;
                // Home is no longer showing (update screen or
                // the member moved on): do not yank them to
                // the flash and do not mark it seen; the next
                // Home open checks again.
                if (!act.isCurrent(homeScreen)) return;
                JSONArray messages =
                    ApiClient.arr(data, "messages");
                String seenSeqText = ApiClient.pref(act,
                    "bcw_official_flash_seen_seq");
                long seenSeq = -1;
                try {
                    seenSeq = Long.parseLong(seenSeqText);
                } catch (Exception ignored) {}
                JSONObject candidate = null;
                for (int i = 0; i < messages.length(); i++) {
                    JSONObject m = messages.optJSONObject(i);
                    if (m == null
                            || !ApiClient.b(m, "broadcast")
                            || VoiceNote.isVoice(m)
                            || Attachments.hasAttachment(m)
                            || ApiClient.s(m, "body")
                                .trim().isEmpty()) {
                        continue;
                    }
                    long seq = m.optLong("seq", 0);
                    if (seenSeq < 0) {
                        // First check on this phone: only the
                        // latest existing official message
                        // flashes, never a backlog of old ones.
                        candidate = m;
                    } else if (seq > seenSeq) {
                        candidate = m;
                        break;
                    }
                }
                if (candidate == null) {
                    ApiClient.putPref(act,
                        "bcw_official_flash_checked", "1");
                    officialFlashDoneThisProcess = true;
                    return;
                }
                // Fetching the thread marked its replies read
                // on the server; clear the local labels too,
                // immediately, like opening the chat does.
                noteAdminChatRead(unreadAdminReplies);
                long chatSeenSeq = data.optLong("seenSeq", 0);
                int otherUnread = 0;
                for (int i = 0; i < messages.length(); i++) {
                    JSONObject m = messages.optJSONObject(i);
                    if (m != null && m != candidate
                            && "admin".equals(ApiClient.s(m,
                                "senderType"))
                            && m.optLong("seq", 0)
                                > chatSeenSeq) {
                        otherUnread++;
                    }
                }
                final Ui.Screen flash = officialFlashScreen(
                    act, candidate, otherUnread);
                act.navShowScreen(flash);
                // Blocked by the update gate: not shown, not
                // seen; it flashes on the first open after
                // the update instead.
                officialFlashDoneThisProcess =
                    act.isCurrent(flash);
            }
            public void onError(ApiClient.ApiException e) {
                officialFlashChecking = false;
            }
        });
    }

    private static Ui.Screen officialFlashScreen(
            final MainActivity act, final JSONObject m,
            int otherUnread) {
        final Ui.Screen screen = new Ui.Screen(act,
            "Official message from BCW");
        final String body = ApiClient.s(m, "body");
        final long seq = m.optLong("seq", 0);
        final boolean[] dismissed = {false};
        final Ui.Action dismiss = new Ui.Action() {
            public void run() {
                if (dismissed[0]) return;
                dismissed[0] = true;
                ApiClient.putPref(act,
                    "bcw_official_flash_seen_seq",
                    String.valueOf(seq));
                ApiClient.putPref(act,
                    "bcw_official_flash_checked", "1");
                // Clear onBack first, or navBack would run
                // this dismiss again instead of popping.
                screen.onBack = null;
                act.navBack();
            }
        };
        screen.onBack = new Runnable() {
            public void run() { dismiss.run(); }
        };
        String when = ApiClient.fmtDate(
            ApiClient.s(m, "createdAt"));
        final TextView line = screen.line(
            "Official message from BCW"
            + (when.isEmpty() ? "" : ", " + when)
            + ": " + body);
        line.setContentDescription("Official message from BCW"
            + (when.isEmpty() ? "" : ", " + when)
            + ": " + body + ". Tap to continue.");
        line.setClickable(true);
        line.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                Ui.activate(v, dismiss);
            }
        });
        screen.button("Copy message", new Ui.Action() {
            public void run() {
                ChatOptions.copy(act, screen, body);
            }
        });
        android.widget.LinearLayout linksBox =
            new android.widget.LinearLayout(act);
        linksBox.setOrientation(
            android.widget.LinearLayout.VERTICAL);
        screen.add(linksBox);
        addLinkStops(act, screen, linksBox, body);
        if (otherUnread > 0) {
            screen.line("There "
                + (otherUnread == 1
                    ? "is also 1 unread message"
                    : "are also " + otherUnread
                        + " unread messages")
                + " in Message Admin team.");
        }
        screen.button("Tap to continue", dismiss);
        screen.button("Back", dismiss);
        new Handler(Looper.getMainLooper()).postDelayed(
            new Runnable() {
                public void run() {
                    if (act.isCurrent(screen)) {
                        Ui.focusView(line);
                    }
                }
            }, 350);
        return screen;
    }

    // ---------- routing ----------
    static void saveUser(MainActivity act, JSONObject user) {
        if (user == null) return;
        String email = ApiClient.s(user, "email");
        String oldEmail = ApiClient.pref(act, "bcw_user_email");
        if (!email.isEmpty() && !oldEmail.isEmpty()
                && !email.equalsIgnoreCase(oldEmail)) {
            // A different account on this phone: never carry the
            // previous account's gender into the new one.
            ApiClient.putPref(act, "bcw_user_gender", "");
        }
        if (user.has("adminTag")) {
            ApiClient.putPrefBool(act, "bcw_admin_tag",
                ApiClient.b(user, "adminTag"));
        }
        // Linked Owner account (public app): drives Find a
        // member, Message Owner and never-excluded feature
        // access. Server confirms it; a different account
        // on this phone must never inherit it.
        if (user.has("isOwner") || user.has("adminRole")) {
            ApiClient.putPrefBool(act, "bcw_is_owner",
                ApiClient.b(user, "isOwner")
                    || "owner".equals(ApiClient.s(user,
                        "adminRole")));
        } else if (!email.isEmpty() && !oldEmail.isEmpty()
                && !email.equalsIgnoreCase(oldEmail)) {
            ApiClient.putPrefBool(act, "bcw_is_owner", false);
        }
        if (user.has("linkedAdmin")) {
            ApiClient.putPrefBool(act, "bcw_linked_admin",
                ApiClient.b(user, "linkedAdmin"));
        }
        if (user.has("updateTester")) {
            ApiClient.putPrefBool(act, "bcw_update_tester",
                ApiClient.b(user, "updateTester"));
        }
        JSONObject testerAccess = ApiClient.obj(user,
            "testerFeatureAccess");
        if (testerAccess.length() > 0) {
            for (String[] item : FeatureStates.ITEMS) {
                if (testerAccess.has(item[0])) {
                    ApiClient.putPrefBool(act,
                        "bcw_tester_feature_" + item[0]
                            .replace(':', '_').replace('-', '_'),
                        testerAccess.optBoolean(item[0], false));
                }
            }
        }
        if (user.has("emailChange")) {
            JSONObject ec = ApiClient.obj(user, "emailChange");
            ApiClient.putPref(act, "bcw_email_change_status",
                ApiClient.s(ec, "status"));
            ApiClient.putPref(act, "bcw_email_change_new_email",
                ApiClient.s(ec, "newEmail"));
        }
        ApiClient.putPref(act, "bcw_user_name", ApiClient.s(user, "name"));
        ApiClient.putPref(act, "bcw_user_email", email);
        String whatsapp = ApiClient.s(user, "whatsapp");
        if (!whatsapp.isEmpty()) {
            ApiClient.putPref(act, "bcw_user_whatsapp", whatsapp);
        }
        ApiClient.putPref(act, "bcw_user_city", ApiClient.s(user, "userCity"));
        String gender = ApiClient.s(user, "gender")
            .trim().toLowerCase(Locale.ENGLISH);
        if (!genderLabel(gender).isEmpty()) {
            ApiClient.putPref(act, "bcw_user_gender", gender);
        }
        // Empty server gender keeps the locally synced pref (the pref
        // is the source once POST /api/me/gender has succeeded).
    }

    // ---------- gender (register and one-time gate only) ----------
    static final String[][] GENDERS = {
        {"male", "Male"},
        {"female", "Female"},
        {"other", "Other"},
    };
    /** "Male" / "Female" / "Other", or "" for empty/unknown. */
    static String genderLabel(String value) {
        if (value == null) return "";
        String v = value.trim().toLowerCase(Locale.ENGLISH);
        for (String[] g : GENDERS) if (g[0].equals(v)) return g[1];
        return "";
    }
    private interface GenderPick { void pick(String value); }
    private static void paintGenderButtons(Button[] btns, String selected) {
        for (int i = 0; i < GENDERS.length && i < btns.length; i++) {
            if (btns[i] == null) continue;
            boolean sel = GENDERS[i][0].equals(selected);
            String text = GENDERS[i][1] + (sel ? ", selected" : "");
            btns[i].setText(text);
            // Content description pinned to the same words, the
            // selected state set on the node itself, and bold text
            // for low-vision sighted users (light and dark mode):
            // "selected" must be perceivable every way, not only
            // as a text suffix.
            btns[i].setContentDescription(text);
            btns[i].setSelected(sel);
            btns[i].setTypeface(sel
                ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            btns[i].setImportantForAccessibility(
                View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        }
    }
    /** Heading + buttons of one gender selector, kept together so
     *  validation errors can move focus back to the heading. */
    private static final class GenderSection {
        final TextView heading;
        final Button[] buttons;
        GenderSection(TextView heading, Button[] buttons) {
            this.heading = heading;
            this.buttons = buttons;
        }
    }
    /** Always bilingual, so the heading is recognised whatever
     *  language was picked; a third language's word follows. */
    private static String genderHeading(MainActivity act) {
        String g = Lang.t(act, "gender");
        if ("Gender".equals(g) || "\u062c\u0646\u0633".equals(g)) {
            return "Gender, \u062c\u0646\u0633";
        }
        return "Gender, \u062c\u0646\u0633, " + g;
    }
    /**
     * The one gender selector used by register, the one-time gate
     * and profile: heading, hint, then Male / Female / Other as
     * plain separate buttons, each its own swipe stop. Swipe order
     * is pinned explicitly (previous control -> heading -> hint ->
     * Male -> Female -> Other) instead of left to geometry inside
     * the ScrollView: on some phones (small screen, large font or
     * display scaling, keyboard open, Jieshuo/CSR/older TalkBack)
     * swiping paged straight past this section to the fields and
     * Create button below, and registration then only said
     * "select gender" with no way to reach it (2026-12-18).
     * Tapping selects; the selected label gains ", selected",
     * turns bold, and is announced.
     */
    private static GenderSection addGenderSection(
            final Ui.Screen screen, String headingText,
            String hintText, final String[] selected,
            final GenderPick pick, View after) {
        TextView heading = screen.subheadingStop(headingText);
        heading.setImportantForAccessibility(
            View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        Ui.traversalAfter(heading, after);
        View prev = heading;
        if (hintText != null && !hintText.isEmpty()) {
            TextView hint = screen.hintStop(hintText);
            Ui.traversalAfter(hint, prev);
            prev = hint;
        }
        final Button[] btns = new Button[GENDERS.length];
        for (int i = 0; i < GENDERS.length; i++) {
            final String value = GENDERS[i][0];
            final String label = GENDERS[i][1];
            btns[i] = screen.button(label, new Ui.Action() {
                public void run() {
                    selected[0] = value;
                    paintGenderButtons(btns, selected[0]);
                    screen.announce(label + ", selected");
                    if (pick != null) pick.pick(value);
                }
            });
            Ui.traversalAfter(btns[i], prev);
            prev = btns[i];
        }
        paintGenderButtons(btns, selected[0]);
        return new GenderSection(heading, btns);
    }

    /**
     * One-time mandatory gender screen for already-registered users
     * whose gender is not set yet (owner rule, 2026-12-17). Shown
     * before home/waiting on app open; Back does not bypass it.
     * Tapping a choice syncs POST /api/me/gender, saves the pref and
     * opens the app; with the pref saved it never shows again.
     */
    public static Ui.Screen genderGate(final MainActivity act,
                                       final String status) {
        final Ui.Screen screen = new Ui.Screen(act, "Gender, \u062c\u0646\u0633");
        TextView intro = screen.line(
            "Please select your gender. This is asked only once. "
            + "\u0628\u0631\u0627\u06c1 \u06a9\u0631\u0645 \u0627\u067e\u0646\u06cc "
            + "\u062c\u0646\u0633 \u0645\u0646\u062a\u062e\u0628 \u06a9\u0631\u06cc\u06ba\u06d4 "
            + "\u06cc\u06c1 \u0635\u0631\u0641 \u0627\u06cc\u06a9 \u0628\u0627\u0631 "
            + "\u067e\u0648\u0686\u06be\u0627 \u062c\u0627\u062a\u0627 \u06c1\u06d2\u06d4");
        final String[] selected = {""};
        final Button[][] holder = new Button[1][];
        final GenderSection[] section = new GenderSection[1];
        section[0] = addGenderSection(screen, genderHeading(act),
            "Choose Male, Female or Other. Tap your gender to "
            + "save it. \u0645\u0631\u062f\u060c \u0639\u0648\u0631\u062a \u06cc\u0627 "
            + "\u062f\u06cc\u06af\u0631 \u0645\u0646\u062a\u062e\u0628 \u06a9\u0631\u06cc\u06ba\u06d4",
            selected, new GenderPick() {
            public void pick(final String value) {
                for (Button b : holder[0]) b.setEnabled(false);
                screen.info("Saving, please wait");
                ApiClient.post(act, "/api/me/gender",
                    ApiClient.body("gender", value),
                    new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            ApiClient.putPref(act, "bcw_user_gender", value);
                            JSONObject user = ApiClient.obj(data, "user");
                            if (user.length() > 0) saveUser(act, user);
                            ApiClient.putPref(act, "bcw_user_gender", value);
                            act.navReset(new Ui.Factory() {
                                public Ui.Screen create() {
                                    return "approved".equals(status)
                                        ? home(act) : waiting(act);
                                }
                            });
                            act.announceCurrent("Gender saved: "
                                + genderLabel(value) + ".");
                        }
                        public void onError(ApiClient.ApiException e) {
                            for (Button b : holder[0]) b.setEnabled(true);
                            selected[0] = "";
                            paintGenderButtons(holder[0], selected[0]);
                            screen.err(e.getMessage()
                                + " Please tap your gender again. "
                                + "\u0628\u0631\u0627\u06c1 \u06a9\u0631\u0645 "
                                + "\u0627\u067e\u0646\u06cc \u062c\u0646\u0633 "
                                + "\u067e\u0631 \u062f\u0648\u0628\u0627\u0631\u06c1 "
                                + "\u0679\u06cc\u067e \u06a9\u0631\u06cc\u06ba\u06d4");
                            Ui.focusForAccessibility(
                                section[0].heading, 700);
                        }
                    });
            }
        }, intro);
        holder[0] = section[0].buttons;
        // Status below the options, so the pinned swipe order
        // intro -> heading -> hint -> Male -> Female -> Other is
        // never interrupted; errors still announce from here.
        screen.placeStatus();
        screen.onBack = new Runnable() {
            public void run() {
                screen.err("Please select your gender first. "
                    + "\u0628\u0631\u0627\u06c1 \u06a9\u0631\u0645 \u067e\u06c1\u0644\u06d2 "
                    + "\u0627\u067e\u0646\u06cc \u062c\u0646\u0633 "
                    + "\u0645\u0646\u062a\u062e\u0628 \u06a9\u0631\u06cc\u06ba\u06d4");
                Ui.focusForAccessibility(section[0].heading, 700);
            }
        };
        return screen;
    }

    // ---------- country dial code for the WhatsApp field ----------
    private static final String[][] DIAL_CODES = {
        {"PK", "92", "300 1234567"}, {"IN", "91", "98765 43210"},
        {"BD", "880", "1712 345678"}, {"AE", "971", "50 123 4567"},
        {"SA", "966", "50 123 4567"}, {"GB", "44", "7400 123456"},
        {"US", "1", "202 555 0123"}, {"AF", "93", "70 123 4567"},
        {"NP", "977", "9841 234567"}, {"LK", "94", "71 234 5678"},
    };
    /** SIM country, then network country, then locale, then timezone. */
    private static String detectCountryIso(MainActivity act) {
        try {
            TelephonyManager tm = (TelephonyManager)
                act.getSystemService(android.content.Context.TELEPHONY_SERVICE);
            if (tm != null) {
                String iso = tm.getSimCountryIso();
                if (iso != null && iso.length() == 2) {
                    return iso.toUpperCase(Locale.ENGLISH);
                }
                iso = tm.getNetworkCountryIso();
                if (iso != null && iso.length() == 2) {
                    return iso.toUpperCase(Locale.ENGLISH);
                }
            }
        } catch (Exception ignored) {}
        String locale = Locale.getDefault().getCountry();
        if (locale != null && locale.length() == 2) {
            return locale.toUpperCase(Locale.ENGLISH);
        }
        String tz = TimeZone.getDefault().getID();
        String[][] byTz = {
            {"Asia/Karachi", "PK"}, {"Asia/Kolkata", "IN"},
            {"Asia/Calcutta", "IN"}, {"Asia/Dhaka", "BD"},
            {"Asia/Dubai", "AE"}, {"Asia/Riyadh", "SA"},
            {"Europe/London", "GB"}, {"Asia/Kabul", "AF"},
            {"Asia/Kathmandu", "NP"}, {"Asia/Colombo", "LK"},
            {"America/New_York", "US"}, {"America/Chicago", "US"},
            {"America/Denver", "US"}, {"America/Los_Angeles", "US"},
            {"America/Anchorage", "US"}, {"Pacific/Honolulu", "US"},
        };
        for (String[] row : byTz) if (row[0].equals(tz)) return row[1];
        return "PK";
    }
    /** {dial code, example subscriber part}; default Pakistan +92. */
    private static String[] dialFor(String iso) {
        for (String[] row : DIAL_CODES) {
            if (row[0].equals(iso)) return new String[]{row[1], row[2]};
        }
        return new String[]{"92", "300 1234567"};
    }
    private static boolean isGmail(String email) {
        String em = email == null ? "" : email.trim().toLowerCase(Locale.ENGLISH);
        if (!em.endsWith("@gmail.com")) return false;
        String local = em.substring(0, em.length() - "@gmail.com".length());
        return !local.isEmpty() && local.indexOf('@') < 0
            && local.indexOf(' ') < 0;
    }
    private static String statusOf(JSONObject user) {
        String s = ApiClient.s(user, "status").toLowerCase(Locale.ENGLISH);
        if (s.equals("approved") || s.equals("active")) return "approved";
        if (s.equals("blocked") || s.equals("banned")) return "blocked";
        if (s.equals("unverified")) return "unverified";
        return "waiting";
    }
    /** Route after login/register/verify/me, exactly like the web app. */
    static void routeAfterAuth(final MainActivity act, JSONObject data) {
        JSONObject user = ApiClient.obj(data, "user");
        String token = ApiClient.s(data, "token");
        if (!token.isEmpty()) ApiClient.setToken(act, token);
        String announcement = ApiClient.s(data, "announcement");
        ApiClient.putPref(act, "bcw_announcement", announcement);
        ApiClient.putPref(act, "bcw_tester_update_notice",
            ApiClient.s(data, "testerUpdateNotice"));
        InterfaceConfig.cache(act,
            ApiClient.obj(data, "extraControls"));
        saveUser(act, user);
        final String status = statusOf(user);
        // Cached for offline launch: an approved user with a saved
        // token opens home/tools without internet (see boot()).
        ApiClient.putPref(act, "bcw_user_status", status);
        boolean needsGender = (status.equals("approved")
                || status.equals("waiting"))
            && genderLabel(ApiClient.s(user, "gender")).isEmpty()
            && genderLabel(ApiClient.pref(act, "bcw_user_gender")).isEmpty()
            && !ApiClient.token(act).isEmpty();
        if (needsGender) {
            // Already-registered user, gender not set: one-time
            // blocking screen before home/waiting, never again after.
            act.navReset(new Ui.Factory() {
                public Ui.Screen create() { return genderGate(act, status); }
            });
        } else if (status.equals("approved")) {
            act.navReset(new Ui.Factory() {
                public Ui.Screen create() { return home(act); }
            });
            // Gmail change approved while the app was closed:
            // the code screen opens on top of Home at once, so
            // there is no searching for where to type the code.
            // Back returns to Home; the same button stays there.
            if ("approved".equals(ApiClient.pref(act,
                    "bcw_email_change_status"))) {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return gmailChange(act);
                    }
                });
                act.announceCurrent("Your Gmail change is "
                    + "approved. Enter the code sent to your "
                    + "new Gmail. The code is valid for 24 hours.");
            } else {
                // Notification tapped before login/boot: open
                // its section now, on top of Home.
                act.openPendingSectionLater();
            }
        } else if (status.equals("blocked")) {
            ApiClient.setToken(act, "");
                ApiClient.putPref(act, "bcw_user_status", "");
            act.navReset(new Ui.Factory() {
                public Ui.Screen create() { return login(act); }
            });
            act.announceCurrent("Your account is blocked. Please "
                + "contact Blind Communication World. "
                + "\u0622\u067e \u06a9\u0627 \u0627\u06a9\u0627\u0624\u0646\u0679 \u0628\u0644\u0627\u06a9 \u06c1\u06d2\u06d4 \u0628\u0631\u0627\u06c1 \u06a9\u0631\u0645 Blind Communication World \u0633\u06d2 \u0631\u0627\u0628\u0637\u06c1 \u06a9\u0631\u06cc\u06ba\u06d4");
        } else if (status.equals("unverified")) {
            String email = ApiClient.s(user, "email");
            if (!email.isEmpty()) ApiClient.putPref(act, "bcw_pending_email", email);
            act.navReset(new Ui.Factory() {
                public Ui.Screen create() { return verify(act, ""); }
            });
        } else {
            act.navReset(new Ui.Factory() {
                public Ui.Screen create() { return waiting(act); }
            });
        }
    }

    /** First main screen: remembered login check, or login. */
    public static Ui.Screen boot(final MainActivity act) {
        if (ApiClient.token(act).isEmpty()) return login(act);
        // Instant start: last known own account opens Home at
        // once, as the very first screen (no loading screen,
        // no second build); the fresh check below only
        // re-routes if the status actually changed
        // (blocked/waiting/401 still act). The one-time gender
        // ask and an approved Gmail change keep the old route.
        // Instant first paint (owner report 2026-12-24: main
        // app slower than Admin): decide direct Home from the
        // plain saved flags only. Decrypting the cached /api/me
        // (Keystore) before first paint made cold start wait;
        // Admin paints from plain remembered rights at once.
        // The fresh /api/me below still re-routes on any real
        // status change (blocked/waiting/401/gender/Gmail).
        final String savedStatus =
            ApiClient.pref(act, "bcw_user_status");
        boolean directHome = "approved".equals(savedStatus)
            && !genderLabel(ApiClient.pref(act,
                "bcw_user_gender")).isEmpty()
            && !"approved".equals(ApiClient.pref(act,
                "bcw_email_change_status"));
        final JSONObject cachedMe = directHome ? null
            : ApiClient.cached(act, "/api/me");
        final String cachedStatus = directHome ? "approved"
            : cachedMe == null ? savedStatus
            : statusOf(ApiClient.obj(cachedMe, "user"));
        final Ui.Screen screen = directHome ? home(act)
            : new Ui.Screen(act, "BCW Tools Pro");
        if (!directHome) screen.loading();
        // Notification tap on a cold start opens its section
        // over the instant Home (was lost on this path).
        if (directHome) act.openPendingSectionLater();
        if (!directHome && cachedMe != null
                && "approved".equals(cachedStatus)) {
            act.runOnUiThread(new Runnable() {
                public void run() {
                    if (act.isCurrent(screen)) routeAfterAuth(act, cachedMe);
                }
            });
        }
        ApiClient.get(act, "/api/me", true, new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                String fresh = statusOf(ApiClient.obj(data, "user"));
                if ("approved".equals(cachedStatus)
                        && "approved".equals(fresh)) {
                    // Already home from cache; refresh saved own
                    // details quietly, do not rebuild or move
                    // focus -- unless a Gmail change was approved
                    // while the app was closed, in which case the
                    // code screen must be clear at once.
                    String cachedEc = cachedMe == null ? ""
                        : ApiClient.s(ApiClient.obj(
                            ApiClient.obj(cachedMe, "user"),
                            "emailChange"), "status");
                    saveUser(act, ApiClient.obj(data, "user"));
                    ApiClient.putPref(act, "bcw_announcement",
                        ApiClient.s(data, "announcement"));
                    ApiClient.putPref(act,
                        "bcw_tester_update_notice",
                        ApiClient.s(data, "testerUpdateNotice"));
                    InterfaceConfig.cache(act,
                        ApiClient.obj(data, "extraControls"));
                    if ("approved".equals(ApiClient.pref(act,
                            "bcw_email_change_status"))
                            && !"approved".equals(cachedEc)) {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return gmailChange(act);
                            }
                        });
                        act.announceCurrent("Your Gmail change "
                            + "is approved. Enter the code sent "
                            + "to your new Gmail. The code is "
                            + "valid for 24 hours.");
                    }
                    return;
                }
                routeAfterAuth(act, data);
            }
            public void onError(ApiClient.ApiException e) {
                if ("approved".equals(cachedStatus) && e.status != 401) {
                    return; // already home from cache; stay there
                }
                if (e.status == 401) {
                    ApiClient.setToken(act, "");
                ApiClient.putPref(act, "bcw_user_status", "");
                    act.navReset(new Ui.Factory() {
                        public Ui.Screen create() { return login(act); }
                    });
                } else if (e.status == 0
                        && "approved".equals(
                            ApiClient.pref(act, "bcw_user_status"))) {
                    // Offline, previously approved on this phone:
                    // open home directly. Tools and File Manager work
                    // on the phone; chat/YouTube say they need
                    // internet. Approval is re-checked next time the
                    // server answers (401/blocked still log out).
                    act.navReset(new Ui.Factory() {
                        public Ui.Screen create() {
                            return home(act, true);
                        }
                    });
                    act.announceCurrent("You are offline. Opening "
                        + "BCW Tools Pro on this phone.");
                } else {
                    // Offline with a remembered login: offer retry instead
                    // of throwing the user back to typing a password.
                    Ui.Screen err = new Ui.Screen(act, "BCW Tools Pro");
                    err.line(e.getMessage());
                    err.button("Try again", new Ui.Action() {
                        public void run() {
                            act.navReset(new Ui.Factory() {
                                public Ui.Screen create() { return boot(act); }
                            });
                        }
                    });
                    err.button("Go to log in", new Ui.Action() {
                        public void run() {
                            act.navReset(new Ui.Factory() {
                                public Ui.Screen create() { return login(act); }
                            });
                        }
                    });
                    act.navResetScreen(err);
                }
            }
        });
        return screen;
    }

    /** Show/hide password button: on another phone the
     *  keyboard can change a letter or add a space, and the
     *  password field only speaks dots, so the member needs a
     *  way to check exactly what was typed. */
    private static void addShowPassword(final Ui.Screen screen,
            final EditText... fields) {
        final boolean[] shown = {false};
        final Button[] holder = new Button[1];
        holder[0] = screen.button("Show password",
            new Ui.Action() {
                public void run() {
                    shown[0] = !shown[0];
                    for (EditText f : fields) {
                        int sel = f.getSelectionStart();
                        f.setInputType(shown[0]
                            ? android.text.InputType.TYPE_CLASS_TEXT
                                | android.text.InputType
                                    .TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                            : Ui.INPUT_PASSWORD);
                        try {
                            f.setSelection(Math.max(0,
                                Math.min(sel,
                                    f.getText().length())));
                        } catch (Exception ignored) {}
                    }
                    Ui.relabel(holder[0], shown[0]
                        ? "Hide password" : "Show password");
                    screen.announce(shown[0]
                        ? "Password shown. Swipe to the password "
                            + "box to hear it."
                        : "Password hidden.");
                }
            });
    }

    // ---------- login / register / verify / waiting / forgot ----------
    public static Ui.Screen login(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, Lang.t(act, "login"));
        screen.hint("Log in with your email or WhatsApp number and "
            + "your password. If you have no account yet, tap No "
            + "account yet? Register. If you forgot your password, "
            + "tap Forgot password. "
            + "\u0627\u067e\u0646\u06d2 \u0627\u06cc \u0645\u06cc\u0644 \u06cc\u0627 WhatsApp \u0646\u0645\u0628\u0631 \u0627\u0648\u0631 \u067e\u0627\u0633 \u0648\u0631\u0688 \u0633\u06d2 \u0644\u0627\u06af \u0627\u0646 \u06a9\u0631\u06cc\u06ba\u06d4 \u0627\u06af\u0631 \u0627\u06a9\u0627\u0624\u0646\u0679 \u0646\u06c1\u06cc\u06ba \u06c1\u06d2 \u062a\u0648 No account yet? Register \u067e\u0631 \u0679\u06cc\u067e \u06a9\u0631\u06cc\u06ba\u06d4 \u067e\u0627\u0633 \u0648\u0631\u0688 \u0628\u06be\u0648\u0644 \u06af\u0626\u06d2 \u06c1\u06cc\u06ba \u062a\u0648 Forgot password \u0627\u0633\u062a\u0639\u0645\u0627\u0644 \u06a9\u0631\u06cc\u06ba\u06d4");
        final int communityEnd = screen.childCount();
        final int languageStart = screen.childCount();
        Lang.addButton(screen, new Ui.Factory() {
            public Ui.Screen create() { return login(act); }
        });
        final EditText identifier = screen.field(
            Lang.t(act, "emailOrWhatsapp"), Ui.INPUT_EMAIL);
        final EditText password = screen.field(
            Lang.t(act, "password"), Ui.INPUT_PASSWORD);
        addShowPassword(screen, password);
        screen.placeStatus();
        final Button[] loginBtn = new Button[1];
        loginBtn[0] = screen.button(Lang.t(act, "login"), new Ui.Action() {
            public void run() {
                final String id = identifier.getText().toString().trim();
                String pass = password.getText().toString();
                if (id.isEmpty() || pass.isEmpty()) {
                    screen.err("Write your email or WhatsApp number "
                        + "and your password. "
                        + "\u0627\u067e\u0646\u0627 \u0627\u06cc \u0645\u06cc\u0644 \u06cc\u0627 WhatsApp \u0646\u0645\u0628\u0631 \u0627\u0648\u0631 \u067e\u0627\u0633 \u0648\u0631\u0688 \u0644\u06a9\u06be\u06cc\u06ba\u06d4");
                    return;
                }
                if (id.contains("@")) ApiClient.putPref(act, "bcw_pending_email", id);
                final String idValue = id;
                final String passValue = pass;
                VpnCheck.checkBeforeSubmit(act, screen, new Runnable() {
                    public void run() { submitLogin(act, screen, loginBtn[0],
                        idValue, passValue); }
                });
            }
        });
        screen.button(Lang.t(act, "forgotPassword"), new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() { return forgot(act); }
                });
            }
        });
        screen.button(Lang.t(act, "noAccount"), new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() { return register(act); }
                });
            }
        });
        return screen;
    }
    private static void submitLogin(final MainActivity act,
                                    final Ui.Screen screen,
                                    final Button loginBtn,
                                    String id, String pass) {
        JSONObject payload = ApiClient.withDevice(act,
            ApiClient.body("identifier", id, "password", pass));
        screen.busy(loginBtn, true);
        screen.info("Logging in, please wait");
        ApiClient.postNoAuth(act, "/api/auth/login", payload,
            new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    if (ApiClient.b(data, "mustSetNewPassword")) {
                        final String tempToken =
                            ApiClient.s(data, "tempToken");
                        act.navReset(new Ui.Factory() {
                            public Ui.Screen create() {
                                return setNewPasswordAfterTemp(
                                    act, tempToken);
                            }
                        });
                        act.announceCurrent(ApiClient.s(data,
                            "message"));
                        return;
                    }
                    routeAfterAuth(act, data);
                }
                public void onError(ApiClient.ApiException e) {
                    screen.busy(loginBtn, false);
                    if ("unverified".equals(e.extra("status"))) {
                        String email = e.extra("email");
                        if (!email.isEmpty()) {
                            ApiClient.putPref(act, "bcw_pending_email", email);
                        }
                        final String msg = e.getMessage();
                        act.navReset(new Ui.Factory() {
                            public Ui.Screen create() { return verify(act, msg); }
                        });
                    } else {
                        screen.err(e.getMessage());
                    }
                }
            });
    }
    public static Ui.Screen register(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, Lang.t(act, "register"));
        screen.hint("Create your account. After registering, a "
            + "verification code will be sent to your email. Then "
            + "your account waits for admin approval before the app "
            + "opens. "
            + "\u0627\u067e\u0646\u0627 \u0627\u06a9\u0627\u0624\u0646\u0679 \u0628\u0646\u0627\u0626\u06cc\u06ba\u06d4 \u0631\u062c\u0633\u0679\u0631\u06cc\u0634\u0646 \u06a9\u06d2 \u0628\u0639\u062f \u0622\u067e \u06a9\u06d2 \u0627\u06cc \u0645\u06cc\u0644 \u067e\u0631 \u062a\u0635\u062f\u06cc\u0642\u06cc \u06a9\u0648\u0688 \u0628\u06be\u06cc\u062c\u0627 \u062c\u0627\u0626\u06d2 \u06af\u0627\u06d4 \u067e\u06be\u0631 \u0627\u06cc\u067e \u06a9\u06be\u0644\u0646\u06d2 \u0633\u06d2 \u067e\u06c1\u0644\u06d2 \u0627\u06a9\u0627\u0624\u0646\u0679 \u0627\u06cc\u0688\u0645\u0646 \u06a9\u06cc \u0645\u0646\u0638\u0648\u0631\u06cc \u06a9\u0627 \u0627\u0646\u062a\u0638\u0627\u0631 \u06a9\u0631\u06d2 \u06af\u0627\u06d4");
        final int communityEnd = screen.childCount();
        final int languageStart = screen.childCount();
        Lang.addButton(screen, new Ui.Factory() {
            public Ui.Screen create() { return register(act); }
        });
        final EditText name = screen.field(
            Lang.t(act, "fullName"), Ui.INPUT_TEXT,
            "Write your real full name. This name is shown in "
                + "public chat. "
                + "\u0627\u067e\u0646\u0627 \u0627\u0635\u0644 \u0645\u06a9\u0645\u0644 \u0646\u0627\u0645 \u0644\u06a9\u06be\u06cc\u06ba\u06d4 \u06cc\u06c1\u06cc \u0646\u0627\u0645 Public chat \u0645\u06cc\u06ba \u0646\u0638\u0631 \u0622\u0626\u06d2 \u06af\u0627\u06d4");
        final EditText email = screen.field(
            Lang.t(act, "email"), Ui.INPUT_EMAIL,
            "Use a Gmail address ending in @gmail.com. The "
                + "verification code will be sent to this email. "
                + "\u0635\u0631\u0641 Gmail \u0627\u06cc\u0688\u0631\u06cc\u0633 "
                + "\u0627\u0633\u062a\u0639\u0645\u0627\u0644 \u06a9\u0631\u06cc\u06ba\u06d4 "
                + "\u0627\u0633 \u0627\u06cc \u0645\u06cc\u0644 \u067e\u0631 \u062a\u0635\u062f\u06cc\u0642\u06cc \u06a9\u0648\u0688 \u0628\u06be\u06cc\u062c\u0627 \u062c\u0627\u0626\u06d2 \u06af\u0627\u06d4");
        final String[] dial = dialFor(detectCountryIso(act));
        final String whatsappExample = "+" + dial[0] + " " + dial[1];
        final EditText whatsapp = screen.field(
            Lang.t(act, "whatsappNumber"), Ui.INPUT_PHONE,
            "Write full number with country code, for example "
                + whatsappExample + ". Your WhatsApp number is "
                + "never shown to other members. "
                + "\u0627\u067e\u0646\u0627 \u0645\u06a9\u0645\u0644 \u0646\u0645\u0628\u0631 \u0645\u0644\u06a9 \u06a9\u06d2 \u06a9\u0648\u0688 \u06a9\u06d2 \u0633\u0627\u062a\u06be \u0644\u06a9\u06be\u06cc\u06ba\u06d4 \u0622\u067e \u06a9\u0627 WhatsApp \u0646\u0645\u0628\u0631 \u062f\u0648\u0633\u0631\u06d2 \u0645\u0645\u0628\u0631\u0632 \u06a9\u0648 \u06a9\u0628\u06be\u06cc \u0646\u06c1\u06cc\u06ba \u062f\u06a9\u06be\u0627\u06cc\u0627 \u062c\u0627\u062a\u0627\u06d4");
        whatsapp.setText("+" + dial[0]);
        whatsapp.setSelection(whatsapp.getText().length());
        final String[] selectedGender = {""};
        // Pinned swipe order after the WhatsApp field, before the
        // city/password fields and Create account below.
        final GenderSection gender = addGenderSection(screen,
            genderHeading(act),
            "Choose your gender: Male, Female or Other. "
            + "This is asked only once. "
            + "\u0627\u067e\u0646\u06cc \u062c\u0646\u0633 \u0645\u0646\u062a\u062e\u0628 \u06a9\u0631\u06cc\u06ba: \u0645\u0631\u062f\u060c \u0639\u0648\u0631\u062a \u06cc\u0627 \u062f\u06cc\u06af\u0631\u06d4 \u06cc\u06c1 \u0635\u0631\u0641 \u0627\u06cc\u06a9 \u0628\u0627\u0631 \u067e\u0648\u0686\u06be\u0627 \u062c\u0627\u062a\u0627 \u06c1\u06d2\u06d4",
            selectedGender, null, whatsapp);
        final EditText city = screen.field(Lang.t(act, "yourCity"),
            Ui.INPUT_TEXT,
            "Optional. You can leave it empty. "
                + "\u0627\u062e\u062a\u06cc\u0627\u0631\u06cc \u06c1\u06d2\u06d4 \u062e\u0627\u0644\u06cc \u0628\u06be\u06cc \u0686\u06be\u0648\u0691 \u0633\u06a9\u062a\u06d2 \u06c1\u06cc\u06ba\u06d4");
        final EditText password = screen.field(
            Lang.t(act, "password"), Ui.INPUT_PASSWORD,
            "Password must be at least 8 characters long. Do not "
                + "tell your password to anyone. "
                + "\u067e\u0627\u0633 \u0648\u0631\u0688 \u06a9\u0645 \u0627\u0632 \u06a9\u0645 8 \u062d\u0631\u0648\u0641 \u06a9\u0627 \u06c1\u0648\u0646\u0627 \u0686\u0627\u06c1\u06cc\u06d2\u06d4 \u067e\u0627\u0633 \u0648\u0631\u0688 \u06a9\u0633\u06cc \u06a9\u0648 \u0646\u06c1 \u0628\u062a\u0627\u0626\u06cc\u06ba\u06d4");
        final EditText password2 = screen.field(
            Lang.t(act, "repeatPassword"), Ui.INPUT_PASSWORD,
            "Type the same password again. "
                + "\u0648\u06c1\u06cc \u067e\u0627\u0633 \u0648\u0631\u0688 \u062f\u0648\u0628\u0627\u0631\u06c1 \u0644\u06a9\u06be\u06cc\u06ba\u06d4");
        addShowPassword(screen, password, password2);
        screen.placeStatus();
        final Button[] btn = new Button[1];
        btn[0] = screen.button(Lang.t(act, "createAccount"), new Ui.Action() {
            public void run() {
                String n = name.getText().toString().trim();
                final String em = email.getText().toString().trim();
                String wa = whatsapp.getText().toString().trim();
                String pass = password.getText().toString();
                if (n.isEmpty() || em.isEmpty() || wa.isEmpty() || pass.isEmpty()) {
                    screen.err("Write your full name, email, WhatsApp "
                        + "number and password. "
                        + "\u0627\u067e\u0646\u0627 \u0645\u06a9\u0645\u0644 \u0646\u0627\u0645\u060c \u0627\u06cc \u0645\u06cc\u0644\u060c WhatsApp \u0646\u0645\u0628\u0631 \u0627\u0648\u0631 \u067e\u0627\u0633 \u0648\u0631\u0688 \u0644\u06a9\u06be\u06cc\u06ba\u06d4");
                    return;
                }
                if (!isGmail(em)) {
                    screen.err("Please use a Gmail address ending in "
                        + "@gmail.com. \u0628\u0631\u0627\u06c1 \u06a9\u0631\u0645 "
                        + "\u0635\u0631\u0641 Gmail \u0627\u06cc\u0688\u0631\u06cc\u0633 "
                        + "\u0627\u0633\u062a\u0639\u0645\u0627\u0644 \u06a9\u0631\u06cc\u06ba "
                        + "\u062c\u0648 @gmail.com \u067e\u0631 \u062e\u062a\u0645 \u06c1\u0648\u06d4");
                    email.requestFocus();
                    return;
                }
                if (selectedGender[0].isEmpty()) {
                    screen.err("Please choose your gender: Male, Female "
                        + "or Other. \u0628\u0631\u0627\u06c1 \u06a9\u0631\u0645 "
                        + "\u0627\u067e\u0646\u06cc \u062c\u0646\u0633 "
                        + "\u0645\u0646\u062a\u062e\u0628 \u06a9\u0631\u06cc\u06ba: "
                        + "\u0645\u0631\u062f\u060c \u0639\u0648\u0631\u062a "
                        + "\u06cc\u0627 \u062f\u06cc\u06af\u0631\u06d4");
                    // Promised popup (owner report 2026-12-21:
                    // on some phones the gender section is
                    // still not reached by swiping and no popup
                    // appeared). A system dialog is in front of
                    // every screen size/company: TalkBack lands
                    // on it, Male/Female/Other are plain list
                    // items, tapping one selects it and returns
                    // here with the choice announced. The
                    // in-form buttons stay as the normal path.
                    final String[] labels = new String[GENDERS.length];
                    for (int i = 0; i < GENDERS.length; i++) {
                        labels[i] = GENDERS[i][1];
                    }
                    new AlertDialog.Builder(act)
                        .setTitle("Gender, \u062c\u0646\u0633")
                        .setItems(labels,
                            new DialogInterface.OnClickListener() {
                                public void onClick(
                                        DialogInterface d, int which) {
                                    selectedGender[0] =
                                        GENDERS[which][0];
                                    paintGenderButtons(
                                        gender.buttons,
                                        selectedGender[0]);
                                    screen.announce(
                                        GENDERS[which][1]
                                        + ", selected. Now tap "
                                        + "Create account.");
                                }
                            })
                        .setNegativeButton("Cancel", null)
                        .show();
                    return;
                }
                if (wa.replaceAll("[^0-9]", "").length() < 8) {
                    screen.err("Write your full WhatsApp number with "
                        + "country code, for example " + whatsappExample
                        + ". \u0627\u067e\u0646\u0627 \u0645\u06a9\u0645\u0644 WhatsApp "
                        + "\u0646\u0645\u0628\u0631 \u0645\u0644\u06a9 \u06a9\u06d2 "
                        + "\u06a9\u0648\u0688 \u06a9\u06d2 \u0633\u0627\u062a\u06be "
                        + "\u0644\u06a9\u06be\u06cc\u06ba\u06d4");
                    whatsapp.requestFocus();
                    return;
                }
                if (pass.length() < 8) {
                    screen.err("Password must be at least 8 characters "
                        + "long. Please make it longer. "
                        + "\u067e\u0627\u0633 \u0648\u0631\u0688 \u06a9\u0645 \u0627\u0632 \u06a9\u0645 8 \u062d\u0631\u0648\u0641 \u06a9\u0627 \u06c1\u0648\u0646\u0627 \u0686\u0627\u06c1\u06cc\u06d2\u06d4 \u0627\u0633\u06d2 \u0644\u0645\u0628\u0627 \u06a9\u0631\u06cc\u06ba\u06d4");
                    password.requestFocus();
                    return;
                }
                if (!pass.equals(password2.getText().toString())) {
                    screen.err("The two passwords do not match. "
                        + "Please type them again. "
                        + "\u062f\u0648\u0646\u0648\u06ba \u067e\u0627\u0633 \u0648\u0631\u0688 \u0627\u06cc\u06a9 \u062c\u06cc\u0633\u06d2 \u0646\u06c1\u06cc\u06ba \u06c1\u06cc\u06ba\u06d4 \u062f\u0648\u0628\u0627\u0631\u06c1 \u0644\u06a9\u06be\u06cc\u06ba\u06d4");
                    return;
                }
                final JSONObject payload = ApiClient.withDevice(act,
                    ApiClient.body(
                        "name", n, "email", em, "whatsapp", wa,
                        "password", pass, "gender", selectedGender[0],
                        "city", city.getText().toString().trim()));
                VpnCheck.checkBeforeSubmit(act, screen, new Runnable() {
                    public void run() {
                screen.busy(btn[0], true);
                screen.info("Creating account, please wait");
                ApiClient.postNoAuth(act, "/api/auth/register", payload,
                    new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            ApiClient.putPref(act, "bcw_pending_email", em);
                            String token = ApiClient.s(data, "token");
                            if (!token.isEmpty()) ApiClient.setToken(act, token);
                            saveUser(act, ApiClient.obj(data, "user"));
                            ApiClient.putPref(act, "bcw_user_gender",
                                selectedGender[0]);
                            if (statusOf(ApiClient.obj(data, "user")).equals("approved")
                                    && !token.isEmpty()) {
                                routeAfterAuth(act, data);
                            } else {
                                final String msg = ApiClient.b(data, "emailSent")
                                    ? "" : ApiClient.s(data, "message");
                                act.navReset(new Ui.Factory() {
                                    public Ui.Screen create() { return verify(act, msg); }
                                });
                            }
                        }
                        public void onError(ApiClient.ApiException e) {
                            screen.busy(btn[0], false);
                            screen.err(e.getMessage());
                        }
                    });
                    }
                });
            }
        });
        screen.button(Lang.t(act, "haveAccount"), new Ui.Action() {
            public void run() {
                act.navReset(new Ui.Factory() {
                    public Ui.Screen create() { return login(act); }
                });
            }
        });
        return screen;
    }

    /** Code only + Verify + Send a new code. Nothing else asked again. */
    public static Ui.Screen verify(final MainActivity act, String initialMessage) {
        final Ui.Screen screen = new Ui.Screen(act, Lang.t(act, "verifyTitle"));
        screen.line("We sent a 6-digit code to your email. Enter "
            + "the code, then tap Verify. If you cannot find the "
            + "email, check your Spam or Junk folder and All "
            + "Mail, and search your email for BCW Tools Pro. "
            + "If you find it in Spam, mark it Not spam so the "
            + "next code comes to your inbox. Or tap Send "
            + "a new code. "
            + "\u06c1\u0645 \u0646\u06d2 \u0622\u067e \u06a9\u06d2 \u0627\u06cc \u0645\u06cc\u0644 \u067e\u0631 6 \u06c1\u0646\u062f\u0633\u0648\u06ba \u06a9\u0627 \u06a9\u0648\u0688 \u0628\u06be\u06cc\u062c\u0627 \u06c1\u06d2\u06d4 \u06a9\u0648\u0688 \u0644\u06a9\u06be \u06a9\u0631 Verify \u067e\u0631 \u0679\u06cc\u067e \u06a9\u0631\u06cc\u06ba\u06d4 \u0627\u06cc \u0645\u06cc\u0644 \u0646\u06c1 \u0645\u0644\u06d2 \u062a\u0648 Spam \u06cc\u0627 Junk \u0641\u0648\u0644\u0688\u0631 \u0628\u06be\u06cc \u062f\u06cc\u06a9\u06be\u06cc\u06ba\u060c \u06cc\u0627 Send a new code \u067e\u0631 \u0679\u06cc\u067e \u06a9\u0631\u06cc\u06ba\u06d4");
        final EditText code = screen.field(
            Lang.t(act, "code"), Ui.INPUT_NUMBER);
        screen.placeStatus();
        if (initialMessage != null && !initialMessage.isEmpty()) {
            screen.err(initialMessage);
        }
        final Button[] verifyBtn = new Button[1];
        verifyBtn[0] = screen.button(Lang.t(act, "verify"), new Ui.Action() {
            public void run() {
                String value = code.getText().toString().trim();
                if (value.isEmpty()) {
                    screen.err("Write the verification code from "
                        + "your email. "
                        + "\u0627\u067e\u0646\u06d2 \u0627\u06cc \u0645\u06cc\u0644 \u0633\u06d2 \u0622\u06cc\u0627 \u06c1\u0648\u0627 \u062a\u0635\u062f\u06cc\u0642\u06cc \u06a9\u0648\u0688 \u0644\u06a9\u06be\u06cc\u06ba\u06d4");
                    code.requestFocus();
                    return;
                }
                screen.busy(verifyBtn[0], true);
                screen.info("Checking code, please wait");
                JSONObject payload = ApiClient.body(
                    "email", ApiClient.pref(act, "bcw_pending_email"), "code", value);
                ApiClient.post(act, "/api/auth/verify", payload, new ApiClient.Callback() {
                    public void onOk(JSONObject data) { routeAfterAuth(act, data); }
                    public void onError(ApiClient.ApiException e) {
                        screen.busy(verifyBtn[0], false);
                        screen.err(e.getMessage());
                    }
                });
            }
        });
        final Button[] resendBtn = new Button[1];
        resendBtn[0] = screen.button(Lang.t(act, "resendCode"), new Ui.Action() {
            public void run() {
                screen.busy(resendBtn[0], true);
                screen.info("Sending a new code, please wait");
                JSONObject payload = ApiClient.body(
                    "email", ApiClient.pref(act, "bcw_pending_email"));
                ApiClient.post(act, "/api/auth/resend", payload, new ApiClient.Callback() {
                    public void onOk(JSONObject data) {
                        screen.busy(resendBtn[0], false);
                        String msg = ApiClient.s(data, "message");
                        screen.ok(msg.isEmpty()
                            ? "A new 6-digit code was sent to your "
                                + "email. "
                                + "\u0646\u06cc\u0627 6 \u06c1\u0646\u062f\u0633\u0648\u06ba \u06a9\u0627 \u06a9\u0648\u0688 \u0622\u067e \u06a9\u06d2 \u0627\u06cc \u0645\u06cc\u0644 \u067e\u0631 \u0628\u06be\u06cc\u062c\u0627 \u06af\u06cc\u0627 \u06c1\u06d2\u06d4"
                            : msg);
                    }
                    public void onError(ApiClient.ApiException e) {
                        screen.busy(resendBtn[0], false);
                        screen.err(e.getMessage());
                    }
                });
            }
        });
        screen.button(Lang.t(act, "backToLogin"), new Ui.Action() {
            public void run() {
                ApiClient.setToken(act, "");
                ApiClient.putPref(act, "bcw_user_status", "");
                act.navReset(new Ui.Factory() {
                    public Ui.Screen create() { return login(act); }
                });
            }
        });
        return screen;
    }

    public static Ui.Screen waiting(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, Lang.t(act, "waitingTitle"));
        screen.line("Your email is verified. Your account is "
            + "waiting for admin approval. This page checks "
            + "automatically and will open the app as soon as you "
            + "are approved. You do not need to register again. "
            + "\u0622\u067e \u06a9\u0627 \u0627\u06cc \u0645\u06cc\u0644 \u062a\u0635\u062f\u06cc\u0642 \u0634\u062f\u06c1 \u06c1\u06d2\u06d4 \u0627\u06a9\u0627\u0624\u0646\u0679 \u0627\u06cc\u0688\u0645\u0646 \u06a9\u06cc \u0645\u0646\u0638\u0648\u0631\u06cc \u06a9\u0627 \u0627\u0646\u062a\u0638\u0627\u0631 \u06a9\u0631 \u0631\u06c1\u0627 \u06c1\u06d2\u06d4 \u06cc\u06c1 \u0635\u0641\u062d\u06c1 \u062e\u0648\u062f \u0686\u06cc\u06a9 \u06a9\u0631\u062a\u0627 \u06c1\u06d2 \u0627\u0648\u0631 \u0645\u0646\u0638\u0648\u0631\u06cc \u0645\u0644\u062a\u06d2 \u06c1\u06cc \u0627\u06cc\u067e \u06a9\u06be\u0644 \u062c\u0627\u0626\u06d2 \u06af\u06cc\u06d4 \u0622\u067e \u06a9\u0648 \u062f\u0648\u0628\u0627\u0631\u06c1 \u0631\u062c\u0633\u0679\u0631 \u06a9\u0631\u0646\u06d2 \u06a9\u06cc \u0636\u0631\u0648\u0631\u062a \u0646\u06c1\u06cc\u06ba\u06d4");
        screen.placeStatus();
        final Handler handler = new Handler(Looper.getMainLooper());
        final boolean[] stopped = {false};
        final Runnable[] poll = new Runnable[1];
        final Ui.Action check = new Ui.Action() {
            public void run() { checkApproval(act, screen, stopped, false); }
        };
        final long[] waitMs = {5000L};
        poll[0] = new Runnable() {
            public void run() {
                if (stopped[0]) return;
                checkApproval(act, screen, stopped, true);
                // Fewest requests: check less and less often
                // (5s, 10s, 20s, then every 30s); approval
                // push/manual Check again still act at once.
                waitMs[0] = Math.min(waitMs[0] * 2L, 30000L);
                handler.postDelayed(poll[0], waitMs[0]);
            }
        };
        screen.button(Lang.t(act, "checkAgain"), new Ui.Action() {
            public void run() {
                screen.info("Checking approval, please wait");
                check.run();
            }
        });
        screen.button(Lang.t(act, "logout"), new Ui.Action() {
            public void run() {
                ApiClient.setToken(act, "");
                ApiClient.putPref(act, "bcw_user_status", "");
                ApiClient.putPref(act, "bcw_user_gender", "");
                act.navReset(new Ui.Factory() {
                    public Ui.Screen create() { return login(act); }
                });
            }
        });
        screen.onHide = new Runnable() {
            public void run() {
                stopped[0] = true;
                handler.removeCallbacks(poll[0]);
            }
        };
        handler.postDelayed(poll[0], 5000);
        checkApproval(act, screen, stopped, true);
        return screen;
    }
    private static void checkApproval(final MainActivity act, final Ui.Screen screen,
                                      final boolean[] stopped, final boolean silent) {
        ApiClient.get(act, "/api/me", true, new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                if (stopped[0] || !act.isCurrent(screen)) return;
                String status = statusOf(ApiClient.obj(data, "user"));
                if (status.equals("approved")) {
                    screen.announce("Approved. Opening BCW Tools "
                        + "Pro. "
                        + "\u0645\u0646\u0638\u0648\u0631\u06cc \u0645\u0644 \u06af\u0626\u06cc\u06d4 BCW Tools Pro \u06a9\u06be\u0644 \u0631\u06c1\u0627 \u06c1\u06d2\u06d4");
                    routeAfterAuth(act, data);
                } else if (status.equals("blocked")) {
                    screen.err("Your account is blocked. Please "
                        + "contact Blind Communication World. "
                        + "\u0622\u067e \u06a9\u0627 \u0627\u06a9\u0627\u0624\u0646\u0679 \u0628\u0644\u0627\u06a9 \u06c1\u06d2\u06d4 \u0628\u0631\u0627\u06c1 \u06a9\u0631\u0645 Blind Communication World \u0633\u06d2 \u0631\u0627\u0628\u0637\u06c1 \u06a9\u0631\u06cc\u06ba\u06d4");
                } else if (!silent) {
                    screen.info("Waiting for approval. "
                        + "\u0645\u0646\u0638\u0648\u0631\u06cc \u06a9\u0627 \u0627\u0646\u062a\u0638\u0627\u0631 \u06c1\u06d2\u06d4");
                }
            }
            public void onError(ApiClient.ApiException e) {
                if (stopped[0] || !act.isCurrent(screen)) return;
                if (e.status == 401) {
                    ApiClient.setToken(act, "");
                ApiClient.putPref(act, "bcw_user_status", "");
                    act.navReset(new Ui.Factory() {
                        public Ui.Screen create() { return login(act); }
                    });
                } else if (!silent) {
                    screen.err(e.getMessage());
                }
            }
        });
    }

    public static Ui.Screen forgot(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, Lang.t(act, "forgotPassword"));
        screen.line("Forgot your password? Write your email or "
            + "WhatsApp number and request password help from "
            + "the Admin team. The Admin team will contact you "
            + "and give you a temporary password. No email is "
            + "sent. "
            + "\u067e\u0627\u0633 \u0648\u0631\u0688 \u0628\u06be\u0648\u0644 \u06af\u0626\u06d2\u061f \u0627\u067e\u0646\u0627 \u0627\u06cc \u0645\u06cc\u0644 \u06cc\u0627 WhatsApp \u0646\u0645\u0628\u0631 \u0644\u06a9\u06be\u06cc\u06ba \u0627\u0648\u0631 \u0627\u06cc\u0688\u0645\u0646 \u0679\u06cc\u0645 \u0633\u06d2 \u0645\u062f\u062f \u0645\u0627\u0646\u06af\u06cc\u06ba\u06d4 \u0627\u06cc\u0688\u0645\u0646 \u0679\u06cc\u0645 \u0622\u067e \u0633\u06d2 \u0631\u0627\u0628\u0637\u06c1 \u06a9\u0631\u06d2 \u06af\u06cc \u0627\u0648\u0631 \u0639\u0627\u0631\u0636\u06cc \u067e\u0627\u0633 \u0648\u0631\u0688 \u062f\u06d2 \u06af\u06cc\u06d4 \u06a9\u0648\u0626\u06cc \u0627\u06cc \u0645\u06cc\u0644 \u0646\u06c1\u06cc\u06ba \u0628\u06be\u06cc\u062c\u06cc \u062c\u0627\u0626\u06d2 \u06af\u06cc\u06d4");
        final EditText email = screen.field(
            "Email or WhatsApp number", Ui.INPUT_EMAIL);
        screen.line("If your old Gmail is lost and you cannot "
            + "use it any more, you may also write your new "
            + "Gmail below. This is optional. The Admin team "
            + "will first confirm it is really you, for example "
            + "by calling your WhatsApp number. A Gmail change "
            + "request will then wait for Admin approval, and "
            + "only after that approval will a code go to the "
            + "new Gmail. The code alone never opens your "
            + "account. اگر آپ کی پرانی Gmail ضائع ہو گئی ہے تو "
            + "نیچے اپنی نئی Gmail بھی لکھ سکتے ہیں۔ یہ اختیاری "
            + "ہے۔ ایڈمن ٹیم پہلے تصدیق کرے گی کہ آپ ہی ہیں۔");
        final EditText newGmail = screen.field(
            "New Gmail (optional, only if old Gmail is lost)",
            Ui.INPUT_EMAIL);
        screen.placeStatus();
        final Button[] helpBtn = new Button[1];
        helpBtn[0] = screen.button(
            "Request password help from Admin team",
            new Ui.Action() {
                public void run() {
                    final String id = email.getText().toString()
                        .trim();
                    if (id.isEmpty()) {
                        screen.err("Write your email or "
                            + "WhatsApp number first.");
                        return;
                    }
                    final String newGmailValue =
                        newGmail.getText().toString().trim();
                    if (!newGmailValue.isEmpty()
                            && !isGmail(newGmailValue)) {
                        screen.err("Please use a Gmail address "
                            + "ending in @gmail.com for the new "
                            + "Gmail, or leave it empty.");
                        newGmail.requestFocus();
                        return;
                    }
                    screen.busy(helpBtn[0], true);
                    screen.info("Sending your request to the "
                        + "Admin team, please wait");
                    ApiClient.postNoAuth(act,
                        "/api/auth/password-help",
                        ApiClient.body("identifier", id,
                            "newEmail", newGmailValue),
                        new ApiClient.Callback() {
                            public void onOk(JSONObject data) {
                                screen.busy(helpBtn[0], false);
                                screen.ok(ApiClient.s(data,
                                    "message"));
                                screen.announce(ApiClient.s(
                                    data, "message"));
                            }
                            public void onError(
                                    ApiClient.ApiException e) {
                                screen.busy(helpBtn[0], false);
                                screen.err(e.getMessage());
                            }
                        });
                }
            });
        screen.button(Lang.t(act, "back"), new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }

    /** After temporary-password login: set a new password
     *  twice; the account opens only after it is set. */
    public static Ui.Screen setNewPasswordAfterTemp(
            final MainActivity act, final String tempToken) {
        final Ui.Screen screen = new Ui.Screen(act,
            "Type new password");
        screen.line("Temporary password accepted. Type your "
            + "new password twice. Your account will open "
            + "after the new password is set. "
            + "\u0639\u0627\u0631\u0636\u06cc \u067e\u0627\u0633 \u0648\u0631\u0688 \u0642\u0628\u0648\u0644 \u06c1\u0648 \u06af\u06cc\u0627\u06d4 \u0627\u067e\u0646\u0627 \u0646\u06cc\u0627 \u067e\u0627\u0633 \u0648\u0631\u0688 \u062f\u0648 \u0628\u0627\u0631 \u0644\u06a9\u06be\u06cc\u06ba\u06d4");
        final EditText password = screen.field(
            Lang.t(act, "newPassword"), Ui.INPUT_PASSWORD,
            "Password must be at least 8 characters long.");
        final EditText password2 = screen.field(
            Lang.t(act, "repeatNewPassword"), Ui.INPUT_PASSWORD,
            "Type the same new password again.");
        addShowPassword(screen, password, password2);
        screen.placeStatus();
        final Button[] btn = new Button[1];
        btn[0] = screen.button(Lang.t(act, "setNewPassword"),
            new Ui.Action() {
                public void run() {
                    String pass = password.getText().toString();
                    if (pass.length() < 8) {
                        screen.err("Password must be at least "
                            + "8 characters long. Please make "
                            + "it longer.");
                        return;
                    }
                    if (!pass.equals(password2.getText()
                            .toString())) {
                        screen.err("The two passwords do not "
                            + "match. Please type them again.");
                        return;
                    }
                    screen.busy(btn[0], true);
                    screen.info("Setting new password, "
                        + "please wait");
                    ApiClient.postNoAuth(act,
                        "/api/auth/temp-set-password",
                        ApiClient.body("tempToken", tempToken,
                            "newPassword", pass),
                        new ApiClient.Callback() {
                            public void onOk(JSONObject data) {
                                routeAfterAuth(act, data);
                                act.announceCurrent(
                                    "Your new password is set.");
                            }
                            public void onError(
                                    ApiClient.ApiException e) {
                                screen.busy(btn[0], false);
                                screen.err(e.getMessage());
                            }
                        });
                }
            });
        screen.onBack = new Runnable() {
            public void run() {
                screen.err("Please set your new password "
                    + "first.");
            }
        };
        return screen;
    }


    // ---------- Gmail change + account deletion ----------
    private static String gmailHomeLabel(MainActivity act) {
        String status = ApiClient.pref(act, "bcw_email_change_status");
        if ("approved".equals(status)) return "Enter Gmail change code";
        if ("pending".equals(status)) {
            return "Gmail change request waiting for Admin approval";
        }
        if ("rejected".equals(status) || "expired".equals(status)) {
            return "Gmail change request: see result";
        }
        return "Change my Gmail";
    }
    private static void paintGmailHomeButton(MainActivity act,
                                             Button btn) {
        String status = ApiClient.pref(act, "bcw_email_change_status");
        boolean show = "approved".equals(status)
            || "pending".equals(status)
            || "rejected".equals(status)
            || "expired".equals(status);
        btn.setText(gmailHomeLabel(act));
        btn.setVisibility(show ? View.VISIBLE : View.GONE);
    }
    private static void saveEmailChangeState(MainActivity act,
                                             JSONObject data) {
        JSONObject ec = ApiClient.obj(data, "emailChange");
        ApiClient.putPref(act, "bcw_email_change_status",
            ApiClient.s(ec, "status"));
        ApiClient.putPref(act, "bcw_email_change_new_email",
            ApiClient.s(ec, "newEmail"));
    }

    /**
     * Gmail change: request first, Admin approval second, code
     * to the new Gmail only after approval. The state is on
     * the server, so closing the app loses nothing; reopening
     * shows Enter Gmail change code on Home and here.
     */

    /** Hide a field together with its label/hint lines. */
    private static void setFieldVisible(EditText field, boolean show) {
        int vis = show ? View.VISIBLE : View.GONE;
        field.setVisibility(vis);
        android.view.ViewParent parent = field.getParent();
        if (parent instanceof android.view.ViewGroup) {
            android.view.ViewGroup group =
                (android.view.ViewGroup) parent;
            int idx = group.indexOfChild(field);
            for (int i = idx - 1; i >= 0 && i >= idx - 2; i--) {
                View v = group.getChildAt(i);
                if (v instanceof Button || v instanceof EditText) break;
                v.setVisibility(vis);
            }
        }
    }
    public static Ui.Screen gmailChange(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "Change my Gmail");
        final android.widget.TextView statusLine = screen.line(
            "Checking your Gmail change request, please wait.");
        screen.line("How it works: change your Gmail in My "
            + "profile and send the profile for approval (or "
            + "send the request below). No code is sent yet. "
            + "When the Admin "
            + "team approves, a 6-digit code goes to the new "
            + "Gmail and you get a notification. The code is "
            + "valid for 24 hours. You can close the app; when "
            + "you open it again, Enter Gmail change code will "
            + "be on Home. If the code expires, tap Resend code "
            + "here for a new one; the old code then stops "
            + "working. طریقہ یہ ہے: نئی Gmail لکھ کر درخواست "
            + "بھیجیں۔ ابھی کوئی کوڈ نہیں بھیجا جائے گا۔ ایڈمن "
            + "ٹیم کی منظوری کے بعد 6 ہندسوں کا کوڈ نئی Gmail پر "
            + "جائے گا۔ کوڈ 24 گھنٹے کارآمد ہوگا۔");
        final EditText newGmail = screen.field(
            "New Gmail", Ui.INPUT_EMAIL,
            "Write the new Gmail address ending in @gmail.com.");
        final EditText reason = screen.field(
            "Reason (optional)", Ui.INPUT_TEXT,
            "For example: my old Gmail is lost.");
        final Button[] sendBtn = new Button[1];
        sendBtn[0] = screen.button("Send Gmail change request",
            new Ui.Action() {
                public void run() {
                    final String value =
                        newGmail.getText().toString().trim();
                    if (!isGmail(value)) {
                        screen.err("Please use a Gmail address "
                            + "ending in @gmail.com.");
                        newGmail.requestFocus();
                        return;
                    }
                    screen.busy(sendBtn[0], true);
                    screen.info("Sending request, please wait");
                    ApiClient.post(act, "/api/me/email-change",
                        ApiClient.body("newEmail", value,
                            "reason", reason.getText().toString().trim()),
                        new ApiClient.Callback() {
                            public void onOk(JSONObject data) {
                                saveEmailChangeState(act, data);
                                act.replaceCurrent(gmailChange(act));
                                act.announceCurrent(
                                    ApiClient.s(data, "message"));
                            }
                            public void onError(
                                    ApiClient.ApiException e) {
                                screen.busy(sendBtn[0], false);
                                screen.err(e.getMessage());
                            }
                        });
                }
            });
        final EditText code = screen.field(
            "Gmail change code", Ui.INPUT_NUMBER,
            "Write the 6-digit code sent to your new Gmail. "
                + "If you cannot find the email, check Spam and "
                + "All Mail, and search your email for BCW.");
        final Button[] verifyBtn = new Button[1];
        verifyBtn[0] = screen.button("Verify code and change Gmail",
            new Ui.Action() {
                public void run() {
                    String value = code.getText().toString().trim();
                    if (value.isEmpty()) {
                        screen.err("Write the 6-digit code from "
                            + "your new Gmail.");
                        code.requestFocus();
                        return;
                    }
                    screen.busy(verifyBtn[0], true);
                    screen.info("Checking code, please wait");
                    ApiClient.post(act,
                        "/api/me/email-change/verify",
                        ApiClient.body("code", value),
                        new ApiClient.Callback() {
                            public void onOk(JSONObject data) {
                                saveEmailChangeState(act, data);
                                saveUser(act,
                                    ApiClient.obj(data, "user"));
                                act.navReset(new Ui.Factory() {
                                    public Ui.Screen create() {
                                        return home(act);
                                    }
                                });
                                act.announceCurrent(
                                    ApiClient.s(data, "message"));
                            }
                            public void onError(
                                    ApiClient.ApiException e) {
                                screen.busy(verifyBtn[0], false);
                                screen.err(e.getMessage());
                            }
                        });
                }
            });
        final Button[] resendBtn = new Button[1];
        resendBtn[0] = screen.button("Resend code", new Ui.Action() {
            public void run() {
                screen.busy(resendBtn[0], true);
                screen.info("Sending a new code, please wait");
                ApiClient.post(act, "/api/me/email-change/resend",
                    new JSONObject(), new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            screen.busy(resendBtn[0], false);
                            saveEmailChangeState(act, data);
                            screen.ok(ApiClient.s(data, "message"));
                            screen.announce(ApiClient.s(data, "message"));
                        }
                        public void onError(ApiClient.ApiException e) {
                            screen.busy(resendBtn[0], false);
                            screen.err(e.getMessage());
                        }
                    });
            }
        });
        final Button[] cancelBtn = new Button[1];
        cancelBtn[0] = screen.button("Cancel Gmail change request",
            new Ui.Action() {
                public void run() {
                    screen.busy(cancelBtn[0], true);
                    ApiClient.post(act, "/api/me/email-change/cancel",
                        new JSONObject(), new ApiClient.Callback() {
                            public void onOk(JSONObject data) {
                                saveEmailChangeState(act, data);
                                act.replaceCurrent(gmailChange(act));
                                act.announceCurrent(
                                    ApiClient.s(data, "message"));
                            }
                            public void onError(
                                    ApiClient.ApiException e) {
                                screen.busy(cancelBtn[0], false);
                                screen.err(e.getMessage());
                            }
                        });
                }
            });
        screen.placeStatus();
        screen.button("Check again", new Ui.Action() {
            public void run() {
                act.replaceCurrent(gmailChange(act));
            }
        });
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });

        final Ui.Action paint = new Ui.Action() {
            public void run() {
                String status = ApiClient.pref(act,
                    "bcw_email_change_status");
                String newEmail = ApiClient.pref(act,
                    "bcw_email_change_new_email");
                boolean form = !("pending".equals(status)
                    || "approved".equals(status));
                boolean approved = "approved".equals(status);
                boolean active = form == false;
                if ("pending".equals(status)) {
                    statusLine.setText("Your Gmail change request "
                        + "is waiting for Admin approval. New Gmail: "
                        + newEmail + ". No code has been sent yet. "
                        + "You can close the app; approval will "
                        + "bring a notification, and Enter Gmail "
                        + "change code will appear on Home.");
                } else if (approved) {
                    statusLine.setText("Your Gmail change is "
                        + "approved. A code was sent to " + newEmail
                        + ". Write the code below. It is valid for "
                        + "24 hours from when it was sent. If it "
                        + "has expired, tap Resend code.");
                } else if ("rejected".equals(status)) {
                    statusLine.setText("Your last Gmail change "
                        + "request was not approved. Please contact "
                        + "the Admin team, or send a new request "
                        + "below.");
                } else if ("expired".equals(status)) {
                    statusLine.setText("Your last Gmail change "
                        + "approval ended before the code was "
                        + "entered. Send a new request below.");
                } else {
                    statusLine.setText("No Gmail change request is "
                        + "waiting. Your current Gmail stays until "
                        + "a change is approved and the code is "
                        + "entered.");
                }
                setFieldVisible(newGmail, form);
                setFieldVisible(reason, form);
                sendBtn[0].setVisibility(form ? View.VISIBLE : View.GONE);
                setFieldVisible(code, approved);
                verifyBtn[0].setVisibility(
                    approved ? View.VISIBLE : View.GONE);
                resendBtn[0].setVisibility(
                    approved ? View.VISIBLE : View.GONE);
                cancelBtn[0].setVisibility(
                    active ? View.VISIBLE : View.GONE);
            }
        };
        paint.run();
        ApiClient.get(act, "/api/me/email-change", true,
            new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    if (!act.isCurrent(screen)) return;
                    saveEmailChangeState(act, data);
                    paint.run();
                }
                public void onError(ApiClient.ApiException e) {
                    if (!act.isCurrent(screen)) return;
                    screen.err(e.status == 0
                        ? "Gmail change needs internet. You are "
                            + "offline now."
                        : e.getMessage());
                }
            });
        return screen;
    }

    /** Delete own account and personal data, permanently. */
    public static Ui.Screen deleteAccount(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "Delete my account");
        screen.line("Warning: this deletes your BCW account and "
            + "your personal data permanently. Your profile, "
            + "messages, notes and requests will be deleted, "
            + "you will be logged out everywhere, and this "
            + "cannot be undone. If you only lost your Gmail, "
            + "use Change my Gmail instead. تنبیہ: اس سے آپ کا "
            + "BCW اکاؤنٹ اور آپ کی ذاتی معلومات ہمیشہ کے لیے "
            + "حذف ہو جائیں گی۔ یہ واپس نہیں ہو سکتا۔");
        final EditText password = screen.field(
            "Your password", Ui.INPUT_PASSWORD,
            "Write your current password to confirm it is you.");
        addShowPassword(screen, password);
        final EditText confirm = screen.field(
            "Type DELETE to confirm", Ui.INPUT_TEXT,
            "Write the word DELETE in capital letters.");
        screen.placeStatus();
        final Button[] deleteBtn = new Button[1];
        deleteBtn[0] = screen.button(
            "Delete my account permanently", new Ui.Action() {
                public void run() {
                    String pass = password.getText().toString();
                    String word = confirm.getText().toString()
                        .trim().toUpperCase(Locale.ENGLISH);
                    if (pass.isEmpty()) {
                        screen.err("Write your password first.");
                        password.requestFocus();
                        return;
                    }
                    if (!"DELETE".equals(word)) {
                        screen.err("Type DELETE to confirm. "
                            + "Your account was not deleted.");
                        confirm.requestFocus();
                        return;
                    }
                    screen.busy(deleteBtn[0], true);
                    screen.info("Deleting your account, please wait");
                    ApiClient.post(act, "/api/me/delete-account",
                        ApiClient.body("password", pass,
                            "confirm", word),
                        new ApiClient.Callback() {
                            public void onOk(JSONObject data) {
                                ApiClient.setToken(act, "");
                                ApiClient.putPref(act,
                                    "bcw_user_status", "");
                                ApiClient.putPref(act,
                                    "bcw_user_gender", "");
                                ApiClient.putPref(act,
                                    "bcw_user_name", "");
                                ApiClient.putPref(act,
                                    "bcw_user_email", "");
                                ApiClient.putPref(act,
                                    "bcw_user_whatsapp", "");
                                ApiClient.putPref(act,
                                    "bcw_email_change_status", "");
                                ApiClient.putPref(act,
                                    "bcw_email_change_new_email", "");
                                act.navReset(new Ui.Factory() {
                                    public Ui.Screen create() {
                                        return login(act);
                                    }
                                });
                                act.announceCurrent(
                                    ApiClient.s(data, "message"));
                            }
                            public void onError(
                                    ApiClient.ApiException e) {
                                screen.busy(deleteBtn[0], false);
                                screen.err(e.getMessage());
                            }
                        });
                }
            });
        screen.button("Back, do not delete", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }

    /** Log out lives inside Settings (owner 2026-12-24). */
    public static void logout(final MainActivity act) {
        ApiClient.setToken(act, "");
        ApiClient.putPref(act, "bcw_user_status", "");
        ApiClient.putPref(act, "bcw_user_gender", "");
        act.navReset(new Ui.Factory() {
            public Ui.Screen create() { return login(act); }
        });
        act.announceCurrent(Lang.t(act, "loggedOut"));
    }
    public static Ui.Screen home(final MainActivity act) {
        return home(act, false);
    }
    static Ui.Screen home(final MainActivity act, final boolean offline) {
        final Ui.Screen screen = new Ui.Screen(act, "BCW Tools Pro");
        if (offline) {
            screen.line("You are offline. Tools and File Manager work "
                + "on this phone. Chat and YouTube need internet and "
                + "will work again when you are back online. "
                + "\u0622\u067e \u0622\u0641 \u0644\u0627\u0626\u0646 "
                + "\u06c1\u06cc\u06ba\u060c \u0679\u0648\u0644\u0632 "
                + "\u0627\u0648\u0631 \u0641\u0627\u0626\u0644 "
                + "\u0645\u06cc\u0646\u06cc\u062c\u0631 \u0627\u0633\u06cc "
                + "\u0641\u0648\u0646 \u067e\u0631 \u0686\u0644\u06cc\u06ba "
                + "\u06af\u06d2\u060c \u0686\u06cc\u0679 \u0627\u0648\u0631 "
                + "\u06cc\u0648\u0679\u06cc\u0648\u0628 \u06a9\u06d2 "
                + "\u0644\u06cc\u06d2 \u0627\u0646\u0679\u0631\u0646\u06cc\u0679 "
                + "\u0686\u0627\u06c1\u06cc\u06d2\u06d4");
        }
        final int announcementStart = screen.childCount();
        String announcement = ApiClient.pref(act, "bcw_announcement");
        if (!announcement.isEmpty()) {
            screen.subheading(Lang.t(act, "announcement"));
            screen.line(announcement);
        }
        final int announcementEnd = screen.childCount();
        String testerNotice = ApiClient.pref(act,
            "bcw_tester_update_notice");
        if (!testerNotice.isEmpty()) {
            screen.subheading("Test update");
            screen.line(testerNotice);
        }
        String welcome = InterfaceConfig.homeWelcomeText(act);
        if (!welcome.isEmpty()) screen.line(welcome);
        String welcomeUr = InterfaceConfig.homeWelcomeTextUr(act);
        if (!welcomeUr.isEmpty()) screen.line(welcomeUr);
        // Background refresh starts after Home is on screen:
        // cached Home paints and speaks first, fresh data
        // updates behind it. Rebuild ONLY when the settings
        // Home paints from actually changed (signature
        // compared, owner report 2026-12-24: the whole Home
        // rebuilt about 400 ms after opening even when
        // nothing had changed, throwing TalkBack swiping
        // back to the top). A real change rebuilds in place
        // keeping the member's swipe stop.
        final String homeSig = FeatureStates.signature(act);
        new Handler(Looper.getMainLooper()).postDelayed(
                new Runnable() {
            public void run() {
                if (!act.isCurrent(screen)) return;
                FeatureStates.refresh(act, new Runnable() {
                    public void run() {
                        if (!act.isCurrent(screen)) return;
                        if (FeatureStates.signature(act)
                                .equals(homeSig)) return;
                        act.replaceCurrentPreservingFocus(
                            home(act, offline));
                    }
                });
            }
        }, 400);
        final boolean publicChatHidden =
            FeatureStates.isHidden(act, "public-chat");
        final boolean adminChatHidden =
            FeatureStates.isHidden(act, "message-admin-team");
        final boolean chatComingSoon = !publicChatHidden && !adminChatHidden
            && !FeatureStates.isOn(act, "public-chat")
            && !FeatureStates.isOn(act, "message-admin-team");
        // Held BCW logo design (owner 2026-12-21): small full
        // logo centred at the top of Home, immediately before
        // My profile. Decorative for TalkBack; heading/tagline
        // above already speak the identity.
        // 150dp (was 168) + smaller top margin in Ui: My
        // profile moves up about one line, logo never cut
        // (fit-centre inside its box).
        // Rechecked 2026-12-24 (owner: empty space above My
        // profile): the 1024px logo picture itself carries
        // white padding inside its box (about 15dp above the
        // artwork and 11dp below it at 150dp), so the layout
        // margins around it can come down without touching
        // the logo size, design or colours. Logo top margin
        // 6dp -> 0 and My profile top margin 12dp -> 6dp
        // move My profile a further 12dp up; visible gaps
        // stay balanced (about 15dp tagline-to-artwork, 17dp
        // artwork-to-button, 6dp white card-to-button in
        // dark mode), nothing is cut or cramped.
        final View homeLogo = screen.brandLogo(150);
        if (homeLogo.getLayoutParams()
                instanceof android.widget.LinearLayout.LayoutParams) {
            ((android.widget.LinearLayout.LayoutParams)
                homeLogo.getLayoutParams()).topMargin = 0;
        }
        // My profile at the very top of Home, label only
        // (owner 2026-12-18); details are inside.
        final Button myProfileBtn = screen.button("My profile",
            new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() { return myProfile(act); }
                });
            }
        });
        if (myProfileBtn.getLayoutParams()
                instanceof android.widget.LinearLayout.LayoutParams) {
            ((android.widget.LinearLayout.LayoutParams)
                myProfileBtn.getLayoutParams()).topMargin =
                Ui.dp(act, 6);
        }
        // Gmail change state stays clear on Home until it is
        // finished: approved means the code screen is one tap
        // away even after closing and reopening the app.
        final Button[] gmailBtn = new Button[1];
        gmailBtn[0] = screen.button(gmailHomeLabel(act),
            new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return gmailChange(act);
                        }
                    });
                }
            });
        paintGmailHomeButton(act, gmailBtn[0]);
        // Whole-app online total (owner 2026-12-21; clickable
        // list owner order 2026-12-22): tapping opens the online
        // members list. Feature control starts Off/Coming soon
        // for ordinary members; Owner/Admin-tagged open it.
        // Filled by the existing Home summary request.
        final Button onlineTotal = screen.button("",
            new Ui.Action() {
                public void run() {
                    if (!FeatureStates.isOn(act,
                                "online-members-list")
                            && !ApiClient.prefBool(act,
                                "bcw_linked_admin")) {
                        screen.info(FeatureStates
                            .comingSoonNotice(
                                "Online members list"));
                        return;
                    }
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return onlineMembers(act);
                        }
                    });
                }
            });
        onlineTotal.setVisibility(View.GONE);
        final int profileEnd = screen.childCount();
        ApiClient.get(act, "/api/me/email-change", true,
            new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    JSONObject ec = ApiClient.obj(data, "emailChange");
                    ApiClient.putPref(act, "bcw_email_change_status",
                        ApiClient.s(ec, "status"));
                    ApiClient.putPref(act,
                        "bcw_email_change_new_email",
                        ApiClient.s(ec, "newEmail"));
                    if (act.isCurrent(screen)) {
                        paintGmailHomeButton(act, gmailBtn[0]);
        final int profileEnd = screen.childCount();
                    }
                }
                public void onError(ApiClient.ApiException e) {
                    /* saved state stays on the button offline */
                }
            });
        final int chatStart = screen.childCount();
        final Button chatBtn;
        if (publicChatHidden && adminChatHidden) {
            chatBtn = null;
        } else {
            chatBtn = screen.button(
                chatComingSoon
                    ? Lang.t(act, "chat") + Lang.t(act, "comingSoon")
                    : Lang.t(act, "chat"),
                new Ui.Action() {
                public void run() {
                    if (chatComingSoon) {
                        screen.info(FeatureStates.comingSoonNotice("Chat"));
                        return;
                    }
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() { return chatHub(act); }
                    });
                }
            });
        }
        // Live Voice Room sits beside Chat, with the present
        // count; hidden/off follow Feature control.
        VoiceRoom.addHomeButton(act, screen);
        Cricket.addHomeButton(act, screen);
        // BCW Live Studio (owner order 2026-12-25): Hidden
        // for ordinary members, so no Home button for them;
        // Owner/Admin-tagged (and testers only when the
        // owner turns For testers On) see it as testing
        // until the owner turns it On for everyone.
        if (!FeatureStates.isHidden(act,
                FeatureStates.LIVE_STUDIO)) {
            final boolean studioOpen = FeatureStates.isOn(act,
                FeatureStates.LIVE_STUDIO);
            final boolean studioTesting = studioOpen
                && !FeatureStates.rawIsOn(act,
                    FeatureStates.LIVE_STUDIO);
            screen.button("BCW Live Studio"
                    + (studioTesting ? ", testing"
                        : studioOpen ? "" : ", coming soon"),
                new Ui.Action() {
                public void run() {
                    if (!studioOpen) {
                        screen.info(FeatureStates
                            .comingSoonNotice(
                                "BCW Live Studio"));
                        return;
                    }
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return LiveStudio.screen(act);
                        }
                    });
                }
            });
        }
        // Guest invitation entry (owner decision 2026-12-25):
        // only shown when the Home summary says an invitation
        // is waiting, so an invited ordinary member can reach
        // the simple guest screen even while Live Studio is
        // Hidden. No polling: the existing summary fills it.
        final Button guestInviteBtn = screen.button(
            "Live Studio guest invitation",
            new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return LiveStudio
                                .guestInvitationScreen(act);
                        }
                    });
                }
            });
        guestInviteBtn.setVisibility(View.GONE);
        // Last summary counts painted here, so returning to
        // Home can repaint the Chat label at once with any
        // just-read chats already cleared, before the fresh
        // summary lands (owner fault 2026-12-27).
        final int[] lastChatCounts = {-1, -1, -1};
        final Runnable paintChatButton = new Runnable() {
            public void run() {
                if (chatBtn == null || chatComingSoon
                        || lastChatCounts[0] < 0) return;
                int chatUnread =
                    adjustedAdminUnread(lastChatCounts[0])
                    + adjustedPersonalUnread(lastChatCounts[1])
                    + lastChatCounts[2];
                chatBtn.setText(chatUnread > 0
                    ? Lang.t(act, "chat") + ", "
                        + Lang.unread(act, chatUnread)
                    : Lang.t(act, "chat"));
            }
        };
        final Ui.Action refreshChat = new Ui.Action() {
            public void run() {
                ApiClient.get(act, "/api/chat/summary", true,
                    new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            int personalUnread = ApiClient.i(data,
                                "personalUnread");
                            int personalPending = ApiClient.i(data,
                                "personalPendingRequests");
                int n = ApiClient.i(data, "unreadAdminReplies");
                            if (data.has("membersOnline")
                                    && act.isCurrent(screen)) {
                                int online = ApiClient.i(data,
                                    "membersOnline");
                                ApiClient.putPref(act,
                                    "bcw_home_online_count",
                                    String.valueOf(online));
                                onlineTotal.setText(online
                                    + " online, tap to see list");
                                onlineTotal.setVisibility(
                                    View.VISIBLE);
                            }
                            if (act.isCurrent(screen)) {
                                int guestInvites = ApiClient.i(data,
                                    "guestInvites");
                                String guestHost = ApiClient.s(data,
                                    "guestInviteHost");
                                if (guestInvites > 0) {
                                    guestInviteBtn.setText(
                                        "Live Studio guest "
                                        + "invitation from "
                                        + (guestHost.isEmpty()
                                            ? "the host"
                                            : guestHost)
                                        + ", tap to accept");
                                    guestInviteBtn.setVisibility(
                                        View.VISIBLE);
                                } else {
                                    guestInviteBtn.setVisibility(
                                        View.GONE);
                                }
                            }
                            lastChatCounts[0] = n;
                            lastChatCounts[1] = personalUnread;
                            lastChatCounts[2] = personalPending;
                            if (act.isCurrent(screen)) {
                                paintChatButton.run();
                                // Official text flash, once, on
                                // first Home open (after any
                                // update screen).
                                checkOfficialFlash(act, screen, n);
                            }
                        }
                        public void onError(ApiClient.ApiException e) {
                            /* plain label offline */
                        }
                    });
            }
        };
        // Cached-first Home counts (owner order 2026-12-22):
        // paint the last known online total and unread
        // count at once, instead of the online button
        // staying hidden until the network answers. The
        // refresh below replaces them with fresh numbers.
        // Plain last-known online count paints at once even
        // when the encrypted summary cache is absent.
        String lastOnline = ApiClient.pref(act,
            "bcw_home_online_count");
        if (lastOnline != null && !lastOnline.isEmpty()) {
            onlineTotal.setText(lastOnline
                + " online, tap to see list");
            onlineTotal.setVisibility(View.VISIBLE);
        }
        JSONObject cachedSummary =
            ApiClient.cached(act, "/api/chat/summary");
        if (cachedSummary != null) {
            if (cachedSummary.has("membersOnline")) {
                onlineTotal.setText(ApiClient.i(cachedSummary,
                        "membersOnline")
                    + " online, tap to see list");
                onlineTotal.setVisibility(View.VISIBLE);
            }
            lastChatCounts[0] = ApiClient.i(cachedSummary,
                "unreadAdminReplies");
            lastChatCounts[1] = ApiClient.i(cachedSummary,
                "personalUnread");
            lastChatCounts[2] = ApiClient.i(cachedSummary,
                "personalPendingRequests");
            paintChatButton.run();
        }
        refreshChat.run();
        // Server push refreshes Home counts in place (no polling,
        // no notification from this handler: returning false lets
        // the normal push handling continue).
        final PushClient.ChatPushHandler homePush =
            new PushClient.ChatPushHandler() {
                public boolean apply(
                        java.util.Map<String, String> data) {
                    noteChatPushArrived(data.get("kind"));
                    if (act.isCurrent(screen)
                            && act.isForeground()) {
                        refreshChat.run();
                    }
                    return false;
                }
            };
        PushClient.registerChatPush(homePush);
        screen.onHide = new Runnable() {
            public void run() {
                PushClient.unregisterChatPush(homePush);
            }
        };
        screen.onResume = new Runnable() {
            public void run() {
                PushClient.registerChatPush(homePush);
                // Cleared unread shows cleared at once, not
                // when the fresh summary returns.
                paintChatButton.run();
                refreshChat.run();
            }
        };

        final int toolsStart = screen.childCount();
        screen.button("Favourite tools, "
                + NativeTools.favouriteCount(act),
            new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return NativeTools.favouriteScreen(act);
                    }
                });
            }
        });
        int toolCount = NativeTools.toolCount(act);
        String toolsText = InterfaceConfig.toolsButtonText(act);
        screen.button(toolsText.isEmpty()
                ? Lang.fmt(act, toolCount == 1
                    ? "toolsButtonOne" : "toolsButtonMany", toolCount)
                : toolsText + ", " + toolCount
                    + (toolCount == 1 ? " tool" : " tools"),
                new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() { return NativeTools.list(act); }
                });
            }
        });
        final int toolsEnd = screen.childCount();
        final int joinStart = screen.childCount();
        // One Community button above Settings (owner order
        // 2026-12-24). Inside it: BCW on social media first,
        // then separate members' lists, each named by its
        // link type: YouTube channels, WhatsApp groups,
        // WhatsApp Channels. Settings/Latest videos below.
        final boolean joinHidden =
            FeatureStates.isHidden(act, "join-section");
        final boolean groupsHidden = FeatureStates.isHidden(
            act, "community-whatsapp-groups");
        final boolean channelsHidden = FeatureStates.isHidden(
            act, "community-youtube-channels");
        final boolean waChannelsHidden = FeatureStates.isHidden(
            act, "community-whatsapp-channels");
        if (!joinHidden || !groupsHidden || !channelsHidden
                || !waChannelsHidden) {
            String communityHeading =
                InterfaceConfig.communityHeadingText(act);
            screen.button(communityHeading.isEmpty()
                    ? Lang.t(act, "communityHeading")
                    : communityHeading,
                    new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return communityHub(act);
                        }
                    });
                }
            });
        }
        final int joinEnd = screen.childCount();
        final int communityStart = screen.childCount();
        final int communityEnd = screen.childCount();
        // Language and Dark mode live in Settings only
        // (owner order 2026-12-23); Home keeps no duplicates.
        final int languageStart = screen.childCount();
        final int languageEnd = screen.childCount();
        final int videosStart = screen.childCount();
        final boolean videosHidden =
            FeatureStates.isHidden(act, "latest-videos");
        final boolean videosComingSoon =
            !FeatureStates.isOn(act, "latest-videos");
        // Owner 2026-12-24: Settings above Latest videos; Home
        // as clean as possible (no Account heading, no version,
        // no profile disclaimer, no Log out on Home).
        final Button settingsBtn =
            screen.button("Settings", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return Attachments.settingsScreen(act);
                    }
                });
            }
        });
        if (!videosHidden) {
            // Settled swipe order, pinned explicitly so it
            // cannot be paged over below the fold: Settings,
            // then the Latest videos heading, then the first
            // video (or the loading / error line) below it.
            final TextView videosHeading =
                screen.subheadingStop(
                    Lang.t(act, "latestVideos"));
            Ui.traversalAfter(videosHeading, settingsBtn);
            if (videosComingSoon) {
                TextView notice = screen.line(
                    FeatureStates.comingSoonNotice(
                        "Latest videos"));
                Ui.traversalAfter(notice, videosHeading);
            } else {
                final android.widget.LinearLayout videosBox =
                    new android.widget.LinearLayout(act);
                videosBox.setOrientation(
                    android.widget.LinearLayout.VERTICAL);
                screen.add(videosBox);
                new HomeVideos(act, screen, videosHeading,
                    videosBox).load();
            }
        }
        final int videosEnd = screen.childCount();
        applyHomeInterfaceOrder(act, screen,
            announcementStart, announcementEnd, profileEnd,
            chatStart, toolsStart, toolsEnd, joinStart, joinEnd,
            communityStart, communityEnd, languageStart, languageEnd,
            videosStart, videosEnd);
        return screen;
    }
    /** Move whole Home sections to the cached interface order.
     *  Views themselves are reused, so buttons, counts and
     *  listeners stay exactly as built; only their order in the
     *  screen (and therefore swipe order) changes. */
    private static void applyHomeInterfaceOrder(
            MainActivity act, Ui.Screen screen,
            int announcementStart, int announcementEnd, int profileEnd,
            int chatStart, int toolsStart, int toolsEnd,
            int joinStart, int joinEnd,
            int communityStart, int communityEnd,
            int languageStart, int languageEnd,
            int videosStart, int videosEnd) {
        java.util.List<View> announcement = takeRange(
            screen, announcementStart, announcementEnd);
        // Ranges after the announcement shift by its size.
        int shift = announcement.size();
        profileEnd -= shift; chatStart -= shift;
        toolsStart -= shift; toolsEnd -= shift;
        joinStart -= shift; joinEnd -= shift;
        communityStart -= shift; communityEnd -= shift;
        languageStart -= shift; languageEnd -= shift;
        videosStart -= shift; videosEnd -= shift;
        java.util.Map<String, java.util.List<View>> sections =
            new java.util.LinkedHashMap<String, java.util.List<View>>();
        // Take from the end backwards so earlier indices stay valid.
        sections.put("videos", takeRange(screen, videosStart, videosEnd));
        sections.put("language",
            takeRange(screen, languageStart, languageEnd));
        // BCW's own links + members' lists are one Community
        // section and move together, own links first.
        java.util.List<View> communityViews =
            takeRange(screen, communityStart, communityEnd);
        java.util.List<View> joinViews =
            takeRange(screen, joinStart, joinEnd);
        joinViews.addAll(communityViews);
        sections.put("community", joinViews);
        sections.put("join", new java.util.ArrayList<View>());
        sections.put("tools", takeRange(screen, toolsStart, toolsEnd));
        sections.put("chat", takeRange(screen, chatStart, toolsStart));
        String[] order = {"chat", "tools", "community",
            "language", "videos"};
        String wanted = InterfaceConfig.homeSectionOrder(act);
        String first = "chatFirst".equals(wanted) ? "chat"
            : "toolsFirst".equals(wanted) ? "tools"
            : "communityFirst".equals(wanted) ? "community"
            : "videosFirst".equals(wanted) ? "videos" : "";
        java.util.List<String> names =
            new java.util.ArrayList<String>(
                java.util.Arrays.asList(order));
        if (!first.isEmpty()) {
            names.remove(first);
            names.add(0, first);
        }
        String position = InterfaceConfig.announcementPosition(act);
        int insertAt = chatStart;
        if ("top".equals(position)) {
            insertViews(screen, announcement, announcementStart);
            insertAt += announcement.size();
        }
        for (String name : names) {
            java.util.List<View> views = sections.get(name);
            insertViews(screen, views, insertAt);
            insertAt += views.size();
            if ("afterProfile".equals(position)
                    && name.equals(names.get(0))) {
                // Announcement right after My profile / Gmail
                // button, before the first movable section:
                // handled below by moving it to profileEnd.
            }
            if ("afterJoin".equals(position)
                    && "community".equals(name)) {
                insertViews(screen, announcement, insertAt);
                insertAt += announcement.size();
            }
        }
        if ("afterProfile".equals(position)) {
            insertViews(screen, announcement, profileEnd);
        }
    }
    private static java.util.List<View> takeRange(
            Ui.Screen screen, int start, int end) {
        java.util.List<View> views = new java.util.ArrayList<View>();
        for (int i = start; i < end; i++) {
            views.add(screen.root.getChildAt(start));
            screen.root.removeViewAt(start);
        }
        return views;
    }
    private static void insertViews(Ui.Screen screen,
            java.util.List<View> views, int at) {
        int index = Math.max(0,
            Math.min(at, screen.root.getChildCount()));
        for (View view : views) {
            screen.root.addView(view, index++);
        }
    }
    static void openExternal(MainActivity act, String url) {
        try {
            act.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception e) {
            act.announceCurrent("No app found to open this link.");
        }
    }

    // ---------- community: WhatsApp groups / YouTube channels ----------
    // ---------- profile (My profile + member profile) ----------
    // Profile fields in visibility order. Defaults match the server:
    // optional text fields public (shown only when filled), date of
    // birth / gender / student / employed private, available to help
    // and voice chat rooms public. Email and WhatsApp are always
    // private, never shown to other members, and have NO toggle.
    // Field edits apply only after admin approval; public/private
    // choices apply immediately when sent.
    private static final String[] PROFILE_KEYS = {
        "qualification", "aboutMe", "hobbies", "occupation", "country",
        "languages", "favouriteBook", "favouriteMusic", "favouriteFood",
        "favouriteSport", "interests", "skills",
        "isStudent", "isEmployed", "availableToHelp",
        "interestedInVoiceChatRooms",
        "dateOfBirth", "city", "gender"};
    private static final String[] PROFILE_LABELS = {
        "Qualification", "About me", "Hobbies", "Occupation", "Country",
        "Languages", "Favourite book", "Favourite music",
        "Favourite food", "Favourite sport", "Interests", "Skills",
        "Student", "Employed", "Available to help others",
        "Interested in voice chat rooms",
        "Date of birth", "City", "Gender"};
    private static final boolean[] PROFILE_PUBLIC_DEFAULTS = {
        true, true, true, true, true, true, true, true, true, true,
        true, true, false, false, true, true, false, true, false};
    // Free-text fields: {key, label, hint, max, multiline 1/0}.
    private static final String[][] PROFILE_TEXT_FIELDS = {
        {"qualification", "Qualification (optional)",
            "For example, Matric, FA, BA, MA, or your course name. "
                + "Maximum 120 characters.", "120", "0"},
        {"occupation", "Occupation (optional)",
            "Your job or work, if you want to share it. "
                + "Maximum 120 characters.", "120", "0"},
        {"aboutMe", "About me (optional)",
            "Write a little about yourself. Maximum 500 characters.",
            "500", "1"},
        {"hobbies", "Hobbies (optional)",
            "For example, cricket, reading, music. "
                + "Maximum 300 characters.", "300", "1"},
        {"interests", "Interests (optional)",
            "Things you are interested in. Maximum 300 characters.",
            "300", "1"},
        {"skills", "Skills (optional)",
            "For example, typing, teaching, computer skills. "
                + "Maximum 300 characters.", "300", "1"},
        {"languages", "Languages (optional)",
            "Languages you speak, for example Urdu, English, Punjabi. "
                + "Maximum 200 characters.", "200", "0"},
    };
    private static final String[][] PROFILE_FAVOURITE_FIELDS = {
        {"favouriteBook", "Favourite book (optional)",
            "Maximum 200 characters.", "200", "0"},
        {"favouriteMusic", "Favourite music (optional)",
            "Maximum 200 characters.", "200", "0"},
        {"favouriteFood", "Favourite food (optional)",
            "Maximum 200 characters.", "200", "0"},
        {"favouriteSport", "Favourite sport (optional)",
            "Maximum 200 characters.", "200", "0"},
    };
    // Yes / No / Prefer not to say questions: {key, label}.
    private static final String[][] PROFILE_YES_NO_FIELDS = {
        {"isStudent", "Student"},
        {"isEmployed", "Employed"},
        {"availableToHelp", "Available to help others"},
        {"interestedInVoiceChatRooms",
            "Interested in voice chat rooms"},
    };
    private static final String[][] YES_NO_VALUES = {
        {"yes", "Yes"}, {"no", "No"},
        {"prefer_not_to_say", "Prefer not to say"},
    };

    private static int profileKeyIndex(String key) {
        for (int i = 0; i < PROFILE_KEYS.length; i++) {
            if (PROFILE_KEYS[i].equals(key)) return i;
        }
        return -1;
    }
    private static String profileLabel(String key) {
        int i = profileKeyIndex(key);
        return i < 0 ? key : PROFILE_LABELS[i];
    }
    private static String visibilityLabel(String label, boolean isPublic) {
        return label + (isPublic
            ? ", public. Tap to make private"
            : ", private. Tap to make public");
    }
    /** One-swipe public/private toggle; applied immediately when
     *  the profile is sent (privacy never waits for approval). */
    private static Button addVisibilityToggle(final Ui.Screen screen,
            final String label, final boolean[] state, final int index) {
        final Button[] btn = new Button[1];
        btn[0] = screen.button(visibilityLabel(label, state[index]),
                new Ui.Action() {
            public void run() {
                state[index] = !state[index];
                btn[0].setText(visibilityLabel(label, state[index]));
                screen.announce(label + (state[index]
                    ? " is now public. " : " is now private. ")
                    + "Tap Send profile for approval to save this "
                    + "choice. Public/private choices apply "
                    + "immediately; profile changes wait for admin "
                    + "approval.");
            }
        });
        return btn[0];
    }
    private static void addProfileToggle(Ui.Screen screen, String key,
            boolean[] visibility, Button[] toggles) {
        int i = profileKeyIndex(key);
        if (i >= 0) {
            toggles[i] = addVisibilityToggle(
                screen, PROFILE_LABELS[i], visibility, i);
        }
    }
    /** One free-text profile field plus its public/private toggle. */
    private static void addProfileTextField(Ui.Screen screen,
            String[] spec, boolean[] visibility, Button[] toggles,
            java.util.Map<String, EditText> fields) {
        EditText field = screen.field(spec[1],
            "1".equals(spec[4]) ? Ui.INPUT_MULTILINE : Ui.INPUT_TEXT,
            spec[2]);
        fields.put(spec[0], field);
        addProfileToggle(screen, spec[0], visibility, toggles);
    }
    private static void paintYesNoButtons(Button[] btns, String label,
                                           String selected) {
        for (int i = 0; i < YES_NO_VALUES.length && i < btns.length; i++) {
            if (btns[i] == null) continue;
            btns[i].setText(label + ": " + YES_NO_VALUES[i][1]
                + (YES_NO_VALUES[i][0].equals(selected)
                    ? ", selected" : ""));
        }
    }
    // Online / last seen privacy choices, WhatsApp style.
    private static final String[][] PRESENCE_CHOICES = {
        {Presence.EVERYONE, "Everyone"},
        {Presence.ADMINS, "Admin team only"},
        {Presence.NOBODY, "Nobody"},
    };
    private static void paintPresenceButtons(Button[] btns,
                                             String selected) {
        for (int i = 0; i < PRESENCE_CHOICES.length
                && i < btns.length; i++) {
            if (btns[i] == null) continue;
            btns[i].setText("Who can see my online and last seen: "
                + PRESENCE_CHOICES[i][1]
                + (PRESENCE_CHOICES[i][0].equals(selected)
                    ? ", selected" : ""));
        }
    }
    private static String publicChatNotifLabel(boolean on) {
        return "Public chat notifications: " + (on
            ? "On. Tap to turn off" : "Off. Tap to turn on");
    }

    /** Yes / No / Prefer not to say selector, one swipe per choice. */
    private static void addYesNoField(final Ui.Screen screen,
            final String[] spec, boolean[] visibility, Button[] toggles,
            java.util.Map<String, String[]> answers,
            java.util.Map<String, Button[]> answerBtns) {
        final String label = spec[1];
        final String[] selected = {""};
        answers.put(spec[0], selected);
        final Button[] btns = new Button[YES_NO_VALUES.length];
        answerBtns.put(spec[0], btns);
        for (int i = 0; i < YES_NO_VALUES.length; i++) {
            final String value = YES_NO_VALUES[i][0];
            final String valueLabel = YES_NO_VALUES[i][1];
            btns[i] = screen.button(label + ": " + valueLabel,
                    new Ui.Action() {
                public void run() {
                    selected[0] = value;
                    paintYesNoButtons(btns, label, selected[0]);
                    screen.announce(label + ": " + valueLabel
                        + ", selected");
                }
            });
        }
        addProfileToggle(screen, spec[0], visibility, toggles);
    }

    private static boolean validDateOfBirth(String value) {
        if (!value.matches("\\d{4}-\\d{2}-\\d{2}")) return false;
        try {
            SimpleDateFormat f =
                new SimpleDateFormat("yyyy-MM-dd", Locale.ENGLISH);
            f.setLenient(false);
            Date d = f.parse(value);
            if (d == null || !f.format(d).equals(value)) return false;
            int year = Integer.parseInt(value.substring(0, 4));
            String today = f.format(new Date());
            return year >= 1900 && value.compareTo(today) < 0;
        } catch (Exception e) {
            return false;
        }
    }
    /** "1990-05-17" -> "17 May 1990" for speaking; raw value if odd. */
    static String dateOfBirthText(String value) {
        if (value == null || value.trim().isEmpty()) return "";
        try {
            SimpleDateFormat in =
                new SimpleDateFormat("yyyy-MM-dd", Locale.ENGLISH);
            in.setLenient(false);
            Date d = in.parse(value.trim());
            if (d == null) return value;
            return new SimpleDateFormat("d MMMM yyyy", Locale.ENGLISH)
                .format(d);
        } catch (Exception e) {
            return value;
        }
    }

    private static android.widget.LinearLayout.LayoutParams bodyLineParams(
            MainActivity act) {
        android.widget.LinearLayout.LayoutParams p =
            new android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = Math.round(12
            * act.getResources().getDisplayMetrics().density);
        return p;
    }

    /** Plain submitted-changes list for the pending banner. */
    private static String profileChangeValue(String field, String value) {
        if (value == null || value.trim().isEmpty()) return "not given";
        if ("gender".equals(field)) {
            String label = genderLabel(value);
            return label.isEmpty() ? value : label;
        }
        if ("dateOfBirth".equals(field)) return dateOfBirthText(value);
        if ("yes".equals(value)) return "Yes";
        if ("no".equals(value)) return "No";
        if ("prefer_not_to_say".equals(value)) {
            return "Prefer not to say";
        }
        return value;
    }
    private static String pendingProfileText(JSONObject pending) {
        JSONObject changes = ApiClient.obj(pending, "changes");
        if (changes.length() == 0) return "";
        StringBuilder sb = new StringBuilder(
            "Profile approval pending. Waiting for admin approval. "
            + "Submitted changes:");
        JSONObject nameChange = ApiClient.obj(changes, "name");
        if (nameChange.length() > 0) {
            sb.append(" Name: ")
                .append(profileChangeValue("name",
                    ApiClient.s(nameChange, "old")))
                .append(" to ")
                .append(profileChangeValue("name",
                    ApiClient.s(nameChange, "new")))
                .append(".");
        }
        String[][] contactChanges = {
            {"email", "Gmail"}, {"whatsapp", "WhatsApp"}};
        for (String[] cc : contactChanges) {
            JSONObject change = ApiClient.obj(changes, cc[0]);
            if (change.length() == 0) continue;
            sb.append(" ").append(cc[1]).append(": ")
                .append(profileChangeValue(cc[0],
                    ApiClient.s(change, "old")))
                .append(" to ")
                .append(profileChangeValue(cc[0],
                    ApiClient.s(change, "new")))
                .append(".");
            if ("email".equals(cc[0])) {
                sb.append(" After approval, a verification code")
                    .append(" goes to the new Gmail; your Gmail")
                    .append(" changes only when you enter that")
                    .append(" code. Until then your old Gmail")
                    .append(" keeps working.");
            }
        }
        for (int i = 0; i < PROFILE_KEYS.length; i++) {
            JSONObject change = ApiClient.obj(changes, PROFILE_KEYS[i]);
            if (change.length() == 0) continue;
            sb.append(" ").append(PROFILE_LABELS[i]).append(": ")
                .append(profileChangeValue(PROFILE_KEYS[i],
                    ApiClient.s(change, "old")))
                .append(" to ")
                .append(profileChangeValue(PROFILE_KEYS[i],
                    ApiClient.s(change, "new")))
                .append(".");
        }
        sb.append(" These changes will show only after the admin ")
            .append("approves them. Your current profile is shown ")
            .append("below. Sending again replaces the waiting ")
            .append("changes. ")
            .append("\u06cc\u06c1 \u062a\u0628\u062f\u06cc\u0644\u06cc\u0627\u06ba \u0627\u06cc\u0688\u0645\u0646 \u06a9\u06cc \u0645\u0646\u0638\u0648\u0631\u06cc \u06a9\u06d2 \u0628\u0639\u062f \u0646\u0638\u0631 \u0622\u0626\u06cc\u06ba \u06af\u06cc\u06d4 \u062f\u0648\u0628\u0627\u0631\u06c1 \u0628\u06be\u06cc\u062c\u0646\u06d2 \u0633\u06d2 \u0627\u0646\u062a\u0638\u0627\u0631 \u0648\u0627\u0644\u06cc \u062a\u0628\u062f\u06cc\u0644\u06cc\u0627\u06ba \u0628\u062f\u0644 \u062c\u0627\u0626\u06cc\u06ba \u06af\u06cc\u06d4 \u06a9\u0627\u0645\u0648\u06ba \u06a9\u06cc \u062c\u0627\u0646\u0686 \u06c1\u0648 \u0633\u06a9\u062a\u06cc \u06c1\u06d2\u060c \u0627\u0633 \u0644\u06cc\u06d2 \u0635\u0631\u0641 \u0633\u0686 \u0631\u067e\u0648\u0631\u0679 \u06a9\u0631\u06cc\u06ba\u061b \u062c\u06be\u0648\u0679\u0627 \u0627\u0644\u0632\u0627\u0645 \u06cc\u0627 \u062c\u06be\u0648\u0679\u06cc \u0631\u067e\u0648\u0631\u0679 \u067e\u0631 \u0645\u0627\u0644\u06a9 \u06a9\u06d2 \u0641\u06cc\u0635\u0644\u06d2 \u0633\u06d2 \u067e\u0627\u0628\u0646\u062f\u06cc \u0644\u06af \u0633\u06a9\u062a\u06cc \u06c1\u06d2\u06d4");
        return sb.toString();
    }
    private static void paintPendingProfile(
            android.widget.TextView pendingLine, JSONObject data) {
        JSONObject pending = ApiClient.obj(data, "pendingRequest");
        if (pending.length() == 0) {
            pending = ApiClient.obj(
                ApiClient.obj(data, "profile"), "pendingRequest");
        }
        String text = pendingProfileText(pending);
        pendingLine.setText(text);
        pendingLine.setVisibility(
            text.isEmpty() ? View.GONE : View.VISIBLE);
    }

    /**
     * My profile: name, private email/WhatsApp (no public option,
     * ever), rich optional categories each with a public/private
     * toggle, yes/no questions, Send profile for approval, then the
     * name-change request (same bundled approval). Fields show
     * current approved values; a banner lists submitted changes
     * waiting for approval.
     */
    public static Ui.Screen myProfile(final MainActivity act) {
        final Ui.Screen screen =
            new Ui.Screen(act, Lang.t(act, "myProfile"));
        screen.hint("All profile details are optional. Changes show "
            + "only after admin approval. Public/private choices "
            + "apply immediately when you send them, so making "
            + "something private never waits. Public means other "
            + "approved members can see it on your profile. Private "
            + "means only you and the admin team can see it. Your "
            + "email and WhatsApp are always private, have no public "
            + "option, and are never shown to other members. "
            + "\u067e\u0631\u0648\u0641\u0627\u0626\u0644 \u06a9\u06cc \u062a\u0645\u0627\u0645 \u062a\u0641\u0635\u06cc\u0644\u0627\u062a \u0627\u062e\u062a\u06cc\u0627\u0631\u06cc \u06c1\u06cc\u06ba\u06d4 \u062a\u0628\u062f\u06cc\u0644\u06cc\u0627\u06ba \u0627\u06cc\u0688\u0645\u0646 \u06a9\u06cc \u0645\u0646\u0638\u0648\u0631\u06cc \u06a9\u06d2 \u0628\u0639\u062f \u0646\u0638\u0631 \u0622\u0626\u06cc\u06ba \u06af\u06cc\u06d4 Public \u06cc\u0627 private \u06a9\u0627 \u0627\u0646\u062a\u062e\u0627\u0628 \u0641\u0648\u0631\u0627\u064b \u0644\u0627\u06af\u0648 \u06c1\u0648\u062a\u0627 \u06c1\u06d2\u06d4 Public \u06a9\u0627 \u0645\u0637\u0644\u0628 \u06c1\u06d2 \u062f\u0648\u0633\u0631\u06d2 \u0645\u0646\u0638\u0648\u0631 \u0634\u062f\u06c1 \u0645\u0645\u0628\u0631\u0632 \u062f\u06cc\u06a9\u06be \u0633\u06a9\u062a\u06d2 \u06c1\u06cc\u06ba\u060c private \u06a9\u0627 \u0645\u0637\u0644\u0628 \u06c1\u06d2 \u0635\u0631\u0641 \u0622\u067e \u0627\u0648\u0631 \u0627\u06cc\u0688\u0645\u0646 \u0679\u06cc\u0645\u06d4 \u0622\u067e \u06a9\u0627 \u0627\u06cc \u0645\u06cc\u0644 \u0627\u0648\u0631 WhatsApp \u06c1\u0645\u06cc\u0634\u06c1 private \u06c1\u06cc\u06ba \u0627\u0648\u0631 \u062f\u0648\u0633\u0631\u06d2 \u0645\u0645\u0628\u0631\u0632 \u06a9\u0648 \u06a9\u0628\u06be\u06cc \u0646\u06c1\u06cc\u06ba \u062f\u06a9\u06be\u0627\u0626\u06d2 \u062c\u0627\u062a\u06d2\u06d4");
        final int communityEnd = screen.childCount();
        final int languageStart = screen.childCount();
        Lang.addButton(screen, new Ui.Factory() {
            public Ui.Screen create() { return myProfile(act); }
        });
        String savedName = ApiClient.pref(act, "bcw_user_name");
        final android.widget.TextView nameLine = screen.line(
            Lang.t(act, "name") + ": "
            + (savedName.isEmpty() ? Lang.t(act, "loading") : savedName));
        String savedEmail = ApiClient.pref(act, "bcw_user_email");
        final android.widget.TextView emailLine = screen.line(
            Lang.t(act, "email") + ": "
            + (savedEmail.isEmpty() ? Lang.t(act, "loading") : savedEmail)
            + ". " + Lang.t(act, "privateNeverShown"));
        String savedWhatsapp = ApiClient.pref(act, "bcw_user_whatsapp");
        final android.widget.TextView whatsappLine = screen.line(
            Lang.t(act, "whatsappShort") + ": "
            + (savedWhatsapp.isEmpty()
                ? Lang.t(act, "loading") : savedWhatsapp)
            + ". " + Lang.t(act, "privateNeverShown"));
        final android.widget.TextView pendingLine = screen.line("");
        pendingLine.setVisibility(View.GONE);
        // My friends (owner order 2026-12-24, decoupled
        // 2026-12-24 night): Friends / Sent / Received
        // pending. Visibility follows the Friend requests
        // feature alone (On for ordinary members), NOT
        // Personal messages: Hidden removes it, Off shows
        // Coming soon, On (or tester/Admin testing) opens it.
        if (!FeatureStates.isHidden(act,
                FeatureStates.FRIEND_REQUESTS)) {
            final boolean friendsOff = !FeatureStates.isOn(act,
                FeatureStates.FRIEND_REQUESTS);
            screen.button(friendsOff
                    ? "My friends, coming soon" : "My friends",
                new Ui.Action() {
                public void run() {
                    if (friendsOff) {
                        screen.info(FeatureStates
                            .comingSoonNotice("Friend requests"));
                        return;
                    }
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return PersonalMessages
                                .friendsScreen(act);
                        }
                    });
                }
            });
        }
        // Friend requests settings live in my own profile
        // (owner order 2026-12-27), not in the personal
        // chat list. Same visibility rule as My friends.
        if (!FeatureStates.isHidden(act,
                FeatureStates.FRIEND_REQUESTS)) {
            screen.button("Friend requests settings",
                new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return PersonalMessages
                                .settingsScreen(act);
                        }
                    });
                }
            });
        }
        // Own presence + who may see it + public chat
        // notifications. Sent with the profile payload as
        // presenceVisibility / publicChatNotifications; like the
        // public/private choices these apply immediately when
        // sent, never waiting for profile approval.
        final android.widget.TextView presenceLine = screen.line("");
        presenceLine.setVisibility(View.GONE);
        screen.subheading("Online and last seen");
        screen.hint("Choose who can see when you are online and "
            + "when you were last seen, like WhatsApp. Everyone "
            + "means all approved members. Admin team only means "
            + "only the admin team. Nobody means no one sees it. "
            + "Tap Send profile for approval to "
            + "save these choices. "
            + "\u0627\u0646\u062a\u062e\u0627\u0628 \u06a9\u0631\u06cc\u06ba \u06a9\u06c1 \u0622\u067e \u06a9\u06cc online \u0627\u0648\u0631 last seen \u06a9\u0648\u0646 \u062f\u06cc\u06a9\u06be \u0633\u06a9\u062a\u0627 \u06c1\u06d2\u060c WhatsApp \u06a9\u06cc \u0637\u0631\u062d\u06d4 Everyone \u06a9\u0627 \u0645\u0637\u0644\u0628 \u062a\u0645\u0627\u0645 \u0645\u0646\u0638\u0648\u0631 \u0634\u062f\u06c1 \u0645\u0645\u0628\u0631\u0632\u060c Admin team only \u06a9\u0627 \u0645\u0637\u0644\u0628 \u0635\u0631\u0641 \u0627\u06cc\u0688\u0645\u0646 \u0679\u06cc\u0645\u060c \u0627\u0648\u0631 Nobody \u06a9\u0627 \u0645\u0637\u0644\u0628 \u06a9\u0648\u0626\u06cc \u0646\u06c1\u06cc\u06ba\u06d4 \u06cc\u06c1 \u0627\u0646\u062a\u062e\u0627\u0628 \u0645\u062d\u0641\u0648\u0638 \u06a9\u0631\u0646\u06d2 \u06a9\u06d2 \u0644\u06cc\u06d2 Send profile for approval \u067e\u0631 \u0679\u06cc\u067e \u06a9\u0631\u06cc\u06ba\u06d4");
        final String[] presenceVisibility = {
            Presence.normalizeVisibility(ApiClient.pref(act,
                "bcw_presence_visibility"))};
        final Button[] presenceBtns =
            new Button[PRESENCE_CHOICES.length];
        for (int i = 0; i < PRESENCE_CHOICES.length; i++) {
            final String value = PRESENCE_CHOICES[i][0];
            final String valueLabel = PRESENCE_CHOICES[i][1];
            presenceBtns[i] = screen.button(
                "Who can see my online and last seen: " + valueLabel,
                new Ui.Action() {
                    public void run() {
                        presenceVisibility[0] = value;
                        paintPresenceButtons(presenceBtns, value);
                        screen.announce("Who can see my online and "
                            + "last seen: " + valueLabel
                            + ", selected. Tap Send profile for "
                            + "approval to save this choice.");
                    }
                });
        }
        paintPresenceButtons(presenceBtns, presenceVisibility[0]);
        final boolean[] publicChatNotifications = {
            ApiClient.prefs(act).getBoolean(
                "bcw_public_chat_notifications", true)};
        final Button[] publicChatNotifBtn = new Button[1];
        // Public chat notifications and Notification sounds
        // moved to Settings (owner order 2026-12-22 night);
        // the same saved choices live there now.


        final boolean[] visibility = PROFILE_PUBLIC_DEFAULTS.clone();
        final Button[] toggles = new Button[PROFILE_KEYS.length];
        final java.util.Map<String, EditText> fields =
            new java.util.HashMap<String, EditText>();
        final java.util.Map<String, String[]> answers =
            new java.util.HashMap<String, String[]>();
        final java.util.Map<String, Button[]> answerBtns =
            new java.util.HashMap<String, Button[]>();

        screen.subheading("Name, Gmail and WhatsApp");
        screen.hint("Your full name, Gmail and WhatsApp number "
            + "are part of this same profile approval. Change "
            + "them here and tap Send profile for approval; "
            + "nothing changes until the admin team approves. "
            + "For a new Gmail, after approval a verification "
            + "code goes to the new Gmail and your Gmail changes "
            + "only when you enter that code; until then your "
            + "old Gmail keeps working. Keep your real WhatsApp "
            + "number here: the admin team may need it for a "
            + "verification code or password help. Gmail and "
            + "WhatsApp are never shown to other members.");
        final EditText nameField = screen.field("Full name",
            Ui.INPUT_TEXT, "Your full name, as members see it.");
        nameField.setText(savedName);
        fields.put("name", nameField);
        final EditText emailField = screen.field("Gmail",
            Ui.INPUT_EMAIL,
            "Your Gmail address ending in @gmail.com. Never "
                + "shown to other members.");
        emailField.setText(savedEmail);
        fields.put("email", emailField);
        final EditText whatsappField = screen.field(
            "WhatsApp number", Ui.INPUT_PHONE,
            "Your real WhatsApp number with country code, for "
                + "example +923001234567. Never shown to other "
                + "members. The admin team may need it for a "
                + "verification code or password help.");
        whatsappField.setText(savedWhatsapp);
        fields.put("whatsapp", whatsappField);
        screen.subheading(Lang.t(act, "profileDetails"));
        for (String[] spec : PROFILE_TEXT_FIELDS) {
            addProfileTextField(screen, spec, visibility, toggles,
                fields);
        }
        screen.subheading(Lang.t(act, "favourites"));
        for (String[] spec : PROFILE_FAVOURITE_FIELDS) {
            addProfileTextField(screen, spec, visibility, toggles,
                fields);
        }
        screen.subheading(Lang.t(act, "place"));
        final EditText city = screen.field("City (optional)",
            Ui.INPUT_TEXT,
            "The city you write here. Your phone location city is "
                + "never shown on your profile. Maximum 100 "
                + "characters. "
                + "\u06cc\u06c1\u0627\u06ba \u0648\u06c1 \u0634\u06c1\u0631 \u0644\u06a9\u06be\u06cc\u06ba \u062c\u0648 \u0622\u067e \u0686\u0627\u06c1\u062a\u06d2 \u06c1\u06cc\u06ba\u06d4 \u0641\u0648\u0646 \u06a9\u06d2 \u0645\u0642\u0627\u0645 \u0648\u0627\u0644\u0627 \u0634\u06c1\u0631 \u0622\u067e \u06a9\u06cc \u067e\u0631\u0648\u0641\u0627\u0626\u0644 \u067e\u0631 \u06a9\u0628\u06be\u06cc \u0646\u06c1\u06cc\u06ba \u062f\u06a9\u06be\u0627\u06cc\u0627 \u062c\u0627\u062a\u0627\u06d4");
        city.setText(ApiClient.pref(act, "bcw_user_city"));
        fields.put("city", city);
        addProfileToggle(screen, "city", visibility, toggles);
        addProfileTextField(screen,
            new String[]{"country", "Country (optional)",
                "Maximum 100 characters.", "100", "0"},
            visibility, toggles, fields);
        screen.subheading(Lang.t(act, "dobGender"));
        final EditText dateOfBirth = screen.field(
            "Date of birth (optional)", Ui.INPUT_TEXT,
            "Write year, month, day like 1990-05-17. Leave empty if "
                + "you do not want to add it. "
                + "\u0633\u0627\u0644\u060c \u0645\u06c1\u06cc\u0646\u06c1\u060c \u062f\u0646 \u0627\u0633 \u0637\u0631\u062d \u0644\u06a9\u06be\u06cc\u06ba: 1990-05-17\u06d4 \u0646\u06c1 \u0634\u0627\u0645\u0644 \u06a9\u0631\u0646\u0627 \u0686\u0627\u06c1\u06cc\u06ba \u062a\u0648 \u062e\u0627\u0644\u06cc \u0686\u06be\u0648\u0691 \u062f\u06cc\u06ba\u06d4");
        fields.put("dateOfBirth", dateOfBirth);
        addProfileToggle(screen, "dateOfBirth", visibility, toggles);
        final String[] selectedGender = {
            ApiClient.pref(act, "bcw_user_gender")};
        int dobToggleIndex = profileKeyIndex("dateOfBirth");
        final GenderSection gender = addGenderSection(screen,
            genderHeading(act),
            "Gender: choose Male, Female or Other. A gender "
            + "change is part of the approval request. "
            + "\u062c\u0646\u0633: \u0645\u0631\u062f\u060c \u0639\u0648\u0631\u062a \u06cc\u0627 \u062f\u06cc\u06af\u0631 \u0645\u0646\u062a\u062e\u0628 \u06a9\u0631\u06cc\u06ba\u06d4 \u062c\u0646\u0633 \u06a9\u06cc \u062a\u0628\u062f\u06cc\u0644\u06cc \u0628\u06be\u06cc \u0645\u0646\u0638\u0648\u0631\u06cc \u06a9\u06cc \u062f\u0631\u062e\u0648\u0627\u0633\u062a \u06a9\u0627 \u062d\u0635\u06c1 \u06c1\u06d2\u06d4",
            selectedGender, null,
            dobToggleIndex >= 0 ? toggles[dobToggleIndex] : null);
        final Button[] genderBtns = gender.buttons;
        addProfileToggle(screen, "gender", visibility, toggles);
        screen.subheading(Lang.t(act, "yesNoQuestions"));
        screen.hint("For each question choose Yes, No or Prefer not "
            + "to say. All are optional. "
            + "\u06c1\u0631 \u0633\u0648\u0627\u0644 \u06a9\u06d2 \u0644\u06cc\u06d2 Yes\u060c No \u06cc\u0627 Prefer not to say \u0645\u0646\u062a\u062e\u0628 \u06a9\u0631\u06cc\u06ba\u06d4 \u0633\u0628 \u0627\u062e\u062a\u06cc\u0627\u0631\u06cc \u06c1\u06cc\u06ba\u06d4");
        for (String[] spec : PROFILE_YES_NO_FIELDS) {
            addYesNoField(screen, spec, visibility, toggles,
                answers, answerBtns);
        }
        screen.hint("Tap Send profile for approval when you are "
            + "ready. Your changes will show only after the admin "
            + "approves them. Public/private choices apply "
            + "immediately. "
            + "\u062a\u06cc\u0627\u0631 \u06c1\u0648\u06ba \u062a\u0648 Send profile for approval \u067e\u0631 \u0679\u06cc\u067e \u06a9\u0631\u06cc\u06ba\u06d4 \u062a\u0628\u062f\u06cc\u0644\u06cc\u0627\u06ba \u0627\u06cc\u0688\u0645\u0646 \u06a9\u06cc \u0645\u0646\u0638\u0648\u0631\u06cc \u06a9\u06d2 \u0628\u0639\u062f \u0646\u0638\u0631 \u0622\u0626\u06cc\u06ba \u06af\u06cc\u060c public \u06cc\u0627 private \u06a9\u0627 \u0627\u0646\u062a\u062e\u0627\u0628 \u0641\u0648\u0631\u0627\u064b \u0644\u0627\u06af\u0648 \u06c1\u0648\u06af\u0627\u06d4");
        screen.placeStatus();
        final boolean[] loaded = {false};
        final Button[] saveBtn = new Button[1];
        saveBtn[0] = screen.button(Lang.t(act, "sendProfile"),
                new Ui.Action() {
            public void run() {
                if (!loaded[0]) {
                    screen.err("Your profile is still loading. "
                        + "Please wait, then tap Send profile for "
                        + "approval again.");
                    return;
                }
                JSONObject payload = new JSONObject();
                try {
                    String[][] allText = new String[
                        PROFILE_TEXT_FIELDS.length
                        + PROFILE_FAVOURITE_FIELDS.length + 1][];
                    int n = 0;
                    for (String[] spec : PROFILE_TEXT_FIELDS) {
                        allText[n++] = spec;
                    }
                    for (String[] spec : PROFILE_FAVOURITE_FIELDS) {
                        allText[n++] = spec;
                    }
                    allText[n] = new String[]{"country", "Country",
                        "", "100", "0"};
                    for (String[] spec : allText) {
                        EditText field = fields.get(spec[0]);
                        String value = field == null ? ""
                            : field.getText().toString().trim();
                        int max = Integer.parseInt(spec[3]);
                        if (value.length() > max) {
                            screen.err(profileLabel(spec[0])
                                + " is too long. Keep it under " + max
                                + " characters.");
                            if (field != null) field.requestFocus();
                            return;
                        }
                        payload.put(spec[0], value);
                    }
                    String cityValue = city.getText().toString().trim();
                    if (cityValue.length() > 100) {
                        screen.err("City is too long. "
                            + "Keep it under 100 characters.");
                        city.requestFocus();
                        return;
                    }
                    payload.put("city", cityValue);
                    String dobValue =
                        dateOfBirth.getText().toString().trim();
                    if (!dobValue.isEmpty()
                            && !validDateOfBirth(dobValue)) {
                        screen.err("Date of birth must be written like "
                            + "1990-05-17, year, month, day, and must "
                            + "be a real date in the past. Leave it "
                            + "empty if you do not want to add it.");
                        dateOfBirth.requestFocus();
                        return;
                    }
                    payload.put("dateOfBirth", dobValue);
                    if (genderLabel(selectedGender[0]).isEmpty()) {
                        screen.err("Please choose your gender: Male, "
                            + "Female or Other.");
                        Ui.focusForAccessibility(gender.heading, 700);
                        return;
                    }
                    payload.put("gender", selectedGender[0]);
                    for (String[] spec : PROFILE_YES_NO_FIELDS) {
                        String[] answer = answers.get(spec[0]);
                        payload.put(spec[0],
                            answer == null ? "" : answer[0]);
                    }
                    JSONObject vis = new JSONObject();
                    for (int i = 0; i < PROFILE_KEYS.length; i++) {
                        vis.put(PROFILE_KEYS[i],
                            visibility[i] ? "public" : "private");
                    }
                    payload.put("visibility", vis);
                    payload.put("presenceVisibility",
                        presenceVisibility[0]);
                    String nameValue =
                        nameField.getText().toString().trim();
                    if (nameValue.length() < 2) {
                        screen.err("Write your full name first.");
                        nameField.requestFocus();
                        return;
                    }
                    String emailValue =
                        emailField.getText().toString().trim();
                    if (!isGmail(emailValue)) {
                        screen.err("Please use a Gmail address "
                            + "ending in @gmail.com.");
                        emailField.requestFocus();
                        return;
                    }
                    String whatsappValue =
                        whatsappField.getText().toString().trim();
                    if (whatsappValue.replaceAll("[^0-9]", "")
                            .length() < 7) {
                        screen.err("Write your real WhatsApp "
                            + "number with country code.");
                        whatsappField.requestFocus();
                        return;
                    }
                    payload.put("name", nameValue);
                    payload.put("email", emailValue);
                    payload.put("whatsapp", whatsappValue);
                } catch (Exception e) {
                    screen.err("Profile could not be sent. "
                        + "Please try again.");
                    return;
                }
                screen.busy(saveBtn[0], true);
                screen.info("Sending profile for approval, please wait");
                ApiClient.post(act, "/api/me/profile", payload,
                    new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            screen.busy(saveBtn[0], false);
                            JSONObject profile =
                                ApiClient.obj(data, "profile");
                            if (profile.length() > 0) {
                                applyMyProfile(act, profile, nameLine,
                                    emailLine, whatsappLine, fields,
                                    answers, answerBtns,
                                    selectedGender, genderBtns,
                                    visibility, toggles, presenceLine,
                                    presenceVisibility, presenceBtns,
                                    publicChatNotifications,
                                    publicChatNotifBtn[0]);
                            }
                            paintPendingProfile(pendingLine, data);
                            if (ApiClient.obj(data,
                                    "pendingRequest").length() > 0
                                    || ApiClient.obj(ApiClient.obj(
                                        data, "profile"),
                                        "pendingRequest")
                                        .length() > 0) {
                                saveBtn[0].setText("Request sent "
                                    + "for approval, please wait");
                                saveBtn[0].setEnabled(false);
                            }
                            ApiClient.putPref(act,
                                "bcw_presence_visibility",
                                presenceVisibility[0]);
                            ApiClient.prefs(act).edit().putBoolean(
                                "bcw_public_chat_notifications",
                                publicChatNotifications[0]).apply();
                            String msg = ApiClient.s(data, "message");
                            screen.ok(msg.isEmpty()
                                ? "Profile sent for approval. "
                                    + "\u067e\u0631\u0648\u0641\u0627\u0626\u0644 \u0645\u0646\u0638\u0648\u0631\u06cc \u06a9\u06d2 \u0644\u06cc\u06d2 \u0628\u06be\u06cc\u062c \u062f\u06cc \u06af\u0626\u06cc \u06c1\u06d2\u06d4"
                                : msg);
                        }
                        public void onError(ApiClient.ApiException e) {
                            screen.busy(saveBtn[0], false);
                            screen.err(e.status == 0
                                ? "Profile not sent. My profile needs "
                                    + "internet and you are offline now. "
                                    + "Your writing is still on this "
                                    + "screen. "
                                    + "\u067e\u0631\u0648\u0641\u0627\u0626\u0644 \u0646\u06c1\u06cc\u06ba \u0628\u06be\u06cc\u062c\u06cc \u06af\u0626\u06cc\u06d4 \u0627\u0646\u0679\u0631\u0646\u06cc\u0679 \u0686\u0627\u06c1\u06cc\u06d2 \u0627\u0648\u0631 \u0622\u067e \u0622\u0641 \u0644\u0627\u0626\u0646 \u06c1\u06cc\u06ba\u06d4 \u0622\u067e \u06a9\u06cc \u0644\u06a9\u06be\u0627\u0626\u06cc \u0627\u0633\u06cc \u0627\u0633\u06a9\u0631\u06cc\u0646 \u067e\u0631 \u0645\u0648\u062c\u0648\u062f \u06c1\u06d2\u06d4"
                                : e.getMessage());
                        }
                    });
            }
        });
        saveBtn[0].setEnabled(false);
        // After Save the button reads "Request sent for
        // approval, please wait" and stays disabled; editing
        // any field brings Send back so the same pending
        // request can be updated (owner 2026-12-24).
        final android.text.TextWatcher profileEdited =
            new android.text.TextWatcher() {
                public void beforeTextChanged(CharSequence s,
                        int a, int b, int c) {}
                public void onTextChanged(CharSequence s,
                        int a, int b, int c) {}
                public void afterTextChanged(
                        android.text.Editable s) {
                    if (loaded[0] && !saveBtn[0].isEnabled()) {
                        saveBtn[0].setText(
                            Lang.t(act, "sendProfile"));
                        saveBtn[0].setEnabled(true);
                    }
                }
            };
        for (EditText f : fields.values()) {
            f.addTextChangedListener(profileEdited);
        }
        final Button[] retryBtn = new Button[1];
        final Runnable[] load = new Runnable[1];
        retryBtn[0] = screen.button(Lang.t(act, "loadProfileAgain"),
                new Ui.Action() {
            public void run() { load[0].run(); }
        });
        retryBtn[0].setVisibility(View.GONE);
        load[0] = new Runnable() {
            public void run() {
                retryBtn[0].setVisibility(View.GONE);
                screen.info("Loading your profile. Please wait.");
                ApiClient.get(act, "/api/me/profile", true,
                    new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            if (!act.isCurrent(screen)) return;
                            JSONObject profile =
                                ApiClient.obj(data, "profile");
                            if (profile.length() > 0) {
                                applyMyProfile(act, profile, nameLine,
                                    emailLine, whatsappLine, fields,
                                    answers, answerBtns,
                                    selectedGender, genderBtns,
                                    visibility, toggles, presenceLine,
                                    presenceVisibility, presenceBtns,
                                    publicChatNotifications,
                                    publicChatNotifBtn[0]);
                            }
                            paintPendingProfile(pendingLine, data);
                            loaded[0] = true;
                            if (ApiClient.obj(data,
                                    "pendingRequest").length() > 0
                                    || ApiClient.obj(ApiClient.obj(
                                        data, "profile"),
                                        "pendingRequest")
                                        .length() > 0) {
                                saveBtn[0].setText("Request sent "
                                    + "for approval, please wait");
                                saveBtn[0].setEnabled(false);
                            } else {
                                saveBtn[0].setEnabled(true);
                            }
                            screen.info("");
                        }
                        public void onError(ApiClient.ApiException e) {
                            if (!act.isCurrent(screen)) return;
                            retryBtn[0].setVisibility(View.VISIBLE);
                            screen.err(e.status == 0
                                ? "My profile needs internet. You are "
                                    + "offline now. Tap Load my profile "
                                    + "again when you are back online."
                                : e.getMessage()
                                    + " Tap Load my profile again.");
                        }
                    });
            }
        };
        load[0].run();
        screen.subheading("Account safety");
        screen.button(gmailHomeLabel(act), new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return gmailChange(act);
                    }
                });
            }
        });
        screen.hint("After the admin team approves a new Gmail "
            + "from your profile, a code goes to the new Gmail. "
            + "Enter that code here; your Gmail changes only "
            + "then.");
        screen.button("Delete my account", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return deleteAccount(act);
                    }
                });
            }
        });
        screen.hint("Delete your account and your personal "
            + "data permanently. This cannot be undone.");
        screen.button(Lang.t(act, "back"), new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }

    /** Fill the My profile screen (and prefs) from the server profile.
     *  Fields show current approved values, never pending ones. */
    private static void applyMyProfile(MainActivity act, JSONObject profile,
            android.widget.TextView nameLine,
            android.widget.TextView emailLine,
            android.widget.TextView whatsappLine,
            java.util.Map<String, EditText> fields,
            java.util.Map<String, String[]> answers,
            java.util.Map<String, Button[]> answerBtns,
            String[] selectedGender, Button[] genderBtns,
            boolean[] visibility, Button[] toggles,
            android.widget.TextView presenceLine,
            String[] presenceVisibility, Button[] presenceBtns,
            boolean[] publicChatNotifications,
            Button publicChatNotifBtn) {
        String name = ApiClient.s(profile, "name");
        if (!name.isEmpty()) {
            nameLine.setText(Lang.t(act, "name") + ": " + name);
            ApiClient.putPref(act, "bcw_user_name", name);
        }
        String email = ApiClient.s(profile, "email");
        if (!email.isEmpty()) {
            emailLine.setText(Lang.t(act, "email") + ": " + email
                + ". " + Lang.t(act, "privateNeverShown"));
            ApiClient.putPref(act, "bcw_user_email", email);
        }
        String whatsapp = ApiClient.s(profile, "whatsapp");
        if (!whatsapp.isEmpty()) {
            whatsappLine.setText(Lang.t(act, "whatsappShort")
                + ": " + whatsapp
                + ". " + Lang.t(act, "privateNeverShown"));
            ApiClient.putPref(act, "bcw_user_whatsapp", whatsapp);
        }
        for (java.util.Map.Entry<String, EditText> e
                : fields.entrySet()) {
            e.getValue().setText(ApiClient.s(profile, e.getKey()));
        }
        ApiClient.putPref(act, "bcw_user_city",
            ApiClient.s(profile, "city"));
        for (String[] spec : PROFILE_YES_NO_FIELDS) {
            String[] answer = answers.get(spec[0]);
            if (answer != null) {
                answer[0] = ApiClient.s(profile, spec[0]);
                Button[] btns = answerBtns.get(spec[0]);
                if (btns != null) {
                    paintYesNoButtons(btns, spec[1], answer[0]);
                }
            }
        }
        String gender = ApiClient.s(profile, "gender")
            .trim().toLowerCase(Locale.ENGLISH);
        if (!genderLabel(gender).isEmpty()) {
            selectedGender[0] = gender;
            paintGenderButtons(genderBtns, selectedGender[0]);
            ApiClient.putPref(act, "bcw_user_gender", gender);
        }
        JSONObject vis = ApiClient.obj(profile, "visibility");
        if (vis.length() == 0) {
            vis = ApiClient.obj(profile, "profileVisibility");
        }
        for (int i = 0; i < PROFILE_KEYS.length; i++) {
            String v = ApiClient.s(vis, PROFILE_KEYS[i]);
            if ("public".equals(v)) visibility[i] = true;
            else if ("private".equals(v)) visibility[i] = false;
            if (toggles[i] != null) {
                toggles[i].setText(
                    visibilityLabel(PROFILE_LABELS[i], visibility[i]));
            }
        }
        // Own presence + privacy/notification choices, when the
        // backend sends them (nested or flattened, see Presence).
        String ownPresence = Presence.label(profile);
        if (!ownPresence.isEmpty() && presenceLine != null) {
            presenceLine.setText("You: " + ownPresence);
            presenceLine.setVisibility(View.VISIBLE);
        }
        String savedVisibility = Presence.visibilityOf(profile);
        if (!savedVisibility.isEmpty()) {
            presenceVisibility[0] = savedVisibility;
            paintPresenceButtons(presenceBtns, savedVisibility);
            ApiClient.putPref(act, "bcw_presence_visibility",
                savedVisibility);
        }
        Boolean savedNotif =
            Presence.publicChatNotificationsOf(profile);
        if (savedNotif != null) {
            publicChatNotifications[0] = savedNotif.booleanValue();
            if (publicChatNotifBtn != null) {
                publicChatNotifBtn.setText(publicChatNotifLabel(
                    publicChatNotifications[0]));
            }
            ApiClient.prefs(act).edit().putBoolean(
                "bcw_public_chat_notifications",
                publicChatNotifications[0]).apply();
        }
    }

    /**
     * Another member's public profile (from Public chat): only the
     * fields that member marked public and filled in. Email and
     * WhatsApp are never shown.
     */
    /** Online members list (owner order 2026-12-22): tap a
     *  name to open that member's profile, like BCW Admin. */
    public static Ui.Screen onlineMembers(final MainActivity act) {
        final Ui.Screen screen =
            new Ui.Screen(act, "Online members");
        final android.widget.TextView hintView = screen.hintStop(
            "Members online in BCW Tools Pro right now. "
            + "Swipe through the names.");
        final int[] announcedCount = {-1};
        final android.widget.LinearLayout body =
            new android.widget.LinearLayout(act);
        body.setOrientation(android.widget.LinearLayout.VERTICAL);
        screen.add(body);
        body.addView(Ui.loadingText(act), bodyLineParams(act));
        screen.placeStatus();
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        ApiClient.get(act, "/api/users/online", true,
                new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                if (!act.isCurrent(screen)) return;
                body.removeAllViews();
                JSONArray members = ApiClient.arr(data, "members");
                // Every approved member may tap an online
                // name to open that member's public profile
                // (owner order 2026-12-25): while Find a
                // member is Off for ordinary members, this
                // online profile is their only place to
                // send a friend request, and the Owner's
                // profile here carries Message Owner. Only
                // public profile fields are ever shown.
                hintView.setText(
                    "Members online in BCW Tools Pro right now. "
                    + "Swipe through the names. Tap a name to "
                    + "open their profile.");
                if (members.length() == 0) {
                    body.addView(Ui.lineText(act,
                        "No members online right now."),
                        bodyLineParams(act));
                    return;
                }
                for (int i = 0; i < members.length(); i++) {
                    final JSONObject m = members.optJSONObject(i);
                    if (m == null) continue;
                    final String memberName =
                        ApiClient.s(m, "name");
                    String label = memberName
                        + ApiClient.tagSuffix(m)
                        + Presence.suffix(m);
                    String memberId = ApiClient.s(m, "userId");
                    if (memberId.isEmpty()) {
                        memberId = ApiClient.s(m, "id");
                    }
                    final String profileId = memberId;
                    if (!profileId.isEmpty()) {
                        screen.buttonIn(body,
                            label + ". Tap to open profile", 0,
                            new Ui.Action() {
                                public void run() {
                                    act.navShow(
                                        new Ui.Factory() {
                                            public Ui.Screen
                                                    create() {
                                                return memberProfile(
                                                    act, profileId,
                                                    memberName,
                                                    "online");
                                            }
                                        });
                                }
                            });
                    } else {
                        body.addView(Ui.lineText(act, label),
                            bodyLineParams(act));
                    }
                }
                // Cached copy first, fresh copy behind it:
                // announce only the first paint, or when
                // the count really changed.
                if (announcedCount[0] != members.length()) {
                    announcedCount[0] = members.length();
                    screen.announce(members.length()
                        + (members.length() == 1
                            ? " member online."
                            : " members online."));
                }
            }
            public void onError(ApiClient.ApiException e) {
                if (!act.isCurrent(screen)) return;
                body.removeAllViews();
                screen.err(e.getMessage());
            }
        });
        return screen;
    }

    public static Ui.Screen memberProfile(final MainActivity act,
            final String userId, String knownName) {
        return memberProfile(act, userId, knownName, "");
    }

    /** Source: "online" / "find-member" may offer a new
     *  friend request; every other source (Public chat
     *  included) never does. */
    public static Ui.Screen memberProfile(final MainActivity act,
            final String userId, String knownName,
            final String source) {
        final String titleName = knownName == null
            || knownName.trim().isEmpty() ? "Member" : knownName.trim();
        final Ui.Screen screen =
            new Ui.Screen(act, "Profile, " + titleName);
        screen.hint("Only the details this member chose to make "
            + "public are shown. Email and WhatsApp are never shown.");
        final android.widget.LinearLayout body =
            new android.widget.LinearLayout(act);
        body.setOrientation(android.widget.LinearLayout.VERTICAL);
        screen.add(body);
        body.addView(Ui.loadingText(act),
            bodyLineParams(act));
        screen.placeStatus();
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        ApiClient.get(act, "/api/users/" + ApiClient.enc(userId)
                + "/profile", true, new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                if (!act.isCurrent(screen)) return;
                JSONObject profile = ApiClient.obj(data, "profile");
                body.removeAllViews();
                String name = ApiClient.s(profile, "name");
                if (name.isEmpty()) name = titleName;
                body.addView(Ui.lineText(act, "Name: " + name
                        + ApiClient.tagSuffix(profile)),
                    bodyLineParams(act));
                // Friend state button right after the name
                // (owner order 2026-12-24): Send friend
                // request / Request sent, cancel / Accept and
                // Decline / Message, then the details below.
                PersonalMessages.addRelationshipButtons(act,
                    screen, body, userId, name,
                    ApiClient.obj(profile, "relationship"),
                    source);
                // WhatsApp-style presence, only when this member's
                // privacy choice allows us to see it (backend
                // omits it otherwise; nothing is shown then).
                String presence = Presence.label(profile);
                if (!presence.isEmpty()) {
                    body.addView(Ui.lineText(act, presence),
                        bodyLineParams(act));
                }
                int shown = 0;
                // Server already filtered to public + filled fields;
                // email/WhatsApp are never in this response.
                for (int i = 0; i < PROFILE_KEYS.length; i++) {
                    String value = ApiClient.s(profile, PROFILE_KEYS[i]);
                    if (value.trim().isEmpty()
                            || "prefer_not_to_say".equals(value)) {
                        continue;
                    }
                    body.addView(Ui.lineText(act, PROFILE_LABELS[i]
                        + ": " + profileChangeValue(
                            PROFILE_KEYS[i], value)),
                        bodyLineParams(act));
                    shown++;
                }
                if (shown == 0) {
                    body.addView(Ui.lineText(act, name
                        + " has not shared more profile details."),
                        bodyLineParams(act));
                }
            }
            public void onError(ApiClient.ApiException e) {
                if (!act.isCurrent(screen)) return;
                body.removeAllViews();
                String msg = e.status == 0
                    ? "Profile needs internet. You are offline now."
                    : e.getMessage();
                body.addView(Ui.lineText(act, msg), bodyLineParams(act));
                screen.err(msg);
            }
        });
        return screen;
    }

    private static boolean isWhatsappCommunity(String type) {
        return "whatsapp_group".equals(type);
    }
    private static boolean isWhatsappChannel(String type) {
        return "whatsapp_channel".equals(type);
    }
    /** Link type in plain words, spoken with every item so a
     *  WhatsApp group, WhatsApp Channel and YouTube channel
     *  are never confused with each other. */
    private static String communityTypeWords(String type) {
        return isWhatsappCommunity(type) ? "WhatsApp group"
            : isWhatsappChannel(type) ? "WhatsApp Channel"
            : "YouTube channel";
    }
    private static String communityTitle(String type) {
        return isWhatsappCommunity(type)
            ? "Public WhatsApp Groups"
            : isWhatsappChannel(type) ? "WhatsApp Channels"
            : "YouTube Channels";
    }
    private static String communityName(JSONObject item, String type) {
        String name = ApiClient.s(item, "verifiedName").trim();
        if (name.isEmpty()) name = ApiClient.s(item, "submittedName").trim();
        if (name.isEmpty()) name = communityTypeWords(type);
        return name;
    }
    /** "about N members, as told by owner", or "" when not given. */
    private static String approxMembersText(JSONObject item,
            String type) {
        if (item == null || !item.has("approxMembers")
                || item.isNull("approxMembers")) {
            return "";
        }
        String raw = ApiClient.s(item, "approxMembers").trim();
        if (raw.isEmpty() || "0".equals(raw)) return "";
        try {
            double n = Double.parseDouble(raw);
            if (n <= 0) return "";
            raw = n == Math.floor(n)
                ? String.valueOf((long) n) : String.valueOf(n);
        } catch (Exception ignored) {
            // Keep the owner's own words/number as sent by the server.
        }
        return "about " + raw + (isWhatsappCommunity(type)
            ? " members, as told by owner"
            : " followers");
    }
    private static void addSentence(StringBuilder sb, String text) {
        if (text == null) return;
        String t = text.trim();
        if (t.isEmpty()) return;
        if (sb.length() > 0) sb.append(" ");
        sb.append(t);
        char last = t.charAt(t.length() - 1);
        if (last != '.' && last != '!' && last != '?') sb.append(".");
    }
    /** One swipe: "Name. Description. Added by X." Tap opens the link. */
    private static String communityItemLabel(JSONObject item, String type) {
        StringBuilder sb = new StringBuilder();
        addSentence(sb, communityTypeWords(type) + ": "
            + communityName(item, type));
        addSentence(sb, ApiClient.s(item, "description"));
        addSentence(sb, approxMembersText(item, type));
        String addedBy = ApiClient.s(item, "addedBy").trim();
        if (!addedBy.isEmpty()) addSentence(sb, "Added by " + addedBy);
        return sb.toString();
    }
    private static String communityStatusText(String status) {
        if ("pending".equals(status)) return "waiting for approval";
        if ("approved".equals(status)) return "approved";
        if ("rejected".equals(status)) return "rejected";
        if ("removed".equals(status)) return "removed";
        return status == null || status.isEmpty() ? "waiting for approval"
            : status;
    }


    /** Community hub (owner order 2026-12-24): first BCW on
     *  social media (BCW's own platform links, future
     *  platforms added here), then the members' lists as
     *  separate sections, each accepting only its own link
     *  type, add option inside each section only. */
    public static Ui.Screen communityHub(final MainActivity act) {
        String communityHeading =
            InterfaceConfig.communityHeadingText(act);
        final Ui.Screen screen = new Ui.Screen(act,
            communityHeading.isEmpty()
                ? Lang.t(act, "communityHeading")
                : communityHeading);
        final boolean joinHidden =
            FeatureStates.isHidden(act, "join-section");
        final boolean joinComingSoon =
            !FeatureStates.isOn(act, "join-section");
        if (!joinHidden) {
            String joinHeading = InterfaceConfig.joinHeadingText(act);
            screen.subheading(joinHeading.isEmpty()
                ? "BCW on social media" : joinHeading);
            if (joinComingSoon) {
                screen.line(FeatureStates.comingSoonNotice(
                    "BCW on social media"));
            } else {
                screen.button("BCW's own YouTube channel: Open "
                        + "Blind Communication World on YouTube "
                        + "and subscribe",
                    new Ui.Action() {
                    public void run() {
                        openExternal(act,
                            CHANNEL_URL + "?sub_confirmation=1");
                    }
                });
                screen.button("BCW's own WhatsApp Channel: "
                        + Lang.t(act, "joinWhatsappChannel"),
                    new Ui.Action() {
                    public void run() {
                        openExternal(act, "https://whatsapp.com/"
                            + "channel/0029VaC4LCD4dTnG7AWQlS2a");
                    }
                });
                screen.button("BCW's own WhatsApp Community: "
                        + Lang.t(act, "joinWhatsappCommunity"),
                    new Ui.Action() {
                    public void run() {
                        openExternal(act, "https://chat.whatsapp.com/"
                            + "GdiPEZUJaSeK3O4hQbQaeU");
                    }
                });
                screen.hint(Lang.t(act, "joinHintLater"));
            }
        }
        if (!FeatureStates.isHidden(
                act, "community-youtube-channels")) {
            final boolean off = !FeatureStates.isOn(
                act, "community-youtube-channels");
            screen.button(off
                    ? "YouTube channels list. Members' YouTube "
                        + "channels" + Lang.t(act, "comingSoon")
                    : "YouTube channels list. Members' YouTube "
                        + "channels",
                    new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return community(act, "youtube_channel");
                        }
                    });
                }
            });
        }
        if (!FeatureStates.isHidden(
                act, "community-whatsapp-groups")) {
            final boolean off = !FeatureStates.isOn(
                act, "community-whatsapp-groups");
            screen.button(off
                    ? "WhatsApp groups list. Members' WhatsApp "
                        + "groups" + Lang.t(act, "comingSoon")
                    : "WhatsApp groups list. Members' WhatsApp "
                        + "groups",
                    new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return community(act, "whatsapp_group");
                        }
                    });
                }
            });
        }
        if (!FeatureStates.isHidden(
                act, "community-whatsapp-channels")) {
            final boolean off = !FeatureStates.isOn(
                act, "community-whatsapp-channels");
            screen.button(off
                    ? "WhatsApp Channels list. Members' WhatsApp "
                        + "Channels" + Lang.t(act, "comingSoon")
                    : "WhatsApp Channels list. Members' WhatsApp "
                        + "Channels",
                    new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return community(act, "whatsapp_channel");
                        }
                    });
                }
            });
        }
        screen.placeStatus();
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }

    public static Ui.Screen community(final MainActivity act,
                                      final String type) {
        final Ui.Screen screen = new Ui.Screen(act, communityTitle(type));
        final android.widget.LinearLayout body =
            new android.widget.LinearLayout(act);
        body.setOrientation(android.widget.LinearLayout.VERTICAL);
        screen.add(body);
        body.addView(Ui.loadingText(act));
        screen.placeStatus();
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        ApiClient.get(act, "/api/community?type=" + ApiClient.enc(type),
            true, new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    if (!act.isCurrent(screen)) return;
                    String mode = ApiClient.s(data, "mode").trim();
                    if (mode.isEmpty()) mode = "off";
                    act.replaceCurrent(communityLoaded(act, type, mode,
                        ApiClient.arr(data, "items")));
                }
                public void onError(ApiClient.ApiException e) {
                    if (!act.isCurrent(screen)) return;
                    body.removeAllViews();
                    body.addView(Ui.lineText(act, e.getMessage()));
                    screen.buttonIn(body, "Try again", 0, new Ui.Action() {
                        public void run() {
                            act.replaceCurrent(community(act, type));
                        }
                    });
                    screen.err(e.getMessage());
                }
            });
        return screen;
    }

    private static Ui.Screen communityLoaded(final MainActivity act,
                                             final String type,
                                             final String mode,
                                             JSONArray items) {
        return communityLoaded(act, type, mode, items, 1);
    }

    /**
     * Owner layout 2026-12-18: Add button FIRST at the top, then
     * the approved list below, 20 per page with Previous/Next and
     * jump-to-page. The submission form is its own screen, opened
     * only by the Add button, never inline at the bottom.
     */
    private static Ui.Screen communityLoaded(final MainActivity act,
                                             final String type,
                                             final String mode,
                                             final JSONArray items,
                                             int page) {
        final boolean whatsapp = isWhatsappCommunity(type);
        final boolean waChannel = isWhatsappChannel(type);
        final Ui.Screen screen = new Ui.Screen(act, communityTitle(type));
        if ("hidden".equals(mode)) {
            screen.line("This section is not available right now.");
            screen.placeStatus();
            screen.button("Back", new Ui.Action() {
                public void run() { act.navBack(); }
            });
            return screen;
        }
        final boolean on = "on".equals(mode);
        if (on) {
            screen.button(whatsapp
                    ? "Add your WhatsApp group"
                    : waChannel ? "Add your WhatsApp Channel"
                    : "Add your YouTube channel",
                new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return communityAddForm(act, type);
                            }
                        });
                    }
                });
        } else {
            screen.line("Coming soon. Very soon this will open for "
                + "you. You will be able to add your own WhatsApp "
                + "group or channel here after admin approval. "
                + "\u062c\u0644\u062f \u0622 \u0631\u06c1\u0627 \u06c1\u06d2\u06d4 \u0628\u06c1\u062a \u062c\u0644\u062f \u06cc\u06c1 \u0622\u067e \u06a9\u06d2 \u0644\u06cc\u06d2 \u06a9\u06be\u0644\u06d2 \u06af\u0627\u06d4 \u067e\u06be\u0631 \u0622\u067e \u0627\u067e\u0646\u0627 WhatsApp \u06af\u0631\u0648\u067e \u06cc\u0627 \u0686\u06cc\u0646\u0644 \u0627\u06cc\u0688\u0645\u0646 \u06a9\u06cc \u0645\u0646\u0638\u0648\u0631\u06cc \u06a9\u06d2 \u0628\u0639\u062f \u06cc\u06c1\u0627\u06ba \u0634\u0627\u0645\u0644 \u06a9\u0631 \u0633\u06a9\u06cc\u06ba \u06af\u06d2\u06d4");
        }
        if (items.length() > 0 || on) {
            screen.subheading(whatsapp
                ? "Approved WhatsApp groups"
                : waChannel ? "Approved WhatsApp Channels"
                : "Approved YouTube channels");
            final int perPage = 20;
            final int totalPages = Math.max(1,
                (items.length() + perPage - 1) / perPage);
            final int cur = Math.min(Math.max(1, page), totalPages);
            screen.line("Page " + cur + " of " + totalPages
                + ", total " + items.length() + (whatsapp
                    ? " groups" : " channels"));
            if (items.length() == 0) {
                screen.line(whatsapp
                    ? "No WhatsApp groups yet."
                    : waChannel ? "No WhatsApp Channels yet."
                    : "No YouTube channels yet.");
            }
            int from = (cur - 1) * perPage;
            int to = Math.min(items.length(), from + perPage);
            for (int idx = from; idx < to; idx++) {
                JSONObject item = items.optJSONObject(idx);
                if (item == null) continue;
                final String link = ApiClient.s(item, "link").trim();
                String label = communityItemLabel(item, type);
                if (link.isEmpty()) {
                    screen.line(label);
                } else {
                    screen.button(label, new Ui.Action() {
                        public void run() { openExternal(act, link); }
                    });
                }
            }
            if (totalPages > 1) {
                if (cur > 1) {
                    screen.button("Previous page, page " + (cur - 1)
                            + " of " + totalPages, new Ui.Action() {
                        public void run() {
                            act.replaceCurrent(communityLoaded(act, type,
                                mode, items, cur - 1));
                            act.announceCurrent("Page " + (cur - 1)
                                + " of " + totalPages);
                        }
                    });
                }
                if (cur < totalPages) {
                    screen.button("Next page, page " + (cur + 1)
                            + " of " + totalPages, new Ui.Action() {
                        public void run() {
                            act.replaceCurrent(communityLoaded(act, type,
                                mode, items, cur + 1));
                            act.announceCurrent("Page " + (cur + 1)
                                + " of " + totalPages);
                        }
                    });
                }
                final EditText jump = screen.field(
                    "Jump to page number", Ui.INPUT_NUMBER,
                    "Type a page number from 1 to " + totalPages + ".");
                screen.placeStatus();
                screen.button("Go to page", new Ui.Action() {
                    public void run() {
                        int target;
                        try {
                            target = Integer.parseInt(
                                jump.getText().toString().trim());
                        } catch (Exception e) { target = -1; }
                        if (target < 1 || target > totalPages) {
                            screen.err("Type a page number from 1 to "
                                + totalPages + ".");
                            return;
                        }
                        act.replaceCurrent(communityLoaded(act, type,
                            mode, items, target));
                        act.announceCurrent("Page " + target
                            + " of " + totalPages);
                    }
                });
            }
        }
        if (on) {
            screen.subheading("My submissions");
            final android.widget.LinearLayout mineBox =
                new android.widget.LinearLayout(act);
            mineBox.setOrientation(android.widget.LinearLayout.VERTICAL);
            screen.add(mineBox);
            mineBox.addView(Ui.loadingText(act));
            ApiClient.get(act, "/api/me/community", true,
                new ApiClient.Callback() {
                    public void onOk(JSONObject data) {
                        if (!act.isCurrent(screen)) return;
                        mineBox.removeAllViews();
                        JSONArray mine = ApiClient.arr(data, "items");
                        if (mine.length() == 0) {
                            mine = ApiClient.arr(data, "submissions");
                        }
                        int shown = 0;
                        for (int idx = 0; idx < mine.length(); idx++) {
                            JSONObject item = mine.optJSONObject(idx);
                            if (item == null) continue;
                            String itemType = ApiClient.s(item, "type");
                            if (!itemType.isEmpty()
                                    && !type.equals(itemType)) continue;
                            shown++;
                            StringBuilder sb = new StringBuilder();
                            addSentence(sb, communityTypeWords(type)
                                + ": " + communityName(item, type));
                            addSentence(sb, "Status: "
                                + communityStatusText(
                                    ApiClient.s(item, "status")));
                            String sent = ApiClient.fmtDate(
                                ApiClient.s(item, "createdAt"));
                            if (!sent.isEmpty()) {
                                addSentence(sb, "Sent: " + sent);
                            }
                            final String link =
                                ApiClient.s(item, "link").trim();
                            if (link.isEmpty()) {
                                mineBox.addView(Ui.lineText(act,
                                    sb.toString()));
                            } else {
                                screen.buttonIn(mineBox, sb.toString(), 0,
                                    new Ui.Action() {
                                        public void run() {
                                            openExternal(act, link);
                                        }
                                    });
                            }
                        }
                        if (shown == 0) {
                            mineBox.addView(Ui.lineText(act, whatsapp
                                ? "You have not sent any WhatsApp group yet."
                                : waChannel
                                    ? "You have not sent any WhatsApp "
                                        + "Channel yet."
                                    : "You have not sent any YouTube "
                                        + "channel yet."));
                        }
                    }
                    public void onError(ApiClient.ApiException e) {
                        if (!act.isCurrent(screen)) return;
                        mineBox.removeAllViews();
                        mineBox.addView(Ui.lineText(act,
                            "Your submissions could not be loaded. "
                                + e.getMessage()));
                    }
                });
        }
        screen.placeStatus();
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }


    /**
     * Strict link check per list type (owner order
     * 2026-12-24): a WhatsApp group list takes only group
     * invite links, a WhatsApp Channels list only Channel
     * links, a YouTube list only channel links. Wrong-type
     * and junk links are refused here with a plain reason,
     * and the server checks again the same way.
     * Returns "" when the link fits, else the error to speak.
     */
    private static String communityLinkError(String type, String link) {
        String l = link == null ? "" : link.trim();
        if (l.isEmpty()) return "Paste the full link first.";
        if (l.contains(" ") || l.contains("\n") || l.contains("\t")) {
            return "This link has spaces in it. Copy the full "
                + "link exactly and paste it alone.";
        }
        if (!l.startsWith("https://")) {
            return "The link must start with https:// "
                + "Paste the full link.";
        }
        String rest = l.substring("https://".length());
        int slash = rest.indexOf('/');
        String host = (slash < 0 ? rest : rest.substring(0, slash))
            .toLowerCase(java.util.Locale.ROOT);
        String path = slash < 0 ? "" : rest.substring(slash);
        int q = path.indexOf('?');
        if (q >= 0) path = path.substring(0, q);
        int hash = path.indexOf('#');
        if (hash >= 0) path = path.substring(0, hash);
        while (path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        boolean waGroupLink = "chat.whatsapp.com".equals(host);
        boolean waChannelLink = ("whatsapp.com".equals(host)
                || "www.whatsapp.com".equals(host))
            && path.startsWith("/channel/");
        boolean youtubeLink = "youtube.com".equals(host)
            || "www.youtube.com".equals(host)
            || "m.youtube.com".equals(host)
            || "youtu.be".equals(host);
        if (isWhatsappCommunity(type)) {
            if (waChannelLink) {
                return "This is a WhatsApp Channel link, not a "
                    + "group link. This list is only for WhatsApp "
                    + "groups. Add it in the WhatsApp Channels "
                    + "list instead.";
            }
            if (youtubeLink) {
                return "This is a YouTube link, not a WhatsApp "
                    + "group link. This list is only for WhatsApp "
                    + "groups.";
            }
            if (!waGroupLink
                    || !path.matches("/[A-Za-z0-9_-]{16,30}")) {
                return "This must be a WhatsApp group invite "
                    + "link, like https://chat.whatsapp.com/ "
                    + "followed by the group code. Open the "
                    + "group, tap Invite link, and copy that link.";
            }
            return "";
        }
        if (isWhatsappChannel(type)) {
            if (waGroupLink) {
                return "This is a WhatsApp group invite link, "
                    + "not a WhatsApp Channel link. This list "
                    + "is only for WhatsApp Channels. Add a "
                    + "group in the WhatsApp groups list instead.";
            }
            if (youtubeLink) {
                return "This is a YouTube link, not a WhatsApp "
                    + "Channel link. This list is only for "
                    + "WhatsApp Channels.";
            }
            if (!waChannelLink
                    || !path.matches("/channel/[A-Za-z0-9_-]{16,30}")) {
                return "This must be a WhatsApp Channel link, "
                    + "like https://whatsapp.com/channel/ "
                    + "followed by the Channel code. Open your "
                    + "Channel and copy its link.";
            }
            return "";
        }
        // YouTube channels list.
        if (waGroupLink || waChannelLink
                || "whatsapp.com".equals(host)
                || "www.whatsapp.com".equals(host)) {
            return "This is a WhatsApp link, not a YouTube "
                + "channel link. This list is only for YouTube "
                + "channels.";
        }
        if ("youtu.be".equals(host)
                || path.matches("/(watch|shorts|live|results|feed"
                    + "|playlist|embed|v)(/.*)?")) {
            return "This is a video link, not a channel link. "
                + "Open the channel page and copy the channel "
                + "link, like https://www.youtube.com/@channelname";
        }
        if (!youtubeLink
                || !path.matches("/(@[A-Za-z0-9._-]{3,30}"
                    + "|channel/UC[A-Za-z0-9_-]{22}"
                    + "|c/[A-Za-z0-9._-]{3,50}"
                    + "|user/[A-Za-z0-9._-]{3,50})")) {
            return "Copy the YouTube channel link, like "
                + "https://www.youtube.com/@channelname or "
                + "https://www.youtube.com/channel/ followed "
                + "by the channel code.";
        }
        return "";
    }

    /** Submission form: opens only from the Add button. */
    private static Ui.Screen communityAddForm(final MainActivity act,
                                              final String type) {
        return communityAddForm(act, type, false, "", "");
    }

    // WhatsApp Channel form is minimal (owner order 2026-12-24):
    // link + optional description only; BCW reads name and
    // followers from the link. The name box appears only when
    // the name could not be read (showName, after name_required).
    private static Ui.Screen communityAddForm(final MainActivity act,
                                              final String type,
                                              final boolean showName,
                                              final String prefillLink,
                                              final String prefillDesc) {
        final boolean whatsapp = isWhatsappCommunity(type);
        final boolean waChannel = isWhatsappChannel(type);
        final Ui.Screen screen = new Ui.Screen(act, whatsapp
            ? "Add your WhatsApp group"
            : waChannel ? "Add your WhatsApp Channel"
            : "Add your YouTube channel");
        screen.hint(whatsapp
            ? "Only a simple WhatsApp group is allowed here, "
                + "without a Community. A WhatsApp Community "
                + "link is not allowed and will not be approved. "
                + "Send it for approval. An admin will check the "
                + "name and link, and if it is a Community link "
                + "the admin will remove it. It will appear in "
                + "the list only after approval."
            : waChannel
                ? "Paste your WhatsApp Channel link. BCW reads "
                    + "the name and followers from the link "
                    + "itself. Description is optional. An admin "
                    + "will check it before it appears in the list."
                : "Paste your YouTube channel link. BCW reads "
                    + "the name and description from the link "
                    + "itself. Description is optional. An admin "
                    + "will check it before it appears in the list.");
        if (whatsapp) {
            screen.line(whatsapp
                ? "If you revoke or change the invite link, or "
                    + "change the group name, tell the Admin team. "
                    + "If the Admin team finds the group is not by "
                    + "this name, the group can be deleted from "
                    + "the list."
                : "If the Admin team later finds this channel is "
                    + "not by this name, or the channel does not "
                    + "exist, the channel can be deleted from the "
                    + "list.");
        }
        final android.widget.TextView approvalNotice =
            Ui.lineText(act, APPROVAL_BLOCKED_NOTICE);
        approvalNotice.setVisibility(View.GONE);
        screen.add(approvalNotice);
        // YouTube: member writes the channel name himself; the
        // app does not claim to fill it from the link.
        final EditText linkField = whatsapp ? null : screen.field(
            waChannel ? "WhatsApp Channel link"
                : "YouTube channel link", Ui.INPUT_TEXT,
            waChannel
                ? "Paste the full link, for example "
                    + "https://whatsapp.com/channel/0029Va..."
                : "Paste the full link, for example "
                    + "https://www.youtube.com/@yourchannel");
        final EditText nameField = (!whatsapp && !showName) ? null
            : screen.field(whatsapp
                ? "WhatsApp group name"
                : waChannel ? "WhatsApp Channel name"
                : "YouTube channel name",
            Ui.INPUT_TEXT, whatsapp ? null
                : "BCW could not read the name from the link. "
                    + "Write the exact channel name.");
        final EditText waLinkField = whatsapp ? screen.field(
            "WhatsApp group invite link", Ui.INPUT_TEXT,
            "Paste the full link, for example "
                + "https://chat.whatsapp.com/AbCdEfGh") : null;
        if (linkField != null && !prefillLink.isEmpty()) {
            linkField.setText(prefillLink);
        }
        final EditText descriptionField = screen.field(whatsapp
                ? "Description, up to 1000 characters"
                : "Description, optional, up to 1000 characters",
            Ui.INPUT_MULTILINE, whatsapp
                ? "What is this group about? Who can join? "
                    + "Up to 1000 characters."
                : "Leave empty and BCW will read the description "
                    + "from the link itself, or write your own, "
                    + "up to 1000 characters.");
        if (!prefillDesc.isEmpty()) {
            descriptionField.setText(prefillDesc);
        }
        final EditText membersField = whatsapp ? screen.field(
            "Approximate members, optional", Ui.INPUT_NUMBER,
            "Only if you know. For example, 250.") : null;
        // A Community invite link looks exactly like a group
        // invite link, so the sender must confirm which it is.
        final android.widget.CheckBox confirmGroup = whatsapp
            ? screen.check("I confirm this is a WhatsApp group "
                + "link, not a WhatsApp Community link. "
                + "Community links cannot be added here.", false)
            : null;
        screen.placeStatus();
        final Button[] sendBtn = new Button[1];
        sendBtn[0] = screen.button("Send for approval", new Ui.Action() {
            public void run() {
                String name = nameField == null ? ""
                    : nameField.getText().toString().trim();
                final EditText linkBox = whatsapp ? waLinkField : linkField;
                String link = linkBox.getText().toString().trim();
                final String sentLink = link;
                String description =
                    descriptionField.getText().toString().trim();
                final String sentDesc = description;
                String members = membersField == null ? ""
                    : membersField.getText().toString().trim();
                if (whatsapp && (name.isEmpty() || link.isEmpty()
                        || description.isEmpty())) {
                    screen.err("WhatsApp group name. WhatsApp group "
                        + "invite link. Description. "
                        + "All three are needed.");
                    return;
                }
                if (description.length() > 1000) {
                    screen.err("Description is too long. Keep it "
                        + "up to 1000 characters. It is now "
                        + description.length() + " characters.");
                    descriptionField.requestFocus();
                    return;
                }
                if (!whatsapp && name.isEmpty() && showName) {
                    screen.err(waChannel
                        ? "WhatsApp Channel name. Write the exact "
                            + "name of your Channel."
                        : "Channel name. Write the exact "
                            + "name of your channel.");
                    if (nameField != null) nameField.requestFocus();
                    return;
                }
                if (!whatsapp && link.isEmpty()) {
                    screen.err(waChannel
                        ? "WhatsApp Channel link. Paste the full "
                            + "link of your Channel."
                        : "YouTube channel link. Paste the "
                            + "full link of your channel.");
                    linkBox.requestFocus();
                    return;
                }
                String linkError = communityLinkError(type, link);
                if (!linkError.isEmpty()) {
                    screen.err(linkError);
                    linkBox.requestFocus();
                    return;
                }
                if (whatsapp && confirmGroup != null
                        && !confirmGroup.isChecked()) {
                    screen.err("Please confirm this is a WhatsApp "
                        + "group link, not a WhatsApp Community "
                        + "link. Community links cannot be added "
                        + "here; only group invite links.");
                    confirmGroup.requestFocus();
                    return;
                }
                JSONObject payload = ApiClient.body(
                    "type", type, "submittedName", name,
                    "link", link, "description", description);
                if (whatsapp) {
                    try { payload.put("confirmGroup", true); }
                    catch (Exception ignored) {}
                }
                if (!members.isEmpty()) {
                    long n;
                    try { n = Long.parseLong(members); }
                    catch (Exception ex) { n = -1; }
                    if (n <= 0) {
                        screen.err("Approximate members must be a "
                            + "number bigger than zero, or leave it empty.");
                        membersField.requestFocus();
                        return;
                    }
                    try { payload.put("approxMembers", n); }
                    catch (Exception ignored) {}
                }
                sendBtn[0].setEnabled(false);
                screen.info("Sending for approval, please wait");
                ApiClient.post(act, "/api/community", payload,
                    new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            String msg = ApiClient.s(data, "message");
                            act.navBack();
                            act.announceCurrent(msg.isEmpty()
                                ? "Sent for approval. An admin will "
                                    + "check it. It will appear in the "
                                    + "list after approval."
                                : msg);
                        }
                        public void onError(ApiClient.ApiException e) {
                            if (!whatsapp && !showName
                                    && "name_required".equals(e.code)) {
                                // Name undetectable from the
                                // link: only now show the name
                                // box, link/description kept.
                                act.replaceCurrent(communityAddForm(
                                    act, type, true, sentLink,
                                    sentDesc));
                                act.announceCurrent(
                                    "We could not read the channel "
                                    + "name from this link. Write "
                                    + "the channel name and send "
                                    + "again.");
                                return;
                            }
                            if ("approval_blocked".equals(e.code)) {
                                approvalNotice.setVisibility(View.VISIBLE);
                                if (nameField != null) {
                                    nameField.setEnabled(false);
                                }
                                if (linkField != null) {
                                    linkField.setEnabled(false);
                                }
                                if (waLinkField != null) {
                                    waLinkField.setEnabled(false);
                                }
                                descriptionField.setEnabled(false);
                                if (membersField != null) {
                                    membersField.setEnabled(false);
                                }
                                sendBtn[0].setEnabled(false);
                            } else {
                                sendBtn[0].setEnabled(true);
                            }
                            if (act.isCurrent(screen)) {
                                screen.err(e.getMessage());
                            }
                        }
                    });
            }
        });
        ApiClient.get(act, "/api/me/community", true,
            new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    if (!act.isCurrent(screen)) return;
                    if (ApiClient.b(data, "approvalBlocked")) {
                        approvalNotice.setVisibility(View.VISIBLE);
                        nameField.setEnabled(false);
                        if (linkField != null) linkField.setEnabled(false);
                        if (waLinkField != null) {
                            waLinkField.setEnabled(false);
                        }
                        descriptionField.setEnabled(false);
                        if (membersField != null) {
                            membersField.setEnabled(false);
                        }
                        sendBtn[0].setEnabled(false);
                    }
                }
                public void onError(ApiClient.ApiException e) {}
            });
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }

    // ---------- chat ----------
    /** Notification tap sections (BcwNotifications extras). */
    public static boolean isKnownSection(String section) {
        return "public-chat".equals(section)
            || "admin-thread".equals(section)
            || "message-admin-team".equals(section)
            || "chat".equals(section)
            || "home".equals(section)
            || "update".equals(section)
            || "email-change".equals(section)
            || "cricket".equals(section)
            || "polls".equals(section)
            || "personal".equals(section)
            || "personal-friends".equals(section)
            || "live-studio-guests".equals(section)
            || section.startsWith("tool:");
    }
    public static Ui.Screen sectionScreen(final MainActivity act,
                                          String section,
                                          String chat) {
        if ("public-chat".equals(section)) {
            BcwNotifications.clearGroup(act,
                BcwNotifications.GROUP_PUBLIC_CHAT);
            return publicChat(act);
        }
        if ("admin-thread".equals(section)
                || "message-admin-team".equals(section)) {
            BcwNotifications.clearGroup(act,
                BcwNotifications.GROUP_ADMIN_MESSAGES);
            return adminThread(act);
        }
        if ("chat".equals(section)) return chatHub(act);
        if ("personal".equals(section)) {
            return chat == null || chat.isEmpty()
                ? PersonalMessages.inboxScreen(act)
                : PersonalMessages.conversationScreen(act, chat, "");
        }
        if ("personal-friends".equals(section)) {
            return PersonalMessages.friendsScreen(act);
        }
        if ("live-studio-guests".equals(section)) {
            // Invited BCW guest: simple guest screen even while
            // Live Studio is Hidden for ordinary members.
            return LiveStudio.guestInvitationScreen(act);
        }
        if ("email-change".equals(section)) return gmailChange(act);
        if ("polls".equals(section)) {
            return chat == null || chat.isEmpty()
                ? Polls.listScreen(act,
                    "/api/chat/public/polls", "/api/polls/")
                : Polls.pollScreen(act, chat, "/api/polls/");
        }
        if ("cricket".equals(section)) {
            return chat == null || chat.isEmpty()
                ? Cricket.home(act) : Cricket.match(act, chat);
        }
        if (section.startsWith("tool:")) {
            final String toolId = section.substring(5);
            new android.os.Handler(
                android.os.Looper.getMainLooper()).postDelayed(
                new Runnable() {
                public void run() {
                    NativeTools.openToolById(act, toolId);
                }
            }, 300);
            return NativeTools.list(act);
        }
        return home(act);
    }

    public static Ui.Screen chatHub(final MainActivity act) {
        final Ui.Screen screen =
            new Ui.Screen(act, Lang.t(act, "chat"));
        screen.hint(Lang.t(act, "chatHint"));
        if (!FeatureStates.isHidden(act, "public-chat")) {
            final boolean off = !FeatureStates.isOn(act, "public-chat");
            screen.button(off
                    ? Lang.t(act, "publicChat")
                        + Lang.t(act, "comingSoon")
                    : Lang.t(act, "publicChat"),
                new Ui.Action() {
                public void run() {
                    if (off) {
                        screen.info(FeatureStates.comingSoonNotice(
                            "Public chat"));
                        return;
                    }
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() { return publicChat(act); }
                    });
                }
            });
        }
        // Personal messages is visible to everyone and
        // always opens (owner order 2026-12-25): ordinary
        // members cannot message each other until the
        // facility is turned On, but messaging the Owner
        // by text is open, so the section/inbox itself is
        // never Coming soon or Hidden here.
        final Button personalBtn = screen.button(
            "Personal messages", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return PersonalMessages
                            .inboxScreen(act);
                    }
                });
            }
        });
        // While Personal messages is Coming soon, My friends
        // sits in Chat too (Friend requests is On), so people
        // can start making friends now. Once Personal
        // messages opens, My friends lives inside it and in
        // My profile, and this extra button goes away.
        final Button myFriendsBtn;
        if (FeatureStates.isOn(act,
                FeatureStates.PERSONAL_MESSAGES)
                || FeatureStates.isHidden(act,
                    FeatureStates.FRIEND_REQUESTS)) {
            myFriendsBtn = null;
        } else {
            final boolean friendsOff = !FeatureStates.isOn(act,
                FeatureStates.FRIEND_REQUESTS);
            myFriendsBtn = screen.button(friendsOff
                    ? "My friends, coming soon" : "My friends",
                new Ui.Action() {
                public void run() {
                    if (friendsOff) {
                        screen.info(FeatureStates
                            .comingSoonNotice("Friend requests"));
                        return;
                    }
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return PersonalMessages
                                .friendsScreen(act);
                        }
                    });
                }
            });
        }
        final Button adminBtn;
        if (FeatureStates.isHidden(act, "message-admin-team")) {
            adminBtn = null;
        } else {
            final boolean off =
                !FeatureStates.isOn(act, "message-admin-team");
            adminBtn = screen.button(
                off ? Lang.t(act, "messageAdminTeam")
                        + Lang.t(act, "comingSoon")
                    : Lang.t(act, "messageAdminTeam"),
                    new Ui.Action() {
                public void run() {
                    if (off) {
                        screen.info(FeatureStates.comingSoonNotice(
                            "Message Admin team"));
                        return;
                    }
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() { return adminThread(act); }
                    });
                }
            });
        }
        screen.placeStatus();
        // Unread labels repaint on every summary, including
        // zero, and again on return to this list: reading a
        // chat clears its count here at once, never leaving
        // the old "2 unread" spoken on the way back (owner
        // fault 2026-12-27). Previously the labels were only
        // ever set when a count was above zero and this
        // screen never refreshed on resume.
        final int[] lastCounts = {-1, -1, -1};
        final Runnable paintCounts = new Runnable() {
            public void run() {
                if (lastCounts[0] < 0) return;
                int pu = adjustedPersonalUnread(lastCounts[0]);
                int pp = lastCounts[1];
                int n = adjustedAdminUnread(lastCounts[2]);
                if (myFriendsBtn != null) {
                    boolean friendsOn = FeatureStates.isOn(act,
                        FeatureStates.FRIEND_REQUESTS);
                    myFriendsBtn.setText(!friendsOn
                        ? "My friends, coming soon"
                        : pp > 0
                            ? "My friends, " + pp
                                + (pp == 1
                                    ? " friend request waiting"
                                    : " friend requests waiting")
                            : "My friends");
                }
                String label = "Personal messages";
                if (pu > 0) {
                    label += ", " + Lang.unread(act, pu);
                }
                if (pp > 0) {
                    label += ", " + pp + (pp == 1
                        ? " friend request waiting"
                        : " friend requests waiting");
                }
                personalBtn.setText(label);
                if (adminBtn != null && FeatureStates.isOn(act,
                        "message-admin-team")) {
                    adminBtn.setText(n > 0
                        ? Lang.t(act, "messageAdminTeam")
                            + ", " + Lang.unread(act, n)
                        : Lang.t(act, "messageAdminTeam"));
                }
            }
        };
        final Runnable refreshCounts = new Runnable() {
            public void run() {
                ApiClient.get(act, "/api/chat/summary", true,
                    new ApiClient.Callback() {
                    public void onOk(JSONObject data) {
                        lastCounts[0] = ApiClient.i(data,
                            "personalUnread");
                        lastCounts[1] = ApiClient.i(data,
                            "personalPendingRequests");
                        lastCounts[2] = ApiClient.i(data,
                            "unreadAdminReplies");
                        if (act.isCurrent(screen)) {
                            paintCounts.run();
                        }
                    }
                    public void onError(
                            ApiClient.ApiException e) {
                        if (e.status == 0
                                && act.isCurrent(screen)) {
                            screen.err("Chat needs internet. "
                                + "You are offline now; tools "
                                + "and File Manager still work.");
                        }
                    }
                });
            }
        };
        refreshCounts.run();
        final PushClient.ChatPushHandler hubPush =
            new PushClient.ChatPushHandler() {
                public boolean apply(
                        java.util.Map<String, String> data) {
                    noteChatPushArrived(data.get("kind"));
                    if (act.isCurrent(screen)
                            && act.isForeground()) {
                        refreshCounts.run();
                    }
                    return false;
                }
            };
        PushClient.registerChatPush(hubPush);
        screen.onHide = new Runnable() {
            public void run() {
                PushClient.unregisterChatPush(hubPush);
            }
        };
        screen.onResume = new Runnable() {
            public void run() {
                PushClient.registerChatPush(hubPush);
                paintCounts.run();
                refreshCounts.run();
            }
        };
        screen.button(Lang.t(act, "back"), new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }

    public static Ui.Screen publicChat(MainActivity act) {
        BcwNotifications.clearForSection(act, "public-chat", "public");
        return chatRoom(act, "Public chat",
            "All approved members can read and write here. "
                + "Your registration name is shown. Long press a "
                + "message for options: reply, view profile, "
                + "report message, copy, message info on your own "
                + "message, delete for me, or clear "
                + "chat for me.",
            "No messages yet. Write the first message.",
            "Write a public message", "/api/chat/public", true);
    }
    public static Ui.Screen adminThread(MainActivity act) {
        BcwNotifications.clearForSection(act, "admin-thread",
            "admin-team");
        return chatRoom(act, "Message Admin team",
            "Only you and the admin team can read this. You can write "
                + "or send a voice note. Replies will appear here. "
                + "Long press your own message to copy it or delete "
                + "it for you.",
            "No messages yet. Write to the admin team and their reply will appear here.",
            "Write a message to the admin team", "/api/chat/admin-thread", false);
    }

    /**
     * Shared chat room. Every message is ONE swipe stop:
     * "Name, date time Pakistan time: text" (own = "You, Name, ...").
     * Polling appends without moving focus; a polite announcement names
     * the sender. Muted users see the notice and cannot send publicly.
     */
    private static void updateOnlineInChat(
            android.widget.TextView view, JSONObject data) {
        if (view == null || data == null
                || !data.has("onlineInChat")) return;
        int n = data.optInt("onlineInChat", 0);
        view.setText(n + " online");
        view.setContentDescription("Total " + n
            + (n == 1 ? " person has" : " people have")
            + " Public chat open right now");
    }

    static Ui.Screen chatRoom(final MainActivity act, String title, String hint,
                              final String emptyText, String composeLabel,
                              final String path, final boolean publicRoom) {
        final Ui.Screen screen = new Ui.Screen(act, title);
        final android.widget.TextView[] onlineView =
            new android.widget.TextView[1];
        if (publicRoom) {
            // Owner layout (2026-12-21): header is Back at the
            // top left, then how many people have Public chat
            // open right now, then More options at the top
            // right. More options holds Create poll, View
            // polls, Search and Clear chat for me (only my
            // side; deleting chat history for everyone stays
            // an Admin-team right in BCW Admin). Polls are
            // Public chat only and live here, not in Attach.
            onlineView[0] = Ui.lineText(act, "");
            onlineView[0].setTextSize(15);
            screen.setHeaderMiddle(onlineView[0]);
            Button moreBtn = Ui.barButton(act, "More options",
                new Ui.Action() {
                    public void run() {
                        // Polls follow their own feature
                        // control (owner order 2026-12-22):
                        // Hidden removes Create poll and
                        // View polls here, Off keeps them
                        // with a Coming soon label and
                        // notice. Admin-tagged members and
                        // testers with access open them.
                        boolean pollsHidden =
                            FeatureStates.isHidden(act,
                                FeatureStates.PUBLIC_CHAT_POLLS);
                        final boolean pollsOff =
                            !FeatureStates.isOn(act,
                                FeatureStates.PUBLIC_CHAT_POLLS);
                        java.util.ArrayList<String> labels =
                            new java.util.ArrayList<String>();
                        java.util.ArrayList<Ui.Action> actions =
                            new java.util.ArrayList<Ui.Action>();
                        if (!pollsHidden) {
                            labels.add("Create poll"
                                + (pollsOff
                                    ? Lang.t(act, "comingSoon")
                                    : ""));
                            actions.add(new Ui.Action() {
                                public void run() {
                                    if (pollsOff) {
                                        screen.info(FeatureStates
                                            .comingSoonNotice(
                                                "Polls in "
                                                + "Public chat"));
                                        return;
                                    }
                                    act.navShow(
                                        new Ui.Factory() {
                                            public Ui.Screen
                                                    create() {
                                                return Polls
                                                    .createScreen(
                                                        act,
                                                        "/api/chat/public/poll",
                                                        new Attachments.SentListener() {
                                                            final java.util.Map<String, View>
                                                                sendingItems =
                                                                new java.util.HashMap<String, View>();
                                                            public boolean onSending(
                                                                    JSONObject optimistic,
                                                                    String transferId) {
                                                                ChatState st =
                                                                    screenState.get(screen);
                                                                if (st == null
                                                                        || st.notice == null) {
                                                                    return false;
                                                                }
                                                                android.widget.LinearLayout item =
                                                                    Attachments.addOptimisticItem(
                                                                        act, screen,
                                                                        optimistic,
                                                                        transferId);
                                                                sendingItems.put(
                                                                    transferId, item);
                                                                screen.insertAt(
                                                                    screen.root
                                                                        .indexOfChild(
                                                                            st.notice),
                                                                    item);
                                                                if (st.emptyView != null) {
                                                                    screen.remove(
                                                                        st.emptyView);
                                                                    st.emptyView = null;
                                                                }
                                                                act.scrollToBottom();
                                                                return true;
                                                            }
                                                            public void onSentItem(
                                                                    JSONObject message,
                                                                    String transferId) {
                                                                View item =
                                                                    sendingItems.remove(
                                                                        transferId);
                                                                if (item != null) {
                                                                    screen.remove(item);
                                                                }
                                                                if (message != null
                                                                        && message.length() > 0) {
                                                                    appendMessages(act, screen,
                                                                        screenState.get(screen) == null
                                                                            ? null
                                                                            : screenState.get(screen).notice,
                                                                        true,
                                                                        single(message), false);
                                                                }
                                                            }
                                                            public void onSendCancelled(
                                                                    JSONObject optimistic,
                                                                    String transferId) {
                                                                View item =
                                                                    sendingItems.remove(
                                                                        transferId);
                                                                if (item != null) {
                                                                    screen.remove(item);
                                                                }
                                                            }
                                                            public void onSendError(
                                                                    JSONObject optimistic,
                                                                    String transferId,
                                                                    String message) {
                                                                View item =
                                                                    sendingItems.get(
                                                                        transferId);
                                                                if (item != null) {
                                                                    Attachments
                                                                        .markSendingError(
                                                                            item,
                                                                            message);
                                                                }
                                                            }
                                                        });
                                            }
                                        });
                                }
                            });
                            labels.add("View polls"
                                + (pollsOff
                                    ? Lang.t(act, "comingSoon")
                                    : ""));
                            actions.add(new Ui.Action() {
                                public void run() {
                                    if (pollsOff) {
                                        screen.info(FeatureStates
                                            .comingSoonNotice(
                                                "Polls in "
                                                + "Public chat"));
                                        return;
                                    }
                                    act.navShow(
                                        new Ui.Factory() {
                                            public Ui.Screen
                                                    create() {
                                                return Polls
                                                    .listScreen(
                                                        act,
                                                        "/api/chat/public/polls",
                                                        "/api/polls/");
                                            }
                                        });
                                }
                            });
                        }
                        labels.add("Search");
                        actions.add(new Ui.Action() {
                            public void run() {
                                act.navShow(
                                    new Ui.Factory() {
                                        public Ui.Screen
                                                create() {
                                            return publicChatSearch(act);
                                        }
                                    });
                            }
                        });
                        labels.add("Clear chat for me");
                        actions.add(new Ui.Action() {
                            public void run() {
                                ChatOptions.confirmDelete(
                                    act,
                                    "Clear chat for me?",
                                    "All messages up to "
                                        + "now will be "
                                        + "hidden on your "
                                        + "phone only. "
                                        + "Other members "
                                        + "can still see "
                                        + "them. New "
                                        + "messages will "
                                        + "appear.",
                                    "Clear chat for me",
                                    new Ui.Action() {
                                        public void
                                                run() {
                                            clearPublicForMe(
                                                act,
                                                screen);
                                            screen.ok(
                                                "Chat "
                                                + "cleared "
                                                + "for you.");
                                        }
                                    });
                            }
                        });
                        ChatOptions.show(act, "More options",
                            labels.toArray(new String[0]),
                            actions.toArray(new Ui.Action[0]));
                    }
                });
            moreBtn.setContentDescription("More options");
            screen.setHeaderRight(moreBtn);
        } else {
            // Message Admin team: same More options (owner
            // 2026-12-21): Search and Clear chat for me.
            Button moreBtn = Ui.barButton(act, "More options",
                new Ui.Action() {
                    public void run() {
                        ChatOptions.show(act, "More options",
                            new String[]{"Search",
                                "Clear chat for me"},
                            new Ui.Action[]{
                                new Ui.Action() {
                                    public void run() {
                                        act.navShow(
                                            new Ui.Factory() {
                                                public Ui.Screen
                                                        create() {
                                                    return chatSearch(
                                                        act, false);
                                                }
                                            });
                                    }
                                },
                                new Ui.Action() {
                                    public void run() {
                                        ChatOptions.confirmDelete(
                                            act,
                                            "Clear chat for me?",
                                            "All messages up to "
                                                + "now will be "
                                                + "hidden on your "
                                                + "phone only. The "
                                                + "Admin team can "
                                                + "still see them. "
                                                + "New messages "
                                                + "will appear.",
                                            "Clear chat for me",
                                            new Ui.Action() {
                                                public void
                                                        run() {
                                                    clearPublicForMe(
                                                        act, screen);
                                                }
                                            });
                                    }
                                },
                            });
                    }
                });
            moreBtn.setContentDescription("More options");
            screen.setHeaderRight(moreBtn);
        }
        screen.hint(hint);
        final Button[] olderBtn = new Button[1];
        olderBtn[0] = screen.button("Load older messages", new Ui.Action() {
            public void run() { loadOlder(act, screen, path, publicRoom); }
        });
        olderBtn[0].setVisibility(View.GONE);
        final android.widget.TextView notice = Ui.lineText(act,
            "You are muted in public chat by the admin team. You cannot write "
                + "here, but you can still use Message Admin team.");
        notice.setVisibility(View.GONE);
        screen.add(notice);
        final android.widget.TextView threadBlockedNotice =
            Ui.lineText(act, "You cannot message the admin team "
                + "right now. \u0622\u067E \u0627\u0628\u06BE\u06CC "
                + "\u0627\u06CC\u0688\u0645\u0646 \u0679\u06CC\u0645 "
                + "\u06A9\u0648 \u067E\u06CC\u063A\u0627\u0645 "
                + "\u0646\u06C1\u06CC\u06BA \u0628\u06BE\u06CC\u062C "
                + "\u0633\u06A9\u062A\u06D2\u06D4");
        threadBlockedNotice.setVisibility(View.GONE);
        if (!publicRoom) screen.add(threadBlockedNotice);
        // Edit box lives in the fixed bottom bar (owner
        // 2026-12-21): messages above it, latest nearest it,
        // Attach at its left in every chat.
        final EditText compose = Ui.makeField(act, composeLabel,
            Ui.INPUT_MULTILINE);
        // Add caption behaviour, clear in the box itself:
        // write here, then Attach sends it as the caption;
        // no caption = the file keeps its phone name.
        compose.setHint("Write message, or Add caption "
            + "then Attach");
        compose.setMinLines(1);
        compose.setMaxLines(4);
        // Reply state (public chat only): a "Replying to ..." line and
        // a Cancel reply button sit between the compose field and Send.
        final android.widget.TextView replyNotice = publicRoom
            ? Ui.lineText(act, "") : null;
        final Button[] cancelReplyBtn = new Button[1];
        if (publicRoom) {
            replyNotice.setVisibility(View.GONE);
            cancelReplyBtn[0] = Ui.barButton(act, "Cancel reply",
                    new Ui.Action() {
                public void run() { clearReply(screen, true); }
            });
            cancelReplyBtn[0].setVisibility(View.GONE);
        }
        screen.placeStatus();
        // Voice: Message Admin team for everyone; Public chat
        // ONLY Owner/Admin-tagged (owner exception 2026-12-20,
        // server-enforced). One button beside the edit box:
        // empty = Voice message, typing = Send message.
        final boolean voiceAllowed = !publicRoom
            || FeatureStates.adminTagged(act)
            || FeatureStates.rawIsOn(act, "public-chat-voice");
        final VoiceNote[] voiceHolder = new VoiceNote[1];
        final Button[] sendBtn = new Button[1];
        final Runnable[] refreshBtn = new Runnable[1];
        refreshBtn[0] = new Runnable() {
            public void run() {
                // During press-and-hold recording the label
                // must not change: TalkBack would speak the
                // Send/edit-box change during the hold.
                if (voiceHolder[0] != null
                        && voiceHolder[0].isHoldRecording()) {
                    return;
                }
                String label = "Send message";
                if (voiceAllowed && voiceHolder[0] != null
                        && compose.getText().toString().trim()
                            .isEmpty()) {
                    label = voiceHolder[0].composeBusy()
                        ? "Send" : VoiceNote.VOICE_LABEL;
                }
                Ui.setBarLabel(sendBtn[0], label);
            }
        };
        compose.addTextChangedListener(
            new android.text.TextWatcher() {
                public void beforeTextChanged(CharSequence c,
                        int a, int b, int d) {}
                public void onTextChanged(CharSequence c,
                        int a, int b, int d) {}
                public void afterTextChanged(
                        android.text.Editable e) {
                    refreshBtn[0].run();
                }
            });
        sendBtn[0] = Ui.barButton(act,
                voiceAllowed ? VoiceNote.VOICE_LABEL
                    : "Send message",
                new Ui.Action() {
            public void run() {
                final String text = compose.getText().toString().trim();
                if (text.isEmpty() && voiceAllowed
                        && voiceHolder[0] != null) {
                    voiceHolder[0].composeAction();
                    refreshBtn[0].run();
                    return;
                }
                if (text.isEmpty()) {
                    screen.err("Write a message first.");
                    compose.requestFocus();
                    return;
                }
                String replyId = "";
                String replyName = "";
                String replyBody = "";
                if (publicRoom) {
                    ChatState st = screenState.get(screen);
                    if (st != null) {
                        replyId = st.replyToId;
                        replyName = st.replyToName;
                        replyBody = st.replyToBody;
                    }
                }
                compose.setText("");
                if (publicRoom) clearReply(screen, false);
                compose.requestFocus();
                sendOptimistic(act, screen, notice, publicRoom, path,
                    text, replyId, replyName, replyBody);
            }
        });
        {
            android.widget.LinearLayout bar =
                new android.widget.LinearLayout(act);
            bar.setOrientation(
                android.widget.LinearLayout.VERTICAL);
            bar.setBackgroundColor(Ui.bgColor(act));
            if (publicRoom && replyNotice != null) {
                bar.addView(replyNotice,
                    Ui.matchWrapParams(act, 4));
                bar.addView(cancelReplyBtn[0],
                    Ui.matchWrapParams(act, 4));
            }
            android.widget.LinearLayout composeRow =
                Ui.barRow(act);
            final String attachFeature = publicRoom
                ? FeatureStates.CHAT_FILES_PUBLIC
                : FeatureStates.CHAT_FILES_ADMINTEAM;
            if (Attachments.visible(act, attachFeature)) {
                final java.util.Map<String, View> sendingItems =
                    new java.util.HashMap<String, View>();
                Button attachBtn = Attachments.button(act, screen,
                    publicRoom ? "/api/chat/public/attach"
                        : "/api/chat/admin-thread/attach",
                    attachFeature,
                    new Attachments.CaptionSource() {
                        public String caption() {
                            String text = compose.getText()
                                .toString().trim();
                            compose.setText("");
                            return text;
                        }
                    },
                    new Attachments.SentListener() {
                        // Optimistic file item in list order,
                        // before the notice like every other
                        // message, so text/voice/file items
                        // stay in the order they were sent.
                        public boolean onSending(
                                JSONObject optimistic,
                                String transferId) {
                            android.widget.LinearLayout item =
                                Attachments.addOptimisticItem(
                                    act, screen, optimistic,
                                    transferId);
                            sendingItems.put(transferId, item);
                            screen.insertAt(screen.root
                                .indexOfChild(notice), item);
                            ChatState st =
                                screenState.get(screen);
                            if (st != null
                                    && st.emptyView != null) {
                                screen.remove(st.emptyView);
                                st.emptyView = null;
                            }
                            act.scrollToBottom();
                            return true;
                        }
                        public void onSentItem(
                                JSONObject message,
                                String transferId) {
                            View item = sendingItems.remove(
                                transferId);
                            if (item != null) {
                                screen.remove(item);
                            }
                            if (message != null
                                    && message.length() > 0) {
                                appendMessages(act, screen,
                                    notice, publicRoom,
                                    single(message), false);
                            }
                        }
                        public void onSendCancelled(
                                JSONObject optimistic,
                                String transferId) {
                            View item = sendingItems.remove(
                                transferId);
                            if (item != null) {
                                screen.remove(item);
                            }
                        }
                    });
                composeRow.addView(attachBtn,
                    Ui.barParams(act, 0.55f));
            }
            composeRow.addView(compose, Ui.barParams(act, 2f));
            composeRow.addView(sendBtn[0],
                Ui.barParams(act, 0.7f));
            bar.addView(composeRow);
            screen.bottomBar = bar;
        }
        if (voiceAllowed) {
            voiceHolder[0] = VoiceNote.addTo(act, screen,
                publicRoom ? "/api/chat/public/voice"
                    : "/api/chat/admin-thread/voice",
                new VoiceNote.SentListener() {
                    // VoiceNote itself shows the optimistic,
                    // playable own message while it uploads.
                    public void onSending(long durationMs) {}
                    public void onSendFailed(String message) {}
                    public void onSent(JSONObject message) {
                        if (message != null && message.length() > 0) {
                            appendMessages(act, screen, notice,
                                publicRoom, single(message), false);
                        }
                        refreshBtn[0].run();
                    }
                });
        }
        if (voiceHolder[0] != null) {
            voiceHolder[0].setComposeRefresh(refreshBtn[0]);
            voiceHolder[0].bindComposeButton(sendBtn[0]);
            voiceHolder[0].setOptimisticAnchor(notice);
        }
        refreshBtn[0].run();
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });

        ChatState state = new ChatState();
        state.publicRoom = publicRoom;
        state.emptyText = emptyText;
        state.voice = voiceHolder[0];
        state.threadBlockedNotice = threadBlockedNotice;
        state.notice = notice;
        state.compose = compose;
        state.composeLabel = composeLabel;
        state.replyNotice = replyNotice;
        state.cancelReplyBtn = cancelReplyBtn[0];
        state.sendBtn = sendBtn[0];
        state.olderBtn = olderBtn[0];
        screenState.put(screen, state);

        // Initial load and poll fetch are runnables so Back from a
        // sub-screen (View profile, Report message) can resume this
        // same chat screen: onHide stops polling, onResume restarts
        // it and catches up, instead of leaving a dead screen.
        final Runnable loadInitial = new Runnable() {
            public void run() {
                screen.info("Loading. Please wait.");
                ApiClient.get(act, path, true, new ApiClient.Callback() {
                    public void onOk(JSONObject data) {
                        if (!act.isCurrent(screen)) return;
                        state.loaded = true;
                        appendMessages(act, screen, notice, publicRoom,
                            ApiClient.arr(data, "messages"), false);
                        // Saved offline sends for this chat
                        // show as waiting items in list order
                        // and retry now (chat open).
                        java.util.List<View> pendingItems =
                            Attachments.renderPending(act,
                                screen, notice, null,
                                publicRoom
                                    ? new String[]{
                                        "/api/chat/public",
                                        "/api/chat/public/attach",
                                        "/api/chat/public/voice",
                                        "/api/chat/public/poll"}
                                    : new String[]{
                                        "/api/chat/admin-thread",
                                        "/api/chat/admin-thread/attach",
                                        "/api/chat/admin-thread/voice"},
                                new Attachments.PendingSent() {
                                    public void onSent(
                                            JSONObject message) {
                                        if (message != null
                                                && message.length()
                                                    > 0) {
                                            appendMessages(act,
                                                screen, notice,
                                                publicRoom,
                                                single(message),
                                                false);
                                        }
                                    }
                                });
                        state.hasOlder = ApiClient.b(data, "hasOlder")
                            && !(publicRoom && state.firstSeq >= 0
                                && state.firstSeq
                                    <= ChatOptions.clearedPublicSeq(act) + 1);
                        olderBtn[0].setVisibility(state.hasOlder ? View.VISIBLE : View.GONE);
                        if (ApiClient.b(data, "muted") && publicRoom) {
                            setMuted(screen, notice, compose, sendBtn[0]);
                        }
                        updateOnlineInChat(onlineView[0], data);
                        if (!publicRoom) {
                            applyThreadBlocked(screen,
                                ApiClient.b(data, "adminThreadBlocked"));
                        }
                        if (state.messageViews.isEmpty()
                                && pendingItems.isEmpty()
                                && state.emptyView == null) {
                            android.widget.TextView empty = Ui.lineText(act, emptyText);
                            state.emptyView = empty;
                            screen.insertAt(screen.root.indexOfChild(notice), empty);
                        }
                        screen.info("");
                        focusFirstUnread(act, screen, publicRoom,
                            state, compose,
                            data.optLong("seenSeq", 0));
                        postChatSeen(act, publicRoom,
                            state.lastSeq);
                    }
                    public void onError(ApiClient.ApiException e) {
                        if (act.isCurrent(screen)) {
                            screen.err(e.status == 0
                                ? "Chat needs internet. You are offline now. "
                                    + "Messages will load when you are back online."
                                : e.getMessage());
                        }
                    }
                });
            }
        };
        loadInitial.run();

        final Runnable fetchNew = new Runnable() {
            public void run() {
                if (state.stopped || state.lastSeq <= 0
                        || !act.isCurrent(screen)) return;
                ApiClient.get(act, path + "?after=" + state.lastSeq, true,
                    new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            if (state.stopped || !act.isCurrent(screen)) return;
                            boolean live = !state.suppressNextReceivedSound;
                            state.suppressNextReceivedSound = false;
                            appendMessages(act, screen, notice, publicRoom,
                                ApiClient.arr(data, "messages"), true, live);
                            if (ApiClient.b(data, "muted") && publicRoom) {
                                setMuted(screen, notice, compose, sendBtn[0]);
                            }
                            updateOnlineInChat(onlineView[0], data);
                            if (!publicRoom) {
                                applyThreadBlocked(screen,
                                    ApiClient.b(data,
                                        "adminThreadBlocked"));
                            }
                        }
                        public void onError(ApiClient.ApiException e) {
                            /* silent: next poll retries, focus never moves */
                        }
                    });
            }
        };
        final Handler handler = new Handler(Looper.getMainLooper());
        final Runnable[] poll = new Runnable[1];
        // Polling while open: 8s normally, slow safety interval
        // once push is active (fetch on open/resume unchanged).
        poll[0] = new Runnable() {
            public void run() {
                if (state.stopped) return;
                fetchNew.run();
                handler.postDelayed(poll[0],
                    PushClient.chatPollIntervalMs(act, 8000));
            }
        };
        handler.postDelayed(poll[0],
                    PushClient.chatPollIntervalMs(act, 8000));
        // Direct push-payload update for this open chat only:
        // append in place, focus/scroll untouched; a voice note
        // (no playable data in payload) triggers one catch-up.
        final PushClient.ChatPushHandler pushHandler =
            new PushClient.ChatPushHandler() {
                public boolean apply(Map<String, String> data) {
                    String kind = data.get("kind");
                    boolean mine = publicRoom
                        ? "public_chat".equals(kind)
                        : "admin_reply".equals(kind);
                    if (!mine || state.stopped || !state.loaded
                            || !act.isCurrent(screen)
                            || !act.isForeground()) return false;
                    String bodyText = data.get("message");
                    if (bodyText == null) bodyText = "";
                    if ("Voice note".equals(bodyText)) {
                        fetchNew.run();
                        return true;
                    }
                    try {
                        JSONObject m = new JSONObject();
                        m.put("id", data.containsKey("messageId")
                            ? data.get("messageId") : "");
                        m.put("name", data.containsKey("name")
                            ? data.get("name") : "Member");
                        m.put("body", bodyText);
                        m.put("createdAt",
                            data.containsKey("createdAt")
                                ? data.get("createdAt") : "");
                        if (!publicRoom) {
                            m.put("senderType", "admin");
                            m.put("senderLabel",
                                data.containsKey("name")
                                    ? data.get("name")
                                    : "Admin team");
                        }
                        appendMessages(act, screen, notice,
                            publicRoom, single(m), true, true);
                    } catch (Exception e) { fetchNew.run(); }
                    handler.removeCallbacks(poll[0]);
                    handler.postDelayed(poll[0],
                        PushClient.chatPollIntervalMs(act, 8000));
                    return true;
                }
            };
        PushClient.registerChatPush(pushHandler);
        screen.onHide = new Runnable() {
            public void run() {
                // Leaving the chat: everything loaded so
                // far counts as seen, on the server too,
                // so the other app agrees (owner order
                // 2026-12-22). Fire and forget, no UI.
                postChatSeen(act, publicRoom, state.lastSeq);
                if (!publicRoom) noteAdminChatRead(1000000);
                state.stopped = true;
                handler.removeCallbacks(poll[0]);
                PushClient.unregisterChatPush(pushHandler);
                if (state.voice != null) state.voice.cleanup();
                screenState.remove(screen);
            }
        };
        screen.onResume = new Runnable() {
            public void run() {
                state.stopped = false;
                Attachments.flushPending(act);
                PushClient.registerChatPush(pushHandler);
                screenState.put(screen, state);
                if (state.voice != null) state.voice.refresh();
                handler.removeCallbacks(poll[0]);
                handler.postDelayed(poll[0],
                    PushClient.chatPollIntervalMs(act, 8000));
                if (state.loaded) {
                    state.suppressNextReceivedSound = true;
                    fetchNew.run();
                } else loadInitial.run();
            }
        };
        return screen;
    }


    /** Tell the server how far this member has read, so
     *  Public chat and Message Admin team show the same
     *  unread state in both apps (owner order 2026-12-22).
     *  Fire and forget: no announcement, no retry; the
     *  local pref below still covers this phone offline. */
    private static void postChatSeen(MainActivity act,
            boolean publicRoom, long seq) {
        if (seq <= 0 || ApiClient.token(act).isEmpty()) return;
        ApiClient.post(act, "/api/chat/seen",
            ApiClient.body("room",
                publicRoom ? "public" : "adminthread",
                "seq", seq),
            new ApiClient.Callback() {
                public void onOk(JSONObject data) {}
                public void onError(ApiClient.ApiException e) {}
            });
    }

    /** The swipe stop that speaks a message view: the
     *  message line itself, inside any voice/file/link
     *  block wrapping it. */
    static View firstMessageStop(View view) {
        View v = view;
        while (v instanceof android.widget.LinearLayout
                && ((android.widget.LinearLayout) v)
                    .getChildCount() > 0) {
            v = ((android.widget.LinearLayout) v).getChildAt(0);
        }
        return v;
    }

    /** Move TalkBack focus to a chat-open target and keep it
     *  there (owner fault 2026-12-29: Public chat often opened
     *  at the start). The old code asked for accessibility
     *  focus once, on a message still off-screen at the top
     *  scroll position; some screen readers silently refuse
     *  focus for an off-screen stop, leaving the heading.
     *  Scroll the target into sight first, then focus, and
     *  retry briefly like the Back focus restore does. A
     *  retry never steals focus the member has already moved
     *  to another stop, and never acts on a covered screen.
     *  Shared by every chat in both apps. */
    public static void focusChatTarget(final MainActivity act,
            final Ui.Screen screen, final View target) {
        if (target == null || screen == null) return;
        long[] delays = {0, 350, 1000};
        for (final long delay : delays) {
            target.postDelayed(new Runnable() {
                public void run() {
                    if (!act.isCurrent(screen)) return;
                    if (target.isAccessibilityFocused()) return;
                    View focused =
                        screen.accessibilityFocusedStop();
                    if (focused != null
                            && focused != screen.headingView
                            && focused != target) {
                        return;
                    }
                    try {
                        target.requestRectangleOnScreen(
                            new android.graphics.Rect(0, 0,
                                Math.max(1, target.getWidth()),
                                Math.max(1, target.getHeight())),
                            true);
                    } catch (Exception ignored) {}
                    if (target instanceof EditText) {
                        Ui.focusView(target);
                    } else {
                        Ui.focusForAccessibility(target, 0);
                    }
                }
            }, delay);
        }
    }

    /** Chat open focus (owner 2026-12-20): first unread message
     *  if any, otherwise the edit box at the bottom. Unread
     *  is measured from the later of the server seenSeq
     *  (read in either app) and this phone's saved mark. */
    private static void focusFirstUnread(MainActivity act,
            Ui.Screen screen, boolean publicRoom, ChatState state,
            EditText compose, long serverSeenSeq) {
        String key = publicRoom ? "bcw_chat_seen_public"
            : "bcw_chat_seen_adminthread";
        long localSeenSeq = 0;
        try {
            localSeenSeq = Long.parseLong(ApiClient.pref(act, key));
        } catch (Exception ignored) {}
        long seenSeq = Math.max(localSeenSeq, serverSeenSeq);
        View target = null;
        // seenSeq 0 means nothing was ever marked seen on
        // this phone or the server: the first other message
        // IS the first unread. Skipping it landed focus on
        // the edit box at the start of the chat instead
        // (owner fault 2026-12-27).
        for (java.util.Map.Entry<Long, View> e
                : state.otherSeqViews.entrySet()) {
            if (e.getKey() > seenSeq) {
                target = e.getValue();
                break;
            }
        }
        long mark = Math.max(state.lastSeq, seenSeq);
        if (mark > localSeenSeq) {
            ApiClient.putPref(act, key, String.valueOf(mark));
        }
        if (!publicRoom) {
            // Opening Message Admin team marks every admin
            // reply read on the server; clear the Home/Chat
            // labels immediately too.
            noteAdminChatRead(1000000);
        }
        if (target != null) {
            focusChatTarget(act, screen,
                firstMessageStop(target));
            return;
        }
        // No unread: end of chat, last message just above
        // the edit box, focus in the edit box. A disabled
        // edit box (muted/blocked) focuses the last message
        // instead, never the top of the chat.
        act.scrollToBottom();
        if (compose.isEnabled()) {
            focusChatTarget(act, screen, compose);
        } else if (!state.messageViews.isEmpty()) {
            focusChatTarget(act, screen,
                firstMessageStop(state.messageViews
                    .get(state.messageViews.size() - 1)));
        } else {
            focusChatTarget(act, screen, compose);
        }
    }

    private static void sendOptimistic(final MainActivity act,
            final Ui.Screen screen, final View notice,
            final boolean publicRoom, final String path,
            final String text, final String replyId,
            final String replyName, final String replyBody) {
        final android.widget.TextView pending = Ui.lineText(act,
            "You: Sending message: " + text);
        screen.insertAt(screen.root.indexOfChild(notice), pending);
        act.scrollToBottom();
        ChatState state = screenState.get(screen);
        if (state != null && state.emptyView != null) {
            screen.remove(state.emptyView); state.emptyView = null;
        }
        screen.announce("Sending message.");
        JSONObject payload = ApiClient.body("body", text);
        if (publicRoom && replyId != null && !replyId.isEmpty()) {
            try { payload.put("replyToId", replyId); }
            catch (Exception ignored) {}
        }
        // Same FIFO queue as voice and files, so a text
        // sent after a voice note or file can never reach
        // the server before it. Offline it is saved on the
        // phone and sends by itself, same client message
        // id on every retry.
        JSONObject meta = new JSONObject();
        try {
            meta.put("type", "text");
            meta.put("text", text);
            meta.put("place",
                publicRoom ? "public" : "adminteam");
        } catch (Exception ignored) {}
        Attachments.enqueueJsonSend(act, path, payload, meta,
            new Attachments.TransferListener() {
            public void onOk(JSONObject data) {
                screen.remove(pending);
                JSONObject msg = ApiClient.obj(data, "message");
                if (msg.length() > 0) appendMessages(act, screen,
                    notice, publicRoom, single(msg), false);
                // Sent sound + announcement only; no
                // persistent Sent line above the edit box.
                if (act.isCurrent(screen) && act.isForeground()) {
                    SentSound.play(act);
                    screen.announce("Message sent.");
                }
            }
            public void onPending() {
                pending.setText("You: Waiting to send: "
                    + text);
                screen.announce("No internet. Your message "
                    + "is saved and will send by itself "
                    + "when internet returns.");
            }
            public void onCancelled() {
                pending.setText("You: Message sending "
                    + "cancelled: " + text);
                screen.announce("Message sending cancelled.");
            }
            public void onError(ApiClient.ApiException e) {
                pending.setText("You: Message not sent: " + text);
                final Button[] retry = new Button[1];
                retry[0] = Ui.makeButton(act,
                    "Retry sending message: " + text, 0,
                    new Ui.Action() { public void run() {
                        screen.remove(pending);
                        screen.remove(retry[0]);
                        sendOptimistic(act, screen, notice, publicRoom,
                            path, text, replyId, replyName, replyBody);
                    }});
                screen.insertAt(screen.root.indexOfChild(notice),
                    retry[0]);
                screen.err(e.status == 0
                    ? "Message not sent. Chat needs internet and "
                        + "you are offline now. Tap Retry sending "
                        + "message when you are back online."
                    : e.getMessage());
                if ("admin_thread_blocked".equals(e.code)
                        && !publicRoom) applyThreadBlocked(screen, true);
                if ("chat_muted".equals(e.code) && publicRoom) {
                    ChatState st = screenState.get(screen);
                    if (st != null) setMuted(screen, notice,
                        st.compose, st.sendBtn);
                }
            }
        });
    }
    static final class ChatState {
        final Set<String> seen = new HashSet<String>();
        long firstSeq = -1;
        long lastSeq = 0;
        boolean hasOlder;
        boolean stopped;
        boolean loaded;
        boolean suppressNextReceivedSound;
        View notice;
        View emptyView;
        View firstMessageView;
        EditText compose;
        Button sendBtn;
        Button olderBtn;
        String composeLabel = "";
        android.widget.TextView replyNotice;
        Button cancelReplyBtn;
        String replyToId = "";
        String replyToName = "";
        String replyToBody = "";
        VoiceNote voice;
        android.widget.TextView threadBlockedNotice;
        boolean threadBlocked;
        boolean publicRoom;
        String emptyText = "";
        final java.util.List<View> messageViews =
            new ArrayList<View>();
        final java.util.Map<Long, View> otherSeqViews =
            new java.util.TreeMap<Long, View>();
    }
    private static void applyThreadBlocked(Ui.Screen screen,
                                           boolean blocked) {
        ChatState state = screenState.get(screen);
        if (state == null || state.threadBlocked == blocked) return;
        state.threadBlocked = blocked;
        if (state.threadBlockedNotice != null) {
            state.threadBlockedNotice.setVisibility(
                blocked ? View.VISIBLE : View.GONE);
        }
        if (state.compose != null) state.compose.setEnabled(!blocked);
        if (state.sendBtn != null) state.sendBtn.setEnabled(!blocked);
        if (state.voice != null) state.voice.setBlocked(blocked);
        if (blocked) {
            screen.announce("You cannot message the admin team "
                + "right now.");
        }
    }
    private static final java.util.Map<Ui.Screen, ChatState> screenState =
        new java.util.WeakHashMap<Ui.Screen, ChatState>();

    private static JSONArray single(JSONObject msg) {
        JSONArray a = new JSONArray();
        a.put(msg);
        return a;
    }
    private static String quoteText(String text) {
        String t = text == null ? "" : text.trim();
        return t.length() > 160 ? t.substring(0, 160) + "..." : t;
    }
    /**
     * One swipe stop per message. A reply reads:
     * "Name, date: Reply to X: \"quoted text\". Message: text".
     */
    private static String messageLabel(JSONObject m, boolean publicRoom) {
        String who;
        if (publicRoom) {
            String name = ApiClient.s(m, "name");
            if (name.isEmpty()) name = "Member";
            who = ApiClient.b(m, "mine") ? "You, " + name : name;
            // WhatsApp style, same one swipe: "Name, Online,
            // Admin, date: text". Own messages skip presence;
            // hidden presence is simply absent (see Presence).
            if (!ApiClient.b(m, "mine")) {
                who = who + Presence.suffix(m);
            }
            who = who + ApiClient.tagSuffix(m);
        } else {
            String senderLabel = ApiClient.s(m, "senderLabel");
            who = "admin".equals(ApiClient.s(m, "senderType"))
                ? (senderLabel.isEmpty() ? "Admin team" : senderLabel) : "You";
            if ("report".equals(ApiClient.s(m, "kind"))) {
                who = who + ("seen".equals(
                    ApiClient.s(m, "reportStatus"))
                    ? ", report seen by admin team"
                    : ", report sent, not seen yet");
            }
        }
        String base = who + ", "
            + ApiClient.fmtDate(ApiClient.s(m, "createdAt")) + ": ";
        if (VoiceNote.isVoice(m)) {
            String caption = ApiClient.s(m, "body").trim();
            return base + "Voice message, "
                + VoiceNote.durationText(
                    m.optLong("audioDurationMs",
                        m.optLong("durationMs", 0)))
                + (caption.isEmpty() ? "." : ". " + caption);
        }
        String attachLabel = Attachments.label(m);
        if (!attachLabel.isEmpty()) {
            String caption = ApiClient.s(m, "body").trim();
            return base + attachLabel
                + (caption.isEmpty() ? "." : ". " + caption);
        }
        String replyBody = ApiClient.s(m, "replyToBody");
        if (publicRoom && !replyBody.trim().isEmpty()) {
            String replyName = ApiClient.s(m, "replyToName");
            if (replyName.isEmpty()) replyName = "Member";
            return base + "Reply to " + replyName + ": \""
                + quoteText(replyBody) + "\". Message: "
                + ApiClient.s(m, "body");
        }
        return base + ApiClient.s(m, "body");
    }

    /** Start replying to one public message (compose keeps its text). */
    private static void setReply(Ui.Screen screen, String messageId,
                                 String name, String body) {
        ChatState state = screenState.get(screen);
        if (state == null) return;
        state.replyToId = messageId == null ? "" : messageId;
        state.replyToName = name == null || name.isEmpty() ? "Member" : name;
        state.replyToBody = body == null ? "" : body;
        String notice = "Replying to " + state.replyToName + ": \""
            + quoteText(state.replyToBody)
            + "\" Write your reply and tap Send message, "
            + "or tap Cancel reply.";
        if (state.replyNotice != null) {
            state.replyNotice.setText(notice);
            state.replyNotice.setVisibility(View.VISIBLE);
        }
        if (state.cancelReplyBtn != null) {
            state.cancelReplyBtn.setVisibility(View.VISIBLE);
        }
        if (state.compose != null) {
            state.compose.setContentDescription(state.composeLabel
                + ". Replying to " + state.replyToName + ": "
                + quoteText(state.replyToBody));
            state.compose.requestFocus();
        }
        screen.announce(notice);
    }
    private static void clearReply(Ui.Screen screen, boolean announce) {
        ChatState state = screenState.get(screen);
        if (state == null) return;
        state.replyToId = "";
        state.replyToName = "";
        state.replyToBody = "";
        if (state.replyNotice != null) {
            state.replyNotice.setText("");
            state.replyNotice.setVisibility(View.GONE);
        }
        if (state.cancelReplyBtn != null) {
            state.cancelReplyBtn.setVisibility(View.GONE);
        }
        if (state.compose != null) {
            state.compose.setContentDescription(state.composeLabel);
            if (announce) state.compose.requestFocus();
        }
        if (announce) screen.announce("Reply cancelled.");
    }

    /**
     * One message view = one swipe stop, long press for options
     * (no per-message Reply / View profile / Delete buttons).
     * Public chat options: Reply, View profile, Report message
     * (other members' messages only), Copy message, Delete for
     * me, Clear chat for me (the last two are stored only on
     * this phone; other members still see everything).
     * Message Admin team options: Copy message, and for your own
     * messages Delete for me (phone only; the admin team still
     * sees it). Voice notes keep their Play button as one extra
     * swipe; delete is in the long-press options.
     */
    private static final java.util.Set<String> receiptSent =
        new java.util.HashSet<String>();

    /** Seen/played receipt, once per message per app run.
     *  Seen is sent only when the message itself receives
     *  accessibility/input focus, never on chat open. */
    private static void sendReceipt(final MainActivity act,
            final String messageId, final String kind) {
        if (messageId == null || messageId.isEmpty()) return;
        String key = kind + ":" + messageId;
        synchronized (receiptSent) {
            if (!receiptSent.add(key)) return;
        }
        ApiClient.post(act, "/api/chat/public/"
            + ApiClient.enc(messageId) + "/receipt",
            ApiClient.body("kind", kind),
            new ApiClient.Callback() {
                public void onOk(JSONObject data) {}
                public void onError(ApiClient.ApiException e) {
                    synchronized (receiptSent) {
                        receiptSent.remove(kind + ":"
                            + messageId);
                    }
                }
            });
    }

    private static void watchSeenFocus(final MainActivity act,
            View view, final String messageId) {
        view.setAccessibilityDelegate(
            new View.AccessibilityDelegate() {
                public void sendAccessibilityEvent(View host,
                        int eventType) {
                    super.sendAccessibilityEvent(host, eventType);
                    if (eventType == android.view.accessibility
                            .AccessibilityEvent
                            .TYPE_VIEW_ACCESSIBILITY_FOCUSED) {
                        sendReceipt(act, messageId, "seen");
                    }
                }
            });
        view.setOnFocusChangeListener(
            new View.OnFocusChangeListener() {
                public void onFocusChange(View v,
                        boolean hasFocus) {
                    if (hasFocus) {
                        sendReceipt(act, messageId, "seen");
                    }
                }
            });
    }

    /** Message info for my own Public chat message only. */
    private static Ui.Screen messageInfo(final MainActivity act,
            final String messageId, final boolean voice) {
        final Ui.Screen screen = new Ui.Screen(act, "Message info");
        screen.info("Loading. Please wait.");
        ApiClient.get(act, "/api/chat/public/"
            + ApiClient.enc(messageId) + "/info", true,
            new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    if (!act.isCurrent(screen)) return;
                    screen.info("");
                    if (voice) {
                        addInfoList(screen, "Played by",
                            ApiClient.arr(data, "playedBy"),
                            "No one has played this voice "
                                + "note yet.");
                        addInfoList(screen, "Seen by",
                            ApiClient.arr(data, "seenBy"),
                            "No one has seen this voice "
                                + "note yet.");
                    } else {
                        addInfoList(screen, "Read by",
                            ApiClient.arr(data, "readBy"),
                            "No one has read this message yet.");
                    }
                }
                public void onError(ApiClient.ApiException e) {
                    if (act.isCurrent(screen)) {
                        screen.err(e.status == 0
                            ? "Message info needs internet."
                            : e.getMessage());
                    }
                }
            });
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }

    private static void addInfoList(Ui.Screen screen, String title,
            JSONArray people, String emptyText) {
        screen.subheading(title + ", " + people.length());
        if (people.length() == 0) {
            screen.line(emptyText);
            return;
        }
        for (int i = 0; i < people.length(); i++) {
            JSONObject person = people.optJSONObject(i);
            if (person == null) continue;
            String name = ApiClient.s(person, "name");
            String at = ApiClient.fmtDate(
                ApiClient.s(person, "at"));
            screen.line((name.isEmpty() ? "Member" : name)
                + (at.isEmpty() ? "" : ", " + at));
        }
    }


    /** More options > Search (Public chat): a word, sentence or
     *  name finds messages and attached files by their real
     *  file name. Results newest first; tapping a result opens
     *  the poll/contact/file, or reads the full message. */
    static Ui.Screen publicChatSearch(final MainActivity act) {
        return chatSearch(act, true);
    }
    static Ui.Screen chatSearch(final MainActivity act,
                                final boolean publicRoom) {
        final Ui.Screen screen = new Ui.Screen(act, "Search");
        screen.hint("Write a word, a sentence, a member name, or "
            + "the name of an attached file, then tap Search. "
            + "Matching messages and files will appear below, "
            + "newest first.");
        final EditText query = screen.field(
            publicRoom ? "Search Public chat"
                : "Search Message Admin team", Ui.INPUT_TEXT);
        final android.widget.LinearLayout results =
            new android.widget.LinearLayout(act);
        results.setOrientation(
            android.widget.LinearLayout.VERTICAL);
        screen.searchButton(query, "Search", new Ui.Action() {
            public void run() {
                final String q = query.getText().toString().trim();
                if (q.length() < 2) {
                    screen.err("Write at least two letters "
                        + "to search.");
                    return;
                }
                screen.info("Searching. Please wait.");
                ApiClient.get(act, (publicRoom
                        ? "/api/chat/public/search?q="
                        : "/api/chat/admin-thread/search?q=")
                    + ApiClient.enc(q), true,
                    new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            results.removeAllViews();
                            JSONArray messages = ApiClient.arr(
                                data, "messages");
                            if (messages.length() == 0) {
                                results.addView(Ui.lineText(act,
                                    "Nothing found for \"" + q
                                        + "\"."));
                                screen.ok("Nothing found.");
                                return;
                            }
                            screen.ok(messages.length()
                                + (messages.length() == 1
                                    ? " result found."
                                    : " results found."));
                            for (int i = 0;
                                    i < messages.length(); i++) {
                                final JSONObject m =
                                    messages.optJSONObject(i);
                                if (m == null) continue;
                                screen.buttonIn(results,
                                    messageLabel(m, publicRoom), 0,
                                    new Ui.Action() {
                                        public void run() {
                                            openSearchResult(
                                                act, screen, m,
                                                publicRoom);
                                        }
                                    });
                                // Links in a found message are
                                // their own swipe stops too.
                                addLinkStops(act, screen, results,
                                    ApiClient.s(m, "body") + " "
                                    + ApiClient.s(m,
                                        "replyToBody"));
                            }
                        }
                        public void onError(
                                ApiClient.ApiException e) {
                            screen.err("Search failed. "
                                + e.getMessage());
                        }
                    });
            }
        });
        screen.add(results);
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }

    private static void openSearchResult(final MainActivity act,
            final Ui.Screen screen, final JSONObject m,
            final boolean publicRoom) {
        JSONObject a = ApiClient.obj(m, "attachment");
        String kind = ApiClient.s(a, "kind");
        if ("poll".equals(kind)) {
            if (!FeatureStates.isOn(act,
                    FeatureStates.PUBLIC_CHAT_POLLS)) {
                screen.info(FeatureStates.comingSoonNotice(
                    "Polls in Public chat"));
                return;
            }
            final String pollId = ApiClient.s(a, "pollId");
            act.navShow(new Ui.Factory() {
                public Ui.Screen create() {
                    return Polls.pollScreen(act, pollId,
                        "/api/polls/");
                }
            });
        } else if ("contact".equals(kind)) {
            Attachments.contactOptions(act, screen, m);
        } else if (!kind.isEmpty()
                && !ApiClient.b(a, "expired")) {
            Attachments.downloadAndOpen(act, screen,
                (publicRoom ? "/api/chat/public/messages/"
                    : "/api/chat/admin-thread/messages/")
                    + ApiClient.enc(ApiClient.s(m, "id"))
                    + "/attachment",
                ApiClient.s(a, "name"), ApiClient.s(a, "mime"));
        } else {
            screen.info(messageLabel(m, publicRoom));
        }
    }

    private static View messageView(final MainActivity act,
            final Ui.Screen screen, final JSONObject m, boolean publicRoom) {
        final String messageId = ApiClient.s(m, "id");
        final String body = ApiClient.s(m, "body");
        // Links in the message (and in a quoted reply) each
        // get their own clickable swipe stop after the whole
        // message, own messages included (owner 2026-12-27).
        final String linkText = body + " "
            + ApiClient.s(m, "replyToBody");
        if (!publicRoom) {
            final boolean mine = !"admin".equals(
                ApiClient.s(m, "senderType"));
            final boolean voice = VoiceNote.isVoice(m);
            String senderLabel = ApiClient.s(m, "senderLabel");
            String who = mine ? "You"
                : (senderLabel.isEmpty() ? "Admin team" : senderLabel);
            final String copyText = voice
                ? (body.trim().isEmpty()
                    ? "Voice message, " + VoiceNote.durationText(
                        m.optLong("audioDurationMs",
                            m.optLong("durationMs", 0)))
                        + " from " + who
                    : body)
                : body;
            final android.widget.TextView line = Ui.lineText(act,
                ChatOptions.hint(messageLabel(m, false)));
            final View[] viewHolder = new View[1];
            ChatOptions.attach(line, new Ui.Action() {
                public void run() {
                    java.util.List<String> labels =
                        new ArrayList<String>();
                    java.util.List<Ui.Action> actions =
                        new ArrayList<Ui.Action>();
                    labels.add("Copy message");
                    actions.add(new Ui.Action() {
                        public void run() {
                            ChatOptions.copy(act, screen, copyText);
                        }
                    });
                    if (mine) {
                        labels.add(voice
                            ? "Delete voice note for me"
                            : "Delete message for me");
                        actions.add(new Ui.Action() {
                            public void run() {
                                ChatOptions.confirmDelete(act,
                                    voice
                                        ? "Delete voice note for me?"
                                        : "Delete message for me?",
                                    "It will be hidden on your "
                                        + "phone only. The admin "
                                        + "team can still see it.",
                                    "Delete for me",
                                    new Ui.Action() {
                                        public void run() {
                                            ChatOptions.hide(act,
                                                ChatOptions
                                                    .SCOPE_THREAD,
                                                messageId);
                                            VoiceNote.stopPlaying();
                                            if (viewHolder[0] != null) {
                                                screen.remove(
                                                    viewHolder[0]);
                                            }
                                            screen.ok("Deleted for "
                                                + "you. The admin "
                                                + "team can still "
                                                + "see it.");
                                        }
                                    });
                            }
                        });
                    }
                    ChatOptions.show(act, "Message options",
                        labels.toArray(new String[0]),
                        actions.toArray(new Ui.Action[0]));
                }
            });
            if (Attachments.hasAttachment(m)) {
                line.setClickable(true);
                line.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) {
                        JSONObject a = ApiClient.obj(m,
                            "attachment");
                        String kind = ApiClient.s(a, "kind");
                        if ("contact".equals(kind)) {
                            Attachments.contactOptions(act,
                                screen, m);
                        } else if (ApiClient.b(a, "expired")) {
                            screen.info("This file has expired. "
                                + "Please ask the sender to "
                                + "send it again.");
                        } else {
                            Attachments.downloadAndOpen(act,
                                screen,
                                "/api/chat/admin-thread/messages/"
                                    + ApiClient.enc(messageId)
                                    + "/attachment",
                                ApiClient.s(a, "name"),
                                ApiClient.s(a, "mime"));
                        }
                    }
                });
                if (Attachments.hasOpenButton(m)) {
                    android.widget.LinearLayout mediaBlock =
                        new android.widget.LinearLayout(act);
                    mediaBlock.setOrientation(
                        android.widget.LinearLayout.VERTICAL);
                    mediaBlock.addView(line,
                        bodyLineParams(act));
                    Attachments.addOpenButton(act, screen,
                        mediaBlock, m,
                        "/api/chat/admin-thread/messages/"
                            + ApiClient.enc(messageId)
                            + "/attachment");
                    return wrapWithLinks(act, screen, mediaBlock, linkText,
                        viewHolder);
                }
                return wrapWithLinks(act, screen, line, linkText,
                    viewHolder);
            }
            if (!voice) {
                return wrapWithLinks(act, screen, line, linkText,
                    viewHolder);
            }
            final android.widget.LinearLayout block =
                new android.widget.LinearLayout(act);
            block.setOrientation(android.widget.LinearLayout.VERTICAL);
            block.addView(line, bodyLineParams(act));
            long voiceDurationMs = m.optLong("audioDurationMs",
                m.optLong("durationMs", 0));
            String label = "voice message from " + who + ", "
                + ApiClient.fmtDate(ApiClient.s(m, "createdAt"))
                + ", " + VoiceNote.durationText(voiceDurationMs);
            VoiceNote.addMessageButtons(act, screen, block, label,
                "/api/chat/admin-thread/messages/"
                    + ApiClient.enc(messageId) + "/audio",
                voiceDurationMs,
                m.optLong("audioSizeBytes",
                    m.optLong("sizeBytes", 0)),
                line, messageLabel(m, false), null);
            return wrapWithLinks(act, screen, block, linkText,
                viewHolder);
        }
        final String userId = ApiClient.s(m, "userId");
        String rawName = ApiClient.s(m, "name");
        final String name = rawName.isEmpty() ? "Member" : rawName;
        final boolean mine = ApiClient.b(m, "mine");
        final String createdAt = ApiClient.s(m, "createdAt");
        final android.widget.TextView line = Ui.lineText(act,
            ChatOptions.hint(messageLabel(m, true)));
        if (!mine) watchSeenFocus(act, line, messageId);
        final View[] viewHolder = new View[1];
        ChatOptions.attach(line, new Ui.Action() {
            public void run() {
                java.util.List<String> labels =
                    new ArrayList<String>();
                java.util.List<Ui.Action> actions =
                    new ArrayList<Ui.Action>();
                labels.add(mine ? "Reply to your own message"
                    : "Reply to " + name);
                actions.add(new Ui.Action() {
                    public void run() {
                        setReply(screen, messageId, name, body);
                    }
                });
                labels.add(mine ? "View my profile"
                    : "View profile of " + name);
                actions.add(new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return mine ? myProfile(act)
                                    : memberProfile(act, userId,
                                        name);
                            }
                        });
                    }
                });
                if (!mine) {
                    labels.add("Report message by " + name);
                    actions.add(new Ui.Action() {
                        public void run() {
                            act.navShow(new Ui.Factory() {
                                public Ui.Screen create() {
                                    return reportMessage(act,
                                        messageId, name, body,
                                        createdAt);
                                }
                            });
                        }
                    });
                }
                labels.add("Copy message");
                actions.add(new Ui.Action() {
                    public void run() {
                        ChatOptions.copy(act, screen,
                            body.trim().isEmpty()
                                ? "Voice message from " + name
                                : body);
                    }
                });
                if (mine) {
                    labels.add("Message info");
                    actions.add(new Ui.Action() {
                        public void run() {
                            act.navShow(new Ui.Factory() {
                                public Ui.Screen create() {
                                    return messageInfo(act,
                                        messageId,
                                        VoiceNote.isVoice(m));
                                }
                            });
                        }
                    });
                }
                labels.add("Delete for me");
                actions.add(new Ui.Action() {
                    public void run() {
                        ChatOptions.confirmDelete(act,
                            "Delete for me?",
                            "This message will be hidden "
                                + "on your phone only. Other "
                                + "members can still see it.",
                            "Delete for me",
                            new Ui.Action() {
                                public void run() {
                                    ChatOptions.hide(act,
                                        ChatOptions.SCOPE_PUBLIC,
                                        messageId);
                                    VoiceNote.stopPlaying();
                                    // Remove the whole block
                                    // (Play/progress/Open too),
                                    // not only the message line.
                                    screen.remove(
                                        viewHolder[0] == null
                                            ? line : viewHolder[0]);
                                    screen.ok("Deleted for "
                                        + "you. Other members "
                                        + "can still see it.");
                                }
                            });
                    }
                });
                labels.add("Clear chat for me");
                actions.add(new Ui.Action() {
                    public void run() {
                        ChatOptions.confirmDelete(act,
                            "Clear chat for me?",
                            "All messages up to now will "
                                + "be hidden on your phone "
                                + "only. Other members can "
                                + "still see them. New "
                                + "messages will appear.",
                            "Clear chat for me",
                            new Ui.Action() {
                                public void run() {
                                    clearPublicForMe(act, screen);
                                }
                            });
                    }
                });
                ChatOptions.show(act, "Message options",
                    labels.toArray(new String[0]),
                    actions.toArray(new Ui.Action[0]));
            }
        });
        if (Attachments.hasAttachment(m)) {
            line.setClickable(true);
            line.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    JSONObject a = ApiClient.obj(m, "attachment");
                    String kind = ApiClient.s(a, "kind");
                    if ("poll".equals(kind)) {
                        if (!FeatureStates.isOn(act,
                                FeatureStates
                                    .PUBLIC_CHAT_POLLS)) {
                            screen.info(FeatureStates
                                .comingSoonNotice(
                                    "Polls in Public chat"));
                            return;
                        }
                        final String pollId =
                            ApiClient.s(a, "pollId");
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return Polls.pollScreen(act,
                                    pollId, "/api/polls/");
                            }
                        });
                    } else if ("contact".equals(kind)) {
                        Attachments.contactOptions(act, screen, m);
                    } else if (Attachments.hasOpenButton(m)) {
                        // Message tap opens sender profile;
                        // Open image/video button below opens
                        // the file in BCW Player.
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return mine ? myProfile(act)
                                    : memberProfile(act, userId,
                                        name);
                            }
                        });
                    } else if (ApiClient.b(a, "expired")) {
                        screen.info("This file has expired. "
                            + "Please ask the sender to send "
                            + "it again.");
                    } else {
                        Attachments.downloadAndOpen(act, screen,
                            "/api/chat/public/messages/"
                                + ApiClient.enc(messageId)
                                + "/attachment",
                            ApiClient.s(a, "name"),
                            ApiClient.s(a, "mime"));
                    }
                }
            });
            if (Attachments.hasOpenButton(m)) {
                android.widget.LinearLayout mediaBlock =
                    new android.widget.LinearLayout(act);
                mediaBlock.setOrientation(
                    android.widget.LinearLayout.VERTICAL);
                mediaBlock.addView(line, bodyLineParams(act));
                Attachments.addOpenButton(act, screen,
                    mediaBlock, m,
                    "/api/chat/public/messages/"
                        + ApiClient.enc(messageId)
                        + "/attachment");
                return wrapWithLinks(act, screen, mediaBlock, linkText,
                    viewHolder);
            }
            return wrapWithLinks(act, screen, line, linkText,
                viewHolder);
        }
        if (VoiceNote.isVoice(m)) {
            final android.widget.LinearLayout block =
                new android.widget.LinearLayout(act);
            block.setOrientation(android.widget.LinearLayout.VERTICAL);
            block.addView(line, bodyLineParams(act));
            long voiceDurationMs = m.optLong("audioDurationMs",
                m.optLong("durationMs", 0));
            VoiceNote.addMessageButtons(act, screen, block,
                "voice message from "
                    + (mine ? "You, " + name : name) + ", "
                    + ApiClient.fmtDate(createdAt) + ", "
                    + VoiceNote.durationText(voiceDurationMs),
                "/api/chat/public/messages/"
                    + ApiClient.enc(messageId) + "/audio",
                voiceDurationMs,
                m.optLong("audioSizeBytes",
                    m.optLong("sizeBytes", 0)),
                line, messageLabel(m, true),
                mine ? null : new Runnable() {
                    public void run() {
                        sendReceipt(act, messageId, "played");
                    }
                });
            return wrapWithLinks(act, screen, block, linkText,
                viewHolder);
        }
        return wrapWithLinks(act, screen, line, linkText,
            viewHolder);
    }

    /**
     * Report one public message to the admin team. The quoted
     * message + author are shown first, then a reason field, the
     * Send report button, and the optional voice note section
     * (same order as Message Admin team: send before the voice
     * section, so while recording focus is on Send report and
     * Cancel recording is the next swipe). The report lands in
     * the reporter's own Message Admin team thread; it is never
     * shown in public chat. Reporting works even if the member
     * is muted or blocked from messaging the admin team; only a
     * blocked account is rejected by the server.
     */
    private static Ui.Screen reportMessage(final MainActivity act,
            final String messageId, final String authorName,
            final String body, final String createdAt) {
        final Ui.Screen screen = new Ui.Screen(act, "Report message");
        screen.hint("This report goes privately to the admin team. "
            + "It will appear in your Message Admin team thread, "
            + "and the admin team reply will appear there. It is "
            + "not shown in public chat. Actions can be checked, "
            + "so report only what is true: a false accusation or "
            + "false report may lead to a ban, by the owner's "
            + "decision. "
            + "\u06cc\u06c1 \u0631\u067e\u0648\u0631\u0679 \u0646\u062c\u06cc \u0637\u0648\u0631 \u067e\u0631 \u0627\u06cc\u0688\u0645\u0646 \u0679\u06cc\u0645 \u06a9\u0648 \u062c\u0627\u0626\u06d2 \u06af\u06cc\u06d4 \u06cc\u06c1 \u0622\u067e \u06a9\u06d2 Message Admin team \u0645\u06cc\u06ba \u0646\u0638\u0631 \u0622\u0626\u06d2 \u06af\u06cc \u0627\u0648\u0631 \u0627\u06cc\u0688\u0645\u0646 \u0679\u06cc\u0645 \u06a9\u0627 \u062c\u0648\u0627\u0628 \u0628\u06be\u06cc \u0648\u06c1\u06cc\u06ba \u0622\u0626\u06d2 \u06af\u0627\u06d4 \u06cc\u06c1 Public chat \u0645\u06cc\u06ba \u0646\u06c1\u06cc\u06ba \u062f\u06a9\u06be\u0627\u0626\u06cc \u062c\u0627\u0626\u06d2 \u06af\u06cc\u06d4");
        String when = ApiClient.fmtDate(createdAt);
        screen.line("Reported message by " + authorName
            + (when.isEmpty() ? "" : ", " + when)
            + ": \"" + body + "\"");
        final EditText reason = screen.field("Reason for report",
            Ui.INPUT_MULTILINE,
            "Write why you are reporting this message, or record "
                + "a voice note below, or do both. Maximum 1000 "
                + "characters. "
                + "\u0648\u062c\u06c1 \u0644\u06a9\u06be\u06cc\u06ba \u06a9\u06c1 \u0622\u067e \u0627\u0633 \u067e\u06cc\u063a\u0627\u0645 \u06a9\u06cc \u0631\u067e\u0648\u0631\u0679 \u06a9\u06cc\u0648\u06ba \u06a9\u0631 \u0631\u06c1\u06d2 \u06c1\u06cc\u06ba\u060c \u06cc\u0627 \u0646\u06cc\u0686\u06d2 \u0648\u0627\u0626\u0633 \u0646\u0648\u0679 \u0631\u06cc\u06a9\u0627\u0631\u0688 \u06a9\u0631\u06cc\u06ba\u060c \u06cc\u0627 \u062f\u0648\u0646\u0648\u06ba \u06a9\u0631\u06cc\u06ba\u06d4");
        screen.placeStatus();
        final VoiceNote[] voiceHolder = new VoiceNote[1];
        final Button[] sendBtn = new Button[1];
        sendBtn[0] = screen.button("Send report to admin team",
                new Ui.Action() {
            public void run() {
                final VoiceNote voice = voiceHolder[0];
                final String text =
                    reason.getText().toString().trim();
                if (voice != null && !voice.prepareAttachment()) {
                    return;
                }
                if (text.isEmpty()
                        && (voice == null || !voice.hasAttachment())) {
                    screen.err("Write a reason or record a voice "
                        + "note first, then tap Send report to "
                        + "admin team. "
                        + "\u067e\u06c1\u0644\u06d2 \u0648\u062c\u06c1 \u0644\u06a9\u06be\u06cc\u06ba \u06cc\u0627 \u0648\u0627\u0626\u0633 \u0646\u0648\u0679 \u0631\u06cc\u06a9\u0627\u0631\u0688 \u06a9\u0631\u06cc\u06ba\u060c \u067e\u06be\u0631 Send report to admin team \u067e\u0631 \u0679\u06cc\u067e \u06a9\u0631\u06cc\u06ba\u06d4");
                    reason.requestFocus();
                    return;
                }
                final JSONObject payload =
                    ApiClient.body("reason", text);
                if (voice != null && !voice.putAttachment(payload)) {
                    return;
                }
                screen.busy(sendBtn[0], true);
                screen.info("Sending report, please wait");
                ApiClient.post(act,
                    "/api/chat/public/"
                        + ApiClient.enc(messageId) + "/report",
                    payload, new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            if (voice != null) {
                                voice.clearAttachment();
                            }
                            String msg = ApiClient.s(data, "message");
                            act.navBack();
                            act.announceCurrent(msg.isEmpty()
                                ? "Report sent to the admin team. "
                                    + "You can see it in Message "
                                    + "Admin team."
                                : msg);
                        }
                        public void onError(ApiClient.ApiException e) {
                            screen.busy(sendBtn[0], false);
                            screen.err(e.status == 0
                                ? "Report not sent. Chat needs "
                                    + "internet and you are offline "
                                    + "now. Your reason and voice "
                                    + "note are still here; tap Send "
                                    + "report to admin team again "
                                    + "when you are back online. "
                                    + "\u0631\u067e\u0648\u0631\u0679 \u0646\u06c1\u06cc\u06ba \u0628\u06be\u06cc\u062c\u06cc \u06af\u0626\u06cc\u06d4 \u0627\u0646\u0679\u0631\u0646\u06cc\u0679 \u0686\u0627\u06c1\u06cc\u06d2 \u0627\u0648\u0631 \u0622\u067e \u0622\u0641 \u0644\u0627\u0626\u0646 \u06c1\u06cc\u06ba\u06d4 \u0622\u067e \u06a9\u06cc \u0648\u062c\u06c1 \u0627\u0648\u0631 \u0648\u0627\u0626\u0633 \u0646\u0648\u0679 \u06cc\u06c1\u06cc\u06ba \u0645\u0648\u062c\u0648\u062f \u06c1\u06cc\u06ba\u06d4"
                                : e.getMessage());
                        }
                    });
            }
        });
        voiceHolder[0] = VoiceNote.addOptionalAttachment(act, screen);
        voiceHolder[0].setExternalSendButton(sendBtn[0]);
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        screen.onHide = new Runnable() {
            public void run() {
                if (voiceHolder[0] != null) {
                    voiceHolder[0].cleanup();
                }
            }
        };
        return screen;
    }

    /**
     * Clear chat for me (public chat): remember the cleared-before
     * seq in phone prefs and remove the shown messages. Hosting
     * and other members are unaffected; polling continues from
     * lastSeq, so only newer messages appear.
     */
    private static void clearPublicForMe(MainActivity act,
                                         Ui.Screen screen) {
        ChatState state = screenState.get(screen);
        if (state == null) return;
        ChatOptions.clearForMe(act, state.publicRoom ? ChatOptions.SCOPE_PUBLIC : ChatOptions.SCOPE_THREAD, state.lastSeq);
        for (View v : state.messageViews) screen.remove(v);
        state.messageViews.clear();
        state.firstMessageView = null;
        state.firstSeq = state.lastSeq + 1;
        state.hasOlder = false;
        if (state.olderBtn != null) {
            state.olderBtn.setVisibility(View.GONE);
        }
        if (state.emptyView == null) {
            android.widget.TextView empty =
                Ui.lineText(act, state.emptyText);
            state.emptyView = empty;
            screen.insertAt(
                screen.root.indexOfChild(state.notice), empty);
        }
        screen.ok("Chat cleared for you. Other members can still "
            + "see the messages. New messages will appear here.");
    }
    /**
     * Delete-for-me / clear-for-me filter (phone prefs only):
     * hidden ids, plus public messages up to the cleared seq,
     * never show on this phone. Seq tracking still advances so
     * polling and load-older keep working.
     */
    private static boolean hiddenForMe(MainActivity act,
                                       boolean publicRoom,
                                       JSONObject m) {
        if (ChatOptions.isHidden(act,
                publicRoom ? ChatOptions.SCOPE_PUBLIC
                    : ChatOptions.SCOPE_THREAD,
                ApiClient.s(m, "id"))) {
            return true;
        }
        return m.optLong("seq", 0) <= ChatOptions.clearedSeq(act,
            publicRoom ? ChatOptions.SCOPE_PUBLIC
                : ChatOptions.SCOPE_THREAD);
    }

    private static int appendMessages(MainActivity act, Ui.Screen screen, View notice,
                                      boolean publicRoom, JSONArray messages,
                                      boolean announceNew) {
        return appendMessages(act, screen, notice, publicRoom,
            messages, announceNew, false);
    }
    private static int appendMessages(MainActivity act, Ui.Screen screen, View notice,
                                      boolean publicRoom, JSONArray messages,
                                      boolean announceNew,
                                      boolean liveArrival) {
        ChatState state = screenState.get(screen);
        if (state == null) return 0;
        int added = 0;
        String lastWho = "";
        String lastOtherWho = "";
        for (int idx = 0; idx < messages.length(); idx++) {
            JSONObject m = messages.optJSONObject(idx);
            if (m == null) continue;
            String id = ApiClient.s(m, "id");
            if (!id.isEmpty() && state.seen.contains(id)) continue;
            if (!id.isEmpty()) state.seen.add(id);
            long seq = m.optLong("seq", 0);
            if (state.firstSeq < 0 || seq < state.firstSeq) state.firstSeq = seq;
            if (seq > state.lastSeq) state.lastSeq = seq;
            if (hiddenForMe(act, publicRoom, m)) continue;
            View line = messageView(act, screen, m, publicRoom);
            state.messageViews.add(line);
            boolean mineMsg = publicRoom
                ? ApiClient.b(m, "mine")
                : !"admin".equals(ApiClient.s(m, "senderType"));
            if (!mineMsg && seq > 0) {
                state.otherSeqViews.put(seq, line);
            }
            screen.insertAt(screen.root.indexOfChild(notice), line);
            if (state.firstMessageView == null) state.firstMessageView = line;
            lastWho = publicRoom
                ? (ApiClient.b(m, "mine") ? "You" : ApiClient.s(m, "name"))
                : ("admin".equals(ApiClient.s(m, "senderType"))
                    ? (ApiClient.s(m, "senderLabel").isEmpty()
                        ? "Admin team" : ApiClient.s(m, "senderLabel"))
                    : "You");
            if (!"You".equals(lastWho)) lastOtherWho = lastWho;
            added++;
        }
        if (added > 0) {
            if (state.emptyView != null) {
                screen.remove(state.emptyView);
                state.emptyView = null;
            }
            if (announceNew && !lastOtherWho.isEmpty()) {
                String message = "New message from " + lastOtherWho;
                if (liveArrival && act.isCurrent(screen)
                        && act.isForeground()) {
                    SentSound.playReceivedThenAnnounce(
                        act, screen, message);
                } else {
                    screen.announce(message);
                }
            }
        }
        return added;
    }
    private static void loadOlder(final MainActivity act, final Ui.Screen screen,
                                  String path, final boolean publicRoom) {
        final ChatState state = screenState.get(screen);
        if (state == null || !state.hasOlder || state.firstSeq < 0) return;
        state.olderBtn.setEnabled(false);
        ApiClient.get(act, path + "?before=" + state.firstSeq, true,
            new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    state.olderBtn.setEnabled(true);
                    if (!act.isCurrent(screen)) return;
                    JSONArray messages = ApiClient.arr(data, "messages");
                    int added = 0;
                    // Insert in order before the current first message.
                    for (int idx = 0; idx < messages.length(); idx++) {
                        JSONObject m = messages.optJSONObject(idx);
                        if (m == null) continue;
                        String id = ApiClient.s(m, "id");
                        if (!id.isEmpty() && state.seen.contains(id)) continue;
                        if (!id.isEmpty()) state.seen.add(id);
                        long seq = m.optLong("seq", 0);
                        if (seq < state.firstSeq) state.firstSeq = seq;
                        if (hiddenForMe(act, publicRoom, m)) continue;
                        View line = messageView(act, screen, m, publicRoom);
                        state.messageViews.add(line);
                        int at = state.firstMessageView == null
                            ? screen.root.indexOfChild(state.notice)
                            : screen.root.indexOfChild(state.firstMessageView);
                        screen.insertAt(at, line);
                        if (added == 0) state.firstMessageView = line;
                        added++;
                    }
                    state.hasOlder = ApiClient.b(data, "hasOlder")
                        && !(publicRoom
                            && state.firstSeq
                                <= ChatOptions.clearedPublicSeq(act)
                                    + 1);
                    state.olderBtn.setVisibility(
                        state.hasOlder ? View.VISIBLE : View.GONE);
                    screen.announce(added + " older messages loaded.");
                }
                public void onError(ApiClient.ApiException e) {
                    state.olderBtn.setEnabled(true);
                    screen.err(e.getMessage());
                }
            });
    }
    private static void setMuted(Ui.Screen screen, View notice,
                                 EditText compose, Button sendBtn) {
        notice.setVisibility(View.VISIBLE);
        compose.setEnabled(false);
        sendBtn.setEnabled(false);
    }

    // ---------- one-time optional location ask ----------
    /**
     * Asked once on first open after this update (native flag, so existing
     * users are asked once too). Allow = exact city recorded; Not now =
     * app continues normally with the approximate connection city. The
     * decision is remembered; Permission Centre in the tools can change it.
     */
    public static Ui.Screen locationAsk(final MainActivity act) {
        Ui.Screen screen = new Ui.Screen(act, "Location (optional)");
        screen.line("Location (optional): if you allow it once, we will know "
            + "which city our members join from. You can say no and the app "
            + "will work normally.");
        screen.line("مقام (اختیاری): اگر آپ ایک بار اجازت دیں تو ہمیں معلوم ہوگا "
            + "کہ ہمارے ممبر کس شہر سے شامل ہوتے ہیں۔ آپ انکار بھی کر سکتے ہیں، "
            + "ایپ معمول کے مطابق چلتی رہے گی۔");
        screen.hint("Only your city is saved, never your exact "
            + "address. You can change this later in Permission "
            + "Centre inside Tools. "
            + "\u0635\u0631\u0641 \u0622\u067e \u06a9\u0627 \u0634\u06c1\u0631 \u0645\u062d\u0641\u0648\u0638 \u06c1\u0648\u062a\u0627 \u06c1\u06d2\u060c \u0645\u06a9\u0645\u0644 \u067e\u062a\u06c1 \u06a9\u0628\u06be\u06cc \u0646\u06c1\u06cc\u06ba\u06d4 \u0628\u0639\u062f \u0645\u06cc\u06ba Tools \u06a9\u06d2 \u0627\u0646\u062f\u0631 Permission Centre \u0633\u06d2 \u0627\u0633\u06d2 \u0628\u062f\u0644 \u0633\u06a9\u062a\u06d2 \u06c1\u06cc\u06ba\u06d4");
        screen.placeStatus();
        screen.button("Allow location", new Ui.Action() {
            public void run() {
                act.requestPermissions(new String[]{
                    "android.permission.ACCESS_FINE_LOCATION",
                    "android.permission.ACCESS_COARSE_LOCATION"},
                    MainActivity.REQ_LOCATION);
            }
        });
        final Ui.Action decline = new Ui.Action() {
            public void run() {
                ApiClient.putPrefBool(act, "bcw_location_asked", true);
                ApiClient.putPref(act, "bcw_location_choice", "declined");
                act.continueBootAfterLocation();
                act.announceCurrent("No problem. The app will work "
                    + "normally. "
                    + "\u06a9\u0648\u0626\u06cc \u0628\u0627\u062a \u0646\u06c1\u06cc\u06ba\u06d4 \u0627\u06cc\u067e \u0645\u0639\u0645\u0648\u0644 \u06a9\u06d2 \u0645\u0637\u0627\u0628\u0642 \u0686\u0644\u06d2 \u06af\u06cc\u06d4");
            }
        };
        screen.button("Not now", decline);
        screen.onBack = new Runnable() {
            public void run() { decline.run(); }
        };
        return screen;
    }

    /** Android permission answer for the location ask. Never blocks. */
    public static void onLocationPermission(MainActivity act, boolean granted) {
        ApiClient.putPrefBool(act, "bcw_location_asked", true);
        if (!granted) {
            ApiClient.putPref(act, "bcw_location_choice", "declined");
            act.continueBootAfterLocation();
            act.announceCurrent("No problem. The app will work normally.");
            return;
        }
        ApiClient.putPref(act, "bcw_location_choice", "granted");
        act.locationFetchStarted();
        act.continueBootAfterLocation();
        act.announceCurrent("Thank you. Finding your city, please wait.");
        fetchLocation(act);
    }

    private static boolean hasLocationPermission(MainActivity act) {
        return act.checkSelfPermission("android.permission.ACCESS_FINE_LOCATION")
                == PackageManager.PERMISSION_GRANTED
            || act.checkSelfPermission("android.permission.ACCESS_COARSE_LOCATION")
                == PackageManager.PERMISSION_GRANTED;
    }

    /** Last known fix if fresh, else one single update (12s cap). */
    private static void fetchLocation(final MainActivity act) {
        if (!hasLocationPermission(act)) { act.locationSettled(""); return; }
        final LocationManager lm =
            (LocationManager) act.getSystemService(android.content.Context.LOCATION_SERVICE);
        if (lm == null) { act.locationSettled(""); return; }
        Location best = null;
        String[] providers = {LocationManager.GPS_PROVIDER,
            LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER};
        for (String provider : providers) {
            try {
                Location loc = lm.getLastKnownLocation(provider);
                if (loc != null && (best == null || loc.getTime() > best.getTime())) {
                    best = loc;
                }
            } catch (Exception ignored) {}
        }
        long ageMs = best == null ? Long.MAX_VALUE
            : System.currentTimeMillis() - best.getTime();
        if (best != null && ageMs < 30 * 60 * 1000L) {
            saveLocation(act, best);
            return;
        }
        final Location fallback = best;
        final boolean[] done = {false};
        final Handler handler = new Handler(Looper.getMainLooper());
        final LocationListener listener = new LocationListener() {
            public void onLocationChanged(Location location) {
                if (done[0]) return;
                done[0] = true;
                try { lm.removeUpdates(this); } catch (Exception ignored) {}
                saveLocation(act, location);
            }
            public void onStatusChanged(String p, int s, Bundle e) {}
            public void onProviderEnabled(String p) {}
            public void onProviderDisabled(String p) {}
        };
        boolean requested = false;
        for (String provider : providers) {
            try {
                if (lm.isProviderEnabled(provider)) {
                    lm.requestLocationUpdates(provider, 0, 0, listener);
                    requested = true;
                    break;
                }
            } catch (Exception ignored) {}
        }
        if (!requested) {
            if (fallback != null) saveLocation(act, fallback);
            else act.locationSettled("");
            return;
        }
        handler.postDelayed(new Runnable() {
            public void run() {
                if (done[0]) return;
                done[0] = true;
                try { lm.removeUpdates(listener); } catch (Exception ignored) {}
                if (fallback != null) saveLocation(act, fallback);
                else act.locationSettled("");
            }
        }, 12000);
    }

    /** Round to 2dp (city level), reverse-geocode city, send to backend. */
    private static void saveLocation(final MainActivity act, Location location) {
        final double lat = Math.round(location.getLatitude() * 100.0) / 100.0;
        final double lng = Math.round(location.getLongitude() * 100.0) / 100.0;
        ApiClient.putPref(act, "bcw_gps_lat", String.valueOf(lat));
        ApiClient.putPref(act, "bcw_gps_lng", String.valueOf(lng));
        new Thread(new Runnable() {
            public void run() {
                String city = "";
                try {
                    Geocoder geocoder = new Geocoder(act, Locale.ENGLISH);
                    List<Address> addresses = geocoder.getFromLocation(lat, lng, 1);
                    if (addresses != null && !addresses.isEmpty()) {
                        Address a = addresses.get(0);
                        city = firstNonEmpty(a.getLocality(), a.getSubAdminArea(),
                            a.getAdminArea());
                    }
                } catch (Exception ignored) { /* city stays empty; coords kept */ }
                if (!city.isEmpty()) ApiClient.putPref(act, "bcw_gps_city", city);
                final String finalCity = city;
                // If logged in, save GPS city on the account too. The visit
                // record (sent by MainActivity) carries the same fields.
                if (!ApiClient.token(act).isEmpty()) {
                    try {
                        JSONObject payload = ApiClient.body(
                            "gpsCity", finalCity, "gpsLat", lat, "gpsLng", lng);
                        ApiClient.request(act, "POST", "/api/me/city", payload, true);
                    } catch (Exception ignored) {}
                }
                act.runOnUiThread(new Runnable() {
                    public void run() { act.locationSettled(finalCity); }
                });
            }
        }, "bcw-location").start();
    }
    private static String firstNonEmpty(String... values) {
        for (String v : values) if (v != null && !v.isEmpty()) return v;
        return "";
    }
    /**
     * Home Latest videos, one holder for the whole section.
     *
     * Faults this guards (owner report: swipe stuck after
     * Settings, videos missing):
     * - The old loading placeholder was not a swipe stop and
     *   an empty server answer removed it before the direct
     *   YouTube fetch even started, so below the heading
     *   there was nothing to swipe to for seconds, or for
     *   good when that fetch failed. Every state here --
     *   loading, offline, failed, videos -- is a real swipe
     *   stop pinned right after the heading, and the failed
     *   states carry Try again plus the channel button, so
     *   the section never dead-ends.
     * - Cached and fresh answers both repainted the box even
     *   when the videos were identical (the server "source"
     *   field alone made the copy look changed), destroying
     *   the very button TalkBack focus was on. Rows are now
     *   painted only when the video ids actually change,
     *   and a real change restores focus to the same video.
     * - An empty or failed refresh never wipes videos that
     *   are already showing, and the direct feed is tried
     *   once per load, on an empty answer AND on a server
     *   error (before, an error never tried it).
     */
    private static final class HomeVideos {
        private final MainActivity act;
        private final Ui.Screen screen;
        private final View heading;
        private final android.widget.LinearLayout box;
        private String painted = "";
        private boolean hasVideos;
        private boolean directStarted;
        private int generation;

        HomeVideos(MainActivity act, Ui.Screen screen,
                View heading,
                android.widget.LinearLayout box) {
            this.act = act;
            this.screen = screen;
            this.heading = heading;
            this.box = box;
        }

        void load() {
            final int gen = ++generation;
            directStarted = false;
            if (!hasVideos) {
                paintMessage(Lang.t(act, "videosLoading"),
                    false);
            }
            ApiClient.get(act, "/api/videos", false,
                    new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    if (gen != generation
                            || !act.isCurrent(screen)) return;
                    JSONArray videos =
                        ApiClient.arr(data, "videos");
                    if (videos.length() == 0) {
                        videos = ApiClient.arr(data, "items");
                    }
                    java.util.List<String[]> rows =
                        new java.util.ArrayList<String[]>();
                    int limit = Math.min(
                        InterfaceConfig.latestVideosCount(act),
                        videos.length());
                    for (int idx = 0; idx < limit; idx++) {
                        JSONObject v = videos.optJSONObject(idx);
                        if (v == null) continue;
                        String title = ApiClient.s(v, "title");
                        if (title.isEmpty()) title = "Video";
                        String published = ApiClient.fmtDate(
                            ApiClient.s(v, "publishedAt"));
                        String label = published.isEmpty()
                            ? title
                            : title + ", " + published;
                        String id = ApiClient.s(v, "id");
                        if (id.isEmpty()) {
                            id = ApiClient.s(v, "videoId");
                        }
                        String url = ApiClient.s(v, "url");
                        if (url.isEmpty()) {
                            url = id.isEmpty()
                                ? CHANNEL_URL + "/videos"
                                : "https://www.youtube.com"
                                    + "/watch?v=" + id;
                        }
                        rows.add(new String[] {
                            id.isEmpty() ? url : id,
                            label, url});
                    }
                    if (rows.isEmpty()) {
                        // YouTube can block the server fetch;
                        // the phone reads the public RSS feed
                        // directly. Videos already showing
                        // stay showing meanwhile.
                        fetchDirect(gen);
                        return;
                    }
                    paintRows(rows);
                }
                public void onError(
                        ApiClient.ApiException e) {
                    if (gen != generation
                            || !act.isCurrent(screen)
                            || hasVideos) return;
                    if (e.status == 0) {
                        paintMessage(
                            Lang.t(act, "videosOffline"),
                            true);
                    } else {
                        fetchDirect(gen);
                    }
                }
            });
        }

        /** The stop TalkBack focus is on inside the box, or
         *  null when focus is elsewhere on Home (a repaint
         *  must never steal it from there). */
        private View focusedInBox() {
            View focused = screen.accessibilityFocusedStop();
            View v = focused;
            while (v != null) {
                if (v == box) return focused;
                android.view.ViewParent parent = v.getParent();
                v = parent instanceof View ? (View) parent
                    : null;
            }
            return null;
        }

        private android.widget.LinearLayout.LayoutParams
                rowParams() {
            android.widget.LinearLayout.LayoutParams p =
                new android.widget.LinearLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams
                        .MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams
                        .WRAP_CONTENT);
            p.topMargin = Ui.dp(act, 10);
            return p;
        }

        private void paintRows(
                java.util.List<String[]> rows) {
            StringBuilder sig = new StringBuilder("videos");
            for (String[] row : rows) {
                sig.append('\n').append(row[0]);
            }
            if (sig.toString().equals(painted)) {
                hasVideos = true;
                return;
            }
            View focused = focusedInBox();
            String focusedKey = focused == null ? ""
                : Ui.stableKeyOf(focused);
            painted = sig.toString();
            hasVideos = true;
            box.removeAllViews();
            View prev = heading;
            View restore = null;
            for (String[] row : rows) {
                final String videoUrl = row[2];
                Button btn = Ui.makeButton(act, row[1], 0,
                    new Ui.Action() {
                    public void run() {
                        openExternal(act, videoUrl);
                    }
                });
                Ui.setStableKey(btn, "home-video:" + row[0]);
                box.addView(btn, rowParams());
                Ui.traversalAfter(btn, prev);
                prev = btn;
                if (focused != null && restore == null
                        && ("home-video:" + row[0])
                            .equals(focusedKey)) {
                    restore = btn;
                }
            }
            if (focused != null && box.getChildCount() > 0) {
                Ui.focusForAccessibility(restore != null
                    ? restore : box.getChildAt(0), 0);
            }
        }

        private void paintMessage(String text,
                boolean withActions) {
            String sig = "message:" + text + ":"
                + withActions;
            if (sig.equals(painted)) return;
            View focused = focusedInBox();
            painted = sig;
            hasVideos = false;
            box.removeAllViews();
            TextView line = Ui.lineText(act, text);
            box.addView(line, rowParams());
            Ui.traversalAfter(line, heading);
            View prev = line;
            if (withActions) {
                Button retry = Ui.makeButton(act,
                    Lang.t(act, "videosRetry"), 0,
                    new Ui.Action() {
                    public void run() { load(); }
                });
                box.addView(retry, rowParams());
                Ui.traversalAfter(retry, prev);
                prev = retry;
                Button channel = Ui.makeButton(act,
                    "Open Blind Communication World "
                        + "on YouTube", 0,
                    new Ui.Action() {
                    public void run() {
                        openExternal(act,
                            CHANNEL_URL + "/videos");
                    }
                });
                box.addView(channel, rowParams());
                Ui.traversalAfter(channel, prev);
            }
            if (focused != null && box.getChildCount() > 0) {
                Ui.focusForAccessibility(
                    box.getChildAt(0), 0);
            }
        }

        private void fetchDirect(final int gen) {
            if (directStarted || hasVideos) return;
            directStarted = true;
            new Thread(new Runnable() { public void run() {
                final java.util.List<String[]> rows =
                    new java.util.ArrayList<String[]>();
                try {
                    java.net.HttpURLConnection c =
                        (java.net.HttpURLConnection)
                        new java.net.URL(
                            "https://www.youtube.com/feeds/"
                                + "videos.xml?channel_id="
                                + "UCn70z4sRIpJiGURwGftUzyA")
                            .openConnection();
                    c.setConnectTimeout(10000);
                    c.setReadTimeout(10000);
                    c.setRequestProperty("User-Agent",
                        "Mozilla/5.0 (Linux; Android 13)");
                    java.io.BufferedReader r =
                        new java.io.BufferedReader(
                            new java.io.InputStreamReader(
                                c.getInputStream(), "UTF-8"));
                    StringBuilder sb = new StringBuilder();
                    String ln;
                    while ((ln = r.readLine()) != null) {
                        sb.append(ln);
                    }
                    r.close();
                    java.util.regex.Matcher m =
                        java.util.regex.Pattern.compile(
                            "<entry>(.*?)</entry>",
                            java.util.regex.Pattern.DOTALL)
                        .matcher(sb.toString());
                    while (m.find() && rows.size()
                            < InterfaceConfig
                                .latestVideosCount(act)) {
                        String e = m.group(1);
                        String title = tag(e, "title");
                        String id = tag(e, "yt:videoId");
                        String pub = tag(e, "published");
                        if (!title.isEmpty()
                                && !id.isEmpty()) {
                            String published =
                                ApiClient.fmtDate(pub);
                            String label =
                                published.isEmpty()
                                    ? unesc(title)
                                    : unesc(title) + ", "
                                        + published;
                            rows.add(new String[] {id, label,
                                "https://www.youtube.com"
                                    + "/watch?v=" + id});
                        }
                    }
                } catch (Exception ignored) { }
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (gen != generation
                                || !act.isCurrent(screen)
                                || hasVideos) return;
                        if (rows.isEmpty()) {
                            paintMessage(Lang.t(act,
                                "videosLoadFail"), true);
                        } else {
                            paintRows(rows);
                        }
                    }
                });
            }}).start();
        }
    }

    private static String tag(String xml, String name) {
        java.util.regex.Matcher m = java.util.regex.Pattern
            .compile("<" + name + ">(.*?)</" + name + ">",
                java.util.regex.Pattern.DOTALL).matcher(xml);
        return m.find() ? m.group(1).trim() : "";
    }

    private static String unesc(String s) {
        return s.replace("&amp;", "&").replace("&lt;", "<")
            .replace("&gt;", ">").replace("&quot;", "\"")
            .replace("&#39;", "'");
    }

}
