package __PACKAGE__;

import android.content.Context;
import java.util.HashMap;
import java.util.Map;

/**
 * Friend online/offline spoken announcements (owner order
 * 2026-12-24 night): when an accepted friend comes online
 * or goes offline while this app is in front, the member's
 * OWN screen reader speaks it ("Name is now online." /
 * "Name went offline."). Never a shade notification, never
 * a sound of ours, never a separate voice.
 *
 * Source: the existing presence/push system. The server
 * sends a silent data push (kind friend_presence) only on a
 * real transition, only to accepted friends; PushClient
 * hands it here and it is dropped unless the app is in
 * front. Friends-list snapshots (My friends / inbox refresh)
 * also pass through here: the first sight of a friend only
 * seeds the known state silently, so opening or refreshing
 * a list never announces the whole list, and a later change
 * the push missed is still spoken once. One shared known-
 * state map dedupes push against refresh and duplicate
 * pushes: the same state twice is spoken at most once.
 * State is remembered even while the setting is Off or the
 * app is behind, so nothing old is replayed later.
 */
public final class FriendPresence {
    private FriendPresence() {}

    public static final String PREF =
        "bcw_friend_presence_announcements";

    /** Settings choice; default On (owner wants to hear it). */
    public static boolean enabled(Context ctx) {
        return ApiClient.prefs(ctx).getBoolean(PREF, true);
    }

    public static void setEnabled(Context ctx, boolean on) {
        ApiClient.prefs(ctx).edit().putBoolean(PREF, on).apply();
    }

    private static final Map<String, Boolean> KNOWN =
        new HashMap<String, Boolean>();

    /** Forget all known states (logout / account change). */
    public static void clear() {
        synchronized (KNOWN) { KNOWN.clear(); }
    }

    private static String words(String name, boolean online) {
        String who = name == null || name.trim().isEmpty()
            ? "Your friend" : name.trim();
        return online ? who + " is now online."
            : who + " went offline.";
    }

    /**
     * A server transition push: speak unless this exact state
     * was already known (duplicate push / refresh raced it).
     * Returns the words to speak, or null. Pure, for tests.
     */
    static String transitionWords(String userId, String name,
                                  boolean online) {
        if (userId == null || userId.isEmpty()) return null;
        synchronized (KNOWN) {
            Boolean known = KNOWN.get(userId);
            KNOWN.put(userId, Boolean.valueOf(online));
            if (known != null && known.booleanValue() == online) {
                return null;
            }
        }
        return words(name, online);
    }

    /**
     * A list snapshot: first sight seeds silently (initial
     * list / reconnect never announces), a changed state
     * speaks once. Returns the words, or null. Pure.
     */
    static String snapshotWords(String userId, String name,
                                boolean online) {
        if (userId == null || userId.isEmpty()) return null;
        synchronized (KNOWN) {
            Boolean known = KNOWN.get(userId);
            KNOWN.put(userId, Boolean.valueOf(online));
            if (known == null || known.booleanValue() == online) {
                return null;
            }
        }
        return words(name, online);
    }

    private static void speak(Context ctx, String text) {
        if (text == null || ctx == null) return;
        if (ApiClient.isAdmin()) return;
        if (!enabled(ctx)) return;
        if (!FeatureStates.isOn(ctx,
                FeatureStates.FRIEND_REQUESTS)) return;
        // Screen-reader announcement only, and only while the
        // app is in front; otherwise dropped, never shade.
        MainActivity.announceIfForeground(text);
    }

    /** Silent friend_presence push from the server. */
    public static void onPush(Context ctx, String userId,
                              String name, boolean online) {
        speak(ctx, transitionWords(userId, name, online));
    }

    /**
     * One accepted friend from a fetched list. visible=false
     * (their presence choice hides it) is not offline: skip.
     */
    public static void observeSnapshot(Context ctx, String userId,
            String name, boolean online, boolean visible) {
        if (!visible) return;
        speak(ctx, snapshotWords(userId, name, online));
    }
}
