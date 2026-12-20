package __PACKAGE__;

import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * BCW Admin side of Live Blind Cricket Matches.
 * Admins with the cricketModeration right can see requests and
 * record call verification. Final approval is Owner-only; the
 * server enforces this even if a button is shown. The requester
 * contact number is returned to the Owner only.
 */
public final class CricketAdmin {
    private CricketAdmin() {}

    public static Ui.Screen requests(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act,
            "Live Blind Cricket Matches requests");
        final LinearLayout body = Cricket.box(act, screen);
        body.addView(Ui.loadingText(act));
        Cricket.backButton(act, screen);
        final Runnable refresh = new Runnable() {
            public void run() {
                ApiClient.get(act, "/api/admin/cricket/requests", true,
                    new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            if (!act.isCurrent(screen)) return;
                            paint(act, screen, body, data);
                        }
                        public void onError(ApiClient.ApiException e) {
                            if (!act.isCurrent(screen)) return;
                            body.removeAllViews();
                            Cricket.addLine(act, body,
                                "Cricket requests could not load. "
                                + e.getMessage());
                        }
                    });
            }
        };
        screen.onResume = refresh;
        refresh.run();
        return screen;
    }

    private static void paint(final MainActivity act,
            final Ui.Screen screen, LinearLayout body, JSONObject data) {
        body.removeAllViews();
        JSONArray requests = ApiClient.arr(data, "requests");
        int pending = 0;
        for (int idx = 0; idx < requests.length(); idx++) {
            JSONObject r = requests.optJSONObject(idx);
            if (r != null && "pending".equals(ApiClient.s(r, "status"))) {
                pending++;
            }
        }
        Cricket.addLine(act, body, "Total " + pending
            + " cricket requests waiting.");
        if (requests.length() == 0) {
            Cricket.addLine(act, body, "No cricket request yet.");
        }
        for (int idx = 0; idx < requests.length(); idx++) {
            final JSONObject r = requests.optJSONObject(idx);
            if (r == null) continue;
            String label = ApiClient.s(r, "eventName") + ", "
                + ApiClient.s(r, "status").replace('_', ' ')
                + ", requester " + ApiClient.s(r, "requesterName")
                + ", managers and scorers " + managersText(r)
                + (ApiClient.s(r, "verifiedAt").isEmpty()
                    ? ", call verification not recorded"
                    : ", call verified");
            Cricket.addButton(screen, body, label, new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return detail(act, r,
                                ApiClient.b(data, "isOwner"));
                        }
                    });
                }
            });
        }
    }

    static String managersText(JSONObject r) {
        JSONArray managers = ApiClient.arr(r, "managers");
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < managers.length(); i++) {
            JSONObject m = managers.optJSONObject(i);
            if (m == null) continue;
            if (out.length() > 0) out.append(", ");
            out.append(ApiClient.s(m, "name"));
        }
        return out.length() > 0 ? out.toString()
            : ApiClient.s(r, "scorerName");
    }

    public static Ui.Screen detail(final MainActivity act,
            final JSONObject r, final boolean isOwner) {
        final String requestId = ApiClient.s(r, "id");
        final Ui.Screen screen = new Ui.Screen(act,
            "Cricket event request");
        screen.line("Event: " + ApiClient.s(r, "eventName"));
        screen.line("Status: "
            + ApiClient.s(r, "status").replace('_', ' '));
        screen.line("Requester: " + ApiClient.s(r, "requesterName"));
        screen.line("Contact number: "
            + ApiClient.s(r, "contactPhone"));
        screen.line("Event managers and scorers: " + managersText(r));
        if (!ApiClient.s(r, "rules").isEmpty()
                || !ApiClient.s(r, "rulesDescription").isEmpty()) {
            screen.line("Event rules: "
                + (!ApiClient.s(r, "rules").isEmpty()
                    ? ApiClient.s(r, "rules")
                    : ApiClient.s(r, "rulesDescription")));
        }
        screen.line("Event level: " + ApiClient.s(r, "level")
            + ", " + ApiClient.s(r, "competitionType")
            + (ApiClient.i(r, "plannedMatches") > 0
                ? ", total " + ApiClient.i(r, "plannedMatches")
                    + " matches planned" : ""));
        if (!ApiClient.s(r, "hostName").isEmpty()
                || !ApiClient.s(r, "hostCountry").isEmpty()) {
            screen.line("Host: " + ApiClient.s(r, "hostName")
                + (ApiClient.s(r, "hostCountry").isEmpty() ? ""
                    : ", " + ApiClient.s(r, "hostCountry")));
        }
        if (!ApiClient.s(r, "structure").isEmpty()) {
            screen.line("Competition structure: "
                + ApiClient.s(r, "structure"));
        }
        screen.line("Cricket type: "
            + ("open".equals(ApiClient.s(r, "matchType"))
                ? "Sighted Cricket" : "Blind Cricket"));
        if (ApiClient.i(r, "defaultOvers") > 0) {
            screen.line("Format: " + ApiClient.s(r, "format")
                + ". Default overs: total "
                + ApiClient.i(r, "defaultOvers") + " overs");
        }
        if (!ApiClient.s(r, "description").isEmpty()) {
            screen.line("Description: "
                + ApiClient.s(r, "description"));
        }
        JSONArray teams = ApiClient.arr(r, "teams");
        screen.subheading("Teams and players");
        for (int idx = 0; idx < teams.length(); idx++) {
            JSONObject t = teams.optJSONObject(idx);
            if (t == null) continue;
            JSONArray players = ApiClient.arr(t, "players");
            StringBuilder names = new StringBuilder();
            for (int p = 0; p < players.length(); p++) {
                JSONObject player = players.optJSONObject(p);
                if (player == null) continue;
                if (names.length() > 0) names.append(", ");
                names.append(ApiClient.s(player, "name"));
                if (!"open".equals(ApiClient.s(r, "matchType"))
                        && !ApiClient.s(player, "category").isEmpty()) {
                    names.append(" ")
                        .append(ApiClient.s(player, "category"));
                }
                for (String key : new String[]{"role", "battingHand",
                        "bowlingStyle", "bowlingAction"}) {
                    if (!ApiClient.s(player, key).isEmpty()) {
                        names.append(", ")
                            .append(ApiClient.s(player, key));
                    }
                }
            }
            screen.line(ApiClient.s(t, "name")
                + (ApiClient.s(t, "country").isEmpty() ? ""
                    : ", " + ApiClient.s(t, "country"))
                + ": " + names.toString());
        }
        JSONArray matches = ApiClient.arr(r, "matches");
        screen.subheading("Matches");
        if (matches.length() == 0) {
            screen.line("No matches in this request yet. "
                + "A manager can add matches later.");
        }
        if (matches.length() == 0) {
            screen.line("No match schedule given yet. Managers can "
                + "add matches after approval.");
        }
        for (int idx = 0; idx < matches.length(); idx++) {
            JSONObject m = matches.optJSONObject(idx);
            if (m == null) continue;
            screen.line(ApiClient.s(m, "teamA") + " versus "
                + ApiClient.s(m, "teamB") + ", "
                + ApiClient.s(m, "date") + ", "
                + ApiClient.s(m, "time") + ", "
                + ApiClient.s(m, "format") + ", total "
                + ApiClient.i(m, "overs") + " overs"
                + (ApiClient.s(m, "venue").isEmpty() ? ""
                    : ", " + ApiClient.s(m, "venue")));
        }
        if (!ApiClient.s(r, "verificationNote").isEmpty()) {
            screen.line("Call verification: "
                + ApiClient.s(r, "verificationNote"));
        }
        if (!ApiClient.s(r, "rejectionReason").isEmpty()) {
            screen.line("Decision reason: "
                + ApiClient.s(r, "rejectionReason"));
        }
        if ("pending".equals(ApiClient.s(r, "status"))) {
            screen.subheading("Call verification");
            screen.hint("Call the responsible person. Verify the "
                + "real match or series, teams, scorer and dates. "
                + "Write what was verified.");
            final EditText note = screen.field("Verification note",
                Ui.INPUT_MULTILINE);
            note.setText(ApiClient.s(r, "verificationNote"));
            final Button[] verify = new Button[1];
            verify[0] = screen.button(
                "Save call verification", new Ui.Action() {
                    public void run() {
                        screen.busy(verify[0], true);
                        ApiClient.post(act,
                            "/api/admin/cricket/requests/"
                            + ApiClient.enc(requestId) + "/verify",
                            ApiClient.body("note",
                                note.getText().toString().trim()),
                            new ApiClient.Callback() {
                                public void onOk(JSONObject out) {
                                    if (!act.isCurrent(screen)) return;
                                    screen.busy(verify[0], false);
                                    screen.ok(ApiClient.s(out,
                                        "message"));
                                }
                                public void onError(
                                        ApiClient.ApiException e) {
                                    if (!act.isCurrent(screen)) return;
                                    screen.busy(verify[0], false);
                                    screen.err(e.getMessage());
                                }
                            });
                    }
                });
            if (isOwner) {
                screen.subheading("Owner decision");
                screen.hint("Approval is Owner only and needs call "
                    + "verification first.");
                final EditText reason = screen.field(
                    "Reason for rejection or changes",
                    Ui.INPUT_MULTILINE);
                decisionButton(act, screen, requestId, reason,
                    "approved", "Approve event");
                decisionButton(act, screen, requestId, reason,
                    "changes_requested", "Request changes");
                decisionButton(act, screen, requestId, reason,
                    "rejected", "Reject request");
            } else {
                screen.line("Final approval is Owner only.");
            }
        }
        Cricket.backButton(act, screen);
        return screen;
    }

    private static void decisionButton(final MainActivity act,
            final Ui.Screen screen, final String requestId,
            final EditText reason, final String decision,
            String label) {
        final boolean[] confirm = {false};
        final Button[] btn = new Button[1];
        btn[0] = screen.button(label, new Ui.Action() {
            public void run() {
                if (!confirm[0]) {
                    confirm[0] = true;
                    Ui.relabel(btn[0],
                        "Tap again to confirm " + decision
                        .replace('_', ' '));
                    return;
                }
                screen.busy(btn[0], true);
                ApiClient.post(act, "/api/admin/cricket/requests/"
                    + ApiClient.enc(requestId) + "/decide",
                    ApiClient.body("decision", decision, "reason",
                        reason.getText().toString().trim()),
                    new ApiClient.Callback() {
                        public void onOk(JSONObject out) {
                            act.replaceCurrent(requests(act));
                        }
                        public void onError(ApiClient.ApiException e) {
                            if (!act.isCurrent(screen)) return;
                            screen.busy(btn[0], false);
                            screen.err(e.getMessage());
                        }
                    });
            }
        });
    }
}
