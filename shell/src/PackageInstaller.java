package __PACKAGE__;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * BCW Package Installer: advanced, offline installer for real
 * Android app files only - APK, XAPK, APKS and APKM. Nothing is
 * modified, repacked or re-signed: every split APK is written
 * unchanged into one Android PackageInstaller session and Android
 * itself shows the confirmation and does the install. If splits
 * do not belong together (different package, version or signing
 * certificate) installation is refused here with a plain message
 * before Android is even asked.
 *
 * XAPK / APKS / APKM are ZIP containers of APKs. The base APK
 * and the split APKs for this phone are chosen from the
 * container: config splits for other processor types (ABI),
 * screen densities and languages are left out, feature splits
 * are kept, and bundletool's toc.pb in .apks files is ignored
 * (only .apk entries are taken). XAPK expansion (.obb) files
 * are copied to Android/obb/<package>/ after a successful
 * install when Android allows writing there (all files access);
 * otherwise a clear message says where they must go by hand.
 *
 * Entry points for the parent / File Manager:
 *   PackageInstaller.open(act)                 list + search
 *   PackageInstaller.openDetail(act, uri, name, pathOrNull)
 *   PackageInstaller.isInstallableName(name)
 *
 * Parent manifest notes: REQUEST_INSTALL_PACKAGES is already
 * declared in the public manifest (check the Admin manifest).
 * For install results to survive the app process being killed
 * mid-install, declare the result receiver in both manifests:
 *   <receiver android:name=".PackageInstaller$InstallReceiver"
 *       android:exported="false" />
 * Without it a dynamically registered receiver still receives
 * results while the app process lives. The "install unknown
 * apps" permission is asked where missing, in Android's own
 * settings screen for this app.
 */
public final class PackageInstaller {
    private PackageInstaller() {}

    static final String ACTION_INSTALL_RESULT =
        "bcw.install.RESULT";

    public static boolean isInstallableName(String name) {
        String ext = ArchiveTools.extensionOf(name);
        return ext.equals("apk") || ext.equals("xapk")
            || ext.equals("apks") || ext.equals("apkm");
    }

    private static final class Found {
        Uri uri;
        String name = "";
        String path = "";
        long size = -1;
        long modified = 0;
    }

    /** One APK ready to write into the session, unchanged. */
    private static final class Part {
        String entryName = "";   // name inside container / file
        File file;               // extracted / real file
        long size = 0;
        String packageName = "";
        long versionCode = -1;
        String signature = "";
    }

    private static final class Inspection {
        String displayName = "";
        String appLabel = "";
        String packageName = "";
        String versionName = "";
        long versionCode = -1;
        int minSdk = 0;
        int targetSdk = 0;
        long totalSize = 0;
        List<String> permissions = new ArrayList<String>();
        List<Part> parts = new ArrayList<Part>();
        List<String> obbEntries = new ArrayList<String>();
        File containerFile;      // null for a plain APK file
        String problem = "";     // plain refusal, if any
    }

    // Pending OBB copy after a successful install, by package.
    private static Inspection pendingObbInspection;
    private static MainActivity pendingObbActivity;
    private static boolean receiverRegistered;
    private static String lastResultKey = "";
    private static long lastResultAt = 0;

    // ================= entry: list + search =================
    public static void open(final MainActivity act) {
        act.navShow(new Ui.Factory() {
            public Ui.Screen create() { return listScreen(act); }
        });
    }

    private static Ui.Screen listScreen(final MainActivity act) {
        final Ui.Screen screen =
            new Ui.Screen(act, "Package Installer");
        NativeTools.backButton(screen);
        screen.hint("Install APK, XAPK, APKS and APKM app files "
            + "from this phone, offline. Tap a file to see the "
            + "app name, version and permissions before "
            + "installing.");
        if (!canInstall(act)) {
            screen.line("Android has not allowed BCW Tools Pro to "
                + "install apps yet. You can look at files now; "
                + "allow installing before the Install button "
                + "works.");
            screen.button("Allow installing apps",
                android.R.drawable.ic_menu_preferences,
                new Ui.Action() {
                    public void run() { askInstallPermission(act); }
                });
        }
        final EditText search = screen.field("Search app files",
            Ui.INPUT_TEXT, "Type part of a file name.");
        final TextView countLine =
            screen.line("Loading app files, please wait");
        screen.placeStatus();
        final LinearLayout listBox = new LinearLayout(act);
        listBox.setOrientation(LinearLayout.VERTICAL);
        screen.add(listBox, 4);
        final List<Found> found = new ArrayList<Found>();
        final Runnable render = new Runnable() {
            public void run() {
                String query = NativeTools.textOf(search).trim()
                    .toLowerCase(Locale.ENGLISH);
                List<Found> shown = new ArrayList<Found>();
                for (Found item : found) {
                    if (query.isEmpty()
                            || item.name.toLowerCase(Locale.ENGLISH)
                                .contains(query)) {
                        shown.add(item);
                    }
                }
                countLine.setText("App files, total " + shown.size()
                    + (shown.size() == 1 ? " file" : " files"));
                listBox.removeAllViews();
                if (shown.isEmpty()) {
                    TextView empty = Ui.lineText(act, found.isEmpty()
                        ? "No APK, XAPK, APKS or APKM files found "
                            + "on this phone. Download an app file "
                            + "first, then come back here."
                        : "No app file matches your search.");
                    listBox.addView(empty,
                        Ui.matchWrapParams(act, 10));
                    return;
                }
                for (final Found item : shown) {
                    String label = item.name + ", "
                        + ArchiveTools.extensionOf(item.name)
                            .toUpperCase(Locale.ENGLISH)
                        + " app file"
                        + (item.size >= 0
                            ? ", " + FileManager.fmtSize(item.size)
                            : "")
                        + (item.modified > 0
                            ? ", " + fmtDate(item.modified) : "");
                    screen.buttonIn(listBox, label,
                        android.R.drawable.ic_menu_agenda,
                        new Ui.Action() {
                            public void run() {
                                openDetail(act, item.uri, item.name,
                                    item.path);
                            }
                        });
                }
            }
        };
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a,
                    int b, int c) {}
            public void onTextChanged(CharSequence s, int a,
                    int b, int c) {}
            public void afterTextChanged(Editable s) {
                render.run();
            }
        });
        final Runnable load = new Runnable() {
            public void run() {
                new Thread(new Runnable() {
                    public void run() {
                        final List<Found> loaded = scan(act);
                        act.runOnUiThread(new Runnable() {
                            public void run() {
                                found.clear();
                                found.addAll(loaded);
                                render.run();
                            }
                        });
                    }
                }, "bcw-install-scan").start();
            }
        };
        screen.button("Refresh list",
            android.R.drawable.ic_menu_rotate, new Ui.Action() {
                public void run() {
                    screen.info("Refreshing, please wait");
                    load.run();
                }
            });
        NativeTools.backButton(screen);
        screen.onResume = load;
        load.run();
        return screen;
    }

    private static String fmtDate(long millis) {
        try {
            return new java.text.SimpleDateFormat("d MMM yyyy",
                Locale.ENGLISH).format(new java.util.Date(millis));
        } catch (Exception e) {
            return "";
        }
    }

    /** MediaStore scan plus Download/Documents folders. */
    private static List<Found> scan(MainActivity act) {
        List<Found> out = new ArrayList<Found>();
        Set<String> seen = new HashSet<String>();
        Uri filesUri = Build.VERSION.SDK_INT >= 29
            ? MediaStore.Files.getContentUri(
                MediaStore.VOLUME_EXTERNAL)
            : Uri.parse("content://media/external/file");
        String name = "LOWER("
            + MediaStore.MediaColumns.DISPLAY_NAME + ")";
        String selection = name + " LIKE '%.apk' OR " + name
            + " LIKE '%.xapk' OR " + name + " LIKE '%.apks' OR "
            + name + " LIKE '%.apkm'";
        Cursor cursor = null;
        try {
            cursor = act.getContentResolver().query(filesUri,
                new String[]{
                    MediaStore.MediaColumns._ID,
                    MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.MediaColumns.SIZE,
                    MediaStore.MediaColumns.DATE_MODIFIED,
                    MediaStore.MediaColumns.DATA,
                }, selection, null,
                MediaStore.MediaColumns.DATE_MODIFIED + " DESC");
            if (cursor != null) {
                while (cursor.moveToNext()) {
                    Found item = new Found();
                    item.name = cursor.getString(1);
                    if (item.name == null
                            || !isInstallableName(item.name)) {
                        continue;
                    }
                    item.size = cursor.isNull(2)
                        ? -1 : cursor.getLong(2);
                    item.modified = cursor.isNull(3)
                        ? 0 : cursor.getLong(3) * 1000L;
                    item.path = cursor.isNull(4)
                        ? "" : cursor.getString(4);
                    item.uri = Uri.withAppendedPath(filesUri,
                        String.valueOf(cursor.getLong(0)));
                    String key = item.path.isEmpty()
                        ? item.uri.toString() : item.path;
                    if (seen.add(key)) out.add(item);
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (cursor != null) cursor.close();
        }
        File root = Environment.getExternalStorageDirectory();
        if (root != null) {
            String[] folders = {"Download", "Documents",
                "Download/BCW Extracted"};
            for (String folder : folders) {
                File[] children =
                    new File(root, folder).listFiles();
                if (children == null) continue;
                for (File child : children) {
                    if (!child.isFile()
                            || !isInstallableName(child.getName())) {
                        continue;
                    }
                    if (!seen.add(child.getAbsolutePath())) {
                        continue;
                    }
                    Found item = new Found();
                    item.name = child.getName();
                    item.path = child.getAbsolutePath();
                    item.size = child.length();
                    item.modified = child.lastModified();
                    item.uri = Uri.fromFile(child);
                    out.add(item);
                }
            }
        }
        Collections.sort(out, new Comparator<Found>() {
            public int compare(Found a, Found b) {
                return a.name.compareToIgnoreCase(b.name);
            }
        });
        return out;
    }

    // ================= install permission =================
    static boolean canInstall(Context ctx) {
        if (Build.VERSION.SDK_INT >= 26) {
            try {
                return ctx.getPackageManager()
                    .canRequestPackageInstalls();
            } catch (Exception e) {
                return false;
            }
        }
        // Android 7 and below: one global unknown-sources switch.
        try {
            return Settings.Secure.getInt(ctx.getContentResolver(),
                Settings.Secure.INSTALL_NON_MARKET_APPS, 0) == 1;
        } catch (Exception e) {
            return false;
        }
    }

    private static void askInstallPermission(MainActivity act) {
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                Intent intent = new Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + act.getPackageName()));
                act.startActivity(intent);
            } else {
                act.startActivity(new Intent(
                    Settings.ACTION_SECURITY_SETTINGS));
            }
            act.announceCurrent("In Settings, allow BCW Tools "
                + "Pro to install apps, then come back here.");
        } catch (Exception e) {
            act.announceCurrent("Install permission settings "
                + "could not open. Open Settings, Apps, BCW "
                + "Tools Pro, and allow installing apps there.");
        }
    }

    // ================= detail screen =================
    public static void openDetail(final MainActivity act,
            final Uri uri, final String displayName,
            final String path) {
        final Ui.Screen loading =
            new Ui.Screen(act, "Package Installer");
        loading.line("Reading " + displayName + ", please wait");
        NativeTools.backButton(loading);
        act.navShowScreen(loading);
        new Thread(new Runnable() {
            public void run() {
                Inspection inspection;
                try {
                    inspection = inspect(act, uri, displayName,
                        path);
                } catch (Exception e) {
                    inspection = new Inspection();
                    inspection.displayName = displayName;
                    inspection.problem = displayName
                        + " could not be read as an app file. It "
                        + "may be damaged, incomplete, or not a "
                        + "real APK, XAPK, APKS or APKM file.";
                }
                final Inspection done = inspection;
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (act.isCurrent(loading)) {
                            act.replaceCurrent(
                                detailScreen(act, done));
                        }
                    }
                });
            }
        }, "bcw-install-inspect").start();
    }

    private static Ui.Screen detailScreen(final MainActivity act,
            final Inspection inspection) {
        final Ui.Screen screen =
            new Ui.Screen(act, "Package Installer");
        NativeTools.backButton(screen);
        screen.line("File: " + inspection.displayName);
        if (!inspection.problem.isEmpty()) {
            screen.line(inspection.problem);
            screen.placeStatus();
            screen.err(inspection.problem);
            NativeTools.backButton(screen);
            return screen;
        }
        screen.line("App name: " + inspection.appLabel);
        screen.line("Package: " + inspection.packageName);
        screen.line("Version: " + inspection.versionName
            + ", version code " + inspection.versionCode);
        screen.line("Size: "
            + FileManager.fmtSize(inspection.totalSize)
            + (inspection.parts.size() > 1
                ? ", in " + inspection.parts.size()
                    + " parts for this phone"
                : ""));
        if (inspection.minSdk > 0) {
            screen.line("Needs Android version level "
                + inspection.minSdk + " or newer. This phone is "
                + "level " + Build.VERSION.SDK_INT + ".");
        }
        // Already installed? Newer, older or the same?
        String installedWords = installedComparison(act,
            inspection);
        screen.line(installedWords);
        if (!inspection.obbEntries.isEmpty()) {
            screen.line("This app also has "
                + inspection.obbEntries.size()
                + " expansion data file"
                + (inspection.obbEntries.size() == 1 ? "" : "s")
                + ", copied after installing when Android "
                + "allows.");
        }
        screen.placeStatus();
        if (!canInstall(act)) {
            screen.line("Android has not allowed BCW Tools Pro "
                + "to install apps yet.");
            screen.button("Allow installing apps",
                android.R.drawable.ic_menu_preferences,
                new Ui.Action() {
                    public void run() {
                        askInstallPermission(act);
                    }
                });
        }
        final Button[] installBtn = new Button[1];
        installBtn[0] = screen.button(
            "Install " + inspection.appLabel + ", version "
                + inspection.versionName,
            android.R.drawable.ic_menu_agenda, new Ui.Action() {
                public void run() {
                    if (!canInstall(act)) {
                        screen.err("Allow installing apps first: "
                            + "tap Allow installing apps above, "
                            + "turn it on in Settings, then come "
                            + "back and tap Install.");
                        return;
                    }
                    screen.busy(installBtn[0], true);
                    screen.info("Preparing install, please wait. "
                        + "Android will ask you to confirm.");
                    install(act, screen, inspection,
                        installBtn[0]);
                }
            });
        screen.subheading("Permissions this app asks for");
        if (inspection.permissions.isEmpty()) {
            screen.line("This app asks for no permissions.");
        } else {
            screen.line("Total " + inspection.permissions.size()
                + " permissions. Swipe to hear each one.");
            for (String permission : inspection.permissions) {
                screen.line(friendlyPermission(permission));
            }
        }
        NativeTools.backButton(screen);
        screen.onResume = new Runnable() {
            public void run() {
                // Returning from install-permission Settings:
                // repaint so the allow button disappears.
                if (canInstall(act)) {
                    act.replaceCurrent(
                        detailScreen(act, inspection));
                }
            }
        };
        return screen;
    }

    private static String installedComparison(MainActivity act,
            Inspection inspection) {
        try {
            PackageInfo installed = act.getPackageManager()
                .getPackageInfo(inspection.packageName, 0);
            long installedCode = versionCodeOf(installed);
            String installedName = installed.versionName == null
                ? "" : installed.versionName;
            if (inspection.versionCode > installedCode) {
                return "Already installed: version "
                    + installedName
                    + ". This file is newer, so installing "
                    + "updates the app.";
            }
            if (inspection.versionCode < installedCode) {
                return "Already installed: version "
                    + installedName
                    + ". This file is older. Android usually "
                    + "refuses to install an older version over "
                    + "a newer one.";
            }
            return "Already installed: version " + installedName
                + ", the same as this file. Installing again "
                + "reinstalls the same version.";
        } catch (PackageManager.NameNotFoundException e) {
            return "Not installed on this phone yet.";
        } catch (Exception e) {
            return "Installed state could not be checked.";
        }
    }

    private static long versionCodeOf(PackageInfo info) {
        if (Build.VERSION.SDK_INT >= 28) {
            return info.getLongVersionCode();
        }
        return info.versionCode;
    }

    private static String friendlyPermission(String permission) {
        String shortName = permission;
        int dot = permission.lastIndexOf('.');
        if (dot >= 0) shortName = permission.substring(dot + 1);
        String words = shortName.replace('_', ' ')
            .toLowerCase(Locale.ENGLISH);
        if (words.length() > 0) {
            words = Character.toUpperCase(words.charAt(0))
                + words.substring(1);
        }
        return words + " (" + permission + ")";
    }

    // ================= inspection =================
    private static Inspection inspect(MainActivity act, Uri uri,
            String displayName, String path) throws Exception {
        deviceDensityDpi = act.getResources().getDisplayMetrics()
            .densityDpi;
        Inspection inspection = new Inspection();
        inspection.displayName = displayName;
        String ext = ArchiveTools.extensionOf(displayName);
        File source = null;
        if (path != null && !path.isEmpty()) {
            File candidate = new File(path);
            if (candidate.isFile()) source = candidate;
        }
        if (source == null && uri != null
                && "file".equals(uri.getScheme())
                && uri.getPath() != null) {
            File candidate = new File(uri.getPath());
            if (candidate.isFile()) source = candidate;
        }
        if (ext.equals("apk")) {
            File apk = source;
            if (apk == null) {
                apk = ArchiveTools.copyUriToCache(act, uri,
                    displayName);
            }
            Part part = readPart(act, apk, displayName);
            if (part == null) {
                inspection.problem = displayName
                    + " is not a readable APK file. It may be "
                    + "damaged or incomplete.";
                return inspection;
            }
            inspection.parts.add(part);
            fillFromBase(act, inspection, apk);
            inspection.totalSize = apk.length();
            return inspection;
        }
        // Container: XAPK / APKS / APKM (ZIP of APKs).
        File container = source;
        if (container == null) {
            container = ArchiveTools.copyUriToCache(act, uri,
                displayName);
        }
        inspection.containerFile = container;
        List<ArchiveTools.EntryInfo> entries;
        try {
            entries = ArchiveTools.listEntries(container);
        } catch (ArchiveTools.ArchiveException e) {
            inspection.problem = displayName
                + " could not be opened as a "
                + ext.toUpperCase(Locale.ENGLISH)
                + " container. It may be damaged or incomplete.";
            return inspection;
        }
        List<ArchiveTools.EntryInfo> apkEntries =
            new ArrayList<ArchiveTools.EntryInfo>();
        for (ArchiveTools.EntryInfo entry : entries) {
            String lower = entry.name.toLowerCase(Locale.ENGLISH);
            if (entry.directory) continue;
            if (lower.endsWith(".apk")) {
                apkEntries.add(entry);
            } else if (lower.endsWith(".obb")) {
                inspection.obbEntries.add(entry.name);
            }
            // toc.pb and manifest.json etc. are read or ignored
            // below; only .apk entries are ever installed.
        }
        if (apkEntries.isEmpty()) {
            inspection.problem = displayName
                + " contains no APK files, so there is nothing "
                + "to install from it.";
            return inspection;
        }
        List<ArchiveTools.EntryInfo> chosen =
            chooseSplits(apkEntries);
        File dir = new File(act.getCacheDir(),
            "bcw-install-" + System.currentTimeMillis());
        dir.mkdirs();
        File baseApk = null;
        for (ArchiveTools.EntryInfo entry : chosen) {
            String baseName = entry.name;
            int slash = baseName.lastIndexOf('/');
            if (slash >= 0) baseName = baseName.substring(slash + 1);
            File extracted = new File(dir, baseName);
            try {
                ArchiveTools.extractEntryToFile(container, entry,
                    extracted, null);
            } catch (ArchiveTools.WrongPasswordException e) {
                inspection.problem = displayName
                    + " is password protected, so its app files "
                    + "cannot be installed from here.";
                return inspection;
            }
            Part part = readPart(act, extracted, baseName);
            if (part == null) {
                inspection.problem = "One part inside "
                    + displayName + " (" + baseName
                    + ") is not a readable APK, so nothing was "
                    + "installed.";
                return inspection;
            }
            inspection.parts.add(part);
            inspection.totalSize += extracted.length();
            if (isBaseEntry(entry.name)) baseApk = extracted;
        }
        if (baseApk == null) {
            // Largest part is treated as the base for display.
            Part largest = null;
            for (Part part : inspection.parts) {
                if (largest == null || part.size > largest.size) {
                    largest = part;
                }
            }
            baseApk = largest.file;
        }
        fillFromBase(act, inspection, baseApk);
        // Every part must belong to the same app and version,
        // with the same signing certificate.
        for (Part part : inspection.parts) {
            if (!part.packageName.equals(inspection.packageName)) {
                inspection.problem = "The parts inside "
                    + displayName
                    + " do not all belong to the same app, so "
                    + "nothing was installed.";
                return inspection;
            }
            if (part.versionCode != inspection.versionCode) {
                inspection.problem = "The parts inside "
                    + displayName
                    + " are not all the same version, so "
                    + "nothing was installed.";
                return inspection;
            }
            if (!inspection.parts.get(0).signature.isEmpty()
                    && !part.signature.isEmpty()
                    && !part.signature.equals(
                        inspection.parts.get(0).signature)) {
                inspection.problem = "The parts inside "
                    + displayName
                    + " are signed by different keys, so "
                    + "nothing was installed.";
                return inspection;
            }
        }
        return inspection;
    }

    private static boolean isBaseEntry(String entryName) {
        String lower = entryName.toLowerCase(Locale.ENGLISH);
        int slash = lower.lastIndexOf('/');
        if (slash >= 0) lower = lower.substring(slash + 1);
        return lower.equals("base.apk")
            || lower.equals("base-master.apk")
            || (!lower.startsWith("split_")
                && !lower.startsWith("config.")
                && !lower.contains(".config."));
    }

    /**
     * Choose base + splits for this phone. Config splits for a
     * different processor type, screen density or language are
     * left out; everything else (feature splits) is kept. All
     * chosen APKs are installed unchanged.
     */
    private static List<ArchiveTools.EntryInfo> chooseSplits(
            List<ArchiveTools.EntryInfo> apkEntries) {
        List<String> abis = new ArrayList<String>();
        for (String abi : Build.SUPPORTED_ABIS) {
            abis.add(abi.replace('-', '_')
                .toLowerCase(Locale.ENGLISH));
        }
        String[] abiTokens = {"arm64_v8a", "armeabi_v7a",
            "armeabi", "x86_64", "x86", "mips64", "mips"};
        String bestAbi = null;
        for (String abi : abis) {
            for (ArchiveTools.EntryInfo entry : apkEntries) {
                if (entry.name.toLowerCase(Locale.ENGLISH)
                        .contains(abi)) {
                    bestAbi = abi;
                    break;
                }
            }
            if (bestAbi != null) break;
        }
        String[] densities = {"ldpi", "mdpi", "tvdpi", "hdpi",
            "xhdpi", "xxhdpi", "xxxhdpi"};
        int[] densityValues = {120, 160, 213, 240, 320, 480, 640};
        // Density is chosen per-device below using display dpi;
        // here we only know a density split exists. The actual
        // best bucket needs a Context, so chooseSplits keeps the
        // closest by a fixed order refined in inspectWithDensity.
        String language = Locale.getDefault().getLanguage()
            .toLowerCase(Locale.ENGLISH);
        List<ArchiveTools.EntryInfo> chosen =
            new ArrayList<ArchiveTools.EntryInfo>();
        List<ArchiveTools.EntryInfo> densityEntries =
            new ArrayList<ArchiveTools.EntryInfo>();
        for (ArchiveTools.EntryInfo entry : apkEntries) {
            String lower = entry.name.toLowerCase(Locale.ENGLISH);
            String abiToken = null;
            for (String token : abiTokens) {
                if (lower.contains(token)) { abiToken = token; break; }
            }
            if (abiToken != null) {
                if (bestAbi != null && abiToken.equals(bestAbi)) {
                    chosen.add(entry);
                }
                // Other processor types are left out. If none
                // matched this phone, Android would refuse the
                // app anyway; base-only install then reports
                // Android's own message.
                continue;
            }
            boolean isDensity = false;
            for (String density : densities) {
                if (lower.contains(density)) {
                    isDensity = true;
                    break;
                }
            }
            if (isDensity) {
                densityEntries.add(entry);
                continue;
            }
            if (isLanguageSplit(lower)) {
                String splitLanguage = languageOfSplit(lower);
                if (splitLanguage.equals(language)
                        || splitLanguage.equals("en")) {
                    chosen.add(entry);
                }
                continue;
            }
            chosen.add(entry);
        }
        if (!densityEntries.isEmpty()) {
            // Closest density bucket to a typical phone; refined
            // by device dpi in chooseDensity when available.
            ArchiveTools.EntryInfo best = densityEntries.get(0);
            int bestDistance = Integer.MAX_VALUE;
            int deviceDpi = deviceDensityDpi;
            for (ArchiveTools.EntryInfo entry : densityEntries) {
                String lower =
                    entry.name.toLowerCase(Locale.ENGLISH);
                for (int i = 0; i < densities.length; i++) {
                    if (lower.contains(densities[i])) {
                        int distance = Math.abs(
                            densityValues[i] - deviceDpi);
                        if (distance < bestDistance) {
                            bestDistance = distance;
                            best = entry;
                        }
                    }
                }
            }
            chosen.add(best);
        }
        if (chosen.isEmpty()) chosen.addAll(apkEntries);
        return chosen;
    }

    private static int deviceDensityDpi = 420;

    private static boolean isLanguageSplit(String lowerName) {
        // config.en.apk / split_config.en.apk style, where the
        // token after config. is a 2-3 letter language code and
        // not a density/abi/feature word.
        String token = languageOfSplit(lowerName);
        return token.length() >= 2 && token.length() <= 3
            && token.matches("[a-z]+");
    }

    private static String languageOfSplit(String lowerName) {
        String name = lowerName;
        int slash = name.lastIndexOf('/');
        if (slash >= 0) name = name.substring(slash + 1);
        if (name.endsWith(".apk")) {
            name = name.substring(0, name.length() - 4);
        }
        int config = name.lastIndexOf("config.");
        if (config < 0) return "";
        String rest = name.substring(config + "config.".length());
        int dot = rest.indexOf('.');
        if (dot >= 0) rest = rest.substring(0, dot);
        int dash = rest.indexOf('-');
        if (dash >= 0) rest = rest.substring(0, dash);
        String[] notLanguage = {"arm64", "armeabi", "x86",
            "mips", "ldpi", "mdpi", "tvdpi", "hdpi", "xhdpi",
            "xxhdpi", "xxxhdpi", "nodpi", "anydpi"};
        for (String word : notLanguage) {
            if (rest.equals(word)) return "";
        }
        return rest;
    }

    private static Part readPart(MainActivity act, File apk,
            String entryName) {
        try {
            int flags = PackageManager.GET_META_DATA;
            if (Build.VERSION.SDK_INT >= 28) {
                flags |= PackageManager.GET_SIGNING_CERTIFICATES;
            } else {
                flags |= PackageManager.GET_SIGNATURES;
            }
            PackageInfo info = act.getPackageManager()
                .getPackageArchiveInfo(apk.getAbsolutePath(), flags);
            if (info == null || info.packageName == null) {
                return null;
            }
            Part part = new Part();
            part.entryName = entryName;
            part.file = apk;
            part.size = apk.length();
            part.packageName = info.packageName;
            part.versionCode = versionCodeOf(info);
            part.signature = signatureDigest(info);
            return part;
        } catch (Exception e) {
            return null;
        }
    }

    private static String signatureDigest(PackageInfo info) {
        try {
            byte[] cert = null;
            if (Build.VERSION.SDK_INT >= 28
                    && info.signingInfo != null
                    && info.signingInfo
                        .getApkContentsSigners() != null
                    && info.signingInfo
                        .getApkContentsSigners().length > 0) {
                cert = info.signingInfo.getApkContentsSigners()[0]
                    .toByteArray();
            } else if (info.signatures != null
                    && info.signatures.length > 0) {
                cert = info.signatures[0].toByteArray();
            }
            if (cert == null) return "";
            MessageDigest digest =
                MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(cert);
            StringBuilder sb = new StringBuilder();
            for (byte b : hash) {
                sb.append(String.format(Locale.ENGLISH, "%02x",
                    b & 0xff));
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private static void fillFromBase(MainActivity act,
            Inspection inspection, File baseApk) {
        deviceDensityDpi = act.getResources().getDisplayMetrics()
            .densityDpi;
        int flags = PackageManager.GET_PERMISSIONS
            | PackageManager.GET_META_DATA;
        PackageInfo info = act.getPackageManager()
            .getPackageArchiveInfo(baseApk.getAbsolutePath(),
                flags);
        if (info == null) {
            inspection.problem = inspection.displayName
                + " is not a readable app file.";
            return;
        }
        inspection.packageName = info.packageName;
        inspection.versionName = info.versionName == null
            ? String.valueOf(versionCodeOf(info))
            : info.versionName;
        inspection.versionCode = versionCodeOf(info);
        ApplicationInfo appInfo = info.applicationInfo;
        if (appInfo != null) {
            appInfo.sourceDir = baseApk.getAbsolutePath();
            appInfo.publicSourceDir = baseApk.getAbsolutePath();
            CharSequence label = act.getPackageManager()
                .getApplicationLabel(appInfo);
            inspection.appLabel = label == null
                    || label.toString().isEmpty()
                ? inspection.packageName : label.toString();
            inspection.targetSdk = appInfo.targetSdkVersion;
            if (Build.VERSION.SDK_INT >= 24) {
                inspection.minSdk = appInfo.minSdkVersion;
            }
        } else {
            inspection.appLabel = inspection.packageName;
        }
        if (info.requestedPermissions != null) {
            for (String permission : info.requestedPermissions) {
                inspection.permissions.add(permission);
            }
            Collections.sort(inspection.permissions);
        }
    }

    // ================= install session =================
    private static void install(final MainActivity act,
            final Ui.Screen screen,
            final Inspection inspection,
            final Button installBtn) {
        registerReceiver(act);
        new Thread(new Runnable() {
            public void run() {
                String error = null;
                android.content.pm.PackageInstaller.Session
                    session = null;
                try {
                    android.content.pm.PackageInstaller installer =
                        act.getPackageManager()
                            .getPackageInstaller();
                    android.content.pm.PackageInstaller
                        .SessionParams params =
                        new android.content.pm.PackageInstaller
                            .SessionParams(
                                android.content.pm
                                    .PackageInstaller.SessionParams
                                    .MODE_FULL_INSTALL);
                    params.setAppPackageName(
                        inspection.packageName);
                    params.setSize(inspection.totalSize);
                    int sessionId =
                        installer.createSession(params);
                    session = installer.openSession(sessionId);
                    Set<String> usedNames = new HashSet<String>();
                    for (Part part : inspection.parts) {
                        String splitName = part.entryName;
                        int slash = splitName.lastIndexOf('/');
                        if (slash >= 0) {
                            splitName =
                                splitName.substring(slash + 1);
                        }
                        if (!splitName.toLowerCase(Locale.ENGLISH)
                                .endsWith(".apk")) {
                            splitName = splitName + ".apk";
                        }
                        String unique = splitName;
                        int counter = 1;
                        while (!usedNames.add(unique)) {
                            unique = counter + "-" + splitName;
                            counter++;
                        }
                        OutputStream out = session.openWrite(unique,
                            0, part.size);
                        try {
                            InputStream in = new FileInputStream(
                                part.file);
                            try {
                                byte[] buf = new byte[65536];
                                int n;
                                while ((n = in.read(buf)) > 0) {
                                    out.write(buf, 0, n);
                                }
                            } finally { in.close(); }
                            session.fsync(out);
                        } finally { out.close(); }
                    }
                    pendingObbInspection =
                        inspection.obbEntries.isEmpty()
                            ? null : inspection;
                    pendingObbActivity = act;
                    Intent result = new Intent(
                        ACTION_INSTALL_RESULT);
                    result.setPackage(act.getPackageName());
                    result.putExtra("bcw_app_label",
                        inspection.appLabel);
                    result.putExtra("bcw_package",
                        inspection.packageName);
                    int flags = PendingIntent.FLAG_UPDATE_CURRENT;
                    if (Build.VERSION.SDK_INT >= 31) {
                        // The system fills in status extras, so
                        // this PendingIntent must be mutable.
                        flags |= PendingIntent.FLAG_MUTABLE;
                    }
                    PendingIntent pending = PendingIntent
                        .getBroadcast(act, sessionId, result,
                            flags);
                    session.commit(pending.getIntentSender());
                    session.close();
                    session = null;
                } catch (Exception e) {
                    error = "Installing could not start. There "
                        + "may not be enough free space, or "
                        + "Android refused this app file.";
                } finally {
                    if (session != null) {
                        try { session.abandon(); }
                        catch (Exception ignored) {}
                    }
                }
                final String finalError = error;
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        screen.busy(installBtn, false);
                        if (finalError != null
                                && act.isCurrent(screen)) {
                            screen.err(finalError);
                        } else if (act.isCurrent(screen)) {
                            screen.info("Android is installing "
                                + inspection.appLabel
                                + ". Confirm in Android's "
                                + "dialog if it asks.");
                        }
                    }
                });
            }
        }, "bcw-install").start();
    }

    private static void registerReceiver(MainActivity act) {
        if (receiverRegistered) return;
        try {
            IntentFilter filter =
                new IntentFilter(ACTION_INSTALL_RESULT);
            Context app = act.getApplicationContext();
            if (Build.VERSION.SDK_INT >= 33) {
                app.registerReceiver(new InstallReceiver(),
                    filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                app.registerReceiver(new InstallReceiver(),
                    filter);
            }
            receiverRegistered = true;
        } catch (Exception ignored) {}
    }

    /**
     * Install result from Android. Parent declares this in both
     * manifests (exported false) so results also arrive if the
     * app process was killed during install; the dynamic
     * registration above covers the process-alive case.
     */
    public static class InstallReceiver extends BroadcastReceiver {
        public void onReceive(final Context context,
                Intent intent) {
            if (intent == null) return;
            int status = intent.getIntExtra(
                android.content.pm.PackageInstaller.EXTRA_STATUS,
                android.content.pm.PackageInstaller
                    .STATUS_FAILURE);
            String label = intent.getStringExtra("bcw_app_label");
            if (label == null || label.isEmpty()) label = "The app";
            String packageName =
                intent.getStringExtra("bcw_package");
            // Dynamic + manifest receivers can both fire for one
            // result; handle each result only once.
            String resultKey = status + ":" + packageName;
            long now = System.currentTimeMillis();
            if (resultKey.equals(lastResultKey)
                    && now - lastResultAt < 3000
                    && status != android.content.pm.PackageInstaller
                        .STATUS_PENDING_USER_ACTION) {
                return;
            }
            lastResultKey = resultKey;
            lastResultAt = now;
            if (status == android.content.pm.PackageInstaller
                    .STATUS_PENDING_USER_ACTION) {
                Intent confirm = (Intent) intent.getParcelableExtra(
                    Intent.EXTRA_INTENT);
                if (confirm != null) {
                    try {
                        confirm.addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK);
                        context.startActivity(confirm);
                    } catch (Exception ignored) {}
                }
                return;
            }
            MainActivity act = pendingObbActivity;
            if (status == android.content.pm.PackageInstaller
                    .STATUS_SUCCESS) {
                String message = label
                    + " installed successfully.";
                if (act != null) act.announceCurrent(message);
                Inspection inspection = pendingObbInspection;
                pendingObbInspection = null;
                if (inspection != null && packageName != null
                        && packageName.equals(
                            inspection.packageName)) {
                    copyObbFiles(context, act, inspection);
                }
                return;
            }
            pendingObbInspection = null;
            String detail = intent.getStringExtra(
                android.content.pm.PackageInstaller
                    .EXTRA_STATUS_MESSAGE);
            String message = failureWords(status, label, detail);
            if (act != null) act.announceCurrent(message);
        }
    }

    private static String failureWords(int status, String label,
            String detail) {
        String reason;
        if (status == android.content.pm.PackageInstaller
                .STATUS_FAILURE_ABORTED) {
            reason = "installing was cancelled";
        } else if (status == android.content.pm.PackageInstaller
                .STATUS_FAILURE_BLOCKED) {
            reason = "Android blocked this install, for example "
                + "because installing apps is not allowed for "
                + "BCW Tools Pro";
        } else if (status == android.content.pm.PackageInstaller
                .STATUS_FAILURE_CONFLICT) {
            reason = "it conflicts with the app already "
                + "installed, for example a different signing "
                + "key or an older version";
        } else if (status == android.content.pm.PackageInstaller
                .STATUS_FAILURE_INCOMPATIBLE) {
            reason = "this app is not compatible with this phone";
        } else if (status == android.content.pm.PackageInstaller
                .STATUS_FAILURE_INVALID) {
            reason = "the app file is invalid or incomplete";
        } else if (status == android.content.pm.PackageInstaller
                .STATUS_FAILURE_STORAGE) {
            reason = "there is not enough free space on this "
                + "phone";
        } else {
            reason = "Android refused the install";
        }
        return label + " was not installed, because " + reason
            + "."
            + (detail == null || detail.isEmpty()
                ? "" : " Android said: " + detail);
    }

    /** Copy XAPK expansion files to Android/obb/<package>/. */
    private static void copyObbFiles(final Context context,
            final MainActivity act,
            final Inspection inspection) {
        new Thread(new Runnable() {
            public void run() {
                String message;
                try {
                    File root = Environment
                        .getExternalStorageDirectory();
                    File obbDir = new File(new File(new File(root,
                        "Android"), "obb"),
                        inspection.packageName);
                    if (!obbDir.exists() && !obbDir.mkdirs()) {
                        throw new Exception("no obb folder");
                    }
                    if (!obbDir.canWrite()) {
                        throw new Exception("obb not writable");
                    }
                    for (String entryName
                            : inspection.obbEntries) {
                        ArchiveTools.EntryInfo entry = null;
                        for (ArchiveTools.EntryInfo candidate
                                : ArchiveTools.listEntries(
                                    inspection.containerFile)) {
                            if (candidate.name.equals(entryName)) {
                                entry = candidate;
                                break;
                            }
                        }
                        if (entry == null) continue;
                        String baseName = entryName;
                        int slash = baseName.lastIndexOf('/');
                        if (slash >= 0) {
                            baseName =
                                baseName.substring(slash + 1);
                        }
                        ArchiveTools.extractEntryToFile(
                            inspection.containerFile, entry,
                            new File(obbDir, baseName), null);
                    }
                    message = "Expansion data copied for "
                        + inspection.appLabel + ".";
                } catch (Exception e) {
                    message = inspection.appLabel
                        + " is installed, but its expansion data "
                        + "could not be copied. Android protects "
                        + "the Android/obb folder. Allow all "
                        + "files access in File Manager and "
                        + "install again, or copy the .obb file "
                        + "to Android/obb/"
                        + inspection.packageName
                        + "/ with another file manager. The app "
                        + "may not work fully without it.";
                }
                final String finalMessage = message;
                if (act != null) {
                    act.runOnUiThread(new Runnable() {
                        public void run() {
                            act.announceCurrent(finalMessage);
                        }
                    });
                }
            }
        }, "bcw-install-obb").start();
    }
}
