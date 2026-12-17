package __PACKAGE__;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;
import java.security.MessageDigest;

/**
 * Signature / tamper check (owner code-protection requirement).
 * The original app is signed with the owner's key; if the APK was
 * modified and re-signed with a different key (APK editor/mod), the
 * signing certificate hash will not match and the app refuses to run
 * with a plain message. The normal original app never triggers this.
 * Honest limit: this cannot stop someone opening the file on a PC;
 * combined with R8 obfuscation the code inside is garbled, and a
 * modified copy will not run.
 */
public final class TamperCheck {
    private TamperCheck() {}

    // SHA-256 of the owner's signing certificate, split so it is not
    // one plain readable string.
    private static final String[] PARTS = {
        "092c1818", "7714db8a", "d8509e11", "60760c58",
        "03dde44a", "cce285a4", "a2ebda91", "014ae426",
    };

    public static boolean isOriginal(Context ctx) {
        try {
            PackageManager pm = ctx.getPackageManager();
            Signature[] sigs;
            if (Build.VERSION.SDK_INT >= 28) {
                PackageInfo info = pm.getPackageInfo(ctx.getPackageName(),
                    PackageManager.GET_SIGNING_CERTIFICATES);
                if (info.signingInfo == null) return false;
                sigs = info.signingInfo.hasMultipleSigners()
                    ? info.signingInfo.getApkContentsSigners()
                    : info.signingInfo.getSigningCertificateHistory();
            } else {
                @SuppressWarnings("deprecation")
                PackageInfo info = pm.getPackageInfo(ctx.getPackageName(),
                    PackageManager.GET_SIGNATURES);
                sigs = info.signatures;
            }
            if (sigs == null || sigs.length == 0) return false;
            StringBuilder expected = new StringBuilder();
            for (String part : PARTS) expected.append(part);
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            for (Signature sig : sigs) {
                byte[] digest = md.digest(sig.toByteArray());
                StringBuilder hex = new StringBuilder();
                for (byte b : digest) hex.append(String.format("%02x", b));
                if (expected.toString().equals(hex.toString())) return true;
            }
            return false;
        } catch (Exception e) {
            // Never lock the owner out on a check error: only a clear
            // certificate mismatch refuses.
            return true;
        }
    }
}
