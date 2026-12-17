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
        screen.hint("You can also open a document from your Files app "
            + "with Open with, or share a document to BCW Tools Pro.");
        screen.hint("Choose any pages: type one or more page numbers from anywhere in this book or document, for example 5, 7, 13. This is only an example. If you read the book before and remember something is on this page and something on that page, open those pages together instead of opening them one by one. Next page and Previous page then move only among your chosen pages, like a small book of chosen pages.");
        screen.hint("کوئی بھی صفحے چنیں: اس کتاب یا دستاویز میں کہیں سے بھی ایک یا زیادہ صفحوں کے نمبر لکھیں، مثال کے طور پر 5، 7، 13۔ یہ صرف مثال ہے۔ اگر کتاب پہلے پڑھی ہو اور یاد ہو کہ کچھ اس صفحے پر ہے اور کچھ اس صفحے پر، تو وہ صفحے الگ الگ کھولنے کے بجائے اکٹھے کھول لیں۔ پھر Next page اور Previous page صرف آپ کے چنے ہوئے صفحوں میں چلیں گے، جیسے چنے ہوئے صفحوں کی چھوٹی سی کتاب۔");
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
            "Type one or more page numbers from anywhere in this book or document, for example 5, 7, 13. This is only an example; write any pages you want. They open together, like a small book of your chosen pages, and Next page and Previous page move among them. "
            + "اس کتاب یا دستاویز میں کہیں سے بھی ایک یا زیادہ صفحوں کے نمبر لکھیں، مثال کے طور پر 5، 7، 13۔ یہ صرف مثال ہے، جو صفحے چاہیں لکھیں۔ وہ اکٹھے کھلیں گے، جیسے چنے ہوئے صفحوں کی چھوٹی سی کتاب، اور Next page اور Previous page انہی میں چلیں گے۔");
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
                StringBuilder sb = new StringBuilder();
                if (!currentPage.title.isEmpty()) {
                    sb.append(currentPage.title).append("\n\n");
                }
                for (String para : currentPage.paragraphs) {
                    sb.append(para).append("\n\n");
                }
                ClipboardManager cm = (ClipboardManager)
                    act.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText(docName,
                        sb.toString().trim()));
                    screen.ok("Page " + pageNo + " copied.");
                }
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
