package __PACKAGE__;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

/**
 * Hold-to-talk local feedback sounds.
 *
 * Owner approved this exact pair on 2026-12-26; they are
 * permanent BCW sounds and must never change in any later
 * update. The open cue plays while the mic is still closed
 * and the mic opens only after the whole cue has finished
 * (each cue is 340 ms; the wait below is 370 ms), so the cue
 * is not sent live or recorded; the close cue plays only
 * after the mic closes. If a cue is ever missing from the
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

    /** Play open cue first (mic still closed), then open. */
    public static void playOpenThen(Context ctx,
            final Runnable openMic) {
        if (!openAvailable(ctx)
                || !ProtectedSounds.play(ctx, OPEN)) {
            openMic.run();
            return;
        }
        new Handler(Looper.getMainLooper()).postDelayed(
            openMic, 370);
    }

    /** Play close cue after the caller has closed the mic. */
    public static void playClose(Context ctx) {
        if (closeAvailable(ctx)) {
            ProtectedSounds.play(ctx, CLOSE);
        }
    }
}
