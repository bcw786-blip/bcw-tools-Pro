package __PACKAGE__;

import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.media.MediaMetadataRetriever;
import android.media.MediaPlayer;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * BCW native tools, phase 1 part 2: Notepad, Voice Recorder,
 * Permission Centre, Reader (text to speech) and WhatsApp Link Maker.
 * Labels and behaviour mirror frontend/js/tools/{notepad,
 * voice-recorder,reader,whatsapp-link,permission-centre}.js, adapted
 * honestly to native Android (real files on this device, real runtime
 * permissions, recordings kept in the app and savable to Downloads).
 * Every result is announced on the same screen in plain words.
 */
public final class NativeTools2 {
    private NativeTools2() {}

    // ================= shared small helpers =================

    private static int dp(MainActivity act, int value) {
        return Math.round(value * act.getResources().getDisplayMetrics().density);
    }

    /** Vertical container refreshed in place (saved notes, recordings). */
    private static LinearLayout container(Ui.Screen screen) {
        LinearLayout box = new LinearLayout(screen.act);
        box.setOrientation(LinearLayout.VERTICAL);
        screen.add(box, 6);
        return box;
    }

    /** Button inside a dynamic container, same style as Ui.Screen.button. */
    private static Button dynButton(final MainActivity act, LinearLayout parent,
                                    String label, final Ui.Action action) {
        Button btn = new Button(act);
        btn.setText(label);
        btn.setAllCaps(false);
        btn.setTextSize(18);
        btn.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        btn.setMinHeight(dp(act, 56));
        int pad = dp(act, 16);
        btn.setPadding(pad, dp(act, 10), pad, dp(act, 10));
        btn.setSoundEffectsEnabled(true);
        btn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { Ui.activate(v, action); }
        });
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(act, 12);
        parent.addView(btn, p);
        return btn;
    }

    private static TextView dynLine(MainActivity act, LinearLayout parent,
                                    String text, int topDp) {
        TextView tv = Ui.lineText(act, text);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(act, topDp);
        parent.addView(tv, p);
        return tv;
    }

    private static void dynSubheading(MainActivity act, LinearLayout parent,
                                      String text) {
        TextView tv = Ui.headingText(act, text, 20);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(act, 26);
        parent.addView(tv, p);
    }

    private static void dynHint(MainActivity act, LinearLayout parent,
                                String text) {
        TextView tv = dynLine(act, parent, text, 4);
        tv.setTextSize(15);
        tv.setTextColor(Color.DKGRAY);
    }

    private static boolean granted(MainActivity act, String permission) {
        return act.checkSelfPermission(permission)
            == PackageManager.PERMISSION_GRANTED;
    }

    /** Field text trimmed (NativeTools.textOf does not trim). */
    private static String trimmed(EditText field) {
        return NativeTools.textOf(field).trim();
    }

    private static String nowIso() {
        SimpleDateFormat f = new SimpleDateFormat(
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ENGLISH);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f.format(new Date());
    }

    /** "17 Dec 2026, 3:11 pm Pakistan time", same words as ApiClient. */
    private static String fmtMillis(long millis) {
        SimpleDateFormat f = new SimpleDateFormat(
            "d MMM yyyy, h:mm a", Locale.ENGLISH);
        f.setTimeZone(TimeZone.getTimeZone("Asia/Karachi"));
        return f.format(new Date(millis))
            .replace("AM", "am").replace("PM", "pm") + " Pakistan time";
    }

    private static String durationWords(long millis) {
        long secs = Math.max(0, Math.round(millis / 1000.0));
        if (secs < 60) return "duration " + secs + (secs == 1 ? " second" : " seconds");
        long mins = secs / 60;
        long rest = secs % 60;
        return "duration " + mins + (mins == 1 ? " minute " : " minutes ")
            + rest + (rest == 1 ? " second" : " seconds");
    }

    private static String displayName(MainActivity act, Uri uri) {
        Cursor c = null;
        try {
            c = act.getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
            if (c != null && c.moveToFirst()) {
                String name = c.getString(0);
                if (name != null && !name.isEmpty()) return name;
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        String last = uri.getLastPathSegment();
        return last == null || last.isEmpty() ? "text file" : last;
    }

    private interface TextFileCallback {
        void onText(String name, String text);
        void onError(String message);
    }

    /** Read a picked text file as UTF-8 off the UI thread (cap 4 MB). */
    private static void readTextFile(final MainActivity act, final Uri uri,
                                     final TextFileCallback cb) {
        new Thread(new Runnable() {
            public void run() {
                final String name = displayName(act, uri);
                try {
                    InputStream in = act.getContentResolver().openInputStream(uri);
                    if (in == null) throw new Exception("no stream");
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                        if (out.size() > 4 * 1024 * 1024) {
                            in.close();
                            throw new Exception("too large");
                        }
                    }
                    in.close();
                    final String text = new String(
                        out.toByteArray(), StandardCharsets.UTF_8);
                    act.runOnUiThread(new Runnable() {
                        public void run() {
                            if (!act.isFinishing()) cb.onText(name, text);
                        }
                    });
                } catch (final Exception e) {
                    final String msg = "too large".equals(e.getMessage())
                        ? "That file is too large to open here. "
                            + "For big documents use Document Reader."
                        : "That file could not be read. Please try another file.";
                    act.runOnUiThread(new Runnable() {
                        public void run() {
                            if (!act.isFinishing()) cb.onError(msg);
                        }
                    });
                }
            }
        }, "bcw-text-open").start();
    }

    private abstract static class ByteSource {
        abstract InputStream open() throws Exception;
    }

    /**
     * Save bytes/a file into the phone Downloads folder and announce it.
     * Android 10+ needs no permission (MediaStore). Older Android asks
     * for storage permission first. Never fakes a download.
     */
    private static void saveToDownloads(final MainActivity act,
                                        final Ui.Screen screen,
                                        final String displayName,
                                        final String mime,
                                        final ByteSource source) {
        if (Build.VERSION.SDK_INT < 29
                && !granted(act, "android.permission.WRITE_EXTERNAL_STORAGE")) {
            act.requestNativePermission(
                "android.permission.WRITE_EXTERNAL_STORAGE", new Runnable() {
                    public void run() {
                        if (granted(act,
                                "android.permission.WRITE_EXTERNAL_STORAGE")) {
                            saveToDownloads(act, screen, displayName, mime, source);
                        } else {
                            screen.err("Storage permission was not allowed, so "
                                + "the file could not be saved to Downloads. "
                                + "You can still share it.");
                        }
                    }
                });
            return;
        }
        screen.info("Saving to Downloads, please wait");
        new Thread(new Runnable() {
            public void run() {
                String error = null;
                try {
                    InputStream in = source.open();
                    OutputStream out;
                    Uri pendingUri = null;
                    if (Build.VERSION.SDK_INT >= 29) {
                        ContentValues values = new ContentValues();
                        values.put(MediaStore.MediaColumns.DISPLAY_NAME, displayName);
                        values.put(MediaStore.MediaColumns.MIME_TYPE, mime);
                        values.put(MediaStore.MediaColumns.RELATIVE_PATH,
                            Environment.DIRECTORY_DOWNLOADS);
                        values.put(MediaStore.MediaColumns.IS_PENDING, 1);
                        pendingUri = act.getContentResolver().insert(
                            MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                        if (pendingUri == null) throw new Exception("insert failed");
                        out = act.getContentResolver().openOutputStream(pendingUri);
                    } else {
                        File dir = Environment.getExternalStoragePublicDirectory(
                            Environment.DIRECTORY_DOWNLOADS);
                        if (!dir.exists()) dir.mkdirs();
                        out = new FileOutputStream(new File(dir, displayName));
                    }
                    if (out == null) throw new Exception("no output");
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    out.close();
                    in.close();
                    if (pendingUri != null) {
                        ContentValues done = new ContentValues();
                        done.put(MediaStore.MediaColumns.IS_PENDING, 0);
                        act.getContentResolver().update(pendingUri, done, null, null);
                    }
                } catch (Exception e) {
                    error = "The file could not be saved to Downloads. "
                        + "Please try again, or share it instead.";
                }
                final String err = error;
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (act.isFinishing()) return;
                        if (err == null) {
                            screen.ok("Saved to Downloads as " + displayName + ".");
                        } else {
                            screen.err(err);
                        }
                    }
                });
            }
        }, "bcw-download-save").start();
    }

    // ================= Notepad =================

    private static final String NOTES_KEY = "bcw_notes_local";

    private static final class NotepadState {
        Ui.Screen screen;
        EditText title;
        EditText body;
        TextView counts;
        LinearLayout listBox;
        String accountId;      // backend id when editing an account note
        String localId;        // device id when editing a device note
        boolean deleteArmed;
        Button deleteBtn;
    }

    public static Ui.Screen notepad(final MainActivity act) {
        final NotepadState st = new NotepadState();
        final Ui.Screen screen = new Ui.Screen(act, "Notepad");
        st.screen = screen;
        screen.hint("Write as much as you need. Save on this device, "
            + "or save to your account to open the note anywhere.");
        st.title = screen.field("Note title", Ui.INPUT_TEXT);
        st.body = screen.field("Note text", Ui.INPUT_MULTILINE,
            "Large text area. Write or paste as much as you need.");
        st.body.setMinLines(8);
        st.body.setGravity(Gravity.TOP | Gravity.START);
        st.counts = screen.line("0 characters, 0 words");
        screen.placeStatus();

        st.body.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) {}
            public void afterTextChanged(Editable s) {
                updateNoteCounts(st);
                disarmNoteDelete(st);
            }
        });
        st.title.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) {}
            public void afterTextChanged(Editable s) { disarmNoteDelete(st); }
        });

        final Button[] saveAccountBtn = new Button[1];
        saveAccountBtn[0] = screen.button("Save to my account", new Ui.Action() {
            public void run() { saveNoteToAccount(act, st, saveAccountBtn[0]); }
        });
        screen.button("Save on this device", new Ui.Action() {
            public void run() { saveNoteOnDevice(act, st); }
        });
        screen.button("New note", new Ui.Action() {
            public void run() {
                st.title.setText("");
                st.body.setText("");
                st.accountId = null;
                st.localId = null;
                disarmNoteDelete(st);
                updateNoteCounts(st);
                screen.announce("New note.");
                st.title.requestFocus();
            }
        });
        screen.button("Copy note", new Ui.Action() {
            public void run() {
                String text = noteTextForSharing(st);
                if (text.isEmpty()) {
                    screen.err("Write something first.");
                    return;
                }
                NativeTools.copyText(act, text, "Note copied.", screen);
            }
        });
        screen.button("Share note", new Ui.Action() {
            public void run() {
                String text = noteTextForSharing(st);
                if (text.isEmpty()) {
                    screen.err("Write something first.");
                    return;
                }
                NativeTools.shareText(act, text, noteTitleOrUntitled(st));
            }
        });
        screen.button("Download note as text file", new Ui.Action() {
            public void run() {
                String text = st.body.getText().toString();
                if (text.trim().isEmpty()
                        && trimmed(st.title).isEmpty()) {
                    screen.err("Write something first.");
                    return;
                }
                String base = trimmed(st.title)
                    .replaceAll("[^\\w\\- ]", "").trim();
                if (base.isEmpty()) base = "note";
                final byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
                saveToDownloads(act, screen, base + ".txt",
                    "text/plain", new ByteSource() {
                        InputStream open() {
                            return new ByteArrayInputStream(bytes);
                        }
                    });
            }
        });
        st.deleteBtn = screen.button("Delete this note", new Ui.Action() {
            public void run() { deleteNote(act, st); }
        });
        screen.button("Open a text file from this device", new Ui.Action() {
            public void run() {
                act.pickFile(new String[]{"text/*"},
                    new MainActivity.UriCallback() {
                        public void run(Uri uri) {
                            if (uri == null) return;
                            readTextFile(act, uri, new TextFileCallback() {
                                public void onText(String name, String text) {
                                    st.body.setText(text);
                                    st.title.setText(name.replaceAll(
                                        "(?i)\\.txt$", ""));
                                    st.accountId = null;
                                    st.localId = null;
                                    disarmNoteDelete(st);
                                    updateNoteCounts(st);
                                    screen.announce("Opened file, " + name);
                                }
                                public void onError(String message) {
                                    screen.err(message);
                                }
                            });
                        }
                    });
            }
        });

        st.listBox = container(screen);
        NativeTools.backButton(screen);
        screen.onResume = new Runnable() {
            public void run() { refreshNoteList(act, st); }
        };
        refreshNoteList(act, st);
        return screen;
    }

    private static String noteTitleOrUntitled(NotepadState st) {
        String title = trimmed(st.title);
        return title.isEmpty() ? "Untitled" : title;
    }

    private static String noteTextForSharing(NotepadState st) {
        String body = st.body.getText().toString();
        if (!body.trim().isEmpty()) return body;
        return trimmed(st.title);
    }

    private static void updateNoteCounts(NotepadState st) {
        int[] c = ToolLogic.counts(st.body.getText().toString());
        int chars = c != null && c.length > 0 ? c[0] : 0;
        int words = c != null && c.length > 1 ? c[1] : 0;
        st.counts.setText(chars + " characters, " + words + " words");
    }

    private static void disarmNoteDelete(NotepadState st) {
        if (st.deleteArmed) {
            st.deleteArmed = false;
            if (st.deleteBtn != null) st.deleteBtn.setText("Delete this note");
        }
    }

    // Device notes: body in filesDir/notes/<id>.txt (large text never
    // goes in prefs); metadata JSON in prefs bcw_notes_local, newest
    // first, mirroring the web list: [{id,title,updatedAt,file}].
    private static File notesDir(MainActivity act) {
        File dir = new File(act.getFilesDir(), "notes");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    private static JSONArray localNoteMeta(MainActivity act) {
        try {
            String raw = ApiClient.pref(act, NOTES_KEY);
            if (!raw.isEmpty()) return new JSONArray(raw);
        } catch (Exception ignored) {}
        return new JSONArray();
    }

    private static void saveNoteOnDevice(MainActivity act, NotepadState st) {
        String id = st.localId != null
            ? st.localId : "local-" + System.currentTimeMillis();
        File file = new File(notesDir(act), id + ".txt");
        try {
            FileOutputStream out = new FileOutputStream(file);
            out.write(st.body.getText().toString()
                .getBytes(StandardCharsets.UTF_8));
            out.close();
        } catch (Exception e) {
            st.screen.err("Device storage is full. Save to your account "
                + "or download the note.");
            return;
        }
        JSONArray old = localNoteMeta(act);
        JSONArray next = new JSONArray();
        try {
            JSONObject entry = new JSONObject();
            entry.put("id", id);
            entry.put("title", trimmed(st.title));
            entry.put("updatedAt", nowIso());
            entry.put("file", file.getName());
            next.put(entry);
            for (int i = 0; i < old.length(); i++) {
                JSONObject e = old.optJSONObject(i);
                if (e != null && !id.equals(ApiClient.s(e, "id"))) next.put(e);
            }
        } catch (Exception ignored) {}
        ApiClient.putPref(act, NOTES_KEY, next.toString());
        st.localId = id;
        disarmNoteDelete(st);
        st.screen.ok("Saved on this device.");
        refreshNoteList(act, st);
    }

    private static void saveNoteToAccount(final MainActivity act,
                                          final NotepadState st,
                                          final Button btn) {
        if (ApiClient.token(act).isEmpty()) {
            st.screen.err("Sign in first to save notes to your account. "
                + "You can still save on this device.");
            return;
        }
        btn.setEnabled(false);
        st.screen.info("Saving to your account, please wait");
        JSONObject payload = ApiClient.body(
            "title", noteTitleOrUntitled(st),
            "body", st.body.getText().toString());
        String method = st.accountId != null ? "PUT" : "POST";
        String path = st.accountId != null
            ? "/api/notes/" + Uri.encode(st.accountId) : "/api/notes";
        ApiClient.call(act, method, path, payload, true,
            new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    btn.setEnabled(true);
                    String id = ApiClient.s(ApiClient.obj(data, "note"), "id");
                    if (id.isEmpty()) id = ApiClient.s(data, "id");
                    if (!id.isEmpty()) st.accountId = id;
                    disarmNoteDelete(st);
                    st.screen.ok("Saved to your account.");
                    refreshNoteList(act, st);
                }
                public void onError(ApiClient.ApiException e) {
                    btn.setEnabled(true);
                    st.screen.err(e.getMessage());
                }
            });
    }

    private static void deleteNote(final MainActivity act,
                                   final NotepadState st) {
        boolean hasSaved = st.accountId != null || st.localId != null;
        boolean hasText = !st.body.getText().toString().trim().isEmpty()
            || !trimmed(st.title).isEmpty();
        if (!hasSaved && !hasText) {
            st.screen.err("Nothing to delete. This note is empty.");
            return;
        }
        if (!st.deleteArmed) {
            st.deleteArmed = true;
            st.deleteBtn.setText("Tap again to delete this note");
            st.screen.info("Tap Delete again to delete this note. "
                + "This cannot be undone.");
            return;
        }
        disarmNoteDelete(st);
        if (st.accountId != null) {
            st.screen.info("Deleting, please wait");
            ApiClient.call(act, "DELETE",
                "/api/notes/" + Uri.encode(st.accountId), null, true,
                new ApiClient.Callback() {
                    public void onOk(JSONObject data) {
                        finishDeleteNote(act, st);
                    }
                    public void onError(ApiClient.ApiException e) {
                        st.screen.err(e.getMessage());
                    }
                });
        } else {
            finishDeleteNote(act, st);
        }
    }

    private static void finishDeleteNote(MainActivity act, NotepadState st) {
        if (st.localId != null) {
            new File(notesDir(act), st.localId + ".txt").delete();
            JSONArray old = localNoteMeta(act);
            JSONArray next = new JSONArray();
            for (int i = 0; i < old.length(); i++) {
                JSONObject e = old.optJSONObject(i);
                if (e != null && !st.localId.equals(ApiClient.s(e, "id"))) {
                    next.put(e);
                }
            }
            ApiClient.putPref(act, NOTES_KEY, next.toString());
        }
        st.title.setText("");
        st.body.setText("");
        st.accountId = null;
        st.localId = null;
        updateNoteCounts(st);
        st.screen.ok("Note deleted.");
        refreshNoteList(act, st);
    }

    private static void openNote(NotepadState st, String title, String body,
                                 String accountId, String localId) {
        st.title.setText(title == null ? "" : title);
        st.body.setText(body == null ? "" : body);
        st.accountId = accountId;
        st.localId = localId;
        disarmNoteDelete(st);
        updateNoteCounts(st);
        st.screen.announce("Opened note, "
            + (title == null || title.isEmpty() ? "Untitled" : title));
        st.body.requestFocus();
    }

    private static void refreshNoteList(final MainActivity act,
                                        final NotepadState st) {
        final LinearLayout box = st.listBox;
        box.removeAllViews();
        dynSubheading(act, box, "Saved notes");
        JSONArray local = localNoteMeta(act);
        boolean any = false;
        if (local.length() > 0) {
            any = true;
            dynHint(act, box, "On this device, " + local.length());
            for (int i = 0; i < local.length(); i++) {
                final JSONObject entry = local.optJSONObject(i);
                if (entry == null) continue;
                final String id = ApiClient.s(entry, "id");
                final String title = ApiClient.s(entry, "title");
                String label = (title.isEmpty() ? "Untitled" : title)
                    + ", on this device, "
                    + ApiClient.fmtDate(ApiClient.s(entry, "updatedAt"));
                dynButton(act, box, label, new Ui.Action() {
                    public void run() {
                        String body = readDeviceNoteBody(act, entry);
                        if (body == null) {
                            st.screen.err("That note could not be opened. "
                                + "It may have been removed.");
                            refreshNoteList(act, st);
                            return;
                        }
                        openNote(st, title, body, null, id);
                    }
                });
            }
        }
        if (ApiClient.token(act).isEmpty()) {
            dynHint(act, box, "Sign in to see notes saved in your account.");
            if (!any) dynLine(act, box, "No saved notes yet.", 10);
            return;
        }
        final boolean deviceAny = any;
        dynHint(act, box, "Loading notes from your account");
        ApiClient.get(act, "/api/notes", true, new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                // Rebuild from scratch so device + account stay in order.
                box.removeAllViews();
                dynSubheading(act, box, "Saved notes");
                JSONArray localNow = localNoteMeta(act);
                boolean shown = false;
                if (localNow.length() > 0) {
                    shown = true;
                    dynHint(act, box, "On this device, " + localNow.length());
                    for (int i = 0; i < localNow.length(); i++) {
                        final JSONObject entry = localNow.optJSONObject(i);
                        if (entry == null) continue;
                        final String id = ApiClient.s(entry, "id");
                        final String title = ApiClient.s(entry, "title");
                        dynButton(act, box,
                            (title.isEmpty() ? "Untitled" : title)
                                + ", on this device, "
                                + ApiClient.fmtDate(
                                    ApiClient.s(entry, "updatedAt")),
                            new Ui.Action() {
                                public void run() {
                                    String body =
                                        readDeviceNoteBody(act, entry);
                                    if (body == null) {
                                        st.screen.err("That note could not "
                                            + "be opened. It may have been "
                                            + "removed.");
                                        refreshNoteList(act, st);
                                        return;
                                    }
                                    openNote(st, title, body, null, id);
                                }
                            });
                    }
                }
                JSONArray notes = ApiClient.arr(data, "notes");
                if (notes.length() == 0) notes = ApiClient.arr(data, "items");
                if (notes.length() > 0) {
                    shown = true;
                    dynHint(act, box, "In your account, " + notes.length());
                    for (int i = 0; i < notes.length(); i++) {
                        final JSONObject note = notes.optJSONObject(i);
                        if (note == null) continue;
                        final String title = ApiClient.s(note, "title");
                        String when = ApiClient.s(note, "updatedAt");
                        if (when.isEmpty()) when = ApiClient.s(note, "createdAt");
                        dynButton(act, box,
                            (title.isEmpty() ? "Untitled" : title)
                                + ", in your account, "
                                + ApiClient.fmtDate(when),
                            new Ui.Action() {
                                public void run() {
                                    String body = ApiClient.s(note, "body");
                                    if (body.isEmpty()) {
                                        body = ApiClient.s(note, "text");
                                    }
                                    openNote(st, title, body,
                                        ApiClient.s(note, "id"), null);
                                }
                            });
                    }
                }
                if (!shown) dynLine(act, box, "No saved notes yet.", 10);
            }
            public void onError(ApiClient.ApiException e) {
                // Device notes above still work; say so plainly.
                dynHint(act, box, "Notes in your account could not be "
                    + "loaded. Check your internet and open Notepad again.");
                if (!deviceAny) dynLine(act, box, "No saved notes yet.", 10);
            }
        });
    }

    private static String readDeviceNoteBody(MainActivity act, JSONObject entry) {
        // Older metadata may carry the body inline; prefer the file.
        String fileName = ApiClient.s(entry, "file");
        if (fileName.isEmpty()) {
            String id = ApiClient.s(entry, "id");
            if (!id.isEmpty()) fileName = id + ".txt";
        }
        if (!fileName.isEmpty()) {
            File file = new File(notesDir(act), fileName);
            if (file.isFile()) {
                try {
                    FileInputStream in = new FileInputStream(file);
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    in.close();
                    return new String(out.toByteArray(),
                        StandardCharsets.UTF_8);
                } catch (Exception e) {
                    return null;
                }
            }
        }
        String inline = ApiClient.s(entry, "body");
        return inline.isEmpty() && !entry.has("body") ? null : inline;
    }

    // ================= Voice Recorder =================

    private static final class RecorderState {
        Ui.Screen screen;
        TextView timer;
        LinearLayout listBox;
        Button allowBtn;
        MediaRecorder recorder;
        File recordingFile;
        long startedAt;
        MediaPlayer player;
        File playingFile;
        boolean playerPaused;
        File deleteArmedFile;
        final Handler handler = new Handler(Looper.getMainLooper());
        final Map<String, Long> durations = new HashMap<String, Long>();
        Runnable tick;
    }

    public static Ui.Screen voiceRecorder(final MainActivity act) {
        final RecorderState st = new RecorderState();
        final Ui.Screen screen = new Ui.Screen(act, "Voice Recorder");
        st.screen = screen;
        screen.hint("Recordings are saved in this app on this device. "
            + "You can play, share, save to Downloads, or delete each one.");
        st.timer = screen.line("Recording time, 0 seconds");
        screen.placeStatus();
        screen.button("Start recording", new Ui.Action() {
            public void run() { startRecordingFlow(act, st); }
        });
        screen.button("Stop recording", new Ui.Action() {
            public void run() { stopRecording(act, st, true); }
        });
        st.allowBtn = screen.button("Allow microphone", new Ui.Action() {
            public void run() { startRecordingFlow(act, st); }
        });
        st.allowBtn.setVisibility(View.GONE);
        st.listBox = container(screen);
        NativeTools.backButton(screen);
        screen.onHide = new Runnable() {
            public void run() {
                // Leaving the screen: keep a recording in progress as a
                // saved file, stop playback, release both engines.
                if (st.recorder != null) stopRecording(act, st, false);
                stopPlayer(st);
            }
        };
        screen.onResume = new Runnable() {
            public void run() { refreshRecordingList(act, st); }
        };
        refreshRecordingList(act, st);
        return screen;
    }

    private static File recordingsDir(MainActivity act) {
        File dir = new File(act.getFilesDir(), "recordings");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    private static void startRecordingFlow(final MainActivity act,
                                           final RecorderState st) {
        if (st.recorder != null) {
            st.screen.announce("Already recording. "
                + "Tap Stop recording when finished.");
            return;
        }
        act.requestNativePermission("android.permission.RECORD_AUDIO",
            new Runnable() {
                public void run() {
                    if (!granted(act, "android.permission.RECORD_AUDIO")) {
                        st.allowBtn.setVisibility(View.VISIBLE);
                        st.screen.err("Microphone permission was not allowed. "
                            + "Tap Allow microphone and allow it, or allow "
                            + "Microphone in Permission Centre or Android "
                            + "Settings.");
                        return;
                    }
                    st.allowBtn.setVisibility(View.GONE);
                    startRecording(act, st);
                }
            });
    }

    private static void startRecording(MainActivity act, RecorderState st) {
        stopPlayer(st);
        File file = new File(recordingsDir(act),
            "rec-" + System.currentTimeMillis() + ".m4a");
        MediaRecorder recorder = new MediaRecorder();
        try {
            recorder.setAudioSource(MediaRecorder.AudioSource.MIC);
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
            recorder.setAudioEncodingBitRate(128000);
            recorder.setAudioSamplingRate(44100);
            recorder.setOutputFile(file.getAbsolutePath());
            recorder.prepare();
            recorder.start();
        } catch (Exception e) {
            try { recorder.release(); } catch (Exception ignored) {}
            file.delete();
            st.screen.err("Recording could not start. "
                + "Another app may be using the microphone. "
                + "Please try again.");
            return;
        }
        st.recorder = recorder;
        st.recordingFile = file;
        st.startedAt = System.currentTimeMillis();
        st.timer.setText("Recording time, 0 seconds");
        final RecorderState state = st;
        st.tick = new Runnable() {
            public void run() {
                if (state.recorder == null) return;
                long secs = (System.currentTimeMillis() - state.startedAt) / 1000;
                if (secs < 60) {
                    state.timer.setText("Recording time, " + secs
                        + (secs == 1 ? " second" : " seconds"));
                } else {
                    long mins = secs / 60;
                    long rest = secs % 60;
                    state.timer.setText("Recording time, " + mins
                        + (mins == 1 ? " minute " : " minutes ")
                        + rest + (rest == 1 ? " second" : " seconds"));
                }
                state.handler.postDelayed(this, 500);
            }
        };
        st.handler.postDelayed(st.tick, 500);
        st.screen.info("Recording. Tap Stop recording when finished.");
        st.screen.announce("Recording started.");
    }

    private static void stopRecording(MainActivity act, RecorderState st,
                                      boolean announceResult) {
        if (st.recorder == null) {
            if (announceResult) st.screen.announce("Not recording.");
            return;
        }
        if (st.tick != null) st.handler.removeCallbacks(st.tick);
        st.tick = null;
        File file = st.recordingFile;
        boolean ok = true;
        try {
            st.recorder.stop();
        } catch (RuntimeException e) {
            ok = false; // stopped too quickly, no valid audio
        }
        try { st.recorder.release(); } catch (Exception ignored) {}
        st.recorder = null;
        st.recordingFile = null;
        st.timer.setText("Recording time, 0 seconds");
        if (!ok || file == null || !file.isFile() || file.length() == 0) {
            if (file != null) file.delete();
            if (announceResult) {
                st.screen.err("That recording was too short and was not "
                    + "saved. Please record again.");
            }
        } else if (announceResult) {
            st.screen.ok("Recording ready. Play it, or save or share it.");
        }
        refreshRecordingList(act, st);
    }

    private static List<File> recordingFiles(MainActivity act) {
        File[] files = recordingsDir(act).listFiles();
        List<File> list = new ArrayList<File>();
        if (files != null) {
            for (File f : files) {
                if (f.isFile() && f.getName().toLowerCase(Locale.ENGLISH)
                        .endsWith(".m4a")) {
                    list.add(f);
                }
            }
        }
        Collections.sort(list, new Comparator<File>() {
            public int compare(File a, File b) {
                return Long.compare(b.lastModified(), a.lastModified());
            }
        });
        return list;
    }

    private static long recordingDuration(RecorderState st, File file) {
        Long cached = st.durations.get(file.getAbsolutePath());
        if (cached != null) return cached;
        long duration = -1;
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            retriever.setDataSource(file.getAbsolutePath());
            String value = retriever.extractMetadata(
                MediaMetadataRetriever.METADATA_KEY_DURATION);
            if (value != null) duration = Long.parseLong(value);
        } catch (Exception ignored) {
        } finally {
            try { retriever.release(); } catch (Exception ignored) {}
        }
        st.durations.put(file.getAbsolutePath(), duration);
        return duration;
    }

    private static String recordingName(File file) {
        return "recording, " + fmtMillis(file.lastModified());
    }

    private static void refreshRecordingList(final MainActivity act,
                                             final RecorderState st) {
        LinearLayout box = st.listBox;
        box.removeAllViews();
        dynSubheading(act, box, "Your recordings");
        List<File> files = recordingFiles(act);
        if (files.isEmpty()) {
            dynLine(act, box, "No recordings yet. Tap Start recording.", 10);
            return;
        }
        dynHint(act, box, "Total " + files.size()
            + (files.size() == 1 ? " recording" : " recordings")
            + ", newest first.");
        for (final File file : files) {
            String name = recordingName(file);
            long duration = recordingDuration(st, file);
            String detail = duration >= 0 ? ", " + durationWords(duration) : "";
            boolean playingThis = st.player != null
                && file.equals(st.playingFile) && !st.playerPaused;
            boolean pausedThis = st.player != null
                && file.equals(st.playingFile) && st.playerPaused;
            String playLabel = playingThis
                ? "Pause " + name + detail
                : (pausedThis ? "Resume " : "Play ") + name + detail;
            dynButton(act, box, playLabel, new Ui.Action() {
                public void run() { togglePlay(act, st, file); }
            });
            dynButton(act, box, "Share " + name, new Ui.Action() {
                public void run() { shareRecording(act, st, file); }
            });
            dynButton(act, box, "Save to Downloads, " + name,
                new Ui.Action() {
                    public void run() {
                        final File source = file;
                        saveToDownloads(act, st.screen,
                            "bcw-" + file.getName(), "audio/mp4",
                            new ByteSource() {
                                InputStream open() throws Exception {
                                    return new FileInputStream(source);
                                }
                            });
                    }
                });
            boolean armed = file.equals(st.deleteArmedFile);
            dynButton(act, box,
                armed ? "Tap again to delete " + name : "Delete " + name,
                new Ui.Action() {
                    public void run() { deleteRecording(act, st, file); }
                });
        }
    }

    private static void togglePlay(MainActivity act, RecorderState st,
                                   File file) {
        if (st.player != null && file.equals(st.playingFile)) {
            if (st.playerPaused) {
                st.player.start();
                st.playerPaused = false;
                st.screen.announce("Playing " + recordingName(file) + ".");
            } else {
                st.player.pause();
                st.playerPaused = true;
                st.screen.announce("Paused.");
            }
            refreshRecordingList(act, st);
            return;
        }
        stopPlayer(st);
        MediaPlayer player = new MediaPlayer();
        try {
            player.setDataSource(file.getAbsolutePath());
            player.prepare();
        } catch (Exception e) {
            try { player.release(); } catch (Exception ignored) {}
            st.screen.err("That recording could not be played.");
            return;
        }
        st.player = player;
        st.playingFile = file;
        st.playerPaused = false;
        final RecorderState state = st;
        final MainActivity activity = act;
        player.setOnCompletionListener(
            new MediaPlayer.OnCompletionListener() {
                public void onCompletion(MediaPlayer mp) {
                    stopPlayer(state);
                    state.screen.announce("Finished playing recording.");
                    refreshRecordingList(activity, state);
                }
            });
        player.start();
        st.screen.announce("Playing " + recordingName(file) + ".");
        refreshRecordingList(act, st);
    }

    private static void stopPlayer(RecorderState st) {
        if (st.player != null) {
            try { st.player.stop(); } catch (Exception ignored) {}
            try { st.player.release(); } catch (Exception ignored) {}
            st.player = null;
        }
        st.playingFile = null;
        st.playerPaused = false;
    }

    private static void shareRecording(final MainActivity act,
                                       final RecorderState st,
                                       final File file) {
        if (Build.VERSION.SDK_INT < 29) {
            // No FileProvider in this app; on old Android a file Uri can
            // still be shared, on new Android it would be blocked, so
            // new Android goes through MediaStore below.
            try {
                Intent send = new Intent(Intent.ACTION_SEND);
                send.setType("audio/mp4");
                send.putExtra(Intent.EXTRA_STREAM, Uri.fromFile(file));
                send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                act.startActivity(Intent.createChooser(send, "Share recording"));
            } catch (Exception e) {
                st.screen.err("Sharing did not open. "
                    + "Save the recording to Downloads and share it from "
                    + "your Files app.");
            }
            return;
        }
        st.screen.info("Preparing recording to share, please wait");
        new Thread(new Runnable() {
            public void run() {
                Uri uri = null;
                try {
                    ContentValues values = new ContentValues();
                    values.put(MediaStore.MediaColumns.DISPLAY_NAME,
                        "bcw-" + file.getName());
                    values.put(MediaStore.MediaColumns.MIME_TYPE, "audio/mp4");
                    values.put(MediaStore.MediaColumns.RELATIVE_PATH,
                        Environment.DIRECTORY_DOWNLOADS);
                    values.put(MediaStore.MediaColumns.IS_PENDING, 1);
                    uri = act.getContentResolver().insert(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                    if (uri != null) {
                        OutputStream out =
                            act.getContentResolver().openOutputStream(uri);
                        InputStream in = new FileInputStream(file);
                        byte[] buf = new byte[8192];
                        int n;
                        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                        out.close();
                        in.close();
                        ContentValues done = new ContentValues();
                        done.put(MediaStore.MediaColumns.IS_PENDING, 0);
                        act.getContentResolver().update(uri, done, null, null);
                    }
                } catch (Exception e) {
                    uri = null;
                }
                final Uri shareUri = uri;
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (act.isFinishing()) return;
                        if (shareUri == null) {
                            st.screen.err("Sharing did not open. "
                                + "Save the recording to Downloads and "
                                + "share it from your Files app.");
                            return;
                        }
                        try {
                            Intent send = new Intent(Intent.ACTION_SEND);
                            send.setType("audio/mp4");
                            send.putExtra(Intent.EXTRA_STREAM, shareUri);
                            send.addFlags(
                                Intent.FLAG_GRANT_READ_URI_PERMISSION);
                            act.startActivity(Intent.createChooser(
                                send, "Share recording"));
                            st.screen.info("A copy was also saved in "
                                + "Downloads as bcw-" + file.getName() + ".");
                        } catch (Exception e) {
                            st.screen.err("No app was found to share with. "
                                + "A copy is saved in Downloads as bcw-"
                                + file.getName() + ".");
                        }
                    }
                });
            }
        }, "bcw-recording-share").start();
    }

    private static void deleteRecording(MainActivity act, RecorderState st,
                                        File file) {
        if (!file.equals(st.deleteArmedFile)) {
            st.deleteArmedFile = file;
            st.screen.info("Tap Delete again to delete "
                + recordingName(file) + ". This cannot be undone.");
            refreshRecordingList(act, st);
            return;
        }
        st.deleteArmedFile = null;
        if (file.equals(st.playingFile)) stopPlayer(st);
        st.durations.remove(file.getAbsolutePath());
        if (file.delete()) {
            st.screen.ok("Recording deleted.");
        } else {
            st.screen.err("That recording could not be deleted.");
        }
        refreshRecordingList(act, st);
    }

    // ================= Permission Centre =================

    private static final class PermissionEntry {
        final String name;
        final String why;
        final String permission; // null = always allowed, no runtime ask
        PermissionEntry(String name, String why, String permission) {
            this.name = name;
            this.why = why;
            this.permission = permission;
        }
    }

    private static List<PermissionEntry> permissionEntries() {
        List<PermissionEntry> list = new ArrayList<PermissionEntry>();
        list.add(new PermissionEntry("Microphone",
            "Voice recorder and audio tools",
            "android.permission.RECORD_AUDIO"));
        list.add(new PermissionEntry("Camera",
            "Video recording and frame capture",
            "android.permission.CAMERA"));
        list.add(new PermissionEntry("Location",
            "Location-aware tools",
            "android.permission.ACCESS_FINE_LOCATION"));
        list.add(new PermissionEntry("Notifications",
            "Approval and announcement alerts",
            Build.VERSION.SDK_INT >= 33
                ? "android.permission.POST_NOTIFICATIONS" : null));
        list.add(new PermissionEntry("Clipboard",
            "Copy buttons in tools", null));
        list.add(new PermissionEntry("Contacts",
            "Find and use your contacts in contact tools",
            "android.permission.READ_CONTACTS"));
        list.add(new PermissionEntry("Storage",
            "Read photos, videos and audio files from this device",
            Build.VERSION.SDK_INT >= 33
                ? "android.permission.READ_MEDIA_IMAGES"
                : "android.permission.READ_EXTERNAL_STORAGE"));
        return list;
    }

    private static boolean permissionAllowed(MainActivity act,
                                             PermissionEntry entry) {
        if (entry.permission == null) return true;
        if ("Location".equals(entry.name)) {
            return granted(act, "android.permission.ACCESS_FINE_LOCATION")
                || granted(act, "android.permission.ACCESS_COARSE_LOCATION");
        }
        return granted(act, entry.permission);
    }

    public static Ui.Screen permissionCentre(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "Permission Centre");
        screen.hint("Allow only what you need. You can change any "
            + "permission later in Android Settings.");
        screen.hint("Location: if you allow it, the app can share your "
            + "exact city. If you do not allow it, the app still works "
            + "and only the approximate city from your internet "
            + "connection is used.");
        screen.placeStatus();
        for (final PermissionEntry entry : permissionEntries()) {
            boolean allowed = permissionAllowed(act, entry);
            screen.line(entry.name + ", "
                + (allowed ? "allowed" : "not allowed")
                + ". " + entry.why + ".");
            if (!allowed && entry.permission != null) {
                screen.button("Allow " + entry.name, new Ui.Action() {
                    public void run() {
                        act.requestNativePermission(entry.permission,
                            new Runnable() {
                                public void run() {
                                    boolean now =
                                        permissionAllowed(act, entry);
                                    act.replaceCurrent(
                                        permissionCentre(act));
                                    act.announceCurrent(now
                                        ? entry.name + " allowed."
                                        : entry.name + " was not allowed. "
                                            + "You can allow it later in "
                                            + "Android Settings.");
                                }
                            });
                    }
                });
            }
        }
        screen.button("Check permissions again", new Ui.Action() {
            public void run() {
                act.replaceCurrent(permissionCentre(act));
                act.announceCurrent("Checking permissions.");
            }
        });
        screen.button("Open app settings", new Ui.Action() {
            public void run() {
                try {
                    Intent intent = new Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + act.getPackageName()));
                    act.startActivity(intent);
                    screen.announce("App settings opened. After changing "
                        + "a permission, come back and tap Check "
                        + "permissions again.");
                } catch (Exception e) {
                    screen.err("App settings could not be opened. Open "
                        + "Android Settings, then Apps, then BCW Tools Pro, "
                        + "then Permissions.");
                }
            }
        });
        NativeTools.backButton(screen);
        return screen;
    }

    // ================= Reader (text to speech) =================

    // One shared engine for the app: leaving Reader stops the speech
    // but keeps the engine ready for the next visit.
    private static TextToSpeech sharedTts;
    private static boolean sharedTtsReady;
    private static boolean sharedTtsFailed;

    private static final class ReaderState {
        Ui.Screen screen;
        EditText text;
        EditText speed;
        EditText pitch;
        Spinner voiceSpinner;
        List<Voice> voices = new ArrayList<Voice>();
        List<String> chunks = new ArrayList<String>();
        int lastStarted;     // chunk currently being read
        int resumeIndex;     // chunk to re-read on Resume
        int generation;      // stale utterance callbacks are ignored
        boolean speaking;
        boolean paused;
    }

    public static Ui.Screen reader(final MainActivity act) {
        final ReaderState st = new ReaderState();
        final Ui.Screen screen = new Ui.Screen(act, "Reader");
        st.screen = screen;
        screen.hint("This tool reads text aloud. "
            + "For PDF and documents use Document Reader.");
        st.text = screen.field("Text to read aloud", Ui.INPUT_MULTILINE,
            "Write or paste the text, or open a text file below.");
        st.text.setMinLines(6);
        st.text.setGravity(Gravity.TOP | Gravity.START);
        screen.button("Open a text file", new Ui.Action() {
            public void run() {
                act.pickFile(new String[]{"text/*"},
                    new MainActivity.UriCallback() {
                        public void run(Uri uri) {
                            if (uri == null) return;
                            readTextFile(act, uri, new TextFileCallback() {
                                public void onText(String name, String text) {
                                    st.text.setText(text);
                                    screen.announce("Opened " + name + ", "
                                        + text.length() + " characters.");
                                }
                                public void onError(String message) {
                                    screen.err(message);
                                }
                            });
                        }
                    });
            }
        });
        st.voiceSpinner = NativeTools.spinner(screen, "Voice",
            new String[]{"Default voice"});
        st.speed = screen.field("Speed, percent", Ui.INPUT_NUMBER,
            "100 is normal speed. You can write 50 to 200.");
        st.speed.setText("100");
        st.pitch = screen.field("Pitch, percent", Ui.INPUT_NUMBER,
            "100 is normal pitch. You can write 50 to 150.");
        st.pitch.setText("100");
        screen.placeStatus();
        screen.button("Read aloud", new Ui.Action() {
            public void run() { readAloud(act, st); }
        });
        screen.button("Pause reading", new Ui.Action() {
            public void run() { pauseReading(st); }
        });
        screen.button("Resume reading", new Ui.Action() {
            public void run() { resumeReading(st); }
        });
        screen.button("Stop reading", new Ui.Action() {
            public void run() { stopReading(st, true); }
        });
        NativeTools.backButton(screen);
        screen.onHide = new Runnable() {
            public void run() { stopReading(st, false); }
        };
        initReaderTts(act, st);
        return screen;
    }

    private static void initReaderTts(final MainActivity act,
                                      final ReaderState st) {
        if (sharedTts != null && sharedTtsReady) {
            attachReaderListener(st);
            loadReaderVoices(act, st);
            return;
        }
        if (sharedTtsFailed) {
            st.screen.statusQuiet(
                "Text to speech is not available on this phone.");
            return;
        }
        st.screen.statusQuiet("Preparing the reading voice, please wait.");
        if (sharedTts != null) {
            // Engine is still starting from an earlier visit; its init
            // callback below will fill this screen in too.
            attachReaderListener(st);
            pendingReader = st;
            return;
        }
        pendingReader = st;
        sharedTts = new TextToSpeech(act,
            new TextToSpeech.OnInitListener() {
                public void onInit(int status) {
                    ReaderState target = pendingReader;
                    if (status == TextToSpeech.SUCCESS) {
                        sharedTtsReady = true;
                        if (target != null) {
                            attachReaderListener(target);
                            loadReaderVoices(act, target);
                            if (act.isCurrent(target.screen)) {
                                target.screen.info("Reader ready.");
                            }
                        }
                    } else {
                        sharedTtsFailed = true;
                        if (target != null && act.isCurrent(target.screen)) {
                            target.screen.err("Text to speech is not "
                                + "available on this phone.");
                        }
                    }
                }
            });
    }

    private static ReaderState pendingReader;

    private static void attachReaderListener(final ReaderState st) {
        if (sharedTts == null) return;
        sharedTts.setOnUtteranceProgressListener(
            new UtteranceProgressListener() {
                public void onStart(String utteranceId) {
                    int[] parsed = parseUtterance(utteranceId);
                    if (parsed != null && parsed[0] == st.generation) {
                        st.lastStarted = parsed[1];
                    }
                }
                public void onDone(String utteranceId) {
                    int[] parsed = parseUtterance(utteranceId);
                    if (parsed == null || parsed[0] != st.generation) return;
                    if (st.speaking && !st.paused
                            && parsed[1] >= st.chunks.size() - 1) {
                        st.speaking = false;
                        st.screen.announce("Finished reading.");
                    }
                }
                public void onError(String utteranceId) {
                    int[] parsed = parseUtterance(utteranceId);
                    if (parsed == null || parsed[0] != st.generation) return;
                    if (st.speaking && !st.paused) {
                        st.speaking = false;
                        st.screen.err("Reading stopped because of a "
                            + "voice problem. Please try Read aloud again.");
                    }
                }
            });
    }

    private static int[] parseUtterance(String utteranceId) {
        if (utteranceId == null) return null;
        String[] parts = utteranceId.split(":");
        if (parts.length != 3 || !"bcw-reader".equals(parts[0])) return null;
        try {
            return new int[]{Integer.parseInt(parts[1]),
                Integer.parseInt(parts[2])};
        } catch (Exception e) {
            return null;
        }
    }

    private static void loadReaderVoices(MainActivity act, ReaderState st) {
        List<Voice> voices = new ArrayList<Voice>();
        try {
            Set<Voice> set = sharedTts.getVoices();
            if (set != null) voices.addAll(set);
        } catch (Exception ignored) {}
        Collections.sort(voices, new Comparator<Voice>() {
            public int compare(Voice a, Voice b) {
                String la = a.getLocale() == null ? ""
                    : a.getLocale().getDisplayName(Locale.ENGLISH);
                String lb = b.getLocale() == null ? ""
                    : b.getLocale().getDisplayName(Locale.ENGLISH);
                int byLang = la.compareToIgnoreCase(lb);
                return byLang != 0 ? byLang
                    : a.getName().compareToIgnoreCase(b.getName());
            }
        });
        st.voices = voices;
        List<String> labels = new ArrayList<String>();
        labels.add("Default voice");
        for (Voice voice : voices) {
            String lang = voice.getLocale() == null ? ""
                : voice.getLocale().getDisplayName(Locale.ENGLISH);
            labels.add(lang.isEmpty()
                ? voice.getName() : voice.getName() + ", " + lang);
        }
        ArrayAdapter<String> adapter = new ArrayAdapter<String>(act,
            android.R.layout.simple_spinner_item, labels);
        adapter.setDropDownViewResource(
            android.R.layout.simple_spinner_dropdown_item);
        st.voiceSpinner.setAdapter(adapter);
        st.voiceSpinner.setSelection(0);
    }

    private static List<String> readerChunks(String text) {
        List<String> chunks = new ArrayList<String>();
        String[] sentences = text.split("(?<=[.!?۔\\n])\\s*");
        for (String sentence : sentences) {
            String chunk = sentence.trim();
            while (chunk.length() > 3500) {
                int cut = chunk.lastIndexOf(' ', 3500);
                if (cut < 500) cut = 3500;
                chunks.add(chunk.substring(0, cut).trim());
                chunk = chunk.substring(cut).trim();
            }
            if (!chunk.isEmpty()) chunks.add(chunk);
        }
        if (chunks.isEmpty() && !text.trim().isEmpty()) {
            chunks.add(text.trim());
        }
        return chunks;
    }

    private static int percentField(EditText field, int fallback,
                                    int min, int max) {
        try {
            int value = Integer.parseInt(
                field.getText().toString().trim());
            return Math.max(min, Math.min(max, value));
        } catch (Exception e) {
            return fallback;
        }
    }

    private static void readAloud(MainActivity act, ReaderState st) {
        if (sharedTtsFailed) {
            st.screen.err("Text to speech is not available on this phone.");
            return;
        }
        if (sharedTts == null || !sharedTtsReady) {
            st.screen.err("The reading voice is still preparing. "
                + "Please wait a moment and tap Read aloud again.");
            return;
        }
        String value = st.text.getText().toString().trim();
        if (value.isEmpty()) {
            st.screen.err("Write or open some text first.");
            return;
        }
        attachReaderListener(st);
        int selected = st.voiceSpinner.getSelectedItemPosition();
        try {
            if (selected <= 0 || selected - 1 >= st.voices.size()) {
                Voice fallback = sharedTts.getDefaultVoice();
                if (fallback != null) {
                    sharedTts.setVoice(fallback);
                    if (fallback.getLocale() != null) {
                        sharedTts.setLanguage(fallback.getLocale());
                    }
                }
            } else {
                Voice voice = st.voices.get(selected - 1);
                sharedTts.setVoice(voice);
                if (voice.getLocale() != null) {
                    sharedTts.setLanguage(voice.getLocale());
                }
            }
        } catch (Exception ignored) {}
        sharedTts.setSpeechRate(
            percentField(st.speed, 100, 50, 200) / 100f);
        sharedTts.setPitch(
            percentField(st.pitch, 100, 50, 150) / 100f);
        st.chunks = readerChunks(value);
        st.speaking = true;
        st.paused = false;
        st.resumeIndex = 0;
        speakReaderFrom(st, 0);
        st.screen.ok("Reading aloud, " + st.chunks.size()
            + (st.chunks.size() == 1 ? " part." : " parts."));
        st.screen.announce("Reading aloud.");
    }

    private static void speakReaderFrom(ReaderState st, int fromIndex) {
        st.generation++;
        st.lastStarted = fromIndex;
        sharedTts.stop();
        for (int i = fromIndex; i < st.chunks.size(); i++) {
            sharedTts.speak(st.chunks.get(i), TextToSpeech.QUEUE_ADD,
                null, "bcw-reader:" + st.generation + ":" + i);
        }
    }

    private static void pauseReading(ReaderState st) {
        if (!st.speaking || st.paused || sharedTts == null) {
            st.screen.announce("Not reading.");
            return;
        }
        // Android text to speech has no true pause: stop now and
        // remember the current sentence; Resume reads it again.
        st.resumeIndex = Math.max(0,
            Math.min(st.lastStarted, st.chunks.size() - 1));
        st.paused = true;
        st.generation++;
        sharedTts.stop();
        st.screen.announce("Paused.");
    }

    private static void resumeReading(ReaderState st) {
        if (!st.speaking || !st.paused || sharedTts == null
                || !sharedTtsReady) {
            st.screen.announce("Nothing to resume. Tap Read aloud.");
            return;
        }
        st.paused = false;
        speakReaderFrom(st, st.resumeIndex);
        st.screen.announce("Resumed.");
    }

    private static void stopReading(ReaderState st, boolean announceResult) {
        boolean wasActive = st.speaking;
        st.speaking = false;
        st.paused = false;
        st.generation++;
        if (sharedTts != null) {
            try { sharedTts.stop(); } catch (Exception ignored) {}
        }
        if (announceResult) {
            st.screen.announce(wasActive ? "Stopped." : "Not reading.");
        }
    }

    // ================= WhatsApp Link Maker =================

    public static Ui.Screen whatsappLink(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "WhatsApp Link Maker");
        screen.line("What this does: type someone's WhatsApp number "
            + "with country code, and a message if you want. This tool "
            + "makes a link. Anyone who taps the link opens a WhatsApp "
            + "chat with that number, without saving the number as a "
            + "contact first. Then copy the link or share it.");
        screen.line("\u06cc\u06c1 \u0679\u0648\u0644 \u06a9\u06cc\u0627 "
            + "\u06a9\u0631\u062a\u0627 \u06c1\u06d2: \u06a9\u0633\u06cc "
            + "\u06a9\u0627 \u0648\u0627\u0679\u0633 \u0627\u06cc\u067e "
            + "\u0646\u0645\u0628\u0631 \u0645\u0644\u06a9 \u06a9\u06d2 "
            + "\u06a9\u0648\u0688 \u06a9\u06d2 \u0633\u0627\u062a\u06be "
            + "\u0644\u06a9\u06be\u06cc\u06ba\u060c \u0627\u0648\u0631 "
            + "\u0686\u0627\u06c1\u06cc\u06ba \u062a\u0648 "
            + "\u067e\u06cc\u063a\u0627\u0645 \u0628\u06be\u06cc "
            + "\u0644\u06a9\u06be\u06cc\u06ba\u06d4 \u06cc\u06c1 "
            + "\u0679\u0648\u0644 \u0627\u06cc\u06a9 \u0644\u0646\u06a9 "
            + "\u0628\u0646\u0627\u0626\u06d2 \u06af\u0627\u06d4 "
            + "\u062c\u0648 \u0628\u06be\u06cc \u0627\u0633 "
            + "\u0644\u0646\u06a9 \u067e\u0631 \u0679\u06cc\u067e "
            + "\u06a9\u0631\u06d2 \u06af\u0627\u060c \u0627\u0633 "
            + "\u0646\u0645\u0628\u0631 \u06a9\u06d2 \u0633\u0627\u062a\u06be "
            + "\u0648\u0627\u0679\u0633 \u0627\u06cc\u067e "
            + "\u0686\u06cc\u0679 \u06a9\u06be\u0644 \u062c\u0627\u0626\u06d2 "
            + "\u06af\u06cc\u060c \u0646\u0645\u0628\u0631 \u06a9\u0648 "
            + "\u0631\u0627\u0628\u0637\u06d2 \u0645\u06cc\u06ba "
            + "\u0645\u062d\u0641\u0648\u0638 \u06a9\u06cc\u06d2 "
            + "\u0628\u063a\u06cc\u0631\u06d4 \u067e\u06be\u0631 "
            + "\u0644\u0646\u06a9 \u06a9\u0627\u067e\u06cc "
            + "\u06a9\u0631\u06cc\u06ba \u06cc\u0627 \u0634\u06cc\u0626\u0631 "
            + "\u06a9\u0631\u06cc\u06ba\u06d4");
        screen.line("Example: number 923001234567 and message Hello "
            + "makes the link https://wa.me/923001234567?text=Hello");
        final EditText number = screen.field(
            "Other person's WhatsApp number, with country code",
            Ui.INPUT_PHONE,
            "Country code first. For Pakistan, type 92, then the number "
                + "without the first zero. Example: 923001234567. "
                + "Do not type only 03001234567.");
        final EditText message = screen.field(
            "Message to show ready in WhatsApp, optional",
            Ui.INPUT_MULTILINE,
            "When someone taps your link, this message will already be "
                + "written in the WhatsApp chat. They still tap Send "
                + "in WhatsApp. Leave empty for no message.");
        screen.placeStatus();
        final String[] link = new String[]{""};
        final TextView[] resultBox = new TextView[1];
        screen.button("Make WhatsApp link", new Ui.Action() {
            public void run() { makeWhatsappLink(screen, number, message,
                resultBox[0], link); }
        });
        resultBox[0] = screen.line(
            "Your WhatsApp link will appear here.");
        final TextView result = resultBox[0];
        screen.button("Copy WhatsApp link", new Ui.Action() {
            public void run() {
                if (makeWhatsappLink(screen, number, message, result, link)) {
                    NativeTools.copyText(act, link[0], "Link copied.", screen);
                }
            }
        });
        screen.button("Test link, open in WhatsApp", new Ui.Action() {
            public void run() {
                if (!makeWhatsappLink(screen, number, message, result, link)) {
                    return;
                }
                try {
                    act.startActivity(new Intent(Intent.ACTION_VIEW,
                        Uri.parse(link[0])));
                } catch (Exception e) {
                    screen.err("WhatsApp could not be opened. "
                        + "Copy the link and paste it in your browser.");
                }
            }
        });
        screen.button("Share WhatsApp link", new Ui.Action() {
            public void run() {
                if (makeWhatsappLink(screen, number, message, result, link)) {
                    NativeTools.shareText(act, link[0], "WhatsApp link");
                }
            }
        });
        NativeTools.backButton(screen);
        return screen;
    }

    private static boolean makeWhatsappLink(Ui.Screen screen,
                                            EditText number,
                                            EditText message,
                                            TextView result,
                                            String[] linkOut) {
        try {
            String link = ToolLogic.whatsappLink(
                trimmed(number),
                message.getText().toString());
            linkOut[0] = link;
            result.setText(link);
            screen.ok("WhatsApp link ready. Copy it or share it. "
                + "Anyone tapping it opens a WhatsApp chat with "
                + "that number.");
            screen.announce("WhatsApp link ready.");
            return true;
        } catch (IllegalArgumentException e) {
            String msg = e.getMessage();
            if (msg == null || msg.isEmpty()) {
                msg = "Enter the full number with country code, "
                    + "for example 923001234567.";
            }
            screen.err(msg + " \u0628\u0631\u0627\u06c1 \u06a9\u0631\u0645 "
                + "\u0645\u0644\u06a9 \u06a9\u06d2 \u06a9\u0648\u0688 "
                + "\u06a9\u06d2 \u0633\u0627\u062a\u06be \u0645\u06a9\u0645\u0644 "
                + "\u0646\u0645\u0628\u0631 \u0644\u06a9\u06be\u06cc\u06ba\u06d4");
            return false;
        }
    }
}
