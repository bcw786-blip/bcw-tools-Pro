package __PACKAGE__;

import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.widget.Button;
import android.widget.LinearLayout;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * BCW Folders: one home for everything BCW Tools Pro makes.
 *
 * Every BCW tool saves under a "BCW Tools Pro" folder with a
 * named subfolder per tool / file type, so a member (or a
 * sighted helper) always knows where a BCW file went:
 *
 *   Movies/BCW Tools Pro/Screen Recordings
 *   Movies/BCW Tools Pro/Jumbo Video
 *   Music/BCW Tools Pro/Jumbo Audio
 *   Music/BCW Tools Pro/Voice Recordings
 *   Pictures/BCW Tools Pro/Jumbo Pictures
 *   Download/BCW Tools Pro/Jumbo Projects
 *   Download/BCW Tools Pro/App APKs
 *   Download/BCW Tools Pro/Contacts          (vcf files)
 *   Download/BCW Tools Pro/Documents
 *   Download/BCW Tools Pro/Map Places
 *
 * Why the top part differs (Movies / Music / Pictures /
 * Download): Android's scoped storage only lets an app write
 * into the shared storage through MediaStore, and MediaStore
 * keeps each kind of file in its own collection. A video
 * written to Download would not appear in the gallery, and a
 * picture written to Movies would not either. So the BCW part
 * of the path - "BCW Tools Pro/<subfolder>" - is identical
 * everywhere, and only the Android collection above it changes
 * with the file type. This needs no storage permission on
 * Android 10 and newer and keeps working if the broad storage
 * permission is ever removed for Play Store.
 *
 * Folders are created when first used: MediaStore has no empty
 * folders, a folder appears the moment its first file is
 * saved, which also keeps the phone free of empty BCW folders
 * for tools a member never opens. On Android 9 and older the
 * same relative paths are created as real folders.
 *
 * Other tools must save through here (createFile / copyToFolder)
 * instead of inventing their own paths, so the one-folder
 * promise stays true. Coordinator: register screen() as the
 * "BCW Folders" tool; feature key suggestion "tool:bcw-folders".
 */
public final class BcwFolders {
    private BcwFolders() {}

    public static final String ROOT = "BCW Tools Pro";

    public static final String SCREEN_RECORDINGS = "screen-recordings";
    public static final String JUMBO_VIDEO = "jumbo-video";
    public static final String JUMBO_AUDIO = "jumbo-audio";
    public static final String VOICE_RECORDINGS = "voice-recordings";
    public static final String JUMBO_PICTURES = "jumbo-pictures";
    public static final String JUMBO_PROJECTS = "jumbo-projects";
    public static final String APP_APKS = "app-apks";
    public static final String CONTACTS = "contacts";
    public static final String DOCUMENTS = "documents";
    public static final String MAP_PLACES = "map-places";

    /** One BCW subfolder. collection is the MediaStore kind:
     *  "video", "audio", "image" or "download". */
    public static final class Folder {
        public final String key;
        public final String label;
        public final String category;
        public final String collection;
        /** Path under the collection, e.g.
         *  "BCW Tools Pro/Screen Recordings". */
        public final String subPath;
        Folder(String key, String label, String category,
                String collection, String sub) {
            this.key = key;
            this.label = label;
            this.category = category;
            this.collection = collection;
            this.subPath = ROOT + "/" + sub;
        }
        /** Full shared-storage relative path, e.g.
         *  "Movies/BCW Tools Pro/Screen Recordings". */
        public String relativePath() {
            return collectionDir(collection) + "/" + subPath;
        }
        /** Spoken location, worded for a screen reader. */
        public String spokenPath() {
            return collectionDir(collection) + ", then " + ROOT
                + ", then " + label;
        }
    }

    private static final Folder[] FOLDERS = {
        new Folder(SCREEN_RECORDINGS, "Screen Recordings",
            "Videos", "video", "Screen Recordings"),
        new Folder(JUMBO_VIDEO, "Jumbo Video",
            "Videos", "video", "Jumbo Video"),
        new Folder(JUMBO_AUDIO, "Jumbo Audio",
            "Audio", "audio", "Jumbo Audio"),
        new Folder(VOICE_RECORDINGS, "Voice Recordings",
            "Audio", "audio", "Voice Recordings"),
        new Folder(JUMBO_PICTURES, "Jumbo Pictures",
            "Pictures and projects", "image", "Jumbo Pictures"),
        new Folder(JUMBO_PROJECTS, "Jumbo Projects",
            "Pictures and projects", "download", "Jumbo Projects"),
        new Folder(APP_APKS, "App APKs",
            "Apps, contacts and documents", "download", "App APKs"),
        new Folder(CONTACTS, "Contacts",
            "Apps, contacts and documents", "download", "Contacts"),
        new Folder(DOCUMENTS, "Documents",
            "Apps, contacts and documents", "download", "Documents"),
        new Folder(MAP_PLACES, "Map Places",
            "Apps, contacts and documents", "download", "Map Places"),
    };

    private static String collectionDir(String collection) {
        if ("video".equals(collection)) return Environment.DIRECTORY_MOVIES;
        if ("audio".equals(collection)) return Environment.DIRECTORY_MUSIC;
        if ("image".equals(collection)) return Environment.DIRECTORY_PICTURES;
        return Environment.DIRECTORY_DOWNLOADS;
    }

    public static Folder folder(String key) {
        for (Folder f : FOLDERS) if (f.key.equals(key)) return f;
        return FOLDERS[FOLDERS.length - 1];
    }

    public static Folder[] allFolders() { return FOLDERS.clone(); }

    // ================= Saving =================

    /** A file being written: write to uri, then finishFile()
     *  (or discardFile() on failure). name is the real saved
     *  name, which MediaStore may have adjusted to avoid a
     *  clash. */
    public static final class Created {
        public final Uri uri;
        public final String name;
        public final Folder folder;
        Created(Uri uri, String name, Folder folder) {
            this.uri = uri; this.name = name; this.folder = folder;
        }
    }

    /**
     * Create an empty file in a BCW folder, ready to write.
     * Android 10+: MediaStore row with IS_PENDING, so no
     * half-written file shows in the gallery. Older: a real
     * file (needs the storage permission the app already asks
     * for at first run; the folder is created here, on use).
     */
    public static Created createFile(Context ctx, String folderKey,
            String displayName, String mime) throws Exception {
        Folder f = folder(folderKey);
        String name = sanitize(displayName);
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            if (mime != null) {
                values.put(MediaStore.MediaColumns.MIME_TYPE, mime);
            }
            values.put(MediaStore.MediaColumns.RELATIVE_PATH,
                f.relativePath());
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri uri = ctx.getContentResolver().insert(
                collectionUri(f.collection), values);
            if (uri == null) throw new Exception("MediaStore insert failed");
            String real = displayNameOf(ctx, uri);
            return new Created(uri,
                real == null || real.isEmpty() ? name : real, f);
        }
        File dir = directDir(f);
        if (!dir.exists() && !dir.mkdirs()) {
            throw new Exception("Folder could not be created");
        }
        File file = uniqueFile(dir, name);
        if (!file.createNewFile()) {
            throw new Exception("File could not be created");
        }
        return new Created(Uri.fromFile(file), file.getName(), f);
    }

    /** Mark a created file finished and visible everywhere. */
    public static void finishFile(Context ctx, Created created) {
        if (created == null) return;
        try {
            if (Build.VERSION.SDK_INT >= 29
                    && "content".equals(created.uri.getScheme())) {
                ContentValues done = new ContentValues();
                done.put(MediaStore.MediaColumns.IS_PENDING, 0);
                ctx.getContentResolver().update(created.uri, done,
                    null, null);
            } else if ("file".equals(created.uri.getScheme())) {
                MediaScannerConnection.scanFile(ctx,
                    new String[]{created.uri.getPath()}, null, null);
            }
        } catch (Exception ignored) {}
    }

    /** Remove a created file after a failed write. */
    public static void discardFile(Context ctx, Created created) {
        if (created == null) return;
        try {
            if ("content".equals(created.uri.getScheme())) {
                ctx.getContentResolver().delete(created.uri, null, null);
            } else {
                File file = new File(created.uri.getPath());
                if (file.exists()) file.delete();
            }
        } catch (Exception ignored) {}
    }

    /** Copy a stream into a BCW folder in one call. */
    public static Created copyToFolder(Context ctx, String folderKey,
            String displayName, String mime, InputStream in)
            throws Exception {
        Created created = createFile(ctx, folderKey, displayName, mime);
        try {
            OutputStream out = ctx.getContentResolver()
                .openOutputStream(created.uri);
            if (out == null) throw new Exception("No output stream");
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.close();
        } catch (Exception e) {
            discardFile(ctx, created);
            throw e;
        }
        finishFile(ctx, created);
        return created;
    }

    /** Copy a real file into a BCW folder (APK extraction,
     *  Jumbo export of a finished render, vcf export). */
    public static Created copyFileToFolder(Context ctx, String folderKey,
            String displayName, String mime, File source)
            throws Exception {
        InputStream in = new FileInputStream(source);
        try {
            return copyToFolder(ctx, folderKey, displayName, mime, in);
        } finally {
            try { in.close(); } catch (Exception ignored) {}
        }
    }

    private static Uri collectionUri(String collection) {
        if ("video".equals(collection)) {
            return MediaStore.Video.Media.EXTERNAL_CONTENT_URI;
        }
        if ("audio".equals(collection)) {
            return MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
        }
        if ("image".equals(collection)) {
            return MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
        }
        if (Build.VERSION.SDK_INT >= 29) {
            return MediaStore.Downloads.EXTERNAL_CONTENT_URI;
        }
        return MediaStore.Files.getContentUri("external");
    }

    @SuppressWarnings("deprecation")
    private static File directDir(Folder f) {
        return new File(Environment.getExternalStorageDirectory(),
            f.relativePath());
    }

    private static File uniqueFile(File dir, String name) {
        File file = new File(dir, name);
        if (!file.exists()) return file;
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        for (int i = 1; i < 1000; i++) {
            file = new File(dir, base + " (" + i + ")" + ext);
            if (!file.exists()) return file;
        }
        return new File(dir, base + " " + System.currentTimeMillis() + ext);
    }

    /** Safe file name: no path separators or control characters,
     *  never empty, length capped. Keeps Urdu and other scripts. */
    public static String sanitize(String name) {
        if (name == null) name = "";
        name = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", " ")
            .replaceAll("\\s+", " ").trim();
        if (name.isEmpty() || ".".equals(name) || "..".equals(name)) {
            name = "BCW file";
        }
        if (name.length() > 120) {
            int dot = name.lastIndexOf('.');
            String ext = dot > 0 && name.length() - dot <= 10
                ? name.substring(dot) : "";
            name = name.substring(0, 120 - ext.length()).trim() + ext;
        }
        return name;
    }

    /** "BCW Screen Recording 2026-12-29 16-30-05.mp4" style name:
     *  spoken-friendly, sorts by date, unique to the second. */
    public static String timestampName(String prefix, String extension) {
        String stamp = new SimpleDateFormat("yyyy-MM-dd HH-mm-ss",
            Locale.US).format(new Date());
        String ext = extension == null ? "" : extension;
        if (!ext.isEmpty() && !ext.startsWith(".")) ext = "." + ext;
        return sanitize(prefix + " " + stamp) + ext;
    }

    public static String displayNameOf(Context ctx, Uri uri) {
        Cursor c = null;
        try {
            c = ctx.getContentResolver().query(uri,
                new String[]{MediaStore.MediaColumns.DISPLAY_NAME},
                null, null, null);
            if (c != null && c.moveToFirst()) return c.getString(0);
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        return null;
    }

    // ================= Listing =================

    public static final class Item {
        public final Uri uri;
        public final String name;
        public final String mime;
        public final long size;
        public final long modifiedSeconds;
        Item(Uri uri, String name, String mime, long size, long mod) {
            this.uri = uri; this.name = name; this.mime = mime;
            this.size = size; this.modifiedSeconds = mod;
        }
        public String spoken() {
            String when = modifiedSeconds > 0
                ? new SimpleDateFormat("d MMMM yyyy, h:mm a", Locale.US)
                    .format(new Date(modifiedSeconds * 1000L))
                : "";
            return name + ", size " + spokenSize(size)
                + (when.isEmpty() ? "" : ", saved " + when);
        }
    }

    public static String spokenSize(long bytes) {
        if (bytes < 1024) return bytes + " bytes";
        if (bytes < 1024 * 1024) {
            return Math.round(bytes / 1024.0) + " kilobytes";
        }
        double mb = bytes / (1024.0 * 1024.0);
        if (mb < 1024) {
            return String.format(Locale.US, "%.1f megabytes", mb);
        }
        return String.format(Locale.US, "%.2f gigabytes", mb / 1024.0);
    }

    /** Files in one BCW folder, newest first. Blocking: call
     *  from a background thread. */
    public static List<Item> listFiles(Context ctx, String folderKey) {
        Folder f = folder(folderKey);
        List<Item> out = new ArrayList<Item>();
        if (Build.VERSION.SDK_INT >= 29) {
            String[] projection = {
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.MIME_TYPE,
                MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.DATE_MODIFIED};
            String selection = MediaStore.MediaColumns.RELATIVE_PATH
                + "=? OR " + MediaStore.MediaColumns.RELATIVE_PATH + "=?";
            String[] args = {f.relativePath(), f.relativePath() + "/"};
            Cursor c = null;
            try {
                c = ctx.getContentResolver().query(
                    collectionUri(f.collection), projection, selection,
                    args, MediaStore.MediaColumns.DATE_MODIFIED + " DESC");
                while (c != null && c.moveToNext()) {
                    Uri uri = ContentUris.withAppendedId(
                        collectionUri(f.collection), c.getLong(0));
                    out.add(new Item(uri, c.getString(1), c.getString(2),
                        c.getLong(3), c.getLong(4)));
                }
            } catch (Exception ignored) {
            } finally {
                if (c != null) c.close();
            }
            return out;
        }
        File[] files = directDir(f).listFiles();
        if (files != null) {
            java.util.Arrays.sort(files,
                new java.util.Comparator<File>() {
                    public int compare(File a, File b) {
                        return Long.compare(b.lastModified(),
                            a.lastModified());
                    }
                });
            for (File file : files) {
                if (file.isFile()) {
                    out.add(new Item(Uri.fromFile(file), file.getName(),
                        mimeOf(file.getName()), file.length(),
                        file.lastModified() / 1000L));
                }
            }
        }
        return out;
    }

    public static String mimeOf(String name) {
        String lower = name == null ? "" : name.toLowerCase(Locale.US);
        if (lower.endsWith(".mp4") || lower.endsWith(".m4v")) return "video/mp4";
        if (lower.endsWith(".mkv")) return "video/x-matroska";
        if (lower.endsWith(".webm")) return "video/webm";
        if (lower.endsWith(".mp3")) return "audio/mpeg";
        if (lower.endsWith(".m4a") || lower.endsWith(".aac")) return "audio/mp4";
        if (lower.endsWith(".wav")) return "audio/wav";
        if (lower.endsWith(".ogg") || lower.endsWith(".opus")) return "audio/ogg";
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".webp")) return "image/webp";
        if (lower.endsWith(".apk")) {
            return "application/vnd.android.package-archive";
        }
        if (lower.endsWith(".vcf")) return "text/x-vcard";
        if (lower.endsWith(".pdf")) return "application/pdf";
        if (lower.endsWith(".txt")) return "text/plain";
        return "application/octet-stream";
    }

    // ================= Screens =================

    /** BCW Folders home: categories first, never one long list. */
    public static Ui.Screen screen(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "BCW Folders");
        screen.hint("Everything BCW Tools Pro saves lives in a "
            + ROOT + " folder, with one subfolder for each tool. "
            + "Choose a category.");
        String lastCategory = null;
        final List<Button> folderButtons = new ArrayList<Button>();
        final List<Folder> buttonFolders = new ArrayList<Folder>();
        for (final Folder f : FOLDERS) {
            if (!f.category.equals(lastCategory)) {
                lastCategory = f.category;
                screen.subheading(f.category);
            }
            Button btn = screen.button(f.label + ". Saved in "
                + f.spokenPath(), new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return folderScreen(act, f.key);
                        }
                    });
                }
            });
            Ui.compactListItem(act, btn);
            folderButtons.add(btn);
            buttonFolders.add(f);
        }
        screen.subheading("About these folders");
        screen.button("Where BCW files are saved, and why",
            new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return aboutScreen(act);
                        }
                    });
                }
            });
        // Counts arrive in the background; the screen is usable
        // at once and each label gains its count when known.
        new Thread(new Runnable() {
            public void run() {
                final int[] counts = new int[buttonFolders.size()];
                for (int i = 0; i < buttonFolders.size(); i++) {
                    counts[i] = listFiles(act,
                        buttonFolders.get(i).key).size();
                }
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (!act.isCurrent(screen)) return;
                        for (int i = 0; i < folderButtons.size(); i++) {
                            Folder f = buttonFolders.get(i);
                            Ui.relabel(folderButtons.get(i),
                                f.label + ", total " + counts[i]
                                + (counts[i] == 1 ? " file" : " files")
                                + ". Saved in " + f.spokenPath());
                        }
                    }
                });
            }
        }, "bcw-folders-count").start();
        return screen;
    }

    private static Ui.Screen aboutScreen(final MainActivity act) {
        Ui.Screen screen = new Ui.Screen(act, "About BCW Folders");
        screen.line("Every file BCW Tools Pro makes is saved in a "
            + ROOT + " folder, inside a subfolder named for its "
            + "tool: screen recordings, Jumbo audio, video and "
            + "pictures, Jumbo projects, app APK files, contacts "
            + "as vcf files, documents and saved map places.");
        screen.line("Android keeps each kind of file in its own "
            + "place, so videos sit under Movies, audio under "
            + "Music, pictures under Pictures, and APK, vcf, "
            + "project and document files under Download. Inside "
            + "each of those, the folder is always " + ROOT
            + ", then the tool name. That is how Android requires "
            + "it, and it is also why BCW videos and pictures "
            + "appear in your gallery like any other file.");
        screen.line("A subfolder is created when it is first used. "
            + "If you have never made a screen recording, there is "
            + "no Screen Recordings folder yet; it appears with "
            + "your first recording. Android does not keep empty "
            + "folders in shared storage, so this also keeps your "
            + "phone tidy.");
        screen.line("These are ordinary files in your phone "
            + "storage. They stay if you uninstall BCW Tools Pro, "
            + "and you can copy, share or delete them with any "
            + "file manager.");
        return screen;
    }

    /** One subfolder: its files, newest first, paged by a
     *  Show more button so a huge folder stays swipeable. */
    public static Ui.Screen folderScreen(final MainActivity act,
            final String folderKey) {
        final Folder f = folder(folderKey);
        final Ui.Screen screen = new Ui.Screen(act, f.label);
        screen.hint("Saved in " + f.spokenPath() + ".");
        final LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        screen.add(box, 4);
        screen.placeStatus();
        screen.info("Loading files, please wait");
        new Thread(new Runnable() {
            public void run() {
                final List<Item> items = listFiles(act, folderKey);
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (!act.isCurrent(screen)) return;
                        renderItems(act, screen, box, f, items, 50);
                    }
                });
            }
        }, "bcw-folder-list").start();
        return screen;
    }

    private static void renderItems(final MainActivity act,
            final Ui.Screen screen, final LinearLayout box,
            final Folder f, final List<Item> items, final int shown) {
        box.removeAllViews();
        if (items.isEmpty()) {
            screen.info("No files here yet. This folder is created "
                + "when " + f.label + " is first used, and files "
                + "will appear here after that.");
            return;
        }
        screen.ok("Total " + items.size()
            + (items.size() == 1 ? " file" : " files")
            + ", newest first.");
        int limit = Math.min(shown, items.size());
        for (int i = 0; i < limit; i++) {
            final Item item = items.get(i);
            Button btn = screen.buttonIn(box, item.spoken(), 0,
                new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return itemScreen(act, f, item);
                            }
                        });
                    }
                });
            Ui.compactListItem(act, btn);
            Ui.setStableKey(btn, "bcwfile:" + item.uri);
        }
        if (items.size() > limit) {
            screen.buttonIn(box, "Show more files. Showing " + limit
                + " of total " + items.size() + " files",
                0, new Ui.Action() {
                    public void run() {
                        renderItems(act, screen, box, f, items,
                            shown + 50);
                    }
                });
        }
    }

    private static Ui.Screen itemScreen(final MainActivity act,
            final Folder f, final Item item) {
        final Ui.Screen screen = new Ui.Screen(act, item.name);
        screen.line("Folder, " + f.label + ", saved in "
            + f.spokenPath() + ".");
        screen.line("Size, " + spokenSize(item.size) + ".");
        screen.placeStatus();
        screen.button("Open this file", new Ui.Action() {
            public void run() { openItem(act, screen, item); }
        });
        screen.button("Share this file", new Ui.Action() {
            public void run() { shareItem(act, screen, item); }
        });
        screen.button("Delete this file", new Ui.Action() {
            public void run() {
                Ui.confirm(act, "Delete " + item.name
                    + "? This cannot be undone.", new Ui.Action() {
                    public void run() {
                        boolean deleted = false;
                        try {
                            if ("content".equals(
                                    item.uri.getScheme())) {
                                deleted = act.getContentResolver()
                                    .delete(item.uri, null, null) > 0;
                            } else {
                                deleted = new File(item.uri.getPath())
                                    .delete();
                            }
                        } catch (Exception ignored) {}
                        if (deleted) {
                            act.announceCurrent(item.name + " deleted.");
                            act.navBack();
                        } else {
                            screen.err("The file could not be "
                                + "deleted from here. You can delete "
                                + "it with a file manager.");
                        }
                    }
                });
            }
        });
        return screen;
    }

    public static void openItem(MainActivity act, Ui.Screen screen,
            Item item) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(item.uri,
                item.mime == null ? mimeOf(item.name) : item.mime);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            act.startActivity(intent);
        } catch (Exception e) {
            screen.err("No app on this phone can open this file. "
                + "You can share it instead.");
        }
    }

    public static void shareItem(MainActivity act, Ui.Screen screen,
            Item item) {
        shareUri(act, screen, item.uri,
            item.mime == null ? mimeOf(item.name) : item.mime,
            "Share " + item.name);
    }

    /** Share any BCW folder file through the system share sheet. */
    public static void shareUri(MainActivity act, Ui.Screen screen,
            Uri uri, String mime, String chooserTitle) {
        try {
            Intent intent = new Intent(Intent.ACTION_SEND);
            intent.setType(mime == null ? "application/octet-stream"
                : mime);
            intent.putExtra(Intent.EXTRA_STREAM, uri);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            act.startActivity(Intent.createChooser(intent, chooserTitle));
        } catch (Exception e) {
            screen.err("Sharing could not open on this phone. "
                + "The file is saved in its BCW folder.");
        }
    }
}
