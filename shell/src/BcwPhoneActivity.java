package __PACKAGE__;

import android.content.Intent;
import android.net.Uri;

/**
 * Standalone BCW Phone entry: default phone app, default
 * messages app, tel/call links, SMS compose links and contact
 * vcf files. Opens BCW Phone directly, without BCW login or the
 * update gate, so calls and messages always work.
 */
public class BcwPhoneActivity extends MainActivity {
    @Override protected boolean standalonePhone() { return true; }
}
