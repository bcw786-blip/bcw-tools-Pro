package __PACKAGE__;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.webkit.ConsoleMessage;
import android.webkit.GeolocationPermissions;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONObject;

/**
 * BCW native shell (v2.0): real native Android screens (programmatic
 * views, no libraries) for login/home/chat/admin, with the WebView kept
 * for the tools bundle (public) and as full-admin/setup fallback (admin).
 * The OTA web bundle still updates on a single open, and the app itself
 * self-updates: on launch it checks the backend for a newer APK and
 * offers "Update now" before the home screen. Any startup failure is
 * shown on screen (TalkBack-readable) instead of the app silently closing.
 */
public class MainActivity extends Activity {
    private static final String TAG = "BCW-SHELL";
    private static final String HOST = "appassets.androidplatform.net";
    private static final int REQ_FILE = 1001;
    private static final int REQ_PERM = 1002;
    private static final int REQ_BRIDGE_PERM = 1003;
    private static final int REQ_GEO_PERM = 1004;
    static final int REQ_LOCATION = 1005;
    static final int REQ_DOC = 1006;
    static final int REQ_NATIVE_PERM = 1007;
    static final int REQ_PICK = 1008;
    static final int REQ_STORAGE = 1009;
    static final int REQ_TREE = 1010;
    private Uri pendingDocUri;
    private Runnable pendingPermAction;
    private UriCallback pendingPick;

    /** Native tools file picker callback (Notepad / Reader open file). */
    public interface UriCallback { void run(Uri uri); }

    // ---------- navigation ----------
    private static final class Entry {
        final Ui.Factory factory;
        Ui.Screen screen;
        Entry(Ui.Factory factory, Ui.Screen screen) {
            this.factory = factory; this.screen = screen;
        }
    }
    private final List<Entry> stack = new ArrayList<Entry>();
    private Entry current;
    private static volatile boolean foreground;
    boolean isForeground() { return foreground && !isFinishing(); }
    private ScrollView scrollView;

    // ---------- web fallback ----------
    private WebView webView;
    private boolean webOpen;
    private boolean webTokenInjected;
    private String webReadyMessage = "";
    private ValueCallback<Uri[]> fileCallback;
    private PermissionRequest pendingPermission;
    private String pendingGeoOrigin;
    private GeolocationPermissions.Callback pendingGeoCallback;
    private boolean bridgeLocationInFlight;

    // ---------- boot / visit / update ----------
    private boolean bootContinued;
    private boolean visitRecorded;
    private boolean visitWaitingForLocation;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private Ui.Screen updateScreen;
    private JSONObject pendingUpdate;
    // Forced-update gate (owner fault 2026-12-18 v2.5.3): once a
    // mandatory update is found, NOTHING may replace its screen.
    // Instant start runs boot (VPN/storage gates, /me, Home)
    // beside the update check; whichever finished last used to
    // win, so Home overwrote "Update required" and the update
    // vanished. Now late boot/home navigation is dropped while
    // the gate is up; only the update screen itself and the
    // changelog opened from it may show. Offline never sets
    // the gate, so offline tools keep working.
    private boolean updateGate;
    // One-shot pass for the changelog opened FROM the update
    // screen; every other navigation is blocked while gate up.
    private boolean allowUpdateChildNav;
    private boolean navBlockedByUpdate() {
        // Owner fault 2026-12-18 18:15 (v2.5.4/2.5.5): this used
        // to also require !isCurrent(updateScreen), so while the
        // update screen WAS showing, late boot/Home navigation
        // was allowed and replaced it; then Back was consumed by
        // the gate on Home and the app could only be closed from
        // Recents. The gate must block regardless of what is
        // currently showing.
        return updateGate;
    }
    // Notification tap: section/chat to open once boot/login is
    // done (or immediately, when the app is already running).
    // Extras come from BcwNotifications (bcw_section / bcw_chat);
    // the older admin-only extra is still honoured.
    private String pendingSection = "";
    private String pendingChat = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (!TamperCheck.isOriginal(this)) {
            // Modified / re-signed copy: refuse with a plain message.
            Ui.Screen blocked = new Ui.Screen(this, "BCW Tools Pro");
            blocked.line("This copy of the app has been changed and "
                + "cannot run. Please install the original BCW app. "
                + "ایپ کی یہ کاپی تبدیل کی گئی ہے اور نہیں چل سکتی۔ "
                + "براہ کرم اصل BCW ایپ install کریں۔");
            scrollView = new ScrollView(this);
            scrollView.setFillViewport(true);
            current = new Entry(null, blocked);
            display(blocked);
            return;
        }
        try {
            // Deferred: JobScheduler IPC must not delay first screen.
            final MainActivity self = this;
            new android.os.Handler(android.os.Looper.getMainLooper())
                .postDelayed(new Runnable() {
                    public void run() {
                        if (!self.isFinishing()) {
                            BcwNotifications.ensureChannels(self);
                            // Push registration on boot; no-op
                            // without login/Firebase, periodic
                            // fallback retained (PushClient).
                            PushClient.register(self);
                            UpdateNotify.schedule(self);
                        }
                    }
                }, 2500);
            pendingSection = sectionOf(getIntent());
            pendingChat = chatOf(getIntent());
            pendingDocUri = ApiClient.isAdmin() ? null
                : DocReader.intentUri(getIntent());
            start();
            if (getIntent() != null) handleInstallIntent(getIntent());
        } catch (Throwable t) {
            Log.e(TAG, "startup failed", t);
            showError(t);
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleInstallIntent(intent);
        String section = sectionOf(intent);
        if (!section.isEmpty()) {
            pendingSection = section;
            pendingChat = chatOf(intent);
            // Already booted and logged in: open the section now.
            // Otherwise boot/login consumes it (dashboard for
            // Admin, home routing for the public app).
            if (bootContinued) openPendingSectionLater();
        }
        Uri docUri = ApiClient.isAdmin() ? null : DocReader.intentUri(intent);
        if (docUri != null) {
            pendingDocUri = docUri;
            bootContinued = true;
            DocReader.open(this, docUri);
        }
    }

    private static String sectionOf(Intent intent) {
        if (intent == null) return "";
        String section = intent.getStringExtra(
            BcwNotifications.EXTRA_SECTION);
        if ((section == null || section.trim().isEmpty())
                && ApiClient.isAdmin()) {
            section = intent.getStringExtra(
                AdminNotify.EXTRA_SECTION);
        }
        return section == null ? "" : section.trim();
    }

    private static String chatOf(Intent intent) {
        if (intent == null) return "";
        String chat = intent.getStringExtra(
            BcwNotifications.EXTRA_CHAT);
        return chat == null ? "" : chat.trim();
    }

    /**
     * Open the section a notification pointed at, on top of the
     * current screen so Back returns there. Called after
     * boot/login and directly on a tap while running. No token
     * yet, or the forced-update gate is up: keep it pending.
     */
    void openPendingSectionLater() {
        if (pendingSection.isEmpty() || updateGate) return;
        if (ApiClient.token(this).isEmpty()) return;
        final String section = pendingSection;
        final String chat = pendingChat;
        if (ApiClient.isAdmin()
                && !AdminScreens.isKnownSection(section)) {
            pendingSection = "";
            pendingChat = "";
            return;
        }
        if (!ApiClient.isAdmin()
                && !PublicScreens.isKnownSection(section)) {
            pendingSection = "";
            pendingChat = "";
            return;
        }
        pendingSection = "";
        pendingChat = "";
        handler.postDelayed(new Runnable() {
            public void run() {
                if (isFinishing() || updateGate) return;
                navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return ApiClient.isAdmin()
                            ? AdminScreens.sectionScreen(
                                MainActivity.this, section, chat)
                            : PublicScreens.sectionScreen(
                                MainActivity.this, section, chat);
                    }
                });
            }
        }, 400);
    }

    /** Dashboard hook (name kept for existing call sites). */
    void openPendingAdminSectionLater() {
        openPendingSectionLater();
    }

    private void start() {
        scrollView = new ScrollView(this);
        scrollView.setFillViewport(true);
        scrollView.setSoundEffectsEnabled(true);
        // No splash screen build: first real screen is built in
        // the same frame below (double build felt like loading).
        String appName = ApiClient.isAdmin() ? "BCW Admin" : "BCW Tools Pro";
        Ui.Screen splash = new Ui.Screen(this, appName);
        current = new Entry(null, splash);
        if (pendingDocUri != null) {
            // Opened from Files/Share: go straight to the document,
            // no update prompt or login gate in the way.
            bootContinued = true;
            Uri uri = pendingDocUri;
            pendingDocUri = null;
            DocReader.open(this, uri);
            return;
        }
        // Instant start (owner complaint 2026-12-18): Home/login
        // appears immediately from what is already on the phone;
        // the update check runs quietly behind it. A mandatory
        // update still takes over the moment it is found (forced
        // update rule unchanged); offline/slow never hangs start.
        new Thread(new Runnable() {
            public void run() {
                OtaUpdater.checkBeforeLoad(MainActivity.this);
                final JSONObject update =
                    SelfUpdater.checkForUpdate(MainActivity.this);
                if (update != null) {
                    runOnUiThread(new Runnable() {
                        public void run() {
                            if (!isFinishing()) showUpdateScreen(update);
                        }
                    });
                }
            }
        }, "bcw-update-check").start();
        continueBoot();
    }

    /** After update check (and location ask): the real first screen.
     *  Public app first passes the VPN gate (VpnCheck), then the
     *  mandatory storage gate (StorageGate) before location ask /
     *  log in / home; the Admin app is exempt from both, and a
     *  Document Reader intent never reaches here (a document opened
     *  from Files/Share still opens straight away; the storage
     *  gate then applies on the next normal app open). */
    void continueBoot() {
        if (bootContinued) return;
        if (!ApiClient.isAdmin()) {
            VpnCheck.gate(this, new Runnable() {
                public void run() {
                    StorageGate.gate(MainActivity.this, new Runnable() {
                        public void run() { continueBootAfterVpn(); }
                    });
                }
            });
            return;
        }
        continueBootAfterVpn();
    }

    /** Presence follows the app being in front or left
     *  (WhatsApp-style, owner order 2026-12-22): onStart /
     *  onStop only, so a dialog over the app does not
     *  flicker the person offline. */
    @Override
    protected void onStart() {
        super.onStart();
        Presence.onAppForeground(this);
    }
    @Override
    protected void onStop() {
        Presence.onAppBackground(this);
        super.onStop();
    }
    @Override
    protected void onResume() {
        super.onResume();
        foreground = true;
        // Returning from Settings / a permission dialog: if storage
        // was just allowed, the blocking gate lets boot proceed.
        if (!ApiClient.isAdmin()) StorageGate.onActivityResume(this);
    }
    @Override
    protected void onPause() {
        foreground = false;
        super.onPause();
    }
    /** Location ask answered: VPN + storage gates already passed
     *  before the ask, so go straight to the first screen.
     *  Re-running continueBoot() re-entered those gates, where a
     *  dropped/overwritten proceed left the location screen
     *  stuck until the app was closed from Recents (owner
     *  2026-12-20). */
    void continueBootAfterLocation() {
        continueBootAfterVpn();
    }
    private void continueBootAfterVpn() {
        if (bootContinued) return;
        if (!ApiClient.isAdmin()
                && !ApiClient.prefBool(this, "bcw_location_asked")) {
            navReset(new Ui.Factory() {
                public Ui.Screen create() {
                    return PublicScreens.locationAsk(MainActivity.this);
                }
            });
            return;
        }
        bootContinued = true;
        navReset(new Ui.Factory() {
            public Ui.Screen create() {
                return ApiClient.isAdmin()
                    ? AdminScreens.boot(MainActivity.this)
                    : PublicScreens.boot(MainActivity.this);
            }
        });
        if (!ApiClient.isAdmin() && !visitWaitingForLocation) recordVisitOnce();
        maybeAskNotifications();
    }

    private boolean notificationAsked;
    /** Ask POST_NOTIFICATIONS automatically on open (both apps:
     *  Admin alerts, public update notifications). System dialog
     *  once per launch if not granted; dashboard/Permission Centre
     *  buttons remain as fallback. Android <13 needs no ask. */
    void maybeAskNotifications() {
        if (updateGate) return;
        if (notificationAsked) return;
        notificationAsked = true;
        if (android.os.Build.VERSION.SDK_INT < 33) return;
        if (hasPermission("android.permission.POST_NOTIFICATIONS")) return;
        handler.postDelayed(new Runnable() {
            public void run() {
                if (isFinishing()) return;
                requestNativePermission(
                    "android.permission.POST_NOTIFICATIONS",
                    new Runnable() {
                        public void run() {
                            if (ApiClient.isAdmin()) AdminNotify.schedule(MainActivity.this);
                            else UpdateNotify.schedule(MainActivity.this);
                        }
                    });
            }
        }, 800);
    }

    /** One visit record per launch (public app only; never blocks). */
    void recordVisitOnce() {
        if (visitRecorded || ApiClient.isAdmin()) return;
        visitRecorded = true;
        visitWaitingForLocation = false;
        JSONObject payload = ApiClient.withDevice(this, new JSONObject());
        ApiClient.post(this, "/api/visits", payload, new ApiClient.Callback() {
            public void onOk(JSONObject data) {}
            public void onError(ApiClient.ApiException e) { /* never blocks */ }
        });
    }
    void locationFetchStarted() {
        visitWaitingForLocation = true;
        handler.postDelayed(new Runnable() {
            public void run() { if (visitWaitingForLocation) recordVisitOnce(); }
        }, 13000);
    }
    void locationSettled(String city) {
        if (visitWaitingForLocation) recordVisitOnce();
        announceCurrent(city == null || city.isEmpty()
            ? "Location shared. Thank you."
            : "Location shared. Thank you. Your city: " + city + ".");
    }

    // ---------- self-update screen ----------
    private void showUpdateScreen(final JSONObject update) {
        if (updateGate && isCurrent(updateScreen)) return;
        pendingUpdate = update;
        String versionName = ApiClient.s(update, "versionName");
        if (versionName.isEmpty()) versionName = "new version";
        final Ui.Screen screen = new Ui.Screen(this,
            "Update required, version " + versionName);
        updateScreen = screen;
        screen.line("This update is required. Please update now to "
            + "keep using the app. Without internet the app still "
            + "opens and offline tools work. "
            + "\u06cc\u06c1 \u0627\u067e\u0688\u06cc\u0679 "
            + "\u0644\u0627\u0632\u0645\u06cc \u06c1\u06d2\u06d4 "
            + "\u0627\u06cc\u067e \u0627\u0633\u062a\u0639\u0645\u0627\u0644 "
            + "\u06a9\u0631\u0646\u06d2 \u06a9\u06d2 \u0644\u06cc\u06d2 "
            + "\u0627\u0628\u06be\u06cc \u0627\u067e\u0688\u06cc\u0679 "
            + "\u06a9\u0631\u06cc\u06ba\u06d4 \u0627\u0646\u0679\u0631\u0646\u06cc\u0679 "
            + "\u0646\u06c1 \u06c1\u0648 \u062a\u0648 \u0627\u06cc\u067e "
            + "\u067e\u06be\u0631 \u0628\u06be\u06cc \u06a9\u06be\u0644\u06d2 "
            + "\u06af\u06cc \u0627\u0648\u0631 \u0622\u0641 \u0644\u0627\u0626\u0646 "
            + "\u0679\u0648\u0644\u0632 \u0686\u0644\u06cc\u06ba \u06af\u06d2\u06d4");
        // Pending only: every change this installed build has not seen
        // yet, up to the update being offered, so a user who skipped
        // 2-3 updates sees them all together here, once each — never
        // the whole history (Account What's new keeps the full list).
        // Per-app versionCodes are resolved inside Changelog, so an
        // Admin install is not read with public version numbers.
        final org.json.JSONArray since = Changelog.pendingEntries(this,
            ApiClient.arr(update, "changesSince"),
            update.optLong("versionCode", 0));
        if (since.length() == 0) {
            // No pending list (older data): the offered update's own
            // notes, English + Urdu, as one swipe stop. When the
            // pending list exists it already contains this update's
            // entry, so showing the notes too would repeat it.
            String notes = ApiClient.s(update, "releaseNotes");
            String notesUr = ApiClient.s(update, "releaseNotesUr");
            if (!notes.isEmpty()) {
                screen.line(notesUr.isEmpty() ? notes
                    : notes + " " + notesUr);
            }
        }
        if (since.length() > 0) {
            screen.subheading("Changes for you in this update");
            screen.hint("All changes since your version "
                + ApiClient.installedVersionName(this)
                + ", newest first. آپ کے ورژن کے بعد کی ساری تبدیلیاں۔");
            for (int i = 0; i < since.length(); i++) {
                org.json.JSONObject e = since.optJSONObject(i);
                if (e != null) screen.line(Changelog.entryLine(e));
            }
        }
        long size = update.optLong("size", 0);
        if (size > 0) {
            screen.hint("Download size: about "
                + Math.max(1, Math.round(size / 1024.0 / 1024.0)) + " MB.");
        }
        screen.hint("You have version "
            + ApiClient.installedVersionName(this) + " now.");
        screen.hint("Your login and data stay saved. Android will "
            + "ask you to tap Install to finish. "
            + "\u0622\u067e \u06a9\u0627 \u0644\u0627\u06af \u0627\u0646 \u0627\u0648\u0631 \u0688\u06cc\u0679\u0627 \u0645\u062d\u0641\u0648\u0638 \u0631\u06c1\u06d2 \u06af\u0627\u06d4 \u0645\u06a9\u0645\u0644 \u06a9\u0631\u0646\u06d2 \u06a9\u06d2 \u0644\u06cc\u06d2 Android \u0622\u067e \u0633\u06d2 Install \u067e\u0631 \u0679\u06cc\u067e \u06a9\u0631\u0646\u06d2 \u06a9\u0648 \u06a9\u06c1\u06d2 \u06af\u0627\u06d4");
        screen.placeStatus();
        updateProgress = screen.progressLine("Update download progress");
        updateProgress.setVisible(false);
        final Button[] updateBtn = new Button[1];
        updateBtn[0] = screen.button("Update now", new Ui.Action() {
            public void run() { startUpdate(screen, updateBtn[0]); }
        });
        if (since.length() > 0) {
            screen.button(Changelog.PENDING_BUTTON_LABEL, new Ui.Action() {
                public void run() {
                    allowUpdateChildNav = true;
                    Changelog.openPending(MainActivity.this, since);
                }
            });
        }
        screen.button("Check connection and try again", new Ui.Action() {
            public void run() { startUpdate(screen, updateBtn[0]); }
        });
        // Forced update: Back does not bypass while online. Offline
        // never reaches this screen (check fails, app opens normally);
        // Document Reader file intents are exempt in start().
        screen.onBack = new Runnable() {
            public void run() {
                screen.err("This update is required. Please tap "
                    + "Update now to keep using the app. "
                    + "\u06cc\u06c1 \u0627\u067e\u0688\u06cc\u0679 \u0644\u0627\u0632\u0645\u06cc \u06c1\u06d2\u06d4 \u0627\u06cc\u067e \u0627\u0633\u062a\u0639\u0645\u0627\u0644 \u06a9\u0631\u0646\u06d2 \u06a9\u06d2 \u0644\u06cc\u06d2 Update now \u067e\u0631 \u0679\u06cc\u067e \u06a9\u0631\u06cc\u06ba\u06d4");
            }
        };
        // Display first, then raise the gate (same UI thread,
        // nothing can interleave). Lowering it for this one call
        // also lets a repeat check restore the update screen if
        // some other screen is somehow in front; every later
        // navigation is blocked while the gate is up, so late
        // boot/Home/VPN/storage screens cannot replace it.
        updateGate = false;
        navResetScreen(screen);
        updateGate = true;
    }
    private boolean installSettingsShown;
    private Ui.ProgressLine updateProgress;
    private void startUpdate(final Ui.Screen screen, final Button updateBtn) {
        if (!SelfUpdater.canInstall(this)) {
            screen.err("Android needs your permission first: allow "
                + "this app to install updates. Tap Open Settings, "
                + "turn on Allow from this source, then come back "
                + "and tap Update now again. "
                + "\u067e\u06c1\u0644\u06d2 Android \u06a9\u06cc \u0627\u062c\u0627\u0632\u062a \u0686\u0627\u06c1\u06cc\u06d2: \u0627\u0633 \u0627\u06cc\u067e \u06a9\u0648 \u0627\u067e\u0688\u06cc\u0679 \u0627\u0646\u0633\u0679\u0627\u0644 \u06a9\u0631\u0646\u06d2 \u06a9\u06cc \u0627\u062c\u0627\u0632\u062a \u062f\u06cc\u06ba\u06d4 Open Settings \u067e\u0631 \u0679\u06cc\u067e \u06a9\u0631\u06cc\u06ba\u060c Allow from this source \u0622\u0646 \u06a9\u0631\u06cc\u06ba\u060c \u067e\u06be\u0631 \u0648\u0627\u067e\u0633 \u0622 \u06a9\u0631 \u062f\u0648\u0628\u0627\u0631\u06c1 Update now \u067e\u0631 \u0679\u06cc\u067e \u06a9\u0631\u06cc\u06ba\u06d4");
            if (!installSettingsShown) {
                installSettingsShown = true;
                screen.button("Open Settings to allow installs", new Ui.Action() {
                    public void run() {
                        SelfUpdater.openInstallSettings(MainActivity.this);
                    }
                });
            }
            return;
        }
        updateBtn.setEnabled(false);
        screen.info("Downloading update, please wait");
        if (updateProgress != null) {
            updateProgress.setVisible(true);
            updateProgress.setPercent(0);
        }
        SelfUpdater.downloadAndInstall(this, pendingUpdate,
            new SelfUpdater.Listener() {
                public void onStatus(String message) { screen.info(message); }
                public void onProgress(int percent) {
                    if (updateProgress != null) {
                        updateProgress.setPercent(percent);
                    }
                }
                public void onError(String message) {
                    updateBtn.setEnabled(true);
                    screen.err(message + " Check your internet "
                        + "connection, then tap Update now or Check "
                        + "connection and try again. "
                        + "\u0627\u067e\u0646\u0627 \u0627\u0646\u0679\u0631\u0646\u06cc\u0679 \u0686\u06cc\u06a9 \u06a9\u0631\u06cc\u06ba\u060c \u067e\u06be\u0631 Update now \u067e\u0631 \u0679\u06cc\u067e \u06a9\u0631\u06cc\u06ba\u06d4");
                }
            });
    }
    private void handleInstallIntent(Intent intent) {
        final Ui.Screen screen = updateScreen;
        SelfUpdater.handleInstallResult(this, intent, new SelfUpdater.Listener() {
            public void onStatus(String message) {
                if (screen != null && isCurrent(screen)) screen.info(message);
                else announceCurrent(message);
            }
            public void onError(String message) {
                if (screen != null && isCurrent(screen)) screen.err(message);
                else announceCurrent(message);
            }
        });
    }

    // ---------- navigation implementation ----------
    boolean isCurrent(Ui.Screen screen) {
        return current != null && current.screen == screen;
    }
    void announceCurrent(final String message) {
        handler.postDelayed(new Runnable() {
            public void run() {
                if (current != null && current.screen != null) {
                    current.screen.announce(message);
                }
            }
        }, 350);
    }
    private void hideCurrent() {
        if (current != null && current.screen != null
                && current.screen.onHide != null) {
            try { current.screen.onHide.run(); } catch (Exception ignored) {}
        }
    }
    void navShow(Ui.Factory factory) {
        // From the update screen only the changelog may open.
        if (updateGate && !allowUpdateChildNav) return;
        allowUpdateChildNav = false;
        hideCurrent();
        if (current != null) stack.add(current);
        current = new Entry(factory, factory.create());
        display(current.screen);
    }
    void navReset(Ui.Factory factory) {
        if (navBlockedByUpdate()) return;
        hideCurrent();
        stack.clear();
        current = new Entry(factory, factory.create());
        display(current.screen);
    }
    void navResetScreen(Ui.Screen screen) {
        if (navBlockedByUpdate()) return;
        hideCurrent();
        stack.clear();
        current = new Entry(null, screen);
        display(screen);
    }
    void navShowScreen(Ui.Screen screen) {
        if (updateGate && !allowUpdateChildNav) return;
        allowUpdateChildNav = false;
        hideCurrent();
        if (current != null) stack.add(current);
        current = new Entry(null, screen);
        display(screen);
    }
    /** Back from Document Reader: if it was opened from Files/Share
     *  there is no home screen under it, so boot normally. */
    void docBack() {
        if (stack.isEmpty() || stack.get(stack.size() - 1).factory == null) {
            bootContinued = false;
            continueBoot();
        } else {
            navBack();
        }
    }
    /** Document Reader file picker (supported document types only). */
    void pickDocument() {
        try {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("*/*");
            intent.putExtra(Intent.EXTRA_MIME_TYPES, DocReader.MIME_TYPES);
            startActivityForResult(intent, REQ_DOC);
        } catch (Exception e) {
            announceCurrent("No file picker found on this phone.");
        }
    }
    /**
     * Pop the current screen (e.g. the language selector) and
     * re-render the screen underneath it from factory, in one
     * display: the stale underneath screen is never shown again.
     * The stack below that screen is unchanged.
     */
    void popAndReplace(Ui.Factory factory) {
        if (navBlockedByUpdate()) return;
        hideCurrent();
        if (!stack.isEmpty()) stack.remove(stack.size() - 1);
        current = new Entry(factory, factory.create());
        display(current.screen);
    }
    /** Swap the current screen in place (loaded data), stack unchanged. */
    void replaceCurrent(Ui.Screen screen) {
        if (navBlockedByUpdate()) return;
        hideCurrent();
        if (current == null) current = new Entry(null, screen);
        else current.screen = screen;
        display(screen);
    }
    /** Pop one screen without running its onBack (File Manager
     *  folder Back manages its own folder stack, then pops). */
    void navPop() {
        if (navBlockedByUpdate()) return;
        if (webOpen) { closeWeb(); return; }
        if (stack.isEmpty()) { finish(); return; }
        hideCurrent();
        current = stack.remove(stack.size() - 1);
        display(current.screen);
        if (current.screen.onResume != null) {
            try { current.screen.onResume.run(); } catch (Exception ignored) {}
        }
    }
    void navBack() {
        if (updateGate && !isCurrent(updateScreen)
                && (stack.isEmpty()
                    || stack.get(stack.size() - 1).screen
                        != updateScreen)) {
            // Should never happen now; if some other screen is
            // showing under the gate, restore the update screen
            // instead of leaving Back dead on that screen.
            if (updateScreen != null) {
                stack.clear();
                current = new Entry(null, updateScreen);
                display(updateScreen);
            }
            return;
        }
        if (webOpen) { closeWeb(); return; }
        if (current != null && current.screen != null
                && current.screen.onBack != null) {
            current.screen.onBack.run();
            return;
        }
        if (stack.isEmpty()) { finish(); return; }
        hideCurrent();
        current = stack.remove(stack.size() - 1);
        display(current.screen);
        if (current.screen.onResume != null) {
            try { current.screen.onResume.run(); } catch (Exception ignored) {}
        }
    }
    /** Chat: show the latest message just above the edit box. */
    public void scrollToBottom() {
        scrollView.post(new Runnable() {
            public void run() {
                scrollView.fullScroll(View.FOCUS_DOWN);
            }
        });
    }
    private void display(Ui.Screen screen) {
        webOpen = false;
        if (screen.root.getParent() != null) {
            ((ViewGroup) screen.root.getParent()).removeView(screen.root);
        }
        scrollView.removeAllViews();
        scrollView.addView(screen.root, new ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT));
        screen.root.setBackgroundColor(Ui.bgColor(this));
        scrollView.setBackgroundColor(Ui.bgColor(this));
        if (screen.topBackButton != null) {
            screen.topBackButton.setVisibility(stack.isEmpty()
                ? View.GONE : View.VISIBLE);
        }
        Ui.applyTheme(screen.root);
        if (true) { // fixed header on every screen (owner 2026-12-21)
            // Chat layout (owner 2026-12-21, phone-test fix):
            // FIXED header (Back top-left, heading, online
            // count, More options top-right) / messages scroll
            // in the middle / FIXED bottom bar (edit box +
            // controls) just above the phone navigation
            // buttons. The header used to live inside the
            // scrolling root, so Back/More/online scrolled away
            // with the messages.
            if (screen.bottomBar != null && screen.bottomBar.getParent() != null) {
                ((ViewGroup) screen.bottomBar.getParent())
                    .removeView(screen.bottomBar);
            }
            if (screen.bottomBar != null) screen.bottomBar.setVisibility(View.VISIBLE);
            android.widget.LinearLayout header =
                screen.fixedHeader();
            if (header.getParent() != null) {
                ((ViewGroup) header.getParent())
                    .removeView(header);
            }
            android.widget.LinearLayout wrap =
                new android.widget.LinearLayout(this);
            wrap.setOrientation(
                android.widget.LinearLayout.VERTICAL);
            wrap.setBackgroundColor(Ui.bgColor(this));
            wrap.addView(header,
                new android.widget.LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            // The ScrollView is reused for every screen and is
            // still a child of the previous screen's wrap.
            // Android refuses to add a child that already has a
            // parent, so display() threw here and the new
            // screen's messages appeared under the previous
            // screen's header with no Back/More/edit box
            // (owner screenshot 2026-12-21, v2.9.4). Detach first.
            if (scrollView.getParent() != null) {
                ((ViewGroup) scrollView.getParent())
                    .removeView(scrollView);
            }
            if (screen.fixedTop != null) {
                if (screen.fixedTop.getParent() != null) {
                    ((ViewGroup) screen.fixedTop.getParent())
                        .removeView(screen.fixedTop);
                }
                wrap.addView(screen.fixedTop,
                    new android.widget.LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));
                Ui.applyTheme(screen.fixedTop);
            }
            wrap.addView(scrollView,
                new android.widget.LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            if (screen.bottomBar != null) {
                wrap.addView(screen.bottomBar,
                    new android.widget.LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            Ui.applyTheme(header);
            if (screen.bottomBar != null) Ui.applyTheme(screen.bottomBar);
            setContentView(wrap);
        } else {
            screen.restoreHeaderToRoot();
            Ui.applyTheme(screen.root);
            setContentView(scrollView);
        }
        scrollView.scrollTo(0, 0);
        screen.headingView.requestFocus();
        screen.headingView.performAccessibilityAction(
            AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null);
    }

    @Override
    public void onBackPressed() {
        if (webOpen) {
            if (webView != null && webView.canGoBack()) webView.goBack();
            else closeWeb();
            return;
        }
        navBack();
    }

    // ---------- WebView tools / full admin fallback ----------
    void openWebTools() { openWebTool(null); }
    /** Open one not-yet-native tool directly (Audio / Video
     *  editors) in the bundle, seamless: the web router reads
     *  the #tool=<id> hash and opens that tool, Back returns here. */
    void openWebTool(String toolId) {
        openWeb("Opened. Use Back to return to the tools list.", toolId);
    }
    /** Request a runtime permission for a native tool, then run the
     *  action either way (the tool checks the grant and explains). */
    void requestNativePermission(String permission, Runnable after) {
        if (checkSelfPermission(permission)
                == PackageManager.PERMISSION_GRANTED) {
            if (after != null) after.run();
            return;
        }
        pendingPermAction = after;
        try {
            requestPermissions(new String[]{permission}, REQ_NATIVE_PERM);
        } catch (Exception e) {
            pendingPermAction = null;
            if (after != null) after.run();
        }
    }
    boolean hasPermission(String permission) {
        return checkSelfPermission(permission)
            == PackageManager.PERMISSION_GRANTED;
    }
    /** System file picker for native tools (open text file etc.). */
    void pickFile(String[] mimeTypes, UriCallback cb) {
        pendingPick = cb;
        try {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("*/*");
            if (mimeTypes != null && mimeTypes.length > 0) {
                intent.putExtra(Intent.EXTRA_MIME_TYPES, mimeTypes);
            }
            startActivityForResult(intent, REQ_PICK);
        } catch (Exception e) {
            pendingPick = null;
            announceCurrent("No file picker found on this phone.");
        }
    }
    /** Android's own contact picker (Attach > Contact): only the
     *  one contact the member personally chooses is returned; no
     *  contacts permission and no address-book reading. */
    void pickContact(UriCallback cb) {
        pendingPick = cb;
        try {
            Intent intent = new Intent(Intent.ACTION_PICK,
                android.provider.ContactsContract.CommonDataKinds
                    .Phone.CONTENT_URI);
            startActivityForResult(intent, REQ_PICK);
        } catch (Exception e) {
            pendingPick = null;
            announceCurrent("No contacts app found on this phone.");
        }
    }
    /** SAF folder picker for the native File Manager. initialUri
     *  (quick locations) is honoured on Android 8+; the user still
     *  confirms the folder in Android's own picker. Result goes to
     *  FileManager.handleTreeResult. */
    void pickFolderTree(Uri initialUri) {
        try {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
            if (initialUri != null
                    && android.os.Build.VERSION.SDK_INT >= 26) {
                intent.putExtra(
                    android.provider.DocumentsContract.EXTRA_INITIAL_URI,
                    initialUri);
            }
            startActivityForResult(intent, REQ_TREE);
        } catch (Exception e) {
            announceCurrent("No folder picker found on this phone.");
        }
    }
    void openWebAdmin() {
        openWeb("Full admin opened. Use Back to return.");
    }
    private void openWeb(String readyMessage) { openWeb(readyMessage, null); }
    private void openWeb(String readyMessage, String toolId) {
        try {
            ensureWebView();
            webOpen = true;
            webTokenInjected = false;
            webReadyMessage = readyMessage;
            announceCurrent("Opening, please wait");
            setContentView(webView);
            webView.loadUrl("https://" + HOST + "/index.html"
                + (toolId == null ? "" : "#tool=" + toolId));
        } catch (Throwable t) {
            Log.e(TAG, "web open failed", t);
            announceCurrent("The tools screen could not open. Please try again.");
            if (current != null) display(current.screen);
        }
    }
    private void closeWeb() {
        webOpen = false;
        if (current != null) {
            display(current.screen);
            if (current.screen.onResume != null) {
                try { current.screen.onResume.run(); } catch (Exception ignored) {}
            }
        }
    }
    /** Inject the native token into WebView localStorage, then reload once
     *  so the web bundle boots logged in (tools / full admin). */
    private void injectTokenAndReload() {
        String token = ApiClient.token(this);
        StringBuilder js = new StringBuilder("(function(){try{");
        if (ApiClient.isAdmin()) {
            js.append("localStorage.setItem('bcw_admin_token',")
                .append(jsString(token)).append(");");
            js.append("localStorage.setItem('bcw_admin_role',")
                .append(jsString(ApiClient.pref(this, "bcw_admin_role"))).append(");");
            js.append("localStorage.setItem('bcw_admin_email',")
                .append(jsString(ApiClient.pref(this, "bcw_admin_email"))).append(");");
            String perms = ApiClient.pref(this, "bcw_admin_permissions");
            if (!perms.isEmpty()) {
                js.append("localStorage.setItem('bcw_admin_permissions',")
                    .append(jsString(perms)).append(");");
            }
        } else {
            js.append("localStorage.setItem('bcw_user_token',")
                .append(jsString(token)).append(");");
        }
        js.append("}catch(e){}})()");
        // Reload only after the token write has run, so the web bundle
        // boots logged in on the first visible load.
        webView.evaluateJavascript(js.toString(),
            new ValueCallback<String>() {
                public void onReceiveValue(String value) {
                    if (webOpen) webView.reload();
                }
            });
    }
    private static String jsString(String value) {
        if (value == null) value = "";
        return "'" + value.replace("\\", "\\\\").replace("'", "\\'")
            .replace("\n", "\\n").replace("\r", "\\r") + "'";
    }

    private void ensureWebView() {
        if (webView != null) return;
        webView = new WebView(this);
        webView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        webView.setFocusable(true);
        webView.setFocusableInTouchMode(true);
        webView.setSoundEffectsEnabled(true);
        webView.setLayoutParams(new ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setGeolocationEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setSupportZoom(false);
        webView.setWebViewClient(new ShellClient());
        webView.setWebChromeClient(new ShellChrome());
        webView.addJavascriptInterface(new NativeBridge(), "BCWNative");
        webView.setDownloadListener(new android.webkit.DownloadListener() {
            public void onDownloadStart(String url, String ua, String cd,
                                        String mime, long len) {
                openExternal(url);
            }
        });
    }

    private void showError(Throwable t) {
        try {
            StringWriter sw = new StringWriter();
            t.printStackTrace(new PrintWriter(sw));
            TextView tv = new TextView(this);
            tv.setText("BCW app could not start. Please screenshot this message "
                + "and send it.\n\n" + sw);
            tv.setTextColor(Color.BLACK);
            tv.setTextSize(16);
            tv.setPadding(40, 40, 40, 40);
            tv.setFocusable(true);
            tv.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
            ScrollView scroll = new ScrollView(this);
            scroll.addView(tv);
            setContentView(scroll);
        } catch (Throwable ignored) {
            // Last resort: nothing else we can do.
        }
    }

    private void openExternal(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception e) {
            Log.w(TAG, "no app for " + url, e);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_DOC) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                try {
                    getContentResolver().takePersistableUriPermission(
                        data.getData(), Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } catch (Exception ignored) {}
                DocReader.open(this, data.getData());
            }
            return;
        }
        if (requestCode == REQ_TREE) {
            FileManager.handleTreeResult(this, resultCode, data);
            return;
        }
        if (requestCode == REQ_PICK) {
            UriCallback cb = pendingPick;
            pendingPick = null;
            if (cb != null) {
                Uri uri = (resultCode == RESULT_OK && data != null)
                    ? data.getData() : null;
                if (uri != null) {
                    try {
                        getContentResolver().takePersistableUriPermission(
                            uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    } catch (Exception ignored) {}
                }
                cb.run(uri);
            }
            return;
        }
        if (requestCode == REQ_FILE && fileCallback != null) {
            Uri[] result = null;
            if (resultCode == RESULT_OK && data != null) {
                if (data.getClipData() != null) {
                    int n = data.getClipData().getItemCount();
                    result = new Uri[n];
                    for (int i = 0; i < n; i++) {
                        result[i] = data.getClipData().getItemAt(i).getUri();
                    }
                } else if (data.getData() != null) {
                    result = new Uri[]{data.getData()};
                }
            }
            fileCallback.onReceiveValue(result);
            fileCallback = null;
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_LOCATION) {
            boolean granted = checkSelfPermission(
                    "android.permission.ACCESS_FINE_LOCATION")
                    == PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(
                    "android.permission.ACCESS_COARSE_LOCATION")
                    == PackageManager.PERMISSION_GRANTED;
            PublicScreens.onLocationPermission(this, granted);
            return;
        }
        if (requestCode == REQ_STORAGE) {
            StorageGate.onPermissionResult(this);
            return;
        }
        if (requestCode == REQ_NATIVE_PERM) {
            Runnable after = pendingPermAction;
            pendingPermAction = null;
            if (after != null) after.run();
            return;
        }
        if (requestCode == REQ_PERM && pendingPermission != null) {
            boolean allGranted = grantResults.length > 0;
            for (int r : grantResults) {
                if (r != PackageManager.PERMISSION_GRANTED) allGranted = false;
            }
            if (allGranted) pendingPermission.grant(pendingPermission.getResources());
            else pendingPermission.deny();
            pendingPermission = null;
        }
        if (requestCode == REQ_BRIDGE_PERM) bridgeLocationInFlight = false;
        if ((requestCode == REQ_GEO_PERM || requestCode == REQ_BRIDGE_PERM)
                && pendingGeoCallback != null) {
            boolean granted = checkSelfPermission(
                    "android.permission.ACCESS_FINE_LOCATION")
                    == PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(
                    "android.permission.ACCESS_COARSE_LOCATION")
                    == PackageManager.PERMISSION_GRANTED;
            pendingGeoCallback.invoke(pendingGeoOrigin, granted, false);
            pendingGeoCallback = null;
            pendingGeoOrigin = null;
        }
    }

    /** JS bridge: OTA tools can check/request pre-declared permissions. */
    public class NativeBridge {
        @JavascriptInterface
        public String checkPermission(String permission) {
            return checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
                ? "granted" : "denied";
        }

        @JavascriptInterface
        public void requestPermission(final String permission) {
            runOnUiThread(new Runnable() {
                public void run() {
                    if (permission.contains("LOCATION")) bridgeLocationInFlight = true;
                    requestPermissions(new String[]{permission}, REQ_BRIDGE_PERM);
                }
            });
        }

        /**
         * Report a tools (WebView) click to accessibility BEFORE the
         * page changes, so the screen reader plays its own click
         * sound. No sound of our own is played.
         */
        @JavascriptInterface
        public void reportClick() {
            runOnUiThread(new Runnable() {
                public void run() {
                    if (webView != null) {
                        webView.sendAccessibilityEvent(
                            android.view.accessibility.AccessibilityEvent
                                .TYPE_VIEW_CLICKED);
                    }
                }
            });
        }

        @JavascriptInterface
        public String shellInfo() {
            return "{\"shell\":\"native\",\"versionCode\":"
                + ApiClient.VERSION_CODE + "}";
        }
    }

    private class ShellClient extends WebViewClient {
        @Override
        public boolean shouldOverrideUrlLoading(WebView view,
                                                WebResourceRequest request) {
            Uri url = request.getUrl();
            String scheme = url.getScheme();
            if ("https".equals(scheme) && HOST.equals(url.getHost())) return false;
            if ("data".equals(scheme) || "blob".equals(scheme)
                    || "about".equals(scheme)) return false;
            openExternal(url.toString());
            return true;
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            if (!webOpen) return;
            // Report every clickable thing's click to accessibility
            // in the capture phase, before the page reacts, so the
            // screen reader plays its own click sound. Focus /
            // identification sounds are untouched.
            view.evaluateJavascript(
                "(function(){if(window.__bcwReportClick)return;"
                + "window.__bcwReportClick=1;"
                + "document.addEventListener('click',function(e){"
                + "var t=e.target;"
                + "while(t&&t!==document.body){"
                + "var tag=(t.tagName||'').toLowerCase();"
                + "if(tag==='button'||tag==='a'||tag==='input'||tag==='select'"
                + "||tag==='label'||tag==='summary'"
                + "||t.getAttribute&&t.getAttribute('role')==='button'"
                + "||t.onclick){"
                + "try{BCWNative.reportClick()}catch(x){}return;}"
                + "t=t.parentElement;}},true);})()",
                null);
            if (!webTokenInjected && !ApiClient.token(MainActivity.this).isEmpty()) {
                webTokenInjected = true;
                injectTokenAndReload();
            } else if (!webReadyMessage.isEmpty()) {
                view.announceForAccessibility(webReadyMessage);
                webReadyMessage = "";
            }
        }

        @Override
        public WebResourceResponse shouldInterceptRequest(WebView view,
                                                           WebResourceRequest request) {
            Uri url = request.getUrl();
            if (!HOST.equals(url.getHost())) return null;
            String path = url.getPath();
            if (path == null || path.equals("/")) path = "/index.html";
            String rel = path.substring(1);
            if (rel.contains("..")) return notFound();
            try {
                File ota = OtaUpdater.activeBundleDir(MainActivity.this);
                if (ota != null) {
                    File f = new File(ota, rel);
                    if (f.isFile()) {
                        return new WebResourceResponse(mime(rel), "utf-8",
                            new FileInputStream(f));
                    }
                    return notFound();
                }
                InputStream in = getAssets().open("public/" + rel);
                return new WebResourceResponse(mime(rel), "utf-8", in);
            } catch (Exception e) {
                Log.w(TAG, "asset missing: " + rel);
                return notFound();
            }
        }

        private WebResourceResponse notFound() {
            return new WebResourceResponse("text/plain", "utf-8", 404, "Not Found",
                null, new ByteArrayInputStream(new byte[0]));
        }

        @Override
        public void onReceivedError(WebView view, WebResourceRequest request,
                                    WebResourceError error) {
            if (request.isForMainFrame()) {
                Log.e(TAG, "main frame error: " + error.getDescription());
            }
        }
    }

    private static String mime(String path) {
        String p = path.toLowerCase();
        if (p.endsWith(".html")) return "text/html";
        if (p.endsWith(".js") || p.endsWith(".mjs")) return "text/javascript";
        if (p.endsWith(".css")) return "text/css";
        if (p.endsWith(".json")) return "application/json";
        if (p.endsWith(".png")) return "image/png";
        if (p.endsWith(".jpg") || p.endsWith(".jpeg")) return "image/jpeg";
        if (p.endsWith(".svg")) return "image/svg+xml";
        if (p.endsWith(".mp3")) return "audio/mpeg";
        if (p.endsWith(".wav")) return "audio/wav";
        if (p.endsWith(".mp4")) return "video/mp4";
        if (p.endsWith(".woff2")) return "font/woff2";
        if (p.endsWith(".txt") || p.endsWith(".md")) return "text/plain";
        return "application/octet-stream";
    }

    private class ShellChrome extends WebChromeClient {
        @Override
        public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                         FileChooserParams params) {
            if (fileCallback != null) fileCallback.onReceiveValue(null);
            fileCallback = callback;
            try {
                Intent intent = params.createIntent();
                startActivityForResult(intent, REQ_FILE);
                return true;
            } catch (Exception e) {
                fileCallback = null;
                return false;
            }
        }

        @Override
        public void onGeolocationPermissionsShowPrompt(String origin,
                GeolocationPermissions.Callback callback) {
            boolean granted = checkSelfPermission(
                    "android.permission.ACCESS_FINE_LOCATION")
                    == PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(
                    "android.permission.ACCESS_COARSE_LOCATION")
                    == PackageManager.PERMISSION_GRANTED;
            if (granted) {
                callback.invoke(origin, true, false);
            } else {
                pendingGeoOrigin = origin;
                pendingGeoCallback = callback;
                if (!bridgeLocationInFlight) {
                    requestPermissions(new String[]{
                        "android.permission.ACCESS_FINE_LOCATION",
                        "android.permission.ACCESS_COARSE_LOCATION"}, REQ_GEO_PERM);
                }
            }
        }

        @Override
        public void onPermissionRequest(final PermissionRequest request) {
            List<String> needed = new ArrayList<String>();
            for (String res : request.getResources()) {
                if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(res)
                        && checkSelfPermission("android.permission.RECORD_AUDIO")
                           != PackageManager.PERMISSION_GRANTED) {
                    needed.add("android.permission.RECORD_AUDIO");
                }
                if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(res)
                        && checkSelfPermission("android.permission.CAMERA")
                           != PackageManager.PERMISSION_GRANTED) {
                    needed.add("android.permission.CAMERA");
                }
            }
            if (needed.isEmpty()) {
                request.grant(request.getResources());
            } else {
                pendingPermission = request;
                requestPermissions(needed.toArray(new String[0]), REQ_PERM);
            }
        }

        @Override
        public boolean onConsoleMessage(ConsoleMessage msg) {
            Log.d(TAG, "JS: " + msg.message());
            return true;
        }
    }
}
