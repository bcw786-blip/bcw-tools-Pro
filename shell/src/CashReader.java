package __PACKAGE__;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.ImageFormat;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.SoundPool;
import android.os.Vibrator;
import android.util.Base64InputStream;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Cash Reader: offline banknote denomination recognition.
 * Pakistani and Indian rupees today; every behaviour is
 * written against CurrencyDef so a future currency inherits
 * it all from its own definition entry. Camera frames are analysed on
 * this phone only; no image is saved or sent anywhere. The
 * shared recognition model and one small pack per currency
 * download once (hash-checked) and then work fully offline.
 * Every denomination is free; there is no paywall.
 *
 * Honest limits, stated in the UI: this tells the value and
 * the side (front/back). It can look for visible signs of a
 * photocopy or print, but it can NEVER confirm a note is
 * genuine. When it is not sure of the value it says so
 * instead of guessing.
 */
public final class CashReader {
    private CashReader() {}

    static final String FEATURE_KEY = "tool:cash-reader";
    private static final String MODEL_BASE =
        "https://raw.githubusercontent.com/bcw786-blip/"
        + "bcw-tools-Pro/main/model-cash-v3/";
    // v4 packs add a trained note-presence check: the value
    // model alone must always pick some value, even for a
    // bed, table or hand, which caused false 10/50 results
    // with no note in front (owner report 2026-12-21).
    private static final String PACK_BASE =
        "https://raw.githubusercontent.com/bcw786-blip/"
        + "bcw-tools-Pro/main/model-cash-v4/";
    private static final int ENCODER_PARTS = 37;
    private static final long ENCODER_BYTES = 16601840L;
    private static final String ENCODER_SHA =
        "de2927311cad753907a4754f5db7565b5085a2a1d2eb8347850064009e7f0c4f";
    /**
     * One currency definition. EVERY Cash Reader behaviour --
     * counting breakdown, total notes/amount, Hear counting
     * summary, note-presence (no-note) check, announce once,
     * last result kept about 90 seconds, sound volume with no
     * Off, screen awake, count once until removal, serial/year
     * detail and suspicious-sign wording -- is written once
     * against this definition and never against a named
     * currency. Adding a future currency means adding ONE
     * entry here (its denominations, English unit words, its
     * own language words/digits and its model pack) and
     * nothing else; all of the above then applies to it
     * automatically, in its own denominations and language.
     * digitBase 0 means ordinary Western digits. An empty
     * localLang (or "en") means English only, spoken once.
     */
    static final class CurrencyDef {
        final String code;          // pack file name stem
        final String name;          // "Pakistani Rupee"
        final long packBytes;
        final String packSha;
        final int[] denominations;  // this country's values
        final String unitSingular;  // "rupee" / "dollar"
        final String unitPlural;    // "rupees" / "dollars"
        final String localLang;     // "ur" / "hi" / "" = English
        final int digitBase;        // 0x06F0 Urdu, 0x0966 Hindi, 0 = Western
        final String localUnit;     // unit word in localLang
        final String localFront;    // "front side" in localLang
        final String localBack;     // "back side" in localLang
        final String localTotal;    // "Total" in localLang
        final String localSep;      // separator in localLang
        final String serialPattern; // strict serial shape, or ""
        CurrencyDef(String code, String name, long packBytes,
                String packSha, int[] denominations,
                String unitSingular, String unitPlural,
                String localLang, int digitBase,
                String localUnit, String localFront,
                String localBack, String localTotal,
                String localSep, String serialPattern) {
            this.code = code; this.name = name;
            this.packBytes = packBytes; this.packSha = packSha;
            this.denominations = denominations;
            this.unitSingular = unitSingular;
            this.unitPlural = unitPlural;
            this.localLang = localLang;
            this.digitBase = digitBase;
            this.localUnit = localUnit;
            this.localFront = localFront;
            this.localBack = localBack;
            this.localTotal = localTotal;
            this.localSep = localSep;
            this.serialPattern = serialPattern;
        }
        boolean hasLocal() {
            return localLang != null && !localLang.isEmpty()
                && !"en".equals(localLang);
        }
        /** "10, 20, 50 ... and 5000 rupees" from the data. */
        String valuesLine() {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < denominations.length; i++) {
                if (i > 0) {
                    sb.append(i == denominations.length - 1
                        ? " and " : ", ");
                }
                sb.append(denominations[i]);
            }
            return sb.append(' ').append(unitPlural).toString();
        }
    }
    private static final CurrencyDef[] CURRENCIES = {
        new CurrencyDef("pkr", "Pakistani Rupee", 1139626L,
            "6b1a8bb46b7ebeb963493993bde067e18a87ad23eaf917e82c2c52cb69b8e2fe",
            new int[]{10, 20, 50, 100, 500, 1000, 5000},
            "rupee", "rupees", "ur", 0x06F0,
            "\u0631\u0648\u067e\u06d2",
            "\u0633\u06cc\u062f\u06be\u06cc \u0633\u0627\u0626\u06cc\u0688",
            "\u0627\u0644\u0679\u06cc \u0633\u0627\u0626\u06cc\u0688",
            "\u0645\u062c\u0645\u0648\u0639\u06c1", "\u060c ",
            "\\b([A-Z]{1,3})\\s?(\\d{6,7})\\b"),
        new CurrencyDef("inr", "Indian Rupee", 1139430L,
            "dddded541daa51fa175450c8533a65c5b1557b719d63e46d0b195a2aa9cb5319",
            new int[]{10, 20, 50, 100, 200, 500, 2000},
            "rupee", "rupees", "hi", 0x0966,
            "\u0930\u0941\u092a\u092f\u0947",
            "\u0938\u093e\u092e\u0928\u0947 \u0935\u093e\u0932\u0940 \u0938\u093e\u0907\u0921",
            "\u092a\u0940\u091b\u0947 \u0935\u093e\u0932\u0940 \u0938\u093e\u0907\u0921",
            "\u0915\u0941\u0932", ", ",
            "\\b([A-Z]{1,3})\\s?(\\d{6,7})\\b"),
    };

    private static File dir(Context ctx) {
        File d = new File(new File(ctx.getFilesDir(), "cash"), "v3");
        if (!d.exists()) d.mkdirs();
        return d;
    }
    private static File encoderFile(Context ctx) {
        return new File(dir(ctx), "encoder.ort");
    }
    private static File packFile(Context ctx, String code) {
        File d = new File(new File(ctx.getFilesDir(), "cash"),
            "v4");
        if (!d.exists()) d.mkdirs();
        return new File(d, code + "_pack.json");
    }
    static boolean encoderReady(Context ctx) {
        File f = encoderFile(ctx);
        return f.isFile() && f.length() == ENCODER_BYTES;
    }
    static boolean packReady(Context ctx, int i) {
        File f = packFile(ctx, CURRENCIES[i].code);
        return f.isFile()
            && f.length() == CURRENCIES[i].packBytes;
    }

    // ---------------- entry screen ----------------
    // Owner order 2026-12-20: once a currency is downloaded and
    // selected, Cash Reader opens straight into the reader for
    // that currency. The currency screen appears only the first
    // time, or from "Download or select currency" inside.
    private static int selectedCurrency(Context ctx) {
        return ctx.getSharedPreferences("cash_reader",
            Context.MODE_PRIVATE).getInt("selected", -1);
    }
    private static void saveSelected(Context ctx, int i) {
        ctx.getSharedPreferences("cash_reader",
            Context.MODE_PRIVATE).edit()
            .putInt("selected", i).apply();
    }
    public static Ui.Screen intro(final MainActivity act) {
        int sel = selectedCurrency(act);
        if (sel >= 0 && sel < CURRENCIES.length
                && encoderReady(act) && packReady(act, sel)) {
            return reader(act, sel);
        }
        return currencyScreen(act);
    }
    static Ui.Screen currencyScreen(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act,
            "Download or select currency");
        screen.line("Show a banknote to the camera. Cash Reader "
            + "tells its value and whether the front or back side "
            + "is showing, so you can straighten the note. "
            + "Either side works, straight or upside down.");
        screen.line("Every value is free. The picture stays on "
            + "this phone; it is not saved and not sent anywhere. "
            + "After a one-time download it works offline.");
        screen.line("Important: Cash Reader cannot confirm that "
            + "a note is genuine. It can only look for visible "
            + "signs of a photocopy or print and warn you if the "
            + "note looks suspicious.");
        for (int i = 0; i < CURRENCIES.length; i++) {
            final int idx = i;
            boolean ready = encoderReady(act) && packReady(act, i);
            screen.button(CURRENCIES[i].name + ", "
                + CURRENCIES[i].valuesLine() + ". "
                + (ready ? "Ready, works offline."
                         : "Download once, about 17 MB, then offline."),
                new Ui.Action() {
                    public void run() {
                        saveSelected(act, idx);
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return reader(act, idx);
                            }
                        });
                    }
                });
        }
        // Next currencies in the phase plan, shown so people
        // know they are coming. No download, Coming soon only.
        String[] comingSoon = {"US Dollar", "Euro"};
        for (final String name : comingSoon) {
            screen.button(name + ", coming soon", new Ui.Action() {
                public void run() {
                    screen.info(name + " is coming soon in Cash "
                        + "Reader. It is not open yet, and nothing "
                        + "will download now.");
                }
            });
        }
        screen.hint("Counting mode is inside each currency. "
            + "Turn counting on first, then show notes one by "
            + "one and the total is announced with each note.");
        return screen;
    }

    // ---------------- reader screen ----------------
    private static Ui.Screen reader(final MainActivity act,
            final int currencyIdx) {
        final Session s = new Session(act, currencyIdx);
        return s.build();
    }

    private static final class Session {
        final MainActivity act;
        final int idx;
        final CurrencyDef def;
        final String code;
        final String currencyName;
        Ui.Screen screen;
        TextView resultLine;
        TextView detailLine;
        TextView countLine;
        TextView[] breakdownLines;
        Button countBtn;
        Button soundBtn;
        int soundLevel; // 0 low 1 medium 2 high (no Off)
        Button torchBtn;
        Ui.ProgressLine progress;
        TextureView preview;

        // model
        OrtSession ort;
        int[] denominations;
        float[] mu, sd, b1, b2;
        float[][] w1, w2;
        float[] pMu, pSd, pB1, pB2;
        float[][] pW1, pW2;
        volatile boolean modelReady;
        volatile boolean downloading;

        // camera
        HandlerThread camThread;
        Handler camHandler;
        CameraDevice camera;
        CameraCaptureSession capture;
        ImageReader imageReader;
        volatile boolean running;
        volatile boolean torchOn;
        boolean torchAutoAnnounced;

        // recognition state
        int lastAnnounced = -1;
        int lastFace = 0;
        float lastConf;
        int lowFrames;
        int removalFrames;
        long lastGuideAt;
        String lastGuide = "";
        Bitmap lastFrame; // square copy for detail/suspicious check
        // BCW-exclusive Cash Reader sounds (not Document Reader
        // sounds): guidance tick, found cue, not-found cue.
        // Owner approval of the exact sounds is pending; they are
        // in this build so he can test them in place.
        SoundPool soundPool;
        int guideSound, foundSound;
        int guideStream;
        long lastGuideSoundAt;
        float lastBrightness = -1;
        float lastSharpness;
        float lastSaturation;
        float lastEdgeFrac;
        float lastStdDev;
        // One announced note stays latched until removal is
        // confirmed. lastAnnounced is only the swipe detail and
        // is never cleared by removal, so the last result stays
        // readable without ever re-announcing itself.
        boolean notePresent;
        int presentDenom = -1;
        int presentFace;
        // Consecutive-candidate tracking: only frames in a row
        // for the same value and side, spanning about a second,
        // can announce. Stale frames from an earlier note and
        // brief glimpses while the phone moves never count.
        int candDenom = -1;
        int candFace;
        int candFrames;
        int candMisses;
        float candConfSum;
        long candSince;
        long candLastAt;
        // Last result display expiry (owner order 2026-12-21):
        // announce once, keep for swipe about 90 seconds, then
        // clear silently. Display clearing never clears the
        // presence latch, so a still-present note cannot
        // announce again without removal and re-presentation.
        final Handler displayHandler = new Handler(
            android.os.Looper.getMainLooper());
        Runnable displayExpiry;

        // counting
        boolean counting;
        long total;
        int noteCount;
        // Per-denomination counts for the summary breakdown
        // (owner order 2026-12-21): how many notes of each
        // value, then total notes, then total amount.
        final int[] denomCounts;
        boolean waitingRemoval;

        Session(MainActivity act, int idx) {
            this.act = act;
            this.idx = idx;
            this.def = CURRENCIES[idx];
            this.code = def.code;
            this.currencyName = def.name;
            // Sized from this currency's own denominations,
            // however many values the country has.
            this.denomCounts =
                new int[def.denominations.length];
        }

        Ui.Screen build() {
            screen = new Ui.Screen(act, "Cash Reader, "
                + currencyName);
            // Keep the screen awake while Cash Reader is open;
            // cleared in stopAll when leaving the screen.
            try {
                act.getWindow().addFlags(WindowManager
                    .LayoutParams.FLAG_KEEP_SCREEN_ON);
            } catch (Throwable ignored) {}
            soundLevel = act.getSharedPreferences("cash_reader",
                Context.MODE_PRIVATE).getInt("sound_level", 0);
            if (soundLevel < 0 || soundLevel > 2) soundLevel = 0;
            resultLine = screen.line("Preparing. Please wait.");
            detailLine = screen.line(
                "Details will appear here: value, side, serial number and printed year when they can be read clearly. Swipe to hear them.");
            countLine = screen.line("Counting mode is off.");
            // One swipe stop per denomination, shown only for
            // values actually counted, so mixed cash can be
            // checked value by value.
            breakdownLines =
                new TextView[def.denominations.length];
            for (int i = 0; i < breakdownLines.length; i++) {
                breakdownLines[i] = screen.line("");
                breakdownLines[i].setVisibility(View.GONE);
            }
            preview = new TextureView(act);
            preview.setImportantForAccessibility(
                View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            LinearLayout.LayoutParams pp =
                new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    Math.round(220 * act.getResources()
                        .getDisplayMetrics().density));
            screen.add(preview, 10);
            preview.setLayoutParams(pp);
            progress = screen.progressLine(
                "Cash Reader download progress");
            progress.setVisible(false);
            countBtn = screen.button(
                "Turn counting mode on", new Ui.Action() {
                    public void run() { toggleCounting(); }
                });
            soundBtn = screen.button(soundLabel(),
                new Ui.Action() {
                    public void run() { cycleSound(); }
                });
            screen.button("Hear counting summary",
                new Ui.Action() {
                    public void run() {
                        screen.announce(countingSummary());
                    }
                });
            screen.button("Reset counting total",
                new Ui.Action() {
                    public void run() {
                        clearCounting();
                        resetCandidate();
                        paintCount();
                        screen.announce("Counting total reset "
                            + "to zero.");
                    }
                });
            screen.button("Check this note for suspicious signs",
                new Ui.Action() {
                    public void run() { suspiciousCheck(); }
                });
            torchBtn = screen.button("Turn flashlight on",
                new Ui.Action() {
                    public void run() { toggleTorch(); }
                });
            screen.button("Download or select currency",
                new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return currencyScreen(act);
                            }
                        });
                    }
                });
            screen.hint("Hold one note flat in front of the "
                + "back camera, about a hand-span away, in good "
                + "light. The value is announced by itself. "
                + "Details are on the swipe lines above.");
            screen.hint("This cannot confirm a note is genuine. "
                + "A good fake note may not be caught.");
            screen.onHide = new Runnable() {
                public void run() { stopAll(); }
            };
            initSounds();
            ensureModel();
            return screen;
        }

        String soundLabel() {
            String[] names = {"Low", "Medium", "High"};
            return "Cash Reader sound volume: "
                + names[soundLevel] + ". Tap to change";
        }
        void cycleSound() {
            soundLevel = (soundLevel + 1) % 3;
            act.getSharedPreferences("cash_reader",
                Context.MODE_PRIVATE).edit()
                .putInt("sound_level", soundLevel).apply();
            Ui.relabel(soundBtn, soundLabel());
            screen.announce("Cash Reader sound volume "
                + new String[]{"low", "medium", "high"}
                    [soundLevel] + ".");
        }
        float soundScale() {
            return soundLevel == 0 ? 0.35f
                : soundLevel == 1 ? 0.65f
                : 1.0f;
        }

        void clearCounting() {
            total = 0;
            noteCount = 0;
            Arrays.fill(denomCounts, 0);
        }

        void paintCount() {
            if (counting) {
                countLine.setText("Counting mode is on. "
                    + "Total notes: " + noteCount
                    + ". Total amount: " + total + " "
                    + def.unitPlural + ". "
                    + "Swipe for the value-by-value breakdown, "
                    + "or tap Hear counting summary.");
                Ui.relabel(countBtn, "Turn counting mode off");
            } else if (noteCount > 0) {
                countLine.setText("Counting mode is off. "
                    + "Total notes: " + noteCount
                    + ". Total amount: " + total + " "
                    + def.unitPlural + ". "
                    + "Swipe for the value-by-value breakdown, "
                    + "or tap Hear counting summary.");
                Ui.relabel(countBtn, "Turn counting mode on");
            } else {
                countLine.setText("Counting mode is off. "
                    + "Turn it on first, then show notes one "
                    + "by one.");
                Ui.relabel(countBtn, "Turn counting mode on");
            }
            // Breakdown stays readable after counting is
            // turned off, until reset or a new count starts.
            for (int i = 0; i < breakdownLines.length; i++) {
                int denom = def.denominations[i];
                if (denomCounts[i] > 0) {
                    breakdownLines[i].setText(denom
                        + " " + def.unitSingular + " notes: "
                        + denomCounts[i] + ". Amount: "
                        + (denom * (long) denomCounts[i])
                        + " " + def.unitPlural + ".");
                    breakdownLines[i].setVisibility(
                        View.VISIBLE);
                } else {
                    breakdownLines[i].setText("");
                    breakdownLines[i].setVisibility(View.GONE);
                }
            }
        }

        /**
         * Full counting summary, spoken only when asked
         * (Hear counting summary, or turning counting off),
         * never after every note: each value and how many
         * notes of it, then total notes, then total amount.
         */
        String countingSummary() {
            if (noteCount == 0) {
                return "No notes counted yet. Turn counting "
                    + "mode on, then show notes one by one.";
            }
            StringBuilder sb = new StringBuilder(
                "Counting summary. ");
            for (int i = 0; i < def.denominations.length;
                    i++) {
                if (denomCounts[i] > 0) {
                    sb.append(def.denominations[i])
                        .append(" ").append(def.unitSingular)
                        .append(" notes: ")
                        .append(denomCounts[i]).append(". ");
                }
            }
            sb.append("Total notes: ").append(noteCount)
                .append(". Total amount: ").append(total)
                .append(" ").append(def.unitPlural)
                .append(".");
            return sb.toString();
        }

        void toggleCounting() {
            counting = !counting;
            if (counting) {
                clearCounting();
                resetCandidate();
                paintCount();
                screen.announce(
                    "Counting mode on. Show the first note.");
            } else {
                paintCount();
                screen.announce("Counting mode off. "
                    + countingSummary());
            }
        }

        // ---------- model download / load ----------
        void ensureModel() {
            if (encoderReady(act) && packReady(act, idx)) {
                loadModel();
                return;
            }
            if (downloading) return;
            downloading = true;
            progress.setVisible(true);
            progress.setPercent(0);
            resultLine.setText("Downloading Cash Reader once, "
                + "about 17 MB. After this it works offline.");
            final long totalBytes = ENCODER_BYTES
                + CURRENCIES[idx].packBytes;
            new Thread(new Runnable() {
                public void run() {
                    try {
                        long done = 0;
                        if (!packReady(act, idx)) {
                            done = downloadFile(
                                PACK_BASE + code + "_pack.json",
                                packFile(act, code),
                                CURRENCIES[idx].packBytes,
                                CURRENCIES[idx].packSha, false,
                                done, totalBytes);
                        } else {
                            done += CURRENCIES[idx].packBytes;
                        }
                        if (!encoderReady(act)) {
                            File tmp = new File(
                                encoderFile(act).getPath() + ".part");
                            java.io.FileOutputStream out =
                                new FileOutputStream(tmp);
                            try {
                                for (int i = 0;
                                        i < ENCODER_PARTS; i++) {
                                    done = downloadInto(
                                        MODEL_BASE + "part"
                                            + (i < 10 ? "0" : "")
                                            + i + ".txt",
                                        out, true, done,
                                        totalBytes);
                                }
                            } finally { out.close(); }
                            if (tmp.length() != ENCODER_BYTES
                                    || !ENCODER_SHA.equals(
                                        sha256(tmp))) {
                                tmp.delete();
                                throw new Exception("hash");
                            }
                            rename(tmp, encoderFile(act));
                        }
                        act.runOnUiThread(new Runnable() {
                            public void run() {
                                downloading = false;
                                progress.setPercent(100);
                                progress.setVisible(false);
                                loadModel();
                            }
                        });
                    } catch (final Throwable t) {
                        act.runOnUiThread(new Runnable() {
                            public void run() {
                                downloading = false;
                                progress.setVisible(false);
                                resultLine.setText(
                                    "The download did not finish. "
                                    + "Check the internet and open "
                                    + "Cash Reader again to retry.");
                                screen.announce(resultLine.getText()
                                    .toString());
                            }
                        });
                    }
                }
            }, "bcw-cash-download").start();
        }

        long downloadFile(String url, File dest, long bytes,
                String sha, boolean base64, long done, long total)
                throws Exception {
            File tmp = new File(dest.getPath() + ".part");
            java.io.FileOutputStream out = new FileOutputStream(tmp);
            try {
                done = downloadInto(url, out, base64, done, total);
            } finally { out.close(); }
            if (tmp.length() != bytes || !sha.equals(sha256(tmp))) {
                tmp.delete();
                throw new Exception("hash " + url);
            }
            rename(tmp, dest);
            return done;
        }

        long downloadInto(String url, java.io.OutputStream out,
                boolean base64, long done, long total)
                throws Exception {
            HttpURLConnection conn = (HttpURLConnection)
                new URL(url).openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(120000);
            InputStream raw = conn.getInputStream();
            InputStream in = base64
                ? new Base64InputStream(raw,
                    android.util.Base64.DEFAULT) : raw;
            try {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    done += n;
                    final int pct = (int) Math.min(100,
                        done * 100 / Math.max(1, total));
                    act.runOnUiThread(new Runnable() {
                        public void run() {
                            progress.setPercent(pct);
                        }
                    });
                }
            } finally {
                in.close();
                conn.disconnect();
            }
            return done;
        }

        void rename(File tmp, File dest) throws Exception {
            if (tmp.renameTo(dest)) return;
            if (dest.exists()) dest.delete();
            if (!tmp.renameTo(dest)) {
                tmp.delete();
                throw new Exception("store");
            }
        }

        String sha256(File f) throws Exception {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            InputStream in = new java.io.FileInputStream(f);
            try {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            } finally { in.close(); }
            StringBuilder sb = new StringBuilder(64);
            for (byte b : md.digest()) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        }

        void loadModel() {
            new Thread(new Runnable() {
                public void run() {
                    try {
                        String text = new String(
                            java.nio.file.Files.readAllBytes(
                                packFile(act, code).toPath()),
                            "UTF-8");
                        JSONObject p = new JSONObject(text);
                        JSONArray den = p.getJSONArray(
                            "denominations");
                        denominations = new int[den.length()];
                        for (int i = 0; i < den.length(); i++) {
                            denominations[i] = den.getInt(i);
                        }
                        // The pack must agree with this
                        // currency's definition, or counting
                        // breakdown/summary would silently use
                        // the wrong values. Refuse instead.
                        if (!Arrays.equals(denominations,
                                def.denominations)) {
                            throw new Exception(
                                "pack denominations mismatch");
                        }
                        mu = floats(p.getJSONArray("mu"));
                        sd = floats(p.getJSONArray("sd"));
                        b1 = floats(p.getJSONArray("b1"));
                        b2 = floats(p.getJSONArray("b2"));
                        w1 = matrix(p.getJSONArray("W1"));
                        w2 = matrix(p.getJSONArray("W2"));
                        JSONObject pr = p.getJSONObject(
                            "presence");
                        pMu = floats(pr.getJSONArray("mu"));
                        pSd = floats(pr.getJSONArray("sd"));
                        pB1 = floats(pr.getJSONArray("b1"));
                        pB2 = floats(pr.getJSONArray("b2"));
                        pW1 = matrix(pr.getJSONArray("W1"));
                        pW2 = matrix(pr.getJSONArray("W2"));
                        OrtSession.SessionOptions opts =
                            new OrtSession.SessionOptions();
                        opts.setIntraOpNumThreads(2);
                        ort = OrtEnvironment.getEnvironment()
                            .createSession(
                                encoderFile(act).getPath(), opts);
                        modelReady = true;
                        act.runOnUiThread(new Runnable() {
                            public void run() {
                                resultLine.setText("Ready. Show a "
                                    + currencyName + " note to "
                                    + "the camera.");
                                startCameraWithPermission();
                            }
                        });
                    } catch (final Throwable t) {
                        act.runOnUiThread(new Runnable() {
                            public void run() {
                                resultLine.setText(
                                    "Cash Reader could not start "
                                    + "on this phone. Reason: "
                                    + shortReason(t));
                                screen.announce(resultLine.getText()
                                    .toString());
                            }
                        });
                    }
                }
            }, "bcw-cash-load").start();
        }

        String shortReason(Throwable t) {
            String m = t.getMessage();
            if (t instanceof UnsatisfiedLinkError) {
                return "the reading system could not load "
                    + "on this phone.";
            }
            if (m == null || m.trim().isEmpty()) {
                return t.getClass().getSimpleName() + ".";
            }
            m = m.replaceAll("\\s+", " ").trim();
            if (m.length() > 140) m = m.substring(0, 140);
            return m;
        }
        float[] floats(JSONArray a) throws Exception {
            float[] out = new float[a.length()];
            for (int i = 0; i < a.length(); i++) {
                out[i] = (float) a.getDouble(i);
            }
            return out;
        }
        float[][] matrix(JSONArray a) throws Exception {
            float[][] out = new float[a.length()][];
            for (int i = 0; i < a.length(); i++) {
                out[i] = floats(a.getJSONArray(i));
            }
            return out;
        }

        // ---------- camera ----------
        void startCameraWithPermission() {
            if (act.hasPermission(
                    android.Manifest.permission.CAMERA)) {
                startCamera();
            } else {
                resultLine.setText("Cash Reader needs the camera. "
                    + "Please allow camera permission.");
                act.requestNativePermission(
                    android.Manifest.permission.CAMERA,
                    new Runnable() {
                        public void run() {
                            if (act.hasPermission(
                                    android.Manifest.permission
                                        .CAMERA)) {
                                startCamera();
                            } else {
                                resultLine.setText(
                                    "Camera permission was not "
                                    + "allowed, so Cash Reader "
                                    + "cannot see the note. Allow "
                                    + "camera for BCW Tools Pro in "
                                    + "phone Settings, then come "
                                    + "back.");
                                screen.announce(resultLine.getText()
                                    .toString());
                            }
                        }
                    });
            }
        }

        void startCamera() {
            if (running) return;
            running = true;
            camThread = new HandlerThread("bcw-cash-camera");
            camThread.start();
            camHandler = new Handler(camThread.getLooper());
            if (preview.isAvailable()) {
                openCamera();
            } else {
                preview.setSurfaceTextureListener(
                    new TextureView.SurfaceTextureListener() {
                        public void onSurfaceTextureAvailable(
                                SurfaceTexture st, int w, int h) {
                            openCamera();
                        }
                        public void onSurfaceTextureSizeChanged(
                                SurfaceTexture st, int w, int h) {}
                        public boolean onSurfaceTextureDestroyed(
                                SurfaceTexture st) { return true; }
                        public void onSurfaceTextureUpdated(
                                SurfaceTexture st) {}
                    });
            }
        }

        void openCamera() {
            try {
                CameraManager cm = (CameraManager)
                    act.getSystemService(Context.CAMERA_SERVICE);
                String chosen = null;
                for (String id : cm.getCameraIdList()) {
                    CameraCharacteristics cc =
                        cm.getCameraCharacteristics(id);
                    Integer facing = cc.get(
                        CameraCharacteristics.LENS_FACING);
                    if (facing != null && facing
                            == CameraCharacteristics
                                .LENS_FACING_BACK) {
                        chosen = id;
                        break;
                    }
                    if (chosen == null) chosen = id;
                }
                if (chosen == null) throw new Exception("no camera");
                imageReader = ImageReader.newInstance(640, 480,
                    ImageFormat.YUV_420_888, 2);
                imageReader.setOnImageAvailableListener(
                    new ImageReader.OnImageAvailableListener() {
                        public void onImageAvailable(
                                ImageReader reader) {
                            onFrame(reader);
                        }
                    }, camHandler);
                cm.openCamera(chosen,
                    new CameraDevice.StateCallback() {
                        public void onOpened(CameraDevice device) {
                            camera = device;
                            createSession();
                        }
                        public void onDisconnected(
                                CameraDevice device) {
                            device.close();
                        }
                        public void onError(CameraDevice device,
                                int error) {
                            device.close();
                            act.runOnUiThread(new Runnable() {
                                public void run() {
                                    resultLine.setText(
                                        "The camera could not "
                                        + "open. Close other "
                                        + "camera apps and try "
                                        + "again.");
                                }
                            });
                        }
                    }, camHandler);
            } catch (Throwable t) {
                resultLine.setText("The camera could not open "
                    + "on this phone.");
            }
        }

        void createSession() {
            try {
                SurfaceTexture st = preview.getSurfaceTexture();
                st.setDefaultBufferSize(640, 480);
                Surface previewSurface = new Surface(st);
                List<Surface> surfaces = Arrays.asList(
                    previewSurface, imageReader.getSurface());
                camera.createCaptureSession(surfaces,
                    new CameraCaptureSession.StateCallback() {
                        public void onConfigured(
                                CameraCaptureSession session) {
                            capture = session;
                            sendRequest();
                        }
                        public void onConfigureFailed(
                                CameraCaptureSession session) {}
                    }, camHandler);
            } catch (Throwable ignored) {}
        }

        void sendRequest() {
            if (camera == null || capture == null) return;
            try {
                CaptureRequest.Builder b = camera
                    .createCaptureRequest(
                        CameraDevice.TEMPLATE_PREVIEW);
                SurfaceTexture st = preview.getSurfaceTexture();
                if (st != null) b.addTarget(new Surface(st));
                b.addTarget(imageReader.getSurface());
                b.set(CaptureRequest.CONTROL_AF_MODE,
                    CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
                b.set(CaptureRequest.FLASH_MODE, torchOn
                    ? CaptureRequest.FLASH_MODE_TORCH
                    : CaptureRequest.FLASH_MODE_OFF);
                capture.setRepeatingRequest(b.build(), null,
                    camHandler);
            } catch (Throwable ignored) {}
        }

        void toggleTorch() {
            torchOn = !torchOn;
            Ui.relabel(torchBtn, torchOn
                ? "Turn flashlight off" : "Turn flashlight on");
            sendRequest();
            screen.announce(torchOn ? "Flashlight on."
                : "Flashlight off.");
        }

        void stopAll() {
            running = false;
            if (displayExpiry != null) {
                displayHandler.removeCallbacks(displayExpiry);
                displayExpiry = null;
            }
            try {
                act.getWindow().clearFlags(WindowManager
                    .LayoutParams.FLAG_KEEP_SCREEN_ON);
            } catch (Throwable ignored) {}
            try {
                if (capture != null) capture.close();
            } catch (Throwable ignored) {}
            try {
                if (camera != null) camera.close();
            } catch (Throwable ignored) {}
            try {
                if (imageReader != null) imageReader.close();
            } catch (Throwable ignored) {}
            capture = null; camera = null; imageReader = null;
            if (camThread != null) camThread.quitSafely();
            camThread = null;
            if (ort != null) {
                try { ort.close(); } catch (Throwable ignored) {}
                ort = null;
            }
            modelReady = false;
            stopGuidance();
            if (soundPool != null) {
                soundPool.release();
                soundPool = null;
            }
        }

        void initSounds() {
            try {
                AudioAttributes attrs = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build();
                soundPool = new SoundPool.Builder()
                    .setMaxStreams(2).setAudioAttributes(attrs)
                    .build();
                guideSound = soundPool.load(act,
                    R.raw.bcw_cash_guide, 1);
                foundSound = soundPool.load(act,
                    R.raw.bcw_cash_success, 1);
            } catch (Throwable ignored) {}
        }

        boolean silentOrVibrate() {
            try {
                AudioManager am = (AudioManager) act
                    .getSystemService(Context.AUDIO_SERVICE);
                return am != null && am.getRingerMode()
                    != AudioManager.RINGER_MODE_NORMAL;
            } catch (Throwable t) { return false; }
        }

        /** Guidance loop (owner-approved sound2): one seamless
         *  loop while a note is being scanned; as it gets
         *  clearer the loop rises in pitch and volume. Stops
         *  when the note is found or removed. Only two Cash
         *  sounds: guidance and found. No not-found sound.
         *  Media stream, clearly audible level. */
        void guidanceSound(float conf) {
            if (silentOrVibrate()) {
                long now = System.currentTimeMillis();
                if (now - lastGuideSoundAt >= 700) {
                    lastGuideSoundAt = now;
                    vibrate(25);
                }
                return;
            }
            if (soundPool == null || guideSound <= 0) return;
            float rate = Math.min(1.6f, 0.85f + conf * 0.55f);
            float vol = (0.30f + conf * 0.35f) * soundScale();
            if (guideStream == 0) {
                guideStream = soundPool.play(guideSound, vol, vol,
                    1, -1, rate);
            } else {
                soundPool.setRate(guideStream, rate);
                soundPool.setVolume(guideStream, vol, vol);
            }
        }

        void stopGuidance() {
            if (soundPool != null && guideStream != 0) {
                soundPool.stop(guideStream);
            }
            guideStream = 0;
        }

        void foundSound() {
            stopGuidance();
            if (silentOrVibrate()) { vibrate(120); return; }
            if (soundPool != null && foundSound > 0) {
                float fv = 0.85f * soundScale();
                if (fv > 0) soundPool.play(foundSound, fv, fv, 1, 0, 1f);
            }
        }

        // ---------- frame analysis ----------
        long lastFrameAt;
        void onFrame(ImageReader reader) {
            Image image = null;
            try {
                image = reader.acquireLatestImage();
                if (image == null) return;
                long now = System.currentTimeMillis();
                if (!modelReady || now - lastFrameAt < 150) return;
                lastFrameAt = now;
                Bitmap bmp = yuvToBitmap(image);
                if (bmp == null) return;
                analyse(bmp);
            } catch (Throwable ignored) {
            } finally {
                if (image != null) image.close();
            }
        }

        Bitmap yuvToBitmap(Image image) {
            // Centre square only: converting the whole frame was
            // wasted work; the note fills the centre.
            int fullW = image.getWidth(), fullH = image.getHeight();
            int w = Math.min(fullW, fullH), h = w;
            int xOff = (fullW - w) / 2, yOff = (fullH - h) / 2;
            Image.Plane[] planes = image.getPlanes();
            ByteBuffer yBuf = planes[0].getBuffer();
            ByteBuffer uBuf = planes[1].getBuffer();
            ByteBuffer vBuf = planes[2].getBuffer();
            int yStride = planes[0].getRowStride();
            int uvStride = planes[1].getRowStride();
            int uvPixel = planes[1].getPixelStride();
            int[] pixels = new int[w * h];
            for (int row = 0; row < h; row++) {
                for (int col = 0; col < w; col++) {
                    int yv = yBuf.get((row + yOff) * yStride
                        + col + xOff) & 0xFF;
                    int uvIndex = ((row + yOff) / 2) * uvStride
                        + ((col + xOff) / 2) * uvPixel;
                    int uv = uBuf.get(uvIndex) & 0xFF;
                    int vv = vBuf.get(uvIndex) & 0xFF;
                    int r = (int) (yv + 1.402 * (vv - 128));
                    int g = (int) (yv - 0.344 * (uv - 128)
                        - 0.714 * (vv - 128));
                    int b = (int) (yv + 1.772 * (uv - 128));
                    pixels[row * w + col] = 0xFF000000
                        | (clamp(r) << 16) | (clamp(g) << 8)
                        | clamp(b);
                }
            }
            Bitmap bmp = Bitmap.createBitmap(pixels, w, h,
                Bitmap.Config.ARGB_8888);
            // Camera sensors are landscape; the note is usually
            // held portrait in front of a portrait phone, so
            // also try the rotated view in analyse() by keeping
            // the square centre crop (rotation handled there).
            return bmp;
        }

        int clamp(int v) {
            return v < 0 ? 0 : (v > 255 ? 255 : v);
        }

        void analyse(Bitmap bmp) {
            // centre square, then 224x224, upright and rotated
            int side = Math.min(bmp.getWidth(), bmp.getHeight());
            int x = (bmp.getWidth() - side) / 2;
            int y = (bmp.getHeight() - side) / 2;
            Bitmap square = Bitmap.createBitmap(bmp, x, y, side,
                side);
            Bitmap small = Bitmap.createScaledBitmap(square, 224,
                224, true);
            float[] best = classify(small);
            // Rotated pass only when the upright pass is unsure:
            // most notes read upright, and skipping the second
            // pass keeps the answer near one second.
            if (best[2] < 0.78f) {
                android.graphics.Matrix m =
                    new android.graphics.Matrix();
                m.postRotate(90);
                Bitmap rot = Bitmap.createBitmap(small, 0, 0,
                    224, 224, m, true);
                float[] rotResult = classify(rot);
                if (better(rotResult, best)) best = rotResult;
                m = new android.graphics.Matrix();
                m.postRotate(270);
                rot = Bitmap.createBitmap(small, 0, 0, 224, 224,
                    m, true);
                rotResult = classify(rot);
                if (better(rotResult, best)) best = rotResult;
            }
            // Half-visible or side-positioned note: if still
            // unsure, try offset squares (left/right/top/bottom)
            // so the note does not have to be centred. A steady
            // strong reading from any position is accepted by
            // the same stability rule in onPrediction.
            if (best[2] < 0.80f && bmp.getWidth() > side) {
                int[] offs = {0, bmp.getWidth() - side};
                for (int ox : offs) {
                    Bitmap sq = Bitmap.createBitmap(bmp, ox, y,
                        side, side);
                    Bitmap sm = Bitmap.createScaledBitmap(sq,
                        224, 224, true);
                    float[] r = classify(sm);
                    if (better(r, best)) best = r;
                }
            }
            if (best[2] < 0.80f && bmp.getHeight() > side) {
                int[] offs = {0, bmp.getHeight() - side};
                for (int oy : offs) {
                    Bitmap sq = Bitmap.createBitmap(bmp, x, oy,
                        side, side);
                    Bitmap sm = Bitmap.createScaledBitmap(sq,
                        224, 224, true);
                    float[] r = classify(sm);
                    if (better(r, best)) best = r;
                }
            }
            // keep a wide copy for the suspicious-sign check
            Bitmap wide = Bitmap.createScaledBitmap(bmp, 448, 448,
                true);
            synchronized (this) { lastFrame = wide; }
            frameStats(small);
            int denom = (int) best[0];
            int face = (int) best[1];
            float conf = best[2];
            onPrediction(denom, face, conf, best[3]);
        }

        /** A view only wins when a note is likely present in
         *  it; otherwise background views cannot outvote. */
        boolean better(float[] a, float[] b) {
            float sa = a[3] >= 0.85f ? a[2] : a[3] * 0.5f;
            float sb = b[3] >= 0.85f ? b[2] : b[3] * 0.5f;
            return sa > sb;
        }

        /** Returns {denomination, face 1/2, confidence,
         *  note-presence probability}. */
        float[] classify(Bitmap small) {
            int[] px = new int[224 * 224];
            small.getPixels(px, 0, 224, 0, 0, 224, 224);
            float[] input = new float[224 * 224 * 3];
            for (int i = 0; i < px.length; i++) {
                input[i * 3] = ((px[i] >> 16) & 0xFF) / 255f;
                input[i * 3 + 1] = ((px[i] >> 8) & 0xFF) / 255f;
                input[i * 3 + 2] = (px[i] & 0xFF) / 255f;
            }
            try {
                OnnxTensor tensor = OnnxTensor.createTensor(
                    OrtEnvironment.getEnvironment(),
                    FloatBuffer.wrap(input),
                    new long[]{1, 224, 224, 3});
                OrtSession.Result result = ort.run(
                    java.util.Collections.singletonMap(
                        "input", tensor));
                float[][] out = (float[][]) result.get(0)
                    .getValue();
                tensor.close();
                result.close();
                float[] emb = out[0];
                float[] hidden = new float[b1.length];
                for (int j = 0; j < hidden.length; j++) {
                    float sum = b1[j];
                    for (int i = 0; i < emb.length; i++) {
                        sum += ((emb[i] - mu[i]) / sd[i])
                            * w1[i][j];
                    }
                    hidden[j] = Math.max(0, sum);
                }
                float[] logits = new float[b2.length];
                float max = -1e9f;
                for (int j = 0; j < logits.length; j++) {
                    float sum = b2[j];
                    for (int i = 0; i < hidden.length; i++) {
                        sum += hidden[i] * w2[i][j];
                    }
                    logits[j] = sum;
                    if (sum > max) max = sum;
                }
                float[] p = new float[logits.length];
                float totalP = 0;
                for (int j = 0; j < p.length; j++) {
                    p[j] = (float) Math.exp(logits[j] - max);
                    totalP += p[j];
                }
                for (int j = 0; j < p.length; j++) p[j] /= totalP;
                int bestIdx = 0;
                float bestConf = -1;
                for (int i = 0; i < denominations.length; i++) {
                    float conf = p[i * 2] + p[i * 2 + 1];
                    if (conf > bestConf) {
                        bestConf = conf;
                        bestIdx = i;
                    }
                }
                int face = p[bestIdx * 2] >= p[bestIdx * 2 + 1]
                    ? 1 : 2;
                return new float[]{denominations[bestIdx], face,
                    bestConf, presence(emb)};
            } catch (Throwable t) {
                return new float[]{-1, 0, 0, 0};
            }
        }

        /** Trained note-presence probability from the same
         *  embedding. Measured on held-out data 2026-12-21:
         *  at 0.85, about 99.7% of real notes and 99% of
         *  partial/dark/blurred notes pass, 0% of held-out
         *  non-note scenes passed. */
        float presence(float[] emb) {
            if (pW1 == null) return 0;
            float[] hidden = new float[pB1.length];
            for (int j = 0; j < hidden.length; j++) {
                float sum = pB1[j];
                for (int i = 0; i < emb.length; i++) {
                    sum += ((emb[i] - pMu[i]) / pSd[i])
                        * pW1[i][j];
                }
                hidden[j] = Math.max(0, sum);
            }
            float l0 = pB2[0], l1 = pB2[1];
            for (int i = 0; i < hidden.length; i++) {
                l0 += hidden[i] * pW2[i][0];
                l1 += hidden[i] * pW2[i][1];
            }
            float m = Math.max(l0, l1);
            double e0 = Math.exp(l0 - m), e1 = Math.exp(l1 - m);
            return (float) (e1 / (e0 + e1));
        }

        void frameStats(Bitmap small) {
            int[] px = new int[224 * 224];
            small.getPixels(px, 0, 224, 0, 0, 224, 224);
            long sum = 0;
            for (int c : px) {
                sum += ((c >> 16) & 0xFF) + ((c >> 8) & 0xFF)
                    + (c & 0xFF);
            }
            lastBrightness = sum / (float) (px.length * 3);
            // Presence measures: a printed note, even half or
            // side-on, has colour, print edges and varied light
            // and dark areas. A plain table, wall or hand has
            // very little of these, even when the value model
            // (which must always pick some value) sounds sure.
            double satSum = 0, greySum = 0, greySq = 0;
            int edgeCount = 0, edgeTotal = 0;
            for (int row = 0; row < 224; row += 2) {
                for (int col = 0; col < 224; col += 2) {
                    int c = px[row * 224 + col];
                    int r = (c >> 16) & 0xFF;
                    int g = (c >> 8) & 0xFF;
                    int b = c & 0xFF;
                    int mx = Math.max(r, Math.max(g, b));
                    int mn = Math.min(r, Math.min(g, b));
                    satSum += mx == 0 ? 0
                        : (mx - mn) / (double) mx;
                    int gy = (r + g + b) / 3;
                    greySum += gy;
                    greySq += (double) gy * gy;
                    if (col + 2 < 224 && row + 2 < 224) {
                        int gx = Math.abs(gy
                            - grey(px[row * 224 + col + 2]));
                        int gz = Math.abs(gy
                            - grey(px[(row + 2) * 224 + col]));
                        if (gx + gz > 36) edgeCount++;
                        edgeTotal++;
                    }
                }
            }
            int samples = 112 * 112;
            lastSaturation = (float) (satSum / samples);
            lastEdgeFrac = edgeTotal == 0 ? 0
                : edgeCount / (float) edgeTotal;
            double mean = greySum / samples;
            lastStdDev = (float) Math.sqrt(Math.max(0,
                greySq / samples - mean * mean));
            double lapSum = 0;
            int count = 0;
            for (int row = 1; row < 223; row += 2) {
                for (int col = 1; col < 223; col += 2) {
                    int i = row * 224 + col;
                    int centre = grey(px[i]);
                    int lap = -4 * centre + grey(px[i - 224])
                        + grey(px[i + 224]) + grey(px[i - 1])
                        + grey(px[i + 1]);
                    lapSum += lap * lap;
                    count++;
                }
            }
            lastSharpness = (float) (lapSum / Math.max(1, count));
        }

        int grey(int c) {
            return (((c >> 16) & 0xFF) + ((c >> 8) & 0xFF)
                + (c & 0xFF)) / 3;
        }

        void guide(String message) {
            long now = System.currentTimeMillis();
            if (message.equals(lastGuide)
                    && now - lastGuideAt < 8000) return;
            if (now - lastGuideAt < 3500) return;
            lastGuide = message;
            lastGuideAt = now;
            act.runOnUiThread(new Runnable() {
                public void run() {
                    if (act.isCurrent(screen)) {
                        screen.announce(message);
                    }
                }
            });
        }

        void resetCandidate() {
            candDenom = -1; candFace = 0; candFrames = 0;
            candMisses = 0; candConfSum = 0; candSince = 0;
        }

        /** Printed-note presence, deliberately lenient so a
         *  half-visible or side-positioned note still passes:
         *  it only rejects plain surfaces with almost no
         *  colour, print edges or light variation. */
        boolean noteLikelyPresent() {
            return lastEdgeFrac >= 0.012f
                && lastSaturation >= 0.045f
                && lastStdDev >= 11f;
        }

        void confirmRemoval() {
            removalFrames = 0;
            boolean wasWaiting = waitingRemoval;
            waitingRemoval = false;
            notePresent = false;
            presentDenom = -1;
            presentFace = 0;
            resetCandidate();
            stopGuidance();
            // lastAnnounced/detail intentionally kept for swipe.
            if (wasWaiting && counting) {
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (act.isCurrent(screen)) {
                            screen.announce("Note removed. "
                                + "Show the next note.");
                        }
                    }
                });
            }
        }

        void onPrediction(final int denom, final int face,
                final float conf, final float presence) {
            if (denom < 0) return;
            boolean present = presence >= 0.85f
                && noteLikelyPresent();
            // Guidance only while a printed note is plausibly
            // in front and being recognised; never for a plain
            // surface, and it stops quickly when the note goes.
            if (present && conf >= 0.60f) guidanceSound(conf);
            if (!present || conf < 0.60f) {
                resetCandidate();
                lowFrames++;
                if (lowFrames >= 3) stopGuidance();
                // Removal after about 1.5 seconds with no note
                // recognised OR no printed note in front, so a
                // brief flicker never lets the same note count
                // again, and a plain surface ends the latch
                // even if the value model sounds sure about it.
                if (!present || conf < 0.50f) removalFrames++;
                else removalFrames = 0;
                if (removalFrames >= 10
                        && (notePresent || waitingRemoval)) {
                    confirmRemoval();
                } else if (removalFrames >= 10) {
                    removalFrames = 0;
                }
                if (lastBrightness >= 0 && lastBrightness < 45
                        && !torchOn) {
                    if (!torchAutoAnnounced) {
                        torchAutoAnnounced = true;
                        torchOn = true;
                        act.runOnUiThread(new Runnable() {
                            public void run() {
                                Ui.relabel(torchBtn,
                                    "Turn flashlight off");
                                sendRequest();
                                screen.announce("It is dark. "
                                    + "Flashlight turned on.");
                            }
                        });
                    }
                } else if (present && lastSharpness < 60) {
                    guide("The picture is not clear. Hold the "
                        + "note flat and still, a little "
                        + "further away.");
                } else if (present) {
                    guide("No note recognised yet. Show the "
                        + "whole note to the camera.");
                }
                return;
            }
            lowFrames = 0;
            removalFrames = 0;
            // Already announced and not yet removed: the same
            // note can never sound again, however the phone is
            // moved. A different value/side must still prove
            // itself below before it replaces the detail.
            if (notePresent) {
                // Latched until removal is confirmed: no value
                // or side change can announce/count again.
                resetCandidate();
                return;
            }
            // Consecutive stability only: same value and side
            // in a row (one weaker frame forgiven), strong
            // average confidence, spanning about one second of
            // staying still. Any change restarts the wait, so
            // shaking or a glimpse can never announce/count.
            long now = System.currentTimeMillis();
            if (candDenom >= 0 && (now - candSince > 2500
                    || now - candLastAt > 700)) {
                resetCandidate();
            }
            if (denom != candDenom || face != candFace) {
                if (conf < 0.70f) {
                    resetCandidate();
                    guide("Not sure yet. Hold the whole note "
                        + "flat and still in good light.");
                    return;
                }
                candDenom = denom; candFace = face;
                candFrames = 1; candMisses = 0;
                candConfSum = conf; candSince = now;
                candLastAt = now;
                return;
            }
            candLastAt = now;
            if (conf >= 0.70f) {
                candFrames++;
                candConfSum += conf;
            } else if (++candMisses > 1) {
                resetCandidate();
                return;
            }
            int need = counting ? 5 : 4;
            float needConf = counting ? 0.88f : 0.85f;
            long needSpan = counting ? 1100 : 900;
            float avgConf = candFrames == 0 ? 0
                : candConfSum / candFrames;
            if (candFrames < need || avgConf < needConf
                    || now - candSince < needSpan) {
                if (conf < 0.75f) {
                    guide("Not sure yet. Hold the whole note "
                        + "flat and still in good light.");
                }
                return;
            }
            final float announceConf = avgConf;
            resetCandidate();
            act.runOnUiThread(new Runnable() {
                public void run() {
                    announceNote(denom, face, announceConf);
                }
            });
        }

        // Announcement language (owner order): the note's own
        // national language + English, taken from the currency
        // definition (Pakistan Urdu, India Hindi, a future
        // currency its own). If the app language already is
        // that national language, it is spoken first; otherwise
        // English first, then the national language. A currency
        // with no second language is spoken in English once.
        // Labels and the swipe detail follow the same rule.
        String localDigits(long n) {
            if (def.digitBase == 0) return String.valueOf(n);
            String digits = String.valueOf(n);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < digits.length(); i++) {
                sb.append((char) (def.digitBase
                    + digits.charAt(i) - '0'));
            }
            return sb.toString();
        }
        String localSide(int face) {
            return face == 1 ? def.localFront : def.localBack;
        }
        String localAmount(long n) {
            return localDigits(n) + " " + def.localUnit;
        }
        boolean localFirst() {
            return def.hasLocal()
                && def.localLang.equals(Lang.current(act));
        }
        String bilingual(String english, String local) {
            if (!def.hasLocal()) return english + ".";
            return localFirst() ? local + ". " + english + "."
                : english + ". " + local + ".";
        }
        String localTotalAmount(long n) {
            return def.localTotal + " " + localAmount(n);
        }

        void speakAfterFound(final String message) {
            foundSound();
            // Found sound is about 0.7s; speak only after it
            // finishes so the two never overlap.
            new Handler(android.os.Looper.getMainLooper())
                .postDelayed(new Runnable() {
                    public void run() {
                        if (act.isCurrent(screen)) {
                            screen.announce(message);
                        }
                    }
                }, 800);
        }

        void announceNote(int denom, int face, float conf) {
            // Stable result: never rewrite or re-announce the
            // same note, so swiping does not repeat it.
            if (notePresent) return;
            notePresent = true;
            scheduleDisplayExpiry();
            presentDenom = denom;
            presentFace = face;
            String side = face == 1 ? "front side" : "back side";
            detailLine.setText(bilingual(
                "Value " + denom + " " + def.unitPlural + ", " + side
                    + " showing. Confidence about "
                    + Math.round(conf * 100) + " percent. "
                    + "This does not confirm the note is genuine",
                localAmount(denom) + def.localSep + localSide(face)));
            if (counting) {
                waitingRemoval = true;
                total += denom;
                noteCount++;
                for (int i = 0;
                        i < def.denominations.length; i++) {
                    if (def.denominations[i] == denom) {
                        denomCounts[i]++;
                        break;
                    }
                }
                lastAnnounced = denom;
                lastFace = face;
                lastConf = conf;
                paintCount();
                resultLine.setText(bilingual(
                    denom + " " + def.unitPlural + ", " + side
                        + ". Total " + total + " "
                        + def.unitPlural,
                    localAmount(denom) + def.localSep
                        + localSide(face) + def.localSep
                        + localTotalAmount(total)));
                speakAfterFound(bilingual(
                    denom + " " + def.unitPlural + ". Total "
                        + total + " " + def.unitPlural
                        + ". Remove this note and show "
                        + "the next one",
                    localAmount(denom) + def.localSep
                        + localTotalAmount(total)));
                readSerialAndYear(denom, face, conf);
                return;
            }
            lastAnnounced = denom;
            lastFace = face;
            lastConf = conf;
            resultLine.setText(bilingual(
                denom + " " + def.unitPlural + ", " + side
                    + " showing",
                localAmount(denom) + def.localSep + localSide(face)));
            speakAfterFound(bilingual(
                denom + " " + def.unitPlural + ", " + side
                    + " showing",
                localAmount(denom) + def.localSep + localSide(face)));
            readSerialAndYear(denom, face, conf);
        }


        void scheduleDisplayExpiry() {
            if (displayExpiry != null) {
                displayHandler.removeCallbacks(displayExpiry);
            }
            displayExpiry = new Runnable() {
                public void run() {
                    displayExpiry = null;
                    lastAnnounced = -1;
                    lastFace = 0;
                    detailSeq++;
                    if (act.isCurrent(screen)) {
                        resultLine.setText("Ready. Show a "
                            + currencyName + " note to the "
                            + "camera.");
                        detailLine.setText("Details will "
                            + "appear here: value, side, "
                            + "serial number and printed year "
                            + "when they can be read clearly. "
                            + "Swipe to hear them.");
                    }
                }
            };
            displayHandler.postDelayed(displayExpiry, 90000);
        }

        int detailSeq;
        /**
         * Serial number + printed year, detail swipe only, read
         * AFTER the value announcement so speed is untouched.
         * Strict patterns only; anything unclear is reported as
         * not read clearly. Never invented.
         */
        void readSerialAndYear(final int denom, final int face,
                final float conf) {
            final Bitmap frame;
            synchronized (this) { frame = lastFrame; }
            if (frame == null) return;
            final int seq = ++detailSeq;
            new Thread(new Runnable() {
                public void run() {
                    // Try the frame upright and turned, plus a
                    // contrast-stretched copy; accept a serial
                    // only when the same reading appears in two
                    // passes or one pass is very confident, so a
                    // wrong serial is not announced.
                    java.util.Map<String,Integer> serialVotes =
                        new java.util.HashMap<String,Integer>();
                    java.util.Map<String,Integer> yearVotes =
                        new java.util.HashMap<String,Integer>();
                    String serial = "";
                    String year = "";
                    for (int pass = 0; pass < 3; pass++) {
                        Bitmap big = Bitmap.createScaledBitmap(
                            frame, 896, 896, true);
                        if (pass > 0) {
                            android.graphics.Matrix m =
                                new android.graphics.Matrix();
                            m.postRotate(pass == 1 ? 90 : 270);
                            big = Bitmap.createBitmap(big, 0, 0,
                                896, 896, m, true);
                        }
                        String[] r = Ocr.readCashDetail(act, big);
                        String text = r[0].toUpperCase(
                            java.util.Locale.ENGLISH)
                            .replaceAll("[^A-Z0-9 ]", " ");
                        int ocrConf = 0;
                        try {
                            ocrConf = Integer.parseInt(r[1]);
                        } catch (Exception ignored) {}
                        if (ocrConf < 40) continue;
                        java.util.regex.Matcher mm =
                            def.serialPattern.isEmpty() ? null
                            : java.util.regex.Pattern.compile(
                                def.serialPattern)
                                .matcher(text);
                        if (mm != null && mm.find()) {
                            String cand = mm.group(1) + " "
                                + mm.group(2);
                            int v = serialVotes.containsKey(cand)
                                ? serialVotes.get(cand) + 1 : 1;
                            if (ocrConf >= 70) v += 1;
                            serialVotes.put(cand, v);
                        }
                        mm = java.util.regex.Pattern.compile(
                            "\\b(19[5-9]\\d|20[0-2]\\d)\\b")
                            .matcher(text);
                        while (mm.find()) {
                            String y = mm.group(1);
                            if (!y.equals(String.valueOf(denom))) {
                                int v = yearVotes.containsKey(y)
                                    ? yearVotes.get(y) + 1 : 1;
                                if (ocrConf >= 70) v += 1;
                                yearVotes.put(y, v);
                                break;
                            }
                        }
                    }
                    for (java.util.Map.Entry<String,Integer> e
                            : serialVotes.entrySet()) {
                        if (e.getValue() >= 2) serial = e.getKey();
                    }
                    for (java.util.Map.Entry<String,Integer> e
                            : yearVotes.entrySet()) {
                        if (e.getValue() >= 2) year = e.getKey();
                    }
                    final String detail = "Value " + denom
                        + " " + def.unitPlural + ", "
                        + (face == 1 ? "front side"
                            : "back side") + " showing. Confidence "
                        + "about " + Math.round(conf * 100)
                        + " percent. Serial number: "
                        + (serial.isEmpty()
                            ? "not read clearly." : serial + ".")
                        + " Printed year: "
                        + (year.isEmpty()
                            ? "not read clearly." : year + ".")
                        + " This does not confirm the note is "
                        + "genuine."
                        + (def.hasLocal()
                            ? " " + localAmount(denom)
                                + def.localSep + localSide(face)
                                + "."
                            : "");
                    act.runOnUiThread(new Runnable() {
                        public void run() {
                            if (seq == detailSeq
                                    && act.isCurrent(screen)) {
                                detailLine.setText(detail);
                            }
                        }
                    });
                }
            }, "bcw-cash-detail").start();
        }

        void vibrate(long ms) {
            try {
                Vibrator v = (Vibrator) act.getSystemService(
                    Context.VIBRATOR_SERVICE);
                if (v != null && v.hasVibrator()) v.vibrate(ms);
            } catch (Throwable ignored) {}
        }

        // ---------- suspicious-sign check ----------
        void suspiciousCheck() {
            final Bitmap frame;
            synchronized (this) { frame = lastFrame; }
            if (frame == null || lastAnnounced < 0) {
                screen.announce("First show the note until its "
                    + "value is announced, in good light, then "
                    + "press this check.");
                return;
            }
            new Thread(new Runnable() {
                public void run() {
                    final String[] verdict = checkFrame(frame);
                    act.runOnUiThread(new Runnable() {
                        public void run() {
                            detailLine.setText(verdict[1]);
                            screen.announce(verdict[0]);
                            if (verdict[0].startsWith(
                                    "Suspicious")) {
                                vibrate(350);
                            }
                        }
                    });
                }
            }, "bcw-cash-check").start();
        }

        /**
         * Visible-sign heuristics only. Returns
         * {announcement, swipe detail}. Never says genuine.
         */
        String[] checkFrame(Bitmap frame) {
            int w = frame.getWidth(), h = frame.getHeight();
            int[] px = new int[w * h];
            frame.getPixels(px, 0, w, 0, 0, w, h);
            double satSum = 0, brightSum = 0;
            for (int c : px) {
                int r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF,
                    b = c & 0xFF;
                int mx = Math.max(r, Math.max(g, b));
                int mn = Math.min(r, Math.min(g, b));
                satSum += mx == 0 ? 0 : (mx - mn) / (double) mx;
                brightSum += (r + g + b) / 3.0;
            }
            double sat = satSum / px.length;
            double bright = brightSum / px.length;
            double lapVar = 0, lapMean = 0;
            int count = 0;
            for (int row = 1; row < h - 1; row++) {
                for (int col = 1; col < w - 1; col++) {
                    int i = row * w + col;
                    int lap = -4 * grey(px[i])
                        + grey(px[i - w]) + grey(px[i + w])
                        + grey(px[i - 1]) + grey(px[i + 1]);
                    lapMean += lap;
                    count++;
                }
            }
            lapMean /= Math.max(1, count);
            for (int row = 1; row < h - 1; row++) {
                for (int col = 1; col < w - 1; col++) {
                    int i = row * w + col;
                    int lap = -4 * grey(px[i])
                        + grey(px[i - w]) + grey(px[i + w])
                        + grey(px[i - 1]) + grey(px[i + 1]);
                    lapVar += (lap - lapMean) * (lap - lapMean);
                }
            }
            lapVar /= Math.max(1, count);
            double lapNorm = lapVar / (255.0 * 255.0);
            List<String> signs = new ArrayList<String>();
            if (sat < 0.10) {
                signs.add("almost no colour, like a black and "
                    + "white photocopy");
            }
            if (lapNorm < 0.002 && sat < 0.18) {
                signs.add("print looks soft and washed out, "
                    + "like a print or photocopy");
            }
            String detail = "Check details: colour strength "
                + Math.round(sat * 100) + " percent, print "
                + "sharpness " + Math.round(lapNorm * 10000)
                + ", light level " + Math.round(bright)
                + ". A good fake note may show none of these "
                + "signs. Only a bank can confirm a note.";
            if (bright < 40) {
                return new String[]{
                    "Not sure. The light is too low for this "
                    + "check. Move to good light and check "
                    + "again. This cannot confirm the note is "
                    + "genuine.", detail};
            }
            if (!signs.isEmpty()) {
                StringBuilder sb = new StringBuilder();
                for (String s : signs) {
                    if (sb.length() > 0) sb.append("; ");
                    sb.append(s);
                }
                return new String[]{
                    "Suspicious. This note looks suspicious: "
                    + sb + ". Do not rely on it. Get it checked "
                    + "at a bank or by a trusted person.",
                    detail};
            }
            return new String[]{
                "No suspicious sign found in this check, but "
                + "this does not confirm the note is genuine. "
                + "A good fake note may not be caught.",
                detail};
        }
    }
}
