package __PACKAGE__;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.pdf.PdfRenderer;
import android.os.ParcelFileDescriptor;
import com.googlecode.tesseract.android.TessBaseAPI;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileInputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * On-device OCR (Tesseract, free and open source) for scanned or
 * picture PDF pages and for PDFs whose built-in text layer is
 * broken/garbled. Languages: Urdu + English. The free OCR engine
 * and language models download once on first OCR use (internet
 * needed that one time, about 13 MB) and are kept in the app
 * folder; after that OCR works offline. No paid service. Clear
 * printed pages read best; blurry, tilted or handwritten pages
 * can have mistakes.
 */
public final class Ocr {
    private Ocr() {}

    public interface Progress {
        void onPage(int pageNumber, int totalPages);
    }

    public static int pdfPageCount(Context ctx, byte[] pdf) throws Exception {
        File tmp = new File(ctx.getCacheDir(), "bcw-ocr-count.pdf");
        FileOutputStream fos = new FileOutputStream(tmp);
        fos.write(pdf); fos.close();
        ParcelFileDescriptor fd = ParcelFileDescriptor.open(tmp,
            ParcelFileDescriptor.MODE_READ_ONLY);
        PdfRenderer r = new PdfRenderer(fd);
        int n = r.getPageCount();
        r.close(); fd.close(); tmp.delete();
        return n;
    }

    /** OCR the given 0-based PDF pages; returns swipe-ready chunks per page. */
    public static List<List<String>> ocrPdfPages(Context ctx, byte[] pdf,
            List<Integer> pageIndexes, Progress progress) throws Exception {
        File tmp = new File(ctx.getCacheDir(), "bcw-ocr.pdf");
        FileOutputStream fos = new FileOutputStream(tmp);
        fos.write(pdf);
        fos.close();
        TessBaseAPI api = init(ctx);
        ParcelFileDescriptor fd = ParcelFileDescriptor.open(tmp,
            ParcelFileDescriptor.MODE_READ_ONLY);
        PdfRenderer renderer = new PdfRenderer(fd);
        List<List<String>> out = new ArrayList<List<String>>();
        try {
            for (int idx : pageIndexes) {
                if (progress != null) {
                    progress.onPage(idx + 1, renderer.getPageCount());
                }
                if (idx < 0 || idx >= renderer.getPageCount()) {
                    out.add(noText());
                    continue;
                }
                PdfRenderer.Page page = renderer.openPage(idx);
                // Render wide enough for OCR (about 2000 px across),
                // white background, then recognise.
                int w = Math.max(1200, Math.min(2400, page.getWidth() * 3));
                int h = Math.max(1, (int) ((long) page.getHeight() * w
                    / Math.max(1, page.getWidth())));
                Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                bmp.eraseColor(Color.WHITE);
                page.render(bmp, null, null,
                    PdfRenderer.Page.RENDER_MODE_FOR_PRINT);
                page.close();
                api.setImage(bmp);
                String text = api.getUTF8Text();
                api.clear();
                bmp.recycle();
                out.add(chunks(text));
            }
        } finally {
            renderer.close();
            fd.close();
            api.recycle();
            tmp.delete();
        }
        return out;
    }

    private static List<String> noText() {
        List<String> l = new ArrayList<String>();
        l.add("No readable text could be found on this page, even "
            + "with OCR. The page may be a blurry picture, handwriting, "
            + "or a language other than Urdu or English.");
        return l;
    }

    private static TessBaseAPI init(Context ctx) throws Exception {
        File base = new File(ctx.getFilesDir(), "ocr");
        File tessdata = new File(base, "tessdata");
        if (!tessdata.exists()) tessdata.mkdirs();
        ensureEngine(ctx, base);
        for (String lang : new String[]{"eng", "urd"}) {
            File f = new File(tessdata, lang + ".traineddata");
            if (f.exists() && f.length() > 100000) continue;
            download("https://github.com/tesseract-ocr/tessdata_fast"
                + "/raw/main/" + lang + ".traineddata", f);
        }
        TessBaseAPI api = new TessBaseAPI();
        if (!api.init(base.getAbsolutePath(), "urd+eng")) {
            throw new Exception("OCR could not start on this phone.");
        }
        api.setPageSegMode(TessBaseAPI.PageSegMode.PSM_AUTO);
        return api;
    }

    /**
     * Download the free Tesseract native libraries once (from the
     * Tesseract4Android release on JitPack) and load them from the
     * app folder. Keeps the APK small; afterwards OCR is offline.
     */
    private static void ensureEngine(Context ctx, File base)
            throws Exception {
        File libDir = new File(base, "lib");
        if (!libDir.exists()) libDir.mkdirs();
        String abi = android.os.Build.SUPPORTED_ABIS.length > 0
            ? android.os.Build.SUPPORTED_ABIS[0] : "arm64-v8a";
        if (!abi.equals("arm64-v8a") && !abi.equals("armeabi-v7a")) {
            abi = "arm64-v8a";
        }
        String[] libs = {"libjpeg.so", "libpngx.so",
            "libleptonica.so", "libtesseract.so"};
        boolean have = true;
        for (String lib : libs) {
            File f = new File(libDir, lib);
            if (!f.exists() || f.length() < 10000) have = false;
        }
        if (!have) {
            File aar = new File(base, "tesseract.aar");
            download("https://jitpack.io/com/github/adaptech-cz/"
                + "Tesseract4Android/tesseract4android/4.8.0/"
                + "tesseract4android-4.8.0.aar", aar);
            ZipInputStream zin = new ZipInputStream(
                new FileInputStream(aar));
            ZipEntry e;
            byte[] buf = new byte[65536];
            while ((e = zin.getNextEntry()) != null) {
                String prefix = "jni/" + abi + "/";
                if (e.getName().startsWith(prefix)
                        && e.getName().endsWith(".so")) {
                    File out = new File(libDir,
                        e.getName().substring(prefix.length()));
                    FileOutputStream fos = new FileOutputStream(out);
                    int n;
                    while ((n = zin.read(buf)) > 0) fos.write(buf, 0, n);
                    fos.close();
                }
            }
            zin.close();
            aar.delete();
        }
        for (String lib : libs) {
            File f = new File(libDir, lib);
            if (!f.exists()) {
                throw new Exception("OCR download did not complete. "
                    + "Connect to the internet and try again. OCR is "
                    + "downloaded free only the first time.");
            }
            System.load(f.getAbsolutePath());
        }
    }

    private static void download(String url, File dest) throws Exception {
        HttpURLConnection conn = (HttpURLConnection)
            new URL(url).openConnection();
        conn.setConnectTimeout(30000);
        conn.setReadTimeout(120000);
        conn.setInstanceFollowRedirects(true);
        InputStream in = conn.getInputStream();
        File tmp = new File(dest.getAbsolutePath() + ".part");
        FileOutputStream out = new FileOutputStream(tmp);
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        out.close();
        in.close();
        if (!tmp.renameTo(dest)) {
            throw new Exception("OCR download did not complete. "
                + "Connect to the internet and try again.");
        }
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
                    t.lastIndexOf("۔ ", 600));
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
