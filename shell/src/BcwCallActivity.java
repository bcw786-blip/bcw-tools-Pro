package __PACKAGE__;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.telecom.Call;
import android.telecom.TelecomManager;
import android.telecom.VideoProfile;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.List;

/**
 * BCW Phone incoming-call and in-call screen. Swipe order is the
 * owner's settled order: Incoming call SIM, name, country, number,
 * last call (full screen only), Decline, Message, Answer. In call:
 * identity, call time (speaks once when focus lands on it, never
 * every second), Speaker Mute Keypad / Hold Add call Record rows
 * of three, Merge Swap End when there are two calls, Manage calls
 * for three or more.
 */
public class BcwCallActivity extends Activity {
    private static BcwCallActivity instance;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private TextView timerView;
    private long connectedAt;
    private Call connectedCall;
    private String signature = "";
    private boolean showingQuickReplies;
    // Incoming heading auto-focus guard (owner report
    // 2026-12-26): rebuilding the incoming screen used to
    // re-focus the heading every time, so the screen
    // reader spoke "Incoming call SIM ..." again over the
    // announcer. With the announcer on, the announcer is
    // the one voice that tells the call; the heading
    // stays first in swipe order without auto-speech.
    // Returning from quick replies is the member's own
    // navigation, so focus (and its speech) is restored.
    private Call incomingFocusCall;
    private boolean forceIncomingFocus;
    private boolean showingKeypad;
    private boolean showingAddCall;
    private boolean showingManage;
    // Battery audit 2026-12-25: this tick used to run
    // every second for the whole life of the screen --
    // ringing, backgrounded after Back, no call time
    // showing. It now runs only while a connected call
    // time is on screen and the screen is resumed.
    private boolean resumed;
    private final Runnable timerTick = new Runnable() {
        public void run() {
            if (!resumed || timerView == null
                    || connectedAt <= 0) return;
            long seconds =
                (System.currentTimeMillis() - connectedAt) / 1000;
            timerView.setText(BcwPhone.clockText(seconds));
            handler.postDelayed(this, 1000);
        }
    };
    private void armTimer() {
        handler.removeCallbacks(timerTick);
        if (resumed && timerView != null && connectedAt > 0) {
            handler.post(timerTick);
        }
    }

    public static void refresh() {
        if (instance != null) {
            instance.handler.post(new Runnable() {
                public void run() { instance.rebuildIfChanged(); }
            });
        }
    }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        instance = this;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
            | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
            | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            | WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD);
        handleAction(getIntent());
        rebuild();
    }
    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        armTimer();
    }
    @Override protected void onPause() {
        resumed = false;
        handler.removeCallbacks(timerTick);
        super.onPause();
    }
    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        // A plain re-launch (duplicate ringing report,
        // full-screen intent arriving after the direct
        // launch) must not rebuild the incoming screen:
        // rebuilding re-focused the heading and the screen
        // reader spoke the call again over the announcer.
        // Only a real action or a changed call rebuilds.
        if (handleAction(intent)) {
            signature = "";
            rebuild();
        } else {
            rebuildIfChanged();
        }
    }
    @Override protected void onDestroy() {
        handler.removeCallbacks(timerTick);
        if (instance == this) instance = null;
        super.onDestroy();
    }
    @Override public void onBackPressed() {
        if (showingQuickReplies || showingKeypad || showingAddCall
                || showingManage) {
            if (showingQuickReplies) forceIncomingFocus = true;
            showingQuickReplies = false;
            showingKeypad = false;
            showingAddCall = false;
            showingManage = false;
            if (BcwCallService.instance != null) {
                BcwCallService.instance.setQuickReplyOpen(false);
            }
            signature = "";
            rebuild();
            return;
        }
        // Back does not end the call; it leaves the call screen.
        moveTaskToBack(true);
    }
    private boolean handleAction(Intent intent) {
        if (intent == null || intent.getAction() == null) {
            return false;
        }
        String action = intent.getAction();
        Call ringing = BcwCallService.ringingCall();
        if (ringing == null) return false;
        if (action.endsWith("CALL_answer")) {
            answer(ringing);
            return true;
        } else if (action.endsWith("CALL_decline")) {
            decline(ringing);
            return true;
        } else if (action.endsWith("CALL_message")) {
            showingQuickReplies = true;
            return true;
        }
        return false;
    }
    private void answer(Call call) {
        try {
            call.answer(VideoProfile.STATE_AUDIO_ONLY);
        } catch (Exception ignored) {}
        signature = "";
        rebuild();
    }
    private void decline(Call call) {
        try { call.reject(false, null); } catch (Exception ignored) {}
        signature = "";
        rebuild();
    }

    private String currentSignature() {
        StringBuilder sb = new StringBuilder();
        for (Call c : BcwCallService.calls) {
            sb.append(BcwCallService.numberOf(c)).append(':')
                .append(c.getState()).append(';');
        }
        sb.append(showingQuickReplies).append(showingKeypad)
            .append(showingAddCall).append(showingManage);
        BcwCallService service = BcwCallService.instance;
        if (service != null) {
            sb.append(service.isSpeakerOn()).append(service.isMuted())
                .append(service.isRecording());
        }
        return sb.toString();
    }
    private void rebuildIfChanged() {
        if (!currentSignature().equals(signature)) rebuild();
        if (BcwCallService.calls.isEmpty()) finish();
    }

    private void rebuild() {
        signature = currentSignature();
        List<Call> calls = BcwCallService.calls;
        if (calls.isEmpty()) {
            finish();
            return;
        }
        Call ringing = BcwCallService.ringingCall();
        if (ringing == null) incomingFocusCall = null;
        if (ringing != null && showingQuickReplies) {
            buildQuickReplies(ringing);
        } else if (ringing != null) {
            buildIncoming(ringing);
        } else if (showingKeypad) {
            buildKeypad();
        } else if (showingAddCall) {
            buildAddCall();
        } else if (showingManage) {
            buildManageCalls();
        } else {
            buildInCall();
        }
    }

    // ---------- view helpers ----------
    /** Full-height root, no scroll: controls anchor at the
     *  bottom, directly above the phone navigation keys. */
    private LinearLayout rootLayoutFixed() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        root.setPadding(pad, pad, pad, pad);
        setContentView(root);
        return root;
    }
    private void spacer(LinearLayout root) {
        View v = new View(this);
        v.setImportantForAccessibility(
            View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        v.setFocusable(false);
        root.addView(v, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
    }
    private LinearLayout rootLayout() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        root.setPadding(pad, pad, pad, pad);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(root);
        setContentView(scroll);
        return root;
    }
    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
    private TextView line(LinearLayout root, String text, int size,
            boolean heading) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(size);
        tv.setFocusable(true);
        tv.setImportantForAccessibility(
            View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        if (heading && android.os.Build.VERSION.SDK_INT >= 28) {
            tv.setAccessibilityHeading(true);
        }
        duckOnAccessibilityFocus(tv);
        root.addView(tv, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT));
        return tv;
    }
    private Button button(LinearLayout parent, String label,
            final Runnable action) {
        Button b = new Button(this);
        b.setText(label);
        b.setContentDescription(label);
        b.setTextSize(18);
        b.setMinHeight(dp(64));
        b.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { action.run(); }
        });
        duckOnAccessibilityFocus(b);
        parent.addView(b, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT));
        return b;
    }
    private LinearLayout row(LinearLayout root) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        root.addView(row, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT));
        return row;
    }
    private Button rowButton(LinearLayout row, String label,
            final Runnable action) {
        Button b = new Button(this);
        b.setText(label);
        b.setContentDescription(label);
        b.setTextSize(17);
        b.setMinHeight(dp(72));
        b.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { action.run(); }
        });
        duckOnAccessibilityFocus(b);
        row.addView(b, new LinearLayout.LayoutParams(0,
            LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        return b;
    }
    /**
     * Ringtone ducks while the screen reader actually
     * speaks this stop (owner order 2026-12-25). The old
     * fixed 2.5-second duck per focus, with a separate
     * unduck timer each time, cut the first full ring,
     * raised the ringtone mid-sentence on long labels,
     * and fought the announcer's duck. Now the service
     * decides: full ring for the first user gap, then
     * actual accessibility audio drives the duck, with
     * this label-length estimate only as fallback.
     */
    private void duckOnAccessibilityFocus(View view) {
        view.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public boolean performAccessibilityAction(View host,
                    int action, Bundle args) {
                boolean result =
                    super.performAccessibilityAction(host, action, args);
                if (action == android.view.accessibility
                        .AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS
                        && BcwCallService.instance != null
                        && !BcwCallService.instance.isQuickReplyOpen()) {
                    CharSequence label =
                        host.getContentDescription();
                    if (label == null
                            && host instanceof TextView) {
                        label = ((TextView) host).getText();
                    }
                    int length = label == null ? 12
                        : label.length();
                    long estimate = 600 + length * 55L;
                    BcwCallService.instance.noteFocusSpeech(
                        estimate);
                }
                return result;
            }
        });
    }
    private void focusFirst(View view) {
        view.requestFocus();
        view.sendAccessibilityEvent(
            AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED);
    }

    // ---------- incoming ----------
    private void buildIncoming(final Call call) {
        LinearLayout root = rootLayoutFixed();
        String number = BcwCallService.numberOf(call);
        String name = BcwPhone.contactNameFor(this, number);
        int slot = BcwCallService.slotOf(this, call);
        TextView heading = line(root,
            "Incoming call" + (slot > 0 ? " SIM " + slot : ""), 24, true);
        line(root, BcwPhone.identity(this, name, number), 22, false);
        // Previous call from this caller, full screen only.
        long last = lastCallFrom(number);
        if (last > 0) {
            line(root, "Last call: " + BcwPhone.dateTime(last), 17, false);
        }
        spacer(root);
        LinearLayout buttons = row(root);
        Button decline = rowButton(buttons, "Decline", new Runnable() {
            public void run() { decline(call); }
        });
        decline.setTextColor(Color.RED);
        rowButton(buttons, "Message", new Runnable() {
            public void run() {
                showingQuickReplies = true;
                if (BcwCallService.instance != null) {
                    BcwCallService.instance.setQuickReplyOpen(true);
                }
                signature = "";
                rebuild();
            }
        });
        Button answer = rowButton(buttons, "Answer", new Runnable() {
            public void run() { answer(call); }
        });
        answer.setTextColor(Color.rgb(0, 130, 0));
        // One voice tells the call. With the announcer on,
        // do not auto-focus the heading: that made the
        // screen reader speak "Incoming call SIM ..." at
        // once, then the announcer repeated the same call
        // after the gap -- two announcement systems. The
        // heading stays first in swipe order, and the
        // member's own swipes still speak and duck as
        // before. With the announcer off, the heading
        // focus is the only telling, so it stays. A
        // rebuild of the same ringing call never
        // re-focuses; returning from quick replies does.
        boolean announcerOn =
            BcwPhone.prefBool(this, "announcer", true);
        if (forceIncomingFocus
                || (!announcerOn && incomingFocusCall != call)) {
            focusFirst(heading);
        }
        incomingFocusCall = call;
        forceIncomingFocus = false;
    }
    private long lastCallFrom(String number) {
        long latest = 0;
        long now = System.currentTimeMillis();
        for (BcwPhone.CallRow r : BcwPhone.callLog(this, 100)) {
            if (BcwPhone.sameNumber(r.number, number)
                    && r.date < now - 60000 && r.date > latest) {
                latest = r.date;
            }
        }
        return latest;
    }
    private void buildQuickReplies(final Call call) {
        if (BcwCallService.instance != null) {
            BcwCallService.instance.setQuickReplyOpen(true);
        }
        LinearLayout root = rootLayout();
        String number = BcwCallService.numberOf(call);
        TextView heading = line(root, "Reply by message", 22, true);
        line(root, BcwPhone.identity(this,
            BcwPhone.contactNameFor(this, number), number), 18, false);
        for (int i = 0; i < BcwPhone.QUICK_REPLY_COUNT; i++) {
            final String reply = BcwPhone.quickReply(this, i);
            button(root, reply, new Runnable() {
                public void run() {
                    int slot = BcwCallService.slotOf(
                        BcwCallActivity.this, call);
                    boolean sent = BcwPhone.sendSms(
                        BcwCallActivity.this,
                        BcwCallService.numberOf(call), reply, slot);
                    if (!sent) {
                        BcwCallService.notifyPlain(BcwCallActivity.this,
                            "Message not sent",
                            "The quick reply was not sent. Check "
                                + "balance and signal.");
                    }
                    showingQuickReplies = false;
                    if (BcwCallService.instance != null) {
                        BcwCallService.instance.setQuickReplyOpen(false);
                    }
                    decline(call);
                }
            });
        }
        button(root, "Back to incoming call", new Runnable() {
            public void run() {
                forceIncomingFocus = true;
                showingQuickReplies = false;
                if (BcwCallService.instance != null) {
                    BcwCallService.instance.setQuickReplyOpen(false);
                }
                signature = "";
                rebuild();
            }
        });
        focusFirst(heading);
    }

    // ---------- in call ----------
    private void buildInCall() {
        final List<Call> calls = BcwCallService.calls;
        final Call call = BcwCallService.primaryCall();
        if (call == null) { finish(); return; }
        LinearLayout root = rootLayoutFixed();
        String number = BcwCallService.numberOf(call);
        String name = BcwPhone.contactNameFor(this, number);
        TextView heading = line(root,
            BcwPhone.identity(this, name, number), 22, true);
        // Call time starts only when the call is answered /
        // connected (owner order 2026-12-26): telecom connect
        // time when it gives one, otherwise the moment the
        // call first reaches ACTIVE/HOLDING. While an
        // outgoing call is still connecting/dialling (not yet
        // answered) no counting starts; the line just says
        // Calling. A different primary call never inherits
        // the previous call's start.
        if (connectedCall != call) {
            connectedCall = call;
            connectedAt = 0;
        }
        if (call.getDetails().getConnectTimeMillis() > 0) {
            connectedAt = call.getDetails().getConnectTimeMillis();
        } else if (connectedAt == 0
                && (call.getState() == Call.STATE_ACTIVE
                    || call.getState() == Call.STATE_HOLDING)) {
            connectedAt = System.currentTimeMillis();
        }
        timerView = line(root, connectedAt > 0
            ? BcwPhone.clockText(Math.max(0,
                (System.currentTimeMillis() - connectedAt) / 1000))
            : call.getState() == Call.STATE_CONNECTING
                ? "Connecting" : "Calling",
            18, false);
        armTimer();
        // Call time speaks once when focus lands on it; the digits
        // keep changing silently, never announcing every second.
        timerView.setAccessibilityDelegate(
            new View.AccessibilityDelegate() {
                @Override public boolean performAccessibilityAction(
                        View host, int action, Bundle args) {
                    boolean result = super.performAccessibilityAction(
                        host, action, args);
                    if (action == android.view.accessibility
                            .AccessibilityNodeInfo
                            .ACTION_ACCESSIBILITY_FOCUS) {
                        if (connectedAt > 0) {
                            long seconds = Math.max(0,
                                (System.currentTimeMillis()
                                    - connectedAt) / 1000);
                            host.setContentDescription("Call time "
                                + BcwPhone.durationText(seconds));
                        } else {
                            host.setContentDescription(
                                "Calling. The call has not been "
                                + "answered yet, so call time has "
                                + "not started.");
                        }
                    }
                    return result;
                }
            });
        if (calls.size() > 1) {
            for (Call c : calls) {
                String n = BcwCallService.numberOf(c);
                line(root, BcwPhone.identity(this,
                        BcwPhone.contactNameFor(this, n), n)
                    + ", " + stateText(c.getState()), 16, false);
            }
        }
        final BcwCallService service = BcwCallService.instance;
        // Empty space above; the two settled button rows and
        // End call sit at the bottom, above the navigation keys.
        spacer(root);
        LinearLayout row1 = row(root);
        rowButton(row1, service != null && service.isSpeakerOn()
                ? "Speaker on" : "Speaker", new Runnable() {
            public void run() {
                if (service != null) {
                    service.setSpeaker(!service.isSpeakerOn());
                }
                signature = "";
                rebuild();
            }
        });
        rowButton(row1, service != null && service.isMuted()
                ? "Mute on" : "Mute", new Runnable() {
            public void run() {
                if (service != null) {
                    service.setMutedCall(!service.isMuted());
                }
                signature = "";
                rebuild();
            }
        });
        rowButton(row1, "Keypad", new Runnable() {
            public void run() {
                showingKeypad = true;
                signature = "";
                rebuild();
            }
        });
        final boolean held = call.getState() == Call.STATE_HOLDING;
        LinearLayout row2 = row(root);
        rowButton(row2, held ? "Unhold" : "Hold", new Runnable() {
            public void run() {
                try {
                    if (held) call.unhold(); else call.hold();
                } catch (Exception ignored) {}
                signature = "";
                rebuild();
            }
        });
        rowButton(row2, "Add call", new Runnable() {
            public void run() {
                showingAddCall = true;
                signature = "";
                rebuild();
            }
        });
        rowButton(row2, service != null && service.isRecording()
                ? "Stop recording" : "Record", new Runnable() {
            public void run() {
                if (service != null && !service.isRecording()
                        && checkSelfPermission(
                            android.Manifest.permission.RECORD_AUDIO)
                        != android.content.pm.PackageManager
                            .PERMISSION_GRANTED) {
                    requestPermissions(new String[]{
                        android.Manifest.permission.RECORD_AUDIO}, 71);
                    return;
                }
                if (service != null) service.toggleRecording();
                signature = "";
                rebuild();
            }
        });
        if (calls.size() >= 3) {
            button(root, "Manage calls", new Runnable() {
                public void run() {
                    showingManage = true;
                    signature = "";
                    rebuild();
                }
            });
        }
        if (calls.size() > 1) {
            LinearLayout row3 = row(root);
            rowButton(row3, "Merge calls", new Runnable() {
                public void run() { mergeCalls(); }
            });
            rowButton(row3, "Swap calls", new Runnable() {
                public void run() { swapCalls(); }
            });
            Button end = rowButton(row3, "End call", new Runnable() {
                public void run() { endCall(call); }
            });
            end.setTextColor(Color.RED);
        } else {
            Button end = button(root, "End call", new Runnable() {
                public void run() { endCall(call); }
            });
            end.setTextColor(Color.RED);
        }
        focusFirst(heading);
    }
    private String stateText(int state) {
        switch (state) {
            case Call.STATE_ACTIVE: return "active";
            case Call.STATE_HOLDING: return "on hold";
            case Call.STATE_DIALING: return "dialling";
            case Call.STATE_RINGING: return "ringing";
            case Call.STATE_CONNECTING: return "connecting";
            default: return "call";
        }
    }
    private void endCall(Call call) {
        try { call.disconnect(); } catch (Exception ignored) {}
        signature = "";
        rebuild();
    }
    private void mergeCalls() {
        List<Call> calls = BcwCallService.calls;
        try {
            Call active = null;
            for (Call c : calls) {
                if (c.getState() == Call.STATE_ACTIVE) active = c;
            }
            if (active == null && !calls.isEmpty()) active = calls.get(0);
            for (Call c : calls) {
                if (c != active) {
                    active.conference(c);
                    break;
                }
            }
        } catch (Exception ignored) {}
        signature = "";
        rebuild();
    }
    private void swapCalls() {
        List<Call> calls = BcwCallService.calls;
        if (calls.size() >= 3) {
            showingManage = true;
            signature = "";
            rebuild();
            return;
        }
        try {
            for (Call c : calls) {
                if (c.getState() == Call.STATE_ACTIVE) c.hold();
                else if (c.getState() == Call.STATE_HOLDING) c.unhold();
            }
        } catch (Exception ignored) {}
        signature = "";
        rebuild();
    }
    private void buildManageCalls() {
        LinearLayout root = rootLayout();
        TextView heading = line(root, "Manage calls", 22, true);
        line(root, "Tap a call to end it. With Swap, tap a call "
            + "here to make it active.", 16, false);
        for (final Call c : BcwCallService.calls) {
            String number = BcwCallService.numberOf(c);
            String label = BcwPhone.identity(this,
                    BcwPhone.contactNameFor(this, number), number)
                + ", " + stateText(c.getState());
            button(root, label + ". Tap to end this call",
                new Runnable() {
                    public void run() { endCall(c); }
                });
            if (c.getState() == Call.STATE_HOLDING) {
                button(root, "Make active: " + label, new Runnable() {
                    public void run() {
                        try {
                            for (Call other : BcwCallService.calls) {
                                if (other != c && other.getState()
                                        == Call.STATE_ACTIVE) {
                                    other.hold();
                                }
                            }
                            c.unhold();
                        } catch (Exception ignored) {}
                        showingManage = false;
                        signature = "";
                        rebuild();
                    }
                });
            }
        }
        button(root, "Back to call", new Runnable() {
            public void run() {
                showingManage = false;
                signature = "";
                rebuild();
            }
        });
        focusFirst(heading);
    }
    private void buildKeypad() {
        LinearLayout root = rootLayout();
        TextView heading = line(root, "Keypad", 22, true);
        final Call call = BcwCallService.primaryCall();
        String[] keys = {"1","2","3","4","5","6","7","8","9","*","0","#"};
        for (int r = 0; r < 4; r++) {
            LinearLayout line = row(root);
            for (int col = 0; col < 3; col++) {
                final String key = keys[r * 3 + col];
                rowButton(line, key, new Runnable() {
                    public void run() {
                        if (call != null) {
                            try {
                                call.playDtmfTone(key.charAt(0));
                                handler.postDelayed(new Runnable() {
                                    public void run() {
                                        try { call.stopDtmfTone(); }
                                        catch (Exception ignored) {}
                                    }
                                }, 200);
                            } catch (Exception ignored) {}
                        }
                    }
                });
            }
        }
        button(root, "Close keypad", new Runnable() {
            public void run() {
                showingKeypad = false;
                signature = "";
                rebuild();
            }
        });
        focusFirst(heading);
    }
    private void buildAddCall() {
        LinearLayout root = rootLayout();
        TextView heading = line(root, "Add call", 22, true);
        final EditText number = new EditText(this);
        number.setHint("Phone number");
        number.setContentDescription("Phone number");
        number.setInputType(android.text.InputType.TYPE_CLASS_PHONE);
        number.setTextSize(20);
        root.addView(number, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT));
        String[] keys = {"1","2","3","4","5","6","7","8","9","*","0","#"};
        for (int r = 0; r < 4; r++) {
            LinearLayout line = row(root);
            for (int col = 0; col < 3; col++) {
                final String key = keys[r * 3 + col];
                rowButton(line, key, new Runnable() {
                    public void run() { number.append(key); }
                });
            }
        }
        // Call button below 0 (owner order).
        button(root, "Call", new Runnable() {
            public void run() {
                String num = number.getText().toString().trim();
                if (num.isEmpty()) return;
                try {
                    TelecomManager tm = (TelecomManager)
                        getSystemService(TELECOM_SERVICE);
                    tm.placeCall(Uri.parse("tel:" + Uri.encode(num)),
                        new Bundle());
                } catch (Exception ignored) {}
                showingAddCall = false;
                signature = "";
                rebuild();
            }
        });
        button(root, "Back to call", new Runnable() {
            public void run() {
                showingAddCall = false;
                signature = "";
                rebuild();
            }
        });
        focusFirst(heading);
    }
}
