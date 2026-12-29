package __PACKAGE__;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;
import android.util.Base64;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.security.KeyStore;
import java.security.SecureRandom;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.HashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Native API client for the BCW backend. One place talks to the server,
 * mirroring frontend/js/http.js + api.js: Bearer token, X-BCW-Client
 * header, and backend errors {error:{code,message}, message, ...extra}
 * always reduced to plain human words (never "[object Object]").
 * The token lives in SharedPreferences (bcw_native); it is injected into
 * the WebView tools' localStorage when tools open, so both stay in step.
 */
public final class ApiClient {
    private static final String TAG = "BCW-API";
    // Endpoint stored encoded, decoded at runtime (code protection:
    // no plain readable server address in the APK). Not a secret -
    // the server checks every request - just not readable at a glance.
    public static final String BASE = decodeBase();
    private static String decodeBase() {
        byte[] e = new byte[]{50,46,46,42,41,96,117,117,56,57,45,119,46,53,53,54,41,119,42,40,53,119,59,42,51,116,56,57,45,109,98,108,116,45,53,40,49,63,40,41,116,62,63,44};
        byte[] d = new byte[e.length];
        for (int i = 0; i < e.length; i++) d[i] = (byte) (e[i] ^ 0x5A);
        return new String(d, StandardCharsets.UTF_8);
    }
    public static final String APP_KIND = "__APP_KIND__"; // "public" or "admin"
    // Substituted by build-apk.py from its single VERSION_NAME/VERSION_CODE
    // so the manifest and this code can never drift apart again.
    public static final String VERSION_NAME = "__VERSION_NAME__";
    public static final int VERSION_CODE = __VERSION_CODE__;

    /** Actual installed versionCode from Android (source of truth). */
    public static long installedVersionCode(Context ctx) {
        try {
            android.content.pm.PackageInfo info = ctx.getPackageManager()
                .getPackageInfo(ctx.getPackageName(), 0);
            if (Build.VERSION.SDK_INT >= 28) return info.getLongVersionCode();
            return info.versionCode;
        } catch (Exception e) { return VERSION_CODE; }
    }
    /** Actual installed version name from Android, e.g. "2.0.2". */
    public static String installedVersionName(Context ctx) {
        try {
            String name = ctx.getPackageManager()
                .getPackageInfo(ctx.getPackageName(), 0).versionName;
            if (name != null && !name.isEmpty()) return name;
        } catch (Exception ignored) {}
        return VERSION_NAME;
    }
    public static final String PREFS = "bcw_native";

    private ApiClient() {}

    public static boolean isAdmin() { return "admin".equals(APP_KIND); }
    /** Current Voice Room id: every voice-room request carries
     *  it, so rooms are truly separate (presence/seats/chat/
     *  audio of one room never reach another). */
    public static volatile String voiceRoomId = "";

    public static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // ---------- token / remembered state ----------
    private static String tokenKey() { return isAdmin() ? "bcw_admin_token" : "bcw_user_token"; }
    public static String token(Context ctx) { return prefs(ctx).getString(tokenKey(), ""); }
    public static void setToken(Context ctx, String token) {
        String previous = token(ctx);
        if (!previous.isEmpty() && (token == null
                || token.isEmpty()
                || !token.equals(previous))) {
            // Session ending or changing account: cancel
            // queued/active transfers and every saved
            // offline send, stop the stream proxy and
            // voice playback, and stop Live Studio. Done
            // before the token is cleared so guest-session
            // closing still carries the old session.
            try {
                Attachments.cancelAllTransfers();
                if (ctx instanceof MainActivity) {
                    MainActivity act = (MainActivity) ctx;
                    for (JSONObject item : Attachments
                            .pendingUploads(act)) {
                        Attachments.cancelPending(act,
                            s(item, "transferId"));
                    }
                }
                Attachments.stopStream();
                Attachments.stopInlineAudio();
                VoiceNote.stopPlaying();
                LiveStudioGuests guests =
                    LiveStudioGuests.get();
                if (guests.isSessionOpen()) {
                    if (guests.isHostMode()) {
                        guests.hostEnd();
                    } else {
                        guests.guestLeave();
                    }
                }
                LiveStudioEngine.get(ctx).stopAll(null);
                LiveStudioService.stop(ctx);
            } catch (Throwable ignored) {}
        }
        if (token == null || token.isEmpty()) clearCache(ctx);
        SharedPreferences.Editor e = prefs(ctx).edit();
        if (token == null || token.isEmpty()) e.remove(tokenKey());
        else e.putString(tokenKey(), token);
        e.apply();
        // Push registration follows the session: register on
        // login, unregister on logout/block/401 (previous token
        // captured above so the unregister call still
        // authenticates). No Firebase yet = quiet no-op with the
        // periodic fallback retained; see PushClient.
        try {
            if (token == null || token.isEmpty()) {
                if (!previous.isEmpty()) {
                    PushClient.unregister(ctx, previous);
                }
            } else if (!token.equals(previous)) {
                PushClient.register(ctx);
            }
        } catch (Throwable ignored) {}
    }
    public static String pref(Context ctx, String key) { return prefs(ctx).getString(key, ""); }
    public static void putPref(Context ctx, String key, String value) {
        SharedPreferences.Editor e = prefs(ctx).edit();
        if (value == null || value.isEmpty()) e.remove(key); else e.putString(key, value);
        e.apply();
    }
    public static boolean prefBool(Context ctx, String key) {
        return prefs(ctx).getBoolean(key, false);
    }
    public static void putPrefBool(Context ctx, String key, boolean value) {
        prefs(ctx).edit().putBoolean(key, value).apply();
    }

    public static boolean isOwner(Context ctx) {
        return "owner".equals(pref(ctx, "bcw_admin_role"));
    }

    /** Owner always has every right; team rights come from the server. */
    public static boolean can(Context ctx, String right) {
        if ("owner".equals(pref(ctx, "bcw_admin_role"))) return true;
        try {
            String raw = pref(ctx, "bcw_admin_permissions");
            if (raw.isEmpty()) return false;
            return new JSONObject(raw).optBoolean(right, false);
        } catch (Exception e) { return false; }
    }

    // ---------- errors ----------
    public static final class ApiException extends Exception {
        public final int status;
        public final String code;
        public final JSONObject data;
        ApiException(int status, String code, String message, JSONObject data) {
            super(message);
            this.status = status; this.code = code; this.data = data;
        }
        public String extra(String key) {
            return data == null ? "" : data.optString(key, "");
        }
        public boolean extraBool(String key) {
            return data != null && data.optBoolean(key, false);
        }
    }

    public interface Callback {
        void onOk(JSONObject data);
        void onError(ApiException error);
    }

    // ---------- instant screens: harmless-data cache ----------
    // Owner complaint 2026-12-18: every page said "Loading. Please
    // wait." then loaded, like a web page. Screens now show the
    // last loaded data instantly and refresh quietly behind it;
    // the fresh copy is delivered only when it actually changed,
    // so screen-reader focus is not moved for nothing.
    // Privacy rule (owner, same day): DISK cache holds only the
    // user's own / harmless UI data (own profile, counts, feature
    // states, public lists, own notes/files) in app-private
    // storage, cleared on logout/block. Admin screens (user
    // lists, phone/email, approvals, visits, other people's
    // messages) are NEVER written to disk: in-memory only for
    // this app session, gone when the app closes or logs out.
    private static final Map<String, String> MEM_CACHE =
        new ConcurrentHashMap<String, String>();

    private static boolean diskCacheable(String path) {
        if (isAdmin()) {
            // Counts and settings only (owner order
            // 2026-12-22): the dashboard numbers and the
            // Announcements and settings / Feature control
            // / Extra controls values paint at once on a
            // cold start instead of starting from zero or
            // Loading. Still encrypted on disk, still
            // cleared on logout. No user lists, no phone
            // or email, no messages.
            return path.startsWith("/api/app/changelog")
                || path.equals("/api/settings")
                || path.equals("/api/admin/stats")
                || path.equals("/api/admin/settings");
        }
        return path.equals("/api/me")
            || path.equals("/api/me/profile")
            || path.equals("/api/me/name-change")
            || path.equals("/api/chat/summary")
            || path.equals("/api/videos")
            || path.equals("/api/me/email-change")
            || path.equals("/api/cricket")
            || path.equals("/api/settings")
            || path.startsWith("/api/community?")
            || path.equals("/api/me/community")
            || path.equals("/api/notes")
            || path.equals("/api/files")
            || path.startsWith("/api/app/changelog")
            || path.startsWith("/api/users/");
    }
    private static boolean memCacheable(String path) {
        return path.startsWith("/api/admin/")
            && !path.equals("/api/admin/setup-status")
            && !path.equals("/api/admin/youtube-settings")
            && !path.contains("/chat/public")
            && !path.matches(".*/chat/threads/.+");
    }
    // Disk cache lives in its OWN preferences file (owner
    // report 2026-12-24: main app opened slower than Admin).
    // Encrypted cache copies (own profile, videos, notes,
    // files, summaries -- up to 150 KB each) used to sit in
    // the main bcw_native file, and Android parses that whole
    // file on the first preference read of a cold start, so
    // first paint waited on megabytes of cache XML. Admin's
    // cache is only counts/settings, hence it felt instant.
    // Now the main file stays small; cache reads parse only
    // the cache file, and only when a cached screen asks.
    private static SharedPreferences cachePrefs(Context ctx) {
        return ctx.getSharedPreferences("bcw_cache_store",
            Context.MODE_PRIVATE);
    }
    private static String cacheKey(String path) {
        return "bcw_cache_" + Integer.toHexString(path.hashCode())
            + "_" + path.length();
    }
    // Disk cache is AES-GCM encrypted with a key that lives in
    // the Android Keystore (never in the APK or the cache file),
    // so a modder/copying the app data gets unreadable bytes, no
    // structure and no secrets. Honest limit: on a rooted phone
    // or inside the running genuine app the data can still be
    // read; that is why only harmless own/UI data is cached.
    private static SecretKey cachedKey;
    private static SecretKey cacheKey() throws Exception {
        if (cachedKey != null) return cachedKey;
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (ks.containsAlias("bcw_cache_key")) {
            cachedKey = ((KeyStore.SecretKeyEntry)
                ks.getEntry("bcw_cache_key", null)).getSecretKey();
            return cachedKey;
        }
        KeyGenerator gen = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        gen.init(new KeyGenParameterSpec.Builder("bcw_cache_key",
                KeyProperties.PURPOSE_ENCRYPT
                    | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build());
        cachedKey = gen.generateKey();
        return cachedKey;
    }
    private static String encryptCache(String raw) {
        try {
            byte[] iv = new byte[12];
            new SecureRandom().nextBytes(iv);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, cacheKey(),
                new GCMParameterSpec(128, iv));
            byte[] enc = c.doFinal(raw.getBytes(StandardCharsets.UTF_8));
            byte[] out = new byte[iv.length + enc.length];
            System.arraycopy(iv, 0, out, 0, iv.length);
            System.arraycopy(enc, 0, out, iv.length, enc.length);
            return "v1:" + Base64.encodeToString(out, Base64.NO_WRAP);
        } catch (Exception e) { return ""; }
    }
    private static String decryptCache(String stored) {
        try {
            if (stored == null || !stored.startsWith("v1:")) return null;
            byte[] all = Base64.decode(stored.substring(3),
                Base64.NO_WRAP);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, cacheKey(),
                new GCMParameterSpec(128, all, 0, 12));
            return new String(c.doFinal(all, 12, all.length - 12),
                StandardCharsets.UTF_8);
        } catch (Exception e) { return null; }
    }

    /** Load the cache key off the UI thread at app start, so
     *  the first cached screen does not wait on the Keystore. */
    public static void warmCacheKey() {
        new Thread(new Runnable() {
            public void run() {
                try { cacheKey(); } catch (Exception ignored) {}
            }
        }, "bcw-cache-warm").start();
    }

    /** Last cached copy for a path, or null. Decrypted copies
     *  are remembered in memory for this session, so repeat
     *  reads never touch the Keystore on the UI thread. */
    public static JSONObject cached(Context ctx, String path) {
        try {
            String raw = MEM_CACHE.get(path);
            if (raw == null && diskCacheable(path)) {
                String stored = cachePrefs(ctx)
                    .getString(cacheKey(path), "");
                if (stored.isEmpty()) {
                    // One-time move from the old main file.
                    stored = pref(ctx, cacheKey(path));
                    if (!stored.isEmpty()) {
                        cachePrefs(ctx).edit()
                            .putString(cacheKey(path), stored)
                            .apply();
                        putPref(ctx, cacheKey(path), "");
                    }
                }
                raw = decryptCache(stored);
                if (raw != null && !raw.isEmpty()) {
                    MEM_CACHE.put(path, raw);
                }
            }
            if (raw == null || raw.isEmpty()) return null;
            return new JSONObject(raw);
        } catch (Exception e) { return null; }
    }
    private static void storeCache(Context ctx, String path,
                                   JSONObject data) {
        try {
            if ("/api/videos".equals(path)) {
                // An empty answer is the server's RSS
                // fallback, not real data: caching it wiped
                // the last good videos from the phone, so
                // every later Home opened on an empty box
                // and had to fetch YouTube directly. Keep
                // the good copy; drop an already-poisoned
                // empty copy so a retry reaches the network.
                JSONArray fresh = arr(data, "videos");
                if (fresh.length() == 0) {
                    fresh = arr(data, "items");
                }
                if (fresh.length() == 0) {
                    JSONObject old = cached(ctx, path);
                    boolean oldHas = old != null
                        && (arr(old, "videos").length() > 0
                            || arr(old, "items").length() > 0);
                    if (!oldHas) dropCached(ctx, path);
                    return;
                }
            }
            String raw = data.toString();
            if (raw.length() > 150000) return;
            if (diskCacheable(path)) {
                MEM_CACHE.put(path, raw);
                String enc = encryptCache(raw);
                if (!enc.isEmpty()) {
                    cachePrefs(ctx).edit()
                        .putString(cacheKey(path), enc).apply();
                }
            }
            else if (memCacheable(path)) MEM_CACHE.put(path, raw);
        } catch (Exception ignored) {}
    }
    public static void clearCache(Context ctx) {
        MEM_CACHE.clear();
        try {
            cachePrefs(ctx).edit().clear().apply();
            SharedPreferences.Editor e = prefs(ctx).edit();
            for (String key : prefs(ctx).getAll().keySet()) {
                if (key.startsWith("bcw_cache_")) e.remove(key);
            }
            e.apply();
        } catch (Exception ignored) {}
    }
    /** Drop one disk-cached copy (write invalidation). */
    static void dropCached(Context ctx, String path) {
        MEM_CACHE.remove(path);
        try {
            cachePrefs(ctx).edit().remove(cacheKey(path)).apply();
        } catch (Exception ignored) {}
        putPref(ctx, cacheKey(path), "");
    }

    /** Async call on a background thread; callback on the UI thread. */
    public static void call(final MainActivity act, final String method, final String path,
                            final JSONObject body, final boolean auth, final Callback cb) {
        new Thread(new Runnable() {
            public void run() {
                try {
                    // A single dropped connection must not read as
                    // "could not reach the server": safe GETs retry
                    // twice with a short pause (owner 2026-12-20,
                    // intermittent disconnects). Writes never retry
                    // blindly, so nothing can be sent twice.
                    JSONObject data = null;
                    ApiException lastError = null;
                    int attempts = "GET".equals(method) ? 3
                        : (body != null && body.has("clientBallId") ? 2 : 1);
                    for (int attempt = 0; attempt < attempts; attempt++) {
                        try {
                            data = request(act, method, path, body, auth);
                            lastError = null;
                            break;
                        } catch (ApiException e) {
                            lastError = e;
                            if (e.status != 0
                                    || attempt == attempts - 1) break;
                            try {
                                Thread.sleep(attempt == 0 ? 300 : 800);
                            } catch (InterruptedException ignored) {}
                        }
                    }
                    if (lastError != null) throw lastError;
                    // Presence and read-marks are automatic
                    // and frequent; they change no counts or
                    // settings, and clearing the remembered
                    // copies for them would wipe the cold-
                    // start cache every time the app is left.
                    boolean harmlessWrite =
                        "/api/presence".equals(path)
                        || "/api/admin/presence".equals(path)
                        || "/api/chat/seen".equals(path)
                        || "/api/admin/chat/seen".equals(path);
                    if (!"GET".equals(method) && !harmlessWrite) {
                        lastFetch.clear();
                        // A write can change counts/states: drop
                        // remembered copies so Approvals and
                        // Feature control never repaint stale
                        // numbers after an approve/change.
                        // The disk copies go too, or the next
                        // cold start would paint the old
                        // counts/settings first.
                        dropCached(act, "/api/admin/stats");
                        dropCached(act, "/api/admin/settings");
                        MEM_CACHE.remove(
                            "/api/admin/profile-approvals");
                        MEM_CACHE.remove(
                            "/api/admin/cricket/requests");
                    }
                    final JSONObject result = data;
                    act.runOnUiThread(new Runnable() {
                        public void run() {
                            if (act.isFinishing()) return;
                            try { cb.onOk(result); }
                            catch (Throwable t) {
                                android.util.Log.e("BCW",
                                    "screen update failed", t);
                                act.announceCurrent("Something did "
                                    + "not finish. You are still "
                                    + "in the app. Please try again.");
                            }
                        }
                    });
                } catch (final ApiException e) {
                    act.runOnUiThread(new Runnable() {
                        public void run() {
                            if (act.isFinishing()) return;
                            try { cb.onError(e); }
                            catch (Throwable t) {
                                android.util.Log.e("BCW",
                                    "screen update failed", t);
                            }
                        }
                    });
                }
            }
        }, "bcw-api").start();
    }
    /**
     * GET with instant cached copy first (when one exists), then a
     * quiet network refresh delivered only if the data changed.
     * A refresh error after a cached copy is silent, except 401
     * (session gone/blocked), which always reaches the screen.
     */
    // In-flight GETs by path: at app open the same request
    // (e.g. /api/settings) was sent twice at once, slowing
    // Home. Identical concurrent GETs now share one request;
    // every caller still gets its own callback.
    private static final java.util.Map<String,
        java.util.List<Callback>> inFlightGets =
        new ConcurrentHashMap<String, java.util.List<Callback>>();
    // One connectivity system, fewest requests (owner
    // 2026-12-24): a GET fetched seconds ago is not fetched
    // again; the cached copy answers. Push-driven counts and
    // account status always refresh. Any real write clears
    // the window so changed data is never held back.
    private static final java.util.Map<String, Long> lastFetch =
        new ConcurrentHashMap<String, Long>();

    /**
     * Foreground return / internet back (owner order
     * 2026-12-25): the 15-second freshness window must not
     * hold back the first refresh after the member comes
     * back to the app, or Home/sections stay stale until
     * Close all. Cached copies still paint first; only the
     * "fetched seconds ago, skip network" shortcut is
     * cleared, so the quiet refresh behind the cached
     * screen really reaches the server once.
     */
    public static void invalidateFreshness() {
        lastFetch.clear();
        // Foreground return / internet back: a request left
        // hanging on a stale pooled connection from before
        // backgrounding must not capture the new refresh
        // through in-flight coalescing (owner reopen fault:
        // app stuck until Close all). Dropping the flight
        // table lets the refresh start one fresh request;
        // the old request still answers its own callers.
        inFlightGets.clear();
    }

    public static void get(final MainActivity act, final String path,
                           boolean auth, final Callback cb) {
        final JSONObject hit = (diskCacheable(path)
            || memCacheable(path)) ? cached(act, path) : null;
        final String hitRaw = hit == null ? null : hit.toString();
        if (hit != null) {
            // Post so the screen is displayed before data lands.
            act.runOnUiThread(new Runnable() {
                public void run() {
                    if (act.isFinishing()) return;
                    try { cb.onOk(hit); }
                    catch (Throwable t) {
                        android.util.Log.e("BCW",
                            "screen update failed", t);
                        act.announceCurrent("Something did not "
                            + "finish. Please try again.");
                    }
                }
            });
        }
        // Presence/count screens are never held by the
        // freshness window (owner order 2026-12-25: online
        // members/count and Admin registered-user detail
        // stayed old on reopen): online list, chat summary,
        // own account, Admin dashboard counts/account always
        // refresh behind the cached paint.
        if (hit != null
                && !path.equals("/api/chat/summary")
                && !path.equals("/api/me")
                && !path.equals("/api/users/online")
                && !path.equals("/api/admin/stats")
                && !path.equals("/api/admin/me")) {
            Long last = lastFetch.get(path);
            if (last != null && System.currentTimeMillis()
                    - last.longValue() < 15000L) {
                return; // cached copy already delivered above
            }
        }
        final String flightKey = path + "|" + auth;
        synchronized (inFlightGets) {
            java.util.List<Callback> waiting =
                inFlightGets.get(flightKey);
            if (waiting != null) {
                waiting.add(new Callback() {
                    public void onOk(JSONObject data) {
                        if (hitRaw == null
                                || !hitRaw.equals(data.toString())) {
                            cb.onOk(data);
                        }
                    }
                    public void onError(ApiException e) {
                        if (hit == null || e.status == 401) {
                            cb.onError(e);
                        }
                    }
                });
                return;
            }
            inFlightGets.put(flightKey,
                new java.util.ArrayList<Callback>());
        }
        call(act, "GET", path, null, auth, new Callback() {
            public void onOk(JSONObject data) {
                lastFetch.put(path,
                    Long.valueOf(System.currentTimeMillis()));
                storeCache(act, path, data);
                java.util.List<Callback> waiting;
                synchronized (inFlightGets) {
                    waiting = inFlightGets.remove(flightKey);
                }
                if (hitRaw == null || !hitRaw.equals(data.toString())) {
                    cb.onOk(data);
                }
                if (waiting != null) {
                    for (Callback w : waiting) w.onOk(data);
                }
            }
            public void onError(ApiException e) {
                java.util.List<Callback> waiting;
                synchronized (inFlightGets) {
                    waiting = inFlightGets.remove(flightKey);
                }
                if (hit == null || e.status == 401) cb.onError(e);
                if (waiting != null) {
                    for (Callback w : waiting) w.onError(e);
                }
            }
        });
    }

    // ---------- pending outbox (owner 2026-12-24) ----------
    // Any chat message (text, voice, file/contact attach, poll,
    // official broadcast) that cannot reach the server is kept
    // on the phone and sent by itself when internet returns,
    // like a download resuming. Every attempt carries the same
    // X-BCW-Client-Msg-Id and the server remembers it, so a
    // retry after a lost response can never post twice.
    public static boolean isPending(ApiException e) {
        return e != null && "pending_outbox".equals(e.code);
    }
    private static boolean isMessageSend(String path) {
        if (path == null) return false;
        return path.equals("/api/chat/public")
            || path.equals("/api/chat/admin-thread")
            || path.equals("/api/chat/public/polls")
            || path.equals("/api/admin/chat/public/polls")
            // Poll CREATE is the singular path; it was missing,
            // so a poll had no client id / outbox and a slow
            // retry could post it twice (audit 2026-12-24).
            || path.equals("/api/chat/public/poll")
            || path.equals("/api/admin/chat/public/poll")
            || path.matches("/api/chat/public/[^/]+/report")
            // Personal 1-to-1 text/report (voice/attach are
            // covered by the /voice and /attach endings below):
            // offline pending + server dedupe, same as chats.
            || path.matches(
                "/api/personal/conversations/[^/]+/messages")
            || path.matches("/api/personal/messages/[^/]+/report")
            || path.equals("/api/admin/chat/feed/send")
            || path.equals("/api/admin/chat/public/send")
            || path.equals("/api/voice-room/chat")
            || path.equals("/api/admin/voice-room/chat")
            || path.matches("/api/admin/chat/threads/[^/]+/reply")
            || path.endsWith("/voice")
            || path.endsWith("/attach");
    }
    private static final java.util.Map<String, Callback>
        outboxDone = new ConcurrentHashMap<String, Callback>();
    private static volatile boolean outboxRunning;
    private static File outboxDir(Context ctx) {
        File d = new File(ctx.getFilesDir(), "bcw-outbox");
        if (!d.exists()) d.mkdirs();
        return d;
    }
    private static String newMsgId() {
        return java.util.UUID.randomUUID().toString();
    }
    private static void queueOutbox(Context ctx, String id,
            String path, String kind, String body,
            byte[] bytes, String contentType,
            Map<String,String> headers) {
        try {
            JSONObject meta = new JSONObject();
            meta.put("id", id); meta.put("path", path);
            meta.put("kind", kind);
            meta.put("body", body == null ? "" : body);
            meta.put("contentType",
                contentType == null ? "" : contentType);
            JSONObject h = new JSONObject();
            if (headers != null) {
                for (Map.Entry<String,String> e
                        : headers.entrySet()) {
                    h.put(e.getKey(), e.getValue());
                }
            }
            meta.put("headers", h);
            meta.put("at", System.currentTimeMillis());
            File dir = outboxDir(ctx);
            if (bytes != null) {
                FileOutputStream out = new FileOutputStream(
                    new File(dir, id + ".bin"));
                out.write(bytes); out.close();
            }
            FileOutputStream out = new FileOutputStream(
                new File(dir, id + ".json"));
            out.write(meta.toString()
                .getBytes(StandardCharsets.UTF_8));
            out.close();
        } catch (Exception ignored) {}
    }
    private static ApiException pendingError() {
        return new ApiException(-1, "pending_outbox",
            "No internet. Your message is saved on this phone "
            + "and will send by itself when internet returns.",
            null);
    }
    /** Send saved messages, oldest first; safe to call often. */
    public static void flushOutbox(final MainActivity act) {
        if (act == null || outboxRunning) return;
        File[] files = outboxDir(act).listFiles();
        boolean any = false;
        if (files != null) {
            for (File f : files) {
                if (f.getName().endsWith(".json")) any = true;
            }
        }
        if (!any) return;
        outboxRunning = true;
        new Thread(new Runnable() { public void run() {
            try {
                while (true) {
                    java.util.List<File> metas =
                        new java.util.ArrayList<File>();
                    File[] fs = outboxDir(act).listFiles();
                    if (fs != null) {
                        for (File f : fs) {
                            if (f.getName().endsWith(".json")) {
                                metas.add(f);
                            }
                        }
                    }
                    if (metas.isEmpty()) break;
                    java.util.Collections.sort(metas,
                        new java.util.Comparator<File>() {
                        public int compare(File a, File b) {
                            return Long.compare(a.lastModified(),
                                b.lastModified());
                        }});
                    boolean progressed = false;
                    for (File metaFile : metas) {
                        try {
                            String raw = new String(
                                readFileBytes(metaFile),
                                StandardCharsets.UTF_8);
                            JSONObject meta = new JSONObject(raw);
                            String id = meta.optString("id");
                            String path = meta.optString("path");
                            Map<String,String> headers =
                                new HashMap<String,String>();
                            JSONObject h =
                                meta.optJSONObject("headers");
                            if (h != null) {
                                java.util.Iterator<String> keys =
                                    h.keys();
                                while (keys.hasNext()) {
                                    String k = keys.next();
                                    headers.put(k,
                                        h.optString(k));
                                }
                            }
                            headers.put("X-BCW-Client-Msg-Id", id);
                            JSONObject data;
                            if ("bytes".equals(
                                    meta.optString("kind"))) {
                                byte[] bytes = readFileBytes(
                                    new File(outboxDir(act),
                                        id + ".bin"));
                                data = requestRaw(act, "POST",
                                    path, bytes,
                                    meta.optString("contentType"),
                                    headers, token(act), 60000);
                            } else {
                                data = requestRaw(act, "POST",
                                    path,
                                    meta.optString("body")
                                        .getBytes(
                                            StandardCharsets.UTF_8),
                                    "application/json", headers,
                                    token(act), 20000);
                            }
                            metaFile.delete();
                            new File(outboxDir(act),
                                id + ".bin").delete();
                            progressed = true;
                            final Callback done =
                                outboxDone.remove(id);
                            if (done != null) {
                                final JSONObject result = data;
                                act.runOnUiThread(new Runnable() {
                                    public void run() {
                                        if (!act.isFinishing()) {
                                            done.onOk(result);
                                        }
                                    }});
                            }
                        } catch (ApiException e) {
                            if (e.status == 0 || e.status == 429
                                    || e.status >= 500) {
                                // Still offline / server busy:
                                // keep everything, try later.
                                try { Thread.sleep(20000); }
                                catch (Exception ignored) {}
                                progressed = true;
                                break;
                            }
                            // Server refused it for good (blocked,
                            // muted, too large): drop, do not
                            // retry forever.
                            String name = metaFile.getName();
                            metaFile.delete();
                            new File(outboxDir(act),
                                name.replace(".json", ".bin"))
                                .delete();
                            progressed = true;
                        } catch (Exception e) {
                            metaFile.delete();
                            progressed = true;
                        }
                    }
                    if (!progressed) break;
                }
            } finally { outboxRunning = false; }
        }}, "bcw-outbox").start();
    }
    private static byte[] readFileBytes(File f) throws Exception {
        FileInputStream in = new FileInputStream(f);
        try {
            ByteArrayOutputStream out =
                new ByteArrayOutputStream();
            byte[] buf = new byte[8192]; int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        } finally { in.close(); }
    }

    public static void post(final MainActivity act,
            final String path, JSONObject body, final Callback cb) {
        final JSONObject payload =
            body == null ? new JSONObject() : body;
        if (!isMessageSend(path)) {
            call(act, "POST", path, payload, true, cb);
            return;
        }
        final String id = newMsgId();
        new Thread(new Runnable() { public void run() {
            try {
                Map<String,String> headers =
                    new HashMap<String,String>();
                headers.put("X-BCW-Client-Msg-Id", id);
                final JSONObject data = requestRaw(act, "POST",
                    path, payload.toString()
                        .getBytes(StandardCharsets.UTF_8),
                    "application/json", headers, token(act), 20000);
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (!act.isFinishing()) cb.onOk(data);
                    }});
            } catch (final ApiException e) {
                if (e.status == 0) {
                    queueOutbox(act, id, path, "json",
                        payload.toString(), null,
                        "application/json", null);
                    outboxDone.put(id, cb);
                    flushOutbox(act);
                    act.runOnUiThread(new Runnable() {
                        public void run() {
                            if (!act.isFinishing()) {
                                cb.onError(pendingError());
                            }
                        }});
                } else {
                    act.runOnUiThread(new Runnable() {
                        public void run() {
                            if (!act.isFinishing()) cb.onError(e);
                        }});
                }
            }
        }}, "bcw-api").start();
    }
    /** Authenticated POST whose completion does not depend on
     *  one Activity instance. Used to end a connected YouTube
     *  broadcast even if Android recreated the Activity while
     *  Live Studio was running; callback is on the main thread. */
    public static void postBackground(final Context ctx,
            final String path, JSONObject body,
            final Callback cb) {
        final JSONObject payload =
            body == null ? new JSONObject() : body;
        final Context app = ctx.getApplicationContext();
        new Thread(new Runnable() { public void run() {
            final android.os.Handler main =
                new android.os.Handler(
                    android.os.Looper.getMainLooper());
            try {
                final JSONObject data = request(app, "POST",
                    path, payload, true);
                main.post(new Runnable() { public void run() {
                    if (cb != null) cb.onOk(data);
                }});
            } catch (final ApiException e) {
                main.post(new Runnable() { public void run() {
                    if (cb != null) cb.onError(e);
                }});
            }
        }}, "bcw-api-background").start();
    }
    /** Direct binary upload (voice note file, no base64 enlargement). */
    public static void postBytes(final MainActivity act, final String path,
            final byte[] bytes, final String contentType,
            final Map<String,String> headers, final Callback cb) {
        new Thread(new Runnable(){public void run(){
            final String msgId = isMessageSend(path)
                ? newMsgId() : null;
            final Map<String,String> hdrs = headers == null
                ? new HashMap<String,String>()
                : new HashMap<String,String>(headers);
            if (msgId != null) {
                hdrs.put("X-BCW-Client-Msg-Id", msgId);
            }
            try{final JSONObject data=requestBytes(act,path,bytes,contentType,hdrs);
                act.runOnUiThread(new Runnable(){public void run(){if(!act.isFinishing())cb.onOk(data);}});
            }catch(final ApiException e){
                if (e.status == 0 && msgId != null) {
                    queueOutbox(act, msgId, path, "bytes", null,
                        bytes, contentType, headers);
                    outboxDone.put(msgId, cb);
                    flushOutbox(act);
                    act.runOnUiThread(new Runnable(){public void run(){if(!act.isFinishing())cb.onError(pendingError());}});
                } else {
                    act.runOnUiThread(new Runnable(){public void run(){if(!act.isFinishing())cb.onError(e);}});
                }
            }
        }},"bcw-api-bytes").start();
    }
    public interface BytesCallback {
        void onOk(byte[] bytes);
        void onError(ApiException e);
    }
    public interface ProgressCallback {
        void onProgress(int percent);
    }
    /** Authenticated raw file download (chat attachments). */
    public static void getBytes(final MainActivity act,
            final String path, final BytesCallback cb) {
        getBytes(act, path, 0, null, cb);
    }
    /** Same, reporting live percent (content length when the
     *  server sends it, else the caller's known size). */
    public static void getBytes(final MainActivity act,
            final String path, final long knownSize,
            final ProgressCallback progress,
            final BytesCallback cb) {
        new Thread(new Runnable() { public void run() {
            HttpURLConnection c = null;
            try {
                c = (HttpURLConnection) new URL(BASE + path)
                    .openConnection();
                c.setConnectTimeout(6000);
            c.setUseCaches(false);
                c.setReadTimeout(60000);
                c.setRequestMethod("GET");
                c.setRequestProperty("X-BCW-Client",
                    APP_KIND + "/" + VERSION_NAME);
                if (!voiceRoomId.isEmpty()
                        && path.contains("voice-room")) {
                    c.setRequestProperty("X-BCW-Room",
                        voiceRoomId);
                }
                String authToken = token(act);
                if (authToken != null && !authToken.isEmpty()) {
                    c.setRequestProperty("Authorization",
                        "Bearer " + authToken);
                }
                int status = c.getResponseCode();
                if (status >= 400) {
                    InputStream ein = c.getErrorStream();
                    String text = ein == null ? "" : readAll(ein);
                    String message = "This file could not be "
                        + "downloaded. Please try again.";
                    String code = "";
                    try {
                        JSONObject err = new JSONObject(text)
                            .optJSONObject("error");
                        if (err != null) {
                            code = err.optString("code", "");
                            String m = err.optString("message", "");
                            if (!m.isEmpty()) message = m;
                        }
                    } catch (Exception ignored) {}
                    throw new ApiException(status, code, message,
                        null);
                }
                InputStream in = c.getInputStream();
                final long total = c.getContentLengthLong() > 0
                    ? c.getContentLengthLong() : knownSize;
                ByteArrayOutputStream out =
                    new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int n;
                long read = 0;
                int lastPct = -1;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    read += n;
                    if (progress != null && total > 0) {
                        final int pct = (int) Math.min(100,
                            read * 100 / total);
                        if (pct != lastPct) {
                            lastPct = pct;
                            act.runOnUiThread(new Runnable() {
                                public void run() {
                                    if (!act.isFinishing()) {
                                        progress.onProgress(pct);
                                    }
                                }
                            });
                        }
                    }
                }
                in.close();
                final byte[] bytes = out.toByteArray();
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (!act.isFinishing()) cb.onOk(bytes);
                    }
                });
            } catch (final ApiException e) {
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (!act.isFinishing()) cb.onError(e);
                    }
                });
            } catch (Exception e) {
                final ApiException err = new ApiException(0,
                    "network", "Could not reach the server. "
                    + "Check your internet and try again.", null);
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (!act.isFinishing()) cb.onError(err);
                    }
                });
            }
        } }, "bcw-api-download").start();
    }
    /** Voice-room signalling: the server may wait up to 15s for
     *  the voice service, so the normal 10s read timeout cut
     *  healthy joins off (owner 2026-12-18). 35s + one retry on
     *  a network failure only; server errors are not retried. */
    public static void postVoice(final MainActivity act,
            final String path, final JSONObject body,
            final Callback cb) {
        new Thread(new Runnable() {
            public void run() {
                ApiException last = null;
                for (int attempt = 0; attempt < 2; attempt++) {
                    try {
                        final JSONObject data = request(act, "POST",
                            path, body == null ? new JSONObject()
                                : body, true, 35000);
                        act.runOnUiThread(new Runnable() {
                            public void run() {
                                if (!act.isFinishing()) cb.onOk(data);
                            }
                        });
                        return;
                    } catch (ApiException e) {
                        last = e;
                        if (e.status != 0) break;
                    }
                }
                final ApiException err = last;
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (!act.isFinishing()) cb.onError(err);
                    }
                });
            }
        }, "bcw-voice-api").start();
    }
    /** One long request, no retry (cricket event request): a
     *  slow connection must not fail a healthy submission, and a
     *  retry could create a duplicate request. */
    public static void postLong(final MainActivity act,
            final String path, final JSONObject body,
            final Callback cb) {
        new Thread(new Runnable() {
            public void run() {
                try {
                    final JSONObject data = request(act, "POST", path,
                        body == null ? new JSONObject() : body, true,
                        35000);
                    act.runOnUiThread(new Runnable() {
                        public void run() {
                            if (!act.isFinishing()) cb.onOk(data);
                        }
                    });
                } catch (final ApiException e) {
                    act.runOnUiThread(new Runnable() {
                        public void run() {
                            if (!act.isFinishing()) cb.onError(e);
                        }
                    });
                }
            }
        }, "bcw-api-long").start();
    }
    public static void postNoAuth(MainActivity act, String path, JSONObject body, Callback cb) {
        call(act, "POST", path, body == null ? new JSONObject() : body, false, cb);
    }

    /** Blocking request. Short timeouts so offline never hangs the app. */
    public static JSONObject request(Context ctx, String method, String path,
                                     JSONObject body, boolean auth) throws ApiException {
        // GETs fail fast (9 s) so a stale pooled connection
        // after reopening retries quickly instead of leaving
        // the app stuck; writes keep 20 s.
        return request(ctx, method, path, body, auth,
            "GET".equals(method) ? 9000 : 20000);
    }
    /** Request with an explicit session token (push unregister
     *  after the stored token has already been cleared). */
    public static JSONObject requestWithToken(Context ctx,
            String method, String path, JSONObject body,
            String authToken) throws ApiException {
        return request(ctx, method, path, body, authToken, 10000);
    }
    public static JSONObject request(Context ctx, String method, String path,
                                     JSONObject body, boolean auth,
                                     int readTimeoutMs) throws ApiException {
        return request(ctx, method, path, body,
            auth ? token(ctx) : "", readTimeoutMs);
    }
    private static JSONObject request(Context ctx, String method, String path,
                                     JSONObject body, String authToken,
                                     int readTimeoutMs) throws ApiException {
        return requestRaw(ctx, method, path,
            body == null || "GET".equals(method) ? null
                : body.toString().getBytes(StandardCharsets.UTF_8),
            "application/json", null, authToken, readTimeoutMs);
    }
    private static JSONObject requestBytes(Context ctx, String path,
            byte[] bytes, String contentType,
            Map<String,String> headers) throws ApiException {
        return requestRaw(ctx,"POST",path,bytes,contentType,headers,
            token(ctx),20000);
    }
    private static JSONObject requestRaw(Context ctx, String method, String path,
                                     byte[] bodyBytes, String contentType,
                                     Map<String,String> headers,
                                     String authToken,
                                     int readTimeoutMs) throws ApiException {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(BASE + path).openConnection();
            c.setConnectTimeout(10000);
            c.setReadTimeout(readTimeoutMs);
            c.setRequestMethod(method);
            c.setRequestProperty("Accept", "application/json");
            c.setRequestProperty("X-BCW-Client", APP_KIND + "/" + VERSION_NAME);
            if (!voiceRoomId.isEmpty()
                    && path.contains("voice-room")) {
                c.setRequestProperty("X-BCW-Room", voiceRoomId);
            }
            if (authToken != null && !authToken.isEmpty()) {
                c.setRequestProperty("Authorization",
                    "Bearer " + authToken);
            }
            if (headers != null) {
                for (Map.Entry<String,String> h : headers.entrySet()) {
                    c.setRequestProperty(h.getKey(), h.getValue());
                }
            }
            if (bodyBytes != null && !"GET".equals(method)) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", contentType);
                c.setFixedLengthStreamingMode(bodyBytes.length);
                OutputStream out = c.getOutputStream();
                out.write(bodyBytes);
                out.close();
            }
            int status = c.getResponseCode();
            InputStream in = status >= 400 ? c.getErrorStream() : c.getInputStream();
            String text = in == null ? "" : readAll(in);
            JSONObject data;
            try { data = text.isEmpty() ? new JSONObject() : new JSONObject(text); }
            catch (Exception e) {
                data = new JSONObject();
                try { data.put("message", text); } catch (Exception ignored) {}
            }
            if (status >= 400) {
                String code = "";
                String message = "";
                JSONObject err = data.optJSONObject("error");
                if (err != null) {
                    code = err.optString("code", "");
                    message = err.optString("message", "");
                }
                if (message.isEmpty()) message = data.optString("message", "");
                if (message.isEmpty()) {
                    message = "Something went wrong. Please try again.";
                }
                throw new ApiException(status, code, message, data);
            }
            return data;
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            Log.w(TAG, method + " " + path + " failed", e);
            throw new ApiException(0, "network",
                "Could not reach the server. Check your internet and try again.", null);
        } finally {
            // No disconnect() here: the response was fully read,
            // so the connection returns to the pool and the next
            // request reuses it instead of a fresh TLS handshake
            // every time (slow, and each handshake is another
            // chance to drop on mobile data).
        }
    }

    private static String readAll(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        in.close();
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    public static String enc(String value) {
        try { return URLEncoder.encode(value == null ? "" : value, "UTF-8"); }
        catch (Exception e) { return ""; }
    }

    // ---------- JSON helpers (null-safe, "null" string-safe) ----------
    public static String s(JSONObject o, String key) {
        if (o == null) return "";
        String v = o.optString(key, "");
        return "null".equals(v) ? "" : v;
    }
    public static int i(JSONObject o, String key) {
        return o == null ? 0 : o.optInt(key, 0);
    }
    public static boolean b(JSONObject o, String key) {
        return o != null && o.optBoolean(key, false);
    }
    /**
     * Public tag suffix showing the actual role: ", Owner" for the
     * owner, ", Admin" for a team admin, "" when no tag shows.
     * Falls back to the old boolean for older responses.
     */
    public static String tagSuffix(JSONObject o) {
        if (o == null) return "";
        String label = s(o, "adminTagLabel");
        if ("Owner".equals(label) || "Admin".equals(label)) {
            return ", " + label;
        }
        String role = s(o, "adminRole");
        if ("owner".equals(role)) return ", Owner";
        if ("admin".equals(role)) return ", Admin";
        return b(o, "adminTag") ? ", Admin" : "";
    }
    public static JSONArray arr(JSONObject o, String key) {
        JSONArray a = o == null ? null : o.optJSONArray(key);
        return a == null ? new JSONArray() : a;
    }
    public static JSONObject obj(JSONObject o, String key) {
        JSONObject v = o == null ? null : o.optJSONObject(key);
        return v == null ? new JSONObject() : v;
    }
    public static JSONObject body(Object... keyValues) {
        JSONObject o = new JSONObject();
        for (int k = 0; k + 1 < keyValues.length; k += 2) {
            try { o.put(String.valueOf(keyValues[k]), keyValues[k + 1]); }
            catch (Exception ignored) {}
        }
        return o;
    }

    // ---------- device + stored GPS payload ----------
    /** Minimal real device info, same field names the web app sends. */
    public static JSONObject devicePayload(Context ctx) {
        JSONObject device = new JSONObject();
        try {
            String androidId = Settings.Secure.getString(
                ctx.getContentResolver(), Settings.Secure.ANDROID_ID);
            device.put("deviceId", androidId == null ? "" : androidId);
            device.put("model", Build.MODEL == null ? "" : Build.MODEL);
            device.put("company", capitalise(Build.MANUFACTURER));
            device.put("os", "Android");
            device.put("osVersion", Build.VERSION.RELEASE == null ? "" : Build.VERSION.RELEASE);
            device.put("appVersion", VERSION_NAME);
            device.put("language", Locale.getDefault().toLanguageTag());
        } catch (Exception ignored) {}
        return device;
    }
    private static String capitalise(String v) {
        if (v == null || v.isEmpty()) return "";
        return Character.toUpperCase(v.charAt(0)) + v.substring(1);
    }

    /** Add device + language + stored GPS (rounded 2dp) to a payload. */
    public static JSONObject withDevice(Context ctx, JSONObject payload) {
        try {
            payload.put("device", devicePayload(ctx));
            payload.put("language", Locale.getDefault().toLanguageTag());
            payload.put("appVersion", VERSION_NAME);
            String lat = pref(ctx, "bcw_gps_lat");
            String lng = pref(ctx, "bcw_gps_lng");
            if (!lat.isEmpty() && !lng.isEmpty()) {
                payload.put("gpsLat", Double.parseDouble(lat));
                payload.put("gpsLng", Double.parseDouble(lng));
                String city = pref(ctx, "bcw_gps_city");
                if (!city.isEmpty()) payload.put("gpsCity", city);
            }
        } catch (Exception ignored) {}
        return payload;
    }

    // ---------- Pakistan time, 12-hour (visitor 1.4.1 style) ----------
    /** "17 Dec 2026, 3:11 am Pakistan time". Word before the time, am/pm
     *  always, so digits never run together for a screen reader. */
    public static String fmtDate(String iso) {
        if (iso == null || iso.isEmpty() || "null".equals(iso)) return "";
        Date d = parseIso(iso);
        if (d == null) return iso;
        SimpleDateFormat f = new SimpleDateFormat("d MMM yyyy, h:mm a", Locale.ENGLISH);
        f.setTimeZone(TimeZone.getTimeZone("Asia/Karachi"));
        return f.format(d).replace("AM", "am").replace("PM", "pm") + " Pakistan time";
    }
    private static Date parseIso(String iso) {
        String[] patterns = {
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd'T'HH:mm:ss.SSSXXX", "yyyy-MM-dd'T'HH:mm:ssXXX",
            "yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd",
        };
        for (String p : patterns) {
            try {
                SimpleDateFormat f = new SimpleDateFormat(p, Locale.ENGLISH);
                if (p.endsWith("'Z'")) f.setTimeZone(TimeZone.getTimeZone("UTC"));
                return f.parse(iso);
            } catch (Exception ignored) {}
        }
        return null;
    }
}
