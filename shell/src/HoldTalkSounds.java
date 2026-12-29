package __PACKAGE__;

import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.ArrayList;
import java.util.List;

/**
 * Hold-to-talk local feedback sounds.
 *
 * Owner approved this exact pair on 2026-12-26; they are
 * permanent BCW sounds and must never change in any later
 * update. The open cue plays while the mic is still closed
 * and the mic opens only after the whole cue has finished
 * (each cue is 340 ms; the wait below is 370 ms), so the cue
 * is not sent live or recorded; the close cue plays only
 * after the mic closes. Owner phone test 2026-12-29
 * evening proved that was not enough when the baseline mic
 * was already open, so both cues now also gate the stream
 * mic in LiveStudioEngine for exactly the cue, whatever the
 * baseline was, then restore it untouched. The cue sounds
 * themselves are unchanged. If a cue is ever missing from the
 * protected pack, the mic opens immediately exactly as
 * before and no substitute sound plays.
 */
public final class HoldTalkSounds {
    private HoldTalkSounds() {}

    public static final String OPEN = "bcw_hold_mic_open";
    public static final String CLOSE = "bcw_hold_mic_close";

    public static boolean openAvailable(Context ctx) {
        return ProtectedSounds.available(ctx, OPEN);
    }

    public static boolean closeAvailable(Context ctx) {
        return ProtectedSounds.available(ctx, CLOSE);
    }

    /** Play open cue first (stream mic gated, music already
     *  ducking), then open. */
    public static void playOpenThen(final Context ctx,
            final Runnable openMic) {
        final int token = gate(ctx, true);
        if (!openAvailable(ctx)
                || !ProtectedSounds.play(ctx, OPEN)) {
            try { openMic.run(); } finally { ungate(ctx, token); }
            return;
        }
        new Handler(Looper.getMainLooper()).postDelayed(
            new Runnable() {
                public void run() {
                    try { openMic.run(); }
                    finally { ungate(ctx, token); }
                }
            }, 370);
    }

    /** Play close cue after the caller has closed the mic;
     *  the stream mic stays gated for the cue even when the
     *  baseline mic is open, then returns exactly as it was. */
    public static void playClose(final Context ctx) {
        // Gate first: no part of the cue may reach the stream.
        final int token = gate(ctx, false);
        if (!closeAvailable(ctx)
                || !ProtectedSounds.play(ctx, CLOSE)) {
            ungate(ctx, token);
            return;
        }
        new Handler(Looper.getMainLooper()).postDelayed(
            new Runnable() {
                public void run() { ungate(ctx, token); }
            }, 400);
    }

    private static int gate(Context ctx, boolean duckNow) {
        try {
            return LiveStudioEngine.get(ctx)
                .beginHoldCueGate(duckNow);
        } catch (Throwable t) {
            return -1;
        }
    }

    private static void ungate(Context ctx, int token) {
        if (token < 0) return;
        try {
            LiveStudioEngine.get(ctx).endHoldCueGate(token);
        } catch (Throwable ignored) {}
    }

    /**
     * WhatsApp-style silent hold (owner order 2026-12-27):
     * double-tap-and-hold on a voice-message / Hold-to-talk
     * button must feel like an ordinary press-and-hold, not
     * like a screen-reader long press. The button therefore
     * does not advertise a long-click action to accessibility
     * services (so TalkBack/Jieshuo play no long-press sound
     * and speak no "long press" or repeated button status),
     * and the TYPE_VIEW_LONG_CLICKED event is swallowed.
     * The view itself stays long-clickable, so a direct touch
     * hold still fires the caller's OnLongClickListener and
     * the touch release still ends the hold; if a screen
     * reader nevertheless sends ACTION_LONG_CLICK, it is
     * routed silently to onHoldStart. BCW's own start/release
     * sounds are untouched: callers keep playing exactly the
     * same cues as before.
     */
    public static void makeSilentHold(View button,
            final Runnable onHoldStart) {
        if (button == null) return;
        button.setAccessibilityDelegate(
            new View.AccessibilityDelegate() {
            @Override
            public void onInitializeAccessibilityNodeInfo(
                    View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setLongClickable(false);
                List<AccessibilityNodeInfo.AccessibilityAction>
                    actions = new ArrayList<AccessibilityNodeInfo
                        .AccessibilityAction>(info.getActionList());
                for (AccessibilityNodeInfo.AccessibilityAction a
                        : actions) {
                    if (a.getId() == AccessibilityNodeInfo
                            .ACTION_LONG_CLICK) {
                        info.removeAction(a);
                    }
                }
            }

            @Override
            public boolean performAccessibilityAction(View host,
                    int action, Bundle args) {
                if (action == AccessibilityNodeInfo
                        .ACTION_LONG_CLICK) {
                    if (onHoldStart != null) onHoldStart.run();
                    return true;
                }
                return super.performAccessibilityAction(host,
                    action, args);
            }

            @Override
            public void sendAccessibilityEvent(View host,
                    int eventType) {
                if (eventType == AccessibilityEvent
                        .TYPE_VIEW_LONG_CLICKED) {
                    return;
                }
                super.sendAccessibilityEvent(host, eventType);
            }
        });
    }
}
