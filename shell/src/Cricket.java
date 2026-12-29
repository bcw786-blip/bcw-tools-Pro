package __PACKAGE__;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Live Cricket Matches (renamed owner order 2026-12-28: inside
 * there are two kinds, Blind Cricket and Sighted Cricket, so
 * Blind is not in the section name).
 * Layout: live matches first at the top, then upcoming
 * (scheduled) matches, each one separate; below them Blind
 * Cricket events, then Sighted Cricket events. Inside an
 * event: live, upcoming and completed matches first, then
 * manager controls; Start is inside the match, at its top.
 * Completed history stays readable.
 * Standing rule: a new feature starts Off / coming soon for the
 * public. Admin-tagged admins may open it in the public app for
 * testing; the Owner turns it On in BCW Admin after testing.
 * The server enforces the same gate, so the interior never opens
 * for ordinary members while it is off.
 */
public final class Cricket {
    private Cricket() {}

    public static final String FEATURE = "live-blind-cricket";
    public static final String LABEL = "Live Cricket Matches";

    // Push-triggered refresh registry: the currently showing
    // cricket screen registers itself; PushClient calls onPush.
    private static Runnable pushRefresh;
    private static String pushMatchId = "";
    public interface PushUpdate { boolean apply(Map<String, String> data); }
    private static PushUpdate pushUpdate;
    private static final TextView[] liveLineHolder = {null};
    private static final TextView[] scoreLineHolder = {null};
    private static final LinearLayout[] ballsBoxHolder = {null};
    private static Runnable manualRefresh;
    private static Runnable resetFallback;

    public static boolean onPush(String matchId) {
        return onPush(matchId, null);
    }
    public static boolean onPush(String matchId,
                                 Map<String, String> data) {
        if (pushRefresh == null) return false;
        if (matchId != null && !matchId.isEmpty()
                && !pushMatchId.isEmpty()
                && !matchId.equals(pushMatchId)) return false;
        // Latest score/ball rides in the push: apply in place when
        // the sequence is consecutive; any gap falls back to fetch.
        if (data != null && pushUpdate != null
                && matchId != null && matchId.equals(pushMatchId)
                && pushUpdate.apply(data)) {
            if (resetFallback != null) resetFallback.run();
            return true;
        }
        if (resetFallback != null) resetFallback.run();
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
            pushUpdate = null;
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
        if (ApiClient.i(m, "matchNumber") > 0) {
            sb.append("Match ").append(ApiClient.i(m, "matchNumber"))
              .append(", ");
        }
        sb.append(ApiClient.s(m, "teamA")).append(" versus ")
          .append(ApiClient.s(m, "teamB"));
        String event = ApiClient.s(m, "eventName");
        if (!event.isEmpty()) sb.append(", ").append(event);
        String status = ApiClient.s(m, "status");
        String stageLabel = ApiClient.s(m, "stageLabel");
        if (!ApiClient.s(m, "matchTypeLabel").isEmpty()) {
            sb.append(", ").append(ApiClient.s(m, "matchTypeLabel"));
        }
        if (!ApiClient.s(m, "formatLabel").isEmpty()) {
            sb.append(", ").append(ApiClient.s(m, "formatLabel"));
        }
        if (!stageLabel.isEmpty()) {
            sb.append(", ").append(stageLabel);
        }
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
            if (!ApiClient.s(m, "endDescription").isEmpty()) {
                sb.append(". ").append(ApiClient.s(m, "endDescription"));
            }
        } else if ("scheduled".equals(status)) {
            sb.append(", upcoming");
            if (ApiClient.b(m, "delayed")) sb.append(", delayed");
            sb.append(", ").append(ApiClient.s(m, "date"))
              .append(", ").append(ApiClient.s(m, "time"));
            if (!ApiClient.s(m, "venue").isEmpty()) {
                sb.append(", ").append(ApiClient.s(m, "venue"));
            }
            sb.append(", total ").append(ApiClient.i(m, "overs"))
              .append(" overs");
            if (!ApiClient.s(m, "scheduleNote").isEmpty()) {
                sb.append(". Schedule note: ")
                  .append(ApiClient.s(m, "scheduleNote"));
            }
        } else {
            sb.append(", ").append(status.replace('_', ' '));
            if (!ApiClient.s(m, "endDescription").isEmpty()) {
                sb.append(". ").append(ApiClient.s(m, "endDescription"));
            }
        }
        if (ApiClient.i(m, "adjustedTarget") > 0) {
            sb.append(". Rain adjusted target, total ")
              .append(ApiClient.i(m, "adjustedTarget"))
              .append(" runs");
            if (ApiClient.i(m, "adjustedOvers") > 0) {
                sb.append(" in total ")
                  .append(ApiClient.i(m, "adjustedOvers"))
                  .append(" overs");
            }
        }
        if (!rainNote(m).isEmpty()) {
            sb.append(". Rain adjustment: ").append(rainNote(m));
        }
        if (!ApiClient.s(m, "latestUpdate").isEmpty()) {
            sb.append(". Match update: ")
              .append(ApiClient.s(m, "latestUpdate"));
        }
        if (!ApiClient.s(m, "weather").isEmpty()) {
            sb.append(". Weather: ").append(ApiClient.s(m, "weather"));
        }
        if (!ApiClient.s(m, "groundCondition").isEmpty()) {
            sb.append(". Ground: ")
              .append(ApiClient.s(m, "groundCondition"));
        }
        if (ApiClient.b(m, "delayed")
                && !"scheduled".equals(status)) {
            sb.append(". Delayed");
            if (!ApiClient.s(m, "scheduleNote").isEmpty()) {
                sb.append(": ").append(ApiClient.s(m, "scheduleNote"));
            }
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
                // Battery: no timer/network while app is in
                // background. MainActivity foreground return
                // runs screen.onResume, which restarts polling
                // and refreshes immediately.
                if (!act.isForeground()) return;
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
        if (matchId != null && !matchId.isEmpty()) {
            // Push is primary: this timer is only a 90-second
            // catch-up if no push/update arrives; every push
            // update resets it (see onPush).
            resetFallback = new Runnable() {
                public void run() {
                    handler.removeCallbacks(poll[0]);
                    handler.postDelayed(poll[0], intervalMs);
                }
            };
        }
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
                                    LABEL + " could not load. "
                                    + e.getMessage());
                            }
                        }
                    });
            }
        };
        backButton(act, screen);
        startPolling(act, screen, "", refresh, 30000);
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
        // Scheduled matches, each one separate, under the live
        // ones (owner order 2026-12-28). A match that goes live
        // moves up into Live matches on the next refresh; the
        // rest stay below in date and time order (server order).
        JSONArray upcoming = ApiClient.arr(data, "upcomingMatches");
        addSub(act, body, "Upcoming matches");
        if (upcoming.length() == 0) {
            addLine(act, body, "No upcoming match.");
        } else {
            matchButtons(act, screen, body, upcoming);
        }
        JSONArray scorer = ApiClient.arr(data, "scorerMatches");
        if (scorer.length() > 0) {
            addSub(act, body, "Matches you score");
            matchButtons(act, screen, body, scorer);
        }
        // Blind and Sighted inside the one section, Blind first.
        JSONArray events = ApiClient.arr(data, "events");
        for (int kind = 0; kind < 2; kind++) {
            final boolean sighted = kind == 1;
            addSub(act, body, sighted
                ? "Sighted Cricket tournaments and events"
                : "Blind Cricket tournaments and events");
            int shown = 0;
            for (int idx = 0; idx < events.length(); idx++) {
                final JSONObject e = events.optJSONObject(idx);
                if (e == null) continue;
                if (sighted != "open".equals(
                        ApiClient.s(e, "matchType"))) continue;
                shown++;
                final String id = ApiClient.s(e, "id");
                String label = ApiClient.s(e, "name")
                    + ", " + (sighted ? "Sighted Cricket"
                                       : "Blind Cricket")
                    + ", total " + ApiClient.i(e, "matchCount")
                    + " matches"
                    + (ApiClient.i(e, "liveCount") > 0
                        ? ", total " + ApiClient.i(e, "liveCount")
                            + " live" : "")
                    + ", total " + ApiClient.i(e, "upcomingCount")
                    + " upcoming, total "
                    + ApiClient.i(e, "completedCount")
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
            if (shown == 0) {
                addLine(act, body, sighted
                    ? "No Sighted Cricket tournament or event yet."
                    : "No Blind Cricket tournament or event yet.");
            }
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
        startPolling(act, screen, "", refresh, 30000);
        refresh.run();
        return screen;
    }
    private static void paintEvent(final MainActivity act,
            final Ui.Screen screen, LinearLayout body, JSONObject data) {
        body.removeAllViews();
        final JSONObject e = ApiClient.obj(data, "event");
        final String eventId = ApiClient.s(e, "id");
        addSub(act, body, ApiClient.s(e, "name"));
        if (!ApiClient.s(e, "description").isEmpty()) {
            addLine(act, body, ApiClient.s(e, "description"));
        }
        if (!ApiClient.s(e, "matchTypeLabel").isEmpty()) {
            addLine(act, body, ApiClient.s(e, "matchTypeLabel"));
        }
        if (ApiClient.i(e, "defaultOvers") > 0) {
            addLine(act, body, "Format: "
                + ApiClient.s(e, "formatLabel")
                + ". Default overs: total "
                + ApiClient.i(e, "defaultOvers")
                + " overs for each match");
        }
        final boolean blindEvent = !"open".equals(
            ApiClient.s(e, "matchType"));
        addLine(act, body, "Event level: "
            + ApiClient.s(e, "level") + ", "
            + ApiClient.s(e, "competitionType")
            + (ApiClient.i(e, "plannedMatches") > 0
                ? ", total " + ApiClient.i(e, "plannedMatches")
                    + " matches planned" : ""));
        if (!ApiClient.s(e, "hostName").isEmpty()
                || !ApiClient.s(e, "hostCountry").isEmpty()) {
            addLine(act, body, "Host: "
                + ApiClient.s(e, "hostName")
                + (ApiClient.s(e, "hostCountry").isEmpty() ? ""
                    : ", " + ApiClient.s(e, "hostCountry")));
        }
        if (!ApiClient.s(e, "structure").isEmpty()) {
            addLine(act, body, "Competition structure: "
                + ApiClient.s(e, "structure"));
        }
        if (!eventRules(e).isEmpty()) {
            addSub(act, body, "Event rules");
            addLine(act, body, eventRules(e));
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
        final JSONArray managers = ApiClient.arr(data, "managers");
        if (managers.length() > 0) {
            addSub(act, body, "Event managers and scorers");
            for (int idx = 0; idx < managers.length(); idx++) {
                JSONObject manager = managers.optJSONObject(idx);
                if (manager == null) continue;
                addLine(act, body, ApiClient.s(manager, "name"));
            }
        }
        if (blindEvent) {
            for (String cat : new String[] {"B1", "B2", "B3"}) {
                addAwardLines(act, body,
                    cat + " Player of the Tournament",
                    categoryAward(data, e, cat));
            }
        } else {
            addAwardLines(act, body, "Player of the Tournament",
                awardObject(data, e, "playerOfTournament"));
        }
        if (ApiClient.b(data, "isManager")) {
            addSub(act, body, "Event manager");
            addLine(act, body, "You are a manager of this event. "
                + "You can add matches, manage managers and "
                + (blindEvent
                    ? "choose the B1, B2 and B3 Players of the Tournament."
                    : "choose the Player of the Tournament."));
            addButton(screen, body, "Add a match", new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return addMatchScreen(act, eventId, data);
                        }
                    });
                }
            });
            addButton(screen, body, "Manage managers, total "
                + managers.length() + " managers", new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return manageManagersScreen(act, eventId,
                                data);
                        }
                    });
                }
            });
            if (!blindEvent) {
                addButton(screen, body, awardButtonLabel(
                        "Player of the Tournament",
                        awardObject(data, e, "playerOfTournament")),
                    new Ui.Action() {
                        public void run() {
                            act.navShow(new Ui.Factory() {
                                public Ui.Screen create() {
                                    return playerOfTournamentScreen(
                                        act, data, "");
                                }
                            });
                        }
                    });
            }
            for (final String cat : blindEvent
                    ? new String[] {"B1", "B2", "B3"}
                    : new String[0]) {
                addButton(screen, body, awardButtonLabel(
                        cat + " Player of the Tournament",
                        categoryAward(data, e, cat)),
                    new Ui.Action() {
                        public void run() {
                            act.navShow(new Ui.Factory() {
                                public Ui.Screen create() {
                                    return playerOfTournamentScreen(
                                        act, data, cat);
                                }
                            });
                        }
                    });
            }
        }
        JSONArray teams = ApiClient.arr(data, "teams");
        addSub(act, body, "Points table");
        if (teams.length() == 0) {
            addLine(act, body, "No team in the points table yet.");
        }
        // Table order: points, then net run rate, then wins.
        List<JSONObject> table = new ArrayList<JSONObject>();
        for (int idx = 0; idx < teams.length(); idx++) {
            JSONObject team = teams.optJSONObject(idx);
            if (team != null) table.add(team);
        }
        java.util.Collections.sort(table,
            new java.util.Comparator<JSONObject>() {
                public int compare(JSONObject a, JSONObject b) {
                    int byPoints = ApiClient.i(b, "points")
                        - ApiClient.i(a, "points");
                    if (byPoints != 0) return byPoints;
                    double byNrr = nrrValue(b) - nrrValue(a);
                    if (byNrr > 0) return 1;
                    if (byNrr < 0) return -1;
                    return ApiClient.i(b, "won")
                        - ApiClient.i(a, "won");
                }
            });
        for (int idx = 0; idx < table.size(); idx++) {
            JSONObject team = table.get(idx);
            // One swipe stop speaks the whole team row.
            addLine(act, body, "Position " + (idx + 1) + ", "
                + ApiClient.s(team, "name")
                + ", total " + ApiClient.i(team, "points")
                + " points"
                + ", played total " + ApiClient.i(team, "played")
                + ", won total " + ApiClient.i(team, "won")
                + ", lost total " + ApiClient.i(team, "lost")
                + ", tied total " + ApiClient.i(team, "tied")
                + ", no result total "
                + ApiClient.i(team, "noResult")
                + ", " + nrrText(team));
        }
        addStatsSection(act, body, data);
        addSub(act, body, "Teams and players");
        for (int idx = 0; idx < teams.length(); idx++) {
            JSONObject t = teams.optJSONObject(idx);
            if (t == null) continue;
            addLine(act, body, ApiClient.s(t, "name")
                + (ApiClient.s(t, "country").isEmpty() ? ""
                    : ", " + ApiClient.s(t, "country")));
            JSONArray players = ApiClient.arr(t, "players");
            StringBuilder names = new StringBuilder();
            for (int p = 0; p < players.length(); p++) {
                JSONObject player = players.optJSONObject(p);
                if (player == null) continue;
                if (names.length() > 0) names.append(", ");
                names.append(playerDetail(player));
            }
            if (names.length() > 0) {
                addLine(act, body, "Players: " + names.toString());
            }
        }
    }

    // ---------- event manager: add one match ----------
    public static Ui.Screen addMatchScreen(final MainActivity act,
            final String eventId, final JSONObject data) {
        final JSONObject e = ApiClient.obj(data, "event");
        final Ui.Screen screen = new Ui.Screen(act, "Add a match");
        screen.hint("Add a match to this approved event. Tap "
            + "each team choice to change it. The match will "
            + "appear separately in Upcoming matches, and Start "
            + "will be inside the match on the day. Overs are "
            + "filled with the event default; change them only "
            + "if this match is different.");
        final Selector teamA = new Selector("Team one");
        final Selector teamB = new Selector("Team two");
        JSONArray teams = ApiClient.arr(data, "teams");
        for (int idx = 0; idx < teams.length(); idx++) {
            JSONObject t = teams.optJSONObject(idx);
            if (t == null) continue;
            teamA.add(ApiClient.s(t, "id"), ApiClient.s(t, "name"));
            teamB.add(ApiClient.s(t, "id"), ApiClient.s(t, "name"));
        }
        if (teamB.ids.size() > 1) teamB.index = 1;
        teamA.attach(screen);
        teamB.attach(screen);
        final Selector stage = stageSelector("league");
        stage.attach(screen);
        final String matchType = ApiClient.s(e, "matchType");
        final Selector format = formatSelector(
            ApiClient.s(e, "format"), matchType);
        format.attach(screen);
        final EditText date = screen.field(
            "Match date, year month day", Ui.INPUT_TEXT,
            "Write the date like 2026-12-25: year, then month, "
            + "then day.");
        final EditText time = screen.field(
            "Match time, 24-hour clock", Ui.INPUT_TEXT,
            "Write the time like 10:00. For afternoon, 14:00 "
            + "means 2 in the afternoon.");
        final EditText overs = screen.field(
            "Custom overs, only for Custom format, total 1 to 50",
            Ui.INPUT_NUMBER,
            "Only needed when the format above is Custom overs.");
        int defaultOvers = ApiClient.i(e, "defaultOvers");
        overs.setText(String.valueOf(defaultOvers > 0
            ? defaultOvers : 20));
        final EditText venue = screen.field("Venue, optional",
            Ui.INPUT_TEXT);
        // Status line sits right before the Add button, so an
        // error is one swipe back from where he stands and is
        // announced in place, never at the page end.
        screen.placeStatus();
        final boolean[] adding = {false};
        final Button[] save = new Button[1];
        save[0] = screen.button("Add this match", new Ui.Action() {
            public void run() {
                if (adding[0]) {
                    screen.announce("Adding this match, "
                        + "please wait.");
                    return;
                }
                if (teamA.id().isEmpty() || teamB.id().isEmpty()) {
                    screen.err("This event has no teams to "
                        + "choose.");
                    return;
                }
                if (teamA.id().equals(teamB.id())) {
                    fieldError(screen, teamB.button,
                        "Choose two different teams. Team two is "
                        + "the same as team one.");
                    return;
                }
                if (!validDateText(trim(date))) {
                    fieldError(screen, date,
                        "Write the match date like 2026-12-25, "
                        + "year, month, day.");
                    return;
                }
                if (!validTimeText(trim(time))) {
                    fieldError(screen, time,
                        "Write the match time like 10:00, "
                        + "24-hour clock.");
                    return;
                }
                int oversValue = oversForFormat(format.id(),
                    matchType, parsePositive(overs));
                if (oversValue < 1 || oversValue > 50) {
                    fieldError(screen, overs,
                        "For Custom format, write overs between "
                        + "total 1 and total 50.");
                    return;
                }
                // Never disable the focused button: disabling it
                // throws screen-reader focus to the heading and
                // the error is lost (owner phone test
                // 2026-12-28). A guard stops a double tap.
                adding[0] = true;
                screen.announce("Adding this match, please wait.");
                ApiClient.post(act, "/api/cricket/events/"
                    + ApiClient.enc(eventId) + "/matches",
                    ApiClient.body(
                        "teamAId", teamA.id(),
                        "teamBId", teamB.id(),
                        "date", trim(date),
                        "time", trim(time),
                        "overs", oversValue,
                        "format", format.id(),
                        "stage", stage.id(),
                        "venue", trim(venue)),
                    new ApiClient.Callback() {
                        public void onOk(JSONObject out) {
                            adding[0] = false;
                            if (!act.isCurrent(screen)) return;
                            act.navBack();
                            String message = ApiClient.s(out,
                                "message");
                            act.announceCurrent((message.isEmpty()
                                ? "Match added." : message)
                                + " It is now in Upcoming matches.");
                        }
                        public void onError(
                                ApiClient.ApiException ex) {
                            adding[0] = false;
                            if (!act.isCurrent(screen)) return;
                            screen.err("Match not added. "
                                + ex.getMessage());
                        }
                    });
            }
        });
        backButton(act, screen);
        return screen;
    }

    // ---------- event manager: add / remove managers ----------
    public static Ui.Screen manageManagersScreen(
            final MainActivity act, final String eventId,
            final JSONObject data) {
        final Ui.Screen screen = new Ui.Screen(act, "Manage managers");
        final JSONArray managers = ApiClient.arr(data, "managers");
        screen.line("Total " + managers.length()
            + " managers and scorers for this event.");
        screen.hint("To add a manager, write the BCW account email, "
            + "check it, listen to the name, then confirm. "
            + "To remove a manager, tap remove and tap again "
            + "to confirm.");
        for (int idx = 0; idx < managers.length(); idx++) {
            final JSONObject manager = managers.optJSONObject(idx);
            if (manager == null) continue;
            final String managerId = ApiClient.s(manager, "id");
            final String managerEmail = ApiClient.s(manager, "email");
            String label = ApiClient.s(manager, "name");
            if (!managerEmail.isEmpty()) label += ", " + managerEmail;
            screen.line(label);
            final boolean[] confirm = {false};
            final Button[] remove = new Button[1];
            remove[0] = screen.button("Remove manager "
                + ApiClient.s(manager, "name"), new Ui.Action() {
                public void run() {
                    if (!confirm[0]) {
                        confirm[0] = true;
                        Ui.relabel(remove[0], "Tap again to confirm "
                            + "remove manager "
                            + ApiClient.s(manager, "name"));
                        return;
                    }
                    screen.busy(remove[0], true);
                    JSONObject body = ApiClient.body(
                        "action", "remove");
                    try {
                        if (!managerId.isEmpty()) {
                            body.put("userId", managerId);
                        }
                        if (!managerEmail.isEmpty()) {
                            body.put("email", managerEmail);
                        }
                    } catch (Exception ignored) {}
                    ApiClient.post(act, "/api/cricket/events/"
                        + ApiClient.enc(eventId) + "/managers", body,
                        new ApiClient.Callback() {
                            public void onOk(JSONObject out) {
                                if (!act.isCurrent(screen)) return;
                                refreshManageManagers(act, screen,
                                    eventId, "Manager removed: "
                                    + ApiClient.s(manager, "name")
                                    + ".");
                            }
                            public void onError(
                                    ApiClient.ApiException ex) {
                                if (!act.isCurrent(screen)) return;
                                screen.busy(remove[0], false);
                                screen.err(ex.getMessage());
                            }
                        });
                }
            });
        }
        screen.subheading("Add a manager");
        final EditText email = screen.field(
            "Manager BCW account email", Ui.INPUT_EMAIL);
        final TextView found = screen.line(
            "No email checked yet.");
        final String[] confirmedEmail = {""};
        final String[] confirmedName = {""};
        final Button[] add = new Button[1];
        final Button[] check = new Button[1];
        check[0] = screen.button("Check this email", new Ui.Action() {
            public void run() {
                final String value = trim(email);
                if (value.isEmpty() || !value.contains("@")) {
                    screen.err("Write the manager email first.");
                    return;
                }
                confirmedEmail[0] = "";
                confirmedName[0] = "";
                add[0].setVisibility(View.GONE);
                lookupManager(act, screen, check[0], value,
                    new LookupDone() {
                        public void run(String name, String foundEmail) {
                            confirmedName[0] = name;
                            confirmedEmail[0] = foundEmail;
                            found.setText("Found: " + name + ", "
                                + foundEmail + ". Tap Add this "
                                + "manager to confirm.");
                            Ui.relabel(add[0], "Add this manager, "
                                + name);
                            add[0].setVisibility(View.VISIBLE);
                            screen.announce("Found: " + name + ", "
                                + foundEmail + ". Tap Add this "
                                + "manager to confirm.");
                        }
                    });
            }
        });
        screen.button("Clear email", new Ui.Action() {
            public void run() {
                email.setText("");
                confirmedEmail[0] = "";
                confirmedName[0] = "";
                found.setText("No email checked yet.");
                add[0].setVisibility(View.GONE);
                screen.announce("Email cleared.");
            }
        });
        add[0] = screen.button("Add this manager", new Ui.Action() {
            public void run() {
                if (confirmedEmail[0].isEmpty()) {
                    screen.err("Check the email first and listen "
                        + "to the name.");
                    return;
                }
                screen.busy(add[0], true);
                ApiClient.post(act, "/api/cricket/events/"
                    + ApiClient.enc(eventId) + "/managers",
                    ApiClient.body("action", "add",
                        "email", confirmedEmail[0]),
                    new ApiClient.Callback() {
                        public void onOk(JSONObject out) {
                            if (!act.isCurrent(screen)) return;
                            refreshManageManagers(act, screen, eventId,
                                "Manager added: " + confirmedName[0]
                                + ".");
                        }
                        public void onError(ApiClient.ApiException ex) {
                            if (!act.isCurrent(screen)) return;
                            screen.busy(add[0], false);
                            screen.err(ex.getMessage());
                        }
                    });
            }
        });
        add[0].setVisibility(View.GONE);
        backButton(act, screen);
        return screen;
    }
    private static void refreshManageManagers(final MainActivity act,
            final Ui.Screen from, final String eventId,
            final String announce) {
        ApiClient.get(act, "/api/cricket/events/"
            + ApiClient.enc(eventId), true,
            new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    if (!act.isCurrent(from)) return;
                    act.replaceCurrent(manageManagersScreen(act,
                        eventId, data));
                    act.announceCurrent(announce);
                }
                public void onError(ApiClient.ApiException e) {
                    if (!act.isCurrent(from)) return;
                    act.navBack();
                    act.announceCurrent(announce);
                }
            });
    }


    // ---------- match detail / history ----------
    public static Ui.Screen match(final MainActivity act,
                                  final String matchId) {
        final Ui.Screen screen = new Ui.Screen(act, "Cricket match");
        final LinearLayout body = box(act, screen);
        body.addView(Ui.loadingText(act));
        final String[] signature = {""};
        final int[] lastSeq = {-1};
        final int[] knownVersion = {0};
        liveLineHolder[0] = null;
        scoreLineHolder[0] = null;
        ballsBoxHolder[0] = null;
        final long[] lastManualMs = {0};
        final boolean[] manualPending = {false};
        pushUpdate = new PushUpdate() {
            public boolean apply(Map<String, String> data) {
                try {
                    int seq = Integer.parseInt(
                        data.containsKey("seq") ? data.get("seq") : "0");
                    int version = Integer.parseInt(data.containsKey(
                        "version") ? data.get("version") : "0");
                    if (seq <= 0 || lastSeq[0] < 0
                            || seq != lastSeq[0] + 1) return false;
                    lastSeq[0] = seq;
                    if (version > 0) knownVersion[0] = version;
                    String text = (data.containsKey("commentary")
                            ? data.get("commentary") : "")
                        + (data.containsKey("scoreText")
                            && !data.get("scoreText").isEmpty()
                            ? " " + data.get("scoreText") + "." : "");
                    if (liveLineHolder[0] != null) {
                        liveLineHolder[0].setText("Latest: " + text);
                        liveLineHolder[0].setVisibility(
                            android.view.View.VISIBLE);
                    }
                    String score = data.containsKey("scoreText")
                        ? data.get("scoreText") : "";
                    if (!score.isEmpty()
                            && scoreLineHolder[0] != null) {
                        scoreLineHolder[0].setText(score);
                    }
                    // Newest ball goes on top, older balls stay
                    // below; existing views (and TalkBack focus /
                    // reading position) are not rebuilt or moved.
                    if (ballsBoxHolder[0] != null) {
                        LinearLayout box = ballsBoxHolder[0];
                        if (box.getChildCount() == 1
                                && box.getChildAt(0)
                                    instanceof TextView
                                && "No ball recorded yet.".equals(
                                    ((TextView) box.getChildAt(0))
                                        .getText().toString())) {
                            box.removeAllViews();
                        }
                        TextView line = Ui.lineText(act, text);
                        box.addView(line, 0);
                    }
                    screen.announce(text);
                    return true;
                } catch (Exception e) { return false; }
            }
        };
        final Runnable refresh = new Runnable() {
            public void run() {
                final boolean manual = manualPending[0];
                manualPending[0] = false;
                ApiClient.get(act, "/api/cricket/matches/"
                    + ApiClient.enc(matchId)
                    + (knownVersion[0] > 0
                        ? "?known_version=" + knownVersion[0]
                            + (manual ? "&manual=1" : "")
                        : (manual ? "?manual=1" : "")), true,
                    new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            if (!act.isCurrent(screen)) return;
                            if (ApiClient.b(data, "unchanged")) {
                                if (manual) screen.announce(
                                    "Score is already up to date.");
                                return;
                            }
                            JSONArray balls = ApiClient.arr(data, "balls");
                            int seq = balls.length() > 0
                                ? ApiClient.i(balls.optJSONObject(0), "seq")
                                : 0;
                            JSONObject mm = ApiClient.obj(data,
                                "match");
                            String sig = ApiClient.i(mm, "version")
                                + ":" + seq + ":"
                                + ApiClient.b(data, "following")
                                + ":" + ApiClient.s(mm, "status")
                                + ":" + ApiClient.s(mm, "date")
                                + ApiClient.s(mm, "time")
                                + ApiClient.s(mm, "venue")
                                + ApiClient.i(mm, "overs")
                                + ApiClient.b(mm, "delayed")
                                + ApiClient.s(mm, "scheduleNote")
                                + ApiClient.s(mm, "endDescription")
                                + ApiClient.s(mm, "substituteNote")
                                + ApiClient.i(mm, "adjustedOvers")
                                + ApiClient.i(mm, "adjustedTarget")
                                + rainNote(mm)
                                + summaryText(data, mm)
                                + (balls.length() > 0
                                    ? ApiClient.s(
                                        balls.optJSONObject(0),
                                        "customCommentary") : "");
                            if (sig.equals(signature[0])) return;
                            boolean first = signature[0].isEmpty();
                            signature[0] = sig;
                            knownVersion[0] = ApiClient.i(mm, "version");
                            paintMatch(act, screen, body, data);
                            if (manual) screen.announce(
                                "Score refreshed.");
                            if (!first && seq > lastSeq[0]
                                    && balls.length() > 0) {
                                JSONObject latest = balls.optJSONObject(0);
                                String status = ApiClient.s(
                                    ApiClient.obj(data, "match"), "status");
                                if (ApiClient.b(latest, "isWicket")
                                        || ApiClient.i(latest,
                                            "physicalRunsOffBat") == 6
                                        || "completed".equals(status)) {
                                    screen.announce(ApiClient.s(
                                        latest, "commentary"));
                                }
                            }
                            lastSeq[0] = seq;
                        }
                        public void onError(ApiClient.ApiException e) {
                            if (manual && act.isCurrent(screen)
                                    && !signature[0].isEmpty()) {
                                // Cached score stays on screen.
                                screen.announce(e.status == 429
                                    ? "Score is already up to date. "
                                        + "Please wait a little "
                                        + "before refreshing again."
                                    : "Could not refresh. Showing "
                                        + "the last score.");
                            }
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
        manualRefresh = new Runnable() {
            public void run() {
                long now = System.currentTimeMillis();
                if (!signature[0].isEmpty()
                        && now - lastManualMs[0] < 30000) {
                    screen.announce("Score is already up to date. "
                        + "Please wait a little before "
                        + "refreshing again.");
                    return;
                }
                lastManualMs[0] = now;
                manualPending[0] = true;
                refresh.run();
            }
        };
        // Pull down from the top to refresh; the accessible
        // Refresh score button does the same for TalkBack.
        final float[] downY = {-1};
        final boolean[] pulled = {false};
        screen.root.setOnTouchListener(new View.OnTouchListener() {
            public boolean onTouch(View v, MotionEvent ev) {
                if (ev.getAction() == MotionEvent.ACTION_DOWN) {
                    downY[0] = ev.getRawY();
                    pulled[0] = false;
                } else if (ev.getAction() == MotionEvent.ACTION_MOVE
                        && !pulled[0] && downY[0] >= 0
                        && ev.getRawY() - downY[0] > 220) {
                    View parent = screen.root.getParent() instanceof View
                        ? (View) screen.root.getParent() : null;
                    boolean atTop = !(parent instanceof ScrollView)
                        || ((ScrollView) parent).getScrollY() <= 0;
                    if (atTop && manualRefresh != null) {
                        pulled[0] = true;
                        manualRefresh.run();
                    }
                }
                return false;
            }
        });
        backButton(act, screen);
        startPolling(act, screen, matchId, refresh, 90000);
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
        scoreLineHolder[0] = Ui.lineText(act, matchLabel(m));
        body.addView(scoreLineHolder[0]);
        liveLineHolder[0] = Ui.lineText(act, "");
        liveLineHolder[0].setVisibility(android.view.View.GONE);
        body.addView(liveLineHolder[0]);
        // Start is inside the match and at its top for the
        // scorer (owner order 2026-12-28): event, then its
        // matches list, then open the match and Start is the
        // first control, not buried under the scorecard.
        if (ApiClient.b(data, "isScorer")) {
            if ("scheduled".equals(status)) {
                addButton(screen, body,
                    "Start match, toss and players",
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
                addButton(screen, body, "Add next ball",
                    new Ui.Action() {
                        public void run() {
                            act.navShow(new Ui.Factory() {
                                public Ui.Screen create() {
                                    return ballForm(act, data);
                                }
                            });
                        }
                    });
            }
        }
        addButton(screen, body, "Refresh score", new Ui.Action() {
            public void run() {
                if (manualRefresh != null) manualRefresh.run();
            }
        });
        if (!ApiClient.s(m, "venue").isEmpty()) {
            addLine(act, body, "Venue: " + ApiClient.s(m, "venue"));
        }
        addLine(act, body, "Date and time: " + ApiClient.s(m, "date")
            + ", " + ApiClient.s(m, "time") + ", total "
            + ApiClient.i(m, "overs") + " overs");
        if (ApiClient.b(m, "delayed")) {
            addLine(act, body, "This match is delayed.");
        }
        if (!ApiClient.s(m, "scheduleNote").isEmpty()) {
            addLine(act, body, "Schedule note: "
                + ApiClient.s(m, "scheduleNote"));
        }
        if (!ApiClient.s(m, "substituteNote").isEmpty()) {
            addLine(act, body, "Substitute fielder: "
                + ApiClient.s(m, "substituteNote"));
        }
        final String summary = summaryText(data, m);
        final JSONObject pom = awardObject(data, m, "playerOfMatch");
        if (!summary.isEmpty()
                || !awardLine("Player of the Match", pom).isEmpty()) {
            addSub(act, body, "Match summary");
            // One swipe stop per summary line/paragraph.
            for (String part : fullSummary(data, m).split("\n")) {
                if (!part.trim().isEmpty()) {
                    addLine(act, body, part.trim());
                }
            }
            addButton(screen, body, "Copy match summary",
                new Ui.Action() {
                    public void run() {
                        try {
                            ClipboardManager clipboard =
                                (ClipboardManager) act.getSystemService(
                                    Context.CLIPBOARD_SERVICE);
                            clipboard.setPrimaryClip(
                                ClipData.newPlainText(
                                    "Match summary",
                                    fullSummary(data, m)));
                            screen.ok("Match summary copied. "
                                + "You can paste it anywhere.");
                        } catch (Exception e) {
                            screen.err("The summary could not "
                                + "be copied on this phone.");
                        }
                    }
                });
        } else if (!ApiClient.s(m, "endDescription").isEmpty()) {
            addLine(act, body, "Match end description: "
                + ApiClient.s(m, "endDescription"));
            addButton(screen, body, "Copy match summary",
                new Ui.Action() {
                    public void run() {
                        try {
                            ClipboardManager clipboard =
                                (ClipboardManager) act.getSystemService(
                                    Context.CLIPBOARD_SERVICE);
                            clipboard.setPrimaryClip(
                                ClipData.newPlainText(
                                    "Match summary",
                                    fullSummary(data, m)));
                            screen.ok("Match summary copied. "
                                + "You can paste it anywhere.");
                        } catch (Exception e) {
                            screen.err("The summary could not "
                                + "be copied on this phone.");
                        }
                    }
                });
        }
        String pomSuggestion = awardSuggestionLine(
            "Player of the Match", pom);
        if (!pomSuggestion.isEmpty()) {
            addLine(act, body, pomSuggestion);
        }
        if (ApiClient.i(m, "adjustedOvers") > 0
                || ApiClient.i(m, "adjustedTarget") > 0
                || !rainNote(m).isEmpty()) {
            addSub(act, body, "Rain adjustment");
            if (ApiClient.i(m, "adjustedOvers") > 0) {
                addLine(act, body, "Rain adjusted overs: total "
                    + ApiClient.i(m, "adjustedOvers") + " overs");
            }
            if (ApiClient.i(m, "adjustedTarget") > 0) {
                addLine(act, body, "Rain adjusted target: total "
                    + ApiClient.i(m, "adjustedTarget") + " runs");
            }
            if (!rainNote(m).isEmpty()) {
                addLine(act, body, "Rain adjustment note: "
                    + rainNote(m));
            }
        }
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
            if (!ApiClient.s(inn, "endDescription").isEmpty()) {
                addLine(act, body, "Innings description: "
                    + ApiClient.s(inn, "endDescription"));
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
        addSub(act, body, "Ball by ball commentary, newest first");
        LinearLayout ballsBox = new LinearLayout(act);
        ballsBox.setOrientation(LinearLayout.VERTICAL);
        body.addView(ballsBox);
        ballsBoxHolder[0] = ballsBox;
        if (balls.length() == 0) {
            addLine(act, ballsBox, "No ball recorded yet.");
        }
        final boolean isScorer = ApiClient.b(data, "isScorer");
        for (int idx = 0; idx < balls.length(); idx++) {
            final JSONObject b = balls.optJSONObject(idx);
            if (b == null) continue;
            String line = fullCommentary(
                ApiClient.s(b, "commentary"),
                ApiClient.s(b, "customCommentary"));
            if (isScorer) {
                addButton(screen, ballsBox, "Edit commentary, " + line,
                    new Ui.Action() {
                        public void run() {
                            act.navShow(new Ui.Factory() {
                                public Ui.Screen create() {
                                    return commentaryScreen(act,
                                        matchId, b,
                                        ApiClient.s(m, "matchType"));
                                }
                            });
                        }
                    });
            } else {
                addLine(act, ballsBox, line);
            }
        }
        if (isScorer) {
            addSub(act, body, "Event manager and scorer");
            // Start / Add next ball sits at the top of this
            // match screen; the controls below are the rest.
            if ("scheduled".equals(status)) {
                addButton(screen, body,
                    "Change schedule or mark delayed",
                    new Ui.Action() {
                        public void run() {
                            act.navShow(new Ui.Factory() {
                                public Ui.Screen create() {
                                    return scheduleScreen(act, data);
                                }
                            });
                        }
                    });
            }
            if (!"completed".equals(status)
                    && !"cancelled".equals(status)
                    && !"abandoned".equals(status)) {
                addButton(screen, body,
                    "Rain adjustment, overs and target",
                    new Ui.Action() {
                        public void run() {
                            act.navShow(new Ui.Factory() {
                                public Ui.Screen create() {
                                    return rainScreen(act, data);
                                }
                            });
                        }
                    });
                addButton(screen, body, "Substitute fielder note",
                    new Ui.Action() {
                        public void run() {
                            act.navShow(new Ui.Factory() {
                                public Ui.Screen create() {
                                    return substituteScreen(act, data);
                                }
                            });
                        }
                    });
            }
            if ("live".equals(status)) {
                addButton(screen, body,
                    "End innings early, rain or other reason",
                    new Ui.Action() {
                        public void run() {
                            act.navShow(new Ui.Factory() {
                                public Ui.Screen create() {
                                    return endInningsScreen(act, data);
                                }
                            });
                        }
                    });
            }
            if ("innings_break".equals(status)
                    || "completed".equals(status)) {
                addButton(screen, body,
                    "Innings description or analysis",
                    new Ui.Action() {
                        public void run() {
                            act.navShow(new Ui.Factory() {
                                public Ui.Screen create() {
                                    return inningsDescriptionScreen(
                                        act, data);
                                }
                            });
                        }
                    });
            }
            addButton(screen, body,
                "Match update and commentary",
                new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return matchUpdateScreen(act, data);
                            }
                        });
                    }
                });
            boolean finished = "completed".equals(status)
                || "cancelled".equals(status)
                || "abandoned".equals(status);
            addButton(screen, body, finished
                    ? "Final description for match summary"
                    : "End, abandon or cancel match",
                new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return endMatchScreen(act, data);
                            }
                        });
                    }
                });
            addButton(screen, body, awardButtonLabel(
                    "Player of the Match", pom),
                new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return playerOfMatchScreen(act, data);
                            }
                        });
                    }
                });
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
        Runnable onChange;
        Selector(String label) { this.label = label; }
        Selector add(String id, String name) {
            ids.add(id); names.add(name); return this;
        }
        String id() { return ids.isEmpty() ? "" : ids.get(index); }
        String name() { return names.isEmpty() ? "None" : names.get(index); }
        void selectId(String wanted) {
            for (int idx = 0; idx < ids.size(); idx++) {
                if (ids.get(idx).equals(wanted)) { index = idx; return; }
            }
        }
        void refreshLabel() {
            if (button != null) Ui.relabel(button, text());
        }
        void attach(final Ui.Screen screen) {
            button = screen.button(text(), new Ui.Action() {
                public void run() { openOptions(screen); }
            });
        }
        private void openOptions(final Ui.Screen parent) {
            final MainActivity act = parent.act;
            final Ui.Screen options = new Ui.Screen(act,
                "Select " + label);
            options.line(label + ": " + name() + " selected. "
                + "Choose one option.");
            for (int idx = 0; idx < ids.size(); idx++) {
                final int at = idx;
                final boolean selected = idx == index;
                options.button(names.get(idx)
                        + (selected ? ", selected" : ""),
                    new Ui.Action() {
                    public void run() {
                        index = at;
                        Ui.relabel(button, text());
                        if (onChange != null) onChange.run();
                        act.navBack();
                        act.announceCurrent(label + ": "
                            + name() + " selected.");
                        if (button != null) {
                            Ui.focusForAccessibility(button, 450);
                        }
                    }
                });
            }
            options.button("Back without changing", new Ui.Action() {
                public void run() { act.navBack(); }
            });
            act.navShowScreen(options);
        }
        String text() {
            return "Select " + label + ": " + name()
                + " selected. Tap to open options";
        }
    }
    private static Selector stageSelector(String selected) {
        Selector s = new Selector("Match stage");
        s.add("league", "League or Group, points and net run rate count");
        s.add("semi_final", "Semi-final, points do not count");
        s.add("final", "Final, points do not count");
        s.add("friendly", "Friendly or Series, points do not count");
        if (selected != null && !selected.isEmpty()) {
            s.selectId(selected);
        }
        return s;
    }
    private static String stageLabelOf(String stage) {
        if ("semi_final".equals(stage)) return "Semi-final";
        if ("final".equals(stage)) return "Final";
        if ("friendly".equals(stage)) return "Friendly or Series";
        return "League or Group";
    }
    private static Selector matchTypeSelector(String selected) {
        Selector s = new Selector("Cricket type, choose first");
        s.add("blind", "Blind Cricket, B1 B2 B3 players");
        s.add("open", "Sighted Cricket, normal cricket");
        if (selected != null && !selected.isEmpty()) s.selectId(selected);
        return s;
    }
    private static Selector levelSelector(String selected) {
        Selector s = new Selector("Event level");
        s.add("international", "International");
        s.add("domestic", "Domestic");
        s.add("local", "Local");
        if (selected != null && !selected.isEmpty()) s.selectId(selected);
        return s;
    }
    private static Selector competitionSelector(String selected) {
        Selector s = new Selector("Competition type");
        s.add("tournament", "Tournament");
        s.add("series", "Series");
        if (selected != null && !selected.isEmpty()) s.selectId(selected);
        return s;
    }
    private static String structureOf(int teams, String type) {
        if ("series".equals(type) || teams <= 2) {
            return "Series matches, then a final if the organiser chooses one";
        }
        if (teams <= 4) return "League or Group matches, then Final";
        if (teams <= 8) {
            return "League or Group matches, Semi-finals, then Final";
        }
        return "Group matches, Quarter-finals, Semi-finals, then Final";
    }
    private static Selector formatSelector(String selected,
            String matchType) {
        Selector s = new Selector("Match format");
        s.add("t20", "T20, total 20 overs");
        s.add("odi", "open".equals(matchType)
            ? "ODI, total 50 overs" : "ODI, total 40 overs");
        s.add("custom", "Custom overs");
        if (selected != null && !selected.isEmpty()) s.selectId(selected);
        return s;
    }
    private static int oversForFormat(String format, String matchType,
            int customOvers) {
        if ("t20".equals(format)) return 20;
        if ("odi".equals(format)) {
            return "open".equals(matchType) ? 50 : 40;
        }
        return customOvers;
    }
    private static String formatLabelOf(String format, int overs) {
        if ("t20".equals(format)) return "T20";
        if ("odi".equals(format)) return "ODI, total " + overs + " overs";
        return "Custom, total " + overs + " overs";
    }
    private static String playerDetail(JSONObject p) {
        StringBuilder sb = new StringBuilder(ApiClient.s(p, "name"));
        if (!ApiClient.s(p, "category").isEmpty()) {
            sb.append(" ").append(ApiClient.s(p, "category"));
        }
        if (!ApiClient.s(p, "role").isEmpty()) {
            sb.append(", ").append(ApiClient.s(p, "role"));
        }
        if (!ApiClient.s(p, "battingHand").isEmpty()) {
            sb.append(", ").append(ApiClient.s(p, "battingHand"));
        }
        if (!ApiClient.s(p, "bowlingStyle").isEmpty()) {
            sb.append(", ").append(ApiClient.s(p, "bowlingStyle"));
        }
        if (!ApiClient.s(p, "bowlingAction").isEmpty()) {
            sb.append(", ").append(ApiClient.s(p, "bowlingAction"));
        }
        return sb.toString();
    }
    private static Selector playerSelector(String label,
            List<JSONObject> players) {
        Selector s = new Selector(label);
        for (JSONObject p : players) {
            s.add(ApiClient.s(p, "id"), playerDetail(p));
        }
        return s;
    }

    // ---------- shared small helpers ----------
    static String trim(EditText field) {
        return field.getText().toString().trim();
    }
    /** Real calendar date in year-month-day form, the exact
     *  form the field label and hint tell the member. */
    static boolean validDateText(String value) {
        if (value == null
                || !value.matches("\\d{4}-\\d{2}-\\d{2}")) {
            return false;
        }
        int year = Integer.parseInt(value.substring(0, 4));
        int month = Integer.parseInt(value.substring(5, 7));
        int day = Integer.parseInt(value.substring(8, 10));
        if (month < 1 || month > 12 || day < 1) return false;
        int[] days = {31, 28, 31, 30, 31, 30, 31, 31, 30, 31,
            30, 31};
        int max = days[month - 1];
        if (month == 2 && (year % 4 == 0
                && (year % 100 != 0 || year % 400 == 0))) {
            max = 29;
        }
        return day <= max;
    }
    /** 24-hour time, hour:minute, as told at the field. */
    static boolean validTimeText(String value) {
        return value != null && value.matches(
            "([01]\\d|2[0-3]):[0-5]\\d");
    }
    /** Announce the error where the member stands, then move
     *  screen-reader focus to the field that needs fixing.
     *  The delay grows with the message so the error finishes
     *  speaking before the field label speaks over it. */
    static void fieldError(Ui.Screen screen, View field,
                           String message) {
        screen.err(message);
        long delay = Math.min(3500L,
            800L + 40L * message.length());
        Ui.focusForAccessibility(field, delay);
    }
    static int parsePositive(EditText field) {
        try {
            int value = Integer.parseInt(trim(field));
            return value > 0 ? value : -1;
        } catch (Exception e) {
            return -1;
        }
    }
    interface LookupDone { void run(String name, String email); }

    /** Event rules text, whichever field name the server uses. */
    static String eventRules(JSONObject e) {
        String rules = ApiClient.s(e, "rules");
        if (rules.isEmpty()) rules = ApiClient.s(e, "rulesDescription");
        return rules;
    }
    /** Rain adjustment note, whichever field name the server uses. */
    static String rainNote(JSONObject m) {
        String note = ApiClient.s(m, "rainNote");
        if (note.isEmpty()) note = ApiClient.s(m, "rainAdjustmentNote");
        if (note.isEmpty()) note = ApiClient.s(m, "adjustmentNote");
        return note;
    }
    /** Automatic match summary from the API, either field name,
     *  on the match object or beside it in the detail response. */
    static String summaryText(JSONObject data, JSONObject m) {
        String summary = ApiClient.s(m, "summaryText");
        if (summary.isEmpty()) summary = ApiClient.s(m, "summary");
        if (summary.isEmpty()) summary = ApiClient.s(data, "summaryText");
        if (summary.isEmpty()) summary = ApiClient.s(data, "summary");
        return summary.trim();
    }
    /**
     * Summary as shown and copied: the automatic summary with the
     * manager final description and the saved Player of the
     * Match appended when they are not already part of the
     * summary text.
     */
    static String fullSummary(JSONObject data, JSONObject m) {
        String summary = summaryText(data, m);
        String finale = ApiClient.s(m, "endDescription").trim();
        String out;
        if (finale.isEmpty()) out = summary;
        else if (summary.isEmpty()) out = finale;
        else if (summary.contains(finale)) out = summary;
        else out = summary + "\n" + finale;
        JSONObject award = awardObject(data, m, "playerOfMatch");
        String awardText = awardLine("Player of the Match", award);
        boolean already = out.contains("Player of the Match")
            && out.contains(awardSavedName(award));
        if (!awardText.isEmpty() && !already) {
            out = out.isEmpty() ? awardText : out + "\n" + awardText;
        }
        return out;
    }
    static double nrrValue(JSONObject team) {
        if (team == null) return 0;
        Object raw = team.opt("netRunRate");
        if (raw instanceof Number) return ((Number) raw).doubleValue();
        try {
            return Double.parseDouble(String.valueOf(raw));
        } catch (Exception e) {
            return 0;
        }
    }
    /** Net run rate spoken with its sign, for example plus 0.250. */
    static String nrrText(JSONObject team) {
        Object raw = team == null ? null : team.opt("netRunRate");
        if (raw == null || "null".equals(String.valueOf(raw))) {
            return "net run rate 0.000";
        }
        double value = nrrValue(team);
        String sign = value > 0 ? "plus " : value < 0 ? "minus " : "";
        return "net run rate " + sign
            + String.format(java.util.Locale.US, "%.3f",
                Math.abs(value));
    }

    // ---------- tournament stats and facts ----------
    /**
     * Stats section on the event screen, from the API "stats"
     * object: mostRuns, mostWickets, highestScore, bestBowling,
     * mostFours and mostSixes (each {name, team, value/detail}),
     * plus playerStats[] and teamStats[] rows. Every fact and
     * every player/team row is ONE addLine, so TalkBack speaks
     * the whole row in one swipe. Missing stats (older server)
     * show nothing; missing fields, string numbers and plain
     * string entries are all handled without empty rows.
     */
    private static void addStatsSection(MainActivity act,
            LinearLayout body, JSONObject data) {
        Object raw = data == null ? null : data.opt("stats");
        if (raw == null || JSONObject.NULL.equals(raw)) {
            raw = ApiClient.obj(data, "event").opt("stats");
        }
        if (raw == null || JSONObject.NULL.equals(raw)) return;
        addSub(act, body, "Tournament stats and facts");
        if (raw instanceof String) {
            String text = statString(raw);
            addLine(act, body, text.isEmpty()
                ? "No tournament stats yet." : text);
            return;
        }
        if (!(raw instanceof JSONObject)) {
            addLine(act, body, "No tournament stats yet.");
            return;
        }
        JSONObject stats = (JSONObject) raw;
        boolean any = false;
        any |= addFact(act, body, "Most runs",
            stats.opt("mostRuns"), "runs", "runs");
        any |= addFact(act, body, "Most wickets",
            stats.opt("mostWickets"), "wickets", "wickets");
        any |= addFact(act, body, "Highest score",
            stats.opt("highestScore"), "runs", "score", "runs");
        any |= addFact(act, body, "Best bowling",
            stats.opt("bestBowling"), "wickets", "wickets");
        any |= addFact(act, body, "Most fours",
            stats.opt("mostFours"), "fours", "fours");
        any |= addFact(act, body, "Most sixes",
            stats.opt("mostSixes"), "sixes", "sixes");
        JSONArray facts = ApiClient.arr(stats, "facts");
        for (int idx = 0; idx < facts.length(); idx++) {
            Object fact = facts.opt(idx);
            String line = "";
            if (fact instanceof JSONObject) {
                JSONObject f = (JSONObject) fact;
                String label = firstStatText(f,
                    "label", "title", "heading");
                line = factLine(label.isEmpty() ? "Fact" : label,
                    f, "");
            } else {
                line = statString(fact);
            }
            if (!line.isEmpty()) {
                addLine(act, body, line);
                any = true;
            }
        }
        List<String> players = statLines(
            ApiClient.arr(stats, "playerStats"), true);
        if (!players.isEmpty()) {
            addSub(act, body, "Player statistics");
            for (String line : players) addLine(act, body, line);
            any = true;
        }
        List<String> teams = statLines(
            ApiClient.arr(stats, "teamStats"), false);
        if (!teams.isEmpty()) {
            addSub(act, body, "Team statistics");
            for (String line : teams) addLine(act, body, line);
            any = true;
        }
        if (!any) addLine(act, body, "No tournament stats yet.");
    }
    private static boolean addFact(MainActivity act,
            LinearLayout body, String label, Object raw,
            String unit, String... valueKeys) {
        String line = factLine(label, raw, unit, valueKeys);
        if (line.isEmpty()) return false;
        addLine(act, body, line);
        return true;
    }
    private static List<String> statLines(JSONArray rows,
                                          boolean player) {
        List<String> lines = new ArrayList<String>();
        for (int idx = 0; idx < rows.length(); idx++) {
            String line = player ? playerStatLine(rows.opt(idx))
                                 : teamStatLine(rows.opt(idx));
            if (!line.isEmpty()) lines.add(line);
        }
        return lines;
    }
    /** One fact as one spoken line; "" when there is no fact. */
    static String factLine(String label, Object raw, String unit,
                           String... valueKeys) {
        if (raw == null || JSONObject.NULL.equals(raw)) return "";
        if (raw instanceof String) {
            String text = statString(raw);
            if (text.isEmpty()) return "";
            return text.regionMatches(true, 0, label, 0,
                    label.length())
                ? text : label + ": " + text;
        }
        if (raw instanceof Number) {
            return label + ": total " + statString(raw)
                + (unit.isEmpty() ? "" : " " + unit);
        }
        if (!(raw instanceof JSONObject)) return "";
        JSONObject f = (JSONObject) raw;
        String name = firstStatText(f, "name", "playerName",
            "player");
        String team = firstStatText(f, "team", "teamName");
        // Only this fact's own value field: a mostFours object
        // that also carries runs must not speak runs as fours.
        String[] keys = new String[valueKeys.length + 2];
        keys[0] = "value";
        System.arraycopy(valueKeys, 0, keys, 1, valueKeys.length);
        keys[keys.length - 1] = "total";
        String value = firstStatText(f, keys);
        String detail = firstStatText(f, "detail", "text",
            "description", "note");
        // Best bowling given as wickets + runs given, with no
        // ready detail, reads as one clear phrase.
        String conceded = firstStatText(f, "runsConceded",
            "runsGiven");
        if (detail.isEmpty() && !value.isEmpty()
                && !conceded.isEmpty()
                && "wickets".equals(unit)) {
            detail = "Total " + value + " wickets for total "
                + conceded + " runs";
            value = "";
        }
        if (name.isEmpty() && team.isEmpty() && value.isEmpty()
                && detail.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(label).append(": ");
        appendStat(sb, name);
        if (!team.equals(name)) appendStat(sb, team);
        // A detail that already starts with the value (for
        // example "250 runs in 4 innings") replaces it, so the
        // number is not spoken twice.
        if (!value.isEmpty() && !detail.startsWith(value)) {
            appendStat(sb, isNumeric(value)
                ? "total " + formatStatNumber(value)
                    + (unit.isEmpty() ? "" : " " + unit)
                : value);
        }
        String balls = firstStatText(f, "balls", "ballsFaced");
        if (!balls.isEmpty() && !detail.contains(balls)) {
            appendStat(sb, "in total " + balls + " balls");
        }
        String against = firstStatText(f, "against", "opponent",
            "versus");
        if (!against.isEmpty() && !detail.contains(against)) {
            appendStat(sb, "against " + against);
        }
        if (!detail.isEmpty()) {
            if (sb.length() > label.length() + 2) sb.append(". ");
            sb.append(detail);
            char last = detail.charAt(detail.length() - 1);
            if (last != '.' && last != '!' && last != '?') {
                sb.append('.');
            }
        }
        return sb.toString();
    }
    /** One playerStats row as one spoken line; "" to skip it. */
    static String playerStatLine(Object raw) {
        if (raw instanceof String) return statString(raw);
        if (!(raw instanceof JSONObject)) return "";
        JSONObject p = (JSONObject) raw;
        String name = firstStatText(p, "name", "playerName",
            "player");
        String detail = firstStatText(p, "detail", "text",
            "summary", "description");
        if (name.isEmpty()) return detail;
        String category = firstStatText(p, "category");
        StringBuilder sb = new StringBuilder(name);
        if (!category.isEmpty()) sb.append(' ').append(category);
        appendStat(sb, firstStatText(p, "team", "teamName"));
        appendTotal(sb, p, "match", "matches",
            "matches", "matchesPlayed", "played");
        appendTotal(sb, p, "innings", "innings", "innings");
        appendTotal(sb, p, "run", "runs", "runs");
        appendTotal(sb, p, "ball", "balls",
            "balls", "ballsFaced");
        appendScore(sb, p, "highest score",
            "highestScore", "highScore", "bestScore");
        appendTotal(sb, p, "four", "fours", "fours");
        appendTotal(sb, p, "six", "sixes", "sixes");
        appendTotal(sb, p, "fifty", "fifties", "fifties");
        appendTotal(sb, p, "hundred", "hundreds",
            "hundreds", "centuries");
        appendTotal(sb, p, "not out", "not outs",
            "notOuts", "notOut");
        appendLabelled(sb, p, "batting average",
            "battingAverage", "average");
        appendLabelled(sb, p, "strike rate", "strikeRate");
        appendTotal(sb, p, "wicket", "wickets", "wickets");
        String overs = firstStatText(p, "overs", "oversBowled",
            "oversText");
        if (!overs.isEmpty()) {
            appendStat(sb, overs.contains("over") ? overs
                : "overs " + spokenDecimal(overs));
        }
        appendTotal(sb, p, "run given", "runs given",
            "runsConceded", "runsGiven");
        appendScore(sb, p, "best bowling",
            "bestBowling", "bestBowlingFigures");
        appendLabelled(sb, p, "bowling average",
            "bowlingAverage");
        appendLabelled(sb, p, "economy",
            "economy", "economyRate");
        appendTotal(sb, p, "catch", "catches", "catches");
        appendTotal(sb, p, "stumping", "stumpings", "stumpings");
        appendTotal(sb, p, "run out", "run outs",
            "runOuts", "runOut");
        appendDetail(sb, detail);
        return sb.toString();
    }
    /** One teamStats row as one spoken line; "" to skip it. */
    static String teamStatLine(Object raw) {
        if (raw instanceof String) return statString(raw);
        if (!(raw instanceof JSONObject)) return "";
        JSONObject t = (JSONObject) raw;
        String name = firstStatText(t, "name", "teamName", "team");
        String detail = firstStatText(t, "detail", "text",
            "summary", "description");
        if (name.isEmpty()) return detail;
        StringBuilder sb = new StringBuilder(name);
        appendAfter(sb, t, "played",
            "played", "matches", "matchesPlayed");
        appendAfter(sb, t, "won", "won", "wins");
        appendAfter(sb, t, "lost", "lost", "losses");
        appendAfter(sb, t, "tied", "tied", "ties");
        appendAfter(sb, t, "no result",
            "noResult", "noResults");
        appendTotal(sb, t, "point", "points", "points");
        if (!firstStatText(t, "netRunRate").isEmpty()) {
            appendStat(sb, nrrText(t));
        } else {
            appendLabelled(sb, t, "net run rate", "nrr");
        }
        appendTotal(sb, t, "run scored", "runs scored",
            "runsFor", "runsScored", "totalRuns", "runs");
        appendTotal(sb, t, "wicket taken", "wickets taken",
            "wicketsTaken", "wickets");
        appendTotal(sb, t, "run conceded", "runs conceded",
            "runsAgainst", "runsConceded");
        appendScore(sb, t, "highest score",
            "highestScore", "highestTotal", "bestTotal");
        appendScore(sb, t, "lowest score",
            "lowestScore", "lowestTotal");
        appendTotal(sb, t, "four", "fours", "fours");
        appendTotal(sb, t, "six", "sixes", "sixes");
        appendDetail(sb, detail);
        return sb.toString();
    }
    /** Any JSON value as clean text; numbers lose a trailing .0. */
    static String statString(Object raw) {
        if (raw == null || JSONObject.NULL.equals(raw)) return "";
        if (raw instanceof Number) {
            return formatStatNumber(String.valueOf(
                ((Number) raw).doubleValue()));
        }
        if (raw instanceof Boolean
                || raw instanceof JSONObject
                || raw instanceof JSONArray) return "";
        String text = String.valueOf(raw).trim();
        return "null".equals(text) ? "" : text;
    }
    private static String firstStatText(JSONObject o,
                                        String... keys) {
        if (o == null) return "";
        for (String key : keys) {
            String value = statString(o.opt(key));
            if (!value.isEmpty()) return value;
        }
        return "";
    }
    private static boolean isNumeric(String value) {
        return value != null
            && value.matches("-?\\d+(\\.\\d+)?");
    }
    private static String formatStatNumber(String value) {
        try {
            double number = Double.parseDouble(value);
            if (number == Math.floor(number)
                    && Math.abs(number) < 1e15) {
                return String.valueOf((long) number);
            }
            String text = String.valueOf(number);
            return text;
        } catch (Exception e) {
            return value;
        }
    }
    private static String spokenDecimal(String value) {
        return formatStatNumber(value).replace(".", " point ")
            .replace("-", "minus ");
    }
    private static void appendStat(StringBuilder sb, String part) {
        if (part == null || part.isEmpty()) return;
        if (sb.length() > 0
                && sb.charAt(sb.length() - 1) != ' ') {
            sb.append(", ");
        }
        sb.append(part);
    }
    /** "total 250 runs", only when the field is present. */
    private static void appendTotal(StringBuilder sb, JSONObject o,
            String singular, String plural, String... keys) {
        String value = firstStatText(o, keys);
        if (value.isEmpty()) return;
        if (isNumeric(value)) {
            double number = Double.parseDouble(value);
            appendStat(sb, "total " + formatStatNumber(value)
                + " " + (Math.abs(number) == 1 ? singular : plural));
        } else if (value.contains(singular)
                || value.contains(plural)) {
            appendStat(sb, value);
        } else {
            appendStat(sb, value + " " + plural);
        }
    }
    /** "won total 3", the points-table phrasing, when present. */
    private static void appendAfter(StringBuilder sb, JSONObject o,
            String word, String... keys) {
        String value = firstStatText(o, keys);
        if (value.isEmpty()) return;
        appendStat(sb, word + (isNumeric(value)
            ? " total " + formatStatNumber(value) : " " + value));
    }
    /** "batting average 45 point 5", only when present. */
    private static void appendLabelled(StringBuilder sb,
            JSONObject o, String label, String... keys) {
        String value = firstStatText(o, keys);
        if (value.isEmpty()) return;
        appendStat(sb, label + " " + (isNumeric(value)
            ? spokenDecimal(value) : value));
    }
    /** "highest score total 85 runs" / "best bowling 4 for 20". */
    private static void appendScore(StringBuilder sb, JSONObject o,
            String label, String... keys) {
        String value = firstStatText(o, keys);
        if (value.isEmpty()) return;
        if (!isNumeric(value)) {
            appendStat(sb, label + " " + value);
        } else if ("best bowling".equals(label)) {
            appendStat(sb, label + " total "
                + formatStatNumber(value) + " wickets");
        } else {
            appendStat(sb, label + " total "
                + formatStatNumber(value) + " runs");
        }
    }
    private static void appendDetail(StringBuilder sb,
                                     String detail) {
        if (detail.isEmpty() || sb.toString().contains(detail)) {
            return;
        }
        sb.append(". ").append(detail);
        char last = detail.charAt(detail.length() - 1);
        if (last != '.' && last != '!' && last != '?') sb.append('.');
    }

    /**
     * Check one manager email with the server and hand back the
     * member name for spoken confirmation before anything is added.
     * POST /api/cricket/manager-lookup {email} -> {name, email}.
     */
    static void lookupManager(final MainActivity act,
            final Ui.Screen screen, final Button checkBtn,
            final String email, final LookupDone done) {
        screen.busy(checkBtn, true);
        ApiClient.post(act, "/api/cricket/manager-lookup",
            ApiClient.body("email", email),
            new ApiClient.Callback() {
                public void onOk(JSONObject out) {
                    if (!act.isCurrent(screen)) return;
                    screen.busy(checkBtn, false);
                    String foundEmail = ApiClient.s(out, "email");
                    if (foundEmail.isEmpty()) foundEmail = email;
                    String foundName = ApiClient.s(out, "name");
                    if (foundName.isEmpty()) {
                        screen.err("No approved BCW member was found "
                            + "for that email.");
                        return;
                    }
                    done.run(foundName, foundEmail);
                }
                public void onError(ApiClient.ApiException e) {
                    if (!act.isCurrent(screen)) return;
                    screen.busy(checkBtn, false);
                    screen.err(e.getMessage());
                }
            });
    }

    // ---------- ball commentary editor (latest or any ball) ----------
    static final String[] SIGHTED_SHORT_PHRASES = {
        "Beautiful shot!", "Excellent bowling.", "What a catch!",
        "Appeal for LBW!", "Boundary! The ball races away.",
        "Well run between the wickets.", "Dot ball, pressure builds.",
        "The crowd is cheering."
    };
    static final String[] SIGHTED_LONG_PHRASES = {
        "That was a beautifully timed shot, and the fielding side "
            + "is suddenly under real pressure.",
        "Excellent bowling, keeping the batter quiet and building "
            + "pressure ball after ball.",
        "What a catch! That could be the moment that changes "
            + "the whole match.",
        "The batters are running hard between the wickets and "
            + "keeping the scoreboard moving."
    };
    static final String[] BLIND_SHORT_PHRASES = {
        "Beautiful shot!", "Excellent bowling.", "What a catch!",
        "The batter heard that early and played it well.",
        "Good call from the bowler.", "Well run with the runner.",
        "The fielders are listening and alert.",
        "Boundary! The ball races away."
    };
    static final String[] BLIND_LONG_PHRASES = {
        "The batter listened carefully to the sound of the ball "
            + "and timed that shot beautifully.",
        "Excellent bowling, with a clear Ready and Play call, "
            + "and the pressure is building on the batting side.",
        "What a catch! The fielder judged the sound of the ball "
            + "perfectly and held on.",
        "The runner and batter worked together very well, and "
            + "those runs keep the scoreboard moving."
    };

    /** Insert a phrase where the scorer is writing (at the cursor). */
    static void insertPhrase(EditText field, String phrase) {
        String text = field.getText().toString();
        int start = field.getSelectionStart();
        int end = field.getSelectionEnd();
        if (start < 0 || start > text.length()) start = text.length();
        if (end < start || end > text.length()) end = start;
        String before = text.substring(0, start);
        String after = text.substring(end);
        String insert = phrase;
        if (!before.isEmpty() && !before.endsWith(" ")
                && !before.endsWith("\n")) {
            insert = " " + insert;
        }
        if (!after.isEmpty() && !after.startsWith(" ")
                && !after.startsWith("\n")) {
            insert = insert + " ";
        }
        field.setText(before + insert + after);
        int cursor = before.length() + insert.length();
        try { field.setSelection(cursor); } catch (Exception ignored) {}
    }

    /**
     * Commentary controls for one ball, added to the current screen:
     * automatic commentary line, editable extra commentary, ready
     * phrases inserted at the cursor, a preview button that speaks
     * the full commentary, and Save. Used inline for the latest ball
     * on the scorer screen and as its own screen for any ball.
     */
    static void addCommentaryEditor(final MainActivity act,
            final Ui.Screen screen, final String matchId,
            final JSONObject ball, final Runnable afterSave) {
        addCommentaryEditor(act, screen, matchId, ball, afterSave,
            "blind");
    }
    static void addCommentaryEditor(final MainActivity act,
            final Ui.Screen screen, final String matchId,
            final JSONObject ball, final Runnable afterSave,
            final String matchType) {
        final String ballId = ApiClient.s(ball, "id");
        final String auto = ApiClient.s(ball, "commentary");
        if (!auto.isEmpty()) screen.line(auto);
        final EditText custom = screen.field(
            "Your commentary for this ball, optional",
            Ui.INPUT_MULTILINE,
            "Write short extra commentary, or use a ready phrase "
            + "below. It is added after the automatic commentary.");
        custom.setText(ApiClient.s(ball, "customCommentary"));
        try {
            custom.setSelection(custom.getText().length());
        } catch (Exception ignored) {}
        boolean blind = !"open".equals(matchType);
        String[][] groups = blind
            ? new String[][] {BLIND_SHORT_PHRASES, BLIND_LONG_PHRASES}
            : new String[][] {SIGHTED_SHORT_PHRASES,
                SIGHTED_LONG_PHRASES};
        String[] groupNames = {"Short ready phrases",
            "Long ready phrases"};
        for (int g = 0; g < groups.length; g++) {
            screen.subheading(groupNames[g]);
            screen.hint("Tap a phrase to insert it where you are "
                + "writing in the commentary box.");
            for (int idx = 0; idx < groups[g].length; idx++) {
                final String phrase = groups[g][idx];
                screen.button("Insert phrase: " + phrase,
                    new Ui.Action() {
                    public void run() {
                        insertPhrase(custom, phrase);
                        screen.announce("Inserted: " + phrase);
                    }
                });
            }
        }
        final TextView preview = screen.line("Preview: "
            + fullCommentary(auto, trim(custom)));
        screen.button("Preview full commentary", new Ui.Action() {
            public void run() {
                String full = fullCommentary(auto, trim(custom));
                preview.setText("Preview: " + full);
                screen.announce(full);
            }
        });
        final Button[] save = new Button[1];
        save[0] = screen.button("Save commentary", new Ui.Action() {
            public void run() {
                if (ballId.isEmpty()) {
                    screen.err("This ball could not be identified. "
                        + "Refresh and try again.");
                    return;
                }
                screen.busy(save[0], true);
                ApiClient.post(act, "/api/cricket/matches/"
                    + ApiClient.enc(matchId) + "/balls/"
                    + ApiClient.enc(ballId) + "/commentary",
                    ApiClient.body("customCommentary", trim(custom)),
                    new ApiClient.Callback() {
                        public void onOk(JSONObject out) {
                            if (!act.isCurrent(screen)) return;
                            screen.busy(save[0], false);
                            if (afterSave != null) afterSave.run();
                        }
                        public void onError(ApiClient.ApiException e) {
                            if (!act.isCurrent(screen)) return;
                            screen.busy(save[0], false);
                            screen.err(e.getMessage());
                        }
                    });
            }
        });
    }
    static String fullCommentary(String auto, String custom) {
        String a = auto == null ? "" : auto.trim();
        String c = custom == null ? "" : custom.trim();
        if (a.isEmpty()) return c;
        if (c.isEmpty()) return a;
        return a + " " + c;
    }

    /** Own screen to edit the commentary of any one ball. */
    public static Ui.Screen commentaryScreen(final MainActivity act,
            final String matchId, final JSONObject ball) {
        return commentaryScreen(act, matchId, ball, "blind");
    }
    public static Ui.Screen commentaryScreen(final MainActivity act,
            final String matchId, final JSONObject ball,
            final String matchType) {
        final Ui.Screen screen = new Ui.Screen(act, "Ball commentary");
        screen.hint("Edit the extra commentary for this ball. "
            + "The automatic commentary stays as it is.");
        addCommentaryEditor(act, screen, matchId, ball, new Runnable() {
            public void run() {
                act.navBack();
                act.announceCurrent("Commentary saved.");
            }
        }, matchType);
        backButton(act, screen);
        return screen;
    }

    /** Reload match detail, then show the scorer screen refreshed. */
    static void refreshScorer(final MainActivity act,
            final Ui.Screen from, final String matchId,
            final String announce) {
        ApiClient.get(act, "/api/cricket/matches/"
            + ApiClient.enc(matchId), true,
            new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    if (!act.isCurrent(from)) return;
                    act.replaceCurrent(ballForm(act, data));
                    if (announce != null && !announce.isEmpty()) {
                        act.announceCurrent(announce);
                    }
                }
                public void onError(ApiClient.ApiException e) {
                    if (!act.isCurrent(from)) return;
                    act.replaceCurrent(match(act, matchId));
                    act.announceCurrent("Saved, but the scorer screen "
                        + "could not refresh. " + e.getMessage());
                }
            });
    }


    // ---------- manager: schedule / reschedule / delayed ----------
    public static Ui.Screen scheduleScreen(final MainActivity act,
            final JSONObject data) {
        final JSONObject m = ApiClient.obj(data, "match");
        final String matchId = ApiClient.s(m, "id");
        final Ui.Screen screen = new Ui.Screen(act,
            "Change match schedule");
        screen.line(matchLabel(m));
        screen.hint("Change the stage, date, time, venue or overs. "
            + "Stage can change only before the match starts. "
            + "Write the reason in the schedule note, for example "
            + "rain delay, so everyone can hear why it changed.");
        final Selector stage = stageSelector(
            ApiClient.s(m, "stage"));
        stage.attach(screen);
        final Selector format = formatSelector(
            ApiClient.s(m, "format"), ApiClient.s(m, "matchType"));
        format.attach(screen);
        final EditText date = screen.field("Match date",
            Ui.INPUT_TEXT, "Example: 2026-12-25");
        date.setText(ApiClient.s(m, "date"));
        final EditText time = screen.field("Match time",
            Ui.INPUT_TEXT, "Example: 10:00");
        time.setText(ApiClient.s(m, "time"));
        final EditText venue = screen.field("Venue", Ui.INPUT_TEXT);
        venue.setText(ApiClient.s(m, "venue"));
        final EditText overs = screen.field(
            "Custom overs, only for Custom format", Ui.INPUT_NUMBER);
        overs.setText(String.valueOf(ApiClient.i(m, "overs") > 0
            ? ApiClient.i(m, "overs") : 20));
        final EditText note = screen.field(
            "Schedule note, delay or change reason",
            Ui.INPUT_MULTILINE,
            "Example: Delayed by rain. New start time will be "
            + "announced.");
        note.setText(ApiClient.s(m, "scheduleNote"));
        final Button[] save = new Button[1];
        save[0] = screen.button("Save schedule", new Ui.Action() {
            public void run() {
                if (trim(date).isEmpty() || trim(time).isEmpty()) {
                    screen.err("Write the match date and time.");
                    return;
                }
                int oversValue = oversForFormat(format.id(),
                    ApiClient.s(m, "matchType"), parsePositive(overs));
                if (oversValue < 1 || oversValue > 50) {
                    screen.err("For Custom format, write overs "
                        + "between total 1 and total 50.");
                    return;
                }
                screen.busy(save[0], true);
                ApiClient.post(act, "/api/cricket/matches/"
                    + ApiClient.enc(matchId) + "/schedule",
                    ApiClient.body(
                        "date", trim(date),
                        "time", trim(time),
                        "venue", trim(venue),
                        "overs", oversValue,
                        "format", format.id(),
                        "stage", stage.id(),
                        "scheduleNote", trim(note)),
                    new ApiClient.Callback() {
                        public void onOk(JSONObject out) {
                            if (!act.isCurrent(screen)) return;
                            act.navBack();
                            String message = ApiClient.s(out, "message");
                            act.announceCurrent(message.isEmpty()
                                ? "Schedule saved." : message);
                        }
                        public void onError(ApiClient.ApiException ex) {
                            if (!act.isCurrent(screen)) return;
                            screen.busy(save[0], false);
                            screen.err(ex.getMessage());
                        }
                    });
            }
        });
        backButton(act, screen);
        return screen;
    }

    // ---------- manager: substitute fielder note ----------
    public static Ui.Screen substituteScreen(final MainActivity act,
            final JSONObject data) {
        final JSONObject m = ApiClient.obj(data, "match");
        final String matchId = ApiClient.s(m, "id");
        final Ui.Screen screen = new Ui.Screen(act,
            "Substitute fielder note");
        screen.line(matchLabel(m));
        screen.hint("Write who is fielding as substitute and for "
            + "whom, for example: Ali is fielding for Ahmed "
            + "because Ahmed is injured. Leave it empty and save "
            + "to clear the note.");
        final EditText note = screen.field("Substitute fielder note",
            Ui.INPUT_MULTILINE);
        note.setText(ApiClient.s(m, "substituteNote"));
        final Button[] save = new Button[1];
        save[0] = screen.button("Save substitute note",
            new Ui.Action() {
                public void run() {
                    screen.busy(save[0], true);
                    ApiClient.post(act, "/api/cricket/matches/"
                        + ApiClient.enc(matchId) + "/control",
                        ApiClient.body("action", "substitute",
                            "note", trim(note),
                            "description", trim(note)),
                        new ApiClient.Callback() {
                            public void onOk(JSONObject out) {
                                if (!act.isCurrent(screen)) return;
                                act.navBack();
                                String message =
                                    ApiClient.s(out, "message");
                                act.announceCurrent(message.isEmpty()
                                    ? "Substitute note saved."
                                    : message);
                            }
                            public void onError(
                                    ApiClient.ApiException ex) {
                                if (!act.isCurrent(screen)) return;
                                screen.busy(save[0], false);
                                screen.err(ex.getMessage());
                            }
                        });
                }
            });
        backButton(act, screen);
        return screen;
    }

    // ---------- manager: rain adjustment ----------
    public static Ui.Screen rainScreen(final MainActivity act,
            final JSONObject data) {
        final JSONObject m = ApiClient.obj(data, "match");
        final String matchId = ApiClient.s(m, "id");
        final Ui.Screen screen = new Ui.Screen(act, "Rain adjustment");
        screen.line(matchLabel(m));
        screen.hint("Use this when rain or another stoppage changes "
            + "the match. Write the adjusted overs and the adjusted "
            + "target, with a short note explaining the change. "
            + "Everyone can hear the adjusted target and note on "
            + "the match screen. Leave the target empty if there "
            + "is no adjusted target yet.");
        final EditText overs = screen.field("Adjusted overs",
            Ui.INPUT_NUMBER,
            "Total overs for the innings after the adjustment, "
            + "for example 15.");
        int currentOvers = ApiClient.i(m, "adjustedOvers") > 0
            ? ApiClient.i(m, "adjustedOvers")
            : ApiClient.i(m, "overs");
        overs.setText(currentOvers > 0
            ? String.valueOf(currentOvers) : "");
        final EditText target = screen.field(
            "Adjusted target runs, optional", Ui.INPUT_NUMBER,
            "Runs needed to win after the adjustment, "
            + "for example 120.");
        if (ApiClient.i(m, "adjustedTarget") > 0) {
            target.setText(String.valueOf(
                ApiClient.i(m, "adjustedTarget")));
        }
        final EditText note = screen.field("Rain adjustment note",
            Ui.INPUT_MULTILINE,
            "Example: Rain stopped play for one hour. "
            + "Second innings reduced, target revised.");
        note.setText(rainNote(m));
        final Button[] save = new Button[1];
        save[0] = screen.button("Save rain adjustment",
            new Ui.Action() {
                public void run() {
                    int oversValue = parsePositive(overs);
                    if (oversValue < 1) {
                        screen.err("Write adjusted overs as a "
                            + "number, for example 15.");
                        return;
                    }
                    int targetValue = 0;
                    if (!trim(target).isEmpty()) {
                        targetValue = parsePositive(target);
                        if (targetValue < 1) {
                            screen.err("Write the adjusted target "
                                + "as a number of runs, or leave "
                                + "it empty.");
                            return;
                        }
                    }
                    screen.busy(save[0], true);
                    ApiClient.post(act, "/api/cricket/matches/"
                        + ApiClient.enc(matchId) + "/control",
                        ApiClient.body(
                            "action", "rain_adjustment",
                            "adjustedOvers", oversValue,
                            "adjustedTarget", targetValue,
                            "note", trim(note)),
                        new ApiClient.Callback() {
                            public void onOk(JSONObject out) {
                                if (!act.isCurrent(screen)) return;
                                act.navBack();
                                String message =
                                    ApiClient.s(out, "message");
                                act.announceCurrent(message.isEmpty()
                                    ? "Rain adjustment saved."
                                    : message);
                            }
                            public void onError(
                                    ApiClient.ApiException ex) {
                                if (!act.isCurrent(screen)) return;
                                screen.busy(save[0], false);
                                screen.err(ex.getMessage());
                            }
                        });
                }
            });
        backButton(act, screen);
        return screen;
    }

    // ---------- manager: player awards ----------
    /**
     * Player of the Match and Player of the Tournament. Detail
     * responses carry playerOfMatch / playerOfTournament as
     * {playerId, name, reason, suggestedName or suggestion},
     * on the match/event object or beside it in the response.
     * The suggestion is shown until a manager saves a player;
     * the saved award is shown in the match summary and on
     * the event screen. Every award line, selector and button
     * is one TalkBack swipe stop with its state in the label.
     */
    static JSONObject awardObject(JSONObject data, JSONObject owner,
                                  String key) {
        JSONObject award = awardValue(owner, key);
        if (award.length() == 0) award = awardValue(data, key);
        return award;
    }
    private static JSONObject awardValue(JSONObject owner, String key) {
        if (owner == null) return new JSONObject();
        Object raw = owner.opt(key);
        if (raw instanceof JSONObject) return (JSONObject) raw;
        if (raw instanceof String) {
            String name = ((String) raw).trim();
            if (!name.isEmpty() && !"null".equals(name)) {
                return ApiClient.body("name", name);
            }
        }
        return new JSONObject();
    }
    static JSONObject categoryAward(JSONObject data, JSONObject e,
                                    String category) {
        JSONObject byCat = ApiClient.obj(data,
            "playerOfTournamentByCategory");
        if (byCat.length() == 0) {
            byCat = ApiClient.obj(e, "playerOfTournamentByCategory");
        }
        JSONObject award = ApiClient.obj(byCat, category);
        return award;
    }
    private static String awardSavedName(JSONObject award) {
        String name = ApiClient.s(award, "name").trim();
        if (name.isEmpty()) {
            name = ApiClient.s(award, "playerName").trim();
        }
        return name;
    }
    private static String awardSavedId(JSONObject award) {
        String id = ApiClient.s(award, "playerId").trim();
        if (id.isEmpty()) id = ApiClient.s(award, "id").trim();
        return id;
    }
    private static JSONObject awardSuggestionObject(JSONObject award) {
        JSONObject suggestion = ApiClient.obj(award, "suggestion");
        if (suggestion.length() == 0) {
            suggestion = ApiClient.obj(award, "suggested");
        }
        return suggestion;
    }
    private static String awardSuggestedName(JSONObject award) {
        String name = ApiClient.s(award, "suggestedName").trim();
        if (name.isEmpty()) {
            name = ApiClient.s(award, "suggestionName").trim();
        }
        if (name.isEmpty()) {
            name = ApiClient.s(award, "suggestedPlayerName").trim();
        }
        if (name.isEmpty() && award != null) {
            Object raw = award.opt("suggestion");
            if (raw instanceof String) name = ((String) raw).trim();
        }
        if (name.isEmpty() && award != null) {
            Object raw = award.opt("suggested");
            if (raw instanceof String) name = ((String) raw).trim();
        }
        if (name.isEmpty()) {
            name = awardSavedName(awardSuggestionObject(award));
        }
        return "null".equals(name) ? "" : name;
    }
    private static String awardSuggestedId(JSONObject award) {
        String id = ApiClient.s(award, "suggestedPlayerId").trim();
        if (id.isEmpty()) {
            id = ApiClient.s(award, "suggestionPlayerId").trim();
        }
        if (id.isEmpty()) {
            id = awardSavedId(awardSuggestionObject(award));
        }
        return id;
    }
    private static String awardSuggestedReason(JSONObject award) {
        String reason = ApiClient.s(award, "suggestedReason").trim();
        if (reason.isEmpty()) {
            reason = ApiClient.s(award, "suggestionReason").trim();
        }
        if (reason.isEmpty()) {
            reason = ApiClient.s(awardSuggestionObject(award),
                "reason").trim();
        }
        return reason;
    }
    /** Saved award as one spoken line, or empty when not saved. */
    static String awardLine(String title, JSONObject award) {
        String name = awardSavedName(award);
        if (name.isEmpty()) return "";
        String line = title + ": " + name;
        String reason = ApiClient.s(award, "reason").trim();
        if (!reason.isEmpty()) line += ". Reason: " + reason;
        return line;
    }
    /** Suggestion as one spoken line, only until a manager saves. */
    static String awardSuggestionLine(String title, JSONObject award) {
        if (!awardSavedName(award).isEmpty()) return "";
        String name = awardSuggestedName(award);
        if (name.isEmpty()) return "";
        String line = "Suggested " + title + ": " + name;
        String reason = awardSuggestedReason(award);
        if (!reason.isEmpty()) line += ". Reason: " + reason;
        return line + ". A manager can confirm this player "
            + "or choose another player.";
    }
    /** Award heading and lines on the event screen. */
    private static void addAwardLines(MainActivity act,
            LinearLayout body, String title, JSONObject award) {
        String saved = awardLine(title, award);
        String suggestion = awardSuggestionLine(title, award);
        if (saved.isEmpty() && suggestion.isEmpty()) return;
        addSub(act, body, title);
        if (!saved.isEmpty()) addLine(act, body, saved);
        if (!suggestion.isEmpty()) addLine(act, body, suggestion);
    }
    /** Manager button label carries the award state in one swipe. */
    private static String awardButtonLabel(String title,
                                           JSONObject award) {
        String saved = awardSavedName(award);
        if (!saved.isEmpty()) {
            return title + ", " + saved
                + ", change player or reason";
        }
        String suggested = awardSuggestedName(award);
        if (!suggested.isEmpty()) {
            return title + ", suggested " + suggested
                + ", confirm or choose and save";
        }
        return title + ", choose player and save";
    }
    private static void addAwardPlayer(List<JSONObject> players,
            List<String> labels, JSONObject player, String teamName) {
        if (player == null) return;
        String id = ApiClient.s(player, "id").trim();
        if (id.isEmpty()) id = ApiClient.s(player, "playerId").trim();
        String name = ApiClient.s(player, "name").trim();
        if (name.isEmpty()) {
            name = ApiClient.s(player, "playerName").trim();
        }
        if (id.isEmpty() || name.isEmpty()) return;
        for (JSONObject existing : players) {
            String existingId = ApiClient.s(existing, "id").trim();
            if (existingId.isEmpty()) {
                existingId = ApiClient.s(existing, "playerId").trim();
            }
            if (id.equals(existingId)) return;
        }
        String label = name;
        String team = teamName == null ? "" : teamName.trim();
        if (team.isEmpty()) {
            team = ApiClient.s(player, "teamName").trim();
        }
        if (!team.isEmpty()) label += ", " + team;
        String detail = playerDetail(player);
        if (!detail.equals(name)) {
            label = detail + (team.isEmpty() ? "" : ", " + team);
        }
        players.add(player);
        labels.add(label);
    }
    public static Ui.Screen playerOfMatchScreen(final MainActivity act,
            final JSONObject data) {
        final JSONObject m = ApiClient.obj(data, "match");
        final String matchId = ApiClient.s(m, "id");
        List<JSONObject> players = new ArrayList<JSONObject>();
        List<String> labels = new ArrayList<String>();
        for (JSONObject player : allPlayers(data)) {
            String team = "";
            if (ApiClient.s(m, "teamAId").equals(
                    ApiClient.s(player, "teamId"))) {
                team = ApiClient.s(m, "teamA");
            } else if (ApiClient.s(m, "teamBId").equals(
                    ApiClient.s(player, "teamId"))) {
                team = ApiClient.s(m, "teamB");
            }
            addAwardPlayer(players, labels, player, team);
        }
        if (players.isEmpty()) {
            JSONArray batting = ApiClient.arr(data, "battingCard");
            for (int idx = 0; idx < batting.length(); idx++) {
                addAwardPlayer(players, labels,
                    batting.optJSONObject(idx), "");
            }
            JSONArray bowling = ApiClient.arr(data, "bowlingCard");
            for (int idx = 0; idx < bowling.length(); idx++) {
                addAwardPlayer(players, labels,
                    bowling.optJSONObject(idx), "");
            }
        }
        return awardScreen(act, "Player of the Match", matchLabel(m),
            awardObject(data, m, "playerOfMatch"), players, labels,
            "/api/cricket/matches/" + ApiClient.enc(matchId)
                + "/control", true);
    }
    public static Ui.Screen playerOfTournamentScreen(
            final MainActivity act, final JSONObject data,
            final String category) {
        final JSONObject e = ApiClient.obj(data, "event");
        final String eventId = ApiClient.s(e, "id");
        List<JSONObject> players = new ArrayList<JSONObject>();
        List<String> labels = new ArrayList<String>();
        JSONArray teams = ApiClient.arr(data, "teams");
        for (int idx = 0; idx < teams.length(); idx++) {
            JSONObject team = teams.optJSONObject(idx);
            if (team == null) continue;
            JSONArray teamPlayers = ApiClient.arr(team, "players");
            for (int p = 0; p < teamPlayers.length(); p++) {
                JSONObject tp = teamPlayers.optJSONObject(p);
                if (tp != null && (category.isEmpty() || category.equals(
                        ApiClient.s(tp, "category")))) {
                    addAwardPlayer(players, labels, tp,
                        ApiClient.s(team, "name"));
                }
            }
        }
        for (JSONObject player : allPlayers(data)) {
            if (category.isEmpty() || category.equals(
                    ApiClient.s(player, "category"))) {
                addAwardPlayer(players, labels, player, "");
            }
        }
        return awardScreen(act,
            (category.isEmpty() ? "" : category + " ")
                + "Player of the Tournament",
            ApiClient.s(e, "name"),
            category.isEmpty()
                ? awardObject(data, e, "playerOfTournament")
                : categoryAward(data, e, category),
            players, labels,
            "/api/cricket/events/" + ApiClient.enc(eventId)
                + "/player-of-tournament", false, category);
    }
    private static Ui.Screen awardScreen(final MainActivity act,
            final String title, String context,
            final JSONObject award, List<JSONObject> players,
            List<String> labels, final String path,
            final boolean matchControl) {
        return awardScreen(act, title, context, award, players,
            labels, path, matchControl, "");
    }
    private static Ui.Screen awardScreen(final MainActivity act,
            final String title, String context,
            final JSONObject award, List<JSONObject> players,
            List<String> labels, final String path,
            final boolean matchControl, final String category) {
        final Ui.Screen screen = new Ui.Screen(act, title);
        if (context != null && !context.trim().isEmpty()) {
            screen.line(context.trim());
        }
        String saved = awardLine(title, award);
        if (!saved.isEmpty()) screen.line(saved);
        String suggestion = awardSuggestionLine(title, award);
        if (!suggestion.isEmpty()) screen.line(suggestion);
        screen.hint("Tap the player choice to change the player. "
            + "Write the reason if you want, then save. "
            + "Everyone can hear the saved " + title + ".");
        final Selector player = new Selector(title);
        player.add("", "Not chosen yet");
        for (int idx = 0; idx < players.size(); idx++) {
            JSONObject p = players.get(idx);
            String id = ApiClient.s(p, "id").trim();
            if (id.isEmpty()) id = ApiClient.s(p, "playerId").trim();
            player.add(id, labels.get(idx));
        }
        // Preselect the saved player, else the suggested
        // player, by id first and then by name.
        String savedId = awardSavedId(award);
        String suggestedId = awardSuggestedId(award);
        if (!savedId.isEmpty() && player.ids.contains(savedId)) {
            player.selectId(savedId);
        } else if (!suggestedId.isEmpty()
                && player.ids.contains(suggestedId)) {
            player.selectId(suggestedId);
        } else {
            String wanted = awardSavedName(award);
            if (wanted.isEmpty()) wanted = awardSuggestedName(award);
            for (int idx = 0; idx < players.size(); idx++) {
                String name = ApiClient.s(players.get(idx), "name")
                    .trim();
                if (name.isEmpty()) {
                    name = ApiClient.s(players.get(idx),
                        "playerName").trim();
                }
                if (!wanted.isEmpty()
                        && wanted.equalsIgnoreCase(name)) {
                    player.index = idx + 1;
                    break;
                }
            }
        }
        player.attach(screen);
        if (players.isEmpty()) {
            screen.line("No player list is available yet, so "
                + "this award cannot be saved yet.");
        }
        final EditText reason = screen.field(
            "Reason for this award, optional", Ui.INPUT_MULTILINE);
        String reasonText = ApiClient.s(award, "reason");
        if (reasonText.trim().isEmpty()) {
            reasonText = awardSuggestedReason(award);
        }
        reason.setText(reasonText);
        final Button[] save = new Button[1];
        save[0] = screen.button("Save " + title, new Ui.Action() {
            public void run() {
                if (player.id().isEmpty()) {
                    screen.err("Choose a player first. Tap the "
                        + title + " choice to change the player.");
                    return;
                }
                screen.busy(save[0], true);
                JSONObject body = matchControl
                    ? ApiClient.body("action", "player_of_match",
                        "playerId", player.id(),
                        "reason", trim(reason))
                    : ApiClient.body("playerId", player.id(),
                        "category", category,
                        "reason", trim(reason));
                ApiClient.post(act, path, body,
                    new ApiClient.Callback() {
                        public void onOk(JSONObject out) {
                            if (!act.isCurrent(screen)) return;
                            act.navBack();
                            String message =
                                ApiClient.s(out, "message");
                            act.announceCurrent(message.isEmpty()
                                ? title + " saved: "
                                    + player.name() + "."
                                : message);
                        }
                        public void onError(
                                ApiClient.ApiException ex) {
                            if (!act.isCurrent(screen)) return;
                            screen.busy(save[0], false);
                            screen.err(ex.getMessage());
                        }
                    });
            }
        });
        backButton(act, screen);
        return screen;
    }



    public static Ui.Screen matchUpdateScreen(final MainActivity act,
            final JSONObject data) {
        final JSONObject m = ApiClient.obj(data, "match");
        final String matchId = ApiClient.s(m, "id");
        final Ui.Screen screen = new Ui.Screen(act,
            "Match update and commentary");
        screen.line(matchLabel(m));
        screen.hint("This box is available before the match, "
            + "during play, at the innings break and after the "
            + "match. Use it for weather, ground condition, delay, "
            + "postponement, rescheduling, no result or cancellation, "
            + "always with the reason.");
        final Selector type = new Selector("Update type");
        String[][] types = {
            {"update", "General update or commentary"},
            {"weather", "Weather"}, {"ground", "Ground condition"},
            {"delay", "Delay"}, {"postpone", "Postpone"},
            {"reschedule", "Reschedule"},
            {"no_result", "No result"}, {"cancel", "Cancel match"}};
        for (String[] t : types) type.add(t[0], t[1]);
        type.attach(screen);
        final EditText update = screen.field(
            "Match update or commentary, with reason",
            Ui.INPUT_MULTILINE);
        update.setText(ApiClient.s(m, "latestUpdate"));
        final EditText weather = screen.field("Weather, optional",
            Ui.INPUT_TEXT);
        weather.setText(ApiClient.s(m, "weather"));
        final EditText ground = screen.field(
            "Ground condition, optional", Ui.INPUT_TEXT);
        ground.setText(ApiClient.s(m, "groundCondition"));
        final EditText date = screen.field(
            "New match date, optional", Ui.INPUT_TEXT,
            "Example: 2026-12-25");
        final EditText time = screen.field(
            "New match time, optional", Ui.INPUT_TEXT,
            "Example: 10:00");
        final Button[] save = new Button[1];
        save[0] = screen.button("Save match update", new Ui.Action() {
            public void run() {
                if (trim(update).isEmpty()) {
                    screen.err("Write the match update with reason.");
                    return;
                }
                screen.busy(save[0], true);
                ApiClient.post(act, "/api/cricket/matches/"
                    + ApiClient.enc(matchId) + "/control",
                    ApiClient.body("action", "match_update",
                        "updateType", type.id(),
                        "update", trim(update),
                        "weather", trim(weather),
                        "groundCondition", trim(ground),
                        "date", trim(date), "time", trim(time)),
                    new ApiClient.Callback() {
                        public void onOk(JSONObject out) {
                            act.replaceCurrent(match(act, matchId));
                            act.announceCurrent("Match update saved.");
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

    public static Ui.Screen endInningsScreen(final MainActivity act,
            final JSONObject data) {
        final JSONObject m = ApiClient.obj(data, "match");
        final String matchId = ApiClient.s(m, "id");
        final JSONObject inn = currentInnings(data);
        final Ui.Screen screen = new Ui.Screen(act,
            "End innings early");
        screen.line(matchLabel(m));
        screen.hint("Use this for rain, bad light or another agreed "
            + "reason. The description is optional. For the first "
            + "innings, write revised overs and target for the next "
            + "innings if they have changed. For the second innings, "
            + "a revised target decides the result.");
        final EditText description = screen.field(
            "Innings description, analysis or reason, optional",
            Ui.INPUT_MULTILINE);
        final EditText overs = screen.field(
            "Revised overs for next innings, optional",
            Ui.INPUT_NUMBER);
        final EditText target = screen.field(
            "Revised target, optional", Ui.INPUT_NUMBER);
        final Button[] save = new Button[1];
        save[0] = screen.button("End this innings now",
            new Ui.Action() {
            public void run() {
                JSONObject body = ApiClient.body("action", "end_innings",
                    "description", trim(description));
                try {
                    if (!trim(overs).isEmpty()) {
                        int value = parsePositive(overs);
                        if (value < 1 || value > 50) {
                            screen.err("Revised overs must be "
                                + "between total 1 and total 50.");
                            return;
                        }
                        body.put("revisedOvers", value);
                    }
                    if (!trim(target).isEmpty()) {
                        int value = parsePositive(target);
                        if (value < 1) {
                            screen.err("Write the revised target "
                                + "as a number.");
                            return;
                        }
                        body.put("revisedTarget", value);
                    }
                } catch (Exception e) {
                    screen.err("Could not prepare this change.");
                    return;
                }
                screen.busy(save[0], true);
                ApiClient.post(act, "/api/cricket/matches/"
                    + ApiClient.enc(matchId) + "/control", body,
                    new ApiClient.Callback() {
                        public void onOk(JSONObject out) {
                            act.replaceCurrent(match(act, matchId));
                            String message =
                                ApiClient.s(out, "message");
                            if (!message.isEmpty()) {
                                act.announceCurrent(message);
                            }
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
    public static Ui.Screen inningsDescriptionScreen(
            final MainActivity act, final JSONObject data) {
        final JSONObject m = ApiClient.obj(data, "match");
        final String matchId = ApiClient.s(m, "id");
        final JSONObject inn = currentInnings(data);
        final Ui.Screen screen = new Ui.Screen(act,
            "Innings description");
        screen.line(matchLabel(m));
        final EditText description = screen.field(
            "Innings description or analysis, optional",
            Ui.INPUT_MULTILINE);
        description.setText(ApiClient.s(inn, "endDescription"));
        final Button[] save = new Button[1];
        save[0] = screen.button("Save innings description",
            new Ui.Action() {
            public void run() {
                screen.busy(save[0], true);
                ApiClient.post(act, "/api/cricket/matches/"
                    + ApiClient.enc(matchId) + "/control",
                    ApiClient.body("action", "innings_description",
                        "inningsNumber", ApiClient.i(inn, "number"),
                        "description", trim(description)),
                    new ApiClient.Callback() {
                        public void onOk(JSONObject out) {
                            act.replaceCurrent(match(act, matchId));
                            act.announceCurrent(
                                "Innings description saved.");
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

    // ---------- manager: end / abandon / cancel / description ----------
    public static Ui.Screen endMatchScreen(final MainActivity act,
            final JSONObject data) {
        final JSONObject m = ApiClient.obj(data, "match");
        final String matchId = ApiClient.s(m, "id");
        final String status = ApiClient.s(m, "status");
        final boolean finished = "completed".equals(status)
            || "abandoned".equals(status)
            || "cancelled".equals(status);
        final Ui.Screen screen = new Ui.Screen(act, finished
            ? "Final description for match summary"
            : "End, abandon or cancel match");
        screen.line(matchLabel(m));
        if (!summaryText(data, m).isEmpty()) {
            screen.subheading("Automatic match summary");
            for (String part : summaryText(data, m).split("\n")) {
                if (!part.trim().isEmpty()) {
                    screen.line(part.trim());
                }
            }
        }
        screen.hint(finished
            ? "Write or correct the final description of how this "
                + "match ended. It is appended to the automatic "
                + "match summary, and everyone can hear and copy "
                + "it with the summary."
            : "Write the final description first, for example rain "
                + "stopped play and the match could not continue. "
                + "Then save only the description, appended to the "
                + "match summary, or abandon or cancel the match "
                + "with this description.");
        final EditText description = screen.field(
            "Final description", Ui.INPUT_MULTILINE);
        description.setText(ApiClient.s(m, "endDescription"));
        controlButton(act, screen, matchId, description, "describe",
            "Save final description, appended to summary", false);
        if (!finished) {
            controlButton(act, screen, matchId, description,
                "abandon", "Abandon match with this description",
                true);
            controlButton(act, screen, matchId, description,
                "cancel", "Cancel match with this description",
                true);
        }
        backButton(act, screen);
        return screen;
    }
    private static void controlButton(final MainActivity act,
            final Ui.Screen screen, final String matchId,
            final EditText description, final String action,
            final String label, final boolean confirmTwice) {
        final boolean[] confirm = {false};
        final Button[] btn = new Button[1];
        btn[0] = screen.button(label, new Ui.Action() {
            public void run() {
                if (confirmTwice && !confirm[0]) {
                    confirm[0] = true;
                    Ui.relabel(btn[0],
                        "Tap again to confirm: " + label);
                    screen.announce("Tap again to confirm: "
                        + label + ".");
                    return;
                }
                screen.busy(btn[0], true);
                ApiClient.post(act, "/api/cricket/matches/"
                    + ApiClient.enc(matchId) + "/control",
                    ApiClient.body("action", action,
                        "description", trim(description),
                        "note", trim(description)),
                    new ApiClient.Callback() {
                        public void onOk(JSONObject out) {
                            if (!act.isCurrent(screen)) return;
                            act.navBack();
                            String message = ApiClient.s(out, "message");
                            act.announceCurrent(message.isEmpty()
                                ? "Saved." : message);
                        }
                        public void onError(ApiClient.ApiException ex) {
                            if (!act.isCurrent(screen)) return;
                            screen.busy(btn[0], false);
                            confirm[0] = false;
                            Ui.relabel(btn[0], label);
                            screen.err(ex.getMessage());
                        }
                    });
            }
        });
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
            if (ApiClient.i(m, "adjustedTarget") > 0) {
                screen.line("Rain adjusted target, total "
                    + ApiClient.i(m, "adjustedTarget") + " runs"
                    + (ApiClient.i(m, "adjustedOvers") > 0
                        ? " in total "
                            + ApiClient.i(m, "adjustedOvers")
                            + " overs" : "")
                    + (rainNote(m).isEmpty() ? ""
                        : ". " + rainNote(m)));
            }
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
        final List<String> playingTeamIds = new ArrayList<String>();
        if (!second) {
            screen.subheading("Playing XI");
            screen.hint("The first total 11 players of each team "
                + "are selected. If a squad has fewer than total "
                + "11 players, all of them are selected. Uncheck "
                + "anyone who is not playing and check the player "
                + "who replaces them. The selected count is "
                + "announced after every change.");
            String[] teamIds = {ApiClient.s(m, "teamAId"),
                ApiClient.s(m, "teamBId")};
            String[] teamNames = {ApiClient.s(m, "teamA"),
                ApiClient.s(m, "teamB")};
            for (int teamIdx = 0; teamIdx < teamIds.length;
                    teamIdx++) {
                final String teamName = teamNames[teamIdx];
                List<JSONObject> squad =
                    playersOfTeam(data, teamIds[teamIdx]);
                screen.subheading("Playing XI, " + teamName);
                final List<CheckBox> teamBoxes =
                    new ArrayList<CheckBox>();
                int preselected = Math.min(11, squad.size());
                final TextView countLine = screen.line(teamName
                    + " playing selected: total " + preselected
                    + " players");
                for (int idx = 0; idx < squad.size(); idx++) {
                    JSONObject player = squad.get(idx);
                    String label = playerDetail(player)
                        + ", " + teamName;
                    final CheckBox box = screen.check(label,
                        idx < 11);
                    teamBoxes.add(box);
                    playingBoxes.add(box);
                    playingIds.add(ApiClient.s(player, "id"));
                    playingTeamIds.add(teamIds[teamIdx]);
                    box.setOnCheckedChangeListener(
                        new CompoundButton.OnCheckedChangeListener() {
                            public void onCheckedChanged(
                                    CompoundButton button,
                                    boolean checked) {
                                int count = 0;
                                for (CheckBox teamBox : teamBoxes) {
                                    if (teamBox.isChecked()) count++;
                                }
                                String text = teamName
                                    + " playing selected: total "
                                    + count + " players";
                                countLine.setText(text);
                                screen.announce(text + ".");
                            }
                        });
                }
            }
        }
        final EditText revisedOvers = second ? screen.field(
            "Revised overs for this innings, optional",
            Ui.INPUT_NUMBER) : null;
        final EditText revisedTarget = second ? screen.field(
            "Revised target, optional", Ui.INPUT_NUMBER) : null;
        final EditText inningsDescription = second ? screen.field(
            "First innings description or analysis, optional",
            Ui.INPUT_MULTILINE) : null;
        if (second) {
            JSONObject firstInn = currentInnings(data);
            inningsDescription.setText(
                ApiClient.s(firstInn, "endDescription"));
            if (ApiClient.i(m, "revisedOvers") > 0) {
                revisedOvers.setText(String.valueOf(
                    ApiClient.i(m, "revisedOvers")));
            }
            if (ApiClient.i(m, "revisedTarget") > 0) {
                revisedTarget.setText(String.valueOf(
                    ApiClient.i(m, "revisedTarget")));
            }
        }
        final Button[] save = new Button[1];
        save[0] = screen.button(second
                ? "Start second innings" : "Start match",
            new Ui.Action() {
                public void run() {
                    if (striker.id().isEmpty()
                            || nonStriker.id().isEmpty()
                            || bowler.id().isEmpty()) {
                        screen.err("Choose the striker, "
                            + "non-striker and bowler.");
                        return;
                    }
                    if (striker.id().equals(nonStriker.id())) {
                        screen.err("Striker and non-striker must "
                            + "be two different players.");
                        return;
                    }
                    if (!second) {
                        int countA = 0;
                        int countB = 0;
                        List<String> chosen =
                            new ArrayList<String>();
                        for (int idx = 0;
                                idx < playingBoxes.size(); idx++) {
                            if (!playingBoxes.get(idx).isChecked()) {
                                continue;
                            }
                            chosen.add(playingIds.get(idx));
                            if (playingTeamIds.get(idx).equals(
                                    ApiClient.s(m, "teamAId"))) {
                                countA++;
                            } else {
                                countB++;
                            }
                        }
                        if (countA < 2 || countB < 2) {
                            screen.err("Select at least total 2 "
                                + "playing players from each team. "
                                + ApiClient.s(m, "teamA")
                                + " selected: total " + countA
                                + ". " + ApiClient.s(m, "teamB")
                                + " selected: total " + countB + ".");
                            return;
                        }
                        if (!chosen.contains(striker.id())
                                || !chosen.contains(nonStriker.id())
                                || !chosen.contains(bowler.id())) {
                            screen.err("The striker, non-striker "
                                + "and bowler must be checked in "
                                + "the Playing XI.");
                            return;
                        }
                    }
                    JSONObject body = ApiClient.body(
                        "strikerId", striker.id(),
                        "nonStrikerId", nonStriker.id(),
                        "bowlerId", bowler.id());
                    String path;
                    try {
                        if (second) {
                            if (!trim(revisedOvers).isEmpty()) {
                                body.put("revisedOvers",
                                    parsePositive(revisedOvers));
                            }
                            if (!trim(revisedTarget).isEmpty()) {
                                body.put("revisedTarget",
                                    parsePositive(revisedTarget));
                            }
                            body.put("inningsDescription",
                                trim(inningsDescription));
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

    // ---------- scorer: quick ball buttons ----------
    public static Ui.Screen ballForm(final MainActivity act,
                                     final JSONObject data) {
        final JSONObject m = ApiClient.obj(data, "match");
        final String matchId = ApiClient.s(m, "id");
        final String status = ApiClient.s(m, "status");
        final JSONObject inn = currentInnings(data);
        final Ui.Screen screen = new Ui.Screen(act, "Add next ball");
        screen.line(matchLabel(m));
        if (!ApiClient.s(m, "substituteNote").isEmpty()) {
            screen.line("Substitute fielder: "
                + ApiClient.s(m, "substituteNote"));
        }
        if (ApiClient.i(m, "adjustedTarget") > 0
                || ApiClient.i(m, "adjustedOvers") > 0
                || !rainNote(m).isEmpty()) {
            screen.line("Rain adjustment:"
                + (ApiClient.i(m, "adjustedOvers") > 0
                    ? " total " + ApiClient.i(m, "adjustedOvers")
                        + " overs." : "")
                + (ApiClient.i(m, "adjustedTarget") > 0
                    ? " Adjusted target, total "
                        + ApiClient.i(m, "adjustedTarget")
                        + " runs." : "")
                + (rainNote(m).isEmpty() ? ""
                    : " " + rainNote(m)));
        }
        // Returning from a commentary edit refreshes the scorer so
        // the latest ball and score are never stale.
        screen.onResume = new Runnable() {
            public void run() {
                if (act.isCurrent(screen)) {
                    refreshScorer(act, screen, matchId, "");
                }
            }
        };
        if (!"live".equals(status)) {
            screen.line("This match is not live now. Status: "
                + status.replace('_', ' ') + ".");
            if ("innings_break".equals(status)) {
                screen.button("Start second innings", new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return setup(act, data, true);
                            }
                        });
                    }
                });
            }
            addLatestAndBallList(act, screen, data);
            backButton(act, screen);
            return screen;
        }
        final boolean blindMatch = !"open".equals(
            ApiClient.s(m, "matchType"));
        screen.line("Batting: " + ApiClient.s(inn, "strikerName")
            + (blindMatch ? " " + ApiClient.s(inn, "strikerCategory") : "")
            + " and " + ApiClient.s(inn, "nonStrikerName")
            + (blindMatch ? " " + ApiClient.s(inn, "nonStrikerCategory") : "")
            + ". Bowling: " + ApiClient.s(inn, "bowlerName")
            + (ApiClient.b(inn, "freeHitNext")
                ? ". Free hit next ball" : ""));
        screen.hint("First check the choices below. Then tap one "
            + "quick ball button and it saves immediately. "
            + (blindMatch
                ? "If the striker is B1, bat runs are doubled "
                    + "automatically: 1 becomes 2, 2 becomes 4, "
                    + "4 becomes 8 and 6 becomes 12. Wide, no ball, "
                    + "bye and leg bye extras are not doubled. "
                : "Normal sighted cricket rules apply. ")
            + "Commentary is made in English automatically, and "
            + "you can add your own commentary after the ball "
            + "is saved.");
        List<JSONObject> battingPlayers =
            playersOfTeam(data, ApiClient.s(inn, "battingTeamId"));
        List<JSONObject> bowlingPlayers =
            playersOfTeam(data, ApiClient.s(inn, "bowlingTeamId"));
        // Preselected choices, with sensible defaults so a normal
        // ball needs only one tap on a quick button.
        final Selector nextBatter = playerSelector("Next batter",
            availableBatters(data, battingPlayers, inn));
        nextBatter.attach(screen);
        final Selector nextBowler = playerSelector(
            "Next bowler, if over ends",
            availableBowlers(data, bowlingPlayers, inn));
        nextBowler.attach(screen);
        final Selector outPlayer = new Selector("Batter out");
        outPlayer.add(ApiClient.s(inn, "strikerId"),
            ApiClient.s(inn, "strikerName"));
        outPlayer.add(ApiClient.s(inn, "nonStrikerId"),
            ApiClient.s(inn, "nonStrikerName"));
        outPlayer.attach(screen);
        final Selector wicketType = new Selector("Dismissal type");
        String[] dismissalTypes = blindMatch
            ? new String[]{"Bowled", "Caught",
                "Caught (one bounce by B1 fielder)", "LBW", "Run Out",
                "Stumped", "Hit Wicket", "Handling the Ball",
                "Obstructing the Field", "Hit the Ball Twice",
                "Timed Out", "Retired Out", "Retired Hurt"}
            : new String[]{"Bowled", "Caught", "LBW", "Run Out",
                "Stumped", "Hit Wicket", "Obstructing the Field",
                "Hit the Ball Twice", "Timed Out", "Retired Out",
                "Retired Hurt"};
        for (String t : dismissalTypes) wicketType.add(t, t);
        wicketType.attach(screen);
        final Selector noBallReason = new Selector("No-ball reason");
        String[] reasons = blindMatch
            ? new String[]{"Front-foot overstep (free hit)",
                "Not underarm, or arm at or above the shoulder",
                "Ball did not bounce once on each side of the mid-pitch line",
                "Ball bounced in or on the popping crease",
                "Bowled with both hands",
                "Ready, Yes or Play call missing, early or late",
                "Direction call after the batter was ready",
                "Fielder diving or lying down without a genuine fielding attempt",
                "B1 fielder inside the five-yard exclusion zone",
                "Deliberate delay between Ready and delivery",
                "Delivery struck a fielder before reaching the batter",
                "Bowler did not notify over or round the wicket and bowling hand",
                "Other no-ball reason"}
            : new String[]{"Front-foot overstep",
                "Back foot outside the return crease",
                "Dangerous high full toss",
                "Illegal bowling action (throwing)",
                "Ball bounced more than once or rolled before the crease",
                "Fielder or wicketkeeper infringement",
                "Other no-ball reason"};
        for (String r : reasons) noBallReason.add(r, r);
        noBallReason.attach(screen);
        final EditText noBallOther = screen.field(
            "Other no-ball reason, only if chosen above",
            Ui.INPUT_TEXT);
        final Selector extraRuns = new Selector(
            "Extra runs for wide, no ball, bye or leg bye");
        for (int r = 1; r <= 6; r++) {
            extraRuns.add(String.valueOf(r), String.valueOf(r));
        }
        extraRuns.attach(screen);

        screen.subheading("Quick ball buttons");
        screen.hint("Tap one button to save this ball now.");
        final List<Button> quickButtons = new ArrayList<Button>();
        final boolean[] sending = {false};
        // One id for this ball: a retry after an error can never
        // save the same ball twice.
        final String clientBallId = UUID.randomUUID().toString();
        final Button[] wideBtn = new Button[1];
        final Button[] noBallBtn = new Button[1];
        final Button[] byeBtn = new Button[1];
        final Button[] legByeBtn = new Button[1];
        final Button[] wicketBtn = new Button[1];
        // Keep quick-button labels speaking the preselected values.
        Runnable relabelQuick = new Runnable() {
            public void run() {
                String extras = extraRuns.id();
                if (wideBtn[0] != null) Ui.relabel(wideBtn[0],
                    "Wide, total " + extras + " extra runs");
                if (noBallBtn[0] != null) Ui.relabel(noBallBtn[0],
                    "No ball, " + noBallReason.id()
                    + ", total " + extras + " extra runs");
                if (byeBtn[0] != null) Ui.relabel(byeBtn[0],
                    "Bye, total " + extras + " runs");
                if (legByeBtn[0] != null) Ui.relabel(legByeBtn[0],
                    "Leg bye, total " + extras + " runs");
                if (wicketBtn[0] != null) Ui.relabel(wicketBtn[0],
                    "Wicket, " + wicketType.id() + ", "
                    + outPlayer.name() + " out");
            }
        };
        extraRuns.onChange = relabelQuick;
        noBallReason.onChange = relabelQuick;
        wicketType.onChange = relabelQuick;
        outPlayer.onChange = relabelQuick;

        int[] runChoices = {0, 1, 2, 3, 4, 6};
        for (int idx = 0; idx < runChoices.length; idx++) {
            final int runs = runChoices[idx];
            String label = runs == 0 ? "0 runs, dot ball"
                : runs == 1 ? "1 run"
                : runs == 4 ? "4 runs, four"
                : runs == 6 ? "6 runs, six"
                : runs + " runs";
            quickButtons.add(screen.button(label, new Ui.Action() {
                public void run() {
                    saveBall(act, screen, data, quickButtons, sending,
                        clientBallId,
                        runs, "None", 0, false, wicketType, outPlayer,
                        nextBatter, nextBowler, noBallReason, noBallOther);
                }
            }));
        }
        wideBtn[0] = screen.button("Wide", new Ui.Action() {
            public void run() {
                saveBall(act, screen, data, quickButtons, sending,
                        clientBallId,
                    0, "Wide", Integer.parseInt(extraRuns.id()), false,
                    wicketType, outPlayer, nextBatter, nextBowler, noBallReason, noBallOther);
            }
        });
        quickButtons.add(wideBtn[0]);
        noBallBtn[0] = screen.button("No ball", new Ui.Action() {
            public void run() {
                saveBall(act, screen, data, quickButtons, sending,
                        clientBallId,
                    0, "No Ball", Integer.parseInt(extraRuns.id()),
                    false, wicketType, outPlayer, nextBatter,
                    nextBowler, noBallReason, noBallOther);
            }
        });
        quickButtons.add(noBallBtn[0]);
        byeBtn[0] = screen.button("Bye", new Ui.Action() {
            public void run() {
                saveBall(act, screen, data, quickButtons, sending,
                        clientBallId,
                    0, "Bye", Integer.parseInt(extraRuns.id()), false,
                    wicketType, outPlayer, nextBatter, nextBowler, noBallReason, noBallOther);
            }
        });
        quickButtons.add(byeBtn[0]);
        legByeBtn[0] = screen.button("Leg bye", new Ui.Action() {
            public void run() {
                saveBall(act, screen, data, quickButtons, sending,
                        clientBallId,
                    0, "Leg Bye", Integer.parseInt(extraRuns.id()),
                    false, wicketType, outPlayer, nextBatter,
                    nextBowler, noBallReason, noBallOther);
            }
        });
        quickButtons.add(legByeBtn[0]);
        wicketBtn[0] = screen.button("Wicket", new Ui.Action() {
            public void run() {
                saveBall(act, screen, data, quickButtons, sending,
                        clientBallId,
                    0, "None", 0, true, wicketType, outPlayer,
                    nextBatter, nextBowler, noBallReason, noBallOther);
            }
        });
        quickButtons.add(wicketBtn[0]);
        relabelQuick.run();

        addLatestAndBallList(act, screen, data);
        backButton(act, screen);
        return screen;
    }

    /** Latest-ball commentary editor plus edit buttons for any ball. */
    private static void addLatestAndBallList(final MainActivity act,
            final Ui.Screen screen, final JSONObject data) {
        final JSONObject m = ApiClient.obj(data, "match");
        final String matchId = ApiClient.s(m, "id");
        final JSONArray balls = ApiClient.arr(data, "balls");
        if (balls.length() > 0) {
            final JSONObject latest = balls.optJSONObject(0);
            if (latest != null) {
                screen.subheading("Latest ball commentary");
                addCommentaryEditor(act, screen, matchId, latest,
                    new Runnable() {
                        public void run() {
                            refreshScorer(act, screen, matchId,
                                "Commentary saved.");
                        }
                    }, ApiClient.s(m, "matchType"));
            }
        }
        screen.subheading("Ball by ball commentary");
        if (balls.length() == 0) {
            screen.line("No ball recorded yet.");
        }
        for (int idx = 0; idx < balls.length(); idx++) {
            final JSONObject ball = balls.optJSONObject(idx);
            if (ball == null) continue;
            String line = fullCommentary(
                ApiClient.s(ball, "commentary"),
                ApiClient.s(ball, "customCommentary"));
            screen.button("Edit commentary, " + line,
                new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return commentaryScreen(act, matchId,
                                    ball, ApiClient.s(m, "matchType"));
                            }
                        });
                    }
                });
        }
    }

    /** Batting players who can come in next: playing, not batting,
     *  and not already out when the card says so. */
    static List<JSONObject> availableBatters(JSONObject data,
            List<JSONObject> battingPlayers, JSONObject inn) {
        List<String> playing = playingIds(data);
        List<String> out = new ArrayList<String>();
        JSONArray card = ApiClient.arr(data, "battingCard");
        for (int idx = 0; idx < card.length(); idx++) {
            JSONObject p = card.optJSONObject(idx);
            if (p != null && !ApiClient.s(p, "dismissal").isEmpty()) {
                out.add(ApiClient.s(p, "playerId"));
            }
        }
        List<JSONObject> result = new ArrayList<JSONObject>();
        for (JSONObject p : battingPlayers) {
            String id = ApiClient.s(p, "id");
            if (id.equals(ApiClient.s(inn, "strikerId"))) continue;
            if (id.equals(ApiClient.s(inn, "nonStrikerId"))) continue;
            if (out.contains(id)) continue;
            if (!playing.isEmpty() && !playing.contains(id)) continue;
            result.add(p);
        }
        return result.isEmpty() ? battingPlayers : result;
    }
    /** Bowling players for the next over: playing, not the bowler
     *  who is bowling this over. */
    static List<JSONObject> availableBowlers(JSONObject data,
            List<JSONObject> bowlingPlayers, JSONObject inn) {
        List<String> playing = playingIds(data);
        List<JSONObject> result = new ArrayList<JSONObject>();
        for (JSONObject p : bowlingPlayers) {
            String id = ApiClient.s(p, "id");
            if (id.equals(ApiClient.s(inn, "bowlerId"))) continue;
            if (!playing.isEmpty() && !playing.contains(id)) continue;
            result.add(p);
        }
        return result.isEmpty() ? bowlingPlayers : result;
    }
    static List<String> playingIds(JSONObject data) {
        List<String> out = new ArrayList<String>();
        JSONArray playing = ApiClient.arr(data, "playingPlayerIds");
        for (int idx = 0; idx < playing.length(); idx++) {
            String id = playing.optString(idx, "");
            if (!id.isEmpty() && !"null".equals(id)) out.add(id);
        }
        return out;
    }

    private static void saveBall(final MainActivity act,
            final Ui.Screen screen, final JSONObject data,
            final List<Button> quickButtons, final boolean[] sending,
            String clientBallId, int runsOffBat, String extraType, int extras,
            boolean isWicket, Selector wicketType, Selector outPlayer,
            Selector nextBatter, Selector nextBowler,
            Selector noBallReason, EditText noBallOther) {
        if (sending[0]) return;
        final JSONObject m = ApiClient.obj(data, "match");
        final String matchId = ApiClient.s(m, "id");
        final JSONObject inn = currentInnings(data);
        sending[0] = true;
        for (Button btn : quickButtons) btn.setEnabled(false);
        screen.announce("Saving ball.");
        JSONObject body = ApiClient.body(
            "clientBallId", clientBallId,
            "inningsId", ApiClient.s(inn, "id"),
            "runsOffBat", runsOffBat,
            "extras", extras,
            "extraType", extraType,
            "isWicket", isWicket,
            "wicketType", wicketType.id(),
            "outPlayerId", outPlayer.id(),
            "nextBatterId", nextBatter.id(),
            "nextBowlerId", nextBowler.id(),
            "noBallReason", "No Ball".equals(extraType)
                ? noBallReason.id() : "",
            "noBallReasonOther", trim(noBallOther),
            "customCommentary", "");
        ApiClient.post(act, "/api/cricket/matches/"
            + ApiClient.enc(matchId) + "/balls", body,
            new ApiClient.Callback() {
                public void onOk(JSONObject out) {
                    if (!act.isCurrent(screen)) return;
                    // Stay on the scorer screen, refreshed, so the
                    // next ball or the latest commentary is next.
                    String commentary = ApiClient.s(out, "commentary");
                    refreshScorer(act, screen, matchId,
                        commentary.isEmpty()
                            ? "Ball saved." : commentary);
                }
                public void onError(ApiClient.ApiException e) {
                    if (e.status == 0) {
                        // Internet dropped: keep this exact ball
                        // safe on the phone and keep sending it
                        // by itself until it lands. clientBallId
                        // dedupes on the server, so no duplicate.
                        queueBall(act, matchId, body);
                        if (act.isCurrent(screen)) {
                            screen.err("Internet is not reaching. "
                                + "This ball is saved safely on "
                                + "this phone and will be sent by "
                                + "itself as soon as internet "
                                + "returns. Do not add it again.");
                        }
                        retryQueuedBalls(act, screen, matchId,
                            sending, quickButtons);
                        return;
                    }
                    if (!act.isCurrent(screen)) return;
                    sending[0] = false;
                    for (Button btn : quickButtons) {
                        btn.setEnabled(true);
                    }
                    screen.err(e.getMessage());
                }
            });
    }

    // Offline ball queue (owner 2026-12-20): a ball that cannot
    // reach the server is stored on the phone in order and sent
    // by itself when internet returns; nothing is lost and the
    // server dedupes by clientBallId, so nothing doubles.
    static void queueBall(MainActivity act, String matchId,
            JSONObject body) {
        try {
            String raw = ApiClient.pref(act,
                "bcw_cricket_ball_queue");
            org.json.JSONArray q = raw.isEmpty()
                ? new org.json.JSONArray()
                : new org.json.JSONArray(raw);
            JSONObject item = new JSONObject();
            item.put("matchId", matchId);
            item.put("body", body);
            q.put(item);
            ApiClient.putPref(act, "bcw_cricket_ball_queue",
                q.toString());
        } catch (Exception ignored) {}
    }
    static void retryQueuedBalls(final MainActivity act,
            final Ui.Screen screen, final String matchId,
            final boolean[] sending,
            final List<Button> quickButtons) {
        new Thread(new Runnable() {
            public void run() {
                for (int attempt = 0; attempt < 120; attempt++) {
                    try { Thread.sleep(10000); }
                    catch (Exception e) { return; }
                    org.json.JSONArray q;
                    try {
                        q = new org.json.JSONArray(ApiClient.pref(
                            act, "bcw_cricket_ball_queue"));
                    } catch (Exception e) { return; }
                    if (q.length() == 0) return;
                    JSONObject item = q.optJSONObject(0);
                    if (item == null) return;
                    try {
                        JSONObject out = ApiClient.request(act,
                            "POST", "/api/cricket/matches/"
                            + ApiClient.enc(item.optString("matchId"))
                            + "/balls",
                            item.optJSONObject("body"), true, 20000);
                        org.json.JSONArray rest =
                            new org.json.JSONArray();
                        for (int i = 1; i < q.length(); i++) {
                            rest.put(q.optJSONObject(i));
                        }
                        ApiClient.putPref(act,
                            "bcw_cricket_ball_queue", rest.toString());
                        final String commentary =
                            ApiClient.s(out, "commentary");
                        act.runOnUiThread(new Runnable() {
                            public void run() {
                                sending[0] = false;
                                if (act.isCurrent(screen)) {
                                    refreshScorer(act, screen,
                                        matchId, commentary.isEmpty()
                                        ? "Saved ball sent. Internet "
                                          + "is back."
                                        : commentary);
                                }
                            }
                        });
                        return;
                    } catch (ApiClient.ApiException e) {
                        if (e.status != 0) {
                            // Server refused it for a real reason:
                            // drop from queue and say why.
                            ApiClient.putPref(act,
                                "bcw_cricket_ball_queue", "[]");
                            final String msg = e.getMessage();
                            act.runOnUiThread(new Runnable() {
                                public void run() {
                                    sending[0] = false;
                                    for (Button btn : quickButtons) {
                                        btn.setEnabled(true);
                                    }
                                    if (act.isCurrent(screen)) {
                                        screen.err(msg);
                                    }
                                }
                            });
                            return;
                        }
                    }
                }
            }
        }, "bcw-cricket-queue").start();
    }


    // ---------- request wizard (step by step) ----------
    static final class ReqManager {
        String name = "";
        String email = "";
    }
    static final class ReqPlayer {
        String name = "";
        String category = "B1";
        String role = "";
        String battingHand = "";
        String bowlingStyle = "";
        String bowlingAction = "";
        String label(boolean blind) {
            StringBuilder sb = new StringBuilder(name);
            if (blind) sb.append(" ").append(category);
            if (!role.isEmpty()) sb.append(", ").append(role);
            if (!battingHand.isEmpty()) {
                sb.append(", ").append(battingHand);
            }
            if (!bowlingStyle.isEmpty()) {
                sb.append(", ").append(bowlingStyle);
            }
            if (!bowlingAction.isEmpty()) {
                sb.append(", ").append(bowlingAction);
            }
            return sb.toString();
        }
    }
    static final class ReqTeam {
        String name = "";
        String country = "";
        final List<ReqPlayer> players = new ArrayList<ReqPlayer>();
        ReqTeam copy() {
            ReqTeam out = new ReqTeam();
            out.name = name;
            out.country = country;
            for (ReqPlayer p : players) {
                ReqPlayer copy = new ReqPlayer();
                copy.name = p.name;
                copy.category = p.category;
                copy.role = p.role;
                copy.battingHand = p.battingHand;
                copy.bowlingStyle = p.bowlingStyle;
                copy.bowlingAction = p.bowlingAction;
                out.players.add(copy);
            }
            return out;
        }
    }
    static final class ReqMatch {
        String teamA = "";
        String teamB = "";
        String date = "";
        String time = "";
        int overs = 20;
        String format = "t20";
        String venue = "";
        String stage = "league";
        ReqMatch copy() {
            ReqMatch out = new ReqMatch();
            out.teamA = teamA;
            out.teamB = teamB;
            out.date = date;
            out.time = time;
            out.overs = overs;
            out.format = format;
            out.venue = venue;
            out.stage = stage;
            return out;
        }
        String label() {
            return teamA + " versus " + teamB + ", "
                + stageLabelOf(stage) + ", " + date + ", "
                + time + ", " + formatLabelOf(format, overs)
                + (venue.isEmpty() ? "" : ", " + venue);
        }
    }
    static final class ReqState {
        String eventName = "";
        String description = "";
        String rules = "";
        String contactPhone = "";
        String matchType = "blind";
        String format = "t20";
        String level = "local";
        String competitionType = "tournament";
        String hostName = "";
        String hostCountry = "";
        int plannedMatches = 0;
        int defaultOvers = 20;
        final List<ReqManager> managers = new ArrayList<ReqManager>();
        final List<ReqTeam> teams = new ArrayList<ReqTeam>();
        final List<ReqMatch> matches = new ArrayList<ReqMatch>();
    }

    public static Ui.Screen requestForm(final MainActivity act) {
        return reqEventStep(act, new ReqState());
    }

    /** Wizard Back: onBack and the Back button both go one step. */
    private static void wizardBack(final MainActivity act,
            Ui.Screen screen, final Ui.Factory previous) {
        if (previous == null) {
            backButton(act, screen);
            return;
        }
        screen.onBack = new Runnable() {
            public void run() {
                act.replaceCurrent(previous.create());
            }
        };
        screen.placeStatus();
        screen.button("Back", new Ui.Action() {
            public void run() {
                act.replaceCurrent(previous.create());
            }
        });
    }

    // Step 1: event information, including default overs.
    private static Ui.Screen reqEventStep(final MainActivity act,
            final ReqState state) {
        final Ui.Screen screen = new Ui.Screen(act,
            "Request event, step 1 of 5, event details");
        screen.hint("First choose Blind Cricket or Sighted "
            + "Cricket. Then choose the format. The Owner will "
            + "call to verify the real match "
            + "or series and the responsible person before "
            + "approval. Your contact number is shown to the "
            + "Owner only.");
        final Selector matchType = matchTypeSelector(state.matchType);
        matchType.attach(screen);
        final Selector format = formatSelector(state.format,
            state.matchType);
        format.attach(screen);
        final Selector level = levelSelector(state.level);
        level.attach(screen);
        final Selector competition =
            competitionSelector(state.competitionType);
        competition.attach(screen);
        final EditText hostName = screen.field(
            "Host name, optional", Ui.INPUT_TEXT);
        hostName.setText(state.hostName);
        final EditText hostCountry = screen.field(
            "Host country, required for International",
            Ui.INPUT_TEXT);
        hostCountry.setText(state.hostCountry);
        final EditText planned = screen.field(
            "Number of matches planned, optional, leave empty "
            + "if not decided", Ui.INPUT_NUMBER,
            "Optional. Leave this empty if the number is not "
            + "decided yet. If you write a number, write total "
            + "1 to total 100.");
        if (state.plannedMatches > 0) {
            planned.setText(String.valueOf(state.plannedMatches));
        }
        final EditText name = screen.field(
            "Event or series name, at least 3 characters",
            Ui.INPUT_TEXT,
            "Write the full event or series name, at least "
            + "total 3 characters. One or two letters will not "
            + "be accepted.");
        name.setText(state.eventName);
        final EditText description = screen.field("Description",
            Ui.INPUT_MULTILINE,
            "Place, organiser, category and any other detail.");
        description.setText(state.description);
        final EditText rules = screen.field("Event rules",
            Ui.INPUT_MULTILINE,
            "Rules for this event, for example points for a win, "
            + "tie and no result, rain rules and any other "
            + "playing condition. "
            + "Everyone can read the rules on the event screen.");
        rules.setText(state.rules);
        final EditText phone = screen.field(
            "Contact number with country code", Ui.INPUT_PHONE,
            "Example: +923001234567");
        phone.setText(state.contactPhone);
        final EditText overs = screen.field(
            "Custom default overs, only for Custom format, "
            + "total 1 to 50",
            Ui.INPUT_NUMBER,
            "T20 is total 20 overs. Blind ODI is total 40 overs. "
            + "Sighted ODI is total 50 overs. For Custom, write "
            + "the default overs for each match.");
        overs.setText(String.valueOf(state.defaultOvers));
        screen.placeStatus();
        screen.button("Continue to managers", new Ui.Action() {
            public void run() {
                if (trim(name).length() < 3) {
                    fieldError(screen, name,
                        "Write the event or series name, at "
                        + "least total 3 characters.");
                    return;
                }
                // Optional stays optional: empty or 0 means
                // not decided and is accepted; a filled-in
                // number must be 1 to 100.
                String plannedText = trim(planned);
                int plannedValue = 0;
                if (!plannedText.isEmpty()) {
                    try {
                        plannedValue = Integer.parseInt(
                            plannedText);
                    } catch (Exception e) {
                        plannedValue = -1;
                    }
                }
                if (plannedValue < 0 || plannedValue > 100) {
                    fieldError(screen, planned,
                        "Number of matches planned is optional. "
                        + "Leave it empty, or write a number "
                        + "between total 1 and total 100.");
                    return;
                }
                if (trim(phone).isEmpty()) {
                    fieldError(screen, phone,
                        "Write your contact number with country "
                        + "code, for call verification.");
                    return;
                }
                int oversValue = oversForFormat(format.id(),
                    matchType.id(), parsePositive(overs));
                if (oversValue < 1 || oversValue > 50) {
                    fieldError(screen, overs,
                        "For Custom format, write default overs "
                        + "between total 1 and total 50.");
                    return;
                }
                if ("international".equals(level.id())
                        && trim(hostCountry).isEmpty()) {
                    fieldError(screen, hostCountry,
                        "For International, write the host "
                        + "country. The host fills this form.");
                    return;
                }
                state.matchType = matchType.id();
                state.format = format.id();
                state.level = level.id();
                state.competitionType = competition.id();
                state.hostName = trim(hostName);
                state.hostCountry = trim(hostCountry);
                state.plannedMatches = plannedValue;
                state.eventName = trim(name);
                state.description = trim(description);
                state.rules = trim(rules);
                state.contactPhone = trim(phone);
                state.defaultOvers = oversValue;
                act.replaceCurrent(reqManagersStep(act, state, -1));
            }
        });
        wizardBack(act, screen, null);
        return screen;
    }

    // Step 2: managers one by one, email checked, name confirmed.
    private static Ui.Screen reqManagersStep(final MainActivity act,
            final ReqState state, final int editIndex) {
        final Ui.Screen screen = new Ui.Screen(act,
            "Request event, step 2 of 5, managers and scorers");
        screen.line("Total " + state.managers.size()
            + " managers added. Add total 1 to 10 managers or "
            + "scorers. Any appointed person can manage and score "
            + "the matches.");
        screen.hint("Write one BCW account email, check it, "
            + "listen to the name, then add that manager. "
            + "Repeat for the next manager.");
        for (int idx = 0; idx < state.managers.size(); idx++) {
            final int at = idx;
            final ReqManager manager = state.managers.get(idx);
            screen.line("Manager " + (idx + 1) + ": " + manager.name
                + ", " + manager.email);
            screen.button("Edit manager " + manager.name,
                new Ui.Action() {
                    public void run() {
                        act.replaceCurrent(reqManagersStep(act, state,
                            at));
                    }
                });
            final boolean[] confirm = {false};
            final Button[] delete = new Button[1];
            delete[0] = screen.button("Delete manager "
                + manager.name, new Ui.Action() {
                public void run() {
                    if (!confirm[0]) {
                        confirm[0] = true;
                        Ui.relabel(delete[0],
                            "Tap again to confirm delete manager "
                            + manager.name);
                        return;
                    }
                    state.managers.remove(at);
                    act.replaceCurrent(reqManagersStep(act, state, -1));
                    act.announceCurrent("Manager deleted: "
                        + manager.name + ". Total "
                        + state.managers.size() + " managers added.");
                }
            });
        }
        screen.subheading(editIndex >= 0
            ? "Edit manager" : "Add a manager");
        final EditText email = screen.field(
            "Manager BCW account email", Ui.INPUT_EMAIL);
        if (editIndex >= 0 && editIndex < state.managers.size()) {
            email.setText(state.managers.get(editIndex).email);
            screen.line("Editing manager "
                + state.managers.get(editIndex).name
                + ". Check the email again, then save.");
        }
        final TextView found = screen.line("No email checked yet.");
        final String[] confirmedEmail = {""};
        final String[] confirmedName = {""};
        final Button[] add = new Button[1];
        final Button[] check = new Button[1];
        check[0] = screen.button("Check this email", new Ui.Action() {
            public void run() {
                String value = trim(email);
                if (value.isEmpty() || !value.contains("@")) {
                    screen.err("Write the manager email first.");
                    return;
                }
                confirmedEmail[0] = "";
                confirmedName[0] = "";
                add[0].setVisibility(View.GONE);
                lookupManager(act, screen, check[0], value,
                    new LookupDone() {
                        public void run(String foundName,
                                        String foundEmail) {
                            confirmedName[0] = foundName;
                            confirmedEmail[0] = foundEmail;
                            found.setText("Found: " + foundName + ", "
                                + foundEmail + ". Tap "
                                + (editIndex >= 0
                                    ? "Save edited manager"
                                    : "Add this manager")
                                + " to confirm.");
                            Ui.relabel(add[0], (editIndex >= 0
                                ? "Save edited manager, "
                                : "Add this manager, ") + foundName);
                            add[0].setVisibility(View.VISIBLE);
                            screen.announce("Found: " + foundName
                                + ", " + foundEmail + ".");
                        }
                    });
            }
        });
        screen.button("Clear email", new Ui.Action() {
            public void run() {
                email.setText("");
                confirmedEmail[0] = "";
                confirmedName[0] = "";
                found.setText("No email checked yet.");
                add[0].setVisibility(View.GONE);
                screen.announce("Email cleared.");
            }
        });
        add[0] = screen.button(editIndex >= 0
                ? "Save edited manager" : "Add this manager",
            new Ui.Action() {
                public void run() {
                    if (confirmedEmail[0].isEmpty()) {
                        screen.err("Check the email first and "
                            + "listen to the name.");
                        return;
                    }
                    for (int idx = 0;
                            idx < state.managers.size(); idx++) {
                        if (idx != editIndex && state.managers.get(idx)
                                .email.equalsIgnoreCase(
                                    confirmedEmail[0])) {
                            screen.err(confirmedName[0]
                                + " is already added as a manager.");
                            return;
                        }
                    }
                    if (editIndex < 0
                            && state.managers.size() >= 10) {
                        screen.err("Total 10 managers is the most. "
                            + "Delete one before adding another.");
                        return;
                    }
                    ReqManager manager = new ReqManager();
                    manager.name = confirmedName[0];
                    manager.email = confirmedEmail[0];
                    if (editIndex >= 0
                            && editIndex < state.managers.size()) {
                        state.managers.set(editIndex, manager);
                    } else {
                        state.managers.add(manager);
                    }
                    // Email box clears ready for the next manager.
                    act.replaceCurrent(reqManagersStep(act, state, -1));
                    act.announceCurrent("Manager added: "
                        + manager.name + ". Total "
                        + state.managers.size()
                        + " managers added. Email box cleared for "
                        + "the next manager.");
                }
            });
        add[0].setVisibility(View.GONE);
        screen.button("Continue to teams", new Ui.Action() {
            public void run() {
                if (state.managers.isEmpty()) {
                    screen.err("Add at least total 1 manager or "
                        + "scorer before continuing.");
                    return;
                }
                act.replaceCurrent(reqTeamsStep(act, state));
            }
        });
        wizardBack(act, screen, new Ui.Factory() {
            public Ui.Screen create() {
                return reqEventStep(act, state);
            }
        });
        return screen;
    }

    // Step 3a: teams added so far.
    private static Ui.Screen reqTeamsStep(final MainActivity act,
            final ReqState state) {
        final Ui.Screen screen = new Ui.Screen(act,
            "Request event, step 3 of 5, teams");
        screen.line("Total " + state.teams.size()
            + " teams added. Add at least total 2 teams.");
        for (int idx = 0; idx < state.teams.size(); idx++) {
            final int at = idx;
            final ReqTeam team = state.teams.get(idx);
            screen.line("Team " + (idx + 1) + ": " + team.name
                + ", total " + team.players.size() + " players");
            screen.button("Edit team " + team.name, new Ui.Action() {
                public void run() {
                    act.replaceCurrent(reqTeamStep(act, state,
                        team.copy(), at, -1));
                }
            });
            final boolean[] confirm = {false};
            final Button[] delete = new Button[1];
            delete[0] = screen.button("Delete team " + team.name,
                new Ui.Action() {
                    public void run() {
                        if (!confirm[0]) {
                            confirm[0] = true;
                            Ui.relabel(delete[0],
                                "Tap again to confirm delete team "
                                + team.name);
                            return;
                        }
                        state.teams.remove(at);
                        act.replaceCurrent(reqTeamsStep(act, state));
                        act.announceCurrent("Team deleted: "
                            + team.name + ". Total "
                            + state.teams.size() + " teams added.");
                    }
                });
        }
        screen.button(state.teams.isEmpty()
                ? "Add a team" : "Add another team", new Ui.Action() {
            public void run() {
                // A fresh, cleared team screen.
                act.replaceCurrent(reqTeamStep(act, state,
                    new ReqTeam(), -1, -1));
            }
        });
        screen.button("Continue to matches", new Ui.Action() {
            public void run() {
                if (state.teams.size() < 2) {
                    screen.err("Add at least total 2 teams "
                        + "before continuing.");
                    return;
                }
                act.replaceCurrent(reqMatchesStep(act, state));
            }
        });
        wizardBack(act, screen, new Ui.Factory() {
            public Ui.Screen create() {
                return reqManagersStep(act, state, -1);
            }
        });
        return screen;
    }

    // Step 3b: one team, players added one by one.
    private static Ui.Screen reqTeamStep(final MainActivity act,
            final ReqState state, final ReqTeam draft,
            final int editIndex, final int editPlayer) {
        final Ui.Screen screen = new Ui.Screen(act,
            editIndex >= 0 ? "Edit team" : "Add a team");
        final boolean blind = !"open".equals(state.matchType);
        screen.hint(blind
            ? "Blind Cricket. Write the team name. Then add "
                + "players one by one: player name, B1 B2 or B3 "
                + "category, optional role and bowling details, "
                + "then Add player. Category is required because "
                + "B1 bat runs are doubled."
            : "Sighted Cricket. Write the team name. Then add "
                + "players one by one: player name, role, batting "
                + "hand and bowling style, then Add player. "
                + "Normal cricket rules apply.");
        final EditText teamName = screen.field(
            "international".equals(state.level)
                ? "Team country name" : "Team name", Ui.INPUT_TEXT);
        teamName.setText(draft.name);
        final EditText teamCountry = screen.field(
            "Team country, required for International",
            Ui.INPUT_TEXT);
        teamCountry.setText(draft.country);
        screen.line("Total " + draft.players.size()
            + " players added to this team.");
        for (int idx = 0; idx < draft.players.size(); idx++) {
            final int at = idx;
            final ReqPlayer player = draft.players.get(idx);
            screen.line("Player " + (idx + 1) + ": "
                + player.label(blind));
            screen.button("Edit player " + player.name,
                new Ui.Action() {
                    public void run() {
                        draft.name = trim(teamName);
                        draft.country = trim(teamCountry);
                        act.replaceCurrent(reqTeamStep(act, state,
                            draft, editIndex, at));
                    }
                });
            final boolean[] confirm = {false};
            final Button[] delete = new Button[1];
            delete[0] = screen.button("Delete player "
                + player.name, new Ui.Action() {
                public void run() {
                    if (!confirm[0]) {
                        confirm[0] = true;
                        Ui.relabel(delete[0],
                            "Tap again to confirm delete player "
                            + player.name);
                        return;
                    }
                    draft.name = trim(teamName);
                        draft.country = trim(teamCountry);
                    draft.players.remove(at);
                    act.replaceCurrent(reqTeamStep(act, state, draft,
                        editIndex, -1));
                    act.announceCurrent("Player deleted: "
                        + player.name + ". Total "
                        + draft.players.size()
                        + " players in this team.");
                }
            });
        }
        screen.subheading(editPlayer >= 0
            ? "Edit player" : "Add a player");
        final EditText playerName = screen.field("Player name",
            Ui.INPUT_TEXT);
        final Selector category = new Selector("Player category");
        for (String c : new String[]{"B1", "B2", "B3"}) {
            category.add(c, c);
        }
        final Selector role = new Selector("Player role, optional");
        role.add("", "Not chosen");
        for (String r : new String[]{"Batter", "Bowler",
                "All-rounder", "Wicketkeeper",
                "Wicketkeeper-batter"}) role.add(r, r);
        final Selector battingHand = new Selector(
            "Batting hand, optional");
        battingHand.add("", "Not chosen");
        battingHand.add("Right-hand bat", "Right-hand bat");
        battingHand.add("Left-hand bat", "Left-hand bat");
        // Blind Cricket bowling is underarm, so Fast and spin
        // styles do not occur and are never offered in the
        // blind flow (owner order 2026-12-28). Blind bowlers
        // differ by bowling hand; run-up and standing actions
        // below both occur. Sighted Cricket keeps its styles.
        final Selector bowlingStyle = new Selector(blind
            ? "Bowling style, optional, underarm in Blind Cricket"
            : "Bowling style, optional");
        bowlingStyle.add("", "Not chosen");
        for (String b : blind
                ? new String[]{"Does not bowl",
                    "Right-arm underarm", "Left-arm underarm",
                    "Other bowling style"}
                : new String[]{"Does not bowl", "Fast",
                    "Medium-fast", "Medium", "Spinner",
                    "Off-spin", "Leg-spin", "Left-arm orthodox",
                    "Left-arm wrist-spin", "Slow left-arm",
                    "Other bowling style"}) {
            bowlingStyle.add(b, b);
        }
        final Selector bowlingAction = new Selector(
            "Bowling action, optional");
        bowlingAction.add("", "Not chosen");
        bowlingAction.add("Run-up bowler", "Run-up bowler");
        bowlingAction.add("Standing bowler", "Standing bowler");
        if (editPlayer >= 0 && editPlayer < draft.players.size()) {
            ReqPlayer existing = draft.players.get(editPlayer);
            playerName.setText(existing.name);
            category.selectId(existing.category);
            role.selectId(existing.role);
            battingHand.selectId(existing.battingHand);
            bowlingStyle.selectId(existing.bowlingStyle);
            bowlingAction.selectId(existing.bowlingAction);
        }
        if (blind) category.attach(screen);
        role.attach(screen);
        battingHand.attach(screen);
        bowlingStyle.attach(screen);
        bowlingAction.attach(screen);
        screen.button(editPlayer >= 0 ? "Save player" : "Add player",
            new Ui.Action() {
                public void run() {
                    if (trim(playerName).isEmpty()) {
                        screen.err("Write the player name first.");
                        return;
                    }
                    draft.name = trim(teamName);
                        draft.country = trim(teamCountry);
                    ReqPlayer player = new ReqPlayer();
                    player.name = trim(playerName);
                    player.category = blind ? category.id() : "OPEN";
                    player.role = role.id();
                    player.battingHand = battingHand.id();
                    player.bowlingStyle = bowlingStyle.id();
                    player.bowlingAction = bowlingAction.id();
                    if (editPlayer >= 0
                            && editPlayer < draft.players.size()) {
                        draft.players.set(editPlayer, player);
                    } else {
                        draft.players.add(player);
                    }
                    // Name and category clear for the next player.
                    act.replaceCurrent(reqTeamStep(act, state, draft,
                        editIndex, -1));
                    act.announceCurrent("Player added: "
                        + player.label(blind) + ". Total "
                        + draft.players.size()
                        + " players in this team. Player details "
                        + "cleared for the next player.");
                }
            });
        screen.button("Done with team", new Ui.Action() {
            public void run() {
                draft.name = trim(teamName);
                        draft.country = trim(teamCountry);
                if (draft.name.isEmpty()) {
                    screen.err("Write the team name.");
                    return;
                }
                if ("international".equals(state.level)
                        && draft.country.isEmpty()) {
                    screen.err("For International, write the "
                        + "team country.");
                    return;
                }
                if (draft.players.size() < 2) {
                    screen.err("Add at least total 2 players "
                        + "to this team.");
                    return;
                }
                for (int idx = 0; idx < state.teams.size(); idx++) {
                    if (idx != editIndex && state.teams.get(idx).name
                            .equalsIgnoreCase(draft.name)) {
                        screen.err("A team named " + draft.name
                            + " is already added.");
                        return;
                    }
                }
                if (editIndex >= 0
                        && editIndex < state.teams.size()) {
                    state.teams.set(editIndex, draft);
                } else {
                    state.teams.add(draft);
                }
                act.replaceCurrent(reqTeamsStep(act, state));
                act.announceCurrent("Team saved: " + draft.name
                    + ", total " + draft.players.size()
                    + " players. Total " + state.teams.size()
                    + " teams added.");
            }
        });
        wizardBack(act, screen, new Ui.Factory() {
            public Ui.Screen create() {
                return reqTeamsStep(act, state);
            }
        });
        return screen;
    }

    // Step 4a: optional matches, one by one, or skip.
    private static Ui.Screen reqMatchesStep(final MainActivity act,
            final ReqState state) {
        final Ui.Screen screen = new Ui.Screen(act,
            "Request event, step 4 of 5, matches, optional");
        screen.line("Total " + state.matches.size()
            + " matches added. Matches are optional now; a "
            + "manager can add matches later after approval.");
        for (int idx = 0; idx < state.matches.size(); idx++) {
            final int at = idx;
            final ReqMatch match = state.matches.get(idx);
            screen.line("Match " + (idx + 1) + ": " + match.label());
            screen.button("Edit match " + (idx + 1) + ", "
                + match.teamA + " versus " + match.teamB,
                new Ui.Action() {
                    public void run() {
                        act.replaceCurrent(reqMatchStep(act, state,
                            match.copy(), at));
                    }
                });
            final boolean[] confirm = {false};
            final Button[] delete = new Button[1];
            delete[0] = screen.button("Delete match " + (idx + 1)
                + ", " + match.teamA + " versus " + match.teamB,
                new Ui.Action() {
                    public void run() {
                        if (!confirm[0]) {
                            confirm[0] = true;
                            Ui.relabel(delete[0],
                                "Tap again to confirm delete match "
                                + (at + 1));
                            return;
                        }
                        state.matches.remove(at);
                        act.replaceCurrent(reqMatchesStep(act, state));
                        act.announceCurrent("Match deleted. Total "
                            + state.matches.size()
                            + " matches added.");
                    }
                });
        }
        screen.button(state.matches.isEmpty()
                ? "Add a match" : "Add another match",
            new Ui.Action() {
                public void run() {
                    ReqMatch draft = new ReqMatch();
                    draft.overs = state.defaultOvers;
                    draft.format = state.format;
                    act.replaceCurrent(reqMatchStep(act, state,
                        draft, -1));
                }
            });
        screen.button(state.matches.isEmpty()
                ? "Skip matches and review"
                : "Continue to review", new Ui.Action() {
            public void run() {
                act.replaceCurrent(reqReviewStep(act, state));
            }
        });
        wizardBack(act, screen, new Ui.Factory() {
            public Ui.Screen create() {
                return reqTeamsStep(act, state);
            }
        });
        return screen;
    }

    // Step 4b: one optional match.
    private static Ui.Screen reqMatchStep(final MainActivity act,
            final ReqState state, final ReqMatch draft,
            final int editIndex) {
        final Ui.Screen screen = new Ui.Screen(act,
            editIndex >= 0 ? "Edit match" : "Add a match");
        screen.hint("Tap each team choice to change it. Overs "
            + "are filled with the event default.");
        final Selector teamA = new Selector("Team one");
        final Selector teamB = new Selector("Team two");
        for (ReqTeam team : state.teams) {
            teamA.add(team.name, team.name);
            teamB.add(team.name, team.name);
        }
        if (!draft.teamA.isEmpty()) teamA.selectId(draft.teamA);
        if (!draft.teamB.isEmpty()) teamB.selectId(draft.teamB);
        else if (teamB.ids.size() > 1) teamB.index = 1;
        teamA.attach(screen);
        teamB.attach(screen);
        final Selector stage = stageSelector(draft.stage);
        stage.attach(screen);
        final Selector format = formatSelector(draft.format,
            state.matchType);
        format.attach(screen);
        final EditText date = screen.field(
            "Match date, year month day", Ui.INPUT_TEXT,
            "Write the date like 2026-12-25: year, then month, "
            + "then day.");
        date.setText(draft.date);
        final EditText time = screen.field(
            "Match time, 24-hour clock", Ui.INPUT_TEXT,
            "Write the time like 10:00. For afternoon, 14:00 "
            + "means 2 in the afternoon.");
        time.setText(draft.time);
        final EditText overs = screen.field(
            "Custom overs, only for Custom format, total 1 to 50",
            Ui.INPUT_NUMBER,
            "Only needed when the format above is Custom overs.");
        overs.setText(String.valueOf(draft.overs > 0
            ? draft.overs : state.defaultOvers));
        final EditText venue = screen.field("Venue, optional",
            Ui.INPUT_TEXT);
        venue.setText(draft.venue);
        screen.placeStatus();
        screen.button(editIndex >= 0
                ? "Save match" : "Add this match", new Ui.Action() {
            public void run() {
                if (teamA.id().equals(teamB.id())) {
                    fieldError(screen, teamB.button,
                        "Choose two different teams. Team two is "
                        + "the same as team one.");
                    return;
                }
                if (!validDateText(trim(date))) {
                    fieldError(screen, date,
                        "Write the match date like 2026-12-25, "
                        + "year, month, day.");
                    return;
                }
                if (!validTimeText(trim(time))) {
                    fieldError(screen, time,
                        "Write the match time like 10:00, "
                        + "24-hour clock.");
                    return;
                }
                int oversValue = oversForFormat(format.id(),
                    state.matchType, parsePositive(overs));
                if (oversValue < 1 || oversValue > 50) {
                    fieldError(screen, overs,
                        "For Custom format, write overs between "
                        + "total 1 and total 50.");
                    return;
                }
                draft.format = format.id();
                draft.teamA = teamA.id();
                draft.teamB = teamB.id();
                draft.date = trim(date);
                draft.time = trim(time);
                draft.overs = oversValue;
                draft.venue = trim(venue);
                draft.stage = stage.id();
                if (editIndex >= 0
                        && editIndex < state.matches.size()) {
                    state.matches.set(editIndex, draft);
                } else {
                    state.matches.add(draft);
                }
                act.replaceCurrent(reqMatchesStep(act, state));
                act.announceCurrent("Match added: " + draft.label()
                    + ". Total " + state.matches.size()
                    + " matches added.");
            }
        });
        wizardBack(act, screen, new Ui.Factory() {
            public Ui.Screen create() {
                return reqMatchesStep(act, state);
            }
        });
        return screen;
    }

    // Step 5: review everything, then send.
    private static Ui.Screen reqReviewStep(final MainActivity act,
            final ReqState state) {
        final Ui.Screen screen = new Ui.Screen(act,
            "Request event, step 5 of 5, review and send");
        screen.hint("Listen to the full request. Use the edit "
            + "buttons to correct anything, then send.");
        screen.subheading("Event details");
        screen.line("Event: " + state.eventName);
        if (!state.description.isEmpty()) {
            screen.line("Description: " + state.description);
        }
        if (!state.rules.isEmpty()) {
            screen.line("Event rules: " + state.rules);
        }
        screen.line("Contact number: " + state.contactPhone);
        screen.line("Cricket type: " + ("open".equals(state.matchType)
            ? "Sighted Cricket" : "Blind Cricket"));
        screen.line("Event level: " + state.level + ", "
            + state.competitionType
            + (state.plannedMatches > 0
                ? ", total " + state.plannedMatches
                    + " matches planned" : ""));
        if (!state.hostName.isEmpty()
                || !state.hostCountry.isEmpty()) {
            screen.line("Host: " + state.hostName
                + (state.hostCountry.isEmpty() ? ""
                    : ", " + state.hostCountry));
        }
        screen.line("Competition structure: "
            + structureOf(state.teams.size(),
                state.competitionType));
        screen.line("Format: " + formatLabelOf(state.format,
            state.defaultOvers) + ". Default overs: total "
            + state.defaultOvers + " overs for each match");
        screen.button("Edit event details", new Ui.Action() {
            public void run() {
                act.replaceCurrent(reqEventStep(act, state));
            }
        });
        screen.subheading("Managers and scorers");
        screen.line("Total " + state.managers.size() + " managers.");
        for (int idx = 0; idx < state.managers.size(); idx++) {
            ReqManager manager = state.managers.get(idx);
            screen.line("Manager " + (idx + 1) + ": " + manager.name
                + ", " + manager.email);
        }
        screen.button("Edit managers", new Ui.Action() {
            public void run() {
                act.replaceCurrent(reqManagersStep(act, state, -1));
            }
        });
        screen.subheading("Teams and players");
        screen.line("Total " + state.teams.size() + " teams.");
        for (ReqTeam team : state.teams) {
            StringBuilder names = new StringBuilder();
            for (ReqPlayer player : team.players) {
                if (names.length() > 0) names.append(", ");
                names.append(player.label(
                    !"open".equals(state.matchType)));
            }
            screen.line(team.name
                + (team.country.isEmpty() ? "" : ", " + team.country)
                + ", total " + team.players.size()
                + " players: " + names.toString());
        }
        screen.button("Edit teams", new Ui.Action() {
            public void run() {
                act.replaceCurrent(reqTeamsStep(act, state));
            }
        });
        screen.subheading("Matches");
        if (state.matches.isEmpty()) {
            screen.line("No matches added yet. A manager can "
                + "add matches later after approval.");
        } else {
            screen.line("Total " + state.matches.size()
                + " matches.");
            for (int idx = 0; idx < state.matches.size(); idx++) {
                screen.line("Match " + (idx + 1) + ": "
                    + state.matches.get(idx).label());
            }
        }
        screen.button("Edit matches", new Ui.Action() {
            public void run() {
                act.replaceCurrent(reqMatchesStep(act, state));
            }
        });
        // Status line right before Send: an error is announced
        // where he stands and is one swipe back, never hidden
        // at the page end (owner phone test 2026-12-28).
        screen.placeStatus();
        final boolean[] sending = {false};
        final Button[] send = new Button[1];
        send[0] = screen.button("Send request", new Ui.Action() {
            public void run() {
                if (sending[0]) {
                    screen.announce("Sending request, "
                        + "please wait.");
                    return;
                }
                JSONObject body;
                try {
                    body = reqPayload(state);
                } catch (Exception e) {
                    screen.err("Request not sent. The request "
                        + "could not be prepared. Check every "
                        + "step and try again.");
                    return;
                }
                // Do NOT disable Send while it runs: disabling
                // the focused button threw screen-reader focus
                // back to the heading and the server error was
                // never heard. This guard stops a double tap
                // and focus stays on Send.
                sending[0] = true;
                screen.announce("Sending request, please wait.");
                ApiClient.postLong(act, "/api/cricket/requests",
                    body, new ApiClient.Callback() {
                        public void onOk(JSONObject out) {
                            sending[0] = false;
                            if (!act.isCurrent(screen)) return;
                            act.replaceCurrent(home(act));
                            String message = ApiClient.s(out,
                                "message");
                            act.announceCurrent(message.isEmpty()
                                ? "Request sent. The Owner will "
                                    + "call to verify before "
                                    + "approval."
                                : message);
                        }
                        public void onError(
                                ApiClient.ApiException e) {
                            sending[0] = false;
                            if (!act.isCurrent(screen)) return;
                            screen.err("Request not sent. "
                                + e.getMessage()
                                + " You are still on the review "
                                + "step. Correct it with the edit "
                                + "buttons above, then tap Send "
                                + "request again.");
                        }
                    });
            }
        });
        wizardBack(act, screen, new Ui.Factory() {
            public Ui.Screen create() {
                return reqMatchesStep(act, state);
            }
        });
        return screen;
    }

    static JSONObject reqPayload(ReqState state) throws Exception {
        JSONArray managerEmails = new JSONArray();
        for (ReqManager manager : state.managers) {
            managerEmails.put(manager.email);
        }
        JSONArray teams = new JSONArray();
        for (ReqTeam team : state.teams) {
            JSONObject teamOut = new JSONObject();
            teamOut.put("name", team.name);
            teamOut.put("country", team.country);
            JSONArray players = new JSONArray();
            for (ReqPlayer player : team.players) {
                JSONObject playerOut = new JSONObject();
                playerOut.put("name", player.name);
                playerOut.put("category", player.category);
                playerOut.put("role", player.role);
                playerOut.put("battingHand", player.battingHand);
                playerOut.put("bowlingStyle", player.bowlingStyle);
                playerOut.put("bowlingAction", player.bowlingAction);
                players.put(playerOut);
            }
            teamOut.put("players", players);
            teams.put(teamOut);
        }
        JSONArray matches = new JSONArray();
        for (ReqMatch match : state.matches) {
            JSONObject matchOut = new JSONObject();
            matchOut.put("teamA", match.teamA);
            matchOut.put("teamB", match.teamB);
            matchOut.put("date", match.date);
            matchOut.put("time", match.time);
            matchOut.put("overs", match.overs);
            matchOut.put("format", match.format);
            matchOut.put("venue", match.venue);
            matchOut.put("stage", match.stage);
            matches.put(matchOut);
        }
        JSONObject out = ApiClient.body(
            "eventName", state.eventName,
            "description", state.description,
            "rules", state.rules,
            "rulesDescription", state.rules,
            "contactPhone", state.contactPhone,
            "matchType", state.matchType,
            "format", state.format,
            "level", state.level,
            "competitionType", state.competitionType,
            "hostName", state.hostName,
            "hostCountry", state.hostCountry,
            "defaultOvers", state.defaultOvers,
            "managerEmails", managerEmails,
            "teams", teams,
            "matches", matches);
        // Optional: when no number was decided, the field is
        // not sent at all. Sending 0 was rejected by the
        // server as outside 1 to 100 (friend's request,
        // 2026-12-28); the server also accepts empty or 0.
        if (state.plannedMatches > 0) {
            out.put("plannedMatches", state.plannedMatches);
        }
        return out;
    }
}
