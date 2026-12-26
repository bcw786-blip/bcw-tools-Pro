package __PACKAGE__;

import android.content.ClipData;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Share / Open-with chooser (owner order 2026-12-22, public app
 * only; the Admin manifest has no share/open filters and
 * handleIntent refuses in BCW Admin).
 *
 * Android shows ONE entry, "BCW Tools Pro", in the share sheet
 * for every supported file. In Open-with, audio/video/image show
 * BOTH "BCW Player" (plays/views, unchanged) and
 * "BCW Jumbo Media Editor" (edits; owner order 2026-12-26),
 * and documents/packages/archives as "BCW Tools Pro" (see
 * AndroidManifest-public.xml). The editor entry is an
 * activity-alias targeting MainActivity; handleIntent tells it
 * apart by the intent component, so the Player entry keeps
 * opening the Player exactly as before. ACTION_EDIT (another
 * app's Edit choice) also lands in the editor. The Share
 * chooser offers only the actions that truly apply to the file
 * and are currently On for this member: an Off/Hidden facility
 * never appears here (FeatureStates.isOn is the only gate used,
 * so Admin-tagged members and testers with access still see
 * facilities they may test).
 *
 * File kind -> actions matrix (send = Send to Public Chat and
 * Send to Admin team, each gated by its chat + send-files
 * controls; share = Share with another app):
 *   audio    send, BCW Player, BCW Jumbo Media Editor, share
 *   video    send, BCW Player, BCW Jumbo Media Editor,
 *            BCW Jumbo Media Editor (edit only its sound), share
 *   image    send, BCW Jumbo Media Editor, View image (details
 *            and share options in this file; BCW Player itself
 *            plays audio/video only), share. Open-with offers
 *            both "BCW Player" and "BCW Jumbo Media Editor".
 *   document send, Document Reader, Read aloud,
 *            Open text in Notepad (extracted text, never raw;
 *            a PDF is never opened raw in Notepad), share
 *            (pdf/doc/docx/xls/xlsx/ppt/pptx/odt/ods/odp/epub/rtf:
 *            exactly what DocParse extracts)
 *   text     send, Document Reader, Read aloud,
 *            Open in Notepad (the raw text), share
 *            (txt/md/csv/tsv/html/xml/json/srt/vtt/log/ini and
 *            any other text type: TXT and HTML get both Reader
 *            and Notepad)
 *   package  send, Package Installer, Extract contents (unzip),
 *            share (apk/xapk/apks/apkm)
 *   archive  send, Unzip (ArchiveTools screen for zip/jar;
 *            rar/7z/tar/gz open its plain unsupported-archive
 *            screen), share
 *   other    send, share, with a plain line that no BCW tool
 *            opens this type yet
 * Several files at once (SEND_MULTIPLE): send/share all, plus
 * one button per file opening that file's own chooser. Shared
 * plain text (no file): Notepad, Read aloud, Copy, Share.
 *
 * Bundle APIs used: MediaPlayer.open(MainActivity, Uri, String)
 * and ArchiveTools.openUnzipScreen / openUnsupportedScreen
 * (both present in the parallel work). Still assumed, for the
 * parent agent (this file does not compile until they exist):
 *   PackageInstaller.openDetail(MainActivity, Uri, String name,
 *       String pathOrNull)  (the signature FileManager already
 *       calls; path is null for a shared content Uri)
 *   MediaEditors.mediaEditorWith(MainActivity, Uri) -> Ui.Screen
 *     (the Jumbo entry for audio and video files)
 *   PictureEditor.pictureEditorWith(MainActivity, Uri)
 *     -> Ui.Screen (the Jumbo picture interface)
 *   MediaEditors.audioEditorWith(MainActivity, Uri) -> Ui.Screen
 *     (edit only a video's sound)
 * Send-to-chat is wired by the parent through SendToChat below.
 * Incoming intents are gated by FeatureStates.SHARE_OPEN_WITH:
 * while it is Off for this member, tapping BCW in Share/Open-with
 * shows a plain Coming soon screen instead of the chooser.
 */
public final class ShareOpen {
    private ShareOpen() {}

    /** New feature keys (parent registers them in FeatureStates
     *  ITEMS with default Off for ordinary members). */
    public static final String KEY_MEDIA_PLAYER =
        FeatureStates.MEDIA_PLAYER;
    public static final String KEY_PACKAGE_INSTALLER =
        FeatureStates.PACKAGE_INSTALLER;

    public enum Kind {
        AUDIO, VIDEO, IMAGE, DOCUMENT, TEXT, PACKAGE, ARCHIVE, OTHER
    }

    /**
     * Send-to-chat wiring, implemented by the parent agent in
     * PublicScreens (it owns the chat endpoints, limits and
     * navigation). Register once, early enough for a cold-start
     * share: MainActivity.onCreate is the safe place. Return
     * true when the send has been taken over (the implementation
     * then owns progress, success/failure words and where the
     * member lands); return false to have this chooser show a
     * plain "could not be sent" line and stay open. Names are in
     * the same order as uris; mimeType is the single file's type,
     * or the common type / "*\/*" for several files.
     */
    public interface SendToChat {
        boolean sendToPublicChat(MainActivity act, List<Uri> uris,
            List<String> names, String mimeType);
        boolean sendToAdminTeam(MainActivity act, List<Uri> uris,
            List<String> names, String mimeType);
    }

    private static SendToChat sendHandler;

    public static void setSendToChatHandler(SendToChat handler) {
        sendHandler = handler;
    }

    // ---------- intent entry (parent wires MainActivity) ----------

    /** True for a VIEW / SEND / SEND_MULTIPLE intent carrying a
     *  file (or shared plain text) this chooser should handle. */
    public static boolean isShareOrViewIntent(Intent intent) {
        if (intent == null) return false;
        String action = intent.getAction();
        if (!Intent.ACTION_VIEW.equals(action)
                && !Intent.ACTION_EDIT.equals(action)
                && !Intent.ACTION_SEND.equals(action)
                && !Intent.ACTION_SEND_MULTIPLE.equals(action)) {
            return false;
        }
        return !intentUris(intent).isEmpty()
            || !intentText(intent).isEmpty();
    }

    /** Files carried by the intent, in order, never null. */
    public static List<Uri> intentUris(Intent intent) {
        List<Uri> out = new ArrayList<Uri>();
        if (intent == null) return out;
        try {
            String action = intent.getAction();
            if (Intent.ACTION_VIEW.equals(action)
                    || Intent.ACTION_EDIT.equals(action)) {
                if (intent.getData() != null) out.add(intent.getData());
            } else if (Intent.ACTION_SEND.equals(action)) {
                Uri uri = intent.getParcelableExtra(Intent.EXTRA_STREAM);
                if (uri != null) out.add(uri);
            } else if (Intent.ACTION_SEND_MULTIPLE.equals(action)) {
                ArrayList<Uri> list =
                    intent.getParcelableArrayListExtra(
                        Intent.EXTRA_STREAM);
                if (list != null) {
                    for (Uri uri : list) {
                        if (uri != null) out.add(uri);
                    }
                }
            }
            if (out.isEmpty() && intent.getClipData() != null) {
                ClipData clip = intent.getClipData();
                for (int i = 0; i < clip.getItemCount(); i++) {
                    Uri uri = clip.getItemAt(i).getUri();
                    if (uri != null) out.add(uri);
                }
            }
        } catch (Exception ignored) {
            // A malformed share must never crash the app; the
            // chooser simply does not open for it.
        }
        return out;
    }

    /** Shared plain text (EXTRA_TEXT), or "". */
    public static String intentText(Intent intent) {
        if (intent == null) return "";
        try {
            String text = intent.getStringExtra(Intent.EXTRA_TEXT);
            return text == null ? "" : text.trim();
        } catch (Exception ignored) {
            return "";
        }
    }

    /**
     * Open the chooser for a share/open intent. Returns false
     * when the intent is not one of ours (normal boot continues).
     * Never handles anything in BCW Admin.
     *
     * Parent hook in MainActivity (replacing the DocReader-only
     * intent handling): keep a pending ShareOpen intent from
     * onCreate instead of pendingDocUri; in start(), when one is
     * pending, call ShareOpen.handleIntent(this, intent) and
     * return without setting bootContinued, so Back from the
     * chooser boots normally (docBack); in onNewIntent, call
     * handleIntent first and return when it returns true.
     */
    public static boolean handleIntent(MainActivity act,
            Intent intent) {
        if (ApiClient.isAdmin()) return false;
        if (!isShareOrViewIntent(intent)) return false;
        if (!FeatureStates.isOn(act,
                FeatureStates.SHARE_OPEN_WITH)) {
            Ui.Screen soon = new Ui.Screen(act, "BCW Tools Pro");
            soon.line(FeatureStates.comingSoonNotice(
                "Share and Open with BCW"));
            soon.hint("Opening and sharing files with BCW Tools "
                + "Pro from other apps is not open yet.");
            soon.button("Back", new Ui.Action() {
                public void run() { act.docBack(); }
            });
            act.navShowScreen(soon);
            return true;
        }
        if (Intent.ACTION_VIEW.equals(intent.getAction())
                || Intent.ACTION_EDIT.equals(intent.getAction())) {
            // Open with (owner order 2026-12-22 night): open
            // directly in the BCW facility for this file.
            // No send actions here; those belong to Share.
            // The "BCW Jumbo Media Editor" alias (and any
            // ACTION_EDIT) goes straight to the editor; the
            // "BCW Player" alias keeps opening the Player.
            java.util.List<Uri> uris = intentUris(intent);
            if (!uris.isEmpty()) {
                if (isEditorIntent(intent)) {
                    openInJumboEditor(act, uris.get(0));
                } else {
                    directOpen(act, uris.get(0));
                }
            }
            return true;
        }
        open(act, intentUris(intent), intentText(intent));
        return true;
    }

    /** True when Android delivered this file to the
     *  "BCW Jumbo Media Editor" Open-with entry, or another
     *  app asked to Edit it. The alias has no class of its
     *  own; the component name is how it is recognised. */
    public static boolean isEditorIntent(Intent intent) {
        if (intent == null) return false;
        if (Intent.ACTION_EDIT.equals(intent.getAction())) {
            return true;
        }
        try {
            return intent.getComponent() != null
                && intent.getComponent().getClassName() != null
                && intent.getComponent().getClassName()
                    .endsWith(".JumboMediaEditorAlias");
        } catch (Exception e) {
            return false;
        }
    }

    /** Feature key that gates editing this kind, or null when
     *  the Jumbo editor does not edit that kind. The old
     *  per-editor keys keep their exact meaning; a picture
     *  follows the combined Media Editor state (open when
     *  either old editor is open for this member). */
    public static String editorKeyFor(Kind kind) {
        switch (kind) {
            case AUDIO: return FeatureStates.JUMBO_MEDIA_EDITOR;
            case VIDEO: return FeatureStates.JUMBO_MEDIA_EDITOR;
            case IMAGE: return FeatureStates.MEDIA_EDITOR;
            default: return null;
        }
    }

    /** Open-with "BCW Jumbo Media Editor": straight into the
     *  editor for this audio/video/picture file. Feature
     *  control is never bypassed: while the editor is Off
     *  for this member, a plain Coming soon screen shows
     *  instead of the editor interior. */
    public static void openInJumboEditor(final MainActivity act,
            final Uri uri) {
        final String name = displayName(act, uri);
        final String mime = mimeOf(act, uri);
        final Kind kind = kindOf(name, mime);
        String key = editorKeyFor(kind);
        if (key == null || !on(act, key)) {
            Ui.Screen soon = new Ui.Screen(act,
                "BCW Jumbo Media Editor");
            soon.line(name);
            soon.line(FeatureStates.comingSoonNotice(
                "BCW Jumbo Media Editor"));
            soon.hint(key == null
                ? "This file type cannot be edited in BCW yet. "
                    + "Audio, video and picture files can."
                : "Editing this file in BCW is not open for "
                    + "you yet.");
            soon.button("Back", new Ui.Action() {
                public void run() { act.docBack(); }
            });
            act.navShowScreen(soon);
            return;
        }
        act.navShow(new Ui.Factory() {
            public Ui.Screen create() {
                return kind == Kind.IMAGE
                    ? PictureEditor.pictureEditorWith(act, uri)
                    : MediaEditors.mediaEditorWith(act, uri);
            }
        });
    }

    public static void open(final MainActivity act, Uri uri) {
        List<Uri> uris = new ArrayList<Uri>();
        if (uri != null) uris.add(uri);
        open(act, uris, "");
    }

    public static void open(final MainActivity act,
            final List<Uri> uris, final String sharedText) {
        if (ApiClient.isAdmin()) return;
        act.navShowScreen(screen(act, uris, sharedText));
    }

    // ---------- classification ----------

    private static boolean in(String ext, String list) {
        return (" " + list + " ").contains(" " + ext + " ");
    }

    public static String extensionOf(String name) {
        if (name == null) return "";
        String n = name.trim().toLowerCase(Locale.ENGLISH);
        int q = n.indexOf('?');
        if (q >= 0) n = n.substring(0, q);
        int dot = n.lastIndexOf('.');
        if (dot < 0 || dot == n.length() - 1) return "";
        String ext = n.substring(dot + 1);
        return ext.matches("[a-z0-9]{1,10}") ? ext : "";
    }

    /** Kind of a file from its name and mime type. Extension
     *  wins for packages/archives/documents/text (their mime is
     *  often application/octet-stream or a zip type); mime wins
     *  for audio/video/image. */
    public static Kind kindOf(String name, String mime) {
        String ext = extensionOf(name);
        String m = mime == null ? ""
            : mime.toLowerCase(Locale.ENGLISH).trim();
        int semi = m.indexOf(';');
        if (semi >= 0) m = m.substring(0, semi).trim();
        if (in(ext, "apk xapk apks apkm")) return Kind.PACKAGE;
        if (in(ext, "zip jar rar 7z tar gz tgz bz2 xz aab")) {
            return Kind.ARCHIVE;
        }
        if (in(ext, "pdf doc docx xls xlsx ppt pptx odt ods odp "
                + "epub rtf")) {
            return Kind.DOCUMENT;
        }
        if (in(ext, "txt md markdown csv tsv html htm xhtml xml "
                + "json srt vtt log ini text")) {
            return Kind.TEXT;
        }
        if (m.startsWith("audio/")) return Kind.AUDIO;
        if (m.startsWith("video/")) return Kind.VIDEO;
        if (m.startsWith("image/")) return Kind.IMAGE;
        if (m.equals("application/vnd.android.package-archive")) {
            return Kind.PACKAGE;
        }
        if (m.equals("application/zip")
                || m.equals("application/x-zip-compressed")
                || m.equals("application/x-rar-compressed")
                || m.equals("application/vnd.rar")
                || m.equals("application/x-7z-compressed")
                || m.equals("application/gzip")
                || m.equals("application/x-tar")
                || m.equals("application/java-archive")) {
            return Kind.ARCHIVE;
        }
        if (m.equals("application/pdf")
                || m.equals("application/msword")
                || m.equals("application/vnd.ms-excel")
                || m.equals("application/vnd.ms-powerpoint")
                || m.equals("application/rtf")
                || m.equals("application/epub+zip")
                || m.startsWith("application/vnd.openxmlformats-")
                || m.startsWith("application/vnd.oasis.")) {
            return Kind.DOCUMENT;
        }
        if (m.startsWith("text/")
                || m.equals("application/json")
                || m.equals("application/xml")
                || m.equals("application/x-subrip")) {
            return Kind.TEXT;
        }
        if (in(ext, "mp3 m4a m4b aac wav ogg oga opus flac amr "
                + "awb mid midi wma aif aiff caf 3ga")) {
            return Kind.AUDIO;
        }
        if (in(ext, "mp4 mkv webm avi mov 3gp 3gpp mpg mpeg m4v "
                + "ts m2ts wmv flv")) {
            return Kind.VIDEO;
        }
        if (in(ext, "jpg jpeg png gif webp bmp heic heif avif "
                + "svg tif tiff ico")) {
            return Kind.IMAGE;
        }
        return Kind.OTHER;
    }

    /** Archive extraction lives inside File Manager and opens
     *  zip, rar, 7z, tar and compressed tar types. */
    public static boolean canUnzip(String name, String mime) {
        String ext = extensionOf(name);
        if (in(ext, "zip jar apk xapk apks apkm aab rar 7z tar "
                + "gz tgz bz2 xz")) return true;
        String m = mime == null ? ""
            : mime.toLowerCase(Locale.ENGLISH);
        return m.equals("application/zip")
            || m.equals("application/x-zip-compressed")
            || m.equals("application/java-archive");
    }

    private static boolean on(MainActivity act, String key) {
        return FeatureStates.isOn(act, key);
    }

    /**
     * Action ids for one file, in display order, already filtered
     * to facilities that are On for this member. The chooser
     * builds its buttons from exactly this list.
     */
    /** Open-with entry: straight into the right BCW facility. */
    public static void directOpen(final MainActivity act,
            final Uri uri) {
        directOpen(act, uri, displayName(act, uri),
            mimeOf(act, uri));
    }

    /** Same, with the name/type already known (chat
     *  attachment downloaded to Downloads). */
    public static void directOpen(final MainActivity act,
            final Uri uri, final String name,
            final String mime) {
        Kind kind = kindOf(name, mime);
        switch (kind) {
            case AUDIO:
            case VIDEO:
            case IMAGE:
                MediaPlayer.open(act, uri, name);
                return;
            case PACKAGE:
                PackageInstaller.openDetail(act, uri, name, null);
                return;
            case ARCHIVE:
                ArchiveTools.openUnzipScreen(act, uri, name);
                return;
            case DOCUMENT:
            case TEXT: {
                List<String> ids =
                    applicableActions(act, name, mime, false);
                if (ids.size() == 1
                        && "document-reader".equals(ids.get(0))) {
                    DocReader.open(act, uri);
                } else if (ids.isEmpty()) {
                    // No BCW document tool is open for this
                    // member (e.g. Document Reader Off):
                    // never bypass feature control; show
                    // the plain screen instead.
                    act.navShowScreen(
                        singleScreen(act, uri, "", false));
                } else {
                    // Several BCW tools can open it: ask which,
                    // with no send/share actions mixed in.
                    act.navShowScreen(
                        singleScreen(act, uri, "", false));
                }
                return;
            }
            default:
                act.navShowScreen(singleScreen(act, uri, "", false));
        }
    }

    public static List<String> applicableActions(MainActivity act,
            String name, String mime) {
        return applicableActions(act, name, mime, true);
    }

    /**
     * share=true is the Share sheet inside BCW: only actions
     * this member actually has (feature On for them, counting
     * Owner/Admin-tag/tester access) are listed; an Off
     * send-files feature shows no send option at all.
     * share=false is Open-with: no send, no editor, no
     * share-with-another-app.
     */
    public static List<String> applicableActions(MainActivity act,
            String name, String mime, boolean share) {
        Kind kind = kindOf(name, mime);
        List<String> ids = new ArrayList<String>();
        if (share && on(act, "public-chat")
                && on(act, FeatureStates.CHAT_FILES_PUBLIC)) {
            ids.add("send-public");
        }
        if (share && on(act, "message-admin-team")
                && on(act, FeatureStates.CHAT_FILES_ADMINTEAM)) {
            ids.add("send-admin");
        }
        switch (kind) {
            case AUDIO:
                if (on(act, KEY_MEDIA_PLAYER)) ids.add("play");
                // One Media Editor entry (2026-12-26); gating
                // stays on the old per-editor keys, so the
                // owner's existing Feature control choices
                // keep their exact meaning.
                if (share && on(act, FeatureStates.JUMBO_MEDIA_EDITOR)) {
                    ids.add("media-editor");
                }
                break;
            case VIDEO:
                if (on(act, KEY_MEDIA_PLAYER)) ids.add("play");
                if (share && on(act, FeatureStates.JUMBO_MEDIA_EDITOR)) {
                    ids.add("media-editor");
                }
                if (share && on(act, FeatureStates.JUMBO_MEDIA_EDITOR)) {
                    ids.add("media-editor-sound");
                }
                break;
            case IMAGE:
                if (share && on(act,
                        FeatureStates.MEDIA_EDITOR)) {
                    ids.add("media-editor");
                }
                if (share) {
                    ids.add("image-details");
                } else if (on(act, KEY_MEDIA_PLAYER)) {
                    ids.add("play");
                }
                break;
            case DOCUMENT:
            case TEXT:
                if (on(act, "tool:document-reader")) {
                    ids.add("document-reader");
                }
                if (on(act, "tool:reader")) ids.add("reader-aloud");
                if (on(act, "tool:notepad")) ids.add("notepad");
                break;
            case PACKAGE:
                if (on(act, KEY_PACKAGE_INSTALLER)) {
                    ids.add("package-installer");
                }
                if (canUnzip(name, mime)
                        && on(act, "tool:file-manager")) {
                    ids.add("unzip");
                }
                break;
            case ARCHIVE:
                if (on(act, "tool:file-manager")) {
                    ids.add("unzip");
                }
                break;
            default:
                break;
        }
        if (share) ids.add("share-other");
        return ids;
    }

    private static String typeWords(Kind kind, String name) {
        String ext = extensionOf(name);
        String extWords = ext.isEmpty() ? ""
            : ", " + ext.toUpperCase(Locale.ENGLISH) + " file";
        switch (kind) {
            case AUDIO: return "Audio file" + extWords;
            case VIDEO: return "Video file" + extWords;
            case IMAGE: return "Image" + extWords;
            case DOCUMENT: return "Document" + extWords;
            case TEXT: return "Text file" + extWords;
            case PACKAGE: return "App package" + extWords;
            case ARCHIVE: return "Archive" + extWords;
            default: return "File" + extWords;
        }
    }

    // ---------- chooser screens ----------

    public static Ui.Screen screen(final MainActivity act,
            final List<Uri> uris, final String sharedText) {
        final List<Uri> files = uris == null
            ? new ArrayList<Uri>() : uris;
        if (files.isEmpty()) return sharedTextScreen(act, sharedText);
        if (files.size() > 1) return multiScreen(act, files);
        return singleScreen(act, files.get(0), sharedText);
    }

    private static Ui.Screen singleScreen(final MainActivity act,
            final Uri uri, String sharedText) {
        return singleScreen(act, uri, sharedText, true);
    }

    private static Ui.Screen singleScreen(final MainActivity act,
            final Uri uri, String sharedText, boolean share) {
        final String name = displayName(act, uri);
        final String mime = mimeOf(act, uri);
        final Kind kind = kindOf(name, mime);
        final Ui.Screen screen = new Ui.Screen(act, "BCW Tools Pro");
        screen.line(name);
        final TextView info = screen.line(typeWords(kind, name) + ".");
        fillSize(act, uri, info, typeWords(kind, name));
        if (sharedText != null && !sharedText.trim().isEmpty()) {
            screen.hint("Shared message: " + shorten(sharedText, 200));
        }
        if (kind == Kind.PACKAGE) {
            screen.hint("Warning: an app package can harm your "
                + "phone. Install it only if you trust where it "
                + "came from. Nothing installs by itself.");
        }
        if (kind == Kind.OTHER) {
            screen.hint("No BCW tool opens this file type yet. "
                + "You can still send it or share it with "
                + "another app.");
        }
        if (!share && applicableActions(act, name, mime, false)
                .isEmpty()) {
            screen.hint("No BCW tool for this file is open "
                + "for you yet. It is coming soon.");
        }
        screen.placeStatus();
        screen.subheading("What do you want to do?");
        for (final String id : applicableActions(act, name, mime,
                share)) {
            screen.button(actionLabel(id, kind, name, mime), new Ui.Action() {
                public void run() {
                    runAction(act, screen, id, uri, name, mime, kind);
                }
            });
        }
        screen.button("Back", new Ui.Action() {
            public void run() { act.docBack(); }
        });
        return screen;
    }

    private static Ui.Screen multiScreen(final MainActivity act,
            final List<Uri> files) {
        final List<String> names = new ArrayList<String>();
        for (Uri uri : files) names.add(displayName(act, uri));
        final Ui.Screen screen = new Ui.Screen(act, "BCW Tools Pro");
        screen.line("Total " + files.size() + " files shared.");
        screen.placeStatus();
        screen.subheading("Send all files");
        if (on(act, "public-chat")
                && on(act, FeatureStates.CHAT_FILES_PUBLIC)) {
            screen.button("Send all to Public Chat, total "
                    + files.size() + " files", new Ui.Action() {
                public void run() {
                    send(act, screen, true, files, names);
                }
            });
        }
        if (on(act, "message-admin-team")
                && on(act, FeatureStates.CHAT_FILES_ADMINTEAM)) {
            screen.button("Send all to Admin team, total "
                    + files.size() + " files", new Ui.Action() {
                public void run() {
                    send(act, screen, false, files, names);
                }
            });
        }
        screen.button("Share all with another app, total "
                + files.size() + " files", new Ui.Action() {
            public void run() { shareFiles(act, screen, files); }
        });
        screen.subheading("Open one file");
        for (int i = 0; i < files.size(); i++) {
            final Uri uri = files.get(i);
            screen.button(names.get(i), new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return singleScreen(act, uri, "");
                        }
                    });
                }
            });
        }
        screen.button("Back", new Ui.Action() {
            public void run() { act.docBack(); }
        });
        return screen;
    }

    private static Ui.Screen sharedTextScreen(
            final MainActivity act, final String sharedText) {
        final String text = sharedText == null ? "" : sharedText;
        final Ui.Screen screen = new Ui.Screen(act, "BCW Tools Pro");
        screen.line("Shared text, total " + text.length()
            + " characters.");
        if (!text.isEmpty()) screen.line(shorten(text, 500));
        screen.placeStatus();
        screen.subheading("What do you want to do?");
        if (!text.isEmpty() && on(act, "tool:notepad")) {
            screen.button("Open in Notepad", new Ui.Action() {
                public void run() {
                    NativeTools2.openNotepadWithText(act,
                        "Shared text", text);
                }
            });
        }
        if (!text.isEmpty() && on(act, "tool:reader")) {
            screen.button("Read aloud", new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return readerAloudScreen(act,
                                "Shared text", text);
                        }
                    });
                }
            });
        }
        if (!text.isEmpty()) {
            screen.button("Copy text", new Ui.Action() {
                public void run() {
                    NativeTools.copyText(act, text,
                        "Shared text copied.", screen);
                }
            });
            screen.button("Share text with another app",
                new Ui.Action() {
                    public void run() {
                        NativeTools.shareText(act, text, "Shared text");
                    }
                });
        }
        if (text.isEmpty()) {
            screen.line("Nothing was shared. Please share a file "
                + "or text again.");
        }
        screen.button("Back", new Ui.Action() {
            public void run() { act.docBack(); }
        });
        return screen;
    }

    private static String actionLabel(String id, Kind kind,
            String name, String mime) {
        if ("send-public".equals(id)) return "Send to Public Chat";
        if ("send-admin".equals(id)) return "Send to Admin team";
        if ("play".equals(id)) return "Play in BCW Player";
        if ("image-details".equals(id)) {
            return "View image, details and share options";
        }
        if ("media-editor".equals(id)) {
            return "Open in BCW Jumbo Media Editor";
        }
        if ("media-editor-sound".equals(id)) {
            return "Open in BCW Jumbo Media Editor, "
                + "edit only its sound";
        }
        if ("document-reader".equals(id)) {
            return "Open in Document Reader";
        }
        if ("reader-aloud".equals(id)) return "Read aloud";
        if ("notepad".equals(id)) {
            return kind == Kind.DOCUMENT
                ? "Open text in Notepad" : "Open in Notepad";
        }
        if ("package-installer".equals(id)) {
            return "Open in Package Installer";
        }
        if ("unzip".equals(id)) {
            if (kind == Kind.PACKAGE) {
                return "Extract contents, unzip";
            }
            return "Unzip, extract files";
        }
        return "Share with another app";
    }

    private static void runAction(final MainActivity act,
            final Ui.Screen screen, String id, final Uri uri,
            final String name, final String mime, final Kind kind) {
        if ("send-public".equals(id) || "send-admin".equals(id)) {
            List<Uri> uris = new ArrayList<Uri>();
            uris.add(uri);
            List<String> names = new ArrayList<String>();
            names.add(name);
            send(act, screen, "send-public".equals(id), uris, names);
        } else if ("play".equals(id)) {
            MediaPlayer.open(act, uri, name);
        } else if ("image-details".equals(id)) {
            act.navShow(new Ui.Factory() {
                public Ui.Screen create() {
                    return imageScreen(act, uri, name, mime);
                }
            });
        } else if ("media-editor".equals(id)) {
            act.navShow(new Ui.Factory() {
                public Ui.Screen create() {
                    return kind == Kind.IMAGE
                        ? PictureEditor.pictureEditorWith(act, uri)
                        : MediaEditors.mediaEditorWith(act, uri);
                }
            });
        } else if ("media-editor-sound".equals(id)) {
            act.navShow(new Ui.Factory() {
                public Ui.Screen create() {
                    return MediaEditors.audioEditorWith(act, uri);
                }
            });
        } else if ("document-reader".equals(id)) {
            DocReader.open(act, uri);
        } else if ("reader-aloud".equals(id)) {
            openReaderAloud(act, screen, uri, name, mime);
        } else if ("notepad".equals(id)) {
            openInNotepad(act, screen, uri, name, mime, kind);
        } else if ("package-installer".equals(id)) {
            PackageInstaller.openDetail(act, uri, name, null);
        } else if ("unzip".equals(id)) {
            ArchiveTools.openUnzipScreen(act, uri, name);
        } else {
            List<Uri> uris = new ArrayList<Uri>();
            uris.add(uri);
            shareFiles(act, screen, uris);
        }
    }

    private static void send(MainActivity act, Ui.Screen screen,
            boolean publicChat, List<Uri> uris, List<String> names) {
        if (sendHandler == null) {
            screen.err("Sending to chat from here is not ready "
                + "in this version yet.");
            return;
        }
        String mime = commonMime(act, uris);
        boolean taken;
        try {
            taken = publicChat
                ? sendHandler.sendToPublicChat(act, uris, names, mime)
                : sendHandler.sendToAdminTeam(act, uris, names, mime);
        } catch (Exception e) {
            taken = false;
        }
        if (!taken) {
            screen.err("This could not be sent to "
                + (publicChat ? "Public Chat" : "the Admin team")
                + ". Please check your internet and try again, "
                + "or send it from inside the chat.");
        }
    }

    private static String commonMime(MainActivity act,
            List<Uri> uris) {
        String mime = "";
        for (Uri uri : uris) {
            String m = mimeOf(act, uri);
            if (m.isEmpty()) return "*/*";
            if (mime.isEmpty()) mime = m;
            else if (!mime.equals(m)) return "*/*";
        }
        return mime.isEmpty() ? "*/*" : mime;
    }

    private static void shareFiles(MainActivity act,
            Ui.Screen screen, List<Uri> uris) {
        try {
            Intent intent;
            if (uris.size() == 1) {
                intent = new Intent(Intent.ACTION_SEND);
                intent.putExtra(Intent.EXTRA_STREAM, uris.get(0));
            } else {
                intent = new Intent(Intent.ACTION_SEND_MULTIPLE);
                intent.putParcelableArrayListExtra(
                    Intent.EXTRA_STREAM, new ArrayList<Uri>(uris));
            }
            intent.setType(commonMime(act, uris));
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            act.startActivity(Intent.createChooser(intent,
                "Share with another app"));
        } catch (Exception e) {
            screen.err("No app found to share with.");
        }
    }

    // ---------- file information helpers ----------

    static String displayName(MainActivity act, Uri uri) {
        String name = null;
        Cursor cursor = null;
        try {
            cursor = act.getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME},
                null, null, null);
            if (cursor != null && cursor.moveToFirst()) {
                name = cursor.getString(0);
            }
        } catch (Exception ignored) {
        } finally {
            if (cursor != null) cursor.close();
        }
        if (name == null || name.trim().isEmpty()) {
            String segment = uri.getLastPathSegment();
            name = segment == null || segment.trim().isEmpty()
                ? "Shared file" : segment;
            int slash = name.lastIndexOf('/');
            if (slash >= 0) name = name.substring(slash + 1);
            try {
                name = Uri.decode(name);
            } catch (Exception ignored) {}
        }
        return name;
    }

    private static String mimeOf(MainActivity act, Uri uri) {
        try {
            String mime = act.getContentResolver().getType(uri);
            return mime == null ? "" : mime;
        } catch (Exception e) {
            return "";
        }
    }

    private static long sizeOf(MainActivity act, Uri uri) {
        Cursor cursor = null;
        try {
            cursor = act.getContentResolver().query(uri,
                new String[]{OpenableColumns.SIZE}, null, null, null);
            if (cursor != null && cursor.moveToFirst()
                    && !cursor.isNull(0)) {
                return cursor.getLong(0);
            }
        } catch (Exception ignored) {
        } finally {
            if (cursor != null) cursor.close();
        }
        return -1;
    }

    static String sizeWords(long bytes) {
        if (bytes < 0) return "";
        if (bytes < 1024) return bytes + " bytes";
        if (bytes < 1024 * 1024) {
            return Math.max(1, bytes / 1024) + " KB";
        }
        return String.format(Locale.ENGLISH, "%.1f MB",
            bytes / (1024.0 * 1024.0));
    }

    private static void fillSize(final MainActivity act,
            final Uri uri, final TextView info, final String base) {
        new Thread(new Runnable() {
            public void run() {
                final long size = sizeOf(act, uri);
                if (size < 0) return;
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (!act.isFinishing()) {
                            info.setText(base + ". Size "
                                + sizeWords(size) + ".");
                        }
                    }
                });
            }
        }, "bcw-share-size").start();
    }

    private static String shorten(String text, int max) {
        String t = text == null ? "" : text.trim();
        return t.length() <= max ? t : t.substring(0, max) + "...";
    }

    private static String baseName(String name) {
        String n = name == null ? "" : name.trim();
        int dot = n.lastIndexOf('.');
        if (dot > 0) n = n.substring(0, dot).trim();
        return n.isEmpty() ? "Shared file" : n;
    }

    private static byte[] readAll(MainActivity act, Uri uri,
            long capBytes) throws Exception {
        InputStream in = act.getContentResolver().openInputStream(uri);
        if (in == null) throw new Exception("no stream");
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[32768];
        int n;
        long total = 0;
        while ((n = in.read(buf)) > 0) {
            total += n;
            if (total > capBytes) {
                in.close();
                throw new Exception("too large");
            }
            bos.write(buf, 0, n);
        }
        in.close();
        return bos.toByteArray();
    }

    // ---------- Notepad / Read aloud text ----------

    /**
     * Text files open in Notepad as their raw text. Documents
     * (PDF, Word, Excel, EPUB, RTF...) open as the text extracted
     * by DocParse, never as raw file bytes. A scanned PDF has no
     * extracted text here; Document Reader OCR is the way, and
     * its Open this text in Notepad then works page by page.
     */
    private static void openInNotepad(final MainActivity act,
            final Ui.Screen screen, final Uri uri,
            final String name, final String mime, final Kind kind) {
        screen.info("Opening in Notepad, please wait");
        new Thread(new Runnable() {
            public void run() {
                try {
                    final String text;
                    if (kind == Kind.TEXT) {
                        byte[] data = readAll(act, uri,
                            4L * 1024 * 1024);
                        text = new String(data,
                            StandardCharsets.UTF_8);
                    } else {
                        text = extractText(act, uri, name, mime);
                    }
                    act.runOnUiThread(new Runnable() {
                        public void run() {
                            if (act.isFinishing()) return;
                            if (text.trim().isEmpty()) {
                                screen.err("No readable text was "
                                    + "found in " + name + ". If "
                                    + "it is a scanned document, "
                                    + "open it in Document Reader "
                                    + "first, then use Open this "
                                    + "text in Notepad there.");
                                return;
                            }
                            NativeTools2.openNotepadWithText(act,
                                baseName(name), text);
                            act.announceCurrent(name
                                + " opened in Notepad as a new "
                                + "note. It is not saved until "
                                + "you tap Save in Notepad.");
                        }
                    });
                } catch (final Exception e) {
                    act.runOnUiThread(new Runnable() {
                        public void run() {
                            if (act.isFinishing()) return;
                            screen.err("too large".equals(
                                    e.getMessage())
                                ? "That file is too large to open "
                                    + "in Notepad. For big "
                                    + "documents use Document "
                                    + "Reader."
                                : "That file could not be opened "
                                    + "in Notepad. Please try "
                                    + "Document Reader instead.");
                        }
                    });
                }
            }
        }, "bcw-share-notepad").start();
    }

    /** Extracted document text, page headings kept. */
    private static String extractText(MainActivity act, Uri uri,
            String name, String mime) throws Exception {
        byte[] data = readAll(act, uri, 60L * 1024 * 1024);
        DocParse.Doc doc = DocParse.parse(name, mime, data,
            FeatureStates.isOn(act, FeatureStates.BETTER_READING));
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < doc.pages.size(); i++) {
            DocParse.Page page = doc.pages.get(i);
            if (doc.pages.size() > 1) {
                sb.append("Page ").append(i + 1).append("\n\n");
            }
            if (!page.title.isEmpty()) {
                sb.append(page.title).append("\n\n");
            }
            for (String para : page.paragraphs) {
                // OCR placeholder pages are not real text.
                if (para.startsWith("This page will be read with OCR")) {
                    continue;
                }
                sb.append(para).append("\n\n");
            }
        }
        return sb.toString().trim();
    }

    /** File Manager entry: read this file aloud. */
    public static void openReaderAloud(MainActivity act, Uri uri,
            String name) {
        String mime = "";
        try { mime = act.getContentResolver().getType(uri); }
        catch (Exception e) { mime = ""; }
        openReaderAloud(act, null, uri, name,
            mime == null ? "" : mime);
    }

    public static void openReaderAloud(final MainActivity act,
            final Ui.Screen screen, final Uri uri,
            final String name, final String mime) {
        screen.info("Preparing reading, please wait");
        new Thread(new Runnable() {
            public void run() {
                String extracted = "";
                String error = "";
                try {
                    extracted = extractText(act, uri, name, mime);
                } catch (Exception e) {
                    error = "too large".equals(e.getMessage())
                        ? "That file is too large to read aloud "
                            + "here. For big documents use "
                            + "Document Reader."
                        : "That file could not be read aloud. "
                            + "Please try Document Reader instead.";
                }
                final String text = extracted;
                final String err = error;
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (act.isFinishing()) return;
                        if (!err.isEmpty()) {
                            screen.err(err);
                            return;
                        }
                        if (text.trim().isEmpty()) {
                            screen.err("No readable text was "
                                + "found in " + name + ". If it "
                                + "is a scanned document, open "
                                + "it in Document Reader first.");
                            return;
                        }
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return readerAloudScreen(act, name,
                                    text);
                            }
                        });
                    }
                });
            }
        }, "bcw-share-reader").start();
    }

    private static final class AloudState {
        Ui.Screen screen;
        TextToSpeech tts;
        boolean ttsReady;
        boolean ttsFailed;
        List<String> chunks = new ArrayList<String>();
        int index;
        boolean speaking;
        boolean paused;
        int speedPercent = 100;
        int generation;
    }

    private static Ui.Screen readerAloudScreen(
            final MainActivity act, final String name,
            final String fullText) {
        final AloudState st = new AloudState();
        final String text = fullText.length() > 300000
            ? fullText.substring(0, 300000) : fullText;
        st.chunks = aloudChunks(text);
        final Ui.Screen screen = new Ui.Screen(act, "Reader aloud");
        st.screen = screen;
        screen.line(name);
        screen.line("Total " + text.length() + " characters, "
            + "in total " + st.chunks.size() + " parts."
            + (fullText.length() > text.length()
                ? " Only the first part is read here; use "
                    + "Document Reader for the complete file."
                : ""));
        screen.placeStatus();
        screen.button("Read aloud", new Ui.Action() {
            public void run() { aloudStart(act, st, 0); }
        });
        screen.button("Pause reading", new Ui.Action() {
            public void run() {
                if (st.tts != null && st.speaking) {
                    st.generation++;
                    st.tts.stop();
                    st.speaking = false;
                    st.paused = true;
                    screen.announce("Paused at part "
                        + (st.index + 1) + " of "
                        + st.chunks.size() + ".");
                } else {
                    screen.info("Nothing is being read.");
                }
            }
        });
        screen.button("Resume reading", new Ui.Action() {
            public void run() {
                if (st.paused) aloudStart(act, st, st.index);
                else screen.info("Reading is not paused.");
            }
        });
        screen.button("Stop reading", new Ui.Action() {
            public void run() {
                st.generation++;
                if (st.tts != null) st.tts.stop();
                st.speaking = false;
                st.paused = false;
                st.index = 0;
                screen.announce("Reading stopped.");
            }
        });
        final Button[] speedBtn = new Button[1];
        speedBtn[0] = screen.button("Reading speed, 100 percent",
            new Ui.Action() {
                public void run() {
                    int[] speeds = {75, 100, 125, 150, 200};
                    int next = 100;
                    for (int i = 0; i < speeds.length; i++) {
                        if (speeds[i] == st.speedPercent) {
                            next = speeds[(i + 1) % speeds.length];
                            break;
                        }
                    }
                    st.speedPercent = next;
                    Ui.relabel(speedBtn[0], "Reading speed, "
                        + next + " percent");
                    screen.announce("Reading speed " + next
                        + " percent. It applies from the next "
                        + "part being read.");
                }
            });
        if (on(act, "tool:notepad")) {
            screen.button("Open this text in Notepad",
                new Ui.Action() {
                    public void run() {
                        NativeTools2.openNotepadWithText(act,
                            baseName(name), text);
                    }
                });
        }
        NativeTools.backButton(screen);
        screen.onHide = new Runnable() {
            public void run() {
                st.generation++;
                if (st.tts != null) st.tts.stop();
                st.speaking = false;
            }
        };
        initAloudTts(act, st);
        return screen;
    }

    private static List<String> aloudChunks(String text) {
        List<String> chunks = new ArrayList<String>();
        String[] sentences = text.split("(?<=[.!?\\n])\\s*");
        StringBuilder current = new StringBuilder();
        for (String sentence : sentences) {
            String s = sentence.trim();
            if (s.isEmpty()) continue;
            while (s.length() > 3000) {
                int cut = s.lastIndexOf(' ', 3000);
                if (cut < 500) cut = 3000;
                if (current.length() > 0) {
                    chunks.add(current.toString());
                    current.setLength(0);
                }
                chunks.add(s.substring(0, cut).trim());
                s = s.substring(cut).trim();
            }
            if (current.length() + s.length() > 3000
                    && current.length() > 0) {
                chunks.add(current.toString());
                current.setLength(0);
            }
            if (current.length() > 0) current.append(' ');
            current.append(s);
        }
        if (current.length() > 0) chunks.add(current.toString());
        if (chunks.isEmpty() && !text.trim().isEmpty()) {
            chunks.add(text.trim());
        }
        return chunks;
    }

    private static void initAloudTts(final MainActivity act,
            final AloudState st) {
        if (st.tts != null) return;
        st.tts = new TextToSpeech(act,
            new TextToSpeech.OnInitListener() {
                public void onInit(int status) {
                    st.ttsReady =
                        status == TextToSpeech.SUCCESS;
                    st.ttsFailed = !st.ttsReady;
                    if (st.ttsReady && st.tts != null) {
                        st.tts.setOnUtteranceProgressListener(
                            new UtteranceProgressListener() {
                                public void onStart(String id) {}
                                public void onDone(String id) {
                                    aloudChunkDone(act, st, id);
                                }
                                public void onError(String id) {
                                    aloudChunkDone(act, st, id);
                                }
                            });
                    }
                }
            });
    }

    private static void aloudStart(MainActivity act,
            AloudState st, int fromIndex) {
        if (st.ttsFailed) {
            st.screen.err("Text to speech is not available on "
                + "this phone.");
            return;
        }
        if (st.tts == null || !st.ttsReady) {
            initAloudTts(act, st);
            st.screen.info("The reading voice is still "
                + "preparing. Please wait a moment and tap "
                + "Read aloud again.");
            return;
        }
        if (st.chunks.isEmpty()) {
            st.screen.err("There is no text to read.");
            return;
        }
        st.index = Math.max(0,
            Math.min(fromIndex, st.chunks.size() - 1));
        st.paused = false;
        st.speaking = true;
        st.generation++;
        aloudSpeakChunk(st);
        st.screen.announce("Reading part " + (st.index + 1)
            + " of " + st.chunks.size() + ".");
    }

    private static void aloudSpeakChunk(AloudState st) {
        if (st.tts == null || st.index >= st.chunks.size()) return;
        st.tts.setSpeechRate(st.speedPercent / 100f);
        st.tts.speak(st.chunks.get(st.index),
            TextToSpeech.QUEUE_FLUSH, null,
            "bcw-share-aloud:" + st.generation + ":" + st.index);
    }

    private static void aloudChunkDone(final MainActivity act,
            final AloudState st, String utteranceId) {
        if (utteranceId == null) return;
        String[] parts = utteranceId.split(":");
        if (parts.length != 3) return;
        final int generation;
        final int doneIndex;
        try {
            generation = Integer.parseInt(parts[1]);
            doneIndex = Integer.parseInt(parts[2]);
        } catch (Exception e) {
            return;
        }
        act.runOnUiThread(new Runnable() {
            public void run() {
                if (generation != st.generation || !st.speaking) {
                    return;
                }
                if (doneIndex >= st.chunks.size() - 1) {
                    st.speaking = false;
                    st.paused = false;
                    st.index = 0;
                    if (act.isCurrent(st.screen)) {
                        st.screen.announce("Finished reading.");
                    }
                    return;
                }
                st.index = doneIndex + 1;
                aloudSpeakChunk(st);
            }
        });
    }

    // ---------- image details and view ----------

    private static Ui.Screen imageScreen(final MainActivity act,
            final Uri uri, final String name, final String mime) {
        final Ui.Screen screen = new Ui.Screen(act, "Image");
        screen.line(name);
        final TextView info = screen.line(
            typeWords(Kind.IMAGE, name) + ".");
        final ImageView image = new ImageView(act);
        image.setAdjustViewBounds(true);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setContentDescription("Image, " + name);
        image.setFocusable(true);
        image.setImportantForAccessibility(
            View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        image.setSoundEffectsEnabled(true);
        screen.add(image, 10);
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(act, 320));
        ip.topMargin = Ui.dp(act, 10);
        image.setLayoutParams(ip);
        new Thread(new Runnable() {
            public void run() {
                String detail = typeWords(Kind.IMAGE, name) + ".";
                long size = sizeOf(act, uri);
                if (size >= 0) {
                    detail += " Size " + sizeWords(size) + ".";
                }
                Bitmap bitmap = null;
                try {
                    BitmapFactory.Options bounds =
                        new BitmapFactory.Options();
                    bounds.inJustDecodeBounds = true;
                    InputStream in = act.getContentResolver()
                        .openInputStream(uri);
                    if (in != null) {
                        BitmapFactory.decodeStream(in, null, bounds);
                        in.close();
                    }
                    if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                        detail += " Width " + bounds.outWidth
                            + " pixels, height " + bounds.outHeight
                            + " pixels.";
                        image.setContentDescription("Image, " + name
                            + ", width " + bounds.outWidth
                            + " pixels, height "
                            + bounds.outHeight + " pixels");
                    }
                    int sample = 1;
                    while (bounds.outWidth / sample > 2048
                            || bounds.outHeight / sample > 2048) {
                        sample *= 2;
                    }
                    BitmapFactory.Options opts =
                        new BitmapFactory.Options();
                    opts.inSampleSize = sample;
                    in = act.getContentResolver()
                        .openInputStream(uri);
                    if (in != null) {
                        bitmap = BitmapFactory.decodeStream(
                            in, null, opts);
                        in.close();
                    }
                } catch (Exception ignored) {}
                final String detailText = detail;
                final Bitmap shown = bitmap;
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (act.isFinishing()) return;
                        info.setText(detailText);
                        if (shown != null) {
                            image.setImageBitmap(shown);
                        } else {
                            image.setContentDescription("Image, "
                                + name + ". This image could not "
                                + "be shown on this phone.");
                        }
                    }
                });
            }
        }, "bcw-share-image").start();
        screen.placeStatus();
        if (on(act, "public-chat")
                && on(act, FeatureStates.CHAT_FILES_PUBLIC)) {
            screen.button("Send to Public Chat", new Ui.Action() {
                public void run() {
                    List<Uri> uris = new ArrayList<Uri>();
                    uris.add(uri);
                    List<String> names = new ArrayList<String>();
                    names.add(name);
                    send(act, screen, true, uris, names);
                }
            });
        }
        if (on(act, "message-admin-team")
                && on(act, FeatureStates.CHAT_FILES_ADMINTEAM)) {
            screen.button("Send to Admin team", new Ui.Action() {
                public void run() {
                    List<Uri> uris = new ArrayList<Uri>();
                    uris.add(uri);
                    List<String> names = new ArrayList<String>();
                    names.add(name);
                    send(act, screen, false, uris, names);
                }
            });
        }
        screen.button("Share image with another app",
            new Ui.Action() {
                public void run() {
                    List<Uri> uris = new ArrayList<Uri>();
                    uris.add(uri);
                    shareFiles(act, screen, uris);
                }
            });
        NativeTools.backButton(screen);
        return screen;
    }

}
