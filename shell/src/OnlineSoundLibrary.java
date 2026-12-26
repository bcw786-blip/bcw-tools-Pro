package __PACKAGE__;

import android.content.Context;
import android.content.Intent;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * BCW Jumbo Media Editor online music and sound-effects
 * library (owner orders 2026-12-26, local hold).
 *
 * Source: Openverse (openverse.org), the WordPress project's
 * index of openly licensed media, queried in-app over its
 * public API. Only CC0 and CC BY items are ever shown: the
 * request asks for license=cc0,by and every result is
 * checked again on the phone, so NonCommercial, ShareAlike,
 * NoDerivatives and unknown licences cannot slip through.
 * No pirated or unlicensed material, and no bundled offline
 * pack (owner decision).
 *
 * Each item has a Play/Stop toggle and a Download button.
 * Downloads go ONLY to BCW's private app storage
 * (files/online_sounds), never to Downloads or Music, and
 * there is no save-to-phone option (owner decision). They
 * stay available for selection and placement in the editor
 * until app data is cleared or the app is uninstalled.
 *
 * Credit: CC0 needs no credit. CC BY credit text is
 * prepared for every item, stored with the download, and
 * the member is told where to place it (for example the
 * YouTube video description). Final use is the member's
 * choice.
 *
 * Entry points for the central worker:
 *   OnlineSoundLibrary.onlineSoundLibraryScreen(act)
 *   OnlineSoundLibrary.onlineSoundLibraryScreen(act,
 *       "music" | "sound_effect" | null, pickCallback)
 *   OnlineSoundLibrary.downloadedSoundsScreen(act, cb)
 *   OnlineSoundLibrary.downloadedItems(act)
 *   OnlineSoundLibrary.allCreditsText(act)
 */
public final class OnlineSoundLibrary {
    private OnlineSoundLibrary() {}

    public static final class LibraryItem {
        public String id = "";
        public String title = "";
        public String creator = "";
        public String license = "";        // "cc0" or "by"
        public String licenseVersion = "";
        public String licenseUrl = "";
        public String sourceUrl = "";      // item page
        public String downloadUrl = "";
        public String attribution = "";
        public String category = "";       // music/sound_effect
        public String fileType = "";
        public long durationMs;
        public long fileSize;
        public File localFile;             // when downloaded

        public boolean creditRequired() {
            return "by".equals(license);
        }
        public String licenseLabel() {
            if ("cc0".equals(license)) {
                return "CC0, free to use, no credit required";
            }
            return "CC BY " + licenseVersion
                + ", free to use with credit";
        }
        /** Ready-to-paste credit line. */
        public String creditText() {
            if (attribution != null
                    && !attribution.trim().isEmpty()) {
                return attribution.trim();
            }
            StringBuilder b = new StringBuilder();
            b.append('"').append(title).append('"');
            if (!creator.isEmpty()) {
                b.append(" by ").append(creator);
            }
            if ("cc0".equals(license)) {
                b.append(" is marked with CC0 1.0.");
            } else {
                b.append(" is licensed under CC BY ")
                    .append(licenseVersion).append('.');
            }
            if (!sourceUrl.isEmpty()) {
                b.append(" Source: ").append(sourceUrl);
            }
            if (!licenseUrl.isEmpty()) {
                b.append(" Licence: ").append(licenseUrl);
            }
            return b.toString();
        }
        public String spokenSummary() {
            StringBuilder b = new StringBuilder();
            b.append(title.isEmpty() ? "Untitled" : title);
            if (!creator.isEmpty()) {
                b.append(", by ").append(creator);
            }
            if (durationMs > 0) {
                b.append(", length ")
                    .append(formatDuration(durationMs));
            }
            b.append(", ").append(licenseLabel()).append('.');
            return b.toString();
        }
    }

    public interface PickCallback {
        void onPicked(LibraryItem item);
    }

    private static String formatDuration(long ms) {
        long s = Math.round(ms / 1000.0);
        if (s < 60) return s + (s == 1 ? " second" : " seconds");
        return (s / 60) + " minutes " + (s % 60) + " seconds";
    }

    // ---------- private storage + index ----------

    private static File libraryDir(Context ctx) {
        File dir = new File(ctx.getFilesDir(), "online_sounds");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }
    private static File indexFile(Context ctx) {
        return new File(libraryDir(ctx), "index.json");
    }

    /** Downloaded items, for editor selection/placement. */
    public static List<LibraryItem> downloadedItems(
            Context ctx) {
        List<LibraryItem> out = new ArrayList<LibraryItem>();
        try {
            File f = indexFile(ctx);
            if (!f.exists()) return out;
            StringBuilder sb = new StringBuilder();
            BufferedReader reader = new BufferedReader(
                new InputStreamReader(new FileInputStream(f),
                    "UTF-8"));
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line);
            }
            reader.close();
            JSONArray arr = new JSONArray(sb.toString());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                LibraryItem item = fromJson(o);
                String fileName = o.optString("file_name", "");
                File local = new File(libraryDir(ctx), fileName);
                if (!fileName.isEmpty() && local.exists()
                        && local.length() > 0) {
                    item.localFile = local;
                    out.add(item);
                }
            }
        } catch (Exception ignored) {}
        return out;
    }

    private static LibraryItem fromJson(JSONObject o) {
        LibraryItem item = new LibraryItem();
        item.id = o.optString("id", "");
        item.title = o.optString("title", "");
        item.creator = o.optString("creator", "");
        item.license = o.optString("license", "");
        item.licenseVersion = o.optString("license_version", "");
        item.licenseUrl = o.optString("license_url", "");
        item.sourceUrl = o.optString("foreign_landing_url",
            o.optString("source_url", ""));
        item.downloadUrl = o.optString("url",
            o.optString("download_url", ""));
        item.attribution = o.optString("attribution", "");
        item.category = o.optString("category", "");
        if ("null".equals(item.category)) item.category = "";
        item.fileType = o.optString("filetype", "");
        item.durationMs = o.optLong("duration", 0);
        item.fileSize = o.optLong("filesize", 0);
        return item;
    }

    private static synchronized void saveIndex(Context ctx,
            List<LibraryItem> items) throws Exception {
        JSONArray arr = new JSONArray();
        for (LibraryItem item : items) {
            JSONObject o = new JSONObject();
            o.put("id", item.id);
            o.put("title", item.title);
            o.put("creator", item.creator);
            o.put("license", item.license);
            o.put("license_version", item.licenseVersion);
            o.put("license_url", item.licenseUrl);
            o.put("source_url", item.sourceUrl);
            o.put("download_url", item.downloadUrl);
            o.put("attribution", item.attribution);
            o.put("category", item.category);
            o.put("filetype", item.fileType);
            o.put("duration", item.durationMs);
            o.put("filesize", item.fileSize);
            o.put("file_name", item.localFile == null ? ""
                : item.localFile.getName());
            arr.put(o);
        }
        File tmp = new File(libraryDir(ctx), "index.json.tmp");
        OutputStream os = new FileOutputStream(tmp);
        os.write(arr.toString().getBytes("UTF-8"));
        os.close();
        if (!tmp.renameTo(indexFile(ctx))) {
            // Fall back to a direct write.
            OutputStream direct =
                new FileOutputStream(indexFile(ctx));
            direct.write(arr.toString().getBytes("UTF-8"));
            direct.close();
            tmp.delete();
        }
    }

    private static boolean isDownloaded(Context ctx,
            String id) {
        for (LibraryItem item : downloadedItems(ctx)) {
            if (item.id.equals(id)) return true;
        }
        return false;
    }

    /** Credit block for every downloaded CC BY item, ready
     *  to paste into a video description. */
    public static String allCreditsText(Context ctx) {
        StringBuilder b = new StringBuilder();
        for (LibraryItem item : downloadedItems(ctx)) {
            if (item.creditRequired()) {
                if (b.length() > 0) b.append("\n");
                b.append(item.creditText());
            }
        }
        return b.toString();
    }

    // ---------- screens ----------

    public static Ui.Screen onlineSoundLibraryScreen(
            final MainActivity act) {
        return onlineSoundLibraryScreen(act, null, null);
    }

    public static Ui.Screen onlineSoundLibraryScreen(
            final MainActivity act, final String category,
            final PickCallback cb) {
        return new Library(act, category, cb).build();
    }

    public static Ui.Screen downloadedSoundsScreen(
            final MainActivity act, final PickCallback cb) {
        Library lib = new Library(act, null, cb);
        return lib.buildDownloaded();
    }

    private static final String[] CATEGORIES = {
        "Music and sound effects",
        "Background music only",
        "Sound effects only"
    };
    private static final String[] LICENCES = {
        "CC0 and CC BY (CC BY needs a credit line)",
        "CC0 only (no credit ever needed)"
    };

    private static final class Library {
        final MainActivity act;
        final PickCallback cb;
        Ui.Screen screen;
        EditText searchField;
        Spinner categorySpin;
        Spinner licenceSpin;
        LinearLayout resultsBox;
        TextView countLine;
        Ui.ProgressLine progress;
        MediaPlayer player;
        String playingId = "";
        Button playingButton;
        int page = 1;
        int pageCount = 1;
        String lastQuery = "";
        boolean searching;
        final Handler handler = new Handler(Looper.getMainLooper());

        Library(MainActivity act, String category,
                PickCallback cb) {
            this.act = act;
            this.cb = cb;
            this.initialCategory = category;
        }
        final String initialCategory;

        Ui.Screen build() {
            screen = new Ui.Screen(act,
                "Online music and sound effects");
            NativeTools.backButton(screen);
            screen.hint("Free music and sound effects from "
                + "Openverse, an index of openly licensed "
                + "media. Only CC0 and CC BY items are shown. "
                + "Play any item to hear it, then Download to "
                + "keep it inside BCW for your audio and "
                + "video. Downloads stay in BCW's private "
                + "storage; they are not saved to Downloads "
                + "or Music, and they remain until app data "
                + "is cleared or the app is uninstalled. "
                + "Internet is needed for searching, playing "
                + "and downloading.");
            countLine = screen.line("Search to see results. "
                + "English words work best, for example calm "
                + "piano, rain, whoosh or applause.");
            int catSel = "music".equals(initialCategory) ? 1
                : "sound_effect".equals(initialCategory) ? 2 : 0;
            categorySpin = NativeTools.spinner(screen,
                "Kind", CATEGORIES);
            categorySpin.setSelection(catSel);
            licenceSpin = NativeTools.spinner(screen,
                "Licence", LICENCES);
            searchField = screen.searchRow(
                "Search music and sound effects",
                "Type English words, then Search",
                new Ui.Action() { public void run() {
                    page = 1;
                    search();
                }},
                new Ui.Action() { public void run() {
                    resultsBox.removeAllViews();
                    countLine.setText("Search cleared.");
                }});
            screen.subheading("Quick searches");
            String[][] quick = {
                {"Calm background music", "calm piano",
                    "music"},
                {"Happy background music", "happy ukulele",
                    "music"},
                {"Nature and rain", "rain birds", "sound"},
                {"Whoosh and transition effects", "whoosh",
                    "sound"},
                {"Applause and crowd", "applause", "sound"},
                {"Bell and notification sounds", "bell",
                    "sound"},
                {"Drums and rhythm", "drum loop", "music"},
                {"Islamic nasheed style music",
                    "nasheed instrumental", "music"},
            };
            for (final String[] q : quick) {
                screen.button(q[0], new Ui.Action() {
                    public void run() {
                        searchField.setText(q[1]);
                        categorySpin.setSelection(
                            "music".equals(q[2]) ? 1 : 2);
                        page = 1;
                        search();
                    }});
            }
            screen.button("Downloaded music and effects, "
                + "total " + downloadedItems(act).size()
                + " items", new Ui.Action() {
                    public void run() {
                        stopPlayer();
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return new Library(act, null, cb)
                                    .buildDownloaded();
                            }});
                    }});
            screen.placeStatus();
            progress = screen.progressLine("Download progress");
            progress.setVisible(false);
            resultsBox = new LinearLayout(act);
            resultsBox.setOrientation(LinearLayout.VERTICAL);
            screen.add(resultsBox, 6);
            NativeTools.backButton(screen);
            screen.onHide = new Runnable() {
                public void run() { stopPlayer(); }
            };
            return screen;
        }

        Ui.Screen buildDownloaded() {
            screen = new Ui.Screen(act,
                "Downloaded music and effects");
            NativeTools.backButton(screen);
            List<LibraryItem> items = downloadedItems(act);
            long total = 0;
            for (LibraryItem item : items) {
                total += item.localFile.length();
            }
            screen.hint("These items are stored privately "
                + "inside BCW and can be placed in your audio "
                + "and video. They are not in Downloads or "
                + "Music, and there is no save-to-phone "
                + "option. They stay until app data is "
                + "cleared or the app is uninstalled.");
            countLine = screen.line("Total " + items.size()
                + " downloaded items, using "
                + String.format(Locale.US, "%.1f",
                    total / 1048576.0) + " MB.");
            String credits = allCreditsText(act);
            if (!credits.isEmpty()) {
                screen.button("Copy all credit lines for "
                    + "your video description",
                    new Ui.Action() { public void run() {
                        NativeTools.copyText(act,
                            allCreditsText(act),
                            "All credit lines copied. Paste "
                            + "them in your YouTube video "
                            + "description, or wherever your "
                            + "video or audio is published.",
                            screen);
                    }});
            }
            screen.placeStatus();
            progress = screen.progressLine("Download progress");
            progress.setVisible(false);
            resultsBox = new LinearLayout(act);
            resultsBox.setOrientation(LinearLayout.VERTICAL);
            screen.add(resultsBox, 6);
            if (items.isEmpty()) {
                TextView empty = Ui.lineText(act,
                    "Nothing downloaded yet. Search the online "
                    + "library and download music or effects "
                    + "to use them here.");
                resultsBox.addView(empty,
                    Ui.matchWrapParams(act, 10));
            }
            for (LibraryItem item : items) {
                addItemRow(item, true);
            }
            NativeTools.backButton(screen);
            screen.onHide = new Runnable() {
                public void run() { stopPlayer(); }
            };
            return screen;
        }

        // ----- search -----

        void search() {
            if (searching) return;
            String query = searchField.getText() == null ? ""
                : searchField.getText().toString().trim();
            if (query.isEmpty()) {
                screen.info("Type search words first, for "
                    + "example calm piano or whoosh.");
                return;
            }
            lastQuery = query;
            searching = true;
            stopPlayer();
            countLine.setText("Searching, please wait.");
            screen.info("Searching, please wait");
            final int cat = categorySpin
                .getSelectedItemPosition();
            final boolean cc0Only = licenceSpin
                .getSelectedItemPosition() == 1;
            final int wantedPage = page;
            new Thread(new Runnable() {
                public void run() {
                    try {
                        StringBuilder url = new StringBuilder(
                            "https://api.openverse.org/v1/audio/?q=");
                        url.append(URLEncoder.encode(lastQuery,
                            "UTF-8"));
                        url.append("&license=")
                            .append(cc0Only ? "cc0" : "cc0,by");
                        if (cat == 1) {
                            url.append("&category=music");
                        } else if (cat == 2) {
                            url.append("&category=sound_effect");
                        }
                        url.append("&page_size=20&page=")
                            .append(wantedPage);
                        url.append("&filter_dead=false");
                        String body = httpGet(url.toString());
                        JSONObject root = new JSONObject(body);
                        final int total = root.optInt(
                            "result_count", 0);
                        pageCount = Math.max(1,
                            root.optInt("page_count", 1));
                        JSONArray results =
                            root.optJSONArray("results");
                        final List<LibraryItem> items =
                            new ArrayList<LibraryItem>();
                        if (results != null) {
                            for (int i = 0;
                                    i < results.length(); i++) {
                                JSONObject o =
                                    results.optJSONObject(i);
                                if (o == null) continue;
                                if (o.optBoolean("mature",
                                        false)) {
                                    continue;
                                }
                                LibraryItem item = fromJson(o);
                                // Licence gate, checked again
                                // on the phone.
                                if (!"cc0".equals(item.license)
                                        && !"by".equals(
                                            item.license)) {
                                    continue;
                                }
                                if (cc0Only && !"cc0".equals(
                                        item.license)) {
                                    continue;
                                }
                                if (!item.downloadUrl
                                        .startsWith("https://")) {
                                    continue;
                                }
                                String ft = item.fileType
                                    .toLowerCase(Locale.US);
                                if (!ft.isEmpty()
                                        && !ft.equals("mp3")
                                        && !ft.equals("ogg")
                                        && !ft.equals("wav")
                                        && !ft.equals("m4a")
                                        && !ft.equals("flac")) {
                                    continue;
                                }
                                if (cat == 1) {
                                    item.category = "music";
                                } else if (cat == 2) {
                                    item.category =
                                        "sound_effect";
                                }
                                items.add(item);
                            }
                        }
                        handler.post(new Runnable() {
                            public void run() {
                                searching = false;
                                showResults(items, total);
                            }});
                    } catch (final Exception e) {
                        handler.post(new Runnable() {
                            public void run() {
                                searching = false;
                                countLine.setText(
                                    "Search failed.");
                                String msg = e.getMessage();
                                if (msg != null
                                        && msg.contains("429")) {
                                    screen.err("The library is "
                                        + "busy and asked us to "
                                        + "slow down. Wait a "
                                        + "minute and search "
                                        + "again.");
                                } else {
                                    screen.err("Search could "
                                        + "not finish. Check "
                                        + "the internet "
                                        + "connection and try "
                                        + "again.");
                                }
                            }});
                    }
                }}, "bcw-library-search").start();
        }

        void showResults(List<LibraryItem> items, int total) {
            resultsBox.removeAllViews();
            if (items.isEmpty()) {
                countLine.setText("No results for " + lastQuery
                    + " with this licence choice. Try simpler "
                    + "English words, or allow CC BY items.");
                screen.info("No results. Try simpler English "
                    + "words, or allow CC BY items.");
                return;
            }
            countLine.setText("Page " + page + " of "
                + pageCount + ", total " + total
                + " results for " + lastQuery
                + ". Showing " + items.size() + " items.");
            screen.ok("Total " + items.size()
                + " items on this page. Swipe through them; "
                + "each item has Play and Download buttons.");
            for (LibraryItem item : items) {
                addItemRow(item, false);
            }
            if (page < pageCount) {
                Button next = screen.buttonIn(resultsBox,
                    "Next page, page " + (page + 1) + " of "
                        + pageCount, 0, new Ui.Action() {
                        public void run() {
                            page++;
                            search();
                        }});
                Ui.setStableKey(next, "library-next-page");
            }
            if (page > 1) {
                screen.buttonIn(resultsBox,
                    "Previous page, page " + (page - 1),
                    0, new Ui.Action() {
                        public void run() {
                            page--;
                            search();
                        }});
            }
        }

        // ----- item rows: title, Play toggle, Download -----

        void addItemRow(final LibraryItem item,
                final boolean downloadedList) {
            Button title = screen.buttonIn(resultsBox,
                item.spokenSummary()
                    + " Tap for credit and details.", 0,
                new Ui.Action() { public void run() {
                    showCredit(item);
                }});
            Ui.setStableKey(title, "library-item-" + item.id);
            final Button[] playRef = new Button[1];
            playRef[0] = screen.buttonIn(resultsBox,
                "Play: " + item.title, 0, new Ui.Action() {
                    public void run() {
                        togglePlay(item, playRef[0]);
                    }});
            boolean already = downloadedList
                || isDownloaded(act, item.id);
            if (already) {
                screen.buttonIn(resultsBox,
                    "Use in editor: " + item.title, 0,
                    new Ui.Action() { public void run() {
                        useInEditor(item);
                    }});
                if (downloadedList) {
                    screen.buttonIn(resultsBox,
                        "Credit: " + item.title, 0,
                        new Ui.Action() { public void run() {
                            showCredit(item);
                        }});
                    screen.buttonIn(resultsBox,
                        "Delete download: " + item.title, 0,
                        new Ui.Action() { public void run() {
                            Ui.confirm(act,
                                "Delete this download from "
                                + "inside BCW? " + item.title,
                                new Ui.Action() {
                                    public void run() {
                                        deleteDownload(item);
                                    }});
                        }});
                }
            } else {
                final Button[] dlRef = new Button[1];
                dlRef[0] = screen.buttonIn(resultsBox,
                    "Download: " + item.title
                        + (item.fileSize > 0
                            ? ", size " + String.format(
                                Locale.US, "%.1f",
                                item.fileSize / 1048576.0)
                                + " MB"
                            : "")
                        + ". Stays inside BCW.", 0,
                    new Ui.Action() { public void run() {
                        download(item, dlRef[0]);
                    }});
            }
        }

        void useInEditor(final LibraryItem item) {
            stopPlayer();
            LibraryItem ready = item;
            if (ready.localFile == null) {
                for (LibraryItem d : downloadedItems(act)) {
                    if (d.id.equals(item.id)) ready = d;
                }
            }
            if (ready.localFile == null) {
                screen.info("Download this item first, then "
                    + "use it in the editor.");
                return;
            }
            final LibraryItem picked = ready;
            if (cb != null) {
                cb.onPicked(picked);
                return;
            }
            act.navShow(new Ui.Factory() {
                public Ui.Screen create() {
                    return MediaEditors.audioEditorWith(act,
                        Uri.fromFile(picked.localFile));
                }});
        }

        void showCredit(final LibraryItem item) {
            stopPlayer();
            act.navShow(new Ui.Factory() {
                public Ui.Screen create() {
                    Ui.Screen s = new Ui.Screen(act,
                        "Credit and details");
                    NativeTools.backButton(s);
                    s.line(item.spokenSummary());
                    if (item.creditRequired()) {
                        s.line("Credit is required for this "
                            + "item. Copy the credit line below "
                            + "and paste it where your work is "
                            + "published: for a YouTube video, "
                            + "in the video description; for "
                            + "audio, in its description or "
                            + "credits. Keep the creator name, "
                            + "source link and licence link "
                            + "together.");
                    } else {
                        s.line("No credit is required for "
                            + "this CC0 item. You may still "
                            + "credit the creator if you wish; "
                            + "the line below is ready.");
                    }
                    s.line("Credit line: " + item.creditText());
                    s.placeStatus();
                    s.button("Copy credit line",
                        new Ui.Action() { public void run() {
                            NativeTools.copyText(act,
                                item.creditText(),
                                "Credit line copied. Paste it "
                                + "in your YouTube video "
                                + "description, or wherever "
                                + "your work is published.", s);
                        }});
                    if (!item.sourceUrl.isEmpty()) {
                        s.button("Open the item page at the "
                            + "source", new Ui.Action() {
                            public void run() {
                                openLink(s, item.sourceUrl);
                            }});
                    }
                    if (!item.licenseUrl.isEmpty()) {
                        s.button("Open the licence terms",
                            new Ui.Action() {
                                public void run() {
                                    openLink(s,
                                        item.licenseUrl);
                                }});
                    }
                    s.hint("Openverse indexes openly licensed "
                        + "media and does not itself guarantee "
                        + "each licence. The item page at the "
                        + "source is the place to confirm "
                        + "before important or commercial "
                        + "use. Final use is your choice.");
                    NativeTools.backButton(s);
                    return s;
                }});
        }

        void openLink(Ui.Screen s, String url) {
            try {
                act.startActivity(new Intent(
                    Intent.ACTION_VIEW, Uri.parse(url)));
            } catch (Exception e) {
                s.err("No browser found to open the link.");
            }
        }

        // ----- play toggle -----

        void togglePlay(final LibraryItem item,
                final Button button) {
            if (player != null && item.id.equals(playingId)) {
                stopPlayer();
                screen.info("Stopped.");
                return;
            }
            stopPlayer();
            try {
                player = new MediaPlayer();
                if (item.localFile != null
                        && item.localFile.exists()) {
                    player.setDataSource(
                        item.localFile.getAbsolutePath());
                } else {
                    player.setDataSource(item.downloadUrl);
                }
                playingId = item.id;
                playingButton = button;
                Ui.relabel(button, "Stop: " + item.title);
                screen.info("Loading " + item.title
                    + ", please wait");
                player.setOnPreparedListener(
                    new MediaPlayer.OnPreparedListener() {
                        public void onPrepared(MediaPlayer mp) {
                            try { mp.start(); }
                            catch (Exception ignored) {}
                            screen.info("Playing " + item.title
                                + ". Tap Stop to stop.");
                        }});
                player.setOnCompletionListener(
                    new MediaPlayer.OnCompletionListener() {
                        public void onCompletion(
                                MediaPlayer mp) {
                            stopPlayer();
                            screen.info("Finished playing "
                                + item.title + ".");
                        }});
                player.setOnErrorListener(
                    new MediaPlayer.OnErrorListener() {
                        public boolean onError(MediaPlayer mp,
                                int what, int extra) {
                            stopPlayer();
                            screen.err("This item could not "
                                + "play. Check the internet, "
                                + "or try another item.");
                            return true;
                        }});
                player.prepareAsync();
            } catch (Exception e) {
                stopPlayer();
                screen.err("This item could not play.");
            }
        }

        void stopPlayer() {
            if (playingButton != null) {
                String label = playingButton.getText() == null
                    ? "" : playingButton.getText().toString();
                if (label.startsWith("Stop: ")) {
                    Ui.relabel(playingButton,
                        "Play: " + label.substring(6));
                }
                playingButton = null;
            }
            playingId = "";
            if (player != null) {
                try { player.stop(); } catch (Exception ignored) {}
                try { player.release(); }
                catch (Exception ignored) {}
                player = null;
            }
        }

        // ----- download to private storage only -----

        void download(final LibraryItem item,
                final Button button) {
            if (!item.downloadUrl.startsWith("https://")) {
                screen.err("This item has no safe download "
                    + "link.");
                return;
            }
            button.setEnabled(false);
            Ui.relabel(button, "Downloading: " + item.title);
            progress.setVisible(true);
            progress.setPercent(0);
            screen.info("Downloading " + item.title
                + " into BCW. It will not appear in Downloads "
                + "or Music.");
            new Thread(new Runnable() {
                public void run() {
                    File part = null;
                    try {
                        String ext = extensionFor(item);
                        File dest = new File(libraryDir(act),
                            safeId(item.id) + ext);
                        part = new File(libraryDir(act),
                            safeId(item.id) + ext + ".part");
                        HttpURLConnection conn =
                            (HttpURLConnection) new URL(
                                item.downloadUrl)
                                .openConnection();
                        conn.setConnectTimeout(20000);
                        conn.setReadTimeout(60000);
                        conn.setRequestProperty("User-Agent",
                            "BCW Tools Pro (Android)");
                        int code = conn.getResponseCode();
                        if (code != 200) {
                            throw new Exception(
                                "HTTP " + code);
                        }
                        long total = conn.getContentLengthLong();
                        InputStream in = conn.getInputStream();
                        OutputStream out =
                            new FileOutputStream(part);
                        byte[] buf = new byte[65536];
                        long done = 0;
                        int n;
                        final long cap = 80L * 1024 * 1024;
                        while ((n = in.read(buf)) > 0) {
                            done += n;
                            if (done > cap) {
                                out.close();
                                in.close();
                                throw new Exception(
                                    "file too large");
                            }
                            out.write(buf, 0, n);
                            if (total > 0) {
                                final int pct = (int) Math.min(
                                    100, done * 100 / total);
                                handler.post(new Runnable() {
                                    public void run() {
                                        progress.setPercent(pct);
                                    }});
                            }
                        }
                        out.close();
                        in.close();
                        conn.disconnect();
                        if (part.length() < 100) {
                            throw new Exception("empty file");
                        }
                        if (dest.exists()) dest.delete();
                        if (!part.renameTo(dest)) {
                            throw new Exception("save failed");
                        }
                        item.localFile = dest;
                        item.fileSize = dest.length();
                        List<LibraryItem> all =
                            downloadedItems(act);
                        boolean replaced = false;
                        for (int i = 0; i < all.size(); i++) {
                            if (all.get(i).id.equals(item.id)) {
                                all.set(i, item);
                                replaced = true;
                            }
                        }
                        if (!replaced) all.add(item);
                        saveIndex(act, all);
                        handler.post(new Runnable() {
                            public void run() {
                                progress.setPercent(100);
                                progress.setVisible(false);
                                Ui.relabel(button,
                                    "Use in editor: "
                                        + item.title);
                                button.setEnabled(true);
                                button.setOnClickListener(
                                    new View.OnClickListener() {
                                    public void onClick(View v) {
                                        Ui.activate(v,
                                            new Ui.Action() {
                                            public void run() {
                                                useInEditor(item);
                                            }});
                                    }});
                                Ui.setStableKey(button,
                                    "library-use-" + item.id);
                                screen.ok("Downloaded inside "
                                    + "BCW: " + item.title
                                    + ". "
                                    + (item.creditRequired()
                                        ? "Credit is required: "
                                            + "copy the credit "
                                            + "line from the "
                                            + "item details and "
                                            + "paste it in your "
                                            + "video description."
                                        : "No credit is "
                                            + "required for "
                                            + "this CC0 item."));
                            }});
                    } catch (final Exception e) {
                        if (part != null) part.delete();
                        handler.post(new Runnable() {
                            public void run() {
                                progress.setVisible(false);
                                button.setEnabled(true);
                                Ui.relabel(button,
                                    "Download: " + item.title
                                        + ". Stays inside BCW.");
                                screen.err("Download failed. "
                                    + "Check the internet and "
                                    + "free space, then try "
                                    + "again.");
                            }});
                    }
                }}, "bcw-library-download").start();
        }

        void deleteDownload(LibraryItem item) {
            stopPlayer();
            List<LibraryItem> all = downloadedItems(act);
            List<LibraryItem> kept =
                new ArrayList<LibraryItem>();
            for (LibraryItem d : all) {
                if (d.id.equals(item.id)) {
                    if (d.localFile != null) d.localFile.delete();
                } else {
                    kept.add(d);
                }
            }
            try {
                saveIndex(act, kept);
            } catch (Exception ignored) {}
            act.replaceCurrent(new Library(act, null, cb)
                .buildDownloaded());
            act.announceCurrent("Deleted download: "
                + item.title);
        }

        static String safeId(String id) {
            String s = id == null ? "" : id.replaceAll(
                "[^A-Za-z0-9-]", "");
            return s.isEmpty()
                ? "item-" + System.currentTimeMillis() : s;
        }
        static String extensionFor(LibraryItem item) {
            String ft = item.fileType == null ? ""
                : item.fileType.toLowerCase(Locale.US);
            if (ft.equals("mp3") || ft.equals("ogg")
                    || ft.equals("wav") || ft.equals("m4a")
                    || ft.equals("flac")) {
                return "." + ft;
            }
            String url = item.downloadUrl.toLowerCase(
                Locale.US);
            if (url.contains(".ogg")) return ".ogg";
            if (url.contains(".wav")) return ".wav";
            if (url.contains(".m4a")) return ".m4a";
            if (url.contains(".flac")) return ".flac";
            return ".mp3";
        }
    }

    private static String httpGet(String url) throws Exception {
        HttpURLConnection conn = (HttpURLConnection)
            new URL(url).openConnection();
        conn.setConnectTimeout(20000);
        conn.setReadTimeout(30000);
        conn.setRequestProperty("User-Agent",
            "BCW Tools Pro (Android)");
        conn.setRequestProperty("Accept", "application/json");
        int code = conn.getResponseCode();
        if (code != 200) {
            throw new Exception("HTTP " + code);
        }
        BufferedReader reader = new BufferedReader(
            new InputStreamReader(conn.getInputStream(),
                "UTF-8"));
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = reader.readLine()) != null) {
            sb.append(line);
        }
        reader.close();
        conn.disconnect();
        return sb.toString();
    }
}
