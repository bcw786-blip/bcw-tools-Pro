package __PACKAGE__;

import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * BCW App Manager: BCW's own accessible design for the apps on
 * the phone - installed apps, system apps, and APK files made
 * with BCW, in categories, with search. One swipe speaks one
 * whole app; opening an app gives its own screen with Open,
 * Make APK file, Share APK, permissions and information,
 * Force stop and Uninstall.
 *
 * Honest Android limits, also told to the member in the tool:
 *  - Force stop cannot be done by another app. The button
 *    opens the system App info page, where Android's own
 *    Force stop button is. Nothing here pretends otherwise.
 *  - Uninstall goes through Android's own confirmation screen
 *    (ACTION_DELETE). System apps cannot be uninstalled; the
 *    system page may offer Disable instead.
 *  - Some apps are installed as a base APK plus split parts.
 *    Copying only the base would not install on another phone,
 *    so Make APK copies every part, clearly named, and says
 *    all parts are needed together.
 *  - Seeing every app needs the QUERY_ALL_PACKAGES permission
 *    on Android 11+. Without it Android shows only some apps;
 *    the tool says so instead of silently showing a short list.
 *    Coordinator: add that permission (Play declaration needed)
 *    and register screen() as "BCW App Manager";
 *    feature key suggestion "tool:bcw-app-manager".
 *
 * Made and shared APKs live in BcwFolders APP_APKS
 * (Download/BCW Tools Pro/App APKs). Share first builds the
 * copy there, then opens the share sheet - this app has no
 * FileProvider, and Android blocks sharing a raw file path,
 * so the shareable copy is a MediaStore file; it stays in
 * Made APK files where the member can delete it.
 */
public final class BcwAppManager {
    private BcwAppManager() {}

    private static final String APK_MIME =
        "application/vnd.android.package-archive";
    private static final int PAGE = 50;

    private static final class App {
        String label;
        String pkg;
        String versionName;
        long versionCode;
        boolean system;
        boolean updatedSystem;
        boolean enabled;
        long sizeBytes;
        int splitCount;
        long firstInstall;
        long lastUpdate;
        int targetSdk;
        int minSdk;
        String sourceDir;
        String[] splitDirs;
        String labelLower;
        String pkgLower;
        private String spokenCache;
        String spoken() {
            if (spokenCache != null) return spokenCache;
            spokenCache = label + ", version " + versionName
                + ", size " + BcwFolders.spokenSize(sizeBytes)
                + (system ? ", system app" : ", installed app")
                + (enabled ? "" : ", disabled")
                + (splitCount > 0
                    ? ", installed in " + (splitCount + 1) + " parts"
                    : "");
            return spokenCache;
        }
    }

    // Cached app list: reopening the tool, searching and opening
    // a category are instant from cache while one background
    // refresh (never two at once) keeps the list honest.
    private static volatile List<App> cachedApps;
    private static volatile long cachedAppsAtMs;
    private static volatile int cachedMadeCount = -1;
    private static boolean appsLoading;
    private static final List<AppsCallback> appsWaiters =
        new ArrayList<AppsCallback>();
    private static final long CACHE_FRESH_MS = 30_000;

    private interface AppsCallback {
        void onApps(List<App> apps);
    }

    private static boolean cacheFresh() {
        return cachedApps != null && System.currentTimeMillis()
            - cachedAppsAtMs < CACHE_FRESH_MS;
    }

    /**
     * Load apps in the background, joining the one load already
     * running instead of starting a second full package scan.
     * The callback (may be null for a silent cache refresh) runs
     * on the UI thread with the fresh list.
     */
    private static void loadAppsAsync(final MainActivity act,
            AppsCallback callback) {
        synchronized (appsWaiters) {
            if (callback != null) appsWaiters.add(callback);
            if (appsLoading) return;
            appsLoading = true;
        }
        new Thread(new Runnable() {
            public void run() {
                List<App> loadedApps;
                try {
                    loadedApps = loadApps(act);
                } catch (Throwable t) {
                    loadedApps = new ArrayList<App>();
                }
                final List<App> apps = loadedApps;
                final List<AppsCallback> waiters;
                synchronized (appsWaiters) {
                    cachedApps = apps;
                    cachedAppsAtMs = System.currentTimeMillis();
                    appsLoading = false;
                    waiters = new ArrayList<AppsCallback>(
                        appsWaiters);
                    appsWaiters.clear();
                }
                if (waiters.isEmpty()) return;
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        for (AppsCallback waiter : waiters) {
                            waiter.onApps(apps);
                        }
                    }
                });
            }
        }, "bcw-apps-load").start();
    }

    /** All visible apps, label-sorted. Blocking; background only. */
    private static List<App> loadApps(MainActivity act) {
        List<App> out = new ArrayList<App>();
        PackageManager pm = act.getPackageManager();
        List<PackageInfo> packages;
        try {
            // One bulk query carries every PackageInfo with it;
            // asking per app was one extra system call per app.
            packages = pm.getInstalledPackages(0);
        } catch (Exception e) {
            return out;
        }
        for (PackageInfo pi : packages) {
            try {
                ApplicationInfo info = pi.applicationInfo;
                if (info == null) continue;
                App app = new App();
                CharSequence label = pm.getApplicationLabel(info);
                app.label = label == null ? info.packageName
                    : label.toString();
                app.pkg = info.packageName;
                app.system = (info.flags
                    & ApplicationInfo.FLAG_SYSTEM) != 0;
                app.updatedSystem = (info.flags
                    & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0;
                app.enabled = info.enabled;
                app.targetSdk = info.targetSdkVersion;
                app.minSdk = Build.VERSION.SDK_INT >= 24
                    ? info.minSdkVersion : 0;
                app.sourceDir = info.sourceDir;
                app.splitDirs = info.splitSourceDirs;
                app.splitCount = app.splitDirs == null
                    ? 0 : app.splitDirs.length;
                app.sizeBytes = fileSize(info.sourceDir);
                if (app.splitDirs != null) {
                    for (String split : app.splitDirs) {
                        app.sizeBytes += fileSize(split);
                    }
                }
                app.labelLower = app.label.toLowerCase(
                    Locale.ENGLISH);
                app.pkgLower = app.pkg.toLowerCase(Locale.ENGLISH);
                app.versionName = pi.versionName == null
                    ? "not given" : pi.versionName;
                app.versionCode = Build.VERSION.SDK_INT >= 28
                    ? pi.getLongVersionCode() : pi.versionCode;
                app.firstInstall = pi.firstInstallTime;
                app.lastUpdate = pi.lastUpdateTime;
                out.add(app);
            } catch (Exception ignored) {
                // One unreadable package must not empty the list.
            }
        }
        Collections.sort(out, new Comparator<App>() {
            public int compare(App a, App b) {
                return a.label.compareToIgnoreCase(b.label);
            }
        });
        return out;
    }

    private static long fileSize(String path) {
        if (path == null) return 0;
        try {
            File f = new File(path);
            return f.isFile() ? f.length() : 0;
        } catch (Exception e) {
            return 0;
        }
    }

    // ================= Screens =================

    /** App Manager home: categories with counts, search on top. */
    public static Ui.Screen screen(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "BCW App Manager");
        screen.hint("Your apps in categories. Search, or choose "
            + "a category.");
        final LinearLayout results = new LinearLayout(act);
        results.setOrientation(LinearLayout.VERTICAL);
        final List<App>[] loaded = new List[1];
        loaded[0] = cachedApps;
        final Handler searchHandler =
            new Handler(Looper.getMainLooper());
        final Runnable[] pendingSearch = new Runnable[1];
        final String[] lastQuery = new String[1];
        final EditText[] searchHolder = new EditText[1];
        final EditText search = screen.searchRow("Search apps",
            "Type an app name, then Search",
            new Ui.Action() {
                public void run() {
                    String query = searchHolder[0].getText()
                        .toString().trim()
                        .toLowerCase(Locale.ENGLISH);
                    if (query.isEmpty()) {
                        screen.err("Type an app name first, then "
                            + "tap Search.");
                        return;
                    }
                    if (loaded[0] == null) {
                        screen.info("Apps are still loading, "
                            + "please wait a moment and search "
                            + "again.");
                        return;
                    }
                    if (pendingSearch[0] != null) {
                        searchHandler.removeCallbacks(
                            pendingSearch[0]);
                        pendingSearch[0] = null;
                    }
                    lastQuery[0] = query;
                    List<App> found = filter(loaded[0], query);
                    renderApps(act, screen, results, found, PAGE,
                        "matching apps");
                    screen.info(found.isEmpty()
                        ? "No app matches " + query + "."
                        : "Total " + found.size()
                            + " matching apps, below the search "
                            + "box.");
                }
            }, new Ui.Action() {
                public void run() {
                    if (pendingSearch[0] != null) {
                        searchHandler.removeCallbacks(
                            pendingSearch[0]);
                        pendingSearch[0] = null;
                    }
                    lastQuery[0] = null;
                    results.removeAllViews();
                }
            });
        searchHolder[0] = search;
        screen.add(results, 4);
        screen.placeStatus();
        final Button installedBtn = screen.button(
            "Installed apps", new Ui.Action() {
                public void run() {
                    openCategory(act, loaded[0], false,
                        "Installed apps");
                }
            });
        final Button systemBtn = screen.button(
            "System apps", new Ui.Action() {
                public void run() {
                    openCategory(act, loaded[0], true, "System apps");
                }
            });
        final Button madeBtn = screen.button(
            cachedMadeCount >= 0
                ? "Made APK files, total " + cachedMadeCount
                    + (cachedMadeCount == 1 ? " file" : " files")
                    + ". Saved in " + BcwFolders.folder(
                        BcwFolders.APP_APKS).spokenPath()
                : "Made APK files. APK files you made or shared "
                    + "with BCW, saved in " + BcwFolders.folder(
                        BcwFolders.APP_APKS).spokenPath(),
            new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return BcwFolders.folderScreen(act,
                                BcwFolders.APP_APKS);
                        }
                    });
                }
            });
        Ui.compactListItem(act, installedBtn);
        Ui.compactListItem(act, systemBtn);
        Ui.compactListItem(act, madeBtn);
        screen.subheading("About");
        screen.button("What App Manager can and cannot do",
            new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return aboutScreen(act);
                        }
                    });
                }
            });
        if (loaded[0] != null) {
            // Instant open from cache; the background refresh
            // below only relabels counts, never moves focus.
            relabelCounts(act, installedBtn, systemBtn, loaded[0]);
            screen.ok("Total " + loaded[0].size()
                + " apps found on this phone.");
        } else {
            screen.info("Loading your apps, please wait");
        }
        // Live search as the member types, once apps are loaded.
        // Debounced: rebuilding up to 50 rows on every keystroke
        // made typing and swiping stutter.
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a,
                    int b, int c) {}
            public void onTextChanged(CharSequence s, int a,
                    int b, int c) {}
            public void afterTextChanged(Editable s) {
                final String query = s == null ? ""
                    : s.toString().trim().toLowerCase(Locale.ENGLISH);
                if (pendingSearch[0] != null) {
                    searchHandler.removeCallbacks(pendingSearch[0]);
                    pendingSearch[0] = null;
                }
                if (query.isEmpty()) {
                    lastQuery[0] = null;
                    results.removeAllViews();
                    return;
                }
                if (query.equals(lastQuery[0])) return;
                pendingSearch[0] = new Runnable() {
                    public void run() {
                        pendingSearch[0] = null;
                        if (loaded[0] == null
                                || query.equals(lastQuery[0])) {
                            return;
                        }
                        lastQuery[0] = query;
                        renderApps(act, screen, results,
                            filter(loaded[0], query), PAGE,
                            "matching apps");
                    }
                };
                searchHandler.postDelayed(pendingSearch[0], 180);
            }
        });
        if (!cacheFresh()) {
            loadAppsAsync(act, new AppsCallback() {
                public void onApps(List<App> apps) {
                    boolean firstLoad = loaded[0] == null;
                    loaded[0] = apps;
                    if (!act.isCurrent(screen)) return;
                    relabelCounts(act, installedBtn, systemBtn,
                        apps);
                    if (firstLoad) {
                        screen.ok("Total " + apps.size()
                            + " apps found on this phone.");
                        String query = searchHolder[0].getText()
                            .toString().trim()
                            .toLowerCase(Locale.ENGLISH);
                        if (!query.isEmpty()) {
                            lastQuery[0] = query;
                            renderApps(act, screen, results,
                                filter(apps, query), PAGE,
                                "matching apps");
                        }
                    }
                }
            });
        }
        // Made APK count refreshes in the background too.
        new Thread(new Runnable() {
            public void run() {
                final int made = BcwFolders.listFiles(act,
                    BcwFolders.APP_APKS).size();
                cachedMadeCount = made;
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (!act.isCurrent(screen)) return;
                        Ui.relabel(madeBtn, "Made APK files, total "
                            + made + (made == 1 ? " file" : " files")
                            + ". Saved in " + BcwFolders.folder(
                                BcwFolders.APP_APKS).spokenPath());
                    }
                });
            }
        }, "bcw-made-apks-count").start();
        return screen;
    }

    private static void relabelCounts(MainActivity act,
            Button installedBtn, Button systemBtn, List<App> apps) {
        int installed = 0;
        int system = 0;
        for (App app : apps) {
            if (app.system) system++; else installed++;
        }
        Ui.relabel(installedBtn, "Installed apps, total "
            + installed + " apps");
        Ui.relabel(systemBtn, "System apps, total "
            + system + " apps");
    }

    private static List<App> filter(List<App> apps, String query) {
        List<App> out = new ArrayList<App>();
        for (App app : apps) {
            if (app.labelLower.contains(query)
                    || app.pkgLower.contains(query)) {
                out.add(app);
            }
        }
        return out;
    }

    private static void openCategory(final MainActivity act,
            final List<App> loaded, final boolean system,
            final String title) {
        act.navShow(new Ui.Factory() {
            public Ui.Screen create() {
                List<App> source = loaded != null ? loaded
                    : cachedApps;
                if (source != null) {
                    if (!cacheFresh()) {
                        // Silent refresh for the next open; this
                        // list stays still under the member.
                        loadAppsAsync(act, null);
                    }
                    List<App> apps = new ArrayList<App>();
                    for (App app : source) {
                        if (app.system == system) apps.add(app);
                    }
                    return categoryScreen(act, title, apps);
                }
                // First load still running: join it instead of
                // starting a second full package scan.
                final Ui.Screen screen = new Ui.Screen(act, title);
                final LinearLayout box = new LinearLayout(act);
                box.setOrientation(LinearLayout.VERTICAL);
                screen.add(box, 4);
                screen.placeStatus();
                screen.info("Loading apps, please wait");
                loadAppsAsync(act, new AppsCallback() {
                    public void onApps(List<App> all) {
                        if (!act.isCurrent(screen)) return;
                        List<App> apps = new ArrayList<App>();
                        for (App app : all) {
                            if (app.system == system) apps.add(app);
                        }
                        screen.ok("Total " + apps.size() + " apps.");
                        renderApps(act, screen, box, apps, PAGE,
                            "apps");
                    }
                });
                return screen;
            }
        });
    }

    private static Ui.Screen categoryScreen(final MainActivity act,
            String title, final List<App> apps) {
        final Ui.Screen screen = new Ui.Screen(act, title);
        screen.hint("Total " + apps.size() + " apps, in name order. "
            + "Tap an app for its options.");
        final LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        screen.add(box, 4);
        final Handler searchHandler =
            new Handler(Looper.getMainLooper());
        final Runnable[] pendingSearch = new Runnable[1];
        final String[] lastQuery = new String[1];
        final EditText[] searchHolder = new EditText[1];
        final EditText search = screen.searchRow("Search in " + title,
            "Type an app name, then Search", new Ui.Action() {
                public void run() {
                    if (pendingSearch[0] != null) {
                        searchHandler.removeCallbacks(
                            pendingSearch[0]);
                        pendingSearch[0] = null;
                    }
                    String query = searchHolder[0].getText()
                        .toString().trim()
                        .toLowerCase(Locale.ENGLISH);
                    lastQuery[0] = query;
                    List<App> found = query.isEmpty() ? apps
                        : filter(apps, query);
                    renderApps(act, screen, box, found, PAGE,
                        "apps");
                    act.announceCurrent(query.isEmpty()
                        ? "Showing all total " + apps.size()
                            + " apps."
                        : found.isEmpty()
                            ? "No app matches " + query + "."
                            : "Total " + found.size()
                                + " matching apps.");
                }
            }, new Ui.Action() {
                public void run() {
                    if (pendingSearch[0] != null) {
                        searchHandler.removeCallbacks(
                            pendingSearch[0]);
                        pendingSearch[0] = null;
                    }
                    lastQuery[0] = "";
                    renderApps(act, screen, box, apps, PAGE, "apps");
                }
            });
        searchHolder[0] = search;
        // Search row belongs above the list for swiping; the box
        // was added first only so the clear action can use it.
        screen.root.removeView(box);
        screen.add(box, 4);
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a,
                    int b, int c) {}
            public void onTextChanged(CharSequence s, int a,
                    int b, int c) {}
            public void afterTextChanged(Editable s) {
                final String query = s == null ? ""
                    : s.toString().trim().toLowerCase(Locale.ENGLISH);
                if (pendingSearch[0] != null) {
                    searchHandler.removeCallbacks(pendingSearch[0]);
                    pendingSearch[0] = null;
                }
                if (query.equals(lastQuery[0])) return;
                pendingSearch[0] = new Runnable() {
                    public void run() {
                        pendingSearch[0] = null;
                        if (query.equals(lastQuery[0])) return;
                        lastQuery[0] = query;
                        renderApps(act, screen, box,
                            query.isEmpty() ? apps
                                : filter(apps, query),
                            PAGE, "apps");
                    }
                };
                searchHandler.postDelayed(pendingSearch[0], 180);
            }
        });
        renderApps(act, screen, box, apps, PAGE, "apps");
        return screen;
    }

    private static void renderApps(final MainActivity act,
            final Ui.Screen screen, final LinearLayout box,
            final List<App> apps, final int shown, String unit) {
        box.removeAllViews();
        if (apps.isEmpty()) {
            Button none = screen.buttonIn(box,
                "No " + unit + " found", 0, new Ui.Action() {
                    public void run() {}
                });
            Ui.compactListItem(act, none);
            return;
        }
        appendApps(act, screen, box, apps, 0,
            Math.min(shown, apps.size()), unit);
    }

    private static void appendApps(final MainActivity act,
            final Ui.Screen screen, final LinearLayout box,
            final List<App> apps, int from, final int to,
            final String unit) {
        for (int i = from; i < to; i++) {
            final App app = apps.get(i);
            Button btn = screen.buttonIn(box, app.spoken(), 0,
                new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return detailScreen(act, app);
                            }
                        });
                    }
                });
            Ui.compactListItem(act, btn);
            Ui.setStableKey(btn, "bcwapp:" + app.pkg);
        }
        if (apps.size() > to) {
            final Button[] moreHolder = new Button[1];
            Button more = screen.buttonIn(box,
                "Show more apps. Showing " + to
                + " of total " + apps.size() + " apps", 0,
                new Ui.Action() {
                    public void run() {
                        box.removeView(moreHolder[0]);
                        appendApps(act, screen, box, apps, to,
                            Math.min(to + PAGE, apps.size()), unit);
                    }
                });
            moreHolder[0] = more;
            Ui.setStableKey(more, "bcwapp:more:" + unit);
        }
    }

    /** One app: information first, then its own actions only. */
    private static Ui.Screen detailScreen(final MainActivity act,
            final App app) {
        final Ui.Screen screen = new Ui.Screen(act, app.label);
        screen.line("Version " + app.versionName + ", version code "
            + app.versionCode + ".");
        screen.line("Size, " + BcwFolders.spokenSize(app.sizeBytes)
            + (app.splitCount > 0
                ? ", in " + (app.splitCount + 1) + " parts" : "")
            + ". This is the app file size, not its saved data.");
        screen.line(app.system
            ? "System app, part of the phone software"
                + (app.updatedSystem
                    ? ", with an update installed" : "") + "."
            : "Installed app.");
        if (!app.enabled) screen.line("This app is disabled.");
        screen.line("Package name, " + app.pkg + ".");
        if (app.firstInstall > 0) {
            screen.line("Installed on " + dateLine(app.firstInstall)
                + ". Last updated on " + dateLine(app.lastUpdate)
                + ".");
        }
        screen.placeStatus();

        screen.subheading("Use this app");
        screen.button("Open " + app.label, new Ui.Action() {
            public void run() {
                Intent launch = act.getPackageManager()
                    .getLaunchIntentForPackage(app.pkg);
                if (launch == null) {
                    screen.err(app.label + " has no opening screen "
                        + "of its own, so it cannot be opened "
                        + "directly. System parts often work this "
                        + "way.");
                    return;
                }
                try {
                    act.startActivity(launch);
                } catch (Exception e) {
                    screen.err(app.label + " could not open. It may "
                        + "be disabled.");
                }
            }
        });
        screen.button("Permissions and information", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return permissionsScreen(act, app);
                    }
                });
            }
        });

        screen.subheading("APK file");
        if (app.splitCount > 0) {
            screen.hint("This app is installed in "
                + (app.splitCount + 1) + " parts. Make APK copies "
                + "every part; all parts are needed together to "
                + "install it on another phone. The base part "
                + "alone will not install.");
        }
        screen.button("Make APK file. Saves in " + BcwFolders.folder(
                BcwFolders.APP_APKS).spokenPath(), new Ui.Action() {
            public void run() { makeApk(act, screen, app, false); }
        });
        screen.button("Share APK. Builds the copy, then opens "
            + "sharing", new Ui.Action() {
            public void run() { makeApk(act, screen, app, true); }
        });

        screen.subheading("Stop or remove");
        screen.button("Force stop. Opens the system App info page, "
            + "where Android's Force stop button is",
            new Ui.Action() {
                public void run() {
                    screen.info("Opening system App info. Find the "
                        + "Force stop button there. Android does "
                        + "not let one app force stop another, so "
                        + "BCW cannot press it for you.");
                    openAppInfo(act, screen, app);
                }
            });
        if (app.system) {
            screen.button("Uninstall. System apps cannot be "
                + "uninstalled; opens App info, where Disable may "
                + "be offered", new Ui.Action() {
                public void run() { openAppInfo(act, screen, app); }
            });
        } else {
            screen.button("Uninstall " + app.label
                + ". Android will ask you to confirm",
                new Ui.Action() {
                    public void run() {
                        try {
                            Intent intent = new Intent(
                                Intent.ACTION_DELETE,
                                Uri.parse("package:" + app.pkg));
                            act.startActivity(intent);
                        } catch (Exception e) {
                            screen.err("Android's uninstall screen "
                                + "could not open. Open App info "
                                + "and uninstall from there.");
                        }
                    }
                });
        }
        screen.button("System App info page", new Ui.Action() {
            public void run() { openAppInfo(act, screen, app); }
        });
        return screen;
    }

    private static String dateLine(long millis) {
        return new SimpleDateFormat("d MMMM yyyy", Locale.US)
            .format(new Date(millis));
    }

    private static void openAppInfo(MainActivity act,
            Ui.Screen screen, App app) {
        try {
            Intent intent = new Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:" + app.pkg));
            act.startActivity(intent);
        } catch (Exception e) {
            screen.err("The system App info page could not open "
                + "for this app.");
        }
    }

    /** Permissions this app asks for, allowed or not, plus the
     *  remaining technical information. The package queries run
     *  in the background: they are system calls that used to
     *  block the screen opening on the main thread. The screen
     *  itself, with its known lines, appears at once and the
     *  permission lines fill their reserved place. */
    private static Ui.Screen permissionsScreen(
            final MainActivity act, final App app) {
        final Ui.Screen screen = new Ui.Screen(act,
            app.label + " permissions");
        screen.line("Package name, " + app.pkg + ".");
        screen.line("Made for Android version level "
            + app.targetSdk + ", needs at least level "
            + app.minSdk + ".");
        final TextView installerLine =
            screen.line("Installed by, loading.");
        final LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        screen.add(box, 4);
        new Thread(new Runnable() {
            public void run() {
                String installer = null;
                try {
                    if (Build.VERSION.SDK_INT >= 30) {
                        installer = act.getPackageManager()
                            .getInstallSourceInfo(app.pkg)
                            .getInstallingPackageName();
                    } else {
                        installer = act.getPackageManager()
                            .getInstallerPackageName(app.pkg);
                    }
                } catch (Exception ignored) {}
                String[] requested = null;
                int[] flags = null;
                try {
                    PackageInfo pi = act.getPackageManager()
                        .getPackageInfo(app.pkg,
                            PackageManager.GET_PERMISSIONS);
                    requested = pi.requestedPermissions;
                    flags = pi.requestedPermissionsFlags;
                } catch (Exception ignored) {}
                final String installerText = "Installed by, "
                    + (installer == null ? "not recorded"
                        : installer) + ".";
                final String[] req = requested;
                final int[] fl = flags;
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (!act.isCurrent(screen)) return;
                        installerLine.setText(installerText);
                        if (req == null || req.length == 0) {
                            addBoxLine(act, box,
                                "This app asks for no permissions.",
                                false);
                            return;
                        }
                        int granted = 0;
                        for (int i = 0; i < req.length; i++) {
                            if (fl != null && i < fl.length
                                    && (fl[i] & PackageInfo
                                        .REQUESTED_PERMISSION_GRANTED)
                                        != 0) {
                                granted++;
                            }
                        }
                        addBoxLine(act, box, "Permissions, total "
                            + req.length + ", allowed " + granted,
                            true);
                        for (int i = 0; i < req.length; i++) {
                            boolean allowed = fl != null
                                && i < fl.length
                                && (fl[i] & PackageInfo
                                    .REQUESTED_PERMISSION_GRANTED)
                                    != 0;
                            String name = req[i];
                            int dot = name.lastIndexOf('.');
                            String shortName = dot >= 0
                                ? name.substring(dot + 1) : name;
                            addBoxLine(act, box,
                                shortName.replace('_', ' ')
                                    .toLowerCase(Locale.ENGLISH)
                                + ", " + (allowed ? "allowed"
                                    : "not allowed")
                                + ". Full name " + name + ".",
                                false);
                        }
                        screen.hint("To change a permission, open "
                            + "the system App info page and choose "
                            + "Permissions there. Android does not "
                            + "let BCW change another app's "
                            + "permissions.");
                        screen.button("System App info page",
                            new Ui.Action() {
                                public void run() {
                                    openAppInfo(act, screen, app);
                                }
                            });
                    }
                });
            }
        }, "bcw-app-permissions").start();
        return screen;
    }

    private static void addBoxLine(MainActivity act,
            LinearLayout box, String text, boolean heading) {
        TextView tv = heading ? Ui.headingText(act, text, 20)
            : Ui.lineText(act, text);
        LinearLayout.LayoutParams params =
            new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        params.topMargin = Ui.dp(act, heading ? 26 : 10);
        box.addView(tv, params);
    }

    /**
     * Copy the app's APK part(s) into Made APK files, then
     * either report the saved file or open the share sheet with
     * it. The copy stays in Made APK files either way (see the
     * class note on sharing without a FileProvider).
     */
    private static void makeApk(final MainActivity act,
            final Ui.Screen screen, final App app,
            final boolean share) {
        screen.info((share ? "Building APK to share"
            : "Making APK file") + ", please wait");
        new Thread(new Runnable() {
            public void run() {
                String error = null;
                BcwFolders.Created base = null;
                int parts = 0;
                try {
                    String baseName = BcwFolders.sanitize(app.label
                        + " " + app.versionName) + ".apk";
                    base = BcwFolders.copyFileToFolder(act,
                        BcwFolders.APP_APKS, baseName, APK_MIME,
                        new File(app.sourceDir));
                    parts = 1;
                    if (app.splitDirs != null) {
                        for (String split : app.splitDirs) {
                            String splitName = new File(split).getName();
                            BcwFolders.copyFileToFolder(act,
                                BcwFolders.APP_APKS,
                                BcwFolders.sanitize(app.label + " "
                                    + app.versionName + " part "
                                    + splitName.replace(".apk", ""))
                                    + ".apk",
                                APK_MIME, new File(split));
                            parts++;
                        }
                    }
                } catch (Exception e) {
                    error = "The APK file could not be made. The app "
                        + "file may be protected, or storage may be "
                        + "full.";
                }
                final String err = error;
                final BcwFolders.Created made = base;
                final int partCount = parts;
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (act.isFinishing()) return;
                        if (err != null || made == null) {
                            screen.err(err == null
                                ? "The APK file could not be made."
                                : err);
                            return;
                        }
                        if (cachedMadeCount >= 0) {
                            cachedMadeCount += partCount;
                        }
                        String saved = "Saved in " + BcwFolders.folder(
                                BcwFolders.APP_APKS).spokenPath()
                            + " as " + made.name
                            + (partCount > 1
                                ? ", with total " + partCount
                                    + " parts. All parts are needed "
                                    + "together to install."
                                : ".");
                        if (share) {
                            screen.info("Opening sharing. " + saved
                                + " You can delete it later from "
                                + "Made APK files.");
                            BcwFolders.shareUri(act, screen, made.uri,
                                APK_MIME, "Share " + app.label
                                + " APK");
                        } else {
                            screen.ok("APK file made. " + saved);
                        }
                    }
                });
            }
        }, "bcw-make-apk").start();
    }

    private static Ui.Screen aboutScreen(final MainActivity act) {
        Ui.Screen screen = new Ui.Screen(act,
            "About BCW App Manager");
        screen.line("Installed apps are the apps added to the "
            + "phone. System apps came with the phone software. "
            + "Made APK files are the APK copies you made or "
            + "shared with BCW, saved in " + BcwFolders.folder(
                BcwFolders.APP_APKS).spokenPath() + ".");
        screen.line("Make APK file copies the app's own APK into "
            + "Made APK files, so you can keep it or send it. "
            + "Share APK builds that copy first, then opens the "
            + "sharing list. The copy stays in Made APK files; "
            + "delete it there when you no longer need it.");
        screen.line("Some apps are installed in several parts. "
            + "BCW copies every part and names them clearly, "
            + "because the base part alone will not install on "
            + "another phone. Paid apps may still refuse to run "
            + "on another phone; that check belongs to the app "
            + "itself, and no APK copy can change it.");
        screen.line("Force stop and permission changes belong to "
            + "Android: no app may force stop another app or "
            + "change its permissions. BCW opens the system App "
            + "info page where those buttons live. Uninstall "
            + "uses Android's own confirmation screen. System "
            + "apps cannot be uninstalled; Android may offer "
            + "Disable on the App info page instead.");
        screen.line("On newer Android, seeing every app needs a "
            + "special permission. If the lists look shorter than "
            + "your real apps, that permission is not yet allowed "
            + "for BCW, and Android is showing only some apps.");
        return screen;
    }
}
