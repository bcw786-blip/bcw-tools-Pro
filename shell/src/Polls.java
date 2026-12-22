package __PACKAGE__;

import android.text.Editable;
import android.text.TextWatcher;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Polls (owner order 2026-12-21): More options > Create poll in Public chat
 * and the Live Voice Room. Title, short description, options:
 * writing the first character in one option box adds the next
 * option box below it, as many as wanted (up to 20). A toggle
 * chooses multiple votes or only one option. In one-vote mode a
 * mistaken vote is corrected by opening the poll again and
 * tapping another option; the vote moves. All polls are also
 * listed under More options > Polls so they are not lost when
 * the chat fills up. Results speak counts and percentages.
 */
public final class Polls {
    private Polls() {}

    /** Polls feature control (owner order 2026-12-22): in
     *  the public app every poll screen follows the
     *  "public-chat-polls" state - Off or Hidden shows this
     *  plain Coming soon screen instead of the poll
     *  interior. Admin-tagged members and testers with
     *  access still open polls for testing (FeatureStates
     *  .isOn). BCW Admin poll screens are unchanged: the
     *  Admin team always reaches polls there. */
    private static Ui.Screen gatedScreen(
            final MainActivity act) {
        if (ApiClient.isAdmin() || FeatureStates.isOn(act,
                FeatureStates.PUBLIC_CHAT_POLLS)) {
            return null;
        }
        final Ui.Screen screen =
            new Ui.Screen(act, "Polls in Public chat");
        screen.line(FeatureStates.comingSoonNotice(
            "Polls in Public chat"));
        screen.placeStatus();
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }

    /** BCW poll sound for this phone (create / vote / ended),
     *  each its own final sound, no whistle. The sounds ship
     *  only in the protected pack (ProtectedSounds): no plain
     *  audio file in the APK, opened in memory, integrity
     *  checked, fully offline. The same sounds play for poll
     *  notifications on other members' phones. */
    static void playPollSound(MainActivity act, String rawName) {
        ProtectedSounds.play(act, rawName);
    }

    public static Ui.Screen createScreen(final MainActivity act,
            final String pollPath,
            final Attachments.SentListener sent) {
        Ui.Screen gated = gatedScreen(act);
        if (gated != null) return gated;
        final Ui.Screen screen = new Ui.Screen(act, "Create poll");
        screen.hint("Write the poll title, a short description "
            + "if you want, then the options. As soon as you "
            + "write in one option box, the next option box "
            + "appears below it. Write at least 2 options.");
        final EditText title = screen.field("Poll title",
            Ui.INPUT_TEXT);
        final EditText description = screen.field(
            "Poll description, optional", Ui.INPUT_MULTILINE);
        screen.subheading("Options");
        final LinearLayout optionsBox = new LinearLayout(act);
        optionsBox.setOrientation(LinearLayout.VERTICAL);
        screen.add(optionsBox);
        final java.util.List<EditText> optionFields =
            new java.util.ArrayList<EditText>();
        final boolean[] multiple = {false};
        final Button[] toggleBtn = new Button[1];

        final Runnable[] addOption = new Runnable[1];
        addOption[0] = new Runnable() {
            public void run() {
                if (optionFields.size() >= 20) return;
                final EditText field = Ui.makeField(act,
                    "Option " + (optionFields.size() + 1),
                    Ui.INPUT_TEXT);
                optionFields.add(field);
                optionsBox.addView(field,
                    Ui.matchWrapParams(act, 10));
                field.addTextChangedListener(new TextWatcher() {
                    public void beforeTextChanged(CharSequence c,
                            int a, int b, int d) {}
                    public void onTextChanged(CharSequence c,
                            int a, int b, int d) {}
                    public void afterTextChanged(Editable e) {
                        // First character in the last box adds
                        // the next option box below it.
                        if (e.length() >= 1
                                && optionFields.get(
                                    optionFields.size() - 1)
                                    == field) {
                            addOption[0].run();
                        }
                    }
                });
            }
        };
        addOption[0].run();
        addOption[0].run();

        toggleBtn[0] = screen.button(
            "Allow multiple votes: off. Only one option",
            new Ui.Action() {
                public void run() {
                    multiple[0] = !multiple[0];
                    Ui.relabel(toggleBtn[0], multiple[0]
                        ? "Allow multiple votes: on. Members can "
                            + "vote for more than one option"
                        : "Allow multiple votes: off. Only one "
                            + "option");
                    screen.announce(multiple[0]
                        ? "Multiple votes on."
                        : "Only one option. A vote can be moved "
                            + "to another option later.");
                }
            });
        screen.placeStatus();
        final Button[] createBtn = new Button[1];
        createBtn[0] = screen.button("Create poll",
            new Ui.Action() {
                public void run() {
                    String pollTitle =
                        title.getText().toString().trim();
                    if (pollTitle.isEmpty()) {
                        screen.err("Write the poll title first.");
                        title.requestFocus();
                        return;
                    }
                    JSONArray options = new JSONArray();
                    for (EditText field : optionFields) {
                        String text =
                            field.getText().toString().trim();
                        if (!text.isEmpty()) options.put(text);
                    }
                    if (options.length() < 2) {
                        screen.err("Write at least 2 options "
                            + "for the poll.");
                        return;
                    }
                    JSONObject body = new JSONObject();
                    try {
                        body.put("title", pollTitle);
                        body.put("description", description
                            .getText().toString().trim());
                        body.put("options", options);
                        body.put("multiple", multiple[0]);
                    } catch (Exception ignored) {}
                    screen.busy(createBtn[0], true);
                    ApiClient.post(act, pollPath, body,
                        new ApiClient.Callback() {
                            public void onOk(JSONObject data) {
                                screen.busy(createBtn[0], false);
                                playPollSound(act,
                                    "bcw_poll_create");
                                screen.ok("Poll created.");
                                if (sent != null) {
                                    sent.onSent(ApiClient.obj(
                                        data, "message"));
                                }
                                act.navBack();
                            }
                            public void onError(
                                    ApiClient.ApiException e) {
                                screen.busy(createBtn[0], false);
                                screen.err("Poll not created. "
                                    + e.getMessage());
                            }
                        });
                }
            });
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }

    /** More options > Polls: every poll, newest first. */
    public static Ui.Screen listScreen(final MainActivity act,
            final String listPath, final String pollBasePath) {
        Ui.Screen gated = gatedScreen(act);
        if (gated != null) return gated;
        final Ui.Screen screen = new Ui.Screen(act, "Polls");
        screen.hint("All polls here, newest first, so a poll "
            + "is not lost when the chat fills up. Tap a poll "
            + "to open it, vote and hear the results.");
        // Poll notifications, each event its own On/Off
        // (owner 2026-12-21): new poll, someone voted (who
        // voted, whose poll, in the notification shade only -
        // the name is never announced aloud in the app), and
        // poll ended. Each plays its own final BCW sound like
        // a notification bell.
        screen.subheading("Poll notifications");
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
                pollNotifLabel(label, pollNotif[idx][0]),
                new Ui.Action() {
                    public void run() {
                        pollNotif[idx][0] = !pollNotif[idx][0];
                        ApiClient.prefs(act).edit().putBoolean(
                            BcwNotifications.pollPrefKey(event),
                            pollNotif[idx][0]).apply();
                        Ui.relabel(notifBtn[idx][0],
                            pollNotifLabel(label,
                                pollNotif[idx][0]));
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
        ApiClient.get(act, "/api/push/preferences", true,
            new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    JSONObject prefs =
                        ApiClient.obj(data, "preferences");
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
                            pollNotifLabel(pollEvents[i][2],
                                pollNotif[i][0]));
                    }
                }
                public void onError(ApiClient.ApiException e) {}
            });
        final LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        screen.add(box);
        box.addView(Ui.loadingText(act));
        screen.placeStatus();
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        ApiClient.get(act, listPath, true,
            new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    if (!act.isCurrent(screen)) return;
                    box.removeAllViews();
                    JSONArray polls =
                        ApiClient.arr(data, "polls");
                    if (polls.length() == 0) {
                        box.addView(Ui.lineText(act,
                            "No polls yet. Use More options, "
                            + "Create poll, in Public chat to "
                            + "create the first poll."));
                        return;
                    }
                    for (int i = 0; i < polls.length(); i++) {
                        final JSONObject poll =
                            polls.optJSONObject(i);
                        if (poll == null) continue;
                        screen.buttonIn(box, pollLabel(poll), 0,
                            new Ui.Action() {
                                public void run() {
                                    act.navShow(
                                        new Ui.Factory() {
                                            public Ui.Screen
                                                    create() {
                                                return pollScreen(
                                                    act,
                                                    ApiClient.s(
                                                        poll, "id"),
                                                    pollBasePath);
                                            }
                                        });
                                }
                            });
                    }
                    Ui.applyTheme(box);
                }
                public void onError(ApiClient.ApiException e) {
                    if (act.isCurrent(screen)) {
                        screen.err(e.getMessage());
                    }
                }
            });
        return screen;
    }

    private static String pollNotifLabel(String label,
            boolean on) {
        return label + ": " + (on ? "on" : "off")
            + ", with its own sound. Tap to turn "
            + (on ? "off" : "on");
    }

    static String pollLabel(JSONObject poll) {
        // List line (owner 2026-12-21): name, short
        // description, status In progress / Ended.
        StringBuilder sb = new StringBuilder(
            ApiClient.b(poll, "official")
                ? "Official poll: " : "Poll: ");
        sb.append(ApiClient.s(poll, "title"));
        String description = ApiClient.s(poll, "description")
            .trim();
        if (!description.isEmpty()) {
            sb.append(". ").append(description.length() > 80
                ? description.substring(0, 80) + "..."
                : description);
        }
        sb.append(". Status: ").append(
            ApiClient.b(poll, "ended")
                || ApiClient.b(poll, "closed")
                ? "Ended" : "In progress");
        if (ApiClient.b(poll, "official")
                && ApiClient.b(poll, "pinned")) {
            sb.append(", pinned at the top");
        }
        sb.append(", by ").append(
            ApiClient.s(poll, "creatorName"));
        sb.append(", total ").append(poll.optInt("totalVoters", 0))
            .append(poll.optInt("totalVoters", 0) == 1
                ? " voter" : " voters");
        sb.append(ApiClient.b(poll, "multiple")
            ? ", multiple votes allowed"
            : ", one vote only");
        String when = ApiClient.fmtDate(
            ApiClient.s(poll, "createdAt"));
        if (!when.isEmpty()) sb.append(", ").append(when);
        return sb.toString();
    }

    /** One poll: vote, move a vote, hear results. */
    public static Ui.Screen pollScreen(final MainActivity act,
            final String pollId, final String pollBasePath) {
        Ui.Screen gated = gatedScreen(act);
        if (gated != null) return gated;
        final Ui.Screen screen = new Ui.Screen(act, "Poll");
        final LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        screen.add(box);
        box.addView(Ui.loadingText(act));
        screen.placeStatus();
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        loadPoll(act, screen, box, pollId, pollBasePath);
        return screen;
    }

    private static void loadPoll(final MainActivity act,
            final Ui.Screen screen, final LinearLayout box,
            final String pollId, final String pollBasePath) {
        ApiClient.get(act, pollBasePath + ApiClient.enc(pollId),
            true, new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    if (!act.isCurrent(screen)) return;
                    paintPoll(act, screen, box,
                        ApiClient.obj(data, "poll"), pollBasePath);
                }
                public void onError(ApiClient.ApiException e) {
                    if (act.isCurrent(screen)) {
                        screen.err(e.getMessage());
                    }
                }
            });
    }

    private static void paintPoll(final MainActivity act,
            final Ui.Screen screen, final LinearLayout box,
            final JSONObject poll, final String pollBasePath) {
        box.removeAllViews();
        final String pollId = ApiClient.s(poll, "id");
        boolean ended = ApiClient.b(poll, "ended")
            || ApiClient.b(poll, "closed");
        boolean multiple = ApiClient.b(poll, "multiple");
        // Full name and description first.
        boolean official = ApiClient.b(poll, "official");
        boolean pinned = ApiClient.b(poll, "pinned");
        box.addView(Ui.lineText(act,
            (official ? "Official poll: " : "Poll: ")
                + ApiClient.s(poll, "title")));
        String description = ApiClient.s(poll, "description");
        if (!description.isEmpty()) {
            box.addView(Ui.lineText(act, description));
        }
        String ends = ApiClient.fmtDate(
            ApiClient.s(poll, "endsAt"));
        box.addView(Ui.lineText(act,
            "Status: " + (ended ? "Ended" : "In progress")
            + ", by " + ApiClient.s(poll, "creatorName")
            + (multiple
                ? ", multiple votes allowed"
                : ", one vote only")
            + (official
                ? ". Official poll from BCW"
                    + (pinned ? ", pinned at the top" : "")
                    + (ended ? ""
                        : ". It stays open until the Owner "
                            + "ends it")
                : ended || ends.isEmpty() ? ""
                : ". This poll ends by itself on " + ends)
            + ", total " + poll.optInt("totalVoters", 0)
            + (poll.optInt("totalVoters", 0) == 1
                ? " voter" : " voters")
            + ", total " + poll.optInt("totalVotes", 0)
            + (poll.optInt("totalVotes", 0) == 1
                ? " vote" : " votes") + "."));
        final JSONArray options = ApiClient.arr(poll, "options");
        // Select your vote button, then a popup menu of options.
        if (!ended) {
            int myVotes = 0;
            StringBuilder mine = new StringBuilder();
            for (int i = 0; i < options.length(); i++) {
                JSONObject o = options.optJSONObject(i);
                if (o != null && ApiClient.b(o, "myVote")) {
                    myVotes++;
                    if (mine.length() > 0) mine.append(", ");
                    mine.append(ApiClient.s(o, "text"));
                }
            }
            String selectLabel = multiple
                ? "Select your votes"
                    + (myVotes > 0
                        ? ", total " + myVotes + " selected: "
                            + mine
                        : ", none selected yet")
                : "Select your vote"
                    + (myVotes > 0
                        ? ", your vote: " + mine
                        : ", not voted yet");
            screen.buttonIn(box, selectLabel, 0, new Ui.Action() {
                public void run() {
                    String[] labels =
                        new String[options.length()];
                    Ui.Action[] actions =
                        new Ui.Action[options.length()];
                    for (int i = 0; i < options.length(); i++) {
                        final JSONObject option =
                            options.optJSONObject(i);
                        if (option == null) continue;
                        labels[i] = ApiClient.s(option, "text")
                            + (ApiClient.b(option, "myVote")
                                ? ", your vote, selected" : "");
                        final String optionId =
                            ApiClient.s(option, "id");
                        actions[i] = new Ui.Action() {
                            public void run() {
                                vote(act, screen, box, pollId,
                                    pollBasePath, optionId);
                            }
                        };
                    }
                    ChatOptions.show(act,
                        multiple ? "Select your votes. Tap an "
                            + "option to select it, tap a "
                            + "selected option to remove it"
                            : "Select your vote",
                        labels, actions);
                }
            });
            box.addView(Ui.lineText(act, multiple
                ? "You can vote for more than one option. "
                    + "Open Select your votes again to add or "
                    + "remove votes."
                : "If you vote by mistake, open Select your "
                    + "vote again and choose another option; "
                    + "your vote will move to it."));
        }
        // Every option line by line with vote counts; tapping
        // an option lists that option's voters by name.
        box.addView(Ui.lineText(act,
            "Results. Tap an option to hear who voted for it."));
        for (int i = 0; i < options.length(); i++) {
            final JSONObject option = options.optJSONObject(i);
            if (option == null) continue;
            String label = "Option " + (i + 1) + ": "
                + ApiClient.s(option, "text")
                + ", total " + option.optInt("votes", 0)
                + (option.optInt("votes", 0) == 1
                    ? " vote" : " votes")
                + ", " + option.optInt("percent", 0) + " percent"
                + (ApiClient.b(option, "myVote")
                    ? ", your vote" : "");
            screen.buttonIn(box, label, 0, new Ui.Action() {
                public void run() {
                    JSONArray voters =
                        ApiClient.arr(option, "voters");
                    StringBuilder sb = new StringBuilder();
                    sb.append("Voters for ")
                        .append(ApiClient.s(option, "text"))
                        .append(", total ")
                        .append(voters.length())
                        .append(voters.length() == 1
                            ? " voter" : " voters");
                    if (voters.length() == 0) {
                        sb.append(". Nobody has voted for "
                            + "this option yet.");
                    } else {
                        sb.append(": ");
                        for (int v = 0; v < voters.length(); v++) {
                            if (v > 0) sb.append(", ");
                            sb.append(voters.optString(v,
                                "Member"));
                        }
                        sb.append(".");
                    }
                    screen.info(sb.toString());
                    screen.announce(sb.toString());
                }
            });
        }
        boolean ownerHere = ApiClient.isAdmin()
            && "owner".equals(
                ApiClient.pref(act, "bcw_admin_role"));
        // Official poll: only the Owner ends it (2026-12-22).
        boolean canClose = !ended && (official
            ? (ownerHere || ApiClient.b(poll, "mine"))
            : (ApiClient.b(poll, "mine")
                || ApiClient.isAdmin()
                || FeatureStates.adminTagged(act)));
        if (canClose) {
            screen.buttonIn(box, "End this poll now", 0,
                new Ui.Action() {
                    public void run() {
                        ChatOptions.confirmDelete(act,
                            "End this poll now?",
                            "Voting will end. Results will "
                                + "stay visible to everyone.",
                            "End poll", new Ui.Action() {
                                public void run() {
                                    ApiClient.post(act,
                                        pollBasePath
                                            + ApiClient.enc(pollId)
                                            + "/close",
                                        new JSONObject(),
                                        new ApiClient.Callback() {
                                            public void onOk(
                                                    JSONObject data) {
                                                playPollSound(act,
                                                    "bcw_poll_end");
                                                screen.ok(
                                                    "Poll ended.");
                                                paintPoll(act,
                                                    screen, box,
                                                    ApiClient.obj(
                                                        data,
                                                        "poll"),
                                                    pollBasePath);
                                            }
                                            public void onError(
                                                    ApiClient
                                                        .ApiException e) {
                                                screen.err(
                                                    e.getMessage());
                                            }
                                        });
                                }
                            });
                    }
                });
        }
        // Pin / unpin: Owner only, in BCW Admin, official poll.
        if (official && ownerHere) {
            screen.buttonIn(box,
                pinned ? "Unpin official poll from the top"
                    : "Pin official poll at the top", 0,
                new Ui.Action() {
                    public void run() {
                        ApiClient.post(act,
                            pollBasePath
                                + ApiClient.enc(pollId)
                                + (pinned ? "/unpin" : "/pin"),
                            new JSONObject(),
                            new ApiClient.Callback() {
                                public void onOk(
                                        JSONObject data) {
                                    screen.ok(pinned
                                        ? "Official poll "
                                            + "unpinned."
                                        : "Official poll "
                                            + "pinned at "
                                            + "the top.");
                                    paintPoll(act, screen,
                                        box, ApiClient.obj(
                                            data, "poll"),
                                        pollBasePath);
                                }
                                public void onError(
                                        ApiClient
                                            .ApiException e) {
                                    screen.err(
                                        e.getMessage());
                                }
                            });
                    }
                });
        }
        // Delete poll (owner order 2026-12-22): creator deletes
        // their own ordinary poll; in BCW Admin the Owner, or a
        // team admin with the Delete polls right, deletes
        // ordinary polls. The official poll is Owner-only.
        boolean canDelete = official ? ownerHere
            : ApiClient.isAdmin()
                ? ApiClient.can(act, "pollDelete")
                : ApiClient.b(poll, "mine");
        if (canDelete) {
            screen.buttonIn(box, "Delete this poll", 0,
                new Ui.Action() {
                    public void run() {
                        ChatOptions.confirmDelete(act,
                            "Delete this poll?",
                            "The poll, its options and "
                                + "all votes will be "
                                + "deleted permanently. "
                                + "This cannot be undone.",
                            "Delete poll", new Ui.Action() {
                                public void run() {
                                    ApiClient.post(act,
                                        pollBasePath
                                            + ApiClient.enc(
                                                pollId)
                                            + "/delete",
                                        new JSONObject(),
                                        new ApiClient
                                                .Callback() {
                                            public void onOk(
                                                    JSONObject
                                                        data) {
                                                screen.ok(
                                                    "Poll "
                                                    + "deleted.");
                                                act.navBack();
                                            }
                                            public void onError(
                                                    ApiClient
                                                        .ApiException
                                                        e) {
                                                screen.err(e
                                                    .getMessage());
                                            }
                                        });
                                }
                            });
                    }
                });
        }
        Ui.applyTheme(box);
    }

    private static void vote(final MainActivity act,
            final Ui.Screen screen, final LinearLayout box,
            final String pollId, final String pollBasePath,
            String optionId) {
        ApiClient.post(act,
            pollBasePath + ApiClient.enc(pollId) + "/vote",
            ApiClient.body("optionId", optionId),
            new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    playPollSound(act, "bcw_poll_vote");
                    screen.ok("Vote saved.");
                    paintPoll(act, screen, box,
                        ApiClient.obj(data, "poll"), pollBasePath);
                }
                public void onError(ApiClient.ApiException e) {
                    screen.err(e.getMessage());
                }
            });
    }
}
