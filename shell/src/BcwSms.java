package __PACKAGE__;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.RemoteInput;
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
            long rowId = -1;
            boolean insideChat = address.equals(
                BcwPhone.openSmsAddress);
            try {
                ContentValues values = new ContentValues();
                values.put(Telephony.Sms.ADDRESS, address);
                values.put(Telephony.Sms.BODY, body.toString());
                values.put(Telephony.Sms.DATE, date);
                values.put(Telephony.Sms.READ, insideChat ? 1 : 0);
                values.put(Telephony.Sms.TYPE,
                    Telephony.Sms.MESSAGE_TYPE_INBOX);
                Uri inserted = ctx.getContentResolver().insert(
                    Telephony.Sms.Inbox.CONTENT_URI, values);
                if (inserted != null) {
                    try {
                        rowId = Long.parseLong(
                            inserted.getLastPathSegment());
                    } catch (Exception ignored) {}
                }
            } catch (Exception ignored) {}
            // Muted conversation, or already inside that chat:
            // message is saved, but no popup/notification
            // (owner 2026-12-24).
            if (!insideChat && !BcwPhone.isSmsMuted(ctx, address)) {
                notifyMessage(ctx, address, body.toString(), rowId,
                    date);
            }
        } else if (Telephony.Sms.Intents.WAP_PUSH_DELIVER_ACTION
                .equals(action)) {
            BcwCallService.notifyPlain(ctx, "Picture message",
                "A picture message, MMS, has arrived. BCW Phone "
                    + "shows SIM text messages; open it in the phone "
                    + "messages app.");
        }
    }
    private static final String GROUP_SMS = "bcw_group_sms";
    private static final int SUMMARY_ID = 770001;
    public static final String ACTION_SMS =
        "bcw.action.SMS_NOTIFICATION";
    // address -> notification ids shown, so opening the
    // conversation clears exactly its notifications.
    private static final java.util.Map<String,
        java.util.List<Integer>> SHOWN =
        new java.util.HashMap<String, java.util.List<Integer>>();

    static int notifId(String address, long rowId, long date,
                       String body) {
        String key = address + "/" + (rowId > 0
            ? String.valueOf(rowId)
            : date + "/" + body.hashCode());
        return 700000 + (Math.abs(key.hashCode()) % 90000);
    }

    public static void clearForAddress(Context ctx, String address) {
        java.util.List<Integer> ids;
        synchronized (SHOWN) { ids = SHOWN.remove(address); }
        try {
            NotificationManager nm = (NotificationManager)
                ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (ids != null) {
                for (Integer id : ids) nm.cancel(id.intValue());
            }
            nm.cancel(address.hashCode());
            boolean any;
            synchronized (SHOWN) { any = !SHOWN.isEmpty(); }
            if (!any) nm.cancel(SUMMARY_ID);
        } catch (Exception ignored) {}
    }

    private PendingIntent actionIntent(Context ctx, String action,
            String address, long rowId, int notifId) {
        Intent intent = new Intent(ctx, ActionReceiver.class);
        intent.setAction(ACTION_SMS);
        intent.setData(Uri.parse("bcw://sms/" + action + "/"
            + notifId));
        intent.putExtra("act", action);
        intent.putExtra("address", address);
        intent.putExtra("rowId", rowId);
        intent.putExtra("notifId", notifId);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if ("reply".equals(action)) {
            flags |= PendingIntent.FLAG_MUTABLE;
        } else {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        return PendingIntent.getBroadcast(ctx,
            notifId * 10 + action.hashCode() % 10, intent, flags);
    }

    /**
     * One notification per message (owner 2026-12-24, like
     * Samsung): several messages stay separate, each expandable
     * with Reply, Mark as read and Delete. The channel is HIGH,
     * so a small heads-up popup shows at the top for a few
     * seconds; tapping opens that conversation. No extra
     * options in the popup itself beyond these actions.
     */
    private void notifyMessage(Context ctx, String address,
                               String body, long rowId, long date) {
        BcwCallService.ensureChannel(ctx);
        String name = BcwPhone.contactNameFor(ctx, address);
        Intent open = new Intent(ctx, BcwPhoneActivity.class);
        open.setAction(Intent.ACTION_VIEW);
        open.setData(Uri.parse("sms:" + Uri.encode(address)));
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        int id = notifId(address, rowId, date, body);
        PendingIntent pending = PendingIntent.getActivity(ctx,
            id, open, PendingIntent.FLAG_UPDATE_CURRENT
                | PendingIntent.FLAG_IMMUTABLE);
        String channel = "phone".equals(
                BcwPhone.pref(ctx, "sms_tone", "bcw"))
            ? "bcw_sms_phone" : "bcw_sms_bcw2";
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
            ? new Notification.Builder(ctx, channel)
            : new Notification.Builder(ctx);
        RemoteInput replyInput = new RemoteInput.Builder("reply_text")
            .setLabel("Reply").build();
        builder.setSmallIcon(android.R.drawable.sym_action_chat)
            .setContentTitle(BcwPhone.identity(ctx, name, address))
            .setContentText(body)
            .setStyle(new Notification.BigTextStyle().bigText(body))
            .setGroup(GROUP_SMS)
            .setContentIntent(pending)
            .setAutoCancel(true)
            .addAction(new Notification.Action.Builder(
                    android.R.drawable.ic_menu_send, "Reply",
                    actionIntent(ctx, "reply", address, rowId, id))
                .addRemoteInput(replyInput).build())
            .addAction(android.R.drawable.ic_menu_view,
                "Mark as read",
                actionIntent(ctx, "read", address, rowId, id))
            .addAction(android.R.drawable.ic_menu_delete, "Delete",
                actionIntent(ctx, "delete", address, rowId, id));
        NotificationManager nm = (NotificationManager)
            ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        nm.notify(id, builder.build());
        synchronized (SHOWN) {
            java.util.List<Integer> ids = SHOWN.get(address);
            if (ids == null) {
                ids = new java.util.ArrayList<Integer>();
                SHOWN.put(address, ids);
            }
            if (!ids.contains(id)) ids.add(id);
        }
        // Group summary (silent; children already sounded).
        Notification.Builder summary = Build.VERSION.SDK_INT >= 26
            ? new Notification.Builder(ctx, channel)
            : new Notification.Builder(ctx);
        summary.setSmallIcon(android.R.drawable.sym_action_chat)
            .setContentTitle("BCW Phone messages")
            .setGroup(GROUP_SMS)
            .setGroupSummary(true)
            .setContentIntent(pending)
            .setAutoCancel(true);
        summary.setSound(null);
        if (Build.VERSION.SDK_INT >= 26) {
            summary.setGroupAlertBehavior(
                Notification.GROUP_ALERT_CHILDREN);
        }
        nm.notify(SUMMARY_ID, summary.build());
    }

    /** Reply / Mark as read / Delete from a SIM notification. */
    public static class ActionReceiver extends BroadcastReceiver {
        @Override public void onReceive(Context ctx, Intent intent) {
            if (intent == null) return;
            String act = intent.getStringExtra("act");
            String address = intent.getStringExtra("address");
            long rowId = intent.getLongExtra("rowId", -1);
            int id = intent.getIntExtra("notifId", 0);
            if (address == null) address = "";
            try {
                if ("reply".equals(act)) {
                    android.os.Bundle results =
                        RemoteInput.getResultsFromIntent(intent);
                    CharSequence text = results == null ? null
                        : results.getCharSequence("reply_text");
                    if (text != null
                            && !text.toString().trim().isEmpty()) {
                        BcwPhone.sendSms(ctx, address,
                            text.toString().trim(), 0);
                    }
                    markRead(ctx, address, rowId);
                } else if ("read".equals(act)) {
                    markRead(ctx, address, rowId);
                } else if ("delete".equals(act)) {
                    if (rowId > 0) {
                        ctx.getContentResolver().delete(
                            Uri.withAppendedPath(
                                Telephony.Sms.CONTENT_URI,
                                String.valueOf(rowId)), null, null);
                    }
                }
            } catch (Exception ignored) {}
            synchronized (SHOWN) {
                java.util.List<Integer> ids = SHOWN.get(address);
                if (ids != null) {
                    ids.remove(Integer.valueOf(id));
                    if (ids.isEmpty()) SHOWN.remove(address);
                }
            }
            try {
                NotificationManager nm = (NotificationManager)
                    ctx.getSystemService(
                        Context.NOTIFICATION_SERVICE);
                if (nm != null) {
                    nm.cancel(id);
                    boolean any;
                    synchronized (SHOWN) { any = !SHOWN.isEmpty(); }
                    if (!any) nm.cancel(SUMMARY_ID);
                }
            } catch (Exception ignored) {}
        }
        private void markRead(Context ctx, String address,
                              long rowId) {
            ContentValues values = new ContentValues();
            values.put(Telephony.Sms.READ, 1);
            if (rowId > 0) {
                ctx.getContentResolver().update(
                    Uri.withAppendedPath(Telephony.Sms.CONTENT_URI,
                        String.valueOf(rowId)), values, null, null);
            } else {
                ctx.getContentResolver().update(
                    Telephony.Sms.Inbox.CONTENT_URI, values,
                    Telephony.Sms.ADDRESS + "=?",
                    new String[]{address});
            }
        }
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
