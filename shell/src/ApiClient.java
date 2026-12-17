package __PACKAGE__;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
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

    public static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // ---------- token / remembered state ----------
    private static String tokenKey() { return isAdmin() ? "bcw_admin_token" : "bcw_user_token"; }
    public static String token(Context ctx) { return prefs(ctx).getString(tokenKey(), ""); }
    public static void setToken(Context ctx, String token) {
        SharedPreferences.Editor e = prefs(ctx).edit();
        if (token == null || token.isEmpty()) e.remove(tokenKey());
        else e.putString(tokenKey(), token);
        e.apply();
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

    /** Async call on a background thread; callback on the UI thread. */
    public static void call(final MainActivity act, final String method, final String path,
                            final JSONObject body, final boolean auth, final Callback cb) {
        new Thread(new Runnable() {
            public void run() {
                try {
                    final JSONObject data = request(act, method, path, body, auth);
                    act.runOnUiThread(new Runnable() {
                        public void run() { if (!act.isFinishing()) cb.onOk(data); }
                    });
                } catch (final ApiException e) {
                    act.runOnUiThread(new Runnable() {
                        public void run() { if (!act.isFinishing()) cb.onError(e); }
                    });
                }
            }
        }, "bcw-api").start();
    }
    public static void get(MainActivity act, String path, boolean auth, Callback cb) {
        call(act, "GET", path, null, auth, cb);
    }
    public static void post(MainActivity act, String path, JSONObject body, Callback cb) {
        call(act, "POST", path, body == null ? new JSONObject() : body, true, cb);
    }
    public static void postNoAuth(MainActivity act, String path, JSONObject body, Callback cb) {
        call(act, "POST", path, body == null ? new JSONObject() : body, false, cb);
    }

    /** Blocking request. Short timeouts so offline never hangs the app. */
    public static JSONObject request(Context ctx, String method, String path,
                                     JSONObject body, boolean auth) throws ApiException {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(BASE + path).openConnection();
            c.setConnectTimeout(5000);
            c.setReadTimeout(15000);
            c.setRequestMethod(method);
            c.setRequestProperty("Accept", "application/json");
            c.setRequestProperty("X-BCW-Client", APP_KIND + "/" + VERSION_NAME);
            String token = token(ctx);
            if (auth && !token.isEmpty()) {
                c.setRequestProperty("Authorization", "Bearer " + token);
            }
            if (body != null && !"GET".equals(method)) {
                byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                c.setFixedLengthStreamingMode(bytes.length);
                OutputStream out = c.getOutputStream();
                out.write(bytes);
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
            if (c != null) c.disconnect();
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
