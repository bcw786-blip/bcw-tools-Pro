package __PACKAGE__;

import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * BCW Player home (owner design 2026-12-22), MX/VLC style:
 * only folders containing audio, video or pictures, by name
 * with counts; nothing else. Auto-scan on open (MediaStore,
 * like File Manager), Refresh in More options. Back top-left,
 * More options top-right with Settings, Refresh, Sort by and
 * View. Recent and Saved playlists (only user-saved ones;
 * folder/marked playlists are temporary unless saved).
 */
public final class PlayerHome {
    private PlayerHome() {}

    static final class Media {
        Uri uri; String name = ""; String mime = "";
        long size; long modified; String path = "";
        int kind; // 0 audio 1 video 2 picture
    }
    static final class Folder {
        String name = ""; String path = "";
        final List<Media> items = new ArrayList<Media>();
        int audios, videos, pictures;
        long totalSize, latest;
    }

    public static void open(final MainActivity act) {
        act.navShow(new Ui.Factory() {
            public Ui.Screen create() { return home(act); }
        });
    }

    private static String sortMode(MainActivity act) {
        String s = ApiClient.pref(act, "bcw_player_sort");
        return s.equals("date") || s.equals("size") ? s : "name";
    }
    private static boolean gridView(MainActivity act) {
        return "grid".equals(ApiClient.pref(act, "bcw_player_view"));
    }

    private static Ui.Screen home(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "BCW Player");
        NativeTools.backButton(screen);
        Button more = Ui.barButton(act, "More options",
            new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return moreOptions(act);
                        }
                    });
                }
            });
        // Search top, immediately left of More options
        // (owner rule 2026-12-23).
        Button searchTop = Ui.barButton(act, "Search",
            new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return searchScreen(act, null);
                        }
                    });
                }
            });
        searchTop.setText("Search");
        screen.setHeaderMiddle(searchTop);
        more.setText("More options");
        screen.setHeaderRight(more);
        screen.placeStatus();
        if (MediaPlayer.hasActive()) {
            screen.button("Now playing, "
                    + MediaPlayer.nowPlayingName()
                    + ". Open player",
                android.R.drawable.ic_media_play, new Ui.Action() {
                    public void run() {
                        MediaPlayer.openCurrent(act);
                    }
                });
        }
        screen.button("Recent", android.R.drawable.ic_menu_recent_history,
            new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return recentScreen(act);
                        }
                    });
                }
            });
        screen.button("Saved playlists",
            android.R.drawable.ic_menu_agenda, new Ui.Action() {
                public void run() { Playlists.openList(act); }
            });
        if (!FileManager.hasStoragePermission(act)) {
            screen.hint("Allow storage permission so BCW Player "
                + "can find your audio, video and pictures.");
            screen.button("Allow storage permission",
                android.R.drawable.ic_lock_lock, new Ui.Action() {
                    public void run() {
                        act.requestNativePermission(
                            Build.VERSION.SDK_INT >= 33
                                ? "android.permission.READ_MEDIA_VIDEO"
                                : "android.permission.READ_EXTERNAL_STORAGE",
                            new Runnable() {
                                public void run() {
                                    act.replaceCurrent(home(act));
                                }
                            });
                    }
                });
        }
        screen.subheading("Folders");
        final LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        screen.add(box, 4);
        final TextView loading = Ui.lineText(act,
            "Scanning for audio, video and pictures, please wait");
        box.addView(loading, Ui.matchWrapParams(act, 4));
        scan(act, new ScanDone() {
            public void done(final List<Folder> folders) {
                if (!act.isCurrent(screen)) return;
                box.removeAllViews();
                if (folders.isEmpty()) {
                    box.addView(Ui.lineText(act,
                        "No audio, video or picture folder found "
                        + "on this phone yet."),
                        Ui.matchWrapParams(act, 4));
                    return;
                }
                renderFolders(act, screen, box, folders);
            }
        });
        return screen;
    }

    private interface ScanDone { void done(List<Folder> folders); }

    private static void scan(final MainActivity act,
            final ScanDone done) {
        new Thread(new Runnable() {
            public void run() {
                final List<Folder> folders = scanNow(act);
                act.runOnUiThread(new Runnable() {
                    public void run() { done.done(folders); }
                });
            }
        }, "bcw-player-scan").start();
    }

    private static List<Folder> scanNow(MainActivity act) {
        Map<String, Folder> byPath =
            new LinkedHashMap<String, Folder>();
        Uri[] collections;
        int[] kinds;
        if (Build.VERSION.SDK_INT >= 29) {
            collections = new Uri[]{
                MediaStore.Audio.Media.getContentUri(
                    MediaStore.VOLUME_EXTERNAL),
                MediaStore.Video.Media.getContentUri(
                    MediaStore.VOLUME_EXTERNAL),
                MediaStore.Images.Media.getContentUri(
                    MediaStore.VOLUME_EXTERNAL)};
        } else {
            collections = new Uri[]{
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI};
        }
        kinds = new int[]{0, 1, 2};
        String[] projection = {
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.DATA};
        for (int c = 0; c < collections.length; c++) {
            Cursor cursor = null;
            try {
                cursor = act.getContentResolver().query(
                    collections[c], projection, null, null,
                    MediaStore.MediaColumns.DISPLAY_NAME + " ASC");
                if (cursor == null) continue;
                while (cursor.moveToNext()) {
                    Media m = new Media();
                    long id = cursor.getLong(0);
                    m.uri = Uri.withAppendedPath(collections[c],
                        String.valueOf(id));
                    m.name = cursor.getString(1) == null
                        ? "Unnamed" : cursor.getString(1);
                    m.mime = cursor.getString(2) == null
                        ? "" : cursor.getString(2);
                    m.size = cursor.getLong(3);
                    m.modified = cursor.getLong(4);
                    m.path = cursor.getString(5) == null
                        ? "" : cursor.getString(5);
                    m.kind = kinds[c];
                    String folderPath = "";
                    String folderName = "Phone storage";
                    if (!m.path.isEmpty()) {
                        File parent = new File(m.path)
                            .getParentFile();
                        if (parent != null) {
                            folderPath = parent.getAbsolutePath();
                            folderName = parent.getName().isEmpty()
                                ? "Phone storage" : parent.getName();
                        }
                    }
                    String key = folderPath.isEmpty()
                        ? folderName : folderPath;
                    Folder folder = byPath.get(key);
                    if (folder == null) {
                        folder = new Folder();
                        folder.name = folderName;
                        folder.path = folderPath;
                        byPath.put(key, folder);
                    }
                    folder.items.add(m);
                    if (m.kind == 0) folder.audios++;
                    else if (m.kind == 1) folder.videos++;
                    else folder.pictures++;
                    folder.totalSize += Math.max(0, m.size);
                    folder.latest = Math.max(folder.latest,
                        m.modified);
                }
            } catch (Exception ignored) {
            } finally {
                if (cursor != null) cursor.close();
            }
        }
        List<Folder> folders =
            new ArrayList<Folder>(byPath.values());
        sortFolders(act, folders);
        return folders;
    }

    private static void sortFolders(MainActivity act,
            List<Folder> folders) {
        final String mode = sortMode(act);
        Collections.sort(folders, new Comparator<Folder>() {
            public int compare(Folder a, Folder b) {
                if (mode.equals("date")
                        && a.latest != b.latest) {
                    return a.latest > b.latest ? -1 : 1;
                }
                if (mode.equals("size")
                        && a.totalSize != b.totalSize) {
                    return a.totalSize > b.totalSize ? -1 : 1;
                }
                return a.name.compareToIgnoreCase(b.name);
            }
        });
    }

    private static void sortMedia(MainActivity act,
            List<Media> items) {
        final String mode = sortMode(act);
        Collections.sort(items, new Comparator<Media>() {
            public int compare(Media a, Media b) {
                if (mode.equals("date")
                        && a.modified != b.modified) {
                    return a.modified > b.modified ? -1 : 1;
                }
                if (mode.equals("size") && a.size != b.size) {
                    return a.size > b.size ? -1 : 1;
                }
                return a.name.compareToIgnoreCase(b.name);
            }
        });
    }

    private static String folderLabel(Folder f) {
        StringBuilder sb = new StringBuilder(f.name);
        List<String> parts = new ArrayList<String>();
        if (f.videos > 0) parts.add(f.videos
            + (f.videos == 1 ? " video" : " videos"));
        if (f.audios > 0) parts.add(f.audios
            + (f.audios == 1 ? " audio" : " audios"));
        if (f.pictures > 0) parts.add(f.pictures
            + (f.pictures == 1 ? " picture" : " pictures"));
        sb.append(", ");
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append(parts.get(i));
        }
        return sb.toString();
    }

    private static void renderFolders(final MainActivity act,
            final Ui.Screen screen, LinearLayout box,
            List<Folder> folders) {
        boolean grid = gridView(act);
        LinearLayout row = null;
        for (int i = 0; i < folders.size(); i++) {
            final Folder folder = folders.get(i);
            Button btn = Ui.makeButton(act, folderLabel(folder),
                android.R.drawable.ic_menu_myplaces,
                new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return folderScreen(act, folder);
                            }
                        });
                    }
                });
            btn.setOnLongClickListener(
                new View.OnLongClickListener() {
                    public boolean onLongClick(View v) {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return folderOptions(act, folder);
                            }
                        });
                        return true;
                    }
                });
            if (grid) {
                if (i % 4 == 0) {
                    row = Ui.barRow(act);
                    box.addView(row, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));
                }
                row.addView(btn, Ui.barParams(act, 1f));
            } else {
                box.addView(btn, Ui.matchWrapParams(act, 6));
                Ui.compactListItem(act, btn);
            }
        }
    }

    private static List<Playlists.Entry> entriesOf(
            List<Media> items) {
        List<Playlists.Entry> out =
            new ArrayList<Playlists.Entry>();
        for (Media m : items) {
            out.add(new Playlists.Entry(m.uri, m.name));
        }
        return out;
    }

    private static Ui.Screen folderScreen(
            final MainActivity act, final Folder folder) {
        final Ui.Screen screen = new Ui.Screen(act, folder.name);
        NativeTools.backButton(screen);
        Button more = Ui.barButton(act, "More options",
            new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return moreOptions(act, folder);
                        }
                    });
                }
            });
        more.setText("More options");
        screen.setHeaderRight(more);
        screen.line(folderLabel(folder));
        final android.widget.EditText search = screen.field(
            "Search in " + folder.name, Ui.INPUT_TEXT,
            "Type any part of a file name. Only this folder "
            + "is searched.");
        screen.placeStatus();
        final List<Media> items =
            new ArrayList<Media>(folder.items);
        sortMedia(act, items);
        final LinearLayout itemsBox = new LinearLayout(act);
        itemsBox.setOrientation(LinearLayout.VERTICAL);
        screen.button("Play all with playlist, " + folder.name,
            android.R.drawable.ic_media_play, new Ui.Action() {
                public void run() {
                    MediaPlayer.openQueue(act, entriesOf(items), 0,
                        "Folder " + folder.name);
                }
            });
        screen.add(itemsBox, 4);
        final Runnable render = new Runnable() {
            public void run() {
                String query = NativeTools.textOf(search)
                    .trim().toLowerCase(Locale.ENGLISH);
                List<Media> shown = new ArrayList<Media>();
                for (Media m : items) {
                    if (query.isEmpty() || m.name
                            .toLowerCase(Locale.ENGLISH)
                            .contains(query)) {
                        shown.add(m);
                    }
                }
                renderMediaItems(act, screen, itemsBox, folder,
                    shown);
            }
        };
        search.addTextChangedListener(
            new android.text.TextWatcher() {
                public void beforeTextChanged(CharSequence c,
                        int a, int b, int d) {}
                public void onTextChanged(CharSequence c, int a,
                        int b, int d) {}
                public void afterTextChanged(
                        android.text.Editable e) {
                    render.run();
                }
            });
        render.run();
        NativeTools.backButton(screen);
        return screen;
    }

    private static void renderMediaItems(
            final MainActivity act, final Ui.Screen screen,
            LinearLayout box, final Folder folder,
            final List<Media> items) {
        box.removeAllViews();
        if (items.isEmpty()) {
            box.addView(Ui.lineText(act,
                "No matching audio, video or picture here."),
                Ui.matchWrapParams(act, 4));
            return;
        }
        boolean grid = gridView(act);
        LinearLayout row = null;
        for (int i = 0; i < items.size(); i++) {
            final Media media = items.get(i);
            final int index = i;
            String kind = media.kind == 0 ? "audio"
                : media.kind == 1 ? "video" : "picture";
            Button btn = Ui.makeButton(act,
                media.name + ", " + kind + ", "
                    + fmtSize(media.size),
                media.kind == 2
                    ? android.R.drawable.ic_menu_gallery
                    : android.R.drawable.ic_media_play,
                new Ui.Action() {
                    public void run() {
                        MediaPlayer.openQueue(act,
                            entriesOf(items), index,
                            folder == null ? "Search results"
                                : "Folder " + folder.name);
                    }
                });
            btn.setOnLongClickListener(
                new View.OnLongClickListener() {
                    public boolean onLongClick(View v) {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return fileOptions(act, folder,
                                    items, media, index);
                            }
                        });
                        return true;
                    }
                });
            if (grid) {
                if (i % 4 == 0) {
                    row = Ui.barRow(act);
                    box.addView(row, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));
                }
                row.addView(btn, Ui.barParams(act, 1f));
            } else {
                box.addView(btn, Ui.matchWrapParams(act, 6));
                Ui.compactListItem(act, btn);
            }
        }
    }

    /** Search everywhere (folder null) or only one folder.
     *  Substring anywhere in the file name, any characters
     *  or digits: Karachi matches Karachi Sea View. */
    private static Ui.Screen searchScreen(
            final MainActivity act, final Folder onlyFolder) {
        final Ui.Screen screen = new Ui.Screen(act, "Search");
        NativeTools.backButton(screen);
        final android.widget.EditText query = screen.field(
            "Search audio, video and pictures", Ui.INPUT_TEXT,
            "Type any part of a file name, anywhere in the "
            + "name. All folders are searched.");
        screen.placeStatus();
        final LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        screen.add(box, 4);
        final List<Media> all = new ArrayList<Media>();
        final Runnable render = new Runnable() {
            public void run() {
                String q = NativeTools.textOf(query).trim()
                    .toLowerCase(Locale.ENGLISH);
                List<Media> shown = new ArrayList<Media>();
                if (!q.isEmpty()) {
                    for (Media m : all) {
                        if (m.name.toLowerCase(Locale.ENGLISH)
                                .contains(q)) {
                            shown.add(m);
                        }
                    }
                }
                sortMedia(act, shown);
                if (q.isEmpty()) {
                    box.removeAllViews();
                    box.addView(Ui.lineText(act,
                        "Type part of a file name to search."),
                        Ui.matchWrapParams(act, 4));
                } else {
                    renderMediaItems(act, screen, box,
                        onlyFolder, shown);
                }
            }
        };
        query.addTextChangedListener(
            new android.text.TextWatcher() {
                public void beforeTextChanged(CharSequence c,
                        int a, int b, int d) {}
                public void onTextChanged(CharSequence c, int a,
                        int b, int d) {}
                public void afterTextChanged(
                        android.text.Editable e) {
                    render.run();
                }
            });
        scan(act, new ScanDone() {
            public void done(List<Folder> folders) {
                all.clear();
                for (Folder f : folders) all.addAll(f.items);
                if (act.isCurrent(screen)) render.run();
            }
        });
        render.run();
        NativeTools.backButton(screen);
        return screen;
    }

    private static Ui.Screen folderOptions(
            final MainActivity act, final Folder folder) {
        final Ui.Screen screen = new Ui.Screen(act, folder.name);
        screen.line(folderLabel(folder));
        screen.placeStatus();
        NativeTools.backButton(screen);
        final List<Media> items =
            new ArrayList<Media>(folder.items);
        sortMedia(act, items);
        screen.button("Play with playlist, " + folder.name,
            android.R.drawable.ic_media_play, new Ui.Action() {
                public void run() {
                    MediaPlayer.openQueue(act, entriesOf(items), 0,
                        "Folder " + folder.name);
                }
            });
        screen.button("Add to playlist, " + folder.name,
            android.R.drawable.ic_menu_add, new Ui.Action() {
                public void run() {
                    Playlists.openAdd(act, entriesOf(items),
                        "folder " + folder.name);
                }
            });
        screen.button("Rename, " + folder.name,
            android.R.drawable.ic_menu_edit, new Ui.Action() {
                public void run() {
                    renameFolder(act, screen, folder);
                }
            });
        screen.button("Delete, " + folder.name,
            android.R.drawable.ic_menu_delete, new Ui.Action() {
                public void run() {
                    confirmDeleteFolder(act, folder);
                }
            });
        screen.button("Details, " + folder.name,
            android.R.drawable.ic_menu_info_details,
            new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            Ui.Screen s = new Ui.Screen(act,
                                "Details");
                            s.line("Name: " + folder.name);
                            s.line(folderLabel(folder));
                            s.line("Total size: "
                                + fmtSize(folder.totalSize));
                            if (!folder.path.isEmpty()) {
                                s.line("Location: " + folder.path);
                            }
                            NativeTools.backButton(s);
                            return s;
                        }
                    });
                }
            });
        NativeTools.backButton(screen);
        return screen;
    }

    private static Ui.Screen fileOptions(
            final MainActivity act, final Folder folder,
            final List<Media> items, final Media media,
            final int index) {
        final Ui.Screen screen = new Ui.Screen(act, media.name);
        screen.line(media.name + ", " + fmtSize(media.size));
        screen.placeStatus();
        NativeTools.backButton(screen);
        screen.button("Play with playlist, " + media.name,
            android.R.drawable.ic_media_play, new Ui.Action() {
                public void run() {
                    MediaPlayer.openQueue(act, entriesOf(items),
                        index, folder == null ? "Search results"
                            : "Folder " + folder.name);
                }
            });
        screen.button("Add to playlist, " + media.name,
            android.R.drawable.ic_menu_add, new Ui.Action() {
                public void run() {
                    List<Playlists.Entry> one =
                        new ArrayList<Playlists.Entry>();
                    one.add(new Playlists.Entry(media.uri,
                        media.name));
                    Playlists.openAdd(act, one, media.name);
                }
            });
        screen.button("Rename, " + media.name,
            android.R.drawable.ic_menu_edit, new Ui.Action() {
                public void run() {
                    renameMedia(act, screen, media);
                }
            });
        screen.button("Delete, " + media.name,
            android.R.drawable.ic_menu_delete, new Ui.Action() {
                public void run() {
                    confirmDeleteMedia(act, media);
                }
            });
        screen.button("Details, " + media.name,
            android.R.drawable.ic_menu_info_details,
            new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            Ui.Screen s = new Ui.Screen(act,
                                "Details");
                            s.line("Name: " + media.name);
                            s.line("Size: " + fmtSize(media.size));
                            if (!media.path.isEmpty()) {
                                s.line("Location: " + media.path);
                            }
                            NativeTools.backButton(s);
                            return s;
                        }
                    });
                }
            });
        NativeTools.backButton(screen);
        return screen;
    }

    private static void renameFolder(final MainActivity act,
            final Ui.Screen screen, final Folder folder) {
        act.navShow(new Ui.Factory() {
            public Ui.Screen create() {
                final Ui.Screen s = new Ui.Screen(act,
                    "Rename folder");
                final android.widget.EditText field = s.field(
                    "New folder name", Ui.INPUT_TEXT, folder.name);
                field.setText(folder.name);
                s.placeStatus();
                s.button("Rename", android.R.drawable.ic_menu_edit,
                    new Ui.Action() {
                        public void run() {
                            String name = NativeTools
                                .textOf(field).trim();
                            File dir = folder.path.isEmpty() ? null
                                : new File(folder.path);
                            if (name.isEmpty() || dir == null
                                    || dir.getParentFile() == null) {
                                s.err("This folder cannot be "
                                    + "renamed here.");
                                return;
                            }
                            File dest = new File(
                                dir.getParentFile(), name);
                            if (dest.exists()) {
                                s.err("A folder named " + name
                                    + " already exists.");
                            } else if (dir.renameTo(dest)) {
                                act.navBack();
                                act.announceCurrent("Folder "
                                    + "renamed to " + name + ".");
                            } else {
                                s.err("Android did not rename "
                                    + "this folder. It may be "
                                    + "protected.");
                            }
                        }
                    });
                NativeTools.backButton(s);
                return s;
            }
        });
    }

    private static void renameMedia(final MainActivity act,
            final Ui.Screen screen, final Media media) {
        act.navShow(new Ui.Factory() {
            public Ui.Screen create() {
                final Ui.Screen s = new Ui.Screen(act,
                    "Rename file");
                final android.widget.EditText field = s.field(
                    "New file name", Ui.INPUT_TEXT, media.name);
                field.setText(media.name);
                s.placeStatus();
                s.button("Rename", android.R.drawable.ic_menu_edit,
                    new Ui.Action() {
                        public void run() {
                            String name = NativeTools
                                .textOf(field).trim();
                            File file = media.path.isEmpty() ? null
                                : new File(media.path);
                            if (name.isEmpty() || file == null
                                    || file.getParentFile() == null) {
                                s.err("This file cannot be "
                                    + "renamed here.");
                                return;
                            }
                            File dest = new File(
                                file.getParentFile(), name);
                            if (dest.exists()) {
                                s.err("A file named " + name
                                    + " already exists.");
                            } else if (file.renameTo(dest)) {
                                act.navBack();
                                act.announceCurrent("Renamed to "
                                    + name + ".");
                            } else {
                                s.err("Android did not rename "
                                    + "this file. It may be "
                                    + "protected.");
                            }
                        }
                    });
                NativeTools.backButton(s);
                return s;
            }
        });
    }

    private static void confirmDeleteFolder(
            final MainActivity act, final Folder folder) {
        act.navShow(new Ui.Factory() {
            public Ui.Screen create() {
                final Ui.Screen s = new Ui.Screen(act,
                    "Delete folder");
                s.line("Delete folder " + folder.name
                    + " with everything inside? This cannot be "
                    + "undone.");
                s.placeStatus();
                s.button("Yes, delete " + folder.name,
                    android.R.drawable.ic_menu_delete,
                    new Ui.Action() {
                        public void run() {
                            new Thread(new Runnable() {
                                public void run() {
                                    boolean ok = folder.path
                                        .isEmpty() ? false
                                        : deleteRecursive(
                                            new File(folder.path));
                                    final boolean done = ok;
                                    act.runOnUiThread(
                                        new Runnable() {
                                        public void run() {
                                            act.navBack();
                                            act.announceCurrent(done
                                                ? "Deleted folder "
                                                    + folder.name + "."
                                                : "Folder could not "
                                                    + "be deleted. "
                                                    + "Android may "
                                                    + "protect it.");
                                        }
                                    });
                                }
                            }, "bcw-player-delete").start();
                        }
                    });
                s.button("Cancel, keep " + folder.name,
                    android.R.drawable.ic_menu_close_clear_cancel,
                    new Ui.Action() {
                        public void run() { act.navBack(); }
                    });
                return s;
            }
        });
    }

    private static void confirmDeleteMedia(
            final MainActivity act, final Media media) {
        act.navShow(new Ui.Factory() {
            public Ui.Screen create() {
                final Ui.Screen s = new Ui.Screen(act,
                    "Delete file");
                s.line("Delete " + media.name
                    + "? This cannot be undone.");
                s.placeStatus();
                s.button("Yes, delete " + media.name,
                    android.R.drawable.ic_menu_delete,
                    new Ui.Action() {
                        public void run() {
                            boolean ok = false;
                            try {
                                ok = act.getContentResolver()
                                    .delete(media.uri, null, null) > 0;
                            } catch (Exception ignored) {}
                            if (!ok && !media.path.isEmpty()) {
                                ok = new File(media.path).delete();
                            }
                            act.navBack();
                            act.announceCurrent(ok
                                ? "Deleted " + media.name + "."
                                : media.name + " could not be "
                                    + "deleted. Android may "
                                    + "protect it.");
                        }
                    });
                s.button("Cancel, keep " + media.name,
                    android.R.drawable.ic_menu_close_clear_cancel,
                    new Ui.Action() {
                        public void run() { act.navBack(); }
                    });
                return s;
            }
        });
    }

    private static boolean deleteRecursive(File file) {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteRecursive(child);
                }
            }
        }
        return file.delete();
    }

    private static Ui.Screen recentScreen(
            final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "Recent");
        NativeTools.backButton(screen);
        List<String[]> recent = MediaPlayer.recentList(act);
        if (recent.isEmpty()) {
            screen.line("Nothing played yet. Files you play "
                + "will appear here.");
        }
        for (final String[] entry : recent) {
            screen.button(entry[1],
                android.R.drawable.ic_media_play, new Ui.Action() {
                    public void run() {
                        MediaPlayer.open(act,
                            Uri.parse(entry[0]), entry[1]);
                    }
                });
        }
        NativeTools.backButton(screen);
        return screen;
    }

    private static Ui.Screen moreOptions(
            final MainActivity act) {
        return moreOptions(act, null);
    }

    private static Ui.Screen moreOptions(
            final MainActivity act, final Folder folder) {
        final Ui.Screen screen = new Ui.Screen(act,
            "More options");
        NativeTools.backButton(screen);
        screen.button("Settings",
            android.R.drawable.ic_menu_preferences,
            new Ui.Action() {
                public void run() {
                    MediaPlayer.openSettings(act);
                }
            });
        screen.button("Refresh",
            android.R.drawable.ic_menu_rotate, new Ui.Action() {
                public void run() {
                    act.navBack();
                    act.replaceCurrent(home(act));
                    act.announceCurrent("Scanning again for "
                        + "audio, video and pictures.");
                }
            });
        screen.subheading("Sort by");
        String[][] sorts = {
            {"name", "Sort by name"},
            {"date", "Sort by date, newest first"},
            {"size", "Sort by size, largest first"}};
        for (final String[] sort : sorts) {
            screen.button(sort[1]
                    + (sort[0].equals(sortMode(act))
                        ? ", selected" : ""),
                android.R.drawable.ic_menu_sort_alphabetically,
                new Ui.Action() {
                    public void run() {
                        ApiClient.putPref(act, "bcw_player_sort",
                            sort[0]);
                        act.navBack();
                        act.replaceCurrent(folder == null
                            ? home(act)
                            : folderScreen(act, folder));
                        act.announceCurrent(sort[1] + ".");
                    }
                });
        }
        screen.subheading("View");
        screen.button("List view"
                + (!gridView(act) ? ", selected" : ""),
            android.R.drawable.ic_menu_agenda, new Ui.Action() {
                public void run() {
                    ApiClient.putPref(act, "bcw_player_view",
                        "list");
                    act.navBack();
                    act.replaceCurrent(folder == null ? home(act)
                        : folderScreen(act, folder));
                    act.announceCurrent("List view.");
                }
            });
        screen.button("Grid view"
                + (gridView(act) ? ", selected" : ""),
            android.R.drawable.ic_menu_gallery, new Ui.Action() {
                public void run() {
                    ApiClient.putPref(act, "bcw_player_view",
                        "grid");
                    act.navBack();
                    act.replaceCurrent(folder == null ? home(act)
                        : folderScreen(act, folder));
                    act.announceCurrent("Grid view.");
                }
            });
        NativeTools.backButton(screen);
        return screen;
    }

    static String fmtSize(long bytes) {
        if (bytes < 1024) return bytes + " bytes";
        double kb = bytes / 1024.0;
        if (kb < 1024) return String.format(Locale.ENGLISH,
            "%.0f KB", kb);
        double mb = kb / 1024.0;
        if (mb < 1024) return String.format(Locale.ENGLISH,
            "%.1f MB", mb);
        return String.format(Locale.ENGLISH, "%.2f GB",
            mb / 1024.0);
    }
}
