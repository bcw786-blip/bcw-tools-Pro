package __PACKAGE__;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.media.MediaRecorder;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.media.audiofx.AcousticEchoCanceler;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.os.Vibrator;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import android.util.DisplayMetrics;
import android.view.Surface;
import android.view.WindowManager;
import android.widget.Button;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * BCW Screen Recorder: records the phone screen with sound,
 * designed for a blind member first. There is deliberately no
 * floating on-screen button (it would cover the very screen
 * being recorded and fight the screen reader). Instead:
 *  - the notification shade entry always carries Stop, Pause
 *    or Resume, and Add marker actions;
 *  - a Quick Settings tile (RecordTile) starts and stops;
 *  - optional shake-to-stop and stop-when-screen-turns-off;
 *  - the tool screen itself has large labelled controls.
 * Android always asks its own screen-capture consent question
 * before each recording; no app can skip that, and the tool
 * says so before the question appears.
 *
 * Sound choices: no sound, microphone only, internal phone
 * sound only, or microphone plus internal, with separate
 * microphone and internal levels. Internal capture uses
 * AudioPlaybackCapture (Android 10+); an app may refuse to let
 * its sound be captured, and then that part is silent - the
 * tool says this plainly instead of promising whole-phone
 * sound. Echo cancellation is requested on the microphone when
 * the phone supports it; headphones still give the cleanest
 * result. BCW cannot force other apps to duck (lower) their
 * sound; the separate levels are the control offered.
 *
 * Pause and resume are real: paused time is removed from the
 * saved video, and markers are saved with their times in a
 * small text file beside the recording. Recordings save to
 * BcwFolders SCREEN_RECORDINGS (Movies/BCW Tools Pro/Screen
 * Recordings) and the finished recording offers Open in BCW
 * Jumbo Media Editor (MediaEditors.mediaEditorWith).
 *
 * Coordinator registration:
 *  - tool entry screen(act); feature key
 *    "tool:bcw-screen-recorder";
 *  - MainActivity.onActivityResult forwards to
 *    onActivityResult(act, ...) (request code 24201);
 *  - manifest service .BcwScreenRecorder$RecorderService,
 *    exported=false, foregroundServiceType
 *    "mediaProjection|microphone";
 *  - manifest service .BcwScreenRecorder$RecordTile,
 *    exported=true, permission BIND_QUICK_SETTINGS_TILE,
 *    intent-filter android.service.quicksettings.action.QS_TILE,
 *    label "BCW Screen Recorder";
 *  - MainActivity launch intent extra EXTRA_OPEN opens
 *    screen(act); EXTRA_START also begins the consent flow.
 *    handleLaunchIntent(act, intent) does both;
 *  - permissions already in the manifest cover this tool
 *    (RECORD_AUDIO, POST_NOTIFICATIONS, FOREGROUND_SERVICE,
 *    FOREGROUND_SERVICE_MEDIA_PROJECTION,
 *    FOREGROUND_SERVICE_MICROPHONE, VIBRATE).
 */
public final class BcwScreenRecorder {
    private BcwScreenRecorder() {}

    public static final String EXTRA_OPEN = "bcw_open_screen_recorder";
    public static final String EXTRA_START = "bcw_start_screen_recorder";
    static final int REQ_PROJECTION = 24201;

    private static final String PREFS = "bcw_screen_recorder";
    private static final String AUDIO_NONE = "none";
    private static final String AUDIO_MIC = "mic";
    private static final String AUDIO_INTERNAL = "internal";
    private static final String AUDIO_BOTH = "both";

    // Live state, shared by screen, tile and service.
    static volatile boolean recording;
    static volatile boolean paused;
    static volatile long accumulatedMs;
    static volatile long resumedAtMs;
    static volatile String lastSavedName;
    static volatile Uri lastSavedUri;
    static volatile String lastError;
    static final List<Long> markersMs = new ArrayList<Long>();
    private static Runnable uiListener;

    public static boolean isRecording() { return recording; }

    static long elapsedMs() {
        if (!recording) return accumulatedMs;
        return accumulatedMs + (paused ? 0
            : SystemClock.elapsedRealtime() - resumedAtMs);
    }

    private static void notifyUi() {
        Runnable listener = uiListener;
        if (listener != null) {
            new Handler(Looper.getMainLooper()).post(listener);
        }
    }

    static String timeLine(long ms) {
        long totalSeconds = ms / 1000;
        long h = totalSeconds / 3600;
        long m = (totalSeconds % 3600) / 60;
        long s = totalSeconds % 60;
        if (h > 0) {
            return h + (h == 1 ? " hour " : " hours ") + m
                + (m == 1 ? " minute " : " minutes ") + s
                + (s == 1 ? " second" : " seconds");
        }
        if (m > 0) {
            return m + (m == 1 ? " minute " : " minutes ") + s
                + (s == 1 ? " second" : " seconds");
        }
        return s + (s == 1 ? " second" : " seconds");
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static String audioMode(Context ctx) {
        String mode = prefs(ctx).getString("audio_mode", AUDIO_BOTH);
        if (Build.VERSION.SDK_INT < 29
                && (AUDIO_INTERNAL.equals(mode)
                    || AUDIO_BOTH.equals(mode))) {
            // Playback capture arrived in Android 10.
            return AUDIO_MIC;
        }
        return mode;
    }

    private static String audioModeWords(String mode) {
        if (AUDIO_NONE.equals(mode)) return "No sound";
        if (AUDIO_MIC.equals(mode)) return "Microphone only";
        if (AUDIO_INTERNAL.equals(mode)) {
            return "Internal phone sound only";
        }
        return "Microphone and internal phone sound";
    }

    // ================= Screens =================

    /** Screen Recorder home, in categories. */
    public static Ui.Screen screen(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act,
            "BCW Screen Recorder");
        final Runnable refresh = new Runnable() {
            public void run() {
                if (act.isCurrent(screen)) {
                    act.replaceCurrentPreservingFocus(screen(act));
                }
            }
        };
        uiListener = refresh;
        screen.onHide = new Runnable() {
            public void run() {
                if (uiListener == refresh) uiListener = null;
            }
        };
        if (recording) {
            screen.line("Recording now, " + timeLine(elapsedMs())
                + (paused ? ", paused" : "") + ". Sound, "
                + audioModeWords(audioMode(act)) + ".");
            screen.hint("You can leave this screen and use the "
                + "phone. Stop from the notification shade, the "
                + "Quick Settings tile"
                + (prefs(act).getBoolean("shake_stop", false)
                    ? ", by shaking the phone" : "")
                + ", or here.");
            screen.placeStatus();
            if (paused) {
                screen.button("Resume recording", new Ui.Action() {
                    public void run() {
                        sendAction(act, RecorderService.ACTION_RESUME);
                    }
                });
            } else {
                screen.button("Pause recording", new Ui.Action() {
                    public void run() {
                        sendAction(act, RecorderService.ACTION_PAUSE);
                    }
                });
            }
            screen.button("Add marker at " + timeLine(elapsedMs()),
                new Ui.Action() {
                    public void run() {
                        sendAction(act, RecorderService.ACTION_MARKER);
                        screen.ok("Marker added at "
                            + timeLine(elapsedMs()) + ". Total "
                            + markersMs.size() + " markers.");
                    }
                });
            screen.button("Stop recording and save",
                new Ui.Action() {
                    public void run() {
                        screen.info("Stopping and saving, "
                            + "please wait");
                        sendAction(act, RecorderService.ACTION_STOP);
                    }
                });
        } else {
            screen.hint("Records your screen with sound. Android "
                + "will ask its own permission question before "
                + "recording starts; every app must ask it, and "
                + "it cannot be skipped.");
            screen.placeStatus();
            if (lastError != null) {
                screen.err(lastError);
            } else if (lastSavedName != null) {
                screen.ok("Last recording saved as " + lastSavedName
                    + " in " + BcwFolders.folder(
                        BcwFolders.SCREEN_RECORDINGS).spokenPath()
                    + ".");
            }
            screen.button("Start recording. Sound, "
                + audioModeWords(audioMode(act)), new Ui.Action() {
                public void run() { requestStart(act, screen); }
            });
            if (lastSavedUri != null) {
                screen.button("Open last recording in BCW Jumbo "
                    + "Media Editor", new Ui.Action() {
                    public void run() {
                        final Uri uri = lastSavedUri;
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return MediaEditors.mediaEditorWith(
                                    act, uri);
                            }
                        });
                    }
                });
                screen.button("Share last recording",
                    new Ui.Action() {
                        public void run() {
                            BcwFolders.shareUri(act, screen,
                                lastSavedUri, "video/mp4",
                                "Share screen recording");
                        }
                    });
            }
        }
        screen.subheading("Settings");
        screen.button("Sound settings. Now, "
            + audioModeWords(audioMode(act))
            + ", microphone level " + prefs(act).getInt("mic_level", 100)
            + " percent, internal level "
            + prefs(act).getInt("internal_level", 100) + " percent",
            new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return audioScreen(act);
                        }
                    });
                }
            });
        screen.button("Stop options. Shake to stop, "
            + (prefs(act).getBoolean("shake_stop", false)
                ? "on" : "off")
            + ". Stop when screen turns off, "
            + (prefs(act).getBoolean("screen_off_stop", false)
                ? "on" : "off"), new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return stopOptionsScreen(act);
                    }
                });
            }
        });
        screen.button("Picture quality. Now, "
            + qualityWords(prefs(act).getString("quality", "1080")),
            new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return qualityScreen(act);
                        }
                    });
                }
            });
        screen.subheading("Recordings");
        screen.button("My screen recordings. Saved in "
            + BcwFolders.folder(BcwFolders.SCREEN_RECORDINGS)
                .spokenPath(), new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return BcwFolders.folderScreen(act,
                            BcwFolders.SCREEN_RECORDINGS);
                    }
                });
            }
        });
        screen.subheading("Help");
        screen.button("How to stop from the notification shade "
            + "and Quick Settings tile", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return helpScreen(act);
                    }
                });
            }
        });
        screen.button("Sound limits, told honestly",
            new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return limitsScreen(act);
                        }
                    });
                }
            });
        return screen;
    }

    private static String qualityWords(String quality) {
        if ("720".equals(quality)) {
            return "smaller file, 720p";
        }
        if ("native".equals(quality)) {
            return "full screen size, largest file";
        }
        return "clear, 1080p";
    }

    private static Ui.Screen audioScreen(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "Sound settings");
        screen.hint("Choose what sound the recording carries. "
            + "The choice applies to the next recording.");
        screen.placeStatus();
        String[] modes = {AUDIO_BOTH, AUDIO_MIC, AUDIO_INTERNAL,
            AUDIO_NONE};
        for (final String mode : modes) {
            boolean selected = mode.equals(audioMode(act));
            boolean unavailable = Build.VERSION.SDK_INT < 29
                && (AUDIO_INTERNAL.equals(mode)
                    || AUDIO_BOTH.equals(mode));
            screen.button(audioModeWords(mode)
                + (selected ? ", selected" : "")
                + (unavailable
                    ? ". Not available on this Android version, "
                        + "internal sound needs Android 10 or newer"
                    : ""), new Ui.Action() {
                public void run() {
                    if (Build.VERSION.SDK_INT < 29
                            && (AUDIO_INTERNAL.equals(mode)
                                || AUDIO_BOTH.equals(mode))) {
                        screen.err("Internal phone sound needs "
                            + "Android 10 or newer. This phone "
                            + "can record the microphone.");
                        return;
                    }
                    prefs(act).edit().putString("audio_mode", mode)
                        .apply();
                    act.replaceCurrentPreservingFocus(
                        audioScreen(act));
                    act.announceCurrent("Sound set to "
                        + audioModeWords(mode) + ".");
                }
            });
        }
        screen.subheading("Levels");
        addLevelButtons(act, screen, "Microphone level",
            "mic_level");
        addLevelButtons(act, screen, "Internal sound level",
            "internal_level");
        screen.hint("Levels are separate, so your voice can be "
            + "louder than the phone sound, or the other way. "
            + "100 percent is the natural level.");
        return screen;
    }

    private static void addLevelButtons(final MainActivity act,
            final Ui.Screen screen, final String label,
            final String key) {
        final int level = prefs(act).getInt(key, 100);
        screen.line(label + ", " + level + " percent.");
        screen.button("Make " + label.toLowerCase(Locale.ENGLISH)
            + " quieter. Now " + level + " percent",
            new Ui.Action() {
                public void run() {
                    setLevel(act, key, level - 10);
                    act.replaceCurrentPreservingFocus(
                        audioScreen(act));
                }
            });
        screen.button("Make " + label.toLowerCase(Locale.ENGLISH)
            + " louder. Now " + level + " percent",
            new Ui.Action() {
                public void run() {
                    setLevel(act, key, level + 10);
                    act.replaceCurrentPreservingFocus(
                        audioScreen(act));
                }
            });
    }

    private static void setLevel(MainActivity act, String key,
            int level) {
        level = Math.max(0, Math.min(150, level));
        prefs(act).edit().putInt(key, level).apply();
        act.announceCurrent("Level set to " + level + " percent.");
    }

    private static Ui.Screen stopOptionsScreen(
            final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "Stop options");
        screen.hint("Ways to stop without coming back to this "
            + "screen. The notification shade and the Quick "
            + "Settings tile always work.");
        screen.placeStatus();
        boolean shake = prefs(act).getBoolean("shake_stop", false);
        screen.button("Shake phone to stop recording, "
            + (shake ? "on" : "off") + ". Tap to turn "
            + (shake ? "off" : "on"), new Ui.Action() {
            public void run() {
                boolean now = !prefs(act).getBoolean("shake_stop",
                    false);
                prefs(act).edit().putBoolean("shake_stop", now)
                    .apply();
                act.replaceCurrentPreservingFocus(
                    stopOptionsScreen(act));
                act.announceCurrent("Shake to stop is "
                    + (now ? "on. A firm shake stops and saves "
                        + "the recording." : "off."));
            }
        });
        boolean screenOff = prefs(act).getBoolean(
            "screen_off_stop", false);
        screen.button("Stop recording when the screen turns off, "
            + (screenOff ? "on" : "off") + ". Tap to turn "
            + (screenOff ? "off" : "on"), new Ui.Action() {
            public void run() {
                boolean now = !prefs(act).getBoolean(
                    "screen_off_stop", false);
                prefs(act).edit().putBoolean("screen_off_stop", now)
                    .apply();
                act.replaceCurrentPreservingFocus(
                    stopOptionsScreen(act));
                act.announceCurrent("Stop when screen turns off "
                    + "is " + (now ? "on." : "off. Recording "
                        + "continues with the screen off."));
            }
        });
        screen.line("There is no floating button on the screen, "
            + "by design: it would cover part of your recording "
            + "and get in the screen reader's way.");
        return screen;
    }

    private static Ui.Screen qualityScreen(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act,
            "Picture quality");
        screen.hint("Clearer picture makes a bigger file. The "
            + "choice applies to the next recording.");
        String[] values = {"720", "1080", "native"};
        for (final String value : values) {
            boolean selected = value.equals(
                prefs(act).getString("quality", "1080"));
            screen.button(qualityWords(value)
                + (selected ? ", selected" : ""), new Ui.Action() {
                public void run() {
                    prefs(act).edit().putString("quality", value)
                        .apply();
                    act.replaceCurrentPreservingFocus(
                        qualityScreen(act));
                    act.announceCurrent("Picture quality set to "
                        + qualityWords(value) + ".");
                }
            });
        }
        return screen;
    }

    private static Ui.Screen helpScreen(final MainActivity act) {
        Ui.Screen screen = new Ui.Screen(act,
            "Stopping a recording");
        screen.line("While recording, a BCW Screen Recorder entry "
            + "stays in the notification shade. Swipe down from "
            + "the top of the screen, find that entry, and use "
            + "its Stop, Pause or Resume, and Add marker buttons. "
            + "Tapping the entry itself returns here.");
        screen.line("Quick Settings tile: swipe down twice to "
            + "open Quick Settings, choose Edit, and add the BCW "
            + "Screen Recorder tile. After that, one tap on the "
            + "tile starts recording (Android still asks its "
            + "permission question), and one tap while recording "
            + "stops and saves.");
        screen.line("You can also turn on shake to stop, or stop "
            + "when the screen turns off, under Stop options.");
        screen.line("When recording stops, the phone vibrates "
            + "once and a notification names the saved file. "
            + "Recordings are in " + BcwFolders.folder(
                BcwFolders.SCREEN_RECORDINGS).spokenPath() + ".");
        return screen;
    }

    private static Ui.Screen limitsScreen(final MainActivity act) {
        Ui.Screen screen = new Ui.Screen(act, "Sound limits");
        screen.line("Internal phone sound: Android lets BCW "
            + "capture the sound of apps that allow it, such as "
            + "most media and game sound. An app may refuse "
            + "capture, and protected video sound is silent in "
            + "the recording. Phone call sound cannot be "
            + "captured. This is Android's rule for every "
            + "recorder, not a BCW fault.");
        screen.line("Microphone and internal sound together: "
            + "your voice is recorded while phone sound plays. "
            + "Echo cancellation is requested from the phone "
            + "when it supports it, but the microphone can still "
            + "pick up the speaker. Headphones give the cleanest "
            + "result.");
        screen.line("Ducking: BCW cannot force another app to "
            + "lower its sound while you speak. Use the separate "
            + "microphone and internal levels instead; for "
            + "example microphone 120 percent and internal 60 "
            + "percent keeps your voice in front.");
        screen.line("Your screen reader's voice is part of the "
            + "phone sound, so with internal sound on, viewers "
            + "hear what you hear, when the app producing the "
            + "sound allows capture.");
        screen.line("Long recordings use storage and battery. "
            + "Paused time is removed from the saved video, and "
            + "markers are saved in a small text file beside the "
            + "recording with the same name.");
        return screen;
    }

    // ================= Starting =================

    /** Ask for microphone / notification permission if needed,
     *  then Android's screen-capture consent. */
    public static void requestStart(final MainActivity act,
            final Ui.Screen screen) {
        if (recording) {
            screen.info("Recording is already running.");
            return;
        }
        String mode = audioMode(act);
        boolean needsMic = AUDIO_MIC.equals(mode)
            || AUDIO_BOTH.equals(mode);
        if (needsMic && act.checkSelfPermission(
                "android.permission.RECORD_AUDIO")
                != PackageManager.PERMISSION_GRANTED) {
            screen.info("Microphone permission is needed for the "
                + "sound choice. Android will ask now.");
            act.requestNativePermission(
                "android.permission.RECORD_AUDIO", new Runnable() {
                    public void run() {
                        if (act.checkSelfPermission(
                                "android.permission.RECORD_AUDIO")
                                == PackageManager.PERMISSION_GRANTED) {
                            requestStart(act, screen);
                        } else {
                            screen.err("Microphone permission was "
                                + "not allowed, so recording with "
                                + "microphone sound cannot start. "
                                + "Choose internal sound only or "
                                + "no sound in Sound settings, or "
                                + "allow the microphone.");
                        }
                    }
                });
            return;
        }
        if (Build.VERSION.SDK_INT >= 33 && act.checkSelfPermission(
                "android.permission.POST_NOTIFICATIONS")
                != PackageManager.PERMISSION_GRANTED) {
            // The shade entry is the main stop control, so ask,
            // but never block recording on it.
            act.requestNativePermission(
                "android.permission.POST_NOTIFICATIONS",
                new Runnable() {
                    public void run() { consent(act, screen); }
                });
            return;
        }
        consent(act, screen);
    }

    private static void consent(MainActivity act, Ui.Screen screen) {
        try {
            MediaProjectionManager mpm = (MediaProjectionManager)
                act.getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            screen.info("Android will now ask permission to record "
                + "the screen. Choose Start now on that question.");
            act.startActivityForResult(
                mpm.createScreenCaptureIntent(), REQ_PROJECTION);
        } catch (Exception e) {
            screen.err("Screen recording could not start on this "
                + "phone.");
        }
    }

    /** Forwarded from MainActivity.onActivityResult. */
    public static boolean onActivityResult(MainActivity act,
            int requestCode, int resultCode, Intent data) {
        if (requestCode != REQ_PROJECTION) return false;
        if (resultCode != Activity.RESULT_OK || data == null) {
            lastError = "Recording did not start, because screen "
                + "permission was not given. Nothing was recorded.";
            act.announceCurrent(lastError);
            notifyUi();
            return true;
        }
        lastError = null;
        Intent intent = new Intent(act, RecorderService.class);
        intent.setAction(RecorderService.ACTION_START);
        intent.putExtra("resultCode", resultCode);
        intent.putExtra("projectionData", data);
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                act.startForegroundService(intent);
            } else {
                act.startService(intent);
            }
            act.announceCurrent("Recording started. Stop from the "
                + "notification shade, the Quick Settings tile, "
                + "or BCW Screen Recorder.");
        } catch (Exception e) {
            lastError = "Recording could not start. Please try "
                + "again.";
            act.announceCurrent(lastError);
        }
        notifyUi();
        return true;
    }

    /** Tile / notification launch: open the tool, and begin the
     *  consent flow when EXTRA_START is set. Coordinator calls
     *  this from MainActivity for new intents. */
    public static boolean handleLaunchIntent(
            final MainActivity act, Intent intent) {
        if (intent == null) return false;
        boolean open = intent.getBooleanExtra(EXTRA_OPEN, false);
        boolean start = intent.getBooleanExtra(EXTRA_START, false);
        if (!open && !start) return false;
        intent.removeExtra(EXTRA_OPEN);
        intent.removeExtra(EXTRA_START);
        act.navShow(new Ui.Factory() {
            public Ui.Screen create() { return screen(act); }
        });
        if (start && !recording) {
            // Consent needs the tool screen in front first.
            new Handler(Looper.getMainLooper()).postDelayed(
                new Runnable() {
                    public void run() {
                        if (!recording) {
                            requestStart(act, screen(act));
                        }
                    }
                }, 400);
        }
        return true;
    }

    private static void sendAction(Context ctx, String action) {
        try {
            Intent intent = new Intent(ctx, RecorderService.class);
            intent.setAction(action);
            ctx.startService(intent);
        } catch (Exception ignored) {}
    }

    // ================= Quick Settings tile =================

    /** Tile: tap starts (through consent), tap again stops. */
    public static class RecordTile extends TileService {
        @Override public void onStartListening() {
            super.onStartListening();
            updateTile();
        }

        @Override public void onClick() {
            super.onClick();
            if (recording) {
                sendAction(this, RecorderService.ACTION_STOP);
                updateTile();
                return;
            }
            Intent intent = new Intent(this, MainActivity.class);
            intent.putExtra(EXTRA_OPEN, true);
            intent.putExtra(EXTRA_START, true);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            if (Build.VERSION.SDK_INT >= 34) {
                PendingIntent pending = PendingIntent.getActivity(
                    this, 0, intent,
                    PendingIntent.FLAG_UPDATE_CURRENT
                        | PendingIntent.FLAG_IMMUTABLE);
                startActivityAndCollapse(pending);
            } else {
                startActivityAndCollapse(intent);
            }
        }

        private void updateTile() {
            Tile tile = getQsTile();
            if (tile == null) return;
            tile.setLabel("BCW Screen Recorder");
            if (Build.VERSION.SDK_INT >= 29) {
                tile.setSubtitle(recording
                    ? (paused ? "Paused, tap to stop"
                        : "Recording, tap to stop")
                    : "Tap to record");
            }
            tile.setState(recording ? Tile.STATE_ACTIVE
                : Tile.STATE_INACTIVE);
            tile.updateTile();
        }
    }

    // ================= Recording service =================

    public static class RecorderService extends Service
            implements SensorEventListener {
        static final String ACTION_START = "bcw.recorder.START";
        static final String ACTION_STOP = "bcw.recorder.STOP";
        static final String ACTION_PAUSE = "bcw.recorder.PAUSE";
        static final String ACTION_RESUME = "bcw.recorder.RESUME";
        static final String ACTION_MARKER = "bcw.recorder.MARKER";
        private static final String CHANNEL = "bcw_screen_recorder";
        private static final int NOTIFICATION_ID = 47131;
        private static final int SAMPLE_RATE = 44100;

        private MediaProjection projection;
        private VirtualDisplay virtualDisplay;
        private MediaCodec videoEncoder;
        private MediaCodec audioEncoder;
        private MediaMuxer muxer;
        private BcwFolders.Created created;
        private File tempFile;
        private ParcelFileDescriptor outputFd;
        private Thread videoThread;
        private Thread audioThread;
        private volatile boolean stopping;
        private volatile boolean audioDone;
        private boolean muxerStarted;
        private int videoTrack = -1;
        private int audioTrack = -1;
        private final List<Object[]> pendingSamples =
            new ArrayList<Object[]>();
        private long firstVideoRawUs = -1;
        private long firstVideoOffsetUs;
        private long lastVideoPtsUs = -1;
        private long pausedTotalUs;
        private long pauseStartedMs;
        private AudioRecord micRecord;
        private AudioRecord internalRecord;
        private AcousticEchoCanceler echoCanceler;
        private SensorManager sensorManager;
        private long lastShakeMs;
        private BroadcastReceiver screenOffReceiver;
        private String recordAudioMode = AUDIO_BOTH;
        private int width;
        private int height;

        @Override public IBinder onBind(Intent intent) {
            return null;
        }

        @Override public int onStartCommand(Intent intent,
                int flags, int startId) {
            String action = intent == null ? null : intent.getAction();
            try {
                if (ACTION_START.equals(action) && !recording) {
                    startRecording(intent);
                } else if (ACTION_STOP.equals(action)) {
                    stopRecording();
                } else if (ACTION_PAUSE.equals(action)
                        && recording && !paused) {
                    accumulatedMs = elapsedMs();
                    paused = true;
                    pauseStartedMs = SystemClock.elapsedRealtime();
                    showNotification();
                    notifyUi();
                } else if (ACTION_RESUME.equals(action)
                        && recording && paused) {
                    pausedTotalUs += (SystemClock.elapsedRealtime()
                        - pauseStartedMs) * 1000L;
                    resumedAtMs = SystemClock.elapsedRealtime();
                    paused = false;
                    showNotification();
                    notifyUi();
                } else if (ACTION_MARKER.equals(action)
                        && recording) {
                    synchronized (markersMs) {
                        markersMs.add(elapsedMs());
                    }
                    vibrate(60);
                }
            } catch (Throwable t) {
                android.util.Log.e("BCW-REC", "recorder action", t);
                if (ACTION_START.equals(action)) {
                    failStart("Recording could not start on this "
                        + "phone. Nothing was saved.");
                }
            }
            return START_NOT_STICKY;
        }

        private void startRecording(Intent intent) throws Exception {
            recordAudioMode = audioMode(this);
            boolean needsMic = AUDIO_MIC.equals(recordAudioMode)
                || AUDIO_BOTH.equals(recordAudioMode);
            // Foreground first: Android 14 requires the
            // mediaProjection service to be foreground before
            // the projection is created.
            showNotification();
            int resultCode = intent.getIntExtra("resultCode",
                Activity.RESULT_CANCELED);
            Intent data = intent.getParcelableExtra("projectionData");
            MediaProjectionManager mpm = (MediaProjectionManager)
                getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            projection = mpm.getMediaProjection(resultCode, data);
            if (projection == null) {
                throw new Exception("No projection");
            }
            projection.registerCallback(
                new MediaProjection.Callback() {
                    @Override public void onStop() {
                        // System or member revoked capture.
                        if (recording && !stopping) stopRecording();
                    }
                }, new Handler(Looper.getMainLooper()));

            DisplayMetrics metrics = new DisplayMetrics();
            WindowManager wm = (WindowManager)
                getSystemService(Context.WINDOW_SERVICE);
            wm.getDefaultDisplay().getRealMetrics(metrics);
            width = metrics.widthPixels;
            height = metrics.heightPixels;
            String quality = prefs(this).getString("quality",
                "1080");
            int cap = "720".equals(quality) ? 1280
                : "native".equals(quality) ? 2560 : 1920;
            int longest = Math.max(width, height);
            if (longest > cap) {
                float scale = cap / (float) longest;
                width = Math.round(width * scale);
                height = Math.round(height * scale);
            }
            width = Math.max(320, width - (width % 2));
            height = Math.max(320, height - (height % 2));

            String name = BcwFolders.timestampName(
                "BCW Screen Recording", "mp4");
            created = BcwFolders.createFile(this,
                BcwFolders.SCREEN_RECORDINGS, name, "video/mp4");
            if (Build.VERSION.SDK_INT >= 26
                    && "content".equals(created.uri.getScheme())) {
                outputFd = getContentResolver().openFileDescriptor(
                    created.uri, "w");
                muxer = new MediaMuxer(outputFd.getFileDescriptor(),
                    MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            } else {
                tempFile = new File(getCacheDir(),
                    "bcw-screen-recording.mp4");
                muxer = new MediaMuxer(tempFile.getAbsolutePath(),
                    MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            }

            MediaFormat videoFormat = MediaFormat.createVideoFormat(
                MediaFormat.MIMETYPE_VIDEO_AVC, width, height);
            int bitrate = (int) Math.max(2_000_000,
                Math.min(12_000_000, (long) width * height * 30 * 0.12));
            videoFormat.setInteger(MediaFormat.KEY_BIT_RATE, bitrate);
            videoFormat.setInteger(MediaFormat.KEY_FRAME_RATE, 30);
            videoFormat.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2);
            videoFormat.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities
                    .COLOR_FormatSurface);
            videoEncoder = MediaCodec.createEncoderByType(
                MediaFormat.MIMETYPE_VIDEO_AVC);
            videoEncoder.configure(videoFormat, null, null,
                MediaCodec.CONFIGURE_FLAG_ENCODE);
            Surface surface = videoEncoder.createInputSurface();
            videoEncoder.start();
            virtualDisplay = projection.createVirtualDisplay(
                "BCW Screen Recorder", width, height,
                metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                surface, null, null);

            boolean hasAudio = !AUDIO_NONE.equals(recordAudioMode);
            if (hasAudio) {
                MediaFormat audioFormat = MediaFormat
                    .createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC,
                        SAMPLE_RATE, 1);
                audioFormat.setInteger(MediaFormat.KEY_BIT_RATE,
                    128000);
                audioFormat.setInteger(
                    MediaFormat.KEY_AAC_PROFILE,
                    MediaCodecInfo.CodecProfileLevel.AACObjectLC);
                audioFormat.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE,
                    16384);
                audioEncoder = MediaCodec.createEncoderByType(
                    MediaFormat.MIMETYPE_AUDIO_AAC);
                audioEncoder.configure(audioFormat, null, null,
                    MediaCodec.CONFIGURE_FLAG_ENCODE);
                audioEncoder.start();
                openAudioInputs();
            }

            recording = true;
            paused = false;
            stopping = false;
            audioDone = !hasAudio;
            accumulatedMs = 0;
            resumedAtMs = SystemClock.elapsedRealtime();
            pausedTotalUs = 0;
            firstVideoRawUs = -1;
            lastVideoPtsUs = -1;
            synchronized (markersMs) { markersMs.clear(); }
            lastError = null;

            videoThread = new Thread(new Runnable() {
                public void run() { drainVideo(); }
            }, "bcw-rec-video");
            videoThread.start();
            if (hasAudio) {
                audioThread = new Thread(new Runnable() {
                    public void run() { runAudio(); }
                }, "bcw-rec-audio");
                audioThread.start();
            }
            registerStopHelpers();
            showNotification();
            vibrate(80);
            notifyUi();
        }

        private void openAudioInputs() {
            int minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT);
            int buffer = Math.max(minBuffer * 2, SAMPLE_RATE);
            if (AUDIO_MIC.equals(recordAudioMode)
                    || AUDIO_BOTH.equals(recordAudioMode)) {
                int source = AUDIO_BOTH.equals(recordAudioMode)
                    ? MediaRecorder.AudioSource.VOICE_COMMUNICATION
                    : MediaRecorder.AudioSource.MIC;
                micRecord = new AudioRecord(source, SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, buffer);
                if (micRecord.getState()
                        == AudioRecord.STATE_INITIALIZED) {
                    if (AcousticEchoCanceler.isAvailable()) {
                        echoCanceler = AcousticEchoCanceler.create(
                            micRecord.getAudioSessionId());
                        if (echoCanceler != null) {
                            echoCanceler.setEnabled(true);
                        }
                    }
                    micRecord.startRecording();
                } else {
                    micRecord.release();
                    micRecord = null;
                }
            }
            if ((AUDIO_INTERNAL.equals(recordAudioMode)
                    || AUDIO_BOTH.equals(recordAudioMode))
                    && Build.VERSION.SDK_INT >= 29) {
                try {
                    AudioPlaybackCaptureConfiguration config =
                        new AudioPlaybackCaptureConfiguration
                            .Builder(projection)
                            .addMatchingUsage(
                                AudioAttributes.USAGE_MEDIA)
                            .addMatchingUsage(
                                AudioAttributes.USAGE_GAME)
                            .addMatchingUsage(
                                AudioAttributes.USAGE_UNKNOWN)
                            .build();
                    AudioFormat format = new AudioFormat.Builder()
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(
                            AudioFormat.CHANNEL_IN_STEREO)
                        .setEncoding(
                            AudioFormat.ENCODING_PCM_16BIT)
                        .build();
                    internalRecord = new AudioRecord.Builder()
                        .setAudioFormat(format)
                        .setBufferSizeInBytes(buffer * 2)
                        .setAudioPlaybackCaptureConfig(config)
                        .build();
                    if (internalRecord.getState()
                            == AudioRecord.STATE_INITIALIZED) {
                        internalRecord.startRecording();
                    } else {
                        internalRecord.release();
                        internalRecord = null;
                    }
                } catch (Exception e) {
                    internalRecord = null;
                }
            }
        }

        /** Mix microphone and internal PCM at their own levels
         *  into the AAC encoder. Paused audio is read and
         *  discarded, so paused time leaves no gap. */
        private void runAudio() {
            int micLevel = prefs(this).getInt("mic_level", 100);
            int internalLevel = prefs(this).getInt(
                "internal_level", 100);
            short[] micBuf = new short[1024];
            short[] internalBuf = new short[2048];
            short[] mixed = new short[1024];
            long samplesWritten = 0;
            try {
                while (!stopping) {
                    int frames = 0;
                    if (micRecord != null) {
                        int read = micRecord.read(micBuf, 0,
                            micBuf.length);
                        if (read > 0) frames = read;
                    }
                    if (internalRecord != null) {
                        int read = internalRecord.read(internalBuf,
                            0, internalBuf.length);
                        if (read > 0) {
                            frames = Math.max(frames, read / 2);
                        }
                    }
                    if (frames == 0) {
                        // Silence keeps the audio clock honest
                        // when a source gives nothing.
                        frames = 1024;
                        java.util.Arrays.fill(micBuf, (short) 0);
                        java.util.Arrays.fill(internalBuf,
                            (short) 0);
                        Thread.sleep(20);
                    }
                    if (paused) continue;
                    for (int i = 0; i < frames; i++) {
                        int value = 0;
                        if (micRecord != null) {
                            value += micBuf[i] * micLevel / 100;
                        }
                        if (internalRecord != null) {
                            int stereo = (internalBuf[i * 2]
                                + internalBuf[i * 2 + 1]) / 2;
                            value += stereo * internalLevel / 100;
                        }
                        mixed[i] = (short) Math.max(-32768,
                            Math.min(32767, value));
                    }
                    long ptsUs = samplesWritten * 1_000_000L
                        / SAMPLE_RATE;
                    feedAudio(mixed, frames, ptsUs);
                    samplesWritten += frames;
                    drainAudio(false);
                }
            } catch (Exception e) {
                android.util.Log.e("BCW-REC", "audio", e);
            } finally {
                try {
                    int index = audioEncoder.dequeueInputBuffer(
                        10000);
                    if (index >= 0) {
                        audioEncoder.queueInputBuffer(index, 0, 0,
                            samplesWritten * 1_000_000L
                                / SAMPLE_RATE,
                            MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                    }
                } catch (Exception ignored) {}
                drainAudio(true);
                audioDone = true;
                maybeFinishMuxer();
            }
        }

        private void feedAudio(short[] pcm, int frames, long ptsUs) {
            ByteBuffer bytes = ByteBuffer.allocate(frames * 2);
            bytes.order(java.nio.ByteOrder.LITTLE_ENDIAN);
            for (int i = 0; i < frames; i++) bytes.putShort(pcm[i]);
            bytes.flip();
            int index = audioEncoder.dequeueInputBuffer(10000);
            if (index < 0) return;
            ByteBuffer input = audioEncoder.getInputBuffer(index);
            input.clear();
            input.put(bytes);
            audioEncoder.queueInputBuffer(index, 0, frames * 2,
                ptsUs, 0);
        }

        private void drainAudio(boolean endOfStream) {
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            while (true) {
                int index = audioEncoder.dequeueOutputBuffer(info,
                    endOfStream ? 10000 : 0);
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    synchronized (this) {
                        audioTrack = muxer.addTrack(
                            audioEncoder.getOutputFormat());
                        maybeStartMuxer();
                    }
                } else if (index >= 0) {
                    ByteBuffer buffer =
                        audioEncoder.getOutputBuffer(index);
                    if (info.size > 0 && (info.flags
                            & MediaCodec.BUFFER_FLAG_CODEC_CONFIG)
                            == 0) {
                        writeSample(false, buffer, info);
                    }
                    audioEncoder.releaseOutputBuffer(index, false);
                    if ((info.flags
                            & MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            != 0) {
                        return;
                    }
                } else {
                    return;
                }
            }
        }

        private void drainVideo() {
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            try {
                while (true) {
                    int index = videoEncoder.dequeueOutputBuffer(
                        info, 10000);
                    if (index
                            == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        synchronized (this) {
                            videoTrack = muxer.addTrack(
                                videoEncoder.getOutputFormat());
                            maybeStartMuxer();
                        }
                    } else if (index >= 0) {
                        ByteBuffer buffer =
                            videoEncoder.getOutputBuffer(index);
                        boolean eos = (info.flags
                            & MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            != 0;
                        if (info.size > 0 && !paused && (info.flags
                                & MediaCodec.BUFFER_FLAG_CODEC_CONFIG)
                                == 0) {
                            if (firstVideoRawUs < 0) {
                                firstVideoRawUs =
                                    info.presentationTimeUs;
                                firstVideoOffsetUs = elapsedMs()
                                    * 1000L;
                            }
                            long pts = info.presentationTimeUs
                                - firstVideoRawUs
                                + firstVideoOffsetUs - pausedTotalUs;
                            if (pts <= lastVideoPtsUs) {
                                pts = lastVideoPtsUs + 1000;
                            }
                            lastVideoPtsUs = pts;
                            MediaCodec.BufferInfo adjusted =
                                new MediaCodec.BufferInfo();
                            adjusted.set(info.offset, info.size, pts,
                                info.flags);
                            writeSample(true, buffer, adjusted);
                        }
                        videoEncoder.releaseOutputBuffer(index,
                            false);
                        if (eos) break;
                    } else if (stopping
                            && virtualDisplay == null) {
                        break;
                    }
                }
            } catch (Exception e) {
                android.util.Log.e("BCW-REC", "video", e);
            } finally {
                maybeFinishMuxer();
            }
        }

        private void writeSample(boolean video, ByteBuffer buffer,
                MediaCodec.BufferInfo info) {
            synchronized (this) {
                if (!muxerStarted) {
                    byte[] copy = new byte[info.size];
                    ByteBuffer dup = buffer.duplicate();
                    dup.position(info.offset);
                    dup.limit(info.offset + info.size);
                    dup.get(copy);
                    MediaCodec.BufferInfo saved =
                        new MediaCodec.BufferInfo();
                    saved.set(0, info.size, info.presentationTimeUs,
                        info.flags);
                    if (pendingSamples.size() < 600) {
                        pendingSamples.add(new Object[]{
                            video, copy, saved});
                    }
                    return;
                }
                int track = video ? videoTrack : audioTrack;
                if (track >= 0) {
                    buffer.position(info.offset);
                    buffer.limit(info.offset + info.size);
                    muxer.writeSampleData(track, buffer, info);
                }
            }
        }

        private void maybeStartMuxer() {
            boolean needsAudio = !AUDIO_NONE.equals(recordAudioMode);
            if (muxerStarted || videoTrack < 0
                    || (needsAudio && audioTrack < 0)) {
                return;
            }
            muxer.start();
            muxerStarted = true;
            for (Object[] pending : pendingSamples) {
                boolean video = (Boolean) pending[0];
                byte[] data = (byte[]) pending[1];
                MediaCodec.BufferInfo info =
                    (MediaCodec.BufferInfo) pending[2];
                int track = video ? videoTrack : audioTrack;
                if (track >= 0) {
                    muxer.writeSampleData(track,
                        ByteBuffer.wrap(data), info);
                }
            }
            pendingSamples.clear();
        }

        private synchronized void maybeFinishMuxer() {
            if (!stopping || !audioDone) return;
            if (videoThread != null && videoThread.isAlive()
                    && Thread.currentThread() != videoThread) {
                return;
            }
            finishStop();
        }

        private void stopRecording() {
            if (!recording || stopping) {
                if (!recording) stopSelf();
                return;
            }
            stopping = true;
            accumulatedMs = elapsedMs();
            recording = false;
            paused = false;
            unregisterStopHelpers();
            if (virtualDisplay != null) {
                virtualDisplay.release();
                virtualDisplay = null;
            }
            try {
                videoEncoder.signalEndOfInputStream();
            } catch (Exception ignored) {}
            // Audio thread sees stopping, ends its stream, and
            // the last drain finishes the file. Safety net if a
            // thread is stuck:
            new Handler(Looper.getMainLooper()).postDelayed(
                new Runnable() {
                    public void run() {
                        synchronized (RecorderService.this) {
                            if (muxer != null) finishStop();
                        }
                    }
                }, 4000);
            notifyUi();
        }

        /** Runs once: close muxer, publish file, report. */
        private synchronized void finishStop() {
            if (muxer == null) return;
            MediaMuxer doneMuxer = muxer;
            muxer = null;
            boolean ok = muxerStarted;
            try {
                if (muxerStarted) doneMuxer.stop();
            } catch (Exception e) {
                ok = false;
            }
            try { doneMuxer.release(); } catch (Exception ignored) {}
            muxerStarted = false;
            releaseCodecs();
            if (projection != null) {
                try { projection.stop(); } catch (Exception ignored) {}
                projection = null;
            }
            if (outputFd != null) {
                try { outputFd.close(); } catch (Exception ignored) {}
                outputFd = null;
            }
            if (ok && tempFile != null && created != null) {
                try {
                    java.io.OutputStream out = getContentResolver()
                        .openOutputStream(created.uri);
                    java.io.InputStream in =
                        new FileInputStream(tempFile);
                    byte[] buf = new byte[64 * 1024];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    out.close();
                    in.close();
                } catch (Exception e) {
                    ok = false;
                }
            }
            if (tempFile != null) {
                tempFile.delete();
                tempFile = null;
            }
            if (created != null) {
                if (ok) {
                    BcwFolders.finishFile(this, created);
                    lastSavedName = created.name;
                    lastSavedUri = created.uri;
                    lastError = null;
                    saveMarkers(created.name);
                } else {
                    BcwFolders.discardFile(this, created);
                    lastError = "The recording could not be saved. "
                        + "Storage may be full, or the recording "
                        + "was too short.";
                }
                created = null;
            }
            stopping = false;
            showFinishedNotification(ok);
            vibrate(160);
            stopForeground(true);
            stopSelf();
            notifyUi();
        }

        private void saveMarkers(String recordingName) {
            List<Long> copy;
            synchronized (markersMs) {
                copy = new ArrayList<Long>(markersMs);
            }
            if (copy.isEmpty()) return;
            StringBuilder text = new StringBuilder();
            text.append("Markers for ").append(recordingName)
                .append("\n");
            for (int i = 0; i < copy.size(); i++) {
                text.append("Marker ").append(i + 1).append(", ")
                    .append(timeLine(copy.get(i))).append("\n");
            }
            try {
                String base = recordingName.endsWith(".mp4")
                    ? recordingName.substring(0,
                        recordingName.length() - 4)
                    : recordingName;
                BcwFolders.copyToFolder(this,
                    BcwFolders.SCREEN_RECORDINGS,
                    base + " markers.txt", "text/plain",
                    new ByteArrayInputStream(
                        text.toString().getBytes("UTF-8")));
            } catch (Exception ignored) {}
        }

        private void releaseCodecs() {
            if (micRecord != null) {
                try { micRecord.stop(); } catch (Exception ignored) {}
                micRecord.release();
                micRecord = null;
            }
            if (internalRecord != null) {
                try { internalRecord.stop(); }
                catch (Exception ignored) {}
                internalRecord.release();
                internalRecord = null;
            }
            if (echoCanceler != null) {
                echoCanceler.release();
                echoCanceler = null;
            }
            if (videoEncoder != null) {
                try { videoEncoder.stop(); } catch (Exception ignored) {}
                videoEncoder.release();
                videoEncoder = null;
            }
            if (audioEncoder != null) {
                try { audioEncoder.stop(); } catch (Exception ignored) {}
                audioEncoder.release();
                audioEncoder = null;
            }
        }

        private void failStart(String message) {
            recording = false;
            paused = false;
            stopping = false;
            lastError = message;
            if (virtualDisplay != null) {
                virtualDisplay.release();
                virtualDisplay = null;
            }
            releaseCodecs();
            if (muxer != null) {
                try { muxer.release(); } catch (Exception ignored) {}
                muxer = null;
            }
            if (created != null) {
                BcwFolders.discardFile(this, created);
                created = null;
            }
            if (projection != null) {
                try { projection.stop(); } catch (Exception ignored) {}
                projection = null;
            }
            stopForeground(true);
            stopSelf();
            notifyUi();
        }

        // Shake and screen-off stop helpers.
        private void registerStopHelpers() {
            if (prefs(this).getBoolean("shake_stop", false)) {
                sensorManager = (SensorManager)
                    getSystemService(Context.SENSOR_SERVICE);
                Sensor accel = sensorManager == null ? null
                    : sensorManager.getDefaultSensor(
                        Sensor.TYPE_ACCELEROMETER);
                if (accel != null) {
                    sensorManager.registerListener(this, accel,
                        SensorManager.SENSOR_DELAY_GAME);
                }
            }
            if (prefs(this).getBoolean("screen_off_stop", false)) {
                screenOffReceiver = new BroadcastReceiver() {
                    @Override public void onReceive(Context ctx,
                            Intent intent) {
                        if (Intent.ACTION_SCREEN_OFF.equals(
                                intent.getAction())) {
                            stopRecording();
                        }
                    }
                };
                registerReceiver(screenOffReceiver,
                    new IntentFilter(Intent.ACTION_SCREEN_OFF));
            }
        }

        private void unregisterStopHelpers() {
            if (sensorManager != null) {
                sensorManager.unregisterListener(this);
                sensorManager = null;
            }
            if (screenOffReceiver != null) {
                try { unregisterReceiver(screenOffReceiver); }
                catch (Exception ignored) {}
                screenOffReceiver = null;
            }
        }

        @Override public void onSensorChanged(SensorEvent event) {
            if (!recording || elapsedMs() < 2000) return;
            float x = event.values[0];
            float y = event.values[1];
            float z = event.values[2];
            double force = Math.sqrt(x * x + y * y + z * z);
            long now = SystemClock.elapsedRealtime();
            if (force > 28 && now - lastShakeMs > 1500) {
                lastShakeMs = now;
                stopRecording();
            }
        }

        @Override public void onAccuracyChanged(Sensor sensor,
                int accuracy) {}

        private void vibrate(long ms) {
            try {
                Vibrator vibrator = (Vibrator)
                    getSystemService(Context.VIBRATOR_SERVICE);
                if (vibrator != null) vibrator.vibrate(ms);
            } catch (Exception ignored) {}
        }

        private PendingIntent actionIntent(String action, int code) {
            Intent intent = new Intent(this, RecorderService.class);
            intent.setAction(action);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 23) {
                flags |= PendingIntent.FLAG_IMMUTABLE;
            }
            return PendingIntent.getService(this, code, intent, flags);
        }

        private void showNotification() {
            NotificationManager nm = (NotificationManager)
                getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null && Build.VERSION.SDK_INT >= 26) {
                NotificationChannel channel = new NotificationChannel(
                    CHANNEL, "Screen recording",
                    NotificationManager.IMPORTANCE_LOW);
                channel.setDescription("Shown while BCW is "
                    + "recording your screen, with Stop, Pause "
                    + "and Marker buttons.");
                nm.createNotificationChannel(channel);
            }
            Intent open = new Intent(this, MainActivity.class);
            open.putExtra(EXTRA_OPEN, true);
            open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP
                | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            int piFlags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 23) {
                piFlags |= PendingIntent.FLAG_IMMUTABLE;
            }
            PendingIntent content = PendingIntent.getActivity(
                this, 0, open, piFlags);
            Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
            builder.setContentTitle(paused
                    ? "BCW screen recording paused"
                    : "BCW screen recording")
                .setContentText("Tap to open BCW Screen Recorder. "
                    + "Use Stop here to finish and save.")
                .setSmallIcon(android.R.drawable.presence_video_online)
                .setContentIntent(content)
                .setOngoing(true)
                .setUsesChronometer(true)
                .setWhen(System.currentTimeMillis() - elapsedMs());
            builder.addAction(android.R.drawable.ic_media_pause,
                paused ? "Resume" : "Pause",
                actionIntent(paused ? ACTION_RESUME : ACTION_PAUSE,
                    1));
            builder.addAction(android.R.drawable.ic_menu_edit,
                "Add marker", actionIntent(ACTION_MARKER, 2));
            builder.addAction(android.R.drawable.ic_media_ff,
                "Stop and save", actionIntent(ACTION_STOP, 3));
            Notification notification = builder.build();
            boolean needsMic = AUDIO_MIC.equals(recordAudioMode)
                || AUDIO_BOTH.equals(recordAudioMode);
            try {
                if (Build.VERSION.SDK_INT >= 29) {
                    int type = ServiceInfo
                        .FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION;
                    if (needsMic) {
                        type |= ServiceInfo
                            .FOREGROUND_SERVICE_TYPE_MICROPHONE;
                    }
                    startForeground(NOTIFICATION_ID, notification,
                        type);
                } else {
                    startForeground(NOTIFICATION_ID, notification);
                }
            } catch (Exception e) {
                // Still try plain foreground; recording code
                // reports honestly if Android refuses.
                try {
                    startForeground(NOTIFICATION_ID, notification);
                } catch (Exception ignored) {}
            }
        }

        private void showFinishedNotification(boolean ok) {
            NotificationManager nm = (NotificationManager)
                getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            Intent open = new Intent(this, MainActivity.class);
            open.putExtra(EXTRA_OPEN, true);
            open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP
                | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            int piFlags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 23) {
                piFlags |= PendingIntent.FLAG_IMMUTABLE;
            }
            Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
            builder.setContentTitle(ok
                    ? "Screen recording saved"
                    : "Screen recording not saved")
                .setContentText(ok
                    ? lastSavedName + ", length "
                        + timeLine(accumulatedMs) + ". Tap to open "
                        + "in BCW, or find it in Movies, then "
                        + "BCW Tools Pro, then Screen Recordings."
                    : "The recording could not be saved.")
                .setSmallIcon(android.R.drawable.presence_video_online)
                .setContentIntent(PendingIntent.getActivity(
                    this, 4, open, piFlags))
                .setAutoCancel(true);
            try {
                nm.notify(NOTIFICATION_ID + 1, builder.build());
            } catch (Exception ignored) {}
        }

        @Override public void onDestroy() {
            unregisterStopHelpers();
            super.onDestroy();
        }
    }
}
