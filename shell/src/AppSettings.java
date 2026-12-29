package __PACKAGE__;

import android.content.Context;
import android.os.Build;
import android.widget.Button;
import org.json.JSONObject;

/**
 * Settings (owner design 2026-12-22 night; categories
 * 2026-12-26): one place on Home, before Account. The main
 * Settings screen is a short list of categories, never one
 * huge list, so future options stay manageable: each
 * category opens its own screen with the related settings.
 * Inside: Auto download, notification and
 * notification-sound choices (moved here from My profile,
 * View polls and the Admin dashboard - the same saved
 * choices, no duplication), language and dark mode, the
 * file-open choice and player background playback.
 * File Manager and Player settings are the SAME shared
 * settings: their entry points inside File Manager and
 * BCW Player open the same screens and the same saved
 * choices, so a change anywhere reflects everywhere.
 * Only important long-term On/Off options (such as Auto
 * selfie, default Off) also appear here; detailed choices
 * stay inside their own tool (owner order 2026-12-26).
 */
public final class AppSettings {
    private AppSettings() {}

    /**
     * Auto selfie capture (owner order 2026-12-26): default
     * Off, because a sighted helper may use the phone
     * manually; the member can turn it On here or in the
     * camera tool. Both places MUST read/write this one
     * saved choice through these helpers, never a second
     * key, so the two can never disagree.
     */
    public static final String AUTO_SELFIE_PREF = "bcw_auto_selfie";
    public static boolean autoSelfieOn(Context ctx) {
        return ApiClient.prefs(ctx)
            .getBoolean(AUTO_SELFIE_PREF, false);
    }
    public static void setAutoSelfie(Context ctx, boolean on) {
        ApiClient.prefs(ctx).edit()
            .putBoolean(AUTO_SELFIE_PREF, on).apply();
    }

    /** Main Settings: categories only, one swipe each. */
    public static Ui.Screen screen(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "Settings");
        final boolean admin = ApiClient.isAdmin();

        screen.button("Auto download. Which chat files "
                + "download by themselves",
            new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return autoDownloadScreen(act);
                        }
                    });
                }
            });
        screen.button("Voice messages. Play next voice "
                + "message by itself",
            new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return voiceMessagesScreen(act);
                        }
                    });
                }
            });
        screen.button(admin
                ? "Notifications. Polls and notification sounds"
                : "Notifications. Chat, personal messages, "
                    + "polls, friend announcements and sounds",
            new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return notificationsScreen(act);
                        }
                    });
                }
            });
        screen.button("Language and dark mode",
            new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return languageScreen(act);
                        }
                    });
                }
            });
        screen.button(admin
                ? "Files and player. Opening files"
                : "Files and player. Opening files, "
                    + "background playback and Player Settings",
            new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return filesPlayerScreen(act);
                        }
                    });
                }
            });
        if (!admin) {
            // Camera/selfie is a Tools Pro member tool; the
            // light Admin app has no camera settings, the
            // same rule as the full BCW Player above.
            screen.button("Camera and selfie. "
                    + "Auto selfie capture",
                new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return cameraScreen(act);
                            }
                        });
                    }
                });
        }
        if (!admin && !FeatureStates.isHidden(act,
                FeatureStates.HELP_CENTRE)) {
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
        screen.button("Privacy. Crash reports",
            new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return privacyScreen(act);
                        }
                    });
                }
            });
        screen.button(admin
                ? "About. Version and What's new"
                : "About. Version, What's new and log out",
            new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return aboutScreen(act);
                        }
                    });
                }
            });
        screen.placeStatus();
        NativeTools.backButton(screen);
        return screen;
    }

    private static Ui.Screen autoDownloadScreen(
            final MainActivity act) {
        final Ui.Screen screen =
            new Ui.Screen(act, "Auto download");
        screen.hint("Choose which chat files download by "
            + "themselves when they arrive. A type that is "
            + "off shows a Download button in the chat "
            + "instead. Voice notes always download by "
            + "themselves; there is no option for them.");
        Attachments.addAutoDownloadRows(act, screen);
        screen.placeStatus();
        NativeTools.backButton(screen);
        return screen;
    }

    /** Voice messages (owner order 2026-12-29):
     *  consecutive voice messages play one after another
     *  by themselves, also with the screen off, until a
     *  text, file or other item breaks the run. Default
     *  On, because the owner ordered the behaviour
     *  itself; the member can turn it Off here. Same
     *  screen and same saved choice in both apps. */
    private static Ui.Screen voiceMessagesScreen(
            final MainActivity act) {
        final Ui.Screen screen =
            new Ui.Screen(act, "Voice messages");
        final boolean[] autoplay = {
            VoiceNote.autoplayOn(act)};
        final Button[] autoplayBtn = new Button[1];
        autoplayBtn[0] = screen.button(
            autoplayLabel(autoplay[0]), new Ui.Action() {
            public void run() {
                autoplay[0] = !autoplay[0];
                VoiceNote.setAutoplay(act, autoplay[0]);
                Ui.relabel(autoplayBtn[0],
                    autoplayLabel(autoplay[0]));
                screen.announce(
                    "Play next voice message by itself "
                        + (autoplay[0] ? "on." : "off."));
            }
        });
        screen.hint("Play next voice message by itself is "
            + "On by default. When it is On, tapping Play "
            + "on a voice message also plays the voice "
            + "messages right after it, one by one, even "
            + "if you leave the app or turn the screen "
            + "off. A text message, file or other item "
            + "between voice messages stops the run; tap "
            + "Play on the next voice message to start "
            + "again from there. Pause pauses the run, "
            + "and Stop in the notification or leaving "
            + "the chat ends it. When it is Off, only the "
            + "voice message you tap plays.");
        screen.placeStatus();
        NativeTools.backButton(screen);
        return screen;
    }

    private static String autoplayLabel(boolean on) {
        return "Play next voice message by itself, "
            + (on ? "On" : "Off") + ". Tap to turn "
            + (on ? "off" : "on");
    }

    private static Ui.Screen notificationsScreen(
            final MainActivity act) {
        final Ui.Screen screen =
            new Ui.Screen(act, "Notifications");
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
                                act.replaceCurrent(
                                    notificationsScreen(act));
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
        screen.placeStatus();
        NativeTools.backButton(screen);
        return screen;
    }

    private static Ui.Screen languageScreen(
            final MainActivity act) {
        final Ui.Screen screen =
            new Ui.Screen(act, "Language and dark mode");
        Lang.addButton(screen, new Ui.Factory() {
            public Ui.Screen create() {
                return languageScreen(act);
            }
        });
        screen.placeStatus();
        NativeTools.backButton(screen);
        return screen;
    }

    private static Ui.Screen filesPlayerScreen(
            final MainActivity act) {
        final Ui.Screen screen =
            new Ui.Screen(act, "Files and player");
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
        screen.placeStatus();
        NativeTools.backButton(screen);
        return screen;
    }

    private static Ui.Screen cameraScreen(
            final MainActivity act) {
        final Ui.Screen screen =
            new Ui.Screen(act, "Camera and selfie");
        final boolean[] autoSelfie = {autoSelfieOn(act)};
        final Button[] autoSelfieBtn = new Button[1];
        autoSelfieBtn[0] = screen.button(
            autoSelfieLabel(autoSelfie[0]), new Ui.Action() {
            public void run() {
                autoSelfie[0] = !autoSelfie[0];
                setAutoSelfie(act, autoSelfie[0]);
                Ui.relabel(autoSelfieBtn[0],
                    autoSelfieLabel(autoSelfie[0]));
                screen.announce("Auto selfie capture "
                    + (autoSelfie[0] ? "on." : "off."));
            }
        });
        screen.hint("Auto selfie is Off by default. When it "
            + "is On, the camera takes the selfie by itself "
            + "when your face is in the right position. When "
            + "it is Off, you or a sighted helper take the "
            + "photo manually. Detailed camera choices stay "
            + "inside the camera tool itself.");
        if (!ApiClient.isAdmin()) {
            screen.hint("Face guidance uses Google ML Kit "
                + "offline on this phone. Your photo and "
                + "face are not sent to Google; ML Kit sends "
                + "Google technical usage and performance "
                + "information, as its terms require us to "
                + "tell you.");
        }
        screen.placeStatus();
        NativeTools.backButton(screen);
        return screen;
    }

    /** Privacy: automatic crash reports (Crashlytics,
     *  owner order 2026-12-26). On by default so a crash
     *  reaches the owner with its cause without the
     *  member sending anything; the member can turn it
     *  Off here. Same screen in both apps. */
    private static Ui.Screen privacyScreen(
            final MainActivity act) {
        final Ui.Screen screen =
            new Ui.Screen(act, "Privacy");
        final boolean[] crash = {PushClient.crashReportsOn(act)};
        final Button[] crashBtn = new Button[1];
        crashBtn[0] = screen.button(
            crashReportsLabel(crash[0]), new Ui.Action() {
            public void run() {
                crash[0] = !crash[0];
                PushClient.setCrashReports(act, crash[0]);
                Ui.relabel(crashBtn[0],
                    crashReportsLabel(crash[0]));
                screen.announce("Crash reports "
                    + (crash[0] ? "on." : "off."));
            }
        });
        screen.hint("Crash reports are On by default. If "
            + "the app crashes, a report goes by itself "
            + "to the BCW owner: the cause of the crash, "
            + "the app version, the phone model and the "
            + "Android version. Your name, phone number, "
            + "email, messages and files are never "
            + "included, and you never have to send "
            + "anything or tap a notification. Turn this "
            + "Off if you do not want crash reports "
            + "sent; Off takes full effect from the next "
            + "time the app starts, and reports stored "
            + "on this phone but not yet sent are "
            + "deleted.");
        screen.placeStatus();
        NativeTools.backButton(screen);
        return screen;
    }

    private static String crashReportsLabel(boolean on) {
        return "Crash reports, " + (on ? "On" : "Off")
            + ". Tap to turn " + (on ? "off" : "on");
    }

    /** About: app version (never on Home), What's new, and
     *  Log out last by merit (owner 2026-12-24). */
    private static Ui.Screen aboutScreen(
            final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "About");
        screen.line("BCW Tools Pro version "
            + ApiClient.installedVersionName(act));
        screen.button(Changelog.BUTTON_LABEL, new Ui.Action() {
            public void run() { Changelog.open(act); }
        });
        if (!ApiClient.isAdmin()) {
            screen.button(Lang.t(act, "logout"), new Ui.Action() {
                public void run() { PublicScreens.logout(act); }
            });
        }
        screen.placeStatus();
        NativeTools.backButton(screen);
        return screen;
    }

    private static String autoSelfieLabel(boolean on) {
        return "Auto selfie capture, " + (on ? "On" : "Off")
            + ". Tap to turn " + (on ? "off" : "on");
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
