package __PACKAGE__;

import android.os.Build;
import android.widget.Button;
import org.json.JSONObject;

/**
 * Settings (owner design 2026-12-22 night): one place on
 * Home, before Account. Inside: Auto download, notification
 * and notification-sound choices (moved here from My
 * profile, View polls and the Admin dashboard - the same
 * saved choices, no duplication), language and dark mode,
 * the file-open choice and player background playback.
 * File Manager and Player settings are the SAME shared
 * settings: their entry points inside File Manager and
 * BCW Player open the same screens and the same saved
 * choices, so a change anywhere reflects everywhere.
 */
public final class AppSettings {
    private AppSettings() {}

    public static Ui.Screen screen(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "Settings");

        screen.subheading("Auto download");
        screen.hint("Choose which chat files download by "
            + "themselves when they arrive. A type that is "
            + "off shows a Download button in the chat "
            + "instead. Voice notes always download by "
            + "themselves; there is no option for them.");
        Attachments.addAutoDownloadRows(act, screen);

        screen.subheading("Notifications");
        if (Build.VERSION.SDK_INT >= 33
                && !AdminNotify.notificationsAllowed(act)) {
            screen.button("Allow notifications",
                new Ui.Action() {
                public void run() {
                    act.requestNativePermission(
                        "android.permission.POST_NOTIFICATIONS",
                        new Runnable() {
                            public void run() {
                                screen.announce(
                                    AdminNotify
                                        .notificationsAllowed(act)
                                    ? "Notifications allowed."
                                    : "Notifications are still "
                                        + "not allowed. Tap "
                                        + "Allow notifications "
                                        + "and choose Allow.");
                                act.replaceCurrent(screen(act));
                            }
                        });
                }
            });
        }
        final Button[] publicChatBtn = new Button[1];
        if (!ApiClient.isAdmin()) {
            final boolean[] on = {ApiClient.prefs(act)
                .getBoolean("bcw_public_chat_notifications",
                    true)};
            publicChatBtn[0] = screen.button(
                publicChatLabel(on[0]), new Ui.Action() {
                public void run() {
                    on[0] = !on[0];
                    ApiClient.prefs(act).edit().putBoolean(
                        "bcw_public_chat_notifications",
                        on[0]).apply();
                    Ui.relabel(publicChatBtn[0],
                        publicChatLabel(on[0]));
                    JSONObject body = new JSONObject();
                    try {
                        body.put("publicChat", on[0]);
                    } catch (Exception ignored) {}
                    ApiClient.post(act, "/api/push/preferences",
                        body, new ApiClient.Callback() {
                            public void onOk(JSONObject data) {
                                screen.announce(
                                    "Public chat "
                                    + "notifications "
                                    + (on[0] ? "on." : "off."));
                            }
                            public void onError(
                                    ApiClient.ApiException e) {
                                screen.err("Choice saved on "
                                    + "this phone. It could "
                                    + "not be saved on the "
                                    + "server: "
                                    + e.getMessage());
                            }
                        });
                }
            });
        }
        if (!ApiClient.isAdmin()) {
            final boolean[] personalOn = {ApiClient.prefs(act)
                .getBoolean("bcw_personal_notifications", true)};
            final Button[] personalBtn = new Button[1];
            personalBtn[0] = screen.button(
                personalLabel(personalOn[0]), new Ui.Action() {
                public void run() {
                    personalOn[0] = !personalOn[0];
                    ApiClient.prefs(act).edit().putBoolean(
                        "bcw_personal_notifications",
                        personalOn[0]).apply();
                    Ui.relabel(personalBtn[0],
                        personalLabel(personalOn[0]));
                    JSONObject body = new JSONObject();
                    try {
                        body.put("personalMessages",
                            personalOn[0]);
                    } catch (Exception ignored) {}
                    ApiClient.post(act, "/api/push/preferences",
                        body, new ApiClient.Callback() {
                            public void onOk(JSONObject data) {
                                screen.announce(
                                    "Personal messages "
                                    + "notifications "
                                    + (personalOn[0]
                                        ? "on." : "off."));
                            }
                            public void onError(
                                    ApiClient.ApiException e) {
                                screen.err("Choice saved on "
                                    + "this phone. It could "
                                    + "not be saved on the "
                                    + "server: "
                                    + e.getMessage());
                            }
                        });
                }
            });
        }
        if (!ApiClient.isAdmin()) {
            // Friend presence (owner 2026-12-24 night): spoken
            // by the member's own screen reader only, never a
            // shade notification. Default On.
            final boolean[] friendPresenceOn = {
                FriendPresence.enabled(act)};
            final Button[] friendPresenceBtn = new Button[1];
            friendPresenceBtn[0] = screen.button(
                friendPresenceLabel(friendPresenceOn[0]),
                new Ui.Action() {
                public void run() {
                    friendPresenceOn[0] = !friendPresenceOn[0];
                    FriendPresence.setEnabled(act,
                        friendPresenceOn[0]);
                    Ui.relabel(friendPresenceBtn[0],
                        friendPresenceLabel(
                            friendPresenceOn[0]));
                    screen.announce(
                        "Friend online and offline "
                        + "announcements "
                        + (friendPresenceOn[0]
                            ? "on." : "off."));
                }
            });
            screen.hint("When a friend comes online or goes "
                + "offline while BCW is open, your screen "
                + "reader speaks it. There is no notification "
                + "in the notification shade for this.");
        }
        addPollRows(act, screen, publicChatBtn);
        screen.button("Notification sounds", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return NotificationSounds.screen(act);
                    }
                });
            }
        });
        screen.hint("BCW has its own fixed notification "
            + "tune for every kind of notification. "
            + "Preview it here.");

        screen.subheading("Language and dark mode");
        Lang.addButton(screen, new Ui.Factory() {
            public Ui.Screen create() { return screen(act); }
        });

        screen.subheading("Opening files");
        screen.button("Open files with, "
                + (FileManager.openWithChooser(act)
                    ? "ask with all phone apps"
                    : "BCW directly"),
            new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return FileManager
                                .openModeScreen(act);
                        }
                    });
                }
            });
        screen.hint("The same choice as in File Manager. "
            + "Changing it here or there changes it "
            + "everywhere.");

        screen.subheading("BCW Player");
        if (ApiClient.isAdmin()) {
            screen.line("BCW Admin has only a small media "
                + "check player, to keep this app light. "
                + "For the full BCW Player, use the BCW "
                + "Tools Pro app.");
            addAbout(act, screen, false);
            screen.placeStatus();
            NativeTools.backButton(screen);
            return screen;
        }
        final boolean[] background = {ApiClient.prefs(act)
            .getBoolean("bcw_player_background", false)};
        final Button[] bgBtn = new Button[1];
        bgBtn[0] = screen.button(backgroundLabel(background[0]),
            new Ui.Action() {
                public void run() {
                    background[0] = !background[0];
                    ApiClient.prefs(act).edit().putBoolean(
                        "bcw_player_background",
                        background[0]).apply();
                    Ui.relabel(bgBtn[0],
                        backgroundLabel(background[0]));
                    screen.announce("Background playback "
                        + (background[0] ? "on." : "off."));
                }
            });
        screen.hint("Background playback is Off by default. "
            + "With it Off, Back stops the audio or video. "
            + "Turn it On only if you want playback to "
            + "continue after leaving the player. The same "
            + "choice as in Player Settings.");
        screen.button("Player Settings", new Ui.Action() {
            public void run() {
                MediaPlayer.openSettings(act);
            }
        });

        if (!FeatureStates.isHidden(act,
                FeatureStates.HELP_CENTRE)) {
            screen.subheading("Help Centre");
            final boolean helpOff = !FeatureStates.isOn(act,
                FeatureStates.HELP_CENTRE);
            screen.button(helpOff
                    ? "Help Centre, coming soon"
                    : "Help Centre. Search how every BCW feature "
                        + "is used",
                new Ui.Action() {
                public void run() {
                    if (helpOff) {
                        screen.info(FeatureStates
                            .comingSoonNotice("Help Centre"));
                        return;
                    }
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return BcwPhone.helpCentreScreen(act, "");
                        }
                    });
                }
            });
        }
        addAbout(act, screen, true);
        screen.placeStatus();
        NativeTools.backButton(screen);
        return screen;
    }

    /** About at the end of Settings: app version (never on
     *  Home), What's new, and Log out last by merit
     *  (owner 2026-12-24). */
    private static void addAbout(final MainActivity act,
            Ui.Screen screen, boolean withLogout) {
        screen.subheading("About");
        screen.line("BCW Tools Pro version "
            + ApiClient.installedVersionName(act));
        screen.button(Changelog.BUTTON_LABEL, new Ui.Action() {
            public void run() { Changelog.open(act); }
        });
        if (withLogout) {
            screen.button(Lang.t(act, "logout"), new Ui.Action() {
                public void run() { PublicScreens.logout(act); }
            });
        }
    }

    private static String friendPresenceLabel(boolean on) {
        return "Friend online and offline announcements, "
            + (on ? "On" : "Off") + ". Tap to turn "
            + (on ? "off" : "on");
    }

    private static String personalLabel(boolean on) {
        return "Personal messages notifications, "
            + (on ? "On" : "Off") + ". Tap to turn "
            + (on ? "off" : "on");
    }

    private static String publicChatLabel(boolean on) {
        return "Public chat notifications, "
            + (on ? "On" : "Off") + ". Tap to turn "
            + (on ? "off" : "on");
    }

    private static String backgroundLabel(boolean on) {
        return "Background playback, " + (on ? "On" : "Off")
            + ". Tap to turn " + (on ? "off" : "on");
    }

    /** Poll notification choices, moved from View polls
     *  (same saved choices, phone and server). Also syncs
     *  the public-chat choice from the server. */
    private static void addPollRows(final MainActivity act,
            final Ui.Screen screen,
            final Button[] publicChatBtn) {
        final String[][] pollEvents = {
            {"created", "pollCreated",
                "New poll notifications"},
            {"vote", "pollVote",
                "Vote notifications, who voted on whose poll"},
            {"ended", "pollEnded", "Poll ended notifications"},
        };
        final boolean[][] pollNotif = new boolean[3][1];
        final Button[][] notifBtn = new Button[3][1];
        for (int i = 0; i < pollEvents.length; i++) {
            final int idx = i;
            final String event = pollEvents[i][0];
            final String serverKey = pollEvents[i][1];
            final String label = pollEvents[i][2];
            pollNotif[idx][0] =
                BcwNotifications.pollEventOn(act, event);
            notifBtn[idx][0] = screen.button(
                pollLabel(label, pollNotif[idx][0]),
                new Ui.Action() {
                    public void run() {
                        pollNotif[idx][0] = !pollNotif[idx][0];
                        ApiClient.prefs(act).edit().putBoolean(
                            BcwNotifications.pollPrefKey(event),
                            pollNotif[idx][0]).apply();
                        Ui.relabel(notifBtn[idx][0],
                            pollLabel(label, pollNotif[idx][0]));
                        JSONObject body = new JSONObject();
                        try {
                            body.put(serverKey, pollNotif[idx][0]);
                        } catch (Exception ignored) {}
                        ApiClient.post(act,
                            "/api/push/preferences", body,
                            new ApiClient.Callback() {
                                public void onOk(JSONObject data) {
                                    screen.announce(label
                                        + (pollNotif[idx][0]
                                            ? " on." : " off."));
                                }
                                public void onError(
                                        ApiClient.ApiException e) {
                                    screen.err("Choice saved on "
                                        + "this phone. It could "
                                        + "not be saved on the "
                                        + "server: "
                                        + e.getMessage());
                                }
                            });
                    }
                });
        }
        if (ApiClient.isAdmin()) return;
        ApiClient.get(act, "/api/push/preferences", true,
            new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    if (!act.isCurrent(screen)) return;
                    JSONObject prefs =
                        ApiClient.obj(data, "preferences");
                    if (prefs.has("publicChat")
                            && publicChatBtn[0] != null) {
                        boolean on = prefs.optBoolean(
                            "publicChat", true);
                        ApiClient.prefs(act).edit().putBoolean(
                            "bcw_public_chat_notifications",
                            on).apply();
                        Ui.relabel(publicChatBtn[0],
                            publicChatLabel(on));
                    }
                    for (int i = 0; i < pollEvents.length; i++) {
                        String serverKey = pollEvents[i][1];
                        if (!prefs.has(serverKey)) continue;
                        pollNotif[i][0] = prefs.optBoolean(
                            serverKey, true);
                        ApiClient.prefs(act).edit().putBoolean(
                            BcwNotifications.pollPrefKey(
                                pollEvents[i][0]),
                            pollNotif[i][0]).apply();
                        Ui.relabel(notifBtn[i][0],
                            pollLabel(pollEvents[i][2],
                                pollNotif[i][0]));
                    }
                }
                public void onError(ApiClient.ApiException e) {}
            });
    }

    private static String pollLabel(String label, boolean on) {
        return label + ", " + (on ? "On" : "Off")
            + ". Tap to turn " + (on ? "off" : "on");
    }
}
