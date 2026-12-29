package __PACKAGE__;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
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
        {"viewUsers", "View users and statistics", "0"},
        {"memberSurvey",
            "Members by category: survey counts and member lists by country, city, gender, device and more. Also needs View users (only Owner can give or take this right)", "0"},
        {"viewPhone", "See phone number of users", "0"},
        {"viewEmail", "See email of users", "0"},
        {"approveUsers", "Approve new users", "0"},
        {"blockUsers", "Block users", "0"},
        {"unblockUsers",
            "Unblock users: open a blocked account again (only Owner can give or take this right)", "0"},
        {"deleteUsers",
            "Delete member accounts permanently (only Owner can give or take this right)", "0"},
        {"emailChange",
            "Gmail change: see Gmail change requests and approve or reject them after confirming identity (only Owner can give or take this right)", "0"},
        {"copyUsers", "Copy user details", "0"},
        {"viewVisits", "View visits and analytics", "0"},
        {"markEmailVerified", "Mark email verified without code", "0"},
        {"profileApprovals",
            "Profile approvals: approve or reject profile and name changes", "0"},
        {"manageAnnouncements", "Announcements: write and change the announcement", "0"},
        {"manageFeatureControl",
            "Feature control: turn tools and app features on, off or hidden", "0"},
        {"manageExtraControls",
            "Extra controls: small on, off, limit, text, order and style controls. Turn this on, then choose each control below", "0"},
        {"manageSettings", "General settings (old broad right)", "0"},
        {"emailSettings", "Email settings and test email (owner only)", "0"},
        {"otaPublish", "Publish app updates (OTA) (owner only)", "0"},
        {"manageAdmins", "Manage admin team and rights (owner only)", "0"},
        {"chatModeration",
            "Chat moderation: delete and clear chat messages, mute users, block admin team messages", "0"},
        {"chatReply",
            "Chat reply: read Message Admin team threads and reply by text or voice (on by default for every Admin)", "1"},
        {"chatBroadcast",
            "Send to all users: writing box in Admin team messages sends text, voice and files to every approved user (off by default; only Owner can give or take this right)", "0"},
        {"pollDelete",
            "Delete polls: delete ordinary polls from BCW Admin. The official Owner poll can never be deleted by an Admin (only Owner can give or take this right)", "0"},
        {"chatDeleteAll",
            "Delete all chats: permanently delete every Admin team chat with its messages, voice notes and files (only Owner can give or take this right)", "0"},
        {"reportsModeration",
            "Reports: see Public message and Live Voice Room reports in the Reports hub, mark seen and resolved. Personal message reports need their own right", "0"},
        {"communityModeration",
            "Community: approve WhatsApp groups and YouTube channels", "0"},
        {"voiceRoomModeration",
            "Live Voice Room: mute, remove and ban people, reports and room chat", "0"},
        {"voiceRoomEvent",
            "Live Voice Room: approve event requests and end events", "0"},
        {"voiceRoomRecording",
            "Live Voice Room: record the room on this phone", "0"},
        {"voiceRoomHostGrant",
            "Live Voice Room: grant hosts and music permission", "0"},
        {"voiceRoomSettings",
            "Live Voice Room: seats and room settings", "0"},
        {"cricketApprove",
            "Live Cricket Matches: see requests, record call verification, and approve, reject or ask for changes", "0"},
        {"submitDevelopment",
            "Submit your development: submit a feature or code package for Owner review only. Approval never makes it live (only Owner can give or take this right)", "0"},
        {"passwordHelp",
            "Password help: see password help requests and give a one-time temporary password after confirming identity", "0"},
        {"personalReports",
            "Personal message reports: view and handle reports about personal 1-to-1 messages in the Reports hub (only Owner can give or take this right)", "0"},
        {"personalClearAll",
            "Clear all personal messages: see personal storage counts and clear every personal message and file for everyone. Friends and empty inbox names stay (off by default; only Owner can give or take this right)",
            "0"},
        {"passwordHelpWhatsapp",
            "Password help WhatsApp: see the member WhatsApp number in password help and use Send on WhatsApp and Copy message (only Owner can give or take this right)", "0"},
    };

    // Individual Extra controls under the manageExtraControls
    // right (owner order 2026-12-21): master right first, then
    // each control separately on or off for that admin.
    static final String[][] EXTRA_CONTROLS = {
        {"registrationsOpen", "Account and approvals: New registrations"},
        {"profileChangeRequestsOpen", "Account and approvals: Profile change requests"},
        {"communitySubmissionsOpen", "Account and approvals: Community group and channel submissions"},
        {"publicChatPostingOpen", "Chat: Public chat posting by members"},
        {"publicChatLinksOpen", "Chat: Links in Public chat"},
        {"adminTeamVoiceNotesOpen", "Chat: Voice notes to Admin team"},
        {"voiceNotesDailyLimit", "Chat: Member voice notes per day"},
        {"voiceNotesDailyMb", "Chat: Member voice note size per day"},
        {"cricketMatchRequestsOpen", "Live Cricket Matches: New cricket event requests"},
        {"cricketScoringOpen", "Live Cricket Matches: Cricket scoring changes"},
        {"announcementVisible", "Announcement: Show announcement to members"},
        {"homeSectionOrder", "Interface: Home section order"},
        {"announcementPosition", "Interface: Announcement position on Home"},
        {"homeWelcomeText", "Interface: Home welcome text, English"},
        {"homeWelcomeTextUr", "Interface: Home welcome text, Urdu"},
        {"joinHeadingText", "Interface: Join section heading text"},
        {"toolsButtonText", "Interface: Tools button text"},
        {"communityHeadingText", "Interface: Community heading text"},
        {"interfaceAccent", "Interface: App accent colour"},
        {"buttonCorners", "Interface: Button corners"},
        {"buttonDensity", "Interface: Button spacing"},
        {"homeTextSize", "Interface: App text size"},
        {"showHomeHints", "Interface: Show Home hint lines"},
        {"showVersionOnHome", "Interface: Show app version on Home"},
        {"latestVideosCount", "Interface: Latest videos shown on Home"},
        {"voiceRoomMicLayout", "Live Voice Room: Voice room mic layout"},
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
        JSONObject extraRights = ApiClient.obj(data, "extraControlRights");
        if (extraRights.length() == 0) {
            extraRights = ApiClient.obj(admin, "extraControlRights");
        }
        if (extraRights.length() > 0) {
            ApiClient.putPref(act, "bcw_admin_extra_control_rights",
                extraRights.toString());
        }
    }
    private static void clearAdmin(MainActivity act) {
        AdminNotify.cancel(act);
        ApiClient.setToken(act, "");
        ApiClient.putPref(act, "bcw_admin_role", "");
        ApiClient.putPref(act, "bcw_admin_email", "");
        ApiClient.putPref(act, "bcw_admin_permissions", "");
        ApiClient.putPref(act, "bcw_admin_extra_control_rights", "");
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
        // Login form instantly; setup check quietly behind it
        // (owner setup is done, so this never swaps in practice).
        final Ui.Screen screen = loginForm(act, "");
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
                }
            }
            public void onError(ApiClient.ApiException e) {
                /* login form already showing */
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
        Ui.addThemeButton(screen, new Ui.Factory() {
            public Ui.Screen create() { return loginForm(act, ""); }
        });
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

    // ---------- manual account approval ----------
    /** Waiting new users, their Approve button and their
     *  notifications belong only to the Owner and to Admins
     *  holding the approveUsers Right (owner order
     *  2026-12-25). ApiClient.can is true for the Owner.
     *  Without that Right the waiting list is hidden, even
     *  for an Admin who can view other users. */
    static boolean canApproveUsers(MainActivity act) {
        return ApiClient.can(act, "approveUsers");
    }
    /** Raw waiting status only: statusOf() defaults a
     *  missing status to "waiting" for display, and that
     *  default must never hide an ordinary user. */
    static boolean isWaitingUser(JSONObject user) {
        String status = ApiClient.s(user, "status");
        return "waiting".equals(status)
            || "pending".equals(status);
    }
    /** One-swipe explanation shown wherever waiting users
     *  are handled while Manual account approval is Off:
     *  new accounts no longer wait, but accounts already
     *  waiting are not approved by turning it Off. */
    static String manualApprovalOffText() {
        return "Manual account approval is Off. New accounts "
            + "are approved automatically after email "
            + "verification. Users already waiting stay "
            + "waiting until they are approved here.";
    }

    // ---------- dashboard ----------
    public static Ui.Screen dashboard(final MainActivity act) {
        // Keep the feature states cached on this phone
        // fresh: Message Admin team files follow the raw
        // chat-files-adminteam state even in BCW Admin
        // (owner order 2026-12-22), and that check reads
        // the cached state. Quiet background fetch only;
        // the dashboard below paints at once as before.
        FeatureStates.refresh(act, null);
        // Periodic alerts only until push is active (schedule
        // stands down then); counts below refresh on every open
        // and resume either way - the app-open safety check.
        AdminNotify.schedule(act);
        // Opened by tapping an admin notification: go to that section
        // once the dashboard is up (Back returns to the dashboard).
        act.openPendingAdminSectionLater();
        final Ui.Screen screen = new Ui.Screen(act, "BCW Admin");
        // Owner 2026-12-24: Back top-left (Ui.Screen), More
        // options top-right corner; Language, Dark mode, Log
        // out and app version live inside More options.
        Button more = Ui.makeButton(act, "More options", 0,
            new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return adminMoreOptions(act);
                        }
                    });
                }
            });
        more.setText("More options");
        screen.setHeaderRight(more);
        final android.widget.LinearLayout body = new android.widget.LinearLayout(act);
        body.setOrientation(android.widget.LinearLayout.VERTICAL);
        screen.add(body);
        // Instant dashboard (owner 2026-12-18: Admin took very
        // long, swipe spun on nothing): paint the full section
        // list at once from remembered rights + last counts in
        // memory (empty counts on a cold start), never wait for
        // the network to show something swipeable. Fresh counts
        // repaint quietly behind it.
        JSONObject lastStats = ApiClient.cached(act, "/api/admin/stats");
        paintDashboard(act, screen, body,
            lastStats == null ? new JSONObject() : lastStats);
        refreshDashboard(act, screen, body);
        screen.onResume = new Runnable() {
            public void run() {
                refreshDashboard(act, screen, body);
                // Chat unread is not part of stats, so an
                // unchanged stats copy must not leave the old
                // "Chat, N unread" label after reading/replying
                // (owner fault 2026-12-29).
                if (dashboardScreen != null
                        && dashboardScreen.get() == screen
                        && dashboardChatBtn != null) {
                    refreshDashboardChatCount(act, screen,
                        dashboardChatBtn.get());
                }
            }
        };
        return screen;
    }
    private static java.lang.ref.WeakReference<Ui.Screen>
        dashboardScreen;
    private static java.lang.ref.WeakReference<Button>
        dashboardChatBtn;
    /** Dashboard Chat label from the threads count, repainted
     *  at zero too so cleared unread clears at once. */
    private static void refreshDashboardChatCount(
            final MainActivity act, final Ui.Screen screen,
            final Button chatBtn) {
        if (chatBtn == null) return;
        ApiClient.get(act, "/api/admin/chat/threads", true,
            new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    int reports = ApiClient.i(data,
                        "unreadReports");
                    int n = data.has("unreadChatMessages")
                        ? ApiClient.i(data, "unreadChatMessages")
                        : ApiClient.i(data, "unreadTotal");
                    AdminNotify.seedBaseline(act, -1, -1, n, -1,
                        -1, data.has("unreadReports")
                            ? reports : -1);
                    if (act.isCurrent(screen)) {
                        chatBtn.setText(
                            chatCountLabel("Chat", n, reports));
                    }
                }
                public void onError(ApiClient.ApiException e) {
                    /* plain label offline */
                }
            });
    }
    private static void refreshDashboard(final MainActivity act,
                                         final Ui.Screen screen,
                                         final android.widget.LinearLayout body) {
        // Rights and stats in PARALLEL (was: stats waited for
        // /me, doubling the wait on mobile data). Dashboard is
        // already painted; these only refresh it.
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
                }
            }
            public void onError(ApiClient.ApiException e) {
                if (!act.isCurrent(screen)) return;
                handle401(act, e);
            }
        });
        loadStats(act, screen, body);
    }

    private static void loadStats(final MainActivity act, final Ui.Screen screen,
                                  final android.widget.LinearLayout body) {
        final JSONObject before = ApiClient.cached(act, "/api/admin/stats");
        ApiClient.get(act, "/api/admin/stats", true, new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                if (!act.isCurrent(screen)) return;
                // Cached copy already painted instantly; repaint
                // only when counts really changed, so swipe focus
                // is not thrown away for nothing.
                if (before != null
                        && before.toString().equals(data.toString())) return;
                paintDashboard(act, screen, body, data);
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

    /** Admin More options (owner 2026-12-24): Language, Dark
     *  mode, Settings, What's new, signed-in identity, app
     *  version, Log out last. */
    private static Ui.Screen adminMoreOptions(
            final MainActivity act) {
        Ui.Screen screen = new Ui.Screen(act, "More options");
        Lang.addButton(screen, new Ui.Factory() {
            public Ui.Screen create() { return adminMoreOptions(act); }
        });
        screen.button("Settings", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return Attachments.settingsScreen(act);
                    }
                });
            }
        });
        screen.button(Changelog.BUTTON_LABEL, new Ui.Action() {
            public void run() { Changelog.open(act); }
        });
        String email = ApiClient.pref(act, "bcw_admin_email");
        boolean owner = "owner".equals(
            ApiClient.pref(act, "bcw_admin_role"));
        if (!email.isEmpty()) {
            screen.line("Signed in as: " + email + ", "
                + (owner ? "owner" : "team admin"));
        }
        screen.line("BCW Admin version "
            + ApiClient.installedVersionName(act));
        screen.button("Admin log out", new Ui.Action() {
            public void run() {
                clearAdmin(act);
                act.navReset(new Ui.Factory() {
                    public Ui.Screen create() { return login(act); }
                });
                act.announceCurrent("Logged out.");
            }
        });
        return screen;
    }

    private static void paintDashboard(final MainActivity act, final Ui.Screen screen,
                                       android.widget.LinearLayout body,
                                       JSONObject stats) {
        body.removeAllViews();
        if (stats.has("membersOnline")) {
            int online = stats.optInt("membersOnline", 0);
            addButton(act, body, online
                + " online, tap to see list", new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return onlineMembersAdmin(act);
                        }
                    });
                }
            });
        }
        act.maybeAskNotifications();
        // Notifications explanation removed from Admin home
        // (owner 2026-12-24: unnecessary disclaimer wasting
        // space before the main items; choices are in
        // Settings, signed-in identity is in More options).
        JSONObject cats = ApiClient.obj(stats, "categories");
        // Counts on screen = seen: seed the alert baseline from them.
        // Waiting baseline only for Owner / approveUsers: an
        // Admin without that Right never sees waiting users
        // or their notifications.
        AdminNotify.seedBaseline(act,
            !canApproveUsers(act) ? -1
                : cats.has("waiting") ? cats.optInt("waiting", 0)
                : stats.has("waitingUsers")
                    ? stats.optInt("waitingUsers", 0) : -1,
            stats.has("pendingProfileApprovals")
                ? stats.optInt("pendingProfileApprovals", 0) : -1,
            -1,
            stats.has("pendingCommunityWhatsapp")
                ? stats.optInt("pendingCommunityWhatsapp", 0) : -1,
            stats.has("pendingCommunityYoutube")
                ? stats.optInt("pendingCommunityYoutube", 0) : -1,
            -1);
        // Approvals hub holds profile approvals + community
        // submissions only; waiting new users stay in Users below.
        if (ApiClient.can(act, "profileApprovals")
                || ApiClient.can(act, "communityModeration")
                || ApiClient.can(act, "passwordHelp")
                || ApiClient.can(act, "emailChange")
                || ApiClient.can(act, "voiceRoomEvent")
                || ApiClient.can(act, "cricketApprove")) {
            addButton(act, body,
                "Approvals, total " + pendingApprovalsTotal(stats) + " waiting",
                new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return approvals(act, stats);
                            }
                        });
                    }
                });
        }
        // Submit your development (held): visible to the Owner
        // and to a developer holding the right, even without
        // viewUsers/viewVisits (stats may be empty then).
        if (Development.visible(act)) {
            String devLabel = "Submit your development";
            if (stats.has("pendingDevelopment")) {
                devLabel += ", total "
                    + stats.optInt("pendingDevelopment", 0)
                    + " waiting for Owner review";
            }
            addButton(act, body, devLabel, new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return Development.hub(act);
                        }
                    });
                }
            });
        }
        // Waiting users: Owner / approveUsers only, with or
        // without viewUsers. The other user lists stay under
        // viewUsers as before. While Manual account approval
        // is Off the waiting list remains for accounts that
        // were already waiting, with the state explained.
        if (ApiClient.can(act, "viewUsers")
                || canApproveUsers(act)) {
            addSub(act, body, "Users");
            if (canApproveUsers(act)
                    && !FeatureStates.manualApprovalOn(act)) {
                addLine(act, body, manualApprovalOffText());
            }
            String[][] categories = {
                {"waiting", "Waiting for approval users"},
                {"registered", "Registered users"},
                {"approved", "Approved users"},
                {"blocked", "Blocked users"},
                {"today", "Registered today users"},
            };
            for (String[] cat : categories) {
                if ("waiting".equals(cat[0])
                        && !canApproveUsers(act)) continue;
                if (!"waiting".equals(cat[0])
                        && !ApiClient.can(act, "viewUsers")) {
                    continue;
                }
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
        if (ApiClient.can(act, "viewUsers")
                && ApiClient.can(act, "memberSurvey")) {
            int totalMembers = cats.has("registered")
                ? cats.optInt("registered", -1)
                : stats.optInt("totalUsers", -1);
            addButton(act, body, totalMembers < 0
                ? "Members by category, survey"
                : "Members by category, survey, total "
                    + totalMembers + " members", new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return memberCategories(act);
                        }
                    });
                }
            });
        }
        if (ApiClient.can(act, "viewVisits")) {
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
        if (ApiClient.can(act, "chatReply")
                || ApiClient.can(act, "chatModeration")
                || ApiClient.can(act, "reportsModeration")) {
            final Button chatBtn = addButton(act, body, "Chat", new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() { return chatHub(act); }
                    });
                }
            });
            dashboardScreen =
                new java.lang.ref.WeakReference<Ui.Screen>(screen);
            dashboardChatBtn =
                new java.lang.ref.WeakReference<Button>(chatBtn);
            refreshDashboardChatCount(act, screen, chatBtn);
        }
        if (VoiceRoomAdmin.hasAnyRight(act)) {
            final Button voiceBtn = addButton(act, body,
                "Live Voice Room", new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return VoiceRoomAdmin.hub(act);
                            }
                        });
                    }
                });
            ApiClient.get(act, "/api/voice-room/rooms", true,
                new ApiClient.Callback() {
                    public void onOk(JSONObject data) {
                        if (act.isCurrent(screen)) {
                            voiceBtn.setText(VoiceRoom.presentLabel(
                                "Live Voice Room",
                                VoiceRoom.presentCount(data)));
                        }
                    }
                    public void onError(ApiClient.ApiException e) {
                        /* plain label offline */
                    }
                });
        }
        // Owner only on the server (held audit 2026-12-21).
        if ("owner".equals(ApiClient.pref(act, "bcw_admin_role"))) {
            addButton(act, body, "Admin team", new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() { return team(act); }
                    });
                }
            });
        }
        if ("owner".equals(ApiClient.pref(act, "bcw_admin_role"))) {
            addButton(act, body, "Admin activity log", new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return activityLog(act);
                        }
                    });
                }
            });
        }
        if ("owner".equals(ApiClient.pref(act, "bcw_admin_role"))) {
            addButton(act, body, "Email settings", new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() { return emailSettings(act); }
                    });
                }
            });
        }
        addButton(act, body, "App update release. Send update to testers "
                + "only, or make the update public for everyone", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return updateRelease(act);
                    }
                });
            }
        });
        if (ApiClient.can(act, "manageSettings")
                || ApiClient.can(act, "manageAnnouncements")
                || ApiClient.can(act, "manageFeatureControl")
                || ApiClient.can(act, "manageExtraControls")) {
            addButton(act, body, "Announcements and settings", new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() { return settings(act); }
                    });
                }
            });
        }
        addButton(act, body, "Set my recovery key", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() { return recoveryKey(act); }
                });
            }
        });
        addButton(act, body, "Open full admin, web version", new Ui.Action() {
            public void run() { act.openWebAdmin(); }
        });
        screen.placeStatus();
    }

    // ---------- profile approvals ----------
    // Bundled profile change requests (name, gender, qualification,
    // about me, hobbies and the other profile fields): old to new
    // per changed field in the detail, Approve applies all at once,
    // Reject applies none. Old name-change requests arrive here too.
    private static final String[][] PROFILE_CHANGE_LABELS = {
        {"name", "Name"}, {"gender", "Gender"},
        {"qualification", "Qualification"}, {"aboutMe", "About me"},
        {"occupation", "Occupation"}, {"city", "City"},
        {"country", "Country"}, {"languages", "Languages"},
        {"hobbies", "Hobbies"}, {"favouriteBook", "Favourite book"},
        {"favouriteMusic", "Favourite music"},
        {"favouriteFood", "Favourite food"},
        {"favouriteSport", "Favourite sport"},
        {"interests", "Interests"}, {"skills", "Skills"},
        {"isStudent", "Student"}, {"isEmployed", "Employed"},
        {"availableToHelp", "Available to help others"},
        {"interestedInVoiceChatRooms",
            "Interested in voice chat rooms"},
        {"dateOfBirth", "Date of birth"},
    };
    private static String profileChangeValue(String field, String value) {
        if (value == null || value.trim().isEmpty()) return "not given";
        if ("gender".equals(field)) {
            String label = PublicScreens.genderLabel(value);
            return label.isEmpty() ? value : label;
        }
        if ("dateOfBirth".equals(field)) {
            return PublicScreens.dateOfBirthText(value);
        }
        if ("yes".equals(value)) return "Yes";
        if ("no".equals(value)) return "No";
        if ("prefer_not_to_say".equals(value)) {
            return "Prefer not to say";
        }
        return value;
    }
    private static int profileChangeCount(JSONObject request) {
        return ApiClient.obj(request, "changes").length();
    }
    private static String profileChangesText(JSONObject request) {
        JSONObject changes = ApiClient.obj(request, "changes");
        StringBuilder sb = new StringBuilder();
        for (String[] f : PROFILE_CHANGE_LABELS) {
            JSONObject change = ApiClient.obj(changes, f[0]);
            if (change.length() == 0) continue;
            if (sb.length() > 0) sb.append(" ");
            sb.append(f[1]).append(": ")
                .append(profileChangeValue(f[0],
                    ApiClient.s(change, "old")))
                .append(" to ")
                .append(profileChangeValue(f[0],
                    ApiClient.s(change, "new")))
                .append(".");
        }
        return sb.toString();
    }

    public static Ui.Screen profileApprovals(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "Profile approvals");
        final android.widget.LinearLayout body =
            new android.widget.LinearLayout(act);
        body.setOrientation(android.widget.LinearLayout.VERTICAL);
        screen.add(body);
        body.addView(Ui.loadingText(act));
        screen.placeStatus();
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        ApiClient.get(act, "/api/admin/profile-approvals", true,
                new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                if (!act.isCurrent(screen)) return;
                body.removeAllViews();
                org.json.JSONArray reqs = ApiClient.arr(data, "requests");
                if (reqs.length() == 0) {
                    addLine(act, body,
                        "No profile approvals waiting.");
                    return;
                }
                addLine(act, body, "Total " + reqs.length()
                    + (reqs.length() == 1
                        ? " profile approval waiting."
                        : " profile approvals waiting."));
                for (int i = 0; i < reqs.length(); i++) {
                    final JSONObject r = reqs.optJSONObject(i);
                    if (r == null) continue;
                    String name = ApiClient.s(r, "currentName");
                    if (name.isEmpty()) name = ApiClient.s(r, "name");
                    int n = profileChangeCount(r);
                    String label = "Profile approval, " + name + ", "
                        + n + (n == 1 ? " change" : " changes")
                        + ". " + countryLine(r, "", "",
                            ApiClient.s(r, "whatsapp"))
                        + ". Sent: " + ApiClient.fmtDate(
                            ApiClient.s(r, "createdAt"));
                    addButton(act, body, label, new Ui.Action() {
                        public void run() {
                            act.navShow(new Ui.Factory() {
                                public Ui.Screen create() {
                                    return profileApprovalDetail(act, r);
                                }
                            });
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

    public static Ui.Screen profileApprovalDetail(
            final MainActivity act, final JSONObject request) {
        String name = ApiClient.s(request, "currentName");
        if (name.isEmpty()) name = ApiClient.s(request, "name");
        final String memberName = name;
        final String id = ApiClient.s(request, "id");
        final Ui.Screen screen =
            new Ui.Screen(act, "Profile approval, " + memberName);
        screen.line("Member: " + memberName);
        String email = ApiClient.s(request, "email");
        if (!email.isEmpty()) screen.line("Email: " + email);
        String whatsapp = ApiClient.s(request, "whatsapp");
        if (!whatsapp.isEmpty()) screen.line("WhatsApp: " + whatsapp);
        // Country always (owner rule), even when no city is known
        // and even when the number above is hidden for this admin.
        screen.line(countryLine(request, "", "", whatsapp));
        screen.line("Sent: " + ApiClient.fmtDate(
            ApiClient.s(request, "createdAt")));
        screen.subheading("Submitted changes, old to new");
        JSONObject changes = ApiClient.obj(request, "changes");
        for (String[] f : PROFILE_CHANGE_LABELS) {
            JSONObject change = ApiClient.obj(changes, f[0]);
            if (change.length() == 0) continue;
            screen.line(f[1] + ": "
                + profileChangeValue(f[0], ApiClient.s(change, "old"))
                + " to "
                + profileChangeValue(f[0], ApiClient.s(change, "new")));
        }
        screen.hint("Approve applies all these changes at once. "
            + "Reject applies none of them.");
        screen.placeStatus();
        screen.button("Approve profile, " + memberName,
                new Ui.Action() {
            public void run() {
                decideProfileApproval(act, screen, id, true);
            }
        });
        screen.button("Reject profile, " + memberName,
                new Ui.Action() {
            public void run() {
                decideProfileApproval(act, screen, id, false);
            }
        });
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }
    private static void decideProfileApproval(final MainActivity act,
                                              final Ui.Screen screen,
                                              String id, boolean approve) {
        ApiClient.post(act, "/api/admin/profile-approvals/" + id
                + (approve ? "/approve" : "/reject"),
            new JSONObject(), new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    act.replaceCurrent(profileApprovals(act));
                    act.announceCurrent(ApiClient.s(data, "message"));
                }
                public void onError(ApiClient.ApiException e) {
                    if (act.isCurrent(screen)) screen.err(e.getMessage());
                }
            });
    }

    // ---------- password help ----------
    public static Ui.Screen passwordHelp(final MainActivity act) {
        final Ui.Screen screen =
            new Ui.Screen(act, "Password help requests");
        final android.widget.LinearLayout body =
            new android.widget.LinearLayout(act);
        body.setOrientation(android.widget.LinearLayout.VERTICAL);
        screen.add(body);
        body.addView(Ui.loadingText(act));
        screen.placeStatus();
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        ApiClient.get(act, "/api/admin/password-help", true,
                new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                if (!act.isCurrent(screen)) return;
                body.removeAllViews();
                addLine(act, body, "Warning: confirm this "
                    + "person's identity yourself before giving "
                    + "a temporary password. Never give it to "
                    + "anyone else.");
                JSONArray reqs = ApiClient.arr(data, "requests");
                int pending = 0;
                for (int i = 0; i < reqs.length(); i++) {
                    JSONObject r = reqs.optJSONObject(i);
                    if (r != null && "pending".equals(
                            ApiClient.s(r, "status"))) pending++;
                }
                if (pending == 0) {
                    addLine(act, body,
                        "No password help requests waiting.");
                } else {
                    addLine(act, body, pending
                        + " password help requests waiting.");
                }
                for (int i = 0; i < reqs.length(); i++) {
                    final JSONObject r = reqs.optJSONObject(i);
                    if (r == null) continue;
                    String label = "Password help, "
                        + ApiClient.s(r, "name") + ", "
                        + ApiClient.s(r, "status") + ". Email: "
                        + ApiClient.s(r, "email")
                        + ". WhatsApp: "
                        + ApiClient.s(r, "whatsapp")
                        + (ApiClient.s(r, "newEmail").isEmpty() ? ""
                            : ". New Gmail requested: "
                                + ApiClient.s(r, "newEmail"))
                        + ". Sent: " + ApiClient.fmtDate(
                            ApiClient.s(r, "createdAt"));
                    if ("pending".equals(
                            ApiClient.s(r, "status"))) {
                        addButton(act, body, label,
                            new Ui.Action() {
                                public void run() {
                                    act.navShow(
                                        new Ui.Factory() {
                                    public Ui.Screen create() {
                                        return passwordHelpDetail(
                                            act, r);
                                    }
                                });
                                }
                            });
                    } else {
                        addLine(act, body, label);
                    }
                }
            }
            public void onError(ApiClient.ApiException e) {
                if (!act.isCurrent(screen)) return;
                if (handle401(act, e)) return;
                screen.err(e.getMessage());
            }
        });
        return screen;
    }

    public static Ui.Screen passwordHelpDetail(
            final MainActivity act, final JSONObject request) {
        final String id = ApiClient.s(request, "id");
        final String name = ApiClient.s(request, "name");
        final Ui.Screen screen = new Ui.Screen(act,
            "Password help, " + name);
        screen.line("Member: " + name);
        screen.line("Email: " + ApiClient.s(request, "email"));
        screen.line("WhatsApp: "
            + ApiClient.s(request, "whatsapp"));
        screen.line("Account status: "
            + ApiClient.s(request, "userStatus"));
        if (!ApiClient.s(request, "newEmail").isEmpty()) {
            screen.line("New Gmail requested: "
                + ApiClient.s(request, "newEmail")
                + ". Approving password help puts this into "
                + "Approvals, Gmail change requests, where it "
                + "needs the separate Gmail change right. The "
                + "code can only be entered inside the account "
                + "after the new password is set.");
        }
        screen.line("Sent: " + ApiClient.fmtDate(
            ApiClient.s(request, "createdAt")));
        screen.hint("Warning: confirm this person's identity "
            + "yourself first, for example by calling their "
            + "WhatsApp number. Only then give the temporary "
            + "password, and tell it to the member yourself. "
            + "It is shown only once, works once, and expires "
            + "in 24 hours. The member must set a new password "
            + "when they log in with it.");
        screen.placeStatus();
        screen.button("I confirmed identity. Give temporary "
                + "password to " + name, new Ui.Action() {
            public void run() {
                ApiClient.post(act,
                    "/api/admin/password-help/" + id + "/approve",
                    new JSONObject(), new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            final String temp = ApiClient.s(data,
                                "temporaryPassword");
                            Ui.Screen shown = new Ui.Screen(act,
                                "Temporary password");
                            shown.line("Temporary password for "
                                + name + ": " + temp);
                            shown.line(ApiClient.s(data,
                                "message"));
                            String ecMsg = ApiClient.s(
                                ApiClient.obj(data, "emailChange"),
                                "message");
                            if (!ecMsg.isEmpty()) shown.line(ecMsg);
                            shown.placeStatus();
                            final String waNumber = ApiClient.s(
                                data, "whatsapp")
                                .replaceAll("[^0-9]", "");
                            boolean waValid = ApiClient.b(data,
                                "whatsappValid");
                            String waWarn = ApiClient.s(data,
                                "whatsappWarning");
                            if (waValid && !waNumber.isEmpty()) {
                                shown.line("Corrected WhatsApp "
                                    + "number: +" + waNumber
                                    + ". Check this number before "
                                    + "opening WhatsApp.");
                            } else if (!waWarn.isEmpty()) {
                                shown.line("Warning: " + waWarn
                                    + " WhatsApp will not be opened "
                                    + "to a wrong chat.");
                            }
                            final String msgText = ApiClient.s(
                                data, "messageText");
                            if (waValid && !waNumber.isEmpty()
                                    && !msgText.isEmpty()) {
                                shown.button("Send on WhatsApp to "
                                        + name,
                                    new Ui.Action() {
                                        public void run() {
                                            try {
                                                String url = "https://wa.me/"
                                                    + waNumber + "?text="
                                                    + java.net.URLEncoder
                                                        .encode(msgText,
                                                            "UTF-8");
                                                act.startActivity(
                                                    new android.content.Intent(
                                                        android.content.Intent
                                                            .ACTION_VIEW,
                                                        android.net.Uri
                                                            .parse(url)));
                                                shown.ok("WhatsApp opened "
                                                    + "with the message "
                                                    + "ready. Tap Send "
                                                    + "in WhatsApp.");
                                            } catch (Exception e) {
                                                shown.err("WhatsApp "
                                                    + "could not open. "
                                                    + "Use Copy message.");
                                            }
                                        }
                                    });
                            }
                            if (!msgText.isEmpty()) {
                                shown.button("Copy message",
                                    new Ui.Action() {
                                        public void run() {
                                            copy(act, shown, msgText,
                                                "Message copied.");
                                        }
                                    });
                            }
                            shown.button("Copy temporary "
                                    + "password",
                                new Ui.Action() {
                                    public void run() {
                                        copy(act, shown, temp,
                                            "Temporary password "
                                            + "copied.");
                                    }
                                });
                            shown.button("Back",
                                new Ui.Action() {
                                    public void run() {
                                        act.replaceCurrent(
                                            passwordHelp(act));
                                    }
                                });
                            act.replaceCurrent(shown);
                            act.announceCurrent("Temporary "
                                + "password for " + name + ": "
                                + temp + ". Shown only once.");
                        }
                        public void onError(
                                ApiClient.ApiException e) {
                            if (act.isCurrent(screen)) {
                                screen.err(e.getMessage());
                            }
                        }
                    });
            }
        });
        screen.button("Reject password help, " + name,
                new Ui.Action() {
            public void run() {
                ApiClient.post(act,
                    "/api/admin/password-help/" + id + "/reject",
                    new JSONObject(), new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            act.replaceCurrent(passwordHelp(act));
                            act.announceCurrent(ApiClient.s(
                                data, "message"));
                        }
                        public void onError(
                                ApiClient.ApiException e) {
                            if (act.isCurrent(screen)) {
                                screen.err(e.getMessage());
                            }
                        }
                    });
            }
        });
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }


    // ---------- Gmail change requests ----------
    public static Ui.Screen gmailChangeRequests(
            final MainActivity act) {
        final Ui.Screen screen =
            new Ui.Screen(act, "Gmail change requests");
        final android.widget.LinearLayout body =
            new android.widget.LinearLayout(act);
        body.setOrientation(android.widget.LinearLayout.VERTICAL);
        screen.add(body);
        body.addView(Ui.loadingText(act));
        screen.placeStatus();
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        ApiClient.get(act, "/api/admin/email-changes", true,
                new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                if (!act.isCurrent(screen)) return;
                body.removeAllViews();
                addLine(act, body, "Warning: approve only when "
                    + "you are sure this is the member's own new "
                    + "Gmail. Confirm identity yourself first, "
                    + "for example by calling their WhatsApp "
                    + "number. After approval a code goes to the "
                    + "new Gmail, valid for 24 hours.");
                JSONArray reqs = ApiClient.arr(data, "requests");
                int pending = 0;
                for (int i = 0; i < reqs.length(); i++) {
                    JSONObject r = reqs.optJSONObject(i);
                    if (r != null && "pending".equals(
                            ApiClient.s(r, "status"))) pending++;
                }
                addLine(act, body, pending == 0
                    ? "No Gmail change requests waiting."
                    : pending + " Gmail change requests waiting.");
                for (int i = 0; i < reqs.length(); i++) {
                    final JSONObject r = reqs.optJSONObject(i);
                    if (r == null) continue;
                    String label = "Gmail change, "
                        + ApiClient.s(r, "name") + ", "
                        + ApiClient.s(r, "status")
                        + ". New Gmail: "
                        + ApiClient.s(r, "newEmail")
                        + ". Current email: "
                        + ApiClient.s(r, "email")
                        + ". WhatsApp: "
                        + ApiClient.s(r, "whatsapp")
                        + ("recovery".equals(
                                ApiClient.s(r, "source"))
                            ? ". Account recovery request" : "")
                        + ". Sent: " + ApiClient.fmtDate(
                            ApiClient.s(r, "createdAt"));
                    if ("pending".equals(ApiClient.s(r, "status"))) {
                        addButton(act, body, label, new Ui.Action() {
                            public void run() {
                                act.navShow(new Ui.Factory() {
                                    public Ui.Screen create() {
                                        return gmailChangeDetail(
                                            act, r);
                                    }
                                });
                            }
                        });
                    } else {
                        addLine(act, body, label);
                    }
                }
            }
            public void onError(ApiClient.ApiException e) {
                if (!act.isCurrent(screen)) return;
                if (handle401(act, e)) return;
                screen.err(e.getMessage());
            }
        });
        return screen;
    }

    public static Ui.Screen gmailChangeDetail(
            final MainActivity act, final JSONObject request) {
        final String id = ApiClient.s(request, "id");
        final String name = ApiClient.s(request, "name");
        final Ui.Screen screen = new Ui.Screen(act,
            "Gmail change, " + name);
        screen.line("Member: " + name);
        screen.line("Current email: "
            + ApiClient.s(request, "email"));
        screen.line("New Gmail: "
            + ApiClient.s(request, "newEmail"));
        screen.line("WhatsApp: "
            + ApiClient.s(request, "whatsapp"));
        screen.line("Account status: "
            + ApiClient.s(request, "userStatus"));
        if ("recovery".equals(ApiClient.s(request, "source"))) {
            screen.line("This came from account recovery: the "
                + "member was logged out, the old Gmail was "
                + "lost, and password help was approved.");
        }
        if (!ApiClient.s(request, "reason").isEmpty()) {
            screen.line("Reason given: "
                + ApiClient.s(request, "reason"));
        }
        screen.line("Sent: " + ApiClient.fmtDate(
            ApiClient.s(request, "createdAt")));
        screen.hint("Warning: confirm this person's identity "
            + "yourself first, for example by calling their "
            + "WhatsApp number, and be sure the new Gmail is "
            + "really theirs. Only then approve. The code then "
            + "goes to the new Gmail, is valid for 24 hours, "
            + "and the member is notified. When they open the "
            + "app, Enter Gmail change code will be on Home.");
        screen.placeStatus();
        screen.button("I confirmed identity. Approve Gmail "
                + "change for " + name, new Ui.Action() {
            public void run() {
                ApiClient.post(act,
                    "/api/admin/email-changes/" + id + "/approve",
                    new JSONObject(), new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            act.replaceCurrent(
                                gmailChangeRequests(act));
                            act.announceCurrent(ApiClient.s(
                                data, "message"));
                        }
                        public void onError(
                                ApiClient.ApiException e) {
                            if (act.isCurrent(screen)) {
                                screen.err(e.getMessage());
                            }
                        }
                    });
            }
        });
        screen.button("Reject Gmail change, " + name,
                new Ui.Action() {
            public void run() {
                ApiClient.post(act,
                    "/api/admin/email-changes/" + id + "/reject",
                    new JSONObject(), new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            act.replaceCurrent(
                                gmailChangeRequests(act));
                            act.announceCurrent(ApiClient.s(
                                data, "message"));
                        }
                        public void onError(
                                ApiClient.ApiException e) {
                            if (act.isCurrent(screen)) {
                                screen.err(e.getMessage());
                            }
                        }
                    });
            }
        });
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }

    /** Permanent member-account deletion, confirmation first. */
    public static Ui.Screen deleteUserConfirm(
            final MainActivity act, final JSONObject user) {
        final String userId = ApiClient.s(user, "id");
        final String name = firstNonEmpty(
            ApiClient.s(user, "name"),
            ApiClient.s(user, "email"), "Member");
        final Ui.Screen screen = new Ui.Screen(act,
            "Delete account, " + name);
        screen.line("Warning: this permanently deletes "
            + name + "'s account and personal data. Their "
            + "profile, messages, notes and requests will be "
            + "deleted, they will be logged out everywhere, "
            + "and this cannot be undone. If they only need "
            + "to be stopped for a while, go back and use "
            + "Block instead.");
        screen.line("Email: " + ApiClient.s(user, "email"));
        screen.line("WhatsApp: "
            + ApiClient.s(user, "whatsapp"));
        screen.line("Status: " + statusOf(user));
        final EditText confirm = screen.field(
            "Type DELETE to confirm", Ui.INPUT_TEXT,
            "Write the word DELETE in capital letters.");
        screen.placeStatus();
        final Button[] deleteBtn = new Button[1];
        deleteBtn[0] = screen.button(
            "Delete account permanently, " + name,
            new Ui.Action() {
                public void run() {
                    String word = confirm.getText().toString()
                        .trim().toUpperCase(java.util.Locale.ENGLISH);
                    if (!"DELETE".equals(word)) {
                        screen.err("Type DELETE to confirm. "
                            + "The account was not deleted.");
                        confirm.requestFocus();
                        return;
                    }
                    deleteBtn[0].setEnabled(false);
                    screen.info("Deleting account, please wait");
                    ApiClient.post(act,
                        "/api/admin/users/"
                            + ApiClient.enc(userId) + "/delete",
                        ApiClient.body("confirm", word),
                        new ApiClient.Callback() {
                            public void onOk(JSONObject data) {
                                act.navBack();
                                act.navBack();
                                act.announceCurrent(ApiClient.s(
                                    data, "message"));
                            }
                            public void onError(
                                    ApiClient.ApiException e) {
                                deleteBtn[0].setEnabled(true);
                                if (!handle401(act, e)) {
                                    screen.err(e.getMessage());
                                }
                            }
                        });
                }
            });
        screen.button("Back, do not delete", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }

    // ---------- approvals hub ----------
    // Profile approvals, WhatsApp groups and YouTube channels only.
    // New users waiting stay in their own Users section on the
    // dashboard and are never part of this hub or its total.
    private static int pendingProfileApprovals(JSONObject stats) {
        if (stats == null) return 0;
        if (stats.has("pendingProfileApprovals")) {
            return Math.max(0,
                stats.optInt("pendingProfileApprovals", 0));
        }
        return Math.max(0, stats.optInt("pendingNameChanges", 0));
    }
    private static int pendingApprovalsTotal(JSONObject stats) {
        if (stats != null && stats.has("pendingApprovalsTotal")) {
            return Math.max(0, stats.optInt("pendingApprovalsTotal", 0));
        }
        if (stats == null) return 0;
        return pendingProfileApprovals(stats)
            + Math.max(0, stats.optInt("pendingCommunityWhatsapp", 0))
            + Math.max(0, stats.optInt("pendingCommunityYoutube", 0))
            + Math.max(0,
                stats.optInt("pendingCommunityWhatsappChannel", 0))
            + Math.max(0, stats.optInt("pendingEventRequests", 0))
            + Math.max(0, stats.optInt("pendingPasswordHelp", 0))
            + Math.max(0, stats.optInt("pendingEmailChange", 0))
            + Math.max(0, stats.optInt("pendingCricketRequests", 0));
    }

    public static Ui.Screen approvals(final MainActivity act,
                                      final JSONObject initialStats) {
        final Ui.Screen screen = new Ui.Screen(act, "Approvals");
        final android.widget.LinearLayout body =
            new android.widget.LinearLayout(act);
        body.setOrientation(android.widget.LinearLayout.VERTICAL);
        screen.add(body);
        final JSONObject[] currentStats = {
            initialStats == null ? new JSONObject() : initialStats};
        final Ui.Action paint = new Ui.Action() {
            public void run() {
                JSONObject stats = currentStats[0];
                body.removeAllViews();
                addLine(act, body, "Approvals, "
                    + pendingApprovalsTotal(stats) + " waiting in total.");
                boolean any = false;
                if (ApiClient.can(act, "profileApprovals")) {
                    any = true;
                    addButton(act, body, "Profile approvals, "
                        + pendingProfileApprovals(stats)
                        + " waiting", new Ui.Action() {
                            public void run() {
                                act.navShow(new Ui.Factory() {
                                    public Ui.Screen create() {
                                        return profileApprovals(act);
                                    }
                                });
                            }
                        });
                }
                if (ApiClient.can(act, "communityModeration")) {
                    any = true;
                    addButton(act, body, "WhatsApp groups, "
                        + Math.max(0,
                            stats.optInt("pendingCommunityWhatsapp", 0))
                        + " waiting", new Ui.Action() {
                            public void run() {
                                act.navShow(new Ui.Factory() {
                                    public Ui.Screen create() {
                                        return communityModeration(act,
                                            "whatsapp_group");
                                    }
                                });
                            }
                        });
                    addButton(act, body, "YouTube channels, "
                        + Math.max(0,
                            stats.optInt("pendingCommunityYoutube", 0))
                        + " waiting", new Ui.Action() {
                            public void run() {
                                act.navShow(new Ui.Factory() {
                                    public Ui.Screen create() {
                                        return communityModeration(act,
                                            "youtube_channel");
                                    }
                                });
                            }
                        });
                    addButton(act, body, "WhatsApp Channels, "
                        + Math.max(0, stats.optInt(
                            "pendingCommunityWhatsappChannel", 0))
                        + " waiting", new Ui.Action() {
                            public void run() {
                                act.navShow(new Ui.Factory() {
                                    public Ui.Screen create() {
                                        return communityModeration(act,
                                            "whatsapp_channel");
                                    }
                                });
                            }
                        });
                }
                if (ApiClient.can(act, "passwordHelp")) {
                    any = true;
                    addButton(act, body,
                        "Password help requests, "
                        + Math.max(0, stats.optInt(
                            "pendingPasswordHelp", 0))
                        + " waiting",
                        new Ui.Action() {
                            public void run() {
                                act.navShow(new Ui.Factory() {
                                    public Ui.Screen create() {
                                        return passwordHelp(act);
                                    }
                                });
                            }
                        });
                }
                if (ApiClient.can(act, "emailChange")) {
                    any = true;
                    addButton(act, body,
                        "Gmail change requests, "
                        + Math.max(0, stats.optInt(
                            "pendingEmailChange", 0))
                        + " waiting",
                        new Ui.Action() {
                            public void run() {
                                act.navShow(new Ui.Factory() {
                                    public Ui.Screen create() {
                                        return gmailChangeRequests(act);
                                    }
                                });
                            }
                        });
                }
                if (ApiClient.can(act, "cricketApprove")) {
                    any = true;
                    addButton(act, body,
                        "Live Cricket Matches requests, "
                        + Math.max(0, stats.optInt(
                            "pendingCricketRequests", 0))
                        + " waiting",
                        new Ui.Action() {
                            public void run() {
                                act.navShow(new Ui.Factory() {
                                    public Ui.Screen create() {
                                        return CricketAdmin.requests(act);
                                    }
                                });
                            }
                        });
                }
                if (ApiClient.can(act, "voiceRoomEvent")) {
                    any = true;
                    addButton(act, body, "Event requests, "
                        + Math.max(0,
                            stats.optInt("pendingEventRequests", 0))
                        + " waiting", new Ui.Action() {
                            public void run() {
                                act.navShow(new Ui.Factory() {
                                    public Ui.Screen create() {
                                        return eventRequests(act);
                                    }
                                });
                            }
                        });
                }
                if (!any) {
                    addLine(act, body,
                        "No approval sections are available for your rights.");
                }
            }
        };
        paint.run();
        final Ui.Action refresh = new Ui.Action() {
            public void run() {
                ApiClient.get(act, "/api/admin/stats", true,
                    new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            if (!act.isCurrent(screen)) return;
                            currentStats[0] = data;
                            paint.run();
                        }
                        public void onError(ApiClient.ApiException e) {
                            if (!act.isCurrent(screen)) return;
                            if (handle401(act, e)) return;
                            // Keep the counts we already have.
                            if (e.status != 403) screen.err(e.getMessage());
                        }
                    });
            }
        };
        screen.placeStatus();
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        screen.onResume = new Runnable() {
            public void run() { refresh.run(); }
        };
        refresh.run();
        return screen;
    }

    public static boolean isKnownSection(String section) {
        return "waiting-users".equals(section)
            || "profile-approvals".equals(section)
            || "whatsapp-groups".equals(section)
            || "youtube-channels".equals(section)
            || "chat".equals(section)
            || "chat-thread".equals(section)
            || "public-chat".equals(section)
            || "public-chat-moderation".equals(section)
            || "visitors".equals(section)
            || "admin-team".equals(section)
            || "update".equals(section)
            || "approvals".equals(section)
            || "community-approvals".equals(section)
            || "reports".equals(section)
            || "voice-room-reports".equals(section)
            || "admin-activity-log".equals(section)
            || "cricket-requests".equals(section);
    }
    /** Screen for an admin notification tap (section/chat extras). */
    public static Ui.Screen sectionScreen(final MainActivity act,
                                          String section,
                                          String chat) {
        if ("chat-thread".equals(section)) {
            BcwNotifications.clearGroup(act,
                BcwNotifications.GROUP_ADMIN_MESSAGES);
            JSONObject thread = new JSONObject();
            try {
                thread.put("userId", chat == null ? "" : chat);
                thread.put("name", "Member");
            } catch (Exception ignored) {}
            return chatThread(act, thread);
        }
        if ("public-chat".equals(section)
                || "public-chat-moderation".equals(section)) {
            return publicChatModeration(act);
        }
        if ("visitors".equals(section)) return visits(act);
        if ("admin-team".equals(section)) return team(act);
        if ("update".equals(section)) return dashboard(act);
        return sectionScreen(act, section);
    }
    public static Ui.Screen sectionScreen(final MainActivity act,
                                          String section) {
        if (section == null) return null;
        if ("waiting-users".equals(section)) {
            return userList(act, "waiting",
                "Waiting for approval users");
        }
        if ("profile-approvals".equals(section)) {
            return profileApprovals(act);
        }
        if ("whatsapp-groups".equals(section)) {
            return communityModeration(act, "whatsapp_group");
        }
        if ("youtube-channels".equals(section)) {
            return communityModeration(act, "youtube_channel");
        }
        if ("whatsapp-channels".equals(section)) {
            return communityModeration(act, "whatsapp_channel");
        }
        if ("chat".equals(section)) return chatHub(act);
        if ("reports".equals(section)) return reports(act);
        if ("voice-room-reports".equals(section)) {
            return reportsCategory(act, "voice-room");
        }
        if ("admin-activity-log".equals(section)) {
            return activityLog(act);
        }
        if ("approvals".equals(section)
                || "community-approvals".equals(section)) {
            return approvals(act, null);
        }
        if ("cricket-requests".equals(section)) {
            return CricketAdmin.requests(act);
        }
        return null;
    }

    // ---------- community moderation ----------
    private static boolean isWhatsappCommunity(String type) {
        return "whatsapp_group".equals(type);
    }
    private static String communityKind(String type) {
        return isWhatsappCommunity(type) ? "WhatsApp group"
            : "whatsapp_channel".equals(type) ? "WhatsApp Channel"
            : "YouTube channel";
    }
    private static String communityKindPlural(String type) {
        return isWhatsappCommunity(type)
            ? "WhatsApp groups"
            : "whatsapp_channel".equals(type) ? "WhatsApp Channels"
            : "YouTube channels";
    }
    private static String communityDisplayName(JSONObject item, String type) {
        String name = ApiClient.s(item, "verifiedName").trim();
        if (name.isEmpty()) name = ApiClient.s(item, "submittedName").trim();
        return name.isEmpty() ? communityKind(type) : name;
    }

    public static Ui.Screen communityModeration(final MainActivity act,
                                                final String type) {
        final String plural = communityKindPlural(type);
        final Ui.Screen screen = new Ui.Screen(act, plural + " approvals");
        final String[] status = {"pending"};
        final android.widget.LinearLayout listBox =
            new android.widget.LinearLayout(act);
        listBox.setOrientation(android.widget.LinearLayout.VERTICAL);
        final Button[] waitingBtn = new Button[1];
        final Button[] approvedBtn = new Button[1];
        final Ui.Action[] loadHolder = new Ui.Action[1];
        waitingBtn[0] = screen.button("", new Ui.Action() {
            public void run() {
                status[0] = "pending";
                loadHolder[0].run();
            }
        });
        approvedBtn[0] = screen.button("", new Ui.Action() {
            public void run() {
                status[0] = "approved";
                loadHolder[0].run();
            }
        });
        screen.add(listBox);
        screen.placeStatus();
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        loadHolder[0] = new Ui.Action() {
            public void run() {
                boolean pending = "pending".equals(status[0]);
                waitingBtn[0].setText("Show waiting " + plural
                    + (pending ? ", selected" : ""));
                approvedBtn[0].setText("Show approved " + plural
                    + (pending ? "" : ", selected"));
                listBox.removeAllViews();
                listBox.addView(Ui.loadingText(act));
                String path = "/api/admin/community?status="
                    + ApiClient.enc(status[0])
                    + "&type=" + ApiClient.enc(type);
                ApiClient.get(act, path, true, new ApiClient.Callback() {
                    public void onOk(JSONObject data) {
                        if (!act.isCurrent(screen)) return;
                        listBox.removeAllViews();
                        JSONArray items = ApiClient.arr(data, "items");
                        if (items.length() == 0) {
                            items = ApiClient.arr(data, "submissions");
                        }
                        if (items.length() == 0) {
                            addLine(act, listBox, pending
                                ? "No " + plural
                                    + " waiting for approval."
                                : "No approved " + plural + " yet.");
                            return;
                        }
                        addLine(act, listBox, pending
                            ? "Total " + items.length() + " " + plural
                                + " waiting for approval."
                            : "Total " + items.length() + " approved "
                                + plural + ".");
                        for (int idx = 0; idx < items.length(); idx++) {
                            final JSONObject item =
                                items.optJSONObject(idx);
                            if (item == null) continue;
                            String verified =
                                ApiClient.s(item, "verifiedName").trim();
                            String submitted =
                                ApiClient.s(item, "submittedName").trim();
                            StringBuilder label = new StringBuilder(
                                communityDisplayName(item, type));
                            label.append(". ");
                            if (verified.isEmpty()) {
                                label.append("Verified name not known yet. ");
                            } else if (!submitted.isEmpty()
                                    && !submitted.equals(verified)) {
                                label.append("Submitted name: ")
                                    .append(submitted).append(". ");
                            }
                            String submitter =
                                ApiClient.s(item, "submitterName").trim();
                            if (!submitter.isEmpty()) {
                                label.append("Submitted by ")
                                    .append(submitter).append(". ");
                            }
                            String created = ApiClient.fmtDate(
                                ApiClient.s(item, "createdAt"));
                            if (!created.isEmpty()) {
                                label.append("Sent: ").append(created)
                                    .append(".");
                            }
                            addButton(act, listBox, label.toString().trim(),
                                new Ui.Action() {
                                    public void run() {
                                        act.navShow(new Ui.Factory() {
                                            public Ui.Screen create() {
                                                return communityDetail(
                                                    act, type, item);
                                            }
                                        });
                                    }
                                });
                        }
                    }
                    public void onError(ApiClient.ApiException e) {
                        if (!act.isCurrent(screen)) return;
                        listBox.removeAllViews();
                        if (!handle401(act, e)) screen.err(e.getMessage());
                    }
                });
            }
        };
        screen.onResume = new Runnable() {
            public void run() { loadHolder[0].run(); }
        };
        loadHolder[0].run();
        return screen;
    }

    public static Ui.Screen communityDetail(final MainActivity act,
                                            final String type,
                                            final JSONObject item) {
        final String kind = communityKind(type);
        final String name = communityDisplayName(item, type);
        final String id = ApiClient.s(item, "id");
        final String status = ApiClient.s(item, "status").trim();
        // Verified name is the heading: the most prominent thing heard.
        final Ui.Screen screen = new Ui.Screen(act, name);
        screen.subheading("Verified name");
        String verified = ApiClient.s(item, "verifiedName").trim();
        screen.line(verified.isEmpty()
            ? "Verified name: not known yet. Use Recheck name and link."
            : "Verified name: " + verified);
        String submitted = ApiClient.s(item, "submittedName").trim();
        screen.line("Submitted name: "
            + (submitted.isEmpty() ? "not given" : submitted));
        screen.line("Type: " + kind);
        screen.line("Status: " + (status.isEmpty() ? "pending" : status));
        String description = ApiClient.s(item, "description").trim();
        if (!description.isEmpty()) {
            screen.line("Description: " + description);
        }
        if (item.has("approxMembers") && !item.isNull("approxMembers")) {
            String members = ApiClient.s(item, "approxMembers").trim();
            if (!members.isEmpty() && !"0".equals(members)) {
                String asOf = ApiClient.fmtDate(
                    ApiClient.s(item, "membersAsOf"));
                screen.line("Approximate members: about " + members
                    + ", as told by owner"
                    + (asOf.isEmpty() ? "" : ", as of " + asOf));
            }
        }
        final String link = ApiClient.s(item, "link").trim();
        screen.line("Link: " + (link.isEmpty() ? "not given" : link));
        screen.subheading("Submitted by");
        String submitterName = ApiClient.s(item, "submitterName").trim();
        String submitterEmail = ApiClient.s(item, "submitterEmail").trim();
        String submitterWhatsapp =
            ApiClient.s(item, "submitterWhatsapp").trim();
        if (!submitterName.isEmpty()) {
            screen.line("Submitter name: " + submitterName);
        }
        if (!submitterEmail.isEmpty()) {
            screen.line("Submitter email: " + submitterEmail);
        }
        if (!submitterWhatsapp.isEmpty()) {
            screen.line("Submitter WhatsApp: " + submitterWhatsapp);
        }
        screen.line(countryLine(item, "submitter", "",
            submitterWhatsapp));
        final boolean submitterApprovalBlocked =
            ApiClient.b(item, "submitterApprovalBlocked")
                || ApiClient.b(item, "approvalBlocked");
        if (item.has("submitterApprovalBlocked")
                || item.has("approvalBlocked")) {
            screen.line("Approval requests: "
                + (submitterApprovalBlocked ? "Blocked" : "Allowed"));
        }
        String created = ApiClient.fmtDate(ApiClient.s(item, "createdAt"));
        if (!created.isEmpty()) screen.line("Sent: " + created);
        screen.placeStatus();
        if (!link.isEmpty()) {
            screen.button("Open link, " + name, new Ui.Action() {
                public void run() {
                    try {
                        act.startActivity(new Intent(Intent.ACTION_VIEW,
                            Uri.parse(link)));
                    } catch (Exception e) {
                        screen.err("No app found to open this link.");
                    }
                }
            });
        }
        if (!"approved".equals(status)) {
            final Button[] approveBtn = new Button[1];
            approveBtn[0] = screen.button(
                "Approve " + kind + ", " + name, new Ui.Action() {
                    public void run() {
                        approveBtn[0].setEnabled(false);
                        communityAct(act, screen, id, "approve",
                            "Approved. " + name, approveBtn[0]);
                    }
                });
        }
        if ("pending".equals(status) || status.isEmpty()) {
            final Button[] rejectBtn = new Button[1];
            rejectBtn[0] = screen.button(
                "Reject " + kind + ", " + name, new Ui.Action() {
                    public void run() {
                        rejectBtn[0].setEnabled(false);
                        communityAct(act, screen, id, "reject",
                            "Rejected. " + name, rejectBtn[0]);
                    }
                });
        }
        final Button[] recheckBtn = new Button[1];
        recheckBtn[0] = screen.button(
            "Recheck name and link, " + name, new Ui.Action() {
                public void run() {
                    recheckBtn[0].setEnabled(false);
                    screen.info("Rechecking name and link, please wait");
                    ApiClient.post(act, "/api/admin/community/"
                            + ApiClient.enc(id) + "/recheck",
                        new JSONObject(), new ApiClient.Callback() {
                            public void onOk(JSONObject data) {
                                if (!act.isCurrent(screen)) return;
                                JSONObject updated = mergeCommunityItem(
                                    item, data);
                                String msg = ApiClient.s(data, "message");
                                act.replaceCurrent(communityDetail(
                                    act, type, updated));
                                act.announceCurrent(msg.isEmpty()
                                    ? "Rechecked. Verified name: "
                                        + communityDisplayName(updated, type)
                                        + "."
                                    : msg);
                            }
                            public void onError(ApiClient.ApiException e) {
                                recheckBtn[0].setEnabled(true);
                                if (!act.isCurrent(screen)) return;
                                if (!handle401(act, e)) {
                                    screen.err(e.getMessage());
                                }
                            }
                        });
                }
            });
        final boolean[] confirmRemove = {false};
        final Button[] removeBtn = new Button[1];
        removeBtn[0] = screen.button(
            "Remove " + kind + ", " + name, new Ui.Action() {
                public void run() {
                    if (!confirmRemove[0]) {
                        confirmRemove[0] = true;
                        removeBtn[0].setText("Tap again to confirm removing "
                            + kind + ", " + name);
                        screen.announce(
                            removeBtn[0].getText().toString());
                        return;
                    }
                    removeBtn[0].setEnabled(false);
                    communityAct(act, screen, id, "remove",
                        "Removed. " + name, removeBtn[0]);
                }
            });
        // Same approval-request block as user detail, for the
        // submitter of this item (communityModeration right here;
        // the server also accepts approveUsers, owner always).
        final String submitterId = ApiClient.s(item, "userId");
        if (!submitterId.isEmpty()) {
            addApprovalBlockButton(act, screen, submitterId,
                submitterName.isEmpty() ? "submitter" : submitterName,
                submitterApprovalBlocked);
        }
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }

    /** Overlay a recheck answer (item/community object, or flat fields). */
    private static JSONObject mergeCommunityItem(JSONObject item,
                                                 JSONObject data) {
        JSONObject updated;
        try { updated = new JSONObject(item.toString()); }
        catch (Exception e) { updated = new JSONObject(); }
        JSONObject source = ApiClient.obj(data, "item");
        if (source.length() == 0) source = ApiClient.obj(data, "community");
        if (source.length() == 0) source = data;
        String[] keys = {"id", "type", "submittedName", "verifiedName",
            "link", "description", "approxMembers", "membersAsOf",
            "userId", "submitterName", "submitterEmail",
            "submitterWhatsapp", "submitterCountryCode",
            "submitterCountryName", "submitterCountrySource",
            "submitterCountryLabel", "submitterApprovalBlocked",
            "approvalBlocked", "createdAt", "status"};
        for (String key : keys) {
            if (source.has(key)) {
                try { updated.put(key, source.opt(key)); }
                catch (Exception ignored) {}
            }
        }
        return updated;
    }

    private static void communityAct(final MainActivity act,
                                     final Ui.Screen screen, String id,
                                     String action, final String fallback,
                                     final Button btn) {
        screen.info("Please wait");
        ApiClient.post(act, "/api/admin/community/" + ApiClient.enc(id)
                + "/" + action, new JSONObject(),
            new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    if (!act.isCurrent(screen)) return;
                    String msg = ApiClient.s(data, "message");
                    act.navBack();
                    act.announceCurrent(msg.isEmpty() ? fallback : msg);
                }
                public void onError(ApiClient.ApiException e) {
                    if (btn != null) btn.setEnabled(true);
                    if (!act.isCurrent(screen)) return;
                    if (!handle401(act, e)) screen.err(e.getMessage());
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

    // ---------- country (owner rule 2026-12-18) ----------
    // Every user opened in BCW Admin shows their country, even when
    // no city is known. The backend sends countryCode / countryName /
    // countrySource / countryLabel, computed before phone masking,
    // so a team admin without viewPhone still sees the country (and
    // only the country). Source is labelled honestly: connection
    // country is "Country: Pakistan", a country known only from the
    // WhatsApp dial code is "Country from phone code: India", and
    // neither is "Country: not known yet" (it fills in on the user's
    // next login or visit). The table below is only a fallback for
    // an older backend: it mirrors backend/src/country.js (same
    // generator) and can only use a number this admin may see.
    // {dial prefix without '+', ISO code, English name}; longest
    // prefix first, so +1242 Bahamas beats +1 United States and
    // +76/+77 Kazakhstan beat +7 Russia. Empty prefix = name only.
    private static final String[][] COUNTRY_TABLE = {
        {"3906698", "VA", "Vatican City"},
        {"2125288", "EH", "Western Sahara"},
        {"2125289", "EH", "Western Sahara"},
        {"6189162", "CC", "Cocos Islands"},
        {"6189164", "CX", "Christmas Island"},
        {"441481", "GG", "Guernsey"},
        {"441534", "JE", "Jersey"},
        {"441624", "IM", "Isle of Man"},
        {"262269", "YT", "Mayotte"},
        {"262639", "YT", "Mayotte"},
        {"35818", "AX", "Aland Islands"},
        {"1204", "CA", "Canada"},
        {"1226", "CA", "Canada"},
        {"1236", "CA", "Canada"},
        {"1249", "CA", "Canada"},
        {"1250", "CA", "Canada"},
        {"1289", "CA", "Canada"},
        {"1306", "CA", "Canada"},
        {"1343", "CA", "Canada"},
        {"1365", "CA", "Canada"},
        {"1367", "CA", "Canada"},
        {"1403", "CA", "Canada"},
        {"1416", "CA", "Canada"},
        {"1418", "CA", "Canada"},
        {"1431", "CA", "Canada"},
        {"1437", "CA", "Canada"},
        {"1438", "CA", "Canada"},
        {"1450", "CA", "Canada"},
        {"1506", "CA", "Canada"},
        {"1514", "CA", "Canada"},
        {"1519", "CA", "Canada"},
        {"1548", "CA", "Canada"},
        {"1579", "CA", "Canada"},
        {"1581", "CA", "Canada"},
        {"1587", "CA", "Canada"},
        {"1604", "CA", "Canada"},
        {"1613", "CA", "Canada"},
        {"1639", "CA", "Canada"},
        {"1647", "CA", "Canada"},
        {"1672", "CA", "Canada"},
        {"1705", "CA", "Canada"},
        {"1709", "CA", "Canada"},
        {"1778", "CA", "Canada"},
        {"1780", "CA", "Canada"},
        {"1782", "CA", "Canada"},
        {"1807", "CA", "Canada"},
        {"1819", "CA", "Canada"},
        {"1825", "CA", "Canada"},
        {"1867", "CA", "Canada"},
        {"1873", "CA", "Canada"},
        {"1902", "CA", "Canada"},
        {"1905", "CA", "Canada"},
        {"1242", "BS", "Bahamas"},
        {"1246", "BB", "Barbados"},
        {"1264", "AI", "Anguilla"},
        {"1268", "AG", "Antigua and Barbuda"},
        {"1284", "VG", "British Virgin Islands"},
        {"1340", "VI", "US Virgin Islands"},
        {"1345", "KY", "Cayman Islands"},
        {"1441", "BM", "Bermuda"},
        {"1473", "GD", "Grenada"},
        {"1649", "TC", "Turks and Caicos Islands"},
        {"1664", "MS", "Montserrat"},
        {"1670", "MP", "Northern Mariana Islands"},
        {"1671", "GU", "Guam"},
        {"1684", "AS", "American Samoa"},
        {"1721", "SX", "Sint Maarten"},
        {"1758", "LC", "Saint Lucia"},
        {"1767", "DM", "Dominica"},
        {"1784", "VC", "Saint Vincent and the Grenadines"},
        {"1787", "PR", "Puerto Rico"},
        {"1939", "PR", "Puerto Rico"},
        {"1809", "DO", "Dominican Republic"},
        {"1829", "DO", "Dominican Republic"},
        {"1849", "DO", "Dominican Republic"},
        {"1868", "TT", "Trinidad and Tobago"},
        {"1869", "KN", "Saint Kitts and Nevis"},
        {"1876", "JM", "Jamaica"},
        {"1658", "JM", "Jamaica"},
        {"4779", "SJ", "Svalbard and Jan Mayen"},
        {"6723", "NF", "Norfolk Island"},
        {"6721", "AQ", "Antarctica"},
        {"5999", "CW", "Curacao"},
        {"5997", "BQ", "Caribbean Netherlands"},
        {"880", "BD", "Bangladesh"},
        {"977", "NP", "Nepal"},
        {"975", "BT", "Bhutan"},
        {"960", "MV", "Maldives"},
        {"971", "AE", "United Arab Emirates"},
        {"966", "SA", "Saudi Arabia"},
        {"974", "QA", "Qatar"},
        {"965", "KW", "Kuwait"},
        {"968", "OM", "Oman"},
        {"973", "BH", "Bahrain"},
        {"964", "IQ", "Iraq"},
        {"967", "YE", "Yemen"},
        {"962", "JO", "Jordan"},
        {"961", "LB", "Lebanon"},
        {"963", "SY", "Syria"},
        {"972", "IL", "Israel"},
        {"970", "PS", "Palestine"},
        {"353", "IE", "Ireland"},
        {"351", "PT", "Portugal"},
        {"352", "LU", "Luxembourg"},
        {"358", "FI", "Finland"},
        {"354", "IS", "Iceland"},
        {"420", "CZ", "Czechia"},
        {"421", "SK", "Slovakia"},
        {"359", "BG", "Bulgaria"},
        {"385", "HR", "Croatia"},
        {"386", "SI", "Slovenia"},
        {"387", "BA", "Bosnia and Herzegovina"},
        {"381", "RS", "Serbia"},
        {"382", "ME", "Montenegro"},
        {"389", "MK", "North Macedonia"},
        {"355", "AL", "Albania"},
        {"383", "XK", "Kosovo"},
        {"372", "EE", "Estonia"},
        {"371", "LV", "Latvia"},
        {"370", "LT", "Lithuania"},
        {"380", "UA", "Ukraine"},
        {"375", "BY", "Belarus"},
        {"373", "MD", "Moldova"},
        {"995", "GE", "Georgia"},
        {"374", "AM", "Armenia"},
        {"994", "AZ", "Azerbaijan"},
        {"357", "CY", "Cyprus"},
        {"356", "MT", "Malta"},
        {"376", "AD", "Andorra"},
        {"377", "MC", "Monaco"},
        {"378", "SM", "San Marino"},
        {"423", "LI", "Liechtenstein"},
        {"350", "GI", "Gibraltar"},
        {"298", "FO", "Faroe Islands"},
        {"299", "GL", "Greenland"},
        {"218", "LY", "Libya"},
        {"216", "TN", "Tunisia"},
        {"213", "DZ", "Algeria"},
        {"212", "MA", "Morocco"},
        {"249", "SD", "Sudan"},
        {"211", "SS", "South Sudan"},
        {"251", "ET", "Ethiopia"},
        {"291", "ER", "Eritrea"},
        {"253", "DJ", "Djibouti"},
        {"252", "SO", "Somalia"},
        {"254", "KE", "Kenya"},
        {"255", "TZ", "Tanzania"},
        {"256", "UG", "Uganda"},
        {"250", "RW", "Rwanda"},
        {"257", "BI", "Burundi"},
        {"258", "MZ", "Mozambique"},
        {"260", "ZM", "Zambia"},
        {"263", "ZW", "Zimbabwe"},
        {"265", "MW", "Malawi"},
        {"267", "BW", "Botswana"},
        {"264", "NA", "Namibia"},
        {"266", "LS", "Lesotho"},
        {"268", "SZ", "Eswatini"},
        {"261", "MG", "Madagascar"},
        {"230", "MU", "Mauritius"},
        {"248", "SC", "Seychelles"},
        {"269", "KM", "Comoros"},
        {"262", "RE", "Reunion"},
        {"244", "AO", "Angola"},
        {"243", "CD", "DR Congo"},
        {"242", "CG", "Congo"},
        {"241", "GA", "Gabon"},
        {"240", "GQ", "Equatorial Guinea"},
        {"237", "CM", "Cameroon"},
        {"236", "CF", "Central African Republic"},
        {"235", "TD", "Chad"},
        {"234", "NG", "Nigeria"},
        {"227", "NE", "Niger"},
        {"223", "ML", "Mali"},
        {"226", "BF", "Burkina Faso"},
        {"222", "MR", "Mauritania"},
        {"221", "SN", "Senegal"},
        {"220", "GM", "Gambia"},
        {"245", "GW", "Guinea-Bissau"},
        {"224", "GN", "Guinea"},
        {"232", "SL", "Sierra Leone"},
        {"231", "LR", "Liberia"},
        {"225", "CI", "Ivory Coast"},
        {"233", "GH", "Ghana"},
        {"228", "TG", "Togo"},
        {"229", "BJ", "Benin"},
        {"238", "CV", "Cabo Verde"},
        {"239", "ST", "Sao Tome and Principe"},
        {"290", "SH", "Saint Helena"},
        {"246", "IO", "British Indian Ocean Territory"},
        {"852", "HK", "Hong Kong"},
        {"853", "MO", "Macao"},
        {"886", "TW", "Taiwan"},
        {"850", "KP", "North Korea"},
        {"976", "MN", "Mongolia"},
        {"855", "KH", "Cambodia"},
        {"856", "LA", "Laos"},
        {"673", "BN", "Brunei"},
        {"670", "TL", "Timor-Leste"},
        {"998", "UZ", "Uzbekistan"},
        {"993", "TM", "Turkmenistan"},
        {"992", "TJ", "Tajikistan"},
        {"996", "KG", "Kyrgyzstan"},
        {"675", "PG", "Papua New Guinea"},
        {"679", "FJ", "Fiji"},
        {"677", "SB", "Solomon Islands"},
        {"678", "VU", "Vanuatu"},
        {"687", "NC", "New Caledonia"},
        {"689", "PF", "French Polynesia"},
        {"685", "WS", "Samoa"},
        {"676", "TO", "Tonga"},
        {"686", "KI", "Kiribati"},
        {"691", "FM", "Micronesia"},
        {"692", "MH", "Marshall Islands"},
        {"680", "PW", "Palau"},
        {"674", "NR", "Nauru"},
        {"688", "TV", "Tuvalu"},
        {"682", "CK", "Cook Islands"},
        {"683", "NU", "Niue"},
        {"690", "TK", "Tokelau"},
        {"681", "WF", "Wallis and Futuna"},
        {"502", "GT", "Guatemala"},
        {"501", "BZ", "Belize"},
        {"503", "SV", "El Salvador"},
        {"504", "HN", "Honduras"},
        {"505", "NI", "Nicaragua"},
        {"506", "CR", "Costa Rica"},
        {"507", "PA", "Panama"},
        {"509", "HT", "Haiti"},
        {"297", "AW", "Aruba"},
        {"590", "GP", "Guadeloupe"},
        {"596", "MQ", "Martinique"},
        {"594", "GF", "French Guiana"},
        {"508", "PM", "Saint Pierre and Miquelon"},
        {"500", "FK", "Falkland Islands"},
        {"593", "EC", "Ecuador"},
        {"591", "BO", "Bolivia"},
        {"595", "PY", "Paraguay"},
        {"598", "UY", "Uruguay"},
        {"592", "GY", "Guyana"},
        {"597", "SR", "Suriname"},
        {"92", "PK", "Pakistan"},
        {"91", "IN", "India"},
        {"93", "AF", "Afghanistan"},
        {"94", "LK", "Sri Lanka"},
        {"98", "IR", "Iran"},
        {"90", "TR", "Turkey"},
        {"44", "GB", "United Kingdom"},
        {"33", "FR", "France"},
        {"49", "DE", "Germany"},
        {"39", "IT", "Italy"},
        {"34", "ES", "Spain"},
        {"31", "NL", "Netherlands"},
        {"32", "BE", "Belgium"},
        {"41", "CH", "Switzerland"},
        {"43", "AT", "Austria"},
        {"45", "DK", "Denmark"},
        {"46", "SE", "Sweden"},
        {"47", "NO", "Norway"},
        {"48", "PL", "Poland"},
        {"36", "HU", "Hungary"},
        {"30", "GR", "Greece"},
        {"40", "RO", "Romania"},
        {"76", "KZ", "Kazakhstan"},
        {"77", "KZ", "Kazakhstan"},
        {"20", "EG", "Egypt"},
        {"27", "ZA", "South Africa"},
        {"86", "CN", "China"},
        {"81", "JP", "Japan"},
        {"82", "KR", "South Korea"},
        {"84", "VN", "Vietnam"},
        {"66", "TH", "Thailand"},
        {"60", "MY", "Malaysia"},
        {"65", "SG", "Singapore"},
        {"62", "ID", "Indonesia"},
        {"63", "PH", "Philippines"},
        {"95", "MM", "Myanmar"},
        {"61", "AU", "Australia"},
        {"64", "NZ", "New Zealand"},
        {"52", "MX", "Mexico"},
        {"53", "CU", "Cuba"},
        {"55", "BR", "Brazil"},
        {"54", "AR", "Argentina"},
        {"56", "CL", "Chile"},
        {"57", "CO", "Colombia"},
        {"51", "PE", "Peru"},
        {"58", "VE", "Venezuela"},
        {"1", "US", "United States"},
        {"7", "RU", "Russia"},
        {"", "BV", "Bouvet Island"},
        {"", "HM", "Heard Island and McDonald Islands"},
        {"", "GS", "South Georgia and the South Sandwich Islands"},
        {"", "TF", "French Southern Territories"},
        {"", "UM", "United States Minor Outlying Islands"},
        {"", "BL", "Saint Barthelemy"},
        {"", "MF", "Saint Martin"},
    };
    private static String countryNameForCode(String code) {
        if (code == null) return "";
        String c = code.trim().toUpperCase(java.util.Locale.ENGLISH);
        if ("UK".equals(c)) c = "GB"; // legacy alias
        if (c.length() != 2 || "XX".equals(c) || "ZZ".equals(c)
                || "XA".equals(c) || "QO".equals(c) || "T1".equals(c)
                || "A1".equals(c) || "A2".equals(c) || "EU".equals(c)) {
            return "";
        }
        for (String[] row : COUNTRY_TABLE) {
            if (row[1].equals(c)) return row[2];
        }
        String name = new java.util.Locale("", c)
            .getDisplayCountry(java.util.Locale.ENGLISH);
        return name == null || name.equals(c) ? "" : name;
    }
    /** WhatsApp number -> country name from its dial code, or "". */
    private static String countryNameFromPhone(String whatsapp) {
        if (whatsapp == null) return "";
        String raw = whatsapp.trim();
        // Masked ("Hidden (no permission)") or local-format numbers
        // are never guessed at.
        if (!raw.startsWith("+") && !raw.startsWith("00")) return "";
        String digits = raw.replaceAll("\\D", "");
        if (digits.startsWith("00")) digits = digits.substring(2);
        if (digits.length() < 7) return "";
        for (String[] row : COUNTRY_TABLE) {
            if (!row[0].isEmpty() && digits.startsWith(row[0])) {
                return row[2];
            }
        }
        return "";
    }
    /**
     * {label, value} country row for one user-shaped object (user,
     * profile-approval request, community item with prefix
     * "submitter", chat thread, visit). Copy text built from these
     * rows reads exactly "Country: Pakistan" /
     * "Country from phone code: India" / "Country: not known yet".
     * connectionCode is the stored cf code when the object carries
     * one outside the country fields (location.country, visit
     * country); whatsapp is read only when visible to this admin.
     */
    private static String[] countryRow(JSONObject obj, String prefix,
                                       String connectionCode,
                                       String whatsapp) {
        String label = ApiClient.s(obj, prefix + "CountryLabel");
        if (prefix.isEmpty() && label.isEmpty()) {
            label = ApiClient.s(obj, "countryLabel");
        }
        String name = ApiClient.s(obj, prefix + "CountryName");
        if (prefix.isEmpty() && name.isEmpty()) {
            name = ApiClient.s(obj, "countryName");
        }
        String source = ApiClient.s(obj, prefix + "CountrySource");
        if (prefix.isEmpty() && source.isEmpty()) {
            source = ApiClient.s(obj, "countrySource");
        }
        if (!label.isEmpty()) {
            int cut = label.indexOf(": ");
            if (cut > 0) {
                return new String[]{label.substring(0, cut),
                    label.substring(cut + 2)};
            }
            return new String[]{"Country", label};
        }
        if (!name.isEmpty()) {
            return "phone".equals(source)
                ? new String[]{"Country from phone code", name}
                : new String[]{"Country", name};
        }
        String fromConnection = countryNameForCode(connectionCode);
        if (!fromConnection.isEmpty()) {
            return new String[]{"Country", fromConnection};
        }
        String fromPhone = countryNameFromPhone(whatsapp);
        if (!fromPhone.isEmpty()) {
            return new String[]{"Country from phone code", fromPhone};
        }
        return new String[]{"Country", "not known yet"};
    }
    private static String countryLine(JSONObject obj, String prefix,
                                      String connectionCode,
                                      String whatsapp) {
        String[] row = countryRow(obj, prefix, connectionCode, whatsapp);
        return row[0] + ": " + row[1];
    }
    /** Country row for a user object (detail, waiting, profile). */
    private static String[] userCountryRow(JSONObject user) {
        return countryRow(user, "",
            ApiClient.s(ApiClient.obj(user, "location"), "country"),
            ApiClient.s(user, "whatsapp"));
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
        // Country as a name, never a bare code ("Lahore, Punjab,
        // Pakistan", not "PK"). City/region may be missing; the
        // country row below still shows at minimum the country.
        String locText = joinNonEmpty(", ", ApiClient.s(loc, "city"),
            ApiClient.s(loc, "region"),
            firstNonEmpty(ApiClient.s(loc, "countryName"),
                countryNameForCode(ApiClient.s(loc, "country"))));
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
        String presence = Presence.label(user);
        if (!presence.isEmpty()) addRow(rows, "Presence", presence);
        addRow(rows, "Email", ApiClient.s(user, "email"));
        addRow(rows, "WhatsApp", ApiClient.s(user, "whatsapp"));
        // Country always, right after the contact fields: connection
        // country, else phone-code country, else not known yet.
        // Copy (this page / all users / full details) uses these
        // rows, so the country is copied with the same honest label
        // and the same phone/email masking as on screen.
        String[] country = userCountryRow(user);
        addRow(rows, country[0], country[1]);
        String gender = PublicScreens.genderLabel(ApiClient.s(user, "gender"));
        addRow(rows, "Gender", gender.isEmpty() ? "Not set" : gender);
        addRow(rows, "Status", statusOf(user));
        if (!ApiClient.s(user, "blockedAt").isEmpty()) {
            addRow(rows, "Blocked on", ApiClient.fmtDate(
                ApiClient.s(user, "blockedAt")));
        }
        // Presence (nested or flattened, see Presence). Admin
        // sees it regardless of the member's everyone/admins/
        // nobody choice; the choice itself is shown too. These
        // rows feed detail, View profile copy, copy this page
        // and copy all users, so presence is copied as well.
        String presenceVis = Presence.visibilityOf(user);
        if (!presenceVis.isEmpty()) {
            addRow(rows, "Online and last seen visible to",
                Presence.visibilityLabel(presenceVis));
        }
        Boolean publicChatNotif =
            Presence.publicChatNotificationsOf(user);
        if (publicChatNotif != null) {
            addRow(rows, "Public chat notifications",
                publicChatNotif.booleanValue() ? "On" : "Off");
        }
        addRow(rows, "Registered", ApiClient.fmtDate(
            firstNonEmpty(ApiClient.s(user, "createdAt"),
                ApiClient.s(user, "registeredAt"))));
        if (user.has("emailVerified")) {
            addRow(rows, "Email verified",
                ApiClient.b(user, "emailVerified") ? "Yes" : "No");
        }
        if (user.has("approvalBlocked")) {
            addRow(rows, "Approval requests",
                ApiClient.b(user, "approvalBlocked")
                    ? "Blocked" : "Allowed");
        }
        String userCity = ApiClient.s(user, "userCity");
        addRow(rows, "City (written by user)", userCity.isEmpty() ? "Not given" : userCity);
        if (registrationComplete(user)) {
        // Profile: admin sees every field, public or private.
        String qualification = ApiClient.s(user, "qualification");
        addRow(rows, "Qualification",
            qualification.isEmpty() ? "Not given" : qualification);
        String aboutMe = ApiClient.s(user, "aboutMe");
        addRow(rows, "About me", aboutMe.isEmpty() ? "Not given" : aboutMe);
        String hobbies = ApiClient.s(user, "hobbies");
        addRow(rows, "Hobbies", hobbies.isEmpty() ? "Not given" : hobbies);
        // Rich profile categories: admin sees every field, public or
        // private. Email/WhatsApp above have no public option.
        String[][] richFields = {
            {"occupation", "Occupation"},
            // The member's own written profile country, distinct
            // from the connection/phone country row above.
            {"country", "Country (written by user)"},
            {"languages", "Languages"},
            {"favouriteBook", "Favourite book"},
            {"favouriteMusic", "Favourite music"},
            {"favouriteFood", "Favourite food"},
            {"favouriteSport", "Favourite sport"},
            {"interests", "Interests"}, {"skills", "Skills"},
            {"isStudent", "Student"}, {"isEmployed", "Employed"},
            {"availableToHelp", "Available to help others"},
            {"interestedInVoiceChatRooms",
                "Interested in voice chat rooms"},
        };
        for (String[] f : richFields) {
            String value = ApiClient.s(user, f[0]);
            addRow(rows, f[1], value.isEmpty() ? "Not given"
                : profileChangeValue(f[0], value));
        }
        String dateOfBirth = ApiClient.s(user, "dateOfBirth");
        addRow(rows, "Date of birth", dateOfBirth.isEmpty()
            ? "Not given"
            : PublicScreens.dateOfBirthText(dateOfBirth));
        addRow(rows, "Profile visibility", profileVisibilityText(user));
        }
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
    /**
     * "Qualification public, About me private, ..." Defaults match
     * the server when no choice is stored yet. Email and WhatsApp
     * are never public and have no toggle.
     */
    static String profileVisibilityText(JSONObject user) {
        JSONObject vis = ApiClient.obj(user, "profileVisibility");
        if (vis.length() == 0) {
            JSONObject profile = ApiClient.obj(user, "profile");
            vis = ApiClient.obj(profile, "visibility");
        }
        String[][] fields = {
            {"qualification", "Qualification", "public"},
            {"aboutMe", "About me", "public"},
            {"hobbies", "Hobbies", "public"},
            {"occupation", "Occupation", "public"},
            {"country", "Country", "public"},
            {"languages", "Languages", "public"},
            {"favouriteBook", "Favourite book", "public"},
            {"favouriteMusic", "Favourite music", "public"},
            {"favouriteFood", "Favourite food", "public"},
            {"favouriteSport", "Favourite sport", "public"},
            {"interests", "Interests", "public"},
            {"skills", "Skills", "public"},
            {"isStudent", "Student", "private"},
            {"isEmployed", "Employed", "private"},
            {"availableToHelp", "Available to help others", "public"},
            {"interestedInVoiceChatRooms",
                "Interested in voice chat rooms", "public"},
            {"dateOfBirth", "Date of birth", "private"},
            {"city", "City", "public"},
            {"gender", "Gender", "private"},
        };
        StringBuilder sb = new StringBuilder();
        for (String[] f : fields) {
            String v = ApiClient.s(vis, f[0]);
            if (!"public".equals(v) && !"private".equals(v)) v = f[2];
            if (sb.length() > 0) sb.append(", ");
            sb.append(f[1]).append(" ").append(v);
        }
        sb.append(". Email and WhatsApp are never public.");
        return sb.toString();
    }
    /**
     * Full profile rows for View profile: every profile field, each
     * its own swipe stop, with the member's public/private choice.
     * Email/WhatsApp show the server-masked value for this admin's
     * viewEmail/viewPhone rights and are never public. Copy full
     * details / copy this page / copy all users all use userToText
     * (userFields above), so they include these complete profile
     * fields with the same masking.
     */
    static List<String[]> profileRows(JSONObject user) {
        JSONObject vis = ApiClient.obj(user, "profileVisibility");
        if (vis.length() == 0) {
            vis = ApiClient.obj(ApiClient.obj(user, "profile"),
                "visibility");
        }
        List<String[]> rows = new ArrayList<String[]>();
        addRow(rows, "Name", ApiClient.s(user, "name"));
        String presence = Presence.label(user);
        if (!presence.isEmpty()) addRow(rows, "Presence", presence);
        addRow(rows, "Email", ApiClient.s(user, "email")
            + ", private, never public");
        addRow(rows, "WhatsApp", ApiClient.s(user, "whatsapp")
            + ", private, never public");
        String[] country = userCountryRow(user);
        addRow(rows, country[0],
            country[1] + ", shown to admin team only");
        String[][] fields = {
            {"gender", "Gender", "private"},
            {"qualification", "Qualification", "public"},
            {"occupation", "Occupation", "public"},
            {"aboutMe", "About me", "public"},
            {"hobbies", "Hobbies", "public"},
            {"interests", "Interests", "public"},
            {"skills", "Skills", "public"},
            {"languages", "Languages", "public"},
            {"favouriteBook", "Favourite book", "public"},
            {"favouriteMusic", "Favourite music", "public"},
            {"favouriteFood", "Favourite food", "public"},
            {"favouriteSport", "Favourite sport", "public"},
            {"city", "City", "public"},
            {"country", "Country (written by user)", "public"},
            {"dateOfBirth", "Date of birth", "private"},
            {"isStudent", "Student", "private"},
            {"isEmployed", "Employed", "private"},
            {"availableToHelp", "Available to help others", "public"},
            {"interestedInVoiceChatRooms",
                "Interested in voice chat rooms", "public"},
        };
        for (String[] f : fields) {
            // Before registration is complete only the fields
            // given at registration show (gender, city).
            if (!registrationComplete(user)
                    && !"gender".equals(f[0])
                    && !"city".equals(f[0])) {
                continue;
            }
            String value = "city".equals(f[0])
                ? firstNonEmpty(ApiClient.s(user, "userCity"),
                    ApiClient.s(ApiClient.obj(user, "profile"), "city"))
                : ApiClient.s(user, f[0]);
            String shown = value.isEmpty() ? "Not given"
                : profileChangeValue(f[0], value);
            String choice = ApiClient.s(vis, f[0]);
            if (!"public".equals(choice)
                    && !"private".equals(choice)) {
                choice = f[2];
            }
            addRow(rows, f[1], shown + ", " + choice);
        }
        return rows;
    }

    /** Full profile screen: each field a separate swipe stop. */
    public static Ui.Screen viewProfile(final MainActivity act,
                                        final JSONObject user) {
        String name = firstNonEmpty(ApiClient.s(user, "name"),
            ApiClient.s(user, "email"), "User");
        final Ui.Screen screen =
            new Ui.Screen(act, "Profile, " + name);
        screen.hint("Full profile. Each field is separate. "
            + "Public or private is the member's choice for other "
            + "members; the admin team sees every field. Email and "
            + "WhatsApp are never public.");
        for (String[] row : profileRows(user)) {
            screen.line(row[0] + ": " + row[1]);
        }
        screen.placeStatus();
        if (ApiClient.can(act, "copyUsers")) {
            screen.button("Copy full details", new Ui.Action() {
                public void run() {
                    copy(act, screen, userToText(user),
                        "Copied. " + name);
                }
            });
        }
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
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
    /** Registration complete only after approval (owner order
     *  2026-12-23): unverified sits in verification-incomplete,
     *  verified waits for approval, approved is a member.
     *  Profile fields that can only be set later (occupation
     *  and similar) must not show before registration is
     *  complete; after approval the full profile shows. */
    private static boolean registrationComplete(JSONObject user) {
        String status = statusOf(user);
        return "approved".equals(status) || "blocked".equals(status);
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

    // ---------- members by category / survey ----------
    // Owner order 2026-12-21: Select country lists only the
    // countries members actually come from, each with its count
    // in one swipe; a new country appears by itself. Same for
    // status, gender, city, device, versions, joined month,
    // online, language and email verified. Needs viewUsers and
    // the memberSurvey right; server enforces both.
    public static Ui.Screen memberCategories(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act,
            "Members by category");
        screen.line("Choose a category. Each choice tells its "
            + "count in one swipe. Only values members actually "
            + "have are listed, and a new value appears by itself "
            + "when a member with it joins.");
        final android.widget.LinearLayout box =
            new android.widget.LinearLayout(act);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        screen.add(box);
        box.addView(Ui.loadingText(act));
        screen.placeStatus();
        final Ui.Action load = new Ui.Action() {
            public void run() {
                ApiClient.get(act, "/api/admin/member-categories",
                    true, new ApiClient.Callback() {
                    public void onOk(JSONObject data) {
                        if (!act.isCurrent(screen)) return;
                        box.removeAllViews();
                        // Total once only (owner 2026-12-24):
                        // registered and approved here, never
                        // repeated with every category below.
                        addLine(act, box, "Registered members, "
                            + data.optInt("registeredMembers",
                                data.optInt("totalMembers", 0))
                            + ". Approved members, "
                            + data.optInt("approvedMembers", 0));
                        JSONArray groups = ApiClient.arr(data, "groups");
                        for (int i = 0; i < groups.length(); i++) {
                            final JSONObject group =
                                groups.optJSONObject(i);
                            if (group == null) continue;
                            JSONArray options =
                                ApiClient.arr(group, "options");
                            String select = firstNonEmpty(
                                ApiClient.s(group, "selectLabel"),
                                "Select " + ApiClient.s(group, "label"));
                            addButton(act, box, select + ", "
                                + options.length() + " choices",
                                new Ui.Action() {
                                public void run() {
                                    act.navShow(new Ui.Factory() {
                                        public Ui.Screen create() {
                                            return memberCategoryOptions(
                                                act, group);
                                        }
                                    });
                                }
                            });
                        }
                        screen.info("");
                    }
                    public void onError(ApiClient.ApiException e) {
                        if (!act.isCurrent(screen)) return;
                        box.removeAllViews();
                        if (!handle401(act, e)) screen.err(e.getMessage());
                    }
                });
            }
        };
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        screen.onResume = new Runnable() {
            public void run() { load.run(); }
        };
        load.run();
        return screen;
    }
    private static Ui.Screen memberCategoryOptions(
            final MainActivity act, final JSONObject group) {
        String select = firstNonEmpty(ApiClient.s(group, "selectLabel"),
            "Select " + ApiClient.s(group, "label"));
        final Ui.Screen screen = new Ui.Screen(act, select);
        final String groupKey = ApiClient.s(group, "key");
        final JSONArray options = ApiClient.arr(group, "options");
        final String[] search = {""};
        final Runnable[] paintRef = new Runnable[1];
        final EditText[] searchRef = new EditText[1];
        searchRef[0] = screen.searchRow("Search",
            "Exact search in this list. For example, Pak finds "
                + "Pakistan.",
            new Ui.Action() {
                public void run() {
                    search[0] = searchRef[0].getText().toString()
                        .trim();
                    if (paintRef[0] != null) paintRef[0].run();
                }
            },
            new Ui.Action() {
                public void run() {
                    search[0] = "";
                    if (paintRef[0] != null) paintRef[0].run();
                }
            });
        final EditText searchInput = searchRef[0];
        final android.widget.LinearLayout box =
            new android.widget.LinearLayout(act);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        final Runnable paint = new Runnable() {
            public void run() {
                box.removeAllViews();
                int shown = 0;
                for (int i = 0; i < options.length(); i++) {
                    final JSONObject option = options.optJSONObject(i);
                    if (option == null) continue;
                    final String label = ApiClient.s(option, "label");
                    if (!search[0].isEmpty()
                            && !label.toLowerCase().contains(
                                search[0].toLowerCase())) {
                        continue;
                    }
                    shown++;
                    final String value = ApiClient.s(option, "value");
                    addButton(act, box, label + ", "
                        + option.optInt("count", 0) + " members",
                        new Ui.Action() {
                        public void run() {
                            act.navShow(new Ui.Factory() {
                                public Ui.Screen create() {
                                    return userList(act, "registered",
                                        label + " members",
                                        groupKey, value);
                                }
                            });
                        }
                    });
                }
                if (shown == 0) {
                    addLine(act, box, search[0].isEmpty()
                        ? "No members yet."
                        : "No choice matches that exact search.");
                }
            }
        };

        paintRef[0] = paint;
        screen.add(box, 6);
        screen.placeStatus();
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        paint.run();
        return screen;
    }

    // ---------- user lists ----------
    public static Ui.Screen userList(final MainActivity act, final String category,
                                     final String label) {
        return userList(act, category, label, "", "");
    }
    private static Ui.Screen userList(final MainActivity act, final String category,
                                     final String label,
                                     final String group, final String value) {
        // Waiting users are hidden without the approveUsers
        // Right, however this screen was reached (dashboard,
        // notification tap, older saved screen).
        if ("waiting".equals(category)
                && !canApproveUsers(act)) {
            Ui.Screen denied = new Ui.Screen(act, label);
            denied.line("Waiting for approval users are shown "
                + "only to the Owner and to Admins with the "
                + "Approve new users right.");
            denied.placeStatus();
            denied.button("Back", new Ui.Action() {
                public void run() { act.navBack(); }
            });
            return denied;
        }
        final Ui.Screen screen = new Ui.Screen(act, label);
        if ("waiting".equals(category)
                && !FeatureStates.manualApprovalOn(act)) {
            screen.line(manualApprovalOffText());
        }
        final int[] page = {1};
        final int[] totalPages = {1};
        final int[] total = {0};
        final String[] search = {""};
        final List<JSONObject> users = new ArrayList<JSONObject>();
        final Ui.Action[] loadRef = new Ui.Action[1];
        final EditText[] searchRef = new EditText[1];
        searchRef[0] = screen.searchRow("Search",
            "Exact search only, in all fields. For example, 534 "
                + "finds only 534 together. You can also search "
                + "a country, for example Pakistan.",
            new Ui.Action() {
                public void run() {
                    search[0] = searchRef[0].getText().toString()
                        .trim();
                    page[0] = 1;
                    if (loadRef[0] != null) loadRef[0].run();
                }
            },
            new Ui.Action() {
                public void run() {
                    search[0] = "";
                    page[0] = 1;
                    if (loadRef[0] != null) loadRef[0].run();
                }
            });
        final EditText searchInput = searchRef[0];
        final android.widget.LinearLayout listBox =
            new android.widget.LinearLayout(act);
        listBox.setOrientation(android.widget.LinearLayout.VERTICAL);
        final android.widget.TextView pageLine = Ui.lineText(act, "");
        final Ui.Action load = new Ui.Action() {
            public void run() {
                String path = "/api/admin/users?category=" + ApiClient.enc(category)
                    + "&page=" + page[0]
                    + (group.isEmpty() ? ""
                        : "&group=" + ApiClient.enc(group)
                            + "&value=" + ApiClient.enc(value))
                    + (search[0].isEmpty() ? ""
                        : "&search=" + ApiClient.enc(search[0]));
                screen.info("Loading. Please wait.");
                ApiClient.get(act, path, true, new ApiClient.Callback() {
                    public void onOk(JSONObject data) {
                        if (!act.isCurrent(screen)) return;
                        users.clear();
                        JSONArray arr = ApiClient.arr(data, "users");
                        for (int idx = 0; idx < arr.length() && users.size() < 20; idx++) {
                            JSONObject u = arr.optJSONObject(idx);
                            // Waiting users stay hidden in every
                            // list without approveUsers (the
                            // waiting list itself is guarded
                            // above); the server hides them too.
                            if (u != null && (canApproveUsers(act)
                                    || !isWaitingUser(u))) {
                                users.add(u);
                            }
                        }
                        totalPages[0] = Math.max(1, data.optInt("totalPages", 1));
                        total[0] = data.optInt("total", users.size());
                        listBox.removeAllViews();
                        if (users.isEmpty()) {
                            addLine(act, listBox, arr.length() > 0
                                ? "No users to show on this page."
                                : search[0].isEmpty()
                                ? "No users in this category."
                                : "No user matches that exact search.");
                        } else {
                            for (final JSONObject user : users) {
                                String name = firstNonEmpty(
                                    ApiClient.s(user, "name"),
                                    ApiClient.s(user, "email"), "User");
                                String[] crow = userCountryRow(user);
                                String rowLabel = name
                                    + Presence.suffix(user) + ", "
                                    + ApiClient.fmtDate(firstNonEmpty(
                                        ApiClient.s(user, "createdAt"),
                                        ApiClient.s(user, "registeredAt")))
                                    + ", " + statusOf(user)
                                    + ". " + crow[0] + ": " + crow[1];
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
        loadRef[0] = load;
        screen.add(listBox, 6);
        listBox.addView(Ui.loadingText(act));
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
                            group, value,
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
                                     final String group, final String value,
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
            + (group.isEmpty() ? ""
                : "&group=" + ApiClient.enc(group)
                    + "&value=" + ApiClient.enc(value))
            + (search.isEmpty() ? "" : "&search=" + ApiClient.enc(search));
        ApiClient.get(act, path, true, new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                JSONArray arr = ApiClient.arr(data, "users");
                int n = count;
                for (int idx = 0; idx < arr.length(); idx++) {
                    JSONObject u = arr.optJSONObject(idx);
                    if (u == null) continue;
                    // Same waiting-user hiding as the list.
                    if (!canApproveUsers(act)
                            && isWaitingUser(u)) {
                        continue;
                    }
                    if (out.length() > 0) out.append("\n\n---\n\n");
                    out.append(userToText(u));
                    n++;
                }
                copyAllUsers(act, screen, category, search, group, value,
                    totalPages,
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
        // A waiting user's details are hidden without the
        // approveUsers Right, however they were reached.
        if (isWaitingUser(user)
                && !canApproveUsers(act)) {
            Ui.Screen denied = new Ui.Screen(act, "User");
            denied.line("Waiting for approval users are shown "
                + "only to the Owner and to Admins with the "
                + "Approve new users right.");
            denied.placeStatus();
            denied.button("Back", new Ui.Action() {
                public void run() { act.navBack(); }
            });
            return denied;
        }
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
        JSONArray blockHistory = ApiClient.arr(user, "blockHistory");
        if (blockHistory.length() > 0) {
            screen.subheading("Block history");
            for (int i = 0; i < blockHistory.length(); i++) {
                JSONObject e = blockHistory.optJSONObject(i);
                if (e == null) continue;
                screen.line(("blocked".equals(
                        ApiClient.s(e, "action"))
                        ? "Blocked" : "Unblocked")
                    + ": " + ApiClient.fmtDate(
                        ApiClient.s(e, "createdAt"))
                    + (ApiClient.s(e, "detail").isEmpty() ? ""
                        : ". " + ApiClient.s(e, "detail")));
            }
        }
        screen.placeStatus();
        final String userId = ApiClient.s(user, "id");
        screen.button("View profile, " + name, new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return viewProfile(act, user);
                    }
                });
            }
        });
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
                                + (FeatureStates
                                    .manualApprovalOn(act)
                                    ? " is now waiting for approval."
                                    : " is approved automatically, "
                                        + "because Manual account "
                                        + "approval is Off."));
                    }
                });
        }
        if (isWaitingUser(user)
                && !FeatureStates.manualApprovalOn(act)) {
            screen.line(manualApprovalOffText());
        }
        if (!statusOf(user).equals("approved")
                && canApproveUsers(act)) {
            screen.button("Approve " + name, new Ui.Action() {
                public void run() {
                    actOnUser(act, screen,
                        "/api/admin/users/" + ApiClient.enc(userId) + "/approve",
                        "Approve. " + name);
                }
            });
        }
        if (statusOf(user).equals("blocked")
                && ApiClient.can(act, "unblockUsers")) {
            screen.button("Unblock " + name, new Ui.Action() {
                public void run() {
                    actOnUser(act, screen,
                        "/api/admin/users/" + ApiClient.enc(userId) + "/unblock",
                        "Unblock. " + name);
                }
            });
        }
        if (!statusOf(user).equals("blocked")
                && ApiClient.can(act, "blockUsers")) {
            screen.button("Block " + name, new Ui.Action() {
                public void run() {
                    actOnUser(act, screen,
                        "/api/admin/users/" + ApiClient.enc(userId) + "/block",
                        "Block. " + name);
                }
            });
        }
        if (ApiClient.can(act, "deleteUsers")) {
            screen.button("Delete account, " + name, new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return deleteUserConfirm(act, user);
                        }
                    });
                }
            });
        }
        if (ApiClient.can(act, "chatModeration")) {
            final boolean[] muted = {ApiClient.b(user, "chatMuted")};
            final Button[] muteBtn = new Button[1];
            muteBtn[0] = Ui.barButton(act, "", new Ui.Action() {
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
        // Approval-request block: either right is enough; owner
        // always (ApiClient.can is true for the owner). Starting
        // state comes from the detail field approvalBlocked.
        if (ApiClient.can(act, "profileApprovals")
                || ApiClient.can(act, "communityModeration")) {
            addApprovalBlockButton(act, screen, userId, name,
                ApiClient.b(user, "approvalBlocked"));
        }
        // Member Permissions (Admin-only): one closed section
        // inside this member's profile, so the profile itself
        // does not grow. Server enforces manageFeatureControl.
        if (ApiClient.can(act, "manageFeatureControl")) {
            screen.button("Member Permissions, " + name
                    + ". Open or close one facility for this "
                    + "member only",
                new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return memberPermissions(
                                    act, userId, name);
                            }
                        });
                    }
                });
        }
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }

    /**
     * Member Permissions for one member: every tool/feature
     * from FeatureStates.ITEMS (BCW-prefixed labels) with
     * Default / Always On / Always Off. Default follows
     * global Feature Control; Always On opens it for this
     * member alone; Always Off closes it for them. Reset
     * returns all to Default. The Owner can never be
     * restricted, so for the Owner account this only says so.
     * Nothing here is shown to other members.
     */
    private static Ui.Screen memberPermissions(
            final MainActivity act, final String userId,
            final String name) {
        final Ui.Screen screen = new Ui.Screen(act,
            "Member Permissions, " + name);
        screen.line("These choices apply to " + name
            + " only. Default follows Feature control for "
            + "everyone. Always On opens that facility for "
            + "this member even while it is closed for others. "
            + "Always Off closes it for this member even while "
            + "it is open for others. Other members never see "
            + "this.");
        final android.widget.LinearLayout box =
            new android.widget.LinearLayout(act);
        box.setOrientation(
            android.widget.LinearLayout.VERTICAL);
        screen.add(box);
        box.addView(Ui.loadingText(act));
        screen.placeStatus();
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        ApiClient.get(act, "/api/admin/users/"
                + ApiClient.enc(userId) + "/member-permissions",
            true, new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    if (!act.isCurrent(screen)) return;
                    paintMemberPermissions(act, screen, box,
                        userId, name, data);
                }
                public void onError(ApiClient.ApiException e) {
                    if (!act.isCurrent(screen)) return;
                    if (handle401(act, e)) return;
                    box.removeAllViews();
                    screen.err(e.getMessage());
                }
            });
        return screen;
    }

    private static void paintMemberPermissions(
            final MainActivity act, final Ui.Screen screen,
            final android.widget.LinearLayout box,
            final String userId, final String name,
            final JSONObject data) {
        box.removeAllViews();
        if (ApiClient.b(data, "isOwner")) {
            box.addView(Ui.lineText(act,
                "This is the Owner account. The Owner is never "
                + "excluded from any facility, so Member "
                + "Permissions cannot be set here."));
            return;
        }
        final JSONObject overrides =
            ApiClient.obj(data, "overrides");
        final JSONObject global =
            ApiClient.obj(data, "featureStates");
        JSONArray keys = ApiClient.arr(data, "keys");
        final java.util.Set<String> allowed =
            new java.util.HashSet<String>();
        for (int i = 0; i < keys.length(); i++) {
            allowed.add(keys.optString(i));
        }
        String group = "";
        for (final String[] item : FeatureStates.ITEMS) {
            if (!allowed.contains(item[0])) continue;
            if (!item[2].equals(group)) {
                group = item[2];
                box.addView(Ui.lineText(act, group));
            }
            final String value = ApiClient.s(overrides, item[0]);
            final String globalState =
                ApiClient.s(global, item[0]);
            String choice = "always-on".equals(value)
                ? "Always On"
                : "always-off".equals(value) ? "Always Off"
                : "Default, Feature control: "
                    + FeatureStates.stateWords(
                        globalState.isEmpty()
                            ? FeatureStates.defaultState(item[0])
                            : globalState);
            Button btn = Ui.barButton(act,
                item[1] + ": " + choice, new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return memberPermissionChoice(
                                    act, userId, name, item,
                                    value, globalState);
                            }
                        });
                    }
                });
            box.addView(btn);
        }
        Button reset = Ui.barButton(act,
            "Reset all to Default, " + name, new Ui.Action() {
                public void run() {
                    saveMemberPermission(act, screen, box,
                        userId, name, null, null);
                }
            });
        box.addView(reset);
    }

    private static Ui.Screen memberPermissionChoice(
            final MainActivity act, final String userId,
            final String name, final String[] item,
            final String current, final String globalState) {
        final Ui.Screen screen = new Ui.Screen(act,
            item[1] + ", " + name);
        screen.line("Feature control for everyone: "
            + FeatureStates.stateWords(globalState.isEmpty()
                ? FeatureStates.defaultState(item[0])
                : globalState)
            + ". Choose for " + name + " only.");
        screen.placeStatus();
        final String[][] choices = {
            {"default", "Default. Follow Feature control"},
            {"always-on", "Always On for " + name
                + ", even while closed for others"},
            {"always-off", "Always Off for " + name
                + ", even while open for others"},
        };
        for (final String[] choice : choices) {
            boolean selected = choice[0].equals(
                current.isEmpty() ? "default" : current);
            screen.button(choice[1]
                    + (selected ? ", selected" : ""),
                new Ui.Action() {
                    public void run() {
                        JSONObject body = new JSONObject();
                        try {
                            body.put("featureKey", item[0]);
                            body.put("value", choice[0]);
                        } catch (Exception ignored) {}
                        screen.info("Please wait");
                        ApiClient.post(act,
                            "/api/admin/users/"
                                + ApiClient.enc(userId)
                                + "/member-permissions",
                            body, new ApiClient.Callback() {
                                public void onOk(
                                        JSONObject data) {
                                    String msg = ApiClient.s(
                                        data, "message");
                                    act.navBack();
                                    act.announceCurrent(
                                        item[1] + ": "
                                        + choice[1] + ". "
                                        + (msg.isEmpty()
                                            ? "Saved." : msg));
                                }
                                public void onError(
                                        ApiClient.ApiException e) {
                                    if (!handle401(act, e)) {
                                        screen.err(
                                            e.getMessage());
                                    }
                                }
                            });
                    }
                });
        }
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }

    private static void saveMemberPermission(
            final MainActivity act, final Ui.Screen screen,
            final android.widget.LinearLayout box,
            final String userId, final String name,
            String key, String value) {
        JSONObject body = new JSONObject();
        try {
            if (key == null) body.put("resetAll", true);
            else {
                body.put("featureKey", key);
                body.put("value", value);
            }
        } catch (Exception ignored) {}
        screen.info("Please wait");
        ApiClient.post(act, "/api/admin/users/"
                + ApiClient.enc(userId) + "/member-permissions",
            body, new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    if (!act.isCurrent(screen)) return;
                    paintMemberPermissions(act, screen, box,
                        userId, name, data);
                    String msg = ApiClient.s(data, "message");
                    screen.ok(msg.isEmpty() ? "Saved." : msg);
                }
                public void onError(ApiClient.ApiException e) {
                    if (!act.isCurrent(screen)) return;
                    if (!handle401(act, e)) {
                        screen.err(e.getMessage());
                    }
                }
            });
    }
    private static void paintThreadBlock(Button btn, boolean blocked,
                                         String userName) {
        btn.setText(blocked
            ? "Unblock " + userName
                + " for messaging admin team, currently blocked"
            : "Block " + userName + " from messaging admin team");
    }
    private static void paintMute(Button btn, boolean muted, String name) {
        btn.setText((muted ? "Unmute in public chat, " : "Mute in public chat, ")
            + name);
    }
    private static void paintApprovalBlock(Button btn, boolean blocked,
                                           String name) {
        btn.setText((blocked
            ? "Unblock approval requests, "
            : "Block approval requests, ") + name);
    }
    /**
     * Toggle one user's approval-request block in place (same
     * pattern as the chat mute button): label shows the action for
     * the current state, and after tapping it repaints from the
     * server's approvalBlocked answer and announces the result.
     */
    private static void addApprovalBlockButton(final MainActivity act,
            final Ui.Screen screen, final String userId,
            final String name, boolean initialBlocked) {
        final boolean[] blocked = {initialBlocked};
        final Button[] btn = new Button[1];
        btn[0] = screen.button("", new Ui.Action() {
            public void run() {
                btn[0].setEnabled(false);
                ApiClient.post(act, "/api/admin/users/"
                        + ApiClient.enc(userId) + "/approval-block",
                    ApiClient.body("blocked",
                        Boolean.valueOf(!blocked[0])),
                    new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            blocked[0] = data.has("approvalBlocked")
                                ? ApiClient.b(data, "approvalBlocked")
                                : !blocked[0];
                            paintApprovalBlock(btn[0], blocked[0], name);
                            btn[0].setEnabled(true);
                            String msg = ApiClient.s(data, "message");
                            screen.ok(msg.isEmpty()
                                ? btn[0].getText().toString() : msg);
                        }
                        public void onError(ApiClient.ApiException e) {
                            btn[0].setEnabled(true);
                            if (!handle401(act, e)) {
                                screen.err(e.getMessage());
                            }
                        }
                    });
            }
        });
        paintApprovalBlock(btn[0], blocked[0], name);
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
            ApiClient.s(v, "region"),
            countryNameForCode(ApiClient.s(v, "country")));
        List<String[]> rows = new ArrayList<String[]>();
        if (!ApiClient.s(v, "userId").isEmpty()) {
            addRow(rows, "Visitor", firstNonEmpty(ApiClient.s(v, "name"),
                ApiClient.s(v, "email"), "Account holder"));
            addRow(rows, "Visitor type", "Account holder");
            // Country always for account holders too (this branch
            // previously showed no location at all).
            String[] country = countryRow(v, "",
                ApiClient.s(v, "country"), "");
            addRow(rows, country[0], country[1]);
            addRow(rows, "Visit time", ApiClient.fmtDate(ApiClient.s(v, "visitedAt")));
            String presence = Presence.label(v);
            if (!presence.isEmpty()) {
                addRow(rows, "Presence", presence);
            }
            addRow(rows, "Status", ApiClient.s(v, "userStatus"));
            addRow(rows, "Registered",
                ApiClient.fmtDate(ApiClient.s(v, "registeredAt")));
            addRow(rows, "Email", ApiClient.s(v, "email"));
        } else {
            addRow(rows, "Visitor", "Guest, no account");
            String[] country = countryRow(v, "",
                ApiClient.s(v, "country"), "");
            addRow(rows, country[0], country[1]);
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
                ApiClient.s(v, "email"), "Account holder"))
                .append(Presence.suffix(v))
                .append(", account holder");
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
                countryNameForCode(ApiClient.s(v, "country")));
            if (!loc.isEmpty()) sb.append(". Approximate location: ").append(loc);
        }
        // Country in the list row itself, account holder and guest.
        sb.append(". ").append(countryLine(v, "",
            ApiClient.s(v, "country"), ""));
        return sb.toString();
    }

    public static Ui.Screen visits(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "Recent visits");
        final int[] page = {1};
        final int[] totalPages = {1};
        final int[] total = {0};
        final String[] search = {""};
        final List<JSONObject> visits = new ArrayList<JSONObject>();
        final Ui.Action[] loadRef = new Ui.Action[1];
        final EditText[] searchRef = new EditText[1];
        searchRef[0] = screen.searchRow("Search",
            "Exact search only, in all fields. For example, a "
                + "name, Guest, a city, or a country such as "
                + "Pakistan.",
            new Ui.Action() {
                public void run() {
                    search[0] = searchRef[0].getText().toString()
                        .trim();
                    page[0] = 1;
                    if (loadRef[0] != null) loadRef[0].run();
                }
            },
            new Ui.Action() {
                public void run() {
                    search[0] = "";
                    page[0] = 1;
                    if (loadRef[0] != null) loadRef[0].run();
                }
            });
        final EditText searchInput = searchRef[0];
        final android.widget.LinearLayout listBox =
            new android.widget.LinearLayout(act);
        listBox.setOrientation(android.widget.LinearLayout.VERTICAL);
        final android.widget.TextView pageLine = Ui.lineText(act, "");
        final Ui.Action load = new Ui.Action() {
            public void run() {
                String path = "/api/admin/visits?page=" + page[0]
                    + (search[0].isEmpty() ? ""
                        : "&search=" + ApiClient.enc(search[0]));
                screen.info("Loading. Please wait.");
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
        loadRef[0] = load;
        screen.add(listBox, 6);
        listBox.addView(Ui.loadingText(act));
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
        screen.loading();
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
    /** "Chat, 2 unread messages, 1 message report" (either part). */
    private static String chatCountLabel(String base, int unread,
                                         int reports) {
        String label = base;
        if (unread > 0) {
            label += ", " + unread + (unread == 1
                ? " unread message" : " unread messages");
        }
        if (reports > 0) {
            label += ", " + reports + (reports == 1
                ? " message report" : " message reports");
        }
        return label;
    }

    /** Online members from BCW Admin (owner order 2026-12-22):
     *  profiles clickable here only. */
    public static Ui.Screen onlineMembersAdmin(
            final MainActivity act) {
        final Ui.Screen screen =
            new Ui.Screen(act, "Online members");
        screen.hint("Members online in BCW Tools Pro right now. "
            + "Tap a name to open their profile.");
        final android.widget.LinearLayout body =
            new android.widget.LinearLayout(act);
        body.setOrientation(android.widget.LinearLayout.VERTICAL);
        screen.add(body);
        body.addView(Ui.loadingText(act));
        screen.placeStatus();
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        ApiClient.get(act, "/api/admin/users/online", true,
                new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                if (!act.isCurrent(screen)) return;
                body.removeAllViews();
                JSONArray members = ApiClient.arr(data, "members");
                if (members.length() == 0) {
                    body.addView(Ui.lineText(act,
                        "No members online right now."));
                    return;
                }
                for (int i = 0; i < members.length(); i++) {
                    final JSONObject m = members.optJSONObject(i);
                    if (m == null) continue;
                    String label = ApiClient.s(m, "name")
                        + ApiClient.tagSuffix(m)
                        + Presence.suffix(m);
                    addButton(act, body, label, new Ui.Action() {
                        public void run() {
                            act.navShow(new Ui.Factory() {
                                public Ui.Screen create() {
                                    return userDetail(act, m, null);
                                }
                            });
                        }
                    });
                }
                screen.announce(members.length()
                    + (members.length() == 1
                        ? " member online." : " members online."));
            }
            public void onError(ApiClient.ApiException e) {
                if (!act.isCurrent(screen)) return;
                body.removeAllViews();
                if (!handle401(act, e)) screen.err(e.getMessage());
            }
        });
        return screen;
    }

    public static Ui.Screen chatHub(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "Chat");
        // Chat -> More options (owner order 2026-12-25):
        // Clear all personal messages lives here (and in
        // Admin team messages More options). No personal
        // Message button, compose or inbox in Admin: the
        // Owner's personal chats live in the public app.
        if (ApiClient.can(act, "personalClearAll")) {
            Button moreBtn = Ui.barButton(act, "More options",
                new Ui.Action() {
                public void run() {
                    ChatOptions.show(act, "More options",
                        new String[]{
                            "Clear all personal messages"},
                        new Ui.Action[]{
                            new Ui.Action() {
                            public void run() {
                                act.navShow(new Ui.Factory() {
                                    public Ui.Screen create() {
                                        return
                                          clearPersonalScreen(act);
                                    }
                                });
                            }},
                        });
                }
            });
            moreBtn.setContentDescription("More options");
            screen.setHeaderRight(moreBtn);
        }
        final Button[] threadsBtnRef = new Button[1];
        if (ApiClient.can(act, "chatReply")) {
        threadsBtnRef[0] = screen.button(
            "Admin team messages, member messages to the Admin team",
            new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() { return chatThreads(act); }
                    });
                }
            });
        }
        // Unread label repainted at zero too, and refreshed on
        // return: reading/replying clears it here at once,
        // never leaving the old count spoken on the way back
        // (owner fault 2026-12-29).
        final Runnable refreshThreadsCount = new Runnable() {
            public void run() {
                if (threadsBtnRef[0] == null) return;
                ApiClient.get(act, "/api/admin/chat/threads",
                    true, new ApiClient.Callback() {
                    public void onOk(JSONObject data) {
                        int reports = ApiClient.i(data,
                            "unreadReports");
                        int n = data.has("unreadChatMessages")
                            ? ApiClient.i(data,
                                "unreadChatMessages")
                            : ApiClient.i(data, "unreadTotal");
                        if (act.isCurrent(screen)) {
                            threadsBtnRef[0].setText(
                                chatCountLabel(
                                    "Admin team messages, member "
                                        + "messages to the Admin "
                                        + "team", n, reports));
                        }
                    }
                    public void onError(
                            ApiClient.ApiException e) {
                        /* plain label offline */
                    }
                });
            }
        };
        refreshThreadsCount.run();
        screen.onResume = new Runnable() {
            public void run() { refreshThreadsCount.run(); }
        };
        if (ApiClient.can(act, "reportsModeration")
                || ApiClient.can(act, "personalReports")
                || ApiClient.can(act, "voiceRoomModeration")) {
        screen.button("Reports received, view reports", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() { return reports(act); }
                });
            }
        });
        }
        if (ApiClient.can(act, "chatModeration")) {
        screen.button("Public chat, public messages", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() { return publicChatModeration(act); }
                });
            }
        });
        }
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }


    /** "2.3 MB" / "450 KB" / "12 bytes" for storage lines. */
    private static String bytesText(long bytes) {
        if (bytes >= 1024L * 1024L * 1024L) {
            return String.format(java.util.Locale.ENGLISH,
                "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0));
        }
        if (bytes >= 1024L * 1024L) {
            return String.format(java.util.Locale.ENGLISH,
                "%.1f MB", bytes / (1024.0 * 1024.0));
        }
        if (bytes >= 1024L) {
            return Math.max(1, bytes / 1024L) + " KB";
        }
        return bytes + (bytes == 1 ? " byte" : " bytes");
    }

    private static String percentText(long used, long limit) {
        if (limit <= 0) return "";
        double pct = used * 100.0 / limit;
        return String.format(java.util.Locale.ENGLISH,
            "%.1f percent", pct);
    }

    /**
     * Clear all personal messages (owner order 2026-12-25):
     * storage counts first, clear warning, strong double
     * confirmation. Right personalClearAll (default Off,
     * Owner always, only Owner grants it); the server
     * enforces the same right and requires confirm:true.
     * Friends and empty inbox names stay; submitted
     * reports stay. There is deliberately no Message
     * button, compose box or personal inbox in Admin.
     */
    public static Ui.Screen clearPersonalScreen(
            final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act,
            "Clear all personal messages");
        screen.hint("Personal message storage counts are "
            + "below. Clearing deletes every personal "
            + "message, voice note and file for everyone, "
            + "from the server and from hosting. Friends "
            + "and empty inbox names stay. Submitted "
            + "reports stay.");
        final android.widget.LinearLayout body =
            new android.widget.LinearLayout(act);
        body.setOrientation(
            android.widget.LinearLayout.VERTICAL);
        screen.add(body);
        body.addView(Ui.loadingText(act));
        screen.placeStatus();
        final Button[] clearBtn = new Button[1];
        clearBtn[0] = screen.button(
            "Clear all personal messages", new Ui.Action() {
            public void run() {
                ChatOptions.confirmTwice(act,
                    "Clear all personal messages?",
                    "Every personal message, voice note and "
                        + "file will be deleted for "
                        + "everyone. Voice notes and files "
                        + "that members have not downloaded "
                        + "yet will be gone and cannot be "
                        + "recovered. Friends and empty "
                        + "inbox names will stay, and "
                        + "submitted reports will stay. "
                        + "This cannot be undone.",
                    "Clear all personal messages",
                    new Ui.Action() {
                    public void run() {
                        clearBtn[0].setEnabled(false);
                        screen.info("Clearing, please wait.");
                        ApiClient.post(act,
                            "/api/admin/personal/clear-all",
                            ApiClient.body("confirm", true),
                            new ApiClient.Callback() {
                            public void onOk(JSONObject data) {
                                clearBtn[0].setEnabled(true);
                                String msg = ApiClient.s(data,
                                    "message");
                                screen.ok(msg.isEmpty()
                                    ? "All personal messages "
                                        + "cleared."
                                    : msg);
                                act.replaceCurrent(
                                    clearPersonalScreen(act));
                                act.announceCurrent(
                                    msg.isEmpty()
                                        ? "All personal "
                                            + "messages cleared."
                                        : msg);
                            }
                            public void onError(
                                    ApiClient.ApiException e) {
                                clearBtn[0].setEnabled(true);
                                if (!handle401(act, e)) {
                                    screen.err(
                                        e.getMessage());
                                }
                            }
                        });
                    }
                });
            }
        });
        ApiClient.get(act, "/api/admin/personal/storage", true,
            new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                if (!act.isCurrent(screen)) return;
                body.removeAllViews();
                JSONObject storage = ApiClient.obj(data,
                    "storage");
                JSONObject personal = ApiClient.obj(storage,
                    "personal");
                long bulkLimit = storage.optLong(
                    "bulkLimitBytesApprox", 0);
                long dbLimit = storage.optLong(
                    "databaseLimitBytesApprox", 0);
                long bulkUsed = personal.optLong(
                    "bulkBytesApprox", 0);
                body.addView(Ui.lineText(act,
                    "Personal messages, total "
                        + personal.optLong("messages", 0)
                        + ", in total "
                        + personal.optLong(
                            "conversationsWithMessages", 0)
                        + " conversations with messages"));
                body.addView(Ui.lineText(act,
                    "Voice notes, total "
                        + personal.optLong("voiceNotes", 0)
                        + ", " + bytesText(personal.optLong(
                            "voiceBytes", 0))));
                body.addView(Ui.lineText(act,
                    "Files, total "
                        + personal.optLong("files", 0)
                        + ", " + bytesText(personal.optLong(
                            "fileBytes", 0))));
                body.addView(Ui.lineText(act,
                    "Bulk storage used by personal messages, "
                        + "about " + bytesText(bulkUsed)
                        + (bulkLimit > 0
                            ? " of about "
                                + bytesText(bulkLimit)
                                + ", " + percentText(
                                    bulkUsed, bulkLimit)
                            : "")
                        + (ApiClient.b(storage,
                                "bulkStorageConfigured")
                            ? ""
                            : ". Bulk storage is not "
                                + "connected yet")));
                body.addView(Ui.lineText(act,
                    "Personal text still in the small "
                        + "database, total "
                        + personal.optLong(
                            "textInDatabaseChars", 0)
                        + " characters"
                        + (dbLimit > 0
                            ? ". Small database size is "
                                + "about "
                                + bytesText(dbLimit)
                            : "")));
                body.addView(Ui.lineText(act,
                    "Kept after clearing: total "
                        + personal.optLong(
                            "acceptedFriendships", 0)
                        + " friendships and total "
                        + personal.optLong(
                            "conversationsKept", 0)
                        + " inbox names"));
                body.addView(Ui.lineText(act,
                    "Warning: voice notes and files that "
                        + "members have not downloaded yet "
                        + "will be gone and cannot be "
                        + "recovered."));
            }
            public void onError(ApiClient.ApiException e) {
                if (!act.isCurrent(screen)) return;
                body.removeAllViews();
                if (!handle401(act, e)) {
                    screen.err("Storage counts could not "
                        + "load. " + e.getMessage());
                }
            }
        });
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }

    /** Reports hub: Personal / Public / Voice Room / All
     *  categories together (owner orders 2026-12-24).
     *  Actions follow Rights; dangerous ones confirm first.
     *  Resolved/dismissed reports stay until the Owner
     *  deletes them (long-press one, or clear all resolved);
     *  admins can view/resolve/act but never delete/clear. */
    public static Ui.Screen reports(final MainActivity act) {
        return reportsCategory(act, "all");
    }

    private static Ui.Screen reportsCategory(
            final MainActivity act, final String category) {
        final Ui.Screen screen = new Ui.Screen(act,
            "Reports received, view reports");
        screen.hint("These are reports members have sent, for "
            + "viewing. This is not for making a report. "
            + "Choose a category: All, Personal message, "
            + "Public message or Live Voice Room. Personal "
            + "message reports are Owner and personal-reports "
            + "right holders only. Tap a report for detail "
            + "and actions. Resolved reports are kept until "
            + "the Owner deletes them.");
        String[][] cats = {
            {"all", "All reports"},
            {"personal", "Personal message reports"},
            {"message", "Public message reports"},
            {"voice-room", "Live Voice Room reports"},
        };
        for (final String[] c : cats) {
            screen.button(c[1]
                + (c[0].equals(category) ? ", selected" : ""),
                new Ui.Action() {
                    public void run() {
                        act.replaceCurrent(
                            reportsCategory(act, c[0]));
                    }
                });
        }
        final android.widget.LinearLayout box =
            new android.widget.LinearLayout(act);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        screen.add(box);
        box.addView(Ui.loadingText(act));
        screen.placeStatus();
        final boolean owner = ApiClient.isOwner(act);
        if (owner) {
            screen.button("Clear all resolved reports from "
                + "hosting, Owner only", new Ui.Action() {
                public void run() {
                    Ui.confirm(act,
                        "Clear all resolved and dismissed "
                        + "reports from hosting? Open reports "
                        + "stay. This cannot be undone.",
                        new Ui.Action() {
                            public void run() {
                                reportAct(act, screen,
                                    "/api/admin/reports"
                                    + "/clear-resolved");
                            }
                        });
                }
            });
        }
        screen.button("Refresh reports", new Ui.Action() {
            public void run() {
                act.replaceCurrent(reportsCategory(act, category));
            }
        });
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        ApiClient.get(act, "/api/admin/reports", true,
            new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    if (!act.isCurrent(screen)) return;
                    box.removeAllViews();
                    JSONArray arr = ApiClient.arr(data, "reports");
                    int shown = 0;
                    for (int i = 0; i < arr.length(); i++) {
                        final JSONObject r = arr.optJSONObject(i);
                        if (r == null) continue;
                        String rawType = ApiClient.s(r, "type");
                        if (!"all".equals(category)
                                && !category.equals(rawType)) {
                            continue;
                        }
                        shown++;
                        String type = "voice-room".equals(rawType)
                            ? "Live Voice Room report"
                            : "personal".equals(rawType)
                                ? "Personal message report"
                                : "Public message report";
                        String label = type + " from "
                            + ApiClient.s(r, "reporterName")
                            + " about "
                            + ApiClient.s(r, "targetName")
                            + ", status "
                            + ApiClient.s(r, "status") + ", "
                            + ApiClient.fmtDate(
                                ApiClient.s(r, "createdAt"))
                            + (owner
                                ? ". Long press to delete this "
                                  + "report" : "");
                        Button b = addButton(act, box, label,
                            new Ui.Action() {
                            public void run() {
                                act.navShow(new Ui.Factory() {
                                    public Ui.Screen create() {
                                        return reportDetail(act, r);
                                    }
                                });
                            }
                        });
                        if (owner) {
                            b.setOnLongClickListener(
                                new android.view.View
                                    .OnLongClickListener() {
                                public boolean onLongClick(
                                        android.view.View v) {
                                    Ui.confirm(act,
                                        "Delete this report "
                                        + "from hosting? This "
                                        + "cannot be undone.",
                                        new Ui.Action() {
                                        public void run() {
                                            reportAct(act, screen,
                                                "/api/admin/reports/"
                                                + ApiClient.enc(
                                                    ApiClient.s(r,
                                                        "type"))
                                                + "/" + ApiClient.enc(
                                                    ApiClient.s(r,
                                                        "id"))
                                                + "/delete");
                                        }
                                    });
                                    return true;
                                }
                            });
                        }
                    }
                    if (shown == 0) {
                        addLine(act, box,
                            "No reports in this category.");
                    }
                    screen.announce("Reports received. " + shown
                        + " reports shown, "
                        + data.optInt("open", 0) + " open.");
                }
                public void onError(ApiClient.ApiException e) {
                    if (!act.isCurrent(screen)) return;
                    if (!handle401(act, e)) {
                        screen.err(e.getMessage());
                    }
                }
            });
        return screen;
    }

    private static Ui.Screen reportDetail(final MainActivity act,
                                          final JSONObject r) {
        final Ui.Screen screen = new Ui.Screen(act, "Report");
        String type = ApiClient.s(r, "type");
        String targetName = ApiClient.s(r, "targetName");
        screen.line(("voice-room".equals(type)
            ? "Live Voice Room report"
            : "personal".equals(type)
                ? "Personal message report"
                : "Public message report")
            + " from " + ApiClient.s(r, "reporterName")
            + " about " + targetName);
        screen.line("Status: " + ApiClient.s(r, "status"));
        screen.line("Sent: " + ApiClient.fmtDate(
            ApiClient.s(r, "createdAt")));
        int previous = r.optInt("previousReports", 0);
        screen.line("Previous reports about "
            + (targetName.isEmpty() ? "this member" : targetName)
            + ": " + previous);
        String detail = ApiClient.s(r, "detail");
        if (!detail.isEmpty()) screen.line(detail);
        String snapshot = ApiClient.s(r, "snapshotBody");
        if (!snapshot.isEmpty()) {
            screen.line("Reported message was: " + snapshot);
        }
        // Reported content itself, ready in this small Admin
        // environment: voice plays here, files open here or
        // with an Open-with chooser for documents/images.
        // Always auto-downloads in Admin reports.
        String reportedKind = ApiClient.s(r, "reportedKind");
        final String mediaPath = "/api/admin/reports/"
            + ApiClient.enc(type) + "/"
            + ApiClient.enc(ApiClient.s(r, "id")) + "/media";
        if ("voice".equals(reportedKind)) {
            android.widget.LinearLayout block =
                new android.widget.LinearLayout(act);
            block.setOrientation(
                android.widget.LinearLayout.VERTICAL);
            screen.add(block);
            String reportLabel =
                "Reported voice message from " + targetName;
            android.widget.TextView reportLine =
                Ui.lineText(act, reportLabel);
            block.addView(reportLine,
                Ui.matchWrapParams(act, 10));
            VoiceNote.addMessageButtons(act, screen, block,
                "reported voice message from " + targetName,
                mediaPath,
                r.optLong("audioDurationMs",
                    r.optLong("durationMs", 0)),
                r.optLong("audioSizeBytes",
                    r.optLong("sizeBytes",
                        r.optLong("reportedSizeBytes", 0))),
                reportLine, reportLabel, null);
        } else if ("attach".equals(reportedKind)) {
            try {
                JSONObject fake = new JSONObject();
                JSONObject att = new JSONObject();
                att.put("name",
                    ApiClient.s(r, "reportedName"));
                att.put("kind", "document");
                fake.put("attachment", att);
                android.widget.LinearLayout block =
                    new android.widget.LinearLayout(act);
                block.setOrientation(
                    android.widget.LinearLayout.VERTICAL);
                screen.add(block);
                Attachments.addOpenButton(act, screen, block,
                    fake, mediaPath);
            } catch (Exception ignored) {}
        }
        String resolvedBy = ApiClient.s(r, "resolvedBy");
        if (!resolvedBy.isEmpty()) {
            screen.line("Resolved or closed by: " + resolvedBy
                + (ApiClient.s(r, "resolvedAt").isEmpty() ? ""
                    : ", " + ApiClient.fmtDate(
                        ApiClient.s(r, "resolvedAt"))));
        }
        String log = ApiClient.s(r, "actionLog");
        if (!log.isEmpty() && !"[]".equals(log)) {
            try {
                JSONArray entries = new JSONArray(log);
                for (int i = 0; i < entries.length(); i++) {
                    JSONObject e = entries.optJSONObject(i);
                    if (e == null) continue;
                    screen.line("Action: "
                        + ApiClient.s(e, "action") + " by "
                        + ApiClient.s(e, "by") + ", "
                        + ApiClient.fmtDate(
                            ApiClient.s(e, "at"))
                        + (e.optInt("days", 0) > 0
                            ? ", " + e.optInt("days", 0)
                                + " day(s)" : ""));
                }
            } catch (Exception ignored) {}
        }
        final String targetId = ApiClient.s(r, "targetId");
        if (!targetId.isEmpty()) {
            screen.button("View profile of " + targetName,
                new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return PublicScreens.memberProfile(
                                    act, targetId, targetName);
                            }
                        });
                    }
                });
        }
        final String path = "/api/admin/reports/"
            + ApiClient.enc(type) + "/"
            + ApiClient.enc(ApiClient.s(r, "id"));
        String status = ApiClient.s(r, "status");
        boolean closed = "resolved".equals(status)
            || "dismissed".equals(status);
        if (!closed) {
            screen.button("Mark seen, tell reporter",
                new Ui.Action() {
                    public void run() {
                        reportAct(act, screen, path + "/seen");
                    }
                });
            screen.button("Mark resolved, tell reporter",
                new Ui.Action() {
                    public void run() {
                        reportAct(act, screen, path + "/resolve");
                    }
                });
            screen.button("Dismiss report, tell reporter",
                new Ui.Action() {
                    public void run() {
                        Ui.confirm(act,
                            "Dismiss this report without "
                            + "action? The reporter is told it "
                            + "was checked and closed.",
                            new Ui.Action() {
                                public void run() {
                                    reportAct(act, screen,
                                        path + "/dismiss");
                                }
                            });
                    }
                });
        }
        // Moderation actions; the server enforces Rights and
        // answers plainly when a right is missing.
        if (!targetId.isEmpty()) {
            screen.button("Warn " + targetName, new Ui.Action() {
                public void run() {
                    Ui.confirm(act,
                        "Send a warning to " + targetName
                        + " in Message Admin team?",
                        new Ui.Action() {
                            public void run() {
                                reportAct(act, screen,
                                    path + "/warn");
                            }
                        });
                }
            });
            if (!"voice-room".equals(type)) {
                screen.button("Delete the reported message",
                    new Ui.Action() {
                    public void run() {
                        Ui.confirm(act,
                            "Delete the reported message for "
                            + "everyone? This cannot be undone.",
                            new Ui.Action() {
                                public void run() {
                                    reportAct(act, screen,
                                        path + "/delete-message");
                                }
                            });
                    }
                });
            }
            final int[] periods = {1, 7, 30};
            for (final int days : periods) {
                screen.button("Mute " + targetName
                    + " in public chat for " + days + " day(s)",
                    new Ui.Action() {
                    public void run() {
                        Ui.confirm(act,
                            "Mute " + targetName + " in public "
                            + "chat for " + days + " day(s)?",
                            new Ui.Action() {
                                public void run() {
                                    reportActDays(act, screen,
                                        path + "/mute", days);
                                }
                            });
                    }
                });
            }
            for (final int days : periods) {
                screen.button("Suspend " + targetName
                    + " for " + days + " day(s)",
                    new Ui.Action() {
                    public void run() {
                        Ui.confirm(act,
                            "Suspend " + targetName + " for "
                            + days + " day(s)? They cannot "
                            + "use the app until it ends.",
                            new Ui.Action() {
                                public void run() {
                                    reportActDays(act, screen,
                                        path + "/suspend", days);
                                }
                            });
                    }
                });
            }
            screen.button("Ban " + targetName
                + ", remove from BCW", new Ui.Action() {
                public void run() {
                    Ui.confirm(act,
                        "Ban " + targetName + "? They cannot "
                        + "use the app until the Owner "
                        + "unblocks them.",
                        new Ui.Action() {
                            public void run() {
                                reportAct(act, screen,
                                    path + "/ban");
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

    private static void reportAct(final MainActivity act,
                                  final Ui.Screen screen,
                                  String path) {
        reportActDays(act, screen, path, 0);
    }

    private static void reportActDays(final MainActivity act,
                                  final Ui.Screen screen,
                                  String path, int days) {
        screen.info("Please wait.");
        JSONObject body = new JSONObject();
        if (days > 0) {
            try { body.put("days", days); }
            catch (Exception ignored) {}
        }
        ApiClient.post(act, path, body,
            new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    if (!act.isCurrent(screen)) return;
                    screen.info(ApiClient.s(data, "message"));
                    act.announceCurrent(ApiClient.s(data, "message"));
                    act.replaceCurrent(reports(act));
                }
                public void onError(ApiClient.ApiException e) {
                    if (!act.isCurrent(screen)) return;
                    if (!handle401(act, e)) {
                        screen.err(e.getMessage());
                    }
                }
            });
    }

    /** Tell the server how far this admin has read, so
     *  unread state agrees between BCW Admin and the
     *  public app (owner order 2026-12-22). Fire and
     *  forget: no announcement, no retry. */
    private static void postAdminSeen(MainActivity act,
            JSONObject body, long seq) {
        if (seq <= 0 || ApiClient.token(act).isEmpty()) return;
        ApiClient.post(act, "/api/admin/chat/seen", body,
            new ApiClient.Callback() {
                public void onOk(JSONObject data) {}
                public void onError(ApiClient.ApiException e) {}
            });
    }

    public static Ui.Screen chatThreads(final MainActivity act) {
        BcwNotifications.clearForSection(act, "chat", "");
        final Ui.Screen screen = new Ui.Screen(act, "Admin team messages");
        // Fixed Back top-left and More options top-right (owner
        // order 2026-12-22): Clear chats keeps the inbox name
        // list, Delete chats removes chats with messages from
        // hosting permanently. Server enforces the rights;
        // buttons are only shown to holders (Owner always).
        final android.widget.LinearLayout[] listBoxRef =
            new android.widget.LinearLayout[1];
        final boolean[][] stoppedRef = new boolean[1][];
        Button moreBtn = Ui.barButton(act, "More options",
            new Ui.Action() {
                public void run() {
                    java.util.ArrayList<String> labels =
                        new java.util.ArrayList<String>();
                    java.util.ArrayList<Ui.Action> actions =
                        new java.util.ArrayList<Ui.Action>();
                    if (ApiClient.can(act, "chatModeration")) {
                        labels.add("Clear chats");
                        actions.add(new Ui.Action() {
                            public void run() {
                                ChatOptions.confirmTwice(act,
                                    "Clear chats?",
                                    "All messages inside every "
                                        + "inbox will be deleted, "
                                        + "including voice notes "
                                        + "and files. The inbox "
                                        + "name list will stay.",
                                    "Clear chats",
                                    new Ui.Action() {
                                        public void run() {
                                            bulkThreads(act, screen,
                                                "/api/admin/chat/"
                                                    + "threads-clear-all",
                                                listBoxRef[0],
                                                stoppedRef[0]);
                                        }
                                    });
                            }
                        });
                    }
                    if (ApiClient.can(act, "chatDeleteAll")) {
                        labels.add("Delete chats");
                        actions.add(new Ui.Action() {
                            public void run() {
                                ChatOptions.confirmTwice(act,
                                    "Delete chats permanently?",
                                    "Every chat will be deleted "
                                        + "with its messages, voice "
                                        + "notes and files, also "
                                        + "from hosting, so storage "
                                        + "does not fill. The inbox "
                                        + "list will become empty. "
                                        + "This cannot be undone.",
                                    "Delete chats permanently",
                                    new Ui.Action() {
                                        public void run() {
                                            bulkThreads(act, screen,
                                                "/api/admin/chat/"
                                                    + "threads-delete-all",
                                                listBoxRef[0],
                                                stoppedRef[0]);
                                        }
                                    });
                            }
                        });
                    }
                    if (ApiClient.can(act,
                            "personalClearAll")) {
                        labels.add(
                            "Clear all personal messages");
                        actions.add(new Ui.Action() {
                            public void run() {
                                act.navShow(new Ui.Factory() {
                                    public Ui.Screen create() {
                                        return
                                          clearPersonalScreen(act);
                                    }
                                });
                            }
                        });
                    }
                    if (labels.isEmpty()) {
                        screen.err("No options here for your "
                            + "rights. Ask the Owner.");
                        return;
                    }
                    ChatOptions.show(act, "More options",
                        labels.toArray(new String[0]),
                        actions.toArray(new Ui.Action[0]));
                }
            });
        moreBtn.setContentDescription("More options");
        screen.setHeaderRight(moreBtn);
        // ONE combined feed (owner order 2026-12-22): all
        // members' messages to the Admin team in order, like
        // Public Chat. Writing box restored (owner order
        // 2026-12-24): direct send from the box goes to ALL
        // approved users; long press a member's message and
        // choose Reply to answer only that member's private
        // thread, with the quoted message shown.
        screen.hint("All members' messages to the Admin team in "
            + "one list, newest at the bottom. The writing box "
            + "at the bottom sends to all users. Long press a "
            + "member's message and choose Reply to answer "
            + "only that member. More options at the top "
            + "right holds Clear chats, Delete chats and, "
            + "with its right, Clear all personal "
            + "messages.");
        final Button[] olderBtn = new Button[1];
        olderBtn[0] = screen.button("Load older messages",
            new Ui.Action() {
                public void run() { loadOlderFeed(act, screen); }
            });
        olderBtn[0].setVisibility(View.GONE);
        final android.widget.TextView anchor = Ui.lineText(act, "");
        anchor.setVisibility(View.GONE);
        screen.add(anchor);
        screen.placeStatus();
        ThreadState state = new ThreadState();
        state.anchor = anchor;
        state.olderBtn = olderBtn[0];
        threadState.put(screen, state);
        listBoxRef[0] = null;
        stoppedRef[0] = null;
        screen.info("Loading. Please wait.");
        ApiClient.get(act, "/api/admin/chat/feed", true,
                new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                if (!act.isCurrent(screen)) return;
                appendFeed(act, screen, anchor,
                    ApiClient.arr(data, "messages"), false);
                java.util.List<View> pendingItems =
                    Attachments.renderPending(act, screen,
                        anchor, null,
                        new String[]{
                            "/api/admin/chat/feed/send",
                            "/api/admin/chat/feed/attach",
                            "/api/admin/chat/feed/voice"},
                        pendingAppender(new MessageAppender() {
                            public void append(
                                    JSONObject message) {
                                appendFeed(act, screen, anchor,
                                    single(message), false);
                            }
                        }));
                state.hasOlder = ApiClient.b(data, "hasOlder");
                olderBtn[0].setVisibility(state.hasOlder
                    ? View.VISIBLE : View.GONE);
                if (state.seen.isEmpty()
                        && pendingItems.isEmpty()) {
                    android.widget.TextView empty = Ui.lineText(act,
                        "No messages from members yet.");
                    state.emptyView = empty;
                    screen.insertAt(screen.root
                        .indexOfChild(anchor), empty);
                }
                screen.info("");
                // Open at first unread, else latest at bottom.
                View target = state.firstUnreadView != null
                    ? state.firstUnreadView
                    : state.messageViews.isEmpty() ? null
                        : state.messageViews.get(
                            state.messageViews.size() - 1);
                if (target != null) {
                    if (state.firstUnreadView == null) {
                        act.scrollToBottom();
                    }
                    PublicScreens.focusChatTarget(act, screen,
                        PublicScreens.firstMessageStop(target));
                }
            }
            public void onError(ApiClient.ApiException e) {
                if (!act.isCurrent(screen)) return;
                if (!handle401(act, e)) screen.err(e.getMessage());
            }
        });
        final Runnable fetchNewFeed = new Runnable() {
            public void run() {
                if (state.stopped || state.lastSeq <= 0
                        || !act.isCurrent(screen)) return;
                ApiClient.get(act, "/api/admin/chat/feed?after="
                        + state.lastSeq, true,
                        new ApiClient.Callback() {
                    public void onOk(JSONObject data) {
                        if (state.stopped
                                || !act.isCurrent(screen)) return;
                        appendFeed(act, screen, anchor,
                            ApiClient.arr(data, "messages"),
                            true);
                    }
                    public void onError(
                            ApiClient.ApiException e) {
                        /* silent retry */
                    }
                });
            }
        };
        final Handler handler = new Handler(Looper.getMainLooper());
        final Runnable[] poll = new Runnable[1];
        poll[0] = new Runnable() {
            public void run() {
                if (state.stopped) return;
                fetchNewFeed.run();
                handler.postDelayed(poll[0],
                    PushClient.chatPollIntervalMs(act, 10000));
            }
        };
        handler.postDelayed(poll[0],
            PushClient.chatPollIntervalMs(act, 10000));
        screen.onHide = new Runnable() {
            public void run() {
                state.stopped = true;
                handler.removeCallbacks(poll[0]);
            }
        };
        screen.onResume = new Runnable() {
            public void run() {
                state.stopped = false;
                Attachments.flushPending(act);
                handler.removeCallbacks(poll[0]);
                handler.postDelayed(poll[0],
                    PushClient.chatPollIntervalMs(act, 10000));
                // Catch up at once on return (reading these
                // also marks them read on the server).
                fetchNewFeed.run();
            }
        };
        // Writing box only with the Send to all users right
        // (Owner always; default Off for admins, owner order
        // 2026-12-24). Same environment as online chat:
        // Attach at the left, box in the middle, Voice/Send
        // at the right, fixed at the bottom. Direct send
        // goes to all approved users; long-press Reply goes
        // only to that member. Server validates the right.
        if (ApiClient.can(act, "chatBroadcast")) {
            final EditText compose = Ui.makeField(act,
                "Message to all users", Ui.INPUT_MULTILINE);
            compose.setHint("Write message to all users, or "
                + "Add caption then Attach");
            compose.setMinLines(1);
            compose.setMaxLines(4);
            final VoiceNote[] voiceHolder = new VoiceNote[1];
            final Button[] sendBtn = new Button[1];
            final Runnable[] refreshBtn = new Runnable[1];
            refreshBtn[0] = new Runnable() {
                public void run() {
                    if (voiceHolder[0] != null
                            && voiceHolder[0]
                                .isHoldRecording()) {
                        return;
                    }
                    String label = "Send to all users";
                    if (voiceHolder[0] != null
                            && compose.getText().toString()
                                .trim().isEmpty()) {
                        label = voiceHolder[0].composeBusy()
                            ? "Send" : VoiceNote.VOICE_LABEL;
                    }
                    Ui.setBarLabel(sendBtn[0], label);
                }
            };
            compose.addTextChangedListener(
                new android.text.TextWatcher() {
                    public void beforeTextChanged(
                            CharSequence c, int a, int b,
                            int d) {}
                    public void onTextChanged(CharSequence c,
                            int a, int b, int d) {}
                    public void afterTextChanged(
                            android.text.Editable e) {
                        refreshBtn[0].run();
                    }
                });
            sendBtn[0] = Ui.barButton(act,
                    VoiceNote.VOICE_LABEL, new Ui.Action() {
                public void run() {
                    final String text = compose.getText()
                        .toString().trim();
                    if (text.isEmpty()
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
                    ChatOptions.confirmTwice(act,
                        "Send to all users?",
                        "This message will go to every "
                            + "approved user in their Message "
                            + "Admin team thread. To answer "
                            + "only one member, long press "
                            + "their message and choose Reply.",
                        "Send to all users",
                        new Ui.Action() {
                            public void run() {
                                compose.setText("");
                                compose.requestFocus();
                                // Box frees at once; the
                                // official message appears in
                                // this feed immediately and
                                // sends in queue order.
                                sendOptimisticOfficial(act,
                                    screen, anchor, text);
                            }
                        });
                }
            });
            android.widget.LinearLayout bar =
                new android.widget.LinearLayout(act);
            bar.setOrientation(
                android.widget.LinearLayout.VERTICAL);
            bar.setBackgroundColor(Ui.bgColor(act));
            android.widget.LinearLayout composeRow =
                Ui.barRow(act);
            if (Attachments.visible(act,
                    FeatureStates.CHAT_FILES_ADMINTEAM)) {
                Button attachBtn = Attachments.button(act,
                    screen, "/api/admin/chat/feed/attach",
                    FeatureStates.CHAT_FILES_ADMINTEAM,
                    new Attachments.CaptionSource() {
                        public String caption() {
                            String text = compose.getText()
                                .toString().trim();
                            compose.setText("");
                            return text;
                        }
                    },
                    sendingListener(act, screen, anchor,
                        new MessageAppender() {
                            public void append(
                                    JSONObject message) {
                                appendFeed(act, screen, anchor,
                                    single(message), false);
                                screen.announce(
                                    "Attachment sent to "
                                        + "all users.");
                            }
                        }));
                composeRow.addView(attachBtn,
                    Ui.barParams(act, 0.55f));
            }
            composeRow.addView(compose, Ui.barParams(act, 2f));
            composeRow.addView(sendBtn[0],
                Ui.barParams(act, 0.9f));
            bar.addView(composeRow);
            screen.bottomBar = bar;
            final VoiceNote voice = VoiceNote.addTo(act, screen,
                "/api/admin/chat/feed/voice",
                new VoiceNote.SentListener() {
                    public void onSending(long durationMs) {}
                    public void onSendFailed(String message) {
                        screen.err("Voice note not sent to "
                            + "all users. " + message);
                    }
                    public void onSent(JSONObject message) {
                        if (message != null
                                && message.length() > 0) {
                            appendFeed(act, screen, anchor,
                                single(message), false);
                        }
                        screen.announce(
                            "Voice note sent to all users.");
                        refreshBtn[0].run();
                    }
                });
            voiceHolder[0] = voice;
            voice.setComposeRefresh(refreshBtn[0]);
            voice.bindComposeButton(sendBtn[0]);
            voice.setOptimisticAnchor(anchor);
            refreshBtn[0].run();
        }
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }

    /**
     * Message info for an official (send-to-all) message:
     * sent to how many, read by whom, not read yet, and
     * played by for a voice note. Server: GET
     * /api/admin/chat/feed/{messageId}/info (a copy id or
     * the broadcast id; Send-to-all right only, no
     * email/WhatsApp in the response). Local details paint
     * first so the screen is never blank while loading.
     */
    public static Ui.Screen officialMessageInfo(
            final MainActivity act, final JSONObject m) {
        final Ui.Screen screen =
            new Ui.Screen(act, "Message info");
        final boolean voice = VoiceNote.isVoice(m);
        String body = ApiClient.s(m, "body");
        screen.line("Official message from BCW"
            + (voice ? ", voice message, "
                + VoiceNote.durationText(m.optLong(
                    "audioDurationMs",
                    m.optLong("durationMs", 0)))
                : "")
            + ", " + ApiClient.fmtDate(
                ApiClient.s(m, "createdAt"))
            + (body.trim().isEmpty() ? "" : ": " + body));
        final android.widget.LinearLayout bodyBox =
            new android.widget.LinearLayout(act);
        bodyBox.setOrientation(
            android.widget.LinearLayout.VERTICAL);
        screen.add(bodyBox);
        bodyBox.addView(Ui.loadingText(act));
        screen.placeStatus();
        String infoId = ApiClient.s(m, "broadcastId");
        if (infoId.isEmpty()) infoId = ApiClient.s(m, "id");
        ApiClient.get(act, "/api/admin/chat/feed/"
                + ApiClient.enc(infoId) + "/info", true,
            new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                if (!act.isCurrent(screen)) return;
                bodyBox.removeAllViews();
                bodyBox.addView(Ui.lineText(act,
                    "Sent by " + firstNonEmpty(
                        ApiClient.s(data, "senderLabel"),
                        "Admin team")
                    + " to total "
                    + ApiClient.i(data, "recipients")
                    + " users"));
                bodyBox.addView(Ui.lineText(act,
                    "Read by total "
                        + ApiClient.i(data, "readCount")
                        + ", not read yet total "
                        + ApiClient.i(data, "unreadCount")));
                if (voice || ApiClient.b(data, "isVoice")) {
                    bodyBox.addView(Ui.lineText(act,
                        "Played by total "
                            + ApiClient.i(data,
                                "playedCount")));
                    addInfoPeople(act, bodyBox, "Played by",
                        ApiClient.arr(data, "playedBy"),
                        "No one has played this voice note "
                            + "yet.");
                }
                addInfoPeople(act, bodyBox, "Read by",
                    ApiClient.arr(data, "readBy"),
                    "No one has read this message yet.");
                addInfoPeople(act, bodyBox, "Not read yet",
                    ApiClient.arr(data, "unreadMembers"),
                    "Everyone has read this message.");
            }
            public void onError(ApiClient.ApiException e) {
                if (!act.isCurrent(screen)) return;
                bodyBox.removeAllViews();
                if (!handle401(act, e)) {
                    screen.err(e.status == 0
                        ? "Message info needs internet. "
                            + "You are offline now."
                        : e.getMessage());
                }
            }
        });
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }

    private static void addInfoPeople(MainActivity act,
            android.widget.LinearLayout bodyBox, String title,
            JSONArray people, String emptyText) {
        android.widget.TextView heading = Ui.lineText(act,
            title + ", total " + people.length());
        heading.setTextSize(19);
        bodyBox.addView(heading);
        if (people.length() == 0) {
            bodyBox.addView(Ui.lineText(act, emptyText));
            return;
        }
        for (int i = 0; i < people.length(); i++) {
            JSONObject person = people.optJSONObject(i);
            if (person == null) continue;
            String name = ApiClient.s(person, "name");
            String at = ApiClient.fmtDate(
                ApiClient.s(person, "at"));
            bodyBox.addView(Ui.lineText(act,
                (name.isEmpty() ? "Member" : name)
                    + (at.isEmpty() ? "" : ", " + at)));
        }
    }

    private static int appendFeed(final MainActivity act,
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
            if (state.firstSeq < 0 || seq < state.firstSeq) {
                state.firstSeq = seq;
            }
            if (seq > state.lastSeq) state.lastSeq = seq;
            if (ApiClient.b(m, "broadcast")) {
                // Replace my optimistic sending line for
                // this official message, never double it.
                for (int ci = screen.root.getChildCount() - 1;
                        ci >= 0; ci--) {
                    View child = screen.root.getChildAt(ci);
                    if ("bcw_sending_official".equals(
                            child.getTag())
                            && child instanceof
                                android.widget.TextView
                            && ((android.widget.TextView) child)
                                .getText().toString()
                                .endsWith(ApiClient.s(m,
                                    "body"))) {
                        screen.remove(child);
                        break;
                    }
                }
            }
            final String memberName = firstNonEmpty(
                ApiClient.s(m, "memberName"), "Member");
            final boolean fromAdmin =
                "admin".equals(ApiClient.s(m, "senderType"));
            String who = fromAdmin
                ? ApiClient.s(m, "senderLabel") + " to "
                    + (ApiClient.b(m, "broadcast")
                        ? "all users" : memberName)
                : memberName + Presence.suffix(m);
            String quote = "";
            if (!ApiClient.s(m, "replyToBody").isEmpty()) {
                quote = "Reply to \""
                    + ApiClient.s(m, "replyToBody") + "\". ";
            }
            JSONObject attach = ApiClient.obj(m, "attachment");
            long voiceDurationMs = m.optLong("audioDurationMs",
                m.optLong("durationMs", 0));
            String attachText = attach.length() > 0
                ? Attachments.label(m) + ". "
                : VoiceNote.isVoice(m)
                    ? "Voice message, "
                        + VoiceNote.durationText(voiceDurationMs)
                        + ". " : "";
            String label = who
                + (ApiClient.b(m, "unread") ? ", unread" : "")
                + ", " + ApiClient.fmtDate(
                    ApiClient.s(m, "createdAt"))
                + ": " + quote + attachText
                + ApiClient.s(m, "body");
            final android.widget.TextView line =
                Ui.lineText(act, ChatOptions.hint(label));
            final String bodyText = ApiClient.s(m, "body");
            final View[] feedHolder = new View[1];
            ChatOptions.attach(line, new Ui.Action() {
                public void run() {
                    java.util.ArrayList<String> labels =
                        new java.util.ArrayList<String>();
                    java.util.ArrayList<Ui.Action> actions =
                        new java.util.ArrayList<Ui.Action>();
                    if (!fromAdmin
                            && ApiClient.can(act, "chatReply")) {
                        labels.add("Reply to " + memberName);
                        actions.add(new Ui.Action() {
                            public void run() {
                                act.navShow(new Ui.Factory() {
                                    public Ui.Screen create() {
                                        return feedReply(act, m);
                                    }
                                });
                            }
                        });
                    }
                    // Official message (owner order
                    // 2026-12-25): it went to all users, so
                    // no single member's conversation is
                    // attached to it. Message info instead.
                    // Reply (member messages), Copy and
                    // Delete stay exactly as they were.
                    if (ApiClient.b(m, "broadcast")) {
                        if (ApiClient.can(act,
                                "chatBroadcast")) {
                            labels.add("Message info");
                            actions.add(new Ui.Action() {
                                public void run() {
                                    act.navShow(
                                        new Ui.Factory() {
                                        public Ui.Screen
                                                create() {
                                            return
                                              officialMessageInfo(
                                                act, m);
                                        }
                                    });
                                }
                            });
                        }
                    } else {
                        labels.add("View conversation with "
                            + memberName);
                        actions.add(new Ui.Action() {
                            public void run() {
                                final JSONObject thread =
                                    new JSONObject();
                                try {
                                    thread.put("userId",
                                        ApiClient.s(m,
                                            "userId"));
                                    thread.put("name",
                                        memberName);
                                } catch (Exception ignored) {}
                                act.navShow(new Ui.Factory() {
                                    public Ui.Screen create() {
                                        return chatThread(act,
                                            thread);
                                    }
                                });
                            }
                        });
                    }
                    labels.add("Copy message");
                    actions.add(new Ui.Action() {
                        public void run() {
                            ChatOptions.copy(act, screen, bodyText);
                        }
                    });
                    // Single-message delete (owner 2026-12-24):
                    // official only with Send-to-all right,
                    // other inbox messages with delete right.
                    final boolean official =
                        ApiClient.b(m, "broadcast");
                    if (official
                            ? ApiClient.can(act, "chatBroadcast")
                            : ApiClient.can(act,
                                "chatModeration")) {
                        labels.add(official
                            ? "Delete official message for all users"
                            : "Delete message for everyone");
                        actions.add(new Ui.Action() {
                            public void run() {
                                ChatOptions.confirmDelete(act,
                                    official
                                        ? "Delete official message "
                                            + "for all users?"
                                        : "Delete message for "
                                            + "everyone?",
                                    "It will be deleted "
                                        + (official
                                            ? "from every user's "
                                                + "Message Admin "
                                                + "team inbox, "
                                            : "")
                                        + "including from hosting. "
                                        + "This cannot be undone.",
                                    "Delete",
                                    new Ui.Action() {
                                        public void run() {
                                            ChatOptions
                                                .deleteMessage(act,
                                                    screen,
                                                    "/api/admin/chat"
                                                        + "/threads/"
                                                        + ApiClient.enc(
                                                            ApiClient.s(m,
                                                                "userId"))
                                                        + "/messages/"
                                                        + ApiClient.enc(
                                                            ApiClient.s(m,
                                                                "id"))
                                                        + "/delete",
                                                    feedHolder[0]);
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
            View feedView = line;
            if (VoiceNote.isVoice(m)) {
                // Same three swipes as every chat: message,
                // Play only, progress. Rendering also starts
                // the background auto-download.
                android.widget.LinearLayout block =
                    new android.widget.LinearLayout(act);
                block.setOrientation(
                    android.widget.LinearLayout.VERTICAL);
                block.addView(line, topParams(act, 10));
                VoiceNote.addMessageButtons(act, screen, block,
                    "voice message from " + who + ", "
                        + ApiClient.fmtDate(
                            ApiClient.s(m, "createdAt")) + ", "
                        + VoiceNote.durationText(
                            voiceDurationMs),
                    "/api/admin/chat/threads/"
                        + ApiClient.enc(ApiClient.s(m, "userId"))
                        + "/messages/" + ApiClient.enc(id)
                        + "/audio",
                    voiceDurationMs,
                    m.optLong("audioSizeBytes",
                        m.optLong("sizeBytes", 0)),
                    line, label, null);
                feedView = block;
            }
            feedHolder[0] = feedView;
            state.messageViews.add(feedView);
            screen.insertAt(screen.root.indexOfChild(anchor),
                feedView);
            if (state.firstMessageView == null) {
                state.firstMessageView = feedView;
            }
            if (ApiClient.b(m, "unread")
                    && state.firstUnreadView == null) {
                state.firstUnreadView = feedView;
            }
            if (!fromAdmin) lastName = memberName;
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

    private static void loadOlderFeed(final MainActivity act,
            final Ui.Screen screen) {
        final ThreadState state = threadState.get(screen);
        if (state == null || !state.hasOlder
                || state.firstSeq < 0) return;
        state.olderBtn.setEnabled(false);
        ApiClient.get(act, "/api/admin/chat/feed?before="
                + state.firstSeq, true, new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                state.olderBtn.setEnabled(true);
                if (!act.isCurrent(screen)) return;
                View anchor = state.firstMessageView == null
                    ? state.anchor : state.firstMessageView;
                int before = state.seen.size();
                appendFeed(act, screen, anchor,
                    ApiClient.arr(data, "messages"), false);
                int addedCount = state.seen.size() - before;
                if (addedCount > 0) {
                    int at = screen.root.indexOfChild(anchor);
                    if (at >= addedCount) {
                        state.firstMessageView =
                            screen.root.getChildAt(at - addedCount);
                    }
                }
                state.hasOlder = ApiClient.b(data, "hasOlder");
                state.olderBtn.setVisibility(state.hasOlder
                    ? View.VISIBLE : View.GONE);
                screen.announce(addedCount
                    + " older messages loaded.");
            }
            public void onError(ApiClient.ApiException e) {
                state.olderBtn.setEnabled(true);
                if (!handle401(act, e)) screen.err(e.getMessage());
            }
        });
    }

    /** Reply to one member from the combined feed: quoted
     *  original on top, writing box fixed at the bottom, and
     *  the reply goes ONLY to that member's private thread. */
    static Ui.Screen feedReply(final MainActivity act,
            final JSONObject m) {
        final String userId = ApiClient.s(m, "userId");
        final String memberName = firstNonEmpty(
            ApiClient.s(m, "memberName"), "Member");
        final Ui.Screen screen = new Ui.Screen(act,
            "Reply to " + memberName);
        screen.hint("Your reply goes only to " + memberName
            + ", in their private Message Admin team thread. "
            + "It does not go to everyone.");
        String original = ApiClient.s(m, "body");
        if (original.isEmpty() && VoiceNote.isVoice(m)) {
            original = "Voice note";
        }
        final android.widget.TextView originalLine =
            screen.line(memberName + ", "
                + ApiClient.fmtDate(ApiClient.s(m, "createdAt"))
                + ": " + original);
        screen.placeStatus();
        final EditText compose = Ui.makeField(act,
            "Reply to " + memberName, Ui.INPUT_MULTILINE);
        compose.setHint("Write message, or Add caption "
            + "then Attach");
        compose.setMinLines(1);
        compose.setMaxLines(4);
        final VoiceNote[] voiceHolder = new VoiceNote[1];
        final Button[] sendBtn = new Button[1];
        final Runnable[] refreshBtn = new Runnable[1];
        refreshBtn[0] = new Runnable() {
            public void run() {
                // No label change during press-and-hold:
                // TalkBack must not speak during the hold.
                if (voiceHolder[0] != null
                        && voiceHolder[0].isHoldRecording()) {
                    return;
                }
                String label = "Send reply, " + memberName;
                if (voiceHolder[0] != null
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
        sendBtn[0] = Ui.barButton(act, VoiceNote.VOICE_LABEL,
                new Ui.Action() {
            public void run() {
                String text = compose.getText().toString().trim();
                if (text.isEmpty() && voiceHolder[0] != null) {
                    voiceHolder[0].composeAction();
                    refreshBtn[0].run();
                    return;
                }
                if (text.isEmpty()) {
                    screen.err("Write a message first.");
                    compose.requestFocus();
                    return;
                }
                compose.setText("");
                compose.requestFocus();
                final android.widget.TextView pendingLine =
                    Ui.lineText(act,
                        "You, sending reply: " + text);
                pendingLine.setContentDescription(
                    "Your reply, sending: " + text);
                screen.insertAt(screen.root
                    .indexOfChild(originalLine) + 1,
                    pendingLine);
                screen.announce("Sending reply.");
                JSONObject body = new JSONObject();
                try {
                    body.put("body", text);
                    body.put("replyToId", ApiClient.s(m, "id"));
                } catch (Exception ignored) {}
                JSONObject meta = new JSONObject();
                try {
                    meta.put("type", "text");
                    meta.put("text", text);
                    meta.put("place", "admin-thread");
                    meta.put("userId", userId);
                } catch (Exception ignored) {}
                Attachments.enqueueJsonSend(act,
                    "/api/admin/chat/threads/"
                        + ApiClient.enc(userId) + "/reply",
                    body, meta,
                    new Attachments.TransferListener() {
                    public void onOk(JSONObject data) {
                        screen.remove(pendingLine);
                        if (act.isCurrent(screen)
                                && act.isForeground()) {
                            SentSound.play(act);
                            screen.announce("Reply sent to "
                                + memberName + " only.");
                            act.navBack();
                        }
                    }
                    public void onPending() {
                        pendingLine.setText(
                            "You, reply waiting to send: "
                                + text + ". It will send "
                                + "by itself when internet "
                                + "returns.");
                        screen.announce("No internet. Your "
                            + "reply is saved and will send "
                            + "by itself when internet "
                            + "returns.");
                    }
                    public void onCancelled() {
                        pendingLine.setText(
                            "You, reply sending cancelled: "
                                + text);
                        screen.announce(
                            "Reply sending cancelled.");
                    }
                    public void onError(
                            ApiClient.ApiException e) {
                        pendingLine.setText(
                            "You, reply not sent: " + text
                                + ". " + e.getMessage());
                        if (!handle401(act, e)) {
                            screen.err(e.getMessage());
                        }
                    }
                });
            }
        });
        {
            android.widget.LinearLayout bar =
                new android.widget.LinearLayout(act);
            bar.setOrientation(
                android.widget.LinearLayout.VERTICAL);
            bar.setBackgroundColor(Ui.bgColor(act));
            android.widget.LinearLayout composeRow =
                Ui.barRow(act);
            if (Attachments.visible(act,
                    FeatureStates.CHAT_FILES_ADMINTEAM)) {
                Button attachBtn = Attachments.button(act, screen,
                    "/api/admin/chat/threads/"
                        + ApiClient.enc(userId) + "/attach",
                    FeatureStates.CHAT_FILES_ADMINTEAM,
                    new Attachments.CaptionSource() {
                        public String caption() {
                            String text = compose.getText()
                                .toString().trim();
                            compose.setText("");
                            return text;
                        }
                    },
                    new Attachments.SentListener() {
                        public void onSent(JSONObject message) {
                            screen.announce("Reply sent to "
                                + memberName + " only.");
                            act.navBack();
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
        final VoiceNote voice = VoiceNote.addTo(act, screen,
            "/api/admin/chat/threads/" + ApiClient.enc(userId)
                + "/voice",
            new VoiceNote.SentListener() {
                public void onSending(long durationMs) {
                    screen.info("Sending voice note to "
                        + memberName + " only.");
                }
                public void onSendFailed(String message) {
                    screen.err("Voice note not sent. Tap Send "
                        + "voice note to try again.");
                }
                public void onSent(JSONObject message) {
                    screen.announce("Reply sent to " + memberName
                        + " only.");
                    act.navBack();
                }
            });
        voiceHolder[0] = voice;
        voice.setComposeRefresh(refreshBtn[0]);
        voice.bindComposeButton(sendBtn[0]);
        refreshBtn[0].run();
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }

    /** Clear chats / Delete chats from the inbox list More
     *  options (owner order 2026-12-22). */
    private static void bulkThreads(final MainActivity act,
                                    final Ui.Screen screen,
                                    String path,
                                    final android.widget.LinearLayout listBox,
                                    final boolean[] stopped) {
        screen.info("Please wait.");
        ApiClient.post(act, path, new JSONObject(),
                new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                String msg = ApiClient.s(data, "message");
                screen.ok(msg.isEmpty() ? "Done." : msg);
                ThreadState state = threadState.get(screen);
                if (state != null) {
                    for (View v : state.messageViews) {
                        screen.remove(v);
                    }
                    state.messageViews.clear();
                    state.seen.clear();
                    state.firstMessageView = null;
                    state.firstUnreadView = null;
                    state.firstSeq = state.lastSeq + 1;
                    state.hasOlder = false;
                    if (state.olderBtn != null) {
                        state.olderBtn.setVisibility(View.GONE);
                    }
                    if (state.emptyView == null
                            && state.anchor != null) {
                        android.widget.TextView empty =
                            Ui.lineText(act,
                                "No messages from members yet.");
                        state.emptyView = empty;
                        screen.insertAt(screen.root
                            .indexOfChild(state.anchor), empty);
                    }
                }
            }
            public void onError(ApiClient.ApiException e) {
                if (!handle401(act, e)) screen.err(e.getMessage());
            }
        });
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
                        String lastAt =
                            ApiClient.s(thread, "lastMessageAt");
                        String label = ApiClient.s(thread, "name")
                            + Presence.suffix(thread)
                            + ". " + countryLine(thread, "", "", "")
                            + (lastAt.isEmpty() || "null".equals(lastAt)
                                ? ", no messages"
                                : ", last message "
                                    + ApiClient.fmtDate(lastAt));
                        int unread = ApiClient.i(thread, "unread");
                        if (unread > 0) label += ", " + unread + (unread == 1 ? " unread message" : " unread messages");
                        int unreadReports =
                            ApiClient.i(thread, "unreadReports");
                        if (unreadReports > 0) {
                            label += ", including " + unreadReports
                                + (unreadReports == 1
                                    ? " message report"
                                    : " message reports");
                        }
                        if (ApiClient.b(thread, "muted")) {
                            label += ", muted in public chat";
                        }
                        if (ApiClient.b(thread, "adminThreadBlocked")) {
                            label += ", blocked from messaging "
                                + "admin team";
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


    /** More options > Search in one member thread (owner 2026-12-21). */
    static Ui.Screen threadSearch(final MainActivity act,
                                  final String userId,
                                  final String userName) {
        final Ui.Screen screen = new Ui.Screen(act, "Search");
        screen.hint("Write a word, a sentence, or the name of an "
            + "attached file, then tap Search. Matching messages "
            + "with " + userName + " will appear below, newest first.");
        final android.widget.EditText query = screen.field(
            "Search messages with " + userName, Ui.INPUT_TEXT);
        final android.widget.LinearLayout results =
            new android.widget.LinearLayout(act);
        results.setOrientation(android.widget.LinearLayout.VERTICAL);
        screen.searchButton(query, "Search", new Ui.Action() {
            public void run() {
                final String q = query.getText().toString().trim();
                if (q.length() < 2) {
                    screen.err("Write at least two letters to search.");
                    return;
                }
                screen.info("Searching. Please wait.");
                ApiClient.get(act, "/api/admin/chat/threads/"
                    + ApiClient.enc(userId) + "/search?q="
                    + ApiClient.enc(q), true,
                    new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            results.removeAllViews();
                            org.json.JSONArray messages =
                                ApiClient.arr(data, "messages");
                            if (messages.length() == 0) {
                                results.addView(Ui.lineText(act,
                                    "Nothing found."));
                                screen.ok("Nothing found.");
                                return;
                            }
                            screen.ok(messages.length()
                                + " results found.");
                            for (int i = 0;
                                    i < messages.length(); i++) {
                                JSONObject m =
                                    messages.optJSONObject(i);
                                if (m == null) continue;
                                String who = "admin".equals(
                                    ApiClient.s(m, "senderType"))
                                    ? "Admin team" : userName;
                                String body = ApiClient.s(m, "body");
                                org.json.JSONObject a =
                                    ApiClient.obj(m, "attachment");
                                String file = ApiClient.s(a, "name");
                                String label = who + ": "
                                    + (body.isEmpty() ? file : body)
                                    + (file.isEmpty() || body.isEmpty()
                                        ? "" : " File: " + file);
                                results.addView(Ui.lineText(act, label));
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

    public static Ui.Screen chatThread(final MainActivity act,
                                       final JSONObject thread) {
        final String userId = ApiClient.s(thread, "userId");
        final String userName = firstNonEmpty(ApiClient.s(thread, "name"), "Member");
        final Ui.Screen screen = new Ui.Screen(act, userName);
        screen.hint("Long press a message for options: copy, or "
            + "delete it for everyone. Messages are above the "
            + "writing box, latest nearest it; the writing box "
            + "stays fixed at the bottom. More options at the "
            + "top right holds block, mute and clear for this "
            + "member. Maximum 1000 characters.");
        screen.line(countryLine(thread, "", "", ""));
        String threadPresence = Presence.label(thread);
        if (!threadPresence.isEmpty()) {
            screen.line(userName + ": " + threadPresence);
        }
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
        // Same message structure as Public chat (owner
        // 2026-12-21): messages above, latest nearest the edit
        // box, edit box fixed in the bottom bar, Back top-left,
        // More options top-right.
        final EditText reply = Ui.makeField(act,
            "Reply to " + userName, Ui.INPUT_MULTILINE);
        reply.setHint("Write message, or Add caption "
            + "then Attach");
        reply.setMinLines(1);
        reply.setMaxLines(4);
        screen.placeStatus();
        // One button beside the edit box (owner 2026-12-20):
        // empty = Voice message, typing = Send reply.
        final VoiceNote[] voiceHolder = new VoiceNote[1];
        final Button[] sendBtn = new Button[1];
        final Runnable[] refreshBtn = new Runnable[1];
        refreshBtn[0] = new Runnable() {
            public void run() {
                // No label change during press-and-hold:
                // TalkBack must not speak during the hold.
                if (voiceHolder[0] != null
                        && voiceHolder[0].isHoldRecording()) {
                    return;
                }
                String label = "Send reply, " + userName;
                if (voiceHolder[0] != null
                        && reply.getText().toString().trim()
                            .isEmpty()) {
                    label = voiceHolder[0].composeBusy()
                        ? "Send" : VoiceNote.VOICE_LABEL;
                }
                Ui.setBarLabel(sendBtn[0], label);
            }
        };
        reply.addTextChangedListener(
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
        sendBtn[0] = Ui.barButton(act, VoiceNote.VOICE_LABEL,
                new Ui.Action() {
            public void run() {
                String text = reply.getText().toString().trim();
                if (text.isEmpty() && voiceHolder[0] != null) {
                    voiceHolder[0].composeAction();
                    refreshBtn[0].run();
                    return;
                }
                if (text.isEmpty()) {
                    screen.err("Write a message first.");
                    reply.requestFocus();
                    return;
                }
                reply.setText("");
                reply.requestFocus();
                sendOptimisticReply(act, screen, anchor, userId,
                    userName, text);
            }
        });
        {
            android.widget.LinearLayout bar =
                new android.widget.LinearLayout(act);
            bar.setOrientation(
                android.widget.LinearLayout.VERTICAL);
            bar.setBackgroundColor(Ui.bgColor(act));
            android.widget.LinearLayout composeRow =
                Ui.barRow(act);
            if (Attachments.visible(act,
                    FeatureStates.CHAT_FILES_ADMINTEAM)) {
                Button attachBtn = Attachments.button(act, screen,
                    "/api/admin/chat/threads/"
                        + ApiClient.enc(userId) + "/attach",
                    FeatureStates.CHAT_FILES_ADMINTEAM,
                    new Attachments.CaptionSource() {
                        public String caption() {
                            String text = reply.getText()
                                .toString().trim();
                            reply.setText("");
                            return text;
                        }
                    },
                    sendingListener(act, screen, anchor,
                        new MessageAppender() {
                            public void append(
                                    JSONObject message) {
                                appendThreadMessages(act,
                                    screen, anchor, userName,
                                    single(message), false);
                            }
                        }));
                composeRow.addView(attachBtn,
                    Ui.barParams(act, 0.55f));
            }
            composeRow.addView(reply, Ui.barParams(act, 2f));
            composeRow.addView(sendBtn[0],
                Ui.barParams(act, 0.7f));
            bar.addView(composeRow);
            screen.bottomBar = bar;
        }
        final VoiceNote voice = VoiceNote.addTo(act, screen,
            "/api/admin/chat/threads/" + ApiClient.enc(userId)
                + "/voice",
            new VoiceNote.SentListener() {
                // VoiceNote shows the optimistic playable own
                // message while it uploads; no duplicate line.
                public void onSending(long durationMs) {}
                public void onSendFailed(String message) {}
                public void onSent(JSONObject message) {
                    if (message != null && message.length() > 0) {
                        appendThreadMessages(act, screen, anchor,
                            userName, single(message), false);
                    }
                    refreshBtn[0].run();
                }
            });
        voiceHolder[0] = voice;
        voice.setComposeRefresh(refreshBtn[0]);
        voice.bindComposeButton(sendBtn[0]);
        voice.setOptimisticAnchor(anchor);
        refreshBtn[0].run();
        // Block/unblock messaging the admin team: separate from the
        // public chat mute below and from the account block. The
        // member cannot send text or voice; admin replies still work.
        final boolean[] threadBlocked = {
            ApiClient.b(thread, "adminThreadBlocked")};
        final Button[] threadBlockBtn = new Button[1];
        threadBlockBtn[0] = Ui.barButton(act, "", new Ui.Action() {
            public void run() {
                threadBlockBtn[0].setEnabled(false);
                String path = "/api/admin/chat/users/"
                    + ApiClient.enc(userId)
                    + (threadBlocked[0]
                        ? "/thread-unblock" : "/thread-block");
                ApiClient.post(act, path, new JSONObject(),
                        new ApiClient.Callback() {
                    public void onOk(JSONObject data) {
                        threadBlocked[0] = ApiClient.b(data,
                            "adminThreadBlocked");
                        paintThreadBlock(threadBlockBtn[0],
                            threadBlocked[0], userName);
                        threadBlockBtn[0].setEnabled(true);
                        String msg = ApiClient.s(data, "message");
                        screen.ok(msg.isEmpty()
                            ? threadBlockBtn[0].getText().toString()
                            : msg);
                    }
                    public void onError(ApiClient.ApiException e) {
                        threadBlockBtn[0].setEnabled(true);
                        if (!handle401(act, e)) {
                            screen.err(e.getMessage());
                        }
                    }
                });
            }
        });
        paintThreadBlock(threadBlockBtn[0], threadBlocked[0], userName);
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
        final Button[] clearBtn = new Button[1];
        clearBtn[0] = Ui.barButton(act, "Clear chat, " + userName,
                new Ui.Action() {
            public void run() {
                ChatOptions.confirmTwice(act,
                    "Clear chat, " + userName + "?",
                    "All messages and voice notes in this chat "
                        + "will be deleted for everyone, including "
                        + "from hosting.",
                    "Clear chat",
                    new Ui.Action() {
                        public void run() {
                            clearChat(act, screen, clearBtn[0],
                                "/api/admin/chat/threads/"
                                    + ApiClient.enc(userId)
                                    + "/clear",
                                "No messages from members yet.");
                        }
                    });
            }
        });
        Button moreBtn = Ui.barButton(act, "More options",
            new Ui.Action() {
                public void run() {
                    ChatOptions.show(act, "More options",
                        new String[]{
                            "Search",
                            threadBlockBtn[0].getText()
                                .toString(),
                            muteBtn[0].getText().toString(),
                            clearBtn[0].getText().toString(),
                        },
                        new Ui.Action[]{
                            new Ui.Action() {
                                public void run() {
                                    act.navShow(
                                        new Ui.Factory() {
                                            public Ui.Screen
                                                    create() {
                                                return threadSearch(
                                                    act, userId,
                                                    userName);
                                            }
                                        });
                                }
                            },
                            new Ui.Action() {
                                public void run() {
                                    threadBlockBtn[0]
                                        .performClick();
                                }
                            },
                            new Ui.Action() {
                                public void run() {
                                    muteBtn[0].performClick();
                                }
                            },
                            new Ui.Action() {
                                public void run() {
                                    clearBtn[0].performClick();
                                }
                            },
                        });
                }
            });
        moreBtn.setContentDescription("More options");
        screen.setHeaderRight(moreBtn);
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });

        ThreadState state = new ThreadState();
        state.anchor = anchor;
        state.olderBtn = olderBtn[0];
        state.voice = voice;
        state.userId = userId;
        threadState.put(screen, state);
        screen.info("Loading. Please wait.");
        ApiClient.get(act, "/api/admin/chat/threads/" + ApiClient.enc(userId),
            true, new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    if (!act.isCurrent(screen)) return;
                    appendThreadMessages(act, screen, anchor, userName,
                        ApiClient.arr(data, "messages"), false);
                    java.util.List<View> pendingItems =
                        Attachments.renderPending(act, screen,
                            anchor, null,
                            new String[]{
                                "/api/admin/chat/threads/"
                                    + ApiClient.enc(userId)
                                    + "/reply",
                                "/api/admin/chat/threads/"
                                    + ApiClient.enc(userId)
                                    + "/attach",
                                "/api/admin/chat/threads/"
                                    + ApiClient.enc(userId)
                                    + "/voice"},
                            pendingAppender(
                                new MessageAppender() {
                                    public void append(
                                            JSONObject message) {
                                        appendThreadMessages(
                                            act, screen, anchor,
                                            userName,
                                            single(message),
                                            false);
                                    }
                                }));
                    state.hasOlder = ApiClient.b(data, "hasOlder");
                    olderBtn[0].setVisibility(
                        state.hasOlder ? View.VISIBLE : View.GONE);
                    muted[0] = ApiClient.b(data, "muted");
                    paintMute(muteBtn[0], muted[0], userName);
                    threadBlocked[0] = ApiClient.b(data,
                        "adminThreadBlocked");
                    paintThreadBlock(threadBlockBtn[0],
                        threadBlocked[0], userName);
                    if (state.seen.isEmpty()
                            && pendingItems.isEmpty()) {
                        android.widget.TextView empty = Ui.lineText(act,
                            "No messages from members yet.");
                        state.emptyView = empty;
                        screen.insertAt(screen.root.indexOfChild(anchor), empty);
                    }
                    screen.info("");
                    String seenKey = "bcw_chat_seen_thread_"
                        + userId;
                    long localSeenSeq = 0;
                    try {
                        localSeenSeq = Long.parseLong(
                            ApiClient.pref(act, seenKey));
                    } catch (Exception ignored) {}
                    // Later of this phone's mark and the
                    // server seenSeq (read in either app).
                    long seenSeq = Math.max(localSeenSeq,
                        data.optLong("seenSeq", 0));
                    // seenSeq 0: nothing read yet, so the
                    // first member message IS the first unread.
                    View target = null;
                    for (java.util.Map.Entry<Long, View> e
                            : state.otherSeqViews.entrySet()) {
                        if (e.getKey() > seenSeq) {
                            target = e.getValue();
                            break;
                        }
                    }
                    long mark = Math.max(state.lastSeq, seenSeq);
                    if (mark > localSeenSeq) {
                        ApiClient.putPref(act, seenKey,
                            String.valueOf(mark));
                    }
                    if (target == null) act.scrollToBottom();
                    PublicScreens.focusChatTarget(act, screen,
                        target != null
                            ? PublicScreens.firstMessageStop(target)
                            : reply);
                    postAdminSeen(act, ApiClient.body(
                        "room", "thread", "userId", userId,
                        "seq", state.lastSeq), state.lastSeq);
                }
                public void onError(ApiClient.ApiException e) {
                    if (!act.isCurrent(screen)) return;
                    if (!handle401(act, e)) screen.err(e.getMessage());
                }
            });
        final Runnable fetchNew = new Runnable() {
            public void run() {
                if (state.stopped || state.lastSeq <= 0
                        || !act.isCurrent(screen)) return;
                ApiClient.get(act, "/api/admin/chat/threads/"
                        + ApiClient.enc(userId) + "?after=" + state.lastSeq,
                    true, new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            if (state.stopped || !act.isCurrent(screen)) return;
                            boolean live = !state.suppressNextReceivedSound;
                            state.suppressNextReceivedSound = false;
                            appendThreadMessages(act, screen, anchor, userName,
                                ApiClient.arr(data, "messages"), true, live);
                        }
                        public void onError(ApiClient.ApiException e) {
                            /* silent retry */
                        }
                    });
            }
        };
        final Handler handler = new Handler(Looper.getMainLooper());
        final Runnable[] poll = new Runnable[1];
        poll[0] = new Runnable() {
            public void run() {
                if (state.stopped) return;
                fetchNew.run();
                handler.postDelayed(poll[0],
                    PushClient.chatPollIntervalMs(act, 10000));
            }
        };
        handler.postDelayed(poll[0],
                    PushClient.chatPollIntervalMs(act, 10000));
        final PushClient.ChatPushHandler pushHandler =
            new PushClient.ChatPushHandler() {
                public boolean apply(Map<String, String> data) {
                    if (!"admin_thread".equals(data.get("kind"))
                            || state.stopped
                            || !act.isCurrent(screen)
                            || !act.isForeground()) return false;
                    String group = data.get("group");
                    if (group == null
                            || !group.equals(
                                "admin-thread:" + userId)) {
                        return false;
                    }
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
                        m.put("body", bodyText);
                        m.put("createdAt",
                            data.containsKey("createdAt")
                                ? data.get("createdAt") : "");
                        m.put("senderType", "user");
                        appendThreadMessages(act, screen, anchor,
                            userName, single(m), true, true);
                    } catch (Exception e) { fetchNew.run(); }
                    handler.removeCallbacks(poll[0]);
                    handler.postDelayed(poll[0],
                        PushClient.chatPollIntervalMs(act, 10000));
                    return true;
                }
            };
        PushClient.registerChatPush(pushHandler);
        screen.onHide = new Runnable() {
            public void run() {
                // Leaving: everything loaded counts as
                // seen on the server too. No UI.
                postAdminSeen(act, ApiClient.body(
                    "room", "thread", "userId", userId,
                    "seq", state.lastSeq), state.lastSeq);
                state.stopped = true;
                handler.removeCallbacks(poll[0]);
                PushClient.unregisterChatPush(pushHandler);
                if (state.voice != null) state.voice.cleanup();
                threadState.remove(screen);
            }
        };
        screen.onResume = new Runnable() {
            public void run() {
                state.stopped = false;
                Attachments.flushPending(act);
                PushClient.registerChatPush(pushHandler);
                threadState.put(screen, state);
                if (state.voice != null) state.voice.refresh();
                handler.removeCallbacks(poll[0]);
                handler.postDelayed(poll[0],
                    PushClient.chatPollIntervalMs(act, 10000));
                state.suppressNextReceivedSound = true;
                fetchNew.run();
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
        boolean suppressNextReceivedSound;
        View anchor;
        View emptyView;
        View firstMessageView;
        View firstUnreadView;
        Button olderBtn;
        VoiceNote voice;
        String userId = "";
        final java.util.List<View> messageViews =
            new ArrayList<View>();
        final java.util.Map<Long, View> otherSeqViews =
            new java.util.TreeMap<Long, View>();
        // Text, voice and file sends share the one FIFO
        // transfer queue (Attachments).
    }

    private static final java.util.Map<Ui.Screen, ThreadState> threadState =
        new java.util.WeakHashMap<Ui.Screen, ThreadState>();
    private static JSONArray single(JSONObject msg) {
        JSONArray a = new JSONArray();
        a.put(msg);
        return a;
    }
    /**
     * Clear a whole chat for everyone (admin only): the server
     * hard-deletes every row, including voice audio blobs. Shown
     * messages are removed; lastSeq is kept so polling only brings
     * newer messages (seq values are never reused).
     */
    private static void clearChat(final MainActivity act,
                                  final Ui.Screen screen,
                                  final Button clearBtn,
                                  String clearPath,
                                  final String emptyText) {
        clearBtn.setEnabled(false);
        ApiClient.post(act, clearPath, new JSONObject(),
                new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                clearBtn.setEnabled(true);
                VoiceNote.stopPlaying();
                ThreadState state = threadState.get(screen);
                if (state != null) {
                    for (View v : state.messageViews) {
                        screen.remove(v);
                    }
                    state.messageViews.clear();
                    state.firstMessageView = null;
                    state.firstSeq = state.lastSeq + 1;
                    state.hasOlder = false;
                    if (state.olderBtn != null) {
                        state.olderBtn.setVisibility(View.GONE);
                    }
                    if (state.emptyView == null
                            && state.anchor != null) {
                        android.widget.TextView empty =
                            Ui.lineText(act, emptyText);
                        state.emptyView = empty;
                        screen.insertAt(screen.root
                            .indexOfChild(state.anchor), empty);
                    }
                }
                String msg = ApiClient.s(data, "message");
                screen.ok(msg.isEmpty() ? "Chat cleared." : msg);
            }
            public void onError(ApiClient.ApiException e) {
                clearBtn.setEnabled(true);
                if (!handle401(act, e)) screen.err(e.getMessage());
            }
        });
    }

    /**
     * One thread message view = one swipe stop, long press for
     * options (Copy message, Delete for everyone). Voice notes
     * keep their Play button; there is no delete button to swipe
     * past. Admin delete hard-deletes the row and its audio.
     */
    private static View threadMessageView(final MainActivity act,
            final Ui.Screen screen, JSONObject m, String userName,
            String userId) {
        String senderLabel = ApiClient.s(m, "senderLabel");
        final String who = "admin".equals(ApiClient.s(m, "senderType"))
            ? (senderLabel.isEmpty() ? "Admin team" : senderLabel)
            : userName + Presence.suffix(m);
        String date = ApiClient.fmtDate(ApiClient.s(m, "createdAt"));
        final boolean voice = VoiceNote.isVoice(m);
        final String body = ApiClient.s(m, "body");
        long voiceDurationMs = m.optLong("audioDurationMs",
            m.optLong("durationMs", 0));
        String length = VoiceNote.durationText(voiceDurationMs);
        String attachLabel = Attachments.label(m);
        String text = voice
            ? who + ", " + date + ": Voice message, " + length
                + (body.trim().isEmpty() ? "." : ". " + body.trim())
            : !attachLabel.isEmpty()
                ? who + ", " + date + ": " + attachLabel
                    + (body.trim().isEmpty()
                        ? "." : ". " + body.trim())
                : who + ", " + date + ": " + body;
        final String copyText = voice
            ? (body.trim().isEmpty()
                ? "Voice message, " + length + " from " + who
                : body)
            : body;
        final android.widget.TextView line = Ui.lineText(act,
            ChatOptions.hint(text));
        final String messageId = ApiClient.s(m, "id");
        final String deletePath = "/api/admin/chat/threads/"
            + ApiClient.enc(userId) + "/messages/"
            + ApiClient.enc(messageId) + "/delete";
        final View[] viewHolder = new View[1];
        final boolean officialMsg = ApiClient.b(m, "broadcast");
        ChatOptions.attach(line, new Ui.Action() {
            public void run() {
                java.util.ArrayList<String> optLabels =
                    new java.util.ArrayList<String>();
                java.util.ArrayList<Ui.Action> optActions =
                    new java.util.ArrayList<Ui.Action>();
                if (officialMsg && ApiClient.can(act,
                        "chatBroadcast")) {
                    optLabels.add("Message info");
                    optActions.add(new Ui.Action() {
                        public void run() {
                            act.navShow(new Ui.Factory() {
                                public Ui.Screen create() {
                                    return officialMessageInfo(
                                        act, m);
                                }
                            });
                        }
                    });
                }
                optLabels.add("Copy message");
                optActions.add(new Ui.Action() {
                    public void run() {
                        ChatOptions.copy(act, screen, copyText);
                    }
                });
                // Rights checked when the options open, not
                // when the row painted: a right granted while
                // this thread is open must show Delete at once
                // (owner report 2026-12-24). Official message:
                // Send-to-all right only. Any other member/Admin
                // message: chat delete (chatModeration) right.
                // Owner always has every right (ApiClient.can).
                boolean canDeleteMsg = officialMsg
                    ? ApiClient.can(act, "chatBroadcast")
                    : ApiClient.can(act, "chatModeration");
                if (canDeleteMsg) {
                    optLabels.add(officialMsg
                        ? "Delete official message for all users"
                        : voice
                            ? "Delete voice note for everyone"
                            : "Delete message for everyone");
                    optActions.add(new Ui.Action() {
                            public void run() {
                                ChatOptions.confirmDelete(act,
                                    voice
                                        ? "Delete voice note for "
                                            + "everyone?"
                                        : "Delete message for "
                                            + "everyone?",
                                    "It will be deleted for "
                                        + "everyone, including "
                                        + "from hosting. This "
                                        + "cannot be undone.",
                                    "Delete for everyone",
                                    new Ui.Action() {
                                        public void run() {
                                            ChatOptions
                                                .deleteMessage(act,
                                                    screen, deletePath,
                                                    viewHolder[0]);
                                        }
                                    });
                            }
                    });
                }
                ChatOptions.show(act, "Message options",
                    optLabels.toArray(new String[0]),
                    optActions.toArray(new Ui.Action[0]));
            }
        });
        if (Attachments.hasAttachment(m)) {
            line.setClickable(true);
            line.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    JSONObject a = ApiClient.obj(m, "attachment");
                    String kind = ApiClient.s(a, "kind");
                    if ("contact".equals(kind)) {
                        Attachments.contactOptions(act, screen, m);
                    } else if (ApiClient.b(a, "expired")) {
                        screen.info("This file has expired. "
                            + "Please ask the sender to send "
                            + "it again.");
                    } else {
                        Attachments.downloadAndOpen(act, screen,
                            "/api/admin/chat/threads/"
                                + ApiClient.enc(userId)
                                + "/messages/"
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
                mediaBlock.addView(line, topParams(act, 10));
                Attachments.addOpenButton(act, screen,
                    mediaBlock, m,
                    "/api/admin/chat/threads/"
                        + ApiClient.enc(userId) + "/messages/"
                        + ApiClient.enc(messageId)
                        + "/attachment");
                viewHolder[0] = mediaBlock;
                return mediaBlock;
            }
            viewHolder[0] = line;
            return line;
        }
        if (!voice) {
            viewHolder[0] = line;
            return line;
        }
        final android.widget.LinearLayout block =
            new android.widget.LinearLayout(act);
        block.setOrientation(android.widget.LinearLayout.VERTICAL);
        block.addView(line, topParams(act, 10));
        String label = "voice message from " + who + ", " + date
            + ", " + length;
        VoiceNote.addMessageButtons(act, screen, block, label,
            "/api/admin/chat/threads/" + ApiClient.enc(userId)
                + "/messages/" + ApiClient.enc(messageId) + "/audio",
            voiceDurationMs,
            m.optLong("audioSizeBytes",
                m.optLong("sizeBytes", 0)),
            line, text, null);
        viewHolder[0] = block;
        return block;
    }

    private interface MessageAppender {
        void append(JSONObject message);
    }

    /** Attach/poll listener that renders the optimistic
     *  item in list order (before the anchor, like every
     *  other message) and removes exactly it when the
     *  server copy lands or sending is cancelled. */
    private static Attachments.SentListener sendingListener(
            final MainActivity act, final Ui.Screen screen,
            final View anchor,
            final MessageAppender appender) {
        final java.util.Map<String, View> sendingItems =
            new java.util.HashMap<String, View>();
        return new Attachments.SentListener() {
            public boolean onSending(JSONObject optimistic,
                    String transferId) {
                android.widget.LinearLayout item =
                    Attachments.addOptimisticItem(act, screen,
                        optimistic, transferId);
                sendingItems.put(transferId, item);
                screen.insertAt(screen.root
                    .indexOfChild(anchor), item);
                ThreadState state = threadState.get(screen);
                if (state != null
                        && state.emptyView != null) {
                    screen.remove(state.emptyView);
                    state.emptyView = null;
                }
                act.scrollToBottom();
                return true;
            }
            public void onSentItem(JSONObject message,
                    String transferId) {
                View item = sendingItems.remove(transferId);
                if (item != null) screen.remove(item);
                if (message != null
                        && message.length() > 0) {
                    appender.append(message);
                }
            }
            public void onSendCancelled(
                    JSONObject optimistic,
                    String transferId) {
                View item = sendingItems.remove(transferId);
                if (item != null) screen.remove(item);
            }
            public void onSendError(JSONObject optimistic,
                    String transferId, String message) {
                View item = sendingItems.get(transferId);
                if (item != null) {
                    Attachments.markSendingError(item, message);
                }
            }
        };
    }

    private static Attachments.PendingSent pendingAppender(
            final MessageAppender appender) {
        return new Attachments.PendingSent() {
            public void onSent(JSONObject message) {
                if (message != null
                        && message.length() > 0) {
                    appender.append(message);
                }
            }
        };
    }

    /**
     * Official message, optimistic + queued: it appears in
     * the Admin feed at once (owner report 2026-12-25: it
     * did not show promptly even after the sent sound),
     * the writing box is already free, and official texts
     * send in the order they were confirmed. When the
     * server copy arrives by poll it replaces this line
     * (appendFeed removes a matching sending line), so it
     * never doubles. Offline it waits in the outbox.
     */
    private static void sendOptimisticOfficial(
            final MainActivity act, final Ui.Screen screen,
            final View anchor, final String text) {
        final android.widget.TextView pending = Ui.lineText(act,
            "Official message from BCW to all users, sending: "
                + text);
        pending.setContentDescription(
            "Your official message to all users, sending: "
                + text);
        pending.setTag("bcw_sending_official");
        screen.insertAt(screen.root.indexOfChild(anchor),
            pending);
        ThreadState state = threadState.get(screen);
        if (state != null && state.emptyView != null) {
            screen.remove(state.emptyView);
            state.emptyView = null;
        }
        act.scrollToBottom();
        screen.announce("Sending official message to all "
            + "users.");
        // Shared FIFO queue with voice and files: an
        // official text sent after a voice note or file
        // to all users can never overtake it. Offline it
        // is saved on the phone and sends by itself.
        JSONObject meta = new JSONObject();
        try {
            meta.put("type", "official");
            meta.put("text", text);
            meta.put("place", "admin-feed");
        } catch (Exception ignored) {}
        Attachments.enqueueJsonSend(act,
            "/api/admin/chat/feed/send",
            ApiClient.body("body", text), meta,
            new Attachments.TransferListener() {
            public void onOk(JSONObject data) {
                JSONObject msg = ApiClient.obj(data,
                    "message");
                if (msg.length() > 0) {
                    screen.remove(pending);
                    appendFeed(act, screen, anchor,
                        single(msg), false);
                } else {
                    // No copy in the response: keep the
                    // line, now marked sent, until the
                    // poll brings the server copy and
                    // replaces it.
                    pending.setText(
                        "Official message from BCW "
                            + "to all users: " + text);
                    pending.setContentDescription(
                        "Official message from BCW "
                            + "to all users: " + text
                            + ". Long press for "
                            + "message options.");
                }
                if (act.isCurrent(screen)
                        && act.isForeground()) {
                    SentSound.play(act);
                    screen.announce("Message sent to "
                        + "all users.");
                }
            }
            public void onPending() {
                pending.setText(
                    "Official message to all users, "
                        + "waiting to send: " + text
                        + ". It will send by itself when "
                        + "internet returns.");
                screen.announce("No internet. Your "
                    + "official message is saved and "
                    + "will send to all users by itself "
                    + "when internet returns.");
            }
            public void onCancelled() {
                pending.setText(
                    "Official message sending cancelled: "
                        + text);
                screen.announce(
                    "Official message sending cancelled.");
            }
            public void onError(ApiClient.ApiException e) {
                pending.setText(
                    "Official message not sent: " + text);
                final Button[] retry = new Button[1];
                retry[0] = Ui.makeButton(act,
                    "Retry sending official message: "
                        + text, 0, new Ui.Action() {
                    public void run() {
                        screen.remove(pending);
                        screen.remove(retry[0]);
                        sendOptimisticOfficial(act,
                            screen, anchor, text);
                    }
                });
                screen.insertAt(screen.root
                    .indexOfChild(anchor), retry[0]);
                if (!handle401(act, e)) {
                    screen.err(e.getMessage());
                }
            }
        });
    }

    private static void sendOptimisticReply(final MainActivity act,
            final Ui.Screen screen, final View anchor,
            final String userId, final String userName,
            final String text) {
        final android.widget.TextView pending = Ui.lineText(act,
            "You, sending: " + text);
        pending.setContentDescription(
            "Your message, sending: " + text);
        screen.insertAt(screen.root.indexOfChild(anchor),
            pending);
        ThreadState state = threadState.get(screen);
        if (state != null && state.emptyView != null) {
            screen.remove(state.emptyView);
            state.emptyView = null;
        }
        act.scrollToBottom();
        screen.announce("Sending message.");
        JSONObject meta = new JSONObject();
        try {
            meta.put("type", "text");
            meta.put("text", text);
            meta.put("place", "admin-thread");
            meta.put("userId", userId);
        } catch (Exception ignored) {}
        Attachments.enqueueJsonSend(act,
            "/api/admin/chat/threads/"
                + ApiClient.enc(userId) + "/reply",
            ApiClient.body("body", text), meta,
            new Attachments.TransferListener() {
            public void onOk(JSONObject data) {
                screen.remove(pending);
                JSONObject msg = ApiClient.obj(data,
                    "message");
                if (msg.length() > 0) {
                    appendThreadMessages(act, screen,
                        anchor, userName, single(msg),
                        false);
                }
                if (act.isCurrent(screen)
                        && act.isForeground()) {
                    SentSound.play(act);
                    screen.announce("Message sent.");
                }
            }
            public void onPending() {
                pending.setText(
                    "You, waiting to send: " + text
                        + ". It will send by itself "
                        + "when internet returns.");
                screen.announce("No internet. Your "
                    + "message is saved and will send "
                    + "by itself when internet returns.");
            }
            public void onCancelled() {
                pending.setText(
                    "You, sending cancelled: " + text);
                screen.announce(
                    "Message sending cancelled.");
            }
            public void onError(ApiClient.ApiException e) {
                pending.setText("You, not sent: " + text);
                final Button[] retry = new Button[1];
                retry[0] = Ui.makeButton(act,
                    "Retry sending message: " + text, 0,
                    new Ui.Action() { public void run() {
                        screen.remove(pending);
                        screen.remove(retry[0]);
                        sendOptimisticReply(act, screen,
                            anchor, userId, userName, text);
                    }});
                screen.insertAt(screen.root
                    .indexOfChild(anchor), retry[0]);
                if (!handle401(act, e)) {
                    screen.err(e.getMessage());
                }
            }
        });
    }

    /** Admin Public chat text: optimistic item in list
     *  order, shared FIFO queue with voice and files. */
    private static void sendOptimisticAdminPublic(
            final MainActivity act, final Ui.Screen screen,
            final View anchor, final String text) {
        final android.widget.TextView pending = Ui.lineText(act,
            "You, sending: " + text);
        pending.setContentDescription(
            "Your message, sending: " + text);
        screen.insertAt(screen.root.indexOfChild(anchor),
            pending);
        ThreadState state = threadState.get(screen);
        if (state != null && state.emptyView != null) {
            screen.remove(state.emptyView);
            state.emptyView = null;
        }
        act.scrollToBottom();
        screen.announce("Sending message.");
        JSONObject meta = new JSONObject();
        try {
            meta.put("type", "text");
            meta.put("text", text);
            meta.put("place", "admin-public");
        } catch (Exception ignored) {}
        Attachments.enqueueJsonSend(act,
            "/api/admin/chat/public/send",
            ApiClient.body("body", text), meta,
            new Attachments.TransferListener() {
            public void onOk(JSONObject data) {
                screen.remove(pending);
                JSONObject msg = ApiClient.obj(data,
                    "message");
                if (msg.length() > 0) {
                    appendModeration(act, screen, anchor,
                        single(msg), false);
                }
                if (act.isCurrent(screen)
                        && act.isForeground()) {
                    SentSound.play(act);
                    screen.announce("Message sent.");
                }
            }
            public void onPending() {
                pending.setText(
                    "You, waiting to send: " + text
                        + ". It will send by itself "
                        + "when internet returns.");
                screen.announce("No internet. Your "
                    + "message is saved and will send "
                    + "by itself when internet returns.");
            }
            public void onCancelled() {
                pending.setText(
                    "You, sending cancelled: " + text);
                screen.announce(
                    "Message sending cancelled.");
            }
            public void onError(ApiClient.ApiException e) {
                pending.setText("You, not sent: " + text);
                final Button[] retry = new Button[1];
                retry[0] = Ui.makeButton(act,
                    "Retry sending message: " + text, 0,
                    new Ui.Action() { public void run() {
                        screen.remove(pending);
                        screen.remove(retry[0]);
                        sendOptimisticAdminPublic(act,
                            screen, anchor, text);
                    }});
                screen.insertAt(screen.root
                    .indexOfChild(anchor), retry[0]);
                if (!handle401(act, e)) {
                    screen.err(e.getMessage());
                }
            }
        });
    }
    private static int appendThreadMessages(MainActivity act, Ui.Screen screen,
                                            View anchor, String userName,
                                            JSONArray messages,
                                            boolean announceNew) {
        return appendThreadMessages(act, screen, anchor, userName,
            messages, announceNew, false);
    }
    private static int appendThreadMessages(MainActivity act, Ui.Screen screen,
                                            View anchor, String userName,
                                            JSONArray messages,
                                            boolean announceNew,
                                            boolean liveArrival) {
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
            if (!"admin".equals(ApiClient.s(m, "senderType"))) fromUser = true;
            View line = threadMessageView(act, screen, m, userName,
                state.userId);
            state.messageViews.add(line);
            if (!"admin".equals(ApiClient.s(m, "senderType"))
                    && seq > 0) {
                state.otherSeqViews.put(seq, line);
            }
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
                String message = "New message from " + userName;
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
                    View line = threadMessageView(act, screen, m,
                        userName, userId);
                    state.messageViews.add(line);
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

    private static void paintOnlineInChat(
            android.widget.TextView view, JSONObject data) {
        if (view == null || data == null
                || !data.has("onlineInChat")) return;
        int n = data.optInt("onlineInChat", 0);
        view.setText(n + " online");
        view.setContentDescription("Total " + n
            + (n == 1 ? " person has" : " people have")
            + " Public chat open right now");
    }

    /** More options > Search in Public chat from BCW Admin. */
    static Ui.Screen adminPublicSearch(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "Search");
        screen.hint("Write a word, a sentence, a member name or "
            + "the name of an attached file, then tap Search. "
            + "Matching Public chat messages will appear below, "
            + "newest first.");
        final EditText query = screen.field(
            "Search Public chat", Ui.INPUT_TEXT);
        final android.widget.LinearLayout results =
            new android.widget.LinearLayout(act);
        results.setOrientation(android.widget.LinearLayout.VERTICAL);
        screen.searchButton(query, "Search", new Ui.Action() {
            public void run() {
                String q = query.getText().toString().trim();
                if (q.length() < 2) {
                    screen.err("Write at least two letters to search.");
                    return;
                }
                screen.info("Searching. Please wait.");
                ApiClient.get(act, "/api/admin/chat/public/search?q="
                        + ApiClient.enc(q), true,
                        new ApiClient.Callback() {
                    public void onOk(JSONObject data) {
                        if (!act.isCurrent(screen)) return;
                        results.removeAllViews();
                        JSONArray messages =
                            ApiClient.arr(data, "messages");
                        if (messages.length() == 0) {
                            results.addView(Ui.lineText(act,
                                "No matching messages."));
                        } else {
                            for (int i = 0; i < messages.length();
                                    i++) {
                                JSONObject m =
                                    messages.optJSONObject(i);
                                if (m == null) continue;
                                String tag = ApiClient.s(m,
                                    "adminTagLabel");
                                results.addView(Ui.lineText(act,
                                    ApiClient.s(m, "name")
                                    + (tag.isEmpty() ? ""
                                        : ", " + tag)
                                    + ", " + ApiClient.fmtDate(
                                        ApiClient.s(m, "createdAt"))
                                    + ": " + ApiClient.s(m, "body")));
                            }
                        }
                        screen.ok(messages.length()
                            + " matching messages.");
                    }
                    public void onError(ApiClient.ApiException e) {
                        if (!handle401(act, e)) {
                            screen.err(e.getMessage());
                        }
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

    public static Ui.Screen publicChatModeration(final MainActivity act) {
        BcwNotifications.clearForSection(act, "public-chat-moderation", "");
        // Same chat environment as the public app (owner order
        // 2026-12-22): fixed Back, online count and More options
        // at the top, messages scrolling in the middle, writing
        // box fixed at the bottom. Messages sent here appear in
        // Public chat under your own name with your Owner or
        // Admin label. Long press keeps moderation options.
        final Ui.Screen screen = new Ui.Screen(act, "Public chat");
        screen.hint("Write in the box at the bottom to send to "
            + "Public chat. Your message shows your name with "
            + "your Owner or Admin label. Long press a message "
            + "for options: copy, delete it for everyone, or "
            + "mute its author. More options at the top right "
            + "holds polls, search and clear chat for everyone.");
        final android.widget.TextView onlineView =
            Ui.lineText(act, "");
        onlineView.setTextSize(15);
        screen.setHeaderMiddle(onlineView);
        final Button[] olderBtn = new Button[1];
        olderBtn[0] = screen.button("Load older messages", new Ui.Action() {
            public void run() { loadOlderModeration(act, screen); }
        });
        olderBtn[0].setVisibility(View.GONE);
        final android.widget.TextView anchor = Ui.lineText(act, "");
        anchor.setVisibility(View.GONE);
        screen.add(anchor);
        screen.placeStatus();
        final Button[] clearBtn = new Button[1];
        clearBtn[0] = Ui.barButton(act,
                "Clear from hosting, Admin team",
                new Ui.Action() {
            public void run() {
                ChatOptions.confirmTwice(act,
                    "Clear from hosting?",
                    "All public chat messages will be deleted "
                        + "for everyone, including from hosting "
                        + "storage. Nothing will remain. This "
                        + "cannot be undone. Clear for users is "
                        + "the softer choice: messages disappear "
                        + "from members but stay on hosting.",
                    "Clear from hosting",
                    new Ui.Action() {
                        public void run() {
                            clearChat(act, screen, clearBtn[0],
                                "/api/admin/chat/public/clear",
                                "No messages yet. Write the "
                                    + "first message.");
                        }
                    });
            }
        });
        final Button[] clearUsersBtn = new Button[1];
        clearUsersBtn[0] = Ui.barButton(act,
                "Clear for users, Admin team",
                new Ui.Action() {
            public void run() {
                ChatOptions.confirmTwice(act,
                    "Clear for users?",
                    "All public chat messages will disappear "
                        + "from members' side, so they do not "
                        + "stay visible for long. The messages "
                        + "remain on hosting, and the Admin team "
                        + "can still see them here. Clear from "
                        + "hosting deletes them fully.",
                    "Clear for users",
                    new Ui.Action() {
                        public void run() {
                            clearUsersBtn[0].setEnabled(false);
                            ApiClient.post(act,
                                "/api/admin/chat/public/"
                                    + "clear-for-users",
                                new JSONObject(),
                                new ApiClient.Callback() {
                                public void onOk(JSONObject data) {
                                    clearUsersBtn[0]
                                        .setEnabled(true);
                                    String msg = ApiClient.s(
                                        data, "message");
                                    screen.ok(msg.isEmpty()
                                        ? "Public chat cleared "
                                            + "for users."
                                        : msg);
                                }
                                public void onError(
                                        ApiClient.ApiException e) {
                                    clearUsersBtn[0]
                                        .setEnabled(true);
                                    if (!handle401(act, e)) {
                                        screen.err(
                                            e.getMessage());
                                    }
                                }
                            });
                        }
                    });
            }
        });
        Button moreBtn = Ui.barButton(act, "More options",
            new Ui.Action() {
                public void run() {
                    java.util.ArrayList<String> labels =
                        new java.util.ArrayList<String>();
                    java.util.ArrayList<Ui.Action> actions =
                        new java.util.ArrayList<Ui.Action>();
                    // Poll creation from BCW Admin: Owner only
                    // (server enforces it too).
                    if ("owner".equals(ApiClient.pref(act,
                            "bcw_admin_role"))) {
                        labels.add("Create poll");
                        actions.add(new Ui.Action() {
                            public void run() {
                                act.navShow(new Ui.Factory() {
                                    public Ui.Screen create() {
                                        return Polls.createScreen(
                                            act,
                                            "/api/admin/chat/"
                                                + "public/poll",
                                            sendingListener(act,
                                                screen, anchor,
                                                new MessageAppender() {
                                                    public void append(
                                                            JSONObject m) {
                                                        appendModeration(
                                                            act, screen,
                                                            anchor,
                                                            single(m),
                                                            false);
                                                    }
                                                }));
                                    }
                                });
                            }
                        });
                    }
                    labels.add("View polls");
                    actions.add(new Ui.Action() {
                        public void run() {
                            act.navShow(new Ui.Factory() {
                                public Ui.Screen create() {
                                    return Polls.listScreen(act,
                                        "/api/admin/chat/public/polls",
                                        "/api/admin/polls/");
                                }
                            });
                        }
                    });
                    labels.add("Search");
                    actions.add(new Ui.Action() {
                        public void run() {
                            act.navShow(new Ui.Factory() {
                                public Ui.Screen create() {
                                    return adminPublicSearch(act);
                                }
                            });
                        }
                    });
                    if (ApiClient.can(act, "chatModeration")) {
                        labels.add(
                            clearUsersBtn[0].getText().toString());
                        actions.add(new Ui.Action() {
                            public void run() {
                                clearUsersBtn[0].performClick();
                            }
                        });
                        labels.add(clearBtn[0].getText().toString());
                        actions.add(new Ui.Action() {
                            public void run() {
                                clearBtn[0].performClick();
                            }
                        });
                    }
                    ChatOptions.show(act, "More options",
                        labels.toArray(new String[0]),
                        actions.toArray(new Ui.Action[0]));
                }
            });
        moreBtn.setContentDescription("More options");
        screen.setHeaderRight(moreBtn);
        // Writing box fixed at the bottom, Attach at its left,
        // one Voice/Send button at its right, like Public chat.
        final EditText compose = Ui.makeField(act,
            "Write in Public chat", Ui.INPUT_MULTILINE);
        compose.setHint("Write message, or Add caption "
            + "then Attach");
        compose.setMinLines(1);
        compose.setMaxLines(4);
        final VoiceNote[] voiceHolder = new VoiceNote[1];
        final Button[] sendBtn = new Button[1];
        final Runnable[] refreshBtn = new Runnable[1];
        refreshBtn[0] = new Runnable() {
            public void run() {
                // No label change during press-and-hold:
                // TalkBack must not speak during the hold.
                if (voiceHolder[0] != null
                        && voiceHolder[0].isHoldRecording()) {
                    return;
                }
                String label = "Send message";
                if (voiceHolder[0] != null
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
        sendBtn[0] = Ui.barButton(act, VoiceNote.VOICE_LABEL,
                new Ui.Action() {
            public void run() {
                String text = compose.getText().toString().trim();
                if (text.isEmpty() && voiceHolder[0] != null) {
                    voiceHolder[0].composeAction();
                    refreshBtn[0].run();
                    return;
                }
                if (text.isEmpty()) {
                    screen.err("Write a message first.");
                    compose.requestFocus();
                    return;
                }
                compose.setText("");
                compose.requestFocus();
                sendOptimisticAdminPublic(act, screen, anchor,
                    text);
            }
        });
        {
            android.widget.LinearLayout bar =
                new android.widget.LinearLayout(act);
            bar.setOrientation(
                android.widget.LinearLayout.VERTICAL);
            bar.setBackgroundColor(Ui.bgColor(act));
            android.widget.LinearLayout composeRow =
                Ui.barRow(act);
            if (Attachments.visible(act,
                    FeatureStates.CHAT_FILES_PUBLIC)) {
                Button attachBtn = Attachments.button(act, screen,
                    "/api/admin/chat/public/attach",
                    FeatureStates.CHAT_FILES_PUBLIC,
                    new Attachments.CaptionSource() {
                        public String caption() {
                            String text = compose.getText()
                                .toString().trim();
                            compose.setText("");
                            return text;
                        }
                    },
                    sendingListener(act, screen, anchor,
                        new MessageAppender() {
                            public void append(
                                    JSONObject message) {
                                appendModeration(act, screen,
                                    anchor, single(message),
                                    false);
                            }
                        }));
                composeRow.addView(attachBtn,
                    Ui.barParams(act, 0.55f));
            }
            composeRow.addView(compose, Ui.barParams(act, 2f));
            composeRow.addView(sendBtn[0],
                Ui.barParams(act, 0.7f));
            bar.addView(composeRow);
            screen.bottomBar = bar;
        }
        final VoiceNote voice = VoiceNote.addTo(act, screen,
            "/api/admin/chat/public/voice",
            new VoiceNote.SentListener() {
                // VoiceNote shows the optimistic playable own
                // message while it uploads; no duplicate line.
                public void onSending(long durationMs) {}
                public void onSendFailed(String message) {}
                public void onSent(JSONObject message) {
                    if (message != null && message.length() > 0) {
                        appendModeration(act, screen, anchor,
                            single(message), false);
                    }
                    refreshBtn[0].run();
                }
            });
        voiceHolder[0] = voice;
        voice.setComposeRefresh(refreshBtn[0]);
        voice.bindComposeButton(sendBtn[0]);
        voice.setOptimisticAnchor(anchor);
        refreshBtn[0].run();
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        ThreadState state = new ThreadState();
        state.anchor = anchor;
        state.olderBtn = olderBtn[0];
        threadState.put(screen, state);
        screen.info("Loading. Please wait.");
        ApiClient.get(act, "/api/admin/chat/public", true, new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                if (!act.isCurrent(screen)) return;
                appendModeration(act, screen, anchor,
                    ApiClient.arr(data, "messages"), false);
                java.util.List<View> pendingItems =
                    Attachments.renderPending(act, screen,
                        anchor, null,
                        new String[]{
                            "/api/admin/chat/public/send",
                            "/api/admin/chat/public/attach",
                            "/api/admin/chat/public/voice",
                            "/api/admin/chat/public/poll"},
                        pendingAppender(new MessageAppender() {
                            public void append(
                                    JSONObject message) {
                                appendModeration(act, screen,
                                    anchor, single(message),
                                    false);
                            }
                        }));
                paintOnlineInChat(onlineView, data);
                state.hasOlder = ApiClient.b(data, "hasOlder");
                olderBtn[0].setVisibility(state.hasOlder ? View.VISIBLE : View.GONE);
                if (state.seen.isEmpty()
                        && pendingItems.isEmpty()) {
                    android.widget.TextView empty = Ui.lineText(act,
                        "No messages yet. Write the first message.");
                    state.emptyView = empty;
                    screen.insertAt(screen.root.indexOfChild(anchor), empty);
                }
                screen.info("");
                // Open at the first unread message, like
                // the public app (owner order 2026-12-22:
                // this screen used to open at the first
                // message). Unread is measured from the
                // later of the server seenSeq (the linked
                // member's read mark, shared with the
                // public app) and this phone's saved mark.
                // No unread: bottom, writing box.
                long localSeenSeq = 0;
                try {
                    localSeenSeq = Long.parseLong(ApiClient.pref(
                        act, "bcw_chat_seen_public"));
                } catch (Exception ignored) {}
                long seenSeq = Math.max(localSeenSeq,
                    data.optLong("seenSeq", 0));
                // seenSeq 0: nothing read yet, so the first
                // other member's message IS the first unread.
                View target = null;
                for (java.util.Map.Entry<Long, View> e
                        : state.otherSeqViews.entrySet()) {
                    if (e.getKey() > seenSeq) {
                        target = e.getValue();
                        break;
                    }
                }
                long mark = Math.max(state.lastSeq, seenSeq);
                if (mark > localSeenSeq) {
                    ApiClient.putPref(act, "bcw_chat_seen_public",
                        String.valueOf(mark));
                }
                if (target == null) act.scrollToBottom();
                PublicScreens.focusChatTarget(act, screen,
                    target != null
                        ? PublicScreens.firstMessageStop(target)
                        : compose);
                postAdminSeen(act, ApiClient.body(
                    "room", "public", "seq", state.lastSeq),
                    state.lastSeq);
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
                                paintOnlineInChat(onlineView, data);
                            }
                            public void onError(ApiClient.ApiException e) {
                                /* silent retry */
                            }
                        });
                }
                handler.postDelayed(poll[0],
                    PushClient.chatPollIntervalMs(act, 10000));
            }
        };
        handler.postDelayed(poll[0],
                    PushClient.chatPollIntervalMs(act, 10000));
        screen.onHide = new Runnable() {
            public void run() {
                // Leaving: everything loaded counts as
                // seen on the server too. No UI.
                postAdminSeen(act, ApiClient.body(
                    "room", "public", "seq", state.lastSeq),
                    state.lastSeq);
                state.stopped = true;
                handler.removeCallbacks(poll[0]);
                threadState.remove(screen);
            }
        };
        screen.onResume = new Runnable() {
            public void run() {
                // Fetch on resume always (push or no push); the
                // repeating poll slows while push is active.
                state.stopped = false;
                Attachments.flushPending(act);
                threadState.put(screen, state);
                handler.removeCallbacks(poll[0]);
                handler.postDelayed(poll[0],
                    PushClient.chatPollIntervalMs(act, 10000));
                if (state.lastSeq > 0) {
                    ApiClient.get(act,
                        "/api/admin/chat/public?after=" + state.lastSeq,
                        true, new ApiClient.Callback() {
                            public void onOk(JSONObject data) {
                                if (state.stopped
                                        || !act.isCurrent(screen)) {
                                    return;
                                }
                                appendModeration(act, screen, anchor,
                                    ApiClient.arr(data, "messages"),
                                    true);
                            }
                            public void onError(
                                    ApiClient.ApiException e) {
                                /* silent; poll retries */
                            }
                        });
                }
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
            final String name = firstNonEmpty(ApiClient.s(m, "name"),
                "Member");
            String replyBody = ApiClient.s(m, "replyToBody");
            String replyName = ApiClient.s(m, "replyToName");
            String quote = replyBody.trim().isEmpty() ? ""
                : "Reply to "
                    + (replyName.isEmpty() ? "Member" : replyName)
                    + ": \""
                    + (replyBody.trim().length() > 160
                        ? replyBody.trim().substring(0, 160) + "..."
                        : replyBody.trim())
                    + "\". Message: ";
            String tagLabel = ApiClient.s(m, "adminTagLabel");
            JSONObject attach = ApiClient.obj(m, "attachment");
            String attachText = "";
            if (attach.length() > 0) {
                String kind = ApiClient.s(attach, "kind");
                attachText = "poll".equals(kind)
                    ? "Poll: " + ApiClient.s(attach, "name") + ". "
                    : Attachments.label(m) + ". ";
            }
            final long voiceDurationMs =
                m.optLong("audioDurationMs",
                    m.optLong("durationMs", 0));
            if (attach.length() == 0 && VoiceNote.isVoice(m)) {
                attachText = "Voice message, "
                    + VoiceNote.durationText(voiceDurationMs)
                    + ". ";
            }
            final String labelRest =
                (tagLabel.isEmpty() ? "" : ", " + tagLabel)
                + ", "
                + ApiClient.fmtDate(ApiClient.s(m, "createdAt"))
                + ": " + quote + attachText
                + ApiClient.s(m, "body");
            final String presenceSuffix = Presence.suffix(m);
            final boolean[] muted = {ApiClient.b(m, "muted")};
            final android.widget.TextView line = Ui.lineText(act, "");
            // One swipe stop; long press for Copy / Delete for
            // everyone / Mute. No per-message buttons to swipe past.
            final Runnable paintLine = new Runnable() {
                public void run() {
                    line.setText(ChatOptions.hint(name
                        + presenceSuffix
                        + (muted[0] ? ", muted in public chat" : "")
                        + labelRest));
                }
            };
            paintLine.run();
            final String messageId = ApiClient.s(m, "id");
            final String authorId = ApiClient.s(m, "userId");
            final String body = ApiClient.s(m, "body");
            final View[] blockHolder = new View[1];
            ChatOptions.attach(line, new Ui.Action() {
                public void run() {
                    // Delete-for-everyone + mute are chat
                    // moderation rights (Owner always); without
                    // the right only Copy shows, matching the
                    // server (audit 2026-12-24: both used to
                    // show to every Admin and then fail).
                    if (!ApiClient.can(act, "chatModeration")) {
                        ChatOptions.show(act, "Message options",
                            new String[]{"Copy message"},
                            new Ui.Action[]{new Ui.Action() {
                                public void run() {
                                    ChatOptions.copy(act, screen,
                                        body);
                                }
                            }});
                        return;
                    }
                    ChatOptions.show(act, "Message options",
                        new String[] {
                            "Copy message",
                            "Delete message for everyone",
                            (muted[0] ? "Unmute in public chat, "
                                : "Mute in public chat, ") + name,
                        },
                        new Ui.Action[] {
                            new Ui.Action() {
                                public void run() {
                                    ChatOptions.copy(act, screen,
                                        body);
                                }
                            },
                            new Ui.Action() {
                                public void run() {
                                    ChatOptions.confirmDelete(act,
                                        "Delete message for "
                                            + "everyone?",
                                        "This message from " + name
                                            + " will be deleted for "
                                            + "everyone, including "
                                            + "from hosting. This "
                                            + "cannot be undone.",
                                        "Delete for everyone",
                                        new Ui.Action() {
                                            public void run() {
                                                ChatOptions
                                                    .deleteMessage(act,
                                                        screen,
                                                        "/api/admin/chat"
                                                            + "/public/"
                                                            + ApiClient
                                                                .enc(messageId)
                                                            + "/delete",
                                                        blockHolder[0] == null
                                                            ? line
                                                            : blockHolder[0]);
                                            }
                                        });
                                }
                            },
                            new Ui.Action() {
                                public void run() {
                                    String path =
                                        "/api/admin/chat/users/"
                                            + ApiClient.enc(authorId)
                                            + (muted[0] ? "/unmute"
                                                : "/mute");
                                    ApiClient.post(act, path,
                                        new JSONObject(),
                                        new ApiClient.Callback() {
                                        public void onOk(
                                                JSONObject data) {
                                            muted[0] = ApiClient.b(
                                                data, "muted");
                                            paintLine.run();
                                            String msg = ApiClient.s(
                                                data, "message");
                                            screen.ok(msg.isEmpty()
                                                ? (muted[0]
                                                    ? "Muted in public "
                                                        + "chat, " + name
                                                    : "Unmuted in "
                                                        + "public chat, "
                                                        + name)
                                                : msg);
                                        }
                                        public void onError(
                                                ApiClient.ApiException
                                                    e) {
                                            if (!handle401(act, e)) {
                                                screen.err(
                                                    e.getMessage());
                                            }
                                        }
                                    });
                                }
                            },
                        });
                }
            });
            // Voice messages get the same three swipes as
            // every chat (message, Play only, progress) and
            // auto-download in the background on render.
            // Attachments tap to download/open like Public
            // chat. (Server routes for admin public-chat
            // audio/attachment download must exist for these
            // paths; see handoff note.)
            View blockView = line;
            if (VoiceNote.isVoice(m)
                    && !Attachments.hasAttachment(m)) {
                android.widget.LinearLayout voiceBlock =
                    new android.widget.LinearLayout(act);
                voiceBlock.setOrientation(
                    android.widget.LinearLayout.VERTICAL);
                voiceBlock.addView(line, topParams(act, 10));
                VoiceNote.addMessageButtons(act, screen,
                    voiceBlock,
                    "voice message from " + name + ", "
                        + ApiClient.fmtDate(
                            ApiClient.s(m, "createdAt")) + ", "
                        + VoiceNote.durationText(
                            voiceDurationMs),
                    "/api/admin/chat/public/messages/"
                        + ApiClient.enc(messageId) + "/audio",
                    voiceDurationMs,
                    m.optLong("audioSizeBytes",
                        m.optLong("sizeBytes", 0)),
                    line,
                    name + presenceSuffix
                        + (muted[0]
                            ? ", muted in public chat" : "")
                        + labelRest,
                    null);
                blockView = voiceBlock;
            } else if (Attachments.hasAttachment(m)) {
                line.setClickable(true);
                line.setOnClickListener(
                        new View.OnClickListener() {
                    public void onClick(View v) {
                        JSONObject a = ApiClient.obj(m,
                            "attachment");
                        String kind = ApiClient.s(a, "kind");
                        if ("contact".equals(kind)) {
                            Attachments.contactOptions(act,
                                screen, m);
                        } else if ("poll".equals(kind)) {
                            screen.info("Open this poll from "
                                + "More options, View polls.");
                        } else if (ApiClient.b(a, "expired")) {
                            screen.info("This file has expired. "
                                + "Please ask the sender to "
                                + "send it again.");
                        } else {
                            Attachments.downloadAndOpen(act,
                                screen,
                                "/api/admin/chat/public/"
                                    + "messages/"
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
                    mediaBlock.addView(line, topParams(act, 10));
                    Attachments.addOpenButton(act, screen,
                        mediaBlock, m,
                        "/api/admin/chat/public/messages/"
                            + ApiClient.enc(messageId)
                            + "/attachment");
                    blockView = mediaBlock;
                }
            }
            final View block = blockView;
            blockHolder[0] = block;
            state.messageViews.add(block);
            if (seq > 0 && !ApiClient.b(m, "mine")) {
                state.otherSeqViews.put(seq, block);
            }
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
        screen.line("Email provider: Gmail, selected. "
            + "Paste your Gmail App Password here once and tap Save. "
            + "Registration and password codes will then be sent by the "
            + "server from bcw786@gmail.com, even when your phone is off "
            + "or your internet is closed. The saved password is never "
            + "shown here, and leaving the field empty never erases it. "
            + "Never send this password to anyone in chat.");
        screen.line("Resend provider, coming later. It needs your own "
            + "domain first, so Gmail is the working choice now.");
        final EditText keyInput = screen.field(
            "Gmail App Password, 16 letters, paste it here",
            Ui.INPUT_PASSWORD,
            "Create it at myaccount.google.com/apppasswords after "
            + "turning on 2-Step Verification. Leave empty to keep "
            + "the saved password.");
        final EditText senderInput = screen.field(
            "Sender email, mail is sent from this address", Ui.INPUT_EMAIL,
            "Keep bcw786@gmail.com. This must be the same Gmail "
            + "account whose App Password you saved.");
        final EditText senderNameInput = screen.field(
            "Sender name, shown with the email", Ui.INPUT_TEXT,
            "For example BCW Tools Pro.");
        final boolean[] autoPw = {true};
        final boolean[] waBtnOn = {true};
        final Button[] autoBtn = new Button[1];
        autoBtn[0] = screen.button(
            "Automatic Gmail password help, On. Tap to turn Off",
            new Ui.Action() { public void run() {
                autoPw[0] = !autoPw[0];
                autoBtn[0].setText("Automatic Gmail password help, "
                    + (autoPw[0] ? "On. Tap to turn Off"
                        : "Off. Tap to turn On"));
                autoBtn[0].setContentDescription(autoBtn[0].getText());
            }});
        final Button[] waToggleBtn = new Button[1];
        waToggleBtn[0] = screen.button(
            "WhatsApp manual button in password help, On. Tap to turn Off",
            new Ui.Action() { public void run() {
                waBtnOn[0] = !waBtnOn[0];
                waToggleBtn[0].setText(
                    "WhatsApp manual button in password help, "
                    + (waBtnOn[0] ? "On. Tap to turn Off"
                        : "Off. Tap to turn On"));
                waToggleBtn[0].setContentDescription(
                    waToggleBtn[0].getText());
            }});
        screen.placeStatus();
        final Button[] saveBtn = new Button[1];
        saveBtn[0] = screen.button("Save", new Ui.Action() {
            public void run() {
                String key = keyInput.getText().toString().trim();
                saveBtn[0].setEnabled(false);
                screen.info("Saving, please wait");
                ApiClient.post(act, "/api/admin/email-settings",
                    ApiClient.body("emailProvider", "gmail",
                        "autoPasswordHelp", autoPw[0],
                        "whatsappButton", waBtnOn[0],
                        "gmailAppPassword", key,
                        "senderName", senderNameInput.getText().toString().trim(),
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
                                ? "Gmail accepted the test email. Accepted is not "
                                    + "the same as seen in Inbox. Wait one minute, "
                                    + "then check Inbox and Spam."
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
                    String senderName = ApiClient.s(
                        ApiClient.obj(data, "email"), "senderName");
                    if (!senderName.isEmpty()) {
                        senderNameInput.setText(senderName);
                    }
                    JSONObject em = ApiClient.obj(data, "email");
                    if (em.has("autoPasswordHelp")) {
                        autoPw[0] = ApiClient.b(em, "autoPasswordHelp");
                        autoBtn[0].setText("Automatic Gmail password help, "
                            + (autoPw[0] ? "On. Tap to turn Off"
                                : "Off. Tap to turn On"));
                        autoBtn[0].setContentDescription(
                            autoBtn[0].getText());
                    }
                    if (em.has("whatsappButton")) {
                        waBtnOn[0] = ApiClient.b(em, "whatsappButton");
                        waToggleBtn[0].setText(
                            "WhatsApp manual button in password help, "
                            + (waBtnOn[0] ? "On. Tap to turn Off"
                                : "Off. Tap to turn On"));
                        waToggleBtn[0].setContentDescription(
                            waToggleBtn[0].getText());
                    }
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
            ? "Gmail email is set up. Now send a test email; it will "
                + "go to your admin email."
            : "Email is not set up yet. Paste your Gmail App Password "
                + "and tap Save.";
    }


    // ---------- YouTube client maintenance (Owner only,
    // hidden/advanced: reached only from BCW Live Studio in
    // Feature control; no separate Admin dashboard entry) ----------
    // Google Cloud project, consent screen and test users are
    // Owner actions in Google Cloud Console. Android client-side
    // access needs no Web client, client secret or billing. BCW
    // Admin stores only the Android client ID (not a secret, kept
    // here so the server can verify tokens were issued to BCW's
    // Android client) and the Testing/Production mode. It does
    // not manage Google's test user list.
    public static Ui.Screen youtubeSettings(
            final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act,
            "Advanced setup details");
        // Plain status first (owner 2026-12-26: the old
        // separate settings screen was confusing). The
        // Testing/Production choice now lives with BCW Live
        // Studio in Feature control; this hidden screen is
        // only technical client maintenance, closed below.
        // Endpoints and Owner-only backend checks unchanged.
        final android.widget.TextView statusLine = screen.line(
            "Status: checking the saved YouTube Connect "
            + "settings. Please wait a moment.");
        screen.line("Owner only. This is for Connect YouTube "
            + "channel in BCW Live Studio.");
        screen.placeStatus();
        final android.widget.LinearLayout advancedBox =
            new android.widget.LinearLayout(act);
        advancedBox.setOrientation(
            android.widget.LinearLayout.VERTICAL);
        advancedBox.setVisibility(View.GONE);
        final boolean[] advancedOpen = {false};
        final Button[] advancedBtn = new Button[1];
        advancedBtn[0] = screen.button(
            "Advanced setup details, closed. Tap to open only "
            + "if setup must be changed or checked",
            new Ui.Action() {
                public void run() {
                    advancedOpen[0] = !advancedOpen[0];
                    advancedBox.setVisibility(advancedOpen[0]
                        ? View.VISIBLE : View.GONE);
                    String label = advancedOpen[0]
                        ? "Advanced setup details, open. "
                            + "Tap to close"
                        : "Advanced setup details, closed. "
                            + "Tap to open only if setup must "
                            + "be changed or checked";
                    advancedBtn[0].setText(label);
                    advancedBtn[0].setContentDescription(label);
                    screen.announce(advancedOpen[0]
                        ? "Advanced setup details opened below. "
                            + "In normal use, do not change "
                            + "anything there."
                        : "Advanced setup details closed.");
                }
            });
        screen.add(advancedBox, 6);
        addSub(act, advancedBox, "Advanced setup details");
        addLine(act, advancedBox,
            "In normal use, do not change anything here. "
            + "The copy buttons below are only for Google "
            + "Cloud setup: each one copies one value so it "
            + "can be pasted into Google Cloud Console. "
            + "No Web client, client secret or billing is "
            + "needed: Google recognises the Android app by "
            + "its package name and signing certificate.");
        addLine(act, advancedBox,
            "Google Testing: only test users you add "
            + "yourself in Google Cloud Console can connect. "
            + "Their connection expires about 7 days after "
            + "consent. The project allows 100 test users in "
            + "its whole lifetime; removing one does not "
            + "free a slot. BCW Admin cannot add or remove "
            + "Google test users.");
        final String packageName =
            "com.blindcommunicationworld.bcwtoolspro";
        final String sha1 =
            "D3:D4:80:EE:5A:2A:B1:82:0E:3C:41:AF:C7:39:A4:03:"
            + "C0:94:4D:55";
        final String scope =
            "https://www.googleapis.com/auth/youtube.force-ssl";
        addLine(act, advancedBox,
            "Package name for the Google Cloud Android "
            + "client: " + packageName);
        addButton(act, advancedBox,
            "Copy package name for Google Cloud Android "
            + "client",
            new Ui.Action() {
                public void run() {
                    copy(act, screen, packageName,
                        "Package name copied. Paste it in "
                        + "Google Cloud Console where it asks "
                        + "for the package name.");
                }
            });
        addLine(act, advancedBox,
            "Signing SHA-1 for the Google Cloud Android "
            + "client, for the current BCW Tools Pro APK: "
            + sha1 + ". If a future Play Store signing "
            + "certificate is different, add another Android "
            + "OAuth client with that SHA-1 in the same "
            + "Google project.");
        addButton(act, advancedBox,
            "Copy signing SHA-1 for Google Cloud Android "
            + "client",
            new Ui.Action() {
                public void run() {
                    copy(act, screen, sha1,
                        "Signing SHA-1 copied. Paste it in "
                        + "Google Cloud Console where it asks "
                        + "for the SHA-1 certificate "
                        + "fingerprint.");
                }
            });
        addLine(act, advancedBox,
            "YouTube permission scope to request: " + scope);
        addButton(act, advancedBox,
            "Copy YouTube permission scope for Google Cloud",
            new Ui.Action() {
                public void run() {
                    copy(act, screen, scope,
                        "YouTube permission scope copied. "
                        + "Paste it in Google Cloud Console "
                        + "where it asks for the scope.");
                }
            });
        android.widget.TextView clientLabel =
            Ui.lineText(act, "Android OAuth client ID");
        clientLabel.setTypeface(
            android.graphics.Typeface.DEFAULT_BOLD);
        clientLabel.setTextSize(16);
        advancedBox.addView(clientLabel, topParams(act, 18));
        android.widget.TextView clientHint = Ui.lineText(act,
            "Copy it from Google Cloud Console, Clients, the "
            + "Android client. It ends with "
            + ".apps.googleusercontent.com. It is not a "
            + "secret, and no client secret is needed.");
        clientHint.setTextSize(15);
        clientHint.setTag("bcw_muted");
        advancedBox.addView(clientHint, topParams(act, 4));
        final EditText clientIdInput = new EditText(act);
        clientIdInput.setInputType(Ui.INPUT_TEXT);
        clientIdInput.setTextSize(18);
        clientIdInput.setMinHeight(Ui.dp(act, 56));
        clientIdInput.setContentDescription(
            "Android OAuth client ID");
        clientIdInput.setSoundEffectsEnabled(true);
        clientIdInput.setSingleLine(true);
        advancedBox.addView(clientIdInput, topParams(act, 4));
        addButton(act, advancedBox,
            "Copy Android client ID shown in the box above",
            new Ui.Action() {
                public void run() {
                    String clientId = clientIdInput.getText()
                        .toString().trim();
                    if (clientId.isEmpty()) {
                        screen.err("No Android client ID is "
                            + "shown in the box above yet, so "
                            + "there is nothing to copy.");
                        return;
                    }
                    copy(act, screen, clientId,
                        "Android client ID copied.");
                }
            });
        final Button[] saveBtn = new Button[1];
        saveBtn[0] = addButton(act, advancedBox,
            "Save Android client ID", new Ui.Action() {
            public void run() {
                saveBtn[0].setEnabled(false);
                screen.info("Saving, please wait");
                ApiClient.post(act,
                    "/api/admin/youtube-settings",
                    // Client only: the saved Testing/
                    // Production mode is not sent, so the
                    // backend keeps it exactly as chosen in
                    // Feature control.
                    ApiClient.body(
                        "androidClientId", clientIdInput.getText()
                            .toString().trim()),
                    new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            saveBtn[0].setEnabled(true);
                            statusLine.setText(
                                plainYouTubeStatus(data));
                            screen.ok("Saved. "
                                + describeYouTube(data));
                        }
                        public void onError(
                                ApiClient.ApiException e) {
                            saveBtn[0].setEnabled(true);
                            if (!handle401(act, e)) {
                                screen.err(e.getMessage());
                            }
                        }
                    });
            }
        });
        addButton(act, advancedBox,
            "Open Google Cloud Console",
            new Ui.Action() {
                public void run() {
                    try {
                        act.startActivity(new Intent(
                            Intent.ACTION_VIEW, Uri.parse(
                                "https://console.cloud.google.com/")));
                    } catch (Exception e) {
                        screen.err("No browser was found to open "
                            + "Google Cloud Console.");
                    }
                }
            });
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        ApiClient.get(act, "/api/admin/youtube-settings", true,
            new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    if (!act.isCurrent(screen)) return;
                    JSONObject yt =
                        ApiClient.obj(data, "youtube");
                    String clientId =
                        ApiClient.s(yt, "androidClientId");
                    if (!clientId.isEmpty()) {
                        clientIdInput.setText(clientId);
                    }
                    statusLine.setText(plainYouTubeStatus(data));
                }
                public void onError(ApiClient.ApiException e) {
                    if (!act.isCurrent(screen)) return;
                    if (!handle401(act, e)) {
                        statusLine.setText(
                            "Status: the saved YouTube Connect "
                            + "settings could not be checked. "
                            + "In normal use, do not change "
                            + "anything here.");
                        screen.err(e.getMessage());
                    }
                }
            });
        return screen;
    }

    /** One plain status line for the top of the screen:
     *  mode, whether the client is saved, and whether the
     *  Owner needs to do anything. No technical values. */
    private static String plainYouTubeStatus(JSONObject data) {
        JSONObject yt = ApiClient.obj(data, "youtube");
        String modeName = "production".equals(
            ApiClient.s(yt, "mode")) ? "Production" : "Testing";
        boolean clientSaved =
            !ApiClient.s(yt, "androidClientId").isEmpty();
        if (ApiClient.b(yt, "configured")) {
            return "Status: " + modeName
                + ". The client is saved. In normal use, you "
                + "do not need to do anything on this screen.";
        }
        if (clientSaved) {
            return "Status: " + modeName
                + ". The client is saved, but setup is not "
                + "complete on the server yet. In normal use, "
                + "do not change anything here.";
        }
        return "Status: " + modeName
            + ". The client is not saved yet. Open Advanced "
            + "setup details below only to finish setup.";
    }

    private static String describeYouTube(JSONObject data) {
        String msg = ApiClient.s(data, "message");
        String plain = plainYouTubeStatus(data);
        if (msg != null
                && msg.contains("may need to reconnect")) {
            return plain + " The Android client ID changed, "
                + "so people already connected may need to "
                + "reconnect.";
        }
        return plain;
    }

    // ---------- announcements / settings ----------
    /** The values this screen paints, in one comparable
     *  list: announcement title and body, email
     *  verification, VPN, and the two community modes. */
    private static String[] settingsValues(JSONObject data) {
        JSONObject s = ApiClient.obj(data, "settings");
        return new String[]{
            ApiClient.s(s, "announcementTitle"),
            ApiClient.s(s, "announcementBody"),
            (!s.has("emailVerificationEnabled")
                || ApiClient.b(s, "emailVerificationEnabled"))
                ? "on" : "off",
            ApiClient.b(s, "allowVpn") ? "on" : "off",
            communityMode(
                ApiClient.s(s, "communityWhatsappMode")),
            communityMode(
                ApiClient.s(s, "communityYoutubeMode")),
        };
    }
    private static Ui.Screen settingsLoadedValues(
            MainActivity act, String[] values) {
        return settingsLoaded(act, values[0], values[1],
            "on".equals(values[2]), "on".equals(values[3]),
            values[4], values[5]);
    }

    public static Ui.Screen settings(final MainActivity act) {
        // Cached-first (owner order 2026-12-22): paint the
        // full settings screen at once from the last known
        // values, then refresh behind it. The screen is
        // replaced only if the fresh announcement,
        // verification, VPN or community values really
        // differ, so swipe focus is never thrown away for
        // nothing. No cached copy yet: the old loading
        // screen, with Feature control and Extra controls
        // reachable while it loads.
        JSONObject cachedSettings =
            ApiClient.cached(act, "/api/admin/settings");
        final String[] paintedValues = cachedSettings == null
            ? null : settingsValues(cachedSettings);
        final Ui.Screen screen = paintedValues == null
            ? new Ui.Screen(act, "Announcements and settings")
            : settingsLoadedValues(act, paintedValues);
        if (paintedValues == null) screen.loading();
        ApiClient.get(act, "/api/admin/settings", true, new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                if (!act.isCurrent(screen)) return;
                String[] values = settingsValues(data);
                if (paintedValues != null
                        && java.util.Arrays.equals(
                            paintedValues, values)) {
                    return;
                }
                act.replaceCurrent(
                    settingsLoadedValues(act, values));
            }
            public void onError(ApiClient.ApiException e) {
                if (!act.isCurrent(screen)) return;
                if (handle401(act, e)) return;
                if (paintedValues != null) {
                    // Last known settings stay on screen;
                    // say plainly they could not refresh.
                    screen.err("Settings could not load "
                        + "fresh. Showing the last known "
                        + "settings. " + e.getMessage());
                    return;
                }
                // Never trap the owner on a loading screen: show
                // the settings screen with last known choices so
                // Feature control stays reachable, and say plainly
                // that fresh settings could not load.
                Ui.Screen fresh = settingsLoaded(act, "", "",
                    true, false, "off", "off");
                act.replaceCurrent(fresh);
                fresh.err("Settings could not load fresh. "
                    + e.getMessage()
                    + " Feature control below still opens.");
            }
        });
        if (paintedValues == null) {
            screen.placeStatus();
            if (ApiClient.can(act, "manageFeatureControl")) {
                screen.button("Feature control. Tools and app features, "
                        + "on, off or hidden", new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return featureControl(act);
                            }
                        });
                    }
                });
            }
            if (ApiClient.can(act, "manageExtraControls")) {
                screen.button("Extra controls. Small on, off, limit, text, "
                        + "order and style controls", new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return extraControls(act);
                            }
                        });
                    }
                });
            }
            screen.button("Back", new Ui.Action() {
                public void run() { act.navBack(); }
            });
        }
        return screen;
    }
    /** Community section mode: off (Coming soon), on, or hidden. */
    private static String communityMode(String value) {
        if ("on".equals(value) || "hidden".equals(value)) return value;
        return "off";
    }
    private interface ModePick { void pick(String value); }
    private static Button[] addCommunityModeButtons(
            final Ui.Screen screen, final String sectionLabel,
            final String[] selected, final ModePick pick) {
        final String[][] modes = {
            {"off", sectionLabel + ": Off, Coming soon"},
            {"on", sectionLabel + ": On, users can add"},
            {"hidden", sectionLabel + ": Hidden, not shown"},
        };
        final Button[] btns = new Button[modes.length];
        for (int i = 0; i < modes.length; i++) {
            final String value = modes[i][0];
            final String label = modes[i][1];
            btns[i] = screen.button(label, new Ui.Action() {
                public void run() {
                    selected[0] = value;
                    for (int k = 0; k < modes.length; k++) {
                        btns[k].setText(modes[k][1]
                            + (modes[k][0].equals(selected[0])
                                ? ", selected" : ""));
                    }
                    screen.announce(label + ", selected. "
                        + "Tap Save settings to apply.");
                    if (pick != null) pick.pick(value);
                }
            });
            btns[i].setText(label
                + (value.equals(selected[0]) ? ", selected" : ""));
        }
        return btns;
    }

    private static Ui.Screen settingsLoaded(final MainActivity act, String title,
                                            String bodyText, boolean verifyOn,
                                            boolean allowVpn,
                                            String whatsappMode,
                                            String youtubeMode) {
        final Ui.Screen screen = new Ui.Screen(act, "Announcements and settings");
        final boolean owner =
            "owner".equals(ApiClient.pref(act, "bcw_admin_role"));
        final boolean canAnnounce = owner
            || ApiClient.can(act, "manageAnnouncements");
        final EditText annTitle;
        final EditText annBody;
        if (canAnnounce) {
            screen.subheading("Announcement for users");
            annTitle = screen.field("Announcement title", Ui.INPUT_TEXT);
            annTitle.setText(title);
            annBody = screen.field("Announcement message",
                Ui.INPUT_MULTILINE);
            annBody.setText(bodyText);
            screen.hint("Only an announcement you write here "
                + "shows to members. There is no default "
                + "announcement. Clear announcement removes "
                + "it at once.");
            final Button[] clearBtn = new Button[1];
            clearBtn[0] = screen.button("Clear announcement",
                new Ui.Action() {
                    public void run() {
                        Ui.confirm(act,
                            "Clear the announcement? Members "
                            + "will see no announcement.",
                            new Ui.Action() {
                                public void run() {
                                    clearBtn[0].setEnabled(false);
                                    JSONObject payload =
                                        new JSONObject();
                                    try {
                                        payload.put(
                                            "announcementTitle", "");
                                        payload.put(
                                            "announcementBody", "");
                                    } catch (Exception ignored) {}
                                    ApiClient.call(act, "PUT",
                                        "/api/admin/settings",
                                        payload, true,
                                        new ApiClient.Callback() {
                                            public void onOk(
                                                    JSONObject d) {
                                                clearBtn[0]
                                                    .setEnabled(true);
                                                annTitle.setText("");
                                                annBody.setText("");
                                                screen.ok(
                                                    "Announcement "
                                                    + "cleared. "
                                                    + "Members now "
                                                    + "see no "
                                                    + "announcement.");
                                            }
                                            public void onError(
                                                    ApiClient
                                                    .ApiException e) {
                                                clearBtn[0]
                                                    .setEnabled(true);
                                                if (!handle401(act, e)) {
                                                    screen.err(
                                                        e.getMessage());
                                                }
                                            }
                                        });
                                }
                            });
                    }
                });
        } else {
            annTitle = null;
            annBody = null;
        }
        final CheckBox verifyBox;
        final CheckBox vpnBox;
        if (owner) {
            screen.subheading("Email verification");
            verifyBox = screen.check("Email verification", verifyOn);
            screen.hint("The Gmail App Password is set in Email settings, from the main "
                + "admin screen.");
            screen.subheading("VPN for users");
            vpnBox = screen.check("Allow VPN for users", allowVpn);
            screen.hint("Off: BCW Tools Pro does not open while a VPN is on, "
                + "so the real country is known and fake accounts are "
                + "prevented. On: users may use the app with a VPN.");
        } else {
            verifyBox = null;
            vpnBox = null;
        }
        if (owner || ApiClient.can(act, "manageExtraControls")) {
            screen.subheading("Extra controls");
            screen.hint("Small on, off, limit, text, order and style "
                + "controls. Changes apply without an app update. "
                + "Interface changes stay on the phone offline "
                + "after it connects once.");
            screen.button("Extra controls. Small on, off, limit, text, "
                    + "order and style controls", new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return extraControls(act);
                        }
                    });
                }
            });
        }
        if (owner || ApiClient.can(act, "manageFeatureControl")) {
        screen.subheading("Feature control");
        screen.hint("Turn any tool or app feature on, off with a "
            + "Coming soon label, or hidden. This includes the Public "
            + "WhatsApp Groups and YouTube Channels sections.");
        screen.button("Feature control. Tools and app features, "
                + "on, off or hidden", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return featureControl(act);
                    }
                });
            }
        });
        }
        screen.placeStatus();
        final Button[] saveBtn = new Button[1];
        if (canAnnounce || owner) {
        saveBtn[0] = screen.button("Save settings", new Ui.Action() {
            public void run() {
                saveBtn[0].setEnabled(false);
                JSONObject payload = new JSONObject();
                try {
                    if (canAnnounce) {
                        payload.put("announcementTitle",
                            annTitle.getText().toString().trim());
                        payload.put("announcementBody",
                            annBody.getText().toString().trim());
                    }
                    if (owner) {
                        payload.put("emailVerificationEnabled",
                            verifyBox.isChecked());
                        payload.put("allowVpn", vpnBox.isChecked());
                    }
                } catch (Exception ignored) {}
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
        }
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }

    /** Extra controls screen: definitions, current values and
     *  this admin's individual rights all come from the server,
     *  so a new control needs no Admin app update to appear.
     *  Boolean and choice controls save at once; text and number
     *  controls have their own Save button. */
    public static Ui.Screen extraControls(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "Extra controls");
        screen.line("Change small things without an app update. "
            + "Interface order, text and style reach phones when "
            + "they connect once, then stay saved offline.");
        final android.widget.LinearLayout box =
            new android.widget.LinearLayout(act);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        screen.add(box);
        box.addView(Ui.loadingText(act));
        screen.placeStatus();
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        // Cached copy paints first, fresh copy behind it
        // (owner order 2026-12-22): announce only the
        // first paint, or when the number of controls
        // really changed, so the second delivery never
        // steals the announcement or the swipe place
        // for nothing.
        final int[] announcedCount = {-1};
        final String[] paintedRaw = {null};
        ApiClient.get(act, "/api/admin/settings", true,
            new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                if (!act.isCurrent(screen)) return;
                if (data.toString().equals(paintedRaw[0])) {
                    return;
                }
                paintedRaw[0] = data.toString();
                box.removeAllViews();
                JSONArray defs = ApiClient.arr(
                    data, "extraControlDefinitions");
                JSONObject values = ApiClient.obj(data, "extraControls");
                InterfaceConfig.cache(act, values);
                JSONObject rights = ApiClient.obj(
                    data, "extraControlRights");
                String group = "";
                for (int idx = 0; idx < defs.length(); idx++) {
                    JSONObject def = defs.optJSONObject(idx);
                    if (def == null) continue;
                    String g = ApiClient.s(def, "group");
                    if (!g.equals(group)) {
                        group = g;
                        android.widget.TextView h =
                            Ui.lineText(act, group);
                        h.setTextSize(20);
                        h.setTypeface(
                            android.graphics.Typeface.DEFAULT_BOLD);
                        box.addView(h);
                    }
                    addExtraControl(act, screen, box, def, values,
                        rights);
                }
                if (announcedCount[0] != defs.length()) {
                    announcedCount[0] = defs.length();
                    screen.announce("Extra controls, "
                        + defs.length() + " controls.");
                }
            }
            public void onError(ApiClient.ApiException e) {
                if (!act.isCurrent(screen)) return;
                box.removeAllViews();
                if (!handle401(act, e)) screen.err(e.getMessage());
            }
        });
        return screen;
    }
    private static void saveExtraControl(
            final MainActivity act, final Ui.Screen screen,
            final String key, final Object value,
            final String label, final Runnable revert) {
        JSONObject inner = new JSONObject();
        try { inner.put(key, value); } catch (Exception ignored) {}
        ApiClient.call(act, "PUT", "/api/admin/settings",
            ApiClient.body("extraControls", inner), true,
            new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                screen.ok(label + " saved.");
            }
            public void onError(ApiClient.ApiException e) {
                if (revert != null) revert.run();
                if (!handle401(act, e)) screen.err(e.getMessage());
            }
        });
    }
    private static void addExtraControl(
            final MainActivity act, final Ui.Screen screen,
            android.widget.LinearLayout box, final JSONObject def,
            JSONObject values, JSONObject rights) {
        final String key = ApiClient.s(def, "key");
        final String label = ApiClient.s(def, "label");
        final String help = ApiClient.s(def, "help");
        final String type = ApiClient.s(def, "type");
        final boolean allowed = rights.optBoolean(key, false);
        android.widget.TextView helpView = Ui.lineText(act, help);
        helpView.setTextSize(15);
        if (!allowed) {
            android.widget.TextView line = Ui.lineText(act,
                label + ". Not given to you by the Owner. " + help);
            box.addView(line);
            return;
        }
        if ("boolean".equals(type)) {
            final CheckBox check = new CheckBox(act);
            check.setText(label + ". " + help);
            check.setTextSize(17);
            check.setMinHeight(Math.round(52
                * act.getResources().getDisplayMetrics().density));
            check.setSoundEffectsEnabled(true);
            check.setChecked(values.optBoolean(key, false));
            final boolean[] applying = {false};
            check.setOnCheckedChangeListener(
                new android.widget.CompoundButton
                    .OnCheckedChangeListener() {
                public void onCheckedChanged(
                        android.widget.CompoundButton button,
                        final boolean isChecked) {
                    if (applying[0]) return;
                    saveExtraControl(act, screen, key, isChecked,
                        label, new Runnable() {
                        public void run() {
                            applying[0] = true;
                            check.setChecked(!isChecked);
                            applying[0] = false;
                        }
                    });
                }
            });
            box.addView(check);
            return;
        }
        android.widget.TextView title = Ui.lineText(act, label);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        title.setTextSize(17);
        box.addView(title);
        box.addView(helpView);
        if ("choice".equals(type)) {
            JSONArray options = ApiClient.arr(def, "options");
            final String[] selected = {ApiClient.s(values, key)};
            final Button[] btns = new Button[options.length()];
            final String[] optValues = new String[options.length()];
            final String[] optLabels = new String[options.length()];
            for (int i = 0; i < options.length(); i++) {
                JSONObject opt = options.optJSONObject(i);
                if (opt == null) continue;
                final String value = ApiClient.s(opt, "value");
                final String optLabel = ApiClient.s(opt, "label");
                optValues[i] = value;
                optLabels[i] = optLabel;
                btns[i] = Ui.makeButton(act,
                    label + ": " + optLabel
                        + (value.equals(selected[0])
                            ? ", selected" : ""), 0,
                    new Ui.Action() {
                    public void run() {
                        final String before = selected[0];
                        selected[0] = value;
                        for (int k = 0; k < btns.length; k++) {
                            if (btns[k] == null) continue;
                            btns[k].setText(label + ": "
                                + optLabels[k]
                                + (value.equals(optValues[k])
                                    ? ", selected" : ""));
                        }
                        saveExtraControl(act, screen, key, value,
                            label + ": " + optLabel, new Runnable() {
                            public void run() {
                                act.replaceCurrent(extraControls(act));
                            }
                        });
                    }
                });
                box.addView(btns[i]);
            }
            return;
        }
        final EditText field = new EditText(act);
        field.setContentDescription(label);
        field.setTextSize(18);
        field.setMinHeight(Math.round(56
            * act.getResources().getDisplayMetrics().density));
        if ("number".equals(type)) {
            field.setInputType(Ui.INPUT_NUMBER);
            field.setText(String.valueOf(values.optInt(key, 0)));
        } else {
            field.setInputType(Ui.INPUT_TEXT);
            field.setText(ApiClient.s(values, key));
        }
        box.addView(field);
        Button save = Ui.makeButton(act, "Save " + label, 0,
            new Ui.Action() {
            public void run() {
                String raw = field.getText().toString().trim();
                if ("number".equals(type)) {
                    int n;
                    try { n = Integer.parseInt(raw); }
                    catch (Exception e) {
                        screen.err(label + " must be a whole number.");
                        return;
                    }
                    saveExtraControl(act, screen, key, n, label, null);
                } else {
                    saveExtraControl(act, screen, key, raw, label,
                        null);
                }
            }
        });
        box.addView(save);
    }

    /** Staged update release (owner 2026-12-20): a new update goes
     *  to Owner/Admin-tag testers first; ordinary users keep their
     *  version with no update screen. Making it public notifies
     *  everyone and the mandatory update screen appears on open. */
    public static Ui.Screen updateRelease(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "App update release");
        screen.line("A new update is first given to testers only. "
            + "Ordinary users keep using their version normally, "
            + "with no update screen. When you make the update "
            + "public, everyone gets a notification and sees the "
            + "update screen when they open the app.");
        final android.widget.TextView status = screen.line("Loading update stage...");
        ApiClient.get(act, "/api/admin/update-stage", true,
            new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                JSONObject st = ApiClient.obj(data, "updateStage");
                JSONObject pub = st == null ? null : ApiClient.obj(st, "public");
                String stage = pub == null ? "" : ApiClient.s(pub, "stage");
                String ver = pub == null ? "" : ApiClient.s(pub, "versionName");
                status.setText("Public app update " + ver + " is now: "
                    + ("testers".equals(stage)
                        ? "for testers only. Ordinary users do not see it."
                        : "public for everyone."));
            }
            public void onError(ApiClient.ApiException e) {
                status.setText("Update stage could not load. " + e.getMessage());
            }
        });
        screen.button("Make update public for everyone", new Ui.Action() {
            public void run() { setUpdateStage(act, screen, "all"); }
        });
        screen.button("Keep update for testers only", new Ui.Action() {
            public void run() { setUpdateStage(act, screen, "testers"); }
        });
        screen.subheading("Update testers");
        screen.line("Testers get the test update before everyone. "
            + "Owner and Admin team always get it. Search a member "
            + "by name or email and make them a tester, or remove "
            + "a tester below.");
        final android.widget.LinearLayout testerBox =
            new android.widget.LinearLayout(act);
        testerBox.setOrientation(android.widget.LinearLayout.VERTICAL);
        screen.add(testerBox);
        loadTesters(act, screen, testerBox, "");
        final EditText testerSearch = screen.field(
            "Search member by name or email", Ui.INPUT_TEXT);
        screen.searchButton(testerSearch, "Search member", new Ui.Action() {
            public void run() {
                loadTesters(act, screen, testerBox,
                    testerSearch.getText().toString().trim());
            }
        });
        final android.widget.TextView installStatus = screen.line(
            "Install status: not started yet.");
        final android.widget.Button[] installNowBtn =
            new android.widget.Button[1];
        final SelfUpdater.Listener installListener =
            new SelfUpdater.Listener() {
            public void onStatus(String m) {
                installStatus.setText("Install status: " + m);
                screen.announce(m);
            }
            public void onError(String m) {
                installStatus.setText("Install status: " + m);
                screen.err(m);
            }
            public void onReadyToInstall() {
                if (installNowBtn[0] != null) {
                    installNowBtn[0].setEnabled(true);
                    installNowBtn[0].setContentDescription(
                        "Install downloaded public app update now. "
                        + "Download is finished. Tap this if the Android "
                        + "installer did not appear by itself.");
                }
            }
        };
        screen.button("Install public app tester update on this phone",
            new Ui.Action() {
            public void run() {
                if (!SelfUpdater.canInstall(act)) {
                    installStatus.setText("Install status: Android needs "
                        + "your permission first. Tap Open Settings to "
                        + "allow installs, turn on Allow from this source, "
                        + "come back, then tap Install public app tester "
                        + "update on this phone again.");
                    screen.err(installStatus.getText().toString());
                    return;
                }
                installStatus.setText("Install status: downloading "
                    + "the public app tester update on this phone. "
                    + "Please wait on this screen.");
                screen.announce(installStatus.getText().toString());
                JSONObject info = new JSONObject();
                try {
                    info.put("downloadUrl", ApiClient.BASE
                        + "/api/app/apk-file?app=public");
                    info.put("targetPackage",
                        "com.blindcommunicationworld.bcwtoolspro");
                } catch (Exception ignored) {}
                SelfUpdater.downloadAndInstall(act, info, installListener);
            }
        });
        installNowBtn[0] = screen.button(
            "Install downloaded public app update now", new Ui.Action() {
            public void run() {
                if (!SelfUpdater.canInstall(act)) {
                    screen.err("Android needs your permission first. Tap "
                        + "Open Settings to allow installs, turn on Allow "
                        + "from this source, come back, then tap Install "
                        + "downloaded public app update now again.");
                    return;
                }
                SelfUpdater.installDownloaded(act,
                    "com.blindcommunicationworld.bcwtoolspro",
                    installListener);
            }
        });
        installNowBtn[0].setEnabled(false);
        installNowBtn[0].setContentDescription(
            "Install downloaded public app update now. Not ready yet. "
            + "First tap Install public app tester update on this phone "
            + "and wait for the download to finish.");
        screen.button("Open Settings to allow installs", new Ui.Action() {
            public void run() { SelfUpdater.openInstallSettings(act); }
        });
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }

    private static void loadTesters(final MainActivity act,
            final Ui.Screen screen,
            final android.widget.LinearLayout box, String q) {
        String path = "/api/admin/update-testers"
            + (q.isEmpty() ? "" : "?q=" + android.net.Uri.encode(q));
        ApiClient.get(act, path, true, new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                box.removeAllViews();
                org.json.JSONArray testers = ApiClient.arr(data, "testers");
                android.widget.TextView h = Ui.lineText(act,
                    testers == null || testers.length() == 0
                        ? "No separate testers yet."
                        : "Testers, " + testers.length() + ":");
                box.addView(h);
                if (testers != null) for (int i = 0; i < testers.length(); i++) {
                    JSONObject u = testers.optJSONObject(i);
                    if (u == null) continue;
                    final String id = ApiClient.s(u, "id");
                    String label = "Tester: " + ApiClient.s(u, "name")
                        + ", " + ApiClient.s(u, "email");
                    box.addView(Ui.lineText(act, label));
                    android.widget.Button rm = new android.widget.Button(act);
                    rm.setText("Remove tester " + ApiClient.s(u, "name"));
                    rm.setContentDescription(rm.getText());
                    rm.setOnClickListener(new android.view.View.OnClickListener() {
                        public void onClick(android.view.View v) {
                            setTester(act, screen, box, id, false);
                        }
                    });
                    box.addView(rm);
                }
                org.json.JSONArray cands = ApiClient.arr(data, "candidates");
                if (cands != null && cands.length() > 0) {
                    box.addView(Ui.lineText(act, "Search results:"));
                    for (int i = 0; i < cands.length(); i++) {
                        JSONObject u = cands.optJSONObject(i);
                        if (u == null) continue;
                        final String id = ApiClient.s(u, "id");
                        box.addView(Ui.lineText(act, ApiClient.s(u, "name")
                            + ", " + ApiClient.s(u, "email")
                            + (ApiClient.b(u, "isTester") ? ", already a tester" : "")));
                        if (!ApiClient.b(u, "isTester")) {
                            android.widget.Button mk = new android.widget.Button(act);
                            mk.setText("Make tester " + ApiClient.s(u, "name"));
                            mk.setContentDescription(mk.getText());
                            mk.setOnClickListener(new android.view.View.OnClickListener() {
                                public void onClick(android.view.View v) {
                                    setTester(act, screen, box, id, true);
                                }
                            });
                            box.addView(mk);
                        }
                    }
                }
            }
            public void onError(ApiClient.ApiException e) {
                screen.err("Testers could not load. " + e.getMessage());
            }
        });
    }
    private static void setTester(final MainActivity act,
            final Ui.Screen screen,
            final android.widget.LinearLayout box,
            String userId, boolean make) {
        JSONObject body = new JSONObject();
        try { body.put("userId", userId); body.put("make", make); }
        catch (Exception ignored) {}
        ApiClient.post(act, "/api/admin/update-testers", body,
            new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                screen.announce(ApiClient.s(data, "message"));
                loadTesters(act, screen, box, "");
            }
            public void onError(ApiClient.ApiException e) {
                screen.err(e.getMessage());
            }
        });
    }
    private static void setUpdateStage(final MainActivity act,
            final Ui.Screen screen, final String stage) {
        JSONObject body = new JSONObject();
        try { body.put("app", "public"); body.put("stage", stage); }
        catch (Exception ignored) {}
        ApiClient.post(act, "/api/admin/update-stage", body,
            new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                screen.announce(ApiClient.s(data, "message"));
                act.replaceCurrent(updateRelease(act));
            }
            public void onError(ApiClient.ApiException e) {
                screen.err(e.getMessage());
            }
        });
    }

    // ---------- feature control ----------
    /**
     * Feature control, categorised (owner order 2026-12-25):
     * the long list opens as seven categories plus Search all
     * features. A category opens only its own items; each
     * item is one swipe, name and state; tapping it opens
     * On / Off-coming soon / Hidden and the separate
     * For-testers choice, except binary controls where an
     * irrelevant choice is suppressed (Manual account
     * approval and Better reading are On/Off only, with no
     * Hidden; Manual approval, Find a member and the two
     * message-the-Owner controls have no For-testers choice
     * because tester access does not open them). Search
     * matches the feature name, its keywords, its category
     * and its state. Back from an item returns to the same
     * category (or the same search results) with focus back
     * on that item (stable keys below). This is display
     * only: no saved state, default or Right changes, the
     * list paints instantly from the cached states and
     * fresh states repaint quietly; nothing polls.
     *
     * Every FeatureStates.ITEMS key appears exactly once in
     * FEATURE_MAP: {key, category, search keywords}. The
     * same map is written in docs/GUIDEBOOK-UR.md.
     */
    private static final String[] FEATURE_CATEGORIES = {
        "Account and members",
        "Chat and personal messages",
        "Voice, Live Studio and cricket",
        "Community and videos",
        "Reading and accessibility",
        "Tools",
        "Phone, files and sharing",
    };
    private static final String[][] FEATURE_MAP = {
        // Account and members
        {FeatureStates.MANUAL_ACCOUNT_APPROVAL,
            "Account and members",
            "manual approval approve new user waiting "
                + "registration account auto approve"},
        {"online-members-list", "Account and members",
            "online members list who is online presence"},
        {FeatureStates.FRIEND_REQUESTS,
            "Account and members",
            "friend requests friends my friends"},
        {FeatureStates.FIND_MEMBER,
            "Account and members",
            "find search member personal"},
        {"tool:permission-centre", "Account and members",
            "permission centre permissions access"},
        {"tool:password-generator", "Account and members",
            "password generator strong"},
        // Chat and personal messages
        {"public-chat", "Chat and personal messages",
            "public chat group messages"},
        {"public-chat-voice", "Chat and personal messages",
            "voice messages public chat audio note"},
        {FeatureStates.CHAT_FILES_PUBLIC, "Chat and personal messages",
            "send files attach public chat"},
        {FeatureStates.PUBLIC_CHAT_POLLS, "Chat and personal messages",
            "polls vote public chat"},
        {"message-admin-team", "Chat and personal messages",
            "message admin team help support"},
        {FeatureStates.CHAT_FILES_ADMINTEAM,
            "Chat and personal messages",
            "send files attach admin team"},
        {FeatureStates.PERSONAL_MESSAGES,
            "Chat and personal messages",
            "personal private one to one messages inbox"},
        {FeatureStates.CHAT_FILES_PERSONAL,
            "Chat and personal messages",
            "send files attach personal messages"},
        {FeatureStates.CHAT_VOICE_PERSONAL,
            "Chat and personal messages",
            "voice messages personal audio note"},
        {FeatureStates.MESSAGE_OWNER_VOICE,
            "Chat and personal messages",
            "voice messages owner audio"},
        {FeatureStates.MESSAGE_OWNER_FILES,
            "Chat and personal messages",
            "send files attach owner"},
        // Voice, Live Studio and cricket
        {"live-voice-room", "Voice, Live Studio and cricket",
            "live voice room seats talk"},
        {FeatureStates.VOICE_ROOM_CREATE,
            "Voice, Live Studio and cricket",
            "create voice room public private room creation"},
        {FeatureStates.CHAT_VOICE_VOICEROOM,
            "Voice, Live Studio and cricket",
            "voice messages voice room audio note"},
        {FeatureStates.CHAT_FILES_VOICEROOM,
            "Voice, Live Studio and cricket",
            "send files attach voice room"},
        {FeatureStates.LIVE_STUDIO,
            "Voice, Live Studio and cricket",
            "live studio stream broadcast scenes youtube "
                + "connect testing production mode"},
        {FeatureStates.LIVE_STUDIO_GUESTS,
            "Voice, Live Studio and cricket",
            "live studio guests invite"},
        {"live-blind-cricket", "Voice, Live Studio and cricket",
            "live blind cricket matches score balls"},
        // Community and videos
        {"community-whatsapp-groups", "Community and videos",
            "whatsapp groups community join"},
        {"community-youtube-channels", "Community and videos",
            "youtube channels community"},
        {"community-whatsapp-channels",
            "Community and videos",
            "whatsapp channels community follow"},
        {"join-section", "Community and videos",
            "join blind communication world section"},
        {"latest-videos", "Community and videos",
            "latest videos youtube home"},
        // Reading and accessibility
        {"tool:document-reader", "Reading and accessibility",
            "document reader ocr pdf read"},
        {"tool:cash-reader", "Reading and accessibility",
            "cash reader money note currency"},
        {"tool:reader", "Reading and accessibility",
            "reader read text"},
        {FeatureStates.BETTER_READING,
            "Reading and accessibility",
            "better reading urdu ocr document engine"},
        {FeatureStates.HELP_CENTRE,
            "Reading and accessibility",
            "help centre guide how to use"},
        // Tools
        {"tool:notepad", "Tools", "notepad notes write"},
        {"tool:calculator", "Tools", "calculator maths"},
        {FeatureStates.JUMBO_MEDIA_EDITOR, "Tools",
            "jumbo media editor audio video picture photo record convert voice recorder selfie camera"},
        {"tool:tasbih-counter", "Tools",
            "tasbih counter zikr"},
        {"tool:unit-currency-converter", "Tools",
            "unit currency converter exchange"},
        {"tool:zakat-percent-calculator", "Tools",
            "zakat percent calculator"},
        {"tool:age-calculator", "Tools", "age calculator"},
        {"tool:stopwatch", "Tools", "stopwatch timer"},
        {FeatureStates.MEDIA_PLAYER, "Tools",
            "bcw player media play audio video song"},
        // Phone, files and sharing
        {FeatureStates.BCW_PHONE, "Phone, files and sharing",
            "bcw phone call dial contacts sim"},
        {"tool:file-manager", "Phone, files and sharing",
            "file manager files folders storage"},
        {FeatureStates.PACKAGE_INSTALLER,
            "Phone, files and sharing",
            "package installer apk install app"},
        {FeatureStates.SHARE_OPEN_WITH,
            "Phone, files and sharing",
            "share open with bcw other apps"},
};

    private static String featureCategoryOf(String key) {
        for (String[] row : FEATURE_MAP) {
            if (row[0].equals(key)) return row[1];
        }
        // A future key not yet mapped must still show, never
        // vanish: it lands in Tools until it is mapped above.
        return "Tools";
    }
    private static String featureKeywordsOf(String key) {
        for (String[] row : FEATURE_MAP) {
            if (row[0].equals(key)) return row[2];
        }
        return "";
    }
    /** Binary On/Off controls: Hidden would mean the same
     *  as Off, so it is not offered. */
    private static boolean featureBinary(String key) {
        return FeatureStates.MANUAL_ACCOUNT_APPROVAL.equals(key)
            || FeatureStates.BETTER_READING.equals(key);
    }
    /** For-testers choice only where tester access can
     *  actually open the feature. */
    private static boolean featureTesterRelevant(String key) {
        return !FeatureStates.MANUAL_ACCOUNT_APPROVAL.equals(key)
            && !FeatureStates.FIND_MEMBER.equals(key)
            && !FeatureStates.MESSAGE_OWNER_VOICE.equals(key)
            && !FeatureStates.MESSAGE_OWNER_FILES.equals(key);
    }
    /** Spoken state for one item, plain words per control. */
    private static String featureStateWords(String key,
                                            String state) {
        if (FeatureStates.MANUAL_ACCOUNT_APPROVAL.equals(key)) {
            if (FeatureStates.ON.equals(state)) {
                return "On, new accounts wait for approval";
            }
            return (FeatureStates.HIDDEN.equals(state)
                    ? "Hidden, works like Off. " : "Off. ")
                + "New accounts are approved automatically "
                + "after email verification. Users already "
                + "waiting stay waiting until approved";
        }
        if (FeatureStates.BETTER_READING.equals(key)) {
            if (FeatureStates.ON.equals(state)) return "On";
            return (FeatureStates.HIDDEN.equals(state)
                    ? "Hidden, works like Off" : "Off")
                + ", standard reading engine";
        }
        return FeatureStates.stateWords(state);
    }
    /** One swipe: name, category in search results, state,
     *  and the For-testers choice while it matters. */
    private static String featureItemLabel(MainActivity act,
            String[] item, boolean withCategory) {
        String current = FeatureStates.state(act, item[0]);
        String label = item[1]
            + (withCategory
                ? ". " + featureCategoryOf(item[0]) : "")
            + ". Status: "
            + featureStateWords(item[0], current);
        if (!FeatureStates.ON.equals(current)
                && featureTesterRelevant(item[0])) {
            label += ". For testers: "
                + (testerFeatureOn(act, item[0]) ? "On" : "Off");
        }
        return label;
    }
    private static void addFeatureItemButton(
            final MainActivity act,
            android.widget.LinearLayout body,
            final String[] item, boolean withCategory) {
        Button btn = addButton(act, body,
            featureItemLabel(act, item, withCategory),
            new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return featureStatePick(act, item[0],
                                item[1],
                                FeatureStates.state(act, item[0]));
                        }
                    });
                }
            });
        // Back from the item lands focus here again, even
        // after the list repainted with the new state.
        Ui.setStableKey(btn, "feature:" + item[0]);
    }
    /** Signature of everything the lists paint from. */
    private static String featureSignature(MainActivity act) {
        StringBuilder sig = new StringBuilder();
        for (String[] item : FeatureStates.ITEMS) {
            sig.append(item[0]).append('=')
                .append(FeatureStates.state(act, item[0]))
                .append(testerFeatureOn(act, item[0])
                    ? "T;" : "t;");
        }
        return sig.toString();
    }
    /** Quiet one-time fresh fetch; paint only on change.
     *  No polling: opening the screen is the only trigger. */
    private static void refreshFeatureStates(
            final MainActivity act, final Ui.Screen screen,
            final Ui.Action paint) {
        ApiClient.get(act, "/api/admin/settings", true,
            new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    if (!act.isCurrent(screen)) return;
                    JSONObject states = ApiClient.obj(data,
                        "featureStates");
                    JSONObject testerAccess = ApiClient.obj(data,
                        "featureTesterAccess");
                    for (String[] item : FeatureStates.ITEMS) {
                        if (testerAccess.has(item[0])) {
                            ApiClient.putPrefBool(act,
                                "bcw_admin_tester_feature_"
                                    + item[0].replace(':', '_')
                                        .replace('-', '_'),
                                testerAccess.optBoolean(item[0],
                                    false));
                        }
                        String state = ApiClient.s(states,
                            item[0]);
                        if (FeatureStates.ON.equals(state)
                                || FeatureStates.OFF.equals(state)
                                || FeatureStates.HIDDEN
                                    .equals(state)) {
                            ApiClient.putPref(act, "bcw_feature_"
                                + item[0].replace(':', '_')
                                    .replace('-', '_'), state);
                        }
                    }
                    paint.run();
                }
                public void onError(ApiClient.ApiException e) {
                    if (act.isCurrent(screen)
                            && !handle401(act, e)) {
                        screen.err("Fresh feature states could "
                            + "not load. Showing the last known "
                            + "states. " + e.getMessage());
                    }
                }
            });
    }
    /** Search match: name, keywords, category or state.
     *  Every typed word must match somewhere. */
    private static boolean featureMatches(MainActivity act,
            String[] item, String query) {
        String hay = (item[1] + " " + item[0] + " "
            + featureKeywordsOf(item[0]) + " "
            + featureCategoryOf(item[0]) + " "
            + featureStateWords(item[0],
                FeatureStates.state(act, item[0]))
            + (featureTesterRelevant(item[0])
                && !FeatureStates.ON.equals(
                    FeatureStates.state(act, item[0]))
                ? " for testers "
                    + (testerFeatureOn(act, item[0])
                        ? "on" : "off")
                : ""))
            .toLowerCase(java.util.Locale.US);
        for (String word : query.toLowerCase(
                java.util.Locale.US).split("\\s+")) {
            if (!word.isEmpty() && !hay.contains(word)) {
                return false;
            }
        }
        return true;
    }

    public static Ui.Screen featureControl(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act,
            "Feature control");
        screen.hint("Choose a category, or search all "
            + "features by name, keyword, category or state. "
            + "Each item is one swipe, name and state. Double "
            + "tap an item to change it. On is normal. Off "
            + "shows Coming soon to users. Hidden removes it "
            + "completely. Manual account approval and Better "
            + "reading are On or Off only.");
        final String[] query = {""};
        final android.widget.LinearLayout body =
            new android.widget.LinearLayout(act);
        body.setOrientation(android.widget.LinearLayout.VERTICAL);
        final String[] painted = {null};
        final Ui.Action paint = new Ui.Action() {
            public void run() {
                String sig = query[0] + "\n"
                    + featureSignature(act);
                if (sig.equals(painted[0])) return;
                painted[0] = sig;
                body.removeAllViews();
                if (!query[0].trim().isEmpty()) {
                    int found = 0;
                    for (String[] item : FeatureStates.ITEMS) {
                        if (!featureMatches(act, item,
                                query[0].trim())) continue;
                        found++;
                        addFeatureItemButton(act, body, item,
                            true);
                    }
                    if (found == 0) {
                        addLine(act, body, "No feature matches "
                            + "that search. Clear the search to "
                            + "see the categories again.");
                    } else {
                        addLine(act, body, found
                            + (found == 1 ? " feature found."
                                : " features found."));
                    }
                    return;
                }
                for (final String category
                        : FEATURE_CATEGORIES) {
                    int total = 0, off = 0, hidden = 0;
                    for (String[] item : FeatureStates.ITEMS) {
                        if (!category.equals(
                                featureCategoryOf(item[0]))) {
                            continue;
                        }
                        total++;
                        String state = FeatureStates.state(act,
                            item[0]);
                        if (FeatureStates.OFF.equals(state)) {
                            off++;
                        } else if (FeatureStates.HIDDEN
                                .equals(state)) {
                            hidden++;
                        }
                    }
                    if (total == 0) continue;
                    String label = category + ", " + total
                        + (total == 1 ? " feature" : " features")
                        + (off > 0 ? ", " + off + " off" : "")
                        + (hidden > 0
                            ? ", " + hidden + " hidden" : "");
                    Button btn = addButton(act, body, label,
                        new Ui.Action() {
                            public void run() {
                                act.navShow(new Ui.Factory() {
                                    public Ui.Screen create() {
                                        return featureCategory(
                                            act, category);
                                    }
                                });
                            }
                        });
                    Ui.setStableKey(btn,
                        "feature-category:" + category);
                }
            }
        };
        final EditText[] searchRef = new EditText[1];
        searchRef[0] = screen.searchRow("Search all features",
            "Type a feature name, a keyword, a category, or "
                + "a state like on, off or hidden.",
            new Ui.Action() {
                public void run() {
                    query[0] = searchRef[0].getText()
                        .toString();
                    painted[0] = null;
                    paint.run();
                }
            },
            new Ui.Action() {
                public void run() {
                    query[0] = "";
                    painted[0] = null;
                    paint.run();
                }
            });
        // Results follow the typing at once; the search
        // field is outside the repainted body, so focus
        // stays in the field while results change below.
        searchRef[0].addTextChangedListener(
            new android.text.TextWatcher() {
                public void beforeTextChanged(CharSequence s,
                        int start, int count, int after) {}
                public void onTextChanged(CharSequence s,
                        int start, int before, int count) {}
                public void afterTextChanged(
                        android.text.Editable s) {
                    query[0] = s == null ? "" : s.toString();
                    paint.run();
                }
            });
        screen.add(body);
        // Paint at once from the states already known on
        // this phone; never sit on "Loading" (owner
        // 2026-12-20). Fresh states repaint only on change.
        paint.run();
        screen.placeStatus();
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        screen.onResume = new Runnable() {
            public void run() { paint.run(); }
        };
        refreshFeatureStates(act, screen, paint);
        return screen;
    }

    /** One category: only its own items, nothing else. */
    private static Ui.Screen featureCategory(
            final MainActivity act, final String category) {
        final Ui.Screen screen = new Ui.Screen(act, category);
        screen.hint("Each item is one swipe, name and state. "
            + "Double tap an item to change it.");
        final android.widget.LinearLayout body =
            new android.widget.LinearLayout(act);
        body.setOrientation(android.widget.LinearLayout.VERTICAL);
        screen.add(body);
        final String[] painted = {null};
        final Ui.Action paint = new Ui.Action() {
            public void run() {
                String sig = featureSignature(act);
                if (sig.equals(painted[0])) return;
                painted[0] = sig;
                body.removeAllViews();
                for (String[] item : FeatureStates.ITEMS) {
                    if (!category.equals(
                            featureCategoryOf(item[0]))) {
                        continue;
                    }
                    addFeatureItemButton(act, body, item, false);
                }
            }
        };
        paint.run();
        screen.placeStatus();
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        // Back from an item: repaint with the saved state,
        // focus returns to that item by its stable key.
        screen.onResume = new Runnable() {
            public void run() { paint.run(); }
        };
        refreshFeatureStates(act, screen, paint);
        return screen;
    }

    /** Cached per-feature tester toggle; Cash Reader, the
     *  online list, Friend requests and the new bundle
     *  default On for testers, everything else Off (server
     *  default, until fresh states land). */
    private static boolean testerFeatureOn(MainActivity act,
            String key) {
        String pref = "bcw_admin_tester_feature_"
            + key.replace(':', '_').replace('-', '_');
        if (ApiClient.prefs(act).contains(pref)) {
            return ApiClient.prefBool(act, pref);
        }
        if (FeatureStates.JUMBO_MEDIA_EDITOR.equals(key)) {
            String a = "bcw_admin_tester_feature_"
                + FeatureStates.AUDIO_EDITOR
                    .replace(':', '_').replace('-', '_');
            String v = "bcw_admin_tester_feature_"
                + FeatureStates.VIDEO_EDITOR
                    .replace(':', '_').replace('-', '_');
            return ApiClient.prefs(act).contains(a)
                && ApiClient.prefs(act).contains(v)
                && ApiClient.prefBool(act, a)
                && ApiClient.prefBool(act, v);
        }
        // Split chat keys: until fresh server states land,
        // show the old single chat-attachments tester
        // choice instead of a wrong Off.
        if (FeatureStates.CHAT_FILES_PUBLIC.equals(key)
                || FeatureStates.CHAT_FILES_VOICEROOM.equals(key)
                || FeatureStates.CHAT_FILES_ADMINTEAM.equals(key)
                || FeatureStates.PUBLIC_CHAT_POLLS.equals(key)) {
            String legacyPref = "bcw_admin_tester_feature_"
                + FeatureStates.LEGACY_CHAT_ATTACHMENTS
                    .replace('-', '_');
            if (ApiClient.prefs(act).contains(legacyPref)) {
                return ApiClient.prefBool(act, legacyPref);
            }
        }
        return "tool:cash-reader".equals(key)
            || "online-members-list".equals(key)
            || FeatureStates.FRIEND_REQUESTS.equals(key)
            || FeatureStates.isNewBundleKey(key);
    }

    /** YouTube Testing/Production choice, with BCW Live
     *  Studio in Feature control (owner 2026-12-26: this is
     *  the one useful choice, and it stays here even after
     *  Live Studio is public so Testing can be kept).
     *  Owner only, like the backend endpoint; saving sends
     *  the mode only, so the saved client is untouched.
     *  Technical client maintenance stays hidden behind
     *  Advanced setup details below. */
    private static void addYouTubeModeChoice(
            final MainActivity act, final Ui.Screen screen) {
        screen.subheading("YouTube Connect mode");
        screen.line("Owner only. Testing: only Google test "
            + "users you added can connect, and a connection "
            + "expires about 7 days after consent. "
            + "Production: use only after the Google project "
            + "is published and verified. This choice stays "
            + "here with BCW Live Studio even after Live "
            + "Studio is public, so Testing can be kept if "
            + "you want.");
        final String[][] modes = {
            {"testing", "YouTube mode: Testing. Only Google "
                + "test users can connect"},
            {"production", "YouTube mode: Production. Use "
                + "only after Google publishes and verifies "
                + "the project"},
        };
        final String[] selected = {""};
        final Button[] modeBtns = new Button[modes.length];
        final Runnable paintModes = new Runnable() {
            public void run() {
                for (int i = 0; i < modes.length; i++) {
                    if (modeBtns[i] == null) continue;
                    String label = modes[i][1]
                        + (modes[i][0].equals(selected[0])
                            ? ", selected"
                            : selected[0].isEmpty()
                                ? ", checking saved mode" : "");
                    modeBtns[i].setText(label);
                    modeBtns[i].setContentDescription(label);
                }
            }
        };
        for (int i = 0; i < modes.length; i++) {
            final String value = modes[i][0];
            modeBtns[i] = screen.button(modes[i][1],
                new Ui.Action() {
                    public void run() {
                        if (value.equals(selected[0])) {
                            screen.announce("YouTube mode is "
                                + "already "
                                + ("testing".equals(value)
                                    ? "Testing." : "Production."));
                            return;
                        }
                        for (Button b : modeBtns) {
                            b.setEnabled(false);
                        }
                        screen.info("Saving YouTube mode, "
                            + "please wait");
                        ApiClient.post(act,
                            "/api/admin/youtube-settings",
                            ApiClient.body("mode", value),
                            new ApiClient.Callback() {
                                public void onOk(
                                        JSONObject data) {
                                    for (Button b : modeBtns) {
                                        b.setEnabled(true);
                                    }
                                    if (!act.isCurrent(screen)) {
                                        return;
                                    }
                                    JSONObject yt = ApiClient
                                        .obj(data, "youtube");
                                    selected[0] = "production"
                                        .equals(ApiClient.s(yt,
                                            "mode"))
                                        ? "production" : "testing";
                                    paintModes.run();
                                    screen.ok("YouTube mode is "
                                        + "now "
                                        + ("testing".equals(
                                                selected[0])
                                            ? "Testing. Only "
                                                + "Google test "
                                                + "users can "
                                                + "connect."
                                            : "Production."));
                                }
                                public void onError(
                                        ApiClient.ApiException e) {
                                    for (Button b : modeBtns) {
                                        b.setEnabled(true);
                                    }
                                    if (!act.isCurrent(screen)) {
                                        return;
                                    }
                                    paintModes.run();
                                    if (!handle401(act, e)) {
                                        screen.err(
                                            e.getMessage());
                                    }
                                }
                            });
                    }
                });
        }
        paintModes.run();
        screen.button("Advanced setup details. Technical "
                + "client maintenance only, normally not needed",
            new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return youtubeSettings(act);
                        }
                    });
                }
            });
        ApiClient.get(act, "/api/admin/youtube-settings", true,
            new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    if (!act.isCurrent(screen)) return;
                    JSONObject yt =
                        ApiClient.obj(data, "youtube");
                    selected[0] = "production".equals(
                        ApiClient.s(yt, "mode"))
                        ? "production" : "testing";
                    paintModes.run();
                }
                public void onError(ApiClient.ApiException e) {
                    if (!act.isCurrent(screen)) return;
                    if (!handle401(act, e)) {
                        screen.err("YouTube mode could not be "
                            + "checked. " + e.getMessage());
                    }
                }
            });
    }

    private static Ui.Screen featureStatePick(final MainActivity act,
            final String key, final String label,
            String passedCurrent) {
        // Freshest known state, not the one the list painted
        // with: a background refresh may have moved it.
        final String current = FeatureStates.state(act, key);
        final Ui.Screen screen = new Ui.Screen(act, label);
        boolean manual = FeatureStates.MANUAL_ACCOUNT_APPROVAL
            .equals(key);
        screen.hint(label + " is now "
            + featureStateWords(key, current)
            + ". Choose a state. It saves at once."
            + (manual
                ? " On means a new account waits for approval "
                    + "by the Owner or an Admin with the "
                    + "Approve new users right. Off means new "
                    + "accounts are approved automatically "
                    + "after email verification. Users already "
                    + "waiting stay waiting until approved; "
                    + "turning this Off does not approve them."
                : ""));
        final String[][] states = manual
            ? new String[][]{
                {FeatureStates.ON, label
                    + ": On, new accounts wait for approval"},
                {FeatureStates.OFF, label
                    + ": Off, new accounts are approved "
                    + "automatically after email "
                    + "verification. Users already waiting "
                    + "stay waiting until approved"},
            }
            : featureBinary(key)
            ? new String[][]{
                {FeatureStates.ON,
                    label + ": On, users can use it"},
                {FeatureStates.OFF, label
                    + ": Off, standard reading engine"},
            }
            : new String[][]{
                {FeatureStates.ON,
                    label + ": On, users can use it"},
                {FeatureStates.OFF, label
                    + ": Off, Coming soon. Users see it but "
                    + "cannot use it yet"},
                {FeatureStates.HIDDEN, label
                    + ": Hidden. Users do not see it at all"},
            };
        for (final String[] st : states) {
            screen.button(st[1]
                    + (st[0].equals(current) ? ", selected" : ""),
                new Ui.Action() {
                    public void run() {
                        JSONObject featureStates =
                            new JSONObject();
                        try { featureStates.put(key, st[0]); }
                        catch (Exception ignored) {}
                        ApiClient.call(act, "PUT",
                            "/api/admin/settings",
                            ApiClient.body("featureStates",
                                featureStates),
                            true, new ApiClient.Callback() {
                                public void onOk(
                                        JSONObject data) {
                                    // Cache the saved state
                                    // so the category or
                                    // search list behind
                                    // repaints correctly,
                                    // then Back to it with
                                    // focus on this item.
                                    ApiClient.putPref(act,
                                        "bcw_feature_"
                                            + key.replace(':', '_')
                                                .replace('-', '_'),
                                        st[0]);
                                    act.navBack();
                                    act.announceCurrent(label
                                        + " is now "
                                        + featureStateWords(key,
                                            st[0]) + ".");
                                }
                                public void onError(
                                        ApiClient.ApiException e) {
                                    if (!handle401(act, e)) {
                                        screen.err(
                                            e.getMessage());
                                    }
                                }
                            });
                    }
                });
        }
        // Separate tester toggle, below the main states: it
        // only matters while the feature is Off or Hidden,
        // and only where tester access can open it at all.
        if (featureTesterRelevant(key)) {
            final boolean testerOn = testerFeatureOn(act, key);
            if (FeatureStates.ON.equals(current)) {
                screen.button("For testers: not needed while "
                        + label + " is On for everyone",
                    new Ui.Action() {
                        public void run() {
                            screen.announce(label + " is On "
                                + "for everyone, so testers can "
                                + "already use it. The For "
                                + "testers choice matters only "
                                + "when it is Off, Coming soon, "
                                + "or Hidden for users.");
                        }
                    });
            } else {
                screen.button("For testers: "
                        + (testerOn ? "On" : "Off")
                        + ". Tap to turn "
                        + (testerOn ? "off" : "on")
                        + " for testers",
                    new Ui.Action() {
                        public void run() {
                            JSONObject access = new JSONObject();
                            try {
                                access.put(key, !testerOn);
                            } catch (Exception ignored) {}
                            ApiClient.call(act, "PUT",
                                "/api/admin/settings",
                                ApiClient.body(
                                    "featureTesterAccess",
                                    access),
                                true, new ApiClient.Callback() {
                                    public void onOk(
                                            JSONObject data) {
                                        ApiClient.putPrefBool(
                                            act,
                                            "bcw_admin_tester_"
                                                + "feature_"
                                                + key.replace(':',
                                                        '_')
                                                    .replace('-',
                                                        '_'),
                                            !testerOn);
                                        act.navBack();
                                        act.announceCurrent(label
                                            + " for testers is "
                                            + "now "
                                            + (!testerOn
                                                ? "On" : "Off")
                                            + ".");
                                    }
                                    public void onError(
                                            ApiClient
                                                .ApiException e) {
                                        if (!handle401(act, e)) {
                                            screen.err(
                                                e.getMessage());
                                        }
                                    }
                                });
                        }
                    });
            }
        }
        if (FeatureStates.LIVE_STUDIO.equals(key)
                && "owner".equals(
                    ApiClient.pref(act, "bcw_admin_role"))) {
            addYouTubeModeChoice(act, screen);
        }
        screen.placeStatus();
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
    /** Rights editor: every right defaults OFF. Under the Extra
     *  controls master right, its individual control list opens
     *  only while the master is on; each control is separate. */
    private static final class RightsEditor {
        final List<CheckBox> rights = new ArrayList<CheckBox>();
        final List<CheckBox> extraControls = new ArrayList<CheckBox>();
        JSONObject readRights() {
            JSONObject perms = new JSONObject();
            for (int idx = 0; idx < PERMISSIONS.length; idx++) {
                try {
                    perms.put(PERMISSIONS[idx][0],
                        rights.get(idx).isChecked());
                } catch (Exception ignored) {}
            }
            return perms;
        }
        JSONObject readExtraControlRights() {
            JSONObject out = new JSONObject();
            for (int idx = 0; idx < EXTRA_CONTROLS.length; idx++) {
                try {
                    out.put(EXTRA_CONTROLS[idx][0],
                        extraControls.get(idx).isChecked());
                } catch (Exception ignored) {}
            }
            return out;
        }
    }
    private static RightsEditor rightsCheckboxes(
            final Ui.Screen screen, JSONObject current,
            JSONObject currentExtra) {
        final RightsEditor editor = new RightsEditor();
        for (String[] def : PERMISSIONS) {
            boolean checked = current != null && current.has(def[0])
                ? current.optBoolean(def[0], false)
                : "1".equals(def[2]);
            final CheckBox box = screen.check(def[1], checked);
            editor.rights.add(box);
            if ("manageExtraControls".equals(def[0])) {
                final android.widget.LinearLayout extraBox =
                    new android.widget.LinearLayout(screen.act);
                extraBox.setOrientation(
                    android.widget.LinearLayout.VERTICAL);
                screen.add(extraBox);
                android.widget.TextView heading =
                    Ui.lineText(screen.act,
                        "Extra controls for this admin");
                heading.setTextSize(19);
                heading.setTypeface(
                    android.graphics.Typeface.DEFAULT_BOLD);
                extraBox.addView(heading);
                android.widget.TextView hint = Ui.lineText(screen.act,
                    "Turn on only the controls this admin may change. "
                    + "Every control starts off. If Extra controls "
                    + "above is off, this admin cannot change any "
                    + "of them.");
                hint.setTextSize(15);
                extraBox.addView(hint);
                for (String[] extra : EXTRA_CONTROLS) {
                    CheckBox extraCheck = new CheckBox(screen.act);
                    extraCheck.setText(extra[1]);
                    extraCheck.setTextSize(17);
                    extraCheck.setMinHeight(Math.round(52
                        * screen.act.getResources()
                            .getDisplayMetrics().density));
                    extraCheck.setSoundEffectsEnabled(true);
                    extraCheck.setChecked(currentExtra != null
                        && currentExtra.optBoolean(extra[0], false));
                    extraBox.addView(extraCheck);
                    editor.extraControls.add(extraCheck);
                }
                extraBox.setVisibility(checked
                    ? View.VISIBLE : View.GONE);
                box.setOnCheckedChangeListener(
                    new android.widget.CompoundButton
                        .OnCheckedChangeListener() {
                    public void onCheckedChanged(
                            android.widget.CompoundButton button,
                            boolean isChecked) {
                        extraBox.setVisibility(isChecked
                            ? View.VISIBLE : View.GONE);
                        screen.announce(isChecked
                            ? "Extra controls list opened below. "
                                + "Choose each control for this admin."
                            : "Extra controls list closed. This admin "
                                + "cannot change extra controls.");
                    }
                });
            }
        }
        return editor;
    }
    private static String adminRowLabel(JSONObject a) {
        JSONObject identity = ApiClient.obj(a, "identity");
        String tag = "";
        if (ApiClient.b(identity, "linked")) {
            tag = ApiClient.b(identity, "showAdminTag")
                ? ", Admin tag on" : ", ordinary member";
        }
        String presence = Presence.suffix(a);
        if (presence.isEmpty()) {
            presence = ", online status not known yet";
        }
        String name = ApiClient.s(a, "name");
        if (name.isEmpty()) {
            name = ApiClient.s(ApiClient.obj(a, "identity"),
                "linkedMemberName");
        }
        if (name.isEmpty()) {
            name = "owner".equals(ApiClient.s(a, "role"))
                ? "Owner" : "Admin team member";
        }
        return name + ", " + ApiClient.s(a, "email") + presence + ", "
            + ("owner".equals(ApiClient.s(a, "role")) ? "owner" : "team admin")
            + ", " + ("disabled".equals(ApiClient.s(a, "status"))
                ? "disabled" : "active") + tag;
    }

    /**
     * Public member identity (owner only): link this admin to the
     * member account with the same verified Gmail, and choose
     * whether members see an Admin tag or an ordinary member.
     * Tag on: own profile changes apply at once. Tag off: normal
     * approval. Server enforces owner-only as well.
     */
    private static void identitySection(final MainActivity act,
            final Ui.Screen screen, final JSONObject admin) {
        final String email = ApiClient.s(admin, "email");
        final String adminId = ApiClient.s(admin, "id");
        screen.subheading("Public member identity");
        if (!"owner".equals(ApiClient.pref(act, "bcw_admin_role"))) {
            screen.line("Only the owner can link identities and set "
                + "the Admin tag.");
            return;
        }
        JSONObject identity = ApiClient.obj(admin, "identity");
        if (!ApiClient.b(identity, "linked")) {
            screen.line("Not linked to a public member account.");
            screen.hint("If this admin uses the same email in the "
                + "public app, link it with the first button. If the "
                + "public account uses a different email, use Link a "
                + "member account, search by name or email, check the "
                + "name, email and status, then confirm. That member "
                + "email must be verified. After linking, the Admin "
                + "tag turns on and this admin's own profile changes "
                + "apply at once. You can turn the tag off any time.");
            screen.button("Link member account with same email, " + email,
                new Ui.Action() {
                    public void run() {
                        identityAct(act, screen, "/api/admin/admins/"
                            + ApiClient.enc(adminId) + "/link-identity",
                            new JSONObject());
                    }
                });
            screen.button("Link a member account, search by name or email",
                new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return identitySearch(act, admin);
                            }
                        });
                    }
                });
            return;
        }
        String memberName = ApiClient.s(identity, "linkedMemberName");
        String memberStatus = ApiClient.s(identity, "linkedMemberStatus");
        String memberEmail = ApiClient.s(identity, "linkedMemberEmail");
        screen.line("Linked member: "
            + (memberName.isEmpty() ? email : memberName)
            + Presence.suffix(identity)
            + (memberEmail.isEmpty() ? "" : ", " + memberEmail)
            + (memberStatus.isEmpty() ? "" : ", " + memberStatus));
        final boolean tagOn = ApiClient.b(identity, "showAdminTag");
        String tagLabel = ApiClient.s(identity, "tagLabel");
        if (tagLabel.isEmpty()) {
            tagLabel = "owner".equals(ApiClient.s(admin, "role"))
                ? "Owner" : "Admin";
        }
        screen.line(tagOn
            ? "Tag: on. Members see " + tagLabel + " with this name, "
                + "and this admin's own profile changes apply at once."
            : "Tag: off. This admin shows as an ordinary "
                + "member, and profile changes need approval.");
        screen.button((tagOn ? "Turn tag off, " : "Turn tag on, ")
                + email, new Ui.Action() {
            public void run() {
                identityAct(act, screen, "/api/admin/admins/"
                    + ApiClient.enc(adminId) + "/admin-tag",
                    ApiClient.body("showAdminTag", !tagOn));
            }
        });
        final boolean[] confirmUnlink = {false};
        final Button[] unlinkBtn = new Button[1];
        unlinkBtn[0] = screen.button("Unlink identity, " + email,
            new Ui.Action() {
                public void run() {
                    if (!confirmUnlink[0]) {
                        confirmUnlink[0] = true;
                        unlinkBtn[0].setText(
                            "Tap again to confirm unlinking identity");
                        screen.announce(
                            unlinkBtn[0].getText().toString());
                        return;
                    }
                    identityAct(act, screen, "/api/admin/admins/"
                        + ApiClient.enc(adminId) + "/unlink-identity",
                        new JSONObject());
                }
            });
    }
    private static Ui.Screen identitySearch(final MainActivity act,
            final JSONObject admin) {
        final String adminId = ApiClient.s(admin, "id");
        final String adminEmail = ApiClient.s(admin, "email");
        final Ui.Screen screen = new Ui.Screen(act, "Link a member account");
        screen.hint("Search the public member by name or email. "
            + "Then tap the member and confirm the name, email and "
            + "status before linking to "
            + ApiClient.s(admin, "name") + " (" + adminEmail + ").");
        final EditText query = screen.field("Search member name or email",
            Ui.INPUT_TEXT);
        final android.widget.LinearLayout listBox =
            new android.widget.LinearLayout(act);
        listBox.setOrientation(android.widget.LinearLayout.VERTICAL);
        final Ui.Action load = new Ui.Action() {
            public void run() {
                String q = query.getText().toString().trim();
                if (q.isEmpty()) {
                    screen.err("Type the member name or email first.");
                    return;
                }
                screen.info("Searching. Please wait.");
                ApiClient.get(act, "/api/admin/admins/"
                    + ApiClient.enc(adminId)
                    + "/identity-candidates?q=" + ApiClient.enc(q),
                    true, new ApiClient.Callback() {
                    public void onOk(JSONObject data) {
                        if (!act.isCurrent(screen)) return;
                        listBox.removeAllViews();
                        JSONArray arr = ApiClient.arr(data, "candidates");
                        if (arr.length() == 0) {
                            addLine(act, listBox,
                                "No member matches that search.");
                        }
                        for (int i = 0; i < arr.length(); i++) {
                            final JSONObject c = arr.optJSONObject(i);
                            if (c == null) continue;
                            String label = ApiClient.s(c, "name")
                                + Presence.suffix(c) + ", "
                                + ApiClient.s(c, "email") + ", "
                                + ApiClient.s(c, "status")
                                + (ApiClient.b(c, "emailVerified")
                                    ? ", email verified"
                                    : ", email not verified")
                                + (ApiClient.s(c, "linkedAdminEmail").isEmpty()
                                    ? "" : ", already linked to "
                                        + ApiClient.s(c, "linkedAdminEmail"));
                            addButton(act, listBox, label, new Ui.Action() {
                                public void run() {
                                    act.navShow(new Ui.Factory() {
                                        public Ui.Screen create() {
                                            return identityConfirm(
                                                act, admin, c);
                                        }
                                    });
                                }
                            });
                        }
                        screen.info("");
                        screen.announce(arr.length()
                            + " members found.");
                    }
                    public void onError(ApiClient.ApiException e) {
                        if (!act.isCurrent(screen)) return;
                        if (!handle401(act, e)) screen.err(e.getMessage());
                    }
                });
            }
        };
        screen.searchButton(query, "Search members", load);
        screen.subheading("Members");
        screen.add(listBox);
        screen.placeStatus();
        return screen;
    }

    private static Ui.Screen identityConfirm(final MainActivity act,
            final JSONObject admin, final JSONObject member) {
        final String adminId = ApiClient.s(admin, "id");
        final Ui.Screen screen = new Ui.Screen(act, "Confirm member link");
        screen.line("Admin: " + ApiClient.s(admin, "name")
            + " (" + ApiClient.s(admin, "email") + ")");
        screen.line("Member name: " + ApiClient.s(member, "name"));
        screen.line("Member email: " + ApiClient.s(member, "email"));
        screen.line("Member status: " + ApiClient.s(member, "status"));
        screen.line(ApiClient.b(member, "emailVerified")
            ? "Member email is verified."
            : "Member email is not verified, so this link cannot be made.");
        if (!ApiClient.s(member, "linkedAdminEmail").isEmpty()) {
            screen.line("Already linked to "
                + ApiClient.s(member, "linkedAdminEmail")
                + ". Unlink it there first.");
        }
        screen.hint("Only confirm if this is the same person. "
            + "After linking, members see Admin with this name and "
            + "this person's own profile changes apply at once.");
        screen.button("Confirm link, " + ApiClient.s(member, "name")
                + ", " + ApiClient.s(member, "email")
                + ", " + ApiClient.s(member, "status"),
            new Ui.Action() {
                public void run() {
                    JSONObject body = new JSONObject();
                    try {
                        body.put("userId", ApiClient.s(member, "id"));
                        body.put("confirm", true);
                    } catch (Exception ignored) {}
                    identityAct(act, screen, "/api/admin/admins/"
                        + ApiClient.enc(adminId) + "/link-identity", body, 2);
                }
            });
        screen.placeStatus();
        return screen;
    }

    private static void identityAct(final MainActivity act,
            final Ui.Screen screen, String path, JSONObject body) {
        identityAct(act, screen, path, body, 1);
    }
    private static void identityAct(final MainActivity act,
            final Ui.Screen screen, String path, JSONObject body,
            final int backs) {
        ApiClient.post(act, path, body, new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                String msg = ApiClient.s(data, "message");
                for (int i = 0; i < backs; i++) act.navBack();
                if (!msg.isEmpty()) act.announceCurrent(msg);
            }
            public void onError(ApiClient.ApiException e) {
                if (!handle401(act, e)) screen.err(e.getMessage());
            }
        });
    }


    /** Owner-only Admin activity log: newest first, one swipe per
     *  entry, 50 per page. Team admins never see this button and
     *  the server refuses them. Only the owner can clear it,
     *  after confirmation, and clearing is recorded first. */
    public static Ui.Screen activityLog(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act,
            "Admin activity log");
        screen.hint("Owner only. Admin actions, newest first. "
            + "Entries cannot be deleted by the admin team. "
            + "Only you, the owner, can clear this log. "
            + "Kept for one year. Actions can be checked here; "
            + "any ban for a false accusation or false report "
            + "is the owner's decision, never automatic.");
        final int[] page = {1};
        final android.widget.LinearLayout listBox =
            new android.widget.LinearLayout(act);
        listBox.setOrientation(android.widget.LinearLayout.VERTICAL);
        screen.add(listBox);
        final android.widget.TextView pageLine = Ui.lineText(act, "");
        screen.add(pageLine);
        final Ui.Action load = new Ui.Action() {
            public void run() {
                screen.info("Loading. Please wait.");
                ApiClient.get(act,
                    "/api/admin/activity-log?page=" + page[0], true,
                    new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            if (!act.isCurrent(screen)) return;
                            listBox.removeAllViews();
                            JSONArray arr =
                                ApiClient.arr(data, "entries");
                            int total = data.optInt("total", 0);
                            if (arr.length() == 0) {
                                addLine(act, listBox,
                                    "No admin activity yet.");
                            }
                            for (int i = 0; i < arr.length(); i++) {
                                JSONObject e = arr.optJSONObject(i);
                                if (e == null) continue;
                                String type = ApiClient.s(e, "type")
                                    .replace('_', ' ');
                                String detail =
                                    ApiClient.s(e, "detail");
                                addLine(act, listBox,
                                    ApiClient.fmtDate(
                                        ApiClient.s(e, "createdAt"))
                                    + ": " + type
                                    + (detail.isEmpty() ? ""
                                        : ". " + detail));
                            }
                            int pages = Math.max(1,
                                (total + 49) / 50);
                            pageLine.setText(Ui.pageLine(page[0],
                                pages, total, "entries"));
                            screen.info("");
                            screen.announce("Admin activity log. "
                                + pageLine.getText() + ".");
                        }
                        public void onError(
                                ApiClient.ApiException e) {
                            if (!act.isCurrent(screen)) return;
                            if (!handle401(act, e)) {
                                screen.err(e.getMessage());
                            }
                        }
                    });
            }
        };
        screen.button("Previous page", new Ui.Action() {
            public void run() {
                if (page[0] > 1) { page[0]--; load.run(); }
            }
        });
        screen.button("Next page", new Ui.Action() {
            public void run() { page[0]++; load.run(); }
        });
        screen.button("Clear Admin activity log", new Ui.Action() {
            public void run() {
                new android.app.AlertDialog.Builder(act)
                    .setTitle("Clear Admin activity log?")
                    .setMessage("All entries will be cleared. "
                        + "This clearing itself will be recorded "
                        + "as the first new entry. Team admins "
                        + "cannot clear this log.")
                    .setPositiveButton("Clear log",
                        new android.content.DialogInterface
                            .OnClickListener() {
                            public void onClick(
                                    android.content.DialogInterface d,
                                    int which) {
                                ApiClient.post(act,
                                    "/api/admin/activity-log/clear",
                                    new JSONObject(),
                                    new ApiClient.Callback() {
                                        public void onOk(
                                                JSONObject data) {
                                            page[0] = 1;
                                            screen.ok(ApiClient.s(
                                                data, "message"));
                                            load.run();
                                        }
                                        public void onError(
                                                ApiClient
                                                    .ApiException e) {
                                            screen.err(
                                                e.getMessage());
                                        }
                                    });
                            }
                        })
                    .setNegativeButton("Cancel", null)
                    .show();
            }
        });
        screen.placeStatus();
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        load.run();
        return screen;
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
        listBox.addView(Ui.loadingText(act));
        screen.subheading("Add admin");
        final EditText nameField = screen.field(
            "Team member full name", Ui.INPUT_TEXT);
        final EditText email = screen.field("Team member email", Ui.INPUT_EMAIL);
        final EditText temp = screen.field("Temporary password", Ui.INPUT_PASSWORD,
            "Password must be at least 8 characters long.");
        final EditText temp2 = screen.field(
            "Repeat temporary password", Ui.INPUT_PASSWORD);
        screen.subheading("Rights for this admin");
        screen.hint("Turn each right on or off. You can change these later: "
            + "tap the admin, then Rights.");
        final RightsEditor rights = rightsCheckboxes(screen, null, null);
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
                    ApiClient.body("name",
                        nameField.getText().toString().trim(),
                        "email", em, "temporaryPassword", pass,
                        "permissions", rights.readRights(),
                        "extraControlRights",
                        rights.readExtraControlRights()),
                    new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            addBtn[0].setEnabled(true);
                            nameField.setText("");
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
        String adminName = ApiClient.s(admin, "name");
        if (adminName.isEmpty()) {
            adminName = ApiClient.s(
                ApiClient.obj(admin, "identity"),
                "linkedMemberName");
        }
        if (adminName.isEmpty()) {
            adminName = "owner".equals(ApiClient.s(admin, "role"))
                ? "Owner" : "Admin team member";
        }
        final String name = adminName;
        final Ui.Screen screen = new Ui.Screen(act, name);
        screen.line("Name: " + name);
        screen.line("Email: " + email);
        screen.line("Role: " + ("owner".equals(ApiClient.s(admin, "role"))
            ? "owner" : "team admin"));
        screen.line("Status: " + ("disabled".equals(ApiClient.s(admin, "status"))
            ? "disabled" : "active"));
        String created = ApiClient.fmtDate(ApiClient.s(admin, "createdAt"));
        if (!created.isEmpty()) screen.line("Created: " + created);
        String lastLogin = ApiClient.fmtDate(ApiClient.s(admin, "lastLoginAt"));
        if (!lastLogin.isEmpty()) screen.line("Last login: " + lastLogin);
        String presence = Presence.label(admin);
        if (!presence.isEmpty()) screen.line("Presence: " + presence);
        screen.placeStatus();
        if ("owner".equals(ApiClient.s(admin, "role"))) {
            identitySection(act, screen, admin);
            screen.hint("The owner has all rights. The owner admin cannot be "
                + "removed, disabled, demoted or restricted.");
            screen.button("Back", new Ui.Action() {
                public void run() { act.navBack(); }
            });
            return screen;
        }
        final String adminId = ApiClient.s(admin, "id");
        identitySection(act, screen, admin);
        screen.subheading("Rights");
        screen.hint("Turn each right on or off, then tap Save rights. "
            + "Changes apply at once.");
        final RightsEditor rights = rightsCheckboxes(screen,
            ApiClient.obj(admin, "permissions"),
            ApiClient.obj(admin, "extraControlRights"));
        final Button[] saveRights = new Button[1];
        saveRights[0] = screen.button("Save rights, " + name, new Ui.Action() {
            public void run() {
                saveRights[0].setEnabled(false);
                ApiClient.post(act, "/api/admin/admins/"
                        + ApiClient.enc(adminId) + "/permissions",
                    ApiClient.body("permissions", rights.readRights(),
                        "extraControlRights",
                        rights.readExtraControlRights()),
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
            screen.button("Enable admin, " + name, new Ui.Action() {
                public void run() {
                    teamAct(act, screen, "/api/admin/admins/"
                        + ApiClient.enc(adminId) + "/enable");
                }
            });
        } else {
            screen.button("Disable admin, " + name, new Ui.Action() {
                public void run() {
                    teamAct(act, screen, "/api/admin/admins/"
                        + ApiClient.enc(adminId) + "/disable");
                }
            });
        }
        final boolean[] confirmRemove = {false};
        final Button[] removeBtn = new Button[1];
        removeBtn[0] = screen.button("Remove admin, " + name, new Ui.Action() {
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

    // ---------- event request approvals ----------
    public static Ui.Screen eventRequests(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act,
            "Event requests");
        screen.hint("Events are added only by approving a "
            + "member event request here. Direct event "
            + "scheduling is off. Server auto-recording is not "
            + "available yet; recording stays on the Admin "
            + "phone as before.");
        final android.widget.LinearLayout box =
            new android.widget.LinearLayout(act);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        screen.add(box);
        box.addView(Ui.loadingText(act));
        screen.placeStatus();
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        ApiClient.get(act, "/api/admin/voice-room/event-requests",
            true, new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    if (!act.isCurrent(screen)) return;
                    box.removeAllViews();
                    org.json.JSONArray arr =
                        ApiClient.arr(data, "requests");
                    if (arr.length() == 0) {
                        box.addView(Ui.lineText(act,
                            "No event requests."));
                        return;
                    }
                    for (int i = 0; i < arr.length(); i++) {
                        final JSONObject r =
                            arr.optJSONObject(i);
                        if (r == null) continue;
                        String label = ApiClient.s(r, "title")
                            + ", requested by "
                            + ApiClient.s(r, "userName")
                            + ", " + ApiClient.s(r, "status")
                            + ", starts " + ApiClient.fmtDate(
                                ApiClient.s(r, "startsAt"));
                        addButton(act, box, label, new Ui.Action() {
                            public void run() {
                                act.navShow(new Ui.Factory() {
                                    public Ui.Screen create() {
                                        return eventRequestDetail(
                                            act, r);
                                    }
                                });
                            }
                        });
                    }
                }
                public void onError(ApiClient.ApiException e) {
                    if (act.isCurrent(screen)) {
                        screen.err(e.getMessage());
                    }
                }
            });
        return screen;
    }

    private static Ui.Screen eventRequestDetail(
            final MainActivity act, final JSONObject r) {
        final Ui.Screen screen = new Ui.Screen(act,
            "Event request");
        screen.line("Title: " + ApiClient.s(r, "title"));
        screen.line("Requested by: "
            + ApiClient.s(r, "userName"));
        String desc = ApiClient.s(r, "description");
        screen.line("Description: "
            + (desc.isEmpty() ? "none" : desc));
        screen.line("Starts: " + ApiClient.fmtDate(
            ApiClient.s(r, "startsAt")));
        String ends = ApiClient.s(r, "endsAt");
        screen.line("Ends: " + (ends.isEmpty()
            ? "no fixed end" : ApiClient.fmtDate(ends)));
        screen.line("Status: " + ApiClient.s(r, "status"));
        screen.placeStatus();
        if ("pending".equals(ApiClient.s(r, "status"))) {
            screen.button("Approve event and schedule it",
                new Ui.Action() {
                    public void run() {
                        decideEvent(act, screen, r, true);
                    }
                });
            screen.button("Reject event request",
                new Ui.Action() {
                    public void run() {
                        decideEvent(act, screen, r, false);
                    }
                });
        }
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }

    private static void decideEvent(final MainActivity act,
            final Ui.Screen screen, JSONObject r,
            final boolean approve) {
        ApiClient.post(act,
            "/api/admin/voice-room/event-requests/"
                + ApiClient.enc(ApiClient.s(r, "id"))
                + (approve ? "/approve" : "/reject"),
            new JSONObject(), new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    screen.ok(ApiClient.s(data, "message"));
                }
                public void onError(ApiClient.ApiException e) {
                    screen.err(e.getMessage());
                }
            });
    }
}
