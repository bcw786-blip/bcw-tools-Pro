package __PACKAGE__;

import android.content.ContentValues;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.widget.Button;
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
 * keeps the exact name it had on the sender's phone. Polls are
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
    public interface SentListener { void onSent(JSONObject message); }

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
        String kindWord = "image".equals(kind) ? "Photo"
            : "video".equals(kind) ? "Video"
            : "audio".equals(kind) ? "Audio file"
            : "app".equals(kind) ? "App file, APK" : "Document";
        long size = a.optLong("sizeBytes", 0);
        String sizeText = size >= 1024 * 1024
            ? String.format(java.util.Locale.ENGLISH, "%.1f MB",
                size / (1024.0 * 1024.0))
            : Math.max(1, size / 1024) + " KB";
        return kindWord + ": " + ApiClient.s(a, "name") + ", "
            + sizeText
            + (ApiClient.b(a, "expired")
                ? ". This file has expired"
                : "app".equals(kind)
                    ? ". Warning: an app file can harm your "
                        + "phone. Tap only if you trust the "
                        + "sender; nothing installs by itself"
                    : ". Tap to download");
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
                    "Document", "Contact",
                };
                Ui.Action[] actions = {
                    pickAction(act, screen, sendPath, caption, sent,
                        new String[]{"image/*", "video/*"}),
                    pickAction(act, screen, sendPath, caption, sent,
                        new String[]{"audio/*"}),
                    pickAction(act, screen, sendPath, caption, sent,
                        new String[]{
                            "application/pdf", "application/msword",
                            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                            "application/vnd.oasis.opendocument.text",
                            "application/rtf", "text/plain",
                            "application/vnd.ms-excel",
                            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                            "application/vnd.oasis.opendocument.spreadsheet",
                            "application/vnd.ms-powerpoint",
                            "application/vnd.openxmlformats-officedocument.presentationml.presentation",
                            "application/vnd.oasis.opendocument.presentation",
                            "text/csv", "application/epub+zip",
                            "application/zip",
                            "application/vnd.android.package-archive",
                        }),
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
        btn.setContentDescription("Attach");
        return btn;
    }

    private static Ui.Action pickAction(final MainActivity act,
            final Ui.Screen screen, final String sendPath,
            final CaptionSource caption, final SentListener sent,
            final String[] mimeTypes) {
        return new Ui.Action() {
            public void run() {
                act.pickFile(mimeTypes,
                    new MainActivity.UriCallback() {
                        public void run(Uri uri) {
                            if (uri != null) {
                                upload(act, screen, sendPath,
                                    caption, sent, uri);
                            }
                        }
                    });
            }
        };
    }

    private static void upload(final MainActivity act,
            final Ui.Screen screen, final String sendPath,
            final CaptionSource caption, final SentListener sent,
            final Uri uri) {
        screen.info("Sending file. Please wait.");
        new Thread(new Runnable() {
            public void run() {
                try {
                    String name = displayName(act, uri);
                    byte[] bytes = readCapped(act, uri);
                    Map<String, String> headers =
                        new HashMap<String, String>();
                    headers.put("X-BCW-File-Name",
                        URLEncoder.encode(name, "UTF-8")
                            .replace("+", "%20"));
                    String cap = caption == null ? ""
                        : caption.caption();
                    if (cap != null && !cap.trim().isEmpty()) {
                        headers.put("X-BCW-Caption",
                            URLEncoder.encode(cap.trim(), "UTF-8")
                                .replace("+", "%20"));
                    }
                    ApiClient.postBytes(act, sendPath, bytes,
                        "application/octet-stream", headers,
                        new ApiClient.Callback() {
                            public void onOk(JSONObject data) {
                                screen.ok("File sent.");
                                if (sent != null) {
                                    sent.onSent(ApiClient.obj(
                                        data, "message"));
                                }
                            }
                            public void onError(
                                    ApiClient.ApiException e) {
                                screen.err("File not sent. "
                                    + e.getMessage());
                            }
                        });
                } catch (final Exception e) {
                    act.runOnUiThread(new Runnable() {
                        public void run() {
                            screen.err(e.getMessage() == null
                                ? "The file could not be read."
                                : e.getMessage());
                        }
                    });
                }
            }
        }, "bcw-attach-upload").start();
    }

    private static byte[] readCapped(MainActivity act, Uri uri)
            throws Exception {
        InputStream in = act.getContentResolver()
            .openInputStream(uri);
        if (in == null) {
            throw new Exception("The chosen file could not be "
                + "opened. Please choose it again.");
        }
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[65536];
            long total = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > MAX_READ_BYTES) {
                    throw new Exception("This file is too large "
                        + "to send here. Members can send files "
                        + "up to 10 MB.");
                }
                out.write(buf, 0, n);
            }
            return out.toByteArray();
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
                screen.info("Sending contact. Please wait.");
                String cap = caption == null ? "" : caption.caption();
                ApiClient.post(act, sendPath,
                    ApiClient.body("contactName", name.trim(),
                        "contactPhone", phone.trim(),
                        "caption", cap == null ? "" : cap.trim()),
                    new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            screen.ok("Contact sent.");
                            if (sent != null) {
                                sent.onSent(ApiClient.obj(data,
                                    "message"));
                            }
                        }
                        public void onError(
                                ApiClient.ApiException e) {
                            screen.err("Contact not sent. "
                                + e.getMessage());
                        }
                    });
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

    /** Download an attachment to Downloads, then open it. An
     *  app file (APK) first shows a clear warning and is never
     *  installed automatically. */
    public static void downloadAndOpen(final MainActivity act,
            final Ui.Screen screen, final String path,
            final String fileName, final String mime) {
        if (fileName != null && fileName.toLowerCase(
                java.util.Locale.US).endsWith(".apk")) {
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
            final Ui.Screen screen, String path,
            final String fileName, final String mime) {
        screen.info("Downloading " + fileName + ". Please wait.");
        ApiClient.getBytes(act, path,
            new ApiClient.BytesCallback() {
                public void onOk(final byte[] bytes) {
                    new Thread(new Runnable() {
                        public void run() {
                            try {
                                final Uri uri = saveToDownloads(
                                    act, fileName, mime, bytes);
                                act.runOnUiThread(new Runnable() {
                                    public void run() {
                                        screen.ok("Saved to "
                                            + "Downloads: "
                                            + fileName);
                                        openSaved(act, screen, uri,
                                            mime);
                                    }
                                });
                            } catch (final Exception e) {
                                act.runOnUiThread(new Runnable() {
                                    public void run() {
                                        screen.err("The file "
                                            + "could not be saved. "
                                            + "Please try again.");
                                    }
                                });
                            }
                        }
                    }, "bcw-attach-save").start();
                }
                public void onError(ApiClient.ApiException e) {
                    screen.err(e.getMessage());
                }
            });
    }

    private static void openSaved(MainActivity act,
            Ui.Screen screen, Uri uri, String mime) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(uri,
                mime == null || mime.isEmpty()
                    ? "*/*" : mime);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            act.startActivity(intent);
        } catch (Exception e) {
            screen.info("The file is saved in Downloads. "
                + "Open it from your Files app.");
        }
    }

    private static Uri saveToDownloads(MainActivity act,
            String fileName, String mime, byte[] bytes)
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
                os.write(bytes);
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
        os.write(bytes);
        os.close();
        return Uri.fromFile(dest);
    }
}
