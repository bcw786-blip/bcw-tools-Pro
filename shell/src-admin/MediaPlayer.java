package __PACKAGE__;

import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.VideoView;
import java.io.File;

/**
 * BCW Admin small media check player (owner decision
 * 2026-12-22 night): Admin carries NO BCW Player and NO
 * player engines, to keep the Admin app light. Chat media
 * plays here with the phone's own simple player, like a
 * voice message, just to check the content. Admin holders
 * also have the public app for the full BCW Player.
 * This file replaces shell/src/MediaPlayer.java in the
 * Admin build only (see shell/build-apk.py).
 */
public final class MediaPlayer {
    private MediaPlayer() {}

    public static void open(final MainActivity act,
            final Uri uri, final String displayName) {
        if (uri == null) {
            act.announceCurrent("This media file could not "
                + "be opened.");
            return;
        }
        act.navShow(new Ui.Factory() {
            public Ui.Screen create() {
                return screen(act, uri, displayName);
            }
        });
    }

    public static void open(MainActivity act, File file,
            String displayName) {
        if (file == null) {
            act.announceCurrent("This media file could not "
                + "be opened.");
            return;
        }
        open(act, Uri.fromFile(file),
            displayName == null || displayName.isEmpty()
                ? file.getName() : displayName);
    }

    public static void openQueue(final MainActivity act,
            final java.util.List<Playlists.Entry> entries,
            final int index, final String label) {
        if (entries == null || entries.isEmpty()
                || index < 0 || index >= entries.size()) {
            act.announceCurrent("Nothing to play here.");
            return;
        }
        open(act, entries.get(index).uri,
            entries.get(index).name);
    }

    public static boolean hasActive() { return false; }
    public static boolean isPlaying() { return false; }
    public static String nowPlayingName() { return ""; }

    public static void openCurrent(final MainActivity act) {
        act.announceCurrent("Nothing is playing now.");
    }

    public static void stopPlayback() {}

    public static boolean closeOptionsOverlayIfOpen(
            MainActivity act) {
        return false;
    }

    static java.util.List<String[]> recentList(
            MainActivity act) {
        return new java.util.ArrayList<String[]>();
    }

    public static void openSettings(final MainActivity act) {
        act.navShow(new Ui.Factory() {
            public Ui.Screen create() {
                Ui.Screen screen = new Ui.Screen(act,
                    "Player Settings");
                screen.line("BCW Admin has only a small "
                    + "media check player, to keep this app "
                    + "light. For the full BCW Player, use "
                    + "the BCW Tools Pro app.");
                screen.placeStatus();
                NativeTools.backButton(screen);
                return screen;
            }
        });
    }

    private static Ui.Screen screen(final MainActivity act,
            final Uri uri, final String displayName) {
        final String name = displayName == null
                || displayName.isEmpty()
            ? "Media file" : displayName;
        final Ui.Screen screen = new Ui.Screen(act,
            "Media check");
        screen.line(name);
        screen.hint("Small check player in BCW Admin. "
            + "For the full BCW Player, use the BCW Tools "
            + "Pro app.");
        screen.placeStatus();
        if (isImageName(name)) {
            ImageView image = new ImageView(act);
            image.setImageURI(uri);
            image.setContentDescription("Image: " + name);
            image.setAdjustViewBounds(true);
            screen.add(image, 10);
            NativeTools.backButton(screen);
            return screen;
        }
        final boolean video = isVideoName(name);
        final VideoView videoView = video
            ? new VideoView(act) : null;
        final android.media.MediaPlayer[] audio =
            new android.media.MediaPlayer[1];
        final TextView progress = screen.line("0:00 / 0:00");
        final SeekBar seek = new SeekBar(act);
        seek.setMax(1000);
        seek.setContentDescription("Position slider. Swipe "
            + "up or down to move forward or back.");
        screen.add(seek, 6);
        final Handler handler =
            new Handler(Looper.getMainLooper());
        final boolean[] playing = {false};
        final Runnable[] tick = new Runnable[1];
        final Button[] playBtn = new Button[1];
        final Runnable stopTick = new Runnable() {
            public void run() {
                if (tick[0] != null) {
                    handler.removeCallbacks(tick[0]);
                }
            }
        };
        tick[0] = new Runnable() {
            public void run() {
                try {
                    long pos = video
                        ? videoView.getCurrentPosition()
                        : audio[0] == null ? 0
                        : audio[0].getCurrentPosition();
                    long total = video
                        ? videoView.getDuration()
                        : audio[0] == null ? 0
                        : audio[0].getDuration();
                    progress.setText(clock(pos) + " / "
                        + clock(total));
                    progress.setContentDescription(
                        progress.getText());
                    if (total > 0) {
                        seek.setProgress(
                            (int) (pos * 1000 / total));
                    }
                } catch (Exception ignored) {}
                if (playing[0]) {
                    handler.postDelayed(tick[0], 500);
                }
            }
        };
        seek.setOnSeekBarChangeListener(
            new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar bar,
                    int value, boolean fromUser) {
                if (!fromUser) return;
                try {
                    long total = video
                        ? videoView.getDuration()
                        : audio[0] == null ? 0
                        : audio[0].getDuration();
                    if (total <= 0) return;
                    int target = (int) (total * value / 1000);
                    if (video) videoView.seekTo(target);
                    else if (audio[0] != null) {
                        audio[0].seekTo(target);
                    }
                    progress.setText(clock(target) + " / "
                        + clock(total));
                } catch (Exception ignored) {}
            }
            public void onStartTrackingTouch(SeekBar bar) {}
            public void onStopTrackingTouch(SeekBar bar) {
                screen.announce(
                    progress.getText().toString());
            }
        });
        if (video) {
            videoView.setVideoURI(uri);
            videoView.setContentDescription("Video: " + name);
            screen.add(videoView, 10);
            videoView.setOnPreparedListener(
                new android.media.MediaPlayer
                        .OnPreparedListener() {
                public void onPrepared(
                        android.media.MediaPlayer mp) {
                    tick[0].run();
                }
            });
            videoView.setOnCompletionListener(
                new android.media.MediaPlayer
                        .OnCompletionListener() {
                public void onCompletion(
                        android.media.MediaPlayer mp) {
                    playing[0] = false;
                    stopTick.run();
                    if (playBtn[0] != null) {
                        playBtn[0].setText("Play");
                    }
                    screen.announce("Finished.");
                }
            });
            videoView.setOnErrorListener(
                new android.media.MediaPlayer.OnErrorListener() {
                public boolean onError(
                        android.media.MediaPlayer mp,
                        int what, int extra) {
                    playing[0] = false;
                    screen.err("This video cannot play in "
                        + "the small Admin player. Open it "
                        + "in the BCW Tools Pro app.");
                    return true;
                }
            });
        }
        playBtn[0] = screen.button("Play", new Ui.Action() {
            public void run() {
                try {
                    if (playing[0]) {
                        if (video) videoView.pause();
                        else if (audio[0] != null) {
                            audio[0].pause();
                        }
                        playing[0] = false;
                        stopTick.run();
                        playBtn[0].setText("Play");
                        screen.announce("Paused at "
                            + progress.getText());
                        return;
                    }
                    if (!video && audio[0] == null) {
                        audio[0] =
                            new android.media.MediaPlayer();
                        audio[0].setDataSource(act, uri);
                        audio[0].setOnCompletionListener(
                            new android.media.MediaPlayer
                                    .OnCompletionListener() {
                            public void onCompletion(
                                    android.media.MediaPlayer
                                        mp) {
                                playing[0] = false;
                                stopTick.run();
                                playBtn[0].setText("Play");
                                screen.announce("Finished.");
                            }
                        });
                        audio[0].prepare();
                    }
                    if (video) videoView.start();
                    else audio[0].start();
                    playing[0] = true;
                    playBtn[0].setText("Pause");
                    screen.announce("Playing " + name + ".");
                    tick[0].run();
                } catch (Exception e) {
                    playing[0] = false;
                    screen.err("This file cannot play in "
                        + "the small Admin player. Open it "
                        + "in the BCW Tools Pro app.");
                }
            }
        });
        screen.button("Stop", new Ui.Action() {
            public void run() {
                playing[0] = false;
                stopTick.run();
                try {
                    if (video) {
                        videoView.pause();
                        videoView.seekTo(0);
                    } else if (audio[0] != null) {
                        audio[0].pause();
                        audio[0].seekTo(0);
                    }
                } catch (Exception ignored) {}
                playBtn[0].setText("Play");
                progress.setText("0:00 / "
                    + progress.getText().toString()
                        .replaceFirst("^[^/]*/ ", ""));
                seek.setProgress(0);
                screen.announce("Stopped.");
            }
        });
        screen.onHide = new Runnable() {
            public void run() {
                playing[0] = false;
                stopTick.run();
                try {
                    if (video) videoView.pause();
                    else if (audio[0] != null) {
                        audio[0].pause();
                    }
                } catch (Exception ignored) {}
            }
        };
        NativeTools.backButton(screen);
        return screen;
    }

    private static String clock(long ms) {
        long secs = Math.max(0, Math.round(ms / 1000.0));
        long h = secs / 3600;
        long m = (secs % 3600) / 60;
        long sec = secs % 60;
        return h > 0
            ? String.format(java.util.Locale.US,
                "%d:%02d:%02d", h, m, sec)
            : String.format(java.util.Locale.US,
                "%d:%02d", m, sec);
    }

    public static String spokenClock(long millis) {
        return clock(millis);
    }

    public static String durationWords(long millis) {
        long secs = Math.max(0, Math.round(millis / 1000.0));
        long m = secs / 60;
        long sec = secs % 60;
        if (m == 0) return sec + " seconds";
        return m + " minutes " + sec + " seconds";
    }

    public static boolean isImageName(String name) {
        String ext = ArchiveTools.extensionOf(name);
        return ext.equals("jpg") || ext.equals("jpeg")
            || ext.equals("png") || ext.equals("gif")
            || ext.equals("webp") || ext.equals("bmp")
            || ext.equals("heic") || ext.equals("heif");
    }

    public static boolean isVideoName(String name) {
        String ext = ArchiveTools.extensionOf(name);
        return ext.equals("mp4") || ext.equals("mkv")
            || ext.equals("webm") || ext.equals("avi")
            || ext.equals("mov") || ext.equals("3gp")
            || ext.equals("3gpp") || ext.equals("m4v")
            || ext.equals("ts") || ext.equals("m2ts")
            || ext.equals("mts") || ext.equals("wmv")
            || ext.equals("flv") || ext.equals("f4v")
            || ext.equals("mpg") || ext.equals("mpeg")
            || ext.equals("mpe") || ext.equals("vob")
            || ext.equals("ogv") || ext.equals("rm")
            || ext.equals("rmvb") || ext.equals("asf")
            || ext.equals("divx") || ext.equals("swf");
    }

    public static boolean isAudioName(String name) {
        String ext = ArchiveTools.extensionOf(name);
        return ext.equals("mp3") || ext.equals("m4a")
            || ext.equals("m4b") || ext.equals("aac")
            || ext.equals("ogg") || ext.equals("oga")
            || ext.equals("opus") || ext.equals("wav")
            || ext.equals("wave") || ext.equals("flac")
            || ext.equals("amr") || ext.equals("awb")
            || ext.equals("wma") || ext.equals("mid")
            || ext.equals("midi") || ext.equals("aiff")
            || ext.equals("aif") || ext.equals("mka")
            || ext.equals("ac3") || ext.equals("eac3")
            || ext.equals("dts") || ext.equals("ape")
            || ext.equals("alac") || ext.equals("aifc")
            || ext.equals("ra") || ext.equals("voc")
            || ext.equals("caf") || ext.equals("spx");
    }
}
