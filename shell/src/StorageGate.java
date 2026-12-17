package __PACKAGE__;

import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.Settings;
import java.util.ArrayList;
import java.util.List;

/**
 * Mandatory storage gate, PUBLIC app only (owner rule, 2026-12-17):
 * BCW Tools Pro does not proceed to location ask / log in / home
 * until storage read (and write, where Android still has it) is
 * allowed, because File Manager and the Audio/Video editors work
 * with the user's own files. The Admin app is exempt and never
 * calls this. A Document Reader intent (Open with / Share) also
 * never reaches here, so a document still opens straight away;
 * the gate applies on the next normal app open.
 *
 * Strongest lawful ask per Android version (scoped storage):
 *  - Android 13+ (API 33+): READ_MEDIA_IMAGES + READ_MEDIA_VIDEO
 *    + READ_MEDIA_AUDIO, all three. Limited/selected-photos access
 *    does not satisfy the gate; the user must allow all.
 *  - Android 11-12 (API 30-32): READ_EXTERNAL_STORAGE.
 *    WRITE_EXTERNAL_STORAGE no longer exists for apps there.
 *  - Android 10 and below (API 24-29): READ + WRITE_EXTERNAL_STORAGE.
 * "Allow all files access" (MANAGE_EXTERNAL_STORAGE, declared in
 * the public manifest) is offered as an OPTIONAL extra only: the
 * gate is fully satisfiable by the media/storage permissions
 * above, so Play policy / scoped storage never traps the user.
 * If the user has granted all-files access, that stronger grant
 * also satisfies the gate.
 *
 * Denied = blocking screen (English + Urdu) with "Allow storage
 * permission", "Open app settings", optional all-files button and
 * "Check again". Re-checked on activity resume (returning from
 * Settings) and on the permission answer. Back does not bypass.
 */
public final class StorageGate {
    private StorageGate() {}

    private static Runnable pendingProceed;
    private static Ui.Screen gateScreen;

    /** Permissions this Android version must have for the gate. */
    static String[] requiredPermissions() {
        if (Build.VERSION.SDK_INT >= 33) {
            return new String[]{
                "android.permission.READ_MEDIA_IMAGES",
                "android.permission.READ_MEDIA_VIDEO",
                "android.permission.READ_MEDIA_AUDIO",
            };
        }
        if (Build.VERSION.SDK_INT >= 30) {
            return new String[]{
                "android.permission.READ_EXTERNAL_STORAGE",
            };
        }
        return new String[]{
            "android.permission.READ_EXTERNAL_STORAGE",
            "android.permission.WRITE_EXTERNAL_STORAGE",
        };
    }

    private static boolean allFilesAccess() {
        try {
            return Build.VERSION.SDK_INT >= 30
                && Environment.isExternalStorageManager();
        } catch (Exception e) {
            return false;
        }
    }

    /** True when the gate is satisfied on this phone right now. */
    public static boolean hasStorage(MainActivity act) {
        if (ApiClient.isAdmin()) return true;
        if (allFilesAccess()) return true;
        for (String permission : requiredPermissions()) {
            if (act.checkSelfPermission(permission)
                    != PackageManager.PERMISSION_GRANTED) {
                return false;
            }
        }
        return true;
    }

    private static String[] missing(MainActivity act) {
        List<String> out = new ArrayList<String>();
        for (String permission : requiredPermissions()) {
            if (act.checkSelfPermission(permission)
                    != PackageManager.PERMISSION_GRANTED) {
                out.add(permission);
            }
        }
        return out.toArray(new String[0]);
    }

    /**
     * Boot gate: proceed at once when storage is allowed; otherwise
     * show the blocking screen and ask Android for the permission.
     * proceed runs exactly once, only after the grant.
     */
    public static void gate(final MainActivity act, Runnable proceed) {
        if (hasStorage(act)) {
            pendingProceed = null;
            gateScreen = null;
            proceed.run();
            return;
        }
        pendingProceed = proceed;
        showBlockScreen(act);
        requestMissing(act);
    }

    private static void requestMissing(MainActivity act) {
        String[] missing = missing(act);
        if (missing.length == 0) return;
        try {
            act.requestPermissions(missing, MainActivity.REQ_STORAGE);
        } catch (Exception ignored) {
            // The blocking screen stays; its buttons still work.
        }
    }

    /** Android's answer to our permission ask. */
    public static void onPermissionResult(MainActivity act) {
        if (pendingProceed == null) return;
        if (hasStorage(act)) {
            proceedNow(act);
        } else if (gateScreen != null && act.isCurrent(gateScreen)) {
            gateScreen.err("Storage permission is still not allowed. "
                + "BCW Tools Pro cannot continue without it. Tap Allow "
                + "storage permission, or Open app settings and allow "
                + "Photos and videos, Music and audio, or Files and media. "
                + "\u0627\u0633\u0679\u0648\u0631\u06cc\u062c "
                + "\u06a9\u06cc \u0627\u062c\u0627\u0632\u062a "
                + "\u0627\u0628\u06be\u06cc \u0646\u06c1\u06cc\u06ba "
                + "\u0645\u0644\u06cc\u060c \u0627\u06cc\u067e "
                + "\u0627\u0633 \u06a9\u06d2 \u0628\u063a\u06cc\u0631 "
                + "\u0622\u06af\u06d2 \u0646\u06c1\u06cc\u06ba "
                + "\u0628\u0691\u06be \u0633\u06a9\u062a\u06cc\u06d4");
        }
    }

    /** Returning from Settings / permission dialog: re-check. */
    public static void onActivityResume(MainActivity act) {
        if (pendingProceed != null && hasStorage(act)) proceedNow(act);
    }

    private static void proceedNow(MainActivity act) {
        Runnable proceed = pendingProceed;
        pendingProceed = null;
        gateScreen = null;
        if (proceed != null) {
            proceed.run();
            act.announceCurrent("Storage permission allowed. Thank you. "
                + "\u0627\u0633\u0679\u0648\u0631\u06cc\u062c "
                + "\u06a9\u06cc \u0627\u062c\u0627\u0632\u062a "
                + "\u0645\u0644 \u06af\u0626\u06cc\u060c "
                + "\u0634\u06a9\u0631\u06cc\u06c1\u06d4");
        }
    }

    private static void showBlockScreen(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act,
            "Storage permission needed");
        gateScreen = screen;
        screen.line("BCW Tools Pro needs storage permission to continue. "
            + "File Manager, Audio Editor and Video Editor work with "
            + "your own files, so the app cannot proceed without "
            + "reading and saving files on this phone.");
        screen.line("\u0627\u06cc\u067e \u06a9\u0648 \u0622\u06af\u06d2 "
            + "\u0628\u0691\u06be\u0646\u06d2 \u06a9\u06d2 \u0644\u06cc\u06d2 "
            + "\u0627\u0633\u0679\u0648\u0631\u06cc\u062c \u06a9\u06cc "
            + "\u0627\u062c\u0627\u0632\u062a \u0636\u0631\u0648\u0631\u06cc "
            + "\u06c1\u06d2\u06d4 \u0641\u0627\u0626\u0644 \u0645\u06cc\u0646\u06cc\u062c\u0631 "
            + "\u0627\u0648\u0631 \u0622\u0688\u06cc\u0648 \u0648\u06cc\u0688\u06cc\u0648 "
            + "\u0627\u06cc\u0688\u06cc\u0679\u0631 \u0622\u067e \u06a9\u06cc "
            + "\u0641\u0627\u0626\u0644\u0648\u06ba \u06a9\u06d2 "
            + "\u0633\u0627\u062a\u06be \u06a9\u0627\u0645 \u06a9\u0631\u062a\u06d2 "
            + "\u06c1\u06cc\u06ba\u060c \u0627\u0633 \u0644\u06cc\u06d2 "
            + "\u0627\u062c\u0627\u0632\u062a \u06a9\u06d2 \u0628\u063a\u06cc\u0631 "
            + "\u0627\u06cc\u067e \u0622\u06af\u06d2 \u0646\u06c1\u06cc\u06ba "
            + "\u0628\u0691\u06be \u0633\u06a9\u062a\u06cc\u06d4");
        screen.hint("When Android asks, tap Allow. On Android 13 and "
            + "newer, allow Photos and videos and Music and audio, "
            + "and choose Allow all, not selected photos only. "
            + "\u062c\u0628 Android \u067e\u0648\u0686\u06be\u06d2 \u062a\u0648 Allow \u067e\u0631 \u0679\u06cc\u067e \u06a9\u0631\u06cc\u06ba\u06d4 Android 13 \u06cc\u0627 \u0646\u0626\u06d2 \u067e\u0631 Photos and videos \u0627\u0648\u0631 Music and audio \u06a9\u06cc \u0627\u062c\u0627\u0632\u062a \u062f\u06cc\u06ba \u0627\u0648\u0631 Allow all \u0645\u0646\u062a\u062e\u0628 \u06a9\u0631\u06cc\u06ba\u060c \u0635\u0631\u0641 \u0645\u0646\u062a\u062e\u0628 \u062a\u0635\u0627\u0648\u06cc\u0631 \u0646\u06c1\u06cc\u06ba\u06d4");
        screen.placeStatus();
        screen.button("Allow storage permission",
            android.R.drawable.stat_notify_sdcard, new Ui.Action() {
                public void run() {
                    if (hasStorage(act)) { proceedNow(act); return; }
                    screen.info("Asking Android, please wait");
                    requestMissing(act);
                }
            });
        screen.button("Open app settings",
            android.R.drawable.ic_menu_preferences, new Ui.Action() {
                public void run() {
                    try {
                        Intent intent = new Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:" + act.getPackageName()));
                        act.startActivity(intent);
                        screen.info("In Settings, open Permissions "
                            + "and allow storage, photos, videos and "
                            + "audio. Then come back to BCW Tools Pro. "
                            + "Settings \u0645\u06cc\u06ba Permissions \u06a9\u06be\u0648\u0644 \u06a9\u0631 \u0627\u0633\u0679\u0648\u0631\u06cc\u062c\u060c \u062a\u0635\u0627\u0648\u06cc\u0631\u060c \u0648\u06cc\u0688\u06cc\u0648\u0632 \u0627\u0648\u0631 \u0622\u0688\u06cc\u0648 \u06a9\u06cc \u0627\u062c\u0627\u0632\u062a \u062f\u06cc\u06ba\u06d4 \u067e\u06be\u0631 BCW Tools Pro \u0645\u06cc\u06ba \u0648\u0627\u067e\u0633 \u0622\u0626\u06cc\u06ba\u06d4");
                    } catch (Exception e) {
                        screen.err("Could not open app settings on this "
                            + "phone. Please open Settings, Apps, "
                            + "BCW Tools Pro, Permissions.");
                    }
                }
            });
        if (Build.VERSION.SDK_INT >= 30) {
            screen.hint("Optional extra: Allow all files access lets "
                + "File Manager reach every folder. It is not "
                + "required; the Allow storage permission button "
                + "above is enough to continue. "
                + "\u0627\u062e\u062a\u06cc\u0627\u0631\u06cc \u0627\u0636\u0627\u0641\u06cc \u0627\u062c\u0627\u0632\u062a: Allow all files access \u0633\u06d2 File Manager \u06c1\u0631 \u0641\u0648\u0644\u0688\u0631 \u062a\u06a9 \u067e\u06c1\u0646\u0686 \u0633\u06a9\u062a\u0627 \u06c1\u06d2\u06d4 \u06cc\u06c1 \u0636\u0631\u0648\u0631\u06cc \u0646\u06c1\u06cc\u06ba\u061b \u0627\u0648\u067e\u0631 \u0648\u0627\u0644\u0627 Allow storage permission \u0628\u0679\u0646 \u06a9\u0627\u0641\u06cc \u06c1\u06d2\u06d4");
            screen.button("Allow all files access (optional)",
                android.R.drawable.ic_menu_myplaces, new Ui.Action() {
                    public void run() {
                        try {
                            Intent intent = new Intent(
                                Settings
                                    .ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                Uri.parse("package:"
                                    + act.getPackageName()));
                            act.startActivity(intent);
                            screen.info("Turn on Allow access to manage "
                                + "all files, then come back to "
                                + "BCW Tools Pro.");
                        } catch (Exception e) {
                            try {
                                act.startActivity(new Intent(Settings
                                    .ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                            } catch (Exception ignored) {
                                screen.err("All files access settings "
                                    + "could not open on this phone. "
                                    + "It is optional; tap Allow storage "
                                    + "permission instead.");
                            }
                        }
                    }
                });
        }
        screen.button("Check again",
            android.R.drawable.ic_menu_search, new Ui.Action() {
                public void run() {
                    if (hasStorage(act)) proceedNow(act);
                    else screen.err("Storage permission is still not "
                        + "allowed yet. Tap Allow storage permission "
                        + "and tap Allow when Android asks. "
                        + "\u0627\u0633\u0679\u0648\u0631\u06cc\u062c \u06a9\u06cc \u0627\u062c\u0627\u0632\u062a \u0627\u0628\u06be\u06cc \u0646\u06c1\u06cc\u06ba \u0645\u0644\u06cc\u06d4 Allow storage permission \u067e\u0631 \u0679\u06cc\u067e \u06a9\u0631\u06cc\u06ba \u0627\u0648\u0631 \u062c\u0628 Android \u067e\u0648\u0686\u06be\u06d2 \u062a\u0648 Allow \u067e\u0631 \u0679\u06cc\u067e \u06a9\u0631\u06cc\u06ba\u06d4");
                }
            });
        screen.onBack = new Runnable() {
            public void run() {
                screen.err("Storage permission is needed first. "
                    + "Tap Allow storage permission to continue. "
                    + "\u067e\u06c1\u0644\u06d2 \u0627\u0633\u0679\u0648\u0631\u06cc\u062c "
                    + "\u06a9\u06cc \u0627\u062c\u0627\u0632\u062a "
                    + "\u062f\u06cc\u06ba\u060c \u067e\u06be\u0631 "
                    + "\u0627\u06cc\u067e \u0622\u06af\u06d2 "
                    + "\u0628\u0691\u06be\u06d2 \u06af\u06cc\u06d4");
            }
        };
        act.navResetScreen(screen);
    }
}
