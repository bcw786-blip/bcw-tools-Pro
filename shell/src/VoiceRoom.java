package __PACKAGE__;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.accessibility.AccessibilityNodeInfo;
import android.os.Handler;
import android.os.Looper;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Live Voice Room screens (public app and BCW Admin share them;
 * Admin additionally sees moderation and recording controls when
 * the signed-in admin holds the matching voiceRoom rights - the
 * server enforces those rights on every call).
 *
 * Backend contract (backend/src/voiceroom.js, exact shapes):
 *   GET  /api/voice-room/state   {state:{room,me,participants,
 *        seats,publishers,hands,counts,chat:{muted,latestSeq,
 *        maxLength}}} - chat messages are NOT in state.
 *   POST /api/voice-room/join    {joined,state}; then
 *   POST /api/voice-room/rtc/session {sessionId,iceServers,...}
 *        for the audio connection (see VoiceEngine). When the
 *        SFU is not set up yet that call fails plainly and the
 *        room, seats and chat still work without sound.
 *   POST /api/voice-room/leave   {left}
 *   POST /api/voice-room/heartbeat {speaking,musicPlaying}
 *        -> {state} (me.notice is delivered once here)
 *   POST /api/voice-room/seat/claim {seatNo?} (1-based; empty
 *        body takes the first free seat) -> {seatNo,state}
 *   POST /api/voice-room/seat/release -> {released,seatNo,state}
 *   POST /api/voice-room/hand    {raised} -> {handRaised,state}
 *   GET  /api/voice-room/chat?after=seq -> {messages,hasOlder,
 *        muted,maxLength}; POST {body} -> {message}
 *   POST /api/voice-room/chat/:id/delete, /chat/:id/report
 *   POST /api/voice-room/report  {targetUserId,kind,reason}
 * Admin endpoints and the five voiceRoom* rights: VoiceRoomAdmin.
 *
 * Screen-reader rules: listener count and who is speaking are
 * announced, every participant is one swipe, mic take / release /
 * mute are clear separate buttons with their state in the label,
 * and room text chat updates silently (it never interrupts the
 * audio; announcing new chat messages is an opt-in toggle).
 */
public final class VoiceRoom {
    private VoiceRoom() {}

    public static final String FEATURE = "live-voice-room";
    static final String NOTICE =
        "Your voice passes through BCW's own system to reach "
        + "the other people in the room. It is not stored. "
        + "Nobody can hear "
        + "past audio. The only recording possible is during "
        + "an approved event, on the host or admin phone, and "
        + "the room is always told first.";

    // ---------- Home button (beside Chat) ----------
    /**
     * Add the Live Voice Room button to Home, right beside Chat.
     * Returns null when the feature is hidden. No present count
     * on Home (owner 2026-12-29 evening): rooms are separate, so
     * a total present number means nothing here, and polling for
     * it only wasted requests.
     */
    public static Button addHomeButton(final MainActivity act,
                                       final Ui.Screen screen) {
        if (FeatureStates.isHidden(act, FEATURE)) return null;
        // Raw state: while closed for the public the button
        // still says coming soon even for Admin-tagged members
        // (they may enter and listen; mic is Admin-app only).
        final boolean off = !FeatureStates.rawIsOn(act, FEATURE);
        final Button btn = screen.button(off
                ? "Live Voice Room, coming soon" : "Live Voice Room",
            new Ui.Action() {
                public void run() {
                    if (!off) {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return roomsListScreen(act, false);
                            }
                        });
                        return;
                    }
                    // Closed for the public: ask the server
                    // FIRST. Admin-tagged members are let in
                    // (listen-only); ordinary members hear only
                    // the Coming soon notice here on Home, the
                    // room structure never opens for them.
                    ApiClient.get(act, "/api/voice-room/rooms", true,
                        new ApiClient.Callback() {
                            public void onOk(JSONObject data) {
                                if (!act.isCurrent(screen)) return;
                                act.navShow(new Ui.Factory() {
                                    public Ui.Screen create() {
                                        return roomsListScreen(
                                            act, false);
                                    }
                                });
                            }
                            public void onError(
                                    ApiClient.ApiException e) {
                                if (!act.isCurrent(screen)) return;
                                screen.info(FeatureStates
                                    .comingSoonNotice(
                                        "Live Voice Room"));
                            }
                        });
                }
            });
        return btn;
    }

    static String presentLabel(String base, int present) {
        if (present < 0) return base;
        return base + ", total " + present
            + (present == 1 ? " person present" : " people present");
    }

    /** counts.participants from a state (or admin) response. */
    static int presentCount(JSONObject data) {
        if (data == null) return -1;
        if (data.has("totalListeners")) {
            return data.optInt("totalListeners", -1);
        }
        JSONObject inner = ApiClient.obj(data, "state");
        JSONObject src = inner.length() > 0 ? inner : data;
        JSONObject counts = ApiClient.obj(src, "counts");
        if (counts.has("participants")) {
            return counts.optInt("participants", -1);
        }
        JSONArray participants = ApiClient.arr(src, "participants");
        return participants.length() > 0 ? participants.length() : -1;
    }

    // ---------- room state parsing ----------
    static final class State {
        JSONObject raw = new JSONObject();
        JSONObject room = new JSONObject();
        JSONObject me = new JSONObject();
        JSONObject event = new JSONObject();
        JSONObject recording = new JSONObject();
        JSONObject rtc = new JSONObject();
        JSONObject counts = new JSONObject();
        JSONObject chatInfo = new JSONObject();
        JSONArray participants = new JSONArray();
        JSONArray seats = new JSONArray();
        JSONArray publishers = new JSONArray();
        JSONArray hands = new JSONArray();
        int present = -1;
        int listening = -1;
        int seated = -1;
        int handsRaised = 0;
        int seatCount = 8;

        /** Parse {state:{room,me,participants,seats,publishers,
         *  hands,counts,chat}}; the admin payload wraps the same
         *  state beside settings/hosts/bans/usage. */
        static State parse(JSONObject data) {
            State st = new State();
            if (data == null) return st;
            st.raw = data;
            JSONObject inner = ApiClient.obj(data, "state");
            JSONObject src = inner.length() > 0 ? inner : data;
            st.room = ApiClient.obj(src, "room");
            st.me = ApiClient.obj(src, "me");
            st.event = ApiClient.obj(st.room, "event");
            st.recording = ApiClient.obj(st.room, "recording");
            st.rtc = ApiClient.obj(st.room, "rtc");
            st.counts = ApiClient.obj(src, "counts");
            st.chatInfo = ApiClient.obj(src, "chat");
            st.participants = ApiClient.arr(src, "participants");
            st.seats = ApiClient.arr(src, "seats");
            st.publishers = ApiClient.arr(src, "publishers");
            st.hands = ApiClient.arr(src, "hands");
            st.present = st.counts.has("participants")
                ? st.counts.optInt("participants", -1)
                : st.participants.length();
            st.listening = st.counts.optInt("listening", -1);
            st.seated = st.counts.optInt("seated", -1);
            st.handsRaised = st.counts.optInt("handsRaised",
                st.hands.length());
            st.seatCount = st.room.optInt("seatCount", 8);
            if (st.seats.length() > 0) {
                st.seatCount = Math.max(st.seatCount,
                    st.seats.length());
            }
            // A malformed count must never crash the seat grid
            // (negative/huge array) - clamp to a sane room size.
            if (st.seatCount < 1) st.seatCount = 8;
            if (st.seatCount > 48) st.seatCount = 48;
            return st;
        }

        boolean eventActive() {
            return VoiceEngine.firstBool(event, "active");
        }
        boolean eventScheduled() {
            return VoiceEngine.firstBool(event, "scheduled");
        }
        String eventTitle() {
            return VoiceEngine.firstStr(event, "title");
        }
        boolean recordingOn() {
            return VoiceEngine.firstBool(recording, "active");
        }
        String recordingNotice() {
            return VoiceEngine.firstStr(recording, "notice");
        }
        boolean rtcSetupNeeded() {
            return VoiceEngine.firstBool(rtc, "setupNeeded");
        }
        String rtcMessage() {
            return VoiceEngine.firstStr(rtc, "message");
        }
        String myId() {
            return VoiceEngine.firstStr(me, "userId");
        }
        /** 1-based seat number, or -1 when I have no seat. */
        int mySeat() {
            return VoiceEngine.firstInt(me, -1, "seatNo");
        }
        boolean meJoined() {
            return VoiceEngine.firstBool(me, "joined")
                || VoiceEngine.get().isJoined();
        }
        boolean meModerator() {
            return VoiceEngine.firstBool(me, "isModerator");
        }
        boolean meCanModerate() {
            return VoiceEngine.firstBool(me, "canModerateRoom");
        }
        boolean meHost() {
            return VoiceEngine.firstBool(me, "isHost");
        }
        boolean adminPanelTakeMic() {
            return VoiceEngine.firstBool(me,
                "adminPanelTakeMic");
        }
        String roomKind() {
            return VoiceEngine.firstStr(room, "kind");
        }
        boolean meCanMusic() {
            return VoiceEngine.firstBool(me, "canMusic");
        }
        boolean meHandRaised() {
            return VoiceEngine.firstBool(me, "handRaised");
        }
        boolean meMicMuted() {
            return VoiceEngine.firstBool(me, "micMuted");
        }
        /** Server may-speak standing: false under admin mute,
         *  mic ban, listen-only, or an event where I am not a
         *  granted host/stage. Older servers without canMic
         *  fall back to the parts they do send. This is the
         *  block neither Unmute nor Hold to talk may override;
         *  a seat alone is never enough in an event. */
        boolean meMicBlocked() {
            if (me.has("canMic") && !me.isNull("canMic")) {
                return !me.optBoolean("canMic", false);
            }
            return meMicMuted()
                || (eventActive() && !meHost());
        }
        String micBlockedReason() {
            if (eventActive() && !meHost()) {
                return "An event is live. Only granted hosts "
                    + "can use the mic during the event.";
            }
            return "Your mic is muted by the admin team. "
                + "Only an admin can unmute it.";
        }
        boolean meChatMuted() {
            return VoiceEngine.firstBool(me, "chatMuted")
                || VoiceEngine.firstBool(chatInfo, "muted");
        }
        String meNotice() {
            return VoiceEngine.firstStr(me, "notice");
        }
        int idleSecondsLeft() {
            return VoiceEngine.firstInt(me, -1,
                "idleSecondsRemaining");
        }
        boolean idleWarning() {
            return VoiceEngine.firstBool(me, "idleWarning");
        }
        int chatLatestSeq() {
            return chatInfo.optInt("latestSeq", 0);
        }
    }

    static String personId(JSONObject p) {
        return VoiceEngine.firstStr(p, "userId");
    }
    static String personName(JSONObject p) {
        String name = VoiceEngine.firstStr(p, "name");
        return name.isEmpty() ? "Member" : name;
    }
    /** 1-based seat number, or -1 when listening. */
    static int personSeat(JSONObject p) {
        return VoiceEngine.firstInt(p, -1, "seatNo");
    }
    static boolean personSpeaking(JSONObject p) {
        return VoiceEngine.firstBool(p, "speaking");
    }

    static String personLabel(JSONObject p, String myId) {
        StringBuilder sb = new StringBuilder(personName(p));
        if (!myId.isEmpty() && myId.equals(personId(p))) {
            sb.append(", you");
        }
        int seat = personSeat(p);
        boolean adminMic = VoiceEngine.firstBool(p, "adminMic")
            || seat >= 1000;
        if (personSpeaking(p)) {
            sb.append(", speaking now");
            if (adminMic) sb.append(", admin mic");
            else if (seat > 0) sb.append(", mic seat ").append(seat);
        } else if (adminMic) {
            sb.append(", admin mic");
            sb.append(VoiceEngine.firstBool(p, "micMuted")
                ? ", mic muted by admin" : ", mic open");
        } else if (seat > 0) {
            sb.append(", mic seat ").append(seat);
            sb.append(VoiceEngine.firstBool(p, "micMuted")
                ? ", mic muted by admin" : ", mic open");
        } else {
            sb.append(", listening");
        }
        if (VoiceEngine.firstBool(p, "musicOn")) {
            sb.append(", music playing");
        }
        if (VoiceEngine.firstBool(p, "isHost")) {
            sb.append(", host");
        }
        if (VoiceEngine.firstBool(p, "isModerator")) {
            sb.append(", moderator");
        }
        if (VoiceEngine.firstBool(p, "adminTag")) {
            // Own name plus actual-role tag (Owner/Admin).
            sb.append(ApiClient.tagSuffix(p));
        } else if (VoiceEngine.firstBool(p, "isAdmin")) {
            sb.append(", admin team");
        }
        if (VoiceEngine.firstBool(p, "handRaised")) {
            sb.append(", hand raised");
        }
        if (VoiceEngine.firstBool(p, "musicAllowed")) {
            sb.append(", can play music");
        }
        return sb.toString();
    }

    // ---------- heartbeat (survives leaving the room screen) ----------
    // Backend: POST /heartbeat {speaking, musicPlaying} every
    // heartbeatSeconds (5) while joined; it returns the full
    // state, and me.notice (idle release, admin mute, event
    // start) is delivered exactly once in that response, so the
    // response is always applied to the room screen when one
    // exists, even while another screen is showing.
    private static MainActivity heartbeatAct;
    private static RoomScreen activeRoom;
    private static final Handler heartbeatHandler =
        new Handler(Looper.getMainLooper());
    private static long lastHeartbeatAt;
    private static final Runnable heartbeatTick = new Runnable() {
        public void run() {
            if (VoiceEngine.get().isJoined() && heartbeatAct != null) {
                sendHeartbeat(false);
                heartbeatHandler.postDelayed(this, 5000);
            }
        }
    };

    static void startHeartbeat(MainActivity act) {
        heartbeatAct = act;
        heartbeatHandler.removeCallbacks(heartbeatTick);
        heartbeatHandler.postDelayed(heartbeatTick, 5000);
    }
    static void stopHeartbeat() {
        heartbeatHandler.removeCallbacks(heartbeatTick);
    }
    /** force=true sends now (speaking changed, seat taken...);
     *  otherwise identical heartbeats are throttled. */
    static void sendHeartbeat(boolean force) {
        if (heartbeatAct == null || !VoiceEngine.get().isJoined()) {
            return;
        }
        long now = System.currentTimeMillis();
        if (!force && now - lastHeartbeatAt < 900) return;
        lastHeartbeatAt = now;
        VoiceEngine engine = VoiceEngine.get();
        JSONObject body = ApiClient.body(
            "speaking", engine.heartbeatSpeaking(),
            "musicPlaying", engine.isMusicAudible());
        ApiClient.post(heartbeatAct, "/api/voice-room/heartbeat",
            body, new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    if (activeRoom != null) {
                        activeRoom.applyState(State.parse(data));
                        activeRoom.maybeReconnect();
                    }
                }
                public void onError(ApiClient.ApiException e) {
                    if (activeRoom != null
                            && e.status != 403
                            && e.status != 409) {
                        if (!activeRoom.netWasDown) {
                            activeRoom.hadSeatBeforeDrop =
                                activeRoom.state.mySeat() > 0
                                || VoiceEngine.get()
                                    .hasMicSeat();
                            activeRoom.wasHostBeforeDrop =
                                activeRoom.state.meHost()
                                || ApiClient.isAdmin();
                        }
                        activeRoom.netWasDown = true;
                    }
                    // Kicked / banned / room switched off: say so
                    // once on the room screen if it is showing.
                    if (activeRoom != null
                            && heartbeatAct.isCurrent(
                                activeRoom.screen)
                            && (e.status == 403 || e.status == 409)) {
                        activeRoom.screen.err(e.getMessage());
                    }
                }
            });
    }

    // ---------- room screen ----------
    /** Entry is always the rooms list first (owner
     *  2026-12-29); the old single permanent room is gone. */
    public static Ui.Screen room(final MainActivity act) {
        return roomsListScreen(act, false);
    }

    public static Ui.Screen room(final MainActivity act,
            final String roomId, final String title) {
        return new RoomScreen(act, roomId, title).screen;
    }

    private static final class RoomScreen {
        final MainActivity act;
        final Ui.Screen screen;
        final Handler handler = new Handler(Looper.getMainLooper());
        State state = new State();
        boolean stopped;
        boolean joining;
        boolean netWasDown;
        boolean reconnecting;
        boolean hadSeatBeforeDrop;
        boolean wasHostBeforeDrop;

        TextView statusLine;
        TextView recordingLine;
        TextView myMicLine;
        TextView idleLine;
        TextView musicLine;
        Button joinBtn;
        Button leaveBtn;
        Button seatBtn;
        Button muteBtn;
        Button readerMuteBtn;
        Button holdBtn;
        // Push-to-talk UI state (engine owns mode/held truth).
        boolean holdTouchActive;
        // True while the approved open cue is playing and the
        // mic is still closed; the mic opens only after it.
        boolean holdPendingOpen;
        int holdGeneration;
        long suppressHoldClickUntil;
        boolean lastMicBlocked;
        // Announcement held back while a PTT mic is open, so
        // screen-reader speech is never sent to the room;
        // spoken once on release instead.
        String pendingAnnounce = "";
        final Runnable holdWatchdog = new Runnable() {
            public void run() { holdWatchdogTick(); }
        };
        BroadcastReceiver screenOffReceiver;
        ViewTreeObserver.OnWindowFocusChangeListener
            windowFocusListener;
        boolean windowFocusWatching;
        // Reader mute: actual accessibility-speech playback
        // (API 26+) is authoritative; the focus-label estimate
        // is only the fallback for readers that expose no
        // accessibility playback / older Android.
        String lastFocusLabel = "";
        boolean readerWatcherRunning;
        boolean readerSpeechActive;
        boolean readerActualSeen;
        long readerEstimateUntil;
        AudioManager.AudioPlaybackCallback readerPlaybackCallback;
        AudioDeviceCallback readerDeviceCallback;
        final Runnable readerEstimatePoll = new Runnable() {
            public void run() { readerEstimateTick(); }
        };
        final Runnable readerUnmute = new Runnable() {
            public void run() {
                readerEstimateUntil = 0;
                evaluateReaderGate();
            }
        };
        Button handBtn;
        Button stillHereBtn;
        Button speakerBtn;
        Button recordBtn;
        LinearLayout peopleBox;
        LinearLayout seatsBox;
        LinearLayout adminMicsBox;
        Button musicAddBtn;
        Button listenersBtn;
        Button viewersBtn;
        LinearLayout chatBox;
        EditText chatField;
        VoiceNote roomVoice;
        String peopleSignature = "";
        String seatsSignature = "";
        String chatSignature = "";
        // Chat messages live outside state: GET /chat?after=seq.
        final java.util.List<JSONObject> chatMessages =
            new java.util.ArrayList<JSONObject>();
        // Optimistic own items (text/file/waiting saved
        // sends) in send order; paintChat re-adds them
        // after the server messages on every rebuild.
        final java.util.List<View> optimisticViews =
            new java.util.ArrayList<View>();
        boolean pendingRendered;
        int chatLastSeq;
        boolean chatLoading;
        String lastNotice = "";
        final Set<String> speakingIds = new HashSet<String>();
        boolean firstPaint = true;
        boolean wasRecording;
        int idleAnnouncedAt = Integer.MAX_VALUE;
        long lastSpeakingAnnounceAt;
        long seatClaimedAt;

        RoomScreen(final MainActivity act, String roomId,
                String title) {
            this.act = act;
            activeRoom = this;
            ApiClient.voiceRoomId = roomId == null ? "" : roomId;
            screen = new Ui.Screen(act,
                title == null || title.isEmpty()
                    ? "Live Voice Room" : title);
            // Owner layout (2026-12-21): mic seats in a grid at
            // the top, More options at the top right, messages
            // above the edit box with the latest nearest it, the
            // edit box fixed at the bottom (Attach at its left),
            // and the control line below the edit box, just above
            // the phone navigation buttons, with Leave/End call
            // at the far right end.
            Button moreBtn = Ui.barButton(act, "More options",
                new Ui.Action() {
                    public void run() { openMoreOptions(); }
                });
            moreBtn.setContentDescription("More options");
            // Viewers count in the middle of the header
            // (owner 2026-12-21); tapping it opens the list
            // of people in the room.
            viewersBtn = Ui.barButton(act, "0 in room",
                new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                Ui.Screen list = new Ui.Screen(
                                    act, "People in the room");
                                if (state.participants.length() == 0) {
                                    list.line(
                                        "Nobody is in the room yet.");
                                }
                                for (int i = 0;
                                        i < state.participants.length();
                                        i++) {
                                    JSONObject person = state
                                        .participants.optJSONObject(i);
                                    if (person != null) {
                                        list.line(personLabel(
                                            person, state.myId()));
                                    }
                                }
                                list.button("Back",
                                    new Ui.Action() {
                                        public void run() {
                                            act.navBack();
                                        }
                                    });
                                return list;
                            }
                        });
                    }
                });
            viewersBtn.setContentDescription(
                "People in the room. Tap to see the list.");
            screen.setHeaderMiddle(viewersBtn);
            screen.setHeaderRight(moreBtn);
            statusLine = screen.line("Loading the room.");
            String diag = VoiceEngine.lastDiag(act);
            if (!diag.isEmpty()) {
                screen.line("Voice join check, last steps: "
                    + diag);
            }
            recordingLine = screen.line("");
            recordingLine.setVisibility(android.view.View.GONE);
            if (ApiClient.isAdmin()) {
                screen.line("Admin monitoring. You are hidden "
                    + "from the listener list and can see "
                    + "everyone. "
                    + (ApiClient.isOwner(act)
                        ? "Take mic is available to you in "
                            + "every room."
                        : "Take mic appears only if the Owner "
                            + "turned Admin default mic on; "
                            + "otherwise you listen here and "
                            + "take a mic from the public app."));
            }
            screen.line(NOTICE);

            joinBtn = screen.button(ApiClient.isAdmin()
                    ? (ApiClient.isOwner(act)
                        ? "Join room, admin monitoring, Take mic"
                        : "Join room, admin monitoring, listen")
                    : "Join the voice room as listener",
                new Ui.Action() {
                    public void run() { join(); }
                });

            // Mic seats fixed under the header (owner
            // 2026-12-21): Back/viewers/More on top, mic lines
            // fixed below them, messages scroll underneath,
            // edit box and controls fixed at the bottom.
            LinearLayout micArea = new LinearLayout(act);
            micArea.setOrientation(LinearLayout.VERTICAL);
            micArea.setBackgroundColor(Ui.bgColor(act));
            int micPad = Ui.dp(act, 20);
            micArea.setPadding(micPad, Ui.dp(act, 4), micPad, 0);
            android.widget.TextView micHeading =
                Ui.headingText(act, "Mic seats", 20);
            micArea.addView(micHeading,
                Ui.matchWrapParams(act, 4));
            seatsBox = new LinearLayout(act);
            seatsBox.setOrientation(LinearLayout.VERTICAL);
            micArea.addView(seatsBox,
                Ui.matchWrapParams(act, 4));
            adminMicsBox = new LinearLayout(act);
            adminMicsBox.setOrientation(LinearLayout.VERTICAL);
            micArea.addView(adminMicsBox,
                Ui.matchWrapParams(act, 4));
            screen.fixedTop = micArea;

            myMicLine = screen.line("You are not in the room yet.");
            idleLine = screen.line("");
            idleLine.setVisibility(android.view.View.GONE);
            stillHereBtn = screen.button(
                "How to keep my mic seat", new Ui.Action() {
                    public void run() {
                        screen.info("Speak now to keep your mic "
                            + "seat. A silent seat is freed so "
                            + "someone else can speak. You can "
                            + "take a seat again any time.");
                    }
                });
            stillHereBtn.setVisibility(android.view.View.GONE);

            screen.subheading("People in the room");
            peopleBox = new LinearLayout(act);
            peopleBox.setOrientation(LinearLayout.VERTICAL);
            screen.add(peopleBox);
            peopleBox.addView(Ui.loadingText(act));

            buildChatSection();
            // Voice messages in rooms follow Feature Control
            // (Off now; when On, people in all rooms get the
            // voice button beside the edit box, settled
            // structure: Attach, edit box, Voice/Send).
            if (FeatureStates.isOn(act,
                    FeatureStates.CHAT_VOICE_VOICEROOM)) {
                roomVoice = VoiceNote.addTo(act, screen,
                    "/api/voice-room/chat/voice",
                    new VoiceNote.SentListener() {
                        public void onSending(long durationMs) {}
                        public void onSendFailed(String message) {}
                        public void onSent(JSONObject message) {
                            if (message != null
                                    && message.length() > 0) {
                                JSONObject inner = message
                                    .optJSONObject("message");
                                addChatMessage(inner != null
                                    ? inner : message);
                                chatSignature = "";
                                paintChat();
                            } else {
                                loadChat();
                            }
                        }
                    });
            }
            screen.placeStatus();
            screen.button("Back. The room keeps playing",
                new Ui.Action() {
                    public void run() { act.navBack(); }
                });
            buildBottomBar();

            VoiceEngine.get().setListener(new VoiceEngine.Listener() {
                public void onSpeakingChanged(boolean speaking) {
                    sendHeartbeat(false);
                    if (act.isCurrent(screen)) paintMyMic();
                }
                public void onConnection(String message) {
                    if (act.isCurrent(screen)) screen.info(message);
                    paint();
                }
                public void onMusic(String message) {
                    if (act.isCurrent(screen)) screen.info(message);
                    paintMusic();
                    sendHeartbeat(true);
                }
            });

            final Runnable[] poll = new Runnable[1];
            poll[0] = new Runnable() {
                public void run() {
                    if (stopped) return;
                    // Battery/network audit: while joined, the
                    // 5-second heartbeat already returns and
                    // applies the full state (seats, notices,
                    // chat sequence), so a second state GET
                    // here was pure duplication. This poll now
                    // refreshes only before joining, and never
                    // while the app is in the background (the
                    // heartbeat keeps presence; returning to
                    // the front refreshes within one tick).
                    if (act.isCurrent(screen) && act.isForeground()
                            && !VoiceEngine.get().isJoined()) {
                        refresh(false);
                    }
                    handler.postDelayed(poll[0], 5000);
                }
            };
            handler.postDelayed(poll[0], 5000);
            screen.onHide = new Runnable() {
                public void run() {
                    stopped = true;
                    handler.removeCallbacks(poll[0]);
                    // Leaving this screen must never leave a
                    // PTT mic open or a reader gate stuck:
                    // release the hold (baseline muted), stop
                    // every watcher/receiver this screen owns.
                    // The room itself keeps playing as before.
                    endHold();
                    if (!VoiceEngine.get().isJoined()) {
                        act.getWindow().clearFlags(android.view
                            .WindowManager.LayoutParams
                            .FLAG_KEEP_SCREEN_ON);
                    }
                    stopReaderWatcher();
                    unregisterHoldGuards();
                    lastFocusLabel = "";
                }
            };
            screen.onResume = new Runnable() {
                public void run() {
                    stopped = false;
                    Attachments.flushPending(act);
                    handler.removeCallbacks(poll[0]);
                    handler.postDelayed(poll[0], 5000);
                    registerHoldGuards();
                    startReaderWatcher();
                    refresh(false);
                    paint();
                }
            };
            paintReaderMute();
            registerHoldGuards();
            startReaderWatcher();
            refresh(true);
            paint();
        }

        /** Fixed bottom area: edit row (Attach, edit box, Send)
         *  above the control line. Control line order, left to
         *  right: mute, add music, screen-reader auto-mute, hold
         *  to talk (only with a mic seat/stage), raise hand, mic
         *  seat, listeners total, Leave/End call at the far
         *  right end. */
        void buildBottomBar() {
            LinearLayout bar = new LinearLayout(act);
            bar.setOrientation(LinearLayout.VERTICAL);
            bar.setBackgroundColor(Ui.bgColor(act));

            LinearLayout composeRow = Ui.barRow(act);
            if (Attachments.visible(act,
                    FeatureStates.CHAT_FILES_VOICEROOM)) {
                // Attach here too; Send only, no voice-message
                // button in the room. Polls are Public chat only.
                Button attachBtn = Attachments.button(act, screen,
                    "/api/voice-room/chat/attach",
                    FeatureStates.CHAT_FILES_VOICEROOM,
                    new Attachments.CaptionSource() {
                        public String caption() {
                            String text = chatField.getText()
                                .toString().trim();
                            chatField.setText("");
                            return text;
                        }
                    },
                    new Attachments.SentListener() {
                        final java.util.Map<String, View>
                            sendingItems =
                            new java.util.HashMap<String, View>();
                        public boolean onSending(
                                JSONObject optimistic,
                                String transferId) {
                            if (chatBox == null) return false;
                            android.widget.LinearLayout item =
                                Attachments.addOptimisticItem(
                                    act, screen, optimistic,
                                    transferId);
                            sendingItems.put(transferId, item);
                            optimisticViews.add(item);
                            chatBox.addView(item,
                                Ui.matchWrapParams(act, 0));
                            return true;
                        }
                        public void onSentItem(
                                JSONObject message,
                                String transferId) {
                            View item = sendingItems.remove(
                                transferId);
                            if (item != null) {
                                optimisticViews.remove(item);
                                if (chatBox != null) {
                                    chatBox.removeView(item);
                                }
                            }
                            if (message != null
                                    && message.length() > 0) {
                                addChatMessage(message);
                                chatSignature = "";
                                paintChat();
                            } else {
                                loadChat();
                            }
                        }
                        public void onSendCancelled(
                                JSONObject optimistic,
                                String transferId) {
                            View item = sendingItems.remove(
                                transferId);
                            if (item != null) {
                                optimisticViews.remove(item);
                                if (chatBox != null) {
                                    chatBox.removeView(item);
                                }
                            }
                        }
                        public void onSendError(
                                JSONObject optimistic,
                                String transferId,
                                String message) {
                            View item = sendingItems.get(
                                transferId);
                            if (item != null) {
                                Attachments.markSendingError(
                                    item, message);
                            }
                        }
                    });
                composeRow.addView(attachBtn,
                    Ui.barParams(act, 0.55f));
            }
            chatField = Ui.makeField(act,
                "Write a room chat message", Ui.INPUT_MULTILINE);
            chatField.setHint("Write message, or Add caption "
                + "then Attach");
            chatField.setMinLines(1);
            chatField.setMaxLines(4);
            composeRow.addView(chatField, Ui.barParams(act, 2f));
            final Button sendBtn = Ui.barButton(act,
                roomVoice != null ? VoiceNote.VOICE_LABEL
                    : "Send",
                new Ui.Action() {
                    public void run() {
                        if (roomVoice != null && chatField
                                .getText().toString().trim()
                                .isEmpty()) {
                            roomVoice.composeAction();
                            return;
                        }
                        sendChat();
                    }
                });
            sendBtn.setContentDescription(roomVoice != null
                ? "Voice message. Press and hold to record, "
                    + "release to send. Type a message to "
                    + "change this to Send."
                : "Send room chat message");
            if (roomVoice != null) {
                final Runnable refreshSend =
                    new Runnable() {
                        public void run() {
                            if (roomVoice.isHoldRecording()) {
                                return;
                            }
                            boolean empty = chatField.getText()
                                .toString().trim().isEmpty();
                            Ui.setBarLabel(sendBtn, empty
                                ? (roomVoice.composeBusy()
                                    ? "Send"
                                    : VoiceNote.VOICE_LABEL)
                                : "Send");
                            sendBtn.setContentDescription(empty
                                ? "Voice message. Press and "
                                    + "hold to record, release "
                                    + "to send. Type a message "
                                    + "to change this to Send."
                                : "Send room chat message");
                        }
                    };
                roomVoice.setComposeRefresh(refreshSend);
                chatField.addTextChangedListener(
                    new android.text.TextWatcher() {
                        public void beforeTextChanged(
                                CharSequence c, int a, int b,
                                int d) {}
                        public void onTextChanged(
                                CharSequence c, int a, int b,
                                int d) {}
                        public void afterTextChanged(
                                android.text.Editable e) {
                            refreshSend.run();
                        }
                    });
            }
            composeRow.addView(sendBtn, Ui.barParams(act, 0.55f));
            if (roomVoice != null) {
                roomVoice.bindComposeButton(sendBtn);
            }
            bar.addView(composeRow);

            LinearLayout controls = Ui.barRow(act);
            muteBtn = Ui.barButton(act, "Mute", new Ui.Action() {
                public void run() { toggleMute(); }
            });
            controls.addView(muteBtn, Ui.barParams(act, 1f));
            musicAddBtn = Ui.barButton(act, "Music",
                new Ui.Action() {
                    public void run() { pickMusic(); }
                });
            musicAddBtn.setContentDescription(
                "Add music to play in the room");
            controls.addView(musicAddBtn, Ui.barParams(act, 1f));
            readerMuteBtn = Ui.barButton(act, "Reader mute",
                new Ui.Action() {
                    public void run() { toggleReaderMute(); }
                });
            controls.addView(readerMuteBtn, Ui.barParams(act, 1f));
            // Hold to talk sits beside Mute/Reader mute and
            // is always visible (paintHoldToTalk);
            // bindHoldButton replaces the plain click action
            // with press-and-hold handling.
            holdBtn = Ui.barButton(act, "Hold", new Ui.Action() {
                public void run() { holdClicked(); }
            });
            holdBtn.setContentDescription(
                "Hold to talk. Request a mic first; with a mic, "
                + "press and hold to speak, release to mute.");
            bindHoldButton();
            controls.addView(holdBtn, Ui.barParams(act, 1f));
            handBtn = Ui.barButton(act, "Hand", new Ui.Action() {
                public void run() { toggleHand(); }
            });
            controls.addView(handBtn, Ui.barParams(act, 1f));
            seatBtn = Ui.barButton(act, "Mic seat",
                new Ui.Action() {
                    public void run() { toggleSeat(-1); }
                });
            controls.addView(seatBtn, Ui.barParams(act, 1f));
            listenersBtn = Ui.barButton(act, "Listeners",
                new Ui.Action() {
                    public void run() {
                        screen.info(listenersLabel());
                    }
                });
            controls.addView(listenersBtn, Ui.barParams(act, 1f));
            leaveBtn = Ui.barButton(act, "End call",
                new Ui.Action() {
                    public void run() { leave(); }
                });
            leaveBtn.setContentDescription(
                "Leave the voice room, end call");
            controls.addView(leaveBtn, Ui.barParams(act, 1f));
            bar.addView(controls);
            screen.bottomBar = bar;
        }

        String listenersLabel() {
            int listeners = state.listening >= 0
                ? state.listening : 0;
            return "Total " + listeners
                + (listeners == 1 ? " listener" : " listeners")
                + " in the room, total "
                + (state.seated >= 0 ? state.seated : 0)
                + " of " + state.seatCount + " mic seats taken.";
        }

        /** Short visible word on the control line, full label
         *  for TalkBack. */
        static void barRelabel(Button btn, String shortText,
                String fullLabel) {
            if (btn == null) return;
            // Skip identical rewrites: paint runs on every
            // heartbeat, and rewriting a focused button's
            // label can make the screen reader speak it again
            // (fatal while a PTT mic is held open).
            CharSequence text = btn.getText();
            CharSequence desc = btn.getContentDescription();
            if (shortText.equals(text == null ? "" : text.toString())
                    && fullLabel.equals(
                        desc == null ? "" : desc.toString())) {
                return;
            }
            btn.setText(shortText);
            btn.setContentDescription(fullLabel);
        }

        /** More options (top right): music controls, speaker,
         *  recording, events, announce toggle, and for
         *  the Admin app the extra admin controls. Polls are
         *  Public chat only (More options > Polls there). */
        void openMoreOptions() {
            act.navShow(new Ui.Factory() {
                public Ui.Screen create() {
                    return moreOptionsScreen();
                }
            });
        }

        Ui.Screen moreOptionsScreen() {
            final Ui.Screen more =
                new Ui.Screen(act, "More options");
            if (ApiClient.isAdmin()) {
                more.subheading("Admin controls");
                more.button("Admin controls",
                    new Ui.Action() {
                        public void run() {
                            act.navShow(new Ui.Factory() {
                                public Ui.Screen create() {
                                    return VoiceRoomAdmin
                                        .controls(act);
                                }
                            });
                        }
                    });
                if (ApiClient.can(act, "voiceRoomRecording")
                        && state.eventActive()) {
                    more.hint("Recording is only during an "
                        + "approved event, saved as a file on "
                        + "this phone only. The room is told "
                        + "before it starts.");
                    recordBtn = more.button(
                        "Start recording the room",
                        new Ui.Action() {
                            public void run() {
                                toggleRecording();
                            }
                        });
                }
            }
            if (state.meHost() || ApiClient.isAdmin()) {
                more.subheading("Mic requests");
                more.button("Mic requests, accept or reject",
                    new Ui.Action() {
                        public void run() {
                            act.navShow(new Ui.Factory() {
                                public Ui.Screen create() {
                                    return micRequestsScreen(
                                        act);
                                }
                            });
                        }
                    });
            }
            if (state.meHost() || ApiClient.isAdmin()) {
                more.subheading("Host");
                more.button("End room for everyone",
                    new Ui.Action() {
                        public void run() {
                            Ui.confirm(act,
                                "End the room for everyone? "
                                + "Leave only takes you out; "
                                + "End room takes everyone "
                                + "out.",
                                new Ui.Action() {
                                    public void run() {
                                        ApiClient.post(act,
                                            "/api/voice-room/end",
                                            new JSONObject(),
                                            new ApiClient
                                                .Callback() {
                                                public void onOk(
                                                        JSONObject d) {
                                                    leave();
                                                }
                                                public void onError(
                                                        ApiClient
                                                        .ApiException e) {
                                                    screen.err(
                                                        e.getMessage());
                                                }
                                            });
                                    }
                                });
                        }
                    });
            }
            more.subheading("Room");
            more.button("Report voice room", new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return reportRoom(act);
                        }
                    });
                }
            });
            speakerBtn = more.button(
                "Sound: speaker. Tap for earpiece",
                new Ui.Action() {
                    public void run() {
                        boolean on = !VoiceEngine.get()
                            .isSpeakerOn();
                        VoiceEngine.get().setSpeakerOn(on);
                        paintSpeaker();
                        more.ok(on
                            ? "Sound is on the speaker."
                            : "Sound is on the earpiece. "
                                + "Hold the phone to your ear.");
                    }
                });
            paintSpeaker();
            chatAnnounceBtn = more.button(
                "Announce new chat messages", new Ui.Action() {
                    public void run() {
                        boolean on = !ApiClient.prefBool(act,
                            "bcw_voice_chat_announce");
                        ApiClient.putPrefBool(act,
                            "bcw_voice_chat_announce", on);
                        more.ok(on
                            ? "New room chat messages will be "
                                + "announced."
                            : "New room chat messages will stay "
                                + "quiet and not interrupt sound.");
                        paintChatAnnounce();
                    }
                });
            paintChatAnnounce();
            if (!ApiClient.isAdmin() && state.eventActive()
                    && state.meHost()) {
                more.subheading("Event recording");
                more.hint("You host this approved event. "
                    + "Recording saves on this phone only and "
                    + "the whole room is told before it starts.");
                recordBtn = more.button(
                    "Start recording the room",
                    new Ui.Action() {
                        public void run() {
                            toggleRecording();
                        }
                    });
            }
            buildMusicSection(more);
            more.placeStatus();
            more.button("Back", new Ui.Action() {
                public void run() { act.navBack(); }
            });
            paintMusic();
            if (recordBtn != null) {
                Ui.relabel(recordBtn,
                    VoiceEngine.get().isRecording()
                        ? "Stop recording and save the file"
                        : "Start recording the room");
            }
            return more;
        }

        void pickMusic() {
            if (!state.meCanMusic()) {
                screen.info(musicNotAllowed());
                return;
            }
            if (!VoiceEngine.get().hasMicSeat()) {
                screen.info("Take a mic seat first. Music "
                    + "plays through your mic seat, mixed with "
                    + "your voice.");
                return;
            }
            act.pickFile(new String[]{"audio/*"},
                new MainActivity.UriCallback() {
                    public void run(Uri uri) {
                        if (uri == null) return;
                        String name = displayName(act, uri);
                        VoiceEngine.get().playMusic(uri, name);
                        paintMusic();
                        screen.ok("Music playing in the room: "
                            + name);
                    }
                });
        }

        void refresh(final boolean announceError) {
            ApiClient.get(act, "/api/voice-room/state", true,
                new ApiClient.Callback() {
                    public void onOk(JSONObject data) {
                        applyState(State.parse(data));
                    }
                    public void onError(ApiClient.ApiException e) {
                        if (announceError && act.isCurrent(screen)) {
                            screen.err("The voice room could not "
                                + "load. " + e.getMessage());
                        }
                    }
                });
        }

        void applyState(State newState) {
            state = newState;
            VoiceEngine engine = VoiceEngine.get();
            engine.setEventHost(state.meHost());
            boolean anyRemoteSpeaking = false;
            Set<String> nowSpeaking = new HashSet<String>();
            StringBuilder newSpeakers = new StringBuilder();
            for (int i = 0; i < state.participants.length(); i++) {
                JSONObject p = state.participants.optJSONObject(i);
                if (p == null || !personSpeaking(p)) continue;
                String id = personId(p);
                if (!id.isEmpty() && id.equals(state.myId())) continue;
                anyRemoteSpeaking = true;
                nowSpeaking.add(id.isEmpty() ? personName(p) : id);
                if (!firstPaint
                        && !speakingIds.contains(
                            id.isEmpty() ? personName(p) : id)) {
                    if (newSpeakers.length() > 0) {
                        newSpeakers.append(", ");
                    }
                    newSpeakers.append(personName(p));
                }
            }
            engine.setRemoteSpeaking(anyRemoteSpeaking);
            speakingIds.clear();
            speakingIds.addAll(nowSpeaking);
            // Sync the server block FIRST: admin mute, mic ban,
            // listen-only, or an event where I am not a granted
            // host/stage. Blocking ends any PTT hold and mutes
            // the baseline before anything is announced, and
            // neither Unmute nor Hold to talk can override it.
            // Unblocking never opens the mic by itself.
            boolean blocked = state.meMicBlocked();
            boolean blockStarted = blocked && !lastMicBlocked;
            lastMicBlocked = blocked;
            if (blocked != engine.isMicBlocked()) {
                boolean wasHeld = engine.isPttHeld()
                    || holdPendingOpen;
                engine.setMicBlocked(blocked);
                if (wasHeld) endHoldUi();
            }
            if (blockStarted && engine.isJoined()
                    && engine.hasMicSeat() && act.isCurrent(screen)) {
                screen.info(state.micBlockedReason()
                    + " You can still listen.");
            }
            // Server may have freed my seat (idle/event/removed).
            if (engine.isJoined() && engine.hasMicSeat()
                    && state.meJoined() && state.mySeat() < 0
                    && state.participants.length() > 0
                    && System.currentTimeMillis() - seatClaimedAt
                        > 15000) {
                endHold();
                engine.setMicSeat(false);
                evaluateReaderGate();
                if (act.isCurrent(screen)) {
                    screen.info("Your mic seat was released. "
                        + "You are listening now. "
                        + "Take a seat again any time.");
                }
            }
            long now = System.currentTimeMillis();
            // Nothing is announced into an open PTT mic: who-is-
            // speaking is skipped while held, recording/notice
            // wait until release (pendingAnnounce).
            if (newSpeakers.length() > 0 && act.isCurrent(screen)
                    && !engine.isPttHeld() && !holdPendingOpen
                    && now - lastSpeakingAnnounceAt > 3000) {
                lastSpeakingAnnounceAt = now;
                screen.announce(newSpeakers + " speaking.");
            }
            if (state.recordingOn() != wasRecording) {
                wasRecording = state.recordingOn();
                if (!firstPaint && act.isCurrent(screen)) {
                    announceUnlessHeld(wasRecording
                        ? "Recording has started in this room."
                        : "Recording has stopped.");
                }
            }
            // One-time server notice (idle release, admin mute,
            // event start, seat removed...).
            String notice = state.meNotice();
            if (notice.isEmpty()) lastNotice = "";
            if (!notice.isEmpty() && !notice.equals(lastNotice)) {
                lastNotice = notice;
                if (act.isCurrent(screen)) {
                    announceUnlessHeld(notice);
                }
            }
            if (engine.isJoined()) {
                engine.pullRemoteTracks(state.raw);
                if (state.chatLatestSeq() > chatLastSeq) {
                    loadChat();
                }
            }
            firstPaint = false;
            paint();
        }

        void paint() {
            VoiceEngine engine = VoiceEngine.get();
            boolean joined = engine.isJoined();
            int listeners = state.listening >= 0 ? state.listening : 0;
            int speakers = state.seated >= 0 ? state.seated : 0;
            if (state.listening < 0 || state.seated < 0) {
                listeners = 0;
                speakers = 0;
                for (int i = 0;
                        i < state.participants.length(); i++) {
                    JSONObject p =
                        state.participants.optJSONObject(i);
                    if (p == null) continue;
                    if (personSeat(p) > 0) speakers++;
                    else listeners++;
                }
            }
            StringBuilder status = new StringBuilder();
            status.append(presentLabel("Live Voice Room",
                state.present));
            status.append(", total ").append(listeners)
                .append(listeners == 1 ? " listener" : " listeners");
            status.append(", total ").append(speakers)
                .append(" of ").append(state.seatCount)
                .append(" mic seats taken");
            if (state.handsRaised > 0) {
                status.append(", total ").append(state.handsRaised)
                    .append(state.handsRaised == 1
                        ? " hand raised" : " hands raised");
            }
            if (state.eventActive()) {
                status.append(". Event is live");
                String title = state.eventTitle();
                if (!title.isEmpty()) status.append(": ").append(title);
                status.append(". Only granted hosts can use "
                    + "the mic and music");
            } else if (state.eventScheduled()) {
                status.append(". Event scheduled");
                String title = state.eventTitle();
                if (!title.isEmpty()) status.append(": ").append(title);
                String starts = ApiClient.fmtDate(
                    VoiceEngine.firstStr(state.event, "startsAt"));
                if (!starts.isEmpty()) {
                    status.append(", starts ").append(starts);
                }
            }
            if (joined && state.rtcSetupNeeded()) {
                status.append(". Live voice is not set up on the "
                    + "server yet, so there is no sound yet. "
                    + "Seats and chat still work");
            }
            status.append(joined
                ? ". You are in the room."
                : ". You are not in the room yet.");
            statusLine.setText(status.toString());

            if (state.recordingOn()) {
                String notice = state.recordingNotice();
                recordingLine.setText(notice.isEmpty()
                    ? "Recording is on in this room. Your voice "
                        + "may be saved in that recording."
                    : notice);
                recordingLine.setVisibility(android.view.View.VISIBLE);
            } else {
                recordingLine.setVisibility(android.view.View.GONE);
            }

            joinBtn.setVisibility(joined
                ? android.view.View.GONE : android.view.View.VISIBLE);
            if (leaveBtn != null) {
                leaveBtn.setVisibility(joined
                    ? android.view.View.VISIBLE
                    : android.view.View.GONE);
            }
            if (viewersBtn != null) {
                int inRoom = state.participants.length();
                viewersBtn.setText(inRoom + " in room");
                viewersBtn.setContentDescription(inRoom
                    + (inRoom == 1 ? " person" : " people")
                    + " in the room. Tap to see the list.");
            }
            barRelabel(listenersBtn,
                "Listeners " + listeners,
                listenersLabel() + " Tap to hear this again.");
            paintMyMic();
            paintSpeaker();
            if (recordBtn != null) {
                Ui.relabel(recordBtn, engine.isRecording()
                    ? "Stop recording and save the file"
                    : "Start recording the room");
            }
            // Screen stays awake while participating in a
            // Voice Room / holding Hold to talk (owner
            // 2026-12-29 evening: timeout ended Hold).
            if (joined || engine.isPttHeld()) {
                act.getWindow().addFlags(android.view
                    .WindowManager.LayoutParams
                    .FLAG_KEEP_SCREEN_ON);
            }
            paintPeople();
            paintSeats();
            paintChat();
            paintMusic();
            paintIdle();
        }

        void paintMyMic() {
            VoiceEngine engine = VoiceEngine.get();
            if (!engine.isJoined()) {
                myMicLine.setText("You are not in the room yet. "
                    + "Join as a listener first.");
                barRelabel(seatBtn, "Mic seat",
                    "Take a mic seat");
                barRelabel(muteBtn, "Mute", "Mute my mic");
            } else if (!engine.hasMicSeat()
                    && ApiClient.isAdmin()) {
                myMicLine.setText(state.adminPanelTakeMic()
                    ? "Admin monitoring. You are hidden from "
                        + "the listener list. Tap Take mic "
                        + "to speak."
                    : "Admin monitoring. You are hidden from "
                        + "the listener list and listening "
                        + "only. Take mic is off for Admin "
                        + "panel; take a mic from the public "
                        + "app, or the Owner can turn Admin "
                        + "default mic on.");
                barRelabel(seatBtn,
                    state.adminPanelTakeMic()
                        ? "Take mic" : "Mic seat",
                    state.adminPanelTakeMic()
                        ? "Take mic"
                        : "Take mic is off in Admin panel. "
                            + "You are listening only");
                barRelabel(muteBtn, "Mute",
                    "Mute my mic. Take mic first");
            } else if (!engine.hasMicSeat()) {
                myMicLine.setText("You are listening. "
                    + "Your mic is off."
                    + (state.meModerator()
                        ? " You are a moderator in this room."
                        : ""));
                barRelabel(seatBtn, "Mic seat",
                    "Take a mic seat");
                barRelabel(muteBtn, "Mute",
                    "Mute my mic. Take a mic seat first");
            } else if (engine.isMicMuted()) {
                myMicLine.setText("You have a mic seat"
                    + (state.mySeat() >= 1000 ? ", admin mic"
                        : state.mySeat() > 0
                        ? ", seat " + state.mySeat() : "")
                    + ". Your mic is muted. Nobody can hear you."
                    + (engine.isMicBlocked()
                        ? " " + state.micBlockedReason()
                        : engine.isPttMode()
                        ? " Push-to-talk is on: hold Hold to talk "
                            + "to speak, release to mute. Tap "
                            + "Unmute to leave push-to-talk."
                        : ""));
                barRelabel(seatBtn, "Release",
                    "Release my mic seat");
                barRelabel(muteBtn, "Unmute",
                    engine.isMicBlocked()
                        ? "Unmute my mic. "
                            + state.micBlockedReason()
                        : engine.isPttMode()
                        ? "Unmute my mic and leave push-to-talk"
                        : "Unmute my mic");
            } else if (engine.isPttHeld()) {
                myMicLine.setText("You have a mic seat. "
                    + "Push-to-talk: your mic is open while you "
                    + "hold Hold to talk. Release to mute.");
                barRelabel(seatBtn, "Release",
                    "Release my mic seat");
                barRelabel(muteBtn, "Mute", "Mute my mic");
            } else if (engine.isSpeaking()) {
                myMicLine.setText("You have a mic seat. "
                    + "You are speaking now. The room can hear you.");
                barRelabel(seatBtn, "Release",
                    "Release my mic seat");
                barRelabel(muteBtn, "Mute", "Mute my mic");
            } else {
                myMicLine.setText("You have a mic seat. "
                    + "Your mic is open. Only your speech is sent; "
                    + "silence sends almost nothing, to save data.");
                barRelabel(seatBtn, "Release",
                    "Release my mic seat");
                barRelabel(muteBtn, "Mute", "Mute my mic");
            }
            barRelabel(handBtn,
                state.meHandRaised() ? "Hand down" : "Hand",
                state.meHandRaised()
                    ? "Lower hand" : "Raise hand");
            paintHoldToTalk();
        }

        /** Hold to talk is permanently visible in the room
         *  control line (owner phone test 2026-12-29); without
         *  a mic its label explains requesting a mic first.
         *  Its label is never rewritten while held: changing a
         *  focused button's label can make the screen reader
         *  speak into the open mic. State is spoken on focus
         *  before the hold and after release instead. */
        void paintHoldToTalk() {
            if (holdBtn == null) return;
            VoiceEngine engine = VoiceEngine.get();
            if (holdBtn.getVisibility() != View.VISIBLE) {
                holdBtn.setVisibility(View.VISIBLE);
            }
            if (engine.isPttHeld() || holdPendingOpen) return;
            if (!engine.isJoined() || !engine.hasMicSeat()) {
                barRelabel(holdBtn, "Hold",
                    "Hold to talk. You do not have a mic yet. "
                    + "Tap a mic seat to request it from the "
                    + "host; when you have a mic, press and "
                    + "hold Hold to talk to speak, release "
                    + "to mute.");
                return;
            }
            String label;
            if (engine.isMicBlocked()) {
                label = "Hold to talk. " + state.micBlockedReason()
                    + " Holding will not open your mic.";
            } else if (engine.isPttMode()) {
                label = "Hold to talk, push-to-talk on, mic "
                    + "muted. Press and hold, or double-tap and "
                    + "hold with screen reader, to speak. "
                    + "Release to mute. Tap Unmute to leave "
                    + "push-to-talk.";
            } else if (engine.isMicMuted()) {
                label = "Hold to talk, mic muted. Press and "
                    + "hold, or double-tap and hold with screen "
                    + "reader: your mic opens only while held, "
                    + "then stays muted. Tap Unmute to leave "
                    + "push-to-talk.";
            } else {
                label = "Hold to talk, mic open. Press and "
                    + "hold, or double-tap and hold with screen "
                    + "reader: mic stays open while held, then "
                    + "mutes and stays muted until you hold "
                    + "again or tap Unmute.";
            }
            barRelabel(holdBtn, "Hold", label);
        }

        void paintSpeaker() {
            if (speakerBtn == null) return;
            Ui.relabel(speakerBtn, VoiceEngine.get().isSpeakerOn()
                ? "Sound: speaker. Tap for earpiece"
                : "Sound: earpiece. Tap for speaker");
        }

        void paintIdle() {
            int left = state.idleSecondsLeft();
            if (!VoiceEngine.get().hasMicSeat() || left < 0
                    || !state.idleWarning()) {
                idleLine.setVisibility(android.view.View.GONE);
                stillHereBtn.setVisibility(android.view.View.GONE);
                if (!state.idleWarning()) {
                    idleAnnouncedAt = Integer.MAX_VALUE;
                }
                return;
            }
            idleLine.setText("Your mic has been quiet. "
                + "Your seat will be freed in about " + left
                + " seconds unless you speak.");
            idleLine.setVisibility(android.view.View.VISIBLE);
            stillHereBtn.setVisibility(android.view.View.VISIBLE);
            if (idleAnnouncedAt > left && act.isCurrent(screen)) {
                idleAnnouncedAt = left;
                screen.announce("Your mic seat will be freed in "
                    + "about " + left + " seconds. "
                    + "Speak to keep it.");
            }
        }

        void paintPeople() {
            StringBuilder sig = new StringBuilder();
            for (int i = 0; i < state.participants.length(); i++) {
                JSONObject p = state.participants.optJSONObject(i);
                if (p != null) {
                    sig.append(personLabel(p, state.myId())).append('|');
                }
            }
            if (sig.toString().equals(peopleSignature)) return;
            peopleSignature = sig.toString();
            peopleBox.removeAllViews();
            if (state.participants.length() == 0) {
                peopleBox.addView(Ui.lineText(act,
                    "Nobody is in the room yet."));
                return;
            }
            for (int i = 0; i < state.participants.length(); i++) {
                final JSONObject p =
                    state.participants.optJSONObject(i);
                if (p == null) continue;
                screen.buttonIn(peopleBox,
                    personLabel(p, state.myId()), 0, new Ui.Action() {
                        public void run() {
                            act.navShow(new Ui.Factory() {
                                public Ui.Screen create() {
                                    return person(act, p, state);
                                }
                            });
                        }
                    });
            }
            Ui.applyTheme(peopleBox);
        }

        /** Occupied mic tap (owner order 2026-12-22): ordinary
         *  members go straight to that person's profile;
         *  Owner/Admin keep the person and moderation screen. */
        void openMicPerson(final JSONObject person) {
            if (person == null) return;
            final boolean moderation = ApiClient.isAdmin()
                || FeatureStates.adminTagged(act);
            act.navShow(new Ui.Factory() {
                public Ui.Screen create() {
                    if (moderation) {
                        return person(act, person, state);
                    }
                    return PublicScreens.memberProfile(act,
                        personId(person), personName(person));
                }
            });
        }

        void paintSeats() {
            // Owner design (2026-12-21): 12 member mics in a
            // grid, 4 in a row x 3 rows (Extra controls can
            // choose 3 in a row or a list). TalkBack swiping
            // moves from one mic to the next in seat order:
            // the cells are added row by row, seat 1 to 12, and
            // each cell is one swipe stop with the full label
            // (name, speaking, mic muted/open, moderator/host).
            // Admin mics stay outside the member grid, below it.
            String layout = InterfaceConfig.voiceRoomMicLayout(act);
            int perRow = "list".equals(layout) ? 1
                : "grid3".equals(layout) ? 3 : 4;
            JSONObject[] bySeat = new JSONObject[state.seatCount];
            for (int i = 0; i < state.seats.length(); i++) {
                JSONObject seatObj = state.seats.optJSONObject(i);
                if (seatObj == null) continue;
                int seatNo = seatObj.optInt("seatNo", i + 1);
                if (seatNo < 1 || seatNo > state.seatCount) continue;
                if (seatObj.optBoolean("occupied", false)) {
                    bySeat[seatNo - 1] = seatObj;
                }
            }
            StringBuilder sig = new StringBuilder(layout);
            for (int i = 0; i < state.seatCount; i++) {
                sig.append('|').append(bySeat[i] == null ? ""
                    : seatLabel(i + 1, bySeat[i]));
            }
            // Admin mics signature.
            java.util.List<JSONObject> adminMics =
                new java.util.ArrayList<JSONObject>();
            for (int i = 0; i < state.participants.length(); i++) {
                JSONObject p =
                    state.participants.optJSONObject(i);
                if (p == null) continue;
                if (VoiceEngine.firstBool(p, "adminMic")
                        || personSeat(p) >= 1000) {
                    adminMics.add(p);
                    sig.append("|admin:")
                        .append(personLabel(p, state.myId()));
                }
            }
            if (sig.toString().equals(seatsSignature)) return;
            seatsSignature = sig.toString();
            seatsBox.removeAllViews();
            LinearLayout row = null;
            for (int i = 0; i < state.seatCount; i++) {
                if (i % perRow == 0) {
                    row = new LinearLayout(act);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    seatsBox.addView(row,
                        Ui.matchWrapParams(act, 6));
                }
                final int seatNo = i + 1;
                final JSONObject seatObj = bySeat[i];
                Button cell;
                if (seatObj == null) {
                    cell = Ui.barButton(act,
                        "Mic " + seatNo + " empty",
                        new Ui.Action() {
                            public void run() {
                                toggleSeat(seatNo);
                            }
                        });
                    cell.setContentDescription("Mic seat "
                        + seatNo + ", empty. Tap to take it");
                } else {
                    final JSONObject person =
                        participantById(VoiceEngine.firstStr(
                            seatObj, "userId"));
                    cell = Ui.barButton(act,
                        personName(seatObj), new Ui.Action() {
                            public void run() {
                                openMicPerson(person);
                            }
                        });
                    cell.setContentDescription(
                        seatLabel(seatNo, seatObj));
                }
                cell.setTextSize(15);
                cell.setPadding(4, 8, 4, 8);
                row.addView(cell, Ui.barParams(act, 1f));
            }
            Ui.applyTheme(seatsBox);
            if (adminMicsBox != null) {
                adminMicsBox.removeAllViews();
                for (final JSONObject p : adminMics) {
                    screen.buttonIn(adminMicsBox,
                        personLabel(p, state.myId()), 0,
                        new Ui.Action() {
                            public void run() {
                                openMicPerson(p);
                            }
                        });
                }
                Ui.applyTheme(adminMicsBox);
            }
        }

        JSONObject participantById(String userId) {
            if (userId == null || userId.isEmpty()) return null;
            for (int i = 0; i < state.participants.length(); i++) {
                JSONObject p =
                    state.participants.optJSONObject(i);
                if (p != null && userId.equals(personId(p))) {
                    return p;
                }
            }
            return null;
        }

        String seatLabel(int seatNo, JSONObject seatObj) {
            StringBuilder label = new StringBuilder(
                "Mic seat " + seatNo + ", " + personName(seatObj));
            if (seatObj.optBoolean("speaking", false)) {
                label.append(", speaking now");
            } else if (seatObj.optBoolean("micMuted", false)) {
                label.append(", mic muted");
            } else {
                label.append(", mic open");
            }
            if (seatObj.optBoolean("musicOn", false)) {
                label.append(", music playing");
            }
            if (seatObj.optBoolean("isModerator", false)) {
                label.append(", moderator");
            }
            if (seatObj.optBoolean("isHost", false)) {
                label.append(", host");
            }
            label.append(ApiClient.tagSuffix(seatObj));
            if (!state.myId().isEmpty() && state.myId().equals(
                    VoiceEngine.firstStr(seatObj, "userId"))) {
                label.append(", you");
            }
            return label.toString();
        }

        // ---------- actions ----------
        void join() {
            if (joining || VoiceEngine.get().isJoined()) return;
            joining = true;
            screen.info("Joining the voice room. Please wait.");
            // 1) Presence: POST /join -> {joined,state}.
            ApiClient.postVoice(act, "/api/voice-room/join",
                new JSONObject(), new ApiClient.Callback() {
                    public void onOk(JSONObject data) {
                        final State joinedState = State.parse(data);
                        // 2) Audio: POST /rtc/session ->
                        // {sessionId,iceServers}. If the SFU is
                        // not set up yet this fails with a plain
                        // setup message; presence, seats and chat
                        // still work, so join without sound.
                        ApiClient.postVoice(act,
                            "/api/voice-room/rtc/session",
                            new JSONObject(),
                            new ApiClient.Callback() {
                                public void onOk(JSONObject rtc) {
                                    finishJoin(joinedState, rtc,
                                        "");
                                }
                                public void onError(
                                        ApiClient.ApiException e) {
                                    finishJoin(joinedState,
                                        new JSONObject(),
                                        e.getMessage());
                                }
                            });
                    }
                    public void onError(ApiClient.ApiException e) {
                        joining = false;
                        screen.err("You could not join the voice "
                            + "room. " + e.getMessage());
                    }
                });
        }

        void finishJoin(final State joinedState,
                        final JSONObject rtcData,
                        final String rtcErrorIn) {
            // Native engine start off the UI thread: loading the
            // voice library / building the audio module on the
            // screen thread can freeze or kill the app on some
            // phones (owner Admin crash 2026-12-18). Admin joins
            // with a direct mic, so mic permission is settled
            // BEFORE the audio module is built.
            if (ApiClient.isAdmin()
                    && !act.hasPermission(
                        "android.permission.RECORD_AUDIO")) {
                act.requestNativePermission(
                    "android.permission.RECORD_AUDIO",
                    new Runnable() {
                        public void run() {
                            finishJoin(joinedState, rtcData,
                                rtcErrorIn);
                        }
                    });
                return;
            }
            screen.info("Starting live voice. Please wait.");
            new Thread(new Runnable() {
                public void run() {
                    final String voiceError =
                        VoiceEngine.get().join(act, rtcData);
                    act.runOnUiThread(new Runnable() {
                        public void run() {
                            finishJoinUi(joinedState, rtcErrorIn,
                                voiceError);
                        }
                    });
                }
            }, "bcw-voice-join").start();
        }

        void finishJoinUi(State joinedState, String rtcError,
                          String voiceError) {
            joining = false;
            if (!voiceError.isEmpty()) {
                rtcError = rtcError.isEmpty() ? voiceError
                    : rtcError + " " + voiceError;
            }
            startHeartbeat(act);
            chatMessages.clear();
            chatLastSeq = 0;
            chatSignature = "";
            applyState(joinedState);
            loadChat();
            screen.ok("You are in the Live Voice Room. "
                + presentLabel("Total", state.present) + "."
                + (ApiClient.isAdmin()
                    ? (state.adminPanelTakeMic()
                        ? " Take mic is being opened."
                        : " You are monitoring as a hidden "
                            + "listener.")
                    : " Take a mic seat when you want to speak.")
                + (rtcError.isEmpty() ? "" : " " + rtcError));
            if (state.mySeat() > 0) {
                claimSeatLocal();
            } else if (reconnectHost
                    && VoiceEngine.get().isJoined()) {
                reconnectHost = false;
                screen.ok("Reconnected. Taking your host "
                    + "mic seat again.");
                toggleSeat(-1);
            } else if (ApiClient.isAdmin()
                    && state.adminPanelTakeMic()
                    && VoiceEngine.get().isJoined()) {
                // Owner, or Admin with Admin default mic On:
                // Take mic directly. Other Admins monitor as
                // hidden listeners only.
                toggleSeat(-1);
            }
            if (reconnectHadSeat) {
                reconnectHadSeat = false;
                screen.announce("Reconnected to the same "
                    + "room. Your mic seat was lost while "
                    + "the internet was off. Tap a mic seat "
                    + "to request the mic again.");
            }
            if (state.recordingOn()
                    && !state.recordingNotice().isEmpty()) {
                screen.announce(state.recordingNotice());
            }
            refresh(false);
        }

        /** Net disconnect: auto-reconnect to the same room
         *  and interface when the internet returns. A lost
         *  mic seat must be requested again; a host goes
         *  back to the host seat by itself. */
        void maybeReconnect() {
            if (reconnecting || joining) return;
            boolean iceBad = VoiceEngine.get()
                .needsReconnect();
            if (!netWasDown && !iceBad) return;
            if (!VoiceEngine.get().isJoined()) return;
            netWasDown = false;
            reconnecting = true;
            final boolean host = wasHostBeforeDrop
                || state.meHost() || ApiClient.isAdmin();
            final boolean hadSeat = hadSeatBeforeDrop;
            screen.info("Internet is back. Reconnecting to "
                + "the same room. Please wait.");
            new Thread(new Runnable() {
                public void run() {
                    VoiceEngine.get().leave();
                    act.runOnUiThread(new Runnable() {
                        public void run() {
                            reconnecting = false;
                            joining = false;
                            join();
                            // finishJoinUi restores host seat;
                            // ordinary lost seat is announced
                            // there via reconnectHadSeat.
                            reconnectHadSeat = hadSeat && !host;
                            reconnectHost = host;
                        }
                    });
                }
            }, "bcw-voice-reconnect").start();
        }
        boolean reconnectHadSeat;
        boolean reconnectHost;

        void leave() {
            endHold();
            stopReaderWatcher();
            unregisterHoldGuards();
            ApiClient.post(act, "/api/voice-room/leave",
                new JSONObject(), new ApiClient.Callback() {
                    public void onOk(JSONObject data) {}
                    public void onError(ApiClient.ApiException e) {}
                });
            stopHeartbeat();
            VoiceEngine.get().leave();
            act.getWindow().clearFlags(android.view
                .WindowManager.LayoutParams
                .FLAG_KEEP_SCREEN_ON);
            if (activeRoom == this) activeRoom = null;
            screen.ok("You left the voice room.");
            act.navBack();
        }

        /** seatNo is 1-based for a chosen seat, or -1 for the
         *  first free seat / releasing my seat. */
        void toggleSeat(final int seatNo) {
            VoiceEngine engine = VoiceEngine.get();
            if (!engine.isJoined()) {
                screen.info("Join the voice room first, "
                    + "then take a mic seat.");
                return;
            }
            if (engine.hasMicSeat() && seatNo < 0) {
                endHold();
                ApiClient.post(act, "/api/voice-room/seat/release",
                    new JSONObject(), new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            applyState(State.parse(data));
                        }
                        public void onError(ApiClient.ApiException e) {
                            screen.err(e.getMessage());
                        }
                    });
                engine.setMicSeat(false);
                evaluateReaderGate();
                sendHeartbeat(true);
                screen.ok("You released your mic seat. "
                    + "You are listening now.");
                paint();
                return;
            }
            if (engine.hasMicSeat()) {
                screen.info("You already have a mic seat. "
                    + "Release it first if you want another seat.");
                return;
            }
            // Microphone permission is asked only now, at use time.
            act.requestNativePermission(
                "android.permission.RECORD_AUDIO", new Runnable() {
                    public void run() {
                        if (!act.hasPermission(
                                "android.permission.RECORD_AUDIO")) {
                            screen.err("Microphone permission was "
                                + "not allowed, so you cannot take "
                                + "a mic seat. You can still listen. "
                                + "Allow Microphone for this app "
                                + "in phone Settings to speak.");
                            return;
                        }
                        JSONObject body = new JSONObject();
                        try {
                            if (seatNo > 0) {
                                body.put("seatNo", seatNo);
                            }
                        } catch (Exception ignored) {}
                        ApiClient.post(act,
                            "/api/voice-room/seat/claim", body,
                            new ApiClient.Callback() {
                                public void onOk(JSONObject data) {
                                    applyState(State.parse(data));
                                    if (data.optBoolean(
                                            "micRequested",
                                            false)) {
                                        screen.ok(ApiClient.s(
                                            data, "message"));
                                        paint();
                                        return;
                                    }
                                    claimSeatLocal();
                                }
                                public void onError(
                                        ApiClient.ApiException e) {
                                    // 409 seat_taken / room_full
                                    // carries fresh state.
                                    if (e.data != null
                                            && e.data.has("state")) {
                                        applyState(State.parse(
                                            e.data));
                                    }
                                    screen.err("You could not take "
                                        + "a mic seat. "
                                        + e.getMessage());
                                }
                            });
                    }
                });
        }

        void claimSeatLocal() {
            seatClaimedAt = System.currentTimeMillis();
            new Thread(new Runnable() {
                public void run() {
                    VoiceEngine.get().setMicSeat(true);
                    act.runOnUiThread(new Runnable() {
                        public void run() {
                            evaluateReaderGate();
                            paint();
                        }
                    });
                }
            }, "bcw-voice-mic").start();
            sendHeartbeat(true);
            // If the server already blocks this mic (admin
            // mute / event stage rule) it starts muted; say
            // so instead of promising an open mic.
            if (state.meMicBlocked()) {
                screen.ok("You have a mic seat. "
                    + state.micBlockedReason());
            } else {
                screen.ok("You have a mic seat. Your mic is open. "
                    + "Only your speech is sent. "
                    + "Tap Mute my mic any time.");
            }
            paint();
        }

        void toggleMute() {
            VoiceEngine engine = VoiceEngine.get();
            if (!engine.hasMicSeat()) {
                screen.info("Take a mic seat first. "
                    + "Then you can mute and unmute your mic.");
                return;
            }
            if (engine.isPttHeld() || holdPendingOpen) {
                // Mute during a hold ends the hold at once;
                // push-to-talk itself stays engaged.
                endHold();
                screen.ok("Your mic is muted. Push-to-talk "
                    + "stays on: hold Hold to talk to speak, "
                    + "or tap Unmute to leave push-to-talk.");
                paintMyMic();
                return;
            }
            if (engine.isMicMuted()) {
                // Unmute is the way out of push-to-talk, but
                // it can never override an admin/event block.
                if (state.meMicBlocked() || engine.isMicBlocked()) {
                    screen.info(state.micBlockedReason());
                    return;
                }
                boolean wasPtt = engine.isPttMode();
                engine.exitPttMode(true);
                engine.republishMic();
                sendHeartbeat(true);
                screen.ok(wasPtt
                    ? "Push-to-talk off. Your mic is open. "
                        + "The room can hear you speak."
                    : "Your mic is open. "
                        + "The room can hear you speak.");
            } else {
                engine.setMicMuted(true);
                sendHeartbeat(true);
                screen.ok("Your mic is muted. "
                    + "Nobody can hear you.");
            }
            paintMyMic();
        }

        // ---------- Hold to talk (push-to-talk) ----------
        // Owner final design 2026-12-25, normal room and event
        // alike: shown only with a mic seat/stage; first hold
        // engages push-to-talk (an already-open mic stays open
        // while held), release mutes and the baseline stays
        // muted, each hold opens only while held, normal
        // Unmute exits the mode. Admin mute / event stage rule
        // can never be overridden. No speech is announced
        // while the mic is open - haptics only, sounds
        // unchanged. Every stuck-mic path (release outside,
        // focus/window loss, screen off, background, leaving,
        // seat loss, admin block, phone call via audio focus
        // in VoiceEngine) ends the hold into the muted
        // baseline.
        void bindHoldButton() {
            holdBtn.setLongClickable(true);
            HoldTalkSounds.makeSilentHold(holdBtn, new Runnable() {
                public void run() {
                    if (!VoiceEngine.get().isPttHeld()
                            && !holdPendingOpen
                            && System.currentTimeMillis()
                                >= suppressHoldClickUntil) {
                        beginHold();
                    }
                }
            });
            holdBtn.setHapticFeedbackEnabled(true);
            // Plain click (double-tap without holding, switch
            // access): explain, never toggle the mic open.
            holdBtn.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    act.noteActivatedView(v);
                    if (System.currentTimeMillis()
                            < suppressHoldClickUntil) {
                        return;
                    }
                    holdClicked();
                }
            });
            holdBtn.setOnLongClickListener(
                new View.OnLongClickListener() {
                    public boolean onLongClick(View v) {
                        // Screen reader double-tap-and-hold
                        // reaches here (the touch stream's
                        // release ends the hold); a sighted
                        // long press is already held via touch.
                        if (!VoiceEngine.get().isPttHeld()
                                && !holdPendingOpen
                                && System.currentTimeMillis()
                                    >= suppressHoldClickUntil) {
                            beginHold();
                        }
                        return true;
                    }
                });
            holdBtn.setOnTouchListener(new View.OnTouchListener() {
                public boolean onTouch(View v, MotionEvent event) {
                    int action = event.getActionMasked();
                    if (action == MotionEvent.ACTION_DOWN) {
                        holdTouchActive = true;
                        if (v.getParent() != null) {
                            v.getParent()
                                .requestDisallowInterceptTouchEvent(
                                    true);
                        }
                        // Open at once for a direct touch, so
                        // the first words are not cut waiting
                        // for the long-press timeout. If it
                        // cannot open (no seat/blocked), the
                        // reason is spoken now and the click /
                        // long-press that follows is suppressed
                        // so it is not spoken twice.
                        boolean opened = beginHold();
                        if (!opened) {
                            suppressHoldClickUntil =
                                System.currentTimeMillis() + 700;
                        }
                        return opened;
                    }
                    if (action == MotionEvent.ACTION_MOVE) {
                        if ((VoiceEngine.get().isPttHeld()
                                || holdPendingOpen)
                                && touchOutsideHold(v, event)) {
                            // Slid off the button: that is a
                            // release, never a stuck mic.
                            endHold();
                            suppressHoldClickUntil =
                                System.currentTimeMillis() + 700;
                            return true;
                        }
                        return VoiceEngine.get().isPttHeld()
                            || holdPendingOpen;
                    }
                    if (action == MotionEvent.ACTION_UP
                            || action == MotionEvent.ACTION_CANCEL) {
                        holdTouchActive = false;
                        if (v.getParent() != null) {
                            v.getParent()
                                .requestDisallowInterceptTouchEvent(
                                    false);
                        }
                        if (VoiceEngine.get().isPttHeld()
                                || holdPendingOpen) {
                            suppressHoldClickUntil =
                                System.currentTimeMillis() + 700;
                            endHold();
                            return true;
                        }
                    }
                    return false;
                }
            });
            // Keyboard / switch-device hold: key down opens,
            // key up releases, repeats are ignored.
            holdBtn.setOnKeyListener(new View.OnKeyListener() {
                public boolean onKey(View v, int keyCode,
                                     KeyEvent event) {
                    if (keyCode != KeyEvent.KEYCODE_DPAD_CENTER
                            && keyCode != KeyEvent.KEYCODE_ENTER
                            && keyCode != KeyEvent.KEYCODE_SPACE) {
                        return false;
                    }
                    if (event.getAction() == KeyEvent.ACTION_DOWN) {
                        if (event.getRepeatCount() == 0
                                && !VoiceEngine.get().isPttHeld()
                                && !holdPendingOpen) {
                            beginHold();
                        }
                        return true;
                    }
                    if (event.getAction() == KeyEvent.ACTION_UP) {
                        if (VoiceEngine.get().isPttHeld()
                                || holdPendingOpen) {
                            suppressHoldClickUntil =
                                System.currentTimeMillis() + 700;
                            endHold();
                        }
                        return true;
                    }
                    return false;
                }
            });
        }

        boolean touchOutsideHold(View v, MotionEvent event) {
            int[] loc = new int[2];
            v.getLocationOnScreen(loc);
            float margin = Ui.dp(act, 48);
            float x = event.getRawX();
            float y = event.getRawY();
            return x < loc[0] - margin
                || x > loc[0] + v.getWidth() + margin
                || y < loc[1] - margin
                || y > loc[1] + v.getHeight() + margin;
        }

        void holdClicked() {
            VoiceEngine engine = VoiceEngine.get();
            if (engine.isPttHeld() || holdPendingOpen) return;
            if (!engine.hasMicSeat()) {
                screen.info("Take a mic seat first. Then hold "
                    + "Hold to talk to speak only while held.");
            } else if (engine.isMicBlocked()
                    || state.meMicBlocked()) {
                screen.info(state.micBlockedReason()
                    + " Holding Hold to talk will not open "
                    + "your mic.");
            } else {
                screen.info("Press and hold Hold to talk, or "
                    + "double-tap and hold with screen reader. "
                    + "Your mic opens only while held; release "
                    + "to mute. Tap Unmute to leave "
                    + "push-to-talk.");
            }
        }

        /** Engage PTT and open the mic. False (with the reason
         *  spoken, mic still closed) without seat/stage or
         *  under an admin/event block. No announcement on
         *  success: the mic is open, haptic only. */
        boolean beginHold() {
            final VoiceEngine engine = VoiceEngine.get();
            if (engine.isPttHeld() || holdPendingOpen) return true;
            if (!engine.isJoined() || !engine.hasMicSeat()) {
                holdClicked();
                return false;
            }
            if (engine.isMicBlocked() || state.meMicBlocked()) {
                holdClicked();
                return false;
            }
            // Approved Hold sounds (owner, 2026-12-26): the
            // open cue plays while the mic is still closed and
            // the mic opens only after it finishes, so the cue
            // never reaches the room. Releasing during the cue
            // cancels the pending open (endHold); the mic then
            // never opens at all.
            holdPendingOpen = true;
            final int generation = ++holdGeneration;
            if (holdBtn != null) {
                holdBtn.setPressed(true);
                holdBtn.performHapticFeedback(
                    HapticFeedbackConstants.LONG_PRESS);
            }
            HoldTalkSounds.playOpenThen(act, new Runnable() {
                public void run() {
                    if (generation != holdGeneration
                            || !holdPendingOpen) return;
                    holdPendingOpen = false;
                    if (!engine.beginPttHold()) {
                        endHoldUi();
                        holdClicked();
                        return;
                    }
                    handler.removeCallbacks(holdWatchdog);
                    handler.postDelayed(holdWatchdog, 500);
                    sendHeartbeat(true);
                    // Mute button now reads Mute; Hold label
                    // itself is deliberately not rewritten
                    // while held.
                    paintMyMic();
                }
            });
            return true;
        }

        /** Release into the muted PTT baseline. Idempotent;
         *  no speech, light haptic only. Anything announced
         *  while held is spoken now that the mic is closed. */
        void endHold() {
            VoiceEngine engine = VoiceEngine.get();
            boolean wasHeld = engine.isPttHeld()
                || holdPendingOpen;
            // Cancel any pending open first: a release during
            // the open cue must never open the mic afterwards.
            // The close cue below then plays with the mic
            // already closed, so it never reaches the room.
            holdPendingOpen = false;
            holdGeneration++;
            engine.endPttHold();
            endHoldUi();
            if (wasHeld) {
                if (holdBtn != null) {
                    holdBtn.performHapticFeedback(
                        HapticFeedbackConstants.CLOCK_TICK);
                }
                HoldTalkSounds.playClose(act);
                sendHeartbeat(true);
                paintMyMic();
                if (!pendingAnnounce.isEmpty()
                        && act.isCurrent(screen)) {
                    String msg = pendingAnnounce;
                    pendingAnnounce = "";
                    screen.announce(msg);
                }
            }
        }

        /** UI cleanup for a hold the engine already ended
         *  (admin block, audio-focus loss): no re-mute, no
         *  announcement into a possibly open mic. */
        void endHoldUi() {
            holdPendingOpen = false;
            holdGeneration++;
            handler.removeCallbacks(holdWatchdog);
            holdTouchActive = false;
            if (holdBtn != null) holdBtn.setPressed(false);
        }

        void announceUnlessHeld(String message) {
            if (message == null || message.isEmpty()) return;
            if (VoiceEngine.get().isPttHeld()
                    || holdPendingOpen) {
                pendingAnnounce = message;
            } else {
                screen.announce(message);
            }
        }

        /** While held only (500 ms, stops on release): any
         *  sign the hold is no longer a deliberate, visible
         *  press ends it into the muted baseline. Covers
         *  screen off, background, another screen, seat loss,
         *  admin block and engine-side ends (call/audio
         *  focus) even if a touch release was never delivered. */
        void holdWatchdogTick() {
            VoiceEngine engine = VoiceEngine.get();
            if (!engine.isPttHeld()) {
                endHoldUi();
                paintMyMic();
                return;
            }
            boolean screenOn = true;
            try {
                PowerManager pm = (PowerManager) act
                    .getSystemService(Context.POWER_SERVICE);
                if (pm != null) screenOn = pm.isInteractive();
            } catch (Throwable ignored) {}
            if (!screenOn || !act.isForeground()
                    || !act.isCurrent(screen)
                    || !engine.isJoined() || !engine.hasMicSeat()
                    || engine.isMicBlocked()) {
                endHold();
                return;
            }
            handler.postDelayed(holdWatchdog, 500);
        }

        /** Screen-off and window-focus guards for the hold.
         *  Registered only while this screen is showing. */
        void registerHoldGuards() {
            try {
                if (screenOffReceiver == null) {
                    screenOffReceiver = new BroadcastReceiver() {
                        public void onReceive(Context ctx,
                                              Intent intent) {
                            endHold();
                            evaluateReaderGate();
                        }
                    };
                    IntentFilter filter =
                        new IntentFilter(Intent.ACTION_SCREEN_OFF);
                    if (Build.VERSION.SDK_INT >= 33) {
                        act.registerReceiver(screenOffReceiver,
                            filter, Context.RECEIVER_NOT_EXPORTED);
                    } else {
                        act.registerReceiver(screenOffReceiver,
                            filter);
                    }
                }
            } catch (Throwable ignored) {
                screenOffReceiver = null;
            }
            try {
                if (!windowFocusWatching) {
                    if (windowFocusListener == null) {
                        windowFocusListener =
                            new ViewTreeObserver
                                .OnWindowFocusChangeListener() {
                                public void onWindowFocusChanged(
                                        boolean hasFocus) {
                                    if (!hasFocus) endHold();
                                }
                            };
                    }
                    ViewTreeObserver observer =
                        screen.root.getViewTreeObserver();
                    if (observer.isAlive()) {
                        observer.addOnWindowFocusChangeListener(
                            windowFocusListener);
                        windowFocusWatching = true;
                    }
                }
            } catch (Throwable ignored) {}
        }

        void unregisterHoldGuards() {
            try {
                if (screenOffReceiver != null) {
                    act.unregisterReceiver(screenOffReceiver);
                }
            } catch (Throwable ignored) {}
            screenOffReceiver = null;
            try {
                if (windowFocusWatching
                        && windowFocusListener != null) {
                    ViewTreeObserver observer =
                        screen.root.getViewTreeObserver();
                    if (observer.isAlive()) {
                        observer.removeOnWindowFocusChangeListener(
                            windowFocusListener);
                    }
                }
            } catch (Throwable ignored) {}
            windowFocusWatching = false;
        }

        // ---------- Reader mute ----------
        // Default Off for a new member (prefBool default), an
        // existing member's saved choice is preserved exactly.
        // When On, only the mic voice is gated while the
        // screen reader actually speaks; music, seat and
        // connection are untouched, headphones exempt it
        // (reader speech cannot reach the mic), and manual
        // mute precedence holds both ways (see VoiceEngine).
        // Honest limit: gating the mic also gates the member's
        // own simultaneous speech - Android gives no separate
        // reader track to subtract; headphones are the clean
        // simultaneous route.
        boolean readerMuteOn() {
            return ApiClient.prefBool(act, "bcw_reader_auto_mute");
        }
        void paintReaderMute() {
            barRelabel(readerMuteBtn,
                readerMuteOn() ? "Reader on" : "Reader off",
                "Mute mic while screen reader speaks: "
                    + (readerMuteOn() ? "on" : "off"));
        }
        void toggleReaderMute() {
            boolean on = !readerMuteOn();
            ApiClient.putPrefBool(act, "bcw_reader_auto_mute", on);
            if (on) {
                startReaderWatcher();
            } else {
                stopReaderWatcher();
            }
            paintReaderMute();
            screen.ok(on
                ? "On. Only your mic voice will mute while your "
                    + "screen reader speaks, and open again when "
                    + "it stops. Music keeps playing. With "
                    + "headphones it does not mute. Your own "
                    + "voice is also muted while the reader "
                    + "speaks."
                : "Off. Your mic will not mute by itself.");
        }
        boolean headphonesInUse() {
            try {
                AudioManager am = (AudioManager) act
                    .getSystemService(Context.AUDIO_SERVICE);
                if (am == null) return false;
                for (AudioDeviceInfo d : am.getDevices(
                        AudioManager.GET_DEVICES_OUTPUTS)) {
                    int t = d.getType();
                    if (t == AudioDeviceInfo.TYPE_WIRED_HEADPHONES
                            || t == AudioDeviceInfo.TYPE_WIRED_HEADSET
                            || t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                            || t == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                            || t == AudioDeviceInfo.TYPE_USB_HEADSET
                            || t == AudioDeviceInfo.TYPE_BLE_HEADSET) {
                        return true;
                    }
                }
            } catch (Throwable ignored) {}
            return false;
        }

        /** The one gate decision, from every input: feature
         *  On, seat held, no headphones, and reader speech
         *  either actually playing (API 26+) or estimated
         *  from a focus change (fallback). */
        void evaluateReaderGate() {
            boolean gate = readerMuteOn()
                && VoiceEngine.get().hasMicSeat()
                && !headphonesInUse()
                && (readerSpeechActive
                    || System.currentTimeMillis()
                        < readerEstimateUntil);
            if (gate != VoiceEngine.get().isReaderMuted()) {
                VoiceEngine.get().setReaderMuted(gate);
            }
        }

        /**
         * Start watching reader speech. Primary signal on
         * Android 8+ (API 26): active playback configurations
         * with accessibility usage - the reader's real speech,
         * whatever the member's speech speed, ending the
         * moment playback ends. Only accessibility usage
         * counts, so room voices, music and media never gate
         * the mic. The focus-label estimate runs beside it as
         * fallback (and closes the gate a moment before speech
         * starts on a swipe); once real playback has been seen
         * for an utterance, its end is authoritative and the
         * estimate is discarded. Watchers run only while this
         * screen shows and the feature is On - the old watcher
         * polled every 300 ms forever, even after leaving.
         */
        void startReaderWatcher() {
            if (readerWatcherRunning || !readerMuteOn()) {
                evaluateReaderGate();
                return;
            }
            readerWatcherRunning = true;
            try {
                AudioManager am = (AudioManager) act
                    .getSystemService(Context.AUDIO_SERVICE);
                if (am != null && Build.VERSION.SDK_INT >= 26) {
                    readerPlaybackCallback =
                        new AudioManager.AudioPlaybackCallback() {
                            public void onPlaybackConfigChanged(
                                    List<AudioPlaybackConfiguration>
                                        configs) {
                                boolean speaking =
                                    accessibilitySpeechPlaying(
                                        configs);
                                if (speaking) {
                                    readerActualSeen = true;
                                    readerSpeechActive = true;
                                    // Real speech owns the gate
                                    // now; no estimate timer.
                                    handler.removeCallbacks(
                                        readerUnmute);
                                } else if (readerSpeechActive) {
                                    readerSpeechActive = false;
                                    // Speech really ended: drop
                                    // any estimate so the mic
                                    // reopens at once, not when
                                    // a guessed duration expires.
                                    readerEstimateUntil = 0;
                                    handler.removeCallbacks(
                                        readerUnmute);
                                }
                                evaluateReaderGate();
                            }
                        };
                    am.registerAudioPlaybackCallback(
                        readerPlaybackCallback, handler);
                    readerSpeechActive = accessibilitySpeechPlaying(
                        am.getActivePlaybackConfigurations());
                    if (readerSpeechActive) {
                        readerActualSeen = true;
                    }
                }
                if (am != null && Build.VERSION.SDK_INT >= 23) {
                    // Headphones plugged/unplugged mid-speech
                    // re-decides the exemption at once.
                    readerDeviceCallback = new AudioDeviceCallback() {
                        public void onAudioDevicesAdded(
                                AudioDeviceInfo[] added) {
                            evaluateReaderGate();
                        }
                        public void onAudioDevicesRemoved(
                                AudioDeviceInfo[] removed) {
                            evaluateReaderGate();
                        }
                    };
                    am.registerAudioDeviceCallback(
                        readerDeviceCallback, handler);
                }
            } catch (Throwable ignored) {
                // Estimate fallback below still protects.
            }
            handler.removeCallbacks(readerEstimatePoll);
            handler.postDelayed(readerEstimatePoll, 300);
            evaluateReaderGate();
        }

        void stopReaderWatcher() {
            readerWatcherRunning = false;
            handler.removeCallbacks(readerEstimatePoll);
            handler.removeCallbacks(readerUnmute);
            readerSpeechActive = false;
            readerEstimateUntil = 0;
            lastFocusLabel = "";
            try {
                AudioManager am = (AudioManager) act
                    .getSystemService(Context.AUDIO_SERVICE);
                if (am != null) {
                    if (readerPlaybackCallback != null
                            && Build.VERSION.SDK_INT >= 26) {
                        am.unregisterAudioPlaybackCallback(
                            readerPlaybackCallback);
                    }
                    if (readerDeviceCallback != null
                            && Build.VERSION.SDK_INT >= 23) {
                        am.unregisterAudioDeviceCallback(
                            readerDeviceCallback);
                    }
                }
            } catch (Throwable ignored) {}
            readerPlaybackCallback = null;
            readerDeviceCallback = null;
            VoiceEngine.get().setReaderMuted(false);
        }

        boolean accessibilitySpeechPlaying(
                List<AudioPlaybackConfiguration> configs) {
            if (configs == null) return false;
            for (AudioPlaybackConfiguration config : configs) {
                try {
                    if (config.getAudioAttributes() != null
                            && config.getAudioAttributes().getUsage()
                                == android.media.AudioAttributes
                                    .USAGE_ASSISTANCE_ACCESSIBILITY) {
                        return true;
                    }
                } catch (Throwable ignored) {}
            }
            return false;
        }

        /** Estimate fallback tick: only while the feature is
         *  On, this screen is current and in front, a seat is
         *  held and no headphones are in use. A focus change
         *  closes the gate for the label's estimated speech
         *  time; real playback (above) overrides the estimate
         *  whenever the reader exposes it. */
        void readerEstimateTick() {
            if (!readerWatcherRunning) return;
            if (!stopped && act.isCurrent(screen)
                    && act.isForeground() && readerMuteOn()
                    && VoiceEngine.get().hasMicSeat()) {
                String label = accessibilityFocusLabel();
                if (!label.isEmpty()
                        && !label.equals(lastFocusLabel)) {
                    lastFocusLabel = label;
                    // Headphones exempt the gate; the label is
                    // still tracked so unplugging them does not
                    // estimate-mute for speech already finished.
                    if (!readerSpeechActive && !headphonesInUse()) {
                        // ~14 chars/sec slow reader + 900 ms
                        // buffer, min 1200 ms, cap 120 s. The
                        // cap is only an anti-stuck limit; real
                        // playback end reopens far sooner.
                        long ms = 900 + label.length() * 72L;
                        if (ms < 1200) ms = 1200;
                        if (ms > 120000) ms = 120000;
                        readerEstimateUntil =
                            System.currentTimeMillis() + ms;
                        handler.removeCallbacks(readerUnmute);
                        handler.postDelayed(readerUnmute, ms);
                        evaluateReaderGate();
                    }
                }
            }
            // Once real accessibility playback has proven
            // itself on this phone, the estimate is only an
            // early close on swipe, so poll it more slowly.
            handler.postDelayed(readerEstimatePoll,
                readerActualSeen ? 600 : 300);
        }

        String accessibilityFocusLabel() {
            AccessibilityNodeInfo root = null;
            AccessibilityNodeInfo focused = null;
            try {
                View decor = act.getWindow().getDecorView();
                root = decor.createAccessibilityNodeInfo();
                if (root == null) return "";
                focused = root.findFocus(
                    AccessibilityNodeInfo.FOCUS_ACCESSIBILITY);
                if (focused == null) return "";
                CharSequence cd = focused.getContentDescription();
                CharSequence tx = focused.getText();
                String label = cd != null && cd.length() > 0
                    ? cd.toString()
                    : (tx == null ? "" : tx.toString());
                // Include bounds so two items with the same words
                // still count as a new swipe.
                android.graphics.Rect r =
                    new android.graphics.Rect();
                focused.getBoundsInScreen(r);
                return label + "@" + r.left + "," + r.top;
            } catch (Throwable t) {
                return "";
            } finally {
                // Node infos are pooled; the old watcher leaked
                // two per poll, several times a second.
                try {
                    if (focused != null && focused != root) {
                        focused.recycle();
                    }
                } catch (Throwable ignored) {}
                try {
                    if (root != null) root.recycle();
                } catch (Throwable ignored) {}
            }
        }

        void toggleHand() {
            if (!VoiceEngine.get().isJoined()) {
                screen.info("Join the voice room first.");
                return;
            }
            final boolean raised = !state.meHandRaised();
            ApiClient.post(act, "/api/voice-room/hand",
                ApiClient.body("raised", raised),
                new ApiClient.Callback() {
                    public void onOk(JSONObject data) {
                        applyState(State.parse(data));
                        screen.ok(raised
                            ? "Your hand is raised."
                            : "Your hand is lowered.");
                    }
                    public void onError(ApiClient.ApiException e) {
                        screen.err(e.getMessage());
                    }
                });
        }

        void toggleRecording() {
            final VoiceEngine engine = VoiceEngine.get();
            if (engine.isRecording()) {
                java.io.File file = engine.stopRecording(true);
                ApiClient.post(act, ApiClient.isAdmin()
                        ? "/api/admin/voice-room/recording"
                        : "/api/voice-room/recording",
                    ApiClient.body("active", false),
                    new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            applyState(State.parse(data));
                        }
                        public void onError(ApiClient.ApiException e) {
                            refresh(false);
                        }
                    });
                screen.ok("Recording stopped and saved on this "
                    + "phone"
                    + (file == null ? "." : ": " + file.getName()
                        + ". Share or download it from Live Voice "
                        + "Room, Recording in BCW Admin."));
                paint();
                return;
            }
            if (!engine.isJoined()) {
                screen.info("Join the voice room first, "
                    + "then start recording.");
                return;
            }
            if (!state.eventActive()) {
                screen.info("Recording is only during an "
                    + "approved event. No approved event is "
                    + "live right now, so recording cannot "
                    + "start.");
                return;
            }
            // Tell the room first; record only if that succeeds,
            // so nobody is ever recorded without the announcement.
            screen.info("Telling the room, then recording starts.");
            ApiClient.post(act, ApiClient.isAdmin()
                    ? "/api/admin/voice-room/recording"
                    : "/api/voice-room/recording",
                ApiClient.body("active", true),
                new ApiClient.Callback() {
                    public void onOk(JSONObject data) {
                        java.io.File file = engine.startRecording();
                        applyState(State.parse(data));
                        if (file == null) {
                            screen.err("Recording could not start "
                                + "on this phone.");
                        } else {
                            screen.ok("Recording has started. "
                                + "The room has been told. "
                                + "The file is saving on this phone: "
                                + file.getName());
                        }
                        paint();
                    }
                    public void onError(ApiClient.ApiException e) {
                        screen.err("Recording did not start, "
                            + "because the room could not be told "
                            + "first. " + e.getMessage());
                    }
                });
        }

        // ---------- music ----------
        Button musicPickBtn;
        Button musicPlayBtn;
        Button musicStopBtn;
        Button musicVolumeBtn;
        Button musicDuckBtn;
        Button musicMonitorBtn;

        String musicNotAllowed() {
            return "Music is off for members right now. "
                + "The Admin team has turned member music off. "
                + "Owner, Admin team and event hosts can still "
                + "play music. You can still listen and speak "
                + "as normal.";
        }

        void buildMusicSection(final Ui.Screen more) {
            more.subheading("Music in the room");
            musicLine = more.line(
                "Music in the room. Owner, Admin team and event "
                + "hosts can always play music. Member music is "
                + "controlled by the Admin team.");
            more.hint("Copyright notice: only play music or "
                + "audio you have the right to share. You are "
                + "responsible for what you play in the room.");
            more.button("Hear music status", new Ui.Action() {
                public void run() {
                    more.ok(VoiceEngine.get().musicStatus());
                }
            });
            musicPickBtn = more.button(
                "Pick a music or audio file to play", new Ui.Action() {
                    public void run() { pickMusic(); }
                });
            musicPlayBtn = more.button("Pause music",
                new Ui.Action() {
                    public void run() {
                        if (!state.meCanMusic()) {
                            screen.info(musicNotAllowed());
                            return;
                        }
                        VoiceEngine engine = VoiceEngine.get();
                        if (!engine.isMusicPlaying()) {
                            screen.info("No music is playing. "
                                + "Pick a music file first.");
                            return;
                        }
                        engine.pauseMusic(!engine.isMusicPaused());
                        paintMusic();
                    }
                });
            musicStopBtn = more.button("Stop music",
                new Ui.Action() {
                    public void run() {
                        if (!state.meCanMusic()) {
                            screen.info(musicNotAllowed());
                            return;
                        }
                        VoiceEngine.get().stopMusic();
                        screen.ok("Music stopped.");
                        paintMusic();
                    }
                });
            musicVolumeBtn = more.button("Music volume",
                new Ui.Action() {
                    public void run() {
                        if (!state.meCanMusic()) {
                            screen.info(musicNotAllowed());
                            return;
                        }
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return musicVolume(act, RoomScreen.this);
                            }
                        });
                    }
                });
            musicDuckBtn = more.button("Music ducking under voice",
                new Ui.Action() {
                    public void run() {
                        if (!state.meCanMusic()) {
                            screen.info(musicNotAllowed());
                            return;
                        }
                        VoiceEngine engine = VoiceEngine.get();
                        boolean duck = !engine.isMusicDucking();
                        engine.setMusicDucking(duck);
                        screen.ok(duck
                            ? "Music will go quieter while anyone "
                                + "speaks, and rise again in breaks."
                            : "Music will stay at your set volume "
                                + "even while people speak.");
                        paintMusic();
                    }
                });
            musicMonitorBtn = more.button(
                "Hear music on this phone", new Ui.Action() {
                    public void run() {
                        if (!state.meCanMusic()) {
                            screen.info(musicNotAllowed());
                            return;
                        }
                        VoiceEngine engine = VoiceEngine.get();
                        boolean on = !engine.isMusicMonitorOn();
                        engine.setMusicMonitorOn(on);
                        screen.ok(on
                            ? "You will hear the music on this "
                                + "phone. Headphones are best, so "
                                + "the mic does not pick it up again."
                            : "You will not hear the music on this "
                                + "phone. The room still hears it.");
                        paintMusic();
                    }
                });
        }

        void paintMusic() {
            if (musicLine == null) {
                barRelabel(musicAddBtn, "Music",
                    VoiceEngine.get().isMusicPlaying()
                        ? "Music playing in the room: "
                            + VoiceEngine.get().musicTitle()
                            + ". Tap to add another music file"
                        : "Add music to play in the room");
                return;
            }
            VoiceEngine engine = VoiceEngine.get();
            if (!state.meCanMusic()) {
                musicLine.setText("Music is off for members "
                    + "right now. The Admin team has turned "
                    + "member music off.");
            } else if (engine.isMusicPlaying()) {
                musicLine.setText("Music "
                    + (engine.isMusicPaused() ? "paused" : "playing")
                    + " in the room: " + engine.musicTitle()
                    + ". Volume " + engine.musicVolumePercent()
                    + " percent.");
            } else {
                musicLine.setText("You can play music. Pick a "
                    + "file; it mixes with your voice at your set "
                    + "volume and goes quieter while anyone "
                    + "speaks, then returns to your set volume.");
            }
            if (musicPlayBtn != null) Ui.relabel(musicPlayBtn, engine.isMusicPaused()
                ? "Play music again" : "Pause music");
            if (musicVolumeBtn != null) Ui.relabel(musicVolumeBtn, "Music volume, now "
                + engine.musicVolumePercent() + " percent");
            if (musicDuckBtn != null) Ui.relabel(musicDuckBtn, "Music ducking under voice: "
                + (engine.isMusicDucking() ? "on" : "off"));
            if (musicMonitorBtn != null) Ui.relabel(musicMonitorBtn, "Hear music on this phone: "
                + (engine.isMusicMonitorOn() ? "on" : "off"));
        }

        // ---------- text chat inside the room ----------
        Button chatAnnounceBtn;

        void buildChatSection() {
            // Messages above the fixed edit box, latest nearest
            // the edit box; swiping/scrolling back goes to older
            // messages. The edit box itself is in the fixed
            // bottom bar, so text can be sent with or without a
            // mic seat, by listeners and mic holders alike.
            screen.subheading("Text chat in the room");
            screen.hint("Text chat is open to everyone in the "
                + "room at all times, with or without a mic. "
                + "New messages appear here quietly and do not "
                + "interrupt the sound.");
            chatBox = new LinearLayout(act);
            chatBox.setOrientation(LinearLayout.VERTICAL);
            screen.add(chatBox);
        }

        void paintChatAnnounce() {
            if (chatAnnounceBtn == null) return;
            Ui.relabel(chatAnnounceBtn,
                "Announce new chat messages: "
                + (ApiClient.prefBool(act, "bcw_voice_chat_announce")
                    ? "on" : "off"));
        }

        /** GET /chat (latest 50) first, then ?after=seq for new
         *  messages. Messages: {id,seq,userId,name,body,
         *  createdAt,mine,isAdmin}. */
        void loadChat() {
            if (chatLoading || !VoiceEngine.get().isJoined()) return;
            chatLoading = true;
            String path = "/api/voice-room/chat"
                + (chatLastSeq > 0 ? "?after=" + chatLastSeq : "");
            ApiClient.get(act, path, true,
                new ApiClient.Callback() {
                    public void onOk(JSONObject data) {
                        chatLoading = false;
                        JSONArray messages =
                            ApiClient.arr(data, "messages");
                        for (int i = 0; i < messages.length(); i++) {
                            JSONObject m =
                                messages.optJSONObject(i);
                            if (m != null) addChatMessage(m);
                        }
                        if (!pendingRendered
                                && chatBox != null) {
                            pendingRendered = true;
                            optimisticViews.addAll(
                                Attachments.renderPending(
                                    act, screen, null, chatBox,
                                    new String[]{
                                        "/api/voice-room/chat",
                                        "/api/voice-room/chat/attach"},
                                    new Attachments
                                        .PendingSent() {
                                        public void onSent(
                                                JSONObject
                                                    message) {
                                            if (message != null
                                                    && message
                                                        .length()
                                                        > 0) {
                                                addChatMessage(
                                                    message);
                                                chatSignature = "";
                                                paintChat();
                                            } else {
                                                loadChat();
                                            }
                                        }
                                        public void onRemoved(
                                                View view) {
                                            optimisticViews
                                                .remove(view);
                                        }
                                    }));
                        }
                        paintChat();
                    }
                    public void onError(ApiClient.ApiException e) {
                        chatLoading = false;
                    }
                });
        }

        void removeChatMessage(String id) {
            java.util.Iterator<JSONObject> it =
                chatMessages.iterator();
            while (it.hasNext()) {
                if (id.equals(VoiceEngine.firstStr(it.next(),
                        "id"))) {
                    it.remove();
                }
            }
            chatSignature = "";
            paintChat();
        }

        void addChatMessage(JSONObject m) {
            int seq = m.optInt("seq", 0);
            for (JSONObject old : chatMessages) {
                if (seq > 0 && old.optInt("seq", 0) == seq) return;
                if (!VoiceEngine.firstStr(m, "id").isEmpty()
                        && VoiceEngine.firstStr(m, "id").equals(
                            VoiceEngine.firstStr(old, "id"))) {
                    return;
                }
            }
            chatMessages.add(m);
            if (seq > chatLastSeq) chatLastSeq = seq;
            while (chatMessages.size() > 100) {
                chatMessages.remove(0);
            }
        }

        void sendChat() {
            if (!VoiceEngine.get().isJoined()) {
                screen.info("Join the voice room first, "
                    + "then you can write in room chat.");
                return;
            }
            if (state.meChatMuted()) {
                screen.info("You are muted in the room chat by "
                    + "the admin team. You can still listen.");
                return;
            }
            final String text = chatField.getText().toString().trim();
            if (text.isEmpty()) {
                screen.err("Write a room chat message first.");
                return;
            }
            chatField.setText("");
            final TextView pendingLine = Ui.lineText(act,
                "You: Sending message: " + text);
            pendingLine.setContentDescription(
                "Your message, sending: " + text);
            optimisticViews.add(pendingLine);
            if (chatBox != null) {
                chatBox.addView(pendingLine,
                    Ui.matchWrapParams(act, 10));
            }
            screen.announce("Sending message.");
            JSONObject meta = new JSONObject();
            try {
                meta.put("type", "text");
                meta.put("text", text);
                meta.put("place", "voice-room");
            } catch (Exception ignored) {}
            Attachments.enqueueJsonSend(act,
                "/api/voice-room/chat",
                ApiClient.body("body", text), meta,
                new Attachments.TransferListener() {
                    public void onOk(JSONObject data) {
                        optimisticViews.remove(pendingLine);
                        if (chatBox != null) {
                            chatBox.removeView(pendingLine);
                        }
                        SentSound.playSentThenAnnounce(act,
                            screen,
                            "Room chat message sent.");
                        JSONObject message =
                            ApiClient.obj(data, "message");
                        if (message.length() > 0) {
                            addChatMessage(message);
                            chatSignature = "";
                            paintChat();
                        } else {
                            loadChat();
                        }
                    }
                    public void onPending() {
                        pendingLine.setText(
                            "You: Waiting to send: " + text
                                + ". It will send by itself "
                                + "when internet returns.");
                        screen.announce("No internet. Your "
                            + "message is saved and will "
                            + "send by itself when internet "
                            + "returns.");
                    }
                    public void onCancelled() {
                        pendingLine.setText(
                            "You: Message sending "
                                + "cancelled: " + text);
                        screen.announce(
                            "Message sending cancelled.");
                    }
                    public void onError(
                            ApiClient.ApiException e) {
                        pendingLine.setText(
                            "You: Message not sent: " + text
                                + ". " + e.getMessage());
                        screen.err("Message not sent. "
                            + e.getMessage());
                    }
                });
        }

        void openChatMessage(final JSONObject m,
                final String label) {
            JSONObject a = ApiClient.obj(m, "attachment");
            String kind = ApiClient.s(a, "kind");
            if ("poll".equals(kind)) {
                // Polls live in Public chat only for now.
                screen.info("Polls are in Public chat. Open "
                    + "Public chat, then More options, Polls.");
                return;
            }
            if ("contact".equals(kind)) {
                Attachments.contactOptions(act, screen, m);
                return;
            }
            if (!kind.isEmpty()) {
                if (ApiClient.b(a, "expired")) {
                    screen.info("This file has expired. "
                        + "Please ask the sender to send it "
                        + "again.");
                    return;
                }
                Attachments.downloadAndOpen(act, screen,
                    "/api/voice-room/chat/"
                        + ApiClient.enc(VoiceEngine.firstStr(
                            m, "id")) + "/attachment",
                    ApiClient.s(a, "name"),
                    ApiClient.s(a, "mime"));
                return;
            }
            act.navShow(new Ui.Factory() {
                public Ui.Screen create() {
                    return chatMessage(act, m, state, label);
                }
            });
        }

        void paintChat() {
            if (chatBox == null) return;
            StringBuilder sig = new StringBuilder();
            int from = Math.max(0, chatMessages.size() - 30);
            for (int i = from; i < chatMessages.size(); i++) {
                JSONObject m = chatMessages.get(i);
                sig.append(m.optInt("seq", 0)).append(':')
                    .append(VoiceEngine.firstStr(m, "body"))
                    .append(':').append(Attachments.label(m))
                    .append(':').append(VoiceNote.isVoice(m))
                    .append('|');
            }
            sig.append(state.meChatMuted());
            if (sig.toString().equals(chatSignature)) return;
            boolean hadMessages = !chatSignature.isEmpty();
            chatSignature = sig.toString();
            chatBox.removeAllViews();
            if (state.meChatMuted()) {
                chatBox.addView(Ui.lineText(act,
                    "You are muted in the room chat by the admin "
                    + "team. You can still listen."));
            }
            if (chatMessages.isEmpty()
                    && optimisticViews.isEmpty()) {
                chatBox.addView(Ui.lineText(act,
                    "No room chat messages yet."));
            } else {
                String lastLabel = "";
                for (int i = from; i < chatMessages.size(); i++) {
                    final JSONObject m = chatMessages.get(i);
                    String name = personName(m);
                    String who = ApiClient.b(m, "mine")
                        ? "You, " + name : name;
                    String text = VoiceEngine.firstStr(m, "body");
                    String when = ApiClient.fmtDate(
                        VoiceEngine.firstStr(m, "createdAt"));
                    String attachLabel = Attachments.label(m);
                    if (VoiceNote.isVoice(m)
                            && attachLabel.isEmpty()) {
                        // Same three swipes as every chat:
                        // message line, Play only, progress;
                        // auto-downloads in the background.
                        // (Room voice messages need the server
                        // audio route for this path; see
                        // handoff note.)
                        long voiceDurationMs =
                            m.optLong("audioDurationMs",
                                m.optLong("durationMs", 0));
                        lastLabel = who
                            + (when.isEmpty() ? "" : ", " + when)
                            + ": Voice message, "
                            + VoiceNote.durationText(
                                voiceDurationMs)
                            + (text.isEmpty() ? "."
                                : ". " + text);
                        android.widget.LinearLayout block =
                            new android.widget.LinearLayout(act);
                        block.setOrientation(
                            android.widget.LinearLayout.VERTICAL);
                        TextView voiceLine =
                            Ui.lineText(act, lastLabel);
                        block.addView(voiceLine,
                            Ui.matchWrapParams(act, 10));
                        VoiceNote.addMessageButtons(act, screen,
                            block,
                            "voice message from " + who
                                + (when.isEmpty() ? ""
                                    : ", " + when) + ", "
                                + VoiceNote.durationText(
                                    voiceDurationMs),
                            "/api/voice-room/chat/"
                                + ApiClient.enc(
                                    VoiceEngine.firstStr(m, "id"))
                                + "/audio",
                            voiceDurationMs,
                            m.optLong("audioSizeBytes",
                                m.optLong("sizeBytes", 0)),
                            voiceLine, lastLabel, null);
                        chatBox.addView(block,
                            Ui.matchWrapParams(act, 0));
                        continue;
                    }
                    lastLabel = who + ": "
                        + (attachLabel.isEmpty() ? text
                            : attachLabel
                                + (text.isEmpty() ? ""
                                    : ". " + text))
                        + (when.isEmpty() ? "" : ". " + when);
                    final String label = lastLabel;
                    android.widget.Button msgBtn =
                        screen.buttonIn(chatBox, label, 0,
                        new Ui.Action() {
                            public void run() {
                                openChatMessage(m, label);
                            }
                        });
                    // Hold a text message to report it
                    // (anyone, including the host).
                    msgBtn.setLongClickable(true);
                    msgBtn.setOnLongClickListener(
                        new View.OnLongClickListener() {
                            public boolean onLongClick(
                                    View v) {
                                if (ApiClient.b(m, "mine")) {
                                    return false;
                                }
                                act.navShow(new Ui.Factory() {
                                    public Ui.Screen create() {
                                        return reportMessage(
                                            act, m);
                                    }
                                });
                                return true;
                            }
                        });
                    Attachments.addOpenButton(act, screen,
                        chatBox, m,
                        "/api/voice-room/chat/"
                            + ApiClient.enc(
                                VoiceEngine.firstStr(m, "id"))
                            + "/attachment");
                }
                if (hadMessages && !firstPaint
                        && act.isCurrent(screen)
                        && ApiClient.prefBool(act,
                            "bcw_voice_chat_announce")
                        && !lastLabel.isEmpty()) {
                    screen.announce("Room chat. " + lastLabel);
                }
            }
            for (View item : optimisticViews) {
                if (item.getParent() instanceof
                        android.view.ViewGroup) {
                    ((android.view.ViewGroup)
                        item.getParent()).removeView(item);
                }
                chatBox.addView(item,
                    Ui.matchWrapParams(act, 0));
            }
            Ui.applyTheme(chatBox);
        }
    }

    private static Ui.Screen musicVolume(final MainActivity act,
                                         final RoomScreen room) {
        final Ui.Screen screen = new Ui.Screen(act, "Music volume");
        final TextView line = screen.line("");
        final Runnable paint = new Runnable() {
            public void run() {
                line.setText("Music volume is "
                    + VoiceEngine.get().musicVolumePercent()
                    + " percent. That exact percent is what the "
                    + "room hears. Ducking under voice is "
                    + (VoiceEngine.get().isMusicDucking()
                        ? "on, so while you or anyone else speaks "
                            + "the music smoothly goes quieter, "
                            + "and in breaks it smoothly returns "
                            + "to your set percent."
                        : "off, so the music stays at your set "
                            + "percent even while people speak."));
            }
        };
        paint.run();
        int[] steps = {100, 90, 80, 70, 60, 50, 40, 30, 20, 10, 0};
        for (final int percent : steps) {
            screen.button("Set music volume to " + percent
                    + " percent", new Ui.Action() {
                public void run() {
                    VoiceEngine.get().setMusicVolumePercent(percent);
                    paint.run();
                    screen.ok("Music volume " + percent + " percent.");
                    room.paintMusic();
                }
            });
        }
        screen.placeStatus();
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }

    static String displayName(MainActivity act, Uri uri) {
        try {
            android.database.Cursor cursor = act.getContentResolver()
                .query(uri, null, null, null, null);
            if (cursor != null) {
                try {
                    int idx = cursor.getColumnIndex(
                        android.provider.OpenableColumns.DISPLAY_NAME);
                    if (idx >= 0 && cursor.moveToFirst()) {
                        String name = cursor.getString(idx);
                        if (name != null && !name.isEmpty()) return name;
                    }
                } finally {
                    cursor.close();
                }
            }
        } catch (Exception ignored) {}
        String last = uri.getLastPathSegment();
        return last == null || last.isEmpty() ? "Music" : last;
    }

    // ---------- person / report ----------
    static Ui.Screen person(final MainActivity act,
                            final JSONObject person, State state) {
        final Ui.Screen screen =
            new Ui.Screen(act, personName(person));
        screen.line(personLabel(person, state.myId()));
        boolean isMe = !state.myId().isEmpty()
            && state.myId().equals(personId(person));
        // Mic holder profile (owner order 2026-12-22): this
        // screen opens only from an occupied mic, so View
        // profile here is for mic holders only. Room viewers
        // stay swipeable names, never clickable. Public fields
        // only; email and WhatsApp are never shown.
        if (!ApiClient.isAdmin()) {
            final String profileId = personId(person);
            final String profileName = personName(person);
            screen.button("View profile of " + profileName,
                new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return PublicScreens.memberProfile(
                                    act, profileId, profileName);
                            }
                        });
                    }
                });
        }
        // Owner order: no Report option for Owner/Admin (Admin
        // app or Admin-tagged in public app); they get moderation
        // controls instead. Report is for ordinary members only.
        if (!isMe && !ApiClient.isAdmin()) {
            screen.button("Report " + personName(person),
                new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return report(act, person, "user");
                            }
                        });
                    }
                });
            screen.button("Report mic behaviour of "
                    + personName(person), new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return report(act, person, "mic");
                        }
                    });
                }
            });
        }
        if (ApiClient.isAdmin() && !isMe) {
            VoiceRoomAdmin.addPersonModeration(act, screen, person);
        }
        // Temporary moderator (owner 2026-12-21): can mute,
        // chat-mute, release a seat, clear a hand and remove a
        // member while the Admin team is not here. Server checks
        // moderator standing on every action. (When moderation
        // ends is never stated in the app or update notes.)
        if (!isMe && !ApiClient.isAdmin()
                && (state.meCanModerate() || state.meHost())
                && !VoiceEngine.firstBool(person, "isModerator")
                && !VoiceEngine.firstBool(person, "adminTag")) {
            screen.subheading(state.meHost() ? "Host controls"
                : "Moderator controls");
            final String targetId = personId(person);
            final String targetName = personName(person);
            String[][] actions = {
                {"Mute mic of " + targetName, "mute"},
                {"Unmute mic of " + targetName, "unmute"},
                {"Mute " + targetName + " in room chat",
                    "chat-mute"},
                {"Unmute " + targetName + " in room chat",
                    "chat-unmute"},
                {"Remove " + targetName + " from mic",
                    "seat-release"},
                {"Clear raised hand of " + targetName,
                    "hand-clear"},
                {"Kick " + targetName
                    + " from the room, cannot rejoin "
                    + "this room", "kick"},
            };
            if (state.meHost() && !ApiClient.isAdmin()) {
                screen.button("Transfer hosting to "
                        + targetName + ", irreversible",
                    new Ui.Action() {
                        public void run() {
                            Ui.confirm(act,
                                "Transfer hosting to "
                                    + targetName + "? This "
                                    + "cannot be undone. The "
                                    + "room will be in the new "
                                    + "host's name and you will "
                                    + "no longer be host.",
                                new Ui.Action() {
                                    public void run() {
                                        JSONObject body =
                                            new JSONObject();
                                        try {
                                            body.put("userId",
                                                targetId);
                                        } catch (Exception e) {}
                                        ApiClient.post(act,
                                            "/api/voice-room"
                                                + "/host/transfer",
                                            body,
                                            new ApiClient
                                                .Callback() {
                                                public void onOk(
                                                        JSONObject d) {
                                                    screen.ok(
                                                        ApiClient.s(
                                                            d,
                                                            "message"));
                                                }
                                                public void onError(
                                                        ApiClient
                                                        .ApiException e) {
                                                    screen.err(e
                                                        .getMessage());
                                                }
                                            });
                                    }
                                });
                        }
                    });
            }
            for (final String[] a : actions) {
                screen.button(a[0], new Ui.Action() {
                    public void run() {
                        ApiClient.post(act,
                            "/api/voice-room/moderate/"
                                + ApiClient.enc(targetId)
                                + "/" + a[1],
                            new JSONObject(),
                            new ApiClient.Callback() {
                                public void onOk(
                                        JSONObject data) {
                                    String msg = ApiClient.s(
                                        data, "message");
                                    screen.ok(msg.isEmpty()
                                        ? "Done." : msg);
                                    if (activeRoom != null) {
                                        activeRoom.applyState(
                                            State.parse(data));
                                    }
                                }
                                public void onError(
                                        ApiClient.ApiException e) {
                                    screen.err(e.getMessage());
                                }
                            });
                    }
                });
            }
        }
        screen.placeStatus();
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }

    /** One room chat message: report it, or delete it when it is
     *  mine (admins with moderation right delete any). */
    static Ui.Screen chatMessage(final MainActivity act,
                                 final JSONObject message,
                                 final State state, String label) {
        final Ui.Screen screen =
            new Ui.Screen(act, "Room chat message");
        screen.line(label);
        final String id = VoiceEngine.firstStr(message, "id");
        boolean mine = message.optBoolean("mine", false)
            || (!state.myId().isEmpty() && state.myId().equals(
                VoiceEngine.firstStr(message, "userId")));
        if (!mine && !id.isEmpty() && !ApiClient.isAdmin()) {
            screen.button("Report this message", new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return reportMessage(act, message);
                        }
                    });
                }
            });
        }
        boolean adminDelete = ApiClient.isAdmin()
            && ApiClient.can(act, "voiceRoomModeration");
        if ((mine || adminDelete) && !id.isEmpty()) {
            screen.button("Delete this message", new Ui.Action() {
                public void run() {
                    String path = adminDelete && !mine
                        ? "/api/admin/voice-room/chat/"
                            + ApiClient.enc(id) + "/delete"
                        : "/api/voice-room/chat/"
                            + ApiClient.enc(id) + "/delete";
                    ApiClient.post(act, path, new JSONObject(),
                        new ApiClient.Callback() {
                            public void onOk(JSONObject data) {
                                if (activeRoom != null) {
                                    activeRoom.removeChatMessage(id);
                                }
                                screen.ok("Message deleted.");
                                act.navBack();
                            }
                            public void onError(
                                    ApiClient.ApiException e) {
                                screen.err(e.getMessage());
                            }
                        });
                }
            });
        }
        screen.placeStatus();
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }

    private static Ui.Screen reportMessage(
            final MainActivity act, final JSONObject message) {
        final Ui.Screen screen =
            new Ui.Screen(act, "Report this message");
        screen.line(personName(message) + ": "
            + VoiceEngine.firstStr(message, "body"));
        screen.line("Tell the admin team what happened. "
            + "Your report is private.");
        final EditText reason = screen.field("Reason for report",
            Ui.INPUT_MULTILINE);
        screen.placeStatus();
        final Button[] sendBtn = new Button[1];
        sendBtn[0] = screen.button("Send report to admin team",
            new Ui.Action() {
                public void run() {
                    String text = reason.getText().toString().trim();
                    if (text.isEmpty()) {
                        screen.err("Write the reason first.");
                        return;
                    }
                    screen.busy(sendBtn[0], true);
                    ApiClient.post(act,
                        "/api/voice-room/chat/"
                            + ApiClient.enc(VoiceEngine.firstStr(
                                message, "id")) + "/report",
                        ApiClient.body("reason", text),
                        new ApiClient.Callback() {
                            public void onOk(JSONObject data) {
                                screen.busy(sendBtn[0], false);
                                String msg = ApiClient.s(data,
                                    "message");
                                screen.ok(msg.isEmpty()
                                    ? "Report sent to the admin "
                                        + "team. Thank you."
                                    : msg);
                            }
                            public void onError(
                                    ApiClient.ApiException e) {
                                screen.busy(sendBtn[0], false);
                                screen.err("Report not sent. "
                                    + e.getMessage());
                            }
                        });
                }
            });
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }

    /** Whole-room report: host included, Admin monitoring
     *  included. Written matter required, told at the field. */
    private static Ui.Screen reportRoom(final MainActivity act) {
        final Ui.Screen screen =
            new Ui.Screen(act, "Report voice room");
        screen.line("Report this whole voice room to the "
            + "admin team. Write what happened. Your report "
            + "is private.");
        final EditText reason = screen.field("Reason for report",
            Ui.INPUT_MULTILINE);
        screen.placeStatus();
        final Button[] sendBtn = new Button[1];
        sendBtn[0] = screen.button("Send report to admin team",
            new Ui.Action() {
                public void run() {
                    String text = reason.getText().toString().trim();
                    if (text.isEmpty()) {
                        screen.err("Write the reason first, "
                            + "then send the report.");
                        return;
                    }
                    screen.busy(sendBtn[0], true);
                    ApiClient.post(act, "/api/voice-room/report",
                        ApiClient.body("kind", "room",
                            "reason", text),
                        new ApiClient.Callback() {
                            public void onOk(JSONObject data) {
                                screen.busy(sendBtn[0], false);
                                String msg = ApiClient.s(data,
                                    "message");
                                screen.ok(msg.isEmpty()
                                    ? "Report sent to the admin "
                                        + "team. Thank you."
                                    : msg);
                            }
                            public void onError(
                                    ApiClient.ApiException e) {
                                screen.busy(sendBtn[0], false);
                                screen.err("Report not sent. "
                                    + e.getMessage());
                            }
                        });
                }
            });
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }

    private static Ui.Screen report(final MainActivity act,
                                    final JSONObject person,
                                    final String kind) {
        final Ui.Screen screen = new Ui.Screen(act,
            "Report " + personName(person));
        screen.line("Tell the admin team what happened. "
            + "Your report is private.");
        final EditText reason = screen.field("Reason for report",
            Ui.INPUT_MULTILINE);
        screen.placeStatus();
        final Button[] sendBtn = new Button[1];
        sendBtn[0] = screen.button("Send report to admin team",
            new Ui.Action() {
                public void run() {
                    String text = reason.getText().toString().trim();
                    if (text.isEmpty()) {
                        screen.err("Write the reason first.");
                        return;
                    }
                    screen.busy(sendBtn[0], true);
                    ApiClient.post(act, "/api/voice-room/report",
                        ApiClient.body(
                            "targetUserId", personId(person),
                            "kind", kind,
                            "reason", text),
                        new ApiClient.Callback() {
                            public void onOk(JSONObject data) {
                                screen.busy(sendBtn[0], false);
                                String msg = ApiClient.s(data,
                                    "message");
                                screen.ok(msg.isEmpty()
                                    ? "Report sent to the admin "
                                        + "team. Thank you."
                                    : msg);
                            }
                            public void onError(
                                    ApiClient.ApiException e) {
                                screen.busy(sendBtn[0], false);
                                screen.err("Report not sent. "
                                    + e.getMessage());
                            }
                        });
                }
            });
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }


    /** Mic requests waiting for Owner/host (owner
     *  2026-12-29): accept grants the mic; music permission
     *  can be granted with it or separately. */
    public static Ui.Screen micRequestsScreen(
            final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act,
            "Mic requests");
        screen.hint("People who tapped a mic and are waiting. "
            + "Accepting opens their mic when they tap a mic "
            + "seat again. Music permission is separate.");
        final LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        screen.add(box);
        box.addView(Ui.loadingText(act));
        screen.placeStatus();
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        ApiClient.get(act, "/api/voice-room/mic-requests", true,
            new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    if (!act.isCurrent(screen)) return;
                    box.removeAllViews();
                    JSONArray arr = ApiClient.arr(data,
                        "requests");
                    if (arr.length() == 0) {
                        box.addView(Ui.lineText(act,
                            "No mic requests waiting."));
                        return;
                    }
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject r = arr.optJSONObject(i);
                        if (r == null) continue;
                        final String id = ApiClient.s(r, "id");
                        final String name = ApiClient.s(r,
                            "name");
                        box.addView(Ui.lineText(act,
                            name + " wants the mic."));
                        box.addView(Ui.makeButton(act,
                            "Accept mic for " + name, 0,
                            new Ui.Action() {
                                public void run() {
                                    decideMic(act, screen, id,
                                        true, false);
                                }
                            }), Ui.matchWrapParams(act, 4));
                        box.addView(Ui.makeButton(act,
                            "Accept mic and music for "
                                + name, 0, new Ui.Action() {
                                public void run() {
                                    decideMic(act, screen, id,
                                        true, true);
                                }
                            }), Ui.matchWrapParams(act, 4));
                        box.addView(Ui.makeButton(act,
                            "Reject mic for " + name, 0,
                            new Ui.Action() {
                                public void run() {
                                    decideMic(act, screen, id,
                                        false, false);
                                }
                            }), Ui.matchWrapParams(act, 4));
                    }
                }
                public void onError(ApiClient.ApiException e) {
                    if (act.isCurrent(screen)) {
                        screen.err(e.getMessage());
                    }
                }
            });
        return screen;
    }

    private static void decideMic(final MainActivity act,
            final Ui.Screen screen, String id,
            boolean accept, boolean music) {
        JSONObject body = new JSONObject();
        try {
            body.put("accept", accept);
            body.put("music", music);
        } catch (Exception ignored) {}
        ApiClient.post(act, "/api/voice-room/mic-requests/"
                + id + "/decide", body,
            new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    screen.ok(ApiClient.s(data, "message"));
                    act.replaceCurrentPreservingFocus(
                        micRequestsScreen(act));
                }
                public void onError(ApiClient.ApiException e) {
                    screen.err(e.getMessage());
                }
            });
    }

    // ---------- create room / request event ----------
    /** Create (owner note): everyone gets Create, opening
     *  Create room and Request event. Events still need admin
     *  approval; a created room is registered with the creator
     *  as its host. */
    public static Ui.Screen createRoomScreen(
            final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act,
            "Create room");
        screen.hint("Everyone can create a room. You are its "
            + "host. Give it a clear name so people know what "
            + "it is for.");
        final EditText title = screen.field("Room name",
            Ui.INPUT_TEXT);
        final EditText description = screen.field(
            "Room description, optional", Ui.INPUT_MULTILINE);
        final boolean[] isPrivate = {false};
        final Button[] visBtn = new Button[1];
        visBtn[0] = screen.button(
            "Room type: Public room. Tap to make Private room",
            new Ui.Action() {
                public void run() {
                    isPrivate[0] = !isPrivate[0];
                    Ui.relabel(visBtn[0], isPrivate[0]
                        ? "Room type: Private room, password "
                            + "entry, mic automatic. Tap to "
                            + "make Public room"
                        : "Room type: Public room. Tap to "
                            + "make Private room");
                }
            });
        final EditText roomPassword = screen.field(
            "Private room password, at least 4 characters, "
                + "only for private room",
            Ui.INPUT_PASSWORD);
        screen.hint("Private room: members enter with the "
            + "password and get the mic automatically. If "
            + "all 8 mics are full, entry is blocked. "
            + "Privacy notice: for safety, the Owner from "
            + "the Admin panel can enter any private room "
            + "without the password.");
        screen.placeStatus();
        final Button[] sendBtn = new Button[1];
        sendBtn[0] = screen.button("Create room now",
            new Ui.Action() {
                public void run() {
                    String name = title.getText().toString()
                        .trim();
                    if (name.length() < 3) {
                        screen.err("Write a room name of at "
                            + "least 3 characters first.");
                        return;
                    }
                    if (isPrivate[0] && roomPassword.getText()
                            .toString().length() < 4) {
                        screen.err("A private room needs a "
                            + "password of at least 4 "
                            + "characters.");
                        return;
                    }
                    JSONObject body = new JSONObject();
                    try {
                        body.put("title", name);
                        body.put("description", description
                            .getText().toString().trim());
                        body.put("visibility", isPrivate[0]
                            ? "private" : "public");
                        if (isPrivate[0]) {
                            body.put("password", roomPassword
                                .getText().toString());
                        }
                    } catch (Exception ignored) {}
                    screen.busy(sendBtn[0], true);
                    ApiClient.post(act, "/api/voice-room/rooms",
                        body, new ApiClient.Callback() {
                            public void onOk(JSONObject data) {
                                screen.busy(sendBtn[0], false);
                                JSONObject created =
                                    data.optJSONObject("room");
                                if (created != null) {
                                    act.navShow(
                                        new Ui.Factory() {
                                        public Ui.Screen create() {
                                            return room(act,
                                                ApiClient.s(created,
                                                    "id"),
                                                ApiClient.s(created,
                                                    "title"));
                                        }
                                    });
                                } else {
                                    screen.ok(ApiClient.s(data,
                                        "message"));
                                }
                            }
                            public void onError(
                                    ApiClient.ApiException e) {
                                screen.busy(sendBtn[0], false);
                                screen.err(e.getMessage());
                            }
                        });
                }
            });
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }

    public static Ui.Screen allRoomsScreen(
            final MainActivity act) {
        return roomsListScreen(act, false);
    }

    public static Ui.Screen myRoomsScreen(
            final MainActivity act) {
        return roomsListScreen(act, true);
    }

    /** Admin panel: same clean direct rooms list, only
     *  Create official room at the bottom (owner evening). */
    public static Ui.Screen adminRoomsScreen(
            final MainActivity act) {
        return roomsListScreen(act, false, true);
    }

    private static Ui.Screen roomsListScreen(
            final MainActivity act, final boolean mine) {
        return roomsListScreen(act, mine, false);
    }

    private static Ui.Screen roomsListScreen(
            final MainActivity act, final boolean mine,
            final boolean adminMode) {
        ApiClient.voiceRoomId = "";
        final Ui.Screen screen = new Ui.Screen(act,
            mine ? "My rooms" : "Live Voice Rooms");
        screen.hint(adminMode
            ? "Admin monitoring. Official and event rooms "
                + "first, then newest first. Tap a room to "
                + "enter it hidden from the listener list. "
                + "Create official room is at the bottom."
            : mine
            ? "Newest created room first, older rooms below."
            : "Official and event rooms first, then newest "
                + "room first, older rooms below. One swipe "
                + "per room: name, listeners and creation "
                + "time. Tap a room to enter it.");
        final LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        screen.add(box);
        box.addView(Ui.loadingText(act));
        if (adminMode) {
            screen.button("Admin controls", new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return VoiceRoomAdmin.controls(act);
                        }
                    });
                }
            });
        }
        if (!mine && !adminMode) {
            screen.button("My rooms", new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return myRoomsScreen(act);
                        }
                    });
                }
            });
            screen.button("My event requests",
                new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return myEventRequests(act);
                            }
                        });
                    }
                });
        }
        screen.placeStatus();
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        // Create buttons on the list screen itself, bottom
        // row (owner phone test 2026-12-29: never buried in
        // More inside a room).
        LinearLayout createBar = Ui.barRow(act);
        if (adminMode) {
            Button officialBtn = Ui.barButton(act,
                "Create official room", new Ui.Action() {
                    public void run() {
                        if (!ApiClient.isOwner(act)) {
                            screen.info("Only the Owner can "
                                + "create the Official room. "
                                + "Admins create a normal room "
                                + "from the public app.");
                            return;
                        }
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return VoiceRoomAdmin
                                    .createOfficial(act);
                            }
                        });
                    }
                });
            officialBtn.setContentDescription(
                "Create official room. Owner only. It "
                + "appears as Official room, pinned at the "
                + "top of the rooms list.");
            createBar.addView(officialBtn,
                Ui.barParams(act, 1f));
        } else {
            if (!FeatureStates.isHidden(act,
                    FeatureStates.VOICE_ROOM_CREATE)) {
                boolean canCreate = FeatureStates.isOn(act,
                    FeatureStates.VOICE_ROOM_CREATE)
                    || ApiClient.isAdmin();
                Button createBtn = Ui.barButton(act,
                    canCreate ? "Create room"
                        : "Create room, coming soon",
                    new Ui.Action() {
                        public void run() {
                            if (!FeatureStates.isOn(act,
                                    FeatureStates.VOICE_ROOM_CREATE)
                                    && !ApiClient.isAdmin()) {
                                screen.info(FeatureStates
                                    .comingSoonNotice(
                                        "Create voice room"));
                                return;
                            }
                            act.navShow(new Ui.Factory() {
                                public Ui.Screen create() {
                                    return createRoomScreen(act);
                                }
                            });
                        }
                    });
                createBtn.setContentDescription(canCreate
                    ? "Create room. Make your own public or "
                        + "private voice room; you are its host."
                    : "Create room, coming soon");
                createBar.addView(createBtn, Ui.barParams(act, 1f));
            }
            Button eventBtn = Ui.barButton(act, "Create event",
                new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return eventRequest(act);
                            }
                        });
                    }
                });
            eventBtn.setContentDescription(
                "Create event. Request an event room; the admin "
                + "team approves it and you host it.");
            createBar.addView(eventBtn, Ui.barParams(act, 1f));
            screen.bottomBar = createBar;
        }
        ApiClient.get(act, mine ? "/api/voice-room/rooms/mine"
                : "/api/voice-room/rooms", true,
            new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    if (!act.isCurrent(screen)) return;
                    box.removeAllViews();
                    JSONArray arr = ApiClient.arr(data, "rooms");
                    if (arr.length() == 0) {
                        box.addView(Ui.lineText(act,
                            adminMode
                            ? "No voice rooms are running now. "
                                + "Create official room is at "
                                + "the bottom of this screen."
                            : "No voice rooms are running now. "
                                + "Create room is at the bottom "
                                + "of this screen."));
                        return;
                    }
                    for (int i = 0; i < arr.length(); i++) {
                        final JSONObject r =
                            arr.optJSONObject(i);
                        if (r == null) continue;
                        boolean priv = r.optBoolean(
                            "isPrivate", false);
                        String kind = ApiClient.s(r, "kind");
                        // Outside: room name, listeners
                        // count, creation time, one swipe
                        // whole room line. Host known
                        // inside only.
                        String label = ApiClient.s(r, "title")
                            + ("official".equals(kind)
                                ? ", Official BCW room"
                                : "event".equals(kind)
                                ? (ApiClient.s(r, "startedAt")
                                        .isEmpty()
                                    ? ", Event room, approved, "
                                        + "not started yet, starts "
                                        + ApiClient.fmtDate(
                                            ApiClient.s(r,
                                                "eventStartsAt"))
                                    : ", Event room, live")
                                : "event".equals(kind)
                                ? ", Event room"
                                : priv ? ", Private room"
                                : ", Public room")
                            + ", " + r.optInt(
                                "listenersCount", 0)
                            + " listeners, created "
                            + ApiClient.fmtDate(ApiClient.s(
                                r, "createdAt"));
                        screen.buttonIn(box, "Enter " + label,
                            0, new Ui.Action() {
                            public void run() {
                                if (r.optBoolean(
                                        "isPrivate", false)
                                        && !adminMode) {
                                    act.navShow(
                                        new Ui.Factory() {
                                        public Ui.Screen create() {
                                            return joinRoomScreen(
                                                act, r);
                                        }
                                    });
                                } else {
                                    act.navShow(
                                        new Ui.Factory() {
                                        public Ui.Screen create() {
                                            return room(act,
                                                ApiClient.s(r, "id"),
                                                ApiClient.s(r,
                                                    "title"));
                                        }
                                    });
                                }
                            }
                        });
                    }
                }
                public void onError(ApiClient.ApiException e) {
                    if (act.isCurrent(screen)) {
                        screen.err(e.getMessage());
                    }
                }
            });
        return screen;
    }

    public static Ui.Screen joinRoomScreen(
            final MainActivity act, final JSONObject room) {
        final boolean priv = room.optBoolean("isPrivate", false);
        final Ui.Screen screen = new Ui.Screen(act,
            "Enter " + ApiClient.s(room, "title"));
        screen.hint(priv
            ? "Private room. Enter the password; your mic "
                + "is automatic. If all 8 mics are full, "
                + "entry is blocked. For safety, the Owner "
                + "from the Admin panel can enter any "
                + "private room without the password."
            : "Public room. Tap a mic inside to request it "
                + "from the host.");
        final EditText password = priv ? screen.field(
            "Room password", Ui.INPUT_PASSWORD) : null;
        screen.placeStatus();
        screen.button("Enter room now", new Ui.Action() {
            public void run() {
                JSONObject body = new JSONObject();
                try {
                    if (priv) {
                        body.put("password", password.getText()
                            .toString());
                    }
                } catch (Exception ignored) {}
                ApiClient.post(act, "/api/voice-room/rooms/"
                        + ApiClient.enc(ApiClient.s(room, "id"))
                        + "/join", body,
                    new ApiClient.Callback() {
                        public void onOk(JSONObject data) {
                            screen.ok(ApiClient.s(data,
                                "message"));
                            act.navShow(new Ui.Factory() {
                                public Ui.Screen create() {
                                    return room(act,
                                        ApiClient.s(room, "id"),
                                        ApiClient.s(room, "title"));
                                }
                            });
                        }
                        public void onError(
                                ApiClient.ApiException e) {
                            screen.err(e.getMessage());
                        }
                    });
            }
        });
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }

    // ---------- member event requests ----------
    private static String isoOf(long millis) {
        java.text.SimpleDateFormat f =
            new java.text.SimpleDateFormat(
                "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
                java.util.Locale.ENGLISH);
        f.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
        return f.format(new java.util.Date(millis));
    }

    private static void pickDateTime(final MainActivity act,
            final long[] value, final Button button,
            final String label) {
        java.util.Calendar cal = java.util.Calendar.getInstance();
        if (value[0] > 0) cal.setTimeInMillis(value[0]);
        new android.app.DatePickerDialog(act,
            new android.app.DatePickerDialog.OnDateSetListener() {
                public void onDateSet(android.widget.DatePicker v,
                        final int year, final int month,
                        final int day) {
                    java.util.Calendar c =
                        java.util.Calendar.getInstance();
                    if (value[0] > 0) c.setTimeInMillis(value[0]);
                    new android.app.TimePickerDialog(act,
                        new android.app.TimePickerDialog
                            .OnTimeSetListener() {
                            public void onTimeSet(
                                    android.widget.TimePicker tv,
                                    int hour, int minute) {
                                java.util.Calendar chosen =
                                    java.util.Calendar.getInstance();
                                chosen.set(year, month, day, hour,
                                    minute, 0);
                                chosen.set(
                                    java.util.Calendar.MILLISECOND, 0);
                                value[0] = chosen.getTimeInMillis();
                                Ui.relabel(button, label + ": "
                                    + ApiClient.fmtDate(
                                        isoOf(value[0])));
                            }
                        }, c.get(java.util.Calendar.HOUR_OF_DAY),
                        c.get(java.util.Calendar.MINUTE),
                        false).show();
                }
            }, cal.get(java.util.Calendar.YEAR),
            cal.get(java.util.Calendar.MONTH),
            cal.get(java.util.Calendar.DAY_OF_MONTH)).show();
    }

    public static Ui.Screen eventRequest(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act,
            "Request an event");
        screen.hint("Your event request goes to the admin team "
            + "for approval. If approved, the event is scheduled "
            + "and you host it. You will be told the decision.");
        final EditText title = screen.field("Event title",
            Ui.INPUT_TEXT);
        final EditText description = screen.field(
            "Event description", Ui.INPUT_MULTILINE);
        final long[] starts = {0};
        final long[] ends = {0};
        final Button[] startBtnHolder = new Button[1];
        startBtnHolder[0] = screen.button(
            "Choose start date and time", new Ui.Action() {
                public void run() {
                    pickDateTime(act, starts, startBtnHolder[0],
                        "Start");
                }
            });
        final Button[] endBtnHolder = new Button[1];
        final Button endBtn = screen.button(
            "Choose end date and time, optional", new Ui.Action() {
                public void run() {
                    pickDateTime(act, ends, endBtnHolder[0], "End");
                }
            });
        endBtnHolder[0] = endBtn;
        screen.button("Clear end time", new Ui.Action() {
            public void run() {
                ends[0] = 0;
                Ui.relabel(endBtn,
                    "Choose end date and time, optional");
            }
        });
        screen.placeStatus();
        final Button[] sendBtn = new Button[1];
        sendBtn[0] = screen.button("Send event request",
            new Ui.Action() {
                public void run() {
                    String eventTitle =
                        title.getText().toString().trim();
                    if (eventTitle.isEmpty()) {
                        screen.err("Write the event title first.");
                        return;
                    }
                    if (starts[0] <= System.currentTimeMillis()) {
                        screen.err("Choose a future start date "
                            + "and time.");
                        return;
                    }
                    if (ends[0] > 0 && ends[0] <= starts[0]) {
                        screen.err("End must be after start.");
                        return;
                    }
                    JSONObject body = new JSONObject();
                    try {
                        body.put("title", eventTitle);
                        body.put("description",
                            description.getText().toString().trim());
                        body.put("startsAt", isoOf(starts[0]));
                        body.put("endsAt", ends[0] > 0
                            ? isoOf(ends[0]) : JSONObject.NULL);
                    } catch (Exception ignored) {}
                    screen.busy(sendBtn[0], true);
                    ApiClient.post(act,
                        "/api/voice-room/event-requests", body,
                        new ApiClient.Callback() {
                            public void onOk(JSONObject data) {
                                screen.busy(sendBtn[0], false);
                                JSONObject created =
                                    data.optJSONObject("room");
                                if (created != null) {
                                    act.navShow(
                                        new Ui.Factory() {
                                        public Ui.Screen create() {
                                            return room(act,
                                                ApiClient.s(created,
                                                    "id"),
                                                ApiClient.s(created,
                                                    "title"));
                                        }
                                    });
                                } else {
                                    screen.ok(ApiClient.s(data,
                                        "message"));
                                }
                            }
                            public void onError(
                                    ApiClient.ApiException e) {
                                screen.busy(sendBtn[0], false);
                                screen.err(e.getMessage());
                            }
                        });
                }
            });
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }

    static void startEvent(final MainActivity act,
            final Ui.Screen screen, final JSONObject r) {
        ApiClient.post(act, "/api/voice-room/event-requests/"
                + ApiClient.enc(ApiClient.s(r, "id")) + "/start",
            new JSONObject(), new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    screen.ok(ApiClient.s(data, "message"));
                    final String roomId =
                        ApiClient.s(data, "roomId");
                    if (!roomId.isEmpty()) {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return room(act, roomId,
                                    ApiClient.s(data, "title"));
                            }
                        });
                    }
                }
                public void onError(ApiClient.ApiException e) {
                    screen.err(e.getMessage());
                }
            });
    }

    public static Ui.Screen myEventRequests(
            final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act,
            "My event requests");
        final LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        screen.add(box);
        box.addView(Ui.loadingText(act));
        screen.placeStatus();
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        ApiClient.get(act, "/api/voice-room/event-requests/mine",
            true, new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    if (!act.isCurrent(screen)) return;
                    box.removeAllViews();
                    JSONArray arr =
                        ApiClient.arr(data, "requests");
                    if (arr.length() == 0) {
                        box.addView(Ui.lineText(act,
                            "No event requests yet."));
                        return;
                    }
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject r = arr.optJSONObject(i);
                        if (r == null) continue;
                        String label = ApiClient.s(r, "title")
                            + ", " + ApiClient.s(r, "status")
                            + ", starts " + ApiClient.fmtDate(
                                ApiClient.s(r, "startsAt"));
                        String endsAt = ApiClient.s(r, "endsAt");
                        if (!endsAt.isEmpty()) {
                            label += ", ends "
                                + ApiClient.fmtDate(endsAt);
                        }
                        String desc =
                            ApiClient.s(r, "description");
                        if (!desc.isEmpty()) label += ". " + desc;
                        if ("approved".equals(
                                ApiClient.s(r, "status"))) {
                            label += ". On the chosen date tap "
                                + "Start event; only then it "
                                + "appears in Live Voice Rooms "
                                + "and listeners can join.";
                        }
                        box.addView(Ui.lineText(act, label));
                        if ("approved".equals(
                                ApiClient.s(r, "status"))) {
                            final JSONObject req = r;
                            screen.buttonIn(box,
                                "Start event, "
                                    + ApiClient.s(r, "title"),
                                0, new Ui.Action() {
                                    public void run() {
                                        startEvent(act, screen,
                                            req);
                                    }
                                });
                        }
                    }
                }
                public void onError(ApiClient.ApiException e) {
                    if (act.isCurrent(screen)) {
                        screen.err(e.getMessage());
                    }
                }
            });
        return screen;
    }
}
