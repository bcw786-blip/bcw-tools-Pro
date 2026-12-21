package __PACKAGE__;

import android.content.ContentValues;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.text.InputType;
import android.view.ViewGroup;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URLEncoder;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Submit your development (owner order 2026-12-21, held bundle).
 * A developer admin holding the submitDevelopment right sends a
 * feature/code package for Owner review. Nothing submitted runs
 * in the live app or on the server; approval only accepts it for
 * review. The Owner downloads the exact file to have it checked
 * and adapted to BCW's structure before anything is built in.
 * Preview is a sandbox: HTML in an isolated WebView with no
 * bridge, no file/content access and every network request
 * blocked; other code is shown as plain text only.
 */
public final class Development {
    private Development() {}

    public static final String RIGHT = "submitDevelopment";
    private static final long MAX_READ_BYTES = 5L * 1024 * 1024;

    public static boolean visible(MainActivity act) {
        return ApiClient.isAdmin() && ApiClient.can(act, RIGHT);
    }
    private static boolean owner(MainActivity act) {
        return "owner".equals(ApiClient.pref(act, "bcw_admin_role"));
    }
    private static int dp(MainActivity act, int value) {
        return Math.round(value
            * act.getResources().getDisplayMetrics().density);
    }
    private static String statusWords(String status) {
        if ("draft".equals(status)) return "Draft, not submitted";
        if ("pending".equals(status)) return "Waiting for Owner review";
        if ("approved_for_review".equals(status)) {
            return "Accepted for review only, not live";
        }
        if ("rejected".equals(status)) return "Rejected";
        return status;
    }
    private static String sizeWords(long size) {
        if (size >= 1024 * 1024) {
            return String.format(Locale.ENGLISH, "%.1f MB",
                size / (1024.0 * 1024.0));
        }
        return Math.max(1, size / 1024) + " KB";
    }

    public static Ui.Screen hub(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act,
            "Submit your development");
        screen.line("Send a feature or code package for the Owner "
            + "to review. Nothing you submit runs in the live app "
            + "or on the server, and approval never makes it live "
            + "by itself. The Owner downloads it, has it checked "
            + "and adapted to BCW's structure first.");
        screen.line("Coding tool: write code, keep your own "
            + "private projects and files, run and test in a "
            + "sandbox, and submit to the Owner when ready. The "
            + "tool opens from BCW hosting, not from inside this "
            + "app, and only for admins with this right. Your "
            + "work is private to you; there is no download or "
            + "export in the tool.");
        screen.button("Open coding tool from hosting",
            new Ui.Action() {
                public void run() { openCodingTool(act, screen); }
            });
        screen.button("Start a new development submission",
            new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return Development.create(act);
                        }
                    });
                }
            });
        screen.subheading(owner(act)
            ? "All development submissions"
            : "My development submissions");
        final LinearLayout body = new LinearLayout(act);
        body.setOrientation(LinearLayout.VERTICAL);
        screen.add(body);
        screen.placeStatus();
        ApiClient.get(act, "/api/admin/development", true,
            new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    if (!act.isCurrent(screen)) return;
                    body.removeAllViews();
                    JSONArray list = ApiClient.arr(data,
                        "submissions");
                    if (list.length() == 0) {
                        screen.line("No development submissions yet.");
                        return;
                    }
                    for (int i = 0; i < list.length(); i++) {
                        final JSONObject s = list.optJSONObject(i);
                        if (s == null) continue;
                        String label = ApiClient.s(s, "title")
                            + ", " + statusWords(
                                ApiClient.s(s, "status"));
                        String risk = ApiClient.s(s, "risk");
                        if (!risk.isEmpty()) {
                            label += ", scan risk " + risk;
                        }
                        label += ", total "
                            + ApiClient.arr(s, "files").length()
                            + " files";
                        if (owner(act)) {
                            label += ", by "
                                + ApiClient.s(s, "submittedBy");
                        }
                        screen.buttonIn(body, label, 0,
                            new Ui.Action() {
                                public void run() {
                                    act.navShow(new Ui.Factory() {
                                        public Ui.Screen create() {
                                            return detail(act,
                                                ApiClient.s(s, "id"));
                                        }
                                    });
                                }
                            });
                    }
                }
                public void onError(ApiClient.ApiException e) {
                    if (act.isCurrent(screen)) {
                        screen.err(e.getMessage());
                    }
                }
            });
        return screen;
    }

    private static Ui.Screen create(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act,
            "New development submission");
        screen.line("Write what you made and what access it "
            + "needs. Declare every permission, internet address "
            + "and kind of data honestly; the security scan "
            + "compares your words with the code.");
        final EditText title = screen.field("Feature name",
            InputType.TYPE_CLASS_TEXT);
        final EditText description = screen.field(
            "What does it do", Ui.INPUT_MULTILINE);
        final EditText access = screen.field(
            "Access it needs: permissions, internet, data",
            Ui.INPUT_MULTILINE,
            "For example: no permission, no internet, no member "
            + "data. Or name each one it truly needs.");
        screen.placeStatus();
        final Button[] start = new Button[1];
        start[0] = screen.button(
            "Start submission and add code files",
            new Ui.Action() {
                public void run() {
                    String t = title.getText().toString().trim();
                    String d = description.getText().toString()
                        .trim();
                    if (t.isEmpty() || d.isEmpty()) {
                        screen.err("Write the feature name and "
                            + "what it does first.");
                        return;
                    }
                    screen.busy(start[0], true);
                    ApiClient.post(act, "/api/admin/development",
                        ApiClient.body("title", t,
                            "description", d,
                            "requestedAccess", access.getText()
                                .toString().trim()),
                        new ApiClient.Callback() {
                            public void onOk(JSONObject data) {
                                final String id = ApiClient.s(
                                    ApiClient.obj(data,
                                        "submission"), "id");
                                act.replaceCurrent(detail(act, id));
                                act.announceCurrent(ApiClient.s(data,
                                    "message"));
                            }
                            public void onError(
                                    ApiClient.ApiException e) {
                                screen.busy(start[0], false);
                                screen.err(e.getMessage());
                            }
                        });
                }
            });
        return screen;
    }

    public static Ui.Screen detail(final MainActivity act,
            final String id) {
        final Ui.Screen screen = new Ui.Screen(act,
            "Development submission");
        final LinearLayout body = new LinearLayout(act);
        body.setOrientation(LinearLayout.VERTICAL);
        screen.add(body);
        screen.placeStatus();
        ApiClient.get(act, "/api/admin/development/" + id, true,
            new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    if (!act.isCurrent(screen)) return;
                    paint(act, screen, body,
                        ApiClient.obj(data, "submission"));
                }
                public void onError(ApiClient.ApiException e) {
                    if (act.isCurrent(screen)) {
                        screen.err(e.getMessage());
                    }
                }
            });
        return screen;
    }

    private static void paint(final MainActivity act,
            final Ui.Screen screen, LinearLayout body,
            final JSONObject s) {
        body.removeAllViews();
        final String id = ApiClient.s(s, "id");
        final String status = ApiClient.s(s, "status");
        addLine(act, body, "Feature: " + ApiClient.s(s, "title"));
        addLine(act, body, "Status: " + statusWords(status));
        addLine(act, body, "Submitted by: "
            + ApiClient.s(s, "submittedBy"));
        addLine(act, body, "What it does: "
            + ApiClient.s(s, "description"));
        String access = ApiClient.s(s, "requestedAccess");
        addLine(act, body, "Access declared by developer: "
            + (access.isEmpty() ? "none declared" : access));
        String note = ApiClient.s(s, "ownerNote");
        if (!note.isEmpty()) {
            addLine(act, body, "Owner note: " + note);
        }
        addLine(act, body, ApiClient.s(s, "note"));

        JSONArray files = ApiClient.arr(s, "files");
        addSub(act, body, "Files, total " + files.length());
        for (int i = 0; i < files.length(); i++) {
            final JSONObject f = files.optJSONObject(i);
            if (f == null) continue;
            addLine(act, body, "File: " + ApiClient.s(f, "name")
                + ", " + sizeWords(f.optLong("sizeBytes", 0))
                + ", fingerprint "
                + ApiClient.s(f, "sha256"));
            if (ApiClient.b(f, "previewable")) {
                screen.buttonIn(body,
                    "Sandbox preview, " + ApiClient.s(f, "name"),
                    0, new Ui.Action() {
                        public void run() {
                            act.navShow(new Ui.Factory() {
                                public Ui.Screen create() {
                                    return preview(act, id,
                                        ApiClient.s(f, "id"),
                                        ApiClient.s(f, "name"));
                                }
                            });
                        }
                    });
            }
            if (owner(act)) {
                screen.buttonIn(body,
                    "Download for checking, "
                    + ApiClient.s(f, "name"), 0,
                    new Ui.Action() {
                        public void run() {
                            download(act, screen, id, f);
                        }
                    });
            }
        }
        if (files.length() == 0) {
            addLine(act, body, "No files added yet.");
        }

        JSONObject scan = ApiClient.obj(s, "scan");
        if (scan.length() > 0) {
            addSub(act, body, "Security scan, risk "
                + ApiClient.s(scan, "risk"));
            JSONArray findings = ApiClient.arr(scan, "findings");
            if (findings.length() == 0) {
                addLine(act, body, "No dangerous pattern was "
                    + "found by the static scan. That does not "
                    + "prove the package is clean.");
            }
            for (int i = 0; i < findings.length(); i++) {
                JSONObject x = findings.optJSONObject(i);
                if (x == null) continue;
                String where = ApiClient.s(x, "where");
                addLine(act, body,
                    ApiClient.s(x, "severity") + " risk: "
                    + ApiClient.s(x, "label")
                    + (where.isEmpty() ? "" : ", in " + where));
            }
            JSONArray perms = ApiClient.arr(scan, "permissions");
            for (int i = 0; i < perms.length(); i++) {
                addLine(act, body, "Android permission used: "
                    + perms.optString(i));
            }
            JSONArray urls = ApiClient.arr(scan, "urls");
            for (int i = 0; i < urls.length(); i++) {
                addLine(act, body, "Internet address in code: "
                    + urls.optString(i));
            }
            JSONArray reports = ApiClient.arr(scan, "files");
            for (int i = 0; i < reports.length(); i++) {
                JSONObject r = reports.optJSONObject(i);
                if (r == null) continue;
                JSONArray entries = ApiClient.arr(r, "entries");
                for (int j = 0; j < entries.length(); j++) {
                    JSONObject e = entries.optJSONObject(j);
                    if (e == null) continue;
                    addLine(act, body, "Inside "
                        + ApiClient.s(r, "name") + ": "
                        + ApiClient.s(e, "name") + ", "
                        + sizeWords(e.optLong("sizeBytes", 0)));
                }
            }
            addLine(act, body, ApiClient.s(scan, "limits"));
        }

        if ("draft".equals(status)) {
            screen.buttonIn(body, "Add a code file", 0,
                new Ui.Action() {
                    public void run() { addFile(act, screen, id); }
                });
            screen.buttonIn(body,
                "Submit for Owner review and security scan", 0,
                new Ui.Action() {
                    public void run() {
                        screen.info("Scanning and submitting. "
                            + "Please wait.");
                        ApiClient.post(act,
                            "/api/admin/development/" + id
                            + "/submit", new JSONObject(),
                            new ApiClient.Callback() {
                                public void onOk(JSONObject data) {
                                    act.replaceCurrent(
                                        detail(act, id));
                                    act.announceCurrent(
                                        ApiClient.s(data,
                                            "message"));
                                }
                                public void onError(
                                        ApiClient.ApiException e) {
                                    screen.err(e.getMessage());
                                }
                            });
                    }
                });
        }
        if (owner(act) && "pending".equals(status)) {
            addSub(act, body, "Owner decision");
            addLine(act, body, "Accepting only accepts this for "
                + "review. It does not run, install or publish "
                + "anything, and it does not go to the live app "
                + "or server.");
            final EditText noteField = new EditText(act);
            noteField.setInputType(Ui.INPUT_MULTILINE);
            noteField.setMinLines(2);
            noteField.setContentDescription(
                "Note for the developer, optional");
            body.addView(noteField, matchWrap(act));
            screen.buttonIn(body,
                "Accept for review only, "
                + ApiClient.s(s, "title"), 0,
                new Ui.Action() {
                    public void run() {
                        decide(act, screen, id, true,
                            noteField.getText().toString());
                    }
                });
            screen.buttonIn(body,
                "Reject submission, " + ApiClient.s(s, "title"),
                0, new Ui.Action() {
                    public void run() {
                        decide(act, screen, id, false,
                            noteField.getText().toString());
                    }
                });
        }
        if (owner(act)
                || !"approved_for_review".equals(status)) {
            screen.buttonIn(body,
                "Delete submission and its files, "
                + ApiClient.s(s, "title"), 0,
                new Ui.Action() {
                    public void run() {
                        confirmDelete(act, screen, id, s);
                    }
                });
        }
    }

    private static LinearLayout.LayoutParams matchWrap(
            MainActivity act) {
        LinearLayout.LayoutParams p =
            new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(act, 12);
        return p;
    }
    private static void addLine(MainActivity act,
            LinearLayout body, String text) {
        android.widget.TextView tv = Ui.lineText(act, text);
        body.addView(tv, matchWrap(act));
    }
    private static void addSub(MainActivity act,
            LinearLayout body, String text) {
        android.widget.TextView tv = Ui.headingText(act, text, 20);
        body.addView(tv, matchWrap(act));
    }

    private static void decide(final MainActivity act,
            final Ui.Screen screen, final String id,
            boolean approve, String note) {
        ApiClient.post(act, "/api/admin/development/" + id
            + (approve ? "/approve" : "/reject"),
            ApiClient.body("note", note == null ? "" : note.trim()),
            new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    act.replaceCurrent(detail(act, id));
                    act.announceCurrent(ApiClient.s(data, "message"));
                }
                public void onError(ApiClient.ApiException e) {
                    screen.err(e.getMessage());
                }
            });
    }

    private static void confirmDelete(final MainActivity act,
            final Ui.Screen screen, final String id,
            JSONObject s) {
        final Ui.Screen confirm = new Ui.Screen(act,
            "Delete development submission");
        confirm.line("Delete " + ApiClient.s(s, "title")
            + " and all its submitted files? This cannot be "
            + "undone.");
        confirm.placeStatus();
        confirm.button("Yes, delete submission and files",
            new Ui.Action() {
                public void run() {
                    ApiClient.post(act,
                        "/api/admin/development/" + id + "/delete",
                        new JSONObject(),
                        new ApiClient.Callback() {
                            public void onOk(JSONObject data) {
                                act.replaceCurrent(hub(act));
                                act.announceCurrent(ApiClient.s(
                                    data, "message"));
                            }
                            public void onError(
                                    ApiClient.ApiException e) {
                                confirm.err(e.getMessage());
                            }
                        });
                }
            });
        confirm.button("Back, do not delete", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        act.navShowScreen(confirm);
    }

    private static void addFile(final MainActivity act,
            final Ui.Screen screen, final String id) {
        act.pickFile(new String[]{"*/*"},
            new MainActivity.UriCallback() {
                public void run(final Uri uri) {
                    if (uri == null) return;
                    screen.info("Adding file. Please wait.");
                    new Thread(new Runnable() {
                        public void run() {
                            try {
                                String name = Attachments
                                    .displayName(act, uri);
                                byte[] bytes = readCapped(act, uri);
                                Map<String, String> headers =
                                    new HashMap<String, String>();
                                headers.put("X-BCW-File-Name",
                                    URLEncoder.encode(name, "UTF-8")
                                        .replace("+", "%20"));
                                ApiClient.postBytes(act,
                                    "/api/admin/development/" + id
                                    + "/files?name="
                                    + URLEncoder.encode(name,
                                        "UTF-8"),
                                    bytes,
                                    "application/octet-stream",
                                    headers,
                                    new ApiClient.Callback() {
                                        public void onOk(
                                                JSONObject data) {
                                            act.replaceCurrent(
                                                detail(act, id));
                                            act.announceCurrent(
                                                ApiClient.s(data,
                                                    "message"));
                                        }
                                        public void onError(
                                                ApiClient.ApiException e) {
                                            screen.err(
                                                e.getMessage());
                                        }
                                    });
                            } catch (final Exception e) {
                                act.runOnUiThread(new Runnable() {
                                    public void run() {
                                        screen.err(e.getMessage()
                                            == null
                                            ? "The file could not "
                                              + "be read."
                                            : e.getMessage());
                                    }
                                });
                            }
                        }
                    }, "bcw-dev-upload").start();
                }
            });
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
                    throw new Exception("One file can be at most "
                        + "5 MB here. Send a smaller package.");
                }
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } finally {
            in.close();
        }
    }

    private static Ui.Screen preview(final MainActivity act,
            String id, String fileId, final String name) {
        final Ui.Screen screen = new Ui.Screen(act,
            "Sandbox preview");
        screen.line("Preview of " + name + ". This is isolated: "
            + "no BCW account, member data, secrets or internet "
            + "access, and nothing is installed or made live. "
            + "Use Back to leave the preview.");
        final LinearLayout body = new LinearLayout(act);
        body.setOrientation(LinearLayout.VERTICAL);
        screen.add(body);
        screen.placeStatus();
        ApiClient.get(act, "/api/admin/development/" + id
            + "/files/" + fileId + "/preview", true,
            new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    if (!act.isCurrent(screen)) return;
                    String text = ApiClient.s(data, "text");
                    if ("html".equals(ApiClient.s(data, "kind"))) {
                        WebView web = new WebView(act);
                        WebSettings ws = web.getSettings();
                        ws.setJavaScriptEnabled(true);
                        ws.setDomStorageEnabled(false);
                        ws.setDatabaseEnabled(false);
                        ws.setAllowFileAccess(false);
                        ws.setAllowContentAccess(false);
                        ws.setAllowFileAccessFromFileURLs(false);
                        ws.setAllowUniversalAccessFromFileURLs(
                            false);
                        ws.setMixedContentMode(WebSettings
                            .MIXED_CONTENT_NEVER_ALLOW);
                        if (Build.VERSION.SDK_INT >= 26) {
                            ws.setSafeBrowsingEnabled(true);
                        }
                        web.setWebViewClient(new WebViewClient() {
                            @Override
                            public WebResourceResponse
                                    shouldInterceptRequest(
                                        WebView view,
                                        WebResourceRequest request) {
                                String scheme = request.getUrl()
                                    .getScheme();
                                if ("data".equals(scheme)
                                        || "about".equals(scheme)) {
                                    return null;
                                }
                                return new WebResourceResponse(
                                    "text/plain", "UTF-8",
                                    new ByteArrayInputStream(
                                        new byte[0]));
                            }
                            @Override
                            public boolean shouldOverrideUrlLoading(
                                    WebView view,
                                    WebResourceRequest request) {
                                return true;
                            }
                        });
                        web.setContentDescription(
                            "Sandbox preview of " + name);
                        web.setMinimumHeight(dp(act, 420));
                        body.addView(web, matchWrap(act));
                        web.loadDataWithBaseURL(null, text,
                            "text/html", "UTF-8", null);
                        screen.onHide = new Runnable() {
                            public void run() {
                                try {
                                    web.stopLoading();
                                    web.destroy();
                                } catch (Exception ignored) {}
                            }
                        };
                    } else {
                        // Plain-text code preview, in swipeable
                        // chunks; code is never executed here.
                        int chunk = 3000;
                        if (text.isEmpty()) {
                            addLine(act, body, "File is empty.");
                        }
                        for (int i = 0; i < text.length()
                                && i < chunk * 40; i += chunk) {
                            addLine(act, body, text.substring(i,
                                Math.min(text.length(),
                                    i + chunk)));
                        }
                    }
                }
                public void onError(ApiClient.ApiException e) {
                    if (act.isCurrent(screen)) {
                        screen.err(e.getMessage());
                    }
                }
            });
        return screen;
    }

    private static void download(final MainActivity act,
            final Ui.Screen screen, String id, JSONObject f) {
        final String name = ApiClient.s(f, "name");
        screen.info("Downloading " + name + " for checking. "
            + "Please wait.");
        ApiClient.getBytes(act, "/api/admin/development/" + id
            + "/files/" + ApiClient.s(f, "id") + "/download",
            new ApiClient.BytesCallback() {
                public void onOk(final byte[] bytes) {
                    new Thread(new Runnable() {
                        public void run() {
                            try {
                                saveToDownloads(act, name, bytes);
                                act.runOnUiThread(new Runnable() {
                                    public void run() {
                                        screen.ok("Saved to "
                                            + "Downloads: " + name
                                            + ". You can share "
                                            + "this exact file for "
                                            + "checking. Do not "
                                            + "install or run it "
                                            + "before checking.");
                                    }
                                });
                            } catch (final Exception e) {
                                act.runOnUiThread(new Runnable() {
                                    public void run() {
                                        screen.err("The file "
                                            + "could not be saved "
                                            + "to Downloads.");
                                    }
                                });
                            }
                        }
                    }, "bcw-dev-download").start();
                }
                public void onError(ApiClient.ApiException e) {
                    screen.err(e.getMessage());
                }
            });
    }

    private static void saveToDownloads(MainActivity act,
            String fileName, byte[] bytes) throws Exception {
        String safe = fileName == null || fileName.isEmpty()
            ? "submission-file"
            : fileName.replaceAll("[\\\\/]", "_");
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, safe);
            values.put(MediaStore.MediaColumns.MIME_TYPE,
                "application/octet-stream");
            values.put(MediaStore.MediaColumns.RELATIVE_PATH,
                Environment.DIRECTORY_DOWNLOADS);
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri uri = act.getContentResolver().insert(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri == null) throw new Exception("no uri");
            OutputStream os = act.getContentResolver()
                .openOutputStream(uri);
            if (os == null) throw new Exception("no stream");
            os.write(bytes);
            os.close();
            ContentValues done = new ContentValues();
            done.put(MediaStore.MediaColumns.IS_PENDING, 0);
            act.getContentResolver().update(uri, done, null, null);
            return;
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
    }

    /** Open the hosted coding tool. The server issues a
     *  one-time opening code (Admin auth + right checked there);
     *  it travels in the URL fragment to the hosted page, which
     *  exchanges it for a session that only opens this admin's
     *  own workspace. No bridge is added to the WebView, so the
     *  page cannot reach the app, its token or its data. */
    private static void openCodingTool(final MainActivity act,
            final Ui.Screen screen) {
        screen.info("Opening the coding tool from hosting. "
            + "Please wait.");
        ApiClient.post(act,
            "/api/admin/development/tool-session",
            new JSONObject(), new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    String code = ApiClient.s(data, "code");
                    String path = ApiClient.s(data, "path");
                    if (code.isEmpty()) {
                        screen.err("The coding tool could not "
                            + "open. Please try again.");
                        return;
                    }
                    act.navShowScreen(codingToolScreen(act,
                        ApiClient.BASE + path + "#" + code));
                }
                public void onError(ApiClient.ApiException e) {
                    screen.err(e.getMessage());
                }
            });
    }

    private static Ui.Screen codingToolScreen(
            final MainActivity act, String url) {
        final Ui.Screen screen = new Ui.Screen(act, "Coding tool");
        screen.line("This tool is loaded from BCW hosting. "
            + "Your workspace is private to you. Use Back to "
            + "return to Submit your development.");
        final WebView web = new WebView(act);
        WebSettings ws = web.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setAllowFileAccess(false);
        ws.setAllowContentAccess(false);
        ws.setAllowFileAccessFromFileURLs(false);
        ws.setAllowUniversalAccessFromFileURLs(false);
        ws.setMixedContentMode(
            WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        if (Build.VERSION.SDK_INT >= 26) {
            ws.setSafeBrowsingEnabled(true);
        }
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(
                    WebView view, WebResourceRequest request) {
                String target = request.getUrl().toString();
                // Only BCW hosting stays in this WebView; the
                // sandbox preview inside the page is a frame,
                // not a top-level navigation.
                return !target.startsWith(ApiClient.BASE);
            }
        });
        web.setContentDescription("BCW Coding Tool, loaded "
            + "from hosting");
        web.setMinimumHeight(dp(act, 520));
        screen.add(web);
        screen.onHide = new Runnable() {
            public void run() {
                try {
                    web.stopLoading();
                    web.destroy();
                } catch (Exception ignored) {}
            }
        };
        web.loadUrl(url);
        return screen;
    }
}
