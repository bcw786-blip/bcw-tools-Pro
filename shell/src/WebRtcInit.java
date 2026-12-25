package __PACKAGE__;

import android.content.Context;
import org.webrtc.PeerConnectionFactory;

/** Process-wide WebRTC native initialisation, shared by Voice
 * Room and Live Studio guests. Initialising twice can abort
 * inside the native library (owner crash 2026-12-18), so every
 * caller must come through here. */
public final class WebRtcInit {
    private static boolean done;
    private WebRtcInit() {}
    public static synchronized void ensure(Context ctx) {
        if (done) return;
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions
                .builder(ctx.getApplicationContext())
                .createInitializationOptions());
        done = true;
    }
}
