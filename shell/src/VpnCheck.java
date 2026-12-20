package __PACKAGE__;

import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.provider.Settings;
import org.json.JSONObject;

/**
 * VPN block for the PUBLIC app only (owner rule, 2026-12-17): while a
 * VPN is on, BCW Tools Pro does not open, so the user's real country
 * is known and fake accounts are prevented. The admin can allow VPN
 * for users in Announcements and settings ("Allow VPN for users",
 * backend field allowVpn in GET /api/settings); that answer is cached
 * in bcw_allow_vpn. If the settings fetch fails, the cached value is
 * used, and with no cache the default is block (allowVpn = false).
 * The Admin app is exempt and never calls this. The Document Reader
 * intent path never calls this either, so a document opened from
 * Files/Share still opens straight away.
 */
public final class VpnCheck {
    private VpnCheck() {}

    static final String BLOCK_MESSAGE =
        "Please turn off your VPN to use BCW Tools Pro, so your real "
            + "country is known and fake accounts are prevented. "
            + "\u0628\u0631\u0627\u06c1 \u06a9\u0631\u0645 BCW Tools Pro "
            + "\u0627\u0633\u062a\u0639\u0645\u0627\u0644 \u06a9\u0631\u0646\u06d2 "
            + "\u06a9\u06d2 \u0644\u06cc\u06d2 VPN \u0628\u0646\u062f \u06a9\u0631 "
            + "\u062f\u06cc\u06ba\u060c \u062a\u0627\u06a9\u06c1 \u0622\u067e "
            + "\u06a9\u0627 \u0627\u0635\u0644 \u0645\u0644\u06a9 \u0645\u0639\u0644\u0648\u0645 "
            + "\u06c1\u0648 \u0633\u06a9\u06d2 \u0627\u0648\u0631 \u062c\u0639\u0644\u06cc "
            + "\u0627\u06a9\u0627\u0624\u0646\u0679\u0633 \u0631\u0648\u06a9\u06d2 "
            + "\u062c\u0627 \u0633\u06a9\u06cc\u06ba\u06d4";

    private static boolean gateInFlight;
    private static Runnable queuedProceed;

    /** True when the active network goes through a VPN transport. */
    public static boolean isVpnActive(Context ctx) {
        try {
            ConnectivityManager cm = (ConnectivityManager)
                ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            if (Build.VERSION.SDK_INT >= 23) {
                Network network = cm.getActiveNetwork();
                if (network == null) return false;
                NetworkCapabilities caps = cm.getNetworkCapabilities(network);
                return caps != null
                    && caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN);
            }
            android.net.NetworkInfo info = cm.getActiveNetworkInfo();
            return info != null && info.getType() == ConnectivityManager.TYPE_VPN;
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean cachedAllowVpn(Context ctx) {
        return ApiClient.prefBool(ctx, "bcw_allow_vpn");
    }

    /** Read allowVpn from a /api/settings answer (flat or nested). */
    private static void cacheFromSettings(Context ctx, JSONObject data) {
        JSONObject source = data;
        if (!source.has("allowVpn")) {
            JSONObject nested = ApiClient.obj(data, "settings");
            if (nested.has("allowVpn")) source = nested;
        }
        if (source.has("allowVpn")) {
            ApiClient.putPrefBool(ctx, "bcw_allow_vpn",
                ApiClient.b(source, "allowVpn"));
        }
    }

    /** Refresh the cached allowVpn answer without blocking anything. */
    private static void refreshCache(final MainActivity act) {
        ApiClient.get(act, "/api/settings", false, new ApiClient.Callback() {
            public void onOk(JSONObject data) { cacheFromSettings(act, data); }
            public void onError(ApiClient.ApiException e) { /* keep cache */ }
        });
    }

    /**
     * Boot gate (public app): proceed at once when no VPN is on; when a
     * VPN is on, ask the server whether VPN is allowed for users and
     * either proceed or show the "VPN is on" screen. Fetch failure
     * falls back to the cache, default block.
     */
    public static void gate(final MainActivity act, final Runnable proceed) {
        if (ApiClient.isAdmin() || !isVpnActive(act)) {
            if (!ApiClient.isAdmin()) refreshCache(act);
            proceed.run();
            return;
        }
        if (gateInFlight) {
            // Never drop the caller's proceed: boot would hang
            // on whatever screen is showing.
            queuedProceed = proceed;
            return;
        }
        gateInFlight = true;
        ApiClient.get(act, "/api/settings", false, new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                gateInFlight = false;
                cacheFromSettings(act, data);
                if (act.isFinishing()) return;
                if (cachedAllowVpn(act)) {
                    proceed.run();
                    Runnable queued = queuedProceed;
                    queuedProceed = null;
                    if (queued != null && queued != proceed) queued.run();
                } else showBlockScreen(act);
            }
            public void onError(ApiClient.ApiException e) {
                gateInFlight = false;
                if (act.isFinishing()) return;
                if (cachedAllowVpn(act)) {
                    proceed.run();
                    Runnable queued = queuedProceed;
                    queuedProceed = null;
                    if (queued != null && queued != proceed) queued.run();
                } else showBlockScreen(act);
            }
        });
    }

    /**
     * Same check before a log in / register submit, in case the VPN was
     * turned on after the app opened. The form stays filled; a blocked
     * submit only shows the plain message on the same screen.
     */
    public static void checkBeforeSubmit(final MainActivity act,
                                         final Ui.Screen screen,
                                         final Runnable proceed) {
        if (ApiClient.isAdmin() || !isVpnActive(act)) {
            proceed.run();
            return;
        }
        screen.info("Checking VPN, please wait");
        ApiClient.get(act, "/api/settings", false, new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                cacheFromSettings(act, data);
                if (!act.isCurrent(screen)) return;
                if (cachedAllowVpn(act)) proceed.run();
                else screen.err(BLOCK_MESSAGE);
            }
            public void onError(ApiClient.ApiException e) {
                if (!act.isCurrent(screen)) return;
                if (cachedAllowVpn(act)) proceed.run();
                else screen.err(BLOCK_MESSAGE);
            }
        });
    }

    /** Full block screen; tagline comes from Ui.Screen automatically. */
    private static void showBlockScreen(final MainActivity act) {
        Ui.Screen screen = new Ui.Screen(act, "VPN is on");
        screen.line(BLOCK_MESSAGE);
        screen.hint("Turn the VPN off, then tap Check again. "
            + "VPN \u0628\u0646\u062f \u06a9\u0631\u06cc\u06ba\u060c \u067e\u06be\u0631 Check again \u067e\u0631 \u0679\u06cc\u067e \u06a9\u0631\u06cc\u06ba\u06d4");
        screen.placeStatus();
        screen.button("Check again", new Ui.Action() {
            public void run() {
                // Re-runs the boot gate: proceeds when the VPN is off
                // (or now allowed), otherwise this screen comes back.
                screen.info("Checking, please wait");
                act.continueBoot();
            }
        });
        screen.button("Open VPN settings", new Ui.Action() {
            public void run() {
                try {
                    act.startActivity(
                        new Intent(Settings.ACTION_VPN_SETTINGS));
                } catch (Exception e) {
                    try {
                        act.startActivity(new Intent(
                            Settings.ACTION_WIRELESS_SETTINGS));
                    } catch (Exception ignored) {
                        act.announceCurrent(
                            "Could not open VPN settings on this "
                                + "phone. Please open Settings and "
                                + "turn the VPN off. "
                                + "\u0627\u0633 \u0641\u0648\u0646 \u067e\u0631 VPN settings \u0646\u06c1\u06cc\u06ba \u06a9\u06be\u0644 \u0633\u06a9\u06cc\u06ba\u06d4 Settings \u06a9\u06be\u0648\u0644 \u06a9\u0631 VPN \u0628\u0646\u062f \u06a9\u0631 \u062f\u06cc\u06ba\u06d4");
                    }
                }
            }
        });
        act.navResetScreen(screen);
    }
}
