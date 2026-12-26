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
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;
import android.provider.Telephony;
import android.service.notification.StatusBarNotification;
import android.telephony.SmsMessage;
import android.util.Log;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * BCW Phone SIM message receiving (default messages app) and
 * respond-via-message.
 *
 * Normal SMS (owner order 2026-12-26): ONE shade notification
 * per conversation, under a stable tag/id derived from the
 * normalised address. A new message in the same conversation
 * still alerts (sound + heads-up, same channel/tone as
 * before) but refreshes that same notification instead of
 * adding another. Expanded Reply / Mark as read / Delete act
 * on the unread messages that notification represents: their
 * exact inbox row ids are kept in private persistent state,
 * so the actions still work after the process dies, and
 * Delete never touches older read history.
 *
 * Flash / Class 0 SMS: never written to the inbox on
 * arrival. It is queued in private pending storage and shown
 * on its own Save / Cancel screen (BcwFlashSmsActivity);
 * Save inserts it into the inbox once, Cancel/Back saves
 * nothing.
 */
public class BcwSms extends BroadcastReceiver {
    private static final String TAG = "BCW-SMS";
    private static final String GROUP_SMS = "bcw_group_sms";
    private static final int SUMMARY_ID = 770001;
    private static final String CONV_TAG_PREFIX = "bcw_sms_conv:";
    private static final String FLASH_TAG_PREFIX = "bcw_flash:";
    public static final String ACTION_SMS =
        "bcw.action.SMS_NOTIFICATION";
    // Private persistent state: represented unread entries per
    // conversation, and the pending Flash queue. Survives
    // process death / reboot, unlike the old in-memory map.
    private static final String STATE_PREFS = "bcw_sms_state";
    private static final String KEY_CONV_PREFIX = "conv:";
    private static final String KEY_FLASH_QUEUE = "flash_queue";
    private static final int MAX_ENTRIES_PER_CONV = 20;
    private static final int MAX_FLASH_PENDING = 20;
    // Flash is immediate by nature: a pending one that was
    // never saved/cancelled is dropped after a day instead
    // of being kept forever.
    private static final long FLASH_RETENTION_MS =
        24L * 60L * 60L * 1000L;
    private static final long ENTRY_RETENTION_MS =
        30L * 24L * 60L * 60L * 1000L;
    private static final Object LOCK = new Object();

    // ---------- address normalisation ----------

    /**
     * One normalisation path for conversation identity, so
     * +92 3xx, 0092 3xx and 03xx forms of the same number
     * share one notification, while alphanumeric sender ids
     * (bank/operator names) and short codes stay exact.
     */
    static String normAddress(String address) {
        if (address == null) return "";
        String a = address.trim();
        if (a.isEmpty()) return "";
        boolean phoneLike = true;
        for (int i = 0; i < a.length(); i++) {
            char c = a.charAt(i);
            if (!(Character.isDigit(c) || c == '+' || c == ' '
                    || c == '-' || c == '(' || c == ')'
                    || c == '.')) {
                phoneLike = false;
                break;
            }
        }
        if (!phoneLike) return a;
        StringBuilder digits = new StringBuilder();
        for (int i = 0; i < a.length(); i++) {
            char c = a.charAt(i);
            if (Character.isDigit(c)) digits.append(c);
        }
        String d = digits.toString();
        if (d.startsWith("00")) d = d.substring(2);
        // Full numbers: last 10 digits are the subscriber
        // part in PK/IN-style numbering and unify the
        // national (0...) and international (+92...) forms.
        if (d.length() >= 10) return d.substring(d.length() - 10);
        return d;
    }

    static boolean sameAddress(String a, String b) {
        if (a == null || b == null) return false;
        if (a.isEmpty() || b.isEmpty()) return false;
        return normAddress(a).equals(normAddress(b));
    }

    private static int convNotifId(String norm) {
        return 710000 + (norm.hashCode() & 0xFFFF);
    }

    private static String convTag(String norm) {
        return CONV_TAG_PREFIX + norm;
    }

    // ---------- persistent state ----------

    private static SharedPreferences state(Context ctx) {
        return ctx.getSharedPreferences(STATE_PREFS,
            Context.MODE_PRIVATE);
    }

    /** One unread message a conversation notification shows. */
    static final class Entry {
        long rowId = -1;
        String body = "";
        long date;
    }

    private static JSONObject entryJson(Entry e) {
        JSONObject o = new JSONObject();
        try {
            o.put("id", e.rowId);
            o.put("body", e.body == null ? "" : e.body);
            o.put("date", e.date);
        } catch (Exception ignored) {}
        return o;
    }

    private static Entry entryFromJson(JSONObject o) {
        Entry e = new Entry();
        if (o == null) return e;
        e.rowId = o.optLong("id", -1);
        e.body = o.optString("body", "");
        e.date = o.optLong("date", 0);
        return e;
    }

    private static JSONArray entriesJson(
            java.util.List<Entry> entries) {
        JSONArray arr = new JSONArray();
        for (Entry e : entries) arr.put(entryJson(e));
        return arr;
    }

    private static java.util.List<Entry> entriesFromJson(
            JSONArray arr) {
        java.util.List<Entry> out =
            new java.util.ArrayList<Entry>();
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            out.add(entryFromJson(arr.optJSONObject(i)));
        }
        return out;
    }

    /** Caller holds LOCK. Returns null when no state. */
    private static JSONObject loadConv(Context ctx, String norm) {
        try {
            String raw = state(ctx).getString(
                KEY_CONV_PREFIX + norm, "");
            if (raw.isEmpty()) return null;
            return new JSONObject(raw);
        } catch (Exception e) {
            return null;
        }
    }

    /** Caller holds LOCK. */
    private static void saveConv(Context ctx, String norm,
            String address, java.util.List<Entry> entries) {
        SharedPreferences.Editor ed = state(ctx).edit();
        if (entries == null || entries.isEmpty()) {
            ed.remove(KEY_CONV_PREFIX + norm);
        } else {
            try {
                JSONObject o = new JSONObject();
                o.put("address", address == null ? "" : address);
                o.put("entries", entriesJson(entries));
                ed.putString(KEY_CONV_PREFIX + norm, o.toString());
            } catch (Exception ignored) {}
        }
        // commit, not apply: the process may be killed as
        // soon as this broadcast returns.
        ed.commit();
    }

    /** Caller holds LOCK. All conversation norms with state. */
    private static java.util.List<String> convNorms(Context ctx) {
        java.util.List<String> out =
            new java.util.ArrayList<String>();
        try {
            for (String key : state(ctx).getAll().keySet()) {
                if (key.startsWith(KEY_CONV_PREFIX)) {
                    out.add(key.substring(
                        KEY_CONV_PREFIX.length()));
                }
            }
        } catch (Exception ignored) {}
        return out;
    }

    // ---------- receiving ----------

    @Override public void onReceive(Context ctx, Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if (Telephony.Sms.Intents.SMS_DELIVER_ACTION.equals(action)) {
            SmsMessage[] messages =
                Telephony.Sms.Intents.getMessagesFromIntent(intent);
            if (messages == null) return;
            String address = "";
            StringBuilder body = new StringBuilder();
            long date = 0;
            boolean flash = false;
            for (SmsMessage message : messages) {
                if (message == null) continue;
                if (message.getOriginatingAddress() != null) {
                    address = message.getOriginatingAddress();
                }
                String part = message.getMessageBody();
                if (part != null) body.append(part);
                if (date <= 0) date = message.getTimestampMillis();
                try {
                    if (message.getMessageClass()
                            == SmsMessage.MessageClass.CLASS_0) {
                        flash = true;
                    }
                } catch (Exception ignored) {}
            }
            if (date <= 0) date = System.currentTimeMillis();
            // Dual-SIM: which subscription received it, when
            // the phone reports it in the deliver intent.
            int subId = intent.getIntExtra("subscription", -1);
            if (subId <= 0) {
                subId = intent.getIntExtra("subscription_id", -1);
            }
            boolean insideChat = sameAddress(
                BcwPhone.openSmsAddress, address);
            if (flash && !insideChat
                    && !BcwPhone.isSmsMuted(ctx, address)) {
                // Class 0: no inbox insert, no normal
                // notification. Queue privately and show
                // the Save / Cancel screen.
                FlashEntry entry = queueFlash(ctx, address,
                    body.toString(), date, subId);
                if (entry != null) {
                    notifyFlash(ctx, entry, true);
                } else {
                    // Queue could not be stored: never lose
                    // the message silently -- save it to the
                    // inbox and say so plainly.
                    insertInbox(ctx, address, body.toString(),
                        date, false, subId);
                    BcwCallService.notifyPlain(ctx,
                        "Flash message saved",
                        "A flash message from "
                            + BcwPhone.identity(ctx,
                                BcwPhone.contactNameFor(ctx,
                                    address), address)
                            + " could not be shown on screen, "
                            + "so it was saved in BCW Phone "
                            + "Messages.");
                }
                return;
            }
            // Normal SMS. A flash message for a muted
            // conversation, or while that conversation is
            // open, follows the same settled rule as normal
            // SMS (saved, no popup) so it is never lost.
            long rowId = insertInbox(ctx, address,
                body.toString(), date, insideChat, subId);
            if (!insideChat && !BcwPhone.isSmsMuted(ctx, address)) {
                Entry entry = new Entry();
                entry.rowId = rowId;
                entry.body = body.toString();
                entry.date = date;
                addEntryAndNotify(ctx, address, entry);
            }
        } else if (Telephony.Sms.Intents.WAP_PUSH_DELIVER_ACTION
                .equals(action)) {
            BcwCallService.notifyPlain(ctx, "Picture message",
                "A picture message, MMS, has arrived. BCW Phone "
                    + "shows SIM text messages; open it in the phone "
                    + "messages app.");
        }
    }

    /** Insert into the inbox; returns the row id or -1. */
    static long insertInbox(Context ctx, String address,
            String body, long date, boolean read, int subId) {
        ContentValues values = new ContentValues();
        values.put(Telephony.Sms.ADDRESS,
            address == null ? "" : address);
        values.put(Telephony.Sms.BODY, body == null ? "" : body);
        values.put(Telephony.Sms.DATE, date);
        values.put(Telephony.Sms.READ, read ? 1 : 0);
        values.put(Telephony.Sms.TYPE,
            Telephony.Sms.MESSAGE_TYPE_INBOX);
        if (subId > 0) {
            // Keep dual-SIM origin where the provider
            // accepts it; retry without it rather than
            // lose the message on a strict provider.
            ContentValues withSub = new ContentValues(values);
            withSub.put(Telephony.Sms.SUBSCRIPTION_ID, subId);
            try {
                Uri inserted = ctx.getContentResolver().insert(
                    Telephony.Sms.Inbox.CONTENT_URI, withSub);
                // Null means refused, not stored: do not
                // retry plain and risk a duplicate.
                return inserted == null ? -1 : rowIdOf(inserted);
            } catch (Exception ignored) {
                // Provider rejected the subscription column:
                // fall through to the plain insert below.
            }
        }
        try {
            Uri inserted = ctx.getContentResolver().insert(
                Telephony.Sms.Inbox.CONTENT_URI, values);
            if (inserted != null) return rowIdOf(inserted);
        } catch (Exception ignored) {}
        return -1;
    }

    private static long rowIdOf(Uri uri) {
        try {
            return Long.parseLong(uri.getLastPathSegment());
        } catch (Exception e) {
            return -1;
        }
    }

    // ---------- conversation notification ----------

    private void addEntryAndNotify(Context ctx, String address,
            Entry entry) {
        String norm = normAddress(address);
        java.util.List<Entry> entries;
        synchronized (LOCK) {
            JSONObject conv = loadConv(ctx, norm);
            entries = conv == null
                ? new java.util.ArrayList<Entry>()
                : entriesFromJson(conv.optJSONArray("entries"));
            long cutoff = System.currentTimeMillis()
                - ENTRY_RETENTION_MS;
            java.util.Iterator<Entry> it = entries.iterator();
            while (it.hasNext()) {
                Entry old = it.next();
                if (old.date > 0 && old.date < cutoff) it.remove();
                // Same row reported twice must not double.
                if (entry.rowId > 0 && old.rowId == entry.rowId) {
                    it.remove();
                }
            }
            entries.add(entry);
            while (entries.size() > MAX_ENTRIES_PER_CONV) {
                entries.remove(0);
            }
            saveConv(ctx, norm, address, entries);
        }
        postConversation(ctx, norm, address, entries, true);
    }

    private static String smsChannel(Context ctx) {
        return "phone".equals(BcwPhone.pref(ctx, "sms_tone", "bcw"))
            ? "bcw_sms_phone" : "bcw_sms_bcw2";
    }

    private static PendingIntent actionIntent(Context ctx, String action,
            String norm, String address,
            java.util.List<Entry> entries) {
        Intent intent = new Intent(ctx, ActionReceiver.class);
        intent.setAction(ACTION_SMS);
        // Data makes each conversation/action PendingIntent
        // distinct (extras alone do not).
        intent.setData(Uri.parse("bcw://sms/" + action + "/"
            + Uri.encode(norm)));
        intent.putExtra("act", action);
        intent.putExtra("norm", norm);
        intent.putExtra("address", address);
        // Snapshot of exactly the unread messages this
        // notification represents right now.
        intent.putExtra("entries", entriesJson(entries).toString());
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if ("reply".equals(action)) {
            flags |= PendingIntent.FLAG_MUTABLE;
        } else {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        int slot = "reply".equals(action) ? 1
            : "read".equals(action) ? 2
            : "delete".equals(action) ? 3 : 4;
        return PendingIntent.getBroadcast(ctx,
            convNotifId(norm) * 10 + slot, intent, flags);
    }

    /** Notification action with its meaning declared, so
     *  screen readers present Reply / Mark as read / Delete
     *  as the real actions they are. */
    private static Notification.Action semanticAction(int icon,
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
     * Post (or refresh) the one notification for a
     * conversation. alert=true for a newly arrived message:
     * same HIGH channel/tone as before, so it sounds and
     * shows heads-up again even though the shade keeps a
     * single notification for the conversation.
     * alert=false refreshes silently after an action.
     */
    static void postConversation(Context ctx, String norm,
            String address, java.util.List<Entry> entries,
            boolean alert) {
        if (entries == null || entries.isEmpty()) return;
        BcwCallService.ensureChannel(ctx);
        String name = BcwPhone.contactNameFor(ctx, address);
        Intent open = new Intent(ctx, BcwPhoneActivity.class);
        open.setAction(Intent.ACTION_VIEW);
        open.setData(Uri.parse("sms:" + Uri.encode(address)));
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        int id = convNotifId(norm);
        PendingIntent pending = PendingIntent.getActivity(ctx,
            id, open, PendingIntent.FLAG_UPDATE_CURRENT
                | PendingIntent.FLAG_IMMUTABLE);
        String channel = smsChannel(ctx);
        Entry latest = entries.get(entries.size() - 1);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
            ? new Notification.Builder(ctx, channel)
            : new Notification.Builder(ctx);
        RemoteInput replyInput = new RemoteInput.Builder("reply_text")
            .setLabel("Reply").build();
        builder.setSmallIcon(android.R.drawable.sym_action_chat)
            .setContentTitle(BcwPhone.identity(ctx, name, address))
            .setContentText(latest.body)
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setGroup(GROUP_SMS)
            .setContentIntent(pending)
            .setAutoCancel(true)
            .setOnlyAlertOnce(!alert)
            .setDeleteIntent(actionIntent(ctx, "dismissed",
                norm, address, entries))
            .setWhen(latest.date > 0 ? latest.date
                : System.currentTimeMillis())
            .setShowWhen(true)
            .addAction(semanticAction(
                    android.R.drawable.ic_menu_send, "Reply",
                    actionIntent(ctx, "reply", norm, address,
                        entries),
                    replyInput,
                    Notification.Action.SEMANTIC_ACTION_REPLY))
            .addAction(semanticAction(
                    android.R.drawable.ic_menu_view, "Mark as read",
                    actionIntent(ctx, "read", norm, address,
                        entries),
                    null,
                    Notification.Action
                        .SEMANTIC_ACTION_MARK_AS_READ))
            .addAction(semanticAction(
                    android.R.drawable.ic_menu_delete, "Delete",
                    actionIntent(ctx, "delete", norm, address,
                        entries),
                    null,
                    Notification.Action.SEMANTIC_ACTION_DELETE));
        if (entries.size() > 1) {
            builder.setSubText(entries.size() + " new messages");
            builder.setNumber(entries.size());
            Notification.InboxStyle style =
                new Notification.InboxStyle();
            int from = Math.max(0, entries.size() - 5);
            for (int i = from; i < entries.size(); i++) {
                style.addLine(entries.get(i).body);
            }
            style.setSummaryText(entries.size()
                + " new messages");
            builder.setStyle(style);
        } else {
            builder.setStyle(new Notification.BigTextStyle()
                .bigText(latest.body));
        }
        NotificationManager nm = (NotificationManager)
            ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        nm.notify(convTag(norm), id, builder.build());
        // Group summary (silent; children already sounded).
        Notification.Builder summary = Build.VERSION.SDK_INT >= 26
            ? new Notification.Builder(ctx, channel)
            : new Notification.Builder(ctx);
        summary.setSmallIcon(android.R.drawable.sym_action_chat)
            .setContentTitle("BCW Phone messages")
            .setGroup(GROUP_SMS)
            .setGroupSummary(true)
            .setContentIntent(pending)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true);
        summary.setSound(null);
        if (Build.VERSION.SDK_INT >= 26) {
            summary.setGroupAlertBehavior(
                Notification.GROUP_ALERT_CHILDREN);
        }
        nm.notify(SUMMARY_ID, summary.build());
    }

    /**
     * Opening the conversation clears its shade notification,
     * including after process restart/update/reboot: identity
     * comes from the stable tag + persistent state, not from
     * process memory. Legacy per-message notifications from
     * the previous version are matched best-effort by title.
     */
    public static void clearForAddress(Context ctx, String address) {
        if (address == null || address.isEmpty()) return;
        String norm = normAddress(address);
        synchronized (LOCK) {
            saveConv(ctx, norm, address, null);
        }
        try {
            NotificationManager nm = (NotificationManager)
                ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            nm.cancel(convTag(norm), convNotifId(norm));
            cancelLegacyForAddress(nm, address, norm);
            cleanupSummary(ctx, nm);
        } catch (Exception ignored) {}
    }

    private static void cancelLegacyForAddress(
            NotificationManager nm, String address, String norm) {
        if (Build.VERSION.SDK_INT < 23) return;
        try {
            for (StatusBarNotification sbn
                    : nm.getActiveNotifications()) {
                Notification n = sbn.getNotification();
                if (n == null || !GROUP_SMS.equals(n.getGroup())) {
                    continue;
                }
                if ((n.flags & Notification.FLAG_GROUP_SUMMARY)
                        != 0) {
                    continue;
                }
                String tag = sbn.getTag();
                if (tag != null
                        && tag.startsWith(CONV_TAG_PREFIX)) {
                    continue; // new-style, handled by tag
                }
                CharSequence title = n.extras == null ? null
                    : n.extras.getCharSequence(
                        Notification.EXTRA_TITLE);
                if (title != null
                        && (title.toString().contains(address)
                            || normAddress(title.toString())
                                .contains(norm))) {
                    nm.cancel(sbn.getTag(), sbn.getId());
                }
            }
        } catch (Exception ignored) {}
    }

    /** Cancel the group summary when nothing is left under it. */
    private static void cleanupSummary(Context ctx,
            NotificationManager nm) {
        try {
            synchronized (LOCK) {
                if (!convNorms(ctx).isEmpty()) return;
            }
            if (Build.VERSION.SDK_INT >= 23) {
                for (StatusBarNotification sbn
                        : nm.getActiveNotifications()) {
                    Notification n = sbn.getNotification();
                    if (n != null
                            && GROUP_SMS.equals(n.getGroup())
                            && (n.flags
                                & Notification.FLAG_GROUP_SUMMARY)
                                == 0) {
                        return; // a child still shows
                    }
                }
            }
            nm.cancel(SUMMARY_ID);
        } catch (Exception ignored) {}
    }

    /**
     * After reboot/update the shade is empty but persistent
     * state remains: re-post conversation notifications
     * (silently) for entries still unread in the inbox, and
     * prune entries that were read/deleted elsewhere.
     */
    static void restoreConversationNotifications(Context ctx) {
        java.util.List<String> norms;
        synchronized (LOCK) { norms = convNorms(ctx); }
        for (String norm : norms) {
            String address;
            java.util.List<Entry> entries;
            synchronized (LOCK) {
                JSONObject conv = loadConv(ctx, norm);
                if (conv == null) continue;
                address = conv.optString("address", "");
                entries = entriesFromJson(
                    conv.optJSONArray("entries"));
            }
            java.util.List<Entry> still =
                new java.util.ArrayList<Entry>();
            for (Entry e : entries) {
                if (e.rowId > 0) {
                    if (rowUnread(ctx, e.rowId)) still.add(e);
                } else if (findUnreadRow(ctx, norm, e,
                        new java.util.HashSet<Long>()) > 0) {
                    still.add(e);
                }
            }
            synchronized (LOCK) {
                saveConv(ctx, norm, address, still);
            }
            if (!still.isEmpty()) {
                postConversation(ctx, norm, address, still, false);
            }
        }
    }

    // ---------- row lookup / delete / mark read ----------

    private static boolean rowExists(Context ctx, long rowId) {
        android.database.Cursor c = null;
        try {
            c = ctx.getContentResolver().query(
                Uri.withAppendedPath(Telephony.Sms.CONTENT_URI,
                    String.valueOf(rowId)),
                new String[]{Telephony.Sms._ID}, null, null, null);
            return c != null && c.moveToFirst();
        } catch (Exception e) {
            return true; // unknown: never claim it is gone
        } finally { if (c != null) c.close(); }
    }

    private static boolean rowUnread(Context ctx, long rowId) {
        android.database.Cursor c = null;
        try {
            c = ctx.getContentResolver().query(
                Uri.withAppendedPath(Telephony.Sms.CONTENT_URI,
                    String.valueOf(rowId)),
                new String[]{Telephony.Sms.READ,
                    Telephony.Sms.TYPE},
                null, null, null);
            return c != null && c.moveToFirst()
                && c.getInt(0) == 0
                && c.getInt(1)
                    == Telephony.Sms.MESSAGE_TYPE_INBOX;
        } catch (Exception e) {
            return false;
        } finally { if (c != null) c.close(); }
    }

    /**
     * Safe fallback when the exact row id is unknown: the
     * unread inbox row from the same conversation (address
     * compared normalised, so format variants match) with
     * the same body and a date within two minutes. Unread
     * only, so older read history can never be picked.
     * exclude holds row ids already used in this batch, so
     * two identical messages delete two rows, not one twice.
     */
    private static long findUnreadRow(Context ctx, String norm,
            Entry entry, java.util.Set<Long> exclude) {
        android.database.Cursor c = null;
        long best = -1;
        long bestDiff = Long.MAX_VALUE;
        try {
            c = ctx.getContentResolver().query(
                Telephony.Sms.Inbox.CONTENT_URI,
                new String[]{Telephony.Sms._ID,
                    Telephony.Sms.ADDRESS, Telephony.Sms.DATE},
                Telephony.Sms.READ + "=0 AND "
                    + Telephony.Sms.BODY + "=?",
                new String[]{entry.body == null ? "" : entry.body},
                Telephony.Sms.DATE + " DESC");
            int scanned = 0;
            while (c != null && c.moveToNext() && scanned < 300) {
                scanned++;
                long id = c.getLong(0);
                if (exclude.contains(id)) continue;
                if (!norm.equals(normAddress(c.getString(1)))) {
                    continue;
                }
                long diff = entry.date > 0
                    ? Math.abs(c.getLong(2) - entry.date) : 0;
                if (entry.date > 0 && diff > 120000L) continue;
                if (diff < bestDiff) {
                    bestDiff = diff;
                    best = id;
                }
            }
        } catch (Exception ignored) {
        } finally { if (c != null) c.close(); }
        return best;
    }

    /**
     * Delete exactly the represented entries. Returns the
     * entries that could NOT be deleted (empty = all done,
     * counting rows already gone as done).
     */
    private static java.util.List<Entry> deleteEntries(
            Context ctx, String norm,
            java.util.List<Entry> entries) {
        java.util.List<Entry> failed =
            new java.util.ArrayList<Entry>();
        java.util.Set<Long> used = new java.util.HashSet<Long>();
        for (Entry e : entries) {
            boolean done = false;
            try {
                if (e.rowId > 0) {
                    int deleted = ctx.getContentResolver().delete(
                        Uri.withAppendedPath(
                            Telephony.Sms.CONTENT_URI,
                            String.valueOf(e.rowId)), null, null);
                    if (deleted > 0) {
                        done = true;
                        used.add(e.rowId);
                    } else if (!rowExists(ctx, e.rowId)) {
                        done = true; // already gone
                    }
                }
                if (!done) {
                    long found = findUnreadRow(ctx, norm, e, used);
                    if (found > 0) {
                        int deleted = ctx.getContentResolver()
                            .delete(Uri.withAppendedPath(
                                Telephony.Sms.CONTENT_URI,
                                String.valueOf(found)), null, null);
                        if (deleted > 0) {
                            done = true;
                            used.add(found);
                        }
                    } else if (e.rowId <= 0) {
                        // No exact id and no matching unread
                        // row: it is already read/gone, so
                        // there is nothing left to delete.
                        done = true;
                    }
                }
            } catch (Exception ex) {
                Log.w(TAG, "delete failed: "
                    + ex.getClass().getSimpleName());
            }
            if (!done) failed.add(e);
        }
        return failed;
    }

    /** Mark exactly the represented entries read. Same
     *  return contract as deleteEntries. */
    private static java.util.List<Entry> markEntriesRead(
            Context ctx, String norm,
            java.util.List<Entry> entries) {
        java.util.List<Entry> failed =
            new java.util.ArrayList<Entry>();
        java.util.Set<Long> used = new java.util.HashSet<Long>();
        ContentValues values = new ContentValues();
        values.put(Telephony.Sms.READ, 1);
        for (Entry e : entries) {
            boolean done = false;
            try {
                if (e.rowId > 0) {
                    int changed = ctx.getContentResolver().update(
                        Uri.withAppendedPath(
                            Telephony.Sms.CONTENT_URI,
                            String.valueOf(e.rowId)),
                        values, null, null);
                    if (changed > 0) {
                        done = true;
                        used.add(e.rowId);
                    } else if (!rowExists(ctx, e.rowId)) {
                        done = true;
                    }
                }
                if (!done) {
                    long found = findUnreadRow(ctx, norm, e, used);
                    if (found > 0) {
                        int changed = ctx.getContentResolver()
                            .update(Uri.withAppendedPath(
                                Telephony.Sms.CONTENT_URI,
                                String.valueOf(found)),
                                values, null, null);
                        if (changed > 0) {
                            done = true;
                            used.add(found);
                        }
                    } else if (e.rowId <= 0) {
                        done = true;
                    }
                }
            } catch (Exception ex) {
                Log.w(TAG, "mark read failed: "
                    + ex.getClass().getSimpleName());
            }
            if (!done) failed.add(e);
        }
        return failed;
    }

    /** Remove handled entries from state; returns what
     *  remains represented for the conversation. */
    private static java.util.List<Entry> removeHandled(
            Context ctx, String norm, String address,
            java.util.List<Entry> handled) {
        synchronized (LOCK) {
            JSONObject conv = loadConv(ctx, norm);
            java.util.List<Entry> current = conv == null
                ? new java.util.ArrayList<Entry>()
                : entriesFromJson(conv.optJSONArray("entries"));
            String addr = conv == null ? address
                : conv.optString("address", address);
            for (Entry h : handled) {
                java.util.Iterator<Entry> it = current.iterator();
                while (it.hasNext()) {
                    Entry e = it.next();
                    boolean same = h.rowId > 0
                        ? e.rowId == h.rowId
                        : e.rowId <= 0
                            && e.date == h.date
                            && (e.body == null ? "" : e.body)
                                .equals(h.body == null
                                    ? "" : h.body);
                    if (same) {
                        it.remove();
                        break;
                    }
                }
            }
            saveConv(ctx, norm, addr, current);
            return current;
        }
    }

    /** Reply / Mark as read / Delete / dismiss from a SIM
     *  conversation notification, and Flash dismiss. */
    public static class ActionReceiver extends BroadcastReceiver {
        @Override public void onReceive(final Context ctx,
                final Intent intent) {
            if (intent == null) return;
            // Work off the main thread with goAsync: content
            // provider writes on a slow phone must not run
            // past the broadcast window and get dropped
            // half-done (owner fault 2026-12-25).
            final PendingResult pending = goAsync();
            final Context app = ctx.getApplicationContext();
            new Thread(new Runnable() {
                public void run() {
                    try {
                        perform(app, intent);
                    } catch (Exception e) {
                        // Safe logging only: action and error
                        // kind, never the number or message.
                        Log.w(TAG, "shade action failed: "
                            + e.getClass().getSimpleName());
                    } finally {
                        if (pending != null) pending.finish();
                    }
                }
            }, "bcw-sms-action").start();
        }

        private void perform(Context ctx, Intent intent) {
            String act = intent.getStringExtra("act");
            if ("flash-dismissed".equals(act)) {
                // Swiping the flash notification away is a
                // deliberate discard, like Cancel.
                removeFlash(ctx,
                    intent.getStringExtra("flashKey"));
                return;
            }
            String address = intent.getStringExtra("address");
            if (address == null) address = "";
            String norm = intent.getStringExtra("norm");
            if (norm == null || norm.isEmpty()) {
                norm = normAddress(address);
            }
            java.util.List<Entry> snapshot =
                new java.util.ArrayList<Entry>();
            try {
                String raw = intent.getStringExtra("entries");
                if (raw != null && !raw.isEmpty()) {
                    snapshot = entriesFromJson(new JSONArray(raw));
                }
            } catch (Exception ignored) {}
            if (snapshot.isEmpty()) {
                // Notification from the previous version:
                // its single message rides in extras.
                Entry legacy = new Entry();
                legacy.rowId = intent.getLongExtra("rowId", -1);
                legacy.body = intent.getStringExtra("body");
                if (legacy.body == null) legacy.body = "";
                legacy.date = intent.getLongExtra("date", 0);
                if (legacy.rowId > 0 || !legacy.body.isEmpty()) {
                    snapshot.add(legacy);
                }
            }
            if ("dismissed".equals(act)) {
                // User swiped it away: those messages are no
                // longer represented; forget them so a later
                // action can never touch them by mistake.
                removeHandled(ctx, norm, address, snapshot);
                NotificationManager nm = (NotificationManager)
                    ctx.getSystemService(
                        Context.NOTIFICATION_SERVICE);
                if (nm != null) cleanupSummary(ctx, nm);
                return;
            }
            boolean done = false;
            java.util.List<Entry> failed =
                new java.util.ArrayList<Entry>();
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
                    if (done) {
                        failed = markEntriesRead(ctx, norm,
                            snapshot);
                    } else {
                        failed = snapshot;
                    }
                } else if ("read".equals(act)) {
                    failed = markEntriesRead(ctx, norm, snapshot);
                    done = failed.isEmpty();
                } else if ("delete".equals(act)) {
                    failed = deleteEntries(ctx, norm, snapshot);
                    done = failed.isEmpty();
                }
            } catch (Exception e) {
                Log.w(TAG, "shade " + act + " failed: "
                    + e.getClass().getSimpleName());
                failed = snapshot;
                done = false;
            }
            Log.i(TAG, "shade " + act + " "
                + (done ? "done" : "not done"));
            if (done || "delete".equals(act) || "read".equals(act)) {
                BcwPhone.invalidateThreadsCache();
            }
            // Handled entries leave the state; anything that
            // failed, or arrived after this notification was
            // posted, stays represented and the notification
            // is refreshed with exactly that remainder.
            java.util.List<Entry> handled =
                new java.util.ArrayList<Entry>(snapshot);
            handled.removeAll(failed);
            java.util.List<Entry> remaining =
                removeHandled(ctx, norm, address, handled);
            NotificationManager nm = (NotificationManager)
                ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (remaining.isEmpty()) {
                if (nm != null) {
                    nm.cancel(convTag(norm), convNotifId(norm));
                    // Legacy child id from previous version.
                    int legacyId = intent.getIntExtra("notifId", 0);
                    if (legacyId > 0) nm.cancel(legacyId);
                    cleanupSummary(ctx, nm);
                }
            } else {
                // Silent refresh: also releases the RemoteInput
                // "sending" state after a failed reply.
                postConversation(ctx, norm, address, remaining,
                    false);
            }
            if (!done && act != null) {
                // Never fail silently: the member is told
                // plainly, with the working route.
                String what = "reply".equals(act)
                    ? "Your reply was not sent. Open BCW Phone "
                        + "Messages and send it there. Check "
                        + "balance and signal."
                    : "delete".equals(act)
                    ? "Those SIM messages could not be deleted. "
                        + "Deleting works when BCW Phone is "
                        + "the default messages app. Open BCW "
                        + "Phone Messages to delete them there."
                    : "Those SIM messages could not be marked "
                        + "as read. Open BCW Phone Messages "
                        + "and open the conversation.";
                BcwCallService.notifyPlain(ctx,
                    "BCW Phone messages", what);
            }
        }
    }

    public static class MmsReceiver extends BcwSms {}

    // ---------- Flash / Class 0 ----------

    static final class FlashEntry {
        String key = "";
        String address = "";
        String body = "";
        long date;
        int subId = -1;
        long receivedAt;
    }

    /** Caller holds LOCK. Expired entries are dropped and
     *  their notifications cancelled by the caller list. */
    private static java.util.List<FlashEntry> loadFlashLocked(
            Context ctx, java.util.List<String> expiredKeys) {
        java.util.List<FlashEntry> out =
            new java.util.ArrayList<FlashEntry>();
        try {
            String raw = state(ctx).getString(KEY_FLASH_QUEUE, "");
            if (raw.isEmpty()) return out;
            JSONArray arr = new JSONArray(raw);
            long cutoff = System.currentTimeMillis()
                - FLASH_RETENTION_MS;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                FlashEntry e = new FlashEntry();
                e.key = o.optString("key", "");
                e.address = o.optString("address", "");
                e.body = o.optString("body", "");
                e.date = o.optLong("date", 0);
                e.subId = o.optInt("sub", -1);
                e.receivedAt = o.optLong("at", 0);
                if (e.key.isEmpty()) continue;
                if (e.receivedAt > 0 && e.receivedAt < cutoff) {
                    if (expiredKeys != null) expiredKeys.add(e.key);
                    continue;
                }
                out.add(e);
            }
        } catch (Exception ignored) {}
        return out;
    }

    /** Caller holds LOCK. */
    private static void saveFlashLocked(Context ctx,
            java.util.List<FlashEntry> queue) {
        SharedPreferences.Editor ed = state(ctx).edit();
        if (queue.isEmpty()) {
            ed.remove(KEY_FLASH_QUEUE);
        } else {
            JSONArray arr = new JSONArray();
            for (FlashEntry e : queue) {
                JSONObject o = new JSONObject();
                try {
                    o.put("key", e.key);
                    o.put("address", e.address);
                    o.put("body", e.body);
                    o.put("date", e.date);
                    o.put("sub", e.subId);
                    o.put("at", e.receivedAt);
                } catch (Exception ignored) {}
                arr.put(o);
            }
            ed.putString(KEY_FLASH_QUEUE, arr.toString());
        }
        ed.commit();
    }

    static void cancelFlashNotificationFor(Context ctx,
            String key) {
        try {
            NotificationManager nm = (NotificationManager)
                ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null && key != null && !key.isEmpty()) {
                nm.cancel(FLASH_TAG_PREFIX + key,
                    flashNotifId(key));
            }
        } catch (Exception ignored) {}
    }

    private static int flashNotifId(String key) {
        return 720000 + (key.hashCode() & 0xFFFF);
    }

    /** Queue a flash message privately; null if it could
     *  not be stored. Bounded: oldest dropped past the cap. */
    private static FlashEntry queueFlash(Context ctx,
            String address, String body, long date, int subId) {
        java.util.List<String> expired =
            new java.util.ArrayList<String>();
        FlashEntry entry = new FlashEntry();
        entry.receivedAt = System.currentTimeMillis();
        entry.key = entry.receivedAt + "-"
            + Integer.toHexString(
                (address + body + date).hashCode());
        entry.address = address == null ? "" : address;
        entry.body = body == null ? "" : body;
        entry.date = date;
        entry.subId = subId;
        synchronized (LOCK) {
            java.util.List<FlashEntry> queue =
                loadFlashLocked(ctx, expired);
            queue.add(entry);
            while (queue.size() > MAX_FLASH_PENDING) {
                expired.add(queue.remove(0).key);
            }
            saveFlashLocked(ctx, queue);
            // Verify it really persisted before promising
            // the Save/Cancel screen.
            boolean stored = false;
            for (FlashEntry e : loadFlashLocked(ctx, null)) {
                if (e.key.equals(entry.key)) stored = true;
            }
            if (!stored) entry = null;
        }
        for (String key : expired) {
            cancelFlashNotificationFor(ctx, key);
        }
        return entry;
    }

    /** Pending flash queue, oldest first; prunes expired. */
    static java.util.List<FlashEntry> flashQueue(Context ctx) {
        java.util.List<String> expired =
            new java.util.ArrayList<String>();
        java.util.List<FlashEntry> queue;
        synchronized (LOCK) {
            queue = loadFlashLocked(ctx, expired);
            if (!expired.isEmpty()) saveFlashLocked(ctx, queue);
        }
        for (String key : expired) {
            cancelFlashNotificationFor(ctx, key);
        }
        return queue;
    }

    static void removeFlash(Context ctx, String key) {
        if (key == null || key.isEmpty()) return;
        synchronized (LOCK) {
            java.util.List<FlashEntry> queue =
                loadFlashLocked(ctx, null);
            java.util.Iterator<FlashEntry> it = queue.iterator();
            while (it.hasNext()) {
                if (key.equals(it.next().key)) it.remove();
            }
            saveFlashLocked(ctx, queue);
        }
        cancelFlashNotificationFor(ctx, key);
    }

    /**
     * Save one pending flash message to the inbox, once.
     * The queue entry is removed only after the insert
     * succeeds, so a failure keeps it pending for retry.
     */
    static boolean saveFlashToInbox(Context ctx, FlashEntry e) {
        // Unread, so it is easy to find in Messages; no shade
        // notification, the member has just read it on screen.
        long rowId = insertInbox(ctx, e.address, e.body,
            e.date > 0 ? e.date : System.currentTimeMillis(),
            false, e.subId);
        if (rowId < 0) {
            // Insert may still have stored it without
            // returning an id; check before claiming failure
            // (and before any retry could duplicate it).
            Entry probe = new Entry();
            probe.body = e.body;
            probe.date = e.date;
            if (findUnreadRow(ctx, normAddress(e.address), probe,
                    new java.util.HashSet<Long>()) <= 0) {
                return false;
            }
        }
        removeFlash(ctx, e.key);
        BcwPhone.invalidateThreadsCache();
        return true;
    }

    /**
     * Flash alert: same SIM-message channel/tone as a normal
     * SMS, full-screen intent where Android allows it (the
     * Save/Cancel screen appears at once), heads-up
     * otherwise. On the locked shade the body stays hidden
     * behind a generic public version.
     */
    static void notifyFlash(Context ctx, FlashEntry e,
            boolean fullScreen) {
        BcwCallService.ensureChannel(ctx);
        String name = BcwPhone.contactNameFor(ctx, e.address);
        String identity = BcwPhone.identity(ctx, name, e.address);
        Intent open = new Intent(ctx, BcwFlashSmsActivity.class);
        open.setAction(Intent.ACTION_VIEW);
        open.setData(Uri.parse("bcw://flash/"
            + Uri.encode(e.key)));
        open.putExtra("flashKey", e.key);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
            | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pending = PendingIntent.getActivity(ctx,
            flashNotifId(e.key), open,
            PendingIntent.FLAG_UPDATE_CURRENT
                | PendingIntent.FLAG_IMMUTABLE);
        Intent dismiss = new Intent(ctx, ActionReceiver.class);
        dismiss.setAction(ACTION_SMS);
        dismiss.setData(Uri.parse("bcw://flash/dismiss/"
            + Uri.encode(e.key)));
        dismiss.putExtra("act", "flash-dismissed");
        dismiss.putExtra("flashKey", e.key);
        PendingIntent deletePending = PendingIntent.getBroadcast(
            ctx, flashNotifId(e.key) * 10 + 5, dismiss,
            PendingIntent.FLAG_UPDATE_CURRENT
                | PendingIntent.FLAG_IMMUTABLE);
        String channel = smsChannel(ctx);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
            ? new Notification.Builder(ctx, channel)
            : new Notification.Builder(ctx);
        builder.setSmallIcon(android.R.drawable.sym_action_chat)
            .setContentTitle("Flash message, " + identity)
            .setContentText(e.body)
            .setStyle(new Notification.BigTextStyle()
                .bigText(e.body))
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setContentIntent(pending)
            .setDeleteIntent(deletePending)
            .setAutoCancel(true)
            .setWhen(e.date > 0 ? e.date
                : System.currentTimeMillis())
            .setShowWhen(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE);
        if (fullScreen) {
            builder.setFullScreenIntent(pending, true);
        }
        // Locked shade shows no body and no number.
        Notification.Builder pub = Build.VERSION.SDK_INT >= 26
            ? new Notification.Builder(ctx, channel)
            : new Notification.Builder(ctx);
        pub.setSmallIcon(android.R.drawable.sym_action_chat)
            .setContentTitle("Flash message")
            .setContentText("Unlock to read it.");
        builder.setPublicVersion(pub.build());
        NotificationManager nm = (NotificationManager)
            ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.notify(FLASH_TAG_PREFIX + e.key,
                flashNotifId(e.key), builder.build());
        }
    }

    /** After reboot/update, pending flash messages get their
     *  shade notification back (no full-screen pop). */
    static void restoreFlashNotifications(Context ctx) {
        for (FlashEntry e : flashQueue(ctx)) {
            notifyFlash(ctx, e, false);
        }
    }

    /** SIM message reminder (owner 2026-12-24). */
    public static class ReminderReceiver extends BroadcastReceiver {
        @Override public void onReceive(Context ctx, Intent intent) {
            if (intent == null) return;
            if (Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())
                    || Intent.ACTION_MY_PACKAGE_REPLACED.equals(
                        intent.getAction())) {
                BcwPhone.restoreSmsReminders(ctx);
                // Shade state after restart: represented
                // unread + pending flash come back from
                // persistent state, silently.
                final Context app = ctx.getApplicationContext();
                final PendingResult pending = goAsync();
                new Thread(new Runnable() {
                    public void run() {
                        try {
                            restoreConversationNotifications(app);
                            restoreFlashNotifications(app);
                        } finally {
                            if (pending != null) pending.finish();
                        }
                    }
                }, "bcw-sms-restore").start();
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
