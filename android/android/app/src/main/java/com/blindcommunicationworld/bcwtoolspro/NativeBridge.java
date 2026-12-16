package com.blindcommunicationworld.bcwtoolspro;

import android.app.Activity;
import android.content.pm.PackageManager;
import android.webkit.JavascriptInterface;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

/**
 * Generic bridge so OTA web tools can check/request any permission that
 * was pre-declared in the manifest, without a new APK.
 * JS: BCWNative.checkPermission("android.permission.CAMERA") -> "granted"|"denied"
 *     BCWNative.requestPermission("android.permission.CAMERA") (async system dialog;
 *     poll checkPermission afterwards)
 */
public final class NativeBridge {
    private final Activity activity;
    public NativeBridge(Activity activity) { this.activity = activity; }

    @JavascriptInterface
    public String checkPermission(String permission) {
        return ContextCompat.checkSelfPermission(activity, permission)
            == PackageManager.PERMISSION_GRANTED ? "granted" : "denied";
    }

    @JavascriptInterface
    public void requestPermission(String permission) {
        activity.runOnUiThread(() ->
            ActivityCompat.requestPermissions(activity, new String[]{permission}, 7001));
    }
}
