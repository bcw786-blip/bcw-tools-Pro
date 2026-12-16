package __PACKAGE__;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.ConsoleMessage;
import android.webkit.GeolocationPermissions;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.List;

/**
 * Plain native shell: one Activity + WebView, no AndroidX/Capacitor/Kotlin.
 * Serves bundled web assets (or OTA-downloaded bundle) at
 * https://appassets.androidplatform.net/ via shouldInterceptRequest, which
 * gives the page a secure context for mic/camera APIs.
 * Any startup failure is shown on screen (TalkBack-readable) instead of
 * the app silently closing.
 */
public class MainActivity extends Activity {
    private static final String TAG = "BCW-SHELL";
    private static final String HOST = "appassets.androidplatform.net";
    private static final int REQ_FILE = 1001;
    private static final int REQ_PERM = 1002;
    private static final int REQ_BRIDGE_PERM = 1003;
    private static final int REQ_GEO_PERM = 1004;

    private WebView webView;
    private ValueCallback<Uri[]> fileCallback;
    private PermissionRequest pendingPermission;
    private String pendingGeoOrigin;
    private GeolocationPermissions.Callback pendingGeoCallback;
    private boolean bridgeLocationInFlight;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            start();
        } catch (Throwable t) {
            Log.e(TAG, "startup failed", t);
            showError(t);
        }
    }

    private void start() {
        webView = new WebView(this);
        // Accessibility: the WebView and its DOM must be fully traversable
        // by TalkBack/Jieshuo/CSR. No contentDescription here - that would
        // label the whole container and hide the page structure inside.
        webView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        webView.setFocusable(true);
        webView.setFocusableInTouchMode(true);
        webView.setLayoutParams(new ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setGeolocationEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setSupportZoom(false);
        webView.setWebViewClient(new ShellClient());
        webView.setWebChromeClient(new ShellChrome());
        webView.addJavascriptInterface(new NativeBridge(), "BCWNative");
        webView.setDownloadListener(new android.webkit.DownloadListener() {
            public void onDownloadStart(String url, String ua, String cd, String mime, long len) {
                openExternal(url);
            }
        });
        // Accessible updating screen while the pre-load OTA check runs.
        // Offline/slow: short timeouts inside OtaUpdater, then we load the
        // current bundle. Update found: downloaded, verified, swapped and
        // loaded in this same launch - no close/reopen needed.
        TextView updating = new TextView(this);
        updating.setText("Updating, please wait");
        updating.setTextColor(Color.BLACK);
        updating.setTextSize(20);
        updating.setPadding(40, 40, 40, 40);
        updating.setFocusable(true);
        updating.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        updating.setContentDescription("Updating, please wait");
        setContentView(updating);
        updating.announceForAccessibility("Updating, please wait");
        final Activity self = this;
        new Thread(new Runnable() {
            public void run() {
                OtaUpdater.checkBeforeLoad(self);
                runOnUiThread(new Runnable() {
                    public void run() {
                        if (isFinishing()) return;
                        setContentView(webView);
                        webView.loadUrl("https://" + HOST + "/index.html");
                    }
                });
            }
        }, "bcw-ota-preload").start();
    }

    private void showError(Throwable t) {
        try {
            StringWriter sw = new StringWriter();
            t.printStackTrace(new PrintWriter(sw));
            TextView tv = new TextView(this);
            tv.setText("BCW app could not start. Please screenshot this message and send it.\n\n" + sw);
            tv.setTextColor(Color.BLACK);
            tv.setTextSize(16);
            tv.setPadding(40, 40, 40, 40);
            tv.setFocusable(true);
            tv.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
            ScrollView scroll = new ScrollView(this);
            scroll.addView(tv);
            setContentView(scroll);
        } catch (Throwable ignored) {
            // Last resort: nothing else we can do.
        }
    }

    private void openExternal(String url) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            startActivity(i);
        } catch (Exception e) {
            Log.w(TAG, "no app for " + url, e);
        }
    }

    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) webView.goBack();
        else super.onBackPressed();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_FILE && fileCallback != null) {
            Uri[] result = null;
            if (resultCode == RESULT_OK && data != null) {
                if (data.getClipData() != null) {
                    int n = data.getClipData().getItemCount();
                    result = new Uri[n];
                    for (int i = 0; i < n; i++) result[i] = data.getClipData().getItemAt(i).getUri();
                } else if (data.getData() != null) {
                    result = new Uri[]{data.getData()};
                }
            }
            fileCallback.onReceiveValue(result);
            fileCallback = null;
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_PERM && pendingPermission != null) {
            boolean allGranted = grantResults.length > 0;
            for (int r : grantResults) if (r != PackageManager.PERMISSION_GRANTED) allGranted = false;
            if (allGranted) pendingPermission.grant(pendingPermission.getResources());
            else pendingPermission.deny();
            pendingPermission = null;
        }
        if (requestCode == REQ_BRIDGE_PERM) bridgeLocationInFlight = false;
        if ((requestCode == REQ_GEO_PERM || requestCode == REQ_BRIDGE_PERM)
                && pendingGeoCallback != null) {
            boolean granted = checkSelfPermission(
                "android.permission.ACCESS_FINE_LOCATION") == PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(
                "android.permission.ACCESS_COARSE_LOCATION") == PackageManager.PERMISSION_GRANTED;
            pendingGeoCallback.invoke(pendingGeoOrigin, granted, false);
            pendingGeoCallback = null;
            pendingGeoOrigin = null;
        }
    }

    /** JS bridge: OTA tools can check/request pre-declared permissions. */
    public class NativeBridge {
        @JavascriptInterface
        public String checkPermission(String permission) {
            return checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
                ? "granted" : "denied";
        }

        @JavascriptInterface
        public void requestPermission(final String permission) {
            runOnUiThread(new Runnable() {
                public void run() {
                    if (permission.contains("LOCATION")) bridgeLocationInFlight = true;
                    requestPermissions(new String[]{permission}, REQ_BRIDGE_PERM);
                }
            });
        }

        @JavascriptInterface
        public String shellInfo() {
            return "{\"shell\":\"native-webview\",\"versionCode\":6}";
        }
    }

    private class ShellClient extends WebViewClient {
        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            Uri url = request.getUrl();
            String scheme = url.getScheme();
            if ("https".equals(scheme) && HOST.equals(url.getHost())) return false;
            if ("data".equals(scheme) || "blob".equals(scheme) || "about".equals(scheme)) return false;
            // Everything else (YouTube, tel:, mailto:, whatsapp:, https links)
            // opens in the proper app instead of trapping the user in WebView.
            openExternal(url.toString());
            return true;
        }

        @Override
        public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            Uri url = request.getUrl();
            if (!HOST.equals(url.getHost())) return null;
            String path = url.getPath();
            if (path == null || path.equals("/")) path = "/index.html";
            String rel = path.substring(1);
            // Path traversal guard.
            if (rel.contains("..")) return notFound();
            try {
                File ota = OtaUpdater.activeBundleDir(MainActivity.this);
                if (ota != null) {
                    File f = new File(ota, rel);
                    if (f.isFile()) {
                        return new WebResourceResponse(mime(rel), "utf-8", new FileInputStream(f));
                    }
                    return notFound();
                }
                InputStream in = getAssets().open("public/" + rel);
                return new WebResourceResponse(mime(rel), "utf-8", in);
            } catch (Exception e) {
                Log.w(TAG, "asset missing: " + rel);
                return notFound();
            }
        }

        private WebResourceResponse notFound() {
            return new WebResourceResponse("text/plain", "utf-8", 404, "Not Found",
                null, new ByteArrayInputStream(new byte[0]));
        }

        @Override
        public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
            if (request.isForMainFrame()) {
                Log.e(TAG, "main frame error: " + error.getDescription());
            }
        }
    }

    private static String mime(String path) {
        String p = path.toLowerCase();
        if (p.endsWith(".html")) return "text/html";
        if (p.endsWith(".js") || p.endsWith(".mjs")) return "text/javascript";
        if (p.endsWith(".css")) return "text/css";
        if (p.endsWith(".json")) return "application/json";
        if (p.endsWith(".png")) return "image/png";
        if (p.endsWith(".jpg") || p.endsWith(".jpeg")) return "image/jpeg";
        if (p.endsWith(".svg")) return "image/svg+xml";
        if (p.endsWith(".mp3")) return "audio/mpeg";
        if (p.endsWith(".wav")) return "audio/wav";
        if (p.endsWith(".mp4")) return "video/mp4";
        if (p.endsWith(".woff2")) return "font/woff2";
        if (p.endsWith(".txt") || p.endsWith(".md")) return "text/plain";
        return "application/octet-stream";
    }

    private class ShellChrome extends WebChromeClient {
        @Override
        public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                         FileChooserParams params) {
            if (fileCallback != null) fileCallback.onReceiveValue(null);
            fileCallback = callback;
            try {
                Intent intent = params.createIntent();
                startActivityForResult(intent, REQ_FILE);
                return true;
            } catch (Exception e) {
                fileCallback = null;
                return false;
            }
        }

        @Override
        public void onGeolocationPermissionsShowPrompt(String origin,
                GeolocationPermissions.Callback callback) {
            // The app explains first and asks once. If Android permission
            // is not granted yet, ask now and hold the WebView callback
            // until the user answers, instead of denying immediately
            // (which made GPS fail even when the user tapped Allow).
            boolean granted = checkSelfPermission(
                "android.permission.ACCESS_FINE_LOCATION") == PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(
                "android.permission.ACCESS_COARSE_LOCATION") == PackageManager.PERMISSION_GRANTED;
            if (granted) {
                callback.invoke(origin, true, false);
            } else {
                pendingGeoOrigin = origin;
                pendingGeoCallback = callback;
                if (!bridgeLocationInFlight) {
                    requestPermissions(new String[]{
                        "android.permission.ACCESS_FINE_LOCATION",
                        "android.permission.ACCESS_COARSE_LOCATION"}, REQ_GEO_PERM);
                }
                // else: the bridge permission dialog is already showing;
                // its result resolves this callback in
                // onRequestPermissionsResult.
            }
        }

        @Override
        public void onPermissionRequest(final PermissionRequest request) {
            // Map WebView resources (mic/camera) to Android runtime permissions.
            List<String> needed = new ArrayList<String>();
            for (String res : request.getResources()) {
                if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(res)
                        && checkSelfPermission("android.permission.RECORD_AUDIO")
                           != PackageManager.PERMISSION_GRANTED) {
                    needed.add("android.permission.RECORD_AUDIO");
                }
                if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(res)
                        && checkSelfPermission("android.permission.CAMERA")
                           != PackageManager.PERMISSION_GRANTED) {
                    needed.add("android.permission.CAMERA");
                }
            }
            if (needed.isEmpty()) {
                request.grant(request.getResources());
            } else {
                pendingPermission = request;
                requestPermissions(needed.toArray(new String[0]), REQ_PERM);
            }
        }

        @Override
        public boolean onConsoleMessage(ConsoleMessage msg) {
            Log.d(TAG, "JS: " + msg.message());
            return true;
        }
    }
}
