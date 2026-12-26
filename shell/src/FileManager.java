package __PACKAGE__;

import android.app.RecoverableSecurityException;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.File;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * BCW File Manager, My Files style, fully offline for device
 * files. Home: categories Audio / Video / Images / Documents /
 * Downloads / APK files / All files, each with its count, plus
 * Recent files, Search files, Internal storage (and SD card when
 * the phone has one), a chosen-folder browser (Storage Access
 * Framework, kept from before) and account files when online.
 *
 * Lists come from MediaStore with a ContentObserver, so new
 * files appear by themselves; the last known list paints first
 * (cached-first) and a refresh that changes nothing does not
 * rebuild the list, so TalkBack focus never jumps. When the
 * list does change, focus is put back on the same file.
 *
 * One swipe per file: name, type, size, date, and duration for
 * audio/video. Tap opens the file in the right place directly:
 * audio/video in BCW Player, APK/XAPK/APKS/APKM in the
 * Package Installer, ZIP in Extract, documents in a chooser
 * (Document Reader / Notepad / Reader aloud) because there is
 * more than one right place, everything else with another app.
 * Long press: Open, Share, Send to Public Chat, Send to Admin
 * team, Rename, Delete, Details, Zip, Unzip where it applies.
 *
 * Parent wiring (documented callbacks, all optional):
 *   FileManager.setSendToPublicChatCallback(cb)
 *   FileManager.setSendToAdminTeamCallback(cb)
 *     cb.send(act, uri, name, mime) - parent sends the file as
 *     a chat attachment. Until wired, those two options say
 *     plainly that sending from File Manager is not connected
 *     yet; they never pretend to send.
 *   FileManager.setNotepadOpener(cb) / setReaderAloudOpener(cb)
 *     cb.open(act, uri, name) - parent opens the file text in
 *     Notepad / Reader aloud if it adds a preload API there.
 *     Until wired, the fallback opens the tool and copies the
 *     file text to the clipboard with a clear announcement, so
 *     the member pastes it in. Document Reader already has a
 *     direct API (DocReader.open) and needs no callback.
 *
 * Storage permission is asked where missing (the same media /
 * storage permissions StorageGate uses), with app-settings and
 * optional all-files-access routes beside it. Note for the
 * parent: the Admin manifest currently declares none of the
 * storage permissions, so in the Admin app these lists stay
 * empty until the parent adds READ_MEDIA_* / READ_EXTERNAL_
 * STORAGE (and optionally MANAGE_EXTERNAL_STORAGE) there.
 */
public final class FileManager {
    private FileManager() {}

    private static final String PREF_TREE = "bcw_fm_tree_uri";
    private static final String PREF_SORT = "bcw_fm_sort";
    private static final String PREF_COUNTS = "bcw_fm_counts";
    private static final int PAGE_SIZE = 300;
    private static final int QUERY_LIMIT = 2000;

    /** Parent-wired senders (Public Chat / Admin team). */
    public interface SendCallback {
        void send(MainActivity act, Uri uri, String name, String mime);
    }
    /** Parent-wired document openers (Notepad / Reader aloud). */
    public interface DocumentCallback {
        void open(MainActivity act, Uri uri, String name);
    }

    private static SendCallback sendToPublicChat;
    private static SendCallback sendToAdminTeam;
    private static DocumentCallback notepadOpener;
    private static DocumentCallback readerAloudOpener;

    public static void setSendToPublicChatCallback(SendCallback cb) {
        sendToPublicChat = cb;
    }
    public static void setSendToAdminTeamCallback(SendCallback cb) {
        sendToAdminTeam = cb;
    }
    public static void setNotepadOpener(DocumentCallback cb) {
        notepadOpener = cb;
    }
    public static void setReaderAloudOpener(DocumentCallback cb) {
        readerAloudOpener = cb;
    }

    static final class Item {
        long id = -1;
        Uri uri;
        String name = "";
        String mime = "";
        long size = -1;
        long modified = 0;
        long durationMs = 0;
        String path = "";
        boolean folder;
        // SAF tree entries only:
        Uri treeUri;
        String docId;
        String key() {
            if (id >= 0) return "id:" + id;
            if (path != null && !path.isEmpty()) return "path:" + path;
            return "uri:" + String.valueOf(uri);
        }
    }

    private interface Op { String run() throws Exception; }

    private static final String[][] CATEGORIES = {
        {"audio", "Audio"},
        {"video", "Video"},
        {"images", "Images"},
        {"documents", "Documents"},
        {"downloads", "Downloads"},
        {"apk", "APK files"},
        {"all", "All files"},
    };

    private static final String[][] QUICK = {
        {"Downloads", "primary:Download"},
        {"Documents", "primary:Documents"},
        {"Pictures", "primary:Pictures"},
        {"Music", "primary:Music"},
        {"Movies", "primary:Movies"},
    };

    // Cached-first lists and counts (memory + counts in prefs).
    private static final Map<String, List<Item>> listCache =
        new HashMap<String, List<Item>>();
    private static final Map<String, String> signatureCache =
        new HashMap<String, String>();

    // Multi-select (owner 2026-12-22): marked files/folders,
    // in marking order. Bottom controls appear while a
    // selection exists.
    private static final Map<String, Item> selected =
        new LinkedHashMap<String, Item>();
    private static Runnable selectionRerender;
    private static TextView selectionCountLine;

    public static void open(final MainActivity act) {
        pickCallback = null;
        act.navShow(new Ui.Factory() {
            public Ui.Screen create() { return home(act); }
        });
    }

    // ---- BCW File Manager picker (Jumbo, 2026-12-26) ----
    // Picking a file for the editor opens this File Manager
    // first, filtered to the wanted type only (audio pick
    // shows audio only, video only videos, picture only
    // pictures), with search, recent files and folders.
    // Tapping a file selects it for the editor. Browse phone
    // files keeps the system picker available.
    public interface PickCallback { void picked(Uri uri); }
    private static PickCallback pickCallback;
    private static String[] pickMimes = new String[0];

    public static void pick(final MainActivity act,
            final String title, final String[] mimes,
            final PickCallback cb) {
        pickMimes = mimes == null ? new String[0] : mimes;
        pickCallback = cb;
        act.navShow(new Ui.Factory() {
            public Ui.Screen create() {
                return pickerScreen(act, title);
            }
        });
    }

    private static boolean pickMatches(Item item) {
        if (item.folder) return true;
        for (String mime : pickMimes) {
            String prefix = mime.replace("/*", "/");
            if (item.mime.startsWith(prefix)) return true;
            if (prefix.equals("audio/")
                    && MediaPlayer.isAudioName(item.name)) {
                return true;
            }
            if (prefix.equals("video/")
                    && MediaPlayer.isVideoName(item.name)) {
                return true;
            }
            if (prefix.equals("image/")
                    && isImageName(item.name)) {
                return true;
            }
        }
        return pickMimes.length == 0;
    }

    private static Ui.Screen pickerScreen(
            final MainActivity act, final String title) {
        final Ui.Screen screen = new Ui.Screen(act, title);
        NativeTools.backButton(screen);
        screen.hint("Choose from BCW File Manager below: "
            + "recent files first, search by name, or open "
            + "Internal storage for folders. Only files of "
            + "the wanted type are shown. Tap a file to "
            + "select it for the editor.");
        screen.button("Browse phone files",
            android.R.drawable.ic_menu_search, new Ui.Action() {
                public void run() {
                    final PickCallback cb = pickCallback;
                    act.pickFile(pickMimes,
                        new MainActivity.UriCallback() {
                            public void run(Uri uri) {
                                if (uri == null || cb == null) {
                                    return;
                                }
                                pickCallback = null;
                                act.navBack();
                                cb.picked(uri);
                            }
                        });
                }
            });
        final File internal = internalRoot();
        if (internal != null && internal.canRead()) {
            screen.button("Internal storage folders",
                android.R.drawable.ic_menu_myplaces,
                new Ui.Action() {
                    public void run() {
                        openFolder(act, internal,
                            "Internal storage");
                    }
                });
        }
        final EditText search = screen.field(
            "Search in " + title, Ui.INPUT_TEXT,
            "Type part of a file name to narrow this list.");
        screen.placeStatus();
        final LinearLayout listBox = new LinearLayout(act);
        listBox.setOrientation(LinearLayout.VERTICAL);
        final TextView countLine = screen.line(
            "Recent files, loading, please wait");
        screen.add(listBox, 4);
        final List<Item> items = new ArrayList<Item>();
        final int[] shownLimit = {PAGE_SIZE};
        final Runnable render = new Runnable() {
            public void run() {
                String query = NativeTools.textOf(search).trim()
                    .toLowerCase(Locale.ENGLISH);
                List<Item> shown = new ArrayList<Item>();
                for (Item item : items) {
                    if (pickMatches(item) && (query.isEmpty()
                            || item.name.toLowerCase(
                                Locale.ENGLISH).contains(query))) {
                        shown.add(item);
                    }
                }
                renderItems(act, screen, listBox, shown,
                    shownLimit, countLine,
                    "Recent, " + title);
            }
        };
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a,
                    int b, int c) {}
            public void onTextChanged(CharSequence s, int a,
                    int b, int c) {}
            public void afterTextChanged(Editable s) {
                shownLimit[0] = PAGE_SIZE;
                render.run();
            }
        });
        new Thread(new Runnable() {
            public void run() {
                // Recent of the wanted type: category query
                // is newest first; mixed audio/video merges.
                List<Item> loaded = new ArrayList<Item>();
                boolean wantAudio = false, wantVideo = false,
                    wantImage = false;
                for (String mime : pickMimes) {
                    if (mime.startsWith("audio")) wantAudio = true;
                    if (mime.startsWith("video")) wantVideo = true;
                    if (mime.startsWith("image")) wantImage = true;
                }
                if (wantAudio) {
                    loaded.addAll(loadCategory(act, "audio"));
                }
                if (wantVideo) {
                    loaded.addAll(loadCategory(act, "video"));
                }
                if (wantImage) {
                    loaded.addAll(loadCategory(act, "images"));
                }
                if (loaded.isEmpty()) {
                    loaded.addAll(loadCategory(act, "recent"));
                }
                Collections.sort(loaded,
                    new Comparator<Item>() {
                        public int compare(Item a, Item b) {
                            return a.modified > b.modified
                                ? -1 : 1;
                        }
                    });
                final List<Item> done = loaded;
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        items.clear();
                        items.addAll(done);
                        render.run();
                    }
                });
            }
        }, "bcw-fm-picker").start();
        NativeTools.backButton(screen);
        return screen;
    }

    // ================= home =================
    private static Ui.Screen home(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "File Manager");
        NativeTools.backButton(screen);
        if (MediaPlayer.hasActive()) {
            screen.button("Now playing, "
                    + MediaPlayer.nowPlayingName()
                    + (MediaPlayer.isPlaying()
                        ? ", playing" : ", paused")
                    + ". Open BCW Player",
                android.R.drawable.ic_media_play, new Ui.Action() {
                    public void run() { MediaPlayer.openCurrent(act); }
                });
        }
        if (!hasStoragePermission(act)) {
            screen.line("Storage permission is not allowed yet, so "
                + "file lists may be empty. Allow it to see your "
                + "files.");
            screen.button("Allow storage permission",
                android.R.drawable.stat_notify_sdcard,
                new Ui.Action() {
                    public void run() {
                        requestStorage(act, new Runnable() {
                            public void run() {
                                act.replaceCurrent(home(act));
                                act.announceCurrent(
                                    hasStoragePermission(act)
                                        ? "Storage permission "
                                            + "allowed. Your files "
                                            + "are listed below."
                                        : "Storage permission is "
                                            + "still not allowed.");
                            }
                        });
                    }
                });
            screen.button("Open app settings for storage permission",
                android.R.drawable.ic_menu_preferences,
                new Ui.Action() {
                    public void run() {
                        try {
                            act.startActivity(new Intent(
                                Settings
                                    .ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.parse("package:"
                                    + act.getPackageName())));
                        } catch (Exception e) {
                            screen.err("App settings could not "
                                + "open on this phone.");
                        }
                    }
                });
        }
        screen.placeStatus();
        // Search top-right corner (owner rule 2026-12-23);
        // no More options on this screen, so Search takes
        // its place.
        Button searchTop = Ui.makeButton(act, "Search files", 0,
            new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return searchScreen(act);
                        }
                    });
                }
            });
        searchTop.setText("Search");
        searchTop.setContentDescription("Search files");
        screen.setHeaderRight(searchTop);
        screen.button("Recent files",
            android.R.drawable.ic_menu_recent_history,
            new Ui.Action() {
                public void run() { openCategory(act, "recent"); }
            });

        screen.button("Playlists",
            android.R.drawable.ic_menu_agenda, new Ui.Action() {
                public void run() { Playlists.openList(act); }
            });
        screen.subheading("Categories");
        final Map<String, Button> categoryButtons =
            new HashMap<String, Button>();
        Map<String, Integer> cachedCounts = cachedCounts(act);
        for (final String[] category : CATEGORIES) {
            final String key = category[0];
            final String label = category[1];
            Integer count = cachedCounts.get(key);
            Button btn = screen.button(
                categoryLabel(label, count), categoryIcon(key),
                new Ui.Action() {
                    public void run() { openCategory(act, key); }
                });
            categoryButtons.put(key, btn);
        }
        refreshCounts(act, screen, categoryButtons);

        screen.subheading("Storage");
        final File internal = internalRoot();
        screen.button("Internal storage",
            android.R.drawable.ic_menu_myplaces, new Ui.Action() {
                public void run() {
                    if (internal != null && internal.canRead()) {
                        openFolder(act, internal, "Internal storage");
                    } else {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return folderUnavailable(act,
                                    "Internal storage");
                            }
                        });
                    }
                }
            });
        final File sdCard = sdCardRoot(act, internal);
        if (sdCard != null) {
            screen.button("SD card",
                android.R.drawable.stat_notify_sdcard,
                new Ui.Action() {
                    public void run() {
                        if (sdCard.canRead()) {
                            openFolder(act, sdCard, "SD card");
                        } else {
                            act.navShow(new Ui.Factory() {
                                public Ui.Screen create() {
                                    return folderUnavailable(act,
                                        "SD card");
                                }
                            });
                        }
                    }
                });
        }
        final Uri saved = savedTree(act);
        if (saved != null) {
            screen.button("Browse my chosen folder",
                android.R.drawable.ic_menu_myplaces, new Ui.Action() {
                    public void run() { browseRoot(act, saved); }
                });
        }
        screen.button("Choose a folder on this phone",
            android.R.drawable.ic_menu_search, new Ui.Action() {
                public void run() { act.pickFolderTree(null); }
            });
        screen.hint("Quick locations open Android's folder picker "
            + "at that folder. Tap Use this folder, then Allow, "
            + "once; after that BCW can open it every time.");
        for (final String[] quick : QUICK) {
            screen.button(quick[0] + " folder",
                android.R.drawable.ic_menu_myplaces, new Ui.Action() {
                    public void run() {
                        Uri initial = null;
                        try {
                            initial = DocumentsContract
                                .buildDocumentUri(
                                    "com.android.externalstorage"
                                        + ".documents",
                                    quick[1]);
                        } catch (Exception ignored) {}
                        act.pickFolderTree(initial);
                    }
                });
        }
        if (Build.VERSION.SDK_INT >= 30
                && !Environment.isExternalStorageManager()) {
            screen.hint("Optional: Allow all files access lets "
                + "Internal storage and SD card open every folder "
                + "directly, without the folder picker.");
            screen.button("Allow all files access (optional)",
                android.R.drawable.ic_menu_myplaces,
                new Ui.Action() {
                    public void run() {
                        try {
                            act.startActivity(new Intent(Settings
                                .ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                Uri.parse("package:"
                                    + act.getPackageName())));
                        } catch (Exception e) {
                            screen.err("All files access settings "
                                + "could not open on this phone.");
                        }
                    }
                });
        }

        screen.subheading("Opening files");
        screen.button("Open files with, "
                + (openWithChooser(act)
                    ? "ask with all phone apps"
                    : "BCW directly"),
            android.R.drawable.ic_menu_preferences,
            new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return openModeScreen(act);
                        }
                    });
                }
            });
        screen.subheading("Files in my account");
        screen.hint("Account files need internet. Device files "
            + "above work offline.");
        final LinearLayout accountBox = new LinearLayout(act);
        accountBox.setOrientation(LinearLayout.VERTICAL);
        screen.add(accountBox, 4);
        loadAccount(act, screen, accountBox);
        NativeTools.backButton(screen);
        screen.onResume = new Runnable() {
            public void run() {
                refreshCounts(act, screen, categoryButtons);
            }
        };
        return screen;
    }

    private static String categoryLabel(String label, Integer count) {
        if (count == null) return label;
        return label + ", total " + count
            + (count == 1 ? " file" : " files");
    }

    private static int categoryIcon(String key) {
        if (key.equals("audio")) {
            return android.R.drawable.ic_media_play;
        }
        if (key.equals("video")) {
            return android.R.drawable.ic_menu_slideshow;
        }
        if (key.equals("images")) {
            return android.R.drawable.ic_menu_gallery;
        }
        if (key.equals("documents")) {
            return android.R.drawable.ic_menu_edit;
        }
        if (key.equals("downloads")) {
            return android.R.drawable.stat_sys_download;
        }
        if (key.equals("apk")) {
            return android.R.drawable.ic_menu_agenda;
        }
        return android.R.drawable.ic_menu_myplaces;
    }

    private static Map<String, Integer> cachedCounts(
            MainActivity act) {
        Map<String, Integer> out = new HashMap<String, Integer>();
        String raw = ApiClient.pref(act, PREF_COUNTS);
        if (raw.isEmpty()) return out;
        try {
            JSONObject json = new JSONObject(raw);
            for (String[] category : CATEGORIES) {
                if (json.has(category[0])) {
                    out.put(category[0], json.optInt(category[0]));
                }
            }
        } catch (Exception ignored) {}
        return out;
    }

    private static void refreshCounts(final MainActivity act,
            final Ui.Screen screen,
            final Map<String, Button> categoryButtons) {
        new Thread(new Runnable() {
            public void run() {
                final Map<String, Integer> counts =
                    new HashMap<String, Integer>();
                for (String[] category : CATEGORIES) {
                    counts.put(category[0],
                        queryCount(act, category[0]));
                }
                try {
                    JSONObject json = new JSONObject();
                    for (Map.Entry<String, Integer> entry
                            : counts.entrySet()) {
                        json.put(entry.getKey(), entry.getValue());
                    }
                    ApiClient.putPref(act, PREF_COUNTS,
                        json.toString());
                } catch (Exception ignored) {}
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (!act.isCurrent(screen)) return;
                        for (String[] category : CATEGORIES) {
                            Button btn =
                                categoryButtons.get(category[0]);
                            if (btn != null) {
                                Ui.relabel(btn, categoryLabel(
                                    category[1],
                                    counts.get(category[0])));
                            }
                        }
                    }
                });
            }
        }, "bcw-fm-counts").start();
    }

    private static Ui.Screen folderUnavailable(
            final MainActivity act, String name) {
        Ui.Screen screen = new Ui.Screen(act, name);
        screen.line(name + " cannot be opened directly yet. "
            + "Android protects folders until you allow all files "
            + "access, or choose the folder once in Android's "
            + "folder picker. Categories above still list your "
            + "audio, video, images and documents.");
        screen.button("Choose a folder on this phone",
            android.R.drawable.ic_menu_search, new Ui.Action() {
                public void run() { act.pickFolderTree(null); }
            });
        if (Build.VERSION.SDK_INT >= 30) {
            screen.button("Allow all files access",
                android.R.drawable.ic_menu_myplaces,
                new Ui.Action() {
                    public void run() {
                        try {
                            act.startActivity(new Intent(Settings
                                .ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                Uri.parse("package:"
                                    + act.getPackageName())));
                        } catch (Exception e) {
                            screen.err("All files access settings "
                                + "could not open on this phone.");
                        }
                    }
                });
        }
        NativeTools.backButton(screen);
        return screen;
    }

    private static File internalRoot() {
        try {
            File root = Environment.getExternalStorageDirectory();
            return root;
        } catch (Exception e) {
            return null;
        }
    }

    private static File sdCardRoot(MainActivity act, File internal) {
        try {
            File[] dirs = act.getExternalFilesDirs(null);
            if (dirs == null) return null;
            for (File dir : dirs) {
                if (dir == null) continue;
                String path = dir.getAbsolutePath();
                int marker = path.indexOf("/Android/data/");
                if (marker <= 0) continue;
                File root = new File(path.substring(0, marker));
                if (internal != null
                        && root.getAbsolutePath().equals(
                            internal.getAbsolutePath())) {
                    continue;
                }
                if (root.exists()) return root;
            }
        } catch (Exception ignored) {}
        return null;
    }

    // ================= storage permission =================
    static boolean hasStoragePermission(MainActivity act) {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                if (Environment.isExternalStorageManager()) {
                    return true;
                }
            } catch (Exception ignored) {}
        }
        for (String permission : storagePermissions()) {
            if (act.checkSelfPermission(permission)
                    != PackageManager.PERMISSION_GRANTED) {
                return false;
            }
        }
        return true;
    }

    private static String[] storagePermissions() {
        if (Build.VERSION.SDK_INT >= 33) {
            return new String[]{
                "android.permission.READ_MEDIA_IMAGES",
                "android.permission.READ_MEDIA_VIDEO",
                "android.permission.READ_MEDIA_AUDIO",
            };
        }
        return new String[]{
            "android.permission.READ_EXTERNAL_STORAGE",
        };
    }

    /** Ask for each missing permission in turn, then run after. */
    private static void requestStorage(final MainActivity act,
            final Runnable after) {
        final List<String> missing = new ArrayList<String>();
        for (String permission : storagePermissions()) {
            if (act.checkSelfPermission(permission)
                    != PackageManager.PERMISSION_GRANTED) {
                missing.add(permission);
            }
        }
        if (missing.isEmpty()) {
            after.run();
            return;
        }
        final int[] index = {0};
        final Runnable[] step = new Runnable[1];
        step[0] = new Runnable() {
            public void run() {
                if (index[0] >= missing.size()) {
                    after.run();
                    return;
                }
                String permission = missing.get(index[0]++);
                act.requestNativePermission(permission, step[0]);
            }
        };
        step[0].run();
    }

    // ================= MediaStore queries =================
    private static Uri filesUri() {
        if (Build.VERSION.SDK_INT >= 29) {
            return MediaStore.Files.getContentUri(
                MediaStore.VOLUME_EXTERNAL);
        }
        return Uri.parse("content://media/external/file");
    }

    private static String[] projection(boolean withDuration) {
        List<String> columns = new ArrayList<String>();
        columns.add(MediaStore.MediaColumns._ID);
        columns.add(MediaStore.MediaColumns.DISPLAY_NAME);
        columns.add(MediaStore.MediaColumns.MIME_TYPE);
        columns.add(MediaStore.MediaColumns.SIZE);
        columns.add(MediaStore.MediaColumns.DATE_MODIFIED);
        columns.add(MediaStore.MediaColumns.DATA);
        if (withDuration && Build.VERSION.SDK_INT >= 29) {
            columns.add(MediaStore.MediaColumns.DURATION);
        }
        return columns.toArray(new String[0]);
    }

    private static final class QuerySpec {
        Uri uri;
        String selection;
        String[] args;
        boolean duration;
    }

    private static QuerySpec specFor(String category) {
        QuerySpec spec = new QuerySpec();
        if (category.equals("audio")) {
            spec.uri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
            spec.duration = true;
        } else if (category.equals("video")) {
            spec.uri = MediaStore.Video.Media.EXTERNAL_CONTENT_URI;
            spec.duration = true;
        } else if (category.equals("images")) {
            spec.uri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
        } else if (category.equals("downloads")
                && Build.VERSION.SDK_INT >= 29) {
            spec.uri = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
            spec.duration = true;
        } else {
            spec.uri = filesUri();
            spec.duration = true;
            if (category.equals("documents")) {
                spec.selection = documentSelection();
                spec.args = documentArgs();
            } else if (category.equals("apk")) {
                spec.selection = apkSelection();
            } else if (category.equals("downloads")) {
                spec.selection = MediaStore.MediaColumns.DATA
                    + " LIKE ?";
                spec.args = new String[]{"%/Download/%"};
            } else {
                // All files / recent: real files only.
                spec.selection = MediaStore.MediaColumns.DISPLAY_NAME
                    + " IS NOT NULL AND "
                    + MediaStore.MediaColumns.MIME_TYPE
                    + " IS NOT NULL AND "
                    + MediaStore.MediaColumns.SIZE + " >= 0";
            }
        }
        return spec;
    }

    private static String apkSelection() {
        String name = "LOWER("
            + MediaStore.MediaColumns.DISPLAY_NAME + ")";
        return name + " LIKE '%.apk' OR " + name + " LIKE '%.xapk'"
            + " OR " + name + " LIKE '%.apks' OR " + name
            + " LIKE '%.apkm'";
    }

    private static final String[] DOCUMENT_MIMES = {
        "application/pdf", "application/rtf", "application/json",
        "application/xml", "application/msword",
        "application/vnd.openxmlformats-officedocument"
            + ".wordprocessingml.document",
        "application/vnd.ms-excel",
        "application/vnd.openxmlformats-officedocument"
            + ".spreadsheetml.sheet",
        "application/vnd.ms-powerpoint",
        "application/vnd.openxmlformats-officedocument"
            + ".presentationml.presentation",
        "application/vnd.oasis.opendocument.text",
        "application/vnd.oasis.opendocument.spreadsheet",
        "application/vnd.oasis.opendocument.presentation",
        "application/epub+zip",
    };

    private static String documentSelection() {
        StringBuilder sb = new StringBuilder();
        sb.append(MediaStore.MediaColumns.MIME_TYPE)
            .append(" LIKE 'text/%'");
        for (int i = 0; i < DOCUMENT_MIMES.length; i++) {
            sb.append(" OR ").append(MediaStore.MediaColumns.MIME_TYPE)
                .append(" = ?");
        }
        String name = "LOWER("
            + MediaStore.MediaColumns.DISPLAY_NAME + ")";
        String[] exts = {".pdf", ".txt", ".md", ".csv", ".docx",
            ".doc", ".xlsx", ".xls", ".pptx", ".ppt", ".odt",
            ".epub", ".rtf"};
        for (String ext : exts) {
            sb.append(" OR ").append(name).append(" LIKE '%")
                .append(ext).append("'");
        }
        return sb.toString();
    }

    private static String[] documentArgs() {
        return DOCUMENT_MIMES.clone();
    }

    private static List<Item> queryItems(MainActivity act,
            QuerySpec spec, int limit) {
        List<Item> out = new ArrayList<Item>();
        String sort = MediaStore.MediaColumns.DATE_MODIFIED
            + " DESC";
        Cursor cursor = null;
        try {
            try {
                cursor = act.getContentResolver().query(spec.uri,
                    projection(spec.duration), spec.selection,
                    spec.args, sort + " LIMIT " + limit);
            } catch (Exception e) {
                cursor = act.getContentResolver().query(spec.uri,
                    projection(spec.duration), spec.selection,
                    spec.args, sort);
            }
            if (cursor == null) return out;
            int idCol = cursor.getColumnIndex(
                MediaStore.MediaColumns._ID);
            int nameCol = cursor.getColumnIndex(
                MediaStore.MediaColumns.DISPLAY_NAME);
            int mimeCol = cursor.getColumnIndex(
                MediaStore.MediaColumns.MIME_TYPE);
            int sizeCol = cursor.getColumnIndex(
                MediaStore.MediaColumns.SIZE);
            int dateCol = cursor.getColumnIndex(
                MediaStore.MediaColumns.DATE_MODIFIED);
            int dataCol = cursor.getColumnIndex(
                MediaStore.MediaColumns.DATA);
            int durationCol = spec.duration
                ? cursor.getColumnIndex(
                    MediaStore.MediaColumns.DURATION) : -1;
            while (cursor.moveToNext() && out.size() < limit) {
                Item item = new Item();
                item.id = idCol >= 0 ? cursor.getLong(idCol) : -1;
                item.name = nameCol >= 0
                    ? cursor.getString(nameCol) : null;
                if (item.name == null || item.name.isEmpty()) {
                    continue;
                }
                item.mime = mimeCol >= 0
                    && !cursor.isNull(mimeCol)
                    ? cursor.getString(mimeCol) : "";
                item.size = sizeCol >= 0 && !cursor.isNull(sizeCol)
                    ? cursor.getLong(sizeCol) : -1;
                item.modified = dateCol >= 0
                    && !cursor.isNull(dateCol)
                    ? cursor.getLong(dateCol) * 1000L : 0;
                item.path = dataCol >= 0 && !cursor.isNull(dataCol)
                    ? cursor.getString(dataCol) : "";
                item.durationMs = durationCol >= 0
                    && !cursor.isNull(durationCol)
                    ? cursor.getLong(durationCol) : 0;
                item.uri = Uri.withAppendedPath(spec.uri,
                    String.valueOf(item.id));
                out.add(item);
            }
        } catch (Exception ignored) {
            // No permission / no such collection: empty list, the
            // screen explains permission where it is missing.
        } finally {
            if (cursor != null) cursor.close();
        }
        return out;
    }

    /** Filesystem extras MediaStore often misses (APK in Download). */
    private static void addFilesystemExtras(List<Item> items,
            String category) {
        if (!category.equals("apk") && !category.equals("downloads")
                && !category.equals("all")) {
            return;
        }
        Set<String> seen = new HashSet<String>();
        for (Item item : items) {
            if (item.path != null && !item.path.isEmpty()) {
                seen.add(item.path);
            }
        }
        File root = internalRoot();
        if (root == null) return;
        String[] folders = {"Download", "Documents",
            "Download/BCW Extracted"};
        for (String folder : folders) {
            File dir = new File(root, folder);
            File[] children = dir.listFiles();
            if (children == null) continue;
            for (File child : children) {
                if (!child.isFile()) continue;
                if (seen.contains(child.getAbsolutePath())) continue;
                if (category.equals("apk")
                        && !PackageInstaller.isInstallableName(
                            child.getName())) {
                    continue;
                }
                Item item = new Item();
                item.name = child.getName();
                item.path = child.getAbsolutePath();
                item.size = child.length();
                item.modified = child.lastModified();
                item.mime = mimeForName(child.getName());
                item.uri = Uri.fromFile(child);
                items.add(item);
                seen.add(item.path);
            }
        }
    }

    private static int queryCount(MainActivity act, String category) {
        QuerySpec spec = specFor(category);
        Cursor cursor = null;
        try {
            cursor = act.getContentResolver().query(spec.uri,
                new String[]{MediaStore.MediaColumns._ID},
                spec.selection, spec.args, null);
            int count = cursor == null ? 0 : cursor.getCount();
            if (category.equals("apk")) {
                List<Item> items = new ArrayList<Item>();
                addFilesystemExtras(items, category);
                // Filesystem-only APKs MediaStore missed.
                Set<String> paths = new HashSet<String>();
                List<Item> indexed = queryItems(act, spec,
                    QUERY_LIMIT);
                for (Item item : indexed) paths.add(item.path);
                for (Item item : items) {
                    if (!paths.contains(item.path)) count++;
                }
            }
            return count;
        } catch (Exception e) {
            return 0;
        } finally {
            if (cursor != null) cursor.close();
        }
    }

    private static List<Item> loadCategory(MainActivity act,
            String category) {
        QuerySpec spec = specFor(category);
        int limit = category.equals("recent") ? 100 : QUERY_LIMIT;
        List<Item> items = queryItems(act, spec, limit);
        addFilesystemExtras(items, category);
        return items;
    }

    private static String signatureOf(List<Item> items) {
        StringBuilder sb = new StringBuilder();
        sb.append(items.size());
        for (Item item : items) {
            sb.append('|').append(item.key()).append(':')
                .append(item.size).append(':').append(item.modified);
        }
        return sb.toString();
    }

    // ================= category / search lists =================
    private static void openCategory(final MainActivity act,
            final String category) {
        act.navShow(new Ui.Factory() {
            public Ui.Screen create() {
                return listScreen(act, category,
                    categoryTitle(category), null);
            }
        });
    }

    private static String categoryTitle(String category) {
        if (category.equals("recent")) return "Recent files";
        for (String[] entry : CATEGORIES) {
            if (entry[0].equals(category)) return entry[1];
        }
        return "Files";
    }

    private static Ui.Screen searchScreen(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "Search files");
        NativeTools.backButton(screen);
        final EditText query = screen.field("Search files",
            Ui.INPUT_TEXT, "Type part of a file name, then tap "
            + "Search. Search looks in all files on this phone.");
        screen.placeStatus();
        final LinearLayout resultsBox = new LinearLayout(act);
        resultsBox.setOrientation(LinearLayout.VERTICAL);
        final TextView countLine = screen.line(
            "Search results will appear here.");
        screen.add(resultsBox, 4);
        attachSelectionBar(act, screen);
        final int[] shownLimit = {PAGE_SIZE};
        final List<Item> results = new ArrayList<Item>();
        final Runnable render = new Runnable() {
            public void run() {
                renderItems(act, screen, resultsBox, results,
                    shownLimit, countLine,
                    "Search results");
            }
        };
        screen.searchButton(query, "Search",
            new Ui.Action() {
                public void run() {
                    final String text =
                        NativeTools.textOf(query).trim();
                    if (text.isEmpty()) {
                        screen.err("Type part of a file name "
                            + "first.");
                        return;
                    }
                    screen.info("Searching, please wait");
                    new Thread(new Runnable() {
                        public void run() {
                            QuerySpec spec = new QuerySpec();
                            spec.uri = filesUri();
                            spec.duration = true;
                            // Substring anywhere in the name,
                            // any characters/digits; % and _
                            // typed by the user are literal.
                            spec.selection = MediaStore
                                .MediaColumns.DISPLAY_NAME
                                + " LIKE ? ESCAPE '\\' AND "
                                + MediaStore.MediaColumns.MIME_TYPE
                                + " IS NOT NULL";
                            spec.args = new String[]{"%"
                                + text.replace("\\", "\\\\")
                                    .replace("%", "\\%")
                                    .replace("_", "\\_")
                                + "%"};
                            final List<Item> found =
                                queryItems(act, spec, 500);
                            act.runOnUiThread(new Runnable() {
                                public void run() {
                                    results.clear();
                                    results.addAll(found);
                                    shownLimit[0] = PAGE_SIZE;
                                    render.run();
                                    screen.announce(
                                        countLine.getText()
                                            .toString());
                                }
                            });
                        }
                    }, "bcw-fm-search").start();
                }
            });
        NativeTools.backButton(screen);
        return screen;
    }

    /**
     * One category list: cached-first paint, MediaStore query in
     * the background, ContentObserver auto-refresh, sort and
     * in-list search, focus preserved across refreshes.
     */
    private static Ui.Screen listScreen(final MainActivity act,
            final String category, final String title,
            final File folder) {
        final Ui.Screen screen = new Ui.Screen(act, title);
        NativeTools.backButton(screen);
        final TextView countLine = screen.line("Loading, please wait");
        final EditText search = screen.field(
            "Search in " + title, Ui.INPUT_TEXT,
            "Type part of a file name to narrow this list.");
        screen.hint("Tap a file to open it. Long press a file for "
            + "Share, Rename, Delete, Details, Zip and more.");
        screen.placeStatus();
        final LinearLayout listBox = new LinearLayout(act);
        listBox.setOrientation(LinearLayout.VERTICAL);
        screen.add(listBox, 4);
        attachSelectionBar(act, screen);

        final List<Item> items = new ArrayList<Item>();
        final int[] shownLimit = {PAGE_SIZE};
        final String[] sort = {sortMode(act)};
        final boolean[] observerOn = {false};
        final Handler handler = new Handler(Looper.getMainLooper());

        final Runnable render = new Runnable() {
            public void run() {
                String query = NativeTools.textOf(search).trim()
                    .toLowerCase(Locale.ENGLISH);
                List<Item> shown = new ArrayList<Item>();
                for (Item item : items) {
                    if (query.isEmpty()
                            || item.name.toLowerCase(Locale.ENGLISH)
                                .contains(query)) {
                        shown.add(item);
                    }
                }
                sortItems(shown, sort[0]);
                renderItems(act, screen, listBox, shown,
                    shownLimit, countLine,
                    query.isEmpty() ? title
                        : "Search in " + title);
            }
        };

        final Runnable load = new Runnable() {
            public void run() {
                new Thread(new Runnable() {
                    public void run() {
                        final List<Item> loaded = folder != null
                            ? loadFolder(folder)
                            : loadCategory(act, category);
                        final String signature =
                            signatureOf(loaded);
                        act.runOnUiThread(new Runnable() {
                            public void run() {
                                String cacheKey = folder != null
                                    ? "folder:" + folder
                                        .getAbsolutePath()
                                    : category;
                                String previous =
                                    signatureCache.get(cacheKey);
                                listCache.put(cacheKey, loaded);
                                signatureCache.put(cacheKey,
                                    signature);
                                if (signature.equals(previous)
                                        && !items.isEmpty()) {
                                    // Nothing changed: leave the
                                    // list and TalkBack focus
                                    // exactly as they are.
                                    return;
                                }
                                String focusedKey =
                                    focusedItemKey(listBox);
                                items.clear();
                                items.addAll(loaded);
                                render.run();
                                if (focusedKey != null) {
                                    focusItem(listBox, focusedKey);
                                }
                            }
                        });
                    }
                }, "bcw-fm-list").start();
            }
        };

        // Cached-first paint.
        String cacheKey = folder != null
            ? "folder:" + folder.getAbsolutePath() : category;
        List<Item> cached = listCache.get(cacheKey);
        if (cached != null && !cached.isEmpty()) {
            items.addAll(cached);
            render.run();
        }

        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a,
                    int b, int c) {}
            public void onTextChanged(CharSequence s, int a,
                    int b, int c) {}
            public void afterTextChanged(Editable s) {
                shownLimit[0] = PAGE_SIZE;
                render.run();
            }
        });

        screen.subheading("Sort");
        final Button[] sortBtns = new Button[3];
        final String[][] sortDefs = {
            {"name", "Sort by name"},
            {"date", "Sort by date, newest first"},
            {"size", "Sort by size, largest first"},
        };
        for (int i = 0; i < sortDefs.length; i++) {
            final String mode = sortDefs[i][0];
            final String label = sortDefs[i][1];
            sortBtns[i] = screen.button(
                label + (mode.equals(sort[0]) ? ", selected" : ""),
                android.R.drawable.ic_menu_sort_alphabetically,
                new Ui.Action() {
                    public void run() {
                        sort[0] = mode;
                        ApiClient.putPref(act, PREF_SORT, mode);
                        for (int j = 0; j < sortDefs.length; j++) {
                            Ui.relabel(sortBtns[j], sortDefs[j][1]
                                + (sortDefs[j][0].equals(mode)
                                    ? ", selected" : ""));
                        }
                        shownLimit[0] = PAGE_SIZE;
                        render.run();
                        screen.announce(label + ". "
                            + countLine.getText());
                    }
                });
        }
        if (folder != null && folder.canWrite()) {
            screen.button("Create new folder in " + title,
                android.R.drawable.ic_menu_add, new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return createFolder(act, folder,
                                    title);
                            }
                        });
                    }
                });
        }
        NativeTools.backButton(screen);

        final ContentObserver observer =
            new ContentObserver(handler) {
                public void onChange(boolean selfChange) {
                    handler.removeCallbacks(load);
                    handler.postDelayed(load, 800);
                }
            };
        screen.onResume = new Runnable() {
            public void run() {
                if (folder == null && !observerOn[0]) {
                    try {
                        act.getContentResolver()
                            .registerContentObserver(
                                filesUri(), true, observer);
                        observerOn[0] = true;
                    } catch (Exception ignored) {}
                }
                load.run();
            }
        };
        screen.onHide = new Runnable() {
            public void run() {
                if (observerOn[0]) {
                    try {
                        act.getContentResolver()
                            .unregisterContentObserver(observer);
                    } catch (Exception ignored) {}
                    observerOn[0] = false;
                }
                handler.removeCallbacks(load);
            }
        };
        // First display: onResume is not called by navShow, so
        // start the observer + load here as well.
        screen.onResume.run();
        return screen;
    }

    private static String sortMode(MainActivity act) {
        String sort = ApiClient.pref(act, PREF_SORT);
        return sort.equals("date") || sort.equals("size")
            ? sort : "name";
    }

    private static void sortItems(List<Item> list,
            final String mode) {
        Collections.sort(list, new Comparator<Item>() {
            public int compare(Item a, Item b) {
                if (a.folder != b.folder) return a.folder ? -1 : 1;
                if (mode.equals("date") && a.modified != b.modified) {
                    return a.modified > b.modified ? -1 : 1;
                }
                if (mode.equals("size") && a.size != b.size) {
                    return a.size > b.size ? -1 : 1;
                }
                return a.name.compareToIgnoreCase(b.name);
            }
        });
    }

    private static String focusedItemKey(LinearLayout listBox) {
        for (int i = 0; i < listBox.getChildCount(); i++) {
            View child = listBox.getChildAt(i);
            if (child.isAccessibilityFocused()
                    && child.getTag() instanceof String) {
                return (String) child.getTag();
            }
        }
        return null;
    }

    private static void focusItem(LinearLayout listBox, String key) {
        for (int i = 0; i < listBox.getChildCount(); i++) {
            View child = listBox.getChildAt(i);
            if (key.equals(child.getTag())) {
                Ui.focusView(child);
                return;
            }
        }
    }

    private static void renderItems(final MainActivity act,
            final Ui.Screen screen, final LinearLayout listBox,
            List<Item> shown, final int[] shownLimit,
            TextView countLine, String title) {
        if (pickCallback != null) {
            List<Item> filtered = new ArrayList<Item>();
            for (Item it : shown) {
                if (pickMatches(it)) filtered.add(it);
            }
            shown = filtered;
        }
        final List<Item> shownFinal = shown;
        selectionRerender = new Runnable() {
            public void run() {
                renderItems(act, screen, listBox, shownFinal,
                    shownLimit, countLine, title);
            }
        };
        updateSelectionBar(screen);
        countLine.setText(title + ", total " + shown.size()
            + (shown.size() == 1 ? " item" : " items")
            + (shown.size() > shownLimit[0]
                ? ". Showing first " + shownLimit[0] : ""));
        listBox.removeAllViews();
        if (shown.isEmpty()) {
            String message = hasStoragePermission(act)
                ? "No files here yet."
                : "No files shown. Storage permission is not "
                    + "allowed yet; go Back and tap Allow storage "
                    + "permission.";
            TextView empty = Ui.lineText(act, message);
            LinearLayout.LayoutParams p =
                new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            p.topMargin = Ui.dp(act, 10);
            listBox.addView(empty, p);
            return;
        }
        int limit = Math.min(shown.size(), shownLimit[0]);
        for (int i = 0; i < limit; i++) {
            final Item item = shown.get(i);
            boolean marked = selected.containsKey(item.key());
            Button btn = Ui.compactListItem(act,
                screen.buttonIn(listBox,
                (marked ? "Selected, " : "") + itemLabel(item),
                itemIcon(item), new Ui.Action() {
                    public void run() {
                        if (pickCallback != null
                                && !item.folder) {
                            PickCallback cb = pickCallback;
                            pickCallback = null;
                            Uri uri = playableUri(act, item);
                            act.navBack();
                            cb.picked(uri);
                        } else if (pickCallback != null
                                && item.folder) {
                            openItem(act, screen, item, shownFinal);
                        } else if (!selected.isEmpty()) {
                            // Marking mode: tap marks/unmarks.
                            toggleSelected(act, screen, item);
                        } else {
                            openItem(act, screen, item, shownFinal);
                        }
                    }
                }));
            btn.setTag(item.key());
            btn.setOnLongClickListener(
                new View.OnLongClickListener() {
                    public boolean onLongClick(View v) {
                        if (pickCallback != null) return true;
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return optionsScreen(act, item, shownFinal);
                            }
                        });
                        return true;
                    }
                });
        }
        if (shown.size() > limit) {
            final int remaining = shown.size() - limit;
            Ui.compactListItem(act, screen.buttonIn(listBox,
                "Show more files, " + remaining + " more",
                android.R.drawable.ic_menu_more,
                new Ui.Action() {
                    public void run() {
                        shownLimit[0] += PAGE_SIZE;
                        renderItems(act, screen, listBox,
                            shownFinal, shownLimit, countLine,
                            title);
                    }
                }));
        }
    }

    private static String itemLabel(Item item) {
        StringBuilder sb = new StringBuilder(item.name);
        sb.append(", ").append(typeWords(item));
        if (!item.folder && item.size >= 0) {
            sb.append(", ").append(fmtSize(item.size));
        }
        if (item.modified > 0) {
            sb.append(", ").append(fmtDate(item.modified));
        }
        if (item.durationMs > 0) {
            sb.append(", ")
                .append(MediaPlayer.durationWords(item.durationMs));
        }
        return sb.toString();
    }

    private static String typeWords(Item item) {
        if (item.folder) return "folder";
        String ext = ArchiveTools.extensionOf(item.name);
        if (PackageInstaller.isInstallableName(item.name)) {
            return ext.toUpperCase(Locale.ENGLISH) + " app file";
        }
        if (MediaPlayer.isAudioName(item.name)
                || item.mime.startsWith("audio/")) {
            return "audio file";
        }
        if (MediaPlayer.isVideoName(item.name)
                || item.mime.startsWith("video/")) {
            return "video file";
        }
        if (item.mime.startsWith("image/")
                || isImageName(item.name)) {
            return "image";
        }
        if (ArchiveTools.isArchiveName(item.name)) {
            return ext.toUpperCase(Locale.ENGLISH) + " archive";
        }
        if (isDocument(item.name, item.mime)) return "document";
        return ext.isEmpty() ? "file"
            : ext.toUpperCase(Locale.ENGLISH) + " file";
    }

    private static boolean isImageName(String name) {
        String ext = ArchiveTools.extensionOf(name);
        return ext.equals("jpg") || ext.equals("jpeg")
            || ext.equals("png") || ext.equals("gif")
            || ext.equals("webp") || ext.equals("bmp")
            || ext.equals("heic") || ext.equals("heif");
    }

    private static int itemIcon(Item item) {
        if (item.folder) return android.R.drawable.ic_menu_myplaces;
        if (item.mime.startsWith("image/") || isImageName(item.name)) {
            return android.R.drawable.ic_menu_gallery;
        }
        if (item.mime.startsWith("audio/")
                || MediaPlayer.isAudioName(item.name)) {
            return android.R.drawable.ic_media_play;
        }
        if (item.mime.startsWith("video/")
                || MediaPlayer.isVideoName(item.name)) {
            return android.R.drawable.ic_menu_slideshow;
        }
        if (isDocument(item.name, item.mime)) {
            return android.R.drawable.ic_menu_edit;
        }
        return android.R.drawable.ic_menu_view;
    }

    static String fmtSize(long bytes) {
        if (bytes < 1024) return bytes + " bytes";
        if (bytes < 1024 * 1024) {
            return String.format(Locale.ENGLISH, "%.1f KB",
                bytes / 1024.0);
        }
        if (bytes < 1024L * 1024 * 1024) {
            return String.format(Locale.ENGLISH, "%.1f MB",
                bytes / (1024.0 * 1024));
        }
        return String.format(Locale.ENGLISH, "%.2f GB",
            bytes / (1024.0 * 1024 * 1024));
    }

    private static String fmtDate(long millis) {
        try {
            return new SimpleDateFormat("d MMM yyyy", Locale.ENGLISH)
                .format(new Date(millis));
        } catch (Exception e) {
            return "";
        }
    }

    private static String mimeForName(String name) {
        String ext = ArchiveTools.extensionOf(name);
        if (MediaPlayer.isAudioName(name)) return "audio/*";
        if (MediaPlayer.isVideoName(name)) return "video/*";
        if (isImageName(name)) return "image/*";
        if (ext.equals("pdf")) return "application/pdf";
        if (ext.equals("zip")) return "application/zip";
        if (ext.equals("apk")) {
            return "application/vnd.android.package-archive";
        }
        if (ext.equals("txt")) return "text/plain";
        return "application/octet-stream";
    }

    // ================= open / options =================

    private static final String PREF_OPEN_MODE = "bcw_fm_open_mode";

    /** True when the member chose the phone's own chooser
     *  (all apps that can open the file, e.g. MX Player).
     *  Default is BCW directly (owner order 2026-12-22). */
    static boolean openWithChooser(MainActivity act) {
        return "chooser".equals(
            ApiClient.pref(act, PREF_OPEN_MODE));
    }

    public static Ui.Screen openModeScreen(
            final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act,
            "Open files with");
        screen.hint("Choose how tapping a file in BCW File "
            + "Manager opens it.");
        screen.placeStatus();
        final Button[] btns = new Button[2];
        final String[] modes = {"direct", "chooser"};
        final String[] labels = {
            "BCW directly",
            "Ask with all phone apps"};
        final String[] hints = {
            "Audio, video and pictures open in BCW Player. "
                + "Documents open in the BCW tool for them.",
            "Android shows every app on this phone that can "
                + "open the file, and you choose."};
        for (int i = 0; i < 2; i++) {
            final int at = i;
            btns[i] = screen.button(labels[i]
                    + (modes[i].equals(openWithChooser(act)
                        ? "chooser" : "direct")
                        ? ", selected" : ""),
                android.R.drawable.ic_menu_preferences,
                new Ui.Action() {
                    public void run() {
                        ApiClient.putPref(act, PREF_OPEN_MODE,
                            modes[at]);
                        for (int j = 0; j < 2; j++) {
                            Ui.relabel(btns[j], labels[j]
                                + (j == at ? ", selected" : ""));
                        }
                        screen.announce(labels[at]
                            + " selected. " + hints[at]);
                    }
                });
            screen.hint(hints[i]);
        }
        NativeTools.backButton(screen);
        return screen;
    }

    /** Open any file in the right place; parent may reuse this. */
    public static void openFile(MainActivity act, Uri uri,
            String name, String mime) {
        Item item = new Item();
        item.uri = uri;
        item.name = name == null ? "File" : name;
        item.mime = mime == null ? mimeForName(item.name) : mime;
        openItem(act, null, item);
    }

    private static void openItem(final MainActivity act,
            Ui.Screen screen, final Item item) {
        openItem(act, screen, item, null);
    }

    private static void openItem(final MainActivity act,
            Ui.Screen screen, final Item item,
            List<Item> context) {
        if (item.folder) {
            if (item.path != null && !item.path.isEmpty()) {
                openFolder(act, new File(item.path), item.name);
            } else if (item.treeUri != null) {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return browse(act, item.treeUri, item.docId,
                            item.name, false);
                    }
                });
            }
            return;
        }
        if (openWithChooser(act)) {
            openWith(act, screen, item);
            return;
        }
        if (MediaPlayer.isAudioName(item.name)
                || MediaPlayer.isVideoName(item.name)
                || isImageName(item.name)
                || item.mime.startsWith("audio/")
                || item.mime.startsWith("video/")
                || item.mime.startsWith("image/")) {
            // Folder / category / search list context: play as
            // a queue so Previous and Next appear. A lone file
            // (no context) plays alone, no Previous/Next.
            List<Playlists.Entry> queue = mediaQueue(act, context);
            int index = -1;
            for (int i = 0; i < queue.size(); i++) {
                if (queue.get(i).name.equals(item.name)
                        && String.valueOf(queue.get(i).uri).equals(
                            String.valueOf(playableUri(act, item)))) {
                    index = i;
                    break;
                }
            }
            if (queue.size() > 1 && index >= 0) {
                MediaPlayer.openQueue(act, queue, index,
                    "File Manager list");
            } else {
                MediaPlayer.open(act, playableUri(act, item),
                    item.name);
            }
            return;
        }
        if (PackageInstaller.isInstallableName(item.name)) {
            PackageInstaller.openDetail(act, item.uri, item.name,
                item.path);
            return;
        }
        if (ArchiveTools.isArchiveName(item.name)) {
            File file = existingFile(item);
            if (file != null) {
                ArchiveTools.openUnzipScreen(act, file, item.name);
            } else {
                ArchiveTools.openUnzipScreen(act, item.uri, item.name);
            }
            return;
        }
        if (isDocument(item.name, item.mime)) {
            if (isTextLike(item)) {
                // More than one BCW tool can open it: ask.
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return documentChooser(act, item);
                    }
                });
            } else {
                DocReader.open(act, item.uri);
            }
            return;
        }
        openWith(act, screen, item);
    }

    /** MediaPlayer needs a readable Uri; SAF/MediaStore Uris work,
     *  plain file paths become file Uris. */
    private static Uri playableUri(MainActivity act, Item item) {
        if (item.uri != null
                && "content".equals(item.uri.getScheme())) {
            return item.uri;
        }
        File file = existingFile(item);
        if (file != null) return Uri.fromFile(file);
        return item.uri;
    }

    private static File existingFile(Item item) {
        if (item.path != null && !item.path.isEmpty()) {
            File file = new File(item.path);
            if (file.isFile()) return file;
        }
        if (item.uri != null && "file".equals(item.uri.getScheme())
                && item.uri.getPath() != null) {
            File file = new File(item.uri.getPath());
            if (file.isFile()) return file;
        }
        return null;
    }

    private static void openWith(MainActivity act, Ui.Screen screen,
            Item item) {
        Uri uri = shareableUri(act, item);
        if (uri == null) {
            String message = "No app could be offered for "
                + item.name + " from here. Long press the file "
                + "for Details and other options.";
            if (screen != null && act.isCurrent(screen)) {
                screen.err(message);
            } else {
                act.announceCurrent(message);
            }
            return;
        }
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(uri,
                item.mime == null || item.mime.isEmpty()
                    || item.mime.endsWith("/*")
                    ? mimeForName(item.name) : item.mime);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            act.startActivity(Intent.createChooser(intent,
                "Open " + item.name));
        } catch (Exception e) {
            String message = "No app on this phone can open "
                + item.name + ".";
            if (screen != null && act.isCurrent(screen)) {
                screen.err(message);
            } else {
                act.announceCurrent(message);
            }
        }
    }

    /**
     * A content Uri other apps may read. MediaStore and SAF Uris
     * already qualify; a plain path is looked up in MediaStore,
     * because file:// Uris are refused by other apps.
     */
    private static Uri shareableUri(MainActivity act, Item item) {
        if (item.uri != null
                && "content".equals(item.uri.getScheme())) {
            return item.uri;
        }
        if (item.path != null && !item.path.isEmpty()) {
            Cursor cursor = null;
            try {
                cursor = act.getContentResolver().query(filesUri(),
                    new String[]{MediaStore.MediaColumns._ID},
                    MediaStore.MediaColumns.DATA + " = ?",
                    new String[]{item.path}, null);
                if (cursor != null && cursor.moveToFirst()) {
                    return Uri.withAppendedPath(filesUri(),
                        String.valueOf(cursor.getLong(0)));
                }
            } catch (Exception ignored) {
            } finally {
                if (cursor != null) cursor.close();
            }
        }
        return null;
    }

    private static Ui.Screen documentChooser(
            final MainActivity act, final Item item) {
        Ui.Screen screen = new Ui.Screen(act, item.name);
        screen.line(itemLabel(item));
        screen.hint("Choose where to open this document.");
        screen.placeStatus();
        screen.button("Open in Document Reader, " + item.name,
            android.R.drawable.ic_menu_view, new Ui.Action() {
                public void run() { DocReader.open(act, item.uri); }
            });
        if (isTextLike(item)) {
            screen.button("Open in Notepad, " + item.name,
                android.R.drawable.ic_menu_edit, new Ui.Action() {
                    public void run() {
                        if (notepadOpener != null) {
                            notepadOpener.open(act, item.uri,
                                item.name);
                        } else {
                            copyTextThenOpen(act, screen, item,
                                true);
                        }
                    }
                });
            screen.button("Open in Reader aloud, " + item.name,
                android.R.drawable.ic_btn_speak_now,
                new Ui.Action() {
                    public void run() {
                        if (readerAloudOpener != null) {
                            readerAloudOpener.open(act, item.uri,
                                item.name);
                        } else {
                            copyTextThenOpen(act, screen, item,
                                false);
                        }
                    }
                });
        }
        screen.button("Open with another app, " + item.name,
            android.R.drawable.ic_menu_share, new Ui.Action() {
                public void run() { openWith(act, screen, item); }
            });
        NativeTools.backButton(screen);
        return screen;
    }

    private static boolean isTextLike(Item item) {
        String ext = ArchiveTools.extensionOf(item.name);
        return item.mime.startsWith("text/")
            || ext.equals("txt") || ext.equals("md")
            || ext.equals("csv") || ext.equals("log")
            || ext.equals("srt") || ext.equals("json")
            || ext.equals("xml") || ext.equals("html")
            || ext.equals("htm");
    }

    /** Fallback until the parent wires a preload API: copy the
     *  text, open the tool, and say plainly to paste. */
    private static void copyTextThenOpen(final MainActivity act,
            final Ui.Screen screen, final Item item,
            final boolean notepad) {
        screen.info("Reading " + item.name + ", please wait");
        new Thread(new Runnable() {
            public void run() {
                String text = null;
                String error = null;
                try {
                    InputStream in = act.getContentResolver()
                        .openInputStream(item.uri);
                    if (in == null) throw new Exception("no stream");
                    try {
                        java.io.ByteArrayOutputStream out =
                            new java.io.ByteArrayOutputStream();
                        byte[] buf = new byte[32768];
                        int n;
                        while ((n = in.read(buf)) > 0) {
                            out.write(buf, 0, n);
                            if (out.size() > 2 * 1024 * 1024) {
                                throw new Exception("too large");
                            }
                        }
                        text = out.toString("UTF-8");
                    } finally { in.close(); }
                } catch (Exception e) {
                    error = "too large".equals(e.getMessage())
                        ? item.name + " is too large to copy into "
                            + (notepad ? "Notepad" : "Reader aloud")
                            + ". Open it in Document Reader "
                            + "instead."
                        : item.name + " could not be read as text.";
                }
                final String finalText = text;
                final String finalError = error;
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (finalError != null) {
                            if (act.isCurrent(screen)) {
                                screen.err(finalError);
                            }
                            return;
                        }
                        NativeTools.copyText(act, finalText,
                            "Text copied.", screen);
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return notepad
                                    ? NativeTools2.notepad(act)
                                    : NativeTools2.reader(act);
                            }
                        });
                        act.announceCurrent("Opened "
                            + (notepad ? "Notepad" : "Reader aloud")
                            + ". The text of " + item.name
                            + " is copied; paste it into the text "
                            + "box.");
                    }
                });
            }
        }, "bcw-fm-text").start();
    }

    static boolean isDocument(String name, String mime) {
        if (mime != null) {
            if (mime.startsWith("text/")) return true;
            for (String m : DocReader.MIME_TYPES) {
                if (m.equals(mime)) return true;
            }
        }
        String n = name == null ? "" : name.toLowerCase(Locale.ENGLISH);
        String[] exts = {".pdf", ".txt", ".md", ".csv", ".tsv",
            ".html", ".htm", ".xml", ".json", ".rtf", ".doc",
            ".docx", ".xls", ".xlsx", ".ppt", ".pptx", ".odt",
            ".ods", ".odp", ".epub", ".srt", ".log"};
        for (String ext : exts) if (n.endsWith(ext)) return true;
        return false;
    }

    private static void toggleSelected(MainActivity act,
            Ui.Screen screen, Item item) {
        if (selected.containsKey(item.key())) {
            selected.remove(item.key());
            act.announceCurrent("Unselected " + item.name
                + ". " + selected.size() + " selected.");
        } else {
            selected.put(item.key(), item);
            act.announceCurrent("Selected " + item.name
                + ". " + selected.size() + " selected. Tap "
                + "more files to mark them, then use the "
                + "controls at the bottom.");
        }
        if (selectionRerender != null) selectionRerender.run();
    }

    /** Bottom controls shown while a selection exists. */
    private static void attachSelectionBar(
            final MainActivity act, final Ui.Screen screen) {
        LinearLayout bar = new LinearLayout(act);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setBackgroundColor(Ui.bgColor(act));
        selectionCountLine = Ui.lineText(act, "");
        bar.addView(selectionCountLine, Ui.matchWrapParams(act, 2));
        LinearLayout row1 = Ui.barRow(act);
        Button play = Ui.barButton(act,
            "Play with playlist in BCW Player", new Ui.Action() {
                public void run() {
                    playSelected(act, screen, true);
                }
            });
        play.setText("Play with playlist");
        row1.addView(play, Ui.barParams(act, 1.4f));
        Button add = Ui.barButton(act,
            "Add selected to playlist", new Ui.Action() {
                public void run() {
                    playSelected(act, screen, false);
                }
            });
        add.setText("Add to playlist");
        row1.addView(add, Ui.barParams(act, 1f));
        bar.addView(row1, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout row2 = Ui.barRow(act);
        Button zip = Ui.barButton(act, "Zip selected",
            new Ui.Action() {
                public void run() { zipSelected(act, screen); }
            });
        zip.setText("Zip selected");
        row2.addView(zip, Ui.barParams(act, 1f));
        Button share = Ui.barButton(act, "Share selected",
            new Ui.Action() {
                public void run() { shareSelected(act, screen); }
            });
        share.setText("Share");
        row2.addView(share, Ui.barParams(act, 0.8f));
        if (sendToPublicChat != null || sendToAdminTeam != null) {
            Button send = Ui.barButton(act, "Send selected",
                new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return sendSelectedScreen(act,
                                    screen);
                            }
                        });
                    }
                });
            send.setText("Send");
            row2.addView(send, Ui.barParams(act, 0.8f));
        }
        Button delete = Ui.barButton(act, "Delete selected",
            new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return confirmDeleteSelected(act,
                                screen);
                        }
                    });
                }
            });
        delete.setText("Delete");
        row2.addView(delete, Ui.barParams(act, 0.8f));
        Button clear = Ui.barButton(act, "Clear selection",
            new Ui.Action() {
                public void run() {
                    selected.clear();
                    if (selectionRerender != null) {
                        selectionRerender.run();
                    }
                    act.announceCurrent("Selection cleared.");
                }
            });
        clear.setText("Clear selection");
        row2.addView(clear, Ui.barParams(act, 1f));
        bar.addView(row2, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT));
        bar.setVisibility(selected.isEmpty()
            ? View.GONE : View.VISIBLE);
        screen.bottomBar = bar;
    }

    private static void updateSelectionBar(Ui.Screen screen) {
        if (screen.bottomBar == null) return;
        screen.bottomBar.setVisibility(selected.isEmpty()
            ? View.GONE : View.VISIBLE);
        if (selectionCountLine != null) {
            selectionCountLine.setText(selected.size()
                + (selected.size() == 1 ? " item" : " items")
                + " selected");
        }
    }

    private static boolean isPlayable(Item item) {
        return isMedia(item) || (!item.folder
            && (isImageName(item.name)
                || item.mime.startsWith("image/")));
    }

    /** Marked media + pictures; folders contribute their
     *  audio, video and pictures inside, in name order. */
    private static void collectSelectedPlayable(
            final MainActivity act, final Ui.Screen screen,
            final boolean play) {
        final List<Item> items =
            new ArrayList<Item>(selected.values());
        screen.info("Collecting selected files, please wait");
        new Thread(new Runnable() {
            public void run() {
                final List<Playlists.Entry> entries =
                    new ArrayList<Playlists.Entry>();
                for (Item item : items) {
                    if (item.folder) {
                        List<Playlists.Entry> inside =
                            new ArrayList<Playlists.Entry>();
                        File dir = item.path == null ? null
                            : new File(item.path);
                        if (dir != null && dir.isDirectory()) {
                            collectFilePlayable(dir, inside, 0);
                        } else if (item.treeUri != null
                                && item.docId != null) {
                            collectSafPlayable(act, item.treeUri,
                                item.docId, inside, 0);
                        }
                        Collections.sort(inside,
                            new Comparator<Playlists.Entry>() {
                                public int compare(
                                        Playlists.Entry a,
                                        Playlists.Entry b) {
                                    return a.name
                                        .compareToIgnoreCase(b.name);
                                }
                            });
                        entries.addAll(inside);
                    } else if (isPlayable(item)) {
                        entries.add(new Playlists.Entry(
                            playableUri(act, item), item.name));
                    }
                }
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (entries.isEmpty()) {
                            if (act.isCurrent(screen)) {
                                screen.err("No audio, video or "
                                    + "picture in the selection.");
                            }
                            return;
                        }
                        if (play) {
                            MediaPlayer.openQueue(act, entries, 0,
                                "Selected files");
                        } else {
                            Playlists.openAdd(act, entries,
                                "selected files");
                        }
                    }
                });
            }
        }, "bcw-fm-selected").start();
    }

    private static void playSelected(MainActivity act,
            Ui.Screen screen, boolean play) {
        collectSelectedPlayable(act, screen, play);
    }

    private static void collectFilePlayable(File dir,
            List<Playlists.Entry> out, int depth) {
        if (depth > 8 || out.size() >= 2000) return;
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File child : children) {
            if (child.isDirectory()) {
                collectFilePlayable(child, out, depth + 1);
            } else if (MediaPlayer.isAudioName(child.getName())
                    || MediaPlayer.isVideoName(child.getName())
                    || MediaPlayer.isImageName(child.getName())) {
                out.add(new Playlists.Entry(Uri.fromFile(child),
                    child.getName()));
            }
        }
    }

    private static void collectSafPlayable(MainActivity act,
            Uri treeUri, String docId,
            List<Playlists.Entry> out, int depth) {
        if (depth > 8 || out.size() >= 2000) return;
        Cursor cursor = null;
        try {
            Uri children = DocumentsContract
                .buildChildDocumentsUriUsingTree(treeUri, docId);
            cursor = act.getContentResolver().query(children,
                new String[]{
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE},
                null, null, null);
            if (cursor == null) return;
            List<String[]> rows = new ArrayList<String[]>();
            while (cursor.moveToNext()) {
                rows.add(new String[]{cursor.getString(0),
                    cursor.getString(1), cursor.getString(2)});
            }
            for (String[] row : rows) {
                String name = row[1] == null ? "Unnamed" : row[1];
                String mime = row[2] == null ? "" : row[2];
                if (DocumentsContract.Document.MIME_TYPE_DIR
                        .equals(mime)) {
                    collectSafPlayable(act, treeUri, row[0], out,
                        depth + 1);
                } else if (MediaPlayer.isAudioName(name)
                        || MediaPlayer.isVideoName(name)
                        || MediaPlayer.isImageName(name)
                        || mime.startsWith("audio/")
                        || mime.startsWith("video/")
                        || mime.startsWith("image/")) {
                    out.add(new Playlists.Entry(DocumentsContract
                        .buildDocumentUriUsingTree(treeUri, row[0]),
                        name));
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (cursor != null) cursor.close();
        }
    }

    private static void zipSelected(final MainActivity act,
            final Ui.Screen screen) {
        final List<Item> items =
            new ArrayList<Item>(selected.values());
        screen.info("Preparing selected files to zip, "
            + "please wait");
        new Thread(new Runnable() {
            public void run() {
                final List<File> sources = new ArrayList<File>();
                try {
                    File base = new File(act.getCacheDir(),
                        "bcw-zip-selected-"
                            + System.currentTimeMillis());
                    base.mkdirs();
                    for (Item item : items) {
                        File f = item.path == null ? null
                            : new File(item.path);
                        if (f != null && f.exists()) {
                            sources.add(f);
                        } else if (item.folder
                                && item.treeUri != null) {
                            File dest = new File(base, item.name);
                            dest.mkdirs();
                            copySafTree(act, item.treeUri,
                                item.docId, dest, 0);
                            sources.add(dest);
                        } else if (item.uri != null) {
                            File dest = new File(base, item.name);
                            InputStream in = act
                                .getContentResolver()
                                .openInputStream(item.uri);
                            if (in == null) continue;
                            try {
                                java.io.FileOutputStream out =
                                    new java.io.FileOutputStream(dest);
                                try {
                                    byte[] buf = new byte[65536];
                                    int n;
                                    while ((n = in.read(buf)) > 0) {
                                        out.write(buf, 0, n);
                                    }
                                } finally { out.close(); }
                            } finally { in.close(); }
                            sources.add(dest);
                        }
                    }
                } catch (Exception ignored) {}
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (sources.isEmpty()) {
                            if (act.isCurrent(screen)) {
                                screen.err("Selected files could "
                                    + "not be prepared for "
                                    + "zipping.");
                            }
                            return;
                        }
                        ArchiveTools.openZipScreen(act, sources,
                            "Selected files.zip");
                    }
                });
            }
        }, "bcw-fm-zip-selected").start();
    }

    private static boolean selectionHasFolder() {
        for (Item item : selected.values()) {
            if (item.folder) return true;
        }
        return false;
    }

    private static void shareSelected(MainActivity act,
            Ui.Screen screen) {
        if (selectionHasFolder()) {
            screen.err("A folder cannot be shared directly. "
                + "Tap Zip selected first, then share the zip "
                + "file like any file.");
            return;
        }
        java.util.ArrayList<Uri> uris =
            new java.util.ArrayList<Uri>();
        for (Item item : selected.values()) {
            Uri uri = shareableUri(act, item);
            if (uri != null) uris.add(uri);
        }
        if (uris.isEmpty()) {
            screen.err("Selected files cannot be shared "
                + "directly from here.");
            return;
        }
        try {
            Intent intent;
            if (uris.size() == 1) {
                intent = new Intent(Intent.ACTION_SEND);
                intent.putExtra(Intent.EXTRA_STREAM, uris.get(0));
            } else {
                intent = new Intent(Intent.ACTION_SEND_MULTIPLE);
                intent.putParcelableArrayListExtra(
                    Intent.EXTRA_STREAM, uris);
            }
            intent.setType("*/*");
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            act.startActivity(Intent.createChooser(intent,
                "Share selected files"));
        } catch (Exception e) {
            screen.err("No app found to share selected files.");
        }
    }

    private static Ui.Screen sendSelectedScreen(
            final MainActivity act, final Ui.Screen listScreen) {
        final Ui.Screen screen = new Ui.Screen(act,
            "Send selected");
        screen.line(selected.size() + " selected");
        screen.placeStatus();
        NativeTools.backButton(screen);
        if (selectionHasFolder()) {
            screen.hint("A folder cannot be sent directly. "
                + "Zip selected first, then send the zip file "
                + "like any file.");
        } else {
            if (sendToPublicChat != null) {
                screen.button("Send selected to Public Chat",
                    android.R.drawable.ic_menu_send,
                    new Ui.Action() {
                        public void run() {
                            sendSelected(act, listScreen,
                                sendToPublicChat);
                        }
                    });
            }
            if (sendToAdminTeam != null) {
                screen.button("Send selected to Admin team",
                    android.R.drawable.ic_menu_send,
                    new Ui.Action() {
                        public void run() {
                            sendSelected(act, listScreen,
                                sendToAdminTeam);
                        }
                    });
            }
        }
        NativeTools.backButton(screen);
        return screen;
    }

    private static void sendSelected(MainActivity act,
            Ui.Screen listScreen, SendCallback callback) {
        List<Item> items = new ArrayList<Item>(selected.values());
        for (Item item : items) {
            sendItem(act, listScreen, item, callback, "");
        }
    }

    private static Ui.Screen confirmDeleteSelected(
            final MainActivity act, final Ui.Screen listScreen) {
        final Ui.Screen screen = new Ui.Screen(act,
            "Delete selected");
        screen.line("Delete " + selected.size()
            + " selected items? This cannot be undone. "
            + "Folders will be deleted with everything inside.");
        screen.placeStatus();
        screen.button("Yes, delete selected",
            android.R.drawable.ic_menu_delete, new Ui.Action() {
                public void run() {
                    final List<Item> items =
                        new ArrayList<Item>(selected.values());
                    screen.info("Deleting, please wait");
                    new Thread(new Runnable() {
                        public void run() {
                            int done = 0;
                            for (Item item : items) {
                                try {
                                    deleteItem(act, item);
                                    done++;
                                } catch (Exception ignored) {}
                            }
                            final int count = done;
                            act.runOnUiThread(new Runnable() {
                                public void run() {
                                    selected.clear();
                                    act.navBack();
                                    if (selectionRerender != null) {
                                        selectionRerender.run();
                                    }
                                    act.announceCurrent("Deleted "
                                        + count + " selected "
                                        + "items.");
                                }
                            });
                        }
                    }, "bcw-fm-delete-selected").start();
                }
            });
        screen.button("Cancel, keep selected",
            android.R.drawable.ic_menu_close_clear_cancel,
            new Ui.Action() {
                public void run() { act.navBack(); }
            });
        return screen;
    }

    private static boolean isMedia(Item item) {
        return !item.folder && (MediaPlayer.isAudioName(item.name)
            || MediaPlayer.isVideoName(item.name)
            || item.mime.startsWith("audio/")
            || item.mime.startsWith("video/"));
    }

    private static List<Playlists.Entry> mediaQueue(
            MainActivity act, List<Item> context) {
        List<Playlists.Entry> out =
            new ArrayList<Playlists.Entry>();
        if (context == null) return out;
        for (Item item : context) {
            if (isMedia(item)) {
                out.add(new Playlists.Entry(
                    playableUri(act, item), item.name));
            }
        }
        return out;
    }

    /** All audio/video inside a folder, in name order. */
    private static List<Playlists.Entry> folderMedia(
            final MainActivity act, final Item folder,
            final Ui.Screen screen, final boolean play) {
        screen.info("Looking inside " + folder.name
            + ", please wait");
        new Thread(new Runnable() {
            public void run() {
                final List<Playlists.Entry> entries =
                    new ArrayList<Playlists.Entry>();
                try {
                    File dir = folder.path == null ? null
                        : new File(folder.path);
                    if (dir != null && dir.isDirectory()) {
                        collectFileMedia(dir, entries, 0);
                    } else if (folder.treeUri != null
                            && folder.docId != null) {
                        collectSafMedia(act, folder.treeUri,
                            folder.docId, entries, 0);
                    }
                } catch (Exception ignored) {}
                Collections.sort(entries,
                    new Comparator<Playlists.Entry>() {
                        public int compare(Playlists.Entry a,
                                Playlists.Entry b) {
                            return a.name.compareToIgnoreCase(b.name);
                        }
                    });
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (entries.isEmpty()) {
                            if (act.isCurrent(screen)) {
                                screen.err("No audio or video "
                                    + "file inside " + folder.name
                                    + ".");
                            }
                            return;
                        }
                        if (play) {
                            MediaPlayer.openQueue(act, entries, 0,
                                "Folder " + folder.name);
                        } else {
                            Playlists.openAdd(act, entries,
                                "folder " + folder.name);
                        }
                    }
                });
            }
        }, "bcw-fm-folder-media").start();
        return null;
    }

    private static void collectFileMedia(File dir,
            List<Playlists.Entry> out, int depth) {
        if (depth > 8 || out.size() >= 2000) return;
        File[] children = dir.listFiles();
        if (children == null) return;
        java.util.Arrays.sort(children,
            new Comparator<File>() {
                public int compare(File a, File b) {
                    return a.getName().compareToIgnoreCase(
                        b.getName());
                }
            });
        for (File child : children) {
            if (child.isDirectory()) {
                collectFileMedia(child, out, depth + 1);
            } else if (MediaPlayer.isAudioName(child.getName())
                    || MediaPlayer.isVideoName(child.getName())) {
                out.add(new Playlists.Entry(Uri.fromFile(child),
                    child.getName()));
            }
        }
    }

    private static void collectSafMedia(MainActivity act,
            Uri treeUri, String docId,
            List<Playlists.Entry> out, int depth) {
        if (depth > 8 || out.size() >= 2000) return;
        Cursor cursor = null;
        try {
            Uri children = DocumentsContract
                .buildChildDocumentsUriUsingTree(treeUri, docId);
            cursor = act.getContentResolver().query(children,
                new String[]{
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE},
                null, null, null);
            if (cursor == null) return;
            List<String[]> rows = new ArrayList<String[]>();
            while (cursor.moveToNext()) {
                rows.add(new String[]{cursor.getString(0),
                    cursor.getString(1), cursor.getString(2)});
            }
            Collections.sort(rows, new Comparator<String[]>() {
                public int compare(String[] a, String[] b) {
                    String an = a[1] == null ? "" : a[1];
                    String bn = b[1] == null ? "" : b[1];
                    return an.compareToIgnoreCase(bn);
                }
            });
            for (String[] row : rows) {
                String name = row[1] == null ? "Unnamed" : row[1];
                String mime = row[2] == null ? "" : row[2];
                if (DocumentsContract.Document.MIME_TYPE_DIR
                        .equals(mime)) {
                    collectSafMedia(act, treeUri, row[0], out,
                        depth + 1);
                } else if (MediaPlayer.isAudioName(name)
                        || MediaPlayer.isVideoName(name)
                        || mime.startsWith("audio/")
                        || mime.startsWith("video/")) {
                    out.add(new Playlists.Entry(DocumentsContract
                        .buildDocumentUriUsingTree(treeUri, row[0]),
                        name));
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (cursor != null) cursor.close();
        }
    }

    /** Long-press options for one file or folder. Only
     *  applicable actions show. A folder cannot be sent or
     *  shared directly (owner correction 2026-12-22): Zip
     *  this folder first, then send the zip file like any
     *  file. No Send-folder-as-Zip options. */
    private static Ui.Screen optionsScreen(final MainActivity act,
            final Item item) {
        return optionsScreen(act, item, null);
    }

    private static Ui.Screen optionsScreen(final MainActivity act,
            final Item item, final List<Item> context) {
        final Ui.Screen screen = new Ui.Screen(act, item.name);
        screen.line(itemLabel(item));
        screen.placeStatus();
        NativeTools.backButton(screen);
        final boolean marked = selected.containsKey(item.key());
        screen.button((marked ? "Unselect, " : "Select, ")
                + item.name,
            android.R.drawable.checkbox_on_background,
            new Ui.Action() {
                public void run() {
                    toggleSelected(act, screen, item);
                    act.navBack();
                }
            });
        if (item.folder) {
            screen.button("Open folder, " + item.name,
                android.R.drawable.ic_menu_myplaces,
                new Ui.Action() {
                    public void run() {
                        openItem(act, screen, item, context);
                    }
                });
            screen.button("Play folder, " + item.name,
                android.R.drawable.ic_media_play, new Ui.Action() {
                    public void run() {
                        folderMedia(act, item, screen, true);
                    }
                });
            screen.button("Add folder to playlist, " + item.name,
                android.R.drawable.ic_menu_add, new Ui.Action() {
                    public void run() {
                        folderMedia(act, item, screen, false);
                    }
                });
            screen.button("Zip this folder, " + item.name,
                android.R.drawable.ic_menu_save, new Ui.Action() {
                    public void run() { zipItem(act, screen, item); }
                });
            screen.hint("A folder cannot be sent directly. "
                + "Zip this folder first, then send the zip "
                + "file like any file.");
        } else {
            screen.button("Open, " + item.name,
                android.R.drawable.ic_menu_view, new Ui.Action() {
                    public void run() {
                        openItem(act, screen, item, context);
                    }
                });
            if (isMedia(item)) {
                screen.button("Play, " + item.name,
                    android.R.drawable.ic_media_play,
                    new Ui.Action() {
                        public void run() {
                            openItem(act, screen, item, context);
                        }
                    });
                screen.button("Add to playlist, " + item.name,
                    android.R.drawable.ic_menu_add,
                    new Ui.Action() {
                        public void run() {
                            List<Playlists.Entry> one =
                                new ArrayList<Playlists.Entry>();
                            one.add(new Playlists.Entry(
                                playableUri(act, item), item.name));
                            Playlists.openAdd(act, one, item.name);
                        }
                    });
            }
            if (ArchiveTools.isArchiveName(item.name)) {
                screen.button("Extract here, " + item.name,
                    android.R.drawable.ic_menu_save,
                    new Ui.Action() {
                        public void run() {
                            extractHere(act, screen, item);
                        }
                    });
            } else {
                screen.button("Zip this file, " + item.name,
                    android.R.drawable.ic_menu_save,
                    new Ui.Action() {
                        public void run() {
                            zipItem(act, screen, item);
                        }
                    });
            }
            screen.button("Share, " + item.name,
                android.R.drawable.ic_menu_share, new Ui.Action() {
                    public void run() { shareItem(act, screen, item); }
                });
            if (sendToPublicChat != null) {
                screen.button("Send to Public Chat, " + item.name,
                    android.R.drawable.ic_menu_send,
                    new Ui.Action() {
                        public void run() {
                            sendItem(act, screen, item,
                                sendToPublicChat, "Public Chat");
                        }
                    });
            }
            if (sendToAdminTeam != null) {
                screen.button("Send to Admin team, " + item.name,
                    android.R.drawable.ic_menu_send,
                    new Ui.Action() {
                        public void run() {
                            sendItem(act, screen, item,
                                sendToAdminTeam, "Admin team");
                        }
                    });
            }
        }
        screen.button("Rename, " + item.name,
            android.R.drawable.ic_menu_edit, new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return renameScreen(act, item);
                        }
                    });
                }
            });
        screen.button("Delete, " + item.name,
            android.R.drawable.ic_menu_delete, new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return confirmDelete(act, item);
                        }
                    });
                }
            });
        screen.button("Details, " + item.name,
            android.R.drawable.ic_menu_info_details,
            new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return detailsScreen(act, item);
                        }
                    });
                }
            });
        NativeTools.backButton(screen);
        return screen;
    }

    /** Extract an archive into its own folder here when the
     *  archive is a real file in a writable folder; otherwise
     *  the normal Extract screen (Downloads, BCW Extracted). */
    private static void extractHere(final MainActivity act,
            final Ui.Screen screen, final Item item) {
        final File file = existingFile(item);
        File parent = file == null ? null : file.getParentFile();
        if (file == null || parent == null || !parent.canWrite()) {
            openItem(act, screen, item);
            return;
        }
        final File dest = new File(parent,
            stripExtension(item.name));
        screen.info("Extracting " + item.name + " here, "
            + "please wait");
        new Thread(new Runnable() {
            public void run() {
                try {
                    final int count = ArchiveTools.unzip(file,
                        dest, null, null);
                    ArchiveTools.scanFile(act, dest);
                    act.runOnUiThread(new Runnable() {
                        public void run() {
                            if (act.isCurrent(screen)) {
                                screen.ok("Extracted " + count
                                    + (count == 1 ? " file" : " files")
                                    + " into folder "
                                    + dest.getName() + " here.");
                            }
                            act.announceCurrent("Extracted "
                                + item.name + " here.");
                        }
                    });
                } catch (final Exception e) {
                    act.runOnUiThread(new Runnable() {
                        public void run() {
                            if (act.isCurrent(screen)) {
                                screen.err(e.getMessage() != null
                                        && e.getMessage().length()
                                            < 220
                                    ? e.getMessage()
                                    : item.name
                                        + " could not be extracted "
                                        + "here. It may need a "
                                        + "password; open it to "
                                        + "extract with password.");
                            }
                        }
                    });
                }
            }
        }, "bcw-fm-extract").start();
    }

    private static void shareItem(MainActivity act,
            Ui.Screen screen, Item item) {
        Uri uri = shareableUri(act, item);
        if (uri == null) {
            screen.err(item.name + " cannot be shared directly "
                + "from this folder. Copy it to Downloads first, "
                + "or open it and share from there.");
            return;
        }
        try {
            Intent intent = new Intent(Intent.ACTION_SEND);
            intent.setType(item.mime == null || item.mime.isEmpty()
                || item.mime.endsWith("/*")
                ? mimeForName(item.name) : item.mime);
            intent.putExtra(Intent.EXTRA_STREAM, uri);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            act.startActivity(Intent.createChooser(intent,
                "Share " + item.name));
        } catch (Exception e) {
            screen.err("No app found to share " + item.name + ".");
        }
    }

    private static void sendItem(MainActivity act, Ui.Screen screen,
            Item item, SendCallback callback, String where) {
        if (callback == null) {
            screen.err("Sending files to " + where + " from File "
                + "Manager is not connected yet. Open " + where
                + " and use Attach there for now.");
            return;
        }
        Uri uri = shareableUri(act, item);
        if (uri == null) uri = item.uri;
        callback.send(act, uri, item.name,
            item.mime == null || item.mime.isEmpty()
                ? mimeForName(item.name) : item.mime);
    }

    private static void zipItem(final MainActivity act,
            final Ui.Screen screen, final Item item) {
        // Folder with a real path: zip the folder itself
        // (optional password on the Zip screen).
        if (item.folder && item.path != null
                && !item.path.isEmpty()) {
            File dir = new File(item.path);
            if (dir.isDirectory()) {
                List<File> sources = new ArrayList<File>();
                sources.add(dir);
                ArchiveTools.openZipScreen(act, sources,
                    item.name + ".zip");
                return;
            }
        }
        File file = existingFile(item);
        if (file != null) {
            List<File> sources = new ArrayList<File>();
            sources.add(file);
            ArchiveTools.openZipScreen(act, sources,
                stripExtension(item.name) + ".zip");
            return;
        }
        if (item.folder && item.treeUri != null) {
            // Chosen (SAF) folder: copy it into cache first,
            // then the same Zip screen with optional password.
            screen.info("Preparing folder " + item.name
                + " to zip, please wait");
            new Thread(new Runnable() {
                public void run() {
                    try {
                        File base = new File(act.getCacheDir(),
                            "bcw-zip-folder-"
                                + System.currentTimeMillis());
                        File dest = new File(base, item.name);
                        dest.mkdirs();
                        copySafTree(act, item.treeUri, item.docId,
                            dest, 0);
                        final List<File> sources =
                            new ArrayList<File>();
                        sources.add(dest);
                        act.runOnUiThread(new Runnable() {
                            public void run() {
                                ArchiveTools.openZipScreen(act,
                                    sources, item.name + ".zip");
                            }
                        });
                    } catch (Exception e) {
                        act.runOnUiThread(new Runnable() {
                            public void run() {
                                if (act.isCurrent(screen)) {
                                    screen.err("Folder " + item.name
                                        + " could not be prepared "
                                        + "for zipping.");
                                }
                            }
                        });
                    }
                }
            }, "bcw-fm-zip-folder").start();
            return;
        }
        screen.info("Preparing " + item.name + " to zip, "
            + "please wait");
        new Thread(new Runnable() {
            public void run() {
                try {
                    final File copied = ArchiveTools
                        .copyUriToCache(act, item.uri, item.name);
                    act.runOnUiThread(new Runnable() {
                        public void run() {
                            List<File> sources =
                                new ArrayList<File>();
                            sources.add(copied);
                            ArchiveTools.openZipScreen(act, sources,
                                stripExtension(item.name) + ".zip");
                        }
                    });
                } catch (Exception e) {
                    act.runOnUiThread(new Runnable() {
                        public void run() {
                            if (act.isCurrent(screen)) {
                                screen.err(item.name
                                    + " could not be prepared "
                                    + "for zipping.");
                            }
                        }
                    });
                }
            }
        }, "bcw-fm-zip").start();
    }

    private static void copySafTree(MainActivity act, Uri treeUri,
            String docId, File destDir, int depth)
            throws Exception {
        if (depth > 8) return;
        Cursor cursor = null;
        try {
            Uri children = DocumentsContract
                .buildChildDocumentsUriUsingTree(treeUri, docId);
            cursor = act.getContentResolver().query(children,
                new String[]{
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE},
                null, null, null);
            if (cursor == null) return;
            List<String[]> rows = new ArrayList<String[]>();
            while (cursor.moveToNext()) {
                rows.add(new String[]{cursor.getString(0),
                    cursor.getString(1), cursor.getString(2)});
            }
            for (String[] row : rows) {
                String name = row[1] == null ? "Unnamed" : row[1];
                name = name.replaceAll("[/\\\\]", "_");
                String mime = row[2] == null ? "" : row[2];
                if (DocumentsContract.Document.MIME_TYPE_DIR
                        .equals(mime)) {
                    File sub = new File(destDir, name);
                    sub.mkdirs();
                    copySafTree(act, treeUri, row[0], sub,
                        depth + 1);
                } else {
                    Uri docUri = DocumentsContract
                        .buildDocumentUriUsingTree(treeUri, row[0]);
                    InputStream in = act.getContentResolver()
                        .openInputStream(docUri);
                    if (in == null) continue;
                    try {
                        java.io.FileOutputStream out =
                            new java.io.FileOutputStream(
                                new File(destDir, name));
                        try {
                            byte[] buf = new byte[65536];
                            int n;
                            while ((n = in.read(buf)) > 0) {
                                out.write(buf, 0, n);
                            }
                        } finally { out.close(); }
                    } finally { in.close(); }
                }
            }
        } finally {
            if (cursor != null) cursor.close();
        }
    }

    private static String stripExtension(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private static Ui.Screen detailsScreen(
            final MainActivity act, final Item item) {
        final Ui.Screen screen = new Ui.Screen(act, "Details");
        screen.line("Name: " + item.name);
        if (item.folder) {
            final TextView folderLine = screen.line(
                "Counting items in this folder, please wait");
            new Thread(new Runnable() {
                public void run() {
                    long[] totals = folderTotals(act, item);
                    final String text = "Items in folder: "
                        + totals[0] + ". Total size: "
                        + fmtSize(totals[1]) + ".";
                    act.runOnUiThread(new Runnable() {
                        public void run() {
                            folderLine.setText(text);
                        }
                    });
                }
            }, "bcw-fm-details").start();
        }
        screen.line("Type: " + typeWords(item)
            + (item.mime == null || item.mime.isEmpty()
                ? "" : ", " + item.mime));
        if (item.size >= 0) {
            screen.line("Size: " + fmtSize(item.size)
                + ", " + item.size + " bytes");
        }
        if (item.durationMs > 0) {
            screen.line("Duration: "
                + MediaPlayer.spokenClock(item.durationMs));
        }
        if (item.modified > 0) {
            screen.line("Modified: " + fmtDate(item.modified));
        }
        if (item.path != null && !item.path.isEmpty()) {
            int slash = item.path.lastIndexOf('/');
            screen.line("Folder: " + (slash > 0
                ? item.path.substring(0, slash) : item.path));
            screen.line("Full path: " + item.path);
        }
        NativeTools.backButton(screen);
        return screen;
    }

    /** [item count, total bytes] inside a folder. */
    private static long[] folderTotals(MainActivity act,
            Item item) {
        long[] totals = new long[]{0, 0};
        File dir = item.path == null ? null : new File(item.path);
        if (dir != null && dir.isDirectory()) {
            addFileTotals(dir, totals, 0);
        } else if (item.treeUri != null && item.docId != null) {
            addSafTotals(act, item.treeUri, item.docId, totals, 0);
        }
        return totals;
    }

    private static void addFileTotals(File dir, long[] totals,
            int depth) {
        if (depth > 10) return;
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File child : children) {
            totals[0]++;
            if (child.isDirectory()) {
                addFileTotals(child, totals, depth + 1);
            } else {
                totals[1] += Math.max(0, child.length());
            }
        }
    }

    private static void addSafTotals(MainActivity act, Uri treeUri,
            String docId, long[] totals, int depth) {
        if (depth > 10) return;
        Cursor cursor = null;
        try {
            Uri children = DocumentsContract
                .buildChildDocumentsUriUsingTree(treeUri, docId);
            cursor = act.getContentResolver().query(children,
                new String[]{
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                    DocumentsContract.Document.COLUMN_SIZE},
                null, null, null);
            if (cursor == null) return;
            List<String[]> rows = new ArrayList<String[]>();
            while (cursor.moveToNext()) {
                rows.add(new String[]{cursor.getString(0),
                    cursor.getString(1),
                    cursor.isNull(2) ? "0"
                        : String.valueOf(cursor.getLong(2))});
            }
            for (String[] row : rows) {
                totals[0]++;
                if (DocumentsContract.Document.MIME_TYPE_DIR
                        .equals(row[1])) {
                    addSafTotals(act, treeUri, row[0], totals,
                        depth + 1);
                } else {
                    try {
                        totals[1] += Long.parseLong(row[2]);
                    } catch (Exception ignored) {}
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (cursor != null) cursor.close();
        }
    }

    // ---------- rename / delete ----------
    private static Ui.Screen renameScreen(final MainActivity act,
            final Item item) {
        final Ui.Screen screen = new Ui.Screen(act,
            item.folder ? "Rename folder" : "Rename file");
        screen.line("Current name: " + item.name);
        final EditText nameField = screen.field("New name",
            Ui.INPUT_TEXT);
        nameField.setText(item.name);
        nameField.setSelection(item.name.length());
        screen.placeStatus();
        screen.button("Save new name",
            android.R.drawable.ic_menu_save, new Ui.Action() {
                public void run() {
                    final String name =
                        NativeTools.textOf(nameField).trim();
                    if (!validName(screen, name)) return;
                    if (name.equals(item.name)) {
                        screen.err("The name is the same. "
                            + "Type a new name.");
                        return;
                    }
                    runOp(act, screen, "Renaming, please wait",
                        true, new Op() {
                            public String run() throws Exception {
                                renameItem(act, item, name);
                                return "Renamed to " + name;
                            }
                        });
                }
            });
        NativeTools.backButton(screen);
        return screen;
    }

    private static void renameItem(MainActivity act, Item item,
            String name) throws Exception {
        if (item.treeUri != null && item.docId != null) {
            Uri docUri = DocumentsContract
                .buildDocumentUriUsingTree(item.treeUri, item.docId);
            Uri renamed = DocumentsContract.renameDocument(
                act.getContentResolver(), docUri, name);
            if (renamed == null) {
                throw new Exception("This could not be renamed "
                    + "here. The folder may be read-only.");
            }
            return;
        }
        File file = item.path == null ? null : new File(item.path);
        if (file != null && file.exists()
                && (item.uri == null
                    || !"content".equals(item.uri.getScheme())
                    || file.canWrite())) {
            File dest = new File(file.getParentFile(), name);
            if (dest.exists()) {
                throw new Exception("A file with that name "
                    + "already exists in this folder.");
            }
            if (!file.renameTo(dest)) {
                throw new Exception("This could not be renamed "
                    + "here. Android may protect this folder.");
            }
            ArchiveTools.scanFile(act, dest);
            return;
        }
        if (item.uri != null
                && "content".equals(item.uri.getScheme())) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            int updated = act.getContentResolver().update(item.uri,
                values, null, null);
            if (updated <= 0) {
                throw new Exception("This could not be renamed "
                    + "here. Android may protect files made by "
                    + "other apps.");
            }
            return;
        }
        throw new Exception("This could not be renamed here.");
    }

    private static Ui.Screen confirmDelete(final MainActivity act,
            final Item item) {
        final Ui.Screen screen = new Ui.Screen(act,
            item.folder ? "Delete folder" : "Delete file");
        screen.line("Delete " + item.name
            + "? This cannot be undone."
            + (item.folder
                ? " Everything inside this folder will also be "
                    + "deleted." : ""));
        screen.placeStatus();
        screen.button("Yes, delete " + item.name,
            android.R.drawable.ic_menu_delete, new Ui.Action() {
                public void run() {
                    runOp(act, screen, "Deleting, please wait",
                        true, new Op() {
                            public String run() throws Exception {
                                deleteItem(act, item);
                                return "Deleted: " + item.name;
                            }
                        });
                }
            });
        screen.button("Cancel, keep " + item.name,
            android.R.drawable.ic_menu_close_clear_cancel,
            new Ui.Action() {
                public void run() { act.navBack(); }
            });
        return screen;
    }

    private static void deleteItem(MainActivity act, Item item)
            throws Exception {
        if (item.treeUri != null && item.docId != null) {
            Uri docUri = DocumentsContract
                .buildDocumentUriUsingTree(item.treeUri, item.docId);
            if (!DocumentsContract.deleteDocument(
                    act.getContentResolver(), docUri)) {
                throw new Exception("Android did not delete it. "
                    + "It may be protected.");
            }
            return;
        }
        File file = item.path == null ? null : new File(item.path);
        if (file != null && file.exists()
                && (item.uri == null
                    || !"content".equals(item.uri.getScheme()))) {
            if (!deleteRecursive(file)) {
                throw new Exception("This could not be deleted "
                    + "here. Android may protect this folder.");
            }
            return;
        }
        if (item.uri != null
                && "content".equals(item.uri.getScheme())) {
            try {
                int deleted = act.getContentResolver().delete(
                    item.uri, null, null);
                if (deleted <= 0) {
                    throw new Exception("Android did not delete "
                        + "it. It may belong to another app.");
                }
            } catch (RecoverableSecurityException e) {
                // Android 10+: ask the member to allow deleting
                // another app's file, in Android's own dialog.
                if (Build.VERSION.SDK_INT >= 29) {
                    try {
                        e.getUserAction().getActionIntent().send();
                        throw new Exception("Android is asking "
                            + "for permission to delete "
                            + item.name + ". Tap Allow in "
                            + "Android's dialog, then check the "
                            + "list again.");
                    } catch (Exception sendFailed) {
                        if (sendFailed.getMessage() != null
                                && sendFailed.getMessage()
                                    .startsWith("Android is")) {
                            throw sendFailed;
                        }
                        throw new Exception("Android did not "
                            + "delete it. It may belong to "
                            + "another app.");
                    }
                }
                throw e;
            }
            return;
        }
        if (file != null && file.exists()) {
            if (!deleteRecursive(file)) {
                throw new Exception("This could not be deleted "
                    + "here.");
            }
            return;
        }
        throw new Exception("This file was not found. It may "
            + "already be deleted.");
    }

    private static boolean deleteRecursive(File file) {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) deleteRecursive(child);
            }
        }
        return file.delete();
    }

    private static boolean validName(Ui.Screen screen, String name) {
        if (name.isEmpty()) {
            screen.err("Write a name first.");
            return false;
        }
        if (name.contains("/") || name.contains("\\")) {
            screen.err("A name cannot contain a slash. "
                + "Please write a simple name.");
            return false;
        }
        return true;
    }

    /** Run a write op off-thread; success pops back twice (past
     *  the options screen) and announces on the list. */
    private static void runOp(final MainActivity act,
            final Ui.Screen screen, String working,
            final boolean popTwice, final Op op) {
        screen.info(working);
        new Thread(new Runnable() {
            public void run() {
                try {
                    final String done = op.run();
                    act.runOnUiThread(new Runnable() {
                        public void run() {
                            act.navPop();
                            if (popTwice) act.navPop();
                            act.announceCurrent(done);
                        }
                    });
                } catch (final Exception ex) {
                    act.runOnUiThread(new Runnable() {
                        public void run() {
                            if (act.isCurrent(screen)) {
                                String msg = ex.getMessage();
                                screen.err(msg != null
                                        && !msg.isEmpty()
                                        && msg.length() < 220
                                    ? msg
                                    : "This could not be done "
                                        + "here.");
                            }
                        }
                    });
                }
            }
        }, "bcw-fm-op").start();
    }

    // ================= folder browsing =================
    private static void openFolder(final MainActivity act,
            final File folder, final String title) {
        act.navShow(new Ui.Factory() {
            public Ui.Screen create() {
                return listScreen(act, "folder", title, folder);
            }
        });
    }

    private static List<Item> loadFolder(File folder) {
        List<Item> out = new ArrayList<Item>();
        File[] children = folder.listFiles();
        if (children == null) return out;
        for (File child : children) {
            Item item = new Item();
            item.name = child.getName();
            item.path = child.getAbsolutePath();
            item.folder = child.isDirectory();
            item.size = child.isDirectory() ? -1 : child.length();
            item.modified = child.lastModified();
            item.mime = child.isDirectory() ? ""
                : mimeForName(child.getName());
            item.uri = Uri.fromFile(child);
            out.add(item);
        }
        return out;
    }

    private static Ui.Screen createFolder(final MainActivity act,
            final File parent, final String parentName) {
        final Ui.Screen screen =
            new Ui.Screen(act, "Create new folder");
        screen.line("New folder inside " + parentName + ".");
        final EditText nameField = screen.field("New folder name",
            Ui.INPUT_TEXT);
        screen.placeStatus();
        screen.button("Create folder",
            android.R.drawable.ic_menu_add, new Ui.Action() {
                public void run() {
                    final String name =
                        NativeTools.textOf(nameField).trim();
                    if (!validName(screen, name)) return;
                    runOp(act, screen, "Creating folder, "
                        + "please wait", false, new Op() {
                            public String run() throws Exception {
                                File dir = new File(parent, name);
                                if (dir.exists()) {
                                    throw new Exception("A folder "
                                        + "or file with that name "
                                        + "already exists here.");
                                }
                                if (!dir.mkdirs()) {
                                    throw new Exception("The "
                                        + "folder could not be "
                                        + "created here. Android "
                                        + "may protect this "
                                        + "folder.");
                                }
                                return "Folder created: " + name;
                            }
                        });
                }
            });
        NativeTools.backButton(screen);
        return screen;
    }

    // ---------- SAF chosen folder (kept from before) ----------
    private static Uri savedTree(MainActivity act) {
        String raw = ApiClient.pref(act, PREF_TREE);
        if (raw.isEmpty()) return null;
        Uri uri = Uri.parse(raw);
        try {
            for (android.content.UriPermission perm
                    : act.getContentResolver()
                        .getPersistedUriPermissions()) {
                if (perm.getUri().equals(uri)
                        && perm.isReadPermission()) {
                    return uri;
                }
            }
        } catch (Exception ignored) {}
        return null;
    }

    /** Result of the SAF folder picker (MainActivity REQ_TREE). */
    public static void handleTreeResult(final MainActivity act,
            int resultCode, Intent data) {
        if (resultCode != android.app.Activity.RESULT_OK
                || data == null || data.getData() == null) {
            act.announceCurrent("Folder not chosen. Tap Choose a "
                + "folder or a quick location to try again.");
            return;
        }
        final Uri treeUri = data.getData();
        int flags = data.getFlags()
            & (Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        try {
            act.getContentResolver().takePersistableUriPermission(
                treeUri, flags);
        } catch (Exception ignored) {}
        ApiClient.putPref(act, PREF_TREE, treeUri.toString());
        browseRoot(act, treeUri);
    }

    private static void browseRoot(final MainActivity act,
            final Uri treeUri) {
        act.navShow(new Ui.Factory() {
            public Ui.Screen create() {
                String rootId;
                try {
                    rootId = DocumentsContract
                        .getTreeDocumentId(treeUri);
                } catch (Exception e) {
                    rootId = "";
                }
                return browse(act, treeUri, rootId, "Folder", true);
            }
        });
    }

    private static Ui.Screen browse(final MainActivity act,
            final Uri treeUri, final String docId,
            final String folderName, final boolean isRoot) {
        final Ui.Screen screen = new Ui.Screen(act, folderName);
        NativeTools.backButton(screen);
        final TextView countLine =
            screen.line("Loading folder, please wait");
        final EditText search = screen.field(
            "Search in this folder", Ui.INPUT_TEXT,
            "Type part of a file or folder name.");
        screen.hint("Tap a file to open it. Long press a file "
            + "for Share, Rename, Delete, Details, Zip and more.");
        screen.placeStatus();
        final LinearLayout listBox = new LinearLayout(act);
        listBox.setOrientation(LinearLayout.VERTICAL);
        screen.add(listBox, 4);
        attachSelectionBar(act, screen);
        final List<Item> items = new ArrayList<Item>();
        final int[] shownLimit = {PAGE_SIZE};
        final String[] sort = {sortMode(act)};

        final Runnable render = new Runnable() {
            public void run() {
                String query = NativeTools.textOf(search).trim()
                    .toLowerCase(Locale.ENGLISH);
                List<Item> shown = new ArrayList<Item>();
                for (Item item : items) {
                    if (query.isEmpty()
                            || item.name.toLowerCase(Locale.ENGLISH)
                                .contains(query)) {
                        shown.add(item);
                    }
                }
                sortItems(shown, sort[0]);
                renderItems(act, screen, listBox, shown,
                    shownLimit, countLine,
                    query.isEmpty() ? "Folder " + folderName
                        : "Search in " + folderName);
            }
        };
        final Runnable load = new Runnable() {
            public void run() {
                new Thread(new Runnable() {
                    public void run() {
                        final List<Item> loaded =
                            new ArrayList<Item>();
                        String error = "";
                        Cursor cursor = null;
                        try {
                            Uri children = DocumentsContract
                                .buildChildDocumentsUriUsingTree(
                                    treeUri, docId);
                            cursor = act.getContentResolver().query(
                                children, new String[]{
                                    DocumentsContract.Document
                                        .COLUMN_DOCUMENT_ID,
                                    DocumentsContract.Document
                                        .COLUMN_DISPLAY_NAME,
                                    DocumentsContract.Document
                                        .COLUMN_MIME_TYPE,
                                    DocumentsContract.Document
                                        .COLUMN_SIZE,
                                    DocumentsContract.Document
                                        .COLUMN_LAST_MODIFIED,
                                }, null, null, null);
                            if (cursor != null) {
                                while (cursor.moveToNext()) {
                                    Item item = new Item();
                                    item.docId = cursor.getString(0);
                                    item.treeUri = treeUri;
                                    item.name = cursor.getString(1);
                                    if (item.name == null
                                            || item.name.isEmpty()) {
                                        item.name = "Unnamed";
                                    }
                                    item.mime = cursor.getString(2);
                                    if (item.mime == null) {
                                        item.mime = "";
                                    }
                                    item.folder = DocumentsContract
                                        .Document.MIME_TYPE_DIR
                                        .equals(item.mime);
                                    item.size = cursor.isNull(3)
                                        ? -1 : cursor.getLong(3);
                                    item.modified = cursor.isNull(4)
                                        ? 0 : cursor.getLong(4);
                                    item.uri = DocumentsContract
                                        .buildDocumentUriUsingTree(
                                            treeUri, item.docId);
                                    loaded.add(item);
                                }
                            }
                        } catch (Exception ex) {
                            error = "This folder could not be "
                                + "opened. Its permission may "
                                + "have been removed. Go Back and "
                                + "choose the folder again.";
                        } finally {
                            if (cursor != null) cursor.close();
                        }
                        final String err = error;
                        act.runOnUiThread(new Runnable() {
                            public void run() {
                                items.clear();
                                items.addAll(loaded);
                                if (!err.isEmpty()) {
                                    countLine.setText(err);
                                    if (act.isCurrent(screen)) {
                                        screen.err(err);
                                    }
                                    listBox.removeAllViews();
                                    return;
                                }
                                render.run();
                            }
                        });
                    }
                }, "bcw-fm-saf").start();
            }
        };
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a,
                    int b, int c) {}
            public void onTextChanged(CharSequence s, int a,
                    int b, int c) {}
            public void afterTextChanged(Editable s) {
                shownLimit[0] = PAGE_SIZE;
                render.run();
            }
        });
        screen.subheading("Folder actions");
        final String[][] sortDefs = {
            {"name", "Sort by name"},
            {"date", "Sort by date, newest first"},
            {"size", "Sort by size, largest first"},
        };
        final Button[] sortBtns = new Button[3];
        for (int i = 0; i < sortDefs.length; i++) {
            final String mode = sortDefs[i][0];
            final String label = sortDefs[i][1];
            sortBtns[i] = screen.button(
                label + (mode.equals(sort[0]) ? ", selected" : ""),
                android.R.drawable.ic_menu_sort_alphabetically,
                new Ui.Action() {
                    public void run() {
                        sort[0] = mode;
                        ApiClient.putPref(act, PREF_SORT, mode);
                        for (int j = 0; j < sortDefs.length; j++) {
                            Ui.relabel(sortBtns[j], sortDefs[j][1]
                                + (sortDefs[j][0].equals(mode)
                                    ? ", selected" : ""));
                        }
                        render.run();
                        screen.announce(label + ". "
                            + countLine.getText());
                    }
                });
        }
        screen.button("Create new folder in " + folderName,
            android.R.drawable.ic_menu_add, new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return createSafFolder(act, treeUri,
                                docId, folderName);
                        }
                    });
                }
            });
        if (!isRoot) {
            final Item self = new Item();
            self.name = folderName;
            self.folder = true;
            self.treeUri = treeUri;
            self.docId = docId;
            screen.button("Rename this folder, " + folderName,
                android.R.drawable.ic_menu_edit, new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return renameScreen(act, self);
                            }
                        });
                    }
                });
            screen.button("Delete this folder, " + folderName,
                android.R.drawable.ic_menu_delete,
                new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return confirmDelete(act, self);
                            }
                        });
                    }
                });
        }
        screen.button("Choose a different folder",
            android.R.drawable.ic_menu_search, new Ui.Action() {
                public void run() { act.pickFolderTree(null); }
            });
        NativeTools.backButton(screen);
        screen.onResume = new Runnable() {
            public void run() { load.run(); }
        };
        load.run();
        return screen;
    }

    private static Ui.Screen createSafFolder(
            final MainActivity act, final Uri treeUri,
            final String parentDocId, final String parentName) {
        final Ui.Screen screen =
            new Ui.Screen(act, "Create new folder");
        screen.line("New folder inside " + parentName + ".");
        final EditText nameField = screen.field("New folder name",
            Ui.INPUT_TEXT);
        screen.placeStatus();
        screen.button("Create folder",
            android.R.drawable.ic_menu_add, new Ui.Action() {
                public void run() {
                    final String name =
                        NativeTools.textOf(nameField).trim();
                    if (!validName(screen, name)) return;
                    runOp(act, screen, "Creating folder, "
                        + "please wait", false, new Op() {
                            public String run() throws Exception {
                                Uri parent = DocumentsContract
                                    .buildDocumentUriUsingTree(
                                        treeUri, parentDocId);
                                Uri created = DocumentsContract
                                    .createDocument(
                                        act.getContentResolver(),
                                        parent,
                                        DocumentsContract.Document
                                            .MIME_TYPE_DIR,
                                        name);
                                if (created == null) {
                                    throw new Exception("Folder "
                                        + "could not be created "
                                        + "here.");
                                }
                                return "Folder created: " + name;
                            }
                        });
                }
            });
        NativeTools.backButton(screen);
        return screen;
    }

    // ================= account files (kept) =================
    private static void loadAccount(final MainActivity act,
            final Ui.Screen screen, final LinearLayout box) {
        box.removeAllViews();
        box.addView(Ui.lineText(act,
            "Loading account files, please wait"));
        ApiClient.get(act, "/api/files", true,
            new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    box.removeAllViews();
                    JSONArray files = ApiClient.arr(data, "files");
                    if (files.length() == 0) {
                        files = ApiClient.arr(data, "items");
                    }
                    if (files.length() == 0) {
                        box.addView(Ui.lineText(act,
                            "No files in your account yet."));
                        return;
                    }
                    box.addView(Ui.lineText(act,
                        "Files in my account, total "
                        + files.length()
                        + (files.length() == 1
                            ? " file" : " files")));
                    for (int i = 0; i < files.length(); i++) {
                        JSONObject f = files.optJSONObject(i);
                        if (f == null) continue;
                        final String id = ApiClient.s(f, "id");
                        String name = ApiClient.s(f, "name");
                        if (name.isEmpty()) name = "File";
                        final String fileName = name;
                        long size = f.optLong("size", -1);
                        String label = name + ", account file"
                            + (size >= 0
                                ? ", " + fmtSize(size) : "");
                        String created = ApiClient.fmtDate(
                            ApiClient.s(f, "createdAt"));
                        if (!created.isEmpty()) {
                            label += ", " + created;
                        }
                        TextView line = Ui.lineText(act, label);
                        LinearLayout.LayoutParams p =
                            new LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams
                                    .WRAP_CONTENT);
                        p.topMargin = Ui.dp(act, 10);
                        box.addView(line, p);
                        final String url = ApiClient.s(f, "url");
                        if (!url.isEmpty()) {
                            screen.buttonIn(box,
                                "Download " + fileName,
                                android.R.drawable
                                    .stat_sys_download,
                                new Ui.Action() {
                                    public void run() {
                                        try {
                                            act.startActivity(
                                                new Intent(
                                                    Intent
                                                        .ACTION_VIEW,
                                                    Uri.parse(url)));
                                        } catch (Exception ex) {
                                            screen.err("No app "
                                                + "found to "
                                                + "download "
                                                + fileName + ".");
                                        }
                                    }
                                });
                        }
                        if (!id.isEmpty()) {
                            screen.buttonIn(box,
                                "Delete " + fileName
                                    + " from my account",
                                android.R.drawable.ic_menu_delete,
                                new Ui.Action() {
                                    public void run() {
                                        act.navShow(
                                            new Ui.Factory() {
                                                public Ui.Screen
                                                        create() {
                                                    return
                                                        confirmAccountDelete(
                                                            act, screen,
                                                            box, id,
                                                            fileName);
                                                }
                                            });
                                    }
                                });
                        }
                    }
                }
                public void onError(ApiClient.ApiException e) {
                    box.removeAllViews();
                    box.addView(Ui.lineText(act, e.status == 0
                        ? "Account files need internet. You are "
                            + "offline now; device files above "
                            + "still work."
                        : "Account files could not load. "
                            + e.getMessage()));
                }
            });
    }

    private static Ui.Screen confirmAccountDelete(
            final MainActivity act, final Ui.Screen homeScreen,
            final LinearLayout box, final String id,
            final String name) {
        final Ui.Screen screen =
            new Ui.Screen(act, "Delete account file");
        screen.line("Delete " + name + " from my account? "
            + "This removes the account record.");
        screen.placeStatus();
        screen.button("Yes, delete " + name + " from my account",
            android.R.drawable.ic_menu_delete, new Ui.Action() {
                public void run() {
                    screen.info("Deleting, please wait");
                    ApiClient.call(act, "DELETE",
                        "/api/files/" + ApiClient.enc(id), null,
                        true, new ApiClient.Callback() {
                            public void onOk(JSONObject data) {
                                act.navPop();
                                loadAccount(act, homeScreen, box);
                                act.announceCurrent(
                                    "Deleted from my account: "
                                    + name);
                            }
                            public void onError(
                                    ApiClient.ApiException e) {
                                if (act.isCurrent(screen)) {
                                    screen.err(e.status == 0
                                        ? "Not deleted. Account "
                                            + "files need internet "
                                            + "and you are offline "
                                            + "now."
                                        : e.getMessage());
                                }
                            }
                        });
                }
            });
        screen.button("Cancel, keep " + name,
            android.R.drawable.ic_menu_close_clear_cancel,
            new Ui.Action() {
                public void run() { act.navBack(); }
            });
        return screen;
    }
}
