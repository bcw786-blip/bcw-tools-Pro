package __PACKAGE__;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.json.JSONObject;

/**
 * Self-hosted OTA web-bundle updater.
 * On launch (before the WebView loads): check backend manifest with short
 * timeouts, download newer zip bundle, verify
 * SHA-256, unzip to staging, atomically swap into ota/current keeping the
 * previous bundle as ota/previous for rollback, then serve the new bundle
 * in the SAME launch. Any failure/timeout leaves the current/bundled
 * version untouched and the app opens with it immediately.
 */
public final class OtaUpdater {
    private static final String TAG = "BCW-OTA";
    private static String manifestUrl() {
        return ApiClient.BASE + "/api/app/bundle?app="
            + (ApiClient.isAdmin() ? "admin" : "public");
    }
    // Web bundle version bundled in assets (OTA compares against this).
    private static final String BUNDLED_VERSION = "1.4.1";
    // Native shell version (manifest minNativeVersion compares against this;
    // keep in step with ApiClient.VERSION_NAME / build-apk.py).
    private static final String NATIVE_VERSION = "__VERSION_NAME__";
    private static final String PREFS = "bcw_ota";

    private OtaUpdater() {}

    /** Directory of downloaded bundle to serve, or null for bundled assets. */
    public static File activeBundleDir(Context ctx) {
        File current = new File(ctx.getFilesDir(), "ota/current");
        if (new File(current, "index.html").isFile()) return current;
        File previous = new File(ctx.getFilesDir(), "ota/previous");
        if (new File(previous, "index.html").isFile()) return previous;
        return null;
    }

    /** Blocking pre-load check. Returns true if a new bundle was applied.
     *  Short timeouts: offline/slow network returns false quickly and the
     *  caller loads the current bundle without hanging. */
    public static boolean checkBeforeLoad(Context ctx) {
        try { return check(ctx.getApplicationContext()); }
        catch (Exception e) {
            Log.w(TAG, "OTA check failed, keeping current bundle", e);
            return false;
        }
    }

    static int compareVersions(String a, String b) {
        String[] pa = a.split("[.-]"), pb = b.split("[.-]");
        for (int i = 0; i < Math.max(pa.length, pb.length); i++) {
            int na = i < pa.length ? parseInt(pa[i]) : 0;
            int nb = i < pb.length ? parseInt(pb[i]) : 0;
            if (na != nb) return Integer.compare(na, nb);
        }
        return 0;
    }
    private static int parseInt(String s) {
        try { return Integer.parseInt(s.replaceAll("[^0-9]", "")); }
        catch (Exception e) { return 0; }
    }

    private static boolean check(Context ctx) throws Exception {
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String currentVersion = prefs.getString("version", BUNDLED_VERSION);
        JSONObject manifest = new JSONObject(httpGetString(manifestUrl()));
        String version = manifest.optString("version", "");
        String bundleUrl = manifest.optString("bundleUrl", "");
        String sha = manifest.optString("bundleSha256", "");
        String minNative = manifest.optString("minNativeVersion", "");
        if (version.isEmpty() || bundleUrl.isEmpty() || "null".equals(bundleUrl)) return false;
        if (compareVersions(version, currentVersion) <= 0) return false;
        if (!minNative.isEmpty() && !"null".equals(minNative)
                && compareVersions(NATIVE_VERSION, minNative) < 0) return false;

        File otaDir = new File(ctx.getFilesDir(), "ota");
        otaDir.mkdirs();
        File zip = new File(otaDir, "bundle-" + version + ".zip");
        download(bundleUrl, zip);
        if (!sha.isEmpty() && !"null".equals(sha) && !sha256(zip).equalsIgnoreCase(sha)) {
            zip.delete();
            throw new SecurityException("OTA bundle checksum mismatch");
        }
        File staging = new File(otaDir, "staging-" + version);
        deleteRecursively(staging);
        unzip(zip, staging);
        zip.delete();
        if (!new File(staging, "index.html").isFile()) {
            deleteRecursively(staging);
            throw new IllegalStateException("OTA bundle has no index.html");
        }
        File current = new File(otaDir, "current");
        File previous = new File(otaDir, "previous");
        deleteRecursively(previous);
        if (current.exists() && !current.renameTo(previous)) {
            deleteRecursively(staging);
            throw new IllegalStateException("OTA swap failed (previous)");
        }
        if (!staging.renameTo(current)) {
            if (previous.exists()) previous.renameTo(current); // rollback
            throw new IllegalStateException("OTA swap failed (current)");
        }
        prefs.edit().putString("version", version).apply();
        Log.i(TAG, "OTA bundle " + version + " applied for this launch");
        return true;
    }

    private static String httpGetString(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(3000); c.setReadTimeout(4000);
        try (InputStream in = c.getInputStream();
             java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
            byte[] buf = new byte[8192]; int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } finally { c.disconnect(); }
    }

    private static void download(String url, File dest) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(3000); c.setReadTimeout(15000);
        try (InputStream in = c.getInputStream();
             FileOutputStream out = new FileOutputStream(dest)) {
            byte[] buf = new byte[16384]; int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        } finally { c.disconnect(); }
    }

    private static String sha256(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[16384]; int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        }
        StringBuilder sb = new StringBuilder();
        for (byte b : md.digest()) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    private static void unzip(File zip, File destDir) throws Exception {
        destDir.mkdirs();
        String destPath = destDir.getCanonicalPath();
        try (ZipInputStream zis = new ZipInputStream(new FileInputStream(zip))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                File out = new File(destDir, entry.getName());
                if (!out.getCanonicalPath().startsWith(destPath + File.separator)) {
                    throw new SecurityException("Zip entry outside bundle: " + entry.getName());
                }
                if (entry.isDirectory()) { out.mkdirs(); continue; }
                out.getParentFile().mkdirs();
                try (FileOutputStream fos = new FileOutputStream(out)) {
                    byte[] buf = new byte[16384]; int n;
                    while ((n = zis.read(buf)) > 0) fos.write(buf, 0, n);
                }
            }
        }
    }

    private static void deleteRecursively(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteRecursively(k);
        f.delete();
    }
}
