package __PACKAGE__;

import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.AutomaticGainControl;
import android.media.audiofx.NoiseSuppressor;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.media.MediaMuxer;
import android.media.MediaPlayer;
import android.media.MediaRecorder;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLExt;
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.opengl.Matrix;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.util.Log;
import android.view.Surface;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * BCW Live Studio engine: OpenGL scene composition, hardware
 * H.264 + AAC encoding (MediaCodec), audio mixing with ducking /
 * Reader-mute gate / hold-to-talk, multistream RTMP(S) publish
 * (same encode to every destination) and MP4 recording from the
 * same encoded packets.
 *
 * Battery rules (owner order): nothing runs while the studio is
 * closed or idle. The render loop runs only while the preview is
 * on screen or while live/recording; camera, screen capture,
 * players, encoders and the foreground service exist only for
 * those. While live, thermal/battery step-down lowers preview
 * rate first, then fade effects, then encoder bitrate, and the
 * member is told. Only the active scene's sources run.
 */
public final class LiveStudioEngine {

    private static final String TAG = "BcwLiveStudio";
    private static LiveStudioEngine instance;

    public static synchronized LiveStudioEngine get(Context ctx) {
        if (instance == null) {
            instance = new LiveStudioEngine(
                ctx.getApplicationContext());
        }
        return instance;
    }

    public interface Listener {
        void onStatus(String message);
        void onError(String message);
        void onLiveChanged(boolean live, boolean recording);
    }

    /** Ephemeral publish target for one broadcast (connected
     *  YouTube). Memory only: never written to LiveStudioStore,
     *  never logged. */
    public static final class RuntimeOverride {
        public final String serverUrl;
        public final String streamKey;
        public RuntimeOverride(String serverUrl, String streamKey) {
            this.serverUrl = serverUrl == null ? "" : serverUrl;
            this.streamKey = streamKey == null ? "" : streamKey;
        }
        boolean ready() {
            return (serverUrl.startsWith("rtmp://")
                    || serverUrl.startsWith("rtmps://"))
                && !streamKey.trim().isEmpty();
        }
    }

    /** Called when a destination runtime is explicitly stopped,
     *  so a connected platform broadcast can be ended too. */
    public interface DestinationStoppedListener {
        void onDestinationStopped(String destinationId);
    }

    private final Context ctx;
    private final Handler mainHandler =
        new Handler(Looper.getMainLooper());
    private Listener listener;
    private DestinationStoppedListener destinationStoppedListener;
    private volatile LiveStudioStore.State state;

    private volatile boolean previewWanted;
    private volatile boolean live;
    private volatile boolean recording;
    private volatile boolean recordArmed;
    private volatile boolean encoding;
    private volatile String lastError = "";
    private volatile long liveStartedAtMs;
    private volatile long recordStartedAtMs;
    private volatile String recordingName = "";

    // Mic / mixer control state (set from UI, read by mixer).
    private volatile boolean holdTalkActive;
    // Hold cue gate (owner, 2026-12-29 evening): while a Hold
    // start/close cue sounds on the phone, the stream mic (and
    // internal audio, which could capture the cue) is gated
    // to silence whatever the baseline mic state was, then
    // the exact prior state returns because the baseline
    // settings are never touched. A token stops a stale cue
    // ending a newer gate, and a short expiry means a missed
    // end can never mute the mic for good. Sounds unchanged.
    private volatile int holdCueGateToken;
    private volatile boolean holdCueGateActive;
    private volatile boolean holdCueDuck;
    private volatile long holdCueGateUntilMs;
    private volatile boolean readerSpeaking;
    private volatile int micPeakPct;
    private volatile int masterPeakPct;
    private volatile boolean torchOn;
    private volatile int zoomPct = 100;

    private LiveStudioReaderMute readerMute;
    private android.view.View decorView;

    private LiveStudioEngine(Context ctx) { this.ctx = ctx; }

    public void setListener(Listener l) { listener = l; }
    public void setDestinationStoppedListener(
            DestinationStoppedListener l) {
        destinationStoppedListener = l;
    }
    public void setDecorView(android.view.View v) {
        decorView = v;
        refreshKeepScreenOn();
    }

    /** Keep the screen awake while live or recording, and
     *  while Hold to talk is held (including its cue), so the
     *  screen timing out can never end a hold or hide the
     *  live controls (owner, 2026-12-29 evening). Cleared as
     *  soon as none of those is true, so it never leaks. */
    private void refreshKeepScreenOn() {
        final android.view.View view = decorView;
        if (view == null) return;
        final boolean keep = live || recording
            || holdTalkActive || holdCueGateActive;
        mainHandler.post(new Runnable() {
            public void run() {
                try { view.setKeepScreenOn(keep); }
                catch (Throwable ignored) {}
            }
        });
    }
    public void updateState(LiveStudioStore.State s) { state = s; }
    public boolean isLive() { return live; }
    public boolean isRecording() { return recording; }
    public boolean isRecordArmed() { return recordArmed; }
    public void setRecordArmed(boolean armed) { recordArmed = armed && !live; }
    public boolean isEncoding() { return encoding; }
    public String lastError() { return lastError; }
    public long liveStartedAtMs() { return liveStartedAtMs; }
    public long recordStartedAtMs() { return recordStartedAtMs; }
    public String recordingName() { return recordingName; }
    public int micPeakPct() { return micPeakPct; }
    public int masterPeakPct() { return masterPeakPct; }
    public boolean isHoldTalkActive() { return holdTalkActive; }

    private void status(final String msg) {
        Log.i(TAG, msg);
        if (listener != null) {
            mainHandler.post(new Runnable() {
                public void run() {
                    if (listener != null) listener.onStatus(msg);
                }
            });
        }
    }

    private void error(final String msg) {
        lastError = msg;
        Log.w(TAG, msg);
        if (listener != null) {
            mainHandler.post(new Runnable() {
                public void run() {
                    if (listener != null) listener.onError(msg);
                }
            });
        }
    }

    private void liveChanged() {
        final boolean l = live, r = recording;
        if (listener != null) {
            mainHandler.post(new Runnable() {
                public void run() {
                    if (listener != null) {
                        listener.onLiveChanged(l, r);
                    }
                }
            });
        }
    }

    // -------------------------------------------------- preview
    private Surface previewSurface;
    private int previewWidth, previewHeight;

    public void setPreviewSurface(Surface surface, int w, int h) {
        previewSurface = surface;
        previewWidth = w;
        previewHeight = h;
        postRender(new Runnable() {
            public void run() { rebuildPreviewEglSurface(); }
        });
    }

    /** Preview on/off from the studio screen. Turning it off
     *  (or leaving the screen while not live) stops the render
     *  loop, camera and players: zero idle load. */
    public void setPreviewWanted(boolean wanted) {
        previewWanted = wanted;
        ensureRenderThread();
        postRender(new Runnable() {
            public void run() { refreshRunningSources(); }
        });
    }

    public boolean isPreviewWanted() { return previewWanted; }

    // ------------------------------------------------- go live
    /**
     * Start streaming to every enabled+ready destination.
     * Returns null on success-start, else a plain-words reason
     * nothing was started. Connection happens on background
     * threads; per-destination state arrives via health().
     */
    public String goLive() {
        return goLiveWithOverrides(
            new java.util.HashMap<String, RuntimeOverride>());
    }

    public String goLiveWithOverrides(
            java.util.Map<String, RuntimeOverride> overrides) {
        if (live) return "Already live.";
        LiveStudioStore.State st = state;
        if (st == null) return "Studio is not ready yet.";
        List<LiveStudioStore.Destination> dests =
            new ArrayList<LiveStudioStore.Destination>();
        for (LiveStudioStore.Destination d : st.destinations) {
            if (!d.enabled || !d.ready()) continue;
            if (d.isYouTubeConnect()) {
                RuntimeOverride override = overrides == null
                    ? null : overrides.get(d.id);
                if (override == null || !override.ready()) {
                    return d.name + " is a connected YouTube "
                        + "channel. Use Go live so BCW can create "
                        + "the YouTube live first.";
                }
            }
            dests.add(d);
        }
        if (dests.isEmpty()) {
            return "No destination is ready. Add a destination, "
                + "connect YouTube or save a server address and "
                + "stream key, and switch it on.";
        }
        String err = startEncodingIfNeeded();
        if (err != null) return err;
        live = true;
        liveStartedAtMs = System.currentTimeMillis();
        for (LiveStudioStore.Destination d : dests) {
            DestRuntime dr = new DestRuntime(d,
                overrides == null ? null : overrides.get(d.id));
            destRuntimes.put(d.id, dr);
            dr.start();
        }
        requestKeyframe();
        startServiceIfNeeded();
        startReaderMuteIfNeeded();
        // Armed recording starts exactly when live starts,
        // never in preview (owner order 2026-12-26). The
        // recording is the same composed encoded output the
        // destinations receive (scene/sources/mixer), not a
        // screen capture of the controls.
        if (recordArmed) {
            recordArmed = false;
            String recErr = startRecording();
            if (recErr != null) {
                status("Live started, but recording could not "
                    + "start: " + recErr);
            }
        }
        refreshKeepScreenOn();
        liveChanged();
        status("Going live on " + dests.size()
            + (dests.size() == 1 ? " destination." : " destinations."));
        return null;
    }

    public void stopLive() {
        if (!live) return;
        live = false;
        phoneScreenShown = false;
        recordArmed = false;
        if (recording) stopRecording();
        for (DestRuntime dr : destRuntimes.values()) dr.stop();
        destRuntimes.clear();
        if (!recording) stopEncoding();
        stopServiceIfIdle();
        stopReaderMuteIfIdle();
        refreshKeepScreenOn();
        liveChanged();
        status("Live stopped.");
    }

    /** Start/stop one destination mid-stream without touching
     *  the others (owner order). */
    public String setDestinationLive(String destinationId,
                                     boolean on) {
        LiveStudioStore.State st = state;
        if (st == null) return "Studio is not ready yet.";
        LiveStudioStore.Destination d =
            st.destinationById(destinationId);
        if (d == null) return "Destination not found.";
        if (!on) {
            DestRuntime dr = destRuntimes.remove(destinationId);
            if (dr != null) dr.stop();
            if (destRuntimes.isEmpty() && live) stopLive();
            return null;
        }
        if (!d.ready()) {
            return d.isYouTubeConnect()
                ? d.name + " needs a connected YouTube channel "
                    + "and a stream title first."
                : d.name + " needs a server address and "
                    + "stream key first.";
        }
        if (d.isYouTubeConnect()) {
            return d.name + " is a connected YouTube channel. "
                + "Use Start this destination now so BCW can "
                + "create the YouTube live first.";
        }
        if (!live) {
            d.enabled = true;
            return goLive();
        }
        if (!destRuntimes.containsKey(destinationId)) {
            DestRuntime dr = new DestRuntime(d, null);
            destRuntimes.put(destinationId, dr);
            dr.start();
            requestKeyframe();
        }
        return null;
    }

    /** Start one already-prepared connected destination while
     *  other destinations keep streaming. */
    public String startDestinationWithOverride(
            String destinationId, RuntimeOverride override) {
        LiveStudioStore.State st = state;
        if (st == null) return "Studio is not ready yet.";
        LiveStudioStore.Destination d =
            st.destinationById(destinationId);
        if (d == null) return "Destination not found.";
        if (override == null || !override.ready()) {
            return d.name + " could not be prepared for live.";
        }
        if (!live) {
            d.enabled = true;
            java.util.Map<String, RuntimeOverride> map =
                new java.util.HashMap<String, RuntimeOverride>();
            map.put(destinationId, override);
            // Other enabled connected destinations would need
            // their own preparation; goLiveWithOverrides refuses
            // rather than silently skipping them.
            return goLiveWithOverrides(map);
        }
        if (!destRuntimes.containsKey(destinationId)) {
            DestRuntime dr = new DestRuntime(d, override);
            destRuntimes.put(destinationId, dr);
            dr.start();
            requestKeyframe();
        }
        return null;
    }

    public boolean isDestinationLive(String destinationId) {
        DestRuntime dr = destRuntimes.get(destinationId);
        return dr != null && dr.client != null
            && dr.client.isLive();
    }

    // ------------------------------------------------ recording
    public String startRecording() {
        if (recording) return "Already recording.";
        String err = startEncodingIfNeeded();
        if (err != null) return err;
        err = openMuxer();
        if (err != null) {
            if (!live) stopEncoding();
            return err;
        }
        recording = true;
        recordStartedAtMs = System.currentTimeMillis();
        muxerWaitKeyframe = true;
        requestKeyframe();
        startServiceIfNeeded();
        startReaderMuteIfNeeded();
        refreshKeepScreenOn();
        liveChanged();
        status("Recording started: " + recordingName);
        return null;
    }

    public void stopRecording() {
        if (!recording) return;
        recording = false;
        closeMuxer();
        if (!live) stopEncoding();
        stopServiceIfIdle();
        stopReaderMuteIfIdle();
        refreshKeepScreenOn();
        liveChanged();
        status("Recording saved: " + recordingName);
    }

    public void stopAll(String reason) {
        holdTalkActive = false;
        holdCueGateActive = false;
        holdCueDuck = false;
        refreshKeepScreenOn();
        if (live) stopLive();
        recordArmed = false;
        if (recording) stopRecording();
        if (reason != null) status(reason);
    }

    // ---------------------------------------------- scene switch
    private volatile String currentSceneId = "";
    private volatile String previousSceneId = "";
    private volatile long transitionStartMs;
    private volatile int transitionMs;

    public void switchScene(final String sceneId) {
        LiveStudioStore.State st = state;
        if (st == null) return;
        LiveStudioStore.Scene target = st.sceneById(sceneId);
        if (target == null) return;
        st.settings.activeSceneId = target.id;
        if (target.id.equals(currentSceneId)) return;
        previousSceneId = currentSceneId;
        currentSceneId = target.id;
        if (phoneScreenShown) {
            sceneBeforePhoneScreen = target.id;
        }
        transitionMs = "fade".equals(target.transition)
            && !saverEffectsOff ? target.transitionMs : 0;
        transitionStartMs = System.currentTimeMillis();
        // Countdown sources restart when their scene goes on air.
        for (LiveStudioStore.Source s : target.sources) {
            if (LiveStudioStore.SRC_COUNTDOWN.equals(s.type)) {
                countdownEnds.put(s.id,
                    System.currentTimeMillis()
                        + s.countdownSec * 1000L);
            }
        }
        ensureRenderThread();
        postRender(new Runnable() {
            public void run() { refreshRunningSources(); }
        });
        status("Scene: " + target.name);
    }

    // Show phone screen override (owner addition): while on,
    // the stream picture is the phone screen full-frame,
    // whatever scene is selected; the selected scene and its
    // audio are untouched, and removing it returns exactly
    // that selected scene. Needs the same Android capture
    // consent as a screen source / internal audio.
    private volatile boolean phoneScreenShown;
    private volatile String sceneBeforePhoneScreen = "";

    public boolean isPhoneScreenShown() {
        return phoneScreenShown;
    }

    public void setPhoneScreenShown(boolean shown) {
        if (shown == phoneScreenShown) return;
        if (shown) {
            sceneBeforePhoneScreen = currentSceneId();
            phoneScreenShown = true;
            status("Phone screen is now showing in the "
                + "stream. Everything on your screen is "
                + "visible to viewers, including notifications "
                + "and the floating controls.");
        } else {
            phoneScreenShown = false;
            LiveStudioStore.State st = state;
            LiveStudioStore.Scene scene = st == null ? null
                : st.sceneById(currentSceneId());
            status("Phone screen removed. Back to scene: "
                + (scene == null ? "selected scene"
                    : scene.name) + ".");
        }
        ensureRenderThread();
        postRender(new Runnable() {
            public void run() { refreshRunningSources(); }
        });
    }

    public String currentSceneId() {
        if (currentSceneId.isEmpty() && state != null
                && state.activeScene() != null) {
            return state.activeScene().id;
        }
        return currentSceneId;
    }

    public void resetCountdown(String sourceId) {
        LiveStudioStore.State st = state;
        if (st == null) return;
        for (LiveStudioStore.Scene sc : st.scenes) {
            LiveStudioStore.Source s = sc.sourceById(sourceId);
            if (s != null) {
                countdownEnds.put(sourceId,
                    System.currentTimeMillis()
                        + s.countdownSec * 1000L);
            }
        }
    }

    private final Map<String, Long> countdownEnds =
        new ConcurrentHashMap<String, Long>();

    // ------------------------------------------- mic / talk
    /** Hold-to-talk: while held the mic is open even if the
     *  baseline is muted, and media ducks to the hold level.
     *  Release restores the exact previous state because the
     *  baseline settings are never touched. Reader mute still
     *  gates the reader's own speech while held. */
    public void setHoldTalk(boolean held) {
        holdTalkActive = held;
        refreshKeepScreenOn();
    }

    /** Begin gating the stream mic while a Hold cue sounds.
     *  duckNow is true for the start cue (music lowers at
     *  once, before the mic opens) and false for the close
     *  cue (ducking releases normally while the cue is gated
     *  out). Returns the token to end this gate with. */
    public synchronized int beginHoldCueGate(boolean duckNow) {
        holdCueGateToken++;
        holdCueGateActive = true;
        holdCueDuck = duckNow;
        holdCueGateUntilMs = System.currentTimeMillis() + 700;
        refreshKeepScreenOn();
        return holdCueGateToken;
    }

    public synchronized void endHoldCueGate(int token) {
        if (token != holdCueGateToken) return;
        holdCueGateActive = false;
        holdCueDuck = false;
        refreshKeepScreenOn();
    }

    private boolean holdCueGated() {
        return holdCueGateActive
            && System.currentTimeMillis() < holdCueGateUntilMs;
    }

    public void setTorch(boolean on) {
        torchOn = on;
        postRender(new Runnable() {
            public void run() { applyCameraControls(); }
        });
    }
    public boolean isTorchOn() { return torchOn; }

    public void setZoomPct(int pct) {
        zoomPct = Math.max(100, Math.min(400, pct));
        postRender(new Runnable() {
            public void run() { applyCameraControls(); }
        });
    }
    public int zoomPct() { return zoomPct; }

    // ------------------------------------------- screen capture
    private MediaProjection projection;
    private volatile boolean screenConsentReady;

    /** Called by the UI after the system screen-capture consent
     *  dialog returns OK. The projection is created lazily when
     *  a screen source is actually on air. */
    public void onScreenConsent(int resultCode,
                                android.content.Intent data) {
        try {
            MediaProjectionManager mpm = (MediaProjectionManager)
                ctx.getSystemService(
                    Context.MEDIA_PROJECTION_SERVICE);
            if (mpm != null && resultCode
                    == android.app.Activity.RESULT_OK
                    && data != null) {
                projection = mpm.getMediaProjection(resultCode, data);
                screenConsentReady = projection != null;
                if (projection != null) {
                    projection.registerCallback(
                        new MediaProjection.Callback() {
                            public void onStop() {
                                screenConsentReady = false;
                                projection = null;
                                postRender(new Runnable() {
                                    public void run() {
                                        releaseScreenSource();
                                    }
                                });
                            }
                        }, mainHandler);
                }
            }
        } catch (Throwable t) {
            error("Screen capture could not start: "
                + t.getMessage());
        }
        postRender(new Runnable() {
            public void run() { refreshRunningSources(); }
        });
        refreshInternalAudio();
    }

    public boolean isScreenConsentReady() {
        return screenConsentReady;
    }

    // ---------------------------------------------- health
    public static final class Health {
        public boolean live, recording;
        public long liveSeconds, recordSeconds;
        public int fpsActual;
        public int videoKbpsActual;
        public long framesDropped;
        public int batteryPct;
        public boolean charging;
        public int thermalStatus;
        public int micPeakPct, masterPeakPct;
        public String saverNote = "";
        public final List<String> destinationLines =
            new ArrayList<String>();

        public String words() {
            StringBuilder sb = new StringBuilder();
            sb.append(live ? "Live for " + liveSeconds
                + " seconds. " : "Not live. ");
            if (recording) {
                sb.append("Recording for ").append(recordSeconds)
                  .append(" seconds. ");
            }
            sb.append("Picture ").append(fpsActual)
              .append(" frames per second, about ")
              .append(videoKbpsActual)
              .append(" kilobits per second video. ");
            if (framesDropped > 0) {
                sb.append(framesDropped)
                  .append(" frames dropped to keep up with the "
                      + "network. ");
            }
            sb.append("Microphone level ").append(micPeakPct)
              .append(" percent, master level ")
              .append(masterPeakPct).append(" percent. ");
            if (batteryPct >= 0) {
                sb.append("Battery ").append(batteryPct)
                  .append(" percent")
                  .append(charging ? ", charging" : "")
                  .append(". ");
            }
            sb.append(LiveStudioDevice.thermalWords(thermalStatus))
              .append(" ");
            if (!saverNote.isEmpty()) sb.append(saverNote).append(" ");
            for (String line : destinationLines) {
                sb.append(line).append(" ");
            }
            return sb.toString();
        }
    }

    public Health health() {
        Health h = new Health();
        h.live = live;
        h.recording = recording;
        long now = System.currentTimeMillis();
        h.liveSeconds = live ? (now - liveStartedAtMs) / 1000 : 0;
        h.recordSeconds = recording
            ? (now - recordStartedAtMs) / 1000 : 0;
        h.fpsActual = fpsActual;
        h.videoKbpsActual = videoKbpsActual;
        h.micPeakPct = micPeakPct;
        h.masterPeakPct = masterPeakPct;
        int[] batt = LiveStudioDevice.battery(ctx);
        h.batteryPct = batt[0];
        h.charging = batt[1] == 1;
        h.thermalStatus = LiveStudioDevice.thermalStatus(ctx);
        h.saverNote = saverNote;
        for (DestRuntime dr : destRuntimes.values()) {
            LiveStudioRtmp c = dr.client;
            if (c == null) {
                h.destinationLines.add(dr.destination.name
                    + ": connecting.");
            } else {
                h.framesDropped += c.framesDropped();
                h.destinationLines.add(dr.destination.name + ": "
                    + c.state()
                    + (c.isLive()
                        ? ", sent " + (c.bytesSent() / 1024)
                            + " kilobytes"
                        : "")
                    + (!c.lastError().isEmpty()
                        && !c.isLive()
                        ? ". " + c.lastError() : "")
                    + ".");
            }
        }
        return h;
    }

    // ------------------------------------- destinations runtime
    private final Map<String, DestRuntime> destRuntimes =
        new ConcurrentHashMap<String, DestRuntime>();

    private final class DestRuntime {
        final LiveStudioStore.Destination destination;
        final RuntimeOverride override;
        volatile LiveStudioRtmp client;
        volatile boolean stopped;
        Thread thread;

        DestRuntime(LiveStudioStore.Destination d,
                    RuntimeOverride override) {
            destination = d;
            this.override = override;
        }

        void start() {
            thread = new Thread(new Runnable() {
                public void run() { connectLoop(); }
            }, "bcw-live-dest-" + destination.name);
            thread.setDaemon(true);
            thread.start();
        }

        void stop() {
            boolean wasStopped = stopped;
            stopped = true;
            LiveStudioRtmp c = client;
            if (c != null) c.stop();
            if (thread != null) thread.interrupt();
            if (!wasStopped
                    && destinationStoppedListener != null) {
                try {
                    destinationStoppedListener
                        .onDestinationStopped(destination.id);
                } catch (Throwable ignored) {}
            }
        }

        /** Connect, and if the connection drops mid-stream,
         *  reconnect with backoff (2, 5, 10, 20, 30 seconds)
         *  without disturbing other destinations. */
        void connectLoop() {
            int[] backoff = {2, 5, 10, 20, 30};
            int attempt = 0;
            while (!stopped && live) {
                LiveStudioStore.Settings s = state.settings;
                final LiveStudioRtmp c = new LiveStudioRtmp(
                    destination.name,
                    override != null ? override.serverUrl
                        : destination.serverUrl,
                    override != null ? override.streamKey
                        : destination.streamKey,
                    new LiveStudioRtmp.Listener() {
                        public void onState(String st,
                                            String detail) {
                            if (LiveStudioRtmp.STATE_LIVE
                                    .equals(st)) {
                                status(detail);
                            } else if (LiveStudioRtmp.STATE_ERROR
                                    .equals(st)) {
                                error(detail);
                            }
                        }
                    });
                client = c;
                if (aacCsd != null) c.setAacConfig(aacCsd);
                if (avcConfigAnnexB != null) {
                    // Prime the sequence header; no frame is
                    // queued because config alone has no picture.
                    c.sendVideoAnnexB(avcConfigAnnexB, 0,
                        avcConfigAnnexB.length, 0, true);
                }
                boolean ok = c.connectAndPublish(s.width, s.height,
                    s.fps, s.videoBitrateKbps, s.audioBitrateKbps);
                if (ok) {
                    attempt = 0;
                    requestKeyframe();
                    // Wait until it drops or we are stopped.
                    while (!stopped && live && c.isLive()) {
                        try { Thread.sleep(500); }
                        catch (InterruptedException e) { return; }
                    }
                    c.stop();
                    if (stopped || !live) return;
                    status(destination.name
                        + " connection lost. Reconnecting.");
                }
                if (stopped || !live) return;
                int wait = backoff[Math.min(attempt,
                    backoff.length - 1)];
                attempt++;
                try { Thread.sleep(wait * 1000L); }
                catch (InterruptedException e) { return; }
            }
        }
    }

    // ------------------------------------------ reader mute
    private void startReaderMuteIfNeeded() {
        LiveStudioStore.State st = state;
        if (st == null || !st.settings.readerMute) return;
        if (readerMute == null) {
            readerMute = new LiveStudioReaderMute(ctx,
                new LiveStudioReaderMute.Listener() {
                    public void onReaderSpeaking(boolean speaking) {
                        readerSpeaking = speaking;
                    }
                });
        }
        readerMute.start(decorView,
            st.settings.readerMuteHeadphonesExempt);
    }

    private void stopReaderMuteIfIdle() {
        if (!live && !recording && readerMute != null) {
            readerMute.stop();
            readerSpeaking = false;
        }
    }

    /** Re-read the Reader mute setting while live (toggle). */
    public void refreshReaderMute() {
        LiveStudioStore.State st = state;
        if (st != null && st.settings.readerMute
                && (live || recording)) {
            startReaderMuteIfNeeded();
        } else if (readerMute != null) {
            readerMute.stop();
            readerSpeaking = false;
        }
    }

    public boolean isReaderSpeakingNow() { return readerSpeaking; }

    // ------------------------------------------ foreground svc
    private void startServiceIfNeeded() {
        boolean screenOnAir = state != null
            && state.settings.internalAudioOn;
        LiveStudioStore.State st = state;
        if (st != null && st.activeScene() != null) {
            for (LiveStudioStore.Source s
                    : st.activeScene().sources) {
                if (s.visible && LiveStudioStore.SRC_SCREEN
                        .equals(s.type)) {
                    screenOnAir = true;
                }
            }
        }
        LiveStudioService.start(ctx, screenOnAir);
    }

    private void stopServiceIfIdle() {
        if (!live && !recording) LiveStudioService.stop(ctx);
    }

    // ============================================================
    // Encoding: MediaCodec AVC (surface input) + AAC, one encode
    // shared by every destination and the recording.
    // ============================================================
    private MediaCodec videoCodec;
    private MediaCodec audioCodec;
    private Surface encoderSurface;
    private Thread videoDrainThread;
    private Thread audioDrainThread;
    private Thread mixerThread;
    private volatile boolean drainRunning;
    private volatile long streamBaseNano;
    private volatile byte[] avcConfigAnnexB;
    private volatile byte[] aacCsd;
    private volatile MediaFormat videoFormat;
    private volatile MediaFormat audioFormat;
    private volatile int fpsActual;
    private volatile int videoKbpsActual;
    private long videoBytesWindow;
    private long videoWindowStartMs;
    private int framesWindow;
    private volatile int currentVideoBitrateKbps;

    private synchronized String startEncodingIfNeeded() {
        if (encoding) return null;
        LiveStudioStore.State st = state;
        if (st == null) return "Studio is not ready yet.";
        LiveStudioStore.Settings s = st.settings;
        try {
            MediaFormat vfmt = MediaFormat.createVideoFormat(
                MediaFormat.MIMETYPE_VIDEO_AVC, s.width, s.height);
            vfmt.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities
                    .COLOR_FormatSurface);
            vfmt.setInteger(MediaFormat.KEY_BIT_RATE,
                s.videoBitrateKbps * 1000);
            currentVideoBitrateKbps = s.videoBitrateKbps;
            vfmt.setInteger(MediaFormat.KEY_FRAME_RATE, s.fps);
            vfmt.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,
                Math.max(1, s.keyframeSec));
            try {
                vfmt.setInteger(MediaFormat.KEY_PROFILE,
                    MediaCodecInfo.CodecProfileLevel.AVCProfileHigh);
                vfmt.setInteger(MediaFormat.KEY_LEVEL,
                    MediaCodecInfo.CodecProfileLevel.AVCLevel41);
            } catch (Throwable ignored) {}
            videoCodec = MediaCodec.createEncoderByType(
                MediaFormat.MIMETYPE_VIDEO_AVC);
            videoCodec.configure(vfmt, null, null,
                MediaCodec.CONFIGURE_FLAG_ENCODE);
            encoderSurface = videoCodec.createInputSurface();
            videoCodec.start();

            MediaFormat afmt = MediaFormat.createAudioFormat(
                MediaFormat.MIMETYPE_AUDIO_AAC, 44100, 2);
            afmt.setInteger(MediaFormat.KEY_AAC_PROFILE,
                MediaCodecInfo.CodecProfileLevel.AACObjectLC);
            afmt.setInteger(MediaFormat.KEY_BIT_RATE,
                s.audioBitrateKbps * 1000);
            afmt.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384);
            audioCodec = MediaCodec.createEncoderByType(
                MediaFormat.MIMETYPE_AUDIO_AAC);
            audioCodec.configure(afmt, null, null,
                MediaCodec.CONFIGURE_FLAG_ENCODE);
            audioCodec.start();
        } catch (Throwable t) {
            releaseCodecs();
            return "The phone's video encoder could not start: "
                + t.getMessage();
        }
        streamBaseNano = System.nanoTime();
        encoding = true;
        drainRunning = true;
        ensureRenderThread();
        postRender(new Runnable() {
            public void run() {
                rebuildEncoderEglSurface();
                refreshRunningSources();
            }
        });
        videoDrainThread = new Thread(new Runnable() {
            public void run() { drainVideo(); }
        }, "bcw-live-vdrain");
        videoDrainThread.setDaemon(true);
        videoDrainThread.start();
        audioDrainThread = new Thread(new Runnable() {
            public void run() { drainAudio(); }
        }, "bcw-live-adrain");
        audioDrainThread.setDaemon(true);
        audioDrainThread.start();
        mixerThread = new Thread(new Runnable() {
            public void run() { mixerLoop(); }
        }, "bcw-live-mixer");
        mixerThread.setDaemon(true);
        mixerThread.start();
        startSaverWatcher();
        refreshInternalAudio();
        refreshBgMonitor();
        return null;
    }

    private synchronized void stopEncoding() {
        if (!encoding) return;
        encoding = false;
        drainRunning = false;
        stopInternalCapture();
        stopBgMonitor();
        stopSaverWatcher();
        postRender(new Runnable() {
            public void run() {
                destroyEncoderEglSurface();
                refreshRunningSources();
            }
        });
        releaseCodecs();
        fpsActual = 0;
        videoKbpsActual = 0;
    }

    private void releaseCodecs() {
        try {
            if (videoCodec != null) {
                videoCodec.stop();
                videoCodec.release();
            }
        } catch (Throwable ignored) {}
        try {
            if (audioCodec != null) {
                audioCodec.stop();
                audioCodec.release();
            }
        } catch (Throwable ignored) {}
        videoCodec = null;
        audioCodec = null;
        if (encoderSurface != null) {
            encoderSurface.release();
            encoderSurface = null;
        }
        videoFormat = null;
        audioFormat = null;
    }

    private void requestKeyframe() {
        try {
            if (videoCodec != null) {
                Bundle b = new Bundle();
                b.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME,
                    0);
                videoCodec.setParameters(b);
            }
        } catch (Throwable ignored) {}
    }

    private void setEncoderBitrateKbps(int kbps) {
        if (kbps == currentVideoBitrateKbps) return;
        currentVideoBitrateKbps = kbps;
        try {
            if (videoCodec != null) {
                Bundle b = new Bundle();
                b.putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE,
                    kbps * 1000);
                videoCodec.setParameters(b);
            }
        } catch (Throwable ignored) {}
    }

    private int streamTimestampMs(long ptsUs) {
        return (int) Math.max(0, ptsUs / 1000);
    }

    private void drainVideo() {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        while (drainRunning && videoCodec != null) {
            int idx;
            try {
                idx = videoCodec.dequeueOutputBuffer(info, 100000);
            } catch (Throwable t) {
                break;
            }
            if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                videoFormat = videoCodec.getOutputFormat();
                ByteBuffer csd0 = videoFormat.getByteBuffer("csd-0");
                ByteBuffer csd1 = videoFormat.getByteBuffer("csd-1");
                if (csd0 != null) {
                    int len = csd0.remaining()
                        + (csd1 != null ? csd1.remaining() : 0);
                    byte[] cfg = new byte[len];
                    csd0.get(cfg, 0, csd0.remaining());
                    if (csd1 != null) {
                        // csd-1 position was consumed above only
                        // for csd0; copy PPS after SPS.
                        int spsLen = len - csd1.remaining();
                        csd1.get(cfg, spsLen, csd1.remaining());
                    }
                    avcConfigAnnexB = cfg;
                    for (DestRuntime dr : destRuntimes.values()) {
                        if (dr.client != null) {
                            dr.client.sendVideoAnnexB(cfg, 0,
                                cfg.length, 0, true);
                        }
                    }
                }
                continue;
            }
            if (idx < 0) continue;
            ByteBuffer buf = videoCodec.getOutputBuffer(idx);
            if (buf != null && info.size > 0
                    && (info.flags
                        & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                byte[] data = new byte[info.size];
                buf.position(info.offset);
                buf.get(data);
                boolean key = (info.flags
                    & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;
                int ts = streamTimestampMs(info.presentationTimeUs);
                for (DestRuntime dr : destRuntimes.values()) {
                    if (dr.client != null) {
                        dr.client.sendVideoAnnexB(data, 0,
                            data.length, ts, key);
                    }
                }
                writeToMuxer(true, data, info);
                // health window
                long now = System.currentTimeMillis();
                if (videoWindowStartMs == 0) {
                    videoWindowStartMs = now;
                }
                videoBytesWindow += data.length;
                framesWindow++;
                if (now - videoWindowStartMs >= 2000) {
                    double secs =
                        (now - videoWindowStartMs) / 1000.0;
                    fpsActual = (int) Math.round(
                        framesWindow / secs);
                    videoKbpsActual = (int) Math.round(
                        videoBytesWindow * 8 / 1000.0 / secs);
                    videoBytesWindow = 0;
                    framesWindow = 0;
                    videoWindowStartMs = now;
                }
            }
            try { videoCodec.releaseOutputBuffer(idx, false); }
            catch (Throwable ignored) {}
        }
    }

    private void drainAudio() {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        while (drainRunning && audioCodec != null) {
            int idx;
            try {
                idx = audioCodec.dequeueOutputBuffer(info, 100000);
            } catch (Throwable t) {
                break;
            }
            if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                audioFormat = audioCodec.getOutputFormat();
                ByteBuffer csd0 = audioFormat.getByteBuffer("csd-0");
                if (csd0 != null) {
                    byte[] cfg = new byte[csd0.remaining()];
                    csd0.get(cfg);
                    aacCsd = cfg;
                    for (DestRuntime dr : destRuntimes.values()) {
                        if (dr.client != null) {
                            dr.client.setAacConfig(cfg);
                        }
                    }
                }
                continue;
            }
            if (idx < 0) continue;
            ByteBuffer buf = audioCodec.getOutputBuffer(idx);
            if (buf != null && info.size > 0
                    && (info.flags
                        & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                byte[] data = new byte[info.size];
                buf.position(info.offset);
                buf.get(data);
                int ts = streamTimestampMs(info.presentationTimeUs);
                for (DestRuntime dr : destRuntimes.values()) {
                    if (dr.client != null) {
                        dr.client.sendAudioAac(data, 0, data.length,
                            ts);
                    }
                }
                writeToMuxer(false, data, info);
            }
            try { audioCodec.releaseOutputBuffer(idx, false); }
            catch (Throwable ignored) {}
        }
    }

    // --------------------------------------------------- muxer
    private MediaMuxer muxer;
    private ParcelFileDescriptor muxerFd;
    private Uri muxerUri;
    private int muxerVideoTrack = -1, muxerAudioTrack = -1;
    private boolean muxerStarted;
    private volatile boolean muxerWaitKeyframe;
    private long muxerBasePtsUs = -1;

    private synchronized String openMuxer() {
        String stamp = new SimpleDateFormat(
            "yyyy-MM-dd-HHmmss", Locale.US).format(new Date());
        recordingName = "BCW Live " + stamp + ".mp4";
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues values = new ContentValues();
                values.put(MediaStore.Video.Media.DISPLAY_NAME,
                    recordingName);
                values.put(MediaStore.Video.Media.MIME_TYPE,
                    "video/mp4");
                values.put(MediaStore.Video.Media.RELATIVE_PATH,
                    Environment.DIRECTORY_MOVIES
                        + "/BCW Live Studio");
                values.put(MediaStore.Video.Media.IS_PENDING, 1);
                muxerUri = ctx.getContentResolver().insert(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                    values);
                if (muxerUri == null) {
                    return "Recording file could not be created.";
                }
                muxerFd = ctx.getContentResolver()
                    .openFileDescriptor(muxerUri, "rw");
                muxer = new MediaMuxer(muxerFd.getFileDescriptor(),
                    MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            } else {
                File dir = new File(ctx.getExternalFilesDir(
                    Environment.DIRECTORY_MOVIES), "BCW Live Studio");
                if (!dir.exists()) dir.mkdirs();
                File f = new File(dir, recordingName);
                recordingName = f.getAbsolutePath();
                muxer = new MediaMuxer(f.getAbsolutePath(),
                    MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            }
        } catch (Throwable t) {
            return "Recording could not start: " + t.getMessage();
        }
        muxerVideoTrack = -1;
        muxerAudioTrack = -1;
        muxerStarted = false;
        muxerBasePtsUs = -1;
        return null;
    }

    private synchronized void writeToMuxer(boolean video,
            byte[] data, MediaCodec.BufferInfo info) {
        if (!recording || muxer == null) return;
        try {
            if (muxerVideoTrack < 0 && videoFormat != null) {
                muxerVideoTrack = muxer.addTrack(videoFormat);
            }
            if (muxerAudioTrack < 0 && audioFormat != null) {
                muxerAudioTrack = muxer.addTrack(audioFormat);
            }
            if (!muxerStarted) {
                if (muxerVideoTrack < 0 || muxerAudioTrack < 0) {
                    return;
                }
                muxer.start();
                muxerStarted = true;
            }
            if (video && muxerWaitKeyframe) {
                if ((info.flags
                        & MediaCodec.BUFFER_FLAG_KEY_FRAME) == 0) {
                    return;
                }
                muxerWaitKeyframe = false;
                muxerBasePtsUs = info.presentationTimeUs;
            }
            if (muxerBasePtsUs < 0) {
                if (!video) return; // wait for first keyframe
                muxerBasePtsUs = info.presentationTimeUs;
            }
            long pts = info.presentationTimeUs - muxerBasePtsUs;
            if (pts < 0) return;
            MediaCodec.BufferInfo out = new MediaCodec.BufferInfo();
            out.set(0, data.length, pts, info.flags);
            muxer.writeSampleData(
                video ? muxerVideoTrack : muxerAudioTrack,
                ByteBuffer.wrap(data), out);
        } catch (Throwable t) {
            Log.w(TAG, "muxer write failed", t);
        }
    }

    private synchronized void closeMuxer() {
        try {
            if (muxer != null) {
                if (muxerStarted) muxer.stop();
                muxer.release();
            }
        } catch (Throwable ignored) {}
        muxer = null;
        muxerStarted = false;
        try {
            if (muxerFd != null) muxerFd.close();
        } catch (Throwable ignored) {}
        muxerFd = null;
        try {
            if (muxerUri != null
                    && Build.VERSION.SDK_INT >= 29) {
                ContentValues values = new ContentValues();
                values.put(MediaStore.Video.Media.IS_PENDING, 0);
                ctx.getContentResolver().update(muxerUri, values,
                    null, null);
            }
        } catch (Throwable ignored) {}
        muxerUri = null;
    }

    // ============================================================
    // Audio mixer: microphone + media-file sound, gains, ducking,
    // Reader-mute gate, hold-to-talk, soft limiter -> AAC input.
    // Media sound is decoded to PCM by per-source decoder threads
    // (video picture comes from MediaPlayer, muted; its sound
    // track is decoded here so it can be mixed and ducked).
    // ============================================================
    private static final int SAMPLE_RATE = 44100;
    private static final int MIX_FRAMES = 1024; // ~23 ms blocks

    /** Ring buffer of stereo 16-bit PCM for one media source. */
    static final class PcmRing {
        private final short[] buf = new short[SAMPLE_RATE * 2 * 2];
        private int head, tail, size;
        synchronized void write(short[] data, int off, int len) {
            for (int i = 0; i < len; i++) {
                if (size == buf.length) { // drop oldest
                    head = (head + 2) % buf.length;
                    size -= 2;
                }
                buf[tail] = data[off + i];
                tail = (tail + 1) % buf.length;
                size++;
            }
        }
        /** Read up to len samples; returns count read. */
        synchronized int read(short[] out, int off, int len) {
            int n = Math.min(len, size);
            for (int i = 0; i < n; i++) {
                out[off + i] = buf[head];
                head = (head + 1) % buf.length;
                size--;
            }
            return n;
        }
        synchronized void clear() { head = tail = size = 0; }
    }

    private final Map<String, PcmRing> mediaPcm =
        new ConcurrentHashMap<String, PcmRing>();
    private final Map<String, Thread> mediaDecoders =
        new ConcurrentHashMap<String, Thread>();
    private final Map<String, Boolean> mediaDecoderStop =
        new ConcurrentHashMap<String, Boolean>();
    // Approximate decode position/duration per media source,
    // for the spoken background-music status (remaining time).
    private final Map<String, Long> mediaPositionMs =
        new ConcurrentHashMap<String, Long>();
    private final Map<String, Long> mediaDurationMs =
        new ConcurrentHashMap<String, Long>();
    // Tracks that finished (not looped), so the spoken music
    // status can say stopped instead of playing for ever.
    private final java.util.Set<String> mediaEnded =
        java.util.Collections.newSetFromMap(
            new ConcurrentHashMap<String, Boolean>());

    private void startMediaDecoder(
            final LiveStudioStore.Source src) {
        if (mediaDecoders.containsKey(src.id)) return;
        if (src.uri == null || src.uri.isEmpty()) return;
        final PcmRing ring = new PcmRing();
        mediaEnded.remove(src.id);
        mediaPcm.put(src.id, ring);
        mediaDecoderStop.put(src.id, Boolean.FALSE);
        Thread t = new Thread(new Runnable() {
            public void run() { decodeMediaAudio(src, ring); }
        }, "bcw-live-media-" + src.name);
        t.setDaemon(true);
        mediaDecoders.put(src.id, t);
        t.start();
    }

    private void stopMediaDecoder(String sourceId) {
        mediaDecoderStop.put(sourceId, Boolean.TRUE);
        mediaDecoders.remove(sourceId);
        PcmRing ring = mediaPcm.remove(sourceId);
        if (ring != null) ring.clear();
    }

    private void decodeMediaAudio(LiveStudioStore.Source src,
                                  PcmRing ring) {
        while (!Boolean.TRUE.equals(mediaDecoderStop.get(src.id))) {
            MediaExtractor extractor = new MediaExtractor();
            MediaCodec decoder = null;
            try {
                extractor.setDataSource(ctx, Uri.parse(src.uri),
                    null);
                int track = -1;
                MediaFormat format = null;
                for (int i = 0; i < extractor.getTrackCount(); i++) {
                    MediaFormat f = extractor.getTrackFormat(i);
                    String mime = f.getString(MediaFormat.KEY_MIME);
                    if (mime != null && mime.startsWith("audio/")) {
                        track = i;
                        format = f;
                        break;
                    }
                }
                if (track < 0) {
                    mediaEnded.add(src.id);
                    return; // picture only, no sound
                }
                extractor.selectTrack(track);
                if (format.containsKey(MediaFormat.KEY_DURATION)) {
                    mediaDurationMs.put(src.id,
                        format.getLong(MediaFormat.KEY_DURATION)
                            / 1000);
                }
                if (src.trimStartSec > 0) {
                    extractor.seekTo(src.trimStartSec * 1000000L,
                        MediaExtractor.SEEK_TO_CLOSEST_SYNC);
                }
                String mime = format.getString(MediaFormat.KEY_MIME);
                decoder = MediaCodec.createDecoderByType(mime);
                decoder.configure(format, null, null, 0);
                decoder.start();
                int inRate = format.containsKey(
                        MediaFormat.KEY_SAMPLE_RATE)
                    ? format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    : SAMPLE_RATE;
                int inChannels = format.containsKey(
                        MediaFormat.KEY_CHANNEL_COUNT)
                    ? format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    : 2;
                MediaCodec.BufferInfo info =
                    new MediaCodec.BufferInfo();
                boolean inputDone = false, outputDone = false;
                while (!outputDone
                        && !Boolean.TRUE.equals(
                            mediaDecoderStop.get(src.id))) {
                    if (!inputDone) {
                        int idx = decoder.dequeueInputBuffer(10000);
                        if (idx >= 0) {
                            ByteBuffer buf =
                                decoder.getInputBuffer(idx);
                            int n = extractor.readSampleData(buf, 0);
                            long pts = extractor.getSampleTime();
                            if (pts >= 0) {
                                mediaPositionMs.put(src.id,
                                    pts / 1000);
                            }
                            boolean pastTrim = src.trimEndSec > 0
                                && pts > src.trimEndSec * 1000000L;
                            if (n < 0 || pastTrim) {
                                decoder.queueInputBuffer(idx, 0, 0,
                                    0, MediaCodec
                                        .BUFFER_FLAG_END_OF_STREAM);
                                inputDone = true;
                            } else {
                                decoder.queueInputBuffer(idx, 0, n,
                                    pts, 0);
                                extractor.advance();
                            }
                        }
                    }
                    int outIdx =
                        decoder.dequeueOutputBuffer(info, 10000);
                    if (outIdx >= 0) {
                        ByteBuffer buf =
                            decoder.getOutputBuffer(outIdx);
                        if (buf != null && info.size > 0) {
                            buf.position(info.offset);
                            buf.limit(info.offset + info.size);
                            short[] pcm = new short[info.size / 2];
                            buf.order(ByteOrder.LITTLE_ENDIAN)
                                .asShortBuffer().get(pcm);
                            ring.write(resampleToStereo44k(pcm,
                                inRate, inChannels), 0,
                                resampleLength(pcm.length, inRate,
                                    inChannels));
                        }
                        decoder.releaseOutputBuffer(outIdx, false);
                        if ((info.flags & MediaCodec
                                .BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true;
                        }
                    } else if (outIdx == MediaCodec
                            .INFO_OUTPUT_FORMAT_CHANGED) {
                        MediaFormat of = decoder.getOutputFormat();
                        if (of.containsKey(
                                MediaFormat.KEY_SAMPLE_RATE)) {
                            inRate = of.getInteger(
                                MediaFormat.KEY_SAMPLE_RATE);
                        }
                        if (of.containsKey(
                                MediaFormat.KEY_CHANNEL_COUNT)) {
                            inChannels = of.getInteger(
                                MediaFormat.KEY_CHANNEL_COUNT);
                        }
                    }
                    // Pace: do not decode far ahead of playback.
                    while (ring.size > SAMPLE_RATE * 2
                            && !Boolean.TRUE.equals(
                                mediaDecoderStop.get(src.id))) {
                        Thread.sleep(50);
                    }
                }
            } catch (Throwable t) {
                Log.w(TAG, "media audio decode failed for "
                    + src.name, t);
                mediaEnded.add(src.id);
                return;
            } finally {
                try {
                    if (decoder != null) {
                        decoder.stop();
                        decoder.release();
                    }
                } catch (Throwable ignored) {}
                extractor.release();
            }
            if (!src.loop) {
                mediaEnded.add(src.id);
                return;
            }
            mediaEnded.remove(src.id);
            // loop: decode again from the trim start
        }
    }

    /** Resample any PCM to the mixer's 44.1 kHz stereo. */
    public static short[] resampleForMixer(short[] in, int inRate,
                                           int channels) {
        return resampleToStereo44k(in, inRate, channels);
    }

    // Guest monitor feed: the mixer copies the guest mix here;
    // LiveStudioGuests plays it to the host ear at monitor
    // volume. Bounded: oldest blocks drop, never grows.
    private static final java.util.concurrent.ArrayBlockingQueue<short[]>
        monitorBlocks =
            new java.util.concurrent.ArrayBlockingQueue<short[]>(8);

    public static short[] takeMonitorBlock() {
        return monitorBlocks.poll();
    }

    private static int resampleLength(int inSamples, int inRate,
                                      int inChannels) {
        int frames = inSamples / Math.max(1, inChannels);
        return (int) ((long) frames * SAMPLE_RATE / inRate) * 2;
    }

    /** Linear resample to 44.1 kHz stereo (good enough for
     *  programme audio; keeps the mixer single-rate). */
    private static short[] resampleToStereo44k(short[] in,
            int inRate, int inChannels) {
        int frames = in.length / Math.max(1, inChannels);
        int outFrames = (int) ((long) frames * SAMPLE_RATE
            / Math.max(1, inRate));
        short[] out = new short[outFrames * 2];
        for (int i = 0; i < outFrames; i++) {
            double pos = (double) i * inRate / SAMPLE_RATE;
            int idx = (int) pos;
            double frac = pos - idx;
            for (int ch = 0; ch < 2; ch++) {
                int srcCh = Math.min(ch, inChannels - 1);
                int a = in[Math.min(frames - 1, idx)
                    * inChannels + srcCh];
                int b = in[Math.min(frames - 1, idx + 1)
                    * inChannels + srcCh];
                out[i * 2 + ch] = (short) (a + (b - a) * frac);
            }
        }
        return out;
    }

    // ------------------------------------------------ internal audio
    // Other-app sound via AudioPlaybackCapture (Android 10+).
    // Honest limits, also told in the UI: Android consent is
    // needed, only apps that allow playback capture are heard
    // (many music/video apps and all calls opt out), and the
    // screen reader is accessibility audio, not media, so it is
    // normally NOT captured. Captured PCM joins the same mixer,
    // so muting the mic leaves internal audio only.
    private final PcmRing internalPcm = new PcmRing();
    private volatile boolean internalRunning;
    private Thread internalThread;
    private volatile String internalError = "";

    public boolean isInternalAudioSupported() {
        return Build.VERSION.SDK_INT >= 29;
    }
    public boolean isInternalAudioRunning() {
        return internalRunning;
    }
    public String internalAudioError() { return internalError; }

    /** Start/stop capture to match settings + consent + encoding.
     *  Safe to call on every toggle; never throws to the UI. */
    public synchronized void refreshInternalAudio() {
        LiveStudioStore.State st = state;
        boolean want = encoding && st != null
            && st.settings.internalAudioOn
            && isInternalAudioSupported()
            && projection != null && screenConsentReady;
        if (want && !internalRunning) startInternalCapture();
        else if (!want && internalRunning) stopInternalCapture();
    }

    private void startInternalCapture() {
        internalRunning = true;
        internalError = "";
        internalPcm.clear();
        internalThread = new Thread(new Runnable() {
            public void run() { internalCaptureLoop(); }
        }, "bcw-live-internal");
        internalThread.setDaemon(true);
        internalThread.start();
    }

    private synchronized void stopInternalCapture() {
        internalRunning = false;
        internalPcm.clear();
    }

    private void internalCaptureLoop() {
        AudioRecord rec = null;
        try {
            AudioPlaybackCaptureConfiguration config =
                new AudioPlaybackCaptureConfiguration.Builder(
                        projection)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .build();
            AudioFormat format = new AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                .build();
            int minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_STEREO,
                AudioFormat.ENCODING_PCM_16BIT);
            rec = new AudioRecord.Builder()
                .setAudioFormat(format)
                .setBufferSizeInBytes(
                    Math.max(minBuf, SAMPLE_RATE * 4))
                .setAudioPlaybackCaptureConfig(config)
                .build();
            if (rec.getState() != AudioRecord.STATE_INITIALIZED) {
                throw new IllegalStateException(
                    "capture not initialised");
            }
            rec.startRecording();
            short[] buf = new short[MIX_FRAMES * 2];
            while (internalRunning && drainRunning) {
                int n = rec.read(buf, 0, buf.length);
                if (n > 0) internalPcm.write(buf, 0, n);
                else if (n < 0) break;
            }
        } catch (Throwable t) {
            internalError = "Internal audio could not start on "
                + "this phone. Other apps may block capture, or "
                + "Android refused it. Your microphone and scene "
                + "sound are not affected.";
            Log.w(TAG, "internal audio failed", t);
            error(internalError);
        } finally {
            internalRunning = false;
            try {
                if (rec != null) { rec.stop(); rec.release(); }
            } catch (Throwable ignored) {}
        }
    }

    // --------------------------------------- background music monitor
    // The mixer copies the background-music channel (exactly the
    // gain viewers hear) here; a small AudioTrack plays it on
    // this phone when the monitor is on. Headphones advised in
    // the UI so the mic does not pick it up again.
    private final java.util.concurrent.ArrayBlockingQueue<short[]>
        bgMonitorBlocks =
            new java.util.concurrent.ArrayBlockingQueue<short[]>(8);
    private volatile boolean bgMonitorRunning;
    private Thread bgMonitorThread;

    public synchronized void refreshBgMonitor() {
        LiveStudioStore.State st = state;
        boolean want = encoding && st != null
            && st.settings.bgMusicMonitorOn;
        if (want && !bgMonitorRunning) {
            bgMonitorRunning = true;
            bgMonitorThread = new Thread(new Runnable() {
                public void run() { bgMonitorLoop(); }
            }, "bcw-live-bgmonitor");
            bgMonitorThread.setDaemon(true);
            bgMonitorThread.start();
        } else if (!want) {
            stopBgMonitor();
        }
    }

    private synchronized void stopBgMonitor() {
        bgMonitorRunning = false;
        bgMonitorBlocks.clear();
    }

    private void bgMonitorLoop() {
        AudioTrack track = null;
        try {
            int minBuf = AudioTrack.getMinBufferSize(SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_STEREO,
                AudioFormat.ENCODING_PCM_16BIT);
            AudioAttributes attrs = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build();
            AudioFormat format = new AudioFormat.Builder()
                .setSampleRate(SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .build();
            track = new AudioTrack(attrs, format,
                Math.max(minBuf, SAMPLE_RATE * 4),
                AudioTrack.MODE_STREAM,
                android.media.AudioManager
                    .AUDIO_SESSION_ID_GENERATE);
            track.play();
            while (bgMonitorRunning && drainRunning) {
                short[] block = bgMonitorBlocks.poll(100,
                    java.util.concurrent.TimeUnit.MILLISECONDS);
                if (block != null) {
                    track.write(block, 0, block.length);
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "background monitor failed", t);
        } finally {
            bgMonitorRunning = false;
            try {
                if (track != null) { track.stop(); track.release(); }
            } catch (Throwable ignored) {}
        }
    }

    /** The music source of the current scene: a source marked
     *  Background audio wins; otherwise a plain audio-file
     *  source is the music (Music channel). Classification is
     *  spoken plainly so a track like the owner's M is never
     *  reported as "no background music" just because the
     *  Background mark was not set. Audio sources play even
     *  when their picture is hidden: audio is invisible. */
    private LiveStudioStore.Source musicSource(
            LiveStudioStore.State st) {
        if (st == null) return null;
        LiveStudioStore.Scene scene =
            st.sceneById(currentSceneId());
        if (scene == null) return null;
        LiveStudioStore.Source plainAudio = null;
        for (LiveStudioStore.Source src : scene.sources) {
            if (src.backgroundAudio
                    && LiveStudioStore.sourceHasSound(src.type)) {
                return src;
            }
            if (plainAudio == null
                    && LiveStudioStore.SRC_AUDIO.equals(src.type)) {
                plainAudio = src;
            }
        }
        return plainAudio;
    }

    private String musicStateWord(LiveStudioStore.State st,
            LiveStudioStore.Source bg) {
        if (bg == null) return "none";
        if (!bg.playing) return "paused";
        if (bg.muted || st.settings.musicMuted) return "muted";
        if (!encoding) return "ready, starts when live";
        if (mediaEnded.contains(bg.id)) return "stopped, finished";
        return "playing";
    }

    /** One-swipe short music state for setup and live top. */
    public String musicStatusShort() {
        LiveStudioStore.State st = state;
        if (st == null) return "Music: not ready.";
        LiveStudioStore.Source bg = musicSource(st);
        if (bg == null) {
            return "Music: none in this scene. Monitor "
                + (st.settings.bgMusicMonitorOn ? "on" : "off")
                + ".";
        }
        return "Music " + musicStateWord(st, bg) + ": "
            + bg.name + ", normal volume "
            + st.settings.musicVolume + " percent, monitor "
            + (st.settings.bgMusicMonitorOn ? "on" : "off")
            + ".";
    }

    /** Spoken background-music status: playing, paused or
     *  stopped, track, about how much remains, mixer volume
     *  and monitor. */
    public String backgroundMusicStatus() {
        LiveStudioStore.State st = state;
        if (st == null) return "Background music: not ready.";
        LiveStudioStore.Source bg = musicSource(st);
        if (bg == null) {
            return "No music in this scene. Add an audio file "
                + "source in Sources, or switch to a scene "
                + "that has one. Monitor on this phone is "
                + (st.settings.bgMusicMonitorOn ? "on" : "off")
                + ".";
        }
        StringBuilder sb = new StringBuilder();
        sb.append(bg.backgroundAudio
                ? "Background music " : "Music ")
          .append(musicStateWord(st, bg))
          .append(": ").append(bg.name).append(". ");
        if (!bg.backgroundAudio) {
            sb.append("It is an audio file on the Music "
                + "channel, not marked Background; it still "
                + "plays to viewers and ducks with the Music "
                + "settings. ");
        }
        if (!encoding && bg.playing) {
            sb.append("It starts when you go live or record. ");
        } else if (!bg.playing) {
            sb.append("It is paused in Sources. ");
        } else if (bg.muted || st.settings.musicMuted) {
            sb.append("It is muted in the mixer. ");
        }
        Long dur = mediaDurationMs.get(bg.id);
        Long pos = mediaPositionMs.get(bg.id);
        if (dur != null && dur > 0
                && !mediaEnded.contains(bg.id)) {
            long remainMs = Math.max(0, dur
                - (pos == null ? 0 : pos));
            sb.append("About ").append(remainMs / 60000)
              .append(" minutes ")
              .append((remainMs % 60000) / 1000)
              .append(" seconds remaining")
              .append(bg.loop ? ", then it loops" : "")
              .append(". ");
        }
        sb.append("Music normal volume ")
          .append(st.settings.musicVolume)
          .append(" percent, track volume ")
          .append(bg.volume).append(" percent. Monitor on "
              + "this phone is ")
          .append(st.settings.bgMusicMonitorOn ? "on" : "off")
          .append(".");
        return sb.toString();
    }

    private void mixerLoop() {
        AudioRecord mic = null;
        AutomaticGainControl micAgc = null;
        NoiseSuppressor micNs = null;
        AcousticEchoCanceler micAec = null;
        try {
            int minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT);
            mic = new AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                Math.max(minBuf, SAMPLE_RATE));
            if (mic.getState() != AudioRecord.STATE_INITIALIZED) {
                mic.release();
                mic = new AudioRecord(
                    MediaRecorder.AudioSource.MIC, SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    Math.max(minBuf, SAMPLE_RATE));
            }
            mic.startRecording();
            // Phone voice processing where the phone offers
            // it (owner, 2026-12-29 evening: voice was very
            // low and unclear). Each effect is guarded on its
            // own and released with the mic below; a phone
            // without one simply keeps the safe gain and
            // compression in the mixer.
            try {
                int session = mic.getAudioSessionId();
                if (AutomaticGainControl.isAvailable()) {
                    micAgc = AutomaticGainControl.create(session);
                    if (micAgc != null) micAgc.setEnabled(true);
                }
                if (NoiseSuppressor.isAvailable()) {
                    micNs = NoiseSuppressor.create(session);
                    if (micNs != null) micNs.setEnabled(true);
                }
                if (AcousticEchoCanceler.isAvailable()) {
                    micAec = AcousticEchoCanceler.create(session);
                    if (micAec != null) micAec.setEnabled(true);
                }
            } catch (Throwable ignored) {}
        } catch (Throwable t) {
            error("Microphone could not start. Check the "
                + "microphone permission. Media sound will "
                + "still stream.");
            mic = null;
        }
        short[] micBuf = new short[MIX_FRAMES];
        short[] mediaBuf = new short[MIX_FRAMES * 2];
        short[] internalBuf = new short[MIX_FRAMES * 2];
        float[] mix = new float[MIX_FRAMES * 2];
        float[] monitorMix = new float[MIX_FRAMES * 2];
        long samplesWritten = 0;
        // Per-target ducking gains: 0 Music, 1 Video,
        // 2 Background. Each fades down/up at its own times.
        double[] duckGain = {1.0, 1.0, 1.0};
        long voiceUntilMs = 0;
        // Adaptive voice detection: a slow noise-floor
        // estimate with separate on/off thresholds
        // (hysteresis), far below the old fixed RMS 700 that
        // missed normal quiet speech, so ducking follows
        // real speech and silence releases it.
        double noiseFloor = 60.0;
        boolean voiceActive = false;
        double micMakeupGain = 1.0;
        long guestVoiceUntilMs = 0;
        try {
            while (drainRunning) {
                long blockStart = System.nanoTime();
                LiveStudioStore.State st = state;
                LiveStudioStore.Settings s = st != null
                    ? st.settings : new LiveStudioStore.Settings();
                // --- microphone ---
                int micRead = 0;
                double micRms = 0;
                if (mic != null) {
                    micRead = mic.read(micBuf, 0, MIX_FRAMES);
                    if (micRead < 0) micRead = 0;
                    long sum = 0;
                    for (int i = 0; i < micRead; i++) {
                        sum += (long) micBuf[i] * micBuf[i];
                    }
                    micRms = micRead > 0
                        ? Math.sqrt(sum / (double) micRead) : 0;
                }
                micPeakPct = (int) Math.min(100,
                    micRms / 32768.0 * 100 * 2);
                double thresholdOn = Math.max(120.0,
                    Math.min(650.0, noiseFloor * 2.2 + 60.0));
                double thresholdOff = thresholdOn * 0.6;
                boolean voiceNow = voiceActive
                    ? micRms > thresholdOff
                    : micRms > thresholdOn;
                voiceActive = voiceNow;
                if (!voiceNow) {
                    // Learn the room only from non-speech, so
                    // speech itself never raises the floor.
                    noiseFloor += (Math.min(micRms, 400.0)
                        - noiseFloor) * 0.02;
                    if (noiseFloor < 20.0) noiseFloor = 20.0;
                    if (noiseFloor > 400.0) noiseFloor = 400.0;
                }
                if (voiceNow) {
                    voiceUntilMs = System.currentTimeMillis() + 700;
                }
                // Safe makeup gain for quiet speech: lift a
                // low voice towards a clear level, at most
                // 2.5 times, smoothed so it never pumps, and
                // back to 1 in silence so room noise is not
                // lifted. Loud speech stays at 1 and the soft
                // compression below plus the master limiter
                // keep it from clipping.
                double makeupTarget = micRms > 50.0
                    ? Math.max(1.0,
                        Math.min(2.5, 2200.0 / micRms))
                    : 1.0;
                micMakeupGain += (makeupTarget - micMakeupGain)
                    * (makeupTarget < micMakeupGain ? 0.5 : 0.15);
                boolean readerGate = s.readerMute && readerSpeaking;
                // Scene switch changes picture/layout only. Host
                // mic stays as set across scenes unless the user
                // enabled per-scene audio behaviour for THIS
                // scene. Hold to talk works in every scene and
                // opens the mic while held even in a mute-host
                // scene. Guests are never auto-muted by a scene.
                LiveStudioStore.Scene audioScene = st != null
                    ? st.sceneById(currentSceneId()) : null;
                String behaviour = audioScene == null ? "keep"
                    : audioScene.audioBehaviour;
                boolean sceneMuteHost =
                    "mute_host_mic".equals(behaviour)
                    || "mute_host_and_duck".equals(behaviour);
                boolean sceneDuck =
                    "duck_media".equals(behaviour)
                    || "mute_host_and_duck".equals(behaviour);
                boolean cueGated = holdCueGated();
                boolean micOpen = (holdTalkActive
                    || (!s.micMuted && !sceneMuteHost))
                    && !readerGate && !cueGated;
                double micGain = micOpen
                    ? s.micVolume / 100.0 : 0.0;
                // --- per-target ducking ---
                // Default Music/Video/Background duck under host
                // and guest speech. Hold to talk ducks
                // immediately (50 ms) to the hold level and
                // restores the exact previous gain afterwards
                // with the target fade-up time.
                long nowMs = System.currentTimeMillis();
                boolean hostSpeaking = micOpen
                    && nowMs < voiceUntilMs;
                boolean guestSpeaking = nowMs < guestVoiceUntilMs;
                LiveStudioStore.Duck[] ducks = {
                    s.musicDuck, s.videoDuck, s.backgroundDuck};
                double duckBlockMs = MIX_FRAMES * 1000.0
                    / SAMPLE_RATE;
                for (int t = 0; t < 3; t++) {
                    LiveStudioStore.Duck d = ducks[t];
                    double target = 1.0;
                    boolean holdDuck = (holdTalkActive
                            || (cueGated && holdCueDuck))
                        && d.on && d.triggerHold;
                    if (holdDuck) {
                        target = Math.min(d.levelPct,
                            s.holdDuckPct) / 100.0;
                    } else if (sceneDuck && d.on) {
                        target = d.levelPct / 100.0;
                    } else if (d.on && ((d.triggerHost
                            && hostSpeaking)
                            || (d.triggerGuest
                                && guestSpeaking))) {
                        target = d.levelPct / 100.0;
                    }
                    double fadeMs = target < duckGain[t]
                        ? (holdDuck ? 50 : d.fadeDownMs)
                        : d.fadeUpMs;
                    double alpha = fadeMs <= 0 ? 1.0
                        : 1.0 - Math.exp(-duckBlockMs / fadeMs);
                    duckGain[t] += (target - duckGain[t]) * alpha;
                    if (Math.abs(target - duckGain[t]) < 0.001) {
                        duckGain[t] = target;
                    }
                }
                // --- mix ---
                for (int i = 0; i < mix.length; i++) {
                    mix[i] = 0f;
                    monitorMix[i] = 0f;
                }
                for (int i = 0; i < micRead; i++) {
                    double v = micBuf[i] * micGain
                        * micMakeupGain;
                    // Soft compression knee: peaks above
                    // about -9 dBFS are eased, never clipped.
                    if (v > 12000.0) {
                        v = 12000.0 + (v - 12000.0) * 0.35;
                    } else if (v < -12000.0) {
                        v = -12000.0 + (v + 12000.0) * 0.35;
                    }
                    mix[i * 2] += (float) v;
                    mix[i * 2 + 1] += (float) v;
                }
                LiveStudioStore.Scene scene = st != null
                    ? st.sceneById(currentSceneId()) : null;
                if (scene != null) {
                    for (LiveStudioStore.Source src
                            : scene.sources) {
                        // Audio is invisible and still plays;
                        // only picture sources need visible
                        // for their sound.
                        if ((!src.visible
                                && !LiveStudioStore.SRC_AUDIO
                                    .equals(src.type))
                                || src.muted
                                || !src.playing
                                || !LiveStudioStore
                                    .sourceHasSound(src.type)) {
                            continue;
                        }
                        PcmRing ring = mediaPcm.get(src.id);
                        if (ring == null) continue;
                        int n = ring.read(mediaBuf, 0,
                            MIX_FRAMES * 2);
                        // Global Video/Music mixer channels,
                        // same in every scene; source volume is
                        // a per-source trim on top.
                        double channel = 1.0;
                        int duckTarget = 0;
                        if (src.backgroundAudio) {
                            duckTarget = 2;
                            channel = s.musicMuted ? 0.0
                                : s.musicVolume / 100.0;
                        } else if (LiveStudioStore.SRC_VIDEO
                                .equals(src.type)) {
                            duckTarget = 1;
                            channel = s.videoMuted ? 0.0
                                : s.videoVolume / 100.0;
                        } else if (LiveStudioStore.SRC_AUDIO
                                .equals(src.type)) {
                            duckTarget = 0;
                            channel = s.musicMuted ? 0.0
                                : s.musicVolume / 100.0;
                        }
                        double g = src.volume / 100.0 * channel
                            * duckGain[duckTarget];
                        for (int i = 0; i < n; i++) {
                            float v = (float) (mediaBuf[i] * g);
                            mix[i] += v;
                            if (src.backgroundAudio
                                    || LiveStudioStore.SRC_AUDIO
                                        .equals(src.type)) {
                                monitorMix[i] += v;
                            }
                        }
                    }
                }
                // --- internal (other-app) audio ---
                // Independent of the mic: mic muted + internal
                // on = viewers hear internal audio only. Hold
                // to talk ducks it like background music.
                if (s.internalAudioOn && !s.internalMuted
                        && internalRunning && !cueGated) {
                    int n = internalPcm.read(internalBuf, 0,
                        MIX_FRAMES * 2);
                    double g = s.internalVolume / 100.0
                        * duckGain[2];
                    for (int i = 0; i < n; i++) {
                        mix[i] += (float) (internalBuf[i] * g);
                    }
                }
                if (s.bgMusicMonitorOn && bgMonitorRunning) {
                    short[] mon = new short[MIX_FRAMES * 2];
                    double masterMon = s.masterVolume / 100.0;
                    for (int i = 0; i < mon.length; i++) {
                        double v = monitorMix[i] * masterMon;
                        if (v > 32767) v = 32767;
                        if (v < -32768) v = -32768;
                        mon[i] = (short) v;
                    }
                    if (!bgMonitorBlocks.offer(mon)) {
                        bgMonitorBlocks.poll();
                        bgMonitorBlocks.offer(mon);
                    }
                }
                // --- admitted guests (Live Studio guests) ---
                try {
                    LiveStudioGuests guestEngine =
                        LiveStudioGuests.get();
                    if (guestEngine.isSessionOpen()
                            && guestEngine.isHostMode()) {
                        short[] guestMix =
                            new short[MIX_FRAMES * 2];
                        boolean guestVoice = false;
                        for (LiveStudioGuests.Guest g
                                : guestEngine.guestList()) {
                            if (!"admitted".equals(g.state)
                                    || g.mutedByHost) continue;
                            int n = g.pcm.read(mediaBuf, 0,
                                MIX_FRAMES * 2);
                            double gGain = g.volume / 100.0;
                            for (int i = 0; i < n; i++) {
                                float v = (float) (mediaBuf[i]
                                    * gGain);
                                mix[i] += v;
                                guestMix[i] += (short) Math.max(
                                    -32768, Math.min(32767,
                                        guestMix[i] + v));
                            }
                            if (g.peakPct > 8) guestVoice = true;
                        }
                        if (guestVoice) {
                            guestVoiceUntilMs = Math.max(
                                guestVoiceUntilMs,
                                System.currentTimeMillis() + 700);
                        }
                        if (!monitorBlocks.offer(guestMix)) {
                            monitorBlocks.poll();
                            monitorBlocks.offer(guestMix);
                        }
                    }
                } catch (Throwable ignored) {}
                double master = s.masterVolume / 100.0;
                short[] outPcm = new short[MIX_FRAMES * 2];
                double peak = 0;
                for (int i = 0; i < mix.length; i++) {
                    double v = mix[i] * master;
                    // Soft limiter: never hard-clip the stream.
                    if (v > 28000) {
                        v = 28000 + (v - 28000) * 0.2;
                    } else if (v < -28000) {
                        v = -28000 + (v + 28000) * 0.2;
                    }
                    if (v > 32767) v = 32767;
                    if (v < -32768) v = -32768;
                    outPcm[i] = (short) v;
                    peak = Math.max(peak, Math.abs(v));
                }
                masterPeakPct = (int) Math.min(100,
                    peak / 32768.0 * 100);
                // --- feed AAC encoder, paced by sample count ---
                if (audioCodec != null) {
                    int idx = audioCodec.dequeueInputBuffer(50000);
                    if (idx >= 0) {
                        ByteBuffer buf =
                            audioCodec.getInputBuffer(idx);
                        buf.clear();
                        buf.order(ByteOrder.LITTLE_ENDIAN)
                            .asShortBuffer().put(outPcm);
                        long ptsUs = samplesWritten * 1000000L
                            / SAMPLE_RATE;
                        audioCodec.queueInputBuffer(idx, 0,
                            outPcm.length * 2, ptsUs, 0);
                        samplesWritten += MIX_FRAMES;
                    }
                }
                // Pace to real time when the mic is absent (mic
                // read normally paces us); avoid busy spin.
                long elapsedMs = (System.nanoTime() - blockStart)
                    / 1000000L;
                long blockMs = MIX_FRAMES * 1000L / SAMPLE_RATE;
                if (mic == null && elapsedMs < blockMs) {
                    Thread.sleep(blockMs - elapsedMs);
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "mixer stopped", t);
        } finally {
            try {
                if (micAgc != null) micAgc.release();
            } catch (Throwable ignored) {}
            try {
                if (micNs != null) micNs.release();
            } catch (Throwable ignored) {}
            try {
                if (micAec != null) micAec.release();
            } catch (Throwable ignored) {}
            try {
                if (mic != null) {
                    mic.stop();
                    mic.release();
                }
            } catch (Throwable ignored) {}
            micPeakPct = 0;
            masterPeakPct = 0;
        }
    }

    // ============================================================
    // Battery / thermal saver while live or recording.
    // Step 1: preview rate down. Step 2: fade effects off.
    // Step 3: encoder bitrate down. Member is told each step.
    // Checks every 5 seconds only while encoding; nothing polls
    // when idle or closed.
    // ============================================================
    private volatile int previewFpsLimit = 30;
    private volatile boolean saverEffectsOff;
    private volatile String saverNote = "";
    private volatile int saverLevel;
    private Thread saverThread;
    private volatile boolean saverRunning;

    private void startSaverWatcher() {
        if (saverRunning) return;
        saverRunning = true;
        saverThread = new Thread(new Runnable() {
            public void run() {
                while (saverRunning && encoding) {
                    try { Thread.sleep(5000); }
                    catch (InterruptedException e) { return; }
                    applySaverStep();
                }
            }
        }, "bcw-live-saver");
        saverThread.setDaemon(true);
        saverThread.start();
    }

    private void stopSaverWatcher() {
        saverRunning = false;
        if (saverThread != null) saverThread.interrupt();
        saverLevel = 0;
        previewFpsLimit = 30;
        saverEffectsOff = false;
        saverNote = "";
    }

    private void applySaverStep() {
        LiveStudioStore.State st = state;
        if (st == null || !st.settings.batterySaver) {
            if (saverLevel != 0) {
                saverLevel = 0;
                previewFpsLimit = 30;
                saverEffectsOff = false;
                saverNote = "";
                setEncoderBitrateKbps(st != null
                    ? st.settings.videoBitrateKbps
                    : currentVideoBitrateKbps);
            }
            return;
        }
        int thermal = LiveStudioDevice.thermalStatus(ctx);
        int[] batt = LiveStudioDevice.battery(ctx);
        int level = 0;
        String why = "";
        if (thermal >= 3) {
            level = 3;
            why = "the phone is hot";
        } else if (thermal == 2) {
            level = 2;
            why = "the phone is warm";
        } else if (batt[0] >= 0 && batt[0] < 15 && batt[1] == 0) {
            level = 2;
            why = "battery is low";
        } else if (thermal == 1
                || (batt[0] >= 0 && batt[0] < 30 && batt[1] == 0)) {
            level = 1;
            why = thermal == 1 ? "the phone is slightly warm"
                : "battery is getting low";
        }
        if (level == saverLevel) return;
        saverLevel = level;
        int baseKbps = st.settings.videoBitrateKbps;
        if (level == 0) {
            previewFpsLimit = 30;
            saverEffectsOff = false;
            saverNote = "";
            setEncoderBitrateKbps(baseKbps);
            status("Phone cooled down. Full quality restored.");
        } else if (level == 1) {
            previewFpsLimit = 10;
            saverEffectsOff = false;
            saverNote = "Battery saver: preview slowed because "
                + why + ". Stream quality unchanged.";
            setEncoderBitrateKbps(baseKbps);
            status(saverNote);
        } else if (level == 2) {
            previewFpsLimit = 5;
            saverEffectsOff = true;
            saverNote = "Battery saver: preview slowed and scene "
                + "fade turned off because " + why
                + ". Stream quality unchanged.";
            setEncoderBitrateKbps(baseKbps);
            status(saverNote);
        } else {
            previewFpsLimit = 5;
            saverEffectsOff = true;
            int reduced = Math.max(600, baseKbps * 7 / 10);
            saverNote = "Battery saver: stream bitrate lowered "
                + "to " + reduced + " kilobits because " + why
                + ". Consider stopping to let the phone cool.";
            setEncoderBitrateKbps(reduced);
            status(saverNote);
        }
    }

    // ============================================================
    // OpenGL composition on a dedicated render thread.
    // Canvas FBO at output size; blitted to the encoder surface
    // (full rate) and to the preview surface (rate-limited for
    // battery). Viewers only ever see the composed canvas.
    // ============================================================
    private HandlerThread renderThread;
    private Handler renderHandler;
    private EGLDisplay eglDisplay = EGL14.EGL_NO_DISPLAY;
    private EGLContext eglContext = EGL14.EGL_NO_CONTEXT;
    private EGLConfig eglConfig;
    private EGLSurface encoderEglSurface = EGL14.EGL_NO_SURFACE;
    private EGLSurface previewEglSurface = EGL14.EGL_NO_SURFACE;
    private EGLSurface pbufferSurface = EGL14.EGL_NO_SURFACE;
    private int canvasFbo, canvasTexture;
    private int canvasW, canvasH;
    private int prog2d, progOes, progBlit;
    private int whiteTexture;
    private boolean glReady;
    private long lastPreviewDrawMs;
    private volatile boolean renderLoopRunning;

    private void ensureRenderThread() {
        if (renderThread != null) return;
        renderThread = new HandlerThread("bcw-live-render");
        renderThread.start();
        renderHandler = new Handler(renderThread.getLooper());
        postRender(new Runnable() {
            public void run() { initGl(); }
        });
    }

    private void postRender(Runnable r) {
        ensureRenderThread();
        renderHandler.post(r);
    }

    private void initGl() {
        if (glReady) return;
        try {
            eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
            int[] version = new int[2];
            EGL14.eglInitialize(eglDisplay, version, 0, version, 1);
            int[] configAttribs = {
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                0x3142, 1, // EGL_RECORDABLE_ANDROID
                EGL14.EGL_NONE
            };
            EGLConfig[] configs = new EGLConfig[1];
            int[] num = new int[1];
            EGL14.eglChooseConfig(eglDisplay, configAttribs, 0,
                configs, 0, 1, num, 0);
            eglConfig = configs[0];
            int[] contextAttribs = {
                EGL14.EGL_CONTEXT_CLIENT_VERSION, 2,
                EGL14.EGL_NONE
            };
            eglContext = EGL14.eglCreateContext(eglDisplay,
                eglConfig, EGL14.EGL_NO_CONTEXT, contextAttribs, 0);
            int[] pbufferAttribs = {
                EGL14.EGL_WIDTH, 16, EGL14.EGL_HEIGHT, 16,
                EGL14.EGL_NONE
            };
            pbufferSurface = EGL14.eglCreatePbufferSurface(
                eglDisplay, eglConfig, pbufferAttribs, 0);
            makeCurrent(pbufferSurface);
            prog2d = buildProgram(VERTEX_SHADER, FRAGMENT_2D);
            progOes = buildProgram(VERTEX_SHADER, FRAGMENT_OES);
            progBlit = buildProgram(BLIT_VERTEX, FRAGMENT_2D);
            whiteTexture = createTexture2d();
            Bitmap white = Bitmap.createBitmap(1, 1,
                Bitmap.Config.ARGB_8888);
            white.setPixel(0, 0, 0xFFFFFFFF);
            uploadBitmap(whiteTexture, white);
            white.recycle();
            glReady = true;
        } catch (Throwable t) {
            error("Graphics could not start: " + t.getMessage());
        }
    }

    private void makeCurrent(EGLSurface surface) {
        EGL14.eglMakeCurrent(eglDisplay, surface, surface,
            eglContext);
    }

    private void rebuildEncoderEglSurface() {
        initGl();
        destroyEncoderEglSurface();
        if (encoderSurface != null && glReady) {
            int[] attribs = {EGL14.EGL_NONE};
            encoderEglSurface = EGL14.eglCreateWindowSurface(
                eglDisplay, eglConfig, encoderSurface, attribs, 0);
        }
        startRenderLoopIfNeeded();
    }

    private void destroyEncoderEglSurface() {
        if (encoderEglSurface != EGL14.EGL_NO_SURFACE) {
            EGL14.eglDestroySurface(eglDisplay, encoderEglSurface);
            encoderEglSurface = EGL14.EGL_NO_SURFACE;
        }
    }

    private void rebuildPreviewEglSurface() {
        initGl();
        if (previewEglSurface != EGL14.EGL_NO_SURFACE) {
            EGL14.eglDestroySurface(eglDisplay, previewEglSurface);
            previewEglSurface = EGL14.EGL_NO_SURFACE;
        }
        if (previewSurface != null && previewSurface.isValid()
                && glReady) {
            int[] attribs = {EGL14.EGL_NONE};
            previewEglSurface = EGL14.eglCreateWindowSurface(
                eglDisplay, eglConfig, previewSurface, attribs, 0);
        }
        startRenderLoopIfNeeded();
    }

    private boolean shouldRender() {
        return encoding || previewWanted;
    }

    private void startRenderLoopIfNeeded() {
        if (renderLoopRunning || !shouldRender()) return;
        renderLoopRunning = true;
        renderHandler.post(new Runnable() {
            public void run() { renderFrame(); }
        });
    }

    private void renderFrame() {
        if (!shouldRender()) {
            renderLoopRunning = false;
            releaseAllSources();
            return;
        }
        long frameStart = System.nanoTime();
        try {
            drawCanvas();
        } catch (Throwable t) {
            Log.w(TAG, "render frame failed", t);
        }
        LiveStudioStore.State st = state;
        int fps = st != null ? Math.max(1, st.settings.fps) : 30;
        long frameMs = 1000L / fps;
        long elapsed = (System.nanoTime() - frameStart) / 1000000L;
        long delay = Math.max(1, frameMs - elapsed);
        renderHandler.postDelayed(new Runnable() {
            public void run() { renderFrame(); }
        }, delay);
    }

    private void ensureCanvas(int w, int h) {
        if (canvasFbo != 0 && canvasW == w && canvasH == h) return;
        if (canvasTexture != 0) {
            GLES20.glDeleteTextures(1, new int[]{canvasTexture}, 0);
        }
        if (canvasFbo != 0) {
            GLES20.glDeleteFramebuffers(1,
                new int[]{canvasFbo}, 0);
        }
        canvasW = w;
        canvasH = h;
        canvasTexture = createTexture2d();
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, canvasTexture);
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0,
            GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA,
            GLES20.GL_UNSIGNED_BYTE, null);
        int[] fbo = new int[1];
        GLES20.glGenFramebuffers(1, fbo, 0);
        canvasFbo = fbo[0];
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, canvasFbo);
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER,
            GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D,
            canvasTexture, 0);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
    }

    private void drawCanvas() {
        LiveStudioStore.State st = state;
        if (!glReady || st == null) return;
        LiveStudioStore.Settings s = st.settings;
        makeCurrent(pbufferSurface);
        ensureCanvas(s.width, s.height);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, canvasFbo);
        GLES20.glViewport(0, 0, canvasW, canvasH);
        GLES20.glClearColor(0f, 0f, 0f, 1f);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
        GLES20.glEnable(GLES20.GL_BLEND);
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA,
            GLES20.GL_ONE_MINUS_SRC_ALPHA);

        LiveStudioStore.Scene scene =
            st.sceneById(currentSceneId());
        long now = System.currentTimeMillis();
        float fade = 1f;
        if (transitionMs > 0
                && now - transitionStartMs < transitionMs) {
            fade = (now - transitionStartMs)
                / (float) transitionMs;
            LiveStudioStore.Scene prev =
                st.sceneById(previousSceneId);
            if (prev != null && prev != scene) {
                drawScene(prev, 1f);
            }
        }
        if (phoneScreenShown) {
            // Full-frame phone screen instead of the scene
            // picture; scene audio/mixer keep running.
            LiveStudioStore.Source screenSrc =
                new LiveStudioStore.Source();
            screenSrc.id = "__phone_screen__";
            screenSrc.type = LiveStudioStore.SRC_SCREEN;
            screenSrc.name = "Phone screen";
            screenSrc.visible = true;
            screenSrc.x = 0; screenSrc.y = 0;
            screenSrc.w = 100; screenSrc.h = 100;
            screenSrc.opacity = 100;
            RuntimeSource rt = runtimeFor(screenSrc);
            if (rt != null) {
                rt.updateTexture(screenSrc, canvasW, canvasH);
                if (rt.textureId != 0) {
                    drawSourceQuad(screenSrc, rt, 1f);
                }
            }
        } else if (scene != null) {
            drawScene(scene, fade);
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);

        long ptsNs = System.nanoTime() - streamBaseNano;
        if (encoding && encoderEglSurface
                != EGL14.EGL_NO_SURFACE) {
            makeCurrent(encoderEglSurface);
            GLES20.glViewport(0, 0, canvasW, canvasH);
            blitCanvas(1f);
            EGLExt.eglPresentationTimeANDROID(eglDisplay,
                encoderEglSurface, ptsNs);
            EGL14.eglSwapBuffers(eglDisplay, encoderEglSurface);
        }
        if (previewWanted && previewEglSurface
                != EGL14.EGL_NO_SURFACE) {
            long interval = 1000L
                / Math.max(1, previewFpsLimit);
            if (now - lastPreviewDrawMs >= interval) {
                lastPreviewDrawMs = now;
                makeCurrent(previewEglSurface);
                GLES20.glViewport(0, 0,
                    Math.max(1, previewWidth),
                    Math.max(1, previewHeight));
                blitCanvas(1f);
                EGL14.eglSwapBuffers(eglDisplay,
                    previewEglSurface);
            }
        }
        makeCurrent(pbufferSurface);
    }

    private void blitCanvas(float alpha) {
        GLES20.glDisable(GLES20.GL_BLEND);
        GLES20.glUseProgram(progBlit);
        int posLoc = GLES20.glGetAttribLocation(progBlit,
            "aPosition");
        int texLoc = GLES20.glGetAttribLocation(progBlit,
            "aTexCoord");
        int alphaLoc = GLES20.glGetUniformLocation(progBlit,
            "uAlpha");
        int colorLoc = GLES20.glGetUniformLocation(progBlit,
            "uColor");
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, canvasTexture);
        GLES20.glUniform1i(GLES20.glGetUniformLocation(progBlit,
            "uTexture"), 0);
        GLES20.glUniform1f(alphaLoc, alpha);
        GLES20.glUniform4f(colorLoc, 1f, 1f, 1f, 1f);
        FloatBuffer verts = floatBuffer(new float[]{
            -1f, -1f, 0f, 0f,
             1f, -1f, 1f, 0f,
            -1f,  1f, 0f, 1f,
             1f,  1f, 1f, 1f});
        GLES20.glEnableVertexAttribArray(posLoc);
        GLES20.glEnableVertexAttribArray(texLoc);
        verts.position(0);
        GLES20.glVertexAttribPointer(posLoc, 2, GLES20.GL_FLOAT,
            false, 16, verts);
        verts.position(2);
        GLES20.glVertexAttribPointer(texLoc, 2, GLES20.GL_FLOAT,
            false, 16, verts);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        GLES20.glDisableVertexAttribArray(posLoc);
        GLES20.glDisableVertexAttribArray(texLoc);
        GLES20.glEnable(GLES20.GL_BLEND);
    }

    private void drawScene(LiveStudioStore.Scene scene,
                           float sceneAlpha) {
        for (LiveStudioStore.Source src : scene.sources) {
            if (!src.visible
                    || !LiveStudioStore.sourceHasPicture(src.type)) {
                continue;
            }
            RuntimeSource rt = runtimeFor(src);
            if (rt == null) continue;
            rt.updateTexture(src, canvasW, canvasH);
            if (rt.textureId == 0) continue;
            drawSourceQuad(src, rt,
                sceneAlpha * src.opacity / 100f);
        }
    }

    private void drawSourceQuad(LiveStudioStore.Source src,
            RuntimeSource rt, float alpha) {
        boolean oes = rt.isOes;
        int prog = oes ? progOes : prog2d;
        GLES20.glUseProgram(prog);
        int posLoc = GLES20.glGetAttribLocation(prog, "aPosition");
        int texLoc = GLES20.glGetAttribLocation(prog, "aTexCoord");
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(oes
            ? GLES11Ext.GL_TEXTURE_EXTERNAL_OES
            : GLES20.GL_TEXTURE_2D, rt.textureId);
        GLES20.glUniform1i(GLES20.glGetUniformLocation(prog,
            "uTexture"), 0);
        GLES20.glUniform1f(GLES20.glGetUniformLocation(prog,
            "uAlpha"), alpha);
        int color = LiveStudioStore.SRC_COLOR.equals(src.type)
            ? src.backColor : 0xFFFFFFFF;
        GLES20.glUniform4f(GLES20.glGetUniformLocation(prog,
            "uColor"),
            ((color >> 16) & 0xFF) / 255f,
            ((color >> 8) & 0xFF) / 255f,
            (color & 0xFF) / 255f,
            ((color >> 24) & 0xFF) / 255f);
        float[] texMatrix = new float[16];
        Matrix.setIdentityM(texMatrix, 0);
        if (oes && rt.surfaceTexture != null) {
            rt.surfaceTexture.getTransformMatrix(texMatrix);
        }
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(
            prog, "uTexMatrix"), 1, false, texMatrix, 0);

        // Quad corners in NDC from percent geometry.
        float left = src.x / 100f * 2f - 1f;
        float right = (src.x + src.w) / 100f * 2f - 1f;
        float top = 1f - src.y / 100f * 2f;
        float bottom = 1f - (src.y + src.h) / 100f * 2f;
        float cx = (left + right) / 2f;
        float cy = (top + bottom) / 2f;
        float[][] corners = {
            {left, bottom}, {right, bottom},
            {left, top}, {right, top}};
        double rad = Math.toRadians(src.rotation);
        float cos = (float) Math.cos(rad);
        float sin = (float) Math.sin(rad);
        float u0 = src.cropLeft / 100f;
        float u1 = 1f - src.cropRight / 100f;
        float v0 = src.cropTop / 100f;
        float v1 = 1f - src.cropBottom / 100f;
        if (src.flipHorizontal) {
            float tmp = u0; u0 = u1; u1 = tmp;
        }
        // Texture v: bitmaps are uploaded top-row-first, so the
        // top of the quad samples v0 (crop from top).
        float[][] uvs = {{u0, v1}, {u1, v1}, {u0, v0}, {u1, v0}};
        float[] verts = new float[16];
        for (int i = 0; i < 4; i++) {
            float dx = corners[i][0] - cx;
            float dy = corners[i][1] - cy;
            verts[i * 4] = cx + dx * cos - dy * sin;
            verts[i * 4 + 1] = cy + dx * sin + dy * cos;
            verts[i * 4 + 2] = uvs[i][0];
            verts[i * 4 + 3] = uvs[i][1];
        }
        FloatBuffer buf = floatBuffer(verts);
        GLES20.glEnableVertexAttribArray(posLoc);
        GLES20.glEnableVertexAttribArray(texLoc);
        buf.position(0);
        GLES20.glVertexAttribPointer(posLoc, 2, GLES20.GL_FLOAT,
            false, 16, buf);
        buf.position(2);
        GLES20.glVertexAttribPointer(texLoc, 2, GLES20.GL_FLOAT,
            false, 16, buf);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        GLES20.glDisableVertexAttribArray(posLoc);
        GLES20.glDisableVertexAttribArray(texLoc);
    }

    private static FloatBuffer floatBuffer(float[] data) {
        ByteBuffer bb = ByteBuffer.allocateDirect(data.length * 4);
        bb.order(ByteOrder.nativeOrder());
        FloatBuffer fb = bb.asFloatBuffer();
        fb.put(data);
        fb.position(0);
        return fb;
    }

    private int createTexture2d() {
        int[] tex = new int[1];
        GLES20.glGenTextures(1, tex, 0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex[0]);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,
            GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,
            GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,
            GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,
            GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        return tex[0];
    }

    private int createOesTexture() {
        int[] tex = new int[1];
        GLES20.glGenTextures(1, tex, 0);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            tex[0]);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        return tex[0];
    }

    private void uploadBitmap(int textureId, Bitmap bitmap) {
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId);
        android.opengl.GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0,
            bitmap, 0);
    }

    private int buildProgram(String vertex, String fragment) {
        int vs = compileShader(GLES20.GL_VERTEX_SHADER, vertex);
        int fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fragment);
        int prog = GLES20.glCreateProgram();
        GLES20.glAttachShader(prog, vs);
        GLES20.glAttachShader(prog, fs);
        GLES20.glLinkProgram(prog);
        return prog;
    }

    private int compileShader(int type, String source) {
        int shader = GLES20.glCreateShader(type);
        GLES20.glShaderSource(shader, source);
        GLES20.glCompileShader(shader);
        int[] status = new int[1];
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS,
            status, 0);
        if (status[0] == 0) {
            Log.w(TAG, "shader compile: "
                + GLES20.glGetShaderInfoLog(shader));
        }
        return shader;
    }

    private static final String VERTEX_SHADER =
        "attribute vec4 aPosition;\n"
        + "attribute vec2 aTexCoord;\n"
        + "uniform mat4 uTexMatrix;\n"
        + "varying vec2 vTexCoord;\n"
        + "void main() {\n"
        + "  gl_Position = aPosition;\n"
        + "  vTexCoord = (uTexMatrix * vec4(aTexCoord, 0.0, 1.0)).xy;\n"
        + "}\n";

    private static final String BLIT_VERTEX =
        "attribute vec4 aPosition;\n"
        + "attribute vec2 aTexCoord;\n"
        + "varying vec2 vTexCoord;\n"
        + "void main() {\n"
        + "  gl_Position = aPosition;\n"
        + "  vTexCoord = aTexCoord;\n"
        + "}\n";

    private static final String FRAGMENT_2D =
        "precision mediump float;\n"
        + "varying vec2 vTexCoord;\n"
        + "uniform sampler2D uTexture;\n"
        + "uniform float uAlpha;\n"
        + "uniform vec4 uColor;\n"
        + "void main() {\n"
        + "  vec4 c = texture2D(uTexture, vTexCoord) * uColor;\n"
        + "  gl_FragColor = vec4(c.rgb, c.a * uAlpha);\n"
        + "}\n";

    private static final String FRAGMENT_OES =
        "#extension GL_OES_EGL_image_external : require\n"
        + "precision mediump float;\n"
        + "varying vec2 vTexCoord;\n"
        + "uniform samplerExternalOES uTexture;\n"
        + "uniform float uAlpha;\n"
        + "uniform vec4 uColor;\n"
        + "void main() {\n"
        + "  vec4 c = texture2D(uTexture, vTexCoord) * uColor;\n"
        + "  gl_FragColor = vec4(c.rgb, c.a * uAlpha);\n"
        + "}\n";

    // ------------------------------------------------ sources
    private final Map<String, RuntimeSource> runtimeSources =
        new HashMap<String, RuntimeSource>();

    private final class RuntimeSource {
        final String sourceId;
        final String type;
        int textureId;
        boolean isOes;
        SurfaceTexture surfaceTexture;
        MediaPlayer player;
        boolean playerStarted;
        String loadedUri = "";
        long lastTextRenderMs;
        String lastTextKey = "";
        int bitmapW, bitmapH;
        long lastGuestFrameMs;

        RuntimeSource(LiveStudioStore.Source src) {
            sourceId = src.id;
            type = src.type;
        }

        void updateTexture(LiveStudioStore.Source src,
                           int canvasW, int canvasH) {
            try {
                if (LiveStudioStore.SRC_CAMERA_FRONT.equals(type)
                        || LiveStudioStore.SRC_CAMERA_BACK
                            .equals(type)) {
                    ensureOes();
                    startCameraIfNeeded(type, surfaceTexture);
                    surfaceTexture.updateTexImage();
                } else if (LiveStudioStore.SRC_SCREEN
                        .equals(type)) {
                    ensureOes();
                    startScreenIfNeeded(surfaceTexture);
                    surfaceTexture.updateTexImage();
                } else if (LiveStudioStore.SRC_VIDEO
                        .equals(type)) {
                    ensureOes();
                    ensurePlayer(src);
                    surfaceTexture.updateTexImage();
                    checkVideoTrim(src);
                } else if (LiveStudioStore.SRC_GUEST
                        .equals(type)) {
                    ensure2d();
                    LiveStudioGuests.Guest g = LiveStudioGuests
                        .get().guestById(src.guestId);
                    if (g != null && g.latestFrame != null
                            && g.latestFrameMs
                                != lastGuestFrameMs) {
                        lastGuestFrameMs = g.latestFrameMs;
                        Bitmap frame = g.latestFrame;
                        if (!frame.isRecycled()) {
                            uploadBitmap(textureId, frame);
                        }
                    }
                } else if (LiveStudioStore.SRC_IMAGE
                        .equals(type)) {
                    ensure2d();
                    if (!src.uri.equals(loadedUri)
                            && !src.uri.isEmpty()) {
                        loadedUri = src.uri;
                        Bitmap bmp = decodeSampled(src.uri, 1024);
                        if (bmp != null) {
                            uploadBitmap(textureId, bmp);
                            bmp.recycle();
                        }
                    }
                } else if (LiveStudioStore.SRC_COLOR
                        .equals(type)) {
                    textureId = whiteTexture;
                    isOes = false;
                } else {
                    // text, ticker, clock, countdown
                    ensure2d();
                    long now = System.currentTimeMillis();
                    long interval = LiveStudioStore.SRC_TICKER
                            .equals(type) ? 50 : 250;
                    String key = src.text + "|" + src.fontSizePct
                        + "|" + src.textColor + "|" + src.backColor
                        + "|" + src.w + "x" + src.h;
                    if (now - lastTextRenderMs >= interval
                            || !key.equals(lastTextKey)) {
                        lastTextRenderMs = now;
                        lastTextKey = key;
                        Bitmap bmp = renderTextBitmap(src,
                            canvasW, canvasH);
                        if (bmp != null) {
                            uploadBitmap(textureId, bmp);
                            bmp.recycle();
                        }
                    }
                }
            } catch (Throwable t) {
                Log.w(TAG, "source update failed " + type, t);
            }
        }

        void ensureOes() {
            if (textureId == 0 || !isOes) {
                textureId = createOesTexture();
                isOes = true;
                surfaceTexture = new SurfaceTexture(textureId);
            }
        }

        void ensure2d() {
            if (textureId == 0 || isOes
                    || textureId == whiteTexture) {
                textureId = createTexture2d();
                isOes = false;
            }
        }

        void ensurePlayer(LiveStudioStore.Source src) {
            if (player != null && src.uri.equals(loadedUri)) {
                if (src.playing && !player.isPlaying()) {
                    player.start();
                } else if (!src.playing && player.isPlaying()) {
                    player.pause();
                }
                player.setLooping(src.loop && src.trimEndSec == 0);
                return;
            }
            releasePlayer();
            loadedUri = src.uri;
            if (src.uri.isEmpty()) return;
            try {
                surfaceTexture.setDefaultBufferSize(1280, 720);
                player = new MediaPlayer();
                player.setDataSource(ctx, Uri.parse(src.uri));
                player.setSurface(new Surface(surfaceTexture));
                player.setVolume(0f, 0f); // sound via mixer
                player.setLooping(src.loop && src.trimEndSec == 0);
                player.setOnPreparedListener(
                    new MediaPlayer.OnPreparedListener() {
                        public void onPrepared(MediaPlayer mp) {
                            if (src.trimStartSec > 0) {
                                mp.seekTo(src.trimStartSec * 1000);
                            }
                            if (src.playing) mp.start();
                        }
                    });
                player.setOnCompletionListener(
                    new MediaPlayer.OnCompletionListener() {
                        public void onCompletion(MediaPlayer mp) {
                            if (src.loop) {
                                mp.seekTo(src.trimStartSec * 1000);
                                mp.start();
                            }
                        }
                    });
                player.prepareAsync();
                playerStarted = true;
            } catch (Throwable t) {
                error("Video could not open: " + src.name);
                releasePlayer();
            }
        }

        void checkVideoTrim(LiveStudioStore.Source src) {
            try {
                if (player != null && src.trimEndSec > 0
                        && player.isPlaying()
                        && player.getCurrentPosition()
                            >= src.trimEndSec * 1000) {
                    if (src.loop) {
                        player.seekTo(src.trimStartSec * 1000);
                    } else {
                        player.pause();
                    }
                }
            } catch (Throwable ignored) {}
        }

        void releasePlayer() {
            try {
                if (player != null) {
                    player.stop();
                    player.release();
                }
            } catch (Throwable ignored) {}
            player = null;
            playerStarted = false;
        }

        void release() {
            releasePlayer();
            if (surfaceTexture != null) {
                surfaceTexture.release();
                surfaceTexture = null;
            }
            if (textureId != 0 && textureId != whiteTexture) {
                GLES20.glDeleteTextures(1,
                    new int[]{textureId}, 0);
            }
            textureId = 0;
        }
    }

    private RuntimeSource runtimeFor(LiveStudioStore.Source src) {
        RuntimeSource rt = runtimeSources.get(src.id);
        if (rt == null || !rt.type.equals(src.type)) {
            if (rt != null) rt.release();
            rt = new RuntimeSource(src);
            runtimeSources.put(src.id, rt);
        }
        return rt;
    }

    /** Start/stop heavy sources so only the active scene runs,
     *  and nothing runs when preview is off and not live. */
    private void refreshRunningSources() {
        if (!shouldRender()) {
            releaseAllSources();
            return;
        }
        startRenderLoopIfNeeded();
        LiveStudioStore.State st = state;
        if (st == null) return;
        LiveStudioStore.Scene scene =
            st.sceneById(currentSceneId());
        java.util.Set<String> wanted =
            new java.util.HashSet<String>();
        if (phoneScreenShown) wanted.add("__phone_screen__");
        if (scene != null) {
            for (LiveStudioStore.Source src : scene.sources) {
                boolean audioOnly = LiveStudioStore.SRC_AUDIO
                    .equals(src.type);
                if (!src.visible && !audioOnly) continue;
                wanted.add(src.id);
                if (LiveStudioStore.sourceHasSound(src.type)
                        && src.playing && encoding) {
                    startMediaDecoder(src);
                }
            }
        }
        // Stop media decoders not in the active scene.
        for (String id : new ArrayList<String>(
                mediaDecoders.keySet())) {
            if (!wanted.contains(id)) stopMediaDecoder(id);
        }
        // Release picture sources no longer wanted (camera and
        // screen are released by their own checks below).
        for (String id : new ArrayList<String>(
                runtimeSources.keySet())) {
            if (!wanted.contains(id)) {
                RuntimeSource rt = runtimeSources.remove(id);
                if (rt != null) rt.release();
            }
        }
        if (phoneScreenShown) wanted.add("__phone_screen__");
        boolean cameraWanted = false;
        boolean screenWanted = phoneScreenShown;
        if (scene != null) {
            for (LiveStudioStore.Source src : scene.sources) {
                if (!src.visible) continue;
                if (LiveStudioStore.SRC_CAMERA_FRONT.equals(src.type)
                        || LiveStudioStore.SRC_CAMERA_BACK
                            .equals(src.type)) cameraWanted = true;
                if (LiveStudioStore.SRC_SCREEN.equals(src.type)) {
                    screenWanted = true;
                }
            }
        }
        if (!cameraWanted) releaseCamera();
        if (!screenWanted) releaseScreenSource();
    }

    private void releaseAllSources() {
        for (RuntimeSource rt : runtimeSources.values()) {
            rt.release();
        }
        runtimeSources.clear();
        for (String id : new ArrayList<String>(
                mediaDecoders.keySet())) {
            stopMediaDecoder(id);
        }
        releaseCamera();
        releaseScreenSource();
    }

    /** Called by the UI after editing sources/scenes so heavy
     *  sources follow the new arrangement immediately. */
    public void sourcesChanged() {
        ensureRenderThread();
        postRender(new Runnable() {
            public void run() { refreshRunningSources(); }
        });
    }

    private Bitmap decodeSampled(String uri, int maxSide) {
        try {
            BitmapFactory.Options bounds =
                new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            java.io.InputStream in = ctx.getContentResolver()
                .openInputStream(Uri.parse(uri));
            BitmapFactory.decodeStream(in, null, bounds);
            if (in != null) in.close();
            int sample = 1;
            while (bounds.outWidth / sample > maxSide
                    || bounds.outHeight / sample > maxSide) {
                sample *= 2;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            in = ctx.getContentResolver()
                .openInputStream(Uri.parse(uri));
            Bitmap bmp = BitmapFactory.decodeStream(in, null, opts);
            if (in != null) in.close();
            return bmp;
        } catch (Throwable t) {
            error("Picture could not open.");
            return null;
        }
    }

    // ------------------------------------------- text bitmaps
    private Bitmap renderTextBitmap(LiveStudioStore.Source src,
                                    int canvasW, int canvasH) {
        int w = Math.max(64, canvasW * src.w / 100);
        int h = Math.max(32, canvasH * src.h / 100);
        Bitmap bmp = Bitmap.createBitmap(w, h,
            Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);
        Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        bg.setColor(src.backColor);
        canvas.drawRoundRect(new RectF(0, 0, w, h), 12, 12, bg);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(src.textColor);
        float fontPx = Math.max(14f,
            canvasH * src.fontSizePct / 100f);
        paint.setTextSize(fontPx);
        paint.setFakeBoldText(true);
        String text = src.text == null ? "" : src.text;
        if (LiveStudioStore.SRC_CLOCK.equals(src.type)) {
            text = new SimpleDateFormat("hh:mm:ss a  dd MMM yyyy",
                Locale.US).format(new Date());
        } else if (LiveStudioStore.SRC_COUNTDOWN.equals(src.type)) {
            Long end = countdownEnds.get(src.id);
            long remain = end == null ? src.countdownSec * 1000L
                : Math.max(0, end - System.currentTimeMillis());
            long secs = remain / 1000;
            text = (text.isEmpty() ? "" : text + " ")
                + String.format(Locale.US, "%d:%02d",
                    secs / 60, secs % 60);
        }
        Paint.FontMetrics fm = paint.getFontMetrics();
        float baseline = h / 2f - (fm.ascent + fm.descent) / 2f;
        if (LiveStudioStore.SRC_TICKER.equals(src.type)) {
            float textW = paint.measureText(text);
            float speed = src.tickerSpeed * 30f; // px per second
            float cycle = w + textW;
            float offset = cycle
                - (System.currentTimeMillis() / 1000f * speed)
                    % cycle;
            canvas.drawText(text, offset - textW, baseline, paint);
        } else {
            // Simple word wrap, centred.
            java.util.List<String> lines =
                new java.util.ArrayList<String>();
            StringBuilder line = new StringBuilder();
            for (String word : text.split(" ")) {
                String trial = line.length() == 0 ? word
                    : line + " " + word;
                if (paint.measureText(trial) > w - 24
                        && line.length() > 0) {
                    lines.add(line.toString());
                    line = new StringBuilder(word);
                } else {
                    line = new StringBuilder(trial);
                }
            }
            if (line.length() > 0) lines.add(line.toString());
            float lineH = fontPx * 1.2f;
            float y = h / 2f - lineH * (lines.size() - 1) / 2f
                - (fm.ascent + fm.descent) / 2f;
            paint.setTextAlign(Paint.Align.CENTER);
            for (String l : lines) {
                canvas.drawText(l, w / 2f, y, paint);
                y += lineH;
            }
        }
        return bmp;
    }

    // -------------------------------------------------- camera
    private CameraDevice cameraDevice;
    private CameraCaptureSession cameraSession;
    private String cameraFacingOpen = "";
    private SurfaceTexture cameraTexture;
    private CaptureRequest.Builder cameraRequestBuilder;
    private android.util.Range<Integer> zoomRange;
    private android.graphics.Rect activeArray;

    private void startCameraIfNeeded(String facingType,
                                     SurfaceTexture texture) {
        if (cameraDevice != null
                && facingType.equals(cameraFacingOpen)
                && texture == cameraTexture) {
            return;
        }
        releaseCamera();
        cameraFacingOpen = facingType;
        cameraTexture = texture;
        texture.setDefaultBufferSize(1280, 720);
        try {
            CameraManager cm = (CameraManager)
                ctx.getSystemService(Context.CAMERA_SERVICE);
            String wantedId = null;
            int wantedFacing = LiveStudioStore.SRC_CAMERA_FRONT
                    .equals(facingType)
                ? CameraCharacteristics.LENS_FACING_FRONT
                : CameraCharacteristics.LENS_FACING_BACK;
            for (String id : cm.getCameraIdList()) {
                Integer facing = cm.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.LENS_FACING);
                if (facing != null && facing == wantedFacing) {
                    wantedId = id;
                    CameraCharacteristics chars =
                        cm.getCameraCharacteristics(id);
                    activeArray = chars.get(CameraCharacteristics
                        .SENSOR_INFO_ACTIVE_ARRAY_SIZE);
                    break;
                }
            }
            if (wantedId == null) {
                error("This phone has no "
                    + (wantedFacing
                        == CameraCharacteristics.LENS_FACING_FRONT
                        ? "front" : "back") + " camera.");
                return;
            }
            cm.openCamera(wantedId,
                new CameraDevice.StateCallback() {
                    public void onOpened(CameraDevice camera) {
                        cameraDevice = camera;
                        createCameraSession();
                    }
                    public void onDisconnected(CameraDevice camera) {
                        camera.close();
                        if (cameraDevice == camera) {
                            cameraDevice = null;
                        }
                    }
                    public void onError(CameraDevice camera,
                                        int err) {
                        camera.close();
                        if (cameraDevice == camera) {
                            cameraDevice = null;
                        }
                        error("Camera error. Another app may be "
                            + "using the camera.");
                    }
                }, renderHandler);
        } catch (SecurityException e) {
            error("Camera permission is needed for the camera "
                + "source.");
        } catch (Throwable t) {
            error("Camera could not start: " + t.getMessage());
        }
    }

    private void createCameraSession() {
        try {
            final Surface surface = new Surface(cameraTexture);
            cameraRequestBuilder = cameraDevice.createCaptureRequest(
                CameraDevice.TEMPLATE_PREVIEW);
            cameraRequestBuilder.addTarget(surface);
            cameraDevice.createCaptureSession(
                java.util.Collections.singletonList(surface),
                new CameraCaptureSession.StateCallback() {
                    public void onConfigured(
                            CameraCaptureSession session) {
                        cameraSession = session;
                        applyCameraControls();
                    }
                    public void onConfigureFailed(
                            CameraCaptureSession session) {
                        error("Camera could not be configured.");
                    }
                }, renderHandler);
        } catch (Throwable t) {
            error("Camera session failed: " + t.getMessage());
        }
    }

    private void applyCameraControls() {
        if (cameraSession == null
                || cameraRequestBuilder == null) return;
        try {
            cameraRequestBuilder.set(
                CaptureRequest.CONTROL_AF_MODE,
                CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO);
            cameraRequestBuilder.set(
                CaptureRequest.FLASH_MODE,
                torchOn ? CaptureRequest.FLASH_MODE_TORCH
                        : CaptureRequest.FLASH_MODE_OFF);
            if (activeArray != null && zoomPct > 100) {
                float factor = zoomPct / 100f;
                int cw = (int) (activeArray.width() / factor);
                int ch = (int) (activeArray.height() / factor);
                int left = activeArray.left
                    + (activeArray.width() - cw) / 2;
                int top = activeArray.top
                    + (activeArray.height() - ch) / 2;
                cameraRequestBuilder.set(
                    CaptureRequest.SCALER_CROP_REGION,
                    new android.graphics.Rect(left, top,
                        left + cw, top + ch));
            } else if (activeArray != null) {
                cameraRequestBuilder.set(
                    CaptureRequest.SCALER_CROP_REGION, activeArray);
            }
            cameraSession.setRepeatingRequest(
                cameraRequestBuilder.build(), null, renderHandler);
        } catch (Throwable ignored) {}
    }

    private void releaseCamera() {
        try {
            if (cameraSession != null) cameraSession.close();
        } catch (Throwable ignored) {}
        cameraSession = null;
        try {
            if (cameraDevice != null) cameraDevice.close();
        } catch (Throwable ignored) {}
        cameraDevice = null;
        cameraFacingOpen = "";
        cameraTexture = null;
        cameraRequestBuilder = null;
    }

    // -------------------------------------------- screen source
    private android.hardware.display.VirtualDisplay virtualDisplay;
    private SurfaceTexture screenTexture;

    private void startScreenIfNeeded(SurfaceTexture texture) {
        if (virtualDisplay != null && texture == screenTexture) {
            return;
        }
        releaseScreenSource();
        if (projection == null || !screenConsentReady) {
            // UI asks for consent; until then the source is
            // black and the checklist says why.
            return;
        }
        screenTexture = texture;
        LiveStudioStore.State st = state;
        int w = st != null ? st.settings.width : 1280;
        int h = st != null ? st.settings.height : 720;
        texture.setDefaultBufferSize(w, h);
        try {
            int density = ctx.getResources().getDisplayMetrics()
                .densityDpi;
            virtualDisplay = projection.createVirtualDisplay(
                "BCW Live Studio screen", w, h, density,
                android.hardware.display.DisplayManager
                    .VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                new Surface(texture), null, renderHandler);
        } catch (Throwable t) {
            error("Screen capture could not start: "
                + t.getMessage()
                + ". Android may need the live foreground "
                + "service first; go live or record, then add "
                + "the screen source.");
        }
    }

    private void releaseScreenSource() {
        try {
            if (virtualDisplay != null) virtualDisplay.release();
        } catch (Throwable ignored) {}
        virtualDisplay = null;
        screenTexture = null;
    }

    // ------------------------------------------------ snapshot
    /** Save the current composed picture to Pictures/BCW Live
     *  Studio. Result arrives via the status listener. */
    public void takeSnapshot() {
        ensureRenderThread();
        postRender(new Runnable() {
            public void run() {
                try {
                    drawCanvas();
                    makeCurrent(pbufferSurface);
                    GLES20.glBindFramebuffer(
                        GLES20.GL_FRAMEBUFFER, canvasFbo);
                    ByteBuffer pixels = ByteBuffer.allocateDirect(
                        canvasW * canvasH * 4);
                    pixels.order(ByteOrder.nativeOrder());
                    GLES20.glReadPixels(0, 0, canvasW, canvasH,
                        GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE,
                        pixels);
                    GLES20.glBindFramebuffer(
                        GLES20.GL_FRAMEBUFFER, 0);
                    Bitmap bmp = Bitmap.createBitmap(canvasW,
                        canvasH, Bitmap.Config.ARGB_8888);
                    pixels.position(0);
                    bmp.copyPixelsFromBuffer(pixels);
                    // GL rows are bottom-up; flip vertically.
                    android.graphics.Matrix m =
                        new android.graphics.Matrix();
                    m.preScale(1f, -1f);
                    Bitmap flipped = Bitmap.createBitmap(bmp, 0, 0,
                        canvasW, canvasH, m, false);
                    bmp.recycle();
                    String name = "BCW Live snapshot "
                        + new SimpleDateFormat(
                            "yyyy-MM-dd-HHmmss", Locale.US)
                            .format(new Date()) + ".jpg";
                    if (Build.VERSION.SDK_INT >= 29) {
                        ContentValues values = new ContentValues();
                        values.put(
                            MediaStore.Images.Media.DISPLAY_NAME,
                            name);
                        values.put(MediaStore.Images.Media.MIME_TYPE,
                            "image/jpeg");
                        values.put(
                            MediaStore.Images.Media.RELATIVE_PATH,
                            Environment.DIRECTORY_PICTURES
                                + "/BCW Live Studio");
                        Uri uri = ctx.getContentResolver().insert(
                            MediaStore.Images.Media
                                .EXTERNAL_CONTENT_URI, values);
                        java.io.OutputStream out = ctx
                            .getContentResolver()
                            .openOutputStream(uri);
                        flipped.compress(Bitmap.CompressFormat.JPEG,
                            92, out);
                        out.close();
                    } else {
                        File dir = new File(ctx.getExternalFilesDir(
                            Environment.DIRECTORY_PICTURES),
                            "BCW Live Studio");
                        if (!dir.exists()) dir.mkdirs();
                        java.io.FileOutputStream out =
                            new java.io.FileOutputStream(
                                new File(dir, name));
                        flipped.compress(Bitmap.CompressFormat.JPEG,
                            92, out);
                        out.close();
                    }
                    flipped.recycle();
                    status("Snapshot saved: " + name
                        + " in Pictures, BCW Live Studio.");
                } catch (Throwable t) {
                    error("Snapshot could not be saved: "
                        + t.getMessage());
                }
            }
        });
    }
}
