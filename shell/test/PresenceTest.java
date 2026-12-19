package __PACKAGE__;

import java.util.Calendar;
import java.util.TimeZone;
import org.json.JSONObject;

/**
 * Presence + push-polling regression test: nested and flattened
 * backend shapes, WhatsApp-style today/yesterday/date wording,
 * hidden presence staying empty, visibility normalisation, and
 * chat polling slowing only while push is active.
 *
 * No test framework in this shell: plain main, exit 1 on
 * failure. Compile like build-apk.py does (substitute
 * __PACKAGE__, javac against android.jar + vendor jars), then
 * run this class on the JVM; it only calls pure static helpers.
 * Note: org.json in android.jar is a stub on the JVM, so run
 * with a real org.json jar ahead of android.jar if JSONObject
 * construction fails.
 */
public final class PresenceTest {
    private static int failures = 0;

    private static void check(String name, Object actual,
                              Object expected) {
        boolean ok = expected == null
            ? actual == null : expected.equals(actual);
        if (!ok) {
            failures++;
            System.out.println("FAIL " + name + ": expected "
                + expected + " got " + actual);
        } else {
            System.out.println("ok   " + name);
        }
    }

    private static long at(TimeZone zone, int year, int month,
                           int day, int hour, int minute) {
        Calendar c = Calendar.getInstance(zone);
        c.set(year, month - 1, day, hour, minute, 0);
        c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    public static void main(String[] args) throws Exception {
        TimeZone zone = TimeZone.getTimeZone("Asia/Karachi");
        long now = at(zone, 2026, 12, 19, 18, 0);

        JSONObject nested = new JSONObject(
            "{\"presence\":{\"online\":true,"
            + "\"lastSeenAt\":\"2026-12-19T10:00:00Z\"}}");
        check("nested online", Presence.label(nested, now, zone),
            "Online");

        JSONObject flat = new JSONObject(
            "{\"online\":false,\"lastSeenAt\":"
            + at(zone, 2026, 12, 19, 15, 11) + "}");
        check("flat last seen today",
            Presence.label(flat, now, zone),
            "Last seen today at 3:11 pm");

        JSONObject yesterday = new JSONObject(
            "{\"presence\":{\"online\":false,\"lastSeenAt\":"
            + at(zone, 2026, 12, 18, 9, 2) + "}}");
        check("nested last seen yesterday",
            Presence.label(yesterday, now, zone),
            "Last seen yesterday at 9:02 am");

        JSONObject older = new JSONObject(
            "{\"lastSeenAt\":\"2026-12-17T10:11:00Z\"}");
        check("last seen date (UTC converted)",
            Presence.label(older, now, zone),
            "Last seen 17 Dec 2026 at 3:11 pm");

        JSONObject epochSeconds = new JSONObject(
            "{\"online\":\"offline\",\"lastSeen\":"
            + (at(zone, 2026, 12, 19, 15, 11) / 1000) + "}");
        check("epoch seconds + string offline",
            Presence.label(epochSeconds, now, zone),
            "Last seen today at 3:11 pm");

        JSONObject sender = new JSONObject(
            "{\"sender\":{\"presence\":{\"online\":true}}}");
        check("nested sender presence",
            Presence.label(sender, now, zone), "Online");

        check("hidden/absent stays empty",
            Presence.label(new JSONObject("{}"), now, zone), "");
        check("suffix empty when hidden",
            Presence.suffix(new JSONObject("{}")), "");
        check("withName plain when hidden",
            Presence.withName("Ali", new JSONObject("{}")), "Ali");

        check("visibility everyone",
            Presence.normalizeVisibility("everyone"), "everyone");
        check("visibility admins alias",
            Presence.normalizeVisibility("admin"), "admins");
        check("visibility nobody alias",
            Presence.normalizeVisibility("none"), "nobody");
        check("visibility default",
            Presence.normalizeVisibility(""), "everyone");
        check("visibilityOf nested",
            Presence.visibilityOf(new JSONObject(
                "{\"presence\":{\"visibility\":\"nobody\"}}")),
            "nobody");
        check("publicChatNotifications flat",
            Presence.publicChatNotificationsOf(new JSONObject(
                "{\"publicChatNotifications\":false}")),
            Boolean.FALSE);
        check("publicChatNotifications absent",
            Presence.publicChatNotificationsOf(new JSONObject("{}")),
            null);

        check("poll normal without push",
            Long.valueOf(PushClient.pollIntervalMs(false, 8000)),
            Long.valueOf(8000));
        check("poll slow with push (public chat)",
            Long.valueOf(PushClient.pollIntervalMs(true, 8000)),
            Long.valueOf(60000));
        check("poll slow with push (thread list)",
            Long.valueOf(PushClient.pollIntervalMs(true, 30000)),
            Long.valueOf(120000));

        if (failures > 0) {
            System.out.println(failures + " FAILURES");
            System.exit(1);
        }
        System.out.println("ALL OK");
    }
}
