package __PACKAGE__;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.widget.Button;
import android.widget.EditText;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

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
        "application/x-subrip", "text/vtt",
    };

    private static DocParse.Doc doc;
    private static String docName = "";
    private static String docKey = "";
    private static List<Integer> selection;   // null = whole document
    private static int position;              // index into current list
    // Lazy OCR state: only the page being read is OCR'd, never the
    // whole book upfront (a 130-page scanned novel OCR'd at open
    // exhausted memory and closed the app).
    private static File pdfFile;
    private static final Set<Integer> ocrNeeded = new HashSet<Integer>();
    // Pages read with the standard engine while the better Urdu
    // model was still downloading. Their text is shown for now
    // but is NOT final: when the model is ready they move back
    // to ocrNeeded and are read again (v2.4.0 kept them garbled
    // for the whole session). Invariant: a page is in at most
    // one of ocrNeeded / provisionalPages.
    private static final Set<Integer> provisionalPages =
        new HashSet<Integer>();
    private static Ui.Screen lastReaderScreen;
    private static int lastReaderPage = -1;
    private static int ocrGeneration = 0;
    private static int ocrTotal = 0;
    private static int priorityPage = -1;  // page user jumped to
    private static int waitingPage = -1;   // page user is waiting on
    // OCR sounds follow the waited-on page only (OcrSounds):
    // the waiting screen and its sound key, so Back / cancel /
    // a stale completion can never leave the loop running or
    // play the finish cue for a page nobody is waiting on.
    private static Ui.Screen waitingScreen;
    private static long waitingSoundKey = 0;
    private static boolean bgRunning = false;
    private static boolean bgStopped = false;

    /** Sound key for one wait: document generation + page. */
    private static long soundKey(int generation, int pageNo) {
        return ((long) generation << 32) | (pageNo & 0xffffffffL);
    }

    /**
     * Finish cue only when the waited-on page became readable:
     * a real OCR result (including a provisional page, readable
     * now and re-read later in silence), or a failed re-read
     * that kept the provisional text already shown. A page that
     * failed outright gets words, not a success sound.
     */
    static boolean finishSoundFor(boolean hasResult,
            boolean wasProvisional) {
        return hasResult || wasProvisional;
    }

    // ---------- entry screens ----------
    public static Ui.Screen intro(final MainActivity act) {
        OcrSounds.preload(act);
        Ui.Screen screen = new Ui.Screen(act, "Document Reader");
        screen.line("Read documents as clear text, page by page.");
        screen.hint("Supports PDF, Word, Excel, PowerPoint, OpenDocument, "
            + "EPUB books, RTF, and every kind of text file: txt, csv, "
            + "html, xml, json, markdown, subtitles and more.");
        screen.hint("Scanned or picture PDF pages are read with OCR "
            + "in Urdu and English, on your phone, without internet. "
            + "Clear printed pages read best.");
        screen.hint("Better Urdu reading: for Urdu and Arabic-script "
            + "pages a better reading model downloads once, about "
            + "13 MB, then works offline on your phone. Your "
            + "documents are never sent anywhere. Small Nastaliq "
            + "print can still have mistakes.");
        screen.hint("You can also open a document from your Files app "
            + "with Open with, or share a document to BCW Tools Pro. "
            + "While reading, Open this text in Notepad puts the "
            + "page text, or the complete file text, into Notepad "
            + "as a new note you can edit and save.");
        screen.hint("Choose any pages: type one or more page numbers from anywhere in this book or document, for example 5, 7, 13. This is only an example. If you read the book before and remember something is on this page and something on that page, open those pages together instead of opening them one by one. Next page and Previous page then move only among your chosen pages, like a small book of chosen pages.");
        screen.hint("OCR sounds: a soft sound when a page starts "
            + "reading with OCR, a quiet sound while you wait "
            + "for that page, and a sound when the page is "
            + "ready. Background loading of other pages makes "
            + "no sound.");
        screen.placeStatus();
        addVolumeButton(act, screen);
        screen.button("Open a document", new Ui.Action() {
            public void run() { act.pickDocument(); }
        });
        screen.button("Back", new Ui.Action() {
            public void run() {
                OcrSounds.cancelAny();
                act.docBack();
            }
        });
        return screen;
    }

    /** OCR sound volume Low/Medium/High, no Off (owner order
     *  2026-12-21). Tapping announces the new level, then
     *  plays the finish cue once at that level as a preview. */
    private static void addVolumeButton(final MainActivity act,
            final Ui.Screen screen) {
        final Button[] holder = new Button[1];
        holder[0] = screen.button(OcrSounds.volumeLabel(act),
            new Ui.Action() {
                public void run() {
                    int level = OcrSounds.cycleVolume(act);
                    Ui.relabel(holder[0],
                        OcrSounds.volumeLabel(act));
                    screen.announce("Document Reader OCR sound "
                        + "volume " + new String[]{"low",
                            "medium", "high"}[level] + ".");
                    new android.os.Handler(
                        android.os.Looper.getMainLooper())
                        .postDelayed(new Runnable() {
                            public void run() {
                                OcrSounds.preview(act);
                            }
                        }, 900);
                }
            });
    }

    /** Load + parse off the UI thread, then show page 1 (or remembered). */
    public static void open(final MainActivity act, final Uri uri) {
        // A new document supersedes any wait on the old one:
        // its loop stops, with no finish cue. Parsing itself
        // makes no sound; only a waited-on OCR page does.
        OcrSounds.cancelAny();
        OcrSounds.preload(act);
        waitingScreen = null;
        waitingSoundKey = 0;
        final Ui.Screen loading = new Ui.Screen(act, "Document Reader");
        loading.line("Opening document, please wait");
        act.navShowScreen(loading);
        new Thread(new Runnable() {
            public void run() {
                String name = displayName(act, uri);
                String mime = act.getContentResolver().getType(uri);
                try {
                    byte[] data = readAll(act, uri);
                    final DocParse.Doc parsed = DocParse.parse(name, mime,
                            data, FeatureStates.isOn(act,
                                FeatureStates.BETTER_READING));
                    final Set<Integer> needed = new HashSet<Integer>();
                    File kept = null;
                    if (parsed.isPdf && !parsed.ocrPages.isEmpty()) {
                        // Keep the PDF in cache so each page can be
                        // OCR'd lazily when the user reaches it.
                        kept = new File(act.getCacheDir(), "bcw-doc.pdf");
                        FileOutputStream fos = new FileOutputStream(kept);
                        fos.write(data); fos.close();
                        if (parsed.ocrPages.contains(-1)) {
                            int total = Ocr.pdfPageCount(kept);
                            parsed.pages.clear();
                            for (int i = 0; i < total; i++) {
                                List<String> ph = new ArrayList<String>();
                                ph.add("This page will be read with OCR when you open it.");
                                parsed.pages.add(new DocParse.Page("", ph));
                                needed.add(i);
                            }
                        } else {
                            needed.addAll(parsed.ocrPages);
                        }
                        parsed.note = "Scanned pages are read with OCR "
                            + "(Urdu and English) in the background, "
                            + "one page at a time. The page you open "
                            + "is read first. Clear printed pages "
                            + "read best.";
                    }
                    final File keptFile = kept;
                    act.runOnUiThread(new Runnable() {
                        public void run() {
                            doc = parsed;
                            docName = name;
                            pdfFile = keptFile;
                            ocrNeeded.clear();
                            ocrNeeded.addAll(needed);
                            provisionalPages.clear();
                            lastReaderScreen = null;
                            lastReaderPage = -1;
                            ocrTotal = needed.size();
                            priorityPage = -1;
                            waitingPage = -1;
                            waitingScreen = null;
                            waitingSoundKey = 0;
                            bgStopped = false;
                            ocrGeneration++;
                            final int gen = ocrGeneration;
                            final WeakReference<MainActivity> weakAct =
                                new WeakReference<MainActivity>(act);
                            KrakenOcr.setModelReadyListener(
                                new Runnable() {
                                    public void run() {
                                        MainActivity a = weakAct.get();
                                        if (a != null) {
                                            onBetterModelReady(a, gen);
                                        }
                                    }
                                });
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
                            showCurrent(act);
                            act.announceCurrent(name + ". " + parsed.format
                                + ". Total " + parsed.pages.size() + " pages.");
                        }
                    });
                } catch (final Throwable e) {
                    act.runOnUiThread(new Runnable() {
                        public void run() {
                            Ui.Screen err = new Ui.Screen(act, "Document Reader");
                            err.line(name);
                            err.err("This document could not be read. "
                                + "Please try another file.");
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


    /**
     * Model-download progress line for a reader screen: visible
     * bar + percentage, updated on every digit change while this
     * screen is in front. Speaks only while TalkBack focus stays
     * on the line (Ui.ProgressLine rule); hidden when no model
     * download is running.
     */
    private static void addModelProgress(final MainActivity act,
            final Ui.Screen screen) {
        final Ui.ProgressLine pl = screen.progressLine(
            "Reading model download progress");
        final android.os.Handler handler =
            new android.os.Handler(android.os.Looper.getMainLooper());
        final Runnable[] tick = new Runnable[1];
        tick[0] = new Runnable() {
            public void run() {
                if (!act.isCurrent(screen)) return;
                int pct = Ocr.downloadPercent();
                if (pct >= 0) {
                    pl.setVisible(true);
                    pl.setPercent(pct);
                } else {
                    pl.setVisible(false);
                }
                handler.postDelayed(tick[0], 400);
            }
        };
        int pct = Ocr.downloadPercent();
        pl.setVisible(pct >= 0);
        if (pct >= 0) pl.setPercent(pct);
        handler.postDelayed(tick[0], 400);
    }

    private static String progressLine() {
        // Provisional pages are readable but not final, so they
        // do not count as ready.
        int ready = ocrTotal - ocrNeeded.size()
            - provisionalPages.size();
        String line = "Pages ready: " + ready + " of " + ocrTotal + ".";
        if (!ocrNeeded.isEmpty()) {
            line += " Loading continues in the background.";
        }
        if (!provisionalPages.isEmpty()) {
            int n = provisionalPages.size();
            line += " " + n + (n == 1 ? " page was" : " pages were")
                + " read with standard OCR for now and will be "
                + "read again with the better Urdu model when "
                + "its download finishes.";
        }
        String model = Ocr.statusLine();
        if (!model.isEmpty()) line += " " + model;
        return line;
    }

    /** Move every provisional page back to the OCR queue. */
    static int requeueProvisional(Set<Integer> needed,
            Set<Integer> provisional) {
        int moved = 0;
        for (Integer page : provisional) {
            if (needed.add(page)) moved++;
        }
        provisional.clear();
        return moved;
    }

    /**
     * Better Urdu model download finished: re-read every page
     * that was read provisionally while it downloaded, the
     * page being viewed first. Respects Stop background
     * loading (the user resumes, or opens the page, to re-read)
     * and the feature being turned off meanwhile.
     */
    private static void onBetterModelReady(final MainActivity act,
            final int gen) {
        final boolean stopped;
        final boolean viewing;
        synchronized (DocReader.class) {
            if (gen != ocrGeneration || provisionalPages.isEmpty()) {
                return;
            }
            if (!FeatureStates.isOn(act,
                    FeatureStates.BETTER_READING)) {
                provisionalPages.clear();
                return;
            }
            if (lastReaderPage > 0 && provisionalPages.contains(
                    lastReaderPage - 1)) {
                priorityPage = lastReaderPage - 1;
            }
            requeueProvisional(ocrNeeded, provisionalPages);
            stopped = bgStopped;
            viewing = lastReaderScreen != null
                && act.isCurrent(lastReaderScreen);
        }
        act.runOnUiThread(new Runnable() {
            public void run() {
                if (gen != ocrGeneration) return;
                if (!stopped) startBackground(act);
                if (viewing && lastReaderScreen != null
                        && act.isCurrent(lastReaderScreen)) {
                    act.replaceCurrent(readerScreen(act));
                    act.announceCurrent(stopped
                        ? "Better Urdu reading model is ready. "
                            + "Resume background loading to read "
                            + "the earlier pages again with it."
                        : "Better Urdu reading model is ready. "
                            + "Pages read with standard OCR are "
                            + "being read again with it. "
                            + progressLine());
                }
            }
        });
    }

    /**
     * Background progressive OCR: current/jumped-to page first,
     * then the rest in order, one page at a time so memory stays
     * light. The document opens immediately; ready pages can be
     * read and jumped to while the rest load. Never crashes:
     * a failed page gets a plain message and loading continues.
     */
    private static synchronized void startBackground(
            final MainActivity act) {
        if (bgRunning || bgStopped || ocrNeeded.isEmpty()
                || pdfFile == null) return;
        bgRunning = true;
        final int gen = ocrGeneration;
        final File file = pdfFile;
        new Thread(new Runnable() {
            public void run() {
                try {
                    while (true) {
                        int idx;
                        synchronized (DocReader.class) {
                            if (gen != ocrGeneration || bgStopped) break;
                            // Belt and braces beside the download
                            // callback: never leave provisional
                            // pages behind once the model is ready.
                            if (!provisionalPages.isEmpty()
                                    && KrakenOcr.modelReady(act)
                                    && FeatureStates.isOn(act,
                                        FeatureStates.BETTER_READING)) {
                                requeueProvisional(ocrNeeded,
                                    provisionalPages);
                            }
                            if (ocrNeeded.isEmpty()) break;
                            if (priorityPage >= 0
                                    && ocrNeeded.contains(priorityPage)) {
                                idx = priorityPage;
                            } else {
                                idx = Integer.MAX_VALUE;
                                for (int n : ocrNeeded) {
                                    if (n < idx) idx = n;
                                }
                            }
                            priorityPage = -1;
                        }
                        Ocr.PageResult result = null;
                        try {
                            result = Ocr.ocrPdfPageResult(act, file, idx);
                        } catch (Throwable t) {
                            result = null;
                        }
                        final int doneIdx = idx;
                        final Ocr.PageResult done = result;
                        boolean rereadNow = false;
                        boolean wasProvisional = false;
                        synchronized (DocReader.class) {
                            if (gen != ocrGeneration) break;
                            wasProvisional =
                                provisionalPages.contains(doneIdx);
                            if (done != null && done.provisional
                                    && KrakenOcr.modelReady(act)) {
                                // Model became ready while this page
                                // was being read with the standard
                                // engine, too late for the download
                                // callback to re-queue it: keep it
                                // queued and read it again now with
                                // the better model instead of
                                // showing the garbled text as final.
                                rereadNow = true;
                                provisionalPages.remove(doneIdx);
                                if (waitingPage == doneIdx + 1
                                        || lastReaderPage
                                            == doneIdx + 1) {
                                    priorityPage = doneIdx;
                                }
                            } else if (done != null) {
                                doc.pages.set(doneIdx, new DocParse.Page(
                                    "", done.paragraphs));
                                ocrNeeded.remove(doneIdx);
                                if (done.provisional) {
                                    provisionalPages.add(doneIdx);
                                } else {
                                    provisionalPages.remove(doneIdx);
                                }
                            } else if (wasProvisional) {
                                // Re-read failed outright: keep the
                                // provisional text already shown
                                // rather than replacing it with an
                                // error, and do not loop on it.
                                ocrNeeded.remove(doneIdx);
                                provisionalPages.remove(doneIdx);
                            } else {
                                List<String> ph =
                                    new ArrayList<String>();
                                ph.add("This page could not be read "
                                    + "with OCR. Please try again.");
                                doc.pages.set(doneIdx,
                                    new DocParse.Page("", ph));
                                ocrNeeded.remove(doneIdx);
                            }
                        }
                        if (!rereadNow && wasProvisional
                                && done != null && !done.provisional
                                && waitingPage != doneIdx + 1
                                && lastReaderPage == doneIdx + 1
                                && lastReaderScreen != null
                                && act.isCurrent(lastReaderScreen)) {
                            // The page on screen was just re-read
                            // with the better model: refresh it so
                            // the garbled text is not left showing.
                            act.runOnUiThread(new Runnable() {
                                public void run() {
                                    if (gen != ocrGeneration
                                            || lastReaderScreen == null
                                            || !act.isCurrent(
                                                lastReaderScreen)) {
                                        return;
                                    }
                                    act.replaceCurrent(
                                        readerScreen(act));
                                    act.announceCurrent("Page "
                                        + (doneIdx + 1) + " has been "
                                        + "read again with the better "
                                        + "Urdu model. "
                                        + progressLine());
                                }
                            });
                        }
                        if (!rereadNow
                                && waitingPage == doneIdx + 1) {
                            // The waited-on page settled. A
                            // provisional page is readable now
                            // (finish cue; its later re-read is
                            // silent), a failed re-read kept its
                            // text (finish cue), a page that
                            // failed outright gets no success
                            // sound. rereadNow never reaches
                            // here: the wait, and its loop,
                            // continue into the re-read with no
                            // duplicate start cue.
                            waitingPage = -1;
                            final boolean success = finishSoundFor(
                                done != null, wasProvisional);
                            final long key = waitingSoundKey;
                            final Ui.Screen waitedOn = waitingScreen;
                            act.runOnUiThread(new Runnable() {
                                public void run() {
                                    if (gen != ocrGeneration) {
                                        OcrSounds.cancelWait(key);
                                        return;
                                    }
                                    if (waitedOn != null
                                            && !act.isCurrent(
                                                waitedOn)) {
                                        // Member left the waiting
                                        // screen: do not hijack
                                        // the screen they are on,
                                        // and no finish cue for a
                                        // wait they abandoned.
                                        if (waitingSoundKey == key) {
                                            waitingScreen = null;
                                            waitingSoundKey = 0;
                                        }
                                        OcrSounds.cancelWait(key);
                                        return;
                                    }
                                    waitingScreen = null;
                                    waitingSoundKey = 0;
                                    // Finish cue first, in the
                                    // same UI moment the page
                                    // replaces the waiting
                                    // screen: loop fades under
                                    // it, no gap, no delay.
                                    OcrSounds.finishWait(act, key,
                                        success);
                                    act.replaceCurrent(
                                        readerScreen(act));
                                    final String readyMsg = success
                                        ? "Page " + (doneIdx + 1)
                                            + " is ready. "
                                            + progressLine()
                                        : "Page " + (doneIdx + 1)
                                            + " could not be read "
                                            + "with OCR. "
                                            + progressLine();
                                    // Finish cue head start
                                    // before TalkBack speaks.
                                    new android.os.Handler(
                                        android.os.Looper
                                            .getMainLooper())
                                        .postDelayed(
                                            new Runnable() {
                                        public void run() {
                                            act.announceCurrent(
                                                readyMsg);
                                        }
                                    }, 600);
                                }
                            });
                        }
                    }
                } finally {
                    boolean restart;
                    synchronized (DocReader.class) {
                        bgRunning = false;
                        // Pages re-queued (model-ready callback)
                        // while this loop was finishing must not
                        // be stranded with no loop running.
                        restart = gen == ocrGeneration && !bgStopped
                            && !ocrNeeded.isEmpty();
                    }
                    if (restart) startBackground(act);
                }
            }
        }, "bcw-doc-ocr-bg").start();
    }

    /** Show current page; if not ready yet, prioritise it. */
    private static void showCurrent(final MainActivity act) {
        // Provisional pages waiting on the model: navigating
        // retries a download that failed earlier (e.g. offline),
        // so they are not stranded until the document is reopened.
        // No-op while a download runs or the model is ready.
        if (!provisionalPages.isEmpty()) {
            KrakenOcr.ensureModelDownload(act);
        }
        final List<Integer> list = currentList();
        if (position < 0) position = 0;
        if (position >= list.size()) position = list.size() - 1;
        final int pageNo = list.get(position);
        if (!ocrNeeded.contains(pageNo - 1) || pdfFile == null) {
            // Ready page: no sound, and any earlier wait's loop
            // stops. Background OCR of other pages is silent.
            waitingPage = -1;
            waitingScreen = null;
            waitingSoundKey = 0;
            OcrSounds.cancelAny();
            act.replaceCurrent(readerScreen(act));
            startBackground(act);
            return;
        }
        priorityPage = pageNo - 1;
        waitingPage = pageNo;
        bgStopped = false;
        final long key = soundKey(ocrGeneration, pageNo);
        final Ui.Screen loading = new Ui.Screen(act, docName);
        loading.line("Page " + pageNo + " of " + doc.pages.size() + ".");
        loading.line("Reading this page with OCR, please wait.");
        loading.line(progressLine());
        addModelProgress(act, loading);
        loading.hint("The whole document loads in the background, "
            + "one page at a time. You can go back and read ready "
            + "pages, or jump to any page and it will be read first.");
        loading.placeStatus();
        addVolumeButton(act, loading);
        loading.button("Cancel waiting for this page", new Ui.Action() {
            public void run() {
                waitingPage = -1;
                waitingScreen = null;
                waitingSoundKey = 0;
                OcrSounds.cancelWait(key);
                act.replaceCurrent(readerScreen(act));
                act.announceCurrent("You can read ready pages. "
                    + "Loading continues in the background. "
                    + progressLine());
            }
        });
        loading.button("Stop background loading", new Ui.Action() {
            public void run() {
                bgStopped = true;
                waitingPage = -1;
                waitingScreen = null;
                waitingSoundKey = 0;
                OcrSounds.cancelWait(key);
                act.replaceCurrent(readerScreen(act));
                act.announceCurrent("Background loading stopped.");
            }
        });
        // Back (or any navigation away) abandons the wait: the
        // loop stops and the page, when it lands, neither
        // hijacks the new screen nor plays the finish cue.
        // Identity check: completion / cancel / a superseding
        // wait clear or replace waitingScreen first, so their
        // replaceCurrent makes this a no-op.
        loading.onHide = new Runnable() {
            public void run() {
                if (waitingScreen != loading) return;
                waitingScreen = null;
                waitingSoundKey = 0;
                if (waitingPage == pageNo) waitingPage = -1;
                OcrSounds.cancelWait(key);
            }
        };
        waitingScreen = loading;
        waitingSoundKey = key;
        // Start cue first, announcement half a second later,
        // so TalkBack does not speak over the cue (owner
        // report 2026-12-21: sounds were not heard).
        OcrSounds.beginWait(act, key);
        act.replaceCurrent(loading);
        final String waitMsg = "Reading page " + pageNo
            + " with OCR, please wait. " + progressLine();
        new android.os.Handler(android.os.Looper.getMainLooper())
            .postDelayed(new Runnable() {
                public void run() {
                    if (act.isCurrent(loading)) {
                        act.announceCurrent(waitMsg);
                    }
                }
            }, 500);
        startBackground(act);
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
        if (ocrTotal > 0 && (!ocrNeeded.isEmpty()
                || !provisionalPages.isEmpty())) {
            screen.line(progressLine());
        } else if (ocrTotal > 0) {
            screen.line("All pages are ready.");
        }
        if (ocrTotal > 0) addModelProgress(act, screen);
        if (selection != null) {
            screen.subheading("Selected pages. Page " + pageNo
                + ", " + (position + 1) + " of " + list.size() + " selected");
        } else {
            screen.subheading("Page " + pageNo + " of " + doc.pages.size());
        }
        if (provisionalPages.contains(pageNo - 1)) {
            screen.line("This page was read with standard OCR "
                + "while the better Urdu model downloads, so it "
                + "may have mistakes. It will be read again "
                + "automatically when the model is ready.");
        }
        if (!page.title.isEmpty()) screen.line(page.title);
        for (String para : page.paragraphs) screen.line(para);

        screen.placeStatus();
        if (ocrNeeded.contains(pageNo - 1)) {
            screen.button("Read this page with OCR, page " + pageNo,
                new Ui.Action() {
                    public void run() { showCurrent(act); }
                });
        }
        if (position > 0) {
            final int prev = list.get(position - 1);
            screen.button("Previous page, page " + prev, new Ui.Action() {
                public void run() {
                    position--;
                    showCurrent(act);
                }
            });
        }
        if (position < list.size() - 1) {
            final int next = list.get(position + 1);
            screen.button("Next page, page " + next, new Ui.Action() {
                public void run() {
                    position++;
                    showCurrent(act);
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
                    showCurrent(act);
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
                    showCurrent(act);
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
                    showCurrent(act);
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
        // Extracted text into Notepad (owner order 2026-12-22):
        // the readable text, never the raw file, so a PDF or Word
        // file opens in Notepad as clean editable text. Hidden
        // while Notepad itself is Off/Hidden for this member.
        if (FeatureStates.isOn(act, "tool:notepad")) {
            final boolean pageReady = !ocrNeeded.contains(pageNo - 1);
            screen.button("Open this text in Notepad, page " + pageNo,
                new Ui.Action() {
                    public void run() {
                        if (!pageReady) {
                            screen.err("This page has not been read "
                                + "yet. Open it with OCR first, then "
                                + "its text can go to Notepad.");
                            return;
                        }
                        NativeTools2.openNotepadWithText(act,
                            notepadTitle(), pageText(currentPage));
                        act.announceCurrent("Page " + pageNo
                            + " text opened in Notepad as a new "
                            + "note. It is not saved until you tap "
                            + "Save in Notepad.");
                    }
                });
            if (ocrNeeded.isEmpty()) {
                screen.button("Open complete file text in Notepad, "
                        + "total " + doc.pages.size() + " pages",
                    new Ui.Action() {
                        public void run() {
                            StringBuilder sb = new StringBuilder();
                            for (int i = 0; i < doc.pages.size(); i++) {
                                sb.append("Page ").append(i + 1)
                                    .append("\n\n");
                                sb.append(pageText(doc.pages.get(i)))
                                    .append("\n\n");
                            }
                            NativeTools2.openNotepadWithText(act,
                                notepadTitle(), sb.toString().trim());
                            act.announceCurrent("Complete file text "
                                + "opened in Notepad as a new note, "
                                + "total " + doc.pages.size()
                                + " pages. It is not saved until you "
                                + "tap Save in Notepad.");
                        }
                    });
            } else {
                screen.hint("Open complete file text in Notepad "
                    + "appears when every page has been read. "
                    + "Until then, open one ready page at a time "
                    + "in Notepad.");
            }
        }
        if (!ocrNeeded.isEmpty() && !bgStopped) {
            screen.button("Stop background loading", new Ui.Action() {
                public void run() {
                    bgStopped = true;
                    // Reading a ready page: no loop should be
                    // running; stop one defensively.
                    OcrSounds.cancelAny();
                    act.replaceCurrent(readerScreen(act));
                    act.announceCurrent("Background loading stopped.");
                }
            });
        }
        if (!ocrNeeded.isEmpty() && bgStopped) {
            screen.button("Resume background loading", new Ui.Action() {
                public void run() {
                    bgStopped = false;
                    act.replaceCurrent(readerScreen(act));
                    // Resumed background loading is silent; the
                    // loop is only for a page being waited on.
                    startBackground(act);
                    act.announceCurrent("Background loading resumed. "
                        + progressLine());
                }
            });
        }
        screen.button("Open another document", new Ui.Action() {
            public void run() {
                OcrSounds.cancelAny();
                act.pickDocument();
            }
        });
        screen.button("Back", new Ui.Action() {
            public void run() {
                OcrSounds.cancelAny();
                act.docBack();
            }
        });
        lastReaderScreen = screen;
        lastReaderPage = pageNo;
        return screen;
    }

    /** Note title for text sent to Notepad: file name, no extension. */
    private static String notepadTitle() {
        String name = docName == null ? "" : docName.trim();
        int dot = name.lastIndexOf('.');
        if (dot > 0) name = name.substring(0, dot).trim();
        return name.isEmpty() ? "Document text" : name;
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
