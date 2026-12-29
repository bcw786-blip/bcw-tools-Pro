package __PACKAGE__;

import android.content.ContentValues;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.File;
import java.io.FileInputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * BCW Admin Live Voice Room section: one neat hub beside Chat on
 * the dashboard and inside the Chat hub. Sections follow the five
 * separate voiceRoom rights (owner has all; the server enforces
 * the same rights on every call):
 *   voiceRoomModeration - mute, kick, ban, seat/hand, reports,
 *                         room chat delete/clear
 *   voiceRoomEvent      - approve event requests, end events
 *   voiceRoomRecording  - record the room on this phone
 *   voiceRoomHostGrant  - grant/revoke hosts and music permission
 *   voiceRoomSettings   - seats, idle time, bitrate, warnings
 *
 * Admin API (backend/src/voiceroom.js, exact shapes):
 *   GET  /api/admin/voice-room  {state,settings,hosts,bans,
 *        usage,unreadReports,missingSecrets,permissions}
 *   POST /api/admin/voice-room/settings {title,seatCount,
 *        idleReleaseSeconds,idleWarningSeconds,audioBitrateKbps,
 *        freeLimitWarningPercent}
 *   POST /api/admin/voice-room/event {enabled,title,startsAt,
 *        endsAt} (ISO times; enabled false ends the event)
 *   POST /api/admin/voice-room/hosts/:userId {musicAllowed}
 *   POST /api/admin/voice-room/hosts/:userId/revoke
 *   POST /api/admin/voice-room/recording {active}
 *   POST /api/admin/voice-room/users/:userId/{mute,unmute,
 *        chat-mute,chat-unmute,kick,room-ban,room-unban,mic-ban,
 *        mic-unban,seat-release,hand-clear} {minutes?,reason?}
 *   GET  /api/admin/voice-room/reports?status=open
 *   POST /api/admin/voice-room/reports/:id/resolve | /read
 *   GET  /api/admin/voice-room/usage?days=30
 *   GET  /api/admin/voice-room/mic-report?date=YYYY-MM-DD
 *   GET  /api/admin/voice-room/chat
 *   POST /api/admin/voice-room/chat/clear
 *   POST /api/admin/voice-room/chat/:id/delete
 * Most POSTs answer with the full admin payload plus message.
 */
public final class VoiceRoomAdmin {
    private VoiceRoomAdmin() {}

    /** Section visible to EVERY admin (owner 2026-12-18:
     *  team admins must at least see and join the room;
     *  controls inside follow their voice rights, owner all). */
    public static boolean hasAnyRight(MainActivity act) {
        return true;
    }

    public static boolean hasControlRight(MainActivity act) {
        return ApiClient.can(act, "voiceRoomModeration")
            || ApiClient.can(act, "voiceRoomEvent")
            || ApiClient.can(act, "voiceRoomRecording")
            || ApiClient.can(act, "voiceRoomHostGrant")
            || ApiClient.can(act, "voiceRoomSettings");
    }

    private interface DataCallback {
        void onData(JSONObject data, VoiceRoom.State state);
    }

    private static void load(final MainActivity act,
                             final Ui.Screen screen,
                             final DataCallback cb) {
        ApiClient.get(act, "/api/admin/voice-room", true,
            new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    if (act.isCurrent(screen)) {
                        cb.onData(data, VoiceRoom.State.parse(data));
                    }
                }
                public void onError(ApiClient.ApiException e) {
                    if (act.isCurrent(screen)) {
                        screen.err("The voice room could not load. "
                            + e.getMessage());
                    }
                }
            });
    }

    private static void post(final MainActivity act,
                             final Ui.Screen screen, String path,
                             JSONObject body, final String done) {
        post(act, screen, path, body, done, null);
    }

    /** refresh rebuilds the current screen after success so
     *  labels (host, muted, banned...) never go stale. */
    private static void post(final MainActivity act,
                             final Ui.Screen screen, String path,
                             JSONObject body, final String done,
                             final Ui.Factory refresh) {
        ApiClient.post(act, path, body, new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                String msg = ApiClient.s(data, "message");
                if (refresh != null && act.isCurrent(screen)) {
                    Ui.Screen fresh = refresh.create();
                    act.replaceCurrent(fresh);
                    fresh.ok(msg.isEmpty() ? done : msg);
                } else {
                    screen.ok(msg.isEmpty() ? done : msg);
                }
            }
            public void onError(ApiClient.ApiException e) {
                screen.err(e.getMessage());
            }
        });
    }

    private static String userPath(String userId, String action) {
        return "/api/admin/voice-room/users/"
            + ApiClient.enc(userId) + "/" + action;
    }

    // ---------- hub ----------
    public static Ui.Screen hub(final MainActivity act) {
        // Hub controls below are for the Official room; any
        // other room is entered from the rooms list first.
        ApiClient.voiceRoomId = null;
        final Ui.Screen screen =
            new Ui.Screen(act, "Live Voice Room, admin");
        final TextView status = screen.loading();
        screen.line(VoiceRoom.NOTICE);
        screen.hint("Admin panel can view any room as a "
            + "listener. No direct mic seat from Admin panel "
            + "unless the Owner turns Admin default mic on; "
            + "otherwise take a seat from the public app. "
            + "The Owner has Take mic in every room.");
        screen.button("View rooms, choose a room to listen", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return VoiceRoom.room(act);
                    }
                });
            }
        });
        if (ApiClient.isOwner(act)) {
            screen.button("Take mic, Owner, choose a room",
                new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return VoiceRoom.room(act);
                            }
                        });
                    }
                });
        }
        if (ApiClient.can(act, "voiceRoomEvent")) {
            screen.button("Official room, start and end",
                new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return eventMode(act);
                            }
                        });
                    }
                });
        }
        if (ApiClient.can(act, "voiceRoomHostGrant")) {
            screen.button("Official room hosts and music permission",
                new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return hostsMusic(act);
                            }
                        });
                    }
                });
        }
        if (ApiClient.can(act, "voiceRoomModeration")) {
            screen.button("Official room people, mute remove ban",
                new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return people(act);
                            }
                        });
                    }
                });
            screen.button("Official room moderators", new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return moderators(act);
                        }
                    });
                }
            });
            // Reports live only in the existing Reports hub
            // (Admin Chat); no duplicate entry here.
            screen.button("Official room chat moderation", new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return chatModeration(act);
                        }
                    });
                }
            });
        }
        if (ApiClient.can(act, "voiceRoomSettings")
                || ApiClient.can(act, "voiceRoomModeration")) {
        screen.button("Room usage", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return usage(act);
                    }
                });
            }
        });
        }
        if (ApiClient.can(act, "voiceRoomModeration")
                || ApiClient.can(act, "voiceRoomSettings")) {
            screen.button("Mic report, who spoke how long",
                new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return micReport(act, "");
                            }
                        });
                    }
                });
        }
        if (ApiClient.can(act, "voiceRoomSettings")) {
            screen.button("Official room settings, seats and idle time",
                new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return settings(act);
                            }
                        });
                    }
                });
        }
        if (ApiClient.can(act, "voiceRoomRecording")) {
            screen.button("Recording, files on this phone",
                new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return recording(act);
                            }
                        });
                    }
                });
        }
        screen.placeStatus();
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        load(act, screen, new DataCallback() {
            public void onData(JSONObject data, VoiceRoom.State state) {
                StringBuilder sb = new StringBuilder(
                    VoiceRoom.presentLabel("Live Voice Room",
                        state.present));
                if (state.eventActive()) {
                    sb.append(". Event is live");
                } else if (state.eventScheduled()) {
                    sb.append(". Event scheduled");
                } else {
                    sb.append(". No event running");
                }
                String title = state.eventTitle();
                if (!title.isEmpty()) sb.append(": ").append(title);
                sb.append(state.recordingOn()
                    ? ". Recording is on." : ". Recording is off.");
                int unread = data.optInt("unreadReports", 0);
                if (unread > 0) {
                    sb.append(" Total ").append(unread)
                        .append(unread == 1
                            ? " unread report waiting."
                            : " unread reports waiting.");
                }
                JSONArray missing =
                    ApiClient.arr(data, "missingSecrets");
                if (missing.length() > 0) {
                    sb.append(" Server setup still needed: ");
                    for (int i = 0; i < missing.length(); i++) {
                        if (i > 0) sb.append(", ");
                        sb.append(missing.optString(i, ""));
                    }
                    sb.append(". Voice will not connect until "
                        + "these are set on the server.");
                }
                status.setText(sb.toString());
                status.setFocusable(true);
                status.setImportantForAccessibility(
                    android.view.View.IMPORTANT_FOR_ACCESSIBILITY_YES);
            }
        });
        return screen;
    }

    // ---------- event ----------
    /** "2026-12-20 20:00" Pakistan time -> ISO UTC for the
     *  server; an already-ISO value passes through; empty is
     *  null (no fixed start/end). Returns "" when unreadable. */
    static String pakistanToIso(String text) {
        String value = text == null ? "" : text.trim();
        if (value.isEmpty()) return null;
        if (value.contains("T")) return value;
        String[] patterns = {"yyyy-MM-dd HH:mm", "yyyy-MM-dd HH:mm:ss"};
        for (String pattern : patterns) {
            try {
                SimpleDateFormat in =
                    new SimpleDateFormat(pattern, Locale.ENGLISH);
                in.setTimeZone(TimeZone.getTimeZone("Asia/Karachi"));
                in.setLenient(false);
                Date date = in.parse(value);
                SimpleDateFormat out = new SimpleDateFormat(
                    "yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ENGLISH);
                out.setTimeZone(TimeZone.getTimeZone("UTC"));
                return out.format(date);
            } catch (Exception ignored) {}
        }
        return "";
    }

    /** ISO time -> "2026-12-20 20:00" Pakistan time for the field. */
    static String isoToPakistanField(String iso) {
        if (iso == null || iso.isEmpty()) return "";
        String[] patterns = {
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
        };
        for (String pattern : patterns) {
            try {
                SimpleDateFormat in =
                    new SimpleDateFormat(pattern, Locale.ENGLISH);
                in.setTimeZone(TimeZone.getTimeZone("UTC"));
                Date date = in.parse(iso);
                SimpleDateFormat out = new SimpleDateFormat(
                    "yyyy-MM-dd HH:mm", Locale.ENGLISH);
                out.setTimeZone(TimeZone.getTimeZone("Asia/Karachi"));
                return out.format(date);
            } catch (Exception ignored) {}
        }
        return iso;
    }

    private static Ui.Screen eventMode(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act,
            "Official room, start and end");
        final TextView status = screen.loading();
        screen.hint("The Official room is made only by the "
            + "Owner here in the Admin panel, is named "
            + "Official room, and the Owner can end it any "
            + "time. Admins create normal public rooms like "
            + "everyone. Member event requests are approved "
            + "in Approvals, Event requests. "
            + "While an event is live, only granted hosts can "
            + "use the mic and music. Server auto-recording "
            + "is not available yet; recording stays on the "
            + "Admin phone as before, and ending the event "
            + "stops recording state.");
        final android.widget.EditText eventTitle =
            screen.field("Official room title, fixed",
                Ui.INPUT_TEXT);
        eventTitle.setText("Official room");
        eventTitle.setEnabled(false);
        screen.placeStatus();
        screen.button("Start Official room now",
            new Ui.Action() {
                public void run() {
                    String title = "Official room";
                    JSONObject body = new JSONObject();
                    try {
                        body.put("enabled", true);
                        body.put("title", title);
                    } catch (Exception ignored) {}
                    post(act, screen,
                        "/api/admin/voice-room/event", body,
                        "Official room started: "
                            + title + ". It is pinned at "
                            + "the top of the rooms list "
                            + "while running.",
                        new Ui.Factory() {
                            public Ui.Screen create() {
                                return eventMode(act);
                            }
                        });
                }
            });
        screen.button("Open event requests in Approvals",
            new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return AdminScreens.eventRequests(act);
                        }
                    });
                }
            });
        screen.button("End Official room now, open the room to all",
            new Ui.Action() {
                public void run() {
                    post(act, screen, "/api/admin/voice-room/event",
                        ApiClient.body("enabled", false),
                        "Event ended. The room is open to all.",
                        new Ui.Factory() {
                            public Ui.Screen create() {
                                return eventMode(act);
                            }
                        });
                }
            });
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        load(act, screen, new DataCallback() {
            public void onData(JSONObject data,
                    VoiceRoom.State state) {
                StringBuilder sb = new StringBuilder();
                if (state.eventActive()) sb.append("Event is live");
                else if (state.eventScheduled()) {
                    sb.append("Event is scheduled");
                } else sb.append("No event running");
                if (!state.eventTitle().isEmpty()) {
                    sb.append(": ").append(state.eventTitle());
                }
                sb.append(".");
                String startsAt = ApiClient.fmtDate(
                    VoiceEngine.firstStr(state.event, "startsAt"));
                String endsAt = ApiClient.fmtDate(
                    VoiceEngine.firstStr(state.event, "endsAt"));
                if (!startsAt.isEmpty()) {
                    sb.append(" Starts ").append(startsAt)
                        .append(".");
                }
                if (!endsAt.isEmpty()) {
                    sb.append(" Ends ").append(endsAt).append(".");
                }
                status.setText(sb.toString());
                status.setFocusable(true);
                status.setImportantForAccessibility(
                    android.view.View
                        .IMPORTANT_FOR_ACCESSIBILITY_YES);
            }
        });
        return screen;
    }

    // ---------- hosts / music ----------
    private static Ui.Screen hostsMusic(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act,
            "Official room hosts and music permission");
        screen.hint("Hosts can use the mic during an event. "
            + "Music permission also lets a host play music. "
            + "Granting music makes the person a host too.");
        final LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        screen.add(box);
        box.addView(Ui.loadingText(act));
        screen.placeStatus();
        screen.button("Refresh people", new Ui.Action() {
            public void run() {
                act.replaceCurrent(hostsMusic(act));
            }
        });
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        load(act, screen, new DataCallback() {
            public void onData(JSONObject data,
                               final VoiceRoom.State state) {
                box.removeAllViews();
                JSONArray hosts = ApiClient.arr(data, "hosts");
                java.util.Set<String> listed =
                    new java.util.HashSet<String>();
                boolean any = false;
                for (int i = 0; i < state.participants.length(); i++) {
                    final JSONObject p =
                        state.participants.optJSONObject(i);
                    if (p == null
                            || p.optBoolean("isAdmin", false)) {
                        continue;
                    }
                    any = true;
                    listed.add(VoiceRoom.personId(p));
                    addHostButtons(act, screen, box,
                        VoiceRoom.personId(p),
                        VoiceRoom.personName(p),
                        VoiceRoom.personLabel(p, state.myId()),
                        p.optBoolean("isHost", false),
                        p.optBoolean("musicAllowed", false));
                }
                // Granted hosts who are not in the room right now.
                for (int i = 0; i < hosts.length(); i++) {
                    JSONObject h = hosts.optJSONObject(i);
                    if (h == null) continue;
                    String id = VoiceEngine.firstStr(h, "userId");
                    if (listed.contains(id)) continue;
                    any = true;
                    String name = VoiceRoom.personName(h);
                    addHostButtons(act, screen, box, id, name,
                        name + ", host, not in the room now"
                            + (h.optBoolean("musicAllowed", false)
                                ? ", can play music" : ""),
                        true, h.optBoolean("musicAllowed", false));
                }
                if (!any) {
                    box.addView(Ui.lineText(act,
                        "Nobody is in the room yet. "
                        + "People appear here after they join."));
                }
                Ui.applyTheme(box);
            }
        });
        return screen;
    }

    private static void addHostButtons(
            final MainActivity act, final Ui.Screen screen,
            LinearLayout box, final String id, final String name,
            String label, final boolean host, final boolean music) {
        box.addView(Ui.lineText(act, label));
        Ui.Factory refresh = new Ui.Factory() {
            public Ui.Screen create() { return hostsMusic(act); }
        };
        if (!host) {
            screen.buttonIn(box, "Make host: " + name, 0,
                new Ui.Action() {
                    public void run() {
                        post(act, screen,
                            "/api/admin/voice-room/hosts/"
                                + ApiClient.enc(id),
                            ApiClient.body("musicAllowed", false),
                            name + " is now a host.", refresh);
                    }
                });
        } else {
            screen.buttonIn(box, "Remove host from " + name, 0,
                new Ui.Action() {
                    public void run() {
                        post(act, screen,
                            "/api/admin/voice-room/hosts/"
                                + ApiClient.enc(id) + "/revoke",
                            new JSONObject(),
                            name + " is no longer a host.", refresh);
                    }
                });
        }
        screen.buttonIn(box, (music
                ? "Remove music permission from "
                : "Give music permission to ") + name, 0,
            new Ui.Action() {
                public void run() {
                    post(act, screen,
                        "/api/admin/voice-room/hosts/"
                            + ApiClient.enc(id),
                        ApiClient.body("musicAllowed", !music),
                        music
                            ? "Music permission removed from "
                                + name + "."
                            : name + " can now play music.",
                        refresh);
                }
            });
    }

    // ---------- people / moderation ----------
    /** Current room moderators, with remove buttons. */
    private static Ui.Screen moderators(final MainActivity act) {
        final Ui.Screen screen =
            new Ui.Screen(act, "Official room moderators");
        screen.hint("A moderator can mute, chat-mute, release "
            + "a mic seat, clear a raised hand and remove a "
            + "member while the Admin team is not in the room. "
            + "Make a moderator from People in the room, or by "
            + "tapping their mic in the room. You can remove "
            + "moderator standing at any time.");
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
        load(act, screen, new DataCallback() {
            public void onData(JSONObject data,
                    VoiceRoom.State state) {
                box.removeAllViews();
                org.json.JSONArray mods =
                    ApiClient.arr(data, "moderators");
                if (mods.length() == 0) {
                    box.addView(Ui.lineText(act,
                        "No moderators right now."));
                    return;
                }
                for (int i = 0; i < mods.length(); i++) {
                    final org.json.JSONObject m =
                        mods.optJSONObject(i);
                    if (m == null) continue;
                    final String userId = ApiClient.s(m, "userId");
                    String name = ApiClient.s(m, "name");
                    if (name.isEmpty()) name = "Member";
                    final String label = name + ", moderator";
                    screen.buttonIn(box,
                        label + ". Tap to remove moderator "
                            + "standing", 0, new Ui.Action() {
                            public void run() {
                                post(act, screen,
                                    "/api/admin/voice-room/"
                                        + "moderators/"
                                        + ApiClient.enc(userId)
                                        + "/remove",
                                    new JSONObject(),
                                    "Moderator standing removed.",
                                    new Ui.Factory() {
                                        public Ui.Screen create() {
                                            return moderators(act);
                                        }
                                    });
                            }
                        });
                }
                Ui.applyTheme(box);
            }
        });
        return screen;
    }

    private static Ui.Screen people(final MainActivity act) {
        final Ui.Screen screen =
            new Ui.Screen(act, "People in the room");
        screen.hint("Tap a person to mute, remove or ban them, "
            + "release their seat, or clear a raised hand.");
        final LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        screen.add(box);
        box.addView(Ui.loadingText(act));
        screen.placeStatus();
        screen.button("Refresh people", new Ui.Action() {
            public void run() { act.replaceCurrent(people(act)); }
        });
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        load(act, screen, new DataCallback() {
            public void onData(JSONObject data,
                               final VoiceRoom.State state) {
                box.removeAllViews();
                if (state.participants.length() == 0) {
                    box.addView(Ui.lineText(act,
                        "Nobody is in the room yet."));
                }
                for (int i = 0; i < state.participants.length(); i++) {
                    final JSONObject p =
                        state.participants.optJSONObject(i);
                    if (p == null) continue;
                    screen.buttonIn(box,
                        VoiceRoom.personLabel(p, state.myId()), 0,
                        new Ui.Action() {
                            public void run() {
                                act.navShow(new Ui.Factory() {
                                    public Ui.Screen create() {
                                        return VoiceRoom.person(
                                            act, p, state);
                                    }
                                });
                            }
                        });
                }
                // Current bans, each with its undo button.
                JSONArray bans = ApiClient.arr(data, "bans");
                if (bans.length() > 0) {
                    box.addView(Ui.lineText(act,
                        "Bans and mutes in force now"));
                    for (int i = 0; i < bans.length(); i++) {
                        JSONObject b = bans.optJSONObject(i);
                        if (b == null) continue;
                        final String id =
                            VoiceEngine.firstStr(b, "userId");
                        final String name = VoiceRoom.personName(b);
                        String kind =
                            VoiceEngine.firstStr(b, "kind");
                        String until = ApiClient.fmtDate(
                            VoiceEngine.firstStr(b, "expiresAt"));
                        box.addView(Ui.lineText(act,
                            name + ", " + banLabel(kind)
                            + (until.isEmpty()
                                ? ", until an admin removes it"
                                : ", until " + until)));
                        final String undo = undoAction(kind);
                        if (!undo.isEmpty()) {
                            screen.buttonIn(box,
                                "Remove this from " + name
                                    + ": " + banLabel(kind), 0,
                                new Ui.Action() {
                                    public void run() {
                                        post(act, screen,
                                            userPath(id, undo),
                                            new JSONObject(),
                                            "Removed for " + name
                                                + ".",
                                            new Ui.Factory() {
                                                public Ui.Screen
                                                        create() {
                                                    return people(act);
                                                }
                                            });
                                    }
                                });
                        }
                    }
                }
                Ui.applyTheme(box);
            }
        });
        return screen;
    }

    private static String banLabel(String kind) {
        if ("room".equals(kind)) return "banned from the room";
        if ("kick".equals(kind)) return "removed from the room";
        if ("mic".equals(kind)) return "banned from the mic";
        if ("mic_mute".equals(kind)) return "mic muted";
        if ("chat_mute".equals(kind)) return "muted in room chat";
        return kind;
    }

    private static String undoAction(String kind) {
        if ("room".equals(kind) || "kick".equals(kind)) {
            return "room-unban";
        }
        if ("mic".equals(kind)) return "mic-unban";
        if ("mic_mute".equals(kind)) return "unmute";
        if ("chat_mute".equals(kind)) return "chat-unmute";
        return "";
    }

    /** Moderation buttons on a person's screen (Admin only). */
    static void addPersonModeration(final MainActivity act,
                                    final Ui.Screen screen,
                                    final JSONObject person) {
        final String name = VoiceRoom.personName(person);
        final String id = VoiceRoom.personId(person);
        if (id.isEmpty()) return;
        if (person.optBoolean("isAdmin", false)
                || id.startsWith("admin:")) {
            screen.line("Admin team members cannot be muted, "
                + "removed or banned here.");
            return;
        }
        if (ApiClient.can(act, "voiceRoomModeration")) {
            screen.subheading("Admin moderation");
            // Temporary moderator (owner 2026-12-21): helps
            // mute/remove while the Admin team is away. Owner/
            // Admin can remove moderator standing at any time.
            final boolean isModerator =
                person.optBoolean("isModerator", false);
            screen.button(isModerator
                    ? "Remove moderator standing from " + name
                    : "Make " + name + " a room moderator",
                new Ui.Action() {
                    public void run() {
                        post(act, screen,
                            "/api/admin/voice-room/moderators/"
                                + ApiClient.enc(id)
                                + (isModerator ? "/remove" : ""),
                            new JSONObject(),
                            isModerator
                                ? name + " is no longer a room "
                                    + "moderator."
                                : name + " is now a room "
                                    + "moderator.");
                    }
                });
            final boolean micMuted =
                person.optBoolean("micMuted", false);
            screen.button((micMuted ? "Unmute " : "Mute ") + name
                    + " mic in the room", new Ui.Action() {
                public void run() {
                    post(act, screen,
                        userPath(id, micMuted ? "unmute" : "mute"),
                        new JSONObject(),
                        micMuted ? name + " mic is unmuted."
                            : name + " mic is muted.");
                }
            });
            screen.button("Mute " + name + " in room chat",
                new Ui.Action() {
                    public void run() {
                        post(act, screen,
                            userPath(id, "chat-mute"),
                            new JSONObject(),
                            name + " is muted in room chat.");
                    }
                });
            screen.button("Unmute " + name + " in room chat",
                new Ui.Action() {
                    public void run() {
                        post(act, screen,
                            userPath(id, "chat-unmute"),
                            new JSONObject(),
                            name + " can write in room chat again.");
                    }
                });
            if (VoiceRoom.personSeat(person) > 0) {
                screen.button("Release mic seat of " + name,
                    new Ui.Action() {
                        public void run() {
                            post(act, screen,
                                userPath(id, "seat-release"),
                                new JSONObject(),
                                name + " mic seat was released.");
                        }
                    });
            }
            if (person.optBoolean("handRaised", false)) {
                screen.button("Clear raised hand of " + name,
                    new Ui.Action() {
                        public void run() {
                            post(act, screen,
                                userPath(id, "hand-clear"),
                                new JSONObject(),
                                name + " raised hand was cleared.");
                        }
                    });
            }
            screen.button("Remove " + name
                    + " from the room for 10 minutes",
                new Ui.Action() {
                    public void run() {
                        ChatOptions.confirmTwice(act,
                            "Remove from the room",
                            name + " will be removed from the "
                                + "voice room for 10 minutes.",
                            "Remove " + name, new Ui.Action() {
                                public void run() {
                                    post(act, screen,
                                        userPath(id, "kick"),
                                        ApiClient.body(
                                            "minutes", 10),
                                        name + " was removed from "
                                            + "the room.");
                                }
                            });
                    }
                });
            screen.button("Ban " + name + " from the mic",
                new Ui.Action() {
                    public void run() {
                        ChatOptions.confirmTwice(act,
                            "Ban from the mic",
                            name + " will not be allowed to use "
                                + "the mic until an admin removes "
                                + "the ban. They can still listen "
                                + "and write in chat.",
                            "Ban " + name + " from the mic",
                            new Ui.Action() {
                                public void run() {
                                    post(act, screen,
                                        userPath(id, "mic-ban"),
                                        new JSONObject(),
                                        name + " is banned from "
                                            + "the mic.");
                                }
                            });
                    }
                });
            screen.button("Remove mic ban from " + name,
                new Ui.Action() {
                    public void run() {
                        post(act, screen, userPath(id, "mic-unban"),
                            new JSONObject(),
                            name + " can use the mic again.");
                    }
                });
            screen.button("Block " + name + " from all voice rooms, severe abuse",
                new Ui.Action() {
                    public void run() {
                        ChatOptions.confirmTwice(act,
                            "Ban from the room",
                            name + " will not be allowed in "
                                + "any BCW voice room until "
                                + "an admin unblocks them.",
                            "Ban " + name, new Ui.Action() {
                                public void run() {
                                    post(act, screen,
                                        userPath(id, "room-ban"),
                                        new JSONObject(),
                                        name + " is banned from "
                                            + "the voice room.");
                                }
                            });
                    }
                });
            screen.button("Unban " + name + " from the voice room",
                new Ui.Action() {
                    public void run() {
                        post(act, screen,
                            userPath(id, "room-unban"),
                            new JSONObject(),
                            name + " can enter the voice room "
                                + "again.");
                    }
                });
        }
        if (ApiClient.can(act, "voiceRoomHostGrant")) {
            screen.subheading("Host and music");
            final boolean host = person.optBoolean("isHost", false);
            final boolean music =
                person.optBoolean("musicAllowed", false);
            screen.button((host
                    ? "Remove host from "
                    : "Make host: ") + name, new Ui.Action() {
                public void run() {
                    if (host) {
                        post(act, screen,
                            "/api/admin/voice-room/hosts/"
                                + ApiClient.enc(id) + "/revoke",
                            new JSONObject(),
                            name + " is no longer a host.");
                    } else {
                        post(act, screen,
                            "/api/admin/voice-room/hosts/"
                                + ApiClient.enc(id),
                            ApiClient.body("musicAllowed", false),
                            name + " is now a host.");
                    }
                }
            });
            screen.button((music
                    ? "Remove music permission from "
                    : "Give music permission to ") + name,
                new Ui.Action() {
                    public void run() {
                        post(act, screen,
                            "/api/admin/voice-room/hosts/"
                                + ApiClient.enc(id),
                            ApiClient.body("musicAllowed", !music),
                            music
                                ? "Music permission removed from "
                                    + name + "."
                                : name + " can now play music.");
                    }
                });
        }
    }

    // ---------- room chat moderation ----------
    private static Ui.Screen chatModeration(
            final MainActivity act) {
        final Ui.Screen screen =
            new Ui.Screen(act, "Official room chat moderation");
        final LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        screen.add(box);
        box.addView(Ui.loadingText(act));
        screen.placeStatus();
        screen.button("Clear all room chat", new Ui.Action() {
            public void run() {
                ChatOptions.confirmTwice(act, "Clear room chat",
                    "All room chat messages will be deleted "
                        + "for everyone.",
                    "Clear all room chat", new Ui.Action() {
                        public void run() {
                            post(act, screen,
                                "/api/admin/voice-room/chat/clear",
                                new JSONObject(),
                                "Room chat cleared.",
                                new Ui.Factory() {
                                    public Ui.Screen create() {
                                        return chatModeration(act);
                                    }
                                });
                        }
                    });
            }
        });
        screen.button("Refresh chat", new Ui.Action() {
            public void run() {
                act.replaceCurrent(chatModeration(act));
            }
        });
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        ApiClient.get(act, "/api/admin/voice-room/chat", true,
            new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    if (!act.isCurrent(screen)) return;
                    box.removeAllViews();
                    JSONArray messages =
                        ApiClient.arr(data, "messages");
                    if (messages.length() == 0) {
                        box.addView(Ui.lineText(act,
                            "No room chat messages."));
                        return;
                    }
                    for (int i = 0; i < messages.length(); i++) {
                        JSONObject m = messages.optJSONObject(i);
                        if (m == null) continue;
                        final String id =
                            VoiceEngine.firstStr(m, "id");
                        String when = ApiClient.fmtDate(
                            VoiceEngine.firstStr(m, "createdAt"));
                        box.addView(Ui.lineText(act,
                            VoiceRoom.personName(m) + ": "
                                + VoiceEngine.firstStr(m, "body")
                                + (when.isEmpty()
                                    ? "" : ". " + when)));
                        if (!id.isEmpty()) {
                            screen.buttonIn(box,
                                "Delete this message", 0,
                                new Ui.Action() {
                                    public void run() {
                                        post(act, screen,
                                            "/api/admin/voice-room"
                                                + "/chat/"
                                                + ApiClient.enc(id)
                                                + "/delete",
                                            new JSONObject(),
                                            "Message deleted.",
                                            new Ui.Factory() {
                                                public Ui.Screen
                                                        create() {
                                                    return
                                                        chatModeration(
                                                            act);
                                                }
                                            });
                                    }
                                });
                        }
                    }
                    Ui.applyTheme(box);
                }
                public void onError(ApiClient.ApiException e) {
                    if (act.isCurrent(screen)) {
                        screen.err("Room chat could not load. "
                            + e.getMessage());
                    }
                }
            });
        return screen;
    }

    // ---------- usage ----------
    private static String minutes(long seconds) {
        if (seconds < 60) return seconds + " seconds";
        long mins = seconds / 60;
        long rest = seconds % 60;
        return mins + (mins == 1 ? " minute" : " minutes")
            + (rest > 0 ? " " + rest + " seconds" : "");
    }

    private static void usageLines(LinearLayout box, MainActivity act,
                                   String title, JSONObject u) {
        box.addView(Ui.lineText(act, title));
        box.addView(Ui.lineText(act, "People time in the room: "
            + minutes(u.optLong("participantSeconds", 0))));
        box.addView(Ui.lineText(act, "Mic seat time: "
            + minutes(u.optLong("micSeconds", 0))));
        box.addView(Ui.lineText(act, "Actually speaking time: "
            + minutes(u.optLong("spokeSeconds", 0))));
        box.addView(Ui.lineText(act, "Joins: total "
            + u.optInt("joins", 0)));
        box.addView(Ui.lineText(act, "Room chat messages: total "
            + u.optInt("messages", 0)));
        if (u.has("peakParticipants")) {
            box.addView(Ui.lineText(act,
                "Most people at one time: total "
                + u.optInt("peakParticipants", 0)));
            box.addView(Ui.lineText(act,
                "Most mic seats at one time: total "
                + u.optInt("peakSeats", 0)));
        }
        box.addView(Ui.lineText(act,
            "Estimated voice data sent: "
            + u.optDouble("egressGBEstimate", 0)
            + " gigabytes"));
    }

    private static Ui.Screen usage(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "Room usage");
        final LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        screen.add(box);
        box.addView(Ui.loadingText(act));
        screen.placeStatus();
        screen.button("Refresh usage", new Ui.Action() {
            public void run() { act.replaceCurrent(usage(act)); }
        });
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        ApiClient.get(act, "/api/admin/voice-room/usage?days=30",
            true, new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    if (!act.isCurrent(screen)) return;
                    box.removeAllViews();
                    JSONObject usage = ApiClient.obj(data, "usage");
                    usageLines(box, act, "Today",
                        ApiClient.obj(usage, "today"));
                    JSONObject month = ApiClient.obj(usage, "month");
                    usageLines(box, act, "This month", month);
                    box.addView(Ui.lineText(act,
                        "Free voice data limit: "
                        + month.optInt("freeLimitGB", 1000)
                        + " gigabytes. Used about "
                        + month.optDouble("percentOfFreeLimit", 0)
                        + " percent. Warning at "
                        + month.optInt(
                            "warningThresholdPercent", 80)
                        + " percent."));
                    if (month.optBoolean("warning", false)) {
                        box.addView(Ui.lineText(act,
                            "Warning: voice data use is near "
                            + "the free limit."));
                    }
                    String note = VoiceEngine.firstStr(usage,
                        "estimateNote");
                    if (!note.isEmpty()) {
                        box.addView(Ui.lineText(act, note));
                    }
                    Ui.applyTheme(box);
                }
                public void onError(ApiClient.ApiException e) {
                    if (act.isCurrent(screen)) {
                        screen.err("Usage could not load. "
                            + e.getMessage());
                    }
                }
            });
        return screen;
    }

    // ---------- mic report ----------
    private static Ui.Screen micReport(final MainActivity act,
                                       final String date) {
        final Ui.Screen screen = new Ui.Screen(act,
            "Mic report, who spoke how long");
        final EditText dateField = screen.field("Date",
            Ui.INPUT_TEXT,
            "Write like 2026-12-18. Leave empty for today. "
            + "Pakistan date.");
        dateField.setText(date);
        final LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        screen.add(box);
        box.addView(Ui.loadingText(act));
        screen.placeStatus();
        screen.button("Show mic report for this date",
            new Ui.Action() {
                public void run() {
                    act.replaceCurrent(micReport(act,
                        dateField.getText().toString().trim()));
                }
            });
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        String path = "/api/admin/voice-room/mic-report"
            + (date.isEmpty() ? "" : "?date=" + ApiClient.enc(date));
        ApiClient.get(act, path, true, new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                if (!act.isCurrent(screen)) return;
                box.removeAllViews();
                String from = VoiceEngine.firstStr(data, "from");
                JSONObject totals = ApiClient.obj(data, "totals");
                box.addView(Ui.lineText(act,
                    "Mic report for " + from + ". Total "
                    + totals.optInt("members", 0)
                    + " members took a mic seat. Speaking time "
                    + "together: "
                    + minutes(totals.optLong("spokeSeconds", 0))
                    + "."));
                JSONArray members = ApiClient.arr(data, "members");
                if (members.length() == 0) {
                    box.addView(Ui.lineText(act,
                        "Nobody took a mic seat on this date."));
                }
                for (int i = 0; i < members.length(); i++) {
                    JSONObject m = members.optJSONObject(i);
                    if (m == null) continue;
                    box.addView(Ui.lineText(act,
                        VoiceRoom.personName(m)
                        + ", spoke "
                        + minutes(m.optLong("spokeSeconds", 0))
                        + ", held the mic seat "
                        + minutes(m.optLong("micHeldSeconds", 0))
                        + ", total "
                        + m.optInt("sessions", 0)
                        + (m.optInt("sessions", 0) == 1
                            ? " time" : " times")));
                }
                Ui.applyTheme(box);
            }
            public void onError(ApiClient.ApiException e) {
                if (act.isCurrent(screen)) {
                    screen.err("Mic report could not load. "
                        + e.getMessage());
                }
            }
        });
        return screen;
    }

    // ---------- settings ----------
    private static Ui.Screen settings(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act,
            "Official room settings, seats and idle time");
        final EditText title = screen.field("Room title",
            Ui.INPUT_TEXT);
        final EditText seats = screen.field("Mic seats",
            Ui.INPUT_NUMBER,
            "How many people can hold a mic at one time. "
            + "Default is 8 mic seats, 4 in a row. "
            + "Everyone after that listens.");
        final EditText idleMinutes = screen.field(
            "Idle mic minutes before the seat is freed",
            Ui.INPUT_NUMBER,
            "A quiet mic seat is freed after this many minutes, "
            + "after a warning.");
        final EditText idleWarning = screen.field(
            "Idle warning seconds before the seat is freed",
            Ui.INPUT_NUMBER);
        final EditText bitrate = screen.field(
            "Audio bitrate, kilobits per second",
            Ui.INPUT_NUMBER,
            "Lower saves data. 32 is the normal voice setting.");
        final EditText warningPercent = screen.field(
            "Free limit warning percent", Ui.INPUT_NUMBER,
            "Warn in Room usage when estimated voice data "
            + "passes this percent of the free limit.");
        final boolean[] musicMembers = {false};
        final android.widget.Button[] musicBtn = {null};
        musicBtn[0] = screen.button(
            "Music for ordinary members: off. Tap to turn on",
            new Ui.Action() {
                public void run() {
                    musicMembers[0] = !musicMembers[0];
                    Ui.relabel(musicBtn[0], musicMembers[0]
                        ? "Music for ordinary members: on. "
                            + "Tap to turn off"
                        : "Music for ordinary members: off. "
                            + "Tap to turn on");
                    screen.info(musicMembers[0]
                        ? "Member music will turn on when you "
                            + "save room settings. Owner, Admin "
                            + "team and event hosts can always "
                            + "play music."
                        : "Member music will turn off when you "
                            + "save room settings. Owner, Admin "
                            + "team and event hosts can still "
                            + "play music.");
                }
            });
        screen.hint("Owner, Admin team and event hosts can "
            + "always play music. This switch is only for "
            + "ordinary members. It starts off.");
        final boolean[] adminSeatCounted = {false};
        final android.widget.Button[] adminSeatBtn = {null};
        adminSeatBtn[0] = screen.button(
            "Count admin mic seat in seated total: off. "
                + "Tap to turn on",
            new Ui.Action() {
                public void run() {
                    adminSeatCounted[0] = !adminSeatCounted[0];
                    Ui.relabel(adminSeatBtn[0],
                        adminSeatCounted[0]
                            ? "Count admin mic seat in seated "
                                + "total: on. Tap to turn off"
                            : "Count admin mic seat in seated "
                                + "total: off. Tap to turn on");
                    screen.info(adminSeatCounted[0]
                        ? "Admin mic seats will be counted in "
                            + "the seated total when you save. "
                            + "They still never take a member "
                            + "mic seat."
                        : "Admin mic seats will not be counted "
                            + "in the seated total when you "
                            + "save. This is the normal setting.");
                }
            });
        final boolean[] officialMicReq = {true};
        final android.widget.Button[] officialMicBtn = {null};
        officialMicBtn[0] = screen.button(
            "Official room mic requests: on. Tap to turn off",
            new Ui.Action() {
                public void run() {
                    officialMicReq[0] = !officialMicReq[0];
                    Ui.relabel(officialMicBtn[0],
                        officialMicReq[0]
                            ? "Official room mic requests: on. "
                                + "Tap to turn off"
                            : "Official room mic requests: "
                                + "off, listeners only. Tap "
                                + "to turn on");
                    screen.info(officialMicReq[0]
                        ? "In the Official room, people can "
                            + "request the mic when you save. "
                            + "Public room hosts cannot "
                            + "disable mic requests fully."
                        : "In the Official room, mic "
                            + "requests will be off and the "
                            + "public will listen only, when "
                            + "you save. Only the Owner can "
                            + "change this.");
                }
            });
        final boolean[] adminDefaultMic = {false};
        final android.widget.Button[] adminMicBtn = {null};
        adminMicBtn[0] = screen.button(
            "Admin default mic, Take mic in Admin panel: off, "
                + "listener only. Tap to turn on, Owner only",
            new Ui.Action() {
                public void run() {
                    adminDefaultMic[0] = !adminDefaultMic[0];
                    Ui.relabel(adminMicBtn[0],
                        adminDefaultMic[0]
                            ? "Admin default mic, Take mic in "
                                + "Admin panel: on. Tap to "
                                + "turn off, Owner only"
                            : "Admin default mic, Take mic in "
                                + "Admin panel: off, listener "
                                + "only. Tap to turn on, "
                                + "Owner only");
                    screen.info(adminDefaultMic[0]
                        ? "Admin panel will get Take mic when "
                            + "you save. Only the Owner can "
                            + "change this."
                        : "Admin panel will be listener only "
                            + "when you save; seat from the "
                            + "public app. Owner always has "
                            + "Take mic in every room.");
                }
            });
        screen.hint("Official room customisation: mic seats, "
            + "idle time, bitrate, member music, admin seat "
            + "count and mic requests are all here. Only the "
            + "Owner can change Official room mic requests.");
        screen.hint("Admin team can enter any room and use an "
            + "admin mic. That mic never takes a member seat; "
            + "this switch only changes the seated count.");
        screen.placeStatus();
        screen.button("Save room settings", new Ui.Action() {
            public void run() {
                int seatCount = parseInt(
                    seats.getText().toString(), -1);
                int idleMins = parseInt(
                    idleMinutes.getText().toString(), -1);
                int warnSecs = parseInt(
                    idleWarning.getText().toString(), -1);
                int kbps = parseInt(bitrate.getText().toString(), -1);
                int warnPct = parseInt(
                    warningPercent.getText().toString(), -1);
                if (seatCount < 1 || seatCount > 50) {
                    screen.err("Mic seats must be from 1 to 50.");
                    return;
                }
                if (idleMins < 1 || idleMins > 60) {
                    screen.err("Idle mic minutes must be "
                        + "from 1 to 60.");
                    return;
                }
                if (warnSecs < 5 || warnSecs > idleMins * 60) {
                    screen.err("Idle warning seconds must be "
                        + "from 5 to the idle time.");
                    return;
                }
                if (kbps < 8 || kbps > 128) {
                    screen.err("Audio bitrate must be "
                        + "from 8 to 128.");
                    return;
                }
                if (warnPct < 1 || warnPct > 100) {
                    screen.err("Free limit warning percent must "
                        + "be from 1 to 100.");
                    return;
                }
                JSONObject body = new JSONObject();
                try {
                    String roomTitle =
                        title.getText().toString().trim();
                    if (!roomTitle.isEmpty()) {
                        body.put("title", roomTitle);
                    }
                    body.put("seatCount", seatCount);
                    body.put("idleReleaseSeconds", idleMins * 60);
                    body.put("idleWarningSeconds", warnSecs);
                    body.put("audioBitrateKbps", kbps);
                    body.put("freeLimitWarningPercent", warnPct);
                    body.put("musicMembersAllowed", musicMembers[0]);
                    body.put("adminSeatCounted",
                        adminSeatCounted[0]);
                    body.put("officialMicRequestsAllowed",
                        officialMicReq[0]);
                    if (ApiClient.isOwner(act)) {
                        body.put("adminDefaultMic",
                            adminDefaultMic[0]);
                    }
                } catch (Exception ignored) {}
                post(act, screen,
                    "/api/admin/voice-room/settings", body,
                    "Room settings saved.", new Ui.Factory() {
                        public Ui.Screen create() {
                            return settings(act);
                        }
                    });
            }
        });
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        load(act, screen, new DataCallback() {
            public void onData(JSONObject data, VoiceRoom.State state) {
                JSONObject settings = ApiClient.obj(data, "settings");
                title.setText(VoiceEngine.firstStr(settings,
                    "title"));
                seats.setText(String.valueOf(settings.optInt(
                    "seatCount", state.seatCount)));
                int idleSecs = settings.optInt(
                    "idleReleaseSeconds", 180);
                idleMinutes.setText(String.valueOf(
                    Math.max(1, Math.round(idleSecs / 60f))));
                idleWarning.setText(String.valueOf(settings.optInt(
                    "idleWarningSeconds", 30)));
                bitrate.setText(String.valueOf(settings.optInt(
                    "audioBitrateKbps", 32)));
                warningPercent.setText(String.valueOf(
                    settings.optInt("freeLimitWarningPercent", 80)));
                musicMembers[0] = settings.optBoolean(
                    "musicMembersAllowed", false);
                adminSeatCounted[0] = settings.optBoolean(
                    "adminSeatCounted", false);
                officialMicReq[0] = settings.optBoolean(
                    "officialMicRequestsAllowed", true);
                adminDefaultMic[0] = settings.optBoolean(
                    "adminDefaultMic", false);
                Ui.relabel(adminMicBtn[0], adminDefaultMic[0]
                    ? "Admin default mic, Take mic in Admin "
                        + "panel: on. Tap to turn off, "
                        + "Owner only"
                    : "Admin default mic, Take mic in Admin "
                        + "panel: off, listener only. Tap "
                        + "to turn on, Owner only");
                Ui.relabel(officialMicBtn[0], officialMicReq[0]
                    ? "Official room mic requests: on. Tap "
                        + "to turn off"
                    : "Official room mic requests: off, "
                        + "listeners only. Tap to turn on");
                Ui.relabel(adminSeatBtn[0], adminSeatCounted[0]
                    ? "Count admin mic seat in seated total: "
                        + "on. Tap to turn off"
                    : "Count admin mic seat in seated total: "
                        + "off. Tap to turn on");
                Ui.relabel(musicBtn[0], musicMembers[0]
                    ? "Music for ordinary members: on. "
                        + "Tap to turn off"
                    : "Music for ordinary members: off. "
                        + "Tap to turn on");
            }
        });
        return screen;
    }

    private static int parseInt(String text, int fallback) {
        try {
            return Integer.parseInt(text.trim());
        } catch (Exception e) {
            return fallback;
        }
    }

    // ---------- recording files ----------
    private static Ui.Screen recording(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act,
            "Recording, files on this phone");
        screen.hint("Join the room and use Start recording the "
            + "room there. The room is always told first. "
            + "Recordings save only on this phone; share or "
            + "save them to Downloads from here.");
        screen.button("Join the voice room to record",
            new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return VoiceRoom.room(act);
                        }
                    });
                }
            });
        screen.subheading("Saved recordings");
        final LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        screen.add(box);
        screen.placeStatus();
        paintRecordings(act, screen, box);
        screen.button("Refresh recordings", new Ui.Action() {
            public void run() { paintRecordings(act, screen, box); }
        });
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }

    private static void paintRecordings(final MainActivity act,
                                        final Ui.Screen screen,
                                        final LinearLayout box) {
        box.removeAllViews();
        File dir = VoiceEngine.get().recordingsDir(act);
        File[] files = dir.listFiles();
        if (files == null || files.length == 0) {
            box.addView(Ui.lineText(act,
                "No recordings saved on this phone yet."));
            return;
        }
        Arrays.sort(files, new java.util.Comparator<File>() {
            public int compare(File a, File b) {
                return Long.compare(b.lastModified(), a.lastModified());
            }
        });
        for (final File file : files) {
            if (!file.isFile()) continue;
            long kb = Math.max(1, file.length() / 1024);
            box.addView(Ui.lineText(act, file.getName()
                + ", total " + kb + " kilobytes"));
            screen.buttonIn(box, "Share recording " + file.getName(),
                0, new Ui.Action() {
                    public void run() { shareRecording(act, screen, file); }
                });
            screen.buttonIn(box,
                "Save recording to Downloads, " + file.getName(), 0,
                new Ui.Action() {
                    public void run() {
                        Uri uri = saveToDownloads(act, file);
                        if (uri == null) {
                            screen.err("The recording could not "
                                + "be saved to Downloads.");
                        } else {
                            screen.ok("Saved to Downloads, "
                                + "BCW Voice Room folder: "
                                + file.getName());
                        }
                    }
                });
            screen.buttonIn(box, "Delete recording " + file.getName(),
                0, new Ui.Action() {
                    public void run() {
                        ChatOptions.confirmTwice(act,
                            "Delete recording",
                            file.getName() + " will be deleted "
                                + "from this phone.",
                            "Delete recording", new Ui.Action() {
                                public void run() {
                                    if (file.delete()) {
                                        screen.ok("Recording deleted.");
                                    } else {
                                        screen.err("The recording "
                                            + "could not be deleted.");
                                    }
                                    paintRecordings(act, screen, box);
                                }
                            });
                    }
                });
        }
        Ui.applyTheme(box);
    }

    private static void shareRecording(MainActivity act,
                                       Ui.Screen screen, File file) {
        Uri uri = saveToDownloads(act, file);
        if (uri == null) {
            screen.err("The recording could not be prepared "
                + "for sharing.");
            return;
        }
        try {
            Intent intent = new Intent(Intent.ACTION_SEND);
            intent.setType(file.getName().endsWith(".wav")
                ? "audio/wav" : "audio/mp4");
            intent.putExtra(Intent.EXTRA_STREAM, uri);
            intent.putExtra(Intent.EXTRA_SUBJECT,
                "BCW Live Voice Room recording");
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            act.startActivity(Intent.createChooser(intent,
                "Share recording"));
        } catch (Exception e) {
            screen.err("No app was found to share the recording. "
                + "It is saved in Downloads, BCW Voice Room.");
        }
    }

    /** Copy a recording into Downloads/BCW Voice Room through
     *  MediaStore (no storage permission needed on Android 10+)
     *  and return its content Uri for sharing. */
    private static Uri saveToDownloads(MainActivity act, File file) {
        try {
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME,
                file.getName());
            values.put(MediaStore.MediaColumns.MIME_TYPE,
                file.getName().endsWith(".wav")
                    ? "audio/wav" : "audio/mp4");
            Uri collection;
            if (Build.VERSION.SDK_INT >= 29) {
                values.put(MediaStore.MediaColumns.RELATIVE_PATH,
                    "Download/BCW Voice Room");
                collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
            } else {
                collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
            }
            Uri uri = act.getContentResolver().insert(
                collection, values);
            if (uri == null) return null;
            OutputStream out =
                act.getContentResolver().openOutputStream(uri);
            if (out == null) return null;
            FileInputStream in = new FileInputStream(file);
            try {
                byte[] buffer = new byte[16384];
                int n;
                while ((n = in.read(buffer)) > 0) {
                    out.write(buffer, 0, n);
                }
            } finally {
                in.close();
                out.close();
            }
            return uri;
        } catch (Exception e) {
            return null;
        }
    }
}
