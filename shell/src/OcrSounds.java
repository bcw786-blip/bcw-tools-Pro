package __PACKAGE__;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;

/**
 * Document Reader OCR sounds: a soft start cue, a very quiet
 * seamless loop while the page the member is waiting on is
 * prepared, and a finish cue the moment that page is ready.
 *
 * Scope is the waited-on page only. Background OCR of the rest
 * of the book, the better-model download, and pages that are
 * already ready make no sound at all: a loop over a whole
 * 130-page book, or a finish cue for a page nobody is waiting
 * for, would be noise over the screen reader. Every wait is
 * keyed (document generation + page); beginning the same wait
 * twice is a no-op, a new wait supersedes the old one, and
 * finish/cancel only act on their own key, so duplicates and
 * stale completions can neither double the loop nor leave it
 * stuck. Cancel, Stop, Back, opening another document, an OCR
 * error, turning the setting off, backgrounding the app and
 * destroying the activity all stop the loop; only a page that
 * became readable while still being waited on, in the
 * foreground, earns the finish cue.
 *
 * Playback is AudioTrack in static mode with loop points over
 * the loop WAV's own PCM (shell/generate-ocr-sounds.py): the
 * mixer loops sample-exactly with no app thread, so heavy OCR
 * on the CPU cannot make the loop stutter, and there is no
 * decoder gap or encoder padding at the wrap as there can be
 * with a looping OGG. The loop fades in under the start cue
 * and fades out under the finish cue, so there is never a
 * silent hole or a hard cut between the three sounds. Levels
 * live in the files (start -15, loop -25, finish -13 dBFS
 * peak) on the media stream, well under the screen reader;
 * the member's media volume and the OCR sounds on/off choice
 * (Document Reader, on by default, this phone only) both
 * apply. Sound failure never breaks reading: every entry
 * point swallows its own errors.
 */
public final class OcrSounds {
    private OcrSounds() {}

    private static final String TAG = "BCW-OCR-SOUND";
    static final String PREF_KEY = "bcw_ocr_sounds";
    // Loop starts under the start cue's tail; fades are short
    // enough to feel exact, long enough to never click.
    private static final long LOOP_DELAY_MS = 420;
    private static final long LOOP_FADE_IN_MS = 700;
    private static final long LOOP_FADE_OUT_MS = 140;
    private static final long START_FADE_OUT_MS = 90;

    static final int BEGIN_NOOP = 0;
    static final int BEGIN_START = 1;
    static final int BEGIN_SUPERSEDE = 2;

    /** Pure: what beginning key means given the active wait. */
    static int decideBegin(long activeKey, long key) {
        if (key == 0 || key == activeKey) return BEGIN_NOOP;
        return activeKey == 0 ? BEGIN_START : BEGIN_SUPERSEDE;
    }

    /** Pure: stored choice; unset means on (the default). */
    static boolean enabledFor(String stored) {
        return !"off".equals(stored);
    }

    public static boolean enabled(Context ctx) {
        try {
            return enabledFor(ApiClient.pref(ctx, PREF_KEY));
        } catch (Throwable t) {
            return true;
        }
    }

    /**
     * The member's on/off choice, applied at once: off fades
     * the loop out now; on during a wait fades the loop in
     * (no start cue replay) and lets the finish cue play.
     */
    public static void setEnabled(Context ctx, boolean on) {
        try {
            ApiClient.putPref(ctx, PREF_KEY, on ? "on" : "off");
        } catch (Throwable ignored) {}
        synchronized (OcrSounds.class) {
            if (!on) {
                stopLoopLocked(LOOP_FADE_OUT_MS);
                stopOneShotLocked(startTrack, START_FADE_OUT_MS);
                startTrack = null;
            } else if (activeKey != 0 && foreground) {
                // After any fade-out still running, so two loops
                // never overlap even on a fast off/on toggle.
                startLoopLocked(ctx, activeKey, LOOP_FADE_OUT_MS);
            }
        }
    }

    // ---------- wait lifecycle (called by DocReader) ----------

    private static long activeKey = 0;
    private static boolean foreground = true;
    private static AudioTrack loopTrack;
    private static float loopVolume = 0f;
    private static AudioTrack startTrack;
    private static AudioTrack finishTrack;
    private static Handler handler;
    private static boolean lifecycleRegistered = false;

    private static Handler handler() {
        if (handler == null) {
            handler = new Handler(Looper.getMainLooper());
        }
        return handler;
    }

    /** Load the three PCM buffers off the UI thread, once. */
    public static void preload(final Context ctx) {
        registerLifecycle(ctx);
        if (pcmCache[0] != null && pcmCache[1] != null
                && pcmCache[2] != null) return;
        final Context app = ctx.getApplicationContext();
        new Thread(new Runnable() {
            public void run() {
                try {
                    loadAll(app);
                } catch (Throwable ignored) {}
            }
        }, "bcw-ocr-sounds-load").start();
    }

    /**
     * OCR preparation for the waited-on page begins: start cue
     * now, loop fading in under its tail. Registered even when
     * sounds are off or the app is backgrounded, so turning
     * sounds on / returning mid-wait joins the loop, and the
     * finish cue still knows its wait.
     */
    public static void beginWait(Context ctx, long key) {
        registerLifecycle(ctx);
        synchronized (OcrSounds.class) {
            int decision = decideBegin(activeKey, key);
            if (decision == BEGIN_NOOP) return;
            if (decision == BEGIN_SUPERSEDE) {
                stopLoopLocked(START_FADE_OUT_MS);
                stopOneShotLocked(startTrack, START_FADE_OUT_MS);
                startTrack = null;
            }
            activeKey = key;
            if (!enabled(ctx) || !foreground) return;
            startTrack = playOneShotLocked(ctx, RES_START);
            startLoopLocked(ctx, key, LOOP_DELAY_MS);
        }
    }

    /**
     * The waited-on page is ready to show (success) or failed
     * (no finish cue: the announcement says so in words). The
     * loop fades out under the finish cue, which starts at
     * once, so the cue lands with the page, not after it.
     * Suppressed entirely in the background: no surprise sound
     * over another app, and no stale replay on return.
     */
    public static void finishWait(Context ctx, long key,
            boolean success) {
        synchronized (OcrSounds.class) {
            if (key == 0 || key != activeKey) return;
            activeKey = 0;
            stopLoopLocked(LOOP_FADE_OUT_MS);
            stopOneShotLocked(startTrack, START_FADE_OUT_MS);
            startTrack = null;
            if (success && enabled(ctx) && foreground) {
                finishTrack = playOneShotLocked(ctx, RES_FINISH);
            }
        }
    }

    /** Wait abandoned (cancel / stop / Back / superseded). */
    public static void cancelWait(long key) {
        synchronized (OcrSounds.class) {
            if (key == 0 || key != activeKey) return;
            activeKey = 0;
            stopLoopLocked(LOOP_FADE_OUT_MS);
            stopOneShotLocked(startTrack, START_FADE_OUT_MS);
            startTrack = null;
        }
    }

    /** Any wait abandoned (another document, leaving reader). */
    public static void cancelAny() {
        synchronized (OcrSounds.class) {
            if (activeKey == 0 && loopTrack == null) return;
            activeKey = 0;
            stopLoopLocked(LOOP_FADE_OUT_MS);
            stopOneShotLocked(startTrack, START_FADE_OUT_MS);
            startTrack = null;
        }
    }

    // ---------- app lifecycle ----------

    /**
     * Backgrounding pauses the loop (OCR itself continues);
     * returning during the same wait resumes it with a fade,
     * no start cue replay. Registered once on the Application
     * so no screen has to remember to forward lifecycle.
     */
    private static void registerLifecycle(Context ctx) {
        synchronized (OcrSounds.class) {
            if (lifecycleRegistered || ctx == null) return;
            try {
                Application app = (Application)
                    ctx.getApplicationContext();
                app.registerActivityLifecycleCallbacks(
                    new Application.ActivityLifecycleCallbacks() {
                        public void onActivityCreated(Activity a,
                                Bundle b) {}
                        public void onActivityStarted(Activity a) {}
                        public void onActivityResumed(Activity a) {
                            onForeground(a);
                        }
                        public void onActivityPaused(Activity a) {
                            onBackground();
                        }
                        public void onActivityStopped(Activity a) {}
                        public void onActivitySaveInstanceState(
                                Activity a, Bundle b) {}
                        public void onActivityDestroyed(Activity a) {
                            synchronized (OcrSounds.class) {
                                activeKey = 0;
                                stopLoopLocked(0);
                                stopOneShotLocked(startTrack, 0);
                                stopOneShotLocked(finishTrack, 0);
                                startTrack = null;
                                finishTrack = null;
                            }
                        }
                    });
                lifecycleRegistered = true;
            } catch (Throwable t) {
                Log.e(TAG, "lifecycle register failed", t);
            }
        }
    }

    private static void onBackground() {
        synchronized (OcrSounds.class) {
            foreground = false;
            // Fade rather than hard-pause: no click, and the
            // track is released so nothing can drone on in the
            // background if a later callback is missed.
            stopLoopLocked(LOOP_FADE_OUT_MS);
        }
    }

    private static void onForeground(Context ctx) {
        synchronized (OcrSounds.class) {
            foreground = true;
            if (activeKey != 0 && enabled(ctx)) {
                startLoopLocked(ctx, activeKey, 0);
            }
        }
    }

    // ---------- playback internals (lock held) ----------

    private static final int RES_START = 0;
    private static final int RES_LOOP = 1;
    private static final int RES_FINISH = 2;
    private static final Wav[] pcmCache = new Wav[3];

    private static void startLoopLocked(final Context ctx,
            final long key, long delayMs) {
        if (loopTrack != null) return;
        Runnable start = new Runnable() {
            public void run() {
                synchronized (OcrSounds.class) {
                    if (key != activeKey || !foreground
                            || !enabled(ctx)
                            || loopTrack != null) return;
                    try {
                        Wav wav = load(ctx, RES_LOOP);
                        AudioTrack track = newTrack(wav);
                        if (track == null) return;
                        // Sample-exact mixer loop over the whole
                        // buffer, forever, until stopped. If the
                        // phone refuses the loop points, stay
                        // silent rather than play once and die.
                        if (track.setLoopPoints(0, wav.frames, -1)
                                != AudioTrack.SUCCESS) {
                            releaseQuietly(track);
                            return;
                        }
                        track.setVolume(0f);
                        loopTrack = track;
                        loopVolume = 0f;
                        track.play();
                        fadeLoopLocked(1f, LOOP_FADE_IN_MS);
                    } catch (Throwable t) {
                        Log.e(TAG, "loop start failed", t);
                        releaseQuietly(loopTrack);
                        loopTrack = null;
                    }
                }
            }
        };
        if (delayMs > 0) handler().postDelayed(start, delayMs);
        else start.run();
    }

    private static void stopLoopLocked(long fadeMs) {
        final AudioTrack track = loopTrack;
        if (track == null) return;
        loopTrack = null;
        if (fadeMs <= 0) {
            releaseQuietly(track);
            loopVolume = 0f;
            return;
        }
        fadeTrack(track, loopVolume, 0f, fadeMs, true);
        loopVolume = 0f;
    }

    private static AudioTrack playOneShotLocked(Context ctx,
            int which) {
        try {
            // Never stack two of the same cue.
            AudioTrack old = which == RES_START
                ? startTrack : finishTrack;
            stopOneShotLocked(old, START_FADE_OUT_MS);
            Wav wav = load(ctx, which);
            AudioTrack track = newTrack(wav);
            if (track == null) return null;
            track.setVolume(1f);
            track.play();
            final AudioTrack done = track;
            long ms = wav.frames * 1000L
                / Math.max(1, wav.sampleRate) + 400;
            handler().postDelayed(new Runnable() {
                public void run() { releaseQuietly(done); }
            }, ms);
            return track;
        } catch (Throwable t) {
            Log.e(TAG, "cue start failed", t);
            return null;
        }
    }

    private static void stopOneShotLocked(AudioTrack track,
            long fadeMs) {
        if (track == null) return;
        if (fadeMs <= 0) {
            releaseQuietly(track);
            return;
        }
        fadeTrack(track, 1f, 0f, fadeMs, true);
    }

    /** Fade the live loop (volume tracked so stops fade from
     *  wherever the fade-in had reached). */
    private static void fadeLoopLocked(final float to,
            final long durationMs) {
        final AudioTrack track = loopTrack;
        if (track == null) return;
        final float from = loopVolume;
        final long started = System.currentTimeMillis();
        handler().post(new Runnable() {
            public void run() {
                synchronized (OcrSounds.class) {
                    if (loopTrack != track) return;
                    float f = durationMs <= 0 ? 1f
                        : Math.min(1f, (System.currentTimeMillis()
                            - started) / (float) durationMs);
                    loopVolume = from + (to - from) * f;
                    try { track.setVolume(loopVolume); }
                    catch (Throwable ignored) {}
                    if (f < 1f) handler().postDelayed(this, 30);
                }
            }
        });
    }

    /** Fade a detached track out, then release it. */
    private static void fadeTrack(final AudioTrack track,
            final float from, final float to,
            final long durationMs, final boolean release) {
        final long started = System.currentTimeMillis();
        handler().post(new Runnable() {
            public void run() {
                float f = durationMs <= 0 ? 1f
                    : Math.min(1f, (System.currentTimeMillis()
                        - started) / (float) durationMs);
                try {
                    track.setVolume(from + (to - from) * f);
                } catch (Throwable ignored) {}
                if (f < 1f) {
                    handler().postDelayed(this, 25);
                } else if (release) {
                    releaseQuietly(track);
                }
            }
        });
    }

    private static AudioTrack newTrack(Wav wav) {
        AudioTrack track = new AudioTrack.Builder()
            .setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(
                    AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build())
            .setAudioFormat(new AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(wav.sampleRate)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build())
            .setBufferSizeInBytes(wav.pcm.length)
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build();
        if (track.getState() != AudioTrack.STATE_INITIALIZED) {
            releaseQuietly(track);
            return null;
        }
        int written = track.write(wav.pcm, 0, wav.pcm.length);
        if (written < wav.pcm.length) {
            releaseQuietly(track);
            return null;
        }
        return track;
    }

    private static void releaseQuietly(AudioTrack track) {
        if (track == null) return;
        try { track.pause(); } catch (Throwable ignored) {}
        try { track.flush(); } catch (Throwable ignored) {}
        try { track.release(); } catch (Throwable ignored) {}
    }

    // ---------- WAV loading ----------

    /** Parsed mono 16-bit WAV: header facts + raw PCM bytes. */
    static final class Wav {
        final int sampleRate;
        final int frames;
        final byte[] pcm;
        Wav(int sampleRate, int frames, byte[] pcm) {
            this.sampleRate = sampleRate;
            this.frames = frames;
            this.pcm = pcm;
        }
    }

    /**
     * Pure WAV chunk walk (fmt + data), mono 16-bit PCM only:
     * exactly what generate-ocr-sounds.py writes. Returns null
     * on anything else instead of guessing.
     */
    static Wav parseWav(byte[] bytes) {
        if (bytes == null || bytes.length < 44) return null;
        if (!chunkIs(bytes, 0, "RIFF")
                || !chunkIs(bytes, 8, "WAVE")) return null;
        int sampleRate = 0;
        int channels = 0;
        int bits = 0;
        int pos = 12;
        while (pos + 8 <= bytes.length) {
            long size = u32le(bytes, pos + 4);
            int body = pos + 8;
            if (size < 0 || body + size > bytes.length) return null;
            if (chunkIs(bytes, pos, "fmt ")) {
                if (size < 16) return null;
                int format = u16le(bytes, body);
                channels = u16le(bytes, body + 2);
                sampleRate = (int) u32le(bytes, body + 4);
                bits = u16le(bytes, body + 14);
                if (format != 1) return null;  // PCM only
            } else if (chunkIs(bytes, pos, "data")) {
                if (channels != 1 || bits != 16
                        || sampleRate <= 0) return null;
                int length = (int) size & ~1;
                byte[] pcm = new byte[length];
                System.arraycopy(bytes, body, pcm, 0, length);
                return new Wav(sampleRate, length / 2, pcm);
            }
            pos = body + (int) size + ((int) size & 1);
        }
        return null;
    }

    private static boolean chunkIs(byte[] b, int pos, String id) {
        if (pos + 4 > b.length) return false;
        for (int i = 0; i < 4; i++) {
            if (b[pos + i] != (byte) id.charAt(i)) return false;
        }
        return true;
    }

    private static int u16le(byte[] b, int pos) {
        return (b[pos] & 0xff) | ((b[pos + 1] & 0xff) << 8);
    }

    private static long u32le(byte[] b, int pos) {
        return (b[pos] & 0xffL) | ((b[pos + 1] & 0xffL) << 8)
            | ((b[pos + 2] & 0xffL) << 16)
            | ((b[pos + 3] & 0xffL) << 24);
    }

    private static int resId(int which) {
        return which == RES_START ? R.raw.bcw_ocr_start
            : which == RES_LOOP ? R.raw.bcw_ocr_loop
            : R.raw.bcw_ocr_finish;
    }

    private static Wav load(Context ctx, int which) throws Exception {
        synchronized (pcmCache) {
            if (pcmCache[which] != null) return pcmCache[which];
        }
        InputStream in = ctx.getResources()
            .openRawResource(resId(which));
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[32768];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            Wav wav = parseWav(bos.toByteArray());
            if (wav == null) {
                throw new Exception("OCR sound file unreadable");
            }
            synchronized (pcmCache) {
                if (pcmCache[which] == null) pcmCache[which] = wav;
                return pcmCache[which];
            }
        } finally {
            in.close();
        }
    }

    private static void loadAll(Context ctx) throws Exception {
        load(ctx, RES_START);
        load(ctx, RES_LOOP);
        load(ctx, RES_FINISH);
    }
}
