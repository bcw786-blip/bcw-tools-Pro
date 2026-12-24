package __PACKAGE__;

import android.app.Application;

/**
 * Application entry point. Its only job is dormant push setup:
 * if a push config was previously fetched from the backend and
 * cached on this phone, Firebase is initialised by hand from
 * that cache so PushService can handle an incoming message in
 * a fresh process. With no cached config (push never enabled)
 * this does nothing and Firebase stays dormant; fetching the
 * config and registering happen later, after login, in
 * PushClient.register.
 */
public class BcwApplication extends Application {

    @Override
    public void onCreate() {
        super.onCreate();
        ApiClient.warmCacheKey();
        try {
            PushClient.initFromCache(this);
        } catch (Throwable ignored) {
            // Push setup must never break app start; the periodic
            // checks remain the fallback.
        }
    }
}
