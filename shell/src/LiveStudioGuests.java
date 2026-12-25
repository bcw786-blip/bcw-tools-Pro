package __PACKAGE__;

import android.content.Context;
import android.graphics.Bitmap;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.Handler;
import android.os.Looper;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;
import org.webrtc.AudioSource;
import org.webrtc.AudioTrackSink;
import org.webrtc.Camera2Enumerator;
import org.webrtc.CameraVideoCapturer;
import org.webrtc.DataChannel;
import org.webrtc.DefaultVideoDecoderFactory;
import org.webrtc.DefaultVideoEncoderFactory;
import org.webrtc.EglBase;
import org.webrtc.IceCandidate;
import org.webrtc.MediaConstraints;
import org.webrtc.MediaStream;
import org.webrtc.MediaStreamTrack;
import org.webrtc.PeerConnection;
import org.webrtc.PeerConnectionFactory;
import org.webrtc.RtpReceiver;
import org.webrtc.RtpSender;
import org.webrtc.RtpTransceiver;
import org.webrtc.SdpObserver;
import org.webrtc.SessionDescription;
import org.webrtc.SurfaceTextureHelper;
import org.webrtc.VideoFrame;
import org.webrtc.VideoSink;
import org.webrtc.VideoSource;
import org.webrtc.VideoTrack;
import org.webrtc.audio.JavaAudioDeviceModule;

/**
 * BCW Live Studio guests: 3-4 invited people join the host's
 * stream with microphone and optional camera, mixed into the
 * ONE outgoing stream on the host phone.
 *
 * Each programme gets its OWN private guest session/room,
 * created by the host for that stream and closed with it. This
 * is NOT the public main Live Voice Room: nobody can wander in,
 * entry is only by BCW invitation to an approved BCW member,
 * waiting guests are invisible and inaudible until admitted.
 *
 * Transport is the same Cloudflare account / Realtime SFU +
 * TURN the Live Voice Room already uses (shared first
 * 1000 GB/month free egress across both), proxied by the BCW
 * backend so no SFU keys reach the phone. BCW hosting carries
 * only signalling, permissions and session state (small JSON);
 * all guest media goes through the SFU/TURN, never through BCW
 * hosting, and the host's outgoing stream goes phone ->
 * platform directly. First 1000 GB/month shared free, then
 * about $0.05/GB egress (owner-verified 2026-12-25); audio-first
 * defaults, guest caps and a monthly usage guard keep cost near
 * zero: one audio guest is ~32 kbps, so an hour with 3 audio
 * guests is roughly 0.1 GB of SFU egress; one 360p camera guest
 * adds roughly 0.2 GB/hour. Only capacity actually phone-tested
 * may be claimed; this code enforces caps but proves nothing
 * about a given phone until tested.
 *
 * Backend contract (parent/backend worker implements; shapes
 * mirror backend/src/voiceroom.js):
 *   POST /api/live-studio/guests/host/start
 *     {maxGuests, guestVideoAllowed, guestVideoHeight,
 *      usageGuardGb}
 *     -> {sessionId, iceServers,
 *         usage:{monthGb, guardGb, blocked}}
 *   POST /api/live-studio/guests/host/state {sessionId}
 *     -> {guests:[{guestId,name,state:waiting|admitted|removed,
 *         micOn,cameraOn,publisherUserId,rtcSessionId,
 *         tracks:[{kind,trackName}]}], usage:{...}}
 *   POST /api/live-studio/guests/host/admit {sessionId,guestId}
 *   POST /api/live-studio/guests/host/mute
 *     {sessionId,guestId,muted}
 *   POST /api/live-studio/guests/host/remove {sessionId,guestId}
 *   POST /api/live-studio/guests/host/invite
 *     {sessionId,memberName}   (BCW member invite by name)
 *   POST /api/live-studio/guests/host/end {sessionId}
 *   GET  /api/live-studio/guests/invites/mine
 *   POST /api/live-studio/guests/invites/accept
 *     {inviteId,camera} -> {rtcSessionId,guestId,guestToken,
 *         iceServers,state:waiting,hostName,programmeName,
 *         videoAllowed,videoHeight}
 *   POST /api/live-studio/guests/guest/state {guestToken}
 *     -> {state,mutedByHost,publishers:[{publisherUserId,
 *         rtcSessionId,tracks:[{kind,trackName}]}]}
 *   POST /api/live-studio/guests/guest/leave {guestToken}
 *   POST /api/live-studio/guests/rtc/publish|subscribe|
 *        renegotiate|tracks/close   (same shapes as voice room;
 *        track kinds: host-mic, guest-mic, guest-cam)
 * Server must enforce: only an invited approved BCW member can
 * accept (no external link, no join code); only admitted
 * guests' tracks can be subscribed;
 * guest token scoped to its session; admitted count <= maxGuests
 * (hard cap 4); usage accounting stops NEW guest sessions at
 * the guard (never kills a running stream); rate-limit joins.
 *
 * Separate feature control (owner order): guests default Hidden
 * for ordinary members, Owner+Admin testing, For testers Off.
 * FEATURE_KEY_GUESTS below is for the parent to register.
 *
 * Echo: guest mics use WebRTC echo cancellation/noise
 * suppression; the host hears guests on a separate monitor
 * volume. Headphones for host and guests are strongly advised
 * and the UI says so; without them the host mic can pick up
 * guest voices from the speaker.
 *
 * Battery: polling and WebRTC exist only while a guest session
 * is open. Nothing runs when the studio is closed.
 */
public final class LiveStudioGuests {

    public static final String FEATURE_KEY_GUESTS =
        "live-studio-guests";
    public static final String FEATURE_LABEL_GUESTS =
        "Live Studio guests";
    public static final int HARD_MAX_GUESTS = 4;
    public static final int MAX_CAMERA_GUESTS = 2;

    private static final LiveStudioGuests INSTANCE =
        new LiveStudioGuests();
    public static LiveStudioGuests get() { return INSTANCE; }
    private LiveStudioGuests() {}

    public interface Listener {
        void onGuestsChanged();
        void onStatus(String message);
        void onError(String message);
    }

    public static final class Guest {
        public String guestId = "";
        public String name = "Guest";
        public String state = "waiting"; // waiting|admitted|removed
        public boolean micOn;
        public boolean cameraOn;
        public boolean mutedByHost;
        public int volume = 100;         // host-side, percent
        public String publisherUserId = "";
        public String rtcSessionId = "";
        public final LiveStudioEngine.PcmRing pcm =
            new LiveStudioEngine.PcmRing();
        public volatile Bitmap latestFrame;
        public volatile long latestFrameMs;
        public volatile int peakPct;
    }

    private Context app;
    private Listener listener;
    private final Handler mainHandler =
        new Handler(Looper.getMainLooper());
    private final ExecutorService signalQueue =
        Executors.newSingleThreadExecutor();

    private volatile boolean hostMode;
    private volatile boolean sessionOpen;
    private volatile String sessionId = "";      // host session
    private volatile String rtcSessionId = "";   // my SFU session
    private volatile boolean myCameraOn;
    private volatile String programmeName = "";
    private volatile String guestToken = "";
    private volatile String myGuestId = "";
    private volatile String myState = "";        // guest: waiting...
    private volatile boolean mutedByHost;
    private volatile boolean selfMuted;
    private volatile String hostName = "";
    private volatile double usageMonthGb = -1;
    private volatile int usageGuardGb = 800;
    private volatile long sessionStartedMs;
    private volatile int maxGuests = 3;
    private volatile boolean videoAllowed;
    private volatile int videoHeight = 360;
    private volatile boolean guestsHearHost = true;
    private volatile int monitorVolume = 60;

    /** A BCW invitation addressed to me (invites/mine), or one
     *  I sent as host (host/state invites). */
    public static final class Invite {
        public String inviteId = "";
        public String memberName = "";
        public String hostName = "";
        public String status = "";
        public boolean videoAllowed;
        public int videoHeight = 360;
    }

    private volatile java.util.List<Invite> myInvites =
        new ArrayList<Invite>();
    private volatile java.util.List<Invite> sentInvites =
        new ArrayList<Invite>();

    public java.util.List<Invite> myInvites() { return myInvites; }
    public java.util.List<Invite> sentInvites() {
        return sentInvites;
    }

    private final Map<String, Guest> guests =
        new java.util.concurrent.ConcurrentHashMap<String, Guest>();
    private final Set<String> pulledTracks = new HashSet<String>();

    private PeerConnectionFactory factory;
    private JavaAudioDeviceModule adm;
    private EglBase eglBase;
    private PeerConnection pc;
    private AudioSource audioSource;
    private org.webrtc.AudioTrack localAudioTrack;
    private VideoSource videoSource;
    private VideoTrack localVideoTrack;
    private CameraVideoCapturer capturer;
    private SurfaceTextureHelper surfaceHelper;
    private RtpTransceiver micTransceiver;
    private RtpTransceiver camTransceiver;
    private boolean published;
    private CountDownLatch iceLatch;

    private Thread pollThread;
    private volatile boolean polling;
    private AudioTrack monitorTrack;
    private Thread monitorThread;
    private volatile boolean monitorRunning;

    public void setListener(Listener l) { listener = l; }
    public boolean isSessionOpen() { return sessionOpen; }
    public boolean isHostMode() { return hostMode; }
    public boolean isMyCameraOn() { return myCameraOn; }
    public boolean isVideoAllowed() { return videoAllowed; }
    public boolean hasCameraTrack() {
        return localVideoTrack != null;
    }
    public String programmeName() {
        return programmeName.isEmpty()
            ? hostName + " programme" : programmeName;
    }
    public String myState() { return myState; }
    public boolean isMutedByHost() { return mutedByHost; }
    public boolean isSelfMuted() { return selfMuted; }
    public String hostName() { return hostName; }
    public double usageMonthGb() { return usageMonthGb; }
    public int usageGuardGb() { return usageGuardGb; }
    public int maxGuests() { return maxGuests; }

    public List<Guest> guestList() {
        List<Guest> list = new ArrayList<Guest>(guests.values());
        java.util.Collections.sort(list,
            new java.util.Comparator<Guest>() {
                public int compare(Guest a, Guest b) {
                    return a.name.compareToIgnoreCase(b.name);
                }
            });
        return list;
    }

    public Guest guestById(String guestId) {
        return guests.get(guestId);
    }

    public int admittedCount() {
        int n = 0;
        for (Guest g : guests.values()) {
            if ("admitted".equals(g.state)) n++;
        }
        return n;
    }

    private void status(final String msg) {
        if (listener != null) {
            mainHandler.post(new Runnable() {
                public void run() {
                    if (listener != null) listener.onStatus(msg);
                }
            });
        }
    }

    private void error(final String msg) {
        if (listener != null) {
            mainHandler.post(new Runnable() {
                public void run() {
                    if (listener != null) listener.onError(msg);
                }
            });
        }
    }

    private void changed() {
        if (listener != null) {
            mainHandler.post(new Runnable() {
                public void run() {
                    if (listener != null) {
                        listener.onGuestsChanged();
                    }
                }
            });
        }
    }

    /** Refresh shared usage estimate + stored guard from the
     *  server (POST /guests/usage). Safe to call when the
     *  Guests screen opens; result via onGuestsChanged. */
    public void fetchUsage(final MainActivity act) {
        app = act.getApplicationContext();
        signalQueue.execute(new Runnable() {
            public void run() {
                try {
                    JSONObject data = ApiClient.request(app,
                        "POST", "/api/live-studio/guests/usage",
                        new JSONObject(), true, 20000);
                    JSONObject usage = data.optJSONObject("usage");
                    if (usage != null) {
                        usageMonthGb = usage.optDouble("monthGb",
                            usageMonthGb);
                        usageGuardGb = usage.optInt("guardGb",
                            usageGuardGb);
                    }
                    changed();
                } catch (Exception ignored) {
                    // Feature may be Hidden for this member;
                    // estimates still show.
                }
            }
        });
    }

    /** My pending BCW guest invitations (GET invites/mine). */
    public void fetchMyInvites(final MainActivity act) {
        app = act.getApplicationContext();
        signalQueue.execute(new Runnable() {
            public void run() {
                try {
                    JSONObject data = ApiClient.request(app,
                        "GET",
                        "/api/live-studio/guests/invites/mine",
                        null, true, 20000);
                    JSONArray arr = data.optJSONArray("invites");
                    java.util.List<Invite> list =
                        new ArrayList<Invite>();
                    if (arr != null) {
                        for (int i = 0; i < arr.length(); i++) {
                            JSONObject o = arr.optJSONObject(i);
                            if (o == null) continue;
                            Invite inv = new Invite();
                            inv.inviteId = o.optString(
                                "inviteId", "");
                            inv.hostName = o.optString(
                                "hostName", "Host");
                            inv.memberName = o.optString(
                                "memberName", "");
                            inv.status = o.optString("status",
                                "invited");
                            inv.videoAllowed = o.optBoolean(
                                "videoAllowed", false);
                            inv.videoHeight = o.optInt(
                                "videoHeight", 360);
                            list.add(inv);
                        }
                    }
                    myInvites = list;
                    changed();
                } catch (Exception ignored) {}
            }
        });
    }

    /** Accept a BCW invitation (POST invites/accept). The
     *  invitation itself authorises the simple guest screen,
     *  even while Live Studio is Hidden for ordinary members. */
    public void guestAcceptInvite(final MainActivity act,
            final String inviteId, final String name,
            final boolean camera) {
        if (sessionOpen) {
            status("Already in a guest session.");
            return;
        }
        app = act.getApplicationContext();
        signalQueue.execute(new Runnable() {
            public void run() {
                try {
                    JSONObject body = new JSONObject();
                    body.put("inviteId", inviteId);
                    body.put("name", name.trim());
                    body.put("camera", camera);
                    JSONObject data = ApiClient.request(app,
                        "POST",
                        "/api/live-studio/guests/invites/accept",
                        body, true, 30000);
                    handleJoinResponse(data, camera);
                } catch (Exception e) {
                    error("Invitation could not be accepted: "
                        + plainError(e));
                }
            }
        });
    }

    public void guestDeclineInvite(final MainActivity act,
                                   final String inviteId) {
        app = act.getApplicationContext();
        signalQueue.execute(new Runnable() {
            public void run() {
                try {
                    JSONObject body = new JSONObject();
                    body.put("inviteId", inviteId);
                    ApiClient.request(app, "POST",
                        "/api/live-studio/guests/invites/decline",
                        body, true, 20000);
                    java.util.List<Invite> list =
                        new ArrayList<Invite>(myInvites);
                    for (int i = list.size() - 1; i >= 0; i--) {
                        if (inviteId.equals(
                                list.get(i).inviteId)) {
                            list.remove(i);
                        }
                    }
                    myInvites = list;
                    status("Invitation declined.");
                    changed();
                } catch (Exception e) {
                    error("Invitation could not be declined: "
                        + plainError(e));
                }
            }
        });
    }

    /** Shared join/accept response handling. Runs on the
     *  signalling thread. */
    private void handleJoinResponse(JSONObject data,
                                    boolean camera) {
        rtcSessionId = data.optString("rtcSessionId", "");
        myGuestId = data.optString("guestId", "");
        guestToken = data.optString("guestToken", "");
        myState = data.optString("state", "waiting");
        hostName = data.optString("hostName", "Host");
        programmeName = data.optString("programmeName",
            hostName + " programme");
        videoAllowed = data.optBoolean("videoAllowed", false);
        videoHeight = data.optInt("videoHeight", 360);
        boolean cameraOn = data.optBoolean("cameraOn",
            camera && videoAllowed);
        myCameraOn = cameraOn;
        hostMode = false;
        sessionOpen = true;
        sessionStartedMs = System.currentTimeMillis();
        String err = openPeerConnection(data);
        if (!err.isEmpty()) {
            error(err);
            sessionOpen = false;
            return;
        }
        publishLocal(cameraOn);
        startPolling();
        status("admitted".equals(myState)
            ? "You are admitted to " + hostName
                + "'s stream. Your mic is open."
            : "You are in the waiting area for " + hostName
                + "'s stream. The host must admit you before "
                + "anyone hears you. Headphones are strongly "
                + "advised.");
        changed();
    }

    // ------------------------------------------------ host side
    /** Host opens a guest session. Blocking network on a
     *  background thread; result via listener. */
    public void hostStart(final MainActivity act,
            final LiveStudioStore.Settings settings) {
        if (sessionOpen) {
            status("Guest session is already open. Invite BCW "
                + "members by name from Guests.");
            return;
        }
        app = act.getApplicationContext();
        maxGuests = Math.max(1, Math.min(HARD_MAX_GUESTS,
            settings.maxGuests));
        videoAllowed = settings.guestVideoAllowed;
        videoHeight = settings.guestVideoHeight;
        guestsHearHost = settings.guestsHearHost;
        monitorVolume = settings.guestMonitorVolume;
        usageGuardGb = settings.usageGuardGb;
        signalQueue.execute(new Runnable() {
            public void run() {
                try {
                    JSONObject body = new JSONObject();
                    body.put("maxGuests", maxGuests);
                    body.put("guestVideoAllowed", videoAllowed);
                    body.put("guestVideoHeight", videoHeight);
                    body.put("usageGuardGb", usageGuardGb);
                    JSONObject data = ApiClient.request(app, "POST",
                        "/api/live-studio/guests/host/start",
                        body, true, 30000);
                    JSONObject usage = data.optJSONObject("usage");
                    if (usage != null) {
                        usageMonthGb = usage.optDouble("monthGb",
                            -1);
                        if (usage.optBoolean("blocked", false)) {
                            error("Guest sessions are paused: this "
                                + "month's shared usage guard of "
                                + usageGuardGb + " gigabytes is "
                                + "reached. Your own stream still "
                                + "works without guests.");
                            return;
                        }
                    }
                    sessionId = data.optString("sessionId", "");
                    rtcSessionId = data.optString("rtcSessionId",
                        sessionId);
                    hostMode = true;
                    sessionOpen = true;
                    sessionStartedMs = System.currentTimeMillis();
                    String err = openPeerConnection(data);
                    if (!err.isEmpty()) {
                        error(err);
                        sessionOpen = false;
                        return;
                    }
                    if (guestsHearHost) publishLocal(false);
                    startPolling();
                    startMonitor();
                    status("Guest session open. Invite BCW "
                        + "members by name. Guests wait until you "
                        + "admit them. Nothing of theirs is in "
                        + "your stream before that.");
                    changed();
                } catch (Exception e) {
                    error("Guest session could not open: "
                        + plainError(e));
                }
            }
        });
    }

    public void hostAdmit(final String guestId) {
        Guest g = guests.get(guestId);
        if (g == null) return;
        if (admittedCount() >= maxGuests) {
            error("Guest limit reached: " + maxGuests
                + " admitted. Remove someone first, or raise "
                + "the limit in guest settings (maximum "
                + HARD_MAX_GUESTS + ").");
            return;
        }
        if (g.cameraOn && cameraGuestCount() >= MAX_CAMERA_GUESTS) {
            error("Camera guest limit reached: "
                + MAX_CAMERA_GUESTS + " cameras at once keeps "
                + "the phone and usage safe. This guest can "
                + "join audio-only.");
            return;
        }
        hostCommand("/api/live-studio/guests/host/admit",
            guestId, null);
    }

    private int cameraGuestCount() {
        int n = 0;
        for (Guest g : guests.values()) {
            if ("admitted".equals(g.state) && g.cameraOn) n++;
        }
        return n;
    }

    public void hostMuteGuest(String guestId, boolean muted) {
        Guest g = guests.get(guestId);
        if (g != null) g.mutedByHost = muted;
        try {
            JSONObject extra = new JSONObject();
            extra.put("muted", muted);
            hostCommand("/api/live-studio/guests/host/mute",
                guestId, extra);
        } catch (Exception ignored) {}
        changed();
    }

    public void hostRemoveGuest(String guestId) {
        hostCommand("/api/live-studio/guests/host/remove",
            guestId, null);
        Guest g = guests.remove(guestId);
        if (g != null) {
            g.pcm.clear();
            status(g.name + " removed from the guest session.");
        }
        changed();
    }

    public void hostInviteMember(final String memberName) {
        if (!sessionOpen || !hostMode) return;
        signalQueue.execute(new Runnable() {
            public void run() {
                try {
                    JSONObject body = new JSONObject();
                    body.put("sessionId", sessionId);
                    body.put("memberName", memberName);
                    ApiClient.request(app, "POST",
                        "/api/live-studio/guests/host/invite",
                        body, true, 30000);
                    status("Invitation sent to " + memberName
                        + " inside BCW.");
                } catch (Exception e) {
                    error("Invitation could not be sent: "
                        + plainError(e)
                        + ". Only approved BCW members can be "
                        + "invited.");
                }
            }
        });
    }

    private void hostCommand(final String path,
            final String guestId, final JSONObject extra) {
        if (!sessionOpen || !hostMode) return;
        signalQueue.execute(new Runnable() {
            public void run() {
                try {
                    JSONObject body = new JSONObject();
                    body.put("sessionId", sessionId);
                    body.put("guestId", guestId);
                    if (extra != null) {
                        java.util.Iterator<String> keys =
                            extra.keys();
                        while (keys.hasNext()) {
                            String k = keys.next();
                            body.put(k, extra.get(k));
                        }
                    }
                    ApiClient.request(app, "POST", path, body,
                        true, 30000);
                    pollOnce();
                } catch (Exception e) {
                    error("Guest action failed: " + plainError(e));
                }
            }
        });
    }

    public void hostEnd() {
        if (!sessionOpen) return;
        final String sid = sessionId;
        closeLocal();
        if (hostMode && !sid.isEmpty()) {
            signalQueue.execute(new Runnable() {
                public void run() {
                    try {
                        JSONObject body = new JSONObject();
                        body.put("sessionId", sid);
                        ApiClient.request(app, "POST",
                            "/api/live-studio/guests/host/end",
                            body, true, 15000);
                    } catch (Exception ignored) {}
                }
            });
        }
        status("Guest session closed.");
        changed();
    }

    // ----------------------------------------------- guest side
    public void guestSetSelfMuted(boolean muted) {
        selfMuted = muted;
        applyLocalMicEnabled();
        changed();
    }

    /** Guest camera on/off. Only possible when the guest
     *  accepted with camera (track already published); turning
     *  off disables the track and stops capture so no picture
     *  or battery is used, turning on resumes the same track
     *  without rejoining. */
    public void guestSetCameraOn(final boolean on) {
        if (localVideoTrack == null) {
            status("Camera is off. You joined audio-only; "
                + "leave and accept again with camera if the "
                + "host allows it.");
            return;
        }
        myCameraOn = on;
        signalQueue.execute(new Runnable() {
            public void run() {
                try {
                    if (localVideoTrack != null) {
                        localVideoTrack.setEnabled(on);
                    }
                    if (capturer != null) {
                        if (on) {
                            int h = videoHeight;
                            capturer.startCapture(
                                h * 16 / 9, h, 24);
                        } else {
                            capturer.stopCapture();
                        }
                    }
                } catch (Throwable ignored) {}
                status(on ? "Your camera is on."
                    : "Your camera is off. Viewers no longer "
                        + "see you.");
                changed();
            }
        });
        changed();
    }

    public void guestLeave() {
        if (!sessionOpen) return;
        final String token = guestToken;
        closeLocal();
        if (!token.isEmpty()) {
            signalQueue.execute(new Runnable() {
                public void run() {
                    try {
                        JSONObject body = new JSONObject();
                        body.put("guestToken", token);
                        ApiClient.request(app, "POST",
                            "/api/live-studio/guests/guest/leave",
                            body, true, 15000);
                    } catch (Exception ignored) {}
                }
            });
        }
        status("You left the guest session.");
        changed();
    }

    private void applyLocalMicEnabled() {
        if (localAudioTrack != null) {
            boolean enabled = !selfMuted && !mutedByHost
                && (hostMode || "admitted".equals(myState));
            localAudioTrack.setEnabled(enabled);
        }
    }

    // -------------------------------------------------- polling
    private void startPolling() {
        polling = true;
        pollThread = new Thread(new Runnable() {
            public void run() {
                while (polling && sessionOpen) {
                    pollOnce();
                    try { Thread.sleep(4000); }
                    catch (InterruptedException e) { return; }
                }
            }
        }, "bcw-live-guests-poll");
        pollThread.setDaemon(true);
        pollThread.start();
    }

    private void pollOnce() {
        if (!sessionOpen) return;
        try {
            if (hostMode) {
                JSONObject body = new JSONObject();
                body.put("sessionId", sessionId);
                JSONObject data = ApiClient.request(app, "POST",
                    "/api/live-studio/guests/host/state", body,
                    true, 20000);
                JSONObject usage = data.optJSONObject("usage");
                if (usage != null) {
                    usageMonthGb = usage.optDouble("monthGb",
                        usageMonthGb);
                }
                JSONArray invArr = data.optJSONArray("invites");
                if (invArr != null) {
                    java.util.List<Invite> sent =
                        new ArrayList<Invite>();
                    for (int i = 0; i < invArr.length(); i++) {
                        JSONObject o = invArr.optJSONObject(i);
                        if (o == null) continue;
                        Invite inv = new Invite();
                        inv.inviteId = o.optString("inviteId", "");
                        inv.memberName = o.optString(
                            "memberName", "Member");
                        inv.status = o.optString("status", "");
                        sent.add(inv);
                    }
                    sentInvites = sent;
                }
                JSONArray arr = data.optJSONArray("guests");
                Set<String> seen = new HashSet<String>();
                JSONArray wanted = new JSONArray();
                List<String> wantedKeys = new ArrayList<String>();
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject o = arr.optJSONObject(i);
                        if (o == null) continue;
                        String gid = o.optString("guestId", "");
                        if (gid.isEmpty()) continue;
                        seen.add(gid);
                        Guest g = guests.get(gid);
                        boolean isNew = g == null;
                        if (isNew) {
                            g = new Guest();
                            g.guestId = gid;
                            guests.put(gid, g);
                        }
                        String oldState = g.state;
                        g.name = o.optString("name", "Guest");
                        g.state = o.optString("state", "waiting");
                        g.micOn = o.optBoolean("micOn", false);
                        g.cameraOn = o.optBoolean("cameraOn",
                            false);
                        g.mutedByHost = o.optBoolean(
                            "mutedByHost", g.mutedByHost);
                        g.publisherUserId = o.optString(
                            "publisherUserId", "");
                        g.rtcSessionId = o.optString(
                            "rtcSessionId", "");
                        if (isNew && "waiting".equals(g.state)) {
                            status(g.name + " is waiting to join"
                                + (g.cameraOn
                                    ? " with camera" : " audio-only")
                                + ". Admit or remove in Guests.");
                        }
                        if (!oldState.equals(g.state)
                                && "admitted".equals(g.state)) {
                            status(g.name + " admitted. Their "
                                + "voice is now in your stream.");
                        }
                        if ("admitted".equals(g.state)) {
                            collectWanted(o, g, wanted,
                                wantedKeys);
                        }
                    }
                }
                for (String gid : new ArrayList<String>(
                        guests.keySet())) {
                    if (!seen.contains(gid)) {
                        Guest g = guests.remove(gid);
                        if (g != null) {
                            g.pcm.clear();
                            status(g.name + " left the guest "
                                + "session.");
                        }
                    }
                }
                if (wanted.length() > 0) {
                    subscribeLocked(wanted, wantedKeys);
                }
            } else {
                JSONObject body = new JSONObject();
                body.put("guestToken", guestToken);
                JSONObject data = ApiClient.request(app, "POST",
                    "/api/live-studio/guests/guest/state", body,
                    true, 20000);
                String oldState = myState;
                myState = data.optString("state", myState);
                mutedByHost = data.optBoolean("mutedByHost",
                    false);
                hostName = data.optString("hostName", hostName);
                programmeName = data.optString(
                    "programmeName", programmeName);
                videoAllowed = data.optBoolean("videoAllowed",
                    videoAllowed);
                if (!oldState.equals(myState)) {
                    if ("admitted".equals(myState)) {
                        status("The host admitted you. You are "
                            + "now in the stream. Your mic is "
                            + (selfMuted ? "muted by you."
                                : "open."));
                    } else if ("removed".equals(myState)) {
                        status("The host removed you from the "
                            + "guest session.");
                        closeLocal();
                        changed();
                        return;
                    }
                }
                applyLocalMicEnabled();
                JSONArray publishers =
                    data.optJSONArray("publishers");
                JSONArray wanted = new JSONArray();
                List<String> wantedKeys = new ArrayList<String>();
                if (publishers != null
                        && "admitted".equals(myState)) {
                    for (int i = 0; i < publishers.length(); i++) {
                        JSONObject pub =
                            publishers.optJSONObject(i);
                        if (pub == null) continue;
                        String pubRtc = pub.optString(
                            "rtcSessionId", "");
                        if (pubRtc.equals(rtcSessionId)) continue;
                        Guest pseudo = new Guest();
                        pseudo.publisherUserId = pub.optString(
                            "publisherUserId", "");
                        pseudo.rtcSessionId = pubRtc;
                        collectWanted(pub, pseudo, wanted,
                            wantedKeys);
                    }
                }
                if (wanted.length() > 0) {
                    subscribeLocked(wanted, wantedKeys);
                }
            }
            changed();
        } catch (Exception e) {
            // Poll failure is transient; next poll retries. Only
            // surface repeated failure through health words.
        }
    }

    private void collectWanted(JSONObject publisher, Guest g,
            JSONArray wanted, List<String> wantedKeys)
            throws Exception {
        JSONArray tracks = publisher.optJSONArray("tracks");
        if (tracks == null) return;
        for (int t = 0; t < tracks.length(); t++) {
            JSONObject track = tracks.optJSONObject(t);
            if (track == null) continue;
            String kind = track.optString("kind", "");
            if (!"guest-mic".equals(kind)
                    && !"guest-cam".equals(kind)
                    && !"host-mic".equals(kind)) {
                continue;
            }
            String key = g.rtcSessionId + "/"
                + g.publisherUserId + "/" + kind;
            synchronized (pulledTracks) {
                if (pulledTracks.contains(key)) continue;
            }
            JSONObject want = new JSONObject();
            want.put("publisherUserId", g.publisherUserId);
            want.put("kind", kind);
            wanted.put(want);
            wantedKeys.add(key);
        }
    }

    // --------------------------------------------------- WebRTC
    private String openPeerConnection(JSONObject data) {
        try {
            WebRtcInit.ensure(app);
            if (factory == null) {
                adm = JavaAudioDeviceModule.builder(app)
                    .setUseHardwareAcousticEchoCanceler(false)
                    .setUseHardwareNoiseSuppressor(false)
                    .createAudioDeviceModule();
                eglBase = EglBase.create();
                factory = PeerConnectionFactory.builder()
                    .setAudioDeviceModule(adm)
                    .setVideoEncoderFactory(
                        new DefaultVideoEncoderFactory(
                            eglBase.getEglBaseContext(),
                            true, true))
                    .setVideoDecoderFactory(
                        new DefaultVideoDecoderFactory(
                            eglBase.getEglBaseContext()))
                    .createPeerConnectionFactory();
            }
            List<PeerConnection.IceServer> iceServers =
                parseIceServers(data);
            PeerConnection.RTCConfiguration config =
                new PeerConnection.RTCConfiguration(iceServers);
            config.sdpSemantics =
                PeerConnection.SdpSemantics.UNIFIED_PLAN;
            config.bundlePolicy =
                PeerConnection.BundlePolicy.MAXBUNDLE;
            config.rtcpMuxPolicy =
                PeerConnection.RtcpMuxPolicy.REQUIRE;
            config.iceCandidatePoolSize = 2;
            pc = factory.createPeerConnection(config,
                new PcObserver());
            RtpTransceiver.RtpTransceiverInit recvAudio =
                new RtpTransceiver.RtpTransceiverInit(
                    RtpTransceiver.RtpTransceiverDirection
                        .RECV_ONLY);
            pc.addTransceiver(
                MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO,
                recvAudio);
            if (hostMode && videoAllowed) {
                RtpTransceiver.RtpTransceiverInit recvVideo =
                    new RtpTransceiver.RtpTransceiverInit(
                        RtpTransceiver.RtpTransceiverDirection
                            .RECV_ONLY);
                pc.addTransceiver(
                    MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO,
                    recvVideo);
            }
            return "";
        } catch (Throwable t) {
            return "Guest voice could not start on this phone: "
                + t.getMessage();
        }
    }

    private List<PeerConnection.IceServer> parseIceServers(
            JSONObject data) {
        List<PeerConnection.IceServer> list =
            new ArrayList<PeerConnection.IceServer>();
        JSONArray arr = data == null ? null
            : data.optJSONArray("iceServers");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                PeerConnection.IceServer.Builder builder;
                JSONArray urls = o.optJSONArray("urls");
                if (urls != null && urls.length() > 0) {
                    List<String> urlList = new ArrayList<String>();
                    for (int u = 0; u < urls.length(); u++) {
                        urlList.add(urls.optString(u));
                    }
                    builder = PeerConnection.IceServer
                        .builder(urlList);
                } else {
                    builder = PeerConnection.IceServer.builder(
                        o.optString("urls", ""));
                }
                String user = o.optString("username", "");
                String cred = o.optString("credential", "");
                if (!user.isEmpty()) builder.setUsername(user);
                if (!cred.isEmpty()) builder.setPassword(cred);
                list.add(builder.createIceServer());
            }
        }
        if (list.isEmpty()) {
            list.add(PeerConnection.IceServer
                .builder("stun:stun.cloudflare.com:3478")
                .createIceServer());
        }
        return list;
    }

    /** Publish my mic (and camera for an allowed guest). Host
     *  publishes host-mic so guests can hear the host; guest
     *  publishes guest-mic / guest-cam. Track stays disabled
     *  until admitted (guest) so waiting guests send silence. */
    private void publishLocal(final boolean camera) {
        signalQueue.execute(new Runnable() {
            public void run() {
                try {
                    MediaConstraints constraints =
                        new MediaConstraints();
                    constraints.mandatory.add(
                        new MediaConstraints.KeyValuePair(
                            "echoCancellation", "true"));
                    constraints.mandatory.add(
                        new MediaConstraints.KeyValuePair(
                            "noiseSuppression", "true"));
                    constraints.mandatory.add(
                        new MediaConstraints.KeyValuePair(
                            "autoGainControl", "true"));
                    audioSource = factory.createAudioSource(
                        constraints);
                    localAudioTrack = factory.createAudioTrack(
                        hostMode ? "bcw-host-mic" : "bcw-guest-mic",
                        audioSource);
                    applyLocalMicEnabled();
                    RtpTransceiver.RtpTransceiverInit sendInit =
                        new RtpTransceiver.RtpTransceiverInit(
                            RtpTransceiver.RtpTransceiverDirection
                                .SEND_ONLY);
                    micTransceiver = pc.addTransceiver(
                        localAudioTrack, sendInit);
                    capSender(micTransceiver, 32000);
                    JSONArray tracks = new JSONArray();
                    JSONObject micTrack = new JSONObject();
                    micTrack.put("mid", micTransceiver.getMid());
                    micTrack.put("kind",
                        hostMode ? "host-mic" : "guest-mic");
                    tracks.put(micTrack);
                    if (camera && !hostMode) {
                        startCameraCapture();
                        if (localVideoTrack != null) {
                            camTransceiver = pc.addTransceiver(
                                localVideoTrack, sendInit);
                            capSender(camTransceiver,
                                videoBitrateBps(videoHeight));
                            JSONObject camTrack = new JSONObject();
                            camTrack.put("mid",
                                camTransceiver.getMid());
                            camTrack.put("kind", "guest-cam");
                            tracks.put(camTrack);
                        }
                    }
                    SessionDescription[] holder =
                        new SessionDescription[1];
                    if (!awaitSdp(true, holder)) {
                        error("Guest connection could not start. "
                            + "Please try again.");
                        return;
                    }
                    SessionDescription offer =
                        new SessionDescription(
                            SessionDescription.Type.OFFER,
                            mungeOpus(holder[0].description));
                    if (!setDescription(true, offer)) return;
                    awaitIceGathering();
                    SessionDescription local =
                        pc.getLocalDescription();
                    if (local == null) local = offer;
                    JSONObject body = new JSONObject();
                    body.put("sessionId", rtcSessionId);
                    body.put("sessionDescription", sdpJson(local));
                    body.put("tracks", tracks);
                    JSONObject data = ApiClient.request(app,
                        "POST",
                        "/api/live-studio/guests/rtc/publish",
                        body, true, 35000);
                    SessionDescription answer = responseSdp(data);
                    if (answer != null) {
                        setDescription(false, answer);
                    }
                    published = true;
                } catch (Exception e) {
                    error("Guest connection failed: "
                        + plainError(e));
                }
            }
        });
    }

    private void startCameraCapture() {
        try {
            Camera2Enumerator enumerator =
                new Camera2Enumerator(app);
            String device = null;
            for (String name : enumerator.getDeviceNames()) {
                if (enumerator.isFrontFacing(name)) {
                    device = name;
                    break;
                }
            }
            if (device == null
                    && enumerator.getDeviceNames().length > 0) {
                device = enumerator.getDeviceNames()[0];
            }
            if (device == null) return;
            capturer = enumerator.createCapturer(device, null);
            surfaceHelper = SurfaceTextureHelper.create(
                "bcw-guest-cam", eglBase.getEglBaseContext());
            videoSource = factory.createVideoSource(false);
            capturer.initialize(surfaceHelper, app,
                videoSource.getCapturerObserver());
            int h = videoHeight;
            int w = h * 16 / 9;
            capturer.startCapture(w, h, 24);
            localVideoTrack = factory.createVideoTrack(
                "bcw-guest-cam", videoSource);
        } catch (Throwable t) {
            error("Camera could not start; joining audio-only.");
            localVideoTrack = null;
        }
    }

    private static int videoBitrateBps(int height) {
        if (height >= 720) return 1200000;
        if (height >= 480) return 700000;
        return 400000;
    }

    private void capSender(RtpTransceiver transceiver, int bps) {
        try {
            RtpSender sender = transceiver.getSender();
            org.webrtc.RtpParameters params =
                sender.getParameters();
            for (org.webrtc.RtpParameters.Encoding enc
                    : params.encodings) {
                enc.maxBitrateBps = bps;
            }
            sender.setParameters(params);
        } catch (Throwable ignored) {}
    }

    private void subscribeLocked(JSONArray wanted,
                                 List<String> wantedKeys) {
        if (pc == null || rtcSessionId.isEmpty()) return;
        try {
            JSONObject body = new JSONObject();
            body.put("sessionId", rtcSessionId);
            body.put("tracks", wanted);
            JSONObject data = ApiClient.request(app, "POST",
                "/api/live-studio/guests/rtc/subscribe", body,
                true, 35000);
            JSONArray outTracks = data.optJSONArray("tracks");
            if (outTracks != null) {
                for (int i = 0; i < outTracks.length()
                        && i < wantedKeys.size(); i++) {
                    JSONObject t = outTracks.optJSONObject(i);
                    if (t != null && t.optString("errorCode", "")
                            .isEmpty()) {
                        synchronized (pulledTracks) {
                            pulledTracks.add(wantedKeys.get(i));
                        }
                    }
                }
            }
            SessionDescription offer = responseSdp(data);
            if (offer == null) return;
            if (!setDescription(false, offer)) return;
            SessionDescription[] holder =
                new SessionDescription[1];
            if (!awaitSdp(false, holder)) return;
            SessionDescription answer = new SessionDescription(
                SessionDescription.Type.ANSWER,
                mungeOpus(holder[0].description));
            if (!setDescription(true, answer)) return;
            awaitIceGathering();
            SessionDescription local = pc.getLocalDescription();
            if (local == null) local = answer;
            JSONObject renego = new JSONObject();
            renego.put("sessionId", rtcSessionId);
            renego.put("sessionDescription", sdpJson(local));
            ApiClient.request(app, "POST",
                "/api/live-studio/guests/rtc/renegotiate",
                renego, true, 35000);
        } catch (Exception e) {
            // Next poll retries unsubscribed tracks.
        }
    }

    private boolean awaitSdp(boolean offer,
            final SessionDescription[] holder) {
        final CountDownLatch latch = new CountDownLatch(1);
        SdpObserver observer = new SdpObserver() {
            public void onCreateSuccess(SessionDescription d) {
                holder[0] = d;
                latch.countDown();
            }
            public void onSetSuccess() { latch.countDown(); }
            public void onCreateFailure(String e) {
                latch.countDown();
            }
            public void onSetFailure(String e) {
                latch.countDown();
            }
        };
        if (offer) {
            MediaConstraints c = new MediaConstraints();
            c.mandatory.add(new MediaConstraints.KeyValuePair(
                "OfferToReceiveAudio", "true"));
            c.mandatory.add(new MediaConstraints.KeyValuePair(
                "OfferToReceiveVideo",
                hostMode && videoAllowed ? "true" : "false"));
            pc.createOffer(observer, c);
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

    private boolean setDescription(boolean local,
                                   SessionDescription desc) {
        final CountDownLatch latch = new CountDownLatch(1);
        final boolean[] ok = {false};
        SdpObserver observer = new SdpObserver() {
            public void onCreateSuccess(SessionDescription d) {}
            public void onSetSuccess() {
                ok[0] = true;
                latch.countDown();
            }
            public void onCreateFailure(String e) {
                latch.countDown();
            }
            public void onSetFailure(String e) {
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

    private static JSONObject sdpJson(SessionDescription desc)
            throws Exception {
        JSONObject sdp = new JSONObject();
        sdp.put("type", desc.type.canonicalForm());
        sdp.put("sdp", desc.description);
        return sdp;
    }

    private static SessionDescription responseSdp(
            JSONObject data) {
        JSONObject obj = data == null ? null
            : data.optJSONObject("sessionDescription");
        if (obj == null) return null;
        String sdp = obj.optString("sdp", "");
        if (sdp.isEmpty()) return null;
        return new SessionDescription(
            "offer".equals(obj.optString("type", ""))
                ? SessionDescription.Type.OFFER
                : SessionDescription.Type.ANSWER, sdp);
    }

    /** Opus ~32 kbps, DTX, FEC, mono (same as Voice Room). */
    static String mungeOpus(String sdp) {
        if (sdp == null) return "";
        String[] lines = sdp.split("\\r\\n|\\n");
        String opusPt = null;
        boolean inAudio = false;
        for (String line : lines) {
            if (line.startsWith("m=")) {
                inAudio = line.startsWith("m=audio");
            }
            if (inAudio && line.toLowerCase()
                    .contains("opus/48000")) {
                int colon = line.indexOf(':');
                int space = line.indexOf(' ', colon);
                if (colon >= 0 && space > colon) {
                    opusPt = line.substring(colon + 1, space);
                }
            }
        }
        StringBuilder out = new StringBuilder();
        boolean fmtpDone = false;
        for (String line : lines) {
            if (line.isEmpty()) continue;
            if (line.startsWith("m=")) {
                inAudio = line.startsWith("m=audio");
            }
            if (inAudio && opusPt != null
                    && line.startsWith("a=fmtp:" + opusPt + " ")) {
                out.append("a=fmtp:").append(opusPt)
                    .append(" minptime=10;useinbandfec=1;usedtx=1")
                    .append(";maxaveragebitrate=32000")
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
                .append(";maxaveragebitrate=32000")
                .append(";maxplaybackrate=48000;stereo=0\r\n");
        }
        return out.toString();
    }

    private final class PcObserver
            implements PeerConnection.Observer {
        public void onSignalingChange(
                PeerConnection.SignalingState s) {}
        public void onIceConnectionChange(
                PeerConnection.IceConnectionState s) {
            if (s == PeerConnection.IceConnectionState.FAILED) {
                error("Guest connection failed. Check the "
                    + "internet connection; TURN relay is used "
                    + "when direct connection is blocked.");
            }
        }
        public void onIceConnectionReceivingChange(boolean b) {}
        public void onIceGatheringChange(
                PeerConnection.IceGatheringState s) {
            if (s == PeerConnection.IceGatheringState.COMPLETE
                    && iceLatch != null) {
                iceLatch.countDown();
            }
        }
        public void onIceCandidate(IceCandidate c) {}
        public void onIceCandidatesRemoved(IceCandidate[] c) {}
        public void onAddStream(MediaStream s) {}
        public void onRemoveStream(MediaStream s) {}
        public void onDataChannel(DataChannel c) {}
        public void onRenegotiationNeeded() {}
        public void onAddTrack(RtpReceiver receiver,
                               MediaStream[] streams) {
            attachSink(receiver.track());
        }
        public void onRemoveTrack(RtpReceiver receiver) {}
        public void onTrack(RtpTransceiver transceiver) {
            attachSink(transceiver.getReceiver().track());
        }
    }

    /** Host: remote guest audio is NOT played by WebRTC
     *  directly; PCM goes to the guest's ring for the stream
     *  mixer + monitor, so per-guest volume/mute truly apply
     *  to what viewers hear. Guest side: default rendering
     *  plays host/other guests in the earpiece/speaker. */
    private void attachSink(MediaStreamTrack track) {
        if (track instanceof org.webrtc.AudioTrack) {
            org.webrtc.AudioTrack audio =
                (org.webrtc.AudioTrack) track;
            if (hostMode) {
                audio.setVolume(0.0);
                final String trackId = track.id();
                audio.addSink(new AudioTrackSink() {
                    public void onData(ByteBuffer buffer,
                            int bitsPerSample, int sampleRate,
                            int channels, int frames,
                            long captureTimeMs) {
                        onGuestAudio(trackId, buffer,
                            bitsPerSample, sampleRate, channels,
                            frames);
                    }
                });
            } else {
                audio.setVolume(1.0);
            }
        } else if (track instanceof VideoTrack && hostMode) {
            final String trackId = track.id();
            ((VideoTrack) track).addSink(new VideoSink() {
                public void onFrame(VideoFrame frame) {
                    onGuestVideo(trackId, frame);
                }
            });
        }
    }

    /** Map a remote track to its guest. Track ids from the SFU
     *  carry the publisher session; fall back to the admitted
     *  guest whose rtcSessionId appears in the id, else the
     *  first admitted guest without audio yet. The backend
     *  contract should name tracks guestId-kind; see notes. */
    private Guest guestForTrack(String trackId) {
        for (Guest g : guests.values()) {
            if (!g.guestId.isEmpty()
                    && trackId.contains(g.guestId)) return g;
            if (!g.rtcSessionId.isEmpty()
                    && trackId.contains(g.rtcSessionId)) return g;
            if (!g.publisherUserId.isEmpty()
                    && trackId.contains(g.publisherUserId)) {
                return g;
            }
        }
        for (Guest g : guests.values()) {
            if ("admitted".equals(g.state)) return g;
        }
        return null;
    }

    private void onGuestAudio(String trackId, ByteBuffer buffer,
            int bitsPerSample, int sampleRate, int channels,
            int frames) {
        Guest g = guestForTrack(trackId);
        if (g == null || !"admitted".equals(g.state)
                || g.mutedByHost) {
            return;
        }
        if (bitsPerSample != 16) return;
        short[] pcm = new short[frames * channels];
        buffer.order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .asShortBuffer().get(pcm);
        short[] stereo = LiveStudioEngine.resampleForMixer(pcm,
            sampleRate, channels);
        g.pcm.write(stereo, 0, stereo.length);
        long sum = 0;
        for (short v : pcm) sum += (long) v * v;
        double rms = pcm.length > 0
            ? Math.sqrt(sum / (double) pcm.length) : 0;
        g.peakPct = (int) Math.min(100, rms / 32768.0 * 200);
    }

    private void onGuestVideo(String trackId, VideoFrame frame) {
        Guest g = guestForTrack(trackId);
        if (g == null || !"admitted".equals(g.state)) return;
        long now = System.currentTimeMillis();
        if (now - g.latestFrameMs < 80) return; // cap ~12 fps
        try {
            VideoFrame.I420Buffer i420 =
                frame.getBuffer().toI420();
            if (i420 == null) return;
            int w = i420.getWidth();
            int h = i420.getHeight();
            int[] argb = new int[w * h];
            ByteBuffer yBuf = i420.getDataY();
            ByteBuffer uBuf = i420.getDataU();
            ByteBuffer vBuf = i420.getDataV();
            int yStride = i420.getStrideY();
            int uStride = i420.getStrideU();
            int vStride = i420.getStrideV();
            for (int row = 0; row < h; row++) {
                for (int col = 0; col < w; col++) {
                    int yv = yBuf.get(row * yStride + col) & 0xFF;
                    int uv = uBuf.get((row / 2) * uStride
                        + col / 2) & 0xFF;
                    int vv = vBuf.get((row / 2) * vStride
                        + col / 2) & 0xFF;
                    int r = (int) (yv + 1.402 * (vv - 128));
                    int gg = (int) (yv - 0.344 * (uv - 128)
                        - 0.714 * (vv - 128));
                    int b = (int) (yv + 1.772 * (uv - 128));
                    argb[row * w + col] = 0xFF000000
                        | (clamp255(r) << 16)
                        | (clamp255(gg) << 8) | clamp255(b);
                }
            }
            i420.release();
            Bitmap bmp = Bitmap.createBitmap(argb, w, h,
                Bitmap.Config.ARGB_8888);
            Bitmap old = g.latestFrame;
            g.latestFrame = bmp;
            g.latestFrameMs = now;
            if (old != null && old != bmp) old.recycle();
        } catch (Throwable ignored) {}
    }

    private static int clamp255(int v) {
        return v < 0 ? 0 : (v > 255 ? 255 : v);
    }

    // -------------------------------------------------- monitor
    /** Host hears admitted guests at the monitor volume. The
     *  stream mix uses each guest's own volume; monitor is
     *  separate so the host can turn guests down in the ear
     *  without changing what viewers hear. */
    private void startMonitor() {
        if (monitorRunning) return;
        monitorRunning = true;
        monitorThread = new Thread(new Runnable() {
            public void run() {
                try {
                    int minBuf = AudioTrack.getMinBufferSize(
                        44100, AudioFormat.CHANNEL_OUT_STEREO,
                        AudioFormat.ENCODING_PCM_16BIT);
                    monitorTrack = new AudioTrack.Builder()
                        .setAudioAttributes(
                            new AudioAttributes.Builder()
                                .setUsage(AudioAttributes
                                    .USAGE_VOICE_COMMUNICATION)
                                .setContentType(AudioAttributes
                                    .CONTENT_TYPE_SPEECH)
                                .build())
                        .setAudioFormat(new AudioFormat.Builder()
                            .setSampleRate(44100)
                            .setEncoding(AudioFormat
                                .ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat
                                .CHANNEL_OUT_STEREO)
                            .build())
                        .setBufferSizeInBytes(
                            Math.max(minBuf, 44100))
                        .build();
                    monitorTrack.play();
                    short[] block = new short[2048];
                    short[] guestBlock = new short[2048];
                    while (monitorRunning && sessionOpen) {
                        for (int i = 0; i < block.length; i++) {
                            block[i] = 0;
                        }
                        boolean any = false;
                        for (Guest g : guests.values()) {
                            if (!"admitted".equals(g.state)
                                    || g.mutedByHost) continue;
                            // Peek without consuming: monitor
                            // reads a copy via a second ring
                            // would double memory; instead the
                            // mixer is the consumer and monitor
                            // uses peak-scaled silence when the
                            // stream is not running. When live,
                            // engine mixer feeds monitorBuffer.
                            any = true;
                        }
                        short[] mixed = LiveStudioEngine
                            .takeMonitorBlock();
                        if (mixed != null) {
                            double gain = monitorVolume / 100.0;
                            for (int i = 0; i < block.length
                                    && i < mixed.length; i++) {
                                block[i] = (short) Math.max(-32768,
                                    Math.min(32767,
                                        mixed[i] * gain));
                            }
                            monitorTrack.write(block, 0,
                                block.length);
                        } else {
                            Thread.sleep(20);
                        }
                    }
                } catch (Throwable ignored) {
                } finally {
                    try {
                        if (monitorTrack != null) {
                            monitorTrack.stop();
                            monitorTrack.release();
                        }
                    } catch (Throwable ignored) {}
                    monitorTrack = null;
                }
            }
        }, "bcw-live-guest-monitor");
        monitorThread.setDaemon(true);
        monitorThread.start();
    }

    public void setMonitorVolume(int pct) {
        monitorVolume = Math.max(0, Math.min(100, pct));
    }

    /** Rough SFU egress estimate for this session, in MB.
     *  Audio guest ~32 kbps, camera guest by quality cap;
     *  server usage figures remain the authority. */
    public double estimatedSessionMb() {
        if (!sessionOpen) return 0;
        long secs = (System.currentTimeMillis()
            - sessionStartedMs) / 1000;
        int admitted = admittedCount();
        int cameras = cameraGuestCount();
        long kbps = admitted * 32L
            + cameras * (videoBitrateBps(videoHeight) / 1000);
        // Host subscribes each track once; guests subscribing
        // each other multiply egress server-side.
        long totalKbps = kbps * Math.max(1, admitted);
        return totalKbps * secs / 8.0 / 1024.0;
    }

    /** Estimated SFU egress for one hour at the given load.
     *  Billing figures are not readable from the app, so this
     *  is an estimate from bitrates only; the server usage
     *  figure (when returned) and the hard guard are the
     *  protection. SFU/TURN app: bcw-live-voice (verified
     *  existing, shared with the Live Voice Room). */
    public static double estimateMbPerHour(int admittedGuests,
            int cameraGuests, int videoHeight) {
        long kbps = admittedGuests * 32L
            + cameraGuests * (videoBitrateBps(videoHeight) / 1000);
        long totalKbps = kbps * Math.max(1, admittedGuests);
        return totalKbps * 3600 / 8.0 / 1024.0;
    }

    /** Plain-words warning as usage approaches the guard and
     *  the shared 1000 GB free allowance. Empty when safe. */
    public String usageWarningWords() {
        if (usageMonthGb < 0) {
            return "Exact billing usage cannot be read from "
                + "the app. The hard guard below stops new "
                + "guest sessions before the shared 1000 "
                + "gigabytes free allowance is reached.";
        }
        double guardPct = usageGuardGb > 0
            ? usageMonthGb / usageGuardGb * 100 : 0;
        if (usageMonthGb >= usageGuardGb) {
            return "Hard guard reached: new guest sessions "
                + "are stopped. Your own stream and the Voice "
                + "Room keep working.";
        }
        if (guardPct >= 90) {
            return "Warning: guest usage is over 90 percent "
                + "of your hard guard. New guest sessions "
                + "will stop soon to protect the free "
                + "allowance.";
        }
        if (guardPct >= 75) {
            return "Warning: guest usage is over 75 percent "
                + "of your hard guard. Prefer audio-only "
                + "guests.";
        }
        if (usageMonthGb >= 900) {
            return "Warning: shared usage is near the 1000 "
                + "gigabytes free allowance.";
        }
        return "";
    }

    public String usageWords() {
        StringBuilder sb = new StringBuilder();
        if (usageMonthGb >= 0) {
            sb.append("Shared guest usage this month about ")
              .append(String.format(java.util.Locale.US,
                  "%.2f", usageMonthGb))
              .append(" gigabytes of the first 1000 gigabytes "
                  + "free. Guard at ").append(usageGuardGb)
              .append(" gigabytes. ");
        }
        sb.append("This session estimate about ")
          .append(String.format(java.util.Locale.US, "%.1f",
              estimatedSessionMb()))
          .append(" megabytes. Audio guests cost very little; "
              + "camera guests cost much more, so audio-first "
              + "keeps the free allowance safe.");
        return sb.toString();
    }

    private void closeLocal() {
        sessionOpen = false;
        polling = false;
        monitorRunning = false;
        if (pollThread != null) pollThread.interrupt();
        if (monitorThread != null) monitorThread.interrupt();
        try {
            if (capturer != null) capturer.stopCapture();
        } catch (Throwable ignored) {}
        try {
            if (pc != null) {
                pc.close();
                pc.dispose();
            }
        } catch (Throwable ignored) {}
        pc = null;
        try {
            if (localAudioTrack != null) localAudioTrack.dispose();
        } catch (Throwable ignored) {}
        localAudioTrack = null;
        try {
            if (localVideoTrack != null) localVideoTrack.dispose();
        } catch (Throwable ignored) {}
        localVideoTrack = null;
        guests.clear();
        synchronized (pulledTracks) { pulledTracks.clear(); }
        sessionId = "";
        rtcSessionId = "";
        guestToken = "";
        myCameraOn = false;
        myState = "";
        published = false;
        // factory/adm/eglBase stay for the process (native
        // re-init is the documented abort path).
    }

    private static String plainError(Exception e) {
        String m = e.getMessage();
        return m == null || m.isEmpty()
            ? "please try again" : m;
    }
}
