package __PACKAGE__;

import android.app.Activity;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Flash / Class 0 SIM message screen (owner order
 * 2026-12-26): the message appears on screen first and is
 * NOT in the inbox yet. Save puts it in the inbox once;
 * Cancel, and Back, save nothing. Several pending flash
 * messages are shown one at a time, oldest first (the one
 * tapped in the shade first). Standalone like the call
 * screen: no BCW login or update gate in the way, shows
 * over the lock screen like a classic flash message, while
 * the shade notification itself hides the body when locked.
 */
public class BcwFlashSmsActivity extends Activity {
    private String currentKey = "";
    private String shownSignature = "";
    private boolean busy;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
            | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
            | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        }
        showFromIntent(getIntent());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        showFromIntent(intent);
    }

    @Override protected void onResume() {
        super.onResume();
        // Queue may have changed while paused (another flash
        // arrived, or this one expired): show the truth.
        if (!busy) show(currentKey);
    }

    private void showFromIntent(Intent intent) {
        String key = intent == null ? null
            : intent.getStringExtra("flashKey");
        show(key == null ? "" : key);
    }

    private int dp(int value) {
        return (int) (value
            * getResources().getDisplayMetrics().density + 0.5f);
    }

    /** Show the named pending flash message, else the
     *  oldest pending one; finish when none is left. */
    private void show(String preferredKey) {
        java.util.List<BcwSms.FlashEntry> queue =
            BcwSms.flashQueue(this);
        if (queue.isEmpty()) {
            finish();
            return;
        }
        BcwSms.FlashEntry current = queue.get(0);
        int index = 0;
        for (int i = 0; i < queue.size(); i++) {
            if (queue.get(i).key.equals(preferredKey)) {
                current = queue.get(i);
                index = i;
                break;
            }
        }
        String signature = current.key + "/" + queue.size()
            + "/" + index;
        if (signature.equals(shownSignature)) return;
        shownSignature = signature;
        currentKey = current.key;
        final BcwSms.FlashEntry entry = current;
        final int total = queue.size();
        final int position = index + 1;
        // It is on screen now; its shade notification has
        // done its job.
        BcwSms.cancelFlashNotificationFor(this, entry.key);

        String name = BcwPhone.contactNameFor(this, entry.address);
        final String identity =
            BcwPhone.identity(this, name, entry.address);

        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(24), dp(20), dp(24));
        scroll.addView(root);

        TextView heading = new TextView(this);
        heading.setText("Flash message");
        heading.setTextSize(24);
        if (Build.VERSION.SDK_INT >= 28) {
            heading.setAccessibilityHeading(true);
        }
        heading.setFocusable(true);
        root.addView(heading);

        if (total > 1) {
            TextView count = new TextView(this);
            count.setText("Flash message " + position + " of "
                + total + ".");
            count.setTextSize(16);
            count.setFocusable(true);
            root.addView(count);
        }

        TextView from = new TextView(this);
        from.setText("From " + identity);
        from.setTextSize(18);
        from.setFocusable(true);
        from.setPadding(0, dp(12), 0, 0);
        root.addView(from);

        final TextView message = new TextView(this);
        message.setText(entry.body);
        message.setTextSize(20);
        message.setFocusable(true);
        message.setPadding(0, dp(16), 0, dp(8));
        // One swipe stop speaks the whole message with who
        // sent it, even if the body itself is long.
        message.setContentDescription("Flash message from "
            + identity + ". " + entry.body);
        root.addView(message);

        final TextView status = new TextView(this);
        status.setTextSize(16);
        status.setFocusable(true);
        root.addView(status);

        Button save = new Button(this);
        save.setText("Save to inbox");
        save.setContentDescription("Save to inbox. Saves this "
            + "flash message in BCW Phone Messages.");
        save.setMinHeight(dp(56));
        LinearLayout.LayoutParams saveParams =
            new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        saveParams.topMargin = dp(20);
        save.setLayoutParams(saveParams);
        save.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (busy) return;
                busy = true;
                boolean saved = BcwSms.saveFlashToInbox(
                    BcwFlashSmsActivity.this, entry);
                busy = false;
                if (saved) {
                    announce("Saved to inbox.");
                    show("");
                } else {
                    status.setText("This flash message could "
                        + "not be saved. Saving works when "
                        + "BCW Phone is the default messages "
                        + "app. It is still here; try Save "
                        + "again, or Cancel.");
                    status.announceForAccessibility(
                        status.getText());
                    status.requestFocus();
                }
            }
        });
        root.addView(save);

        Button cancel = new Button(this);
        cancel.setText("Cancel");
        cancel.setContentDescription("Cancel. Do not save "
            + "this flash message.");
        cancel.setMinHeight(dp(56));
        LinearLayout.LayoutParams cancelParams =
            new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        cancelParams.topMargin = dp(12);
        cancel.setLayoutParams(cancelParams);
        cancel.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                discardCurrent();
            }
        });
        root.addView(cancel);

        setContentView(scroll);
        // Screen reader lands on the message itself first.
        message.requestFocus();
        message.post(new Runnable() {
            public void run() {
                message.announceForAccessibility(
                    "Flash message from " + identity + ". "
                        + entry.body
                        + " Save to inbox, or Cancel.");
            }
        });
    }

    private void discardCurrent() {
        if (busy) return;
        BcwSms.removeFlash(this, currentKey);
        announce("Flash message not saved.");
        show("");
    }

    private void announce(String text) {
        Toast.makeText(this, text, Toast.LENGTH_LONG).show();
    }

    /** Back saves nothing, exactly like Cancel. */
    @Override public void onBackPressed() {
        discardCurrent();
    }
}
