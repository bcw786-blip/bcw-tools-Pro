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
import android.util.Log;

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
            String address, long rowId, int notifId,
            String body, long date) {
        Intent intent = new Intent(ctx, ActionReceiver.class);
        intent.setAction(ACTION_SMS);
        intent.setData(Uri.parse("bcw://sms/" + action + "/"
            + notifId));
        intent.putExtra("act", action);
        intent.putExtra("address", address);
        intent.putExtra("rowId", rowId);
        intent.putExtra("notifId", notifId);
        // Body/date ride along so Delete/Mark as read can
        // still find the exact message when the inbox row
        // id is unknown (insert returned no id, or the
        // message was stored by another app). Owner fault
        // 2026-12-25: shade Delete did nothing at all in
        // exactly that case -- it only ever tried rowId.
        intent.putExtra("body", body == null ? "" : body);
        intent.putExtra("date", date);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if ("reply".equals(action)) {
            flags |= PendingIntent.FLAG_MUTABLE;
        } else {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        // Stable, positive, per-action request code. The
        // old notifId*10 + hashCode()%10 could go negative
        // and collide between actions of nearby messages.
        int slot = "reply".equals(action) ? 1
            : "read".equals(action) ? 2 : 3;
        return PendingIntent.getBroadcast(ctx,
            notifId * 10 + slot, intent, flags);
    }

    /** Notification action with its meaning declared, so
     *  screen readers present Reply / Mark as read / Delete
     *  as the real actions they are (single tap, or double
     *  tap with a screen reader, both fire the same
     *  PendingIntent). */
    private Notification.Action semanticAction(int icon,
            String label, PendingIntent intent,
            RemoteInput remoteInput, int semantic) {
        Notification.Action.Builder b =
            new Notification.Action.Builder(icon, label, intent);
        if (remoteInput != null) b.addRemoteInput(remoteInput);
        if (Build.VERSION.SDK_INT >= 28) {
            try { b.setSemanticAction(semantic); }
            catch (Exception ignored) {}
        }
        return b.build();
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
            .setWhen(date)
            .setShowWhen(true)
            .addAction(semanticAction(
                    android.R.drawable.ic_menu_send, "Reply",
                    actionIntent(ctx, "reply", address, rowId, id,
                        body, date),
                    replyInput,
                    Notification.Action.SEMANTIC_ACTION_REPLY))
            .addAction(semanticAction(
                    android.R.drawable.ic_menu_view, "Mark as read",
                    actionIntent(ctx, "read", address, rowId, id,
                        body, date),
                    null,
                    Notification.Action
                        .SEMANTIC_ACTION_MARK_AS_READ))
            .addAction(semanticAction(
                    android.R.drawable.ic_menu_delete, "Delete",
                    actionIntent(ctx, "delete", address, rowId, id,
                        body, date),
                    null,
                    Notification.Action.SEMANTIC_ACTION_DELETE));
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
        @Override public void onReceive(final Context ctx,
                final Intent intent) {
            if (intent == null) return;
            // Work off the main thread with goAsync: content
            // provider writes on a slow phone must not run
            // past the broadcast window and get dropped
            // half-done (owner fault 2026-12-25: expanded
            // Delete activated with a screen reader and
            // nothing happened, no message, no error).
            final PendingResult pending = goAsync();
            final Context app = ctx.getApplicationContext();
            new Thread(new Runnable() {
                public void run() {
                    try {
                        perform(app, intent);
                    } catch (Exception e) {
                        // Safe logging only: action and error
                        // kind, never the number or message.
                        Log.w("BCW-SMS", "shade action failed: "
                            + e.getClass().getSimpleName());
                    } finally {
                        if (pending != null) pending.finish();
                    }
                }
            }, "bcw-sms-action").start();
        }
        private void perform(Context ctx, Intent intent) {
            String act = intent.getStringExtra("act");
            String address = intent.getStringExtra("address");
            String body = intent.getStringExtra("body");
            long rowId = intent.getLongExtra("rowId", -1);
            long date = intent.getLongExtra("date", 0);
            int id = intent.getIntExtra("notifId", 0);
            if (address == null) address = "";
            if (body == null) body = "";
            boolean done = false;
            try {
                if ("reply".equals(act)) {
                    android.os.Bundle results =
                        RemoteInput.getResultsFromIntent(intent);
                    CharSequence text = results == null ? null
                        : results.getCharSequence("reply_text");
                    if (text != null
                            && !text.toString().trim().isEmpty()) {
                        done = BcwPhone.sendSms(ctx, address,
                            text.toString().trim(), 0);
                        if (!done) {
                            // One retry: a transient radio/SIM
                            // refusal must not eat the reply.
                            try { Thread.sleep(600); }
                            catch (Exception ignored) {}
                            done = BcwPhone.sendSms(ctx, address,
                                text.toString().trim(), 0);
                        }
                    }
                    if (done) markRead(ctx, address, body, rowId,
                        date);
                } else if ("read".equals(act)) {
                    done = markRead(ctx, address, body, rowId,
                        date) > 0;
                } else if ("delete".equals(act)) {
                    done = deleteMessage(ctx, address, body,
                        rowId, date) > 0;
                }
            } catch (Exception e) {
                Log.w("BCW-SMS", "shade " + act + " failed: "
                    + e.getClass().getSimpleName());
            }
            Log.i("BCW-SMS", "shade " + act + " "
                + (done ? "done" : "not done"));
            if (done) BcwPhone.invalidateThreadsCache();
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
            if (!done && act != null) {
                // Never fail silently again: the member is
                // told plainly, with the working route.
                String what = "reply".equals(act)
                    ? "Your reply was not sent. Open BCW Phone "
                        + "Messages and send it there. Check "
                        + "balance and signal."
                    : "delete".equals(act)
                    ? "That SIM message could not be deleted. "
                        + "Deleting works when BCW Phone is "
                        + "the default messages app. Open BCW "
                        + "Phone Messages to delete it there."
                    : "That SIM message could not be marked "
                        + "as read. Open BCW Phone Messages "
                        + "and open the conversation.";
                BcwCallService.notifyPlain(ctx,
                    "BCW Phone messages", what);
            }
        }
        /** Exact row first; then the same address+body+date;
         *  then the newest identical message from that
         *  address. Returns rows changed. */
        private long findRowId(Context ctx, String address,
                String body, long date) {
            android.database.Cursor c = null;
            try {
                String where = Telephony.Sms.ADDRESS + "=? AND "
                    + Telephony.Sms.BODY + "=?";
                String[] args = date > 0
                    ? new String[]{address, body,
                        String.valueOf(date - 120000L),
                        String.valueOf(date + 120000L)}
                    : new String[]{address, body};
                if (date > 0) {
                    where += " AND " + Telephony.Sms.DATE
                        + " BETWEEN ? AND ?";
                }
                c = ctx.getContentResolver().query(
                    Telephony.Sms.CONTENT_URI,
                    new String[]{Telephony.Sms._ID},
                    where, args,
                    Telephony.Sms.DATE + " DESC");
                if (c != null && c.moveToFirst()) {
                    return c.getLong(0);
                }
            } catch (Exception ignored) {
            } finally { if (c != null) c.close(); }
            return -1;
        }
        private int deleteMessage(Context ctx, String address,
                String body, long rowId, long date) {
            int deleted = 0;
            if (rowId > 0) {
                deleted = ctx.getContentResolver().delete(
                    Uri.withAppendedPath(
                        Telephony.Sms.CONTENT_URI,
                        String.valueOf(rowId)), null, null);
            }
            if (deleted == 0) {
                long found = findRowId(ctx, address, body, date);
                if (found > 0) {
                    deleted = ctx.getContentResolver().delete(
                        Uri.withAppendedPath(
                            Telephony.Sms.CONTENT_URI,
                            String.valueOf(found)), null, null);
                }
            }
            return deleted;
        }
        private int markRead(Context ctx, String address,
                String body, long rowId, long date) {
            ContentValues values = new ContentValues();
            values.put(Telephony.Sms.READ, 1);
            int changed = 0;
            if (rowId > 0) {
                changed = ctx.getContentResolver().update(
                    Uri.withAppendedPath(Telephony.Sms.CONTENT_URI,
                        String.valueOf(rowId)), values, null, null);
            }
            if (changed == 0) {
                long found = findRowId(ctx, address, body, date);
                if (found > 0) {
                    changed = ctx.getContentResolver().update(
                        Uri.withAppendedPath(
                            Telephony.Sms.CONTENT_URI,
                            String.valueOf(found)),
                        values, null, null);
                }
            }
            if (changed == 0) {
                // Last resort, as before: every unread
                // message from this address.
                changed = ctx.getContentResolver().update(
                    Telephony.Sms.Inbox.CONTENT_URI, values,
                    Telephony.Sms.ADDRESS + "=? AND "
                        + Telephony.Sms.READ + "=0",
                    new String[]{address});
            }
            return changed;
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
