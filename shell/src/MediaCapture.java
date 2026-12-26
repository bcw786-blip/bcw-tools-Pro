package __PACKAGE__;

import android.Manifest;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.CaptureResult;
import android.hardware.camera2.TotalCaptureResult;
import android.hardware.camera2.params.Face;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.FaceDetector;
import android.media.Image;
import android.media.ImageReader;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.Vibrator;
import android.provider.MediaStore;
import android.util.Range;
import android.util.Size;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.face.FaceDetection;
import com.google.mlkit.vision.face.FaceDetectorOptions;

/**
 * BCW Jumbo Media Editor capture screens (owner orders
 * 2026-12-26, local hold): audio recording, video recording
 * and selfie/photo capture, all inside the Media Editor.
 *
 * Settings are chosen BEFORE recording and remembered as the
 * setup for next time (SharedPreferences "bcw_media_capture"),
 * with named presets. Every control here is real: choices the
 * phone cannot do are not offered, or say so plainly.
 *
 * Face guidance (owner decision 2026-12-26): Google ML Kit
 * bundled face detection 16.1.7 is the first choice in the
 * public app. The model ships inside the APK, so detection
 * is fully offline and on-device with no Play Services
 * download; the photo/face itself is not sent to Google.
 * ML Kit does send Google technical usage/performance
 * metrics, and its terms require telling members: the
 * camera screen and the Urdu Media Editor guide say so.
 * If ML Kit cannot run on a phone (or in BCW Admin, which
 * ships no ML Kit and has no camera entry), guidance falls
 * back to the camera hardware's own face detection
 * (Camera2 STATISTICS_FACES), and if the phone has none,
 * Android's built-in android.media.FaceDetector on a small
 * downscaled frame, so guidance never just disappears.
 *
 * Screen-reader protection while recording: guidance speech
 * is suppressed during recording by default (vibration cues
 * instead), because the reader voice would be recorded.
 * Earphone speech is offered when earphones are connected,
 * and "speech anyway" is an explicit user choice.
 *
 * Central-worker entry points:
 *   MediaCapture.audioRecordingScreen(act)
 *   MediaCapture.videoRecordingScreen(act)
 *   MediaCapture.selfiePhotoScreen(act)
 *   MediaCapture.photoCaptureScreen(act)
 *   ... each also with a CaptureCallback overload; without
 *   a callback the captured file opens in the matching
 *   MediaEditors interface.
 */
public final class MediaCapture {
    private MediaCapture() {}

    /** kind is "audio", "video" or "photo". */
    public interface CaptureCallback {
        void onCaptured(Uri uri, String name, String kind);
    }

    private static final String PREFS = "bcw_media_capture";

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
    private static int prefInt(Context ctx, String key, int def) {
        return prefs(ctx).getInt(key, def);
    }
    private static boolean prefBool(Context ctx, String key,
            boolean def) {
        return prefs(ctx).getBoolean(key, def);
    }
    private static String prefStr(Context ctx, String key,
            String def) {
        String v = prefs(ctx).getString(key, def);
        return v == null ? def : v;
    }
    private static void saveInt(Context ctx, String key, int v) {
        prefs(ctx).edit().putInt(key, v).apply();
    }
    private static void saveBool(Context ctx, String key,
            boolean v) {
        prefs(ctx).edit().putBoolean(key, v).apply();
    }
    private static void saveStr(Context ctx, String key, String v) {
        prefs(ctx).edit().putString(key, v).apply();
    }

    // ---------- shared helpers ----------

    private static boolean granted(MainActivity act, String perm) {
        return act.checkSelfPermission(perm)
            == PackageManager.PERMISSION_GRANTED;
    }

    private static void vibrate(MainActivity act, long[] pattern) {
        if (!prefBool(act, "vibration_cues", true)) return;
        try {
            Vibrator v = (Vibrator) act.getSystemService(
                Context.VIBRATOR_SERVICE);
            if (v == null || !v.hasVibrator()) return;
            if (Build.VERSION.SDK_INT >= 26) {
                v.vibrate(android.os.VibrationEffect.createWaveform(
                    pattern, -1));
            } else {
                v.vibrate(pattern, -1);
            }
        } catch (Exception ignored) {}
    }
    private static final long[] VIB_START = {0, 220};
    private static final long[] VIB_PAUSE = {0, 80, 80, 80};
    private static final long[] VIB_STOP = {0, 120, 80, 120, 80, 320};
    private static final long[] VIB_CENTRED = {0, 60, 60, 60};
    private static final long[] VIB_CAPTURE = {0, 160};
    private static final long[] VIB_TICK = {0, 50};

    /** Earphones/headset/USB/Bluetooth output connected? */
    static boolean earphonesConnected(MainActivity act) {
        try {
            AudioManager am = (AudioManager) act.getSystemService(
                Context.AUDIO_SERVICE);
            if (am == null) return false;
            AudioDeviceInfo[] outs =
                am.getDevices(AudioManager.GET_DEVICES_OUTPUTS);
            for (AudioDeviceInfo d : outs) {
                int t = d.getType();
                if (t == AudioDeviceInfo.TYPE_WIRED_HEADSET
                        || t == AudioDeviceInfo.TYPE_WIRED_HEADPHONES
                        || t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                        || t == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                        || t == AudioDeviceInfo.TYPE_USB_HEADSET
                        || t == AudioDeviceInfo.TYPE_USB_DEVICE
                        || t == AudioDeviceInfo.TYPE_HEARING_AID
                        || (Build.VERSION.SDK_INT >= 31
                            && t == 26 /* TYPE_BLE_HEADSET */)) {
                    return true;
                }
            }
        } catch (Exception ignored) {}
        return false;
    }

    private static String inputDeviceLabel(AudioDeviceInfo d) {
        String name = "";
        try {
            CharSequence p = d.getProductName();
            if (p != null) name = p.toString().trim();
        } catch (Exception ignored) {}
        String kind;
        switch (d.getType()) {
            case AudioDeviceInfo.TYPE_BUILTIN_MIC:
                kind = "Phone microphone"; break;
            case AudioDeviceInfo.TYPE_WIRED_HEADSET:
                kind = "Wired headset microphone"; break;
            case AudioDeviceInfo.TYPE_USB_HEADSET:
                kind = "USB-C headset microphone"; break;
            case AudioDeviceInfo.TYPE_USB_DEVICE:
                kind = "USB microphone"; break;
            case AudioDeviceInfo.TYPE_BLUETOOTH_SCO:
                kind = "Bluetooth headset microphone (lower quality)";
                break;
            default:
                kind = "Microphone type " + d.getType(); break;
        }
        return name.isEmpty() || kind.contains(name)
            ? kind : kind + ", " + name;
    }

    /** Input devices the member can really choose (API 28+
     *  setPreferredDevice). Empty before API 28: no choice is
     *  offered then, Android routes the microphone itself. */
    private static List<AudioDeviceInfo> inputDevices(
            MainActivity act) {
        List<AudioDeviceInfo> out = new ArrayList<AudioDeviceInfo>();
        if (Build.VERSION.SDK_INT < 28) return out;
        try {
            AudioManager am = (AudioManager) act.getSystemService(
                Context.AUDIO_SERVICE);
            if (am == null) return out;
            for (AudioDeviceInfo d : am.getDevices(
                    AudioManager.GET_DEVICES_INPUTS)) {
                int t = d.getType();
                if (t == AudioDeviceInfo.TYPE_BUILTIN_MIC
                        || t == AudioDeviceInfo.TYPE_WIRED_HEADSET
                        || t == AudioDeviceInfo.TYPE_USB_HEADSET
                        || t == AudioDeviceInfo.TYPE_USB_DEVICE
                        || t == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
                    out.add(d);
                }
            }
        } catch (Exception ignored) {}
        return out;
    }

    private static AudioDeviceInfo chosenInput(MainActivity act,
            int wantedType) {
        if (wantedType < 0) return null;
        for (AudioDeviceInfo d : inputDevices(act)) {
            if (d.getType() == wantedType) return d;
        }
        return null;
    }

    private static String stampName(String prefix, String ext) {
        String p = prefix == null ? "" : prefix.trim()
            .replaceAll("[^A-Za-z0-9 _-]", "").trim();
        if (p.isEmpty()) p = "BCW";
        String ts = new SimpleDateFormat("yyyyMMdd-HHmmss",
            Locale.US).format(new Date());
        return p + " " + ts + ext;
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
        return new File(dir,
            base + "-" + System.currentTimeMillis() + ext);
    }

    private static void copyFile(File from, OutputStream out)
            throws Exception {
        InputStream in = new FileInputStream(from);
        try {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        } finally {
            in.close();
        }
    }

    static final class Published {
        Uri uri;
        String name;
        String location;
    }

    /**
     * Move a finished capture to the chosen place.
     * place: 0 = BCW app folder (private), 1 = public media
     * folder for the kind (Music/Movies/Pictures, in a BCW
     * subfolder), 2 = Downloads. Android 10+ uses MediaStore
     * (no permission); older Android uses the public folder
     * only when storage permission is already granted, else
     * the app folder, and says so in the location words.
     */
    static Published publish(MainActivity act, File temp,
            String displayName, String mime, int place,
            String kind) throws Exception {
        Published out = new Published();
        out.name = displayName;
        if (place == 0) {
            File dir = new File(act.getFilesDir(),
                "recordings");
            if (!dir.exists()) dir.mkdirs();
            File dest = uniqueFile(dir, displayName);
            OutputStream os = new FileOutputStream(dest);
            try { copyFile(temp, os); } finally { os.close(); }
            out.uri = Uri.fromFile(dest);
            out.name = dest.getName();
            out.location = "the BCW app folder on this phone";
            temp.delete();
            return out;
        }
        String publicDir = "audio".equals(kind)
            ? Environment.DIRECTORY_MUSIC
            : "video".equals(kind) ? Environment.DIRECTORY_MOVIES
            : Environment.DIRECTORY_PICTURES;
        if (Build.VERSION.SDK_INT >= 29) {
            Uri collection = place == 2
                ? MediaStore.Downloads.EXTERNAL_CONTENT_URI
                : "audio".equals(kind)
                    ? MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                    : "video".equals(kind)
                        ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                        : MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME,
                displayName);
            values.put(MediaStore.MediaColumns.MIME_TYPE, mime);
            values.put(MediaStore.MediaColumns.RELATIVE_PATH,
                place == 2 ? Environment.DIRECTORY_DOWNLOADS
                    : publicDir + "/BCW");
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri uri = act.getContentResolver().insert(
                collection, values);
            if (uri == null) {
                throw new Exception("save failed");
            }
            try {
                OutputStream os =
                    act.getContentResolver().openOutputStream(uri);
                if (os == null) throw new Exception("no stream");
                try { copyFile(temp, os); } finally { os.close(); }
                ContentValues done = new ContentValues();
                done.put(MediaStore.MediaColumns.IS_PENDING, 0);
                act.getContentResolver().update(uri, done,
                    null, null);
            } catch (Exception e) {
                try {
                    act.getContentResolver().delete(uri, null, null);
                } catch (Exception ignored) {}
                throw e;
            }
            out.uri = uri;
            out.location = place == 2 ? "Downloads"
                : publicDir + " folder, BCW subfolder";
            temp.delete();
            return out;
        }
        File dir;
        if (granted(act,
                "android.permission.WRITE_EXTERNAL_STORAGE")) {
            File base = Environment
                .getExternalStoragePublicDirectory(
                    place == 2 ? Environment.DIRECTORY_DOWNLOADS
                        : publicDir);
            dir = place == 2 ? base : new File(base, "BCW");
            out.location = place == 2 ? "Downloads"
                : publicDir + " folder, BCW subfolder";
        } else {
            dir = new File(act.getFilesDir(), "recordings");
            out.location = "the BCW app folder on this phone, "
                + "because storage permission is not allowed";
        }
        if (!dir.exists()) dir.mkdirs();
        File dest = uniqueFile(dir, displayName);
        OutputStream os = new FileOutputStream(dest);
        try { copyFile(temp, os); } finally { os.close(); }
        out.uri = Uri.fromFile(dest);
        out.name = dest.getName();
        temp.delete();
        return out;
    }

    private static String fmtTime(long ms) {
        long s = ms / 1000;
        return String.format(Locale.US, "%d minutes %02d seconds",
            s / 60, s % 60);
    }
    private static String fmtClock(long ms) {
        long s = ms / 1000;
        return String.format(Locale.US, "%02d:%02d", s / 60, s % 60);
    }

    private static Spinner choiceSpinner(Ui.Screen screen,
            String label, String[] options, int selected,
            final java.util.function.IntConsumer onChange) {
        final int[] last = {selected};
        Spinner sp = NativeTools.spinner(screen, label, options,
            new android.widget.AdapterView
                .OnItemSelectedListener() {
                public void onItemSelected(
                        android.widget.AdapterView<?> parent,
                        View view, int position, long id) {
                    // The spinner fires once for its initial
                    // selection; that is not a user change and
                    // must not announce or rebuild anything.
                    if (position == last[0]) return;
                    last[0] = position;
                    if (onChange != null) onChange.accept(position);
                }
                public void onNothingSelected(
                        android.widget.AdapterView<?> parent) {}
            });
        if (selected >= 0 && selected < options.length) {
            sp.setSelection(selected);
        }
        return sp;
    }

    private static void keepScreenOn(MainActivity act, boolean on) {
        try {
            if (on) {
                act.getWindow().addFlags(
                    WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            } else {
                act.getWindow().clearFlags(
                    WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            }
        } catch (Exception ignored) {}
    }

    private static void deliver(final MainActivity act,
            final CaptureCallback cb, final Published pub,
            final String kind) {
        if (cb != null) {
            cb.onCaptured(pub.uri, pub.name, kind);
            return;
        }
        // Default: open the capture in the matching editor.
        act.navShow(new Ui.Factory() {
            public Ui.Screen create() {
                if ("video".equals(kind)) {
                    return MediaEditors.videoEditorWith(act, pub.uri);
                }
                if ("photo".equals(kind)) {
                    return PictureEditor.pictureEditorWith(
                        act, pub.uri);
                }
                return MediaEditors.audioEditorWith(act, pub.uri);
            }
        });
    }

    // ================= audio recording =================

    public static Ui.Screen audioRecordingScreen(
            final MainActivity act) {
        return audioRecordingScreen(act, null);
    }

    public static Ui.Screen audioRecordingScreen(
            final MainActivity act, final CaptureCallback cb) {
        final AudioRec rec = new AudioRec(act, cb);
        return rec.build();
    }

    private static final String[] AUDIO_FORMATS = {
        "M4A, AAC (small, good quality)",
        "WAV, uncompressed PCM (largest, studio quality)",
        "AMR-WB voice (smallest, voice only)",
        "OGG, Opus (small, Android 10 and newer phones)"
    };
    private static final String[] AUDIO_RATES = {
        "8000 Hz", "16000 Hz", "22050 Hz", "32000 Hz",
        "44100 Hz", "48000 Hz"
    };
    private static final int[] AUDIO_RATE_VALUES = {
        8000, 16000, 22050, 32000, 44100, 48000
    };
    private static final String[] AUDIO_BITRATES = {
        "32 kbps", "64 kbps", "96 kbps", "128 kbps",
        "192 kbps", "256 kbps", "320 kbps"
    };
    private static final int[] AUDIO_BITRATE_VALUES = {
        32000, 64000, 96000, 128000, 192000, 256000, 320000
    };
    private static final String[] AUDIO_SOURCES = {
        "Microphone (normal)",
        "Voice recognition (clearer voice, less background)",
        "Camcorder microphone (for video-style sound)",
        "Unprocessed (raw, no phone processing, if supported)",
        "Voice communication (call-style noise reduction)"
    };
    private static final int[] AUDIO_SOURCE_VALUES = {
        MediaRecorder.AudioSource.MIC,
        MediaRecorder.AudioSource.VOICE_RECOGNITION,
        MediaRecorder.AudioSource.CAMCORDER,
        MediaRecorder.AudioSource.UNPROCESSED,
        MediaRecorder.AudioSource.VOICE_COMMUNICATION
    };
    private static final String[] COUNTDOWNS = {
        "No countdown", "3 seconds", "5 seconds", "10 seconds"
    };
    private static final int[] COUNTDOWN_VALUES = {0, 3, 5, 10};
    private static final String[] MAX_DURATIONS = {
        "No limit", "1 minute", "5 minutes", "15 minutes",
        "30 minutes", "60 minutes"
    };
    private static final int[] MAX_DURATION_VALUES = {
        0, 1, 5, 15, 30, 60
    };
    private static final String[] SAVE_PLACES_AUDIO = {
        "BCW app folder (private, then edit in BCW)",
        "Music folder, BCW subfolder",
        "Downloads folder"
    };
    private static final String[] GUIDANCE_MODES = {
        "Vibration only during recording (reader voice is "
            + "not recorded)",
        "Speech in earphones during recording",
        "Speech anyway (reader voice will be recorded)"
    };

    private static final class AudioRec {
        final MainActivity act;
        final CaptureCallback cb;
        Ui.Screen screen;
        TextView statusLine;
        TextView levelLine;
        Button mainBtn;
        Button pauseBtn;
        EditText nameField;
        final Handler handler = new Handler(Looper.getMainLooper());

        MediaRecorder recorder;
        AudioRecord wavRecord;
        Thread wavThread;
        volatile boolean wavWriting;
        volatile boolean wavPaused;
        volatile long wavBytes;
        volatile int wavLevel;
        File tempFile;
        boolean recording;
        boolean paused;
        boolean countingDown;
        long startedAt;
        long pausedTotal;
        long pauseBegan;
        Runnable ticker;
        int formatIdx, rateIdx, bitrateIdx, sourceIdx;
        int channelsIdx, countdownIdx, maxIdx, placeIdx;
        int guidanceIdx, inputType;

        AudioRec(MainActivity act, CaptureCallback cb) {
            this.act = act;
            this.cb = cb;
            formatIdx = prefInt(act, "audio_format", 0);
            rateIdx = prefInt(act, "audio_rate", 5);
            bitrateIdx = prefInt(act, "audio_bitrate", 4);
            sourceIdx = prefInt(act, "audio_source", 0);
            channelsIdx = prefInt(act, "audio_channels", 0);
            countdownIdx = prefInt(act, "countdown", 1);
            maxIdx = prefInt(act, "audio_max", 0);
            placeIdx = prefInt(act, "audio_place", 0);
            guidanceIdx = prefInt(act, "guidance_mode", 0);
            inputType = prefInt(act, "input_type", -1);
        }

        Ui.Screen build() {
            screen = new Ui.Screen(act, "Record audio");
            NativeTools.backButton(screen);
            screen.hint("Choose your settings first. They are "
                + "remembered for next time. Start and Stop "
                + "stay fixed at the bottom of the screen.");
            statusLine = screen.line(earphonesConnected(act)
                ? "Earphones are connected. Guidance speech "
                    + "will not be recorded through the speaker."
                : "No earphones connected. During recording, "
                    + "vibration cues are used so the screen "
                    + "reader voice is not recorded. Earphones "
                    + "or a USB-C headset microphone give the "
                    + "cleanest recording.");
            levelLine = screen.line("Not recording.");
            screen.placeStatus();

            screen.subheading("Presets");
            screen.button("Preset: clear voice, M4A 48 kHz",
                new Ui.Action() { public void run() {
                    applyPreset(0, 5, 3, 1, 0,
                        "Clear voice preset applied and "
                        + "remembered.");
                }});
            screen.button("Preset: studio WAV, 48 kHz stereo",
                new Ui.Action() { public void run() {
                    applyPreset(1, 5, 6, 3, 1,
                        "Studio WAV preset applied and "
                        + "remembered. WAV files are large, "
                        + "about 11 MB per minute in stereo.");
                }});
            screen.button("Preset: small size voice note",
                new Ui.Action() { public void run() {
                    applyPreset(0, 1, 1, 1, 0,
                        "Small size preset applied and "
                        + "remembered.");
                }});
            screen.button("Preset: music, M4A 320 kbps stereo",
                new Ui.Action() { public void run() {
                    applyPreset(0, 5, 6, 0, 1,
                        "Music preset applied and remembered.");
                }});

            screen.subheading("Recording settings");
            choiceSpinner(screen, "Format", AUDIO_FORMATS,
                formatIdx, new java.util.function.IntConsumer() {
                    public void accept(int v) {
                        formatIdx = v;
                        saveInt(act, "audio_format", v);
                        if (v == 3 && Build.VERSION.SDK_INT < 29) {
                            screen.info("OGG Opus needs Android "
                                + "10 or newer. On this phone, "
                                + "M4A will be recorded instead.");
                        }
                        if (v == 2) {
                            screen.info("AMR-WB is voice only: "
                                + "mono, 16000 Hz, whatever the "
                                + "other settings say.");
                        }
                    }});
            choiceSpinner(screen, "Sample rate", AUDIO_RATES,
                rateIdx, new java.util.function.IntConsumer() {
                    public void accept(int v) {
                        rateIdx = v; saveInt(act, "audio_rate", v);
                    }});
            choiceSpinner(screen, "Bitrate, for M4A and OGG",
                AUDIO_BITRATES, bitrateIdx,
                new java.util.function.IntConsumer() {
                    public void accept(int v) {
                        bitrateIdx = v;
                        saveInt(act, "audio_bitrate", v);
                    }});
            choiceSpinner(screen, "Channels",
                new String[]{"Mono, 1 channel",
                    "Stereo, 2 channels"}, channelsIdx,
                new java.util.function.IntConsumer() {
                    public void accept(int v) {
                        channelsIdx = v;
                        saveInt(act, "audio_channels", v);
                    }});
            choiceSpinner(screen, "Microphone processing",
                AUDIO_SOURCES, sourceIdx,
                new java.util.function.IntConsumer() {
                    public void accept(int v) {
                        sourceIdx = v;
                        saveInt(act, "audio_source", v);
                    }});
            addInputChoice(screen);
            choiceSpinner(screen, "Countdown before recording",
                COUNTDOWNS, countdownIdx,
                new java.util.function.IntConsumer() {
                    public void accept(int v) {
                        countdownIdx = v;
                        saveInt(act, "countdown", v);
                    }});
            choiceSpinner(screen, "Stop automatically after",
                MAX_DURATIONS, maxIdx,
                new java.util.function.IntConsumer() {
                    public void accept(int v) {
                        maxIdx = v; saveInt(act, "audio_max", v);
                    }});
            nameField = screen.field("File name starts with",
                Ui.INPUT_TEXT,
                "The date and time are added automatically.");
            nameField.setText(prefStr(act, "audio_prefix", "BCW"));
            choiceSpinner(screen, "Save recording in",
                SAVE_PLACES_AUDIO, placeIdx,
                new java.util.function.IntConsumer() {
                    public void accept(int v) {
                        placeIdx = v;
                        saveInt(act, "audio_place", v);
                    }});
            screen.subheading("Reader voice protection");
            choiceSpinner(screen, "Guidance during recording",
                GUIDANCE_MODES, guidanceIdx,
                new java.util.function.IntConsumer() {
                    public void accept(int v) {
                        guidanceIdx = v;
                        saveInt(act, "guidance_mode", v);
                        if (v == 1 && !earphonesConnected(act)) {
                            screen.info("No earphones are "
                                + "connected now, so vibration "
                                + "will be used until earphones "
                                + "are connected.");
                        }
                    }});
            final CheckBox vib = screen.check(
                "Vibration cues for start, pause and stop",
                prefBool(act, "vibration_cues", true));
            vib.setOnCheckedChangeListener(
                new android.widget.CompoundButton
                    .OnCheckedChangeListener() {
                    public void onCheckedChanged(
                            android.widget.CompoundButton b,
                            boolean checked) {
                        saveBool(act, "vibration_cues", checked);
                    }});
            screen.hint("Vibration can be heard faintly in a "
                + "quiet recording. Turn it off for studio "
                + "silence, and use the fixed bottom buttons "
                + "by touch position instead.");
            NativeTools.backButton(screen);

            // Fixed bottom controls, like Voice Room.
            LinearLayout bar = Ui.barRow(act);
            mainBtn = Ui.barButton(act, "Start recording",
                new Ui.Action() { public void run() {
                    if (recording) stopAndSave();
                    else if (!countingDown) beginCountdown();
                }});
            pauseBtn = Ui.barButton(act, "Pause recording",
                new Ui.Action() { public void run() {
                    togglePause();
                }});
            pauseBtn.setEnabled(false);
            bar.addView(mainBtn, Ui.barParams(act, 1.4f));
            bar.addView(pauseBtn, Ui.barParams(act, 1f));
            screen.bottomBar = bar;

            screen.onHide = new Runnable() {
                public void run() {
                    countingDown = false;
                    handler.removeCallbacksAndMessages(null);
                    if (recording) stopAndSave();
                    keepScreenOn(act, false);
                }};
            return screen;
        }

        void addInputChoice(Ui.Screen screen) {
            final List<AudioDeviceInfo> inputs =
                inputDevices(act);
            if (inputs.size() < 2) {
                screen.hint(inputs.size() == 1
                    ? "Microphone: "
                        + inputDeviceLabel(inputs.get(0))
                        + ". Connect a wired, USB-C or Bluetooth "
                        + "headset to choose another microphone."
                    : "Microphone: Android chooses the "
                        + "microphone on this phone. A wired or "
                        + "USB-C headset microphone is used "
                        + "automatically when connected.");
                return;
            }
            String[] labels = new String[inputs.size() + 1];
            labels[0] = "Automatic, Android chooses";
            int selected = 0;
            for (int i = 0; i < inputs.size(); i++) {
                labels[i + 1] = inputDeviceLabel(inputs.get(i));
                if (inputs.get(i).getType() == inputType) {
                    selected = i + 1;
                }
            }
            choiceSpinner(screen, "Microphone device", labels,
                selected, new java.util.function.IntConsumer() {
                    public void accept(int v) {
                        inputType = v == 0 ? -1
                            : inputs.get(v - 1).getType();
                        saveInt(act, "input_type", inputType);
                    }});
        }

        void applyPreset(int format, int rate, int bitrate,
                int source, int channels, String message) {
            formatIdx = format; rateIdx = rate;
            bitrateIdx = bitrate; sourceIdx = source;
            channelsIdx = channels;
            saveInt(act, "audio_format", format);
            saveInt(act, "audio_rate", rate);
            saveInt(act, "audio_bitrate", bitrate);
            saveInt(act, "audio_source", source);
            saveInt(act, "audio_channels", channels);
            // Rebuild so every spinner speaks the new value.
            final Ui.Screen fresh = new AudioRec(act, cb).build();
            act.replaceCurrent(fresh);
            fresh.ok(message);
        }

        void beginCountdown() {
            if (!granted(act, Manifest.permission.RECORD_AUDIO)) {
                act.requestNativePermission(
                    Manifest.permission.RECORD_AUDIO,
                    new Runnable() { public void run() {
                        if (granted(act,
                                Manifest.permission.RECORD_AUDIO)) {
                            beginCountdown();
                        } else {
                            screen.err("Microphone permission "
                                + "is not allowed, so recording "
                                + "cannot start. Allow Microphone "
                                + "for BCW Tools Pro in Android "
                                + "Settings, Apps, Permissions.");
                        }
                    }});
                return;
            }
            saveStr(act, "audio_prefix",
                nameField.getText() == null ? "BCW"
                    : nameField.getText().toString());
            int seconds = COUNTDOWN_VALUES[countdownIdx];
            if (seconds <= 0) {
                startRecording();
                return;
            }
            countingDown = true;
            Ui.relabel(mainBtn, "Cancel countdown");
            final int[] left = {seconds};
            final Runnable tick = new Runnable() {
                public void run() {
                    if (!countingDown) return;
                    if (left[0] <= 0) {
                        countingDown = false;
                        // Short silence so the last spoken
                        // number is not recorded.
                        handler.postDelayed(new Runnable() {
                            public void run() { startRecording(); }
                        }, 450);
                        return;
                    }
                    statusLine.setText("Recording starts in "
                        + left[0] + " seconds.");
                    screen.announce("Recording starts in "
                        + left[0]);
                    vibrate(act, VIB_TICK);
                    left[0]--;
                    handler.postDelayed(this, 1000);
                }};
            tick.run();
            // Cancel is the main button while counting down.
            mainBtn.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    Ui.activate(v, new Ui.Action() {
                        public void run() {
                            if (countingDown) {
                                countingDown = false;
                                handler.removeCallbacksAndMessages(
                                    null);
                                Ui.relabel(mainBtn,
                                    "Start recording");
                                screen.info("Countdown "
                                    + "cancelled. Nothing was "
                                    + "recorded.");
                            } else if (recording) {
                                stopAndSave();
                            } else {
                                beginCountdown();
                            }
                        }});
                }});
        }

        void startRecording() {
            try {
                int format = formatIdx;
                if (format == 3 && Build.VERSION.SDK_INT < 29) {
                    format = 0;
                }
                String ext = format == 1 ? ".wav"
                    : format == 2 ? ".amr"
                    : format == 3 ? ".ogg" : ".m4a";
                tempFile = File.createTempFile("bcw-rec-",
                    ext, act.getCacheDir());
                int rate = AUDIO_RATE_VALUES[rateIdx];
                int channels = channelsIdx == 1 ? 2 : 1;
                int source = AUDIO_SOURCE_VALUES[sourceIdx];
                if (format == 1) {
                    startWav(rate, channels, source);
                } else {
                    recorder = new MediaRecorder();
                    recorder.setAudioSource(source);
                    if (format == 2) {
                        recorder.setOutputFormat(
                            MediaRecorder.OutputFormat.AMR_WB);
                        recorder.setAudioEncoder(
                            MediaRecorder.AudioEncoder.AMR_WB);
                        recorder.setAudioSamplingRate(16000);
                        recorder.setAudioChannels(1);
                        recorder.setAudioEncodingBitRate(23850);
                    } else if (format == 3) {
                        recorder.setOutputFormat(
                            MediaRecorder.OutputFormat.OGG);
                        recorder.setAudioEncoder(
                            MediaRecorder.AudioEncoder.OPUS);
                        recorder.setAudioSamplingRate(rate);
                        recorder.setAudioChannels(channels);
                        recorder.setAudioEncodingBitRate(
                            AUDIO_BITRATE_VALUES[bitrateIdx]);
                    } else {
                        recorder.setOutputFormat(
                            MediaRecorder.OutputFormat.MPEG_4);
                        recorder.setAudioEncoder(
                            MediaRecorder.AudioEncoder.AAC);
                        recorder.setAudioSamplingRate(rate);
                        recorder.setAudioChannels(channels);
                        recorder.setAudioEncodingBitRate(
                            AUDIO_BITRATE_VALUES[bitrateIdx]);
                    }
                    recorder.setOutputFile(
                        tempFile.getAbsolutePath());
                    AudioDeviceInfo pref =
                        chosenInput(act,
                            prefInt(act, "input_type", -1));
                    if (pref != null
                            && Build.VERSION.SDK_INT >= 28) {
                        try {
                            recorder.setPreferredDevice(pref);
                        } catch (Exception ignored) {}
                    }
                    recorder.prepare();
                    recorder.start();
                }
                recording = true;
                paused = false;
                startedAt = System.currentTimeMillis();
                pausedTotal = 0;
                keepScreenOn(act, true);
                Ui.relabel(mainBtn, "Stop and save recording");
                pauseBtn.setEnabled(true);
                Ui.relabel(pauseBtn, "Pause recording");
                statusLine.setText("Recording. Guidance speech "
                    + "is held back so it is not recorded. "
                    + "Stop and Pause are fixed at the bottom.");
                vibrate(act, VIB_START);
                startTicker();
            } catch (Exception e) {
                cleanupRecorder();
                screen.err("Recording could not start. "
                    + "Another app may be using the microphone, "
                    + "or this phone does not support the "
                    + "chosen format and sample rate together. "
                    + "Try the clear voice preset.");
            }
        }

        void startWav(final int rate, final int channels,
                int source) throws Exception {
            int channelMask = channels == 2
                ? AudioFormat.CHANNEL_IN_STEREO
                : AudioFormat.CHANNEL_IN_MONO;
            int minBuf = AudioRecord.getMinBufferSize(rate,
                channelMask, AudioFormat.ENCODING_PCM_16BIT);
            if (minBuf <= 0) throw new Exception("no buffer");
            wavRecord = new AudioRecord(source, rate, channelMask,
                AudioFormat.ENCODING_PCM_16BIT,
                Math.max(minBuf, rate));
            if (wavRecord.getState()
                    != AudioRecord.STATE_INITIALIZED) {
                // Unprocessed is not on every phone: fall back
                // to the normal microphone and say so later.
                wavRecord.release();
                wavRecord = new AudioRecord(
                    MediaRecorder.AudioSource.MIC, rate,
                    channelMask, AudioFormat.ENCODING_PCM_16BIT,
                    Math.max(minBuf, rate));
                if (wavRecord.getState()
                        != AudioRecord.STATE_INITIALIZED) {
                    throw new Exception("mic unavailable");
                }
            }
            AudioDeviceInfo pref = chosenInput(act, inputType);
            if (pref != null && Build.VERSION.SDK_INT >= 28) {
                try { wavRecord.setPreferredDevice(pref); }
                catch (Exception ignored) {}
            }
            final RandomAccessFile out =
                new RandomAccessFile(tempFile, "rw");
            out.write(new byte[44]); // WAV header, patched later
            wavBytes = 0;
            wavWriting = true;
            wavPaused = false;
            wavRecord.startRecording();
            wavThread = new Thread(new Runnable() {
                public void run() {
                    byte[] buf = new byte[8192];
                    try {
                        while (wavWriting) {
                            int n = wavRecord.read(buf, 0,
                                buf.length);
                            if (n <= 0) continue;
                            if (wavPaused) continue;
                            out.write(buf, 0, n);
                            wavBytes += n;
                            long sum = 0;
                            for (int i = 0; i + 1 < n; i += 2) {
                                int sample = (buf[i] & 0xff)
                                    | (buf[i + 1] << 8);
                                sum += (long) sample * sample;
                            }
                            int frames = Math.max(1, n / 2);
                            wavLevel = (int) Math.min(100,
                                Math.sqrt(sum / frames)
                                    * 100 / 12000);
                        }
                    } catch (Exception ignored) {
                    } finally {
                        try {
                            writeWavHeader(out, rate, channels,
                                wavBytes);
                            out.close();
                        } catch (Exception ignored) {}
                    }
                }}, "bcw-wav-record");
            wavThread.start();
        }

        static void writeWavHeader(RandomAccessFile out, int rate,
                int channels, long dataBytes) throws Exception {
            int byteRate = rate * channels * 2;
            out.seek(0);
            out.writeBytes("RIFF");
            writeLe32(out, 36 + dataBytes);
            out.writeBytes("WAVEfmt ");
            writeLe32(out, 16);
            writeLe16(out, 1);          // PCM
            writeLe16(out, channels);
            writeLe32(out, rate);
            writeLe32(out, byteRate);
            writeLe16(out, channels * 2);
            writeLe16(out, 16);
            out.writeBytes("data");
            writeLe32(out, dataBytes);
        }
        static void writeLe32(RandomAccessFile out, long v)
                throws Exception {
            out.write((int) (v & 0xff));
            out.write((int) ((v >> 8) & 0xff));
            out.write((int) ((v >> 16) & 0xff));
            out.write((int) ((v >> 24) & 0xff));
        }
        static void writeLe16(RandomAccessFile out, int v)
                throws Exception {
            out.write(v & 0xff);
            out.write((v >> 8) & 0xff);
        }

        long elapsedMs() {
            long now = paused ? pauseBegan
                : System.currentTimeMillis();
            return Math.max(0, now - startedAt - pausedTotal);
        }

        void startTicker() {
            ticker = new Runnable() {
                public void run() {
                    if (!recording) return;
                    int level = 0;
                    try {
                        if (recorder != null && !paused) {
                            level = Math.min(100,
                                recorder.getMaxAmplitude()
                                    * 100 / 20000);
                        } else if (wavRecord != null && !paused) {
                            level = wavLevel;
                        }
                    } catch (Exception ignored) {}
                    // Silent update: never announced, so the
                    // reader voice cannot enter the recording.
                    levelLine.setText((paused ? "Paused. "
                        : "Recording. ") + "Time "
                        + fmtClock(elapsedMs())
                        + ". Sound level " + level + " percent.");
                    int maxMin = MAX_DURATION_VALUES[maxIdx];
                    if (maxMin > 0 && !paused
                            && elapsedMs() >= maxMin * 60000L) {
                        stopAndSave();
                        return;
                    }
                    handler.postDelayed(this, 500);
                }};
            handler.post(ticker);
        }

        void togglePause() {
            if (!recording) return;
            try {
                if (!paused) {
                    if (recorder != null) recorder.pause();
                    wavPaused = true;
                    paused = true;
                    pauseBegan = System.currentTimeMillis();
                    Ui.relabel(pauseBtn, "Resume recording");
                    vibrate(act, VIB_PAUSE);
                } else {
                    if (recorder != null) recorder.resume();
                    wavPaused = false;
                    paused = false;
                    pausedTotal += System.currentTimeMillis()
                        - pauseBegan;
                    Ui.relabel(pauseBtn, "Pause recording");
                    vibrate(act, VIB_START);
                }
            } catch (Exception e) {
                screen.err("Pause is not available for this "
                    + "recording on this phone. Stop and save "
                    + "still works.");
            }
        }

        void cleanupRecorder() {
            if (recorder != null) {
                try { recorder.reset(); } catch (Exception ignored) {}
                try { recorder.release(); } catch (Exception ignored) {}
                recorder = null;
            }
            if (wavRecord != null) {
                wavWriting = false;
                try { wavRecord.stop(); } catch (Exception ignored) {}
                try { wavRecord.release(); } catch (Exception ignored) {}
                wavRecord = null;
                if (wavThread != null) {
                    try { wavThread.join(1500); }
                    catch (Exception ignored) {}
                    wavThread = null;
                }
            }
        }

        void stopAndSave() {
            if (!recording) return;
            recording = false;
            handler.removeCallbacksAndMessages(null);
            long duration = elapsedMs();
            keepScreenOn(act, false);
            Ui.relabel(mainBtn, "Start recording");
            pauseBtn.setEnabled(false);
            vibrate(act, VIB_STOP);
            boolean ok = true;
            if (recorder != null) {
                try { recorder.stop(); }
                catch (Exception e) { ok = false; }
            }
            cleanupRecorder();
            final File temp = tempFile;
            tempFile = null;
            if (!ok || temp == null || !temp.exists()
                    || temp.length() < 100) {
                if (temp != null) temp.delete();
                screen.err("The recording was too short or "
                    + "could not be saved. Nothing was kept. "
                    + "Record at least one second.");
                levelLine.setText("Not recording.");
                return;
            }
            int format = formatIdx;
            if (format == 3 && Build.VERSION.SDK_INT < 29) {
                format = 0;
            }
            final String ext = format == 1 ? ".wav"
                : format == 2 ? ".amr"
                : format == 3 ? ".ogg" : ".m4a";
            final String mime = format == 1 ? "audio/x-wav"
                : format == 2 ? "audio/amr-wb"
                : format == 3 ? "audio/ogg" : "audio/mp4";
            final String name = stampName(
                nameField.getText() == null ? "BCW"
                    : nameField.getText().toString(), ext);
            final int place = placeIdx;
            screen.info("Saving recording, please wait");
            new Thread(new Runnable() {
                public void run() {
                    try {
                        final Published pub = publish(act, temp,
                            name, mime, place, "audio");
                        act.runOnUiThread(new Runnable() {
                            public void run() {
                                levelLine.setText("Not recording.");
                                screen.ok("Recording saved. "
                                    + pub.name + ", length "
                                    + fmtTime(duration)
                                    + ", in " + pub.location
                                    + ". Opening it in the audio "
                                    + "editor.");
                                deliver(act, cb, pub, "audio");
                            }});
                    } catch (final Exception e) {
                        act.runOnUiThread(new Runnable() {
                            public void run() {
                                screen.err("The recording could "
                                    + "not be saved to the chosen "
                                    + "place. Try the BCW app "
                                    + "folder instead.");
                            }});
                    }
                }}, "bcw-rec-save").start();
        }
    }

    // ================= camera: photo + video =================

    public static Ui.Screen videoRecordingScreen(
            final MainActivity act) {
        return cameraScreen(act, true, null);
    }
    public static Ui.Screen videoRecordingScreen(
            final MainActivity act, final CaptureCallback cb) {
        return cameraScreen(act, true, cb);
    }
    /** Selfie: front camera first, guidance on, manual
     *  capture unless the member turned auto capture on. */
    public static Ui.Screen selfiePhotoScreen(
            final MainActivity act) {
        return cameraScreen(act, false, null);
    }
    public static Ui.Screen selfiePhotoScreen(
            final MainActivity act, final CaptureCallback cb) {
        return cameraScreen(act, false, cb);
    }
    /** Photograph another person: back camera first. */
    public static Ui.Screen photoCaptureScreen(
            final MainActivity act) {
        saveBool(act, "photo_front", false);
        return cameraScreen(act, false, null);
    }

    private static Ui.Screen cameraScreen(final MainActivity act,
            final boolean video, final CaptureCallback cb) {
        Cam cam = new Cam(act, video, cb);
        return cam.build();
    }

    private static final String[] VIDEO_BITRATES = {
        "Automatic for the size", "2 Mbps, small",
        "5 Mbps", "8 Mbps", "12 Mbps", "20 Mbps",
        "40 Mbps, largest"
    };
    private static final int[] VIDEO_BITRATE_VALUES = {
        0, 2000000, 5000000, 8000000, 12000000, 20000000,
        40000000
    };
    private static final String[] SAVE_PLACES_VIDEO = {
        "BCW app folder (private, then edit in BCW)",
        "Movies folder, BCW subfolder",
        "Downloads folder"
    };
    private static final String[] SAVE_PLACES_PHOTO = {
        "BCW app folder (private, then edit in BCW)",
        "Pictures folder, BCW subfolder",
        "Downloads folder"
    };

    private static final class Cam {
        final MainActivity act;
        final boolean video;
        final CaptureCallback cb;
        Ui.Screen screen;
        TextView statusLine;
        TextView guidanceLine;
        Button mainBtn;
        Button pauseBtn;
        Button switchBtn;
        EditText nameField;
        TextureView preview;
        final Handler mainHandler =
            new Handler(Looper.getMainLooper());

        HandlerThread camThread;
        Handler camHandler;
        CameraManager manager;
        CameraDevice device;
        CameraCaptureSession session;
        CameraCharacteristics chars;
        String cameraId;
        boolean front;
        int sensorOrientation = 90;
        Rect activeArray;
        int faceMode = CaptureRequest
            .STATISTICS_FACE_DETECT_MODE_OFF;
        boolean halFaces;
        // ML Kit first choice (public app only; Admin ships
        // no ML Kit code, so it must never touch these
        // classes and uses the framework fallback).
        boolean mlKit;
        com.google.mlkit.vision.face.FaceDetector mlDetector;
        volatile boolean mlKitBusy;
        int mlKitFailures;
        ImageReader jpegReader;
        ImageReader analysisReader;
        Size videoSize;
        Size photoSize;
        Size previewSize;
        List<Size> sizeChoices = new ArrayList<Size>();
        int sizeIdx;
        int fpsIdx;
        List<Range<Integer>> fpsRanges =
            new ArrayList<Range<Integer>>();
        int bitrateIdx, countdownIdx, maxIdx, placeIdx;
        int guidanceIdx, orientIdx, flashIdx, stabIdx;
        int videoAudioIdx, sourceIdx, inputType;
        boolean autoCapture, guidanceOn, torchOn, audioOn;
        float zoom = 1f;
        float maxZoom = 1f;
        int exposureSteps;
        Range<Integer> exposureRange;
        float exposureStep = 0f;

        MediaRecorder recorder;
        File tempFile;
        boolean recording;
        boolean paused;
        boolean countingDown;
        boolean capturingPhoto;
        long startedAt, pausedTotal, pauseBegan;
        Runnable ticker;

        // guidance state
        String lastGuidance = "";
        long lastGuidanceAt;
        long centredSince;
        boolean centredAnnounced;
        long lastAnalysisAt;
        volatile boolean closed;

        Cam(MainActivity act, boolean video, CaptureCallback cb) {
            this.act = act;
            this.video = video;
            this.cb = cb;
            front = prefBool(act,
                video ? "video_front" : "photo_front", !video);
            bitrateIdx = prefInt(act, "video_bitrate", 0);
            countdownIdx = prefInt(act, "countdown", 1);
            maxIdx = prefInt(act, "video_max", 0);
            placeIdx = prefInt(act,
                video ? "video_place" : "photo_place", 0);
            guidanceIdx = prefInt(act, "guidance_mode", 0);
            orientIdx = prefInt(act, "video_orientation", 0);
            flashIdx = prefInt(act, "photo_flash", 0);
            stabIdx = prefInt(act, "video_stab", 1);
            videoAudioIdx = prefInt(act, "video_audio_quality", 1);
            sourceIdx = prefInt(act, "video_audio_source", 2);
            inputType = prefInt(act, "input_type", -1);
            // Owner decision: auto capture default Off, because
            // a sighted helper may use the phone manually.
            autoCapture = AppSettings.autoSelfieOn(act);
            guidanceOn = prefBool(act, "guidance_on", true);
            mlKit = !ApiClient.isAdmin();
            audioOn = prefBool(act, "video_audio_on", true);
            sizeIdx = prefInt(act,
                video ? "video_size_idx" : "photo_size_idx", -1);
            fpsIdx = prefInt(act, "video_fps_idx", -1);
        }

        Ui.Screen build() {
            screen = new Ui.Screen(act, video
                ? "Record video" : "Take a photo");
            NativeTools.backButton(screen);
            screen.hint(video
                ? "Choose settings first; they are remembered. "
                    + "Face guidance works offline on this "
                    + "phone; nothing is sent anywhere. Record "
                    + "and Stop stay fixed at the bottom."
                : "Manual capture is always available. Auto "
                    + "capture is off unless you turn it on "
                    + "below. Face guidance works offline on "
                    + "this phone; nothing is sent anywhere.");
            statusLine = screen.line("Preparing camera, "
                + "please wait.");
            guidanceLine = screen.line(guidanceOn
                ? "Guidance: waiting for a face."
                : "Guidance is off.");
            preview = new TextureView(act);
            preview.setImportantForAccessibility(
                View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            LinearLayout.LayoutParams pp =
                new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    Ui.dp(act, 260));
            screen.add(preview, 10);
            preview.setLayoutParams(pp);
            screen.placeStatus();

            screen.button("Switch camera, front or back",
                new Ui.Action() { public void run() {
                    if (recording) {
                        screen.info("Stop recording before "
                            + "switching camera.");
                        return;
                    }
                    front = !front;
                    saveBool(act, video ? "video_front"
                        : "photo_front", front);
                    reopenCamera();
                }});
            screen.button("Zoom in", new Ui.Action() {
                public void run() { setZoom(zoom * 1.25f); }});
            screen.button("Zoom out", new Ui.Action() {
                public void run() { setZoom(zoom / 1.25f); }});
            screen.button("Brighter", new Ui.Action() {
                public void run() { setExposure(1); }});
            screen.button("Darker", new Ui.Action() {
                public void run() { setExposure(-1); }});
            screen.button("Focus in the centre now",
                new Ui.Action() { public void run() {
                    focusCentre();
                }});
            screen.button("Torch on or off", new Ui.Action() {
                public void run() { toggleTorch(); }});

            screen.subheading("Guidance and capture");
            final CheckBox guideBox = screen.check(
                "Spoken face guidance, offline on this phone",
                guidanceOn);
            guideBox.setOnCheckedChangeListener(
                new android.widget.CompoundButton
                    .OnCheckedChangeListener() {
                    public void onCheckedChanged(
                            android.widget.CompoundButton b,
                            boolean checked) {
                        guidanceOn = checked;
                        saveBool(act, "guidance_on", checked);
                        guidanceLine.setText(checked
                            ? "Guidance: waiting for a face."
                            : "Guidance is off.");
                        ensureDetectionStream();
                    }});
            final CheckBox autoBox = screen.check(video
                ? "Auto start recording when the face is "
                    + "correctly positioned (off by default)"
                : "Auto capture when the face is correctly "
                    + "positioned (off by default)",
                autoCapture);
            autoBox.setOnCheckedChangeListener(
                new android.widget.CompoundButton
                    .OnCheckedChangeListener() {
                    public void onCheckedChanged(
                            android.widget.CompoundButton b,
                            boolean checked) {
                        autoCapture = checked;
                        AppSettings.setAutoSelfie(act, checked);
                        centredSince = 0;
                        ensureDetectionStream();
                        screen.info(checked
                            ? "Auto capture on. Hold the face "
                                + "centred and still; capture "
                                + "happens by itself. Manual "
                                + "capture still works."
                            : "Auto capture off. Capture only "
                                + "when you tap the button.");
                    }});
            if (mlKit) {
                screen.hint("Face guidance uses Google ML Kit "
                    + "on this phone, offline. Your photo and "
                    + "face are not sent to Google. ML Kit "
                    + "does send Google technical information "
                    + "about the feature, such as phone model, "
                    + "app version and timing, for diagnostics "
                    + "and usage statistics. Google's ML Kit "
                    + "terms require us to tell you this.");
            }
            choiceSpinner(screen,
                "Guidance during recording", GUIDANCE_MODES,
                guidanceIdx,
                new java.util.function.IntConsumer() {
                    public void accept(int v) {
                        guidanceIdx = v;
                        saveInt(act, "guidance_mode", v);
                    }});
            screen.hint("To film another person without your "
                + "screen reader in the recording: use the "
                + "back camera, vibration guidance, and if "
                + "possible a USB-C or wired headset "
                + "microphone near the person. Earphone "
                + "speech keeps guidance private to you.");

            screen.subheading(video ? "Video settings"
                : "Photo settings");
            // Size and frame-rate choices are filled from the
            // real camera once it opens; see fillSizeChoices.
            sizeBox = new LinearLayout(act);
            sizeBox.setOrientation(LinearLayout.VERTICAL);
            screen.add(sizeBox, 4);
            if (video) {
                choiceSpinner(screen, "Video bitrate",
                    VIDEO_BITRATES, bitrateIdx,
                    new java.util.function.IntConsumer() {
                        public void accept(int v) {
                            bitrateIdx = v;
                            saveInt(act, "video_bitrate", v);
                            reprepareRecorder();
                        }});
                choiceSpinner(screen, "Orientation",
                    new String[]{"Automatic, as you hold "
                        + "the phone", "Portrait, upright",
                        "Landscape, sideways"}, orientIdx,
                    new java.util.function.IntConsumer() {
                        public void accept(int v) {
                            orientIdx = v;
                            saveInt(act, "video_orientation", v);
                            reprepareRecorder();
                        }});
                choiceSpinner(screen, "Stabilisation, "
                    + "if this phone supports it",
                    new String[]{"Off", "On"}, stabIdx,
                    new java.util.function.IntConsumer() {
                        public void accept(int v) {
                            stabIdx = v;
                            saveInt(act, "video_stab", v);
                            startPreview();
                        }});
                final CheckBox audioBox = screen.check(
                    "Record sound with the video", audioOn);
                audioBox.setOnCheckedChangeListener(
                    new android.widget.CompoundButton
                        .OnCheckedChangeListener() {
                        public void onCheckedChanged(
                                android.widget.CompoundButton b,
                                boolean checked) {
                            audioOn = checked;
                            saveBool(act, "video_audio_on",
                                checked);
                            reprepareRecorder();
                        }});
                choiceSpinner(screen, "Video sound quality",
                    new String[]{"Low, 64 kbps mono",
                        "Standard, 128 kbps stereo",
                        "High, 256 kbps stereo"},
                    videoAudioIdx,
                    new java.util.function.IntConsumer() {
                        public void accept(int v) {
                            videoAudioIdx = v;
                            saveInt(act,
                                "video_audio_quality", v);
                            reprepareRecorder();
                        }});
                choiceSpinner(screen, "Video microphone "
                    + "processing", AUDIO_SOURCES, sourceIdx,
                    new java.util.function.IntConsumer() {
                        public void accept(int v) {
                            sourceIdx = v;
                            saveInt(act,
                                "video_audio_source", v);
                            reprepareRecorder();
                        }});
                new AudioRec(act, null).addInputChoice(screen);
                choiceSpinner(screen,
                    "Stop automatically after", MAX_DURATIONS,
                    maxIdx,
                    new java.util.function.IntConsumer() {
                        public void accept(int v) {
                            maxIdx = v;
                            saveInt(act, "video_max", v);
                        }});
            } else {
                choiceSpinner(screen, "Flash",
                    new String[]{"Flash off", "Flash automatic",
                        "Flash always"}, flashIdx,
                    new java.util.function.IntConsumer() {
                        public void accept(int v) {
                            flashIdx = v;
                            saveInt(act, "photo_flash", v);
                        }});
            }
            choiceSpinner(screen, video
                    ? "Countdown before recording"
                    : "Timer before capture", COUNTDOWNS,
                countdownIdx,
                new java.util.function.IntConsumer() {
                    public void accept(int v) {
                        countdownIdx = v;
                        saveInt(act, "countdown", v);
                    }});
            nameField = screen.field("File name starts with",
                Ui.INPUT_TEXT,
                "The date and time are added automatically.");
            nameField.setText(prefStr(act,
                video ? "video_prefix" : "photo_prefix", "BCW"));
            choiceSpinner(screen, video
                    ? "Save video in" : "Save photo in",
                video ? SAVE_PLACES_VIDEO : SAVE_PLACES_PHOTO,
                placeIdx,
                new java.util.function.IntConsumer() {
                    public void accept(int v) {
                        placeIdx = v;
                        saveInt(act, video ? "video_place"
                            : "photo_place", v);
                    }});
            final CheckBox vib = screen.check(
                "Vibration cues for centred face, start, "
                    + "pause and stop",
                prefBool(act, "vibration_cues", true));
            vib.setOnCheckedChangeListener(
                new android.widget.CompoundButton
                    .OnCheckedChangeListener() {
                    public void onCheckedChanged(
                            android.widget.CompoundButton b,
                            boolean checked) {
                        saveBool(act, "vibration_cues", checked);
                    }});
            screen.hint(video
                ? "The front-camera preview is mirrored like a "
                    + "mirror for sighted helpers; the recorded "
                    + "video itself is not mirrored, so words "
                    + "on clothes read correctly."
                : "The front-camera preview is mirrored like "
                    + "a mirror; the saved photo is not "
                    + "mirrored, so words read correctly.");
            NativeTools.backButton(screen);

            LinearLayout bar = Ui.barRow(act);
            mainBtn = Ui.barButton(act, video
                ? "Start recording" : "Take photo now",
                new Ui.Action() { public void run() {
                    onMainButton();
                }});
            bar.addView(mainBtn, Ui.barParams(act, 1.4f));
            if (video) {
                pauseBtn = Ui.barButton(act, "Pause recording",
                    new Ui.Action() { public void run() {
                        togglePause();
                    }});
                pauseBtn.setEnabled(false);
                bar.addView(pauseBtn, Ui.barParams(act, 1f));
            }
            switchBtn = Ui.barButton(act, "Switch camera",
                new Ui.Action() { public void run() {
                    if (recording) {
                        screen.info("Stop recording before "
                            + "switching camera.");
                        return;
                    }
                    front = !front;
                    saveBool(act, video ? "video_front"
                        : "photo_front", front);
                    reopenCamera();
                }});
            bar.addView(switchBtn, Ui.barParams(act, 1f));
            screen.bottomBar = bar;

            preview.setSurfaceTextureListener(
                new TextureView.SurfaceTextureListener() {
                    public void onSurfaceTextureAvailable(
                            SurfaceTexture st, int w, int h) {
                        openCamera();
                    }
                    public void onSurfaceTextureSizeChanged(
                            SurfaceTexture st, int w, int h) {}
                    public boolean onSurfaceTextureDestroyed(
                            SurfaceTexture st) {
                        closeCamera();
                        return true;
                    }
                    public void onSurfaceTextureUpdated(
                            SurfaceTexture st) {}
                });
            screen.onHide = new Runnable() {
                public void run() {
                    countingDown = false;
                    mainHandler.removeCallbacksAndMessages(null);
                    if (recording) stopAndSave();
                    closeCamera();
                    keepScreenOn(act, false);
                }};
            screen.onResume = new Runnable() {
                public void run() {
                    if (preview.isAvailable() && device == null
                            && !recording) {
                        openCamera();
                    }
                }};
            keepScreenOn(act, true);
            return screen;
        }

        LinearLayout sizeBox;

        void onMainButton() {
            if (countingDown) {
                countingDown = false;
                mainHandler.removeCallbacksAndMessages(null);
                Ui.relabel(mainBtn, video ? "Start recording"
                    : "Take photo now");
                screen.info("Cancelled. Nothing was "
                    + (video ? "recorded." : "captured."));
                return;
            }
            if (video && recording) {
                stopAndSave();
                return;
            }
            beginCountdown();
        }

        void beginCountdown() {
            if (!granted(act, Manifest.permission.CAMERA)
                    || (video && audioOn && !granted(act,
                        Manifest.permission.RECORD_AUDIO))) {
                String perm = !granted(act,
                        Manifest.permission.CAMERA)
                    ? Manifest.permission.CAMERA
                    : Manifest.permission.RECORD_AUDIO;
                act.requestNativePermission(perm, new Runnable() {
                    public void run() {
                        if (granted(act,
                                Manifest.permission.CAMERA)) {
                            reopenCamera();
                            beginCountdown();
                        } else {
                            screen.err("Camera permission is "
                                + "not allowed. Allow Camera "
                                + "for BCW Tools Pro in Android "
                                + "Settings, Apps, Permissions.");
                        }
                    }});
                return;
            }
            if (device == null) {
                screen.info("Camera is still preparing. "
                    + "Please wait a moment and try again.");
                openCamera();
                return;
            }
            saveStr(act, video ? "video_prefix" : "photo_prefix",
                nameField.getText() == null ? "BCW"
                    : nameField.getText().toString());
            int seconds = COUNTDOWN_VALUES[countdownIdx];
            if (seconds <= 0) {
                doCaptureOrRecord();
                return;
            }
            countingDown = true;
            Ui.relabel(mainBtn, "Cancel");
            final int[] left = {seconds};
            final Runnable tick = new Runnable() {
                public void run() {
                    if (!countingDown) return;
                    if (left[0] <= 0) {
                        countingDown = false;
                        Ui.relabel(mainBtn, video
                            ? "Start recording"
                            : "Take photo now");
                        mainHandler.postDelayed(new Runnable() {
                            public void run() {
                                doCaptureOrRecord();
                            }}, 450);
                        return;
                    }
                    statusLine.setText((video
                        ? "Recording starts in "
                        : "Photo in ") + left[0] + " seconds.");
                    screen.announce((video
                        ? "Recording starts in " : "Photo in ")
                        + left[0]);
                    vibrate(act, VIB_TICK);
                    left[0]--;
                    mainHandler.postDelayed(this, 1000);
                }};
            tick.run();
        }

        void doCaptureOrRecord() {
            if (video) startRecording();
            else capturePhoto();
        }

        // ----- camera lifecycle -----

        void reopenCamera() {
            closeCamera();
            centredSince = 0;
            lastGuidance = "";
            if (preview.isAvailable()) openCamera();
        }

        void openCamera() {
            if (closed) closed = false;
            if (!granted(act, Manifest.permission.CAMERA)) {
                statusLine.setText("Camera permission is "
                    + "needed. Tap "
                    + (video ? "Start recording"
                        : "Take photo now")
                    + " and allow Camera.");
                return;
            }
            try {
                manager = (CameraManager) act.getSystemService(
                    Context.CAMERA_SERVICE);
                String chosen = null;
                String fallback = null;
                for (String id : manager.getCameraIdList()) {
                    CameraCharacteristics c =
                        manager.getCameraCharacteristics(id);
                    Integer facing = c.get(
                        CameraCharacteristics.LENS_FACING);
                    if (fallback == null) fallback = id;
                    if (facing != null
                            && facing == (front
                                ? CameraCharacteristics
                                    .LENS_FACING_FRONT
                                : CameraCharacteristics
                                    .LENS_FACING_BACK)) {
                        chosen = id;
                        break;
                    }
                }
                if (chosen == null) chosen = fallback;
                if (chosen == null) {
                    statusLine.setText("No camera was found "
                        + "on this phone.");
                    return;
                }
                cameraId = chosen;
                chars = manager.getCameraCharacteristics(chosen);
                Integer so = chars.get(CameraCharacteristics
                    .SENSOR_ORIENTATION);
                sensorOrientation = so == null ? 90 : so;
                activeArray = chars.get(CameraCharacteristics
                    .SENSOR_INFO_ACTIVE_ARRAY_SIZE);
                int[] faceModes = chars.get(
                    CameraCharacteristics
                        .STATISTICS_INFO_AVAILABLE_FACE_DETECT_MODES);
                faceMode = CaptureRequest
                    .STATISTICS_FACE_DETECT_MODE_OFF;
                halFaces = false;
                if (faceModes != null) {
                    for (int m : faceModes) {
                        if (m == CaptureRequest
                                .STATISTICS_FACE_DETECT_MODE_FULL) {
                            faceMode = m;
                            halFaces = true;
                        } else if (m == CaptureRequest
                                .STATISTICS_FACE_DETECT_MODE_SIMPLE
                                && !halFaces) {
                            faceMode = m;
                            halFaces = true;
                        }
                    }
                }
                Float mz = chars.get(CameraCharacteristics
                    .SCALER_AVAILABLE_MAX_DIGITAL_ZOOM);
                maxZoom = mz == null ? 1f : Math.max(1f, mz);
                if (zoom > maxZoom) zoom = maxZoom;
                exposureRange = chars.get(
                    CameraCharacteristics
                        .CONTROL_AE_COMPENSATION_RANGE);
                android.util.Rational step = chars.get(
                    CameraCharacteristics
                        .CONTROL_AE_COMPENSATION_STEP);
                exposureStep = step == null ? 0f
                    : step.floatValue();
                prepareSizes();
                fillSizeChoices();
                if (camThread == null) {
                    camThread = new HandlerThread("bcw-camera");
                    camThread.start();
                    camHandler = new Handler(
                        camThread.getLooper());
                }
                manager.openCamera(chosen,
                    new CameraDevice.StateCallback() {
                        public void onOpened(CameraDevice d) {
                            device = d;
                            createSession();
                        }
                        public void onDisconnected(
                                CameraDevice d) {
                            d.close();
                            device = null;
                        }
                        public void onError(CameraDevice d,
                                int error) {
                            d.close();
                            device = null;
                            mainHandler.post(new Runnable() {
                                public void run() {
                                    statusLine.setText(
                                        "Camera could not "
                                        + "open. Another app "
                                        + "may be using it.");
                                }});
                        }
                    }, camHandler);
            } catch (Exception e) {
                statusLine.setText("Camera could not open on "
                    + "this phone.");
            }
        }

        void prepareSizes() {
            StreamConfigurationMap map = chars.get(
                CameraCharacteristics
                    .SCALER_STREAM_CONFIGURATION_MAP);
            sizeChoices.clear();
            if (map != null) {
                Size[] sizes = video
                    ? map.getOutputSizes(MediaRecorder.class)
                    : map.getOutputSizes(ImageFormat.JPEG);
                if (sizes != null) {
                    for (Size s : sizes) {
                        if (s.getWidth() >= 320
                                && s.getWidth() <= 3840
                                && s.getHeight() >= 240) {
                            sizeChoices.add(s);
                        }
                    }
                }
            }
            Collections.sort(sizeChoices,
                new Comparator<Size>() {
                    public int compare(Size a, Size b) {
                        long pa = (long) a.getWidth()
                            * a.getHeight();
                        long pb = (long) b.getWidth()
                            * b.getHeight();
                        return pa < pb ? 1 : pa > pb ? -1 : 0;
                    }});
            // Remove exact duplicates.
            for (int i = sizeChoices.size() - 1; i > 0; i--) {
                Size a = sizeChoices.get(i);
                Size b = sizeChoices.get(i - 1);
                if (a.getWidth() == b.getWidth()
                        && a.getHeight() == b.getHeight()) {
                    sizeChoices.remove(i);
                }
            }
            if (sizeChoices.isEmpty()) {
                sizeChoices.add(new Size(1280, 720));
            }
            if (sizeIdx < 0 || sizeIdx >= sizeChoices.size()) {
                // Default: closest to 1920x1080 video /
                // largest photo up to about 12 megapixels.
                sizeIdx = 0;
                long target = video ? 1920L * 1080L
                    : 4000L * 3000L;
                long best = Long.MAX_VALUE;
                for (int i = 0; i < sizeChoices.size(); i++) {
                    Size s = sizeChoices.get(i);
                    long px = (long) s.getWidth() * s.getHeight();
                    long diff = Math.abs(px - target);
                    if (diff < best) {
                        best = diff;
                        sizeIdx = i;
                    }
                }
            }
            applyChosenSize();
            // Frame rates the camera really offers.
            fpsRanges.clear();
            Range<Integer>[] ranges = chars.get(
                CameraCharacteristics
                    .CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
            if (ranges != null) {
                for (Range<Integer> r : ranges) {
                    if (r.getUpper() == 24 || r.getUpper() == 30
                            || r.getUpper() == 60) {
                        boolean dup = false;
                        for (Range<Integer> e : fpsRanges) {
                            if (e.getUpper().equals(r.getUpper())
                                    && e.getLower() >= r
                                        .getLower()) {
                                dup = true;
                            }
                        }
                        if (!dup) fpsRanges.add(r);
                    }
                }
            }
            Collections.sort(fpsRanges,
                new Comparator<Range<Integer>>() {
                    public int compare(Range<Integer> a,
                            Range<Integer> b) {
                        return a.getUpper() - b.getUpper();
                    }});
            if (fpsIdx < 0 || fpsIdx >= fpsRanges.size()) {
                fpsIdx = 0;
                for (int i = 0; i < fpsRanges.size(); i++) {
                    if (fpsRanges.get(i).getUpper() == 30) {
                        fpsIdx = i;
                    }
                }
            }
        }

        void applyChosenSize() {
            Size s = sizeChoices.get(
                Math.max(0, Math.min(sizeIdx,
                    sizeChoices.size() - 1)));
            if (video) videoSize = s; else photoSize = s;
            // Preview near 1280 wide with the same shape.
            double aspect = (double) s.getWidth() / s.getHeight();
            int pw = 1280;
            int ph = (int) Math.round(pw / aspect);
            if (ph > 1280) { ph = 1280; pw = (int) (ph * aspect); }
            previewSize = new Size(Math.max(320, pw),
                Math.max(240, ph));
        }

        /** Size / fps spinners inside sizeBox, rebuilt for the
         *  camera that is actually open (front and back can
         *  offer different sizes). */
        void fillSizeChoices() {
            mainHandler.post(new Runnable() {
                public void run() {
                    if (sizeBox == null) return;
                    sizeBox.removeAllViews();
                    String[] labels =
                        new String[sizeChoices.size()];
                    for (int i = 0; i < labels.length; i++) {
                        Size s = sizeChoices.get(i);
                        labels[i] = s.getWidth() + " by "
                            + s.getHeight() + " pixels";
                    }
                    Ui.Screen holder = screen;
                    // NativeTools.spinner adds to screen.root;
                    // move its two views into sizeBox so a
                    // camera switch can rebuild them in place.
                    int before = holder.root.getChildCount();
                    Spinner sp = NativeTools.spinner(holder,
                        video ? "Video size" : "Photo size",
                        labels,
                        new android.widget.AdapterView
                            .OnItemSelectedListener() {
                            public void onItemSelected(
                                    android.widget
                                        .AdapterView<?> p,
                                    View v, int pos, long id) {
                                if (pos != sizeIdx) {
                                    sizeIdx = pos;
                                    saveInt(act, video
                                        ? "video_size_idx"
                                        : "photo_size_idx", pos);
                                    applyChosenSize();
                                    if (!recording) {
                                        reprepareRecorder();
                                        createSession();
                                    }
                                }
                            }
                            public void onNothingSelected(
                                    android.widget
                                        .AdapterView<?> p) {}
                        });
                    moveNewViews(holder, before, sizeBox);
                    sp.setSelection(sizeIdx);
                    if (video && !fpsRanges.isEmpty()) {
                        String[] fpsLabels =
                            new String[fpsRanges.size()];
                        for (int i = 0; i < fpsLabels.length;
                                i++) {
                            fpsLabels[i] = "Up to "
                                + fpsRanges.get(i).getUpper()
                                + " frames per second";
                        }
                        int before2 =
                            holder.root.getChildCount();
                        Spinner fps = NativeTools.spinner(
                            holder, "Frame rate", fpsLabels,
                            new android.widget.AdapterView
                                .OnItemSelectedListener() {
                                public void onItemSelected(
                                        android.widget
                                            .AdapterView<?> p,
                                        View v, int pos,
                                        long id) {
                                    if (pos != fpsIdx) {
                                        fpsIdx = pos;
                                        saveInt(act,
                                            "video_fps_idx",
                                            pos);
                                        reprepareRecorder();
                                        startPreview();
                                    }
                                }
                                public void onNothingSelected(
                                        android.widget
                                            .AdapterView<?> p) {}
                            });
                        moveNewViews(holder, before2, sizeBox);
                        fps.setSelection(fpsIdx);
                    }
                    statusLine.setText((front ? "Front camera. "
                        : "Back camera. ")
                        + (mlKit
                            ? "Face guidance is ready, ML Kit "
                                + "offline on this phone."
                            : halFaces
                            ? "Face guidance is ready."
                            : "Face guidance is ready, using "
                                + "on-phone detection."));
                }});
        }

        void moveNewViews(Ui.Screen holder, int before,
                LinearLayout into) {
            List<View> moved = new ArrayList<View>();
            while (holder.root.getChildCount() > before) {
                View v = holder.root.getChildAt(before);
                holder.root.removeView(v);
                moved.add(v);
            }
            for (View v : moved) {
                into.addView(v, Ui.matchWrapParams(act, 6));
            }
        }

        void createSession() {
            if (device == null || !preview.isAvailable()) return;
            if (session != null) {
                try { session.close(); }
                catch (Exception ignored) {}
                session = null;
            }
            try {
                SurfaceTexture st = preview.getSurfaceTexture();
                st.setDefaultBufferSize(previewSize.getWidth(),
                    previewSize.getHeight());
                Surface previewSurface = new Surface(st);
                List<Surface> surfaces =
                    new ArrayList<Surface>();
                surfaces.add(previewSurface);
                if (video) {
                    prepareRecorder();
                    if (recorder != null) {
                        surfaces.add(recorder.getSurface());
                    }
                } else {
                    if (jpegReader != null) jpegReader.close();
                    jpegReader = ImageReader.newInstance(
                        photoSize.getWidth(),
                        photoSize.getHeight(),
                        ImageFormat.JPEG, 2);
                    jpegReader.setOnImageAvailableListener(
                        new ImageReader
                            .OnImageAvailableListener() {
                            public void onImageAvailable(
                                    ImageReader reader) {
                                saveJpeg(reader);
                            }}, camHandler);
                    surfaces.add(jpegReader.getSurface());
                }
                if (detectionWanted() && (mlKit || !halFaces)) {
                    // ML Kit / fallback detector needs frames.
                    if (analysisReader != null) {
                        analysisReader.close();
                    }
                    analysisReader = ImageReader.newInstance(
                        640, 480, ImageFormat.YUV_420_888, 3);
                    analysisReader.setOnImageAvailableListener(
                        new ImageReader
                            .OnImageAvailableListener() {
                            public void onImageAvailable(
                                    ImageReader reader) {
                                analyseFrame(reader);
                            }}, camHandler);
                    surfaces.add(analysisReader.getSurface());
                }
                final List<Surface> wanted = surfaces;
                device.createCaptureSession(wanted,
                    new CameraCaptureSession.StateCallback() {
                        public void onConfigured(
                                CameraCaptureSession s) {
                            session = s;
                            startPreview();
                        }
                        public void onConfigureFailed(
                                CameraCaptureSession s) {
                            // Too many streams for this phone:
                            // drop the analysis stream and
                            // retry once; guidance then says
                            // it is unavailable, honestly.
                            if (analysisReader != null) {
                                analysisReader.close();
                                analysisReader = null;
                                final boolean toHal =
                                    mlKit && halFaces;
                                if (toHal) mlKit = false;
                                mainHandler.post(new Runnable() {
                                    public void run() {
                                        guidanceLine.setText(toHal
                                            ? "Guidance: waiting "
                                                + "for a face, "
                                                + "using phone "
                                                + "detection."
                                            : "Guidance is not "
                                                + "available on "
                                                + "this phone "
                                                + "camera. Manual "
                                                + "capture still "
                                                + "works.");
                                        createSession();
                                    }});
                            } else {
                                mainHandler.post(new Runnable() {
                                    public void run() {
                                        statusLine.setText(
                                            "Camera could not "
                                            + "start at this "
                                            + "size. Choose a "
                                            + "smaller size.");
                                    }});
                            }
                        }
                    }, camHandler);
            } catch (Exception e) {
                mainHandler.post(new Runnable() {
                    public void run() {
                        statusLine.setText("Camera could not "
                            + "start. Choose a smaller size or "
                            + "switch camera.");
                    }});
            }
        }

        CaptureRequest.Builder previewBuilder()
                throws CameraAccessException {
            CaptureRequest.Builder b = device.createCaptureRequest(
                recording ? CameraDevice.TEMPLATE_RECORD
                    : CameraDevice.TEMPLATE_PREVIEW);
            SurfaceTexture st = preview.getSurfaceTexture();
            if (st != null) b.addTarget(new Surface(st));
            if (recording && recorder != null) {
                b.addTarget(recorder.getSurface());
            }
            if (analysisReader != null) {
                b.addTarget(analysisReader.getSurface());
            }
            b.set(CaptureRequest.CONTROL_AF_MODE,
                video ? CaptureRequest
                        .CONTROL_AF_MODE_CONTINUOUS_VIDEO
                    : CaptureRequest
                        .CONTROL_AF_MODE_CONTINUOUS_PICTURE);
            b.set(CaptureRequest.CONTROL_AE_MODE,
                CaptureRequest.CONTROL_AE_MODE_ON);
            if (torchOn) {
                b.set(CaptureRequest.FLASH_MODE,
                    CaptureRequest.FLASH_MODE_TORCH);
            }
            if (halFaces && !mlKit && detectionWanted()) {
                b.set(CaptureRequest.STATISTICS_FACE_DETECT_MODE,
                    faceMode);
            }
            if (video && !fpsRanges.isEmpty()) {
                b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,
                    fpsRanges.get(Math.min(fpsIdx,
                        fpsRanges.size() - 1)));
            }
            if (video && stabIdx == 1) {
                int[] modes = chars.get(CameraCharacteristics
                    .CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES);
                if (modes != null) {
                    for (int m : modes) {
                        if (m == CaptureRequest
                                .CONTROL_VIDEO_STABILIZATION_MODE_ON) {
                            b.set(CaptureRequest
                                .CONTROL_VIDEO_STABILIZATION_MODE,
                                m);
                        }
                    }
                }
            }
            applyZoomExposure(b);
            return b;
        }

        void applyZoomExposure(CaptureRequest.Builder b) {
            if (Build.VERSION.SDK_INT >= 30 && zoom > 1f) {
                try {
                    b.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom);
                } catch (Exception ignored) {}
            } else if (zoom > 1f && activeArray != null) {
                int w = (int) (activeArray.width() / zoom);
                int h = (int) (activeArray.height() / zoom);
                int left = activeArray.left
                    + (activeArray.width() - w) / 2;
                int top = activeArray.top
                    + (activeArray.height() - h) / 2;
                b.set(CaptureRequest.SCALER_CROP_REGION,
                    new Rect(left, top, left + w, top + h));
            }
            if (exposureRange != null && exposureSteps != 0) {
                int v = Math.max(exposureRange.getLower(),
                    Math.min(exposureRange.getUpper(),
                        exposureSteps));
                b.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION,
                    v);
            }
        }

        void startPreview() {
            if (device == null || session == null) return;
            try {
                session.setRepeatingRequest(
                    previewBuilder().build(),
                    new CameraCaptureSession.CaptureCallback() {
                        public void onCaptureCompleted(
                                CameraCaptureSession s,
                                CaptureRequest request,
                                TotalCaptureResult result) {
                            if (halFaces && !mlKit
                                    && detectionWanted()) {
                                Face[] faces = result.get(
                                    CaptureResult
                                        .STATISTICS_FACES);
                                onFaces(faces);
                            }
                        }
                    }, camHandler);
            } catch (Exception ignored) {}
        }

        void closeCamera() {
            closed = true;
            if (session != null) {
                try { session.close(); } catch (Exception ignored) {}
                session = null;
            }
            if (device != null) {
                try { device.close(); } catch (Exception ignored) {}
                device = null;
            }
            if (jpegReader != null) {
                jpegReader.close(); jpegReader = null;
            }
            if (analysisReader != null) {
                analysisReader.close(); analysisReader = null;
            }
            mlKitBusy = false;
            if (mlDetector != null) {
                try { mlDetector.close(); }
                catch (Exception ignored) {}
                mlDetector = null;
            }
            if (!recording && recorder != null) {
                try { recorder.reset(); } catch (Exception ignored) {}
                try { recorder.release(); } catch (Exception ignored) {}
                recorder = null;
                if (tempFile != null) {
                    tempFile.delete(); tempFile = null;
                }
            }
        }

        // ----- controls -----

        void setZoom(float wanted) {
            zoom = Math.max(1f, Math.min(maxZoom, wanted));
            startPreview();
            screen.info("Zoom " + String.format(Locale.US,
                "%.1f", zoom) + " times"
                + (maxZoom <= 1f
                    ? ". This camera has no zoom." : "."));
        }
        void setExposure(int delta) {
            if (exposureRange == null
                    || exposureStep == 0f) {
                screen.info("Brightness adjustment is not "
                    + "available on this camera.");
                return;
            }
            exposureSteps = Math.max(exposureRange.getLower(),
                Math.min(exposureRange.getUpper(),
                    exposureSteps + delta));
            startPreview();
            float ev = exposureSteps * exposureStep;
            screen.info("Brightness "
                + String.format(Locale.US, "%+.1f", ev)
                + " stops.");
        }
        void focusCentre() {
            if (device == null || session == null) return;
            try {
                CaptureRequest.Builder b = previewBuilder();
                b.set(CaptureRequest.CONTROL_AF_TRIGGER,
                    CaptureRequest.CONTROL_AF_TRIGGER_START);
                session.capture(b.build(), null, camHandler);
                screen.info("Focusing in the centre.");
                mainHandler.postDelayed(new Runnable() {
                    public void run() { startPreview(); }
                }, 600);
            } catch (Exception e) {
                screen.info("Centre focus is not available "
                    + "on this camera.");
            }
        }
        void toggleTorch() {
            Boolean flash = chars == null ? null : chars.get(
                CameraCharacteristics.FLASH_INFO_AVAILABLE);
            if (flash == null || !flash) {
                screen.info("This camera has no torch.");
                return;
            }
            torchOn = !torchOn;
            startPreview();
            screen.info(torchOn ? "Torch on." : "Torch off.");
        }

        int displayRotationDegrees() {
            int rot = act.getWindowManager()
                .getDefaultDisplay().getRotation();
            switch (rot) {
                case Surface.ROTATION_90: return 90;
                case Surface.ROTATION_180: return 180;
                case Surface.ROTATION_270: return 270;
                default: return 0;
            }
        }
        int jpegOrientation() {
            int device = displayRotationDegrees();
            if (front) {
                return (sensorOrientation + device) % 360;
            }
            return (sensorOrientation - device + 360) % 360;
        }
        int videoOrientationHint() {
            if (orientIdx == 1) return front ? 270 : 90;
            if (orientIdx == 2) return 0;
            return jpegOrientation();
        }

        // ----- guidance -----

        /** Largest face, normalised display coordinates. */
        void onFaces(Face[] faces) {
            if (closed || !detectionWanted()) return;
            if (faces == null || faces.length == 0
                    || activeArray == null) {
                guide(null, 0, 0, 0, 0, false);
                return;
            }
            Face best = null;
            long bestArea = -1;
            for (Face f : faces) {
                Rect r = f.getBounds();
                long area = (long) r.width() * r.height();
                if (area > bestArea) {
                    bestArea = area;
                    best = f;
                }
            }
            Rect r = best.getBounds();
            double cx = (r.centerX() - activeArray.left)
                / (double) activeArray.width();
            double cy = (r.centerY() - activeArray.top)
                / (double) activeArray.height();
            double w = r.width() / (double) activeArray.width();
            double h = r.height()
                / (double) activeArray.height();
            // Rotate sensor coords to display coords.
            int rot = jpegOrientation();
            double[] p = rotate(cx, cy, rot);
            double dw = (rot == 90 || rot == 270) ? h : w;
            double dx = p[0];
            if (front) dx = 1 - dx; // mirrored preview
            guide(best, dx, p[1], dw, faces.length, false);
        }

        static double[] rotate(double x, double y, int rot) {
            switch (rot) {
                case 90: return new double[]{1 - y, x};
                case 180: return new double[]{1 - x, 1 - y};
                case 270: return new double[]{y, 1 - x};
                default: return new double[]{x, y};
            }
        }

        /** Detection runs for spoken guidance, and also
         *  for auto capture even if spoken guidance is off
         *  (speech itself stays off then; see guideOnUi). */
        boolean detectionWanted() {
            return guidanceOn || autoCapture;
        }

        /** Guidance/auto was just turned on after the
         *  camera session was made without an analysis
         *  stream: rebuild the session so detection can
         *  actually start. Never while recording. */
        void ensureDetectionStream() {
            if (device != null && !recording
                    && detectionWanted()
                    && (mlKit || !halFaces)
                    && analysisReader == null) {
                createSession();
            } else if (device != null && session != null
                    && halFaces && !mlKit) {
                startPreview();
            }
        }

        void analyseFrame(ImageReader reader) {
            if (mlKit) {
                analyseFrameMlKit(reader);
                return;
            }
            Image image = null;
            try {
                image = reader.acquireLatestImage();
                if (image == null) return;
                long now = System.currentTimeMillis();
                if (now - lastAnalysisAt < 700
                        || !detectionWanted()) {
                    return;
                }
                lastAnalysisAt = now;
                int w = image.getWidth();
                int h = image.getHeight();
                Image.Plane plane = image.getPlanes()[0];
                ByteBuffer buf = plane.getBuffer();
                int rowStride = plane.getRowStride();
                int pixelStride = plane.getPixelStride();
                int tw = 320;
                int th = 240;
                Bitmap bmp = Bitmap.createBitmap(tw, th,
                    Bitmap.Config.RGB_565);
                int[] pixels = new int[tw * th];
                long bright = 0;
                for (int y = 0; y < th; y++) {
                    int sy = y * h / th;
                    for (int x = 0; x < tw; x++) {
                        int sx = x * w / tw;
                        int idx = sy * rowStride
                            + sx * pixelStride;
                        int v = idx < buf.capacity()
                            ? buf.get(idx) & 0xff : 0;
                        bright += v;
                        pixels[y * tw + x] =
                            0xff000000 | (v << 16) | (v << 8) | v;
                    }
                }
                bmp.setPixels(pixels, 0, tw, 0, 0, tw, th);
                FaceDetector detector =
                    new FaceDetector(tw, th, 4);
                FaceDetector.Face[] found =
                    new FaceDetector.Face[4];
                int count = detector.findFaces(bmp, found);
                bmp.recycle();
                if (count <= 0 || found[0] == null) {
                    guide(null, 0, 0, 0, 0, false);
                    return;
                }
                FaceDetector.Face best = found[0];
                for (int i = 1; i < count; i++) {
                    if (found[i] != null
                            && found[i].eyesDistance()
                                > best.eyesDistance()) {
                        best = found[i];
                    }
                }
                android.graphics.PointF mid =
                    new android.graphics.PointF();
                best.getMidPoint(mid);
                double cx = mid.x / tw;
                double cy = mid.y / th;
                // Eyes distance is roughly 40 percent of
                // face width.
                double faceW = best.eyesDistance() / 0.4 / tw;
                int rot = jpegOrientation();
                double[] p = rotate(cx, cy, rot);
                double dx = p[0];
                if (front) dx = 1 - dx;
                guide(new Object(), dx, p[1], faceW, count,
                    false);
            } catch (Exception ignored) {
            } finally {
                if (image != null) image.close();
            }
        }

        // ----- ML Kit guidance (public app) -----

        com.google.mlkit.vision.face.FaceDetector
                mlDetector() {
            if (mlDetector == null) {
                // Fast mode, bounding box + head angle only:
                // no landmarks, contours or classification,
                // so nothing extra about the face is read.
                FaceDetectorOptions options =
                    new FaceDetectorOptions.Builder()
                        .setPerformanceMode(FaceDetectorOptions
                            .PERFORMANCE_MODE_FAST)
                        .setLandmarkMode(FaceDetectorOptions
                            .LANDMARK_MODE_NONE)
                        .setContourMode(FaceDetectorOptions
                            .CONTOUR_MODE_NONE)
                        .setClassificationMode(
                            FaceDetectorOptions
                                .CLASSIFICATION_MODE_NONE)
                        .setMinFaceSize(0.08f)
                        .enableTracking()
                        .build();
                mlDetector = FaceDetection.getClient(options);
            }
            return mlDetector;
        }

        void analyseFrameMlKit(ImageReader reader) {
            final Image image;
            try {
                image = reader.acquireLatestImage();
            } catch (Exception e) {
                return;
            }
            if (image == null) return;
            long now = System.currentTimeMillis();
            if (mlKitBusy || closed || !detectionWanted()
                    || now - lastAnalysisAt < 200) {
                image.close();
                return;
            }
            lastAnalysisAt = now;
            mlKitBusy = true;
            final int rotation = jpegOrientation();
            final int imgW = image.getWidth();
            final int imgH = image.getHeight();
            try {
                InputImage input = InputImage.fromMediaImage(
                    image, rotation);
                mlDetector().process(input)
                    .addOnSuccessListener(
                        new com.google.android.gms.tasks
                            .OnSuccessListener<
                            java.util.List<
                            com.google.mlkit.vision.face
                                .Face>>() {
                        public void onSuccess(
                                java.util.List<
                                com.google.mlkit.vision
                                    .face.Face> faces) {
                            mlKitFailures = 0;
                            onMlFaces(faces, imgW, imgH,
                                rotation);
                        }})
                    .addOnFailureListener(
                        new com.google.android.gms.tasks
                            .OnFailureListener() {
                        public void onFailure(Exception e) {
                            onMlKitFailure();
                        }})
                    .addOnCompleteListener(
                        new com.google.android.gms.tasks
                            .OnCompleteListener<
                            java.util.List<
                            com.google.mlkit.vision.face
                                .Face>>() {
                        public void onComplete(
                                com.google.android.gms
                                    .tasks.Task<
                                    java.util.List<
                                    com.google.mlkit.vision
                                        .face.Face>> task) {
                            try { image.close(); }
                            catch (Exception ignored) {}
                            mlKitBusy = false;
                        }});
            } catch (Exception e) {
                try { image.close(); }
                catch (Exception ignored) {}
                mlKitBusy = false;
                onMlKitFailure();
            }
        }

        /** ML Kit could not run: after a few failures in a
         *  row, fall back to phone detection and say so,
         *  instead of silently giving no guidance. */
        void onMlKitFailure() {
            if (closed || !mlKit) return;
            if (++mlKitFailures < 5) return;
            mlKit = false;
            mlKitFailures = 0;
            if (mlDetector != null) {
                try { mlDetector.close(); }
                catch (Exception ignored) {}
                mlDetector = null;
            }
            mainHandler.post(new Runnable() {
                public void run() {
                    if (closed) return;
                    guidanceLine.setText("Guidance: waiting "
                        + "for a face, using phone detection.");
                    screen.announce("ML Kit face guidance "
                        + "could not run on this phone. "
                        + "Guidance continues with phone "
                        + "detection. Manual capture still "
                        + "works.");
                    if (halFaces && !recording) {
                        // HAL detection needs no analysis
                        // stream; rebuild without it.
                        createSession();
                    }
                    // Without HAL faces the same analysis
                    // stream now feeds the framework
                    // detector in analyseFrame.
                }});
        }

        /** Largest ML Kit face, normalised display
         *  coordinates. ML Kit returns boxes in the
         *  upright (rotated) image; the front preview is
         *  mirrored, so left/right is flipped to match
         *  what a sighted helper sees, exactly as the
         *  framework path does. */
        void onMlFaces(
                java.util.List<
                    com.google.mlkit.vision.face.Face> faces,
                int imgW, int imgH, int rotation) {
            if (closed || !detectionWanted()) return;
            if (faces == null || faces.isEmpty()) {
                guide(null, 0, 0, 0, 0, false);
                return;
            }
            com.google.mlkit.vision.face.Face best = null;
            long bestArea = -1;
            for (com.google.mlkit.vision.face.Face f
                    : faces) {
                Rect r = f.getBoundingBox();
                long area = (long) r.width() * r.height();
                if (area > bestArea) {
                    bestArea = area;
                    best = f;
                }
            }
            Rect r = best.getBoundingBox();
            boolean swapped = rotation == 90
                || rotation == 270;
            double uprightW = swapped ? imgH : imgW;
            double uprightH = swapped ? imgW : imgH;
            double cx = r.centerX() / uprightW;
            double cy = r.centerY() / uprightH;
            double faceWidth = r.width() / uprightW;
            if (front) cx = 1 - cx; // mirrored preview
            boolean turned =
                Math.abs(best.getHeadEulerAngleY()) > 32f;
            guide(best, cx, cy, faceWidth, faces.size(),
                turned);
        }

        /**
         * One guidance decision. Speech is throttled and
         * suppressed while recording unless earphones are in
         * or the member chose speech anyway; the guidance
         * line always updates silently, and a centred face
         * vibrates.
         */
        volatile long lastGuideCallAt;
        void guide(final Object face, final double cx,
                final double cy, final double faceWidth,
                final int faceCount, final boolean turned) {
            // Camera callbacks arrive on the camera thread,
            // many times a second. Throttle, then decide on
            // the UI thread where views may be touched.
            long nowMs = System.currentTimeMillis();
            if (nowMs - lastGuideCallAt < 300) return;
            lastGuideCallAt = nowMs;
            mainHandler.post(new Runnable() {
                public void run() {
                    guideOnUi(face, cx, cy, faceWidth,
                        faceCount, turned);
                }});
        }

        void guideOnUi(Object face, double cx, double cy,
                double faceWidth, int faceCount,
                boolean turned) {
            String message;
            boolean centred = false;
            if (face == null) {
                message = front
                    ? "No face found. Hold the phone in front "
                        + "of your face, about an arm's length "
                        + "away, and face the camera."
                    : "No face found. Point the back camera "
                        + "at the person's face, about one to "
                        + "two metres away.";
                centredSince = 0;
                centredAnnounced = false;
            } else if (faceWidth < 0.16) {
                message = "Face is small in the picture. "
                    + (front ? "Bring the phone closer to "
                        + "your face."
                        : "Move the phone closer to the person.");
                centredSince = 0;
            } else if (faceWidth > 0.62) {
                message = "Face is too close and may be cut "
                    + "off. " + (front
                        ? "Move the phone farther from your face."
                        : "Move the phone farther from the "
                            + "person.");
                centredSince = 0;
            } else if (cx < 0.38) {
                message = "Face is left of centre. Move the "
                    + "phone slowly to your left.";
                centredSince = 0;
            } else if (cx > 0.62) {
                message = "Face is right of centre. Move the "
                    + "phone slowly to your right.";
                centredSince = 0;
            } else if (cy < 0.32) {
                message = "Face is high in the picture. "
                    + "Raise the phone a little, or tilt it "
                    + "up toward the face.";
                centredSince = 0;
            } else if (cy > 0.68) {
                message = "Face is low in the picture. "
                    + "Lower the phone a little, or tilt it "
                    + "down toward the face.";
                centredSince = 0;
            } else if (turned) {
                message = front
                    ? "Face is in position but turned "
                        + "sideways. Face the camera straight."
                    : "Face is in position but turned "
                        + "sideways. Ask the person to face "
                        + "the camera straight.";
                centredSince = 0;
            } else {
                centred = true;
                message = (faceCount > 1
                    ? "Total " + faceCount + " faces. "
                        + "The nearest face is centred. "
                    : "Face is centred. ")
                    + "Hold still.";
                long now = System.currentTimeMillis();
                if (centredSince == 0) {
                    centredSince = now;
                    centredAnnounced = false;
                }
                if (!centredAnnounced
                        && now - centredSince >= 400) {
                    centredAnnounced = true;
                    vibrate(act, VIB_CENTRED);
                }
                // Auto capture: only when the member turned
                // it on (default off), face centred and held
                // still for about 1.2 seconds.
                if (autoCapture && !recording && !countingDown
                        && !capturingPhoto
                        && now - centredSince >= 1200) {
                    centredSince = 0;
                    mainHandler.post(new Runnable() {
                        public void run() {
                            if (autoCapture && !recording) {
                                doCaptureOrRecord();
                            }
                        }});
                }
            }
            guidanceLine.setText("Guidance: " + message);
            long now = System.currentTimeMillis();
            boolean maySpeak = guidanceOn && (!recording
                || guidanceIdx == 2
                || (guidanceIdx == 1
                    && earphonesConnected(act)));
            if (maySpeak && !message.equals(lastGuidance)
                    && now - lastGuidanceAt >= 2500) {
                lastGuidance = message;
                lastGuidanceAt = now;
                screen.announce(message);
            } else if (centred && maySpeak
                    && !message.equals(lastGuidance)) {
                lastGuidance = message;
                lastGuidanceAt = now;
                screen.announce(message);
            }
        }

        // ----- photo -----

        void capturePhoto() {
            if (device == null || session == null
                    || jpegReader == null || capturingPhoto) {
                screen.info("Camera is not ready yet. "
                    + "Please wait a moment.");
                return;
            }
            capturingPhoto = true;
            try {
                CaptureRequest.Builder b =
                    device.createCaptureRequest(
                        CameraDevice.TEMPLATE_STILL_CAPTURE);
                b.addTarget(jpegReader.getSurface());
                SurfaceTexture st = preview.getSurfaceTexture();
                if (st != null) b.addTarget(new Surface(st));
                b.set(CaptureRequest.CONTROL_AF_MODE,
                    CaptureRequest
                        .CONTROL_AF_MODE_CONTINUOUS_PICTURE);
                if (flashIdx == 1) {
                    b.set(CaptureRequest.CONTROL_AE_MODE,
                        CaptureRequest
                            .CONTROL_AE_MODE_ON_AUTO_FLASH);
                } else if (flashIdx == 2) {
                    b.set(CaptureRequest.CONTROL_AE_MODE,
                        CaptureRequest
                            .CONTROL_AE_MODE_ON_ALWAYS_FLASH);
                } else {
                    b.set(CaptureRequest.CONTROL_AE_MODE,
                        CaptureRequest.CONTROL_AE_MODE_ON);
                    if (torchOn) {
                        b.set(CaptureRequest.FLASH_MODE,
                            CaptureRequest.FLASH_MODE_TORCH);
                    }
                }
                b.set(CaptureRequest.JPEG_ORIENTATION,
                    jpegOrientation());
                b.set(CaptureRequest.JPEG_QUALITY, (byte) 95);
                applyZoomExposure(b);
                session.capture(b.build(),
                    new CameraCaptureSession.CaptureCallback() {
                        public void onCaptureCompleted(
                                CameraCaptureSession s,
                                CaptureRequest r,
                                TotalCaptureResult result) {
                            startPreview();
                        }
                        public void onCaptureFailed(
                                CameraCaptureSession s,
                                CaptureRequest r,
                                android.hardware.camera2
                                    .CaptureFailure failure) {
                            capturingPhoto = false;
                            mainHandler.post(new Runnable() {
                                public void run() {
                                    screen.err("Photo could "
                                        + "not be taken. Try "
                                        + "again.");
                                    startPreview();
                                }});
                        }
                    }, camHandler);
                vibrate(act, VIB_CAPTURE);
            } catch (Exception e) {
                capturingPhoto = false;
                screen.err("Photo could not be taken on this "
                    + "camera. Try a smaller photo size.");
            }
        }

        void saveJpeg(ImageReader reader) {
            Image image = null;
            try {
                image = reader.acquireLatestImage();
                if (image == null) return;
                ByteBuffer buf = image.getPlanes()[0].getBuffer();
                byte[] bytes = new byte[buf.remaining()];
                buf.get(bytes);
                final File temp = File.createTempFile(
                    "bcw-photo-", ".jpg", act.getCacheDir());
                FileOutputStream os = new FileOutputStream(temp);
                try { os.write(bytes); } finally { os.close(); }
                final String name = stampName(
                    nameField.getText() == null ? "BCW"
                        : nameField.getText().toString(), ".jpg");
                final int place = placeIdx;
                new Thread(new Runnable() {
                    public void run() {
                        try {
                            final Published pub = publish(act,
                                temp, name, "image/jpeg", place,
                                "photo");
                            mainHandler.post(new Runnable() {
                                public void run() {
                                    capturingPhoto = false;
                                    screen.ok("Photo saved. "
                                        + pub.name + ", in "
                                        + pub.location
                                        + ". Opening it in the "
                                        + "picture editor.");
                                    deliver(act, cb, pub,
                                        "photo");
                                }});
                        } catch (Exception e) {
                            mainHandler.post(new Runnable() {
                                public void run() {
                                    capturingPhoto = false;
                                    screen.err("Photo could "
                                        + "not be saved to the "
                                        + "chosen place. Try "
                                        + "the BCW app folder.");
                                }});
                        }
                    }}, "bcw-photo-save").start();
            } catch (Exception e) {
                capturingPhoto = false;
            } finally {
                if (image != null) image.close();
            }
        }

        // ----- video recording -----

        void prepareRecorder() {
            if (!video || recording) return;
            if (recorder != null) {
                try { recorder.reset(); } catch (Exception ignored) {}
                try { recorder.release(); } catch (Exception ignored) {}
                recorder = null;
            }
            if (tempFile != null) {
                tempFile.delete();
                tempFile = null;
            }
            try {
                tempFile = File.createTempFile("bcw-video-",
                    ".mp4", act.getCacheDir());
                recorder = new MediaRecorder();
                if (audioOn) {
                    recorder.setAudioSource(
                        AUDIO_SOURCE_VALUES[sourceIdx]);
                }
                recorder.setVideoSource(
                    MediaRecorder.VideoSource.SURFACE);
                recorder.setOutputFormat(
                    MediaRecorder.OutputFormat.MPEG_4);
                recorder.setOutputFile(
                    tempFile.getAbsolutePath());
                int bitrate = VIDEO_BITRATE_VALUES[bitrateIdx];
                if (bitrate == 0) {
                    long px = (long) videoSize.getWidth()
                        * videoSize.getHeight();
                    bitrate = px >= 3840L * 2160 ? 40000000
                        : px >= 1920L * 1080 ? 16000000
                        : px >= 1280L * 720 ? 8000000
                        : 4000000;
                }
                recorder.setVideoEncodingBitRate(bitrate);
                int fps = fpsRanges.isEmpty() ? 30
                    : fpsRanges.get(Math.min(fpsIdx,
                        fpsRanges.size() - 1)).getUpper();
                recorder.setVideoFrameRate(fps);
                recorder.setVideoSize(videoSize.getWidth(),
                    videoSize.getHeight());
                recorder.setVideoEncoder(
                    MediaRecorder.VideoEncoder.H264);
                if (audioOn) {
                    recorder.setAudioEncoder(
                        MediaRecorder.AudioEncoder.AAC);
                    if (videoAudioIdx == 0) {
                        recorder.setAudioSamplingRate(44100);
                        recorder.setAudioChannels(1);
                        recorder.setAudioEncodingBitRate(64000);
                    } else if (videoAudioIdx == 2) {
                        recorder.setAudioSamplingRate(48000);
                        recorder.setAudioChannels(2);
                        recorder.setAudioEncodingBitRate(256000);
                    } else {
                        recorder.setAudioSamplingRate(48000);
                        recorder.setAudioChannels(2);
                        recorder.setAudioEncodingBitRate(128000);
                    }
                    AudioDeviceInfo pref =
                        chosenInput(act,
                            prefInt(act, "input_type", -1));
                    if (pref != null
                            && Build.VERSION.SDK_INT >= 28) {
                        try {
                            recorder.setPreferredDevice(pref);
                        } catch (Exception ignored) {}
                    }
                }
                recorder.setOrientationHint(
                    videoOrientationHint());
                recorder.prepare();
            } catch (Exception e) {
                if (recorder != null) {
                    try { recorder.release(); }
                    catch (Exception ignored) {}
                    recorder = null;
                }
                mainHandler.post(new Runnable() {
                    public void run() {
                        statusLine.setText("Video recording "
                            + "could not prepare at this size "
                            + "on this phone. Choose a smaller "
                            + "video size.");
                    }});
            }
        }

        void reprepareRecorder() {
            if (!video || recording || device == null) return;
            createSession();
        }

        void startRecording() {
            if (recorder == null) {
                screen.info("Video recording is not ready. "
                    + "Choose a smaller video size and try "
                    + "again.");
                createSession();
                return;
            }
            try {
                recording = true;
                paused = false;
                // Rebuild the repeating request as a record
                // request including the recorder surface.
                startPreview();
                recorder.start();
                startedAt = System.currentTimeMillis();
                pausedTotal = 0;
                Ui.relabel(mainBtn, "Stop and save video");
                if (pauseBtn != null) {
                    pauseBtn.setEnabled(true);
                    Ui.relabel(pauseBtn, "Pause recording");
                }
                statusLine.setText("Recording video. Guidance "
                    + "speech is held back so it is not "
                    + "recorded; vibration tells you when the "
                    + "face is centred.");
                vibrate(act, VIB_START);
                startTicker();
            } catch (Exception e) {
                recording = false;
                screen.err("Video recording could not start. "
                    + "Another app may be using the camera or "
                    + "microphone. Try a smaller video size.");
                createSession();
            }
        }

        long elapsedMs() {
            long now = paused ? pauseBegan
                : System.currentTimeMillis();
            return Math.max(0, now - startedAt - pausedTotal);
        }

        void startTicker() {
            ticker = new Runnable() {
                public void run() {
                    if (!recording) return;
                    statusLine.setText((paused
                        ? "Paused. " : "Recording. ")
                        + "Time " + fmtClock(elapsedMs())
                        + ". Stop and Pause are fixed at the "
                        + "bottom.");
                    int maxMin = MAX_DURATION_VALUES[maxIdx];
                    if (maxMin > 0 && !paused
                            && elapsedMs() >= maxMin * 60000L) {
                        stopAndSave();
                        return;
                    }
                    mainHandler.postDelayed(this, 1000);
                }};
            mainHandler.post(ticker);
        }

        void togglePause() {
            if (!recording || recorder == null) return;
            try {
                if (!paused) {
                    recorder.pause();
                    paused = true;
                    pauseBegan = System.currentTimeMillis();
                    Ui.relabel(pauseBtn, "Resume recording");
                    vibrate(act, VIB_PAUSE);
                } else {
                    recorder.resume();
                    paused = false;
                    pausedTotal += System.currentTimeMillis()
                        - pauseBegan;
                    Ui.relabel(pauseBtn, "Pause recording");
                    vibrate(act, VIB_START);
                }
            } catch (Exception e) {
                screen.err("Pause is not available for this "
                    + "video on this phone. Stop and save "
                    + "still works.");
            }
        }

        void stopAndSave() {
            if (!recording) return;
            recording = false;
            mainHandler.removeCallbacksAndMessages(null);
            long duration = elapsedMs();
            Ui.relabel(mainBtn, "Start recording");
            if (pauseBtn != null) pauseBtn.setEnabled(false);
            vibrate(act, VIB_STOP);
            boolean ok = true;
            try {
                if (recorder != null) recorder.stop();
            } catch (Exception e) {
                ok = false;
            }
            if (recorder != null) {
                try { recorder.reset(); } catch (Exception ignored) {}
                try { recorder.release(); } catch (Exception ignored) {}
                recorder = null;
            }
            final File temp = tempFile;
            tempFile = null;
            if (!ok || temp == null || !temp.exists()
                    || temp.length() < 1000) {
                if (temp != null) temp.delete();
                screen.err("The video was too short or could "
                    + "not be saved. Nothing was kept. Record "
                    + "at least two seconds.");
                createSession();
                return;
            }
            // Preview again with a fresh recorder prepared,
            // in case the member stays on this screen.
            createSession();
            final String name = stampName(
                nameField.getText() == null ? "BCW"
                    : nameField.getText().toString(), ".mp4");
            final int place = placeIdx;
            screen.info("Saving video, please wait");
            new Thread(new Runnable() {
                public void run() {
                    try {
                        final Published pub = publish(act, temp,
                            name, "video/mp4", place, "video");
                        mainHandler.post(new Runnable() {
                            public void run() {
                                screen.ok("Video saved. "
                                    + pub.name + ", length "
                                    + fmtTime(duration)
                                    + ", in " + pub.location
                                    + ". Opening it in the "
                                    + "video editor.");
                                deliver(act, cb, pub, "video");
                            }});
                    } catch (Exception e) {
                        mainHandler.post(new Runnable() {
                            public void run() {
                                screen.err("The video could "
                                    + "not be saved to the "
                                    + "chosen place. Try the "
                                    + "BCW app folder instead.");
                                createSession();
                            }});
                    }
                }}, "bcw-video-save").start();
        }
    }

    // Kept for the central worker: remembered setup summary
    // for a main Settings category screen.
    public static String captureSettingsSummary(
            MainActivity act) {
        return "Auto capture "
            + (AppSettings.autoSelfieOn(act)
                ? "on" : "off, manual capture")
            + ". Face guidance "
            + (prefBool(act, "guidance_on", true)
                ? ApiClient.isAdmin() ? "on"
                    : "on, ML Kit offline on this phone"
                : "off")
            + ". Guidance during recording: "
            + GUIDANCE_MODES[Math.max(0, Math.min(
                GUIDANCE_MODES.length - 1,
                prefInt(act, "guidance_mode", 0)))]
            + ". Vibration cues "
            + (prefBool(act, "vibration_cues", true)
                ? "on" : "off") + ".";
    }

    public static void setAutoCapture(MainActivity act,
            boolean on) {
        AppSettings.setAutoSelfie(act, on);
    }
    public static boolean autoCaptureOn(MainActivity act) {
        return AppSettings.autoSelfieOn(act);
    }
}
