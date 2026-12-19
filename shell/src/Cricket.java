package __PACKAGE__;

import android.os.Handler;
import android.os.Looper;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Live Blind Cricket Matches (owner order 2026-12-19).
 * Layout: live matches first at the top; below them each
 * tournament/event. Upcoming and completed matches live inside
 * their event, and completed history stays readable.
 * Standing rule: a new feature starts Off / coming soon for the
 * public. Admin-tagged admins may open it in the public app for
 * testing; the Owner turns it On in BCW Admin after testing.
 * The server enforces the same gate, so the interior never opens
 * for ordinary members while it is off.
 */
public final class Cricket {
    private Cricket() {}

    public static final String FEATURE = "live-blind-cricket";
    public static final String LABEL = "Live Blind Cricket Matches";

    // Push-triggered refresh registry: the currently showing
    // cricket screen registers itself; PushClient calls onPush.
    private static Runnable pushRefresh;
    private static String pushMatchId = "";

    public static boolean onPush(String matchId) {
        if (pushRefresh == null) return false;
        if (matchId != null && !matchId.isEmpty()
                && !pushMatchId.isEmpty()
                && !matchId.equals(pushMatchId)) return false;
        pushRefresh.run();
        return true;
    }
    private static void registerPush(String matchId, Runnable refresh) {
        pushMatchId = matchId == null ? "" : matchId;
        pushRefresh = refresh;
    }
    private static void unregisterPush(Runnable refresh) {
        if (pushRefresh == refresh) {
            pushRefresh = null;
            pushMatchId = "";
        }
    }

    // ---------- Home button ----------
    public static Button addHomeButton(final MainActivity act,
                                       final Ui.Screen screen) {
        if (FeatureStates.isHidden(act, FEATURE)) return null;
        final boolean open = FeatureStates.isOn(act, FEATURE);
        final boolean testing = open
            && !FeatureStates.rawIsOn(act, FEATURE);
        final Button btn = screen.button(open
                ? LABEL + (testing ? ", testing" : "")
                : LABEL + ", coming soon",
            new Ui.Action() {
                public void run() {
                    if (!open) {
                        screen.info(FeatureStates
                            .comingSoonNotice(LABEL));
                        return;
                    }
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() { return home(act); }
                    });
                }
            });
        if (open) refreshHomeLabel(act, screen, btn, testing);
        return btn;
    }
    static void refreshHomeLabel(final MainActivity act,
            final Ui.Screen screen, final Button btn,
            final boolean testing) {
        ApiClient.get(act, "/api/cricket", true,
            new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    if (!act.isCurrent(screen)) return;
                    int live = ApiClient.arr(data, "liveMatches").length();
                    String label = LABEL + (testing ? ", testing" : "")
                        + (live > 0 ? ", total " + live
                            + (live == 1 ? " match live now"
                                         : " matches live now") : "");
                    if (!label.equals(btn.getText().toString())) {
                        Ui.relabel(btn, label);
                    }
                }
                public void onError(ApiClient.ApiException e) {}
            });
    }

    // ---------- shared box helpers ----------
    static LinearLayout box(MainActivity act, Ui.Screen screen) {
        LinearLayout b = new LinearLayout(act);
        b.setOrientation(LinearLayout.VERTICAL);
        screen.add(b);
        return b;
    }
    static void addSub(MainActivity act, LinearLayout parent, String text) {
        TextView tv = Ui.headingText(act, text, 20);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT);
        p.topMargin = Math.round(26 * act.getResources().getDisplayMetrics().density);
        parent.addView(tv, p);
    }
    static void addLine(MainActivity act, LinearLayout parent, String text) {
        TextView tv = Ui.lineText(act, text);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT);
        p.topMargin = Math.round(10 * act.getResources().getDisplayMetrics().density);
        parent.addView(tv, p);
    }
    static Button addButton(final Ui.Screen screen, LinearLayout parent,
                            String label, Ui.Action action) {
        return screen.buttonIn(parent, label, 0, action);
    }
    static void backButton(final MainActivity act, Ui.Screen screen) {
        screen.placeStatus();
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
    }
    static String matchLabel(JSONObject m) {
        StringBuilder sb = new StringBuilder();
        sb.append(ApiClient.s(m, "teamA")).append(" versus ")
          .append(ApiClient.s(m, "teamB"));
        String event = ApiClient.s(m, "eventName");
        if (!event.isEmpty()) sb.append(", ").append(event);
        String status = ApiClient.s(m, "status");
        if ("live".equals(status) || "innings_break".equals(status)) {
            sb.append(", live");
            if (!ApiClient.s(m, "battingTeam").isEmpty()) {
                sb.append(". ").append(ApiClient.s(m, "battingTeam"))
                  .append(", total ").append(ApiClient.i(m, "runs"))
                  .append(" runs, total ")
                  .append(ApiClient.i(m, "wickets"))
                  .append(" wickets, overs ")
                  .append(ApiClient.s(m, "oversText")
                      .replace(".", " point "));
            }
            if (ApiClient.i(m, "targetRuns") > 0) {
                sb.append(". Target, total ")
                  .append(ApiClient.i(m, "targetRuns")).append(" runs");
            }
            if ("innings_break".equals(status)) {
                sb.append(". Innings break");
            }
        } else if ("completed".equals(status)) {
            sb.append(", completed. ")
              .append(ApiClient.s(m, "resultText"));
        } else if ("scheduled".equals(status)) {
            sb.append(", upcoming, ").append(ApiClient.s(m, "date"))
              .append(", ").append(ApiClient.s(m, "time"));
            if (!ApiClient.s(m, "venue").isEmpty()) {
                sb.append(", ").append(ApiClient.s(m, "venue"));
            }
            sb.append(", total ").append(ApiClient.i(m, "overs"))
              .append(" overs");
        } else {
            sb.append(", ").append(status.replace('_', ' '));
        }
        return sb.toString();
    }
    private static void matchButtons(final MainActivity act,
            final Ui.Screen screen, LinearLayout parent, JSONArray list) {
        for (int idx = 0; idx < list.length(); idx++) {
            final JSONObject m = list.optJSONObject(idx);
            if (m == null) continue;
            final String id = ApiClient.s(m, "id");
            addButton(screen, parent, matchLabel(m), new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return match(act, id);
                        }
                    });
                }
            });
        }
    }
    private static void startPolling(final MainActivity act,
            final Ui.Screen screen, final String matchId,
            final Runnable refresh, final long intervalMs) {
        final Handler handler = new Handler(Looper.getMainLooper());
        final boolean[] stopped = {false};
        final Runnable[] poll = new Runnable[1];
        poll[0] = new Runnable() {
            public void run() {
                if (stopped[0]) return;
                if (act.isCurrent(screen)) refresh.run();
                handler.postDelayed(poll[0], intervalMs);
            }
        };
        screen.onHide = new Runnable() {
            public void run() {
                stopped[0] = true;
                handler.removeCallbacks(poll[0]);
                unregisterPush(refresh);
            }
        };
        screen.onResume = new Runnable() {
            public void run() {
                stopped[0] = false;
                registerPush(matchId, refresh);
                handler.removeCallbacks(poll[0]);
                handler.postDelayed(poll[0], intervalMs);
                refresh.run();
            }
        };
        registerPush(matchId, refresh);
        handler.postDelayed(poll[0], intervalMs);
    }

    // ---------- cricket home: live first, events below ----------
    public static Ui.Screen home(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, LABEL);
        final LinearLayout body = box(act, screen);
        body.addView(Ui.loadingText(act));
        final String[] signature = {""};
        final Runnable refresh = new Runnable() {
            public void run() {
                ApiClient.get(act, "/api/cricket", true,
                    new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            if (!act.isCurrent(screen)) return;
                            String sig = data.toString();
                            if (sig.equals(signature[0])) return;
                            signature[0] = sig;
                            paintHome(act, screen, body, data);
                        }
                        public void onError(ApiClient.ApiException e) {
                            if (!act.isCurrent(screen)) return;
                            if (signature[0].isEmpty()) {
                                body.removeAllViews();
                                addLine(act, body,
                                    "Live Blind Cricket Matches could "
                                    + "not load. " + e.getMessage());
                            }
                        }
                    });
            }
        };
        backButton(act, screen);
        startPolling(act, screen, "", refresh, 15000);
        refresh.run();
        return screen;
    }
    private static void paintHome(final MainActivity act,
            final Ui.Screen screen, LinearLayout body, JSONObject data) {
        body.removeAllViews();
        JSONArray live = ApiClient.arr(data, "liveMatches");
        addSub(act, body, "Live matches");
        if (live.length() == 0) {
            addLine(act, body, "No match is live now.");
        } else {
            matchButtons(act, screen, body, live);
        }
        JSONArray scorer = ApiClient.arr(data, "scorerMatches");
        if (scorer.length() > 0) {
            addSub(act, body, "Matches you score");
            matchButtons(act, screen, body, scorer);
        }
        addSub(act, body, "Tournaments and events");
        JSONArray events = ApiClient.arr(data, "events");
        if (events.length() == 0) {
            addLine(act, body, "No tournament or event yet.");
        }
        for (int idx = 0; idx < events.length(); idx++) {
            final JSONObject e = events.optJSONObject(idx);
            if (e == null) continue;
            final String id = ApiClient.s(e, "id");
            String label = ApiClient.s(e, "name")
                + ", total " + ApiClient.i(e, "matchCount") + " matches"
                + (ApiClient.i(e, "liveCount") > 0
                    ? ", total " + ApiClient.i(e, "liveCount") + " live" : "")
                + ", total " + ApiClient.i(e, "upcomingCount")
                + " upcoming, total " + ApiClient.i(e, "completedCount")
                + " completed";
            addButton(screen, body, label, new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return event(act, id);
                        }
                    });
                }
            });
        }
        addSub(act, body, "Request a match event");
        addLine(act, body, "Organisers can request a tournament, "
            + "series or match event. The Owner verifies by call "
            + "before approval.");
        addButton(screen, body, "Request a tournament or series",
            new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return requestForm(act);
                        }
                    });
                }
            });
        JSONArray mine = ApiClient.arr(data, "myRequests");
        if (mine.length() > 0) {
            addSub(act, body, "My requests");
            for (int idx = 0; idx < mine.length(); idx++) {
                JSONObject r = mine.optJSONObject(idx);
                if (r == null) continue;
                String line = ApiClient.s(r, "eventName") + ", "
                    + ApiClient.s(r, "status").replace('_', ' ');
                if (!ApiClient.s(r, "rejectionReason").isEmpty()) {
                    line += ". " + ApiClient.s(r, "rejectionReason");
                }
                addLine(act, body, line);
            }
        }
    }

    // ---------- event detail ----------
    public static Ui.Screen event(final MainActivity act,
                                  final String eventId) {
        final Ui.Screen screen = new Ui.Screen(act, "Tournament or event");
        final LinearLayout body = box(act, screen);
        body.addView(Ui.loadingText(act));
        final String[] signature = {""};
        final Runnable refresh = new Runnable() {
            public void run() {
                ApiClient.get(act, "/api/cricket/events/"
                    + ApiClient.enc(eventId), true,
                    new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            if (!act.isCurrent(screen)) return;
                            String sig = data.toString();
                            if (sig.equals(signature[0])) return;
                            signature[0] = sig;
                            paintEvent(act, screen, body, data);
                        }
                        public void onError(ApiClient.ApiException e) {
                            if (act.isCurrent(screen)
                                    && signature[0].isEmpty()) {
                                body.removeAllViews();
                                addLine(act, body, "This event could "
                                    + "not load. " + e.getMessage());
                            }
                        }
                    });
            }
        };
        backButton(act, screen);
        startPolling(act, screen, "", refresh, 15000);
        refresh.run();
        return screen;
    }
    private static void paintEvent(final MainActivity act,
            final Ui.Screen screen, LinearLayout body, JSONObject data) {
        body.removeAllViews();
        JSONObject e = ApiClient.obj(data, "event");
        addSub(act, body, ApiClient.s(e, "name"));
        if (!ApiClient.s(e, "description").isEmpty()) {
            addLine(act, body, ApiClient.s(e, "description"));
        }
        JSONArray live = ApiClient.arr(data, "liveMatches");
        addSub(act, body, "Live matches");
        if (live.length() == 0) addLine(act, body, "No match is live now.");
        else matchButtons(act, screen, body, live);
        JSONArray upcoming = ApiClient.arr(data, "upcomingMatches");
        addSub(act, body, "Upcoming matches");
        if (upcoming.length() == 0) {
            addLine(act, body, "No upcoming match.");
        } else matchButtons(act, screen, body, upcoming);
        JSONArray completed = ApiClient.arr(data, "completedMatches");
        addSub(act, body, "Completed matches");
        if (completed.length() == 0) {
            addLine(act, body, "No completed match yet.");
        } else matchButtons(act, screen, body, completed);
        addSub(act, body, "Teams and points");
        JSONArray teams = ApiClient.arr(data, "teams");
        for (int idx = 0; idx < teams.length(); idx++) {
            JSONObject t = teams.optJSONObject(idx);
            if (t == null) continue;
            addLine(act, body, ApiClient.s(t, "name") + ", total "
                + ApiClient.i(t, "points") + " points");
            JSONArray players = ApiClient.arr(t, "players");
            StringBuilder names = new StringBuilder();
            for (int p = 0; p < players.length(); p++) {
                JSONObject player = players.optJSONObject(p);
                if (player == null) continue;
                if (names.length() > 0) names.append(", ");
                names.append(ApiClient.s(player, "name"));
                if (!ApiClient.s(player, "category").isEmpty()) {
                    names.append(" ").append(ApiClient.s(player, "category"));
                }
            }
            if (names.length() > 0) {
                addLine(act, body, "Players: " + names.toString());
            }
        }
    }

    // ---------- match detail / history ----------
    public static Ui.Screen match(final MainActivity act,
                                  final String matchId) {
        final Ui.Screen screen = new Ui.Screen(act, "Cricket match");
        final LinearLayout body = box(act, screen);
        body.addView(Ui.loadingText(act));
        final String[] signature = {""};
        final int[] lastSeq = {-1};
        final Runnable refresh = new Runnable() {
            public void run() {
                ApiClient.get(act, "/api/cricket/matches/"
                    + ApiClient.enc(matchId), true,
                    new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            if (!act.isCurrent(screen)) return;
                            JSONArray balls = ApiClient.arr(data, "balls");
                            int seq = balls.length() > 0
                                ? ApiClient.i(balls.optJSONObject(0), "seq")
                                : 0;
                            String sig = ApiClient.i(
                                ApiClient.obj(data, "match"), "version")
                                + ":" + seq + ":"
                                + ApiClient.b(data, "following");
                            if (sig.equals(signature[0])) return;
                            boolean first = signature[0].isEmpty();
                            signature[0] = sig;
                            paintMatch(act, screen, body, data);
                            if (!first && seq > lastSeq[0]
                                    && balls.length() > 0) {
                                JSONObject latest = balls.optJSONObject(0);
                                String status = ApiClient.s(
                                    ApiClient.obj(data, "match"), "status");
                                if (ApiClient.b(latest, "isWicket")
                                        || ApiClient.i(latest,
                                            "runsOffBat") == 6
                                        || "completed".equals(status)) {
                                    screen.announce(ApiClient.s(
                                        latest, "commentary"));
                                }
                            }
                            lastSeq[0] = seq;
                        }
                        public void onError(ApiClient.ApiException e) {
                            if (act.isCurrent(screen)
                                    && signature[0].isEmpty()) {
                                body.removeAllViews();
                                addLine(act, body, "This match could "
                                    + "not load. " + e.getMessage());
                            }
                        }
                    });
            }
        };
        backButton(act, screen);
        startPolling(act, screen, matchId, refresh, 10000);
        refresh.run();
        return screen;
    }
    private static void paintMatch(final MainActivity act,
            final Ui.Screen screen, final LinearLayout body,
            final JSONObject data) {
        body.removeAllViews();
        final JSONObject m = ApiClient.obj(data, "match");
        final String matchId = ApiClient.s(m, "id");
        final String status = ApiClient.s(m, "status");
        addSub(act, body, ApiClient.s(m, "teamA") + " versus "
            + ApiClient.s(m, "teamB"));
        addLine(act, body, matchLabel(m));
        if (!ApiClient.s(m, "venue").isEmpty()) {
            addLine(act, body, "Venue: " + ApiClient.s(m, "venue"));
        }
        addLine(act, body, "Date and time: " + ApiClient.s(m, "date")
            + ", " + ApiClient.s(m, "time") + ", total "
            + ApiClient.i(m, "overs") + " overs");
        final boolean following = ApiClient.b(data, "following");
        addButton(screen, body, following
                ? "Live updates on. Tap to turn off"
                : "Get live updates for this match",
            new Ui.Action() {
                public void run() {
                    ApiClient.post(act, "/api/cricket/matches/"
                        + ApiClient.enc(matchId) + "/follow",
                        ApiClient.body("following", !following),
                        new ApiClient.Callback() {
                            public void onOk(JSONObject out) {
                                if (!act.isCurrent(screen)) return;
                                screen.ok(ApiClient.s(out, "message"));
                                act.replaceCurrent(match(act, matchId));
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
        JSONArray innings = ApiClient.arr(data, "innings");
        for (int idx = 0; idx < innings.length(); idx++) {
            JSONObject inn = innings.optJSONObject(idx);
            if (inn == null) continue;
            addSub(act, body, "Innings " + ApiClient.i(inn, "number")
                + ", " + ApiClient.s(inn, "battingTeam"));
            addLine(act, body, ApiClient.s(inn, "battingTeam")
                + ", total " + ApiClient.i(inn, "runs") + " runs, total "
                + ApiClient.i(inn, "wickets") + " wickets, overs "
                + ApiClient.s(inn, "oversText").replace(".", " point "));
            if (ApiClient.i(inn, "targetRuns") > 0) {
                int need = ApiClient.i(inn, "targetRuns")
                    - ApiClient.i(inn, "runs");
                addLine(act, body, "Target, total "
                    + ApiClient.i(inn, "targetRuns") + " runs"
                    + (need > 0 && !ApiClient.b(inn, "completed")
                        ? ". Need total " + need + " runs" : ""));
            }
            if (!ApiClient.b(inn, "completed")
                    && ("live".equals(status)
                        || "innings_break".equals(status))) {
                addLine(act, body, "Batting: "
                    + ApiClient.s(inn, "strikerName") + " and "
                    + ApiClient.s(inn, "nonStrikerName"));
                addLine(act, body, "Bowling: "
                    + ApiClient.s(inn, "bowlerName"));
            }
        }
        JSONArray batting = ApiClient.arr(data, "battingCard");
        if (batting.length() > 0) {
            addSub(act, body, "Batting");
            for (int idx = 0; idx < batting.length(); idx++) {
                JSONObject p = batting.optJSONObject(idx);
                if (p == null) continue;
                addLine(act, body, ApiClient.s(p, "name") + ", total "
                    + ApiClient.i(p, "runs") + " runs, total "
                    + ApiClient.i(p, "balls") + " balls, total "
                    + ApiClient.i(p, "fours") + " fours, total "
                    + ApiClient.i(p, "sixes") + " sixes"
                    + (ApiClient.s(p, "dismissal").isEmpty()
                        ? ", not out"
                        : ", " + ApiClient.s(p, "dismissal")));
            }
        }
        JSONArray bowling = ApiClient.arr(data, "bowlingCard");
        if (bowling.length() > 0) {
            addSub(act, body, "Bowling");
            for (int idx = 0; idx < bowling.length(); idx++) {
                JSONObject p = bowling.optJSONObject(idx);
                if (p == null) continue;
                addLine(act, body, ApiClient.s(p, "name") + ", overs "
                    + ApiClient.s(p, "oversText").replace(".", " point ")
                    + ", total " + ApiClient.i(p, "runsConceded")
                    + " runs given, total " + ApiClient.i(p, "wickets")
                    + " wickets");
            }
        }
        JSONArray balls = ApiClient.arr(data, "balls");
        addSub(act, body, "Ball by ball commentary");
        if (balls.length() == 0) {
            addLine(act, body, "No ball recorded yet.");
        }
        for (int idx = 0; idx < balls.length(); idx++) {
            JSONObject b = balls.optJSONObject(idx);
            if (b == null) continue;
            String line = ApiClient.s(b, "commentary");
            if (!ApiClient.s(b, "customCommentary").isEmpty()) {
                line += " " + ApiClient.s(b, "customCommentary");
            }
            addLine(act, body, line);
        }
        if (ApiClient.b(data, "isScorer")) {
            addSub(act, body, "Event manager and scorer");
            if ("scheduled".equals(status)) {
                addButton(screen, body, "Start match, toss and players",
                    new Ui.Action() {
                        public void run() {
                            act.navShow(new Ui.Factory() {
                                public Ui.Screen create() {
                                    return setup(act, data, false);
                                }
                            });
                        }
                    });
            } else if ("innings_break".equals(status)) {
                addButton(screen, body, "Start second innings",
                    new Ui.Action() {
                        public void run() {
                            act.navShow(new Ui.Factory() {
                                public Ui.Screen create() {
                                    return setup(act, data, true);
                                }
                            });
                        }
                    });
            } else if ("live".equals(status)) {
                addButton(screen, body, "Add next ball", new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return ballForm(act, data);
                            }
                        });
                    }
                });
            }
            if ("live".equals(status) || "innings_break".equals(status)
                    || "completed".equals(status)) {
                final boolean[] confirmUndo = {false};
                final Button[] undoBtn = new Button[1];
                undoBtn[0] = addButton(screen, body, "Undo last ball",
                    new Ui.Action() {
                        public void run() {
                            if (!confirmUndo[0]) {
                                confirmUndo[0] = true;
                                Ui.relabel(undoBtn[0],
                                    "Tap again to confirm undo last ball");
                                return;
                            }
                            JSONObject current = currentInnings(data);
                            ApiClient.post(act, "/api/cricket/matches/"
                                + ApiClient.enc(matchId) + "/undo-ball",
                                ApiClient.body("inningsId",
                                    ApiClient.s(current, "id")),
                                new ApiClient.Callback() {
                                    public void onOk(JSONObject out) {
                                        act.replaceCurrent(
                                            match(act, matchId));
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
            }
            if (!"completed".equals(status)
                    && !"cancelled".equals(status)
                    && !"abandoned".equals(status)) {
                final boolean[] confirmAbandon = {false};
                final Button[] abandonBtn = new Button[1];
                abandonBtn[0] = addButton(screen, body, "Abandon match",
                    new Ui.Action() {
                        public void run() {
                            if (!confirmAbandon[0]) {
                                confirmAbandon[0] = true;
                                Ui.relabel(abandonBtn[0],
                                    "Tap again to confirm abandon match");
                                return;
                            }
                            ApiClient.post(act, "/api/cricket/matches/"
                                + ApiClient.enc(matchId) + "/control",
                                ApiClient.body("action", "abandon"),
                                new ApiClient.Callback() {
                                    public void onOk(JSONObject out) {
                                        act.replaceCurrent(
                                            match(act, matchId));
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
            }
        }
        addButton(screen, body, "Refresh now", new Ui.Action() {
            public void run() {
                act.replaceCurrent(match(act, matchId));
            }
        });
    }
    static JSONObject currentInnings(JSONObject data) {
        JSONArray innings = ApiClient.arr(data, "innings");
        JSONObject last = new JSONObject();
        for (int idx = 0; idx < innings.length(); idx++) {
            JSONObject inn = innings.optJSONObject(idx);
            if (inn != null) last = inn;
        }
        return last;
    }
    static List<JSONObject> playersOfTeam(JSONObject data, String teamId) {
        List<JSONObject> out = new ArrayList<JSONObject>();
        JSONArray players = ApiClient.arr(data, "players");
        for (int idx = 0; idx < players.length(); idx++) {
            JSONObject p = players.optJSONObject(idx);
            if (p != null && teamId.equals(ApiClient.s(p, "teamId"))) {
                out.add(p);
            }
        }
        return out;
    }

    /** Tap-to-change selector: one swipe, state in the label. */
    static final class Selector {
        final String label;
        final List<String> ids = new ArrayList<String>();
        final List<String> names = new ArrayList<String>();
        int index;
        Button button;
        Selector(String label) { this.label = label; }
        Selector add(String id, String name) {
            ids.add(id); names.add(name); return this;
        }
        String id() { return ids.isEmpty() ? "" : ids.get(index); }
        String name() { return names.isEmpty() ? "None" : names.get(index); }
        void attach(Ui.Screen screen) {
            button = screen.button(text(), new Ui.Action() {
                public void run() {
                    if (!ids.isEmpty()) {
                        index = (index + 1) % ids.size();
                    }
                    Ui.relabel(button, text());
                }
            });
        }
        String text() {
            return label + ": " + name() + ". Tap to change";
        }
    }
    private static Selector playerSelector(String label,
            List<JSONObject> players) {
        Selector s = new Selector(label);
        for (JSONObject p : players) {
            String name = ApiClient.s(p, "name");
            if (!ApiClient.s(p, "category").isEmpty()) {
                name += " " + ApiClient.s(p, "category");
            }
            s.add(ApiClient.s(p, "id"), name);
        }
        return s;
    }

    // ---------- scorer setup / second innings ----------
    public static Ui.Screen setup(final MainActivity act,
            final JSONObject data, final boolean second) {
        final JSONObject m = ApiClient.obj(data, "match");
        final String matchId = ApiClient.s(m, "id");
        final Ui.Screen screen = new Ui.Screen(act,
            second ? "Start second innings" : "Start match");
        screen.hint("Tap each choice to change it. Then save.");
        final Selector toss = new Selector("Toss winner");
        final Selector batting = new Selector("Batting first");
        toss.add(ApiClient.s(m, "teamAId"), ApiClient.s(m, "teamA"));
        toss.add(ApiClient.s(m, "teamBId"), ApiClient.s(m, "teamB"));
        batting.add(ApiClient.s(m, "teamAId"), ApiClient.s(m, "teamA"));
        batting.add(ApiClient.s(m, "teamBId"), ApiClient.s(m, "teamB"));
        if (!second) {
            toss.attach(screen);
            batting.attach(screen);
        }
        // Batting/bowling teams: for second innings they are fixed
        // by the first innings; for the first, the batting selector
        // decides, so player lists contain both teams and the
        // server checks the final choice.
        String battingTeamId;
        String bowlingTeamId;
        if (second) {
            JSONObject first = currentInnings(data);
            battingTeamId = ApiClient.s(first, "bowlingTeamId");
            bowlingTeamId = ApiClient.s(first, "battingTeamId");
            screen.line("Batting: " + ApiClient.s(first, "bowlingTeam"));
            screen.line("Target, total "
                + (ApiClient.i(first, "runs") + 1) + " runs");
        } else {
            battingTeamId = null;
            bowlingTeamId = null;
        }
        List<JSONObject> battingPlayers = second
            ? playersOfTeam(data, battingTeamId)
            : allPlayers(data);
        List<JSONObject> bowlingPlayers = second
            ? playersOfTeam(data, bowlingTeamId)
            : allPlayers(data);
        final Selector striker = playerSelector("Striker", battingPlayers);
        final Selector nonStriker =
            playerSelector("Non-striker", battingPlayers);
        if (nonStriker.ids.size() > 1) nonStriker.index = 1;
        final Selector bowler = playerSelector("Bowler", bowlingPlayers);
        striker.attach(screen);
        nonStriker.attach(screen);
        bowler.attach(screen);
        final List<CheckBox> playingBoxes = new ArrayList<CheckBox>();
        final List<String> playingIds = new ArrayList<String>();
        if (!second) {
            screen.subheading("Playing players");
            screen.hint("All squad players are selected. Uncheck "
                + "anyone who is not playing.");
            for (JSONObject p : allPlayers(data)) {
                String team = ApiClient.s(p, "teamId")
                    .equals(ApiClient.s(m, "teamAId"))
                    ? ApiClient.s(m, "teamA") : ApiClient.s(m, "teamB");
                playingBoxes.add(screen.check(
                    ApiClient.s(p, "name") + ", " + team, true));
                playingIds.add(ApiClient.s(p, "id"));
            }
        }
        final Button[] save = new Button[1];
        save[0] = screen.button(second
                ? "Start second innings" : "Start match",
            new Ui.Action() {
                public void run() {
                    JSONObject body = ApiClient.body(
                        "strikerId", striker.id(),
                        "nonStrikerId", nonStriker.id(),
                        "bowlerId", bowler.id());
                    String path;
                    try {
                        if (second) {
                            path = "/api/cricket/matches/"
                                + ApiClient.enc(matchId)
                                + "/second-innings";
                        } else {
                            body.put("tossWinnerTeamId", toss.id());
                            body.put("battingFirstTeamId", batting.id());
                            JSONArray playing = new JSONArray();
                            for (int idx = 0;
                                    idx < playingBoxes.size(); idx++) {
                                if (playingBoxes.get(idx).isChecked()) {
                                    playing.put(playingIds.get(idx));
                                }
                            }
                            body.put("playingPlayerIds", playing);
                            path = "/api/cricket/matches/"
                                + ApiClient.enc(matchId) + "/setup";
                        }
                    } catch (Exception e) {
                        screen.err("Could not prepare the match.");
                        return;
                    }
                    screen.busy(save[0], true);
                    ApiClient.post(act, path, body,
                        new ApiClient.Callback() {
                            public void onOk(JSONObject out) {
                                act.replaceCurrent(match(act, matchId));
                            }
                            public void onError(
                                    ApiClient.ApiException e) {
                                if (!act.isCurrent(screen)) return;
                                screen.busy(save[0], false);
                                screen.err(e.getMessage());
                            }
                        });
                }
            });
        backButton(act, screen);
        return screen;
    }
    static List<JSONObject> allPlayers(JSONObject data) {
        List<JSONObject> out = new ArrayList<JSONObject>();
        JSONArray players = ApiClient.arr(data, "players");
        for (int idx = 0; idx < players.length(); idx++) {
            JSONObject p = players.optJSONObject(idx);
            if (p != null) out.add(p);
        }
        return out;
    }

    // ---------- scorer: add ball ----------
    public static Ui.Screen ballForm(final MainActivity act,
                                     final JSONObject data) {
        final JSONObject m = ApiClient.obj(data, "match");
        final String matchId = ApiClient.s(m, "id");
        final JSONObject inn = currentInnings(data);
        final Ui.Screen screen = new Ui.Screen(act, "Add next ball");
        screen.line(matchLabel(m));
        screen.line("Batting: " + ApiClient.s(inn, "strikerName")
            + " and " + ApiClient.s(inn, "nonStrikerName")
            + ". Bowling: " + ApiClient.s(inn, "bowlerName"));
        screen.hint("Tap each choice to change it. Commentary is "
            + "made in English automatically.");
        final Selector runs = new Selector("Runs off bat");
        for (int r = 0; r <= 6; r++) runs.add(String.valueOf(r),
            String.valueOf(r));
        runs.attach(screen);
        final Selector extraType = new Selector("Extra type");
        for (String t : new String[]{"None", "Wide", "No Ball",
                "Bye", "Leg Bye"}) extraType.add(t, t);
        extraType.attach(screen);
        final EditText extras = screen.field("Extra runs",
            Ui.INPUT_NUMBER,
            "For wide or no ball leave 1. For bye or leg bye "
            + "write the runs. Otherwise write 0.");
        extras.setText("0");
        final CheckBox wicket = screen.check("Wicket on this ball", false);
        final Selector wicketType = new Selector("Wicket type");
        for (String t : new String[]{"Bowled", "Caught", "LBW",
                "Run Out", "Stumped", "Hit Wicket", "Retired Hurt",
                "Retired Out"}) wicketType.add(t, t);
        wicketType.attach(screen);
        List<JSONObject> battingPlayers =
            playersOfTeam(data, ApiClient.s(inn, "battingTeamId"));
        List<JSONObject> bowlingPlayers =
            playersOfTeam(data, ApiClient.s(inn, "bowlingTeamId"));
        final Selector outPlayer = new Selector("Batter out");
        outPlayer.add(ApiClient.s(inn, "strikerId"),
            ApiClient.s(inn, "strikerName"));
        outPlayer.add(ApiClient.s(inn, "nonStrikerId"),
            ApiClient.s(inn, "nonStrikerName"));
        outPlayer.attach(screen);
        final Selector nextBatter =
            playerSelector("Next batter", battingPlayers);
        nextBatter.attach(screen);
        final Selector nextBowler =
            playerSelector("Next bowler, if over ends", bowlingPlayers);
        nextBowler.attach(screen);
        final EditText custom = screen.field("Extra commentary, optional",
            Ui.INPUT_MULTILINE);
        final String[] clientBallId = {UUID.randomUUID().toString()};
        final Button[] save = new Button[1];
        save[0] = screen.button("Save ball", new Ui.Action() {
            public void run() {
                int extraRuns;
                try {
                    extraRuns = Integer.parseInt(
                        extras.getText().toString().trim());
                } catch (Exception e) {
                    screen.err("Write extra runs as a number.");
                    return;
                }
                JSONObject body = ApiClient.body(
                    "clientBallId", clientBallId[0],
                    "inningsId", ApiClient.s(inn, "id"),
                    "runsOffBat", Integer.parseInt(runs.id()),
                    "extras", extraRuns,
                    "extraType", extraType.id(),
                    "isWicket", wicket.isChecked(),
                    "wicketType", wicketType.id(),
                    "outPlayerId", outPlayer.id(),
                    "nextBatterId", nextBatter.id(),
                    "nextBowlerId", nextBowler.id(),
                    "customCommentary",
                        custom.getText().toString().trim());
                screen.busy(save[0], true);
                ApiClient.post(act, "/api/cricket/matches/"
                    + ApiClient.enc(matchId) + "/balls", body,
                    new ApiClient.Callback() {
                        public void onOk(JSONObject out) {
                            act.replaceCurrent(match(act, matchId));
                        }
                        public void onError(ApiClient.ApiException e) {
                            if (!act.isCurrent(screen)) return;
                            screen.busy(save[0], false);
                            screen.err(e.getMessage());
                        }
                    });
            }
        });
        backButton(act, screen);
        return screen;
    }

    // ---------- request form ----------
    public static Ui.Screen requestForm(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act,
            "Request a tournament or series");
        screen.hint("The Owner will call to verify the real match "
            + "or series and the responsible person before approval. "
            + "Your contact number is shown to the Owner only.");
        final EditText name = screen.field("Event or series name",
            Ui.INPUT_TEXT);
        final EditText description = screen.field("Description",
            Ui.INPUT_MULTILINE,
            "Place, organiser, category and any other detail.");
        final EditText phone = screen.field(
            "Contact number with country code", Ui.INPUT_PHONE,
            "Example: +923001234567");
        final EditText scorerEmail = screen.field(
            "Event managers and scorers BCW account emails",
            Ui.INPUT_MULTILINE,
            "Write one approved BCW member email on each line. "
            + "You can appoint several managers or scorers; any "
            + "appointed person can manage and score the matches.");
        final EditText teams = screen.field("Teams and players",
            Ui.INPUT_MULTILINE,
            "Write team name on first line. Then one player on each "
            + "line. Player category B1, B2 or B3 can be written "
            + "after a comma. Leave one blank line before next team.");
        final EditText matches = screen.field("Matches",
            Ui.INPUT_MULTILINE,
            "One match on each line in this order: date, time, "
            + "team one, team two, overs, venue. Separate each part "
            + "with this sign |. Example: 2026-12-25 | 10:00 | "
            + "Lahore | Karachi | 20 | Main ground");
        final Button[] save = new Button[1];
        save[0] = screen.button("Send request",
            new Ui.Action() {
                public void run() {
                    JSONObject body;
                    try {
                        body = ApiClient.body(
                            "eventName", name.getText().toString().trim(),
                            "description",
                                description.getText().toString().trim(),
                            "contactPhone",
                                phone.getText().toString().trim(),
                            "managerEmails",
                                scorerEmail.getText().toString().trim(),
                            "teams", parseTeams(
                                teams.getText().toString()),
                            "matches", parseMatches(
                                matches.getText().toString()));
                    } catch (IllegalArgumentException e) {
                        screen.err(e.getMessage());
                        return;
                    }
                    screen.busy(save[0], true);
                    ApiClient.post(act, "/api/cricket/requests", body,
                        new ApiClient.Callback() {
                            public void onOk(JSONObject out) {
                                act.replaceCurrent(home(act));
                            }
                            public void onError(
                                    ApiClient.ApiException e) {
                                if (!act.isCurrent(screen)) return;
                                screen.busy(save[0], false);
                                screen.err(e.getMessage());
                            }
                        });
                }
            });
        backButton(act, screen);
        return screen;
    }
    static JSONArray parseTeams(String text) {
        JSONArray out = new JSONArray();
        String[] blocks = text.trim().split("\\n\\s*\\n");
        try {
            for (String block : blocks) {
                String[] lines = block.trim().split("\\n");
                if (lines.length < 3) {
                    throw new IllegalArgumentException(
                        "Each team needs a team name and at least "
                        + "two players.");
                }
                JSONObject team = new JSONObject();
                team.put("name", lines[0].trim());
                JSONArray players = new JSONArray();
                for (int idx = 1; idx < lines.length; idx++) {
                    String line = lines[idx].trim();
                    if (line.isEmpty()) continue;
                    JSONObject player = new JSONObject();
                    int comma = line.lastIndexOf(',');
                    if (comma > 0) {
                        player.put("name", line.substring(0, comma).trim());
                        player.put("category",
                            line.substring(comma + 1).trim());
                    } else {
                        player.put("name", line);
                        player.put("category", "");
                    }
                    players.put(player);
                }
                team.put("players", players);
                out.put(team);
            }
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException(
                "Teams and players could not be read. Check the format.");
        }
        if (out.length() < 2) {
            throw new IllegalArgumentException(
                "Add at least two teams, with one blank line between teams.");
        }
        return out;
    }
    static JSONArray parseMatches(String text) {
        JSONArray out = new JSONArray();
        try {
            for (String rawLine : text.trim().split("\\n")) {
                String line = rawLine.trim();
                if (line.isEmpty()) continue;
                String[] parts = line.split("\\|");
                if (parts.length < 5) {
                    throw new IllegalArgumentException(
                        "Each match line needs date, time, team one, "
                        + "team two and overs, separated by |.");
                }
                JSONObject match = new JSONObject();
                match.put("date", parts[0].trim());
                match.put("time", parts[1].trim());
                match.put("teamA", parts[2].trim());
                match.put("teamB", parts[3].trim());
                match.put("overs",
                    Integer.parseInt(parts[4].trim()));
                match.put("venue", parts.length > 5
                    ? parts[5].trim() : "");
                out.put(match);
            }
        } catch (IllegalArgumentException e) {
            if (e instanceof NumberFormatException) {
                throw new IllegalArgumentException(
                    "Overs must be a number in each match line.");
            }
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException(
                "Matches could not be read. Check the format.");
        }
        if (out.length() == 0) {
            throw new IllegalArgumentException("Add at least one match.");
        }
        return out;
    }
}
