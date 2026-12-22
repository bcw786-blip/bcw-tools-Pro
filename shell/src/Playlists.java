package __PACKAGE__;

import android.net.Uri;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * BCW Player playlists (owner order 2026-12-22): created and
 * kept on the phone only, fully offline. A playlist is a named
 * list of media files (Uri + display name). Playing a playlist
 * opens BCW Player with the whole list as its queue, so
 * Previous / Next appear and the next file starts by itself
 * when one finishes. Add to playlist is offered in BCW Player
 * and in File Manager (file and folder long press).
 */
public final class Playlists {
    private Playlists() {}

    private static final String PREF = "bcw_playlists";

    public static final class Entry {
        public Uri uri;
        public String name = "";
        public Entry(Uri uri, String name) {
            this.uri = uri;
            this.name = name == null ? "" : name;
        }
    }

    public static final class Playlist {
        public String name = "";
        public final List<Entry> items = new ArrayList<Entry>();
    }

    // ================= storage (phone only, offline) =================

    public static List<Playlist> load(MainActivity act) {
        List<Playlist> out = new ArrayList<Playlist>();
        String raw = ApiClient.pref(act, PREF);
        if (raw == null || raw.isEmpty()) return out;
        try {
            JSONArray all = new JSONArray(raw);
            for (int i = 0; i < all.length(); i++) {
                JSONObject obj = all.optJSONObject(i);
                if (obj == null) continue;
                Playlist playlist = new Playlist();
                playlist.name = obj.optString("name", "Playlist");
                JSONArray items = obj.optJSONArray("items");
                if (items != null) {
                    for (int j = 0; j < items.length(); j++) {
                        JSONObject item = items.optJSONObject(j);
                        if (item == null) continue;
                        String uri = item.optString("uri", "");
                        if (uri.isEmpty()) continue;
                        playlist.items.add(new Entry(Uri.parse(uri),
                            item.optString("name", "Media file")));
                    }
                }
                out.add(playlist);
            }
        } catch (Exception ignored) {}
        return out;
    }

    public static void save(MainActivity act,
            List<Playlist> playlists) {
        try {
            JSONArray all = new JSONArray();
            for (Playlist playlist : playlists) {
                JSONObject obj = new JSONObject();
                obj.put("name", playlist.name);
                JSONArray items = new JSONArray();
                for (Entry entry : playlist.items) {
                    JSONObject item = new JSONObject();
                    item.put("uri", String.valueOf(entry.uri));
                    item.put("name", entry.name);
                    items.put(item);
                }
                obj.put("items", items);
                all.put(obj);
            }
            ApiClient.putPref(act, PREF, all.toString());
        } catch (Exception ignored) {}
    }

    private static int addEntries(Playlist playlist,
            List<Entry> entries) {
        int added = 0;
        for (Entry entry : entries) {
            if (entry == null || entry.uri == null) continue;
            boolean exists = false;
            for (Entry old : playlist.items) {
                if (String.valueOf(old.uri)
                        .equals(String.valueOf(entry.uri))) {
                    exists = true;
                    break;
                }
            }
            if (!exists) {
                playlist.items.add(entry);
                added++;
            }
        }
        return added;
    }

    // ================= add to playlist =================

    /** Choose a playlist (or create one) for these entries. */
    public static void openAdd(final MainActivity act,
            final List<Entry> entries, final String whatLabel) {
        if (entries == null || entries.isEmpty()) {
            act.announceCurrent("No audio or video file to add "
                + "to a playlist here.");
            return;
        }
        act.navShow(new Ui.Factory() {
            public Ui.Screen create() {
                return addScreen(act, entries, whatLabel);
            }
        });
    }

    private static Ui.Screen addScreen(final MainActivity act,
            final List<Entry> entries, final String whatLabel) {
        final Ui.Screen screen =
            new Ui.Screen(act, "Add to playlist");
        screen.line("Add " + whatLabel + " to a playlist. "
            + entries.size()
            + (entries.size() == 1 ? " file" : " files")
            + " will be added.");
        screen.placeStatus();
        final List<Playlist> playlists = load(act);
        if (playlists.isEmpty()) {
            screen.line("No playlist yet. Create your first "
                + "playlist below.");
        }
        for (int i = 0; i < playlists.size(); i++) {
            final int index = i;
            Playlist playlist = playlists.get(i);
            screen.button("Add to playlist " + playlist.name
                    + ", " + playlist.items.size()
                    + (playlist.items.size() == 1
                        ? " file" : " files"),
                android.R.drawable.ic_menu_add, new Ui.Action() {
                    public void run() {
                        List<Playlist> fresh = load(act);
                        if (index >= fresh.size()) return;
                        Playlist target = fresh.get(index);
                        int added = addEntries(target, entries);
                        save(act, fresh);
                        act.navBack();
                        act.announceCurrent(added == 0
                            ? "Already in playlist " + target.name
                                + "."
                            : "Added " + added
                                + (added == 1 ? " file" : " files")
                                + " to playlist " + target.name
                                + ".");
                    }
                });
        }
        screen.subheading("Create new playlist");
        final android.widget.EditText nameField =
            screen.field("New playlist name", Ui.INPUT_TEXT);
        screen.button("Create playlist and add",
            android.R.drawable.ic_menu_add, new Ui.Action() {
                public void run() {
                    String name =
                        NativeTools.textOf(nameField).trim();
                    if (name.isEmpty()) {
                        screen.err("Write a playlist name first.");
                        return;
                    }
                    List<Playlist> fresh = load(act);
                    for (Playlist old : fresh) {
                        if (old.name.equalsIgnoreCase(name)) {
                            screen.err("A playlist named " + name
                                + " already exists. Choose it "
                                + "above, or write another name.");
                            return;
                        }
                    }
                    Playlist created = new Playlist();
                    created.name = name;
                    int added = addEntries(created, entries);
                    fresh.add(created);
                    save(act, fresh);
                    act.navBack();
                    act.announceCurrent("Playlist " + name
                        + " created with " + added
                        + (added == 1 ? " file." : " files."));
                }
            });
        NativeTools.backButton(screen);
        return screen;
    }

    // ================= playlist list / detail =================

    public static void openList(final MainActivity act) {
        act.navShow(new Ui.Factory() {
            public Ui.Screen create() { return listScreen(act); }
        });
    }

    private static Ui.Screen listScreen(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "Playlists");
        screen.placeStatus();
        final List<Playlist> playlists = load(act);
        if (playlists.isEmpty()) {
            screen.line("No playlist yet. Long press an audio or "
                + "video file or folder in File Manager and tap "
                + "Add to playlist, or create one below.");
        }
        for (int i = 0; i < playlists.size(); i++) {
            final int index = i;
            Playlist playlist = playlists.get(i);
            screen.button("Playlist " + playlist.name + ", "
                    + playlist.items.size()
                    + (playlist.items.size() == 1
                        ? " file" : " files"),
                android.R.drawable.ic_media_play, new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return detailScreen(act, index);
                            }
                        });
                    }
                });
        }
        screen.subheading("Create new playlist");
        final android.widget.EditText nameField =
            screen.field("New playlist name", Ui.INPUT_TEXT);
        screen.button("Create playlist",
            android.R.drawable.ic_menu_add, new Ui.Action() {
                public void run() {
                    String name =
                        NativeTools.textOf(nameField).trim();
                    if (name.isEmpty()) {
                        screen.err("Write a playlist name first.");
                        return;
                    }
                    List<Playlist> fresh = load(act);
                    for (Playlist old : fresh) {
                        if (old.name.equalsIgnoreCase(name)) {
                            screen.err("A playlist named " + name
                                + " already exists.");
                            return;
                        }
                    }
                    Playlist created = new Playlist();
                    created.name = name;
                    fresh.add(created);
                    save(act, fresh);
                    act.replaceCurrent(listScreen(act));
                    act.announceCurrent("Playlist " + name
                        + " created. Add files from File Manager "
                        + "or BCW Player.");
                }
            });
        NativeTools.backButton(screen);
        return screen;
    }

    private static Ui.Screen detailScreen(final MainActivity act,
            final int playlistIndex) {
        List<Playlist> playlists = load(act);
        if (playlistIndex < 0
                || playlistIndex >= playlists.size()) {
            Ui.Screen gone = new Ui.Screen(act, "Playlist");
            gone.line("This playlist is not here any more.");
            NativeTools.backButton(gone);
            return gone;
        }
        final Playlist playlist = playlists.get(playlistIndex);
        final Ui.Screen screen =
            new Ui.Screen(act, "Playlist " + playlist.name);
        screen.line("Playlist " + playlist.name + ", "
            + playlist.items.size()
            + (playlist.items.size() == 1 ? " file" : " files")
            + ". Tap a file to play from there. Previous and "
            + "Next move in this playlist, and the next file "
            + "starts by itself.");
        screen.placeStatus();
        if (!playlist.items.isEmpty()) {
            screen.button("Play playlist " + playlist.name
                    + " from the start",
                android.R.drawable.ic_media_play, new Ui.Action() {
                    public void run() {
                        MediaPlayer.openQueue(act,
                            new ArrayList<Entry>(playlist.items), 0,
                            "Playlist " + playlist.name);
                    }
                });
        }
        for (int i = 0; i < playlist.items.size(); i++) {
            final int itemIndex = i;
            Entry entry = playlist.items.get(i);
            screen.button("Play " + (i + 1) + ". " + entry.name,
                MediaPlayer.isVideoName(entry.name)
                    ? android.R.drawable.ic_menu_slideshow
                    : android.R.drawable.ic_media_play,
                new Ui.Action() {
                    public void run() {
                        MediaPlayer.openQueue(act,
                            new ArrayList<Entry>(playlist.items),
                            itemIndex,
                            "Playlist " + playlist.name);
                    }
                });
        }
        if (!playlist.items.isEmpty()) {
            screen.subheading("Remove from playlist");
            for (int i = 0; i < playlist.items.size(); i++) {
                final int itemIndex = i;
                Entry entry = playlist.items.get(i);
                screen.button("Remove " + entry.name
                        + " from playlist " + playlist.name,
                    android.R.drawable.ic_menu_delete,
                    new Ui.Action() {
                        public void run() {
                            List<Playlist> fresh = load(act);
                            if (playlistIndex >= fresh.size()) {
                                return;
                            }
                            Playlist target =
                                fresh.get(playlistIndex);
                            if (itemIndex >= target.items.size()) {
                                return;
                            }
                            String removed =
                                target.items.get(itemIndex).name;
                            target.items.remove(itemIndex);
                            save(act, fresh);
                            act.replaceCurrent(
                                detailScreen(act, playlistIndex));
                            act.announceCurrent("Removed "
                                + removed + " from playlist "
                                + target.name + ".");
                        }
                    });
            }
        }
        screen.button("Delete playlist " + playlist.name,
            android.R.drawable.ic_menu_delete, new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return confirmDelete(act, playlistIndex);
                        }
                    });
                }
            });
        NativeTools.backButton(screen);
        return screen;
    }

    private static Ui.Screen confirmDelete(
            final MainActivity act, final int playlistIndex) {
        List<Playlist> playlists = load(act);
        String name = playlistIndex >= 0
                && playlistIndex < playlists.size()
            ? playlists.get(playlistIndex).name : "playlist";
        final Ui.Screen screen =
            new Ui.Screen(act, "Delete playlist");
        screen.line("Delete playlist " + name
            + "? The files themselves stay on your phone.");
        screen.placeStatus();
        screen.button("Yes, delete playlist " + name,
            android.R.drawable.ic_menu_delete, new Ui.Action() {
                public void run() {
                    List<Playlist> fresh = load(act);
                    String deleted = name;
                    if (playlistIndex >= 0
                            && playlistIndex < fresh.size()) {
                        deleted = fresh.get(playlistIndex).name;
                        fresh.remove(playlistIndex);
                        save(act, fresh);
                    }
                    act.navPop();
                    act.replaceCurrent(listScreen(act));
                    act.announceCurrent("Playlist " + deleted
                        + " deleted.");
                }
            });
        screen.button("Cancel, keep playlist " + name,
            android.R.drawable.ic_menu_close_clear_cancel,
            new Ui.Action() {
                public void run() { act.navBack(); }
            });
        return screen;
    }
}
