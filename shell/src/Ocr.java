package __PACKAGE__;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.pdf.PdfRenderer;
import android.os.ParcelFileDescriptor;
import com.googlecode.tesseract.android.TessBaseAPI;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * On-device OCR (Tesseract, free and open source) for scanned or
 * picture PDF pages and for PDFs whose built-in text layer is
 * broken/garbled. No paid service, works offline.
 *
 * Languages: only Urdu and English models ship inside the app,
 * so the reader works immediately and offline and the app stays
 * small for everyone. Other language models (Arabic, Persian,
 * Hindi, Bengali, Punjabi, Pashto, Sindhi, Turkish) download
 * once, in the background on first OCR use, from the public
 * Tesseract source into this app's own private storage (data
 * files only, never native libraries), then work offline
 * forever until the app is uninstalled. When a document's
 * language is detected, that one language's best-quality model
 * also downloads once in the background and replaces the small
 * one for later pages. The language is detected automatically
 * from the first page that has real text and then reused for
 * the whole document.
 *
 * Quality: pages render at about 300 DPI, are cleaned to
 * grayscale with contrast stretch, junk Latin fragments are
 * removed from Arabic-script pages, and multi-column or
 * two-page-spread scans are split at their blank gutters and
 * each column is OCR'd separately, enlarged, in reading order
 * (right column first for Urdu/Arabic script) so lines from
 * different columns never mix. Arabic-script letters are
 * normalised to the Urdu forms (yeh, kaf, heh) so the screen
 * reader pronounces them as Urdu and copy/search match.
 * Honest limit: clear printed pages read best; very small
 * Nastaliq print, blurry, tilted or handwritten pages can still
 * have mistakes.
 */
public final class Ocr {
    private Ocr() {}

    /** Models inside the APK assets: Urdu + English only. */
    private static final String[] BUNDLED = {"eng", "urd"};
    /** Small models fetched once in the background, then offline. */
    private static final String[] DOWNLOADABLE =
        {"ara", "fas", "hin", "ben", "pan", "pus", "snd", "tur"};
    /** Languages whose best-quality model downloads once when a
     * document in that language is detected. Urdu best was
     * measured on the owner's novel and was not better than the
     * bundled model (slower, similar errors), so Urdu and
     * English keep their bundled models. */
    private static final String[] BEST_UPGRADE =
        {"ara", "fas", "hin", "ben", "pan", "pus", "snd", "tur"};
    private static volatile String statusLine = "";
    /** Live model-download progress for the reader's progress
     *  line: label + percent (-1 = no download running). */
    private static volatile String downloadLabel = "";
    private static volatile int downloadPercent = -1;
    public static String downloadLabel() {
        if (downloadPercent >= 0) return downloadLabel;
        return KrakenOcr.downloadLabel();
    }
    public static int downloadPercent() {
        if (downloadPercent >= 0) return downloadPercent;
        return KrakenOcr.downloadPercent();
    }
    private static void setDownload(String label, int pct) {
        downloadLabel = label;
        downloadPercent = pct;
    }
    private static void clearDownload() {
        downloadLabel = "";
        downloadPercent = -1;
    }
    private static final java.util.Set<String> bestStarted =
        new java.util.HashSet<String>();

    /** English progress line for the reader, or empty. */
    public static String statusLine() {
        String k = KrakenOcr.statusLine();
        if (k.isEmpty()) return statusLine;
        return statusLine.isEmpty() ? k : statusLine + " " + k;
    }
    /** Arabic-script candidates refined after script detection. */
    private static final String[] ARABIC_SCRIPT =
        {"urd", "ara", "fas", "pus", "snd"};

    /** Detected language per document (path+size), this process. */
    private static final Map<String, String> DETECTED =
        new HashMap<String, String>();
    private static boolean downloadStarted = false;

    public static int pdfPageCount(File pdf) throws Exception {
        ParcelFileDescriptor fd = ParcelFileDescriptor.open(pdf,
            ParcelFileDescriptor.MODE_READ_ONLY);
        try {
            PdfRenderer r = new PdfRenderer(fd);
            int n = r.getPageCount();
            r.close();
            return n;
        } finally {
            fd.close();
        }
    }

    /** One OCR'd page plus whether it must be read again. */
    public static final class PageResult {
        public final List<String> paragraphs;
        /**
         * True when this Arabic-script page was read with the
         * standard engine only because the better Urdu model
         * was still downloading (or its download had failed).
         * The text is usable now, but the reader must re-read
         * the page with the better model once it is ready and
         * must not keep this text as the final page.
         */
        public final boolean provisional;
        PageResult(List<String> paragraphs, boolean provisional) {
            this.paragraphs = paragraphs;
            this.provisional = provisional;
        }
    }

    /**
     * Provisional only when better reading is on, the page is
     * Arabic-script with real text (or the document language is
     * already known to be Arabic-script), and the better model
     * was not ready when it was tried for this page (readiness
     * at page end is too late: the download can finish between
     * the try and the end, and that page must still re-read).
     * Feature off, other scripts, and a ready model (used, or
     * tried and failed) are all final, so the standard-engine
     * fallback is never re-read in a loop.
     */
    static boolean provisionalFor(boolean better, boolean arabicScript,
            boolean languageKnown, int letters,
            boolean modelReadyAtTry) {
        return better && arabicScript && !modelReadyAtTry
            && (languageKnown || letters >= 40);
    }

    /**
     * OCR ONE 0-based PDF page. Lazy by design: a large scanned
     * book must never be OCR'd whole at open (memory exhaustion
     * closed the app). One page at a time, bitmap capped.
     */
    public static List<String> ocrPdfPage(Context ctx, File pdf,
            int pageIndex) throws Exception {
        return ocrPdfPageResult(ctx, pdf, pageIndex).paragraphs;
    }

    public static PageResult ocrPdfPageResult(Context ctx, File pdf,
            int pageIndex) throws Exception {
        ensureModels(ctx);
        downloadExtraModelsOnce(ctx);
        ParcelFileDescriptor fd = ParcelFileDescriptor.open(pdf,
            ParcelFileDescriptor.MODE_READ_ONLY);
        PdfRenderer renderer = new PdfRenderer(fd);
        Bitmap bmp = null;
        try {
            if (pageIndex < 0 || pageIndex >= renderer.getPageCount()) {
                return new PageResult(noText(), false);
            }
            PdfRenderer.Page page = renderer.openPage(pageIndex);
            // About 300 DPI (page size is in points, 72 per inch),
            // capped so one page stays within phone memory.
            int w = Math.max(1200, Math.min(2400,
                (int) (page.getWidth() * 300.0 / 72.0)));
            int h = Math.max(1, (int) ((long) page.getHeight() * w
                / Math.max(1, page.getWidth())));
            if (h > 3400) { w = (int) ((long) w * 3400 / h); h = 3400; }
            bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            bmp.eraseColor(Color.WHITE);
            page.render(bmp, null, null,
                PdfRenderer.Page.RENDER_MODE_FOR_PRINT);
            page.close();
            cleanImage(bmp);
            String key = pdf.getAbsolutePath() + "|" + pdf.length();
            String lang;
            synchronized (DETECTED) { lang = DETECTED.get(key); }
            boolean better = FeatureStates.isOn(ctx,
                FeatureStates.BETTER_READING);
            // Better Urdu reading (Kraken, free, offline after a
            // one-time model download): used for Arabic-script
            // pages when the model is ready; any failure falls
            // back to the standard engine below.
            boolean krakenReadyAtTry = false;
            if (better && lang != null && isArabicScript(lang)) {
                KrakenOcr.ensureModelDownload(ctx);
                krakenReadyAtTry = KrakenOcr.modelReady(ctx);
                List<String> k = tryKraken(ctx, bmp);
                if (k != null) return new PageResult(k, false);
            }
            Result best;
            if (lang != null) {
                best = readPage(ctx, bmp, lang);
            } else {
                best = detectAndRead(ctx, bmp, better);
                // Only remember a detection from a page with real
                // text; a cover page must not fix the language.
                if (best != null && best.letters >= 40
                        && best.confidence >= 25) {
                    synchronized (DETECTED) {
                        DETECTED.put(key, best.lang);
                    }
                }
            }
            if (best != null) downloadBestOnce(ctx, best.lang);
            if (better && best != null && isArabicScript(best.lang)
                    && best.letters >= 40) {
                KrakenOcr.ensureModelDownload(ctx);
                krakenReadyAtTry = KrakenOcr.modelReady(ctx);
                List<String> k = tryKraken(ctx, bmp);
                if (k != null) return new PageResult(k, false);
                if (best.probeOnly) {
                    // Better model failed: now do the full
                    // standard read that was skipped for speed.
                    Result full = readPage(ctx, bmp, best.lang);
                    if (full != null) best = full;
                }
            }
            // Standard-engine text for an Arabic-script page
            // while the better model is not ready is provisional:
            // the reader re-reads it once the download finishes
            // instead of keeping this garbled text (v2.4.0).
            boolean provisional = best != null && provisionalFor(
                better, isArabicScript(best.lang), lang != null,
                best.letters, krakenReadyAtTry);
            if (best == null || best.letters < 3) {
                return new PageResult(noText(), provisional);
            }
            return new PageResult(
                chunks(orderParagraphs(best, bmp.getWidth()),
                    FeatureStates.isOn(ctx,
                        FeatureStates.BETTER_READING)),
                provisional);
        } finally {
            if (bmp != null) bmp.recycle();
            try { renderer.close(); } catch (Throwable ignored) {}
            try { fd.close(); } catch (Throwable ignored) {}
        }
    }


    private static boolean isArabicScript(String lang) {
        for (String c : ARABIC_SCRIPT) {
            if (lang != null && lang.startsWith(c)) return true;
        }
        return false;
    }

    /** Kraken page read, or null to fall back to Tesseract. */
    private static List<String> tryKraken(Context ctx, Bitmap bmp) {
        try {
            if (!KrakenOcr.modelReady(ctx)) return null;
            List<String> lines = KrakenOcr.readPage(ctx, bmp);
            StringBuilder sb = new StringBuilder();
            for (String line : lines) sb.append(line).append("\n");
            if (countLetters(sb.toString()) < 20) return null;
            return chunks(sb.toString(), true);
        } catch (Throwable t) {
            return null;
        }
    }

    private static final class Result {
        String lang;
        String text = "";
        String hocr = "";
        int confidence = 0;
        int letters = 0;
        double score = -1;
        boolean probeOnly = false;
    }

    /**
     * Detect the page language: probe each script once on a
     * smaller copy, then refine inside the winning script, then
     * read the full page once with the winner. Each language is
     * read ALONE, never mixed with English: measured on the
     * owner's novel, urd+eng produced 846 junk Latin letters and
     * fewer Urdu letters, while urd alone produced no junk and
     * about a third more real text.
     */
    private static Result detectAndRead(Context ctx, Bitmap bmp,
            boolean better) throws Exception {
        // Speed (measured 2026-12-21 on the owner's one-page
        // Urdu poster): probing 10 languages over a 1400-wide
        // full page took about 118 seconds on desktop and
        // explains 3-4 minutes on the phone. Probe only the
        // top part of the page at 1000 wide, five script
        // candidates first; the rest only when those find
        // almost nothing. Same measured page: a few seconds.
        int cropH = Math.max(1, bmp.getHeight() * 55 / 100);
        Bitmap top = Bitmap.createBitmap(bmp, 0, 0,
            bmp.getWidth(), cropH);
        int probeW = Math.min(1000, bmp.getWidth());
        Bitmap small = Bitmap.createScaledBitmap(top, probeW,
            Math.max(1, (int) ((long) cropH * probeW
                / bmp.getWidth())), true);
        try {
            String[] probes = {"urd", "hin", "ben", "pan", "eng"};
            Result best = null;
            for (String probe : probes) {
                if (!modelPresent(ctx, probe)) continue;
                Result r = runOcr(ctx, small, probe);
                if (r != null && r.score > (best == null ? -1
                        : best.score)) best = r;
            }
            if (best == null || best.letters < 40) {
                String[] more = {"ara", "fas", "pus", "snd",
                    "tur"};
                for (String probe : more) {
                    if (!modelPresent(ctx, probe)) continue;
                    Result r = runOcr(ctx, small, probe);
                    if (r != null && r.score > (best == null ? -1
                            : best.score)) best = r;
                }
            }
            if (best == null) return null;
            boolean krakenReady = better
                && KrakenOcr.modelReady(ctx);
            // Refine inside the winning script family, unless
            // the better model will read this Arabic-script
            // page anyway (it reads the script, so telling
            // Urdu from Arabic/Persian first is wasted time).
            if (best.lang.startsWith("urd") && !krakenReady) {
                for (String cand : ARABIC_SCRIPT) {
                    if ("urd".equals(cand)
                            || !modelPresent(ctx, cand)) {
                        continue;
                    }
                    Result r = runOcr(ctx, small, cand);
                    if (r != null && r.score > best.score) {
                        best = r;
                    }
                }
            } else if ("eng".equals(best.lang)
                    && modelPresent(ctx, "tur")
                    && best.letters < 200) {
                Result r = runOcr(ctx, small, "tur");
                if (r != null && r.score > best.score) best = r;
            }
            if (best.letters < 3) return best;
            if (better && isArabicScript(best.lang)
                    && best.letters >= 20 && krakenReady) {
                best.probeOnly = true;
                // Letters were counted on the probe crop only;
                // the page has more. Keep the caller from
                // treating this as a near-empty page.
                best.letters = Math.max(best.letters, 40);
                return best;
            }
            Result full = readPage(ctx, bmp, best.lang);
            return full == null ? best : full;
        } finally {
            if (small != top) small.recycle();
            if (top != bmp) top.recycle();
        }
    }

    /** Cash Reader detail (serial number / printed year): plain
     *  English OCR on one still frame, after the value has already
     *  been announced. Returns {text, meanConfidence}. Caller must
     *  only show what matches a strict pattern; never guess. */
    public static String[] readCashDetail(Context ctx, Bitmap bmp) {
        synchronized (Ocr.class) {
            try {
                ensureModels(ctx);
                TessBaseAPI api = engine(ctx, "eng");
                api.setPageSegMode(
                    TessBaseAPI.PageSegMode.PSM_AUTO);
                try {
                    api.setVariable("tessedit_char_whitelist",
                        "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789 ");
                } catch (Throwable ignored) {}
                api.setImage(bmp);
                String text = api.getUTF8Text();
                int conf = 0;
                try { conf = api.meanConfidence(); }
                catch (Throwable ignored) {}
                api.clear();
                try {
                    api.setVariable("tessedit_char_whitelist", "");
                } catch (Throwable ignored) {}
                return new String[]{text == null ? "" : text,
                    String.valueOf(conf)};
            } catch (Throwable t) {
                return new String[]{"", "0"};
            }
        }
    }

    private static Result runOcr(Context ctx, Bitmap bmp, String lang)
            throws Exception {
        return runOcr(ctx, bmp, lang,
            TessBaseAPI.PageSegMode.PSM_AUTO);
    }

    private static Result runOcr(Context ctx, Bitmap bmp, String lang,
            int psm) throws Exception {
        return runOcr(ctx, bmp, lang, psm, false);
    }

    // One warm engine kept ready: re-initialising it for every
    // probe, column and page (every language) was pure waiting.
    // Reused only for the same language; a downloaded better
    // model invalidates it. OCR calls are serialised on it.
    private static TessBaseAPI cachedApi;
    private static String cachedLang;
    private static synchronized TessBaseAPI engine(Context ctx,
            String lang) throws Exception {
        if (cachedApi != null && lang.equals(cachedLang)) {
            return cachedApi;
        }
        if (cachedApi != null) {
            try { cachedApi.recycle(); } catch (Throwable ignored) {}
            cachedApi = null;
            cachedLang = null;
        }
        cachedApi = init(ctx, lang);
        cachedLang = lang;
        return cachedApi;
    }
    static synchronized void invalidateEngine(String lang) {
        if (cachedApi != null && lang != null
                && lang.equals(cachedLang)) {
            try { cachedApi.recycle(); } catch (Throwable ignored) {}
            cachedApi = null;
            cachedLang = null;
        }
    }

    private static Result runOcr(Context ctx, Bitmap bmp, String lang,
            int psm, boolean columnMode) throws Exception {
        synchronized (Ocr.class) {
            return runOcrLocked(ctx, bmp, lang, psm, columnMode);
        }
    }

    private static Result runOcrLocked(Context ctx, Bitmap bmp,
            String lang, int psm, boolean columnMode)
            throws Exception {
        TessBaseAPI api = engine(ctx, lang);
        api.setPageSegMode(psm);
        // Measured 2026-12-18 on the owner's novel column:
        // preserve_interword_spaces cut character error for
        // Urdu-family dense columns (87.0 -> 82.0 with mild
        // sharpening), but hurt clean Arabic/Persian pages, so
        // it is set only for Urdu-family column reading.
        try {
            api.setVariable("preserve_interword_spaces",
                columnMode && (lang.startsWith("urd")
                    || lang.startsWith("pus")
                    || lang.startsWith("snd")) ? "1" : "0");
        } catch (Throwable ignored) {}
        try {
            api.setImage(bmp);
            Result r = new Result();
            r.lang = lang;
            String text = api.getUTF8Text();
            r.text = text == null ? "" : text;
            try { r.hocr = api.getHOCRText(0); } catch (Throwable t) {
                r.hocr = "";
            }
            if (r.hocr == null) r.hocr = "";
            try { r.confidence = api.meanConfidence(); }
            catch (Throwable t) { r.confidence = 0; }
            api.clear();
            r.text = normalize(cleanJunk(r.text, lang), lang);
            r.letters = countLetters(r.text);
            // Confidence matters most; a probe that finds almost
            // no letters cannot win on confidence alone.
            double amount = Math.min(1.0, r.letters / 600.0);
            r.score = r.confidence * (0.35 + 0.65 * amount)
                + Math.min(10, r.letters / 200.0);
            return r;
        } finally {
            // Engine stays warm for the next page/column; only
            // the image is cleared (api.clear() above).
        }
    }


    /**
     * Read a full page column by column when blank gutters show
     * it is a multi-column page or a two-page spread scan (the
     * owner's novel: four columns). OCR'ing such a page whole
     * mixes lines from different columns and scrambles the
     * order; each column alone, enlarged about 3x from its
     * printed size, measured best (no binarisation: it breaks
     * Nastaliq ligatures). Single-column pages read as before.
     */
    private static Result readPage(Context ctx, Bitmap bmp, String lang)
            throws Exception {
        List<int[]> cols = detectColumns(bmp);
        if (cols.size() < 2) return runOcr(ctx, bmp, lang);
        boolean rtl = false;
        for (String c : ARABIC_SCRIPT) {
            if (lang.startsWith(c)) rtl = true;
        }
        if (rtl) Collections.reverse(cols);
        StringBuilder text = new StringBuilder();
        long confSum = 0;
        int letters = 0;
        for (int[] col : cols) {
            int x0 = Math.max(0, col[0] - 4);
            int x1 = Math.min(bmp.getWidth(), col[1] + 4);
            Bitmap crop = Bitmap.createBitmap(bmp, x0, 0, x1 - x0,
                bmp.getHeight());
            try {
                double scale = Math.min(3.0,
                    Math.max(1.0, 1050.0 / crop.getWidth()));
                if (crop.getHeight() * scale > 3600) {
                    scale = 3600.0 / crop.getHeight();
                }
                Bitmap big = scale > 1.05
                    ? Bitmap.createScaledBitmap(crop,
                        (int) (crop.getWidth() * scale),
                        (int) (crop.getHeight() * scale), true)
                    : crop;
                sharpen(big);
                try {
                    Result r = runOcr(ctx, big, lang,
                        TessBaseAPI.PageSegMode.PSM_SINGLE_BLOCK, true);
                    if (r != null && r.letters >= 3) {
                        if (text.length() > 0) text.append("\n\n");
                        text.append(r.text.trim());
                        confSum += (long) r.confidence * r.letters;
                        letters += r.letters;
                    }
                } finally {
                    if (big != crop) big.recycle();
                }
            } finally {
                crop.recycle();
            }
        }
        if (letters < 3) return runOcr(ctx, bmp, lang);
        Result r = new Result();
        r.lang = lang;
        r.text = text.toString();
        r.hocr = "";
        r.letters = letters;
        r.confidence = (int) (confSum / Math.max(1, letters));
        double amount = Math.min(1.0, letters / 600.0);
        r.score = r.confidence * (0.35 + 0.65 * amount)
            + Math.min(10, letters / 200.0);
        return r;
    }

    /**
     * Column ranges from the vertical ink projection: a gutter
     * is a near-blank vertical band. Top/bottom margins are
     * ignored so a running head cannot bridge the columns.
     * Returns one range for a single-column page.
     */
    static List<int[]> detectColumns(Bitmap bmp) {
        int w = bmp.getWidth(), h = bmp.getHeight();
        List<int[]> single = new ArrayList<int[]>();
        single.add(new int[]{0, w});
        if (w < 400 || h < 200) return single;
        int y0 = h / 20, y1 = h - h / 33;
        int[] px = new int[w];
        int[] ink = new int[w];
        int rows = 0;
        for (int y = y0; y < y1; y += 2) {
            bmp.getPixels(px, 0, w, 0, y, w, 1);
            for (int x = 0; x < w; x++) {
                if (Color.red(px[x]) < 160) ink[x]++;
            }
            rows++;
        }
        if (rows == 0) return single;
        List<int[]> merged = segments(ink, rows, w, 250,
            Math.max(10, w / 120));
        // A segment far wider than the others is probably two
        // columns whose gutter is narrow (the novel's right
        // page): re-examine only that segment more loosely.
        for (int i = 0; i < merged.size(); i++) {
            int[] seg = merged.get(i);
            if (seg[1] - seg[0] <= w * 38 / 100) continue;
            List<int[]> sub = segments(ink, rows, w, 100,
                Math.max(6, w / 300));
            List<int[]> inside = new ArrayList<int[]>();
            for (int[] c : sub) {
                if (c[0] >= seg[0] - 2 && c[1] <= seg[1] + 2
                        && c[1] - c[0] >= w / 10) {
                    inside.add(c);
                }
            }
            if (inside.size() >= 2) {
                merged.remove(i);
                merged.addAll(i, inside);
                i += inside.size() - 1;
            }
        }
        if (merged.size() >= 2 && merged.size() <= 6
                && merged.get(0)[1] - merged.get(0)[0] >= w / 10) {
            return merged;
        }
        return single;
    }

    /** Column segments for one blankness threshold. */
    private static List<int[]> segments(int[] ink, int rows, int w,
            int blankDiv, int minGutter) {
        List<int[]> gutters = new ArrayList<int[]>();
        int start = -1;
        for (int x = 0; x <= w; x++) {
            boolean blank = x < w && ink[x] * blankDiv < rows;
            if (blank && start < 0) start = x;
            if (!blank && start >= 0) {
                if (x - start >= minGutter && start > w / 12
                        && x < w - w / 12) {
                    gutters.add(new int[]{start, x});
                }
                start = -1;
            }
        }
        List<int[]> cols = new ArrayList<int[]>();
        int prev = 0;
        for (int[] g : gutters) {
            cols.add(new int[]{prev, g[0]});
            prev = g[1];
        }
        cols.add(new int[]{prev, w});
        List<int[]> merged = new ArrayList<int[]>();
        for (int[] c : cols) {
            if (c[1] - c[0] < w / 10 && !merged.isEmpty()) {
                merged.get(merged.size() - 1)[1] = c[1];
            } else {
                merged.add(c);
            }
        }
        return merged;
    }

    /**
     * Urdu letter forms + cautious joining of one-letter
     * fragments that OCR split off a word. Arabic itself keeps
     * its own forms; only Urdu-family languages are normalised.
     */
    static String normalize(String text, String lang) {
        boolean urduFamily = lang.startsWith("urd")
            || lang.startsWith("pus") || lang.startsWith("snd");
        boolean persian = lang.startsWith("fas");
        if (!urduFamily && !persian) return text;
        StringBuilder b = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            switch (ch) {
                case '\u064a': ch = '\u06cc'; break;   // arabic yeh -> urdu
                case '\u0649': ch = '\u06cc'; break;   // alef maksura -> yeh
                case '\u0643': ch = '\u06a9'; break;   // arabic kaf -> urdu
                case '\u0647': if (urduFamily) ch = '\u06c1'; break;
                case '\u0640': continue;           // tatweel
                default:
                    if (urduFamily && ch >= '\u0660' && ch <= '\u0669') {
                        ch = (char) ('\u06f0' + (ch - '\u0660'));
                    }
            }
            b.append(ch);
        }
        // Join a lone Arabic-script letter (not the word "و")
        // back onto the word before it.
        StringBuilder out = new StringBuilder();
        for (String line : b.toString().split("\n", -1)) {
            StringBuilder kept = new StringBuilder();
            for (String tok : line.split("\\s+")) {
                if (tok.isEmpty()) continue;
                boolean lone = tok.length() == 1
                    && tok.charAt(0) >= 0x0600
                    && tok.charAt(0) <= 0x06FF
                    && tok.charAt(0) != '\u0648';
                if (lone && kept.length() > 0) {
                    kept.append(tok);
                } else {
                    if (kept.length() > 0) kept.append(' ');
                    kept.append(tok);
                }
            }
            out.append(kept).append('\n');
        }
        return out.toString();
    }

    private static int countLetters(String s) {
        int n = 0;
        for (int i = 0; i < s.length(); i++) {
            if (Character.isLetter(s.charAt(i))) n++;
        }
        return n;
    }

    /**
     * On an Arabic-script page, OCR often sprinkles meaningless
     * Latin fragments (single letters, consonant clusters) from
     * pictures and ornaments. Drop those; keep real English words
     * (with a vowel, at least three letters) that belong there.
     */
    static String cleanJunk(String text, String lang) {
        boolean arabicScript = false;
        for (String c : ARABIC_SCRIPT) {
            if (lang.startsWith(c)) arabicScript = true;
        }
        if (!arabicScript) return text;
        int arabic = 0, latin = 0;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch >= 0x0600 && ch <= 0x06FF) arabic++;
            else if ((ch >= 'a' && ch <= 'z')
                    || (ch >= 'A' && ch <= 'Z')) latin++;
        }
        if (arabic < 20 || latin > arabic) return text;
        StringBuilder out = new StringBuilder();
        for (String line : text.split("\n", -1)) {
            StringBuilder kept = new StringBuilder();
            for (String tok : line.split("\\s+")) {
                if (tok.isEmpty()) continue;
                if (isJunkLatin(tok)) continue;
                if (kept.length() > 0) kept.append(' ');
                kept.append(tok);
            }
            out.append(kept).append('\n');
        }
        return out.toString();
    }

    private static boolean isJunkLatin(String tok) {
        int letters = 0;
        boolean vowel = false, other = false;
        for (int i = 0; i < tok.length(); i++) {
            char ch = tok.charAt(i);
            if ((ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z')) {
                letters++;
                char l = Character.toLowerCase(ch);
                if ("aeiou".indexOf(l) >= 0) vowel = true;
            } else if (Character.isLetter(ch)) {
                other = true;
            }
        }
        if (letters == 0 || other) return false;
        if (letters <= 2) return true;
        return !vowel;
    }

    /**
     * Paragraph order from hOCR block positions: cluster blocks
     * into columns by horizontal overlap; Arabic-script pages
     * read right column first, others left first; inside a
     * column, top to bottom. Falls back to plain text order.
     */
    static String orderParagraphs(Result r, int pageWidth) {
        if (r.hocr == null || r.hocr.isEmpty()) return r.text;
        List<String[]> blocks = new ArrayList<String[]>();
        // Each block: x0, y0, x1, text
        String h = r.hocr;
        int idx = 0;
        while (true) {
            int p = h.indexOf("ocr_par", idx);
            if (p < 0) break;
            int bbox = h.indexOf("bbox", p);
            int tagEnd = h.indexOf('>', p);
            if (bbox < 0 || tagEnd < 0 || bbox > tagEnd) {
                idx = p + 7; continue;
            }
            String[] nums = h.substring(bbox + 4, tagEnd).trim()
                .split("[^0-9]+");
            int end = h.indexOf("</p>", tagEnd);
            if (end < 0) break;
            String inner = h.substring(tagEnd + 1, end)
                .replaceAll("(?i)<span[^>]*ocr_line[^>]*>", "\n")
                .replaceAll("<[^>]+>", " ");
            inner = decodeEntities(inner)
                .replaceAll("[ \t]+", " ")
                .replaceAll(" *\n *", "\n").trim();
            idx = end + 4;
            if (nums.length < 4 || inner.isEmpty()) continue;
            try {
                blocks.add(new String[]{nums[0], nums[1], nums[2],
                    normalize(cleanJunk(inner, r.lang), r.lang)});
            } catch (Exception ignored) {}
        }
        if (blocks.size() < 2) return r.text;
        boolean rtl = false;
        for (String c : ARABIC_SCRIPT) {
            if (r.lang.startsWith(c)) rtl = true;
        }
        // Cluster block centres into however many columns the
        // page really has (a fixed three-way split scrambled
        // four-column spreads); single-column pages keep order.
        final boolean rightFirst = rtl;
        final int width = Math.max(1, pageWidth);
        List<Integer> centres = new ArrayList<Integer>();
        for (String[] b : blocks) {
            centres.add((Integer.parseInt(b[0])
                + Integer.parseInt(b[2])) / 2);
        }
        Collections.sort(centres);
        final List<Integer> bounds = new ArrayList<Integer>();
        for (int i = 1; i < centres.size(); i++) {
            if (centres.get(i) - centres.get(i - 1) > width / 8) {
                bounds.add((centres.get(i) + centres.get(i - 1)) / 2);
            }
        }
        Collections.sort(blocks, new Comparator<String[]>() {
            public int compare(String[] a, String[] b) {
                int ca = column(a), cb = column(b);
                if (ca != cb) {
                    return rightFirst ? cb - ca : ca - cb;
                }
                return Integer.parseInt(a[1]) - Integer.parseInt(b[1]);
            }
            private int column(String[] b) {
                int centre = (Integer.parseInt(b[0])
                    + Integer.parseInt(b[2])) / 2;
                int col = 0;
                for (int bound : bounds) {
                    if (centre > bound) col++;
                }
                return col;
            }
        });
        StringBuilder out = new StringBuilder();
        for (String[] b : blocks) {
            if (!b[3].isEmpty()) out.append(b[3]).append("\n\n");
        }
        String ordered = out.toString().trim();
        // Safety: never lose text to ordering; if hOCR dropped a
        // lot compared with plain text, keep the plain text.
        if (countLetters(ordered) < countLetters(r.text) * 0.7) {
            return r.text;
        }
        return ordered;
    }

    private static String decodeEntities(String s) {
        return s.replace("&amp;", "&").replace("&lt;", "<")
            .replace("&gt;", ">").replace("&quot;", "\"")
            .replace("&#39;", "'").replace("&nbsp;", " ");
    }

    /**
     * Mild unsharp mask, in place, for dense multi-column
     * pages only. Measured 2026-12-18: on the owner's small
     * Nastaliq novel column it cut character error
     * (87.0 -> 83.1; 82.0 with preserve_interword_spaces),
     * while clean single-column Urdu got slightly worse, so
     * single-column pages are never sharpened. Clean English,
     * Hindi, Bengali, Punjabi, Arabic, Persian and Turkish
     * samples were unchanged by it.
     */
    static void sharpen(Bitmap bmp) {
        int w = bmp.getWidth(), h = bmp.getHeight();
        if (w < 3 || h < 3) return;
        int[] px = new int[w * h];
        bmp.getPixels(px, 0, w, 0, 0, w, h);
        int[] grey = new int[w * h];
        for (int i = 0; i < px.length; i++) {
            grey[i] = Color.red(px[i]);
        }
        for (int y = 1; y < h - 1; y++) {
            for (int x = 1; x < w - 1; x++) {
                int i = y * w + x;
                int blur = (grey[i - w - 1] + grey[i - w]
                    + grey[i - w + 1] + grey[i - 1] + grey[i]
                    + grey[i + 1] + grey[i + w - 1] + grey[i + w]
                    + grey[i + w + 1]) / 9;
                int v = grey[i] + (grey[i] - blur);
                if (v < 0) v = 0;
                if (v > 255) v = 255;
                px[i] = Color.rgb(v, v, v);
            }
        }
        bmp.setPixels(px, 0, w, 0, 0, w, h);
    }

    /** Grayscale + contrast stretch, in place. */
    static void cleanImage(Bitmap bmp) {
        int w = bmp.getWidth(), h = bmp.getHeight();
        int[] px = new int[w * h];
        bmp.getPixels(px, 0, w, 0, 0, w, h);
        int[] hist = new int[256];
        for (int i = 0; i < px.length; i++) {
            int c = px[i];
            int g = (int) (0.299 * Color.red(c) + 0.587 * Color.green(c)
                + 0.114 * Color.blue(c));
            px[i] = g;
            hist[g]++;
        }
        // Stretch between the 1st and 99th percentile so faint
        // print darkens and grey backgrounds whiten.
        int total = px.length;
        int lo = 0, hi = 255, acc = 0;
        for (int i = 0; i < 256; i++) {
            acc += hist[i];
            if (acc >= total / 100) { lo = i; break; }
        }
        acc = 0;
        for (int i = 255; i >= 0; i--) {
            acc += hist[i];
            if (acc >= total / 100) { hi = i; break; }
        }
        if (hi <= lo + 20) { lo = 0; hi = 255; }
        for (int i = 0; i < px.length; i++) {
            int g = (px[i] - lo) * 255 / (hi - lo);
            if (g < 0) g = 0;
            if (g > 255) g = 255;
            px[i] = Color.rgb(g, g, g);
        }
        bmp.setPixels(px, 0, w, 0, 0, w, h);
    }

    private static List<String> noText() {
        List<String> l = new ArrayList<String>();
        l.add("No readable text could be found on this page, even "
            + "with OCR. This may be a cover or a picture-only "
            + "page. Try the next page.");
        return l;
    }

    private static boolean libsLoaded = false;

    private static synchronized void loadLibs() {
        if (libsLoaded) return;
        // Native libraries ship inside the APK (lib/<abi>/), the only
        // place Android allows loading them from on modern phones:
        // loading downloaded .so files from the writable app folder
        // is blocked (W^X), which is why OCR never started before.
        System.loadLibrary("jpeg");
        System.loadLibrary("pngx");
        System.loadLibrary("leptonica");
        System.loadLibrary("tesseract");
        libsLoaded = true;
    }

    private static File tessdataDir(Context ctx) {
        File base = new File(ctx.getFilesDir(), "ocr");
        File tessdata = new File(base, "tessdata");
        if (!tessdata.exists()) tessdata.mkdirs();
        return tessdata;
    }

    private static boolean modelPresent(Context ctx, String lang) {
        File f = new File(tessdataDir(ctx), lang + ".traineddata");
        return f.exists() && f.length() > 100000;
    }

    private static volatile boolean modelsEnsured = false;
    /** Copy bundled models out of assets once. No internet. */
    private static void ensureModels(Context ctx) throws Exception {
        if (modelsEnsured) return;
        File tessdata = tessdataDir(ctx);
        for (String lang : BUNDLED) {
            File f = new File(tessdata, lang + ".traineddata");
            if (f.exists() && f.length() > 100000) continue;
            if (f.exists()) f.delete();
            File tmp = new File(f.getAbsolutePath() + ".part");
            InputStream in = ctx.getAssets().open(
                "tessdata/" + lang + ".traineddata");
            FileOutputStream out = new FileOutputStream(tmp);
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.close(); in.close();
            if (!tmp.renameTo(f)) {
                throw new Exception("OCR could not start on this phone.");
            }
        }
        modelsEnsured = true;
    }

    /**
     * Other language models: download once in the background on
     * first OCR use, from the public Tesseract source (language
     * data files only; native libraries always stay inside the
     * app), into app-private storage. After that they work
     * offline like the bundled languages, and uninstalling the
     * app deletes them. If there is no internet, Urdu and
     * English still work and the download is retried later.
     */
    private static synchronized void downloadExtraModelsOnce(
            final Context ctx) {
        if (downloadStarted) return;
        boolean missing = false;
        for (String lang : DOWNLOADABLE) {
            if (!modelPresent(ctx, lang)) missing = true;
        }
        if (!missing) { downloadStarted = true; return; }
        downloadStarted = true;
        new Thread(new Runnable() {
            public void run() {
                for (String lang : DOWNLOADABLE) {
                    try {
                        if (modelPresent(ctx, lang)) continue;
                        File f = new File(tessdataDir(ctx),
                            lang + ".traineddata");
                        File tmp = new File(f.getAbsolutePath() + ".part");
                        HttpURLConnection conn = (HttpURLConnection)
                            new URL("https://github.com/tesseract-ocr/"
                                + "tessdata_fast/raw/main/" + lang
                                + ".traineddata").openConnection();
                        conn.setConnectTimeout(15000);
                        conn.setReadTimeout(60000);
                        long totalBytes = conn.getContentLengthLong();
                        setDownload("Downloading " + langName(lang)
                            + " reading model", 0);
                        InputStream in = conn.getInputStream();
                        FileOutputStream out = new FileOutputStream(tmp);
                        byte[] buf = new byte[65536];
                        int n;
                        long doneBytes = 0;
                        int lastPct = -1;
                        while ((n = in.read(buf)) > 0) {
                            out.write(buf, 0, n);
                            doneBytes += n;
                            if (totalBytes > 0) {
                                int pct = (int) Math.min(100,
                                    doneBytes * 100 / totalBytes);
                                if (pct != lastPct) {
                                    lastPct = pct;
                                    setDownload("Downloading "
                                        + langName(lang)
                                        + " reading model", pct);
                                }
                            }
                        }
                        out.close(); in.close();
                        clearDownload();
                        if (tmp.length() > 100000) {
                            tmp.renameTo(f);
                            invalidateEngine(lang);
                        } else tmp.delete();
                    } catch (Throwable ignored) {
                        // Offline or failed: bundled languages still
                        // work; retried next app start.
                    }
                }
            }
        }).start();
    }


    /**
     * Best-quality model for the detected language, downloaded
     * once in the background from the public Tesseract source
     * and stored in app-private storage, replacing the small
     * model for later pages. Size-checked and renamed into
     * place only when complete, so a half download never
     * breaks reading. A marker file stops repeat downloads.
     */
    private static void downloadBestOnce(final Context ctx,
            final String lang) {
        boolean wanted = false;
        for (String c : BEST_UPGRADE) if (c.equals(lang)) wanted = true;
        if (!wanted) return;
        synchronized (bestStarted) {
            if (bestStarted.contains(lang)) return;
            bestStarted.add(lang);
        }
        final File marker = new File(tessdataDir(ctx),
            lang + ".best");
        if (marker.exists()) return;
        statusLine = "Downloading the best " + langName(lang)
            + " OCR language model once for better reading. "
            + "After this it works offline.";
        new Thread(new Runnable() {
            public void run() {
                try {
                    File f = new File(tessdataDir(ctx),
                        lang + ".traineddata");
                    File tmp = new File(f.getAbsolutePath() + ".bestpart");
                    HttpURLConnection conn = (HttpURLConnection)
                        new URL("https://github.com/tesseract-ocr/"
                            + "tessdata_best/raw/main/" + lang
                            + ".traineddata").openConnection();
                    conn.setConnectTimeout(15000);
                    conn.setReadTimeout(120000);
                    long totalBytes = conn.getContentLengthLong();
                    setDownload("Downloading the best "
                        + langName(lang) + " reading model", 0);
                    InputStream in = conn.getInputStream();
                    FileOutputStream out = new FileOutputStream(tmp);
                    byte[] buf = new byte[65536];
                    int n;
                    long doneBytes = 0;
                    int lastPct = -1;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                        doneBytes += n;
                        if (totalBytes > 0) {
                            int pct = (int) Math.min(100,
                                doneBytes * 100 / totalBytes);
                            if (pct != lastPct) {
                                lastPct = pct;
                                setDownload("Downloading the best "
                                    + langName(lang)
                                    + " reading model", pct);
                            }
                        }
                    }
                    out.close(); in.close();
                    clearDownload();
                    if (tmp.length() > 1000000
                            && tmp.length() > f.length()) {
                        File old = new File(f.getAbsolutePath() + ".old");
                        if (f.exists()) f.renameTo(old);
                        if (tmp.renameTo(f)) {
                            invalidateEngine(lang);
                            old.delete();
                            new FileOutputStream(marker).close();
                            statusLine = "Best " + langName(lang)
                                + " OCR language model is ready. "
                                + "It now works offline.";
                        } else {
                            old.renameTo(f);
                            tmp.delete();
                            clearDownload();
                            statusLine = "";
                        }
                    } else {
                        tmp.delete();
                        clearDownload();
                        statusLine = "";
                    }
                } catch (Throwable ignored) {
                    // Offline: small model keeps working; retried
                    // on a later app start.
                    clearDownload();
                    statusLine = "";
                    synchronized (bestStarted) {
                        bestStarted.remove(lang);
                    }
                }
            }
        }).start();
    }

    private static String langName(String lang) {
        if ("ara".equals(lang)) return "Arabic";
        if ("fas".equals(lang)) return "Persian";
        if ("hin".equals(lang)) return "Hindi";
        if ("ben".equals(lang)) return "Bengali";
        if ("pan".equals(lang)) return "Punjabi";
        if ("pus".equals(lang)) return "Pashto";
        if ("snd".equals(lang)) return "Sindhi";
        if ("tur".equals(lang)) return "Turkish";
        return lang;
    }

    private static TessBaseAPI init(Context ctx, String lang)
            throws Exception {
        loadLibs();
        File base = new File(ctx.getFilesDir(), "ocr");
        TessBaseAPI api = new TessBaseAPI();
        if (!api.init(base.getAbsolutePath(), lang)) {
            throw new Exception("OCR could not start on this phone.");
        }
        api.setPageSegMode(TessBaseAPI.PageSegMode.PSM_AUTO);
        return api;
    }

    /**
     * Keep the document's own structure: OCR lines and blank-line
     * paragraphs stay in original order and language; wrapped lines
     * of one paragraph join, each paragraph is one swipe stop.
     * Only a very long paragraph is split, at a sentence end, so a
     * swipe never reads a whole page at once. No invented headings
     * or paragraphs.
     */
    static List<String> chunks(String text, boolean reflow) {
        List<String> out = new ArrayList<String>();
        if (text == null) return noText();
        // Joining wrapped lines always runs, whatever the
        // Better-reading feature state (that state gates only
        // the Kraken engine): a cached "off" state must not
        // leave every visual line as its own swipe. The
        // reflow parameter is kept for caller compatibility.
        out.addAll(Reflow.paragraphs(text));
        List<String> result = new ArrayList<String>();
        for (String c : out) {
            String t = c;
            while (t.length() > 600) {
                int cut = Math.max(t.lastIndexOf(". ", 600),
                    t.lastIndexOf("\u06d4 ", 600));
                if (cut < 200) cut = t.lastIndexOf(' ', 600);
                if (cut < 60) cut = 600;
                result.add(t.substring(0, cut + 1).trim());
                t = t.substring(cut + 1).trim();
            }
            if (!t.isEmpty()) result.add(t);
        }
        if (result.isEmpty()) return noText();
        return result;
    }

    private static void flush(List<String> out, StringBuilder cur) {
        if (cur.length() > 0) {
            out.add(cur.toString().trim());
            cur.setLength(0);
        }
    }
}
