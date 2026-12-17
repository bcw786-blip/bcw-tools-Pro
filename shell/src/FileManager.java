package __PACKAGE__;

import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.provider.DocumentsContract;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Native File Manager (public app): browse this phone through
 * Android's Storage Access Framework (ACTION_OPEN_DOCUMENT_TREE,
 * permission persisted), fully offline for device files. One swipe
 * per item: "name, folder/file, size, date". Tap a folder to enter
 * it, Back goes up one level; tap a file for Open / Document
 * Reader / Share / Rename / Delete. Search inside the current
 * folder, sort by name/date/size, create folder, rename and
 * delete (with confirmation) work inside the chosen folder tree.
 * Quick locations (Downloads, Documents, Pictures, Music, Movies)
 * open the same picker starting at that folder; Android still asks
 * the user to confirm the folder once, which is what grants
 * lasting access. Account files (GET /api/files) are listed when
 * online, with download (when the record has a link) and delete;
 * offline that section says so plainly and device files keep
 * working. Copy/move between folders is not included yet.
 */
public final class FileManager {
    private FileManager() {}

    private static final String PREF_TREE = "bcw_fm_tree_uri";
    private static final String PREF_SORT = "bcw_fm_sort";

    private static final String[][] QUICK = {
        {"Downloads", "primary:Download"},
        {"Documents", "primary:Documents"},
        {"Pictures", "primary:Pictures"},
        {"Music", "primary:Music"},
        {"Movies", "primary:Movies"},
    };

    private static final class Entry {
        String docId; String name; String mime;
        long size = -1; long modified = 0; boolean folder;
    }

    private interface Op { String run() throws Exception; }

    public static void open(final MainActivity act) {
        act.navShow(new Ui.Factory() {
            public Ui.Screen create() { return home(act); }
        });
    }

    // ---------- home: chosen folder, quick locations, account ----------
    private static Ui.Screen home(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "File Manager");
        screen.hint("Browse files on this phone, even offline. "
            + "Android asks you to choose a folder once; after that "
            + "BCW Tools Pro can open it every time. "
            + "\u0627\u0633 \u0641\u0648\u0646 \u06a9\u06cc "
            + "\u0641\u0627\u0626\u0644\u06cc\u06ba \u0622\u0641 "
            + "\u0644\u0627\u0626\u0646 \u0628\u06be\u06cc "
            + "\u06a9\u06be\u0644\u062a\u06cc \u06c1\u06cc\u06ba\u06d4");
        NativeTools.backButton(screen);
        screen.placeStatus();

        final Uri saved = savedTree(act);
        if (saved != null) {
            final Button browseBtn = screen.button(
                "Browse my chosen folder",
                android.R.drawable.ic_menu_myplaces, new Ui.Action() {
                    public void run() { browseRoot(act, saved); }
                });
            new Thread(new Runnable() {
                public void run() {
                    final String name = rootName(act, saved);
                    if (!name.isEmpty()) {
                        act.runOnUiThread(new Runnable() {
                            public void run() {
                                Ui.relabel(browseBtn,
                                    "Browse my chosen folder, " + name);
                            }
                        });
                    }
                }
            }, "bcw-fm-name").start();
        }
        screen.button("Choose a folder on this phone",
            android.R.drawable.ic_menu_search, new Ui.Action() {
                public void run() { act.pickFolderTree(null); }
            });

        screen.subheading("Quick locations");
        screen.hint("Tap a location; Android opens the folder picker "
            + "there. Tap Use this folder, then Allow, to open it. "
            + "If Android says it cannot use the Downloads folder "
            + "itself, choose a folder inside Downloads instead.");
        for (final String[] quick : QUICK) {
            screen.button(quick[0] + " folder",
                android.R.drawable.ic_menu_myplaces, new Ui.Action() {
                    public void run() {
                        Uri initial = null;
                        try {
                            initial = DocumentsContract.buildDocumentUri(
                                "com.android.externalstorage.documents",
                                quick[1]);
                        } catch (Exception ignored) {}
                        act.pickFolderTree(initial);
                    }
                });
        }

        screen.subheading("Files in my account");
        screen.hint("Account files need internet. Device files above "
            + "work offline.");
        final LinearLayout accountBox = new LinearLayout(act);
        accountBox.setOrientation(LinearLayout.VERTICAL);
        screen.add(accountBox, 4);
        loadAccount(act, screen, accountBox);

        NativeTools.backButton(screen);
        return screen;
    }

    private static Uri savedTree(MainActivity act) {
        String raw = ApiClient.pref(act, PREF_TREE);
        if (raw.isEmpty()) return null;
        Uri uri = Uri.parse(raw);
        try {
            for (android.content.UriPermission perm
                    : act.getContentResolver().getPersistedUriPermissions()) {
                if (perm.getUri().equals(uri) && perm.isReadPermission()) {
                    return uri;
                }
            }
        } catch (Exception ignored) {}
        return null; // permission was revoked; user chooses again
    }

    private static String rootName(MainActivity act, Uri treeUri) {
        Cursor cursor = null;
        try {
            String docId = DocumentsContract.getTreeDocumentId(treeUri);
            Uri docUri = DocumentsContract.buildDocumentUriUsingTree(
                treeUri, docId);
            cursor = act.getContentResolver().query(docUri,
                new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME},
                null, null, null);
            if (cursor != null && cursor.moveToFirst()) {
                String name = cursor.getString(0);
                return name == null ? "" : name;
            }
        } catch (Exception ignored) {
        } finally {
            if (cursor != null) cursor.close();
        }
        return "";
    }

    /** Result of the SAF folder picker (MainActivity REQ_TREE). */
    public static void handleTreeResult(final MainActivity act,
            int resultCode, Intent data) {
        if (resultCode != android.app.Activity.RESULT_OK
                || data == null || data.getData() == null) {
            act.announceCurrent("Folder not chosen. Tap Choose a folder "
                + "or a quick location to try again.");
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

    private static void browseRoot(final MainActivity act, final Uri treeUri) {
        act.navShow(new Ui.Factory() {
            public Ui.Screen create() {
                String rootId;
                try {
                    rootId = DocumentsContract.getTreeDocumentId(treeUri);
                } catch (Exception e) {
                    rootId = "";
                }
                return browse(act, treeUri, rootId, "Folder", true);
            }
        });
    }

    // ---------- browse one folder ----------
    private static Ui.Screen browse(final MainActivity act,
            final Uri treeUri, final String docId, final String folderName,
            final boolean isRoot) {
        final Ui.Screen screen = new Ui.Screen(act, folderName);
        NativeTools.backButton(screen);
        final TextView countLine = screen.line("Loading folder, please wait");
        final EditText search = screen.field("Search in this folder",
            Ui.INPUT_TEXT, "Type part of a file or folder name.");
        screen.placeStatus();
        final LinearLayout listBox = new LinearLayout(act);
        listBox.setOrientation(LinearLayout.VERTICAL);
        screen.add(listBox, 4);

        final List<Entry> entries = new ArrayList<Entry>();
        final String[] sort = {ApiClient.pref(act, PREF_SORT)};
        if (!sort[0].equals("date") && !sort[0].equals("size")) {
            sort[0] = "name";
        }
        final Button[] sortBtns = new Button[3];
        final String[][] sortDefs = {
            {"name", "Sort by name"}, {"date", "Sort by date, newest first"},
            {"size", "Sort by size, largest first"},
        };

        final Runnable render = new Runnable() {
            public void run() {
                String query = NativeTools.textOf(search).trim()
                    .toLowerCase(Locale.ENGLISH);
                List<Entry> shown = new ArrayList<Entry>();
                for (Entry e : entries) {
                    if (query.isEmpty()
                            || e.name.toLowerCase(Locale.ENGLISH)
                                .contains(query)) {
                        shown.add(e);
                    }
                }
                sortEntries(shown, sort[0]);
                countLine.setText(query.isEmpty()
                    ? "Folder " + folderName + ", total " + entries.size()
                        + (entries.size() == 1 ? " item" : " items")
                    : "Search in " + folderName + ", total " + shown.size()
                        + (shown.size() == 1 ? " item" : " items")
                        + " matching " + query);
                listBox.removeAllViews();
                if (shown.isEmpty()) {
                    listBox.addView(Ui.lineText(act, query.isEmpty()
                        ? "This folder is empty."
                        : "Nothing in this folder matches " + query + "."));
                    return;
                }
                for (final Entry e : shown) {
                    screen.buttonIn(listBox, entryLabel(e), entryIcon(e),
                        new Ui.Action() {
                            public void run() {
                                if (e.folder) {
                                    act.navShow(new Ui.Factory() {
                                        public Ui.Screen create() {
                                            return browse(act, treeUri,
                                                e.docId, e.name, false);
                                        }
                                    });
                                } else {
                                    act.navShow(new Ui.Factory() {
                                        public Ui.Screen create() {
                                            return fileActions(act, treeUri, e);
                                        }
                                    });
                                }
                            }
                        });
                }
            }
        };

        final Runnable load = new Runnable() {
            public void run() {
                new Thread(new Runnable() {
                    public void run() {
                        final List<Entry> loaded = new ArrayList<Entry>();
                        String error = "";
                        Cursor cursor = null;
                        try {
                            Uri children = DocumentsContract
                                .buildChildDocumentsUriUsingTree(treeUri, docId);
                            cursor = act.getContentResolver().query(children,
                                new String[]{
                                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                                    DocumentsContract.Document.COLUMN_SIZE,
                                    DocumentsContract.Document
                                        .COLUMN_LAST_MODIFIED,
                                }, null, null, null);
                            if (cursor != null) {
                                while (cursor.moveToNext()) {
                                    Entry e = new Entry();
                                    e.docId = cursor.getString(0);
                                    e.name = cursor.getString(1);
                                    if (e.name == null || e.name.isEmpty()) {
                                        e.name = "Unnamed";
                                    }
                                    e.mime = cursor.getString(2);
                                    e.folder = DocumentsContract.Document
                                        .MIME_TYPE_DIR.equals(e.mime);
                                    e.size = cursor.isNull(3)
                                        ? -1 : cursor.getLong(3);
                                    e.modified = cursor.isNull(4)
                                        ? 0 : cursor.getLong(4);
                                    loaded.add(e);
                                }
                            }
                        } catch (Exception ex) {
                            error = "This folder could not be opened. "
                                + "Its permission may have been removed. "
                                + "Go Back and choose the folder again.";
                        } finally {
                            if (cursor != null) cursor.close();
                        }
                        final String err = error;
                        act.runOnUiThread(new Runnable() {
                            public void run() {
                                entries.clear();
                                entries.addAll(loaded);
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
                }, "bcw-fm-list").start();
            }
        };

        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b,
                    int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) {}
            public void afterTextChanged(Editable s) { render.run(); }
        });

        screen.subheading("Folder actions");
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
                        screen.announce(label + ". " + countLine.getText());
                    }
                });
        }
        screen.button("Create new folder in " + folderName,
            android.R.drawable.ic_menu_add, new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return createFolder(act, treeUri, docId,
                                folderName);
                        }
                    });
                }
            });
        if (!isRoot) {
            screen.button("Rename this folder, " + folderName,
                android.R.drawable.ic_menu_edit, new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return rename(act, treeUri, docId,
                                    folderName, true);
                            }
                        });
                    }
                });
            screen.button("Delete this folder, " + folderName,
                android.R.drawable.ic_menu_delete, new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return confirmDelete(act, folderName, true,
                                    new Op() {
                                        public String run() throws Exception {
                                            deleteDoc(act, treeUri, docId);
                                            return "Folder deleted: "
                                                + folderName;
                                        }
                                    }, true);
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

        // Back goes up one folder level (nav stack mirrors folders).
        screen.onBack = new Runnable() {
            public void run() { act.navPop(); }
        };
        // Returning from a subfolder/file/rename: refresh the list.
        screen.onResume = new Runnable() {
            public void run() { load.run(); }
        };
        load.run();
        return screen;
    }

    private static void sortEntries(List<Entry> list, final String mode) {
        Collections.sort(list, new Comparator<Entry>() {
            public int compare(Entry a, Entry b) {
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

    private static String entryLabel(Entry e) {
        StringBuilder sb = new StringBuilder(e.name);
        sb.append(e.folder ? ", folder" : ", file");
        if (!e.folder && e.size >= 0) sb.append(", ").append(fmtSize(e.size));
        if (e.modified > 0) sb.append(", ").append(fmtDate(e.modified));
        return sb.toString();
    }

    private static int entryIcon(Entry e) {
        if (e.folder) return android.R.drawable.ic_menu_myplaces;
        String mime = e.mime == null ? "" : e.mime;
        if (mime.startsWith("image/")) {
            return android.R.drawable.ic_menu_gallery;
        }
        if (mime.startsWith("audio/")) {
            return android.R.drawable.ic_media_play;
        }
        if (mime.startsWith("video/")) {
            return android.R.drawable.ic_menu_slideshow;
        }
        if (isDocument(e.name, mime)) {
            return android.R.drawable.ic_menu_edit;
        }
        return android.R.drawable.ic_menu_view;
    }

    static String fmtSize(long bytes) {
        if (bytes < 1024) return bytes + " bytes";
        if (bytes < 1024 * 1024) {
            return String.format(Locale.ENGLISH, "%.1f KB", bytes / 1024.0);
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

    // ---------- one file: open / share / rename / delete ----------
    private static Ui.Screen fileActions(final MainActivity act,
            final Uri treeUri, final Entry e) {
        final Ui.Screen screen = new Ui.Screen(act, e.name);
        screen.line(entryLabel(e));
        if (e.mime != null && !e.mime.isEmpty()) {
            screen.line("Type: " + e.mime);
        }
        screen.placeStatus();
        NativeTools.backButton(screen);
        final Uri docUri = DocumentsContract.buildDocumentUriUsingTree(
            treeUri, e.docId);
        final boolean document = isDocument(e.name, e.mime);
        screen.button(document
                ? "Open in Document Reader, " + e.name
                : "Open file, " + e.name,
            android.R.drawable.ic_menu_view, new Ui.Action() {
                public void run() {
                    if (document) DocReader.open(act, docUri);
                    else openWith(act, screen, docUri, e);
                }
            });
        if (document) {
            screen.button("Open with another app, " + e.name,
                android.R.drawable.ic_menu_share, new Ui.Action() {
                    public void run() { openWith(act, screen, docUri, e); }
                });
        }
        screen.button("Share file, " + e.name,
            android.R.drawable.ic_menu_share, new Ui.Action() {
                public void run() {
                    try {
                        Intent intent = new Intent(Intent.ACTION_SEND);
                        intent.setType(e.mime == null || e.mime.isEmpty()
                            ? "*/*" : e.mime);
                        intent.putExtra(Intent.EXTRA_STREAM, docUri);
                        intent.addFlags(
                            Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        act.startActivity(Intent.createChooser(intent,
                            "Share " + e.name));
                    } catch (Exception ex) {
                        screen.err("No app found to share this file.");
                    }
                }
            });
        screen.button("Rename file, " + e.name,
            android.R.drawable.ic_menu_edit, new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return rename(act, treeUri, e.docId, e.name,
                                false);
                        }
                    });
                }
            });
        screen.button("Delete file, " + e.name,
            android.R.drawable.ic_menu_delete, new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return confirmDelete(act, e.name, false,
                                new Op() {
                                    public String run() throws Exception {
                                        deleteDoc(act, treeUri, e.docId);
                                        return "File deleted: " + e.name;
                                    }
                                }, true);
                        }
                    });
                }
            });
        NativeTools.backButton(screen);
        return screen;
    }

    private static void openWith(MainActivity act, Ui.Screen screen,
            Uri docUri, Entry e) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(docUri,
                e.mime == null || e.mime.isEmpty() ? "*/*" : e.mime);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            act.startActivity(Intent.createChooser(intent,
                "Open " + e.name));
        } catch (Exception ex) {
            screen.err("No app on this phone can open " + e.name + ".");
        }
    }

    static boolean isDocument(String name, String mime) {
        if (mime != null) {
            if (mime.startsWith("text/")) return true;
            for (String m : DocReader.MIME_TYPES) {
                if (m.equals(mime)) return true;
            }
        }
        String n = name == null ? "" : name.toLowerCase(Locale.ENGLISH);
        String[] exts = {".pdf", ".txt", ".md", ".csv", ".tsv", ".html",
            ".htm", ".xml", ".json", ".rtf", ".doc", ".docx", ".xls",
            ".xlsx", ".ppt", ".pptx", ".odt", ".ods", ".odp", ".epub",
            ".srt", ".log"};
        for (String ext : exts) if (n.endsWith(ext)) return true;
        return false;
    }

    // ---------- create / rename / delete ----------
    private static Ui.Screen createFolder(final MainActivity act,
            final Uri treeUri, final String parentDocId,
            final String parentName) {
        final Ui.Screen screen = new Ui.Screen(act, "Create new folder");
        screen.line("New folder inside " + parentName + ".");
        final EditText nameField = screen.field("New folder name",
            Ui.INPUT_TEXT);
        screen.placeStatus();
        screen.button("Create folder", android.R.drawable.ic_menu_add,
            new Ui.Action() {
                public void run() {
                    final String name = NativeTools.textOf(nameField).trim();
                    if (!validName(screen, name)) return;
                    runOp(act, screen, "Creating folder, please wait",
                        false, new Op() {
                            public String run() throws Exception {
                                Uri parent = DocumentsContract
                                    .buildDocumentUriUsingTree(treeUri,
                                        parentDocId);
                                Uri created = DocumentsContract
                                    .createDocument(act.getContentResolver(),
                                        parent,
                                        DocumentsContract.Document
                                            .MIME_TYPE_DIR,
                                        name);
                                if (created == null) {
                                    throw new Exception("Folder could not "
                                        + "be created here.");
                                }
                                return "Folder created: " + name;
                            }
                        });
                }
            });
        NativeTools.backButton(screen);
        return screen;
    }

    private static Ui.Screen rename(final MainActivity act,
            final Uri treeUri, final String docId, final String oldName,
            final boolean folder) {
        final Ui.Screen screen = new Ui.Screen(act,
            folder ? "Rename folder" : "Rename file");
        screen.line("Current name: " + oldName);
        final EditText nameField = screen.field("New name", Ui.INPUT_TEXT);
        nameField.setText(oldName);
        nameField.setSelection(oldName.length());
        screen.placeStatus();
        screen.button("Save new name", android.R.drawable.ic_menu_save,
            new Ui.Action() {
                public void run() {
                    final String name = NativeTools.textOf(nameField).trim();
                    if (!validName(screen, name)) return;
                    if (name.equals(oldName)) {
                        screen.err("The name is the same. Type a new name.");
                        return;
                    }
                    runOp(act, screen, "Renaming, please wait", true,
                        new Op() {
                        public String run() throws Exception {
                            Uri docUri = DocumentsContract
                                .buildDocumentUriUsingTree(treeUri, docId);
                            Uri renamed = DocumentsContract.renameDocument(
                                act.getContentResolver(), docUri, name);
                            if (renamed == null) {
                                throw new Exception("This "
                                    + (folder ? "folder" : "file")
                                    + " could not be renamed here.");
                            }
                            return "Renamed to " + name;
                        }
                    });
                }
            });
        NativeTools.backButton(screen);
        return screen;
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

    /**
     * Delete confirmation. popTwice: after deleting a file/folder,
     * also leave its actions/browse screen, landing back on the
     * parent folder list (which refreshes on resume).
     */
    private static Ui.Screen confirmDelete(final MainActivity act,
            final String name, final boolean folder, final Op op,
            final boolean popTwice) {
        final Ui.Screen screen = new Ui.Screen(act,
            folder ? "Delete folder" : "Delete file");
        screen.line("Delete " + name + "? This cannot be undone."
            + (folder ? " Everything inside this folder will also "
                + "be deleted if Android allows it." : ""));
        screen.placeStatus();
        screen.button("Yes, delete " + name,
            android.R.drawable.ic_menu_delete, new Ui.Action() {
                public void run() {
                    screen.info("Deleting, please wait");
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
                                            screen.err(opError(ex,
                                                "could not be deleted"));
                                        }
                                    }
                                });
                            }
                        }
                    }, "bcw-fm-delete").start();
                }
            });
        screen.button("Cancel, keep " + name,
            android.R.drawable.ic_menu_close_clear_cancel,
            new Ui.Action() {
                public void run() { act.navBack(); }
            });
        return screen;
    }

    private static void deleteDoc(MainActivity act, Uri treeUri,
            String docId) throws Exception {
        Uri docUri = DocumentsContract.buildDocumentUriUsingTree(
            treeUri, docId);
        boolean ok = DocumentsContract.deleteDocument(
            act.getContentResolver(), docUri);
        if (!ok) throw new Exception("Android did not delete it. "
            + "It may be protected or the folder may not be empty.");
    }

    /** Run a write op off-thread; success pops back and announces.
     *  popTwice also leaves the now-stale-named screen under this
     *  one (rename), landing on the refreshed parent list. */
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
                                screen.err(opError(ex, "could not be done"));
                            }
                        }
                    });
                }
            }
        }, "bcw-fm-op").start();
    }

    private static String opError(Exception ex, String fallback) {
        String msg = ex.getMessage();
        if (msg != null && !msg.isEmpty()
                && !msg.contains("Exception")
                && msg.length() < 160) {
            return msg;
        }
        return "This " + fallback + " here. The folder may be "
            + "read-only; choose the folder again and tap Allow.";
    }

    // ---------- account files ----------
    private static void loadAccount(final MainActivity act,
            final Ui.Screen screen, final LinearLayout box) {
        box.removeAllViews();
        box.addView(Ui.lineText(act, "Loading account files, please wait"));
        ApiClient.get(act, "/api/files", true, new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                box.removeAllViews();
                JSONArray files = ApiClient.arr(data, "files");
                if (files.length() == 0) files = ApiClient.arr(data, "items");
                if (files.length() == 0) {
                    box.addView(Ui.lineText(act,
                        "No files in your account yet."));
                    return;
                }
                box.addView(Ui.lineText(act, "Files in my account, total "
                    + files.length()
                    + (files.length() == 1 ? " file" : " files")));
                for (int i = 0; i < files.length(); i++) {
                    JSONObject f = files.optJSONObject(i);
                    if (f == null) continue;
                    final String id = ApiClient.s(f, "id");
                    String name = ApiClient.s(f, "name");
                    if (name.isEmpty()) name = "File";
                    final String fileName = name;
                    long size = f.optLong("size", -1);
                    String label = name + ", account file"
                        + (size >= 0 ? ", " + fmtSize(size) : "");
                    String created = ApiClient.fmtDate(
                        ApiClient.s(f, "createdAt"));
                    if (!created.isEmpty()) label += ", " + created;
                    TextView line = Ui.lineText(act, label);
                    LinearLayout.LayoutParams p =
                        new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
                    p.topMargin = Math.round(10 * act.getResources()
                        .getDisplayMetrics().density);
                    box.addView(line, p);
                    final String url = ApiClient.s(f, "url");
                    if (!url.isEmpty()) {
                        screen.buttonIn(box, "Download " + fileName,
                            android.R.drawable.stat_sys_download,
                            new Ui.Action() {
                                public void run() {
                                    try {
                                        act.startActivity(new Intent(
                                            Intent.ACTION_VIEW,
                                            Uri.parse(url)));
                                    } catch (Exception ex) {
                                        screen.err("No app found to "
                                            + "download " + fileName + ".");
                                    }
                                }
                            });
                    }
                    if (!id.isEmpty()) {
                        screen.buttonIn(box,
                            "Delete " + fileName + " from my account",
                            android.R.drawable.ic_menu_delete,
                            new Ui.Action() {
                                public void run() {
                                    act.navShow(new Ui.Factory() {
                                        public Ui.Screen create() {
                                            return confirmAccountDelete(
                                                act, screen, box, id,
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
                    ? "Account files need internet. You are offline "
                        + "now; device files above still work."
                    : "Account files could not load. " + e.getMessage()));
            }
        });
    }

    private static Ui.Screen confirmAccountDelete(final MainActivity act,
            final Ui.Screen homeScreen, final LinearLayout box,
            final String id, final String name) {
        final Ui.Screen screen = new Ui.Screen(act, "Delete account file");
        screen.line("Delete " + name + " from my account? "
            + "This removes the account record.");
        screen.placeStatus();
        screen.button("Yes, delete " + name + " from my account",
            android.R.drawable.ic_menu_delete, new Ui.Action() {
                public void run() {
                    screen.info("Deleting, please wait");
                    ApiClient.call(act, "DELETE",
                        "/api/files/" + ApiClient.enc(id), null, true,
                        new ApiClient.Callback() {
                            public void onOk(JSONObject data) {
                                act.navPop();
                                loadAccount(act, homeScreen, box);
                                act.announceCurrent(
                                    "Deleted from my account: " + name);
                            }
                            public void onError(ApiClient.ApiException e) {
                                if (act.isCurrent(screen)) {
                                    screen.err(e.status == 0
                                        ? "Not deleted. Account files "
                                            + "need internet and you are "
                                            + "offline now."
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
