package __PACKAGE__;

import android.content.Intent;
import com.google.firebase.messaging.FirebaseMessagingService;
import com.google.firebase.messaging.RemoteMessage;
import java.util.HashMap;
import java.util.Map;

/**
 * Firebase Messaging entry point (manifest: exported=false,
 * intent-filter com.google.firebase.MESSAGING_EVENT, priority
 * -500). Thin delegate only: registration state lives in
 * PushClient, display/grouping/channels/tap routing in
 * BcwNotifications / MainActivity.
 *
 * Dormant safety: with no cached push config (push never
 * enabled by the backend) Firebase was never initialised, so
 * any intent that still reaches this service is dropped
 * quietly instead of crashing on an uninitialised FirebaseApp.
 */
public class PushService extends FirebaseMessagingService {

    @Override
    public void handleIntent(Intent intent) {
        if (!PushClient.initFromCache(this)) return;
        super.handleIntent(intent);
    }

    /** Firebase Installation ID for this phone. */
    @Override
    public void onRegistered(String fid) {
        PushClient.onRegistered(this, fid);
    }

    @Override
    public void onUnregistered(String fid) {
        PushClient.onUnregistered(this, fid);
    }

    @Override
    public void onMessageReceived(RemoteMessage message) {
        Map<String, String> data =
            new HashMap<String, String>(message.getData());
        // Backend sends data-only messages; if a notification
        // block ever arrives, fold its title/body in as fallback
        // so nothing is silently lost.
        RemoteMessage.Notification notification =
            message.getNotification();
        if (notification != null) {
            if (!data.containsKey("title")
                    && notification.getTitle() != null) {
                data.put("title", notification.getTitle());
            }
            if (!data.containsKey("body")
                    && notification.getBody() != null) {
                data.put("body", notification.getBody());
            }
        }
        PushClient.handlePushData(this, data);
    }
}
