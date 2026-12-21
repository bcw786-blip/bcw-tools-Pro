package __PACKAGE__;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.media.AudioAttributes;
import android.media.SoundPool;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

/**
 * Document Reader OCR sounds: a start cue, a seamless loop
 * while the page the member is waiting on is prepared, and a
 * finish cue the moment that page is ready.
 *
 * Scope is the waited-on page only. Background OCR of the rest
 * of the book, the better-model download, and pages that are
 * already ready make no sound at all. Every wait is keyed
 * (document generation + page); beginning the same wait twice
 * is a no-op, a new wait supersedes the old one, and
 * finish/cancel only act on their own key.
 *
 * Playback is SoundPool, the same proven mechanism Cash Reader
 * uses (owner report 2026-12-21: the previous hand-parsed
 * AudioTrack static-mode path was never heard on his phone,
 * while Cash Reader sounds through SoundPool are heard; every
 * failure branch of the old path was silent). The loop WAV is
 * seamless at the wrap (shell/generate-ocr-sounds.py), so
 * SoundPool looping has no audible cut, restart or silence.
 * Volume is Low/Medium/High only, no Off (owner order
 * 2026-12-21), default Medium, stored on this phone.
 * Sound failure never breaks reading.
 */
public final class OcrSounds {
    private OcrSounds() {}

    private static final String TAG = "BCW-OCR-SOUND";
    private static final long LOOP_DELAY_MS = 420;

    static final int BEGIN_NOOP = 0;
    static final int BEGIN_START = 1;
    static final int BEGIN_SUPERSEDE = 2;

    /** Pure: what beginning key means given the active wait. */
    static int decideBegin(long activeKey, long key) {
        if (key == 0 || key == activeKey) return BEGIN_NOOP;
        return activeKey == 0 ? BEGIN_START : BEGIN_SUPERSEDE;
    }

    /** Pure: sounds are always on (owner order 2026-12-20:
     *  no on/off choice; a stored "off" from an older version
     *  must never silence them again). */
    static boolean enabledFor(String stored) {
        return true;
    }

    public static boolean enabled(Context ctx) {
        return true;
    }

    // ---------- volume: Low / Medium / High, no Off ----------

    public static int volumeLevel(Context ctx) {
        int level = ctx.getSharedPreferences("document_reader",
            Context.MODE_PRIVATE).getInt("ocr_sound_level", 1);
        return level < 0 || level > 2 ? 1 : level;
    }

    static float scaleFor(int level) {
        return level == 0 ? 0.35f : level == 1 ? 0.65f : 1.0f;
    }

    public static String volumeLabel(Context ctx) {
        String[] names = {"Low", "Medium", "High"};
        return "Document Reader OCR sound volume: "
            + names[volumeLevel(ctx)] + ". Tap to change";
    }

    /** Cycle Low -> Medium -> High; returns the new level.
     *  Applies to a live loop at once. */
    public static int cycleVolume(Context ctx) {
        int level = (volumeLevel(ctx) + 1) % 3;
        ctx.getSharedPreferences("document_reader",
            Context.MODE_PRIVATE).edit()
            .putInt("ocr_sound_level", level).apply();
        synchronized (OcrSounds.class) {
            if (pool != null && loopStream != 0) {
                float v = scaleFor(level);
                pool.setVolume(loopStream, v, v);
            }
        }
        return level;
    }

    /** Play the finish cue once at the chosen volume, so the
     *  member can hear the level (and prove the path works)
     *  without waiting for a page. */
    public static void preview(Context ctx) {
        registerLifecycle(ctx);
        synchronized (OcrSounds.class) {
            ensurePoolLocked(ctx);
            playLocked(ctx, RES_FINISH, false);
        }
    }

    // ---------- wait lifecycle (called by DocReader) ----------

    private static long activeKey = 0;
    private static boolean foreground = true;
    private static Handler handler;
    private static boolean lifecycleRegistered = false;

    private static Handler handler() {
        if (handler == null) {
            handler = new Handler(Looper.getMainLooper());
        }
        return handler;
    }

    /** Load the three sounds once. */
    public static void preload(final Context ctx) {
        registerLifecycle(ctx);
        synchronized (OcrSounds.class) {
            ensurePoolLocked(ctx);
        }
    }

    public static void beginWait(Context ctx, long key) {
        registerLifecycle(ctx);
        synchronized (OcrSounds.class) {
            int decision = decideBegin(activeKey, key);
            if (decision == BEGIN_NOOP) return;
            if (decision == BEGIN_SUPERSEDE) stopLoopLocked();
            activeKey = key;
            foreground = true;
            ensurePoolLocked(ctx);
            playLocked(ctx, RES_START, false);
            startLoopLocked(ctx, key, LOOP_DELAY_MS);
        }
    }

    public static void finishWait(Context ctx, long key,
            boolean success) {
        synchronized (OcrSounds.class) {
            if (key == 0 || key != activeKey) return;
            activeKey = 0;
            stopLoopLocked();
            if (success) {
                ensurePoolLocked(ctx);
                playLocked(ctx, RES_FINISH, false);
            }
        }
    }

    /** Wait abandoned (cancel / stop / Back / superseded). */
    public static void cancelWait(long key) {
        synchronized (OcrSounds.class) {
            if (key == 0 || key != activeKey) return;
            activeKey = 0;
            stopLoopLocked();
        }
    }

    /** Any wait abandoned (another document, leaving reader). */
    public static void cancelAny() {
        synchronized (OcrSounds.class) {
            if (activeKey == 0 && loopStream == 0) return;
            activeKey = 0;
            stopLoopLocked();
        }
    }

    // ---------- app lifecycle ----------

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
                                stopLoopLocked();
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
            stopLoopLocked();
        }
    }

    private static void onForeground(Context ctx) {
        synchronized (OcrSounds.class) {
            foreground = true;
            if (activeKey != 0) {
                ensurePoolLocked(ctx);
                startLoopLocked(ctx, activeKey, 0);
            }
        }
    }

    // ---------- SoundPool internals (lock held) ----------

    private static final int RES_START = 0;
    private static final int RES_LOOP = 1;
    private static final int RES_FINISH = 2;
    private static SoundPool pool;
    private static final int[] soundIds = new int[3];
    private static final boolean[] loaded = new boolean[3];
    private static int loopStream = 0;
    // A cue asked for before its sound finished loading is
    // played when loading completes, never dropped silently.
    private static int pendingCue = -1;
    private static Context appCtx;

    private static int resId(int which) {
        return which == RES_START ? R.raw.bcw_ocr_start
            : which == RES_LOOP ? R.raw.bcw_ocr_loop
            : R.raw.bcw_ocr_finish;
    }

    private static void ensurePoolLocked(Context ctx) {
        if (pool != null || ctx == null) return;
        try {
            appCtx = ctx.getApplicationContext();
            AudioAttributes attrs = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(
                    AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build();
            pool = new SoundPool.Builder()
                .setMaxStreams(3).setAudioAttributes(attrs)
                .build();
            pool.setOnLoadCompleteListener(
                new SoundPool.OnLoadCompleteListener() {
                    public void onLoadComplete(SoundPool sp,
                            int sampleId, int status) {
                        synchronized (OcrSounds.class) {
                            for (int i = 0; i < 3; i++) {
                                if (soundIds[i] == sampleId) {
                                    loaded[i] = status == 0;
                                }
                            }
                            if (pendingCue >= 0
                                    && loaded[pendingCue]
                                    && appCtx != null) {
                                int cue = pendingCue;
                                pendingCue = -1;
                                playLocked(appCtx, cue, false);
                            }
                            if (activeKey != 0 && foreground
                                    && loaded[RES_LOOP]
                                    && loopStream == 0
                                    && appCtx != null) {
                                startLoopLocked(appCtx,
                                    activeKey, 0);
                            }
                        }
                    }
                });
            for (int i = 0; i < 3; i++) {
                soundIds[i] = pool.load(appCtx, resId(i), 1);
            }
        } catch (Throwable t) {
            Log.e(TAG, "sound pool failed", t);
            pool = null;
        }
    }

    private static void playLocked(Context ctx, int which,
            boolean loop) {
        if (pool == null) return;
        if (!loaded[which]) {
            if (!loop) pendingCue = which;
            return;
        }
        float v = scaleFor(volumeLevel(ctx));
        int stream = pool.play(soundIds[which], v, v, 1,
            loop ? -1 : 0, 1f);
        if (loop) loopStream = stream;
    }

    private static void startLoopLocked(final Context ctx,
            final long key, long delayMs) {
        if (loopStream != 0) return;
        Runnable start = new Runnable() {
            public void run() {
                synchronized (OcrSounds.class) {
                    if (key != activeKey || !foreground
                            || loopStream != 0) return;
                    playLocked(ctx, RES_LOOP, true);
                }
            }
        };
        if (delayMs > 0) handler().postDelayed(start, delayMs);
        else start.run();
    }

    private static void stopLoopLocked() {
        if (pool != null && loopStream != 0) {
            pool.stop(loopStream);
        }
        loopStream = 0;
    }

    // ---------- WAV parsing (kept for the regression test) --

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
                if (format != 1) return null;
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
}
