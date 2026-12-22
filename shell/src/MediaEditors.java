package __PACKAGE__;

import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.media.MediaMuxer;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.VideoView;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * BCW Tools Pro native Audio Editor and Video Editor (phase 2,
 * replacing the WebView versions in frontend/js/tools/audio-editor.js
 * and video-editor.js). Labels match the web tools where the feature
 * is the same, so users hear the same words as before.
 *
 * Audio: pick a file, hear name/duration, trim by start/end seconds,
 * volume percent, playback speed percent, play the selected part,
 * export the trimmed part as WAV (decoded to PCM with
 * MediaExtractor + MediaCodec, volume applied) or, for AAC audio in
 * an M4A/MP4 file, as M4A by fast sample copy (MediaMuxer, no
 * re-encode, so volume/speed do not apply to that one).
 *
 * Video: pick a file, hear name/duration/size, preview, trim by
 * start/end seconds, play/pause/stop the selected part, keep a clip
 * list (saved in preferences), capture the current frame as a JPEG
 * picture, export the trimmed part as MP4 by fast sample copy
 * (MediaExtractor + MediaMuxer, no re-encode), and join clips that
 * come from the same video into one MP4 the same way. Joining clips
 * from different videos is NOT in this version and says so plainly.
 *
 * Honest limits, also stated on the screens: no multi-track mixing,
 * no effects or filters, speed is playback-only (exports keep the
 * original speed), and fast-copy trims may start at the nearest
 * keyframe before the trim start. Exports run on a background thread
 * with a status line and a Cancel export button; leaving the screen
 * stops playback and cancels a running export. Finished files go to
 * the Downloads folder (MediaStore on Android 10 and newer, no
 * permission needed; on older Android the public Downloads folder
 * when storage permission is allowed, otherwise this app's own
 * folder plus the Share last exported file button).
 */
public final class MediaEditors {
    private MediaEditors() {}

    private static final String TAG = "BCW-MEDIA";
    private static final String CLIPS_KEY = "bcw_video_clips";

    // ================= shared state =================

    private static class EditorState {
        Ui.Screen screen;
        volatile boolean cancelled;
        volatile boolean exporting;
        Uri lastShareUri;
        String lastName = "";
        String lastMime = "";
        Button shareBtn;
    }

    private static final class ExportException extends Exception {
        ExportException(String message) { super(message); }
    }

    private interface Progress { void onProgress(int percent); }

    /** Background export work: returns the finished temp file. */
    private interface ExportWork {
        File run(Progress progress) throws Exception;
    }

    private static int dp(MainActivity act, int value) {
        return Math.round(value
            * act.getResources().getDisplayMetrics().density);
    }

    /** Button inside a dynamic container, same style as Ui.Screen.button. */
    private static Button dynButton(final MainActivity act,
            LinearLayout parent, String label, final Ui.Action action) {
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

    private static LinearLayout container(Ui.Screen screen) {
        LinearLayout box = new LinearLayout(screen.act);
        box.setOrientation(LinearLayout.VERTICAL);
        screen.add(box, 6);
        return box;
    }

    // ================= pure helpers (unit-testable) =================

    /** "5" or "5.5" seconds, never "5.0". */
    static String fmtSec(double sec) {
        if (sec == Math.floor(sec) && Math.abs(sec) < 100000000.0) {
            return String.valueOf((long) sec);
        }
        String s = String.format(Locale.ENGLISH, "%.1f", sec);
        if (s.endsWith(".0")) s = s.substring(0, s.length() - 2);
        return s;
    }

    /** File base name without extension, safe characters only. */
    static String sanitizeBase(String name, String fallback) {
        String base = name == null ? "" : name.trim();
        int dot = base.lastIndexOf('.');
        if (dot > 0) base = base.substring(0, dot);
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < base.length() && out.length() < 60; i++) {
            char c = base.charAt(i);
            if (Character.isLetterOrDigit(c) || c == '-' || c == '_'
                    || c == ' ') {
                out.append(c);
            } else {
                out.append('_');
            }
        }
        String cleaned = out.toString().trim();
        while (cleaned.startsWith("_") || cleaned.startsWith(".")) {
            cleaned = cleaned.substring(1).trim();
        }
        return cleaned.isEmpty() ? fallback : cleaned;
    }

    /**
     * Validate a trim selection. Returns the end to use (clamped to
     * the duration when the duration is known). Throws with a plain
     * message the screen can speak as-is.
     */
    static double validateSelection(double start, double end,
            double durationSec) throws IllegalArgumentException {
        if (start < 0) {
            throw new IllegalArgumentException(
                "Trim start cannot be less than 0 seconds.");
        }
        double useEnd = end;
        if (durationSec > 0 && useEnd > durationSec) useEnd = durationSec;
        if (useEnd <= start) {
            throw new IllegalArgumentException(
                "Set a trim end greater than the trim start.");
        }
        if (durationSec > 0 && start >= durationSec) {
            throw new IllegalArgumentException(
                "Trim start is after the end of the file. "
                + "The file is " + fmtSec(durationSec) + " seconds long.");
        }
        return useEnd;
    }

    /** Apply gain to one 16-bit sample, clamped, never wrapping. */
    static int applyGain(int sample, double gain) {
        long v = Math.round(sample * gain);
        if (v > 32767) v = 32767;
        if (v < -32768) v = -32768;
        return (int) v;
    }

    /** 44-byte PCM WAV header for the given format and data size. */
    static byte[] wavHeader(int sampleRate, int channels, long dataBytes) {
        ByteBuffer b = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
        b.put((byte) 'R'); b.put((byte) 'I'); b.put((byte) 'F'); b.put((byte) 'F');
        b.putInt((int) (36 + dataBytes));
        b.put((byte) 'W'); b.put((byte) 'A'); b.put((byte) 'V'); b.put((byte) 'E');
        b.put((byte) 'f'); b.put((byte) 'm'); b.put((byte) 't'); b.put((byte) ' ');
        b.putInt(16);                       // fmt chunk size
        b.putShort((short) 1);              // PCM
        b.putShort((short) channels);
        b.putInt(sampleRate);
        b.putInt(sampleRate * channels * 2); // byte rate
        b.putShort((short) (channels * 2));  // block align
        b.putShort((short) 16);              // bits per sample
        b.put((byte) 'd'); b.put((byte) 'a'); b.put((byte) 't'); b.put((byte) 'a');
        b.putInt((int) dataBytes);
        return b.array();
    }

    /** Output timestamp for a copied sample (rebase + join offset). */
    static long outPts(long sampleUs, long firstSampleUs, long baseUs) {
        return baseUs + Math.max(0, sampleUs - firstSampleUs);
    }

    static String fmtSize(long bytes) {
        if (bytes < 1024) return "size " + bytes + " bytes";
        if (bytes < 1024 * 1024) {
            return "size " + Math.round(bytes / 1024.0) + " KB";
        }
        double mb = bytes / (1024.0 * 1024.0);
        return "size " + (mb >= 100
            ? String.valueOf(Math.round(mb))
            : String.format(Locale.ENGLISH, "%.1f", mb)) + " MB";
    }

    static String durationWords(double sec) {
        long total = Math.max(0, Math.round(sec));
        if (total < 60) {
            return "duration " + fmtSec(sec)
                + (total == 1 ? " second" : " seconds");
        }
        long mins = total / 60;
        long rest = total % 60;
        return "duration " + mins + (mins == 1 ? " minute " : " minutes ")
            + rest + (rest == 1 ? " second" : " seconds")
            + ", total " + fmtSec(sec) + " seconds";
    }

    /** Friendly codec name for plain error messages. */
    static String codecWords(String mime) {
        if (mime == null) return "unknown format";
        if ("audio/mp4a-latm".equals(mime)) return "AAC audio";
        if ("audio/mpeg".equals(mime)) return "MP3 audio";
        if ("audio/vorbis".equals(mime)) return "Vorbis audio";
        if ("audio/opus".equals(mime)) return "Opus audio";
        if ("audio/flac".equals(mime)) return "FLAC audio";
        if ("audio/raw".equals(mime)) return "WAV audio";
        if ("audio/amr-nb".equals(mime) || "audio/amr-wb".equals(mime)) {
            return "AMR audio";
        }
        if ("video/avc".equals(mime)) return "H.264 video";
        if ("video/hevc".equals(mime)) return "H.265 video";
        if ("video/vp9".equals(mime)) return "VP9 video";
        if ("video/av01".equals(mime)) return "AV1 video";
        if ("video/mp4v-es".equals(mime)) return "MPEG-4 video";
        if ("video/3gpp".equals(mime)) return "3GP video";
        return mime;
    }

    // ================= file helpers =================

    private static String displayName(MainActivity act, Uri uri) {
        Cursor c = null;
        try {
            c = act.getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME},
                null, null, null);
            if (c != null && c.moveToFirst()) {
                String name = c.getString(0);
                if (name != null && !name.isEmpty()) return name;
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        String last = uri.getLastPathSegment();
        return last == null || last.isEmpty() ? "media file" : last;
    }

    private static File tempDir(MainActivity act) {
        File dir = new File(act.getCacheDir(), "media-edit");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    private static File tempFile(MainActivity act, String ext)
            throws Exception {
        return File.createTempFile("bcw-media-", ext, tempDir(act));
    }

    private static boolean granted(MainActivity act, String permission) {
        return act.checkSelfPermission(permission)
            == PackageManager.PERMISSION_GRANTED;
    }

    /**
     * Older Android needs storage permission for the public Downloads
     * folder. Ask once, then proceed either way: without the
     * permission the export still finishes into this app's own folder
     * and can be shared from there. Android 10+ needs no permission.
     */
    private static void ensureStorageThen(final MainActivity act,
            final Runnable proceed) {
        if (Build.VERSION.SDK_INT >= 29
                || granted(act, "android.permission.WRITE_EXTERNAL_STORAGE")) {
            proceed.run();
            return;
        }
        act.requestNativePermission(
            "android.permission.WRITE_EXTERNAL_STORAGE", proceed);
    }

    private static final class Published {
        String name;
        String location;   // spoken words: "Downloads" / app folder
        Uri shareUri;
        long size;
    }

    /** Move a finished temp file to Downloads (or the app folder). */
    private static Published publish(MainActivity act, File temp,
            String displayName, String mime) throws Exception {
        Published out = new Published();
        out.name = displayName;
        out.size = temp.length();
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, displayName);
            values.put(MediaStore.MediaColumns.MIME_TYPE, mime);
            values.put(MediaStore.MediaColumns.RELATIVE_PATH,
                Environment.DIRECTORY_DOWNLOADS);
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri uri = act.getContentResolver().insert(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri == null) {
                throw new ExportException(
                    "The file could not be saved to Downloads. "
                    + "Please try again.");
            }
            try {
                OutputStream os =
                    act.getContentResolver().openOutputStream(uri);
                if (os == null) throw new Exception("no output stream");
                copyFile(temp, os);
                os.close();
                ContentValues done = new ContentValues();
                done.put(MediaStore.MediaColumns.IS_PENDING, 0);
                act.getContentResolver().update(uri, done, null, null);
            } catch (Exception e) {
                try {
                    act.getContentResolver().delete(uri, null, null);
                } catch (Exception ignored) {}
                throw e;
            }
            out.shareUri = uri;
            out.location = "Downloads";
            // Android may rename on a clash ("name (1).wav"): speak
            // the real saved name, not the requested one.
            String actual = displayName(act, uri);
            if (actual != null && !actual.isEmpty()
                    && !"media file".equals(actual)) {
                out.name = actual;
            }
        } else {
            File dir;
            if (granted(act, "android.permission.WRITE_EXTERNAL_STORAGE")) {
                dir = Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_DOWNLOADS);
                out.location = "Downloads";
            } else {
                dir = act.getExternalFilesDir(
                    Environment.DIRECTORY_DOWNLOADS);
                if (dir == null) {
                    dir = new File(act.getFilesDir(), "downloads");
                }
                out.location = "this app's folder on this device. "
                    + "Tap Share last exported file to send it anywhere";
            }
            if (!dir.exists()) dir.mkdirs();
            File dest = uniqueFile(dir, displayName);
            OutputStream os = new FileOutputStream(dest);
            copyFile(temp, os);
            os.close();
            out.name = dest.getName();
            out.shareUri = Uri.fromFile(dest);
        }
        temp.delete();
        return out;
    }

    private static File uniqueFile(File dir, String name) {
        File f = new File(dir, name);
        if (!f.exists()) return f;
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        for (int i = 1; i < 1000; i++) {
            f = new File(dir, base + " (" + i + ")" + ext);
            if (!f.exists()) return f;
        }
        return new File(dir, base + "-" + System.currentTimeMillis() + ext);
    }

    private static void copyFile(File from, OutputStream out)
            throws Exception {
        InputStream in = new FileInputStream(from);
        try {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.flush();
        } finally {
            in.close();
        }
    }

    /**
     * Run an export on a background thread: storage permission first
     * (older Android), plain status while it runs (percent updates are
     * quiet, swipe to the status line to hear them), announced result
     * or plain error at the end. One export at a time per screen.
     */
    private static void startExport(final MainActivity act,
            final EditorState st, final String workingWords,
            final String displayName, final String mime,
            final ExportWork work) {
        if (st.exporting) {
            st.screen.err("An export is already running. Please wait, "
                + "or tap Cancel export first.");
            return;
        }
        ensureStorageThen(act, new Runnable() {
            public void run() {
                if (st.exporting) return;
                st.exporting = true;
                st.cancelled = false;
                st.screen.info(workingWords + ", please wait");
                new Thread(new Runnable() {
                    public void run() {
                        File temp = null;
                        String error = null;
                        Published published = null;
                        final int[] lastPercent = {-1};
                        try {
                            temp = work.run(new Progress() {
                                public void onProgress(final int percent) {
                                    if (percent < 0
                                            || percent == lastPercent[0]) {
                                        return;
                                    }
                                    lastPercent[0] = percent;
                                    act.runOnUiThread(new Runnable() {
                                        public void run() {
                                            if (!act.isFinishing()
                                                    && st.exporting) {
                                                st.screen.statusQuiet(
                                                    workingWords + ", "
                                                    + percent
                                                    + " percent done");
                                            }
                                        }
                                    });
                                }
                            });
                            if (st.cancelled) {
                                throw new ExportException(
                                    "Export cancelled.");
                            }
                            published = publish(act, temp, displayName, mime);
                            temp = null;
                        } catch (ExportException e) {
                            error = e.getMessage();
                        } catch (Exception e) {
                            Log.e(TAG, "export failed", e);
                            error = "Export failed. This file may use a "
                                + "format this phone cannot edit. "
                                + "Please try another file.";
                        } finally {
                            if (temp != null) temp.delete();
                            st.exporting = false;
                        }
                        final Published done = published;
                        final String err = error;
                        act.runOnUiThread(new Runnable() {
                            public void run() {
                                if (act.isFinishing()) return;
                                if (done != null) {
                                    st.lastShareUri = done.shareUri;
                                    st.lastName = done.name;
                                    st.lastMime = mime;
                                    if (st.shareBtn != null) {
                                        st.shareBtn.setText(
                                            "Share last exported file, "
                                            + done.name);
                                    }
                                    String msg = "Export finished. Saved to "
                                        + done.location + " as "
                                        + done.name + ", "
                                        + fmtSize(done.size) + ".";
                                    if (act.isCurrent(st.screen)) {
                                        st.screen.ok(msg);
                                    } else {
                                        act.announceCurrent(msg);
                                    }
                                } else if (err != null) {
                                    if (act.isCurrent(st.screen)) {
                                        st.screen.err(err);
                                    } else {
                                        act.announceCurrent(err);
                                    }
                                }
                            }
                        });
                    }
                }, "bcw-media-export").start();
            }
        });
    }

    private static void cancelExport(EditorState st) {
        if (!st.exporting) {
            st.screen.info("No export is running.");
            return;
        }
        st.cancelled = true;
        st.screen.info("Cancelling export, please wait");
    }

    private static void shareLast(MainActivity act, EditorState st) {
        if (st.lastShareUri == null) {
            st.screen.err("Nothing exported yet. Export a file first, "
                + "then share it from here.");
            return;
        }
        try {
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType(st.lastMime.isEmpty()
                ? "application/octet-stream" : st.lastMime);
            send.putExtra(Intent.EXTRA_STREAM, st.lastShareUri);
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            act.startActivity(Intent.createChooser(send,
                "Share " + st.lastName));
        } catch (Exception e) {
            st.screen.err("No app was found to share with. The file is "
                + "saved as " + st.lastName + ".");
        }
    }

    private static double fieldNum(EditText field, String label)
            throws IllegalArgumentException {
        try {
            return NativeTools.parseNum(field);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(label
                + ": enter a number, for example 5 or 5.5.");
        }
    }

    // ================= extractor / muxer core =================

    private static final class ExtractorHandle {
        MediaExtractor extractor;
        ParcelFileDescriptor pfd;
        void close() {
            if (extractor != null) {
                try { extractor.release(); } catch (Exception ignored) {}
                extractor = null;
            }
            if (pfd != null) {
                try { pfd.close(); } catch (Exception ignored) {}
                pfd = null;
            }
        }
    }

    private static ExtractorHandle openExtractor(MainActivity act, Uri uri)
            throws Exception {
        ExtractorHandle h = new ExtractorHandle();
        h.extractor = new MediaExtractor();
        try {
            h.pfd = act.getContentResolver().openFileDescriptor(uri, "r");
            if (h.pfd != null) {
                h.extractor.setDataSource(h.pfd.getFileDescriptor());
                return h;
            }
        } catch (Exception e) {
            // Some providers give a descriptor the extractor cannot
            // seek in; fall through to the Uri form below.
            if (h.pfd != null) {
                try { h.pfd.close(); } catch (Exception ignored) {}
                h.pfd = null;
            }
            try { h.extractor.release(); } catch (Exception ignored) {}
            h.extractor = new MediaExtractor();
        }
        h.extractor.setDataSource(act, uri, null);
        return h;
    }

    private static int findTrack(MediaExtractor ex, String mimePrefix) {
        for (int i = 0; i < ex.getTrackCount(); i++) {
            String mime = ex.getTrackFormat(i)
                .getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith(mimePrefix)) return i;
        }
        return -1;
    }

    private static long formatDurationUs(MediaFormat format) {
        try {
            if (format.containsKey(MediaFormat.KEY_DURATION)) {
                return format.getLong(MediaFormat.KEY_DURATION);
            }
        } catch (Exception ignored) {}
        return 0;
    }

    private static final class SegmentResult {
        long firstSampleUs = -1;
        long lastSampleUs = -1;
        int samples;
    }

    /**
     * Fast-copy one segment [startUs, endUs) from the extractor's
     * selected tracks into the muxer, rebasing timestamps to baseUs.
     * Seeks to the sync sample at or before startUs, so a video
     * segment may begin at the nearest keyframe before the trim
     * start (stated on the screen). If the seek plainly did not move
     * (first sample far before the start), samples are skipped until
     * the first sync sample at or after the start instead.
     */
    private static SegmentResult copySegment(MediaExtractor ex,
            MediaMuxer muxer, Map<Integer, Integer> trackMap,
            long startUs, long endUs, long baseUs,
            EditorState st, Progress progress) throws Exception {
        SegmentResult result = new SegmentResult();
        ex.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
        long firstTime = ex.getSampleTime();
        boolean waitingForSync = firstTime >= 0
            && firstTime < startUs - 15000000L;
        int bufferSize = 1024 * 1024;
        for (Integer track : trackMap.keySet()) {
            MediaFormat f = ex.getTrackFormat(track.intValue());
            if (f.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                bufferSize = Math.max(bufferSize,
                    f.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE));
            }
        }
        bufferSize = Math.min(bufferSize, 32 * 1024 * 1024);
        ByteBuffer buffer = ByteBuffer.allocateDirect(bufferSize);
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        long span = Math.max(1, endUs - startUs);
        int lastPercent = -1;
        while (true) {
            if (st.cancelled) throw new ExportException("Export cancelled.");
            int track = ex.getSampleTrackIndex();
            if (track < 0) break;                 // end of file
            long timeUs = ex.getSampleTime();
            if (timeUs < 0) break;
            // Samples are roughly in time order; keep reading a
            // little past the end so a late audio sample inside the
            // selection is not cut by an early video sample.
            if (timeUs > endUs + 2000000L) break;
            Integer muxTrack = trackMap.get(Integer.valueOf(track));
            if (muxTrack == null || timeUs >= endUs) {
                ex.advance();
                continue;
            }
            int flags = ex.getSampleFlags();
            if ((flags & MediaExtractor.SAMPLE_FLAG_ENCRYPTED) != 0) {
                throw new ExportException(
                    "This file is protected and cannot be exported.");
            }
            if (waitingForSync) {
                boolean sync = (flags
                    & MediaExtractor.SAMPLE_FLAG_SYNC) != 0;
                if (!sync || timeUs < startUs - 500000L) {
                    ex.advance();
                    continue;
                }
                waitingForSync = false;
            }
            int size;
            while (true) {
                try {
                    buffer.clear();
                    size = ex.readSampleData(buffer, 0);
                    break;
                } catch (RuntimeException e) {
                    if (buffer.capacity() >= 64 * 1024 * 1024) throw e;
                    buffer = ByteBuffer.allocateDirect(
                        buffer.capacity() * 2);
                }
            }
            if (size < 0) break;
            if (result.firstSampleUs < 0) result.firstSampleUs = timeUs;
            result.lastSampleUs = Math.max(result.lastSampleUs, timeUs);
            info.offset = 0;
            info.size = size;
            info.presentationTimeUs =
                outPts(timeUs, result.firstSampleUs, baseUs);
            info.flags = (flags & MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
            muxer.writeSampleData(muxTrack.intValue(), buffer, info);
            result.samples++;
            ex.advance();
            if (progress != null) {
                int percent = (int) Math.max(0, Math.min(100,
                    (timeUs - startUs) * 100 / span));
                if (percent != lastPercent) {
                    lastPercent = percent;
                    progress.onProgress(percent);
                }
            }
        }
        return result;
    }

    /** Muxer formats Android can write into an MP4 without re-encoding. */
    private static boolean muxableInMp4(String mime) {
        return "video/avc".equals(mime)
            || "video/hevc".equals(mime)
            || "video/mp4v-es".equals(mime)
            || "audio/mp4a-latm".equals(mime)
            || "audio/amr-nb".equals(mime)
            || "audio/amr-wb".equals(mime);
    }

    // ================= Audio Editor =================

    private static final class AudioState extends EditorState {
        Uri uri;
        String name = "";
        double durationSec;
        int generation;
        TextView info;
        EditText startField;
        EditText endField;
        EditText volumeField;
        EditText speedField;
        MediaPlayer player;
        int playGeneration;
        final Handler handler = new Handler(Looper.getMainLooper());
        Runnable stopCheck;
    }

    public static Ui.Screen audioEditor(final MainActivity act) {
        return audioEditor(act, null);
    }

    /** Open Audio Editor with a file already loaded (Share /
     *  Open with). */
    public static Ui.Screen audioEditorWith(final MainActivity act,
            final Uri initial) {
        return audioEditor(act, initial);
    }

    private static Ui.Screen audioEditor(final MainActivity act,
            final Uri initial) {
        final AudioState st = new AudioState();
        final Ui.Screen screen = new Ui.Screen(act, "Audio Editor");
        st.screen = screen;
        NativeTools.backButton(screen);
        screen.hint("Trim, volume and playback speed work here, and "
            + "the trimmed part exports as WAV with the volume "
            + "applied. Speed is for playback only and does not "
            + "change the exported file. Multi-track mixing and "
            + "effects are not in this version yet.");
        screen.button("Pick an audio file", new Ui.Action() {
            public void run() {
                act.pickFile(new String[]{"audio/*"},
                    new MainActivity.UriCallback() {
                        public void run(Uri uri) {
                            if (uri != null) loadAudio(act, st, uri);
                        }
                    });
            }
        });
        st.info = screen.line("No audio file loaded.");
        if (initial != null) {
            screen.root.post(new Runnable() {
                public void run() { loadAudio(act, st, initial); }
            });
        }
        screen.placeStatus();
        st.startField = screen.field("Trim start, seconds",
            NativeTools.INPUT_DECIMAL);
        st.startField.setText("0");
        st.endField = screen.field("Trim end, seconds",
            NativeTools.INPUT_DECIMAL);
        st.endField.setText("0");
        st.volumeField = screen.field("Volume, percent",
            NativeTools.INPUT_DECIMAL,
            "0 to 200. 100 is the original volume. Above 100 "
            + "applies to the WAV export; playback is at most "
            + "full volume.");
        st.volumeField.setText("100");
        st.speedField = screen.field("Playback speed, percent",
            NativeTools.INPUT_DECIMAL,
            "50 to 200. 100 is normal speed. Playback only.");
        st.speedField.setText("100");
        screen.button("Play selected part", new Ui.Action() {
            public void run() { playAudio(act, st); }
        });
        screen.button("Stop playback", new Ui.Action() {
            public void run() {
                if (st.player == null) {
                    screen.info("Nothing is playing.");
                } else {
                    stopAudio(st);
                    screen.announce("Stopped.");
                }
            }
        });
        screen.button("Export trimmed audio as WAV", new Ui.Action() {
            public void run() { exportAudioWav(act, st); }
        });
        screen.hint("M4A fast copy is only for AAC audio in an M4A "
            + "or MP4 file. It copies without re-encoding, so it is "
            + "fast and keeps quality, and volume and speed do not "
            + "apply to it. WAV files are large, about 10 MB for "
            + "each minute of stereo sound.");
        screen.button("Export trimmed audio as M4A (fast copy)",
            new Ui.Action() {
                public void run() { exportAudioM4a(act, st); }
            });
        screen.button("Cancel export", new Ui.Action() {
            public void run() { cancelExport(st); }
        });
        st.shareBtn = screen.button("Share last exported file",
            new Ui.Action() {
                public void run() { shareLast(act, st); }
            });
        NativeTools.backButton(screen);
        screen.onHide = new Runnable() {
            public void run() {
                stopAudio(st);
                st.cancelled = true;
            }
        };
        return screen;
    }

    private static void loadAudio(final MainActivity act,
            final AudioState st, final Uri uri) {
        stopAudio(st);
        final int gen = ++st.generation;
        st.uri = uri;
        st.name = displayName(act, uri);
        st.durationSec = 0;
        st.info.setText("Loading " + st.name);
        st.screen.info("Loading " + st.name + ", please wait");
        new Thread(new Runnable() {
            public void run() {
                String infoText = null;
                String error = null;
                double duration = 0;
                MediaMetadataRetriever retriever =
                    new MediaMetadataRetriever();
                try {
                    retriever.setDataSource(act, uri);
                    String dur = retriever.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_DURATION);
                    if (dur != null) duration = Long.parseLong(dur) / 1000.0;
                } catch (Exception ignored) {
                } finally {
                    try { retriever.release(); } catch (Exception ignored) {}
                }
                ExtractorHandle h = null;
                try {
                    h = openExtractor(act, uri);
                    int track = findTrack(h.extractor, "audio/");
                    if (track < 0) {
                        error = "No audio was found in that file. "
                            + "Pick an audio file, for example MP3, "
                            + "M4A, WAV, AAC or OGG.";
                    } else {
                        MediaFormat f = h.extractor.getTrackFormat(track);
                        if (duration <= 0) {
                            duration = formatDurationUs(f) / 1000000.0;
                        }
                        String mime = f.getString(MediaFormat.KEY_MIME);
                        int channels = f.containsKey(
                            MediaFormat.KEY_CHANNEL_COUNT)
                            ? f.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 0;
                        int rate = f.containsKey(MediaFormat.KEY_SAMPLE_RATE)
                            ? f.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 0;
                        StringBuilder sb = new StringBuilder(st.name);
                        if (duration > 0) {
                            sb.append(", ").append(durationWords(duration));
                        } else {
                            sb.append(", duration not known");
                        }
                        sb.append(", ").append(codecWords(mime));
                        if (channels > 0) {
                            sb.append(", total ").append(channels)
                                .append(channels == 1
                                    ? " channel" : " channels");
                        }
                        if (rate > 0) {
                            sb.append(", sample rate ").append(rate);
                        }
                        infoText = sb.toString();
                    }
                } catch (Exception e) {
                    error = "This audio file could not be read. "
                        + "Try MP3, M4A, WAV, AAC or OGG.";
                } finally {
                    if (h != null) h.close();
                }
                final String info = infoText;
                final String err = error;
                final double dur = duration;
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (act.isFinishing() || gen != st.generation) {
                            return;
                        }
                        if (err != null) {
                            st.uri = null;
                            st.info.setText("No audio file loaded.");
                            st.screen.err(err);
                            return;
                        }
                        st.durationSec = dur;
                        st.info.setText(info);
                        st.startField.setText("0");
                        if (dur > 0) {
                            st.endField.setText(
                                String.format(Locale.ENGLISH, "%.1f", dur));
                        }
                        st.screen.ok("Audio loaded. " + info
                            + ". Set trim start and end, then play "
                            + "or export.");
                    }
                });
            }
        }, "bcw-audio-load").start();
    }

    /** Selection + volume + speed from the fields, or plain error. */
    private static double[] audioSelection(AudioState st)
            throws IllegalArgumentException {
        if (st.uri == null) {
            throw new IllegalArgumentException(
                "Pick an audio file first.");
        }
        double start = fieldNum(st.startField, "Trim start, seconds");
        double end = fieldNum(st.endField, "Trim end, seconds");
        end = validateSelection(start, end, st.durationSec);
        double volume = fieldNum(st.volumeField, "Volume, percent");
        if (volume < 0 || volume > 200) {
            throw new IllegalArgumentException(
                "Volume must be from 0 to 200 percent.");
        }
        double speed = fieldNum(st.speedField, "Playback speed, percent");
        if (speed < 50 || speed > 200) {
            throw new IllegalArgumentException(
                "Playback speed must be from 50 to 200 percent.");
        }
        return new double[]{start, end, volume, speed};
    }

    private static void stopAudio(AudioState st) {
        st.playGeneration++;
        if (st.stopCheck != null) {
            st.handler.removeCallbacks(st.stopCheck);
            st.stopCheck = null;
        }
        if (st.player != null) {
            try { st.player.stop(); } catch (Exception ignored) {}
            try { st.player.release(); } catch (Exception ignored) {}
            st.player = null;
        }
    }

    private static void playAudio(final MainActivity act,
            final AudioState st) {
        final double[] sel;
        try {
            sel = audioSelection(st);
        } catch (IllegalArgumentException e) {
            st.screen.err(e.getMessage());
            return;
        }
        stopAudio(st);
        final int gen = st.playGeneration;
        final long startMs = Math.round(sel[0] * 1000);
        final long endMs = Math.round(sel[1] * 1000);
        final float gain = (float) Math.min(1.0, sel[2] / 100.0);
        final float speed = (float) (sel[3] / 100.0);
        final MediaPlayer player = new MediaPlayer();
        st.player = player;
        player.setOnErrorListener(new MediaPlayer.OnErrorListener() {
            public boolean onError(MediaPlayer mp, int what, int extra) {
                if (gen == st.playGeneration) {
                    stopAudio(st);
                    st.screen.err("This audio could not be played "
                        + "on this phone. Try MP3, M4A, WAV, AAC "
                        + "or OGG.");
                }
                return true;
            }
        });
        player.setOnCompletionListener(
            new MediaPlayer.OnCompletionListener() {
                public void onCompletion(MediaPlayer mp) {
                    if (gen == st.playGeneration) {
                        stopAudio(st);
                        st.screen.announce(
                            "Finished playing selected part.");
                    }
                }
            });
        final boolean[] started = {false};
        final Runnable begin = new Runnable() {
            public void run() {
                if (started[0] || gen != st.playGeneration
                        || st.player != player) {
                    return;
                }
                started[0] = true;
                try {
                    player.setVolume(gain, gain);
                    player.start();
                    if (speed != 1.0f) {
                        try {
                            player.setPlaybackParams(new PlaybackParams()
                                .setSpeed(speed));
                        } catch (Exception ignored) {}
                    }
                } catch (Exception e) {
                    stopAudio(st);
                    st.screen.err("This audio could not be played.");
                    return;
                }
                st.screen.announce("Playing from " + fmtSec(sel[0])
                    + " to " + fmtSec(sel[1]) + " seconds.");
                final Runnable check = new Runnable() {
                    public void run() {
                        if (gen != st.playGeneration
                                || st.player != player) {
                            return;
                        }
                        int pos = -1;
                        try { pos = player.getCurrentPosition(); }
                        catch (Exception ignored) {}
                        if (pos >= endMs) {
                            stopAudio(st);
                            st.screen.announce(
                                "Finished playing selected part.");
                            return;
                        }
                        st.handler.postDelayed(this, 100);
                    }
                };
                st.stopCheck = check;
                st.handler.postDelayed(check, 100);
            }
        };
        player.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
            public void onPrepared(MediaPlayer mp) {
                if (gen != st.playGeneration) return;
                player.setOnSeekCompleteListener(
                    new MediaPlayer.OnSeekCompleteListener() {
                        public void onSeekComplete(MediaPlayer mp2) {
                            begin.run();
                        }
                    });
                try {
                    player.seekTo((int) startMs);
                } catch (Exception e) {
                    begin.run();
                    return;
                }
                // Some files never report seek-complete; start anyway.
                st.handler.postDelayed(begin, 800);
            }
        });
        try {
            player.setDataSource(act, st.uri);
            player.prepareAsync();
            st.screen.info("Preparing playback, please wait");
        } catch (Exception e) {
            stopAudio(st);
            st.screen.err("This audio could not be played on this "
                + "phone. Try MP3, M4A, WAV, AAC or OGG.");
        }
    }

    private static void exportAudioWav(final MainActivity act,
            final AudioState st) {
        final double[] sel;
        try {
            sel = audioSelection(st);
        } catch (IllegalArgumentException e) {
            st.screen.err(e.getMessage());
            return;
        }
        final Uri uri = st.uri;
        final long startUs = Math.round(sel[0] * 1000000);
        final long endUs = Math.round(sel[1] * 1000000);
        final double gain = sel[2] / 100.0;
        String outName = sanitizeBase(st.name, "audio") + "-trimmed.wav";
        startExport(act, st, "Exporting trimmed audio as WAV",
            outName, "audio/wav", new ExportWork() {
                public File run(Progress progress) throws Exception {
                    return decodeToWav(act, st, uri, startUs, endUs,
                        gain, progress);
                }
            });
    }

    private static void exportAudioM4a(final MainActivity act,
            final AudioState st) {
        final double[] sel;
        try {
            sel = audioSelection(st);
        } catch (IllegalArgumentException e) {
            st.screen.err(e.getMessage());
            return;
        }
        final Uri uri = st.uri;
        final long startUs = Math.round(sel[0] * 1000000);
        final long endUs = Math.round(sel[1] * 1000000);
        String outName = sanitizeBase(st.name, "audio") + "-trimmed.m4a";
        startExport(act, st, "Exporting trimmed audio as M4A",
            outName, "audio/mp4", new ExportWork() {
                public File run(Progress progress) throws Exception {
                    return copyAudioToM4a(act, st, uri, startUs, endUs,
                        progress);
                }
            });
    }

    /**
     * Decode the selected part to 16-bit PCM WAV. Works for the
     * formats this phone has a decoder for (commonly MP3, AAC/M4A,
     * WAV, OGG Vorbis, FLAC, AMR; Opus on newer Android). Anything
     * else gets a plain error naming the format.
     */
    private static File decodeToWav(MainActivity act, AudioState st,
            Uri uri, long startUs, long endUs, double gain,
            Progress progress) throws Exception {
        ExtractorHandle h = openExtractor(act, uri);
        File temp = null;
        RandomAccessFile raf = null;
        MediaCodec codec = null;
        try {
            MediaExtractor ex = h.extractor;
            int track = findTrack(ex, "audio/");
            if (track < 0) {
                throw new ExportException(
                    "No audio was found in that file.");
            }
            ex.selectTrack(track);
            MediaFormat format = ex.getTrackFormat(track);
            String mime = format.getString(MediaFormat.KEY_MIME);
            temp = tempFile(act, ".wav");
            raf = new RandomAccessFile(temp, "rw");
            raf.write(new byte[44]);   // header patched at the end
            long dataBytes;
            int sampleRate;
            int channels;
            if ("audio/raw".equals(mime)) {
                int[] rateCh = new int[2];
                dataBytes = decodeRawPcm(st, ex, format, startUs, endUs,
                    gain, raf, progress, rateCh);
                sampleRate = rateCh[0];
                channels = rateCh[1];
            } else {
                try {
                    codec = MediaCodec.createDecoderByType(mime);
                } catch (Exception e) {
                    throw new ExportException("This phone cannot "
                        + "decode " + codecWords(mime) + " for WAV "
                        + "export. Try MP3, M4A, WAV, AAC or OGG, "
                        + "or use M4A fast copy for AAC files.");
                }
                int[] rateCh = new int[2];
                dataBytes = decodeWithCodec(st, ex, format, codec, mime,
                    startUs, endUs, gain, raf, temp, progress, rateCh);
                sampleRate = rateCh[0];
                channels = rateCh[1];
            }
            if (dataBytes <= 0 || sampleRate <= 0 || channels <= 0) {
                throw new ExportException(
                    "No audio was found in that part of the file. "
                    + "Check the trim start and end.");
            }
            raf.seek(0);
            raf.write(wavHeader(sampleRate, channels, dataBytes));
            raf.close();
            raf = null;
            File done = temp;
            temp = null;
            return done;
        } finally {
            if (codec != null) {
                try { codec.stop(); } catch (Exception ignored) {}
                try { codec.release(); } catch (Exception ignored) {}
            }
            if (raf != null) {
                try { raf.close(); } catch (Exception ignored) {}
            }
            if (temp != null) temp.delete();
            h.close();
        }
    }

    /** WAV/PCM source: samples are already PCM, just trim and scale. */
    private static long decodeRawPcm(AudioState st, MediaExtractor ex,
            MediaFormat format, long startUs, long endUs, double gain,
            RandomAccessFile raf, Progress progress, int[] rateCh)
            throws Exception {
        int sampleRate = format.containsKey(MediaFormat.KEY_SAMPLE_RATE)
            ? format.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 44100;
        int channels = format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)
            ? format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 2;
        int pcmEncoding = format.containsKey(MediaFormat.KEY_PCM_ENCODING)
            ? format.getInteger(MediaFormat.KEY_PCM_ENCODING) : 2;
        if (channels > 8) {
            throw new ExportException(
                "This audio has too many channels to export "
                + "as WAV here.");
        }
        rateCh[0] = sampleRate;
        rateCh[1] = channels;
        ex.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
        ByteBuffer buffer = ByteBuffer.allocateDirect(256 * 1024)
            .order(ByteOrder.LITTLE_ENDIAN);
        long written = 0;
        long span = Math.max(1, endUs - startUs);
        while (true) {
            if (st.cancelled) throw new ExportException("Export cancelled.");
            long timeUs = ex.getSampleTime();
            if (timeUs < 0 || timeUs >= endUs) break;
            int size;
            while (true) {
                try {
                    buffer.clear();
                    size = ex.readSampleData(buffer, 0);
                    break;
                } catch (RuntimeException e) {
                    if (buffer.capacity() >= 16 * 1024 * 1024) throw e;
                    buffer = ByteBuffer.allocateDirect(
                        buffer.capacity() * 2)
                        .order(ByteOrder.LITTLE_ENDIAN);
                }
            }
            if (size < 0) break;
            buffer.position(0);
            buffer.limit(size);
            written += writePcmFrames(buffer, size, timeUs, startUs,
                endUs, sampleRate, channels, pcmEncoding, gain, raf);
            ex.advance();
            if (progress != null) {
                progress.onProgress((int) Math.max(0, Math.min(100,
                    (timeUs - startUs) * 100 / span)));
            }
        }
        return written;
    }

    private static long decodeWithCodec(AudioState st, MediaExtractor ex,
            MediaFormat format, MediaCodec codec, String mime, long startUs,
            long endUs, double gain, RandomAccessFile raf, File temp,
            Progress progress, int[] rateCh) throws Exception {
        int sampleRate = format.containsKey(MediaFormat.KEY_SAMPLE_RATE)
            ? format.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 44100;
        int channels = format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)
            ? format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 2;
        int pcmEncoding = 2;   // ENCODING_PCM_16BIT
        if (channels > 8) {
            throw new ExportException(
                "This audio has too many channels to export "
                + "as WAV here.");
        }
        try {
            codec.configure(format, null, null, 0);
            codec.start();
        } catch (RuntimeException e) {
            throw new ExportException("This phone cannot decode "
                + codecWords(mime) + " for WAV export. Try MP3, "
                + "M4A, WAV, AAC or OGG, or use M4A fast copy "
                + "for AAC files.");
        }
        ex.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        boolean inputDone = false;
        boolean outputDone = false;
        long written = 0;
        long span = Math.max(1, endUs - startUs);
        boolean spaceChecked = false;
        while (!outputDone) {
            if (st.cancelled) throw new ExportException("Export cancelled.");
            if (!inputDone) {
                int inIndex = codec.dequeueInputBuffer(10000);
                if (inIndex >= 0) {
                    ByteBuffer in = codec.getInputBuffer(inIndex);
                    long timeUs = ex.getSampleTime();
                    int size = (in == null || timeUs < 0
                        || timeUs >= endUs)
                        ? -1 : ex.readSampleData(in, 0);
                    if (size < 0) {
                        codec.queueInputBuffer(inIndex, 0, 0, 0,
                            MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                        inputDone = true;
                    } else {
                        codec.queueInputBuffer(inIndex, 0, size,
                            timeUs, 0);
                        ex.advance();
                    }
                }
            }
            int outIndex = codec.dequeueOutputBuffer(info, 10000);
            if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                MediaFormat out = codec.getOutputFormat();
                if (out.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                    sampleRate = out.getInteger(
                        MediaFormat.KEY_SAMPLE_RATE);
                }
                if (out.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                    channels = out.getInteger(
                        MediaFormat.KEY_CHANNEL_COUNT);
                }
                if (out.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                    pcmEncoding = out.getInteger(
                        MediaFormat.KEY_PCM_ENCODING);
                }
                if (channels > 8) {
                    throw new ExportException(
                        "This audio has too many channels to export "
                        + "as WAV here.");
                }
                if (!spaceChecked) {
                    spaceChecked = true;
                    long estimated = (endUs - startUs) / 1000000L
                        * sampleRate * Math.max(1, channels) * 2;
                    File dir = temp.getParentFile();
                    long usable = dir == null ? 0 : dir.getUsableSpace();
                    // A zero here means the check could not run,
                    // not that free space is zero.
                    if (usable > 0 && estimated > usable) {
                        throw new ExportException(
                            "Not enough free space on this phone "
                            + "for a WAV file of that length. "
                            + "Export a shorter part, or free "
                            + "some space first.");
                    }
                }
            } else if (outIndex >= 0) {
                if (info.size > 0) {
                    ByteBuffer out = codec.getOutputBuffer(outIndex);
                    if (out != null) {
                        out.position(info.offset);
                        out.limit(info.offset + info.size);
                        out.order(ByteOrder.LITTLE_ENDIAN);
                        written += writePcmFrames(out, info.size,
                            info.presentationTimeUs, startUs, endUs,
                            sampleRate, channels, pcmEncoding, gain,
                            raf);
                        if (progress != null) {
                            progress.onProgress((int) Math.max(0,
                                Math.min(100,
                                    (info.presentationTimeUs - startUs)
                                        * 100 / span)));
                        }
                    }
                }
                boolean eos = (info.flags
                    & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                codec.releaseOutputBuffer(outIndex, false);
                if (eos) outputDone = true;
            }
        }
        rateCh[0] = sampleRate;
        rateCh[1] = channels;
        return written;
    }

    /**
     * Write the frames of one PCM buffer that fall inside
     * [startUs, endUs), converted to 16-bit with gain. Returns bytes
     * written. pcmEncoding: 2 = 16-bit, 3 = 8-bit, 4 = float
     * (AudioFormat constants).
     */
    private static long writePcmFrames(ByteBuffer buffer, int size,
            long bufferStartUs, long startUs, long endUs,
            int sampleRate, int channels, int pcmEncoding, double gain,
            RandomAccessFile raf) throws Exception {
        if (sampleRate <= 0 || channels <= 0) return 0;
        int bytesPerSample = pcmEncoding == 4 ? 4
            : pcmEncoding == 3 ? 1 : 2;
        int frameBytes = channels * bytesPerSample;
        int frames = size / frameBytes;
        if (frames <= 0) return 0;
        long skipFrames = 0;
        if (bufferStartUs < startUs) {
            skipFrames = Math.round(
                (startUs - bufferStartUs) * (double) sampleRate / 1000000.0);
        }
        long endFrame = Math.round(
            (endUs - bufferStartUs) * (double) sampleRate / 1000000.0);
        long keep = Math.min(frames, endFrame) - skipFrames;
        if (keep <= 0) return 0;
        int bufferBase = buffer.position();
        int startFrame = (int) skipFrames;
        int keepFrames = (int) keep;
        byte[] chunk = new byte[Math.min(keepFrames, 8192) * channels * 2];
        long written = 0;
        int frame = startFrame;
        while (frame < startFrame + keepFrames) {
            int batch = Math.min(8192, startFrame + keepFrames - frame);
            int pos = 0;
            for (int i = 0; i < batch; i++) {
                int base = (frame + i) * frameBytes;
                for (int c = 0; c < channels; c++) {
                    int at = bufferBase + base + c * bytesPerSample;
                    int sample;
                    if (pcmEncoding == 4) {
                        float f = buffer.getFloat(at);
                        if (f > 1f) f = 1f;
                        if (f < -1f) f = -1f;
                        sample = Math.round(f * 32767f);
                    } else if (pcmEncoding == 3) {
                        sample = ((buffer.get(at) & 0xff) - 128) << 8;
                    } else {
                        sample = buffer.getShort(at);
                    }
                    int scaled = applyGain(sample, gain);
                    chunk[pos++] = (byte) (scaled & 0xff);
                    chunk[pos++] = (byte) ((scaled >> 8) & 0xff);
                }
            }
            raf.write(chunk, 0, pos);
            written += pos;
            frame += batch;
        }
        return written;
    }

    /** Fast-copy AAC audio into an M4A file (no re-encode). */
    private static File copyAudioToM4a(MainActivity act, AudioState st,
            Uri uri, long startUs, long endUs, Progress progress)
            throws Exception {
        ExtractorHandle h = openExtractor(act, uri);
        File temp = null;
        MediaMuxer muxer = null;
        boolean muxerStarted = false;
        try {
            MediaExtractor ex = h.extractor;
            int track = findTrack(ex, "audio/");
            if (track < 0) {
                throw new ExportException(
                    "No audio was found in that file.");
            }
            MediaFormat format = ex.getTrackFormat(track);
            String mime = format.getString(MediaFormat.KEY_MIME);
            if (!"audio/mp4a-latm".equals(mime)) {
                throw new ExportException("M4A fast copy only works "
                    + "for AAC audio in an M4A or MP4 file. This "
                    + "file has " + codecWords(mime) + ". "
                    + "Export as WAV instead.");
            }
            ex.selectTrack(track);
            temp = tempFile(act, ".m4a");
            muxer = new MediaMuxer(temp.getAbsolutePath(),
                MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            Map<Integer, Integer> trackMap =
                new HashMap<Integer, Integer>();
            try {
                trackMap.put(Integer.valueOf(track),
                    Integer.valueOf(muxer.addTrack(format)));
            } catch (RuntimeException e) {
                throw new ExportException("This phone cannot copy "
                    + "this AAC audio into an M4A file. "
                    + "Export as WAV instead.");
            }
            muxer.start();
            muxerStarted = true;
            SegmentResult result = copySegment(ex, muxer, trackMap,
                startUs, endUs, 0, st, progress);
            if (result.samples == 0) {
                throw new ExportException(
                    "No audio was found in that part of the file. "
                    + "Check the trim start and end.");
            }
            muxer.stop();
            muxerStarted = false;
            File done = temp;
            temp = null;
            return done;
        } finally {
            if (muxer != null) {
                if (muxerStarted) {
                    try { muxer.stop(); } catch (Exception ignored) {}
                }
                try { muxer.release(); } catch (Exception ignored) {}
            }
            if (temp != null) temp.delete();
            h.close();
        }
    }

    // ================= Video Editor =================

    private static final class Clip {
        String uri;
        String name;
        double start;
        double end;
    }

    private static final class VideoState extends EditorState {
        Uri uri;
        String name = "";
        double durationSec;
        int rotation;
        int generation;
        TextView info;
        TextView clipsCount;
        LinearLayout clipsBox;
        EditText startField;
        EditText endField;
        VideoView videoView;
        final List<Clip> clips = new ArrayList<Clip>();
        boolean prepared;
        boolean paused;
        boolean playingSelection;
        long playStartMs;
        long playEndMs;
        boolean pendingPlay;
        double pendingStart;
        double pendingEnd;
        final Handler handler = new Handler(Looper.getMainLooper());
        Runnable stopCheck;
    }

    public static Ui.Screen videoEditor(final MainActivity act) {
        return videoEditor(act, null);
    }

    /** Open Video Editor with a file already loaded. */
    public static Ui.Screen videoEditorWith(final MainActivity act,
            final Uri initial) {
        return videoEditor(act, initial);
    }

    private static Ui.Screen videoEditor(final MainActivity act,
            final Uri initial) {
        final VideoState st = new VideoState();
        final Ui.Screen screen = new Ui.Screen(act, "Video Editor");
        st.screen = screen;
        NativeTools.backButton(screen);
        screen.hint("Preview, trim, clip list and frame capture "
            + "work here. Trimmed export copies the video without "
            + "re-encoding, so it is fast and keeps quality. "
            + "Joining clips from the same video works; joining "
            + "clips from different videos, effects and filters "
            + "are not in this version yet.");
        screen.button("Pick a video file", new Ui.Action() {
            public void run() {
                act.pickFile(new String[]{"video/*"},
                    new MainActivity.UriCallback() {
                        public void run(Uri uri) {
                            if (uri != null) loadVideo(act, st, uri, null);
                        }
                    });
            }
        });
        st.info = screen.line("No video file loaded.");
        st.videoView = new VideoView(act);
        st.videoView.setContentDescription("Video preview");
        st.videoView.setFocusable(true);
        st.videoView.setImportantForAccessibility(
            View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        st.videoView.setSoundEffectsEnabled(true);
        screen.add(st.videoView, 10);
        LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(act, 240));
        vp.topMargin = dp(act, 10);
        st.videoView.setLayoutParams(vp);
        if (initial != null) {
            screen.root.post(new Runnable() {
                public void run() {
                    loadVideo(act, st, initial, null);
                }
            });
        }
        setupVideoListeners(act, st);
        screen.placeStatus();
        st.startField = screen.field("Trim start, seconds",
            NativeTools.INPUT_DECIMAL);
        st.startField.setText("0");
        st.endField = screen.field("Trim end, seconds",
            NativeTools.INPUT_DECIMAL);
        st.endField.setText("0");
        screen.button("Play selected part", new Ui.Action() {
            public void run() { playVideoSelection(act, st); }
        });
        screen.button("Pause playback", new Ui.Action() {
            public void run() { pauseVideo(st); }
        });
        screen.button("Stop playback", new Ui.Action() {
            public void run() { stopVideo(st, true); }
        });
        screen.button("Add selected part as a clip", new Ui.Action() {
            public void run() { addClip(act, st); }
        });
        screen.subheading("Clips");
        st.clipsCount = screen.line("Clips, total 0 clips");
        st.clipsBox = container(screen);
        screen.button("Capture current frame as picture",
            new Ui.Action() {
                public void run() { captureFrame(act, st); }
            });
        screen.hint("Exported MP4 may begin a little before your "
            + "trim start, at the nearest keyframe. That is how "
            + "fast copy without re-encoding works.");
        screen.button("Export trimmed video as MP4", new Ui.Action() {
            public void run() { exportVideoTrim(act, st); }
        });
        screen.button("Export joined clips as MP4", new Ui.Action() {
            public void run() { exportJoinedClips(act, st); }
        });
        screen.button("Cancel export", new Ui.Action() {
            public void run() { cancelExport(st); }
        });
        st.shareBtn = screen.button("Share last exported file",
            new Ui.Action() {
                public void run() { shareLast(act, st); }
            });
        NativeTools.backButton(screen);
        screen.onHide = new Runnable() {
            public void run() {
                stopVideo(st, false);
                st.cancelled = true;
            }
        };
        loadClips(act, st);
        renderClips(act, st);
        return screen;
    }

    private static void setupVideoListeners(final MainActivity act,
            final VideoState st) {
        st.videoView.setOnPreparedListener(
            new MediaPlayer.OnPreparedListener() {
                public void onPrepared(MediaPlayer mp) {
                    st.prepared = true;
                    if (st.pendingPlay) {
                        st.pendingPlay = false;
                        beginVideoSegment(st, st.pendingStart,
                            st.pendingEnd);
                    } else {
                        // Show the first frame in the preview.
                        try { st.videoView.seekTo(1); }
                        catch (Exception ignored) {}
                    }
                }
            });
        st.videoView.setOnCompletionListener(
            new MediaPlayer.OnCompletionListener() {
                public void onCompletion(MediaPlayer mp) {
                    if (st.playingSelection) {
                        st.playingSelection = false;
                        st.paused = false;
                        stopVideoCheck(st);
                        st.screen.announce(
                            "Finished playing selected part.");
                    }
                }
            });
        st.videoView.setOnErrorListener(new MediaPlayer.OnErrorListener() {
            public boolean onError(MediaPlayer mp, int what, int extra) {
                st.prepared = false;
                st.playingSelection = false;
                st.pendingPlay = false;
                stopVideoCheck(st);
                st.screen.err("This video could not be played on "
                    + "this phone. It may use a format the phone "
                    + "cannot play. Trim, clips and export may "
                    + "still work for MP4 files.");
                return true;   // no system error dialog
            }
        });
    }

    /**
     * Load a video into the preview and read its details. When
     * playClip is not null, that segment starts playing as soon as
     * the preview is ready (used by the clip list).
     */
    private static void loadVideo(final MainActivity act,
            final VideoState st, final Uri uri, final Clip playClip) {
        stopVideo(st, false);
        final int gen = ++st.generation;
        st.uri = uri;
        st.name = displayName(act, uri);
        st.durationSec = 0;
        st.rotation = 0;
        st.prepared = false;
        st.info.setText("Loading " + st.name);
        if (playClip != null) {
            st.pendingPlay = true;
            st.pendingStart = playClip.start;
            st.pendingEnd = playClip.end;
        }
        try {
            st.videoView.setVideoURI(uri);
        } catch (Exception e) {
            st.screen.err("This video could not be opened.");
        }
        new Thread(new Runnable() {
            public void run() {
                String infoText = null;
                String error = null;
                double duration = 0;
                int rotation = 0;
                MediaMetadataRetriever retriever =
                    new MediaMetadataRetriever();
                try {
                    retriever.setDataSource(act, uri);
                    String dur = retriever.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_DURATION);
                    if (dur != null) duration = Long.parseLong(dur) / 1000.0;
                    String w = retriever.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH);
                    String hgt = retriever.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT);
                    String rot = retriever.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION);
                    if (rot != null) rotation = Integer.parseInt(rot);
                    StringBuilder sb = new StringBuilder(st.name);
                    if (duration > 0) {
                        sb.append(", ").append(durationWords(duration));
                    } else {
                        sb.append(", duration not known");
                    }
                    if (w != null && hgt != null) {
                        sb.append(", size ").append(w)
                            .append(" by ").append(hgt);
                    }
                    infoText = sb.toString();
                } catch (Exception e) {
                    error = "This video file could not be read. "
                        + "Try an MP4 video.";
                } finally {
                    try { retriever.release(); } catch (Exception ignored) {}
                }
                if (error == null && duration <= 0) {
                    ExtractorHandle h = null;
                    try {
                        h = openExtractor(act, uri);
                        int track = findTrack(h.extractor, "video/");
                        if (track >= 0) {
                            duration = formatDurationUs(
                                h.extractor.getTrackFormat(track))
                                / 1000000.0;
                        }
                    } catch (Exception ignored) {
                    } finally {
                        if (h != null) h.close();
                    }
                }
                final String info = infoText;
                final String err = error;
                final double dur = duration;
                final int rot = rotation;
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (act.isFinishing() || gen != st.generation) {
                            return;
                        }
                        if (err != null) {
                            st.info.setText(st.name
                                + ", duration not known");
                            st.screen.err(err + " Preview and "
                                + "export may still work. Set trim "
                                + "start and end yourself.");
                            return;
                        }
                        st.durationSec = dur;
                        st.rotation = rot;
                        st.info.setText(info);
                        if (playClip == null) {
                            st.startField.setText("0");
                            if (dur > 0) {
                                st.endField.setText(String.format(
                                    Locale.ENGLISH, "%.1f", dur));
                            }
                            st.screen.ok("Video loaded. " + info
                                + ". Set trim start and end, then "
                                + "play, add clips or export.");
                        }
                    }
                });
            }
        }, "bcw-video-load").start();
    }

    private static double[] videoSelection(VideoState st)
            throws IllegalArgumentException {
        if (st.uri == null) {
            throw new IllegalArgumentException(
                "Pick a video file first.");
        }
        double start = fieldNum(st.startField, "Trim start, seconds");
        double end = fieldNum(st.endField, "Trim end, seconds");
        end = validateSelection(start, end, st.durationSec);
        return new double[]{start, end};
    }

    private static void stopVideoCheck(VideoState st) {
        if (st.stopCheck != null) {
            st.handler.removeCallbacks(st.stopCheck);
            st.stopCheck = null;
        }
    }

    private static void stopVideo(VideoState st, boolean announce) {
        boolean wasActive = st.playingSelection || st.paused;
        stopVideoCheck(st);
        st.playingSelection = false;
        st.paused = false;
        st.pendingPlay = false;
        try {
            if (st.videoView != null && st.prepared) {
                st.videoView.pause();
                st.videoView.seekTo((int) st.playStartMs);
            }
        } catch (Exception ignored) {}
        if (announce) {
            st.screen.announce(wasActive
                ? "Stopped." : "Nothing is playing.");
        }
    }

    private static void pauseVideo(VideoState st) {
        if (st.uri == null || !st.prepared
                || !st.videoView.isPlaying()) {
            st.screen.info("Nothing is playing.");
            return;
        }
        st.videoView.pause();
        st.paused = true;
        stopVideoCheck(st);
        int pos = st.videoView.getCurrentPosition();
        st.screen.announce("Paused at " + fmtSec(pos / 1000.0)
            + " seconds. Tap Play selected part to continue.");
    }

    private static void playVideoSelection(MainActivity act,
            VideoState st) {
        // Paused inside the selection: Play continues from there.
        if (st.paused && st.prepared && st.uri != null) {
            int pos = st.videoView.getCurrentPosition();
            if (pos >= st.playStartMs && pos < st.playEndMs) {
                st.paused = false;
                st.playingSelection = true;
                st.videoView.start();
                startVideoCheck(st);
                st.screen.announce("Playing again from "
                    + fmtSec(pos / 1000.0) + " seconds.");
                return;
            }
        }
        final double[] sel;
        try {
            sel = videoSelection(st);
        } catch (IllegalArgumentException e) {
            st.screen.err(e.getMessage());
            return;
        }
        if (!st.prepared) {
            st.pendingPlay = true;
            st.pendingStart = sel[0];
            st.pendingEnd = sel[1];
            st.screen.info("Preparing playback, please wait");
            return;
        }
        beginVideoSegment(st, sel[0], sel[1]);
    }

    private static void beginVideoSegment(final VideoState st,
            double startSec, double endSec) {
        stopVideoCheck(st);
        st.playStartMs = Math.round(startSec * 1000);
        st.playEndMs = Math.round(endSec * 1000);
        st.paused = false;
        st.playingSelection = true;
        try {
            st.videoView.seekTo((int) st.playStartMs);
            st.videoView.start();
        } catch (Exception e) {
            st.playingSelection = false;
            st.screen.err("This video could not be played.");
            return;
        }
        st.screen.announce("Playing from " + fmtSec(startSec)
            + " to " + fmtSec(endSec) + " seconds.");
        startVideoCheck(st);
    }

    private static void startVideoCheck(final VideoState st) {
        stopVideoCheck(st);
        Runnable check = new Runnable() {
            public void run() {
                if (!st.playingSelection) return;
                int pos = -1;
                try { pos = st.videoView.getCurrentPosition(); }
                catch (Exception ignored) {}
                if (pos >= st.playEndMs) {
                    st.playingSelection = false;
                    st.paused = false;
                    try { st.videoView.pause(); }
                    catch (Exception ignored) {}
                    st.screen.announce(
                        "Finished playing selected part.");
                    return;
                }
                st.handler.postDelayed(this, 100);
            }
        };
        st.stopCheck = check;
        st.handler.postDelayed(check, 100);
    }

    // ---------- clip list (saved in preferences) ----------

    private static void loadClips(MainActivity act, VideoState st) {
        st.clips.clear();
        try {
            String raw = ApiClient.pref(act, CLIPS_KEY);
            if (raw.isEmpty()) return;
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                Clip clip = new Clip();
                clip.uri = o.optString("uri", "");
                clip.name = o.optString("name", "video");
                clip.start = o.optDouble("start", 0);
                clip.end = o.optDouble("end", 0);
                if (!clip.uri.isEmpty() && clip.end > clip.start) {
                    st.clips.add(clip);
                }
            }
        } catch (Exception ignored) {
            st.clips.clear();
        }
    }

    private static void saveClips(MainActivity act, VideoState st) {
        try {
            JSONArray arr = new JSONArray();
            for (Clip clip : st.clips) {
                JSONObject o = new JSONObject();
                o.put("uri", clip.uri);
                o.put("name", clip.name);
                o.put("start", clip.start);
                o.put("end", clip.end);
                arr.put(o);
            }
            ApiClient.putPref(act, CLIPS_KEY, arr.toString());
        } catch (Exception ignored) {}
    }

    private static void addClip(MainActivity act, VideoState st) {
        final double[] sel;
        try {
            sel = videoSelection(st);
        } catch (IllegalArgumentException e) {
            st.screen.err(e.getMessage());
            return;
        }
        Clip clip = new Clip();
        clip.uri = st.uri.toString();
        clip.name = st.name;
        clip.start = sel[0];
        clip.end = sel[1];
        st.clips.add(clip);
        saveClips(act, st);
        renderClips(act, st);
        st.screen.ok("Clip " + st.clips.size() + " added, from "
            + fmtSec(sel[0]) + " to " + fmtSec(sel[1])
            + " seconds. Total " + st.clips.size()
            + (st.clips.size() == 1 ? " clip." : " clips."));
    }

    private static void renderClips(final MainActivity act,
            final VideoState st) {
        st.clipsBox.removeAllViews();
        st.clipsCount.setText("Clips, total " + st.clips.size()
            + (st.clips.size() == 1 ? " clip" : " clips"));
        if (st.clips.isEmpty()) {
            TextView none = Ui.lineText(act, "No clips yet.");
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
            p.topMargin = dp(act, 6);
            st.clipsBox.addView(none, p);
            return;
        }
        for (int i = 0; i < st.clips.size(); i++) {
            final int index = i;
            final Clip clip = st.clips.get(i);
            String label = "Clip " + (i + 1) + ", from "
                + fmtSec(clip.start) + " to " + fmtSec(clip.end)
                + " seconds, " + clip.name + ". Play";
            dynButton(act, st.clipsBox, label, new Ui.Action() {
                public void run() { playClip(act, st, clip); }
            });
            dynButton(act, st.clipsBox,
                "Delete clip " + (i + 1) + ", from "
                    + fmtSec(clip.start) + " to " + fmtSec(clip.end)
                    + " seconds",
                new Ui.Action() {
                    public void run() {
                        if (index < st.clips.size()) {
                            st.clips.remove(index);
                            saveClips(act, st);
                            renderClips(act, st);
                            st.screen.announce("Clip " + (index + 1)
                                + " deleted. Total "
                                + st.clips.size()
                                + (st.clips.size() == 1
                                    ? " clip." : " clips."));
                        }
                    }
                });
        }
        dynButton(act, st.clipsBox, "Delete all clips",
            new Ui.Action() {
                public void run() {
                    st.clips.clear();
                    saveClips(act, st);
                    renderClips(act, st);
                    st.screen.announce("All clips deleted.");
                }
            });
    }

    private static void playClip(MainActivity act, VideoState st,
            Clip clip) {
        if (st.uri != null && clip.uri.equals(st.uri.toString())
                && st.prepared) {
            beginVideoSegment(st, clip.start, clip.end);
            return;
        }
        loadVideo(act, st, Uri.parse(clip.uri), clip);
        st.screen.info("Loading clip from " + clip.name
            + ", please wait");
    }

    // ---------- frame capture ----------

    private static void captureFrame(final MainActivity act,
            final VideoState st) {
        if (st.uri == null) {
            st.screen.err("Pick a video file first.");
            return;
        }
        final Uri uri = st.uri;
        final long positionMs = st.prepared
            ? Math.max(0, st.videoView.getCurrentPosition()) : 0;
        String outName = sanitizeBase(st.name, "video") + "-frame.jpg";
        startExport(act, st,
            "Capturing frame at " + fmtSec(positionMs / 1000.0)
                + " seconds",
            outName, "image/jpeg", new ExportWork() {
                public File run(Progress progress) throws Exception {
                    MediaMetadataRetriever retriever =
                        new MediaMetadataRetriever();
                    try {
                        retriever.setDataSource(act, uri);
                        // OPTION_CLOSEST (exact frame) is Android 8+;
                        // older Android gets the nearest keyframe.
                        int option = Build.VERSION.SDK_INT >= 27
                            ? MediaMetadataRetriever.OPTION_CLOSEST
                            : MediaMetadataRetriever.OPTION_CLOSEST_SYNC;
                        Bitmap frame = retriever.getFrameAtTime(
                            positionMs * 1000, option);
                        if (frame == null) {
                            throw new ExportException(
                                "No picture could be taken from "
                                + "that part of the video. Play to "
                                + "another place and try again.");
                        }
                        File temp = tempFile(act, ".jpg");
                        OutputStream out = new FileOutputStream(temp);
                        boolean ok = frame.compress(
                            Bitmap.CompressFormat.JPEG, 92, out);
                        out.close();
                        frame.recycle();
                        if (!ok) {
                            temp.delete();
                            throw new ExportException(
                                "The frame picture could not "
                                + "be saved. Please try again.");
                        }
                        return temp;
                    } finally {
                        try { retriever.release(); }
                        catch (Exception ignored) {}
                    }
                }
            });
    }

    // ---------- MP4 export: trim and join ----------

    private static void exportVideoTrim(final MainActivity act,
            final VideoState st) {
        final double[] sel;
        try {
            sel = videoSelection(st);
        } catch (IllegalArgumentException e) {
            st.screen.err(e.getMessage());
            return;
        }
        final List<Clip> one = new ArrayList<Clip>();
        Clip clip = new Clip();
        clip.uri = st.uri.toString();
        clip.name = st.name;
        clip.start = sel[0];
        clip.end = sel[1];
        one.add(clip);
        final int rotation = st.rotation;
        String outName = sanitizeBase(st.name, "video") + "-trimmed.mp4";
        startExport(act, st, "Exporting trimmed video as MP4",
            outName, "video/mp4", new ExportWork() {
                public File run(Progress progress) throws Exception {
                    return copyClipsToMp4(act, st, one, rotation,
                        progress);
                }
            });
    }

    private static void exportJoinedClips(final MainActivity act,
            final VideoState st) {
        if (st.clips.size() < 2) {
            st.screen.err("Add at least 2 clips first, then export "
                + "them joined. Total " + st.clips.size()
                + (st.clips.size() == 1 ? " clip now." : " clips now."));
            return;
        }
        String firstUri = st.clips.get(0).uri;
        for (Clip clip : st.clips) {
            if (!firstUri.equals(clip.uri)) {
                st.screen.err("These clips come from different "
                    + "videos. Joining clips from different videos "
                    + "is not in this version yet. Clips from the "
                    + "same video can be joined.");
                return;
            }
        }
        final List<Clip> clips = new ArrayList<Clip>(st.clips);
        final int rotation = st.uri != null
            && firstUri.equals(st.uri.toString()) ? st.rotation : 0;
        String outName = sanitizeBase(clips.get(0).name, "video")
            + "-joined.mp4";
        startExport(act, st,
            "Exporting joined clips as MP4, total " + clips.size()
                + " clips",
            outName, "video/mp4", new ExportWork() {
                public File run(Progress progress) throws Exception {
                    return copyClipsToMp4(act, st, clips, rotation,
                        progress);
                }
            });
    }

    /**
     * Fast-copy one or more segments of the SAME source video into
     * one MP4, sequentially, with timestamp offsets so each clip
     * starts where the previous one ended. No re-encoding: the
     * video must be H.264/H.265/MPEG-4 and any audio AAC/AMR,
     * otherwise a plain error names the format. The first audio
     * track is used when there are several.
     */
    private static File copyClipsToMp4(MainActivity act, VideoState st,
            List<Clip> clips, int rotation, final Progress progress)
            throws Exception {
        Uri uri = Uri.parse(clips.get(0).uri);
        ExtractorHandle h = openExtractor(act, uri);
        File temp = null;
        MediaMuxer muxer = null;
        boolean muxerStarted = false;
        try {
            MediaExtractor ex = h.extractor;
            int videoTrack = findTrack(ex, "video/");
            if (videoTrack < 0) {
                throw new ExportException(
                    "No video was found in that file.");
            }
            MediaFormat videoFormat = ex.getTrackFormat(videoTrack);
            String videoMime = videoFormat.getString(MediaFormat.KEY_MIME);
            if (!muxableInMp4(videoMime)) {
                throw new ExportException("This video uses "
                    + codecWords(videoMime) + ", which cannot be "
                    + "copied into an MP4 file without re-encoding. "
                    + "MP4 export works for H.264 and H.265 "
                    + "videos. Preview, clips and frame capture "
                    + "still work.");
            }
            int audioTrack = findTrack(ex, "audio/");
            MediaFormat audioFormat = null;
            if (audioTrack >= 0) {
                audioFormat = ex.getTrackFormat(audioTrack);
                String audioMime =
                    audioFormat.getString(MediaFormat.KEY_MIME);
                if (!muxableInMp4(audioMime)) {
                    throw new ExportException("This video's sound "
                        + "uses " + codecWords(audioMime) + ", "
                        + "which cannot be copied into an MP4 "
                        + "file without re-encoding. MP4 export "
                        + "works when the sound is AAC.");
                }
            }
            ex.selectTrack(videoTrack);
            if (audioTrack >= 0) ex.selectTrack(audioTrack);
            temp = tempFile(act, ".mp4");
            muxer = new MediaMuxer(temp.getAbsolutePath(),
                MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            Map<Integer, Integer> trackMap =
                new HashMap<Integer, Integer>();
            try {
                trackMap.put(Integer.valueOf(videoTrack),
                    Integer.valueOf(muxer.addTrack(videoFormat)));
                if (audioTrack >= 0) {
                    trackMap.put(Integer.valueOf(audioTrack),
                        Integer.valueOf(muxer.addTrack(audioFormat)));
                }
            } catch (RuntimeException e) {
                throw new ExportException("This phone cannot copy "
                    + codecWords(videoMime) + " into an MP4 file "
                    + "without re-encoding. Preview, clips and "
                    + "frame capture still work.");
            }
            int useRotation = rotation;
            MediaMetadataRetriever retriever =
                new MediaMetadataRetriever();
            try {
                retriever.setDataSource(act, uri);
                String rot = retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION);
                if (rot != null) useRotation = Integer.parseInt(rot);
            } catch (Exception ignored) {
            } finally {
                try { retriever.release(); } catch (Exception ignored) {}
            }
            if (useRotation == 90 || useRotation == 180
                    || useRotation == 270) {
                try { muxer.setOrientationHint(useRotation); }
                catch (Exception ignored) {}
            }
            muxer.start();
            muxerStarted = true;
            double totalSec = 0;
            for (Clip clip : clips) totalSec += clip.end - clip.start;
            final double totalSecFinal = totalSec;
            double doneSec = 0;
            long baseUs = 0;
            int totalSamples = 0;
            for (Clip clip : clips) {
                final double clipStartDone = doneSec;
                final double clipLen = clip.end - clip.start;
                Progress segmentProgress = progress == null ? null
                    : new Progress() {
                        public void onProgress(int percent) {
                            if (totalSecFinal > 0) {
                                progress.onProgress((int) Math.max(0,
                                    Math.min(100,
                                        (clipStartDone
                                            + clipLen * percent / 100.0)
                                            * 100 / totalSecFinal)));
                            }
                        }
                    };
                long startUs = Math.round(clip.start * 1000000);
                long endUs = Math.round(clip.end * 1000000);
                SegmentResult result = copySegment(ex, muxer, trackMap,
                    startUs, endUs, baseUs, st, segmentProgress);
                if (result.samples == 0) {
                    throw new ExportException(
                        "No video was found in the part from "
                        + fmtSec(clip.start) + " to "
                        + fmtSec(clip.end) + " seconds. Check the "
                        + "trim start and end.");
                }
                totalSamples += result.samples;
                // Next clip starts where this one ended. The
                // segment may have begun at an earlier keyframe,
                // so its real length is end minus actual start.
                long actualStartUs = result.firstSampleUs >= 0
                    ? result.firstSampleUs : startUs;
                baseUs += Math.max(0, endUs - actualStartUs);
                doneSec += clipLen;
            }
            if (totalSamples == 0) {
                throw new ExportException(
                    "No video was found in that part of the file.");
            }
            muxer.stop();
            muxerStarted = false;
            File done = temp;
            temp = null;
            return done;
        } finally {
            if (muxer != null) {
                if (muxerStarted) {
                    try { muxer.stop(); } catch (Exception ignored) {}
                }
                try { muxer.release(); } catch (Exception ignored) {}
            }
            if (temp != null) temp.delete();
            h.close();
        }
    }
}
