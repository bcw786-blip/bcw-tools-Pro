package com.blindcommunicationworld.bcwtoolspro;

import android.os.Bundle;
import com.getcapacitor.BridgeActivity;
import java.io.File;

public class MainActivity extends BridgeActivity {
    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // Serve OTA-downloaded web bundle if present (applied on launch,
        // never swapped mid-session). Falls back to bundled assets.
        try {
            File ota = OtaUpdater.activeBundleDir(this);
            if (ota != null && getBridge() != null) {
                getBridge().setServerBasePath(ota.getAbsolutePath());
            }
        } catch (Exception ignored) {}
        OtaUpdater.checkInBackground(this);
        try {
            if (getBridge() != null && getBridge().getWebView() != null) {
                getBridge().getWebView().addJavascriptInterface(
                    new NativeBridge(this), "BCWNative");
            }
        } catch (Exception ignored) {}
    }
}
