package __PACKAGE__;

import android.content.ContentValues;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.webkit.MimeTypeMap;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.view.View;
import android.widget.Button;
import android.widget.SeekBar;
import android.widget.TextView;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URLEncoder;
import java.util.HashMap;
import java.util.Map;

/**
 * Attach button in every chat (owner orders 2026-12-21):
 * Public chat, Message Admin team and the Live Voice Room.
 * Gallery (photos and videos), Audio, Document and Contact,
 * WhatsApp-style, at the left of the edit box. A sent file
 * keeps the exact name it had on the sender's phone. Writing
 * in the message box first and then tapping Attach sends that
 * text as the file's caption (read and cleared on the UI
 * thread before any background upload); with no caption the
 * phone file name is shown, as before. Document accepts ANY
 * file type (video, audio, APK, anything) and sends it as a
 * document/file: the recipient taps it, it downloads, and the
 * phone asks which app should open it. Gallery and Audio keep
 * their own photo/video and audio presentation. Polls are
 * NOT in Attach: they are Public chat only, created and viewed
 * from More options there. An Android app file (APK) can be
 * sent as a document; it is never installed automatically and
 * downloading one first shows a clear warning.
 *
 * Feature control (owner order 2026-12-22): sending files is
 * controlled separately in each place - "chat-files-public",
 * "chat-files-voiceroom" and "chat-files-adminteam" - each
 * starting Off-coming soon for ordinary members (owner turns
 * it On, or On for testers, in Admin Feature control).
 * Hidden removes the button in that place. In Public chat
 * and the Voice Room the Admin team can always send
 * (testing and moderation), but Message Admin team files
 * follow the chat-files-adminteam state for BOTH members
 * and the Admin team: Off shows Coming soon even in BCW
 * Admin, Hidden removes the button there too. The server
 * enforces the same gates plus type, size (10 MB members /
 * 25 MB Admin team) and daily limits.
 *
 * Contact privacy: Android's own contact picker is used, so only
 * the one contact the sender personally chooses is read and sent;
 * the address book is never read or uploaded.
 */
public final class Attachments {
    private Attachments() {}

    /** The old single control; kept only for the fallback in
     *  FeatureStates. New code passes the per-place key. */
    public static final String FEATURE =
        FeatureStates.LEGACY_CHAT_ATTACHMENTS;
    private static final long MAX_READ_BYTES = 26L * 1024 * 1024;

    public interface CaptionSource { String caption(); }
    public interface SentListener { void onSent(JSONObject message); }

    /** Show the Attach button in this place at all? Hidden
     *  removes it for ordinary members; Admin-tagged members
     *  and testers with access still see it (testing). In
     *  BCW Admin it always shows in Public chat and the
     *  Voice Room, but Message Admin team follows the raw
     *  state there too (owner order 2026-12-22). */
    public static boolean visible(MainActivity act,
            String featureKey) {
        if (ApiClient.isAdmin()) {
            return !FeatureStates.CHAT_FILES_ADMINTEAM
                    .equals(featureKey)
                || !FeatureStates.HIDDEN.equals(
                    FeatureStates.state(act, featureKey));
        }
        return !FeatureStates.isHidden(act, featureKey);
    }

    /** May files actually be sent from this place now? Off
     *  keeps the button but tapping it shows Coming soon. */
    public static boolean allowed(MainActivity act,
            String featureKey) {
        if (ApiClient.isAdmin()) {
            return !FeatureStates.CHAT_FILES_ADMINTEAM
                    .equals(featureKey)
                || FeatureStates.rawIsOn(act, featureKey);
        }
        return FeatureStates.isOn(act, featureKey);
    }

    /** "document: file.pdf, 2.3 MB" / "contact: Name, number" /
     *  "poll: Title" for one-swipe message labels. */
    public static String label(JSONObject message) {
        JSONObject a = ApiClient.obj(message, "attachment");
        String kind = ApiClient.s(a, "kind");
        if (kind.isEmpty()) return "";
        if ("contact".equals(kind)) {
            return "Contact: " + ApiClient.s(a, "name") + ", "
                + ApiClient.s(a, "phone");
        }
        if ("poll".equals(kind)) {
            return "Poll: " + ApiClient.s(a, "name")
                + ". Tap to open the poll and vote";
        }
        // Document-form files are recognised by their ACTUAL
        // type (owner order 2026-12-22 night): a video sent
        // as Document is announced as a video with its file
        // name, an APK as an app package, a text file as
        // text, and so on - never generic "Document" for
        // everything.
        ShareOpen.Kind actual = actualKind(message);
        String kindWord = "image".equals(kind) ? "Photo"
            : "video".equals(kind) ? "Video"
            : "audio".equals(kind) ? "Audio file"
            : actual == ShareOpen.Kind.VIDEO ? "Video"
            : actual == ShareOpen.Kind.AUDIO ? "Audio file"
            : actual == ShareOpen.Kind.IMAGE ? "Photo"
            : actual == ShareOpen.Kind.PACKAGE
                ? "App package"
            : actual == ShareOpen.Kind.ARCHIVE ? "Archive"
            : actual == ShareOpen.Kind.TEXT ? "Text file"
            : actual == ShareOpen.Kind.DOCUMENT ? "Document"
            : "File";
        long size = a.optLong("sizeBytes", 0);
        String sizeText = size >= 1024 * 1024
            ? String.format(java.util.Locale.ENGLISH, "%.1f MB",
                size / (1024.0 * 1024.0))
            : Math.max(1, size / 1024) + " KB";
        // Owner naming rule (2026-12-22 night): media sent
        // through its category (Gallery/Audio) shows type
        // and size only, never the phone filename; the
        // sender's description is the caption after it.
        // Filename shows only for Document-sent files.
        boolean categoryMedia = "image".equals(kind)
            || "video".equals(kind) || "audio".equals(kind);
        if (categoryMedia) {
            return kindWord + ", " + sizeText
                + (ApiClient.b(a, "expired")
                    ? ". This file has expired" : "");
        }
        return kindWord + ": " + ApiClient.s(a, "name") + ", "
            + sizeText
            + (ApiClient.b(a, "expired")
                ? ". This file has expired"
                : actual == ShareOpen.Kind.PACKAGE
                    ? ". Warning: an app file can harm your "
                        + "phone. Tap only if you trust the "
                        + "sender; nothing installs by itself"
                    : ". Tap to download");
    }

    /**
     * "image" / "video" / "audio" only when sent through its
     * category. A video sent as Document stays a document
     * (filename shown), so it is not category media here.
     */
    public static String mediaKind(JSONObject message) {
        JSONObject a = ApiClient.obj(message, "attachment");
        String kind = ApiClient.s(a, "kind");
        if ("image".equals(kind) || "video".equals(kind)
                || "audio".equals(kind)) return kind;
        return "";
    }

    /**
     * The file's actual type, whatever form it was sent in.
     * Category media keep their category; a Document-form
     * file is recognised from its name and stored type, so
     * it gets the right open action (owner order
     * 2026-12-22 night).
     */
    public static ShareOpen.Kind actualKind(JSONObject message) {
        JSONObject a = ApiClient.obj(message, "attachment");
        String kind = ApiClient.s(a, "kind");
        if ("image".equals(kind)) return ShareOpen.Kind.IMAGE;
        if ("video".equals(kind)) return ShareOpen.Kind.VIDEO;
        if ("audio".equals(kind)) return ShareOpen.Kind.AUDIO;
        if ("app".equals(kind)) return ShareOpen.Kind.PACKAGE;
        return ShareOpen.kindOf(ApiClient.s(a, "name"),
            ApiClient.s(a, "mime"));
    }

    /** True when this message gets an open/play button under
     *  it: every file attachment except contact/poll/expired. */
    public static boolean hasOpenButton(JSONObject message) {
        JSONObject a = ApiClient.obj(message, "attachment");
        String kind = ApiClient.s(a, "kind");
        return !kind.isEmpty() && !"contact".equals(kind)
            && !"poll".equals(kind)
            && !ApiClient.b(a, "expired");
    }

    /**
     * Open/play button under a chat message (owner orders
     * 2026-12-22 night), like Play under a voice message:
     * image/video open directly in BCW Player; attached
     * audio plays in place like a voice message, and
     * holding its Play button shows the position slider
     * first, with Open in Player as the next swipe;
     * Document-form files are recognised by actual type -
     * media to the Player, text/document to a choice of
     * BCW document tools, packages to the Package
     * Installer, archives to unzip. Filename is shown in
     * the message line for Document-form files only.
     * Returns true when controls were added.
     */
    // ---- auto download settings (owner order 2026-12-22
    // night): separate On/Off per type in Settings > Auto
    // download. Document-form media follow their recognised
    // type; text/document/package/archive follow Document.
    // Voice notes always auto-download, no option.
    private static String autoKey(ShareOpen.Kind kind) {
        return kind == ShareOpen.Kind.IMAGE ? "image"
            : kind == ShareOpen.Kind.VIDEO ? "video"
            : kind == ShareOpen.Kind.AUDIO ? "audio"
            : "document";
    }

    public static boolean autoDownloadOn(MainActivity act,
            ShareOpen.Kind kind) {
        return autoDownloadOn(act, kind, "");
    }

    /** Separate Personal/Public choices (owner order
     *  2026-12-24): files show a Download button and do NOT
     *  auto-download until the member turns that type On in
     *  Settings (rows appear only while attach is On). */
    public static boolean autoDownloadOn(MainActivity act,
            ShareOpen.Kind kind, String path) {
        String section = path != null
                && path.contains("/personal/")
            ? "personal_" : "public_";
        String pref = "bcw_autodl_" + section + autoKey(kind);
        return ApiClient.prefs(act).contains(pref)
            && ApiClient.prefBool(act, pref);
    }

    /** Settings screen (shared AppSettings). */
    public static Ui.Screen settingsScreen(
            final MainActivity act) {
        return AppSettings.screen(act);
    }

    /** Auto download On/Off rows for Settings: Public and
     *  Personal separately, each shown only while its files
     *  feature is On for this member (hidden while Coming
     *  soon/Off for ordinary members). Admin reports always
     *  auto-download; there is no setting for them. */
    public static void addAutoDownloadRows(
            final MainActivity act, final Ui.Screen screen) {
        String[][] sections = {
            {"public_", "Public chat files",
                FeatureStates.CHAT_FILES_PUBLIC},
            {"personal_", "Personal messages files",
                FeatureStates.CHAT_FILES_PERSONAL},
        };
        for (String[] section : sections) {
            if (!FeatureStates.isOn(act, section[2])) continue;
            screen.subheading(section[1]);
            addAutoRows(act, screen, section[0]);
        }
    }

    private static void addAutoRows(
            final MainActivity act, final Ui.Screen screen,
            final String section) {
        String[][] rows = {
            {"image", "Images auto download"},
            {"video", "Videos auto download"},
            {"audio", "Audio auto download"},
            {"document", "Documents auto download"},
        };
        for (final String[] row : rows) {
            final String pref = "bcw_autodl_" + section + row[0];
            final Button[] btn = new Button[1];
            btn[0] = screen.button("", new Ui.Action() {
                public void run() {
                    boolean on = autoPrefOn(act, pref, row[0]);
                    ApiClient.prefs(act).edit()
                        .putBoolean(pref, !on).apply();
                    paintAutoButton(act, btn[0], row[1], pref);
                    screen.announce(row[1] + " "
                        + (!on ? "on." : "off."));
                }
            });
            paintAutoButton(act, btn[0], row[1], pref);
        }
    }

    private static boolean autoPrefOn(MainActivity act,
            String pref, String key) {
        return ApiClient.prefs(act).contains(pref)
            && ApiClient.prefBool(act, pref);
    }

    private static void paintAutoButton(MainActivity act,
            Button btn, String label, String pref) {
        String key = pref.substring(pref.lastIndexOf('_') + 1);
        boolean on = autoPrefOn(act, pref, key);
        String text = label + ", " + (on ? "On" : "Off");
        btn.setText(text);
        btn.setContentDescription(text + ". Tap to turn "
            + (on ? "off." : "on."));
    }

    // ---- downloaded attachment cache (internal; voice
    // notes keep their own cache) ----
    private static final java.util.Set<String> downloading =
        new java.util.HashSet<String>();
    private static final java.util.Set<String> downloadFailed =
        new java.util.HashSet<String>();

    private static File cacheTarget(MainActivity act,
            String path, String name) {
        File dir = new File(act.getFilesDir(), "attach-cache");
        if (!dir.exists()) dir.mkdirs();
        String ext = ShareOpen.extensionOf(name);
        return new File(dir,
            Integer.toHexString((path + "|" + name).hashCode())
            + (ext.isEmpty() ? ".file" : "." + ext));
    }

    private static File cachedFile(MainActivity act,
            String path, String name) {
        File f = cacheTarget(act, path, name);
        if (f.exists() && f.length() > 0) return f;
        // Earlier attached-audio cache location.
        File old = new File(new File(act.getFilesDir(),
            "attach-audio-cache"), f.getName());
        if (old.exists() && old.length() > 0) return old;
        return null;
    }

    private interface CacheCallback {
        void onOk(File file);
        void onError(String message);
    }

    private static void downloadToCache(final MainActivity act,
            final String path, final String name, long size,
            ApiClient.ProgressCallback progress,
            final CacheCallback cb) {
        File cached = cachedFile(act, path, name);
        if (cached != null) { cb.onOk(cached); return; }
        ApiClient.getBytes(act, path, size, progress,
                new ApiClient.BytesCallback() {
            public void onOk(final byte[] bytes) {
                new Thread(new Runnable() {
                    public void run() {
                        try {
                            File f = cacheTarget(act, path, name);
                            FileOutputStream os =
                                new FileOutputStream(f);
                            os.write(bytes);
                            os.close();
                            downloadFailed.remove(path);
                            act.runOnUiThread(new Runnable() {
                                public void run() { cb.onOk(f); }
                            });
                        } catch (Exception e) {
                            act.runOnUiThread(new Runnable() {
                                public void run() {
                                    cb.onError("The file could "
                                        + "not be saved. Please "
                                        + "try again.");
                                }
                            });
                        }
                    }
                }, "bcw-attach-cache").start();
            }
            public void onError(ApiClient.ApiException e) {
                downloadFailed.add(path);
                cb.onError(e.getMessage());
            }
        });
    }

    /** Silent background download when auto download is On. */
    private static void maybeAutoDownload(
            final MainActivity act, final String path,
            final String name, long size) {
        if (cachedFile(act, path, name) != null
                || downloading.contains(path)
                || downloadFailed.contains(path)) return;
        downloading.add(path);
        downloadToCache(act, path, name, size, null,
            new CacheCallback() {
                public void onOk(File file) {
                    downloading.remove(path);
                }
                public void onError(String message) {
                    downloading.remove(path);
                }
            });
    }

    public static boolean addOpenButton(final MainActivity act,
            final Ui.Screen screen,
            final android.widget.LinearLayout block,
            final JSONObject message, final String path) {
        if (!hasOpenButton(message)) return false;
        JSONObject a = ApiClient.obj(message, "attachment");
        final String name = ApiClient.s(a, "name");
        final String mime = ApiClient.s(a, "mime");
        final long size = a.optLong("sizeBytes", 0);
        final ShareOpen.Kind actual = actualKind(message);
        // Admin reports and Message Admin team files always
        // auto-download, no setting (owner order 2026-12-24).
        // Voice notes likewise always auto-download.
        if (path.contains("/admin/reports/")
                || path.contains("/admin/chat/threads/")
                || path.contains("/chat/admin-thread/")
                || autoDownloadOn(act, actual, path)) {
            maybeAutoDownload(act, path, name, size);
            addOpenControls(act, screen, block, message, path);
            return true;
        }
        if (cachedFile(act, path, name) != null) {
            addOpenControls(act, screen, block, message, path);
            return true;
        }
        // Auto download Off for this type: Download button
        // where Play/Open would be (owner order). Tapping
        // announces downloading; the next swipe is the live
        // percent progress, refreshing in place; when done
        // the correct open/play button appears here.
        String typeWord = actual == ShareOpen.Kind.IMAGE
                ? "image"
            : actual == ShareOpen.Kind.VIDEO ? "video"
            : actual == ShareOpen.Kind.AUDIO ? "audio"
            : "file";
        final Button[] dlBtn = new Button[1];
        final Ui.ProgressLine[] progress =
            new Ui.ProgressLine[1];
        dlBtn[0] = screen.buttonIn(block,
            "Download " + typeWord, 0, new Ui.Action() {
            public void run() {
                dlBtn[0].setEnabled(false);
                dlBtn[0].setText("Downloading " + typeWord);
                screen.announce("Downloading " + typeWord
                    + ". Swipe next for progress.");
                if (progress[0] == null) {
                    progress[0] = new Ui.ProgressLine(act,
                        "Downloading " + typeWord);
                    int at = block.indexOfChild(dlBtn[0]);
                    block.addView(progress[0].box,
                        at + 1, Ui.matchWrapParams(act, 4));
                }
                progress[0].setVisible(true);
                progress[0].setPercent(0);
                downloadToCache(act, path, name, size,
                    new ApiClient.ProgressCallback() {
                        public void onProgress(int percent) {
                            if (progress[0] != null) {
                                progress[0].setPercent(percent);
                            }
                        }
                    }, new CacheCallback() {
                        public void onOk(File file) {
                            int at = block.indexOfChild(
                                dlBtn[0]);
                            block.removeView(dlBtn[0]);
                            if (progress[0] != null) {
                                block.removeView(
                                    progress[0].box);
                            }
                            // New controls go where Download
                            // was: build them in a holder,
                            // then move into place.
                            android.widget.LinearLayout holder =
                                new android.widget.LinearLayout(
                                    act);
                            holder.setOrientation(
                                android.widget.LinearLayout
                                    .VERTICAL);
                            addOpenControls(act, screen,
                                holder, message, path);
                            java.util.List<View> views =
                                new java.util.ArrayList<View>();
                            for (int i = 0;
                                    i < holder.getChildCount();
                                    i++) {
                                views.add(holder.getChildAt(i));
                            }
                            holder.removeAllViews();
                            for (int i = 0;
                                    i < views.size(); i++) {
                                block.addView(views.get(i),
                                    at + i,
                                    Ui.matchWrapParams(act, 4));
                            }
                            screen.announce("Downloaded. "
                                + "The open button is here.");
                            if (!views.isEmpty()) {
                                Ui.focusForAccessibility(
                                    views.get(0), 300);
                            }
                        }
                        public void onError(String message) {
                            dlBtn[0].setEnabled(true);
                            dlBtn[0].setText("Download "
                                + typeWord + " again");
                            if (progress[0] != null) {
                                progress[0].setVisible(false);
                            }
                            screen.err(message);
                        }
                    });
            }
        });
        return true;
    }

    private static void addOpenControls(
            final MainActivity act, final Ui.Screen screen,
            android.widget.LinearLayout block,
            JSONObject message, final String path) {
        JSONObject a = ApiClient.obj(message, "attachment");
        final String name = ApiClient.s(a, "name");
        final String mime = ApiClient.s(a, "mime");
        ShareOpen.Kind actual = actualKind(message);
        if (actual == ShareOpen.Kind.AUDIO) {
            addAudioButtons(act, screen, block, path, name,
                mime);
            return;
        }
        String label =
            actual == ShareOpen.Kind.IMAGE ? "Open image"
            : actual == ShareOpen.Kind.VIDEO ? "Play video"
            : actual == ShareOpen.Kind.PACKAGE
                ? "Open in Package Installer"
            : actual == ShareOpen.Kind.ARCHIVE
                ? "Unzip archive"
            : actual == ShareOpen.Kind.TEXT
                ? "Open text file, choose BCW tool"
            : actual == ShareOpen.Kind.DOCUMENT
                ? "Open document, choose BCW tool"
            : "Download file";
        screen.buttonIn(block, label, 0, new Ui.Action() {
            public void run() {
                downloadAndOpen(act, screen, path, name, mime);
            }
        });
    }

    // ---- attached audio: plays in place like a voice
    // message (pause resumes, hold Play for the slider),
    // with Open in Player after the slider (owner order
    // 2026-12-22 night). One inline player at a time;
    // starting a voice message stops this and the other
    // way round.
    private static android.media.MediaPlayer inlinePlayer;
    private static Button inlineButton;
    private static TextView inlineProgress;
    private static SeekBar inlineSeek;
    private static String inlinePath;
    private static boolean inlinePaused;
    private static long inlineDurationMs;
    private static final java.util.Map<String, Long>
        inlinePositions = new java.util.HashMap<String, Long>();
    private static final java.util.Map<String, Long>
        inlineDurations = new java.util.HashMap<String, Long>();
    private static final Handler inlineHandler =
        new Handler(Looper.getMainLooper());
    private static Runnable inlineTick;

    public static void stopInlineAudio() {
        stopInlineAudio(false);
    }

    private static void stopInlineAudio(boolean finished) {
        if (inlineTick != null) {
            inlineHandler.removeCallbacks(inlineTick);
            inlineTick = null;
        }
        if (inlinePlayer != null) {
            if (inlinePath != null) {
                if (finished) {
                    inlinePositions.remove(inlinePath);
                } else {
                    try {
                        inlinePositions.put(inlinePath,
                            (long) inlinePlayer
                                .getCurrentPosition());
                    } catch (Exception ignored) {}
                }
            }
            try { inlinePlayer.stop(); }
            catch (Exception ignored) {}
            try { inlinePlayer.release(); }
            catch (Exception ignored) {}
            inlinePlayer = null;
        }
        if (inlineButton != null) {
            inlineButton.setText("Play audio");
            inlineButton.setContentDescription(
                "Play audio. Hold for position slider and "
                + "Open in Player.");
        }
        if (inlineProgress != null && finished
                && inlineDurationMs > 0) {
            setInlineProgress(inlineProgress,
                inlineDurationMs, inlineDurationMs);
        }
        inlineButton = null;
        inlineProgress = null;
        inlineSeek = null;
        inlinePath = null;
        inlinePaused = false;
        inlineDurationMs = 0;
    }

    private static void setInlineProgress(TextView view,
            long elapsedMs, long totalMs) {
        String text = totalMs > 0
            ? VoiceNote.clockText(elapsedMs) + " / "
                + VoiceNote.clockText(totalMs) + ", "
                + Math.round(elapsedMs * 100.0 / totalMs)
                + " percent"
            : "Audio position "
                + VoiceNote.clockText(elapsedMs);
        if (text.equals(view.getText().toString())) return;
        view.setText(text);
        view.setContentDescription(text);
    }

    private static File inlineCacheFile(MainActivity act,
            String path, String name) {
        File cached = cachedFile(act, path, name);
        return cached != null ? cached
            : cacheTarget(act, path, name);
    }

    private static long probeDuration(File file) {
        android.media.MediaMetadataRetriever r =
            new android.media.MediaMetadataRetriever();
        try {
            r.setDataSource(file.getAbsolutePath());
            String d = r.extractMetadata(
                android.media.MediaMetadataRetriever
                    .METADATA_KEY_DURATION);
            return d == null ? 0 : Long.parseLong(d);
        } catch (Exception e) {
            return 0;
        } finally {
            try { r.release(); } catch (Exception ignored) {}
        }
    }

    private static void addAudioButtons(
            final MainActivity act, final Ui.Screen screen,
            android.widget.LinearLayout block,
            final String path, final String name,
            final String mime) {
        final Button[] playBtn = new Button[1];
        final TextView progress = Ui.lineText(act, "");
        long savedPos = inlinePositions.containsKey(path)
            ? inlinePositions.get(path) : 0;
        long knownDur = inlineDurations.containsKey(path)
            ? inlineDurations.get(path) : 0;
        if (knownDur <= 0) {
            File cached = inlineCacheFile(act, path, name);
            if (cached.exists() && cached.length() > 0) {
                knownDur = probeDuration(cached);
                if (knownDur > 0) {
                    inlineDurations.put(path, knownDur);
                }
            }
        }
        final long durationMs = knownDur;
        setInlineProgress(progress, savedPos, durationMs);
        final SeekBar seek = new SeekBar(act);
        seek.setMax(1000);
        seek.setProgress(durationMs > 0
            ? (int) (savedPos * 1000 / durationMs) : 0);
        seek.setContentDescription(
            "Audio position slider. Swipe up or down to "
            + "move forward or back. Swipe next for "
            + "Open in Player.");
        seek.setVisibility(View.GONE);
        seek.setOnSeekBarChangeListener(
            new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar bar,
                    int value, boolean fromUser) {
                if (!fromUser) return;
                long total = inlineDurationMs > 0
                        && path.equals(inlinePath)
                    ? inlineDurationMs : durationMs;
                if (total <= 0) return;
                long target = total * value / 1000;
                inlinePositions.put(path, target);
                setInlineProgress(progress, target, total);
                if (inlinePlayer != null
                        && path.equals(inlinePath)) {
                    try { inlinePlayer.seekTo((int) target); }
                    catch (Exception ignored) {}
                }
            }
            public void onStartTrackingTouch(SeekBar bar) {}
            public void onStopTrackingTouch(SeekBar bar) {
                screen.announce(progress.getText().toString());
            }
        });
        final Button[] openBtn = new Button[1];
        final Runnable showSeek = new Runnable() {
            public void run() {
                seek.setVisibility(View.VISIBLE);
                if (openBtn[0] != null) {
                    openBtn[0].setVisibility(View.VISIBLE);
                }
                long total = inlineDurationMs > 0
                        && path.equals(inlinePath)
                    ? inlineDurationMs : durationMs;
                long pos = inlinePositions.containsKey(path)
                    ? inlinePositions.get(path) : 0;
                if (inlinePlayer != null
                        && path.equals(inlinePath)) {
                    try {
                        pos = inlinePlayer.getCurrentPosition();
                    } catch (Exception ignored) {}
                }
                if (total > 0) {
                    seek.setProgress(
                        (int) (pos * 1000 / total));
                    setInlineProgress(progress, pos, total);
                }
                screen.announce("Audio slider. "
                    + progress.getText().toString()
                    + ". Swipe next for Open in Player.");
                Ui.focusForAccessibility(seek, 300);
            }
        };
        playBtn[0] = screen.buttonIn(block, "Play audio", 0,
                new Ui.Action() {
            public void run() {
                if (inlineButton == playBtn[0]
                        && inlinePlayer != null
                        && !inlinePaused) {
                    try {
                        inlinePlayer.pause();
                        inlinePositions.put(path, (long)
                            inlinePlayer.getCurrentPosition());
                    } catch (Exception ignored) {}
                    inlinePaused = true;
                    if (inlineTick != null) {
                        inlineHandler
                            .removeCallbacks(inlineTick);
                        inlineTick = null;
                    }
                    playBtn[0].setText("Play audio");
                    playBtn[0].setContentDescription(
                        "Play audio. Hold for position "
                        + "slider and Open in Player.");
                    return;
                }
                if (inlineButton == playBtn[0]
                        && inlinePlayer != null
                        && inlinePaused) {
                    try { inlinePlayer.start(); }
                    catch (Exception ignored) {}
                    inlinePaused = false;
                    playBtn[0].setText("Pause audio");
                    playBtn[0].setContentDescription(
                        "Pause audio");
                    startInlineTick(inlinePlayer, progress,
                        seek, inlineDurationMs);
                    
                    return;
                }
                VoiceNote.stopPlaying();
                stopInlineAudio();
                File cached = inlineCacheFile(act, path, name);
                if (cached.exists() && cached.length() > 0) {
                    startInline(act, screen, playBtn[0],
                        progress, seek, path, cached);
                    return;
                }
                playBtn[0].setText("Loading");
                playBtn[0].setContentDescription(
                    "Loading audio");
                screen.announce("Downloading audio.");
                ApiClient.getBytes(act, path,
                        new ApiClient.BytesCallback() {
                    public void onOk(final byte[] bytes) {
                        new Thread(new Runnable() {
                            public void run() {
                                try {
                                    File f = inlineCacheFile(
                                        act, path, name);
                                    FileOutputStream os =
                                        new FileOutputStream(f);
                                    os.write(bytes);
                                    os.close();
                                } catch (Exception ignored) {}
                                act.runOnUiThread(
                                        new Runnable() {
                                    public void run() {
                                        File f =
                                            inlineCacheFile(
                                                act, path,
                                                name);
                                        if (f.exists()
                                                && f.length()
                                                    > 0) {
                                            startInline(act,
                                                screen,
                                                playBtn[0],
                                                progress,
                                                seek, path, f);
                                        } else {
                                            playBtn[0].setText(
                                                "Play audio");
                                            screen.err("Audio "
                                                + "could not "
                                                + "play. Please "
                                                + "try again.");
                                        }
                                    }
                                });
                            }
                        }, "bcw-attach-audio").start();
                    }
                    public void onError(
                            ApiClient.ApiException e) {
                        playBtn[0].setText("Play audio");
                        screen.err(e.getMessage());
                    }
                });
            }
        });
        playBtn[0].setContentDescription(
            "Play audio. Hold for position slider and "
            + "Open in Player.");
        View.OnLongClickListener hold =
            new View.OnLongClickListener() {
            public boolean onLongClick(View v) {
                showSeek.run();
                return true;
            }
        };
        playBtn[0].setOnLongClickListener(hold);
        progress.setOnLongClickListener(hold);
        block.addView(progress, Ui.matchWrapParams(act, 4));
        block.addView(seek, Ui.matchWrapParams(act, 4));
        // Next swipe after the slider (owner order): opens
        // this audio in BCW Player, like a video.
        openBtn[0] = screen.buttonIn(block,
            ApiClient.isAdmin() ? "Open in small player"
                : "Open in Player",
            0, new Ui.Action() {
            public void run() {
                stopInlineAudio();
                downloadAndOpen(act, screen, path, name,
                    mime);
            }
        });
        openBtn[0].setVisibility(View.GONE);
    }

    private static void startInlineTick(
            final android.media.MediaPlayer player,
            final TextView progress, final SeekBar seek,
            final long totalMs) {
        if (inlineTick != null) {
            inlineHandler.removeCallbacks(inlineTick);
        }
        inlineTick = new Runnable() {
            public void run() {
                if (inlinePlayer != player || inlinePaused) {
                    return;
                }
                try {
                    long pos = player.getCurrentPosition();
                    setInlineProgress(progress, pos, totalMs);
                    if (seek != null
                            && seek.getVisibility()
                                == View.VISIBLE
                            && totalMs > 0) {
                        seek.setProgress(
                            (int) (pos * 1000 / totalMs));
                    }
                } catch (Exception ignored) {}
                inlineHandler.postDelayed(this, 250);
            }
        };
        inlineHandler.postDelayed(inlineTick, 250);
    }

    private static void startInline(final MainActivity act,
            final Ui.Screen screen, final Button playBtn,
            final TextView progress, final SeekBar seek,
            final String path, File file) {
        try {
            final android.media.MediaPlayer player =
                new android.media.MediaPlayer();
            player.setDataSource(file.getAbsolutePath());
            player.setOnCompletionListener(
                new android.media.MediaPlayer
                        .OnCompletionListener() {
                    public void onCompletion(
                            android.media.MediaPlayer mp) {
                        if (inlinePlayer == player) {
                            stopInlineAudio(true);
                        }
                        screen.announce("Audio finished.");
                    }
                });
            player.prepare();
            long total = player.getDuration();
            if (total > 0) inlineDurations.put(path, total);
            long resumeAt = inlinePositions.containsKey(path)
                ? inlinePositions.get(path) : 0;
            if (resumeAt > 0 && total > 0
                    && resumeAt < total) {
                try { player.seekTo((int) resumeAt); }
                catch (Exception ignored) { resumeAt = 0; }
            } else {
                resumeAt = 0;
            }
            player.start();
            inlinePlayer = player;
            inlineButton = playBtn;
            inlineProgress = progress;
            inlineSeek = seek;
            inlinePath = path;
            inlinePaused = false;
            inlineDurationMs = total;
            playBtn.setText("Pause audio");
            playBtn.setContentDescription("Pause audio");
            setInlineProgress(progress, resumeAt, total);
            
            startInlineTick(player, progress, seek, total);
        } catch (Exception e) {
            stopInlineAudio();
            playBtn.setText("Play audio");
            screen.err("Audio could not play here. Hold "
                + "Play audio and choose Open in Player.");
        }
    }

    public static boolean hasAttachment(JSONObject message) {
        return !ApiClient.s(
            ApiClient.obj(message, "attachment"), "kind").isEmpty();
    }

    /**
     * The Attach button. sendPath is this chat's attach endpoint;
     * caption comes from the edit box. Options are the same in
     * every chat: Gallery, Audio, Document, Contact.
     */
    public static Button button(final MainActivity act,
            final Ui.Screen screen, final String sendPath,
            final String featureKey,
            final CaptionSource caption,
            final SentListener sent) {
        Button btn = Ui.barButton(act, "Attach", new Ui.Action() {
            public void run() {
                if (!allowed(act, featureKey)) {
                    screen.info("Sending files here is coming "
                        + "soon. It is not open yet. "
                        + "\u0641\u0627\u0626\u0644\u06cc\u06ba "
                        + "\u0628\u06be\u06cc\u062c\u0646\u06d2 "
                        + "\u06a9\u06cc \u0633\u06c1\u0648\u0644\u062a "
                        + "\u062c\u0644\u062f \u0622 \u0631\u06c1\u06cc "
                        + "\u06c1\u06d2\u060c \u0627\u0628\u06be\u06cc "
                        + "\u06a9\u06be\u0644\u06cc \u0646\u06c1\u06cc\u06ba "
                        + "\u06c1\u06d2\u06d4");
                    return;
                }
                String[] labels = {
                    "Gallery, photos and videos", "Audio",
                    "Document, any file", "Contact",
                };
                Ui.Action[] actions = {
                    pickAction(act, screen, sendPath, caption, sent,
                        "gallery",
                        new String[]{"image/*", "video/*"}),
                    pickAction(act, screen, sendPath, caption, sent,
                        "audio", new String[]{"audio/*"}),
                    // Document = ANY file type, sent as a
                    // document/file (owner order 2026-12-22):
                    // no MIME whitelist in the picker.
                    pickAction(act, screen, sendPath, caption, sent,
                        "document", new String[]{"*/*"}),
                    new Ui.Action() {
                        public void run() {
                            pickContact(act, screen, sendPath,
                                caption, sent);
                        }
                    },
                };
                ChatOptions.show(act, "Attach", labels, actions);
            }
        });
        btn.setContentDescription("Attach. To add a caption, "
            + "write it in the message box first, then tap "
            + "Attach and choose the file. The caption is "
            + "shown with the file.");
        return btn;
    }

    private static Ui.Action pickAction(final MainActivity act,
            final Ui.Screen screen, final String sendPath,
            final CaptionSource caption, final SentListener sent,
            final String attachKind, final String[] mimeTypes) {
        return new Ui.Action() {
            public void run() {
                act.pickFile(mimeTypes,
                    new MainActivity.UriCallback() {
                        public void run(Uri uri) {
                            if (uri != null) {
                                upload(act, screen, sendPath,
                                    caption, sent, attachKind, uri);
                            }
                        }
                    });
            }
        };
    }

    private static void upload(final MainActivity act,
            final Ui.Screen screen, final String sendPath,
            final CaptionSource caption, final SentListener sent,
            final String attachKind, final Uri uri) {
        // Proven bug (2026-12-22): the caption was read inside
        // the background upload thread, touching the compose
        // EditText off the UI thread ("Only the original thread
        // that created a view hierarchy can touch its views"),
        // so Gallery/Audio/Document failed in every chat. Read
        // and clear the caption HERE, on the UI thread, before
        // any background work starts.
        if (Looper.myLooper() != Looper.getMainLooper()) {
            new Handler(Looper.getMainLooper()).post(new Runnable() {
                public void run() {
                    upload(act, screen, sendPath, caption, sent,
                        attachKind, uri);
                }
            });
            return;
        }
        final String capText = caption == null ? ""
            : caption.caption();
        screen.info("Sending file. Please wait.");
        new Thread(new Runnable() {
            public void run() {
                try {
                    String name = displayName(act, uri);
                    byte[] bytes = readCapped(act, uri);
                    Map<String, String> headers =
                        new HashMap<String, String>();
                    headers.put("X-BCW-File-Name",
                        URLEncoder.encode(name, "UTF-8")
                            .replace("+", "%20"));
                    // Which Attach option was used, so Document
                    // stays a document/file even for a video,
                    // audio or APK file, while Gallery/Audio
                    // keep their own presentation.
                    headers.put("X-BCW-Attach-Kind", attachKind);
                    if ("document".equals(attachKind)) {
                        headers.put("X-BCW-As-Document", "1");
                    }
                    if (capText != null
                            && !capText.trim().isEmpty()) {
                        headers.put("X-BCW-Caption",
                            URLEncoder.encode(capText.trim(),
                                "UTF-8").replace("+", "%20"));
                    }
                    ApiClient.postBytes(act, sendPath, bytes,
                        "application/octet-stream", headers,
                        new ApiClient.Callback() {
                            public void onOk(JSONObject data) {
                                // No persistent Sent line above
                                // the edit box (owner order
                                // 2026-12-22); announce only.
                                SentSound.playSentThenAnnounce(act, screen, "File sent.");
                                if (sent != null) {
                                    sent.onSent(ApiClient.obj(
                                        data, "message"));
                                }
                            }
                            public void onError(
                                    ApiClient.ApiException e) {
                                if (ApiClient.isPending(e)) {
                                    screen.announce("No internet. "
                                        + "Your file is saved and "
                                        + "will send by itself when "
                                        + "internet returns.");
                                } else {
                                    screen.err("File not sent. "
                                        + e.getMessage());
                                }
                            }
                        });
                } catch (final Exception e) {
                    act.runOnUiThread(new Runnable() {
                        public void run() {
                            screen.err(e.getMessage() == null
                                ? "The file could not be read."
                                : e.getMessage());
                        }
                    });
                }
            }
        }, "bcw-attach-upload").start();
    }

    /** Send already-chosen files (Share sheet / File Manager)
     *  to a chat as documents, keeping phone file names. */
    public static void sendFiles(final MainActivity act,
            final Ui.Screen screen, final String sendPath,
            final java.util.List<Uri> uris) {
        if (uris == null || uris.isEmpty()) return;
        for (Uri uri : uris) {
            upload(act, screen, sendPath, null, null,
                "document", uri);
        }
    }

    private static byte[] readCapped(MainActivity act, Uri uri)
            throws Exception {
        InputStream in = act.getContentResolver()
            .openInputStream(uri);
        if (in == null) {
            throw new Exception("The chosen file could not be "
                + "opened. Please choose it again.");
        }
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[65536];
            long total = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > MAX_READ_BYTES) {
                    throw new Exception("This file is too large "
                        + "to send here. Members can send files "
                        + "up to 10 MB.");
                }
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } finally {
            in.close();
        }
    }

    static String displayName(MainActivity act, Uri uri) {
        try {
            Cursor cursor = act.getContentResolver()
                .query(uri, null, null, null, null);
            if (cursor != null) {
                try {
                    int idx = cursor.getColumnIndex(
                        OpenableColumns.DISPLAY_NAME);
                    if (idx >= 0 && cursor.moveToFirst()) {
                        String name = cursor.getString(idx);
                        if (name != null && !name.isEmpty()) {
                            return name;
                        }
                    }
                } finally {
                    cursor.close();
                }
            }
        } catch (Exception ignored) {}
        String last = uri.getLastPathSegment();
        return last == null || last.isEmpty() ? "file" : last;
    }

    /** Android's own picker: only the chosen contact is read. */
    private static void pickContact(final MainActivity act,
            final Ui.Screen screen, final String sendPath,
            final CaptionSource caption,
            final SentListener sent) {
        act.pickContact(new MainActivity.UriCallback() {
            public void run(Uri uri) {
                if (uri == null) return;
                String name = "";
                String phone = "";
                try {
                    Cursor cursor = act.getContentResolver().query(
                        uri, null, null, null, null);
                    if (cursor != null) {
                        try {
                            if (cursor.moveToFirst()) {
                                int ni = cursor.getColumnIndex(
                                    android.provider.ContactsContract
                                        .CommonDataKinds.Phone
                                        .DISPLAY_NAME);
                                int pi = cursor.getColumnIndex(
                                    android.provider.ContactsContract
                                        .CommonDataKinds.Phone.NUMBER);
                                if (ni >= 0) name = cursor.getString(ni);
                                if (pi >= 0) phone = cursor.getString(pi);
                            }
                        } finally {
                            cursor.close();
                        }
                    }
                } catch (Exception ignored) {}
                if (name == null) name = "";
                if (phone == null) phone = "";
                if (name.trim().isEmpty()
                        || phone.trim().isEmpty()) {
                    screen.err("That contact has no name or "
                        + "phone number. Please choose another "
                        + "contact.");
                    return;
                }
                screen.info("Sending contact. Please wait.");
                String cap = caption == null ? "" : caption.caption();
                ApiClient.post(act, sendPath,
                    ApiClient.body("contactName", name.trim(),
                        "contactPhone", phone.trim(),
                        "caption", cap == null ? "" : cap.trim()),
                    new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            SentSound.playSentThenAnnounce(act, screen, "Contact sent.");
                            if (sent != null) {
                                sent.onSent(ApiClient.obj(data,
                                    "message"));
                            }
                        }
                        public void onError(
                                ApiClient.ApiException e) {
                            if (ApiClient.isPending(e)) {
                                screen.announce("No internet. "
                                    + "Your contact is saved and "
                                    + "will send by itself when "
                                    + "internet returns.");
                            } else {
                                screen.err("Contact not sent. "
                                    + e.getMessage());
                            }
                        }
                    });
            }
        });
    }

    /** Options when a contact message is tapped. */
    public static void contactOptions(final MainActivity act,
            final Ui.Screen screen, JSONObject message) {
        JSONObject a = ApiClient.obj(message, "attachment");
        final String name = ApiClient.s(a, "name");
        final String phone = ApiClient.s(a, "phone");
        ChatOptions.show(act, "Contact: " + name,
            new String[]{
                "Call " + name, "Copy phone number",
                "Save contact",
            },
            new Ui.Action[]{
                new Ui.Action() {
                    public void run() {
                        try {
                            act.startActivity(new Intent(
                                Intent.ACTION_DIAL,
                                Uri.parse("tel:" + phone)));
                        } catch (Exception e) {
                            screen.err("No phone app found.");
                        }
                    }
                },
                new Ui.Action() {
                    public void run() {
                        ChatOptions.copy(act, screen, phone);
                    }
                },
                new Ui.Action() {
                    public void run() {
                        try {
                            Intent intent = new Intent(
                                Intent.ACTION_INSERT,
                                android.provider.ContactsContract
                                    .Contacts.CONTENT_URI);
                            intent.putExtra(
                                android.provider.ContactsContract
                                    .Intents.Insert.NAME, name);
                            intent.putExtra(
                                android.provider.ContactsContract
                                    .Intents.Insert.PHONE, phone);
                            act.startActivity(intent);
                        } catch (Exception e) {
                            screen.err("No contacts app found.");
                        }
                    }
                },
            });
    }

    /** Download an attachment to Downloads, then open it. An
     *  app file (APK) first shows a clear warning and is never
     *  installed automatically. */
    public static void downloadAndOpen(final MainActivity act,
            final Ui.Screen screen, final String path,
            final String fileName, final String mime) {
        if (ShareOpen.kindOf(fileName, mime)
                == ShareOpen.Kind.PACKAGE) {
            ChatOptions.confirmDelete(act,
                "Warning: app file",
                fileName + " is an Android app file. An app "
                    + "file from another person can harm your "
                    + "phone or steal your information. BCW "
                    + "has not checked this file. Download it "
                    + "only if you fully trust the sender. "
                    + "Nothing will install by itself.",
                "I understand, download",
                new Ui.Action() {
                    public void run() {
                        downloadNow(act, screen, path,
                            fileName, mime);
                    }
                });
            return;
        }
        downloadNow(act, screen, path, fileName, mime);
    }

    private static void downloadNow(final MainActivity act,
            final Ui.Screen screen, final String path,
            final String fileName, final String mime) {
        File cached = cachedFile(act, path, fileName);
        if (cached != null) {
            openSaved(act, screen, Uri.fromFile(cached),
                fileName, mime);
            return;
        }
        screen.announce("Downloading. Please wait.");
        final Ui.ProgressLine progress =
            screen.progressLine("Downloading file");
        downloadToCache(act, path, fileName, 0,
            new ApiClient.ProgressCallback() {
                public void onProgress(int percent) {
                    progress.setPercent(percent);
                }
            }, new CacheCallback() {
                public void onOk(final File file) {
                    progress.setPercent(100);
                    // Also keep a copy in Downloads, as
                    // before, then open it.
                    new Thread(new Runnable() {
                        public void run() {
                            Uri uri = Uri.fromFile(file);
                            try {
                                byte[] bytes = java.nio.file.Files
                                    .readAllBytes(file.toPath());
                                uri = saveToDownloads(act,
                                    fileName, mime, bytes);
                            } catch (Exception ignored) {}
                            final Uri openUri = uri;
                            act.runOnUiThread(new Runnable() {
                                public void run() {
                                    progress.setVisible(false);
                                    openSaved(act, screen,
                                        openUri, fileName,
                                        mime);
                                }
                            });
                        }
                    }, "bcw-attach-save").start();
                }
                public void onError(String message) {
                    progress.setVisible(false);
                    screen.err(message);
                }
            });
    }

    private static void openSaved(MainActivity act,
            Ui.Screen screen, Uri uri, String fileName,
            String mime) {
        // Recognised by actual type, whatever form it was
        // sent in (owner order 2026-12-22 night): media to
        // BCW Player, document/text to a choice of the BCW
        // document tools that are On for this member
        // (Document Reader stays Off while it is Off),
        // packages to the Package Installer, archives to
        // unzip. Anything else, or a type whose BCW tool
        // is not open for this member, goes to the phone's
        // own chooser; the file is already in Downloads.
        ShareOpen.Kind kind = ShareOpen.kindOf(fileName, mime);
        switch (kind) {
            case AUDIO:
            case VIDEO:
            case IMAGE:
                MediaPlayer.open(act, uri, fileName);
                return;
            case PACKAGE:
                if (FeatureStates.isOn(act,
                        FeatureStates.PACKAGE_INSTALLER)) {
                    PackageInstaller.openDetail(act, uri,
                        fileName, null);
                    return;
                }
                break;
            case ARCHIVE:
                if (FeatureStates.isOn(act,
                        "tool:file-manager")) {
                    ArchiveTools.openUnzipScreen(act, uri,
                        fileName);
                    return;
                }
                break;
            case DOCUMENT:
            case TEXT:
                if (!ShareOpen.applicableActions(act, fileName,
                        mime, false).isEmpty()) {
                    ShareOpen.directOpen(act, uri, fileName,
                        mime);
                    return;
                }
                break;
            default:
                break;
        }
        String type = mime == null ? "" : mime.trim();
        if (type.isEmpty()
                || "application/octet-stream".equals(type)) {
            String ext = ShareOpen.extensionOf(fileName);
            String guessed = ext.isEmpty() ? null
                : MimeTypeMap.getSingleton()
                    .getMimeTypeFromExtension(ext);
            type = guessed == null ? "*/*" : guessed;
        }
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(uri, type);
            intent.addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION);
            act.startActivity(Intent.createChooser(intent,
                "Open file with"));
        } catch (Exception e) {
            screen.info("The file is saved in Downloads. "
                + "Open it from your Files app.");
        }
    }

    private static Uri saveToDownloads(MainActivity act,
            String fileName, String mime, byte[] bytes)
            throws Exception {
        String safe = fileName == null || fileName.isEmpty()
            ? "file" : fileName.replaceAll("[\\\\/]", "_");
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, safe);
            values.put(MediaStore.MediaColumns.MIME_TYPE,
                mime == null || mime.isEmpty()
                    ? "application/octet-stream" : mime);
            values.put(MediaStore.MediaColumns.RELATIVE_PATH,
                Environment.DIRECTORY_DOWNLOADS);
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri uri = act.getContentResolver().insert(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri == null) throw new Exception("no uri");
            try {
                OutputStream os = act.getContentResolver()
                    .openOutputStream(uri);
                if (os == null) throw new Exception("no stream");
                os.write(bytes);
                os.close();
                ContentValues done = new ContentValues();
                done.put(MediaStore.MediaColumns.IS_PENDING, 0);
                act.getContentResolver().update(uri, done, null,
                    null);
            } catch (Exception e) {
                try {
                    act.getContentResolver().delete(uri, null, null);
                } catch (Exception ignored) {}
                throw e;
            }
            return uri;
        }
        File dir = act.getExternalFilesDir(
            Environment.DIRECTORY_DOWNLOADS);
        if (dir == null) dir = new File(act.getFilesDir(),
            "downloads");
        if (!dir.exists()) dir.mkdirs();
        File dest = new File(dir, safe);
        int i = 1;
        while (dest.exists()) {
            int dot = safe.lastIndexOf('.');
            String renamed = dot > 0
                ? safe.substring(0, dot) + " (" + i + ")"
                    + safe.substring(dot)
                : safe + " (" + i + ")";
            dest = new File(dir, renamed);
            i++;
        }
        OutputStream os = new FileOutputStream(dest);
        os.write(bytes);
        os.close();
        return Uri.fromFile(dest);
    }
}
