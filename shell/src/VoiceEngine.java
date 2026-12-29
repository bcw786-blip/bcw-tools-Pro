package __PACKAGE__;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;
import org.webrtc.AudioSource;
import org.webrtc.AudioTrackSink;
import org.webrtc.DataChannel;
import org.webrtc.ExternalAudioProcessingFactory;
import org.webrtc.IceCandidate;
import org.webrtc.MediaConstraints;
import org.webrtc.MediaStream;
import org.webrtc.MediaStreamTrack;
import org.webrtc.PeerConnection;
import org.webrtc.PeerConnectionFactory;
import org.webrtc.RtpParameters;
import org.webrtc.RtpReceiver;
import org.webrtc.RtpSender;
import org.webrtc.RtpTransceiver;
import org.webrtc.SdpObserver;
import org.webrtc.SessionDescription;
import org.webrtc.audio.JavaAudioDeviceModule;

/**
 * WebRTC engine for the one always-on BCW Live Voice Room.
 *
 * Signalling is the backend contract in backend/src/voiceroom.js
 * (the backend proxies the SFU, so no SFU keys ever reach the
 * phone). VoiceRoom first POSTs /api/voice-room/join (presence),
 * then POST /api/voice-room/rtc/session -> {sessionId, iceServers}
 * and hands that response to join() here. Then:
 *   POST /rtc/publish    {sessionId, sessionDescription:{type:
 *        "offer",sdp}, tracks:[{mid,kind:"mic"}]} -> answer in
 *        sessionDescription. Music is mixed into the mic track on
 *        this phone (see below), so only the mic kind is published;
 *        the server still gates music through me.canMusic and the
 *        heartbeat musicPlaying flag.
 *   POST /rtc/subscribe  {sessionId, tracks:[{publisherUserId,
 *        kind:"mic"|"music"}]} -> sessionDescription offer (or
 *        null when no renegotiation is needed) + tracks with mids.
 *   POST /rtc/renegotiate {sessionId, sessionDescription: answer}
 *   POST /rtc/tracks/close {sessionId, tracks:[{mid,kind}]}
 * There is no trickle endpoint, so offers and answers are sent
 * only after ICE gathering finishes (with a short timeout),
 * carrying their candidates inside the SDP.
 *
 * Audio chain: JavaAudioDeviceModule with the phone's hardware
 * echo canceller and noise suppressor, WebRTC's own AEC/NS/AGC
 * from the audio source constraints, Opus at about 32 kbps with
 * DTX and in-band FEC (SDP fmtp + sender maxBitrate). An external
 * audio-processing tap on the capture path does three jobs in the
 * exact 10 ms frames that will be encoded:
 *   1. Voice gating: only speech is sent. Silence is faded to
 *      digital silence so Opus DTX sends almost nothing. Normal
 *      members get a firm gate; event hosts get a gentler gate
 *      (lower threshold, long hangover) so event audio is not cut,
 *      and music bypasses the voice gate entirely.
 *   2. Music mixing for event-granted hosts: a picked audio file
 *      is decoded on the phone and mixed under the voice, with
 *      host volume and ducking under speech (it rises again in
 *      breaks when nobody is speaking).
 *   3. Recording taps (BCW Admin only): capture frames (own mic
 *      and music, as sent) and render frames (everyone else, as
 *      heard) are mixed on the admin's phone into an .m4a file.
 * Nothing is recorded or stored anywhere else.
 */
public final class VoiceEngine {
    public interface Listener {
        void onSpeakingChanged(boolean speaking);
        void onConnection(String message);
        void onMusic(String message);
    }

    private static final VoiceEngine INSTANCE = new VoiceEngine();
    public static VoiceEngine get() { return INSTANCE; }
    private VoiceEngine() {}

    static final int SAMPLE_RATE = 48000;
    static final int FRAME = SAMPLE_RATE / 100; // 10 ms, 480 samples
    private static final int OPUS_BITRATE = 32000;

    private final Handler main = new Handler(Looper.getMainLooper());
    private Context app;
    private Listener listener;

    private static boolean nativeInitialised;
    private PeerConnectionFactory factory;
    private JavaAudioDeviceModule adm;
    private ExternalAudioProcessingFactory externalApm;
    private PeerConnection pc;
    private AudioSource audioSource;
    private org.webrtc.AudioTrack localTrack;
    private RtpSender micSender;
    private RtpTransceiver micTransceiver;
    private final ExecutorService signalQueue =
        Executors.newSingleThreadExecutor();
    private volatile CountDownLatch iceLatch;

    private volatile boolean joined;
    private volatile boolean published;
    private volatile boolean micSeat;
    // Baseline/manual mute: what the Mute/Unmute button shows.
    // In push-to-talk mode the baseline is muted and holding
    // Hold to talk clears this only while held.
    private volatile boolean micMuted;
    // Screen-reader auto-mute (owner option, default Off in UI,
    // saved choice preserved): an independent gate input. It
    // closes only the mic voice while the reader speaks; the
    // connection, seat and music are untouched. Manual mute
    // takes precedence in the sense that reader speech ending
    // never unmutes a manually muted mic, and a manual/PTT
    // unmute never clears this gate mid-utterance.
    private volatile boolean readerMuted;
    // Server-side block (admin mute, mic ban, listen-only, or
    // an event where this member is not a granted host/stage).
    // Nothing local - Mute button or Hold to talk - can open
    // the mic while this is set; VoiceRoom syncs it from state.
    private volatile boolean micBlocked;
    // Push-to-talk (owner final design 2026-12-25): the first
    // hold engages the mode; while held the mic is open, on
    // release the baseline is muted, and each later hold opens
    // it again only while held. Normal Unmute exits the mode.
    private volatile boolean pttMode;
    private volatile boolean pttHeld;
    private volatile boolean eventHost;
    private volatile boolean remoteSpeaking;
    private String sessionId = "";
    private volatile boolean publishedMic;
    private String micMidValue = "";
    // Subscribed remote tracks: "sessionId/userId/kind" -> mid.
    private final java.util.Map<String, String> pulledTracks =
        new java.util.HashMap<String, String>();
    private final java.util.Map<String, Long> subscribeRetryAt =
        new java.util.HashMap<String, Long>();
    private boolean speakerOn = true;
    private AudioManager audioManager;
    private AudioFocusRequest focusRequest;
    private AudioManager.OnAudioFocusChangeListener
        focusListenerRef;
    private int previousAudioMode = AudioManager.MODE_NORMAL;

    // Voice gate state (capture thread writes, UI reads speaking).
    private volatile boolean vadSpeaking;
    private volatile long lastVoiceAt;
    private double noiseFloor = 0.004;
    private float gateGain;
    private float duckGain = 1f;

    public boolean isJoined() { return joined; }
    public boolean hasMicSeat() { return micSeat; }
    public boolean isMicMuted() { return micMuted; }
    public boolean isReaderMuted() { return readerMuted; }
    public boolean isMicBlocked() { return micBlocked; }
    public boolean isPttMode() { return pttMode; }
    public boolean isPttHeld() { return pttHeld; }

    /** True only when mic voice may actually reach the room:
     *  joined, seat/stage held, baseline unmuted (in PTT mode
     *  that means the button is being held right now), reader
     *  gate open, and no admin/event block. */
    public boolean isMicOpen() {
        return joined && micSeat && !micMuted && !readerMuted
            && !micBlocked;
    }

    /**
     * Apply the voice gate to the published track itself, and
     * keep the track enabled while music plays (see below).
     * Local music monitor playback is a separate AudioTrack
     * and is never touched here.
     */
    private void applyVoiceGate() {
        try {
            if (localTrack != null) {
                // Music rides this track (capture tap mixes it
                // after the voice gate), so the track stays
                // enabled while music plays even with the mic
                // muted: gateAndMix zeroes the voice itself
                // whenever the mic is not open, and music is
                // also cut there under an admin/event block or
                // without a seat. This is the fix for music
                // playing only on the host phone and never
                // reaching the room.
                localTrack.setEnabled(isMicOpen()
                    || (joined && micSeat && !micBlocked
                        && isMusicAudible()));
            }
        } catch (Throwable ignored) {}
        if (!isMicOpen()) vadSpeaking = false;
    }

    public void setReaderMuted(boolean muted) {
        readerMuted = muted;
        applyVoiceGate();
    }

    /** Sync the server block (admin mute / event stage rule).
     *  Blocking ends any PTT hold at once and returns the
     *  baseline to muted; unblocking never opens the mic by
     *  itself - the member unmutes or holds again. */
    public void setMicBlocked(boolean blocked) {
        micBlocked = blocked;
        if (blocked) {
            pttHeld = false;
            micMuted = true;
        }
        applyVoiceGate();
    }

    /** Engage push-to-talk and open the mic while held.
     *  Returns false, opening nothing, without a seat/stage
     *  or under an admin/event block. If the mic was already
     *  open it simply stays open for the hold; either way
     *  release leaves the baseline muted. */
    public synchronized boolean beginPttHold() {
        if (!joined || !micSeat || micBlocked) return false;
        pttMode = true;
        pttHeld = true;
        micMuted = false;
        applyVoiceGate();
        return true;
    }

    /** Release: baseline muted again, PTT mode stays engaged
     *  until normal Unmute. Safe to call when not held. */
    public synchronized void endPttHold() {
        if (!pttHeld && !pttMode) return;
        pttHeld = false;
        micMuted = true;
        applyVoiceGate();
    }

    /** Leave push-to-talk (normal Unmute, seat release, leave).
     *  openMic=true is the Unmute path; callers check the
     *  admin/event block first, and the gate still applies. */
    public synchronized void exitPttMode(boolean openMic) {
        pttMode = false;
        pttHeld = false;
        micMuted = !openMic || micBlocked;
        applyVoiceGate();
    }

    public boolean isSpeaking() {
        return isMicOpen() && vadSpeaking;
    }
    /** Heartbeat speaking flag: a held PTT button is the
     *  member speaking on purpose, so it keeps the seat from
     *  idle release even while voice-activity detection is
     *  paused with the capture tap. */
    public boolean heartbeatSpeaking() {
        return isMicOpen() && (vadSpeaking || pttHeld);
    }
    public boolean isSpeakerOn() { return speakerOn; }
    public void setListener(Listener l) { listener = l; }
    public void setEventHost(boolean host) { eventHost = host; }
    public void setRemoteSpeaking(boolean speaking) {
        remoteSpeaking = speaking;
    }

    private void notifyConnection(final String message) {
        main.post(new Runnable() {
            public void run() {
                if (listener != null) listener.onConnection(message);
            }
        });
    }
    private void notifyMusic(final String message) {
        main.post(new Runnable() {
            public void run() {
                if (listener != null) listener.onMusic(message);
            }
        });
    }

    // ---------- join diagnostics (owner crash 2026-12-18) ----------
    // Every risky native step is written to a small file in the
    // app's private storage BEFORE it runs, so if the app ever
    // vanishes again the room screen can show exactly how far
    // joining got. Plain words only, no personal data.
    private static boolean crashHandlerInstalled;
    static synchronized void diag(Context ctx, String step) {
        try {
            if (ctx == null) return;
            java.io.File f = new java.io.File(ctx.getFilesDir(),
                "voice-diag.txt");
            String prev = "";
            if (f.isFile() && f.length() < 20000) {
                prev = new String(java.nio.file.Files
                    .readAllBytes(f.toPath()), "UTF-8");
            }
            String line = new SimpleDateFormat("HH:mm:ss",
                Locale.ENGLISH).format(new Date()) + " " + step + "\n";
            java.io.FileOutputStream out =
                new java.io.FileOutputStream(f);
            out.write((prev + line).getBytes("UTF-8"));
            out.flush(); out.close();
        } catch (Throwable ignored) {}
    }
    static String lastDiag(Context ctx) {
        try {
            java.io.File f = new java.io.File(ctx.getFilesDir(),
                "voice-diag.txt");
            if (!f.isFile()) return "";
            String all = new String(java.nio.file.Files
                .readAllBytes(f.toPath()), "UTF-8").trim();
            String[] lines = all.split("\n");
            StringBuilder sb = new StringBuilder();
            for (int i = Math.max(0, lines.length - 8);
                    i < lines.length; i++) {
                if (sb.length() > 0) sb.append(". ");
                sb.append(lines[i]);
            }
            return sb.toString();
        } catch (Throwable ignored) { return ""; }
    }
    private static void installCrashDiag(final Context ctx) {
        if (crashHandlerInstalled) return;
        crashHandlerInstalled = true;
        final Thread.UncaughtExceptionHandler previous =
            Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(
            new Thread.UncaughtExceptionHandler() {
                public void uncaughtException(Thread t,
                        Throwable e) {
                    diag(ctx, "CRASH " + e);
                    if (previous != null) {
                        previous.uncaughtException(t, e);
                    }
                }
            });
    }

    // ---------- join / leave ----------
    public boolean hasRtcSession() { return !sessionId.isEmpty(); }
    public boolean isMusicAudible() {
        return music.playing && !music.paused;
    }

    /**
     * Start the peer connection as a listener. rtcData is the
     * POST /api/voice-room/rtc/session response {sessionId,
     * iceServers, turnConfigured, setupWarning?}. When the SFU is
     * not set up yet the caller passes an empty object: presence,
     * seats and chat still work, and publish/subscribe say plainly
     * that voice needs the server setup first.
     */
    /** Returns "" on success, plain error words on failure.
     *  Never throws: native voice start must not throw the
     *  member out of the app (owner crash 2026-12-18). */
    public synchronized String join(MainActivity act, JSONObject rtcData) {
        if (joined) return "";
        try {
            return joinInner(act, rtcData);
        } catch (Throwable t) {
            android.util.Log.e("BCW-VOICE", "join failed", t);
            joined = false;
            try { if (pc != null) pc.close(); } catch (Throwable ignored) {}
            try { if (pc != null) pc.dispose(); } catch (Throwable ignored) {}
            pc = null;
            // factory/adm/externalApm stay for the process:
            // disposing them is a native-abort path on rejoin.
            return "Live voice could not start on this phone. "
                + "You are still in the app. Seats and chat "
                + "still work; please try joining again.";
        }
    }

    private synchronized String joinInner(MainActivity act,
                                          JSONObject rtcData) {
        app = act.getApplicationContext();
        sessionId = rtcData == null ? ""
            : firstStr(rtcData, "sessionId");
        List<PeerConnection.IceServer> iceServers =
            parseIceServers(rtcData);
        // Native initialisation ONCE per process. Calling it
        // again after a failed/left join can abort inside the
        // native library, which no Java catch can stop - the
        // app simply vanishes (owner crash 2026-12-18).
        installCrashDiag(app);
        diag(app, "join: start");
        if (!nativeInitialised) {
            diag(app, "join: loading voice engine");
            WebRtcInit.ensure(app);
            nativeInitialised = true;
            diag(app, "join: voice engine loaded");
        }
        if (factory != null && adm != null) {
            // Reuse the process-lifetime factory/audio module:
            // disposing and recreating them between joins is
            // the other native-abort path. Only the peer
            // connection is recreated per join.
            return openPeerConnection(rtcData);
        }
        // Native configuration (owner crash 2026-12-18): the
        // phone hardware echo/noise effects stay OFF (Samsung
        // HAL effects were the native-abort suspect) and no
        // forced sample rate/source is set. The external
        // capture tap IS wired again (owner note: music must
        // actually play to the room): without it gateAndMix
        // never ran, so music was heard only on the host
        // phone through the monitor and never reached anyone.
        // The tap only rewrites the 10 ms capture buffer in
        // place (voice gate + music mix) and the render buffer
        // is read for the recording tap; both are guarded so a
        // Java fault can never kill the audio thread. Joining
        // and music still need the owner's phone test.
        diag(app, "join: building audio module");
        adm = JavaAudioDeviceModule.builder(app)
            .setUseHardwareAcousticEchoCanceler(false)
            .setUseHardwareNoiseSuppressor(false)
            .createAudioDeviceModule();
        diag(app, "join: audio module built, building factory");
        externalApm = new ExternalAudioProcessingFactory();
        externalApm.setCapturePostProcessing(
            new ExternalAudioProcessingFactory.AudioProcessing() {
                public void initialize(int sampleRateHz,
                                       int numChannels) {
                    captureRate = sampleRateHz;
                    captureChannels = Math.max(1, numChannels);
                }
                public void reset(int newRate) {
                    captureRate = newRate;
                }
                public void process(int numBands, int numFrames,
                                    ByteBuffer buffer) {
                    processCapture(numFrames, buffer);
                }
            });
        externalApm.setRenderPreProcessing(
            new ExternalAudioProcessingFactory.AudioProcessing() {
                public void initialize(int sampleRateHz,
                                       int numChannels) {
                    renderRate = sampleRateHz;
                    renderChannels = Math.max(1, numChannels);
                }
                public void reset(int newRate) {
                    renderRate = newRate;
                }
                public void process(int numBands, int numFrames,
                                    ByteBuffer buffer) {
                    processRender(numFrames, buffer);
                }
            });
        factory = PeerConnectionFactory.builder()
            .setAudioDeviceModule(adm)
            .setAudioProcessingFactory(externalApm)
            .createPeerConnectionFactory();
        diag(app, "join: factory built");
        return openPeerConnection(rtcData);
    }

    private synchronized String openPeerConnection(
            JSONObject rtcData) {
        List<PeerConnection.IceServer> iceServers =
            parseIceServers(rtcData);
        PeerConnection.RTCConfiguration config =
            new PeerConnection.RTCConfiguration(iceServers);
        config.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN;
        config.bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE;
        config.rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE;
        config.iceCandidatePoolSize = 2;
        diag(app, "join: opening connection");
        pc = factory.createPeerConnection(config, new PcObserver());
        diag(app, "join: connection opened");
        // One receive-only audio transceiver so we can hear the
        // room before (and without ever) taking a mic seat.
        RtpTransceiver.RtpTransceiverInit recvInit =
            new RtpTransceiver.RtpTransceiverInit(
                RtpTransceiver.RtpTransceiverDirection.RECV_ONLY);
        pc.addTransceiver(MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO,
            recvInit);
        joined = true;
        published = false;
        publishedMic = false;
        micMidValue = "";
        micSeat = false;
        micMuted = false;
        readerMuted = false;
        micBlocked = false;
        pttMode = false;
        pttHeld = false;
        vadSpeaking = false;
        pulledTracks.clear();
        try {
            if (adm != null) {
                adm.setAudioRecordEnabled(true);
                adm.setMicrophoneMute(false);
            }
        } catch (Throwable ignored) {}
        requestAudioFocus();
        diag(app, "join: starting room notification");
        VoiceRoomService.start(app, false,
            "You are listening in the Live Voice Room.");
        diag(app, "join: joined as listener");
        String warning = rtcData == null ? ""
            : firstStr(rtcData, "setupWarning");
        notifyConnection(sessionId.isEmpty()
            ? "You are in the room. Live voice is not set up on "
                + "the server yet, so there is no sound yet. "
                + "Seats and chat still work."
            : "Connected to the voice room as a listener."
                + (warning.isEmpty() ? "" : " " + warning));
        return "";
    }

    /** Fully release the microphone on leaving (owner
     *  2026-12-29: WhatsApp recording was silent after
     *  leaving the room). The audio module stays for the
     *  process (disposing it is a native-abort path), but
     *  its recording is stopped and disabled, mic muted,
     *  audio mode back to normal and focus abandoned, so
     *  other apps get the mic back at once. */
    private void releaseMicrophoneFully() {
        try {
            if (adm != null) {
                adm.setMicrophoneMute(true);
                adm.requestStopRecording();
                adm.setAudioRecordEnabled(false);
            }
        } catch (Throwable ignored) {}
        abandonAudioFocus();
        try {
            if (audioManager != null) {
                audioManager.setMode(
                    AudioManager.MODE_NORMAL);
                audioManager.setSpeakerphoneOn(false);
                audioManager.setMicrophoneMute(false);
            }
        } catch (Throwable ignored) {}
    }

    private volatile boolean iceFailed;
    public boolean needsReconnect() {
        return joined && iceFailed;
    }

    public synchronized void leave() {
      try { leaveInner(); }
      catch (Throwable t) {
        android.util.Log.e("BCW-VOICE", "leave failed", t);
        joined = false;
      }
    }
    private synchronized void leaveInner() {
        if (!joined) {
            pttMode = false;
            pttHeld = false;
            readerMuted = false;
            micBlocked = false;
            micSeat = false;
            applyVoiceGate();
            stopMusic();
            stopRecording(false);
            releaseMicrophoneFully();
            VoiceRoomService.stop(app);
            return;
        }
        joined = false;
        final String sid = sessionId;
        final String mid = micMidValue;
        sessionId = "";
        publishedMic = false;
        micMidValue = "";
        synchronized (pulledTracks) { pulledTracks.clear(); }
        synchronized (subscribeRetryAt) { subscribeRetryAt.clear(); }
        if (!sid.isEmpty() && !mid.isEmpty()) {
            signalQueue.execute(new Runnable() {
                public void run() {
                    closeTracksLocked(sid, mid, "mic");
                }
            });
        }
        stopMusic();
        stopRecording(false);
        // No stuck-open mic past leaving: every gate input
        // resets and the track is disabled before disposal.
        pttMode = false;
        pttHeld = false;
        readerMuted = false;
        micBlocked = false;
        micMuted = true;
        micSeat = false;
        vadSpeaking = false;
        applyVoiceGate();
        try { if (pc != null) pc.close(); } catch (Throwable ignored) {}
        try { if (pc != null) pc.dispose(); } catch (Throwable ignored) {}
        pc = null;
        try { if (localTrack != null) localTrack.dispose(); }
        catch (Throwable ignored) {}
        localTrack = null;
        micSender = null;
        micTransceiver = null;
        try { if (audioSource != null) audioSource.dispose(); }
        catch (Throwable ignored) {}
        audioSource = null;
        // factory/adm/externalApm are process-lifetime (see
        // joinInner): never disposed between joins, but the
        // microphone itself is fully released (see above).
        releaseMicrophoneFully();
        VoiceRoomService.stop(app);
    }

    /** iceServers: [{urls:[...], username?, credential?}] exactly
     *  as the rtc/session response carries them. */
    private static List<PeerConnection.IceServer> parseIceServers(
            JSONObject data) {
        List<PeerConnection.IceServer> out =
            new ArrayList<PeerConnection.IceServer>();
        JSONArray arr = data == null ? new JSONArray()
            : ApiClient.arr(data, "iceServers");
        for (int i = 0; i < arr.length(); i++) {
            JSONObject s = arr.optJSONObject(i);
            if (s == null) continue;
            List<String> urls = new ArrayList<String>();
            JSONArray urlArr = ApiClient.arr(s, "urls");
            for (int u = 0; u < urlArr.length(); u++) {
                String url = urlArr.optString(u, "");
                if (!url.isEmpty()) urls.add(url);
            }
            if (urls.isEmpty()) continue;
            String user = firstStr(s, "username");
            String pass = firstStr(s, "credential");
            PeerConnection.IceServer.Builder b =
                PeerConnection.IceServer.builder(urls);
            if (!user.isEmpty()) b.setUsername(user);
            if (!pass.isEmpty()) b.setPassword(pass);
            out.add(b.createIceServer());
        }
        if (out.isEmpty()) {
            // STUN fallback (same server the backend names) so a
            // setup-needed join still builds a peer connection.
            out.add(PeerConnection.IceServer
                .builder("stun:stun.cloudflare.com:3478")
                .createIceServer());
        }
        return out;
    }

    static String firstStr(JSONObject o, String... keys) {
        if (o == null) return "";
        for (String key : keys) {
            String v = ApiClient.s(o, key);
            if (!v.isEmpty()) return v;
        }
        return "";
    }
    static int firstInt(JSONObject o, int fallback, String... keys) {
        if (o == null) return fallback;
        for (String key : keys) {
            if (o.has(key) && !o.isNull(key)) return o.optInt(key, fallback);
        }
        return fallback;
    }
    static boolean firstBool(JSONObject o, String... keys) {
        if (o == null) return false;
        for (String key : keys) {
            if (o.has(key) && !o.isNull(key)) {
                return o.optBoolean(key, false);
            }
        }
        return false;
    }

    // ---------- audio focus / routing ----------
    private void requestAudioFocus() {
        try {
            audioManager = (AudioManager)
                app.getSystemService(Context.AUDIO_SERVICE);
            if (audioManager == null) return;
            previousAudioMode = audioManager.getMode();
            audioManager.setMode(AudioManager.MODE_IN_COMMUNICATION);
            audioManager.setSpeakerphoneOn(speakerOn);
            // A phone call or another app taking sound must
            // never leave the mic stuck open, including a PTT
            // hold in progress: end the hold (PTT baseline
            // muted) or mute the open mic. Focus returning
            // never reopens it by itself.
            AudioManager.OnAudioFocusChangeListener focusListener =
                new AudioManager.OnAudioFocusChangeListener() {
                    public void onAudioFocusChange(int change) {
                        if (change
                                == AudioManager.AUDIOFOCUS_LOSS
                                || change == AudioManager
                                    .AUDIOFOCUS_LOSS_TRANSIENT) {
                            if (pttHeld) {
                                endPttHold();
                                notifyConnection(
                                    "Another app took the "
                                    + "sound, so your mic was "
                                    + "muted.");
                            } else if (micSeat && !micMuted) {
                                setMicMuted(true);
                                notifyConnection(
                                    "Another app took the "
                                    + "sound, so your mic was "
                                    + "muted.");
                            }
                        }
                    }
                };
            if (Build.VERSION.SDK_INT >= 26) {
                AudioAttributes attrs = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build();
                focusRequest = new AudioFocusRequest.Builder(
                    AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(attrs)
                    .setOnAudioFocusChangeListener(focusListener)
                    .build();
                audioManager.requestAudioFocus(focusRequest);
            } else {
                focusListenerRef = focusListener;
                audioManager.requestAudioFocus(focusListener,
                    AudioManager.STREAM_VOICE_CALL,
                    AudioManager.AUDIOFOCUS_GAIN);
            }
        } catch (Exception ignored) {}
    }
    private void abandonAudioFocus() {
        try {
            if (audioManager != null) {
                if (Build.VERSION.SDK_INT >= 26
                        && focusRequest != null) {
                    audioManager.abandonAudioFocusRequest(focusRequest);
                    focusRequest = null;
                } else if (focusListenerRef != null) {
                    audioManager.abandonAudioFocus(focusListenerRef);
                    focusListenerRef = null;
                }
                audioManager.setMode(previousAudioMode);
                audioManager.setSpeakerphoneOn(false);
            }
        } catch (Exception ignored) {}
    }
    public void setSpeakerOn(boolean on) {
        speakerOn = on;
        try {
            if (audioManager != null) {
                audioManager.setSpeakerphoneOn(on);
            }
        } catch (Exception ignored) {}
    }

    // ---------- mic seat / mute ----------
    /**
     * Take or release the mic. Taking a seat publishes the mic
     * track (POST /rtc/publish). Releasing the seat closes that
     * track on the SFU (POST /rtc/tracks/close {mid,kind:"mic"})
     * so the server clears publishedMic and other phones stop
     * subscribing; the local track is kept so taking a seat again
     * simply publishes it again. Muting only closes the voice
     * gate, so unmuting is instant.
     */
    public synchronized void setMicSeat(final boolean seat) {
        try {
            setMicSeatInner(seat);
        } catch (Throwable th) {
            android.util.Log.e("BCW-VOICE", "mic seat failed", th);
            micSeat = false;
            pttMode = false;
            pttHeld = false;
            applyVoiceGate();
            notifyConnection("Your mic could not start on this "
                + "phone. You are still in the app and can "
                + "listen. Please try the mic again.");
        }
    }

    private synchronized void setMicSeatInner(final boolean seat) {
        if (!joined || factory == null || pc == null) return;
        micSeat = seat;
        diag(app, seat ? "mic: opening" : "mic: closing");
        if (seat) {
            // A fresh seat starts in normal open-mic mode,
            // unless the server already blocks this mic
            // (admin mute / event stage rule): then it starts
            // muted and Hold to talk cannot open it either.
            pttMode = false;
            pttHeld = false;
            micMuted = micBlocked;
            VoiceRoomService.start(app, true,
                "You are in the Live Voice Room with a mic seat.");
            if (localTrack == null) {
                MediaConstraints constraints = new MediaConstraints();
                diag(app, "mic: creating microphone source");
                audioSource = factory.createAudioSource(constraints);
                diag(app, "mic: microphone source created");
                localTrack = factory.createAudioTrack(
                    "bcw-mic", audioSource);
                localTrack.setEnabled(isMicOpen());
                RtpTransceiver.RtpTransceiverInit sendInit =
                    new RtpTransceiver.RtpTransceiverInit(
                        RtpTransceiver.RtpTransceiverDirection.SEND_ONLY);
                micTransceiver =
                    pc.addTransceiver(localTrack, sendInit);
                micSender = micTransceiver.getSender();
                capSenderBitrate();
            }
            applyVoiceGate();
            diag(app, "mic: publishing");
            signalQueue.execute(new Runnable() {
                public void run() { publishLocked(); }
            });
        } else {
            // Releasing the seat ends PTT and disables the
            // local track at once, so the microphone is not
            // left capturing while only listening.
            pttMode = false;
            pttHeld = false;
            readerMuted = false;
            vadSpeaking = false;
            applyVoiceGate();
            stopMusic();
            VoiceRoomService.start(app, false,
                "You are listening in the Live Voice Room.");
            if (publishedMic) {
                publishedMic = false;
                final String sid = sessionId;
                final String mid = micMidValue;
                signalQueue.execute(new Runnable() {
                    public void run() {
                        closeTracksLocked(sid, mid, "mic");
                    }
                });
            }
        }
    }

    /** Publish the mic again (after an admin unmute the server has
     *  publishedMic off, so a fresh publish turns it back on for
     *  new listeners). No-op without a seat. */
    public synchronized void republishMic() {
        if (!joined || !micSeat || localTrack == null) return;
        signalQueue.execute(new Runnable() {
            public void run() { publishLocked(); }
        });
    }

    public void setMicMuted(boolean muted) {
        micMuted = muted;
        // Manual mute ends a PTT hold (mode itself is exited
        // only by Unmute/seat release/leave). It deliberately
        // does NOT clear the reader gate: unmuting while the
        // screen reader is still speaking must not leak that
        // speech; the gate lifts when the speech ends.
        if (muted) pttHeld = false;
        applyVoiceGate();
    }

    private void capSenderBitrate() {
        try {
            if (micSender == null) return;
            RtpParameters params = micSender.getParameters();
            for (RtpParameters.Encoding enc : params.encodings) {
                enc.maxBitrateBps = OPUS_BITRATE;
                enc.minBitrateBps = 12000;
            }
            micSender.setParameters(params);
        } catch (Exception ignored) {}
    }

    // ---------- signalling (backend /rtc/* contract) ----------
    private JSONObject rtcPost(String path, JSONObject body)
            throws Exception {
        if (sessionId.isEmpty()) {
            throw new ApiClient.ApiException(503,
                "voice_setup_needed",
                "Live voice is not set up on the server yet. "
                + "The room, seats and chat work, but voice needs "
                + "the owner to finish the server setup first. "
                + "Please try again later.", null);
        }
        body.put("sessionId", sessionId);
        return ApiClient.request(app, "POST", path, body, true, 35000);
    }

    private static JSONObject sdpJson(SessionDescription desc)
            throws Exception {
        JSONObject sdp = new JSONObject();
        sdp.put("type", desc.type.canonicalForm());
        sdp.put("sdp", desc.description);
        return sdp;
    }

    /** sessionDescription {type,sdp} from a publish/subscribe/
     *  renegotiate response, or null when the server sent none
     *  (subscribe needs no renegotiation for those tracks). */
    private static SessionDescription responseSdp(JSONObject data) {
        JSONObject obj = data == null ? null
            : data.optJSONObject("sessionDescription");
        if (obj == null) return null;
        String sdp = firstStr(obj, "sdp");
        if (sdp.isEmpty()) return null;
        return new SessionDescription(
            "offer".equals(firstStr(obj, "type"))
                ? SessionDescription.Type.OFFER
                : SessionDescription.Type.ANSWER,
            sdp);
    }

    private boolean awaitSdp(final boolean offer,
            final SessionDescription[] holder) {
        final CountDownLatch latch = new CountDownLatch(1);
        SdpObserver observer = new SdpObserver() {
            public void onCreateSuccess(SessionDescription desc) {
                holder[0] = desc;
                latch.countDown();
            }
            public void onSetSuccess() { latch.countDown(); }
            public void onCreateFailure(String error) {
                latch.countDown();
            }
            public void onSetFailure(String error) {
                latch.countDown();
            }
        };
        if (offer) {
            MediaConstraints constraints = new MediaConstraints();
            constraints.mandatory.add(new MediaConstraints.KeyValuePair(
                "OfferToReceiveAudio", "true"));
            constraints.mandatory.add(new MediaConstraints.KeyValuePair(
                "OfferToReceiveVideo", "false"));
            pc.createOffer(observer, constraints);
        } else {
            pc.createAnswer(observer, new MediaConstraints());
        }
        try {
            return latch.await(10, TimeUnit.SECONDS)
                && holder[0] != null;
        } catch (InterruptedException e) {
            return false;
        }
    }

    private boolean setDescription(final boolean local,
            SessionDescription desc) {
        final CountDownLatch latch = new CountDownLatch(1);
        final boolean[] ok = {false};
        SdpObserver observer = new SdpObserver() {
            public void onCreateSuccess(SessionDescription d) {}
            public void onSetSuccess() {
                ok[0] = true;
                latch.countDown();
            }
            public void onCreateFailure(String error) {
                latch.countDown();
            }
            public void onSetFailure(String error) {
                latch.countDown();
            }
        };
        if (local) pc.setLocalDescription(observer, desc);
        else pc.setRemoteDescription(observer, desc);
        try {
            return latch.await(10, TimeUnit.SECONDS) && ok[0];
        } catch (InterruptedException e) {
            return false;
        }
    }

    private void awaitIceGathering() {
        CountDownLatch latch = new CountDownLatch(1);
        iceLatch = latch;
        try {
            if (pc.iceGatheringState()
                    == PeerConnection.IceGatheringState.COMPLETE) {
                return;
            }
            latch.await(4, TimeUnit.SECONDS);
        } catch (Exception ignored) {
        } finally {
            iceLatch = null;
        }
    }

    /** Opus about 32 kbps, DTX so silence costs almost nothing,
     *  in-band FEC for weak networks, mono voice. */
    static String mungeOpus(String sdp) {
        if (sdp == null) return "";
        String[] lines = sdp.split("\r\n|\n");
        StringBuilder out = new StringBuilder();
        boolean inAudio = false;
        String opusPt = null;
        for (String line : lines) {
            if (line.startsWith("m=")) {
                inAudio = line.startsWith("m=audio");
            }
            if (inAudio && line.toLowerCase(Locale.ENGLISH)
                    .contains("opus/48000")) {
                // a=rtpmap:<pt> opus/48000/2
                int colon = line.indexOf(':');
                int space = line.indexOf(' ', colon);
                if (colon >= 0 && space > colon) {
                    opusPt = line.substring(colon + 1, space);
                }
            }
        }
        boolean fmtpDone = false;
        boolean bandwidthDone = false;
        for (String line : lines) {
            if (line.isEmpty()) continue;
            if (line.startsWith("m=")) {
                inAudio = line.startsWith("m=audio");
                out.append(line).append("\r\n");
                if (inAudio && !bandwidthDone) {
                    out.append("b=AS:32\r\n");
                    bandwidthDone = true;
                }
                continue;
            }
            if (inAudio && opusPt != null
                    && line.startsWith("a=fmtp:" + opusPt + " ")) {
                out.append("a=fmtp:").append(opusPt)
                    .append(" minptime=10;useinbandfec=1;usedtx=1")
                    .append(";maxaveragebitrate=").append(OPUS_BITRATE)
                    .append(";maxplaybackrate=48000;stereo=0")
                    .append("\r\n");
                fmtpDone = true;
                continue;
            }
            out.append(line).append("\r\n");
        }
        if (opusPt != null && !fmtpDone) {
            out.append("a=fmtp:").append(opusPt)
                .append(" minptime=10;useinbandfec=1;usedtx=1")
                .append(";maxaveragebitrate=").append(OPUS_BITRATE)
                .append(";maxplaybackrate=48000;stereo=0\r\n");
        }
        return out.toString();
    }

    /** Publish the mic track: POST /rtc/publish with our offer and
     *  tracks [{mid, kind:"mic"}]; apply the answer. Music rides
     *  inside this track, mixed on the phone. */
    private void publishLocked() {
        if (!joined || pc == null || localTrack == null) return;
        try {
            diag(app, "mic: publish offer creating");
            SessionDescription[] holder = new SessionDescription[1];
            if (!awaitSdp(true, holder)) {
                notifyConnection(
                    "Your mic could not start. Please try again.");
                return;
            }
            SessionDescription offer = new SessionDescription(
                SessionDescription.Type.OFFER,
                mungeOpus(holder[0].description));
            if (!setDescription(true, offer)) {
                notifyConnection(
                    "Your mic could not start. Please try again.");
                return;
            }
            diag(app, "mic: offer set, gathering");
            awaitIceGathering();
            SessionDescription local = pc.getLocalDescription();
            if (local == null) local = offer;
            String mid = micMid();
            diag(app, "mic: mid " + (mid.isEmpty() ? "missing" : mid));
            if (mid.isEmpty()) {
                notifyConnection(
                    "Your mic could not start. Please try again.");
                return;
            }
            micMidValue = mid;
            JSONArray tracks = new JSONArray();
            JSONObject track = new JSONObject();
            track.put("mid", mid);
            track.put("kind", "mic");
            tracks.put(track);
            JSONObject body = new JSONObject();
            body.put("sessionDescription", sdpJson(local));
            body.put("tracks", tracks);
            diag(app, "mic: publish sending");
            JSONObject data = rtcPost(
                "/api/voice-room/rtc/publish", body);
            diag(app, "mic: publish answered");
            // Per-track errors come back in tracks[].errorCode.
            JSONArray outTracks = ApiClient.arr(data, "tracks");
            for (int i = 0; i < outTracks.length(); i++) {
                JSONObject t = outTracks.optJSONObject(i);
                if (t != null
                        && !firstStr(t, "errorCode").isEmpty()) {
                    throw new Exception(firstStr(t,
                        "errorDescription").isEmpty()
                        ? "The voice service could not publish "
                            + "your mic. Please try again."
                        : firstStr(t, "errorDescription"));
                }
            }
            SessionDescription answer = responseSdp(data);
            if (answer != null
                    && !setDescription(false, answer)) {
                diag(app, "mic: answer rejected");
                throw new Exception(
                    "Your mic could not start. Please try again.");
            }
            diag(app, "mic: answer set");
            published = true;
            publishedMic = true;
            capSenderBitrate();
            notifyConnection("Your mic is live in the room.");
        } catch (Exception e) {
            publishedMic = false;
            notifyConnection("Your mic could not connect. "
                + plainError(e));
        }
    }

    private String micMid() {
        try {
            if (micTransceiver != null
                    && micTransceiver.getMid() != null) {
                return micTransceiver.getMid();
            }
        } catch (Exception ignored) {}
        return "";
    }

    /** POST /rtc/tracks/close for one of my tracks. Best effort:
     *  leaving the room also clears the seat server-side. */
    private void closeTracksLocked(String sid, String mid,
                                   String kind) {
        if (sid == null || sid.isEmpty()
                || mid == null || mid.isEmpty()) return;
        try {
            JSONArray tracks = new JSONArray();
            JSONObject track = new JSONObject();
            track.put("mid", mid);
            track.put("kind", kind);
            tracks.put(track);
            JSONObject body = new JSONObject();
            body.put("sessionId", sid);
            body.put("tracks", tracks);
            ApiClient.request(app, "POST",
                "/api/voice-room/rtc/tracks/close", body, true, 35000);
        } catch (Exception ignored) {}
    }

    /**
     * Subscribe to the seated publishers in room state:
     * state.publishers[] {userId, sessionId, tracks:[{kind,
     * trackName}]}. Already-subscribed tracks are remembered so
     * polling state every few seconds never re-subscribes the
     * same voice; a publisher who stops publishing is forgotten
     * so a later return subscribes again.
     */
    public void pullRemoteTracks(final JSONObject state) {
        if (!joined || state == null || sessionId.isEmpty()) return;
        JSONObject inner = ApiClient.obj(state, "state");
        JSONObject src = inner.length() > 0 ? inner : state;
        JSONArray publishers = ApiClient.arr(src, "publishers");
        final JSONArray wanted = new JSONArray();
        final List<String> wantedKeys = new ArrayList<String>();
        Set<String> current = new HashSet<String>();
        long now = System.currentTimeMillis();
        for (int i = 0; i < publishers.length(); i++) {
            JSONObject pub = publishers.optJSONObject(i);
            if (pub == null) continue;
            String pubSession = firstStr(pub, "sessionId");
            String userId = firstStr(pub, "userId");
            if (userId.isEmpty() || pubSession.equals(sessionId)) {
                continue;
            }
            JSONArray tracks = ApiClient.arr(pub, "tracks");
            for (int t = 0; t < tracks.length(); t++) {
                JSONObject track = tracks.optJSONObject(t);
                if (track == null) continue;
                String kind = firstStr(track, "kind");
                if (!"mic".equals(kind) && !"music".equals(kind)) {
                    continue;
                }
                String key = pubSession + "/" + userId + "/" + kind;
                current.add(key);
                synchronized (pulledTracks) {
                    if (pulledTracks.containsKey(key)) continue;
                }
                synchronized (subscribeRetryAt) {
                    Long retry = subscribeRetryAt.get(key);
                    if (retry != null && retry > now) continue;
                }
                try {
                    JSONObject want = new JSONObject();
                    want.put("publisherUserId", userId);
                    want.put("kind", kind);
                    wanted.put(want);
                    wantedKeys.add(key);
                } catch (Exception ignored) {}
            }
        }
        synchronized (pulledTracks) {
            pulledTracks.keySet().retainAll(current);
        }
        if (wanted.length() == 0) return;
        signalQueue.execute(new Runnable() {
            public void run() { subscribeLocked(wanted, wantedKeys); }
        });
    }

    private void subscribeLocked(JSONArray wanted,
                                 List<String> wantedKeys) {
        if (!joined || pc == null) return;
        // Server accepts at most 24 tracks per subscribe call.
        for (int from = 0; from < wanted.length(); from += 24) {
            JSONArray chunk = new JSONArray();
            List<String> chunkKeys = new ArrayList<String>();
            for (int i = from;
                    i < Math.min(wanted.length(), from + 24); i++) {
                chunk.put(wanted.optJSONObject(i));
                chunkKeys.add(wantedKeys.get(i));
            }
            try {
                JSONObject body = new JSONObject();
                body.put("tracks", chunk);
                JSONObject data = rtcPost(
                    "/api/voice-room/rtc/subscribe", body);
                JSONArray outTracks = ApiClient.arr(data, "tracks");
                Set<String> failed = new HashSet<String>();
                for (int i = 0; i < outTracks.length(); i++) {
                    JSONObject t = outTracks.optJSONObject(i);
                    if (t == null) continue;
                    String key = null;
                    for (String k : chunkKeys) {
                        if (k.endsWith("/"
                                + firstStr(t, "publisherUserId")
                                + "/" + firstStr(t, "kind"))) {
                            key = k;
                            break;
                        }
                    }
                    if (key == null && i < chunkKeys.size()) {
                        key = chunkKeys.get(i);
                    }
                    if (!firstStr(t, "errorCode").isEmpty()) {
                        if (key != null) failed.add(key);
                        continue;
                    }
                    if (key != null) {
                        synchronized (pulledTracks) {
                            pulledTracks.put(key,
                                firstStr(t, "mid"));
                        }
                    }
                }
                // Any wanted track the server did not confirm is
                // retried after a short wait, not every poll.
                long retryAt = System.currentTimeMillis() + 15000;
                synchronized (pulledTracks) {
                    for (String key : chunkKeys) {
                        if (!pulledTracks.containsKey(key)) {
                            failed.add(key);
                        }
                    }
                }
                synchronized (subscribeRetryAt) {
                    for (String key : failed) {
                        subscribeRetryAt.put(key, retryAt);
                    }
                }
                SessionDescription offer = responseSdp(data);
                if (offer == null) continue; // no renegotiation
                if (!setDescription(false, offer)) return;
                SessionDescription[] holder =
                    new SessionDescription[1];
                if (!awaitSdp(false, holder)) return;
                SessionDescription answer = new SessionDescription(
                    SessionDescription.Type.ANSWER,
                    mungeOpus(holder[0].description));
                if (!setDescription(true, answer)) return;
                diag(app, "mic: offer set, gathering");
            awaitIceGathering();
                SessionDescription local = pc.getLocalDescription();
                if (local == null) local = answer;
                JSONObject reply = new JSONObject();
                reply.put("sessionDescription", sdpJson(local));
                rtcPost("/api/voice-room/rtc/renegotiate", reply);
            } catch (Exception e) {
                long retryAt = System.currentTimeMillis() + 15000;
                synchronized (subscribeRetryAt) {
                    for (String key : chunkKeys) {
                        subscribeRetryAt.put(key, retryAt);
                    }
                }
                notifyConnection("Room sound could not connect. "
                    + plainError(e));
                return;
            }
        }
    }

    private static String plainError(Exception e) {
        String msg = e == null ? "" : e.getMessage();
        return msg == null || msg.isEmpty()
            ? "Check your internet and try again." : msg;
    }

    private final class PcObserver implements PeerConnection.Observer {
        public void onSignalingChange(
                PeerConnection.SignalingState state) {}
        public void onIceConnectionChange(
                PeerConnection.IceConnectionState state) {
            if (state == PeerConnection.IceConnectionState.CONNECTED
                    || state
                        == PeerConnection.IceConnectionState.COMPLETED) {
                iceFailed = false;
                notifyConnection("Voice room sound is connected.");
            } else if (state
                    == PeerConnection.IceConnectionState.DISCONNECTED) {
                notifyConnection("Voice room sound is reconnecting. "
                    + "Please wait.");
            } else if (state
                    == PeerConnection.IceConnectionState.FAILED) {
                iceFailed = true;
                notifyConnection("Voice room sound failed. "
                    + "It will reconnect by itself when the "
                    + "internet returns.");
            }
        }
        public void onIceConnectionReceivingChange(boolean receiving) {}
        public void onIceGatheringChange(
                PeerConnection.IceGatheringState state) {
            if (state == PeerConnection.IceGatheringState.COMPLETE) {
                CountDownLatch latch = iceLatch;
                if (latch != null) latch.countDown();
            }
        }
        public void onIceCandidate(IceCandidate candidate) {
            // No trickle endpoint in the contract: candidates ride
            // inside the offer/answer SDP after gathering.
        }
        public void onIceCandidatesRemoved(IceCandidate[] candidates) {}
        public void onAddStream(MediaStream stream) {}
        public void onRemoveStream(MediaStream stream) {}
        public void onDataChannel(DataChannel channel) {}
        public void onRenegotiationNeeded() {}
        public void onAddTrack(RtpReceiver receiver,
                               MediaStream[] streams) {
            MediaStreamTrack track = receiver.track();
            if (track instanceof org.webrtc.AudioTrack) {
                ((org.webrtc.AudioTrack) track).setVolume(1.0);
            }
        }
        public void onRemoveTrack(RtpReceiver receiver) {}
        public void onTrack(RtpTransceiver transceiver) {
            MediaStreamTrack track =
                transceiver.getReceiver().track();
            if (track instanceof org.webrtc.AudioTrack) {
                ((org.webrtc.AudioTrack) track).setVolume(1.0);
            }
        }
    }

    // ---------- capture / render processing ----------
    private volatile int captureRate = SAMPLE_RATE;
    private volatile int captureChannels = 1;
    private volatile int renderRate = SAMPLE_RATE;
    private volatile int renderChannels = 1;

    /**
     * One 10 ms capture frame, in place, before Opus encoding.
     * The buffer is 16-bit PCM in the shipped SDK; a float buffer
     * is also handled so an SDK change cannot silently corrupt
     * audio. Voice is gated, music is mixed after the gate.
     */
    private void onCaptureSamples(
            JavaAudioDeviceModule.AudioSamples samples) {
        try {
            short[] mono = samplesToMono(samples);
            if (mono.length == 0) return;
            gateAndMix(mono); // speaking detection only
            recorderTap(true, mono);
        } catch (Throwable ignored) {}
    }
    private void onRenderSamples(
            JavaAudioDeviceModule.AudioSamples samples) {
        try {
            if (!recorder.active) return;
            short[] mono = samplesToMono(samples);
            if (mono.length > 0) recorderTap(false, mono);
        } catch (Throwable ignored) {}
    }
    private static short[] samplesToMono(
            JavaAudioDeviceModule.AudioSamples samples) {
        byte[] data = samples.getData();
        int channels = Math.max(1, samples.getChannelCount());
        if (data == null || data.length < 2) return new short[0];
        int frames = data.length / (2 * channels);
        short[] mono = new short[frames];
        for (int i = 0; i < frames; i++) {
            int sum = 0;
            for (int c = 0; c < channels; c++) {
                int off = (i * channels + c) * 2;
                sum += (short) ((data[off] & 0xff)
                    | (data[off + 1] << 8));
            }
            mono[i] = (short) (sum / channels);
        }
        return mono;
    }

    private void processCapture(int numFrames, ByteBuffer buffer) {
        try {
            int channels = Math.max(1, captureChannels);
            int capacity = buffer.capacity();
            boolean isFloat = numFrames > 0
                && capacity >= numFrames * channels * 4
                && capacity != numFrames * channels * 2;
            int frames = numFrames > 0 ? numFrames
                : capacity / (channels * (isFloat ? 4 : 2));
            if (frames <= 0) return;
            buffer.order(ByteOrder.LITTLE_ENDIAN);
            short[] mono = new short[frames];
            if (isFloat) {
                java.nio.FloatBuffer fb = buffer.asFloatBuffer();
                for (int i = 0; i < frames; i++) {
                    float sum = 0;
                    for (int c = 0; c < channels; c++) {
                        sum += fb.get(i * channels + c);
                    }
                    mono[i] = clampShort(sum / channels * 32767f);
                }
            } else {
                java.nio.ShortBuffer sb = buffer.asShortBuffer();
                for (int i = 0; i < frames; i++) {
                    int sum = 0;
                    for (int c = 0; c < channels; c++) {
                        sum += sb.get(i * channels + c);
                    }
                    mono[i] = (short) (sum / channels);
                }
            }
            short[] out = gateAndMix(mono);
            if (isFloat) {
                java.nio.FloatBuffer fb = buffer.asFloatBuffer();
                for (int i = 0; i < frames; i++) {
                    float v = out[i] / 32767f;
                    for (int c = 0; c < channels; c++) {
                        fb.put(i * channels + c, v);
                    }
                }
            } else {
                java.nio.ShortBuffer sb = buffer.asShortBuffer();
                for (int i = 0; i < frames; i++) {
                    for (int c = 0; c < channels; c++) {
                        sb.put(i * channels + c, out[i]);
                    }
                }
            }
            recorderTap(true, out);
        } catch (Throwable ignored) {
            // Never let the audio thread die over one bad frame.
        }
    }

    private void processRender(int numFrames, ByteBuffer buffer) {
        try {
            if (!recorder.active) return;
            int channels = Math.max(1, renderChannels);
            int capacity = buffer.capacity();
            boolean isFloat = numFrames > 0
                && capacity >= numFrames * channels * 4
                && capacity != numFrames * channels * 2;
            int frames = numFrames > 0 ? numFrames
                : capacity / (channels * (isFloat ? 4 : 2));
            if (frames <= 0) return;
            buffer.order(ByteOrder.LITTLE_ENDIAN);
            short[] mono = new short[frames];
            if (isFloat) {
                java.nio.FloatBuffer fb = buffer.asFloatBuffer();
                for (int i = 0; i < frames; i++) {
                    float sum = 0;
                    for (int c = 0; c < channels; c++) {
                        sum += fb.get(i * channels + c);
                    }
                    mono[i] = clampShort(sum / channels * 32767f);
                }
            } else {
                java.nio.ShortBuffer sb = buffer.asShortBuffer();
                for (int i = 0; i < frames; i++) {
                    int sum = 0;
                    for (int c = 0; c < channels; c++) {
                        sum += sb.get(i * channels + c);
                    }
                    mono[i] = (short) (sum / channels);
                }
            }
            recorderTap(false, mono);
        } catch (Throwable ignored) {}
    }

    private static short clampShort(float v) {
        if (v > 32767f) return 32767;
        if (v < -32768f) return -32768;
        return (short) v;
    }

    /**
     * Voice gate + music mix. Returns the frame to encode.
     * Normal members: firm threshold, 350 ms hangover, silence
     * faded out so only speech is sent. Event hosts: lower
     * threshold and 1500 ms hangover so singing, recitation and
     * soft speech are not cut. Music is added after the gate at
     * the host's volume, ducked under speech when ducking is on,
     * and rises back in breaks.
     */
    private short[] gateAndMix(short[] mono) {
        int frames = mono.length;
        double sumSq = 0;
        for (short s : mono) {
            double v = s / 32768.0;
            sumSq += v * v;
        }
        double rms = Math.sqrt(sumSq / Math.max(1, frames));
        long now = System.currentTimeMillis();
        boolean gentle = eventHost || music.playing;
        double threshold = gentle
            ? Math.max(0.006, noiseFloor * 2.0)
            : Math.max(0.014, noiseFloor * 3.5);
        boolean voiceNow = micSeat && !micMuted && !readerMuted
            && !micBlocked && rms > threshold;
        if (voiceNow) {
            lastVoiceAt = now;
        } else if (rms < noiseFloor * 1.5) {
            // Slowly learn the room's quiet level.
            noiseFloor = noiseFloor * 0.98 + rms * 0.02;
            if (noiseFloor < 0.001) noiseFloor = 0.001;
            if (noiseFloor > 0.05) noiseFloor = 0.05;
        }
        long hangover = gentle ? 1500 : 350;
        boolean speaking = micSeat && !micMuted && !readerMuted
            && !micBlocked
            && now - lastVoiceAt <= hangover && lastVoiceAt > 0;
        if (speaking != vadSpeaking) {
            vadSpeaking = speaking;
            final boolean value = speaking;
            main.post(new Runnable() {
                public void run() {
                    if (listener != null) {
                        listener.onSpeakingChanged(value);
                    }
                }
            });
        }
        float gateTarget = speaking ? 1f : 0f;
        float duckTarget = 1f;
        if (music.ducking && (speaking || remoteSpeaking)) {
            duckTarget = 0.25f; // quieter, never near-silent
        }
        boolean musicToRoom = music.playing && !music.paused
            && joined && micSeat && !micBlocked;
        short[] musicFrame = musicToRoom
            ? music.readFrame(frames) : null;
        short[] out = new short[frames];
        // Ducking smoothness (owner order): short smooth fade,
        // asymmetric -- down fast (~60 ms time constant) so
        // speech is never covered, back up a little gentler
        // (~180 ms). Both short, never seconds, no sudden jump.
        // Interpolated
        // across the frame, so music eases down when anyone speaks
        // (own voice or a remote speaker) and eases back up to the
        // exact set volume in breaks -- never a sudden jump.
        float duckStart = duckGain;
        double tau = duckTarget < duckGain ? 0.06 : 0.18;
        double alpha = 1.0 - Math.exp(
            -(frames / (double) SAMPLE_RATE) / tau);
        duckGain += (duckTarget - duckGain) * (float) alpha;
        for (int i = 0; i < frames; i++) {
            // Fast attack so the first syllable is kept, slower
            // release so word endings are not chopped.
            float rate = gateTarget > gateGain ? 0.35f : 0.02f;
            gateGain += (gateTarget - gateGain) * rate;
            // Hard zero outside an open mic: the track may be
            // enabled for music alone, and no voice (or reader
            // speech through the speaker) may ride with it.
            float v = isMicOpen() ? mono[i] * gateGain : 0f;
            if (musicFrame != null) {
                float duck = duckStart + (duckGain - duckStart)
                    * (frames <= 1 ? 1f : i / (float) (frames - 1));
                // Exact set volume: gain = percent/100, times the
                // duck factor only while ducking is on and someone
                // is speaking. Mic mute / reader mute do not touch
                // this mix.
                v += musicFrame[i] * music.volume * duck;
            }
            out[i] = clampShort(v);
        }
        return out;
    }

    // ---------- music (event-granted hosts only; UI enforces) ----------
    private final MusicPlayer music = new MusicPlayer();

    public boolean isMusicPlaying() { return music.playing; }
    public boolean isMusicPaused() { return music.paused; }
    public String musicTitle() { return music.title; }
    public int musicVolumePercent() {
        return Math.round(music.volume * 100f);
    }
    public boolean isMusicDucking() { return music.ducking; }
    public boolean isMusicMonitorOn() { return music.monitorOn; }
    public long musicPositionMs() { return music.positionMs; }
    public long musicDurationMs() { return music.durationMs; }

    public void playMusic(Uri uri, String title) {
        // Owner final order 2026-12-20: music ON. Permission is
        // server-enforced (canMusic) before the UI reaches here.
        // Music mixes into the mic track after the voice gate, so
        // manual mic mute and reader auto-mute never stop it.
        music.start(uri, title);
        applyVoiceGate();
    }
    public void pauseMusic(boolean pause) {
        music.paused = pause;
        applyVoiceGate();
        notifyMusic(pause ? "Music paused."
            : "Music playing in the room.");
    }
    public void stopMusic() {
        music.stop();
        applyVoiceGate();
    }

    /** Spoken host music status: playing/paused, track, about
     *  how much remains, volume, monitor and whether it is
     *  actually being sent to the room. */
    public String musicStatus() {
        if (!music.playing) {
            return "No music playing. Pick a music file and it "
                + "will play to the whole room through your "
                + "mic seat.";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("Music ")
          .append(music.paused ? "paused" : "playing")
          .append(" in the room: ").append(music.title)
          .append(". ");
        if (music.durationMs > 0) {
            long remain = Math.max(0,
                music.durationMs - music.positionMs);
            sb.append("About ").append(remain / 60000)
              .append(" minutes ")
              .append((remain / 1000) % 60)
              .append(" seconds remaining. ");
        }
        sb.append("Volume ").append(musicVolumePercent())
          .append(" percent. Monitor on this phone is ")
          .append(music.monitorOn ? "on" : "off").append(". ");
        sb.append(joined && micSeat && !micBlocked
            && !music.paused
            ? "It is being sent to the room now, even if your "
                + "microphone is muted."
            : "It is not being sent to the room right now: "
                + (!joined ? "you are not joined."
                    : !micSeat ? "take a mic seat first."
                    : micBlocked
                        ? "your mic is blocked by the admin "
                            + "team or the event rule."
                        : "it is paused."));
        return sb.toString();
    }
    public void setMusicVolumePercent(int percent) {
        music.volume = Math.max(0, Math.min(100, percent)) / 100f;
    }
    public void setMusicDucking(boolean ducking) {
        music.ducking = ducking;
    }
    public void setMusicMonitorOn(boolean on) {
        music.monitorOn = on;
    }

    /** Decodes a picked audio file to 48 kHz mono PCM on a thread
     *  and feeds the capture mixer (and an optional local monitor
     *  so the host can hear what the room hears). */
    private final class MusicPlayer {
        volatile boolean playing;
        volatile boolean paused;
        volatile boolean ducking = true;
        volatile boolean monitorOn = true;
        volatile float volume = 0.7f;
        volatile String title = "";
        volatile long positionMs;
        volatile long durationMs;
        private volatile boolean stopFlag;
        // Generation guards a restart race: stop() cannot join
        // the decode thread (it may be blocked in a codec call),
        // so a superseded thread must not revive when the next
        // start clears stopFlag.
        private volatile int generation;
        private Thread decodeThread;
        private Thread monitorThread;
        private final RingBuffer mixRing = new RingBuffer(SAMPLE_RATE * 3);
        private final RingBuffer monitorRing =
            new RingBuffer(SAMPLE_RATE * 3);

        synchronized void start(Uri uri, String name) {
            stop();
            title = name == null || name.isEmpty() ? "Music" : name;
            stopFlag = false;
            paused = false;
            playing = true;
            positionMs = 0;
            durationMs = 0;
            final Uri fileUri = uri;
            final int gen = ++generation;
            decodeThread = new Thread(new Runnable() {
                public void run() { decode(fileUri, gen); }
            }, "bcw-music-decode");
            decodeThread.start();
            monitorThread = new Thread(new Runnable() {
                public void run() { monitorLoop(gen); }
            }, "bcw-music-monitor");
            monitorThread.start();
            notifyMusic("Music playing in the room: " + title);
        }

        synchronized void stop() {
            generation++;
            if (!playing && decodeThread == null) return;
            stopFlag = true;
            playing = false;
            paused = false;
            mixRing.clear();
            monitorRing.clear();
            decodeThread = null;
            monitorThread = null;
        }

        private boolean stopped(int gen) {
            return stopFlag || gen != generation;
        }

        short[] readFrame(int frames) {
            short[] out = new short[frames];
            mixRing.read(out);
            return out;
        }

        private void decode(Uri uri, final int gen) {
            MediaExtractor extractor = new MediaExtractor();
            MediaCodec codec = null;
            try {
                extractor.setDataSource(app, uri, null);
                int trackIndex = -1;
                MediaFormat format = null;
                for (int i = 0; i < extractor.getTrackCount(); i++) {
                    MediaFormat f = extractor.getTrackFormat(i);
                    String mime = f.getString(MediaFormat.KEY_MIME);
                    if (mime != null && mime.startsWith("audio/")) {
                        trackIndex = i;
                        format = f;
                        break;
                    }
                }
                if (trackIndex < 0 || format == null) {
                    notifyMusic("That file has no audio track. "
                        + "Please pick a music or audio file.");
                    playing = false;
                    return;
                }
                extractor.selectTrack(trackIndex);
                if (format.containsKey(MediaFormat.KEY_DURATION)) {
                    durationMs = format.getLong(
                        MediaFormat.KEY_DURATION) / 1000;
                }
                String mime = format.getString(MediaFormat.KEY_MIME);
                codec = MediaCodec.createDecoderByType(mime);
                codec.configure(format, null, null, 0);
                codec.start();
                MediaCodec.BufferInfo info =
                    new MediaCodec.BufferInfo();
                boolean inputDone = false;
                boolean outputDone = false;
                int outRate = SAMPLE_RATE;
                int outChannels = 1;
                boolean outFloat = false;
                Resampler resampler = new Resampler();
                while (!stopped(gen) && !outputDone) {
                    if (paused) {
                        Thread.sleep(80);
                        continue;
                    }
                    if (!inputDone) {
                        int inIndex = codec.dequeueInputBuffer(10000);
                        if (inIndex >= 0) {
                            ByteBuffer in =
                                codec.getInputBuffer(inIndex);
                            int size = extractor.readSampleData(in, 0);
                            if (size < 0) {
                                codec.queueInputBuffer(inIndex, 0, 0,
                                    0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                                inputDone = true;
                            } else {
                                codec.queueInputBuffer(inIndex, 0, size,
                                    extractor.getSampleTime(), 0);
                                positionMs =
                                    extractor.getSampleTime() / 1000;
                                extractor.advance();
                            }
                        }
                    }
                    int outIndex = codec.dequeueOutputBuffer(info, 10000);
                    if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        MediaFormat outFormat = codec.getOutputFormat();
                        outRate = outFormat.getInteger(
                            MediaFormat.KEY_SAMPLE_RATE);
                        outChannels = outFormat.getInteger(
                            MediaFormat.KEY_CHANNEL_COUNT);
                        outFloat = Build.VERSION.SDK_INT >= 24
                            && outFormat.containsKey(
                                MediaFormat.KEY_PCM_ENCODING)
                            && outFormat.getInteger(
                                MediaFormat.KEY_PCM_ENCODING)
                                == AudioFormat.ENCODING_PCM_FLOAT;
                    } else if (outIndex >= 0) {
                        ByteBuffer out = codec.getOutputBuffer(outIndex);
                        out.order(ByteOrder.LITTLE_ENDIAN);
                        int bytesPerSample = outFloat ? 4 : 2;
                        int frames = info.size
                            / (bytesPerSample * outChannels);
                        short[] mono = new short[frames];
                        if (outFloat) {
                            java.nio.FloatBuffer fb = out.asFloatBuffer();
                            for (int i = 0; i < frames; i++) {
                                float sum = 0;
                                for (int c = 0; c < outChannels; c++) {
                                    sum += fb.get(i * outChannels + c);
                                }
                                mono[i] = clampShort(
                                    sum / outChannels * 32767f);
                            }
                        } else {
                            java.nio.ShortBuffer sb = out.asShortBuffer();
                            for (int i = 0; i < frames; i++) {
                                int sum = 0;
                                for (int c = 0; c < outChannels; c++) {
                                    sum += sb.get(i * outChannels + c);
                                }
                                mono[i] = (short) (sum / outChannels);
                            }
                        }
                        short[] resampled = resampler.convert(
                            mono, outRate, SAMPLE_RATE);
                        // Pace decoding by the monitor ring,
                        // which the monitor thread drains in
                        // real time. Blocking on mixRing instead
                        // deadlocked once it filled, because
                        // the capture mixer that reads it is
                        // paused with the crash-suspect tap:
                        // decode stuck, music never finished,
                        // threads stayed alive. mixRing keeps
                        // the newest frames for that mixer when
                        // it returns; pause blocks here (the
                        // monitor stops draining) instead of
                        // discarding decoded audio.
                        mixRing.writeDrop(resampled);
                        monitorRing.writeBlocking(resampled,
                            new RingBuffer.StopCheck() {
                                public boolean stopped() {
                                    return MusicPlayer.this.stopped(gen);
                                }
                            });
                        codec.releaseOutputBuffer(outIndex, false);
                        if ((info.flags
                                & MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                != 0) {
                            outputDone = true;
                        }
                    }
                }
                if (!stopped(gen)) {
                    // Let the monitor drain what is buffered.
                    long waitUntil = System.currentTimeMillis() + 3500;
                    while (!stopped(gen) && monitorRing.size() > 0
                            && System.currentTimeMillis() < waitUntil) {
                        Thread.sleep(100);
                    }
                    if (!stopped(gen)) {
                        playing = false;
                        notifyMusic("Music finished: " + title);
                    }
                }
            } catch (Exception e) {
                if (!stopped(gen)) {
                    playing = false;
                    notifyMusic("Music could not play. "
                        + plainError(e));
                }
            } finally {
                try { if (codec != null) codec.stop(); }
                catch (Exception ignored) {}
                try { if (codec != null) codec.release(); }
                catch (Exception ignored) {}
                extractor.release();
            }
        }

        private void monitorLoop(int gen) {
            AudioTrack track = null;
            try {
                int minBuffer = AudioTrack.getMinBufferSize(SAMPLE_RATE,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT);
                AudioAttributes attrs = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build();
                AudioFormat format = new AudioFormat.Builder()
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build();
                track = new AudioTrack(attrs, format,
                    Math.max(minBuffer, SAMPLE_RATE),
                    AudioTrack.MODE_STREAM,
                    AudioManager.AUDIO_SESSION_ID_GENERATE);
                track.play();
                short[] frame = new short[FRAME];
                while (!stopped(gen) && playing) {
                    if (paused) {
                        // Do not drain while paused: reading
                        // here would throw the paused music
                        // away and unblock the decoder.
                        Thread.sleep(50);
                        continue;
                    }
                    monitorRing.read(frame);
                    if (monitorOn) {
                        short[] scaled = new short[FRAME];
                        // Same gain as the room mix, so what the host hears
                        // locally matches what is sent (no hidden 0.9 cut).
                        float gain = volume * duckGain;
                        for (int i = 0; i < FRAME; i++) {
                            scaled[i] = clampShort(frame[i] * gain);
                        }
                        track.write(scaled, 0, FRAME);
                    } else {
                        Thread.sleep(10);
                    }
                }
            } catch (Exception ignored) {
            } finally {
                try {
                    if (track != null) {
                        track.stop();
                        track.release();
                    }
                } catch (Exception ignored) {}
            }
        }
    }

    /** Simple linear resampler with carried phase. */
    private static final class Resampler {
        private double phase;
        private short last;
        short[] convert(short[] in, int fromRate, int toRate) {
            if (fromRate == toRate || in.length == 0) return in;
            double step = (double) fromRate / toRate;
            int outLen = (int) ((in.length - phase) / step);
            if (outLen <= 0) {
                phase -= in.length;
                if (in.length > 0) last = in[in.length - 1];
                return new short[0];
            }
            short[] out = new short[outLen];
            for (int i = 0; i < outLen; i++) {
                double pos = phase + i * step;
                int idx = (int) pos;
                double frac = pos - idx;
                short a = idx <= 0 ? last : in[Math.min(idx, in.length - 1)];
                short b = in[Math.min(idx + 1, in.length - 1)];
                out[i] = clampShort((float) (a + (b - a) * frac));
            }
            phase = phase + outLen * step - in.length;
            last = in[in.length - 1];
            return out;
        }
    }

    private static final class RingBuffer {
        interface StopCheck { boolean stopped(); }
        private final short[] data;
        private int head;
        private int count;
        RingBuffer(int capacity) { data = new short[capacity]; }
        synchronized int size() { return count; }
        synchronized void clear() {
            head = 0;
            count = 0;
            notifyAll();
        }
        synchronized void read(short[] out) {
            for (int i = 0; i < out.length; i++) {
                if (count > 0) {
                    out[i] = data[head];
                    head = (head + 1) % data.length;
                    count--;
                } else {
                    out[i] = 0;
                }
            }
            notifyAll();
        }
        void writeBlocking(short[] in, StopCheck stop) {
            int offset = 0;
            while (offset < in.length && !stop.stopped()) {
                synchronized (this) {
                    int free = data.length - count;
                    if (free == 0) {
                        try { wait(50); } catch (InterruptedException e) {
                            return;
                        }
                        continue;
                    }
                    int n = Math.min(free, in.length - offset);
                    int tail = (head + count) % data.length;
                    for (int i = 0; i < n; i++) {
                        data[(tail + i) % data.length] = in[offset + i];
                    }
                    count += n;
                    offset += n;
                }
            }
        }
        synchronized void writeDrop(short[] in) {
            for (short s : in) {
                if (count == data.length) {
                    head = (head + 1) % data.length;
                    count--;
                }
                data[(head + count) % data.length] = s;
                count++;
            }
        }
    }

    // ---------- recording (BCW Admin phone only) ----------
    private final Recorder recorder = new Recorder();

    public boolean isRecording() { return recorder.active; }
    public File recordingFile() { return recorder.file; }
    public long recordingStartedAt() { return recorder.startedAt; }

    public File recordingsDir() { return recordingsDir(app); }
    public File recordingsDir(Context ctx) {
        File base = ctx == null ? null
            : ctx.getExternalFilesDir(null);
        if (base == null && ctx != null) base = ctx.getFilesDir();
        File dir = new File(base, "voice-room-recordings");
        dir.mkdirs();
        return dir;
    }

    /** Start recording the room mix to a file on this phone.
     *  Returns the file, or null with the reason announced. */
    public File startRecording() {
        return recorder.start();
    }
    /** Stop and finish the file. Returns it (may be null). */
    public File stopRecording(boolean announce) {
        return recorder.stop(announce);
    }

    private void recorderTap(boolean capture, short[] frame) {
        if (!recorder.active) return;
        // Normalise to exactly one 10 ms frame for the mixer.
        short[] copy = new short[FRAME];
        System.arraycopy(frame, 0, copy, 0,
            Math.min(FRAME, frame.length));
        ArrayBlockingQueue<short[]> queue =
            capture ? recorder.captureQueue : recorder.renderQueue;
        if (!queue.offer(copy)) {
            queue.poll();
            queue.offer(copy);
        }
    }

    /**
     * Mixes capture (own mic + music, as sent) and render
     * (everyone else, as heard) into an AAC .m4a on this phone.
     * A 10 ms mixer thread writes silence for whichever side is
     * quiet, so the file keeps real time even when the admin is
     * only listening. Falls back to WAV if the AAC encoder is
     * unavailable. The file never leaves the phone unless the
     * admin shares or saves it.
     */
    private final class Recorder {
        volatile boolean active;
        volatile File file;
        volatile long startedAt;
        final ArrayBlockingQueue<short[]> captureQueue =
            new ArrayBlockingQueue<short[]>(200);
        final ArrayBlockingQueue<short[]> renderQueue =
            new ArrayBlockingQueue<short[]>(200);
        private Thread thread;
        private volatile boolean stopFlag;

        synchronized File start() {
            if (active) return file;
            if (app == null) return null;
            String stamp = new SimpleDateFormat(
                "yyyy-MM-dd-HHmm", Locale.ENGLISH).format(new Date());
            file = new File(recordingsDir(),
                "bcw-voice-room-" + stamp + ".m4a");
            captureQueue.clear();
            renderQueue.clear();
            stopFlag = false;
            active = true;
            startedAt = System.currentTimeMillis();
            thread = new Thread(new Runnable() {
                public void run() { runMixer(); }
            }, "bcw-room-recorder");
            thread.start();
            return file;
        }

        synchronized File stop(boolean announce) {
            if (!active) return file;
            stopFlag = true;
            active = false;
            Thread t = thread;
            thread = null;
            if (t != null) {
                try { t.join(5000); } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            if (announce && file != null) {
                notifyConnection("Recording saved on this phone: "
                    + file.getName());
            }
            return file;
        }

        private void runMixer() {
            MediaCodec encoder = null;
            MediaMuxer muxer = null;
            FileOutputStream wavOut = null;
            boolean muxerStarted = false;
            int trackIndex = -1;
            long ptsUs = 0;
            try {
                try {
                    MediaFormat format = MediaFormat.createAudioFormat(
                        MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, 1);
                    // 48 kbps mono AAC: speech/music quality
                    // preserved, recording file a quarter
                    // smaller than 64 kbps (owner 2026-12-29:
                    // minimise data/recording size, quality
                    // preserved; Voice Room + Live Studio
                    // share the same 1000 GB).
                    format.setInteger(MediaFormat.KEY_BIT_RATE, 48000);
                    format.setInteger(MediaFormat.KEY_AAC_PROFILE,
                        android.media.MediaCodecInfo.CodecProfileLevel
                            .AACObjectLC);
                    format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE,
                        FRAME * 4);
                    encoder = MediaCodec.createEncoderByType(
                        MediaFormat.MIMETYPE_AUDIO_AAC);
                    encoder.configure(format, null, null,
                        MediaCodec.CONFIGURE_FLAG_ENCODE);
                    encoder.start();
                    muxer = new MediaMuxer(file.getAbsolutePath(),
                        MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
                } catch (Exception e) {
                    // WAV fallback: same mix, bigger file.
                    try { if (encoder != null) encoder.release(); }
                    catch (Exception ignored) {}
                    encoder = null;
                    muxer = null;
                    file = new File(file.getParentFile(),
                        file.getName().replace(".m4a", ".wav"));
                    wavOut = new FileOutputStream(file);
                    wavOut.write(new byte[44]); // header patched later
                }
                MediaCodec.BufferInfo info =
                    new MediaCodec.BufferInfo();
                long wavBytes = 0;
                while (!stopFlag) {
                    long frameStart = System.currentTimeMillis();
                    short[] capture = captureQueue.poll();
                    short[] render = renderQueue.poll();
                    short[] mix = new short[FRAME];
                    for (int i = 0; i < FRAME; i++) {
                        int v = (capture == null ? 0 : capture[i])
                            + (render == null ? 0 : render[i]);
                        mix[i] = clampShort(v * 0.9f);
                    }
                    if (wavOut != null) {
                        byte[] bytes = new byte[FRAME * 2];
                        for (int i = 0; i < FRAME; i++) {
                            bytes[i * 2] = (byte) (mix[i] & 0xff);
                            bytes[i * 2 + 1] =
                                (byte) ((mix[i] >> 8) & 0xff);
                        }
                        wavOut.write(bytes);
                        wavBytes += bytes.length;
                    } else {
                        int inIndex = encoder.dequeueInputBuffer(10000);
                        if (inIndex >= 0) {
                            ByteBuffer in =
                                encoder.getInputBuffer(inIndex);
                            in.clear();
                            in.order(ByteOrder.LITTLE_ENDIAN);
                            in.asShortBuffer().put(mix);
                            encoder.queueInputBuffer(inIndex, 0,
                                FRAME * 2, ptsUs, 0);
                            ptsUs += 10000;
                        }
                        int outIndex;
                        while ((outIndex = encoder
                                .dequeueOutputBuffer(info, 0)) >= 0
                                || outIndex == MediaCodec
                                    .INFO_OUTPUT_FORMAT_CHANGED) {
                            if (outIndex == MediaCodec
                                    .INFO_OUTPUT_FORMAT_CHANGED) {
                                trackIndex = muxer.addTrack(
                                    encoder.getOutputFormat());
                                muxer.start();
                                muxerStarted = true;
                                continue;
                            }
                            ByteBuffer out =
                                encoder.getOutputBuffer(outIndex);
                            if (muxerStarted && info.size > 0) {
                                out.position(info.offset);
                                out.limit(info.offset + info.size);
                                muxer.writeSampleData(
                                    trackIndex, out, info);
                            }
                            encoder.releaseOutputBuffer(outIndex, false);
                        }
                    }
                    long elapsed =
                        System.currentTimeMillis() - frameStart;
                    if (elapsed < 10) Thread.sleep(10 - elapsed);
                }
                if (encoder != null) {
                    int inIndex = encoder.dequeueInputBuffer(10000);
                    if (inIndex >= 0) {
                        encoder.queueInputBuffer(inIndex, 0, 0, ptsUs,
                            MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                    }
                    boolean done = false;
                    while (!done) {
                        int outIndex = encoder.dequeueOutputBuffer(
                            info, 10000);
                        if (outIndex == MediaCodec
                                .INFO_OUTPUT_FORMAT_CHANGED) {
                            if (!muxerStarted) {
                                trackIndex = muxer.addTrack(
                                    encoder.getOutputFormat());
                                muxer.start();
                                muxerStarted = true;
                            }
                        } else if (outIndex >= 0) {
                            ByteBuffer out =
                                encoder.getOutputBuffer(outIndex);
                            if (muxerStarted && info.size > 0) {
                                out.position(info.offset);
                                out.limit(info.offset + info.size);
                                muxer.writeSampleData(
                                    trackIndex, out, info);
                            }
                            encoder.releaseOutputBuffer(outIndex, false);
                            if ((info.flags & MediaCodec
                                    .BUFFER_FLAG_END_OF_STREAM) != 0) {
                                done = true;
                            }
                        } else {
                            done = true;
                        }
                    }
                }
                if (wavOut != null) {
                    wavOut.close();
                    patchWavHeader(file, wavBytes);
                }
            } catch (Exception e) {
                notifyConnection("Recording stopped with a problem. "
                    + plainError(e));
            } finally {
                try { if (encoder != null) encoder.stop(); }
                catch (Exception ignored) {}
                try { if (encoder != null) encoder.release(); }
                catch (Exception ignored) {}
                try {
                    if (muxer != null) {
                        if (muxerStarted) muxer.stop();
                        muxer.release();
                    }
                } catch (Exception ignored) {}
                try { if (wavOut != null) wavOut.close(); }
                catch (Exception ignored) {}
                active = false;
            }
        }

        private void patchWavHeader(File wav, long dataBytes)
                throws Exception {
            java.io.RandomAccessFile raf =
                new java.io.RandomAccessFile(wav, "rw");
            try {
                ByteBuffer header = ByteBuffer.allocate(44);
                header.order(ByteOrder.LITTLE_ENDIAN);
                header.put("RIFF".getBytes("US-ASCII"));
                header.putInt((int) (36 + dataBytes));
                header.put("WAVE".getBytes("US-ASCII"));
                header.put("fmt ".getBytes("US-ASCII"));
                header.putInt(16);
                header.putShort((short) 1); // PCM
                header.putShort((short) 1); // mono
                header.putInt(SAMPLE_RATE);
                header.putInt(SAMPLE_RATE * 2);
                header.putShort((short) 2);
                header.putShort((short) 16);
                header.put("data".getBytes("US-ASCII"));
                header.putInt((int) dataBytes);
                raf.seek(0);
                raf.write(header.array());
            } finally {
                raf.close();
            }
        }
    }
}
