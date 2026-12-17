package __PACKAGE__;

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
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import java.util.HashSet;
import java.util.List;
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
        ApiClient.putPref(act, "bcw_user_name", ApiClient.s(user, "name"));
        ApiClient.putPref(act, "bcw_user_email", email);
        ApiClient.putPref(act, "bcw_user_city", ApiClient.s(user, "userCity"));
        String gender = ApiClient.s(user, "gender")
            .trim().toLowerCase(Locale.ENGLISH);
        if (!genderLabel(gender).isEmpty()) {
            ApiClient.putPref(act, "bcw_user_gender", gender);
        }
        // Empty server gender keeps the locally synced pref (the pref
        // is the source once POST /api/me/gender has succeeded).
    }

    // ---------- gender (register, one-time gate, account) ----------
    static final String[][] GENDERS = {
        {"male", "Male, \u0645\u0631\u062f"},
        {"female", "Female, \u0639\u0648\u0631\u062a"},
        {"other", "Other, \u062f\u06cc\u06af\u0631"},
    };
    /** "Male, مرد" etc, or "" for empty/unknown. */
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
            btns[i].setText(GENDERS[i][1]
                + (GENDERS[i][0].equals(selected) ? ", selected" : ""));
        }
    }
    /** Three buttons, one swipe each; tapping selects, the selected
     *  label gains ", selected" and is announced. */
    private static Button[] addGenderButtons(final Ui.Screen screen,
                                             final String[] selected,
                                             final GenderPick pick) {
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
        }
        paintGenderButtons(btns, selected[0]);
        return btns;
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
        final Ui.Screen screen = new Ui.Screen(act, "Gender / \u062c\u0646\u0633");
        screen.line("Please select your gender. This is asked only once. "
            + "\u0628\u0631\u0627\u06c1 \u06a9\u0631\u0645 \u0627\u067e\u0646\u06cc "
            + "\u062c\u0646\u0633 \u0645\u0646\u062a\u062e\u0628 \u06a9\u0631\u06cc\u06ba\u06d4 "
            + "\u06cc\u06c1 \u0635\u0631\u0641 \u0627\u06cc\u06a9 \u0628\u0627\u0631 "
            + "\u067e\u0648\u0686\u06be\u0627 \u062c\u0627\u062a\u0627 \u06c1\u06d2\u06d4");
        screen.placeStatus();
        final String[] selected = {""};
        final Button[][] holder = new Button[1][];
        holder[0] = addGenderButtons(screen, selected, new GenderPick() {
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
                        }
                    });
            }
        });
        screen.onBack = new Runnable() {
            public void run() {
                screen.err("Please select your gender first. "
                    + "\u0628\u0631\u0627\u06c1 \u06a9\u0631\u0645 \u067e\u06c1\u0644\u06d2 "
                    + "\u0627\u067e\u0646\u06cc \u062c\u0646\u0633 "
                    + "\u0645\u0646\u062a\u062e\u0628 \u06a9\u0631\u06cc\u06ba\u06d4");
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
        } else if (status.equals("blocked")) {
            ApiClient.setToken(act, "");
                ApiClient.putPref(act, "bcw_user_status", "");
            act.navReset(new Ui.Factory() {
                public Ui.Screen create() { return login(act); }
            });
            act.announceCurrent(
                "Your account is blocked. Please contact Blind Communication World.");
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
        final Ui.Screen screen = new Ui.Screen(act, "BCW Tools Pro");
        screen.line("Loading, please wait");
        ApiClient.get(act, "/api/me", true, new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                if (act.isCurrent(screen)) routeAfterAuth(act, data);
            }
            public void onError(ApiClient.ApiException e) {
                if (!act.isCurrent(screen)) return;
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

    // ---------- login / register / verify / waiting / forgot ----------
    public static Ui.Screen login(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "Log in");
        screen.hint("Log in with your email or WhatsApp number and your password.");
        final EditText identifier = screen.field(
            "Email or WhatsApp number", Ui.INPUT_EMAIL);
        final EditText password = screen.field("Password", Ui.INPUT_PASSWORD);
        screen.placeStatus();
        final Button[] loginBtn = new Button[1];
        loginBtn[0] = screen.button("Log in", new Ui.Action() {
            public void run() {
                final String id = identifier.getText().toString().trim();
                String pass = password.getText().toString();
                if (id.isEmpty() || pass.isEmpty()) {
                    screen.err("Email or WhatsApp number. Password.");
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
        screen.button("Forgot password", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() { return forgot(act); }
                });
            }
        });
        screen.button("No account yet? Register", new Ui.Action() {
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
                public void onOk(JSONObject data) { routeAfterAuth(act, data); }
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
        final Ui.Screen screen = new Ui.Screen(act, "Register");
        final EditText name = screen.field("Full name", Ui.INPUT_TEXT);
        final EditText email = screen.field("Email", Ui.INPUT_EMAIL,
            "Use a Gmail address ending in @gmail.com. "
                + "\u0635\u0631\u0641 Gmail \u0627\u06cc\u0688\u0631\u06cc\u0633 "
                + "\u0627\u0633\u062a\u0639\u0645\u0627\u0644 \u06a9\u0631\u06cc\u06ba\u06d4");
        final String[] dial = dialFor(detectCountryIso(act));
        final String whatsappExample = "+" + dial[0] + " " + dial[1];
        final EditText whatsapp = screen.field(
            "WhatsApp number", Ui.INPUT_PHONE,
            "Write full number with country code, for example "
                + whatsappExample);
        whatsapp.setText("+" + dial[0]);
        whatsapp.setSelection(whatsapp.getText().length());
        screen.subheading("Gender / \u062c\u0646\u0633");
        final String[] selectedGender = {""};
        addGenderButtons(screen, selectedGender, null);
        // Full-name change request: admin must approve before it changes.
        final android.widget.TextView nameStatus =
            Ui.lineText(act, "Name change: checking, please wait");
        screen.add(nameStatus);
        final EditText newName = screen.field("New full name", Ui.INPUT_TEXT,
            "Your name changes only after the admin approves your request.");
        screen.placeStatus();
        final Button[] nameBtn = new Button[1];
        nameBtn[0] = screen.button("Send name change request", new Ui.Action() {
            public void run() {
                final String value = newName.getText().toString().trim();
                if (value.length() < 2) {
                    screen.err("Write your new full name first.");
                    return;
                }
                screen.busy(nameBtn[0], true);
                ApiClient.post(act, "/api/me/name-change",
                    ApiClient.body("newName", value), new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            screen.busy(nameBtn[0], false);
                            nameStatus.setText("Name change request: pending. "
                                + "Waiting for admin approval to become "
                                + value + ".");
                            screen.ok(ApiClient.s(data, "message"));
                        }
                        public void onError(ApiClient.ApiException e) {
                            screen.busy(nameBtn[0], false);
                            screen.err(e.getMessage());
                        }
                    });
            }
        });
        ApiClient.get(act, "/api/me/name-change", true, new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                if (!act.isCurrent(screen)) return;
                JSONObject req = ApiClient.obj(data, "request");
                String status = ApiClient.s(req, "status");
                if (status.isEmpty()) {
                    nameStatus.setText("Name change: no request sent.");
                } else if (status.equals("pending")) {
                    nameStatus.setText("Name change request: pending. "
                        + "Waiting for admin approval to become "
                        + ApiClient.s(req, "newName") + ".");
                } else if (status.equals("approved")) {
                    nameStatus.setText("Name change request: approved. "
                        + "Your name is now " + ApiClient.s(data, "currentName")
                        + ".");
                    ApiClient.putPref(act, "bcw_user_name",
                        ApiClient.s(data, "currentName"));
                } else {
                    nameStatus.setText("Name change request: rejected. "
                        + "Your name stays " + ApiClient.s(data, "currentName")
                        + ". You can send a new request.");
                }
            }
            public void onError(ApiClient.ApiException e) {
                if (act.isCurrent(screen)) {
                    nameStatus.setText(e.status == 0
                        ? "Name change: needs internet to check. "
                            + "You are offline now."
                        : "Name change: could not check now.");
                }
            }
        });
        final EditText city = screen.field("Your city (optional)", Ui.INPUT_TEXT);
        final EditText password = screen.field("Password", Ui.INPUT_PASSWORD,
            "Password must be at least 8 characters long.");
        final EditText password2 = screen.field(
            "Repeat password", Ui.INPUT_PASSWORD);
        screen.placeStatus();
        final Button[] btn = new Button[1];
        btn[0] = screen.button("Create account", new Ui.Action() {
            public void run() {
                String n = name.getText().toString().trim();
                final String em = email.getText().toString().trim();
                String wa = whatsapp.getText().toString().trim();
                String pass = password.getText().toString();
                if (n.isEmpty() || em.isEmpty() || wa.isEmpty() || pass.isEmpty()) {
                    screen.err("Full name. Email. WhatsApp number. Password.");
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
                    screen.err("Password must be at least 8 characters long. "
                        + "Please make it longer.");
                    password.requestFocus();
                    return;
                }
                if (!pass.equals(password2.getText().toString())) {
                    screen.err("The two passwords do not match. Please type them again.");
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
        screen.button("Already have an account? Log in", new Ui.Action() {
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
        final Ui.Screen screen = new Ui.Screen(act, "Enter verification code");
        screen.line("We sent a code to your email. Enter the code, then tap Verify.");
        final EditText code = screen.field("Verification code", Ui.INPUT_NUMBER);
        screen.placeStatus();
        if (initialMessage != null && !initialMessage.isEmpty()) {
            screen.err(initialMessage);
        }
        final Button[] verifyBtn = new Button[1];
        verifyBtn[0] = screen.button("Verify", new Ui.Action() {
            public void run() {
                String value = code.getText().toString().trim();
                if (value.isEmpty()) {
                    screen.err("Verification code");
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
        resendBtn[0] = screen.button("Send a new code", new Ui.Action() {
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
                            ? "A new 6-digit code was sent to your email." : msg);
                    }
                    public void onError(ApiClient.ApiException e) {
                        screen.busy(resendBtn[0], false);
                        screen.err(e.getMessage());
                    }
                });
            }
        });
        screen.button("Back to log in", new Ui.Action() {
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
        final Ui.Screen screen = new Ui.Screen(act, "Waiting for approval");
        screen.line("Your email is verified. Your account is waiting for approval. "
            + "This page checks automatically and will open the app as soon as "
            + "you are approved.");
        screen.placeStatus();
        final Handler handler = new Handler(Looper.getMainLooper());
        final boolean[] stopped = {false};
        final Runnable[] poll = new Runnable[1];
        final Ui.Action check = new Ui.Action() {
            public void run() { checkApproval(act, screen, stopped, false); }
        };
        poll[0] = new Runnable() {
            public void run() {
                if (stopped[0]) return;
                checkApproval(act, screen, stopped, true);
                handler.postDelayed(poll[0], 5000);
            }
        };
        screen.button("Check again", new Ui.Action() {
            public void run() {
                screen.info("Checking approval, please wait");
                check.run();
            }
        });
        screen.button("Log out", new Ui.Action() {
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
                    screen.announce("Approved. Opening BCW Tools Pro.");
                    routeAfterAuth(act, data);
                } else if (status.equals("blocked")) {
                    screen.err("Your account is blocked. "
                        + "Please contact Blind Communication World.");
                } else if (!silent) {
                    screen.info("Waiting for approval");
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
        final Ui.Screen screen = new Ui.Screen(act, "Forgot password");
        screen.line("Enter your email. We will send a code to set a new password.");
        final EditText email = screen.field("Email", Ui.INPUT_EMAIL);
        screen.placeStatus();
        final Button[] btn = new Button[1];
        btn[0] = screen.button("Send reset code", new Ui.Action() {
            public void run() {
                final String em = email.getText().toString().trim();
                if (em.isEmpty()) { screen.err("Email"); return; }
                ApiClient.putPref(act, "bcw_pending_email", em);
                screen.busy(btn[0], true);
                screen.info("Sending reset code, please wait");
                ApiClient.postNoAuth(act, "/api/auth/forgot",
                    ApiClient.body("email", em), new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            act.navShow(new Ui.Factory() {
                                public Ui.Screen create() { return reset(act); }
                            });
                        }
                        public void onError(ApiClient.ApiException e) {
                            screen.busy(btn[0], false);
                            screen.err(e.getMessage());
                        }
                    });
            }
        });
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }

    public static Ui.Screen reset(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "Set a new password");
        screen.line("Enter the code from your email and your new password.");
        final EditText code = screen.field("Verification code", Ui.INPUT_NUMBER);
        final EditText password = screen.field("New password", Ui.INPUT_PASSWORD,
            "Password must be at least 8 characters long.");
        final EditText password2 = screen.field("Repeat new password", Ui.INPUT_PASSWORD);
        screen.placeStatus();
        final Button[] btn = new Button[1];
        btn[0] = screen.button("Set new password", new Ui.Action() {
            public void run() {
                String value = code.getText().toString().trim();
                String pass = password.getText().toString();
                if (value.isEmpty() || pass.isEmpty()) {
                    screen.err("Verification code. New password.");
                    return;
                }
                if (pass.length() < 8) {
                    screen.err("Password must be at least 8 characters long. "
                        + "Please make it longer.");
                    return;
                }
                if (!pass.equals(password2.getText().toString())) {
                    screen.err("The two passwords do not match. Please type them again.");
                    return;
                }
                screen.busy(btn[0], true);
                screen.info("Setting new password, please wait");
                JSONObject payload = ApiClient.body(
                    "email", ApiClient.pref(act, "bcw_pending_email"),
                    "code", value, "password", pass);
                ApiClient.postNoAuth(act, "/api/auth/reset", payload,
                    new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            screen.announce("Password changed. "
                                + "Please log in with your new password.");
                            act.navReset(new Ui.Factory() {
                                public Ui.Screen create() { return login(act); }
                            });
                        }
                        public void onError(ApiClient.ApiException e) {
                            screen.busy(btn[0], false);
                            screen.err(e.getMessage());
                        }
                    });
            }
        });
        final Button[] resendBtn = new Button[1];
        resendBtn[0] = screen.button("Send a new code", new Ui.Action() {
            public void run() {
                screen.busy(resendBtn[0], true);
                ApiClient.postNoAuth(act, "/api/auth/forgot",
                    ApiClient.body("email", ApiClient.pref(act, "bcw_pending_email")),
                    new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            screen.busy(resendBtn[0], false);
                            screen.ok("A new reset code was sent to your email.");
                        }
                        public void onError(ApiClient.ApiException e) {
                            screen.busy(resendBtn[0], false);
                            screen.err(e.getMessage());
                        }
                    });
            }
        });
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }

    // ---------- home ----------
    public static Ui.Screen home(final MainActivity act) {
        return home(act, false);
    }
    static Ui.Screen home(final MainActivity act, boolean offline) {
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
        String announcement = ApiClient.pref(act, "bcw_announcement");
        if (!announcement.isEmpty()) {
            screen.subheading("Announcement");
            screen.line(announcement);
        }
        screen.subheading("Chat");
        final Button chatBtn = screen.button("Chat", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() { return chatHub(act); }
                });
            }
        });
        final Ui.Action refreshChat = new Ui.Action() {
            public void run() {
                ApiClient.get(act, "/api/chat/summary", true,
                    new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            int n = ApiClient.i(data, "unreadAdminReplies");
                            if (act.isCurrent(screen)) {
                                chatBtn.setText(n > 0
                                    ? "Chat, " + n + " unread" : "Chat");
                            }
                        }
                        public void onError(ApiClient.ApiException e) {
                            /* plain label offline */
                        }
                    });
            }
        };
        refreshChat.run();
        screen.onResume = new Runnable() {
            public void run() { refreshChat.run(); }
        };

        int toolCount = NativeTools.toolCount(act);
        screen.subheading("Tools, " + toolCount + " tools");
        screen.button("Tools, " + toolCount
                + " tools. Opens the tools categories.", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() { return NativeTools.list(act); }
                });
            }
        });
        screen.hint("Document Reader, notepad, calculator, voice recorder, "
            + "file manager, audio and video editors, and more.");

        screen.subheading("Join Blind Communication World");
        screen.line("YouTube channel: Blind Communication World, "
            + "@blindcommunicationworld");
        screen.button("Open YouTube channel, Blind Communication World",
            new Ui.Action() {
            public void run() { openExternal(act, CHANNEL_URL); }
        });
        screen.button("Subscribe to Blind Communication World on YouTube",
            new Ui.Action() {
            public void run() { openExternal(act, CHANNEL_URL + "?sub_confirmation=1"); }
        });
        screen.button("Join WhatsApp Channel, Blind Communication World",
            new Ui.Action() {
            public void run() {
                openExternal(act,
                    "https://whatsapp.com/channel/0029VaC4LCD4dTnG7AWQlS2a");
            }
        });
        screen.button("Join WhatsApp Community, Blind Communication World",
            new Ui.Action() {
            public void run() {
                openExternal(act,
                    "https://chat.whatsapp.com/GdiPEZUJaSeK3O4hQbQaeU");
            }
        });
        screen.hint("Facebook group, mailing list and Google Groups "
            + "links will be added here in a later update.");

        // Community sections: shown by default; a section's button is
        // hidden only when the public settings say its mode is hidden.
        final android.widget.LinearLayout communityBox =
            new android.widget.LinearLayout(act);
        communityBox.setOrientation(android.widget.LinearLayout.VERTICAL);
        screen.add(communityBox);
        final android.widget.TextView communityHeading =
            Ui.headingText(act, "Community groups and channels", 20);
        communityBox.addView(communityHeading);
        final Button whatsappGroupsBtn = screen.buttonIn(communityBox,
            "Public WhatsApp Groups", 0, new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return community(act, "whatsapp_group");
                        }
                    });
                }
            });
        final Button youtubeChannelsBtn = screen.buttonIn(communityBox,
            "YouTube Channels", 0, new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return community(act, "youtube_channel");
                        }
                    });
                }
            });
        final Ui.Action refreshCommunity = new Ui.Action() {
            public void run() {
                ApiClient.get(act, "/api/settings", false,
                    new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            if (!act.isCurrent(screen)) return;
                            JSONObject source = data;
                            if (!source.has("communityWhatsappMode")
                                    && !source.has("communityYoutubeMode")) {
                                JSONObject nested =
                                    ApiClient.obj(data, "settings");
                                if (nested.has("communityWhatsappMode")
                                        || nested.has("communityYoutubeMode")) {
                                    source = nested;
                                }
                            }
                            boolean hideWhatsapp = "hidden".equals(
                                ApiClient.s(source, "communityWhatsappMode"));
                            boolean hideYoutube = "hidden".equals(
                                ApiClient.s(source, "communityYoutubeMode"));
                            whatsappGroupsBtn.setVisibility(hideWhatsapp
                                ? View.GONE : View.VISIBLE);
                            youtubeChannelsBtn.setVisibility(hideYoutube
                                ? View.GONE : View.VISIBLE);
                            communityHeading.setVisibility(
                                hideWhatsapp && hideYoutube
                                    ? View.GONE : View.VISIBLE);
                        }
                        public void onError(ApiClient.ApiException e) {
                            /* default: both buttons stay shown */
                        }
                    });
            }
        };
        refreshCommunity.run();
        final Runnable previousOnResume = screen.onResume;
        screen.onResume = new Runnable() {
            public void run() {
                if (previousOnResume != null) previousOnResume.run();
                refreshCommunity.run();
            }
        };

        screen.subheading("Latest videos");
        final android.widget.LinearLayout videosBox =
            new android.widget.LinearLayout(act);
        videosBox.setOrientation(android.widget.LinearLayout.VERTICAL);
        screen.add(videosBox);
        final android.widget.TextView loading =
            Ui.lineText(act, "Loading, please wait");
        videosBox.addView(loading);
        ApiClient.get(act, "/api/videos", false, new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                if (!act.isCurrent(screen)) return;
                videosBox.removeAllViews();
                JSONArray videos = ApiClient.arr(data, "videos");
                if (videos.length() == 0) videos = ApiClient.arr(data, "items");
                if (videos.length() == 0) {
                    addVideoFallback(act, screen, videosBox);
                    return;
                }
                for (int idx = 0; idx < Math.min(10, videos.length()); idx++) {
                    JSONObject v = videos.optJSONObject(idx);
                    if (v == null) continue;
                    String title = ApiClient.s(v, "title");
                    if (title.isEmpty()) title = "Video";
                    String published = ApiClient.fmtDate(ApiClient.s(v, "publishedAt"));
                    String label = published.isEmpty() ? title : title + ", " + published;
                    String url = ApiClient.s(v, "url");
                    if (url.isEmpty()) {
                        String id = ApiClient.s(v, "id");
                        url = id.isEmpty() ? CHANNEL_URL + "/videos"
                            : "https://www.youtube.com/watch?v=" + id;
                    }
                    final String videoUrl = url;
                    Button btn = new Button(act);
                    btn.setText(label);
                    btn.setAllCaps(false);
                    btn.setTextSize(17);
                    btn.setGravity(android.view.Gravity.START
                        | android.view.Gravity.CENTER_VERTICAL);
                    btn.setMinHeight(Math.round(56
                        * act.getResources().getDisplayMetrics().density));
                    btn.setSoundEffectsEnabled(true);
                    btn.setOnClickListener(new View.OnClickListener() {
                        public void onClick(final View view) {
                            Ui.activate(view, new Ui.Action() {
                                public void run() {
                                    openExternal(act, videoUrl);
                                }
                            });
                        }
                    });
                    android.widget.LinearLayout.LayoutParams p =
                        new android.widget.LinearLayout.LayoutParams(
                            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                            android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
                    p.topMargin = Math.round(10
                        * act.getResources().getDisplayMetrics().density);
                    videosBox.addView(btn, p);
                }
            }
            public void onError(ApiClient.ApiException e) {
                if (!act.isCurrent(screen)) return;
                videosBox.removeAllViews();
                if (e.status == 0) {
                    videosBox.addView(Ui.lineText(act,
                        "Latest videos need internet. You are offline "
                        + "now; videos will load when you are back online."));
                }
                addVideoFallback(act, screen, videosBox);
            }
        });

        screen.subheading("Account");
        screen.line("Version " + ApiClient.installedVersionName(act));
        screen.button(Changelog.BUTTON_LABEL, new Ui.Action() {
            public void run() { Changelog.open(act); }
        });
        String name = ApiClient.pref(act, "bcw_user_name");
        String email = ApiClient.pref(act, "bcw_user_email");
        if (!name.isEmpty() || !email.isEmpty()) {
            screen.line("Logged in as: " + name
                + (email.isEmpty() ? "" : ", " + email));
        }
        screen.subheading("Gender / \u062c\u0646\u0633");
        final String[] homeGender = {
            genderLabel(ApiClient.pref(act, "bcw_user_gender")).isEmpty()
                ? "" : ApiClient.pref(act, "bcw_user_gender")};
        final android.widget.TextView genderLine = Ui.lineText(act,
            homeGender[0].isEmpty() ? "Gender: not set"
                : "Gender: " + genderLabel(homeGender[0]));
        screen.add(genderLine);
        final Button[][] genderBtns = new Button[1][];
        genderBtns[0] = addGenderButtons(screen, homeGender,
            new GenderPick() {
                public void pick(final String value) {
                    final String previous =
                        ApiClient.pref(act, "bcw_user_gender");
                    for (Button b : genderBtns[0]) b.setEnabled(false);
                    ApiClient.post(act, "/api/me/gender",
                        ApiClient.body("gender", value),
                        new ApiClient.Callback() {
                            public void onOk(JSONObject data) {
                                for (Button b : genderBtns[0]) {
                                    b.setEnabled(true);
                                }
                                ApiClient.putPref(act, "bcw_user_gender",
                                    value);
                                genderLine.setText("Gender: "
                                    + genderLabel(value));
                                screen.ok("Gender saved: "
                                    + genderLabel(value) + ". "
                                    + "\u062c\u0646\u0633 \u0645\u062d\u0641\u0648\u0638 "
                                    + "\u06c1\u0648 \u06af\u0626\u06cc \u06c1\u06d2\u06d4");
                            }
                            public void onError(ApiClient.ApiException e) {
                                for (Button b : genderBtns[0]) {
                                    b.setEnabled(true);
                                }
                                homeGender[0] = previous;
                                paintGenderButtons(genderBtns[0],
                                    homeGender[0]);
                                screen.err(e.getMessage());
                            }
                        });
                }
            });
        // Full-name change request: admin must approve before it changes.
        final android.widget.TextView nameStatus =
            Ui.lineText(act, "Name change: checking, please wait");
        screen.add(nameStatus);
        final android.widget.TextView approvalNotice =
            Ui.lineText(act, APPROVAL_BLOCKED_NOTICE);
        approvalNotice.setVisibility(View.GONE);
        screen.add(approvalNotice);
        final EditText newName = screen.field("New full name", Ui.INPUT_TEXT,
            "Your name changes only after the admin approves your request.");
        screen.placeStatus();
        final Button[] nameBtn = new Button[1];
        nameBtn[0] = screen.button("Send name change request", new Ui.Action() {
            public void run() {
                final String value = newName.getText().toString().trim();
                if (value.length() < 2) {
                    screen.err("Write your new full name first.");
                    return;
                }
                screen.busy(nameBtn[0], true);
                ApiClient.post(act, "/api/me/name-change",
                    ApiClient.body("newName", value), new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            screen.busy(nameBtn[0], false);
                            nameStatus.setText("Name change request: pending. "
                                + "Waiting for admin approval to become "
                                + value + ".");
                            screen.ok(ApiClient.s(data, "message"));
                        }
                        public void onError(ApiClient.ApiException e) {
                            screen.busy(nameBtn[0], false);
                            if ("approval_blocked".equals(e.code)) {
                                approvalNotice.setVisibility(View.VISIBLE);
                                newName.setEnabled(false);
                                nameBtn[0].setEnabled(false);
                            }
                            screen.err(e.getMessage());
                        }
                    });
            }
        });
        ApiClient.get(act, "/api/me/name-change", true, new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                if (!act.isCurrent(screen)) return;
                if (ApiClient.b(data, "approvalBlocked")) {
                    approvalNotice.setVisibility(View.VISIBLE);
                    newName.setEnabled(false);
                    nameBtn[0].setEnabled(false);
                }
                JSONObject req = ApiClient.obj(data, "request");
                String status = ApiClient.s(req, "status");
                if (status.isEmpty()) {
                    nameStatus.setText("Name change: no request sent.");
                } else if (status.equals("pending")) {
                    nameStatus.setText("Name change request: pending. "
                        + "Waiting for admin approval to become "
                        + ApiClient.s(req, "newName") + ".");
                } else if (status.equals("approved")) {
                    nameStatus.setText("Name change request: approved. "
                        + "Your name is now " + ApiClient.s(data, "currentName")
                        + ".");
                    ApiClient.putPref(act, "bcw_user_name",
                        ApiClient.s(data, "currentName"));
                } else {
                    nameStatus.setText("Name change request: rejected. "
                        + "Your name stays " + ApiClient.s(data, "currentName")
                        + ". You can send a new request.");
                }
            }
            public void onError(ApiClient.ApiException e) {
                if (act.isCurrent(screen)) {
                    nameStatus.setText(e.status == 0
                        ? "Name change: needs internet to check. "
                            + "You are offline now."
                        : "Name change: could not check now.");
                }
            }
        });
        final EditText city = screen.field("Your city (optional)", Ui.INPUT_TEXT);
        city.setText(ApiClient.pref(act, "bcw_user_city"));
        screen.placeStatus();
        final Button[] saveBtn = new Button[1];
        saveBtn[0] = screen.button("Save city", new Ui.Action() {
            public void run() {
                final String value = city.getText().toString().trim();
                screen.busy(saveBtn[0], true);
                ApiClient.post(act, "/api/me/city",
                    ApiClient.body("city", value), new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            screen.busy(saveBtn[0], false);
                            ApiClient.putPref(act, "bcw_user_city", value);
                            screen.ok("City saved.");
                        }
                        public void onError(ApiClient.ApiException e) {
                            screen.busy(saveBtn[0], false);
                            screen.err(e.getMessage());
                        }
                    });
            }
        });
        screen.button("Log out", new Ui.Action() {
            public void run() {
                ApiClient.setToken(act, "");
                ApiClient.putPref(act, "bcw_user_status", "");
                ApiClient.putPref(act, "bcw_user_gender", "");
                act.navReset(new Ui.Factory() {
                    public Ui.Screen create() { return login(act); }
                });
                act.announceCurrent("Logged out.");
            }
        });
        return screen;
    }
    private static void addVideoFallback(final MainActivity act, Ui.Screen screen,
                                         android.widget.LinearLayout box) {
        Button btn = new Button(act);
        btn.setText("Watch videos on YouTube");
        btn.setAllCaps(false);
        btn.setTextSize(17);
        btn.setGravity(android.view.Gravity.START | android.view.Gravity.CENTER_VERTICAL);
        btn.setMinHeight(Math.round(56 * act.getResources().getDisplayMetrics().density));
        btn.setSoundEffectsEnabled(true);
        btn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                Ui.activate(v, new Ui.Action() {
                    public void run() {
                        openExternal(act, CHANNEL_URL + "/videos");
                    }
                });
            }
        });
        box.addView(btn);
    }
    static void openExternal(MainActivity act, String url) {
        try {
            act.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception e) {
            act.announceCurrent("No app found to open this link.");
        }
    }

    // ---------- community: WhatsApp groups / YouTube channels ----------
    private static boolean isWhatsappCommunity(String type) {
        return "whatsapp_group".equals(type);
    }
    private static String communityTitle(String type) {
        return isWhatsappCommunity(type)
            ? "Public WhatsApp Groups" : "YouTube Channels";
    }
    private static String communityName(JSONObject item, String type) {
        String name = ApiClient.s(item, "verifiedName").trim();
        if (name.isEmpty()) name = ApiClient.s(item, "submittedName").trim();
        if (name.isEmpty()) {
            name = isWhatsappCommunity(type)
                ? "WhatsApp group" : "YouTube channel";
        }
        return name;
    }
    /** "about N members, as told by owner", or "" when not given. */
    private static String approxMembersText(JSONObject item) {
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
        return "about " + raw + " members, as told by owner";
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
        addSentence(sb, communityName(item, type));
        addSentence(sb, ApiClient.s(item, "description"));
        addSentence(sb, approxMembersText(item));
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

    public static Ui.Screen community(final MainActivity act,
                                      final String type) {
        final Ui.Screen screen = new Ui.Screen(act, communityTitle(type));
        final android.widget.LinearLayout body =
            new android.widget.LinearLayout(act);
        body.setOrientation(android.widget.LinearLayout.VERTICAL);
        screen.add(body);
        body.addView(Ui.lineText(act, "Loading, please wait"));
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
        final boolean whatsapp = isWhatsappCommunity(type);
        final Ui.Screen screen = new Ui.Screen(act, communityTitle(type));
        if ("hidden".equals(mode)) {
            screen.line("This section is not available right now.");
            screen.placeStatus();
            screen.button("Back", new Ui.Action() {
                public void run() { act.navBack(); }
            });
            return screen;
        }
        boolean on = "on".equals(mode);
        if (!on) {
            screen.line("Coming soon. Very soon this will open for you. "
                + "You will be able to add your own WhatsApp group/channel "
                + "here after admin approval. "
                + "\u062c\u0644\u062f \u0622 \u0631\u06c1\u0627 \u06c1\u06d2\u06d4");
        }
        // Approved list (in "off" mode only when there is one to show).
        if (items.length() > 0 || on) {
            screen.subheading(whatsapp
                ? "Approved WhatsApp groups" : "Approved YouTube channels");
            if (items.length() == 0) {
                screen.line(whatsapp
                    ? "No WhatsApp groups yet." : "No YouTube channels yet.");
            }
            for (int idx = 0; idx < items.length(); idx++) {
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
        }
        if (on) {
            screen.subheading(whatsapp
                ? "Add your WhatsApp group" : "Add your YouTube channel");
            screen.hint("Send it for approval. An admin will check the "
                + "name and link. It will appear here only after approval.");
            screen.line("If you revoke or change the link, or "
                + "change the group/channel name, the app will remove it "
                + "from the list automatically. You will need to submit "
                + "again for approval. "
                + "\u0627\u06af\u0631 \u0622\u067e \u0644\u0646\u06a9 "
                + "\u0628\u062f\u0644 \u062f\u06cc\u06ba \u06cc\u0627 "
                + "\u06af\u0631\u0648\u067e/\u0686\u06cc\u0646\u0644 "
                + "\u06a9\u0627 \u0646\u0627\u0645 \u0628\u062f\u0644 "
                + "\u062f\u06cc\u06ba \u062a\u0648 \u0627\u06cc\u067e "
                + "\u0627\u0633\u06d2 \u062e\u0648\u062f "
                + "\u0641\u06c1\u0631\u0633\u062a \u0633\u06d2 "
                + "\u06c1\u0679\u0627 \u062f\u06d2 \u06af\u06cc\u060c "
                + "\u067e\u06be\u0631 \u062f\u0648\u0628\u0627\u0631\u06c1 "
                + "\u0645\u0646\u0638\u0648\u0631\u06cc \u06a9\u06d2 "
                + "\u0644\u06cc\u06d2 \u0628\u06be\u06cc\u062c\u0646\u0627 "
                + "\u06c1\u0648\u06af\u0627\u06d4");
            final android.widget.TextView approvalNotice =
                Ui.lineText(act, APPROVAL_BLOCKED_NOTICE);
            approvalNotice.setVisibility(View.GONE);
            screen.add(approvalNotice);
            final EditText nameField = screen.field(whatsapp
                    ? "WhatsApp group name" : "YouTube channel name",
                Ui.INPUT_TEXT);
            final EditText linkField = screen.field(whatsapp
                    ? "WhatsApp group invite link" : "YouTube channel link",
                Ui.INPUT_TEXT, whatsapp
                    ? "Paste the full link, for example "
                        + "https://chat.whatsapp.com/AbCdEfGh"
                    : "Paste the full link, for example "
                        + "https://www.youtube.com/@yourchannel");
            final EditText descriptionField = screen.field("Description",
                Ui.INPUT_MULTILINE, whatsapp
                    ? "What is this group about? Who can join?"
                    : "What is this channel about? Who should watch?");
            final EditText membersField = screen.field(
                "Approximate members, optional", Ui.INPUT_NUMBER,
                "Only if you know. For example, 250.");
            screen.placeStatus();
            final Button[] sendBtn = new Button[1];
            sendBtn[0] = screen.button("Send for approval", new Ui.Action() {
                public void run() {
                    String name = nameField.getText().toString().trim();
                    String link = linkField.getText().toString().trim();
                    String description =
                        descriptionField.getText().toString().trim();
                    String members =
                        membersField.getText().toString().trim();
                    if (name.isEmpty() || link.isEmpty()
                            || description.isEmpty()) {
                        screen.err((whatsapp
                                ? "WhatsApp group name. WhatsApp group "
                                    + "invite link. Description."
                                : "YouTube channel name. YouTube channel "
                                    + "link. Description.")
                            + " All three are needed.");
                        return;
                    }
                    if (!link.startsWith("https://")
                            && !link.startsWith("http://")) {
                        screen.err("The link must start with https:// "
                            + "Paste the full link.");
                        linkField.requestFocus();
                        return;
                    }
                    JSONObject payload = ApiClient.body(
                        "type", type,
                        "submittedName", name,
                        "link", link,
                        "description", description);
                    if (!members.isEmpty()) {
                        long n;
                        try { n = Long.parseLong(members); }
                        catch (Exception ex) { n = -1; }
                        if (n <= 0) {
                            screen.err("Approximate members must be a "
                                + "number bigger than zero, or leave it "
                                + "empty.");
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
                                if (!act.isCurrent(screen)) return;
                                String msg = ApiClient.s(data, "message");
                                act.replaceCurrent(community(act, type));
                                act.announceCurrent(msg.isEmpty()
                                    ? "Sent for approval. An admin will "
                                        + "check it. It will appear here "
                                        + "after approval."
                                    : msg);
                            }
                            public void onError(ApiClient.ApiException e) {
                                if ("approval_blocked".equals(e.code)) {
                                    approvalNotice.setVisibility(View.VISIBLE);
                                    nameField.setEnabled(false);
                                    linkField.setEnabled(false);
                                    descriptionField.setEnabled(false);
                                    membersField.setEnabled(false);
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
            screen.subheading("My submissions");
            final android.widget.LinearLayout mineBox =
                new android.widget.LinearLayout(act);
            mineBox.setOrientation(android.widget.LinearLayout.VERTICAL);
            screen.add(mineBox);
            mineBox.addView(Ui.lineText(act, "Loading, please wait"));
            ApiClient.get(act, "/api/me/community", true,
                new ApiClient.Callback() {
                    public void onOk(JSONObject data) {
                        if (!act.isCurrent(screen)) return;
                        if (ApiClient.b(data, "approvalBlocked")) {
                            approvalNotice.setVisibility(View.VISIBLE);
                            nameField.setEnabled(false);
                            linkField.setEnabled(false);
                            descriptionField.setEnabled(false);
                            membersField.setEnabled(false);
                            sendBtn[0].setEnabled(false);
                        }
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
                                    && !type.equals(itemType)) {
                                continue;
                            }
                            shown++;
                            StringBuilder sb = new StringBuilder();
                            addSentence(sb, communityName(item, type));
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
                                : "You have not sent any YouTube channel "
                                    + "yet."));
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
        } else {
            screen.placeStatus();
        }
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }

    // ---------- chat ----------
    public static Ui.Screen chatHub(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "Chat");
        screen.hint("Talk with other members, or message the admin team privately.");
        screen.button("Public chat", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() { return publicChat(act); }
                });
            }
        });
        final Button adminBtn = screen.button("Message Admin team", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() { return adminThread(act); }
                });
            }
        });
        screen.placeStatus();
        ApiClient.get(act, "/api/chat/summary", true, new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                int n = ApiClient.i(data, "unreadAdminReplies");
                if (n > 0 && act.isCurrent(screen)) {
                    adminBtn.setText("Message Admin team, " + n + " unread");
                }
            }
            public void onError(ApiClient.ApiException e) {
                if (e.status == 0 && act.isCurrent(screen)) {
                    screen.err("Chat needs internet. You are offline "
                        + "now; tools and File Manager still work.");
                }
            }
        });
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }

    public static Ui.Screen publicChat(MainActivity act) {
        return chatRoom(act, "Public chat",
            "All approved members can read and write here. "
                + "Your registration name is shown.",
            "No messages yet. Write the first message.",
            "Write a public message", "/api/chat/public", true);
    }
    public static Ui.Screen adminThread(MainActivity act) {
        return chatRoom(act, "Message Admin team",
            "Only you and the admin team can read this. Replies will appear here.",
            "No messages yet. Write to the admin team and their reply will appear here.",
            "Write a message to the admin team", "/api/chat/admin-thread", false);
    }

    /**
     * Shared chat room. Every message is ONE swipe stop:
     * "Name, date time Pakistan time: text" (own = "You, Name, ...").
     * Polling appends without moving focus; a polite announcement names
     * the sender. Muted users see the notice and cannot send publicly.
     */
    static Ui.Screen chatRoom(final MainActivity act, String title, String hint,
                              final String emptyText, String composeLabel,
                              final String path, final boolean publicRoom) {
        final Ui.Screen screen = new Ui.Screen(act, title);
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
        final EditText compose = screen.field(composeLabel, Ui.INPUT_MULTILINE,
            "Maximum 1000 characters.");
        screen.placeStatus();
        final Button[] sendBtn = new Button[1];
        sendBtn[0] = screen.button("Send message", new Ui.Action() {
            public void run() {
                final String text = compose.getText().toString().trim();
                if (text.isEmpty()) {
                    screen.err("Write a message first.");
                    compose.requestFocus();
                    return;
                }
                screen.busy(sendBtn[0], true);
                ApiClient.post(act, path, ApiClient.body("body", text),
                    new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            compose.setText("");
                            JSONObject msg = ApiClient.obj(data, "message");
                            if (msg.length() > 0) {
                                appendMessages(act, screen, notice, publicRoom,
                                    single(msg), false);
                            }
                            screen.ok("Message sent.");
                            if (compose.isEnabled()) {
                                screen.busy(sendBtn[0], false);
                                compose.requestFocus();
                            }
                        }
                        public void onError(ApiClient.ApiException e) {
                            screen.err(e.status == 0
                                ? "Message not sent. Chat needs internet "
                                    + "and you are offline now. Your text "
                                    + "is still written above."
                                : e.getMessage());
                            if ("chat_muted".equals(e.code) && publicRoom) {
                                setMuted(screen, notice, compose, sendBtn[0]);
                            } else {
                                screen.busy(sendBtn[0], false);
                            }
                        }
                    });
            }
        });
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });

        ChatState state = new ChatState();
        state.notice = notice;
        state.compose = compose;
        state.sendBtn = sendBtn[0];
        state.olderBtn = olderBtn[0];
        screenState.put(screen, state);

        screen.info("Loading, please wait");
        ApiClient.get(act, path, true, new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                if (!act.isCurrent(screen)) return;
                appendMessages(act, screen, notice, publicRoom,
                    ApiClient.arr(data, "messages"), false);
                state.hasOlder = ApiClient.b(data, "hasOlder");
                olderBtn[0].setVisibility(state.hasOlder ? View.VISIBLE : View.GONE);
                if (ApiClient.b(data, "muted") && publicRoom) {
                    setMuted(screen, notice, compose, sendBtn[0]);
                }
                if (state.seen.isEmpty()) {
                    android.widget.TextView empty = Ui.lineText(act, emptyText);
                    state.emptyView = empty;
                    screen.insertAt(screen.root.indexOfChild(notice), empty);
                }
                screen.info("");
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

        final Handler handler = new Handler(Looper.getMainLooper());
        final Runnable[] poll = new Runnable[1];
        poll[0] = new Runnable() {
            public void run() {
                if (state.stopped) return;
                if (state.lastSeq > 0 && act.isCurrent(screen)) {
                    ApiClient.get(act, path + "?after=" + state.lastSeq, true,
                        new ApiClient.Callback() {
                            public void onOk(JSONObject data) {
                                if (state.stopped || !act.isCurrent(screen)) return;
                                appendMessages(act, screen, notice, publicRoom,
                                    ApiClient.arr(data, "messages"), true);
                                if (ApiClient.b(data, "muted") && publicRoom) {
                                    setMuted(screen, notice, compose, sendBtn[0]);
                                }
                            }
                            public void onError(ApiClient.ApiException e) {
                                /* silent: next poll retries, focus never moves */
                            }
                        });
                }
                handler.postDelayed(poll[0], 8000);
            }
        };
        handler.postDelayed(poll[0], 8000);
        screen.onHide = new Runnable() {
            public void run() {
                state.stopped = true;
                handler.removeCallbacks(poll[0]);
                screenState.remove(screen);
            }
        };
        return screen;
    }

    static final class ChatState {
        final Set<String> seen = new HashSet<String>();
        long firstSeq = -1;
        long lastSeq = 0;
        boolean hasOlder;
        boolean stopped;
        View notice;
        View emptyView;
        View firstMessageView;
        EditText compose;
        Button sendBtn;
        Button olderBtn;
    }
    private static final java.util.Map<Ui.Screen, ChatState> screenState =
        new java.util.WeakHashMap<Ui.Screen, ChatState>();

    private static JSONArray single(JSONObject msg) {
        JSONArray a = new JSONArray();
        a.put(msg);
        return a;
    }
    private static String messageLabel(JSONObject m, boolean publicRoom) {
        String who;
        if (publicRoom) {
            String name = ApiClient.s(m, "name");
            if (name.isEmpty()) name = "Member";
            who = ApiClient.b(m, "mine") ? "You, " + name : name;
        } else {
            who = "admin".equals(ApiClient.s(m, "senderType")) ? "Admin team" : "You";
        }
        return who + ", " + ApiClient.fmtDate(ApiClient.s(m, "createdAt"))
            + ": " + ApiClient.s(m, "body");
    }
    private static int appendMessages(MainActivity act, Ui.Screen screen, View notice,
                                      boolean publicRoom, JSONArray messages,
                                      boolean announceNew) {
        ChatState state = screenState.get(screen);
        if (state == null) return 0;
        int added = 0;
        String lastWho = "";
        for (int idx = 0; idx < messages.length(); idx++) {
            JSONObject m = messages.optJSONObject(idx);
            if (m == null) continue;
            String id = ApiClient.s(m, "id");
            if (!id.isEmpty() && state.seen.contains(id)) continue;
            if (!id.isEmpty()) state.seen.add(id);
            long seq = m.optLong("seq", 0);
            if (state.firstSeq < 0 || seq < state.firstSeq) state.firstSeq = seq;
            if (seq > state.lastSeq) state.lastSeq = seq;
            android.widget.TextView line = Ui.lineText(act, messageLabel(m, publicRoom));
            screen.insertAt(screen.root.indexOfChild(notice), line);
            if (state.firstMessageView == null) state.firstMessageView = line;
            lastWho = publicRoom
                ? (ApiClient.b(m, "mine") ? "You" : ApiClient.s(m, "name"))
                : ("admin".equals(ApiClient.s(m, "senderType")) ? "Admin team" : "You");
            added++;
        }
        if (added > 0) {
            if (state.emptyView != null) {
                screen.remove(state.emptyView);
                state.emptyView = null;
            }
            if (announceNew && !lastWho.isEmpty() && !"You".equals(lastWho)) {
                screen.announce("New message from " + lastWho);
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
                        android.widget.TextView line =
                            Ui.lineText(act, messageLabel(m, publicRoom));
                        int at = state.firstMessageView == null
                            ? screen.root.indexOfChild(state.notice)
                            : screen.root.indexOfChild(state.firstMessageView);
                        screen.insertAt(at, line);
                        if (added == 0) state.firstMessageView = line;
                        added++;
                    }
                    state.hasOlder = ApiClient.b(data, "hasOlder");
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
        screen.hint("Only your city is saved, never your exact address. "
            + "You can change this later in Permission Centre inside Tools.");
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
                act.continueBoot();
                act.announceCurrent("No problem. The app will work normally.");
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
            act.continueBoot();
            act.announceCurrent("No problem. The app will work normally.");
            return;
        }
        ApiClient.putPref(act, "bcw_location_choice", "granted");
        act.locationFetchStarted();
        act.continueBoot();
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
}
