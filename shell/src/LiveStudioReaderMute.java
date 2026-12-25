package __PACKAGE__;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.List;

/**
 * Reader mute for BCW Live Studio: while the member's screen
 * reader is actually speaking, the microphone feed into the
 * stream is gated so viewers do not hear the reader.
 *
 * Detection is real accessibility-audio detection first: Android
 * reports active playback configurations, and screen-reader
 * speech carries USAGE_ASSISTANCE_ACCESSIBILITY. Some phones /
 * readers do not expose that stream, so as a fallback (the same
 * method the Voice Room already uses) an accessibility-focus
 * change starts an estimated speech window from the focused
 * label's length. Either signal means "reader speaking".
 *
 * Honest limits, also stated in the UI: the member's own voice
 * during that window is gated too, and with headphones the
 * reader is already private, so the gate is exempt then
 * (member can turn the exemption off).
 *
 * Battery: this watcher only runs while live or recording and
 * only when Reader mute is On (default Off). Nothing polls when
 * the studio is closed or idle.
 */
public final class LiveStudioReaderMute {

    public interface Listener {
        void onReaderSpeaking(boolean speaking);
    }

    private final Context ctx;
    private final Listener listener;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private AudioManager audioManager;
    private AudioManager.AudioPlaybackCallback playbackCallback;
    private boolean running;
    private boolean speaking;
    private boolean headphonesExempt = true;
    private View decorView;
    private String lastFocusLabel = "";
    private long focusWindowUntilMs;

    private final Runnable poll = new Runnable() {
        public void run() {
            if (!running) return;
            update();
            handler.postDelayed(this, 250);
        }
    };

    public LiveStudioReaderMute(Context ctx, Listener listener) {
        this.ctx = ctx.getApplicationContext();
        this.listener = listener;
    }

    /** decorView is the activity window decor, used only for the
     *  focus-change fallback; may be null. */
    public void start(View decorView, boolean headphonesExempt) {
        this.decorView = decorView;
        this.headphonesExempt = headphonesExempt;
        if (running) return;
        running = true;
        try {
            audioManager = (AudioManager) ctx.getSystemService(
                Context.AUDIO_SERVICE);
            if (audioManager != null
                    && Build.VERSION.SDK_INT >= 26) {
                playbackCallback =
                    new AudioManager.AudioPlaybackCallback() {
                        public void onPlaybackConfigChanged(
                                List<AudioPlaybackConfiguration>
                                    configs) {
                            handler.post(new Runnable() {
                                public void run() { update(); }
                            });
                        }
                    };
                audioManager.registerAudioPlaybackCallback(
                    playbackCallback, handler);
            }
        } catch (Throwable ignored) {}
        handler.post(poll);
    }

    public void stop() {
        running = false;
        handler.removeCallbacks(poll);
        try {
            if (audioManager != null && playbackCallback != null
                    && Build.VERSION.SDK_INT >= 26) {
                audioManager.unregisterAudioPlaybackCallback(
                    playbackCallback);
            }
        } catch (Throwable ignored) {}
        playbackCallback = null;
        setSpeaking(false);
    }

    public boolean isSpeaking() { return speaking; }

    private void setSpeaking(boolean value) {
        if (speaking == value) return;
        speaking = value;
        if (listener != null) {
            try { listener.onReaderSpeaking(value); }
            catch (Throwable ignored) {}
        }
    }

    private void update() {
        if (!running) return;
        if (headphonesExempt && headphonesInUse()) {
            setSpeaking(false);
            return;
        }
        boolean now = accessibilityAudioActive()
            || focusWindowActive();
        setSpeaking(now);
    }

    /** True while any active playback stream is accessibility
     *  speech (the screen reader's voice). */
    private boolean accessibilityAudioActive() {
        try {
            if (audioManager == null
                    || Build.VERSION.SDK_INT < 26) return false;
            List<AudioPlaybackConfiguration> configs =
                audioManager.getActivePlaybackConfigurations();
            if (configs == null) return false;
            for (AudioPlaybackConfiguration c : configs) {
                AudioAttributes attrs = c.getAudioAttributes();
                if (attrs != null && attrs.getUsage()
                        == AudioAttributes
                            .USAGE_ASSISTANCE_ACCESSIBILITY) {
                    return true;
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    /** Fallback: a new accessibility focus means the reader is
     *  about to speak that label; gate for its estimated speech
     *  time (~14 chars/sec + buffer), extended by each swipe. */
    private boolean focusWindowActive() {
        long now = System.currentTimeMillis();
        try {
            if (decorView != null) {
                AccessibilityNodeInfo root =
                    decorView.createAccessibilityNodeInfo();
                if (root != null) {
                    AccessibilityNodeInfo focused = root.findFocus(
                        AccessibilityNodeInfo.FOCUS_ACCESSIBILITY);
                    if (focused != null) {
                        CharSequence cd =
                            focused.getContentDescription();
                        CharSequence tx = focused.getText();
                        String label = cd != null && cd.length() > 0
                            ? cd.toString()
                            : (tx == null ? "" : tx.toString());
                        android.graphics.Rect r =
                            new android.graphics.Rect();
                        focused.getBoundsInScreen(r);
                        String key = label + "@" + r.left + ","
                            + r.top;
                        if (!label.isEmpty()
                                && !key.equals(lastFocusLabel)) {
                            lastFocusLabel = key;
                            long ms = 900 + label.length() * 72L;
                            if (ms < 1200) ms = 1200;
                            if (ms > 120000) ms = 120000;
                            focusWindowUntilMs = now + ms;
                        }
                    }
                    root.recycle();
                }
            }
        } catch (Throwable ignored) {}
        return now < focusWindowUntilMs;
    }

    public boolean headphonesInUse() {
        try {
            AudioManager am = audioManager != null ? audioManager
                : (AudioManager) ctx.getSystemService(
                    Context.AUDIO_SERVICE);
            if (am == null) return false;
            for (AudioDeviceInfo d : am.getDevices(
                    AudioManager.GET_DEVICES_OUTPUTS)) {
                int t = d.getType();
                if (t == AudioDeviceInfo.TYPE_WIRED_HEADPHONES
                        || t == AudioDeviceInfo.TYPE_WIRED_HEADSET
                        || t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                        || t == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                        || t == AudioDeviceInfo.TYPE_USB_HEADSET
                        || (Build.VERSION.SDK_INT >= 31
                            && t == AudioDeviceInfo.TYPE_BLE_HEADSET)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }
}
