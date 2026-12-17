package __PACKAGE__;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.widget.EditText;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Document Reader: accessible native reader for PDF, Word, Excel,
 * PowerPoint, OpenDocument, EPUB, RTF and every kind of text file.
 * Opened from Tools/home, from Android "Open with", or from Share.
 * Pages in text form, Previous/Next, Jump to page, and Choose pages
 * (any pages the user writes; numbers in hints are examples only).
 */
public final class DocReader {
    private DocReader() {}

    static final String[] MIME_TYPES = {
        "application/pdf",
        "text/plain", "text/csv", "text/tab-separated-values",
        "text/html", "text/xml", "text/markdown", "text/rtf",
        "application/rtf", "application/json", "application/xml",
        "application/msword",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "application/vnd.ms-excel",
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "application/vnd.ms-powerpoint",
        "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        "application/vnd.oasis.opendocument.text",
        "application/vnd.oasis.opendocument.spreadsheet",
        "application/vnd.oasis.opendocument.presentation",
        "application/epub+zip",
    };

    private static DocParse.Doc doc;
    private static String docName = "";
    private static String docKey = "";
    private static List<Integer> selection;   // null = whole document
    private static int position;              // index into current list

    // ---------- entry screens ----------
    public static Ui.Screen intro(final MainActivity act) {
        Ui.Screen screen = new Ui.Screen(act, "Document Reader");
        screen.line("Read documents as clear text, page by page.");
        screen.hint("Supports PDF, Word, Excel, PowerPoint, OpenDocument, "
            + "EPUB books, RTF, and every kind of text file: txt, csv, "
            + "html, xml, json, markdown, subtitles and more.");
        screen.hint("Scanned or picture PDF pages are read with OCR "
            + "in Urdu and English. The first time, OCR downloads "
            + "free once (internet needed, about 13 MB); after that "
            + "it works without internet. Clear printed pages read best.");
        screen.hint("You can also open a document from your Files app "
            + "with Open with, or share a document to BCW Tools Pro.");
        screen.hint("Choose any pages: type one or more page numbers from anywhere in this book or document, for example 5, 7, 13. This is only an example. If you read the book before and remember something is on this page and something on that page, open those pages together instead of opening them one by one. Next page and Previous page then move only among your chosen pages, like a small book of chosen pages.");
        screen.placeStatus();
        screen.button("Open a document", new Ui.Action() {
            public void run() { act.pickDocument(); }
        });
        screen.button("Back", new Ui.Action() {
            public void run() { act.docBack(); }
        });
        return screen;
    }

    /** Load + parse off the UI thread, then show page 1 (or remembered). */
    public static void open(final MainActivity act, final Uri uri) {
        final Ui.Screen loading = new Ui.Screen(act, "Document Reader");
        loading.line("Opening document, please wait");
        act.navShowScreen(loading);
        new Thread(new Runnable() {
            public void run() {
                String name = displayName(act, uri);
                String mime = act.getContentResolver().getType(uri);
                try {
                    byte[] data = readAll(act, uri);
                    final DocParse.Doc parsed = DocParse.parse(name, mime, data);
                    if (parsed.isPdf && !parsed.ocrPages.isEmpty()) {
                        runOcr(act, loading, data, parsed);
                    }
                    act.runOnUiThread(new Runnable() {
                        public void run() {
                            doc = parsed;
                            docName = name;
                            docKey = "bcw_doc_page_"
                                + Integer.toHexString((name + parsed.pages.size())
                                    .hashCode());
                            selection = null;
                            int remembered = 0;
                            try {
                                remembered = Integer.parseInt(
                                    ApiClient.pref(act, docKey));
                            } catch (Exception ignored) {}
                            position = Math.max(0, Math.min(remembered,
                                parsed.pages.size() - 1));
                            act.replaceCurrent(readerScreen(act));
                            act.announceCurrent(name + ". " + parsed.format
                                + ". Total " + parsed.pages.size() + " pages.");
                        }
                    });
                } catch (final Exception e) {
                    act.runOnUiThread(new Runnable() {
                        public void run() {
                            Ui.Screen err = new Ui.Screen(act, "Document Reader");
                            err.line(name);
                            err.err(e.getMessage() == null
                                ? "This document could not be read."
                                : e.getMessage());
                            err.button("Open another document", new Ui.Action() {
                                public void run() { act.pickDocument(); }
                            });
                            err.button("Back", new Ui.Action() {
                                public void run() { act.docBack(); }
                            });
                            act.replaceCurrent(err);
                        }
                    });
                }
            }
        }, "bcw-doc-open").start();
    }

    /** OCR missing/garbled PDF pages in place, with progress. */
    private static void runOcr(final MainActivity act,
            final Ui.Screen loading, byte[] data, DocParse.Doc parsed)
            throws Exception {
        List<Integer> indexes = new ArrayList<Integer>();
        boolean all = parsed.ocrPages.contains(-1);
        int total = Ocr.pdfPageCount(act, data);
        if (all) {
            for (int i = 0; i < total; i++) indexes.add(i);
            parsed.pages.clear();
            for (int i = 0; i < total; i++) {
                List<String> ph = new ArrayList<String>();
                ph.add("Reading this page with OCR, please wait.");
                parsed.pages.add(new DocParse.Page("", ph));
            }
        } else {
            indexes.addAll(parsed.ocrPages);
        }
        List<List<String>> results = Ocr.ocrPdfPages(act, data, indexes,
            new Ocr.Progress() {
                public void onPage(final int pageNumber, final int totalPages) {
                    act.runOnUiThread(new Runnable() {
                        public void run() {
                            act.announceCurrent("Reading page " + pageNumber
                                + " of " + totalPages + " with OCR, please wait.");
                        }
                    });
                }
            });
        for (int i = 0; i < indexes.size(); i++) {
            int idx = indexes.get(i);
            if (idx >= 0 && idx < parsed.pages.size()) {
                parsed.pages.set(idx,
                    new DocParse.Page("", results.get(i)));
            }
        }
        parsed.note = "Some pages were read with OCR (Urdu and English). "
            + "Clear printed pages read best; blurry or handwritten "
            + "pages can have mistakes.";
    }

    private static List<Integer> currentList() {
        if (selection != null) return selection;
        List<Integer> all = new ArrayList<Integer>();
        for (int i = 1; i <= doc.pages.size(); i++) all.add(i);
        return all;
    }

    private static Ui.Screen readerScreen(final MainActivity act) {
        final List<Integer> list = currentList();
        if (position < 0) position = 0;
        if (position >= list.size()) position = list.size() - 1;
        final int pageNo = list.get(position);
        DocParse.Page page = doc.pages.get(pageNo - 1);
        ApiClient.putPref(act, docKey, String.valueOf(pageNo - 1));

        Ui.Screen screen = new Ui.Screen(act, docName);
        screen.line(doc.format + ". Total " + doc.pages.size() + " pages.");
        if (!doc.note.isEmpty()) screen.hint(doc.note);
        if (selection != null) {
            screen.subheading("Selected pages. Page " + pageNo
                + ", " + (position + 1) + " of " + list.size() + " selected");
        } else {
            screen.subheading("Page " + pageNo + " of " + doc.pages.size());
        }
        if (!page.title.isEmpty()) screen.line(page.title);
        for (String para : page.paragraphs) screen.line(para);

        screen.placeStatus();
        if (position > 0) {
            final int prev = list.get(position - 1);
            screen.button("Previous page, page " + prev, new Ui.Action() {
                public void run() {
                    position--;
                    act.replaceCurrent(readerScreen(act));
                }
            });
        }
        if (position < list.size() - 1) {
            final int next = list.get(position + 1);
            screen.button("Next page, page " + next, new Ui.Action() {
                public void run() {
                    position++;
                    act.replaceCurrent(readerScreen(act));
                }
            });
        }

        final EditText jump = screen.field("Jump to page number",
            Ui.INPUT_NUMBER, "Total " + doc.pages.size() + " pages.");
        screen.button("Go to page", new Ui.Action() {
            public void run() {
                String value = jump.getText().toString().trim();
                try {
                    int n = Integer.parseInt(value);
                    if (n < 1 || n > doc.pages.size()) {
                        throw new NumberFormatException();
                    }
                    selection = null;
                    position = n - 1;
                    act.replaceCurrent(readerScreen(act));
                } catch (Exception e) {
                    screen.err("Write a page number from 1 to "
                        + doc.pages.size() + ".");
                }
            }
        });

        final EditText choose = screen.field("Choose any pages to read",
            Ui.INPUT_TEXT,
            "Type one or more page numbers from anywhere in this book or document, for example 5, 7, 13. This is only an example; write any pages you want. They open together, like a small book of your chosen pages, and Next page and Previous page move among them.");
        screen.button("Open selected pages", new Ui.Action() {
            public void run() {
                try {
                    selection = DocParse.parsePageSelection(
                        choose.getText().toString(), doc.pages.size());
                    position = 0;
                    act.replaceCurrent(readerScreen(act));
                    act.announceCurrent("Selected total " + selection.size()
                        + " pages.");
                } catch (DocParse.DocException e) {
                    screen.err(e.getMessage());
                }
            }
        });
        if (selection != null) {
            screen.button("Back to all pages", new Ui.Action() {
                public void run() {
                    position = list.get(position) - 1;
                    selection = null;
                    act.replaceCurrent(readerScreen(act));
                }
            });
        }
        final DocParse.Page currentPage = page;
        screen.button("Copy this page, page " + pageNo, new Ui.Action() {
            public void run() {
                copyText(act, screen, pageText(currentPage),
                    "Page " + pageNo + " copied.");
            }
        });
        if (selection != null) {
            final List<Integer> sel = new ArrayList<Integer>(selection);
            screen.button("Copy selected pages, total " + sel.size()
                    + " pages", new Ui.Action() {
                public void run() {
                    StringBuilder sb = new StringBuilder();
                    for (int n : sel) {
                        sb.append("Page ").append(n).append("\n\n");
                        sb.append(pageText(doc.pages.get(n - 1)))
                            .append("\n\n");
                    }
                    copyText(act, screen, sb.toString(),
                        "Selected total " + sel.size() + " pages copied.");
                }
            });
        }
        screen.button("Copy complete file text, total "
                + doc.pages.size() + " pages", new Ui.Action() {
            public void run() {
                StringBuilder sb = new StringBuilder();
                sb.append(docName).append("\n\n");
                for (int i = 0; i < doc.pages.size(); i++) {
                    sb.append("Page ").append(i + 1).append("\n\n");
                    sb.append(pageText(doc.pages.get(i))).append("\n\n");
                }
                copyText(act, screen, sb.toString(),
                    "Complete file text copied, total "
                    + doc.pages.size() + " pages.");
            }
        });
        screen.button("Open another document", new Ui.Action() {
            public void run() { act.pickDocument(); }
        });
        screen.button("Back", new Ui.Action() {
            public void run() { act.docBack(); }
        });
        return screen;
    }

    private static String pageText(DocParse.Page page) {
        StringBuilder sb = new StringBuilder();
        if (!page.title.isEmpty()) sb.append(page.title).append("\n\n");
        for (String para : page.paragraphs) {
            sb.append(para).append("\n\n");
        }
        return sb.toString().trim();
    }

    private static void copyText(MainActivity act, Ui.Screen screen,
            String text, String doneMessage) {
        ClipboardManager cm = (ClipboardManager)
            act.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText(docName, text.trim()));
            screen.ok(doneMessage);
        }
    }

    // ---------- file access ----------
    private static String displayName(MainActivity act, Uri uri) {
        String name = null;
        try {
            Cursor cursor = act.getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
            if (cursor != null) {
                if (cursor.moveToFirst()) name = cursor.getString(0);
                cursor.close();
            }
        } catch (Exception ignored) {}
        if (name == null || name.trim().isEmpty()) {
            String segment = uri.getLastPathSegment();
            name = segment == null || segment.trim().isEmpty()
                ? "Document" : segment;
            int slash = name.lastIndexOf('/');
            if (slash >= 0) name = name.substring(slash + 1);
        }
        return name;
    }
    private static byte[] readAll(MainActivity act, Uri uri) throws Exception {
        InputStream in = act.getContentResolver().openInputStream(uri);
        if (in == null) throw new DocParse.DocException(
            "This document could not be opened. Please try again.");
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[32768];
        int n;
        long total = 0;
        while ((n = in.read(buf)) > 0) {
            total += n;
            if (total > 60L * 1024 * 1024) {
                in.close();
                throw new DocParse.DocException(
                    "This file is too large to open here (over 60 MB).");
            }
            bos.write(buf, 0, n);
        }
        in.close();
        return bos.toByteArray();
    }

    /** Uri from an Open-with / Share intent, or null. */
    public static Uri intentUri(Intent intent) {
        if (intent == null) return null;
        String action = intent.getAction();
        if (Intent.ACTION_VIEW.equals(action)) return intent.getData();
        if (Intent.ACTION_SEND.equals(action)) {
            Uri uri = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            return uri;
        }
        return null;
    }
}
