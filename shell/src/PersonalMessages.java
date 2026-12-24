package __PACKAGE__;

import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Personal messages (owner order 2026-12-24): 1-to-1 chat
 * between accepted friends only. A friend request is
 * mandatory; only accepted friends can message. The section
 * sits in Chat beside Public chat and Message Admin team,
 * and My friends sits in My profile. Two separate feature
 * controls (owner order 2026-12-24 night): "friend-requests"
 * (requests, My friends, search, block/settings) is On for
 * ordinary members so people can make friends now, while
 * "personal-messages" starts Off / Coming soon for ordinary
 * members; Owner/Admin-tagged members and owner-made testers
 * test it. An accepted friend gets NO Message button until
 * Personal messages is On for both sides. Sending files and
 * voice notes have their own controls (ordinary members
 * start text-only).
 *
 * Same settled chat behaviour as the other chats: fixed
 * header and edit box, oldest at top, newest just above the
 * edit box, focus on the first unread message or the edit
 * box, one swipe per message, long press for options,
 * offline messages wait and send by themselves.
 *
 * Delete words are the same everywhere: Delete for me hides
 * it only for me (server-side, so my other phone agrees);
 * Delete for everyone removes my own sent message from the
 * server and from my friend's notification shade.
 */
public final class PersonalMessages {
    private PersonalMessages() {}

    private static String memberLabel(JSONObject m) {
        String label = ApiClient.s(m, "name")
            + ApiClient.tagSuffix(m) + Presence.suffix(m);
        return label;
    }

    /** Feed one accepted friend's presence into the spoken
     *  announcement dedupe (first sight seeds silently). */
    private static void observeFriendPresence(
            MainActivity act, JSONObject m) {
        JSONObject presence = ApiClient.obj(m, "presence");
        if (presence.length() == 0
                || !ApiClient.b(presence, "visible")) return;
        FriendPresence.observeSnapshot(act,
            ApiClient.s(m, "userId"), ApiClient.s(m, "name"),
            ApiClient.b(presence, "online"), true);
    }

    private static void openProfile(final MainActivity act,
            final String userId, final String name) {
        act.navShow(new Ui.Factory() {
            public Ui.Screen create() {
                return PublicScreens.memberProfile(act, userId, name);
            }
        });
    }

    private static void postAction(final MainActivity act,
            final Ui.Screen screen, String path,
            final Runnable after) {
        ApiClient.post(act, path, new JSONObject(),
            new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                String msg = ApiClient.s(data, "message");
                if (after != null) after.run();
                if (!msg.isEmpty()) act.announceCurrent(msg);
            }
            public void onError(ApiClient.ApiException e) {
                screen.err(e.status == 0
                    ? "Needs internet. You are offline now."
                    : e.getMessage());
            }
        });
    }

    /**
     * Friend-state buttons on a member profile, right after
     * the name (owner order 2026-12-24): Send friend request,
     * or Request sent with Cancel, or Accept and Decline, or
     * Message when already friends AND Personal messages is
     * open for both sides. Friend actions follow the
     * friend-requests control (On for ordinary members);
     * the Message button follows personal-messages alone, so
     * accepted friends see no Message button while Personal
     * messages is still Coming soon (owner 2026-12-24 night).
     */
    public static void addRelationshipButtons(
            final MainActivity act, final Ui.Screen screen,
            LinearLayout body, final String userId,
            final String name, JSONObject relationship) {
        if (relationship == null || relationship.length() == 0) {
            return;
        }
        final String state = ApiClient.s(relationship, "state");
        if ("self".equals(state)) return;
        boolean meAllowed = ApiClient.b(relationship,
            "featureAllowedMe");
        boolean otherAllowed = ApiClient.b(relationship,
            "featureAllowedOther");
        boolean friendMeAllowed = relationship.has(
                "friendFeatureAllowedMe")
            ? ApiClient.b(relationship, "friendFeatureAllowedMe")
            : FeatureStates.isOn(act,
                FeatureStates.FRIEND_REQUESTS);
        boolean friendOtherAllowed = !relationship.has(
                "friendFeatureAllowedOther")
            || ApiClient.b(relationship,
                "friendFeatureAllowedOther");
        boolean canMessage = ApiClient.b(relationship,
            "canMessage");
        final Runnable reloadProfile = new Runnable() {
            public void run() {
                act.replaceCurrent(PublicScreens.memberProfile(
                    act, userId, name));
            }
        };
        if ("friends".equals(state)) {
            if (canMessage) {
                screen.buttonIn(body, "Message " + name, 0,
                    new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return conversationScreen(act,
                                    userId, name);
                            }
                        });
                    }
                });
            } else if (!FeatureStates.isHidden(act,
                    FeatureStates.PERSONAL_MESSAGES)) {
                // Friends already, messaging not open yet:
                // plain Coming soon, never a Message button.
                screen.buttonIn(body, meAllowed
                        ? "Personal messages coming soon for "
                            + name
                        : "Personal messages, coming soon", 0,
                    new Ui.Action() {
                    public void run() {
                        screen.info(meAllowed
                            ? "Personal messages are coming "
                                + "soon for " + name + "."
                            : FeatureStates.comingSoonNotice(
                                "Personal messages"));
                    }
                });
            }
            return;
        }
        if (!friendMeAllowed || FeatureStates.isHidden(act,
                FeatureStates.FRIEND_REQUESTS)) {
            if (!FeatureStates.isHidden(act,
                    FeatureStates.FRIEND_REQUESTS)) {
                screen.buttonIn(body,
                    "Friend requests, coming soon", 0,
                    new Ui.Action() {
                    public void run() {
                        screen.info(FeatureStates
                            .comingSoonNotice("Friend requests"));
                    }
                });
            }
            return;
        }
        if (!friendOtherAllowed) {
            screen.buttonIn(body,
                "Friend requests coming soon for " + name, 0,
                new Ui.Action() {
                public void run() {
                    screen.info("Friend requests are coming "
                        + "soon for " + name + ". They cannot "
                        + "receive friend requests yet.");
                }
            });
            return;
        }
        final Runnable reload = reloadProfile;
        if ("sent".equals(state)) {
            screen.buttonIn(body,
                "Friend request sent to " + name
                    + ". Tap to cancel request", 0,
                new Ui.Action() {
                public void run() {
                    ChatOptions.confirmDelete(act,
                        "Cancel friend request?",
                        "Your friend request to " + name
                            + " will be cancelled.",
                        "Cancel request", new Ui.Action() {
                        public void run() {
                            postAction(act, screen,
                                "/api/personal/friends/"
                                    + ApiClient.enc(userId)
                                    + "/cancel", reload);
                        }
                    });
                }
            });
        } else if ("received".equals(state)) {
            screen.buttonIn(body,
                "Accept friend request from " + name, 0,
                new Ui.Action() {
                public void run() {
                    postAction(act, screen,
                        "/api/personal/friends/"
                            + ApiClient.enc(userId) + "/accept",
                        reload);
                }
            });
            screen.buttonIn(body,
                "Reject friend request from " + name, 0,
                new Ui.Action() {
                public void run() {
                    postAction(act, screen,
                        "/api/personal/friends/"
                            + ApiClient.enc(userId) + "/decline",
                        reload);
                }
            });
        } else if ("blocked_by_me".equals(state)) {
            screen.buttonIn(body, "Unblock " + name, 0,
                new Ui.Action() {
                public void run() {
                    postAction(act, screen,
                        "/api/personal/unblock/"
                            + ApiClient.enc(userId), reload);
                }
            });
        } else if ("unavailable".equals(state)) {
            screen.buttonIn(body,
                name + " is not receiving personal messages", 0,
                new Ui.Action() {
                public void run() {
                    screen.info(name + " is not receiving "
                        + "personal messages from you.");
                }
            });
        } else {
            screen.buttonIn(body,
                "Send friend request to " + name, 0,
                new Ui.Action() {
                public void run() {
                    postAction(act, screen,
                        "/api/personal/friends/"
                            + ApiClient.enc(userId) + "/request",
                        reload);
                }
            });
        }
    }

    // ---------- Inbox ----------

    public static Ui.Screen inboxScreen(final MainActivity act) {
        final Ui.Screen screen =
            new Ui.Screen(act, "Personal messages");
        screen.hint("Private chats with your accepted friends "
            + "only. Only accepted friends can message each "
            + "other. Newest chat first. Tap a chat to open "
            + "it. Long press a chat for more options.");
        screen.button("Find a member", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return searchScreen(act);
                    }
                });
            }
        });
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
                            return friendsScreen(act);
                        }
                    });
                }
            });
        }
        screen.button("Friend requests settings",
            new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return settingsScreen(act);
                    }
                });
            }
        });
        final LinearLayout body = new LinearLayout(act);
        body.setOrientation(LinearLayout.VERTICAL);
        screen.add(body);
        body.addView(Ui.loadingText(act));
        screen.placeStatus();
        final Runnable load = new Runnable() {
            public void run() {
                ApiClient.get(act, "/api/personal/inbox", true,
                    new ApiClient.Callback() {
                    public void onOk(JSONObject data) {
                        if (!act.isCurrent(screen)) return;
                        body.removeAllViews();
                        int pending = ApiClient.i(data,
                            "pendingReceived");
                        if (pending > 0) {
                            screen.buttonIn(body, pending
                                + (pending == 1
                                    ? " friend request waiting. "
                                        + "Tap to see it"
                                    : " friend requests waiting. "
                                        + "Tap to see them"), 0,
                                new Ui.Action() {
                                public void run() {
                                    act.navShow(new Ui.Factory() {
                                        public Ui.Screen create() {
                                            return friendsScreen(act);
                                        }
                                    });
                                }
                            });
                        }
                        JSONArray convs = ApiClient.arr(data,
                            "conversations");
                        if (convs.length() == 0) {
                            TextView empty = Ui.lineText(act,
                                "No personal chats yet. Tap Find "
                                + "a member, open their profile "
                                + "and send a friend request. "
                                + "When they accept, you can "
                                + "message each other here.");
                            body.addView(empty);
                            return;
                        }
                        for (int i = 0; i < convs.length(); i++) {
                            final JSONObject c =
                                convs.optJSONObject(i);
                            if (c == null) continue;
                            final String otherId =
                                ApiClient.s(c, "userId");
                            final String name =
                                ApiClient.s(c, "name");
                            if ("friends".equals(ApiClient.s(
                                    ApiClient.obj(c,
                                        "relationship"),
                                    "state"))) {
                                observeFriendPresence(act, c);
                            }
                            int unread = ApiClient.i(c, "unread");
                            String label = memberLabel(c);
                            if (unread > 0) {
                                label += ", " + unread
                                    + (unread == 1
                                        ? " unread message"
                                        : " unread messages");
                            }
                            if (ApiClient.b(c, "muted")) {
                                label += ", notifications muted";
                            }
                            String last = ApiClient.s(c,
                                "lastMessage");
                            String when = ApiClient.fmtDate(
                                ApiClient.s(c, "lastMessageAt"));
                            if (!last.isEmpty()) {
                                label += ". " + last;
                            }
                            if (!when.isEmpty()) {
                                label += ". " + when;
                            }
                            Button btn = screen.buttonIn(body,
                                label, 0, new Ui.Action() {
                                public void run() {
                                    act.navShow(new Ui.Factory() {
                                        public Ui.Screen create() {
                                            return conversationScreen(
                                                act, otherId, name);
                                        }
                                    });
                                }
                            });
                            final boolean muted =
                                ApiClient.b(c, "muted");
                            ChatOptions.attach(btn, new Ui.Action() {
                                public void run() {
                                    inboxOptions(act, screen,
                                        otherId, name, muted);
                                }
                            });
                        }
                    }
                    public void onError(ApiClient.ApiException e) {
                        if (!act.isCurrent(screen)) return;
                        body.removeAllViews();
                        screen.err(e.status == 0
                            ? "Personal messages need internet. "
                                + "You are offline now."
                            : e.getMessage());
                    }
                });
            }
        };
        load.run();
        final PushClient.ChatPushHandler pushHandler =
            new PushClient.ChatPushHandler() {
                public boolean apply(Map<String, String> data) {
                    String kind = data.get("kind");
                    if (!act.isCurrent(screen)
                            || !act.isForeground()) return false;
                    if ("personal_message".equals(kind)
                            || "friend_request".equals(kind)
                            || "friend_accepted".equals(kind)
                            || "message_deleted".equals(kind)) {
                        load.run();
                        return true;
                    }
                    return false;
                }
            };
        PushClient.registerChatPush(pushHandler);
        screen.onHide = new Runnable() {
            public void run() {
                PushClient.unregisterChatPush(pushHandler);
            }
        };
        screen.onResume = new Runnable() {
            public void run() {
                PushClient.registerChatPush(pushHandler);
                load.run();
            }
        };
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }

    private static void inboxOptions(final MainActivity act,
            final Ui.Screen screen, final String otherId,
            final String name, final boolean muted) {
        ChatOptions.show(act, name,
            new String[]{
                "Open chat", "View profile",
                muted ? "Unmute notifications"
                    : "Mute notifications",
                "Delete conversation for me", "Block " + name,
            },
            new Ui.Action[]{
                new Ui.Action() { public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return conversationScreen(act,
                                otherId, name);
                        }
                    });
                }},
                new Ui.Action() { public void run() {
                    openProfile(act, otherId, name);
                }},
                new Ui.Action() { public void run() {
                    ApiClient.post(act,
                        "/api/personal/conversations/"
                            + ApiClient.enc(otherId) + "/mute",
                        ApiClient.body("muted", !muted),
                        new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            act.replaceCurrent(inboxScreen(act));
                            act.announceCurrent(
                                ApiClient.s(data, "message"));
                        }
                        public void onError(
                                ApiClient.ApiException e) {
                            screen.err(e.getMessage());
                        }
                    });
                }},
                new Ui.Action() { public void run() {
                    ChatOptions.confirmDelete(act,
                        "Delete conversation for me?",
                        "This chat will be deleted only for "
                            + "you. " + name + " still has it. "
                            + "A new message will bring it back.",
                        "Delete for me", new Ui.Action() {
                        public void run() {
                            ApiClient.post(act,
                                "/api/personal/conversations/"
                                    + ApiClient.enc(otherId)
                                    + "/clear-for-me",
                                ApiClient.body(
                                    "deleteConversation", true),
                                new ApiClient.Callback() {
                                public void onOk(JSONObject data) {
                                    act.replaceCurrent(
                                        inboxScreen(act));
                                    act.announceCurrent(
                                        ApiClient.s(data,
                                            "message"));
                                }
                                public void onError(
                                        ApiClient.ApiException e) {
                                    screen.err(e.getMessage());
                                }
                            });
                        }
                    });
                }},
                new Ui.Action() { public void run() {
                    confirmBlock(act, screen, otherId, name, null);
                }},
            });
    }

    private static void confirmBlock(final MainActivity act,
            final Ui.Screen screen, final String otherId,
            final String name, final Runnable after) {
        ChatOptions.confirmDelete(act, "Block " + name + "?",
            name + " will not be able to send you friend "
                + "requests or personal messages, and you will "
                + "not be able to send to them. Your friendship "
                + "ends. Unblocking does not restore it.",
            "Block", new Ui.Action() {
            public void run() {
                postAction(act, screen,
                    "/api/personal/block/" + ApiClient.enc(otherId),
                    after);
            }
        });
    }

    // ---------- Find a member ----------

    public static Ui.Screen searchScreen(final MainActivity act) {
        final Ui.Screen screen =
            new Ui.Screen(act, "Find a member");
        screen.hint("Search members by name. Email and "
            + "WhatsApp are never shown. Tap a name to open "
            + "their profile and send a friend request.");
        final LinearLayout body = new LinearLayout(act);
        body.setOrientation(LinearLayout.VERTICAL);
        final EditText[] field = new EditText[1];
        field[0] = screen.searchRow("Member name",
            "Write at least 2 letters of the name, then tap "
                + "Search on the right.",
            new Ui.Action() {
                public void run() {
                    String q = field[0].getText().toString().trim();
                    if (q.length() < 2) {
                        screen.err("Write at least 2 letters "
                            + "of the name, then tap Search.");
                        field[0].requestFocus();
                        return;
                    }
                    body.removeAllViews();
                    body.addView(Ui.loadingText(act));
                    ApiClient.get(act,
                        "/api/personal/search?q="
                            + ApiClient.enc(q), true,
                        new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            if (!act.isCurrent(screen)) return;
                            body.removeAllViews();
                            JSONArray members = ApiClient.arr(
                                data, "members");
                            if (members.length() == 0) {
                                body.addView(Ui.lineText(act,
                                    "No member found with that "
                                    + "name."));
                                return;
                            }
                            for (int i = 0;
                                    i < members.length(); i++) {
                                final JSONObject m =
                                    members.optJSONObject(i);
                                if (m == null) continue;
                                final String userId =
                                    ApiClient.s(m, "userId");
                                final String name =
                                    ApiClient.s(m, "name");
                                String state = ApiClient.s(
                                    ApiClient.obj(m,
                                        "relationship"), "state");
                                String label = memberLabel(m)
                                    + stateSuffix(state);
                                screen.buttonIn(body, label, 0,
                                    new Ui.Action() {
                                    public void run() {
                                        openProfile(act, userId,
                                            name);
                                    }
                                });
                            }
                            screen.announce(members.length()
                                + (members.length() == 1
                                    ? " member found."
                                    : " members found."));
                        }
                        public void onError(
                                ApiClient.ApiException e) {
                            if (!act.isCurrent(screen)) return;
                            body.removeAllViews();
                            screen.err(e.status == 0
                                ? "Search needs internet. You "
                                    + "are offline now."
                                : e.getMessage());
                        }
                    });
                }
            }, null);
        screen.add(body);
        screen.placeStatus();
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }

    private static String stateSuffix(String state) {
        if ("friends".equals(state)) return ", your friend";
        if ("sent".equals(state)) {
            return ", friend request sent";
        }
        if ("received".equals(state)) {
            return ", sent you a friend request";
        }
        if ("blocked_by_me".equals(state)) {
            return ", blocked by you";
        }
        return "";
    }

    // ---------- My friends ----------

    public static Ui.Screen friendsScreen(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "My friends");
        screen.hint("Make friends here. Only accepted friends "
            + "can send personal messages to each other"
            + (FeatureStates.isOn(act,
                    FeatureStates.PERSONAL_MESSAGES)
                ? "."
                : ", and Personal messages are coming soon."));
        screen.button("Find a member", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return searchScreen(act);
                    }
                });
            }
        });
        screen.button("Friend requests settings",
            new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return settingsScreen(act);
                    }
                });
            }
        });
        final LinearLayout body = new LinearLayout(act);
        body.setOrientation(LinearLayout.VERTICAL);
        screen.add(body);
        body.addView(Ui.loadingText(act));
        screen.placeStatus();
        final Runnable[] loadHolder = new Runnable[1];
        final Runnable load = new Runnable() {
            public void run() {
                ApiClient.get(act, "/api/personal/friends", true,
                    new ApiClient.Callback() {
                    public void onOk(JSONObject data) {
                        if (!act.isCurrent(screen)) return;
                        body.removeAllViews();
                        JSONArray received = ApiClient.arr(data,
                            "received");
                        JSONArray sent = ApiClient.arr(data, "sent");
                        JSONArray friends = ApiClient.arr(data,
                            "friends");
                        addHeading(act, body,
                            "Received requests, " + received.length()
                                + " waiting");
                        if (received.length() == 0) {
                            body.addView(Ui.lineText(act,
                                "No friend requests waiting."));
                        }
                        for (int i = 0; i < received.length(); i++) {
                            final JSONObject m =
                                received.optJSONObject(i);
                            if (m == null) continue;
                            final String userId =
                                ApiClient.s(m, "userId");
                            final String name =
                                ApiClient.s(m, "name");
                            // Name first (tap: profile), then
                            // Accept right after the name.
                            screen.buttonIn(body,
                                memberLabel(m)
                                    + ". Tap to open profile", 0,
                                new Ui.Action() {
                                public void run() {
                                    openProfile(act, userId, name);
                                }
                            });
                            screen.buttonIn(body,
                                "Accept friend request from "
                                    + name, 0, new Ui.Action() {
                                public void run() {
                                    postAction(act, screen,
                                        "/api/personal/friends/"
                                            + ApiClient.enc(userId)
                                            + "/accept", loadHolder[0]);
                                }
                            });
                            screen.buttonIn(body,
                                "Reject friend request from "
                                    + name, 0, new Ui.Action() {
                                public void run() {
                                    postAction(act, screen,
                                        "/api/personal/friends/"
                                            + ApiClient.enc(userId)
                                            + "/decline", loadHolder[0]);
                                }
                            });
                            screen.buttonIn(body,
                                "Block " + name, 0,
                                new Ui.Action() {
                                public void run() {
                                    confirmBlock(act, screen,
                                        userId, name,
                                        loadHolder[0]);
                                }
                            });
                        }
                        addHeading(act, body,
                            "Sent requests, " + sent.length()
                                + " waiting");
                        if (sent.length() == 0) {
                            body.addView(Ui.lineText(act,
                                "No sent requests waiting."));
                        }
                        for (int i = 0; i < sent.length(); i++) {
                            final JSONObject m =
                                sent.optJSONObject(i);
                            if (m == null) continue;
                            final String userId =
                                ApiClient.s(m, "userId");
                            final String name =
                                ApiClient.s(m, "name");
                            screen.buttonIn(body,
                                memberLabel(m)
                                    + ". Tap to open profile", 0,
                                new Ui.Action() {
                                public void run() {
                                    openProfile(act, userId, name);
                                }
                            });
                            screen.buttonIn(body,
                                "Cancel friend request to " + name,
                                0, new Ui.Action() {
                                public void run() {
                                    postAction(act, screen,
                                        "/api/personal/friends/"
                                            + ApiClient.enc(userId)
                                            + "/cancel", loadHolder[0]);
                                }
                            });
                        }
                        addHeading(act, body,
                            "Friends, " + friends.length());
                        if (friends.length() == 0) {
                            body.addView(Ui.lineText(act,
                                "No friends yet. Tap Find a "
                                + "member above, open a profile "
                                + "and send a friend request."));
                        }
                        for (int i = 0; i < friends.length(); i++) {
                            final JSONObject m =
                                friends.optJSONObject(i);
                            if (m == null) continue;
                            final String userId =
                                ApiClient.s(m, "userId");
                            final String name =
                                ApiClient.s(m, "name");
                            observeFriendPresence(act, m);
                            screen.buttonIn(body,
                                memberLabel(m)
                                    + ". Tap to open profile", 0,
                                new Ui.Action() {
                                public void run() {
                                    openProfile(act, userId, name);
                                }
                            });
                            // No Message button until Personal
                            // messages is open for both sides.
                            boolean canMessage = m.has("canMessage")
                                ? ApiClient.b(m, "canMessage")
                                : FeatureStates.isOn(act,
                                    FeatureStates
                                        .PERSONAL_MESSAGES);
                            if (canMessage) {
                                screen.buttonIn(body,
                                    "Message " + name, 0,
                                    new Ui.Action() {
                                    public void run() {
                                        act.navShow(
                                            new Ui.Factory() {
                                            public Ui.Screen
                                                    create() {
                                                return
                                                  conversationScreen(
                                                    act, userId,
                                                    name);
                                            }
                                        });
                                    }
                                });
                            }
                        }
                    }
                    public void onError(ApiClient.ApiException e) {
                        if (!act.isCurrent(screen)) return;
                        body.removeAllViews();
                        screen.err(e.status == 0
                            ? "My friends needs internet. You "
                                + "are offline now."
                            : e.getMessage());
                    }
                });
            }
        };
        loadHolder[0] = load;
        load.run();
        screen.onResume = load;
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }

    private static void addHeading(MainActivity act,
            LinearLayout body, String text) {
        TextView heading = Ui.lineText(act, text);
        heading.setTextSize(19);
        body.addView(heading);
    }

    // ---------- Settings ----------

    public static Ui.Screen settingsScreen(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act,
            "Friend requests settings");
        screen.subheading("Who can send me friend requests");
        final Button[] choiceBtns = new Button[2];
        final String[][] choices = {
            {"everyone", "Everyone"},
            {"nobody", "Nobody"},
        };
        for (int i = 0; i < choices.length; i++) {
            final String value = choices[i][0];
            final String label = choices[i][1];
            choiceBtns[i] = screen.button(
                "Who can send me friend requests: " + label,
                new Ui.Action() {
                public void run() {
                    ApiClient.post(act, "/api/personal/settings",
                        ApiClient.body("friendRequests", value),
                        new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            paintChoices(choiceBtns, choices,
                                ApiClient.s(data,
                                    "friendRequests"));
                            screen.announce("Who can send me "
                                + "friend requests: " + label
                                + ", saved.");
                        }
                        public void onError(
                                ApiClient.ApiException e) {
                            screen.err(e.getMessage());
                        }
                    });
                }
            });
        }
        screen.hint("Nobody means no new friend requests. "
            + "Your existing friends stay your friends. "
            + "Blocking a member is stronger: they cannot "
            + "request or message you at all.");
        screen.subheading("Blocked members");
        final LinearLayout blockedBody = new LinearLayout(act);
        blockedBody.setOrientation(LinearLayout.VERTICAL);
        screen.add(blockedBody);
        blockedBody.addView(Ui.loadingText(act));
        screen.placeStatus();
        ApiClient.get(act, "/api/personal/settings", true,
            new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                if (!act.isCurrent(screen)) return;
                paintChoices(choiceBtns, choices,
                    ApiClient.s(data, "friendRequests"));
                blockedBody.removeAllViews();
                JSONArray blocked = ApiClient.arr(data, "blocked");
                if (blocked.length() == 0) {
                    blockedBody.addView(Ui.lineText(act,
                        "No blocked members."));
                    return;
                }
                for (int i = 0; i < blocked.length(); i++) {
                    final JSONObject m = blocked.optJSONObject(i);
                    if (m == null) continue;
                    final String userId = ApiClient.s(m, "userId");
                    final String name = ApiClient.s(m, "name");
                    screen.buttonIn(blockedBody,
                        memberLabel(m) + ", blocked. Tap to "
                            + "unblock", 0, new Ui.Action() {
                        public void run() {
                            postAction(act, screen,
                                "/api/personal/unblock/"
                                    + ApiClient.enc(userId),
                                new Runnable() {
                                public void run() {
                                    act.replaceCurrent(
                                        settingsScreen(act));
                                }
                            });
                        }
                    });
                }
            }
            public void onError(ApiClient.ApiException e) {
                if (!act.isCurrent(screen)) return;
                blockedBody.removeAllViews();
                screen.err(e.status == 0
                    ? "Settings need internet. You are "
                        + "offline now."
                    : e.getMessage());
            }
        });
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }

    private static void paintChoices(Button[] btns,
            String[][] choices, String selected) {
        for (int i = 0; i < btns.length; i++) {
            Ui.relabel(btns[i],
                "Who can send me friend requests: " + choices[i][1]
                    + (choices[i][0].equals(selected)
                        ? ", selected" : ""));
        }
    }

    // ---------- Conversation ----------

    private static final class Conv {
        boolean stopped;
        boolean loaded;
        boolean canMessage;
        boolean muted;
        long lastSeq;
        long firstSeq = -1;
        boolean hasOlder;
        final Set<String> seen = new HashSet<String>();
        final List<View> messageViews = new ArrayList<View>();
        View emptyView;
        String replyToId = "";
        String replySnapshot = "";
        VoiceNote voice;
    }

    public static Ui.Screen conversationScreen(
            final MainActivity act, final String otherId,
            String knownName) {
        final String title = knownName == null
            || knownName.trim().isEmpty()
            ? "Personal messages" : knownName.trim();
        final Ui.Screen screen = new Ui.Screen(act, title);
        BcwNotifications.clearForSection(act, "personal", otherId);
        screen.hint("Private chat with " + title + ". Only "
            + "you two can read this. Long press a message "
            + "for options: reply, copy, delete for me, "
            + "delete for everyone on your own message, or "
            + "report on " + title + "'s message.");
        final Conv conv = new Conv();
        final Button[] olderBtn = new Button[1];
        olderBtn[0] = screen.button("Load older messages",
            new Ui.Action() {
            public void run() { loadOlder(act, screen, conv,
                otherId, title, olderBtn[0]); }
        });
        olderBtn[0].setVisibility(View.GONE);
        final TextView notice = Ui.lineText(act, "");
        notice.setVisibility(View.GONE);
        screen.add(notice);
        final TextView replyNotice = Ui.lineText(act, "");
        replyNotice.setVisibility(View.GONE);
        final Button[] cancelReplyBtn = new Button[1];
        cancelReplyBtn[0] = Ui.barButton(act, "Cancel reply",
            new Ui.Action() {
            public void run() {
                conv.replyToId = "";
                conv.replySnapshot = "";
                replyNotice.setVisibility(View.GONE);
                cancelReplyBtn[0].setVisibility(View.GONE);
                screen.announce("Reply cancelled.");
            }
        });
        cancelReplyBtn[0].setVisibility(View.GONE);
        screen.placeStatus();
        final EditText compose = Ui.makeField(act,
            "Write a message to " + title, Ui.INPUT_MULTILINE);
        final boolean voiceAllowed = FeatureStates.isOn(act,
            FeatureStates.CHAT_VOICE_PERSONAL);
        final VoiceNote[] voiceHolder = new VoiceNote[1];
        final Button[] sendBtn = new Button[1];
        final Runnable[] refreshBtn = new Runnable[1];
        refreshBtn[0] = new Runnable() {
            public void run() {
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
            voiceAllowed ? VoiceNote.VOICE_LABEL : "Send message",
            new Ui.Action() {
            public void run() {
                String text = compose.getText().toString().trim();
                if (text.isEmpty() && voiceAllowed
                        && voiceHolder[0] != null) {
                    if (!conv.canMessage) {
                        screen.err(notFriendsText(title));
                        return;
                    }
                    voiceHolder[0].composeAction();
                    refreshBtn[0].run();
                    return;
                }
                if (text.isEmpty()) {
                    screen.err("Write a message first.");
                    compose.requestFocus();
                    return;
                }
                if (!conv.canMessage) {
                    screen.err(notFriendsText(title));
                    return;
                }
                compose.setText("");
                compose.requestFocus();
                sendText(act, screen, conv, otherId, title,
                    notice, text);
                conv.replyToId = "";
                conv.replySnapshot = "";
                replyNotice.setVisibility(View.GONE);
                cancelReplyBtn[0].setVisibility(View.GONE);
            }
        });
        {
            LinearLayout bar = new LinearLayout(act);
            bar.setOrientation(LinearLayout.VERTICAL);
            bar.setBackgroundColor(Ui.bgColor(act));
            bar.addView(replyNotice, Ui.matchWrapParams(act, 4));
            bar.addView(cancelReplyBtn[0],
                Ui.matchWrapParams(act, 4));
            LinearLayout composeRow = Ui.barRow(act);
            if (Attachments.visible(act,
                    FeatureStates.CHAT_FILES_PERSONAL)) {
                Button attachBtn = Attachments.button(act, screen,
                    "/api/personal/conversations/"
                        + ApiClient.enc(otherId) + "/attach",
                    FeatureStates.CHAT_FILES_PERSONAL,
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
                            if (message != null
                                    && message.length() > 0) {
                                appendMessages(act, screen, conv,
                                    otherId, title, notice,
                                    single(message), false);
                            }
                        }
                    });
                composeRow.addView(attachBtn,
                    Ui.barParams(act, 0.55f));
            }
            composeRow.addView(compose, Ui.barParams(act, 2f));
            composeRow.addView(sendBtn[0], Ui.barParams(act, 0.7f));
            bar.addView(composeRow);
            screen.bottomBar = bar;
        }
        if (voiceAllowed) {
            voiceHolder[0] = VoiceNote.addTo(act, screen,
                "/api/personal/conversations/"
                    + ApiClient.enc(otherId) + "/voice",
                new VoiceNote.SentListener() {
                    public void onSent(JSONObject message) {
                        if (message != null
                                && message.length() > 0) {
                            appendMessages(act, screen, conv,
                                otherId, title, notice,
                                single(message), false);
                        }
                        refreshBtn[0].run();
                    }
                });
            conv.voice = voiceHolder[0];
            voiceHolder[0].setComposeRefresh(refreshBtn[0]);
            voiceHolder[0].bindComposeButton(sendBtn[0]);
        } else if (!FeatureStates.isHidden(act,
                FeatureStates.CHAT_VOICE_PERSONAL)) {
            // Voice Off for ordinary members: the settled
            // coming-soon words, no record button.
            screen.line("Voice messages in Personal messages "
                + "are coming soon.");
        }
        refreshBtn[0].run();

        Button moreBtn = Ui.barButton(act, "More options",
            new Ui.Action() {
            public void run() {
                conversationOptions(act, screen, conv, otherId,
                    title, notice, compose, sendBtn[0]);
            }
        });
        moreBtn.setContentDescription("More options");
        screen.setHeaderRight(moreBtn);

        final Runnable loadInitial = new Runnable() {
            public void run() {
                screen.info("Loading. Please wait.");
                ApiClient.get(act,
                    "/api/personal/conversations/"
                        + ApiClient.enc(otherId), true,
                    new ApiClient.Callback() {
                    public void onOk(JSONObject data) {
                        if (!act.isCurrent(screen)) return;
                        conv.loaded = true;
                        JSONObject rel = ApiClient.obj(data,
                            "relationship");
                        conv.canMessage = ApiClient.b(rel,
                            "canMessage");
                        conv.muted = ApiClient.b(data, "muted");
                        if (!conv.canMessage) {
                            notice.setText(notFriendsText(title));
                            notice.setVisibility(View.VISIBLE);
                            compose.setEnabled(false);
                            sendBtn[0].setEnabled(false);
                            if (conv.voice != null) {
                                conv.voice.setBlocked(true);
                            }
                        }
                        JSONArray messages = ApiClient.arr(data,
                            "messages");
                        View firstUnread = appendMessages(act,
                            screen, conv, otherId, title, notice,
                            messages, false);
                        conv.hasOlder = ApiClient.b(data,
                            "hasOlder");
                        olderBtn[0].setVisibility(conv.hasOlder
                            ? View.VISIBLE : View.GONE);
                        if (conv.messageViews.isEmpty()
                                && conv.emptyView == null) {
                            TextView empty = Ui.lineText(act,
                                "No messages yet. Write the "
                                + "first message to " + title
                                + ".");
                            conv.emptyView = empty;
                            screen.insertAt(
                                screen.root.indexOfChild(notice),
                                empty);
                        }
                        screen.info("");
                        // First unread, else the edit box:
                        // same as the other chats. Announce
                        // how many are unread, then swiping
                        // forward reads through them; earlier
                        // messages stay behind unless cleared.
                        int unreadCount = ApiClient.i(data,
                            "unreadCount");
                        if (unreadCount > 0) {
                            screen.announce(unreadCount
                                + (unreadCount == 1
                                    ? " unread message from "
                                    : " unread messages from ")
                                + title + ".");
                        }
                        if (firstUnread != null) {
                            Ui.focusView(firstUnread);
                        } else {
                            act.scrollToBottom();
                            Ui.focusView(compose);
                        }
                    }
                    public void onError(ApiClient.ApiException e) {
                        if (act.isCurrent(screen)) {
                            screen.err(e.status == 0
                                ? "Chat needs internet. You are "
                                    + "offline now. Messages "
                                    + "will load when you are "
                                    + "back online."
                                : e.getMessage());
                        }
                    }
                });
            }
        };
        loadInitial.run();

        final Runnable fetchNew = new Runnable() {
            public void run() {
                if (conv.stopped || !conv.loaded
                        || !act.isCurrent(screen)) return;
                ApiClient.get(act,
                    "/api/personal/conversations/"
                        + ApiClient.enc(otherId)
                        + "?after=" + conv.lastSeq, true,
                    new ApiClient.Callback() {
                    public void onOk(JSONObject data) {
                        if (conv.stopped
                                || !act.isCurrent(screen)) return;
                        appendMessages(act, screen, conv, otherId,
                            title, notice,
                            ApiClient.arr(data, "messages"), true);
                    }
                    public void onError(
                            ApiClient.ApiException e) {
                        /* silent: next poll retries */
                    }
                });
            }
        };
        final Handler handler = new Handler(Looper.getMainLooper());
        final Runnable[] poll = new Runnable[1];
        poll[0] = new Runnable() {
            public void run() {
                if (conv.stopped) return;
                fetchNew.run();
                handler.postDelayed(poll[0],
                    PushClient.chatPollIntervalMs(act, 8000));
            }
        };
        handler.postDelayed(poll[0],
            PushClient.chatPollIntervalMs(act, 8000));
        final PushClient.ChatPushHandler pushHandler =
            new PushClient.ChatPushHandler() {
                public boolean apply(Map<String, String> data) {
                    String kind = data.get("kind");
                    if (conv.stopped || !act.isCurrent(screen)
                            || !act.isForeground()) return false;
                    if ("message_deleted".equals(kind)
                            && "personal".equals(data.get("scope"))
                            && otherId.equals(
                                data.get("conversationId"))) {
                        removeMessageView(screen, conv,
                            data.get("messageId"));
                        return true;
                    }
                    if (!"personal_message".equals(kind)
                            || !otherId.equals(
                                data.get("conversationId"))) {
                        return false;
                    }
                    // This chat is open: no shade notification,
                    // fetch the real message in place.
                    fetchNew.run();
                    handler.removeCallbacks(poll[0]);
                    handler.postDelayed(poll[0],
                        PushClient.chatPollIntervalMs(act, 8000));
                    return true;
                }
            };
        PushClient.registerChatPush(pushHandler);
        screen.onHide = new Runnable() {
            public void run() {
                conv.stopped = true;
                handler.removeCallbacks(poll[0]);
                PushClient.unregisterChatPush(pushHandler);
                if (conv.voice != null) conv.voice.cleanup();
            }
        };
        screen.onResume = new Runnable() {
            public void run() {
                conv.stopped = false;
                PushClient.registerChatPush(pushHandler);
                if (conv.voice != null) conv.voice.refresh();
                handler.removeCallbacks(poll[0]);
                handler.postDelayed(poll[0],
                    PushClient.chatPollIntervalMs(act, 8000));
                if (conv.loaded) fetchNew.run();
                else loadInitial.run();
            }
        };
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        // Reply plumbing for long-press options.
        screen.root.setTag(new Object[]{
            replyNotice, cancelReplyBtn[0], compose});
        return screen;
    }

    private static String notFriendsText(String name) {
        return "Only accepted friends can send personal "
            + "messages. You and " + name + " are not friends "
            + "now, so new messages cannot be sent. Old "
            + "messages stay here.";
    }

    private static JSONArray single(JSONObject msg) {
        JSONArray a = new JSONArray();
        a.put(msg);
        return a;
    }

    private static void sendText(final MainActivity act,
            final Ui.Screen screen, final Conv conv,
            final String otherId, final String title,
            final TextView notice, final String text) {
        final TextView pending = Ui.lineText(act,
            "You: Waiting to send: " + text);
        screen.insertAt(screen.root.indexOfChild(notice), pending);
        act.scrollToBottom();
        if (conv.emptyView != null) {
            screen.remove(conv.emptyView);
            conv.emptyView = null;
        }
        screen.announce("Sending message.");
        JSONObject payload = ApiClient.body("body", text);
        if (!conv.replyToId.isEmpty()) {
            try { payload.put("replyToId", conv.replyToId); }
            catch (Exception ignored) {}
        }
        // Offline: ApiClient outbox keeps it pending and sends
        // it by itself when internet returns; the pending line
        // above stays until the server accepts it.
        ApiClient.post(act,
            "/api/personal/conversations/"
                + ApiClient.enc(otherId) + "/messages",
            payload, new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                screen.remove(pending);
                JSONObject msg = ApiClient.obj(data, "message");
                if (msg.length() > 0) {
                    appendMessages(act, screen, conv, otherId,
                        title, notice, single(msg), false);
                }
                SentSound.play(act);
                screen.announce("Message sent.");
            }
            public void onError(ApiClient.ApiException e) {
                pending.setText("You: Not sent: " + text
                    + ". " + e.getMessage());
                screen.err("Message not sent. "
                    + e.getMessage());
            }
        });
    }

    private static String messageLabel(JSONObject m, String title) {
        boolean mine = ApiClient.b(m, "mine");
        String who = mine ? "You" : title;
        String base = who + ", "
            + ApiClient.fmtDate(ApiClient.s(m, "createdAt"))
            + ": ";
        String reply = ApiClient.s(m, "replySnapshot");
        String replyPart = reply.isEmpty() ? ""
            : "Reply to " + reply + ". Message: ";
        String seen = mine
            && !ApiClient.s(m, "readAt").isEmpty()
            ? " Seen." : "";
        if (VoiceNote.isVoice(m)) {
            String caption = ApiClient.s(m, "body").trim();
            return base + replyPart + "Voice message, "
                + VoiceNote.durationText(
                    m.optLong("audioDurationMs", 0))
                + (caption.isEmpty() ? "." : ". " + caption)
                + seen;
        }
        String attach = Attachments.label(m);
        if (!attach.isEmpty()) {
            String caption = ApiClient.s(m, "body").trim();
            return base + replyPart + attach
                + (caption.isEmpty() ? "." : ". " + caption)
                + seen;
        }
        return base + replyPart + ApiClient.s(m, "body") + seen;
    }

    /** Append messages; returns the first unread view, if any. */
    private static View appendMessages(final MainActivity act,
            final Ui.Screen screen, final Conv conv,
            final String otherId, final String title,
            final TextView notice, JSONArray messages,
            boolean announceNew) {
        View firstUnread = null;
        String lastOther = "";
        for (int i = 0; i < messages.length(); i++) {
            final JSONObject m = messages.optJSONObject(i);
            if (m == null) continue;
            String id = ApiClient.s(m, "id");
            if (!id.isEmpty() && conv.seen.contains(id)) continue;
            if (!id.isEmpty()) conv.seen.add(id);
            long seq = m.optLong("seq", 0);
            if (conv.firstSeq < 0 || seq < conv.firstSeq) {
                conv.firstSeq = seq;
            }
            if (seq > conv.lastSeq) conv.lastSeq = seq;
            final LinearLayout block = new LinearLayout(act);
            block.setOrientation(LinearLayout.VERTICAL);
            final String label = messageLabel(m, title);
            TextView line = Ui.lineText(act, label);
            line.setContentDescription(label
                + ". Long press for message options.");
            block.addView(line);
            if (VoiceNote.isVoice(m)) {
                VoiceNote.addMessageButtons(act, screen, block,
                    label,
                    "/api/personal/messages/"
                        + ApiClient.enc(id) + "/audio",
                    m.optLong("audioDurationMs", 0), null);
            }
            if (Attachments.hasAttachment(m)) {
                Attachments.addOpenButton(act, screen, block, m,
                    "/api/personal/messages/"
                        + ApiClient.enc(id) + "/attachment");
            }
            block.setTag(id);
            ChatOptions.attach(line, new Ui.Action() {
                public void run() {
                    messageOptions(act, screen, conv, otherId,
                        title, notice, m, block);
                }
            });
            screen.insertAt(screen.root.indexOfChild(notice),
                block);
            conv.messageViews.add(block);
            if (!ApiClient.b(m, "mine")
                    && ApiClient.s(m, "readAt").isEmpty()
                    && firstUnread == null) {
                firstUnread = line;
            }
            if (announceNew && !ApiClient.b(m, "mine")) {
                lastOther = label;
            }
        }
        if (conv.emptyView != null
                && !conv.messageViews.isEmpty()) {
            screen.remove(conv.emptyView);
            conv.emptyView = null;
        }
        if (announceNew && !lastOther.isEmpty()) {
            screen.announce(lastOther);
            act.scrollToBottom();
        }
        return firstUnread;
    }

    private static void removeMessageView(Ui.Screen screen,
            Conv conv, String messageId) {
        if (messageId == null) return;
        for (View v : new ArrayList<View>(conv.messageViews)) {
            if (messageId.equals(v.getTag())) {
                screen.remove(v);
                conv.messageViews.remove(v);
            }
        }
    }

    private static void loadOlder(final MainActivity act,
            final Ui.Screen screen, final Conv conv,
            final String otherId, final String title,
            final Button olderBtn) {
        if (conv.firstSeq <= 0) return;
        ApiClient.get(act,
            "/api/personal/conversations/"
                + ApiClient.enc(otherId)
                + "?before=" + conv.firstSeq, true,
            new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                if (!act.isCurrent(screen)) return;
                JSONArray messages = ApiClient.arr(data,
                    "messages");
                // Older page goes above, in order: insert at
                // the first message position one by one.
                int insertAt = conv.messageViews.isEmpty()
                    ? screen.root.getChildCount()
                    : screen.root.indexOfChild(
                        conv.messageViews.get(0));
                List<View> added = new ArrayList<View>();
                for (int i = 0; i < messages.length(); i++) {
                    JSONObject m = messages.optJSONObject(i);
                    if (m == null) continue;
                    String id = ApiClient.s(m, "id");
                    if (!id.isEmpty() && conv.seen.contains(id)) {
                        continue;
                    }
                    if (!id.isEmpty()) conv.seen.add(id);
                    long seq = m.optLong("seq", 0);
                    if (seq > 0 && seq < conv.firstSeq) {
                        conv.firstSeq = seq;
                    }
                    LinearLayout block = new LinearLayout(act);
                    block.setOrientation(LinearLayout.VERTICAL);
                    String label = messageLabel(m, title);
                    TextView line = Ui.lineText(act, label);
                    line.setContentDescription(label
                        + ". Long press for message options.");
                    block.addView(line);
                    block.setTag(id);
                    screen.insertAt(insertAt++, block);
                    added.add(block);
                }
                conv.messageViews.addAll(0, added);
                conv.hasOlder = ApiClient.b(data, "hasOlder");
                olderBtn.setVisibility(conv.hasOlder
                    ? View.VISIBLE : View.GONE);
                screen.announce(added.isEmpty()
                    ? "No older messages."
                    : added.size() + " older messages loaded.");
            }
            public void onError(ApiClient.ApiException e) {
                screen.err(e.getMessage());
            }
        });
    }

    private static void messageOptions(final MainActivity act,
            final Ui.Screen screen, final Conv conv,
            final String otherId, final String title,
            final TextView notice, final JSONObject m,
            final View block) {
        final String id = ApiClient.s(m, "id");
        final boolean mine = ApiClient.b(m, "mine");
        final String bodyText = ApiClient.s(m, "body");
        List<String> labels = new ArrayList<String>();
        List<Ui.Action> actions = new ArrayList<Ui.Action>();
        labels.add("Reply");
        actions.add(new Ui.Action() { public void run() {
            conv.replyToId = id;
            conv.replySnapshot = (mine ? "You" : title) + ": "
                + (bodyText.isEmpty()
                    ? messageLabel(m, title) : bodyText);
            Object[] tag = (Object[]) screen.root.getTag();
            if (tag != null) {
                TextView replyNotice = (TextView) tag[0];
                Button cancel = (Button) tag[1];
                EditText compose = (EditText) tag[2];
                replyNotice.setText("Replying to "
                    + conv.replySnapshot);
                replyNotice.setVisibility(View.VISIBLE);
                cancel.setVisibility(View.VISIBLE);
                compose.requestFocus();
            }
            screen.announce("Replying to "
                + conv.replySnapshot);
        }});
        if (!bodyText.isEmpty()) {
            labels.add("Copy message");
            actions.add(new Ui.Action() { public void run() {
                ChatOptions.copy(act, screen, bodyText);
            }});
        }
        labels.add("Delete for me");
        actions.add(new Ui.Action() { public void run() {
            ChatOptions.confirmDelete(act, "Delete for me?",
                "This message will be deleted only for you. "
                    + title + " still has it.",
                "Delete for me", new Ui.Action() {
                public void run() {
                    ChatOptions.deleteMessage(act, screen,
                        "/api/personal/messages/"
                            + ApiClient.enc(id)
                            + "/delete-for-me", block);
                    conv.messageViews.remove(block);
                }
            });
        }});
        if (mine) {
            labels.add("Delete for everyone");
            actions.add(new Ui.Action() { public void run() {
                ChatOptions.confirmDelete(act,
                    "Delete for everyone?",
                    "Your message will be removed from the "
                        + "server and from " + title
                        + "'s phone and notification shade. "
                        + "This cannot be undone.",
                    "Delete for everyone", new Ui.Action() {
                    public void run() {
                        ChatOptions.deleteMessage(act, screen,
                            "/api/personal/messages/"
                                + ApiClient.enc(id)
                                + "/delete-for-everyone", block);
                        conv.messageViews.remove(block);
                    }
                });
            }});
        } else {
            labels.add("Report message");
            actions.add(new Ui.Action() { public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return reportScreen(act, id, title,
                            messageLabel(m, title));
                    }
                });
            }});
        }
        ChatOptions.show(act, "Message options",
            labels.toArray(new String[0]),
            actions.toArray(new Ui.Action[0]));
    }

    private static void conversationOptions(
            final MainActivity act, final Ui.Screen screen,
            final Conv conv, final String otherId,
            final String title, final TextView notice,
            final EditText compose, final Button sendBtn) {
        ChatOptions.show(act, "More options",
            new String[]{
                "View profile",
                conv.muted ? "Unmute notifications"
                    : "Mute notifications",
                "Clear chat for me",
                "Delete conversation for me",
                "Block " + title,
                "Unfriend " + title,
            },
            new Ui.Action[]{
                new Ui.Action() { public void run() {
                    openProfile(act, otherId, title);
                }},
                new Ui.Action() { public void run() {
                    ApiClient.post(act,
                        "/api/personal/conversations/"
                            + ApiClient.enc(otherId) + "/mute",
                        ApiClient.body("muted", !conv.muted),
                        new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            conv.muted = ApiClient.b(data,
                                "muted");
                            screen.ok(ApiClient.s(data,
                                "message"));
                        }
                        public void onError(
                                ApiClient.ApiException e) {
                            screen.err(e.getMessage());
                        }
                    });
                }},
                new Ui.Action() { public void run() {
                    clearForMe(act, screen, conv, otherId, title,
                        notice, false);
                }},
                new Ui.Action() { public void run() {
                    clearForMe(act, screen, conv, otherId, title,
                        notice, true);
                }},
                new Ui.Action() { public void run() {
                    confirmBlock(act, screen, otherId, title,
                        new Runnable() {
                        public void run() { act.navBack(); }
                    });
                }},
                new Ui.Action() { public void run() {
                    ChatOptions.confirmDelete(act,
                        "Unfriend " + title + "?",
                        "Old messages stay, but neither of "
                            + "you can send new personal "
                            + "messages until you are friends "
                            + "again.",
                        "Unfriend", new Ui.Action() {
                        public void run() {
                            postAction(act, screen,
                                "/api/personal/friends/"
                                    + ApiClient.enc(otherId)
                                    + "/unfriend",
                                new Runnable() {
                                public void run() {
                                    act.navBack();
                                }
                            });
                        }
                    });
                }},
            });
    }

    private static void clearForMe(final MainActivity act,
            final Ui.Screen screen, final Conv conv,
            final String otherId, final String title,
            final TextView notice, final boolean deleteConv) {
        ChatOptions.confirmDelete(act,
            deleteConv ? "Delete conversation for me?"
                : "Clear chat for me?",
            (deleteConv
                ? "This conversation will be deleted only "
                    + "for you. "
                : "All messages up to now will be hidden "
                    + "only for you. ")
                + title + " still has them. A new message "
                + "will appear here.",
            deleteConv ? "Delete for me" : "Clear chat for me",
            new Ui.Action() {
            public void run() {
                ApiClient.post(act,
                    "/api/personal/conversations/"
                        + ApiClient.enc(otherId) + "/clear-for-me",
                    ApiClient.body("deleteConversation",
                        deleteConv),
                    new ApiClient.Callback() {
                    public void onOk(JSONObject data) {
                        for (View v : conv.messageViews) {
                            screen.remove(v);
                        }
                        conv.messageViews.clear();
                        screen.ok(ApiClient.s(data, "message"));
                        if (deleteConv) act.navBack();
                    }
                    public void onError(
                            ApiClient.ApiException e) {
                        screen.err(e.getMessage());
                    }
                });
            }
        });
    }

    // ---------- Report ----------

    public static Ui.Screen reportScreen(final MainActivity act,
            final String messageId, final String authorName,
            String messageLabel) {
        final Ui.Screen screen =
            new Ui.Screen(act, "Report message");
        screen.hint("This report goes privately to the admin "
            + "team. It will appear in your Message Admin "
            + "team thread, and the admin team reply will "
            + "appear there. " + authorName + " is not told "
            + "who reported. Report only what is true: a "
            + "false report may lead to a ban, by the "
            + "owner's decision.");
        screen.line("Reported personal message: " + messageLabel);
        final EditText reason = screen.field("Reason for report",
            Ui.INPUT_MULTILINE,
            "Write why you are reporting this message, or "
                + "record a voice note below, or do both. "
                + "Maximum 1000 characters.");
        screen.placeStatus();
        final VoiceNote[] voiceHolder = new VoiceNote[1];
        final Button[] sendBtn = new Button[1];
        sendBtn[0] = screen.button("Send report to admin team",
            new Ui.Action() {
            public void run() {
                VoiceNote voice = voiceHolder[0];
                String text = reason.getText().toString().trim();
                if (voice != null && !voice.prepareAttachment()) {
                    return;
                }
                if (text.isEmpty()
                        && (voice == null
                            || !voice.hasAttachment())) {
                    screen.err("Write a reason or record a "
                        + "voice note first, then tap Send "
                        + "report to admin team.");
                    reason.requestFocus();
                    return;
                }
                JSONObject payload = ApiClient.body("reason",
                    text);
                if (voice != null
                        && !voice.putAttachment(payload)) {
                    return;
                }
                screen.busy(sendBtn[0], true);
                screen.info("Sending report, please wait");
                ApiClient.post(act,
                    "/api/personal/messages/"
                        + ApiClient.enc(messageId) + "/report",
                    payload, new ApiClient.Callback() {
                    public void onOk(JSONObject data) {
                        if (voiceHolder[0] != null) {
                            voiceHolder[0].clearAttachment();
                        }
                        String msg = ApiClient.s(data, "message");
                        act.navBack();
                        act.announceCurrent(msg.isEmpty()
                            ? "Report sent to the admin team."
                            : msg);
                    }
                    public void onError(
                            ApiClient.ApiException e) {
                        screen.busy(sendBtn[0], false);
                        screen.err(e.status == 0
                            ? "Report not sent. You are "
                                + "offline now. Your reason "
                                + "and voice note are still "
                                + "here."
                            : e.getMessage());
                    }
                });
            }
        });
        voiceHolder[0] = VoiceNote.addOptionalAttachment(act,
            screen);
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
}
