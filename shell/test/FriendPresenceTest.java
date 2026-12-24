package __PACKAGE__;

/**
 * Friend presence announcement dedupe: initial list seeds
 * silently, transitions speak once, duplicates and refresh
 * races never repeat. Plain main, exit 1 on failure.
 */
public final class FriendPresenceTest {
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

    public static void main(String[] args) {
        FriendPresence.clear();
        // Initial list / reconnect: silent seed, no repeats.
        check("seed online silent",
            FriendPresence.snapshotWords("u1", "Ahmad", true),
            null);
        check("refresh same silent",
            FriendPresence.snapshotWords("u1", "Ahmad", true),
            null);
        // Push transition after seed speaks once.
        check("offline speaks",
            FriendPresence.transitionWords("u1", "Ahmad", false),
            "Ahmad went offline.");
        check("duplicate push silent",
            FriendPresence.transitionWords("u1", "Ahmad", false),
            null);
        check("refresh race silent",
            FriendPresence.snapshotWords("u1", "Ahmad", false),
            null);
        // Unknown friend transition push speaks (real change).
        check("unknown online speaks",
            FriendPresence.transitionWords("u2", "Bilal", true),
            "Bilal is now online.");
        // Snapshot change missed by push speaks once.
        check("snapshot change speaks",
            FriendPresence.snapshotWords("u2", "Bilal", false),
            "Bilal went offline.");
        check("snapshot repeat silent",
            FriendPresence.snapshotWords("u2", "Bilal", false),
            null);
        // Clear (logout) reseeds silently.
        FriendPresence.clear();
        check("after clear seed silent",
            FriendPresence.snapshotWords("u1", "Ahmad", true),
            null);
        if (failures > 0) {
            System.out.println(failures + " failures");
            System.exit(1);
        }
        System.out.println("FriendPresenceTest: all passed");
    }
}
