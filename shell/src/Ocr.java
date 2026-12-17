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
 * Languages: Urdu, English, Arabic, Persian, Hindi, Bengali and
 * Punjabi models ship inside the app. Pashto, Sindhi and Turkish
 * models download once in the background on first OCR use (data
 * files only, then offline forever). The language is detected
 * automatically from the first page that has real text and then
 * reused for the whole document, so a book is not re-detected on
 * every page.
 *
 * Quality: pages render at about 300 DPI, are cleaned to
 * grayscale with contrast stretch, junk Latin fragments are
 * removed from Arabic-script pages, and multi-column pages are
 * ordered correctly (right column first for Urdu/Arabic script).
 * Honest limit: clear printed pages read best; very small
 * Nastaliq print, blurry, tilted or handwritten pages can still
 * have mistakes.
 */
public final class Ocr {
    private Ocr() {}

    /** Models inside the APK assets. */
    private static final String[] BUNDLED =
        {"eng", "urd", "ara", "fas", "hin", "ben", "pan"};
    /** Models fetched once in the background, then offline. */
    private static final String[] DOWNLOADABLE = {"pus", "snd", "tur"};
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

    /**
     * OCR ONE 0-based PDF page. Lazy by design: a large scanned
     * book must never be OCR'd whole at open (memory exhaustion
     * closed the app). One page at a time, bitmap capped.
     */
    public static List<String> ocrPdfPage(Context ctx, File pdf,
            int pageIndex) throws Exception {
        ensureModels(ctx);
        downloadExtraModelsOnce(ctx);
        ParcelFileDescriptor fd = ParcelFileDescriptor.open(pdf,
            ParcelFileDescriptor.MODE_READ_ONLY);
        PdfRenderer renderer = new PdfRenderer(fd);
        Bitmap bmp = null;
        try {
            if (pageIndex < 0 || pageIndex >= renderer.getPageCount()) {
                return noText();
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
            Result best;
            if (lang != null) {
                best = runOcr(ctx, bmp, lang);
            } else {
                best = detectAndRead(ctx, bmp);
                // Only remember a detection from a page with real
                // text; a cover page must not fix the language.
                if (best != null && best.letters >= 40
                        && best.confidence >= 25) {
                    synchronized (DETECTED) {
                        DETECTED.put(key, best.lang);
                    }
                }
            }
            if (best == null || best.letters < 3) return noText();
            return chunks(orderParagraphs(best, bmp.getWidth()));
        } finally {
            if (bmp != null) bmp.recycle();
            try { renderer.close(); } catch (Throwable ignored) {}
            try { fd.close(); } catch (Throwable ignored) {}
        }
    }

    private static final class Result {
        String lang;
        String text = "";
        String hocr = "";
        int confidence = 0;
        int letters = 0;
        double score = -1;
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
    private static Result detectAndRead(Context ctx, Bitmap bmp)
            throws Exception {
        Bitmap small = Bitmap.createScaledBitmap(bmp,
            Math.min(1400, bmp.getWidth()),
            Math.max(1, (int) ((long) bmp.getHeight()
                * Math.min(1400, bmp.getWidth()) / bmp.getWidth())),
            true);
        try {
            String[] probes = {"urd", "hin", "ben", "pan", "eng"};
            Result best = null;
            for (String probe : probes) {
                Result r = runOcr(ctx, small, probe);
                if (r != null && r.score > (best == null ? -1
                        : best.score)) best = r;
            }
            if (best == null) return null;
            // Refine inside the winning script family.
            if (best.lang.startsWith("urd")) {
                for (String cand : ARABIC_SCRIPT) {
                    if ("urd".equals(cand) || !modelPresent(ctx, cand)) {
                        continue;
                    }
                    Result r = runOcr(ctx, small, cand);
                    if (r != null && r.score > best.score) best = r;
                }
            } else if ("eng".equals(best.lang)
                    && modelPresent(ctx, "tur")) {
                Result r = runOcr(ctx, small, "tur");
                if (r != null && r.score > best.score) best = r;
            }
            if (best.letters < 3) return best;
            Result full = runOcr(ctx, bmp, best.lang);
            return full == null ? best : full;
        } finally {
            if (small != bmp) small.recycle();
        }
    }

    private static Result runOcr(Context ctx, Bitmap bmp, String lang)
            throws Exception {
        TessBaseAPI api = init(ctx, lang);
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
            r.text = cleanJunk(r.text, lang);
            r.letters = countLetters(r.text);
            // Confidence matters most; a probe that finds almost
            // no letters cannot win on confidence alone.
            double amount = Math.min(1.0, r.letters / 600.0);
            r.score = r.confidence * (0.35 + 0.65 * amount)
                + Math.min(10, r.letters / 200.0);
            return r;
        } finally {
            try { api.recycle(); } catch (Throwable ignored) {}
        }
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
                .replaceAll("<[^>]+>", " ");
            inner = decodeEntities(inner).replaceAll("\\s+", " ").trim();
            idx = end + 4;
            if (nums.length < 4 || inner.isEmpty()) continue;
            try {
                blocks.add(new String[]{nums[0], nums[1], nums[2],
                    cleanJunk(inner, r.lang)});
            } catch (Exception ignored) {}
        }
        if (blocks.size() < 2) return r.text;
        boolean rtl = false;
        for (String c : ARABIC_SCRIPT) {
            if (r.lang.startsWith(c)) rtl = true;
        }
        // Column of a block = which third of the page its centre
        // falls in; single-column pages keep natural order.
        final boolean rightFirst = rtl;
        final int width = Math.max(1, pageWidth);
        Collections.sort(blocks, new Comparator<String[]>() {
            public int compare(String[] a, String[] b) {
                int ca = column(a, width), cb = column(b, width);
                if (ca != cb) {
                    return rightFirst ? cb - ca : ca - cb;
                }
                return Integer.parseInt(a[1]) - Integer.parseInt(b[1]);
            }
            private int column(String[] b, int w) {
                int centre = (Integer.parseInt(b[0])
                    + Integer.parseInt(b[2])) / 2;
                int col = centre * 3 / w;
                return col > 2 ? 2 : col;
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
            + "page. Try the next page. "
            + "\u0627\u0633 \u0635\u0641\u062d\u06d2 \u067e\u0631 "
            + "\u067e\u0691\u06be\u0646\u06d2 \u0648\u0627\u0644\u0627 "
            + "\u0645\u062a\u0646 \u0646\u06c1\u06cc\u06ba \u0645\u0644\u0627\u06d4 "
            + "\u06cc\u06c1 \u0633\u0631\u0648\u0631\u0642 \u06cc\u0627 "
            + "\u0635\u0631\u0641 \u062a\u0635\u0648\u06cc\u0631 "
            + "\u0648\u0627\u0644\u0627 \u0635\u0641\u062d\u06c1 "
            + "\u06c1\u0648 \u0633\u06a9\u062a\u0627 \u06c1\u06d2\u06d4 "
            + "\u0627\u06af\u0644\u0627 \u0635\u0641\u062d\u06c1 "
            + "\u062f\u06cc\u06a9\u06be\u06cc\u06ba\u06d4");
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

    /** Copy bundled models out of assets once. No internet. */
    private static void ensureModels(Context ctx) throws Exception {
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
    }

    /**
     * Pashto, Sindhi and Turkish models: download once in the
     * background on first OCR use (language data files only;
     * native libraries always stay inside the app). After that
     * they work offline like the bundled languages. If there is
     * no internet, bundled languages still work and the download
     * is retried on a later OCR use.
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
                        InputStream in = conn.getInputStream();
                        FileOutputStream out = new FileOutputStream(tmp);
                        byte[] buf = new byte[65536];
                        int n;
                        while ((n = in.read(buf)) > 0) {
                            out.write(buf, 0, n);
                        }
                        out.close(); in.close();
                        if (tmp.length() > 100000) tmp.renameTo(f);
                        else tmp.delete();
                    } catch (Throwable ignored) {
                        // Offline or failed: bundled languages still
                        // work; retried next app start.
                    }
                }
            }
        }).start();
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
    static List<String> chunks(String text) {
        List<String> out = new ArrayList<String>();
        if (text == null) return noText();
        StringBuilder cur = new StringBuilder();
        for (String raw : text.split("\n")) {
            String line = raw.trim().replaceAll("\\s+", " ");
            if (line.isEmpty()) { flush(out, cur); continue; }
            if (cur.length() > 0) cur.append(' ');
            cur.append(line);
        }
        flush(out, cur);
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
