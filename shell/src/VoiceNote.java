package __PACKAGE__;

import android.content.Context;
import android.content.Intent;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.accessibility.AccessibilityNodeInfo;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.security.MessageDigest;
import java.util.Locale;
import org.json.JSONObject;

/**
 * Voice notes for the Message Admin team thread ONLY (never public
 * chat): tap Record voice note and focus moves straight to Send
 * voice note, with Cancel recording one swipe before Send. Send stops
 * the recording and uploads it at once (no compress step: the
 * m4a/AAC is recorded at about 24 kbps mono, roughly 180 KB per
 * minute, 360 KB for the 2 minute maximum). Stop recording and
 * preview stays available for anyone who wants to listen first.
 * The recording time is in the status line and announced every
 * 15 seconds. The same helper plays received voice notes in the
 * member thread and in BCW Admin; deleting one is a long-press
 * option on the message (ChatOptions), not a per-message button.
 *
 * Received voice messages render as three swipe stops: the
 * message line (sender/You, voice message, date/time,
 * duration), then a Play button only, then a progress line
 * (0:00 / 0:14, percent) that updates during playback. Voice
 * audio auto-downloads in the background when a chat renders
 * (prefetch) into a persistent on-phone cache keyed by the
 * audio path/message id, so Play is instant; your own sent
 * voice message is cached from the local file on send.
 * Recording: press-and-hold speaks nothing during the hold
 * (start bell only), release sends, slide left while holding
 * cancels; tap-to-record with Cancel recording stays.
 *
 * Attachment mode (addOptionalAttachment, report screen): the same
 * record / cancel / stop-and-preview / re-record / delete flow, but
 * there is no Send voice note button of its own. The screen's own
 * Send button (setExternalSendButton, placed BEFORE this section
 * like Send message in the thread) takes focus while recording,
 * Cancel recording is one swipe before it, and tapping it
 * stops the recording and sends the whole form with the voice
 * note attached (prepareAttachment / putAttachment). The voice
 * note is optional there: no recording is fine.
 */
public final class VoiceNote {
    public interface SentListener {
        void onSent(JSONObject message);
        default void onSending(long durationMs) {}
        /** Optimistic item + transfer id (percent / cancel
         *  via Attachments.transferPercent/cancelTransfer).
         *  VoiceNote already inserted the item itself. */
        default void onSendingItem(JSONObject optimisticMessage,
                String transferId) {}
        default void onSendPending(JSONObject optimisticMessage,
                String transferId) {}
        default void onSendCancelled(
                JSONObject optimisticMessage,
                String transferId) {}
        default void onSendFailed(String message) {}
    }

    static final long MAX_DURATION_MS = 120_000L; // 2 minutes
    static final long MAX_BYTES = 1024L * 1024L; // about 1 MB
    // Owner/Admin-tagged: no 2-minute or daily limit anywhere
    // (owner order 2026-12-20); only a high technical ceiling
    // (1 hour / about 16 MB stored audio) remains.
    static final long ADMIN_MAX_DURATION_MS = 3_600_000L;
    static final long ADMIN_MAX_BYTES = 16L * 1024L * 1024L;

    private boolean unlimited() { return true; }
    // Owner order 2026-12-20 (later): no 2-minute limit for
    // anyone. Only the disclosed technical ceiling (1 hour /
    // about 16 MB for one note) applies to everyone.
    private long maxDurationMs() { return ADMIN_MAX_DURATION_MS; }
    private long maxBytes() { return ADMIN_MAX_BYTES; }
    private String limitText() {
        return "One voice note can be up to 1 hour. ";
    }

    private final MainActivity act;
    private final Ui.Screen screen;
    private final String sendPath;
    private final SentListener listener;
    private final boolean attachment;
    private Button externalSendBtn;
    private Runnable composeRefresh;
    private boolean blocked;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private android.widget.TextView statusLine;
    private Button recordBtn;
    private Button cancelBtn;
    private Button stopBtn;
    private Button previewBtn;
    private Button rerecordBtn;
    private Button deleteBtn;
    private Button sendBtn;

    private MediaRecorder recorder;
    private MediaRecorder pendingRecorder;
    private File pendingFile;
    private boolean startingRecording;
    private int startGeneration;
    private File recordingFile;
    private long startedAt;
    private long durationMs;
    private MediaPlayer previewPlayer;
    private Runnable tick;
    private int sendingCount;
    private boolean keepScreenHeld;
    private boolean holdMode;
    private boolean holdTouchActive;
    private boolean holdCancelArmed;
    private boolean holdReleasePending;
    private float holdDownX;
    private float holdDownY;
    private long suppressRecordClickUntil;
    private Button composeBtn;
    private View optimisticAnchor;

    /** Chat anchor the optimistic voice item is inserted
     *  before, so voice, text and file items stay in the
     *  order they were sent. Null keeps the old place
     *  beside the record controls (report screens). */
    public void setOptimisticAnchor(View anchor) {
        optimisticAnchor = anchor;
    }
    private boolean lastSendWasHold;

    private VoiceNote(MainActivity act, Ui.Screen screen,
                      String sendPath, SentListener listener,
                      boolean attachment) {
        this.act = act;
        this.screen = screen;
        this.sendPath = sendPath;
        this.listener = listener;
        this.attachment = attachment;
    }

    /** Label of the button that stops recording and sends. */
    private String sendLabel() {
        return attachment ? "Send report to admin team"
            : "Send voice note";
    }

    /** Add the record/preview/send section to a thread screen. */
    public static VoiceNote addTo(final MainActivity act,
                                  final Ui.Screen screen,
                                  String sendPath,
                                  SentListener listener) {
        return build(act, screen, sendPath, listener, false);
    }

    /**
     * Add the optional voice-note section to the report screen.
     * The caller places its own Send report button before this
     * section and passes it to setExternalSendButton.
     */
    public static VoiceNote addOptionalAttachment(
            final MainActivity act, final Ui.Screen screen) {
        return build(act, screen, null, null, true);
    }

    private static VoiceNote build(final MainActivity act,
                                  final Ui.Screen screen,
                                  String sendPath,
                                  SentListener listener,
                                  boolean attachment) {
        final VoiceNote voice = new VoiceNote(act, screen, sendPath,
            listener, attachment);
        if (attachment) {
            screen.subheading("Voice note (optional)");
        }
        if (attachment) screen.hint(attachment
            ? "You can also record a voice note to send with your "
                + "report. It goes only to the admin team. Tap Record "
                + "voice note, speak, then tap Send report to "
                + "admin team above: recording stops and your "
                + "report sends with the voice note. Cancel "
                + "recording is before Send report. Or press and "
                + "hold Record voice note and release to send; "
                + "slide left while holding to cancel. "
                + "\u0622\u067e \u0627\u067e\u0646\u06cc \u0631\u067e\u0648\u0631\u0679 \u06a9\u06d2 \u0633\u0627\u062a\u06be \u0648\u0627\u0626\u0633 \u0646\u0648\u0679 \u0628\u06be\u06cc \u0628\u06be\u06cc\u062c \u0633\u06a9\u062a\u06d2 \u06c1\u06cc\u06ba\u06d4 Record voice note \u067e\u0631 \u0679\u06cc\u067e \u06a9\u0631\u06cc\u06ba\u060c \u0628\u0648\u0644\u06cc\u06ba\u060c \u067e\u06be\u0631 \u0627\u0648\u067e\u0631 Send report to admin team \u067e\u0631 \u0679\u06cc\u067e \u06a9\u0631\u06cc\u06ba\u06d4"
            : voice.limitText() + "Tap "
                + "Record voice note, speak, then tap Send voice "
                + "note: it stops and sends at once. Or press "
                + "and hold Record voice note and release to "
                + "send; with TalkBack, double-tap and hold, "
                + "then release. Cancel recording is before Send. "
                + "Record voice note \u067e\u0631 \u0679\u06cc\u067e \u06a9\u0631\u06cc\u06ba\u060c \u0628\u0648\u0644\u06cc\u06ba\u060c \u067e\u06be\u0631 Send voice note \u067e\u0631 \u0679\u06cc\u067e \u06a9\u0631\u06cc\u06ba\u061b \u0631\u06cc\u06a9\u0627\u0631\u0688\u0646\u06af \u0631\u06a9 \u06a9\u0631 \u0641\u0648\u0631\u0627\u064b \u0628\u06be\u06cc\u062c \u062f\u06cc \u062c\u0627\u0626\u06d2 \u06af\u06cc\u06d4 Cancel recording \u0627\u0633 \u06a9\u06d2 \u0633\u0627\u062a\u06be \u06c1\u06d2\u06d4");
        voice.statusLine = screen.line("No voice note recorded yet.");
        voice.statusLine.setAccessibilityLiveRegion(
            View.ACCESSIBILITY_LIVE_REGION_NONE);
        if (!attachment) {
            voice.statusLine.setVisibility(View.GONE);
        }
        voice.recordBtn = screen.button(
                "Record voice note. Tap to start, or press and "
                    + "hold and release to send",
                new Ui.Action() {
            public void run() { voice.recordClicked(); }
        });
        voice.recordBtn.setLongClickable(true);
        voice.recordBtn.setOnLongClickListener(
                new View.OnLongClickListener() {
            public boolean onLongClick(View v) {
                voice.startFlow(true);
                return true;
            }
        });
        voice.recordBtn.setOnTouchListener(new View.OnTouchListener() {
            public boolean onTouch(View v, MotionEvent event) {
                return voice.recordTouch(v, event);
            }
        });
        // WhatsApp-style hold: no screen-reader long-press
        // sound/announcement or repeated status (owner
        // 2026-12-27); BCW start/release sounds unchanged.
        HoldTalkSounds.makeSilentHold(voice.recordBtn,
            new Runnable() {
                public void run() { voice.startFlow(true); }
            });
        // Cancel recording immediately BEFORE Send in swipe
        // order (owner order 2026-12-24): while recording,
        // focus lands on Send and one swipe back reaches
        // Cancel. Stop-and-preview follows for anyone who
        // wants to listen before sending.
        voice.cancelBtn = screen.button("Cancel recording",
                new Ui.Action() {
            public void run() { voice.cancelRecording(); }
        });
        voice.sendBtn = screen.button("Send voice note",
                new Ui.Action() {
            public void run() { voice.send(); }
        });
        voice.stopBtn = screen.button(
                "Stop recording and preview",
                new Ui.Action() {
            public void run() { voice.stopRecording(true); }
        });
        voice.previewBtn = screen.button("Play voice note preview",
                new Ui.Action() {
            public void run() { voice.togglePreview(); }
        });
        voice.rerecordBtn = screen.button("Re-record voice note",
                new Ui.Action() {
            public void run() {
                voice.deleteRecording(false);
                voice.startFlow(false);
            }
        });
        voice.deleteBtn = screen.button("Delete recording",
                new Ui.Action() {
            public void run() { voice.deleteRecording(true); }
        });
        voice.paint();
        return voice;
    }

    /** The report screen's Send button: focus target + sender. */
    public void setExternalSendButton(Button btn) {
        externalSendBtn = btn;
        // Cancel recording sits LEFT of Send in swipe order:
        // one swipe back from Send reaches it (owner order
        // 2026-12-24, replacing next-swipe-after-Send).
        Ui.traversalBefore(cancelBtn, btn);
    }

    /** Single compose-row button (owner 2026-12-20): empty box =
     *  Voice message, text typed = Send message, recording =
     *  Send voice note. The chat screen owns the button/label;
     *  this is called whenever recording state changes. */
    public void setComposeRefresh(Runnable r) { composeRefresh = r; }
    public boolean composeBusy() {
        // Uploading does NOT busy the compose button (owner
        // order 2026-12-24): Send is free at once for the
        // next message while this note uploads behind it.
        return recorder != null || startingRecording
            || hasAttachment();
    }
    public boolean composeRecording() {
        return recorder != null || startingRecording;
    }
    public void composeAction() {
        if (composeBusy()) send(); else recordClicked();
    }
    /** The ONE compose button also carries press-and-hold. */
    public void bindComposeButton(Button btn) {
        composeBtn = btn;
        // Cancel recording must sit in the fixed bottom bar,
        // immediately LEFT of Send in swipe order (owner
        // order 2026-12-24): one swipe back from Send reaches
        // it, and swiping forward reaches Cancel then Send.
        // Visible only while a tap recording runs (paint), so
        // the bar is unchanged the rest of the time.
        if (cancelBtn.getParent() instanceof android.view.ViewGroup
                && btn.getParent() instanceof LinearLayout) {
            LinearLayout row = (LinearLayout) btn.getParent();
            ((android.view.ViewGroup) cancelBtn.getParent())
                .removeView(cancelBtn);
            cancelBtn.setText("Cancel");
            cancelBtn.setContentDescription("Cancel recording");
            cancelBtn.setSingleLine(true);
            cancelBtn.setMaxLines(1);
            cancelBtn.setTextSize(16);
            row.addView(cancelBtn, row.indexOfChild(btn),
                Ui.barParams(act, 0.9f));
            Ui.traversalBefore(cancelBtn, btn);
        }
        btn.setLongClickable(true);
        btn.setOnLongClickListener(new View.OnLongClickListener() {
            public boolean onLongClick(View v) {
                // Hold records only while this button IS the
                // Voice message button; with text typed it is
                // Send message and a hold must not record.
                if (!composeBusy() && composeIsVoiceButton()) {
                    startFlow(true);
                }
                return true;
            }
        });
        HoldTalkSounds.makeSilentHold(btn, new Runnable() {
            public void run() {
                if (!composeBusy() && composeIsVoiceButton()) {
                    startFlow(true);
                }
            }
        });
        btn.setOnTouchListener(new View.OnTouchListener() {
            public boolean onTouch(View v, MotionEvent event) {
                return recordTouch(v, event);
            }
        });
    }
    /** True while the compose button carries the Voice
     *  message label (empty edit box), not Send message. */
    private boolean composeIsVoiceButton() {
        if (composeBtn == null) return true;
        CharSequence desc = composeBtn.getContentDescription();
        return desc != null && desc.toString()
            .startsWith("Voice message");
    }

    // Short label only (owner order 2026-12-23): full
    // instructions live in Help Centre. Holding to record
    // speaks nothing extra, only the sounds, focus stays.
    public static final String VOICE_LABEL =
        "Voice message button, hold to record, release to send, "
        + "swipe left to cancel, tap to lock";

    /** True while a press-and-hold recording is running: chat
     *  screens keep the compose button label unchanged then,
     *  so TalkBack does not speak Send/edit-box changes
     *  during the hold (bell only, owner order 2026-12-22). */
    public boolean isHoldRecording() {
        return holdMode && (recorder != null || startingRecording);
    }

    private Button sendFocusButton() {
        if (attachment && externalSendBtn != null) {
            return externalSendBtn;
        }
        // In chat the internal Send button is GONE and the
        // compose-row button IS Send voice note. Focusing the
        // hidden button lost TalkBack focus, which then fell
        // to the compose/caption edit box and spoke it during
        // recording (owner report 2026-12-23).
        return composeBtn != null ? composeBtn : sendBtn;
    }

    /** The visible record button: compose-row in chat. */
    private Button recordFocusButton() {
        return !attachment && composeBtn != null
            ? composeBtn : recordBtn;
    }

    /**
     * Attachment mode, called by the screen's Send button: stops a
     * recording in progress. True when there is no voice note
     * (optional, fine) or a usable one is ready; false when the
     * recording was too short / too large (error already shown,
     * nothing should be sent yet).
     */
    public boolean prepareAttachment() {
        if (recorder != null && !stopRecording(false)) {
            screen.err("Voice note was too short. "
                + "Please record it again, or send your report "
                + "without a voice note.");
            focusButton(recordFocusButton());
            return false;
        }
        if (hasAttachment()
                && (durationMs > maxDurationMs() + 2000
                    || recordingFile.length() > maxBytes())) {
            screen.err(unlimited()
                ? "Voice note is longer than the 1 hour "
                    + "technical limit. Please send it in two "
                    + "parts."
                : "Voice note is longer than the 1 hour "
                    + "technical limit. Please send it in two "
                    + "parts.");
            return false;
        }
        return true;
    }

    /** Attachment mode: a usable recording is waiting to send. */
    public boolean hasAttachment() {
        return recorder == null && recordingFile != null
            && recordingFile.exists() && recordingFile.length() > 0;
    }

    /** Attachment mode: put the voice note into the report body. */
    public boolean putAttachment(JSONObject payload) {
        if (!hasAttachment()) return true;
        try {
            payload.put("audioBase64", Base64.encodeToString(
                readAll(recordingFile), Base64.NO_WRAP));
            payload.put("mimeType", "audio/mp4");
            payload.put("durationMs", durationMs);
            return true;
        } catch (Exception e) {
            screen.err("Voice note could not be read. "
                + "Please record it again, or delete it and send "
                + "your report without one.");
            return false;
        }
    }

    /** Attachment mode: report sent, drop the recording. */
    public void clearAttachment() {
        deleteRecording(false);
    }

    /** Repaint after the screen comes back (recording discarded). */
    public void refresh() {
        if (!blocked) paint();
    }

    /** Blocked from messaging the admin team: no recording/sending. */
    public void setBlocked(boolean blocked) {
        this.blocked = blocked;
        if (blocked) {
            discardRecording();
            statusLine.setText("Voice notes are not available. "
                + "You cannot message the admin team right now.");
            recordBtn.setVisibility(View.GONE);
            cancelBtn.setVisibility(View.GONE);
            stopBtn.setVisibility(View.GONE);
            previewBtn.setVisibility(View.GONE);
            rerecordBtn.setVisibility(View.GONE);
            deleteBtn.setVisibility(View.GONE);
            sendBtn.setVisibility(View.GONE);
        } else {
            paint();
        }
    }

    /** Stop recorder/player and drop an unsent recording. */
    public void cleanup() {
        discardRecording();
        stopPreview();
    }

    /** Throw away the current recording without sending anything. */
    private void discardRecording() {
        discardRecording(false);
    }

    private void discardRecording(boolean playEndSound) {
        boolean wasRecording = recorder != null;
        cancelPendingStart();
        holdMode = false;
        holdCancelArmed = false;
        holdReleasePending = false;
        if (tick != null) handler.removeCallbacks(tick);
        tick = null;
        if (recorder != null) {
            try { recorder.stop(); } catch (Exception ignored) {}
            try { recorder.release(); } catch (Exception ignored) {}
            recorder = null;
        }
        unprotectLockedRecording();
        stopPreview();
        if (recordingFile != null) {
            recordingFile.delete();
            recordingFile = null;
        }
        durationMs = 0;
        if (playEndSound && wasRecording) {
            SentSound.playRecordEnd(act);
        }
    }

    private void cancelPendingStart() {
        startGeneration++;
        startingRecording = false;
        if (pendingRecorder != null) {
            try { pendingRecorder.release(); }
            catch (Exception ignored) {}
            pendingRecorder = null;
        }
        if (pendingFile != null) {
            pendingFile.delete();
            pendingFile = null;
        }
    }

    /**
     * Locked (double-tap) recording protection (owner order
     * 2026-12-24): the screen must not time out by itself
     * during a long locked note (FLAG_KEEP_SCREEN_ON, only
     * while recording), and if the member turns the screen
     * off by hand the microphone must keep recording, not
     * feed silence (mic foreground service + wake lock).
     * Press-and-hold is unchanged and uses neither.
     */
    private void protectLockedRecording(boolean hold) {
        if (hold) return;
        keepScreenHeld = true;
        protectRecording(act);
    }
    private void unprotectLockedRecording() {
        if (!keepScreenHeld) return;
        keepScreenHeld = false;
        unprotectRecording(act);
    }
    /** Shared with the Voice Recorder tool (locked/tap
     *  recording everywhere, owner order 2026-12-24). */
    public static void protectRecording(MainActivity act) {
        try {
            act.getWindow().addFlags(WindowManager.LayoutParams
                .FLAG_KEEP_SCREEN_ON);
        } catch (Exception ignored) {}
        VoiceRecordService.start(act);
    }
    public static void unprotectRecording(MainActivity act) {
        try {
            act.getWindow().clearFlags(WindowManager
                .LayoutParams.FLAG_KEEP_SCREEN_ON);
        } catch (Exception ignored) {}
        VoiceRecordService.stop(act);
    }

    /** Cancel recording: discard it, send nothing, back to Record. */
    private void cancelRecording() {
        if (!startingRecording && recorder == null
                && recordingFile == null) return;
        boolean wasRecording = recorder != null;
        discardRecording(true);
        paint();
        final String message = attachment
            ? "Recording cancelled. The voice note will not be "
                + "sent with your report."
            : "Recording cancelled. Voice note not sent.";
        if (wasRecording) {
            handler.postDelayed(new Runnable() {
                public void run() { screen.announce(message); }
            }, 240);
        } else {
            screen.announce(message);
        }
        focusButton(recordFocusButton());
    }

    /** Move input + screen-reader focus to a button. */
    private void focusButton(final Button btn) {
        handler.post(new Runnable() {
            public void run() {
                if (btn.getVisibility() != View.VISIBLE) return;
                // Already the screen-reader focus (press-and-
                // hold, or just released): asking for focus
                // again makes some readers repeat the button
                // status (owner 2026-12-27). Leave it alone.
                if (btn.isAccessibilityFocused()) return;
                btn.requestFocus();
                btn.performAccessibilityAction(
                    AccessibilityNodeInfo
                        .ACTION_ACCESSIBILITY_FOCUS,
                    null);
            }
        });
    }

    private void paint() {
        if (composeRefresh != null) composeRefresh.run();
        boolean recording = recorder != null;
        boolean hasRecording = recordingFile != null
            && recordingFile.exists() && !recording;
        recordBtn.setVisibility(!attachment || hasRecording
                || (recording && !holdMode)
            ? View.GONE : View.VISIBLE);
        if (!recording && !hasRecording) {
            // During a hold the button text is deliberately
            // left unchanged: changing the focused button's
            // label makes TalkBack speak during the hold.
            // Re-setting the same text can also raise a
            // text-changed accessibility event, so only a
            // real change is written.
            String recordLabel = "Record voice note. Tap to "
                + "start, or press and hold and release to send";
            if (!recordLabel.equals(
                    recordBtn.getText().toString())) {
                recordBtn.setText(recordLabel);
            }
        }
        // While recording: Cancel, Send (focused), Stop-and-preview.
        // After stopping / a failed send: Send stays for retry.
        sendBtn.setVisibility(View.GONE);
        cancelBtn.setVisibility((recording || startingRecording) && !holdMode ? View.VISIBLE : View.GONE);
        stopBtn.setVisibility(attachment && recording
            ? View.VISIBLE : View.GONE);
        previewBtn.setVisibility(attachment && hasRecording
            ? View.VISIBLE : View.GONE);
        rerecordBtn.setVisibility(attachment && hasRecording
            ? View.VISIBLE : View.GONE);
        deleteBtn.setVisibility(attachment && hasRecording
            ? View.VISIBLE : View.GONE);
        sendBtn.setEnabled(true);
        cancelBtn.setEnabled(true);
        if (recording) {
            sendBtn.setText("Send voice note");
        }
        if (hasRecording) {
            String length = durationText(durationMs);
            statusLine.setText("Voice note recorded, " + length
                + (attachment
                    ? ". It will be sent with your report when "
                        + "you tap Send report to admin team. "
                        + "You can also play the preview, "
                        + "re-record, or delete it."
                    : ". Tap Send voice note to send it, play "
                        + "the preview, re-record, or delete it."));
            previewBtn.setText(previewPlayer != null
                ? "Stop voice note preview, " + length
                : "Play voice note preview, " + length);
            sendBtn.setText("Send voice note, " + length);
        } else if (!recording && !startingRecording) {
            statusLine.setText(attachment
                ? "No voice note recorded. A voice note is "
                    + "optional for your report."
                : "No voice note recorded yet.");
        }
    }


    private void recordClicked() {
        if (System.currentTimeMillis() < suppressRecordClickUntil) return;
        if (holdMode && recorder != null) {
            releaseHold();
            return;
        }
        if (startingRecording) {
            if (holdMode) holdReleasePending = true;
            return;
        }
        startFlow(false);
    }

    private boolean recordTouch(View view, MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            // A hold on the Send-message state of the compose
            // button is not a voice hold: never arm it, so the
            // release cannot send a recording by surprise.
            if (view == composeBtn && !composeIsVoiceButton()
                    && !holdMode) {
                return false;
            }
            holdTouchActive = true;
            holdCancelArmed = false;
            holdDownX = event.getRawX();
            holdDownY = event.getRawY();
            if (view.getParent() != null) {
                view.getParent()
                    .requestDisallowInterceptTouchEvent(true);
            }
            return false; // tap click and long-press still work
        }
        if (action == MotionEvent.ACTION_MOVE) {
            if (holdMode && recorder != null) {
                // Slide LEFT while holding cancels (owner
                // order 2026-12-22). No speech while holding:
                // arming/disarming cancel is silent; the
                // release itself confirms with the end sound
                // and, for cancel, one announcement after.
                // Note: with TalkBack touch exploration the
                // phone may not deliver every MOVE to the app;
                // tap-to-record + Cancel recording remains
                // the guaranteed TalkBack cancel path.
                float dx = event.getRawX() - holdDownX;
                float limit = 72 * act.getResources()
                    .getDisplayMetrics().density;
                holdCancelArmed = dx < -limit;
                return true;
            }
            return false;
        }
        if (action == MotionEvent.ACTION_UP
                || action == MotionEvent.ACTION_CANCEL) {
            boolean wasTouch = holdTouchActive;
            holdTouchActive = false;
            if (view.getParent() != null) {
                view.getParent()
                    .requestDisallowInterceptTouchEvent(false);
            }
            if (holdMode && recorder != null) {
                suppressRecordClickUntil =
                    System.currentTimeMillis() + 700;
                if (action == MotionEvent.ACTION_CANCEL
                        || holdCancelArmed) {
                    cancelRecording();
                } else {
                    releaseHold();
                }
                return true;
            }
            if (holdMode && wasTouch) {
                // Released while permission/start was still pending.
                holdReleasePending = true;
                suppressRecordClickUntil =
                    System.currentTimeMillis() + 700;
                return true;
            }
        }
        return false;
    }

    private void releaseHold() {
        holdCancelArmed = false;
        lastSendWasHold = true;
        if (attachment) {
            holdMode = false;
            if (externalSendBtn != null) {
                externalSendBtn.performClick();
            } else {
                stopRecording(true);
            }
        } else {
            send();
        }
    }
    private void startFlow(final boolean hold) {
        if (startingRecording) return;
        if (recorder != null) {
            screen.announce("Already recording. Tap "
                + sendLabel() + " to stop and send.");
            return;
        }
        final boolean effectiveHold = hold && act.hasPermission(
            "android.permission.RECORD_AUDIO");
        holdMode = effectiveHold;
        // Microphone permission is asked at this moment, not before.
        // A first-time permission dialog cannot be held through, so
        // that first recording uses tap-to-send after allowing.
        act.requestNativePermission("android.permission.RECORD_AUDIO",
            new Runnable() {
                public void run() {
                    if (!act.hasPermission(
                            "android.permission.RECORD_AUDIO")) {
                        holdMode = false;
                        screen.err("Microphone permission was not "
                            + "allowed. Tap Record voice note and "
                            + "allow the microphone, or allow "
                            + "Microphone in Android Settings. "
                            + "\u0645\u0627\u0626\u06cc\u06a9\u0631\u0648\u0641\u0648\u0646 \u06a9\u06cc \u0627\u062c\u0627\u0632\u062a \u0646\u06c1\u06cc\u06ba \u0645\u0644\u06cc\u06d4 Record voice note \u067e\u0631 \u0679\u06cc\u067e \u06a9\u0631 \u06a9\u06d2 \u0645\u0627\u0626\u06cc\u06a9\u0631\u0648\u0641\u0648\u0646 \u06a9\u06cc \u0627\u062c\u0627\u0632\u062a \u062f\u06cc\u06ba\u060c \u06cc\u0627 Android Settings \u0645\u06cc\u06ba Microphone \u06a9\u06cc \u0627\u062c\u0627\u0632\u062a \u062f\u06cc\u06ba\u06d4");
                        return;
                    }
                    startRecording(effectiveHold);
                }
            });
    }

    private void startRecording(final boolean hold) {
        stopPreview();
        File file = new File(act.getCacheDir(),
            "bcw-voice-" + System.currentTimeMillis() + ".m4a");
        MediaRecorder rec = new MediaRecorder();
        try {
            rec.setAudioSource(MediaRecorder.AudioSource.MIC);
            rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
            // Low bitrate set at record time, so Send uploads the
            // file straight away with no compress step: 24 kbps
            // AAC mono is about 180 KB per minute (360 KB for
            // 2 minutes), clear enough for voice.
            rec.setAudioEncodingBitRate(24000);
            rec.setAudioSamplingRate(16000);
            rec.setAudioChannels(1);
            rec.setMaxDuration((int) maxDurationMs());
            rec.setMaxFileSize(maxBytes());
            rec.setOutputFile(file.getAbsolutePath());
            rec.setOnInfoListener(new MediaRecorder.OnInfoListener() {
                public void onInfo(MediaRecorder mr, int what,
                                   int extra) {
                    if (what == MediaRecorder
                            .MEDIA_RECORDER_INFO_MAX_DURATION_REACHED
                        || what == MediaRecorder
                            .MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED) {
                        if (holdMode) {
                            releaseHold();
                        } else {
                            stopRecording(true);
                            screen.announce("Voice note reached the "
                                + (unlimited() ? "1 hour technical "
                                    + "limit" : "2 minute limit")
                                + " and recording stopped. Tap "
                                + sendLabel() + " to send it.");
                        }
                    }
                }
            });
            rec.prepare();
        } catch (Exception e) {
            try { rec.release(); } catch (Exception ignored) {}
            file.delete();
            holdMode = false;
            screen.err("Recording could not start. Another app may "
                + "be using the microphone. Please try again.");
            return;
        }
        pendingRecorder = rec;
        pendingFile = file;
        startingRecording = true;
        holdMode = hold;
        holdCancelArmed = false;
        durationMs = 0;
        if (!hold) {
            statusLine.setText("Starting recording. "
                + "Wait for the start sound to finish, "
                + "then speak.");
        }
        paint();
        // Hold: focus is already on the held button; asking
        // for focus again makes some screen readers repeat
        // the button status mid-hold (owner 2026-12-27).
        if (!hold) focusButton(recordFocusButton());
        final int generation = ++startGeneration;
        // Exact start sound first, plus guard; microphone capture
        // begins only in beginCapture, so the cue is not recorded.
        SentSound.playRecordStartThen(act, new Runnable() {
            public void run() { beginCapture(generation, hold); }
        });
    }

    private void beginCapture(int generation, final boolean hold) {
        if (!startingRecording || generation != startGeneration
                || pendingRecorder == null) return;
        MediaRecorder rec = pendingRecorder;
        File file = pendingFile;
        pendingRecorder = null;
        pendingFile = null;
        startingRecording = false;
        // Service first, then capture: Android keeps the mic
        // alive screen-off only for a running mic foreground
        // service (locked recording only; hold unchanged).
        protectLockedRecording(hold);
        try {
            rec.start();
        } catch (Exception e) {
            unprotectLockedRecording();
            try { rec.release(); } catch (Exception ignored) {}
            file.delete();
            holdMode = false;
            paint();
            screen.err("Recording could not start. Another app may "
                + "be using the microphone. Please try again.");
            focusButton(recordFocusButton());
            return;
        }
        recorder = rec;
        recordingFile = file;
        durationMs = 0;
        holdMode = hold;
        holdCancelArmed = false;
        startedAt = System.currentTimeMillis();
        if (!hold) {
            statusLine.setText("Recording voice note, "
                + "0 seconds. " + limitText()
                + "Tap " + sendLabel()
                + " to stop and send, or Cancel recording "
                + "to discard it.");
        }
        paint();
        if (!hold) focusButton(sendFocusButton());
        tick = new Runnable() {
            public void run() {
                if (recorder == null) return;
                long elapsed = System.currentTimeMillis() - startedAt;
                if (!holdMode) {
                    statusLine.setText("Recording voice note, "
                        + durationText(elapsed)
                        + ". " + limitText()
                        + "Tap " + sendLabel()
                        + " to stop and send.");
                }
                if (elapsed >= maxDurationMs()) {
                    if (holdMode) {
                        releaseHold();
                    } else {
                        stopRecording(true);
                        screen.announce("Voice note reached the "
                            + (unlimited() ? "1 hour technical "
                                + "limit" : "2 minute limit")
                            + " and recording stopped. Tap "
                            + sendLabel() + " to send it.");
                    }
                    return;
                }
                handler.postDelayed(this, 1000);
            }
        };
        handler.postDelayed(tick, 1000);
        // Owner order 2026-12-24: starting (double-tap lock or
        // long-press hold) must not re-announce the button name
        // or description; only the start sound plays. During
        // recording the button reads "Send" only.
        if (hold && holdReleasePending) {
            holdReleasePending = false;
            // Released during the start cue: keep a minimum usable
            // capture, then auto-send as release promised.
            handler.postDelayed(new Runnable() {
                public void run() {
                    if (holdMode && recorder != null) releaseHold();
                }
            }, 850);
        }
    }

    /** Stop recording; true when a usable recording is ready. */
    private boolean stopRecording(final boolean announceResult) {
        if (startingRecording) {
            cancelPendingStart();
            holdMode = false;
            paint();
            return false;
        }
        if (recorder == null) return recordingFile != null
            && recordingFile.exists() && recordingFile.length() > 0;
        if (tick != null) handler.removeCallbacks(tick);
        tick = null;
        durationMs = System.currentTimeMillis() - startedAt;
        boolean ok = true;
        try {
            recorder.stop();
        } catch (Exception e) {
            ok = false; // stopped too quickly: no usable audio
        }
        try { recorder.release(); } catch (Exception ignored) {}
        recorder = null;
        unprotectLockedRecording();
        holdMode = false;
        holdCancelArmed = false;
        // Exact end sound only now, after recorder.stop/release,
        // so it cannot be inside the voice note.
        SentSound.playRecordEnd(act);
        if (!ok || recordingFile == null || !recordingFile.exists()
                || recordingFile.length() == 0 || durationMs < 700) {
            if (recordingFile != null) recordingFile.delete();
            recordingFile = null;
            durationMs = 0;
            paint();
            if (announceResult) {
                handler.postDelayed(new Runnable() {
                    public void run() {
                        screen.err("Voice note was too short. "
                            + "Please record it again.");
                        focusButton(recordFocusButton());
                    }
                }, 240);
            }
            return false;
        }
        if (durationMs > maxDurationMs()) {
            durationMs = maxDurationMs();
        }
        paint();
        if (announceResult) {
            final String message =
                "Recording stopped. Voice note recorded, "
                + durationText(durationMs) + ". Tap " + sendLabel()
                + (attachment
                    ? " to send your report with it, or play "
                        + "the preview."
                    : " to send it, or play the preview.");
            handler.postDelayed(new Runnable() {
                public void run() {
                    screen.announce(message);
                    focusButton(sendFocusButton());
                }
            }, 240);
        }
        return true;
    }

    private void togglePreview() {
        if (previewPlayer != null) {
            stopPreview();
            paint();
            screen.announce("Preview stopped.");
            return;
        }
        if (recordingFile == null || !recordingFile.exists()) return;
        try {
            MediaPlayer player = new MediaPlayer();
            player.setDataSource(recordingFile.getAbsolutePath());
            player.setOnCompletionListener(
                new MediaPlayer.OnCompletionListener() {
                    public void onCompletion(MediaPlayer mp) {
                        stopPreview();
                        paint();
                        screen.announce("Voice note preview finished.");
                    }
                });
            player.prepare();
            player.start();
            previewPlayer = player;
            paint();
            screen.announce("Playing voice note preview, "
                + durationText(durationMs) + ".");
        } catch (Exception e) {
            stopPreview();
            screen.err("Voice note preview could not play. "
                + "Please re-record it.");
        }
    }

    private void stopPreview() {
        if (previewPlayer != null) {
            try { previewPlayer.stop(); } catch (Exception ignored) {}
            try { previewPlayer.release(); } catch (Exception ignored) {}
            previewPlayer = null;
        }
    }

    private void deleteRecording(boolean announceResult) {
        stopPreview();
        if (recordingFile != null) recordingFile.delete();
        recordingFile = null;
        durationMs = 0;
        paint();
        if (announceResult) {
            screen.announce("Recording deleted.");
            focusButton(recordFocusButton());
        }
    }

    /**
     * Send voice note: while recording this stops the recording and
     * uploads the file immediately (recorded at 24 kbps, so there
     * is no compress step or delay). After a failed send the
     * recording is kept and Send retries the upload.
     */
    private void send() {
        if (attachment) return;
        if (recorder != null && !stopRecording(false)) {
            screen.err("Voice note was too short. "
                + "Please record it again.");
            focusButton(recordFocusButton());
            return;
        }
        if (recordingFile == null || !recordingFile.exists()) {
            screen.err("Record a voice note first, then send it.");
            return;
        }
        if (durationMs > maxDurationMs() + 2000
                || recordingFile.length() > maxBytes()) {
            screen.err(unlimited()
                ? "Voice note is longer than the 1 hour "
                    + "technical limit. Please send it in two "
                    + "parts."
                : "Voice note is too large. Maximum 2 minutes "
                    + "and about 1 MB. Please record a shorter "
                    + "voice note.");
            return;
        }
        stopPreview();
        // Detach this recording from the compose state at
        // once (owner order 2026-12-24): Send is free
        // immediately for the next message, a new recording
        // can start while this one uploads, and this upload
        // can never delete or overwrite that new recording.
        // The file streams from disk through the shared FIFO
        // send queue (owner order 2026-12-25): voice, file
        // and text sends keep their order, with live percent
        // and cancel, and nothing is loaded whole into memory.
        final File sentFile = recordingFile;
        final long sentDurationMs = durationMs;
        final boolean wasHold = lastSendWasHold;
        recordingFile = null;
        durationMs = 0;
        lastSendWasHold = false;
        sendingCount++;
        paint();
        // Optimistic own message, playable at once from the
        // local file (same message / Play / progress swipes
        // as a received voice note). The item line carries
        // duration, then upload percent; focusing it speaks
        // the percent at that moment, it is never announced
        // continuously (owner order 2026-12-25). It is
        // removed when the server message arrives, so it
        // never doubles; the client message id dedupes a
        // slow-network retry on the server as well.
        final String localPath = "/local-voice/"
            + java.util.UUID.randomUUID().toString();
        LOCAL_VOICE_FILES.put(localPath, sentFile);
        final android.widget.LinearLayout optimistic =
            new android.widget.LinearLayout(act);
        optimistic.setOrientation(
            android.widget.LinearLayout.VERTICAL);
        final String baseLine = "You: Sending voice note, "
            + durationText(sentDurationMs);
        final android.widget.TextView optimisticLine =
            Ui.lineText(act, baseLine + ", 0 percent uploaded.");
        optimistic.addView(optimisticLine,
            Ui.matchWrapParams(act, 10));
        addMessageButtons(act, screen, optimistic,
            "your voice message, "
                + durationText(sentDurationMs),
            localPath, sentDurationMs, null);
        final Button[] cancelBtn = new Button[1];
        final String[] transferId = new String[1];
        cancelBtn[0] = screen.buttonIn(optimistic,
            "Cancel sending", 0, new Ui.Action() {
            public void run() {
                if (transferId[0] != null) {
                    Attachments.cancelTransfer(transferId[0]);
                }
            }
        });
        int at = optimisticAnchor == null ? -1
            : screen.root.indexOfChild(optimisticAnchor);
        if (at < 0) at = screen.root.indexOfChild(statusLine);
        if (at < 0) at = screen.root.getChildCount();
        screen.insertAt(at, optimistic);
        JSONObject optimisticMsg = new JSONObject();
        try {
            optimisticMsg.put("id", "local-voice-"
                + System.currentTimeMillis());
            optimisticMsg.put("mine", true);
            optimisticMsg.put("type", "voice");
            optimisticMsg.put("hasAudio", true);
            optimisticMsg.put("audioDurationMs",
                sentDurationMs);
            optimisticMsg.put("durationMs", sentDurationMs);
            optimisticMsg.put("localAudioPath", localPath);
        } catch (Exception ignored) {}
        if (listener != null) {
            listener.onSending(sentDurationMs);
        }
        if (!wasHold) {
            screen.announce("Sending voice note.");
        }
        java.util.Map<String,String> headers =
            new java.util.HashMap<String,String>();
        headers.put("X-BCW-Voice-Duration-Ms",
            String.valueOf(sentDurationMs));
        JSONObject meta = new JSONObject();
        try {
            meta.put("type", "voice");
            meta.put("durationMs", sentDurationMs);
            meta.put("localAudioPath", localPath);
            meta.put("optimistic", optimisticMsg);
        } catch (Exception ignored) {}
        transferId[0] = Attachments.enqueueUpload(act, sendPath,
            sentFile, "audio/mp4", headers, meta,
            new Attachments.TransferListener() {
            public void onProgress(int percent) {
                if (percent < 0) return;
                // Read on focus only; updating the text does
                // not announce it (no live region).
                String text = baseLine + ", " + percent
                    + " percent uploaded.";
                optimisticLine.setText(text);
                optimisticLine.setContentDescription(text);
            }
            public void onOk(JSONObject data) {
                sendingCount--;
                JSONObject sentMessage =
                    ApiClient.obj(data, "message");
                String audioPath = deriveAudioPath(sendPath,
                    ApiClient.s(sentMessage, "id"));
                if (audioPath != null) {
                    // Own copy plays from this phone under the
                    // server path too, while it is copied
                    // into the voice cache in the background.
                    LOCAL_VOICE_FILES.put(audioPath, sentFile);
                    copyToCacheAsync(act, audioPath, sentFile);
                } else {
                    sentFile.delete();
                }
                LOCAL_VOICE_FILES.remove(localPath);
                screen.remove(optimistic);
                paint();
                // Sent sound + announcement only; no persistent
                // Sent status line above the edit box. Sound
                // unchanged.
                if (act.isCurrent(screen) && act.isForeground()) {
                    SentSound.play(act);
                    handler.postDelayed(new Runnable() {
                        public void run() {
                            if (act.isCurrent(screen)
                                    && act.isForeground()) {
                                screen.announce(
                                    "Voice note sent.");
                            }
                        }
                    }, 340);
                }
                if (recorder == null && !startingRecording
                        && !(screen.accessibilityFocusedStop()
                            instanceof android.widget.EditText)) {
                    focusButton(recordFocusButton());
                }
                if (listener != null) {
                    listener.onSent(sentMessage);
                }
            }
            public void onPending() {
                // Saved on this phone, sends by itself; the
                // optimistic message stays, playable, marked
                // waiting, and is replaced by the server
                // message when it sends. No sent sound until
                // it actually sends.
                String text = "You: Voice note waiting to "
                    + "send, " + durationText(sentDurationMs)
                    + ". It will send by itself when internet "
                    + "returns.";
                optimisticLine.setText(text);
                optimisticLine.setContentDescription(text);
                paint();
                screen.announce("No internet. Your voice "
                    + "message is saved and will send by "
                    + "itself when internet returns.");
                if (recorder == null && !startingRecording) {
                    focusButton(recordFocusButton());
                }
                if (listener != null) {
                    listener.onSendPending(optimisticMsg,
                        transferId[0]);
                }
            }
            public void onCancelled() {
                sendingCount--;
                LOCAL_VOICE_FILES.remove(localPath);
                screen.remove(optimistic);
                sentFile.delete();
                paint();
                screen.announce("Voice note sending "
                    + "cancelled.");
                if (listener != null) {
                    listener.onSendCancelled(optimisticMsg,
                        transferId[0]);
                }
            }
            public void onError(ApiClient.ApiException e) {
                sendingCount--;
                // Real refusal: keep the optimistic message
                // playable, marked not sent, and restore the
                // recording for a retry when no newer
                // recording has taken its place.
                String text = "You: Voice note not sent, "
                    + durationText(sentDurationMs) + ".";
                optimisticLine.setText(text);
                optimisticLine.setContentDescription(text);
                optimistic.removeView(cancelBtn[0]);
                if (recordingFile == null && recorder == null
                        && !startingRecording) {
                    recordingFile = sentFile;
                    durationMs = sentDurationMs;
                } else {
                    LOCAL_VOICE_FILES.remove(localPath);
                    sentFile.delete();
                }
                paint();
                String msg = e.status == 0
                    ? "Voice note not sent. Chat needs internet and "
                        + "you are offline now. Your recording is "
                        + "still here; tap Send voice note again "
                        + "when you are back online."
                    : e.getMessage();
                if (listener != null) listener.onSendFailed(msg);
                screen.err(msg);
            }
        });
        try {
            optimisticMsg.put("transferId", transferId[0]);
        } catch (Exception ignored) {}
        if (listener != null) {
            listener.onSendingItem(optimisticMsg,
                transferId[0]);
        }
    }

    /** Copy a sent voice file into the persistent cache. */
    private static void copyToCacheAsync(final MainActivity act,
            final String audioPath, final File source) {
        new Thread(new Runnable() {
            public void run() {
                try {
                    synchronized (CACHE_LOCK) {
                        File dest = cacheFile(act, audioPath);
                        if (!dest.exists()
                                || dest.length() == 0) {
                            File tmp = new File(cacheDir(act),
                                cacheKey(act, audioPath)
                                    + ".tmp-"
                                    + System.nanoTime());
                            java.io.InputStream in =
                                new FileInputStream(source);
                            try {
                                FileOutputStream out =
                                    new FileOutputStream(tmp);
                                try {
                                    byte[] buf =
                                        new byte[65536];
                                    int n;
                                    while ((n = in.read(buf))
                                            > 0) {
                                        out.write(buf, 0, n);
                                    }
                                } finally {
                                    out.close();
                                }
                            } finally {
                                in.close();
                            }
                            if (!tmp.renameTo(dest)) tmp.delete();
                            pruneCache(act);
                        }
                    }
                } catch (Exception ignored) {
                } finally {
                    LOCAL_VOICE_FILES.remove(audioPath);
                    source.delete();
                }
            }
        }, "bcw-voice-cache").start();
    }

    private static byte[] readAll(File file) throws Exception {
        FileInputStream in = new FileInputStream(file);
        try {
            byte[] bytes = new byte[(int) file.length()];
            int offset = 0;
            while (offset < bytes.length) {
                int read = in.read(bytes, offset, bytes.length - offset);
                if (read < 0) break;
                offset += read;
            }
            return bytes;
        } finally {
            in.close();
        }
    }

    // ---------- received voice notes ----------

    public static boolean isVoice(JSONObject message) {
        return ApiClient.b(message, "hasAudio")
            || "voice".equals(ApiClient.s(message, "type"))
            || "voice".equals(ApiClient.s(message, "kind"));
    }

    public static String durationText(long ms) {
        long secs = Math.max(0, Math.round(ms / 1000.0));
        if (secs < 60) {
            return secs + (secs == 1 ? " second" : " seconds");
        }
        long mins = secs / 60;
        long rest = secs % 60;
        return mins + (mins == 1 ? " minute " : " minutes ")
            + rest + (rest == 1 ? " second" : " seconds");
    }

    // ---------- received voice messages: cache + play ----------

    /**
     * Persistent voice cache (owner order 2026-12-22): voice
     * messages auto-download in the background on arrival /
     * chat render and Play is instant, with no Please wait.
     * Files live in the app's private files dir (survives
     * restarts; not the system cache dir), one file per audio
     * path, keyed by a hash of that path (which carries the
     * message id). Oldest files are pruned past a size cap.
     */
    private static final long CACHE_MAX_BYTES =
        200L * 1024L * 1024L;
    private static final Object CACHE_LOCK = new Object();
    // Sender's own voice files by local/server audio path,
    // so Play never downloads the sender's own note back.
    private static final java.util.Map<String, File>
        LOCAL_VOICE_FILES =
        new java.util.concurrent.ConcurrentHashMap<String, File>();

    private static File cacheDir(Context ctx) {
        File dir = new File(ctx.getFilesDir(), "voice-cache");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    private static String cacheKey(Context ctx,
            String audioPath) {
        // Account-scoped: a different account signing in on
        // this phone must never play the previous account's
        // cached voice messages.
        String account = ApiClient.pref(ctx, "bcw_user_email")
            .trim().toLowerCase(Locale.US);
        if (account.isEmpty()) {
            account = ApiClient.isAdmin() ? "admin" : "me";
        }
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(
                (account + "\n" + audioPath).getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte b : hash) {
                sb.append(String.format(Locale.US, "%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            return String.valueOf(audioPath.hashCode());
        }
    }

    private static File cacheFile(Context ctx, String audioPath) {
        return new File(cacheDir(ctx),
            cacheKey(ctx, audioPath) + ".m4a");
    }

    /** Sender's own voice file by local path (also the
     *  saved offline copy after an app restart), so Play
     *  never downloads the sender's own note back. */
    public static void rememberLocalVoice(String localPath,
            File file) {
        if (localPath == null || localPath.isEmpty()
                || file == null) return;
        if (LOCAL_VOICE_FILES.size() > 200) {
            LOCAL_VOICE_FILES.clear();
        }
        LOCAL_VOICE_FILES.put(localPath, file);
    }

    /** True when this voice message is already on the phone. */
    public static boolean isCached(Context ctx, String audioPath) {
        if (audioPath == null || audioPath.isEmpty()) return false;
        File local = LOCAL_VOICE_FILES.get(audioPath);
        if (local != null && local.exists()
                && local.length() > 0) return true;
        File f = cacheFile(ctx, audioPath);
        return f.exists() && f.length() > 0;
    }

    private static File playableFile(Context ctx,
            String audioPath) {
        File local = LOCAL_VOICE_FILES.get(audioPath);
        if (local != null && local.exists()
                && local.length() > 0) return local;
        File f = cacheFile(ctx, audioPath);
        return f.exists() && f.length() > 0 ? f : null;
    }

    private static void writeCache(Context ctx, String audioPath,
            byte[] bytes) {
        synchronized (CACHE_LOCK) {
            try {
                File dest = cacheFile(ctx, audioPath);
                if (dest.exists() && dest.length() > 0) return;
                File tmp = new File(cacheDir(ctx),
                    cacheKey(ctx, audioPath) + ".tmp-"
                        + System.nanoTime());
                FileOutputStream out = new FileOutputStream(tmp);
                out.write(bytes);
                out.close();
                if (!tmp.renameTo(dest)) tmp.delete();
                pruneCache(ctx);
            } catch (Exception ignored) {}
        }
    }


    private static void pruneCache(Context ctx) {
        try {
            File[] files = cacheDir(ctx).listFiles();
            if (files == null) return;
            long total = 0;
            for (File f : files) total += f.length();
            if (total <= CACHE_MAX_BYTES) return;
            java.util.Arrays.sort(files,
                new java.util.Comparator<File>() {
                    public int compare(File a, File b) {
                        return Long.compare(a.lastModified(),
                            b.lastModified());
                    }
                });
            for (File f : files) {
                if (total <= CACHE_MAX_BYTES) break;
                long len = f.length();
                if (f.delete()) total -= len;
            }
        } catch (Exception ignored) {}
    }

    /**
     * Audio path for a just-sent voice message, derived from
     * the send path + returned message id, so the sender's own
     * copy can be cached locally. Null when unknown.
     */
    public static String deriveAudioPath(String sendPath,
            String messageId) {
        if (sendPath == null || messageId == null
                || messageId.isEmpty()) return null;
        String id = ApiClient.enc(messageId);
        if (sendPath.contains("/admin/chat/threads/")
                && sendPath.endsWith("/voice")) {
            return sendPath.substring(0,
                    sendPath.length() - "/voice".length())
                + "/messages/" + id + "/audio";
        }
        if (sendPath.contains("/admin/chat/public/voice")) {
            return "/api/admin/chat/public/messages/" + id
                + "/audio";
        }
        if (sendPath.contains("/chat/public/voice")) {
            return "/api/chat/public/messages/" + id + "/audio";
        }
        if (sendPath.contains("/chat/admin-thread/voice")) {
            return "/api/chat/admin-thread/messages/" + id
                + "/audio";
        }
        if (sendPath.startsWith(
                "/api/personal/conversations/")
                && sendPath.endsWith("/voice")) {
            return "/api/personal/messages/" + id + "/audio";
        }
        return null;
    }

    // ---- voice download percent (owner order 2026-12-25):
    // in the voice item, after duration, the current
    // download percent. Focusing the item speaks the percent
    // at that moment; changing percent is never announced
    // continuously. Downloads run through the shared transfer
    // engine (capped parallel, deduped, cancellable, no
    // polling thread of their own). ----
    private static final java.util.Map<String, Integer>
        DOWNLOAD_PERCENT =
        new java.util.concurrent.ConcurrentHashMap<String,
            Integer>();
    private static final java.util.Map<String, Long>
        DOWNLOAD_FAILED_AT =
        new java.util.concurrent.ConcurrentHashMap<String, Long>();
    private static final java.util.Map<String,
        java.util.List<Object[]>> LINE_VIEWS =
        new java.util.concurrent.ConcurrentHashMap<String,
            java.util.List<Object[]>>();

    /** Current download percent for a voice message, or -1. */
    public static int downloadPercent(String audioPath) {
        Integer pct = DOWNLOAD_PERCENT.get(audioPath);
        return pct == null ? -1 : pct.intValue();
    }

    public static boolean isDownloading(String audioPath) {
        return Attachments.activeDownloadId(audioPath) != null;
    }

    /** Cancel a voice download, if one is running. */
    public static boolean cancelDownload(String audioPath) {
        return Attachments.cancelDownload(audioPath);
    }

    /** Voice item label with download percent after the
     *  duration already in baseLabel, while downloading. */
    public static String voiceItemLabel(String baseLabel,
            String audioPath) {
        int pct = downloadPercent(audioPath);
        if (pct < 0 || !isDownloading(audioPath)) {
            return baseLabel;
        }
        return baseLabel + ", " + pct + " percent downloaded";
    }

    private static void registerLineView(String audioPath,
            TextView line, String baseLabel) {
        if (line == null || audioPath == null) return;
        java.util.List<Object[]> list = LINE_VIEWS.get(audioPath);
        if (list == null) {
            list = java.util.Collections.synchronizedList(
                new java.util.ArrayList<Object[]>());
            LINE_VIEWS.put(audioPath, list);
        }
        synchronized (list) {
            for (Object[] entry : list) {
                if (((java.lang.ref.WeakReference) entry[0])
                        .get() == line) {
                    entry[1] = baseLabel;
                    updateLineView(line, baseLabel, audioPath);
                    return;
                }
            }
            list.add(new Object[]{
                new java.lang.ref.WeakReference<TextView>(line),
                baseLabel});
            while (list.size() > 8) list.remove(0);
        }
        updateLineView(line, baseLabel, audioPath);
    }

    private static void updateLineView(TextView line,
            String baseLabel, String audioPath) {
        String text = voiceItemLabel(baseLabel, audioPath);
        if (!text.equals(line.getText().toString())) {
            line.setText(text);
            line.setContentDescription(
                ChatOptions.hint(text));
        }
    }

    private static void updateLineViews(String audioPath) {
        java.util.List<Object[]> list = LINE_VIEWS.get(audioPath);
        if (list == null) return;
        java.util.List<Object[]> copy;
        synchronized (list) {
            copy = new java.util.ArrayList<Object[]>(list);
        }
        for (Object[] entry : copy) {
            TextView line = (TextView)
                ((java.lang.ref.WeakReference) entry[0]).get();
            if (line != null) {
                updateLineView(line, (String) entry[1],
                    audioPath);
            }
        }
        if (!isDownloading(audioPath)) {
            LINE_VIEWS.remove(audioPath);
        }
    }

    /**
     * Background auto-download of one voice message. Safe to
     * call repeatedly (chat render, poll arrival, push): a
     * cached or already-downloading message is skipped, at
     * most a few downloads run at once (transfer engine),
     * and a failure cools down for a minute instead of
     * retrying on every render.
     */
    public static void prefetch(final MainActivity act,
            final String audioPath) {
        prefetch(act, audioPath, 0);
    }

    public static void prefetch(final MainActivity act,
            final String audioPath, long sizeBytes) {
        if (act == null || audioPath == null
                || audioPath.isEmpty()
                || audioPath.startsWith("/local-")
                || isCached(act, audioPath)
                || isDownloading(audioPath)) return;
        Long failed = DOWNLOAD_FAILED_AT.get(audioPath);
        if (failed != null && System.currentTimeMillis()
                - failed.longValue() < 60000L) return;
        startVoiceDownload(act, audioPath, sizeBytes, null);
    }

    /** Prefetch every voice message in a list of audio paths. */
    public static void prefetchAll(MainActivity act,
            java.util.List<String> audioPaths) {
        if (audioPaths == null) return;
        for (String path : audioPaths) prefetch(act, path);
    }

    /**
     * Download one voice message into the cache with percent.
     * The listener's onOk fires after the cache file is
     * written, so Play can start at once. Returns transfer id.
     */
    public static String startVoiceDownload(
            final MainActivity act, final String audioPath,
            long sizeBytes,
            final Attachments.TransferListener listener) {
        if (isCached(act, audioPath)) {
            if (listener != null) {
                listener.onDownloaded(
                    playableFile(act, audioPath));
            }
            return null;
        }
        DOWNLOAD_FAILED_AT.remove(audioPath);
        if (downloadPercent(audioPath) < 0) {
            DOWNLOAD_PERCENT.put(audioPath, 0);
        }
        String transferId = Attachments.enqueueJsonDownload(
            act, audioPath,
            sizeBytes, new Attachments.TransferListener() {
            public void onProgress(int percent) {
                if (percent >= 0) {
                    DOWNLOAD_PERCENT.put(audioPath, percent);
                    updateLineViews(audioPath);
                }
                if (listener != null) {
                    listener.onProgress(percent);
                }
            }
            public void onOk(JSONObject data) {
                final String base64 =
                    ApiClient.s(data, "audioBase64");
                if (base64.isEmpty()) {
                    DOWNLOAD_PERCENT.remove(audioPath);
                    DOWNLOAD_FAILED_AT.put(audioPath,
                        System.currentTimeMillis());
                    updateLineViews(audioPath);
                    if (listener != null) {
                        listener.onError(
                            new ApiClient.ApiException(0,
                                "empty",
                                "Voice message could not "
                                    + "load. Please try "
                                    + "again.", null));
                    }
                    return;
                }
                new Thread(new Runnable() {
                    public void run() {
                        try {
                            writeCache(act, audioPath,
                                Base64.decode(base64,
                                    Base64.DEFAULT));
                        } catch (Exception ignored) {}
                        act.runOnUiThread(new Runnable() {
                            public void run() {
                                DOWNLOAD_PERCENT.remove(
                                    audioPath);
                                updateLineViews(audioPath);
                                if (listener != null) {
                                    listener.onDownloaded(
                                        playableFile(act,
                                            audioPath));
                                }
                            }
                        });
                    }
                }, "bcw-voice-cache").start();
            }
            public void onError(ApiClient.ApiException e) {
                DOWNLOAD_PERCENT.remove(audioPath);
                DOWNLOAD_FAILED_AT.put(audioPath,
                    System.currentTimeMillis());
                updateLineViews(audioPath);
                if (listener != null) listener.onError(e);
            }
            public void onCancelled() {
                DOWNLOAD_PERCENT.remove(audioPath);
                updateLineViews(audioPath);
                if (listener != null) listener.onCancelled();
            }
        });
        updateLineViews(audioPath);
        return transferId;
    }


    /**
     * Once per app version, only when battery optimisation is
     * still on for BCW: explain and offer the Android battery
     * screen, so voice messages can download in the
     * background. Never nags again in that version.
     */
    private static boolean batteryAskScheduled;

    public static void maybeAskBatteryExemption(
            final MainActivity act, final Ui.Screen screen) {
        try {
            if (batteryAskScheduled) return;
            if (android.os.Build.VERSION.SDK_INT < 23) return;
            PowerManager pm = (PowerManager) act.getSystemService(
                Context.POWER_SERVICE);
            if (pm == null || pm.isIgnoringBatteryOptimizations(
                    act.getPackageName())) return;
            final String key = "bcw_voice_battery_asked_"
                + ApiClient.installedVersionCode(act);
            if (!ApiClient.pref(act, key).isEmpty()) return;
            batteryAskScheduled = true;
            new Handler(Looper.getMainLooper()).postDelayed(
                    new Runnable() {
                public void run() {
                    batteryAskScheduled = false;
                    if (!act.isCurrent(screen)
                            || !act.isForeground()) return;
                    // Consume the once-per-version ask only
                    // when it is actually shown.
                    ApiClient.putPref(act, key, "1");
                    ChatOptions.confirmDelete(act,
                        "Download voice messages in background?",
                        "BCW can download voice messages by "
                            + "itself when they arrive, so Play "
                            + "starts at once with no waiting. "
                            + "For that, Android battery saving "
                            + "must be off for BCW. Tap Open "
                            + "battery settings, then choose "
                            + "Allow. If you tap Cancel, voice "
                            + "messages still download when you "
                            + "open the chat. "
                            + "\u0648\u0627\u0626\u0633 \u067e\u06cc\u063a\u0627\u0645\u0627\u062a \u062e\u0648\u062f \u0688\u0627\u0624\u0646 \u0644\u0648\u0688 \u06c1\u0648\u0646\u06d2 \u06a9\u06d2 \u0644\u06cc\u06d2 Android \u06a9\u06cc battery saving BCW \u06a9\u06d2 \u0644\u06cc\u06d2 \u0628\u0646\u062f \u06a9\u0631\u06cc\u06ba\u060c \u067e\u06be\u0631 Allow \u0686\u0646\u06cc\u06ba\u06d4",
                        "Open battery settings",
                        new Ui.Action() {
                            public void run() {
                                openBatterySettings(act, screen);
                            }
                        });
                }
            }, 2000);
        } catch (Exception ignored) {}
    }

    private static void openBatterySettings(MainActivity act,
            Ui.Screen screen) {
        try {
            Intent intent = new Intent(
                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:" + act.getPackageName()));
            act.startActivity(intent);
            screen.announce("Choose Allow, so BCW can "
                + "download voice messages in the background.");
            return;
        } catch (Exception ignored) {}
        try {
            act.startActivity(new Intent(
                Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            screen.announce("Find BCW in this list and choose "
                + "Do not optimise, or Allow background use.");
            return;
        } catch (Exception ignored) {}
        screen.info("Open Android Settings, then Apps, then "
            + "BCW, then Battery, and choose Unrestricted, so "
            + "voice messages download in the background.");
    }

    private static MediaPlayer playingPlayer;
    private static Button playingButton;
    private static TextView playingProgress;
    private static SeekBar playingSeek;
    private static String playingPath;
    private static boolean playingPaused;
    private static long playingDurationMs;
    // Paused position per voice message (owner order
    // 2026-12-22: pause then Play resumes where it paused,
    // never from the start). Finished messages clear theirs.
    private static final java.util.Map<String, Long>
        pausedPositions =
        new java.util.HashMap<String, Long>();
    private static final Handler playHandler =
        new Handler(Looper.getMainLooper());
    private static Runnable playTick;

    // ---- consecutive voice autoplay (owner order
    // 2026-12-29): tapping Play on a voice message plays
    // the CONSECUTIVE voice messages after it by
    // themselves, in order, also in the background and
    // with the screen off (VoicePlayService). A text,
    // file or other item between two voice messages
    // breaks the run; tapping Play on the next voice
    // message starts its own consecutive run. Pause
    // pauses the run where it is; Stop (notification /
    // media controls), leaving the chat, deleting a
    // message or signing out ends it. A deleted or
    // unavailable message is never autoplayed. The member
    // can turn this Off in Settings, Voice messages
    // (default On: the owner ordered the behaviour
    // itself, so it works without first finding a
    // setting). ----
    public static final String AUTOPLAY_PREF =
        "bcw_voice_autoplay_next";
    public static boolean autoplayOn(Context ctx) {
        return ApiClient.prefs(ctx)
            .getBoolean(AUTOPLAY_PREF, true);
    }
    public static void setAutoplay(Context ctx, boolean on) {
        ApiClient.prefs(ctx).edit()
            .putBoolean(AUTOPLAY_PREF, on).apply();
    }

    // Owner-approved permanent sounds (2026-12-29
    // evening): between consecutive voice messages, and
    // autoplay ending. Protected pack, exact approved
    // files, never to change.
    private static void playBetweenSound(Context ctx) {
        ProtectedSounds.play(ctx, "bcw_voice_next");
    }
    private static void playAutoplayEndSound(Context ctx) {
        ProtectedSounds.play(ctx, "bcw_voice_autoplay_end");
    }

    /** One rendered voice message that autoplay can reach:
     *  the same Play / progress / seek views the member
     *  swipes to, held weakly so a left chat is never
     *  kept alive by the queue. */
    private static final class QueueItem {
        java.lang.ref.WeakReference<Ui.Screen> screen;
        java.lang.ref.WeakReference<Button> button;
        java.lang.ref.WeakReference<TextView> progress;
        java.lang.ref.WeakReference<SeekBar> seek;
        String label;
        String audioPath;
        long durationMs;
        long sizeBytes;
        Runnable onPlayed;
    }
    private static final java.util.List<QueueItem> QUEUE =
        new java.util.ArrayList<QueueItem>();
    private static final java.util.Set<Ui.Screen>
        HIDE_WRAPPED = java.util.Collections.newSetFromMap(
            new java.util.WeakHashMap<Ui.Screen, Boolean>());
    private static QueueItem playingItem;
    private static Ui.Screen playingScreen;
    private static java.lang.ref.WeakReference<MainActivity>
        playingAct;
    private static int chainCount;
    private static int autoplayGeneration;
    private static Runnable pendingAutoplay;

    /** Register one rendered voice message for autoplay.
     *  Every chat (public, personal, Message Admin team,
     *  Admin threads and public chat, Voice Room chat)
     *  renders through addMessageButtons, so this one
     *  registry covers them all with no per-chat queue
     *  code. Re-rendering the same message updates its
     *  views in place instead of duplicating it. Order
     *  and consecutiveness are read from the live view
     *  tree when a message finishes, so older pages
     *  loaded above, new arrivals below and deletions
     *  are all honoured exactly as shown. Own waiting
     *  (not yet sent) notes are never queued. */
    private static QueueItem registerQueueItem(
            final Ui.Screen screen, Button button,
            TextView progress, SeekBar seek, String label,
            String audioPath, long durationMs,
            long sizeBytes, Runnable onPlayed) {
        QueueItem item = null;
        if (audioPath != null
                && !audioPath.startsWith("/local-")) {
            for (QueueItem q : QUEUE) {
                if (q.screen.get() == screen
                        && audioPath.equals(q.audioPath)) {
                    item = q;
                    break;
                }
            }
            if (item == null) {
                item = new QueueItem();
                item.screen =
                    new java.lang.ref.WeakReference<Ui.Screen>(
                        screen);
                item.audioPath = audioPath;
                QUEUE.add(item);
                if (QUEUE.size() > 600) {
                    java.util.Iterator<QueueItem> it =
                        QUEUE.iterator();
                    while (it.hasNext()) {
                        QueueItem q = it.next();
                        if (q.screen.get() == null
                                || q.button.get() == null) {
                            it.remove();
                        }
                    }
                }
            }
            wrapScreenHide(screen);
        } else {
            item = new QueueItem();
            item.screen =
                new java.lang.ref.WeakReference<Ui.Screen>(
                    screen);
            item.audioPath = audioPath;
        }
        item.button =
            new java.lang.ref.WeakReference<Button>(button);
        item.progress =
            new java.lang.ref.WeakReference<TextView>(
                progress);
        item.seek =
            new java.lang.ref.WeakReference<SeekBar>(seek);
        item.label = label;
        item.durationMs = durationMs;
        item.sizeBytes = sizeBytes;
        item.onPlayed = onPlayed;
        return item;
    }

    /** Leaving the chat ends the run (owner order
     *  2026-12-29). The chat's own onHide (polling, seen
     *  receipts) is kept and still runs; this only adds
     *  the playback stop before it. Background and
     *  screen-off do not hide the screen, so the run
     *  continues there. The playing tick also checks
     *  the current screen, covering any screen whose
     *  onHide is assigned after its messages render. */
    private static void wrapScreenHide(
            final Ui.Screen screen) {
        if (screen == null || HIDE_WRAPPED.contains(screen)) {
            return;
        }
        HIDE_WRAPPED.add(screen);
        final Runnable previous = screen.onHide;
        screen.onHide = new Runnable() {
            public void run() {
                if (playingScreen == screen) stopPlaying();
                if (previous != null) previous.run();
            }
        };
    }

    /** End the whole run: no pending next message, and
     *  the foreground service / wake lock are released. */
    private static void endChain() {
        autoplayGeneration++;
        if (pendingAutoplay != null) {
            playHandler.removeCallbacks(pendingAutoplay);
            pendingAutoplay = null;
        }
        chainCount = 0;
        MainActivity act = playingAct == null
            ? null : playingAct.get();
        if (act != null) VoicePlayService.stop(act);
    }

    /** Stop any received voice message that is playing,
     *  and end any autoplay run. The cached file is kept,
     *  so replay is instant. */
    public static void stopPlaying() {
        stopPlaying(false);
    }

    private static void stopPlaying(boolean finished) {
        endChain();
        if (playTick != null) {
            playHandler.removeCallbacks(playTick);
            playTick = null;
        }
        if (playingPlayer != null) {
            if (playingPath != null) {
                if (finished) {
                    pausedPositions.remove(playingPath);
                } else {
                    try {
                        pausedPositions.put(playingPath,
                            (long) playingPlayer
                                .getCurrentPosition());
                    } catch (Exception ignored) {}
                }
            }
            try { playingPlayer.stop(); } catch (Exception ignored) {}
            try { playingPlayer.release(); } catch (Exception ignored) {}
            playingPlayer = null;
        }
        if (playingButton != null) {
            playingButton.setText("Play");
            playingButton.setContentDescription("Play");
        }
        if (playingProgress != null && finished) {
            setProgressText(playingProgress, playingDurationMs,
                playingDurationMs);
        }
        playingButton = null;
        playingProgress = null;
        playingSeek = null;
        playingPath = null;
        playingItem = null;
        playingScreen = null;
        playingPaused = false;
        playingDurationMs = 0;
    }

    /** Release only the finished player, keeping the run
     *  (service, wake lock, chain) alive for the next
     *  consecutive message. */
    private static void releaseFinishedPlayer() {
        if (playTick != null) {
            playHandler.removeCallbacks(playTick);
            playTick = null;
        }
        if (playingPlayer != null) {
            if (playingPath != null) {
                pausedPositions.remove(playingPath);
            }
            try { playingPlayer.stop(); } catch (Exception ignored) {}
            try { playingPlayer.release(); } catch (Exception ignored) {}
            playingPlayer = null;
        }
        if (playingButton != null) {
            playingButton.setText("Play");
            playingButton.setContentDescription("Play");
        }
        if (playingProgress != null) {
            setProgressText(playingProgress, playingDurationMs,
                playingDurationMs);
        }
        playingButton = null;
        playingProgress = null;
        playingSeek = null;
        playingPath = null;
        playingPaused = false;
        playingDurationMs = 0;
    }

    /** Plain playback state for the notification. */
    public static boolean playbackActive() {
        return playingPlayer != null;
    }
    public static boolean playingNow() {
        return playingPlayer != null && !playingPaused;
    }

    /** Pause control (notification / media session). */
    public static void pauseCurrent() {
        pausePlaying();
    }

    /** Play control (notification / media session):
     *  resume the paused message where it paused. */
    public static void resumePlaying() {
        if (playingPlayer == null || !playingPaused) return;
        try { playingPlayer.start(); }
        catch (Exception ignored) { return; }
        playingPaused = false;
        if (playingButton != null) {
            playingButton.setText("Pause");
            playingButton.setContentDescription("Pause");
        }
        MainActivity act = playingAct == null
            ? null : playingAct.get();
        if (act != null) VoicePlayService.start(act, true);
        if (playingProgress != null) {
            startTick(playingPlayer, playingProgress,
                playingSeek, playingDurationMs);
        }
    }

    /** Pause/Play toggle (notification action). With
     *  nothing playing (for example the short gap before
     *  the next message, or a stale notification) it
     *  ends the run instead of doing nothing. */
    public static void togglePlaying() {
        if (playingPlayer != null && !playingPaused) {
            pausePlaying();
        } else if (playingPlayer != null && playingPaused) {
            resumePlaying();
        } else {
            stopPlaying();
        }
    }

    /** Pause the playing message, keeping its exact position. */
    private static void pausePlaying() {
        if (playingPlayer == null || playingPaused) return;
        try {
            playingPlayer.pause();
            if (playingPath != null) {
                pausedPositions.put(playingPath,
                    (long) playingPlayer.getCurrentPosition());
            }
        } catch (Exception ignored) {}
        playingPaused = true;
        if (playTick != null) {
            playHandler.removeCallbacks(playTick);
            playTick = null;
        }
        if (playingButton != null) {
            playingButton.setText("Play");
            playingButton.setContentDescription("Play");
        }
        if (playingProgress != null) {
            long pos = pausedPositions.containsKey(playingPath)
                ? pausedPositions.get(playingPath) : 0;
            setProgressText(playingProgress, pos,
                playingDurationMs);
        }
        // Service stays (Play from the notification or a
        // headset resumes screen-off) but its wake lock
        // is released while paused.
        MainActivity act = playingAct == null
            ? null : playingAct.get();
        if (act != null) VoicePlayService.start(act, false);
    }

    /** "0:07" / "1:02:03" clock for the progress line. */
    public static String clockText(long ms) {
        long secs = Math.max(0, Math.round(ms / 1000.0));
        long h = secs / 3600;
        long m = (secs % 3600) / 60;
        long sec = secs % 60;
        if (h > 0) {
            return String.format(Locale.US, "%d:%02d:%02d",
                h, m, sec);
        }
        return String.format(Locale.US, "%d:%02d", m, sec);
    }

    private static void setProgressText(TextView view,
            long elapsedMs, long totalMs) {
        long total = Math.max(0, totalMs);
        long elapsed = Math.max(0, Math.min(elapsedMs,
            total > 0 ? total : elapsedMs));
        int percent = total > 0
            ? (int) Math.round(elapsed * 100.0 / total) : 0;
        String text = clockText(elapsed) + " / "
            + clockText(total) + ", " + percent + " percent";
        if (text.equals(view.getText().toString())) return;
        view.setText(text);
        view.setContentDescription(text);
    }

    private static void startTick(final MediaPlayer player,
            final TextView progress, final SeekBar seek,
            final long totalMs) {
        if (playTick != null) playHandler.removeCallbacks(playTick);
        playTick = new Runnable() {
            public void run() {
                if (playingPlayer != player || playingPaused) return;
                // Leaving the chat stops the run. In the
                // background / screen off the chat is still
                // the current screen, so this never stops
                // screen-off playback.
                MainActivity act = playingAct == null
                    ? null : playingAct.get();
                if (act != null && playingScreen != null
                        && !act.isCurrent(playingScreen)) {
                    stopPlaying();
                    return;
                }
                try {
                    long pos = player.getCurrentPosition();
                    setProgressText(progress, pos, totalMs);
                    if (seek != null
                            && seek.getVisibility() == View.VISIBLE
                            && totalMs > 0) {
                        seek.setProgress((int) (pos * 1000
                            / totalMs));
                    }
                } catch (Exception ignored) {}
                playHandler.postDelayed(this, 250);
            }
        };
        playHandler.postDelayed(playTick, 250);
    }

    /** Ancestor chain root -> ... -> view, or null when
     *  the view is no longer in this screen (deleted,
     *  cleared, or the chat was left and rebuilt). */
    private static java.util.List<View> viewPath(
            Ui.Screen screen, View view) {
        if (screen == null || view == null) return null;
        java.util.List<View> path =
            new java.util.ArrayList<View>();
        View v = view;
        while (v != null) {
            path.add(0, v);
            if (v == screen.root) return path;
            android.view.ViewParent parent = v.getParent();
            v = parent instanceof View ? (View) parent : null;
        }
        return null;
    }

    /** Child-index path of a view inside the screen, for
     *  exact shown order (older above, newer below,
     *  including inside the Voice Room chat box). */
    private static java.util.List<Integer> indexPath(
            java.util.List<View> path) {
        java.util.List<Integer> indexes =
            new java.util.ArrayList<Integer>();
        for (int i = 1; i < path.size(); i++) {
            android.view.ViewGroup parent =
                (android.view.ViewGroup) path.get(i - 1);
            indexes.add(parent.indexOfChild(path.get(i)));
        }
        return indexes;
    }

    private static int compareIndexPaths(
            java.util.List<Integer> a,
            java.util.List<Integer> b) {
        int n = Math.min(a.size(), b.size());
        for (int i = 0; i < n; i++) {
            int cmp = a.get(i).compareTo(b.get(i));
            if (cmp != 0) return cmp;
        }
        return a.size() - b.size();
    }

    /** True when nothing visible sits between the two
     *  messages in the shown list: consecutive items.
     *  A text, file, poll or any other item between them
     *  makes this false and breaks the run. Link stops
     *  and the progress/seek lines live inside their own
     *  message block, so they never break a run. */
    private static boolean consecutiveInList(
            java.util.List<View> aPath,
            java.util.List<View> bPath) {
        int common = 0;
        while (common < aPath.size()
                && common < bPath.size()
                && aPath.get(common) == bPath.get(common)) {
            common++;
        }
        if (common == 0 || common >= aPath.size()
                || common >= bPath.size()) return false;
        android.view.ViewGroup parent =
            (android.view.ViewGroup) aPath.get(common - 1);
        int aIndex = parent.indexOfChild(aPath.get(common));
        int bIndex = parent.indexOfChild(bPath.get(common));
        if (aIndex < 0 || bIndex <= aIndex) return false;
        for (int i = aIndex + 1; i < bIndex; i++) {
            if (parent.getChildAt(i).getVisibility()
                    == View.VISIBLE) {
                return false;
            }
        }
        return true;
    }

    /** The next consecutive voice message after this one
     *  in the same chat, or null when the run ends: the
     *  next shown item is not a voice message, there is
     *  no next voice message, or this message itself is
     *  no longer shown. Deleted voice messages (view
     *  removed) are skipped, never autoplayed. */
    private static QueueItem nextConsecutive(QueueItem from) {
        if (from == null) return null;
        Ui.Screen screen = from.screen.get();
        Button fromBtn = from.button.get();
        java.util.List<View> fromPath =
            viewPath(screen, fromBtn);
        if (fromPath == null) return null;
        java.util.List<Integer> fromIndexes =
            indexPath(fromPath);
        QueueItem best = null;
        java.util.List<View> bestPath = null;
        java.util.List<Integer> bestIndexes = null;
        for (QueueItem q : QUEUE) {
            if (q == from || q.screen.get() != screen) {
                continue;
            }
            java.util.List<View> path =
                viewPath(screen, q.button.get());
            if (path == null) continue;
            java.util.List<Integer> indexes =
                indexPath(path);
            if (compareIndexPaths(indexes, fromIndexes)
                    <= 0) {
                continue;
            }
            if (best == null || compareIndexPaths(indexes,
                    bestIndexes) < 0) {
                best = q;
                bestPath = path;
                bestIndexes = indexes;
            }
        }
        if (best == null
                || !consecutiveInList(fromPath, bestPath)) {
            return null;
        }
        return best;
    }

    /** A message finished by itself: autoplay the next
     *  consecutive voice message when the setting is On,
     *  otherwise end the run exactly as before. */
    private static void finishCurrent(
            final MainActivity act,
            final Ui.Screen screen,
            final QueueItem item) {
        releaseFinishedPlayer();
        QueueItem next = null;
        if (item != null && QUEUE.contains(item)
                && autoplayOn(act)
                && act.isCurrent(screen)) {
            next = nextConsecutive(item);
        }
        if (next == null) {
            boolean many = chainCount > 1;
            if (autoplayOn(act)) playAutoplayEndSound(act);
            stopPlaying(true);
            screen.announce(many
                ? "Voice messages finished."
                : "Voice message finished.");
            return;
        }
        playBetweenSound(act);
        final QueueItem target = next;
        final int generation = autoplayGeneration;
        pendingAutoplay = new Runnable() {
            public void run() {
                pendingAutoplay = null;
                if (generation != autoplayGeneration) return;
                if (!act.isCurrent(screen)) {
                    stopPlaying();
                    return;
                }
                // Deleted or cleared during the short gap:
                // never autoplay it; end the run plainly.
                if (viewPath(screen, target.button.get())
                        == null) {
                    stopPlaying(true);
                    screen.announce(
                        "Voice messages finished.");
                    return;
                }
                playQueueItem(act, screen, target, true);
            }
        };
        // Short plain gap between messages. The service
        // and wake lock stay held across it, so screen-off
        // autoplay and the next download continue.
        playHandler.postDelayed(pendingAutoplay, 450);
    }

    /** Play one queued message, downloading it first when
     *  it is not on the phone yet. autoplay=true is the
     *  consecutive run continuing by itself: no spoken
     *  download announcement over the gap, and a failure
     *  ends the run with one plain message instead of
     *  trying every following message. */
    private static void playQueueItem(
            final MainActivity act,
            final Ui.Screen screen,
            final QueueItem item,
            final boolean autoplay) {
        final Button playBtn = item.button.get();
        final TextView progress = item.progress.get();
        final SeekBar seek = item.seek.get();
        if (playBtn == null || progress == null) {
            if (autoplay) stopPlaying(true);
            return;
        }
        File cached = playableFile(act, item.audioPath);
        if (cached != null) {
            startPlayback(act, screen, playBtn, progress,
                seek, item, cached, autoplay);
            return;
        }
        playBtn.setText("Loading");
        playBtn.setContentDescription(
            "Loading voice message");
        if (!autoplay) {
            screen.announce("Downloading voice message.");
        }
        final int generation = autoplayGeneration;
        startVoiceDownload(act, item.audioPath,
            item.sizeBytes,
            new Attachments.TransferListener() {
            public void onDownloaded(File file) {
                if (generation != autoplayGeneration) {
                    resetPlayButton(playBtn);
                    return;
                }
                if (file != null && file.exists()
                        && file.length() > 0) {
                    if (autoplay
                            && viewPath(screen,
                                item.button.get()) == null) {
                        // Deleted while downloading.
                        resetPlayButton(playBtn);
                        stopPlaying(true);
                        screen.announce(
                            "Voice messages finished.");
                        return;
                    }
                    startPlayback(act, screen, playBtn,
                        progress, seek, item, file,
                        autoplay);
                } else {
                    resetPlayButton(playBtn);
                    if (autoplay) stopPlaying(true);
                    screen.err(autoplay
                        ? "Next voice message could not "
                            + "play. Please try again."
                        : "Voice message could not play. "
                            + "Please try again.");
                }
            }
            public void onError(ApiClient.ApiException e) {
                resetPlayButton(playBtn);
                if (generation != autoplayGeneration) return;
                if (autoplay) stopPlaying(true);
                screen.err(autoplay
                    ? (e.status == 0
                        ? "Next voice message needs "
                            + "internet. You are offline "
                            + "now."
                        : "Next voice message could not "
                            + "play. Please try again.")
                    : (e.status == 0
                        ? "Voice message needs internet. "
                            + "You are offline now."
                        : e.getMessage()));
            }
            public void onCancelled() {
                resetPlayButton(playBtn);
                if (generation != autoplayGeneration) return;
                if (autoplay) stopPlaying(true);
                screen.announce(autoplay
                    ? "Voice messages finished."
                    : "Voice message download cancelled.");
            }
        });
    }

    /**
     * Play + progress for one received voice message, inside
     * its message block. Swipe order (owner order
     * 2026-12-22): message line, then Play button only, then
     * the progress line (0:00 / 0:14, percent, updating
     * during playback). Rendering also starts the background
     * auto-download, so Play is normally instant from cache.
     * label describes the message for announcements
     * ("voice message from Name, date, duration").
     */
    public static void addMessageButtons(final MainActivity act,
            final Ui.Screen screen, LinearLayout block,
            final String label, final String audioPath) {
        addMessageButtons(act, screen, block, label, audioPath,
            0, null);
    }

    /** onPlayed runs only after playback actually starts. */
    public static void addMessageButtons(final MainActivity act,
            final Ui.Screen screen, LinearLayout block,
            final String label, final String audioPath,
            final Runnable onPlayed) {
        addMessageButtons(act, screen, block, label, audioPath,
            0, onPlayed);
    }

    public static void addMessageButtons(final MainActivity act,
            final Ui.Screen screen, LinearLayout block,
            final String label, final String audioPath,
            final long durationMs, final Runnable onPlayed) {
        addMessageButtons(act, screen, block, label, audioPath,
            durationMs, 0, null, null, onPlayed);
    }

    /**
     * Full form: lineView is the voice item line whose text
     * is baseLabel (sender, date, duration, without the
     * long-press hint); while the note downloads, percent is
     * shown after the duration in that same item, spoken
     * when focused, never announced continuously.
     * sizeBytes is the server size when known (0 = unknown).
     */
    public static void addMessageButtons(final MainActivity act,
            final Ui.Screen screen, LinearLayout block,
            final String label, final String audioPath,
            final long durationMs, final long sizeBytes,
            final TextView lineView, final String baseLabel,
            final Runnable onPlayed) {
        if (lineView != null && baseLabel != null) {
            registerLineView(audioPath, lineView, baseLabel);
        }
        prefetch(act, audioPath, sizeBytes);
        maybeAskBatteryExemption(act, screen);
        final Button[] playBtn = new Button[1];
        final TextView progress = Ui.lineText(act, "");
        long savedPos = pausedPositions.containsKey(audioPath)
            ? pausedPositions.get(audioPath) : 0;
        setProgressText(progress, savedPos, durationMs);
        // Seek slider, hidden until the member holds Play or
        // the duration line (owner order 2026-12-22).
        final SeekBar seek = new SeekBar(act);
        seek.setMax(1000);
        seek.setProgress(durationMs > 0
            ? (int) (savedPos * 1000 / durationMs) : 0);
        seek.setContentDescription(
            "Voice message position slider. "
            + "Swipe up or down to move forward or back.");
        seek.setVisibility(View.GONE);
        seek.setOnSeekBarChangeListener(
            new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar bar,
                    int value, boolean fromUser) {
                if (!fromUser) return;
                long total = playingDurationMs > 0
                    ? playingDurationMs : durationMs;
                if (total <= 0) return;
                long target = total * value / 1000;
                pausedPositions.put(audioPath, target);
                setProgressText(progress, target, total);
                if (playingPlayer != null
                        && audioPath.equals(playingPath)) {
                    try { playingPlayer.seekTo((int) target); }
                    catch (Exception ignored) {}
                }
            }
            public void onStartTrackingTouch(SeekBar bar) {}
            public void onStopTrackingTouch(SeekBar bar) {
                screen.announce(progress.getText().toString());
            }
        });
        final Runnable showSeek = new Runnable() {
            public void run() {
                seek.setVisibility(View.VISIBLE);
                long total = playingDurationMs > 0
                    ? playingDurationMs : durationMs;
                long pos = pausedPositions.containsKey(audioPath)
                    ? pausedPositions.get(audioPath) : 0;
                if (playingPlayer != null
                        && audioPath.equals(playingPath)) {
                    try { pos = playingPlayer.getCurrentPosition(); }
                    catch (Exception ignored) {}
                }
                if (total > 0) {
                    seek.setProgress((int) (pos * 1000 / total));
                    setProgressText(progress, pos, total);
                }
                screen.announce("Voice message slider. "
                    + progress.getText().toString());
                Ui.focusForAccessibility(seek, 300);
            }
        };
        final QueueItem[] itemHolder = new QueueItem[1];
        playBtn[0] = screen.buttonIn(block, "Play", 0,
                new Ui.Action() {
            public void run() {
                if (playingButton == playBtn[0]
                        && playingPlayer != null && !playingPaused) {
                    pausePlaying();
                    return;
                }
                if (playingButton == playBtn[0]
                        && playingPlayer != null && playingPaused) {
                    resumePlaying();
                    return;
                }
                // A fresh tap starts this message's own
                // consecutive run, ending any previous run.
                stopPlaying();
                Attachments.stopInlineAudio();
                playQueueItem(act, screen, itemHolder[0],
                    false);
            }
        });
        playBtn[0].setContentDescription("Play");
        playBtn[0].setOnLongClickListener(
            new View.OnLongClickListener() {
            public boolean onLongClick(View v) {
                showSeek.run();
                return true;
            }
        });
        progress.setOnLongClickListener(
            new View.OnLongClickListener() {
            public boolean onLongClick(View v) {
                showSeek.run();
                return true;
            }
        });
        block.addView(progress, Ui.matchWrapParams(act, 4));
        block.addView(seek, Ui.matchWrapParams(act, 4));
        itemHolder[0] = registerQueueItem(screen, playBtn[0],
            progress, seek, label, audioPath, durationMs,
            sizeBytes, onPlayed);
    }

    private static void resetPlayButton(Button btn) {
        btn.setText("Play");
        btn.setContentDescription("Play");
    }

    private static void startPlayback(final MainActivity act,
            final Ui.Screen screen, final Button playBtn,
            final TextView progress, final SeekBar seek,
            final QueueItem item, File file,
            final boolean autoplay) {
        final String audioPath = item.audioPath;
        try {
            final MediaPlayer player = new MediaPlayer();
            player.setDataSource(file.getAbsolutePath());
            player.setOnCompletionListener(
                new MediaPlayer.OnCompletionListener() {
                    public void onCompletion(MediaPlayer mp) {
                        if (playingPlayer == player) {
                            finishCurrent(act, screen, item);
                        }
                    }
                });
            player.setOnErrorListener(
                new MediaPlayer.OnErrorListener() {
                    public boolean onError(MediaPlayer mp,
                            int what, int extra) {
                        if (playingPlayer == player) {
                            stopPlaying(true);
                            screen.err(autoplay
                                ? "Next voice message could "
                                    + "not play. Please try "
                                    + "again."
                                : "Voice message could not "
                                    + "play. Please try "
                                    + "again.");
                        }
                        return true;
                    }
                });
            player.prepare();
            long total = player.getDuration();
            if (total <= 0) total = item.durationMs;
            final long totalMs = total;
            // An autoplayed message always plays from its
            // start: a position saved by an earlier manual
            // pause belongs to that manual listening, and
            // the run must not skip the beginning. A
            // manual tap still resumes where it paused
            // (owner order 2026-12-22, unchanged).
            long resumeAt = !autoplay
                    && pausedPositions.containsKey(audioPath)
                ? pausedPositions.get(audioPath) : 0;
            if (resumeAt > 0 && totalMs > 0
                    && resumeAt < totalMs) {
                try { player.seekTo((int) resumeAt); }
                catch (Exception ignored) { resumeAt = 0; }
            } else {
                resumeAt = 0;
            }
            player.start();
            playingPlayer = player;
            playingButton = playBtn;
            playingProgress = progress;
            playingSeek = seek;
            playingPath = audioPath;
            playingItem = item;
            playingScreen = screen;
            playingAct =
                new java.lang.ref.WeakReference<MainActivity>(
                    act);
            playingPaused = false;
            playingDurationMs = totalMs;
            chainCount = autoplay ? chainCount + 1 : 1;
            playBtn.setText("Pause");
            playBtn.setContentDescription("Pause");
            setProgressText(progress, resumeAt, totalMs);
            // Foreground service + wake lock from the
            // first message, so the whole consecutive run
            // continues in the background / screen off.
            VoicePlayService.start(act, true);
            if (item.onPlayed != null) item.onPlayed.run();
            startTick(player, progress, seek, totalMs);
        } catch (Exception e) {
            stopPlaying();
            resetPlayButton(playBtn);
            screen.err(autoplay
                ? "Next voice message could not play. "
                    + "Please try again."
                : "Voice message could not play. "
                    + "Please try again.");
        }
    }

}
