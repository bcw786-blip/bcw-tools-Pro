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
 * Owner exception (2026-12-25): this section is visible to
 * everyone. Ordinary-to-ordinary messaging stays Off until
 * the owner turns Personal messages On, but the Owner can
 * message any approved member without a friend request,
 * and a member can message the Owner by text (Message
 * Owner control, On by default; voice/files to the Owner
 * are separate controls, Off by default). Find a member
 * is Owner-only until its control is turned On; while it
 * is Off, a new friend request can be sent only from an
 * online member's profile, never from Public chat.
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

    // Conversations read moments ago on this phone. The
    // inbox paints first from a cached copy that still
    // shows their old unread count; a row read within the
    // last few seconds paints cleared at once, and a new
    // message push for that chat cancels the marker so a
    // genuinely new unread is never hidden (owner fault
    // 2026-12-27).
    private static final java.util.Map<String, Long>
        recentlyReadChats =
            new java.util.HashMap<String, Long>();

    static void noteConversationRead(String otherId) {
        if (otherId != null && !otherId.isEmpty()) {
            recentlyReadChats.put(otherId,
                System.currentTimeMillis());
        }
    }

    private static boolean justRead(String otherId) {
        Long at = recentlyReadChats.get(otherId);
        return at != null && System.currentTimeMillis()
            - at.longValue() < 20000L;
    }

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
        openProfile(act, userId, name, "");
    }

    /** Source decides whether a NEW friend request may be
     *  offered on the profile: "online" (online members
     *  list) or "find-member" only. Public chat, inbox,
     *  friends and every other source never offer it. */
    private static void openProfile(final MainActivity act,
            final String userId, final String name,
            final String source) {
        act.navShow(new Ui.Factory() {
            public Ui.Screen create() {
                return PublicScreens.memberProfile(act, userId,
                    name, source);
            }
        });
    }

    /** Server relationship flags (backend contract): the
     *  relationship object carries meIsOwner / otherIsOwner
     *  / canMessage / canVoice / canAttach. Local fallbacks
     *  keep the Owner exception working on older responses
     *  that only carry the Owner tag. */
    static boolean relMeIsOwner(MainActivity act,
            JSONObject rel) {
        return (rel != null && (ApiClient.b(rel, "isOwner")
                || ApiClient.b(rel, "meIsOwner")))
            || FeatureStates.publicOwner(act);
    }

    static boolean relOtherIsOwner(JSONObject rel,
            JSONObject member) {
        if (rel != null && ApiClient.b(rel, "otherIsOwner")) {
            return true;
        }
        if (member != null && (ApiClient.b(member, "isOwner")
                || "owner".equals(ApiClient.s(member,
                    "adminRole"))
                || "Owner".equals(ApiClient.s(member,
                    "adminTagLabel")))) {
            return true;
        }
        return rel != null
            && "owner".equals(ApiClient.s(rel, "otherAdminRole"));
    }

    /** May I open/send in this conversation now? Server
     *  canMessage wins; the Owner exception is the local
     *  fallback (Owner to anyone; anyone texting the Owner
     *  while Message Owner text is On). Blocked/unavailable
     *  never message. */
    static boolean relCanMessage(MainActivity act,
            JSONObject rel, JSONObject member) {
        if (rel != null && ApiClient.b(rel, "canMessage")) {
            return true;
        }
        String state = rel == null ? ""
            : ApiClient.s(rel, "state");
        if ("blocked_by_me".equals(state)
                || "blocked_me".equals(state)
                || "unavailable".equals(state)
                || "self".equals(state)) {
            return false;
        }
        if (relMeIsOwner(act, rel)) return true;
        // Texting the Owner is the settled exception,
        // open by default with no feature key.
        return relOtherIsOwner(rel, member);
    }

    /** Remember the server-confirmed Owner identity so
     *  Find a member / Message Owner paint instantly. */
    private static void noteOwnerIdentity(MainActivity act,
            JSONObject data) {
        if (data != null && data.has("meIsOwner")) {
            ApiClient.putPrefBool(act, "bcw_is_owner",
                ApiClient.b(data, "meIsOwner"));
        } else if (data != null && data.has("isOwner")
                && data.has("otherIsOwner")) {
            // A relationship object: isOwner means me.
            ApiClient.putPrefBool(act, "bcw_is_owner",
                ApiClient.b(data, "isOwner"));
        }
    }

    private static boolean findMemberAllowed(
            MainActivity act, JSONObject data) {
        noteOwnerIdentity(act, data);
        return FeatureStates.findMemberVisible(act)
            || (data != null
                && ApiClient.b(data, "findMemberAllowed"));
    }

    /**
     * Send a friend request with the result spoken in place
     * (owner report 2026-12-28: Send seemed to disable and
     * re-enable with nothing announced).
     *
     * Proven in code: this button was never disabled and no
     * "sending" was ever announced, the request body carried
     * no source, and a server refusal (for example the member
     * had gone offline since the profile opened, so the
     * online-only rule refused it) went only to the screen
     * status line, which on a profile sits after all the
     * profile details at the page end. So the tap felt
     * silent. Now: sending is announced, the button is never
     * disabled (disabling the focused button throws
     * screen-reader focus away), a guard stops a double tap,
     * the real source is sent, and any error is announced
     * and written in a line right under the Send button.
     */
    private static void sendFriendRequest(final MainActivity act,
            final Ui.Screen screen, LinearLayout body,
            final Button[] buttonHolder, final String userId,
            final String name, final String source,
            final Runnable after) {
        final TextView[] resultHolder = {null};
        final boolean[] sending = {false};
        buttonHolder[0] = screen.buttonIn(body,
            "Send friend request to " + name, 0, new Ui.Action() {
            public void run() {
                if (sending[0]) {
                    screen.announce("Sending friend request to "
                        + name + ", please wait.");
                    return;
                }
                sending[0] = true;
                resultHolder[0].setVisibility(View.GONE);
                screen.announce("Sending friend request to "
                    + name + ", please wait.");
                JSONObject payload = source == null
                        || source.isEmpty()
                    ? new JSONObject()
                    : ApiClient.body("source", source);
                ApiClient.post(act,
                    "/api/personal/friends/"
                        + ApiClient.enc(userId) + "/request",
                    payload, new ApiClient.Callback() {
                    public void onOk(JSONObject data) {
                        sending[0] = false;
                        String msg = ApiClient.s(data, "message");
                        if (after != null) after.run();
                        act.announceCurrent(msg.isEmpty()
                            ? "Friend request sent to " + name + "."
                            : msg);
                    }
                    public void onError(
                            ApiClient.ApiException e) {
                        sending[0] = false;
                        String msg = "Friend request not sent. "
                            + (e.status == 0
                                ? "Needs internet. You are "
                                    + "offline now."
                                : e.getMessage());
                        resultHolder[0].setText(msg);
                        resultHolder[0].setVisibility(
                            View.VISIBLE);
                        screen.announce(msg);
                    }
                });
            }
        });
        // Result line right under Send in layout and swipe
        // order, not after all the profile details.
        final TextView result = Ui.lineText(act, "");
        result.setVisibility(View.GONE);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT);
        rp.topMargin = Ui.dp(act, 8);
        body.addView(result, rp);
        resultHolder[0] = result;
        Ui.traversalAfter(result, buttonHolder[0]);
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
        addRelationshipButtons(act, screen, body, userId, name,
            relationship, "");
    }

    public static void addRelationshipButtons(
            final MainActivity act, final Ui.Screen screen,
            LinearLayout body, final String userId,
            final String name, JSONObject relationship,
            final String source) {
        if (relationship == null || relationship.length() == 0) {
            return;
        }
        final String state = ApiClient.s(relationship, "state");
        if ("self".equals(state)) return;
        noteOwnerIdentity(act, relationship);
        boolean meAllowed = ApiClient.b(relationship,
            "featureAllowedMe");
        boolean friendMeAllowed = relationship.has(
                "friendFeatureAllowedMe")
            ? ApiClient.b(relationship, "friendFeatureAllowedMe")
            : FeatureStates.isOn(act,
                FeatureStates.FRIEND_REQUESTS);
        boolean friendOtherAllowed = !relationship.has(
                "friendFeatureAllowedOther")
            || ApiClient.b(relationship,
                "friendFeatureAllowedOther");
        final boolean otherIsOwner =
            relOtherIsOwner(relationship, null);
        final boolean canMessage = relCanMessage(act,
            relationship, null);
        final Runnable reloadProfile = new Runnable() {
            public void run() {
                act.replaceCurrent(PublicScreens.memberProfile(
                    act, userId, name, source));
            }
        };
        // Message first when it is open: accepted friends
        // with Personal messages On, the Owner to anyone,
        // or a member texting the Owner (text On by
        // default). No friend request is needed for the
        // Owner exception.
        if (canMessage) {
            screen.buttonIn(body, "Message " + name
                    + (otherIsOwner ? ", Owner" : ""), 0,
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
            if ("friends".equals(state)) return;
            // Not friends yet (Owner exception): fall through
            // so a friend request can still be offered where
            // the source allows it.
        } else if ("friends".equals(state)) {
            if (!FeatureStates.isHidden(act,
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
        if ("blocked_by_me".equals(state)) {
            screen.buttonIn(body, "Unblock " + name, 0,
                new Ui.Action() {
                public void run() {
                    postAction(act, screen,
                        "/api/personal/unblock/"
                            + ApiClient.enc(userId),
                        reloadProfile);
                }
            });
            return;
        }
        if ("unavailable".equals(state)) {
            if (!canMessage) {
                screen.buttonIn(body,
                    name + " is not receiving personal messages",
                    0, new Ui.Action() {
                    public void run() {
                        screen.info(name + " is not receiving "
                            + "personal messages from you.");
                    }
                });
            }
            return;
        }
        if (!friendMeAllowed || FeatureStates.isHidden(act,
                FeatureStates.FRIEND_REQUESTS)) {
            if (!canMessage && !FeatureStates.isHidden(act,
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
            if (!canMessage) {
                screen.buttonIn(body,
                    "Friend requests coming soon for " + name, 0,
                    new Ui.Action() {
                    public void run() {
                        screen.info("Friend requests are coming "
                            + "soon for " + name + ". They cannot "
                            + "receive friend requests yet.");
                    }
                });
            }
            return;
        }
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
                                    + "/cancel", reloadProfile);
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
                        reloadProfile);
                }
            });
            screen.buttonIn(body,
                "Reject friend request from " + name, 0,
                new Ui.Action() {
                public void run() {
                    postAction(act, screen,
                        "/api/personal/friends/"
                            + ApiClient.enc(userId) + "/decline",
                        reloadProfile);
                }
            });
        } else {
            // A NEW friend request only from an online
            // member's profile, or from Find a member when
            // that is open for me. Never from Public chat
            // or any other place (owner order 2026-12-25).
            boolean mayRequest = "online".equals(source)
                || ("find-member".equals(source)
                    && findMemberAllowed(act, relationship));
            if (mayRequest) {
                sendFriendRequest(act, screen, body,
                    new Button[1], userId, name, source,
                    reloadProfile);
            }
        }
    }

    // ---------- Inbox ----------

    public static Ui.Screen inboxScreen(final MainActivity act) {
        final Ui.Screen screen =
            new Ui.Screen(act, "Personal messages");
        // One top line (owner order 2026-12-27): Back at
        // the top left, Find a member and My friends beside
        // the heading, Search at the far right corner, and
        // the chats below. Friend requests settings moved
        // to My profile; it is not in this list any more.
        screen.headingView.setTextSize(19);
        final LinearLayout topMiddle = new LinearLayout(act);
        topMiddle.setOrientation(LinearLayout.HORIZONTAL);
        // Find a member: Owner-only until its control is
        // turned On. Created but gone for ordinary members
        // (never a swipe stop); the inbox response can
        // reveal it if the local Owner identity was stale.
        final Button findBtn = Ui.barButton(act,
            "Find a member", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return searchScreen(act);
                    }
                });
            }
        });
        findBtn.setText("Find");
        findBtn.setContentDescription("Find a member");
        findBtn.setVisibility(
            FeatureStates.findMemberVisible(act)
                ? View.VISIBLE : View.GONE);
        topMiddle.addView(findBtn, new LinearLayout
            .LayoutParams(LinearLayout.LayoutParams
                .WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        if (!FeatureStates.isHidden(act,
                FeatureStates.FRIEND_REQUESTS)) {
            final boolean friendsOff = !FeatureStates.isOn(act,
                FeatureStates.FRIEND_REQUESTS);
            Button friendsBtn = Ui.barButton(act,
                friendsOff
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
            friendsBtn.setText("Friends");
            friendsBtn.setContentDescription(friendsOff
                ? "My friends, coming soon" : "My friends");
            topMiddle.addView(friendsBtn, new LinearLayout
                .LayoutParams(LinearLayout.LayoutParams
                    .WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT));
        }
        screen.setHeaderMiddle(topMiddle);
        Button searchBtn = Ui.barButton(act, "Search chats",
            new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return searchChatsScreen(act);
                    }
                });
            }
        });
        searchBtn.setText("Search");
        searchBtn.setContentDescription("Search chats. "
            + "Search your existing chats by name, message "
            + "or file name.");
        screen.setHeaderRight(searchBtn);
        screen.hint("Your private chats, newest first. Tap "
            + "a chat to open it. Long press a chat for more "
            + "options."
            + (FeatureStates.isOn(act,
                    FeatureStates.PERSONAL_MESSAGES)
                ? ""
                : " Personal messages between ordinary "
                    + "members are coming soon; messaging "
                    + "the Owner by text is open."));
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
                        if (findMemberAllowed(act, data)) {
                            findBtn.setVisibility(View.VISIBLE);
                        }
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
                                "No personal chats yet."
                                + (findBtn.getVisibility()
                                        == View.VISIBLE
                                    ? " Tap Find a member to "
                                        + "see all approved "
                                        + "members."
                                    : " Open an online "
                                        + "member's profile to "
                                        + "send a friend "
                                        + "request, or message "
                                        + "the Owner from the "
                                        + "Owner's profile."));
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
                            int unread = justRead(otherId)
                                ? 0 : ApiClient.i(c, "unread");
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
                    if ("personal_message".equals(kind)) {
                        recentlyReadChats.remove(
                            data.get("conversationId"));
                        PublicScreens.noteChatPushArrived(kind);
                    }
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

    // ---------- Search chats (existing conversations) ----------

    /**
     * Search only my existing personal conversations, by
     * member name, message content or attached file name
     * (owner order 2026-12-25). This is never a general
     * member search: while Find a member is Off for
     * ordinary members, no member without a conversation
     * can be found here. Backend contract:
     * GET /api/personal/inbox/search?q=... returns
     * {conversations:[{userId,name,isOwner,matchedByName,
     * matchedMessage:{id,body,attachment,createdAt}|null,
     * lastMessage,lastMessageAt}]}. Tapping a result opens
     * that conversation, focused on the matching message
     * when it is in the loaded page.
     */
    public static Ui.Screen searchChatsScreen(
            final MainActivity act) {
        final Ui.Screen screen =
            new Ui.Screen(act, "Search chats");
        screen.hint("Search your existing personal chats by "
            + "member name, words in a message, or an "
            + "attached file name. Tap a result to open "
            + "that chat.");
        final LinearLayout body = new LinearLayout(act);
        body.setOrientation(LinearLayout.VERTICAL);
        final EditText[] field = new EditText[1];
        field[0] = screen.searchRow("Search chats",
            "Write a name, a word from a message, or a file "
                + "name, then tap Search on the right.",
            new Ui.Action() {
                public void run() {
                    String q = field[0].getText().toString()
                        .trim();
                    if (q.length() < 2) {
                        screen.err("Write at least 2 letters, "
                            + "then tap Search.");
                        field[0].requestFocus();
                        return;
                    }
                    body.removeAllViews();
                    body.addView(Ui.loadingText(act));
                    ApiClient.get(act,
                        "/api/personal/inbox/search?q="
                            + ApiClient.enc(q), true,
                        new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            if (!act.isCurrent(screen)) return;
                            noteOwnerIdentity(act, data);
                            body.removeAllViews();
                            JSONArray results = ApiClient.arr(
                                data, "conversations");
                            if (results.length() == 0) {
                                body.addView(Ui.lineText(act,
                                    "No chat found for \""
                                    + q + "\"."));
                                screen.announce(
                                    "No chat found.");
                                return;
                            }
                            for (int i = 0;
                                    i < results.length(); i++) {
                                final JSONObject r =
                                    results.optJSONObject(i);
                                if (r == null) continue;
                                final String userId =
                                    ApiClient.s(r, "userId");
                                final String name =
                                    ApiClient.s(r, "name");
                                JSONObject matched =
                                    ApiClient.obj(r,
                                        "matchedMessage");
                                final String messageId =
                                    ApiClient.s(matched, "id");
                                String snippet = ApiClient.s(
                                    matched, "body");
                                String fileName = ApiClient.s(
                                    ApiClient.obj(matched,
                                        "attachment"), "name");
                                String label = name
                                    + (ApiClient.b(r, "isOwner")
                                        ? ", Owner" : "");
                                if (!fileName.isEmpty()) {
                                    label += ". File: "
                                        + fileName;
                                }
                                if (!snippet.isEmpty()) {
                                    label += ". " + snippet;
                                } else if (ApiClient.b(r,
                                        "matchedByName")
                                        && !ApiClient.s(r,
                                            "lastMessage")
                                            .isEmpty()) {
                                    label += ". " + ApiClient.s(
                                        r, "lastMessage");
                                }
                                String when = ApiClient.fmtDate(
                                    matched.length() > 0
                                        ? ApiClient.s(matched,
                                            "createdAt")
                                        : ApiClient.s(r,
                                            "lastMessageAt"));
                                if (!when.isEmpty()) {
                                    label += ". " + when;
                                }
                                label += ". Tap to open chat";
                                screen.buttonIn(body, label, 0,
                                    new Ui.Action() {
                                    public void run() {
                                        act.navShow(
                                            new Ui.Factory() {
                                            public Ui.Screen
                                                    create() {
                                                return
                                                  conversationScreen(
                                                    act, userId,
                                                    name,
                                                    messageId);
                                            }
                                        });
                                    }
                                });
                            }
                            screen.announce(results.length()
                                + (results.length() == 1
                                    ? " result found."
                                    : " results found."));
                        }
                        public void onError(
                                ApiClient.ApiException e) {
                            if (!act.isCurrent(screen)) return;
                            body.removeAllViews();
                            screen.err(e.status == 0
                                ? "Search chats needs "
                                    + "internet. You are "
                                    + "offline now."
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

    // ---------- Find a member ----------

    /**
     * Find a member (owner order 2026-12-25): Owner-only
     * until the find-member control is turned On. Shows
     * the COMPLETE approved member list on open, with
     * search narrowing it. Backend contract:
     * GET /api/personal/members (all approved members)
     * and GET /api/personal/members?q=... (name search),
     * returning {members:[{userId,name,adminRole/
     * adminTagLabel,presence,relationship}], meIsOwner,
     * findMemberAllowed}. Email/WhatsApp are never in
     * this response. Tap a member to open the profile,
     * where Message (Owner exception) and Send friend
     * request live.
     */
    public static Ui.Screen searchScreen(final MainActivity act) {
        final Ui.Screen screen =
            new Ui.Screen(act, "Find a member");
        screen.hint("All approved members are listed below, "
            + "in name order. Search by name to narrow the "
            + "list. Email and WhatsApp are never shown. Tap "
            + "a name to open their profile.");
        final LinearLayout body = new LinearLayout(act);
        body.setOrientation(LinearLayout.VERTICAL);
        final EditText[] field = new EditText[1];
        final int[] nextOffset = {0};
        final String[] loadedQuery = {""};
        final Runnable[] loadHolder = new Runnable[1];
        // Complete list, page by page (server pages at 100):
        // first page on open, Load more members appends the
        // next page in place, focus stays where it was.
        loadHolder[0] = new Runnable() {
            public void run() {
                final String q = field[0] == null ? ""
                    : field[0].getText().toString().trim();
                final boolean append = q.equals(loadedQuery[0])
                    && nextOffset[0] > 0;
                if (!append) {
                    nextOffset[0] = 0;
                    body.removeAllViews();
                    body.addView(Ui.loadingText(act));
                }
                loadedQuery[0] = q;
                String path = "/api/personal/members?limit=100"
                    + "&offset=" + nextOffset[0]
                    + (q.isEmpty() ? ""
                        : "&q=" + ApiClient.enc(q));
                ApiClient.get(act, path, true,
                    new ApiClient.Callback() {
                    public void onOk(JSONObject data) {
                        if (!act.isCurrent(screen)) return;
                        if (!q.equals(loadedQuery[0])) return;
                        noteOwnerIdentity(act, data);
                        if (!append) body.removeAllViews();
                        // Remove a previous Load more button
                        // before appending the new page.
                        for (int i = body.getChildCount() - 1;
                                i >= 0; i--) {
                            View child = body.getChildAt(i);
                            if ("bcw_load_more_members".equals(
                                    child.getTag())) {
                                body.removeView(child);
                            }
                        }
                        JSONArray members = ApiClient.arr(
                            data, "members");
                        int total = data.has("total")
                            ? ApiClient.i(data, "total")
                            : members.length();
                        if (!append) {
                            addHeading(act, body,
                                (q.isEmpty()
                                    ? "Approved members, total "
                                    : "Members found, total ")
                                    + total);
                            if (members.length() == 0) {
                                body.addView(Ui.lineText(act,
                                    q.isEmpty()
                                        ? "No approved "
                                            + "members yet."
                                        : "No member found "
                                            + "with that name."));
                                return;
                            }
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
                            JSONObject rel = ApiClient.obj(m,
                                "relationship");
                            String state = ApiClient.s(rel,
                                "state");
                            String label = memberLabel(m)
                                + stateSuffix(state)
                                + ". Tap to open profile";
                            screen.buttonIn(body, label, 0,
                                new Ui.Action() {
                                public void run() {
                                    openProfile(act, userId,
                                        name, "find-member");
                                }
                            });
                        }
                        boolean hasMore = ApiClient.b(data,
                            "hasMore");
                        nextOffset[0] = hasMore
                            ? ApiClient.i(data, "nextOffset")
                            : 0;
                        if (hasMore) {
                            Button more = screen.buttonIn(body,
                                "Load more members", 0,
                                new Ui.Action() {
                                public void run() {
                                    loadHolder[0].run();
                                }
                            });
                            more.setTag("bcw_load_more_members");
                        }
                        screen.announce(members.length()
                            + (members.length() == 1
                                ? " member listed, total "
                                : " members listed, total ")
                            + total + ".");
                    }
                    public void onError(
                            ApiClient.ApiException e) {
                        if (!act.isCurrent(screen)) return;
                        if (!append) body.removeAllViews();
                        screen.err(e.status == 0
                            ? "Find a member needs internet. "
                                + "You are offline now."
                            : e.getMessage());
                    }
                });
            }
        };
        field[0] = screen.searchRow("Member name",
            "Write a name to search, or leave it empty and "
                + "tap Search to see all approved members.",
            new Ui.Action() {
                public void run() {
                    nextOffset[0] = 0;
                    loadedQuery[0] = "\u0000";
                    loadHolder[0].run();
                }
            }, null);
        screen.add(body);
        screen.placeStatus();
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        loadHolder[0].run();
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
        screen.hint("Make friends here. Tap a friend to open "
            + "your chat with them. Long press a friend for "
            + "their profile."
            + (FeatureStates.isOn(act,
                    FeatureStates.PERSONAL_MESSAGES)
                ? ""
                : " Personal messages between ordinary "
                    + "members are coming soon; messaging "
                    + "the Owner by text is open."));
        // Find a member in the one top line, far right
        // (owner order 2026-12-27): Owner-only until turned
        // On (gone, never a swipe stop, for ordinary
        // members). Friend requests settings lives in My
        // profile now, not in this list.
        final Button findBtn = Ui.barButton(act,
            "Find a member", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return searchScreen(act);
                    }
                });
            }
        });
        findBtn.setText("Find");
        findBtn.setContentDescription("Find a member");
        findBtn.setVisibility(
            FeatureStates.findMemberVisible(act)
                ? View.VISIBLE : View.GONE);
        screen.setHeaderRight(findBtn);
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
                        if (findMemberAllowed(act, data)) {
                            findBtn.setVisibility(View.VISIBLE);
                        }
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
                                "No friends yet."
                                + (findBtn.getVisibility()
                                        == View.VISIBLE
                                    ? " Tap Find a member "
                                        + "above, open a profile "
                                        + "and send a friend "
                                        + "request."
                                    : " Open an online "
                                        + "member's profile and "
                                        + "send a friend "
                                        + "request.")));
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
                            // Tap a friend: straight into the
                            // conversation (empty chat opens
                            // on the edit box for the first
                            // message). No Message button to
                            // swipe past; profile is on long
                            // press. While Personal messages
                            // is Off for ordinary members no
                            // chat opens between them (the
                            // Owner pair still opens by text).
                            final boolean canMessage =
                                ApiClient.b(m, "canMessage")
                                || relCanMessage(act,
                                    ApiClient.obj(m,
                                        "relationship"), m);
                            Button friendBtn = screen.buttonIn(
                                body, memberLabel(m)
                                    + (canMessage
                                        ? ". Tap to open chat"
                                        : ". Personal messages "
                                            + "coming soon. Tap "
                                            + "to open profile"),
                                0, new Ui.Action() {
                                public void run() {
                                    if (canMessage) {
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
                                    } else {
                                        openProfile(act, userId,
                                            name, "friends");
                                    }
                                }
                            });
                            ChatOptions.attach(friendBtn,
                                new Ui.Action() {
                                public void run() {
                                    if (canMessage) {
                                        ChatOptions.show(act,
                                            name,
                                            new String[]{
                                                "Open chat",
                                                "View profile"},
                                            new Ui.Action[]{
                                                new Ui.Action() {
                                                public void run() {
                                                    act.navShow(
                                                        new Ui
                                                          .Factory() {
                                                        public
                                                          Ui.Screen
                                                          create() {
                                                            return
                                                              conversationScreen(
                                                                act,
                                                                userId,
                                                                name);
                                                        }
                                                    });
                                                }},
                                                new Ui.Action() {
                                                public void run() {
                                                    openProfile(act,
                                                        userId, name,
                                                        "friends");
                                                }},
                                            });
                                    } else {
                                        openProfile(act, userId,
                                            name, "friends");
                                    }
                                }
                            });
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
        // Optimistic until the server relationship lands:
        // the entry points (friend tap, Message button,
        // inbox row) already gated opening this chat, and
        // the server still enforces every send.
        boolean canMessage = true;
        boolean canVoice;
        boolean canAttach;
        boolean meIsOwner;
        boolean otherIsOwner;
        String state = "";
        String focusMessageId = "";
        boolean muted;
        // Text, voice and file sends share the one FIFO
        // transfer queue (Attachments), so they reach the
        // server in the order they were sent.
        long lastSeq;
        long firstSeq = -1;
        boolean hasOlder;
        final Set<String> seen = new HashSet<String>();
        final List<View> messageViews = new ArrayList<View>();
        View emptyView;
        String replyToId = "";
        String replySnapshot = "";
        VoiceNote voice;
        Button attachBtn;
        TextView voiceSoonLine;
    }

    public static Ui.Screen conversationScreen(
            final MainActivity act, final String otherId,
            String knownName) {
        return conversationScreen(act, otherId, knownName, "");
    }

    public static Ui.Screen conversationScreen(
            final MainActivity act, final String otherId,
            String knownName, String focusMessageId) {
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
        conv.focusMessageId = focusMessageId == null
            ? "" : focusMessageId;
        final TextView notice = Ui.lineText(act, "");
        notice.setVisibility(View.GONE);
        final Button[] olderBtn = new Button[1];
        olderBtn[0] = screen.button("Load older messages",
            new Ui.Action() {
            public void run() { loadOlder(act, screen, conv,
                otherId, title, notice, olderBtn[0]); }
        });
        olderBtn[0].setVisibility(View.GONE);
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
        // Preliminary only (which controls to paint): the
        // server relationship canVoice/canAttach decides
        // after load. Voice to the Owner and files to the
        // Owner are Off by default, so an ordinary member
        // opening the Owner chat paints text-only.
        final boolean voiceAllowed = FeatureStates.isOn(act,
                FeatureStates.CHAT_VOICE_PERSONAL)
            || FeatureStates.rawIsOn(act,
                FeatureStates.MESSAGE_OWNER_VOICE)
            || FeatureStates.publicOwner(act);
        conv.canVoice = voiceAllowed;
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
                if (conv.canVoice && voiceHolder[0] != null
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
                if (text.isEmpty() && conv.canVoice
                        && voiceHolder[0] != null) {
                    if (!conv.canMessage) {
                        screen.err(notFriendsText(conv, title));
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
                    screen.err(notFriendsText(conv, title));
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
        final String attachKey = FeatureStates.isOn(act,
                FeatureStates.CHAT_FILES_PERSONAL)
            ? FeatureStates.CHAT_FILES_PERSONAL
            : FeatureStates.MESSAGE_OWNER_FILES;
        {
            LinearLayout bar = new LinearLayout(act);
            bar.setOrientation(LinearLayout.VERTICAL);
            bar.setBackgroundColor(Ui.bgColor(act));
            bar.addView(replyNotice, Ui.matchWrapParams(act, 4));
            bar.addView(cancelReplyBtn[0],
                Ui.matchWrapParams(act, 4));
            LinearLayout composeRow = Ui.barRow(act);
            // Attach paints only when a files control could
            // allow it here; the server canAttach hides it
            // after load when this pair may not send files
            // (for example files to the Owner still Off).
            // The key handed to Attachments is the one that
            // could allow this chat, so its own tap check
            // agrees with the server.
            if (Attachments.visible(act,
                    FeatureStates.CHAT_FILES_PERSONAL)
                    || Attachments.visible(act,
                        FeatureStates.MESSAGE_OWNER_FILES)) {
                final java.util.Map<String, View> sendingItems =
                    new java.util.HashMap<String, View>();
                Button attachBtn = Attachments.button(act, screen,
                    "/api/personal/conversations/"
                        + ApiClient.enc(otherId) + "/attach",
                    attachKey,
                    new Attachments.CaptionSource() {
                        public String caption() {
                            String text = compose.getText()
                                .toString().trim();
                            compose.setText("");
                            return text;
                        }
                    },
                    new Attachments.SentListener() {
                        public boolean onSending(
                                JSONObject optimistic,
                                String transferId) {
                            LinearLayout item =
                                Attachments.addOptimisticItem(
                                    act, screen, optimistic,
                                    transferId);
                            sendingItems.put(transferId, item);
                            screen.insertAt(screen.root
                                .indexOfChild(notice), item);
                            if (conv.emptyView != null) {
                                screen.remove(conv.emptyView);
                                conv.emptyView = null;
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
                                appendMessages(act, screen, conv,
                                    otherId, title, notice,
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
                conv.attachBtn = attachBtn;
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
            voiceHolder[0].setOptimisticAnchor(notice);
        } else if (!FeatureStates.isHidden(act,
                FeatureStates.CHAT_VOICE_PERSONAL)) {
            // Voice Off here: plain words, no record button.
            conv.voiceSoonLine = screen.line(
                "Voice messages here are coming soon.");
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
                        noteOwnerIdentity(act, rel);
                        conv.state = ApiClient.s(rel, "state");
                        conv.meIsOwner = relMeIsOwner(act, rel);
                        conv.otherIsOwner = relOtherIsOwner(
                            rel, ApiClient.obj(data, "member"));
                        conv.canMessage = relCanMessage(act,
                            rel, ApiClient.obj(data, "member"));
                        conv.canVoice = rel.has("canVoice")
                            ? ApiClient.b(rel, "canVoice")
                            : conv.canMessage && voiceAllowed;
                        conv.canAttach = rel.has("canAttach")
                            ? ApiClient.b(rel, "canAttach")
                            : conv.canMessage
                                && Attachments.allowed(act,
                                    attachKey);
                        conv.muted = ApiClient.b(data, "muted");
                        if (conv.attachBtn != null) {
                            conv.attachBtn.setVisibility(
                                conv.canAttach
                                    ? View.VISIBLE : View.GONE);
                        }
                        if (!conv.canVoice
                                && conv.voice != null) {
                            conv.voice.setBlocked(true);
                        }
                        if (conv.voiceSoonLine != null) {
                            conv.voiceSoonLine.setVisibility(
                                conv.canMessage
                                    ? View.VISIBLE : View.GONE);
                        }
                        refreshBtn[0].run();
                        if (!conv.canMessage) {
                            notice.setText(
                                notFriendsText(conv, title));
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
                        java.util.List<View> pendingItems =
                            Attachments.renderPending(act,
                                screen, notice, null,
                                new String[]{
                                    "/api/personal/conversations/"
                                        + ApiClient.enc(otherId)
                                        + "/messages",
                                    "/api/personal/conversations/"
                                        + ApiClient.enc(otherId)
                                        + "/attach",
                                    "/api/personal/conversations/"
                                        + ApiClient.enc(otherId)
                                        + "/voice"},
                                new Attachments.PendingSent() {
                                    public void onSent(
                                            JSONObject message) {
                                        if (message != null
                                                && message.length()
                                                    > 0) {
                                            appendMessages(act,
                                                screen, conv,
                                                otherId, title,
                                                notice,
                                                single(message),
                                                false);
                                        }
                                    }
                                });
                        conv.hasOlder = ApiClient.b(data,
                            "hasOlder");
                        olderBtn[0].setVisibility(conv.hasOlder
                            ? View.VISIBLE : View.GONE);
                        if (conv.messageViews.isEmpty()
                                && pendingItems.isEmpty()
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
                        // Opening this chat marked it read on
                        // the server; clear the inbox row and
                        // the Home/Chat counts immediately too.
                        noteConversationRead(otherId);
                        PublicScreens.notePersonalChatRead(
                            unreadCount);
                        if (unreadCount > 0) {
                            screen.announce(unreadCount
                                + (unreadCount == 1
                                    ? " unread message from "
                                    : " unread messages from ")
                                + title + ".");
                        }
                        View focusTarget = null;
                        if (!conv.focusMessageId.isEmpty()) {
                            for (View v : conv.messageViews) {
                                if (conv.focusMessageId.equals(
                                        v.getTag())) {
                                    focusTarget = v;
                                    break;
                                }
                            }
                            if (focusTarget != null) {
                                screen.announce(
                                    "Matching message.");
                            }
                        }
                        // Server-named first unread wins when
                        // it is in the loaded page.
                        String firstUnreadId = ApiClient.s(data,
                            "firstUnreadId");
                        if (focusTarget == null
                                && !firstUnreadId.isEmpty()) {
                            for (View v : conv.messageViews) {
                                if (firstUnreadId.equals(
                                        v.getTag())) {
                                    focusTarget = v;
                                    break;
                                }
                            }
                        }
                        if (focusTarget != null) {
                            PublicScreens.focusChatTarget(act,
                                screen, PublicScreens
                                    .firstMessageStop(focusTarget));
                        } else if (firstUnread != null) {
                            PublicScreens.focusChatTarget(act,
                                screen, PublicScreens
                                    .firstMessageStop(firstUnread));
                        } else if (unreadCount > 0
                                && !conv.messageViews.isEmpty()) {
                            // Unread messages are older than
                            // the loaded page: land on the
                            // first loaded message, never the
                            // edit box or the chat start.
                            PublicScreens.focusChatTarget(act,
                                screen, PublicScreens
                                    .firstMessageStop(
                                        conv.messageViews.get(0)));
                        } else {
                            // No unread: end of chat, last
                            // message above the edit box,
                            // focus in the edit box (or on
                            // the last message when writing
                            // is not open here).
                            act.scrollToBottom();
                            if (compose.isEnabled()) {
                                PublicScreens.focusChatTarget(
                                    act, screen, compose);
                            } else if (!conv.messageViews
                                    .isEmpty()) {
                                PublicScreens.focusChatTarget(
                                    act, screen, PublicScreens
                                        .firstMessageStop(
                                            conv.messageViews.get(
                                                conv.messageViews
                                                    .size() - 1)));
                            } else {
                                PublicScreens.focusChatTarget(
                                    act, screen, compose);
                            }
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
                        // Read in the open chat; keep the
                        // inbox/Home clear markers fresh.
                        noteConversationRead(otherId);
                        PublicScreens.notePersonalChatRead(0);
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
                // Backing out: unread stays cleared on the
                // inbox row and Home/Chat labels at once.
                noteConversationRead(otherId);
                PublicScreens.notePersonalChatRead(0);
            }
        };
        screen.onResume = new Runnable() {
            public void run() {
                conv.stopped = false;
                Attachments.flushPending(act);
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

    private static String notFriendsText(Conv conv,
            String name) {
        if ("blocked_by_me".equals(conv.state)) {
            return "You have blocked " + name + ". Unblock "
                + "them from their profile to message again. "
                + "Old messages stay here.";
        }
        if ("unavailable".equals(conv.state)) {
            return name + " is not receiving personal "
                + "messages from you. Old messages stay here.";
        }
        return "Personal messages between ordinary members "
            + "are coming soon, so new messages to " + name
            + " cannot be sent yet. Messaging the Owner by "
            + "text is open. Old messages stay here.";
    }

    private static JSONArray single(JSONObject msg) {
        JSONArray a = new JSONArray();
        a.put(msg);
        return a;
    }

    /**
     * Immediate optimistic send through the shared FIFO
     * queue (owner order 2026-12-25): the message appears
     * in my chat at once, the edit box is already free,
     * and text, voice and file sends reach the server in
     * the order they were sent. Offline it is saved on
     * the phone and sends by itself, same client message
     * id on every retry; the waiting line stays until the
     * server accepts it, then the real message replaces
     * it in place.
     */
    private static void sendText(final MainActivity act,
            final Ui.Screen screen, final Conv conv,
            final String otherId, final String title,
            final TextView notice, final String text) {
        final String replyToId = conv.replyToId;
        final TextView pending = Ui.lineText(act,
            "You, sending: " + text);
        pending.setContentDescription(
            "Your message, sending: " + text);
        screen.insertAt(screen.root.indexOfChild(notice),
            pending);
        act.scrollToBottom();
        if (conv.emptyView != null) {
            screen.remove(conv.emptyView);
            conv.emptyView = null;
        }
        screen.announce("Sending message.");
        JSONObject payload = ApiClient.body("body", text);
        if (!replyToId.isEmpty()) {
            try {
                payload.put("replyToId", replyToId);
            } catch (Exception ignored) {}
        }
        JSONObject meta = new JSONObject();
        try {
            meta.put("type", "text");
            meta.put("text", text);
            meta.put("place", "personal");
            meta.put("otherId", otherId);
        } catch (Exception ignored) {}
        Attachments.enqueueJsonSend(act,
            "/api/personal/conversations/"
                + ApiClient.enc(otherId) + "/messages",
            payload, meta,
            new Attachments.TransferListener() {
            public void onOk(JSONObject data) {
                screen.remove(pending);
                JSONObject msg = ApiClient.obj(data,
                    "message");
                if (msg.length() > 0) {
                    appendMessages(act, screen, conv,
                        otherId, title, notice,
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
                pending.setContentDescription(
                    "Your message, waiting to send: "
                        + text);
                screen.announce("No internet. Your "
                    + "message is saved and will send "
                    + "by itself when internet returns.");
            }
            public void onCancelled() {
                pending.setText("You, sending cancelled: "
                    + text);
                pending.setContentDescription(
                    "Your message, sending cancelled: "
                        + text);
                screen.announce(
                    "Message sending cancelled.");
            }
            public void onError(ApiClient.ApiException e) {
                pending.setText("You, not sent: " + text
                    + ". " + e.getMessage());
                final Button[] retry = new Button[1];
                retry[0] = Ui.makeButton(act,
                    "Retry sending message: " + text, 0,
                    new Ui.Action() {
                    public void run() {
                        screen.remove(pending);
                        screen.remove(retry[0]);
                        conv.replyToId = replyToId;
                        sendText(act, screen, conv,
                            otherId, title, notice, text);
                        conv.replyToId = "";
                    }
                });
                screen.insertAt(screen.root
                    .indexOfChild(notice), retry[0]);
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

    /** One message = one swipe stop for the message line,
     *  then its Play/Open controls (voice duration and
     *  file detail are in the label; download progress and
     *  cancel behaviour come from VoiceNote/Attachments). */
    private static LinearLayout messageBlock(
            final MainActivity act, final Ui.Screen screen,
            final Conv conv, final String otherId,
            final String title, final TextView notice,
            final JSONObject m) {
        String id = ApiClient.s(m, "id");
        final LinearLayout block = new LinearLayout(act);
        block.setOrientation(LinearLayout.VERTICAL);
        String label = messageLabel(m, title);
        TextView line = Ui.lineText(act, label);
        line.setContentDescription(label
            + ". Long press for message options.");
        block.addView(line);
        // Links each get their own clickable swipe stop
        // after the whole message, own messages included,
        // before Play/Open (owner order 2026-12-27).
        PublicScreens.addLinkStops(act, screen, block,
            ApiClient.s(m, "body") + " "
            + ApiClient.s(m, "replySnapshot"));
        if (VoiceNote.isVoice(m)) {
            VoiceNote.addMessageButtons(act, screen, block,
                label,
                "/api/personal/messages/"
                    + ApiClient.enc(id) + "/audio",
                m.optLong("audioDurationMs", 0),
                m.optLong("audioSizeBytes",
                    m.optLong("sizeBytes", 0)),
                line, label, null);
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
        return block;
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
            final String label = messageLabel(m, title);
            LinearLayout block = messageBlock(act, screen, conv,
                otherId, title, notice, m);
            TextView line = (TextView) block.getChildAt(0);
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
            final TextView notice, final Button olderBtn) {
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
                    // Same block as new messages: voice
                    // Play/progress, file Download/Open and
                    // long-press options on older messages
                    // too, not plain text.
                    LinearLayout block = messageBlock(act,
                        screen, conv, otherId, title, notice, m);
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
        List<String> labels = new ArrayList<String>();
        List<Ui.Action> actions = new ArrayList<Ui.Action>();
        labels.add("View profile");
        actions.add(new Ui.Action() { public void run() {
            openProfile(act, otherId, title, "conversation");
        }});
        labels.add(conv.muted ? "Unmute notifications"
            : "Mute notifications");
        actions.add(new Ui.Action() { public void run() {
            ApiClient.post(act,
                "/api/personal/conversations/"
                    + ApiClient.enc(otherId) + "/mute",
                ApiClient.body("muted", !conv.muted),
                new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    conv.muted = ApiClient.b(data, "muted");
                    screen.ok(ApiClient.s(data, "message"));
                }
                public void onError(ApiClient.ApiException e) {
                    screen.err(e.getMessage());
                }
            });
        }});
        labels.add("Clear chat for me");
        actions.add(new Ui.Action() { public void run() {
            clearForMe(act, screen, conv, otherId, title,
                notice, false);
        }});
        labels.add("Delete conversation for me");
        actions.add(new Ui.Action() { public void run() {
            clearForMe(act, screen, conv, otherId, title,
                notice, true);
        }});
        // No Block/Unfriend against the Owner, and no
        // Unfriend when this pair are not friends (Owner
        // exception chat without a friendship).
        if (!conv.otherIsOwner) {
            labels.add("Block " + title);
            actions.add(new Ui.Action() { public void run() {
                confirmBlock(act, screen, otherId, title,
                    new Runnable() {
                    public void run() { act.navBack(); }
                });
            }});
        }
        if ("friends".equals(conv.state)) {
            labels.add("Unfriend " + title);
            actions.add(new Ui.Action() { public void run() {
                ChatOptions.confirmDelete(act,
                    "Unfriend " + title + "?",
                    "Old messages stay, but neither of you "
                        + "can send new personal messages "
                        + "until you are friends again.",
                    "Unfriend", new Ui.Action() {
                    public void run() {
                        postAction(act, screen,
                            "/api/personal/friends/"
                                + ApiClient.enc(otherId)
                                + "/unfriend",
                            new Runnable() {
                            public void run() { act.navBack(); }
                        });
                    }
                });
            }});
        }
        ChatOptions.show(act, "More options",
            labels.toArray(new String[0]),
            actions.toArray(new Ui.Action[0]));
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
