package __PACKAGE__;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import java.util.ArrayList;
import java.util.List;

/**
 * BCW Live Studio screens: a mobile OBS-like studio built
 * screen-reader-first. Every visual property is a named numeric
 * or preset control (position presets, X/Y/width/height percent,
 * crop percent, opacity, rotation, exact volumes with plus/minus
 * step buttons), scenes switch with one tap.
 *
 * Navigation (owner order 2026-12-26): setup home offers
 * Prepare stream step by step (Destination, Scene/sources,
 * Audio, Guests when enabled, Check/Go live; Previous/Next
 * fixed at the bottom, step restored) plus Search Live Studio
 * and direct categories, never a forced wizard. While live, a
 * short Live now screen keeps Hold to talk / Mic / Scenes and
 * Volume / Guests-or-Mixer / More fixed at the bottom; Stop
 * live is at the top of Live now and first in More. Source edit, Mixer, Guests
 * and Settings are hubs with section screens.
 *
 * Entry point for the parent integration:
 *   LiveStudio.screen(act)  -> Ui.Screen to navShowScreen(...)
 *   LiveStudio.FEATURE_KEY  -> feature-control key; default
 *     Hidden for ordinary members, Owner+Admin test first,
 *     For testers Off initially (owner order 2026-12-25).
 *   LiveStudio.onActivityResult(...) and
 *   LiveStudio.onRequestPermissionsResult(...) must be forwarded
 *   from MainActivity (request codes 24101-24110).
 * See shell/LIVE-STUDIO-INTEGRATION.md for manifest entries.
 */
public final class LiveStudio {

    private LiveStudio() {}

    public static final String FEATURE_KEY = "live-studio";
    public static final String FEATURE_LABEL = "BCW Live Studio";

    static final int REQ_IMAGE = 24101;
    static final int REQ_VIDEO = 24102;
    static final int REQ_AUDIO = 24103;
    static final int REQ_IMPORT = 24104;
    static final int REQ_SCREEN = 24105;
    static final int REQ_INTERNAL = 24106;
    static final int REQ_SHOW_SCREEN = 24107;
    static final int REQ_PERMISSIONS = 24110;

    private static String pendingSourceId;
    private static String pendingSceneId;
    private static final Handler mainHandler =
        new Handler(Looper.getMainLooper());

    // Undo/redo of scene/source edits (in-memory snapshots).
    private static final List<String> undoStack =
        new ArrayList<String>();
    private static final List<String> redoStack =
        new ArrayList<String>();

    private static LiveStudioStore.State state(MainActivity act) {
        LiveStudioStore.State st = LiveStudioStore.load(act);
        LiveStudioEngine.get(act).updateState(st);
        return st;
    }

    private static void save(MainActivity act) {
        LiveStudioStore.State st = LiveStudioStore.load(act);
        LiveStudioStore.save(act, st);
        LiveStudioEngine.get(act).updateState(st);
    }

    private static void pushUndo(MainActivity act) {
        try {
            undoStack.add(LiveStudioStore.load(act).toJson()
                .toString());
            if (undoStack.size() > 30) undoStack.remove(0);
            redoStack.clear();
        } catch (Exception ignored) {}
    }

    private static boolean applySnapshot(MainActivity act,
            String json) {
        try {
            LiveStudioStore.State st = LiveStudioStore.State
                .fromJson(new org.json.JSONObject(json));
            LiveStudioStore.save(act, st);
            LiveStudioEngine.get(act).updateState(st);
            LiveStudioEngine.get(act).sourcesChanged();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    // Restored Prepare-stream step (owner order 2026-12-26):
    // leaving Prepare for a category screen and coming Back
    // returns to the same step object in the nav stack, and
    // leaving Live Studio and returning resumes this step.
    // In-memory only; no stored state or feature state changes.
    private static int prepareStep = 0;
    private static android.widget.TextView prepareStepHeading;

    private static boolean guestsEnabled(MainActivity act) {
        return FeatureStates.isOn(act,
            FeatureStates.LIVE_STUDIO_GUESTS);
    }

    /** Guests entry with the existing feature-state behaviour:
     *  On opens Guests, Coming soon explains, Hidden shows
     *  nothing. Navigation redesign must not change this. */
    private static void addGuestsButton(final MainActivity act,
            final Ui.Screen screen) {
        if (guestsEnabled(act)) {
            screen.button(
                "Guests: invite people into your stream",
                new Ui.Action() {
                    public void run() {
                        act.navShowScreen(guestsScreen(act));
                    }
                });
        } else if (!FeatureStates.isHidden(act,
                FeatureStates.LIVE_STUDIO_GUESTS)) {
            screen.button("Guests, coming soon",
                new Ui.Action() {
                    public void run() {
                        screen.ok(FeatureStates
                            .comingSoonNotice("Guests"));
                    }
                });
        }
    }

    /** Direct categories, always available without the wizard:
     *  Scenes/sources, Audio mixer, Destinations, Guests,
     *  Recording/health, Settings. Used by setup home and More. */
    private static void categoryButtons(final MainActivity act,
            final Ui.Screen screen) {
        screen.button("Scenes and sources", new Ui.Action() {
            public void run() {
                act.navShowScreen(scenesSourcesScreen(act));
            }
        });
        screen.button("Audio mixer", new Ui.Action() {
            public void run() {
                act.navShowScreen(mixerScreen(act));
            }
        });
        screen.button("Destinations: "
                + destinationsSummary(state(act)),
            new Ui.Action() {
                public void run() {
                    act.navShowScreen(destinationsScreen(act));
                }
            });
        addGuestsButton(act, screen);
        screen.button("Recording and health", new Ui.Action() {
            public void run() {
                act.navShowScreen(recordingHealthScreen(act));
            }
        });
        screen.button("Settings", new Ui.Action() {
            public void run() {
                act.navShowScreen(settingsScreen(act));
            }
        });
    }

    private static void addSearchButton(final MainActivity act,
            Ui.Screen screen) {
        screen.button("Search Live Studio", new Ui.Action() {
            public void run() {
                act.navShowScreen(searchScreen(act));
            }
        });
    }

    /** Preview picture (when on), spoken status and phone-load
     *  warning, exactly as before, shared by setup and Live now. */
    private static void addPreviewAndStatus(
            final MainActivity act, Ui.Screen screen,
            LiveStudioStore.State st) {
        addPreview(act, screen, st);
        addStatusLine(act, screen);
        String warning = LiveStudioDevice.loadWarning(st,
            LiveStudioDevice.probe(act));
        if (warning != null) screen.line(warning);
    }

    private static void addPreview(
            final MainActivity act, Ui.Screen screen,
            LiveStudioStore.State st) {
        final LiveStudioEngine engine = LiveStudioEngine.get(act);
        screen.subheading("Preview and status");
        final LiveStudioStore.Settings s = st.settings;
        if (s.previewOn) {
            SurfaceView preview = new SurfaceView(act);
            preview.setContentDescription(
                "Live preview picture. Viewers see exactly this "
                + "picture, never these controls.");
            int screenW = act.getResources().getDisplayMetrics()
                .widthPixels - Ui.dp(act, 40);
            int previewH = screenW * s.height
                / Math.max(1, s.width);
            preview.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, previewH));
            preview.getHolder().addCallback(
                new SurfaceHolder.Callback() {
                    public void surfaceCreated(
                            SurfaceHolder holder) {
                        engine.setPreviewSurface(
                            holder.getSurface(),
                            holder.getSurfaceFrame().width(),
                            holder.getSurfaceFrame().height());
                        engine.setPreviewWanted(true);
                    }
                    public void surfaceChanged(
                            SurfaceHolder holder, int format,
                            int width, int height) {
                        engine.setPreviewSurface(
                            holder.getSurface(), width, height);
                    }
                    public void surfaceDestroyed(
                            SurfaceHolder holder) {
                        engine.setPreviewSurface(null, 0, 0);
                        if (!engine.isLive()
                                && !engine.isRecording()) {
                            engine.setPreviewWanted(false);
                        }
                    }
                });
            screen.add(preview);
        } else {
            screen.line("Preview is off to save battery. "
                + "Turn it on in Settings.");
            if (!engine.isLive() && !engine.isRecording()) {
                engine.setPreviewWanted(false);
            }
        }
    }

    private static Button micButton(final MainActivity act,
            final Ui.Screen screen,
            final LiveStudioStore.Settings s,
            final java.util.concurrent.Callable<Ui.Screen>
                rebuild) {
        Button btn = screen.button(micLabel(s), new Ui.Action() {
            public void run() {
                s.micMuted = !s.micMuted;
                save(act);
                screen.ok(s.micMuted
                    ? "Microphone muted."
                    : "Microphone open.");
                try {
                    act.replaceCurrentPreservingFocus(
                        rebuild.call());
                } catch (Exception ignored) {}
            }
        });
        Ui.setStableKey(btn, "live-studio-mic");
        return btn;
    }

    private static void recordingButton(final MainActivity act,
            final Ui.Screen screen,
            final java.util.concurrent.Callable<Ui.Screen>
                rebuild) {
        final LiveStudioEngine engine = LiveStudioEngine.get(act);
        screen.line("Recording saves exactly what viewers see "
            + "and hear: the scene, sources and mixer sound. "
            + "It does not record these control screens or "
            + "sounds outside the stream mixer.");
        if (!engine.isLive() && !engine.isRecording()) {
            // Before live: arm only. Nothing records in
            // preview; recording starts exactly at Go live.
            final boolean armed = engine.isRecordArmed();
            screen.button("Record this live, "
                    + (armed ? "On" : "Off")
                    + ". Recording starts when live starts",
                new Ui.Action() {
                public void run() {
                    if (!armed
                            && !ensurePermissions(act, screen)) {
                        return;
                    }
                    engine.setRecordArmed(!armed);
                    act.announceCurrent(!armed
                        ? "Recording is on for this live. It will "
                            + "start exactly when live starts, "
                            + "not before."
                        : "Recording is off for this live.");
                    try {
                        act.replaceCurrentPreservingFocus(
                            rebuild.call());
                    } catch (Exception ignored) {}
                }
            });
        } else if (!engine.isRecording()) {
            screen.button("Start recording from now",
                new Ui.Action() {
                public void run() {
                    if (!ensurePermissions(act, screen)) return;
                    String err = engine.startRecording();
                    if (err != null) screen.err(err);
                    else {
                        try {
                            act.replaceCurrentPreservingFocus(
                                rebuild.call());
                        } catch (Exception ignored) {}
                    }
                }
            });
        } else {
            screen.button("Stop recording and save",
                new Ui.Action() {
                public void run() {
                    engine.stopRecording();
                    try {
                        act.replaceCurrentPreservingFocus(
                            rebuild.call());
                    } catch (Exception ignored) {}
                }
            });
        }
    }


    // --------------------------------- stop / hide / comments
    private static void confirmStopLive(final MainActivity act,
            final Ui.Screen screen) {
        Ui.confirm(act,
            "Stop the live stream for all destinations?",
            new Ui.Action() {
                public void run() {
                    commentsOpen = false;
                    LiveStudioService.hideFloating(act);
                    LiveStudioEngine.get(act).stopLive();
                    act.replaceCurrentPreservingFocus(
                        screen(act));
                }
            });
    }

    /** Hide/background (owner mandatory): the stream keeps
     *  running in the foreground service, the phone is usable
     *  elsewhere, the notification shade returns to the full
     *  interface, and one top floating line (Hold/Mute/Screen/
     *  Comments/Stop/Open, essential only)
     *  stays over other apps when Android overlay permission
     *  has been granted. Without that grant Hide still works;
     *  only the floating line is missing, and we say so. */
    private static void hideLive(final MainActivity act,
            final Ui.Screen screen) {
        final boolean canFloat = LiveStudioService.canFloat(act);
        Ui.confirm(act,
            "Hide Live Studio and keep streaming in the "
            + "background? You can use the phone elsewhere. "
            + "Return any time from the BCW Live Studio "
            + "notification in the shade."
            + (canFloat
                ? " One top floating line will stay on "
                    + "screen: Hold, Mute, Screen, Comments, "
                    + "Stop and Open. Comments returns here "
                    + "with the comments open inside the live "
                    + "screen, so you can read them while the "
                    + "rest of the phone stays usable."
                : " Floating controls need Android permission "
                    + "to display over other apps, which is not "
                    + "granted yet, so no floating line will "
                    + "show. The notification still has Mute "
                    + "and Stop, and tapping it returns here."),
            new Ui.Action() {
                public void run() {
                    if (canFloat) {
                        LiveStudioService.showFloating(act);
                    }
                    screen.ok("Live Studio hidden. The stream "
                        + "keeps running. Return from the "
                        + "notification shade"
                        + (canFloat
                            ? ", or the floating Open button."
                            : "."));
                    act.moveTaskToBack(true);
                }
            });
    }

    private static void allowFloatingButton(
            final MainActivity act, Ui.Screen screen) {
        if (LiveStudioService.canFloat(act)) return;
        screen.button("Allow floating controls over other apps",
            new Ui.Action() {
                public void run() {
                    try {
                        Intent intent = new Intent(
                            android.provider.Settings
                                .ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:"
                                + act.getPackageName()));
                        act.startActivity(intent);
                        screen.info("Android settings opened. "
                            + "Allow display over other apps "
                            + "for BCW, then come back. Hide "
                            + "will then show the top line: "
                            + "Hold, Mute, Screen, Comments, "
                            + "Stop and Open.");
                    } catch (Throwable t) {
                        screen.err("Android overlay settings "
                            + "could not open on this phone. "
                            + "Hide still works through the "
                            + "notification shade.");
                    }
                }
            });
    }

    // Live comments live inside the live screen itself
    // (owner, 2026-12-29 evening): fixed top head, comments
    // scrolling in the middle, fixed bottom Hold and main
    // controls never displaced. There is no separate comments
    // screen, no Refresh button and no Back to live controls:
    // new comments arrive automatically and Back closes the
    // comment box only. State survives leaving/returning
    // during one broadcast; a new broadcast resets it.
    // Oldest at top, newest at the bottom.
    private static final java.util.List<String> commentLines =
        new ArrayList<String>();
    private static final java.util.Set<String> commentIds =
        new java.util.HashSet<String>();
    private static String commentPageToken = "";
    private static String commentBroadcastId = "";
    private static boolean commentsOpen;
    private static Long viewerCount;
    private static boolean pendingCommentsOpen;
    private static boolean commentsLoading;
    private static boolean commentsPollScheduled;
    private static long commentsPollIntervalMs = 8000;
    private static MainActivity liveActRef;
    private static Ui.Screen liveScreenRef;
    private static LinearLayout liveCommentBox;
    private static android.widget.TextView liveCommentCountLine;
    private static android.widget.TextView liveCommentEmptyLine;
    private static android.widget.TextView liveTopLine;

    /** Floating Comments button: return to BCW with the
     *  comments section open inside the live screen. */
    public static void openCommentsOnReturn() {
        pendingCommentsOpen = true;
        commentsOpen = true;
    }

    private static void resetCommentsIfNewBroadcast() {
        String broadcastId =
            LiveStudioYouTube.activeBroadcastId();
        if (!broadcastId.isEmpty()
                && !broadcastId.equals(commentBroadcastId)) {
            commentBroadcastId = broadcastId;
            commentLines.clear();
            commentIds.clear();
            commentPageToken = "";
            viewerCount = null;
        }
    }

    private static String viewerWords() {
        if (LiveStudioYouTube.activeBroadcastId().isEmpty()) {
            return "Viewers and comments need connected "
                + "YouTube. A stream key alone cannot show "
                + "them.";
        }
        if (viewerCount == null) {
            return "Viewers: not known yet.";
        }
        return "Viewers: " + viewerCount + ".";
    }

    /** Open the comments section inside the live screen
     *  (More and Search land here too; no duplicate screen). */
    private static void openComments(final MainActivity act) {
        commentsOpen = true;
        act.replaceCurrentPreservingFocus(screen(act));
        if (!LiveStudioEngine.get(act).isLive()) {
            act.announceCurrent("Comments open inside the "
                + "live screen when you are live with "
                + "connected YouTube. A stream key alone "
                + "cannot read comments or viewers.");
        }
    }

    private static void toggleComments(
            final MainActivity act) {
        commentsOpen = !commentsOpen;
        act.replaceCurrentPreservingFocus(screen(act));
        act.announceCurrent(commentsOpen
            ? "Comments open. New comments appear "
                + "automatically in the middle. Hold to talk "
                + "stays at the bottom. Back closes comments "
                + "only."
            : "Comments closed. Scene controls are in the "
                + "middle. Hold to talk stays at the bottom.");
    }

    /** Poll the existing comments endpoint while the live
     *  screen is current, honouring the server polling
     *  interval as a minimum. Also keeps viewerCount fresh
     *  in the fixed top head while comments are closed. */
    private static void startCommentsPoll(
            final MainActivity act, Ui.Screen screen) {
        liveActRef = act;
        liveScreenRef = screen;
        resetCommentsIfNewBroadcast();
        if (LiveStudioYouTube.activeBroadcastId().isEmpty()) {
            return;
        }
        if (commentsLoading || commentsPollScheduled) return;
        fetchCommentsOnce();
    }

    private static void scheduleCommentsPoll(long delayMs) {
        if (commentsPollScheduled) return;
        commentsPollScheduled = true;
        mainHandler.postDelayed(new Runnable() {
            public void run() {
                commentsPollScheduled = false;
                MainActivity act = liveActRef;
                if (act == null || liveScreenRef == null
                        || !act.isCurrent(liveScreenRef)
                        || !act.isForeground()
                        || !LiveStudioEngine.get(act).isLive()) {
                    return; // next live-screen build restarts
                }
                fetchCommentsOnce();
            }
        }, Math.max(5000, delayMs));
    }

    private static void fetchCommentsOnce() {
        final MainActivity act = liveActRef;
        if (act == null || commentsLoading) return;
        if (LiveStudioYouTube.activeBroadcastId().isEmpty()) {
            return;
        }
        commentsLoading = true;
        LiveStudioYouTube.fetchLiveComments(act,
            commentPageToken,
            new LiveStudioYouTube.CommentsCallback() {
                public void onComments(
                        org.json.JSONObject data) {
                    commentsLoading = false;
                    // viewerCount arrives in the same response
                    // (number, or null when YouTube does not
                    // give one); older responses without the
                    // field leave the last known value alone.
                    try {
                        if (data.has("viewerCount")) {
                            if (data.isNull("viewerCount")) {
                                viewerCount = null;
                            } else {
                                long v = data.optLong(
                                    "viewerCount", -1);
                                viewerCount = v >= 0
                                    ? Long.valueOf(v) : null;
                            }
                        }
                    } catch (Exception ignored) {}
                    String token = ApiClient.s(data,
                        "nextPageToken");
                    if (!token.isEmpty()) {
                        commentPageToken = token;
                    }
                    org.json.JSONArray arr =
                        ApiClient.arr(data, "comments");
                    int added = 0;
                    boolean boxLive = liveCommentBox != null
                        && liveScreenRef != null
                        && act.isCurrent(liveScreenRef);
                    for (int i = 0; i < arr.length(); i++) {
                        org.json.JSONObject c =
                            arr.optJSONObject(i);
                        if (c == null) continue;
                        String id = ApiClient.s(c, "id");
                        if (!id.isEmpty()
                                && !commentIds.add(id)) {
                            continue;
                        }
                        String line = ApiClient.s(c, "author")
                            + ": " + ApiClient.s(c, "message");
                        commentLines.add(line);
                        if (boxLive) {
                            if (liveCommentEmptyLine != null) {
                                liveCommentBox.removeView(
                                    liveCommentEmptyLine);
                                liveCommentEmptyLine = null;
                            }
                            liveCommentBox.addView(
                                Ui.lineText(act, line),
                                Ui.matchWrapParams(act, 6));
                        }
                        added++;
                    }
                    if (liveScreenRef != null
                            && act.isCurrent(liveScreenRef)) {
                        if (liveCommentCountLine != null) {
                            liveCommentCountLine.setText(
                                commentLines.size()
                                + " comments loaded."
                                + (added > 0
                                    ? " " + added
                                        + " new at the bottom."
                                    : ""));
                        }
                        refreshLiveTopLine(act);
                    }
                    commentsPollIntervalMs = Math.max(5000,
                        data.optLong("pollingIntervalMillis",
                            8000));
                    scheduleCommentsPoll(
                        commentsPollIntervalMs);
                }
                public void onError(String message) {
                    commentsLoading = false;
                    if (liveScreenRef != null
                            && act.isCurrent(liveScreenRef)
                            && liveCommentCountLine != null) {
                        liveCommentCountLine.setText(
                            commentLines.size()
                            + " comments loaded. Refreshing "
                            + "automatically; last try failed.");
                    }
                    scheduleCommentsPoll(Math.max(10000,
                        commentsPollIntervalMs));
                }
            });
    }

    /** Middle of the live screen while comments are open. */
    private static void addCommentsSection(
            final MainActivity act, Ui.Screen screen) {
        resetCommentsIfNewBroadcast();
        screen.subheading("Live comments");
        if (LiveStudioYouTube.activeBroadcastId().isEmpty()) {
            liveCommentBox = null;
            liveCommentCountLine = null;
            liveCommentEmptyLine = null;
            screen.line("No connected YouTube live is running, "
                + "so there are no comments or viewer count "
                + "to read here.");
            screen.hint("Live comments and viewers work only "
                + "with a connected YouTube channel. A stream "
                + "key alone cannot read them: YouTube gives "
                + "that access only to the connected channel "
                + "account. Connect YouTube in Destinations, "
                + "go live, then comments appear here "
                + "automatically, oldest at the top and "
                + "newest at the bottom.");
            screen.button("Destinations", new Ui.Action() {
                public void run() {
                    act.navShowScreen(destinationsScreen(act));
                }
            });
            return;
        }
        screen.hint("YouTube live comments, oldest at the "
            + "top, newest at the bottom. New comments are "
            + "added automatically without moving your place; "
            + "no refresh is needed. Back closes comments "
            + "only and never stops the stream.");
        liveCommentCountLine = screen.line(
            commentLines.size() + " comments loaded.");
        liveCommentBox = new LinearLayout(act);
        liveCommentBox.setOrientation(LinearLayout.VERTICAL);
        screen.add(liveCommentBox);
        liveCommentEmptyLine = null;
        for (String line : commentLines) {
            liveCommentBox.addView(Ui.lineText(act, line),
                Ui.matchWrapParams(act, 6));
        }
        if (commentLines.isEmpty()) {
            liveCommentEmptyLine = Ui.lineText(act,
                "No comments yet. They will appear here "
                + "automatically.");
            liveCommentBox.addView(liveCommentEmptyLine,
                Ui.matchWrapParams(act, 6));
        }
    }

    /** Show phone screen in the stream / remove it (returns
     *  the selected scene). Asks Android capture consent when
     *  it has not been granted this session. */
    private static void toggleShowScreen(
            final MainActivity act, final Ui.Screen screen) {
        final LiveStudioEngine engine =
            LiveStudioEngine.get(act);
        if (engine.isPhoneScreenShown()) {
            engine.setPhoneScreenShown(false);
            screen.ok("Phone screen removed. Back to your "
                + "selected scene.");
            act.replaceCurrentPreservingFocus(screen(act));
            return;
        }
        if (!engine.isScreenConsentReady()) {
            screen.info("Android will ask permission to "
                + "capture your screen. Allow it and your "
                + "phone screen will show in the stream. "
                + "Warning: viewers will see everything on "
                + "your screen, including notifications. Turn "
                + "on Do Not Disturb first if you can.");
            MediaProjectionManager mpm =
                (MediaProjectionManager) act.getSystemService(
                    Activity.MEDIA_PROJECTION_SERVICE);
            if (mpm != null) {
                act.startActivityForResult(
                    mpm.createScreenCaptureIntent(),
                    REQ_SHOW_SCREEN);
            }
            return;
        }
        engine.setPhoneScreenShown(true);
        screen.ok("Phone screen showing in the stream. "
            + "Everything on your screen is visible to "
            + "viewers. Remove it any time to return to your "
            + "selected scene.");
        act.replaceCurrentPreservingFocus(screen(act));
    }

    /** Internal audio controls (also in Audio mixer). */
    private static Ui.Screen internalAudioScreen(
            final MainActivity act) {
        final LiveStudioStore.State st = state(act);
        final LiveStudioStore.Settings s = st.settings;
        final LiveStudioEngine engine = LiveStudioEngine.get(act);
        final Ui.Screen screen = new Ui.Screen(act,
            "Internal audio");
        if (!engine.isInternalAudioSupported()) {
            screen.line("Internal audio is not possible on this "
                + "phone. It needs Android 10 or newer.");
            return screen;
        }
        screen.hint("Internal audio sends sound from other apps "
            + "on this phone into your stream. Android asks "
            + "your permission each session. Honest limits: "
            + "only apps that allow capture are heard; many "
            + "music and video apps, calls and some players "
            + "block it, so silence from one app does not mean "
            + "BCW is broken. Your screen reader is normally "
            + "not captured. Mute your microphone and viewers "
            + "hear internal audio only; Hold to talk still "
            + "opens your mic while held and lowers it.");
        screen.line("Internal audio is "
            + (s.internalAudioOn ? "on" : "off")
            + (engine.isInternalAudioRunning()
                ? " and capturing now."
                : s.internalAudioOn
                    ? ". It captures while live or recording, "
                        + "after Android permission."
                    : ".")
            + " Microphone is "
            + (s.micMuted ? "muted, so viewers hear internal "
                + "audio only." : "open."));
        screen.button("Internal audio: "
                + (s.internalAudioOn ? "on" : "off")
                + ". Tap to change", new Ui.Action() {
            public void run() {
                if (s.internalAudioOn) {
                    s.internalAudioOn = false;
                    save(act);
                    engine.refreshInternalAudio();
                    screen.ok("Internal audio off.");
                    act.replaceCurrentPreservingFocus(
                        internalAudioScreen(act));
                    return;
                }
                if (!engine.isScreenConsentReady()) {
                    screen.info("Android will ask permission to "
                        + "capture. Allow it, then internal "
                        + "audio turns on. Nothing is captured "
                        + "until you go live or record.");
                    MediaProjectionManager mpm =
                        (MediaProjectionManager) act
                            .getSystemService(Activity
                                .MEDIA_PROJECTION_SERVICE);
                    if (mpm != null) {
                        act.startActivityForResult(
                            mpm.createScreenCaptureIntent(),
                            REQ_INTERNAL);
                    }
                    return;
                }
                s.internalAudioOn = true;
                save(act);
                engine.refreshInternalAudio();
                screen.ok("Internal audio on. Volume "
                    + s.internalVolume + " percent"
                    + (s.internalMuted ? ", muted." : "."));
                act.replaceCurrentPreservingFocus(
                    internalAudioScreen(act));
            }
        });
        stepper(act, screen, "Internal audio volume", "percent",
            0, 150, 5,
            new IntGetter() {
                public int get() { return s.internalVolume; }
            }, new IntSetter() {
                public void set(int v) { s.internalVolume = v; }
            });
        toggle(act, screen, "Internal audio muted",
            new BoolGetter() {
                public boolean get() { return s.internalMuted; }
            }, new BoolSetter() {
                public void set(boolean v) {
                    s.internalMuted = v;
                }
            }, "Internal audio muted. Your microphone is not "
                + "affected.",
            "Internal audio sound on.");
        return screen;
    }

    /** Background music monitor + spoken status. */
    private static Ui.Screen backgroundMusicScreen(
            final MainActivity act) {
        final LiveStudioStore.State st = state(act);
        final LiveStudioStore.Settings s = st.settings;
        final LiveStudioEngine engine = LiveStudioEngine.get(act);
        final Ui.Screen screen = new Ui.Screen(act,
            "Background music");
        screen.line(engine.backgroundMusicStatus());
        screen.button("Hear background music status",
            new Ui.Action() {
                public void run() {
                    screen.ok(engine.backgroundMusicStatus());
                }
            });
        toggle(act, screen,
            "Hear background music on this phone, monitor",
            new BoolGetter() {
                public boolean get() {
                    return s.bgMusicMonitorOn;
                }
            }, new BoolSetter() {
                public void set(boolean v) {
                    s.bgMusicMonitorOn = v;
                    save(act);
                    engine.refreshBgMonitor();
                }
            }, "Monitor on. You will hear the background "
                + "music on this phone at the volume viewers "
                + "hear. Headphones are best, so your "
                + "microphone does not pick it up again.",
            "Monitor off. Background music still plays in "
                + "the stream; you just do not hear it here.");
        screen.hint("Music normal volume and mute are in "
            + "Audio mixer, "
            + "Volume and microphone. The track, its pause and "
            + "loop are in Sources.");
        screen.button("Audio mixer", new Ui.Action() {
            public void run() {
                act.navShowScreen(mixerScreen(act));
            }
        });
        return screen;
    }

    /** Switch scene and speak the full summary of the new
     *  on-air scene (owner note), keeping focus in place. */
    private static void switchSceneSpoken(
            final MainActivity act, final Ui.Screen screen,
            final String sceneId,
            final java.util.concurrent.Callable<Ui.Screen>
                rebuild) {
        LiveStudioEngine.get(act).switchScene(sceneId);
        save(act);
        try {
            act.replaceCurrentPreservingFocus(rebuild.call());
        } catch (Exception ignored) {}
        act.announceCurrent("On air now. "
            + sceneSummary(act, sceneId));
    }

    // ---------------------------------------------------- entry
    /**
     * Entry: setup home when not live (Prepare stream step by
     * step, Search, direct categories, quick controls), and
     * while live one Live now screen: fixed top head
     * (duration, viewers, Stop, Hide, Comments, Show screen),
     * comments or scene controls scrolling in the middle,
     * and Hold to talk with the main controls fixed at the
     * bottom, never displaced. Stop live is in the fixed top
     * and first in More, always with confirmation.
     */
    public static Ui.Screen screen(final MainActivity act) {
        final LiveStudioStore.State st = state(act);
        final LiveStudioEngine engine = LiveStudioEngine.get(act);
        engine.setDecorView(act.getWindow().getDecorView());
        if (engine.currentSceneId().isEmpty()
                && st.activeScene() != null) {
            engine.switchScene(st.activeScene().id);
        }
        final boolean live = engine.isLive();
        final Ui.Screen screen = new Ui.Screen(act,
            live ? "Live now" : "BCW Live Studio");
        engine.setListener(new LiveStudioEngine.Listener() {
            public void onStatus(String message) {
                if (act.isCurrent(screen)) screen.ok(message);
            }
            public void onError(String message) {
                if (act.isCurrent(screen)) screen.err(message);
            }
            public void onLiveChanged(boolean liveNow,
                                      boolean recording) {
                if (act.isCurrent(screen)) {
                    act.replaceCurrentPreservingFocus(
                        screen(act));
                }
            }
        });
        // Returning here (Back, foreground) after live started
        // or stopped from another Live Studio screen rebuilds
        // setup/Live now to match; unchanged state never
        // rebuilds, so swiping is never disturbed.
        screen.onResume = new Runnable() {
            public void run() {
                if (!act.isCurrent(screen)) return;
                if (engine.isLive() != live) {
                    act.replaceCurrentPreservingFocus(
                        screen(act));
                } else if (live) {
                    // Back from Mixer/Scenes: comments and
                    // viewer count resume updating in place.
                    startCommentsPoll(act, screen);
                    refreshLiveTopLine(act);
                }
            }
        };
        if (live) {
            // Back closes the comment box only; it never
            // stops the stream. With comments closed, Back
            // leaves the live screen as before.
            screen.onBack = new Runnable() {
                public void run() {
                    if (commentsOpen) {
                        commentsOpen = false;
                        act.replaceCurrentPreservingFocus(
                            screen(act));
                        act.announceCurrent("Comments closed. "
                            + "Scene controls are in the "
                            + "middle. The stream is still "
                            + "live.");
                    } else {
                        act.navPop();
                    }
                }
            };
        }
        screen.onHide = new Runnable() {
            public void run() {
                engine.setHoldTalk(false);
                if (!engine.isLive() && !engine.isRecording()) {
                    engine.setPreviewWanted(false);
                }
            }
        };
        if (live && pendingCommentsOpen) {
            pendingCommentsOpen = false;
            commentsOpen = true;
        }
        if (live) buildLiveNow(act, screen, st);
        else buildSetupHome(act, screen, st);
        return screen;
    }

    private static void buildSetupHome(final MainActivity act,
            final Ui.Screen screen, LiveStudioStore.State st) {
        final LiveStudioStore.Settings s = st.settings;
        addPreviewAndStatus(act, screen, st);
        screen.hint("Start simple with your own scene: a "
            + "background colour, your logo picture and music "
            + "if you want them, added in Sources. No camera "
            + "is forced; add one only if you want it. "
            + "Ready-made scenes are only in Templates, under "
            + "Scenes and sources.");

        screen.subheading("Prepare");
        List<String> steps = prepareStepNames(act);
        int step = Math.max(0, Math.min(prepareStep,
            steps.size() - 1));
        screen.button("Prepare stream, step by step"
                + (step > 0
                    ? ". Resume at step " + (step + 1) + " of "
                        + steps.size() + ": " + steps.get(step)
                    : ""),
            new Ui.Action() {
                public void run() {
                    act.navShowScreen(prepareScreen(act));
                }
            });
        screen.hint("Destination, scene and sources, audio"
            + (guestsEnabled(act) ? ", guests" : "")
            + ", then check and go live. Previous and Next "
            + "stay fixed at the bottom. The categories below "
            + "also open directly; the steps are never forced.");
        addSearchButton(act, screen);

        screen.subheading("Categories");
        categoryButtons(act, screen);

        screen.subheading("Quick controls");
        screen.add(holdToTalkButton(act, screen, false));
        screen.hint("Hold to talk: press and hold (with a screen "
            + "reader, double-tap and hold). While held your mic "
            + "is open and music or video sound lowers. Release "
            + "and everything returns to how it was.");
        micButton(act, screen, s,
            new java.util.concurrent.Callable<Ui.Screen>() {
                public Ui.Screen call() { return screen(act); }
            });
        screen.button("Pre-live checklist", new Ui.Action() {
            public void run() {
                act.navShowScreen(checklistScreen(act));
            }
        });
        screen.button("Go live", new Ui.Action() {
            public void run() { confirmGoLive(act, screen); }
        });
        screen.hint("Nothing runs when this studio is closed. "
            + "Camera, microphone and encoding start only for "
            + "preview, live or recording, and stop with them.");
    }

    /** Fixed top head words: duration and viewers first,
     *  then the plain current state, one swipe. */
    private static String liveTopWords(MainActivity act) {
        LiveStudioEngine engine = LiveStudioEngine.get(act);
        return "Live duration "
            + BcwPhone.durationText(liveDurationSeconds(engine))
            + ". " + viewerWords() + " "
            + plainStateWords(act);
    }

    private static void refreshLiveTopLine(MainActivity act) {
        if (liveTopLine != null) {
            String words = liveTopWords(act);
            liveTopLine.setText(words);
            liveTopLine.setContentDescription(words);
        }
    }

    private static Button topBarButton(final MainActivity act,
            String text, String label, String stableKey,
            Ui.Action action) {
        Button btn = Ui.barButton(act, label, action);
        btn.setText(text);
        btn.setContentDescription(label);
        Ui.setStableKey(btn, stableKey);
        return btn;
    }

    /** Live screen (owner, 2026-12-29 evening): fixed top
     *  head with duration, viewers, Stop, Hide, Comments and
     *  Show screen; the middle scrolls (comments when open,
     *  scene-switch and other controls when closed); Hold to
     *  talk and the main controls stay fixed at the bottom
     *  in two rows and are never displaced by comments. */
    private static void buildLiveNow(final MainActivity act,
            final Ui.Screen screen, LiveStudioStore.State st) {
        final LiveStudioStore.Settings s = st.settings;
        final LiveStudioEngine engine = LiveStudioEngine.get(act);
        resetCommentsIfNewBroadcast();

        // ---- fixed top head ----
        LinearLayout top = new LinearLayout(act);
        top.setOrientation(LinearLayout.VERTICAL);
        top.setBackgroundColor(Ui.bgColor(act));
        int pad = Ui.dp(act, 12);
        top.setPadding(pad, Ui.dp(act, 4), pad, Ui.dp(act, 4));
        liveTopLine = Ui.lineText(act, liveTopWords(act));
        liveTopLine.setContentDescription(liveTopWords(act));
        liveTopLine.setAccessibilityLiveRegion(
            View.ACCESSIBILITY_LIVE_REGION_NONE);
        Ui.setStableKey(liveTopLine, "live-studio-top-state");
        top.addView(liveTopLine, Ui.matchWrapParams(act, 2));
        // Duration digits refresh in place once a second,
        // silently, exactly like the status duration line.
        final android.widget.TextView topLine = liveTopLine;
        final Handler tickHandler =
            new Handler(Looper.getMainLooper());
        final Runnable tick = new Runnable() {
            public void run() {
                if (!engine.isLive()
                        || !topLine.isAttachedToWindow()) return;
                if (act.isCurrent(screen)) {
                    String words = liveTopWords(act);
                    topLine.setText(words);
                    topLine.setContentDescription(words);
                }
                tickHandler.postDelayed(this, 1000);
            }
        };
        topLine.addOnAttachStateChangeListener(
            new View.OnAttachStateChangeListener() {
                public void onViewAttachedToWindow(View v) {
                    tickHandler.removeCallbacks(tick);
                    tickHandler.post(tick);
                }
                public void onViewDetachedFromWindow(View v) {
                    tickHandler.removeCallbacks(tick);
                }
            });
        LinearLayout topRow = Ui.barRow(act);
        topRow.addView(topBarButton(act, "Stop", "Stop live",
            "live-studio-stop", new Ui.Action() {
                public void run() {
                    confirmStopLive(act, screen);
                }
            }), Ui.barParams(act, 1f));
        topRow.addView(topBarButton(act, "Hide",
            "Hide Live Studio, keep streaming in the "
                + "background",
            "live-studio-hide", new Ui.Action() {
                public void run() { hideLive(act, screen); }
            }), Ui.barParams(act, 1f));
        topRow.addView(topBarButton(act, "Comments",
            commentsOpen
                ? "Comments open. Tap to close comments and "
                    + "show scene controls"
                : "Comments closed. Tap to open live comments",
            "live-studio-comments", new Ui.Action() {
                public void run() { toggleComments(act); }
            }), Ui.barParams(act, 1.2f));
        boolean showing = engine.isPhoneScreenShown();
        topRow.addView(topBarButton(act,
            showing ? "Remove screen" : "Show screen",
            showing
                ? "Remove phone screen, return to selected "
                    + "scene"
                : "Show phone screen in the stream",
            "live-studio-show-screen", new Ui.Action() {
                public void run() {
                    toggleShowScreen(act, screen);
                }
            }), Ui.barParams(act, 1.2f));
        top.addView(topRow);
        screen.fixedTop = top;

        // ---- scrolling middle ----
        if (commentsOpen) {
            addCommentsSection(act, screen);
        } else {
            liveCommentBox = null;
            liveCommentCountLine = null;
            liveCommentEmptyLine = null;
            addPreview(act, screen, st);
            screen.line("Destinations: "
                + destinationsSummary(st) + ".");
            screen.subheading("Switch scene");
            for (final LiveStudioStore.Scene scene
                    : st.scenes) {
                boolean active = scene.id.equals(
                    engine.currentSceneId());
                Button sceneBtn = screen.button(
                    (active ? "On air scene: " : "Scene: ")
                        + scene.name
                        + (active ? "" : ". Tap to switch"),
                    new Ui.Action() {
                        public void run() {
                            switchSceneSpoken(act, screen,
                                scene.id,
                                new java.util.concurrent
                                    .Callable<Ui.Screen>() {
                                    public Ui.Screen call() {
                                        return screen(act);
                                    }
                                });
                        }
                    });
                Ui.setStableKey(sceneBtn,
                    "live-scene:" + scene.id);
            }
            LiveStudioStore.Scene active = st.sceneById(
                engine.currentSceneId());
            if (active != null) {
                final String sceneId = active.id;
                screen.button("Sources in " + active.name,
                    new Ui.Action() {
                        public void run() {
                            act.navShowScreen(
                                sourcesScreen(act, sceneId));
                        }
                    });
                screen.button("Scene summary, spoken",
                    new Ui.Action() {
                        public void run() {
                            screen.ok(sceneSummary(act,
                                sceneId));
                        }
                    });
            }
            allowFloatingButton(act, screen);
            screen.button("Internal audio: "
                    + (s.internalAudioOn ? "on" : "off"),
                new Ui.Action() {
                    public void run() {
                        act.navShowScreen(
                            internalAudioScreen(act));
                    }
                });
            screen.button("Background music status and monitor",
                new Ui.Action() {
                    public void run() {
                        act.navShowScreen(
                            backgroundMusicScreen(act));
                    }
                });
            screen.hint("Stop, Hide, Comments and Show screen "
                + "are fixed at the top. Hold to talk, "
                + "microphone and scenes are fixed at the "
                + "bottom, with volume, "
                + (guestsEnabled(act) ? "guests" : "mixer")
                + " and More. Opening comments never moves "
                + "them.");
        }

        // ---- fixed bottom ----
        LinearLayout bar = new LinearLayout(act);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setBackgroundColor(Ui.bgColor(act));

        LinearLayout row1 = Ui.barRow(act);
        Button hold = holdToTalkButton(act, screen, true);
        Ui.setStableKey(hold, "live-studio-hold");
        row1.addView(hold, Ui.barParams(act, 1.4f));
        Button mic = Ui.barButton(act, micLabel(s),
            new Ui.Action() {
                public void run() {
                    s.micMuted = !s.micMuted;
                    save(act);
                    screen.ok(s.micMuted
                        ? "Microphone muted."
                        : "Microphone open.");
                    act.replaceCurrentPreservingFocus(
                        screen(act));
                }
            });
        mic.setText(s.micMuted ? "Mic: muted" : "Mic: open");
        mic.setContentDescription(micLabel(s));
        Ui.setStableKey(mic, "live-studio-mic");
        row1.addView(mic, Ui.barParams(act, 1f));
        Button scenes = Ui.barButton(act,
            "Scenes and sources",
            new Ui.Action() {
                public void run() {
                    act.navShowScreen(scenesSourcesScreen(act));
                }
            });
        scenes.setText("Scenes");
        scenes.setContentDescription("Scenes and sources");
        Ui.setStableKey(scenes, "live-studio-scenes");
        row1.addView(scenes, Ui.barParams(act, 1f));
        bar.addView(row1);

        LinearLayout row2 = Ui.barRow(act);
        Button volume = Ui.barButton(act,
            "Volume, master and microphone levels in Audio "
                + "mixer",
            new Ui.Action() {
                public void run() {
                    act.navShowScreen(
                        mixerSectionScreen(act, "volume"));
                }
            });
        volume.setText("Volume");
        volume.setContentDescription(
            "Volume, master and microphone levels in Audio "
                + "mixer");
        Ui.setStableKey(volume, "live-studio-volume");
        row2.addView(volume, Ui.barParams(act, 1f));
        if (guestsEnabled(act)) {
            Button guests = Ui.barButton(act,
                "Guests: invite people into your stream",
                new Ui.Action() {
                    public void run() {
                        act.navShowScreen(guestsScreen(act));
                    }
                });
            guests.setText("Guests");
            guests.setContentDescription(
                "Guests: invite people into your stream");
            Ui.setStableKey(guests, "live-studio-guests");
            row2.addView(guests, Ui.barParams(act, 1f));
        } else {
            Button mixer = Ui.barButton(act, "Audio mixer",
                new Ui.Action() {
                    public void run() {
                        act.navShowScreen(mixerScreen(act));
                    }
                });
            mixer.setText("Mixer");
            mixer.setContentDescription("Audio mixer");
            Ui.setStableKey(mixer, "live-studio-mixer");
            row2.addView(mixer, Ui.barParams(act, 1f));
        }
        Button more = Ui.barButton(act,
            "More Live Studio controls", new Ui.Action() {
                public void run() {
                    act.navShowScreen(moreScreen(act));
                }
            });
        more.setText("More");
        more.setContentDescription("More Live Studio controls");
        Ui.setStableKey(more, "live-studio-more");
        row2.addView(more, Ui.barParams(act, 1f));
        bar.addView(row2);
        screen.bottomBar = bar;

        startCommentsPoll(act, screen);
    }

    /** More: Stop live first while live, then Hide, comments,
     *  internal audio, background music, Search, categories. */
    private static Ui.Screen moreScreen(final MainActivity act) {
        final LiveStudioEngine engine = LiveStudioEngine.get(act);
        final boolean live = engine.isLive();
        final boolean recording = engine.isRecording();
        final Ui.Screen screen = new Ui.Screen(act,
            "More Live Studio controls");
        screen.onResume = new Runnable() {
            public void run() {
                if ((engine.isLive() != live
                        || engine.isRecording() != recording)
                        && act.isCurrent(screen)) {
                    act.replaceCurrentPreservingFocus(
                        moreScreen(act));
                }
            }
        };
        addStatusLine(act, screen);
        if (live) {
            screen.button("Stop live", new Ui.Action() {
                public void run() {
                    confirmStopLive(act, screen);
                }
            });
            screen.button("Hide Live Studio, keep streaming "
                    + "in the background", new Ui.Action() {
                public void run() { hideLive(act, screen); }
            });
            allowFloatingButton(act, screen);
        }
        screen.button("Internal audio", new Ui.Action() {
            public void run() {
                act.navShowScreen(internalAudioScreen(act));
            }
        });
        screen.button("Background music status and monitor",
            new Ui.Action() {
                public void run() {
                    act.navShowScreen(
                        backgroundMusicScreen(act));
                }
            });
        addSearchButton(act, screen);
        screen.subheading("Categories");
        categoryButtons(act, screen);
        screen.subheading("Stream");
        if (!live) {
            screen.button("Pre-live checklist", new Ui.Action() {
                public void run() {
                    act.navShowScreen(checklistScreen(act));
                }
            });
            screen.button("Go live", new Ui.Action() {
                public void run() {
                    confirmGoLive(act, screen);
                }
            });
        }
        return screen;
    }

    /** Recording, snapshot and stream health together. */
    private static Ui.Screen recordingHealthScreen(
            final MainActivity act) {
        final LiveStudioEngine engine = LiveStudioEngine.get(act);
        final Ui.Screen screen = new Ui.Screen(act,
            "Recording and health");
        addStatusLine(act, screen);
        recordingButton(act, screen,
            new java.util.concurrent.Callable<Ui.Screen>() {
                public Ui.Screen call() {
                    return recordingHealthScreen(act);
                }
            });
        screen.button("Take snapshot picture", new Ui.Action() {
            public void run() {
                engine.setPreviewWanted(true);
                engine.takeSnapshot();
            }
        });
        screen.button("Stream health", new Ui.Action() {
            public void run() {
                act.navShowScreen(healthScreen(act));
            }
        });
        screen.hint("Nothing runs when this studio is closed. "
            + "Camera, microphone and encoding start only for "
            + "preview, live or recording, and stop with them.");
        return screen;
    }

    /** Scenes/sources category: quick switch, manage, sources
     *  of the on-air scene, spoken summary and templates. */
    private static Ui.Screen scenesSourcesScreen(
            final MainActivity act) {
        final LiveStudioStore.State st = state(act);
        final LiveStudioEngine engine = LiveStudioEngine.get(act);
        final String builtSceneId = engine.currentSceneId();
        final Ui.Screen screen = new Ui.Screen(act,
            "Scenes and sources");
        screen.onResume = new Runnable() {
            public void run() {
                if (!builtSceneId.equals(
                        engine.currentSceneId())
                        && act.isCurrent(screen)) {
                    act.replaceCurrentPreservingFocus(
                        scenesSourcesScreen(act));
                }
            }
        };
        screen.subheading("Scenes");
        for (final LiveStudioStore.Scene scene : st.scenes) {
            boolean active = scene.id.equals(
                engine.currentSceneId());
            Button sceneBtn = screen.button(
                (active ? "On air scene: " : "Scene: ")
                    + scene.name
                    + (active ? "" : ". Tap to switch"),
                new Ui.Action() {
                    public void run() {
                        switchSceneSpoken(act, screen, scene.id,
                            new java.util.concurrent
                                .Callable<Ui.Screen>() {
                                public Ui.Screen call() {
                                    return scenesSourcesScreen(
                                        act);
                                }
                            });
                    }
                });
            Ui.setStableKey(sceneBtn, "live-scene:" + scene.id);
        }
        screen.button("Manage scenes", new Ui.Action() {
            public void run() {
                act.navShowScreen(scenesScreen(act));
            }
        });
        LiveStudioStore.Scene active = st.sceneById(
            engine.currentSceneId());
        if (active != null) {
            final String sceneId = active.id;
            screen.button("Sources in " + active.name,
                new Ui.Action() {
                    public void run() {
                        act.navShowScreen(
                            sourcesScreen(act, sceneId));
                    }
                });
            screen.button("Scene summary, spoken",
                new Ui.Action() {
                    public void run() {
                        screen.ok(sceneSummary(act, sceneId));
                    }
                });
        }
        screen.button("Templates and ready-made scenes",
            new Ui.Action() {
                public void run() {
                    act.navShowScreen(templatesScreen(act));
                }
            });
        return screen;
    }

    // ------------------------------------------- prepare stream
    private static List<String> prepareStepNames(
            MainActivity act) {
        List<String> steps = new ArrayList<String>();
        steps.add("Destination");
        steps.add("Scene and sources");
        steps.add("Audio");
        if (guestsEnabled(act)) steps.add("Guests");
        steps.add("Check and go live");
        return steps;
    }

    /**
     * Prepare stream, step by step with Previous/Next fixed at
     * the bottom. Each step summarises and opens the same
     * category screens as the direct categories; Back from
     * those returns to this same step. Nothing is forced:
     * setup home categories bypass the wizard entirely.
     */
    private static Ui.Screen prepareScreen(
            final MainActivity act) {
        final LiveStudioStore.State st = state(act);
        final LiveStudioEngine engine = LiveStudioEngine.get(act);
        final List<String> steps = prepareStepNames(act);
        if (prepareStep < 0) prepareStep = 0;
        if (prepareStep > steps.size() - 1) {
            prepareStep = steps.size() - 1;
        }
        final int step = prepareStep;
        final String stepName = steps.get(step);
        final Ui.Screen screen = new Ui.Screen(act,
            "Prepare stream");
        screen.onResume = new Runnable() {
            public void run() {
                if (engine.isLive() && act.isCurrent(screen)) {
                    act.replaceCurrentPreservingFocus(
                        screen(act));
                }
            }
        };
        prepareStepHeading = screen.subheadingStop(
            "Step " + (step + 1) + " of " + steps.size()
                + ": " + stepName);
        addSearchButton(act, screen);

        if ("Destination".equals(stepName)) {
            screen.line("Destinations: "
                + destinationsSummary(st) + ".");
            screen.hint("Switch on the destinations for this "
                + "stream. One Go live starts them all.");
            for (final LiveStudioStore.Destination d
                    : st.destinations) {
                String status = !d.enabled ? "switched off"
                    : (d.ready() ? "ready" : "not ready");
                screen.button(d.name + ", "
                        + (d.isYouTubeConnect()
                            ? "YouTube connected channel"
                            : LiveStudioStore.platformWords(
                                d.platform) + " stream key")
                        + ", " + status,
                    new Ui.Action() {
                        public void run() {
                            act.navShowScreen(
                                destinationEditScreen(act, d.id));
                        }
                    });
            }
            screen.button("Destinations, add or manage",
                new Ui.Action() {
                    public void run() {
                        act.navShowScreen(
                            destinationsScreen(act));
                    }
                });
        } else if ("Scene and sources".equals(stepName)) {
            addStatusLine(act, screen);
            for (final LiveStudioStore.Scene scene : st.scenes) {
                boolean active = scene.id.equals(
                    engine.currentSceneId());
                Button sceneBtn = screen.button((active
                        ? "On air scene: " : "Scene: ")
                        + scene.name
                        + (active ? "" : ". Tap to switch"),
                    new Ui.Action() {
                        public void run() {
                            switchSceneSpoken(act, screen,
                                scene.id,
                                new java.util.concurrent
                                    .Callable<Ui.Screen>() {
                                    public Ui.Screen call() {
                                        return prepareScreen(act);
                                    }
                                });
                        }
                    });
                Ui.setStableKey(sceneBtn,
                    "live-scene:" + scene.id);
            }
            screen.button("Manage scenes", new Ui.Action() {
                public void run() {
                    act.navShowScreen(scenesScreen(act));
                }
            });
            LiveStudioStore.Scene active = st.sceneById(
                engine.currentSceneId());
            if (active != null) {
                final String sceneId = active.id;
                screen.button("Sources in " + active.name,
                    new Ui.Action() {
                        public void run() {
                            act.navShowScreen(
                                sourcesScreen(act, sceneId));
                        }
                    });
                screen.button("Scene summary, spoken",
                    new Ui.Action() {
                        public void run() {
                            screen.ok(
                                sceneSummary(act, sceneId));
                        }
                    });
            }
            screen.button("Templates and ready-made scenes",
                new Ui.Action() {
                    public void run() {
                        act.navShowScreen(templatesScreen(act));
                    }
                });
        } else if ("Audio".equals(stepName)) {
            final LiveStudioStore.Settings s = st.settings;
            screen.add(holdToTalkButton(act, screen, false));
            screen.hint("Hold to talk: press and hold (with a "
                + "screen reader, double-tap and hold). While "
                + "held your mic is open and music or video "
                + "sound lowers. Release and everything returns "
                + "to how it was.");
            micButton(act, screen, s,
                new java.util.concurrent.Callable<Ui.Screen>() {
                    public Ui.Screen call() {
                        return prepareScreen(act);
                    }
                });
            stepper(act, screen, "Master volume", "percent",
                0, 100, 5,
                new IntGetter() {
                    public int get() { return s.masterVolume; }
                }, new IntSetter() {
                    public void set(int v) {
                        s.masterVolume = v;
                    }
                });
            screen.line("Reader mute: "
                + (s.readerMute ? "on" : "off")
                + ". Change it in Audio mixer, Reader mute.");
            screen.button("Audio mixer", new Ui.Action() {
                public void run() {
                    act.navShowScreen(mixerScreen(act));
                }
            });
        } else if ("Guests".equals(stepName)) {
            LiveStudioGuests guests = LiveStudioGuests.get();
            if (guests.isSessionOpen()
                    && guests.isHostMode()) {
                int waiting = 0;
                for (LiveStudioGuests.Guest g
                        : guests.guestList()) {
                    if ("waiting".equals(g.state)) waiting++;
                }
                screen.line("Guest session open. Admitted "
                    + guests.admittedCount() + " of "
                    + guests.maxGuests() + " maximum, "
                    + waiting + " waiting.");
            } else if (guests.isSessionOpen()) {
                screen.line("You are a guest in "
                    + guests.programmeName() + ".");
            } else {
                screen.line("No guest session open yet. Guests "
                    + "are optional; open a session only if "
                    + "people will join this stream.");
            }
            addGuestsButton(act, screen);
        } else {
            // Check and go live.
            addStatusLine(act, screen);
            screen.line("Destinations: "
                + destinationsSummary(st) + ".");
            screen.line("Microphone: "
                + (st.settings.micMuted ? "muted" : "open")
                + ".");
            String warning = LiveStudioDevice.loadWarning(st,
                LiveStudioDevice.probe(act));
            if (warning != null) screen.line(warning);
            screen.button("Pre-live checklist", new Ui.Action() {
                public void run() {
                    act.navShowScreen(checklistScreen(act));
                }
            });
            recordingButton(act, screen,
                new java.util.concurrent.Callable<Ui.Screen>() {
                    public Ui.Screen call() {
                        return prepareScreen(act);
                    }
                });
            screen.button("Go live", new Ui.Action() {
                public void run() {
                    confirmGoLive(act, screen);
                }
            });
        }

        LinearLayout bar = new LinearLayout(act);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setBackgroundColor(Ui.bgColor(act));
        LinearLayout row = Ui.barRow(act);
        Button previous = Ui.barButton(act,
            step > 0
                ? "Previous step, " + steps.get(step - 1)
                : "Previous step, this is the first step",
            new Ui.Action() {
                public void run() {
                    if (step <= 0) {
                        screen.info("This is the first step: "
                            + stepName + ".");
                        return;
                    }
                    prepareStep = step - 1;
                    act.replaceCurrent(prepareScreen(act));
                    Ui.focusForAccessibility(
                        prepareStepHeading, 350);
                }
            });
        previous.setText("Previous");
        previous.setContentDescription(step > 0
            ? "Previous step, " + steps.get(step - 1)
            : "Previous step, this is the first step");
        Ui.setStableKey(previous, "prepare-previous");
        row.addView(previous, Ui.barParams(act, 1f));
        Button next = Ui.barButton(act,
            step < steps.size() - 1
                ? "Next step, " + steps.get(step + 1)
                : "Next step, this is the last step",
            new Ui.Action() {
                public void run() {
                    if (step >= steps.size() - 1) {
                        screen.info("This is the last step: "
                            + stepName + ". Go live is on "
                            + "this screen.");
                        return;
                    }
                    prepareStep = step + 1;
                    act.replaceCurrent(prepareScreen(act));
                    Ui.focusForAccessibility(
                        prepareStepHeading, 350);
                }
            });
        next.setText("Next");
        next.setContentDescription(step < steps.size() - 1
            ? "Next step, " + steps.get(step + 1)
            : "Next step, this is the last step");
        Ui.setStableKey(next, "prepare-next");
        row.addView(next, Ui.barParams(act, 1f));
        bar.addView(row);
        screen.bottomBar = bar;
        return screen;
    }

    // ---------------------------------------------------- search
    private static final class SearchEntry {
        final String label;
        final String keywords;
        final boolean popular;
        final Ui.Action action;
        SearchEntry(String label, String keywords,
                boolean popular, Ui.Action action) {
            this.label = label;
            this.keywords = keywords;
            this.popular = popular;
            this.action = action;
        }
    }

    private static SearchEntry searchEntry(String label,
            String keywords, boolean popular,
            final MainActivity act,
            final java.util.concurrent.Callable<Ui.Screen>
                target) {
        return new SearchEntry(label, keywords, popular,
            new Ui.Action() {
                public void run() {
                    try {
                        act.navShowScreen(target.call());
                    } catch (Exception ignored) {}
                }
            });
    }

    /** Every searchable control/category/scene/source/
     *  destination/guest, jumping to the screen or section
     *  that holds it. Guests entries follow the existing
     *  feature state: nothing guest-related when Hidden. */
    private static List<SearchEntry> searchEntries(
            final MainActivity act) {
        final LiveStudioStore.State st = state(act);
        final LiveStudioEngine engine = LiveStudioEngine.get(act);
        List<SearchEntry> out = new ArrayList<SearchEntry>();
        out.add(searchEntry("Prepare stream, step by step",
            "prepare setup wizard destination scene audio guests "
                + "check go live steps", true, act,
            new java.util.concurrent.Callable<Ui.Screen>() {
                public Ui.Screen call() {
                    return prepareScreen(act);
                }
            }));
        out.add(searchEntry("Scenes and sources",
            "scene scenes source sources layer switch on air "
                + "templates", true, act,
            new java.util.concurrent.Callable<Ui.Screen>() {
                public Ui.Screen call() {
                    return scenesSourcesScreen(act);
                }
            }));
        out.add(searchEntry("Internal audio, other-app sound",
            "internal audio other app capture phone sound "
                + "screen reader", true, act,
            new java.util.concurrent.Callable<Ui.Screen>() {
                public Ui.Screen call() {
                    return internalAudioScreen(act);
                }
            }));
        out.add(new SearchEntry(
            "Live comments, inside the live screen",
            "live comments youtube chat viewers messages",
            true, new Ui.Action() {
                public void run() { openComments(act); }
            }));
        out.add(searchEntry(
            "Background music status and monitor",
            "background music monitor hear track remaining "
                + "volume status", true, act,
            new java.util.concurrent.Callable<Ui.Screen>() {
                public Ui.Screen call() {
                    return backgroundMusicScreen(act);
                }
            }));
        out.add(searchEntry("Audio mixer",
            "audio mixer volume microphone mic music video "
                + "ducking reader mute levels", true, act,
            new java.util.concurrent.Callable<Ui.Screen>() {
                public Ui.Screen call() {
                    return mixerScreen(act);
                }
            }));
        out.add(searchEntry("Destinations",
            "destination destinations youtube facebook twitch "
                + "kick tiktok stream key server platform",
            true, act,
            new java.util.concurrent.Callable<Ui.Screen>() {
                public Ui.Screen call() {
                    return destinationsScreen(act);
                }
            }));
        if (guestsEnabled(act)) {
            out.add(searchEntry(
                "Guests: invite people into your stream",
                "guest guests invite admitted waiting session",
                true, act,
                new java.util.concurrent.Callable<Ui.Screen>() {
                    public Ui.Screen call() {
                        return guestsScreen(act);
                    }
                }));
        }
        out.add(searchEntry("Recording and health",
            "recording record snapshot picture stream health "
                + "bitrate dropped", true, act,
            new java.util.concurrent.Callable<Ui.Screen>() {
                public Ui.Screen call() {
                    return recordingHealthScreen(act);
                }
            }));
        out.add(searchEntry("Settings",
            "settings quality canvas battery preview backup "
                + "reset output", true, act,
            new java.util.concurrent.Callable<Ui.Screen>() {
                public Ui.Screen call() {
                    return settingsScreen(act);
                }
            }));
        out.add(new SearchEntry(
            "Hold to talk, on the main Live Studio screen",
            "hold talk microphone mic open duck lower music",
            false, new Ui.Action() {
                public void run() {
                    act.replaceCurrent(screen(act));
                }
            }));
        out.add(searchEntry(
            "Microphone volume and mute, in Audio mixer",
            "microphone mic mute open volume master levels",
            false, act,
            new java.util.concurrent.Callable<Ui.Screen>() {
                public Ui.Screen call() {
                    return mixerSectionScreen(act, "volume");
                }
            }));
        out.add(searchEntry("Master volume, in Audio mixer",
            "master volume loud quiet levels", false, act,
            new java.util.concurrent.Callable<Ui.Screen>() {
                public Ui.Screen call() {
                    return mixerSectionScreen(act, "volume");
                }
            }));
        out.add(searchEntry("Ducking, in Audio mixer",
            "duck ducking lower music video background speech "
                + "fade hold", false, act,
            new java.util.concurrent.Callable<Ui.Screen>() {
                public Ui.Screen call() {
                    return mixerSectionScreen(act, "ducking");
                }
            }));
        out.add(searchEntry("Reader mute, in Audio mixer",
            "reader mute screen reader talkback headphones "
                + "microphone", false, act,
            new java.util.concurrent.Callable<Ui.Screen>() {
                public Ui.Screen call() {
                    return mixerSectionScreen(act, "reader");
                }
            }));
        out.add(searchEntry(
            "Sound sources in the on-air scene, in Audio mixer",
            "source volume muted video audio scene sound",
            false, act,
            new java.util.concurrent.Callable<Ui.Screen>() {
                public Ui.Screen call() {
                    return mixerSectionScreen(act, "sources");
                }
            }));
        out.add(searchEntry("Manage scenes",
            "add scene duplicate delete rename transition fade "
                + "audio behaviour", false, act,
            new java.util.concurrent.Callable<Ui.Screen>() {
                public Ui.Screen call() {
                    return scenesScreen(act);
                }
            }));
        out.add(searchEntry(
            "Templates and ready-made scenes",
            "template ready made camera talk audio cricket news "
                + "religious tutorial music interview standard",
            false, act,
            new java.util.concurrent.Callable<Ui.Screen>() {
                public Ui.Screen call() {
                    return templatesScreen(act);
                }
            }));
        out.add(searchEntry("Pre-live checklist",
            "checklist check ready permission camera microphone "
                + "destination", false, act,
            new java.util.concurrent.Callable<Ui.Screen>() {
                public Ui.Screen call() {
                    return checklistScreen(act);
                }
            }));
        out.add(new SearchEntry(
            "Go live, final prepare step",
            "go live start stream broadcast", false,
            new Ui.Action() {
                public void run() {
                    prepareStep =
                        prepareStepNames(act).size() - 1;
                    act.navShowScreen(prepareScreen(act));
                }
            }));
        if (engine.isLive()) {
            out.add(searchEntry(
                "Stop live, with confirmation",
                "stop live end stream finish", false, act,
                new java.util.concurrent.Callable<Ui.Screen>() {
                    public Ui.Screen call() {
                        return moreScreen(act);
                    }
                }));
        }
        out.add(searchEntry("Stream health",
            "health bitrate dropped frames connection upload",
            false, act,
            new java.util.concurrent.Callable<Ui.Screen>() {
                public Ui.Screen call() {
                    return healthScreen(act);
                }
            }));
        out.add(searchEntry(
            "Output quality, in Settings",
            "quality profile canvas landscape portrait square "
                + "width height frames fps bitrate keyframe "
                + "resolution 720 1080", false, act,
            new java.util.concurrent.Callable<Ui.Screen>() {
                public Ui.Screen call() {
                    return settingsSectionScreen(act, "output");
                }
            }));
        out.add(searchEntry(
            "Battery and safety, in Settings",
            "battery saver preview picture ask before going "
                + "live confirm safety", false, act,
            new java.util.concurrent.Callable<Ui.Screen>() {
                public Ui.Screen call() {
                    return settingsSectionScreen(act, "battery");
                }
            }));
        out.add(searchEntry(
            "Backup and reset, in Settings",
            "backup export import encrypted password reset "
                + "starter scenes", false, act,
            new java.util.concurrent.Callable<Ui.Screen>() {
                public Ui.Screen call() {
                    return settingsSectionScreen(act, "backup");
                }
            }));
        for (final LiveStudioStore.Scene scene : st.scenes) {
            final String sceneId = scene.id;
            out.add(searchEntry("Scene: " + scene.name,
                "scene " + scene.name, false, act,
                new java.util.concurrent.Callable<Ui.Screen>() {
                    public Ui.Screen call() {
                        return sceneEditScreen(act, sceneId);
                    }
                }));
            out.add(searchEntry("Sources in " + scene.name,
                "sources layers " + scene.name, false, act,
                new java.util.concurrent.Callable<Ui.Screen>() {
                    public Ui.Screen call() {
                        return sourcesScreen(act, sceneId);
                    }
                }));
            for (final LiveStudioStore.Source src
                    : scene.sources) {
                final String sourceId = src.id;
                out.add(searchEntry(
                    "Source: " + src.name + ", in "
                        + scene.name,
                    "source " + src.name + " "
                        + LiveStudioStore.sourceTypeWords(
                            src.type)
                        + " position size crop opacity volume "
                        + scene.name,
                    false, act,
                    new java.util.concurrent.Callable<Ui.Screen>() {
                        public Ui.Screen call() {
                            return sourceEditScreen(act, sceneId,
                                sourceId);
                        }
                    }));
            }
        }
        for (final LiveStudioStore.Destination d
                : st.destinations) {
            final String destinationId = d.id;
            out.add(searchEntry("Destination: " + d.name,
                "destination " + d.name + " "
                    + LiveStudioStore.platformWords(d.platform)
                    + " " + d.title, false, act,
                new java.util.concurrent.Callable<Ui.Screen>() {
                    public Ui.Screen call() {
                        return destinationEditScreen(act,
                            destinationId);
                    }
                }));
        }
        if (guestsEnabled(act)) {
            LiveStudioGuests guests = LiveStudioGuests.get();
            if (guests.isSessionOpen()
                    && guests.isHostMode()) {
                for (final LiveStudioGuests.Guest g
                        : guests.guestList()) {
                    if ("removed".equals(g.state)) continue;
                    final String section =
                        "admitted".equals(g.state)
                            ? "admitted" : "waiting";
                    out.add(searchEntry(
                        "Guest: " + g.name + ", " + g.state,
                        "guest " + g.name + " " + g.state
                            + " admit remove mute volume camera",
                        false, act,
                        new java.util.concurrent.Callable<
                                Ui.Screen>() {
                            public Ui.Screen call() {
                                return guestsScreen(act, section);
                            }
                        }));
                }
            }
            out.add(searchEntry(
                "Guest session settings, in Guests",
                "guest maximum cameras quality hear monitor "
                    + "usage guard allowance", false, act,
                new java.util.concurrent.Callable<Ui.Screen>() {
                    public Ui.Screen call() {
                        return guestsScreen(act, "settings");
                    }
                }));
        }
        return out;
    }

    /** Search Live Studio: type, Search, results below jump
     *  straight to the control, category, scene, source,
     *  destination or guest. Empty search shows categories. */
    private static Ui.Screen searchScreen(
            final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act,
            "Search Live Studio");
        final String[] query = {""};
        final Runnable[] paintRef = new Runnable[1];
        final EditText[] searchRef = new EditText[1];
        searchRef[0] = screen.searchRow("Search Live Studio",
            "Type a control, scene, source, destination or "
                + "guest name. For example, ducking, reader "
                + "mute, or a scene name.",
            new Ui.Action() {
                public void run() {
                    query[0] = searchRef[0].getText().toString()
                        .trim();
                    if (paintRef[0] != null) paintRef[0].run();
                }
            },
            new Ui.Action() {
                public void run() {
                    query[0] = "";
                    if (paintRef[0] != null) paintRef[0].run();
                }
            });
        final LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        screen.add(box, 6);
        screen.placeStatus();
        final Runnable paint = new Runnable() {
            public void run() {
                box.removeAllViews();
                String q = query[0].toLowerCase(
                    java.util.Locale.US);
                String[] tokens = q.isEmpty()
                    ? new String[0] : q.split("\\s+");
                int shown = 0;
                for (final SearchEntry entry
                        : searchEntries(act)) {
                    if (tokens.length == 0) {
                        if (!entry.popular) continue;
                    } else {
                        String hay = (entry.label + " "
                            + entry.keywords).toLowerCase(
                                java.util.Locale.US);
                        boolean all = true;
                        for (String token : tokens) {
                            if (!hay.contains(token)) {
                                all = false;
                                break;
                            }
                        }
                        if (!all) continue;
                    }
                    shown++;
                    screen.buttonIn(box, entry.label, 0,
                        entry.action);
                }
                if (shown == 0) {
                    android.widget.TextView none =
                        new android.widget.TextView(act);
                    none.setText("No Live Studio control matches "
                        + "\"" + query[0] + "\". Try one word, "
                        + "for example volume, scene, guests or "
                        + "settings.");
                    none.setTextSize(17);
                    none.setFocusable(true);
                    box.addView(none,
                        Ui.matchWrapParams(act, 12));
                    screen.err("No matches for " + query[0]
                        + ".");
                } else if (tokens.length > 0) {
                    screen.ok(shown + (shown == 1
                        ? " match. Swipe down for results."
                        : " matches. Swipe down for results."));
                } else {
                    screen.statusQuiet("Categories. Type above "
                        + "and tap Search to jump to a "
                        + "control.");
                }
            }
        };
        paintRef[0] = paint;
        paint.run();
        return screen;
    }

    private static String micLabel(LiveStudioStore.Settings s) {
        return s.micMuted
            ? "Microphone: muted. Tap to open"
            : "Microphone: open. Tap to mute";
    }

    /** Plain layer model, told where scenes and sources are
     *  handled and in the spoken scene summary. */
    private static final String LAYER_MODEL =
        "How sources work: visible sources in the current "
        + "scene show together as layers, later in the list "
        + "on top of earlier ones. A full-screen opaque video "
        + "above a logo hides the logo; text above it still "
        + "shows over it. Audio has no picture and plays "
        + "whether shown or hidden. Only the current scene "
        + "is live; other scenes wait until you switch.";

    private static String duckWords(String target, int normalPct,
            LiveStudioStore.Duck d) {
        if (!d.on) {
            return target + " ducking off, stays at normal "
                + "volume " + normalPct + " percent";
        }
        int effective = Math.round(
            normalPct * d.levelPct / 100.0f);
        return target + " normal volume " + normalPct
            + " percent, while speaking " + d.levelPct
            + " percent of normal, about " + effective
            + " percent";
    }

    private static String duckingWords(
            LiveStudioStore.Settings s) {
        if (!s.musicDuck.on && !s.videoDuck.on
                && !s.backgroundDuck.on) {
            return "Ducking off for music, video and "
                + "background. ";
        }
        return "Ducking on. "
            + duckWords("Music", s.musicVolume, s.musicDuck)
            + ". "
            + duckWords("Video", s.videoVolume, s.videoDuck)
            + ". "
            + duckWords("Background", s.musicVolume,
                s.backgroundDuck)
            + ". While holding Hold to talk, sound lowers to "
            + s.holdDuckPct + " percent of normal or the "
            + "speaking level, whichever is lower. ";
    }

    private static String visiblePictureWords(
            MainActivity act, LiveStudioStore.Scene scene) {
        LiveStudioEngine engine = LiveStudioEngine.get(act);
        if (engine.isPhoneScreenShown()) {
            return "Phone screen full screen over the scene";
        }
        if (scene == null) return "none";
        StringBuilder sb = new StringBuilder();
        for (LiveStudioStore.Source src : scene.sources) {
            if (!src.visible
                    || !LiveStudioStore.sourceHasPicture(
                        src.type)) {
                continue;
            }
            if (sb.length() > 0) sb.append(", ");
            sb.append(src.name);
        }
        return sb.length() == 0
            ? "no visible picture source" : sb.toString();
    }

    /** Plain current state everywhere it matters (setup and
     *  live): on-air scene, visible picture, microphone,
     *  music and ducking, one swipe, no guessing. */
    private static String plainStateWords(MainActivity act) {
        LiveStudioEngine engine = LiveStudioEngine.get(act);
        LiveStudioStore.State st = state(act);
        LiveStudioStore.Scene scene = st.sceneById(
            engine.currentSceneId());
        StringBuilder sb = new StringBuilder();
        sb.append(engine.isLive()
                ? "On air scene: " : "Current scene: ")
          .append(scene == null ? "none" : scene.name)
          .append(". Visible picture: ")
          .append(visiblePictureWords(act, scene))
          .append(". Microphone ")
          .append(st.settings.micMuted
              ? "muted" : "open")
          .append(". ")
          .append(engine.musicStatusShort())
          .append(" ")
          .append(duckingWords(st.settings));
        return sb.toString();
    }

    private static String statusWords(MainActivity act) {
        LiveStudioEngine engine = LiveStudioEngine.get(act);
        LiveStudioStore.State st = state(act);
        StringBuilder sb = new StringBuilder();
        sb.append(plainStateWords(act));
        if (engine.isLive()) {
            sb.append("LIVE. ");
        } else {
            sb.append("Not live. ");
        }
        if (engine.isRecording()) {
            sb.append("Recording. ");
        }
        sb.append("Output ").append(st.settings.width)
          .append(" by ").append(st.settings.height)
          .append(", ").append(st.settings.fps)
          .append(" frames per second.");
        return sb.toString();
    }


    /** Status line plus, while live, a live-duration line.
     *  Same proven pattern as the BCW Phone in-call timer:
     *  the digits refresh every second visually, with no
     *  live region and no announcement, so the screen reader
     *  never repeats it while focus stays there; touching /
     *  focusing it again speaks the current duration once. */
    private static void addStatusLine(final MainActivity act,
            Ui.Screen screen) {
        screen.line(statusWords(act));
        final LiveStudioEngine engine = LiveStudioEngine.get(act);
        if (!engine.isLive()) return;
        final android.widget.TextView duration = screen.line(
            "Live duration " + BcwPhone.clockText(
                liveDurationSeconds(engine)));
        duration.setAccessibilityLiveRegion(
            View.ACCESSIBILITY_LIVE_REGION_NONE);
        duration.setContentDescription("Live duration "
            + BcwPhone.durationText(liveDurationSeconds(engine)));
        duration.setAccessibilityDelegate(
            new View.AccessibilityDelegate() {
                @Override public boolean performAccessibilityAction(
                        View host, int action,
                        android.os.Bundle args) {
                    boolean result =
                        super.performAccessibilityAction(
                            host, action, args);
                    if (action == android.view.accessibility
                            .AccessibilityNodeInfo
                            .ACTION_ACCESSIBILITY_FOCUS) {
                        host.setContentDescription(
                            "Live duration "
                            + BcwPhone.durationText(
                                liveDurationSeconds(engine)));
                    }
                    return result;
                }
            });
        final Handler handler =
            new Handler(Looper.getMainLooper());
        final Runnable tick = new Runnable() {
            public void run() {
                if (!engine.isLive()
                        || !duration.isAttachedToWindow()) return;
                duration.setText("Live duration "
                    + BcwPhone.clockText(
                        liveDurationSeconds(engine)));
                handler.postDelayed(this, 1000);
            }
        };
        duration.addOnAttachStateChangeListener(
            new View.OnAttachStateChangeListener() {
                public void onViewAttachedToWindow(View v) {
                    handler.removeCallbacks(tick);
                    handler.post(tick);
                }
                public void onViewDetachedFromWindow(View v) {
                    handler.removeCallbacks(tick);
                }
            });
    }

    private static long liveDurationSeconds(
            LiveStudioEngine engine) {
        return Math.max(0, (System.currentTimeMillis()
            - engine.liveStartedAtMs()) / 1000);
    }

    private static String destinationsSummary(
            LiveStudioStore.State st) {
        if (st.destinations.isEmpty()) return "none added yet";
        int on = 0, ready = 0;
        for (LiveStudioStore.Destination d : st.destinations) {
            if (d.enabled) on++;
            if (d.enabled && d.ready()) ready++;
        }
        return st.destinations.size() + " saved, " + on
            + " switched on, " + ready + " ready";
    }

    private static Button holdToTalkButton(
            final MainActivity act, final Ui.Screen screen,
            final boolean compact) {
        final LiveStudioEngine engine = LiveStudioEngine.get(act);
        final boolean[] held = {false};
        final long[] suppressClickUntil = {0};
        final Runnable[] pendingOpen = {null};
        final int[] holdGeneration = {0};
        final Button btn = Ui.makeButton(act,
            "Hold to talk", 0, new Ui.Action() {
                public void run() {
                    if (System.currentTimeMillis()
                            < suppressClickUntil[0]) return;
                    screen.info("Press and hold to talk. "
                        + "Release to stop.");
                }
            });
        btn.setContentDescription("Hold to talk. Press and hold "
            + "to open your microphone and lower other sound. "
            + "Release to return to normal.");
        btn.setLongClickable(true);
        btn.setHapticFeedbackEnabled(true);
        final Runnable begin = new Runnable() {
            public void run() {
                if (held[0]) return;
                held[0] = true;
                btn.setPressed(true);
                btn.setText(compact ? "Talking"
                    : "Talking... release to stop");
                btn.performHapticFeedback(
                    android.view.HapticFeedbackConstants.LONG_PRESS);
                // Approved Hold sounds (owner, 2026-12-26):
                // the open cue plays before the mic opens and
                // the mic opens only after it finishes, so the
                // cue never enters the live/recorded audio.
                // The generation guard stops a stale pending
                // open from an earlier quick release opening
                // the mic during a later cue.
                final int generation = ++holdGeneration[0];
                pendingOpen[0] = new Runnable() {
                    public void run() {
                        if (generation != holdGeneration[0]) return;
                        pendingOpen[0] = null;
                        if (held[0]) engine.setHoldTalk(true);
                    }
                };
                HoldTalkSounds.playOpenThen(act, pendingOpen[0]);
            }
        };
        final Runnable end = new Runnable() {
            public void run() {
                if (!held[0]) return;
                held[0] = false;
                holdGeneration[0]++;
                pendingOpen[0] = null;
                // Mic closes first; the close cue below then
                // plays outside the live/recorded audio.
                engine.setHoldTalk(false);
                btn.setPressed(false);
                btn.setText("Hold to talk");
                suppressClickUntil[0] =
                    System.currentTimeMillis() + 700;
                btn.performHapticFeedback(
                    android.view.HapticFeedbackConstants.CLOCK_TICK);
                HoldTalkSounds.playClose(act);
            }
        };
        btn.setOnLongClickListener(new View.OnLongClickListener() {
            public boolean onLongClick(View v) {
                begin.run();
                return true;
            }
        });
        HoldTalkSounds.makeSilentHold(btn, begin);
        btn.setOnTouchListener(new View.OnTouchListener() {
            public boolean onTouch(View v, MotionEvent event) {
                int action = event.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) {
                    if (v.getParent() != null) {
                        v.getParent()
                            .requestDisallowInterceptTouchEvent(true);
                    }
                    begin.run();
                    return true;
                }
                if (action == MotionEvent.ACTION_UP
                        || action == MotionEvent.ACTION_CANCEL) {
                    if (v.getParent() != null) {
                        v.getParent()
                            .requestDisallowInterceptTouchEvent(false);
                    }
                    end.run();
                    // Consume release: no misleading TalkBack
                    // click after the hold has ended.
                    return true;
                }
                return held[0];
            }
        });
        btn.setOnKeyListener(new View.OnKeyListener() {
            public boolean onKey(View v, int keyCode,
                    android.view.KeyEvent event) {
                if (keyCode != android.view.KeyEvent.KEYCODE_DPAD_CENTER
                        && keyCode != android.view.KeyEvent.KEYCODE_ENTER
                        && keyCode != android.view.KeyEvent.KEYCODE_SPACE) {
                    return false;
                }
                if (event.getAction()
                        == android.view.KeyEvent.ACTION_DOWN) {
                    if (event.getRepeatCount() == 0) begin.run();
                    return true;
                }
                if (event.getAction()
                        == android.view.KeyEvent.ACTION_UP) {
                    end.run();
                    return true;
                }
                return false;
            }
        });
        btn.addOnAttachStateChangeListener(
            new View.OnAttachStateChangeListener() {
                public void onViewAttachedToWindow(View v) {}
                public void onViewDetachedFromWindow(View v) {
                    end.run();
                    engine.setHoldTalk(false);
                }
            });
        if (compact) {
            btn.setSingleLine(true);
            btn.setMaxLines(1);
            btn.setTextSize(16);
            btn.setMinWidth(0);
            btn.setMinimumWidth(0);
            btn.setPadding(Ui.dp(act, 4), Ui.dp(act, 6),
                Ui.dp(act, 4), Ui.dp(act, 6));
            btn.setGravity(android.view.Gravity.CENTER);
        }
        return btn;
    }

    // ------------------------------------------------- go live
    private static boolean ensurePermissions(
            final MainActivity act, Ui.Screen screen) {
        List<String> needed = new ArrayList<String>();
        if (act.checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.RECORD_AUDIO);
        }
        LiveStudioStore.State st = state(act);
        LiveStudioStore.Scene scene = st.sceneById(
            LiveStudioEngine.get(act).currentSceneId());
        boolean cameraWanted = false;
        if (scene != null) {
            for (LiveStudioStore.Source src : scene.sources) {
                if (src.visible
                        && (LiveStudioStore.SRC_CAMERA_FRONT
                                .equals(src.type)
                            || LiveStudioStore.SRC_CAMERA_BACK
                                .equals(src.type))) {
                    cameraWanted = true;
                }
            }
        }
        if (cameraWanted && act.checkSelfPermission(
                Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.CAMERA);
        }
        if (!needed.isEmpty()) {
            act.requestPermissions(
                needed.toArray(new String[0]), REQ_PERMISSIONS);
            screen.info("Please allow the permission, then tap "
                + "again.");
            return false;
        }
        return true;
    }

    private static boolean screenConsentNeeded(
            MainActivity act) {
        LiveStudioStore.State st = state(act);
        LiveStudioStore.Scene scene = st.sceneById(
            LiveStudioEngine.get(act).currentSceneId());
        if (scene == null) return false;
        for (LiveStudioStore.Source src : scene.sources) {
            if (src.visible && LiveStudioStore.SRC_SCREEN
                    .equals(src.type)
                    && !LiveStudioEngine.get(act)
                        .isScreenConsentReady()) {
                return true;
            }
        }
        return false;
    }

    private static void requestScreenConsent(MainActivity act) {
        MediaProjectionManager mpm = (MediaProjectionManager)
            act.getSystemService(
                Activity.MEDIA_PROJECTION_SERVICE);
        if (mpm != null) {
            act.startActivityForResult(
                mpm.createScreenCaptureIntent(), REQ_SCREEN);
        }
    }

    private static void confirmGoLive(final MainActivity act,
                                      final Ui.Screen screen) {
        final LiveStudioStore.State st = state(act);
        final LiveStudioEngine engine = LiveStudioEngine.get(act);
        if (!ensurePermissions(act, screen)) return;
        if (st.settings.internalAudioOn
                && !engine.isScreenConsentReady()
                && engine.isInternalAudioSupported()) {
            screen.info("Internal audio is on. Android will "
                + "ask permission to capture other-app sound. "
                + "Allow it, then tap Go live again. Only apps "
                + "that allow capture will be heard.");
            MediaProjectionManager mpm =
                (MediaProjectionManager) act.getSystemService(
                    Activity.MEDIA_PROJECTION_SERVICE);
            if (mpm != null) {
                act.startActivityForResult(
                    mpm.createScreenCaptureIntent(),
                    REQ_INTERNAL);
            }
            return;
        }
        if (screenConsentNeeded(act)) {
            screen.info("Your scene shows the phone screen. "
                + "Android will ask permission to capture it. "
                + "Warning: viewers will see everything on your "
                + "screen, including notifications. Turn on Do "
                + "Not Disturb first if you can.");
            requestScreenConsent(act);
            return;
        }
        Runnable start = new Runnable() {
            public void run() { startLive(act, screen); }
        };
        if (st.settings.confirmBeforeLive) {
            StringBuilder sb = new StringBuilder("Go live now on ");
            boolean first = true;
            for (LiveStudioStore.Destination d : st.destinations) {
                if (d.enabled && d.ready()) {
                    if (!first) sb.append(", ");
                    sb.append(d.name);
                    first = false;
                }
            }
            if (first) sb.append("no ready destination");
            sb.append("? Scene: ");
            LiveStudioStore.Scene scene = st.sceneById(
                engine.currentSceneId());
            sb.append(scene == null ? "none" : scene.name);
            sb.append(". Microphone is ")
              .append(st.settings.micMuted ? "muted" : "open")
              .append(".");
            final Runnable startFinal = start;
            Ui.confirm(act, sb.toString(), new Ui.Action() {
                public void run() { startFinal.run(); }
            });
        } else {
            start.run();
        }
    }


    /** Go live: stream-key destinations start directly. Each
     *  enabled connected YouTube destination is first created
     *  and bound through the YouTube API; only then does the
     *  shared encode start, so a YouTube failure never leaves a
     *  half-started multistream. */
    private static void startLive(final MainActivity act,
            final Ui.Screen screen) {
        final LiveStudioStore.State st = state(act);
        final LiveStudioEngine engine = LiveStudioEngine.get(act);
        final List<LiveStudioStore.Destination> connected =
            new ArrayList<LiveStudioStore.Destination>();
        for (LiveStudioStore.Destination d : st.destinations) {
            if (d.enabled && d.ready()
                    && d.isYouTubeConnect()) {
                connected.add(d);
            }
        }
        if (connected.isEmpty()) {
            String err = engine.goLive();
            if (err != null) screen.err(err);
            else act.replaceCurrentPreservingFocus(screen(act));
            return;
        }
        screen.info("Creating your YouTube live. Please wait.");
        final java.util.Map<String,
                LiveStudioEngine.RuntimeOverride> overrides =
            new java.util.HashMap<String,
                LiveStudioEngine.RuntimeOverride>();
        final List<String> preparedIds =
            new ArrayList<String>();
        prepareConnected(act, screen, connected, 0, overrides,
            preparedIds, new Runnable() {
                public void run() {
                    String err =
                        engine.goLiveWithOverrides(overrides);
                    if (err != null) {
                        for (String id : preparedIds) {
                            LiveStudioYouTube.stopBroadcast(
                                act, id, null);
                        }
                        screen.err(err);
                        return;
                    }
                    for (LiveStudioStore.Destination d
                            : connected) {
                        LiveStudioYouTube.startWhenStreaming(
                            act, d.id);
                    }
                    act.replaceCurrentPreservingFocus(screen(act));
                }
            });
    }

    private static void prepareConnected(
            final MainActivity act, final Ui.Screen screen,
            final List<LiveStudioStore.Destination> connected,
            final int index,
            final java.util.Map<String,
                    LiveStudioEngine.RuntimeOverride> overrides,
            final List<String> preparedIds,
            final Runnable done) {
        if (index >= connected.size()) {
            done.run();
            return;
        }
        final LiveStudioStore.Destination d =
            connected.get(index);
        LiveStudioYouTube.prepare(act, d,
            state(act).settings,
            new LiveStudioYouTube.PrepareCallback() {
                public void onPrepared(
                        LiveStudioEngine.RuntimeOverride override,
                        String broadcastId, String message) {
                    overrides.put(d.id, override);
                    preparedIds.add(d.id);
                    prepareConnected(act, screen, connected,
                        index + 1, overrides, preparedIds, done);
                }
                public void onError(String message) {
                    for (String id : preparedIds) {
                        LiveStudioYouTube.stopBroadcast(
                            act, id, null);
                    }
                    screen.err(message);
                }
            });
    }

    private static void copyText(MainActivity act,
            Ui.Screen screen, String label, String text) {
        if (text == null || text.trim().isEmpty()) {
            screen.err(label + " is empty. Write it first.");
            return;
        }
        android.content.ClipboardManager cm =
            (android.content.ClipboardManager) act
                .getSystemService(
                    android.content.Context.CLIPBOARD_SERVICE);
        if (cm == null) {
            screen.err("Copy is not available on this phone.");
            return;
        }
        cm.setPrimaryClip(android.content.ClipData
            .newPlainText("BCW Live Studio", text));
        screen.ok(label + " copied. Paste it on the platform "
            + "page; BCW does not paste it for you.");
    }

    private static String platformSetupUrl(String platform) {
        if ("youtube".equals(platform)) {
            return "https://studio.youtube.com/";
        }
        if ("facebook".equals(platform)) {
            return "https://www.facebook.com/live/producer";
        }
        if ("twitch".equals(platform)) {
            return "https://dashboard.twitch.tv/";
        }
        if ("kick".equals(platform)) {
            return "https://kick.com/";
        }
        if ("tiktok".equals(platform)) {
            return "https://livecenter.tiktok.com/producer";
        }
        if ("x".equals(platform)) {
            return "https://studio.x.com/";
        }
        return "";
    }

    private static void openPlatformSetup(MainActivity act,
            Ui.Screen screen, String platform) {
        String url = platformSetupUrl(platform);
        if (url.isEmpty()) {
            screen.err("This custom server has no platform "
                + "setup page in BCW.");
            return;
        }
        try {
            act.startActivity(new Intent(Intent.ACTION_VIEW,
                Uri.parse(url)));
        } catch (Exception e) {
            screen.err("No browser was found to open the "
                + "platform setup page.");
        }
    }

    // ------------------------------------------- control helpers
    private interface IntGetter { int get(); }
    private interface IntSetter { void set(int value); }
    private interface BoolGetter { boolean get(); }
    private interface BoolSetter { void set(boolean value); }

    /** Exact numeric control: a visible value line (not a
     *  swipe stop), then Decrease / Increase step buttons that
     *  speak the current value. Labels update in place so
     *  TalkBack focus is never thrown away. */
    private static void stepper(final MainActivity act,
            final Ui.Screen screen, final String label,
            final String unit, final int min, final int max,
            final int step, final IntGetter getter,
            final IntSetter setter) {
        final android.widget.TextView line = screen.line(
            label + ": " + getter.get() + " " + unit);
        // One fewer swipe stop per stepper (2026-12-26): the
        // value line stays visible for sighted users, while
        // Decrease/Increase buttons already speak
        // "Decrease <label>, now <value> <unit>" and every
        // change is announced, so no spoken value is lost.
        line.setFocusable(false);
        line.setImportantForAccessibility(
            View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        final Button[] buttons = new Button[2];
        Ui.Action decrease = new Ui.Action() {
            public void run() {
                int v = Math.max(min, getter.get() - step);
                setter.set(v);
                save(act);
                line.setText(label + ": " + v + " " + unit);
                Ui.relabel(buttons[0], "Decrease " + label
                    + ", now " + v + " " + unit);
                Ui.relabel(buttons[1], "Increase " + label
                    + ", now " + v + " " + unit);
                screen.announce(label + " " + v + " " + unit);
            }
        };
        Ui.Action increase = new Ui.Action() {
            public void run() {
                int v = Math.min(max, getter.get() + step);
                setter.set(v);
                save(act);
                line.setText(label + ": " + v + " " + unit);
                Ui.relabel(buttons[0], "Decrease " + label
                    + ", now " + v + " " + unit);
                Ui.relabel(buttons[1], "Increase " + label
                    + ", now " + v + " " + unit);
                screen.announce(label + " " + v + " " + unit);
            }
        };
        buttons[0] = screen.button("Decrease " + label + ", now "
            + getter.get() + " " + unit, decrease);
        buttons[1] = screen.button("Increase " + label + ", now "
            + getter.get() + " " + unit, increase);
    }

    private static void toggle(final MainActivity act,
            final Ui.Screen screen, final String label,
            final BoolGetter getter, final BoolSetter setter,
            final String onWords, final String offWords) {
        final Button[] btn = new Button[1];
        btn[0] = screen.button(label + ": "
                + (getter.get() ? "on" : "off")
                + ". Tap to change", new Ui.Action() {
            public void run() {
                boolean v = !getter.get();
                setter.set(v);
                save(act);
                Ui.relabel(btn[0], label + ": "
                    + (v ? "on" : "off") + ". Tap to change");
                screen.ok(v ? onWords : offWords);
            }
        });
    }

    /** Cycle-through choice: one button, tap moves to the next
     *  named option and speaks it. */
    private static void choice(final MainActivity act,
            final Ui.Screen screen, final String label,
            final String[] values, final String[] words,
            final java.util.concurrent.Callable<String> getter,
            final java.util.concurrent.Callable<Void> dummy,
            final ChoiceSetter setter) {
        final Button[] btn = new Button[1];
        String current;
        try { current = getter.call(); }
        catch (Exception e) { current = values[0]; }
        btn[0] = screen.button(label + ": "
                + wordFor(values, words, current)
                + ". Tap to change", new Ui.Action() {
            public void run() {
                String cur;
                try { cur = getter.call(); }
                catch (Exception e) { cur = values[0]; }
                int idx = 0;
                for (int i = 0; i < values.length; i++) {
                    if (values[i].equals(cur)) idx = i;
                }
                int next = (idx + 1) % values.length;
                setter.set(values[next]);
                save(act);
                Ui.relabel(btn[0], label + ": " + words[next]
                    + ". Tap to change");
                screen.ok(label + ": " + words[next]);
            }
        });
    }

    private interface ChoiceSetter { void set(String value); }

    private static String wordFor(String[] values, String[] words,
                                  String value) {
        for (int i = 0; i < values.length; i++) {
            if (values[i].equals(value)) return words[i];
        }
        return value;
    }

    private static void undoRedoButtons(final MainActivity act,
            final Ui.Screen screen,
            final java.util.concurrent.Callable<Ui.Screen> rebuild) {
        if (!undoStack.isEmpty()) {
            screen.button("Undo last change", new Ui.Action() {
                public void run() {
                    try {
                        redoStack.add(LiveStudioStore.load(act)
                            .toJson().toString());
                    } catch (Exception ignored) {}
                    String json = undoStack.remove(
                        undoStack.size() - 1);
                    if (applySnapshot(act, json)) {
                        try {
                            act.replaceCurrentPreservingFocus(
                                rebuild.call());
                        } catch (Exception ignored) {}
                    }
                }
            });
        }
        if (!redoStack.isEmpty()) {
            screen.button("Redo change", new Ui.Action() {
                public void run() {
                    try {
                        undoStack.add(LiveStudioStore.load(act)
                            .toJson().toString());
                    } catch (Exception ignored) {}
                    String json = redoStack.remove(
                        redoStack.size() - 1);
                    if (applySnapshot(act, json)) {
                        try {
                            act.replaceCurrentPreservingFocus(
                                rebuild.call());
                        } catch (Exception ignored) {}
                    }
                }
            });
        }
    }

    // --------------------------------------------------- scenes
    private static Ui.Screen scenesScreen(final MainActivity act) {
        final LiveStudioStore.State st = state(act);
        final LiveStudioEngine engine = LiveStudioEngine.get(act);
        Ui.Screen screen = new Ui.Screen(act, "Scenes");
        screen.hint("A scene is a whole arrangement of sources. "
            + "One scene is enough for a simple stream. Switching "
            + "scene changes everything at once.");
        for (int i = 0; i < st.scenes.size(); i++) {
            final LiveStudioStore.Scene scene = st.scenes.get(i);
            final int index = i;
            boolean active = scene.id.equals(
                engine.currentSceneId());
            screen.button("Scene " + (i + 1) + ": " + scene.name
                    + (active ? ", on air now" : "")
                    + ", " + scene.sources.size() + " sources",
                new Ui.Action() {
                    public void run() {
                        act.navShowScreen(
                            sceneEditScreen(act, scene.id));
                    }
                });
        }
        screen.button("Add new scene", new Ui.Action() {
            public void run() {
                pushUndo(act);
                LiveStudioStore.Scene scene =
                    new LiveStudioStore.Scene();
                scene.name = "Scene " + (st.scenes.size() + 1);
                LiveStudioStore.Source bg =
                    new LiveStudioStore.Source();
                bg.name = "Background colour";
                bg.type = LiveStudioStore.SRC_COLOR;
                bg.backColor = 0xFF10243E;
                scene.sources.add(bg);
                st.scenes.add(scene);
                save(act);
                act.replaceCurrentPreservingFocus(
                    scenesScreen(act));
            }
        });
        undoRedoButtons(act, screen,
            new java.util.concurrent.Callable<Ui.Screen>() {
                public Ui.Screen call() {
                    return scenesScreen(act);
                }
            });
        return screen;
    }

    private static Ui.Screen sceneEditScreen(
            final MainActivity act, final String sceneId) {
        final LiveStudioStore.State st = state(act);
        final LiveStudioStore.Scene scene = st.sceneById(sceneId);
        final LiveStudioEngine engine = LiveStudioEngine.get(act);
        Ui.Screen screen = new Ui.Screen(act,
            scene == null ? "Scene" : scene.name);
        if (scene == null) {
            screen.line("This scene no longer exists.");
            return screen;
        }
        screen.line(sceneSummary(act, sceneId));
        screen.button("Put this scene on air", new Ui.Action() {
            public void run() {
                switchSceneSpoken(act, screen, scene.id,
                    new java.util.concurrent
                        .Callable<Ui.Screen>() {
                        public Ui.Screen call() {
                            return sceneEditScreen(act, sceneId);
                        }
                    });
                save(act);
            }
        });
        final EditText nameField = screen.field("Scene name",
            Ui.INPUT_TEXT);
        nameField.setText(scene.name);
        screen.button("Save scene name", new Ui.Action() {
            public void run() {
                pushUndo(act);
                scene.name = nameField.getText().toString().trim()
                    .isEmpty() ? scene.name
                    : nameField.getText().toString().trim();
                save(act);
                act.replaceCurrentPreservingFocus(
                    sceneEditScreen(act, sceneId));
            }
        });
        choice(act, screen, "Scene change effect",
            new String[]{"cut", "fade"},
            new String[]{"Cut, instant", "Fade"},
            new java.util.concurrent.Callable<String>() {
                public String call() { return scene.transition; }
            }, null, new ChoiceSetter() {
                public void set(String v) { scene.transition = v; }
            });
        stepper(act, screen, "Fade time", "milliseconds",
            100, 3000, 100,
            new IntGetter() {
                public int get() { return scene.transitionMs; }
            }, new IntSetter() {
                public void set(int v) { scene.transitionMs = v; }
            });
        choice(act, screen, "Scene audio behaviour",
            new String[]{"keep", "mute_host_mic", "duck_media",
                "mute_host_and_duck"},
            new String[]{
                "Keep microphone state, default",
                "Mute host microphone in this scene",
                "Duck video and music in this scene",
                "Mute host microphone and duck video and music "
                    + "in this scene"},
            new java.util.concurrent.Callable<String>() {
                public String call() {
                    return scene.audioBehaviour;
                }
            }, null, new ChoiceSetter() {
                public void set(String v) {
                    scene.audioBehaviour = v;
                }
            });
        screen.hint("Scene audio behaviour is off by default: "
            + "Keep microphone state means switching to this "
            + "scene changes picture and layout only. Host "
            + "microphone and guests stay as set, and Hold to "
            + "talk works in every scene. Only choose mute or "
            + "duck here if you want this scene, for example a "
            + "Video scene, to do that automatically.");
        screen.button("Sources in this scene", new Ui.Action() {
            public void run() {
                act.navShowScreen(sourcesScreen(act, sceneId));
            }
        });
        screen.button("Duplicate scene", new Ui.Action() {
            public void run() {
                pushUndo(act);
                st.scenes.add(scene.copy());
                save(act);
                act.navBack();
            }
        });
        final int index = st.scenes.indexOf(scene);
        if (index > 0) {
            screen.button("Move scene up in list",
                new Ui.Action() {
                    public void run() {
                        pushUndo(act);
                        st.scenes.remove(index);
                        st.scenes.add(index - 1, scene);
                        save(act);
                        act.replaceCurrentPreservingFocus(
                            sceneEditScreen(act, sceneId));
                    }
                });
        }
        if (index < st.scenes.size() - 1) {
            screen.button("Move scene down in list",
                new Ui.Action() {
                    public void run() {
                        pushUndo(act);
                        st.scenes.remove(index);
                        st.scenes.add(index + 1, scene);
                        save(act);
                        act.replaceCurrentPreservingFocus(
                            sceneEditScreen(act, sceneId));
                    }
                });
        }
        if (st.scenes.size() > 1) {
            screen.button("Delete scene", new Ui.Action() {
                public void run() {
                    Ui.confirm(act, "Delete scene " + scene.name
                            + "? This cannot be undone after you "
                            + "leave, but Undo is available here.",
                        new Ui.Action() {
                            public void run() {
                                pushUndo(act);
                                st.scenes.remove(scene);
                                save(act);
                                engine.sourcesChanged();
                                act.navBack();
                            }
                        });
                }
            });
        }
        undoRedoButtons(act, screen,
            new java.util.concurrent.Callable<Ui.Screen>() {
                public Ui.Screen call() {
                    return sceneEditScreen(act, sceneId);
                }
            });
        return screen;
    }

    private static String sceneSummary(MainActivity act,
                                       String sceneId) {
        LiveStudioStore.State st = state(act);
        LiveStudioStore.Scene scene = st.sceneById(sceneId);
        if (scene == null) return "Scene not found.";
        StringBuilder sb = new StringBuilder();
        sb.append(plainStateWords(act));
        if (!scene.id.equals(
                LiveStudioEngine.get(act).currentSceneId())) {
            sb.append("The scene below is not current yet. ");
        }
        sb.append("Scene ").append(scene.name).append(", ")
          .append(scene.sources.size()).append(" sources. ");
        int layer = 1;
        for (LiveStudioStore.Source src : scene.sources) {
            sb.append("Layer ").append(layer++).append(": ")
              .append(src.name).append(", ")
              .append(LiveStudioStore.sourceTypeWords(src.type))
              .append(", ")
              .append(src.visible ? "shown" : "hidden")
              .append(", position ").append(positionWords(src))
              .append(", size ").append(src.w)
              .append(" by ").append(src.h).append(" percent")
              .append(", opacity ").append(src.opacity)
              .append(" percent");
            if (LiveStudioStore.sourceHasSound(src.type)) {
                sb.append(", volume ").append(src.volume)
                  .append(" percent")
                  .append(src.muted ? ", muted" : "")
                  .append(src.playing ? ", playing" : ", paused");
            }
            sb.append(". ");
        }
        sb.append(LAYER_MODEL);
        return sb.toString();
    }

    private static String positionWords(
            LiveStudioStore.Source src) {
        if (src.x == 0 && src.y == 0 && src.w == 100
                && src.h == 100) return "full screen";
        String horiz = src.x + src.w / 2 < 34 ? "left"
            : (src.x + src.w / 2 > 66 ? "right" : "centre");
        String vert = src.y + src.h / 2 < 34 ? "top"
            : (src.y + src.h / 2 > 66 ? "bottom" : "middle");
        return vert + " " + horiz + ", X " + src.x
            + " percent, Y " + src.y + " percent";
    }

    // -------------------------------------------------- sources
    private static Ui.Screen sourcesScreen(
            final MainActivity act, final String sceneId) {
        final LiveStudioStore.State st = state(act);
        final LiveStudioStore.Scene scene = st.sceneById(sceneId);
        Ui.Screen screen = new Ui.Screen(act, "Sources");
        if (scene == null) {
            screen.line("This scene no longer exists.");
            return screen;
        }
        screen.hint(LAYER_MODEL);
        for (int i = 0; i < scene.sources.size(); i++) {
            final LiveStudioStore.Source src =
                scene.sources.get(i);
            screen.button("Layer " + (i + 1) + ": " + src.name
                    + ", " + LiveStudioStore.sourceTypeWords(
                        src.type)
                    + ", " + (src.visible ? "shown" : "hidden"),
                new Ui.Action() {
                    public void run() {
                        act.navShowScreen(sourceEditScreen(act,
                            sceneId, src.id));
                    }
                });
        }
        // An admitted guest is one live connection, reusable as
        // a source in any number of scenes with its own
        // position/size in each (small beside the host in a
        // Talk scene, full screen in a Guest scene). Switching
        // scenes never disconnects or re-invites the guest.
        LiveStudioGuests guestEngine = LiveStudioGuests.get();
        if (guestEngine.isSessionOpen()
                && guestEngine.isHostMode()) {
            boolean anyGuestButton = false;
            for (final LiveStudioGuests.Guest g
                    : guestEngine.guestList()) {
                if (!"admitted".equals(g.state)) continue;
                boolean inScene = false;
                for (LiveStudioStore.Source src : scene.sources) {
                    if (LiveStudioStore.SRC_GUEST.equals(src.type)
                            && g.guestId.equals(src.guestId)) {
                        inScene = true;
                    }
                }
                if (g.cameraOn && !inScene) {
                    if (!anyGuestButton) {
                        screen.subheading(
                            "Add an admitted guest to this scene");
                        anyGuestButton = true;
                    }
                    screen.button("Add " + g.name
                            + " camera to this scene, small",
                        new Ui.Action() {
                            public void run() {
                                addGuestToScene(act, g, scene,
                                    false);
                                screen.ok(g.name + " camera added "
                                    + "small to " + scene.name
                                    + ". The guest stays connected; "
                                    + "arrange position and size in "
                                    + "Sources.");
                                act.replaceCurrentPreservingFocus(
                                    sourcesScreen(act, sceneId));
                            }
                        });
                    screen.button("Add " + g.name
                            + " camera to this scene, full screen",
                        new Ui.Action() {
                            public void run() {
                                addGuestToScene(act, g, scene,
                                    true);
                                screen.ok(g.name + " camera added "
                                    + "full screen to " + scene.name
                                    + ". The guest stays connected.");
                                act.replaceCurrentPreservingFocus(
                                    sourcesScreen(act, sceneId));
                            }
                        });
                } else if (!g.cameraOn) {
                    if (!anyGuestButton) {
                        screen.subheading(
                            "Add an admitted guest to this scene");
                        anyGuestButton = true;
                    }
                    screen.button("Add " + g.name
                            + " name banner to this scene",
                        new Ui.Action() {
                            public void run() {
                                addGuestBannerToScene(act, g,
                                    scene);
                                screen.ok(g.name + " name banner "
                                    + "added to " + scene.name
                                    + ". Their voice is already in "
                                    + "the stream.");
                                act.replaceCurrentPreservingFocus(
                                    sourcesScreen(act, sceneId));
                            }
                        });
                }
            }
        }
        screen.subheading("Add a source");
        String[][] types = {
            {LiveStudioStore.SRC_CAMERA_FRONT, "Front camera"},
            {LiveStudioStore.SRC_CAMERA_BACK, "Back camera"},
            {LiveStudioStore.SRC_SCREEN, "Phone screen"},
            {LiveStudioStore.SRC_IMAGE, "Picture or logo"},
            {LiveStudioStore.SRC_VIDEO, "Video file"},
            {LiveStudioStore.SRC_AUDIO, "Audio or music file"},
            {LiveStudioStore.SRC_TEXT, "Text"},
            {LiveStudioStore.SRC_TICKER, "Scrolling ticker text"},
            {LiveStudioStore.SRC_CLOCK, "Clock and date"},
            {LiveStudioStore.SRC_COUNTDOWN, "Countdown timer"},
            {LiveStudioStore.SRC_COLOR, "Colour background"},
        };
        for (final String[] t : types) {
            screen.button("Add " + t[1], new Ui.Action() {
                public void run() {
                    addSource(act, scene, t[0]);
                }
            });
        }
        undoRedoButtons(act, screen,
            new java.util.concurrent.Callable<Ui.Screen>() {
                public Ui.Screen call() {
                    return sourcesScreen(act, sceneId);
                }
            });
        return screen;
    }

    private static void addSource(final MainActivity act,
            LiveStudioStore.Scene scene, String type) {
        pushUndo(act);
        LiveStudioStore.Source src = new LiveStudioStore.Source();
        src.type = type;
        src.name = LiveStudioStore.sourceTypeWords(type);
        if (LiveStudioStore.SRC_IMAGE.equals(type)) {
            src.x = 82; src.y = 3; src.w = 15; src.h = 15;
        } else if (LiveStudioStore.SRC_TEXT.equals(type)) {
            src.text = "Your text";
            src.x = 5; src.y = 84; src.w = 70; src.h = 12;
        } else if (LiveStudioStore.SRC_TICKER.equals(type)) {
            src.text = "Welcome to Blind Communication World";
            src.x = 0; src.y = 94; src.w = 100; src.h = 6;
        } else if (LiveStudioStore.SRC_CLOCK.equals(type)) {
            src.x = 62; src.y = 3; src.w = 35; src.h = 8;
            src.fontSizePct = 4;
        } else if (LiveStudioStore.SRC_COUNTDOWN.equals(type)) {
            src.text = "Live in";
            src.x = 25; src.y = 42; src.w = 50; src.h = 14;
        } else if (LiveStudioStore.SRC_AUDIO.equals(type)) {
            src.w = 0; src.h = 0;
            src.loop = true;
        }
        scene.sources.add(src);
        save(act);
        LiveStudioEngine.get(act).sourcesChanged();
        if (LiveStudioStore.SRC_IMAGE.equals(type)
                || LiveStudioStore.SRC_VIDEO.equals(type)
                || LiveStudioStore.SRC_AUDIO.equals(type)) {
            pickFile(act, scene.id, src);
        } else if (LiveStudioStore.SRC_SCREEN.equals(type)
                && !LiveStudioEngine.get(act)
                    .isScreenConsentReady()) {
            requestScreenConsent(act);
            act.replaceCurrentPreservingFocus(
                sourcesScreen(act, scene.id));
        } else {
            act.replaceCurrentPreservingFocus(
                sourceEditScreen(act, scene.id, src.id));
        }
    }

    private static void pickFile(MainActivity act, String sceneId,
            LiveStudioStore.Source src) {
        pendingSceneId = sceneId;
        pendingSourceId = src.id;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        if (LiveStudioStore.SRC_IMAGE.equals(src.type)) {
            intent.setType("image/*");
            act.startActivityForResult(intent, REQ_IMAGE);
        } else if (LiveStudioStore.SRC_VIDEO.equals(src.type)) {
            intent.setType("video/*");
            act.startActivityForResult(intent, REQ_VIDEO);
        } else {
            intent.setType("audio/*");
            act.startActivityForResult(intent, REQ_AUDIO);
        }
    }

    private static final String[][] POSITION_PRESETS = {
        {"full", "Full screen"},
        {"top", "Top half"},
        {"bottom", "Bottom half"},
        {"left", "Left half"},
        {"right", "Right half"},
        {"centre", "Centre"},
        {"top-left", "Top left corner"},
        {"top-right", "Top right corner"},
        {"bottom-left", "Bottom left corner"},
        {"bottom-right", "Bottom right corner"},
    };

    private static void applyPositionPreset(
            LiveStudioStore.Source src, String preset) {
        if ("full".equals(preset)) {
            src.x = 0; src.y = 0; src.w = 100; src.h = 100;
        } else if ("top".equals(preset)) {
            src.x = 0; src.y = 0; src.w = 100; src.h = 50;
        } else if ("bottom".equals(preset)) {
            src.x = 0; src.y = 50; src.w = 100; src.h = 50;
        } else if ("left".equals(preset)) {
            src.x = 0; src.y = 0; src.w = 50; src.h = 100;
        } else if ("right".equals(preset)) {
            src.x = 50; src.y = 0; src.w = 50; src.h = 100;
        } else if ("centre".equals(preset)) {
            src.x = 25; src.y = 25; src.w = 50; src.h = 50;
        } else if ("top-left".equals(preset)) {
            src.x = 2; src.y = 2; src.w = 28; src.h = 28;
        } else if ("top-right".equals(preset)) {
            src.x = 70; src.y = 2; src.w = 28; src.h = 28;
        } else if ("bottom-left".equals(preset)) {
            src.x = 2; src.y = 70; src.w = 28; src.h = 28;
        } else if ("bottom-right".equals(preset)) {
            src.x = 70; src.y = 70; src.w = 28; src.h = 28;
        }
    }

    private static final String[] COLOR_NAMES = {
        "White", "Black", "Yellow", "Green", "Cyan", "Red",
        "Blue", "Orange", "Pink", "Dark blue background",
        "Dark green background", "Transparent"};
    private static final int[] COLOR_VALUES = {
        0xFFFFFFFF, 0xFF000000, 0xFFFFFF00, 0xFF00E676,
        0xFF00E5FF, 0xFFFF5252, 0xFF448AFF, 0xFFFF9100,
        0xFFFF4081, 0xFF10243E, 0xFF1E3A2A, 0x00000000};

    /**
     * Source edit hub (2026-12-26): summary, name, shown and
     * locked, then one button per section. The old single long
     * list is split into File/type, Position and size, Crop/
     * opacity/rotation, Text and colours, Sound and playback,
     * and Layer and more; every control keeps its old label
     * and behaviour inside its section.
     */
    private static Ui.Screen sourceEditScreen(
            final MainActivity act, final String sceneId,
            final String sourceId) {
        final LiveStudioStore.State st = state(act);
        final LiveStudioStore.Scene scene = st.sceneById(sceneId);
        final LiveStudioStore.Source src = scene == null ? null
            : scene.sourceById(sourceId);
        final LiveStudioEngine engine = LiveStudioEngine.get(act);
        Ui.Screen screen = new Ui.Screen(act,
            src == null ? "Source" : src.name);
        if (scene == null || src == null) {
            screen.line("This source no longer exists.");
            return screen;
        }
        screen.line(LiveStudioStore.sourceTypeWords(src.type)
            + ", " + (src.visible ? "shown" : "hidden")
            + ", " + positionWords(src) + ", size " + src.w
            + " by " + src.h + " percent.");
        if (src.x < 3 || src.y < 3 || src.x + src.w > 97
                || src.y + src.h > 97) {
            if (LiveStudioStore.SRC_TEXT.equals(src.type)
                    || LiveStudioStore.SRC_IMAGE.equals(src.type)) {
                screen.hint("Safe area warning: this is very "
                    + "close to the edge; some televisions and "
                    + "apps may cut it off.");
            }
        }
        final EditText nameField = screen.field("Source name",
            Ui.INPUT_TEXT);
        nameField.setText(src.name);
        screen.button("Save source name", new Ui.Action() {
            public void run() {
                pushUndo(act);
                String v = nameField.getText().toString().trim();
                if (!v.isEmpty()) src.name = v;
                save(act);
                act.replaceCurrentPreservingFocus(
                    sourceEditScreen(act, sceneId, sourceId));
            }
        });
        toggle(act, screen, "Shown in scene",
            new BoolGetter() {
                public boolean get() { return src.visible; }
            }, new BoolSetter() {
                public void set(boolean v) {
                    src.visible = v;
                    engine.sourcesChanged();
                }
            }, src.name + " is shown.",
            src.name + " is hidden. It stays saved.");
        toggle(act, screen, "Locked against changes",
            new BoolGetter() {
                public boolean get() { return src.locked; }
            }, new BoolSetter() {
                public void set(boolean v) { src.locked = v; }
            }, "Locked. Unlock to move or resize.",
            "Unlocked.");

        screen.subheading("Source sections");
        if (LiveStudioStore.SRC_IMAGE.equals(src.type)
                || LiveStudioStore.SRC_VIDEO.equals(src.type)
                || LiveStudioStore.SRC_AUDIO.equals(src.type)
                || LiveStudioStore.SRC_SCREEN.equals(src.type)
                || LiveStudioStore.SRC_CAMERA_FRONT
                    .equals(src.type)
                || LiveStudioStore.SRC_CAMERA_BACK
                    .equals(src.type)) {
            screen.button("File and type controls",
                new Ui.Action() {
                    public void run() {
                        act.navShowScreen(sourceSectionScreen(
                            act, sceneId, sourceId, "basic"));
                    }
                });
        }
        if (LiveStudioStore.sourceHasPicture(src.type)) {
            screen.button("Position and size", new Ui.Action() {
                public void run() {
                    act.navShowScreen(sourceSectionScreen(
                        act, sceneId, sourceId, "position"));
                }
            });
            screen.button("Crop, opacity and rotation",
                new Ui.Action() {
                    public void run() {
                        act.navShowScreen(sourceSectionScreen(
                            act, sceneId, sourceId, "crop"));
                    }
                });
        }
        if (LiveStudioStore.SRC_TEXT.equals(src.type)
                || LiveStudioStore.SRC_TICKER.equals(src.type)
                || LiveStudioStore.SRC_COUNTDOWN.equals(src.type)
                || LiveStudioStore.SRC_COLOR.equals(src.type)) {
            screen.button("Text and colours", new Ui.Action() {
                public void run() {
                    act.navShowScreen(sourceSectionScreen(
                        act, sceneId, sourceId, "text"));
                }
            });
        }
        if (LiveStudioStore.sourceHasSound(src.type)) {
            screen.button("Sound and playback", new Ui.Action() {
                public void run() {
                    act.navShowScreen(sourceSectionScreen(
                        act, sceneId, sourceId, "sound"));
                }
            });
        }
        screen.button("Layer and more", new Ui.Action() {
            public void run() {
                act.navShowScreen(sourceSectionScreen(
                    act, sceneId, sourceId, "layer"));
            }
        });
        undoRedoButtons(act, screen,
            new java.util.concurrent.Callable<Ui.Screen>() {
                public Ui.Screen call() {
                    return sourceEditScreen(act, sceneId, sourceId);
                }
            });
        return screen;
    }

    private static String sourceSectionTitle(String section) {
        if ("basic".equals(section)) {
            return "File and type controls";
        }
        if ("position".equals(section)) {
            return "Position and size";
        }
        if ("crop".equals(section)) {
            return "Crop, opacity and rotation";
        }
        if ("text".equals(section)) return "Text and colours";
        if ("sound".equals(section)) {
            return "Sound and playback";
        }
        return "Layer and more";
    }

    private static Ui.Screen sourceSectionScreen(
            final MainActivity act, final String sceneId,
            final String sourceId, final String section) {
        final LiveStudioStore.State st = state(act);
        final LiveStudioStore.Scene scene = st.sceneById(sceneId);
        final LiveStudioStore.Source src = scene == null ? null
            : scene.sourceById(sourceId);
        final LiveStudioEngine engine = LiveStudioEngine.get(act);
        Ui.Screen screen = new Ui.Screen(act,
            sourceSectionTitle(section));
        if (scene == null || src == null) {
            screen.line("This source no longer exists.");
            return screen;
        }
        screen.line(src.name + ", "
            + LiveStudioStore.sourceTypeWords(src.type) + ".");

        if ("basic".equals(section)) {
            if (LiveStudioStore.SRC_IMAGE.equals(src.type)
                    || LiveStudioStore.SRC_VIDEO.equals(src.type)
                    || LiveStudioStore.SRC_AUDIO
                        .equals(src.type)) {
                screen.button(src.uri.isEmpty()
                        ? "Choose file"
                        : "Choose a different file",
                    new Ui.Action() {
                        public void run() {
                            pickFile(act, sceneId, src);
                        }
                    });
            }
            if (LiveStudioStore.SRC_AUDIO.equals(src.type)
                    || LiveStudioStore.SRC_VIDEO.equals(src.type)) {
                toggle(act, screen, "Background audio channel",
                    new BoolGetter() {
                        public boolean get() {
                            return src.backgroundAudio;
                        }
                    }, new BoolSetter() {
                        public void set(boolean v) {
                            src.backgroundAudio = v;
                        }
                    }, src.name + " uses Background ducking "
                        + "settings in Audio mixer.",
                    src.name + " uses Music or Video ducking "
                        + "settings in Audio mixer.");
            }
            if (LiveStudioStore.SRC_SCREEN.equals(src.type)) {
                screen.hint("Viewers see everything on your "
                    + "phone screen, including notifications and "
                    + "anything you open. Turn on Do Not "
                    + "Disturb, and never open passwords or "
                    + "private messages while live.");
                screen.button("Allow screen capture again",
                    new Ui.Action() {
                        public void run() {
                            requestScreenConsent(act);
                        }
                    });
            }
            if (LiveStudioStore.SRC_CAMERA_FRONT
                        .equals(src.type)
                    || LiveStudioStore.SRC_CAMERA_BACK
                        .equals(src.type)) {
                toggle(act, screen, "Camera torch",
                    new BoolGetter() {
                        public boolean get() {
                            return engine.isTorchOn();
                        }
                    }, new BoolSetter() {
                        public void set(boolean v) {
                            engine.setTorch(v);
                        }
                    }, "Torch on.", "Torch off.");
                stepper(act, screen, "Camera zoom", "percent",
                    100, 400, 25,
                    new IntGetter() {
                        public int get() {
                            return engine.zoomPct();
                        }
                    }, new IntSetter() {
                        public void set(int v) {
                            engine.setZoomPct(v);
                        }
                    });
            }
            return screen;
        }

        if ("position".equals(section)
                || "crop".equals(section)) {
            if (!LiveStudioStore.sourceHasPicture(src.type)) {
                screen.line("This source has no picture to "
                    + "position.");
                return screen;
            }
            if (src.locked) {
                screen.line(src.name + " is locked against "
                    + "changes. Unlock it to move, resize or "
                    + "crop.");
                screen.button(
                    "Locked against changes: on. Tap to change",
                    new Ui.Action() {
                        public void run() {
                            src.locked = false;
                            save(act);
                            screen.ok("Unlocked.");
                            act.replaceCurrentPreservingFocus(
                                sourceSectionScreen(act, sceneId,
                                    sourceId, section));
                        }
                    });
                return screen;
            }
            if ("position".equals(section)) {
                String[] presetValues =
                    new String[POSITION_PRESETS.length];
                String[] presetWords =
                    new String[POSITION_PRESETS.length];
                for (int i = 0;
                        i < POSITION_PRESETS.length; i++) {
                    presetValues[i] = POSITION_PRESETS[i][0];
                    presetWords[i] = POSITION_PRESETS[i][1];
                }
                choice(act, screen, "Position preset",
                    presetValues, presetWords,
                    new java.util.concurrent.Callable<String>() {
                        public String call() { return "full"; }
                    }, null, new ChoiceSetter() {
                        public void set(String v) {
                            pushUndo(act);
                            applyPositionPreset(src, v);
                            engine.sourcesChanged();
                        }
                    });
                stepper(act, screen, "X position from left",
                    "percent", 0, 100, 1,
                    new IntGetter() {
                        public int get() { return src.x; }
                    }, new IntSetter() {
                        public void set(int v) { src.x = v; }
                    });
                stepper(act, screen, "Y position from top",
                    "percent", 0, 100, 1,
                    new IntGetter() {
                        public int get() { return src.y; }
                    }, new IntSetter() {
                        public void set(int v) { src.y = v; }
                    });
                stepper(act, screen, "Width", "percent",
                    1, 100, 1,
                    new IntGetter() {
                        public int get() { return src.w; }
                    }, new IntSetter() {
                        public void set(int v) { src.w = v; }
                    });
                stepper(act, screen, "Height", "percent",
                    1, 100, 1,
                    new IntGetter() {
                        public int get() { return src.h; }
                    }, new IntSetter() {
                        public void set(int v) { src.h = v; }
                    });
            } else {
                stepper(act, screen, "Crop left", "percent",
                    0, 49, 1,
                    new IntGetter() {
                        public int get() { return src.cropLeft; }
                    }, new IntSetter() {
                        public void set(int v) {
                            src.cropLeft = v;
                        }
                    });
                stepper(act, screen, "Crop right", "percent",
                    0, 49, 1,
                    new IntGetter() {
                        public int get() {
                            return src.cropRight;
                        }
                    }, new IntSetter() {
                        public void set(int v) {
                            src.cropRight = v;
                        }
                    });
                stepper(act, screen, "Crop top", "percent",
                    0, 49, 1,
                    new IntGetter() {
                        public int get() { return src.cropTop; }
                    }, new IntSetter() {
                        public void set(int v) {
                            src.cropTop = v;
                        }
                    });
                stepper(act, screen, "Crop bottom", "percent",
                    0, 49, 1,
                    new IntGetter() {
                        public int get() {
                            return src.cropBottom;
                        }
                    }, new IntSetter() {
                        public void set(int v) {
                            src.cropBottom = v;
                        }
                    });
                stepper(act, screen, "Opacity", "percent",
                    0, 100, 5,
                    new IntGetter() {
                        public int get() { return src.opacity; }
                    }, new IntSetter() {
                        public void set(int v) {
                            src.opacity = v;
                        }
                    });
                stepper(act, screen, "Rotation", "degrees",
                    -180, 180, 5,
                    new IntGetter() {
                        public int get() { return src.rotation; }
                    }, new IntSetter() {
                        public void set(int v) {
                            src.rotation = v;
                        }
                    });
                toggle(act, screen, "Mirror left-right",
                    new BoolGetter() {
                        public boolean get() {
                            return src.flipHorizontal;
                        }
                    }, new BoolSetter() {
                        public void set(boolean v) {
                            src.flipHorizontal = v;
                        }
                    }, "Mirrored.", "Mirror off.");
                screen.button("Reset position and crop",
                    new Ui.Action() {
                        public void run() {
                            pushUndo(act);
                            applyPositionPreset(src, "full");
                            src.cropLeft = src.cropRight = 0;
                            src.cropTop = src.cropBottom = 0;
                            src.opacity = 100;
                            src.rotation = 0;
                            src.flipHorizontal = false;
                            save(act);
                            engine.sourcesChanged();
                            act.replaceCurrentPreservingFocus(
                                sourceSectionScreen(act, sceneId,
                                    sourceId, section));
                        }
                    });
            }
            return screen;
        }

        if ("text".equals(section)) {
            if (LiveStudioStore.SRC_TEXT.equals(src.type)
                    || LiveStudioStore.SRC_TICKER.equals(src.type)
                    || LiveStudioStore.SRC_COUNTDOWN
                        .equals(src.type)) {
                final EditText textField = screen.field(
                    LiveStudioStore.SRC_COUNTDOWN.equals(src.type)
                        ? "Countdown label" : "Text to show",
                    Ui.INPUT_TEXT);
                textField.setText(src.text);
                screen.button("Save text", new Ui.Action() {
                    public void run() {
                        pushUndo(act);
                        src.text = textField.getText().toString();
                        save(act);
                        engine.sourcesChanged();
                        screen.ok("Text saved.");
                    }
                });
                stepper(act, screen, "Text size",
                    "percent of height", 2, 20, 1,
                    new IntGetter() {
                        public int get() {
                            return src.fontSizePct;
                        }
                    }, new IntSetter() {
                        public void set(int v) {
                            src.fontSizePct = v;
                        }
                    });
                colorChoice(act, screen, "Text colour", true,
                    src);
                colorChoice(act, screen, "Background colour",
                    false, src);
            }
            if (LiveStudioStore.SRC_COLOR.equals(src.type)) {
                colorChoice(act, screen, "Background colour",
                    false, src);
            }
            if (LiveStudioStore.SRC_TICKER.equals(src.type)) {
                stepper(act, screen, "Ticker speed", "of 10",
                    1, 10, 1,
                    new IntGetter() {
                        public int get() {
                            return src.tickerSpeed;
                        }
                    }, new IntSetter() {
                        public void set(int v) {
                            src.tickerSpeed = v;
                        }
                    });
            }
            if (LiveStudioStore.SRC_COUNTDOWN.equals(src.type)) {
                stepper(act, screen, "Countdown length",
                    "seconds", 10, 3600, 10,
                    new IntGetter() {
                        public int get() {
                            return src.countdownSec;
                        }
                    }, new IntSetter() {
                        public void set(int v) {
                            src.countdownSec = v;
                        }
                    });
                screen.button("Restart countdown now",
                    new Ui.Action() {
                        public void run() {
                            engine.resetCountdown(src.id);
                            screen.ok("Countdown restarted at "
                                + src.countdownSec + " seconds.");
                        }
                    });
            }
            return screen;
        }

        if ("sound".equals(section)) {
            if (!LiveStudioStore.sourceHasSound(src.type)) {
                screen.line("This source has no sound.");
                return screen;
            }
            stepper(act, screen, "Volume", "percent",
                0, 100, 5,
                new IntGetter() {
                    public int get() { return src.volume; }
                }, new IntSetter() {
                    public void set(int v) { src.volume = v; }
                });
            toggle(act, screen, "Muted",
                new BoolGetter() {
                    public boolean get() { return src.muted; }
                }, new BoolSetter() {
                    public void set(boolean v) {
                        src.muted = v;
                    }
                }, src.name + " muted. Picture still shows.",
                src.name + " sound on.");
            toggle(act, screen, "Playing",
                new BoolGetter() {
                    public boolean get() { return src.playing; }
                }, new BoolSetter() {
                    public void set(boolean v) {
                        src.playing = v;
                        engine.sourcesChanged();
                    }
                }, src.name + " playing.",
                src.name + " paused.");
            toggle(act, screen, "Repeat when finished",
                new BoolGetter() {
                    public boolean get() { return src.loop; }
                }, new BoolSetter() {
                    public void set(boolean v) {
                        src.loop = v;
                        engine.sourcesChanged();
                    }
                }, "Will repeat.", "Will play once.");
            stepper(act, screen, "Start trim", "seconds",
                0, 3600, 5,
                new IntGetter() {
                    public int get() {
                        return src.trimStartSec;
                    }
                }, new IntSetter() {
                    public void set(int v) {
                        src.trimStartSec = v;
                        engine.sourcesChanged();
                    }
                });
            stepper(act, screen,
                "End trim, zero means to the end", "seconds",
                0, 7200, 5,
                new IntGetter() {
                    public int get() { return src.trimEndSec; }
                }, new IntSetter() {
                    public void set(int v) {
                        src.trimEndSec = v;
                        engine.sourcesChanged();
                    }
                });
            screen.hint("Volume zero sends the picture with no "
                + "sound. An audio file sends sound only.");
            return screen;
        }

        // Layer and more.
        final int index = scene.sources.indexOf(src);
        if (index < scene.sources.size() - 1) {
            screen.button("Bring one layer forward",
                new Ui.Action() {
                    public void run() {
                        pushUndo(act);
                        scene.sources.remove(index);
                        scene.sources.add(index + 1, src);
                        save(act);
                        act.replaceCurrentPreservingFocus(
                            sourceSectionScreen(act, sceneId,
                                sourceId, section));
                    }
                });
        }
        if (index > 0) {
            screen.button("Send one layer back", new Ui.Action() {
                public void run() {
                    pushUndo(act);
                    scene.sources.remove(index);
                    scene.sources.add(index - 1, src);
                    save(act);
                    act.replaceCurrentPreservingFocus(
                        sourceSectionScreen(act, sceneId,
                            sourceId, section));
                }
            });
        }
        screen.button("Duplicate source", new Ui.Action() {
            public void run() {
                pushUndo(act);
                scene.sources.add(src.copy());
                save(act);
                engine.sourcesChanged();
                act.navBack();
            }
        });
        screen.button("Delete source", new Ui.Action() {
            public void run() {
                Ui.confirm(act, "Delete source " + src.name + "?",
                    new Ui.Action() {
                        public void run() {
                            pushUndo(act);
                            scene.sources.remove(src);
                            save(act);
                            engine.sourcesChanged();
                            // Leave this section and the
                            // deleted source's hub together.
                            act.navBack();
                            act.navBack();
                        }
                    });
            }
        });
        undoRedoButtons(act, screen,
            new java.util.concurrent.Callable<Ui.Screen>() {
                public Ui.Screen call() {
                    return sourceSectionScreen(act, sceneId,
                        sourceId, section);
                }
            });
        return screen;
    }

    private static void colorChoice(final MainActivity act,
            Ui.Screen screen, String label,
            final boolean textColor,
            final LiveStudioStore.Source src) {
        String[] values = new String[COLOR_NAMES.length];
        for (int i = 0; i < values.length; i++) {
            values[i] = String.valueOf(i);
        }
        choice(act, screen, label, values, COLOR_NAMES,
            new java.util.concurrent.Callable<String>() {
                public String call() {
                    int current = textColor ? src.textColor
                        : src.backColor;
                    for (int i = 0; i < COLOR_VALUES.length; i++) {
                        if (COLOR_VALUES[i] == current) {
                            return String.valueOf(i);
                        }
                    }
                    return "0";
                }
            }, null, new ChoiceSetter() {
                public void set(String v) {
                    int color = COLOR_VALUES[
                        Integer.parseInt(v)];
                    if (textColor) src.textColor = color;
                    else src.backColor = color;
                }
            });
    }

    // ---------------------------------------------------- mixer
    /** Ducking controls for one target channel. */
    private static void duckControls(final MainActivity act,
            Ui.Screen screen, final String target,
            final LiveStudioStore.Duck d) {
        toggle(act, screen, target
                + " ducking while speaking",
            new BoolGetter() {
                public boolean get() { return d.on; }
            }, new BoolSetter() {
                public void set(boolean v) { d.on = v; }
            }, target + " will lower under speech to its "
                + "speaking volume below.",
            target + " ducking off. It stays at its normal "
                + "volume.");
        toggle(act, screen, target
                + " duck when host speaks",
            new BoolGetter() {
                public boolean get() { return d.triggerHost; }
            }, new BoolSetter() {
                public void set(boolean v) {
                    d.triggerHost = v;
                }
            }, target + " ducks when you speak.",
            target + " does not duck for your voice.");
        toggle(act, screen, target
                + " duck when guest speaks",
            new BoolGetter() {
                public boolean get() { return d.triggerGuest; }
            }, new BoolSetter() {
                public void set(boolean v) {
                    d.triggerGuest = v;
                }
            }, target + " ducks when a guest speaks.",
            target + " does not duck for guest voices.");
        toggle(act, screen, target
                + " duck during hold to talk",
            new BoolGetter() {
                public boolean get() { return d.triggerHold; }
            }, new BoolSetter() {
                public void set(boolean v) {
                    d.triggerHold = v;
                }
            }, target + " ducks immediately while Hold to "
                + "talk is held, then restores exactly.",
            target + " does not duck for Hold to talk.");
        stepper(act, screen, target
                + " volume while speaking, percent of "
                + "normal volume",
            "percent", 0, 100, 5,
            new IntGetter() {
                public int get() { return d.levelPct; }
            }, new IntSetter() {
                public void set(int v) { d.levelPct = v; }
            });
        stepper(act, screen, target + " fade down time",
            "milliseconds", 0, 2000, 50,
            new IntGetter() {
                public int get() { return d.fadeDownMs; }
            }, new IntSetter() {
                public void set(int v) { d.fadeDownMs = v; }
            });
        stepper(act, screen, target + " fade up time",
            "milliseconds", 0, 5000, 100,
            new IntGetter() {
                public int get() { return d.fadeUpMs; }
            }, new IntSetter() {
                public void set(int v) { d.fadeUpMs = v; }
            });
    }

    private static String mixerSummary(
            LiveStudioStore.Settings s) {
        return s.masterVolume + "/" + s.micVolume + "/"
            + s.micMuted + "/" + s.videoVolume + "/"
            + s.videoMuted + "/" + s.musicVolume + "/"
            + s.musicMuted + "/" + s.readerMute + "/"
            + s.musicDuck.on + s.videoDuck.on
            + s.backgroundDuck.on + "/" + s.holdDuckPct
            + "/" + s.internalAudioOn + s.internalVolume
            + s.internalMuted + s.bgMusicMonitorOn;
    }

    /**
     * Audio mixer hub (2026-12-26): levels button, then
     * Volume and microphone, Ducking, Reader mute, sound
     * sources and guests as separate sections instead of one
     * long list. Every control keeps its old label/behaviour.
     */
    private static Ui.Screen mixerScreen(final MainActivity act) {
        final LiveStudioStore.State st = state(act);
        final LiveStudioStore.Settings s = st.settings;
        final LiveStudioEngine engine = LiveStudioEngine.get(act);
        final String builtSummary = mixerSummary(s);
        final Ui.Screen screen = new Ui.Screen(act, "Audio mixer");
        screen.onResume = new Runnable() {
            public void run() {
                if (!builtSummary.equals(
                        mixerSummary(state(act).settings))
                        && act.isCurrent(screen)) {
                    act.replaceCurrentPreservingFocus(
                        mixerScreen(act));
                }
            }
        };
        screen.button("Hear current levels", new Ui.Action() {
            public void run() {
                screen.ok("Microphone level "
                    + engine.micPeakPct() + " percent. Master "
                    + "level " + engine.masterPeakPct()
                    + " percent."
                    + (engine.isLive() || engine.isRecording()
                        ? ""
                        : " Levels move while live or recording."));
            }
        });
        screen.subheading("Mixer sections");
        screen.button("Volume and microphone, master "
                + s.masterVolume + " percent, microphone "
                + (s.micMuted ? "muted" : "open"),
            new Ui.Action() {
                public void run() {
                    act.navShowScreen(
                        mixerSectionScreen(act, "volume"));
                }
            });
        screen.button("Ducking. "
                + duckWords("Music", s.musicVolume,
                    s.musicDuck)
                + ". "
                + duckWords("Video", s.videoVolume,
                    s.videoDuck)
                + ". "
                + duckWords("Background", s.musicVolume,
                    s.backgroundDuck),
            new Ui.Action() {
                public void run() {
                    act.navShowScreen(
                        mixerSectionScreen(act, "ducking"));
                }
            });
        screen.button("Reader mute: "
                + (s.readerMute ? "on" : "off"),
            new Ui.Action() {
                public void run() {
                    act.navShowScreen(
                        mixerSectionScreen(act, "reader"));
                }
            });
        screen.button("Sound sources in the on-air scene",
            new Ui.Action() {
                public void run() {
                    act.navShowScreen(
                        mixerSectionScreen(act, "sources"));
                }
            });
        screen.button("Guests in your stream", new Ui.Action() {
            public void run() {
                act.navShowScreen(
                    mixerSectionScreen(act, "guests"));
            }
        });
        screen.button("Internal audio, other-app sound: "
                + (s.internalAudioOn ? "on" : "off"),
            new Ui.Action() {
                public void run() {
                    act.navShowScreen(internalAudioScreen(act));
                }
            });
        screen.button("Background music status and monitor",
            new Ui.Action() {
                public void run() {
                    act.navShowScreen(
                        backgroundMusicScreen(act));
                }
            });
        screen.hint("Internal audio can bring in other-app "
            + "sound that Android and that app allow to "
            + "capture; it cannot separate or capture apps "
            + "that block it. Headphones keep your screen "
            + "reader out of the microphone.");
        return screen;
    }

    private static String mixerSectionTitle(String section) {
        if ("volume".equals(section)) {
            return "Volume and microphone";
        }
        if ("ducking".equals(section)) return "Ducking";
        if ("reader".equals(section)) return "Reader mute";
        if ("sources".equals(section)) {
            return "Sound sources in the on-air scene";
        }
        return "Guests in your stream";
    }

    private static Ui.Screen mixerSectionScreen(
            final MainActivity act, final String section) {
        final LiveStudioStore.State st = state(act);
        final LiveStudioStore.Settings s = st.settings;
        final LiveStudioEngine engine = LiveStudioEngine.get(act);
        final Ui.Screen screen = new Ui.Screen(act,
            mixerSectionTitle(section));

        if ("volume".equals(section)) {
            screen.button("Hear current levels", new Ui.Action() {
                public void run() {
                    screen.ok("Microphone level "
                        + engine.micPeakPct() + " percent. "
                        + "Master level "
                        + engine.masterPeakPct() + " percent."
                        + (engine.isLive()
                                || engine.isRecording()
                            ? ""
                            : " Levels move while live or "
                                + "recording."));
                }
            });
            stepper(act, screen, "Master volume", "percent",
                0, 100, 5,
                new IntGetter() {
                    public int get() { return s.masterVolume; }
                }, new IntSetter() {
                    public void set(int v) {
                        s.masterVolume = v;
                    }
                });
            stepper(act, screen, "Microphone volume", "percent",
                0, 150, 5,
                new IntGetter() {
                    public int get() { return s.micVolume; }
                }, new IntSetter() {
                    public void set(int v) { s.micVolume = v; }
                });
            toggle(act, screen, "Microphone muted",
                new BoolGetter() {
                    public boolean get() { return s.micMuted; }
                }, new BoolSetter() {
                    public void set(boolean v) {
                        s.micMuted = v;
                    }
                }, "Microphone muted. Hold to talk still opens "
                    + "it while held.",
                "Microphone open.");
            screen.subheading(
                "Video and music channels, all scenes");
            stepper(act, screen, "Video normal volume", "percent",
                0, 150, 5,
                new IntGetter() {
                    public int get() { return s.videoVolume; }
                }, new IntSetter() {
                    public void set(int v) {
                        s.videoVolume = v;
                    }
                });
            toggle(act, screen, "Video muted",
                new BoolGetter() {
                    public boolean get() { return s.videoMuted; }
                }, new BoolSetter() {
                    public void set(boolean v) {
                        s.videoMuted = v;
                    }
                }, "Video sound muted in every scene.",
                "Video sound on.");
            stepper(act, screen, "Music normal volume", "percent",
                0, 150, 5,
                new IntGetter() {
                    public int get() { return s.musicVolume; }
                }, new IntSetter() {
                    public void set(int v) {
                        s.musicVolume = v;
                    }
                });
            toggle(act, screen, "Music muted",
                new BoolGetter() {
                    public boolean get() { return s.musicMuted; }
                }, new BoolSetter() {
                    public void set(boolean v) {
                        s.musicMuted = v;
                    }
                }, "Music muted in every scene.",
                "Music on.");
            screen.hint("Mixer channels are global across "
                + "scenes: host microphone, each guest, video "
                + "and music stay as set when you switch scene, "
                + "unless you change them here or enabled Scene "
                + "audio behaviour for that scene.");
            return screen;
        }

        if ("ducking".equals(section)) {
            final String builtSummary = mixerSummary(s);
            screen.onResume = new Runnable() {
                public void run() {
                    if (!builtSummary.equals(mixerSummary(
                            state(act).settings))
                            && act.isCurrent(screen)) {
                        act.replaceCurrentPreservingFocus(
                            mixerSectionScreen(act, section));
                    }
                }
            };
            screen.hint("Ducking lowers sound while you speak, "
                + "then restores it exactly. Each target below "
                + "speaks its normal volume and its volume "
                + "while speaking. Normal volumes are set in "
                + "Volume and microphone: Music normal volume "
                + "also covers Background, Video normal volume "
                + "covers video. Speaking volume is a percent "
                + "of that normal volume. Default: ducking on, "
                + "speaking volume 25 percent of normal. Hold "
                + "to talk lowers immediately and restores the "
                + "exact previous level.");
            duckTargetButton(act, screen, "Music", s.musicDuck);
            duckTargetButton(act, screen, "Video", s.videoDuck);
            duckTargetButton(act, screen, "Background",
                s.backgroundDuck);
            stepper(act, screen,
                "Volume while holding Hold to talk, percent "
                    + "of normal volume",
                "percent", 0, 100, 5,
                new IntGetter() {
                    public int get() { return s.holdDuckPct; }
                }, new IntSetter() {
                    public void set(int v) {
                        s.holdDuckPct = v;
                    }
                });
            screen.hint("While Hold to talk is held, the "
                + "lower of this level and the speaking level "
                + "applies. Release restores the exact normal "
                + "volume.");
            return screen;
        }

        if ("reader".equals(section)) {
            screen.hint("Reader mute is off by default. When "
                + "on, your microphone is muted only while your "
                + "screen reader is speaking, so viewers do not "
                + "hear it. Your own voice in that same moment "
                + "is muted too. With headphones the reader is "
                + "already private, so no muting is needed.");
            toggle(act, screen, "Reader mute",
                new BoolGetter() {
                    public boolean get() { return s.readerMute; }
                }, new BoolSetter() {
                    public void set(boolean v) {
                        s.readerMute = v;
                        save(act);
                        engine.refreshReaderMute();
                    }
                }, "Reader mute on. Swiping will briefly mute "
                    + "only your microphone while the reader "
                    + "speaks.",
                "Reader mute off. Your microphone will not "
                    + "mute by itself.");
            toggle(act, screen,
                "No reader muting while headphones are in use",
                new BoolGetter() {
                    public boolean get() {
                        return s.readerMuteHeadphonesExempt;
                    }
                }, new BoolSetter() {
                    public void set(boolean v) {
                        s.readerMuteHeadphonesExempt = v;
                        save(act);
                        engine.refreshReaderMute();
                    }
                }, "With headphones, your mic stays open.",
                "Reader mute applies even with headphones.");
            return screen;
        }

        if ("sources".equals(section)) {
            LiveStudioStore.Scene scene = st.sceneById(
                engine.currentSceneId());
            boolean any = false;
            if (scene != null) {
                for (final LiveStudioStore.Source src
                        : scene.sources) {
                    if (!LiveStudioStore.sourceHasSound(src.type)
                            || LiveStudioStore.SRC_GUEST.equals(
                                src.type)) {
                        // Guest sound is mixed per guest, not
                        // per scene source, so it stays the
                        // same in every scene.
                        continue;
                    }
                    any = true;
                    stepper(act, screen, src.name + " volume",
                        "percent", 0, 100, 5,
                        new IntGetter() {
                            public int get() {
                                return src.volume;
                            }
                        }, new IntSetter() {
                            public void set(int v) {
                                src.volume = v;
                            }
                        });
                    toggle(act, screen, src.name + " muted",
                        new BoolGetter() {
                            public boolean get() {
                                return src.muted;
                            }
                        }, new BoolSetter() {
                            public void set(boolean v) {
                                src.muted = v;
                            }
                        }, src.name + " muted.",
                        src.name + " sound on.");
                }
            }
            if (!any) {
                screen.line("No video or audio sources in this "
                    + "scene. Add one from Sources.");
            }
            return screen;
        }

        // Guests in your stream.
        LiveStudioGuests guestEngine = LiveStudioGuests.get();
        if (guestEngine.isSessionOpen()
                && guestEngine.isHostMode()) {
            boolean anyGuest = false;
            for (final LiveStudioGuests.Guest g
                    : guestEngine.guestList()) {
                if (!"admitted".equals(g.state)) continue;
                anyGuest = true;
                stepper(act, screen,
                    g.name + " volume in stream", "percent",
                    0, 150, 10,
                    new IntGetter() {
                        public int get() { return g.volume; }
                    }, new IntSetter() {
                        public void set(int v) { g.volume = v; }
                    });
                toggle(act, screen, g.name + " muted",
                    new BoolGetter() {
                        public boolean get() {
                            return g.mutedByHost;
                        }
                    }, new BoolSetter() {
                        public void set(boolean v) {
                            guestEngine.hostMuteGuest(
                                g.guestId, v);
                        }
                    }, g.name + " muted. Viewers no longer hear "
                        + "them.",
                    g.name + " unmuted.");
            }
            if (!anyGuest) {
                screen.line("No guests admitted yet. Admit "
                    + "guests in Guests; each admitted guest "
                    + "gets volume and mute here.");
            }
            screen.hint("Guest volume and mute here apply in "
                + "every scene. Guest camera position and size "
                + "are set per scene in Sources.");
        } else {
            screen.line("No guest session is open. Admitted "
                + "guests get volume and mute here.");
            addGuestsButton(act, screen);
        }
        return screen;
    }

    private static int duckNormalPct(
            LiveStudioStore.Settings s, String target) {
        return "Video".equals(target)
            ? s.videoVolume : s.musicVolume;
    }

    private static void duckTargetButton(
            final MainActivity act, Ui.Screen screen,
            final String target, LiveStudioStore.Duck d) {
        LiveStudioStore.Settings s = state(act).settings;
        screen.button(target + " ducking: "
                + (d.on ? "on" : "off") + ". "
                + duckWords(target, duckNormalPct(s, target), d)
                + ". Tap to change",
            new Ui.Action() {
                public void run() {
                    act.navShowScreen(
                        duckTargetScreen(act, target));
                }
            });
    }

    private static Ui.Screen duckTargetScreen(
            final MainActivity act, final String target) {
        LiveStudioStore.Settings s = state(act).settings;
        Ui.Screen screen = new Ui.Screen(act,
            target + " ducking");
        LiveStudioStore.Duck d = "Music".equals(target)
            ? s.musicDuck
            : ("Video".equals(target)
                ? s.videoDuck : s.backgroundDuck);
        screen.line(duckWords(target,
            duckNormalPct(s, target), d) + ".");
        screen.hint("Normal volume is set in Audio mixer, "
            + "Volume and microphone"
            + ("Background".equals(target)
                ? ": Background uses Music normal volume."
                : ".")
            + " Speaking volume below is a percent of that "
            + "normal volume, and the normal volume returns "
            + "exactly when speech stops.");
        duckControls(act, screen, target, d);
        return screen;
    }

    // --------------------------------------------- destinations
    private static Ui.Screen destinationsScreen(
            final MainActivity act) {
        final LiveStudioStore.State st = state(act);
        final LiveStudioEngine engine = LiveStudioEngine.get(act);
        Ui.Screen screen = new Ui.Screen(act, "Destinations");
        screen.hint("Each destination is saved once. A connected "
            + "YouTube channel sets title, description, privacy "
            + "and category in BCW. A stream-key destination keeps "
            + "its key encrypted on this phone. Switch on the "
            + "ones for your next stream; one Go live starts them "
            + "all. The same stream is sent to each, so upload "
            + "adds up per destination.");
        for (final LiveStudioStore.Destination d
                : st.destinations) {
            String status = engine.isDestinationLive(d.id)
                ? "live now"
                : (!d.enabled ? "switched off"
                    : (d.ready() ? "ready" : "not ready"));
            screen.button(d.name + ", "
                    + (d.isYouTubeConnect()
                        ? "YouTube connected channel"
                        : LiveStudioStore.platformWords(d.platform)
                            + " stream key")
                    + ", " + status,
                new Ui.Action() {
                    public void run() {
                        act.navShowScreen(
                            destinationEditScreen(act, d.id));
                    }
                });
        }
        screen.subheading("Add a destination");
        screen.button("Add YouTube connected channel",
            new Ui.Action() {
                public void run() {
                    LiveStudioStore.Destination d =
                        new LiveStudioStore.Destination();
                    d.platform = "youtube";
                    d.kind = "youtube_connect";
                    d.name = "YouTube connected channel";
                    d.privacy = "public";
                    d.category = "Entertainment";
                    d.categoryId = "24";
                    st.destinations.add(d);
                    save(act);
                    act.navShowScreen(
                        destinationEditScreen(act, d.id));
                }
            });
        for (final String[] p : LiveStudioStore.PLATFORMS) {
            screen.button("Add " + p[1]
                    + ("youtube".equals(p[0])
                        ? " stream key" : ""), new Ui.Action() {
                public void run() {
                    LiveStudioStore.Destination d =
                        new LiveStudioStore.Destination();
                    d.platform = p[0];
                    d.name = p[1];
                    d.serverUrl = p[2];
                    st.destinations.add(d);
                    save(act);
                    act.navShowScreen(
                        destinationEditScreen(act, d.id));
                }
            });
        }
        return screen;
    }

    private static Ui.Screen destinationEditScreen(
            final MainActivity act, final String destinationId) {
        final LiveStudioStore.State st = state(act);
        final LiveStudioStore.Destination d =
            st.destinationById(destinationId);
        final LiveStudioEngine engine = LiveStudioEngine.get(act);
        Ui.Screen screen = new Ui.Screen(act,
            d == null ? "Destination" : d.name);
        if (d == null) {
            screen.line("This destination no longer exists.");
            return screen;
        }
        if (d.isYouTubeConnect()) {
            return youtubeDestinationEditScreen(act, d.id);
        }
        String note = "";
        for (String[] p : LiveStudioStore.PLATFORMS) {
            if (p[0].equals(d.platform)) note = p[3];
        }
        screen.line(LiveStudioStore.platformWords(d.platform)
            + ". " + note);
        screen.line(d.ready()
            ? "Ready: server address and stream key are saved."
            : "Not ready: a server address starting with "
                + "rtmp:// or rtmps:// and your stream key are "
                + "needed.");
        toggle(act, screen, "Use for next stream",
            new BoolGetter() {
                public boolean get() { return d.enabled; }
            }, new BoolSetter() {
                public void set(boolean v) { d.enabled = v; }
            }, d.name + " will start with Go live.",
            d.name + " will not start.");
        final EditText nameField = screen.field("Name",
            Ui.INPUT_TEXT);
        nameField.setText(d.name);
        final EditText serverField = screen.field(
            "Server address, rtmp or rtmps", Ui.INPUT_TEXT);
        serverField.setText(d.serverUrl);
        final EditText keyField = screen.field(
            "Stream key, hidden while typing",
            Ui.INPUT_PASSWORD);
        keyField.setText(d.streamKey);
        screen.hint("Your stream key is like a password. It is "
            + "stored encrypted on this phone, never shown in "
            + "the preview, and never sent anywhere except to "
            + "this destination when you go live. Never share it. "
            + "Honest limit: a stream key alone cannot read "
            + "live comments, title or privacy on the platform; "
            + "those stay on the platform page. Live comments "
            + "in BCW work only with a connected YouTube "
            + "channel.");
        final EditText titleField = screen.field(
            "Stream title, for your record", Ui.INPUT_TEXT);
        titleField.setText(d.title);
        final EditText descField = screen.field(
            "Description, for your record", Ui.INPUT_MULTILINE);
        descField.setText(d.description);
        choice(act, screen, "Privacy, set on the platform page",
            new String[]{"public", "unlisted", "private"},
            new String[]{"Public", "Unlisted", "Private"},
            new java.util.concurrent.Callable<String>() {
                public String call() { return d.privacy; }
            }, null, new ChoiceSetter() {
                public void set(String v) { d.privacy = v; }
            });
        final EditText categoryField = screen.field(
            "Category, for your record", Ui.INPUT_TEXT);
        categoryField.setText(d.category);
        final Ui.Screen screenRef = screen;
        screen.button("Save destination", new Ui.Action() {
            public void run() {
                d.name = nameField.getText().toString().trim()
                    .isEmpty() ? d.name
                    : nameField.getText().toString().trim();
                d.serverUrl = serverField.getText().toString()
                    .trim();
                d.streamKey = keyField.getText().toString().trim();
                d.title = titleField.getText().toString();
                d.description = descField.getText().toString();
                d.category = categoryField.getText().toString();
                save(act);
                screenRef.ok(d.ready()
                    ? "Saved. " + d.name + " is ready."
                    : "Saved, but not ready yet: check the "
                        + "server address and stream key.");
            }
        });
        screen.button("Copy stream title", new Ui.Action() {
            public void run() {
                copyText(act, screenRef, "Stream title",
                    titleField.getText().toString());
            }
        });
        screen.button("Copy description", new Ui.Action() {
            public void run() {
                copyText(act, screenRef, "Description",
                    descField.getText().toString());
            }
        });
        if (!platformSetupUrl(d.platform).isEmpty()) {
            screen.button("Open platform setup", new Ui.Action() {
                public void run() {
                    openPlatformSetup(act, screenRef, d.platform);
                }
            });
        }
        screen.button("Test connection, does not go live",
            new Ui.Action() {
                public void run() {
                    final String url = serverField.getText()
                        .toString().trim();
                    if (url.isEmpty()) {
                        screenRef.err("Enter the server address "
                            + "first.");
                        return;
                    }
                    screenRef.info("Testing connection...");
                    new Thread(new Runnable() {
                        public void run() {
                            final String err = LiveStudioRtmp
                                .testConnection(url);
                            mainHandler.post(new Runnable() {
                                public void run() {
                                    if (err == null) {
                                        screenRef.ok("Connection "
                                            + "works. The server "
                                            + "accepted the "
                                            + "connection. Your "
                                            + "key is checked "
                                            + "when you go live.");
                                    } else {
                                        screenRef.err("Connection "
                                            + "failed: " + err);
                                    }
                                }
                            });
                        }
                    }).start();
                }
            });
        if (engine.isLive()) {
            final boolean liveHere =
                engine.isDestinationLive(d.id);
            screen.button(liveHere
                    ? "Stop this destination only"
                    : "Start this destination now",
                new Ui.Action() {
                    public void run() {
                        String err = engine.setDestinationLive(
                            d.id, !liveHere);
                        if (err != null) screenRef.err(err);
                        else screenRef.ok(liveHere
                            ? d.name + " stopped. Others "
                                + "continue."
                            : d.name + " starting.");
                    }
                });
        }
        screen.button("Remove destination", new Ui.Action() {
            public void run() {
                Ui.confirm(act, "Remove " + d.name
                        + " and its saved stream key?",
                    new Ui.Action() {
                        public void run() {
                            engine.setDestinationLive(d.id, false);
                            st.destinations.remove(d);
                            save(act);
                            act.navBack();
                        }
                    });
            }
        });
        return screen;
    }


    private static Ui.Screen youtubeDestinationEditScreen(
            final MainActivity act, final String destinationId) {
        final LiveStudioStore.State st = state(act);
        final LiveStudioStore.Destination d =
            st.destinationById(destinationId);
        final LiveStudioEngine engine = LiveStudioEngine.get(act);
        final Ui.Screen screen = new Ui.Screen(act,
            d == null ? "YouTube connected channel" : d.name);
        if (d == null) {
            screen.line("This destination no longer exists.");
            return screen;
        }
        final android.widget.TextView statusLine = screen.line(
            d.channelId.isEmpty()
                ? "Not connected yet. Tap Connect YouTube "
                    + "channel and choose the Google or Brand "
                    + "Account that owns the channel."
                : "Connected channel: "
                    + (d.channelTitle.isEmpty()
                        ? d.name : d.channelTitle)
                    + (d.channelHandle.isEmpty() ? ""
                        : ", " + d.channelHandle)
                    + ". Title, description, privacy and "
                    + "category below are sent to YouTube when "
                    + "you go live.");
        screen.line("Google Testing, while the Owner is testing: "
            + "only test users added by the Owner in Google "
            + "Cloud can connect. The connection expires about "
            + "7 days after consent, then tap Reconnect. The "
            + "Google project allows 100 test users in its whole "
            + "lifetime; removing one does not free a slot. "
            + "After Google verification the same button works "
            + "for production.");
        toggle(act, screen, "Use for next stream",
            new BoolGetter() {
                public boolean get() { return d.enabled; }
            }, new BoolSetter() {
                public void set(boolean v) { d.enabled = v; }
            }, d.name + " will start with Go live.",
            d.name + " will not start.");
        final EditText nameField = screen.field("Name",
            Ui.INPUT_TEXT);
        nameField.setText(d.name);
        final EditText titleField = screen.field(
            "Stream title for YouTube, maximum 100 characters",
            Ui.INPUT_TEXT);
        titleField.setText(d.title);
        final EditText descField = screen.field(
            "Description for YouTube", Ui.INPUT_MULTILINE);
        descField.setText(d.description);
        choice(act, screen, "Privacy for YouTube",
            new String[]{"public", "unlisted", "private"},
            new String[]{"Public", "Unlisted", "Private"},
            new java.util.concurrent.Callable<String>() {
                public String call() { return d.privacy; }
            }, null, new ChoiceSetter() {
                public void set(String v) { d.privacy = v; }
            });
        screen.button("YouTube category: "
                + (d.category.isEmpty()
                    ? "not chosen, YouTube uses Entertainment"
                    : d.category)
                + ". Tap to change", new Ui.Action() {
            public void run() {
                saveYouTubeFields(act, d, nameField, titleField,
                    descField);
                act.navShowScreen(youtubeCategoriesScreen(
                    act, destinationId));
            }
        });
        screen.button("Save destination", new Ui.Action() {
            public void run() {
                String err = saveYouTubeFields(act, d, nameField,
                    titleField, descField);
                if (err != null) {
                    screen.err(err);
                } else {
                    screen.ok(d.ready()
                        ? "Saved. " + d.name + " is ready. The "
                            + "same connection and settings will "
                            + "be reused for the next stream; "
                            + "edit the title before each live."
                        : "Saved. Connect YouTube channel and "
                            + "write a stream title to be ready.");
                }
            }
        });
        screen.button(d.channelId.isEmpty()
                ? "Connect YouTube channel"
                : "Reconnect YouTube channel",
            new Ui.Action() {
                public void run() {
                    String err = saveYouTubeFields(act, d,
                        nameField, titleField, descField);
                    if (err != null) {
                        screen.err(err);
                        return;
                    }
                    screen.info("Opening Google account "
                        + "chooser. Choose the account that "
                        + "owns your YouTube channel, then allow "
                        + "the YouTube permission.");
                    try {
                        LiveStudioYouTube.connect(act,
                            destinationId,
                            new LiveStudioYouTube
                                    .ActionCallback() {
                                public void onDone(
                                        String message) {
                                    Ui.Screen next =
                                        youtubeDestinationEditScreen(
                                            act, destinationId);
                                    act.replaceCurrentPreservingFocus(
                                        next);
                                    next.ok(message);
                                }
                                public void onError(
                                        String message) {
                                    screen.err(message);
                                }
                            });
                    } catch (Throwable t) {
                        // Never throw the member out of the
                        // app for a failed Google chooser
                        // (owner phone 2026-12-26).
                        android.util.Log.e("BCW",
                            "Connect YouTube failed", t);
                        screen.err("Google account chooser "
                            + "could not open. Tap Connect "
                            + "YouTube channel and try again, "
                            + "or use Add YouTube stream key "
                            + "instead.");
                    }
                }
            });
        screen.button("Refresh YouTube connection status",
            new Ui.Action() {
                public void run() {
                    screen.info("Checking YouTube connection.");
                    LiveStudioYouTube.refreshConnection(act,
                        destinationId,
                        new LiveStudioYouTube.ActionCallback() {
                            public void onDone(String message) {
                                Ui.Screen next =
                                    youtubeDestinationEditScreen(
                                        act, destinationId);
                                act.replaceCurrentPreservingFocus(
                                    next);
                                next.ok(message);
                            }
                            public void onError(String message) {
                                screen.err(message);
                            }
                        });
                }
            });
        if (!d.channelId.isEmpty()) {
            screen.button("Disconnect YouTube channel",
                new Ui.Action() {
                    public void run() {
                        if (engine.isDestinationLive(d.id)
                                || LiveStudioYouTube
                                    .hasActiveBroadcast(d.id)) {
                            screen.err("Stop this YouTube "
                                + "destination or stop the live "
                                + "first, then disconnect. "
                                + "Disconnecting during a live "
                                + "could leave the YouTube live "
                                + "open.");
                            return;
                        }
                        Ui.confirm(act,
                            "Disconnect this YouTube channel? "
                            + "BCW will no longer be able to "
                            + "create a live on it until you "
                            + "connect again. Stream-key "
                            + "destinations will not change.",
                            new Ui.Action() {
                                public void run() {
                                    LiveStudioYouTube.disconnect(
                                        act, destinationId,
                                        new LiveStudioYouTube
                                                .ActionCallback() {
                                            public void onDone(
                                                    String message) {
                                                Ui.Screen next =
                                                    youtubeDestinationEditScreen(
                                                        act,
                                                        destinationId);
                                                act.replaceCurrentPreservingFocus(
                                                    next);
                                                next.ok(message);
                                            }
                                            public void onError(
                                                    String message) {
                                                screen.err(message);
                                            }
                                        });
                                }
                            });
                    }
                });
        }
        screen.button("Copy stream title", new Ui.Action() {
            public void run() {
                copyText(act, screen, "Stream title",
                    titleField.getText().toString());
            }
        });
        screen.button("Copy description", new Ui.Action() {
            public void run() {
                copyText(act, screen, "Description",
                    descField.getText().toString());
            }
        });
        screen.button("Open YouTube Studio", new Ui.Action() {
            public void run() {
                openPlatformSetup(act, screen, "youtube");
            }
        });
        screen.button("Add YouTube stream key instead",
            new Ui.Action() {
                public void run() {
                    String err = saveYouTubeFields(act, d,
                        nameField, titleField, descField);
                    if (err != null) {
                        screen.err(err);
                        return;
                    }
                    LiveStudioStore.Destination key =
                        new LiveStudioStore.Destination();
                    key.platform = "youtube";
                    key.kind = "stream_key";
                    key.name = "YouTube stream key";
                    for (String[] platform
                            : LiveStudioStore.PLATFORMS) {
                        if ("youtube".equals(platform[0])) {
                            key.serverUrl = platform[2];
                        }
                    }
                    key.title = d.title;
                    key.description = d.description;
                    key.privacy = d.privacy;
                    key.category = d.category;
                    st.destinations.add(key);
                    save(act);
                    act.navShowScreen(
                        destinationEditScreen(act, key.id));
                }
            });
        if (engine.isLive()) {
            final boolean liveHere =
                engine.isDestinationLive(d.id);
            screen.button(liveHere
                    ? "Stop this destination only"
                    : "Start this destination now",
                new Ui.Action() {
                    public void run() {
                        if (liveHere) {
                            String err = engine
                                .setDestinationLive(d.id, false);
                            if (err != null) screen.err(err);
                            else screen.ok(d.name
                                + " stopped. Others continue.");
                            return;
                        }
                        String err = saveYouTubeFields(act, d,
                            nameField, titleField, descField);
                        if (err != null) {
                            screen.err(err);
                            return;
                        }
                        if (!d.ready()) {
                            screen.err("Connect YouTube channel "
                                + "and write a stream title "
                                + "first.");
                            return;
                        }
                        screen.info("Creating your YouTube "
                            + "live. Please wait.");
                        LiveStudioYouTube.prepare(act, d,
                            state(act).settings,
                            new LiveStudioYouTube
                                    .PrepareCallback() {
                                public void onPrepared(
                                        LiveStudioEngine
                                            .RuntimeOverride override,
                                        String broadcastId,
                                        String message) {
                                    String startErr = engine
                                        .startDestinationWithOverride(
                                            d.id, override);
                                    if (startErr != null) {
                                        LiveStudioYouTube
                                            .stopBroadcast(act,
                                                d.id, null);
                                        screen.err(startErr);
                                    } else {
                                        LiveStudioYouTube
                                            .startWhenStreaming(
                                                act, d.id);
                                        screen.ok(d.name
                                            + " starting.");
                                    }
                                }
                                public void onError(
                                        String message) {
                                    screen.err(message);
                                }
                            });
                    }
                });
        }
        screen.button("Remove destination", new Ui.Action() {
            public void run() {
                if (engine.isDestinationLive(d.id)
                        || LiveStudioYouTube
                            .hasActiveBroadcast(d.id)) {
                    screen.err("Stop this YouTube destination "
                        + "or stop the live first, then remove "
                        + "it. Removing it during a live could "
                        + "leave the YouTube live open.");
                    return;
                }
                Ui.confirm(act, "Remove " + d.name
                        + "? This removes the saved destination "
                        + "settings from this phone. It does not "
                        + "disconnect the Google permission; use "
                        + "Disconnect YouTube channel for that.",
                    new Ui.Action() {
                        public void run() {
                            engine.setDestinationLive(d.id, false);
                            st.destinations.remove(d);
                            save(act);
                            act.navBack();
                        }
                    });
            }
        });
        // Quiet status refresh on open. If this destination
        // is blank but the BCW account already has a YouTube
        // connection, apply it at once when the fields are
        // untouched; if the user has started typing, do not
        // rebuild under their fingers.
        final String initialName = nameField.getText().toString();
        final String initialTitle = titleField.getText().toString();
        final String initialDesc = descField.getText().toString();
        LiveStudioYouTube.fetchStatus(act,
            new LiveStudioYouTube.StatusCallback() {
                public void onStatus(org.json.JSONObject data) {
                    if (!act.isCurrent(screen)) return;
                    org.json.JSONObject connection =
                        ApiClient.obj(data, "connection");
                    boolean hasConnection = connection != null
                        && connection.length() > 0
                        && !ApiClient.s(connection,
                            "channelId").isEmpty();
                    if (hasConnection && d.channelId.isEmpty()) {
                        boolean untouched = initialName.equals(
                                nameField.getText().toString())
                            && initialTitle.equals(
                                titleField.getText().toString())
                            && initialDesc.equals(
                                descField.getText().toString());
                        if (untouched) {
                            LiveStudioYouTube.refreshConnection(
                                act, destinationId,
                                new LiveStudioYouTube
                                        .ActionCallback() {
                                    public void onDone(
                                            String message) {
                                        if (!act.isCurrent(screen)) {
                                            return;
                                        }
                                        Ui.Screen next =
                                            youtubeDestinationEditScreen(
                                                act, destinationId);
                                        act.replaceCurrentPreservingFocus(
                                            next);
                                        next.ok(message);
                                    }
                                    public void onError(
                                            String message) {
                                        if (act.isCurrent(screen)) {
                                            statusLine.setText(
                                                message);
                                        }
                                    }
                                });
                            return;
                        }
                    }
                    String message =
                        ApiClient.s(data, "message");
                    String warning =
                        ApiClient.s(data, "testingWarning");
                    String channels =
                        LiveStudioYouTube.channelsWords(data);
                    statusLine.setText(message
                        + (hasConnection && d.channelId.isEmpty()
                            ? " Save your edits, then tap "
                                + "Refresh YouTube connection "
                                + "status to apply this channel "
                                + "to this destination."
                            : "")
                        + (warning.isEmpty() ? ""
                            : " " + warning)
                        + channels);
                }
                public void onError(String message) {
                    if (act.isCurrent(screen)) {
                        statusLine.setText(message);
                    }
                }
            });
        return screen;
    }

    private static String saveYouTubeFields(MainActivity act,
            LiveStudioStore.Destination d, EditText nameField,
            EditText titleField, EditText descField) {
        String title = titleField.getText().toString().trim();
        String description = descField.getText().toString();
        if (title.length() > 100) {
            return "YouTube stream title is too long. Maximum "
                + "100 characters; yours is " + title.length()
                + ". Shorten it and save again.";
        }
        if (description.length() > 5000) {
            return "YouTube description is too long. Maximum "
                + "5000 characters; yours is "
                + description.length() + ". Shorten it and "
                + "save again.";
        }
        String name = nameField.getText().toString().trim();
        if (!name.isEmpty()) d.name = name;
        d.title = title;
        d.description = description;
        d.serverUrl = "";
        d.streamKey = "";
        save(act);
        return null;
    }

    private static Ui.Screen youtubeCategoriesScreen(
            final MainActivity act, final String destinationId) {
        final LiveStudioStore.State st = state(act);
        final LiveStudioStore.Destination d =
            st.destinationById(destinationId);
        final Ui.Screen screen = new Ui.Screen(act,
            "YouTube category");
        if (d == null) {
            screen.line("This destination no longer exists.");
            return screen;
        }
        screen.hint("Choose the category YouTube should use "
            + "for the next live. It is saved with this "
            + "destination and reused until you change it.");
        final android.widget.LinearLayout box =
            new android.widget.LinearLayout(act);
        box.setOrientation(
            android.widget.LinearLayout.VERTICAL);
        screen.add(box);
        addCategoryButtons(act, screen, box, d,
            fallbackCategories());
        LiveStudioYouTube.fetchCategories(act,
            new LiveStudioYouTube.StatusCallback() {
                public void onStatus(org.json.JSONObject data) {
                    if (!act.isCurrent(screen)) return;
                    org.json.JSONArray arr =
                        ApiClient.arr(data, "categories");
                    if (arr.length() == 0) return;
                    String[][] categories =
                        new String[arr.length()][2];
                    for (int i = 0; i < arr.length(); i++) {
                        org.json.JSONObject c =
                            arr.optJSONObject(i);
                        categories[i][0] = c == null ? ""
                            : ApiClient.s(c, "id");
                        categories[i][1] = c == null ? ""
                            : ApiClient.s(c, "title");
                    }
                    String focusedLabel = "";
                    android.view.View focused =
                        box.findFocus();
                    if (focused instanceof android.widget.Button) {
                        CharSequence cd =
                            focused.getContentDescription();
                        focusedLabel = cd == null
                            ? ((android.widget.Button) focused)
                                .getText().toString()
                            : cd.toString();
                    }
                    box.removeAllViews();
                    addCategoryButtons(act, screen, box, d,
                        categories);
                    if (!focusedLabel.isEmpty()) {
                        for (int i = 0;
                                i < box.getChildCount(); i++) {
                            android.view.View child =
                                box.getChildAt(i);
                            CharSequence cd =
                                child.getContentDescription();
                            String label = cd == null ? ""
                                : cd.toString();
                            if (focusedLabel.equals(label)) {
                                child.requestFocus();
                                child.sendAccessibilityEvent(
                                    android.view.accessibility
                                        .AccessibilityEvent
                                        .TYPE_VIEW_FOCUSED);
                                break;
                            }
                        }
                    }
                }
                public void onError(String message) {
                    // Fallback list stays usable offline.
                }
            });
        return screen;
    }

    private static String[][] fallbackCategories() {
        return new String[][]{
            {"24", "Entertainment"}, {"22", "People & Blogs"},
            {"27", "Education"},
            {"28", "Science & Technology"},
            {"25", "News & Politics"}, {"17", "Sports"},
            {"10", "Music"}, {"20", "Gaming"},
            {"23", "Comedy"}, {"26", "Howto & Style"},
            {"19", "Travel & Events"},
            {"1", "Film & Animation"},
            {"2", "Autos & Vehicles"},
            {"15", "Pets & Animals"},
            {"29", "Nonprofits & Activism"},
        };
    }

    private static void addCategoryButtons(
            final MainActivity act, final Ui.Screen screen,
            android.widget.LinearLayout box,
            final LiveStudioStore.Destination d,
            String[][] categories) {
        for (final String[] category : categories) {
            if (category[0].isEmpty()
                    || category[1].isEmpty()) continue;
            boolean chosen = category[0].equals(d.categoryId);
            screen.buttonIn(box,
                category[1] + (chosen ? ", chosen" : ""),
                0, new Ui.Action() {
                    public void run() {
                        d.categoryId = category[0];
                        d.category = category[1];
                        save(act);
                        act.navBack();
                        act.announceCurrent("YouTube category: "
                            + category[1]);
                    }
                });
        }
    }

    private static Ui.Screen checklistScreen(
            final MainActivity act) {
        final LiveStudioStore.State st = state(act);
        final LiveStudioEngine engine = LiveStudioEngine.get(act);
        Ui.Screen screen = new Ui.Screen(act,
            "Pre-live checklist");
        LiveStudioStore.Scene scene = st.sceneById(
            engine.currentSceneId());
        screen.line("Scene: " + (scene == null
            ? "not ready, no scene"
            : "ready, " + scene.name));
        boolean cameraOk = true, screenOk = true;
        if (scene != null) {
            for (LiveStudioStore.Source src : scene.sources) {
                if (!src.visible) continue;
                if ((LiveStudioStore.SRC_CAMERA_FRONT
                            .equals(src.type)
                        || LiveStudioStore.SRC_CAMERA_BACK
                            .equals(src.type))
                        && act.checkSelfPermission(
                            Manifest.permission.CAMERA)
                            != PackageManager.PERMISSION_GRANTED) {
                    cameraOk = false;
                }
                if (LiveStudioStore.SRC_SCREEN.equals(src.type)
                        && !engine.isScreenConsentReady()) {
                    screenOk = false;
                }
                if ((LiveStudioStore.SRC_IMAGE.equals(src.type)
                        || LiveStudioStore.SRC_VIDEO.equals(src.type)
                        || LiveStudioStore.SRC_AUDIO
                            .equals(src.type))
                        && src.uri.isEmpty()) {
                    screen.line(src.name + ": not ready, no file "
                        + "chosen.");
                }
            }
        }
        screen.line("Camera permission: "
            + (cameraOk ? "ready" : "not ready"));
        screen.line("Screen capture permission: "
            + (screenOk ? "ready, or not needed"
                : "not ready, Android will ask when you go "
                    + "live"));
        screen.line("Microphone: "
            + (act.checkSelfPermission(
                    Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED
                ? "ready" : "not ready, permission needed")
            + ", currently "
            + (st.settings.micMuted ? "muted" : "open") + ".");
        int ready = 0;
        for (LiveStudioStore.Destination d : st.destinations) {
            String line = d.name + ": ";
            if (!d.enabled) line += "switched off";
            else if (d.ready()) {
                line += d.isYouTubeConnect()
                    ? "ready, connected channel and title saved; "
                        + "BCW will create the YouTube live"
                    : "ready";
                ready++;
            } else {
                line += d.isYouTubeConnect()
                    ? "not ready, connect YouTube channel and "
                        + "write a stream title"
                    : "not ready, server address or stream "
                        + "key missing";
            }
            if (!d.title.isEmpty()) {
                line += ". Title: " + d.title;
            }
            screen.line(line + ".");
        }
        if (st.destinations.isEmpty()) {
            screen.line("Destinations: not ready, none added.");
        }
        LiveStudioDevice.Caps caps = LiveStudioDevice.probe(act);
        String warning = LiveStudioDevice.loadWarning(st, caps);
        screen.line(warning == null
            ? "Phone load: ready." : warning);
        screen.line(LiveStudioDevice.uploadWords(st.settings,
            Math.max(1, ready)));
        screen.line(ready > 0
            ? "Ready to go live on " + ready
                + (ready == 1 ? " destination." : " destinations.")
            : "Not ready to go live yet.");
        if (!engine.isLive()) {
            screen.button("Go live", new Ui.Action() {
                public void run() { confirmGoLive(act, screen); }
            });
        }
        return screen;
    }

    // --------------------------------------------------- health
    private static Ui.Screen healthScreen(final MainActivity act) {
        final LiveStudioEngine engine = LiveStudioEngine.get(act);
        final Ui.Screen screen = new Ui.Screen(act,
            "Stream health");
        final android.widget.TextView line =
            screen.line(engine.health().words());
        screen.button("Refresh health now", new Ui.Action() {
            public void run() {
                String words = engine.health().words();
                line.setText(words);
                screen.ok(words);
            }
        });
        screen.hint("While this screen is open, health updates "
            + "every 10 seconds. It does not poll in the "
            + "background.");
        final Runnable[] updater = new Runnable[1];
        updater[0] = new Runnable() {
            public void run() {
                if (!act.isCurrent(screen)) return;
                line.setText(engine.health().words());
                mainHandler.postDelayed(updater[0], 10000);
            }
        };
        mainHandler.postDelayed(updater[0], 10000);
        screen.onHide = new Runnable() {
            public void run() {
                mainHandler.removeCallbacks(updater[0]);
            }
        };
        return screen;
    }

    // ------------------------------------------------ templates
    private static Ui.Screen templatesScreen(
            final MainActivity act) {
        final LiveStudioStore.State st = state(act);
        Ui.Screen screen = new Ui.Screen(act, "Templates");
        screen.hint("Ready-made scene sets. Adding one never "
            + "deletes your scenes; you can edit everything "
            + "afterwards.");
        String[][] templates = {
            {"camera-talk", "Camera talk: camera, name banner, "
                + "logo, ticker"},
            {"audio", "Audio programme: background, title, "
                + "clock, music"},
            {"cricket", "Cricket match: camera or screen, score "
                + "text, ticker"},
            {"news", "News: camera, headline banner, ticker, "
                + "clock"},
            {"religious", "Religious programme: background, "
                + "title, countdown, audio"},
            {"tutorial", "Screen tutorial: phone screen, small "
                + "camera corner"},
            {"music", "Music: background, song title, music "
                + "file, clock"},
            {"interview", "Interview: camera, two name banners"},
            {"standard", "Standard set: Starting soon, Talk, "
                + "Be right back, Ending"},
        };
        for (final String[] t : templates) {
            screen.button("Add " + t[1], new Ui.Action() {
                public void run() {
                    pushUndo(act);
                    addTemplate(st, t[0]);
                    save(act);
                    LiveStudioEngine.get(act).sourcesChanged();
                    screen.ok("Added. Find it in Scenes.");
                }
            });
        }
        return screen;
    }

    private static LiveStudioStore.Source makeSource(String type,
            String name, int x, int y, int w, int h) {
        LiveStudioStore.Source src = new LiveStudioStore.Source();
        src.type = type;
        src.name = name;
        src.x = x; src.y = y; src.w = w; src.h = h;
        return src;
    }

    private static void addTemplate(LiveStudioStore.State st,
                                    String kind) {
        if ("standard".equals(kind)) {
            LiveStudioStore.State starter =
                LiveStudioStore.templateStandardState();
            for (LiveStudioStore.Scene sc : starter.scenes) {
                st.scenes.add(sc);
            }
            LiveStudioStore.Scene end = new LiveStudioStore.Scene();
            end.name = "Ending";
            LiveStudioStore.Source bg = makeSource(
                LiveStudioStore.SRC_COLOR, "Background colour",
                0, 0, 100, 100);
            bg.backColor = 0xFF10243E;
            end.sources.add(bg);
            LiveStudioStore.Source thanks = makeSource(
                LiveStudioStore.SRC_TEXT, "Thanks text",
                10, 40, 80, 16);
            thanks.text = "Thank you for watching";
            thanks.fontSizePct = 9;
            end.sources.add(thanks);
            st.scenes.add(end);
            return;
        }
        LiveStudioStore.Scene scene = new LiveStudioStore.Scene();
        if ("camera-talk".equals(kind)) {
            scene.name = "Camera talk";
            scene.sources.add(makeSource(
                LiveStudioStore.SRC_CAMERA_FRONT, "Front camera",
                0, 0, 100, 100));
            LiveStudioStore.Source banner = makeSource(
                LiveStudioStore.SRC_TEXT, "Name banner",
                3, 84, 62, 12);
            banner.text = "Blind Communication World";
            scene.sources.add(banner);
            scene.sources.add(makeSource(
                LiveStudioStore.SRC_IMAGE, "Logo picture",
                84, 3, 13, 13));
            LiveStudioStore.Source ticker = makeSource(
                LiveStudioStore.SRC_TICKER, "Ticker",
                0, 94, 100, 6);
            ticker.text = "Welcome to Blind Communication World";
            scene.sources.add(ticker);
        } else if ("audio".equals(kind)
                || "religious".equals(kind)
                || "music".equals(kind)) {
            scene.name = "audio".equals(kind) ? "Audio programme"
                : ("music".equals(kind) ? "Music"
                    : "Religious programme");
            LiveStudioStore.Source bg = makeSource(
                LiveStudioStore.SRC_COLOR, "Background colour",
                0, 0, 100, 100);
            bg.backColor = "religious".equals(kind)
                ? 0xFF1E3A2A : 0xFF10243E;
            scene.sources.add(bg);
            LiveStudioStore.Source title = makeSource(
                LiveStudioStore.SRC_TEXT, "Programme title",
                10, 30, 80, 16);
            title.text = scene.name;
            title.fontSizePct = 10;
            scene.sources.add(title);
            if ("religious".equals(kind)) {
                LiveStudioStore.Source count = makeSource(
                    LiveStudioStore.SRC_COUNTDOWN, "Countdown",
                    25, 52, 50, 12);
                count.text = "Starting in";
                scene.sources.add(count);
            }
            LiveStudioStore.Source clock = makeSource(
                LiveStudioStore.SRC_CLOCK, "Clock and date",
                62, 3, 35, 8);
            clock.fontSizePct = 4;
            scene.sources.add(clock);
            LiveStudioStore.Source music = makeSource(
                LiveStudioStore.SRC_AUDIO, "Music file",
                0, 0, 0, 0);
            music.loop = true;
            music.volume = 60;
            scene.sources.add(music);
        } else if ("cricket".equals(kind)) {
            scene.name = "Cricket match";
            scene.sources.add(makeSource(
                LiveStudioStore.SRC_CAMERA_BACK, "Back camera",
                0, 0, 100, 100));
            LiveStudioStore.Source score = makeSource(
                LiveStudioStore.SRC_TEXT, "Score",
                3, 84, 70, 12);
            score.text = "Score: ";
            scene.sources.add(score);
            LiveStudioStore.Source ticker = makeSource(
                LiveStudioStore.SRC_TICKER, "Ticker",
                0, 94, 100, 6);
            ticker.text = "Live blind cricket";
            scene.sources.add(ticker);
        } else if ("news".equals(kind)) {
            scene.name = "News";
            scene.sources.add(makeSource(
                LiveStudioStore.SRC_CAMERA_FRONT, "Front camera",
                0, 0, 100, 100));
            LiveStudioStore.Source headline = makeSource(
                LiveStudioStore.SRC_TEXT, "Headline",
                0, 78, 100, 12);
            headline.text = "Headline";
            headline.backColor = 0xFFB71C1C;
            scene.sources.add(headline);
            LiveStudioStore.Source ticker = makeSource(
                LiveStudioStore.SRC_TICKER, "Ticker",
                0, 92, 100, 8);
            ticker.text = "Latest news";
            scene.sources.add(ticker);
            LiveStudioStore.Source clock = makeSource(
                LiveStudioStore.SRC_CLOCK, "Clock and date",
                62, 3, 35, 8);
            clock.fontSizePct = 4;
            scene.sources.add(clock);
        } else if ("tutorial".equals(kind)) {
            scene.name = "Screen tutorial";
            scene.sources.add(makeSource(
                LiveStudioStore.SRC_SCREEN, "Phone screen",
                0, 0, 100, 100));
            scene.sources.add(makeSource(
                LiveStudioStore.SRC_CAMERA_FRONT,
                "Front camera corner", 74, 70, 24, 24));
        } else if ("interview".equals(kind)) {
            scene.name = "Interview";
            scene.sources.add(makeSource(
                LiveStudioStore.SRC_CAMERA_FRONT, "Front camera",
                0, 0, 100, 100));
            LiveStudioStore.Source host = makeSource(
                LiveStudioStore.SRC_TEXT, "Host name",
                3, 84, 42, 11);
            host.text = "Host";
            scene.sources.add(host);
            LiveStudioStore.Source guest = makeSource(
                LiveStudioStore.SRC_TEXT, "Guest name",
                55, 84, 42, 11);
            guest.text = "Guest";
            scene.sources.add(guest);
        }
        st.scenes.add(scene);
    }

    // ------------------------------------------------- settings
    private static String settingsSummary(
            LiveStudioStore.Settings s) {
        return s.profile + "/" + s.canvas + "/" + s.width + "x"
            + s.height + "/" + s.fps + "/"
            + s.videoBitrateKbps + "/" + s.audioBitrateKbps
            + "/" + s.keyframeSec + "/" + s.batterySaver + "/"
            + s.previewOn + "/" + s.confirmBeforeLive;
    }

    /**
     * Live Studio settings hub (2026-12-26): Output quality,
     * Battery and safety, and Backup and reset as separate
     * sections instead of one long list. Every control keeps
     * its old label and behaviour inside its section.
     */
    private static Ui.Screen settingsScreen(
            final MainActivity act) {
        final LiveStudioStore.State st = state(act);
        final LiveStudioStore.Settings s = st.settings;
        final LiveStudioDevice.Caps caps =
            LiveStudioDevice.probe(act);
        final String builtSummary = settingsSummary(s);
        final Ui.Screen screen = new Ui.Screen(act,
            "Live Studio settings");
        screen.onResume = new Runnable() {
            public void run() {
                if (!builtSummary.equals(settingsSummary(
                        state(act).settings))
                        && act.isCurrent(screen)) {
                    act.replaceCurrentPreservingFocus(
                        settingsScreen(act));
                }
            }
        };
        screen.line("This phone: " + caps.summary());
        screen.line("Current output: " + s.width + " by "
            + s.height + ", " + s.fps + " frames per second, "
            + "video " + s.videoBitrateKbps + " kilobits, audio "
            + s.audioBitrateKbps + " kilobits. "
            + LiveStudioDevice.uploadWords(s, 1));
        screen.subheading("Settings sections");
        screen.button("Output quality", new Ui.Action() {
            public void run() {
                act.navShowScreen(
                    settingsSectionScreen(act, "output"));
            }
        });
        screen.button("Battery and safety, preview "
                + (s.previewOn ? "on" : "off"),
            new Ui.Action() {
                public void run() {
                    act.navShowScreen(
                        settingsSectionScreen(act, "battery"));
                }
            });
        screen.button("Backup and reset", new Ui.Action() {
            public void run() {
                act.navShowScreen(
                    settingsSectionScreen(act, "backup"));
            }
        });
        return screen;
    }

    private static Ui.Screen settingsSectionScreen(
            final MainActivity act, final String section) {
        final LiveStudioStore.State st = state(act);
        final LiveStudioStore.Settings s = st.settings;
        final LiveStudioEngine engine = LiveStudioEngine.get(act);
        final LiveStudioDevice.Caps caps =
            LiveStudioDevice.probe(act);
        String title = "output".equals(section)
            ? "Output quality"
            : ("battery".equals(section)
                ? "Battery and safety" : "Backup and reset");
        final Ui.Screen screen = new Ui.Screen(act, title);

        if ("output".equals(section)) {
            screen.line("This phone: " + caps.summary());
            screen.hint("Auto chooses from your phone. Light "
                + "saves battery and data. High needs a strong "
                + "phone and fast upload. Custom uses your "
                + "exact numbers below.");
            choice(act, screen, "Quality profile",
                new String[]{"auto", "light", "balanced", "high",
                    "custom"},
                new String[]{"Auto, from this phone",
                    "Light, battery and data saver",
                    "Balanced, 720p", "High, 1080p", "Custom"},
                new java.util.concurrent.Callable<String>() {
                    public String call() { return s.profile; }
                }, null, new ChoiceSetter() {
                    public void set(String v) {
                        s.profile = v;
                        LiveStudioDevice.applyProfile(s, caps);
                    }
                });
            choice(act, screen, "Canvas shape",
                new String[]{"landscape", "portrait", "square"},
                new String[]{"Landscape, wide", "Portrait, tall",
                    "Square"},
                new java.util.concurrent.Callable<String>() {
                    public String call() { return s.canvas; }
                }, null, new ChoiceSetter() {
                    public void set(String v) {
                        s.canvas = v;
                        if (!"custom".equals(s.profile)) {
                            LiveStudioDevice.applyProfile(s, caps);
                        } else {
                            int w = s.width, h = s.height;
                            if ("portrait".equals(v) && w > h) {
                                s.width = h; s.height = w;
                            } else if ("landscape".equals(v)
                                    && h > w) {
                                s.width = h; s.height = w;
                            } else if ("square".equals(v)) {
                                s.width = Math.max(w, h);
                                s.height = s.width;
                            }
                        }
                    }
                });
            screen.line("Current output: " + s.width + " by "
                + s.height + ", " + s.fps
                + " frames per second, video "
                + s.videoBitrateKbps + " kilobits, audio "
                + s.audioBitrateKbps + " kilobits. "
                + LiveStudioDevice.uploadWords(s, 1));
            screen.hint("Exact numbers below apply when the "
                + "profile is Custom. Changing quality takes "
                + "effect next time you go live or record.");
            stepper(act, screen, "Width", "pixels",
                320, 1920, 160,
                new IntGetter() {
                    public int get() { return s.width; }
                }, new IntSetter() {
                    public void set(int v) {
                        s.width = v - (v % 2);
                        s.profile = "custom";
                    }
                });
            stepper(act, screen, "Height", "pixels",
                240, 1920, 120,
                new IntGetter() {
                    public int get() { return s.height; }
                }, new IntSetter() {
                    public void set(int v) {
                        s.height = v - (v % 2);
                        s.profile = "custom";
                    }
                });
            stepper(act, screen, "Frames per second", "fps",
                15, 60, 5,
                new IntGetter() {
                    public int get() { return s.fps; }
                }, new IntSetter() {
                    public void set(int v) {
                        s.fps = v;
                        s.profile = "custom";
                    }
                });
            stepper(act, screen, "Video bitrate", "kilobits",
                400, 8000, 100,
                new IntGetter() {
                    public int get() {
                        return s.videoBitrateKbps;
                    }
                }, new IntSetter() {
                    public void set(int v) {
                        s.videoBitrateKbps = v;
                        s.profile = "custom";
                    }
                });
            stepper(act, screen, "Audio bitrate", "kilobits",
                64, 320, 32,
                new IntGetter() {
                    public int get() {
                        return s.audioBitrateKbps;
                    }
                }, new IntSetter() {
                    public void set(int v) {
                        s.audioBitrateKbps = v;
                        s.profile = "custom";
                    }
                });
            stepper(act, screen, "Keyframe every", "seconds",
                1, 4, 1,
                new IntGetter() {
                    public int get() { return s.keyframeSec; }
                }, new IntSetter() {
                    public void set(int v) {
                        s.keyframeSec = v;
                    }
                });
            return screen;
        }

        if ("battery".equals(section)) {
            toggle(act, screen,
                "Battery saver while live: slow preview first, "
                + "then effects, then bitrate if hot",
                new BoolGetter() {
                    public boolean get() {
                        return s.batterySaver;
                    }
                }, new BoolSetter() {
                    public void set(boolean v) {
                        s.batterySaver = v;
                    }
                }, "Battery saver on. You will be told each "
                    + "time it steps quality down or back up.",
                "Battery saver off. Full quality even if the "
                    + "phone gets hot.");
            toggle(act, screen, "Show preview picture",
                new BoolGetter() {
                    public boolean get() { return s.previewOn; }
                }, new BoolSetter() {
                    public void set(boolean v) {
                        s.previewOn = v;
                        if (!v && !engine.isLive()
                                && !engine.isRecording()) {
                            engine.setPreviewWanted(false);
                        }
                    }
                }, "Preview on.", "Preview off. Saves battery; "
                    + "viewers still see the full picture.");
            toggle(act, screen, "Ask before going live",
                new BoolGetter() {
                    public boolean get() {
                        return s.confirmBeforeLive;
                    }
                }, new BoolSetter() {
                    public void set(boolean v) {
                        s.confirmBeforeLive = v;
                    }
                }, "You will confirm each time, with "
                    + "destinations and microphone state "
                    + "spoken.",
                "Go live starts immediately.");
            return screen;
        }

        // Backup and reset.
        screen.subheading("Backup of scenes and destinations");
        screen.hint("The backup file is encrypted with your "
            + "password and contains your stream keys, so keep "
            + "the password safe and do not share the file.");
        final EditText passwordField = screen.field(
            "Backup password", Ui.INPUT_PASSWORD);
        final Ui.Screen screenRef = screen;
        screen.button("Export encrypted backup", new Ui.Action() {
            public void run() {
                String password = passwordField.getText()
                    .toString();
                if (password.length() < 6) {
                    screenRef.err("Choose a backup password of "
                        + "at least 6 characters.");
                    return;
                }
                try {
                    String text = LiveStudioStore.exportBackup(
                        st, password);
                    String name = "bcw-live-studio-backup.bcwls";
                    if (Build.VERSION.SDK_INT >= 29) {
                        android.content.ContentValues values =
                            new android.content.ContentValues();
                        values.put(android.provider.MediaStore
                            .Downloads.DISPLAY_NAME, name);
                        values.put(android.provider.MediaStore
                            .Downloads.MIME_TYPE, "text/plain");
                        Uri uri = act.getContentResolver().insert(
                            android.provider.MediaStore.Downloads
                                .EXTERNAL_CONTENT_URI, values);
                        java.io.OutputStream out = act
                            .getContentResolver()
                            .openOutputStream(uri);
                        out.write(text.getBytes("UTF-8"));
                        out.close();
                        screenRef.ok("Backup saved in Downloads "
                            + "as " + name + ".");
                    } else {
                        java.io.File dir = act
                            .getExternalFilesDir(null);
                        java.io.FileOutputStream out =
                            new java.io.FileOutputStream(
                                new java.io.File(dir, name));
                        out.write(text.getBytes("UTF-8"));
                        out.close();
                        screenRef.ok("Backup saved as " + name
                            + " in the app files folder.");
                    }
                } catch (Exception e) {
                    screenRef.err("Backup could not be saved: "
                        + e.getMessage());
                }
            }
        });
        screen.button("Import encrypted backup", new Ui.Action() {
            public void run() {
                String password = passwordField.getText()
                    .toString();
                if (password.isEmpty()) {
                    screenRef.err("Type the backup password "
                        + "first, then import.");
                    return;
                }
                pendingBackupPassword = password;
                Intent intent = new Intent(
                    Intent.ACTION_OPEN_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("*/*");
                act.startActivityForResult(intent, REQ_IMPORT);
            }
        });
        screen.button("Reset Live Studio to one simple scene",
            new Ui.Action() {
                public void run() {
                    Ui.confirm(act, "Reset all scenes, "
                            + "destinations and stream keys? "
                            + "This cannot be undone.",
                        new Ui.Action() {
                            public void run() {
                                engine.stopAll(null);
                                LiveStudioStore.State fresh =
                                    LiveStudioStore
                                        .starterState();
                                LiveStudioStore.save(act, fresh);
                                engine.updateState(fresh);
                                engine.sourcesChanged();
                                // Leave this section and the
                                // settings hub together, as
                                // reset left Settings before.
                                act.navBack();
                                act.navBack();
                            }
                        });
                }
            });
        return screen;
    }

    private static String pendingBackupPassword;

    // -------------------------------------- activity callbacks
    /** Parent integration: forward MainActivity.onActivityResult
     *  here; returns true when Live Studio handled the code. */
    public static boolean onActivityResult(MainActivity act,
            int requestCode, int resultCode, Intent data) {
        if (LiveStudioYouTube.onActivityResult(act, requestCode,
                resultCode, data)) {
            return true;
        }
        if (requestCode == REQ_SCREEN) {
            LiveStudioEngine.get(act)
                .onScreenConsent(resultCode, data);
            return true;
        }
        if (requestCode == REQ_SHOW_SCREEN) {
            LiveStudioEngine.get(act)
                .onScreenConsent(resultCode, data);
            if (resultCode == Activity.RESULT_OK) {
                LiveStudioEngine.get(act)
                    .setPhoneScreenShown(true);
                act.announceCurrent("Phone screen showing in "
                    + "the stream. Everything on your screen "
                    + "is visible to viewers.");
            } else {
                act.announceCurrent("Screen capture permission "
                    + "was not allowed, so your selected scene "
                    + "keeps showing.");
            }
            act.replaceCurrentPreservingFocus(screen(act));
            return true;
        }
        if (requestCode == REQ_INTERNAL) {
            LiveStudioEngine.get(act)
                .onScreenConsent(resultCode, data);
            if (resultCode == Activity.RESULT_OK) {
                LiveStudioStore.State st = state(act);
                st.settings.internalAudioOn = true;
                save(act);
                LiveStudioEngine.get(act)
                    .refreshInternalAudio();
                act.announceCurrent("Internal audio on. It "
                    + "captures while live or recording. Only "
                    + "apps that allow capture are heard.");
                act.replaceCurrentPreservingFocus(
                    internalAudioScreen(act));
            } else {
                act.announceCurrent("Internal audio permission "
                    + "was not allowed, so it stays off. Your "
                    + "microphone and scene sound still work.");
            }
            return true;
        }
        if (requestCode == REQ_IMAGE || requestCode == REQ_VIDEO
                || requestCode == REQ_AUDIO) {
            if (resultCode == Activity.RESULT_OK && data != null
                    && data.getData() != null
                    && pendingSourceId != null) {
                Uri uri = data.getData();
                try {
                    act.getContentResolver()
                        .takePersistableUriPermission(uri,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } catch (Throwable ignored) {}
                LiveStudioStore.State st = state(act);
                LiveStudioStore.Scene scene =
                    st.sceneById(pendingSceneId);
                LiveStudioStore.Source src = scene == null ? null
                    : scene.sourceById(pendingSourceId);
                if (src != null) {
                    src.uri = uri.toString();
                    save(act);
                    LiveStudioEngine.get(act).sourcesChanged();
                    act.replaceCurrentPreservingFocus(
                        sourceEditScreen(act, pendingSceneId,
                            pendingSourceId));
                }
            }
            pendingSourceId = null;
            pendingSceneId = null;
            return true;
        }
        if (requestCode == REQ_IMPORT) {
            if (resultCode == Activity.RESULT_OK && data != null
                    && data.getData() != null
                    && pendingBackupPassword != null) {
                try {
                    java.io.InputStream in = act
                        .getContentResolver()
                        .openInputStream(data.getData());
                    java.io.ByteArrayOutputStream buf =
                        new java.io.ByteArrayOutputStream();
                    byte[] chunk = new byte[8192];
                    int n;
                    while ((n = in.read(chunk)) > 0) {
                        buf.write(chunk, 0, n);
                    }
                    in.close();
                    LiveStudioStore.State imported =
                        LiveStudioStore.importBackup(
                            buf.toString("UTF-8"),
                            pendingBackupPassword);
                    LiveStudioStore.save(act, imported);
                    LiveStudioEngine.get(act)
                        .updateState(imported);
                    LiveStudioEngine.get(act).sourcesChanged();
                    act.replaceCurrentPreservingFocus(
                        settingsScreen(act));
                } catch (Exception e) {
                    // Wrong password or damaged file: say so on
                    // the settings screen.
                    Ui.Screen screen = settingsScreen(act);
                    act.replaceCurrentPreservingFocus(screen);
                    screen.err("Backup could not be opened. "
                        + "Check the password and file.");
                }
            }
            pendingBackupPassword = null;
            return true;
        }
        return false;
    }

    /** Parent integration: forward permission results here. */
    public static boolean onRequestPermissionsResult(
            MainActivity act, int requestCode,
            String[] permissions, int[] grantResults) {
        return requestCode == REQ_PERMISSIONS;
    }


    // --------------------------------------------------- guests
    private static Ui.Screen guestsScreen(
            final MainActivity act) {
        return guestsScreen(act, "hub");
    }

    /**
     * Guests hub and sections (2026-12-26): before a session,
     * invitations and host session settings are separate
     * screens with Open guest session on the hub; while
     * hosting, Invite, Waiting guests, Admitted guests and
     * Session/monitor are separate. The guest's own short
     * screen is unchanged. Guest logic, labels and the
     * feature-state gate are untouched; a section that no
     * longer fits the session state falls back to the hub.
     */
    private static Ui.Screen guestsScreen(
            final MainActivity act, String sectionIn) {
        final LiveStudioStore.State st = state(act);
        final LiveStudioStore.Settings s = st.settings;
        final LiveStudioGuests guests = LiveStudioGuests.get();
        String section = sectionIn;
        if (!guests.isSessionOpen()) {
            if (!"invitations".equals(section)
                    && !"settings".equals(section)) {
                section = "hub";
            }
        } else if (guests.isHostMode()) {
            if (!"invite".equals(section)
                    && !"waiting".equals(section)
                    && !"admitted".equals(section)
                    && !"session".equals(section)) {
                section = "hub";
            }
        } else {
            section = "hub";
        }
        final String builtSection = section;
        String title = "Guests";
        if ("invitations".equals(section)) {
            title = "Your guest invitations";
        } else if ("settings".equals(section)) {
            title = "Host session settings";
        } else if ("invite".equals(section)) {
            title = "Invite a BCW member";
        } else if ("waiting".equals(section)) {
            title = "Waiting guests";
        } else if ("admitted".equals(section)) {
            title = "Admitted guests, in your stream";
        } else if ("session".equals(section)) {
            title = "Guest session and monitor";
        }
        final Ui.Screen screen = new Ui.Screen(act, title);
        guests.setListener(new LiveStudioGuests.Listener() {
            public void onGuestsChanged() {
                if (act.isCurrent(screen)) {
                    act.replaceCurrentPreservingFocus(
                        guestsScreen(act, builtSection));
                }
            }
            public void onStatus(String message) {
                if (act.isCurrent(screen)) screen.ok(message);
            }
            public void onError(String message) {
                if (act.isCurrent(screen)) screen.err(message);
            }
        });

        if (!guests.isSessionOpen()) {
            guests.fetchUsage(act);
            guests.fetchMyInvites(act);
            if ("invitations".equals(section)) {
                if (guests.myInvites().isEmpty()) {
                    screen.line("No guest invitations for you "
                        + "right now.");
                }
                for (final LiveStudioGuests.Invite inv
                        : guests.myInvites()) {
                    screen.line(inv.hostName
                        + " invited you to join their stream "
                        + "as a guest"
                        + (inv.videoAllowed
                            ? ", camera allowed up to "
                                + inv.videoHeight + "p"
                            : ", audio-only")
                        + ". You will wait until the host "
                        + "admits you.");
                    screen.button("Accept invitation from "
                            + inv.hostName,
                        new Ui.Action() {
                            public void run() {
                                if (!ensurePermissions(act,
                                        screen)) return;
                                guests.guestAcceptInvite(act,
                                    inv.inviteId, "",
                                    inv.videoAllowed);
                                screen.info("Accepting. You "
                                    + "will wait until the "
                                    + "host admits you.");
                            }
                        });
                    screen.button("Accept invitation from "
                            + inv.hostName + ", audio-only",
                        new Ui.Action() {
                            public void run() {
                                if (!ensurePermissions(act,
                                        screen)) return;
                                guests.guestAcceptInvite(act,
                                    inv.inviteId, "", false);
                                screen.info("Accepting "
                                    + "audio-only. You will "
                                    + "wait until the host "
                                    + "admits you.");
                            }
                        });
                    screen.button("Decline invitation from "
                            + inv.hostName,
                        new Ui.Action() {
                            public void run() {
                                guests.guestDeclineInvite(act,
                                    inv.inviteId);
                            }
                        });
                }
                return screen;
            }
            if ("settings".equals(section)) {
                screen.subheading("Host a guest session");
                stepper(act, screen, "Maximum admitted guests",
                    "people", 1,
                    LiveStudioGuests.HARD_MAX_GUESTS, 1,
                    new IntGetter() {
                        public int get() { return s.maxGuests; }
                    }, new IntSetter() {
                        public void set(int v) {
                            s.maxGuests = v;
                        }
                    });
                toggle(act, screen, "Allow guest cameras",
                    new BoolGetter() {
                        public boolean get() {
                            return s.guestVideoAllowed;
                        }
                    }, new BoolSetter() {
                        public void set(boolean v) {
                            s.guestVideoAllowed = v;
                        }
                    }, "Guests may join with camera. At most "
                        + LiveStudioGuests.MAX_CAMERA_GUESTS
                        + " cameras at once.",
                    "Audio-only guests. Cheapest and lightest.");
                choice(act, screen, "Guest camera quality cap",
                    new String[]{"360", "480", "720"},
                    new String[]{"360p, lightest",
                        "480p, balanced", "720p, heaviest"},
                    new java.util.concurrent.Callable<String>() {
                        public String call() {
                            return String.valueOf(
                                s.guestVideoHeight);
                        }
                    }, null, new ChoiceSetter() {
                        public void set(String v) {
                            s.guestVideoHeight =
                                Integer.parseInt(v);
                        }
                    });
                toggle(act, screen, "Guests can hear me",
                    new BoolGetter() {
                        public boolean get() {
                            return s.guestsHearHost;
                        }
                    }, new BoolSetter() {
                        public void set(boolean v) {
                            s.guestsHearHost = v;
                        }
                    }, "Your microphone is sent to guests so "
                        + "you can talk with them.",
                    "Guests hear each other but not you "
                        + "directly.");
                stepper(act, screen,
                    "Guest volume in my ear, monitor", "percent",
                    0, 100, 10,
                    new IntGetter() {
                        public int get() {
                            return s.guestMonitorVolume;
                        }
                    }, new IntSetter() {
                        public void set(int v) {
                            s.guestMonitorVolume = v;
                            guests.setMonitorVolume(v);
                        }
                    });
                stepper(act, screen,
                    "Hard usage guard, stops new guest sessions "
                    + "before the 1000 gigabytes free allowance",
                    "gigabytes", 100, 950, 50,
                    new IntGetter() {
                        public int get() {
                            return s.usageGuardGb;
                        }
                    }, new IntSetter() {
                        public void set(int v) {
                            s.usageGuardGb = v;
                        }
                    });
                screen.line(guests.usageWords());
                String usageWarning = guests.usageWarningWords();
                if (!usageWarning.isEmpty()) {
                    screen.line(usageWarning);
                }
                screen.line("Estimate for your settings: "
                    + s.maxGuests + " audio guests for one hour "
                    + "use about " + String.format(
                        java.util.Locale.US, "%.0f",
                        LiveStudioGuests.estimateMbPerHour(
                            s.maxGuests, 0, s.guestVideoHeight))
                    + " megabytes of the shared allowance"
                    + (s.guestVideoAllowed
                        ? "; with " + LiveStudioGuests
                            .MAX_CAMERA_GUESTS + " cameras at "
                            + s.guestVideoHeight + "p about "
                            + String.format(java.util.Locale.US,
                                "%.0f", LiveStudioGuests
                                    .estimateMbPerHour(
                                        s.maxGuests,
                                        LiveStudioGuests
                                            .MAX_CAMERA_GUESTS,
                                        s.guestVideoHeight))
                            + " megabytes per hour" : "")
                    + ". These are estimates; exact billing "
                    + "cannot be read from the app, so the hard "
                    + "guard is the real protection.");
                screen.button("Open guest session",
                    new Ui.Action() {
                        public void run() {
                            if (!ensurePermissions(act, screen)) {
                                return;
                            }
                            guests.hostStart(act, s);
                            screen.info(
                                "Opening guest session...");
                        }
                    });
                return screen;
            }
            // Hub, no session open.
            screen.hint("This is a private guest session for "
                + "this programme only, separate from the "
                + "public Live Voice Room. Only approved BCW "
                + "members you invite by name inside BCW can "
                + "enter; there is no external link and no join "
                + "code. Guests wait until you admit them. "
                + "Invite 3 to 4 people into your stream. "
                + "Guests join with microphone and, if you "
                + "allow it, camera. Audio-first is the "
                + "default: it costs almost nothing and saves "
                + "battery. Headphones for you and your guests "
                + "stop echo.");
            if (!guests.myInvites().isEmpty()) {
                screen.button("Your guest invitations, "
                        + guests.myInvites().size(),
                    new Ui.Action() {
                        public void run() {
                            act.navShowScreen(guestsScreen(act,
                                "invitations"));
                        }
                    });
            }
            screen.button("Host session settings",
                new Ui.Action() {
                    public void run() {
                        act.navShowScreen(
                            guestsScreen(act, "settings"));
                    }
                });
            screen.line(guests.usageWords());
            String hubWarning = guests.usageWarningWords();
            if (!hubWarning.isEmpty()) screen.line(hubWarning);
            screen.button("Open guest session", new Ui.Action() {
                public void run() {
                    if (!ensurePermissions(act, screen)) return;
                    guests.hostStart(act, s);
                    screen.info("Opening guest session...");
                }
            });
            return screen;
        }

        if (!guests.isHostMode()) {
            // Guest view of an open session: short, unchanged.
            screen.line("Programme: " + guests.programmeName()
                + ". Host: " + guests.hostName()
                + ". Your state: " + guests.myState() + "."
                + (guests.isMutedByHost()
                    ? " The host muted you." : ""));
            screen.hint("waiting".equals(guests.myState())
                ? "Nobody hears you yet. The host must admit "
                    + "you."
                : "You are in the stream. Viewers hear you "
                    + "when your mic is open.");
            toggle(act, screen, "My microphone muted",
                new BoolGetter() {
                    public boolean get() {
                        return guests.isSelfMuted();
                    }
                }, new BoolSetter() {
                    public void set(boolean v) {
                        guests.guestSetSelfMuted(v);
                    }
                }, "Your mic is muted.",
                "Your mic is open.");
            if (guests.hasCameraTrack()) {
                toggle(act, screen, "My camera on",
                    new BoolGetter() {
                        public boolean get() {
                            return guests.isMyCameraOn();
                        }
                    }, new BoolSetter() {
                        public void set(boolean v) {
                            guests.guestSetCameraOn(v);
                        }
                    }, "Your camera is on.",
                    "Your camera is off. Viewers no longer "
                        + "see you.");
            } else {
                screen.line("Camera: off, audio-only.");
            }
            screen.button("Leave guest session",
                new Ui.Action() {
                    public void run() {
                        guests.guestLeave();
                        act.replaceCurrentPreservingFocus(
                            guestsScreen(act));
                    }
                });
            return screen;
        }

        // Host view of an open session.
        int waiting = 0;
        for (LiveStudioGuests.Guest g : guests.guestList()) {
            if ("waiting".equals(g.state)) waiting++;
        }
        if ("invite".equals(section)) {
            final EditText memberField = screen.field(
                "Invite a BCW member by name", Ui.INPUT_TEXT);
            screen.button("Send BCW invitation", new Ui.Action() {
                public void run() {
                    String name = memberField.getText().toString()
                        .trim();
                    if (name.isEmpty()) {
                        screen.err(
                            "Type the member's name first.");
                        return;
                    }
                    guests.hostInviteMember(name);
                }
            });
            if (!guests.sentInvites().isEmpty()) {
                screen.subheading("Invitations you sent");
                for (LiveStudioGuests.Invite inv
                        : guests.sentInvites()) {
                    screen.line(inv.memberName + ": "
                        + inv.status + ".");
                }
            }
            return screen;
        }
        if ("waiting".equals(section)) {
            boolean anyWaiting = false;
            for (final LiveStudioGuests.Guest g
                    : guests.guestList()) {
                if (!"waiting".equals(g.state)) continue;
                anyWaiting = true;
                screen.line(g.name + ", waiting, "
                    + (g.cameraOn ? "with camera" : "audio-only")
                    + ". Nothing of theirs is in your stream "
                    + "yet.");
                screen.button("Admit " + g.name, new Ui.Action() {
                    public void run() {
                        guests.hostAdmit(g.guestId);
                    }
                });
                screen.button("Remove " + g.name,
                    new Ui.Action() {
                        public void run() {
                            guests.hostRemoveGuest(g.guestId);
                        }
                    });
            }
            if (!anyWaiting) {
                screen.line("Nobody is waiting.");
            }
            return screen;
        }
        if ("admitted".equals(section)) {
            boolean anyAdmitted = false;
            for (final LiveStudioGuests.Guest g
                    : guests.guestList()) {
                if (!"admitted".equals(g.state)) continue;
                anyAdmitted = true;
                screen.line(g.name + ", admitted, "
                    + (g.cameraOn ? "camera on" : "audio-only")
                    + (g.mutedByHost ? ", muted by you" : "")
                    + ", level " + g.peakPct + " percent.");
                stepper(act, screen,
                    g.name + " volume in stream", "percent",
                    0, 150, 10,
                    new IntGetter() {
                        public int get() { return g.volume; }
                    }, new IntSetter() {
                        public void set(int v) { g.volume = v; }
                    });
                toggle(act, screen, g.name + " muted",
                    new BoolGetter() {
                        public boolean get() {
                            return g.mutedByHost;
                        }
                    }, new BoolSetter() {
                        public void set(boolean v) {
                            guests.hostMuteGuest(g.guestId, v);
                        }
                    }, g.name + " muted. Viewers no longer "
                        + "hear them.",
                    g.name + " unmuted.");
                if (g.cameraOn) {
                    screen.button("Add " + g.name
                            + " camera to on-air scene",
                        new Ui.Action() {
                            public void run() {
                                addGuestToScene(act, g);
                                screen.ok(g.name + " camera "
                                    + "added to the on-air scene "
                                    + "with a name banner. "
                                    + "Arrange it in Sources.");
                            }
                        });
                }
                screen.button("Remove " + g.name,
                    new Ui.Action() {
                        public void run() {
                            Ui.confirm(act, "Remove " + g.name
                                    + " from the stream?",
                                new Ui.Action() {
                                    public void run() {
                                        guests.hostRemoveGuest(
                                            g.guestId);
                                    }
                                });
                        }
                    });
            }
            if (!anyAdmitted) {
                screen.line("No guests admitted yet.");
            }
            return screen;
        }
        if ("session".equals(section)) {
            screen.line(guests.usageWords());
            String openWarning = guests.usageWarningWords();
            if (!openWarning.isEmpty()) {
                screen.line(openWarning);
            }
            stepper(act, screen,
                "Guest volume in my ear, monitor", "percent",
                0, 100, 10,
                new IntGetter() {
                    public int get() {
                        return s.guestMonitorVolume;
                    }
                }, new IntSetter() {
                    public void set(int v) {
                        s.guestMonitorVolume = v;
                        guests.setMonitorVolume(v);
                    }
                });
            screen.hint("Echo warning: if guests play from "
                + "your speaker, your microphone may send their "
                + "voices back. Headphones stop this.");
            screen.button("Close guest session", new Ui.Action() {
                public void run() {
                    Ui.confirm(act, "Close the guest session? "
                            + "All guests are removed. Your "
                            + "stream itself continues.",
                        new Ui.Action() {
                            public void run() {
                                guests.hostEnd();
                                act.replaceCurrentPreservingFocus(
                                    guestsScreen(act));
                            }
                        });
                }
            });
            return screen;
        }
        // Host hub.
        screen.line("Admitted " + guests.admittedCount()
            + " of " + guests.maxGuests() + " maximum. Invite "
            + "approved BCW members by name below; they get a "
            + "BCW notification and a simple guest screen. "
            + "There is no external link and no join code.");
        screen.line(guests.usageWords());
        String hubWarning = guests.usageWarningWords();
        if (!hubWarning.isEmpty()) screen.line(hubWarning);
        screen.button("Invite a BCW member", new Ui.Action() {
            public void run() {
                act.navShowScreen(guestsScreen(act, "invite"));
            }
        });
        screen.button("Waiting guests, " + waiting,
            new Ui.Action() {
                public void run() {
                    act.navShowScreen(
                        guestsScreen(act, "waiting"));
                }
            });
        screen.button("Admitted guests, in your stream, "
                + guests.admittedCount(),
            new Ui.Action() {
                public void run() {
                    act.navShowScreen(
                        guestsScreen(act, "admitted"));
                }
            });
        screen.button("Guest session and monitor",
            new Ui.Action() {
                public void run() {
                    act.navShowScreen(
                        guestsScreen(act, "session"));
                }
            });
        return screen;
    }

    private static void addGuestToScene(MainActivity act,
            LiveStudioGuests.Guest guest) {
        LiveStudioStore.State st = state(act);
        LiveStudioStore.Scene scene = st.sceneById(
            LiveStudioEngine.get(act).currentSceneId());
        if (scene == null) return;
        addGuestToScene(act, guest, scene, false);
    }

    /** Add one admitted guest camera to one scene. The same
     *  guest can be added to other scenes too, small in one
     *  and full screen in another; each scene keeps its own
     *  position/size and switching scenes does not disconnect
     *  or re-invite the guest. */
    private static void addGuestToScene(MainActivity act,
            LiveStudioGuests.Guest guest,
            LiveStudioStore.Scene scene, boolean fullScreen) {
        for (LiveStudioStore.Source src : scene.sources) {
            if (LiveStudioStore.SRC_GUEST.equals(src.type)
                    && guest.guestId.equals(src.guestId)) {
                return; // already in the scene
            }
        }
        pushUndo(act);
        int slot = 0;
        for (LiveStudioStore.Source src : scene.sources) {
            if (LiveStudioStore.SRC_GUEST.equals(src.type)) {
                slot++;
            }
        }
        LiveStudioStore.Source cam = new LiveStudioStore.Source();
        cam.type = LiveStudioStore.SRC_GUEST;
        cam.name = guest.name + " camera";
        cam.guestId = guest.guestId;
        if (fullScreen) {
            cam.x = 0; cam.y = 0; cam.w = 100; cam.h = 100;
        } else {
            cam.x = 2 + slot * 26;
            cam.y = 62;
            cam.w = 24;
            cam.h = 24;
        }
        scene.sources.add(cam);
        LiveStudioStore.Source banner =
            new LiveStudioStore.Source();
        banner.type = LiveStudioStore.SRC_TEXT;
        banner.name = guest.name + " name banner";
        banner.text = guest.name;
        banner.x = fullScreen ? 2 : cam.x;
        banner.y = fullScreen ? 90 : 87;
        banner.w = fullScreen ? 40 : 24;
        banner.h = 7;
        banner.fontSizePct = 4;
        scene.sources.add(banner);
        save(act);
        LiveStudioEngine.get(act).sourcesChanged();
    }

    private static void addGuestBannerToScene(MainActivity act,
            LiveStudioGuests.Guest guest,
            LiveStudioStore.Scene scene) {
        for (LiveStudioStore.Source src : scene.sources) {
            if ((guest.name + " name banner").equals(src.name)) {
                return;
            }
        }
        pushUndo(act);
        LiveStudioStore.Source banner =
            new LiveStudioStore.Source();
        banner.type = LiveStudioStore.SRC_TEXT;
        banner.name = guest.name + " name banner";
        banner.text = guest.name;
        banner.x = 2; banner.y = 87; banner.w = 40;
        banner.h = 7; banner.fontSizePct = 4;
        scene.sources.add(banner);
        save(act);
        LiveStudioEngine.get(act).sourcesChanged();
    }

    /** Simple guest screen for an invited BCW member. Opens
     *  from the invitation notification or the Home guest
     *  invitation button even while Live Studio is Hidden for
     *  ordinary members. No host studio controls, scenes or
     *  destinations here: programme/host, waiting or admitted,
     *  microphone, camera, mute and leave only. */
    public static Ui.Screen guestInvitationScreen(
            final MainActivity act) {
        final LiveStudioGuests guests = LiveStudioGuests.get();
        final Ui.Screen screen =
            new Ui.Screen(act, "Live Studio guest");
        guests.setListener(new LiveStudioGuests.Listener() {
            public void onGuestsChanged() {
                if (act.isCurrent(screen)) {
                    act.replaceCurrentPreservingFocus(
                        guestInvitationScreen(act));
                }
            }
            public void onStatus(String message) {
                if (act.isCurrent(screen)) screen.ok(message);
            }
            public void onError(String message) {
                if (act.isCurrent(screen)) screen.err(message);
            }
        });
        if (guests.isSessionOpen() && !guests.isHostMode()) {
            screen.line("Programme: " + guests.programmeName()
                + ". Host: " + guests.hostName() + ".");
            screen.line("Your state: " + guests.myState() + "."
                + (guests.isMutedByHost()
                    ? " The host muted you." : ""));
            screen.hint("waiting".equals(guests.myState())
                ? "Nobody hears or sees you yet. The host must "
                    + "admit you. Headphones stop echo."
                : "You are in the stream. Viewers hear you "
                    + "when your microphone is open.");
            toggle(act, screen, "My microphone muted",
                new BoolGetter() {
                    public boolean get() {
                        return guests.isSelfMuted();
                    }
                }, new BoolSetter() {
                    public void set(boolean v) {
                        guests.guestSetSelfMuted(v);
                    }
                }, "Your mic is muted.",
                "Your mic is open.");
            if (guests.hasCameraTrack()) {
                toggle(act, screen, "My camera on",
                    new BoolGetter() {
                        public boolean get() {
                            return guests.isMyCameraOn();
                        }
                    }, new BoolSetter() {
                        public void set(boolean v) {
                            guests.guestSetCameraOn(v);
                        }
                    }, "Your camera is on.",
                    "Your camera is off. Viewers no longer "
                        + "see you.");
            } else {
                screen.line("Camera: off, audio-only.");
            }
            screen.button("Leave guest session",
                new Ui.Action() {
                    public void run() {
                        guests.guestLeave();
                        act.replaceCurrentPreservingFocus(
                            guestInvitationScreen(act));
                    }
                });
            return screen;
        }
        if (guests.isSessionOpen() && guests.isHostMode()) {
            screen.line("You are hosting a guest session. "
                + "Open Guests in Live Studio for host "
                + "controls.");
            screen.button("Open Guests host controls",
                new Ui.Action() {
                    public void run() {
                        act.navShowScreen(guestsScreen(act));
                    }
                });
            return screen;
        }
        guests.fetchMyInvites(act);
        screen.hint("Only approved BCW members can be invited "
            + "as guests. There is no external link and no "
            + "join code.");
        if (guests.myInvites().isEmpty()) {
            screen.line("No guest invitation right now. When a "
                + "host invites you inside BCW, the invitation "
                + "appears here and as a notification.");
            screen.button("Check for invitations again",
                new Ui.Action() {
                    public void run() {
                        guests.fetchMyInvites(act);
                        screen.info("Checking for invitations.");
                    }
                });
            return screen;
        }
        screen.subheading("Your guest invitations");
        for (final LiveStudioGuests.Invite inv
                : guests.myInvites()) {
            screen.line(inv.hostName
                + " invited you to join their stream as a guest"
                + (inv.videoAllowed
                    ? ", camera allowed up to "
                        + inv.videoHeight + "p"
                    : ", audio-only")
                + ". You will wait until the host admits you.");
            screen.button("Accept invitation from " + inv.hostName,
                new Ui.Action() {
                    public void run() {
                        if (!ensurePermissions(act, screen)) {
                            return;
                        }
                        guests.guestAcceptInvite(act,
                            inv.inviteId, "", inv.videoAllowed);
                        screen.info("Accepting. You will wait "
                            + "until the host admits you.");
                    }
                });
            screen.button("Accept invitation from " + inv.hostName
                    + ", audio-only",
                new Ui.Action() {
                    public void run() {
                        if (!ensurePermissions(act, screen)) {
                            return;
                        }
                        guests.guestAcceptInvite(act,
                            inv.inviteId, "", false);
                        screen.info("Accepting audio-only. You "
                            + "will wait until the host admits "
                            + "you.");
                    }
                });
            screen.button("Decline invitation from "
                    + inv.hostName,
                new Ui.Action() {
                    public void run() {
                        guests.guestDeclineInvite(act,
                            inv.inviteId);
                    }
                });
        }
        return screen;
    }
}
