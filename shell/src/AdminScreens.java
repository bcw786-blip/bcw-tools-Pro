package __PACKAGE__;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * BCW Admin native screens: login (+recovery), dashboard categories,
 * user lists/detail, visitors, chat threads + public chat moderation,
 * email settings, admin team + rights, announcements/settings, recovery
 * key. Sections hide without the matching right (owner has all); the
 * backend enforces the same rights on every call. Labels and field order
 * match the web admin screens (visitor 1.4.1 word-before-number style).
 * The full web admin stays available as a fallback button.
 */
public final class AdminScreens {
    private AdminScreens() {}

    // Per-admin rights, same keys/labels/defaults as the web admin.
    static final String[][] PERMISSIONS = {
        {"viewUsers", "View users and statistics", "1"},
        {"approveUsers", "Approve users", "1"},
        {"blockUsers", "Block and unblock users", "1"},
        {"copyUsers", "Copy user details", "1"},
        {"viewVisits", "View visits and analytics", "1"},
        {"markEmailVerified", "Mark email verified without code", "0"},
        {"manageSettings", "Announcements and settings", "0"},
        {"emailSettings", "Email settings and test email", "0"},
        {"otaPublish", "Publish app updates (OTA)", "0"},
        {"manageAdmins", "Manage admin team and rights", "0"},
        {"chatModeration",
            "Chat: read admin team messages, reply, delete public messages, mute users", "0"},
    };

    private static void saveAdmin(MainActivity act, JSONObject data) {
        String token = ApiClient.s(data, "token");
        if (!token.isEmpty()) ApiClient.setToken(act, token);
        String role = ApiClient.s(data, "role");
        String email = ApiClient.s(data, "email");
        JSONObject admin = ApiClient.obj(data, "admin");
        if (role.isEmpty()) role = ApiClient.s(admin, "role");
        if (email.isEmpty()) email = ApiClient.s(admin, "email");
        if (!role.isEmpty()) ApiClient.putPref(act, "bcw_admin_role", role);
        if (!email.isEmpty()) ApiClient.putPref(act, "bcw_admin_email", email);
        JSONObject perms = ApiClient.obj(data, "permissions");
        if (perms.length() == 0) perms = ApiClient.obj(admin, "permissions");
        if (perms.length() > 0) {
            ApiClient.putPref(act, "bcw_admin_permissions", perms.toString());
        }
    }
    private static void clearAdmin(MainActivity act) {
        ApiClient.setToken(act, "");
        ApiClient.putPref(act, "bcw_admin_role", "");
        ApiClient.putPref(act, "bcw_admin_email", "");
        ApiClient.putPref(act, "bcw_admin_permissions", "");
    }
    private static boolean handle401(MainActivity act, ApiClient.ApiException e) {
        if (e.status == 401) {
            clearAdmin(act);
            act.navReset(new Ui.Factory() {
                public Ui.Screen create() { return login(act); }
            });
            return true;
        }
        if (e.extraBool("mustChangePassword")) {
            act.navReset(new Ui.Factory() {
                public Ui.Screen create() { return forcedPassword(act); }
            });
            return true;
        }
        return false;
    }
    static void copy(MainActivity act, Ui.Screen screen, String text, String done) {
        ClipboardManager cm =
            (ClipboardManager) act.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("BCW", text));
        screen.ok(done);
    }

    /** First main screen: dashboard when remembered, else login. */
    public static Ui.Screen boot(MainActivity act) {
        return ApiClient.token(act).isEmpty() ? login(act) : dashboard(act);
    }

    // ---------- login / recovery / forced password ----------
    public static Ui.Screen login(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "BCW Admin");
        screen.subheading("Admin log in");
        screen.line("Loading, please wait");
        // Setup check first: if first-time setup is still open, direct to
        // the web setup fallback (one-time only; owner setup is done).
        ApiClient.get(act, "/api/admin/setup-status", false, new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                if (!act.isCurrent(screen)) return;
                if (ApiClient.b(data, "needsSetup")) {
                    Ui.Screen setup = new Ui.Screen(act, "BCW Admin");
                    setup.subheading("First-time admin setup");
                    setup.line("This is shown only once. Enter the one-time setup "
                        + "code, choose your own admin password, and choose your "
                        + "own long recovery key. Do not share them with anyone.");
                    setup.button("Open admin setup (web version)", new Ui.Action() {
                        public void run() { act.openWebAdmin(); }
                    });
                    act.navResetScreen(setup);
                } else {
                    act.navResetScreen(loginForm(act, ""));
                }
            }
            public void onError(ApiClient.ApiException e) {
                if (act.isCurrent(screen)) act.navResetScreen(loginForm(act, ""));
            }
        });
        return screen;
    }

    private static Ui.Screen loginForm(final MainActivity act, String notice) {
        final Ui.Screen screen = new Ui.Screen(act, "BCW Admin");
        screen.subheading("Admin log in");
        final EditText email = screen.field("Admin email", Ui.INPUT_EMAIL);
        email.setText(ApiClient.pref(act, "bcw_admin_email"));
        final EditText password = screen.field("Admin password", Ui.INPUT_PASSWORD);
        screen.placeStatus();
        if (!notice.isEmpty()) screen.ok(notice);
        final Button[] loginBtn = new Button[1];
        loginBtn[0] = screen.button("Admin log in", new Ui.Action() {
            public void run() {
                String em = email.getText().toString().trim();
                String pass = password.getText().toString();
                if (em.isEmpty() || pass.isEmpty()) {
                    screen.err("Admin email. Admin password.");
                    return;
                }
                screen.busy(loginBtn[0], true);
                screen.info("Logging in, please wait");
                ApiClient.postNoAuth(act, "/api/admin/login",
                    ApiClient.body("email", em, "password", pass),
                    new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            saveAdmin(act, data);
                            if (ApiClient.b(data, "mustChangePassword")) {
                                act.navReset(new Ui.Factory() {
                                    public Ui.Screen create() {
                                        return forcedPassword(act);
                                    }
                                });
                            } else {
                                act.navReset(new Ui.Factory() {
                                    public Ui.Screen create() { return dashboard(act); }
                                });
                            }
                        }
                        public void onError(ApiClient.ApiException e) {
                            screen.busy(loginBtn[0], false);
                            if (e.extraBool("needsSetup")) {
                                act.navReset(new Ui.Factory() {
                                    public Ui.Screen create() { return login(act); }
                                });
                            } else {
                                screen.err(e.getMessage());
                            }
                        }
                    });
            }
        });

        screen.subheading("Admin password recovery");
        screen.hint("Enter your recovery key and a new admin password.");
        final EditText recEmail = screen.field("Admin email", Ui.INPUT_EMAIL);
        final EditText recKey = screen.field("Recovery key", Ui.INPUT_PASSWORD);
        final EditText recPassword = screen.field("New password", Ui.INPUT_PASSWORD,
            "Password must be at least 8 characters long.");
        final Button[] recBtn = new Button[1];
        recBtn[0] = screen.button("Set new admin password", new Ui.Action() {
            public void run() {
                String em = recEmail.getText().toString().trim();
                String key = recKey.getText().toString();
                String pass = recPassword.getText().toString();
                if (em.isEmpty() || key.isEmpty() || pass.isEmpty()) {
                    screen.err("Admin email. Recovery key. New password.");
                    return;
                }
                screen.busy(recBtn[0], true);
                ApiClient.postNoAuth(act, "/api/admin/recover",
                    ApiClient.body("email", em, "recoveryKey", key,
                        "newPassword", pass),
                    new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            screen.busy(recBtn[0], false);
                            recKey.setText("");
                            recPassword.setText("");
                            String msg = ApiClient.s(data, "message");
                            screen.ok(msg.isEmpty()
                                ? "Admin password changed. Please log in with your new password."
                                : msg);
                        }
                        public void onError(ApiClient.ApiException e) {
                            screen.busy(recBtn[0], false);
                            screen.err(e.getMessage());
                        }
                    });
            }
        });
        return screen;
    }

    /** Team admin on a temporary password must set their own first. */
    public static Ui.Screen forcedPassword(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "BCW Admin");
        screen.subheading("Set your own password");
        screen.line("You logged in with a temporary password. Set your own new "
            + "password now. You may also set your own recovery key, or leave "
            + "it empty and set it later.");
        final EditText current = screen.field(
            "Temporary password you logged in with", Ui.INPUT_PASSWORD);
        final EditText password = screen.field("New admin password", Ui.INPUT_PASSWORD,
            "Password must be at least 8 characters long.");
        final EditText password2 = screen.field(
            "Repeat new admin password", Ui.INPUT_PASSWORD);
        final EditText recovery = screen.field(
            "Your own recovery key (optional)", Ui.INPUT_PASSWORD,
            "At least 12 characters, a long memorable phrase is fine. It must "
                + "be different from your password and email, and not based on "
                + "the app name.");
        final EditText recovery2 = screen.field(
            "Repeat recovery key", Ui.INPUT_PASSWORD);
        screen.placeStatus();
        final Button[] saveBtn = new Button[1];
        saveBtn[0] = screen.button("Save my new password", new Ui.Action() {
            public void run() {
                String cur = current.getText().toString();
                String pass = password.getText().toString();
                if (cur.isEmpty() || pass.isEmpty()) {
                    screen.err("Temporary password you logged in with. "
                        + "New admin password.");
                    return;
                }
                if (!pass.equals(password2.getText().toString())) {
                    screen.err("The two admin passwords do not match. "
                        + "Please type them again.");
                    return;
                }
                String rec = recovery.getText().toString();
                if (!rec.isEmpty() && !rec.equals(recovery2.getText().toString())) {
                    screen.err("The two recovery keys do not match. "
                        + "Please type them again.");
                    return;
                }
                JSONObject payload = ApiClient.body(
                    "currentPassword", cur, "newPassword", pass);
                try { if (!rec.isEmpty()) payload.put("recoveryKey", rec); }
                catch (Exception ignored) {}
                screen.busy(saveBtn[0], true);
                ApiClient.post(act, "/api/admin/change-password", payload,
                    new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            saveAdmin(act, data);
                            act.navReset(new Ui.Factory() {
                                public Ui.Screen create() { return dashboard(act); }
                            });
                        }
                        public void onError(ApiClient.ApiException e) {
                            screen.busy(saveBtn[0], false);
                            screen.err(e.getMessage());
                        }
                    });
            }
        });
        screen.button("Admin log in", new Ui.Action() {
            public void run() {
                clearAdmin(act);
                act.navReset(new Ui.Factory() {
                    public Ui.Screen create() { return login(act); }
                });
            }
        });
        return screen;
    }

    // ---------- dashboard ----------
    public static Ui.Screen dashboard(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "BCW Admin");
        final android.widget.LinearLayout body = new android.widget.LinearLayout(act);
        body.setOrientation(android.widget.LinearLayout.VERTICAL);
        screen.add(body);
        body.addView(Ui.lineText(act, "Loading, please wait"));
        refreshDashboard(act, screen, body);
        screen.onResume = new Runnable() {
            public void run() { refreshDashboard(act, screen, body); }
        };
        return screen;
    }
    private static void refreshDashboard(final MainActivity act,
                                         final Ui.Screen screen,
                                         final android.widget.LinearLayout body) {
        // Refresh role/rights first, then stats; hide sections by rights.
        ApiClient.get(act, "/api/admin/me", true, new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                if (!act.isCurrent(screen)) return;
                saveAdmin(act, data);
                if (ApiClient.b(data, "mustChangePassword")
                        || ApiClient.b(ApiClient.obj(data, "admin"),
                            "mustChangePassword")) {
                    act.navReset(new Ui.Factory() {
                        public Ui.Screen create() { return forcedPassword(act); }
                    });
                    return;
                }
                loadStats(act, screen, body);
            }
            public void onError(ApiClient.ApiException e) {
                if (!act.isCurrent(screen)) return;
                if (handle401(act, e)) return;
                loadStats(act, screen, body); // cached rights still apply
            }
        });
    }

    private static void loadStats(final MainActivity act, final Ui.Screen screen,
                                  final android.widget.LinearLayout body) {
        ApiClient.get(act, "/api/admin/stats", true, new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                if (act.isCurrent(screen)) paintDashboard(act, screen, body, data);
            }
            public void onError(ApiClient.ApiException e) {
                if (!act.isCurrent(screen)) return;
                if (handle401(act, e)) return;
                // No view rights (403): still show allowed sections below.
                paintDashboard(act, screen, body, new JSONObject());
                if (e.status != 403) screen.err(e.getMessage());
            }
        });
    }

    private static void paintDashboard(final MainActivity act, final Ui.Screen screen,
                                       android.widget.LinearLayout body,
                                       JSONObject stats) {
        body.removeAllViews();
        String email = ApiClient.pref(act, "bcw_admin_email");
        boolean owner = "owner".equals(ApiClient.pref(act, "bcw_admin_role"));
        if (!email.isEmpty()) {
            addLine(act, body, "Signed in as: " + email + ", "
                + (owner ? "owner" : "team admin"));
        }
        JSONObject cats = ApiClient.obj(stats, "categories");
        if (ApiClient.can(act, "viewUsers")) {
            addSub(act, body, "Users");
            String[][] categories = {
                {"waiting", "Waiting for approval users"},
                {"registered", "Registered users"},
                {"approved", "Approved users"},
                {"blocked", "Blocked users"},
                {"today", "Registered today users"},
            };
            for (String[] cat : categories) {
                final String key = cat[0];
                final String label = cat[1];
                int count = cats.has(key) ? cats.optInt(key, 0)
                    : stats.optInt(key + "Users", -1);
                if (key.equals("today") && count < 0) {
                    count = stats.optInt("registeredToday", -1);
                }
                String text = count < 0 ? label : label + ", " + count;
                addButton(act, body, text, new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return userList(act, key, label);
                            }
                        });
                    }
                });
            }
        }
        if (ApiClient.can(act, "viewVisits")) {
            addSub(act, body, "Visits");
            int visitsTotal = stats.optInt("visitsTotal", -1);
            addButton(act, body,
                visitsTotal < 0 ? "Recent visits"
                    : "Recent visits, total " + visitsTotal + " visits",
                new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() { return visits(act); }
                        });
                    }
                });
            if (stats.has("accountHolderVisitsTotal")) {
                addLine(act, body, "Account holder visits: total "
                    + stats.optInt("accountHolderVisitsTotal", 0) + " visits, today "
                    + stats.optInt("accountHolderVisitsToday", 0) + " visits");
                addLine(act, body, "Guest visits, no account: total "
                    + stats.optInt("guestVisitsTotal", 0) + " visits, today "
                    + stats.optInt("guestVisitsToday", 0) + " visits");
            }
        }
        if (ApiClient.can(act, "approveUsers")) {
            addSub(act, body, "Name change requests");
            int pendingNames = stats.optInt("pendingNameChanges", 0);
            addButton(act, body,
                "Name change requests, " + pendingNames + " waiting",
                new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return nameChanges(act);
                            }
                        });
                    }
                });
        }
        if (ApiClient.can(act, "chatModeration")) {
            addSub(act, body, "Chat");
            final Button chatBtn = addButton(act, body, "Chat", new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() { return chatHub(act); }
                    });
                }
            });
            ApiClient.get(act, "/api/admin/chat/threads", true,
                new ApiClient.Callback() {
                    public void onOk(JSONObject data) {
                        int n = ApiClient.i(data, "unreadTotal");
                        if (n > 0 && act.isCurrent(screen)) {
                            chatBtn.setText("Chat, " + n + " unread");
                        }
                    }
                    public void onError(ApiClient.ApiException e) { /* plain */ }
                });
        }
        if (ApiClient.can(act, "manageAdmins")) {
            addSub(act, body, "Admin team");
            addButton(act, body, "Admin team", new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() { return team(act); }
                    });
                }
            });
        }
        if (ApiClient.can(act, "emailSettings")) {
            addSub(act, body, "Email settings");
            addButton(act, body, "Email settings", new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() { return emailSettings(act); }
                    });
                }
            });
        }
        if (ApiClient.can(act, "manageSettings")) {
            addSub(act, body, "Announcements and settings");
            addButton(act, body, "Announcements and settings", new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() { return settings(act); }
                    });
                }
            });
        }
        addSub(act, body, "Recovery key");
        addButton(act, body, "Set my recovery key", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() { return recoveryKey(act); }
                });
            }
        });
        addSub(act, body, "Full admin");
        addButton(act, body, "Open full admin (web version)", new Ui.Action() {
            public void run() { act.openWebAdmin(); }
        });
        addSub(act, body, "Account");
        addLine(act, body, "Version " + ApiClient.installedVersionName(act));
        addButton(act, body, Changelog.BUTTON_LABEL, new Ui.Action() {
            public void run() { Changelog.open(act); }
        });
        addButton(act, body, "Admin log out", new Ui.Action() {
            public void run() {
                clearAdmin(act);
                act.navReset(new Ui.Factory() {
                    public Ui.Screen create() { return login(act); }
                });
                act.announceCurrent("Logged out.");
            }
        });
        screen.placeStatus();
    }

    // ---------- name change requests ----------
    public static Ui.Screen nameChanges(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "Name change requests");
        final android.widget.LinearLayout body = new android.widget.LinearLayout(act);
        body.setOrientation(android.widget.LinearLayout.VERTICAL);
        screen.add(body);
        body.addView(Ui.lineText(act, "Loading, please wait"));
        screen.placeStatus();
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        ApiClient.get(act, "/api/admin/name-changes", true, new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                if (!act.isCurrent(screen)) return;
                body.removeAllViews();
                org.json.JSONArray reqs = ApiClient.arr(data, "requests");
                if (reqs.length() == 0) {
                    addLine(act, body, "No name change requests waiting.");
                    return;
                }
                addLine(act, body, "Total " + reqs.length()
                    + " requests waiting.");
                for (int i = 0; i < reqs.length(); i++) {
                    JSONObject r = reqs.optJSONObject(i);
                    if (r == null) continue;
                    final String id = ApiClient.s(r, "id");
                    final String oldName = ApiClient.s(r, "oldName");
                    final String newName = ApiClient.s(r, "newName");
                    addLine(act, body, oldName + " wants to become " + newName
                        + ". Email: " + ApiClient.s(r, "email")
                        + ". Requested: "
                        + ApiClient.fmtDate(ApiClient.s(r, "createdAt")));
                    addButton(act, body,
                        "Approve name change, " + oldName + " to " + newName,
                        new Ui.Action() {
                            public void run() {
                                decideNameChange(act, screen, id, true);
                            }
                        });
                    addButton(act, body,
                        "Reject name change, " + oldName + " to " + newName,
                        new Ui.Action() {
                            public void run() {
                                decideNameChange(act, screen, id, false);
                            }
                        });
                }
            }
            public void onError(ApiClient.ApiException e) {
                if (act.isCurrent(screen)) screen.err(e.getMessage());
            }
        });
        return screen;
    }
    private static void decideNameChange(final MainActivity act,
                                         final Ui.Screen screen,
                                         String id, boolean approve) {
        ApiClient.post(act, "/api/admin/name-changes/" + id
                + (approve ? "/approve" : "/reject"),
            new JSONObject(), new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    act.replaceCurrent(nameChanges(act));
                    act.announceCurrent(ApiClient.s(data, "message"));
                }
                public void onError(ApiClient.ApiException e) {
                    if (act.isCurrent(screen)) screen.err(e.getMessage());
                }
            });
    }
    // Dashboard body helpers (same look as Ui.Screen controls).
    private static void addLine(MainActivity act, android.widget.LinearLayout body,
                                String text) {
        android.widget.TextView tv = Ui.lineText(act, text);
        body.addView(tv, topParams(act, 10));
    }
    private static void addSub(MainActivity act, android.widget.LinearLayout body,
                               String text) {
        body.addView(Ui.headingText(act, text, 20), topParams(act, 26));
    }
    private static Button addButton(MainActivity act, android.widget.LinearLayout body,
                                    String label, final Ui.Action action) {
        Button btn = new Button(act);
        btn.setText(label);
        btn.setAllCaps(false);
        btn.setTextSize(18);
        btn.setGravity(android.view.Gravity.START | android.view.Gravity.CENTER_VERTICAL);
        btn.setMinHeight(Math.round(56 * act.getResources().getDisplayMetrics().density));
        int pad = Math.round(16 * act.getResources().getDisplayMetrics().density);
        btn.setPadding(pad, Math.round(10 * act.getResources().getDisplayMetrics().density),
            pad, Math.round(10 * act.getResources().getDisplayMetrics().density));
        btn.setSoundEffectsEnabled(true);
        btn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { Ui.activate(v, action); }
        });
        body.addView(btn, topParams(act, 12));
        return btn;
    }
    private static android.widget.LinearLayout.LayoutParams topParams(
            MainActivity act, int topDp) {
        android.widget.LinearLayout.LayoutParams p =
            new android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = Math.round(topDp * act.getResources().getDisplayMetrics().density);
        return p;
    }

    // ---------- user fields / copy text (same as web admin) ----------
    static List<String[]> userFields(JSONObject user) {
        JSONObject device = ApiClient.obj(user, "device");
        JSONObject loc = ApiClient.obj(user, "location");
        String company = firstNonEmpty(ApiClient.s(user, "deviceCompany"),
            ApiClient.s(device, "company"));
        String model = firstNonEmpty(ApiClient.s(user, "deviceName"),
            ApiClient.s(device, "model"));
        String osName = firstNonEmpty(ApiClient.s(user, "os"),
            ApiClient.s(device, "os"));
        String osVer = firstNonEmpty(ApiClient.s(user, "osVersion"),
            ApiClient.s(device, "osVersion"));
        String osText = !osName.isEmpty() && !osVer.isEmpty() && !osName.contains(osVer)
            ? osName + " " + osVer : osName;
        String locText = joinNonEmpty(", ", ApiClient.s(loc, "city"),
            ApiClient.s(loc, "region"), ApiClient.s(loc, "country"));
        String dup = ApiClient.b(user, "duplicateDevice")
            ? "Yes, " + Math.max(2, ApiClient.i(user, "accountsOnDevice"))
                + " accounts on this device"
            : "No";
        String tools = "None yet";
        JSONArray toolsArr = ApiClient.arr(user, "toolsUsed");
        if (toolsArr.length() > 0) {
            StringBuilder sb = new StringBuilder();
            for (int idx = 0; idx < toolsArr.length(); idx++) {
                if (idx > 0) sb.append(", ");
                sb.append(toolsArr.optString(idx, ""));
            }
            tools = sb.toString();
        }
        List<String[]> rows = new ArrayList<String[]>();
        addRow(rows, "Name", ApiClient.s(user, "name"));
        addRow(rows, "Email", ApiClient.s(user, "email"));
        addRow(rows, "WhatsApp", ApiClient.s(user, "whatsapp"));
        addRow(rows, "Status", statusOf(user));
        addRow(rows, "Registered", ApiClient.fmtDate(
            firstNonEmpty(ApiClient.s(user, "createdAt"),
                ApiClient.s(user, "registeredAt"))));
        if (user.has("emailVerified")) {
            addRow(rows, "Email verified",
                ApiClient.b(user, "emailVerified") ? "Yes" : "No");
        }
        String userCity = ApiClient.s(user, "userCity");
        addRow(rows, "City (written by user)", userCity.isEmpty() ? "Not given" : userCity);
        String gpsCity = ApiClient.s(user, "gpsCity");
        addRow(rows, "Location (from phone location)",
            gpsCity.isEmpty() ? "Not shared" : gpsCity);
        addRow(rows,
            "Approximate location (from internet connection, may show internet company city)",
            locText.isEmpty()
                ? "Not known yet, will appear when the user next opens the app"
                : locText);
        addRow(rows, "Device company", company.isEmpty() ? "Not known yet" : company);
        addRow(rows, "Device model", model.isEmpty() ? "Not known yet" : model);
        addRow(rows, "Operating system", osText.isEmpty() ? "Not known yet" : osText);
        addRow(rows, "App language", firstNonEmpty(ApiClient.s(user, "language"),
            ApiClient.s(device, "language")));
        addRow(rows, "Last login", ApiClient.fmtDate(ApiClient.s(user, "lastLoginAt")));
        if (user.has("visits")) {
            addRow(rows, "Visits", String.valueOf(ApiClient.i(user, "visits")));
        }
        addRow(rows, "Last visit", ApiClient.fmtDate(ApiClient.s(user, "lastVisitAt")));
        addRow(rows, "Tools used", tools);
        addRow(rows, "Duplicate or fake flag", dup);
        addRow(rows, "User ID", ApiClient.s(user, "id"));
        return rows;
    }
    static String userToText(JSONObject user) {
        StringBuilder sb = new StringBuilder();
        for (String[] row : userFields(user)) {
            if (sb.length() > 0) sb.append("\n");
            sb.append(row[0]).append(": ").append(row[1]);
        }
        return sb.toString();
    }
    private static String statusOf(JSONObject user) {
        String s = ApiClient.s(user, "status");
        return s.isEmpty() ? "waiting" : s;
    }
    private static void addRow(List<String[]> rows, String key, String value) {
        if (value != null && !value.isEmpty()) rows.add(new String[]{key, value});
    }
    private static String firstNonEmpty(String... values) {
        for (String v : values) if (v != null && !v.isEmpty()) return v;
        return "";
    }
    private static String joinNonEmpty(String sep, String... values) {
        StringBuilder sb = new StringBuilder();
        for (String v : values) {
            if (v == null || v.isEmpty()) continue;
            if (sb.length() > 0) sb.append(sep);
            sb.append(v);
        }
        return sb.toString();
    }

    // ---------- user lists ----------
    public static Ui.Screen userList(final MainActivity act, final String category,
                                     final String label) {
        final Ui.Screen screen = new Ui.Screen(act, label);
        final int[] page = {1};
        final int[] totalPages = {1};
        final int[] total = {0};
        final String[] search = {""};
        final List<JSONObject> users = new ArrayList<JSONObject>();
        final EditText searchInput = screen.field("Search", Ui.INPUT_TEXT,
            "Exact search only, in all fields. For example, 534 finds only 534 together.");
        final android.widget.LinearLayout listBox =
            new android.widget.LinearLayout(act);
        listBox.setOrientation(android.widget.LinearLayout.VERTICAL);
        final android.widget.TextView pageLine = Ui.lineText(act, "");
        final Ui.Action load = new Ui.Action() {
            public void run() {
                String path = "/api/admin/users?category=" + ApiClient.enc(category)
                    + "&page=" + page[0]
                    + (search[0].isEmpty() ? ""
                        : "&search=" + ApiClient.enc(search[0]));
                screen.info("Loading, please wait");
                ApiClient.get(act, path, true, new ApiClient.Callback() {
                    public void onOk(JSONObject data) {
                        if (!act.isCurrent(screen)) return;
                        users.clear();
                        JSONArray arr = ApiClient.arr(data, "users");
                        for (int idx = 0; idx < arr.length() && users.size() < 20; idx++) {
                            JSONObject u = arr.optJSONObject(idx);
                            if (u != null) users.add(u);
                        }
                        totalPages[0] = Math.max(1, data.optInt("totalPages", 1));
                        total[0] = data.optInt("total", users.size());
                        listBox.removeAllViews();
                        if (users.isEmpty()) {
                            addLine(act, listBox, search[0].isEmpty()
                                ? "No users in this category."
                                : "No user matches that exact search.");
                        } else {
                            for (final JSONObject user : users) {
                                String name = firstNonEmpty(
                                    ApiClient.s(user, "name"),
                                    ApiClient.s(user, "email"), "User");
                                String rowLabel = name + ", "
                                    + ApiClient.fmtDate(firstNonEmpty(
                                        ApiClient.s(user, "createdAt"),
                                        ApiClient.s(user, "registeredAt")))
                                    + ", " + statusOf(user);
                                addButton(act, listBox, rowLabel, new Ui.Action() {
                                    public void run() {
                                        act.navShow(new Ui.Factory() {
                                            public Ui.Screen create() {
                                                return userDetail(act, user, null);
                                            }
                                        });
                                    }
                                });
                            }
                        }
                        pageLine.setText(Ui.pageLine(page[0], totalPages[0],
                            total[0], "users"));
                        screen.info("");
                        screen.announce(label + ". " + pageLine.getText() + ".");
                    }
                    public void onError(ApiClient.ApiException e) {
                        if (!act.isCurrent(screen)) return;
                        if (!handle401(act, e)) screen.err(e.getMessage());
                    }
                });
            }
        };
        screen.button("Search", new Ui.Action() {
            public void run() {
                search[0] = searchInput.getText().toString().trim();
                page[0] = 1;
                load.run();
            }
        });
        screen.button("Clear search", new Ui.Action() {
            public void run() {
                searchInput.setText("");
                search[0] = "";
                page[0] = 1;
                load.run();
            }
        });
        screen.subheading("Users");
        screen.add(listBox);
        listBox.addView(Ui.lineText(act, "Loading, please wait"));
        screen.add(pageLine);
        screen.placeStatus();
        screen.button("Previous page", new Ui.Action() {
            public void run() {
                if (page[0] > 1) { page[0]--; load.run(); }
                else screen.announce(pageLine.getText().toString());
            }
        });
        screen.button("Next page", new Ui.Action() {
            public void run() {
                if (page[0] < totalPages[0]) { page[0]++; load.run(); }
                else screen.announce("Page " + page[0] + " of " + totalPages[0]
                    + ". This is the last page.");
            }
        });
        final EditText jump = screen.field("Jump to page number", Ui.INPUT_NUMBER);
        screen.button("Go to page", new Ui.Action() {
            public void run() {
                int target;
                try { target = Integer.parseInt(jump.getText().toString().trim()); }
                catch (Exception e) { target = 0; }
                if (target < 1 || target > totalPages[0]) {
                    screen.err("Page 1 of " + totalPages[0]
                        + ". Type a page number in that range.");
                    return;
                }
                page[0] = target;
                load.run();
            }
        });
        if (ApiClient.can(act, "copyUsers")) {
            screen.subheading("Copy");
            screen.button("Copy this page, 20 users", new Ui.Action() {
                public void run() {
                    StringBuilder sb = new StringBuilder();
                    for (JSONObject u : users) {
                        if (sb.length() > 0) sb.append("\n\n---\n\n");
                        sb.append(userToText(u));
                    }
                    copy(act, screen, sb.toString(),
                        "Copied. " + users.size() + " users.");
                }
            });
            final Button[] copyAll = new Button[1];
            copyAll[0] = screen.button("Copy all users in this category",
                new Ui.Action() {
                    public void run() {
                        copyAll[0].setEnabled(false);
                        copyAllUsers(act, screen, category, search[0],
                            totalPages[0], 1, new StringBuilder(), 0, copyAll[0]);
                    }
                });
        }
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        screen.onResume = new Runnable() {
            public void run() { load.run(); }
        };
        load.run();
        return screen;
    }
    private static void copyAllUsers(final MainActivity act, final Ui.Screen screen,
                                     final String category, final String search,
                                     final int totalPages, final int page,
                                     final StringBuilder out, final int count,
                                     final Button btn) {
        if (page > totalPages) {
            btn.setEnabled(true);
            copy(act, screen, out.toString(), "Copied. " + count + " users.");
            return;
        }
        screen.announce("Copying page " + page + " of " + totalPages);
        String path = "/api/admin/users?category=" + ApiClient.enc(category)
            + "&page=" + page
            + (search.isEmpty() ? "" : "&search=" + ApiClient.enc(search));
        ApiClient.get(act, path, true, new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                JSONArray arr = ApiClient.arr(data, "users");
                int n = count;
                for (int idx = 0; idx < arr.length(); idx++) {
                    JSONObject u = arr.optJSONObject(idx);
                    if (u == null) continue;
                    if (out.length() > 0) out.append("\n\n---\n\n");
                    out.append(userToText(u));
                    n++;
                }
                copyAllUsers(act, screen, category, search, totalPages,
                    page + 1, out, n, btn);
            }
            public void onError(ApiClient.ApiException e) {
                btn.setEnabled(true);
                screen.err(e.getMessage());
            }
        });
    }

    // ---------- user detail ----------
    /** visit != null when opened from Recent visits ("This visit" first). */
    public static Ui.Screen userDetail(final MainActivity act, final JSONObject user,
                                       JSONObject visit) {
        String name = firstNonEmpty(ApiClient.s(user, "name"),
            ApiClient.s(user, "email"), "User");
        final Ui.Screen screen = new Ui.Screen(act, name);
        if (visit != null) {
            screen.subheading("This visit");
            for (String[] row : visitFields(visit)) {
                screen.line(row[0] + ": " + row[1]);
            }
            screen.subheading("User details");
        }
        // Each field its own swipe stop; no per-field copy buttons.
        for (String[] row : userFields(user)) {
            screen.line(row[0] + ": " + row[1]);
        }
        screen.placeStatus();
        final String userId = ApiClient.s(user, "id");
        if (ApiClient.can(act, "copyUsers")) {
            screen.button("Copy full details", new Ui.Action() {
                public void run() {
                    copy(act, screen, userToText(user), "Copied. " + name);
                }
            });
        }
        boolean unverified = statusOf(user).equals("unverified")
            || (user.has("emailVerified") && !ApiClient.b(user, "emailVerified"));
        if (unverified && !statusOf(user).equals("blocked")
                && ApiClient.can(act, "markEmailVerified")) {
            screen.button("Mark email verified, " + name + ", without code",
                new Ui.Action() {
                    public void run() {
                        actOnUser(act, screen,
                            "/api/admin/users/" + ApiClient.enc(userId)
                                + "/mark-email-verified",
                            "Email marked verified. " + name
                                + " is now waiting for approval.");
                    }
                });
        }
        if (!statusOf(user).equals("approved")
                && ApiClient.can(act, "approveUsers")) {
            screen.button("Approve " + name, new Ui.Action() {
                public void run() {
                    actOnUser(act, screen,
                        "/api/admin/users/" + ApiClient.enc(userId) + "/approve",
                        "Approve. " + name);
                }
            });
        }
        if (ApiClient.can(act, "blockUsers")) {
            if (statusOf(user).equals("blocked")) {
                screen.button("Unblock " + name, new Ui.Action() {
                    public void run() {
                        actOnUser(act, screen,
                            "/api/admin/users/" + ApiClient.enc(userId) + "/unblock",
                            "Unblock. " + name);
                    }
                });
            } else {
                screen.button("Block " + name, new Ui.Action() {
                    public void run() {
                        actOnUser(act, screen,
                            "/api/admin/users/" + ApiClient.enc(userId) + "/block",
                            "Block. " + name);
                    }
                });
            }
        }
        if (ApiClient.can(act, "chatModeration")) {
            final boolean[] muted = {ApiClient.b(user, "chatMuted")};
            final Button[] muteBtn = new Button[1];
            muteBtn[0] = screen.button("", new Ui.Action() {
                public void run() {
                    muteBtn[0].setEnabled(false);
                    String path = "/api/admin/chat/users/" + ApiClient.enc(userId)
                        + (muted[0] ? "/unmute" : "/mute");
                    ApiClient.post(act, path, new JSONObject(),
                        new ApiClient.Callback() {
                            public void onOk(JSONObject data) {
                                muted[0] = ApiClient.b(data, "muted");
                                paintMute(muteBtn[0], muted[0], name);
                                muteBtn[0].setEnabled(true);
                                String msg = ApiClient.s(data, "message");
                                screen.ok(msg.isEmpty()
                                    ? muteBtn[0].getText().toString() : msg);
                            }
                            public void onError(ApiClient.ApiException e) {
                                muteBtn[0].setEnabled(true);
                                if (!handle401(act, e)) screen.err(e.getMessage());
                            }
                        });
                }
            });
            paintMute(muteBtn[0], muted[0], name);
        }
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }
    private static void paintMute(Button btn, boolean muted, String name) {
        btn.setText((muted ? "Unmute in public chat, " : "Mute in public chat, ")
            + name);
    }
    private static void actOnUser(final MainActivity act, final Ui.Screen screen,
                                  String path, final String doneMessage) {
        screen.info("Please wait");
        ApiClient.post(act, path, new JSONObject(), new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                String msg = ApiClient.s(data, "message");
                act.navBack();
                act.announceCurrent(msg.isEmpty() ? doneMessage : msg);
            }
            public void onError(ApiClient.ApiException e) {
                if (!handle401(act, e)) screen.err(e.getMessage());
            }
        });
    }

    // ---------- visits ----------
    static List<String[]> visitFields(JSONObject v) {
        String lang = ApiClient.s(v, "language");
        String langName = lang.startsWith("ur") ? "Urdu"
            : lang.startsWith("ar") ? "Arabic"
            : lang.startsWith("hi") ? "Hindi"
            : lang.startsWith("en") ? "English" : lang;
        String osText = joinNonEmpty(" ", ApiClient.s(v, "os"),
            ApiClient.s(v, "os").contains(ApiClient.s(v, "osVersion"))
                ? "" : ApiClient.s(v, "osVersion"));
        String locText = joinNonEmpty(", ", ApiClient.s(v, "city"),
            ApiClient.s(v, "region"), ApiClient.s(v, "country"));
        List<String[]> rows = new ArrayList<String[]>();
        if (!ApiClient.s(v, "userId").isEmpty()) {
            addRow(rows, "Visitor", firstNonEmpty(ApiClient.s(v, "name"),
                ApiClient.s(v, "email"), "Account holder"));
            addRow(rows, "Visitor type", "Account holder");
            addRow(rows, "Visit time", ApiClient.fmtDate(ApiClient.s(v, "visitedAt")));
            addRow(rows, "Status", ApiClient.s(v, "userStatus"));
            addRow(rows, "Registered",
                ApiClient.fmtDate(ApiClient.s(v, "registeredAt")));
            addRow(rows, "Email", ApiClient.s(v, "email"));
        } else {
            addRow(rows, "Visitor", "Guest, no account");
            addRow(rows, "Visit time", ApiClient.fmtDate(ApiClient.s(v, "visitedAt")));
            String company = ApiClient.s(v, "deviceCompany");
            addRow(rows, "Device company", company.isEmpty() ? "Not known" : company);
            String model = ApiClient.s(v, "deviceName");
            addRow(rows, "Device model", model.isEmpty() ? "Not known" : model);
            addRow(rows, "Operating system", osText.isEmpty() ? "Not known" : osText);
            addRow(rows, "App language", langName.isEmpty() ? "Not known" : langName);
            addRow(rows,
                "Approximate location (from internet connection, may show internet company city)",
                locText.isEmpty() ? "Not known" : locText);
            addRow(rows, "App version", ApiClient.s(v, "appVersion"));
        }
        return rows;
    }
    static String visitToText(JSONObject v) {
        StringBuilder sb = new StringBuilder();
        for (String[] row : visitFields(v)) {
            if (sb.length() > 0) sb.append("\n");
            sb.append(row[0]).append(": ").append(row[1]);
        }
        return sb.toString();
    }
    static String visitRowLabel(JSONObject v) {
        String visitTime = ApiClient.fmtDate(ApiClient.s(v, "visitedAt"));
        StringBuilder sb = new StringBuilder();
        if (!ApiClient.s(v, "userId").isEmpty()) {
            sb.append(firstNonEmpty(ApiClient.s(v, "name"),
                ApiClient.s(v, "email"), "Account holder")).append(", account holder");
            if (!visitTime.isEmpty()) sb.append(". Visit time: ").append(visitTime);
            String registered = ApiClient.fmtDate(ApiClient.s(v, "registeredAt"));
            if (!registered.isEmpty()) sb.append(". Registered: ").append(registered);
            String status = ApiClient.s(v, "userStatus");
            if (!status.isEmpty()) sb.append(". Status: ").append(status);
        } else {
            sb.append("Guest, no account");
            if (!visitTime.isEmpty()) sb.append(". Visit time: ").append(visitTime);
            String device = joinNonEmpty(" ", ApiClient.s(v, "deviceCompany"),
                ApiClient.s(v, "deviceCompany").equals(ApiClient.s(v, "deviceName"))
                    ? "" : ApiClient.s(v, "deviceName"));
            if (!device.isEmpty()) sb.append(". Device: ").append(device);
            String loc = joinNonEmpty(", ", ApiClient.s(v, "city"),
                ApiClient.s(v, "country"));
            if (!loc.isEmpty()) sb.append(". Approximate location: ").append(loc);
        }
        return sb.toString();
    }

    public static Ui.Screen visits(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "Recent visits");
        final int[] page = {1};
        final int[] totalPages = {1};
        final int[] total = {0};
        final String[] search = {""};
        final List<JSONObject> visits = new ArrayList<JSONObject>();
        final EditText searchInput = screen.field("Search", Ui.INPUT_TEXT,
            "Exact search only, in all fields. For example, a name, Guest, or a city.");
        final android.widget.LinearLayout listBox =
            new android.widget.LinearLayout(act);
        listBox.setOrientation(android.widget.LinearLayout.VERTICAL);
        final android.widget.TextView pageLine = Ui.lineText(act, "");
        final Ui.Action load = new Ui.Action() {
            public void run() {
                String path = "/api/admin/visits?page=" + page[0]
                    + (search[0].isEmpty() ? ""
                        : "&search=" + ApiClient.enc(search[0]));
                screen.info("Loading, please wait");
                ApiClient.get(act, path, true, new ApiClient.Callback() {
                    public void onOk(JSONObject data) {
                        if (!act.isCurrent(screen)) return;
                        visits.clear();
                        JSONArray arr = ApiClient.arr(data, "visits");
                        for (int idx = 0; idx < arr.length(); idx++) {
                            JSONObject v = arr.optJSONObject(idx);
                            if (v != null) visits.add(v);
                        }
                        totalPages[0] = Math.max(1, data.optInt("totalPages", 1));
                        total[0] = data.optInt("total", visits.size());
                        listBox.removeAllViews();
                        if (visits.isEmpty()) {
                            addLine(act, listBox, search[0].isEmpty()
                                ? "No visits yet."
                                : "No visit matches that exact search.");
                        } else {
                            for (final JSONObject visit : visits) {
                                addButton(act, listBox, visitRowLabel(visit),
                                    new Ui.Action() {
                                        public void run() {
                                            act.navShow(new Ui.Factory() {
                                                public Ui.Screen create() {
                                                    return visitDetail(act, visit);
                                                }
                                            });
                                        }
                                    });
                            }
                        }
                        pageLine.setText(Ui.pageLine(page[0], totalPages[0],
                            total[0], "visits"));
                        screen.info("");
                        screen.announce("Recent visits. "
                            + pageLine.getText() + ".");
                    }
                    public void onError(ApiClient.ApiException e) {
                        if (!act.isCurrent(screen)) return;
                        if (!handle401(act, e)) screen.err(e.getMessage());
                    }
                });
            }
        };
        screen.button("Search", new Ui.Action() {
            public void run() {
                search[0] = searchInput.getText().toString().trim();
                page[0] = 1;
                load.run();
            }
        });
        screen.button("Clear search", new Ui.Action() {
            public void run() {
                searchInput.setText("");
                search[0] = "";
                page[0] = 1;
                load.run();
            }
        });
        screen.subheading("Visits");
        screen.add(listBox);
        listBox.addView(Ui.lineText(act, "Loading, please wait"));
        screen.add(pageLine);
        screen.placeStatus();
        screen.button("Previous page", new Ui.Action() {
            public void run() {
                if (page[0] > 1) { page[0]--; load.run(); }
                else screen.announce(pageLine.getText().toString());
            }
        });
        screen.button("Next page", new Ui.Action() {
            public void run() {
                if (page[0] < totalPages[0]) { page[0]++; load.run(); }
                else screen.announce("Page " + page[0] + " of " + totalPages[0]
                    + ". This is the last page.");
            }
        });
        final EditText jump = screen.field("Jump to page number", Ui.INPUT_NUMBER);
        screen.button("Go to page", new Ui.Action() {
            public void run() {
                int target;
                try { target = Integer.parseInt(jump.getText().toString().trim()); }
                catch (Exception e) { target = 0; }
                if (target < 1 || target > totalPages[0]) {
                    screen.err("Page 1 of " + totalPages[0]
                        + ". Type a page number in that range.");
                    return;
                }
                page[0] = target;
                load.run();
            }
        });
        if (ApiClient.can(act, "copyUsers")) {
            screen.subheading("Copy");
            screen.button("Copy this page, 20 visits", new Ui.Action() {
                public void run() {
                    StringBuilder sb = new StringBuilder();
                    for (JSONObject v : visits) {
                        if (sb.length() > 0) sb.append("\n\n---\n\n");
                        sb.append(visitToText(v));
                    }
                    copy(act, screen, sb.toString(),
                        "Copied. " + visits.size() + " visits.");
                }
            });
            final Button[] copyAll = new Button[1];
            copyAll[0] = screen.button("Copy all visits", new Ui.Action() {
                public void run() {
                    copyAll[0].setEnabled(false);
                    copyAllVisits(act, screen, search[0], totalPages[0], 1,
                        new StringBuilder(), 0, copyAll[0]);
                }
            });
        }
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        screen.onResume = new Runnable() {
            public void run() { load.run(); }
        };
        load.run();
        return screen;
    }
    private static void copyAllVisits(final MainActivity act, final Ui.Screen screen,
                                      final String search, final int totalPages,
                                      final int page, final StringBuilder out,
                                      final int count, final Button btn) {
        if (page > totalPages) {
            btn.setEnabled(true);
            copy(act, screen, out.toString(), "Copied. " + count + " visits.");
            return;
        }
        screen.announce("Copying page " + page + " of " + totalPages);
        String path = "/api/admin/visits?page=" + page
            + (search.isEmpty() ? "" : "&search=" + ApiClient.enc(search));
        ApiClient.get(act, path, true, new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                JSONArray arr = ApiClient.arr(data, "visits");
                int n = count;
                for (int idx = 0; idx < arr.length(); idx++) {
                    JSONObject v = arr.optJSONObject(idx);
                    if (v == null) continue;
                    if (out.length() > 0) out.append("\n\n---\n\n");
                    out.append(visitToText(v));
                    n++;
                }
                copyAllVisits(act, screen, search, totalPages, page + 1, out, n, btn);
            }
            public void onError(ApiClient.ApiException e) {
                btn.setEnabled(true);
                screen.err(e.getMessage());
            }
        });
    }

    public static Ui.Screen visitDetail(final MainActivity act,
                                        final JSONObject visit) {
        String userId = ApiClient.s(visit, "userId");
        if (userId.isEmpty()) {
            Ui.Screen screen = new Ui.Screen(act, "Guest visitor");
            screen.subheading("This visit");
            for (String[] row : visitFields(visit)) {
                screen.line(row[0] + ": " + row[1]);
            }
            screen.placeStatus();
            if (ApiClient.can(act, "copyUsers")) {
                final Ui.Screen guestScreen = screen;
                screen.button("Copy full details", new Ui.Action() {
                    public void run() {
                        copy(act, guestScreen, visitToText(visit),
                            "Copied. Guest visit.");
                    }
                });
            }
            screen.button("Back", new Ui.Action() {
                public void run() { act.navBack(); }
            });
            return screen;
        }
        String who = firstNonEmpty(ApiClient.s(visit, "name"),
            ApiClient.s(visit, "email"), "Account holder");
        final Ui.Screen screen = new Ui.Screen(act, who);
        screen.line("Loading, please wait");
        screen.placeStatus();
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        ApiClient.get(act, "/api/admin/users/" + ApiClient.enc(userId), true,
            new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    if (!act.isCurrent(screen)) return;
                    JSONObject user = ApiClient.obj(data, "user");
                    Ui.Screen detail = userDetail(act, user, visit);
                    act.replaceCurrent(detail);
                    detail.announce(who + ". Visit time: "
                        + ApiClient.fmtDate(ApiClient.s(visit, "visitedAt")));
                }
                public void onError(ApiClient.ApiException e) {
                    if (!act.isCurrent(screen)) return;
                    if (!handle401(act, e)) screen.err(e.getMessage());
                }
            });
        return screen;
    }

    // ---------- chat ----------
    public static Ui.Screen chatHub(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "Chat");
        final Button threadsBtn = screen.button("Admin team messages",
            new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() { return chatThreads(act); }
                    });
                }
            });
        ApiClient.get(act, "/api/admin/chat/threads", true, new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                int n = ApiClient.i(data, "unreadTotal");
                if (n > 0 && act.isCurrent(screen)) {
                    threadsBtn.setText("Admin team messages, " + n + " unread");
                }
            }
            public void onError(ApiClient.ApiException e) { /* plain label */ }
        });
        screen.button("Public chat moderation", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() { return publicChatModeration(act); }
                });
            }
        });
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }

    public static Ui.Screen chatThreads(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "Admin team messages");
        final android.widget.LinearLayout listBox =
            new android.widget.LinearLayout(act);
        listBox.setOrientation(android.widget.LinearLayout.VERTICAL);
        screen.add(listBox);
        listBox.addView(Ui.lineText(act, "Loading, please wait"));
        screen.placeStatus();
        final boolean[] stopped = {false};
        final Ui.Action load = new Ui.Action() {
            public void run() { loadThreads(act, screen, listBox, stopped, false); }
        };
        screen.button("Refresh messages", new Ui.Action() {
            public void run() { loadThreads(act, screen, listBox, stopped, true); }
        });
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        final Handler handler = new Handler(Looper.getMainLooper());
        final Runnable[] poll = new Runnable[1];
        poll[0] = new Runnable() {
            public void run() {
                if (stopped[0]) return;
                if (act.isCurrent(screen)) load.run();
                handler.postDelayed(poll[0], 30000);
            }
        };
        handler.postDelayed(poll[0], 30000);
        screen.onHide = new Runnable() {
            public void run() {
                stopped[0] = true;
                handler.removeCallbacks(poll[0]);
            }
        };
        load.run();
        return screen;
    }
    private static void loadThreads(final MainActivity act, final Ui.Screen screen,
                                    final android.widget.LinearLayout listBox,
                                    final boolean[] stopped,
                                    final boolean announceIt) {
        ApiClient.get(act, "/api/admin/chat/threads", true, new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                if (stopped[0] || !act.isCurrent(screen)) return;
                JSONArray threads = ApiClient.arr(data, "threads");
                listBox.removeAllViews();
                if (threads.length() == 0) {
                    listBox.addView(Ui.lineText(act,
                        "No messages from members yet."));
                } else {
                    for (int idx = 0; idx < threads.length(); idx++) {
                        final JSONObject thread = threads.optJSONObject(idx);
                        if (thread == null) continue;
                        String label = ApiClient.s(thread, "name")
                            + ", last message "
                            + ApiClient.fmtDate(ApiClient.s(thread, "lastMessageAt"));
                        int unread = ApiClient.i(thread, "unread");
                        if (unread > 0) label += ", " + unread + " unread";
                        if (ApiClient.b(thread, "muted")) {
                            label += ", muted in public chat";
                        }
                        addButton(act, listBox, label, new Ui.Action() {
                            public void run() {
                                act.navShow(new Ui.Factory() {
                                    public Ui.Screen create() {
                                        return chatThread(act, thread);
                                    }
                                });
                            }
                        });
                    }
                }
                if (announceIt) {
                    screen.announce(threads.length() + " Admin team messages");
                }
            }
            public void onError(ApiClient.ApiException e) {
                if (stopped[0] || !act.isCurrent(screen)) return;
                if (!handle401(act, e)) screen.err(e.getMessage());
            }
        });
    }

    public static Ui.Screen chatThread(final MainActivity act,
                                       final JSONObject thread) {
        final String userId = ApiClient.s(thread, "userId");
        final String userName = firstNonEmpty(ApiClient.s(thread, "name"), "Member");
        final Ui.Screen screen = new Ui.Screen(act, userName);
        final Button[] olderBtn = new Button[1];
        olderBtn[0] = screen.button("Load older messages", new Ui.Action() {
            public void run() {
                loadOlderThread(act, screen, userId, userName);
            }
        });
        olderBtn[0].setVisibility(View.GONE);
        final android.widget.TextView anchor = Ui.lineText(act, "");
        anchor.setVisibility(View.GONE);
        screen.add(anchor);
        final EditText reply = screen.field("Reply to " + userName,
            Ui.INPUT_MULTILINE, "Maximum 1000 characters.");
        screen.placeStatus();
        final Button[] sendBtn = new Button[1];
        sendBtn[0] = screen.button("Send reply, " + userName, new Ui.Action() {
            public void run() {
                String text = reply.getText().toString().trim();
                if (text.isEmpty()) {
                    screen.err("Write a message first.");
                    reply.requestFocus();
                    return;
                }
                sendBtn[0].setEnabled(false);
                ApiClient.post(act,
                    "/api/admin/chat/threads/" + ApiClient.enc(userId) + "/reply",
                    ApiClient.body("body", text), new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            sendBtn[0].setEnabled(true);
                            reply.setText("");
                            JSONObject msg = ApiClient.obj(data, "message");
                            if (msg.length() > 0) {
                                appendThreadMessages(act, screen, anchor, userName,
                                    single(msg), false);
                            }
                            screen.ok("Message sent.");
                            reply.requestFocus();
                        }
                        public void onError(ApiClient.ApiException e) {
                            sendBtn[0].setEnabled(true);
                            if (!handle401(act, e)) screen.err(e.getMessage());
                        }
                    });
            }
        });
        final boolean[] muted = {ApiClient.b(thread, "muted")};
        final Button[] muteBtn = new Button[1];
        muteBtn[0] = screen.button("", new Ui.Action() {
            public void run() {
                muteBtn[0].setEnabled(false);
                String path = "/api/admin/chat/users/" + ApiClient.enc(userId)
                    + (muted[0] ? "/unmute" : "/mute");
                ApiClient.post(act, path, new JSONObject(), new ApiClient.Callback() {
                    public void onOk(JSONObject data) {
                        muted[0] = ApiClient.b(data, "muted");
                        paintMute(muteBtn[0], muted[0], userName);
                        muteBtn[0].setEnabled(true);
                        String msg = ApiClient.s(data, "message");
                        screen.ok(msg.isEmpty()
                            ? muteBtn[0].getText().toString() : msg);
                    }
                    public void onError(ApiClient.ApiException e) {
                        muteBtn[0].setEnabled(true);
                        if (!handle401(act, e)) screen.err(e.getMessage());
                    }
                });
            }
        });
        paintMute(muteBtn[0], muted[0], userName);
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });

        ThreadState state = new ThreadState();
        state.anchor = anchor;
        state.olderBtn = olderBtn[0];
        threadState.put(screen, state);
        screen.info("Loading, please wait");
        ApiClient.get(act, "/api/admin/chat/threads/" + ApiClient.enc(userId),
            true, new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    if (!act.isCurrent(screen)) return;
                    appendThreadMessages(act, screen, anchor, userName,
                        ApiClient.arr(data, "messages"), false);
                    state.hasOlder = ApiClient.b(data, "hasOlder");
                    olderBtn[0].setVisibility(
                        state.hasOlder ? View.VISIBLE : View.GONE);
                    muted[0] = ApiClient.b(data, "muted");
                    paintMute(muteBtn[0], muted[0], userName);
                    if (state.seen.isEmpty()) {
                        android.widget.TextView empty = Ui.lineText(act,
                            "No messages from members yet.");
                        state.emptyView = empty;
                        screen.insertAt(screen.root.indexOfChild(anchor), empty);
                    }
                    screen.info("");
                }
                public void onError(ApiClient.ApiException e) {
                    if (!act.isCurrent(screen)) return;
                    if (!handle401(act, e)) screen.err(e.getMessage());
                }
            });
        final Handler handler = new Handler(Looper.getMainLooper());
        final Runnable[] poll = new Runnable[1];
        poll[0] = new Runnable() {
            public void run() {
                if (state.stopped) return;
                if (state.lastSeq > 0 && act.isCurrent(screen)) {
                    ApiClient.get(act, "/api/admin/chat/threads/"
                            + ApiClient.enc(userId) + "?after=" + state.lastSeq,
                        true, new ApiClient.Callback() {
                            public void onOk(JSONObject data) {
                                if (state.stopped || !act.isCurrent(screen)) return;
                                appendThreadMessages(act, screen, anchor, userName,
                                    ApiClient.arr(data, "messages"), true);
                            }
                            public void onError(ApiClient.ApiException e) {
                                /* silent retry */
                            }
                        });
                }
                handler.postDelayed(poll[0], 10000);
            }
        };
        handler.postDelayed(poll[0], 10000);
        screen.onHide = new Runnable() {
            public void run() {
                state.stopped = true;
                handler.removeCallbacks(poll[0]);
                threadState.remove(screen);
            }
        };
        return screen;
    }
    static final class ThreadState {
        final Set<String> seen = new HashSet<String>();
        long firstSeq = -1;
        long lastSeq = 0;
        boolean hasOlder;
        boolean stopped;
        View anchor;
        View emptyView;
        View firstMessageView;
        Button olderBtn;
    }
    private static final java.util.Map<Ui.Screen, ThreadState> threadState =
        new java.util.WeakHashMap<Ui.Screen, ThreadState>();
    private static JSONArray single(JSONObject msg) {
        JSONArray a = new JSONArray();
        a.put(msg);
        return a;
    }
    private static int appendThreadMessages(MainActivity act, Ui.Screen screen,
                                            View anchor, String userName,
                                            JSONArray messages,
                                            boolean announceNew) {
        ThreadState state = threadState.get(screen);
        if (state == null) return 0;
        int added = 0;
        boolean fromUser = false;
        for (int idx = 0; idx < messages.length(); idx++) {
            JSONObject m = messages.optJSONObject(idx);
            if (m == null) continue;
            String id = ApiClient.s(m, "id");
            if (!id.isEmpty() && state.seen.contains(id)) continue;
            if (!id.isEmpty()) state.seen.add(id);
            long seq = m.optLong("seq", 0);
            if (state.firstSeq < 0 || seq < state.firstSeq) state.firstSeq = seq;
            if (seq > state.lastSeq) state.lastSeq = seq;
            String who = "admin".equals(ApiClient.s(m, "senderType"))
                ? "Admin team" : userName;
            if (!"admin".equals(ApiClient.s(m, "senderType"))) fromUser = true;
            android.widget.TextView line = Ui.lineText(act, who + ", "
                + ApiClient.fmtDate(ApiClient.s(m, "createdAt"))
                + ": " + ApiClient.s(m, "body"));
            screen.insertAt(screen.root.indexOfChild(anchor), line);
            if (state.firstMessageView == null) state.firstMessageView = line;
            added++;
        }
        if (added > 0) {
            if (state.emptyView != null) {
                screen.remove(state.emptyView);
                state.emptyView = null;
            }
            if (announceNew && fromUser) {
                screen.announce("New message from " + userName);
            }
        }
        return added;
    }
    private static void loadOlderThread(final MainActivity act,
                                        final Ui.Screen screen,
                                        final String userId,
                                        final String userName) {
        final ThreadState state = threadState.get(screen);
        if (state == null || !state.hasOlder || state.firstSeq < 0) return;
        state.olderBtn.setEnabled(false);
        ApiClient.get(act, "/api/admin/chat/threads/" + ApiClient.enc(userId)
                + "?before=" + state.firstSeq, true, new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                state.olderBtn.setEnabled(true);
                if (!act.isCurrent(screen)) return;
                JSONArray messages = ApiClient.arr(data, "messages");
                int added = 0;
                for (int idx = 0; idx < messages.length(); idx++) {
                    JSONObject m = messages.optJSONObject(idx);
                    if (m == null) continue;
                    String id = ApiClient.s(m, "id");
                    if (!id.isEmpty() && state.seen.contains(id)) continue;
                    if (!id.isEmpty()) state.seen.add(id);
                    long seq = m.optLong("seq", 0);
                    if (seq < state.firstSeq) state.firstSeq = seq;
                    String who = "admin".equals(ApiClient.s(m, "senderType"))
                        ? "Admin team" : userName;
                    android.widget.TextView line = Ui.lineText(act, who + ", "
                        + ApiClient.fmtDate(ApiClient.s(m, "createdAt"))
                        + ": " + ApiClient.s(m, "body"));
                    int at = state.firstMessageView == null
                        ? screen.root.indexOfChild(state.anchor)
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
                if (!handle401(act, e)) screen.err(e.getMessage());
            }
        });
    }

    public static Ui.Screen publicChatModeration(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "Public chat moderation");
        final Button[] olderBtn = new Button[1];
        olderBtn[0] = screen.button("Load older messages", new Ui.Action() {
            public void run() { loadOlderModeration(act, screen); }
        });
        olderBtn[0].setVisibility(View.GONE);
        final android.widget.TextView anchor = Ui.lineText(act, "");
        anchor.setVisibility(View.GONE);
        screen.add(anchor);
        screen.placeStatus();
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        ThreadState state = new ThreadState();
        state.anchor = anchor;
        state.olderBtn = olderBtn[0];
        threadState.put(screen, state);
        screen.info("Loading, please wait");
        ApiClient.get(act, "/api/admin/chat/public", true, new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                if (!act.isCurrent(screen)) return;
                appendModeration(act, screen, anchor,
                    ApiClient.arr(data, "messages"), false);
                state.hasOlder = ApiClient.b(data, "hasOlder");
                olderBtn[0].setVisibility(state.hasOlder ? View.VISIBLE : View.GONE);
                if (state.seen.isEmpty()) {
                    android.widget.TextView empty = Ui.lineText(act,
                        "No messages yet. Write the first message.");
                    state.emptyView = empty;
                    screen.insertAt(screen.root.indexOfChild(anchor), empty);
                }
                screen.info("");
            }
            public void onError(ApiClient.ApiException e) {
                if (!act.isCurrent(screen)) return;
                if (!handle401(act, e)) screen.err(e.getMessage());
            }
        });
        final Handler handler = new Handler(Looper.getMainLooper());
        final Runnable[] poll = new Runnable[1];
        poll[0] = new Runnable() {
            public void run() {
                if (state.stopped) return;
                if (state.lastSeq > 0 && act.isCurrent(screen)) {
                    ApiClient.get(act,
                        "/api/admin/chat/public?after=" + state.lastSeq, true,
                        new ApiClient.Callback() {
                            public void onOk(JSONObject data) {
                                if (state.stopped || !act.isCurrent(screen)) return;
                                appendModeration(act, screen, anchor,
                                    ApiClient.arr(data, "messages"), true);
                            }
                            public void onError(ApiClient.ApiException e) {
                                /* silent retry */
                            }
                        });
                }
                handler.postDelayed(poll[0], 10000);
            }
        };
        handler.postDelayed(poll[0], 10000);
        screen.onHide = new Runnable() {
            public void run() {
                state.stopped = true;
                handler.removeCallbacks(poll[0]);
                threadState.remove(screen);
            }
        };
        return screen;
    }
    private static int appendModeration(final MainActivity act,
                                        final Ui.Screen screen, View anchor,
                                        JSONArray messages, boolean announceNew) {
        ThreadState state = threadState.get(screen);
        if (state == null) return 0;
        int added = 0;
        String lastName = "";
        for (int idx = 0; idx < messages.length(); idx++) {
            final JSONObject m = messages.optJSONObject(idx);
            if (m == null) continue;
            String id = ApiClient.s(m, "id");
            if (!id.isEmpty() && state.seen.contains(id)) continue;
            if (!id.isEmpty()) state.seen.add(id);
            long seq = m.optLong("seq", 0);
            if (state.firstSeq < 0 || seq < state.firstSeq) state.firstSeq = seq;
            if (seq > state.lastSeq) state.lastSeq = seq;
            final android.widget.LinearLayout block =
                new android.widget.LinearLayout(act);
            block.setOrientation(android.widget.LinearLayout.VERTICAL);
            String name = firstNonEmpty(ApiClient.s(m, "name"), "Member");
            String label = name
                + (ApiClient.b(m, "muted") ? ", muted in public chat" : "")
                + ", " + ApiClient.fmtDate(ApiClient.s(m, "createdAt"))
                + ": " + ApiClient.s(m, "body");
            block.addView(Ui.lineText(act, label), topParams(act, 14));
            final boolean[] armed = {false};
            final Button[] delBtn = new Button[1];
            delBtn[0] = addButton(act, block, "Delete message from " + name,
                new Ui.Action() {
                    public void run() {
                        if (!armed[0]) {
                            armed[0] = true;
                            delBtn[0].setText(
                                "Tap again to confirm deleting this message from, "
                                    + name);
                            screen.announce(delBtn[0].getText().toString());
                            return;
                        }
                        delBtn[0].setEnabled(false);
                        ApiClient.post(act, "/api/admin/chat/public/"
                                + ApiClient.enc(ApiClient.s(m, "id")) + "/delete",
                            new JSONObject(), new ApiClient.Callback() {
                                public void onOk(JSONObject data) {
                                    screen.remove(block);
                                    screen.ok("Message deleted.");
                                }
                                public void onError(ApiClient.ApiException e) {
                                    delBtn[0].setEnabled(true);
                                    if (!handle401(act, e)) {
                                        screen.err(e.getMessage());
                                    }
                                }
                            });
                    }
                });
            final boolean[] muted = {ApiClient.b(m, "muted")};
            final Button[] muteBtn = new Button[1];
            muteBtn[0] = addButton(act, block, "", new Ui.Action() {
                public void run() {
                    muteBtn[0].setEnabled(false);
                    String path = "/api/admin/chat/users/"
                        + ApiClient.enc(ApiClient.s(m, "userId"))
                        + (muted[0] ? "/unmute" : "/mute");
                    ApiClient.post(act, path, new JSONObject(),
                        new ApiClient.Callback() {
                            public void onOk(JSONObject data) {
                                muted[0] = ApiClient.b(data, "muted");
                                paintMute(muteBtn[0], muted[0], name);
                                muteBtn[0].setEnabled(true);
                                String msg = ApiClient.s(data, "message");
                                screen.ok(msg.isEmpty()
                                    ? muteBtn[0].getText().toString() : msg);
                            }
                            public void onError(ApiClient.ApiException e) {
                                muteBtn[0].setEnabled(true);
                                if (!handle401(act, e)) screen.err(e.getMessage());
                            }
                        });
                }
            });
            paintMute(muteBtn[0], muted[0], name);
            screen.insertAt(screen.root.indexOfChild(anchor), block);
            if (state.firstMessageView == null) state.firstMessageView = block;
            lastName = name;
            added++;
        }
        if (added > 0) {
            if (state.emptyView != null) {
                screen.remove(state.emptyView);
                state.emptyView = null;
            }
            if (announceNew && !lastName.isEmpty()) {
                screen.announce("New message from " + lastName);
            }
        }
        return added;
    }
    private static void loadOlderModeration(final MainActivity act,
                                            final Ui.Screen screen) {
        final ThreadState state = threadState.get(screen);
        if (state == null || !state.hasOlder || state.firstSeq < 0) return;
        state.olderBtn.setEnabled(false);
        ApiClient.get(act, "/api/admin/chat/public?before=" + state.firstSeq, true,
            new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    state.olderBtn.setEnabled(true);
                    if (!act.isCurrent(screen)) return;
                    // Older blocks go before the first shown block: reuse
                    // append with the first block as the anchor.
                    View anchor = state.firstMessageView == null
                        ? state.anchor : state.firstMessageView;
                    int before = state.seen.size();
                    appendModeration(act, screen, anchor,
                        ApiClient.arr(data, "messages"), false);
                    int addedCount = state.seen.size() - before;
                    if (addedCount > 0) {
                        int anchorIndex = screen.root.indexOfChild(anchor);
                        if (anchorIndex >= addedCount) {
                            state.firstMessageView =
                                screen.root.getChildAt(anchorIndex - addedCount);
                        }
                    }
                    state.hasOlder = ApiClient.b(data, "hasOlder");
                    state.olderBtn.setVisibility(
                        state.hasOlder ? View.VISIBLE : View.GONE);
                    screen.announce((state.seen.size() - before)
                        + " older messages loaded.");
                }
                public void onError(ApiClient.ApiException e) {
                    state.olderBtn.setEnabled(true);
                    if (!handle401(act, e)) screen.err(e.getMessage());
                }
            });
    }

    // ---------- email settings ----------
    public static Ui.Screen emailSettings(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "Email settings");
        screen.line("Paste your Brevo API key here once and tap Save. "
            + "Registration and password-reset codes will then be sent by the "
            + "server, even when your phone is off. The saved key is never "
            + "shown here, and leaving the field empty never erases it.");
        final EditText keyInput = screen.field(
            "Brevo API key (paste the key here)", Ui.INPUT_PASSWORD,
            "Sender name is BCW. The test email goes to your admin email. "
                + "Leave empty to keep the saved key.");
        final EditText senderInput = screen.field(
            "Sender email (mail is sent from this address)", Ui.INPUT_EMAIL,
            "This address must be verified once in Brevo as a sender. "
                + "Verification is one-time only; after that, all future mail "
                + "works. Change it only if you want mail sent from a "
                + "different address.");
        screen.placeStatus();
        final Button[] saveBtn = new Button[1];
        saveBtn[0] = screen.button("Save", new Ui.Action() {
            public void run() {
                String key = keyInput.getText().toString().trim();
                saveBtn[0].setEnabled(false);
                screen.info("Saving, please wait");
                ApiClient.post(act, "/api/admin/email-settings",
                    ApiClient.body("brevoApiKey", key,
                        "senderEmail", senderInput.getText().toString().trim()),
                    new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            saveBtn[0].setEnabled(true);
                            keyInput.setText("");
                            screen.ok(describeEmail(data));
                        }
                        public void onError(ApiClient.ApiException e) {
                            saveBtn[0].setEnabled(true);
                            if (!handle401(act, e)) screen.err(e.getMessage());
                        }
                    });
            }
        });
        final Button[] testBtn = new Button[1];
        testBtn[0] = screen.button("Send test email", new Ui.Action() {
            public void run() {
                testBtn[0].setEnabled(false);
                screen.info("Sending test email, please wait");
                ApiClient.post(act, "/api/admin/test-email", new JSONObject(),
                    new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            testBtn[0].setEnabled(true);
                            String msg = ApiClient.s(data, "message");
                            screen.ok(msg.isEmpty()
                                ? "Brevo accepted the test email. Accepted is not "
                                    + "the same as delivered. Wait one minute, "
                                    + "then tap Check email delivery."
                                : msg);
                        }
                        public void onError(ApiClient.ApiException e) {
                            testBtn[0].setEnabled(true);
                            if (!handle401(act, e)) screen.err(e.getMessage());
                        }
                    });
            }
        });
        final android.widget.LinearLayout diagBox =
            new android.widget.LinearLayout(act);
        diagBox.setOrientation(android.widget.LinearLayout.VERTICAL);
        final Button[] checkBtn = new Button[1];
        checkBtn[0] = screen.button("Check email delivery", new Ui.Action() {
            public void run() {
                checkBtn[0].setEnabled(false);
                screen.info("Checking email delivery, please wait");
                ApiClient.get(act, "/api/admin/email-diagnostics", true,
                    new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            checkBtn[0].setEnabled(true);
                            JSONObject d = ApiClient.obj(data, "diagnostics");
                            JSONArray lines = ApiClient.arr(d, "lines");
                            JSONArray emails = ApiClient.arr(d, "recentEmails");
                            diagBox.removeAllViews();
                            addSub(act, diagBox, "Email delivery check");
                            for (int idx = 0; idx < lines.length(); idx++) {
                                String line = lines.optString(idx, "");
                                if (!line.isEmpty()) addLine(act, diagBox, line);
                            }
                            if (emails.length() > 0) {
                                addSub(act, diagBox,
                                    "Recent emails, total " + emails.length()
                                        + " emails");
                                for (int idx = 0; idx < emails.length(); idx++) {
                                    JSONObject e = emails.optJSONObject(idx);
                                    if (e == null) continue;
                                    String text = firstNonEmpty(
                                            ApiClient.s(e, "recipient"),
                                            "Unknown recipient")
                                        + ", " + firstNonEmpty(
                                            ApiClient.s(e, "subject"), "No subject")
                                        + ", " + firstNonEmpty(
                                            ApiClient.s(e, "statusLabel"),
                                            ApiClient.s(e, "status"), "Unknown")
                                        + ", " + firstNonEmpty(
                                            ApiClient.s(e, "timePkt"),
                                            ApiClient.s(e, "date"));
                                    String reason = ApiClient.s(e, "reason");
                                    if (!reason.isEmpty()) {
                                        text += ". Reason: " + reason;
                                    }
                                    addLine(act, diagBox, text);
                                }
                            } else {
                                addLine(act, diagBox,
                                    "No recent emails found in the last 7 days.");
                            }
                            String next = ApiClient.s(d, "nextStep");
                            if (!next.isEmpty()) addLine(act, diagBox, next);
                            String first = lines.length() > 0
                                ? lines.optString(0, "") : "";
                            screen.ok("Email delivery check finished. "
                                + emails.length()
                                + " recent emails listed below. " + first);
                        }
                        public void onError(ApiClient.ApiException e) {
                            checkBtn[0].setEnabled(true);
                            if (!handle401(act, e)) screen.err(e.getMessage());
                        }
                    });
            }
        });
        screen.add(diagBox);
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        ApiClient.get(act, "/api/admin/email-settings", true,
            new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    if (!act.isCurrent(screen)) return;
                    String sender = ApiClient.s(ApiClient.obj(data, "email"),
                        "senderEmail");
                    if (!sender.isEmpty()) senderInput.setText(sender);
                    screen.statusQuiet(describeEmail(data));
                }
                public void onError(ApiClient.ApiException e) {
                    if (!act.isCurrent(screen)) return;
                    if (!handle401(act, e)) screen.err(e.getMessage());
                }
            });
        return screen;
    }
    private static String describeEmail(JSONObject data) {
        String msg = ApiClient.s(data, "message");
        if (!msg.isEmpty()) return msg;
        return ApiClient.b(ApiClient.obj(data, "email"), "configured")
            ? "Email verification is on. The key is saved. Now send a test "
                + "email; it will go to your admin email."
            : "Email is not set up yet. Paste your Brevo API key and tap Save.";
    }

    // ---------- announcements / settings ----------
    public static Ui.Screen settings(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "Announcements and settings");
        screen.line("Loading, please wait");
        ApiClient.get(act, "/api/admin/settings", true, new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                if (!act.isCurrent(screen)) return;
                JSONObject s = ApiClient.obj(data, "settings");
                Ui.Screen fresh = settingsLoaded(act,
                    ApiClient.s(s, "announcementTitle"),
                    ApiClient.s(s, "announcementBody"),
                    !s.has("emailVerificationEnabled")
                        || ApiClient.b(s, "emailVerificationEnabled"));
                act.replaceCurrent(fresh);
            }
            public void onError(ApiClient.ApiException e) {
                if (!act.isCurrent(screen)) return;
                if (!handle401(act, e)) screen.err(e.getMessage());
            }
        });
        screen.placeStatus();
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }
    private static Ui.Screen settingsLoaded(final MainActivity act, String title,
                                            String bodyText, boolean verifyOn) {
        final Ui.Screen screen = new Ui.Screen(act, "Announcements and settings");
        screen.subheading("Announcement for users");
        final EditText annTitle = screen.field("Announcement title", Ui.INPUT_TEXT);
        annTitle.setText(title);
        final EditText annBody = screen.field("Announcement message",
            Ui.INPUT_MULTILINE);
        annBody.setText(bodyText);
        screen.subheading("Email verification");
        final CheckBox verifyBox = screen.check("Email verification", verifyOn);
        screen.hint("The Brevo API key is set in Email settings, from the main "
            + "admin screen.");
        screen.placeStatus();
        final Button[] saveBtn = new Button[1];
        saveBtn[0] = screen.button("Save settings", new Ui.Action() {
            public void run() {
                saveBtn[0].setEnabled(false);
                JSONObject payload = ApiClient.body(
                    "announcementTitle", annTitle.getText().toString().trim(),
                    "announcementBody", annBody.getText().toString().trim(),
                    "emailVerificationEnabled", verifyBox.isChecked());
                ApiClient.call(act, "PUT", "/api/admin/settings", payload, true,
                    new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            saveBtn[0].setEnabled(true);
                            screen.ok("Settings saved.");
                        }
                        public void onError(ApiClient.ApiException e) {
                            saveBtn[0].setEnabled(true);
                            if (!handle401(act, e)) screen.err(e.getMessage());
                        }
                    });
            }
        });
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }

    // ---------- recovery key ----------
    public static Ui.Screen recoveryKey(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "Set my recovery key");
        screen.line("Choose a long, memorable phrase that only you know. "
            + "Do not use the app name or anything another person could guess. "
            + "Type it here only; never send it to anyone.");
        final EditText current = screen.field(
            "Current admin password", Ui.INPUT_PASSWORD);
        final EditText key = screen.field("New recovery key", Ui.INPUT_PASSWORD,
            "At least 12 characters.");
        final EditText confirm = screen.field(
            "Type the new recovery key again", Ui.INPUT_PASSWORD);
        screen.placeStatus();
        final Button[] btn = new Button[1];
        btn[0] = screen.button("Set my recovery key", new Ui.Action() {
            public void run() {
                String cur = current.getText().toString();
                String rec = key.getText().toString();
                if (cur.isEmpty()) {
                    screen.err("Enter your current admin password.");
                    return;
                }
                if (rec.length() < 12) {
                    screen.err("Recovery key is too short. Use a long phrase "
                        + "only you know, at least 12 characters.");
                    return;
                }
                if (!rec.equals(confirm.getText().toString())) {
                    screen.err("Recovery key and confirmation do not match.");
                    return;
                }
                btn[0].setEnabled(false);
                ApiClient.post(act, "/api/admin/recovery-key",
                    ApiClient.body("currentPassword", cur, "recoveryKey", rec),
                    new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            btn[0].setEnabled(true);
                            current.setText("");
                            key.setText("");
                            confirm.setText("");
                            screen.ok("Recovery key saved. Keep it safe; "
                                + "it is not stored in this app.");
                        }
                        public void onError(ApiClient.ApiException e) {
                            btn[0].setEnabled(true);
                            if (!handle401(act, e)) screen.err(e.getMessage());
                        }
                    });
            }
        });
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }

    // ---------- admin team ----------
    private static List<CheckBox> rightsCheckboxes(Ui.Screen screen,
                                                   JSONObject current) {
        List<CheckBox> boxes = new ArrayList<CheckBox>();
        for (String[] def : PERMISSIONS) {
            boolean checked = current != null && current.has(def[0])
                ? current.optBoolean(def[0], false)
                : "1".equals(def[2]);
            boxes.add(screen.check(def[1], checked));
        }
        return boxes;
    }
    private static JSONObject readRights(List<CheckBox> boxes) {
        JSONObject perms = new JSONObject();
        for (int idx = 0; idx < PERMISSIONS.length; idx++) {
            try { perms.put(PERMISSIONS[idx][0], boxes.get(idx).isChecked()); }
            catch (Exception ignored) {}
        }
        return perms;
    }
    private static String adminRowLabel(JSONObject a) {
        return ApiClient.s(a, "email") + ", "
            + ("owner".equals(ApiClient.s(a, "role")) ? "owner" : "team admin")
            + ", " + ("disabled".equals(ApiClient.s(a, "status"))
                ? "disabled" : "active");
    }

    public static Ui.Screen team(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "Admin team");
        screen.hint("Give the team member the BCW Admin app and this temporary "
            + "password. On first log in they must set their own password. "
            + "No setup code is needed again.");
        final android.widget.LinearLayout listBox =
            new android.widget.LinearLayout(act);
        listBox.setOrientation(android.widget.LinearLayout.VERTICAL);
        screen.add(listBox);
        listBox.addView(Ui.lineText(act, "Loading, please wait"));
        screen.subheading("Add admin");
        final EditText email = screen.field("Team member email", Ui.INPUT_EMAIL);
        final EditText temp = screen.field("Temporary password", Ui.INPUT_PASSWORD,
            "Password must be at least 8 characters long.");
        final EditText temp2 = screen.field(
            "Repeat temporary password", Ui.INPUT_PASSWORD);
        screen.subheading("Rights for this admin");
        screen.hint("Turn each right on or off. You can change these later: "
            + "tap the admin, then Rights.");
        final List<CheckBox> rights = rightsCheckboxes(screen, null);
        screen.placeStatus();
        final Button[] addBtn = new Button[1];
        addBtn[0] = screen.button("Add admin", new Ui.Action() {
            public void run() {
                String em = email.getText().toString().trim();
                String pass = temp.getText().toString();
                if (em.isEmpty() || pass.isEmpty()) {
                    screen.err("Team member email. Temporary password.");
                    return;
                }
                if (!pass.equals(temp2.getText().toString())) {
                    screen.err("The two admin passwords do not match. "
                        + "Please type them again.");
                    return;
                }
                addBtn[0].setEnabled(false);
                ApiClient.post(act, "/api/admin/admins",
                    ApiClient.body("email", em, "temporaryPassword", pass,
                        "permissions", readRights(rights)),
                    new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            addBtn[0].setEnabled(true);
                            email.setText("");
                            temp.setText("");
                            temp2.setText("");
                            String msg = ApiClient.s(data, "message");
                            screen.ok(msg.isEmpty() ? "Add admin" : msg);
                            loadTeam(act, screen, listBox);
                        }
                        public void onError(ApiClient.ApiException e) {
                            addBtn[0].setEnabled(true);
                            if (!handle401(act, e)) screen.err(e.getMessage());
                        }
                    });
            }
        });
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        screen.onResume = new Runnable() {
            public void run() { loadTeam(act, screen, listBox); }
        };
        loadTeam(act, screen, listBox);
        return screen;
    }
    private static void loadTeam(final MainActivity act, final Ui.Screen screen,
                                 final android.widget.LinearLayout listBox) {
        ApiClient.get(act, "/api/admin/admins", true, new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                if (!act.isCurrent(screen)) return;
                JSONArray admins = ApiClient.arr(data, "admins");
                listBox.removeAllViews();
                for (int idx = 0; idx < admins.length(); idx++) {
                    final JSONObject admin = admins.optJSONObject(idx);
                    if (admin == null) continue;
                    addButton(act, listBox, adminRowLabel(admin), new Ui.Action() {
                        public void run() {
                            act.navShow(new Ui.Factory() {
                                public Ui.Screen create() {
                                    return teamDetail(act, admin);
                                }
                            });
                        }
                    });
                }
                screen.announce("Admin team, " + admins.length());
            }
            public void onError(ApiClient.ApiException e) {
                if (!act.isCurrent(screen)) return;
                if (!handle401(act, e)) screen.err(e.getMessage());
            }
        });
    }

    public static Ui.Screen teamDetail(final MainActivity act,
                                       final JSONObject admin) {
        final String email = ApiClient.s(admin, "email");
        final Ui.Screen screen = new Ui.Screen(act, email);
        screen.line("Email: " + email);
        screen.line("Role: " + ("owner".equals(ApiClient.s(admin, "role"))
            ? "owner" : "team admin"));
        screen.line("Status: " + ("disabled".equals(ApiClient.s(admin, "status"))
            ? "disabled" : "active"));
        String created = ApiClient.fmtDate(ApiClient.s(admin, "createdAt"));
        if (!created.isEmpty()) screen.line("Created: " + created);
        String lastLogin = ApiClient.fmtDate(ApiClient.s(admin, "lastLoginAt"));
        if (!lastLogin.isEmpty()) screen.line("Last login: " + lastLogin);
        screen.placeStatus();
        if ("owner".equals(ApiClient.s(admin, "role"))) {
            screen.hint("The owner has all rights. The owner admin cannot be "
                + "removed, disabled, demoted or restricted.");
            screen.button("Back", new Ui.Action() {
                public void run() { act.navBack(); }
            });
            return screen;
        }
        final String adminId = ApiClient.s(admin, "id");
        screen.subheading("Rights");
        screen.hint("Turn each right on or off, then tap Save rights. "
            + "Changes apply at once.");
        final List<CheckBox> rights =
            rightsCheckboxes(screen, ApiClient.obj(admin, "permissions"));
        final Button[] saveRights = new Button[1];
        saveRights[0] = screen.button("Save rights, " + email, new Ui.Action() {
            public void run() {
                saveRights[0].setEnabled(false);
                ApiClient.post(act, "/api/admin/admins/"
                        + ApiClient.enc(adminId) + "/permissions",
                    ApiClient.body("permissions", readRights(rights)),
                    new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            saveRights[0].setEnabled(true);
                            String msg = ApiClient.s(data, "message");
                            screen.ok(msg.isEmpty() ? "Rights saved." : msg);
                        }
                        public void onError(ApiClient.ApiException e) {
                            saveRights[0].setEnabled(true);
                            if (!handle401(act, e)) screen.err(e.getMessage());
                        }
                    });
            }
        });
        screen.subheading("Reset password");
        final EditText temp = screen.field("Temporary password", Ui.INPUT_PASSWORD,
            "Password must be at least 8 characters long.");
        final EditText temp2 = screen.field(
            "Repeat temporary password", Ui.INPUT_PASSWORD);
        final Button[] resetBtn = new Button[1];
        resetBtn[0] = screen.button("Reset password", new Ui.Action() {
            public void run() {
                String pass = temp.getText().toString();
                if (pass.isEmpty()) {
                    screen.err("Temporary password");
                    return;
                }
                if (!pass.equals(temp2.getText().toString())) {
                    screen.err("The two admin passwords do not match. "
                        + "Please type them again.");
                    return;
                }
                resetBtn[0].setEnabled(false);
                ApiClient.post(act, "/api/admin/admins/"
                        + ApiClient.enc(adminId) + "/reset-password",
                    ApiClient.body("temporaryPassword", pass),
                    new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            resetBtn[0].setEnabled(true);
                            temp.setText("");
                            temp2.setText("");
                            String msg = ApiClient.s(data, "message");
                            screen.ok(msg.isEmpty() ? "Reset password" : msg);
                        }
                        public void onError(ApiClient.ApiException e) {
                            resetBtn[0].setEnabled(true);
                            if (!handle401(act, e)) screen.err(e.getMessage());
                        }
                    });
            }
        });
        if ("disabled".equals(ApiClient.s(admin, "status"))) {
            screen.button("Enable admin, " + email, new Ui.Action() {
                public void run() {
                    teamAct(act, screen, "/api/admin/admins/"
                        + ApiClient.enc(adminId) + "/enable");
                }
            });
        } else {
            screen.button("Disable admin, " + email, new Ui.Action() {
                public void run() {
                    teamAct(act, screen, "/api/admin/admins/"
                        + ApiClient.enc(adminId) + "/disable");
                }
            });
        }
        final boolean[] confirmRemove = {false};
        final Button[] removeBtn = new Button[1];
        removeBtn[0] = screen.button("Remove admin, " + email, new Ui.Action() {
            public void run() {
                if (!confirmRemove[0]) {
                    confirmRemove[0] = true;
                    removeBtn[0].setText(
                        "Tap again to confirm removing this admin");
                    screen.announce(removeBtn[0].getText().toString());
                    return;
                }
                removeBtn[0].setEnabled(false);
                teamAct(act, screen, "/api/admin/admins/"
                    + ApiClient.enc(adminId) + "/remove");
            }
        });
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }
    private static void teamAct(final MainActivity act, final Ui.Screen screen,
                                String path) {
        ApiClient.post(act, path, new JSONObject(), new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                String msg = ApiClient.s(data, "message");
                act.navBack();
                if (!msg.isEmpty()) act.announceCurrent(msg);
            }
            public void onError(ApiClient.ApiException e) {
                if (!handle401(act, e)) screen.err(e.getMessage());
            }
        });
    }
}
