package __PACKAGE__;

import android.app.PendingIntent;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import org.json.JSONObject;

/**
 * In-app self-update: the app checks the backend for a newer APK on open,
 * downloads it, verifies SHA-256, and installs it with the PackageInstaller
 * session API (no FileProvider, no library). The system installer still
 * asks the user to confirm — that confirmation is Android's, and the
 * "install unknown apps" permission for this app must be allowed once in
 * Settings; we explain that in plain words and open the exact Settings
 * page. Any failure leaves the current version untouched.
 *
 * Backend: GET /api/app/apk?app=public|admin&installed=<vc> ->
 *   {versionName, versionCode, sha256, size, downloadUrl, releaseNotes,
 *    changesSince} where changesSince is only the pending entries this
 *   app's installed build has not seen yet, up to the offered update
 *   (per-app versionCodes; see Changelog / backend changelog.js).
 *          GET /api/app/apk-file?app=public|admin -> APK bytes
 */
public final class SelfUpdater {
    private static final String TAG = "BCW-UPDATE";
    public static final String ACTION_INSTALL_RESULT = "bcw.install.result";

    private SelfUpdater() {}

    public interface Listener {
        void onStatus(String message);
        void onError(String message);
        /** Every percentage digit change, 0-100. */
        default void onProgress(int percent) {}
        /** Download finished and verified; install is starting. */
        default void onReadyToInstall() {}
    }

    /**
     * Blocking check with short timeouts. Returns the update JSON when a
     * newer versionCode exists, otherwise null (no update / offline /
     * backend not ready). Never throws, never hangs the launch.
     */
    public static JSONObject checkForUpdate(android.content.Context ctx) {
        HttpURLConnection c = null;
        try {
            String url = ApiClient.BASE + "/api/app/apk?app=" + ApiClient.APP_KIND
                + "&installed=" + ApiClient.installedVersionCode(ctx);
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(3000);
            c.setReadTimeout(4000);
            c.setRequestProperty("Accept", "application/json");
            c.setRequestProperty("X-BCW-Client",
                ApiClient.APP_KIND + "/" + ApiClient.VERSION_NAME);
            // Staged release: identify the member so a testers-only
            // update is offered to Owner/Admin-tag testers only.
            String tok = ApiClient.token(ctx);
            if (tok != null && !tok.isEmpty()) {
                c.setRequestProperty("Authorization", "Bearer " + tok);
            }
            if (c.getResponseCode() != 200) return null;
            StringBuilder sb = new StringBuilder();
            InputStream in = c.getInputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) sb.append(new String(buf, 0, n, "UTF-8"));
            in.close();
            JSONObject data = new JSONObject(sb.toString());
            long remoteCode = data.optLong("versionCode", 0);
            // Prompt ONLY when the server build is newer than the build
            // actually installed on this phone. Equal/older = silence,
            // so a successful update never re-prompts.
            if (remoteCode <= ApiClient.installedVersionCode(ctx)) return null;
            // Forced update (owner rule): online + newer version =
            // must update to proceed; no Later/snooze bypass.
            if (ApiClient.s(data, "downloadUrl").isEmpty()) {
                data.put("downloadUrl",
                    ApiClient.BASE + "/api/app/apk-file?app=" + ApiClient.APP_KIND);
            }
            return data;
        } catch (Exception e) {
            Log.w(TAG, "update check failed, opening normally", e);
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** Android 8+: user must allow "install unknown apps" for this app. */
    public static boolean canInstall(MainActivity act) {
        if (Build.VERSION.SDK_INT < 26) return true;
        return act.getPackageManager().canRequestPackageInstalls();
    }

    /** Open the exact Settings page for this app's install permission. */
    public static void openInstallSettings(MainActivity act) {
        try {
            Intent i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:" + act.getPackageName()));
            act.startActivity(i);
        } catch (Exception e) {
            try {
                act.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES));
            } catch (Exception e2) {
                try {
                    act.startActivity(new Intent(Settings.ACTION_APPLICATION_SETTINGS));
                } catch (Exception ignored) {}
            }
        }
    }

    /**
     * Download + verify + install, on a background thread. Progress and
     * errors are announced through the listener on the UI thread. The
     * system confirmation screen appears via handleInstallResult.
     */
    public static void downloadAndInstall(final MainActivity act,
                                          final JSONObject update,
                                          final Listener listener) {
        new Thread(new Runnable() {
            public void run() {
                try {
                    String url = ApiClient.s(update, "downloadUrl");
                    String expectedSha = ApiClient.s(update, "sha256");
                    long expectedSize = update.optLong("size", 0);
                    File apk = new File(act.getCacheDir(),
                        "bcw-update-" + ApiClient.APP_KIND + ".apk");
                    // Reuse a complete verified download instead
                    // of downloading again (owner report
                    // 2026-12-26: at 100 percent it said check
                    // your internet, then restarted from zero).
                    String actualSha = null;
                    if (apk.isFile() && expectedSize > 0
                            && apk.length() == expectedSize) {
                        String existing = sha256Of(apk);
                        if (expectedSha.isEmpty()
                                || existing.equalsIgnoreCase(expectedSha)) {
                            actualSha = existing;
                            progress(act, listener, 100);
                            status(act, listener,
                                "Update already downloaded and checked. "
                                + "Opening the Android installer.");
                        }
                    }
                    if (actualSha == null) {
                        status(act, listener,
                            "Downloading update, please wait. If the "
                            + "internet stops, it continues from the "
                            + "same place when it returns.");
                        int parts = update.optInt("parts", 0);
                        long partBytes = update.optLong("partBytes", 0);
                        if (parts > 0 && partBytes > 0
                                && expectedSize > 0) {
                            actualSha = downloadParts(url, apk, parts,
                                partBytes, expectedSize, expectedSha,
                                act, listener);
                        } else {
                            actualSha = download(url, apk, expectedSize,
                                act, listener);
                        }
                    }
                    if (!expectedSha.isEmpty()
                            && !actualSha.equalsIgnoreCase(expectedSha)) {
                        apk.delete();
                        new File(apk.getPath() + ".part").delete();
                        new File(apk.getPath() + ".progress").delete();
                        error(act, listener,
                            "The downloaded update did not match its safety check, "
                            + "so it was not installed. Please try again later.");
                        return;
                    }
                    progress(act, listener, 100);
                    status(act, listener,
                        "Download finished. Opening the Android installer. "
                        + "Please tap Install when Android asks. If the "
                        + "installer does not appear, tap Install "
                        + "downloaded update now on this screen.");
                    act.runOnUiThread(new Runnable() {
                        public void run() {
                            if (!act.isFinishing()) listener.onReadyToInstall();
                        }
                    });
                    install(act, apk, ApiClient.s(update, "targetPackage"));
                } catch (final Exception e) {
                    Log.w(TAG, "update download/install failed", e);
                    error(act, listener,
                        "The update download was interrupted, so it is "
                        + "paused where it stopped. When your internet "
                        + "is back, tap Update again and it will "
                        + "continue from the same place, not from the "
                        + "start. The app will keep working as it is.");
                }
            }
        }, "bcw-apk-update").start();
    }

    private static String download(String url, File dest, long expectedSize,
                                   MainActivity act, Listener listener) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(5000);
        c.setReadTimeout(30000);
        c.setRequestProperty("X-BCW-Client",
            ApiClient.APP_KIND + "/" + ApiClient.VERSION_NAME);
        try {
            if (c.getResponseCode() != 200) {
                throw new Exception("HTTP " + c.getResponseCode());
            }
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            InputStream in = c.getInputStream();
            FileOutputStream out = new FileOutputStream(dest);
            byte[] buf = new byte[16384];
            long total = 0;
            int lastPercent = -1;
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                md.update(buf, 0, n);
                total += n;
                if (expectedSize > 0) {
                    // Every digit change reaches the progress
                    // line (the old +25 step made it jump
                    // 24, 49, 74...). The line itself decides
                    // whether to speak (only when focused).
                    int percent = (int) Math.min(99,
                        total * 100 / expectedSize);
                    if (percent != lastPercent) {
                        lastPercent = percent;
                        final int pct = percent;
                        act.runOnUiThread(new Runnable() {
                            public void run() {
                                if (!act.isFinishing()) {
                                    listener.onProgress(pct);
                                }
                            }
                        });
                    }
                }
            }
            out.flush();
            out.close();
            in.close();
            StringBuilder sb = new StringBuilder();
            for (byte b : md.digest()) sb.append(String.format("%02x", b));
            return sb.toString();
        } finally {
            c.disconnect();
        }
    }


    private static void progress(final MainActivity act,
            final Listener listener, final int pct) {
        act.runOnUiThread(new Runnable() {
            public void run() {
                if (!act.isFinishing()) listener.onProgress(pct);
            }
        });
    }

    private static String sha256Of(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        InputStream in = new FileInputStream(f);
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        in.close();
        StringBuilder sb = new StringBuilder();
        for (byte b : md.digest()) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    /**
     * Part-by-part resumable download (owner order 2026-12-26):
     * the APK is fetched in small parts; each finished part is
     * kept on the phone, a failed part is retried by itself
     * with waiting between tries (slow internet or a sudden
     * disconnect only pauses that part), and reopening the
     * update continues from the first unfinished part, never
     * from zero. Progress reaches 100 only after the whole
     * file is present; the caller then verifies SHA-256.
     */
    private static String downloadParts(String baseUrl, File apk,
            int parts, long partBytes, long expectedSize,
            String expectedSha, MainActivity act,
            Listener listener) throws Exception {
        File partial = new File(apk.getPath() + ".part");
        File progressFile = new File(apk.getPath() + ".progress");
        int doneParts = 0;
        // Resume only a partial that belongs to this exact
        // update (same size and safety check recorded).
        try {
            if (partial.isFile() && progressFile.isFile()) {
                byte[] raw = new byte[(int) progressFile.length()];
                InputStream pin = new FileInputStream(progressFile);
                int read = pin.read(raw); pin.close();
                String saved = new String(raw, 0,
                    Math.max(0, read), "UTF-8").trim();
                String[] bits = saved.split(":");
                if (bits.length == 3
                        && Long.parseLong(bits[0]) == expectedSize
                        && bits[1].equalsIgnoreCase(expectedSha)) {
                    doneParts = Integer.parseInt(bits[2]);
                    long want = Math.min(expectedSize,
                        doneParts * partBytes);
                    if (partial.length() != want
                            || doneParts < 0 || doneParts > parts) {
                        doneParts = 0;
                    }
                }
            }
        } catch (Exception ignored) { doneParts = 0; }
        if (doneParts == 0 && partial.exists()) partial.delete();
        if (doneParts > 0) {
            status(act, listener, "Continuing the update download "
                + "from where it stopped.");
            progress(act, listener, (int) Math.min(99,
                doneParts * partBytes * 100 / expectedSize));
        }
        String sep = baseUrl.contains("?") ? "&" : "?";
        for (int part = doneParts; part < parts; part++) {
            long wantBytes = Math.min(partBytes,
                expectedSize - part * partBytes);
            byte[] data = null;
            Exception last = null;
            for (int attempt = 0; attempt < 40 && data == null;
                    attempt++) {
                try {
                    data = fetchPart(baseUrl + sep + "part=" + part,
                        wantBytes);
                } catch (Exception e) {
                    last = e;
                    if (attempt == 2) {
                        status(act, listener,
                            "Internet is slow or stopped. The update "
                            + "download is paused here and will "
                            + "continue from the same place when the "
                            + "internet returns.");
                    }
                    // Wait longer each time, up to a minute,
                    // so a reconnect resumes by itself.
                    long wait = Math.min(60000L,
                        2000L << Math.min(attempt, 5));
                    try { Thread.sleep(wait); }
                    catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw ie;
                    }
                }
            }
            if (data == null) throw last != null ? last
                : new Exception("part download failed");
            OutputStream out = new FileOutputStream(partial, true);
            out.write(data); out.flush(); out.close();
            doneParts = part + 1;
            OutputStream pout = new FileOutputStream(progressFile);
            pout.write((expectedSize + ":" + expectedSha + ":"
                + doneParts).getBytes("UTF-8"));
            pout.flush(); pout.close();
            progress(act, listener, (int) Math.min(99,
                Math.min(expectedSize, doneParts * partBytes)
                    * 100 / expectedSize));
        }
        if (partial.length() != expectedSize) {
            throw new Exception("downloaded size mismatch");
        }
        if (apk.exists()) apk.delete();
        if (!partial.renameTo(apk)) {
            // Same-cache rename should work; fall back to copy.
            InputStream in = new FileInputStream(partial);
            OutputStream out = new FileOutputStream(apk);
            byte[] buf = new byte[65536]; int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            in.close(); out.flush(); out.close();
            partial.delete();
        }
        progressFile.delete();
        return sha256Of(apk);
    }

    private static byte[] fetchPart(String url, long wantBytes)
            throws Exception {
        HttpURLConnection c =
            (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(90000);
        c.setRequestProperty("X-BCW-Client",
            ApiClient.APP_KIND + "/" + ApiClient.VERSION_NAME);
        try {
            if (c.getResponseCode() != 200) {
                throw new Exception("HTTP " + c.getResponseCode());
            }
            InputStream in = c.getInputStream();
            java.io.ByteArrayOutputStream out =
                new java.io.ByteArrayOutputStream(
                    (int) Math.min(wantBytes, 3000000));
            byte[] buf = new byte[32768];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            in.close();
            byte[] data = out.toByteArray();
            if (data.length != wantBytes) {
                throw new Exception("part size " + data.length
                    + " of " + wantBytes);
            }
            return data;
        } finally {
            c.disconnect();
        }
    }

    private static void install(MainActivity act, File apk) throws Exception {
        install(act, apk, "");
    }

    /** Re-open the installer for the already downloaded APK. */
    public static void installDownloaded(final MainActivity act,
            final String targetPackage, final Listener listener) {
        new Thread(new Runnable() {
            public void run() {
                try {
                    File apk = new File(act.getCacheDir(),
                        "bcw-update-" + ApiClient.APP_KIND + ".apk");
                    if (!apk.isFile() || apk.length() == 0) {
                        error(act, listener, "No downloaded update was "
                            + "found on this phone. Please tap Install "
                            + "public app tester update on this phone again.");
                        return;
                    }
                    status(act, listener, "Opening the Android installer. "
                        + "Please tap Install when Android asks.");
                    install(act, apk, targetPackage);
                } catch (Exception e) {
                    Log.w(TAG, "reinstall failed", e);
                    error(act, listener, "Android could not open the "
                        + "installer. Please try again.");
                }
            }
        }, "bcw-apk-reinstall").start();
    }

    private static void install(MainActivity act, File apk,
            String targetPackage) throws Exception {
        PackageInstaller installer = act.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(
            PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        // The package being installed: when Admin installs the
        // public app this MUST be the public package, not Admin's
        // own. Naming Admin here made Android refuse the session,
        // so the installer confirmation never appeared.
        params.setAppPackageName(targetPackage != null
            && !targetPackage.isEmpty() ? targetPackage
            : act.getPackageName());
        int sessionId = installer.createSession(params);
        PackageInstaller.Session session = installer.openSession(sessionId);
        try {
            OutputStream out = session.openWrite("base.apk", 0, apk.length());
            InputStream in = new FileInputStream(apk);
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            in.close();
            session.fsync(out);
            out.close();
            Intent result = new Intent(act, MainActivity.class);
            result.setAction(ACTION_INSTALL_RESULT);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 31) flags |= PendingIntent.FLAG_MUTABLE;
            PendingIntent pending = PendingIntent.getActivity(act, sessionId, result, flags);
            session.commit(pending.getIntentSender());
        } finally {
            session.close();
        }
    }

    /**
     * Handle the PackageInstaller result intent (delivered to MainActivity
     * via onNewIntent / onCreate). Returns true when it was an install
     * result. STATUS_PENDING_USER_ACTION carries the system confirmation
     * screen we must launch; SUCCESS means the new version is installed
     * (Android restarts the app); anything else is explained plainly.
     */
    public static boolean handleInstallResult(MainActivity act, Intent intent,
                                              Listener listener) {
        if (intent == null || !ACTION_INSTALL_RESULT.equals(intent.getAction())) {
            return false;
        }
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS,
            PackageInstaller.STATUS_FAILURE);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = (Intent) intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm != null) {
                try {
                    act.startActivity(confirm);
                    listener.onStatus(
                        "Android is asking to install the update. Please tap Install.");
                    return true;
                } catch (Exception e) {
                    Log.w(TAG, "could not open installer confirmation", e);
                }
            }
            listener.onError(
                "Android could not open the installer. Please try Update now again.");
            return true;
        }
        if (status == PackageInstaller.STATUS_SUCCESS) {
            listener.onStatus("Update installed. The app will restart with the new version.");
            return true;
        }
        String detail = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
        String plain;
        if (status == PackageInstaller.STATUS_FAILURE_ABORTED) {
            plain = "Update cancelled. The app will keep working as it is.";
        } else if (status == PackageInstaller.STATUS_FAILURE_BLOCKED) {
            plain = "Android blocked this update. Please allow installs for this app "
                + "in Settings, then try again.";
        } else if (status == PackageInstaller.STATUS_FAILURE_CONFLICT) {
            plain = "The update conflicts with the installed app and was not installed.";
        } else if (status == PackageInstaller.STATUS_FAILURE_INCOMPATIBLE) {
            plain = "This update is not compatible with this phone and was not installed.";
        } else if (status == PackageInstaller.STATUS_FAILURE_STORAGE) {
            plain = "There is not enough free space on this phone for the update.";
        } else {
            plain = "The update was not installed. Please try again later.";
        }
        if (detail != null && !detail.isEmpty()) plain += " Android said: " + detail;
        listener.onError(plain);
        return true;
    }

    private static void status(final MainActivity act, final Listener l,
                               final String message) {
        act.runOnUiThread(new Runnable() {
            public void run() { if (!act.isFinishing()) l.onStatus(message); }
        });
    }
    private static void error(final MainActivity act, final Listener l,
                              final String message) {
        act.runOnUiThread(new Runnable() {
            public void run() { if (!act.isFinishing()) l.onError(message); }
        });
    }
}
