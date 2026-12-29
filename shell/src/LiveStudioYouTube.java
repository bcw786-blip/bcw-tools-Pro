package __PACKAGE__;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.Intent;
import android.util.Log;
import com.google.android.gms.auth.api.identity.AuthorizationClient;
import com.google.android.gms.auth.api.identity.AuthorizationRequest;
import com.google.android.gms.auth.api.identity.AuthorizationResult;
import com.google.android.gms.auth.api.identity.Identity;
import com.google.android.gms.auth.api.identity.RevokeAccessRequest;
import com.google.android.gms.common.api.ApiException;
import com.google.android.gms.common.api.Scope;
import com.google.android.gms.tasks.OnFailureListener;
import com.google.android.gms.tasks.OnSuccessListener;
import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Connect YouTube channel for BCW Live Studio.
 *
 * Google's Android AuthorizationClient client-side access asks
 * for exactly one scope (youtube.force-ssl, the narrower of the
 * two scopes the YouTube Live API accepts). No Web application
 * client, client secret or billing is needed: Google identifies
 * this Android app by package name and signing certificate.
 * The phone receives a short-lived access token and sends it to
 * BCW over authenticated HTTPS; the server validates it, stores
 * it encrypted bound to the BCW account, and uses it for YouTube
 * Live API calls. No token is stored or logged on the phone.
 * While the Google grant remains valid, the phone silently asks
 * AuthorizationClient for a fresh token before prepare, start
 * and stop. In Google Testing the grant expires about 7 days
 * after consent and the member reconnects. A prepared
 * broadcast's ingestion address and stream name exist only in
 * the RuntimeOverride handed to the engine for that live.
 *
 * The same button and code serve Google Testing now and
 * verified Production later: only the server-side mode and the
 * Google project publishing state change.
 */
public final class LiveStudioYouTube {

    private LiveStudioYouTube() {}

    public static final String SCOPE =
        "https://www.googleapis.com/auth/youtube.force-ssl";
    static final int REQ_AUTHORIZE = 24111;

    public interface StatusCallback {
        void onStatus(JSONObject data);
        void onError(String message);
    }

    public interface ActionCallback {
        void onDone(String message);
        void onError(String message);
    }

    public interface PrepareCallback {
        void onPrepared(
            LiveStudioEngine.RuntimeOverride override,
            String broadcastId, String message);
        void onError(String message);
    }

    private static JSONObject lastStatus;
    private static WeakReference<MainActivity> latestActivity;
    private static android.content.Context appContext;

    private static void remember(MainActivity act) {
        if (act == null) return;
        latestActivity = new WeakReference<MainActivity>(act);
        appContext = act.getApplicationContext();
    }

    private static MainActivity currentActivity(
            MainActivity fallback) {
        MainActivity act = latestActivity == null ? null
            : latestActivity.get();
        if (act != null && !act.isFinishing()) return act;
        if (fallback != null && !fallback.isFinishing()) {
            return fallback;
        }
        return null;
    }

    private static void announce(MainActivity fallback,
            String message) {
        MainActivity act = currentActivity(fallback);
        if (act != null && message != null
                && !message.isEmpty()) {
            act.announceCurrent(message);
        }
    }

    // No failure on the Connect YouTube path may throw the
    // member out of the app (owner phone 2026-12-26: tapping
    // Connect YouTube crashed with no chooser and no error).
    // Every callback below is delivered through these guards:
    // a fault in a callback itself falls back to announcing
    // the same clear message in the app instead of crashing.
    private static void safeError(MainActivity act,
            ActionCallback cb, String message) {
        String msg = message == null || message.isEmpty()
            ? "YouTube connection did not finish. Tap Connect "
                + "YouTube channel and try again, or use Add "
                + "YouTube stream key instead."
            : message;
        try {
            if (cb != null) { cb.onError(msg); return; }
        } catch (Throwable t) {
            Log.e("BCW", "YouTube error callback failed", t);
        }
        announce(act, msg);
    }

    private static void safeDone(MainActivity act,
            ActionCallback cb, String message) {
        try {
            if (cb != null) { cb.onDone(message); return; }
        } catch (Throwable t) {
            Log.e("BCW", "YouTube done callback failed", t);
            safeError(act, null,
                "YouTube connection finished, but BCW could "
                + "not show the result. Tap Refresh YouTube "
                + "connection status to check.");
            return;
        }
        announce(act, message);
    }

    private static void safePrepareError(MainActivity act,
            PrepareCallback cb, String message) {
        try {
            if (cb != null) { cb.onError(message); return; }
        } catch (Throwable t) {
            Log.e("BCW", "YouTube prepare error failed", t);
        }
        announce(act, message);
    }

    private static void safeTokenError(MainActivity act,
            TokenCallback cb, String message) {
        try {
            if (cb != null) { cb.onError(message); return; }
        } catch (Throwable t) {
            Log.e("BCW", "YouTube token error callback failed", t);
        }
        announce(act, message);
    }
    private interface TokenCallback {
        void onToken(String accessToken);
        void onError(String message);
    }
    private static TokenCallback pendingTokenCallback;
    private static final Map<String, String> activeBroadcasts =
        new ConcurrentHashMap<String, String>();
    private static final Set<String> stoppingBroadcasts =
        Collections.newSetFromMap(
            new ConcurrentHashMap<String, Boolean>());

    public static JSONObject lastStatus() { return lastStatus; }

    public static void fetchStatus(final MainActivity act,
            final StatusCallback cb) {
        remember(act);
        try {
            ApiClient.get(act,
                "/api/live-studio/youtube/status", true,
                new ApiClient.Callback() {
                    public void onOk(JSONObject data) {
                        lastStatus = data;
                        try {
                            if (cb != null) cb.onStatus(data);
                        } catch (Throwable t) {
                            Log.e("BCW",
                                "YouTube status callback failed",
                                t);
                            announce(act,
                                "YouTube connection could not "
                                + "open. Tap Connect YouTube "
                                + "channel and try again, or "
                                + "use Add YouTube stream key "
                                + "instead.");
                        }
                    }
                    public void onError(
                            ApiClient.ApiException e) {
                        try {
                            if (cb != null) {
                                cb.onError(e.getMessage());
                            }
                        } catch (Throwable t) {
                            Log.e("BCW",
                                "YouTube status error failed",
                                t);
                            announce(act, e.getMessage());
                        }
                    }
                });
        } catch (Throwable t) {
            Log.e("BCW", "YouTube status request failed", t);
            try {
                if (cb != null) {
                    cb.onError("YouTube connection could not "
                        + "open. Check the internet and tap "
                        + "Connect YouTube channel again.");
                }
            } catch (Throwable ignored) {}
        }
    }

    public static void fetchCategories(final MainActivity act,
            final StatusCallback cb) {
        remember(act);
        try {
            ApiClient.get(act,
                "/api/live-studio/youtube/categories?regionCode=PK",
                true, new ApiClient.Callback() {
                    public void onOk(JSONObject data) {
                        try {
                            if (cb != null) cb.onStatus(data);
                        } catch (Throwable t) {
                            Log.e("BCW",
                                "YouTube categories failed", t);
                            announce(act,
                                "YouTube categories could not "
                                + "load. Try again.");
                        }
                    }
                    public void onError(
                            ApiClient.ApiException e) {
                        try {
                            if (cb != null) {
                                cb.onError(e.getMessage());
                            }
                        } catch (Throwable t) {
                            announce(act, e.getMessage());
                        }
                    }
                });
        } catch (Throwable t) {
            Log.e("BCW", "YouTube categories request failed", t);
            try {
                if (cb != null) {
                    cb.onError("YouTube categories could not "
                        + "load. Try again.");
                }
            } catch (Throwable ignored) {}
        }
    }

    /** Connect or reconnect. Google's account chooser lets a
     *  Brand Account channel be chosen; client-side access
     *  returns a short-lived access token, no secret needed. */
    public static void connect(final MainActivity act,
            final String destinationId,
            final ActionCallback cb) {
        remember(act);
        try {
            fetchStatus(act, new StatusCallback() {
                public void onStatus(JSONObject data) {
                    try {
                        if (!ApiClient.b(data, "configured")) {
                            safeError(act, cb,
                                ApiClient.s(data, "message"));
                            return;
                        }
                        authorize(act,
                            AuthorizationRequest.Prompt
                                .SELECT_ACCOUNT,
                            new TokenCallback() {
                                public void onToken(
                                        String accessToken) {
                                    sendConnect(act,
                                        destinationId,
                                        accessToken, cb);
                                }
                                public void onError(
                                        String message) {
                                    safeError(act, cb, message);
                                }
                            });
                    } catch (Throwable t) {
                        Log.e("BCW",
                            "Connect YouTube failed", t);
                        safeError(act, cb,
                            "Google account chooser could not "
                            + "open. Tap Connect YouTube "
                            + "channel and try again, or use "
                            + "Add YouTube stream key instead.");
                    }
                }
                public void onError(String message) {
                    safeError(act, cb, message);
                }
            });
        } catch (Throwable t) {
            Log.e("BCW", "Connect YouTube failed", t);
            safeError(act, cb,
                "Google account chooser could not open. Tap "
                + "Connect YouTube channel and try again, or "
                + "use Add YouTube stream key instead.");
        }
    }

    /** Fresh short-lived token. With a valid grant this is
     *  silent; if Google needs account choice or consent again
     *  (for example after Testing expiry) its own screen opens. */
    private static void freshToken(MainActivity act,
            TokenCallback cb) {
        MainActivity current = currentActivity(act);
        if (current == null) {
            safeTokenError(act, cb,
                "YouTube needs a fresh Google "
                + "permission. Open BCW and tap Reconnect "
                + "YouTube channel.");
            return;
        }
        authorize(current,
            AuthorizationRequest.Prompt.NOT_SET, cb);
    }

    private static void authorize(final MainActivity act,
            int prompt, final TokenCallback cb) {
        remember(act);
        try {
            // Clear in-app error, never a crash, when Google
            // Play services is missing, disabled or too old
            // for the account chooser.
            int gms = com.google.android.gms.common
                .GoogleApiAvailability.getInstance()
                .isGooglePlayServicesAvailable(act);
            if (gms != com.google.android.gms.common
                    .ConnectionResult.SUCCESS) {
                safeTokenError(act, cb,
                    "Google Play services is not ready on "
                    + "this phone, so the Google account "
                    + "chooser cannot open. Update or enable "
                    + "Google Play services, then tap Connect "
                    + "YouTube channel again, or use Add "
                    + "YouTube stream key instead.");
                return;
            }
            AuthorizationRequest request =
                new AuthorizationRequest.Builder()
                    .setRequestedScopes(Collections.singletonList(
                        new Scope(SCOPE)))
                    .setPrompt(prompt)
                    .build();
            AuthorizationClient client =
                Identity.getAuthorizationClient(act);
            client.authorize(request)
                .addOnSuccessListener(
                    new OnSuccessListener<AuthorizationResult>() {
                        public void onSuccess(
                                AuthorizationResult result) {
                            // Listener faults must become an
                            // in-app error, not a crash: this
                            // callback runs outside the button
                            // action guard.
                            try {
                                handleResult(act, result, cb);
                            } catch (Throwable t) {
                                Log.e("BCW",
                                    "Google authorization "
                                    + "result failed", t);
                                safeTokenError(act, cb,
                                    "Google account chooser "
                                    + "could not open. Tap "
                                    + "Connect YouTube channel "
                                    + "and try again, or use "
                                    + "Add YouTube stream key "
                                    + "instead.");
                            }
                        }
                    })
                .addOnFailureListener(new OnFailureListener() {
                    public void onFailure(Exception e) {
                        safeTokenError(act, cb,
                            plainGoogleError(e));
                    }
                });
        } catch (Throwable t) {
            Log.e("BCW", "Google authorization failed", t);
            safeTokenError(act, cb,
                "Google authorization could not open on "
                + "this phone. Update Google Play services, then "
                + "try again, or use a stream-key destination.");
        }
    }

    private static void handleResult(final MainActivity act,
            AuthorizationResult result,
            final TokenCallback cb) {
        try {
            if (result == null) {
                safeTokenError(act, cb,
                    "Google did not return a result. Tap "
                    + "Connect YouTube channel and try again.");
                return;
            }
            if (result.hasResolution()) {
                PendingIntent pending =
                    result.getPendingIntent();
                if (pending == null
                        || pending.getIntentSender() == null) {
                    safeTokenError(act, cb,
                        "Google could not open the account "
                        + "chooser. Tap Connect YouTube "
                        + "channel and try again.");
                    return;
                }
                MainActivity current = currentActivity(act);
                if (current == null || current.isFinishing()
                        || current.isDestroyed()) {
                    safeTokenError(act, cb,
                        "Google account chooser could not "
                        + "open because BCW was closing. "
                        + "Open BCW and tap Connect YouTube "
                        + "channel again.");
                    return;
                }
                pendingTokenCallback = cb;
                try {
                    current.startIntentSenderForResult(
                        pending.getIntentSender(), REQ_AUTHORIZE,
                        null, 0, 0, 0);
                } catch (Throwable t) {
                    pendingTokenCallback = null;
                    Log.e("BCW",
                        "Google chooser launch failed", t);
                    safeTokenError(act, cb,
                        "Google could not open the account "
                        + "chooser. Tap Connect YouTube "
                        + "channel and try again, or use "
                        + "Add YouTube stream key instead.");
                }
                return;
            }
            String accessToken = result.getAccessToken();
            java.util.List<String> granted =
                result.getGrantedScopes();
            if (accessToken == null || accessToken.isEmpty()) {
                safeTokenError(act, cb,
                    "Google did not give BCW permission. "
                    + "Tap Reconnect YouTube channel and allow "
                    + "the YouTube permission.");
                return;
            }
            if (granted != null && !granted.isEmpty()
                    && !granted.contains(SCOPE)) {
                safeTokenError(act, cb,
                    "The YouTube permission BCW needs was "
                    + "not allowed. Tap Reconnect YouTube "
                    + "channel and allow the YouTube "
                    + "permission.");
                return;
            }
            try {
                cb.onToken(accessToken);
            } catch (Throwable t) {
                Log.e("BCW", "YouTube token callback failed", t);
                announce(act,
                    "Google gave permission, but BCW could "
                    + "not finish connecting. Tap Connect "
                    + "YouTube channel and try again.");
            }
        } catch (Throwable t) {
            Log.e("BCW", "Google result handling failed", t);
            safeTokenError(act, cb,
                "Google authorization did not finish. Tap "
                + "Connect YouTube channel and try again, or "
                + "use Add YouTube stream key instead.");
        }
    }

    private static void sendConnect(final MainActivity act,
            final String destinationId, String accessToken,
            final ActionCallback cb) {
        try {
            ApiClient.post(act,
                "/api/live-studio/youtube/connect",
                ApiClient.body("accessToken", accessToken),
                new ApiClient.Callback() {
                    public void onOk(JSONObject data) {
                        try {
                            JSONObject connection =
                                ApiClient.obj(data,
                                    "connection");
                            applyConnection(act,
                                destinationId, connection);
                            fetchStatus(act, null);
                            String message =
                                ApiClient.s(data, "message");
                            safeDone(act, cb, message.isEmpty()
                                ? "YouTube channel connected."
                                : message);
                        } catch (Throwable t) {
                            Log.e("BCW",
                                "YouTube connect reply failed",
                                t);
                            safeError(act, cb,
                                "Google gave permission, but "
                                + "BCW could not finish "
                                + "connecting. Tap Refresh "
                                + "YouTube connection status, "
                                + "or tap Connect YouTube "
                                + "channel again.");
                        }
                    }
                    public void onError(
                            ApiClient.ApiException e) {
                        safeError(act, cb, e.getMessage());
                    }
                });
        } catch (Throwable t) {
            Log.e("BCW", "YouTube connect request failed", t);
            safeError(act, cb,
                "Google gave permission, but BCW could not "
                + "finish connecting. Check the internet and "
                + "tap Connect YouTube channel again.");
        }
    }

    /** Forwarded from LiveStudio.onActivityResult. */
    public static boolean onActivityResult(MainActivity act,
            int requestCode, int resultCode, Intent data) {
        if (requestCode != REQ_AUTHORIZE) return false;
        remember(act);
        TokenCallback cb = pendingTokenCallback;
        pendingTokenCallback = null;
        if (cb == null) {
            // The app process/activity was recreated while
            // Google's chooser was open. Say so in the app
            // instead of silently doing nothing.
            announce(act,
                "YouTube connection was interrupted before "
                + "it finished. Nothing was connected. Tap "
                + "Connect YouTube channel and try again.");
            return true;
        }
        if (resultCode != Activity.RESULT_OK || data == null) {
            safeTokenError(act, cb,
                "YouTube connection was cancelled. "
                + "Nothing was connected.");
            return true;
        }
        try {
            AuthorizationResult result = Identity
                .getAuthorizationClient(act)
                .getAuthorizationResultFromIntent(data);
            handleResult(act, result, cb);
        } catch (Throwable t) {
            Log.e("BCW", "Google chooser result failed", t);
            safeTokenError(act, cb, plainGoogleError(t));
        }
        return true;
    }

    private static String plainGoogleError(Throwable e) {
        int code = e instanceof ApiException
            ? ((ApiException) e).getStatusCode() : -1;
        if (code == 12501) {
            return "YouTube connection was cancelled or Google "
                + "blocked it. Nothing was connected. If Google "
                + "said access is blocked, the app is in testing, "
                + "or only test users can continue, this Gmail is "
                + "not in the Owner's Google test list yet. Ask "
                + "the Owner to add this Gmail, or use Add "
                + "YouTube stream key instead.";
        }
        if (code == 7) {
            return "No internet connection for Google. Check "
                + "the internet and try again.";
        }
        if (code == 10) {
            return "Google does not recognise this BCW app yet. "
                + "The Owner must finish the Google Cloud Android "
                + "client setup for this app package and signing "
                + "certificate. The stream-key destination still "
                + "works.";
        }
        if (code == 12500) {
            return "Google sign-in could not finish on this "
                + "phone. If Google said access is blocked or "
                + "only test users can continue, this Gmail is "
                + "not in the Owner's Google test list yet. Ask "
                + "the Owner to add this Gmail, update Google "
                + "Play services, or use Add YouTube stream key "
                + "instead.";
        }
        return "Google authorization did not finish. If Google "
            + "said access is blocked, the app is in testing, or "
            + "only test users can continue, this Gmail is not "
            + "in the Owner's Google test list yet. Ask the "
            + "Owner to add this Gmail, tap Connect YouTube "
            + "channel and try again, or use Add YouTube stream "
            + "key instead.";
    }

    private static void applyConnection(MainActivity act,
            String destinationId, JSONObject connection) {
        if (connection == null || connection.length() == 0) return;
        LiveStudioStore.State st = LiveStudioStore.load(act);
        LiveStudioStore.Destination d =
            st.destinationById(destinationId);
        if (d == null) return;
        d.kind = "youtube_connect";
        d.platform = "youtube";
        d.channelId = ApiClient.s(connection, "channelId");
        d.channelTitle =
            ApiClient.s(connection, "channelTitle");
        d.channelHandle =
            ApiClient.s(connection, "channelHandle");
        if (!d.channelTitle.isEmpty()
                && ("YouTube".equals(d.name)
                    || "YouTube connected channel".equals(d.name)
                    || d.name.isEmpty())) {
            d.name = d.channelTitle;
        }
        // Never persist an ingestion target for this kind.
        d.serverUrl = "";
        d.streamKey = "";
        LiveStudioStore.save(act, st);
        LiveStudioEngine.get(act).updateState(st);
    }

    public static void refreshConnection(
            final MainActivity act, final String destinationId,
            final ActionCallback cb) {
        fetchStatus(act, new StatusCallback() {
            public void onStatus(JSONObject data) {
                JSONObject connection =
                    ApiClient.obj(data, "connection");
                if (connection != null
                        && connection.length() > 0) {
                    applyConnection(act, destinationId,
                        connection);
                }
                String message = ApiClient.s(data, "message");
                String warning =
                    ApiClient.s(data, "testingWarning");
                safeDone(act, cb, (message.isEmpty()
                    ? "YouTube connection status refreshed."
                    : message)
                    + (warning.isEmpty() ? "" : " " + warning)
                    + channelsWords(data));
            }
            public void onError(String message) {
                safeError(act, cb, message);
            }
        });
    }

    public static void disconnect(final MainActivity act,
            final String destinationId,
            final ActionCallback cb) {
        remember(act);
        ApiClient.post(act,
            "/api/live-studio/youtube/disconnect",
            new JSONObject(), new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    LiveStudioStore.State st =
                        LiveStudioStore.load(act);
                    LiveStudioStore.Destination d =
                        st.destinationById(destinationId);
                    if (d != null) {
                        d.channelId = "";
                        d.channelHandle = "";
                        d.serverUrl = "";
                        d.streamKey = "";
                        LiveStudioStore.save(act, st);
                        LiveStudioEngine.get(act)
                            .updateState(st);
                    }
                    try {
                        Identity.getAuthorizationClient(act)
                            .revokeAccess(
                                RevokeAccessRequest.builder()
                                    .setScopes(Collections
                                        .singletonList(
                                            new Scope(SCOPE)))
                                    .build());
                    } catch (Throwable ignored) {}
                    fetchStatus(act, null);
                    String message =
                        ApiClient.s(data, "message");
                    safeDone(act, cb, message.isEmpty()
                        ? "YouTube channel disconnected."
                        : message);
                }
                public void onError(ApiClient.ApiException e) {
                    safeError(act, cb, e.getMessage());
                }
            });
    }

    /** Create/bind the YouTube broadcast on the server and hand
     *  back the one-live publish target in memory only. */
    public static void prepare(final MainActivity act,
            final LiveStudioStore.Destination d,
            LiveStudioStore.Settings settings,
            final PrepareCallback cb) {
        remember(act);
        freshToken(act, new TokenCallback() {
            public void onToken(String accessToken) {
                prepareWithToken(act, d, settings,
                    accessToken, cb);
            }
            public void onError(String message) {
                safePrepareError(act, cb, message);
            }
        });
    }

    private static void prepareWithToken(
            final MainActivity act,
            final LiveStudioStore.Destination d,
            LiveStudioStore.Settings settings,
            String accessToken,
            final PrepareCallback cb) {
        JSONObject body = ApiClient.body(
            "accessToken", accessToken,
            "destinationId", d.id,
            "channelId", d.channelId,
            "title", d.title == null ? "" : d.title.trim(),
            "description", d.description == null
                ? "" : d.description,
            "privacy", d.privacy,
            "categoryId", d.categoryId,
            "width", settings.width,
            "height", settings.height,
            "fps", settings.fps);
        ApiClient.post(act,
            "/api/live-studio/youtube/broadcasts/prepare", body,
            new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    String broadcastId =
                        ApiClient.s(data, "broadcastId");
                    String address =
                        ApiClient.s(data, "ingestionAddress");
                    String streamName =
                        ApiClient.s(data, "streamName");
                    if (broadcastId.isEmpty()
                            || address.isEmpty()
                            || streamName.isEmpty()) {
                        safePrepareError(act, cb,
                            "YouTube did not give BCW a "
                            + "place to send this live. Try "
                            + "again, or use a stream-key "
                            + "destination.");
                        return;
                    }
                    activeBroadcasts.put(d.id, broadcastId);
                    ensureStoppedHook(act);
                    try {
                        cb.onPrepared(
                            new LiveStudioEngine
                                .RuntimeOverride(
                                    address, streamName),
                            broadcastId,
                            ApiClient.s(data, "message"));
                    } catch (Throwable t) {
                        Log.e("BCW",
                            "YouTube prepared callback failed",
                            t);
                        announce(act,
                            "YouTube live was prepared, but "
                            + "BCW could not start it. Stop "
                            + "and try Go live again.");
                    }
                }
                public void onError(ApiClient.ApiException e) {
                    safePrepareError(act, cb,
                        e.getMessage());
                }
            });
    }

    private static void ensureStoppedHook(MainActivity act) {
        remember(act);
        // Do not capture this Activity in the engine hook:
        // Android may recreate it during a long live. The
        // stop call uses the application context and only
        // announces through the newest live Activity.
        LiveStudioEngine.get(act)
            .setDestinationStoppedListener(
                new LiveStudioEngine
                        .DestinationStoppedListener() {
                    public void onDestinationStopped(
                            String destinationId) {
                        stopBroadcast(currentActivity(null),
                            destinationId, null);
                    }
                });
    }

    /** After RTMP is publishing, ask YouTube to start the
     *  broadcast. Bounded retries only while going live; no
     *  background polling after that. */
    public static void startWhenStreaming(
            final MainActivity act,
            final String destinationId) {
        remember(act);
        final String broadcastId =
            activeBroadcasts.get(destinationId);
        if (broadcastId == null) return;
        new Thread(new Runnable() {
            public void run() {
                LiveStudioEngine engine =
                    LiveStudioEngine.get(act);
                for (int i = 0; i < 90; i++) {
                    if (!broadcastId.equals(
                            activeBroadcasts.get(destinationId))) {
                        return;
                    }
                    if (engine.isDestinationLive(destinationId)) {
                        requestStart(act, destinationId,
                            broadcastId, 0);
                        return;
                    }
                    try { Thread.sleep(1000); }
                    catch (InterruptedException e) { return; }
                }
                announce(act, "YouTube has not "
                    + "received the stream yet. Check "
                    + "Stream health and your internet. "
                    + "Other destinations are not affected.");
            }
        }, "bcw-youtube-start").start();
    }

    private static void requestStart(final MainActivity act,
            final String destinationId,
            final String broadcastId, final int attempt) {
        freshToken(act, new TokenCallback() {
            public void onToken(String accessToken) {
                requestStartWithToken(act, destinationId,
                    broadcastId, attempt, accessToken);
            }
            public void onError(String message) {
                announce(act, message);
            }
        });
    }

    private static void requestStartWithToken(
            final MainActivity act,
            final String destinationId,
            final String broadcastId, final int attempt,
            String accessToken) {
        ApiClient.postBackground(
            act == null ? appContext : act,
            "/api/live-studio/youtube/broadcasts/start",
            ApiClient.body("broadcastId", broadcastId,
                "accessToken", accessToken),
            new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    String message =
                        ApiClient.s(data, "message");
                    announce(act, message);
                }
                public void onError(ApiClient.ApiException e) {
                    if (e.extraBool("retryable")
                            && attempt < 20
                            && broadcastId.equals(activeBroadcasts
                                .get(destinationId))) {
                        new Thread(new Runnable() {
                            public void run() {
                                try { Thread.sleep(3000); }
                                catch (InterruptedException x) {
                                    return;
                                }
                                requestStart(act, destinationId,
                                    broadcastId, attempt + 1);
                            }
                        }, "bcw-youtube-start-retry").start();
                    } else if (broadcastId.equals(
                            activeBroadcasts.get(destinationId))) {
                        announce(act, e.getMessage());
                    }
                }
            });
    }

    public static void stopBroadcast(final MainActivity act,
            final String destinationId,
            final ActionCallback cb) {
        remember(act);
        final String broadcastId =
            activeBroadcasts.remove(destinationId);
        if (broadcastId == null) {
            safeDone(act, cb, "");
            return;
        }
        if (!stoppingBroadcasts.add(broadcastId)) {
            safeDone(act, cb, "");
            return;
        }
        freshToken(act, new TokenCallback() {
            public void onToken(String accessToken) {
                stopWithToken(act, destinationId, broadcastId,
                    accessToken, cb);
            }
            public void onError(String message) {
                // Stored token may still be valid; try it so a
                // live is not left open only because silent
                // renewal could not run.
                stopWithToken(act, destinationId, broadcastId,
                    "", cb);
            }
        });
    }

    private static void stopWithToken(
            final MainActivity act,
            final String destinationId,
            final String broadcastId, String accessToken,
            final ActionCallback cb) {
        ApiClient.postBackground(
            act == null ? appContext : act,
            "/api/live-studio/youtube/broadcasts/stop",
            ApiClient.body("broadcastId", broadcastId,
                "accessToken", accessToken),
            new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    stoppingBroadcasts.remove(broadcastId);
                    String message =
                        ApiClient.s(data, "message");
                    safeDone(act, cb, message);
                }
                public void onError(ApiClient.ApiException e) {
                    stoppingBroadcasts.remove(broadcastId);
                    safeError(act, cb, e.getMessage());
                }
            });
    }

    public static boolean hasActiveBroadcast(
            String destinationId) {
        return activeBroadcasts.containsKey(destinationId);
    }

    /** Broadcast id of a connected YouTube live started from
     *  this phone, or "" (stream-key-only / not live). */
    public static String activeBroadcastId() {
        for (String id : activeBroadcasts.values()) {
            if (id != null && !id.isEmpty()) return id;
        }
        return "";
    }

    public interface CommentsCallback {
        void onComments(JSONObject data);
        void onError(String message);
    }

    /** One page of live comments for the connected broadcast.
     *  Stream-key-only destinations have no comments path; the
     *  caller says that honestly instead of calling this. */
    public static void fetchLiveComments(final MainActivity act,
            final String pageToken,
            final CommentsCallback cb) {
        remember(act);
        final String broadcastId = activeBroadcastId();
        if (broadcastId.isEmpty()) {
            if (cb != null) cb.onError(
                "Live comments work only with a connected "
                + "YouTube channel that is live now. A stream "
                + "key alone cannot read comments.");
            return;
        }
        freshToken(act, new TokenCallback() {
            public void onToken(String accessToken) {
                fetchCommentsWithToken(act, broadcastId,
                    pageToken, accessToken, cb);
            }
            public void onError(String message) {
                // Stored token may still work.
                fetchCommentsWithToken(act, broadcastId,
                    pageToken, "", cb);
            }
        });
    }

    private static void fetchCommentsWithToken(
            final MainActivity act, String broadcastId,
            String pageToken, String accessToken,
            final CommentsCallback cb) {
        ApiClient.post(act,
            "/api/live-studio/youtube/comments",
            ApiClient.body("broadcastId", broadcastId,
                "pageToken", pageToken == null ? "" : pageToken,
                "accessToken", accessToken),
            new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    if (cb != null) cb.onComments(data);
                }
                public void onError(ApiClient.ApiException e) {
                    if (cb != null) cb.onError(e.getMessage());
                }
            });
    }

    public static String channelsWords(JSONObject status) {
        JSONObject connection = status == null ? null
            : ApiClient.obj(status, "connection");
        JSONArray channels = connection == null
            ? new JSONArray()
            : ApiClient.arr(connection, "channels");
        if (channels.length() <= 1) return "";
        StringBuilder sb = new StringBuilder(
            "Google returned " + channels.length()
            + " channels for this account: ");
        for (int i = 0; i < channels.length(); i++) {
            JSONObject c = channels.optJSONObject(i);
            if (c == null) continue;
            if (i > 0) sb.append(", ");
            sb.append(ApiClient.s(c, "title"));
        }
        sb.append(". BCW broadcasts to the connected channel "
            + "shown above. To use another Brand Account "
            + "channel, tap Reconnect YouTube channel and "
            + "choose that account in Google's account chooser.");
        return sb.toString();
    }
}
