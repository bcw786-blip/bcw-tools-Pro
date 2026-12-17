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
import java.util.ArrayList;
import java.util.List;

/**
 * On-device OCR (Tesseract, free and open source) for scanned or
 * picture PDF pages and for PDFs whose built-in text layer is
 * broken/garbled. Languages: Urdu + English (tessdata_fast models
 * bundled in assets, extracted once to the app folder). No paid
 * service, no internet needed. Clear printed pages read best;
 * blurry, tilted or handwritten pages can have mistakes.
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
        for (String lang : new String[]{"eng", "urd"}) {
            File f = new File(tessdata, lang + ".traineddata");
            if (f.exists() && f.length() > 100000) continue;
            InputStream in = ctx.getAssets().open(
                "tessdata/" + lang + ".traineddata");
            FileOutputStream out = new FileOutputStream(f);
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.close();
            in.close();
        }
        TessBaseAPI api = new TessBaseAPI();
        if (!api.init(base.getAbsolutePath(), "urd+eng")) {
            throw new Exception("OCR could not start on this phone.");
        }
        // Assume a normal page of text, reading order top to bottom.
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
