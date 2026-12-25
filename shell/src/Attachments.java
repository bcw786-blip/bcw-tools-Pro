package __PACKAGE__;

import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.webkit.MimeTypeMap;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.view.View;
import android.widget.Button;
import android.widget.SeekBar;
import android.widget.TextView;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URLEncoder;
import java.util.HashMap;
import java.util.Map;

/**
 * Attach button in every chat (owner orders 2026-12-21):
 * Public chat, Message Admin team and the Live Voice Room.
 * Gallery (photos and videos), Audio, Document and Contact,
 * WhatsApp-style, at the left of the edit box. A sent file
 * keeps the exact name it had on the sender's phone. Writing
 * in the message box first and then tapping Attach sends that
 * text as the file's caption (read and cleared on the UI
 * thread before any background upload); with no caption the
 * phone file name is shown, as before. Document accepts ANY
 * file type (video, audio, APK, anything) and sends it as a
 * document/file: the recipient taps it, it downloads, and the
 * phone asks which app should open it. Gallery and Audio keep
 * their own photo/video and audio presentation. Polls are
 * NOT in Attach: they are Public chat only, created and viewed
 * from More options there. An Android app file (APK) can be
 * sent as a document; it is never installed automatically and
 * downloading one first shows a clear warning.
 *
 * Feature control (owner order 2026-12-22): sending files is
 * controlled separately in each place - "chat-files-public",
 * "chat-files-voiceroom" and "chat-files-adminteam" - each
 * starting Off-coming soon for ordinary members (owner turns
 * it On, or On for testers, in Admin Feature control).
 * Hidden removes the button in that place. In Public chat
 * and the Voice Room the Admin team can always send
 * (testing and moderation), but Message Admin team files
 * follow the chat-files-adminteam state for BOTH members
 * and the Admin team: Off shows Coming soon even in BCW
 * Admin, Hidden removes the button there too. The server
 * enforces the same gates plus type, size (10 MB members /
 * 25 MB Admin team) and daily limits.
 *
 * Contact privacy: Android's own contact picker is used, so only
 * the one contact the sender personally chooses is read and sent;
 * the address book is never read or uploaded.
 */
public final class Attachments {
    private Attachments() {}

    /** The old single control; kept only for the fallback in
     *  FeatureStates. New code passes the per-place key. */
    public static final String FEATURE =
        FeatureStates.LEGACY_CHAT_ATTACHMENTS;
    private static final long MAX_READ_BYTES = 26L * 1024 * 1024;

    public interface CaptionSource { String caption(); }
    public interface SentListener {
        default void onSent(JSONObject message) {}
        /** Same as onSent, with the transfer id of the
         *  optimistic item shown by onSending. Chats that
         *  render that item themselves override this to
         *  remove exactly it; the default keeps old
         *  listeners working unchanged. */
        default void onSentItem(JSONObject message,
                String transferId) { onSent(message); }
        /** Optimistic local item, shown before upload ends.
         *  Return true when the screen rendered it itself;
         *  false (default) lets Attachments insert it. */
        default boolean onSending(JSONObject optimisticMessage,
                String transferId) { return false; }
        default void onSendPending(JSONObject optimisticMessage,
                String transferId) {}
        default void onSendCancelled(
                JSONObject optimisticMessage,
                String transferId) {}
        default void onSendFailed(String message) {}
        /** The server refused the send for good (polls;
         *  file uploads keep their own Send again). */
        default void onSendError(JSONObject optimistic,
                String transferId, String message) {}
    }


    // ============================================================
    // Transfer engine (owner orders 2026-12-25, section 6):
    // one FIFO send queue for text / voice / file / contact so
    // messages go in the order they were sent and the compose
    // controls free at once; capped parallel downloads; live
    // upload/download percent; cancel for queued and active
    // transfers; offline sends persist on the phone (same
    // client message id on every retry, so the server dedupes)
    // and retry a bounded number of times, then on the next
    // flushPending() (app start / chat open / new send).
    // Battery: worker threads exist only while work is queued,
    // there is no polling loop and no wake lock; progress
    // callbacks fire only when the whole percent changes.
    // ============================================================

    /** Transfer callbacks, always on the UI thread. Percent is
     *  0-100, or -1 when the total size is unknown. onPending
     *  means saved on this phone, will send by itself. */
    public interface TransferListener {
        default void onProgress(int percent) {}
        default void onOk(JSONObject data) {}
        default void onDownloaded(File file) {}
        default void onPending() {}
        default void onCancelled() {}
        default void onError(ApiClient.ApiException error) {}
    }

    private static final Object TRANSFER_LOCK = new Object();
    private static final java.util.LinkedHashMap<String, Transfer>
        TRANSFERS = new java.util.LinkedHashMap<String, Transfer>();
    private static final java.util.ArrayDeque<Transfer> UPLOAD_QUEUE =
        new java.util.ArrayDeque<Transfer>();
    private static final java.util.ArrayDeque<Transfer> DOWNLOAD_QUEUE =
        new java.util.ArrayDeque<Transfer>();
    private static boolean uploadWorkerRunning;
    private static int downloadWorkers;
    private static final int MAX_DOWNLOAD_WORKERS = 3;
    private static final Handler transferHandler =
        new Handler(Looper.getMainLooper());

    private static final class Transfer {
        String id;
        String clientMsgId;
        String kind; // upload | json-send | download | json-download
        MainActivity act;
        String path;
        byte[] bytes;
        File file;
        JSONObject jsonBody;
        String contentType;
        Map<String, String> headers;
        JSONObject meta;
        File destFile;
        long knownSize;
        long createdAt;
        int percent = -1;
        String state = "queued"; // queued|preparing|sending|
            // downloading|waiting|done|failed|cancelled
        boolean preparing;
        boolean cancelled;
        boolean pendingNotified;
        int attempts;
        java.net.HttpURLConnection connection;
        final java.util.List<TransferListener> listeners =
            new java.util.ArrayList<TransferListener>();
    }

    private static Transfer newTransfer(MainActivity act,
            String kind, String path, JSONObject meta,
            TransferListener listener) {
        Transfer t = new Transfer();
        t.id = java.util.UUID.randomUUID().toString();
        t.clientMsgId = t.id;
        t.kind = kind;
        t.act = act;
        t.path = path;
        t.meta = meta == null ? new JSONObject() : meta;
        t.createdAt = System.currentTimeMillis();
        if (listener != null) t.listeners.add(listener);
        synchronized (TRANSFER_LOCK) {
            TRANSFERS.put(t.id, t);
            // Keep the registry bounded: drop oldest finished.
            while (TRANSFERS.size() > 200) {
                String drop = null;
                for (Map.Entry<String, Transfer> e
                        : TRANSFERS.entrySet()) {
                    String s = e.getValue().state;
                    if ("done".equals(s) || "failed".equals(s)
                            || "cancelled".equals(s)) {
                        drop = e.getKey();
                        break;
                    }
                }
                if (drop == null) break;
                TRANSFERS.remove(drop);
            }
        }
        return t;
    }

    private static void postUi(final Transfer t, final Runnable r) {
        if (t.act == null) return;
        t.act.runOnUiThread(new Runnable() {
            public void run() {
                if (!t.act.isFinishing()) r.run();
            }
        });
    }

    private static java.util.List<TransferListener> listenersOf(
            Transfer t) {
        synchronized (TRANSFER_LOCK) {
            return new java.util.ArrayList<TransferListener>(
                t.listeners);
        }
    }

    private static void fireProgress(final Transfer t,
            final int percent) {
        synchronized (TRANSFER_LOCK) {
            if (percent == t.percent) return;
            t.percent = percent;
        }
        final java.util.List<TransferListener> ls = listenersOf(t);
        if (ls.isEmpty()) return;
        postUi(t, new Runnable() {
            public void run() {
                for (TransferListener l : ls) {
                    try { l.onProgress(percent); }
                    catch (Exception ignored) {}
                }
            }
        });
    }

    /** Queue a binary message send (voice file / attachment).
     *  Returns the transfer id for percent / cancel queries. */
    public static String enqueueUpload(MainActivity act,
            String path, File file, String contentType,
            Map<String, String> headers, JSONObject meta,
            TransferListener listener) {
        Transfer t = newTransfer(act, "upload", path, meta, listener);
        t.file = file;
        t.contentType = contentType;
        t.headers = headers;
        queueUpload(t);
        return t.id;
    }

    /** Queue a JSON message send (text / official / contact)
     *  in the same FIFO order as voice and files. */
    public static String enqueueJsonSend(MainActivity act,
            String path, JSONObject body, JSONObject meta,
            TransferListener listener) {
        Transfer t = newTransfer(act, "json-send", path, meta,
            listener);
        t.jsonBody = body == null ? new JSONObject() : body;
        t.contentType = "application/json";
        queueUpload(t);
        return t.id;
    }

    /**
     * Reserve this send's place in the queue before its file
     * is prepared (copying a chosen file can take a moment;
     * a second send must not overtake the first). Follow with
     * startReservedUpload or failReservedUpload, always.
     */
    public static String reserveUpload(MainActivity act,
            JSONObject meta, TransferListener listener) {
        Transfer t = newTransfer(act, "upload", "", meta, listener);
        t.preparing = true;
        t.state = "preparing";
        queueUpload(t);
        return t.id;
    }

    public static void startReservedUpload(String transferId,
            String path, File file, String contentType,
            Map<String, String> headers) {
        synchronized (TRANSFER_LOCK) {
            Transfer t = TRANSFERS.get(transferId);
            if (t == null || t.cancelled) return;
            t.path = path;
            t.file = file;
            t.contentType = contentType;
            t.headers = headers;
            t.preparing = false;
            if ("preparing".equals(t.state)) t.state = "queued";
            TRANSFER_LOCK.notifyAll();
        }
    }

    public static void failReservedUpload(String transferId,
            final String message) {
        final Transfer t;
        synchronized (TRANSFER_LOCK) {
            t = TRANSFERS.get(transferId);
            if (t == null) return;
            t.preparing = false;
            t.state = "failed";
            UPLOAD_QUEUE.remove(t);
            TRANSFER_LOCK.notifyAll();
        }
        final java.util.List<TransferListener> ls = listenersOf(t);
        postUi(t, new Runnable() {
            public void run() {
                ApiClient.ApiException e =
                    new ApiClient.ApiException(0, "local",
                        message, null);
                for (TransferListener l : ls) {
                    try { l.onError(e); }
                    catch (Exception ignored) {}
                }
            }
        });
    }

    private static void queueUpload(Transfer t) {
        synchronized (TRANSFER_LOCK) {
            // FIFO by creation time, so a retrying older send
            // keeps its place ahead of newer sends.
            java.util.List<Transfer> all =
                new java.util.ArrayList<Transfer>(UPLOAD_QUEUE);
            int at = all.size();
            for (int i = 0; i < all.size(); i++) {
                if (all.get(i).createdAt > t.createdAt) {
                    at = i;
                    break;
                }
            }
            all.add(at, t);
            UPLOAD_QUEUE.clear();
            UPLOAD_QUEUE.addAll(all);
            if (!uploadWorkerRunning) {
                uploadWorkerRunning = true;
                new Thread(new Runnable() {
                    public void run() { uploadWorker(); }
                }, "bcw-send-queue").start();
            }
            TRANSFER_LOCK.notifyAll();
        }
    }

    private static void uploadWorker() {
        while (true) {
            Transfer t;
            synchronized (TRANSFER_LOCK) {
                while (true) {
                    t = UPLOAD_QUEUE.peekFirst();
                    if (t == null) {
                        uploadWorkerRunning = false;
                        return;
                    }
                    if (t.cancelled) {
                        UPLOAD_QUEUE.pollFirst();
                        continue;
                    }
                    if (!t.preparing) break;
                    // Head of queue is still being prepared;
                    // later sends wait their turn (order).
                    try { TRANSFER_LOCK.wait(1000); }
                    catch (InterruptedException ignored) {}
                }
                UPLOAD_QUEUE.pollFirst();
                t.state = "sending";
            }
            runUpload(t);
        }
    }

    private static void runUpload(final Transfer t) {
        java.net.HttpURLConnection c = null;
        try {
            byte[] body = null;
            long length;
            if ("json-send".equals(t.kind)) {
                body = t.jsonBody.toString()
                    .getBytes("UTF-8");
                length = body.length;
            } else if (t.file != null) {
                length = t.file.length();
            } else if (t.bytes != null) {
                body = t.bytes;
                length = body.length;
            } else {
                throw new Exception("Nothing to send.");
            }
            c = openConnection(t, "POST");
            synchronized (TRANSFER_LOCK) { t.connection = c; }
            if (t.cancelled) throw new CancelledException();
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type",
                t.contentType == null
                    ? "application/octet-stream" : t.contentType);
            c.setFixedLengthStreamingMode(length);
            OutputStream out = c.getOutputStream();
            InputStream in = body != null
                ? new java.io.ByteArrayInputStream(body)
                : new java.io.FileInputStream(t.file);
            try {
                byte[] buf = new byte[16384];
                long written = 0;
                int n;
                fireProgress(t, 0);
                while ((n = in.read(buf)) > 0) {
                    if (t.cancelled) {
                        throw new CancelledException();
                    }
                    out.write(buf, 0, n);
                    written += n;
                    if (length > 0) {
                        fireProgress(t, (int) Math.min(99,
                            written * 100 / length));
                    }
                }
                out.flush();
            } finally {
                try { in.close(); } catch (Exception ignored) {}
                try { out.close(); } catch (Exception ignored) {}
            }
            if (t.cancelled) throw new CancelledException();
            int status = c.getResponseCode();
            String text = readBodyText(c, status);
            if (status >= 400) throw apiError(status, text);
            JSONObject data;
            try {
                data = text.isEmpty() ? new JSONObject()
                    : new JSONObject(text);
            } catch (Exception e) {
                data = new JSONObject();
            }
            synchronized (TRANSFER_LOCK) {
                t.state = "done";
                t.connection = null;
            }
            deletePending(t);
            fireProgress(t, 100);
            final JSONObject result = data;
            final java.util.List<TransferListener> ls =
                listenersOf(t);
            postUi(t, new Runnable() {
                public void run() {
                    for (TransferListener l : ls) {
                        try { l.onOk(result); }
                        catch (Exception ignored) {}
                    }
                }
            });
        } catch (CancelledException e) {
            finishCancelled(t);
        } catch (final ApiClient.ApiException e) {
            if (t.cancelled) {
                finishCancelled(t);
            } else if (e.status == 0 || e.status == 429
                    || e.status >= 500) {
                parkPending(t);
            } else {
                synchronized (TRANSFER_LOCK) {
                    t.state = "failed";
                    t.connection = null;
                }
                deletePending(t);
                final java.util.List<TransferListener> ls =
                    listenersOf(t);
                postUi(t, new Runnable() {
                    public void run() {
                        for (TransferListener l : ls) {
                            try { l.onError(e); }
                            catch (Exception ignored) {}
                        }
                    }
                });
            }
        } catch (Exception e) {
            if (t.cancelled) {
                finishCancelled(t);
            } else {
                parkPending(t);
            }
        } finally {
            synchronized (TRANSFER_LOCK) { t.connection = null; }
            if (c != null && t.cancelled) {
                try { c.disconnect(); } catch (Exception ignored) {}
            }
        }
    }

    private static final class CancelledException
            extends Exception {}

    private static java.net.HttpURLConnection openConnection(
            Transfer t, String method) throws Exception {
        java.net.HttpURLConnection c =
            (java.net.HttpURLConnection) new java.net.URL(
                ApiClient.BASE + t.path).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(60000);
        c.setRequestMethod(method);
        c.setRequestProperty("Accept", "application/json");
        c.setRequestProperty("X-BCW-Client",
            ApiClient.APP_KIND + "/" + ApiClient.VERSION_NAME);
        String token = ApiClient.token(t.act);
        if (token != null && !token.isEmpty()) {
            c.setRequestProperty("Authorization",
                "Bearer " + token);
        }
        if (t.headers != null) {
            for (Map.Entry<String, String> h
                    : t.headers.entrySet()) {
                c.setRequestProperty(h.getKey(), h.getValue());
            }
        }
        if ("upload".equals(t.kind)
                || "json-send".equals(t.kind)) {
            c.setRequestProperty("X-BCW-Client-Msg-Id",
                t.clientMsgId);
        }
        return c;
    }

    private static String readBodyText(
            java.net.HttpURLConnection c, int status) {
        try {
            InputStream in = status >= 400
                ? c.getErrorStream() : c.getInputStream();
            if (in == null) return "";
            ByteArrayOutputStream out =
                new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            in.close();
            return new String(out.toByteArray(), "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    private static ApiClient.ApiException apiError(int status,
            String text) {
        String code = "";
        String message = "";
        JSONObject data = null;
        try {
            data = new JSONObject(text);
            JSONObject err = data.optJSONObject("error");
            if (err != null) {
                code = err.optString("code", "");
                message = err.optString("message", "");
            }
            if (message.isEmpty()) {
                message = data.optString("message", "");
            }
        } catch (Exception ignored) {}
        if (message.isEmpty()) {
            message = "Something went wrong. Please try again.";
        }
        return new ApiClient.ApiException(status, code, message,
            data);
    }

    // ---- offline pending sends (persisted, bounded retry) ----
    private static File pendingDir(android.content.Context ctx) {
        File d = new File(ctx.getFilesDir(),
            "bcw-transfer-outbox");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    private static void parkPending(final Transfer t) {
        synchronized (TRANSFER_LOCK) {
            t.state = "waiting";
            t.connection = null;
            t.attempts++;
        }
        // Persist bytes + meta so the send survives the app
        // closing; the same client message id is reused.
        try {
            File dir = pendingDir(t.act);
            File bin = new File(dir, t.id + ".bin");
            if ("json-send".equals(t.kind)) {
                writeFileBytes(bin,
                    t.jsonBody.toString().getBytes("UTF-8"));
            } else if (t.file != null
                    && !bin.getAbsolutePath().equals(
                        t.file.getAbsolutePath())) {
                copyFile(t.file, bin);
                t.file = bin;
            } else if (t.bytes != null) {
                writeFileBytes(bin, t.bytes);
                t.file = bin;
                t.bytes = null;
            }
            JSONObject meta = new JSONObject();
            meta.put("id", t.id);
            meta.put("kind", t.kind);
            meta.put("path", t.path);
            meta.put("contentType",
                t.contentType == null ? "" : t.contentType);
            JSONObject h = new JSONObject();
            if (t.headers != null) {
                for (Map.Entry<String, String> e
                        : t.headers.entrySet()) {
                    h.put(e.getKey(), e.getValue());
                }
            }
            meta.put("headers", h);
            meta.put("meta", t.meta);
            meta.put("at", t.createdAt);
            writeFileBytes(new File(dir, t.id + ".json"),
                meta.toString().getBytes("UTF-8"));
        } catch (Exception ignored) {}
        if (!t.pendingNotified) {
            t.pendingNotified = true;
            final java.util.List<TransferListener> ls =
                listenersOf(t);
            postUi(t, new Runnable() {
                public void run() {
                    for (TransferListener l : ls) {
                        try { l.onPending(); }
                        catch (Exception ignored) {}
                    }
                }
            });
        }
        // Bounded in-session retry (30s, 2m, 5m), no polling
        // and no wake lock; after that flushPending() (app
        // start, chat open, next send) retries it.
        final int attempt = t.attempts;
        if (attempt <= 3) {
            long delay = attempt == 1 ? 30000L
                : attempt == 2 ? 120000L : 300000L;
            transferHandler.postDelayed(new Runnable() {
                public void run() {
                    synchronized (TRANSFER_LOCK) {
                        if (t.cancelled
                                || !"waiting".equals(t.state)) {
                            return;
                        }
                        t.state = "queued";
                    }
                    queueUpload(t);
                }
            }, delay);
        }
    }

    private static void deletePending(Transfer t) {
        try {
            File dir = pendingDir(t.act);
            new File(dir, t.id + ".json").delete();
            new File(dir, t.id + ".bin").delete();
        } catch (Exception ignored) {}
    }

    /**
     * Retry every saved offline send, oldest first. Call on
     * app start (beside ApiClient.flushOutbox), when a chat
     * opens, and when connectivity returns. Safe to call often.
     */
    public static void flushPending(final MainActivity act) {
        if (act == null) return;
        // No session (logged out / not logged in yet): keep
        // every saved send on the phone. Sending now would
        // earn a 401 and delete it for good; logout itself
        // cancels saved sends (ApiClient.setToken).
        if (ApiClient.token(act).isEmpty()) return;
        try {
            File[] saved = pendingDir(act).listFiles();
            boolean any = false;
            if (saved != null) {
                for (File f : saved) {
                    if (f.getName().endsWith(".json")) {
                        any = true;
                        break;
                    }
                }
            }
            if (!any) return;
        } catch (Exception ignored) {
            return;
        }
        new Thread(new Runnable() {
            public void run() {
                try {
                    File[] files = pendingDir(act).listFiles();
                    if (files == null) return;
                    java.util.List<File> metas =
                        new java.util.ArrayList<File>();
                    for (File f : files) {
                        if (f.getName().endsWith(".json")) {
                            metas.add(f);
                        }
                    }
                    java.util.Collections.sort(metas,
                        new java.util.Comparator<File>() {
                        public int compare(File a, File b) {
                            return Long.compare(a.lastModified(),
                                b.lastModified());
                        }
                    });
                    for (File metaFile : metas) {
                        try {
                            JSONObject meta = new JSONObject(
                                new String(readFileBytes(metaFile),
                                    "UTF-8"));
                            String id = meta.optString("id");
                            Transfer t;
                            synchronized (TRANSFER_LOCK) {
                                t = TRANSFERS.get(id);
                                if (t != null && ("sending".equals(
                                        t.state)
                                        || "queued".equals(t.state)
                                        || "preparing".equals(
                                            t.state))) {
                                    continue;
                                }
                            }
                            if (t == null) {
                                t = newTransfer(act,
                                    meta.optString("kind",
                                        "upload"),
                                    meta.optString("path"),
                                    meta.optJSONObject("meta"),
                                    null);
                                String generatedId = t.id;
                                t.id = id;
                                t.clientMsgId = id;
                                synchronized (TRANSFER_LOCK) {
                                    TRANSFERS.remove(generatedId);
                                    TRANSFERS.put(id, t);
                                }
                                t.createdAt = meta.optLong("at",
                                    System.currentTimeMillis());
                                t.contentType = meta.optString(
                                    "contentType");
                                Map<String, String> headers =
                                    new HashMap<String, String>();
                                JSONObject h = meta.optJSONObject(
                                    "headers");
                                if (h != null) {
                                    java.util.Iterator<String> keys =
                                        h.keys();
                                    while (keys.hasNext()) {
                                        String k = keys.next();
                                        headers.put(k,
                                            h.optString(k));
                                    }
                                }
                                t.headers = headers;
                                // Restart-loaded send: keep
                                // its optimistic item's
                                // percent / Cancel / Send
                                // again controls truthful,
                                // and attach any watcher a
                                // reopened chat registered.
                                final String loadedId = id;
                                t.listeners.add(
                                    new TransferListener() {
                                    public void onProgress(
                                            int percent) {
                                        updateUploadUis(
                                            loadedId, percent,
                                            null, false, false);
                                    }
                                    public void onPending() {
                                        updateUploadUis(
                                            loadedId, -1,
                                            " Waiting to send. "
                                                + "It will send "
                                                + "by itself when "
                                                + "internet "
                                                + "returns.",
                                            false, false);
                                    }
                                    public void onCancelled() {
                                        updateUploadUis(
                                            loadedId, -1, null,
                                            true, false);
                                    }
                                    public void onError(
                                            ApiClient
                                                .ApiException e) {
                                        updateUploadUis(
                                            loadedId, -1,
                                            " Not sent.", true,
                                            false);
                                    }
                                });
                                synchronized (TRANSFER_LOCK) {
                                    java.util.List<
                                        TransferListener> ws =
                                        WATCHERS.remove(id);
                                    if (ws != null) {
                                        t.listeners.addAll(ws);
                                    }
                                }
                                File bin = new File(
                                    pendingDir(act), id + ".bin");
                                if ("json-send".equals(t.kind)) {
                                    t.jsonBody = new JSONObject(
                                        new String(
                                            readFileBytes(bin),
                                            "UTF-8"));
                                } else {
                                    t.file = bin;
                                }
                            }
                            t.attempts = 0;
                            t.act = act;
                            synchronized (TRANSFER_LOCK) {
                                t.state = "queued";
                            }
                            queueUpload(t);
                        } catch (Exception ignored) {}
                    }
                } catch (Exception ignored) {}
            }
        }, "bcw-transfer-flush").start();
    }

    /** Saved offline sends, oldest first, for re-rendering
     *  optimistic items after an app restart. Each entry is
     *  the meta given at enqueue plus id, path and at. */
    public static java.util.List<JSONObject> pendingUploads(
            MainActivity act) {
        java.util.List<JSONObject> out =
            new java.util.ArrayList<JSONObject>();
        try {
            File[] files = pendingDir(act).listFiles();
            if (files == null) return out;
            java.util.List<File> metas =
                new java.util.ArrayList<File>();
            for (File f : files) {
                if (f.getName().endsWith(".json")) metas.add(f);
            }
            java.util.Collections.sort(metas,
                new java.util.Comparator<File>() {
                public int compare(File a, File b) {
                    return Long.compare(a.lastModified(),
                        b.lastModified());
                }
            });
            for (File metaFile : metas) {
                try {
                    JSONObject meta = new JSONObject(new String(
                        readFileBytes(metaFile), "UTF-8"));
                    JSONObject item = meta.optJSONObject("meta");
                    if (item == null) item = new JSONObject();
                    item.put("transferId", meta.optString("id"));
                    item.put("path", meta.optString("path"));
                    item.put("at", meta.optLong("at"));
                    out.add(item);
                } catch (Exception ignored) {}
            }
        } catch (Exception ignored) {}
        return out;
    }

    /** Cancel a saved offline send that is not loaded yet. */
    public static boolean cancelPending(MainActivity act,
            String transferId) {
        if (transferId == null) return false;
        if (cancelTransfer(transferId)) return true;
        try {
            File dir = pendingDir(act);
            boolean had = new File(dir, transferId + ".json")
                .exists();
            new File(dir, transferId + ".json").delete();
            new File(dir, transferId + ".bin").delete();
            return had;
        } catch (Exception e) {
            return false;
        }
    }

    // Watchers for saved sends a reopened chat re-renders:
    // registered before flushPending loads the transfer
    // from disk, attached to it when it loads.
    private static final java.util.Map<String,
        java.util.List<TransferListener>> WATCHERS =
        new java.util.HashMap<String,
            java.util.List<TransferListener>>();

    /**
     * Follow one send by transfer id, whether it is already
     * loaded, waiting, or only saved on disk. Returns false
     * when the transfer is already finished (nothing more
     * will happen). Callbacks run on the UI thread.
     */
    public static boolean watchTransfer(String transferId,
            TransferListener listener) {
        if (transferId == null || listener == null) {
            return false;
        }
        synchronized (TRANSFER_LOCK) {
            Transfer t = TRANSFERS.get(transferId);
            if (t != null) {
                if (!isActiveState(t.state)) return false;
                t.listeners.add(listener);
                return true;
            }
            if (WATCHERS.size() > 100) WATCHERS.clear();
            java.util.List<TransferListener> ws =
                WATCHERS.get(transferId);
            if (ws == null) {
                ws = new java.util.ArrayList<
                    TransferListener>();
                WATCHERS.put(transferId, ws);
            }
            ws.add(listener);
            return true;
        }
    }

    /** A reopened chat's hook for re-rendered saved sends. */
    public interface PendingSent {
        /** Server copy of one saved send; append it. */
        void onSent(JSONObject message);
        /** Its waiting item left the list (sent, cancelled
         *  or refused): drop any reference to it. */
        default void onRemoved(View view) {}
    }

    /**
     * Re-render this chat's saved offline sends (text,
     * voice, file, contact, poll, official) as waiting
     * items in list order, oldest first, and retry them.
     * Call when a chat opens, after its messages load.
     * anchor is the view messages are inserted before
     * (null with container set: append into container, for
     * the Voice Room chat box). Items already on screen
     * (same screen reopened) are never doubled. Returns
     * the items rendered, in order.
     */
    public static java.util.List<View> renderPending(
            final MainActivity act, final Ui.Screen screen,
            final View anchor,
            final android.widget.LinearLayout container,
            String[] sendPaths, final PendingSent sent) {
        java.util.List<View> rendered =
            new java.util.ArrayList<View>();
        if (act == null || screen == null
                || sendPaths == null) return rendered;
        flushPending(act);
        android.view.ViewGroup parent = anchor != null
            ? screen.root : container;
        if (parent == null) return rendered;
        java.util.Set<String> wanted =
            new java.util.HashSet<String>(
                java.util.Arrays.asList(sendPaths));
        for (final JSONObject item : pendingUploads(act)) {
            if (!wanted.contains(ApiClient.s(item, "path"))) {
                continue;
            }
            final String transferId =
                ApiClient.s(item, "transferId");
            if (transferId.isEmpty()) continue;
            String tag = "bcw_pending_" + transferId;
            boolean shown = false;
            for (int i = 0; i < parent.getChildCount(); i++) {
                if (tag.equals(parent.getChildAt(i).getTag())) {
                    shown = true;
                    break;
                }
            }
            if (shown) continue;
            String type = ApiClient.s(item, "type");
            String text = ApiClient.s(item, "text");
            JSONObject optimistic =
                ApiClient.obj(item, "optimistic");
            final android.widget.LinearLayout block;
            final TextView line;
            if (optimistic.length() > 0
                    && ("attachment".equals(type)
                        || "contact".equals(type)
                        || "poll".equals(type))) {
                // The saved copy stands in for the sender's
                // own file, so Play/Open works after a
                // restart without downloading it back.
                String localPath = ApiClient.s(
                    ApiClient.obj(optimistic, "attachment"),
                    "localPath");
                File savedBin = new File(pendingDir(act),
                    transferId + ".bin");
                if (!localPath.isEmpty()
                        && savedBin.exists()
                        && savedBin.length() > 0) {
                    LOCAL_FILES.put(localPath, savedBin);
                }
                block = addOptimisticItem(act, screen,
                    optimistic, transferId);
                line = block.getChildCount() > 0
                    && block.getChildAt(0) instanceof TextView
                    ? (TextView) block.getChildAt(0) : null;
                if (line != null) {
                    String waiting = line.getText().toString()
                        .replace(". Sending.",
                            ". Waiting to send. It will "
                                + "send by itself when "
                                + "internet returns.");
                    line.setText(waiting);
                    line.setContentDescription(waiting);
                }
            } else {
                block = new android.widget.LinearLayout(act);
                block.setOrientation(
                    android.widget.LinearLayout.VERTICAL);
                String label;
                if ("official".equals(type)) {
                    label = "Official message from BCW to "
                        + "all users, waiting to send: " + text;
                } else if ("voice".equals(type)) {
                    label = "You: Voice note waiting to "
                        + "send, " + VoiceNote.durationText(
                            item.optLong("durationMs", 0))
                        + ". It will send by itself when "
                        + "internet returns.";
                } else if ("poll".equals(type)) {
                    label = "You: Poll waiting to send: "
                        + text + ". It will send by itself "
                        + "when internet returns.";
                } else if (!text.isEmpty()) {
                    label = "You: Waiting to send: " + text
                        + ". It will send by itself when "
                        + "internet returns.";
                } else {
                    label = "You: Waiting to send. It will "
                        + "send by itself when internet "
                        + "returns.";
                }
                line = Ui.lineText(act, label);
                block.addView(line,
                    Ui.matchWrapParams(act, 10));
                if ("voice".equals(type)) {
                    // Own waiting voice note plays locally
                    // from the saved copy after a restart.
                    String localAudioPath = ApiClient.s(item,
                        "localAudioPath");
                    File savedBin = new File(pendingDir(act),
                        transferId + ".bin");
                    if (!localAudioPath.isEmpty()
                            && savedBin.exists()
                            && savedBin.length() > 0) {
                        VoiceNote.rememberLocalVoice(
                            localAudioPath, savedBin);
                        VoiceNote.addMessageButtons(act,
                            screen, block,
                            "your voice message, "
                                + VoiceNote.durationText(
                                    item.optLong(
                                        "durationMs", 0)),
                            localAudioPath,
                            item.optLong("durationMs", 0),
                            null);
                    }
                }
                screen.buttonIn(block, "Cancel sending", 0,
                    new Ui.Action() {
                    public void run() {
                        cancelPending(act, transferId);
                    }
                });
            }
            block.setTag(tag);
            if (anchor != null) {
                screen.insertAt(screen.root
                    .indexOfChild(anchor), block);
            } else {
                container.addView(block,
                    Ui.matchWrapParams(act, 0));
            }
            rendered.add(block);
            final View itemView = block;
            final TextView itemLine = line;
            final String baseText = itemLine == null ? ""
                : itemLine.getText().toString();
            watchTransfer(transferId, new TransferListener() {
                public void onOk(JSONObject data) {
                    screen.remove(itemView);
                    if (itemView.getParent() instanceof
                            android.view.ViewGroup) {
                        ((android.view.ViewGroup)
                            itemView.getParent())
                            .removeView(itemView);
                    }
                    if (sent != null) {
                        sent.onRemoved(itemView);
                        sent.onSent(ApiClient.obj(data,
                            "message"));
                    }
                }
                public void onCancelled() {
                    screen.remove(itemView);
                    if (itemView.getParent() instanceof
                            android.view.ViewGroup) {
                        ((android.view.ViewGroup)
                            itemView.getParent())
                            .removeView(itemView);
                    }
                    if (sent != null) {
                        sent.onRemoved(itemView);
                    }
                    if (act.isCurrent(screen)) {
                        screen.announce(
                            "Sending cancelled.");
                    }
                }
                public void onError(
                        ApiClient.ApiException e) {
                    for (int i = itemView instanceof
                                android.widget.LinearLayout
                            ? ((android.widget.LinearLayout)
                                itemView).getChildCount() - 1
                            : -1; i >= 0; i--) {
                        View child = ((android.widget
                            .LinearLayout) itemView)
                            .getChildAt(i);
                        if (child instanceof Button) {
                            ((android.widget.LinearLayout)
                                itemView).removeView(child);
                        }
                    }
                    if (itemLine != null
                            && !baseText.isEmpty()) {
                        String notSent = baseText
                            + " Not sent. "
                            + e.getMessage();
                        itemLine.setText(notSent);
                        itemLine.setContentDescription(
                            notSent);
                    }
                    if (act.isCurrent(screen)) {
                        screen.err("Message not sent. "
                            + e.getMessage());
                    }
                }
            });
        }
        return rendered;
    }

    private static void writeFileBytes(File f, byte[] bytes)
            throws Exception {
        FileOutputStream out = new FileOutputStream(f);
        try { out.write(bytes); } finally { out.close(); }
    }

    private static byte[] readFileBytes(File f) throws Exception {
        InputStream in = new java.io.FileInputStream(f);
        try {
            ByteArrayOutputStream out =
                new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        } finally {
            in.close();
        }
    }

    private static void copyFile(File from, File to)
            throws Exception {
        InputStream in = new java.io.FileInputStream(from);
        try {
            OutputStream out = new FileOutputStream(to);
            try {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
            } finally {
                out.close();
            }
        } finally {
            in.close();
        }
    }

    // ---- downloads (capped parallel, deduped, cancellable) ----

    /** Download a raw file to destFile (temp file, then moved
     *  into place; a cancelled download leaves nothing). */
    public static String enqueueDownload(MainActivity act,
            String path, long knownSize, File destFile,
            TransferListener listener) {
        synchronized (TRANSFER_LOCK) {
            for (Transfer t : TRANSFERS.values()) {
                if ("download".equals(t.kind)
                        && path.equals(t.path)
                        && destFile != null
                        && t.destFile != null
                        && destFile.getAbsolutePath().equals(
                            t.destFile.getAbsolutePath())
                        && isActiveState(t.state)) {
                    if (listener != null
                            && !t.listeners.contains(listener)) {
                        t.listeners.add(listener);
                    }
                    return t.id;
                }
            }
        }
        Transfer t = newTransfer(act, "download", path, null,
            listener);
        t.knownSize = knownSize;
        t.destFile = destFile;
        queueDownload(t);
        return t.id;
    }

    /** Download a JSON body (voice audio) with real percent
     *  from the bytes received. onOk gets the parsed body. */
    public static String enqueueJsonDownload(MainActivity act,
            String path, long knownSize,
            TransferListener listener) {
        synchronized (TRANSFER_LOCK) {
            for (Transfer t : TRANSFERS.values()) {
                if ("json-download".equals(t.kind)
                        && path.equals(t.path)
                        && isActiveState(t.state)) {
                    if (listener != null
                            && !t.listeners.contains(listener)) {
                        t.listeners.add(listener);
                    }
                    return t.id;
                }
            }
        }
        Transfer t = newTransfer(act, "json-download", path,
            null, listener);
        t.knownSize = knownSize;
        queueDownload(t);
        return t.id;
    }

    private static boolean isActiveState(String state) {
        return "queued".equals(state)
            || "preparing".equals(state)
            || "sending".equals(state)
            || "downloading".equals(state)
            || "waiting".equals(state);
    }

    private static void queueDownload(Transfer t) {
        synchronized (TRANSFER_LOCK) {
            DOWNLOAD_QUEUE.addLast(t);
            while (downloadWorkers < MAX_DOWNLOAD_WORKERS
                    && downloadWorkers < DOWNLOAD_QUEUE.size()) {
                downloadWorkers++;
                new Thread(new Runnable() {
                    public void run() { downloadWorker(); }
                }, "bcw-download").start();
            }
            TRANSFER_LOCK.notifyAll();
        }
    }

    private static void downloadWorker() {
        while (true) {
            Transfer t;
            synchronized (TRANSFER_LOCK) {
                t = DOWNLOAD_QUEUE.pollFirst();
                if (t == null) {
                    downloadWorkers--;
                    return;
                }
                if (t.cancelled) continue;
                t.state = "downloading";
            }
            runDownload(t);
        }
    }

    private static void runDownload(final Transfer t) {
        java.net.HttpURLConnection c = null;
        File temp = null;
        try {
            c = openConnection(t, "GET");
            synchronized (TRANSFER_LOCK) { t.connection = c; }
            if (t.cancelled) throw new CancelledException();
            int status = c.getResponseCode();
            if (status >= 400) {
                throw apiError(status, readBodyText(c, status));
            }
            long total = c.getContentLengthLong() > 0
                ? c.getContentLengthLong() : t.knownSize;
            InputStream in = c.getInputStream();
            OutputStream out;
            ByteArrayOutputStream memory = null;
            if ("json-download".equals(t.kind)) {
                memory = new ByteArrayOutputStream();
                out = memory;
            } else {
                File parent = t.destFile.getParentFile();
                if (parent != null && !parent.exists()) {
                    parent.mkdirs();
                }
                temp = new File(parent,
                    t.destFile.getName() + ".part-" + t.id);
                out = new FileOutputStream(temp);
            }
            try {
                byte[] buf = new byte[16384];
                long read = 0;
                int n;
                fireProgress(t, total > 0 ? 0 : -1);
                while ((n = in.read(buf)) > 0) {
                    if (t.cancelled) {
                        throw new CancelledException();
                    }
                    out.write(buf, 0, n);
                    read += n;
                    if (memory != null
                            && read > 40L * 1024 * 1024) {
                        throw new ApiClient.ApiException(0,
                            "too_large",
                            "This voice message is too large "
                                + "to load.", null);
                    }
                    if (total > 0) {
                        fireProgress(t, (int) Math.min(99,
                            read * 100 / total));
                    }
                }
                out.flush();
            } finally {
                try { in.close(); } catch (Exception ignored) {}
                try { out.close(); } catch (Exception ignored) {}
            }
            if (t.cancelled) throw new CancelledException();
            synchronized (TRANSFER_LOCK) {
                t.state = "done";
                t.connection = null;
            }
            fireProgress(t, 100);
            final java.util.List<TransferListener> ls =
                listenersOf(t);
            if (memory != null) {
                final JSONObject data = new JSONObject(
                    new String(memory.toByteArray(), "UTF-8"));
                postUi(t, new Runnable() {
                    public void run() {
                        for (TransferListener l : ls) {
                            try { l.onOk(data); }
                            catch (Exception ignored) {}
                        }
                    }
                });
            } else {
                if (t.destFile.exists()) t.destFile.delete();
                if (temp != null && !temp.renameTo(t.destFile)) {
                    copyFile(temp, t.destFile);
                    temp.delete();
                }
                final File done = t.destFile;
                postUi(t, new Runnable() {
                    public void run() {
                        for (TransferListener l : ls) {
                            try { l.onDownloaded(done); }
                            catch (Exception ignored) {}
                        }
                    }
                });
            }
        } catch (CancelledException e) {
            if (temp != null) temp.delete();
            finishCancelled(t);
        } catch (final ApiClient.ApiException e) {
            if (temp != null) temp.delete();
            if (t.cancelled) {
                finishCancelled(t);
            } else {
                synchronized (TRANSFER_LOCK) {
                    t.state = "failed";
                    t.connection = null;
                }
                final java.util.List<TransferListener> ls =
                    listenersOf(t);
                postUi(t, new Runnable() {
                    public void run() {
                        for (TransferListener l : ls) {
                            try { l.onError(e); }
                            catch (Exception ignored) {}
                        }
                    }
                });
            }
        } catch (Exception e) {
            if (temp != null) temp.delete();
            if (t.cancelled) {
                finishCancelled(t);
            } else {
                synchronized (TRANSFER_LOCK) {
                    t.state = "failed";
                    t.connection = null;
                }
                final ApiClient.ApiException err =
                    new ApiClient.ApiException(0, "network",
                        "Could not reach the server. Check "
                            + "your internet and try again.",
                        null);
                final java.util.List<TransferListener> ls =
                    listenersOf(t);
                postUi(t, new Runnable() {
                    public void run() {
                        for (TransferListener l : ls) {
                            try { l.onError(err); }
                            catch (Exception ignored) {}
                        }
                    }
                });
            }
        } finally {
            synchronized (TRANSFER_LOCK) { t.connection = null; }
            if (c != null && t.cancelled) {
                try { c.disconnect(); } catch (Exception ignored) {}
            }
        }
    }

    private static void finishCancelled(final Transfer t) {
        synchronized (TRANSFER_LOCK) {
            t.state = "cancelled";
            t.connection = null;
            UPLOAD_QUEUE.remove(t);
            DOWNLOAD_QUEUE.remove(t);
            TRANSFER_LOCK.notifyAll();
        }
        deletePending(t);
        final java.util.List<TransferListener> ls =
            listenersOf(t);
        postUi(t, new Runnable() {
            public void run() {
                for (TransferListener l : ls) {
                    try { l.onCancelled(); }
                    catch (Exception ignored) {}
                }
            }
        });
    }

    /**
     * Cancel a queued, preparing, active or waiting transfer.
     * A send the server has already received cannot be taken
     * back; cancelling then only stops this phone waiting.
     */
    public static boolean cancelTransfer(String transferId) {
        if (transferId == null) return false;
        Transfer t;
        java.net.HttpURLConnection c;
        synchronized (TRANSFER_LOCK) {
            t = TRANSFERS.get(transferId);
            if (t == null || !isActiveState(t.state)) {
                return false;
            }
            t.cancelled = true;
            c = t.connection;
            boolean queued = UPLOAD_QUEUE.remove(t)
                | DOWNLOAD_QUEUE.remove(t);
            boolean waiting = "waiting".equals(t.state);
            boolean preparing = t.preparing;
            if (queued || waiting || preparing) {
                t.state = "cancelled";
                TRANSFER_LOCK.notifyAll();
            }
            if (c == null && (queued || waiting || preparing)) {
                // Nobody else will finish it; do it below.
            } else if (c == null) {
                return true; // worker will see the flag
            }
        }
        if (c != null) {
            try { c.disconnect(); } catch (Exception ignored) {}
            return true;
        }
        finishCancelled(t);
        return true;
    }

    /** Cancel everything (logout / account switch). */
    public static void cancelAllTransfers() {
        java.util.List<String> ids =
            new java.util.ArrayList<String>();
        synchronized (TRANSFER_LOCK) {
            for (Transfer t : TRANSFERS.values()) {
                if (isActiveState(t.state)) ids.add(t.id);
            }
        }
        for (String id : ids) cancelTransfer(id);
    }

    /** Current percent 0-100, -1 unknown / no such transfer. */
    public static int transferPercent(String transferId) {
        synchronized (TRANSFER_LOCK) {
            Transfer t = TRANSFERS.get(transferId);
            return t == null ? -1 : t.percent;
        }
    }

    /** queued|preparing|sending|downloading|waiting|done|
     *  failed|cancelled, or "" when unknown. */
    public static String transferState(String transferId) {
        synchronized (TRANSFER_LOCK) {
            Transfer t = TRANSFERS.get(transferId);
            return t == null ? "" : t.state;
        }
    }

    public static boolean isTransferActive(String transferId) {
        synchronized (TRANSFER_LOCK) {
            Transfer t = TRANSFERS.get(transferId);
            return t != null && isActiveState(t.state);
        }
    }

    /** Active download transfer id for a path, or null. */
    public static String activeDownloadId(String path) {
        synchronized (TRANSFER_LOCK) {
            for (Transfer t : TRANSFERS.values()) {
                if (("download".equals(t.kind)
                        || "json-download".equals(t.kind))
                        && path != null && path.equals(t.path)
                        && isActiveState(t.state)) {
                    return t.id;
                }
            }
        }
        return null;
    }

    /** Show the Attach button in this place at all? Hidden
     *  removes it for ordinary members; Admin-tagged members
     *  and testers with access still see it (testing). In
     *  BCW Admin it always shows in Public chat and the
     *  Voice Room, but Message Admin team follows the raw
     *  state there too (owner order 2026-12-22). */
    public static boolean visible(MainActivity act,
            String featureKey) {
        if (ApiClient.isAdmin()) {
            return !FeatureStates.CHAT_FILES_ADMINTEAM
                    .equals(featureKey)
                || !FeatureStates.HIDDEN.equals(
                    FeatureStates.state(act, featureKey));
        }
        return !FeatureStates.isHidden(act, featureKey);
    }

    /** May files actually be sent from this place now? Off
     *  keeps the button but tapping it shows Coming soon. */
    public static boolean allowed(MainActivity act,
            String featureKey) {
        if (ApiClient.isAdmin()) {
            return !FeatureStates.CHAT_FILES_ADMINTEAM
                    .equals(featureKey)
                || FeatureStates.rawIsOn(act, featureKey);
        }
        return FeatureStates.isOn(act, featureKey);
    }

    /** "document: file.pdf, 2.3 MB" / "contact: Name, number" /
     *  "poll: Title" for one-swipe message labels. */
    public static String label(JSONObject message) {
        JSONObject a = ApiClient.obj(message, "attachment");
        String kind = ApiClient.s(a, "kind");
        if (kind.isEmpty()) return "";
        if ("contact".equals(kind)) {
            return "Contact: " + ApiClient.s(a, "name") + ", "
                + ApiClient.s(a, "phone");
        }
        if ("poll".equals(kind)) {
            return "Poll: " + ApiClient.s(a, "name")
                + ". Tap to open the poll and vote";
        }
        // Document-form files are recognised by their ACTUAL
        // type (owner order 2026-12-22 night): a video sent
        // as Document is announced as a video with its file
        // name, an APK as an app package, a text file as
        // text, and so on - never generic "Document" for
        // everything.
        ShareOpen.Kind actual = actualKind(message);
        String kindWord = "image".equals(kind) ? "Photo"
            : "video".equals(kind) ? "Video"
            : "audio".equals(kind) ? "Audio file"
            : actual == ShareOpen.Kind.VIDEO ? "Video"
            : actual == ShareOpen.Kind.AUDIO ? "Audio file"
            : actual == ShareOpen.Kind.IMAGE ? "Photo"
            : actual == ShareOpen.Kind.PACKAGE
                ? "App package"
            : actual == ShareOpen.Kind.ARCHIVE ? "Archive"
            : actual == ShareOpen.Kind.TEXT ? "Text file"
            : actual == ShareOpen.Kind.DOCUMENT ? "Document"
            : "File";
        long size = a.optLong("sizeBytes", 0);
        String sizeText = size >= 1024 * 1024
            ? String.format(java.util.Locale.ENGLISH, "%.1f MB",
                size / (1024.0 * 1024.0))
            : Math.max(1, size / 1024) + " KB";
        // Owner naming rule (2026-12-22 night): media sent
        // through its category (Gallery/Audio) shows type
        // and size only, never the phone filename; the
        // sender's description is the caption after it.
        // Filename shows only for Document-sent files.
        boolean categoryMedia = "image".equals(kind)
            || "video".equals(kind) || "audio".equals(kind);
        // Audio/video duration in the file detail, after size
        // (owner order 2026-12-25): from the server field when
        // present, else from a duration probed on this phone
        // (sender's local copy / downloaded cache).
        String durationText = "";
        if (actual == ShareOpen.Kind.AUDIO
                || actual == ShareOpen.Kind.VIDEO) {
            long durationMs = messageDurationMs(message);
            if (durationMs > 0) {
                durationText = ", duration "
                    + VoiceNote.durationText(durationMs);
            }
        }
        if (categoryMedia) {
            return kindWord + ", " + sizeText + durationText
                + (ApiClient.b(a, "expired")
                    ? ". This file has expired" : "");
        }
        return kindWord + ": " + ApiClient.s(a, "name") + ", "
            + sizeText + durationText
            + (ApiClient.b(a, "expired")
                ? ". This file has expired"
                : actual == ShareOpen.Kind.PACKAGE
                    ? ". Warning: an app file can harm your "
                        + "phone. Tap only if you trust the "
                        + "sender; nothing installs by itself"
                    : ". Tap to download");
    }

    /**
     * "image" / "video" / "audio" only when sent through its
     * category. A video sent as Document stays a document
     * (filename shown), so it is not category media here.
     */
    public static String mediaKind(JSONObject message) {
        JSONObject a = ApiClient.obj(message, "attachment");
        String kind = ApiClient.s(a, "kind");
        if ("image".equals(kind) || "video".equals(kind)
                || "audio".equals(kind)) return kind;
        return "";
    }

    /**
     * The file's actual type, whatever form it was sent in.
     * Category media keep their category; a Document-form
     * file is recognised from its name and stored type, so
     * it gets the right open action (owner order
     * 2026-12-22 night).
     */
    public static ShareOpen.Kind actualKind(JSONObject message) {
        JSONObject a = ApiClient.obj(message, "attachment");
        String kind = ApiClient.s(a, "kind");
        if ("image".equals(kind)) return ShareOpen.Kind.IMAGE;
        if ("video".equals(kind)) return ShareOpen.Kind.VIDEO;
        if ("audio".equals(kind)) return ShareOpen.Kind.AUDIO;
        if ("app".equals(kind)) return ShareOpen.Kind.PACKAGE;
        return ShareOpen.kindOf(ApiClient.s(a, "name"),
            ApiClient.s(a, "mime"));
    }


    // Durations probed on this phone, by download path and by
    // name+size (the message line has no path). Bounded.
    private static final java.util.Map<String, Long>
        KNOWN_DURATIONS =
        new java.util.concurrent.ConcurrentHashMap<String, Long>();
    // Local copies that stand in for a server path (sender's
    // own file before/just after upload), so Play/Open never
    // downloads the sender's own file back.
    private static final java.util.Set<String> PROBING =
        java.util.Collections.newSetFromMap(
            new java.util.concurrent.ConcurrentHashMap<String,
                Boolean>());
    private static final java.util.Map<String, File>
        LOCAL_FILES =
        new java.util.concurrent.ConcurrentHashMap<String, File>();

    public static void rememberDuration(String path,
            String name, long sizeBytes, long durationMs) {
        if (durationMs <= 0) return;
        if (KNOWN_DURATIONS.size() > 500) KNOWN_DURATIONS.clear();
        if (path != null && !path.isEmpty()) {
            KNOWN_DURATIONS.put(path, durationMs);
        }
        if (name != null && !name.isEmpty()) {
            KNOWN_DURATIONS.put(name + "|" + sizeBytes,
                durationMs);
        }
    }

    /** Duration from server fields or this phone's probing. */
    public static long messageDurationMs(JSONObject message) {
        JSONObject a = ApiClient.obj(message, "attachment");
        long d = a.optLong("durationMs",
            a.optLong("audioDurationMs",
                a.optLong("videoDurationMs", 0)));
        if (d <= 0 && message != null) {
            d = message.optLong("audioDurationMs",
                message.optLong("durationMs", 0));
        }
        if (d <= 0) {
            String key = ApiClient.s(a, "name") + "|"
                + a.optLong("sizeBytes", 0);
            Long known = KNOWN_DURATIONS.get(key);
            if (known != null) d = known.longValue();
        }
        return Math.max(0, d);
    }

    /**
     * File detail for the message line: type/name, total
     * size, audio/video duration. Probes the cached/local
     * copy in the background when the duration is not known
     * yet, so the next render (and label()) includes it.
     */
    public static String detailLabel(final MainActivity act,
            final JSONObject message, final String path) {
        String text = label(message);
        ShareOpen.Kind actual = actualKind(message);
        if ((actual == ShareOpen.Kind.AUDIO
                || actual == ShareOpen.Kind.VIDEO)
                && messageDurationMs(message) <= 0
                && act != null && path != null) {
            Long known = KNOWN_DURATIONS.get(path);
            if (known == null) {
                final File cached = cachedFile(act, path,
                    ApiClient.s(ApiClient.obj(message,
                        "attachment"), "name"));
                if (cached != null && PROBING.add(path)) {
                    new Thread(new Runnable() {
                        public void run() {
                            try {
                                long d = probeDuration(cached);
                                JSONObject a = ApiClient.obj(
                                    message, "attachment");
                                rememberDuration(path,
                                    ApiClient.s(a, "name"),
                                    a.optLong("sizeBytes", 0),
                                    d);
                            } finally {
                                PROBING.remove(path);
                            }
                        }
                    }, "bcw-duration-probe").start();
                }
            }
        }
        return text;
    }

    /** Path to open/download for a message: the sender's
     *  local copy while it is still sending, else serverPath. */
    public static String pathFor(JSONObject message,
            String serverPath) {
        JSONObject a = ApiClient.obj(message, "attachment");
        String local = ApiClient.s(a, "localPath");
        if (!local.isEmpty()) return local;
        return serverPath;
    }

    public static boolean isLocalPath(String path) {
        return path != null && path.startsWith("/local-");
    }

    /** Server attachment path for a just-sent message. */
    public static String deriveAttachmentPath(String sendPath,
            String messageId) {
        if (sendPath == null || messageId == null
                || messageId.isEmpty()) return null;
        String id = ApiClient.enc(messageId);
        if (sendPath.startsWith(
                "/api/personal/conversations/")
                && sendPath.endsWith("/attach")) {
            return "/api/personal/messages/" + id
                + "/attachment";
        }
        if (sendPath.equals("/api/voice-room/chat/attach")) {
            return "/api/voice-room/chat/" + id
                + "/attachment";
        }
        if (sendPath.endsWith("/attach")
                && !sendPath.contains("/feed/")) {
            return sendPath.substring(0,
                    sendPath.length() - "/attach".length())
                + "/messages/" + id + "/attachment";
        }
        return null;
    }

    /** True when this file is already on the phone. */
    public static boolean isCached(MainActivity act,
            String path, String name) {
        return cachedFile(act, path, name) != null;
    }

    /** Cancel the download for a path, if one is running. */
    public static boolean cancelDownload(String path) {
        String id = activeDownloadId(path);
        return id != null && cancelTransfer(id);
    }

    /** True when this message gets an open/play button under
     *  it: every file attachment except contact/poll/expired. */
    public static boolean hasOpenButton(JSONObject message) {
        JSONObject a = ApiClient.obj(message, "attachment");
        String kind = ApiClient.s(a, "kind");
        return !kind.isEmpty() && !"contact".equals(kind)
            && !"poll".equals(kind)
            && !ApiClient.b(a, "expired");
    }

    /**
     * Open/play button under a chat message (owner orders
     * 2026-12-22 night), like Play under a voice message:
     * image/video open directly in BCW Player; attached
     * audio plays in place like a voice message, and
     * holding its Play button shows the position slider
     * first, with Open in Player as the next swipe;
     * Document-form files are recognised by actual type -
     * media to the Player, text/document to a choice of
     * BCW document tools, packages to the Package
     * Installer, archives to unzip. Filename is shown in
     * the message line for Document-form files only.
     * Returns true when controls were added.
     */
    // ---- auto download settings (owner order 2026-12-22
    // night): separate On/Off per type in Settings > Auto
    // download. Document-form media follow their recognised
    // type; text/document/package/archive follow Document.
    // Voice notes always auto-download, no option.
    private static String autoKey(ShareOpen.Kind kind) {
        return kind == ShareOpen.Kind.IMAGE ? "image"
            : kind == ShareOpen.Kind.VIDEO ? "video"
            : kind == ShareOpen.Kind.AUDIO ? "audio"
            : "document";
    }

    public static boolean autoDownloadOn(MainActivity act,
            ShareOpen.Kind kind) {
        return autoDownloadOn(act, kind, "");
    }

    /** Separate Personal/Public choices (owner order
     *  2026-12-24): files show a Download button and do NOT
     *  auto-download until the member turns that type On in
     *  Settings (rows appear only while attach is On). */
    public static boolean autoDownloadOn(MainActivity act,
            ShareOpen.Kind kind, String path) {
        String section = path != null
                && path.contains("/personal/")
            ? "personal_" : "public_";
        String pref = "bcw_autodl_" + section + autoKey(kind);
        return ApiClient.prefs(act).contains(pref)
            && ApiClient.prefBool(act, pref);
    }

    /** Settings screen (shared AppSettings). */
    public static Ui.Screen settingsScreen(
            final MainActivity act) {
        return AppSettings.screen(act);
    }

    /** Auto download On/Off rows for Settings: Public and
     *  Personal separately, each shown only while its files
     *  feature is On for this member (hidden while Coming
     *  soon/Off for ordinary members). Admin reports always
     *  auto-download; there is no setting for them. */
    public static void addAutoDownloadRows(
            final MainActivity act, final Ui.Screen screen) {
        String[][] sections = {
            {"public_", "Public chat files",
                FeatureStates.CHAT_FILES_PUBLIC},
            {"personal_", "Personal messages files",
                FeatureStates.CHAT_FILES_PERSONAL},
        };
        for (String[] section : sections) {
            if (!FeatureStates.isOn(act, section[2])) continue;
            screen.subheading(section[1]);
            addAutoRows(act, screen, section[0]);
        }
    }

    private static void addAutoRows(
            final MainActivity act, final Ui.Screen screen,
            final String section) {
        String[][] rows = {
            {"image", "Images auto download"},
            {"video", "Videos auto download"},
            {"audio", "Audio auto download"},
            {"document", "Documents auto download"},
        };
        for (final String[] row : rows) {
            final String pref = "bcw_autodl_" + section + row[0];
            final Button[] btn = new Button[1];
            btn[0] = screen.button("", new Ui.Action() {
                public void run() {
                    boolean on = autoPrefOn(act, pref, row[0]);
                    ApiClient.prefs(act).edit()
                        .putBoolean(pref, !on).apply();
                    paintAutoButton(act, btn[0], row[1], pref);
                    screen.announce(row[1] + " "
                        + (!on ? "on." : "off."));
                }
            });
            paintAutoButton(act, btn[0], row[1], pref);
        }
    }

    private static boolean autoPrefOn(MainActivity act,
            String pref, String key) {
        return ApiClient.prefs(act).contains(pref)
            && ApiClient.prefBool(act, pref);
    }

    private static void paintAutoButton(MainActivity act,
            Button btn, String label, String pref) {
        String key = pref.substring(pref.lastIndexOf('_') + 1);
        boolean on = autoPrefOn(act, pref, key);
        String text = label + ", " + (on ? "On" : "Off");
        btn.setText(text);
        btn.setContentDescription(text + ". Tap to turn "
            + (on ? "off." : "on."));
    }

    // ---- downloaded attachment cache (internal; voice
    // notes keep their own cache) ----
    // Auto-download failures cool down for a minute so a
    // re-rendering chat does not retry in a loop (battery).
    private static final java.util.Map<String, Long>
        downloadFailedAt =
        new java.util.concurrent.ConcurrentHashMap<String, Long>();

    private static File cacheTarget(MainActivity act,
            String path, String name) {
        File dir = new File(act.getFilesDir(), "attach-cache");
        if (!dir.exists()) dir.mkdirs();
        String ext = ShareOpen.extensionOf(name);
        return new File(dir,
            Integer.toHexString((path + "|" + name).hashCode())
            + (ext.isEmpty() ? ".file" : "." + ext));
    }

    private static File cachedFile(MainActivity act,
            String path, String name) {
        if (path != null) {
            File local = LOCAL_FILES.get(path);
            if (local != null && local.exists()
                    && local.length() > 0) return local;
        }
        File f = cacheTarget(act, path, name);
        if (f.exists() && f.length() > 0) return f;
        // Earlier attached-audio cache location.
        File old = new File(new File(act.getFilesDir(),
            "attach-audio-cache"), f.getName());
        if (old.exists() && old.length() > 0) return old;
        return null;
    }

    private interface CacheCallback {
        void onOk(File file);
        void onError(String message);
        default void onCancelled() {}
        default void onProgress(int percent) {}
    }

    /** Download into the cache through the transfer engine:
     *  percent, cancel and dedupe included. Returns the
     *  transfer id, or null when already cached. */
    private static String downloadToCache(
            final MainActivity act, final String path,
            final String name, long size,
            final CacheCallback cb) {
        File cached = cachedFile(act, path, name);
        if (cached != null) {
            if (cb != null) cb.onOk(cached);
            return null;
        }
        if (isLocalPath(path)) {
            if (cb != null) {
                cb.onError("This file is still sending.");
            }
            return null;
        }
        return enqueueDownload(act, path, size,
            cacheTarget(act, path, name),
            new TransferListener() {
            public void onProgress(int percent) {
                if (cb != null) cb.onProgress(percent);
            }
            public void onDownloaded(final File file) {
                downloadFailedAt.remove(path);
                // Learn the audio/video duration for the
                // file detail on the next render.
                new Thread(new Runnable() {
                    public void run() {
                        long d = probeDuration(file);
                        rememberDuration(path, name,
                            file.length(), d);
                    }
                }, "bcw-duration-probe").start();
                if (cb != null) cb.onOk(file);
            }
            public void onError(ApiClient.ApiException e) {
                downloadFailedAt.put(path,
                    System.currentTimeMillis());
                if (cb != null) cb.onError(e.getMessage());
            }
            public void onCancelled() {
                if (cb != null) cb.onCancelled();
            }
        });
    }

    /** Silent background download when auto download is On. */
    private static String maybeAutoDownload(
            final MainActivity act, final String path,
            final String name, long size) {
        if (cachedFile(act, path, name) != null) return null;
        String active = activeDownloadId(path);
        if (active != null) return active;
        Long failed = downloadFailedAt.get(path);
        if (failed != null && System.currentTimeMillis()
                - failed.longValue() < 60000L) return null;
        return downloadToCache(act, path, name, size, null);
    }

    // ---- download controls: Download -> Cancel download,
    // next swipe is the progress item. Ui.ProgressLine speaks
    // changing percent only while TalkBack focus stays on it
    // and never repeats the same percent (owner order
    // 2026-12-25). ----
    private static final class DownloadUi {
        MainActivity act;
        Ui.Screen screen;
        android.widget.LinearLayout block;
        JSONObject message;
        String path;
        String name;
        String mime;
        long size;
        String typeWord;
        Button btn;
        Button playBtn;
        Ui.ProgressLine progress;
        boolean openControlsPresent;
        boolean userInitiated;
        boolean finished;
        String transferId;
    }

    private static DownloadUi addDownloadControls(
            final MainActivity act, final Ui.Screen screen,
            final android.widget.LinearLayout block,
            final JSONObject message, final String path,
            boolean openControlsPresent, Button playBtn) {
        JSONObject a = ApiClient.obj(message, "attachment");
        final DownloadUi ui = new DownloadUi();
        ui.act = act;
        ui.screen = screen;
        ui.block = block;
        ui.message = message;
        ui.path = path;
        ui.name = ApiClient.s(a, "name");
        ui.mime = ApiClient.s(a, "mime");
        ui.size = a.optLong("sizeBytes", 0);
        ShareOpen.Kind actual = actualKind(message);
        ui.typeWord = actual == ShareOpen.Kind.IMAGE ? "image"
            : actual == ShareOpen.Kind.VIDEO ? "video"
            : actual == ShareOpen.Kind.AUDIO ? "audio" : "file";
        ui.openControlsPresent = openControlsPresent;
        ui.playBtn = playBtn;
        if (openControlsPresent
                && cachedFile(act, path, ui.name) != null) {
            ui.finished = true;
            return ui;
        }
        ui.btn = screen.buttonIn(block,
            "Download " + ui.typeWord, 0, new Ui.Action() {
            public void run() {
                if (ui.transferId != null
                        && isTransferActive(ui.transferId)) {
                    cancelTransfer(ui.transferId);
                } else {
                    ui.userInitiated = true;
                    startDownloadUi(ui, true);
                }
            }
        });
        ui.progress = new Ui.ProgressLine(act,
            "Downloading " + ui.typeWord);
        ui.progress.setVisible(false);
        block.addView(ui.progress.box,
            Ui.matchWrapParams(act, 4));
        String active = activeDownloadId(path);
        if (active != null) {
            // Already downloading (auto download, streaming
            // Play, or an earlier render): show Cancel and
            // the live progress, attached to that transfer.
            ui.transferId = active;
            paintDownloadUi(ui, true);
            attachDownloadUi(ui);
        }
        return ui;
    }

    private static void paintDownloadUi(DownloadUi ui,
            boolean active) {
        if (active) {
            ui.btn.setText("Cancel download");
            ui.btn.setContentDescription("Cancel download");
            ui.progress.setVisible(true);
            int pct = ui.transferId == null ? 0
                : Math.max(0, transferPercent(ui.transferId));
            ui.progress.setPercent(pct);
        } else {
            ui.progress.setVisible(false);
        }
    }

    private static void attachDownloadUi(final DownloadUi ui) {
        downloadToCache(ui.act, ui.path, ui.name, ui.size,
            new CacheCallback() {
            public void onProgress(int percent) {
                if (percent >= 0) ui.progress.setPercent(percent);
            }
            public void onOk(File file) { finishDownloadUi(ui); }
            public void onError(String message) {
                failDownloadUi(ui, message);
            }
            public void onCancelled() { cancelDownloadUi(ui); }
        });
    }

    private static void startDownloadUi(final DownloadUi ui,
            boolean announce) {
        if (ui.finished) return;
        downloadFailedAt.remove(ui.path);
        ui.btn.setText("Cancel download");
        ui.btn.setContentDescription("Cancel download");
        ui.progress.setVisible(true);
        ui.progress.setPercent(0);
        if (announce) {
            ui.screen.announce("Downloading " + ui.typeWord
                + ". Swipe next for progress.");
        }
        ui.transferId = downloadToCache(ui.act, ui.path,
            ui.name, ui.size, new CacheCallback() {
            public void onProgress(int percent) {
                if (percent >= 0) ui.progress.setPercent(percent);
            }
            public void onOk(File file) { finishDownloadUi(ui); }
            public void onError(String message) {
                failDownloadUi(ui, message);
            }
            public void onCancelled() { cancelDownloadUi(ui); }
        });
        if (ui.transferId == null) {
            // Was already cached after all.
            finishDownloadUi(ui);
        }
    }

    private static void finishDownloadUi(DownloadUi ui) {
        if (ui.finished) return;
        ui.finished = true;
        boolean focusWasHere = ui.btn.isAccessibilityFocused()
            || ui.progress.box.isAccessibilityFocused();
        int at = ui.block.indexOfChild(ui.btn);
        ui.block.removeView(ui.btn);
        ui.block.removeView(ui.progress.box);
        if (!ui.openControlsPresent) {
            if (ui.playBtn != null) {
                int playAt = ui.block.indexOfChild(ui.playBtn);
                if (playAt >= 0 && playAt < at) at = playAt;
                ui.block.removeView(ui.playBtn);
            }
            // Open/play controls go where Download was.
            android.widget.LinearLayout holder =
                new android.widget.LinearLayout(ui.act);
            holder.setOrientation(
                android.widget.LinearLayout.VERTICAL);
            addOpenControls(ui.act, ui.screen, holder,
                ui.message, ui.path);
            java.util.List<View> views =
                new java.util.ArrayList<View>();
            for (int i = 0; i < holder.getChildCount(); i++) {
                views.add(holder.getChildAt(i));
            }
            holder.removeAllViews();
            for (int i = 0; i < views.size(); i++) {
                ui.block.addView(views.get(i),
                    Math.max(0, at) + i,
                    Ui.matchWrapParams(ui.act, 4));
            }
            if (focusWasHere && !views.isEmpty()) {
                Ui.focusForAccessibility(views.get(0), 300);
            }
        }
        if (ui.userInitiated) {
            ui.screen.announce("Downloaded. "
                + "The open button is here.");
        }
    }

    private static void failDownloadUi(DownloadUi ui,
            String message) {
        if (ui.finished) return;
        ui.transferId = null;
        ui.progress.setVisible(false);
        ui.btn.setText("Download " + ui.typeWord + " again");
        ui.btn.setContentDescription(
            "Download " + ui.typeWord + " again");
        if (ui.userInitiated) ui.screen.err(message);
    }

    private static void cancelDownloadUi(DownloadUi ui) {
        if (ui.finished) return;
        ui.transferId = null;
        ui.progress.setVisible(false);
        ui.btn.setText("Download " + ui.typeWord);
        ui.btn.setContentDescription(
            "Download " + ui.typeWord);
        if (ui.userInitiated) {
            ui.screen.announce("Download cancelled.");
        }
    }

    // ---- upload controls on an optimistic item: Cancel
    // sending, then the progress item (focused-only speech,
    // no repeated percent, as for downloads). ----
    private static final class UploadUi {
        android.widget.LinearLayout block;
        TextView detailLine;
        String baseDetail;
        Button btn;
        Ui.ProgressLine progress;
        boolean finished;
    }

    private static final java.util.Map<String,
        java.util.List<UploadUi>> UPLOAD_UIS =
        new java.util.concurrent.ConcurrentHashMap<String,
            java.util.List<UploadUi>>();
    private static final java.util.Map<String, Runnable>
        UPLOAD_RETRIES =
        new java.util.concurrent.ConcurrentHashMap<String,
            Runnable>();

    private static UploadUi addUploadControls(
            final MainActivity act, final Ui.Screen screen,
            android.widget.LinearLayout block,
            final String transferId, TextView detailLine,
            String baseDetail) {
        final UploadUi ui = new UploadUi();
        ui.block = block;
        ui.detailLine = detailLine;
        ui.baseDetail = baseDetail;
        ui.btn = screen.buttonIn(block, "Cancel sending", 0,
            new Ui.Action() {
            public void run() {
                Runnable retry = UPLOAD_RETRIES.get(transferId);
                if (!isTransferActive(transferId)
                        && retry != null) {
                    retry.run();
                } else {
                    cancelTransfer(transferId);
                }
            }
        });
        ui.progress = new Ui.ProgressLine(act, "Uploading file");
        ui.progress.setPercent(Math.max(0,
            transferPercent(transferId)));
        block.addView(ui.progress.box,
            Ui.matchWrapParams(act, 4));
        java.util.List<UploadUi> list = UPLOAD_UIS.get(transferId);
        if (list == null) {
            list = java.util.Collections.synchronizedList(
                new java.util.ArrayList<UploadUi>());
            UPLOAD_UIS.put(transferId, list);
        }
        list.add(ui);
        return ui;
    }

    private static void updateUploadUis(String transferId,
            int percent, String detailSuffix,
            boolean removeControls, boolean sendAgain) {
        java.util.List<UploadUi> list = UPLOAD_UIS.get(transferId);
        if (list == null) return;
        java.util.List<UploadUi> copy;
        synchronized (list) {
            copy = new java.util.ArrayList<UploadUi>(list);
        }
        for (UploadUi ui : copy) {
            if (percent >= 0 && !ui.finished) {
                ui.progress.setPercent(percent);
            }
            if (detailSuffix != null && ui.detailLine != null
                    && ui.baseDetail != null) {
                String text = ui.baseDetail + detailSuffix;
                ui.detailLine.setText(text);
                ui.detailLine.setContentDescription(text);
            }
            if (sendAgain && !ui.finished) {
                ui.btn.setText("Send again");
                ui.btn.setContentDescription("Send again");
                ui.progress.setVisible(false);
            }
            if (removeControls && !ui.finished) {
                ui.finished = true;
                ui.block.removeView(ui.btn);
                ui.block.removeView(ui.progress.box);
            }
        }
        if (removeControls) {
            UPLOAD_UIS.remove(transferId);
            UPLOAD_RETRIES.remove(transferId);
        }
    }

    /**
     * Optimistic own-file item (owner order 2026-12-25):
     * detail first (type/name, size, duration), then local
     * Play/Open from the sender's own copy, then Cancel
     * sending, then the upload progress item. Screens may
     * instead render the optimistic message like a normal
     * message; addOpenButton then adds the same Cancel and
     * progress controls from its transferId.
     */
    /** Mark a rendered optimistic item as not sent: the
     *  line says so and progress/cancel controls go. */
    public static void markSendingError(View item,
            String message) {
        if (!(item instanceof android.widget.LinearLayout)) {
            return;
        }
        android.widget.LinearLayout box =
            (android.widget.LinearLayout) item;
        for (int i = box.getChildCount() - 1; i >= 0; i--) {
            View child = box.getChildAt(i);
            if (child instanceof android.widget.TextView
                    && !(child instanceof Button)) {
                android.widget.TextView line =
                    (android.widget.TextView) child;
                String text = String.valueOf(line.getText());
                text = text.replace(". Sending.", ".");
                line.setText(text + " Not sent. "
                    + (message == null ? "" : message));
                line.setContentDescription(line.getText());
            } else {
                box.removeView(child);
            }
        }
    }

    public static android.widget.LinearLayout addOptimisticItem(
            final MainActivity act, final Ui.Screen screen,
            final JSONObject optimisticMessage,
            final String transferId) {
        android.widget.LinearLayout block =
            new android.widget.LinearLayout(act);
        block.setOrientation(
            android.widget.LinearLayout.VERTICAL);
        JSONObject a = ApiClient.obj(optimisticMessage,
            "attachment");
        String caption = ApiClient.s(optimisticMessage, "body");
        String detail = "You: " + detailLabel(act,
            optimisticMessage, ApiClient.s(a, "localPath"))
            + (caption.trim().isEmpty() ? ""
                : ". " + caption.trim());
        TextView line = Ui.lineText(act, detail + ". Sending.");
        block.addView(line, Ui.matchWrapParams(act, 10));
        String localPath = ApiClient.s(a, "localPath");
        if (!localPath.isEmpty()
                && hasOpenButton(optimisticMessage)) {
            addOpenControls(act, screen, block,
                optimisticMessage, localPath);
        }
        addUploadControls(act, screen, block, transferId,
            line, detail);
        return block;
    }

    public static boolean addOpenButton(final MainActivity act,
            final Ui.Screen screen,
            final android.widget.LinearLayout block,
            final JSONObject message, final String path) {
        if (!hasOpenButton(message)) return false;
        JSONObject a = ApiClient.obj(message, "attachment");
        final String name = ApiClient.s(a, "name");
        final String mime = ApiClient.s(a, "mime");
        final long size = a.optLong("sizeBytes", 0);
        final ShareOpen.Kind actual = actualKind(message);
        // Separate file detail (size + audio/video duration)
        // before Download/Play, when the message line itself
        // does not already carry the duration.
        if ((actual == ShareOpen.Kind.AUDIO
                || actual == ShareOpen.Kind.VIDEO)
                && messageDurationMs(message) > 0
                && !label(message).contains("duration")) {
            TextView detail = Ui.lineText(act,
                detailLabel(act, message, path));
            block.addView(detail, Ui.matchWrapParams(act, 4));
        }
        // Sender's own optimistic item rendered like a normal
        // message: local Play/Open plus Cancel and progress.
        String transferId = ApiClient.s(message, "transferId");
        if (!transferId.isEmpty()
                && isTransferActive(transferId)) {
            addOpenControls(act, screen, block, message, path);
            addUploadControls(act, screen, block, transferId,
                null, null);
            return true;
        }
        if (cachedFile(act, path, name) != null) {
            addOpenControls(act, screen, block, message, path);
            return true;
        }
        // Admin reports and Message Admin team files always
        // auto-download, no setting (owner order 2026-12-24).
        boolean auto = path.contains("/admin/reports/")
            || path.contains("/admin/chat/threads/")
            || path.contains("/chat/admin-thread/")
            || autoDownloadOn(act, actual, path);
        if (auto) {
            maybeAutoDownload(act, path, name, size);
            addOpenControls(act, screen, block, message, path);
            // Cancel + progress after Play/Open while the
            // auto download runs.
            addDownloadControls(act, screen, block, message,
                path, true, null);
            return true;
        }
        // Auto download Off: detail, then Download (video
        // also has Play, which streams while downloading).
        Button playBtn = null;
        final DownloadUi[] downloadUi = new DownloadUi[1];
        if (actual == ShareOpen.Kind.VIDEO) {
            playBtn = screen.buttonIn(block, "Play video", 0,
                new Ui.Action() {
                public void run() {
                    if (downloadUi[0] != null
                            && !downloadUi[0].finished
                            && (downloadUi[0].transferId == null
                                || !isTransferActive(
                                    downloadUi[0].transferId))) {
                        downloadUi[0].userInitiated = false;
                        startDownloadUi(downloadUi[0], false);
                    }
                    streamVideo(act, screen, path, name, mime);
                }
            });
        }
        downloadUi[0] = addDownloadControls(act, screen, block,
            message, path, false, playBtn);
        return true;
    }


    private static void addOpenControls(
            final MainActivity act, final Ui.Screen screen,
            android.widget.LinearLayout block,
            JSONObject message, final String path) {
        JSONObject a = ApiClient.obj(message, "attachment");
        final String name = ApiClient.s(a, "name");
        final String mime = ApiClient.s(a, "mime");
        ShareOpen.Kind actual = actualKind(message);
        if (actual == ShareOpen.Kind.AUDIO) {
            addAudioButtons(act, screen, block, path, name,
                mime);
            return;
        }
        String label =
            actual == ShareOpen.Kind.IMAGE ? "Open image"
            : actual == ShareOpen.Kind.VIDEO ? "Play video"
            : actual == ShareOpen.Kind.PACKAGE
                ? "Open in Package Installer"
            : actual == ShareOpen.Kind.ARCHIVE
                ? "Unzip archive"
            : actual == ShareOpen.Kind.TEXT
                ? "Open text file, choose BCW tool"
            : actual == ShareOpen.Kind.DOCUMENT
                ? "Open document, choose BCW tool"
            : "Download file";
        screen.buttonIn(block, label, 0, new Ui.Action() {
            public void run() {
                downloadAndOpen(act, screen, path, name, mime);
            }
        });
    }

    // ---- attached audio: plays in place like a voice
    // message (pause resumes, hold Play for the slider),
    // with Open in Player after the slider (owner order
    // 2026-12-22 night). One inline player at a time;
    // starting a voice message stops this and the other
    // way round.
    private static android.media.MediaPlayer inlinePlayer;
    private static Button inlineButton;
    private static TextView inlineProgress;
    private static SeekBar inlineSeek;
    private static String inlinePath;
    private static boolean inlinePaused;
    private static long inlineDurationMs;
    private static final java.util.Map<String, Long>
        inlinePositions = new java.util.HashMap<String, Long>();
    private static final java.util.Map<String, Long>
        inlineDurations = new java.util.HashMap<String, Long>();
    private static final Handler inlineHandler =
        new Handler(Looper.getMainLooper());
    private static Runnable inlineTick;

    public static void stopInlineAudio() {
        stopInlineAudio(false);
    }

    private static void stopInlineAudio(boolean finished) {
        if (inlineTick != null) {
            inlineHandler.removeCallbacks(inlineTick);
            inlineTick = null;
        }
        if (inlinePlayer != null) {
            if (inlinePath != null) {
                if (finished) {
                    inlinePositions.remove(inlinePath);
                } else {
                    try {
                        inlinePositions.put(inlinePath,
                            (long) inlinePlayer
                                .getCurrentPosition());
                    } catch (Exception ignored) {}
                }
            }
            try { inlinePlayer.stop(); }
            catch (Exception ignored) {}
            try { inlinePlayer.release(); }
            catch (Exception ignored) {}
            inlinePlayer = null;
        }
        if (inlineButton != null) {
            inlineButton.setText("Play audio");
            inlineButton.setContentDescription(
                "Play audio. Hold for position slider and "
                + "Open in Player.");
        }
        if (inlineProgress != null && finished
                && inlineDurationMs > 0) {
            setInlineProgress(inlineProgress,
                inlineDurationMs, inlineDurationMs);
        }
        inlineButton = null;
        inlineProgress = null;
        inlineSeek = null;
        inlinePath = null;
        inlinePaused = false;
        inlineDurationMs = 0;
    }

    private static void setInlineProgress(TextView view,
            long elapsedMs, long totalMs) {
        String text = totalMs > 0
            ? VoiceNote.clockText(elapsedMs) + " / "
                + VoiceNote.clockText(totalMs) + ", "
                + Math.round(elapsedMs * 100.0 / totalMs)
                + " percent"
            : "Audio position "
                + VoiceNote.clockText(elapsedMs);
        if (text.equals(view.getText().toString())) return;
        view.setText(text);
        view.setContentDescription(text);
    }

    private static File inlineCacheFile(MainActivity act,
            String path, String name) {
        File cached = cachedFile(act, path, name);
        return cached != null ? cached
            : cacheTarget(act, path, name);
    }

    private static long probeDuration(File file) {
        android.media.MediaMetadataRetriever r =
            new android.media.MediaMetadataRetriever();
        try {
            r.setDataSource(file.getAbsolutePath());
            String d = r.extractMetadata(
                android.media.MediaMetadataRetriever
                    .METADATA_KEY_DURATION);
            return d == null ? 0 : Long.parseLong(d);
        } catch (Exception e) {
            return 0;
        } finally {
            try { r.release(); } catch (Exception ignored) {}
        }
    }

    private static void addAudioButtons(
            final MainActivity act, final Ui.Screen screen,
            android.widget.LinearLayout block,
            final String path, final String name,
            final String mime) {
        final Button[] playBtn = new Button[1];
        final TextView progress = Ui.lineText(act, "");
        long savedPos = inlinePositions.containsKey(path)
            ? inlinePositions.get(path) : 0;
        long knownDur = inlineDurations.containsKey(path)
            ? inlineDurations.get(path) : 0;
        if (knownDur <= 0) {
            Long remembered = KNOWN_DURATIONS.get(path);
            if (remembered != null) {
                knownDur = remembered.longValue();
                inlineDurations.put(path, knownDur);
            }
        }
        // Duration probing happens off the UI thread below,
        // after the progress line exists (crash/jank audit).
        final long durationMs = knownDur;
        setInlineProgress(progress, savedPos, durationMs);
        if (durationMs <= 0) {
            final File cachedForProbe =
                inlineCacheFile(act, path, name);
            if (cachedForProbe.exists()
                    && cachedForProbe.length() > 0) {
                new Thread(new Runnable() {
                    public void run() {
                        final long d =
                            probeDuration(cachedForProbe);
                        if (d <= 0) return;
                        rememberDuration(path, name,
                            cachedForProbe.length(), d);
                        act.runOnUiThread(new Runnable() {
                            public void run() {
                                inlineDurations.put(path, d);
                                if (inlinePlayer == null
                                        || !path.equals(
                                            inlinePath)) {
                                    long pos = inlinePositions
                                        .containsKey(path)
                                        ? inlinePositions.get(path)
                                        : 0;
                                    setInlineProgress(progress,
                                        pos, d);
                                }
                            }
                        });
                    }
                }, "bcw-duration-probe").start();
            }
        }
        final SeekBar seek = new SeekBar(act);
        seek.setMax(1000);
        seek.setProgress(durationMs > 0
            ? (int) (savedPos * 1000 / durationMs) : 0);
        seek.setContentDescription(
            "Audio position slider. Swipe up or down to "
            + "move forward or back. Swipe next for "
            + "Open in Player.");
        seek.setVisibility(View.GONE);
        seek.setOnSeekBarChangeListener(
            new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar bar,
                    int value, boolean fromUser) {
                if (!fromUser) return;
                long total = inlineDurationMs > 0
                        && path.equals(inlinePath)
                    ? inlineDurationMs : durationMs;
                if (total <= 0) return;
                long target = total * value / 1000;
                inlinePositions.put(path, target);
                setInlineProgress(progress, target, total);
                if (inlinePlayer != null
                        && path.equals(inlinePath)) {
                    try { inlinePlayer.seekTo((int) target); }
                    catch (Exception ignored) {}
                }
            }
            public void onStartTrackingTouch(SeekBar bar) {}
            public void onStopTrackingTouch(SeekBar bar) {
                screen.announce(progress.getText().toString());
            }
        });
        final Button[] openBtn = new Button[1];
        final Runnable showSeek = new Runnable() {
            public void run() {
                seek.setVisibility(View.VISIBLE);
                if (openBtn[0] != null) {
                    openBtn[0].setVisibility(View.VISIBLE);
                }
                long total = inlineDurationMs > 0
                        && path.equals(inlinePath)
                    ? inlineDurationMs : durationMs;
                long pos = inlinePositions.containsKey(path)
                    ? inlinePositions.get(path) : 0;
                if (inlinePlayer != null
                        && path.equals(inlinePath)) {
                    try {
                        pos = inlinePlayer.getCurrentPosition();
                    } catch (Exception ignored) {}
                }
                if (total > 0) {
                    seek.setProgress(
                        (int) (pos * 1000 / total));
                    setInlineProgress(progress, pos, total);
                }
                screen.announce("Audio slider. "
                    + progress.getText().toString()
                    + ". Swipe next for Open in Player.");
                Ui.focusForAccessibility(seek, 300);
            }
        };
        playBtn[0] = screen.buttonIn(block, "Play audio", 0,
                new Ui.Action() {
            public void run() {
                if (inlineButton == playBtn[0]
                        && inlinePlayer != null
                        && !inlinePaused) {
                    try {
                        inlinePlayer.pause();
                        inlinePositions.put(path, (long)
                            inlinePlayer.getCurrentPosition());
                    } catch (Exception ignored) {}
                    inlinePaused = true;
                    if (inlineTick != null) {
                        inlineHandler
                            .removeCallbacks(inlineTick);
                        inlineTick = null;
                    }
                    playBtn[0].setText("Play audio");
                    playBtn[0].setContentDescription(
                        "Play audio. Hold for position "
                        + "slider and Open in Player.");
                    return;
                }
                if (inlineButton == playBtn[0]
                        && inlinePlayer != null
                        && inlinePaused) {
                    try { inlinePlayer.start(); }
                    catch (Exception ignored) {}
                    inlinePaused = false;
                    playBtn[0].setText("Pause audio");
                    playBtn[0].setContentDescription(
                        "Pause audio");
                    startInlineTick(inlinePlayer, progress,
                        seek, inlineDurationMs);
                    
                    return;
                }
                VoiceNote.stopPlaying();
                stopInlineAudio();
                File cached = inlineCacheFile(act, path, name);
                if (cached.exists() && cached.length() > 0) {
                    startInline(act, screen, playBtn[0],
                        progress, seek, path, cached);
                    return;
                }
                playBtn[0].setText("Loading");
                playBtn[0].setContentDescription(
                    "Loading audio");
                screen.announce("Downloading audio. Swipe "
                    + "next for progress.");
                downloadFailedAt.remove(path);
                downloadToCache(act, path, name, 0,
                    new CacheCallback() {
                    public void onProgress(int percent) {
                        if (percent < 0) return;
                        // Read on focus only; never announced
                        // continuously from here.
                        String text = "Downloading audio, "
                            + percent + " percent";
                        progress.setText(text);
                        progress.setContentDescription(text);
                    }
                    public void onOk(File file) {
                        startInline(act, screen, playBtn[0],
                            progress, seek, path, file);
                    }
                    public void onError(String message) {
                        playBtn[0].setText("Play audio");
                        playBtn[0].setContentDescription(
                            "Play audio. Hold for position "
                            + "slider and Open in Player.");
                        screen.err(message);
                    }
                    public void onCancelled() {
                        playBtn[0].setText("Play audio");
                        playBtn[0].setContentDescription(
                            "Play audio. Hold for position "
                            + "slider and Open in Player.");
                        screen.announce(
                            "Audio download cancelled.");
                    }
                });
            }
        });
        playBtn[0].setContentDescription(
            "Play audio. Hold for position slider and "
            + "Open in Player.");
        View.OnLongClickListener hold =
            new View.OnLongClickListener() {
            public boolean onLongClick(View v) {
                showSeek.run();
                return true;
            }
        };
        playBtn[0].setOnLongClickListener(hold);
        progress.setOnLongClickListener(hold);
        block.addView(progress, Ui.matchWrapParams(act, 4));
        block.addView(seek, Ui.matchWrapParams(act, 4));
        // Next swipe after the slider (owner order): opens
        // this audio in BCW Player, like a video.
        openBtn[0] = screen.buttonIn(block,
            ApiClient.isAdmin() ? "Open in small player"
                : "Open in Player",
            0, new Ui.Action() {
            public void run() {
                stopInlineAudio();
                downloadAndOpen(act, screen, path, name,
                    mime);
            }
        });
        openBtn[0].setVisibility(View.GONE);
    }

    private static void startInlineTick(
            final android.media.MediaPlayer player,
            final TextView progress, final SeekBar seek,
            final long totalMs) {
        if (inlineTick != null) {
            inlineHandler.removeCallbacks(inlineTick);
        }
        inlineTick = new Runnable() {
            public void run() {
                if (inlinePlayer != player || inlinePaused) {
                    return;
                }
                try {
                    long pos = player.getCurrentPosition();
                    setInlineProgress(progress, pos, totalMs);
                    if (seek != null
                            && seek.getVisibility()
                                == View.VISIBLE
                            && totalMs > 0) {
                        seek.setProgress(
                            (int) (pos * 1000 / totalMs));
                    }
                } catch (Exception ignored) {}
                inlineHandler.postDelayed(this, 250);
            }
        };
        inlineHandler.postDelayed(inlineTick, 250);
    }

    private static void startInline(final MainActivity act,
            final Ui.Screen screen, final Button playBtn,
            final TextView progress, final SeekBar seek,
            final String path, File file) {
        try {
            final android.media.MediaPlayer player =
                new android.media.MediaPlayer();
            player.setDataSource(file.getAbsolutePath());
            player.setOnCompletionListener(
                new android.media.MediaPlayer
                        .OnCompletionListener() {
                    public void onCompletion(
                            android.media.MediaPlayer mp) {
                        if (inlinePlayer == player) {
                            stopInlineAudio(true);
                        }
                        screen.announce("Audio finished.");
                    }
                });
            player.prepare();
            long total = player.getDuration();
            if (total > 0) inlineDurations.put(path, total);
            long resumeAt = inlinePositions.containsKey(path)
                ? inlinePositions.get(path) : 0;
            if (resumeAt > 0 && total > 0
                    && resumeAt < total) {
                try { player.seekTo((int) resumeAt); }
                catch (Exception ignored) { resumeAt = 0; }
            } else {
                resumeAt = 0;
            }
            player.start();
            inlinePlayer = player;
            inlineButton = playBtn;
            inlineProgress = progress;
            inlineSeek = seek;
            inlinePath = path;
            inlinePaused = false;
            inlineDurationMs = total;
            playBtn.setText("Pause audio");
            playBtn.setContentDescription("Pause audio");
            setInlineProgress(progress, resumeAt, total);
            
            startInlineTick(player, progress, seek, total);
        } catch (Exception e) {
            stopInlineAudio();
            playBtn.setText("Play audio");
            screen.err("Audio could not play here. Hold "
                + "Play audio and choose Open in Player.");
        }
    }

    public static boolean hasAttachment(JSONObject message) {
        return !ApiClient.s(
            ApiClient.obj(message, "attachment"), "kind").isEmpty();
    }

    /**
     * The Attach button. sendPath is this chat's attach endpoint;
     * caption comes from the edit box. Options are the same in
     * every chat: Gallery, Audio, Document, Contact.
     */
    public static Button button(final MainActivity act,
            final Ui.Screen screen, final String sendPath,
            final String featureKey,
            final CaptionSource caption,
            final SentListener sent) {
        Button btn = Ui.barButton(act, "Attach", new Ui.Action() {
            public void run() {
                if (!allowed(act, featureKey)) {
                    screen.info("Sending files here is coming "
                        + "soon. It is not open yet. "
                        + "\u0641\u0627\u0626\u0644\u06cc\u06ba "
                        + "\u0628\u06be\u06cc\u062c\u0646\u06d2 "
                        + "\u06a9\u06cc \u0633\u06c1\u0648\u0644\u062a "
                        + "\u062c\u0644\u062f \u0622 \u0631\u06c1\u06cc "
                        + "\u06c1\u06d2\u060c \u0627\u0628\u06be\u06cc "
                        + "\u06a9\u06be\u0644\u06cc \u0646\u06c1\u06cc\u06ba "
                        + "\u06c1\u06d2\u06d4");
                    return;
                }
                String[] labels = {
                    "Gallery, photos and videos", "Audio",
                    "Document, any file", "Contact",
                };
                Ui.Action[] actions = {
                    pickAction(act, screen, sendPath, caption, sent,
                        "gallery",
                        new String[]{"image/*", "video/*"}),
                    pickAction(act, screen, sendPath, caption, sent,
                        "audio", new String[]{"audio/*"}),
                    // Document = ANY file type, sent as a
                    // document/file (owner order 2026-12-22):
                    // no MIME whitelist in the picker.
                    pickAction(act, screen, sendPath, caption, sent,
                        "document", new String[]{"*/*"}),
                    new Ui.Action() {
                        public void run() {
                            pickContact(act, screen, sendPath,
                                caption, sent);
                        }
                    },
                };
                ChatOptions.show(act, "Attach", labels, actions);
            }
        });
        btn.setContentDescription("Attach. To add a caption, "
            + "write it in the message box first, then tap "
            + "Attach and choose the file. The caption is "
            + "shown with the file.");
        return btn;
    }

    private static Ui.Action pickAction(final MainActivity act,
            final Ui.Screen screen, final String sendPath,
            final CaptionSource caption, final SentListener sent,
            final String attachKind, final String[] mimeTypes) {
        return new Ui.Action() {
            public void run() {
                act.pickFile(mimeTypes,
                    new MainActivity.UriCallback() {
                        public void run(Uri uri) {
                            if (uri != null) {
                                upload(act, screen, sendPath,
                                    caption, sent, attachKind, uri);
                            }
                        }
                    });
            }
        };
    }

    private static void upload(final MainActivity act,
            final Ui.Screen screen, final String sendPath,
            final CaptionSource caption, final SentListener sent,
            final String attachKind, final Uri uri) {
        // Proven bug (2026-12-22): the caption was read inside
        // the background upload thread, touching the compose
        // EditText off the UI thread ("Only the original thread
        // that created a view hierarchy can touch its views"),
        // so Gallery/Audio/Document failed in every chat. Read
        // and clear the caption HERE, on the UI thread, before
        // any background work starts.
        if (Looper.myLooper() != Looper.getMainLooper()) {
            new Handler(Looper.getMainLooper()).post(new Runnable() {
                public void run() {
                    upload(act, screen, sendPath, caption, sent,
                        attachKind, uri);
                }
            });
            return;
        }
        final String capText = caption == null ? ""
            : caption.caption();
        // Reserve the queue place now, so sends keep their
        // order even while this file is copied/probed, and the
        // compose controls are free at once for the next
        // message (owner order 2026-12-25).
        final JSONObject meta = new JSONObject();
        try {
            meta.put("type", "attachment");
            meta.put("attachKind", attachKind);
            meta.put("caption",
                capText == null ? "" : capText.trim());
        } catch (Exception ignored) {}
        final View[] optimisticView = new View[1];
        final JSONObject[] optimisticMsg = new JSONObject[1];
        final String[] transferId = new String[1];
        TransferListener listener = new TransferListener() {
            public void onProgress(int percent) {
                if (transferId[0] != null) {
                    updateUploadUis(transferId[0], percent,
                        null, false, false);
                }
            }
            public void onOk(JSONObject data) {
                JSONObject message = ApiClient.obj(data,
                    "message");
                // Sender's own copy stays playable from this
                // phone under the server path too: never
                // download it back.
                if (optimisticMsg[0] != null) {
                    JSONObject a = ApiClient.obj(
                        optimisticMsg[0], "attachment");
                    String localPath = ApiClient.s(a,
                        "localPath");
                    String serverPath = deriveAttachmentPath(
                        sendPath, ApiClient.s(message, "id"));
                    File local = LOCAL_FILES.get(localPath);
                    if (serverPath != null && local != null) {
                        LOCAL_FILES.put(serverPath, local);
                        rememberDuration(serverPath,
                            ApiClient.s(a, "name"),
                            a.optLong("sizeBytes", 0),
                            a.optLong("durationMs", 0));
                    }
                }
                if (transferId[0] != null) {
                    updateUploadUis(transferId[0], 100, null,
                        true, false);
                }
                if (optimisticView[0] != null) {
                    screen.remove(optimisticView[0]);
                    optimisticView[0] = null;
                }
                // No persistent Sent line above the edit box
                // (owner order 2026-12-22); announce only.
                // Sound unchanged.
                SentSound.playSentThenAnnounce(act, screen,
                    "File sent.");
                if (sent != null) {
                    sent.onSentItem(message, transferId[0]);
                }
            }
            public void onPending() {
                if (transferId[0] != null) {
                    updateUploadUis(transferId[0], -1,
                        " Waiting to send. It will send by "
                            + "itself when internet returns.",
                        false, false);
                }
                screen.announce("No internet. Your file is "
                    + "saved and will send by itself when "
                    + "internet returns.");
                if (sent != null && optimisticMsg[0] != null) {
                    sent.onSendPending(optimisticMsg[0],
                        transferId[0]);
                }
            }
            public void onCancelled() {
                if (transferId[0] != null) {
                    updateUploadUis(transferId[0], -1, null,
                        true, false);
                }
                if (optimisticView[0] != null) {
                    screen.remove(optimisticView[0]);
                    optimisticView[0] = null;
                }
                screen.announce("File sending cancelled.");
                if (sent != null && optimisticMsg[0] != null) {
                    sent.onSendCancelled(optimisticMsg[0],
                        transferId[0]);
                }
            }
            public void onError(ApiClient.ApiException e) {
                if (transferId[0] != null) {
                    updateUploadUis(transferId[0], -1,
                        " Not sent.", false, true);
                }
                screen.err("File not sent. " + e.getMessage());
                if (sent != null) {
                    sent.onSendFailed(e.getMessage());
                }
            }
        };
        transferId[0] = reserveUpload(act, meta, listener);
        screen.announce("Sending file.");
        new Thread(new Runnable() {
            public void run() {
                try {
                    if (!isTransferActive(transferId[0])) return;
                    String name = displayName(act, uri);
                    String mime = "";
                    try {
                        mime = act.getContentResolver()
                            .getType(uri);
                    } catch (Exception ignored) {}
                    if (mime == null) mime = "";
                    String localPath = "/local-attach/"
                        + transferId[0];
                    File localFile = cacheTarget(act, localPath,
                        name);
                    long size = copyCapped(act, uri, localFile);
                    LOCAL_FILES.put(localPath, localFile);
                    ShareOpen.Kind actual = ShareOpen.kindOf(
                        name, mime);
                    long durationMs = 0;
                    if (actual == ShareOpen.Kind.AUDIO
                            || actual == ShareOpen.Kind.VIDEO) {
                        durationMs = probeDuration(localFile);
                        rememberDuration(localPath, name, size,
                            durationMs);
                    }
                    String kind = "gallery".equals(attachKind)
                            ? (actual == ShareOpen.Kind.VIDEO
                                ? "video" : "image")
                        : "audio".equals(attachKind) ? "audio"
                        : "document";
                    JSONObject optimistic = new JSONObject();
                    JSONObject a = new JSONObject();
                    a.put("kind", kind);
                    a.put("name", name);
                    a.put("mime", mime);
                    a.put("sizeBytes", size);
                    if (durationMs > 0) {
                        a.put("durationMs", durationMs);
                    }
                    a.put("localPath", localPath);
                    optimistic.put("id", "local-"
                        + transferId[0]);
                    optimistic.put("transferId", transferId[0]);
                    optimistic.put("mine", true);
                    optimistic.put("body",
                        capText == null ? "" : capText.trim());
                    optimistic.put("attachment", a);
                    optimisticMsg[0] = optimistic;
                    meta.put("name", name);
                    meta.put("kind", kind);
                    meta.put("mime", mime);
                    meta.put("sizeBytes", size);
                    meta.put("durationMs", durationMs);
                    meta.put("localPath", localPath);
                    meta.put("optimistic", optimistic);
                    Map<String, String> headers =
                        new HashMap<String, String>();
                    headers.put("X-BCW-File-Name",
                        URLEncoder.encode(name, "UTF-8")
                            .replace("+", "%20"));
                    // Which Attach option was used, so Document
                    // stays a document/file even for a video,
                    // audio or APK file, while Gallery/Audio
                    // keep their own presentation.
                    headers.put("X-BCW-Attach-Kind", attachKind);
                    if ("document".equals(attachKind)) {
                        headers.put("X-BCW-As-Document", "1");
                    }
                    if (durationMs > 0) {
                        // Server integration: store and return
                        // attachment.durationMs so receivers
                        // hear the duration before downloading.
                        headers.put("X-BCW-Media-Duration-Ms",
                            String.valueOf(durationMs));
                    }
                    if (capText != null
                            && !capText.trim().isEmpty()) {
                        headers.put("X-BCW-Caption",
                            URLEncoder.encode(capText.trim(),
                                "UTF-8").replace("+", "%20"));
                    }
                    final File uploadFile = localFile;
                    final Map<String, String> uploadHeaders =
                        headers;
                    final Runnable[] retrySelf = new Runnable[1];
                    retrySelf[0] = new Runnable() {
                        public void run() {
                            // Send again after a refusal: same
                            // local item, new queue place.
                            updateUploadUis(transferId[0], 0,
                                " Sending.", false, false);
                            String retryId = enqueueUpload(act,
                                sendPath, uploadFile,
                                "application/octet-stream",
                                uploadHeaders, meta,
                                new TransferListener() {
                                public void onProgress(
                                        int percent) {
                                    updateUploadUis(
                                        transferId[0], percent,
                                        null, false, false);
                                }
                                public void onOk(
                                        JSONObject data) {
                                    updateUploadUis(
                                        transferId[0], 100,
                                        null, true, false);
                                    if (optimisticView[0]
                                            != null) {
                                        screen.remove(
                                            optimisticView[0]);
                                        optimisticView[0] = null;
                                    }
                                    SentSound
                                        .playSentThenAnnounce(
                                            act, screen,
                                            "File sent.");
                                    if (sent != null) {
                                        sent.onSentItem(
                                            ApiClient.obj(data,
                                                "message"),
                                            transferId[0]);
                                    }
                                }
                                public void onPending() {
                                    updateUploadUis(
                                        transferId[0], -1,
                                        " Waiting to send. It "
                                            + "will send by "
                                            + "itself when "
                                            + "internet returns.",
                                        false, false);
                                    screen.announce(
                                        "No internet. Your "
                                            + "file is saved "
                                            + "and will send by "
                                            + "itself when "
                                            + "internet "
                                            + "returns.");
                                }
                                public void onCancelled() {
                                    updateUploadUis(
                                        transferId[0], -1,
                                        null, true, false);
                                    if (optimisticView[0]
                                            != null) {
                                        screen.remove(
                                            optimisticView[0]);
                                        optimisticView[0] = null;
                                    }
                                    screen.announce(
                                        "File sending "
                                            + "cancelled.");
                                }
                                public void onError(
                                        ApiClient.ApiException
                                            e) {
                                    UPLOAD_RETRIES.put(
                                        transferId[0],
                                        retrySelf[0]);
                                    updateUploadUis(
                                        transferId[0], -1,
                                        " Not sent.", false,
                                        true);
                                    screen.err("File not "
                                        + "sent. "
                                        + e.getMessage());
                                }
                            });
                            // Cancel now targets the retry.
                            UPLOAD_RETRIES.put(transferId[0],
                                new Runnable() {
                                public void run() {
                                    cancelTransfer(retryId);
                                }
                            });
                        }
                    };
                    UPLOAD_RETRIES.put(transferId[0],
                        retrySelf[0]);
                    // Optimistic item first, playable locally
                    // at once; upload starts behind it.
                    act.runOnUiThread(new Runnable() {
                        public void run() {
                            if (act.isFinishing()) return;
                            if ("cancelled".equals(
                                    transferState(transferId[0]))) {
                                return;
                            }
                            boolean handled = sent != null
                                && sent.onSending(
                                    optimisticMsg[0],
                                    transferId[0]);
                            if (!handled) {
                                android.widget.LinearLayout
                                    item = addOptimisticItem(act,
                                        screen, optimisticMsg[0],
                                        transferId[0]);
                                optimisticView[0] = item;
                                insertOptimistic(screen, item);
                            }
                        }
                    });
                    startReservedUpload(transferId[0], sendPath,
                        localFile, "application/octet-stream",
                        headers);
                } catch (final Exception e) {
                    failReservedUpload(transferId[0],
                        e.getMessage() == null
                            ? "The file could not be read."
                            : e.getMessage());
                }
            }
        }, "bcw-attach-prepare").start();
    }

    /** Insert an optimistic item at the end of the message
     *  list (before a trailing Back button when present). */
    private static void insertOptimistic(Ui.Screen screen,
            View item) {
        int at = screen.root.getChildCount();
        if (at > 0) {
            View last = screen.root.getChildAt(at - 1);
            if (last instanceof Button
                    && "Back".equals(((Button) last)
                        .getText().toString())) {
                at--;
            }
        }
        screen.insertAt(at, item);
    }

    /** Send already-chosen files (Share sheet / File Manager)
     *  to a chat as documents, keeping phone file names.
     *  Queue places are reserved in list order. */
    public static void sendFiles(final MainActivity act,
            final Ui.Screen screen, final String sendPath,
            final java.util.List<Uri> uris) {
        if (uris == null || uris.isEmpty()) return;
        for (Uri uri : uris) {
            upload(act, screen, sendPath, null, null,
                "document", uri);
        }
    }

    /** Stream a chosen file into the local cache copy,
     *  capped; returns its size. Never loads it into memory. */
    private static long copyCapped(MainActivity act, Uri uri,
            File dest) throws Exception {
        InputStream in = act.getContentResolver()
            .openInputStream(uri);
        if (in == null) {
            throw new Exception("The chosen file could not be "
                + "opened. Please choose it again.");
        }
        try {
            OutputStream out = new FileOutputStream(dest);
            try {
                byte[] buf = new byte[65536];
                long total = 0;
                int n;
                while ((n = in.read(buf)) > 0) {
                    total += n;
                    if (total > MAX_READ_BYTES) {
                        throw new Exception("This file is too "
                            + "large to send here. Members can "
                            + "send files up to 10 MB.");
                    }
                    out.write(buf, 0, n);
                }
                return total;
            } finally {
                out.close();
            }
        } finally {
            in.close();
        }
    }

    static String displayName(MainActivity act, Uri uri) {
        try {
            Cursor cursor = act.getContentResolver()
                .query(uri, null, null, null, null);
            if (cursor != null) {
                try {
                    int idx = cursor.getColumnIndex(
                        OpenableColumns.DISPLAY_NAME);
                    if (idx >= 0 && cursor.moveToFirst()) {
                        String name = cursor.getString(idx);
                        if (name != null && !name.isEmpty()) {
                            return name;
                        }
                    }
                } finally {
                    cursor.close();
                }
            }
        } catch (Exception ignored) {}
        String last = uri.getLastPathSegment();
        return last == null || last.isEmpty() ? "file" : last;
    }

    /** Android's own picker: only the chosen contact is read. */
    private static void pickContact(final MainActivity act,
            final Ui.Screen screen, final String sendPath,
            final CaptionSource caption,
            final SentListener sent) {
        act.pickContact(new MainActivity.UriCallback() {
            public void run(Uri uri) {
                if (uri == null) return;
                String name = "";
                String phone = "";
                try {
                    Cursor cursor = act.getContentResolver().query(
                        uri, null, null, null, null);
                    if (cursor != null) {
                        try {
                            if (cursor.moveToFirst()) {
                                int ni = cursor.getColumnIndex(
                                    android.provider.ContactsContract
                                        .CommonDataKinds.Phone
                                        .DISPLAY_NAME);
                                int pi = cursor.getColumnIndex(
                                    android.provider.ContactsContract
                                        .CommonDataKinds.Phone.NUMBER);
                                if (ni >= 0) name = cursor.getString(ni);
                                if (pi >= 0) phone = cursor.getString(pi);
                            }
                        } finally {
                            cursor.close();
                        }
                    }
                } catch (Exception ignored) {}
                if (name == null) name = "";
                if (phone == null) phone = "";
                if (name.trim().isEmpty()
                        || phone.trim().isEmpty()) {
                    screen.err("That contact has no name or "
                        + "phone number. Please choose another "
                        + "contact.");
                    return;
                }
                screen.announce("Sending contact.");
                String cap = caption == null ? "" : caption.caption();
                final String contactName = name.trim();
                final String contactPhone = phone.trim();
                JSONObject optimistic = new JSONObject();
                JSONObject meta = new JSONObject();
                try {
                    JSONObject a = new JSONObject();
                    a.put("kind", "contact");
                    a.put("name", contactName);
                    a.put("phone", contactPhone);
                    optimistic.put("mine", true);
                    optimistic.put("body",
                        cap == null ? "" : cap.trim());
                    optimistic.put("attachment", a);
                    meta.put("type", "contact");
                    meta.put("optimistic", optimistic);
                } catch (Exception ignored) {}
                final View[] optimisticView = new View[1];
                final String[] transferId = new String[1];
                transferId[0] = enqueueJsonSend(act, sendPath,
                    ApiClient.body("contactName", contactName,
                        "contactPhone", contactPhone,
                        "caption", cap == null ? "" : cap.trim()),
                    meta, new TransferListener() {
                    public void onProgress(int percent) {
                        updateUploadUis(transferId[0], percent,
                            null, false, false);
                    }
                    public void onOk(JSONObject data) {
                        updateUploadUis(transferId[0], 100, null,
                            true, false);
                        if (optimisticView[0] != null) {
                            screen.remove(optimisticView[0]);
                            optimisticView[0] = null;
                        }
                        SentSound.playSentThenAnnounce(act,
                            screen, "Contact sent.");
                        if (sent != null) {
                            sent.onSentItem(ApiClient.obj(data,
                                "message"), transferId[0]);
                        }
                    }
                    public void onPending() {
                        updateUploadUis(transferId[0], -1,
                            " Waiting to send. It will send by "
                                + "itself when internet returns.",
                            false, false);
                        screen.announce("No internet. Your "
                            + "contact is saved and will send "
                            + "by itself when internet returns.");
                        if (sent != null) {
                            sent.onSendPending(optimistic,
                                transferId[0]);
                        }
                    }
                    public void onCancelled() {
                        updateUploadUis(transferId[0], -1, null,
                            true, false);
                        if (optimisticView[0] != null) {
                            screen.remove(optimisticView[0]);
                            optimisticView[0] = null;
                        }
                        screen.announce(
                            "Contact sending cancelled.");
                        if (sent != null) {
                            sent.onSendCancelled(optimistic,
                                transferId[0]);
                        }
                    }
                    public void onError(
                            ApiClient.ApiException e) {
                        updateUploadUis(transferId[0], -1,
                            " Not sent.", false, false);
                        screen.err("Contact not sent. "
                            + e.getMessage());
                        if (sent != null) {
                            sent.onSendFailed(e.getMessage());
                        }
                    }
                });
                try {
                    optimistic.put("id",
                        "local-" + transferId[0]);
                    optimistic.put("transferId", transferId[0]);
                } catch (Exception ignored) {}
                boolean handled = sent != null
                    && sent.onSending(optimistic, transferId[0]);
                if (!handled) {
                    android.widget.LinearLayout item =
                        new android.widget.LinearLayout(act);
                    item.setOrientation(
                        android.widget.LinearLayout.VERTICAL);
                    String detail = "You: Contact: "
                        + contactName + ", " + contactPhone;
                    TextView line = Ui.lineText(act,
                        detail + ". Sending.");
                    item.addView(line,
                        Ui.matchWrapParams(act, 10));
                    addUploadControls(act, screen, item,
                        transferId[0], line, detail);
                    optimisticView[0] = item;
                    insertOptimistic(screen, item);
                }
            }
        });
    }

    /** Options when a contact message is tapped. */
    public static void contactOptions(final MainActivity act,
            final Ui.Screen screen, JSONObject message) {
        JSONObject a = ApiClient.obj(message, "attachment");
        final String name = ApiClient.s(a, "name");
        final String phone = ApiClient.s(a, "phone");
        ChatOptions.show(act, "Contact: " + name,
            new String[]{
                "Call " + name, "Copy phone number",
                "Save contact",
            },
            new Ui.Action[]{
                new Ui.Action() {
                    public void run() {
                        try {
                            act.startActivity(new Intent(
                                Intent.ACTION_DIAL,
                                Uri.parse("tel:" + phone)));
                        } catch (Exception e) {
                            screen.err("No phone app found.");
                        }
                    }
                },
                new Ui.Action() {
                    public void run() {
                        ChatOptions.copy(act, screen, phone);
                    }
                },
                new Ui.Action() {
                    public void run() {
                        try {
                            Intent intent = new Intent(
                                Intent.ACTION_INSERT,
                                android.provider.ContactsContract
                                    .Contacts.CONTENT_URI);
                            intent.putExtra(
                                android.provider.ContactsContract
                                    .Intents.Insert.NAME, name);
                            intent.putExtra(
                                android.provider.ContactsContract
                                    .Intents.Insert.PHONE, phone);
                            act.startActivity(intent);
                        } catch (Exception e) {
                            screen.err("No contacts app found.");
                        }
                    }
                },
            });
    }

    // ---- video streaming (owner order 2026-12-25): Play
    // streams while the file downloads into the cache in the
    // background. The player cannot send BCW's sign-in header,
    // so a loopback-only proxy on this phone forwards the
    // player's requests with the header added. It listens on
    // 127.0.0.1 with an unguessable token in the path, one
    // thread blocked on accept (no polling, no wake lock),
    // and is replaced when another video streams.
    private static java.net.ServerSocket streamServer;
    private static String streamPath;
    private static String streamToken;

    public static void streamVideo(final MainActivity act,
            final Ui.Screen screen, final String path,
            final String fileName, final String mime) {
        File cached = cachedFile(act, path, fileName);
        if (cached != null) {
            MediaPlayer.open(act, Uri.fromFile(cached),
                fileName);
            return;
        }
        if (isLocalPath(path)) {
            screen.err("This video is still sending.");
            return;
        }
        // Background download into the cache at the same time;
        // its Cancel/progress controls are already on screen.
        downloadFailedAt.remove(path);
        downloadToCache(act, path, fileName, 0, null);
        try {
            Uri uri = startStreamProxy(act, path, fileName,
                mime);
            screen.announce("Playing video. It is also "
                + "downloading in the background.");
            MediaPlayer.open(act, uri, fileName);
        } catch (Exception e) {
            // Proxy could not start: download, then play.
            downloadNow(act, screen, path, fileName, mime);
        }
    }

    /** Stop the loopback stream proxy, if running. */
    public static void stopStream() {
        synchronized (Attachments.class) {
            if (streamServer != null) {
                try { streamServer.close(); }
                catch (Exception ignored) {}
                streamServer = null;
                streamPath = null;
                streamToken = null;
            }
        }
    }

    private static Uri startStreamProxy(
            final MainActivity act, final String path,
            final String fileName, final String mime)
            throws Exception {
        synchronized (Attachments.class) {
            if (streamServer != null
                    && path.equals(streamPath)
                    && !streamServer.isClosed()) {
                return streamUri(fileName);
            }
            stopStream();
            final java.net.ServerSocket server =
                new java.net.ServerSocket(0, 8,
                    java.net.InetAddress.getByName("127.0.0.1"));
            streamServer = server;
            streamPath = path;
            streamToken = java.util.UUID.randomUUID()
                .toString().replace("-", "");
            final String token = streamToken;
            new Thread(new Runnable() {
                public void run() {
                    while (!server.isClosed()) {
                        try {
                            final java.net.Socket client =
                                server.accept();
                            new Thread(new Runnable() {
                                public void run() {
                                    serveStream(act, path,
                                        fileName, mime, token,
                                        client);
                                }
                            }, "bcw-stream-client").start();
                        } catch (Exception e) {
                            return;
                        }
                    }
                }
            }, "bcw-stream-proxy").start();
            return streamUri(fileName);
        }
    }

    private static Uri streamUri(String fileName) {
        String ext = ShareOpen.extensionOf(fileName);
        return Uri.parse("http://127.0.0.1:"
            + streamServer.getLocalPort() + "/" + streamToken
            + "/video" + (ext.isEmpty() ? ".mp4" : "." + ext));
    }

    private static void serveStream(MainActivity act,
            String path, String fileName, String mime,
            String token, java.net.Socket client) {
        java.net.HttpURLConnection upstream = null;
        try {
            client.setSoTimeout(60000);
            InputStream in = client.getInputStream();
            String request = readHttpHeader(in);
            String[] lines = request.split("\r\n");
            if (lines.length == 0
                    || !lines[0].contains("/" + token + "/")) {
                writeHttpStatus(client, 403, "Forbidden");
                return;
            }
            boolean headRequest = lines[0].startsWith("HEAD ");
            String range = null;
            for (String line : lines) {
                if (line.toLowerCase(java.util.Locale.US)
                        .startsWith("range:")) {
                    range = line.substring(6).trim();
                }
            }
            upstream = (java.net.HttpURLConnection)
                new java.net.URL(ApiClient.BASE + path)
                    .openConnection();
            upstream.setConnectTimeout(10000);
            upstream.setReadTimeout(60000);
            upstream.setRequestProperty("X-BCW-Client",
                ApiClient.APP_KIND + "/"
                    + ApiClient.VERSION_NAME);
            String auth = ApiClient.token(act);
            if (auth != null && !auth.isEmpty()) {
                upstream.setRequestProperty("Authorization",
                    "Bearer " + auth);
            }
            if (range != null && !range.isEmpty()) {
                upstream.setRequestProperty("Range", range);
            }
            int status = upstream.getResponseCode();
            OutputStream out = client.getOutputStream();
            StringBuilder head = new StringBuilder();
            head.append("HTTP/1.1 ").append(status)
                .append(" OK\r\n");
            String type = upstream.getContentType();
            if (type == null || type.isEmpty()) {
                type = mime == null || mime.isEmpty()
                    ? "video/mp4" : mime;
            }
            head.append("Content-Type: ").append(type)
                .append("\r\n");
            long length = upstream.getContentLengthLong();
            if (length > 0) {
                head.append("Content-Length: ").append(length)
                    .append("\r\n");
            }
            String contentRange =
                upstream.getHeaderField("Content-Range");
            if (contentRange != null) {
                head.append("Content-Range: ")
                    .append(contentRange).append("\r\n");
            }
            head.append("Accept-Ranges: bytes\r\n");
            head.append("Connection: close\r\n\r\n");
            out.write(head.toString().getBytes("UTF-8"));
            if (status < 400 && !headRequest) {
                InputStream body = upstream.getInputStream();
                byte[] buf = new byte[32768];
                int n;
                while ((n = body.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
                body.close();
            }
            out.flush();
        } catch (Exception ignored) {
            // Player went away / seeked elsewhere: normal.
        } finally {
            if (upstream != null) {
                try { upstream.disconnect(); }
                catch (Exception ignored) {}
            }
            try { client.close(); } catch (Exception ignored) {}
        }
    }

    private static String readHttpHeader(InputStream in)
            throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int matched = 0;
        int b;
        while ((b = in.read()) >= 0 && out.size() < 16384) {
            out.write(b);
            if ((matched == 0 || matched == 2) && b == '\r') {
                matched++;
            } else if ((matched == 1 || matched == 3)
                    && b == '\n') {
                matched++;
                if (matched == 4) break;
            } else {
                matched = b == '\r' ? 1 : 0;
            }
        }
        return new String(out.toByteArray(), "UTF-8");
    }

    private static void writeHttpStatus(
            java.net.Socket client, int status, String text) {
        try {
            OutputStream out = client.getOutputStream();
            out.write(("HTTP/1.1 " + status + " " + text
                + "\r\nContent-Length: 0\r\n"
                + "Connection: close\r\n\r\n")
                .getBytes("UTF-8"));
            out.flush();
        } catch (Exception ignored) {}
    }

    /** Download an attachment to Downloads, then open it. An
     *  app file (APK) first shows a clear warning and is never
     *  installed automatically. A video streams while it
     *  downloads in the background. */
    public static void downloadAndOpen(final MainActivity act,
            final Ui.Screen screen, final String path,
            final String fileName, final String mime) {
        ShareOpen.Kind kind = ShareOpen.kindOf(fileName, mime);
        if (kind == ShareOpen.Kind.VIDEO
                && cachedFile(act, path, fileName) == null
                && !isLocalPath(path)) {
            streamVideo(act, screen, path, fileName, mime);
            return;
        }
        if (kind == ShareOpen.Kind.PACKAGE) {
            ChatOptions.confirmDelete(act,
                "Warning: app file",
                fileName + " is an Android app file. An app "
                    + "file from another person can harm your "
                    + "phone or steal your information. BCW "
                    + "has not checked this file. Download it "
                    + "only if you fully trust the sender. "
                    + "Nothing will install by itself.",
                "I understand, download",
                new Ui.Action() {
                    public void run() {
                        downloadNow(act, screen, path,
                            fileName, mime);
                    }
                });
            return;
        }
        downloadNow(act, screen, path, fileName, mime);
    }

    private static void downloadNow(final MainActivity act,
            final Ui.Screen screen, final String path,
            final String fileName, final String mime) {
        File cached = cachedFile(act, path, fileName);
        if (cached != null) {
            openSaved(act, screen, Uri.fromFile(cached),
                fileName, mime);
            return;
        }
        screen.announce("Downloading. Swipe next for progress, "
            + "or Cancel download.");
        final Ui.ProgressLine progress =
            screen.progressLine("Downloading file");
        final Button[] cancelBtn = new Button[1];
        final String[] transferId = new String[1];
        cancelBtn[0] = screen.button("Cancel download",
            new Ui.Action() {
            public void run() {
                if (transferId[0] != null) {
                    cancelTransfer(transferId[0]);
                }
            }
        });
        transferId[0] = downloadToCache(act, path, fileName, 0,
            new CacheCallback() {
            public void onProgress(int percent) {
                if (percent >= 0) progress.setPercent(percent);
            }
            public void onOk(final File file) {
                progress.setPercent(100);
                progress.setVisible(false);
                screen.remove(cancelBtn[0]);
                // Also keep a copy in Downloads, as before,
                // then open it. Streamed, not loaded whole.
                new Thread(new Runnable() {
                    public void run() {
                        Uri uri = Uri.fromFile(file);
                        try {
                            uri = saveToDownloads(act,
                                fileName, mime, file);
                        } catch (Exception ignored) {}
                        final Uri openUri = uri;
                        act.runOnUiThread(new Runnable() {
                            public void run() {
                                openSaved(act, screen,
                                    openUri, fileName, mime);
                            }
                        });
                    }
                }, "bcw-attach-save").start();
            }
            public void onError(String message) {
                progress.setVisible(false);
                screen.remove(cancelBtn[0]);
                screen.err(message);
            }
            public void onCancelled() {
                progress.setVisible(false);
                screen.remove(cancelBtn[0]);
                screen.announce("Download cancelled.");
            }
        });
        if (transferId[0] == null) {
            progress.setVisible(false);
            screen.remove(cancelBtn[0]);
        }
    }

    private static void openSaved(MainActivity act,
            Ui.Screen screen, Uri uri, String fileName,
            String mime) {
        // Recognised by actual type, whatever form it was
        // sent in (owner order 2026-12-22 night): media to
        // BCW Player, document/text to a choice of the BCW
        // document tools that are On for this member
        // (Document Reader stays Off while it is Off),
        // packages to the Package Installer, archives to
        // unzip. Anything else, or a type whose BCW tool
        // is not open for this member, goes to the phone's
        // own chooser; the file is already in Downloads.
        ShareOpen.Kind kind = ShareOpen.kindOf(fileName, mime);
        switch (kind) {
            case AUDIO:
            case VIDEO:
            case IMAGE:
                MediaPlayer.open(act, uri, fileName);
                return;
            case PACKAGE:
                if (FeatureStates.isOn(act,
                        FeatureStates.PACKAGE_INSTALLER)) {
                    PackageInstaller.openDetail(act, uri,
                        fileName, null);
                    return;
                }
                break;
            case ARCHIVE:
                if (FeatureStates.isOn(act,
                        "tool:file-manager")) {
                    ArchiveTools.openUnzipScreen(act, uri,
                        fileName);
                    return;
                }
                break;
            case DOCUMENT:
            case TEXT:
                if (!ShareOpen.applicableActions(act, fileName,
                        mime, false).isEmpty()) {
                    ShareOpen.directOpen(act, uri, fileName,
                        mime);
                    return;
                }
                break;
            default:
                break;
        }
        String type = mime == null ? "" : mime.trim();
        if (type.isEmpty()
                || "application/octet-stream".equals(type)) {
            String ext = ShareOpen.extensionOf(fileName);
            String guessed = ext.isEmpty() ? null
                : MimeTypeMap.getSingleton()
                    .getMimeTypeFromExtension(ext);
            type = guessed == null ? "*/*" : guessed;
        }
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(uri, type);
            intent.addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION);
            act.startActivity(Intent.createChooser(intent,
                "Open file with"));
        } catch (Exception e) {
            screen.info("The file is saved in Downloads. "
                + "Open it from your Files app.");
        }
    }

    private static void copyStream(File from, OutputStream out)
            throws Exception {
        InputStream in = new java.io.FileInputStream(from);
        try {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        } finally {
            in.close();
        }
    }

    private static Uri saveToDownloads(MainActivity act,
            String fileName, String mime, File source)
            throws Exception {
        String safe = fileName == null || fileName.isEmpty()
            ? "file" : fileName.replaceAll("[\\\\/]", "_");
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, safe);
            values.put(MediaStore.MediaColumns.MIME_TYPE,
                mime == null || mime.isEmpty()
                    ? "application/octet-stream" : mime);
            values.put(MediaStore.MediaColumns.RELATIVE_PATH,
                Environment.DIRECTORY_DOWNLOADS);
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri uri = act.getContentResolver().insert(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri == null) throw new Exception("no uri");
            try {
                OutputStream os = act.getContentResolver()
                    .openOutputStream(uri);
                if (os == null) throw new Exception("no stream");
                copyStream(source, os);
                os.close();
                ContentValues done = new ContentValues();
                done.put(MediaStore.MediaColumns.IS_PENDING, 0);
                act.getContentResolver().update(uri, done, null,
                    null);
            } catch (Exception e) {
                try {
                    act.getContentResolver().delete(uri, null, null);
                } catch (Exception ignored) {}
                throw e;
            }
            return uri;
        }
        File dir = act.getExternalFilesDir(
            Environment.DIRECTORY_DOWNLOADS);
        if (dir == null) dir = new File(act.getFilesDir(),
            "downloads");
        if (!dir.exists()) dir.mkdirs();
        File dest = new File(dir, safe);
        int i = 1;
        while (dest.exists()) {
            int dot = safe.lastIndexOf('.');
            String renamed = dot > 0
                ? safe.substring(0, dot) + " (" + i + ")"
                    + safe.substring(dot)
                : safe + " (" + i + ")";
            dest = new File(dir, renamed);
            i++;
        }
        OutputStream os = new FileOutputStream(dest);
        copyStream(source, os);
        os.close();
        return Uri.fromFile(dest);
    }
}
