package __PACKAGE__;

import android.media.MediaPlayer;
import android.view.accessibility.AccessibilityNodeInfo;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import org.json.JSONObject;

/**
 * Voice notes for the Message Admin team thread ONLY (never public
 * chat): tap Record voice note and focus moves straight to Send
 * voice note, with Cancel recording as the next swipe. Send stops
 * the recording and uploads it at once (no compress step: the
 * m4a/AAC is recorded at about 24 kbps mono, roughly 180 KB per
 * minute, 360 KB for the 2 minute maximum). Stop recording and
 * preview stays available for anyone who wants to listen first.
 * The recording time is in the status line and announced every
 * 15 seconds. The same helper plays received voice notes in the
 * member thread and in BCW Admin; deleting one is a long-press
 * option on the message (ChatOptions), not a per-message button.
 *
 * Attachment mode (addOptionalAttachment, report screen): the same
 * record / cancel / stop-and-preview / re-record / delete flow, but
 * there is no Send voice note button of its own. The screen's own
 * Send button (setExternalSendButton, placed BEFORE this section
 * like Send message in the thread) takes focus while recording,
 * Cancel recording is the next swipe after it, and tapping it
 * stops the recording and sends the whole form with the voice
 * note attached (prepareAttachment / putAttachment). The voice
 * note is optional there: no recording is fine.
 */
public final class VoiceNote {
    public interface SentListener {
        void onSent(JSONObject message);
        default void onSending(long durationMs) {}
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
    private boolean sending;
    private boolean holdMode;
    private boolean holdTouchActive;
    private boolean holdCancelArmed;
    private boolean holdReleasePending;
    private float holdDownX;
    private float holdDownY;
    private long suppressRecordClickUntil;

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
                + "recording is next to Send report. "
                + "\u0622\u067e \u0627\u067e\u0646\u06cc \u0631\u067e\u0648\u0631\u0679 \u06a9\u06d2 \u0633\u0627\u062a\u06be \u0648\u0627\u0626\u0633 \u0646\u0648\u0679 \u0628\u06be\u06cc \u0628\u06be\u06cc\u062c \u0633\u06a9\u062a\u06d2 \u06c1\u06cc\u06ba\u06d4 Record voice note \u067e\u0631 \u0679\u06cc\u067e \u06a9\u0631\u06cc\u06ba\u060c \u0628\u0648\u0644\u06cc\u06ba\u060c \u067e\u06be\u0631 \u0627\u0648\u067e\u0631 Send report to admin team \u067e\u0631 \u0679\u06cc\u067e \u06a9\u0631\u06cc\u06ba\u06d4"
            : voice.limitText() + "Tap "
                + "Record voice note, speak, then tap Send voice "
                + "note: it stops and sends at once. Or press "
                + "and hold Record voice note and release to "
                + "send; with TalkBack, double-tap and hold, "
                + "then release. Cancel recording is next to Send. "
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
                return voice.recordTouch(event);
            }
        });
        // Send first, Cancel recording immediately after it: while
        // recording, focus lands on Send and one swipe reaches
        // Cancel. Stop-and-preview is one more swipe for anyone
        // who wants to listen before sending.
        voice.sendBtn = screen.button("Send voice note",
                new Ui.Action() {
            public void run() { voice.send(); }
        });
        voice.cancelBtn = screen.button("Cancel recording",
                new Ui.Action() {
            public void run() { voice.cancelRecording(); }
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
    }

    /** Single compose-row button (owner 2026-12-20): empty box =
     *  Voice message, text typed = Send message, recording =
     *  Send voice note. The chat screen owns the button/label;
     *  this is called whenever recording state changes. */
    public void setComposeRefresh(Runnable r) { composeRefresh = r; }
    public boolean composeBusy() {
        return recorder != null || startingRecording || sending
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
        btn.setLongClickable(true);
        btn.setOnLongClickListener(new View.OnLongClickListener() {
            public boolean onLongClick(View v) {
                if (!composeBusy()) startFlow(true);
                return true;
            }
        });
        btn.setOnTouchListener(new View.OnTouchListener() {
            public boolean onTouch(View v, MotionEvent event) {
                return recordTouch(event);
            }
        });
    }
    public static final String VOICE_LABEL =
        "Voice message. Tap to start recording, then tap "
        + "Send voice note. Or press and hold and release "
        + "to send; with TalkBack, double-tap and hold, "
        + "then release.";

    private Button sendFocusButton() {
        return attachment && externalSendBtn != null
            ? externalSendBtn : sendBtn;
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
            focusButton(recordBtn);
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
        focusButton(recordBtn);
    }

    /** Move input + screen-reader focus to a button. */
    private void focusButton(final Button btn) {
        handler.post(new Runnable() {
            public void run() {
                if (btn.getVisibility() != View.VISIBLE) return;
                btn.requestFocus();
                btn.performAccessibilityAction(
                    AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS,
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
        if (startingRecording) {
            recordBtn.setText(holdMode
                ? "Starting recording. Keep holding, release to send"
                : "Starting recording");
        } else if (recording && holdMode) {
            recordBtn.setText(attachment
                ? "Recording voice note. Release to send report"
                : "Recording voice note. Release to send");
        } else if (!recording && !hasRecording) {
            recordBtn.setText("Record voice note. Tap to start, "
                + "or press and hold and release to send");
        }
        // While recording: Send (focused), Cancel, Stop-and-preview.
        // After stopping / a failed send: Send stays for retry.
        sendBtn.setVisibility(View.GONE);
        cancelBtn.setVisibility(recording || startingRecording ? View.VISIBLE : View.GONE);
        stopBtn.setVisibility(attachment && recording
            ? View.VISIBLE : View.GONE);
        previewBtn.setVisibility(attachment && hasRecording
            ? View.VISIBLE : View.GONE);
        rerecordBtn.setVisibility(attachment && hasRecording
            ? View.VISIBLE : View.GONE);
        deleteBtn.setVisibility(attachment && hasRecording
            ? View.VISIBLE : View.GONE);
        sendBtn.setEnabled(!sending);
        cancelBtn.setEnabled(!sending);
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

    private boolean recordTouch(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            holdTouchActive = true;
            holdCancelArmed = false;
            holdDownX = event.getRawX();
            holdDownY = event.getRawY();
            if (recordBtn.getParent() != null) {
                recordBtn.getParent()
                    .requestDisallowInterceptTouchEvent(true);
            }
            return false; // tap click and long-press still work
        }
        if (action == MotionEvent.ACTION_MOVE) {
            if (holdMode && recorder != null) {
                float dx = event.getRawX() - holdDownX;
                float dy = event.getRawY() - holdDownY;
                float limit = 96 * act.getResources()
                    .getDisplayMetrics().density;
                boolean armed = Math.sqrt(dx * dx + dy * dy) > limit;
                if (armed != holdCancelArmed) {
                    holdCancelArmed = armed;
                    screen.announce(armed
                        ? "Release to cancel recording."
                        : "Release to send voice note.");
                }
                return true;
            }
            return false;
        }
        if (action == MotionEvent.ACTION_UP
                || action == MotionEvent.ACTION_CANCEL) {
            boolean wasTouch = holdTouchActive;
            holdTouchActive = false;
            if (recordBtn.getParent() != null) {
                recordBtn.getParent()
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
        statusLine.setText("Starting recording. "
            + "Wait for the start sound to finish, then speak.");
        paint();
        focusButton(recordBtn);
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
        try {
            rec.start();
        } catch (Exception e) {
            try { rec.release(); } catch (Exception ignored) {}
            file.delete();
            holdMode = false;
            paint();
            screen.err("Recording could not start. Another app may "
                + "be using the microphone. Please try again.");
            focusButton(recordBtn);
            return;
        }
        recorder = rec;
        recordingFile = file;
        durationMs = 0;
        holdMode = hold;
        holdCancelArmed = false;
        startedAt = System.currentTimeMillis();
        statusLine.setText("Recording voice note, 0 seconds. "
            + limitText() + (hold
                ? "Release to send, or slide away and release "
                    + "to cancel."
                : "Tap " + sendLabel()
                    + " to stop and send, or Cancel recording to "
                    + "discard it."));
        paint();
        focusButton(hold ? recordBtn : sendFocusButton());
        tick = new Runnable() {
            public void run() {
                if (recorder == null) return;
                long elapsed = System.currentTimeMillis() - startedAt;
                statusLine.setText("Recording voice note, "
                    + durationText(elapsed)
                    + ". " + limitText() + (holdMode
                        ? "Release to send."
                        : "Tap " + sendLabel()
                            + " to stop and send."));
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
        screen.announce(hold
            ? "Recording started. Release to send."
            : "Recording started. " + sendLabel()
                + " is ready: tap it to stop and send. Cancel "
                + "recording is next.");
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
                        focusButton(recordBtn);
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
            focusButton(recordBtn);
        }
    }

    /**
     * Send voice note: while recording this stops the recording and
     * uploads the file immediately (recorded at 24 kbps, so there
     * is no compress step or delay). After a failed send the
     * recording is kept and Send retries the upload.
     */
    private void send() {
        if (attachment || sending) return;
        if (recorder != null && !stopRecording(false)) {
            screen.err("Voice note was too short. "
                + "Please record it again.");
            focusButton(recordBtn);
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
        final byte[] bytes;
        try {
            bytes = readAll(recordingFile);
        } catch (Exception e) {
            screen.err("Voice note could not be read. "
                + "Please record it again.");
            return;
        }
        stopPreview();
        sending = true;
        paint();
        if (listener != null) listener.onSending(durationMs);
        screen.announce("Sending voice note.");
        java.util.Map<String,String> headers =
            new java.util.HashMap<String,String>();
        headers.put("X-BCW-Voice-Duration-Ms", String.valueOf(durationMs));
        ApiClient.postBytes(act, sendPath, bytes, "audio/mp4", headers,
            new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                sending = false;
                deleteRecording(false);
                SentSound.playThenAnnounce(act, screen,
                    "Voice note sent.");
                focusButton(recordBtn);
                if (listener != null) {
                    listener.onSent(ApiClient.obj(data, "message"));
                }
            }
            public void onError(ApiClient.ApiException e) {
                sending = false;
                paint();
                focusButton(sendBtn);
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

    private static MediaPlayer playingPlayer;
    private static Button playingButton;
    private static String playingLabel = "";
    private static File playingFile;

    /** Stop any received voice note that is playing (on delete). */
    public static void stopPlaying() {
        if (playingPlayer != null) {
            try { playingPlayer.stop(); } catch (Exception ignored) {}
            try { playingPlayer.release(); } catch (Exception ignored) {}
            playingPlayer = null;
        }
        if (playingButton != null && !playingLabel.isEmpty()) {
            playingButton.setText(playingLabel);
        }
        playingButton = null;
        playingLabel = "";
        if (playingFile != null) {
            playingFile.delete();
            playingFile = null;
        }
    }

    /**
     * Play button for one received voice note, inside its message
     * block. There is no delete button to swipe past: deleting is
     * a long-press option on the message line (ChatOptions).
     * Audio downloads through the authenticated endpoint each play
     * and is not kept on the phone.
     */
    public static void addMessageButtons(final MainActivity act,
            final Ui.Screen screen, LinearLayout block,
            final String label, final String audioPath) {
        addMessageButtons(act, screen, block, label, audioPath, null);
    }

    /** onPlayed runs only after playback actually starts
     *  (Message info Played by, owner 2026-12-21). */
    public static void addMessageButtons(final MainActivity act,
            final Ui.Screen screen, LinearLayout block,
            final String label, final String audioPath,
            final Runnable onPlayed) {
        final Button[] playBtn = new Button[1];
        playBtn[0] = screen.buttonIn(block, "Play " + label, 0,
                new Ui.Action() {
            public void run() {
                if (playingButton == playBtn[0]) {
                    stopPlaying();
                    screen.announce("Voice note stopped.");
                    return;
                }
                stopPlaying();
                playBtn[0].setText("Loading voice note, please wait");
                ApiClient.get(act, audioPath, true,
                        new ApiClient.Callback() {
                    public void onOk(JSONObject data) {
                        String base64 =
                            ApiClient.s(data, "audioBase64");
                        if (base64.isEmpty()) {
                            playBtn[0].setText("Play " + label);
                            screen.err("Voice note could not load. "
                                + "Please try again.");
                            return;
                        }
                        try {
                            File file = new File(act.getCacheDir(),
                                "bcw-voice-play-"
                                    + System.currentTimeMillis()
                                    + ".m4a");
                            FileOutputStream out =
                                new FileOutputStream(file);
                            out.write(Base64.decode(base64,
                                Base64.DEFAULT));
                            out.close();
                            MediaPlayer player = new MediaPlayer();
                            player.setDataSource(
                                file.getAbsolutePath());
                            player.setOnCompletionListener(
                                new MediaPlayer.OnCompletionListener() {
                                    public void onCompletion(
                                            MediaPlayer mp) {
                                        stopPlaying();
                                        screen.announce(
                                            "Voice note finished.");
                                    }
                                });
                            player.prepare();
                            player.start();
                            if (onPlayed != null) onPlayed.run();
                            playingPlayer = player;
                            playingButton = playBtn[0];
                            playingLabel = "Play " + label;
                            playingFile = file;
                            playBtn[0].setText("Stop " + label);
                            screen.announce("Playing " + label + ".");
                        } catch (Exception e) {
                            stopPlaying();
                            playBtn[0].setText("Play " + label);
                            screen.err("Voice note could not play. "
                                + "Please try again.");
                        }
                    }
                    public void onError(ApiClient.ApiException e) {
                        playBtn[0].setText("Play " + label);
                        screen.err(e.status == 0
                            ? "Voice note needs internet. You are "
                                + "offline now."
                            : e.getMessage());
                    }
                });
            }
        });
    }
}
