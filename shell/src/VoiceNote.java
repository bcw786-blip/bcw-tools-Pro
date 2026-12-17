package __PACKAGE__;

import android.media.MediaPlayer;
import android.view.accessibility.AccessibilityNodeInfo;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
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
    }

    static final long MAX_DURATION_MS = 120_000L; // 2 minutes
    static final long MAX_BYTES = 1024L * 1024L; // about 1 MB

    private final MainActivity act;
    private final Ui.Screen screen;
    private final String sendPath;
    private final SentListener listener;
    private final boolean attachment;
    private Button externalSendBtn;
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
    private File recordingFile;
    private long startedAt;
    private long durationMs;
    private MediaPlayer previewPlayer;
    private Runnable tick;
    private boolean sending;
    private long lastAnnouncedSec;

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
        screen.subheading(attachment
            ? "Voice note (optional)" : "Voice note");
        screen.hint(attachment
            ? "You can also record a voice note to send with your "
                + "report. It goes only to the admin team, never "
                + "to public chat. Maximum 2 minutes. Tap Record "
                + "voice note, speak, then tap Send report to "
                + "admin team above: recording stops and your "
                + "report sends with the voice note. Cancel "
                + "recording is next to Send report. "
                + "\u0622\u067e \u0627\u067e\u0646\u06cc \u0631\u067e\u0648\u0631\u0679 \u06a9\u06d2 \u0633\u0627\u062a\u06be \u0648\u0627\u0626\u0633 \u0646\u0648\u0679 \u0628\u06be\u06cc \u0628\u06be\u06cc\u062c \u0633\u06a9\u062a\u06d2 \u06c1\u06cc\u06ba\u06d4 \u06cc\u06c1 \u0635\u0631\u0641 \u0627\u06cc\u0688\u0645\u0646 \u0679\u06cc\u0645 \u06a9\u0648 \u062c\u0627\u0626\u06d2 \u06af\u0627\u060c Public chat \u0645\u06cc\u06ba \u06a9\u0628\u06be\u06cc \u0646\u06c1\u06cc\u06ba\u06d4 \u0632\u06cc\u0627\u062f\u06c1 \u0633\u06d2 \u0632\u06cc\u0627\u062f\u06c1 2 \u0645\u0646\u0679\u06d4 Record voice note \u067e\u0631 \u0679\u06cc\u067e \u06a9\u0631\u06cc\u06ba\u060c \u0628\u0648\u0644\u06cc\u06ba\u060c \u067e\u06be\u0631 \u0627\u0648\u067e\u0631 Send report to admin team \u067e\u0631 \u0679\u06cc\u067e \u06a9\u0631\u06cc\u06ba\u06d4"
            : "Voice notes go only to the admin team thread, "
                + "never to public chat. Maximum 2 minutes. Tap "
                + "Record voice note, speak, then tap Send voice "
                + "note: it stops and sends at once. Cancel "
                + "recording is next to Send. "
                + "\u0648\u0627\u0626\u0633 \u0646\u0648\u0679\u0633 \u0635\u0631\u0641 \u0627\u06cc\u0688\u0645\u0646 \u0679\u06cc\u0645 \u06a9\u0648 \u062c\u0627\u062a\u06d2 \u06c1\u06cc\u06ba\u060c Public chat \u0645\u06cc\u06ba \u06a9\u0628\u06be\u06cc \u0646\u06c1\u06cc\u06ba\u06d4 \u0632\u06cc\u0627\u062f\u06c1 \u0633\u06d2 \u0632\u06cc\u0627\u062f\u06c1 2 \u0645\u0646\u0679\u06d4 Record voice note \u067e\u0631 \u0679\u06cc\u067e \u06a9\u0631\u06cc\u06ba\u060c \u0628\u0648\u0644\u06cc\u06ba\u060c \u067e\u06be\u0631 Send voice note \u067e\u0631 \u0679\u06cc\u067e \u06a9\u0631\u06cc\u06ba\u061b \u0631\u06cc\u06a9\u0627\u0631\u0688\u0646\u06af \u0631\u06a9 \u06a9\u0631 \u0641\u0648\u0631\u0627\u064b \u0628\u06be\u06cc\u062c \u062f\u06cc \u062c\u0627\u0626\u06d2 \u06af\u06cc\u06d4 Cancel recording \u0627\u0633 \u06a9\u06d2 \u0633\u0627\u062a\u06be \u06c1\u06d2\u06d4");
        voice.statusLine = screen.line("No voice note recorded yet.");
        voice.recordBtn = screen.button("Record voice note",
                new Ui.Action() {
            public void run() { voice.startFlow(); }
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
                voice.startFlow();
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
                && (durationMs > MAX_DURATION_MS + 2000
                    || recordingFile.length() > MAX_BYTES)) {
            screen.err("Voice note is too large. Maximum 2 minutes "
                + "and about 1 MB. Please record a shorter voice "
                + "note, or delete it and send your report without "
                + "one.");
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
    }

    /** Cancel recording: discard it, send nothing, back to Record. */
    private void cancelRecording() {
        if (recorder == null && recordingFile == null) return;
        discardRecording();
        paint();
        screen.announce(attachment
            ? "Recording cancelled. The voice note will not be "
                + "sent with your report."
            : "Recording cancelled. Voice note not sent.");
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
        boolean recording = recorder != null;
        boolean hasRecording = recordingFile != null
            && recordingFile.exists() && !recording;
        recordBtn.setVisibility(recording || hasRecording
            ? View.GONE : View.VISIBLE);
        // While recording: Send (focused), Cancel, Stop-and-preview.
        // After stopping / a failed send: Send stays for retry.
        sendBtn.setVisibility(!attachment
                && (recording || hasRecording)
            ? View.VISIBLE : View.GONE);
        cancelBtn.setVisibility(recording ? View.VISIBLE : View.GONE);
        stopBtn.setVisibility(recording ? View.VISIBLE : View.GONE);
        previewBtn.setVisibility(hasRecording
            ? View.VISIBLE : View.GONE);
        rerecordBtn.setVisibility(hasRecording
            ? View.VISIBLE : View.GONE);
        deleteBtn.setVisibility(hasRecording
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
        } else if (!recording) {
            statusLine.setText(attachment
                ? "No voice note recorded. A voice note is "
                    + "optional for your report."
                : "No voice note recorded yet.");
        }
    }

    private void startFlow() {
        if (recorder != null) {
            screen.announce("Already recording. Tap "
                + sendLabel() + " to stop and send.");
            return;
        }
        // Microphone permission is asked at this moment, not before.
        act.requestNativePermission("android.permission.RECORD_AUDIO",
            new Runnable() {
                public void run() {
                    if (!act.hasPermission(
                            "android.permission.RECORD_AUDIO")) {
                        screen.err("Microphone permission was not "
                            + "allowed. Tap Record voice note and "
                            + "allow the microphone, or allow "
                            + "Microphone in Android Settings. "
                            + "\u0645\u0627\u0626\u06cc\u06a9\u0631\u0648\u0641\u0648\u0646 \u06a9\u06cc \u0627\u062c\u0627\u0632\u062a \u0646\u06c1\u06cc\u06ba \u0645\u0644\u06cc\u06d4 Record voice note \u067e\u0631 \u0679\u06cc\u067e \u06a9\u0631 \u06a9\u06d2 \u0645\u0627\u0626\u06cc\u06a9\u0631\u0648\u0641\u0648\u0646 \u06a9\u06cc \u0627\u062c\u0627\u0632\u062a \u062f\u06cc\u06ba\u060c \u06cc\u0627 Android Settings \u0645\u06cc\u06ba Microphone \u06a9\u06cc \u0627\u062c\u0627\u0632\u062a \u062f\u06cc\u06ba\u06d4");
                        return;
                    }
                    startRecording();
                }
            });
    }

    private void startRecording() {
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
            rec.setMaxDuration((int) MAX_DURATION_MS);
            rec.setMaxFileSize(MAX_BYTES);
            rec.setOutputFile(file.getAbsolutePath());
            rec.setOnInfoListener(new MediaRecorder.OnInfoListener() {
                public void onInfo(MediaRecorder mr, int what,
                                   int extra) {
                    if (what == MediaRecorder
                            .MEDIA_RECORDER_INFO_MAX_DURATION_REACHED
                        || what == MediaRecorder
                            .MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED) {
                        stopRecording(true);
                        screen.announce("Voice note reached the "
                            + "2 minute limit and recording stopped. "
                            + "Tap " + sendLabel() + " to send it.");
                    }
                }
            });
            rec.prepare();
            rec.start();
        } catch (Exception e) {
            try { rec.release(); } catch (Exception ignored) {}
            file.delete();
            screen.err("Recording could not start. Another app may "
                + "be using the microphone. Please try again.");
            return;
        }
        recorder = rec;
        recordingFile = file;
        durationMs = 0;
        lastAnnouncedSec = 0;
        startedAt = System.currentTimeMillis();
        statusLine.setText("Recording voice note, 0 seconds. "
            + "Maximum 2 minutes. Tap " + sendLabel()
            + " to stop and send, or Cancel recording to "
            + "discard it.");
        paint();
        // Focus moves to the Send button at once, so the member
        // speaks and double-taps to stop + send; Cancel recording
        // is the next swipe.
        focusButton(sendFocusButton());
        tick = new Runnable() {
            public void run() {
                if (recorder == null) return;
                long elapsed = System.currentTimeMillis() - startedAt;
                statusLine.setText("Recording voice note, "
                    + durationText(elapsed)
                    + ". Maximum 2 minutes. Tap " + sendLabel()
                    + " to stop and send.");
                // Announce the recording time every 15 seconds
                // (the status line itself updates every second for
                // anyone who swipes back to it). Announcing every
                // second would talk over the recording.
                long secs = elapsed / 1000;
                if (secs >= 15 && secs % 15 == 0
                        && secs != lastAnnouncedSec) {
                    lastAnnouncedSec = secs;
                    screen.announce("Recording, "
                        + durationText(elapsed) + ".");
                }
                if (elapsed >= MAX_DURATION_MS) {
                    stopRecording(true);
                    screen.announce("Voice note reached the "
                        + "2 minute limit and recording stopped. "
                        + "Tap " + sendLabel() + " to send it.");
                    return;
                }
                handler.postDelayed(this, 500);
            }
        };
        handler.postDelayed(tick, 500);
        screen.announce("Recording started. " + sendLabel()
            + " is ready: tap it to stop and send. Cancel "
            + "recording is next.");
    }

    /** Stop recording; true when a usable recording is ready. */
    private boolean stopRecording(boolean announceResult) {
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
        if (!ok || recordingFile == null || !recordingFile.exists()
                || recordingFile.length() == 0 || durationMs < 700) {
            if (recordingFile != null) recordingFile.delete();
            recordingFile = null;
            durationMs = 0;
            paint();
            if (announceResult) {
                screen.err("Voice note was too short. "
                    + "Please record it again.");
                focusButton(recordBtn);
            }
            return false;
        }
        if (durationMs > MAX_DURATION_MS) {
            durationMs = MAX_DURATION_MS;
        }
        paint();
        if (announceResult) {
            screen.announce("Recording stopped. Voice note recorded, "
                + durationText(durationMs) + ". Tap " + sendLabel()
                + (attachment
                    ? " to send your report with it, or play "
                        + "the preview."
                    : " to send it, or play the preview."));
            focusButton(sendFocusButton());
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
        if (durationMs > MAX_DURATION_MS + 2000
                || recordingFile.length() > MAX_BYTES) {
            screen.err("Voice note is too large. Maximum 2 minutes "
                + "and about 1 MB. Please record a shorter voice note.");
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
        screen.info("Sending voice note, please wait");
        JSONObject payload = ApiClient.body(
            "audioBase64", Base64.encodeToString(bytes, Base64.NO_WRAP),
            "mimeType", "audio/mp4",
            "durationMs", durationMs);
        ApiClient.post(act, sendPath, payload, new ApiClient.Callback() {
            public void onOk(JSONObject data) {
                sending = false;
                deleteRecording(false);
                screen.ok("Voice note sent.");
                focusButton(recordBtn);
                if (listener != null) {
                    listener.onSent(ApiClient.obj(data, "message"));
                }
            }
            public void onError(ApiClient.ApiException e) {
                sending = false;
                paint();
                focusButton(sendBtn);
                screen.err(e.status == 0
                    ? "Voice note not sent. Chat needs internet and "
                        + "you are offline now. Your recording is "
                        + "still here; tap Send voice note again "
                        + "when you are back online."
                    : e.getMessage());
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
            || "voice".equals(ApiClient.s(message, "type"));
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
