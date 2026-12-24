package __PACKAGE__;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;
import android.provider.Telephony;
import android.telephony.SmsMessage;

/**
 * BCW Phone SIM message receiving (default messages app) and
 * respond-via-message. New SMS is written to the inbox and a
 * notification opens BCW Phone Messages at that conversation.
 */
public class BcwSms extends BroadcastReceiver {
    @Override public void onReceive(Context ctx, Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if (Telephony.Sms.Intents.SMS_DELIVER_ACTION.equals(action)) {
            SmsMessage[] messages =
                Telephony.Sms.Intents.getMessagesFromIntent(intent);
            if (messages == null) return;
            String address = "";
            StringBuilder body = new StringBuilder();
            long date = System.currentTimeMillis();
            for (SmsMessage message : messages) {
                if (message == null) continue;
                address = message.getOriginatingAddress();
                body.append(message.getMessageBody());
                date = message.getTimestampMillis();
            }
            if (address == null) address = "";
            try {
                ContentValues values = new ContentValues();
                values.put(Telephony.Sms.ADDRESS, address);
                values.put(Telephony.Sms.BODY, body.toString());
                values.put(Telephony.Sms.DATE, date);
                values.put(Telephony.Sms.READ, 0);
                values.put(Telephony.Sms.TYPE,
                    Telephony.Sms.MESSAGE_TYPE_INBOX);
                ctx.getContentResolver().insert(
                    Telephony.Sms.Inbox.CONTENT_URI, values);
            } catch (Exception ignored) {}
            // Muted conversation: message is saved and counts
            // unread, but no notification (owner 2026-12-24).
            if (!BcwPhone.isSmsMuted(ctx, address)) {
                notifyMessage(ctx, address, body.toString());
            }
        } else if (Telephony.Sms.Intents.WAP_PUSH_DELIVER_ACTION
                .equals(action)) {
            BcwCallService.notifyPlain(ctx, "Picture message",
                "A picture message, MMS, has arrived. BCW Phone "
                    + "shows SIM text messages; open it in the phone "
                    + "messages app.");
        }
    }
    private void notifyMessage(Context ctx, String address, String body) {
        BcwCallService.ensureChannel(ctx);
        String name = BcwPhone.contactNameFor(ctx, address);
        Intent open = new Intent(ctx, BcwPhoneActivity.class);
        open.setAction(Intent.ACTION_VIEW);
        open.setData(Uri.parse("sms:" + Uri.encode(address)));
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent pending = PendingIntent.getActivity(ctx,
            address.hashCode(), open, PendingIntent.FLAG_UPDATE_CURRENT
                | PendingIntent.FLAG_IMMUTABLE);
        String channel = "phone".equals(
                BcwPhone.pref(ctx, "sms_tone", "bcw"))
            ? "bcw_sms_phone" : "bcw_sms_bcw2";
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
            ? new Notification.Builder(ctx, channel)
            : new Notification.Builder(ctx);
        builder.setSmallIcon(android.R.drawable.sym_action_chat)
            .setContentTitle(BcwPhone.identity(ctx, name, address))
            .setContentText(body)
            .setStyle(new Notification.BigTextStyle().bigText(body))
            .setContentIntent(pending)
            .setAutoCancel(true);
        NotificationManager nm = (NotificationManager)
            ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        nm.notify(address.hashCode(), builder.build());
    }

    public static class MmsReceiver extends BcwSms {}

    /** SIM message reminder (owner 2026-12-24). */
    public static class ReminderReceiver extends BroadcastReceiver {
        @Override public void onReceive(Context ctx, Intent intent) {
            if (intent == null) return;
            if (Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())
                    || Intent.ACTION_MY_PACKAGE_REPLACED.equals(
                        intent.getAction())) {
                BcwPhone.restoreSmsReminders(ctx);
                return;
            }
            String address = intent.getStringExtra("address");
            String body = intent.getStringExtra("body");
            if (address == null) address = "";
            if (body == null) body = "";
            BcwCallService.ensureChannel(ctx);
            String name = BcwPhone.contactNameFor(ctx, address);
            Intent open = new Intent(ctx, BcwPhoneActivity.class);
            open.setAction(Intent.ACTION_VIEW);
            open.setData(Uri.parse("sms:" + Uri.encode(address)));
            open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            PendingIntent pending = PendingIntent.getActivity(ctx,
                ("reminder" + address).hashCode(), open,
                PendingIntent.FLAG_UPDATE_CURRENT
                    | PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder builder =
                Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(ctx, "bcw_sms_bcw2")
                : new Notification.Builder(ctx);
            builder.setSmallIcon(android.R.drawable.sym_action_chat)
                .setContentTitle("Reminder: "
                    + BcwPhone.identity(ctx, name, address))
                .setContentText(body)
                .setStyle(new Notification.BigTextStyle()
                    .bigText(body))
                .setContentIntent(pending)
                .setAutoCancel(true);
            NotificationManager nm = (NotificationManager)
                ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            nm.notify(("reminder" + address).hashCode(),
                builder.build());
        }
    }

    /** Respond via message (required for the default SMS role). */
    public static class RespondService extends Service {
        @Override public IBinder onBind(Intent intent) { return null; }
        @Override public int onStartCommand(Intent intent, int flags,
                int startId) {
            if (intent != null && intent.getData() != null) {
                String number = intent.getData().getSchemeSpecificPart();
                String body = intent.getStringExtra(Intent.EXTRA_TEXT);
                if (number != null && body != null && !body.isEmpty()) {
                    BcwPhone.sendSms(this, Uri.decode(number), body, 0);
                }
            }
            stopSelf();
            return START_NOT_STICKY;
        }
    }
}
