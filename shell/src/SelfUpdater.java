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
                    status(act, listener, "Downloading update, please wait");
                    File apk = new File(act.getCacheDir(),
                        "bcw-update-" + ApiClient.APP_KIND + ".apk");
                    String actualSha = download(url, apk, expectedSize, act, listener);
                    if (!expectedSha.isEmpty()
                            && !actualSha.equalsIgnoreCase(expectedSha)) {
                        apk.delete();
                        error(act, listener,
                            "The downloaded update did not match its safety check, "
                            + "so it was not installed. Please try again later.");
                        return;
                    }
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
                        "The update could not be downloaded. Check your internet "
                        + "and try again. The app will keep working as it is.");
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
                    int percent = (int) Math.min(100,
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
