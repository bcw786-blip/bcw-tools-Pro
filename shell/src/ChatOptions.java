package __PACKAGE__;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.view.View;
import org.json.JSONObject;

/**
 * Long-press message options for chat (public chat, Message Admin
 * team, BCW Admin thread + public moderation). A message is ONE
 * swipe stop whose label ends with "Long press for options."; a
 * screen-reader double-tap-and-hold (long click) opens an options
 * dialog, so there are no per-message Reply / View profile /
 * Delete buttons to swipe past. A dialog (not a new screen) is
 * used on purpose: navigating away would run the chat screen's
 * onHide, stopping polling and discarding a voice recording.
 */
public final class ChatOptions {
    private ChatOptions() {}

    // ---------- delete-for-me / clear-for-me (phone prefs only) ----------
    // Stored ONLY on this phone, scoped to the signed-in account:
    // hidden message ids + the public-chat cleared-before seq.
    // Zero hosting cost, no backend table; other members and the
    // admin team still see everything, and the messages come back
    // on a reinstall or another phone. Only an admin delete/clear
    // removes messages from hosting for everyone.
    public static final String SCOPE_PUBLIC = "public";
    public static final String SCOPE_THREAD = "thread";
    private static final int MAX_HIDDEN_IDS = 500;

    private static String accountKey(MainActivity act) {
        String email = ApiClient.pref(act, "bcw_user_email")
            .trim().toLowerCase(java.util.Locale.US);
        return email.isEmpty() ? "me" : email;
    }

    private static String hiddenKey(MainActivity act, String scope) {
        return "bcw_hidden_" + scope + "_" + accountKey(act);
    }

    /** True when this member deleted the message for themselves. */
    public static boolean isHidden(MainActivity act, String scope,
                                   String messageId) {
        if (messageId == null || messageId.isEmpty()) return false;
        String stored = ApiClient.pref(act, hiddenKey(act, scope));
        for (String id : stored.split("\n")) {
            if (id.equals(messageId)) return true;
        }
        return false;
    }

    /** Delete-for-me: remember the id on this phone only. */
    public static void hide(MainActivity act, String scope,
                            String messageId) {
        if (messageId == null || messageId.isEmpty()
                || isHidden(act, scope, messageId)) return;
        String stored = ApiClient.pref(act, hiddenKey(act, scope));
        java.util.List<String> ids =
            new java.util.ArrayList<String>();
        for (String id : stored.split("\n")) {
            if (!id.isEmpty()) ids.add(id);
        }
        ids.add(messageId);
        while (ids.size() > MAX_HIDDEN_IDS) ids.remove(0);
        StringBuilder sb = new StringBuilder();
        for (String id : ids) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(id);
        }
        ApiClient.putPref(act, hiddenKey(act, scope), sb.toString());
    }

    /** Public-chat seq this member cleared up to (0 = never). */
    public static long clearedPublicSeq(MainActivity act) {
        try {
            return Long.parseLong(ApiClient.pref(act,
                "bcw_cleared_public_seq_" + accountKey(act)));
        } catch (Exception e) {
            return 0;
        }
    }

    /** Clear-for-me: hide public messages up to this seq, phone only. */
    public static void clearPublicForMe(MainActivity act, long seq) {
        clearForMe(act, SCOPE_PUBLIC, seq);
    }
    public static long clearedSeq(MainActivity act, String scope) {
        if (SCOPE_PUBLIC.equals(scope)) return clearedPublicSeq(act);
        try {
            return Long.parseLong(ApiClient.pref(act,
                "bcw_cleared_" + scope + "_seq_" + accountKey(act)));
        } catch (Exception e) { return 0; }
    }
    public static void clearForMe(MainActivity act, String scope,
                                  long seq) {
        if (seq > clearedSeq(act, scope)) {
            ApiClient.putPref(act,
                (SCOPE_PUBLIC.equals(scope)
                    ? "bcw_cleared_public_seq_"
                    : "bcw_cleared_" + scope + "_seq_")
                    + accountKey(act),
                String.valueOf(seq));
        }
    }

    /** Append the long-press hint to a message label. */
    public static String hint(String label) {
        String text = label == null ? "" : label.trim();
        if (text.endsWith(".") || text.endsWith("!")
                || text.endsWith("?")) {
            return text + " Long press for options.";
        }
        return text + ". Long press for options.";
    }

    /** Long press (double-tap-and-hold) on a message opens options. */
    public static void attach(final View view, final Ui.Action open) {
        view.setLongClickable(true);
        view.setOnLongClickListener(new View.OnLongClickListener() {
            public boolean onLongClick(View v) {
                Ui.activate(v, open);
                return true;
            }
        });
    }

    /** Options dialog: one swipe per option, Cancel at the end. */
    public static void show(final MainActivity act, String title,
                            String[] labels,
                            final Ui.Action[] actions) {
        new AlertDialog.Builder(act)
            .setTitle(title)
            .setItems(labels, new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface dialog, int which) {
                    if (which >= 0 && which < actions.length
                            && actions[which] != null) {
                        actions[which].run();
                    }
                }
            })
            .setNegativeButton("Cancel", null)
            .show();
    }

    /** Copy message text; announced on the chat screen. */
    public static void copy(MainActivity act, Ui.Screen screen,
                            String text) {
        ClipboardManager cm = (ClipboardManager)
            act.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("BCW message",
                text == null ? "" : text));
        }
        screen.ok("Message copied.");
    }

    /**
     * Confirm once, then run a delete. The wording says who the
     * delete affects: "Delete for me" hides it on this side only;
     * an admin delete removes it for everyone.
     */
    public static void confirmDelete(final MainActivity act,
                                     String title, String message,
                                     String confirmLabel,
                                     final Ui.Action doDelete) {
        new AlertDialog.Builder(act)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(confirmLabel,
                new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface dialog,
                                        int which) {
                        doDelete.run();
                    }
                })
            .setNegativeButton("Cancel", null)
            .show();
    }

    /** Confirm twice before clearing a whole chat. */
    public static void confirmTwice(final MainActivity act,
                                    final String title,
                                    final String message,
                                    final String confirmLabel,
                                    final Ui.Action doClear) {
        new AlertDialog.Builder(act)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton("Continue",
                new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface dialog,
                                        int which) {
                        new AlertDialog.Builder(act)
                            .setTitle("Are you sure?")
                            .setMessage(message
                                + " This cannot be undone.")
                            .setPositiveButton(confirmLabel,
                                new DialogInterface
                                        .OnClickListener() {
                                    public void onClick(
                                            DialogInterface d2,
                                            int w2) {
                                        doClear.run();
                                    }
                                })
                            .setNegativeButton("Cancel", null)
                            .show();
                    }
                })
            .setNegativeButton("Cancel", null)
            .show();
    }

    /**
     * POST a delete (for-me or admin hard delete), remove the
     * message view, and announce the server's plain result.
     */
    public static void deleteMessage(final MainActivity act,
                                     final Ui.Screen screen,
                                     String deletePath,
                                     final View messageView) {
        ApiClient.post(act, deletePath, new JSONObject(),
                new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                VoiceNote.stopPlaying();
                if (messageView != null) screen.remove(messageView);
                String msg = ApiClient.s(data, "message");
                screen.ok(msg.isEmpty() ? "Message deleted." : msg);
            }
            public void onError(ApiClient.ApiException e) {
                screen.err(e.status == 0
                    ? "Message not deleted. Chat needs internet "
                        + "and you are offline now."
                    : e.getMessage());
            }
        });
    }
}
