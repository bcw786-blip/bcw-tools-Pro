package __PACKAGE__;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;

/**
 * BCW's own exact message-sent and voice-record start/end sounds.
 * Start is played to completion (plus a guard) before microphone
 * capture begins, end only after the recorder has stopped, and
 * sent only after the server accepts the message, so none of
 * these cues is recorded into a voice note.
 */
public final class SentSound {
    private SentSound() {}

    private static MediaPlayer player;
    private static long endSoundUntilMs;
    private static long lastReceivedSoundMs;

    private static MediaPlayer create(Context ctx, String name) {
        int id = ctx.getResources().getIdentifier(
            name, "raw", ctx.getPackageName());
        if (id == 0) return null;
        MediaPlayer mp = MediaPlayer.create(ctx, id);
        if (mp == null) return null;
        // Media/main-speaker stream (never earpiece or the
        // notification stream); phone media volume applies.
        mp.setAudioAttributes(new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build());
        mp.setVolume(0.85f, 0.85f);
        return mp;
    }

    private static void stopCurrent() {
        try {
            if (player != null) player.release();
        } catch (Throwable ignored) {}
        player = null;
    }

    /** Play exact record-start sound, then run after guard. */
    public static void playRecordStartThen(final Context ctx,
            final Runnable after) {
        final Handler handler = new Handler(Looper.getMainLooper());
        final boolean[] done = new boolean[1];
        final Runnable finish = new Runnable() {
            public void run() {
                if (done[0]) return;
                done[0] = true;
                handler.postDelayed(after, 140);
            }
        };
        try {
            stopCurrent();
            player = create(ctx, "bcw_voice_record_start");
            if (player == null) {
                finish.run();
                return;
            }
            player.setOnCompletionListener(
                new MediaPlayer.OnCompletionListener() {
                    public void onCompletion(MediaPlayer mp) {
                        stopCurrent();
                        finish.run();
                    }
                });
            player.setOnErrorListener(
                new MediaPlayer.OnErrorListener() {
                    public boolean onError(MediaPlayer mp,
                            int what, int extra) {
                        stopCurrent();
                        finish.run();
                        return true;
                    }
                });
            player.start();
            handler.postDelayed(finish, 700);
        } catch (Throwable ignored) {
            stopCurrent();
            finish.run();
        }
    }

    /** Play exact record-end sound; caller has stopped recorder. */
    public static void playRecordEnd(Context ctx) {
        endSoundUntilMs = System.currentTimeMillis() + 240;
        playNamed(ctx, "bcw_voice_record_end");
    }

    /** Exact in-chat received cue, once per new arrival batch. */
    public static void playReceivedThenAnnounce(final Context ctx,
            final Ui.Screen screen, final String message) {
        long now = System.currentTimeMillis();
        if (now - lastReceivedSoundMs < 900) {
            screen.announce(message);
            return;
        }
        lastReceivedSoundMs = now;
        AudioManager audio = (AudioManager) ctx.getSystemService(
            Context.AUDIO_SERVICE);
        if (audio != null
                && audio.getRingerMode() != AudioManager.RINGER_MODE_NORMAL) {
            // Silent/vibrate: no in-chat sound, announcement only.
            screen.announce(message);
            return;
        }
        playNamed(ctx, "bcw_message_received_in_chat");
        new Handler(Looper.getMainLooper()).postDelayed(
            new Runnable() {
                public void run() { screen.announce(message); }
            }, 400);
    }

    public static void play(Context ctx) {
        playNamed(ctx, "bcw_message_sent");
    }

    private static void playNamed(Context ctx, String name) {
        try {
            stopCurrent();
            player = create(ctx, name);
            if (player == null) return;
            player.setOnCompletionListener(
                new MediaPlayer.OnCompletionListener() {
                    public void onCompletion(MediaPlayer mp) {
                        stopCurrent();
                    }
                });
            player.start();
        } catch (Throwable ignored) {
            stopCurrent();
        }
    }

    /** Sent sound, then announce only (no status line). */
    public static void playSentThenAnnounce(
            final MainActivity act, final Ui.Screen screen,
            final String message) {
        if (!act.isCurrent(screen) || !act.isForeground()) {
            return;
        }
        play(act);
        new Handler(Looper.getMainLooper()).postDelayed(
            new Runnable() {
                public void run() {
                    if (act.isCurrent(screen)
                            && act.isForeground()) {
                        screen.announce(message);
                    }
                }
            }, 340);
    }

    public static void playThenAnnounce(final MainActivity act,
            final Ui.Screen screen, final String message) {
        // Left this chat before server acceptance: no sent sound
        // (and no announcement) outside that chat.
        if (!act.isCurrent(screen) || !act.isForeground()) return;
        long wait = Math.max(0,
            endSoundUntilMs - System.currentTimeMillis());
        new Handler(Looper.getMainLooper()).postDelayed(
            new Runnable() {
                public void run() {
                    if (!act.isCurrent(screen)
                            || !act.isForeground()) return;
                    play(act);
                    new Handler(Looper.getMainLooper()).postDelayed(
                        new Runnable() {
                            public void run() {
                                if (act.isCurrent(screen)
                                        && act.isForeground()) {
                                    screen.ok(message);
                                }
                            }
                        }, 340);
                }
            }, wait);
    }
}
