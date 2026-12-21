package __PACKAGE__;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import android.content.Context;
import android.graphics.Bitmap;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.FloatBuffer;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import org.json.JSONObject;

/**
 * Kraken PP-OCRv6-small recognizer (Apache-2.0 model) with a
 * home-grown line segmenter, for Arabic-script (Urdu) pages.
 * Offline after a one-time model download; no document data
 * ever leaves the phone. Tesseract (Ocr) stays the default and
 * the fallback: the caller decides when to try this and must
 * catch any failure from readPage and fall back.
 *
 * Measured on the owner's novel (GT column, 14 lines):
 * this pipeline CER 23.6 vs Tesseract ~42 and kraken's own
 * bbox segmenter 27.0. Better, not readable: roughly one in
 * four characters still wrong on small Nastaliq print, and a
 * dense 4-column page takes of the order of 1-2 minutes on a
 * phone. Label it honestly; use it as an explicit better-
 * reading path with progress, never a silent default.
 *
 * Segmentation (mirrors segment_proto.py exactly): column
 * upscale to ~1700 px wide (Lanczos-3, integer scale 1..6),
 * unsharp, Otsu binarise, row ink projection, line pitch by
 * autocorrelation, line centres = greedy projection peaks,
 * cuts at projection valleys between centres. Nastaliq lines
 * overlap vertically, so plain blank-band splitting fails;
 * peak centres spaced by the measured pitch do not.
 */
public final class KrakenOcr {
    private KrakenOcr() {}

    // ---- coordinator: set these three, then ship ----
    /** Base URL the model parts are hosted under (ends with /).
     *  Parts are MODEL_PARTS_BASE + "rec_fp32.ort.part0" ...
     *  ".part" + (MODEL_PARTS-1), concatenated in order they are
     *  exactly rec_fp32.ort. Codec is MODEL_PARTS_BASE +
     *  "codec.json". See partUrl()/codecUrl() if the hosting
     *  scheme differs; those two methods are the only place
     *  that knows the scheme. */
    static final String MODEL_PARTS_BASE =
        "https://raw.githubusercontent.com/bcw786-blip/bcw-tools-Pro/main/model-kraken-v1/";
    static final int MODEL_PARTS = 30;
    // ---- fixed model identity (vendor pack, verified) ----
    static final String MODEL_SHA256 =
        "f8851a6fa0ab3b43d4e60f40dd88da89fe53bd7b70a8de55f976ff996db57942";
    static final long MODEL_BYTES = 13074200L;
    static final String CODEC_SHA256 =
        "8bab3fcd4108baa2fadcbc0069acf5dfb478869fdd11908602c0ebf2db1c3d35";
    static final long CODEC_BYTES = 22352L;

    // ---- segmentation constants (measured, segment_proto.py) ----
    private static final int TARGET_COL_WIDTH = 1700;
    private static final int MAX_SCALE = 6;
    private static final int MAX_SCALED_PIXELS = 9000000;
    private static final double SHARPEN = 4.0;   // unsharp amount
    private static final int TH_OFFSET = -10;      // added to Otsu
    private static final double OVERLAP = 0.12;  // of pitch, each side

    private static volatile String statusLine = "";
    private static boolean downloadRunning = false;
    private static volatile Runnable modelReadyListener = null;
    private static String[] codecCache = null;
    // Model session kept for the process: creating it again for
    // every page re-read and re-optimised the whole model each
    // time. readPage is synchronized, so one page uses it at once.
    private static OrtSession sessionCache = null;

    /** English progress line for the reader, or empty. */
    public static String statusLine() { return statusLine; }
    private static volatile int downloadPercent = -1;
    public static int downloadPercent() { return downloadPercent; }
    public static String downloadLabel() {
        return downloadPercent >= 0
            ? "Downloading the better Urdu reading model" : "";
    }

    /**
     * One listener, run on the download thread after the model
     * is verified and in place. The reader uses it to re-read
     * pages that were read with the standard engine while the
     * download was still running; without it those pages stayed
     * garbled for the whole session (v2.4.0 novel page 4).
     */
    public static void setModelReadyListener(Runnable listener) {
        modelReadyListener = listener;
    }

    private static File krakenDir(Context ctx) {
        File dir = new File(new File(ctx.getFilesDir(), "ocr"), "kraken");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    private static File modelFile(Context ctx) {
        return new File(krakenDir(ctx), "rec_fp32.ort");
    }

    private static File codecFile(Context ctx) {
        return new File(krakenDir(ctx), "codec.json");
    }

    /** Cheap readiness check (exact sizes; full sha256 was
     *  verified at download time before the atomic rename). */
    public static boolean modelReady(Context ctx) {
        File m = modelFile(ctx), c = codecFile(ctx);
        return m.isFile() && m.length() == MODEL_BYTES
            && c.isFile() && c.length() == CODEC_BYTES;
    }

    private static String partUrl(int i) {
        return MODEL_PARTS_BASE + "part" + (i < 10 ? "0" : "") + i + ".txt";
    }

    private static String codecUrl() {
        return MODEL_PARTS_BASE + "codec.json";
    }

    /**
     * Download the model once, in the background, into private
     * storage (filesDir/ocr/kraken/). Hash-verified and renamed
     * into place only when complete, so a half download never
     * breaks reading; on any failure the partial files are
     * deleted and a later call retries. No-op when ready, when
     * a download is already running, or while the coordinator
     * has not set MODEL_PARTS_BASE yet.
     */
    public static synchronized void ensureModelDownload(final Context ctx) {
        // Running or ready: nothing to do. A failed (or deleted)
        // model retries on this later call, as before.
        if (downloadRunning || modelReady(ctx)) return;
        if (MODEL_PARTS_BASE.indexOf("PLACEHOLDER") >= 0) return;
        downloadRunning = true;
        final Context app = ctx.getApplicationContext();
        new Thread(new Runnable() {
            public void run() {
                try {
                    downloadPercent = 0;
                    statusLine = "Downloading the better Urdu reading "
                        + "model once. After this it works offline.";
                    downloadVerified(codecUrl(), codecFile(app),
                        CODEC_BYTES, CODEC_SHA256, 0, MODEL_BYTES + CODEC_BYTES);
                    File tmp = new File(modelFile(app).getAbsolutePath()
                        + ".part");
                    long done = CODEC_BYTES;
                    FileOutputStream out = new FileOutputStream(tmp);
                    try {
                        for (int i = 0; i < MODEL_PARTS; i++) {
                            done = downloadInto(partUrl(i), out, done,
                                MODEL_BYTES + CODEC_BYTES);
                        }
                    } finally {
                        out.close();
                    }
                    if (tmp.length() != MODEL_BYTES
                            || !MODEL_SHA256.equals(sha256(tmp))) {
                        tmp.delete();
                        throw new Exception("model hash mismatch");
                    }
                    atomicRename(tmp, modelFile(app));
                    downloadPercent = -1;
                    statusLine = "Better Urdu reading model is ready. "
                        + "It now works offline.";
                    synchronized (KrakenOcr.class) {
                        downloadRunning = false;
                    }
                    Runnable listener = modelReadyListener;
                    if (listener != null) {
                        try { listener.run(); }
                        catch (Throwable ignored) {}
                    }
                } catch (Throwable t) {
                    // Offline or failed: standard reading keeps
                    // working; a later page retries the download.
                    downloadPercent = -1;
                    statusLine = "Better Urdu reading model could "
                        + "not be downloaded. Standard reading is "
                        + "being used for now; the download will "
                        + "be tried again later.";
                    synchronized (KrakenOcr.class) {
                        downloadRunning = false;
                    }
                }
            }
        }).start();
    }

    private static void downloadVerified(String url, File dest,
            long bytes, String sha, long doneBefore, long total)
            throws Exception {
        if (dest.isFile() && dest.length() == bytes
                && sha.equals(sha256(dest))) {
            return;
        }
        File tmp = new File(dest.getAbsolutePath() + ".part");
        FileOutputStream out = new FileOutputStream(tmp);
        try {
            downloadInto(url, out, doneBefore, total);
        } finally {
            out.close();
        }
        if (tmp.length() != bytes || !sha.equals(sha256(tmp))) {
            tmp.delete();
            throw new Exception("download hash mismatch: " + url);
        }
        atomicRename(tmp, dest);
    }

    /** Stream one URL into out, updating the progress line.
     *  Returns the new cumulative byte count. */
    private static long downloadInto(String url, FileOutputStream out,
            long done, long total) throws Exception {
        HttpURLConnection conn =
            (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(120000);
        InputStream raw = conn.getInputStream();
        // Model parts are base64 text (same hosting as APK parts);
        // decode while streaming so no large string is held.
        InputStream in = url.endsWith(".txt")
            ? new android.util.Base64InputStream(raw,
                android.util.Base64.DEFAULT) : raw;
        try {
            byte[] buf = new byte[65536];
            int n, lastPct = -1;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                done += n;
                int pct = (int) (done * 100 / Math.max(1, total));
                if (pct != lastPct) {
                    lastPct = pct;
                    downloadPercent = pct;
                    statusLine = "Downloading the better Urdu reading "
                        + "model once: " + pct + " percent. "
                        + "After this it works offline.";
                }
            }
        } finally {
            in.close();
            conn.disconnect();
        }
        return done;
    }

    private static void atomicRename(File tmp, File dest) throws Exception {
        if (tmp.renameTo(dest)) return;
        if (dest.exists()) dest.delete();
        if (!tmp.renameTo(dest)) {
            tmp.delete();
            throw new Exception("could not store downloaded model");
        }
    }

    private static String sha256(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        InputStream in = new FileInputStream(f);
        try {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        } finally {
            in.close();
        }
        StringBuilder sb = new StringBuilder(64);
        for (byte b : md.digest()) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    // ================= reading =================

    /**
     * Read one Arabic-script page bitmap. Returns recognised
     * lines in reading order (right column first), with an
     * empty string marking each column break, Urdu-normalised
     * like Ocr.normalize(.., "urd"). Empty lines are dropped.
     * Throws on any failure (model missing, native error,
     * interrupted) so the caller can fall back to Tesseract;
     * catch Throwable there, an OutOfMemoryError on a huge
     * page must also fall back, not crash the reader.
     * Runs on the caller's thread; check progress through
     * statusLine(). Interrupt the thread to cancel.
     */
    public static synchronized List<String> readPage(Context ctx, Bitmap page)
            throws Exception {
        if (!modelReady(ctx)) {
            throw new IllegalStateException(
                "Better reading model not downloaded yet");
        }
        String[] codec = loadCodec(ctx);
        List<int[]> cols = splitWideColumns(page,
            Ocr.detectColumns(page));
        if (cols.size() > 1) Collections.reverse(cols);  // RTL
        OrtEnvironment env = OrtEnvironment.getEnvironment();
        OrtSession session = sessionCache;
        try {
            if (session == null) {
                OrtSession.SessionOptions opts =
                    new OrtSession.SessionOptions();
                try {
                    opts.setIntraOpNumThreads(4);
                    opts.setOptimizationLevel(
                        OrtSession.SessionOptions.OptLevel.ALL_OPT);
                    session = env.createSession(
                        modelFile(ctx).getAbsolutePath(), opts);
                } finally {
                    try { opts.close(); } catch (Throwable ignored) {}
                }
                sessionCache = session;
            }
            List<String> out = new ArrayList<String>();
            for (int ci = 0; ci < cols.size(); ci++) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new InterruptedException("cancelled");
                }
                int x0 = Math.max(0, cols.get(ci)[0] - 4);
                int x1 = Math.min(page.getWidth(), cols.get(ci)[1] + 4);
                Column col = prepareColumn(page, x0, x1);
                List<int[]> boxes = segmentLines(col);
                boolean any = false;
                for (int li = 0; li < boxes.size(); li++) {
                    if (Thread.currentThread().isInterrupted()) {
                        throw new InterruptedException("cancelled");
                    }
                    statusLine = "Reading with the better Urdu model: "
                        + "column " + (ci + 1) + " of " + cols.size()
                        + ", line " + (li + 1) + " of " + boxes.size()
                        + ".";
                    String line = recognizeLine(env, session, codec,
                        col, boxes.get(li));
                    line = Ocr.normalize(line, "urd").trim();
                    if (line.length() > 0) {
                        out.add(line);
                        any = true;
                    }
                }
                if (any && ci < cols.size() - 1) out.add("");
            }
            statusLine = "";
            if (out.isEmpty()) {
                throw new Exception("No readable lines found");
            }
            return out;
        } catch (OrtException e) {
            statusLine = "";
            throw new Exception("Better reading failed", e);
        } finally {
            // Session stays cached for the next page (see above).
        }
    }

    /**
     * Safeguard: Ocr.detectColumns can merge two columns whose
     * gutter is narrow or dirty (measured on the novel scan:
     * the right page merged into one double-width column,
     * which would put two columns' lines in every crop).
     * Re-examine any column wider than 35% of the page and
     * split it at the weakest vertical ink valley in its
     * middle when that valley is near-blank (under 4% of rows
     * have ink; a true single column measures over 11%).
     */
    private static List<int[]> splitWideColumns(Bitmap page,
            List<int[]> cols) {
        List<int[]> out = new ArrayList<int[]>(cols);
        int pageW = page.getWidth(), pageH = page.getHeight();
        boolean changed = true;
        while (changed && out.size() < 6) {
            changed = false;
            for (int i = 0; i < out.size(); i++) {
                int x0 = out.get(i)[0], x1 = out.get(i)[1];
                int cw = x1 - x0;
                if (cw <= 0.35 * pageW) continue;
                int y0 = pageH / 20, y1 = pageH - pageH / 33;
                int[] ink = new int[cw];
                int[] row = new int[cw];
                int rows = 0;
                for (int y = y0; y < y1; y += 2) {
                    page.getPixels(row, 0, cw, x0, y, cw, 1);
                    for (int x = 0; x < cw; x++) {
                        int px = row[x];
                        int g = (((px >> 16) & 0xFF) * 299
                            + ((px >> 8) & 0xFF) * 587
                            + (px & 0xFF) * 114 + 500) / 1000;
                        if (g < 160) ink[x]++;
                    }
                    rows++;
                }
                if (rows == 0) continue;
                int lo = (int) (cw * 0.35), hi = (int) (cw * 0.65);
                int vx = lo;
                double best = Double.MAX_VALUE;
                for (int x = lo; x < hi; x++) {
                    double sm = 0;
                    for (int k = -2; k <= 2; k++) {
                        sm += ink[clamp(x + k, cw)];
                    }
                    sm /= 5.0;
                    if (sm < best) {
                        best = sm;
                        vx = x;
                    }
                }
                if (best / rows < 0.04) {
                    out.remove(i);
                    out.add(i, new int[]{x0 + vx, x1});
                    out.add(i, new int[]{x0, x0 + vx});
                    changed = true;
                    break;
                }
            }
        }
        return out;
    }

    private static synchronized String[] loadCodec(Context ctx)
            throws Exception {
        if (codecCache != null) return codecCache;
        File f = codecFile(ctx);
        byte[] data = new byte[(int) f.length()];
        InputStream in = new FileInputStream(f);
        try {
            int off = 0, n;
            while (off < data.length
                    && (n = in.read(data, off, data.length - off)) > 0) {
                off += n;
            }
        } finally {
            in.close();
        }
        JSONObject json = new JSONObject(new String(data, "UTF-8"));
        String[] codec = new String[1623];
        codec[0] = "";
        for (int i = 1; i < codec.length; i++) {
            codec[i] = json.optString(String.valueOf(i), "");
        }
        codecCache = codec;
        return codec;
    }

    // ---- column preparation: gray -> upscale -> sharpen -> ink ----

    private static final class Column {
        byte[] bin;   // 0 = ink, 255 = paper, row-major
        int w, h;
    }

    private static int chooseScale(int w, int h) {
        int s = (int) Math.round((double) TARGET_COL_WIDTH / Math.max(1, w));
        s = Math.max(1, Math.min(MAX_SCALE, s));
        while (s > 1 && (long) (w * s) * (h * s) > MAX_SCALED_PIXELS) s--;
        return s;
    }

    private static Column prepareColumn(Bitmap page, int x0, int x1) {
        int w = x1 - x0, h = page.getHeight();
        byte[] gray = new byte[w * h];
        int[] row = new int[w];
        for (int y = 0; y < h; y++) {
            page.getPixels(row, 0, w, x0, y, w, 1);
            for (int x = 0; x < w; x++) {
                int p = row[x];
                int g = (((p >> 16) & 0xFF) * 299
                    + ((p >> 8) & 0xFF) * 587
                    + (p & 0xFF) * 114 + 500) / 1000;
                gray[y * w + x] = (byte) g;
            }
        }
        int s = chooseScale(w, h);
        if (s > 1) {
            gray = lanczos3Upscale(gray, w, h, s);
            w *= s;
            h *= s;
        }
        sharpen(gray, w, h);
        int th = otsu(gray) + TH_OFFSET;
        th = Math.max(70, Math.min(215, th));
        for (int i = 0; i < gray.length; i++) {
            gray[i] = (gray[i] & 0xFF) < th ? (byte) 0 : (byte) 255;
        }
        Column col = new Column();
        col.bin = gray;
        col.w = w;
        col.h = h;
        return col;
    }

    /** Separable Lanczos-3 upscale by integer s. This is the
     *  measured winner (bilinear upscale cost ~4 CER points);
     *  Android's Bitmap scaling is only bilinear, hence manual.
     *  Weights are precomputed per output position (7 taps). */
    private static byte[] lanczos3Upscale(byte[] gray, int w, int h, int s) {
        float[] tmp = new float[h * w * s];       // horizontal pass
        int[][] startsX = new int[1][];
        float[][] weightsX = lanczosWeights(w, w * s, startsX);
        for (int y = 0; y < h; y++) {
            int srcRow = y * w, dstRow = y * w * s;
            for (int i = 0; i < w * s; i++) {
                float acc = 0f;
                int j0 = startsX[0][i];
                float[] wts = weightsX[i];
                for (int k = 0; k < 7; k++) {
                    int j = j0 + k;
                    if (j < 0) j = 0;
                    if (j >= w) j = w - 1;
                    acc += wts[k] * (gray[srcRow + j] & 0xFF);
                }
                tmp[dstRow + i] = acc;
            }
        }
        int W = w * s, H = h * s;
        byte[] out = new byte[W * H];
        int[][] startsY = new int[1][];
        float[][] weightsY = lanczosWeights(h, H, startsY);
        for (int i = 0; i < H; i++) {
            int j0 = startsY[0][i];
            float[] wts = weightsY[i];
            int dstRow = i * W;
            for (int x = 0; x < W; x++) {
                float acc = 0f;
                for (int k = 0; k < 7; k++) {
                    int j = j0 + k;
                    if (j < 0) j = 0;
                    if (j >= h) j = h - 1;
                    acc += wts[k] * tmp[j * W + x];
                }
                int v = Math.round(acc);
                out[dstRow + x] = (byte) (v < 0 ? 0 : v > 255 ? 255 : v);
            }
        }
        return out;
    }

    private static float[][] lanczosWeights(int inN, int outN,
            int[][] startsOut) {
        int[] starts = new int[outN];
        float[][] weights = new float[outN][7];
        double scale = (double) outN / inN;
        for (int i = 0; i < outN; i++) {
            double c = (i + 0.5) / scale - 0.5;
            int j0 = (int) Math.ceil(c - 3);
            starts[i] = j0;
            double tot = 0;
            for (int k = 0; k < 7; k++) {
                double x = c - (j0 + k);
                double wgt;
                if (Math.abs(x) < 1e-6) {
                    wgt = 1.0;
                } else if (Math.abs(x) >= 3) {
                    wgt = 0.0;
                } else {
                    wgt = (Math.sin(Math.PI * x) / (Math.PI * x))
                        * (Math.sin(Math.PI * x / 3) / (Math.PI * x / 3));
                }
                weights[i][k] = (float) wgt;
                tot += wgt;
            }
            for (int k = 0; k < 7; k++) weights[i][k] /= (float) tot;
        }
        startsOut[0] = starts;
        return weights;
    }

    /** Unsharp mask: g + SHARPEN * (g - boxBlur5x5(g)), in place. */
    private static void sharpen(byte[] gray, int w, int h) {
        if (SHARPEN == 0) return;
        byte[] hBlur = new byte[gray.length];
        for (int y = 0; y < h; y++) {
            int rowOff = y * w;
            int sum = 0;
            for (int x = -2; x <= 2; x++) {
                sum += gray[rowOff + clamp(x, w)] & 0xFF;
            }
            for (int x = 0; x < w; x++) {
                hBlur[rowOff + x] = (byte) ((sum + 2) / 5);
                sum -= gray[rowOff + clamp(x - 2, w)] & 0xFF;
                sum += gray[rowOff + clamp(x + 3, w)] & 0xFF;
            }
        }
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int sum = 0;
                for (int dy = -2; dy <= 2; dy++) {
                    sum += hBlur[clamp(y + dy, h) * w + x] & 0xFF;
                }
                double blur = sum / 25.0;
                int g = gray[y * w + x] & 0xFF;
                int v = (int) Math.round(g + SHARPEN * (g - blur));
                gray[y * w + x] =
                    (byte) (v < 0 ? 0 : v > 255 ? 255 : v);
            }
        }
    }

    private static int clamp(int i, int n) {
        return i < 0 ? 0 : i >= n ? n - 1 : i;
    }

    private static int otsu(byte[] gray) {
        long[] hist = new long[256];
        for (byte b : gray) hist[b & 0xFF]++;
        long total = gray.length;
        double sumAll = 0;
        for (int i = 0; i < 256; i++) sumAll += (double) i * hist[i];
        double best = -1;
        int bestTh = 160;
        long w0 = 0;
        double mu0 = 0;
        for (int i = 0; i < 256; i++) {
            w0 += hist[i];
            mu0 += (double) i * hist[i];
            long w1 = total - w0;
            if (w0 == 0 || w1 == 0) continue;
            double m0 = mu0 / w0;
            double m1 = (sumAll - mu0) / w1;
            double between = (double) w0 * w1 * (m0 - m1) * (m0 - m1);
            if (between > best) {
                best = between;
                bestTh = i;
            }
        }
        return bestTh;
    }

    // ---- line segmentation (peak centres on row projection) ----

    /** Line boxes {x0,y0,x1,y1} in scaled column coordinates. */
    private static List<int[]> segmentLines(Column col) {
        int w = col.w, h = col.h;
        int[] proj = new int[h];
        for (int y = 0; y < h; y++) {
            int n = 0, off = y * w;
            for (int x = 0; x < w; x++) {
                if (col.bin[off + x] == 0) n++;
            }
            proj[y] = n;
        }
        double[] corrOut = new double[1];
        int pitch = estimatePitch(proj, corrOut);
        double corr = corrOut[0];
        int rowThresh = Math.max(2, (int) (0.004 * w));
        int top = -1, bot = -1;
        for (int y = 0; y < h; y++) {
            if (proj[y] > rowThresh) {
                if (top < 0) top = y;
                bot = y + 1;
            }
        }
        List<int[]> boxes = new ArrayList<int[]>();
        if (top < 0) return boxes;
        if (corr < 0.22 || bot - top < 1.8 * pitch) {
            // Sparse/clean page: blank-band splitting.
            int gap = Math.max(6, pitch / 6);
            int y = top, yy = top;
            List<int[]> bands = new ArrayList<int[]>();
            while (yy < bot) {
                if (proj[yy] == 0) {
                    int y0 = yy;
                    while (yy < bot && proj[yy] == 0) yy++;
                    if (yy - y0 >= gap && y0 > y) {
                        bands.add(new int[]{y, y0});
                        y = yy;
                    }
                } else {
                    yy++;
                }
            }
            if (bot > y) bands.add(new int[]{y, bot});
            for (int[] b : bands) {
                int[] box = inkBox(col, b[0], b[1], 8);
                if (box != null) boxes.add(box);
            }
            return boxes;
        }
        int win = Math.max(5, (int) Math.round(pitch * 0.25) | 1);
        double[] sm = smooth(proj, win);
        final double[] smF = sm;
        List<Integer> peaks = new ArrayList<Integer>();
        for (int y = 1; y < h - 1; y++) {
            if (sm[y] >= sm[y - 1] && sm[y] > sm[y + 1] && sm[y] > 2) {
                peaks.add(y);
            }
        }
        Collections.sort(peaks, new Comparator<Integer>() {
            public int compare(Integer a, Integer b) {
                return Double.compare(smF[b], smF[a]);
            }
        });
        List<Integer> chosen = new ArrayList<Integer>();
        for (int y : peaks) {
            boolean far = true;
            for (int c : chosen) {
                if (Math.abs(y - c) < 0.68 * pitch) {
                    far = false;
                    break;
                }
            }
            if (far) chosen.add(y);
        }
        Collections.sort(chosen);
        if (!chosen.isEmpty()) {
            double[] heights = new double[chosen.size()];
            for (int i = 0; i < chosen.size(); i++) {
                heights[i] = sm[chosen.get(i)];
            }
            java.util.Arrays.sort(heights);
            double med = heights.length % 2 == 1
                ? heights[heights.length / 2]
                : (heights[heights.length / 2 - 1]
                    + heights[heights.length / 2]) / 2.0;
            double minH = Math.max(3.0, 0.05 * med);
            List<Integer> kept = new ArrayList<Integer>();
            for (int y : chosen) {
                if (sm[y] >= minH) kept.add(y);
            }
            chosen = kept;
        }
        // Fill a missed line in a wide gap if the band has ink.
        List<Integer> centres = new ArrayList<Integer>();
        for (int y : chosen) {
            if (!centres.isEmpty()
                    && y - centres.get(centres.size() - 1)
                        > 1.55 * pitch) {
                int prev = centres.get(centres.size() - 1);
                int k = (int) Math.round((double) (y - prev) / pitch);
                for (int j = 1; j < k; j++) {
                    int cy = (int) Math.round(
                        prev + (double) (y - prev) * j / k);
                    int mx = 0;
                    for (int yy = Math.max(0, cy - pitch / 3);
                            yy < Math.min(h, cy + pitch / 3); yy++) {
                        mx = Math.max(mx, proj[yy]);
                    }
                    if (mx > 0.04 * w) centres.add(cy);
                }
            }
            centres.add(y);
        }
        int overlap = (int) Math.round(OVERLAP * pitch);
        int[] cuts = new int[Math.max(0, centres.size() - 1)];
        for (int i = 0; i < cuts.length; i++) {
            cuts[i] = valley(sm, centres.get(i), centres.get(i + 1));
        }
        for (int i = 0; i < centres.size(); i++) {
            int c = centres.get(i);
            int y0 = i == 0 ? (int) Math.round(c - 0.55 * pitch)
                : cuts[i - 1];
            int y1 = i == centres.size() - 1
                ? (int) Math.round(c + 0.55 * pitch) : cuts[i];
            int[] box = inkBox(col, y0, y1, (int) (0.03 * w));
            if (box == null) continue;
            // Overlap only where ink crosses the cut (Nastaliq
            // ascenders/descenders); a blank valley, as in clean
            // large print, gets none (measured much better).
            int ovTop = i > 0 && sm[cuts[i - 1]] > 0.002 * w
                ? overlap : 0;
            int ovBot = i < cuts.length && sm[cuts[i]] > 0.002 * w
                ? overlap : 0;
            box[1] = Math.max(0, y0 - ovTop);
            box[3] = Math.min(h, y1 + ovBot);
            if (box[3] - box[1] >= 8) boxes.add(box);
        }
        return boxes;
    }

    private static int valley(double[] sm, int a, int b) {
        int lo = (int) (a + 0.30 * (b - a));
        int hi = (int) (a + 0.70 * (b - a));
        int best = lo;
        for (int y = lo; y <= hi; y++) {
            if (sm[y] < sm[best]) best = y;
        }
        return best;
    }

    /** Ink x-extent within rows [y0,y1); null when empty/tiny. */
    private static int[] inkBox(Column col, int y0, int y1, int xPad) {
        int w = col.w, h = col.h;
        y0 = Math.max(0, y0);
        y1 = Math.min(h, y1);
        int xMin = w, xMax = -1;
        for (int y = y0; y < y1; y++) {
            int off = y * w;
            for (int x = 0; x < w; x++) {
                if (col.bin[off + x] == 0) {
                    if (x < xMin) xMin = x;
                    if (x > xMax) xMax = x;
                }
            }
        }
        if (xMax < 0) return null;
        int x0 = Math.max(0, xMin - xPad);
        int x1 = Math.min(w, xMax + 1 + xPad);
        if (y1 - y0 < 8 || x1 - x0 < 16) return null;
        return new int[]{x0, y0, x1, y1};
    }

    /** Line pitch by autocorrelation of the smoothed row
     *  projection; smallest lag reaching 75% of the best
     *  correlation wins, so harmonics (2x pitch) do not. */
    private static int estimatePitch(int[] proj, double[] corrOut) {
        int h = proj.length;
        double[] sm = smooth(proj, 9);
        double mean = 0;
        for (double v : sm) mean += v;
        mean /= Math.max(1, h);
        double[] x = new double[h];
        double denom = 0;
        for (int i = 0; i < h; i++) {
            x[i] = sm[i] - mean;
            denom += x[i] * x[i];
        }
        if (denom == 0) denom = 1;
        int lo = 40, hi = Math.min(320, h / 3);
        if (hi <= lo) {
            corrOut[0] = 0;
            return Math.max(20, h / 10);
        }
        double[] corrs = new double[hi - lo + 1];
        int best = 0;
        for (int lag = lo; lag <= hi; lag++) {
            double acc = 0;
            for (int i = 0; i + lag < h; i++) acc += x[i] * x[i + lag];
            corrs[lag - lo] = acc / denom;
            if (corrs[lag - lo] > corrs[best]) best = lag - lo;
        }
        int chosen = best;
        for (int i = 0; i < corrs.length; i++) {
            boolean localMax = (i == 0 || corrs[i] >= corrs[i - 1])
                && (i == corrs.length - 1 || corrs[i] >= corrs[i + 1]);
            if (localMax && corrs[i] >= 0.75 * corrs[best]) {
                chosen = i;
                break;
            }
        }
        corrOut[0] = corrs[chosen];
        return lo + chosen;
    }

    private static double[] smooth(int[] proj, int win) {
        int h = proj.length;
        double[] out = new double[h];
        int half = win / 2;
        long sum = 0;
        for (int i = -half; i <= half; i++) {
            sum += proj[clamp(i, h)];
        }
        for (int y = 0; y < h; y++) {
            out[y] = (double) sum / win;
            sum -= proj[clamp(y - half, h)];
            sum += proj[clamp(y + half + 1, h)];
        }
        return out;
    }

    // ---- recognizer ----

    /** Crop -> resize height 96 (bilinear) -> 16px white pad
     *  each side -> invert/255 -> NCHW -> CTC greedy decode. */
    private static String recognizeLine(OrtEnvironment env,
            OrtSession session, String[] codec, Column col, int[] box)
            throws OrtException {
        int cropW = box[2] - box[0], cropH = box[3] - box[1];
        int wOut = Math.max(32, (int) Math.round(cropW * 96.0 / cropH));
        // Measured 2026-12-21 on the owner's poster page:
        // capping the recognizer line at 1600 read sampled
        // lines better and faster than 3200; 1200 was worse.
        wOut = Math.min(wOut, 1600);
        int W = wOut + 32;
        float[] input = new float[3 * 96 * W];  // 0 = white (inverted)
        double scaleX = (double) cropW / wOut;
        double scaleY = (double) cropH / 96;
        for (int oy = 0; oy < 96; oy++) {
            double sy = (oy + 0.5) * scaleY - 0.5;
            int y0 = (int) Math.floor(sy);
            double fy = sy - y0;
            int ya = clamp(y0, cropH), yb = clamp(y0 + 1, cropH);
            for (int ox = 0; ox < wOut; ox++) {
                double sx = (ox + 0.5) * scaleX - 0.5;
                int x0 = (int) Math.floor(sx);
                double fx = sx - x0;
                int xa = clamp(x0, cropW), xb = clamp(x0 + 1, cropW);
                double v =
                    (col.bin[(box[1] + ya) * col.w + box[0] + xa] & 0xFF)
                        * (1 - fx) * (1 - fy)
                    + (col.bin[(box[1] + ya) * col.w + box[0] + xb] & 0xFF)
                        * fx * (1 - fy)
                    + (col.bin[(box[1] + yb) * col.w + box[0] + xa] & 0xFF)
                        * (1 - fx) * fy
                    + (col.bin[(box[1] + yb) * col.w + box[0] + xb] & 0xFF)
                        * fx * fy;
                float inv = (float) (1.0 - v / 255.0);
                int dx = ox + 16;
                input[oy * W + dx] = inv;
                input[96 * W + oy * W + dx] = inv;
                input[2 * 96 * W + oy * W + dx] = inv;
            }
        }
        OnnxTensor tensor = OnnxTensor.createTensor(env,
            FloatBuffer.wrap(input), new long[]{1, 3, 96, W});
        OrtSession.Result result = null;
        try {
            result = session.run(
                Collections.singletonMap("image", tensor));
            OnnxTensor out = (OnnxTensor) result.get(0);  // [1,1623,1,T]
            long[] shape = out.getInfo().getShape();
            int classes = (int) shape[1], time = (int) shape[3];
            FloatBuffer fb = out.getFloatBuffer();
            StringBuilder visual = new StringBuilder();
            int prev = -1;
            for (int ti = 0; ti < time; ti++) {
                int best = 0;
                float bestV = Float.NEGATIVE_INFINITY;
                for (int c = 0; c < classes; c++) {
                    float v = fb.get(c * time + ti);
                    if (v > bestV) {
                        bestV = v;
                        best = c;
                    }
                }
                if (best != prev && best != 0 && best < codec.length) {
                    visual.append(codec[best]);
                }
                prev = best;
            }
            return visualToLogical(visual.toString());
        } finally {
            if (result != null) {
                try { result.close(); } catch (Throwable ignored) {}
            }
            try { tensor.close(); } catch (Throwable ignored) {}
        }
    }

    /** Model emits visual (left-to-right) order. Reverse code
     *  points for logical RTL order, then re-reverse embedded
     *  digit/Latin runs, which were already correct visually.
     *  Neutrals at run boundaries stay approximate. */
    static String visualToLogical(String visual) {
        int[] cp = new int[visual.length()];
        int n = 0;
        for (int i = 0; i < visual.length();) {
            int c = visual.codePointAt(i);
            cp[n++] = c;
            i += Character.charCount(c);
        }
        StringBuilder sb = new StringBuilder(visual.length());
        for (int i = n - 1; i >= 0; i--) sb.appendCodePoint(cp[i]);
        String s = sb.toString();
        StringBuilder out = new StringBuilder(s.length());
        int i = 0;
        while (i < s.length()) {
            int c = s.codePointAt(i);
            if (isLtr(c)) {
                int j = i;
                while (j < s.length() && isLtr(s.codePointAt(j))) {
                    j += Character.charCount(s.codePointAt(j));
                }
                int[] run = new int[j - i];
                int m = 0;
                for (int k = i; k < j;) {
                    int rc = s.codePointAt(k);
                    run[m++] = rc;
                    k += Character.charCount(rc);
                }
                for (int k = m - 1; k >= 0; k--) {
                    out.appendCodePoint(run[k]);
                }
                i = j;
            } else {
                out.appendCodePoint(c);
                i += Character.charCount(c);
            }
        }
        return out.toString();
    }

    private static boolean isLtr(int c) {
        return (c >= '0' && c <= '9') || (c >= 'A' && c <= 'Z')
            || (c >= 'a' && c <= 'z');
    }
}
