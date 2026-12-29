package __PACKAGE__;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * One place that displays notifications for both apps, WhatsApp
 * style: chat messages use MessagingStyle (sender + text, several
 * messages from one conversation stack into one notification),
 * conversations and alert kinds are grouped under a summary
 * notification with InboxStyle lines, and every notification
 * carries tap extras naming where it should open:
 *   EXTRA_SECTION ("bcw_section") - public-chat, admin-thread,
 *     chat, waiting-users, profile-approvals, whatsapp-groups,
 *     youtube-channels, approvals, public-chat-moderation,
 *     visitors, admin-team, update
 *   EXTRA_CHAT ("bcw_chat") - conversation id where one applies
 *     (admin thread user id, public chat room id).
 * Admin notifications also carry the older AdminNotify extra so
 * existing routing keeps working. MainActivity consumes the
 * extras on cold start and on a tap while running; a tap before
 * login stays pending and opens after login.
 *
 * BCW's own notification sound (owner request 2026-12-19):
 * one original synthesized sound in res/raw, "BCW Signature
 * Rise" (see shell/generate-notification-sounds.py - no other
 * app's sound). The owner chose this one sound for every kind
 * for now - public chat, admin messages/alerts, app updates
 * and announcements all play it; more choices may come later.
 * The channels stay distinct, so each kind keeps its own
 * Android Settings control. Per kind the member chooses in
 * the app (NotificationSounds screen): BCW Signature Rise
 * (the default), phone default sound, or silent. The choice
 * is this phone only, applies at once, and is remembered in
 * bcw_notif_sound_<kind>.
 *
 * Android fixes a channel's sound when the channel is first
 * created; the app can never change it afterwards. So each
 * choice posts on its own channel id: phone default keeps the
 * pre-existing ids (bcw_public_chat, bcw_admin_alerts,
 * bcw_updates, ...) so a user's existing Settings choices for
 * them survive, while BCW sound and silent use versioned ids
 * (<id>_bcw2 / <id>_silent1). If a BCW sound file ever changes,
 * bump that suffix or phones keep playing the old channel's
 * sound. The bcw2 suffix replaced bcw1 in 2.8.3: bcw1 channels
 * stored the sound as a numeric resource id, and adding the
 * chat sounds in 2.8.2 shifted that id onto the long OCR loop.
 * The sound URI is now by resource name, which cannot shift. Only the chosen variant of each channel is created, so
 * Android Settings is not filled with unused channels; a variant
 * the user later switches away from stays listed there (Android
 * keeps it, and switching back reuses it with its Settings
 * choices intact).
 *
 * Migration: with no choice saved yet, a pre-existing channel the
 * user had already changed in Android Settings is respected -
 * turned off or given a custom sound means the phone choice
 * (that same channel keeps working as before), set to no sound
 * means silent. Everyone else gets BCW Signature Rise.
 *
 * Group history is kept in memory only, never written to disk:
 * other people's message text must not be cached on the phone
 * (same privacy rule as the API cache). After a process restart
 * the summary simply starts again from the next message; the
 * child notifications already in the shade are untouched.
 */
public final class BcwNotifications {
    private BcwNotifications() {}

    public static final String EXTRA_SECTION = "bcw_section";
    public static final String EXTRA_CHAT = "bcw_chat";

    // Logical channels callers ask for; the real channel id also
    // depends on the member's sound choice (channelIdFor).
    public static final String CHANNEL_PUBLIC_CHAT =
        "bcw_public_chat";
    public static final String CHANNEL_ADMIN_MESSAGES =
        "bcw_admin_messages";
    public static final String CHANNEL_PERSONAL_MESSAGES =
        "bcw_personal_messages";
    public static final String CHANNEL_ADMIN_ALERTS =
        "bcw_admin_alerts";
    public static final String CHANNEL_UPDATES = "bcw_updates";
    public static final String CHANNEL_GENERAL = "bcw_general";
    // Poll events (owner 2026-12-21): each has its own channel
    // and its own BCW sound, so create / vote / ended are told
    // apart by ear. New channels, so the sound is fixed at
    // first creation with the versioned id below.
    public static final String CHANNEL_POLL_CREATED =
        "bcw_poll_created";
    public static final String CHANNEL_POLL_VOTE =
        "bcw_poll_vote";
    public static final String CHANNEL_POLL_ENDED =
        "bcw_poll_ended";
    private static final String[] POLL_CHANNELS = {
        CHANNEL_POLL_CREATED, CHANNEL_POLL_VOTE,
        CHANNEL_POLL_ENDED,
    };
    public static final String GROUP_POLLS = "bcw_group_polls";
    public static final String PREF_POLL_NOTIFICATIONS =
        "bcw_poll_notifications";
    // Per-event poll choices (owner 2026-12-21): created,
    // vote and ended each On/Off on their own. The old single
    // choice above is the fallback until the member chooses.
    public static String pollPrefKey(String event) {
        return "bcw_poll_notif_"
            + ("vote".equals(event) ? "vote"
                : "ended".equals(event) ? "ended" : "created");
    }

    public static boolean pollEventOn(Context ctx, String event) {
        android.content.SharedPreferences prefs =
            ApiClient.prefs(ctx);
        String key = pollPrefKey(event);
        if (prefs.contains(key)) return prefs.getBoolean(key, true);
        return prefs.getBoolean(PREF_POLL_NOTIFICATIONS, true);
    }

    private static final String[] LOGICAL_CHANNELS = {
        CHANNEL_PUBLIC_CHAT, CHANNEL_ADMIN_MESSAGES,
        CHANNEL_PERSONAL_MESSAGES,
        CHANNEL_ADMIN_ALERTS, CHANNEL_UPDATES, CHANNEL_GENERAL,
    };

    // Sound kinds the member chooses between. Admin messages and
    // admin alerts share one kind; every kind plays the same
    // BCW Signature Rise sound (channels stay distinct).
    public static final String CATEGORY_PUBLIC = "public";
    public static final String CATEGORY_ADMIN = "admin";
    public static final String CATEGORY_UPDATE = "update";
    public static final String CATEGORY_GENERAL = "general";
    public static final String[] CATEGORIES = {
        CATEGORY_PUBLIC, CATEGORY_ADMIN, CATEGORY_UPDATE,
        CATEGORY_GENERAL,
    };

    public static final String MODE_BCW = "bcw";
    public static final String MODE_PHONE = "phone";
    public static final String MODE_SILENT = "silent";
    public static final String[] MODES = {
        MODE_BCW, MODE_PHONE, MODE_SILENT,
    };

    private static final String PREF_SOUND_PREFIX =
        "bcw_notif_sound_";

    public static final String GROUP_PUBLIC_CHAT = "bcw_group_public_chat";
    public static final String GROUP_ADMIN_MESSAGES =
        "bcw_group_admin_messages";
    public static final String GROUP_PERSONAL =
        "bcw_group_personal";
    public static final String GROUP_ADMIN_ALERTS =
        "bcw_group_admin_alerts";
    // WhatsApp-style message grouping (owner 2026-12-21): all
    // chat messages, public chat and Message Admin team alike,
    // sit in ONE group. The summary says the app name and the
    // total message count; expanding it shows each chat as its
    // own notification, each sender's name once.
    public static final String GROUP_MESSAGES =
        "bcw_group_messages";

    /** Recent lines per group, memory only (see class comment). */
    private static final Map<String, List<String>> GROUP_LINES =
        new HashMap<String, List<String>>();
    /** Recent messages per conversation, for MessagingStyle.
     *  Consecutive messages from the same sender are merged
     *  into one entry, so their name shows once. */
    private static final Map<String, List<String[]>> CONVERSATIONS =
        new HashMap<String, List<String[]>>();
    /** Per conversation: {groupKey, title, section, chat,
     *  channelId, latestWho, latestBody, count}. Memory only. */
    private static final Map<String, String[]> CONV_META =
        new HashMap<String, String[]>();
    private static final int MAX_LINES = 7;
    /** Posted simple/alert/poll notifications: id -> section,
     *  so opening that place clears its shade notification. */
    private static final Map<Integer, String> POSTED =
        new HashMap<Integer, String>();

    // ---------- sound choice (pure helpers, unit-tested) ----------

    /** Unknown / empty means BCW Signature Rise, the default. */
    static String normalizeMode(String value) {
        if (value == null) return MODE_BCW;
        String v = value.trim().toLowerCase(Locale.ENGLISH);
        if (MODE_PHONE.equals(v) || "default".equals(v)
                || "phone_default".equals(v)) {
            return MODE_PHONE;
        }
        if (MODE_SILENT.equals(v) || "none".equals(v)
                || "off".equals(v)) {
            return MODE_SILENT;
        }
        return MODE_BCW;
    }

    /** Sound kind a logical channel belongs to. */
    static String categoryOf(String logicalChannel) {
        if (CHANNEL_PUBLIC_CHAT.equals(logicalChannel)) {
            return CATEGORY_PUBLIC;
        }
        if (CHANNEL_ADMIN_MESSAGES.equals(logicalChannel)
                || CHANNEL_ADMIN_ALERTS.equals(logicalChannel)) {
            return CATEGORY_ADMIN;
        }
        if (CHANNEL_UPDATES.equals(logicalChannel)) {
            return CATEGORY_UPDATE;
        }
        return CATEGORY_GENERAL;
    }

    /**
     * Real Android channel id for a logical channel + choice.
     * Phone default reuses the pre-existing id (Settings choices
     * survive); BCW / silent are versioned because a channel's
     * sound cannot be changed after creation.
     */
    static String channelIdFor(String logicalChannel, String mode) {
        String m = normalizeMode(mode);
        if (MODE_BCW.equals(m)) return logicalChannel + "_bcw4";
        if (MODE_SILENT.equals(m)) {
            return logicalChannel + "_silent1";
        }
        return logicalChannel;
    }

    /**
     * res/raw file of the one BCW sound, Signature Rise. Every
     * kind plays this same file for now; the category stays in
     * the signature so a future per-kind choice needs no caller
     * changes.
     */
    static String soundRawName(String category) {
        return "bcw_notification_tone";
    }

    /** "BCW Signature Rise" / "Phone default sound" / silent. */
    public static String modeLabel(String mode) {
        String m = normalizeMode(mode);
        if (MODE_PHONE.equals(m)) return "Phone default sound";
        if (MODE_SILENT.equals(m)) return "Silent, no sound";
        return "BCW notification tune";
    }

    /** Kind name for the settings screen, per app. */
    public static String categoryLabel(String category,
                                       boolean adminApp) {
        if (CATEGORY_PUBLIC.equals(category)) {
            return "Public chat messages";
        }
        if (CATEGORY_ADMIN.equals(category)) {
            return adminApp ? "Admin messages and alerts"
                : "Admin team messages";
        }
        if (CATEGORY_UPDATE.equals(category)) {
            return "App updates";
        }
        return "Announcements and other BCW messages";
    }

    /** The member's saved choice for a kind (BCW by default). */
    public static String mode(Context ctx, String category) {
        // Owner 2026-12-23: BCW notification tune is fixed,
        // default for every kind, not changeable in the app.
        return MODE_BCW;
    }

    /**
     * No saved choice yet: respect a pre-existing channel the
     * user already changed in Android Settings (see class
     * comment); otherwise BCW Signature Rise is the default.
     */
    private static String migratedMode(Context ctx,
                                       String category) {
        if (ctx == null || Build.VERSION.SDK_INT < 26) {
            return MODE_BCW;
        }
        try {
            NotificationManager nm = (NotificationManager)
                ctx.getSystemService(
                    Context.NOTIFICATION_SERVICE);
            if (nm == null) return MODE_BCW;
            Uri phoneDefault = RingtoneManager.getDefaultUri(
                RingtoneManager.TYPE_NOTIFICATION);
            boolean sawSilent = false;
            for (String logical : LOGICAL_CHANNELS) {
                if (!category.equals(categoryOf(logical))) {
                    continue;
                }
                NotificationChannel old =
                    nm.getNotificationChannel(logical);
                if (old == null) continue;
                if (old.getImportance()
                        == NotificationManager.IMPORTANCE_NONE) {
                    // Turned off in Settings: keep that channel.
                    return MODE_PHONE;
                }
                Uri sound = old.getSound();
                if (sound == null) {
                    sawSilent = true;
                } else if (phoneDefault == null
                        || !phoneDefault.equals(sound)) {
                    // Their own chosen sound: keep that channel.
                    return MODE_PHONE;
                }
            }
            if (sawSilent) return MODE_SILENT;
        } catch (Exception ignored) {}
        return MODE_BCW;
    }

    /** Save a choice and create its channels at once. */
    public static String setMode(Context ctx, String category,
                                 String mode) {
        String chosen = MODE_BCW; // fixed tune, see mode()
        ApiClient.putPref(ctx, PREF_SOUND_PREFIX + category,
            chosen);
        ensureChannels(ctx);
        return chosen;
    }

    /**
     * android.resource URI of the BCW Signature Rise file, by
     * resource NAME, never numeric id: Android stores this URI
     * on the notification channel, and numeric resource ids
     * shift when new resources are added (in 2.8.2 the stored
     * id landed on the long OCR loop sound). The name is stable.
     */
    static Uri soundUri(Context ctx, String category) {
        return Uri.parse("android.resource://"
            + ctx.getPackageName() + "/raw/"
            + soundRawName(category));
    }

    // ---------- preview (settings screen) ----------

    private static MediaPlayer previewPlayer;

    /**
     * Play the sound currently chosen for a kind, at notification
     * volume. False when silent or playback failed (the caller
     * announces that in words; a preview must never be silent
     * without saying why).
     */
    public static boolean preview(Context ctx, String category) {
        String chosen = mode(ctx, category);
        if (MODE_SILENT.equals(chosen)) return false;
        Uri uri = MODE_BCW.equals(chosen)
            ? soundUri(ctx, category)
            : RingtoneManager.getDefaultUri(
                RingtoneManager.TYPE_NOTIFICATION);
        if (uri == null) return false;
        synchronized (BcwNotifications.class) {
            stopPreviewLocked();
            try {
                MediaPlayer player = new MediaPlayer();
                player.setAudioAttributes(
                    new AudioAttributes.Builder()
                        .setUsage(
                            AudioAttributes.USAGE_NOTIFICATION)
                        .setContentType(AudioAttributes
                            .CONTENT_TYPE_SONIFICATION)
                        .build());
                player.setDataSource(ctx, uri);
                player.setOnCompletionListener(
                    new MediaPlayer.OnCompletionListener() {
                        public void onCompletion(MediaPlayer mp) {
                            synchronized (BcwNotifications.class) {
                                if (previewPlayer == mp) {
                                    previewPlayer = null;
                                }
                            }
                            mp.release();
                        }
                    });
                player.setOnErrorListener(
                    new MediaPlayer.OnErrorListener() {
                        public boolean onError(MediaPlayer mp,
                                int what, int extra) {
                            synchronized (BcwNotifications.class) {
                                if (previewPlayer == mp) {
                                    previewPlayer = null;
                                }
                            }
                            mp.release();
                            return true;
                        }
                    });
                player.prepare();
                previewPlayer = player;
                player.start();
                return true;
            } catch (Exception e) {
                stopPreviewLocked();
                return false;
            }
        }
    }

    /** Stop a preview still playing (settings screen closed). */
    public static void stopPreview() {
        synchronized (BcwNotifications.class) {
            stopPreviewLocked();
        }
    }

    private static void stopPreviewLocked() {
        if (previewPlayer == null) return;
        try { previewPlayer.stop(); } catch (Exception ignored) {}
        try { previewPlayer.release(); } catch (Exception ignored) {}
        previewPlayer = null;
    }

    // ---------- channels ----------

    /** True when a notification would actually be shown. */
    public static boolean allowed(Context ctx) {
        try {
            NotificationManager nm = (NotificationManager)
                ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null || !nm.areNotificationsEnabled()) {
                return false;
            }
            if (Build.VERSION.SDK_INT >= 33) {
                return ctx.checkSelfPermission(
                        "android.permission.POST_NOTIFICATIONS")
                    == PackageManager.PERMISSION_GRANTED;
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Create the chosen variant of every channel (safe to call
     * repeatedly; existing channels keep their Settings choices,
     * only name and description refresh).
     */
    public static void ensureChannels(Context ctx) {
        if (ctx == null || Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager)
            ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        Map<String, String> chosenByCategory =
            new HashMap<String, String>();
        for (String category : CATEGORIES) {
            chosenByCategory.put(category, mode(ctx, category));
        }
        for (String logical : LOGICAL_CHANNELS) {
            // Retire the broken bcw1 channels (stored numeric
            // sound id shifted onto the OCR loop in 2.8.2).
            try {
                nm.deleteNotificationChannel(logical + "_bcw1");
                // bcw3 was IMPORTANCE_DEFAULT (no heads-up popup);
                // bcw4 is HIGH so a small popup shows at the top
                // for a few seconds (owner 2026-12-24).
                nm.deleteNotificationChannel(logical + "_bcw3");
            } catch (Exception ignored) {}
            String category = categoryOf(logical);
            channel(ctx, nm, logical, category,
                chosenByCategory.get(category));
        }
        for (String logical : POLL_CHANNELS) {
            pollChannel(ctx, nm, logical);
        }
    }

    static String pollSoundRawName(String logical) {
        if (CHANNEL_POLL_VOTE.equals(logical)) {
            return "bcw_poll_vote";
        }
        if (CHANNEL_POLL_ENDED.equals(logical)) {
            return "bcw_poll_end";
        }
        return "bcw_poll_create";
    }

    private static void pollChannel(Context ctx,
            NotificationManager nm, String logical) {
        String name = CHANNEL_POLL_VOTE.equals(logical)
            ? "Poll votes"
            : CHANNEL_POLL_ENDED.equals(logical)
                ? "Poll ended" : "New polls";
        String desc = CHANNEL_POLL_VOTE.equals(logical)
            ? "Someone voted on a poll. The notification says "
                + "who voted and whose poll it was. Turn poll "
                + "notifications off in Settings."
            : CHANNEL_POLL_ENDED.equals(logical)
                ? "A poll has ended. Turn poll notifications "
                    + "off in Settings."
                : "A new poll was created in Public chat. Turn "
                    + "poll notifications off in Settings.";
        // The poll sounds ship only in the protected pack
        // (ProtectedSounds), never as plain files, so the
        // channel itself is silent and the app plays the
        // sound when the notification arrives. bcw2 retires
        // the bcw1 channels that pointed at plain files.
        try {
            nm.deleteNotificationChannel(logical + "_bcw1");
            nm.deleteNotificationChannel(logical + "_bcw3");
        } catch (Exception ignored) {}
        NotificationChannel channel = new NotificationChannel(
            logical + "_bcw3", name,
            NotificationManager.IMPORTANCE_HIGH);
        channel.setDescription(desc);
        channel.setSound(null, null);
        nm.createNotificationChannel(channel);
    }

    private static String channelName(String logical) {
        if (CHANNEL_PUBLIC_CHAT.equals(logical)) {
            return "Public chat messages";
        }
        if (CHANNEL_ADMIN_MESSAGES.equals(logical)) {
            return "Admin team messages";
        }
        if (CHANNEL_PERSONAL_MESSAGES.equals(logical)) {
            return "Personal messages";
        }
        if (CHANNEL_ADMIN_ALERTS.equals(logical)) {
            return "BCW Admin alerts";
        }
        if (CHANNEL_UPDATES.equals(logical)) {
            return "App updates";
        }
        return ApiClient.isAdmin() ? "BCW Admin" : "BCW Tools Pro";
    }

    private static String channelDescription(String logical) {
        if (CHANNEL_PUBLIC_CHAT.equals(logical)) {
            return "New messages in BCW public chat. You can turn "
                + "these off in My profile, or here in Settings.";
        }
        if (CHANNEL_ADMIN_MESSAGES.equals(logical)) {
            return "Replies from the BCW admin team, and member "
                + "messages in the BCW Admin app.";
        }
        if (CHANNEL_PERSONAL_MESSAGES.equals(logical)) {
            return "Personal messages and friend requests from "
                + "your BCW friends.";
        }
        if (CHANNEL_ADMIN_ALERTS.equals(logical)) {
            return "New users waiting for approval, profile "
                + "approvals, WhatsApp group and YouTube channel "
                + "submissions, admin chat messages and message "
                + "reports. Each kind has its own notification.";
        }
        if (CHANNEL_UPDATES.equals(logical)) {
            return "A new BCW app version is available to install.";
        }
        return "Announcements and other BCW messages.";
    }

    private static void channel(Context ctx, NotificationManager nm,
            String logical, String category, String chosen) {
        String suffix = MODE_BCW.equals(chosen)
            ? " (BCW notification tune)"
            : MODE_SILENT.equals(chosen) ? " (silent)"
            : " (phone sound)";
        String where = ApiClient.isAdmin()
            ? "Change the sound in BCW Admin: Dashboard, then "
                + "Notification sounds."
            : "Change the sound in BCW Tools Pro: My profile, "
                + "then Notification sounds.";
        String soundWords = MODE_BCW.equals(chosen)
            ? " Sound: BCW notification tune, BCW's own sound. "
                + where
            : MODE_SILENT.equals(chosen)
            ? " Silent: these notifications appear with no "
                + "sound. " + where
            : " Sound: your phone's notification sound. " + where;
        NotificationChannel channel = new NotificationChannel(
            channelIdFor(logical, chosen),
            channelName(logical) + suffix,
            NotificationManager.IMPORTANCE_HIGH);
        channel.setDescription(
            channelDescription(logical) + soundWords);
        AudioAttributes attrs = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
            .setContentType(
                AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build();
        if (MODE_BCW.equals(chosen)) {
            channel.setSound(soundUri(ctx, category), attrs);
        } else if (MODE_SILENT.equals(chosen)) {
            channel.setSound(null, null);
            channel.enableVibration(false);
        }
        // Phone default: leave the channel sound untouched, so it
        // follows the phone's notification sound setting as it
        // changes, exactly as the pre-existing channels did.
        nm.createNotificationChannel(channel);
    }

    // ---------- posting ----------

    /**
     * One chat message, WhatsApp style. Messages for the same
     * conversationKey stack into a single MessagingStyle
     * notification; conversations group under one summary.
     * section/chat are the tap extras (see class comment).
     * channelId is a logical channel; the member's sound choice
     * picks the real channel it posts on.
     */
    public static void showMessage(Context ctx, String channelId,
            String groupKey, String conversationKey,
            String conversationTitle, String sender, String text,
            String section, String chat, long whenMillis) {
        showMessage(ctx, channelId, groupKey, conversationKey,
            conversationTitle, sender, text, section, chat,
            whenMillis, "");
    }

    public static void showMessage(Context ctx, String channelId,
            String groupKey, String conversationKey,
            String conversationTitle, String sender, String text,
            String section, String chat, long whenMillis,
            String messageId) {
        if (ctx == null || !allowed(ctx)) return;
        ensureChannels(ctx);
        String who = sender == null || sender.trim().isEmpty()
            ? conversationTitle : sender.trim();
        String body = text == null ? "" : text.trim();
        // Older payloads prefixed "Name: " to the body while the
        // name also travels as sender: keep it once only.
        if (body.startsWith(who + ": ")) {
            body = body.substring(who.length() + 2);
        }
        long when = whenMillis > 0
            ? whenMillis : System.currentTimeMillis();
        String key = groupKey + "/" + conversationKey;
        List<String[]> history;
        synchronized (CONVERSATIONS) {
            history = CONVERSATIONS.get(key);
            if (history == null) {
                history = new ArrayList<String[]>();
                CONVERSATIONS.put(key, history);
            }
            // Same sender again: join onto their last entry
            // instead of a new one, so the name is not
            // repeated for every message (owner 2026-12-21).
            if (!history.isEmpty()
                    && who.equals(history.get(
                        history.size() - 1)[0])) {
                String[] last = history.get(history.size() - 1);
                last[1] = last[1] + "\n" + body;
                last[2] = String.valueOf(when);
                // Entry [3] holds the message ids, one per
                // line, so a deleted message can be taken out
                // of the shade without touching the rest.
                last[3] = (last.length > 3 && !last[3].isEmpty()
                    ? last[3] + "," : "") + messageId;
            } else {
                history.add(new String[]{who, body,
                    String.valueOf(when), messageId});
            }
            while (history.size() > MAX_LINES) history.remove(0);
            history = new ArrayList<String[]>(history);
            String[] meta = CONV_META.get(key);
            int count = meta == null ? 1
                : Integer.parseInt(meta[7]) + 1;
            CONV_META.put(key, new String[]{groupKey,
                conversationTitle, section, chat, channelId,
                who, body, String.valueOf(count)});
        }
        // MessagingStyle with the plain-name overloads: present
        // since API 24 (our minimum), no AndroidX Person needed.
        Notification.MessagingStyle style =
            new Notification.MessagingStyle("You");
        style.setConversationTitle(conversationTitle);
        for (String[] entry : history) {
            style.addMessage(entry[1],
                Long.parseLong(entry[2]), entry[0]);
        }
        Notification.Builder builder = builder(ctx, channelId)
            .setSmallIcon(android.R.drawable.sym_action_chat)
            .setContentTitle(conversationTitle)
            // Sender name once only (owner 2026-12-21):
            // MessagingStyle already carries who sent it, so
            // the text line is the message alone, not
            // "Name: message" with the name again above it.
            .setContentText(body)
            .setStyle(style)
            .setGroup(GROUP_MESSAGES)
            .setWhen(when)
            .setShowWhen(true)
            .setContentIntent(tapIntent(ctx, section, chat,
                notificationId(key)))
            .setAutoCancel(true);
        notify(ctx, notificationId(key), builder.build());
        postMessageSummary(ctx, channelId, section, chat);
    }

    /** Public-chat message (respecting the member's own toggle). */
    public static void showPublicChatMessage(Context ctx,
            String sender, String text, long whenMillis) {
        showPublicChatMessage(ctx, sender, text, whenMillis, "");
    }

    public static void showPublicChatMessage(Context ctx,
            String sender, String text, long whenMillis,
            String messageId) {
        // Server should already respect publicChatNotifications;
        // this is the on-phone second check from My profile.
        if (!ApiClient.prefs(ctx).getBoolean(
                "bcw_public_chat_notifications", true)) {
            return;
        }
        showMessage(ctx, CHANNEL_PUBLIC_CHAT, GROUP_PUBLIC_CHAT,
            "public", "Public chat", sender, text,
            "public-chat", "public", whenMillis, messageId);
    }

    /**
     * Poll created / vote / ended, each on its own channel with
     * its own sound. The Settings On/Off choice is checked
     * here on the phone as well as on the server. Tapping opens
     * that poll (section "polls", chat = poll id).
     */
    public static void showPoll(Context ctx, String event,
            String title, String text, String pollId) {
        if (ctx == null || !allowed(ctx)) return;
        if (!pollEventOn(ctx, event)) return;
        ensureChannels(ctx);
        String logical = "vote".equals(event)
            ? CHANNEL_POLL_VOTE
            : "ended".equals(event)
                ? CHANNEL_POLL_ENDED : CHANNEL_POLL_CREATED;
        int id = notificationId(
            "poll/" + event + "/" + pollId);
        Notification.Builder builder =
            Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(ctx, logical + "_bcw3")
                : new Notification.Builder(ctx)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title == null || title.isEmpty()
                ? "Polls" : title)
            .setContentText(text)
            .setStyle(new Notification.BigTextStyle()
                .bigText(text))
            .setGroup(GROUP_POLLS)
            .setContentIntent(tapIntent(ctx, "polls",
                pollId == null ? "" : pollId, id))
            .setAutoCancel(true);
        synchronized (POSTED) { POSTED.put(id, "polls"); }
        notify(ctx, id, builder.build());
        // The channel is silent (protected pack, no plain
        // file); play this event's own sound ourselves, but
        // only when the member's channel settings allow a
        // sound: importance at least default, and no sound
        // of their own chosen in Settings (then Android
        // plays theirs and we stay quiet).
        boolean maySound = true;
        if (Build.VERSION.SDK_INT >= 26) {
            try {
                NotificationManager nm = (NotificationManager)
                    ctx.getSystemService(
                        Context.NOTIFICATION_SERVICE);
                NotificationChannel channel = nm == null ? null
                    : nm.getNotificationChannel(
                        logical + "_bcw2");
                maySound = channel != null
                    && channel.getImportance()
                        >= NotificationManager.IMPORTANCE_DEFAULT
                    && channel.getSound() == null;
            } catch (Exception ignored) {}
        }
        if (maySound) {
            ProtectedSounds.play(ctx, pollSoundRawName(logical));
        }
    }

    /** Admin-team reply to a member, or member message to admin. */
    public static void showAdminMessage(Context ctx,
            String conversationKey, String conversationTitle,
            String sender, String text, String section, String chat,
            long whenMillis) {
        showAdminMessage(ctx, conversationKey, conversationTitle,
            sender, text, section, chat, whenMillis, "");
    }

    public static void showAdminMessage(Context ctx,
            String conversationKey, String conversationTitle,
            String sender, String text, String section, String chat,
            long whenMillis, String messageId) {
        showMessage(ctx, CHANNEL_ADMIN_MESSAGES,
            GROUP_ADMIN_MESSAGES, conversationKey,
            conversationTitle, sender, text, section, chat,
            whenMillis, messageId);
    }

    /** Personal 1-to-1 message from a friend. */
    public static void showPersonalMessage(Context ctx,
            String otherUserId, String sender, String text,
            long whenMillis, String messageId) {
        showMessage(ctx, CHANNEL_PERSONAL_MESSAGES, GROUP_PERSONAL,
            otherUserId, sender, sender, text,
            "personal", otherUserId, whenMillis, messageId);
    }

    /**
     * A message was deleted for everyone (owner order
     * 2026-12-24): take exactly that message out of the
     * notification shade. Remaining messages in the same chat
     * stay, reposted silently (no second sound). When nothing
     * remains, the chat notification and, if it was the last
     * chat, the group summary are cancelled. If this process
     * has no memory of the chat (phone restarted), the whole
     * chat notification is cancelled: privacy first, a deleted
     * message must never stay readable in the shade.
     * scope: public_chat / admin_thread / personal.
     * conversationId: for admin_thread in BCW Admin the
     * member's user id; for personal the friend's user id.
     */
    public static void removeDeletedMessage(Context ctx,
            String scope, String messageId, String conversationId,
            boolean clearAll) {
        if (ctx == null) return;
        String groupKey;
        String convKey;
        if ("public_chat".equals(scope)) {
            groupKey = GROUP_PUBLIC_CHAT; convKey = "public";
        } else if ("personal".equals(scope)) {
            groupKey = GROUP_PERSONAL;
            convKey = conversationId == null ? "" : conversationId;
        } else {
            groupKey = GROUP_ADMIN_MESSAGES;
            convKey = ApiClient.isAdmin()
                && conversationId != null && !conversationId.isEmpty()
                ? conversationId : "admin-team";
        }
        if (clearAll && ApiClient.isAdmin()
                && "admin_thread".equals(scope)
                && (conversationId == null
                    || conversationId.isEmpty())) {
            clearGroup(ctx, GROUP_ADMIN_MESSAGES);
            return;
        }
        if (clearAll && (conversationId == null
                || conversationId.isEmpty()
                || "public_chat".equals(scope)
                || !ApiClient.isAdmin())) {
            clearGroup(ctx, groupKey);
            return;
        }
        // clearAll for ONE conversation (one member thread
        // cleared in BCW Admin): fall through with an empty
        // message id, which cancels only that chat below.
        if (convKey.isEmpty()) return;
        String key = groupKey + "/" + convKey;
        List<String[]> history;
        String[] meta;
        boolean found = false;
        synchronized (CONVERSATIONS) {
            List<String[]> stored = CONVERSATIONS.get(key);
            meta = CONV_META.get(key);
            if (stored != null && messageId != null
                    && !messageId.isEmpty()) {
                java.util.Iterator<String[]> it =
                    stored.iterator();
                while (it.hasNext()) {
                    String[] entry = it.next();
                    if (entry.length < 4 || entry[3].isEmpty()) {
                        continue;
                    }
                    String[] ids = entry[3].split(",");
                    int at = -1;
                    for (int i = 0; i < ids.length; i++) {
                        if (messageId.equals(ids[i])) at = i;
                    }
                    if (at < 0) continue;
                    found = true;
                    String[] lines = entry[1].split("\n", -1);
                    StringBuilder text = new StringBuilder();
                    StringBuilder keptIds = new StringBuilder();
                    for (int i = 0; i < ids.length; i++) {
                        if (i == at) continue;
                        if (keptIds.length() > 0) {
                            keptIds.append(",");
                            text.append("\n");
                        }
                        keptIds.append(ids[i]);
                        if (i < lines.length) text.append(lines[i]);
                    }
                    if (keptIds.length() == 0) {
                        it.remove();
                    } else {
                        entry[1] = text.toString();
                        entry[3] = keptIds.toString();
                    }
                }
            }
            if (found && meta != null) {
                int count = Math.max(0,
                    Integer.parseInt(meta[7]) - 1);
                meta[7] = String.valueOf(count);
                if (!stored.isEmpty()) {
                    String[] last = stored.get(stored.size() - 1);
                    meta[5] = last[0];
                    String[] lines = last[1].split("\n", -1);
                    meta[6] = lines[lines.length - 1];
                }
            }
            history = stored == null ? null
                : new ArrayList<String[]>(stored);
            if (history != null && history.isEmpty()) {
                CONVERSATIONS.remove(key);
                CONV_META.remove(key);
                meta = null;
            }
        }
        NotificationManager nm = (NotificationManager)
            ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (!found || history == null || history.isEmpty()) {
            // Not in memory, or nothing left: cancel this
            // chat's notification outright.
            try { nm.cancel(notificationId(key)); }
            catch (Exception ignored) {}
            synchronized (CONVERSATIONS) {
                CONVERSATIONS.remove(key);
                CONV_META.remove(key);
            }
            refreshSummaryAfterRemoval(ctx, nm);
            return;
        }
        // Repost what remains, silently.
        ensureChannels(ctx);
        Notification.MessagingStyle style =
            new Notification.MessagingStyle("You");
        style.setConversationTitle(meta[1]);
        for (String[] entry : history) {
            style.addMessage(entry[1],
                Long.parseLong(entry[2]), entry[0]);
        }
        Notification.Builder builder = builder(ctx, meta[4])
            .setSmallIcon(android.R.drawable.sym_action_chat)
            .setContentTitle(meta[1])
            .setContentText(meta[6])
            .setStyle(style)
            .setGroup(GROUP_MESSAGES)
            .setWhen(Long.parseLong(
                history.get(history.size() - 1)[2]))
            .setShowWhen(true)
            .setContentIntent(tapIntent(ctx, meta[2], meta[3],
                notificationId(key)))
            .setAutoCancel(true)
            .setOnlyAlertOnce(true);
        builder.setSound(null);
        notify(ctx, notificationId(key), builder.build());
        postMessageSummary(ctx, meta[4], meta[2], meta[3]);
    }

    private static void refreshSummaryAfterRemoval(Context ctx,
            NotificationManager nm) {
        String channelId = null, section = "", chat = "";
        synchronized (CONVERSATIONS) {
            for (String[] meta : CONV_META.values()) {
                channelId = meta[4]; section = meta[2];
                chat = meta[3];
            }
        }
        if (channelId != null) {
            postMessageSummary(ctx, channelId, section, chat);
            return;
        }
        // Nothing in memory: if the shade holds only the group
        // summary now, take that away too.
        try {
            if (Build.VERSION.SDK_INT >= 23) {
                android.service.notification.StatusBarNotification[]
                    active = nm.getActiveNotifications();
                boolean onlySummary = active.length > 0;
                for (android.service.notification
                        .StatusBarNotification sbn : active) {
                    if (sbn.getId()
                            != summaryId(GROUP_MESSAGES)) {
                        onlySummary = false;
                    }
                }
                if (onlySummary) {
                    nm.cancel(summaryId(GROUP_MESSAGES));
                }
            }
        } catch (Exception ignored) {}
    }

    /**
     * One admin alert kind (waiting users, reports, ...), grouped
     * under the BCW Admin summary. Keeps the caller's stable
     * notification id so each kind replaces only itself.
     */
    public static void showAdminAlert(Context ctx, int id,
                                      String section, String text) {
        showAdminAlert(ctx, id, section, "", text);
    }

    /** Admin alert whose tap opens one exact place: section
     *  plus chat id (e.g. chat-thread + the member's user id),
     *  never just the section list (owner fault 2026-12-29). */
    public static void showAdminAlert(Context ctx, int id,
                                      String section, String chat,
                                      String text) {
        if (ctx == null || !allowed(ctx)) return;
        ensureChannels(ctx);
        Notification.Builder builder =
            builder(ctx, CHANNEL_ADMIN_ALERTS)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("BCW Admin")
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle()
                    .bigText(text))
                .setGroup(GROUP_ADMIN_ALERTS)
                .setContentIntent(tapIntent(ctx, section,
                    chat == null ? "" : chat, id))
                .setAutoCancel(true);
        synchronized (POSTED) { POSTED.put(id, section); }
        notify(ctx, id, builder.build());
        rememberLine(GROUP_ADMIN_ALERTS, text);
        postSummary(ctx, CHANNEL_ADMIN_ALERTS, GROUP_ADMIN_ALERTS,
            "BCW Admin", section, chat == null ? "" : chat);
    }

    /** Plain one-off notification (update available, announcement). */
    public static void showSimple(Context ctx, String channelId,
            int id, String title, String text, String section,
            String chat) {
        if (ctx == null || !allowed(ctx)) return;
        ensureChannels(ctx);
        Notification.Builder builder = builder(ctx, channelId)
            .setSmallIcon(
                android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(new Notification.BigTextStyle().bigText(text))
            .setContentIntent(tapIntent(ctx, section, chat, id))
            .setAutoCancel(true);
        synchronized (POSTED) { POSTED.put(id, section); }
        notify(ctx, id, builder.build());
    }

    /**
     * Opening the notified place itself (tapping the
     * notification or opening that chat/section in the app)
     * clears its notification from the shade (owner
     * 2026-12-24). Other places stay.
     */
    public static void clearForSection(Context ctx, String section,
                                       String chat) {
        if (ctx == null || section == null || section.isEmpty()) {
            return;
        }
        java.util.List<String> drop = new ArrayList<String>();
        synchronized (CONVERSATIONS) {
            for (Map.Entry<String, String[]> e
                    : CONV_META.entrySet()) {
                String[] meta = e.getValue();
                if (section.equals(meta[2])
                        && (chat == null || chat.isEmpty()
                            || chat.equals(meta[3])
                            || "chat-thread".equals(section))) {
                    drop.add(e.getKey());
                }
            }
            for (String key : drop) {
                CONVERSATIONS.remove(key);
                CONV_META.remove(key);
            }
        }
        java.util.List<Integer> ids = new ArrayList<Integer>();
        synchronized (POSTED) {
            java.util.Iterator<Map.Entry<Integer, String>> it =
                POSTED.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<Integer, String> e = it.next();
                if (section.equals(e.getValue())) {
                    ids.add(e.getKey());
                    it.remove();
                }
            }
        }
        try {
            NotificationManager nm = (NotificationManager)
                ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                for (String key : drop) {
                    nm.cancel(notificationId(key));
                }
                for (Integer id : ids) nm.cancel(id.intValue());
                boolean anyLeft;
                synchronized (CONVERSATIONS) {
                    anyLeft = !CONV_META.isEmpty();
                }
                if (!anyLeft) {
                    nm.cancel(summaryId(GROUP_MESSAGES));
                }
            }
        } catch (Exception ignored) {}
    }

    /**
     * Forget one place's stacked messages (chat opened /
     * cleared): its conversations leave the message group,
     * their notifications are cancelled, and the summary is
     * reposted with the remaining total, or removed when
     * nothing is left. Other chats stay grouped.
     */
    public static void clearGroup(Context ctx, String groupKey) {
        List<String> drop = new ArrayList<String>();
        String channelId = null, section = "", chat = "";
        synchronized (CONVERSATIONS) {
            for (Map.Entry<String, String[]> e
                    : CONV_META.entrySet()) {
                if (groupKey.equals(e.getValue()[0])) {
                    drop.add(e.getKey());
                } else {
                    channelId = e.getValue()[4];
                    section = e.getValue()[2];
                    chat = e.getValue()[3];
                }
            }
            for (String key : drop) {
                CONVERSATIONS.remove(key);
                CONV_META.remove(key);
            }
        }
        synchronized (GROUP_LINES) { GROUP_LINES.remove(groupKey); }
        try {
            NotificationManager nm = (NotificationManager)
                ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                for (String key : drop) {
                    nm.cancel(notificationId(key));
                }
                if (channelId == null) {
                    nm.cancel(summaryId(GROUP_MESSAGES));
                    nm.cancel(summaryId(groupKey));
                }
            }
        } catch (Exception ignored) {}
        if (channelId != null) {
            postMessageSummary(ctx, channelId, section, chat);
        }
    }

    /**
     * The one message-group summary, WhatsApp style: app name
     * and total messages on the outside; expanding shows one
     * line per chat (place, count, latest sender and message,
     * name once), and Android expands the group into each
     * chat's own notification underneath.
     */
    private static void postMessageSummary(Context ctx,
            String channelId, String section, String chat) {
        int total = 0;
        List<String> lines = new ArrayList<String>();
        synchronized (CONVERSATIONS) {
            for (String[] meta : CONV_META.values()) {
                int count = Integer.parseInt(meta[7]);
                total += count;
                lines.add(meta[1]
                    + (count > 1 ? " (" + count + " messages)" : ""));
            }
        }
        if (total == 0) return;
        String appName = ApiClient.isAdmin()
            ? "BCW Admin" : "BCW Tools Pro";
        String totalWords = total == 1
            ? "1 new message" : total + " new messages";
        Notification.InboxStyle inbox =
            new Notification.InboxStyle();
        inbox.setBigContentTitle(appName);
        for (String line : lines) inbox.addLine(line);
        inbox.setSummaryText(totalWords);
        Notification.Builder builder = builder(ctx, channelId)
            .setSmallIcon(android.R.drawable.sym_action_chat)
            .setContentTitle(appName)
            .setContentText(totalWords)
            .setStyle(inbox)
            .setGroup(GROUP_MESSAGES)
            .setGroupSummary(true)
            .setContentIntent(tapIntent(ctx, section, chat,
                summaryId(GROUP_MESSAGES)))
            .setAutoCancel(true);
        // The message itself makes the sound; the summary must
        // not chime a second time for the same message.
        builder.setSound(null);
        if (Build.VERSION.SDK_INT >= 26) {
            builder.setGroupAlertBehavior(
                Notification.GROUP_ALERT_CHILDREN);
        } else {
            builder.setOnlyAlertOnce(true);
        }
        notify(ctx, summaryId(GROUP_MESSAGES), builder.build());
    }

    // ---------- internals ----------

    private static String summaryTitle(String groupKey) {
        if (GROUP_PUBLIC_CHAT.equals(groupKey)) return "Public chat";
        if (GROUP_ADMIN_MESSAGES.equals(groupKey)) {
            return ApiClient.isAdmin()
                ? "Admin team messages" : "Message Admin team";
        }
        return "BCW Admin";
    }

    private static void rememberLine(String groupKey, String line) {
        synchronized (GROUP_LINES) {
            List<String> lines = GROUP_LINES.get(groupKey);
            if (lines == null) {
                lines = new ArrayList<String>();
                GROUP_LINES.put(groupKey, lines);
            }
            lines.remove(line);
            lines.add(line);
            while (lines.size() > MAX_LINES) lines.remove(0);
        }
    }

    /** Group summary with InboxStyle lines, WhatsApp style. */
    private static void postSummary(Context ctx, String channelId,
            String groupKey, String title, String section,
            String chat) {
        List<String> lines;
        synchronized (GROUP_LINES) {
            List<String> stored = GROUP_LINES.get(groupKey);
            lines = stored == null
                ? new ArrayList<String>()
                : new ArrayList<String>(stored);
        }
        if (lines.isEmpty()) return;
        Notification.InboxStyle inbox =
            new Notification.InboxStyle();
        inbox.setBigContentTitle(title);
        for (String line : lines) inbox.addLine(line);
        inbox.setSummaryText(lines.size() == 1
            ? "1 new message" : lines.size() + " new messages");
        Notification.Builder builder = builder(ctx, channelId)
            .setSmallIcon(android.R.drawable.sym_action_chat)
            .setContentTitle(title)
            .setContentText(lines.get(lines.size() - 1))
            .setStyle(inbox)
            .setGroup(groupKey)
            .setGroupSummary(true)
            .setContentIntent(tapIntent(ctx, section, chat,
                summaryId(groupKey)))
            .setAutoCancel(true);
        // The message itself makes the sound; the summary must
        // not chime a second time for the same message.
        builder.setSound(null);
        if (Build.VERSION.SDK_INT >= 26) {
            builder.setGroupAlertBehavior(
                Notification.GROUP_ALERT_CHILDREN);
        } else {
            builder.setOnlyAlertOnce(true);
        }
        notify(ctx, summaryId(groupKey), builder.build());
    }

    /**
     * Builder on the real channel for the member's sound choice.
     * Before Android 8 there are no channels, so the chosen sound
     * is set on the notification itself.
     */
    private static Notification.Builder builder(Context ctx,
                                                String logical) {
        String category = categoryOf(logical);
        String chosen = mode(ctx, category);
        if (Build.VERSION.SDK_INT >= 26) {
            return new Notification.Builder(ctx,
                channelIdFor(logical, chosen));
        }
        Notification.Builder builder =
            new Notification.Builder(ctx);
        if (MODE_BCW.equals(chosen)) {
            builder.setSound(soundUri(ctx, category));
        } else if (MODE_PHONE.equals(chosen)) {
            Uri phone = RingtoneManager.getDefaultUri(
                RingtoneManager.TYPE_NOTIFICATION);
            if (phone != null) builder.setSound(phone);
        }
        // Silent: no sound set, the notification still appears.
        return builder;
    }

    private static void notify(Context ctx, int id,
                               Notification notification) {
        NotificationManager nm = (NotificationManager)
            ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.notify(id, notification);
    }

    /**
     * Tap intent: opens MainActivity with section/chat extras.
     * A data URI per destination keeps PendingIntents distinct;
     * admin taps also carry the legacy section extra.
     */
    static PendingIntent tapIntent(Context ctx, String section,
                                   String chat, int requestCode) {
        Intent open = new Intent(ctx, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK
            | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        String safeSection = section == null ? "" : section;
        String safeChat = chat == null ? "" : chat;
        open.putExtra(EXTRA_SECTION, safeSection);
        open.putExtra(EXTRA_CHAT, safeChat);
        if (ApiClient.isAdmin() && !safeSection.isEmpty()) {
            open.putExtra(AdminNotify.EXTRA_SECTION, safeSection);
        }
        open.setData(Uri.parse("bcw://notification/"
            + Uri.encode(safeSection) + "/" + Uri.encode(safeChat)));
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        return PendingIntent.getActivity(ctx, requestCode, open,
            flags);
    }

    /** Stable positive id per conversation (never the summary id). */
    static int notificationId(String key) {
        return 6000 + (Math.abs(key.hashCode()) % 90000);
    }

    static int summaryId(String groupKey) {
        return 1000 + (Math.abs(groupKey.hashCode()) % 900);
    }
}
