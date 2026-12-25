package __PACKAGE__;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.graphics.Color;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.PlaybackParams;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.accessibility.AccessibilityManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import java.io.File;
import java.security.MessageDigest;
import java.util.Locale;

/**
 * BCW Player: one player for audio and video, same controls
 * for both, fully offline, screen-reader first. Built on Android's
 * own media player (free, built in); a rare format it cannot play
 * gets a clear spoken message, never silence.
 *
 * Layout (owner specification): file name at the top, time line
 * like 10:25 / 1:05:40, an accessible seek slider that speaks its
 * position, then fixed bottom controls that never scroll away:
 * Rewind | Play/Pause | Forward, and below them a single
 * Go to time button (plus Playback speed). There is no separate
 * Jump button: long-press Rewind or Forward opens Select jump
 * time (seconds / minutes / hours sections, only as far as the
 * file length allows, never a jump longer than the file). The
 * chosen jump is remembered, applies to both buttons, and focus
 * returns to the button that was long-pressed. Default jump is
 * 10 seconds. Button labels speak like "Rewind 10 seconds".
 *
 * Go to time shows plain number boxes (Hours / Minutes / Seconds /
 * Milliseconds, as the length needs), jumps exactly, refuses a
 * time longer than the file with a clear message and stays, and
 * keeps playing or paused exactly as it was.
 *
 * Speed 0.5x to 2x, resume where left off per file (remembered by
 * file path / Uri), audio focus with ducking (other sounds lower
 * this player instead of stopping it), and background playback:
 * leaving the player screen keeps playing, with a notification
 * (Rewind / Play-Pause / Forward) and a media session for headset
 * and lock-screen controls.
 *
 * Background honesty: PlaybackService below is a foreground
 * service of type mediaPlayback. The parent must declare it in
 * both manifests:
 *   <service android:name=".MediaPlayer$PlaybackService"
 *       android:exported="false"
 *       android:foregroundServiceType="mediaPlayback" />
 * (FOREGROUND_SERVICE + FOREGROUND_SERVICE_MEDIA_PLAYBACK are
 * already declared.) If that declaration is missing, starting it
 * fails quietly and playback still continues in the app process
 * with the notification shown, but Android may stop it sooner
 * when the app is swiped away. That fallback is deliberate, so
 * this file never crashes the app over a missing declaration.
 *
 * Video mode is fullscreen (owner refinement 2026-12-22):
 * controls and navigation keys show briefly, then auto-hide
 * for everyone including screen-reader users (no TalkBack
 * focus or swipe stops remain on hidden controls, immersive
 * system UI). Single tap (sighted) or double tap on the video
 * (screen reader on) brings them back; the hide timer resets
 * on control interaction and hides only after inactivity.
 * Audio mode keeps name/time/controls always visible.
 *
 * Entry points for the parent / File Manager:
 *   MediaPlayer.open(act, uri, displayName)
 *   MediaPlayer.open(act, file, displayName)
 *   MediaPlayer.openCurrent(act)   back to what is playing
 *   MediaPlayer.hasActive() / nowPlayingName() / stopPlayback()
 */
public final class MediaPlayer {
    private MediaPlayer() {}

    private static final String PREF_JUMP = "bcw_media_jump_seconds";
    private static final String PREF_SPEED = "bcw_media_speed";
    private static final String PREF_HIDE_SECONDS =
        "bcw_media_controls_hide_seconds";
    // Player settings (owner 2026-12-22)
    private static boolean prefBool(Context ctx, String key,
            boolean def) {
        return ApiClient.prefs(ctx).getBoolean(key, def);
    }
    static boolean askResume(Context ctx) {
        return prefBool(ctx, "bcw_player_ask_resume", true);
    }
    static boolean resumeMemory(Context ctx) {
        return prefBool(ctx, "bcw_player_resume_memory", true);
    }
    static boolean autoPlayNext(Context ctx) {
        return prefBool(ctx, "bcw_player_autoplay_next", true);
    }
    static boolean shuffleOn(Context ctx) {
        return prefBool(ctx, "bcw_player_shuffle", false);
    }
    static boolean backgroundOn(Context ctx) {
        // Default OFF (owner order 2026-12-22 night): Back
        // stops audio and video unless the member turned
        // Background playback On in Player Settings.
        return prefBool(ctx, "bcw_player_background", false);
    }
    static String repeatMode(Context ctx) {
        String r = ApiClient.pref(ctx, "bcw_player_repeat");
        return r.equals("one") || r.equals("all") ? r : "off";
    }
    private static long sleepDeadline;
    private static final Runnable sleepRunnable = new Runnable() {
        public void run() {
            State st = state;
            sleepDeadline = 0;
            if (st != null) {
                MainActivity act = st.act;
                stopPlayback();
                if (act != null) {
                    act.announceCurrent(
                        "Sleep timer finished. Player stopped.");
                }
            }
        }
    };
    static void setSleepTimer(Context ctx, int minutes) {
        handler.removeCallbacks(sleepRunnable);
        sleepDeadline = minutes <= 0 ? 0
            : System.currentTimeMillis() + minutes * 60000L;
        if (minutes > 0) {
            handler.postDelayed(sleepRunnable, minutes * 60000L);
        }
    }
    static int sleepMinutesLeft() {
        if (sleepDeadline <= 0) return 0;
        long left = sleepDeadline - System.currentTimeMillis();
        return left <= 0 ? 0
            : (int) Math.ceil(left / 60000.0);
    }
    static void rememberRecent(MainActivity act, Uri uri,
            String name) {
        try {
            String raw = ApiClient.pref(act, "bcw_player_recent");
            java.util.List<String> lines =
                new java.util.ArrayList<String>();
            lines.add(uri.toString() + "\t" + name);
            if (!raw.isEmpty()) {
                for (String line : raw.split("\n")) {
                    if (!line.startsWith(uri.toString() + "\t")
                            && lines.size() < 30) {
                        lines.add(line);
                    }
                }
            }
            StringBuilder sb = new StringBuilder();
            for (String line : lines) {
                if (sb.length() > 0) sb.append("\n");
                sb.append(line);
            }
            ApiClient.putPref(act, "bcw_player_recent",
                sb.toString());
        } catch (Exception ignored) {}
    }
    static java.util.List<String[]> recentList(
            MainActivity act) {
        java.util.List<String[]> out =
            new java.util.ArrayList<String[]>();
        String raw = ApiClient.pref(act, "bcw_player_recent");
        if (!raw.isEmpty()) {
            for (String line : raw.split("\n")) {
                String[] parts = line.split("\t", 2);
                if (parts.length == 2) out.add(parts);
            }
        }
        return out;
    }
    private static final String CHANNEL = "bcw_media_player";
    private static final int NOTIFICATION_ID = 4712;
    static final String ACTION_TOGGLE =
        "bcw.media.TOGGLE";
    static final String ACTION_REWIND =
        "bcw.media.REWIND";
    static final String ACTION_FORWARD =
        "bcw.media.FORWARD";
    static final String ACTION_STOP =
        "bcw.media.STOP";

    private static final float[] SPEEDS =
        {0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f, 2.25f,
        2.5f, 2.75f, 3.0f};

    /** One live playback, kept while the user moves around BCW. */
    private static final class State {
        MainActivity act;
        androidx.media3.exoplayer.ExoPlayer exo;
        VlcEngine vlc;
        boolean vlcTried;
        long abStart = -1, abEnd = -1;
        int volumeBoost = 100;
        TextView cueLine;
        Uri uri;
        String name = "";
        String resumeKey = "";
        boolean video;
        boolean image;
        boolean slideshowPlaying;
        float twoFingerStartY = -1f;
        boolean twoFingerDone;
        boolean prepared;
        boolean playing;
        boolean completed;
        boolean failed;
        boolean resumeWhenFocusReturns;
        int durationMs = 0;
        float speed = 1.0f;
        MediaSession session;
        AudioFocusRequest focusRequest;
        AudioManager.OnAudioFocusChangeListener focusListener;
        boolean focusHeld;
        boolean receiverRegistered;
        // Screen currently showing this playback, if any.
        Ui.Screen screen;
        TextView timeLine;
        SeekBar seekBar;
        Button playBtn;
        Button rewindBtn;
        Button forwardBtn;
        Button goToBtn;
        Button speedBtn;
        boolean optionsOpen;
        View optionsReturnFocus;
        SeekBar brightnessBar;
        float brightness = -1f;
        Button hideBtn;
        Button prevBtn;
        Button nextBtn;
        Button rotateBtn;
        // Folder / playlist queue (owner 2026-12-22): null for
        // a single file opened alone, so no Previous/Next.
        java.util.List<Playlists.Entry> queue;
        int queueIndex = -1;
        String queueLabel = "";
        SurfaceView surfaceView;
        boolean scrubbing;
        // Video fullscreen controls (owner refinement 2026-12-22)
        View videoFrame;
        View controlsOverlay;
        View optionsOverlay;
        Ui.Screen optionsScreen;
        TextView videoNameLine;
        boolean controlsVisible = true;
        long lastControlInteraction = 0;
        long lastTapAt = 0;
        float touchStartY = -1;
        float touchStartBrightness = 0.5f;
        long lastResumeSave = 0;
    }

    private static State state;
    // Brightness persists across Previous/Next in one player
    // session; leaving the player resets it (owner 2026-12-22).
    private static float sessionBrightness = -1f;
    private static boolean switchingQueue;
    private static final Handler handler =
        new Handler(Looper.getMainLooper());
    // Battery audit 2026-12-25: this 500 ms ticker used
    // to reschedule forever while a State existed --
    // paused, finished, or left behind in the background
    // -- waking the main thread twice a second for a
    // time line that was not moving. It now runs only
    // while actually playing or still opening, and is
    // re-armed by startPlaying/preparation.
    private static final Runnable ticker = new Runnable() {
        public void run() {
            State st = state;
            if (st == null || st.failed || st.completed) return;
            if (!st.playing && st.prepared) return;
            if (st.abStart >= 0 && st.abEnd > st.abStart
                    && st.playing && st.prepared
                    && positionMs(st) >= st.abEnd) {
                seekTo(st, (int) st.abStart, false);
            }
            refreshUi(st);
            saveResume(st, false);
            handler.postDelayed(this, 500);
        }
    };
    private static void armTicker() {
        handler.removeCallbacks(ticker);
        handler.postDelayed(ticker, 500);
    }

    // ================= entry points =================

    public static void open(final MainActivity act, final Uri uri,
            final String displayName) {
        if (uri == null) {
            act.announceCurrent("This media file could not be "
                + "opened.");
            return;
        }
        act.navShow(new Ui.Factory() {
            public Ui.Screen create() {
                return screen(act, uri, displayName);
            }
        });
    }

    /** Play a folder / playlist / category list as a queue:
     *  Previous and Next appear and the next file starts by
     *  itself when one finishes. */
    public static void openQueue(final MainActivity act,
            final java.util.List<Playlists.Entry> entries,
            final int index, final String label) {
        if (entries == null || entries.isEmpty()
                || index < 0 || index >= entries.size()) {
            act.announceCurrent("Nothing to play here.");
            return;
        }
        act.navShow(new Ui.Factory() {
            public Ui.Screen create() {
                return screen(act, entries.get(index).uri,
                    entries.get(index).name, entries, index,
                    label);
            }
        });
    }

    public static void open(MainActivity act, File file,
            String displayName) {
        if (file == null) {
            act.announceCurrent("This media file could not be "
                + "opened.");
            return;
        }
        open(act, Uri.fromFile(file),
            displayName == null || displayName.isEmpty()
                ? file.getName() : displayName);
    }

    public static boolean hasActive() {
        return state != null && state.exo != null && !state.failed;
    }

    public static boolean isPlaying() {
        return state != null && state.playing;
    }

    public static String nowPlayingName() {
        return state == null ? "" : state.name;
    }

    /** Back to the player screen for the current file. */
    public static void openCurrent(final MainActivity act) {
        if (!hasActive()) {
            act.announceCurrent("Nothing is playing now.");
            return;
        }
        final State st = state;
        act.navShow(new Ui.Factory() {
            public Ui.Screen create() {
                return buildScreen(act, st);
            }
        });
    }

    /** Stop playback completely and clear the notification. */
    public static void stopPlayback() {
        State st = state;
        if (st == null) return;
        saveResume(st, true);
        release(st);
        state = null;
        handler.removeCallbacks(ticker);
    }

    // ================= screen =================

    public static Ui.Screen screen(MainActivity act, Uri uri,
            String displayName) {
        return screen(act, uri, displayName, null, -1, "");
    }

    private static Ui.Screen screen(MainActivity act, Uri uri,
            String displayName,
            java.util.List<Playlists.Entry> queue, int queueIndex,
            String queueLabel) {
        State st = state;
        String name = displayName == null || displayName.isEmpty()
            ? nameFromUri(uri) : displayName;
        if (st != null && st.uri != null
                && st.uri.toString().equals(uri.toString())
                && !st.failed && !st.completed) {
            // Same file already loaded (background): show it again
            // without restarting.
            st.act = act;
            st.queue = queue;
            st.queueIndex = queueIndex;
            st.queueLabel = queueLabel == null ? "" : queueLabel;
            return buildScreen(act, st);
        }
        if (st != null) {
            saveResume(st, true);
            release(st);
            state = null;
        }
        st = new State();
        st.act = act;
        st.uri = uri;
        st.name = name;
        st.resumeKey = "bcw_media_resume_" + hash(uri.toString());
        String mime = mimeOf(act, uri);
        st.image = isImageName(name) || mime.startsWith("image/");
        st.video = !st.image && (isVideoName(name)
            || isVideoMime(mime));
        st.brightness = queue != null ? sessionBrightness : -1f;
        if (queue == null) sessionBrightness = -1f;
        st.speed = 1.0f; // speed is per-file only, never saved
        st.queue = queue;
        st.queueIndex = queueIndex;
        st.queueLabel = queueLabel == null ? "" : queueLabel;
        state = st;
        rememberRecent(act, uri, name);
        Ui.Screen screen = buildScreen(act, st);
        prepare(st);
        return screen;
    }

    private static Ui.Screen buildScreen(final MainActivity act,
            final State st) {
        if (st.video) return buildVideoScreen(act, st);
        if (st.image) return buildImageScreen(act, st);
        // Audio is always portrait (owner 2026-12-22).
        try {
            act.setRequestedOrientation(android.content.pm
                .ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        } catch (Exception ignored) {}
        final Ui.Screen screen = new Ui.Screen(act, "BCW Player");
        st.screen = screen;
        st.act = act;
        // Upper buttons at the TOP (owner 2026-12-23 23:07):
        // Back top-left, More options top-right corner, Stop
        // and Playlists in the first row under the header.
        // They used to sit in the scrolling content below the
        // name/time lines, so they appeared mid-screen.
        Button moreTop = Ui.makeButton(act, "More player options", 0,
            new Ui.Action() {
                public void run() { openMoreOptions(act, st); }
            });
        moreTop.setText("More options");
        moreTop.setContentDescription("More player options");
        screen.setHeaderRight(moreTop);
        LinearLayout topButtons = new LinearLayout(act);
        topButtons.setOrientation(LinearLayout.HORIZONTAL);
        Button stopTop = Ui.makeButton(act,
            "Stop and close player", 0, new Ui.Action() {
                public void run() {
                    stopPlayback();
                    act.navBack();
                    act.announceCurrent("Player stopped.");
                }
            });
        stopTop.setText("Stop and close player");
        stopTop.setSingleLine(true);
        stopTop.setTextSize(15);
        LinearLayout.LayoutParams stopLp =
            new LinearLayout.LayoutParams(0, Ui.dp(act, 54), 1.4f);
        stopLp.rightMargin = Ui.dp(act, 6);
        topButtons.addView(stopTop, stopLp);
        Button playlistsTop = Ui.makeButton(act, "Playlists", 0,
            new Ui.Action() {
                public void run() { Playlists.openList(act); }
            });
        playlistsTop.setSingleLine(true);
        playlistsTop.setTextSize(15);
        topButtons.addView(playlistsTop,
            new LinearLayout.LayoutParams(0, Ui.dp(act, 54), 1f));
        screen.add(topButtons, 6);
        // File name under the top buttons, one swipe stop.
        screen.line(st.name);
        if (hasQueue(st)) screen.line(queueWords(st));
        if (st.video) {
            SurfaceView surface = new SurfaceView(act);
            surface.setFocusable(false);
            surface.setImportantForAccessibility(
                View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            surface.setBackgroundColor(Color.BLACK);
            LinearLayout.LayoutParams lp =
                new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    Ui.dp(act, 220));
            lp.topMargin = Ui.dp(act, 10);
            screen.root.addView(surface, lp);
            st.surfaceView = surface;
            surface.getHolder().addCallback(
                new SurfaceHolder.Callback() {
                    public void surfaceCreated(SurfaceHolder holder) {
                        attachSurface(st);
                    }
                    public void surfaceChanged(SurfaceHolder holder,
                            int format, int width, int height) {}
                    public void surfaceDestroyed(SurfaceHolder holder) {
                        detachSurface(st);
                    }
                });
        } else {
            st.surfaceView = null;
        }
        st.timeLine = screen.line(timeText(st));
        screen.hint("Long press Rewind or Forward to select jump "
            + "time.");
        screen.placeStatus();
        NativeTools.backButton(screen);

        // Fixed bottom controls in ONE line (owner refinement
        // 2026-12-22): Go to time | Rewind Play/Pause Forward |
        // Playback speed, seek slider above this row.
        LinearLayout bar = new LinearLayout(act);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setBackgroundColor(Ui.bgColor(act));
        LinearLayout transport = Ui.barRow(act);
        st.goToBtn = Ui.barButton(act, "Go to time",
            new Ui.Action() {
                public void run() { openGoToTime(act, st); }
            });
        st.goToBtn.setText("Go to time");
        st.rewindBtn = Ui.barButton(act,
            "Rewind " + jumpWords(jumpSeconds(act)),
            new Ui.Action() {
                public void run() { jump(st, -1); }
            });
        st.rewindBtn.setText("Rewind");
        st.rewindBtn.setOnLongClickListener(
            new View.OnLongClickListener() {
                public boolean onLongClick(View v) {
                    openJumpSelect(act, st, true);
                    return true;
                }
            });
        st.playBtn = Ui.barButton(act,
            st.playing ? "Pause" : "Play", new Ui.Action() {
                public void run() { togglePlay(st); }
            });
        st.forwardBtn = Ui.barButton(act,
            "Forward " + jumpWords(jumpSeconds(act)),
            new Ui.Action() {
                public void run() { jump(st, 1); }
            });
        st.forwardBtn.setText("Forward");
        st.forwardBtn.setOnLongClickListener(
            new View.OnLongClickListener() {
                public boolean onLongClick(View v) {
                    openJumpSelect(act, st, false);
                    return true;
                }
            });
        st.speedBtn = makeSpeedButton(act, st, false);
        // Owner order 2026-12-22: left Playback speed +
        // Rewind, centre Play/Pause, right Forward + Go to
        // time. Five buttons, one line, seek slider above.
        transport.addView(st.speedBtn, Ui.barParams(act, 1f));
        transport.addView(st.rewindBtn, Ui.barParams(act, 1.1f));
        transport.addView(st.playBtn, Ui.barParams(act, 1f));
        transport.addView(st.forwardBtn, Ui.barParams(act, 1.1f));
        transport.addView(st.goToBtn, Ui.barParams(act, 0.8f));
        // Seek slider sits directly above this 5-button row;
        // Previous/Add to playlist/Next row goes below it
        // (owner refinement 2026-12-22).
        // Previous above Playback speed, Next above Go to
        // time, seek line between them (owner design
        // 2026-12-22); no queue = full-width seek line.
        bar.addView(makeSeekRow(act, st, false),
            new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        bar.addView(transport, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT));
        screen.bottomBar = bar;
        screen.root.setOnTouchListener(new View.OnTouchListener() {
            public boolean onTouch(View v, MotionEvent event) {
                return handleTwoFinger(st, event);
            }
        });

        screen.onHide = new Runnable() {
            public void run() {
                // Leaving the player: speed back to 1x normal.
                // Audio controls never auto-hide; the screen
                // may turn off by phone timeout and playback
                // continues. An options list is not leaving.
                if (!st.optionsOpen) resetSpeed(st);
                if (!st.optionsOpen && !switchingQueue
                        && !backgroundOn(act)) pausePlaying(st);
                saveResume(st, true);
                detachSurface(st);
                if (st.screen == screen) st.screen = null;
            }
        };
        screen.onResume = new Runnable() {
            public void run() {
                st.screen = screen;
                st.optionsOpen = false;
                attachSurface(st);
                refreshUi(st);
                updateTransportLabels(st);
            }
        };
        refreshUi(st);
        updateTransportLabels(st);
        return screen;
    }

    // ================= queue (folder / playlist) =================

    private static boolean hasQueue(State st) {
        return st.queue != null && st.queue.size() > 1
            && st.queueIndex >= 0;
    }

    private static String queueWords(State st) {
        if (!hasQueue(st)) return "";
        return (st.queueLabel == null || st.queueLabel.isEmpty()
                ? "Playing list" : st.queueLabel)
            + ", file " + (st.queueIndex + 1) + " of "
            + st.queue.size() + ".";
    }

    /** Previous / Add to playlist / Next row above the
     *  transport row. Previous and Next only in folder or
     *  playlist context; a single file shows Add to playlist
     *  alone. Swipe order: seek slider, Previous, Add to
     *  playlist, Next, Playback speed, Rewind, Play/Pause,
     *  Forward, Go to time. */
    private static Button makePrevButton(
            final MainActivity act, final State st,
            final boolean video) {
        String prevName = st.queueIndex > 0
            ? st.queue.get(st.queueIndex - 1).name : "";
        st.prevBtn = Ui.barButton(act,
            prevName.isEmpty() ? "Previous file, first file"
                : "Previous file, " + prevName,
            new Ui.Action() {
                public void run() {
                    if (video) controlInteraction(st);
                    switchQueue(st, -1);
                }
            });
        st.prevBtn.setText("Previous");
        return st.prevBtn;
    }

    private static Button makeNextButton(
            final MainActivity act, final State st,
            final boolean video) {
        String nextName = st.queueIndex + 1 < st.queue.size()
            ? st.queue.get(st.queueIndex + 1).name : "";
        st.nextBtn = Ui.barButton(act,
            nextName.isEmpty() ? "Next file, last file"
                : "Next file, " + nextName,
            new Ui.Action() {
                public void run() {
                    if (video) controlInteraction(st);
                    switchQueue(st, 1);
                }
            });
        st.nextBtn.setText("Next");
        return st.nextBtn;
    }

    /** Previous | seek/progress line | Next. Previous sits
     *  above Playback speed, Next above Go to time; the seek
     *  line between them is shortened only by those buttons.
     *  Without a queue the seek line is full width and there
     *  is no Previous/Next (owner design 2026-12-22). */
    private static LinearLayout makeSeekRow(
            final MainActivity act, final State st,
            final boolean video) {
        LinearLayout row = Ui.barRow(act);
        if (hasQueue(st)) {
            row.addView(makePrevButton(act, st, video),
                Ui.barParams(act, 1f));
        }
        st.seekBar = makeSeekBar(act, st);
        row.addView(st.seekBar, Ui.barParams(act, 3f));
        if (hasQueue(st)) {
            row.addView(makeNextButton(act, st, video),
                Ui.barParams(act, 1f));
        }
        return row;
    }

    /** Add to playlist row below the transport row. */
    private static LinearLayout makeQueueRow(
            final MainActivity act, final State st,
            final boolean video) {
        LinearLayout row = Ui.barRow(act);
        Button addBtn = Ui.barButton(act,
            "Add to playlist, " + st.name, new Ui.Action() {
                public void run() {
                    if (video) controlInteraction(st);
                    java.util.List<Playlists.Entry> one =
                        new java.util.ArrayList<Playlists.Entry>();
                    one.add(new Playlists.Entry(st.uri, st.name));
                    Playlists.openAdd(act, one, st.name);
                }
            });
        addBtn.setText("Add to playlist");
        row.addView(addBtn, Ui.barParams(act, 1.2f));
        if (hasQueue(st)) {
            Button saveBtn = Ui.barButton(act,
                "Save playlist", new Ui.Action() {
                    public void run() {
                        if (video) controlInteraction(st);
                        Playlists.openAdd(act, st.queue,
                            st.queueLabel.isEmpty()
                                ? "this playlist" : st.queueLabel);
                    }
                });
            saveBtn.setText("Save playlist");
            row.addView(saveBtn, Ui.barParams(act, 1f));
        }
        Button tracksBtn = Ui.barButton(act,
            "Audio and subtitle tracks", new Ui.Action() {
                public void run() {
                    if (video) controlInteraction(st);
                    openTracks(act, st);
                }
            });
        tracksBtn.setText("Tracks");
        row.addView(tracksBtn, Ui.barParams(act, 0.8f));
        Button moreBtn = Ui.barButton(act,
            "More player options", new Ui.Action() {
                public void run() {
                    if (video) controlInteraction(st);
                    openMoreOptions(act, st);
                }
            });
        moreBtn.setText("More");
        row.addView(moreBtn, Ui.barParams(act, 0.7f));
        return row;
    }

    /** Audio / subtitle track selection when the file has
     *  them (owner 2026-12-22), through Media3 track groups.
     *  Honest message when only one audio and no subtitles. */
    private static void openTracks(final MainActivity act,
            final State st) {
        if (st.vlc != null && st.prepared) {
            openVlcTracks(act, st);
            return;
        }
        if (st.exo == null || !st.prepared) {
            announceOnScreen(st, "Opening, please wait");
            return;
        }
        final androidx.media3.common.Tracks tracks =
            st.exo.getCurrentTracks();
        int audio = 0, subs = 0;
        for (androidx.media3.common.Tracks.Group group
                : tracks.getGroups()) {
            if (group.getType() == androidx.media3.common.C
                    .TRACK_TYPE_AUDIO) audio += group.length;
            if (group.getType() == androidx.media3.common.C
                    .TRACK_TYPE_TEXT) subs += group.length;
        }
        if (audio <= 1 && subs == 0) {
            announceOnScreen(st, "This file has one audio "
                + "track and no subtitle track.");
            return;
        }
        showOptions(act, st, new Ui.Factory() {
            public Ui.Screen create() {
                Ui.Screen screen = new Ui.Screen(act, "Tracks");
                NativeTools.backButton(screen);
                int audioNo = 0, subNo = 0;
                for (final androidx.media3.common.Tracks.Group
                        group : tracks.getGroups()) {
                    final int type = group.getType();
                    if (type != androidx.media3.common.C
                            .TRACK_TYPE_AUDIO
                            && type != androidx.media3.common.C
                                .TRACK_TYPE_TEXT) {
                        continue;
                    }
                    for (int i = 0; i < group.length; i++) {
                        final int index = i;
                        androidx.media3.common.Format format =
                            group.getTrackFormat(i);
                        String lang = format.language;
                        String langWords = lang == null
                                || lang.isEmpty()
                                || lang.equals("und")
                            ? "" : ", " + lang;
                        final String label;
                        if (type == androidx.media3.common.C
                                .TRACK_TYPE_AUDIO) {
                            audioNo++;
                            label = "Audio track " + audioNo
                                + langWords
                                + (group.isTrackSelected(i)
                                    ? ", selected" : "");
                        } else {
                            subNo++;
                            label = "Subtitle track " + subNo
                                + langWords
                                + (group.isTrackSelected(i)
                                    ? ", selected" : "");
                        }
                        screen.button(label,
                            android.R.drawable.ic_media_play,
                            new Ui.Action() {
                                public void run() {
                                    try {
                                        androidx.media3.common
                                            .TrackSelectionParameters
                                            .Builder builder =
                                            st.exo
                                            .getTrackSelectionParameters()
                                            .buildUpon();
                                        builder.setOverrideForType(
                                            new androidx.media3
                                                .common
                                                .TrackSelectionOverride(
                                                    group
                                                    .getMediaTrackGroup(),
                                                    index));
                                        if (type == androidx
                                                .media3.common.C
                                                .TRACK_TYPE_TEXT) {
                                            builder
                                                .setTrackTypeDisabled(
                                                    type, false);
                                        }
                                        st.exo
                                            .setTrackSelectionParameters(
                                                builder.build());
                                        act.announceCurrent(label
                                            + " selected.");
                                    } catch (Exception e) {
                                        act.announceCurrent(
                                            "That track could not "
                                            + "be selected.");
                                    }
                                    act.navBack();
                                }
                            });
                    }
                }
                if (subNo > 0) {
                    screen.button("Subtitles off",
                        android.R.drawable.ic_menu_close_clear_cancel,
                        new Ui.Action() {
                            public void run() {
                                try {
                                    st.exo
                                        .setTrackSelectionParameters(
                                            st.exo
                                            .getTrackSelectionParameters()
                                            .buildUpon()
                                            .setTrackTypeDisabled(
                                                androidx.media3
                                                    .common.C
                                                    .TRACK_TYPE_TEXT,
                                                true)
                                            .build());
                                } catch (Exception ignored) {}
                                act.announceCurrent(
                                    "Subtitles off.");
                                act.navBack();
                            }
                        });
                }
                NativeTools.backButton(screen);
                return screen;
            }
        });
    }

    private static void openVlcTracks(final MainActivity act,
            final State st) {
        final org.videolan.libvlc.MediaPlayer.TrackDescription[]
            audio = st.vlc.audioTracks();
        final org.videolan.libvlc.MediaPlayer.TrackDescription[]
            subs = st.vlc.spuTracks();
        int audioCount = audio == null ? 0 : audio.length;
        int subCount = subs == null ? 0 : subs.length;
        if (audioCount <= 1 && subCount <= 1) {
            announceOnScreen(st, "This file has one audio "
                + "track and no subtitle track.");
            return;
        }
        showOptions(act, st, new Ui.Factory() {
            public Ui.Screen create() {
                Ui.Screen screen = new Ui.Screen(act, "Tracks");
                NativeTools.backButton(screen);
                if (audio != null) {
                    for (final org.videolan.libvlc.MediaPlayer
                            .TrackDescription t : audio) {
                        if (t.id < 0) continue;
                        final String label = "Audio track, "
                            + t.name + (t.id == st.vlc
                                .audioTrack() ? ", selected"
                                : "");
                        screen.button(label,
                            android.R.drawable.ic_media_play,
                            new Ui.Action() {
                                public void run() {
                                    st.vlc.setAudioTrack(t.id);
                                    act.announceCurrent(label
                                        + " selected.");
                                    act.navBack();
                                }
                            });
                    }
                }
                if (subs != null) {
                    for (final org.videolan.libvlc.MediaPlayer
                            .TrackDescription t : subs) {
                        if (t.id < 0) continue;
                        final String label = "Subtitle track, "
                            + t.name + (t.id == st.vlc
                                .spuTrack() ? ", selected"
                                : "");
                        screen.button(label,
                            android.R.drawable.ic_media_play,
                            new Ui.Action() {
                                public void run() {
                                    st.vlc.setSpuTrack(t.id);
                                    act.announceCurrent(label
                                        + " selected.");
                                    act.navBack();
                                }
                            });
                    }
                    screen.button("Subtitles off",
                        android.R.drawable
                            .ic_menu_close_clear_cancel,
                        new Ui.Action() {
                            public void run() {
                                st.vlc.setSpuTrack(-1);
                                act.announceCurrent(
                                    "Subtitles off.");
                                act.navBack();
                            }
                        });
                }
                NativeTools.backButton(screen);
                return screen;
            }
        });
    }

    /** Best facilities of VLC and MX Player, in BCW's own
     *  labelled form (owner 2026-12-22): equalizer presets,
     *  volume boost, A-B repeat, chapters, aspect ratio,
     *  audio/subtitle delay, media information. */
    private static void openMoreOptions(
            final MainActivity act, final State st) {
        showOptions(act, st, new Ui.Factory() {
            public Ui.Screen create() {
                Ui.Screen screen = new Ui.Screen(act,
                    "More player options");
                NativeTools.backButton(screen);
                screen.placeStatus();
                screen.line(st.name);
                screen.line("Engine, " + (st.vlc != null
                    ? "BCW strong engine" : "BCW engine")
                    + ". Length " + fmtClock(st.durationMs)
                    + ", position "
                    + fmtClock(positionMs(st)) + ".");
                screen.button("Add to playlist, " + st.name,
                    android.R.drawable.ic_menu_add,
                    new Ui.Action() {
                        public void run() {
                            java.util.List<Playlists.Entry> one =
                                new java.util.ArrayList<
                                    Playlists.Entry>();
                            one.add(new Playlists.Entry(
                                st.uri, st.name));
                            Playlists.openAdd(act, one, st.name);
                        }
                    });
                if (hasQueue(st)) {
                    screen.button("Save playlist",
                        android.R.drawable.ic_menu_save,
                        new Ui.Action() {
                            public void run() {
                                Playlists.openAdd(act, st.queue,
                                    st.queueLabel.isEmpty()
                                        ? "this playlist"
                                        : st.queueLabel);
                            }
                        });
                }
                screen.button("Audio and subtitle tracks",
                    android.R.drawable.ic_menu_agenda,
                    new Ui.Action() {
                        public void run() {
                            openTracks(act, st);
                        }
                    });
                screen.subheading("A-B repeat");
                screen.button(st.abStart < 0
                        ? "Set A point here"
                        : "A point " + fmtClock(st.abStart)
                            + ". Set A point here again",
                    android.R.drawable.ic_media_play,
                    new Ui.Action() {
                        public void run() {
                            st.abStart = positionMs(st);
                            if (st.abEnd <= st.abStart) {
                                st.abEnd = -1;
                            }
                            act.announceCurrent("A point set "
                                + "at " + fmtClock(st.abStart)
                                + ".");
                            act.replaceCurrent(create());
                        }
                    });
                screen.button(st.abEnd < 0
                        ? "Set B point here and repeat A to B"
                        : "B point " + fmtClock(st.abEnd)
                            + ", repeating A to B. Set B "
                            + "point here again",
                    android.R.drawable.ic_media_ff,
                    new Ui.Action() {
                        public void run() {
                            if (st.abStart < 0) {
                                act.announceCurrent("Set the "
                                    + "A point first.");
                                return;
                            }
                            st.abEnd = positionMs(st);
                            if (st.abEnd <= st.abStart) {
                                st.abEnd = -1;
                                act.announceCurrent("B point "
                                    + "must be after A point.");
                                return;
                            }
                            seekTo(st, (int) st.abStart,
                                false);
                            act.announceCurrent("Repeating "
                                + fmtClock(st.abStart)
                                + " to " + fmtClock(st.abEnd)
                                + ".");
                            act.replaceCurrent(create());
                        }
                    });
                if (st.abStart >= 0) {
                    screen.button("Clear A-B repeat",
                        android.R.drawable
                            .ic_menu_close_clear_cancel,
                        new Ui.Action() {
                            public void run() {
                                st.abStart = -1;
                                st.abEnd = -1;
                                act.announceCurrent(
                                    "A-B repeat cleared.");
                                act.replaceCurrent(create());
                            }
                        });
                }
                if (st.vlc != null) {
                    screen.subheading("Equalizer");
                    screen.button("Equalizer off",
                        android.R.drawable
                            .ic_menu_preferences,
                        new Ui.Action() {
                            public void run() {
                                st.vlc.setEqualizerPreset(-1);
                                act.announceCurrent(
                                    "Equalizer off.");
                            }
                        });
                    int presets = VlcEngine
                        .equalizerPresetCount();
                    for (int i = 0; i < presets; i++) {
                        final int preset = i;
                        final String name = VlcEngine
                            .equalizerPresetName(i);
                        screen.button("Equalizer, " + name,
                            android.R.drawable
                                .ic_menu_preferences,
                            new Ui.Action() {
                                public void run() {
                                    st.vlc.setEqualizerPreset(
                                        preset);
                                    act.announceCurrent(
                                        "Equalizer " + name
                                        + ".");
                                }
                            });
                    }
                    screen.subheading("Volume boost");
                    int[] boosts = {100, 125, 150, 175, 200};
                    for (final int boost : boosts) {
                        screen.button("Volume " + boost
                                + " percent"
                                + (st.volumeBoost == boost
                                    ? ", selected" : ""),
                            android.R.drawable
                                .ic_lock_silent_mode_off,
                            new Ui.Action() {
                                public void run() {
                                    st.volumeBoost = boost;
                                    st.vlc.setVolumePercent(
                                        boost);
                                    act.announceCurrent(
                                        "Volume " + boost
                                        + " percent.");
                                    act.replaceCurrent(
                                        create());
                                }
                            });
                    }
                    screen.subheading("Audio and subtitle "
                        + "delay");
                    screen.button("Audio earlier by half "
                            + "second, now "
                            + (st.vlc.audioDelay() / 1000.0)
                            + " seconds",
                        android.R.drawable.ic_media_rew,
                        new Ui.Action() {
                            public void run() {
                                st.vlc.setAudioDelay(
                                    st.vlc.audioDelay()
                                    - 500);
                                act.replaceCurrent(create());
                            }
                        });
                    screen.button("Audio later by half "
                            + "second",
                        android.R.drawable.ic_media_ff,
                        new Ui.Action() {
                            public void run() {
                                st.vlc.setAudioDelay(
                                    st.vlc.audioDelay()
                                    + 500);
                                act.replaceCurrent(create());
                            }
                        });
                    screen.button("Subtitles earlier by half "
                            + "second, now "
                            + (st.vlc.spuDelay() / 1000.0)
                            + " seconds",
                        android.R.drawable.ic_media_rew,
                        new Ui.Action() {
                            public void run() {
                                st.vlc.setSpuDelay(
                                    st.vlc.spuDelay() - 500);
                                act.replaceCurrent(create());
                            }
                        });
                    screen.button("Subtitles later by half "
                            + "second",
                        android.R.drawable.ic_media_ff,
                        new Ui.Action() {
                            public void run() {
                                st.vlc.setSpuDelay(
                                    st.vlc.spuDelay() + 500);
                                act.replaceCurrent(create());
                            }
                        });
                    int chapters = st.vlc.chapterCount();
                    if (chapters > 1) {
                        screen.subheading("Chapters");
                        for (int i = 0; i < chapters; i++) {
                            final int chapter = i;
                            screen.button("Chapter "
                                    + (i + 1) + " of "
                                    + chapters,
                                android.R.drawable
                                    .ic_menu_agenda,
                                new Ui.Action() {
                                    public void run() {
                                        st.vlc.setChapter(
                                            chapter);
                                        act.announceCurrent(
                                            "Chapter "
                                            + (chapter + 1)
                                            + ".");
                                        act.navBack();
                                    }
                                });
                        }
                    }
                    if (st.video) {
                        screen.subheading("Picture shape");
                        String[][] shapes = {
                            {null, "Picture shape, original"},
                            {"16:9", "Picture shape, 16 by 9"},
                            {"4:3", "Picture shape, 4 by 3"},
                            {"1:1", "Picture shape, square"},
                            {"2.35:1",
                                "Picture shape, cinema wide"}};
                        for (final String[] shape : shapes) {
                            screen.button(shape[1],
                                android.R.drawable
                                    .ic_menu_view,
                                new Ui.Action() {
                                    public void run() {
                                        st.vlc.setAspectRatio(
                                            shape[0]);
                                        act.announceCurrent(
                                            shape[1] + ".");
                                    }
                                });
                        }
                    }
                } else {
                    screen.line("Equalizer, volume boost, "
                        + "chapters and delay controls appear "
                        + "when this file plays on the strong "
                        + "engine.");
                }
                NativeTools.backButton(screen);
                return screen;
            }
        });
    }

    /** Player Settings (owner 2026-12-22). */
    public static void openSettings(final MainActivity act) {
        act.navShow(new Ui.Factory() {
            public Ui.Screen create() {
                return settingsScreen(act);
            }
        });
    }

    private static Ui.Screen settingsScreen(
            final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act,
            "Player Settings");
        NativeTools.backButton(screen);
        screen.placeStatus();
        addToggle(act, screen, "Ask resume or start from "
                + "beginning", "bcw_player_ask_resume", true);
        addToggle(act, screen, "Remember resume position",
            "bcw_player_resume_memory", true);
        addToggle(act, screen, "Auto-play next in playlist",
            "bcw_player_autoplay_next", true);
        addToggle(act, screen, "Shuffle",
            "bcw_player_shuffle", false);
        addToggle(act, screen, "Background playback",
            "bcw_player_background", false);
        screen.hint("Background playback is Off by default. "
            + "With it Off, Back stops the audio or video. "
            + "Turn it On only if you want playback to "
            + "continue after leaving the player.");
        screen.subheading("Repeat");
        String[][] repeats = {{"off", "Repeat off"},
            {"one", "Repeat one file"},
            {"all", "Repeat all in playlist"}};
        for (final String[] r : repeats) {
            screen.button(r[1] + (r[0].equals(repeatMode(act))
                    ? ", selected" : ""),
                android.R.drawable.ic_menu_rotate,
                new Ui.Action() {
                    public void run() {
                        ApiClient.putPref(act,
                            "bcw_player_repeat", r[0]);
                        act.replaceCurrent(settingsScreen(act));
                        act.announceCurrent(r[1] + ".");
                    }
                });
        }
        screen.subheading("Sleep timer");
        int left = sleepMinutesLeft();
        screen.line(left > 0
            ? "Sleep timer on, about " + left
                + " minutes left."
            : "Sleep timer off.");
        int[] sleeps = {0, 15, 30, 45, 60};
        for (final int minutes : sleeps) {
            screen.button(minutes == 0 ? "Sleep timer off"
                    : "Sleep timer " + minutes + " minutes",
                android.R.drawable.ic_menu_recent_history,
                new Ui.Action() {
                    public void run() {
                        setSleepTimer(act, minutes);
                        act.replaceCurrent(settingsScreen(act));
                        act.announceCurrent(minutes == 0
                            ? "Sleep timer off."
                            : "Sleep timer " + minutes
                                + " minutes. Player will stop "
                                + "then.");
                    }
                });
        }
        screen.subheading("Default jump time");
        int[] jumps = {5, 10, 15, 30, 60};
        for (final int seconds : jumps) {
            screen.button("Jump " + jumpWords(seconds)
                    + (jumpSeconds(act) == seconds
                        ? ", selected" : ""),
                android.R.drawable.ic_media_ff,
                new Ui.Action() {
                    public void run() {
                        ApiClient.prefs(act).edit()
                            .putInt(PREF_JUMP, seconds).apply();
                        act.replaceCurrent(settingsScreen(act));
                        act.announceCurrent("Default jump time "
                            + jumpWords(seconds) + ".");
                    }
                });
        }
        screen.subheading("Controls auto-hide time");
        int[] hides = {10, 20, 30, 45, 60};
        for (final int seconds : hides) {
            screen.button("Hide controls after " + seconds
                    + " seconds"
                    + (hideSeconds(act) == seconds
                        ? ", selected" : ""),
                android.R.drawable.ic_menu_view,
                new Ui.Action() {
                    public void run() {
                        ApiClient.prefs(act).edit()
                            .putInt(PREF_HIDE_SECONDS, seconds)
                            .apply();
                        act.replaceCurrent(settingsScreen(act));
                        act.announceCurrent(
                            "Controls will hide after "
                            + seconds + " seconds.");
                    }
                });
        }
        NativeTools.backButton(screen);
        return screen;
    }

    private static void addToggle(final MainActivity act,
            final Ui.Screen screen, final String label,
            final String key, final boolean def) {
        boolean on = prefBool(act, key, def);
        screen.button(label + ", " + (on ? "On" : "Off")
                + ". Tap to turn " + (on ? "off" : "on"),
            android.R.drawable.ic_menu_preferences,
            new Ui.Action() {
                public void run() {
                    boolean now = !prefBool(act, key, def);
                    ApiClient.prefs(act).edit()
                        .putBoolean(key, now).apply();
                    act.replaceCurrent(settingsScreen(act));
                    act.announceCurrent(label + " "
                        + (now ? "On." : "Off."));
                }
            });
    }

    /** Two-finger swipe up = Next, down = Previous, in
     *  folder/playlist context (owner 2026-12-22). TalkBack
     *  may intercept two-finger gestures for scrolling, so
     *  the Previous/Next buttons remain the guaranteed way. */
    private static boolean handleTwoFinger(State st,
            MotionEvent event) {
        if (!hasQueue(st)) return false;
        if (event.getPointerCount() < 2) {
            st.twoFingerStartY = -1f;
            st.twoFingerDone = false;
            return false;
        }
        float y = (event.getY(0) + event.getY(1)) / 2f;
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_POINTER_DOWN
                || st.twoFingerStartY < 0) {
            st.twoFingerStartY = y;
            st.twoFingerDone = false;
            return true;
        }
        if (action == MotionEvent.ACTION_MOVE
                && !st.twoFingerDone) {
            float dy = y - st.twoFingerStartY;
            float threshold = Ui.dp(st.act, 70);
            if (dy < -threshold) {
                st.twoFingerDone = true;
                if (st.video) controlInteraction(st);
                switchQueue(st, 1);
                return true;
            }
            if (dy > threshold) {
                st.twoFingerDone = true;
                if (st.video) controlInteraction(st);
                switchQueue(st, -1);
                return true;
            }
        }
        return true;
    }

    public static boolean isImageName(String name) {
        String ext = ArchiveTools.extensionOf(name);
        return ext.equals("jpg") || ext.equals("jpeg")
            || ext.equals("png") || ext.equals("gif")
            || ext.equals("webp") || ext.equals("bmp")
            || ext.equals("heic") || ext.equals("heif");
    }

    /** Picture slideshow screen: Previous/Next through the
     *  queue, auto-advance every 5 seconds while playing. */
    private static Ui.Screen buildImageScreen(
            final MainActivity act, final State st) {
        try {
            act.setRequestedOrientation(android.content.pm
                .ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        } catch (Exception ignored) {}
        final Ui.Screen screen = new Ui.Screen(act, "BCW Player");
        st.screen = screen;
        st.act = act;
        screen.button("Stop and close player",
            android.R.drawable.ic_media_pause, new Ui.Action() {
                public void run() {
                    st.slideshowPlaying = false;
                    stopPlayback();
                    act.navBack();
                }
            });
        screen.line(st.name);
        if (hasQueue(st)) screen.line(queueWords(st));
        android.widget.ImageView image =
            new android.widget.ImageView(act);
        image.setContentDescription("Picture, " + st.name);
        image.setAdjustViewBounds(true);
        image.setMaxHeight(Ui.dp(act, 420));
        screen.add(image, 8);
        loadPicture(act, st, image);
        screen.placeStatus();
        LinearLayout bar = new LinearLayout(act);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setBackgroundColor(Ui.bgColor(act));
        if (hasQueue(st)) {
            LinearLayout row = Ui.barRow(act);
            row.addView(makePrevButton(act, st, false),
                Ui.barParams(act, 1f));
            row.addView(makeNextButton(act, st, false),
                Ui.barParams(act, 1f));
            bar.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        LinearLayout row2 = Ui.barRow(act);
        final Button playBtn = Ui.barButton(act,
            st.slideshowPlaying ? "Pause slideshow"
                : "Play slideshow", new Ui.Action() {
                public void run() {
                    st.slideshowPlaying = !st.slideshowPlaying;
                    Ui.relabel(playBtnRef(st), st.slideshowPlaying
                        ? "Pause slideshow" : "Play slideshow");
                    if (st.slideshowPlaying) {
                        scheduleSlideshow(st);
                    }
                    act.announceCurrent(st.slideshowPlaying
                        ? "Slideshow playing. Next picture in "
                            + "5 seconds."
                        : "Slideshow paused on " + st.name + ".");
                }
            });
        st.playBtn = playBtn;
        playBtn.setText(st.slideshowPlaying ? "Pause" : "Play");
        row2.addView(playBtn, Ui.barParams(act, 1f));
        Button addBtn = Ui.barButton(act,
            "Add to playlist, " + st.name, new Ui.Action() {
                public void run() {
                    java.util.List<Playlists.Entry> one =
                        new java.util.ArrayList<Playlists.Entry>();
                    one.add(new Playlists.Entry(st.uri, st.name));
                    Playlists.openAdd(act, one, st.name);
                }
            });
        addBtn.setText("Add to playlist");
        row2.addView(addBtn, Ui.barParams(act, 1.4f));
        bar.addView(row2, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT));
        screen.bottomBar = bar;
        screen.root.setOnTouchListener(new View.OnTouchListener() {
            public boolean onTouch(View v, MotionEvent event) {
                return handleTwoFinger(st, event);
            }
        });
        NativeTools.backButton(screen);
        screen.onHide = new Runnable() {
            public void run() {
                if (!switchingQueue) {
                    st.slideshowPlaying = false;
                    sessionBrightness = -1f;
                }
            }
        };
        if (hasQueue(st) && st.slideshowPlaying) {
            scheduleSlideshow(st);
        }
        return screen;
    }

    private static Button playBtnRef(State st) { return st.playBtn; }

    private static void scheduleSlideshow(final State st) {
        handler.postDelayed(new Runnable() {
            public void run() {
                if (state != st || !st.image
                        || !st.slideshowPlaying) return;
                if (hasQueue(st)
                        && st.queueIndex + 1 < st.queue.size()) {
                    switchQueue(st, 1);
                } else {
                    st.slideshowPlaying = false;
                    announceOnScreen(st,
                        "Slideshow finished on " + st.name + ".");
                }
            }
        }, 5000);
    }

    private static void loadPicture(final MainActivity act,
            final State st,
            final android.widget.ImageView image) {
        new Thread(new Runnable() {
            public void run() {
                android.graphics.Bitmap bitmap = null;
                try {
                    android.graphics.BitmapFactory.Options bounds =
                        new android.graphics.BitmapFactory.Options();
                    bounds.inJustDecodeBounds = true;
                    java.io.InputStream in = act
                        .getContentResolver()
                        .openInputStream(st.uri);
                    if (in != null) {
                        android.graphics.BitmapFactory
                            .decodeStream(in, null, bounds);
                        in.close();
                    }
                    int sample = 1;
                    while (bounds.outWidth / (sample * 2) > 1080
                            || bounds.outHeight / (sample * 2)
                                > 1080) {
                        sample *= 2;
                    }
                    android.graphics.BitmapFactory.Options opts =
                        new android.graphics.BitmapFactory.Options();
                    opts.inSampleSize = sample;
                    in = act.getContentResolver()
                        .openInputStream(st.uri);
                    if (in != null) {
                        bitmap = android.graphics.BitmapFactory
                            .decodeStream(in, null, opts);
                        in.close();
                    }
                } catch (Exception ignored) {}
                final android.graphics.Bitmap shown = bitmap;
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (shown != null) {
                            image.setImageBitmap(shown);
                        } else if (st.screen != null
                                && act.isCurrent(st.screen)) {
                            st.screen.err("This picture could "
                                + "not be shown. " + st.name
                                + " may be damaged or in a format "
                                + "BCW Player cannot show.");
                        }
                    }
                });
            }
        }, "bcw-picture").start();
    }

    private static void switchQueueTo(State st, int target) {
        if (!hasQueue(st)) return;
        switchQueue(st, target - st.queueIndex);
    }

    private static void switchQueue(State st, int direction) {
        if (!hasQueue(st)) return;
        int target = st.queueIndex + direction;
        if (target < 0) {
            announceOnScreen(st, "This is the first file, "
                + st.name + ".");
            return;
        }
        if (target >= st.queue.size()) {
            announceOnScreen(st, "This is the last file, "
                + st.name + ".");
            return;
        }
        // Brightness and slideshow state carry across
        // Previous/Next within this player session.
        sessionBrightness = st.brightness;
        boolean slideshow = st.slideshowPlaying;
        Playlists.Entry entry = st.queue.get(target);
        java.util.List<Playlists.Entry> queue = st.queue;
        String label = st.queueLabel;
        MainActivity act = st.act;
        boolean showing = st.screen != null
            && act.isCurrent(st.screen);
        switchingQueue = true;
        Ui.Screen next = screen(act, entry.uri, entry.name,
            queue, target, label);
        if (state != null) {
            state.slideshowPlaying = slideshow;
            if (state.image && slideshow) {
                scheduleSlideshow(state);
            }
        }
        if (showing) act.replaceCurrent(next);
        switchingQueue = false;
        act.announceCurrent((direction < 0 ? "Previous, "
                : "Next, ") + entry.name + ", file "
            + (target + 1) + " of " + queue.size() + ".");
    }

    // ================= playback engine =================

    /** BCW Player own engine: AndroidX Media3 ExoPlayer
     *  (Apache-2.0) extractors detect the container by
     *  content, not only extension, and play many more types
     *  than the phone MediaPlayer (MKV, WebM, OGG/Opus, FLAC,
     *  TS, FLV and more). Codecs still use the phone decoders:
     *  the FFmpeg decoder extension is not published as a
     *  library and would need an LGPL FFmpeg build, so a rare
     *  codec the phone cannot decode fails with a clear
     *  message instead of pretending. */
    private static boolean vlcFirstType(String name) {
        String ext = ArchiveTools.extensionOf(name);
        return ext.equals("avi") || ext.equals("wmv")
            || ext.equals("asf") || ext.equals("rm")
            || ext.equals("rmvb") || ext.equals("divx")
            || ext.equals("vob") || ext.equals("ogv")
            || ext.equals("wma") || ext.equals("ape")
            || ext.equals("mpc") || ext.equals("tta")
            || ext.equals("aif") || ext.equals("aiff")
            || ext.equals("ra") || ext.equals("m2v")
            || ext.equals("f4v") || ext.equals("swf");
    }

    private static void prepare(final State st) {
        if (st.image) {
            st.prepared = true;
            return;
        }
        if (vlcFirstType(st.name)) {
            prepareVlc(st);
            return;
        }
        final MainActivity act = st.act;
        try {
            androidx.media3.exoplayer.ExoPlayer exo =
                new androidx.media3.exoplayer.ExoPlayer.Builder(act)
                    .setAudioAttributes(
                        new androidx.media3.common.AudioAttributes
                            .Builder()
                            .setUsage(androidx.media3.common.C
                                .USAGE_MEDIA)
                            .setContentType(st.video
                                ? androidx.media3.common.C
                                    .AUDIO_CONTENT_TYPE_MOVIE
                                : androidx.media3.common.C
                                    .AUDIO_CONTENT_TYPE_MUSIC)
                            .build(), false)
                    .setWakeMode(androidx.media3.common.C
                        .WAKE_MODE_LOCAL)
                    .build();
            st.exo = exo;
            exo.addListener(new androidx.media3.common.Player
                    .Listener() {
                public void onPlaybackStateChanged(int state) {
                    if (state == androidx.media3.common.Player
                            .STATE_READY && !st.prepared) {
                        st.prepared = true;
                        long dur = exo.getDuration();
                        st.durationMs = dur < 0 ? 0
                            : (int) Math.min(dur,
                                Integer.MAX_VALUE);
                        applySpeed(st);
                        long resume = resumeMemory(act)
                            ? ApiClient.prefs(act)
                                .getLong(st.resumeKey, 0) : 0;
                        boolean canResume = resume > 5000
                            && st.durationMs > 0
                            && resume < st.durationMs - 10000;
                        attachSurface(st);
                        refreshUi(st);
                        if (canResume && askResume(act)
                                && st.screen != null
                                && act.isCurrent(st.screen)) {
                            final long at = resume;
                            act.navShow(new Ui.Factory() {
                                public Ui.Screen create() {
                                    Ui.Screen ask =
                                        new Ui.Screen(act,
                                            "Resume?");
                                    ask.line(st.name
                                        + " was played before. "
                                        + "Resume from "
                                        + fmtClock(at)
                                        + ", or start from the "
                                        + "beginning?");
                                    ask.placeStatus();
                                    ask.button("Resume from "
                                            + fmtClock(at),
                                        android.R.drawable
                                            .ic_media_play,
                                        new Ui.Action() {
                                            public void run() {
                                                exo.seekTo(at);
                                                act.navBack();
                                                startPlaying(st);
                                                act.announceCurrent(
                                                    "Resumed from "
                                                    + fmtClock(at)
                                                    + ".");
                                            }
                                        });
                                    ask.button("Start from "
                                            + "beginning",
                                        android.R.drawable
                                            .ic_media_rew,
                                        new Ui.Action() {
                                            public void run() {
                                                act.navBack();
                                                startPlaying(st);
                                            }
                                        });
                                    return ask;
                                }
                            });
                            return;
                        }
                        boolean resumed = false;
                        if (canResume) {
                            exo.seekTo(resume);
                            resumed = true;
                        }
                        startPlaying(st);
                        if (resumed && st.screen != null
                                && act.isCurrent(st.screen)) {
                            st.screen.announce("Resumed from "
                                + fmtClock(resume) + ".");
                        }
                    } else if (state == androidx.media3.common
                            .Player.STATE_ENDED) {
                        onPlaybackEnded(st);
                    }
                }
                public void onPlayerError(
                        androidx.media3.common.PlaybackException e) {
                    // First engine could not decode it: hand
                    // the file to the second (VLC) engine
                    // before giving up (owner 2026-12-22).
                    if (!st.vlcTried && state == st) {
                        if (st.screen != null) {
                            st.screen.statusQuiet("Trying the "
                                + "stronger BCW engine, please "
                                + "wait");
                        }
                        try { exo.stop(); } catch (Exception x) {}
                        try { exo.release(); } catch (Exception x) {}
                        if (st.exo == exo) st.exo = null;
                        st.prepared = false;
                        prepareVlc(st);
                        return;
                    }
                    fail(st, "This file format cannot be "
                        + "played by BCW Player. " + st.name
                        + " may be damaged or in a format no "
                        + "player can play.");
                }
                public void onCues(
                        androidx.media3.common.text.CueGroup cues) {
                    if (st.cueLine == null) return;
                    StringBuilder sb = new StringBuilder();
                    for (androidx.media3.common.text.Cue cue
                            : cues.cues) {
                        if (cue.text != null) {
                            if (sb.length() > 0) sb.append("\n");
                            sb.append(cue.text);
                        }
                    }
                    st.cueLine.setText(sb.toString());
                    st.cueLine.setVisibility(sb.length() > 0
                        ? View.VISIBLE : View.GONE);
                }
            });
            exo.setMediaItem(androidx.media3.common.MediaItem
                .fromUri(st.uri));
            setupSession(st);
            registerReceiver(st);
            if (st.screen != null) {
                st.screen.statusQuiet("Opening " + st.name
                    + ", please wait");
            }
            attachSurface(st);
            exo.prepare();
            handler.removeCallbacks(ticker);
            handler.postDelayed(ticker, 500);
        } catch (Exception e) {
            fail(st, "This file could not be opened for playing. "
                + st.name + " may be damaged, moved, or in a "
                + "format BCW Player cannot play.");
        }
    }

    /** Second engine (libVLC): own software decoding, so
     *  AVI/WMV/RM/WMA/AC3/DTS and other types the phone
     *  cannot decode still play (owner 2026-12-22). */
    private static void prepareVlc(final State st) {
        st.vlcTried = true;
        final MainActivity act = st.act;
        try {
            st.vlc = new VlcEngine(act, st.uri,
                new VlcEngine.Listener() {
                    public void onReady(long durationMs) {
                        if (state != st || st.prepared) return;
                        st.prepared = true;
                        st.durationMs = (int) Math.min(
                            durationMs, Integer.MAX_VALUE);
                        applySpeed(st);
                        attachSurface(st);
                        refreshUi(st);
                        long resume = resumeMemory(act)
                            ? ApiClient.prefs(act)
                                .getLong(st.resumeKey, 0) : 0;
                        boolean canResume = resume > 5000
                            && st.durationMs > 0
                            && resume < st.durationMs - 10000;
                        if (canResume && askResume(act)
                                && st.screen != null
                                && act.isCurrent(st.screen)) {
                            final long at = resume;
                            act.navShow(new Ui.Factory() {
                                public Ui.Screen create() {
                                    Ui.Screen ask =
                                        new Ui.Screen(act,
                                            "Resume?");
                                    ask.line(st.name
                                        + " was played before. "
                                        + "Resume from "
                                        + fmtClock(at)
                                        + ", or start from the "
                                        + "beginning?");
                                    ask.placeStatus();
                                    ask.button("Resume from "
                                            + fmtClock(at),
                                        android.R.drawable
                                            .ic_media_play,
                                        new Ui.Action() {
                                            public void run() {
                                                seekTo(st,
                                                    (int) at,
                                                    false);
                                                act.navBack();
                                                startPlaying(st);
                                                act.announceCurrent(
                                                    "Resumed from "
                                                    + fmtClock(at)
                                                    + ".");
                                            }
                                        });
                                    ask.button("Start from "
                                            + "beginning",
                                        android.R.drawable
                                            .ic_media_rew,
                                        new Ui.Action() {
                                            public void run() {
                                                act.navBack();
                                                startPlaying(st);
                                            }
                                        });
                                    return ask;
                                }
                            });
                            return;
                        }
                        if (canResume) {
                            seekTo(st, (int) resume, false);
                        }
                        startPlaying(st);
                        if (canResume && st.screen != null
                                && act.isCurrent(st.screen)) {
                            st.screen.announce("Resumed from "
                                + fmtClock(resume) + ".");
                        }
                    }
                    public void onEnded() {
                        if (state == st) onPlaybackEnded(st);
                    }
                    public void onError() {
                        if (state == st) {
                            fail(st, "This file format cannot "
                                + "be played by BCW Player. "
                                + st.name + " may be damaged "
                                + "or in a format no player "
                                + "can play.");
                        }
                    }
                });
            setupSession(st);
            registerReceiver(st);
            if (st.screen != null) {
                st.screen.statusQuiet("Opening " + st.name
                    + ", please wait");
            }
            attachSurface(st);
            st.vlc.play();
            handler.removeCallbacks(ticker);
            handler.postDelayed(ticker, 500);
        } catch (Exception e) {
            fail(st, "This file could not be opened for "
                + "playing. " + st.name + " may be damaged, "
                + "moved, or in a format BCW Player cannot "
                + "play.");
        }
    }

    private static void onPlaybackEnded(final State st) {
        MainActivity act = st.act;
        st.playing = false;
        st.completed = true;
        ApiClient.prefs(act).edit().remove(st.resumeKey).apply();
        if (repeatMode(act).equals("one")) {
            st.completed = false;
            seekTo(st, 0, false);
            startPlaying(st);
            return;
        }
        if (autoPlayNext(act) && hasQueue(st)) {
            if (shuffleOn(act) && st.queue.size() > 1) {
                int target = st.queueIndex;
                while (target == st.queueIndex) {
                    target = (int) (Math.random()
                        * st.queue.size());
                }
                switchQueueTo(st, target);
                return;
            }
            if (st.queueIndex + 1 < st.queue.size()) {
                switchQueue(st, 1);
                return;
            }
            if (repeatMode(act).equals("all")) {
                switchQueueTo(st, 0);
                return;
            }
        }
        updateTransportLabels(st);
        refreshUi(st);
        updateSession(st);
        stopBackground(st);
        if (st.screen != null && act.isCurrent(st.screen)) {
            st.screen.announce("Finished playing "
                + st.name + ".");
        }
    }

    private static void fail(State st, String message) {
        st.failed = true;
        st.playing = false;
        updateTransportLabels(st);
        stopBackground(st);
        if (st.screen != null && st.act.isCurrent(st.screen)) {
            st.screen.err(message);
            if (st.video) st.act.announceCurrent(message);
        } else {
            st.act.announceCurrent(message);
        }
    }

    private static void togglePlay(State st) {
        if (st.failed || (st.exo == null && st.vlc == null)) {
            if (st.screen != null) {
                st.screen.err("This file cannot be played. "
                    + "Go Back and choose another file.");
            }
            return;
        }
        if (!st.prepared) {
            if (st.screen != null) {
                st.screen.info("Opening, please wait");
            }
            return;
        }
        if (st.playing) {
            pausePlaying(st);
            announceOnScreen(st, "Paused at "
                + fmtClock(positionMs(st)) + ".");
        } else {
            if (st.completed) {
                st.completed = false;
                seekTo(st, 0, false);
            }
            startPlaying(st);
            // Owner order 2026-12-25: Pause/Stop then Play
            // must not speak the file name over the focused
            // Play/Pause button. The button label itself
            // flips to Pause; this short confirmation is
            // all that is announced, focus never moves.
            announceOnScreen(st, "Playing.");
        }
    }

    private static void startPlaying(State st) {
        if ((st.exo == null && st.vlc == null)
                || !st.prepared) return;
        requestAudioFocus(st);
        try {
            if (st.vlc != null) st.vlc.play();
            else st.exo.play();
            st.playing = true;
            st.completed = false;
        } catch (Exception e) {
            fail(st, "Playing could not start for " + st.name + ".");
            return;
        }
        if (st.video) {
            try {
                st.act.getWindow().addFlags(android.view
                    .WindowManager.LayoutParams
                    .FLAG_KEEP_SCREEN_ON);
            } catch (Exception ignored) {}
        }
        armTicker();
        updateTransportLabels(st);
        refreshUi(st);
        updateSession(st);
        // Notification only for background playback (owner
        // 2026-12-23): with the setting off, no shade
        // notification while playing in the player, and none
        // left behind after Back/stop.
        if (backgroundOn(st.act)) {
            startBackground(st);
        } else {
            stopBackground(st);
        }
    }

    private static void pausePlaying(State st) {
        if (st.exo == null && st.vlc == null) return;
        handler.removeCallbacks(ticker);
        try {
            if (st.playing && st.vlc != null) st.vlc.pause();
            else if (st.playing) st.exo.pause();
        } catch (Exception ignored) {}
        st.playing = false;
        try {
            st.act.getWindow().clearFlags(android.view
                .WindowManager.LayoutParams
                .FLAG_KEEP_SCREEN_ON);
        } catch (Exception ignored) {}
        saveResume(st, true);
        updateTransportLabels(st);
        refreshUi(st);
        updateSession(st);
        if (backgroundOn(st.act)) {
            updateNotification(st);
        } else {
            stopBackground(st);
        }
    }

    private static void jump(State st, int direction) {
        if (!st.prepared
                || (st.exo == null && st.vlc == null)) {
            announceOnScreen(st, "Opening, please wait");
            return;
        }
        int jumpMs = jumpSeconds(st.act) * 1000;
        int target = positionMs(st) + direction * jumpMs;
        if (st.durationMs > 0) {
            target = Math.max(0, Math.min(st.durationMs, target));
        } else {
            target = Math.max(0, target);
        }
        seekTo(st, target, false);
        announceOnScreen(st, (direction < 0 ? "Rewound to "
            : "Forward to ") + fmtClock(target) + ".");
    }

    private static void seekTo(State st, int targetMs,
            boolean announce) {
        if ((st.exo == null && st.vlc == null)
                || !st.prepared) return;
        if (st.durationMs > 0) {
            targetMs = Math.max(0,
                Math.min(st.durationMs, targetMs));
        } else {
            targetMs = Math.max(0, targetMs);
        }
        try {
            if (st.vlc != null) st.vlc.seekTo(targetMs);
            else st.exo.seekTo(targetMs);
            if (targetMs < st.durationMs) st.completed = false;
        } catch (Exception ignored) {}
        refreshUi(st);
        updateSession(st);
        saveResume(st, true);
        if (announce) {
            announceOnScreen(st, "Position "
                + fmtClock(targetMs) + ".");
        }
    }

    private static int positionMs(State st) {
        if ((st.exo == null && st.vlc == null)
                || !st.prepared) return 0;
        try {
            if (st.vlc != null) {
                return (int) Math.min(st.vlc.positionMs(),
                    Integer.MAX_VALUE);
            }
            return (int) Math.max(0, st.exo.getCurrentPosition());
        } catch (Exception e) {
            return 0;
        }
    }

    private static void applySpeed(State st) {
        if ((st.exo == null && st.vlc == null)
                || !st.prepared) return;
        try {
            if (st.vlc != null) st.vlc.setRate(st.speed);
            else st.exo.setPlaybackSpeed(st.speed);
        } catch (Exception ignored) {}
    }

    private static void release(State st) {
        handler.removeCallbacks(ticker);
        handler.removeCallbacks(hideControlsRunnable);
        if (st.video) {
            clearSystemUi(st.act);
            st.brightness = -1f;
            applyBrightness(st);
            try {
                st.act.getWindow().clearFlags(android.view
                    .WindowManager.LayoutParams
                    .FLAG_KEEP_SCREEN_ON);
            } catch (Exception ignored) {}
        }
        stopBackground(st);
        abandonAudioFocus(st);
        if (st.session != null) {
            try {
                st.session.setActive(false);
                st.session.release();
            } catch (Exception ignored) {}
            st.session = null;
        }
        unregisterReceiver(st);
        if (st.exo != null) {
            try { st.exo.stop(); } catch (Exception ignored) {}
            try { st.exo.release(); } catch (Exception ignored) {}
            st.exo = null;
        }
        if (st.vlc != null) {
            try { st.vlc.release(); } catch (Exception ignored) {}
            st.vlc = null;
        }
        st.playing = false;
        st.prepared = false;
    }

    private static void attachSurface(State st) {
        if (!st.video || st.surfaceView == null) return;
        if (st.vlc != null) {
            st.vlc.attach(st.surfaceView);
            return;
        }
        if (st.exo == null) return;
        try {
            if (st.surfaceView.getHolder().getSurface() != null
                    && st.surfaceView.getHolder().getSurface()
                        .isValid()) {
                st.exo.setVideoSurfaceHolder(
                    st.surfaceView.getHolder());
            }
        } catch (Exception ignored) {}
    }

    private static void detachSurface(State st) {
        if (!st.video) return;
        if (st.vlc != null) { st.vlc.detach(); return; }
        if (st.exo == null) return;
        try { st.exo.clearVideoSurface(); }
        catch (Exception ignored) {}
    }

    // ================= audio focus (ducking) =================

    private static void requestAudioFocus(final State st) {
        // One focus request per playback (owner fault
        // 2026-12-24): creating a NEW request on every Play
        // made Android send AUDIOFOCUS_LOSS to the previous
        // request, whose listener then paused the playback
        // that had just resumed -- so Pause then Play never
        // played again, audio and video alike.
        if (st.focusHeld) return;
        try {
            AudioManager am = (AudioManager) st.act.getSystemService(
                Context.AUDIO_SERVICE);
            if (am == null) return;
            if (st.focusListener == null) {
            st.focusListener =
                new AudioManager.OnAudioFocusChangeListener() {
                    public void onAudioFocusChange(int change) {
                        if (state != st) return;
                        if (change == AudioManager
                                .AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) {
                            try {
                                if (st.vlc != null) {
                                    st.vlc.setVolumePercent(20);
                                } else if (st.exo != null) {
                                    st.exo.setVolume(0.2f);
                                }
                            } catch (Exception ignored) {}
                        } else if (change
                                == AudioManager.AUDIOFOCUS_GAIN) {
                            st.focusHeld = true;
                            try {
                                if (st.vlc != null) {
                                    st.vlc.setVolumePercent(
                                        st.volumeBoost);
                                } else if (st.exo != null) {
                                    st.exo.setVolume(1.0f);
                                }
                            } catch (Exception ignored) {}
                            if (st.resumeWhenFocusReturns
                                    && !st.playing
                                    && !st.completed) {
                                st.resumeWhenFocusReturns = false;
                                startPlaying(st);
                            }
                        } else if (change
                                == AudioManager
                                    .AUDIOFOCUS_LOSS_TRANSIENT) {
                            st.resumeWhenFocusReturns = st.playing;
                            pausePlaying(st);
                        } else if (change
                                == AudioManager.AUDIOFOCUS_LOSS) {
                            st.focusHeld = false;
                            st.resumeWhenFocusReturns = false;
                            pausePlaying(st);
                        }
                    }
                };
            }
            AudioManager.OnAudioFocusChangeListener listener =
                st.focusListener;
            if (Build.VERSION.SDK_INT >= 26) {
                AudioAttributes attrs = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(st.video
                        ? AudioAttributes.CONTENT_TYPE_MOVIE
                        : AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build();
                if (st.focusRequest == null) {
                    st.focusRequest = new AudioFocusRequest.Builder(
                            AudioManager.AUDIOFOCUS_GAIN)
                        .setAudioAttributes(attrs)
                        .setWillPauseWhenDucked(false)
                        .setOnAudioFocusChangeListener(listener)
                        .build();
                }
                st.focusHeld = am.requestAudioFocus(
                        st.focusRequest)
                    == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
            } else {
                st.focusHeld = am.requestAudioFocus(listener,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN)
                    == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
            }
        } catch (Exception ignored) {}
    }

    private static void abandonAudioFocus(State st) {
        try {
            AudioManager am = (AudioManager) st.act.getSystemService(
                Context.AUDIO_SERVICE);
            if (am == null) return;
            if (Build.VERSION.SDK_INT >= 26
                    && st.focusRequest != null) {
                am.abandonAudioFocusRequest(st.focusRequest);
            } else if (st.focusListener != null) {
                am.abandonAudioFocus(st.focusListener);
            }
            st.focusHeld = false;
        } catch (Exception ignored) {}
    }

    // ================= jump select / go to time / speed =================

    static int jumpSeconds(Context ctx) {
        int saved = ApiClient.prefs(ctx).getInt(PREF_JUMP, 10);
        return saved <= 0 ? 10 : saved;
    }

    private static void openJumpSelect(final MainActivity act,
            final State st, final boolean fromRewind) {
        if (!st.prepared) {
            announceOnScreen(st, "Opening, please wait");
            return;
        }
        final int durationSec = st.durationMs / 1000;
        showOptions(act, st, new Ui.Factory() {
            public Ui.Screen create() {
                Ui.Screen screen =
                    new Ui.Screen(act, "Select jump time");
                screen.line("Current jump time "
                    + jumpWords(jumpSeconds(act))
                    + ". It applies to both Rewind and Forward.");
                if (durationSec > 0) {
                    screen.line("File length "
                        + fmtClock(st.durationMs) + ".");
                }
                // Seconds: 5..55 step 5, only up to the length.
                boolean any = false;
                for (int s = 5; s <= 55; s += 5) {
                    if (durationSec > 0 && s > durationSec) break;
                    if (!any) {
                        screen.subheading("Select seconds");
                        any = true;
                    }
                    addJumpOption(screen, act, st, s, fromRewind);
                }
                // Minutes: 1, then 5..55.
                any = false;
                int[] minutes = {1, 5, 10, 15, 20, 25, 30, 35, 40,
                    45, 50, 55};
                for (int m : minutes) {
                    int seconds = m * 60;
                    if (durationSec > 0 && seconds > durationSec) {
                        break;
                    }
                    if (!any) {
                        screen.subheading("Select minutes");
                        any = true;
                    }
                    addJumpOption(screen, act, st, seconds,
                        fromRewind);
                }
                // Hours: 1..9.
                any = false;
                for (int h = 1; h <= 9; h++) {
                    int seconds = h * 3600;
                    if (durationSec > 0 && seconds > durationSec) {
                        break;
                    }
                    if (!any) {
                        screen.subheading("Select hours");
                        any = true;
                    }
                    addJumpOption(screen, act, st, seconds,
                        fromRewind);
                }
                NativeTools.backButton(screen);
                return screen;
            }
        });
    }

    private static void addJumpOption(Ui.Screen screen,
            final MainActivity act, final State st,
            final int seconds, final boolean fromRewind) {
        boolean selected = jumpSeconds(act) == seconds;
        screen.button(jumpWords(seconds)
                + (selected ? ", selected" : ""),
            new Ui.Action() {
                public void run() {
                    ApiClient.prefs(act).edit()
                        .putInt(PREF_JUMP, seconds).apply();
                    act.navBack();
                    updateTransportLabels(st);
                    if (st.seekBar != null) {
                        st.seekBar.setKeyProgressIncrement(seconds);
                    }
                    Button target = fromRewind
                        ? st.rewindBtn : st.forwardBtn;
                    if (target != null) {
                        Ui.focusForAccessibility(target, 450);
                    }
                    act.announceCurrent("Jump time "
                        + jumpWords(seconds)
                        + " for Rewind and Forward.");
                }
            });
    }

    private static void openGoToTime(final MainActivity act,
            final State st) {
        if (!st.prepared) {
            announceOnScreen(st, "Opening, please wait");
            return;
        }
        showOptions(act, st, new Ui.Factory() {
            public Ui.Screen create() {
                Ui.Screen screen = new Ui.Screen(act, "Go to time");
                int durationMs = st.durationMs;
                int position = positionMs(st);
                screen.line("File length "
                    + (durationMs > 0 ? fmtClock(durationMs)
                        : "not known yet")
                    + ". Current position " + fmtClock(position)
                    + ".");
                screen.hint("Write plain numbers. Empty boxes "
                    + "count as zero.");
                final EditText hours = durationMs >= 3600000
                    ? numberField(screen, "Hours",
                        position / 3600000) : null;
                final EditText minutes = durationMs >= 60000
                    ? numberField(screen, "Minutes",
                        (position / 60000) % 60) : null;
                final EditText seconds = numberField(screen,
                    "Seconds", (position / 1000) % 60);
                final EditText millis = numberField(screen,
                    "Milliseconds", position % 1000);
                screen.placeStatus();
                screen.button("Go to this time", new Ui.Action() {
                    public void run() {
                        long total = fieldValue(hours) * 3600000L
                            + fieldValue(minutes) * 60000L
                            + fieldValue(seconds) * 1000L
                            + fieldValue(millis);
                        if (total < 0) {
                            screen.err("Write a time with plain "
                                + "numbers, for example Minutes 10, "
                                + "Seconds 25.");
                            return;
                        }
                        if (st.durationMs > 0
                                && total > st.durationMs) {
                            screen.err("That time, "
                                + fmtClock(total)
                                + ", is longer than this file. "
                                + "File length is "
                                + fmtClock(st.durationMs)
                                + ". Please write a smaller time.");
                            return;
                        }
                        boolean wasPlaying = st.playing;
                        seekTo(st, (int) total, false);
                        // Playing or paused stays exactly as it was.
                        if (wasPlaying && !st.playing) {
                            startPlaying(st);
                        }
                        act.navBack();
                        if (st.goToBtn != null) {
                            Ui.focusForAccessibility(st.goToBtn, 450);
                        }
                        act.announceCurrent("Jumped to "
                            + fmtClock(total) + ".");
                    }
                });
                NativeTools.backButton(screen);
                return screen;
            }
        });
    }

    private static EditText numberField(Ui.Screen screen,
            String label, int value) {
        EditText field = screen.field(label, Ui.INPUT_NUMBER);
        field.setText(String.valueOf(value));
        field.setSelection(field.getText().length());
        return field;
    }

    /** Plain number, empty = 0, invalid = -1. */
    private static long fieldValue(EditText field) {
        if (field == null) return 0;
        String raw = NativeTools.textOf(field).trim()
            .replace(",", "").replace(" ", "");
        if (raw.isEmpty()) return 0;
        try {
            long value = Long.parseLong(raw);
            return value < 0 ? -1 : value;
        } catch (Exception e) {
            return -1;
        }
    }

    private static float savedSpeed(Context ctx) {
        float saved = ApiClient.prefs(ctx).getFloat(PREF_SPEED, 1.0f);
        for (float speed : SPEEDS) {
            if (Math.abs(speed - saved) < 0.01f) return speed;
        }
        return 1.0f;
    }

    /** Speed button (owner correction 2026-12-22): NOT a
     *  slider. "Playback speed 1x normal" opens the list;
     *  focus lands on the selected option, slower before it,
     *  faster after it. Applies only while this file plays. */
    private static Button makeSpeedButton(final MainActivity act,
            final State st, final boolean video) {
        Button btn = Ui.barButton(act,
            "Playback speed " + speedWords(st.speed),
            new Ui.Action() {
                public void run() {
                    if (video) controlInteraction(st);
                    openSpeedSelect(act, st);
                }
            });
        btn.setText("Speed " + speedWords(st.speed));
        return btn;
    }

    private static void resetSpeed(State st) {
        st.speed = 1.0f;
        applySpeed(st);
        updateTransportLabels(st);
    }

    /** Per-video brightness: window only, phone brightness
     *  setting untouched, restored on leaving. */
    private static void applyBrightness(State st) {
        try {
            android.view.WindowManager.LayoutParams lp =
                st.act.getWindow().getAttributes();
            lp.screenBrightness = st.brightness;
            st.act.getWindow().setAttributes(lp);
        } catch (Exception ignored) {}
    }

    private static void openSpeedSelect(final MainActivity act,
            final State st) {
        showOptions(act, st, new Ui.Factory() {
            public Ui.Screen create() {
                Ui.Screen screen =
                    new Ui.Screen(act, "Playback speed");
                screen.line("Current speed "
                    + speedWords(st.speed)
                    + ". Slower options are before it, faster "
                    + "options after it.");
                Button selectedBtn = null;
                for (final float speed : SPEEDS) {
                    boolean selected =
                        Math.abs(speed - st.speed) < 0.01f;
                    Button optionBtn = screen.button(
                        speedWords(speed)
                            + (selected ? ", selected" : ""),
                        new Ui.Action() {
                            public void run() {
                                st.speed = speed;
                                applySpeed(st);
                                act.navBack();
                                // Rebuild labels on the player
                                // screen underneath.
                                updateTransportLabels(st);
                                act.announceCurrent(
                                    "Playback speed "
                                    + speedWords(speed) + ".");
                            }
                        });
                    if (selected) selectedBtn = optionBtn;
                }
                NativeTools.backButton(screen);
                if (selectedBtn != null) {
                    Ui.focusForAccessibility(selectedBtn, 450);
                }
                return screen;
            }
        });
    }

    // ================= UI refresh / words =================

    private static void refreshUi(State st) {
        if (st.rotateBtn != null && st.video) {
            boolean landscape = st.act.getResources()
                .getConfiguration().orientation
                == android.content.res.Configuration
                    .ORIENTATION_LANDSCAPE;
            String label = landscape
                ? "Set to portrait" : "Set to landscape";
            if (!label.equals(st.rotateBtn.getText())) {
                st.rotateBtn.setText(label);
                st.rotateBtn.setContentDescription(label);
            }
        }
        if (st.screen == null || st.timeLine == null) return;
        if (st.prepared) {
            // Playing now: 'Opening ..., please wait' must go
            // (owner screenshot 2026-12-23, recording at 0:11).
            st.screen.clearStatusStartingWith("Opening ");
            st.screen.clearStatusStartingWith("Trying the ");
        }
        st.timeLine.setText(timeText(st));
        if (st.seekBar != null && !st.scrubbing) {
            int max = Math.max(1, st.durationMs / 1000);
            if (st.seekBar.getMax() != max) st.seekBar.setMax(max);
            st.seekBar.setProgress(positionMs(st) / 1000);
            updateSeekDescription(st);
        }
    }

    private static String timeText(State st) {
        if (!st.prepared) return "Opening, please wait";
        if (st.durationMs > 0) {
            return fmtClock(positionMs(st)) + " / "
                + fmtClock(st.durationMs);
        }
        return fmtClock(positionMs(st));
    }

    private static void updateSeekDescription(State st) {
        updateSeekDescription(st, positionMs(st));
    }

    private static void updateSeekDescription(State st,
            int positionMs) {
        if (st.seekBar == null) return;
        String words = "Seek slider, position "
            + spokenClock(positionMs)
            + (st.durationMs > 0
                ? " of " + spokenClock(st.durationMs) : "")
            + ". Swipe up or down to move.";
        st.seekBar.setContentDescription(words);
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                st.seekBar.setStateDescription(
                    spokenClock(positionMs));
            } catch (Exception ignored) {}
        }
    }

    private static void updateTransportLabels(State st) {
        int jump = jumpSeconds(st.act);
        if (st.rewindBtn != null) {
            st.rewindBtn.setText("Rewind");
            st.rewindBtn.setContentDescription(
                "Rewind " + jumpWords(jump));
        }
        if (st.forwardBtn != null) {
            st.forwardBtn.setText("Forward");
            st.forwardBtn.setContentDescription(
                "Forward " + jumpWords(jump));
        }
        if (st.playBtn != null) {
            String label = st.playing ? "Pause" : "Play";
            st.playBtn.setText(label);
            st.playBtn.setContentDescription(label);
        }
        if (st.speedBtn != null) {
            st.speedBtn.setText("Speed " + speedWords(st.speed));
            st.speedBtn.setContentDescription(
                "Playback speed " + speedWords(st.speed));
        }
    }

    private static void announceOnScreen(State st, String message) {
        if (st.screen != null && st.act.isCurrent(st.screen)) {
            st.screen.announce(message);
        }
    }

    /** 10:25, or 1:05:40 when an hour or more. */
    public static String fmtClock(long millis) {
        long totalSeconds = Math.max(0, millis) / 1000;
        long hours = totalSeconds / 3600;
        long minutes = (totalSeconds / 60) % 60;
        long seconds = totalSeconds % 60;
        if (hours > 0) {
            return String.format(Locale.ENGLISH, "%d:%02d:%02d",
                hours, minutes, seconds);
        }
        return String.format(Locale.ENGLISH, "%d:%02d",
            minutes, seconds);
    }

    /** Spoken form: "10 minutes 25 seconds". */
    public static String spokenClock(long millis) {
        long totalSeconds = Math.max(0, millis) / 1000;
        long hours = totalSeconds / 3600;
        long minutes = (totalSeconds / 60) % 60;
        long seconds = totalSeconds % 60;
        StringBuilder sb = new StringBuilder();
        if (hours > 0) {
            sb.append(hours).append(hours == 1 ? " hour " : " hours ");
        }
        if (minutes > 0 || hours > 0) {
            sb.append(minutes)
                .append(minutes == 1 ? " minute " : " minutes ");
        }
        sb.append(seconds)
            .append(seconds == 1 ? " second" : " seconds");
        return sb.toString().trim();
    }

    /** "10 seconds", "1 minute", "5 minutes", "1 hour". */
    public static String jumpWords(int seconds) {
        if (seconds >= 3600 && seconds % 3600 == 0) {
            int hours = seconds / 3600;
            return hours + (hours == 1 ? " hour" : " hours");
        }
        if (seconds >= 60 && seconds % 60 == 0) {
            int minutes = seconds / 60;
            return minutes + (minutes == 1 ? " minute" : " minutes");
        }
        return seconds + (seconds == 1 ? " second" : " seconds");
    }

    public static String speedWords(float speed) {
        if (Math.abs(speed - 1.0f) < 0.01f) return "1x normal";
        if (Math.abs(speed - Math.round(speed)) < 0.01f) {
            return Math.round(speed) + "x";
        }
        return String.format(Locale.ENGLISH, "%.2fx", speed)
            .replace("0x", "x");
    }

    /** Duration words for file lists: "duration 10 minutes 25 seconds". */
    public static String durationWords(long millis) {
        return "duration " + spokenClock(millis);
    }

    private static void saveResume(State st, boolean force) {
        if (!st.prepared || st.completed || st.failed) return;
        if (!resumeMemory(st.act)) return;
        long now = System.currentTimeMillis();
        if (!force && now - st.lastResumeSave < 5000) return;
        st.lastResumeSave = now;
        int position = positionMs(st);
        if (position > 0) {
            ApiClient.prefs(st.act).edit()
                .putLong(st.resumeKey, position).apply();
        }
    }

    private static String hash(String value) {
        try {
            MessageDigest digest =
                MessageDigest.getInstance("SHA-1");
            byte[] bytes = digest.digest(value.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 10 && i < bytes.length; i++) {
                sb.append(String.format(Locale.ENGLISH, "%02x",
                    bytes[i] & 0xff));
            }
            return sb.toString();
        } catch (Exception e) {
            return String.valueOf(value.hashCode());
        }
    }

    private static String nameFromUri(Uri uri) {
        String segment = uri.getLastPathSegment();
        if (segment == null || segment.isEmpty()) return "Media file";
        int slash = segment.lastIndexOf('/');
        if (slash >= 0) segment = segment.substring(slash + 1);
        return segment;
    }

    private static String mimeOf(MainActivity act, Uri uri) {
        try {
            String mime = act.getContentResolver().getType(uri);
            return mime == null ? "" : mime;
        } catch (Exception e) {
            return "";
        }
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

    private static boolean isVideoMime(String mime) {
        return mime != null && mime.startsWith("video/");
    }


    // ================= video fullscreen =================
    // Owner refinement 2026-12-22: video fills the whole screen.
    // Controls (file name, time strip, seek slider, transport,
    // Go to time) show briefly, then auto-hide for everyone,
    // screen-reader users included: while hidden they are not
    // swipe-reachable and no TalkBack focus stays on them, and
    // the phone navigation keys hide too (immersive). Sighted:
    // single tap brings controls + navigation back. Blind:
    // double tap on the video brings them back, then swipe
    // through them normally; the hide timer resets on every
    // accessibility focus / interaction with the controls and
    // only hides after inactivity. Audio mode is unchanged.

    private static boolean screenReaderOn(Context ctx) {
        try {
            AccessibilityManager am = (AccessibilityManager)
                ctx.getSystemService(Context.ACCESSIBILITY_SERVICE);
            return am != null && am.isTouchExplorationEnabled();
        } catch (Exception e) {
            return false;
        }
    }

    private static final Runnable hideControlsRunnable =
        new Runnable() {
            public void run() {
                State st = state;
                if (st == null || !st.video
                        || !st.controlsVisible
                        || st.optionsOpen) return;
                long idle = System.currentTimeMillis()
                    - st.lastControlInteraction;
                // Never hide under the user's fingers: while a
                // control holds TalkBack focus and the user has
                // interacted recently, wait longer.
                if (st.scrubbing || (focusedControl(st) != null
                        && idle < hideSeconds(st.act) * 1000L)) {
                    handler.postDelayed(this, 2000);
                    return;
                }
                hideVideoControls(st);
            }
        };

    private static View focusedControl(State st) {
        return findAccessibilityFocused(st.controlsOverlay);
    }

    private static View findAccessibilityFocused(View view) {
        if (view == null) return null;
        if (view.isAccessibilityFocused()) return view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findAccessibilityFocused(
                    group.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private static int hideSeconds(Context ctx) {
        int saved = ApiClient.prefs(ctx)
            .getInt(PREF_HIDE_SECONDS, 10);
        return saved == 10 || saved == 20 || saved == 30
            || saved == 45 || saved == 60 ? saved : 10;
    }

    private static void openHideTimeSelect(
            final MainActivity act, final State st) {
        showOptions(act, st, new Ui.Factory() {
            public Ui.Screen create() {
                Ui.Screen screen = new Ui.Screen(act,
                    "Video controls hide time");
                screen.line("Controls, navigation keys and the "
                    + "status bar hide after this much time "
                    + "without touching the controls. Current: "
                    + hideSeconds(act) + " seconds.");
                int[] options = {10, 20, 30, 45, 60};
                for (final int seconds : options) {
                    boolean selected =
                        seconds == hideSeconds(act);
                    screen.button(seconds + " seconds"
                            + (selected ? ", selected" : ""),
                        new Ui.Action() {
                            public void run() {
                                ApiClient.prefs(act).edit()
                                    .putInt(PREF_HIDE_SECONDS,
                                        seconds).apply();
                                if (st.hideBtn != null) {
                                    st.hideBtn.setText(
                                        "Hide " + seconds + "s");
                                    st.hideBtn
                                        .setContentDescription(
                                        "Video controls hide "
                                        + "after " + seconds
                                        + " seconds. Tap to "
                                        + "change.");
                                }
                                act.navBack();
                                act.announceCurrent(
                                    "Video controls hide after "
                                    + seconds + " seconds.");
                            }
                        });
                }
                NativeTools.backButton(screen);
                return screen;
            }
        });
    }

    /** Any options screen over video (speed list, jump time,
     *  Go to time, hide time): controls must NOT auto-hide and
     *  video keeps playing behind it. Timer restarts only
     *  when back on the video screen (select or Back). */
    private static void optionsOpened(State st) {
        st.optionsOpen = true;
        handler.removeCallbacks(hideControlsRunnable);
    }

    /** Options over video as a panel OVER the playing video
     *  (owner refinement 2026-12-22): video keeps playing and
     *  stays visible around the panel; never a full opaque
     *  screen, never pause/hide leaving only audio. Audio
     *  mode keeps ordinary screens. */
    /** Focus the first real control of an options screen:
     *  the selected/current option when there is one (swipe
     *  both ways from it), else the first field, else the
     *  first button. Owner order 2026-12-22 night: focus
     *  must land inside the opened controls, never hunt. */
    private static void focusFirstOption(Ui.Screen screen) {
        java.util.List<View> controls =
            new java.util.ArrayList<View>();
        collectControls(screen.root, screen, controls);
        View target = null;
        for (View v : controls) {
            String label = v instanceof Button
                ? String.valueOf(((Button) v).getText()) : "";
            if (label.contains(", selected")
                    || label.contains(", current")) {
                target = v;
                break;
            }
        }
        if (target == null) {
            for (View v : controls) {
                if (v instanceof EditText) { target = v; break; }
            }
        }
        if (target == null && !controls.isEmpty()) {
            target = controls.get(0);
        }
        if (target != null) {
            Ui.focusForAccessibility(target, 400);
        }
    }

    private static void collectControls(View view,
            Ui.Screen screen, java.util.List<View> out) {
        if (view == null || view == screen.topBackButton) return;
        if (view instanceof Button || view instanceof EditText) {
            String label = view instanceof Button
                ? String.valueOf(((Button) view).getText())
                    .trim() : "";
            if (!label.equals("Back")) out.add(view);
            return;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                collectControls(group.getChildAt(i), screen, out);
            }
        }
    }

    private static void showOptions(final MainActivity act,
            final State st, Ui.Factory factory) {
        View focused = findAccessibilityFocused(
            st.video ? st.controlsOverlay
                : (st.screen == null ? null : st.screen.root));
        if (focused != null) st.optionsReturnFocus = focused;
        if (!st.video || st.videoFrame == null) {
            optionsOpened(st);
            Ui.Screen screen = factory.create();
            act.navShowScreen(screen);
            focusFirstOption(screen);
            return;
        }
        closeOptionsOverlay(st, false);
        optionsOpened(st);
        Ui.Screen screen = factory.create();
        st.optionsScreen = screen;
        android.widget.ScrollView scroll =
            new android.widget.ScrollView(act);
        scroll.setFillViewport(true);
        int panel = Ui.dark(act)
            ? Color.argb(238, 5, 7, 10)
            : Color.argb(242, 255, 255, 255);
        scroll.setBackgroundColor(panel);
        screen.root.setBackgroundColor(Color.TRANSPARENT);
        if (screen.root.getParent() != null) {
            ((ViewGroup) screen.root.getParent())
                .removeView(screen.root);
        }
        scroll.addView(screen.root, new ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT));
        android.widget.FrameLayout.LayoutParams lp =
            new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        int margin = Ui.dp(act, 18);
        lp.setMargins(margin, Ui.dp(act, 64), margin,
            Ui.dp(act, 120));
        lp.gravity = android.view.Gravity.CENTER;
        st.optionsOverlay = scroll;
        ((android.widget.FrameLayout) st.videoFrame)
            .addView(scroll, lp);
        // Controls stay visible behind/around panel; no hide.
        if (st.controlsOverlay != null) {
            st.controlsOverlay.setVisibility(View.VISIBLE);
        }
        setImmersive(act, false);
        focusFirstOption(screen);
    }

    /** Back/select while a video options panel is open closes
     *  only the panel; auto-hide timer restarts from here. */
    public static boolean closeOptionsOverlayIfOpen(
            MainActivity act) {
        State st = state;
        if (st == null || st.optionsOverlay == null) {
            return false;
        }
        closeOptionsOverlay(st, true);
        return true;
    }

    private static void closeOptionsOverlay(State st,
            boolean restartTimer) {
        if (st.optionsOverlay != null
                && st.optionsOverlay.getParent() != null) {
            ((ViewGroup) st.optionsOverlay.getParent())
                .removeView(st.optionsOverlay);
        }
        st.optionsOverlay = null;
        st.optionsScreen = null;
        st.optionsOpen = false;
        if (restartTimer && st.video) {
            showVideoControls(st);
            View back = st.optionsReturnFocus != null
                ? st.optionsReturnFocus : st.playBtn;
            if (back != null) {
                Ui.focusForAccessibility(back, 350);
            }
        }
    }

    private static void scheduleHideControls(State st) {
        handler.removeCallbacks(hideControlsRunnable);
        handler.postDelayed(hideControlsRunnable,
            hideSeconds(st.act) * 1000L);
    }

    private static void controlInteraction(State st) {
        st.lastControlInteraction = System.currentTimeMillis();
        if (st.video && st.controlsVisible) {
            scheduleHideControls(st);
        }
    }

    /** Reset the hide timer on TalkBack focus/click on controls. */
    private static void watchControlInteraction(final State st,
            View view) {
        if (view == null) return;
        view.setAccessibilityDelegate(
            new View.AccessibilityDelegate() {
                public boolean performAccessibilityAction(View host,
                        int action, android.os.Bundle args) {
                    boolean done = super
                        .performAccessibilityAction(host, action,
                            args);
                    if (action == AccessibilityNodeInfo
                                .ACTION_ACCESSIBILITY_FOCUS
                            || action == AccessibilityNodeInfo
                                .ACTION_CLICK
                            || action == AccessibilityNodeInfo
                                .ACTION_LONG_CLICK
                            || action == AccessibilityNodeInfo
                                .ACTION_SCROLL_FORWARD
                            || action == AccessibilityNodeInfo
                                .ACTION_SCROLL_BACKWARD) {
                        controlInteraction(st);
                    }
                    return done;
                }
            });
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                watchControlInteraction(st, group.getChildAt(i));
            }
        }
    }

    private static void setImmersive(MainActivity act,
            boolean immersive) {
        try {
            View decor = act.getWindow().getDecorView();
            if (immersive) {
                decor.setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
            } else {
                // Controls showing: status bar (time/battery)
                // and navigation keys show with them.
                decor.setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
            }
        } catch (Exception ignored) {}
    }

    private static void clearSystemUi(MainActivity act) {
        try {
            act.getWindow().getDecorView()
                .setSystemUiVisibility(0);
        } catch (Exception ignored) {}
    }

    private static void showVideoControls(State st) {
        if (st.controlsOverlay == null) return;
        st.controlsVisible = true;
        st.controlsOverlay.setVisibility(View.VISIBLE);
        st.controlsOverlay.setImportantForAccessibility(
            View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
        if (st.surfaceView != null) {
            st.surfaceView.setImportantForAccessibility(
                View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            st.surfaceView.setFocusable(false);
        }
        setImmersive(st.act, false);
        adjustVideoHeight(st);
        controlInteraction(st);
    }

    private static void hideVideoControls(State st) {
        if (st.controlsOverlay == null) return;
        // No TalkBack focus may remain on a hidden control.
        View focused = focusedControl(st);
        if (focused != null) {
            try {
                focused.performAccessibilityAction(
                    AccessibilityNodeInfo
                        .ACTION_CLEAR_ACCESSIBILITY_FOCUS, null);
            } catch (Exception ignored) {}
            focused.clearFocus();
        }
        st.controlsVisible = false;
        st.controlsOverlay.setVisibility(View.GONE);
        st.controlsOverlay.setImportantForAccessibility(
            View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        if (st.surfaceView != null) {
            // The video itself becomes the one swipe stop, so a
            // blind user can double-tap it to bring controls back.
            st.surfaceView.setFocusable(true);
            st.surfaceView.setImportantForAccessibility(
                View.IMPORTANT_FOR_ACCESSIBILITY_YES);
            st.surfaceView.setContentDescription("Video, "
                + st.name + ", "
                + (st.playing ? "playing" : "paused")
                + ". Double tap to show controls.");
            Ui.focusForAccessibility(st.surfaceView, 300);
        }
        setImmersive(st.act, true);
        adjustVideoHeight(st);
    }

    private static void adjustVideoHeight(final State st) {
        if (st.videoFrame == null) return;
        st.videoFrame.post(new Runnable() {
            public void run() {
                try {
                    View root = (View) st.videoFrame.getParent();
                    View scroll = root == null ? null
                        : (View) root.getParent();
                    if (scroll == null) return;
                    int height = scroll.getHeight();
                    if (height > 200) {
                        ViewGroup.LayoutParams lp =
                            st.videoFrame.getLayoutParams();
                        if (lp.height != height) {
                            lp.height = height;
                            st.videoFrame.setLayoutParams(lp);
                        }
                    }
                } catch (Exception ignored) {}
            }
        });
    }

    private static Ui.Screen buildVideoScreen(
            final MainActivity act, final State st) {
        // Default portrait (owner 2026-12-22); never force
        // landscape. Set to landscape / Set to portrait
        // switches, video only.
        try {
            act.setRequestedOrientation(android.content.pm
                .ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        } catch (Exception ignored) {}
        final Ui.Screen screen = new Ui.Screen(act, "BCW Player");
        st.screen = screen;
        st.act = act;
        // Fullscreen: no fixed header, no scrolling list, no
        // bottom bar; one frame filling the screen instead.
        screen.fixedHeader().setVisibility(View.GONE);
        screen.root.setPadding(0, 0, 0, 0);
        screen.root.setBackgroundColor(Color.BLACK);

        android.widget.FrameLayout frame =
            new android.widget.FrameLayout(act);
        frame.setBackgroundColor(Color.BLACK);
        st.videoFrame = frame;
        SurfaceView surface = new SurfaceView(act);
        surface.setBackgroundColor(Color.BLACK);
        st.surfaceView = surface;
        frame.addView(surface, new android.widget.FrameLayout
            .LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        surface.getHolder().addCallback(
            new SurfaceHolder.Callback() {
                public void surfaceCreated(SurfaceHolder holder) {
                    attachSurface(st);
                }
                public void surfaceChanged(SurfaceHolder holder,
                        int format, int width, int height) {
                    adjustVideoHeight(st);
                }
                public void surfaceDestroyed(SurfaceHolder holder) {
                    detachSurface(st);
                }
            });
        // Sighted single tap / blind double tap on the video
        // brings the controls back. TalkBack double-tap also
        // arrives as a click on the focused video surface.
        View.OnTouchListener tapListener =
            new View.OnTouchListener() {
                public boolean onTouch(View v, MotionEvent event) {
                    // Video playlist, sighted users (owner
                    // 2026-12-22): one-finger flick up = next
                    // video, down = previous, Shorts style,
                    // also while controls are hidden. Video
                    // only, never audio. Screen-reader users
                    // keep two-finger up/down + buttons.
                    if (hasQueue(st) && !screenReaderOn(act)
                            && event.getPointerCount() == 1) {
                        int a = event.getActionMasked();
                        if (a == MotionEvent.ACTION_DOWN) {
                            st.touchStartY = event.getY();
                        } else if (a == MotionEvent.ACTION_UP
                                && st.touchStartY >= 0) {
                            float dy = event.getY()
                                - st.touchStartY;
                            st.touchStartY = -1;
                            float threshold = Ui.dp(act, 70);
                            if (dy < -threshold) {
                                switchQueue(st, 1);
                                return true;
                            }
                            if (dy > threshold) {
                                switchQueue(st, -1);
                                return true;
                            }
                        }
                    }
                    if (handleTwoFinger(st, event)) return true;
                    if (st.controlsVisible) {
                        controlInteraction(st);
                        // No brightness swipe gesture (owner
                        // rejected it 2026-12-22); brightness
                        // slider in controls only.
                        return false;
                    }
                    if (event.getAction()
                            != MotionEvent.ACTION_UP) {
                        return true;
                    }
                    long now = System.currentTimeMillis();
                    if (screenReaderOn(act)) {
                        if (now - st.lastTapAt < 450) {
                            st.lastTapAt = 0;
                            showVideoControls(st);
                            if (st.playBtn != null) {
                                Ui.focusForAccessibility(
                                    st.playBtn, 350);
                            }
                        } else {
                            st.lastTapAt = now;
                        }
                    } else {
                        showVideoControls(st);
                    }
                    return true;
                }
            };
        surface.setOnTouchListener(tapListener);
        frame.setOnTouchListener(tapListener);
        surface.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (!st.controlsVisible) {
                    showVideoControls(st);
                    if (st.playBtn != null) {
                        Ui.focusForAccessibility(st.playBtn, 350);
                    }
                }
            }
        });

        // Controls overlay: Back/Stop at the top, name, time
        // strip, seek slider and transport at the bottom.
        android.widget.FrameLayout overlay =
            new android.widget.FrameLayout(act);
        st.controlsOverlay = overlay;
        LinearLayout topRow = Ui.barRow(act);
        // Panel colour follows the theme, because Ui.applyTheme
        // recolours the controls inside it on every display.
        int panel = Ui.dark(act)
            ? Color.argb(210, 5, 7, 10)
            : Color.argb(220, 255, 255, 255);
        topRow.setBackgroundColor(panel);
        Button backBtn = Ui.barButton(act, "Back",
            new Ui.Action() {
                public void run() { act.navBack(); }
            });
        Button stopBtn = Ui.barButton(act, "Stop and close player",
            new Ui.Action() {
                public void run() {
                    stopPlayback();
                    act.navBack();
                    act.announceCurrent("Player stopped.");
                }
            });
        stopBtn.setText("Stop");
        topRow.addView(backBtn, Ui.barParams(act, 1f));
        topRow.addView(stopBtn, Ui.barParams(act, 1f));
        Button hideBtn = Ui.barButton(act,
            "Video controls hide after "
                + hideSeconds(act) + " seconds. Tap to change.",
            new Ui.Action() {
                public void run() {
                    controlInteraction(st);
                    openHideTimeSelect(act, st);
                }
            });
        hideBtn.setText("Hide " + hideSeconds(act) + "s");
        st.hideBtn = hideBtn;
        topRow.addView(hideBtn, Ui.barParams(act, 1f));
        final Button rotateBtn = Ui.barButton(act,
            "Set to landscape", new Ui.Action() {
                public void run() {
                    controlInteraction(st);
                    int current = act.getResources()
                        .getConfiguration().orientation;
                    boolean landscape = current
                        == android.content.res.Configuration
                            .ORIENTATION_LANDSCAPE;
                    try {
                        act.setRequestedOrientation(landscape
                            ? android.content.pm.ActivityInfo
                                .SCREEN_ORIENTATION_PORTRAIT
                            : android.content.pm.ActivityInfo
                                .SCREEN_ORIENTATION_LANDSCAPE);
                    } catch (Exception ignored) {}
                    // Label flips at once; refreshUi also keeps
                    // it true after rotation settles.
                    String label = landscape
                        ? "Set to landscape" : "Set to portrait";
                    st.rotateBtn.setText(label);
                    st.rotateBtn.setContentDescription(label);
                    act.announceCurrent(landscape
                        ? "Portrait." : "Landscape.");
                }
            });
        rotateBtn.setText("Set to landscape");
        st.rotateBtn = rotateBtn;
        topRow.addView(rotateBtn, Ui.barParams(act, 1f));
        Button moreBtn = Ui.barButton(act,
            "More player options", new Ui.Action() {
                public void run() {
                    controlInteraction(st);
                    openMoreOptions(act, st);
                }
            });
        moreBtn.setText("More options");
        // More options always top-right corner (owner rule
        // 2026-12-23); Stop sits beside Back on the left.
        topRow.addView(moreBtn, Ui.barParams(act, 1f));
        // File name at the top in one small line while controls
        // show; it must not fill the screen.
        LinearLayout topBox = new LinearLayout(act);
        topBox.setOrientation(LinearLayout.VERTICAL);
        topBox.setBackgroundColor(panel);
        topBox.addView(topRow, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT));
        st.videoNameLine = Ui.lineText(act, hasQueue(st)
            ? st.name + "  (" + (st.queueIndex + 1) + " of "
                + st.queue.size() + ")"
            : st.name);
        st.videoNameLine.setSingleLine(true);
        st.videoNameLine.setEllipsize(
            android.text.TextUtils.TruncateAt.END);
        st.videoNameLine.setTextSize(13);
        int namePad = Ui.dp(act, 16);
        st.videoNameLine.setPadding(namePad, 0, namePad,
            Ui.dp(act, 6));
        topBox.addView(st.videoNameLine,
            Ui.matchWrapParams(act, 0));
        android.widget.FrameLayout.LayoutParams topParams =
            new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        topParams.gravity = android.view.Gravity.TOP;
        overlay.addView(topBox, topParams);

        LinearLayout bottom = new LinearLayout(act);
        bottom.setOrientation(LinearLayout.VERTICAL);
        bottom.setBackgroundColor(panel);
        int pad = Ui.dp(act, 16);
        bottom.setPadding(pad, Ui.dp(act, 8), pad, Ui.dp(act, 8));
        st.cueLine = Ui.lineText(act, "");
        st.cueLine.setVisibility(View.GONE);
        st.cueLine.setTextSize(18);
        bottom.addView(st.cueLine, Ui.matchWrapParams(act, 4));
        st.timeLine = Ui.lineText(act, timeText(st));
        bottom.addView(st.timeLine, Ui.matchWrapParams(act, 4));
        // Brightness for this video only (window brightness,
        // phone setting unchanged), slider only.
        st.brightnessBar = new SeekBar(act);
        st.brightnessBar.setMax(100);
        st.brightnessBar.setKeyProgressIncrement(5);
        st.brightnessBar.setProgress(st.brightness < 0 ? 50
            : Math.round(st.brightness * 100));
        st.brightnessBar.setMinHeight(Ui.dp(act, 48));
        st.brightnessBar.setSoundEffectsEnabled(true);
        st.brightnessBar.setContentDescription(
            "Video brightness");
        st.brightnessBar.setOnSeekBarChangeListener(
            new SeekBar.OnSeekBarChangeListener() {
                public void onProgressChanged(SeekBar b,
                        int progress, boolean fromUser) {
                    if (!fromUser) return;
                    controlInteraction(st);
                    st.brightness =
                        Math.max(0.01f, progress / 100f);
                    applyBrightness(st);
                }
                public void onStartTrackingTouch(SeekBar b) {
                    controlInteraction(st);
                }
                public void onStopTrackingTouch(SeekBar b) {}
            });
        bottom.addView(st.brightnessBar,
            Ui.matchWrapParams(act, 2));
        if (st.brightness >= 0) applyBrightness(st);
        // Brightness line directly above the seek line, seek
        // line (between Previous and Next) directly above
        // the 5-button row (owner design 2026-12-22).
        LinearLayout transport = Ui.barRow(act);
        transport.setBackgroundColor(Color.TRANSPARENT);
        st.goToBtn = Ui.barButton(act, "Go to time",
            new Ui.Action() {
                public void run() {
                    controlInteraction(st);
                    openGoToTime(act, st);
                }
            });
        st.goToBtn.setText("Go to time");
        st.rewindBtn = Ui.barButton(act,
            "Rewind " + jumpWords(jumpSeconds(act)),
            new Ui.Action() {
                public void run() {
                    controlInteraction(st);
                    jump(st, -1);
                }
            });
        st.rewindBtn.setText("Rewind");
        st.rewindBtn.setOnLongClickListener(
            new View.OnLongClickListener() {
                public boolean onLongClick(View v) {
                    controlInteraction(st);
                    openJumpSelect(act, st, true);
                    return true;
                }
            });
        st.playBtn = Ui.barButton(act,
            st.playing ? "Pause" : "Play", new Ui.Action() {
                public void run() {
                    controlInteraction(st);
                    togglePlay(st);
                }
            });
        st.forwardBtn = Ui.barButton(act,
            "Forward " + jumpWords(jumpSeconds(act)),
            new Ui.Action() {
                public void run() {
                    controlInteraction(st);
                    jump(st, 1);
                }
            });
        st.forwardBtn.setText("Forward");
        st.forwardBtn.setOnLongClickListener(
            new View.OnLongClickListener() {
                public boolean onLongClick(View v) {
                    controlInteraction(st);
                    openJumpSelect(act, st, false);
                    return true;
                }
            });
        st.speedBtn = makeSpeedButton(act, st, true);
        // Owner order 2026-12-22: left Playback speed +
        // Rewind, centre Play/Pause, right Forward + Go to
        // time. Five buttons, one line, seek slider above.
        transport.addView(st.speedBtn, Ui.barParams(act, 1f));
        transport.addView(st.rewindBtn, Ui.barParams(act, 1.1f));
        transport.addView(st.playBtn, Ui.barParams(act, 1f));
        transport.addView(st.forwardBtn, Ui.barParams(act, 1.1f));
        transport.addView(st.goToBtn, Ui.barParams(act, 0.8f));
        // Owner refinement 2026-12-22: brightness slider line
        // directly above the seek/progress slider line, which
        // sits directly above the 5-button control row.
        // Previous/Add to playlist/Next row goes below that
        // row so nothing sits between seek and the buttons.
        bottom.addView(makeSeekRow(act, st, true),
            new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        bottom.addView(transport, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT));
        android.widget.FrameLayout.LayoutParams bottomParams =
            new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        bottomParams.gravity = android.view.Gravity.BOTTOM;
        overlay.addView(bottom, bottomParams);
        frame.addView(overlay, new android.widget.FrameLayout
            .LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        watchControlInteraction(st, overlay);
        overlay.setOnTouchListener(new View.OnTouchListener() {
            public boolean onTouch(View v, MotionEvent event) {
                controlInteraction(st);
                return handleTwoFinger(st, event);
            }
        });

        int height = act.getResources().getDisplayMetrics()
            .heightPixels;
        screen.root.addView(frame, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, height));
        // The heading/tagline that Screen created inside the
        // root must not take space or swipes in fullscreen.
        for (int i = 0; i < screen.root.getChildCount(); i++) {
            View child = screen.root.getChildAt(i);
            if (child != frame) {
                child.setVisibility(View.GONE);
                child.setImportantForAccessibility(View
                    .IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            }
        }

        screen.onHide = new Runnable() {
            public void run() {
                if (st.optionsOpen) {
                    // Options over video: keep playing, keep
                    // speed/brightness, no auto-hide.
                    saveResume(st, true);
                    return;
                }
                resetSpeed(st);
                if (!switchingQueue && !backgroundOn(act)) {
                    pausePlaying(st);
                }
                if (!switchingQueue) {
                    // Leaving the player: brightness back to
                    // phone default for the next open.
                    st.brightness = -1f;
                    sessionBrightness = -1f;
                    applyBrightness(st);
                }
                try {
                    act.getWindow().clearFlags(android.view
                        .WindowManager.LayoutParams
                        .FLAG_KEEP_SCREEN_ON);
                } catch (Exception ignored) {}
                saveResume(st, true);
                detachSurface(st);
                handler.removeCallbacks(hideControlsRunnable);
                clearSystemUi(act);
                try {
                    act.setRequestedOrientation(android.content
                        .pm.ActivityInfo
                        .SCREEN_ORIENTATION_UNSPECIFIED);
                } catch (Exception ignored) {}
                if (st.screen == screen) st.screen = null;
            }
        };
        screen.onResume = new Runnable() {
            public void run() {
                st.screen = screen;
                st.optionsOpen = false;
                screen.fixedHeader().setVisibility(View.GONE);
                attachSurface(st);
                refreshUi(st);
                updateTransportLabels(st);
                showVideoControls(st);
            }
        };
        refreshUi(st);
        updateTransportLabels(st);
        showVideoControls(st);
        if (screenReaderOn(act) && st.playBtn != null) {
            Ui.focusForAccessibility(st.playBtn, 700);
        }
        return screen;
    }

    private static SeekBar makeSeekBar(MainActivity act,
            final State st) {
        SeekBar seekBar = new SeekBar(act);
        seekBar.setMax(Math.max(1, st.durationMs / 1000));
        seekBar.setProgress(positionMs(st) / 1000);
        seekBar.setKeyProgressIncrement(jumpSeconds(act));
        seekBar.setMinHeight(Ui.dp(act, 56));
        seekBar.setSoundEffectsEnabled(true);
        seekBar.setOnSeekBarChangeListener(
            new SeekBar.OnSeekBarChangeListener() {
                public void onProgressChanged(SeekBar bar,
                        int progress, boolean fromUser) {
                    if (fromUser) {
                        controlInteraction(st);
                        updateSeekDescription(st, progress * 1000);
                    }
                }
                public void onStartTrackingTouch(SeekBar bar) {
                    st.scrubbing = true;
                    controlInteraction(st);
                }
                public void onStopTrackingTouch(SeekBar bar) {
                    st.scrubbing = false;
                    controlInteraction(st);
                    seekTo(st, bar.getProgress() * 1000, true);
                }
            });
        return seekBar;
    }

    // ================= media session / notification =================

    private static void setupSession(final State st) {
        try {
            MediaSession session =
                new MediaSession(st.act, "BCW Player");
            session.setCallback(new MediaSession.Callback() {
                public void onPlay() {
                    if (state == st && !st.playing) startPlaying(st);
                }
                public void onPause() {
                    if (state == st && st.playing) pausePlaying(st);
                }
                public void onStop() {
                    if (state == st) stopPlayback();
                }
                public void onSeekTo(long pos) {
                    if (state == st) seekTo(st, (int) pos, false);
                }
                public void onRewind() {
                    if (state == st) jump(st, -1);
                }
                public void onFastForward() {
                    if (state == st) jump(st, 1);
                }
            });
            session.setMetadata(new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, st.name)
                .putString(MediaMetadata.METADATA_KEY_ARTIST,
                    "BCW Player")
                .build());
            session.setActive(true);
            st.session = session;
            updateSession(st);
        } catch (Exception ignored) {
            st.session = null;
        }
    }

    private static void updateSession(State st) {
        if (st.session == null) return;
        try {
            int playbackState = st.playing
                ? PlaybackState.STATE_PLAYING
                : PlaybackState.STATE_PAUSED;
            st.session.setPlaybackState(new PlaybackState.Builder()
                .setState(playbackState, positionMs(st), st.speed)
                .setActions(PlaybackState.ACTION_PLAY
                    | PlaybackState.ACTION_PAUSE
                    | PlaybackState.ACTION_PLAY_PAUSE
                    | PlaybackState.ACTION_STOP
                    | PlaybackState.ACTION_SEEK_TO
                    | PlaybackState.ACTION_REWIND
                    | PlaybackState.ACTION_FAST_FORWARD)
                .build());
            if (st.durationMs > 0) {
                st.session.setMetadata(new MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE,
                        st.name)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST,
                        "BCW Player")
                    .putLong(MediaMetadata.METADATA_KEY_DURATION,
                        st.durationMs)
                    .build());
            }
        } catch (Exception ignored) {}
    }

    private static PendingIntent actionIntent(Context ctx,
            String action, int requestCode) {
        Intent intent = new Intent(action);
        intent.setPackage(ctx.getPackageName());
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        return PendingIntent.getBroadcast(ctx, requestCode, intent,
            flags);
    }

    private static Notification buildNotification(Context ctx,
            State st) {
        NotificationManager nm = (NotificationManager)
            ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null && Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = new NotificationChannel(
                CHANNEL, "BCW Player",
                NotificationManager.IMPORTANCE_LOW);
            channel.setDescription(
                "Shown while BCW Player is playing.");
            nm.createNotificationChannel(channel);
        }
        Intent open = new Intent(ctx, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP
            | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) {
            piFlags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent content = PendingIntent.getActivity(ctx, 4712,
            open, piFlags);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
            ? new Notification.Builder(ctx, CHANNEL)
            : new Notification.Builder(ctx);
        builder.setContentTitle(st.name)
            .setContentText(st.playing
                ? "Playing in BCW Player"
                : "Paused in BCW Player")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(content)
            .setOngoing(st.playing)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(android.R.drawable.ic_media_rew,
                "Rewind", actionIntent(ctx, ACTION_REWIND, 1))
            .addAction(st.playing
                    ? android.R.drawable.ic_media_pause
                    : android.R.drawable.ic_media_play,
                st.playing ? "Pause" : "Play",
                actionIntent(ctx, ACTION_TOGGLE, 2))
            .addAction(android.R.drawable.ic_media_ff,
                "Forward", actionIntent(ctx, ACTION_FORWARD, 3))
            .addAction(android.R.drawable.ic_menu_close_clear_cancel,
                "Stop", actionIntent(ctx, ACTION_STOP, 4));
        if (st.session != null) {
            try {
                builder.setStyle(new Notification.MediaStyle()
                    .setMediaSession(st.session.getSessionToken())
                    .setShowActionsInCompactView(0, 1, 2));
            } catch (Exception ignored) {}
        }
        return builder.build();
    }

    private static void updateNotification(State st) {
        if (state != st) return;
        try {
            NotificationManager nm = (NotificationManager)
                st.act.getSystemService(
                    Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.notify(NOTIFICATION_ID,
                    buildNotification(st.act, st));
            }
        } catch (Exception ignored) {}
    }

    private static void startBackground(State st) {
        // Foreground service first (parent declares it); if that
        // declaration is missing this fails quietly and the plain
        // notification below still shows.
        try {
            Intent intent = new Intent(st.act, PlaybackService.class);
            if (Build.VERSION.SDK_INT >= 26) {
                st.act.startForegroundService(intent);
            } else {
                st.act.startService(intent);
            }
        } catch (Throwable ignored) {}
        updateNotification(st);
    }

    private static void stopBackground(State st) {
        try {
            st.act.stopService(
                new Intent(st.act, PlaybackService.class));
        } catch (Throwable ignored) {}
        try {
            NotificationManager nm = (NotificationManager)
                st.act.getSystemService(
                    Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(NOTIFICATION_ID);
        } catch (Exception ignored) {}
    }

    private static BroadcastReceiver controlReceiver;

    private static void registerReceiver(State st) {
        if (st.receiverRegistered) return;
        try {
            if (controlReceiver == null) {
                controlReceiver = new BroadcastReceiver() {
                    public void onReceive(Context context,
                            Intent intent) {
                        State current = state;
                        if (current == null || intent == null) return;
                        String action = intent.getAction();
                        if (ACTION_TOGGLE.equals(action)) {
                            togglePlay(current);
                        } else if (ACTION_REWIND.equals(action)) {
                            jump(current, -1);
                        } else if (ACTION_FORWARD.equals(action)) {
                            jump(current, 1);
                        } else if (ACTION_STOP.equals(action)) {
                            stopPlayback();
                        }
                    }
                };
            }
            IntentFilter filter = new IntentFilter();
            filter.addAction(ACTION_TOGGLE);
            filter.addAction(ACTION_REWIND);
            filter.addAction(ACTION_FORWARD);
            filter.addAction(ACTION_STOP);
            Context app = st.act.getApplicationContext();
            if (Build.VERSION.SDK_INT >= 33) {
                app.registerReceiver(controlReceiver, filter,
                    Context.RECEIVER_NOT_EXPORTED);
            } else {
                app.registerReceiver(controlReceiver, filter);
            }
            st.receiverRegistered = true;
        } catch (Exception ignored) {}
    }

    private static void unregisterReceiver(State st) {
        if (!st.receiverRegistered || controlReceiver == null) return;
        try {
            st.act.getApplicationContext()
                .unregisterReceiver(controlReceiver);
        } catch (Exception ignored) {}
        st.receiverRegistered = false;
    }

    /**
     * Foreground service that keeps background playback alive.
     * Holds no player itself: the static State above owns it, so
     * the screen, notification and session always agree. Parent
     * declares this in both manifests (see class comment).
     */
    public static class PlaybackService extends Service {
        public int onStartCommand(Intent intent, int flags,
                int startId) {
            try {
                State st = state;
                if (st == null) {
                    stopSelf();
                    return START_NOT_STICKY;
                }
                Notification notification =
                    buildNotification(this, st);
                if (Build.VERSION.SDK_INT >= 29) {
                    startForeground(NOTIFICATION_ID, notification,
                        ServiceInfo
                            .FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
                } else {
                    startForeground(NOTIFICATION_ID, notification);
                }
            } catch (Throwable t) {
                try { stopSelf(); } catch (Throwable ignored) {}
                return START_NOT_STICKY;
            }
            return START_STICKY;
        }

        public IBinder onBind(Intent intent) { return null; }
    }
}
