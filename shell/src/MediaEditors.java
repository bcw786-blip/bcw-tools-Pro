package __PACKAGE__;

import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.media.MediaMuxer;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.text.Editable;
import android.text.SpannableString;
import android.text.TextWatcher;
import android.text.style.AbsoluteSizeSpan;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.VideoView;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * BCW Jumbo Media Editor (owner order 2026-12-26):
 * one entry; choosing a file opens the audio interface for an
 * audio file and the video interface for a video file (routed
 * by MIME type, extension and the actual tracks in the file).
 * A video's sound can still be edited on its own. This file
 * grew from the phase-2 Audio Editor / Video Editor; their
 * labels, fast-copy exports, clip list, Share/Open routes and
 * feature-control keys are preserved.
 *
 * Audio interface (media at top, feature tiles in rows
 * of three under categories, one feature open at a time): trim,
 * cut out the selected part, split at a point, join several
 * files, volume, fade in/out, normalize, speed with the voice
 * pitch kept (WSOLA time-stretch), pitch shift in semitones,
 * reverse, trim/remove silence, mix a background sound with
 * optional ducking, extract a video's sound, convert to WAV /
 * M4A (AAC) / OGG Opus with bitrate, sample-rate and channel
 * choices, spoken sound levels, title/artist/album tags,
 * settings undo and a saved project. The work is a real PCM
 * pipeline: decode with MediaExtractor + MediaCodec to a
 * temporary 16-bit PCM file, process it streaming (never the
 * whole file in memory), then encode with MediaCodec +
 * MediaMuxer or write WAV. MP3 encoding is NOT offered:
 * Android phones have no MP3 encoder, and no fake button is
 * shown for it.
 *
 * Video interface (preview at top, feature tiles, one
 * feature open at a time): preview, trim, clip
 * list (now also clips from different videos, with move
 * up/down), frame capture, fast-copy MP4 trim/join exactly as
 * before, plus a re-encode export through AndroidX Media3
 * Transformer 1.8.0 (Apache-2.0, public app only, offline):
 * exact trim, join different videos, split, crop, resize,
 * rotate, flip, speed, mute, replace or add sound, volume
 * and fades, title text, subtitle burn-in from an SRT file,
 * picture/logo overlay, blurred or black background padding,
 * brightness/contrast/saturation/hue, grayscale, invert,
 * sepia, blur, resolution/frame-rate/bitrate choices, GIF
 * export (own GIF89a encoder over extracted frames) and
 * extract-sound. No crossfade transition: Transformer 1.8
 * has no transition API, so none is promised. Reverse video
 * is limited (short, small) and says so.
 *
 * Jumbo additions (owner order 2026-12-26 late morning):
 * locked H/M/S/ms markers with a separate playhead in both
 * interfaces, timeline parts/clips with insert/copy/paste/
 * move/split/merge, multiple music regions with volume
 * automation and sidechain ducking, selected-region effects
 * (echo/reverb with full parameters and presets, chorus,
 * flanger, tremolo, distortion, telephone, bass/treble,
 * compressor, limiter, gate, spectral noise reduction,
 * bit-crush, stereo width, pan, hum removal, de-esser),
 * silence removal with threshold/gap/pad for audio and
 * video, AAC/AMR converter outputs beside M4A/WAV/OGG Opus,
 * audio-to-video with several timed pictures and light
 * movement, and background processing with Hide, a progress
 * notification, Cancel and completion in the same
 * notification. Pure rules live in JumboCore.java, streaming
 * PCM DSP in JumboDsp.java, jobs in JumboJobs.java.
 * Recording/camera/picture/online-library screens are a
 * separate worker's Jumbo*.java files; this file only leaves
 * the documented reflection entry hooks below and shows a
 * button only when that screen class really exists.
 *
 * Honest limits are stated on the screens. Exports run in
 * the background with a status line, percent progress and a
 * Cancel export button; leaving the screen stops playback
 * but never cancels a running export. Finished files go to the
 * Downloads folder (MediaStore on Android 10 and newer, no
 * permission needed; on older Android the public Downloads
 * folder when storage permission is allowed, otherwise this
 * app's own folder plus the Share last exported file button).
 *
 * Admin safety: every Media3 reference lives inside the
 * nested TransformEngine class, which is only touched after
 * an ApiClient.isAdmin() guard, so the light Admin app (no
 * Media3 packaged) compiles this shared file and never loads
 * those classes. Do not move Media3 types out of
 * TransformEngine.
 */
public final class MediaEditors {
    private MediaEditors() {}

    private static final String TAG = "BCW-MEDIA";
    private static final String CLIPS_KEY = "bcw_video_clips";
    private static final String AUDIO_PROJECT_KEY =
        "bcw_media_audio_project";
    private static final String VIDEO_PROJECT_KEY =
        "bcw_media_video_project";

    // ================= shared state =================

    private static class EditorState {
        Ui.Screen screen;
        volatile boolean cancelled;
        volatile boolean exporting;
        Uri lastShareUri;
        String lastName = "";
        String lastMime = "";
        Button shareBtn;
        /** Extra honest note appended to the success message
         *  (for example tags that could not be written). Set
         *  by export work on the background thread. */
        volatile String exportNote = "";
        /** Project open: keep the restored trim instead of
         *  load resetting it to the whole file. */
        boolean preserveTrimOnce;
        /** Settings undo: snapshots of field texts taken
         *  before each action, newest last. */
        final List<String[]> undoStack = new ArrayList<String[]>();
        final List<EditText> undoFields = new ArrayList<EditText>();
        /** Project save: checkboxes and spinners with their
         *  stable labels (fields use undoFields + their
         *  content descriptions). */
        final List<CheckBox> projectChecks =
            new ArrayList<CheckBox>();
        final List<Spinner> projectSpins = new ArrayList<Spinner>();
        final List<String> projectSpinLabels =
            new ArrayList<String>();
        /** Background processing job for the running export. */
        volatile JumboJobs.Job job;
        long lastJobNotifyMs;
        /** Shared Jumbo sound design for audio and video. */
        final List<JumboCore.MusicTrack> musicTracks =
            new ArrayList<JumboCore.MusicTrack>();
        final List<JumboCore.EffectRegion> effectRegions =
            new ArrayList<JumboCore.EffectRegion>();
        JumboCore.Part clipboardPart;
        JumboCore.MusicTrack clipboardTrack;
        JumboCore.EffectRegion clipboardEffect;
        /** Every H/M/S/ms time box group, for duration shape. */
        final List<TimeFields> allTimeFields =
            new ArrayList<TimeFields>();
    }

    /**
     * Entry-hook contract for the separate recording/camera/
     * picture/online-library worker. A hook class in this
     * package provides:
     *   public static Ui.Screen screen(MainActivity act,
     *                                  String mode)
     * Modes used here: "audio-record", "video-record",
     * "camera-photo", "picture-editor", "online-library".
     * A downloaded-library picker may instead provide:
     *   public static void pick(MainActivity act,
     *                           JumboPickCallback callback)
     * Buttons are only shown when the class/method exists, so
     * there is never a fake entry before that work lands.
     */
    public interface JumboPickCallback {
        void run(Uri uri, String name, String credit);
    }

    private static Class<?> jumboHookClass(String simpleName) {
        try {
            String pkg = MediaEditors.class.getPackage() == null
                ? "" : MediaEditors.class.getPackage().getName();
            return Class.forName(pkg + "." + simpleName);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean jumboHookExists(String simpleName,
            String method) {
        Class<?> cls = jumboHookClass(simpleName);
        if (cls == null) return false;
        try {
            if ("pick".equals(method)) {
                cls.getMethod("pick", MainActivity.class,
                    JumboPickCallback.class);
            } else {
                cls.getMethod("screen", MainActivity.class,
                    String.class);
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void openJumboHook(final MainActivity act,
            final Ui.Screen from, final String simpleName,
            final String mode) {
        try {
            Class<?> cls = jumboHookClass(simpleName);
            if (cls == null) throw new Exception("missing");
            Object screen = cls.getMethod("screen",
                MainActivity.class, String.class)
                .invoke(null, act, mode);
            if (screen instanceof Ui.Screen) {
                act.navShowScreen((Ui.Screen) screen);
                return;
            }
            throw new Exception("bad screen");
        } catch (Throwable t) {
            from.err("That part of BCW Jumbo Media Editor is "
                + "not ready in this build yet.");
        }
    }

    private static void addJumboHookButton(final MainActivity act,
            Ui.Screen screen, String label, String simpleName,
            final String mode) {
        if (!jumboHookExists(simpleName, "screen")) return;
        final String cls = simpleName;
        screen.button(label, new Ui.Action() {
            public void run() {
                openJumboHook(act, screen, cls, mode);
            }
        });
    }

    private static boolean libraryPickAvailable() {
        return jumboHookExists("JumboLibrary", "pick");
    }

    private static boolean pickFromLibrary(MainActivity act,
            JumboPickCallback callback) {
        try {
            Class<?> cls = jumboHookClass("JumboLibrary");
            if (cls == null) return false;
            cls.getMethod("pick", MainActivity.class,
                JumboPickCallback.class)
                .invoke(null, act, callback);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Remember the current settings before an action runs. */
    private static void snapshotSettings(EditorState st) {
        if (st.undoFields.isEmpty()) return;
        String[] snap = new String[st.undoFields.size()];
        for (int i = 0; i < snap.length; i++) {
            EditText f = st.undoFields.get(i);
            snap[i] = f == null || f.getText() == null
                ? "" : f.getText().toString();
        }
        if (!st.undoStack.isEmpty()
                && Arrays.equals(st.undoStack.get(
                    st.undoStack.size() - 1), snap)) {
            return;
        }
        st.undoStack.add(snap);
        while (st.undoStack.size() > 20) st.undoStack.remove(0);
    }

    private static void undoSettings(EditorState st) {
        if (st.undoStack.isEmpty()) {
            st.screen.info("Nothing to undo yet. Undo works "
                + "after you change settings and use an action.");
            return;
        }
        String[] snap = st.undoStack.remove(st.undoStack.size() - 1);
        for (int i = 0; i < snap.length && i < st.undoFields.size();
                i++) {
            if (st.undoFields.get(i) != null) {
                st.undoFields.get(i).setText(snap[i]);
            }
        }
        st.screen.ok("Settings restored to before the last "
            + "action. Total " + st.undoStack.size()
            + (st.undoStack.size() == 1
                ? " undo step left." : " undo steps left."));
    }

    /**
     * Sections + search on one editor screen: every control is
     * registered with the words a member might search for.
     * Typing in the search field hides non-matching controls
     * (GONE, so TalkBack swipes skip them) and announces how
     * many controls match. A section heading that matches
     * shows its whole section. Clearing the search shows
     * everything again. Nothing is removed, only hidden, so
     * field values and state are never lost.
     */
    private static final class Filter {
        final Ui.Screen screen;
        final List<View> views = new ArrayList<View>();
        final List<String> keys = new ArrayList<String>();
        final List<Integer> sections = new ArrayList<Integer>();
        final List<View> headings = new ArrayList<View>();
        final List<String> headingKeys = new ArrayList<String>();
        TextView countLine;
        int currentSection = -1;

        Filter(Ui.Screen screen) { this.screen = screen; }

        void heading(String text, String keywords) {
            TextView h = screen.subheadingStop(text);
            headings.add(h);
            headingKeys.add((text + " " + keywords)
                .toLowerCase(Locale.ENGLISH));
            currentSection = headings.size() - 1;
        }

        /** Register the views just added to the screen root
         *  (from child index {@code from} to the end). */
        void registerFrom(int from, String keywords) {
            for (int i = from; i < screen.root.getChildCount(); i++) {
                views.add(screen.root.getChildAt(i));
                keys.add(keywords.toLowerCase(Locale.ENGLISH));
                sections.add(Integer.valueOf(currentSection));
            }
        }

        void register(View view, String keywords) {
            views.add(view);
            keys.add(keywords.toLowerCase(Locale.ENGLISH));
            sections.add(Integer.valueOf(currentSection));
        }

        void apply(String rawQuery) {
            String query = rawQuery == null ? ""
                : rawQuery.trim().toLowerCase(Locale.ENGLISH);
            if (query.isEmpty()) {
                for (View v : views) v.setVisibility(View.VISIBLE);
                for (View h : headings) h.setVisibility(View.VISIBLE);
                if (countLine != null) {
                    countLine.setText("Showing all controls.");
                }
                return;
            }
            boolean[] sectionMatch = new boolean[headings.size()];
            for (int i = 0; i < headings.size(); i++) {
                sectionMatch[i] = headingKeys.get(i).contains(query);
            }
            boolean[] sectionShown = new boolean[headings.size()];
            int shown = 0;
            for (int i = 0; i < views.size(); i++) {
                int sec = sections.get(i).intValue();
                boolean match = keys.get(i).contains(query)
                    || (sec >= 0 && sectionMatch[sec]);
                views.get(i).setVisibility(
                    match ? View.VISIBLE : View.GONE);
                if (match) {
                    shown++;
                    if (sec >= 0) sectionShown[sec] = true;
                }
            }
            for (int i = 0; i < headings.size(); i++) {
                headings.get(i).setVisibility(sectionShown[i]
                    ? View.VISIBLE : View.GONE);
            }
            if (countLine != null) {
                countLine.setText(shown == 0
                    ? "No control matches " + query
                        + ". Clear the search to show all controls."
                    : "Showing " + shown
                        + (shown == 1 ? " control" : " controls")
                        + " matching " + query + ".");
            }
        }
    }

    private static Button fbtn(Filter filter, String label,
            String keywords, Ui.Action action) {
        int from = filter.screen.root.getChildCount();
        Button btn = filter.screen.button(label, action);
        filter.registerFrom(from, label + " " + keywords);
        return btn;
    }

    private static EditText ffld(Filter filter, String label,
            int inputType, String hint, String keywords) {
        int from = filter.screen.root.getChildCount();
        EditText field = filter.screen.field(label, inputType, hint);
        filter.registerFrom(from, label + " " + keywords);
        return field;
    }

    private static CheckBox fchk(Filter filter, String label,
            boolean checked, String keywords) {
        int from = filter.screen.root.getChildCount();
        CheckBox box = filter.screen.check(label, checked);
        filter.registerFrom(from, label + " " + keywords);
        return box;
    }

    private static Spinner fspin(Filter filter, String label,
            String[] options, String keywords) {
        int from = filter.screen.root.getChildCount();
        Spinner spinner = NativeTools.spinner(filter.screen, label,
            options);
        makeSelectRow(filter.screen.act, filter.screen.root,
            label, spinner);
        filter.registerFrom(from, label + " " + keywords);
        return spinner;
    }

    private static TextView fline(Filter filter, String text,
            String keywords) {
        int from = filter.screen.root.getChildCount();
        TextView line = filter.screen.line(text);
        filter.registerFrom(from, text + " " + keywords);
        return line;
    }

    private static void fhint(Filter filter, String text,
            String keywords) {
        int from = filter.screen.root.getChildCount();
        filter.screen.hint(text);
        filter.registerFrom(from, keywords);
    }


    // ================= feature tiles / panels (2026-12-27) =================
    /**
     * Owner interface order 2026-12-27 (AudioLab-style layout,
     * BCW flow): the chosen media stays at the top, below it
     * feature tiles in rows of three under category headings,
     * one swipe per feature. Tapping a tile opens ONLY that
     * feature: tiles hide, the media header stays, and only
     * that feature's controls are shown, with Preview/listen,
     * Undo, Reset markers and Back to all features at its end.
     * Controls are still built once, in their old order, with
     * the same fields and export code; Panels only captures
     * which root views belong to which feature and toggles
     * visibility (GONE, so TalkBack swipes skip hidden work).
     * Select rows replace spinners on screen: one row speaks
     * "Select label: current choice" and opens a list; the
     * hidden spinner keeps the value every export reads.
     */
    private static Panels activePanels;

    private static final class SelectRow {
        final Button button;
        final String label;
        final Spinner spinner;
        SelectRow(Button button, String label, Spinner spinner) {
            this.button = button;
            this.label = label;
            this.spinner = spinner;
        }
        void refresh() {
            Object item = spinner.getSelectedItem();
            String text = "Select " + label + ": "
                + (item == null ? "nothing chosen"
                    : item.toString());
            button.setText(text);
            button.setContentDescription(text
                + ". Opens the list of choices.");
        }
    }

    private static final class Panels {
        static final int HOME = 0;
        static final int FEATURE = 1;
        static final int SELECT = 2;

        final MainActivity act;
        final Ui.Screen screen;
        final EditorState st;
        final Ui.Action defaultPreview;
        final Ui.Action resetMarkers;
        final JumboCore.Markers markers;
        final LinearLayout featureHeader;
        final TextView featureTitle;
        final Button featureBack;
        final LinearLayout selectBox;
        final LinearLayout tilesBox;
        final EditText searchField;
        final TextView searchCount;
        final List<Feature> features = new ArrayList<Feature>();
        final List<SelectRow> selectRows =
            new ArrayList<SelectRow>();
        final List<TextView> markerLines =
            new ArrayList<TextView>();
        final List<View> categoryHeadings =
            new ArrayList<View>();
        final List<String> categoryNames =
            new ArrayList<String>();
        Feature current;
        Feature open;
        int mark;
        int mode = HOME;
        Button selectReturnButton;

        static final class Feature {
            final String category;
            final String name;
            final String keywords;
            final List<View> views = new ArrayList<View>();
            Ui.Action preview;
            Button tile;
            Feature(String category, String name,
                    String keywords) {
                this.category = category;
                this.name = name;
                this.keywords = (category + " " + name + " "
                    + keywords).toLowerCase(Locale.ENGLISH);
            }
        }

        Panels(final MainActivity act, final Ui.Screen screen,
                EditorState st, JumboCore.Markers markers,
                Ui.Action defaultPreview,
                Ui.Action resetMarkers, String searchLabel) {
            this.act = act;
            this.screen = screen;
            this.st = st;
            this.markers = markers;
            this.defaultPreview = defaultPreview;
            this.resetMarkers = resetMarkers;
            featureHeader = container(screen);
            featureBack = dynButton(act, featureHeader,
                "Back to all features", new Ui.Action() {
                    public void run() { goHome(); }
                });
            featureTitle = boxLine(act, featureHeader, "");
            featureTitle.setTypeface(Typeface.DEFAULT_BOLD);
            featureTitle.setTextSize(20);
            featureHeader.setVisibility(View.GONE);
            selectBox = container(screen);
            selectBox.setVisibility(View.GONE);
            tilesBox = container(screen);
            searchField = boxField(act, tilesBox, null,
                searchLabel, Ui.INPUT_TEXT,
                "Type part of a feature name, for example "
                + "trim, mix or convert", "");
            searchCount = boxLine(act, tilesBox,
                "Showing all features.");
            searchField.addTextChangedListener(
                new TextWatcher() {
                    public void beforeTextChanged(
                            CharSequence s, int a, int b,
                            int c) {}
                    public void onTextChanged(CharSequence s,
                            int a, int b, int c) {}
                    public void afterTextChanged(Editable s) {
                        applySearch(s == null ? ""
                            : s.toString());
                    }
                });
            dynButton(act, tilesBox,
                "Clear feature search, show all features",
                new Ui.Action() {
                    public void run() {
                        searchField.setText("");
                        screen.announce("Search cleared. "
                            + "Showing all features.");
                    }
                });
            activePanels = this;
        }

        void begin(String category, String name,
                String keywords) {
            begin(category, name, keywords, null);
        }

        void begin(String category, String name,
                String keywords, Ui.Action preview) {
            closeCurrent();
            Feature found = null;
            for (Feature f : features) {
                if (f.category.equals(category)
                        && f.name.equals(name)) {
                    found = f;
                    break;
                }
            }
            if (found == null) {
                found = new Feature(category, name, keywords);
                features.add(found);
            }
            if (preview != null) found.preview = preview;
            current = found;
            mark = screen.root.getChildCount();
        }

        void closeCurrent() {
            if (current == null) return;
            for (int i = mark;
                    i < screen.root.getChildCount(); i++) {
                View v = screen.root.getChildAt(i);
                if (!current.views.contains(v)) {
                    current.views.add(v);
                }
            }
            current = null;
        }

        /** Tile rows of three; each tile is one swipe stop. */
        void finish() {
            closeCurrent();
            List<String> categories = new ArrayList<String>();
            for (Feature f : features) {
                if (!categories.contains(f.category)) {
                    categories.add(f.category);
                }
            }
            for (String category : categories) {
                TextView heading = Ui.lineText(act, category);
                heading.setTypeface(Typeface.DEFAULT_BOLD);
                heading.setTextSize(20);
                addToBox(act, tilesBox, heading, 22);
                categoryHeadings.add(heading);
                categoryNames.add(category);
                List<Feature> inCategory =
                    new ArrayList<Feature>();
                for (Feature f : features) {
                    if (f.category.equals(category)) {
                        inCategory.add(f);
                    }
                }
                for (int i = 0; i < inCategory.size(); i += 3) {
                    LinearLayout row = new LinearLayout(act);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    addToBox(act, tilesBox, row, 8);
                    for (int j = i;
                            j < Math.min(i + 3,
                                inCategory.size()); j++) {
                        final Feature f = inCategory.get(j);
                        Button tile = new Button(act);
                        tile.setText(f.name);
                        tile.setAllCaps(false);
                        tile.setTextSize(15);
                        tile.setMinHeight(dp(act, 68));
                        tile.setMaxLines(3);
                        tile.setGravity(Gravity.CENTER);
                        tile.setSoundEffectsEnabled(true);
                        tile.setContentDescription(f.name + ", "
                            + f.category + " feature");
                        tile.setOnClickListener(
                            new View.OnClickListener() {
                                public void onClick(View v) {
                                    Ui.activate(v,
                                        new Ui.Action() {
                                            public void run() {
                                                openFeature(f);
                                            }
                                        });
                                }
                            });
                        LinearLayout.LayoutParams p =
                            new LinearLayout.LayoutParams(0,
                                ViewGroup.LayoutParams
                                    .WRAP_CONTENT, 1f);
                        p.leftMargin = dp(act, j == i ? 0 : 6);
                        row.addView(tile, p);
                        f.tile = tile;
                    }
                }
            }
            // Footer for every feature: preview/listen, Undo
            // after applying, reset markers, back to tiles.
            for (final Feature f : features) {
                LinearLayout footer = container(screen);
                boxLine(act, footer, f.name
                    + ", finish and check");
                final Ui.Action preview = f.preview != null
                    ? f.preview : defaultPreview;
                if (preview != null) {
                    dynButton(act, footer,
                        "Preview or listen to selected part",
                        new Ui.Action() {
                            public void run() { preview.run(); }
                        });
                }
                dynButton(act, footer,
                    "Undo, back to settings before last action",
                    new Ui.Action() {
                        public void run() {
                            if (st != null) undoSettings(st);
                        }
                    });
                if (resetMarkers != null) {
                    dynButton(act, footer,
                        "Reset markers to whole file",
                        new Ui.Action() {
                            public void run() {
                                resetMarkers.run();
                                refreshMarkerLines();
                            }
                        });
                }
                dynButton(act, footer,
                    "Share last exported file",
                    new Ui.Action() {
                        public void run() {
                            if (st != null) shareLast(act, st);
                        }
                    });
                dynButton(act, footer, "Back to all features",
                    new Ui.Action() {
                        public void run() { goHome(); }
                    });
                f.views.add(footer);
            }
            for (Feature f : features) {
                for (View v : f.views) {
                    v.setVisibility(View.GONE);
                }
            }
            featureHeader.setVisibility(View.GONE);
            selectBox.setVisibility(View.GONE);
            tilesBox.setVisibility(View.VISIBLE);
            mode = HOME;
            refreshSelectRows();
            if (activePanels == this) activePanels = null;
            screen.onBack = new Runnable() {
                public void run() {
                    if (mode == SELECT) {
                        closeSelect();
                    } else if (mode == FEATURE) {
                        goHome();
                    } else {
                        act.navBack();
                    }
                }
            };
        }

        void openByName(String name) {
            for (Feature f : features) {
                if (f.name.equals(name)) {
                    openFeature(f);
                    return;
                }
            }
        }

        void openFeature(Feature f) {
            open = f;
            mode = FEATURE;
            if (st != null) snapshotSettings(st);
            tilesBox.setVisibility(View.GONE);
            selectBox.setVisibility(View.GONE);
            featureHeader.setVisibility(View.VISIBLE);
            featureTitle.setText(f.name);
            for (Feature each : features) {
                int vis = each == f
                    ? View.VISIBLE : View.GONE;
                for (View v : each.views) v.setVisibility(vis);
            }
            refreshSelectRows();
            refreshMarkerLines();
            screen.announce(f.name + " opened. Only this "
                + "feature is shown below your file. Back to "
                + "all features is at the top of this feature "
                + "and again at its end.");
            Ui.focusView(featureBack);
        }

        void goHome() {
            Feature was = open;
            open = null;
            mode = HOME;
            for (Feature each : features) {
                for (View v : each.views) {
                    v.setVisibility(View.GONE);
                }
            }
            featureHeader.setVisibility(View.GONE);
            selectBox.setVisibility(View.GONE);
            tilesBox.setVisibility(View.VISIBLE);
            refreshSelectRows();
            screen.announce("All features. Your file is at "
                + "the top. Swipe through the feature tiles, "
                + "three in each row, and double tap one to "
                + "open only that feature.");
            if (was != null && was.tile != null) {
                Ui.focusView(was.tile);
            }
        }

        void applySearch(String raw) {
            String query = raw == null ? ""
                : raw.trim().toLowerCase(Locale.ENGLISH);
            int shown = 0;
            for (Feature f : features) {
                boolean match = query.isEmpty()
                    || f.keywords.contains(query);
                if (f.tile != null) {
                    f.tile.setVisibility(match
                        ? View.VISIBLE : View.GONE);
                }
                if (match) shown++;
            }
            for (int i = 0; i < categoryHeadings.size(); i++) {
                boolean any = false;
                for (Feature f : features) {
                    if (f.category.equals(categoryNames.get(i))
                            && f.tile != null
                            && f.tile.getVisibility()
                                == View.VISIBLE) {
                        any = true;
                    }
                }
                categoryHeadings.get(i).setVisibility(any
                    ? View.VISIBLE : View.GONE);
            }
            searchCount.setText(query.isEmpty()
                ? "Showing all features."
                : shown == 0
                    ? "No feature matches " + query
                        + ". Clear the search to show all "
                        + "features."
                    : "Showing " + shown
                        + (shown == 1 ? " feature" : " features")
                        + " matching " + query + ".");
        }

        void refreshSelectRows() {
            for (SelectRow row : selectRows) row.refresh();
        }

        void refreshMarkerLines() {
            if (markers == null) return;
            for (TextView line : markerLines) {
                line.setText(markers.words());
            }
        }

        void openSelect(final String label,
                final Spinner spinner, final Button button) {
            mode = SELECT;
            selectReturnButton = button;
            tilesBox.setVisibility(View.GONE);
            featureHeader.setVisibility(View.GONE);
            for (Feature each : features) {
                for (View v : each.views) {
                    v.setVisibility(View.GONE);
                }
            }
            selectBox.removeAllViews();
            TextView heading = boxLine(act, selectBox,
                "Select " + label);
            heading.setTypeface(Typeface.DEFAULT_BOLD);
            heading.setTextSize(20);
            int count = spinner.getAdapter() == null ? 0
                : spinner.getAdapter().getCount();
            int selected = spinner.getSelectedItemPosition();
            for (int i = 0; i < count; i++) {
                final int index = i;
                Object item = spinner.getAdapter().getItem(i);
                String text = item == null ? ""
                    : item.toString();
                dynButton(act, selectBox,
                    text + (i == selected
                        ? ", selected now" : ""),
                    new Ui.Action() {
                        public void run() {
                            spinner.setSelection(index);
                            refreshSelectRows();
                            Object chosen =
                                spinner.getSelectedItem();
                            closeSelect();
                            screen.announce(label + ": "
                                + (chosen == null ? ""
                                    : chosen.toString())
                                + " selected.");
                        }
                    });
            }
            dynButton(act, selectBox,
                "Back without changing " + label,
                new Ui.Action() {
                    public void run() { closeSelect(); }
                });
            selectBox.setVisibility(View.VISIBLE);
            screen.announce("Select " + label
                + ". Swipe through the choices and double "
                + "tap one.");
            Ui.focusView(heading);
        }

        void closeSelect() {
            selectBox.setVisibility(View.GONE);
            if (open != null) {
                mode = FEATURE;
                featureHeader.setVisibility(View.VISIBLE);
                for (Feature each : features) {
                    int vis = each == open
                        ? View.VISIBLE : View.GONE;
                    for (View v : each.views) {
                        v.setVisibility(vis);
                    }
                }
            } else {
                mode = HOME;
                tilesBox.setVisibility(View.VISIBLE);
            }
            refreshSelectRows();
            if (selectReturnButton != null) {
                Ui.focusView(selectReturnButton);
            }
        }
    }

    /**
     * Turn a just-created spinner into a Select row: hide the
     * spinner and its label line, put one button in their
     * place. The spinner object stays alive for every export
     * and project save that reads it.
     */
    private static void makeSelectRow(final MainActivity act,
            LinearLayout parent, final String label,
            final Spinner spinner) {
        if (activePanels == null || parent == null) return;
        final Panels panels = activePanels;
        int index = parent.indexOfChild(spinner);
        if (index < 0) return;
        spinner.setVisibility(View.GONE);
        if (index > 0) {
            View before = parent.getChildAt(index - 1);
            if (before instanceof TextView) {
                before.setVisibility(View.GONE);
            }
        }
        final Button button = new Button(act);
        button.setAllCaps(false);
        button.setTextSize(17);
        button.setGravity(Gravity.START
            | Gravity.CENTER_VERTICAL);
        button.setMinHeight(dp(act, 56));
        int pad = dp(act, 16);
        button.setPadding(pad, dp(act, 10), pad, dp(act, 10));
        button.setSoundEffectsEnabled(true);
        button.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                Ui.activate(v, new Ui.Action() {
                    public void run() {
                        panels.openSelect(label, spinner, button);
                    }
                });
            }
        });
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(act, 12);
        parent.addView(button, index + 1, p);
        SelectRow row = new SelectRow(button, label, spinner);
        panels.selectRows.add(row);
        row.refresh();
    }

    /** Compact locked-marker strip for features that work on
     *  the selected part but are not Trim itself (Mix,
     *  Effects, Silence, Split, Merge, Convert and similar),
     *  so markers are present wherever they are needed. */
    private static void addMarkerStrip(final MainActivity act,
            Ui.Screen screen, Filter filter,
            final Panels panels, final EditorState st,
            final JumboCore.Markers markers,
            final Transport transport) {
        LinearLayout box = container(screen);
        filter.register(box, "marker selected part playhead "
            + "start end locked");
        TextView line = boxLine(act, box, markers.words());
        panels.markerLines.add(line);
        dynButton(act, box, "Play selected part",
            new Ui.Action() {
                public void run() {
                    transport.playRange(markers.startMs,
                        markers.endMs, false);
                }
            });
        dynButton(act, box,
            "Set start marker at playhead and lock it",
            new Ui.Action() {
                public void run() {
                    markers.setPlayhead(transport.positionMs());
                    if (!markers.setStart(markers.playheadMs)) {
                        screen.err("Start marker was not "
                            + "moved. It cannot reach or pass "
                            + "the end marker.");
                    } else {
                        transport.selectionChanged(
                            markers.startMs, markers.endMs);
                        if (st instanceof AudioState
                                && ((AudioState) st)
                                    .markerControls != null) {
                            ((AudioState) st).markerControls
                                .refresh();
                        }
                        if (st instanceof VideoState
                                && ((VideoState) st)
                                    .markerControls != null) {
                            ((VideoState) st).markerControls
                                .refresh();
                        }
                        screen.announce("Start marker locked "
                            + "at " + JumboCore.timeWords(
                                markers.startMs) + ".");
                    }
                    panels.refreshMarkerLines();
                }
            });
        dynButton(act, box,
            "Set end marker at playhead and lock it",
            new Ui.Action() {
                public void run() {
                    markers.setPlayhead(transport.positionMs());
                    if (!markers.setEnd(markers.playheadMs)) {
                        screen.err("End marker was not moved. "
                            + "It cannot reach or go before "
                            + "the start marker.");
                    } else {
                        transport.selectionChanged(
                            markers.startMs, markers.endMs);
                        if (st instanceof AudioState
                                && ((AudioState) st)
                                    .markerControls != null) {
                            ((AudioState) st).markerControls
                                .refresh();
                        }
                        if (st instanceof VideoState
                                && ((VideoState) st)
                                    .markerControls != null) {
                            ((VideoState) st).markerControls
                                .refresh();
                        }
                        screen.announce("End marker locked "
                            + "at " + JumboCore.timeWords(
                                markers.endMs) + ".");
                    }
                    panels.refreshMarkerLines();
                }
            });
        dynButton(act, box, "Hear playhead and markers",
            new Ui.Action() {
                public void run() {
                    markers.setPlayhead(transport.positionMs());
                    panels.refreshMarkerLines();
                    screen.announce(markers.words());
                }
            });
    }

    private static final class ExportException extends Exception {
        ExportException(String message) { super(message); }
    }

    private interface Progress { void onProgress(int percent); }

    /** Background export work: returns the finished temp file. */
    private interface ExportWork {
        File run(Progress progress) throws Exception;
    }

    private static int dp(MainActivity act, int value) {
        return Math.round(value
            * act.getResources().getDisplayMetrics().density);
    }

    /** Button inside a dynamic container, same style as Ui.Screen.button. */
    private static Button dynButton(final MainActivity act,
            LinearLayout parent, String label, final Ui.Action action) {
        Button btn = new Button(act);
        btn.setText(label);
        btn.setAllCaps(false);
        btn.setTextSize(18);
        btn.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        btn.setMinHeight(dp(act, 56));
        int pad = dp(act, 16);
        btn.setPadding(pad, dp(act, 10), pad, dp(act, 10));
        btn.setSoundEffectsEnabled(true);
        btn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { Ui.activate(v, action); }
        });
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(act, 12);
        parent.addView(btn, p);
        return btn;
    }

    private static LinearLayout container(Ui.Screen screen) {
        LinearLayout box = new LinearLayout(screen.act);
        box.setOrientation(LinearLayout.VERTICAL);
        screen.add(box, 6);
        return box;
    }

    // ================= pure helpers (unit-testable) =================

    /** "5" or "5.5" seconds, never "5.0". */
    static String fmtSec(double sec) {
        if (sec == Math.floor(sec) && Math.abs(sec) < 100000000.0) {
            return String.valueOf((long) sec);
        }
        String s = String.format(Locale.ENGLISH, "%.1f", sec);
        if (s.endsWith(".0")) s = s.substring(0, s.length() - 2);
        return s;
    }

    /** File base name without extension, safe characters only. */
    static String sanitizeBase(String name, String fallback) {
        String base = name == null ? "" : name.trim();
        int dot = base.lastIndexOf('.');
        if (dot > 0) base = base.substring(0, dot);
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < base.length() && out.length() < 60; i++) {
            char c = base.charAt(i);
            if (Character.isLetterOrDigit(c) || c == '-' || c == '_'
                    || c == ' ') {
                out.append(c);
            } else {
                out.append('_');
            }
        }
        String cleaned = out.toString().trim();
        while (cleaned.startsWith("_") || cleaned.startsWith(".")) {
            cleaned = cleaned.substring(1).trim();
        }
        return cleaned.isEmpty() ? fallback : cleaned;
    }

    /**
     * Validate a trim selection. Returns the end to use (clamped to
     * the duration when the duration is known). Throws with a plain
     * message the screen can speak as-is.
     */
    static double validateSelection(double start, double end,
            double durationSec) throws IllegalArgumentException {
        if (start < 0) {
            throw new IllegalArgumentException(
                "Trim start cannot be less than 0 seconds.");
        }
        double useEnd = end;
        if (durationSec > 0 && useEnd > durationSec) useEnd = durationSec;
        if (useEnd <= start) {
            throw new IllegalArgumentException(
                "Set a trim end greater than the trim start.");
        }
        if (durationSec > 0 && start >= durationSec) {
            throw new IllegalArgumentException(
                "Trim start is after the end of the file. "
                + "The file is " + fmtSec(durationSec) + " seconds long.");
        }
        return useEnd;
    }

    /** Apply gain to one 16-bit sample, clamped, never wrapping. */
    static int applyGain(int sample, double gain) {
        long v = Math.round(sample * gain);
        if (v > 32767) v = 32767;
        if (v < -32768) v = -32768;
        return (int) v;
    }

    /** 44-byte PCM WAV header for the given format and data size. */
    static byte[] wavHeader(int sampleRate, int channels, long dataBytes) {
        ByteBuffer b = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
        b.put((byte) 'R'); b.put((byte) 'I'); b.put((byte) 'F'); b.put((byte) 'F');
        b.putInt((int) (36 + dataBytes));
        b.put((byte) 'W'); b.put((byte) 'A'); b.put((byte) 'V'); b.put((byte) 'E');
        b.put((byte) 'f'); b.put((byte) 'm'); b.put((byte) 't'); b.put((byte) ' ');
        b.putInt(16);                       // fmt chunk size
        b.putShort((short) 1);              // PCM
        b.putShort((short) channels);
        b.putInt(sampleRate);
        b.putInt(sampleRate * channels * 2); // byte rate
        b.putShort((short) (channels * 2));  // block align
        b.putShort((short) 16);              // bits per sample
        b.put((byte) 'd'); b.put((byte) 'a'); b.put((byte) 't'); b.put((byte) 'a');
        b.putInt((int) dataBytes);
        return b.array();
    }

    /** Output timestamp for a copied sample (rebase + join offset). */
    static long outPts(long sampleUs, long firstSampleUs, long baseUs) {
        return baseUs + Math.max(0, sampleUs - firstSampleUs);
    }

    static String fmtSize(long bytes) {
        if (bytes < 1024) return "size " + bytes + " bytes";
        if (bytes < 1024 * 1024) {
            return "size " + Math.round(bytes / 1024.0) + " KB";
        }
        double mb = bytes / (1024.0 * 1024.0);
        return "size " + (mb >= 100
            ? String.valueOf(Math.round(mb))
            : String.format(Locale.ENGLISH, "%.1f", mb)) + " MB";
    }

    static String durationWords(double sec) {
        long total = Math.max(0, Math.round(sec));
        if (total < 60) {
            return "duration " + fmtSec(sec)
                + (total == 1 ? " second" : " seconds");
        }
        long mins = total / 60;
        long rest = total % 60;
        return "duration " + mins + (mins == 1 ? " minute " : " minutes ")
            + rest + (rest == 1 ? " second" : " seconds")
            + ", total " + fmtSec(sec) + " seconds";
    }

    /** Friendly codec name for plain error messages. */
    static String codecWords(String mime) {
        if (mime == null) return "unknown format";
        if ("audio/mp4a-latm".equals(mime)) return "AAC audio";
        if ("audio/mpeg".equals(mime)) return "MP3 audio";
        if ("audio/vorbis".equals(mime)) return "Vorbis audio";
        if ("audio/opus".equals(mime)) return "Opus audio";
        if ("audio/flac".equals(mime)) return "FLAC audio";
        if ("audio/raw".equals(mime)) return "WAV audio";
        if ("audio/amr-nb".equals(mime) || "audio/amr-wb".equals(mime)) {
            return "AMR audio";
        }
        if ("video/avc".equals(mime)) return "H.264 video";
        if ("video/hevc".equals(mime)) return "H.265 video";
        if ("video/vp9".equals(mime)) return "VP9 video";
        if ("video/av01".equals(mime)) return "AV1 video";
        if ("video/mp4v-es".equals(mime)) return "MPEG-4 video";
        if ("video/3gpp".equals(mime)) return "3GP video";
        return mime;
    }

    /** Lower-case file extension without the dot, or "". */
    static String extensionOf(String name) {
        if (name == null) return "";
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) return "";
        return name.substring(dot + 1).toLowerCase(Locale.ENGLISH);
    }

    /**
     * Route by MIME type first, then extension: 1 = audio,
     * 2 = video, 0 = not known. The caller still probes the
     * actual tracks when this returns 0, and a video container
     * with no video track opens the audio interface.
     */
    static int kindByNameMime(String name, String mime) {
        if (mime != null) {
            String m = mime.toLowerCase(Locale.ENGLISH);
            if (m.startsWith("video/")) return 2;
            if (m.startsWith("audio/")) return 1;
        }
        String ext = extensionOf(name);
        if (ext.equals("mp3") || ext.equals("m4a") || ext.equals("aac")
                || ext.equals("wav") || ext.equals("wave")
                || ext.equals("ogg") || ext.equals("oga")
                || ext.equals("opus") || ext.equals("flac")
                || ext.equals("amr") || ext.equals("awb")
                || ext.equals("wma") || ext.equals("mid")
                || ext.equals("midi") || ext.equals("aif")
                || ext.equals("aiff")) {
            return 1;
        }
        if (ext.equals("mp4") || ext.equals("m4v")
                || ext.equals("mov") || ext.equals("mkv")
                || ext.equals("webm") || ext.equals("avi")
                || ext.equals("3gp") || ext.equals("3gpp")
                || ext.equals("mpg") || ext.equals("mpeg")
                || ext.equals("wmv") || ext.equals("flv")
                || ext.equals("ts") || ext.equals("m2ts")) {
            return 2;
        }
        return 0;
    }

    /** Peak level words: "peak minus 3 decibels" / silence. */
    static String dbWords(double peak01) {
        if (peak01 <= 0.00001) return "silent";
        double db = 20 * Math.log10(Math.min(1.0, peak01));
        long rounded = Math.round(db);
        if (rounded == 0) return "peak 0 decibels, full volume";
        return "peak minus " + Math.abs(rounded) + " decibels";
    }

    /** Linear-interpolation resample of interleaved PCM. */
    static short[] resamplePcm(short[] in, int channels,
            int inRate, int outRate) {
        if (channels <= 0 || inRate <= 0 || outRate <= 0) return in;
        int inFrames = in.length / channels;
        if (inFrames == 0 || inRate == outRate) return in.clone();
        int outFrames = Math.max(1,
            (int) Math.round(inFrames * (double) outRate / inRate));
        short[] out = new short[outFrames * channels];
        double step = (double) inRate / outRate;
        for (int f = 0; f < outFrames; f++) {
            double pos = f * step;
            int i0 = (int) pos;
            int i1 = Math.min(inFrames - 1, i0 + 1);
            double frac = pos - i0;
            for (int c = 0; c < channels; c++) {
                double a = in[i0 * channels + c];
                double b = in[i1 * channels + c];
                out[f * channels + c] =
                    (short) Math.round(a + (b - a) * frac);
            }
        }
        return out;
    }

    /** Mono mix of interleaved PCM (for analysis/search). */
    static float[] monoMix(short[] in, int channels) {
        int frames = channels <= 0 ? 0 : in.length / channels;
        float[] out = new float[frames];
        for (int f = 0; f < frames; f++) {
            long sum = 0;
            for (int c = 0; c < channels; c++) {
                sum += in[f * channels + c];
            }
            out[f] = sum / (float) channels;
        }
        return out;
    }

    /**
     * WSOLA time-stretch: change duration by 1/speed while
     * keeping the voice pitch. speed 2 = twice as fast, half
     * as long. Windowed overlap-add with a correlation search
     * on the mono mix, so joins land on matching waveform.
     */
    static short[] wsolaPcm(short[] in, int channels, int rate,
            double speed) {
        int inFrames = channels <= 0 ? 0 : in.length / channels;
        if (inFrames == 0 || speed <= 0 || Math.abs(speed - 1) < 0.001) {
            return in.clone();
        }
        int window = Math.max(256, Math.min(2048, rate / 22));
        if (inFrames <= window * 2) {
            // Too short to stretch cleanly; resample instead
            // (duration right, pitch shifts on a tiny clip).
            return resamplePcm(in, channels, rate,
                Math.max(4000, (int) Math.round(rate / speed)));
        }
        int synthHop = window / 4;
        double analysisHop = synthHop * speed;
        int outFrames = Math.max(1, (int) (inFrames / speed));
        float[] acc = new float[outFrames * channels];
        float[] weight = new float[outFrames];
        float[] mono = monoMix(in, channels);
        float[] hann = new float[window];
        for (int i = 0; i < window; i++) {
            hann[i] = 0.5f - 0.5f * (float) Math.cos(
                2 * Math.PI * i / (window - 1));
        }
        int tolerance = window / 2;
        double analysisPos = 0;
        int synthPos = 0;
        int prevAnalysis = -1;
        while (synthPos < outFrames) {
            int nominal = (int) Math.round(analysisPos);
            int chosen = nominal;
            if (prevAnalysis >= 0 && synthPos > 0) {
                // Natural continuation of the previous window;
                // search around the nominal position for the
                // offset whose waveform best matches it.
                int natural = prevAnalysis + synthHop;
                int compare = Math.min(window - synthHop, 256);
                int bestOffset = 0;
                double bestScore = -Double.MAX_VALUE;
                for (int off = -tolerance; off <= tolerance;
                        off += 4) {
                    int cand = nominal + off;
                    if (cand < 0 || cand + compare > inFrames
                            || natural + compare > inFrames) {
                        continue;
                    }
                    double score = 0;
                    for (int i = 0; i < compare; i += 2) {
                        score += mono[natural + i]
                            * mono[cand + i];
                    }
                    if (score > bestScore) {
                        bestScore = score;
                        bestOffset = off;
                    }
                }
                chosen = Math.max(0, nominal + bestOffset);
            }
            if (chosen >= inFrames) break;
            int copy = Math.min(window,
                Math.min(inFrames - chosen, outFrames - synthPos));
            for (int i = 0; i < copy; i++) {
                float w = hann[i];
                weight[synthPos + i] += w;
                for (int c = 0; c < channels; c++) {
                    acc[(synthPos + i) * channels + c] +=
                        w * in[(chosen + i) * channels + c];
                }
            }
            prevAnalysis = chosen;
            analysisPos += analysisHop;
            synthPos += synthHop;
        }
        short[] out = new short[outFrames * channels];
        for (int f = 0; f < outFrames; f++) {
            float w = weight[f];
            for (int c = 0; c < channels; c++) {
                float v = w > 0.001f
                    ? acc[f * channels + c] / w : 0;
                if (v > 32767) v = 32767;
                if (v < -32768) v = -32768;
                out[f * channels + c] = (short) Math.round(v);
            }
        }
        return out;
    }

    /** Pitch shift in semitones, duration kept. */
    static short[] pitchShiftPcm(short[] in, int channels,
            int rate, double semitones) {
        if (Math.abs(semitones) < 0.01) return in.clone();
        double factor = Math.pow(2.0, semitones / 12.0);
        short[] squeezed = resamplePcm(in, channels, rate,
            Math.max(4000, (int) Math.round(rate / factor)));
        return wsolaPcm(squeezed, channels, rate, 1.0 / factor);
    }

    /** Gain at one frame: base gain with linear fades. */
    static double fadeGain(long frame, long totalFrames,
            long fadeInFrames, long fadeOutFrames, double baseGain) {
        double gain = baseGain;
        if (fadeInFrames > 0 && frame < fadeInFrames) {
            gain *= (double) frame / fadeInFrames;
        }
        if (fadeOutFrames > 0 && totalFrames > 0
                && frame >= totalFrames - fadeOutFrames) {
            gain *= Math.max(0,
                (double) (totalFrames - frame) / fadeOutFrames);
        }
        return gain;
    }

    /**
     * Keep-ranges after removing silence: frames whose peak is
     * at or below threshold count as silent; silent runs of at
     * least minSilenceFrames are cut, keeping padFrames of
     * quiet at each kept edge so words are not clipped.
     * Returns [startFrame, endFrame) pairs.
     */
    static List<long[]> silenceKeepRanges(short[] in, int channels,
            int threshold, long minSilenceFrames, long padFrames) {
        List<long[]> keep = new ArrayList<long[]>();
        int frames = channels <= 0 ? 0 : in.length / channels;
        if (frames == 0) return keep;
        long runStart = -1;
        List<long[]> loud = new ArrayList<long[]>();
        for (int f = 0; f < frames; f++) {
            int peak = 0;
            for (int c = 0; c < channels; c++) {
                peak = Math.max(peak,
                    Math.abs((int) in[f * channels + c]));
            }
            boolean silent = peak <= threshold;
            if (!silent && runStart < 0) runStart = f;
            if (silent && runStart >= 0) {
                loud.add(new long[]{runStart, f});
                runStart = -1;
            }
        }
        if (runStart >= 0) loud.add(new long[]{runStart, frames});
        if (loud.isEmpty()) return keep;
        long start = Math.max(0, loud.get(0)[0] - padFrames);
        long end = loud.get(0)[1];
        for (int i = 1; i < loud.size(); i++) {
            long gap = loud.get(i)[0] - end;
            if (gap >= minSilenceFrames) {
                keep.add(new long[]{start,
                    Math.min(frames, end + padFrames)});
                start = Math.max(0, loud.get(i)[0] - padFrames);
            }
            end = loud.get(i)[1];
        }
        keep.add(new long[]{start,
            Math.min(frames, end + padFrames)});
        return keep;
    }

    // ---------- subtitles (SRT / VTT) ----------

    static final class Cue {
        long startMs;
        long endMs;
        String text = "";
    }

    /** Parse SRT (and basic WebVTT) subtitle text. */
    static List<Cue> parseSubtitles(String raw) {
        List<Cue> cues = new ArrayList<Cue>();
        if (raw == null) return cues;
        String text = raw.replace("\r\n", "\n").replace('\r', '\n');
        String[] blocks = text.split("\n\n+");
        for (String block : blocks) {
            String[] lines = block.trim().split("\n");
            int timeLine = -1;
            for (int i = 0; i < lines.length; i++) {
                if (lines[i].contains("-->")) { timeLine = i; break; }
            }
            if (timeLine < 0) continue;
            String[] parts = lines[timeLine].split("-->");
            if (parts.length < 2) continue;
            long start = parseCueTime(parts[0]);
            long end = parseCueTime(parts[1]);
            if (start < 0 || end <= start) continue;
            StringBuilder sb = new StringBuilder();
            for (int i = timeLine + 1; i < lines.length; i++) {
                String line = lines[i].trim()
                    .replaceAll("<[^>]+>", "");
                if (line.isEmpty()) continue;
                if (sb.length() > 0) sb.append('\n');
                sb.append(line);
            }
            if (sb.length() == 0) continue;
            Cue cue = new Cue();
            cue.startMs = start;
            cue.endMs = end;
            cue.text = sb.toString();
            cues.add(cue);
        }
        return cues;
    }

    private static long parseCueTime(String raw) {
        try {
            String s = raw.trim().split("\\s+")[0]
                .replace(',', '.');
            String[] hms = s.split(":");
            double sec;
            long mins = 0;
            long hours = 0;
            if (hms.length == 3) {
                hours = Long.parseLong(hms[0]);
                mins = Long.parseLong(hms[1]);
                sec = Double.parseDouble(hms[2]);
            } else if (hms.length == 2) {
                mins = Long.parseLong(hms[0]);
                sec = Double.parseDouble(hms[1]);
            } else {
                return -1;
            }
            return ((hours * 60 + mins) * 60) * 1000
                + Math.round(sec * 1000);
        } catch (Exception e) {
            return -1;
        }
    }

    static String cueTimeWords(long ms) {
        long totalSec = ms / 1000;
        return String.format(Locale.ENGLISH, "%02d:%02d:%02d,%03d",
            totalSec / 3600, (totalSec / 60) % 60, totalSec % 60,
            ms % 1000);
    }

    /** Cues back to a clean SRT file body. */
    static String cuesToSrt(List<Cue> cues) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < cues.size(); i++) {
            Cue cue = cues.get(i);
            sb.append(i + 1).append('\n');
            sb.append(cueTimeWords(cue.startMs)).append(" --> ")
                .append(cueTimeWords(cue.endMs)).append('\n');
            sb.append(cue.text).append("\n\n");
        }
        return sb.toString();
    }

    // ---------- WAV INFO tags / MP4 tags ----------

    /** LIST INFO chunk (INAM/IART/IPRD) for a WAV file. */
    static byte[] wavInfoChunk(String title, String artist,
            String album) {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        writeAscii(body, "INFO");
        writeInfoField(body, "INAM", title);
        writeInfoField(body, "IART", artist);
        writeInfoField(body, "IPRD", album);
        byte[] bodyBytes = body.toByteArray();
        if (bodyBytes.length <= 4) return new byte[0];
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeAscii(out, "LIST");
        writeIntLe(out, bodyBytes.length);
        out.write(bodyBytes, 0, bodyBytes.length);
        if ((bodyBytes.length & 1) == 1) out.write(0);
        return out.toByteArray();
    }

    private static void writeInfoField(ByteArrayOutputStream out,
            String id, String value) {
        if (value == null || value.trim().isEmpty()) return;
        byte[] bytes = (value.trim() + "\0")
            .getBytes(Charset.forName("UTF-8"));
        writeAscii(out, id);
        writeIntLe(out, bytes.length);
        out.write(bytes, 0, bytes.length);
        if ((bytes.length & 1) == 1) out.write(0);
    }

    private static void writeAscii(ByteArrayOutputStream out,
            String s) {
        for (int i = 0; i < s.length(); i++) out.write(s.charAt(i));
    }

    private static void writeIntLe(ByteArrayOutputStream out,
            int value) {
        out.write(value & 0xff);
        out.write((value >> 8) & 0xff);
        out.write((value >> 16) & 0xff);
        out.write((value >> 24) & 0xff);
    }

    private static void writeIntBe(ByteArrayOutputStream out,
            int value) {
        out.write((value >> 24) & 0xff);
        out.write((value >> 16) & 0xff);
        out.write((value >> 8) & 0xff);
        out.write(value & 0xff);
    }

    /**
     * Insert title/artist/album tags (udta/meta/ilst) into an
     * MP4/M4A byte array, adjusting stco/co64 chunk offsets
     * that point past the insertion. Returns null when the
     * structure is not understood, so the caller can publish
     * the untagged file and say so honestly. Only used on
     * files this app just muxed.
     */
    static byte[] mp4AddTags(byte[] mp4, String title,
            String artist, String album) {
        try {
            if (mp4 == null || mp4.length < 16) return null;
            byte[] udta = buildUdta(title, artist, album);
            if (udta == null) return mp4;
            int insertAt = -1;
            int pos = 0;
            while (pos + 8 <= mp4.length) {
                long size = readUint32Be(mp4, pos);
                String type = boxType(mp4, pos + 4);
                if (size < 8 || pos + size > mp4.length) return null;
                if ("mdat".equals(type)) { insertAt = pos; break; }
                if ("udta".equals(type)) return null; // has tags
                pos += (int) size;
            }
            if (insertAt < 0) return null;
            byte[] out = new byte[mp4.length + udta.length];
            System.arraycopy(mp4, 0, out, 0, insertAt);
            System.arraycopy(udta, 0, out, insertAt, udta.length);
            System.arraycopy(mp4, insertAt, out,
                insertAt + udta.length, mp4.length - insertAt);
            // Chunk offsets at/after the insertion point move.
            if (!adjustChunkOffsets(out, 0, out.length,
                    insertAt, udta.length)) {
                return null;
            }
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean adjustChunkOffsets(byte[] data,
            int start, int end, int insertAt, int shift) {
        int pos = start;
        while (pos + 8 <= end) {
            long size = readUint32Be(data, pos);
            String type = boxType(data, pos + 4);
            if (size < 8 || pos + size > end) return false;
            int body = pos + 8;
            int boxEnd = pos + (int) size;
            if ("stco".equals(type) || "co64".equals(type)) {
                if (body + 8 > boxEnd) return false;
                long count = readUint32Be(data, body + 4);
                int entrySize = "co64".equals(type) ? 8 : 4;
                if (body + 8 + count * entrySize > boxEnd) {
                    return false;
                }
                for (long i = 0; i < count; i++) {
                    int at = body + 8 + (int) (i * entrySize);
                    long offset = entrySize == 8
                        ? readUint64Be(data, at)
                        : readUint32Be(data, at);
                    if (offset >= insertAt) {
                        offset += shift;
                        if (entrySize == 8) {
                            writeUint64Be(data, at, offset);
                        } else {
                            writeUint32Be(data, at, offset);
                        }
                    }
                }
            } else if (isContainerBox(type)) {
                int childStart = body;
                if ("meta".equals(type)) childStart = body + 4;
                if (!adjustChunkOffsets(data, childStart, boxEnd,
                        insertAt, shift)) {
                    return false;
                }
            }
            pos = boxEnd;
        }
        return true;
    }

    private static boolean isContainerBox(String type) {
        return "moov".equals(type) || "trak".equals(type)
            || "mdia".equals(type) || "minf".equals(type)
            || "stbl".equals(type) || "udta".equals(type)
            || "meta".equals(type) || "edts".equals(type)
            || "dinf".equals(type);
    }

    private static byte[] buildUdta(String title, String artist,
            String album) {
        ByteArrayOutputStream ilst = new ByteArrayOutputStream();
        writeIlstField(ilst, "\u00a9nam", title);
        writeIlstField(ilst, "\u00a9ART", artist);
        writeIlstField(ilst, "\u00a9alb", album);
        if (ilst.size() == 0) return null;
        ByteArrayOutputStream meta = new ByteArrayOutputStream();
        writeIntBe(meta, 0); // version + flags
        // hdlr: version/flags, pre_defined, handler 'mdir',
        // reserved x3, name.
        ByteArrayOutputStream hdlr = new ByteArrayOutputStream();
        writeIntBe(hdlr, 0);
        writeIntBe(hdlr, 0);
        writeAscii(hdlr, "mdir");
        writeIntBe(hdlr, 0);
        writeIntBe(hdlr, 0);
        writeIntBe(hdlr, 0);
        hdlr.write(0);
        writeBox(meta, "hdlr", hdlr.toByteArray());
        writeBox(meta, "ilst", ilst.toByteArray());
        ByteArrayOutputStream udta = new ByteArrayOutputStream();
        writeBox(udta, "meta", meta.toByteArray());
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeBox(out, "udta", udta.toByteArray());
        return out.toByteArray();
    }

    private static void writeIlstField(ByteArrayOutputStream out,
            String id, String value) {
        if (value == null || value.trim().isEmpty()) return;
        byte[] text = value.trim()
            .getBytes(Charset.forName("UTF-8"));
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        writeIntBe(data, 1); // type: UTF-8
        writeIntBe(data, 0); // locale
        data.write(text, 0, text.length);
        ByteArrayOutputStream field = new ByteArrayOutputStream();
        writeBox(field, "data", data.toByteArray());
        writeBox(out, id, field.toByteArray());
    }

    private static void writeBox(ByteArrayOutputStream out,
            String type, byte[] body) {
        writeIntBe(out, body.length + 8);
        byte[] typeBytes = type.getBytes(Charset.forName("ISO-8859-1"));
        out.write(typeBytes, 0, Math.min(4, typeBytes.length));
        for (int i = typeBytes.length; i < 4; i++) out.write(0);
        out.write(body, 0, body.length);
    }

    private static long readUint32Be(byte[] data, int at) {
        return ((data[at] & 0xffL) << 24)
            | ((data[at + 1] & 0xffL) << 16)
            | ((data[at + 2] & 0xffL) << 8)
            | (data[at + 3] & 0xffL);
    }

    private static long readUint64Be(byte[] data, int at) {
        return (readUint32Be(data, at) << 32)
            | readUint32Be(data, at + 4);
    }

    private static void writeUint32Be(byte[] data, int at,
            long value) {
        data[at] = (byte) (value >> 24);
        data[at + 1] = (byte) (value >> 16);
        data[at + 2] = (byte) (value >> 8);
        data[at + 3] = (byte) value;
    }

    private static void writeUint64Be(byte[] data, int at,
            long value) {
        writeUint32Be(data, at, value >> 32);
        writeUint32Be(data, at + 4, value);
    }

    private static String boxType(byte[] data, int at) {
        return new String(data, at, 4,
            Charset.forName("ISO-8859-1"));
    }

    // ---------- GIF89a encoder (own, no library) ----------

    /**
     * Encode ARGB frames as an animated GIF with a per-frame
     * median-cut palette (up to 256 colours) and LZW
     * compression. Pure Java so it is unit-testable.
     */
    static void encodeGif(List<int[]> frames, int width,
            int height, int delayCs, OutputStream out)
            throws Exception {
        BufferedOutputStream gif = new BufferedOutputStream(out);
        gif.write(new byte[]{'G', 'I', 'F', '8', '9', 'a'});
        writeShortLe(gif, width);
        writeShortLe(gif, height);
        gif.write(0x70); // no global colour table, 8-bit colour
        gif.write(0);    // background colour index
        gif.write(0);    // aspect ratio
        // NETSCAPE2.0 looping extension, loop forever.
        gif.write(0x21);
        gif.write(0xff);
        gif.write(11);
        gif.write("NETSCAPE2.0".getBytes(Charset.forName("US-ASCII")));
        gif.write(3);
        gif.write(1);
        writeShortLe(gif, 0);
        gif.write(0);
        for (int[] frame : frames) {
            int[] palette = medianCutPalette(frame, 256);
            int paletteBits = 1;
            while ((1 << paletteBits) < palette.length) paletteBits++;
            int tableSize = 1 << paletteBits;
            // Graphic control extension: delay, no transparency.
            gif.write(0x21);
            gif.write(0xf9);
            gif.write(4);
            gif.write(0);
            writeShortLe(gif, Math.max(2, delayCs));
            gif.write(0);
            gif.write(0);
            // Image descriptor with local colour table.
            gif.write(0x2c);
            writeShortLe(gif, 0);
            writeShortLe(gif, 0);
            writeShortLe(gif, width);
            writeShortLe(gif, height);
            gif.write(0x80 | (paletteBits - 1));
            for (int i = 0; i < tableSize; i++) {
                int rgb = i < palette.length ? palette[i] : 0;
                gif.write((rgb >> 16) & 0xff);
                gif.write((rgb >> 8) & 0xff);
                gif.write(rgb & 0xff);
            }
            byte[] indices = new byte[frame.length];
            for (int i = 0; i < frame.length; i++) {
                indices[i] = (byte) nearestPaletteIndex(
                    palette, frame[i]);
            }
            gif.write(Math.max(2, paletteBits));
            writeGifLzw(gif, indices, Math.max(2, paletteBits));
            gif.write(0); // block terminator
        }
        gif.write(0x3b);
        gif.flush();
    }

    private static void writeShortLe(OutputStream out, int value)
            throws Exception {
        out.write(value & 0xff);
        out.write((value >> 8) & 0xff);
    }

    /** Median-cut palette of up to maxColours RGB values. */
    static int[] medianCutPalette(int[] argb, int maxColours) {
        // Sample at most ~65k pixels for speed on big frames.
        int step = Math.max(1, argb.length / 65536);
        List<int[]> boxes = new ArrayList<int[]>();
        int[] first = new int[(argb.length + step - 1) / step];
        int n = 0;
        for (int i = 0; i < argb.length; i += step) {
            first[n++] = argb[i] & 0xffffff;
        }
        boxes.add(Arrays.copyOf(first, n));
        while (boxes.size() < maxColours) {
            int splitBox = -1;
            int splitChannel = 0;
            int splitRange = -1;
            for (int b = 0; b < boxes.size(); b++) {
                int[] box = boxes.get(b);
                if (box.length < 2) continue;
                for (int c = 0; c < 3; c++) {
                    int shift = 16 - c * 8;
                    int min = 255;
                    int max = 0;
                    for (int rgb : box) {
                        int v = (rgb >> shift) & 0xff;
                        if (v < min) min = v;
                        if (v > max) max = v;
                    }
                    if (max - min > splitRange) {
                        splitRange = max - min;
                        splitBox = b;
                        splitChannel = c;
                    }
                }
            }
            if (splitBox < 0 || splitRange <= 0) break;
            int[] box = boxes.remove(splitBox);
            final int shift = 16 - splitChannel * 8;
            Integer[] sorted = new Integer[box.length];
            for (int i = 0; i < box.length; i++) {
                sorted[i] = Integer.valueOf(box[i]);
            }
            Arrays.sort(sorted, new java.util.Comparator<Integer>() {
                public int compare(Integer a, Integer b) {
                    return ((a.intValue() >> shift) & 0xff)
                        - ((b.intValue() >> shift) & 0xff);
                }
            });
            int mid = sorted.length / 2;
            int[] low = new int[mid];
            int[] high = new int[sorted.length - mid];
            for (int i = 0; i < sorted.length; i++) {
                if (i < mid) low[i] = sorted[i].intValue();
                else high[i - mid] = sorted[i].intValue();
            }
            boxes.add(low);
            boxes.add(high);
        }
        int[] palette = new int[boxes.size()];
        for (int b = 0; b < boxes.size(); b++) {
            long r = 0;
            long g = 0;
            long bl = 0;
            for (int rgb : boxes.get(b)) {
                r += (rgb >> 16) & 0xff;
                g += (rgb >> 8) & 0xff;
                bl += rgb & 0xff;
            }
            int count = Math.max(1, boxes.get(b).length);
            palette[b] = ((int) (r / count) << 16)
                | ((int) (g / count) << 8) | (int) (bl / count);
        }
        return palette;
    }

    private static int nearestPaletteIndex(int[] palette, int argb) {
        int r = (argb >> 16) & 0xff;
        int g = (argb >> 8) & 0xff;
        int b = argb & 0xff;
        int best = 0;
        int bestDist = Integer.MAX_VALUE;
        for (int i = 0; i < palette.length; i++) {
            int dr = r - ((palette[i] >> 16) & 0xff);
            int dg = g - ((palette[i] >> 8) & 0xff);
            int db = b - (palette[i] & 0xff);
            int dist = dr * dr + dg * dg + db * db;
            if (dist < bestDist) {
                bestDist = dist;
                best = i;
                if (dist == 0) break;
            }
        }
        return best;
    }

    /** GIF LZW compression into 255-byte sub-blocks. */
    private static void writeGifLzw(OutputStream out,
            byte[] indices, int minCodeSize) throws Exception {
        int clearCode = 1 << minCodeSize;
        int endCode = clearCode + 1;
        Map<Integer, Integer> table = new HashMap<Integer, Integer>();
        int nextCode;
        int codeSize;
        ByteArrayOutputStream block = new ByteArrayOutputStream();
        int[] bitBuffer = {0};
        int[] bitCount = {0};
        nextCode = endCode + 1;
        codeSize = minCodeSize + 1;
        writeGifCode(out, block, bitBuffer, bitCount,
            clearCode, codeSize);
        int prefix = indices.length > 0 ? indices[0] & 0xff : 0;
        for (int i = 1; i < indices.length; i++) {
            int k = indices[i] & 0xff;
            int key = (prefix << 8) | k;
            Integer existing = table.get(Integer.valueOf(key));
            if (existing != null) {
                prefix = existing.intValue();
                continue;
            }
            writeGifCode(out, block, bitBuffer, bitCount,
                prefix, codeSize);
            if (nextCode < 4096) {
                table.put(Integer.valueOf(key),
                    Integer.valueOf(nextCode));
                nextCode++;
                if (nextCode > (1 << codeSize) && codeSize < 12) {
                    codeSize++;
                }
            } else {
                writeGifCode(out, block, bitBuffer, bitCount,
                    clearCode, codeSize);
                table.clear();
                nextCode = endCode + 1;
                codeSize = minCodeSize + 1;
            }
            prefix = k;
        }
        if (indices.length > 0) {
            writeGifCode(out, block, bitBuffer, bitCount,
                prefix, codeSize);
        }
        writeGifCode(out, block, bitBuffer, bitCount,
            endCode, codeSize);
        if (bitCount[0] > 0) {
            block.write(bitBuffer[0] & 0xff);
        }
        if (block.size() > 0) {
            out.write(block.size());
            out.write(block.toByteArray());
        }
    }

    private static void writeGifCode(OutputStream out,
            ByteArrayOutputStream block, int[] bitBuffer,
            int[] bitCount, int code, int codeSize)
            throws Exception {
        bitBuffer[0] |= code << bitCount[0];
        bitCount[0] += codeSize;
        while (bitCount[0] >= 8) {
            block.write(bitBuffer[0] & 0xff);
            bitBuffer[0] >>= 8;
            bitCount[0] -= 8;
            if (block.size() == 255) {
                out.write(255);
                out.write(block.toByteArray());
                block.reset();
            }
        }
    }

    // ================= file helpers =================

    private static String displayName(MainActivity act, Uri uri) {
        Cursor c = null;
        try {
            c = act.getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME},
                null, null, null);
            if (c != null && c.moveToFirst()) {
                String name = c.getString(0);
                if (name != null && !name.isEmpty()) return name;
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        String last = uri.getLastPathSegment();
        return last == null || last.isEmpty() ? "media file" : last;
    }


    /** Jumbo file choosing (owner order 2026-12-26): BCW
     *  File Manager picker first, filtered to the wanted
     *  type, with Browse phone files for the system picker. */
    private static void pickJumbo(MainActivity act,
            String[] mimes, final MainActivity.UriCallback cb) {
        String title = "Pick a file";
        if (mimes.length == 1 && mimes[0].startsWith("audio")) {
            title = "Pick an audio file";
        } else if (mimes.length == 1
                && mimes[0].startsWith("video")) {
            title = "Pick a video file";
        } else if (mimes.length == 1
                && mimes[0].startsWith("image")) {
            title = "Pick a picture";
        } else if (mimes.length == 2) {
            title = "Pick an audio or video file";
        }
        FileManager.pick(act, title, mimes,
            new FileManager.PickCallback() {
                public void picked(Uri uri) { cb.run(uri); }
            });
    }

    private interface UriPick {
        void picked(Uri uri, String name);
    }

    private static void pickAudioFile(final MainActivity act,
            final UriPick pick) {
        pickJumbo(act, new String[]{"audio/*", "video/*"},
            new MainActivity.UriCallback() {
                public void run(Uri uri) {
                    if (uri != null) {
                        pick.picked(uri, displayName(act, uri));
                    }
                }
            });
    }

    private static void pickPictureFile(final MainActivity act,
            final UriPick pick) {
        pickJumbo(act, new String[]{"image/*"},
            new MainActivity.UriCallback() {
                public void run(Uri uri) {
                    if (uri != null) {
                        pick.picked(uri, displayName(act, uri));
                    }
                }
            });
    }

    private static File tempDir(MainActivity act) {
        File dir = new File(act.getCacheDir(), "media-edit");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    private static File tempFile(MainActivity act, String ext)
            throws Exception {
        return File.createTempFile("bcw-media-", ext, tempDir(act));
    }

    private static boolean granted(MainActivity act, String permission) {
        return act.checkSelfPermission(permission)
            == PackageManager.PERMISSION_GRANTED;
    }

    /**
     * Older Android needs storage permission for the public Downloads
     * folder. Ask once, then proceed either way: without the
     * permission the export still finishes into this app's own folder
     * and can be shared from there. Android 10+ needs no permission.
     */
    private static void ensureStorageThen(final MainActivity act,
            final Runnable proceed) {
        if (Build.VERSION.SDK_INT >= 29
                || granted(act, "android.permission.WRITE_EXTERNAL_STORAGE")) {
            proceed.run();
            return;
        }
        act.requestNativePermission(
            "android.permission.WRITE_EXTERNAL_STORAGE", proceed);
    }

    private static final class Published {
        String name;
        String location;   // spoken words: "Downloads" / app folder
        Uri shareUri;
        long size;
    }

    /** Move a finished temp file to Downloads (or the app folder). */
    private static Published publish(MainActivity act, File temp,
            String displayName, String mime) throws Exception {
        Published out = new Published();
        out.name = displayName;
        out.size = temp.length();
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, displayName);
            values.put(MediaStore.MediaColumns.MIME_TYPE, mime);
            values.put(MediaStore.MediaColumns.RELATIVE_PATH,
                Environment.DIRECTORY_DOWNLOADS);
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri uri = act.getContentResolver().insert(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri == null) {
                throw new ExportException(
                    "The file could not be saved to Downloads. "
                    + "Please try again.");
            }
            try {
                OutputStream os =
                    act.getContentResolver().openOutputStream(uri);
                if (os == null) throw new Exception("no output stream");
                copyFile(temp, os);
                os.close();
                ContentValues done = new ContentValues();
                done.put(MediaStore.MediaColumns.IS_PENDING, 0);
                act.getContentResolver().update(uri, done, null, null);
            } catch (Exception e) {
                try {
                    act.getContentResolver().delete(uri, null, null);
                } catch (Exception ignored) {}
                throw e;
            }
            out.shareUri = uri;
            out.location = "Downloads";
            // Android may rename on a clash ("name (1).wav"): speak
            // the real saved name, not the requested one.
            String actual = displayName(act, uri);
            if (actual != null && !actual.isEmpty()
                    && !"media file".equals(actual)) {
                out.name = actual;
            }
        } else {
            File dir;
            if (granted(act, "android.permission.WRITE_EXTERNAL_STORAGE")) {
                dir = Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_DOWNLOADS);
                out.location = "Downloads";
            } else {
                dir = act.getExternalFilesDir(
                    Environment.DIRECTORY_DOWNLOADS);
                if (dir == null) {
                    dir = new File(act.getFilesDir(), "downloads");
                }
                out.location = "this app's folder on this device. "
                    + "Tap Share last exported file to send it anywhere";
            }
            if (!dir.exists()) dir.mkdirs();
            File dest = uniqueFile(dir, displayName);
            OutputStream os = new FileOutputStream(dest);
            copyFile(temp, os);
            os.close();
            out.name = dest.getName();
            out.shareUri = Uri.fromFile(dest);
        }
        temp.delete();
        return out;
    }

    private static File uniqueFile(File dir, String name) {
        File f = new File(dir, name);
        if (!f.exists()) return f;
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        for (int i = 1; i < 1000; i++) {
            f = new File(dir, base + " (" + i + ")" + ext);
            if (!f.exists()) return f;
        }
        return new File(dir, base + "-" + System.currentTimeMillis() + ext);
    }

    private static void copyFile(File from, OutputStream out)
            throws Exception {
        InputStream in = new FileInputStream(from);
        try {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.flush();
        } finally {
            in.close();
        }
    }

    /** Start the visible background-processing job. The export
     *  thread below remains the worker; JumboJobs owns the
     *  foreground notification, Hide/Cancel/complete surface. */
    private static JumboJobs.Job beginJob(final MainActivity act,
            final EditorState st, String workingWords) {
        JumboJobs.Job job = JumboJobs.start(act, workingWords,
            new JumboJobs.CancelAction() {
                public void cancel() { st.cancelled = true; }
            });
        st.job = job;
        st.lastJobNotifyMs = 0;
        return job;
    }

    private static void jobProgress(MainActivity act,
            EditorState st, int percent) {
        JumboJobs.Job job = st.job;
        if (job == null) return;
        long now = System.currentTimeMillis();
        // Battery-friendly: at most one notification update a
        // second, plus the final 100 percent.
        if (percent < 100 && now - st.lastJobNotifyMs < 1000) {
            job.percent = Math.max(0, Math.min(100, percent));
            return;
        }
        st.lastJobNotifyMs = now;
        JumboJobs.progress(act, job, percent);
    }

    /**
     * Processing screen reached from the entry screen and
     * from the notification (parent routes EXTRA_JOB_ID to
     * jumboJobScreen). Hide leaves processing running and
     * returns to the rest of the app.
     */
    public static Ui.Screen jumboJobScreen(final MainActivity act,
            long jobId) {
        final JumboJobs.Job job = JumboJobs.byId(jobId);
        final Ui.Screen screen = new Ui.Screen(act,
            "BCW Jumbo Media Editor, Processing");
        NativeTools.backButton(screen);
        if (job == null) {
            screen.hint("No media processing has run yet. "
                + "Export audio or video and its progress will "
                + "appear here and in the notification shade.");
            NativeTools.backButton(screen);
            return screen;
        }
        final TextView status = screen.line(job.words());
        screen.placeStatus();
        final Ui.ProgressLine progress =
            screen.progressLine(job.title);
        progress.setPercent(job.percent);
        screen.button("Hear processing status now",
            new Ui.Action() {
                public void run() {
                    status.setText(job.words());
                    progress.setPercent(job.percent);
                    screen.announce(job.words());
                }
            });
        if (job.running) {
            screen.button("Hide processing and use the rest "
                + "of the app", new Ui.Action() {
                    public void run() {
                        screen.announce("Processing hidden. "
                            + "Progress is in the notification "
                            + "shade, and you can use the rest "
                            + "of the app.");
                        act.navBack();
                    }
                });
            screen.button("Cancel processing", new Ui.Action() {
                public void run() {
                    JumboJobs.cancel(job);
                    screen.info("Cancelling processing, "
                        + "please wait");
                }
            });
        }
        if (!job.running && job.resultUri != null) {
            screen.button("Share processed file, "
                + job.resultName, new Ui.Action() {
                    public void run() {
                        try {
                            Intent send = new Intent(
                                Intent.ACTION_SEND);
                            send.setType(job.resultMime.isEmpty()
                                ? "application/octet-stream"
                                : job.resultMime);
                            send.putExtra(Intent.EXTRA_STREAM,
                                job.resultUri);
                            send.addFlags(Intent
                                .FLAG_GRANT_READ_URI_PERMISSION);
                            act.startActivity(Intent.createChooser(
                                send, "Share " + job.resultName));
                        } catch (Exception e) {
                            screen.err("No app was found to "
                                + "share with. The file is saved "
                                + "as " + job.resultName + ".");
                        }
                    }
                });
            screen.button("Open processed file in BCW Jumbo "
                + "Media Editor", new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return mediaEditorWith(act,
                                    job.resultUri);
                            }
                        });
                    }
                });
        }
        if (!job.running) {
            screen.button("Dismiss processing result",
                new Ui.Action() {
                    public void run() {
                        JumboJobs.dismiss(act, job);
                        screen.ok("Processing result dismissed.");
                        act.navBack();
                    }
                });
        }
        // Refresh once a second only while this screen is
        // current; no polling when hidden.
        final Handler handler = new Handler(Looper.getMainLooper());
        final Runnable[] tick = new Runnable[1];
        tick[0] = new Runnable() {
            public void run() {
                if (!act.isCurrent(screen)) return;
                status.setText(job.words());
                progress.setPercent(job.percent);
                if (job.running) {
                    handler.postDelayed(tick[0], 1000);
                }
            }
        };
        screen.root.postDelayed(tick[0], 1000);
        NativeTools.backButton(screen);
        return screen;
    }

    public static Ui.Screen processingScreen(
            final MainActivity act) {
        JumboJobs.Job job = JumboJobs.latest();
        return jumboJobScreen(act, job == null ? -1 : job.id);
    }

    /**
     * Run an export on a background thread: storage permission first
     * (older Android), plain status while it runs (percent updates are
     * quiet, swipe to the status line to hear them), announced result
     * or plain error at the end. One export at a time per screen.
     */
    private static void startExport(final MainActivity act,
            final EditorState st, final String workingWords,
            final String displayName, final String mime,
            final ExportWork work) {
        if (st.exporting) {
            st.screen.err("An export is already running. Please wait, "
                + "or tap Cancel export first.");
            return;
        }
        ensureStorageThen(act, new Runnable() {
            public void run() {
                if (st.exporting) return;
                st.exporting = true;
                st.cancelled = false;
                st.exportNote = "";
                final JumboJobs.Job job =
                    beginJob(act, st, workingWords);
                st.screen.info(workingWords + ", please wait. "
                    + "You can hide this and use the rest of "
                    + "the app; progress stays in the "
                    + "notification shade.");
                new Thread(new Runnable() {
                    public void run() {
                        File temp = null;
                        String error = null;
                        Published published = null;
                        final int[] lastPercent = {-1};
                        try {
                            temp = work.run(new Progress() {
                                public void onProgress(final int percent) {
                                    if (percent < 0
                                            || percent == lastPercent[0]) {
                                        return;
                                    }
                                    lastPercent[0] = percent;
                                    jobProgress(act, st, percent);
                                    act.runOnUiThread(new Runnable() {
                                        public void run() {
                                            if (!act.isFinishing()
                                                    && st.exporting) {
                                                st.screen.statusQuiet(
                                                    workingWords + ", "
                                                    + percent
                                                    + " percent done");
                                            }
                                        }
                                    });
                                }
                            });
                            if (st.cancelled) {
                                throw new ExportException(
                                    "Export cancelled.");
                            }
                            published = publish(act, temp, displayName, mime);
                            temp = null;
                        } catch (ExportException e) {
                            error = e.getMessage();
                        } catch (Exception e) {
                            Log.e(TAG, "export failed", e);
                            error = "Export failed. This file may use a "
                                + "format this phone cannot edit. "
                                + "Please try another file.";
                        } finally {
                            if (temp != null) temp.delete();
                            st.exporting = false;
                        }
                        final Published done = published;
                        final String err = error;
                        act.runOnUiThread(new Runnable() {
                            public void run() {
                                if (done != null) {
                                    st.lastShareUri = done.shareUri;
                                    st.lastName = done.name;
                                    st.lastMime = mime;
                                    if (st.shareBtn != null) {
                                        st.shareBtn.setText(
                                            "Share last exported file, "
                                            + done.name);
                                    }
                                    String msg = "Export finished. Saved to "
                                        + done.location + " as "
                                        + done.name + ", "
                                        + fmtSize(done.size) + "."
                                        + (st.exportNote == null
                                            || st.exportNote.isEmpty()
                                            ? "" : " " + st.exportNote);
                                    JumboJobs.finish(act, job, msg,
                                        done.shareUri, done.name,
                                        mime);
                                    if (act.isCurrent(st.screen)) {
                                        st.screen.ok(msg);
                                    } else {
                                        act.announceCurrent(msg);
                                    }
                                } else if (err != null) {
                                    JumboJobs.fail(act, job, err);
                                    if (act.isCurrent(st.screen)) {
                                        st.screen.err(err);
                                    } else {
                                        act.announceCurrent(err);
                                    }
                                }
                            }
                        });
                    }
                }, "bcw-media-export").start();
            }
        });
    }

    /** Background work producing several finished files
     *  (split exports): temp files with display names/mimes. */
    private interface ExportWorkMulti {
        List<File> run(Progress progress) throws Exception;
    }

    private static void startExportMulti(final MainActivity act,
            final EditorState st, final String workingWords,
            final List<String> displayNames,
            final List<String> mimes, final ExportWorkMulti work) {
        if (st.exporting) {
            st.screen.err("An export is already running. Please wait, "
                + "or tap Cancel export first.");
            return;
        }
        ensureStorageThen(act, new Runnable() {
            public void run() {
                if (st.exporting) return;
                st.exporting = true;
                st.cancelled = false;
                st.exportNote = "";
                final JumboJobs.Job job =
                    beginJob(act, st, workingWords);
                st.screen.info(workingWords + ", please wait. "
                    + "You can hide this and use the rest of "
                    + "the app; progress stays in the "
                    + "notification shade.");
                new Thread(new Runnable() {
                    public void run() {
                        List<File> temps = null;
                        String error = null;
                        final List<Published> published =
                            new ArrayList<Published>();
                        final int[] lastPercent = {-1};
                        try {
                            temps = work.run(new Progress() {
                                public void onProgress(
                                        final int percent) {
                                    if (percent < 0
                                            || percent
                                                == lastPercent[0]) {
                                        return;
                                    }
                                    lastPercent[0] = percent;
                                    jobProgress(act, st, percent);
                                    act.runOnUiThread(new Runnable() {
                                        public void run() {
                                            if (!act.isFinishing()
                                                    && st.exporting) {
                                                st.screen.statusQuiet(
                                                    workingWords + ", "
                                                    + percent
                                                    + " percent done");
                                            }
                                        }
                                    });
                                }
                            });
                            if (st.cancelled) {
                                throw new ExportException(
                                    "Export cancelled.");
                            }
                            for (int i = 0; i < temps.size(); i++) {
                                published.add(publish(act,
                                    temps.get(i),
                                    displayNames.get(i),
                                    mimes.get(i)));
                            }
                            temps = null;
                        } catch (ExportException e) {
                            error = e.getMessage();
                        } catch (Exception e) {
                            Log.e(TAG, "export failed", e);
                            error = "Export failed. This file may use a "
                                + "format this phone cannot edit. "
                                + "Please try another file.";
                        } finally {
                            if (temps != null) {
                                for (File t : temps) {
                                    if (t != null) t.delete();
                                }
                            }
                            st.exporting = false;
                        }
                        final String err = error;
                        act.runOnUiThread(new Runnable() {
                            public void run() {
                                if (err == null
                                        && !published.isEmpty()) {
                                    Published last = published.get(
                                        published.size() - 1);
                                    st.lastShareUri = last.shareUri;
                                    st.lastName = last.name;
                                    st.lastMime = mimes.get(
                                        mimes.size() - 1);
                                    if (st.shareBtn != null) {
                                        st.shareBtn.setText(
                                            "Share last exported file, "
                                            + last.name);
                                    }
                                    StringBuilder msg =
                                        new StringBuilder(
                                            "Export finished. Total "
                                            + published.size()
                                            + " files saved to "
                                            + last.location + ": ");
                                    for (int i = 0;
                                            i < published.size();
                                            i++) {
                                        if (i > 0) msg.append("; ");
                                        msg.append(published.get(i)
                                            .name);
                                    }
                                    msg.append(".");
                                    if (st.exportNote != null
                                            && !st.exportNote
                                                .isEmpty()) {
                                        msg.append(" ")
                                            .append(st.exportNote);
                                    }
                                    JumboJobs.finish(act, job,
                                        msg.toString(),
                                        last.shareUri, last.name,
                                        mimes.get(
                                            mimes.size() - 1));
                                    if (act.isCurrent(st.screen)) {
                                        st.screen.ok(msg.toString());
                                    } else {
                                        act.announceCurrent(
                                            msg.toString());
                                    }
                                } else if (err != null) {
                                    JumboJobs.fail(act, job, err);
                                    if (act.isCurrent(st.screen)) {
                                        st.screen.err(err);
                                    } else {
                                        act.announceCurrent(err);
                                    }
                                }
                            }
                        });
                    }
                }, "bcw-media-export").start();
            }
        });
    }

    private static void cancelExport(EditorState st) {
        if (!st.exporting) {
            st.screen.info("No export is running.");
            return;
        }
        st.cancelled = true;
        if (st.job != null) JumboJobs.cancel(st.job);
        st.screen.info("Cancelling export, please wait");
    }

    private static void shareLast(MainActivity act, EditorState st) {
        if (st.lastShareUri == null) {
            st.screen.err("Nothing exported yet. Export a file first, "
                + "then share it from here.");
            return;
        }
        try {
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType(st.lastMime.isEmpty()
                ? "application/octet-stream" : st.lastMime);
            send.putExtra(Intent.EXTRA_STREAM, st.lastShareUri);
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            act.startActivity(Intent.createChooser(send,
                "Share " + st.lastName));
        } catch (Exception e) {
            st.screen.err("No app was found to share with. The file is "
                + "saved as " + st.lastName + ".");
        }
    }

    private static double fieldNum(EditText field, String label)
            throws IllegalArgumentException {
        try {
            return NativeTools.parseNum(field);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(label
                + ": enter a number, for example 5 or 5.5.");
        }
    }

    // ================= extractor / muxer core =================

    private static final class ExtractorHandle {
        MediaExtractor extractor;
        ParcelFileDescriptor pfd;
        void close() {
            if (extractor != null) {
                try { extractor.release(); } catch (Exception ignored) {}
                extractor = null;
            }
            if (pfd != null) {
                try { pfd.close(); } catch (Exception ignored) {}
                pfd = null;
            }
        }
    }

    private static ExtractorHandle openExtractor(MainActivity act, Uri uri)
            throws Exception {
        ExtractorHandle h = new ExtractorHandle();
        h.extractor = new MediaExtractor();
        try {
            h.pfd = act.getContentResolver().openFileDescriptor(uri, "r");
            if (h.pfd != null) {
                h.extractor.setDataSource(h.pfd.getFileDescriptor());
                return h;
            }
        } catch (Exception e) {
            // Some providers give a descriptor the extractor cannot
            // seek in; fall through to the Uri form below.
            if (h.pfd != null) {
                try { h.pfd.close(); } catch (Exception ignored) {}
                h.pfd = null;
            }
            try { h.extractor.release(); } catch (Exception ignored) {}
            h.extractor = new MediaExtractor();
        }
        h.extractor.setDataSource(act, uri, null);
        return h;
    }

    private static int findTrack(MediaExtractor ex, String mimePrefix) {
        for (int i = 0; i < ex.getTrackCount(); i++) {
            String mime = ex.getTrackFormat(i)
                .getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith(mimePrefix)) return i;
        }
        return -1;
    }

    private static long formatDurationUs(MediaFormat format) {
        try {
            if (format.containsKey(MediaFormat.KEY_DURATION)) {
                return format.getLong(MediaFormat.KEY_DURATION);
            }
        } catch (Exception ignored) {}
        return 0;
    }

    private static final class SegmentResult {
        long firstSampleUs = -1;
        long lastSampleUs = -1;
        int samples;
    }

    /**
     * Fast-copy one segment [startUs, endUs) from the extractor's
     * selected tracks into the muxer, rebasing timestamps to baseUs.
     * Seeks to the sync sample at or before startUs, so a video
     * segment may begin at the nearest keyframe before the trim
     * start (stated on the screen). If the seek plainly did not move
     * (first sample far before the start), samples are skipped until
     * the first sync sample at or after the start instead.
     */
    private static SegmentResult copySegment(MediaExtractor ex,
            MediaMuxer muxer, Map<Integer, Integer> trackMap,
            long startUs, long endUs, long baseUs,
            EditorState st, Progress progress) throws Exception {
        SegmentResult result = new SegmentResult();
        ex.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
        long firstTime = ex.getSampleTime();
        boolean waitingForSync = firstTime >= 0
            && firstTime < startUs - 15000000L;
        int bufferSize = 1024 * 1024;
        for (Integer track : trackMap.keySet()) {
            MediaFormat f = ex.getTrackFormat(track.intValue());
            if (f.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                bufferSize = Math.max(bufferSize,
                    f.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE));
            }
        }
        bufferSize = Math.min(bufferSize, 32 * 1024 * 1024);
        ByteBuffer buffer = ByteBuffer.allocateDirect(bufferSize);
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        long span = Math.max(1, endUs - startUs);
        int lastPercent = -1;
        while (true) {
            if (st.cancelled) throw new ExportException("Export cancelled.");
            int track = ex.getSampleTrackIndex();
            if (track < 0) break;                 // end of file
            long timeUs = ex.getSampleTime();
            if (timeUs < 0) break;
            // Samples are roughly in time order; keep reading a
            // little past the end so a late audio sample inside the
            // selection is not cut by an early video sample.
            if (timeUs > endUs + 2000000L) break;
            Integer muxTrack = trackMap.get(Integer.valueOf(track));
            if (muxTrack == null || timeUs >= endUs) {
                ex.advance();
                continue;
            }
            int flags = ex.getSampleFlags();
            if ((flags & MediaExtractor.SAMPLE_FLAG_ENCRYPTED) != 0) {
                throw new ExportException(
                    "This file is protected and cannot be exported.");
            }
            if (waitingForSync) {
                boolean sync = (flags
                    & MediaExtractor.SAMPLE_FLAG_SYNC) != 0;
                if (!sync || timeUs < startUs - 500000L) {
                    ex.advance();
                    continue;
                }
                waitingForSync = false;
            }
            int size;
            while (true) {
                try {
                    buffer.clear();
                    size = ex.readSampleData(buffer, 0);
                    break;
                } catch (RuntimeException e) {
                    if (buffer.capacity() >= 64 * 1024 * 1024) throw e;
                    buffer = ByteBuffer.allocateDirect(
                        buffer.capacity() * 2);
                }
            }
            if (size < 0) break;
            if (result.firstSampleUs < 0) result.firstSampleUs = timeUs;
            result.lastSampleUs = Math.max(result.lastSampleUs, timeUs);
            info.offset = 0;
            info.size = size;
            info.presentationTimeUs =
                outPts(timeUs, result.firstSampleUs, baseUs);
            info.flags = (flags & MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
            muxer.writeSampleData(muxTrack.intValue(), buffer, info);
            result.samples++;
            ex.advance();
            if (progress != null) {
                int percent = (int) Math.max(0, Math.min(100,
                    (timeUs - startUs) * 100 / span));
                if (percent != lastPercent) {
                    lastPercent = percent;
                    progress.onProgress(percent);
                }
            }
        }
        return result;
    }

    /** Muxer formats Android can write into an MP4 without re-encoding. */
    private static boolean muxableInMp4(String mime) {
        return "video/avc".equals(mime)
            || "video/hevc".equals(mime)
            || "video/mp4v-es".equals(mime)
            || "audio/mp4a-latm".equals(mime)
            || "audio/amr-nb".equals(mime)
            || "audio/amr-wb".equals(mime);
    }

    // ================= Media Editor entry + routing =================

    private static final class Probe {
        boolean hasAudio;
        boolean hasVideo;
        String name = "";
        String mime = "";
        double durationSec;
    }

    /** Probe MIME type, extension and the actual tracks. */
    private static Probe probeFile(MainActivity act, Uri uri) {
        Probe probe = new Probe();
        probe.name = displayName(act, uri);
        try {
            String type = act.getContentResolver().getType(uri);
            probe.mime = type == null ? "" : type;
        } catch (Exception ignored) {}
        ExtractorHandle h = null;
        try {
            h = openExtractor(act, uri);
            int audioTrack = findTrack(h.extractor, "audio/");
            int videoTrack = findTrack(h.extractor, "video/");
            probe.hasAudio = audioTrack >= 0;
            probe.hasVideo = videoTrack >= 0;
            int track = videoTrack >= 0 ? videoTrack : audioTrack;
            if (track >= 0) {
                probe.durationSec = formatDurationUs(
                    h.extractor.getTrackFormat(track)) / 1000000.0;
            }
        } catch (Exception ignored) {
        } finally {
            if (h != null) h.close();
        }
        if (!probe.hasAudio && !probe.hasVideo) {
            int kind = kindByNameMime(probe.name, probe.mime);
            probe.hasAudio = kind == 1;
            probe.hasVideo = kind == 2;
        }
        return probe;
    }

    /**
     * One Media Editor entry: pick a file and the matching
     * interface opens, audio for audio, video for video.
     */
    public static Ui.Screen mediaEditor(final MainActivity act) {
        return mediaEntry(act, null);
    }

    /** Open Media Editor with a file (Share / Open with): the
     *  file is probed and the matching interface replaces
     *  this screen, so Back goes where the member came from. */
    public static Ui.Screen mediaEditorWith(
            final MainActivity act, final Uri initial) {
        return mediaEntry(act, initial);
    }

    private static Ui.Screen mediaEntry(final MainActivity act,
            final Uri initial) {
        final Ui.Screen screen = new Ui.Screen(act, "BCW Jumbo Media Editor");
        NativeTools.backButton(screen);
        screen.hint("Record audio, record video, take a "
            + "camera or selfie photo, or edit a file, all in "
            + "one place. Recording is first below. To edit, "
            + "pick an audio file, a video file or a picture "
            + "separately below. After picking, your file "
            + "stays at the top and feature tiles appear "
            + "below it; open one feature at a time. A "
            + "video's sound, background music and effects "
            + "are inside the video editor, in its Mix "
            + "feature. Editing works on this phone. "
            + JumboCore.AUDIO_OUTPUT_WORDS
            + " " + JumboCore.VIDEO_OUTPUT_WORDS);
        final TextView status = screen.line(initial == null
            ? "No file chosen yet."
            : "Opening your file, please wait");
        screen.placeStatus();
        screen.subheading("Record");
        addJumboHookButton(act, screen, "Record audio",
            "JumboCapture", "audio-record");
        addJumboHookButton(act, screen, "Record video",
            "JumboCapture", "video-record");
        addJumboHookButton(act, screen, "Camera and selfie photo",
            "JumboCapture", "camera-photo");
        screen.subheading("Edit a file");
        screen.button("Pick an audio file", new Ui.Action() {
            public void run() {
                pickJumbo(act, new String[]{"audio/*"},
                    new MainActivity.UriCallback() {
                        public void run(final Uri uri) {
                            if (uri == null) return;
                            act.navShow(new Ui.Factory() {
                                public Ui.Screen create() {
                                    return audioEditor(act, uri);
                                }
                            });
                        }
                    });
            }
        });
        screen.button("Pick a video file", new Ui.Action() {
            public void run() {
                pickJumbo(act, new String[]{"video/*"},
                    new MainActivity.UriCallback() {
                        public void run(final Uri uri) {
                            if (uri == null) return;
                            act.navShow(new Ui.Factory() {
                                public Ui.Screen create() {
                                    return videoEditor(act, uri);
                                }
                            });
                        }
                    });
            }
        });
        screen.button("Pick a picture", new Ui.Action() {
            public void run() {
                pickJumbo(act, new String[]{"image/*"},
                    new MainActivity.UriCallback() {
                        public void run(final Uri uri) {
                            if (uri == null) return;
                            act.navShow(new Ui.Factory() {
                                public Ui.Screen create() {
                                    return PictureEditor
                                        .pictureEditorWith(act, uri);
                                }
                            });
                        }
                    });
            }
        });
        if (JumboJobs.latest() != null) {
            final JumboJobs.Job job = JumboJobs.latest();
            screen.button(job.running
                    ? "Processing, " + job.percent
                        + " percent done. Open processing screen"
                    : "Open last processing result",
                new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return jumboJobScreen(act, job.id);
                            }
                        });
                    }
                });
        }
        screen.subheading("Online library");
        addJumboHookButton(act, screen,
            "Online music and sound effects library",
            "JumboLibrary", "online-library");
        NativeTools.backButton(screen);
        if (initial != null) {
            screen.root.post(new Runnable() {
                public void run() {
                    openRouted(act, screen, initial, true);
                }
            });
        }
        return screen;
    }

    /** Probe on a background thread, then open the matching
     *  interface (replace this screen, or push above it). */
    private static void openRouted(final MainActivity act,
            final Ui.Screen from, final Uri uri,
            final boolean replace) {
        from.info("Opening your file, please wait");
        new Thread(new Runnable() {
            public void run() {
                final Probe probe = probeFile(act, uri);
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (act.isFinishing()
                                || !act.isCurrent(from)) {
                            return;
                        }
                        if (probe.hasVideo) {
                            Ui.Screen next = videoEditor(act, uri);
                            if (replace) act.replaceCurrent(next);
                            else act.navShowScreen(next);
                        } else if (probe.hasAudio) {
                            Ui.Screen next = audioEditor(act, uri);
                            if (replace) act.replaceCurrent(next);
                            else act.navShowScreen(next);
                        } else {
                            from.err("No audio or video was found "
                                + "in " + probe.name
                                + ". Pick an audio file like MP3, "
                                + "M4A or WAV, or a video file "
                                + "like MP4.");
                        }
                    }
                });
            }
        }, "bcw-media-probe").start();
    }

    // ================= project save / open =================

    private static EditText regField(EditorState st, EditText field) {
        st.undoFields.add(field);
        return field;
    }

    private static CheckBox regCheck(EditorState st, CheckBox box) {
        st.projectChecks.add(box);
        return box;
    }

    private static Spinner regSpin(EditorState st, String label,
            Spinner spinner) {
        st.projectSpins.add(spinner);
        st.projectSpinLabels.add(label);
        return spinner;
    }

    private static JSONObject settingsJson(EditorState st)
            throws Exception {
        JSONObject root = new JSONObject();
        JSONObject fields = new JSONObject();
        for (EditText field : st.undoFields) {
            CharSequence label = field.getContentDescription();
            if (label == null) continue;
            fields.put(label.toString(),
                field.getText() == null
                    ? "" : field.getText().toString());
        }
        root.put("fields", fields);
        JSONObject checks = new JSONObject();
        for (CheckBox box : st.projectChecks) {
            checks.put(box.getText().toString(), box.isChecked());
        }
        root.put("checks", checks);
        JSONObject spins = new JSONObject();
        for (int i = 0; i < st.projectSpins.size(); i++) {
            spins.put(st.projectSpinLabels.get(i),
                st.projectSpins.get(i).getSelectedItemPosition());
        }
        root.put("spins", spins);
        return root;
    }

    private static void applySettingsJson(EditorState st,
            JSONObject root) {
        JSONObject fields = root.optJSONObject("fields");
        if (fields != null) {
            for (EditText field : st.undoFields) {
                CharSequence label = field.getContentDescription();
                if (label != null
                        && fields.has(label.toString())) {
                    field.setText(fields.optString(
                        label.toString(), ""));
                }
            }
        }
        JSONObject checks = root.optJSONObject("checks");
        if (checks != null) {
            for (CheckBox box : st.projectChecks) {
                String label = box.getText().toString();
                if (checks.has(label)) {
                    box.setChecked(checks.optBoolean(label));
                }
            }
        }
        JSONObject spins = root.optJSONObject("spins");
        if (spins != null) {
            for (int i = 0; i < st.projectSpins.size(); i++) {
                String label = st.projectSpinLabels.get(i);
                if (spins.has(label)) {
                    int pos = spins.optInt(label, 0);
                    Spinner spinner = st.projectSpins.get(i);
                    if (spinner.getAdapter() != null
                            && pos >= 0
                            && pos < spinner.getAdapter()
                                .getCount()) {
                        spinner.setSelection(pos);
                    }
                }
            }
        }
    }

    // ================= Jumbo shared controls =================

    private static void addToBox(MainActivity act,
            LinearLayout box, View view, int topDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(act, topDp);
        box.addView(view, p);
    }

    private static TextView boxLine(MainActivity act,
            LinearLayout box, String text) {
        TextView line = Ui.lineText(act, text);
        addToBox(act, box, line, 8);
        return line;
    }

    private static TextView boxHint(MainActivity act,
            LinearLayout box, String text) {
        TextView line = Ui.lineText(act, text);
        line.setTextSize(15);
        addToBox(act, box, line, 4);
        return line;
    }

    private static EditText boxField(MainActivity act,
            LinearLayout box, EditorState st, String label,
            int inputType, String hint, String initial) {
        TextView labelView = Ui.lineText(act, label);
        labelView.setTypeface(Typeface.DEFAULT_BOLD);
        labelView.setTextSize(16);
        addToBox(act, box, labelView, 14);
        if (hint != null && !hint.isEmpty()) boxHint(act, box, hint);
        EditText field = new EditText(act);
        field.setInputType(inputType);
        field.setTextSize(18);
        field.setMinHeight(dp(act, 56));
        field.setContentDescription(label);
        field.setSoundEffectsEnabled(true);
        field.setSingleLine(true);
        if (initial != null) field.setText(initial);
        addToBox(act, box, field, 4);
        if (st != null) regField(st, field);
        return field;
    }

    private static CheckBox boxCheck(MainActivity act,
            LinearLayout box, EditorState st, String label,
            boolean checked) {
        CheckBox check = new CheckBox(act);
        check.setText(label);
        check.setTextSize(17);
        check.setChecked(checked);
        check.setSoundEffectsEnabled(true);
        check.setMinHeight(dp(act, 52));
        addToBox(act, box, check, 6);
        if (st != null) regCheck(st, check);
        return check;
    }

    private static Spinner boxSpinner(MainActivity act,
            LinearLayout box, EditorState st, String label,
            String[] options) {
        TextView labelView = Ui.lineText(act, label);
        labelView.setTypeface(Typeface.DEFAULT_BOLD);
        labelView.setTextSize(16);
        addToBox(act, box, labelView, 14);
        final Spinner spinner = new Spinner(act);
        ArrayAdapter<String> adapter = new ArrayAdapter<String>(act,
            android.R.layout.simple_spinner_item, options);
        adapter.setDropDownViewResource(
            android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        spinner.setPrompt(label);
        spinner.setMinimumHeight(dp(act, 56));
        spinner.setSoundEffectsEnabled(true);
        final String spinLabel = label;
        spinner.setContentDescription(label
            + (options.length > 0 ? ", " + options[0] : ""));
        spinner.setOnItemSelectedListener(
            new AdapterView.OnItemSelectedListener() {
                public void onItemSelected(AdapterView<?> parent,
                        View view, int position, long id) {
                    Object item = parent.getItemAtPosition(position);
                    spinner.setContentDescription(spinLabel + ", "
                        + (item == null ? "" : item.toString()));
                }
                public void onNothingSelected(AdapterView<?> parent) {
                    spinner.setContentDescription(spinLabel);
                }
            });
        addToBox(act, box, spinner, 4);
        if (st != null) regSpin(st, label, spinner);
        makeSelectRow(act, box, label, spinner);
        return spinner;
    }

    private static double num(EditText field, String label) {
        return fieldNum(field, label);
    }

    private static int intNum(EditText field, String label) {
        return (int) Math.round(fieldNum(field, label));
    }

    private static String trimNumText(double value) {
        if (value == Math.floor(value)) {
            return String.valueOf((long) value);
        }
        return String.format(Locale.ENGLISH, "%.3f", value)
            .replaceAll("0+$", "").replaceAll("\\.$", "");
    }

    /**
     * Typed H/M/S/ms boxes that adapt to duration: seconds and
     * milliseconds always, minutes from one minute, hours from
     * one hour. Hidden units are GONE so TalkBack never swipes
     * to a box the file does not need.
     */
    private static final class TimeFields {
        final LinearLayout box;
        final EditText hours;
        final EditText minutes;
        final EditText seconds;
        final EditText millis;
        final List<View> hourViews = new ArrayList<View>();
        final List<View> minuteViews = new ArrayList<View>();
        final String label;
        boolean showAllUnits;
        boolean secondsMillisOnly;

        TimeFields(MainActivity act, LinearLayout parent,
                EditorState st, String label, long initialMs) {
            this.label = label;
            box = new LinearLayout(act);
            box.setOrientation(LinearLayout.VERTICAL);
            addToBox(act, parent, box, 4);
            TextView heading = Ui.lineText(act, label);
            heading.setTypeface(Typeface.DEFAULT_BOLD);
            heading.setTextSize(16);
            addToBox(act, box, heading, 12);
            hours = unit(act, st, label + ", hours", hourViews);
            minutes = unit(act, st, label + ", minutes",
                minuteViews);
            seconds = unit(act, st, label + ", seconds", null);
            millis = unit(act, st, label + ", milliseconds", null);
            setMs(initialMs);
            setDuration(0);
            if (st != null) st.allTimeFields.add(this);
        }

        /** Duration-type times (fades, gaps) always show
         *  hours, minutes, seconds and milliseconds boxes,
         *  even when the file itself is short. */
        void setShowAllUnits() {
            showAllUnits = true;
            for (View view : hourViews) {
                view.setVisibility(View.VISIBLE);
            }
            for (View view : minuteViews) {
                view.setVisibility(View.VISIBLE);
            }
        }

        private EditText unit(MainActivity act, EditorState st,
                String unitLabel, List<View> views) {
            int from = box.getChildCount();
            EditText field = boxField(act, box, st, unitLabel,
                Ui.INPUT_NUMBER, null, "0");
            if (views != null) {
                for (int i = from; i < box.getChildCount(); i++) {
                    views.add(box.getChildAt(i));
                }
            }
            return field;
        }

        /** Sub-second parameters (echo delay, attack and
         *  similar): separate seconds and milliseconds
         *  boxes only, whatever the file length. */
        void setSecondsMillisOnly() {
            secondsMillisOnly = true;
            for (View view : hourViews) {
                view.setVisibility(View.GONE);
            }
            for (View view : minuteViews) {
                view.setVisibility(View.GONE);
            }
            hours.setText("0");
            minutes.setText("0");
        }

        void setDuration(long durationMs) {
            if (showAllUnits || secondsMillisOnly) return;
            JumboCore.TimeShape shape =
                JumboCore.timeShape(durationMs);
            for (View view : hourViews) {
                view.setVisibility(shape.hours
                    ? View.VISIBLE : View.GONE);
            }
            for (View view : minuteViews) {
                view.setVisibility(shape.minutes
                    ? View.VISIBLE : View.GONE);
            }
            if (!shape.hours) hours.setText("0");
            if (!shape.minutes) minutes.setText("0");
        }

        void setMs(long ms) {
            long[] parts = JumboCore.splitMs(ms);
            hours.setText(String.valueOf(parts[0]));
            minutes.setText(String.valueOf(parts[1]));
            seconds.setText(String.valueOf(parts[2]));
            millis.setText(String.valueOf(parts[3]));
        }

        long getMs() {
            try {
                return JumboCore.composeMs(
                    intNum(hours, label + ", hours"),
                    intNum(minutes, label + ", minutes"),
                    intNum(seconds, label + ", seconds"),
                    intNum(millis, label + ", milliseconds"));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException(
                    label + ": " + e.getMessage());
            }
        }
    }


    /** Refresh H/M/S/ms box shapes after a file loads. */
    private static void refreshTimeFieldShapes(EditorState st,
            long durationMs) {
        for (TimeFields fields : st.allTimeFields) {
            fields.setDuration(durationMs);
        }
    }

    private static int quietInt(EditText field) {
        try {
            String raw = field.getText() == null ? ""
                : field.getText().toString().trim();
            if (raw.isEmpty()) return 0;
            return Integer.parseInt(raw);
        } catch (Exception e) {
            return 0;
        }
    }

    /**
     * A typed time as separate hours, minutes, seconds and
     * milliseconds boxes (owner order 2026-12-27), synced
     * both ways with the old single seconds field that every
     * export, project save and undo already reads. The old
     * field is kept off screen; only the unit boxes show.
     */
    private static EditText syncedTimeField(MainActivity act,
            LinearLayout parent, EditorState st, String label,
            String legacyLabel, double initialSec,
            boolean showAllUnits) {
        final EditText legacy = new EditText(act);
        legacy.setContentDescription(legacyLabel);
        legacy.setText(trimNumText(initialSec));
        if (st != null) regField(st, legacy);
        final TimeFields fields = new TimeFields(act, parent,
            st, label, Math.round(initialSec * 1000));
        if (showAllUnits) fields.setShowAllUnits();
        final boolean[] syncing = new boolean[]{false};
        TextWatcher unitWatcher = new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a,
                    int b, int c) {}
            public void onTextChanged(CharSequence s, int a,
                    int b, int c) {}
            public void afterTextChanged(Editable s) {
                if (syncing[0]) return;
                // No range refusal while typing: 75 in the
                // seconds box simply means 75 seconds here;
                // exports still validate the final selection.
                long ms = ((Math.max(0,
                        quietInt(fields.hours)) * 60
                    + Math.max(0, quietInt(fields.minutes)))
                    * 60 + Math.max(0,
                        quietInt(fields.seconds))) * 1000
                    + Math.max(0, quietInt(fields.millis));
                syncing[0] = true;
                legacy.setText(trimNumText(ms / 1000.0));
                syncing[0] = false;
            }
        };
        fields.hours.addTextChangedListener(unitWatcher);
        fields.minutes.addTextChangedListener(unitWatcher);
        fields.seconds.addTextChangedListener(unitWatcher);
        fields.millis.addTextChangedListener(unitWatcher);
        legacy.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a,
                    int b, int c) {}
            public void onTextChanged(CharSequence s, int a,
                    int b, int c) {}
            public void afterTextChanged(Editable s) {
                if (syncing[0]) return;
                double sec = fieldNumQuiet(legacy);
                syncing[0] = true;
                fields.setMs(Math.round(sec * 1000));
                syncing[0] = false;
            }
        });
        return legacy;
    }


    /** syncedTimeField for a parameter whose old field
     *  holds milliseconds (echo delay, ducking attack and
     *  similar): separate seconds and milliseconds boxes,
     *  synced with the old milliseconds field. */
    private static EditText syncedMsField(MainActivity act,
            LinearLayout parent, EditorState st, String label,
            String legacyLabel, long initialMs) {
        final EditText legacy = new EditText(act);
        legacy.setContentDescription(legacyLabel);
        legacy.setText(trimNumText(initialMs));
        if (st != null) regField(st, legacy);
        final TimeFields fields = new TimeFields(act, parent,
            st, label, initialMs);
        fields.setSecondsMillisOnly();
        final boolean[] syncing = new boolean[]{false};
        TextWatcher unitWatcher = new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a,
                    int b, int c) {}
            public void onTextChanged(CharSequence s, int a,
                    int b, int c) {}
            public void afterTextChanged(Editable s) {
                if (syncing[0]) return;
                long ms = Math.max(0,
                        quietInt(fields.seconds)) * 1000
                    + Math.max(0, quietInt(fields.millis));
                syncing[0] = true;
                legacy.setText(trimNumText(ms));
                syncing[0] = false;
            }
        };
        fields.seconds.addTextChangedListener(unitWatcher);
        fields.millis.addTextChangedListener(unitWatcher);
        legacy.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a,
                    int b, int c) {}
            public void onTextChanged(CharSequence s, int a,
                    int b, int c) {}
            public void afterTextChanged(Editable s) {
                if (syncing[0]) return;
                double ms = fieldNumQuiet(legacy);
                syncing[0] = true;
                fields.setMs(Math.round(ms));
                syncing[0] = false;
            }
        });
        return legacy;
    }

    /** syncedTimeField on an editor screen (own container). */
    private static EditText screenTimeField(MainActivity act,
            Ui.Screen screen, Filter filter, EditorState st,
            String label, String legacyLabel,
            double initialSec, String hint, String keywords,
            boolean showAllUnits) {
        LinearLayout box = container(screen);
        filter.register(box, label + " " + keywords);
        if (hint != null && !hint.isEmpty()) {
            boxHint(act, box, hint);
        }
        return syncedTimeField(act, box, st, label,
            legacyLabel, initialSec, showAllUnits);
    }

    /** Playback surface shared by audio and video markers. */
    private interface Transport {
        long durationMs();
        long positionMs();
        boolean playing();
        void playRange(long startMs, long endMs, boolean loop);
        void pause();
        void resume();
        void stop();
        void seek(long ms);
        void selectionChanged(long startMs, long endMs);
    }

    /**
     * Locked-marker panel. The playhead is separate: playing,
     * pausing, jumping and seeking never move a marker. Only
     * Set/Apply/Increase/Decrease/Reset change a marker, and
     * JumboCore.Markers refuses any crossing, so an invalid
     * order cannot be created.
     */
    private static final class MarkerControls {
        final MainActivity act;
        final Ui.Screen screen;
        final JumboCore.Markers markers;
        final Transport transport;
        final TextView info;
        final TimeFields playheadFields;
        final TimeFields startFields;
        final TimeFields endFields;
        final Spinner stepSpinner;

        MarkerControls(final MainActivity act, Ui.Screen screen,
                Filter filter, EditorState st,
                final JumboCore.Markers markers,
                final Transport transport) {
            this.act = act;
            this.screen = screen;
            this.markers = markers;
            this.transport = transport;
            filter.heading("Playhead and locked markers",
                "marker playhead trim start end locked time "
                + "milliseconds jump seek preview loop");
            LinearLayout box = container(screen);
            filter.register(box, "marker playhead locked trim "
                + "start end milliseconds jump seek");
            boxHint(act, box, "Playhead, start marker and end "
                + "marker are separate. Playing and jumping move "
                + "only the playhead. A locked marker stays until "
                + "you set, change or reset it. End can never go "
                + "before start.");
            info = boxLine(act, box, markers.words());
            playheadFields = new TimeFields(act, box, st,
                "Playhead time", 0);
            dynButton(act, box, "Go to typed playhead time",
                new Ui.Action() {
                    public void run() {
                        try {
                            long ms = playheadFields.getMs();
                            transport.seek(ms);
                            refresh();
                            screen.announce("Playhead at "
                                + JumboCore.timeWords(
                                    markers.playheadMs) + ".");
                        } catch (IllegalArgumentException e) {
                            screen.err(e.getMessage());
                        }
                    }
                });
            dynButton(act, box, "Hear playhead position",
                new Ui.Action() {
                    public void run() {
                        markers.setPlayhead(
                            transport.positionMs());
                        refresh();
                        screen.announce("Playhead at "
                            + JumboCore.timeWords(
                                markers.playheadMs)
                            + " of " + JumboCore.timeWords(
                                markers.durationMs) + ".");
                    }
                });
            stepSpinner = boxSpinner(act, box, st,
                "Marker and jump step", JumboCore.stepLabels());
            stepSpinner.setSelection(2); // 10 seconds
            dynButton(act, box, "Jump playhead back by step",
                new Ui.Action() {
                    public void run() { jump(-stepMs()); }
                });
            dynButton(act, box, "Jump playhead forward by step",
                new Ui.Action() {
                    public void run() { jump(stepMs()); }
                });
            dynButton(act, box, "Play from playhead to end marker",
                new Ui.Action() {
                    public void run() {
                        markers.setPlayhead(
                            transport.positionMs());
                        transport.playRange(markers.playheadMs,
                            markers.endMs, false);
                        refresh();
                    }
                });
            dynButton(act, box, "Play selected part",
                new Ui.Action() {
                    public void run() {
                        transport.playRange(markers.startMs,
                            markers.endMs, false);
                    }
                });
            dynButton(act, box, "Loop selected part",
                new Ui.Action() {
                    public void run() {
                        transport.playRange(markers.startMs,
                            markers.endMs, true);
                    }
                });
            dynButton(act, box, "Pause playback",
                new Ui.Action() {
                    public void run() {
                        transport.pause();
                        refresh();
                    }
                });
            dynButton(act, box, "Resume playback",
                new Ui.Action() {
                    public void run() {
                        transport.resume();
                        refresh();
                    }
                });
            dynButton(act, box, "Stop playback, keep playhead",
                new Ui.Action() {
                    public void run() {
                        transport.stop();
                        refresh();
                    }
                });

            startFields = new TimeFields(act, box, st,
                "Start marker time", 0);
            dynButton(act, box,
                "Set start marker at playhead and lock it",
                new Ui.Action() {
                    public void run() {
                        markers.setPlayhead(
                            transport.positionMs());
                        setStart(markers.playheadMs);
                    }
                });
            dynButton(act, box, "Apply typed start marker time",
                new Ui.Action() {
                    public void run() {
                        try {
                            setStart(startFields.getMs());
                        } catch (IllegalArgumentException e) {
                            screen.err(e.getMessage());
                            refresh();
                        }
                    }
                });
            dynButton(act, box, "Increase start marker by step",
                new Ui.Action() {
                    public void run() {
                        setStart(markers.startMs + stepMs());
                    }
                });
            dynButton(act, box, "Decrease start marker by step",
                new Ui.Action() {
                    public void run() {
                        setStart(markers.startMs - stepMs());
                    }
                });
            dynButton(act, box, "Reset start marker to beginning",
                new Ui.Action() {
                    public void run() {
                        markers.resetStart();
                        changed("Start marker reset to "
                            + "the beginning.");
                    }
                });
            dynButton(act, box,
                "Preview 2 seconds before and after start marker",
                new Ui.Action() {
                    public void run() {
                        previewAround(markers.startMs);
                    }
                });

            endFields = new TimeFields(act, box, st,
                "End marker time", 0);
            dynButton(act, box,
                "Set end marker at playhead and lock it",
                new Ui.Action() {
                    public void run() {
                        markers.setPlayhead(
                            transport.positionMs());
                        setEnd(markers.playheadMs);
                    }
                });
            dynButton(act, box, "Apply typed end marker time",
                new Ui.Action() {
                    public void run() {
                        try {
                            setEnd(endFields.getMs());
                        } catch (IllegalArgumentException e) {
                            screen.err(e.getMessage());
                            refresh();
                        }
                    }
                });
            dynButton(act, box, "Increase end marker by step",
                new Ui.Action() {
                    public void run() {
                        setEnd(markers.endMs + stepMs());
                    }
                });
            dynButton(act, box, "Decrease end marker by step",
                new Ui.Action() {
                    public void run() {
                        setEnd(markers.endMs - stepMs());
                    }
                });
            dynButton(act, box, "Reset end marker to file end",
                new Ui.Action() {
                    public void run() {
                        markers.resetEnd();
                        changed("End marker reset to "
                            + "the file end.");
                    }
                });
            dynButton(act, box,
                "Preview 2 seconds before and after end marker",
                new Ui.Action() {
                    public void run() {
                        previewAround(markers.endMs);
                    }
                });
            dynButton(act, box,
                "Hear how to keep selected part only",
                new Ui.Action() {
                    public void run() {
                        screen.announce("Selected part is from "
                            + JumboCore.timeWords(markers.startMs)
                            + " to "
                            + JumboCore.timeWords(markers.endMs)
                            + ". Use Export trimmed below to keep "
                            + "only this part, or Remove selected "
                            + "part to delete it and join the rest.");
                    }
                });
            dynButton(act, box, "Hear playhead and markers",
                new Ui.Action() {
                    public void run() {
                        markers.setPlayhead(
                            transport.positionMs());
                        refresh();
                        screen.announce(markers.words());
                    }
                });
        }

        long stepMs() {
            int pos = stepSpinner.getSelectedItemPosition();
            if (pos < 0 || pos >= JumboCore.STEP_MS.length) {
                return 10000;
            }
            return JumboCore.STEP_MS[pos];
        }

        void jump(long deltaMs) {
            markers.setPlayhead(transport.positionMs());
            long target = JumboCore.clampMs(
                markers.playheadMs + deltaMs, markers.durationMs);
            transport.seek(target);
            refresh();
            screen.announce("Playhead at "
                + JumboCore.timeWords(markers.playheadMs) + ".");
        }

        void previewAround(long atMs) {
            long from = Math.max(0, atMs - 2000);
            long to = markers.durationMs > 0
                ? Math.min(markers.durationMs, atMs + 2000)
                : atMs + 2000;
            if (to <= from) to = from + 1;
            transport.playRange(from, to, false);
            screen.announce("Previewing from "
                + JumboCore.timeWords(from) + " to "
                + JumboCore.timeWords(to) + ". Markers did "
                + "not move.");
        }

        void setStart(long ms) {
            if (!markers.setStart(ms)) {
                screen.err("Start marker was not moved. It "
                    + "cannot reach or pass the end marker at "
                    + JumboCore.timeWords(markers.endMs)
                    + ". The locked start stays at "
                    + JumboCore.timeWords(markers.startMs) + ".");
                refresh();
                return;
            }
            changed("Start marker locked at "
                + JumboCore.timeWords(markers.startMs) + ".");
        }

        void setEnd(long ms) {
            if (!markers.setEnd(ms)) {
                screen.err("End marker was not moved. It "
                    + "cannot reach or go before the start "
                    + "marker at "
                    + JumboCore.timeWords(markers.startMs)
                    + ". The locked end stays at "
                    + JumboCore.timeWords(markers.endMs) + ".");
                refresh();
                return;
            }
            changed("End marker locked at "
                + JumboCore.timeWords(markers.endMs) + ".");
        }

        void changed(String message) {
            transport.selectionChanged(markers.startMs,
                markers.endMs);
            refresh();
            screen.announce(message + " Selected length "
                + JumboCore.timeWords(markers.selectionMs())
                + ".");
        }

        void refresh() {
            info.setText(markers.words());
            playheadFields.setMs(markers.playheadMs);
            startFields.setMs(markers.startMs);
            endFields.setMs(markers.endMs);
            playheadFields.setDuration(markers.durationMs);
            startFields.setDuration(markers.durationMs);
            endFields.setDuration(markers.durationMs);
        }

        void loaded(long durationMs, boolean wholeFile) {
            markers.setDuration(durationMs, wholeFile);
            refresh();
        }
    }

    /** Callbacks from shared sound-design panel to audio/video. */
    private interface SoundHost {
        long durationMs();
        long selectionStartMs();
        long selectionEndMs();
        void previewDraft(JumboCore.MusicTrack draftTrack,
                JumboCore.EffectRegion draftEffect,
                boolean silence, long fromMs, long toMs);
        void previewRegion(long fromMs, long toMs);
        void announce(String message);
        void error(String message);
    }

    /**
     * Music tracks, volume automation, region effects, noise
     * and silence controls shared by audio and video. Lists live
     * in EditorState so switching between a video and its sound
     * keeps the same design.
     */
    private static final class SoundDesignControls {
        final MainActivity act;
        final Ui.Screen screen;
        final EditorState st;
        final SoundHost host;
        // Music form
        Uri pendingMusicUri;
        String pendingMusicName = "";
        String pendingCredit = "";
        final TextView musicChosen;
        final EditText trackNumber;
        final TimeFields musicSourceStart;
        final TimeFields musicSourceEnd;
        final CheckBox musicWholeFile;
        final TimeFields musicRegionStart;
        final TimeFields musicRegionEnd;
        final EditText musicVolume;
        final EditText musicFadeIn;
        final EditText musicFadeOut;
        final CheckBox musicRepeat;
        final CheckBox musicDuck;
        final EditText duckPercent;
        final EditText duckThreshold;
        final EditText duckAttack;
        final EditText duckRelease;
        final LinearLayout musicListBox;
        final EditText autoTrack;
        final TimeFields autoTime;
        final EditText autoVolume;
        final EditText autoPoint;
        // Effect form
        final Spinner presetSpinner;
        final Spinner effectSpinner;
        final EditText effectNumber;
        final CheckBox effectWholeFile;
        final TimeFields effectRegionStart;
        final TimeFields effectRegionEnd;
        final EditText effectWet;
        final EditText effectDry;
        final EditText effectDelay;
        final EditText effectFeedback;
        final EditText effectRepeats;
        final EditText effectDamping;
        final EditText effectRoom;
        final EditText effectPreDelay;
        final EditText effectRate;
        final EditText effectDepth;
        final EditText effectDrive;
        final EditText effectBass;
        final EditText effectTreble;
        final EditText effectThreshold;
        final EditText effectRatio;
        final EditText effectAttack;
        final EditText effectRelease;
        final EditText effectMakeup;
        final EditText effectStrength;
        final EditText effectFloor;
        final EditText effectBits;
        final EditText effectWidth;
        final EditText effectPan;
        final Spinner effectHum;
        final CheckBox effectTail;
        final EditText effectEdge;
        final LinearLayout effectListBox;
        // Silence form
        final Spinner silenceMode;
        final EditText silenceThreshold;
        final EditText silenceGap;
        final EditText silencePad;
        final TextView silenceInfo;

        SoundDesignControls(final MainActivity act,
                final Ui.Screen screen, Filter filter,
                final EditorState st, final SoundHost host,
                final Panels panels,
                final JumboCore.Markers markers,
                final Transport transport) {
            this.act = act;
            this.screen = screen;
            this.st = st;
            this.host = host;

            filter.heading(
                "Mix: music, background sound and ducking",
                "music background ducking automation region");
            addMarkerStrip(act, screen, filter, panels, st,
                markers, transport);
            LinearLayout box = container(screen);
            filter.register(box, "music ducking automation");
            boxHint(act, box, "Add as many music tracks as "
                + "you need. Each one can cover the whole file "
                + "or only its chosen region. Settings apply "
                + "only inside that region. Effects and silence "
                + "have their own features. These lists are "
                + "applied by the Jumbo export button in this "
                + "Mix feature; the older export buttons keep "
                + "their old behaviour.");

            // ---------- Music tracks ----------
            boxLine(act, box, "Music and sound tracks");
            musicChosen = boxLine(act, box,
                "No music file chosen yet.");
            dynButton(act, box, "Choose music or sound file",
                new Ui.Action() {
                    public void run() {
                        pickAudioFile(act, new UriPick() {
                            public void picked(Uri uri,
                                    String name) {
                                pendingMusicUri = uri;
                                pendingMusicName = name;
                                pendingCredit = "";
                                musicChosen.setText("Chosen: "
                                    + name);
                                host.announce("Music file chosen: "
                                    + name + ". Set its region "
                                    + "and volume, then Add music "
                                    + "track.");
                            }
                        });
                    }
                });
            if (libraryPickAvailable()) {
                dynButton(act, box,
                    "Choose downloaded music or effect from "
                    + "online library",
                    new Ui.Action() {
                        public void run() {
                            if (!pickFromLibrary(act,
                                    new JumboPickCallback() {
                                public void run(Uri uri,
                                        String name,
                                        String credit) {
                                    pendingMusicUri = uri;
                                    pendingMusicName = name;
                                    pendingCredit = credit == null
                                        ? "" : credit;
                                    musicChosen.setText("Chosen: "
                                        + name
                                        + (pendingCredit.isEmpty()
                                            ? "" : ". Credit: "
                                                + pendingCredit));
                                    host.announce("Library sound "
                                        + "chosen: " + name
                                        + (pendingCredit.isEmpty()
                                            ? "." : ". Credit: "
                                                + pendingCredit
                                                + ". Put this credit "
                                                + "in your video "
                                                + "description."));
                                }
                            })) {
                                host.error("Online library is "
                                    + "not available in this "
                                    + "build.");
                            }
                        }
                    });
            }
            trackNumber = boxField(act, box, st,
                "Music track number for update, copy and move",
                Ui.INPUT_NUMBER, null, "1");
            musicSourceStart = new TimeFields(act, box, st,
                "Music source start time", 0);
            musicSourceEnd = new TimeFields(act, box, st,
                "Music source end time, zero means music end", 0);
            musicWholeFile = boxCheck(act, box, st,
                "Music covers whole file, ignore region times",
                true);
            musicRegionStart = new TimeFields(act, box, st,
                "Music region start time", 0);
            musicRegionEnd = new TimeFields(act, box, st,
                "Music region end time, zero means file end", 0);
            dynButton(act, box,
                "Use selected part as music region",
                new Ui.Action() {
                    public void run() {
                        musicWholeFile.setChecked(false);
                        musicRegionStart.setMs(
                            host.selectionStartMs());
                        musicRegionEnd.setMs(
                            host.selectionEndMs());
                        host.announce("Music region set to the "
                            + "selected part.");
                    }
                });
            musicVolume = boxField(act, box, st,
                "Music volume percent", NativeTools.INPUT_DECIMAL,
                "30 is gentle background. 100 is full.", "30");
            musicFadeIn = syncedTimeField(act, box, st,
                "Music fade in time", "Music fade in seconds",
                1, true);
            musicFadeOut = syncedTimeField(act, box, st,
                "Music fade out time", "Music fade out seconds",
                1, true);
            musicRepeat = boxCheck(act, box, st,
                "Repeat music until region ends", true);
            musicDuck = boxCheck(act, box, st,
                "Ducking: lower music while main voice speaks",
                true);
            duckPercent = boxField(act, box, st,
                "Ducking amount percent",
                NativeTools.INPUT_DECIMAL,
                "55 lowers music to 45 percent while voice "
                + "speaks.", "55");
            duckThreshold = boxField(act, box, st,
                "Ducking voice threshold in dB",
                NativeTools.INPUT_DECIMAL,
                "Minus 32 suits most voices. Lower number "
                + "reacts to quieter voice.", "-32");
            duckAttack = syncedMsField(act, box, st,
                "Ducking attack time",
                "Ducking attack milliseconds", 80);
            duckRelease = syncedMsField(act, box, st,
                "Ducking release time",
                "Ducking release milliseconds", 450);
            dynButton(act, box, "Add music track",
                new Ui.Action() {
                    public void run() {
                        try {
                            JumboCore.MusicTrack track =
                                draftTrack();
                            st.musicTracks.add(track);
                            refreshMusicList();
                            host.announce("Music track "
                                + st.musicTracks.size()
                                + " added. " + track.words(0, 1));
                        } catch (Exception e) {
                            host.error(e.getMessage());
                        }
                    }
                });
            dynButton(act, box, "Update music track number",
                new Ui.Action() {
                    public void run() {
                        try {
                            int index = trackIndex();
                            JumboCore.MusicTrack old =
                                st.musicTracks.get(index);
                            JumboCore.MusicTrack track =
                                draftTrack();
                            track.automation.addAll(
                                old.automation);
                            st.musicTracks.set(index, track);
                            refreshMusicList();
                            host.announce("Music track "
                                + (index + 1) + " updated. "
                                + track.words(0, 1));
                        } catch (Exception e) {
                            host.error(e.getMessage());
                        }
                    }
                });
            dynButton(act, box,
                "Preview music region with current settings",
                new Ui.Action() {
                    public void run() {
                        try {
                            JumboCore.MusicTrack track =
                                draftTrack();
                            long from = JumboCore.trackWholeFile(track)
                                ? host.selectionStartMs()
                                : track.timelineStartMs;
                            long to = JumboCore.trackWholeFile(track)
                                || track.timelineEndMs <= 0
                                ? host.selectionEndMs()
                                : track.timelineEndMs;
                            host.previewDraft(track, null, false,
                                from, to);
                        } catch (Exception e) {
                            host.error(e.getMessage());
                        }
                    }
                });
            dynButton(act, box, "Copy music track number",
                new Ui.Action() {
                    public void run() {
                        try {
                            st.clipboardTrack = st.musicTracks
                                .get(trackIndex()).copy();
                            host.announce("Music track copied. "
                                + "Paste it at any position.");
                        } catch (Exception e) {
                            host.error(e.getMessage());
                        }
                    }
                });
            dynButton(act, box,
                "Paste copied music track at track number",
                new Ui.Action() {
                    public void run() {
                        try {
                            if (st.clipboardTrack == null) {
                                throw new IllegalArgumentException(
                                    "Copy a music track first.");
                            }
                            int at = Math.max(0, Math.min(
                                st.musicTracks.size(),
                                intNum(trackNumber,
                                    "Music track number") - 1));
                            st.musicTracks.add(at,
                                st.clipboardTrack.copy());
                            refreshMusicList();
                            host.announce("Music track pasted "
                                + "at position " + (at + 1)
                                + ". Total tracks "
                                + st.musicTracks.size() + ".");
                        } catch (Exception e) {
                            host.error(e.getMessage());
                        }
                    }
                });
            dynButton(act, box, "Duplicate music track number",
                new Ui.Action() {
                    public void run() {
                        try {
                            int index = trackIndex();
                            st.musicTracks.add(index + 1,
                                st.musicTracks.get(index).copy());
                            refreshMusicList();
                            host.announce("Music track "
                                + (index + 1) + " duplicated.");
                        } catch (Exception e) {
                            host.error(e.getMessage());
                        }
                    }
                });
            dynButton(act, box, "Move music track up",
                new Ui.Action() {
                    public void run() { moveTrack(-1); }
                });
            dynButton(act, box, "Move music track down",
                new Ui.Action() {
                    public void run() { moveTrack(1); }
                });
            dynButton(act, box, "Remove music track number",
                new Ui.Action() {
                    public void run() {
                        try {
                            int index = trackIndex();
                            JumboCore.MusicTrack removed =
                                st.musicTracks.remove(index);
                            refreshMusicList();
                            host.announce("Removed music track "
                                + removed.name + ".");
                        } catch (Exception e) {
                            host.error(e.getMessage());
                        }
                    }
                });
            musicListBox = new LinearLayout(act);
            musicListBox.setOrientation(LinearLayout.VERTICAL);
            addToBox(act, box, musicListBox, 6);

            // ---------- Automation ----------
            boxLine(act, box, "Music volume automation");
            boxHint(act, box, "A point sets music volume at one "
                + "time. Between points volume moves smoothly. "
                + "Example: 80 percent at 10 seconds, then 20 "
                + "percent at 12 seconds makes music go low.");
            autoTrack = boxField(act, box, st,
                "Automation music track number",
                Ui.INPUT_NUMBER, null, "1");
            autoTime = new TimeFields(act, box, st,
                "Automation point time", 0);
            autoVolume = boxField(act, box, st,
                "Automation volume percent at that time",
                NativeTools.INPUT_DECIMAL, null, "30");
            dynButton(act, box, "Add volume automation point",
                new Ui.Action() {
                    public void run() {
                        try {
                            int index = indexOf(autoTrack,
                                st.musicTracks.size(),
                                "Automation music track number");
                            JumboCore.MusicTrack track =
                                st.musicTracks.get(index);
                            long at = autoTime.getMs();
                            double vol = num(autoVolume,
                                "Automation volume percent");
                            if (vol < 0 || vol > 200) {
                                throw new IllegalArgumentException(
                                    "Automation volume must be "
                                    + "0 to 200 percent.");
                            }
                            for (int i = track.automation.size()
                                    - 1; i >= 0; i--) {
                                if (track.automation.get(i).atMs
                                        == at) {
                                    track.automation.remove(i);
                                }
                            }
                            track.automation.add(
                                new JumboCore.AutomationPoint(
                                    at, vol));
                            refreshMusicList();
                            host.announce("Automation point "
                                + "added on track " + (index + 1)
                                + " at " + JumboCore.timeWords(at)
                                + ", volume "
                                + trimNumText(vol) + " percent.");
                        } catch (Exception e) {
                            host.error(e.getMessage());
                        }
                    }
                });
            autoPoint = boxField(act, box, st,
                "Automation point number to remove",
                Ui.INPUT_NUMBER, null, "1");
            dynButton(act, box, "Remove volume automation point",
                new Ui.Action() {
                    public void run() {
                        try {
                            int index = indexOf(autoTrack,
                                st.musicTracks.size(),
                                "Automation music track number");
                            JumboCore.MusicTrack track =
                                st.musicTracks.get(index);
                            int point = indexOf(autoPoint,
                                track.automation.size(),
                                "Automation point number");
                            JumboCore.AutomationPoint removed =
                                track.automation.remove(point);
                            refreshMusicList();
                            host.announce("Removed automation "
                                + "point at "
                                + JumboCore.timeWords(
                                    removed.atMs) + ".");
                        } catch (Exception e) {
                            host.error(e.getMessage());
                        }
                    }
                });

            // ---------- Effects (own feature) ----------
            panels.begin("Sound", "Effects",
                "echo reverb chorus flanger tremolo distortion "
                + "bass treble compressor noise de-esser region",
                new Ui.Action() {
                    public void run() {
                        try {
                            JumboCore.EffectRegion effect =
                                draftEffect();
                            long from = JumboCore
                                    .effectWholeFile(effect)
                                ? host.selectionStartMs()
                                : effect.startMs;
                            long to = JumboCore
                                        .effectWholeFile(effect)
                                    || effect.endMs <= 0
                                ? host.selectionEndMs()
                                : effect.endMs;
                            host.previewDraft(null, effect,
                                false, from, to);
                        } catch (Exception e) {
                            host.error(e.getMessage());
                        }
                    }
                });
            filter.heading("Effects on chosen regions",
                "echo reverb effect region");
            addMarkerStrip(act, screen, filter, panels, st,
                markers, transport);
            box = container(screen);
            filter.register(box, "echo reverb effect noise");
            boxLine(act, box, "Effects on chosen regions");
            presetSpinner = boxSpinner(act, box, st,
                "Effect preset", JumboCore.presetNames());
            dynButton(act, box, "Apply effect preset to form",
                new Ui.Action() {
                    public void run() {
                        int pos = presetSpinner
                            .getSelectedItemPosition();
                        fillEffect(JumboCore.preset(JumboCore.PRESET_NAMES[pos]));
                        host.announce("Preset loaded: "
                            + JumboCore.presetNames()[pos]
                            + ". Preview it, then Add effect.");
                    }
                });
            effectSpinner = boxSpinner(act, box, st, "Effect type",
                JumboCore.effectNames());
            effectNumber = boxField(act, box, st,
                "Effect number for update, copy and move",
                Ui.INPUT_NUMBER, null, "1");
            effectWholeFile = boxCheck(act, box, st,
                "Effect covers whole file, ignore region times",
                false);
            effectRegionStart = new TimeFields(act, box, st,
                "Effect region start time", 0);
            effectRegionEnd = new TimeFields(act, box, st,
                "Effect region end time, zero means file end", 0);
            dynButton(act, box,
                "Use selected part as effect region",
                new Ui.Action() {
                    public void run() {
                        effectWholeFile.setChecked(false);
                        effectRegionStart.setMs(
                            host.selectionStartMs());
                        effectRegionEnd.setMs(
                            host.selectionEndMs());
                        host.announce("Effect region set to the "
                            + "selected part.");
                    }
                });
            effectWet = pctField(act, box, st,
                "Effect wet percent, how much effect is heard",
                "35");
            effectDry = pctField(act, box, st,
                "Original dry percent kept with effect", "100");
            effectDelay = syncedMsField(act, box, st,
                "Echo delay time", "Echo delay milliseconds",
                280);
            effectFeedback = pctField(act, box, st,
                "Echo or reverb feedback percent", "45");
            effectRepeats = pctField(act, box, st,
                "Echo repeat count", "4");
            effectDamping = pctField(act, box, st,
                "Echo or reverb damping percent, higher is "
                + "darker", "35");
            effectRoom = pctField(act, box, st,
                "Reverb room size percent", "55");
            effectPreDelay = syncedMsField(act, box, st,
                "Reverb pre-delay time",
                "Reverb pre-delay milliseconds", 25);
            effectRate = pctField(act, box, st,
                "Chorus, flanger or tremolo rate in Hz", "0.8");
            effectDepth = pctField(act, box, st,
                "Chorus, flanger or tremolo depth percent",
                "45");
            effectDrive = pctField(act, box, st,
                "Distortion drive percent", "40");
            effectBass = pctField(act, box, st,
                "Bass change in dB, minus 24 to plus 24", "0");
            effectTreble = pctField(act, box, st,
                "Treble change in dB, minus 24 to plus 24", "0");
            effectThreshold = pctField(act, box, st,
                "Compressor, limiter or gate threshold in dB",
                "-18");
            effectRatio = pctField(act, box, st,
                "Compressor ratio", "3");
            effectAttack = syncedMsField(act, box, st,
                "Dynamics attack time",
                "Dynamics attack milliseconds", 10);
            effectRelease = syncedMsField(act, box, st,
                "Dynamics release time",
                "Dynamics release milliseconds", 180);
            effectMakeup = pctField(act, box, st,
                "Compressor makeup gain in dB", "0");
            effectStrength = pctField(act, box, st,
                "Noise reduction or de-esser strength percent",
                "48");
            effectFloor = pctField(act, box, st,
                "Noise reduction kept floor percent", "22");
            effectBits = pctField(act, box, st,
                "Bitcrush bits, 2 to 16", "8");
            effectWidth = pctField(act, box, st,
                "Stereo width percent, 100 is normal", "100");
            effectPan = pctField(act, box, st,
                "Pan percent, minus 100 left, plus 100 right",
                "0");
            effectHum = boxSpinner(act, box, st,
                "Mains hum frequency",
                new String[]{"50 hertz", "60 hertz"});
            effectTail = boxCheck(act, box, st,
                "Echo or reverb tail continues after region ends",
                true);
            effectEdge = syncedMsField(act, box, st,
                "Effect edge fade time",
                "Effect edge fade milliseconds", 12);
            fillEffect(JumboCore.preset("Naat echo, gentle")); // Naat echo, gentle
            presetSpinner.setSelection(4);
            dynButton(act, box, "Add effect",
                new Ui.Action() {
                    public void run() {
                        try {
                            JumboCore.EffectRegion effect =
                                draftEffect();
                            st.effectRegions.add(effect);
                            refreshEffectList();
                            host.announce("Effect "
                                + st.effectRegions.size()
                                + " added. " + effect.words(0, 1));
                        } catch (Exception e) {
                            host.error(e.getMessage());
                        }
                    }
                });
            dynButton(act, box, "Update effect number",
                new Ui.Action() {
                    public void run() {
                        try {
                            int index = effectIndex();
                            st.effectRegions.set(index,
                                draftEffect());
                            refreshEffectList();
                            host.announce("Effect " + (index + 1)
                                + " updated.");
                        } catch (Exception e) {
                            host.error(e.getMessage());
                        }
                    }
                });
            dynButton(act, box,
                "Preview effect region with current settings",
                new Ui.Action() {
                    public void run() {
                        try {
                            JumboCore.EffectRegion effect =
                                draftEffect();
                            long from = JumboCore.effectWholeFile(effect)
                                ? host.selectionStartMs()
                                : effect.startMs;
                            long to = JumboCore.effectWholeFile(effect)
                                || effect.endMs <= 0
                                ? host.selectionEndMs()
                                : effect.endMs;
                            host.previewDraft(null, effect, false,
                                from, to);
                        } catch (Exception e) {
                            host.error(e.getMessage());
                        }
                    }
                });
            dynButton(act, box, "Copy effect number",
                new Ui.Action() {
                    public void run() {
                        try {
                            st.clipboardEffect = st.effectRegions
                                .get(effectIndex()).copy();
                            host.announce("Effect copied.");
                        } catch (Exception e) {
                            host.error(e.getMessage());
                        }
                    }
                });
            dynButton(act, box,
                "Paste copied effect at effect number",
                new Ui.Action() {
                    public void run() {
                        try {
                            if (st.clipboardEffect == null) {
                                throw new IllegalArgumentException(
                                    "Copy an effect first.");
                            }
                            int at = Math.max(0, Math.min(
                                st.effectRegions.size(),
                                intNum(effectNumber,
                                    "Effect number") - 1));
                            st.effectRegions.add(at,
                                st.clipboardEffect.copy());
                            refreshEffectList();
                            host.announce("Effect pasted at "
                                + "position " + (at + 1) + ".");
                        } catch (Exception e) {
                            host.error(e.getMessage());
                        }
                    }
                });
            dynButton(act, box, "Duplicate effect number",
                new Ui.Action() {
                    public void run() {
                        try {
                            int index = effectIndex();
                            st.effectRegions.add(index + 1,
                                st.effectRegions.get(index).copy());
                            refreshEffectList();
                            host.announce("Effect " + (index + 1)
                                + " duplicated.");
                        } catch (Exception e) {
                            host.error(e.getMessage());
                        }
                    }
                });
            dynButton(act, box, "Move effect up",
                new Ui.Action() {
                    public void run() { moveEffect(-1); }
                });
            dynButton(act, box, "Move effect down",
                new Ui.Action() {
                    public void run() { moveEffect(1); }
                });
            dynButton(act, box, "Remove effect number",
                new Ui.Action() {
                    public void run() {
                        try {
                            int index = effectIndex();
                            JumboCore.EffectRegion removed =
                                st.effectRegions.remove(index);
                            refreshEffectList();
                            host.announce("Removed effect: "
                                + removed.words(0, 1));
                        } catch (Exception e) {
                            host.error(e.getMessage());
                        }
                    }
                });
            effectListBox = new LinearLayout(act);
            effectListBox.setOrientation(LinearLayout.VERTICAL);
            addToBox(act, box, effectListBox, 6);

            // ---------- Silence (own feature) ----------
            panels.begin("Sound", "Silence and noise",
                "silence remove skip quiet gaps noise reduction",
                new Ui.Action() {
                    public void run() {
                        host.previewDraft(null, null, true,
                            host.selectionStartMs(),
                            host.selectionEndMs());
                    }
                });
            filter.heading("Silence skipping and removal",
                "silence quiet gaps noise");
            addMarkerStrip(act, screen, filter, panels, st,
                markers, transport);
            box = container(screen);
            filter.register(box, "silence quiet noise");
            boxLine(act, box, "Silence skipping and removal");
            silenceMode = boxSpinner(act, box, st, "Silence mode",
                new String[]{
                    "Remove long silence inside and at edges",
                    "Trim silence at start and end only"});
            silenceThreshold = boxField(act, box, st,
                "Silence threshold in dB",
                NativeTools.INPUT_DECIMAL,
                "Minus 45 suits most recordings. Minus 35 "
                + "removes more quiet sound.", "-45");
            silenceGap = syncedTimeField(act, box, st,
                "Minimum silence gap time to remove",
                "Minimum silence gap seconds to remove",
                0.8, true);
            silencePad = syncedTimeField(act, box, st,
                "Keep pad time around speech",
                "Keep pad seconds around speech", 0.15, true);
            silenceInfo = boxLine(act, box,
                "Silence has not been analyzed yet.");
            dynButton(act, box,
                "Preview selected part with silence skipped",
                new Ui.Action() {
                    public void run() {
                        host.previewDraft(null, null, true,
                            host.selectionStartMs(),
                            host.selectionEndMs());
                    }
                });
            dynButton(act, box,
                "Add gentle noise reduction to selected part",
                new Ui.Action() {
                    public void run() { addNoisePreset(11); }
                });
            dynButton(act, box,
                "Add strong noise reduction to selected part",
                new Ui.Action() {
                    public void run() { addNoisePreset(11); }
                });

            refreshMusicList();
            refreshEffectList();
        }

        EditText pctField(MainActivity act, LinearLayout box,
                EditorState st, String label, String initial) {
            return boxField(act, box, st, label,
                NativeTools.INPUT_DECIMAL, null, initial);
        }

        int indexOf(EditText field, int size, String label) {
            int number = intNum(field, label);
            if (number < 1 || number > size) {
                throw new IllegalArgumentException(label
                    + " must be between 1 and " + size + ".");
            }
            return number - 1;
        }

        int trackIndex() {
            return indexOf(trackNumber, st.musicTracks.size(),
                "Music track number");
        }

        int effectIndex() {
            return indexOf(effectNumber, st.effectRegions.size(),
                "Effect number");
        }

        void moveTrack(int delta) {
            try {
                int index = trackIndex();
                int to = index + delta;
                if (to < 0 || to >= st.musicTracks.size()) {
                    host.error(delta < 0
                        ? "That music track is already first."
                        : "That music track is already last.");
                    return;
                }
                Collections.swap(st.musicTracks, index, to);
                trackNumber.setText(String.valueOf(to + 1));
                refreshMusicList();
                host.announce("Music track moved to position "
                    + (to + 1) + ".");
            } catch (Exception e) {
                host.error(e.getMessage());
            }
        }

        void moveEffect(int delta) {
            try {
                int index = effectIndex();
                int to = index + delta;
                if (to < 0 || to >= st.effectRegions.size()) {
                    host.error(delta < 0
                        ? "That effect is already first."
                        : "That effect is already last.");
                    return;
                }
                Collections.swap(st.effectRegions, index, to);
                effectNumber.setText(String.valueOf(to + 1));
                refreshEffectList();
                host.announce("Effect moved to position "
                    + (to + 1) + ". Effects run in list order.");
            } catch (Exception e) {
                host.error(e.getMessage());
            }
        }

        void addNoisePreset(int presetIndex) {
            JumboCore.EffectRegion effect = JumboCore.preset(
                JumboCore.PRESET_NAMES[presetIndex]);
            effect.startMs = host.selectionStartMs();
            effect.endMs = host.selectionEndMs();
            st.effectRegions.add(effect);
            refreshEffectList();
            host.announce("Noise reduction added as effect "
                + st.effectRegions.size() + " on the selected "
                + "part. Preview it from the effect list.");
        }

        JumboCore.MusicTrack draftTrack() {
            if (pendingMusicUri == null) {
                throw new IllegalArgumentException(
                    "Choose a music or sound file first.");
            }
            JumboCore.MusicTrack track =
                new JumboCore.MusicTrack();
            track.uri = pendingMusicUri.toString();
            track.name = pendingMusicName;
            track.credit = pendingCredit;
            track.sourceStartMs = musicSourceStart.getMs();
            track.sourceEndMs = musicSourceEnd.getMs();
            if (musicWholeFile.isChecked()) {
                track.timelineStartMs = 0;
                track.timelineEndMs = 0;
            } else {
                track.timelineStartMs = musicRegionStart.getMs();
                track.timelineEndMs = musicRegionEnd.getMs();
            }
            track.volumePercent = num(musicVolume,
                "Music volume percent");
            track.fadeInMs = Math.round(num(musicFadeIn,
                "Music fade in seconds") * 1000);
            track.fadeOutMs = Math.round(num(musicFadeOut,
                "Music fade out seconds") * 1000);
            track.repeat = musicRepeat.isChecked();
            track.duckEnabled = musicDuck.isChecked();
            track.duckPercent = num(duckPercent,
                "Ducking amount percent");
            track.duckThresholdDb = num(duckThreshold,
                "Ducking voice threshold in dB");
            track.duckAttackMs = Math.round(num(duckAttack,
                "Ducking attack milliseconds"));
            track.duckReleaseMs = Math.round(num(duckRelease,
                "Ducking release milliseconds"));
            track.validate(host.durationMs());
            return track;
        }

        JumboCore.EffectRegion draftEffect() {
            JumboCore.EffectRegion e =
                new JumboCore.EffectRegion();
            e.effect = effectSpinner.getSelectedItemPosition();
            if (effectWholeFile.isChecked()) {
                e.startMs = 0;
                e.endMs = 0;
            } else {
                e.startMs = effectRegionStart.getMs();
                e.endMs = effectRegionEnd.getMs();
            }
            e.wetPercent = num(effectWet, "Effect wet percent");
            e.dryPercent = num(effectDry, "Original dry percent");
            e.delayMs = Math.round(num(effectDelay, "Echo delay"));
            e.feedbackPercent = num(effectFeedback,
                "Echo or reverb feedback percent");
            e.repeats = intNum(effectRepeats, "Echo repeat count");
            e.dampingPercent = num(effectDamping,
                "Damping percent");
            e.roomSizePercent = num(effectRoom,
                "Reverb room size percent");
            e.preDelayMs = num(effectPreDelay,
                "Reverb pre-delay");
            e.rateHz = num(effectRate, "Effect rate in Hz");
            e.depthPercent = num(effectDepth, "Depth percent");
            e.drivePercent = num(effectDrive, "Distortion drive percent");
            e.bassDb = num(effectBass, "Bass change in dB");
            e.trebleDb = num(effectTreble, "Treble change in dB");
            e.thresholdDb = num(effectThreshold,
                "Threshold in dB");
            e.ratio = num(effectRatio, "Compressor ratio");
            e.attackMs = num(effectAttack, "Attack milliseconds");
            e.releaseMs = num(effectRelease,
                "Release milliseconds");
            e.makeupDb = num(effectMakeup, "Makeup gain in dB");
            e.strengthPercent = num(effectStrength,
                "Strength percent");
            e.floorPercent = num(effectFloor, "Kept floor percent");
            e.bits = intNum(effectBits, "Bitcrush bits");
            e.widthPercent = num(effectWidth,
                "Stereo width percent");
            e.panPercent = num(effectPan, "Pan percent");
            e.humHz = effectHum.getSelectedItemPosition() == 1
                ? 60 : 50;
            e.tailSpill = effectTail.isChecked();
            e.edgeFadeMs = Math.round(num(effectEdge, "Edge fade"));
            e.validate(host.durationMs());
            return e;
        }

        void fillEffect(JumboCore.EffectRegion e) {
            effectSpinner.setSelection(e.effect);
            if (JumboCore.effectWholeFile(e)) {
                effectWholeFile.setChecked(true);
            } else {
                effectWholeFile.setChecked(false);
                effectRegionStart.setMs(Math.max(0, e.startMs));
                effectRegionEnd.setMs(Math.max(0, e.endMs));
            }
            effectWet.setText(trimNumText(e.wetPercent));
            effectDry.setText(trimNumText(e.dryPercent));
            effectDelay.setText(trimNumText(e.delayMs));
            effectFeedback.setText(
                trimNumText(e.feedbackPercent));
            effectRepeats.setText(String.valueOf(e.repeats));
            effectDamping.setText(trimNumText(e.dampingPercent));
            effectRoom.setText(trimNumText(e.roomSizePercent));
            effectPreDelay.setText(trimNumText(e.preDelayMs));
            effectRate.setText(trimNumText(e.rateHz));
            effectDepth.setText(trimNumText(e.depthPercent));
            effectDrive.setText(trimNumText(e.drivePercent));
            effectBass.setText(trimNumText(e.bassDb));
            effectTreble.setText(trimNumText(e.trebleDb));
            effectThreshold.setText(trimNumText(e.thresholdDb));
            effectRatio.setText(trimNumText(e.ratio));
            effectAttack.setText(trimNumText(e.attackMs));
            effectRelease.setText(trimNumText(e.releaseMs));
            effectMakeup.setText(trimNumText(e.makeupDb));
            effectStrength.setText(
                trimNumText(e.strengthPercent));
            effectFloor.setText(trimNumText(e.floorPercent));
            effectBits.setText(String.valueOf(e.bits));
            effectWidth.setText(trimNumText(e.widthPercent));
            effectPan.setText(trimNumText(e.panPercent));
            effectHum.setSelection(e.humHz == 60 ? 1 : 0);
            effectTail.setChecked(e.tailSpill);
            effectEdge.setText(trimNumText(e.edgeFadeMs));
        }

        void loadTrack(JumboCore.MusicTrack track) {
            pendingMusicUri = Uri.parse(track.uri);
            pendingMusicName = track.name;
            pendingCredit = track.credit;
            musicChosen.setText("Chosen: " + track.name);
            musicSourceStart.setMs(track.sourceStartMs);
            musicSourceEnd.setMs(Math.max(0, track.sourceEndMs));
            musicWholeFile.setChecked(JumboCore.trackWholeFile(track));
            musicRegionStart.setMs(
                Math.max(0, track.timelineStartMs));
            musicRegionEnd.setMs(Math.max(0, track.timelineEndMs));
            musicVolume.setText(
                trimNumText(track.volumePercent));
            musicFadeIn.setText(
                trimNumText(track.fadeInMs / 1000.0));
            musicFadeOut.setText(
                trimNumText(track.fadeOutMs / 1000.0));
            musicRepeat.setChecked(track.repeat);
            musicDuck.setChecked(track.duckEnabled);
            duckPercent.setText(trimNumText(track.duckPercent));
            duckThreshold.setText(
                trimNumText(track.duckThresholdDb));
            duckAttack.setText(
                trimNumText(track.duckAttackMs));
            duckRelease.setText(
                trimNumText(track.duckReleaseMs));
        }

        void refreshMusicList() {
            musicListBox.removeAllViews();
            if (st.musicTracks.isEmpty()) {
                boxLine(act, musicListBox,
                    "No music tracks added yet.");
                return;
            }
            for (int i = 0; i < st.musicTracks.size(); i++) {
                final int index = i;
                final JumboCore.MusicTrack track =
                    st.musicTracks.get(i);
                dynButton(act, musicListBox,
                    track.words(i, st.musicTracks.size()) + "."
                    + " Activate to load it into the form.",
                    new Ui.Action() {
                        public void run() {
                            trackNumber.setText(
                                String.valueOf(index + 1));
                            loadTrack(track);
                            host.announce("Music track "
                                + (index + 1)
                                + " loaded into the form.");
                        }
                    });
                dynButton(act, musicListBox,
                    "Preview music track " + (i + 1) + " region",
                    new Ui.Action() {
                        public void run() {
                            long from = JumboCore.trackWholeFile(track)
                                ? host.selectionStartMs()
                                : track.timelineStartMs;
                            long to = JumboCore.trackWholeFile(track)
                                || track.timelineEndMs <= 0
                                ? host.selectionEndMs()
                                : track.timelineEndMs;
                            host.previewDraft(track, null, false,
                                from, to);
                        }
                    });
            }
        }

        void refreshEffectList() {
            effectListBox.removeAllViews();
            if (st.effectRegions.isEmpty()) {
                boxLine(act, effectListBox,
                    "No effects added yet.");
                return;
            }
            for (int i = 0; i < st.effectRegions.size(); i++) {
                final int index = i;
                final JumboCore.EffectRegion effect =
                    st.effectRegions.get(i);
                dynButton(act, effectListBox,
                    effect.words(i, st.effectRegions.size())
                    + "."
                    + " Activate to load it into the form.",
                    new Ui.Action() {
                        public void run() {
                            effectNumber.setText(
                                String.valueOf(index + 1));
                            fillEffect(effect);
                            host.announce("Effect " + (index + 1)
                                + " loaded into the form.");
                        }
                    });
                dynButton(act, effectListBox,
                    "Preview effect " + (i + 1) + " region",
                    new Ui.Action() {
                        public void run() {
                            long from = JumboCore.effectWholeFile(effect)
                                ? host.selectionStartMs()
                                : effect.startMs;
                            long to = JumboCore.effectWholeFile(effect)
                                || effect.endMs <= 0
                                ? host.selectionEndMs()
                                : effect.endMs;
                            host.previewDraft(null, effect, false,
                                from, to);
                        }
                    });
            }
        }

        double silenceThresholdDb() {
            return num(silenceThreshold, "Silence threshold");
        }

        long silenceGapMs() {
            return Math.round(num(silenceGap,
                "Minimum silence gap") * 1000);
        }

        long silencePadMs() {
            return Math.round(num(silencePad,
                "Keep pad") * 1000);
        }

        boolean silenceEdgesOnly() {
            return silenceMode.getSelectedItemPosition() == 1;
        }

        void setDurations(long durationMs) {
            musicSourceStart.setDuration(durationMs);
            musicSourceEnd.setDuration(durationMs);
            musicRegionStart.setDuration(durationMs);
            musicRegionEnd.setDuration(durationMs);
            autoTime.setDuration(durationMs);
            effectRegionStart.setDuration(durationMs);
            effectRegionEnd.setDuration(durationMs);
        }
    }

    /** Picture timeline form for audio-to-video. */
    private static final class PictureControls {
        final MainActivity act;
        final EditorState st;
        final SoundHost host;
        Uri pendingUri;
        String pendingName = "";
        final TextView chosen;
        final EditText pictureNumber;
        final TimeFields startFields;
        final TimeFields endFields;
        final Spinner movementSpinner;
        final EditText movementPercent;
        final Spinner fitSpinner;
        final LinearLayout listBox;

        PictureControls(final MainActivity act, Ui.Screen screen,
                Filter filter, final EditorState st,
                final SoundHost host,
                final AudioState audioState,
                final Panels panels,
                final Transport transport) {
            this.act = act;
            this.st = st;
            this.host = host;
            filter.heading("Make video from audio and pictures",
                "audio to video picture image movement youtube "
                + "slideshow");
            addMarkerStrip(act, screen, filter, panels, st,
                audioState.markers, transport);
            LinearLayout box = container(screen);
            filter.register(box, "audio video picture image "
                + "movement slideshow youtube");
            boxHint(act, box, "Add one or many pictures. Each "
                + "picture has its own start and end time on the "
                + "audio and its own light movement. Pictures "
                + "must not overlap. Gaps with no picture are "
                + "black unless you extend a picture over them.");
            chosen = boxLine(act, box, "No picture chosen yet.");
            dynButton(act, box, "Choose picture file",
                new Ui.Action() {
                    public void run() {
                        pickPictureFile(act, new UriPick() {
                            public void picked(Uri uri,
                                    String name) {
                                pendingUri = uri;
                                pendingName = name;
                                chosen.setText("Chosen: " + name);
                                host.announce("Picture chosen: "
                                    + name + ". Set start and end "
                                    + "time, then Add picture.");
                            }
                        });
                    }
                });
            pictureNumber = boxField(act, box, st,
                "Picture number for update, copy and move",
                Ui.INPUT_NUMBER, null, "1");
            startFields = new TimeFields(act, box, st,
                "Picture start time", 0);
            endFields = new TimeFields(act, box, st,
                "Picture end time", 0);
            dynButton(act, box,
                "Use selected part as picture time",
                new Ui.Action() {
                    public void run() {
                        startFields.setMs(
                            host.selectionStartMs());
                        endFields.setMs(host.selectionEndMs());
                        host.announce("Picture time set to the "
                            + "selected part.");
                    }
                });
            movementSpinner = boxSpinner(act, box, st,
                "Picture movement", JumboCore.movementNames());
            movementSpinner.setSelection(
                JumboCore.MOVE_ZOOM_IN);
            movementPercent = boxField(act, box, st,
                "Movement amount percent",
                NativeTools.INPUT_DECIMAL,
                "8 is very light. 20 is clearly visible.", "8");
            fitSpinner = boxSpinner(act, box, st,
                "Picture fit in video frame",
                new String[]{
                    "Whole picture, black around it",
                    "Whole picture, blurred background",
                    "Fill frame, crop edges",
                    "Stretch to frame"});
            dynButton(act, box, "Add picture to video timeline",
                new Ui.Action() {
                    public void run() {
                        try {
                            JumboCore.PicturePart part = draft();
                            audioState.pictures.add(part);
                            try {
                                JumboCore.validatePictures(
                                    audioState.pictures,
                                    host.durationMs());
                            } catch (Exception e) {
                                audioState.pictures.remove(part);
                                throw e;
                            }
                            refresh(audioState);
                            host.announce("Picture "
                                + audioState.pictures.size()
                                + " added. " + part.words(0, 1));
                        } catch (Exception e) {
                            host.error(e.getMessage());
                        }
                    }
                });
            dynButton(act, box, "Update picture number",
                new Ui.Action() {
                    public void run() {
                        try {
                            int index = index(audioState);
                            JumboCore.PicturePart old =
                                audioState.pictures.get(index);
                            audioState.pictures.set(index, draft());
                            try {
                                JumboCore.validatePictures(
                                    audioState.pictures,
                                    host.durationMs());
                            } catch (Exception e) {
                                audioState.pictures.set(index, old);
                                throw e;
                            }
                            refresh(audioState);
                            host.announce("Picture "
                                + (index + 1) + " updated.");
                        } catch (Exception e) {
                            host.error(e.getMessage());
                        }
                    }
                });
            dynButton(act, box,
                "Hear audio at picture start time",
                new Ui.Action() {
                    public void run() {
                        try {
                            long start = startFields.getMs();
                            host.previewRegion(start,
                                Math.min(host.durationMs(),
                                    start + 5000));
                        } catch (Exception e) {
                            host.error(e.getMessage());
                        }
                    }
                });
            dynButton(act, box, "Copy picture number",
                new Ui.Action() {
                    public void run() {
                        try {
                            audioState.clipboardPicture =
                                audioState.pictures
                                    .get(index(audioState)).copy();
                            host.announce("Picture copied.");
                        } catch (Exception e) {
                            host.error(e.getMessage());
                        }
                    }
                });
            dynButton(act, box,
                "Paste copied picture at picture number",
                new Ui.Action() {
                    public void run() {
                        try {
                            if (audioState.clipboardPicture
                                    == null) {
                                throw new IllegalArgumentException(
                                    "Copy a picture first.");
                            }
                            int at = Math.max(0, Math.min(
                                audioState.pictures.size(),
                                intNum(pictureNumber,
                                    "Picture number") - 1));
                            audioState.pictures.add(at,
                                audioState.clipboardPicture.copy());
                            refresh(audioState);
                            host.announce("Picture pasted. "
                                + "Check its start and end time "
                                + "do not overlap another "
                                + "picture.");
                        } catch (Exception e) {
                            host.error(e.getMessage());
                        }
                    }
                });
            dynButton(act, box, "Duplicate picture number",
                new Ui.Action() {
                    public void run() {
                        try {
                            int index = index(audioState);
                            audioState.pictures.add(index + 1,
                                audioState.pictures.get(index)
                                    .copy());
                            refresh(audioState);
                            host.announce("Picture duplicated. "
                                + "Change the copy start and end "
                                + "time so pictures do not "
                                + "overlap.");
                        } catch (Exception e) {
                            host.error(e.getMessage());
                        }
                    }
                });
            dynButton(act, box, "Move picture up",
                new Ui.Action() {
                    public void run() {
                        move(audioState, -1);
                    }
                });
            dynButton(act, box, "Move picture down",
                new Ui.Action() {
                    public void run() {
                        move(audioState, 1);
                    }
                });
            dynButton(act, box, "Remove picture number",
                new Ui.Action() {
                    public void run() {
                        try {
                            int index = index(audioState);
                            JumboCore.PicturePart removed =
                                audioState.pictures.remove(index);
                            refresh(audioState);
                            host.announce("Removed picture "
                                + removed.name + ".");
                        } catch (Exception e) {
                            host.error(e.getMessage());
                        }
                    }
                });
            listBox = new LinearLayout(act);
            listBox.setOrientation(LinearLayout.VERTICAL);
            addToBox(act, box, listBox, 6);
            refresh(audioState);
        }

        int index(AudioState audioState) {
            int number = intNum(pictureNumber, "Picture number");
            if (number < 1
                    || number > audioState.pictures.size()) {
                throw new IllegalArgumentException(
                    "Picture number must be between 1 and "
                    + audioState.pictures.size() + ".");
            }
            return number - 1;
        }

        void move(AudioState audioState, int delta) {
            try {
                int index = index(audioState);
                int to = index + delta;
                if (to < 0 || to >= audioState.pictures.size()) {
                    host.error(delta < 0
                        ? "That picture is already first."
                        : "That picture is already last.");
                    return;
                }
                Collections.swap(audioState.pictures, index, to);
                pictureNumber.setText(String.valueOf(to + 1));
                refresh(audioState);
                host.announce("Picture moved to position "
                    + (to + 1) + ". Its times did not change.");
            } catch (Exception e) {
                host.error(e.getMessage());
            }
        }

        JumboCore.PicturePart draft() {
            if (pendingUri == null) {
                throw new IllegalArgumentException(
                    "Choose a picture file first.");
            }
            JumboCore.PicturePart part =
                new JumboCore.PicturePart();
            part.uri = pendingUri.toString();
            part.name = pendingName;
            part.startMs = startFields.getMs();
            part.endMs = endFields.getMs();
            part.movement =
                movementSpinner.getSelectedItemPosition();
            part.movementPercent = num(movementPercent,
                "Movement amount percent");
            part.fit = fitSpinner.getSelectedItemPosition();
            return part;
        }

        void load(JumboCore.PicturePart part) {
            pendingUri = Uri.parse(part.uri);
            pendingName = part.name;
            chosen.setText("Chosen: " + part.name);
            startFields.setMs(part.startMs);
            endFields.setMs(part.endMs);
            movementSpinner.setSelection(part.movement);
            movementPercent.setText(
                trimNumText(part.movementPercent));
            fitSpinner.setSelection(part.fit);
        }

        void refresh(final AudioState audioState) {
            listBox.removeAllViews();
            if (audioState.pictures.isEmpty()) {
                boxLine(act, listBox, "No pictures added yet.");
                return;
            }
            for (int i = 0; i < audioState.pictures.size(); i++) {
                final int index = i;
                final JumboCore.PicturePart part =
                    audioState.pictures.get(i);
                dynButton(act, listBox,
                    part.words(i, audioState.pictures.size())
                    + "."
                    + " Activate to load it into the form.",
                    new Ui.Action() {
                        public void run() {
                            pictureNumber.setText(
                                String.valueOf(index + 1));
                            load(part);
                            host.announce("Picture "
                                + (index + 1)
                                + " loaded into the form.");
                        }
                    });
                dynButton(act, listBox,
                    "Hear audio at picture " + (i + 1) + " start",
                    new Ui.Action() {
                        public void run() {
                            host.previewRegion(part.startMs,
                                Math.min(host.durationMs(),
                                    part.startMs + 5000));
                        }
                    });
            }
        }

        void setDuration(long durationMs) {
            startFields.setDuration(durationMs);
            endFields.setDuration(durationMs);
        }
    }

    // ---------- Jumbo PCM pipeline bridges ----------

    private static JumboDsp.Pcm toJumboPcm(PcmInfo info) {
        return new JumboDsp.Pcm(info.file, info.rate,
            info.channels, info.frames);
    }

    private static PcmInfo fromJumboPcm(JumboDsp.Pcm pcm) {
        PcmInfo info = new PcmInfo();
        info.file = pcm.file;
        info.rate = pcm.rate;
        info.channels = pcm.channels;
        info.frames = pcm.frames;
        return info;
    }

    private static JumboDsp.Progress jumboProgress(
            final EditorState st, final Progress progress) {
        return new JumboDsp.Progress() {
            public void onProgress(int percent) {
                if (progress != null) {
                    progress.onProgress(percent);
                }
            }
            public boolean cancelled() {
                return st != null && st.cancelled;
            }
        };
    }

    private static void checkJumboCancelled(EditorState st)
            throws Exception {
        checkCancelled(st);
    }

    /**
     * Decode each music track to the main sample rate and
     * channel count. Source ranges are cut during decode;
     * JumboDsp.mix repeats that cut inside the region.
     */
    private static List<JumboDsp.Track> decodeMusicTracks(
            MainActivity act, EditorState st,
            List<JumboCore.MusicTrack> tracks, int rate,
            int channels, Progress progress) throws Exception {
        List<JumboDsp.Track> out = new ArrayList<JumboDsp.Track>();
        for (int i = 0; i < tracks.size(); i++) {
            JumboCore.MusicTrack track = tracks.get(i);
            Uri uri = Uri.parse(track.uri);
            double startSec = track.sourceStartMs / 1000.0;
            double endSec = track.sourceEndMs > 0
                ? track.sourceEndMs / 1000.0 : 0;
            PcmInfo decoded = decodeToPcm(act, st, uri,
                Math.round(startSec * 1000000),
                endSec > 0 ? Math.round(endSec * 1000000)
                    : Long.MAX_VALUE / 4, subProgress(progress,
                    i * 100 / Math.max(1, tracks.size()),
                    (i + 1) * 100 / Math.max(1, tracks.size())));
            PcmInfo matched = processResampleChannels(act, st,
                decoded, rate, channels, null);
            if (matched != decoded) decoded.file.delete();
            JumboDsp.Track dspTrack = new JumboDsp.Track();
            dspTrack.settings = track;
            dspTrack.pcm = toJumboPcm(matched);
            out.add(dspTrack);
        }
        return out;
    }

    private static void deleteTrackFiles(
            List<JumboDsp.Track> tracks) {
        if (tracks == null) return;
        for (JumboDsp.Track track : tracks) {
            if (track.pcm != null && track.pcm.file != null) {
                track.pcm.file.delete();
            }
        }
    }

    /**
     * Apply effect regions then music mix to a main PCM whose
     * timeline starts at timelineOffsetMs in the user's file
     * (0 for whole/joined timeline, selection start for a
     * preview). Region times are shifted by that offset.
     */
    private static PcmInfo applySoundDesign(MainActivity act,
            EditorState st, PcmInfo main,
            List<JumboCore.MusicTrack> tracks,
            List<JumboCore.EffectRegion> effects,
            long timelineOffsetMs, Progress progress)
            throws Exception {
        PcmInfo current = main;
        boolean ownCurrent = false;
        if (effects != null && !effects.isEmpty()) {
            List<JumboCore.EffectRegion> shifted =
                new ArrayList<JumboCore.EffectRegion>();
            for (JumboCore.EffectRegion effect : effects) {
                JumboCore.EffectRegion copy = effect.copy();
                if (!JumboCore.effectWholeFile(copy)) {
                    copy.startMs = Math.max(0,
                        copy.startMs - timelineOffsetMs);
                    if (copy.endMs > 0) {
                        copy.endMs = Math.max(copy.startMs + 1,
                            copy.endMs - timelineOffsetMs);
                    }
                }
                shifted.add(copy);
            }
            File outFile = tempFile(act, ".pcm");
            JumboDsp.Pcm result = JumboDsp.applyEffects(
                toJumboPcm(current), outFile, shifted,
                tempDir(act),
                jumboProgress(st,
                    subProgress(progress, 0, 55)));
            if (ownCurrent) current.file.delete();
            current = fromJumboPcm(result);
            ownCurrent = true;
        }
        if (tracks != null && !tracks.isEmpty()) {
            List<JumboCore.MusicTrack> shifted =
                new ArrayList<JumboCore.MusicTrack>();
            for (JumboCore.MusicTrack track : tracks) {
                JumboCore.MusicTrack copy = track.copy();
                if (!JumboCore.trackWholeFile(copy)) {
                    copy.timelineStartMs = Math.max(0,
                        copy.timelineStartMs - timelineOffsetMs);
                    if (copy.timelineEndMs > 0) {
                        copy.timelineEndMs = Math.max(
                            copy.timelineStartMs + 1,
                            copy.timelineEndMs - timelineOffsetMs);
                    }
                }
                for (JumboCore.AutomationPoint point
                        : copy.automation) {
                    point.atMs = Math.max(0,
                        point.atMs - timelineOffsetMs);
                }
                shifted.add(copy);
            }
            List<JumboDsp.Track> decoded = decodeMusicTracks(
                act, st, shifted, current.rate, current.channels,
                subProgress(progress, 55, 75));
            try {
                File outFile = tempFile(act, ".pcm");
                JumboDsp.Pcm result = JumboDsp.mix(
                    toJumboPcm(current), decoded, outFile,
                    jumboProgress(st,
                        subProgress(progress, 75, 100)));
                if (ownCurrent) current.file.delete();
                current = fromJumboPcm(result);
                ownCurrent = true;
            } finally {
                deleteTrackFiles(decoded);
            }
        }
        if (progress != null) progress.onProgress(100);
        return current;
    }

    /** Silence keep-ranges for a PCM, in milliseconds. */
    private static List<long[]> silenceKeepRanges(
            EditorState st, PcmInfo info, double thresholdDb,
            long minGapMs, long padMs, boolean edgesOnly)
            throws Exception {
        int[] peaks = JumboDsp.blockPeaks(toJumboPcm(info),
            null);
        checkJumboCancelled(st);
        return JumboCore.silenceKeepRanges(peaks, 10,
            thresholdDb, minGapMs, padMs, edgesOnly);
    }

    private static PcmInfo applySilenceRanges(MainActivity act,
            EditorState st, PcmInfo info, List<long[]> ranges,
            Progress progress) throws Exception {
        File outFile = tempFile(act, ".pcm");
        JumboDsp.Pcm result = JumboDsp.copyRanges(
            toJumboPcm(info), outFile, ranges,
            jumboProgress(st, progress));
        return fromJumboPcm(result);
    }

    private static String silenceWords(List<long[]> ranges,
            long originalMs) {
        long kept = 0;
        for (long[] range : ranges) kept += range[1] - range[0];
        StringBuilder words = new StringBuilder();
        words.append("Silence analysis: ").append(ranges.size())
            .append(ranges.size() == 1 ? " kept part" : " kept parts")
            .append(", kept ").append(JumboCore.timeWords(kept))
            .append(" of ").append(JumboCore.timeWords(originalMs))
            .append(".");
        int shown = Math.min(ranges.size(), 12);
        for (int i = 0; i < shown; i++) {
            words.append(" Part ").append(i + 1).append(": ")
                .append(JumboCore.timeWords(ranges.get(i)[0]))
                .append(" to ")
                .append(JumboCore.timeWords(ranges.get(i)[1]))
                .append(".");
        }
        if (ranges.size() > shown) {
            words.append(" And ").append(ranges.size() - shown)
                .append(" more parts.");
        }
        return words.toString();
    }

    private static void stopPreviewPlayer(MediaPlayer player) {
        if (player == null) return;
        try { player.stop(); } catch (Exception ignored) {}
        try { player.release(); } catch (Exception ignored) {}
    }

    private static MediaPlayer playPreviewFile(MainActivity act,
            File wavFile, String label,
            final Runnable onDone) throws Exception {
        final MediaPlayer player = new MediaPlayer();
        player.setDataSource(wavFile.getAbsolutePath());
        player.setOnCompletionListener(
            new MediaPlayer.OnCompletionListener() {
                public void onCompletion(MediaPlayer mp) {
                    stopPreviewPlayer(mp);
                    if (onDone != null) onDone.run();
                }
            });
        player.prepare();
        player.start();
        act.announceCurrent(label);
        return player;
    }

    // ================= Audio Editor =================

    private static final class JoinItem {
        Uri uri;
        String name = "";
        double start;
        double end;      // 0 = whole file
        double durationSec;
        long gapBeforeMs;
        long crossfadeMs;
        double volumePercent = 100;
        long fadeInMs;
        long fadeOutMs;
        double speedPercent = 100;
    }

    private static final class AudioState extends EditorState {
        Uri uri;
        String name = "";
        double durationSec;
        boolean hasVideo;
        int generation;
        TextView info;
        EditText startField;
        EditText endField;
        EditText volumeField;
        EditText speedField;
        EditText fadeInField;
        EditText fadeOutField;
        CheckBox normalizeCheck;
        EditText exportSpeedField;
        EditText pitchField;
        CheckBox reverseCheck;
        Spinner silenceSpinner;
        Spinner formatSpinner;
        Spinner bitrateSpinner;
        Spinner sampleRateSpinner;
        Spinner channelsSpinner;
        EditText splitField;
        Uri backgroundUri;
        String backgroundName = "";
        TextView backgroundInfo;
        EditText backgroundVolumeField;
        EditText backgroundOffsetField;
        CheckBox backgroundRepeatCheck;
        EditText duckField;
        final List<JoinItem> joinItems = new ArrayList<JoinItem>();
        TextView joinCount;
        LinearLayout joinBox;
        EditText titleField;
        EditText artistField;
        EditText albumField;
        TextView levelsInfo;
        MediaPlayer player;
        Uri playerUri;
        boolean playerPrepared;
        boolean paused;
        boolean loopSelection;
        long playEndMs;
        MediaPlayer previewPlayer;
        int playGeneration;
        final Handler handler = new Handler(Looper.getMainLooper());
        Runnable stopCheck;
        // Jumbo state
        final JumboCore.Markers markers = new JumboCore.Markers(0);
        MarkerControls markerControls;
        SoundDesignControls soundControls;
        PictureControls pictureControls;
        String inputCodec = "";
        int inputBitrateKbps;
        int inputSampleRate;
        int inputChannels;
        boolean qualityConfirmPending;
        final List<JumboCore.PicturePart> pictures =
            new ArrayList<JumboCore.PicturePart>();
        JumboCore.PicturePart clipboardPicture;
        JoinItem clipboardPart;
        EditText partNumber;
        EditText partDestination;
        TimeFields partStart;
        TimeFields partEnd;
        EditText partGap;
        EditText partCrossfade;
        EditText partVolume;
        EditText partFadeIn;
        EditText partFadeOut;
        EditText partSpeed;
        Spinner pictureSizeSpinner;
        Spinner pictureFpsSpinner;
        Spinner pictureVideoBitrateSpinner;
        Spinner pictureAudioBitrateSpinner;
        Spinner pictureGapSpinner;
        TextView conversionInfo;
    }

    public static Ui.Screen audioEditor(final MainActivity act) {
        return audioEditor(act, null);
    }

    /** Open the audio interface with a file already loaded
     *  (Share / Open with, edit only a video's sound). */
    public static Ui.Screen audioEditorWith(final MainActivity act,
            final Uri initial) {
        return audioEditor(act, initial);
    }

    private static Ui.Screen audioEditor(final MainActivity act,
            final Uri initial) {
        final AudioState st = new AudioState();
        final Ui.Screen screen =
            new Ui.Screen(act, "BCW Jumbo Media Editor, Audio");
        st.screen = screen;
        final Filter filter = new Filter(screen);
        NativeTools.backButton(screen);
        screen.hint("BCW Jumbo Media Editor, audio. Your "
            + "file stays at the top. Below it, feature tiles "
            + "sit three in each row under their categories. "
            + "Double tap a tile to open only that feature, "
            + "with its preview and only its controls. "
            + JumboCore.AUDIO_INPUT_WORDS + " "
            + JumboCore.AUDIO_OUTPUT_WORDS);
        screen.placeStatus();
        final Transport transport = audioTransport(act, st);
        screen.subheading("Your audio file");
        fbtn(filter, "Pick an audio file", "open load choose",
            new Ui.Action() {
                public void run() {
                    pickJumbo(act, new String[]{"audio/*", "video/*"},
                        new MainActivity.UriCallback() {
                            public void run(Uri uri) {
                                if (uri != null) {
                                    loadAudio(act, st, uri);
                                }
                            }
                        });
                }
            });
        st.info = fline(filter, "No audio file loaded.",
            "file name duration information");
        final Panels panels = new Panels(act, screen, st,
            st.markers, new Ui.Action() {
                public void run() { playAudio(act, st); }
            }, new Ui.Action() {
                public void run() {
                    st.markers.resetStart();
                    st.markers.resetEnd();
                    transport.selectionChanged(
                        st.markers.startMs, st.markers.endMs);
                    if (st.markerControls != null) {
                        st.markerControls.refresh();
                    }
                    screen.announce("Markers reset. The "
                        + "whole file is selected again.");
                }
            }, "Search audio features");

        panels.begin("Edit", "Trim",
            "cut keep delete copy paste markers start end");
        filter.heading("Trim", "cut keep delete copy paste");
        fhint(filter, "Set start and end with the separate "
            + "hours, minutes, seconds and milliseconds "
            + "boxes, or lock markers while listening below. "
            + "Then keep, delete, copy or paste the selected "
            + "part.", "trim markers");
        st.startField = screenTimeField(act, screen, filter,
            st, "Trim start time", "Trim start, seconds", 0,
            null, "cut begin from", false);
        st.endField = screenTimeField(act, screen, filter,
            st, "Trim end time", "Trim end, seconds", 0,
            null, "cut finish to", false);
        fbtn(filter, "Play selected part", "listen hear preview",
            new Ui.Action() {
                public void run() { playAudio(act, st); }
            });
        fbtn(filter, "Stop playback", "pause halt",
            new Ui.Action() {
                public void run() {
                    if (st.player == null) {
                        screen.info("Nothing is playing.");
                    } else {
                        stopAudio(st);
                        screen.announce("Stopped.");
                    }
                }
            });
        st.speedField = regField(st, ffld(filter,
            "Playback speed, percent", NativeTools.INPUT_DECIMAL,
            "50 to 200. 100 is normal speed. Playback only; "
            + "export speed is in the Speed and pitch feature.",
            "listen fast slow preview"));
        st.speedField.setText("100");
        st.markerControls = new MarkerControls(act, screen,
            filter, st, st.markers, transport);
        // Related actions row inside Trim (AudioLab-style):
        // keep, delete, copy, paste, loop, all on the
        // selected part, without leaving this feature.
        filter.heading("Trim actions on selected part",
            "keep delete cut copy paste loop");
        fbtn(filter, "Keep selected part only and export it",
            "trim keep export selected",
            new Ui.Action() {
                public void run() {
                    exportAudioWithSettings(act, st, -1);
                }
            });
        fbtn(filter,
            "Delete selected part and export the rest",
            "cut delete middle join rest",
            new Ui.Action() {
                public void run() { exportAudioCut(act, st); }
            });
        fbtn(filter, "Copy selected part",
            "copy selected part clipboard",
            new Ui.Action() {
                public void run() {
                    try {
                        double[] sel = audioSelection(st);
                        JoinItem item = new JoinItem();
                        item.uri = st.uri;
                        item.name = st.name;
                        item.start = sel[0];
                        item.end = sel[1];
                        item.durationSec = st.durationSec;
                        st.clipboardPart = item;
                        screen.ok("Selected part copied, from "
                            + fmtSec(sel[0]) + " to "
                            + fmtSec(sel[1]) + " seconds. "
                            + "Paste it into the Merge list "
                            + "here, or at any position in "
                            + "the Timeline feature.");
                    } catch (IllegalArgumentException e) {
                        screen.err(e.getMessage());
                    }
                }
            });
        fbtn(filter, "Paste copied part into Merge list",
            "paste copied part merge join",
            new Ui.Action() {
                public void run() {
                    if (st.clipboardPart == null) {
                        screen.err("Copy a selected part "
                            + "first.");
                        return;
                    }
                    st.joinItems.add(
                        copyJoin(st.clipboardPart));
                    renderJoinList(act, st);
                    screen.ok("Copied part pasted into the "
                        + "Merge list at position "
                        + st.joinItems.size() + " of "
                        + st.joinItems.size() + ". Open the "
                        + "Merge feature to order the parts "
                        + "and export them together.");
                }
            });
        fbtn(filter, "Loop selected part",
            "loop repeat listen preview",
            new Ui.Action() {
                public void run() {
                    transport.playRange(st.markers.startMs,
                        st.markers.endMs, true);
                }
            });

        panels.begin("Sound", "Volume and fades",
            "volume loud quiet gain fade normalize level");
        filter.heading("Volume, fades and normalize",
            "loud quiet gain fade normalize level");
        addMarkerStrip(act, screen, filter, panels, st,
            st.markers, transport);
        st.volumeField = regField(st, ffld(filter,
            "Volume, percent", NativeTools.INPUT_DECIMAL,
            "0 to 200. 100 is the original volume. Playback "
            + "is at most full volume.",
            "loud quiet gain"));
        st.volumeField.setText("100");
        st.fadeInField = screenTimeField(act, screen, filter,
            st, "Fade in time", "Fade in, seconds", 0,
            "Zero is no fade. The sound rises slowly at the "
            + "start.", "fade start rise", true);
        st.fadeOutField = screenTimeField(act, screen, filter,
            st, "Fade out time", "Fade out, seconds", 0,
            "Zero is no fade. The sound falls slowly at the "
            + "end.", "fade end fall", true);
        st.normalizeCheck = regCheck(st, fchk(filter,
            "Normalize volume, make the loudest part full",
            false, "loud level peak automatic"));

        panels.begin("Sound", "Speed and pitch",
            "speed fast slow pitch voice reverse backwards");
        filter.heading("Speed, pitch and reverse",
            "fast slow voice pitch reverse backwards");
        addMarkerStrip(act, screen, filter, panels, st,
            st.markers, transport);
        st.exportSpeedField = regField(st, ffld(filter,
            "Export speed, percent", NativeTools.INPUT_DECIMAL,
            "50 to 200. 100 is normal. The voice pitch stays "
            + "the same; only the length changes.",
            "fast slow tempo length"));
        st.exportSpeedField.setText("100");
        st.pitchField = regField(st, ffld(filter,
            "Pitch change, semitones", NativeTools.INPUT_DECIMAL,
            "Minus 12 to 12. 0 is the original voice. "
            + "12 is one octave higher, minus 12 one octave "
            + "lower. Length stays the same.",
            "voice high low tone"));
        st.pitchField.setText("0");
        st.reverseCheck = regCheck(st, fchk(filter,
            "Reverse the sound, play it backwards", false,
            "backwards upside down"));
        panels.begin("Sound", "Silence and noise",
            "silence remove skip quiet gaps noise");
        filter.heading("Silence removal on export",
            "silence quiet gaps");
        st.silenceSpinner = regSpin(st, "Silence removal",
            fspin(filter, "Silence removal", new String[]{
                "No silence removal",
                "Trim silence at start and end",
                "Remove long silence inside too"},
                "quiet gaps pauses trim"));
        fhint(filter, "Silence removal keeps a short quiet "
            + "moment at each kept edge so words are not cut.",
            "silence quiet");

        panels.begin("Edit", "Split",
            "split divide two parts point");
        filter.heading("Split into two files",
            "split divide two parts");
        addMarkerStrip(act, screen, filter, panels, st,
            st.markers, transport);
        st.splitField = screenTimeField(act, screen, filter,
            st, "Split point time", "Split point, seconds", 0,
            "The file is exported as two files, before and "
            + "after this time. Volume and fades apply; "
            + "speed, pitch and reverse do not.",
            "split divide two parts", false);
        fbtn(filter, "Use playhead time as split point",
            "split playhead marker time",
            new Ui.Action() {
                public void run() {
                    st.markers.setPlayhead(
                        transport.positionMs());
                    st.splitField.setText(String.format(
                        Locale.ENGLISH, "%.3f",
                        st.markers.playheadMs / 1000.0));
                    panels.refreshMarkerLines();
                    screen.announce("Split point set to the "
                        + "playhead at " + JumboCore.timeWords(
                            st.markers.playheadMs) + ".");
                }
            });
        fbtn(filter, "Split into two files at split point",
            "split divide two parts",
            new Ui.Action() {
                public void run() { exportAudioSplit(act, st); }
            });
        panels.begin("Edit", "Merge",
            "merge join combine many files order parts");
        filter.heading("Merge: choose parts in order",
            "merge join combine order");
        fhint(filter, "Add as many parts or whole files as "
            + "you need, in the order they should play. Move "
            + "each part up or down in the list, then export "
            + "them together. Format and quality settings "
            + "are in the Convert feature; gap, crossfade, "
            + "volume and fade for each part are in the "
            + "Timeline feature.", "merge order settings");
        addMarkerStrip(act, screen, filter, panels, st,
            st.markers, transport);
        fbtn(filter, "Add selected part to Merge list",
            "join merge add part",
            new Ui.Action() {
                public void run() { addJoinSelected(act, st); }
            });
        fbtn(filter, "Add another audio file to Merge list",
            "join merge add file combine",
            new Ui.Action() {
                public void run() {
                    pickJumbo(act, new String[]{"audio/*", "video/*"},
                        new MainActivity.UriCallback() {
                            public void run(Uri uri) {
                                if (uri != null) {
                                    addJoinFile(act, st, uri);
                                }
                            }
                        });
                }
            });
        st.joinCount = fline(filter, "Merge list, total 0 items",
            "join merge list count");
        st.joinBox = container(screen);
        filter.register(st.joinBox, "join list items delete move");
        fbtn(filter, "Export merged audio in this order",
            "join merge combine export",
            new Ui.Action() {
                public void run() { exportAudioJoined(act, st); }
            });
        fbtn(filter, "Open Convert feature for merge settings",
            "merge settings format quality convert",
            new Ui.Action() {
                public void run() {
                    panels.openByName("Convert and export");
                }
            });
        panels.begin("Edit", "Timeline",
            "timeline parts insert copy paste move gap crossfade");
        addAudioTimelineControls(act, screen, filter, st,
            panels, transport);

        panels.begin("Sound", "Mix",
            "mix background music sound ducking overlay",
            new Ui.Action() {
                public void run() {
                    previewAudioDraft(act, st, null, null,
                        false, st.markers.startMs,
                        st.markers.endMs);
                }
            });
        filter.heading("Mix: background sound",
            "background music mix overlay duck lower");
        fbtn(filter, "Pick background sound file",
            "background music choose",
            new Ui.Action() {
                public void run() {
                    pickJumbo(act, new String[]{"audio/*", "video/*"},
                        new MainActivity.UriCallback() {
                            public void run(Uri uri) {
                                if (uri != null) {
                                    st.backgroundUri = uri;
                                    st.backgroundName =
                                        displayName(act, uri);
                                    st.backgroundInfo.setText(
                                        "Background sound: "
                                        + st.backgroundName);
                                    screen.ok("Background sound "
                                        + "chosen: "
                                        + st.backgroundName);
                                }
                            }
                        });
                }
            });
        st.backgroundInfo = fline(filter,
            "No background sound chosen.",
            "background music file");
        st.backgroundVolumeField = regField(st, ffld(filter,
            "Background volume, percent",
            NativeTools.INPUT_DECIMAL,
            "0 to 200. 30 is a quiet background under speech.",
            "background music loud quiet"));
        st.backgroundVolumeField.setText("30");
        st.backgroundOffsetField = screenTimeField(act, screen,
            filter, st, "Background starts at time",
            "Background starts at, seconds", 0, null,
            "background music delay offset", false);
        st.backgroundRepeatCheck = regCheck(st, fchk(filter,
            "Repeat background sound to fill the whole file",
            true, "background music loop repeat"));
        st.duckField = regField(st, ffld(filter,
            "Lower background while main sound is loud, percent",
            NativeTools.INPUT_DECIMAL,
            "0 is off. 50 makes the background half as loud "
            + "while speech is loud, then it rises again.",
            "duck background lower speech"));
        st.duckField.setText("0");
        fbtn(filter, "Export with background sound mixed in",
            "mix background music overlay export",
            new Ui.Action() {
                public void run() { exportAudioMix(act, st); }
            });
        st.soundControls = new SoundDesignControls(act, screen,
            filter, st, audioSoundHost(act, st), panels,
            st.markers, transport);
        // SoundDesign ends in Silence and noise; its export
        // buttons belong there, then Mix reopens for the
        // Jumbo export that applies music and effects.
        fbtn(filter, "Analyze silence in selected part",
            "silence analyze gaps quiet",
            new Ui.Action() {
                public void run() { analyzeSilenceAudio(act, st); }
            });
        fbtn(filter,
            "Export selected part with silence removed",
            "silence remove skip export",
            new Ui.Action() {
                public void run() {
                    exportAudioSilenceRemoved(act, st);
                }
            });
        panels.begin("Sound", "Mix",
            "mix background music sound ducking overlay");
        filter.heading("Mix export",
            "jumbo music effects export");
        fbtn(filter,
            "Export Jumbo timeline, music and effects",
            "jumbo timeline music effects ducking export",
            new Ui.Action() {
                public void run() { exportAudioJumbo(act, st); }
            });
        fbtn(filter, "Stop preview",
            "preview stop halt",
            new Ui.Action() {
                public void run() {
                    stopPreviewPlayer(st.previewPlayer);
                    st.previewPlayer = null;
                    screen.announce("Preview stopped.");
                }
            });
        panels.begin("Make and save", "Audio to video",
            "audio video picture youtube make");
        st.pictureControls = new PictureControls(act, screen,
            filter, st, audioSoundHost(act, st), st, panels,
            transport);
        addAudioToVideoControls(act, screen, filter, st);

        panels.begin("Make and save", "Convert and export",
            "convert export format quality bitrate sample rate");
        filter.heading("Convert and export",
            "convert export format m4a wav ogg opus aac amr "
            + "bitrate sample rate channels mono stereo quality");
        addMarkerStrip(act, screen, filter, panels, st,
            st.markers, transport);
        st.formatSpinner = regSpin(st, "Export format",
            fspin(filter, "Export format", new String[]{
                "M4A, AAC sound, small file",
                "WAV, large file, best quality",
                "OGG Opus, small file, Android 10 and newer",
                "AAC, raw AAC sound file",
                "AMR-NB, voice only, mono 8000 sample rate",
                "AMR-WB, voice only, mono 16000 sample rate"},
                "convert format type"));
        st.bitrateSpinner = regSpin(st, "Sound quality, bitrate",
            fspin(filter, "Sound quality, bitrate", new String[]{
                "64 kbps, smallest", "96 kbps", "128 kbps",
                "192 kbps", "256 kbps", "320 kbps, best"},
                "bitrate quality size"));
        st.bitrateSpinner.setSelection(2);
        st.sampleRateSpinner = regSpin(st, "Sample rate",
            fspin(filter, "Sample rate", new String[]{
                "Original sample rate", "48000", "44100",
                "32000", "24000", "16000"},
                "sample rate convert"));
        st.channelsSpinner = regSpin(st, "Channels",
            fspin(filter, "Channels", new String[]{
                "Original channels", "Mono, one channel",
                "Stereo, two channels"},
                "mono stereo channels convert"));
        fhint(filter, JumboCore.AUDIO_OUTPUT_WORDS
            + " MP3 export is not offered because Android "
            + "phones have no MP3 encoder and no MP3 encoder "
            + "is bundled. AMR is for voice only and will "
            + "sound poor for music. WAV files are large, "
            + "about 10 MB for each minute of stereo sound.",
            "mp3 convert format aac amr");
        st.conversionInfo = fline(filter,
            "Conversion details will appear after a file loads.",
            "conversion input output quality codec bitrate");
        fbtn(filter, "Hear conversion details and quality warning",
            "conversion quality warning input output codec",
            new Ui.Action() {
                public void run() {
                    try {
                        String words = audioConversionWords(st);
                        st.conversionInfo.setText(words);
                        screen.announce(words);
                    } catch (IllegalArgumentException e) {
                        screen.err(e.getMessage());
                    }
                }
            });
        fbtn(filter, "Export trimmed audio with settings above",
            "export save convert settings",
            new Ui.Action() {
                public void run() {
                    exportAudioWithSettings(act, st, -1);
                }
            });
        fbtn(filter, "Export trimmed audio as WAV",
            "export save wav",
            new Ui.Action() {
                public void run() {
                    exportAudioWithSettings(act, st, 1);
                }
            });
        fhint(filter, "M4A fast copy is only for AAC audio in "
            + "an M4A or MP4 file. It copies without "
            + "re-encoding, so it is fast and keeps quality, "
            + "and the settings above do not apply to it. "
            + "Warning: fast copy can only start at a packet "
            + "boundary, so the start may be a little before "
            + "your exact marker. Re-encoding exports cut "
            + "exactly at your markers.",
            "fast copy m4a exact cut keyframe");
        fbtn(filter, "Export trimmed audio as M4A (fast copy)",
            "export save m4a fast copy",
            new Ui.Action() {
                public void run() { exportAudioM4a(act, st); }
            });
        fbtn(filter, "Cancel export", "stop cancel",
            new Ui.Action() {
                public void run() { cancelExport(st); }
            });
        st.shareBtn = fbtn(filter, "Share last exported file",
            "share send", new Ui.Action() {
                public void run() { shareLast(act, st); }
            });
        fbtn(filter, "Hide processing and use rest of app",
            "hide background processing notification",
            new Ui.Action() {
                public void run() { hideProcessing(act, st); }
            });

        panels.begin("Make and save", "Levels and tags",
            "levels loud peak tags title artist album");
        filter.heading("Sound levels and tags",
            "levels waveform loud peak tags title artist album");
        addMarkerStrip(act, screen, filter, panels, st,
            st.markers, transport);
        fbtn(filter, "Hear sound levels of selected part",
            "levels waveform loud peak decibels silence",
            new Ui.Action() {
                public void run() { analyzeAudio(act, st); }
            });
        st.levelsInfo = fline(filter, "Sound levels not checked yet.",
            "levels loud peak");
        st.titleField = regField(st, ffld(filter, "Title tag",
            Ui.INPUT_TEXT, null, "tags title name metadata"));
        st.artistField = regField(st, ffld(filter, "Artist tag",
            Ui.INPUT_TEXT, null, "tags artist singer metadata"));
        st.albumField = regField(st, ffld(filter, "Album tag",
            Ui.INPUT_TEXT, null, "tags album metadata"));
        fhint(filter, "Tags are written into WAV and M4A "
            + "exports. They are not written by fast copy.",
            "tags metadata");
        panels.begin("Make and save", "Project",
            "project save open undo settings");
        filter.heading("Project and undo",
            "project save open undo settings");
        fbtn(filter, "Undo, back to settings before last action",
            "undo restore settings",
            new Ui.Action() {
                public void run() { undoSettings(st); }
            });
        fbtn(filter, "Save audio project", "project save settings",
            new Ui.Action() {
                public void run() { saveAudioProject(act, st); }
            });
        fbtn(filter, "Open saved audio project",
            "project open load settings",
            new Ui.Action() {
                public void run() { openAudioProject(act, st); }
            });
        fbtn(filter, "Delete saved audio project",
            "project delete remove",
            new Ui.Action() {
                public void run() {
                    ApiClient.putPref(act, AUDIO_PROJECT_KEY, "");
                    screen.ok("Saved audio project deleted.");
                }
            });
        NativeTools.backButton(screen);
        panels.finish();
        screen.onHide = new Runnable() {
            public void run() {
                // Leaving stops sound only. Export keeps
                // running in background processing.
                stopAudio(st);
                stopPreviewPlayer(st.previewPlayer);
                st.previewPlayer = null;
            }
        };
        renderJoinList(act, st);
        if (initial != null) {
            screen.root.post(new Runnable() {
                public void run() { loadAudio(act, st, initial); }
            });
        }
        return screen;
    }

    private static void loadAudio(final MainActivity act,
            final AudioState st, final Uri uri) {
        stopAudio(st);
        final int gen = ++st.generation;
        st.uri = uri;
        st.name = displayName(act, uri);
        st.durationSec = 0;
        st.info.setText("Loading " + st.name);
        st.screen.info("Loading " + st.name + ", please wait");
        new Thread(new Runnable() {
            public void run() {
                String infoText = null;
                String error = null;
                double duration = 0;
                String tagTitle = "";
                String tagArtist = "";
                String tagAlbum = "";
                boolean videoTrack = false;
                String inCodec = "";
                int inBitrate = 0;
                int inRate = 0;
                int inChannels = 0;
                MediaMetadataRetriever retriever =
                    new MediaMetadataRetriever();
                try {
                    retriever.setDataSource(act, uri);
                    String dur = retriever.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_DURATION);
                    if (dur != null) duration = Long.parseLong(dur) / 1000.0;
                    String t = retriever.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_TITLE);
                    if (t != null) tagTitle = t;
                    String a = retriever.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_ARTIST);
                    if (a != null) tagArtist = a;
                    String al = retriever.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_ALBUM);
                    if (al != null) tagAlbum = al;
                    String br = retriever.extractMetadata(
                        MediaMetadataRetriever
                            .METADATA_KEY_BITRATE);
                    if (br != null) {
                        try {
                            inBitrate = (int) Math.round(
                                Long.parseLong(br) / 1000.0);
                        } catch (Exception ignored) {}
                    }
                } catch (Exception ignored) {
                } finally {
                    try { retriever.release(); } catch (Exception ignored) {}
                }
                ExtractorHandle h = null;
                try {
                    h = openExtractor(act, uri);
                    videoTrack = findTrack(h.extractor, "video/") >= 0;
                    int track = findTrack(h.extractor, "audio/");
                    if (track < 0) {
                        error = "No audio was found in that file. "
                            + "Pick an audio file, for example MP3, "
                            + "M4A, WAV, AAC or OGG.";
                    } else {
                        MediaFormat f = h.extractor.getTrackFormat(track);
                        if (duration <= 0) {
                            duration = formatDurationUs(f) / 1000000.0;
                        }
                        String mime = f.getString(MediaFormat.KEY_MIME);
                        inCodec = mime == null ? "" : mime;
                        if (f.containsKey(MediaFormat.KEY_BIT_RATE)) {
                            inBitrate = (int) Math.round(
                                f.getInteger(MediaFormat.KEY_BIT_RATE)
                                    / 1000.0);
                        }
                        int channels = f.containsKey(
                            MediaFormat.KEY_CHANNEL_COUNT)
                            ? f.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 0;
                        int rate = f.containsKey(MediaFormat.KEY_SAMPLE_RATE)
                            ? f.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 0;
                        inChannels = channels;
                        inRate = rate;
                        StringBuilder sb = new StringBuilder(st.name);
                        if (duration > 0) {
                            sb.append(", ").append(durationWords(duration));
                        } else {
                            sb.append(", duration not known");
                        }
                        sb.append(", ").append(codecWords(mime));
                        if (channels > 0) {
                            sb.append(", total ").append(channels)
                                .append(channels == 1
                                    ? " channel" : " channels");
                        }
                        if (rate > 0) {
                            sb.append(", sample rate ").append(rate);
                        }
                        if (videoTrack) {
                            sb.append(", video file, editing "
                                + "only its sound");
                        }
                        infoText = sb.toString();
                    }
                } catch (Exception e) {
                    error = "This audio file could not be read. "
                        + "Try MP3, M4A, WAV, AAC or OGG.";
                } finally {
                    if (h != null) h.close();
                }
                final String info = infoText;
                final String err = error;
                final double dur = duration;
                final boolean hasVideo = videoTrack;
                final String fTitle = tagTitle;
                final String fArtist = tagArtist;
                final String fAlbum = tagAlbum;
                final String fCodec = inCodec;
                final int fBitrate = inBitrate;
                final int fRate = inRate;
                final int fChannels = inChannels;
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (act.isFinishing() || gen != st.generation) {
                            return;
                        }
                        if (err != null) {
                            st.uri = null;
                            st.info.setText("No audio file loaded.");
                            st.screen.err(err);
                            return;
                        }
                        st.durationSec = dur;
                        st.hasVideo = hasVideo;
                        st.inputCodec = fCodec;
                        st.inputBitrateKbps = fBitrate;
                        st.inputSampleRate = fRate;
                        st.inputChannels = fChannels;
                        st.qualityConfirmPending = false;
                        st.info.setText(info);
                        if (!fTitle.isEmpty()
                                && st.titleField.getText()
                                    .toString().trim().isEmpty()) {
                            st.titleField.setText(fTitle);
                        }
                        if (!fArtist.isEmpty()
                                && st.artistField.getText()
                                    .toString().trim().isEmpty()) {
                            st.artistField.setText(fArtist);
                        }
                        if (!fAlbum.isEmpty()
                                && st.albumField.getText()
                                    .toString().trim().isEmpty()) {
                            st.albumField.setText(fAlbum);
                        }
                        if (st.preserveTrimOnce) {
                            st.preserveTrimOnce = false;
                            try {
                                double keepStart = fieldNum(
                                    st.startField, "Trim start");
                                double keepEnd = fieldNum(
                                    st.endField, "Trim end");
                                st.markers.setDuration(
                                    Math.round(dur * 1000), true);
                                st.markers.setStart(Math.round(
                                    keepStart * 1000));
                                st.markers.setEnd(Math.round(
                                    keepEnd * 1000));
                            } catch (Exception ignored) {
                                st.markers.setDuration(
                                    Math.round(dur * 1000), true);
                            }
                        } else {
                            st.startField.setText("0");
                            if (dur > 0) {
                                st.endField.setText(String.format(
                                    Locale.ENGLISH, "%.3f", dur));
                            }
                            st.markers.setDuration(
                                Math.round(dur * 1000), true);
                        }
                        if (st.markerControls != null) {
                            st.markerControls.refresh();
                        }
                        if (st.soundControls != null) {
                            st.soundControls.setDurations(
                                Math.round(dur * 1000));
                        }
                        if (st.pictureControls != null) {
                            st.pictureControls.setDuration(
                                Math.round(dur * 1000));
                        }
                        refreshTimeFieldShapes(st,
                            Math.round(dur * 1000));
                        if (st.conversionInfo != null) {
                            try {
                                st.conversionInfo.setText(
                                    audioConversionWords(st));
                            } catch (Exception ignored) {}
                        }
                        st.screen.ok("Audio loaded. " + info
                            + ". It is at the top of the screen. "
                            + "Open a feature tile below it, for "
                            + "example Trim, Merge, Mix or "
                            + "Convert and export.");
                    }
                });
            }
        }, "bcw-audio-load").start();
    }

    /** Selection + volume + speed from the fields, or plain error. */
    private static double[] audioSelection(AudioState st)
            throws IllegalArgumentException {
        if (st.uri == null) {
            throw new IllegalArgumentException(
                "Pick an audio file first.");
        }
        double start = fieldNum(st.startField, "Trim start, seconds");
        double end = fieldNum(st.endField, "Trim end, seconds");
        end = validateSelection(start, end, st.durationSec);
        // Locked markers are authoritative. If the old seconds
        // boxes were typed by hand, adopt them into the markers
        // first; either way return millisecond precision.
        long startMs = Math.round(start * 1000);
        long endMs = Math.round(end * 1000);
        if (st.durationSec > 0) {
            st.markers.durationMs =
                Math.round(st.durationSec * 1000);
        }
        if (startMs != st.markers.startMs
                || endMs != st.markers.endMs) {
            if (endMs > st.markers.startMs) {
                st.markers.setEnd(endMs);
            }
            st.markers.setStart(startMs);
            if (endMs > st.markers.startMs) {
                st.markers.setEnd(endMs);
            }
            if (st.markerControls != null) {
                st.markerControls.refresh();
            }
        }
        start = st.markers.startMs / 1000.0;
        end = st.markers.endMs / 1000.0;
        double volume = fieldNum(st.volumeField, "Volume, percent");
        if (volume < 0 || volume > 200) {
            throw new IllegalArgumentException(
                "Volume must be from 0 to 200 percent.");
        }
        double speed = fieldNum(st.speedField, "Playback speed, percent");
        if (speed < 50 || speed > 200) {
            throw new IllegalArgumentException(
                "Playback speed must be from 50 to 200 percent.");
        }
        return new double[]{start, end, volume, speed};
    }

    private static void stopAudio(AudioState st) {
        st.playGeneration++;
        if (st.stopCheck != null) {
            st.handler.removeCallbacks(st.stopCheck);
            st.stopCheck = null;
        }
        if (st.player != null) {
            try {
                st.markers.setPlayhead(
                    st.player.getCurrentPosition());
            } catch (Exception ignored) {}
            try { st.player.stop(); } catch (Exception ignored) {}
            try { st.player.release(); } catch (Exception ignored) {}
            st.player = null;
        }
        st.playerUri = null;
        st.playerPrepared = false;
        st.paused = false;
        st.loopSelection = false;
        if (st.markerControls != null) {
            st.markerControls.refresh();
        }
    }

    private static void playAudio(final MainActivity act,
            final AudioState st) {
        try {
            double[] sel = audioSelection(st);
            playAudioRange(act, st, Math.round(sel[0] * 1000),
                Math.round(sel[1] * 1000), false);
        } catch (IllegalArgumentException e) {
            st.screen.err(e.getMessage());
        }
    }

    private static Transport audioTransport(
            final MainActivity act, final AudioState st) {
        return new Transport() {
            public long durationMs() {
                return Math.round(st.durationSec * 1000);
            }
            public long positionMs() {
                if (st.player != null && st.playerPrepared) {
                    try {
                        return st.player.getCurrentPosition();
                    } catch (Exception ignored) {}
                }
                return st.markers.playheadMs;
            }
            public boolean playing() {
                if (st.player == null || !st.playerPrepared) {
                    return false;
                }
                try { return st.player.isPlaying(); }
                catch (Exception e) { return false; }
            }
            public void playRange(long startMs, long endMs,
                    boolean loop) {
                playAudioRange(act, st, startMs, endMs, loop);
            }
            public void pause() {
                if (st.player != null && st.playerPrepared) {
                    try {
                        st.player.pause();
                        st.paused = true;
                        st.markers.setPlayhead(
                            st.player.getCurrentPosition());
                        st.screen.announce("Paused at "
                            + JumboCore.timeWords(
                                st.markers.playheadMs) + ".");
                    } catch (Exception e) {
                        st.screen.err("Playback could not pause.");
                    }
                } else {
                    st.screen.info("Nothing is playing.");
                }
                if (st.markerControls != null) {
                    st.markerControls.refresh();
                }
            }
            public void resume() {
                if (st.player != null && st.playerPrepared
                        && st.paused) {
                    try {
                        st.player.start();
                        st.paused = false;
                        st.screen.announce("Resumed at "
                            + JumboCore.timeWords(
                                st.markers.playheadMs) + ".");
                    } catch (Exception e) {
                        st.screen.err("Playback could not resume.");
                    }
                } else {
                    playAudioRange(act, st,
                        st.markers.playheadMs, st.markers.endMs,
                        false);
                }
            }
            public void stop() {
                stopAudio(st);
                st.screen.announce("Stopped. Playhead stays at "
                    + JumboCore.timeWords(st.markers.playheadMs)
                    + ".");
            }
            public void seek(long ms) {
                long target = JumboCore.clampMs(ms,
                    durationMs());
                st.markers.setPlayhead(target);
                if (st.player != null && st.playerPrepared) {
                    try {
                        st.player.seekTo((int) target);
                    } catch (Exception ignored) {}
                }
                if (st.markerControls != null) {
                    st.markerControls.refresh();
                }
            }
            public void selectionChanged(long startMs,
                    long endMs) {
                st.startField.setText(String.format(
                    Locale.ENGLISH, "%.3f", startMs / 1000.0));
                st.endField.setText(String.format(
                    Locale.ENGLISH, "%.3f", endMs / 1000.0));
            }
        };
    }

    private static void playAudioRange(final MainActivity act,
            final AudioState st, long startMs, long endMs,
            boolean loop) {
        if (st.uri == null) {
            st.screen.err("Pick an audio file first.");
            return;
        }
        double volume;
        double speed;
        try {
            volume = fieldNum(st.volumeField, "Volume, percent");
            speed = fieldNum(st.speedField,
                "Playback speed, percent");
        } catch (IllegalArgumentException e) {
            st.screen.err(e.getMessage());
            return;
        }
        stopPreviewPlayer(st.previewPlayer);
        st.previewPlayer = null;
        // Reuse the prepared player for the same file so pause,
        // resume and seek stay instant.
        if (st.player != null && st.playerPrepared
                && st.uri.equals(st.playerUri)) {
            st.loopSelection = loop;
            st.playEndMs = endMs;
            st.paused = false;
            try {
                float gain = (float) Math.min(1.0, volume / 100.0);
                st.player.setVolume(gain, gain);
                st.player.seekTo((int) startMs);
                st.player.start();
                try {
                    st.player.setPlaybackParams(
                        new PlaybackParams()
                            .setSpeed((float) (speed / 100.0)));
                } catch (Exception ignored) {}
                st.markers.setPlayhead(startMs);
                st.screen.announce("Playing from "
                    + JumboCore.timeWords(startMs) + " to "
                    + JumboCore.timeWords(endMs)
                    + (loop ? ", looping." : "."));
                scheduleAudioCheck(act, st);
                return;
            } catch (Exception ignored) {
                stopAudio(st);
            }
        } else {
            stopAudio(st);
        }
        final int gen = st.playGeneration;
        final long fromMs = startMs;
        final long toMs = endMs;
        final boolean loopPlay = loop;
        final float gain = (float) Math.min(1.0, volume / 100.0);
        final float speedF = (float) (speed / 100.0);
        final MediaPlayer player = new MediaPlayer();
        st.player = player;
        st.playerUri = st.uri;
        st.loopSelection = loop;
        st.playEndMs = endMs;
        st.paused = false;
        player.setOnErrorListener(new MediaPlayer.OnErrorListener() {
            public boolean onError(MediaPlayer mp, int what,
                    int extra) {
                if (gen == st.playGeneration) {
                    stopAudio(st);
                    st.screen.err("This audio could not be played "
                        + "on this phone. Try MP3, M4A, WAV, AAC "
                        + "or OGG.");
                }
                return true;
            }
        });
        player.setOnCompletionListener(
            new MediaPlayer.OnCompletionListener() {
                public void onCompletion(MediaPlayer mp) {
                    if (gen != st.playGeneration) return;
                    if (st.loopSelection) {
                        try {
                            mp.seekTo(
                                (int) st.markers.startMs);
                            mp.start();
                        } catch (Exception ignored) {}
                    } else {
                        stopAudio(st);
                        st.screen.announce(
                            "Finished playing selected part.");
                    }
                }
            });
        final boolean[] started = {false};
        final Runnable begin = new Runnable() {
            public void run() {
                if (started[0] || gen != st.playGeneration
                        || st.player != player) {
                    return;
                }
                started[0] = true;
                try {
                    player.setVolume(gain, gain);
                    player.start();
                    try {
                        player.setPlaybackParams(
                            new PlaybackParams().setSpeed(speedF));
                    } catch (Exception ignored) {}
                } catch (Exception e) {
                    stopAudio(st);
                    st.screen.err("This audio could not be played.");
                    return;
                }
                st.markers.setPlayhead(fromMs);
                st.screen.announce("Playing from "
                    + JumboCore.timeWords(fromMs) + " to "
                    + JumboCore.timeWords(toMs)
                    + (loopPlay ? ", looping." : "."));
                scheduleAudioCheck(act, st);
            }
        };
        player.setOnPreparedListener(
            new MediaPlayer.OnPreparedListener() {
                public void onPrepared(MediaPlayer mp) {
                    if (gen != st.playGeneration) return;
                    st.playerPrepared = true;
                    player.setOnSeekCompleteListener(
                        new MediaPlayer.OnSeekCompleteListener() {
                            public void onSeekComplete(
                                    MediaPlayer mp2) {
                                begin.run();
                            }
                        });
                    try {
                        player.seekTo((int) fromMs);
                    } catch (Exception e) {
                        begin.run();
                        return;
                    }
                    st.handler.postDelayed(begin, 800);
                }
            });
        try {
            player.setDataSource(act, st.uri);
            player.prepareAsync();
            st.screen.info("Preparing playback, please wait");
        } catch (Exception e) {
            stopAudio(st);
            st.screen.err("This audio could not be played on this "
                + "phone. Try MP3, M4A, WAV, AAC or OGG.");
        }
    }

    private static void scheduleAudioCheck(
            final MainActivity act, final AudioState st) {
        if (st.stopCheck != null) {
            st.handler.removeCallbacks(st.stopCheck);
        }
        final int gen = st.playGeneration;
        Runnable check = new Runnable() {
            public void run() {
                if (gen != st.playGeneration
                        || st.player == null) {
                    return;
                }
                int pos = -1;
                try { pos = st.player.getCurrentPosition(); }
                catch (Exception ignored) {}
                if (pos >= 0) {
                    st.markers.setPlayhead(pos);
                }
                if (pos >= st.playEndMs && !st.paused) {
                    if (st.loopSelection) {
                        try {
                            st.player.seekTo(
                                (int) st.markers.startMs);
                        } catch (Exception ignored) {}
                        st.handler.postDelayed(this, 100);
                    } else {
                        stopAudio(st);
                        st.screen.announce(
                            "Finished playing selected part.");
                    }
                    return;
                }
                st.handler.postDelayed(this, 100);
            }
        };
        st.stopCheck = check;
        st.handler.postDelayed(check, 100);
    }

    /** Parsed audio settings from the section controls. */
    private static final class AudioSettings {
        double volume = 100;
        double fadeIn;
        double fadeOut;
        boolean normalize;
        double speed = 100;
        double pitch;
        boolean reverse;
        int silenceMode;
        int format;        // 0 M4A, 1 WAV, 2 OGG Opus
        int bitrateKbps = 128;
        int sampleRate;    // 0 = original
        int channels;      // 0 = original, 1 mono, 2 stereo
        String title = "";
        String artist = "";
        String album = "";
    }

    private static final int[] BITRATES =
        {64, 96, 128, 192, 256, 320};
    private static final int[] SAMPLE_RATES =
        {0, 48000, 44100, 32000, 24000, 16000};

    private static AudioSettings parseAudioSettings(AudioState st)
            throws IllegalArgumentException {
        AudioSettings s = new AudioSettings();
        s.volume = fieldNum(st.volumeField, "Volume, percent");
        if (s.volume < 0 || s.volume > 200) {
            throw new IllegalArgumentException(
                "Volume must be from 0 to 200 percent.");
        }
        s.fadeIn = fieldNum(st.fadeInField, "Fade in, seconds");
        s.fadeOut = fieldNum(st.fadeOutField, "Fade out, seconds");
        if (s.fadeIn < 0 || s.fadeOut < 0) {
            throw new IllegalArgumentException(
                "Fade seconds cannot be less than 0.");
        }
        s.normalize = st.normalizeCheck.isChecked();
        s.speed = fieldNum(st.exportSpeedField,
            "Export speed, percent");
        if (s.speed < 50 || s.speed > 200) {
            throw new IllegalArgumentException(
                "Export speed must be from 50 to 200 percent.");
        }
        s.pitch = fieldNum(st.pitchField,
            "Pitch change, semitones");
        if (s.pitch < -12 || s.pitch > 12) {
            throw new IllegalArgumentException(
                "Pitch change must be from minus 12 to 12 "
                + "semitones.");
        }
        s.reverse = st.reverseCheck.isChecked();
        s.silenceMode = st.silenceSpinner
            .getSelectedItemPosition();
        s.format = st.formatSpinner.getSelectedItemPosition();
        int bitratePos = st.bitrateSpinner
            .getSelectedItemPosition();
        s.bitrateKbps = BITRATES[Math.max(0,
            Math.min(BITRATES.length - 1, bitratePos))];
        int ratePos = st.sampleRateSpinner
            .getSelectedItemPosition();
        s.sampleRate = SAMPLE_RATES[Math.max(0,
            Math.min(SAMPLE_RATES.length - 1, ratePos))];
        s.channels = st.channelsSpinner
            .getSelectedItemPosition();
        s.title = NativeTools.textOf(st.titleField).trim();
        s.artist = NativeTools.textOf(st.artistField).trim();
        s.album = NativeTools.textOf(st.albumField).trim();
        return s;
    }

    // 0 M4A AAC, 1 WAV, 2 OGG Opus, 3 AAC ADTS, 4 AMR-NB,
    // 5 AMR-WB. First three indexes are unchanged so saved
    // projects from v2.12.1 keep their meaning.
    private static String formatExt(int format) {
        switch (format) {
            case 1: return ".wav";
            case 2: return ".ogg";
            case 3: return ".aac";
            case 4: return ".amr";
            case 5: return ".awb";
            default: return ".m4a";
        }
    }

    private static String formatMime(int format) {
        switch (format) {
            case 1: return "audio/wav";
            case 2: return "audio/ogg";
            case 3: return "audio/aac";
            case 4: return "audio/amr";
            case 5: return "audio/amr-wb";
            default: return "audio/mp4";
        }
    }

    private static String formatWords(int format) {
        switch (format) {
            case 1: return "WAV";
            case 2: return "OGG Opus";
            case 3: return "AAC";
            case 4: return "AMR-NB";
            case 5: return "AMR-WB";
            default: return "M4A";
        }
    }

    /**
     * Apply the section settings to decoded PCM, in order:
     * silence, speed/pitch, reverse, volume/fades/normalize,
     * then sample-rate/channel conversion for the encoder.
     */
    private static PcmInfo applyAudioSettings(MainActivity act,
            EditorState st, PcmInfo in, AudioSettings s,
            boolean includeGain, Progress progress)
            throws Exception {
        PcmInfo current = in;
        current = processSilence(act, st, current, s.silenceMode,
            subProgress(progress, 0, 20));
        current = processSpeedPitch(act, st, current,
            s.speed / 100.0, s.pitch,
            subProgress(progress, 20, 55));
        if (s.reverse) {
            current = processReverse(act, st, current,
                subProgress(progress, 55, 70));
        }
        if (includeGain) {
            current = processGainFade(act, st, current,
                s.volume / 100.0, s.fadeIn, s.fadeOut,
                s.normalize, subProgress(progress, 70, 90));
        }
        int outChannels = s.channels;
        int outRate = s.sampleRate;
        if (s.format == 4) { outRate = 8000; outChannels = 1; }
        if (s.format == 5) { outRate = 16000; outChannels = 1; }
        if (outChannels == 0 && s.format != 1) {
            outChannels = Math.min(2, current.channels);
        }
        current = processResampleChannels(act, st, current,
            outRate, outChannels,
            subProgress(progress, 90, 100));
        return current;
    }

    /** Encode processed PCM in the chosen format, with tags. */
    private static File encodeAudioSettings(MainActivity act,
            EditorState st, PcmInfo info, AudioSettings s,
            Progress progress) throws Exception {
        try {
            if (s.format == 1) {
                return writeWavFile(act, st, info, s.title,
                    s.artist, s.album, progress);
            }
            String mime = s.format == 2 ? "audio/opus"
                : s.format == 4 ? "audio/3gpp"
                : s.format == 5 ? "audio/amr-wb"
                : "audio/mp4a-latm";
            int bitrate = s.bitrateKbps;
            if (s.format == 4) bitrate = 12;
            if (s.format == 5) bitrate = 24;
            File encoded = encodePcmFile(act, st, info, mime,
                bitrate, progress, s.format == 3);
            if (s.format == 0) {
                applyMp4Tags(st, encoded, s.title, s.artist,
                    s.album);
            }
            return encoded;
        } finally {
            info.delete();
        }
    }

    /** Decode a segment, apply settings, encode. */
    private static File exportSegmentWithSettings(
            MainActivity act, EditorState st, Uri uri,
            long startUs, long endUs, AudioSettings s,
            Progress progress) throws Exception {
        PcmInfo pcm = decodeToPcm(act, st, uri, startUs, endUs,
            subProgress(progress, 0, 45));
        pcm = applyAudioSettings(act, st, pcm, s, true,
            subProgress(progress, 45, 85));
        return encodeAudioSettings(act, st, pcm, s,
            subProgress(progress, 85, 100));
    }

    private static void exportAudioWithSettings(
            final MainActivity act, final AudioState st,
            final int forcedFormat) {
        final double[] sel;
        final AudioSettings settings;
        try {
            sel = audioSelection(st);
            settings = parseAudioSettings(st);
        } catch (IllegalArgumentException e) {
            st.screen.err(e.getMessage());
            return;
        }
        if (forcedFormat >= 0) settings.format = forcedFormat;
        snapshotSettings(st);
        final Uri uri = st.uri;
        final long startUs = Math.round(sel[0] * 1000000);
        final long endUs = Math.round(sel[1] * 1000000);
        String outName = sanitizeBase(st.name, "audio")
            + "-edited" + formatExt(settings.format);
        startExport(act, st,
            "Exporting trimmed audio as "
                + formatWords(settings.format),
            outName, formatMime(settings.format),
            new ExportWork() {
                public File run(Progress progress) throws Exception {
                    return exportSegmentWithSettings(act, st, uri,
                        startUs, endUs, settings, progress);
                }
            });
    }

    private static void exportAudioCut(final MainActivity act,
            final AudioState st) {
        final double[] sel;
        final AudioSettings settings;
        try {
            sel = audioSelection(st);
            settings = parseAudioSettings(st);
        } catch (IllegalArgumentException e) {
            st.screen.err(e.getMessage());
            return;
        }
        if (st.durationSec <= 0) {
            st.screen.err("The file length is not known yet, "
                + "so the rest cannot be worked out. Wait for "
                + "the file to load, then try again.");
            return;
        }
        if (sel[0] <= 0 && sel[1] >= st.durationSec - 0.05) {
            st.screen.err("The selected part is the whole "
                + "file, so nothing would be left. Select a "
                + "smaller part to remove.");
            return;
        }
        snapshotSettings(st);
        final Uri uri = st.uri;
        final double duration = st.durationSec;
        String outName = sanitizeBase(st.name, "audio")
            + "-cut" + formatExt(settings.format);
        startExport(act, st,
            "Removing selected part and exporting the rest as "
                + formatWords(settings.format),
            outName, formatMime(settings.format),
            new ExportWork() {
                public File run(Progress progress) throws Exception {
                    List<PcmInfo> parts = new ArrayList<PcmInfo>();
                    if (sel[0] > 0.01) {
                        parts.add(decodeToPcm(act, st, uri, 0,
                            Math.round(sel[0] * 1000000),
                            subProgress(progress, 0, 25)));
                    }
                    if (sel[1] < duration - 0.01) {
                        parts.add(decodeToPcm(act, st, uri,
                            Math.round(sel[1] * 1000000),
                            Math.round(duration * 1000000),
                            subProgress(progress, 25, 50)));
                    }
                    PcmInfo joined = parts.size() == 1
                        ? parts.get(0)
                        : concatPcm(act, st, parts,
                            subProgress(progress, 50, 55));
                    joined = applyAudioSettings(act, st, joined,
                        settings, true,
                        subProgress(progress, 55, 90));
                    return encodeAudioSettings(act, st, joined,
                        settings, subProgress(progress, 90, 100));
                }
            });
    }

    private static void exportAudioSplit(final MainActivity act,
            final AudioState st) {
        final AudioSettings settings;
        final double split;
        try {
            if (st.uri == null) {
                throw new IllegalArgumentException(
                    "Pick an audio file first.");
            }
            settings = parseAudioSettings(st);
            split = fieldNum(st.splitField, "Split point, seconds");
        } catch (IllegalArgumentException e) {
            st.screen.err(e.getMessage());
            return;
        }
        if (st.durationSec <= 0 || split <= 0
                || split >= st.durationSec) {
            st.screen.err("Set a split point inside the file. "
                + (st.durationSec > 0
                    ? "The file is " + fmtSec(st.durationSec)
                        + " seconds long."
                    : "The file length is not known yet."));
            return;
        }
        snapshotSettings(st);
        final Uri uri = st.uri;
        final double duration = st.durationSec;
        // Split keeps volume/fades/normalize and conversion;
        // speed, pitch, reverse and silence do not apply.
        settings.speed = 100;
        settings.pitch = 0;
        settings.reverse = false;
        settings.silenceMode = 0;
        String base = sanitizeBase(st.name, "audio");
        List<String> names = new ArrayList<String>();
        names.add(base + "-part-1" + formatExt(settings.format));
        names.add(base + "-part-2" + formatExt(settings.format));
        List<String> mimes = new ArrayList<String>();
        mimes.add(formatMime(settings.format));
        mimes.add(formatMime(settings.format));
        startExportMulti(act, st,
            "Splitting into two files as "
                + formatWords(settings.format),
            names, mimes, new ExportWorkMulti() {
                public List<File> run(Progress progress)
                        throws Exception {
                    List<File> out = new ArrayList<File>();
                    out.add(exportSegmentWithSettings(act, st,
                        uri, 0, Math.round(split * 1000000),
                        settings, subProgress(progress, 0, 50)));
                    out.add(exportSegmentWithSettings(act, st,
                        uri, Math.round(split * 1000000),
                        Math.round(duration * 1000000), settings,
                        subProgress(progress, 50, 100)));
                    return out;
                }
            });
    }

    private static void addJoinSelected(MainActivity act,
            AudioState st) {
        final double[] sel;
        try {
            sel = audioSelection(st);
        } catch (IllegalArgumentException e) {
            st.screen.err(e.getMessage());
            return;
        }
        JoinItem item = new JoinItem();
        item.uri = st.uri;
        item.name = st.name;
        item.start = sel[0];
        item.end = sel[1];
        item.durationSec = st.durationSec;
        st.joinItems.add(item);
        renderJoinList(act, st);
        st.screen.ok("Merge item " + st.joinItems.size()
            + " added, from " + fmtSec(sel[0]) + " to "
            + fmtSec(sel[1]) + " seconds of " + st.name
            + ". Total " + st.joinItems.size()
            + (st.joinItems.size() == 1 ? " item." : " items."));
    }

    private static void addJoinFile(final MainActivity act,
            final AudioState st, final Uri uri) {
        st.screen.info("Checking that file, please wait");
        new Thread(new Runnable() {
            public void run() {
                final Probe probe = probeFile(act, uri);
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (act.isFinishing()) return;
                        if (!probe.hasAudio) {
                            st.screen.err("No audio was found "
                                + "in " + probe.name + ".");
                            return;
                        }
                        JoinItem item = new JoinItem();
                        item.uri = uri;
                        item.name = probe.name;
                        item.start = 0;
                        item.end = 0;
                        item.durationSec = probe.durationSec;
                        st.joinItems.add(item);
                        renderJoinList(act, st);
                        st.screen.ok("Merge item "
                            + st.joinItems.size() + " added, "
                            + "whole file " + probe.name
                            + ". Total " + st.joinItems.size()
                            + (st.joinItems.size() == 1
                                ? " item." : " items."));
                    }
                });
            }
        }, "bcw-join-probe").start();
    }

    private static void renderJoinList(final MainActivity act,
            final AudioState st) {
        st.joinBox.removeAllViews();
        st.joinCount.setText("Merge list, total "
            + st.joinItems.size()
            + (st.joinItems.size() == 1 ? " item" : " items"));
        if (st.joinItems.isEmpty()) {
            TextView none = Ui.lineText(act, "No Merge items yet.");
            LinearLayout.LayoutParams p =
                new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            p.topMargin = dp(act, 6);
            st.joinBox.addView(none, p);
            return;
        }
        for (int i = 0; i < st.joinItems.size(); i++) {
            final int index = i;
            JoinItem item = st.joinItems.get(i);
            TextView line = Ui.lineText(act,
                joinWords(item, i, st.joinItems.size()));
            LinearLayout.LayoutParams p =
                new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            p.topMargin = dp(act, 10);
            st.joinBox.addView(line, p);
            dynButton(act, st.joinBox,
                "Load Merge item " + (i + 1)
                + " into timeline form",
                new Ui.Action() {
                    public void run() {
                        loadJoinForm(st, index);
                        st.screen.announce("Merge item "
                            + (index + 1)
                            + " loaded into the timeline form.");
                    }
                });
            dynButton(act, st.joinBox,
                "Play Merge item " + (i + 1),
                new Ui.Action() {
                    public void run() {
                        JoinItem each = st.joinItems.get(index);
                        if (each.uri.equals(st.uri)) {
                            long fromMs = Math.round(
                                each.start * 1000);
                            long toMs = each.end > each.start
                                ? Math.round(each.end * 1000)
                                : Math.round(
                                    st.durationSec * 1000);
                            playAudioRange(act, st, fromMs,
                                toMs, false);
                        } else {
                            st.screen.err("That part is from "
                                + "another file. Open that file "
                                + "to play it, or export the "
                                + "timeline to hear all parts.");
                        }
                    }
                });
            if (i > 0) {
                dynButton(act, st.joinBox,
                    "Move Merge item " + (i + 1) + " up",
                    new Ui.Action() {
                        public void run() {
                            JoinItem moved =
                                st.joinItems.remove(index);
                            st.joinItems.add(index - 1, moved);
                            renderJoinList(act, st);
                            st.screen.announce("Merge item "
                                + (index + 1) + " moved up. "
                                + "It is now item " + index
                                + " of " + st.joinItems.size()
                                + ".");
                        }
                    });
            }
            if (i < st.joinItems.size() - 1) {
                dynButton(act, st.joinBox,
                    "Move Merge item " + (i + 1) + " down",
                    new Ui.Action() {
                        public void run() {
                            JoinItem moved =
                                st.joinItems.remove(index);
                            st.joinItems.add(index + 1, moved);
                            renderJoinList(act, st);
                            st.screen.announce("Merge item "
                                + (index + 1) + " moved down. "
                                + "It is now item " + (index + 2)
                                + " of " + st.joinItems.size()
                                + ".");
                        }
                    });
            }
            dynButton(act, st.joinBox,
                "Delete Merge item " + (i + 1) + ", " + item.name,
                new Ui.Action() {
                    public void run() {
                        if (index < st.joinItems.size()) {
                            st.joinItems.remove(index);
                            renderJoinList(act, st);
                            st.screen.announce("Merge item "
                                + (index + 1) + " deleted. "
                                + "Total " + st.joinItems.size()
                                + (st.joinItems.size() == 1
                                    ? " item." : " items."));
                        }
                    }
                });
        }
        dynButton(act, st.joinBox, "Delete all Merge items",
            new Ui.Action() {
                public void run() {
                    st.joinItems.clear();
                    renderJoinList(act, st);
                    st.screen.announce("All Merge items deleted.");
                }
            });
    }

    private static void exportAudioJoined(final MainActivity act,
            final AudioState st) {
        if (st.joinItems.size() < 2) {
            st.screen.err("Add at least 2 Merge items first. "
                + "Total " + st.joinItems.size()
                + (st.joinItems.size() == 1
                    ? " item now." : " items now."));
            return;
        }
        final AudioSettings settings;
        try {
            settings = parseAudioSettings(st);
        } catch (IllegalArgumentException e) {
            st.screen.err(e.getMessage());
            return;
        }
        snapshotSettings(st);
        final List<JoinItem> items =
            new ArrayList<JoinItem>(st.joinItems);
        String outName = sanitizeBase(items.get(0).name, "audio")
            + "-joined" + formatExt(settings.format);
        startExport(act, st,
            "Exporting joined audio as "
                + formatWords(settings.format)
                + ", total " + items.size() + " items",
            outName, formatMime(settings.format),
            new ExportWork() {
                public File run(Progress progress)
                        throws Exception {
                    if (joinNeedsAssemble(items)) {
                        PcmInfo assembled = assembleJoinItems(
                            act, st, items,
                            subProgress(progress, 0, 60));
                        assembled = applyAudioSettings(act, st,
                            assembled, settings, true,
                            subProgress(progress, 60, 92));
                        return encodeAudioSettings(act, st,
                            assembled, settings,
                            subProgress(progress, 92, 100));
                    }
                    List<PcmInfo> decoded =
                        new ArrayList<PcmInfo>();
                    int targetRate = 0;
                    int targetChannels = 1;
                    for (int i = 0; i < items.size(); i++) {
                        JoinItem item = items.get(i);
                        long startUs =
                            Math.round(item.start * 1000000);
                        long endUs = item.end > item.start
                            ? Math.round(item.end * 1000000)
                            : Long.MAX_VALUE / 4;
                        PcmInfo pcm = decodeToPcm(act, st,
                            item.uri, startUs, endUs,
                            subProgress(progress,
                                i * 50 / items.size(),
                                (i + 1) * 50 / items.size()));
                        decoded.add(pcm);
                        targetRate = Math.max(targetRate, pcm.rate);
                        targetChannels = Math.max(targetChannels,
                            Math.min(2, pcm.channels));
                    }
                    targetRate = Math.min(48000, targetRate);
                    List<PcmInfo> matched =
                        new ArrayList<PcmInfo>();
                    for (PcmInfo pcm : decoded) {
                        matched.add(processResampleChannels(act,
                            st, pcm, targetRate, targetChannels,
                            null));
                    }
                    PcmInfo joined = concatPcm(act, st, matched,
                        subProgress(progress, 50, 60));
                    joined = applyAudioSettings(act, st, joined,
                        settings, true,
                        subProgress(progress, 60, 92));
                    return encodeAudioSettings(act, st, joined,
                        settings, subProgress(progress, 92, 100));
                }
            });
    }

    private static void exportAudioMix(final MainActivity act,
            final AudioState st) {
        final double[] sel;
        final AudioSettings settings;
        final double bgVolume;
        final double bgOffset;
        final double duck;
        try {
            sel = audioSelection(st);
            settings = parseAudioSettings(st);
            bgVolume = fieldNum(st.backgroundVolumeField,
                "Background volume, percent");
            bgOffset = fieldNum(st.backgroundOffsetField,
                "Background starts at, seconds");
            duck = fieldNum(st.duckField,
                "Lower background while main sound is loud, "
                + "percent");
        } catch (IllegalArgumentException e) {
            st.screen.err(e.getMessage());
            return;
        }
        if (st.backgroundUri == null) {
            st.screen.err("Pick a background sound file first.");
            return;
        }
        if (bgVolume < 0 || bgVolume > 200 || bgOffset < 0
                || duck < 0 || duck > 90) {
            st.screen.err("Background volume must be 0 to 200 "
                + "percent, background start cannot be less "
                + "than 0, and lowering must be 0 to 90 percent.");
            return;
        }
        snapshotSettings(st);
        final Uri uri = st.uri;
        final Uri bgUri = st.backgroundUri;
        final boolean repeat = st.backgroundRepeatCheck.isChecked();
        String outName = sanitizeBase(st.name, "audio")
            + "-mixed" + formatExt(settings.format);
        startExport(act, st,
            "Exporting with background sound mixed in as "
                + formatWords(settings.format),
            outName, formatMime(settings.format),
            new ExportWork() {
                public File run(Progress progress)
                        throws Exception {
                    PcmInfo main = decodeToPcm(act, st, uri,
                        Math.round(sel[0] * 1000000),
                        Math.round(sel[1] * 1000000),
                        subProgress(progress, 0, 30));
                    // Silence/speed/pitch/reverse on the main
                    // sound; volume and fades after mixing.
                    AudioSettings mainSettings = settings;
                    main = processSilence(act, st, main,
                        mainSettings.silenceMode,
                        subProgress(progress, 30, 38));
                    main = processSpeedPitch(act, st, main,
                        mainSettings.speed / 100.0,
                        mainSettings.pitch,
                        subProgress(progress, 38, 50));
                    if (mainSettings.reverse) {
                        main = processReverse(act, st, main,
                            subProgress(progress, 50, 55));
                    }
                    PcmInfo background = decodeToPcm(act, st,
                        bgUri, 0, Long.MAX_VALUE / 4,
                        subProgress(progress, 55, 70));
                    background = processResampleChannels(act, st,
                        background, main.rate,
                        Math.min(2, main.channels), null);
                    if (main.channels > 2) {
                        main = processResampleChannels(act, st,
                            main, main.rate, 2, null);
                        background = processResampleChannels(act,
                            st, background, main.rate, 2, null);
                    }
                    PcmInfo mixed = mixPcm(act, st, main,
                        background, bgVolume / 100.0, bgOffset,
                        repeat, (int) Math.round(duck),
                        subProgress(progress, 70, 85));
                    mixed = processGainFade(act, st, mixed,
                        settings.volume / 100.0, settings.fadeIn,
                        settings.fadeOut, settings.normalize,
                        subProgress(progress, 85, 92));
                    int outChannels = settings.channels;
                    if (outChannels == 0 && settings.format != 1) {
                        outChannels = Math.min(2, mixed.channels);
                    }
                    mixed = processResampleChannels(act, st, mixed,
                        settings.sampleRate, outChannels,
                        subProgress(progress, 92, 96));
                    return encodeAudioSettings(act, st, mixed,
                        settings, subProgress(progress, 96, 100));
                }
            });
    }

    // ---------- Jumbo audio timeline / sound / converter ----------

    private static JumboCore.Part joinToPart(JoinItem item) {
        JumboCore.Part part = new JumboCore.Part();
        part.uri = item.uri == null ? "" : item.uri.toString();
        part.name = item.name;
        part.sourceStartMs = Math.round(item.start * 1000);
        part.sourceEndMs = item.end > item.start
            ? Math.round(item.end * 1000) : 0;
        part.sourceDurationMs = Math.round(item.durationSec * 1000);
        part.gapBeforeMs = item.gapBeforeMs;
        part.crossfadeMs = item.crossfadeMs;
        part.volumePercent = item.volumePercent;
        part.fadeInMs = item.fadeInMs;
        part.fadeOutMs = item.fadeOutMs;
        part.speedPercent = item.speedPercent;
        return part;
    }

    private static JoinItem partToJoin(JumboCore.Part part) {
        JoinItem item = new JoinItem();
        item.uri = Uri.parse(part.uri);
        item.name = part.name;
        item.start = part.sourceStartMs / 1000.0;
        item.end = part.sourceEndMs > part.sourceStartMs
            ? part.sourceEndMs / 1000.0 : 0;
        item.durationSec = part.sourceDurationMs / 1000.0;
        item.gapBeforeMs = part.gapBeforeMs;
        item.crossfadeMs = part.crossfadeMs;
        item.volumePercent = part.volumePercent;
        item.fadeInMs = part.fadeInMs;
        item.fadeOutMs = part.fadeOutMs;
        item.speedPercent = part.speedPercent;
        return item;
    }

    private static JoinItem copyJoin(JoinItem item) {
        return partToJoin(joinToPart(item));
    }

    private static String joinWords(JoinItem item) {
        return joinToPart(item).words(0, 1);
    }

    private static String joinWords(JoinItem item, int index,
            int total) {
        return joinToPart(item).words(index, total);
    }

    private static int joinIndex(AudioState st) {
        int number = intNum(st.partNumber, "Timeline part number");
        if (number < 1 || number > st.joinItems.size()) {
            throw new IllegalArgumentException(
                "Timeline part number must be between 1 and "
                + st.joinItems.size() + ".");
        }
        return number - 1;
    }

    private static void loadJoinForm(AudioState st, int index) {
        JoinItem item = st.joinItems.get(index);
        st.partNumber.setText(String.valueOf(index + 1));
        st.partStart.setMs(Math.round(item.start * 1000));
        st.partEnd.setMs(item.end > item.start
            ? Math.round(item.end * 1000) : 0);
        st.partGap.setText(trimNumText(item.gapBeforeMs / 1000.0));
        st.partCrossfade.setText(
            trimNumText(item.crossfadeMs / 1000.0));
        st.partVolume.setText(trimNumText(item.volumePercent));
        st.partFadeIn.setText(trimNumText(item.fadeInMs / 1000.0));
        st.partFadeOut.setText(
            trimNumText(item.fadeOutMs / 1000.0));
        st.partSpeed.setText(trimNumText(item.speedPercent));
    }

    private static void addAudioTimelineControls(
            final MainActivity act, final Ui.Screen screen,
            Filter filter, final AudioState st,
            final Panels panels, final Transport transport) {
        filter.heading("Timeline parts",
            "timeline part insert copy paste move split merge "
            + "gap crossfade volume fade speed");
        addMarkerStrip(act, screen, filter, panels, st,
            st.markers, transport);
        LinearLayout box = container(screen);
        filter.register(box, "timeline part insert copy paste "
            + "split merge gap crossfade");
        boxHint(act, box, "The Merge list is the timeline. "
            + "Insert a part at any position without cutting "
            + "files by hand. Copy a part from this file or "
            + "another file and paste it anywhere. Gap is "
            + "silence before a part. Crossfade overlaps the "
            + "end of the previous part with this part.");
        st.partNumber = boxField(act, box, st,
            "Timeline part number", Ui.INPUT_NUMBER, null, "1");
        st.partDestination = boxField(act, box, st,
            "Destination position for move", Ui.INPUT_NUMBER,
            null, "1");
        st.partStart = new TimeFields(act, box, st,
            "Part source start time", 0);
        st.partEnd = new TimeFields(act, box, st,
            "Part source end time, zero means file end", 0);
        st.partGap = syncedTimeField(act, box, st,
            "Gap before part time", "Gap before part, seconds",
            0, true);
        st.partCrossfade = syncedTimeField(act, box, st,
            "Crossfade with previous part time",
            "Crossfade with previous part, seconds", 0, true);
        st.partVolume = boxField(act, box, st,
            "Part volume percent", NativeTools.INPUT_DECIMAL,
            null, "100");
        st.partFadeIn = syncedTimeField(act, box, st,
            "Part fade in time", "Part fade in seconds", 0,
            true);
        st.partFadeOut = syncedTimeField(act, box, st,
            "Part fade out time", "Part fade out seconds", 0,
            true);
        st.partSpeed = boxField(act, box, st,
            "Part speed percent, pitch kept",
            NativeTools.INPUT_DECIMAL, "50 to 200.", "100");
        dynButton(act, box, "Apply settings to timeline part",
            new Ui.Action() {
                public void run() {
                    try {
                        int index = joinIndex(st);
                        JoinItem item = st.joinItems.get(index);
                        long startMs = st.partStart.getMs();
                        long endMs = st.partEnd.getMs();
                        if (endMs > 0 && endMs <= startMs) {
                            throw new IllegalArgumentException(
                                "Part end must be after part "
                                + "start, or zero for file end.");
                        }
                        item.start = startMs / 1000.0;
                        item.end = endMs / 1000.0;
                        item.gapBeforeMs = Math.round(num(
                            st.partGap, "Gap before part") * 1000);
                        item.crossfadeMs = Math.round(num(
                            st.partCrossfade, "Crossfade") * 1000);
                        item.volumePercent = num(st.partVolume,
                            "Part volume percent");
                        item.fadeInMs = Math.round(num(
                            st.partFadeIn, "Part fade in") * 1000);
                        item.fadeOutMs = Math.round(num(
                            st.partFadeOut, "Part fade out") * 1000);
                        item.speedPercent = num(st.partSpeed,
                            "Part speed percent");
                        if (item.gapBeforeMs < 0
                                || item.crossfadeMs < 0
                                || item.crossfadeMs > 10000
                                || item.volumePercent < 0
                                || item.volumePercent > 200
                                || item.fadeInMs < 0
                                || item.fadeOutMs < 0
                                || item.speedPercent < 50
                                || item.speedPercent > 200) {
                            throw new IllegalArgumentException(
                                "Check part settings: gap and "
                                + "fades cannot be negative, "
                                + "crossfade is at most 10 "
                                + "seconds, volume 0 to 200, "
                                + "speed 50 to 200.");
                        }
                        renderJoinList(act, st);
                        screen.announce("Timeline part "
                            + (index + 1) + " updated. "
                            + joinWords(item));
                    } catch (Exception e) {
                        screen.err(e.getMessage());
                    }
                }
            });
        dynButton(act, box,
            "Insert selected part at timeline part number",
            new Ui.Action() {
                public void run() {
                    try {
                        double[] sel = audioSelection(st);
                        int at = Math.max(0, Math.min(
                            st.joinItems.size(),
                            intNum(st.partNumber,
                                "Timeline part number") - 1));
                        JoinItem item = new JoinItem();
                        item.uri = st.uri;
                        item.name = st.name;
                        item.start = sel[0];
                        item.end = sel[1];
                        item.durationSec = st.durationSec;
                        st.joinItems.add(at, item);
                        renderJoinList(act, st);
                        screen.announce("Selected part inserted "
                            + "at position " + (at + 1)
                            + ". Total parts "
                            + st.joinItems.size() + ".");
                    } catch (Exception e) {
                        screen.err(e.getMessage());
                    }
                }
            });
        dynButton(act, box,
            "Insert another file at timeline part number",
            new Ui.Action() {
                public void run() {
                    final int at = Math.max(0, Math.min(
                        st.joinItems.size(),
                        intNum(st.partNumber,
                            "Timeline part number") - 1));
                    pickJumbo(act, new String[]{"audio/*", "video/*"},
                        new MainActivity.UriCallback() {
                            public void run(Uri uri) {
                                if (uri == null) return;
                                insertJoinFileAt(act, st, uri, at);
                            }
                        });
                }
            });
        dynButton(act, box, "Copy timeline part",
            new Ui.Action() {
                public void run() {
                    try {
                        st.clipboardPart = copyJoin(
                            st.joinItems.get(joinIndex(st)));
                        screen.announce("Timeline part copied. "
                            + "Paste it at any position, even "
                            + "after opening another file.");
                    } catch (Exception e) {
                        screen.err(e.getMessage());
                    }
                }
            });
        dynButton(act, box,
            "Paste copied part at timeline part number",
            new Ui.Action() {
                public void run() {
                    try {
                        if (st.clipboardPart == null) {
                            throw new IllegalArgumentException(
                                "Copy a timeline part first.");
                        }
                        int at = Math.max(0, Math.min(
                            st.joinItems.size(),
                            intNum(st.partNumber,
                                "Timeline part number") - 1));
                        st.joinItems.add(at,
                            copyJoin(st.clipboardPart));
                        renderJoinList(act, st);
                        screen.announce("Part pasted at position "
                            + (at + 1) + ". Total parts "
                            + st.joinItems.size() + ".");
                    } catch (Exception e) {
                        screen.err(e.getMessage());
                    }
                }
            });
        dynButton(act, box, "Duplicate timeline part",
            new Ui.Action() {
                public void run() {
                    try {
                        int index = joinIndex(st);
                        st.joinItems.add(index + 1,
                            copyJoin(st.joinItems.get(index)));
                        renderJoinList(act, st);
                        screen.announce("Timeline part "
                            + (index + 1) + " duplicated.");
                    } catch (Exception e) {
                        screen.err(e.getMessage());
                    }
                }
            });
        dynButton(act, box,
            "Move timeline part to destination position",
            new Ui.Action() {
                public void run() {
                    try {
                        int from = joinIndex(st);
                        int destination = intNum(
                            st.partDestination,
                            "Destination position");
                        List<JumboCore.Part> parts =
                            new ArrayList<JumboCore.Part>();
                        for (JoinItem each : st.joinItems) {
                            parts.add(joinToPart(each));
                        }
                        if (!JumboCore.movePart(parts, from,
                                destination)) {
                            throw new IllegalArgumentException(
                                "Destination position must be "
                                + "between 1 and "
                                + st.joinItems.size() + ".");
                        }
                        st.joinItems.clear();
                        for (JumboCore.Part part : parts) {
                            st.joinItems.add(partToJoin(part));
                        }
                        st.partNumber.setText(
                            String.valueOf(destination));
                        renderJoinList(act, st);
                        screen.announce("Timeline part moved "
                            + "to position " + destination + ".");
                    } catch (Exception e) {
                        screen.err(e.getMessage());
                    }
                }
            });
        dynButton(act, box,
            "Split timeline part at playhead inside it",
            new Ui.Action() {
                public void run() {
                    try {
                        int index = joinIndex(st);
                        JoinItem item = st.joinItems.get(index);
                        long partStartMs =
                            Math.round(item.start * 1000);
                        long offset = st.markers.playheadMs
                            - partStartMs;
                        List<JumboCore.Part> parts =
                            new ArrayList<JumboCore.Part>();
                        for (JoinItem each : st.joinItems) {
                            parts.add(joinToPart(each));
                        }
                        if (JumboCore.splitPart(parts, index,
                                offset) < 0) {
                            throw new IllegalArgumentException(
                                "Move the playhead inside this "
                                + "part first, not at its very "
                                + "start or end. Playhead is at "
                                + JumboCore.timeWords(
                                    st.markers.playheadMs) + ".");
                        }
                        st.joinItems.clear();
                        for (JumboCore.Part part : parts) {
                            st.joinItems.add(partToJoin(part));
                        }
                        renderJoinList(act, st);
                        screen.announce("Timeline part "
                            + (index + 1) + " split at "
                            + JumboCore.timeWords(
                                st.markers.playheadMs)
                            + ". Total parts "
                            + st.joinItems.size() + ".");
                    } catch (Exception e) {
                        screen.err(e.getMessage());
                    }
                }
            });
        dynButton(act, box, "Merge timeline part with next part",
            new Ui.Action() {
                public void run() {
                    try {
                        int index = joinIndex(st);
                        List<JumboCore.Part> parts =
                            new ArrayList<JumboCore.Part>();
                        for (JoinItem each : st.joinItems) {
                            parts.add(joinToPart(each));
                        }
                        if (!JumboCore.mergeWithNext(parts, index)) {
                            throw new IllegalArgumentException(
                                "These parts cannot merge into "
                                + "one. Merge needs the same file, "
                                + "the second part starting where "
                                + "the first ends, and no gap, "
                                + "crossfade, or different volume "
                                + "or speed.");
                        }
                        st.joinItems.clear();
                        for (JumboCore.Part part : parts) {
                            st.joinItems.add(partToJoin(part));
                        }
                        renderJoinList(act, st);
                        screen.announce("Parts merged. Total "
                            + "parts " + st.joinItems.size() + ".");
                    } catch (Exception e) {
                        screen.err(e.getMessage());
                    }
                }
            });
        dynButton(act, box, "Hear timeline length and parts",
            new Ui.Action() {
                public void run() {
                    List<JumboCore.Part> parts =
                        new ArrayList<JumboCore.Part>();
                    for (JoinItem each : st.joinItems) {
                        parts.add(joinToPart(each));
                    }
                    screen.announce("Timeline has "
                        + parts.size() + " parts, total length "
                        + JumboCore.timeWords(
                            JumboCore.timelineLengthMs(parts))
                        + ".");
                }
            });
    }

    private static void insertJoinFileAt(final MainActivity act,
            final AudioState st, final Uri uri, final int at) {
        st.screen.info("Checking that file, please wait");
        new Thread(new Runnable() {
            public void run() {
                final Probe probe = probeFile(act, uri);
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (act.isFinishing()) return;
                        if (!probe.hasAudio) {
                            st.screen.err("No audio was found "
                                + "in " + probe.name + ".");
                            return;
                        }
                        JoinItem item = new JoinItem();
                        item.uri = uri;
                        item.name = probe.name;
                        item.durationSec = probe.durationSec;
                        int pos = Math.max(0, Math.min(
                            st.joinItems.size(), at));
                        st.joinItems.add(pos, item);
                        renderJoinList(act, st);
                        st.screen.ok("File inserted at position "
                            + (pos + 1) + ": " + probe.name
                            + ". Total parts "
                            + st.joinItems.size() + ".");
                    }
                });
            }
        }, "bcw-join-insert").start();
    }

    private static SoundHost audioSoundHost(
            final MainActivity act, final AudioState st) {
        return new SoundHost() {
            public long durationMs() {
                return Math.round(st.durationSec * 1000);
            }
            public long selectionStartMs() {
                return st.markers.startMs;
            }
            public long selectionEndMs() {
                return st.markers.endMs;
            }
            public void previewDraft(
                    JumboCore.MusicTrack draftTrack,
                    JumboCore.EffectRegion draftEffect,
                    boolean silence, long fromMs, long toMs) {
                previewAudioDraft(act, st, draftTrack,
                    draftEffect, silence, fromMs, toMs);
            }
            public void previewRegion(long fromMs, long toMs) {
                playAudioRange(act, st, fromMs, toMs, false);
            }
            public void announce(String message) {
                st.screen.announce(message);
            }
            public void error(String message) {
                st.screen.err(message);
            }
        };
    }

    /**
     * Render a short processed preview (at most 90 seconds)
     * and play it. Draft track/effect are included with the
     * saved lists; silence preview removes silence in range.
     */
    private static void previewAudioDraft(final MainActivity act,
            final AudioState st,
            final JumboCore.MusicTrack draftTrack,
            final JumboCore.EffectRegion draftEffect,
            final boolean silence, long fromMs, long toMs) {
        if (st.uri == null) {
            st.screen.err("Pick an audio file first.");
            return;
        }
        if (st.exporting) {
            st.screen.err("Processing is already running. "
                + "Wait for it, or cancel it first.");
            return;
        }
        final long from = Math.max(0, fromMs);
        long to = toMs > from ? toMs
            : Math.round(st.durationSec * 1000);
        boolean capped = false;
        if (to - from > 90000) {
            to = from + 90000;
            capped = true;
        }
        final long toFinal = to;
        final boolean cappedFinal = capped;
        stopAudio(st);
        stopPreviewPlayer(st.previewPlayer);
        st.previewPlayer = null;
        st.exporting = true;
        st.cancelled = false;
        st.screen.info("Preparing preview, please wait");
        final Uri uri = st.uri;
        final List<JumboCore.MusicTrack> tracks =
            new ArrayList<JumboCore.MusicTrack>(st.musicTracks);
        if (draftTrack != null
                && !tracks.contains(draftTrack)) {
            tracks.add(draftTrack);
        }
        final List<JumboCore.EffectRegion> effects =
            new ArrayList<JumboCore.EffectRegion>(
                st.effectRegions);
        if (draftEffect != null
                && !effects.contains(draftEffect)) {
            effects.add(draftEffect);
        }
        final double threshold = silence
            ? st.soundControls.silenceThresholdDb() : 0;
        final long gapMs = silence
            ? st.soundControls.silenceGapMs() : 0;
        final long padMs = silence
            ? st.soundControls.silencePadMs() : 0;
        final boolean edgesOnly = silence
            && st.soundControls.silenceEdgesOnly();
        new Thread(new Runnable() {
            public void run() {
                File wav = null;
                String error = null;
                PcmInfo pcm = null;
                try {
                    pcm = decodeToPcm(act, st, uri,
                        from * 1000, toFinal * 1000, null);
                    if (silence) {
                        List<long[]> ranges = silenceKeepRanges(
                            st, pcm, threshold, gapMs, padMs,
                            edgesOnly);
                        if (ranges.isEmpty()) {
                            throw new ExportException(
                                "Only silence was found there. "
                                + "Lower the silence threshold "
                                + "number, for example minus 55.");
                        }
                        PcmInfo cut = applySilenceRanges(act, st,
                            pcm, ranges, null);
                        pcm.delete();
                        pcm = cut;
                    } else {
                        PcmInfo designed = applySoundDesign(act,
                            st, pcm, tracks, effects, from, null);
                        if (designed != pcm) pcm.delete();
                        pcm = designed;
                    }
                    wav = writeWavFile(act, st, pcm, "", "", "",
                        null);
                    pcm = null;
                } catch (ExportException e) {
                    error = e.getMessage();
                } catch (Exception e) {
                    error = "Preview could not be prepared.";
                } finally {
                    if (pcm != null) pcm.delete();
                    st.exporting = false;
                }
                final File wavFinal = wav;
                final String err = error;
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (act.isFinishing()) {
                            if (wavFinal != null) {
                                wavFinal.delete();
                            }
                            return;
                        }
                        if (err != null) {
                            st.screen.err(err);
                            return;
                        }
                        try {
                            st.previewPlayer = playPreviewFile(
                                act, wavFinal,
                                "Playing processed preview from "
                                + JumboCore.timeWords(from)
                                + " to "
                                + JumboCore.timeWords(toFinal)
                                + (cappedFinal
                                    ? ". Preview is capped at "
                                        + "90 seconds."
                                    : "."),
                                new Runnable() {
                                    public void run() {
                                        wavFinal.delete();
                                    }
                                });
                        } catch (Exception e) {
                            wavFinal.delete();
                            st.screen.err("Preview could not "
                                + "be played.");
                        }
                    }
                });
            }
        }, "bcw-jumbo-preview").start();
    }

    private static String audioConversionWords(AudioState st) {
        if (st.uri == null) {
            throw new IllegalArgumentException(
                "Pick an audio file first.");
        }
        AudioSettings s = parseAudioSettings(st);
        StringBuilder words = new StringBuilder();
        words.append("Input: ").append(st.name).append(", ")
            .append(codecWords(st.inputCodec));
        if (st.inputBitrateKbps > 0) {
            words.append(", ").append(st.inputBitrateKbps)
                .append(" kbps");
        }
        if (st.inputSampleRate > 0) {
            words.append(", sample rate ")
                .append(st.inputSampleRate);
        }
        if (st.inputChannels > 0) {
            words.append(", total ").append(st.inputChannels)
                .append(st.inputChannels == 1
                    ? " channel" : " channels");
        }
        words.append(". Output: ").append(formatWords(s.format));
        int outBitrate = s.format == 4 ? 12
            : s.format == 5 ? 24 : s.bitrateKbps;
        if (s.format != 1) {
            words.append(", ").append(outBitrate).append(" kbps");
        } else {
            words.append(", uncompressed PCM");
        }
        int outRate = s.format == 4 ? 8000
            : s.format == 5 ? 16000
            : s.sampleRate > 0 ? s.sampleRate
            : st.inputSampleRate;
        if (outRate > 0) {
            words.append(", sample rate ").append(outRate);
        }
        int outChannels = s.format == 4 || s.format == 5 ? 1
            : s.channels > 0 ? s.channels
            : Math.min(2, Math.max(1, st.inputChannels));
        words.append(", total ").append(outChannels)
            .append(outChannels == 1 ? " channel" : " channels");
        words.append(". Cut is exact at your markers. ");
        String warning = JumboCore.qualityWarning(0, 0, 0, 0,
            0, 0, st.inputBitrateKbps, outBitrate, false);
        if (s.format == 4 || s.format == 5) {
            warning = (warning.isEmpty() ? "" : warning + " ")
                + "AMR is voice only, mono, and music will "
                + "sound poor.";
        }
        if (!warning.isEmpty()) words.append(warning);
        return words.toString();
    }

    private static boolean confirmAudioQuality(AudioState st) {
        String warning;
        try {
            AudioSettings s = parseAudioSettings(st);
            int outBitrate = s.format == 4 ? 12
                : s.format == 5 ? 24 : s.bitrateKbps;
            warning = JumboCore.qualityWarning(0, 0, 0, 0,
                0, 0, st.inputBitrateKbps, outBitrate, false);
            if (s.format == 4 || s.format == 5) {
                warning = (warning.isEmpty() ? "" : warning + " ")
                    + "AMR is voice only, mono, and music "
                    + "will sound poor.";
            }
        } catch (Exception e) {
            return true;
        }
        if (warning.isEmpty()) {
            st.qualityConfirmPending = false;
            return true;
        }
        if (!st.qualityConfirmPending) {
            st.qualityConfirmPending = true;
            st.screen.err(warning + " Tap the same export "
                + "button again to continue, or raise quality.");
            return false;
        }
        st.qualityConfirmPending = false;
        return true;
    }

    /** Assemble timeline parts with gap/crossfade/volume/fade. */
    private static PcmInfo assembleJoinItems(MainActivity act,
            EditorState st, List<JoinItem> items,
            Progress progress) throws Exception {
        List<PcmInfo> decoded = new ArrayList<PcmInfo>();
        int targetRate = 0;
        int targetChannels = 1;
        for (int i = 0; i < items.size(); i++) {
            JoinItem item = items.get(i);
            long startUs = Math.round(item.start * 1000000);
            long endUs = item.end > item.start
                ? Math.round(item.end * 1000000)
                : Long.MAX_VALUE / 4;
            PcmInfo pcm = decodeToPcm(act, st, item.uri,
                startUs, endUs, subProgress(progress,
                    i * 45 / items.size(),
                    (i + 1) * 45 / items.size()));
            if (item.speedPercent != 100) {
                PcmInfo sped = processSpeedPitch(act, st, pcm,
                    item.speedPercent / 100.0, 0, null);
                if (sped != pcm) pcm.delete();
                pcm = sped;
            }
            decoded.add(pcm);
            targetRate = Math.max(targetRate, pcm.rate);
            targetChannels = Math.max(targetChannels,
                Math.min(2, pcm.channels));
        }
        targetRate = Math.min(48000, targetRate);
        List<JumboDsp.Segment> segments =
            new ArrayList<JumboDsp.Segment>();
        for (int i = 0; i < items.size(); i++) {
            PcmInfo matched = processResampleChannels(act, st,
                decoded.get(i), targetRate, targetChannels, null);
            if (matched != decoded.get(i)) {
                decoded.get(i).delete();
            }
            JoinItem item = items.get(i);
            JumboDsp.Segment segment = new JumboDsp.Segment();
            segment.pcm = toJumboPcm(matched);
            segment.gapBeforeMs = item.gapBeforeMs;
            segment.crossfadeMs = item.crossfadeMs;
            segment.volumePercent = item.volumePercent;
            segment.fadeInMs = item.fadeInMs;
            segment.fadeOutMs = item.fadeOutMs;
            segments.add(segment);
        }
        try {
            File outFile = tempFile(act, ".pcm");
            JumboDsp.Pcm joined = JumboDsp.assemble(segments,
                outFile, jumboProgress(st,
                    subProgress(progress, 45, 100)));
            return fromJumboPcm(joined);
        } finally {
            for (JumboDsp.Segment segment : segments) {
                segment.pcm.file.delete();
            }
        }
    }

    private static boolean joinNeedsAssemble(List<JoinItem> items) {
        for (JoinItem item : items) {
            if (item.gapBeforeMs > 0 || item.crossfadeMs > 0
                    || item.volumePercent != 100
                    || item.fadeInMs > 0 || item.fadeOutMs > 0
                    || item.speedPercent != 100) {
                return true;
            }
        }
        return false;
    }

    private static void exportAudioJumbo(final MainActivity act,
            final AudioState st) {
        final double[] sel;
        final AudioSettings settings;
        try {
            sel = audioSelection(st);
            settings = parseAudioSettings(st);
        } catch (IllegalArgumentException e) {
            st.screen.err(e.getMessage());
            return;
        }
        if (!confirmAudioQuality(st)) return;
        snapshotSettings(st);
        final Uri uri = st.uri;
        final List<JoinItem> items =
            new ArrayList<JoinItem>(st.joinItems);
        final List<JumboCore.MusicTrack> tracks =
            new ArrayList<JumboCore.MusicTrack>(st.musicTracks);
        final List<JumboCore.EffectRegion> effects =
            new ArrayList<JumboCore.EffectRegion>(
                st.effectRegions);
        String outName = sanitizeBase(st.name, "audio")
            + "-jumbo" + formatExt(settings.format);
        startExport(act, st,
            "Exporting Jumbo timeline, music and effects as "
                + formatWords(settings.format),
            outName, formatMime(settings.format),
            new ExportWork() {
                public File run(Progress progress)
                        throws Exception {
                    PcmInfo main;
                    long offsetMs;
                    if (!items.isEmpty()) {
                        main = assembleJoinItems(act, st, items,
                            subProgress(progress, 0, 35));
                        offsetMs = 0;
                    } else {
                        main = decodeToPcm(act, st, uri,
                            Math.round(sel[0] * 1000000),
                            Math.round(sel[1] * 1000000),
                            subProgress(progress, 0, 35));
                        offsetMs = Math.round(sel[0] * 1000);
                    }
                    // Effects and music first, on the timeline
                    // the user marked; then global settings.
                    PcmInfo designed = applySoundDesign(act, st,
                        main, tracks, effects, offsetMs,
                        subProgress(progress, 35, 70));
                    if (designed != main) main.delete();
                    main = applyAudioSettings(act, st, designed,
                        settings, true,
                        subProgress(progress, 70, 92));
                    return encodeAudioSettings(act, st, main,
                        settings, subProgress(progress, 92, 100));
                }
            });
    }

    private static void analyzeSilenceAudio(
            final MainActivity act, final AudioState st) {
        final double[] sel;
        try {
            sel = audioSelection(st);
        } catch (IllegalArgumentException e) {
            st.screen.err(e.getMessage());
            return;
        }
        if (st.exporting) {
            st.screen.err("Processing is already running.");
            return;
        }
        st.exporting = true;
        st.cancelled = false;
        st.screen.info("Analyzing silence, please wait");
        final Uri uri = st.uri;
        final double threshold =
            st.soundControls.silenceThresholdDb();
        final long gapMs = st.soundControls.silenceGapMs();
        final long padMs = st.soundControls.silencePadMs();
        final boolean edgesOnly =
            st.soundControls.silenceEdgesOnly();
        new Thread(new Runnable() {
            public void run() {
                String words = null;
                String error = null;
                PcmInfo pcm = null;
                try {
                    pcm = decodeToPcm(act, st, uri,
                        Math.round(sel[0] * 1000000),
                        Math.round(sel[1] * 1000000), null);
                    List<long[]> ranges = silenceKeepRanges(st,
                        pcm, threshold, gapMs, padMs, edgesOnly);
                    long original = Math.round(
                        pcm.frames * 1000.0 / pcm.rate);
                    words = silenceWords(ranges, original);
                } catch (Exception e) {
                    error = e.getMessage();
                } finally {
                    if (pcm != null) pcm.delete();
                    st.exporting = false;
                }
                final String result = words;
                final String err = error;
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (act.isFinishing()) return;
                        if (result != null) {
                            st.soundControls.silenceInfo
                                .setText(result);
                            st.screen.ok(result);
                        } else {
                            st.screen.err(err == null
                                ? "Silence could not be analyzed."
                                : err);
                        }
                    }
                });
            }
        }, "bcw-silence-analyze").start();
    }

    private static void exportAudioSilenceRemoved(
            final MainActivity act, final AudioState st) {
        final double[] sel;
        final AudioSettings settings;
        try {
            sel = audioSelection(st);
            settings = parseAudioSettings(st);
        } catch (IllegalArgumentException e) {
            st.screen.err(e.getMessage());
            return;
        }
        if (!confirmAudioQuality(st)) return;
        snapshotSettings(st);
        final Uri uri = st.uri;
        final double threshold =
            st.soundControls.silenceThresholdDb();
        final long gapMs = st.soundControls.silenceGapMs();
        final long padMs = st.soundControls.silencePadMs();
        final boolean edgesOnly =
            st.soundControls.silenceEdgesOnly();
        String outName = sanitizeBase(st.name, "audio")
            + "-silence-removed" + formatExt(settings.format);
        startExport(act, st,
            "Exporting selected part with silence removed as "
                + formatWords(settings.format),
            outName, formatMime(settings.format),
            new ExportWork() {
                public File run(Progress progress)
                        throws Exception {
                    PcmInfo pcm = decodeToPcm(act, st, uri,
                        Math.round(sel[0] * 1000000),
                        Math.round(sel[1] * 1000000),
                        subProgress(progress, 0, 40));
                    List<long[]> ranges = silenceKeepRanges(st,
                        pcm, threshold, gapMs, padMs, edgesOnly);
                    if (ranges.isEmpty()) {
                        pcm.delete();
                        throw new ExportException(
                            "Only silence was found there. "
                            + "Lower the silence threshold "
                            + "number, for example minus 55.");
                    }
                    PcmInfo cut = applySilenceRanges(act, st, pcm,
                        ranges, subProgress(progress, 40, 55));
                    pcm.delete();
                    // Global silence setting already done here;
                    // do not run it twice.
                    settings.silenceMode = 0;
                    cut = applyAudioSettings(act, st, cut,
                        settings, true,
                        subProgress(progress, 55, 92));
                    return encodeAudioSettings(act, st, cut,
                        settings, subProgress(progress, 92, 100));
                }
            });
    }

    private static final int[][] PICTURE_SIZES = {
        {854, 480}, {1280, 720}, {1920, 1080},
        {720, 1280}, {1080, 1920}, {1080, 1080}};
    private static final int[] PICTURE_FPS = {24, 25, 30, 60};
    private static final int[] PICTURE_VIDEO_KBPS =
        {1500, 3000, 5000, 8000, 12000};
    private static final int[] PICTURE_AUDIO_KBPS =
        {96, 128, 192, 256, 320};

    private static void addAudioToVideoControls(
            final MainActivity act, Ui.Screen screen,
            Filter filter, final AudioState st) {
        LinearLayout box = container(screen);
        filter.register(box, "audio video picture size quality "
            + "youtube export");
        st.pictureSizeSpinner = boxSpinner(act, box, st,
            "Video size", new String[]{
                "854 by 480, wide, smaller file",
                "1280 by 720, wide, YouTube HD",
                "1920 by 1080, wide, YouTube full HD",
                "720 by 1280, tall",
                "1080 by 1920, tall, shorts and reels",
                "1080 by 1080, square"});
        st.pictureSizeSpinner.setSelection(1);
        st.pictureFpsSpinner = boxSpinner(act, box, st,
            "Video frames per second", new String[]{
                "24 frames per second",
                "25 frames per second",
                "30 frames per second",
                "60 frames per second, larger file"});
        st.pictureFpsSpinner.setSelection(2);
        st.pictureVideoBitrateSpinner = boxSpinner(act, box, st,
            "Video quality bitrate", new String[]{
                "1500 kbps, smaller file",
                "3000 kbps",
                "5000 kbps, good for 720p",
                "8000 kbps, good for 1080p",
                "12000 kbps, best, large file"});
        st.pictureVideoBitrateSpinner.setSelection(2);
        st.pictureAudioBitrateSpinner = boxSpinner(act, box, st,
            "Video sound bitrate", new String[]{
                "96 kbps", "128 kbps", "192 kbps",
                "256 kbps", "320 kbps, best"});
        st.pictureAudioBitrateSpinner.setSelection(2);
        st.pictureGapSpinner = boxSpinner(act, box, st,
            "Time with no picture", new String[]{
                "Black screen in gaps",
                "Extend previous picture over gaps"});
        dynButton(act, box,
            "Export video from audio and pictures",
            new Ui.Action() {
                public void run() {
                    exportAudioToVideo(act, st);
                }
            });
        boxHint(act, box, "Output is MP4 H.264 video with AAC "
            + "sound, suitable for YouTube. The selected audio "
            + "part is used, with your music tracks and effects "
            + "applied. Picture times are on the whole audio "
            + "file timeline.");
    }

    private static void exportAudioToVideo(
            final MainActivity act, final AudioState st) {
        if (ApiClient.isAdmin()) {
            st.screen.err("Making video is in BCW Tools Pro. "
                + "This Admin app does not carry the video "
                + "engine.");
            return;
        }
        final double[] sel;
        try {
            sel = audioSelection(st);
            if (st.pictures.isEmpty()) {
                throw new IllegalArgumentException(
                    "Add at least one picture first.");
            }
            JumboCore.validatePictures(st.pictures,
                Math.round(st.durationSec * 1000));
        } catch (IllegalArgumentException e) {
            st.screen.err(e.getMessage());
            return;
        }
        snapshotSettings(st);
        final Uri uri = st.uri;
        final List<JumboCore.PicturePart> pictures =
            new ArrayList<JumboCore.PicturePart>(st.pictures);
        Collections.sort(pictures,
            new Comparator<JumboCore.PicturePart>() {
                public int compare(JumboCore.PicturePart a,
                        JumboCore.PicturePart b) {
                    return Long.compare(a.startMs, b.startMs);
                }
            });
        final List<JumboCore.MusicTrack> tracks =
            new ArrayList<JumboCore.MusicTrack>(st.musicTracks);
        final List<JumboCore.EffectRegion> effects =
            new ArrayList<JumboCore.EffectRegion>(
                st.effectRegions);
        final int[] size = PICTURE_SIZES[Math.max(0, Math.min(
            PICTURE_SIZES.length - 1,
            st.pictureSizeSpinner.getSelectedItemPosition()))];
        final int fps = PICTURE_FPS[Math.max(0, Math.min(
            PICTURE_FPS.length - 1,
            st.pictureFpsSpinner.getSelectedItemPosition()))];
        final int videoKbps = PICTURE_VIDEO_KBPS[Math.max(0,
            Math.min(PICTURE_VIDEO_KBPS.length - 1,
                st.pictureVideoBitrateSpinner
                    .getSelectedItemPosition()))];
        final int audioKbps = PICTURE_AUDIO_KBPS[Math.max(0,
            Math.min(PICTURE_AUDIO_KBPS.length - 1,
                st.pictureAudioBitrateSpinner
                    .getSelectedItemPosition()))];
        final boolean extendGaps =
            st.pictureGapSpinner.getSelectedItemPosition() == 1;
        final long selStartMs = Math.round(sel[0] * 1000);
        final long selEndMs = Math.round(sel[1] * 1000);
        String outName = sanitizeBase(st.name, "audio")
            + "-video.mp4";
        startExport(act, st,
            "Making MP4 video " + size[0] + " by " + size[1]
                + " from audio and total " + pictures.size()
                + " pictures",
            outName, "video/mp4", new ExportWork() {
                public File run(Progress progress)
                        throws Exception {
                    // Render soundtrack with music/effects.
                    PcmInfo main = decodeToPcm(act, st, uri,
                        selStartMs * 1000, selEndMs * 1000,
                        subProgress(progress, 0, 25));
                    PcmInfo designed = applySoundDesign(act, st,
                        main, tracks, effects, selStartMs,
                        subProgress(progress, 25, 45));
                    if (designed != main) main.delete();
                    AudioSettings audioSettings =
                        new AudioSettings();
                    audioSettings.format = 0;
                    audioSettings.bitrateKbps = audioKbps;
                    File soundtrack = encodeAudioSettings(act, st,
                        designed, audioSettings,
                        subProgress(progress, 45, 55));
                    try {
                        TransformSound soundtrackItem =
                            new TransformSound();
                        soundtrackItem.uri =
                            Uri.fromFile(soundtrack);
                        soundtrackItem.volume = 100;
                        soundtrackItem.repeat = false;
                        soundtrackItem.durationSec =
                            (selEndMs - selStartMs) / 1000.0;
                        soundtrackItem.totalSec =
                            soundtrackItem.durationSec;
                        List<TransformItem> pictureItems =
                            buildPictureItems(pictures, selStartMs,
                                selEndMs, fps, extendGaps);
                        VideoSettings videoSettings =
                            new VideoSettings();
                        videoSettings.outWidth = size[0];
                        videoSettings.outHeight = size[1];
                        videoSettings.background = 0;
                        videoSettings.fps = fps;
                        videoSettings.videoBitrateKbps =
                            videoKbps;
                        videoSettings.audioBitrateKbps =
                            audioKbps;
                        videoSettings.mute = true;
                        VideoState pictureState =
                            new VideoState();
                        pictureState.width = size[0];
                        pictureState.height = size[1];
                        return TransformEngine.run(act,
                            pictureState, videoSettings,
                            pictureItems, soundtrackItem, null,
                            null,
                            (selEndMs - selStartMs) / 1000.0,
                            subProgress(progress, 55, 100));
                    } finally {
                        soundtrack.delete();
                    }
                }
            });
    }

    private static List<TransformItem> buildPictureItems(
            List<JumboCore.PicturePart> pictures, long selStartMs,
            long selEndMs, int fps, boolean extendGaps) {
        List<TransformItem> items =
            new ArrayList<TransformItem>();
        long cursor = selStartMs;
        for (int i = 0; i < pictures.size(); i++) {
            JumboCore.PicturePart part = pictures.get(i);
            long start = Math.max(selStartMs, part.startMs);
            long end = Math.min(selEndMs, part.endMs);
            if (end <= selStartMs || start >= selEndMs) {
                continue;
            }
            if (start > cursor) {
                if (extendGaps && !items.isEmpty()) {
                    TransformItem previous =
                        items.get(items.size() - 1);
                    previous.imageDurationUs +=
                        (start - cursor) * 1000;
                } else {
                    TransformItem gap = new TransformItem();
                    gap.gapUs = (start - cursor) * 1000;
                    items.add(gap);
                }
            }
            long itemEnd = end;
            if (extendGaps && i == pictures.size() - 1
                    && end < selEndMs) {
                itemEnd = selEndMs;
            }
            TransformItem item = new TransformItem();
            item.uri = Uri.parse(part.uri);
            item.name = part.name;
            item.removeAudio = true;
            item.imageDurationUs =
                Math.max(1000, (itemEnd - start) * 1000);
            item.frameRate = fps;
            item.movement = part.movement;
            item.movementPercent = part.movementPercent;
            item.pictureFit = part.fit;
            items.add(item);
            cursor = itemEnd;
        }
        if (cursor < selEndMs && !items.isEmpty()) {
            TransformItem gap = new TransformItem();
            gap.gapUs = (selEndMs - cursor) * 1000;
            items.add(gap);
        }
        if (items.isEmpty()) {
            throw new IllegalArgumentException(
                "No picture falls inside the selected part. "
                + "Move a picture time inside the selection.");
        }
        return items;
    }

    private static void analyzeAudio(final MainActivity act,
            final AudioState st) {
        final double[] sel;
        try {
            sel = audioSelection(st);
        } catch (IllegalArgumentException e) {
            st.screen.err(e.getMessage());
            return;
        }
        if (st.exporting) {
            st.screen.err("An export is already running. "
                + "Please wait, or tap Cancel export first.");
            return;
        }
        st.exporting = true;
        st.cancelled = false;
        st.screen.info("Checking sound levels, please wait");
        final Uri uri = st.uri;
        new Thread(new Runnable() {
            public void run() {
                String words = null;
                String error = null;
                PcmInfo pcm = null;
                try {
                    pcm = decodeToPcm(act, st, uri,
                        Math.round(sel[0] * 1000000),
                        Math.round(sel[1] * 1000000), null);
                    words = analyzePcmWords(st, pcm);
                } catch (ExportException e) {
                    error = e.getMessage();
                } catch (Exception e) {
                    error = "Sound levels could not be checked "
                        + "for that file.";
                } finally {
                    if (pcm != null) pcm.delete();
                    st.exporting = false;
                }
                final String result = words;
                final String err = error;
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (act.isFinishing()) return;
                        if (result != null) {
                            st.levelsInfo.setText(
                                "Sound levels: " + result);
                            st.screen.ok("Sound levels. " + result);
                        } else if (err != null) {
                            st.screen.err(err);
                        }
                    }
                });
            }
        }, "bcw-audio-levels").start();
    }

    private static void saveAudioProject(MainActivity act,
            AudioState st) {
        if (st.uri == null) {
            st.screen.err("Pick an audio file first, then save "
                + "the project.");
            return;
        }
        try {
            JSONObject root = settingsJson(st);
            root.put("uri", st.uri.toString());
            root.put("name", st.name);
            if (st.backgroundUri != null) {
                root.put("backgroundUri",
                    st.backgroundUri.toString());
                root.put("backgroundName", st.backgroundName);
            }
            JSONArray join = new JSONArray();
            for (JoinItem item : st.joinItems) {
                JSONObject o = new JSONObject();
                o.put("uri", item.uri.toString());
                o.put("name", item.name);
                o.put("start", item.start);
                o.put("end", item.end);
                o.put("duration", item.durationSec);
                o.put("gapMs", item.gapBeforeMs);
                o.put("crossfadeMs", item.crossfadeMs);
                o.put("volume", item.volumePercent);
                o.put("fadeInMs", item.fadeInMs);
                o.put("fadeOutMs", item.fadeOutMs);
                o.put("speed", item.speedPercent);
                join.put(o);
            }
            root.put("join", join);
            root.put("jumbo", jumboDesignJson(st));
            ApiClient.putPref(act, AUDIO_PROJECT_KEY,
                root.toString());
            st.screen.ok("Audio project saved: " + st.name
                + ", with all settings and total "
                + st.joinItems.size() + " Merge items.");
        } catch (Exception e) {
            st.screen.err("The project could not be saved.");
        }
    }

    private static void openAudioProject(final MainActivity act,
            final AudioState st) {
        String raw = ApiClient.pref(act, AUDIO_PROJECT_KEY);
        if (raw.isEmpty()) {
            st.screen.info("No saved audio project yet. "
                + "Save one first.");
            return;
        }
        try {
            JSONObject root = new JSONObject(raw);
            applySettingsJson(st, root);
            st.joinItems.clear();
            JSONArray join = root.optJSONArray("join");
            if (join != null) {
                for (int i = 0; i < join.length(); i++) {
                    JSONObject o = join.optJSONObject(i);
                    if (o == null) continue;
                    JoinItem item = new JoinItem();
                    item.uri = Uri.parse(o.optString("uri", ""));
                    item.name = o.optString("name", "audio");
                    item.start = o.optDouble("start", 0);
                    item.end = o.optDouble("end", 0);
                    item.durationSec = o.optDouble("duration", 0);
                    item.gapBeforeMs = o.optLong("gapMs", 0);
                    item.crossfadeMs =
                        o.optLong("crossfadeMs", 0);
                    item.volumePercent =
                        o.optDouble("volume", 100);
                    item.fadeInMs = o.optLong("fadeInMs", 0);
                    item.fadeOutMs = o.optLong("fadeOutMs", 0);
                    item.speedPercent = o.optDouble("speed", 100);
                    st.joinItems.add(item);
                }
            }
            renderJoinList(act, st);
            applyJumboDesignJson(st, root.optJSONObject("jumbo"));
            if (st.soundControls != null) {
                st.soundControls.refreshMusicList();
                st.soundControls.refreshEffectList();
            }
            if (st.pictureControls != null) {
                st.pictureControls.refresh(st);
            }
            String bg = root.optString("backgroundUri", "");
            if (!bg.isEmpty()) {
                st.backgroundUri = Uri.parse(bg);
                st.backgroundName =
                    root.optString("backgroundName", "background");
                st.backgroundInfo.setText("Background sound: "
                    + st.backgroundName);
            }
            String uri = root.optString("uri", "");
            if (!uri.isEmpty()) {
                st.preserveTrimOnce = true;
                loadAudio(act, st, Uri.parse(uri));
            }
            st.screen.ok("Saved audio project opened: "
                + root.optString("name", "audio")
                + ". Settings and Merge list restored.");
        } catch (Exception e) {
            st.screen.err("The saved project could not be "
                + "opened. It may be damaged; save a new one.");
        }
    }

    private static void hideProcessing(MainActivity act,
            EditorState st) {
        if (st.job != null && st.job.running) {
            act.navShowScreen(jumboJobScreen(act, st.job.id));
        } else if (JumboJobs.latest() != null) {
            act.navShowScreen(jumboJobScreen(act, JumboJobs.latest().id));
        } else {
            st.screen.info("No processing is running. When an "
                + "export starts, it keeps running if you leave "
                + "this screen, and progress stays in the "
                + "notification shade.");
        }
    }

    private static JSONObject jumboDesignJson(EditorState st)
            throws Exception {
        JSONObject root = new JSONObject();
        JSONArray tracks = new JSONArray();
        for (JumboCore.MusicTrack track : st.musicTracks) {
            JSONObject o = new JSONObject();
            o.put("uri", track.uri);
            o.put("name", track.name);
            o.put("credit", track.credit);
            o.put("sourceStartMs", track.sourceStartMs);
            o.put("sourceEndMs", track.sourceEndMs);
            o.put("timelineStartMs", track.timelineStartMs);
            o.put("timelineEndMs", track.timelineEndMs);
            o.put("volume", track.volumePercent);
            o.put("fadeInMs", track.fadeInMs);
            o.put("fadeOutMs", track.fadeOutMs);
            o.put("repeat", track.repeat);
            o.put("duck", track.duckEnabled);
            o.put("duckPercent", track.duckPercent);
            o.put("duckThreshold", track.duckThresholdDb);
            o.put("duckAttack", track.duckAttackMs);
            o.put("duckRelease", track.duckReleaseMs);
            JSONArray points = new JSONArray();
            for (JumboCore.AutomationPoint point
                    : track.automation) {
                JSONObject p = new JSONObject();
                p.put("atMs", point.atMs);
                p.put("volume", point.volumePercent);
                points.put(p);
            }
            o.put("automation", points);
            tracks.put(o);
        }
        root.put("tracks", tracks);
        JSONArray effects = new JSONArray();
        for (JumboCore.EffectRegion e : st.effectRegions) {
            JSONObject o = new JSONObject();
            o.put("type", e.effect);
            o.put("startMs", e.startMs);
            o.put("endMs", e.endMs);
            o.put("wet", e.wetPercent);
            o.put("dry", e.dryPercent);
            o.put("delay", e.delayMs);
            o.put("feedback", e.feedbackPercent);
            o.put("repeats", e.repeats);
            o.put("damping", e.dampingPercent);
            o.put("room", e.roomSizePercent);
            o.put("preDelay", e.preDelayMs);
            o.put("rate", e.rateHz);
            o.put("depth", e.depthPercent);
            o.put("drive", e.drivePercent);
            o.put("bass", e.bassDb);
            o.put("treble", e.trebleDb);
            o.put("threshold", e.thresholdDb);
            o.put("ratio", e.ratio);
            o.put("attack", e.attackMs);
            o.put("release", e.releaseMs);
            o.put("makeup", e.makeupDb);
            o.put("strength", e.strengthPercent);
            o.put("floor", e.floorPercent);
            o.put("bits", e.bits);
            o.put("width", e.widthPercent);
            o.put("pan", e.panPercent);
            o.put("hum", e.humHz);
            o.put("tail", e.tailSpill);
            o.put("edge", e.edgeFadeMs);
            effects.put(o);
        }
        root.put("effects", effects);
        if (st instanceof AudioState) {
            JSONArray pictures = new JSONArray();
            for (JumboCore.PicturePart part
                    : ((AudioState) st).pictures) {
                JSONObject o = new JSONObject();
                o.put("uri", part.uri);
                o.put("name", part.name);
                o.put("startMs", part.startMs);
                o.put("endMs", part.endMs);
                o.put("movement", part.movement);
                o.put("movementPercent", part.movementPercent);
                o.put("fit", part.fit);
                pictures.put(o);
            }
            root.put("pictures", pictures);
        }
        return root;
    }

    private static void applyJumboDesignJson(EditorState st,
            JSONObject root) {
        st.musicTracks.clear();
        st.effectRegions.clear();
        if (st instanceof AudioState) {
            ((AudioState) st).pictures.clear();
        }
        if (root == null) return;
        JSONArray tracks = root.optJSONArray("tracks");
        if (tracks != null) {
            for (int i = 0; i < tracks.length(); i++) {
                JSONObject o = tracks.optJSONObject(i);
                if (o == null) continue;
                JumboCore.MusicTrack track =
                    new JumboCore.MusicTrack();
                track.uri = o.optString("uri", "");
                track.name = o.optString("name", "music");
                track.credit = o.optString("credit", "");
                track.sourceStartMs =
                    o.optLong("sourceStartMs", 0);
                track.sourceEndMs = o.optLong("sourceEndMs", 0);
                track.timelineStartMs =
                    o.optLong("timelineStartMs", -1);
                track.timelineEndMs = o.optLong("timelineEndMs", -1);
                track.volumePercent = o.optDouble("volume", 30);
                track.fadeInMs = o.optLong("fadeInMs", 1000);
                track.fadeOutMs = o.optLong("fadeOutMs", 1000);
                track.repeat = o.optBoolean("repeat", true);
                track.duckEnabled = o.optBoolean("duck", true);
                track.duckPercent =
                    o.optDouble("duckPercent", 55);
                track.duckThresholdDb =
                    o.optDouble("duckThreshold", -32);
                track.duckAttackMs = o.optLong("duckAttack", 80);
                track.duckReleaseMs =
                    o.optLong("duckRelease", 450);
                JSONArray points = o.optJSONArray("automation");
                if (points != null) {
                    for (int j = 0; j < points.length(); j++) {
                        JSONObject p = points.optJSONObject(j);
                        if (p == null) continue;
                        track.automation.add(
                            new JumboCore.AutomationPoint(
                                p.optLong("atMs", 0),
                                p.optDouble("volume", 30)));
                    }
                }
                if (!track.uri.isEmpty()) {
                    st.musicTracks.add(track);
                }
            }
        }
        JSONArray effects = root.optJSONArray("effects");
        if (effects != null) {
            for (int i = 0; i < effects.length(); i++) {
                JSONObject o = effects.optJSONObject(i);
                if (o == null) continue;
                JumboCore.EffectRegion e =
                    new JumboCore.EffectRegion();
                e.effect = o.optInt("type", JumboCore.EFFECT_ECHO);
                e.startMs = o.optLong("startMs", 0);
                e.endMs = o.optLong("endMs", 0);
                e.wetPercent = o.optDouble("wet", 35);
                e.dryPercent = o.optDouble("dry", 100);
                e.delayMs = o.optLong("delay", 280);
                e.feedbackPercent = o.optDouble("feedback", 45);
                e.repeats = o.optInt("repeats", 4);
                e.dampingPercent = o.optDouble("damping", 35);
                e.roomSizePercent = o.optDouble("room", 55);
                e.preDelayMs = o.optDouble("preDelay", 25);
                e.rateHz = o.optDouble("rate", 0.8);
                e.depthPercent = o.optDouble("depth", 45);
                e.drivePercent = o.optDouble("drive", 40);
                e.bassDb = o.optDouble("bass", 0);
                e.trebleDb = o.optDouble("treble", 0);
                e.thresholdDb = o.optDouble("threshold", -18);
                e.ratio = o.optDouble("ratio", 3);
                e.attackMs = o.optDouble("attack", 10);
                e.releaseMs = o.optDouble("release", 180);
                e.makeupDb = o.optDouble("makeup", 0);
                e.strengthPercent = o.optDouble("strength", 48);
                e.floorPercent = o.optDouble("floor", 22);
                e.bits = o.optInt("bits", 8);
                e.widthPercent = o.optDouble("width", 100);
                e.panPercent = o.optDouble("pan", 0);
                e.humHz = o.optInt("hum", 50);
                e.tailSpill = o.optBoolean("tail", true);
                e.edgeFadeMs = o.optLong("edge", 12);
                st.effectRegions.add(e);
            }
        }
        if (st instanceof AudioState) {
            JSONArray pictures = root.optJSONArray("pictures");
            if (pictures != null) {
                for (int i = 0; i < pictures.length(); i++) {
                    JSONObject o = pictures.optJSONObject(i);
                    if (o == null) continue;
                    JumboCore.PicturePart part =
                        new JumboCore.PicturePart();
                    part.uri = o.optString("uri", "");
                    part.name = o.optString("name", "picture");
                    part.startMs = o.optLong("startMs", 0);
                    part.endMs = o.optLong("endMs", 0);
                    part.movement = o.optInt("movement",
                        JumboCore.MOVE_ZOOM_IN);
                    part.movementPercent =
                        o.optDouble("movementPercent", 8);
                    part.fit = o.optInt("fit", 0);
                    if (!part.uri.isEmpty()) {
                        ((AudioState) st).pictures.add(part);
                    }
                }
            }
        }
    }

    private static double fieldNumQuiet(EditText field) {
        try {
            return NativeTools.parseNum(field);
        } catch (Exception e) {
            return 0;
        }
    }

    private static void exportAudioM4a(final MainActivity act,
            final AudioState st) {
        final double[] sel;
        try {
            sel = audioSelection(st);
        } catch (IllegalArgumentException e) {
            st.screen.err(e.getMessage());
            return;
        }
        final Uri uri = st.uri;
        final long startUs = Math.round(sel[0] * 1000000);
        final long endUs = Math.round(sel[1] * 1000000);
        String outName = sanitizeBase(st.name, "audio") + "-trimmed.m4a";
        startExport(act, st, "Exporting trimmed audio as M4A",
            outName, "audio/mp4", new ExportWork() {
                public File run(Progress progress) throws Exception {
                    return copyAudioToM4a(act, st, uri, startUs, endUs,
                        progress);
                }
            });
    }

    /** A temporary raw 16-bit PCM file plus its format. All
     *  audio processing streams through these, so long files
     *  never load whole into memory. */
    private static final class PcmInfo {
        File file;
        int rate;
        int channels;
        long frames;
        double seconds() {
            return rate > 0 ? frames / (double) rate : 0;
        }
        void delete() { if (file != null) file.delete(); }
    }

    private static Progress subProgress(final Progress progress,
            final int fromPercent, final int toPercent) {
        if (progress == null) return null;
        return new Progress() {
            public void onProgress(int percent) {
                int mapped = fromPercent + (int) Math.round(
                    Math.max(0, Math.min(100, percent))
                        * (toPercent - fromPercent) / 100.0);
                progress.onProgress(mapped);
            }
        };
    }

    /**
     * Decode the selected part to a temporary 16-bit PCM file.
     * Works for the formats this phone has a decoder for
     * (commonly MP3, AAC/M4A, WAV, OGG Vorbis, FLAC, AMR; Opus
     * on newer Android), including the sound track of a video.
     * Anything else gets a plain error naming the format.
     */
    private static PcmInfo decodeToPcm(MainActivity act,
            EditorState st, Uri uri, long startUs, long endUs,
            Progress progress) throws Exception {
        ExtractorHandle h = openExtractor(act, uri);
        File temp = null;
        RandomAccessFile raf = null;
        MediaCodec codec = null;
        try {
            MediaExtractor ex = h.extractor;
            int track = findTrack(ex, "audio/");
            if (track < 0) {
                throw new ExportException(
                    "No audio was found in that file.");
            }
            ex.selectTrack(track);
            MediaFormat format = ex.getTrackFormat(track);
            String mime = format.getString(MediaFormat.KEY_MIME);
            long knownDurationUs = formatDurationUs(format);
            if (knownDurationUs > 0 && endUs > knownDurationUs) {
                endUs = knownDurationUs;
            }
            temp = tempFile(act, ".pcm");
            raf = new RandomAccessFile(temp, "rw");
            long dataBytes;
            int sampleRate;
            int channels;
            if ("audio/raw".equals(mime)) {
                int[] rateCh = new int[2];
                dataBytes = decodeRawPcm(st, ex, format, startUs, endUs,
                    1.0, raf, progress, rateCh);
                sampleRate = rateCh[0];
                channels = rateCh[1];
            } else {
                try {
                    codec = MediaCodec.createDecoderByType(mime);
                } catch (Exception e) {
                    throw new ExportException("This phone cannot "
                        + "decode " + codecWords(mime)
                        + " for editing. Try MP3, M4A, WAV, AAC "
                        + "or OGG, or use M4A fast copy for AAC "
                        + "files.");
                }
                int[] rateCh = new int[2];
                dataBytes = decodeWithCodec(st, ex, format, codec, mime,
                    startUs, endUs, 1.0, raf, temp, progress, rateCh);
                sampleRate = rateCh[0];
                channels = rateCh[1];
            }
            raf.close();
            raf = null;
            if (dataBytes <= 0 || sampleRate <= 0 || channels <= 0) {
                throw new ExportException(
                    "No audio was found in that part of the file. "
                    + "Check the trim start and end.");
            }
            PcmInfo info = new PcmInfo();
            info.file = temp;
            temp = null;
            info.rate = sampleRate;
            info.channels = channels;
            info.frames = dataBytes / (channels * 2L);
            return info;
        } finally {
            if (codec != null) {
                try { codec.stop(); } catch (Exception ignored) {}
                try { codec.release(); } catch (Exception ignored) {}
            }
            if (raf != null) {
                try { raf.close(); } catch (Exception ignored) {}
            }
            if (temp != null) temp.delete();
            h.close();
        }
    }

    /** WAV/PCM source: samples are already PCM, just trim and scale. */
    private static long decodeRawPcm(EditorState st, MediaExtractor ex,
            MediaFormat format, long startUs, long endUs, double gain,
            RandomAccessFile raf, Progress progress, int[] rateCh)
            throws Exception {
        int sampleRate = format.containsKey(MediaFormat.KEY_SAMPLE_RATE)
            ? format.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 44100;
        int channels = format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)
            ? format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 2;
        int pcmEncoding = format.containsKey(MediaFormat.KEY_PCM_ENCODING)
            ? format.getInteger(MediaFormat.KEY_PCM_ENCODING) : 2;
        if (channels > 8) {
            throw new ExportException(
                "This audio has too many channels to export "
                + "as WAV here.");
        }
        rateCh[0] = sampleRate;
        rateCh[1] = channels;
        ex.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
        ByteBuffer buffer = ByteBuffer.allocateDirect(256 * 1024)
            .order(ByteOrder.LITTLE_ENDIAN);
        long written = 0;
        long span = Math.max(1, endUs - startUs);
        while (true) {
            if (st.cancelled) throw new ExportException("Export cancelled.");
            long timeUs = ex.getSampleTime();
            if (timeUs < 0 || timeUs >= endUs) break;
            int size;
            while (true) {
                try {
                    buffer.clear();
                    size = ex.readSampleData(buffer, 0);
                    break;
                } catch (RuntimeException e) {
                    if (buffer.capacity() >= 16 * 1024 * 1024) throw e;
                    buffer = ByteBuffer.allocateDirect(
                        buffer.capacity() * 2)
                        .order(ByteOrder.LITTLE_ENDIAN);
                }
            }
            if (size < 0) break;
            buffer.position(0);
            buffer.limit(size);
            written += writePcmFrames(buffer, size, timeUs, startUs,
                endUs, sampleRate, channels, pcmEncoding, gain, raf);
            ex.advance();
            if (progress != null) {
                progress.onProgress((int) Math.max(0, Math.min(100,
                    (timeUs - startUs) * 100 / span)));
            }
        }
        return written;
    }

    private static long decodeWithCodec(EditorState st, MediaExtractor ex,
            MediaFormat format, MediaCodec codec, String mime, long startUs,
            long endUs, double gain, RandomAccessFile raf, File temp,
            Progress progress, int[] rateCh) throws Exception {
        int sampleRate = format.containsKey(MediaFormat.KEY_SAMPLE_RATE)
            ? format.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 44100;
        int channels = format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)
            ? format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 2;
        int pcmEncoding = 2;   // ENCODING_PCM_16BIT
        if (channels > 8) {
            throw new ExportException(
                "This audio has too many channels to export "
                + "as WAV here.");
        }
        try {
            codec.configure(format, null, null, 0);
            codec.start();
        } catch (RuntimeException e) {
            throw new ExportException("This phone cannot decode "
                + codecWords(mime) + " for WAV export. Try MP3, "
                + "M4A, WAV, AAC or OGG, or use M4A fast copy "
                + "for AAC files.");
        }
        ex.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        boolean inputDone = false;
        boolean outputDone = false;
        long written = 0;
        long span = Math.max(1, endUs - startUs);
        boolean spaceChecked = false;
        while (!outputDone) {
            if (st.cancelled) throw new ExportException("Export cancelled.");
            if (!inputDone) {
                int inIndex = codec.dequeueInputBuffer(10000);
                if (inIndex >= 0) {
                    ByteBuffer in = codec.getInputBuffer(inIndex);
                    long timeUs = ex.getSampleTime();
                    int size = (in == null || timeUs < 0
                        || timeUs >= endUs)
                        ? -1 : ex.readSampleData(in, 0);
                    if (size < 0) {
                        codec.queueInputBuffer(inIndex, 0, 0, 0,
                            MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                        inputDone = true;
                    } else {
                        codec.queueInputBuffer(inIndex, 0, size,
                            timeUs, 0);
                        ex.advance();
                    }
                }
            }
            int outIndex = codec.dequeueOutputBuffer(info, 10000);
            if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                MediaFormat out = codec.getOutputFormat();
                if (out.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                    sampleRate = out.getInteger(
                        MediaFormat.KEY_SAMPLE_RATE);
                }
                if (out.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                    channels = out.getInteger(
                        MediaFormat.KEY_CHANNEL_COUNT);
                }
                if (out.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                    pcmEncoding = out.getInteger(
                        MediaFormat.KEY_PCM_ENCODING);
                }
                if (channels > 8) {
                    throw new ExportException(
                        "This audio has too many channels to export "
                        + "as WAV here.");
                }
                if (!spaceChecked) {
                    spaceChecked = true;
                    long estimated = (endUs - startUs) / 1000000L
                        * sampleRate * Math.max(1, channels) * 2;
                    File dir = temp.getParentFile();
                    long usable = dir == null ? 0 : dir.getUsableSpace();
                    // A zero here means the check could not run,
                    // not that free space is zero.
                    if (usable > 0 && estimated > usable) {
                        throw new ExportException(
                            "Not enough free space on this phone "
                            + "for a WAV file of that length. "
                            + "Export a shorter part, or free "
                            + "some space first.");
                    }
                }
            } else if (outIndex >= 0) {
                if (info.size > 0) {
                    ByteBuffer out = codec.getOutputBuffer(outIndex);
                    if (out != null) {
                        out.position(info.offset);
                        out.limit(info.offset + info.size);
                        out.order(ByteOrder.LITTLE_ENDIAN);
                        written += writePcmFrames(out, info.size,
                            info.presentationTimeUs, startUs, endUs,
                            sampleRate, channels, pcmEncoding, gain,
                            raf);
                        if (progress != null) {
                            progress.onProgress((int) Math.max(0,
                                Math.min(100,
                                    (info.presentationTimeUs - startUs)
                                        * 100 / span)));
                        }
                    }
                }
                boolean eos = (info.flags
                    & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                codec.releaseOutputBuffer(outIndex, false);
                if (eos) outputDone = true;
            }
        }
        rateCh[0] = sampleRate;
        rateCh[1] = channels;
        return written;
    }

    /**
     * Write the frames of one PCM buffer that fall inside
     * [startUs, endUs), converted to 16-bit with gain. Returns bytes
     * written. pcmEncoding: 2 = 16-bit, 3 = 8-bit, 4 = float
     * (AudioFormat constants).
     */
    private static long writePcmFrames(ByteBuffer buffer, int size,
            long bufferStartUs, long startUs, long endUs,
            int sampleRate, int channels, int pcmEncoding, double gain,
            RandomAccessFile raf) throws Exception {
        if (sampleRate <= 0 || channels <= 0) return 0;
        int bytesPerSample = pcmEncoding == 4 ? 4
            : pcmEncoding == 3 ? 1 : 2;
        int frameBytes = channels * bytesPerSample;
        int frames = size / frameBytes;
        if (frames <= 0) return 0;
        long skipFrames = 0;
        if (bufferStartUs < startUs) {
            skipFrames = Math.round(
                (startUs - bufferStartUs) * (double) sampleRate / 1000000.0);
        }
        long endFrame = Math.round(
            (endUs - bufferStartUs) * (double) sampleRate / 1000000.0);
        long keep = Math.min(frames, endFrame) - skipFrames;
        if (keep <= 0) return 0;
        int bufferBase = buffer.position();
        int startFrame = (int) skipFrames;
        int keepFrames = (int) keep;
        byte[] chunk = new byte[Math.min(keepFrames, 8192) * channels * 2];
        long written = 0;
        int frame = startFrame;
        while (frame < startFrame + keepFrames) {
            int batch = Math.min(8192, startFrame + keepFrames - frame);
            int pos = 0;
            for (int i = 0; i < batch; i++) {
                int base = (frame + i) * frameBytes;
                for (int c = 0; c < channels; c++) {
                    int at = bufferBase + base + c * bytesPerSample;
                    int sample;
                    if (pcmEncoding == 4) {
                        float f = buffer.getFloat(at);
                        if (f > 1f) f = 1f;
                        if (f < -1f) f = -1f;
                        sample = Math.round(f * 32767f);
                    } else if (pcmEncoding == 3) {
                        sample = ((buffer.get(at) & 0xff) - 128) << 8;
                    } else {
                        sample = buffer.getShort(at);
                    }
                    int scaled = applyGain(sample, gain);
                    chunk[pos++] = (byte) (scaled & 0xff);
                    chunk[pos++] = (byte) ((scaled >> 8) & 0xff);
                }
            }
            raf.write(chunk, 0, pos);
            written += pos;
            frame += batch;
        }
        return written;
    }

    /** Fast-copy AAC audio into an M4A file (no re-encode). */
    private static File copyAudioToM4a(MainActivity act, EditorState st,
            Uri uri, long startUs, long endUs, Progress progress)
            throws Exception {
        ExtractorHandle h = openExtractor(act, uri);
        File temp = null;
        MediaMuxer muxer = null;
        boolean muxerStarted = false;
        try {
            MediaExtractor ex = h.extractor;
            int track = findTrack(ex, "audio/");
            if (track < 0) {
                throw new ExportException(
                    "No audio was found in that file.");
            }
            MediaFormat format = ex.getTrackFormat(track);
            String mime = format.getString(MediaFormat.KEY_MIME);
            if (!"audio/mp4a-latm".equals(mime)) {
                throw new ExportException("M4A fast copy only works "
                    + "for AAC audio in an M4A or MP4 file. This "
                    + "file has " + codecWords(mime) + ". "
                    + "Export as WAV instead.");
            }
            ex.selectTrack(track);
            temp = tempFile(act, ".m4a");
            muxer = new MediaMuxer(temp.getAbsolutePath(),
                MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            Map<Integer, Integer> trackMap =
                new HashMap<Integer, Integer>();
            try {
                trackMap.put(Integer.valueOf(track),
                    Integer.valueOf(muxer.addTrack(format)));
            } catch (RuntimeException e) {
                throw new ExportException("This phone cannot copy "
                    + "this AAC audio into an M4A file. "
                    + "Export as WAV instead.");
            }
            muxer.start();
            muxerStarted = true;
            SegmentResult result = copySegment(ex, muxer, trackMap,
                startUs, endUs, 0, st, progress);
            if (result.samples == 0) {
                throw new ExportException(
                    "No audio was found in that part of the file. "
                    + "Check the trim start and end.");
            }
            muxer.stop();
            muxerStarted = false;
            File done = temp;
            temp = null;
            return done;
        } finally {
            if (muxer != null) {
                if (muxerStarted) {
                    try { muxer.stop(); } catch (Exception ignored) {}
                }
                try { muxer.release(); } catch (Exception ignored) {}
            }
            if (temp != null) temp.delete();
            h.close();
        }
    }

    // ================= PCM processing pipeline =================

    private static void checkCancelled(EditorState st)
            throws ExportException {
        if (st.cancelled) throw new ExportException("Export cancelled.");
    }

    /** Buffered random-access frame reader over a PCM file. */
    private static final class PcmReader {
        final RandomAccessFile raf;
        final int channels;
        final long frames;
        private byte[] block = new byte[0];
        private long blockStart = -1;
        private static final int BLOCK_FRAMES = 65536;

        PcmReader(PcmInfo info) throws Exception {
            raf = new RandomAccessFile(info.file, "r");
            channels = info.channels;
            frames = info.frames;
        }

        int sample(long frame, int channel) throws Exception {
            if (frame < 0 || frame >= frames) return 0;
            if (blockStart < 0 || frame < blockStart
                    || frame >= blockStart + BLOCK_FRAMES) {
                blockStart = (frame / BLOCK_FRAMES) * BLOCK_FRAMES;
                int wantFrames = (int) Math.min(BLOCK_FRAMES,
                    frames - blockStart);
                block = new byte[wantFrames * channels * 2];
                raf.seek(blockStart * channels * 2L);
                raf.readFully(block);
            }
            int at = (int) ((frame - blockStart) * channels
                + channel) * 2;
            return (short) ((block[at] & 0xff)
                | (block[at + 1] << 8));
        }

        float mono(long frame) throws Exception {
            long sum = 0;
            for (int c = 0; c < channels; c++) {
                sum += sample(frame, c);
            }
            return sum / (float) channels;
        }

        void close() {
            try { raf.close(); } catch (Exception ignored) {}
        }
    }

    private static final class PcmWriter {
        final BufferedOutputStream out;
        final int channels;
        long frames;
        private final byte[] buf;
        private int used;

        PcmWriter(File file, int channels) throws Exception {
            out = new BufferedOutputStream(
                new FileOutputStream(file), 65536);
            this.channels = channels;
            buf = new byte[65536];
        }

        void frame(short[] samples, int offset) throws Exception {
            for (int c = 0; c < channels; c++) {
                int v = samples[offset + c];
                if (used + 2 > buf.length) flushBuf();
                buf[used++] = (byte) (v & 0xff);
                buf[used++] = (byte) ((v >> 8) & 0xff);
            }
            frames++;
        }

        void frameValues(int[] samples) throws Exception {
            for (int c = 0; c < channels; c++) {
                int v = samples[c];
                if (v > 32767) v = 32767;
                if (v < -32768) v = -32768;
                if (used + 2 > buf.length) flushBuf();
                buf[used++] = (byte) (v & 0xff);
                buf[used++] = (byte) ((v >> 8) & 0xff);
            }
            frames++;
        }

        private void flushBuf() throws Exception {
            out.write(buf, 0, used);
            used = 0;
        }

        void close() throws Exception {
            flushBuf();
            out.close();
        }
    }

    private static PcmInfo newPcm(MainActivity act, int rate,
            int channels) throws Exception {
        PcmInfo info = new PcmInfo();
        info.file = tempFile(act, ".pcm");
        info.rate = rate;
        info.channels = channels;
        return info;
    }

    /** Peak sample (0..32768) of a PCM file, streaming. */
    private static int pcmPeak(EditorState st, PcmInfo info)
            throws Exception {
        InputStream in = new BufferedInputStream(
            new FileInputStream(info.file), 65536);
        int peak = 0;
        byte[] buf = new byte[65536];
        int carry = -1;
        try {
            int n;
            while ((n = in.read(buf)) > 0) {
                checkCancelled(st);
                int i = 0;
                if (carry >= 0 && n > 0) {
                    int v = (short) (carry | (buf[0] << 8));
                    peak = Math.max(peak, Math.abs(v));
                    carry = -1;
                    i = 1;
                }
                for (; i + 1 < n; i += 2) {
                    int v = (short) ((buf[i] & 0xff)
                        | (buf[i + 1] << 8));
                    if (Math.abs(v) > peak) peak = Math.abs(v);
                }
                if (i < n) carry = buf[i] & 0xff;
            }
        } finally {
            in.close();
        }
        return peak;
    }

    /** Volume + fade in/out + optional normalize to -1 dB. */
    private static PcmInfo processGainFade(MainActivity act,
            EditorState st, PcmInfo in, double gain,
            double fadeInSec, double fadeOutSec, boolean normalize,
            Progress progress) throws Exception {
        double useGain = gain;
        if (normalize) {
            int peak = pcmPeak(st, in);
            if (peak > 0) {
                useGain *= (32767.0 * 0.891) / peak; // -1 dB
            }
        }
        long fadeIn = Math.round(fadeInSec * in.rate);
        long fadeOut = Math.round(fadeOutSec * in.rate);
        if (Math.abs(useGain - 1) < 0.0001 && fadeIn <= 0
                && fadeOut <= 0) {
            return in;
        }
        PcmInfo out = newPcm(act, in.rate, in.channels);
        PcmReader reader = new PcmReader(in);
        PcmWriter writer = new PcmWriter(out.file, in.channels);
        try {
            int[] frame = new int[in.channels];
            for (long f = 0; f < in.frames; f++) {
                if ((f & 0xffff) == 0) {
                    checkCancelled(st);
                    if (progress != null && in.frames > 0) {
                        progress.onProgress(
                            (int) (f * 100 / in.frames));
                    }
                }
                double g = fadeGain(f, in.frames, fadeIn, fadeOut,
                    useGain);
                for (int c = 0; c < in.channels; c++) {
                    frame[c] = applyGain(reader.sample(f, c), g);
                }
                writer.frameValues(frame);
            }
            writer.close();
            out.frames = writer.frames;
        } finally {
            reader.close();
        }
        in.delete();
        return out;
    }

    private static PcmInfo processReverse(MainActivity act,
            EditorState st, PcmInfo in, Progress progress)
            throws Exception {
        PcmInfo out = newPcm(act, in.rate, in.channels);
        PcmReader reader = new PcmReader(in);
        PcmWriter writer = new PcmWriter(out.file, in.channels);
        try {
            int[] frame = new int[in.channels];
            for (long f = in.frames - 1; f >= 0; f--) {
                if ((f & 0xffff) == 0) {
                    checkCancelled(st);
                    if (progress != null && in.frames > 0) {
                        progress.onProgress((int) (
                            (in.frames - f) * 100 / in.frames));
                    }
                }
                for (int c = 0; c < in.channels; c++) {
                    frame[c] = reader.sample(f, c);
                }
                writer.frameValues(frame);
            }
            writer.close();
            out.frames = writer.frames;
        } finally {
            reader.close();
        }
        in.delete();
        return out;
    }

    /** Streaming linear resample + channel conversion. */
    private static PcmInfo processResampleChannels(
            MainActivity act, EditorState st, PcmInfo in,
            int outRate, int outChannels, Progress progress)
            throws Exception {
        int useRate = outRate > 0 ? outRate : in.rate;
        int useChannels = outChannels > 0 ? outChannels
            : in.channels;
        if (useRate == in.rate && useChannels == in.channels) {
            return in;
        }
        PcmInfo out = newPcm(act, useRate, useChannels);
        PcmReader reader = new PcmReader(in);
        PcmWriter writer = new PcmWriter(out.file, useChannels);
        try {
            long outFrames = Math.max(1, Math.round(
                in.frames * (double) useRate / in.rate));
            double step = (double) in.rate / useRate;
            int[] frame = new int[useChannels];
            for (long f = 0; f < outFrames; f++) {
                if ((f & 0xffff) == 0) {
                    checkCancelled(st);
                    if (progress != null) {
                        progress.onProgress(
                            (int) (f * 100 / outFrames));
                    }
                }
                double pos = f * step;
                long i0 = (long) pos;
                long i1 = Math.min(in.frames - 1, i0 + 1);
                double frac = pos - i0;
                for (int c = 0; c < useChannels; c++) {
                    double a = channelSample(reader, i0, c,
                        useChannels);
                    double b = channelSample(reader, i1, c,
                        useChannels);
                    frame[c] = (int) Math.round(a + (b - a) * frac);
                }
                writer.frameValues(frame);
            }
            writer.close();
            out.frames = writer.frames;
        } finally {
            reader.close();
        }
        in.delete();
        return out;
    }

    /** Sample for output channel c from any input layout. */
    private static double channelSample(PcmReader reader,
            long frame, int outChannel, int outChannels)
            throws Exception {
        if (reader.channels == 1) return reader.sample(frame, 0);
        if (outChannels == 1) return reader.mono(frame);
        if (outChannel < reader.channels) {
            return reader.sample(frame, outChannel);
        }
        return reader.mono(frame);
    }

    /**
     * Streaming WSOLA time-stretch (pitch kept) over PCM
     * files. Same algorithm as wsolaPcm, with a window-sized
     * overlap-add buffer so memory stays flat on long files.
     */
    private static PcmInfo processWsola(MainActivity act,
            EditorState st, PcmInfo in, double speed,
            Progress progress) throws Exception {
        if (Math.abs(speed - 1) < 0.001) return in;
        int window = Math.max(256, Math.min(2048, in.rate / 22));
        if (in.frames <= window * 2L) {
            return processResampleChannels(act, st, in,
                Math.max(4000, (int) Math.round(in.rate / speed)),
                in.channels, progress);
        }
        PcmInfo out = newPcm(act, in.rate, in.channels);
        PcmReader reader = new PcmReader(in);
        PcmWriter writer = new PcmWriter(out.file, in.channels);
        try {
            int synthHop = window / 4;
            double analysisHop = synthHop * speed;
            long outFrames = Math.max(1,
                (long) (in.frames / speed));
            float[] hann = new float[window];
            for (int i = 0; i < window; i++) {
                hann[i] = 0.5f - 0.5f * (float) Math.cos(
                    2 * Math.PI * i / (window - 1));
            }
            float[] acc = new float[window * in.channels];
            float[] weight = new float[window];
            int tolerance = window / 2;
            double analysisPos = 0;
            long synthPos = 0;
            long prevAnalysis = -1;
            int[] frame = new int[in.channels];
            while (synthPos < outFrames) {
                checkCancelled(st);
                if (progress != null) {
                    progress.onProgress(
                        (int) (synthPos * 100 / outFrames));
                }
                long nominal = Math.round(analysisPos);
                long chosen = nominal;
                if (prevAnalysis >= 0 && synthPos > 0) {
                    long natural = prevAnalysis + synthHop;
                    int compare = Math.min(window - synthHop, 256);
                    int bestOffset = 0;
                    double bestScore = -Double.MAX_VALUE;
                    for (int off = -tolerance; off <= tolerance;
                            off += 4) {
                        long cand = nominal + off;
                        if (cand < 0
                                || cand + compare > in.frames
                                || natural + compare > in.frames) {
                            continue;
                        }
                        double score = 0;
                        for (int i = 0; i < compare; i += 2) {
                            score += reader.mono(natural + i)
                                * reader.mono(cand + i);
                        }
                        if (score > bestScore) {
                            bestScore = score;
                            bestOffset = off;
                        }
                    }
                    chosen = Math.max(0, nominal + bestOffset);
                }
                if (chosen >= in.frames) break;
                int copy = (int) Math.min(window,
                    in.frames - chosen);
                for (int i = 0; i < copy; i++) {
                    float w = hann[i];
                    weight[i] += w;
                    for (int c = 0; c < in.channels; c++) {
                        acc[i * in.channels + c] +=
                            w * reader.sample(chosen + i, c);
                    }
                }
                int emit = (int) Math.min(synthHop,
                    outFrames - synthPos);
                for (int i = 0; i < emit; i++) {
                    float w = weight[i];
                    for (int c = 0; c < in.channels; c++) {
                        frame[c] = w > 0.001f ? Math.round(
                            acc[i * in.channels + c] / w) : 0;
                    }
                    writer.frameValues(frame);
                }
                // Shift the overlap buffer left by one hop.
                int remain = window - synthHop;
                System.arraycopy(acc, synthHop * in.channels, acc,
                    0, remain * in.channels);
                Arrays.fill(acc, remain * in.channels,
                    acc.length, 0f);
                System.arraycopy(weight, synthHop, weight, 0,
                    remain);
                Arrays.fill(weight, remain, weight.length, 0f);
                prevAnalysis = chosen;
                analysisPos += analysisHop;
                synthPos += synthHop;
            }
            writer.close();
            out.frames = writer.frames;
        } finally {
            reader.close();
        }
        in.delete();
        return out;
    }

    /** Speed (pitch kept) and/or pitch shift (duration kept). */
    private static PcmInfo processSpeedPitch(MainActivity act,
            EditorState st, PcmInfo in, double speed,
            double semitones, Progress progress) throws Exception {
        PcmInfo current = in;
        if (Math.abs(semitones) >= 0.01) {
            double factor = Math.pow(2.0, semitones / 12.0);
            current = processResampleChannels(act, st, current,
                Math.max(4000,
                    (int) Math.round(current.rate / factor)),
                current.channels, subProgress(progress, 0, 40));
            // The resample changed the rate label; pitch work
            // keeps the original rate, so restore it: frames
            // were squeezed, which is the pitch change.
            current.rate = in.rate;
            current = processWsola(act, st, current, 1.0 / factor,
                subProgress(progress, 40, 70));
        }
        if (Math.abs(speed - 1) >= 0.001) {
            current = processWsola(act, st, current, speed,
                subProgress(progress, 70, 100));
        }
        return current;
    }

    /**
     * Silence handling. mode 1 trims quiet at the start/end,
     * mode 2 also removes long quiet gaps inside. Analysis is
     * in 10 ms blocks; 0.15 s of quiet is kept at kept edges.
     */
    private static PcmInfo processSilence(MainActivity act,
            EditorState st, PcmInfo in, int mode,
            Progress progress) throws Exception {
        if (mode == 0) return in;
        int blockFrames = Math.max(1, in.rate / 100);
        long blocks = (in.frames + blockFrames - 1) / blockFrames;
        boolean[] loud = new boolean[(int) Math.min(blocks,
            Integer.MAX_VALUE - 8)];
        PcmReader reader = new PcmReader(in);
        try {
            for (long b = 0; b < blocks; b++) {
                if ((b & 0x3ff) == 0) checkCancelled(st);
                long start = b * blockFrames;
                long end = Math.min(in.frames, start + blockFrames);
                int peak = 0;
                for (long f = start; f < end; f += 4) {
                    for (int c = 0; c < in.channels; c++) {
                        peak = Math.max(peak,
                            Math.abs(reader.sample(f, c)));
                    }
                }
                // About -45 dB: room noise stays, speech stays.
                loud[(int) b] = peak > 184;
            }
        } finally {
            reader.close();
        }
        long first = -1;
        long last = -1;
        for (long b = 0; b < blocks; b++) {
            if (loud[(int) b]) {
                if (first < 0) first = b;
                last = b;
            }
        }
        if (first < 0) {
            throw new ExportException("That part is all silence, "
                + "so there is nothing to export after removing "
                + "silence. Turn off silence removal to export "
                + "it as it is.");
        }
        int padBlocks = 15; // 0.15 seconds
        List<long[]> keepBlocks = new ArrayList<long[]>();
        if (mode == 1) {
            keepBlocks.add(new long[]{
                Math.max(0, first - padBlocks),
                Math.min(blocks, last + 1 + padBlocks)});
        } else {
            long minGapBlocks = 80; // remove gaps over 0.8 s
            long start = Math.max(0, first - padBlocks);
            long prevLoud = first;
            for (long b = first + 1; b <= last; b++) {
                if (!loud[(int) b]) continue;
                if (b - prevLoud - 1 >= minGapBlocks) {
                    keepBlocks.add(new long[]{start,
                        Math.min(blocks, prevLoud + 1 + padBlocks)});
                    start = Math.max(0, b - padBlocks);
                }
                prevLoud = b;
            }
            keepBlocks.add(new long[]{start,
                Math.min(blocks, last + 1 + padBlocks)});
        }
        PcmInfo out = newPcm(act, in.rate, in.channels);
        PcmReader inReader = new PcmReader(in);
        PcmWriter writer = new PcmWriter(out.file, in.channels);
        try {
            int[] frame = new int[in.channels];
            long totalKeep = 0;
            for (long[] range : keepBlocks) {
                totalKeep += (range[1] - range[0]) * blockFrames;
            }
            long done = 0;
            for (long[] range : keepBlocks) {
                long from = range[0] * blockFrames;
                long to = Math.min(in.frames,
                    range[1] * blockFrames);
                for (long f = from; f < to; f++) {
                    if ((f & 0xffff) == 0) {
                        checkCancelled(st);
                        if (progress != null && totalKeep > 0) {
                            progress.onProgress(
                                (int) (done * 100 / totalKeep));
                        }
                    }
                    for (int c = 0; c < in.channels; c++) {
                        frame[c] = inReader.sample(f, c);
                    }
                    writer.frameValues(frame);
                    done++;
                }
            }
            writer.close();
            out.frames = writer.frames;
        } finally {
            inReader.close();
        }
        in.delete();
        return out;
    }

    /** Concatenate PCM files already at one rate/channel set. */
    private static PcmInfo concatPcm(MainActivity act,
            EditorState st, List<PcmInfo> parts,
            Progress progress) throws Exception {
        PcmInfo first = parts.get(0);
        PcmInfo out = newPcm(act, first.rate, first.channels);
        OutputStream os = new BufferedOutputStream(
            new FileOutputStream(out.file), 65536);
        try {
            long total = 0;
            for (PcmInfo part : parts) total += part.frames;
            long done = 0;
            byte[] buf = new byte[65536];
            for (PcmInfo part : parts) {
                InputStream is = new BufferedInputStream(
                    new FileInputStream(part.file), 65536);
                try {
                    int n;
                    while ((n = is.read(buf)) > 0) {
                        checkCancelled(st);
                        os.write(buf, 0, n);
                    }
                } finally {
                    is.close();
                }
                done += part.frames;
                if (progress != null && total > 0) {
                    progress.onProgress((int) (done * 100 / total));
                }
                part.delete();
            }
            os.close();
            out.frames = total;
        } finally {
            try { os.close(); } catch (Exception ignored) {}
        }
        return out;
    }

    /**
     * Mix a background sound under the main sound. Both are
     * already at the same rate/channels. The background starts
     * at offsetSec, optionally repeats to fill, and can duck
     * (get quieter) while the main sound is loud.
     */
    private static PcmInfo mixPcm(MainActivity act,
            EditorState st, PcmInfo main, PcmInfo background,
            double backgroundGain, double offsetSec,
            boolean repeat, int duckPercent, Progress progress)
            throws Exception {
        PcmInfo out = newPcm(act, main.rate, main.channels);
        PcmReader mainReader = new PcmReader(main);
        PcmReader bgReader = new PcmReader(background);
        PcmWriter writer = new PcmWriter(out.file, main.channels);
        try {
            long offset = Math.round(offsetSec * main.rate);
            long total = Math.max(main.frames,
                repeat ? main.frames
                    : offset + background.frames);
            int[] frame = new int[main.channels];
            double duckGain = 1.0;
            int block = Math.max(1, main.rate / 20); // 50 ms
            for (long f = 0; f < total; f++) {
                if ((f & 0xffff) == 0) {
                    checkCancelled(st);
                    if (progress != null && total > 0) {
                        progress.onProgress((int) (f * 100 / total));
                    }
                }
                if (duckPercent > 0 && f % block == 0) {
                    double sumSq = 0;
                    int count = 0;
                    for (long i = f;
                            i < Math.min(main.frames, f + block);
                            i += 8) {
                        float m = mainReader.mono(i);
                        sumSq += m * m;
                        count++;
                    }
                    double rms = count > 0
                        ? Math.sqrt(sumSq / count) / 32768.0 : 0;
                    double target = rms > 0.03
                        ? 1.0 - duckPercent / 100.0 : 1.0;
                    // Smooth so the ducking does not pump.
                    duckGain += (target - duckGain) * 0.35;
                }
                long bgFrame = f - offset;
                if (repeat && background.frames > 0
                        && bgFrame >= 0) {
                    bgFrame = bgFrame % background.frames;
                }
                for (int c = 0; c < main.channels; c++) {
                    int mainSample = f < main.frames
                        ? mainReader.sample(f, c) : 0;
                    int bgSample = bgFrame >= 0
                            && bgFrame < background.frames
                        ? bgReader.sample(bgFrame, c) : 0;
                    frame[c] = mainSample + applyGain(bgSample,
                        backgroundGain * duckGain);
                }
                writer.frameValues(frame);
            }
            writer.close();
            out.frames = writer.frames;
        } finally {
            mainReader.close();
            bgReader.close();
        }
        main.delete();
        background.delete();
        return out;
    }

    /** Spoken sound-level summary of a PCM file. */
    private static String analyzePcmWords(EditorState st,
            PcmInfo info) throws Exception {
        PcmReader reader = new PcmReader(info);
        try {
            int peak = 0;
            double sumSq = 0;
            long silentFrames = 0;
            int seconds = Math.max(1,
                (int) Math.ceil(info.seconds()));
            int[] secPeak = new int[seconds];
            for (long f = 0; f < info.frames; f++) {
                if ((f & 0x3ffff) == 0) checkCancelled(st);
                int framePeak = 0;
                for (int c = 0; c < info.channels; c++) {
                    int v = Math.abs(reader.sample(f, c));
                    framePeak = Math.max(framePeak, v);
                }
                peak = Math.max(peak, framePeak);
                float mono = reader.mono(f);
                sumSq += mono * mono;
                if (framePeak <= 184) silentFrames++;
                int sec = (int) Math.min(seconds - 1,
                    f / Math.max(1, info.rate));
                secPeak[sec] = Math.max(secPeak[sec], framePeak);
            }
            double rms = info.frames > 0
                ? Math.sqrt(sumSq / info.frames) / 32768.0 : 0;
            int loudestSec = 0;
            for (int i = 1; i < seconds; i++) {
                if (secPeak[i] > secPeak[loudestSec]) loudestSec = i;
            }
            long silentPercent = info.frames > 0
                ? silentFrames * 100 / info.frames : 0;
            StringBuilder sb = new StringBuilder();
            sb.append(durationWords(info.seconds()))
                .append(", ").append(dbWords(peak / 32768.0))
                .append(", average level ")
                .append(rms <= 0.00001 ? "silent"
                    : "minus " + Math.abs(Math.round(
                        20 * Math.log10(Math.min(1, rms))))
                        + " decibels")
                .append(", loudest at about ")
                .append(loudestSec)
                .append(loudestSec == 1 ? " second" : " seconds")
                .append(", silence about ").append(silentPercent)
                .append(" percent of the time.");
            // Level per part: 10 parts, or per 10 seconds.
            int parts = Math.min(10, seconds);
            if (parts > 1) {
                sb.append(" Levels by part, total ")
                    .append(parts).append(" parts: ");
                for (int p = 0; p < parts; p++) {
                    int from = p * seconds / parts;
                    int to = Math.max(from + 1,
                        (p + 1) * seconds / parts);
                    int partPeak = 0;
                    for (int i = from; i < to && i < seconds; i++) {
                        partPeak = Math.max(partPeak, secPeak[i]);
                    }
                    if (p > 0) sb.append("; ");
                    sb.append("part ").append(p + 1).append(" ")
                        .append(dbWords(partPeak / 32768.0));
                }
                sb.append(".");
            }
            return sb.toString();
        } finally {
            reader.close();
        }
    }

    // ================= PCM encoders =================

    /** Write a PCM file as WAV, with INFO tags when given. */
    private static File writeWavFile(MainActivity act,
            EditorState st, PcmInfo info, String title,
            String artist, String album, Progress progress)
            throws Exception {
        File temp = tempFile(act, ".wav");
        OutputStream out = new BufferedOutputStream(
            new FileOutputStream(temp), 65536);
        try {
            long dataBytes = info.frames * info.channels * 2L;
            byte[] infoChunk = wavInfoChunk(title, artist, album);
            ByteBuffer header = ByteBuffer.wrap(
                wavHeader(info.rate, info.channels, dataBytes))
                .order(ByteOrder.LITTLE_ENDIAN);
            // RIFF size covers header + data + INFO chunk.
            header.putInt(4, (int) (36 + dataBytes
                + infoChunk.length));
            out.write(header.array());
            InputStream in = new BufferedInputStream(
                new FileInputStream(info.file), 65536);
            try {
                byte[] buf = new byte[65536];
                long done = 0;
                int n;
                while ((n = in.read(buf)) > 0) {
                    checkCancelled(st);
                    out.write(buf, 0, n);
                    done += n;
                    if (progress != null && dataBytes > 0) {
                        progress.onProgress(
                            (int) (done * 100 / dataBytes));
                    }
                }
            } finally {
                in.close();
            }
            if (infoChunk.length > 0) out.write(infoChunk);
            out.close();
            return temp;
        } catch (Exception e) {
            try { out.close(); } catch (Exception ignored) {}
            temp.delete();
            throw e;
        }
    }

    /**
     * Encode PCM to M4A (AAC) or OGG (Opus, Android 10+) with
     * MediaCodec + MediaMuxer. Plain error when the phone has
     * no such encoder.
     */
    private static File encodePcmFile(MainActivity act,
            EditorState st, PcmInfo info, String mime,
            int bitrateKbps, Progress progress) throws Exception {
        return encodePcmFile(act, st, info, mime, bitrateKbps,
            progress, false);
    }

    /** adts=true writes raw AAC frames with ADTS headers
     *  (.aac). AMR mimes write the raw AMR storage format
     *  with its magic header; no muxer is involved. */
    private static File encodePcmFile(MainActivity act,
            EditorState st, PcmInfo info, String mime,
            int bitrateKbps, Progress progress, boolean adts)
            throws Exception {
        boolean opus = "audio/opus".equals(mime);
        boolean amrNb = "audio/3gpp".equals(mime);
        boolean amrWb = "audio/amr-wb".equals(mime);
        boolean raw = adts || amrNb || amrWb;
        if (opus && Build.VERSION.SDK_INT < 29) {
            throw new ExportException("OGG Opus export needs "
                + "Android 10 or newer on this phone. "
                + "Export as M4A or WAV instead.");
        }
        MediaFormat format = MediaFormat.createAudioFormat(mime,
            info.rate, info.channels);
        format.setInteger(MediaFormat.KEY_BIT_RATE,
            Math.max(5, bitrateKbps) * 1000);
        if ("audio/mp4a-latm".equals(mime)) {
            format.setInteger(MediaFormat.KEY_AAC_PROFILE,
                MediaCodecInfo.CodecProfileLevel.AACObjectLC);
        }
        format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 65536);
        MediaCodec codec;
        try {
            codec = MediaCodec.createEncoderByType(mime);
            codec.configure(format, null, null,
                MediaCodec.CONFIGURE_FLAG_ENCODE);
        } catch (Exception e) {
            throw new ExportException("This phone cannot encode "
                + (opus ? "OGG Opus" : amrNb ? "AMR-NB"
                    : amrWb ? "AMR-WB" : adts ? "AAC" : "M4A AAC")
                + " at " + info.rate + " sample rate, total "
                + info.channels
                + (info.channels == 1 ? " channel" : " channels")
                + ". Try another sample rate, or export as WAV.");
        }
        File temp = tempFile(act, opus ? ".ogg"
            : adts ? ".aac" : amrNb ? ".amr" : amrWb ? ".awb"
            : ".m4a");
        MediaMuxer muxer = null;
        boolean muxerStarted = false;
        OutputStream rawOut = null;
        long rawBytes = 0;
        PcmReader reader = new PcmReader(info);
        try {
            if (raw) {
                rawOut = new BufferedOutputStream(
                    new FileOutputStream(temp), 65536);
                if (amrNb) rawOut.write(
                    "#!AMR\n".getBytes(Charset.forName("US-ASCII")));
                if (amrWb) rawOut.write(
                    "#!AMR-WB\n".getBytes(
                        Charset.forName("US-ASCII")));
            } else {
                muxer = new MediaMuxer(temp.getAbsolutePath(),
                    opus ? MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG
                        : MediaMuxer.OutputFormat
                            .MUXER_OUTPUT_MPEG_4);
            }
            codec.start();
            MediaCodec.BufferInfo bufferInfo =
                new MediaCodec.BufferInfo();
            long framePos = 0;
            boolean inputDone = false;
            boolean outputDone = false;
            int trackIndex = -1;
            // Encoded samples that arrive before the output
            // format (rare) are held until the muxer starts.
            List<byte[]> heldData = new ArrayList<byte[]>();
            List<MediaCodec.BufferInfo> heldInfo =
                new ArrayList<MediaCodec.BufferInfo>();
            while (!outputDone) {
                checkCancelled(st);
                if (!inputDone) {
                    int inIndex = codec.dequeueInputBuffer(10000);
                    if (inIndex >= 0) {
                        ByteBuffer in = codec.getInputBuffer(inIndex);
                        if (in == null || framePos >= info.frames) {
                            codec.queueInputBuffer(inIndex, 0, 0,
                                framePos * 1000000L
                                    / Math.max(1, info.rate),
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            in.clear();
                            in.order(ByteOrder.LITTLE_ENDIAN);
                            int capacityFrames = in.capacity()
                                / (info.channels * 2);
                            int count = (int) Math.min(
                                Math.min(capacityFrames, 8192),
                                info.frames - framePos);
                            for (int f = 0; f < count; f++) {
                                for (int c = 0; c < info.channels;
                                        c++) {
                                    in.putShort((short) reader
                                        .sample(framePos + f, c));
                                }
                            }
                            long ptsUs = framePos * 1000000L
                                / Math.max(1, info.rate);
                            codec.queueInputBuffer(inIndex, 0,
                                count * info.channels * 2, ptsUs, 0);
                            framePos += count;
                            if (progress != null
                                    && info.frames > 0) {
                                progress.onProgress((int) (
                                    framePos * 100 / info.frames));
                            }
                        }
                    }
                }
                int outIndex = codec.dequeueOutputBuffer(
                    bufferInfo, 10000);
                if (outIndex
                        == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    if (!raw && trackIndex < 0) {
                        trackIndex = muxer.addTrack(
                            codec.getOutputFormat());
                        muxer.start();
                        muxerStarted = true;
                        for (int i = 0; i < heldData.size(); i++) {
                            ByteBuffer held = ByteBuffer.wrap(
                                heldData.get(i));
                            muxer.writeSampleData(trackIndex, held,
                                heldInfo.get(i));
                        }
                        heldData.clear();
                        heldInfo.clear();
                    }
                } else if (outIndex >= 0) {
                    if (bufferInfo.size > 0
                            && (bufferInfo.flags
                                & MediaCodec
                                    .BUFFER_FLAG_CODEC_CONFIG) == 0) {
                        ByteBuffer out =
                            codec.getOutputBuffer(outIndex);
                        if (out != null) {
                            out.position(bufferInfo.offset);
                            out.limit(bufferInfo.offset
                                + bufferInfo.size);
                            if (raw) {
                                byte[] frameBytes =
                                    new byte[bufferInfo.size];
                                out.get(frameBytes);
                                if (adts) {
                                    rawOut.write(JumboCore
                                        .adtsHeader(frameBytes.length,
                                            info.rate,
                                            info.channels));
                                }
                                rawOut.write(frameBytes);
                                rawBytes += frameBytes.length;
                            } else if (muxerStarted) {
                                muxer.writeSampleData(trackIndex,
                                    out, bufferInfo);
                            } else {
                                byte[] copy =
                                    new byte[bufferInfo.size];
                                out.get(copy);
                                MediaCodec.BufferInfo copyInfo =
                                    new MediaCodec.BufferInfo();
                                copyInfo.set(0, copy.length,
                                    bufferInfo.presentationTimeUs,
                                    bufferInfo.flags);
                                heldData.add(copy);
                                heldInfo.add(copyInfo);
                            }
                        }
                    }
                    boolean eos = (bufferInfo.flags
                        & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                    codec.releaseOutputBuffer(outIndex, false);
                    if (eos) outputDone = true;
                }
            }
            if (raw) {
                rawOut.close();
                rawOut = null;
                if (rawBytes <= 0) {
                    throw new ExportException("This phone could "
                        + "not encode that sound. Export as WAV "
                        + "instead.");
                }
            } else {
                if (!muxerStarted) {
                    throw new ExportException("This phone could "
                        + "not encode that sound. Export as WAV "
                        + "instead.");
                }
                muxer.stop();
                muxerStarted = false;
            }
            File done = temp;
            temp = null;
            return done;
        } finally {
            reader.close();
            try { codec.stop(); } catch (Exception ignored) {}
            try { codec.release(); } catch (Exception ignored) {}
            if (rawOut != null) {
                try { rawOut.close(); } catch (Exception ignored) {}
            }
            if (muxer != null) {
                if (muxerStarted) {
                    try { muxer.stop(); } catch (Exception ignored) {}
                }
                try { muxer.release(); } catch (Exception ignored) {}
            }
            if (temp != null) temp.delete();
        }
    }

    /**
     * Write tags into a just-muxed M4A/MP4 file. Failure is
     * honest: the file stays untagged and exportNote says so.
     */
    private static void applyMp4Tags(EditorState st, File file,
            String title, String artist, String album) {
        boolean any = (title != null && !title.trim().isEmpty())
            || (artist != null && !artist.trim().isEmpty())
            || (album != null && !album.trim().isEmpty());
        if (!any) return;
        try {
            if (file.length() > 100L * 1024 * 1024) {
                st.exportNote = "Tags were not written because "
                    + "the file is very large.";
                return;
            }
            byte[] bytes = new byte[(int) file.length()];
            InputStream in = new FileInputStream(file);
            try {
                int done = 0;
                while (done < bytes.length) {
                    int n = in.read(bytes, done,
                        bytes.length - done);
                    if (n < 0) break;
                    done += n;
                }
            } finally {
                in.close();
            }
            byte[] tagged = mp4AddTags(bytes, title, artist, album);
            if (tagged == null) {
                st.exportNote = "Tags could not be written into "
                    + "this file; the sound itself is complete.";
                return;
            }
            OutputStream out = new FileOutputStream(file);
            try {
                out.write(tagged);
            } finally {
                out.close();
            }
            st.exportNote = "Title, artist and album tags "
                + "were written into the file.";
        } catch (Exception e) {
            st.exportNote = "Tags could not be written into "
                + "this file; the sound itself is complete.";
        }
    }

    // ================= Video Editor =================

    private static final class Clip {
        String uri;
        String name;
        double start;
        double end;
        double durationSec;
        long gapBeforeMs;
        double volumePercent = 100;
        long fadeInMs;
        long fadeOutMs;
        double speedPercent = 100;
    }

    private static final class VideoState extends EditorState {
        Uri uri;
        String name = "";
        double durationSec;
        int rotation;
        int width;
        int height;
        boolean hasAudio;
        int generation;
        TextView info;
        TextView clipsCount;
        LinearLayout clipsBox;
        EditText startField;
        EditText endField;
        VideoView videoView;
        final List<Clip> clips = new ArrayList<Clip>();
        boolean prepared;
        boolean paused;
        boolean playingSelection;
        long playStartMs;
        long playEndMs;
        boolean pendingPlay;
        double pendingStart;
        double pendingEnd;
        final Handler handler = new Handler(Looper.getMainLooper());
        Runnable stopCheck;
        // Settings sections
        EditText speedField;
        CheckBox muteCheck;
        EditText volumeField;
        EditText fadeInField;
        EditText fadeOutField;
        Spinner soundModeSpinner;
        Uri soundUri;
        String soundName = "";
        double soundDurationSec;
        TextView soundInfo;
        EditText soundVolumeField;
        CheckBox soundRepeatCheck;
        Spinner sizeSpinner;
        EditText widthField;
        EditText heightField;
        Spinner backgroundSpinner;
        EditText cropLeftField;
        EditText cropRightField;
        EditText cropTopField;
        EditText cropBottomField;
        Spinner rotateSpinner;
        CheckBox flipHorizontalCheck;
        CheckBox flipVerticalCheck;
        EditText titleField;
        Spinner titlePositionSpinner;
        EditText titleSizeField;
        Uri subtitleUri;
        String subtitleName = "";
        TextView subtitleInfo;
        CheckBox subtitleBurnCheck;
        EditText subtitleSizeField;
        Uri overlayUri;
        String overlayName = "";
        TextView overlayInfo;
        Spinner overlayPositionSpinner;
        EditText overlaySizeField;
        EditText overlayOpacityField;
        Spinner filterSpinner;
        EditText brightnessField;
        EditText contrastField;
        EditText saturationField;
        EditText hueField;
        CheckBox blurCheck;
        Spinner fpsSpinner;
        Spinner videoBitrateSpinner;
        Spinner audioBitrateSpinner;
        EditText splitField;
        EditText frameAtField;
        Spinner gifFpsSpinner;
        Spinner gifWidthSpinner;
        Spinner extractFormatSpinner;
        // Jumbo state
        final JumboCore.Markers markers = new JumboCore.Markers(0);
        MarkerControls markerControls;
        SoundDesignControls soundControls;
        boolean loopSelection;
        MediaPlayer previewPlayer;
        String inputCodec = "";
        int inputBitrateKbps;
        int inputAudioBitrateKbps;
        int inputFps;
        boolean qualityConfirmPending;
        List<long[]> silencePreviewRanges;
        int silencePreviewIndex;
        Clip clipboardClip;
        EditText clipNumber;
        EditText clipDestination;
        TimeFields clipStart;
        TimeFields clipEnd;
        EditText clipGap;
        EditText clipVolume;
        EditText clipFadeIn;
        EditText clipFadeOut;
        EditText clipSpeed;
        TextView conversionInfo;
    }

    public static Ui.Screen videoEditor(final MainActivity act) {
        return videoEditor(act, null);
    }

    /** Open the video interface with a file already loaded. */
    public static Ui.Screen videoEditorWith(final MainActivity act,
            final Uri initial) {
        return videoEditor(act, initial);
    }

    private static Ui.Screen videoEditor(final MainActivity act,
            final Uri initial) {
        final VideoState st = new VideoState();
        final Ui.Screen screen =
            new Ui.Screen(act, "BCW Jumbo Media Editor, Video");
        st.screen = screen;
        final Filter filter = new Filter(screen);
        NativeTools.backButton(screen);
        screen.hint("BCW Jumbo Media Editor, video. Your "
            + "video and its preview stay at the top. Below "
            + "them, feature tiles sit three in each row "
            + "under their categories. Double tap a tile to "
            + "open only that feature, with the preview and "
            + "only its controls. Sound, background music "
            + "and effects are inside the Mix feature. "
            + JumboCore.VIDEO_INPUT_WORDS + " "
            + JumboCore.VIDEO_OUTPUT_WORDS);
        screen.placeStatus();
        final Transport transport = videoTransport(act, st);
        screen.subheading("Your video file");
        fbtn(filter, "Pick a video file", "open load choose",
            new Ui.Action() {
                public void run() {
                    pickJumbo(act, new String[]{"video/*"},
                        new MainActivity.UriCallback() {
                            public void run(Uri uri) {
                                if (uri != null) {
                                    loadVideo(act, st, uri, null);
                                }
                            }
                        });
                }
            });
        st.info = fline(filter, "No video file loaded.",
            "file name duration size information");
        st.videoView = new VideoView(act);
        st.videoView.setContentDescription("Video preview");
        st.videoView.setFocusable(true);
        st.videoView.setImportantForAccessibility(
            View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        st.videoView.setSoundEffectsEnabled(true);
        screen.add(st.videoView, 10);
        LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(act, 240));
        vp.topMargin = dp(act, 10);
        st.videoView.setLayoutParams(vp);
        filter.register(st.videoView, "video preview picture");
        setupVideoListeners(act, st);
        final Panels panels = new Panels(act, screen, st,
            st.markers, new Ui.Action() {
                public void run() {
                    playVideoSelection(act, st);
                }
            }, new Ui.Action() {
                public void run() {
                    st.markers.resetStart();
                    st.markers.resetEnd();
                    transport.selectionChanged(
                        st.markers.startMs, st.markers.endMs);
                    if (st.markerControls != null) {
                        st.markerControls.refresh();
                    }
                    screen.announce("Markers reset. The "
                        + "whole video is selected again.");
                }
            }, "Search video features");

        panels.begin("Edit", "Trim",
            "cut keep delete copy paste markers start end");
        filter.heading("Trim", "cut keep delete copy paste");
        fhint(filter, "The video preview stays at the top "
            + "of the screen. Set start and end with the "
            + "separate hours, minutes, seconds and "
            + "milliseconds boxes, or lock markers while "
            + "watching below. Then keep, delete, copy or "
            + "paste the selected part.", "trim markers");
        st.startField = screenTimeField(act, screen, filter,
            st, "Trim start time", "Trim start, seconds", 0,
            null, "cut begin from", false);
        st.endField = screenTimeField(act, screen, filter,
            st, "Trim end time", "Trim end, seconds", 0,
            null, "cut finish to", false);
        fbtn(filter, "Play selected part", "listen watch preview",
            new Ui.Action() {
                public void run() { playVideoSelection(act, st); }
            });
        fbtn(filter, "Pause playback", "pause halt",
            new Ui.Action() {
                public void run() { pauseVideo(st); }
            });
        fbtn(filter, "Stop playback", "stop halt",
            new Ui.Action() {
                public void run() { stopVideo(st, true); }
            });
        st.markerControls = new MarkerControls(act, screen,
            filter, st, st.markers, transport);
        filter.heading("Trim actions on selected part",
            "keep delete cut copy paste loop");
        fbtn(filter, "Keep selected part only and export it",
            "trim keep export selected mp4",
            new Ui.Action() {
                public void run() { exportVideoTrim(act, st); }
            });
        fbtn(filter,
            "Delete selected part and export the rest",
            "cut delete middle join rest",
            new Ui.Action() {
                public void run() {
                    exportVideoDeleteSelected(act, st);
                }
            });
        fbtn(filter, "Copy selected part",
            "copy selected part clipboard clip",
            new Ui.Action() {
                public void run() {
                    try {
                        double[] sel = videoSelection(st);
                        Clip clip = new Clip();
                        clip.uri = st.uri.toString();
                        clip.name = st.name;
                        clip.start = sel[0];
                        clip.end = sel[1];
                        clip.durationSec = st.durationSec;
                        st.clipboardClip = clip;
                        screen.ok("Selected part copied, from "
                            + fmtSec(sel[0]) + " to "
                            + fmtSec(sel[1]) + " seconds. "
                            + "Paste it into the Merge list "
                            + "here, or at any position in "
                            + "the Timeline feature.");
                    } catch (IllegalArgumentException e) {
                        screen.err(e.getMessage());
                    }
                }
            });
        fbtn(filter, "Paste copied part into Merge list",
            "paste copied part merge clips",
            new Ui.Action() {
                public void run() {
                    if (st.clipboardClip == null) {
                        screen.err("Copy a selected part "
                            + "first.");
                        return;
                    }
                    st.clips.add(copyClip(st.clipboardClip));
                    saveClips(act, st);
                    renderClips(act, st);
                    screen.ok("Copied part pasted into the "
                        + "Merge list at position "
                        + st.clips.size() + " of "
                        + st.clips.size() + ". Open the "
                        + "Merge feature to order the clips "
                        + "and export them together.");
                }
            });
        fbtn(filter, "Loop selected part",
            "loop repeat watch preview",
            new Ui.Action() {
                public void run() {
                    transport.playRange(st.markers.startMs,
                        st.markers.endMs, true);
                }
            });
        panels.begin("Make and save", "Extract sound",
            "extract sound audio save m4a wav ogg aac amr");
        filter.heading("Extract sound from video",
            "extract audio sound save");
        addMarkerStrip(act, screen, filter, panels, st,
            st.markers, transport);
        fhint(filter, "The sound of the selected part is "
            + "saved as its own audio file. To change the "
            + "sound, add background music or effects, use "
            + "the Mix feature inside this video editor.",
            "extract sound mix");
        st.extractFormatSpinner = regSpin(st,
            "Extract sound format",
            fspin(filter, "Extract sound format",
                new String[]{
                    "M4A, AAC sound, small file",
                    "WAV, large file, best quality",
                    "OGG Opus, small file",
                    "AAC, raw AAC sound file",
                    "AMR-NB, voice only",
                    "AMR-WB, voice only"},
                "extract format type"));
        fbtn(filter, "Extract sound in chosen format",
            "extract audio sound save export",
            new Ui.Action() {
                public void run() {
                    exportVideoSound(act, st,
                        st.extractFormatSpinner
                            .getSelectedItemPosition());
                }
            });

        panels.begin("Edit", "Merge",
            "merge join combine many videos clips order");
        filter.heading("Merge: choose clips in order",
            "merge join combine clips order");
        fhint(filter, "Add as many clips or whole videos "
            + "as you need, in the order they should play. "
            + "Move each clip up or down in the list, then "
            + "export them together. Size and quality "
            + "settings are in the Size and crop and Convert "
            + "features; gap, volume and fade for each clip "
            + "are in the Timeline feature.",
            "merge order settings");
        addMarkerStrip(act, screen, filter, panels, st,
            st.markers, transport);
        fbtn(filter, "Add selected part to Merge list",
            "clip add part join",
            new Ui.Action() {
                public void run() { addClip(act, st); }
            });
        fbtn(filter, "Add another video file to Merge list",
            "clip add video join merge different",
            new Ui.Action() {
                public void run() {
                    pickJumbo(act, new String[]{"video/*"},
                        new MainActivity.UriCallback() {
                            public void run(Uri uri) {
                                if (uri != null) {
                                    addClipFile(act, st, uri);
                                }
                            }
                        });
                }
            });
        st.clipsCount = fline(filter,
            "Merge list, total 0 clips",
            "clips list count join");
        st.clipsBox = container(screen);
        filter.register(st.clipsBox, "clips list delete move join");
        fhint(filter, "Clips from the same video with no "
            + "settings changed join by fast copy. Clips from "
            + "different videos, or any setting changed, join "
            + "by re-encoding with your Size, Sound and "
            + "Convert settings.",
            "join clips fast copy");
        fbtn(filter, "Export merged clips as MP4 in this order",
            "join merge combine export clips",
            new Ui.Action() {
                public void run() { exportJoinedClips(act, st); }
            });
        fbtn(filter, "Open Convert feature for merge settings",
            "merge settings quality convert",
            new Ui.Action() {
                public void run() {
                    panels.openByName("Convert and export");
                }
            });

        panels.begin("Edit", "Split",
            "split divide two videos point");
        filter.heading("Split into two videos",
            "split divide two parts");
        addMarkerStrip(act, screen, filter, panels, st,
            st.markers, transport);
        st.splitField = screenTimeField(act, screen, filter,
            st, "Split point time", "Split point, seconds", 0,
            "The video is exported as two files, before and "
            + "after this time, with your other settings.",
            "split divide two parts", false);
        fbtn(filter, "Use playhead time as split point",
            "split playhead marker time",
            new Ui.Action() {
                public void run() {
                    st.markers.setPlayhead(
                        transport.positionMs());
                    st.splitField.setText(String.format(
                        Locale.ENGLISH, "%.3f",
                        st.markers.playheadMs / 1000.0));
                    panels.refreshMarkerLines();
                    screen.announce("Split point set to the "
                        + "playhead at " + JumboCore.timeWords(
                            st.markers.playheadMs) + ".");
                }
            });
        fbtn(filter, "Split into two videos at split point",
            "split divide two parts",
            new Ui.Action() {
                public void run() { exportVideoSplit(act, st); }
            });
        panels.begin("Edit", "Timeline",
            "timeline clips insert copy paste move gap fade");
        addVideoTimelineControls(act, screen, filter, st,
            panels, transport);

        panels.begin("Picture", "Size and crop",
            "size resize crop rotate flip background");
        filter.heading("Size, crop, rotate and background",
            "size resize resolution crop rotate flip background "
            + "pad blur bars width height");
        addMarkerStrip(act, screen, filter, panels, st,
            st.markers, transport);
        st.sizeSpinner = regSpin(st, "Video size",
            fspin(filter, "Video size", new String[]{
                "Original size", "1920 by 1080, full HD",
                "1280 by 720, HD", "854 by 480",
                "640 by 360, small",
                "1080 by 1920, tall full HD",
                "720 by 1280, tall HD",
                "1080 by 1080, square",
                "Custom width and height below"},
                "resize resolution size"));
        st.widthField = regField(st, ffld(filter,
            "Custom width, pixels", Ui.INPUT_NUMBER,
            "Only for custom size. Even number, 160 to 3840.",
            "width custom size"));
        st.widthField.setText("1280");
        st.heightField = regField(st, ffld(filter,
            "Custom height, pixels", Ui.INPUT_NUMBER,
            "Only for custom size. Even number, 160 to 3840.",
            "height custom size"));
        st.heightField.setText("720");
        st.backgroundSpinner = regSpin(st,
            "When the size shape is different",
            fspin(filter, "When the size shape is different",
                new String[]{
                    "Black bars, whole picture kept",
                    "Blurred background, whole picture kept",
                    "Fill the size, edges cropped",
                    "Stretch to the size, picture may bend"},
                "background pad bars blur fill stretch"));
        st.cropLeftField = regField(st, ffld(filter,
            "Crop from left, percent", NativeTools.INPUT_DECIMAL,
            "0 is no crop.", "crop left cut edge"));
        st.cropLeftField.setText("0");
        st.cropRightField = regField(st, ffld(filter,
            "Crop from right, percent",
            NativeTools.INPUT_DECIMAL, null,
            "crop right cut edge"));
        st.cropRightField.setText("0");
        st.cropTopField = regField(st, ffld(filter,
            "Crop from top, percent", NativeTools.INPUT_DECIMAL,
            null, "crop top cut edge"));
        st.cropTopField.setText("0");
        st.cropBottomField = regField(st, ffld(filter,
            "Crop from bottom, percent",
            NativeTools.INPUT_DECIMAL, null,
            "crop bottom cut edge"));
        st.cropBottomField.setText("0");
        st.rotateSpinner = regSpin(st, "Rotate video",
            fspin(filter, "Rotate video", new String[]{
                "No rotation", "Rotate 90 degrees",
                "Rotate 180 degrees, upside down",
                "Rotate 270 degrees"},
                "rotate turn sideways"));
        st.flipHorizontalCheck = regCheck(st, fchk(filter,
            "Flip left and right, mirror", false,
            "flip mirror horizontal"));
        st.flipVerticalCheck = regCheck(st, fchk(filter,
            "Flip top and bottom", false, "flip vertical"));

        panels.begin("Sound", "Speed",
            "speed fast slow tempo");
        filter.heading("Video speed",
            "speed fast slow tempo");
        addMarkerStrip(act, screen, filter, panels, st,
            st.markers, transport);
        st.speedField = regField(st, ffld(filter,
            "Video speed, percent", NativeTools.INPUT_DECIMAL,
            "50 to 200. 100 is normal. Sound pitch stays "
            + "the same.", "speed fast slow tempo"));
        st.speedField.setText("100");
        panels.begin("Sound", "Mix",
            "mix sound music background effects ducking "
            + "replace add volume fade mute",
            new Ui.Action() {
                public void run() {
                    previewVideoDraft(act, st, null, null,
                        st.markers.startMs, st.markers.endMs);
                }
            });
        filter.heading(
            "Mix: video sound, music and effects",
            "sound music background mix volume fade mute");
        fhint(filter, "Everything for this video's sound "
            + "is here inside the video editor: volume, "
            + "fades, mute, replacing or adding a sound "
            + "file, background music tracks with ducking, "
            + "and effects in their own feature.",
            "mix sound music effects");
        st.muteCheck = regCheck(st, fchk(filter,
            "Mute, remove the original sound", false,
            "mute silent remove sound"));
        st.volumeField = regField(st, ffld(filter,
            "Sound volume, percent", NativeTools.INPUT_DECIMAL,
            "0 to 200. 100 is the original volume.",
            "volume loud quiet gain"));
        st.volumeField.setText("100");
        st.fadeInField = screenTimeField(act, screen, filter,
            st, "Sound fade in time", "Sound fade in, seconds",
            0, "Zero is no fade.", "fade in start", true);
        st.fadeOutField = screenTimeField(act, screen, filter,
            st, "Sound fade out time",
            "Sound fade out, seconds", 0, "Zero is no fade.",
            "fade out end", true);
        st.soundModeSpinner = regSpin(st, "Chosen sound file use",
            fspin(filter, "Chosen sound file use", new String[]{
                "Do not use a chosen sound file",
                "Replace the video sound with chosen file",
                "Add chosen file over the video sound"},
                "replace add sound music background"));
        fbtn(filter, "Pick sound file for replace or add",
            "pick sound music audio choose",
            new Ui.Action() {
                public void run() {
                    pickJumbo(act, new String[]{"audio/*", "video/*"},
                        new MainActivity.UriCallback() {
                            public void run(Uri uri) {
                                if (uri != null) {
                                    loadChosenSound(act, st, uri);
                                }
                            }
                        });
                }
            });
        st.soundInfo = fline(filter, "No sound file chosen.",
            "sound music file chosen");
        st.soundVolumeField = regField(st, ffld(filter,
            "Chosen sound volume, percent",
            NativeTools.INPUT_DECIMAL, null,
            "sound music volume loud"));
        st.soundVolumeField.setText("100");
        st.soundRepeatCheck = regCheck(st, fchk(filter,
            "Repeat chosen sound to fill the video", true,
            "sound music loop repeat"));
        fbtn(filter,
            "Open this video's sound in the audio editor "
            + "for detailed sound editing",
            "audio editor sound detailed edit",
            new Ui.Action() {
                public void run() {
                    if (st.uri == null) {
                        screen.err("Pick a video file first.");
                        return;
                    }
                    final Uri uri = st.uri;
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return audioEditor(act, uri);
                        }
                    });
                }
            });
        st.soundControls = new SoundDesignControls(act, screen,
            filter, st, videoSoundHost(act, st), panels,
            st.markers, transport);
        // SoundDesign ends in Silence and noise; then Mix
        // reopens for the Jumbo export.
        fbtn(filter, "Analyze silence in selected part",
            "silence analyze gaps quiet",
            new Ui.Action() {
                public void run() { analyzeSilenceVideo(act, st); }
            });
        fbtn(filter,
            "Export video with silence removed",
            "silence remove skip export video",
            new Ui.Action() {
                public void run() {
                    exportVideoJumbo(act, st, true);
                }
            });
        panels.begin("Sound", "Mix",
            "mix sound music background effects ducking");
        filter.heading("Mix export",
            "jumbo music effects export");
        fbtn(filter,
            "Export Jumbo video, music and effects",
            "jumbo music effects ducking export video",
            new Ui.Action() {
                public void run() {
                    exportVideoJumbo(act, st, false);
                }
            });
        fbtn(filter, "Stop preview",
            "preview stop halt",
            new Ui.Action() {
                public void run() {
                    stopPreviewPlayer(st.previewPlayer);
                    st.previewPlayer = null;
                    screen.announce("Preview stopped.");
                }
            });

        panels.begin("Picture", "Text and overlay",
            "text title subtitle logo picture overlay");
        filter.heading("Text, subtitles and picture overlay",
            "text title subtitle captions logo picture overlay "
            + "watermark");
        addMarkerStrip(act, screen, filter, panels, st,
            st.markers, transport);
        st.titleField = regField(st, ffld(filter,
            "Title text on the video", Ui.INPUT_TEXT,
            "Leave empty for no title.",
            "text title words overlay"));
        st.titlePositionSpinner = regSpin(st, "Title position",
            fspin(filter, "Title position", new String[]{
                "Bottom centre", "Top centre", "Centre",
                "Bottom left", "Bottom right"},
                "title text position place"));
        st.titleSizeField = regField(st, ffld(filter,
            "Title text size", Ui.INPUT_NUMBER,
            "20 to 200. Bigger is larger text.",
            "title text size"));
        st.titleSizeField.setText("48");
        fbtn(filter, "Pick subtitle file, SRT or VTT",
            "subtitle captions srt vtt pick",
            new Ui.Action() {
                public void run() {
                    act.pickFile(new String[]{"text/*",
                            "application/x-subrip"},
                        new MainActivity.UriCallback() {
                            public void run(Uri uri) {
                                if (uri != null) {
                                    st.subtitleUri = uri;
                                    st.subtitleName =
                                        displayName(act, uri);
                                    st.subtitleInfo.setText(
                                        "Subtitle file: "
                                        + st.subtitleName);
                                    screen.ok("Subtitle file "
                                        + "chosen: "
                                        + st.subtitleName);
                                }
                            }
                        });
                }
            });
        st.subtitleInfo = fline(filter, "No subtitle file chosen.",
            "subtitle captions file");
        st.subtitleBurnCheck = regCheck(st, fchk(filter,
            "Burn subtitles into the video picture", false,
            "subtitle burn captions picture"));
        st.subtitleSizeField = regField(st, ffld(filter,
            "Subtitle text size", Ui.INPUT_NUMBER,
            "20 to 200.", "subtitle text size"));
        st.subtitleSizeField.setText("40");
        fbtn(filter, "Save subtitles as SRT file",
            "subtitle save srt sidecar convert",
            new Ui.Action() {
                public void run() { exportSubtitleSrt(act, st); }
            });
        fbtn(filter, "Pick picture or logo to put on video",
            "picture logo image overlay watermark pick",
            new Ui.Action() {
                public void run() {
                    pickJumbo(act, new String[]{"image/*"},
                        new MainActivity.UriCallback() {
                            public void run(Uri uri) {
                                if (uri != null) {
                                    st.overlayUri = uri;
                                    st.overlayName =
                                        displayName(act, uri);
                                    st.overlayInfo.setText(
                                        "Picture on video: "
                                        + st.overlayName);
                                    screen.ok("Picture chosen: "
                                        + st.overlayName);
                                }
                            }
                        });
                }
            });
        st.overlayInfo = fline(filter, "No picture chosen.",
            "picture logo image overlay");
        st.overlayPositionSpinner = regSpin(st,
            "Picture position",
            fspin(filter, "Picture position", new String[]{
                "Bottom right", "Bottom left", "Top right",
                "Top left", "Centre"},
                "picture logo position place"));
        st.overlaySizeField = regField(st, ffld(filter,
            "Picture size, percent of video width",
            NativeTools.INPUT_DECIMAL, "5 to 100.",
            "picture logo size"));
        st.overlaySizeField.setText("25");
        st.overlayOpacityField = regField(st, ffld(filter,
            "Picture opacity, percent",
            NativeTools.INPUT_DECIMAL,
            "100 is solid, lower is see-through.",
            "picture logo opacity transparent"));
        st.overlayOpacityField.setText("100");
        fbtn(filter, "Remove chosen picture from video",
            "picture logo remove clear",
            new Ui.Action() {
                public void run() {
                    st.overlayUri = null;
                    st.overlayName = "";
                    st.overlayInfo.setText("No picture chosen.");
                    screen.announce("Picture removed.");
                }
            });

        panels.begin("Picture", "Colours",
            "colour filter brightness contrast blur sepia");
        filter.heading("Colours and effects",
            "colour color filter effects brightness contrast "
            + "saturation hue grayscale sepia blur");
        addMarkerStrip(act, screen, filter, panels, st,
            st.markers, transport);
        st.filterSpinner = regSpin(st, "Colour filter",
            fspin(filter, "Colour filter", new String[]{
                "No filter", "Grayscale, black and white",
                "Invert colours", "Sepia, old photo",
                "Vivid, stronger colours", "Warm colours",
                "Cool colours"},
                "filter colour effect"));
        st.brightnessField = regField(st, ffld(filter,
            "Brightness change, percent",
            NativeTools.INPUT_DECIMAL,
            "Minus 50 to 50. 0 is original.",
            "brightness light dark"));
        st.brightnessField.setText("0");
        st.contrastField = regField(st, ffld(filter,
            "Contrast, percent", NativeTools.INPUT_DECIMAL,
            "50 to 150. 100 is original.", "contrast"));
        st.contrastField.setText("100");
        st.saturationField = regField(st, ffld(filter,
            "Colour strength, percent",
            NativeTools.INPUT_DECIMAL,
            "0 is black and white, 100 original, 200 strongest.",
            "saturation colour strength"));
        st.saturationField.setText("100");
        st.hueField = regField(st, ffld(filter,
            "Hue change, degrees", NativeTools.INPUT_DECIMAL,
            "Minus 180 to 180. 0 is original colours.",
            "hue colour shift"));
        st.hueField.setText("0");
        st.blurCheck = regCheck(st, fchk(filter,
            "Blur the whole video", false, "blur soft"));

        panels.begin("Make and save", "Convert and export",
            "convert export mp4 quality bitrate reverse");
        filter.heading("Convert and export",
            "export save convert mp4 bitrate frames per "
            + "second quality reverse");
        addMarkerStrip(act, screen, filter, panels, st,
            st.markers, transport);
        st.fpsSpinner = regSpin(st, "Frames per second",
            fspin(filter, "Frames per second", new String[]{
                "Original frames per second", "60", "30",
                "25", "24", "15"},
                "fps frame rate"));
        st.videoBitrateSpinner = regSpin(st, "Video quality, bitrate",
            fspin(filter, "Video quality, bitrate", new String[]{
                "Automatic quality", "8000 kbps, best",
                "5000 kbps", "2500 kbps", "1200 kbps",
                "600 kbps, smallest"},
                "bitrate quality size"));
        st.audioBitrateSpinner = regSpin(st, "Sound quality, bitrate",
            fspin(filter, "Sound quality, bitrate", new String[]{
                "64 kbps", "96 kbps", "128 kbps",
                "192 kbps", "256 kbps"},
                "audio bitrate quality"));
        st.audioBitrateSpinner.setSelection(2);
        st.conversionInfo = fline(filter,
            "Conversion details will appear after a video loads.",
            "conversion input output quality codec bitrate");
        fbtn(filter, "Hear conversion details and quality warning",
            "conversion quality warning input output codec",
            new Ui.Action() {
                public void run() {
                    try {
                        String words = videoConversionWords(st);
                        st.conversionInfo.setText(words);
                        screen.announce(words);
                    } catch (IllegalArgumentException e) {
                        screen.err(e.getMessage());
                    }
                }
            });
        fbtn(filter, "Export video with settings above as MP4",
            "export save settings re-encode mp4",
            new Ui.Action() {
                public void run() {
                    exportVideoWithSettings(act, st);
                }
            });
        fhint(filter, "Fast copy below copies without "
            + "re-encoding: fast, original quality, settings "
            + "above do not apply, and it may begin a little "
            + "before your trim start at the nearest keyframe.",
            "fast copy keyframe");
        fbtn(filter, "Export trimmed video as MP4",
            "export save fast copy trim",
            new Ui.Action() {
                public void run() { exportVideoTrim(act, st); }
            });
        fbtn(filter, "Reverse selected part and export as MP4",
            "reverse backwards export",
            new Ui.Action() {
                public void run() { exportVideoReverse(act, st); }
            });
        fhint(filter, "Reverse works for a selected part up "
            + "to 15 seconds and makes a smaller video, "
            + "because every frame is turned around.",
            "reverse limit");
        fbtn(filter, "Cancel export", "stop cancel",
            new Ui.Action() {
                public void run() { cancelExport(st); }
            });
        st.shareBtn = fbtn(filter, "Share last exported file",
            "share send", new Ui.Action() {
                public void run() { shareLast(act, st); }
            });
        fbtn(filter, "Hide processing and use rest of app",
            "hide background processing notification",
            new Ui.Action() {
                public void run() { hideProcessing(act, st); }
            });

        panels.begin("Make and save", "GIF and frame",
            "gif frame picture photo capture");
        filter.heading("GIF and frame picture",
            "gif frame picture photo capture");
        addMarkerStrip(act, screen, filter, panels, st,
            st.markers, transport);
        st.gifFpsSpinner = regSpin(st, "GIF frames per second",
            fspin(filter, "GIF frames per second", new String[]{
                "5", "10", "15"}, "gif frames fps"));
        st.gifFpsSpinner.setSelection(1);
        st.gifWidthSpinner = regSpin(st, "GIF width",
            fspin(filter, "GIF width", new String[]{
                "320 pixels", "480 pixels", "640 pixels"},
                "gif width size"));
        st.gifWidthSpinner.setSelection(1);
        fhint(filter, "GIF export uses the selected part, "
            + "up to 30 seconds. Longer parts are cut at "
            + "30 seconds and the export message says so.",
            "gif limit");
        fbtn(filter, "Export selected part as GIF picture",
            "gif export animated picture",
            new Ui.Action() {
                public void run() { exportVideoGif(act, st); }
            });
        fbtn(filter, "Capture current frame as picture",
            "frame picture photo capture snapshot",
            new Ui.Action() {
                public void run() { captureFrame(act, st); }
            });
        st.frameAtField = screenTimeField(act, screen, filter,
            st, "Frame picture at time",
            "Frame picture at, seconds", 0, null,
            "frame picture second capture", false);
        fbtn(filter, "Capture frame picture at that time",
            "frame picture photo capture second",
            new Ui.Action() {
                public void run() {
                    double at = fieldNumQuiet(st.frameAtField);
                    captureFrameAt(act, st,
                        Math.max(0, Math.round(at * 1000)));
                }
            });
        panels.begin("Make and save", "Project",
            "project save open undo settings");
        filter.heading("Project and undo",
            "project save open undo settings");
        fbtn(filter, "Undo, back to settings before last action",
            "undo restore settings",
            new Ui.Action() {
                public void run() { undoSettings(st); }
            });
        fbtn(filter, "Save video project",
            "project save settings",
            new Ui.Action() {
                public void run() { saveVideoProject(act, st); }
            });
        fbtn(filter, "Open saved video project",
            "project open load settings",
            new Ui.Action() {
                public void run() { openVideoProject(act, st); }
            });
        fbtn(filter, "Delete saved video project",
            "project delete remove",
            new Ui.Action() {
                public void run() {
                    ApiClient.putPref(act, VIDEO_PROJECT_KEY, "");
                    screen.ok("Saved video project deleted.");
                }
            });
        NativeTools.backButton(screen);
        panels.finish();
        screen.onHide = new Runnable() {
            public void run() {
                // Leaving stops picture/sound only. Export
                // keeps running in background processing.
                stopVideo(st, false);
                stopPreviewPlayer(st.previewPlayer);
                st.previewPlayer = null;
            }
        };
        loadClips(act, st);
        renderClips(act, st);
        if (initial != null) {
            screen.root.post(new Runnable() {
                public void run() {
                    loadVideo(act, st, initial, null);
                }
            });
        }
        return screen;
    }

    private static void setupVideoListeners(final MainActivity act,
            final VideoState st) {
        st.videoView.setOnPreparedListener(
            new MediaPlayer.OnPreparedListener() {
                public void onPrepared(MediaPlayer mp) {
                    st.prepared = true;
                    if (st.pendingPlay) {
                        st.pendingPlay = false;
                        beginVideoSegment(st, st.pendingStart,
                            st.pendingEnd);
                    } else {
                        // Show the first frame in the preview.
                        try { st.videoView.seekTo(1); }
                        catch (Exception ignored) {}
                    }
                }
            });
        st.videoView.setOnCompletionListener(
            new MediaPlayer.OnCompletionListener() {
                public void onCompletion(MediaPlayer mp) {
                    if (st.playingSelection) {
                        st.playingSelection = false;
                        st.paused = false;
                        stopVideoCheck(st);
                        st.screen.announce(
                            "Finished playing selected part.");
                    }
                }
            });
        st.videoView.setOnErrorListener(new MediaPlayer.OnErrorListener() {
            public boolean onError(MediaPlayer mp, int what, int extra) {
                st.prepared = false;
                st.playingSelection = false;
                st.pendingPlay = false;
                stopVideoCheck(st);
                st.screen.err("This video could not be played on "
                    + "this phone. It may use a format the phone "
                    + "cannot play. Trim, clips and export may "
                    + "still work for MP4 files.");
                return true;   // no system error dialog
            }
        });
    }

    /**
     * Load a video into the preview and read its details. When
     * playClip is not null, that segment starts playing as soon as
     * the preview is ready (used by the clip list).
     */
    private static void loadVideo(final MainActivity act,
            final VideoState st, final Uri uri, final Clip playClip) {
        stopVideo(st, false);
        final int gen = ++st.generation;
        st.uri = uri;
        st.name = displayName(act, uri);
        st.durationSec = 0;
        st.rotation = 0;
        st.prepared = false;
        st.info.setText("Loading " + st.name);
        if (playClip != null) {
            st.pendingPlay = true;
            st.pendingStart = playClip.start;
            st.pendingEnd = playClip.end;
        }
        try {
            st.videoView.setVideoURI(uri);
        } catch (Exception e) {
            st.screen.err("This video could not be opened.");
        }
        new Thread(new Runnable() {
            public void run() {
                String infoText = null;
                String error = null;
                double duration = 0;
                int rotation = 0;
                int vidWidth = 0;
                int vidHeight = 0;
                boolean audioTrack = false;
                String inCodec = "";
                int inBitrate = 0;
                int inAudioBitrate = 0;
                int inFps = 0;
                MediaMetadataRetriever retriever =
                    new MediaMetadataRetriever();
                try {
                    retriever.setDataSource(act, uri);
                    String dur = retriever.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_DURATION);
                    if (dur != null) duration = Long.parseLong(dur) / 1000.0;
                    String w = retriever.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH);
                    String hgt = retriever.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT);
                    String rot = retriever.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION);
                    if (rot != null) rotation = Integer.parseInt(rot);
                    if (w != null) vidWidth = Integer.parseInt(w);
                    if (hgt != null) vidHeight = Integer.parseInt(hgt);
                    String hasAudio = retriever.extractMetadata(
                        MediaMetadataRetriever
                            .METADATA_KEY_HAS_AUDIO);
                    audioTrack = "yes".equals(hasAudio);
                    String br = retriever.extractMetadata(
                        MediaMetadataRetriever
                            .METADATA_KEY_BITRATE);
                    if (br != null) {
                        try {
                            inBitrate = (int) Math.round(
                                Long.parseLong(br) / 1000.0);
                        } catch (Exception ignored) {}
                    }
                    StringBuilder sb = new StringBuilder(st.name);
                    if (duration > 0) {
                        sb.append(", ").append(durationWords(duration));
                    } else {
                        sb.append(", duration not known");
                    }
                    if (w != null && hgt != null) {
                        sb.append(", size ").append(w)
                            .append(" by ").append(hgt);
                    }
                    sb.append(audioTrack ? ", with sound"
                        : ", no sound track");
                    infoText = sb.toString();
                } catch (Exception e) {
                    error = "This video file could not be read. "
                        + "Try an MP4 video.";
                } finally {
                    try { retriever.release(); } catch (Exception ignored) {}
                }
                if (error == null) {
                    ExtractorHandle h = null;
                    try {
                        h = openExtractor(act, uri);
                        int track = findTrack(h.extractor, "video/");
                        if (track >= 0) {
                            MediaFormat f = h.extractor
                                .getTrackFormat(track);
                            if (duration <= 0) {
                                duration = formatDurationUs(f)
                                    / 1000000.0;
                            }
                            String mime = f.getString(
                                MediaFormat.KEY_MIME);
                            inCodec = mime == null ? "" : mime;
                            if (f.containsKey(
                                    MediaFormat.KEY_BIT_RATE)) {
                                inBitrate = (int) Math.round(
                                    f.getInteger(
                                        MediaFormat.KEY_BIT_RATE)
                                        / 1000.0);
                            }
                            if (f.containsKey(
                                    MediaFormat.KEY_FRAME_RATE)) {
                                inFps = f.getInteger(
                                    MediaFormat.KEY_FRAME_RATE);
                            }
                        }
                        int aTrack = findTrack(h.extractor,
                            "audio/");
                        if (aTrack >= 0) {
                            MediaFormat af = h.extractor
                                .getTrackFormat(aTrack);
                            if (af.containsKey(
                                    MediaFormat.KEY_BIT_RATE)) {
                                inAudioBitrate = (int) Math.round(
                                    af.getInteger(
                                        MediaFormat.KEY_BIT_RATE)
                                        / 1000.0);
                            }
                        }
                    } catch (Exception ignored) {
                    } finally {
                        if (h != null) h.close();
                    }
                }
                final String info = infoText;
                final String err = error;
                final double dur = duration;
                final int rot = rotation;
                final int fWidth = vidWidth;
                final int fHeight = vidHeight;
                final boolean fAudio = audioTrack;
                final String fCodec = inCodec;
                final int fBitrate = inBitrate;
                final int fAudioBitrate = inAudioBitrate;
                final int fFps = inFps;
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (act.isFinishing() || gen != st.generation) {
                            return;
                        }
                        if (err != null) {
                            st.info.setText(st.name
                                + ", duration not known");
                            st.screen.err(err + " Preview and "
                                + "export may still work. Set trim "
                                + "start and end yourself.");
                            return;
                        }
                        st.durationSec = dur;
                        st.rotation = rot;
                        st.width = fWidth;
                        st.height = fHeight;
                        st.hasAudio = fAudio;
                        st.inputCodec = fCodec;
                        st.inputBitrateKbps = fBitrate;
                        st.inputAudioBitrateKbps = fAudioBitrate;
                        st.inputFps = fFps;
                        st.qualityConfirmPending = false;
                        st.info.setText(info);
                        st.markers.setDuration(
                            Math.round(dur * 1000), playClip == null
                                && !st.preserveTrimOnce);
                        if (st.markerControls != null) {
                            st.markerControls.refresh();
                        }
                        if (st.soundControls != null) {
                            st.soundControls.setDurations(
                                Math.round(dur * 1000));
                        }
                        refreshTimeFieldShapes(st,
                            Math.round(dur * 1000));
                        if (st.conversionInfo != null) {
                            try {
                                st.conversionInfo.setText(
                                    videoConversionWords(st));
                            } catch (Exception ignored) {}
                        }
                        if (playClip == null) {
                            if (st.preserveTrimOnce) {
                                st.preserveTrimOnce = false;
                            } else {
                                st.startField.setText("0");
                                if (dur > 0) {
                                    st.endField.setText(
                                        String.format(
                                            Locale.ENGLISH,
                                            "%.3f", dur));
                                }
                            }
                            st.screen.ok("Video loaded. " + info
                                + ". It and its preview are at "
                                + "the top of the screen. Open a "
                                + "feature tile below them, for "
                                + "example Trim, Merge, Mix or "
                                + "Convert and export.");
                        }
                    }
                });
            }
        }, "bcw-video-load").start();
    }

    private static double[] videoSelection(VideoState st)
            throws IllegalArgumentException {
        if (st.uri == null) {
            throw new IllegalArgumentException(
                "Pick a video file first.");
        }
        double start = fieldNum(st.startField, "Trim start, seconds");
        double end = fieldNum(st.endField, "Trim end, seconds");
        end = validateSelection(start, end, st.durationSec);
        long startMs = Math.round(start * 1000);
        long endMs = Math.round(end * 1000);
        if (st.durationSec > 0) {
            st.markers.durationMs =
                Math.round(st.durationSec * 1000);
        }
        if (startMs != st.markers.startMs
                || endMs != st.markers.endMs) {
            if (endMs > st.markers.startMs) {
                st.markers.setEnd(endMs);
            }
            st.markers.setStart(startMs);
            if (endMs > st.markers.startMs) {
                st.markers.setEnd(endMs);
            }
            if (st.markerControls != null) {
                st.markerControls.refresh();
            }
        }
        return new double[]{st.markers.startMs / 1000.0,
            st.markers.endMs / 1000.0};
    }

    private static void stopVideoCheck(VideoState st) {
        if (st.stopCheck != null) {
            st.handler.removeCallbacks(st.stopCheck);
            st.stopCheck = null;
        }
    }

    private static void stopVideo(VideoState st, boolean announce) {
        boolean wasActive = st.playingSelection || st.paused;
        stopVideoCheck(st);
        st.playingSelection = false;
        st.paused = false;
        st.pendingPlay = false;
        try {
            if (st.videoView != null && st.prepared) {
                st.videoView.pause();
                st.videoView.seekTo((int) st.playStartMs);
            }
        } catch (Exception ignored) {}
        if (announce) {
            st.screen.announce(wasActive
                ? "Stopped." : "Nothing is playing.");
        }
    }

    private static void pauseVideo(VideoState st) {
        if (st.uri == null || !st.prepared
                || !st.videoView.isPlaying()) {
            st.screen.info("Nothing is playing.");
            return;
        }
        st.videoView.pause();
        st.paused = true;
        stopVideoCheck(st);
        int pos = st.videoView.getCurrentPosition();
        st.markers.setPlayhead(pos);
        st.screen.announce("Paused at "
            + JumboCore.timeWords(pos)
            + ". Tap Resume playback to continue.");
    }

    private static void playVideoSelection(MainActivity act,
            VideoState st) {
        // Paused inside the selection: Play continues from there.
        if (st.paused && st.prepared && st.uri != null) {
            int pos = st.videoView.getCurrentPosition();
            if (pos >= st.playStartMs && pos < st.playEndMs) {
                st.paused = false;
                st.playingSelection = true;
                st.videoView.start();
                startVideoCheck(st);
                st.screen.announce("Playing again from "
                    + fmtSec(pos / 1000.0) + " seconds.");
                return;
            }
        }
        final double[] sel;
        try {
            sel = videoSelection(st);
        } catch (IllegalArgumentException e) {
            st.screen.err(e.getMessage());
            return;
        }
        if (!st.prepared) {
            st.pendingPlay = true;
            st.pendingStart = sel[0];
            st.pendingEnd = sel[1];
            st.screen.info("Preparing playback, please wait");
            return;
        }
        beginVideoSegment(st, sel[0], sel[1]);
    }

    private static void beginVideoSegment(final VideoState st,
            double startSec, double endSec) {
        stopVideoCheck(st);
        st.playStartMs = Math.round(startSec * 1000);
        st.playEndMs = Math.round(endSec * 1000);
        st.paused = false;
        st.playingSelection = true;
        try {
            st.videoView.seekTo((int) st.playStartMs);
            st.videoView.start();
        } catch (Exception e) {
            st.playingSelection = false;
            st.screen.err("This video could not be played.");
            return;
        }
        st.markers.setPlayhead(st.playStartMs);
        st.screen.announce("Playing from "
            + JumboCore.timeWords(st.playStartMs) + " to "
            + JumboCore.timeWords(st.playEndMs) + ".");
        startVideoCheck(st);
    }

    private static void startVideoCheck(final VideoState st) {
        stopVideoCheck(st);
        Runnable check = new Runnable() {
            public void run() {
                if (!st.playingSelection) return;
                int pos = -1;
                try { pos = st.videoView.getCurrentPosition(); }
                catch (Exception ignored) {}
                if (pos >= 0) st.markers.setPlayhead(pos);
                if (pos >= st.playEndMs) {
                    if (st.silencePreviewRanges != null
                            && st.silencePreviewIndex + 1
                                < st.silencePreviewRanges.size()) {
                        st.silencePreviewIndex++;
                        long[] range = st.silencePreviewRanges
                            .get(st.silencePreviewIndex);
                        beginVideoSegment(st, range[0] / 1000.0,
                            range[1] / 1000.0);
                        return;
                    }
                    st.silencePreviewRanges = null;
                    if (st.loopSelection) {
                        beginVideoSegment(st,
                            st.markers.startMs / 1000.0,
                            st.markers.endMs / 1000.0);
                        return;
                    }
                    st.playingSelection = false;
                    st.paused = false;
                    try { st.videoView.pause(); }
                    catch (Exception ignored) {}
                    st.screen.announce(
                        "Finished playing selected part.");
                    return;
                }
                st.handler.postDelayed(this, 100);
            }
        };
        st.stopCheck = check;
        st.handler.postDelayed(check, 100);
    }

    // ---------- clip list (saved in preferences) ----------

    private static void loadClips(MainActivity act, VideoState st) {
        st.clips.clear();
        try {
            String raw = ApiClient.pref(act, CLIPS_KEY);
            if (raw.isEmpty()) return;
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                Clip clip = new Clip();
                clip.uri = o.optString("uri", "");
                clip.name = o.optString("name", "video");
                clip.start = o.optDouble("start", 0);
                clip.end = o.optDouble("end", 0);
                clip.durationSec = o.optDouble("duration", 0);
                clip.gapBeforeMs = o.optLong("gapMs", 0);
                clip.volumePercent = o.optDouble("volume", 100);
                clip.fadeInMs = o.optLong("fadeInMs", 0);
                clip.fadeOutMs = o.optLong("fadeOutMs", 0);
                clip.speedPercent = o.optDouble("speed", 100);
                // end 0 means the whole video (clips added
                // from another file); older saved clips all
                // have a real end.
                if (!clip.uri.isEmpty()
                        && (clip.end > clip.start
                            || clip.end == 0)) {
                    st.clips.add(clip);
                }
            }
        } catch (Exception ignored) {
            st.clips.clear();
        }
    }

    private static void saveClips(MainActivity act, VideoState st) {
        try {
            JSONArray arr = new JSONArray();
            for (Clip clip : st.clips) {
                JSONObject o = new JSONObject();
                o.put("uri", clip.uri);
                o.put("name", clip.name);
                o.put("start", clip.start);
                o.put("end", clip.end);
                o.put("duration", clip.durationSec);
                o.put("gapMs", clip.gapBeforeMs);
                o.put("volume", clip.volumePercent);
                o.put("fadeInMs", clip.fadeInMs);
                o.put("fadeOutMs", clip.fadeOutMs);
                o.put("speed", clip.speedPercent);
                arr.put(o);
            }
            ApiClient.putPref(act, CLIPS_KEY, arr.toString());
        } catch (Exception ignored) {}
    }

    private static void addClip(MainActivity act, VideoState st) {
        final double[] sel;
        try {
            sel = videoSelection(st);
        } catch (IllegalArgumentException e) {
            st.screen.err(e.getMessage());
            return;
        }
        Clip clip = new Clip();
        clip.uri = st.uri.toString();
        clip.name = st.name;
        clip.start = sel[0];
        clip.end = sel[1];
        clip.durationSec = st.durationSec;
        st.clips.add(clip);
        saveClips(act, st);
        renderClips(act, st);
        st.screen.ok("Clip " + st.clips.size() + " added, from "
            + fmtSec(sel[0]) + " to " + fmtSec(sel[1])
            + " seconds. Total " + st.clips.size()
            + (st.clips.size() == 1 ? " clip." : " clips."));
    }

    private static void renderClips(final MainActivity act,
            final VideoState st) {
        st.clipsBox.removeAllViews();
        st.clipsCount.setText("Merge list, total " + st.clips.size()
            + (st.clips.size() == 1 ? " clip" : " clips"));
        if (st.clips.isEmpty()) {
            TextView none = Ui.lineText(act, "No clips yet.");
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
            p.topMargin = dp(act, 6);
            st.clipsBox.addView(none, p);
            return;
        }
        for (int i = 0; i < st.clips.size(); i++) {
            final int index = i;
            final Clip clip = st.clips.get(i);
            String where = clip.end > clip.start
                ? "from " + fmtSec(clip.start) + " to "
                    + fmtSec(clip.end) + " seconds"
                : "whole video";
            String label = clipToPart(clip).words(i,
                st.clips.size()) + ". Play";
            dynButton(act, st.clipsBox, label, new Ui.Action() {
                public void run() { playClip(act, st, clip); }
            });
            dynButton(act, st.clipsBox,
                "Load clip " + (i + 1) + " into timeline form",
                new Ui.Action() {
                    public void run() {
                        loadClipForm(st, index);
                        st.screen.announce("Clip " + (index + 1)
                            + " loaded into the timeline form.");
                    }
                });
            if (i > 0) {
                dynButton(act, st.clipsBox,
                    "Move clip " + (i + 1) + " up",
                    new Ui.Action() {
                        public void run() {
                            Clip moved = st.clips.remove(index);
                            st.clips.add(index - 1, moved);
                            saveClips(act, st);
                            renderClips(act, st);
                            st.screen.announce("Clip "
                                + (index + 1) + " moved up. "
                                + "It is now clip " + index
                                + " of " + st.clips.size() + ".");
                        }
                    });
            }
            if (i < st.clips.size() - 1) {
                dynButton(act, st.clipsBox,
                    "Move clip " + (i + 1) + " down",
                    new Ui.Action() {
                        public void run() {
                            Clip moved = st.clips.remove(index);
                            st.clips.add(index + 1, moved);
                            saveClips(act, st);
                            renderClips(act, st);
                            st.screen.announce("Clip "
                                + (index + 1) + " moved down. "
                                + "It is now clip " + (index + 2)
                                + " of " + st.clips.size() + ".");
                        }
                    });
            }
            dynButton(act, st.clipsBox,
                "Delete clip " + (i + 1) + ", " + where,
                new Ui.Action() {
                    public void run() {
                        if (index < st.clips.size()) {
                            st.clips.remove(index);
                            saveClips(act, st);
                            renderClips(act, st);
                            st.screen.announce("Clip " + (index + 1)
                                + " deleted. Total "
                                + st.clips.size()
                                + (st.clips.size() == 1
                                    ? " clip." : " clips."));
                        }
                    }
                });
        }
        dynButton(act, st.clipsBox, "Delete all clips",
            new Ui.Action() {
                public void run() {
                    st.clips.clear();
                    saveClips(act, st);
                    renderClips(act, st);
                    st.screen.announce("All clips deleted.");
                }
            });
    }

    private static void playClip(MainActivity act, VideoState st,
            Clip clip) {
        if (st.uri != null && clip.uri.equals(st.uri.toString())
                && st.prepared) {
            beginVideoSegment(st, clip.start, clip.end);
            return;
        }
        loadVideo(act, st, Uri.parse(clip.uri), clip);
        st.screen.info("Loading clip from " + clip.name
            + ", please wait");
    }

    // ---------- Jumbo video timeline / sound / converter ----------

    private static JumboCore.Part clipToPart(Clip clip) {
        JumboCore.Part part = new JumboCore.Part();
        part.uri = clip.uri;
        part.name = clip.name;
        part.sourceStartMs = Math.round(clip.start * 1000);
        part.sourceEndMs = clip.end > clip.start
            ? Math.round(clip.end * 1000) : 0;
        part.sourceDurationMs =
            Math.round(clip.durationSec * 1000);
        part.gapBeforeMs = clip.gapBeforeMs;
        part.volumePercent = clip.volumePercent;
        part.fadeInMs = clip.fadeInMs;
        part.fadeOutMs = clip.fadeOutMs;
        part.speedPercent = clip.speedPercent;
        return part;
    }

    private static Clip partToClip(JumboCore.Part part) {
        Clip clip = new Clip();
        clip.uri = part.uri;
        clip.name = part.name;
        clip.start = part.sourceStartMs / 1000.0;
        clip.end = part.sourceEndMs > part.sourceStartMs
            ? part.sourceEndMs / 1000.0 : 0;
        clip.durationSec = part.sourceDurationMs / 1000.0;
        clip.gapBeforeMs = part.gapBeforeMs;
        clip.volumePercent = part.volumePercent;
        clip.fadeInMs = part.fadeInMs;
        clip.fadeOutMs = part.fadeOutMs;
        clip.speedPercent = part.speedPercent;
        return clip;
    }

    private static Clip copyClip(Clip clip) {
        return partToClip(clipToPart(clip));
    }

    private static boolean clipNeedsSettings(Clip clip) {
        return clip.gapBeforeMs > 0
            || clip.volumePercent != 100
            || clip.fadeInMs > 0 || clip.fadeOutMs > 0
            || clip.speedPercent != 100;
    }

    private static int clipIndex(VideoState st) {
        int number = intNum(st.clipNumber, "Clip number");
        if (number < 1 || number > st.clips.size()) {
            throw new IllegalArgumentException(
                "Clip number must be between 1 and "
                + st.clips.size() + ".");
        }
        return number - 1;
    }

    private static void loadClipForm(VideoState st, int index) {
        Clip clip = st.clips.get(index);
        st.clipNumber.setText(String.valueOf(index + 1));
        st.clipStart.setMs(Math.round(clip.start * 1000));
        st.clipEnd.setMs(clip.end > clip.start
            ? Math.round(clip.end * 1000) : 0);
        st.clipGap.setText(trimNumText(clip.gapBeforeMs / 1000.0));
        st.clipVolume.setText(trimNumText(clip.volumePercent));
        st.clipFadeIn.setText(trimNumText(clip.fadeInMs / 1000.0));
        st.clipFadeOut.setText(
            trimNumText(clip.fadeOutMs / 1000.0));
        st.clipSpeed.setText(trimNumText(clip.speedPercent));
    }

    private static void replaceClips(MainActivity act,
            VideoState st, List<JumboCore.Part> parts) {
        st.clips.clear();
        for (JumboCore.Part part : parts) {
            st.clips.add(partToClip(part));
        }
        saveClips(act, st);
        renderClips(act, st);
    }

    private static List<JumboCore.Part> clipsAsParts(
            VideoState st) {
        List<JumboCore.Part> parts =
            new ArrayList<JumboCore.Part>();
        for (Clip clip : st.clips) parts.add(clipToPart(clip));
        return parts;
    }

    private static void addVideoTimelineControls(
            final MainActivity act, final Ui.Screen screen,
            Filter filter, final VideoState st,
            final Panels panels, final Transport transport) {
        filter.heading("Timeline clips",
            "timeline clip insert copy paste move split merge "
            + "gap volume fade speed delete selected join");
        addMarkerStrip(act, screen, filter, panels, st,
            st.markers, transport);
        LinearLayout box = container(screen);
        filter.register(box, "timeline clip insert copy paste "
            + "split merge gap");
        boxHint(act, box, "The Merge list is the timeline. "
            + "Insert a clip at any position, copy and paste "
            + "clips, split at the playhead, and merge truly "
            + "contiguous clips from the same video. Gap is "
            + "black silence before a clip and needs "
            + "re-encoding export.");
        st.clipNumber = boxField(act, box, st, "Clip number",
            Ui.INPUT_NUMBER, null, "1");
        st.clipDestination = boxField(act, box, st,
            "Destination position for move", Ui.INPUT_NUMBER,
            null, "1");
        st.clipStart = new TimeFields(act, box, st,
            "Clip source start time", 0);
        st.clipEnd = new TimeFields(act, box, st,
            "Clip source end time, zero means video end", 0);
        st.clipGap = syncedTimeField(act, box, st,
            "Gap before clip time", "Gap before clip, seconds",
            0, true);
        st.clipVolume = boxField(act, box, st,
            "Clip sound volume percent",
            NativeTools.INPUT_DECIMAL, null, "100");
        st.clipFadeIn = syncedTimeField(act, box, st,
            "Clip sound fade in time",
            "Clip sound fade in seconds", 0, true);
        st.clipFadeOut = syncedTimeField(act, box, st,
            "Clip sound fade out time",
            "Clip sound fade out seconds", 0, true);
        st.clipSpeed = boxField(act, box, st,
            "Clip speed percent", NativeTools.INPUT_DECIMAL,
            "50 to 200. Sound pitch stays the same.", "100");
        dynButton(act, box, "Apply settings to clip",
            new Ui.Action() {
                public void run() {
                    try {
                        int index = clipIndex(st);
                        Clip clip = st.clips.get(index);
                        long startMs = st.clipStart.getMs();
                        long endMs = st.clipEnd.getMs();
                        if (endMs > 0 && endMs <= startMs) {
                            throw new IllegalArgumentException(
                                "Clip end must be after clip "
                                + "start, or zero for video end.");
                        }
                        clip.start = startMs / 1000.0;
                        clip.end = endMs / 1000.0;
                        clip.gapBeforeMs = Math.round(num(
                            st.clipGap, "Gap before clip") * 1000);
                        clip.volumePercent = num(st.clipVolume,
                            "Clip sound volume percent");
                        clip.fadeInMs = Math.round(num(
                            st.clipFadeIn, "Clip fade in") * 1000);
                        clip.fadeOutMs = Math.round(num(
                            st.clipFadeOut, "Clip fade out")
                            * 1000);
                        clip.speedPercent = num(st.clipSpeed,
                            "Clip speed percent");
                        if (clip.gapBeforeMs < 0
                                || clip.volumePercent < 0
                                || clip.volumePercent > 200
                                || clip.fadeInMs < 0
                                || clip.fadeOutMs < 0
                                || clip.speedPercent < 50
                                || clip.speedPercent > 200) {
                            throw new IllegalArgumentException(
                                "Check clip settings: gap and "
                                + "fades cannot be negative, "
                                + "volume 0 to 200, speed 50 "
                                + "to 200.");
                        }
                        saveClips(act, st);
                        renderClips(act, st);
                        screen.announce("Clip " + (index + 1)
                            + " updated. " + clipToPart(clip)
                                .words(index, st.clips.size()));
                    } catch (Exception e) {
                        screen.err(e.getMessage());
                    }
                }
            });
        dynButton(act, box,
            "Insert selected part at clip number position",
            new Ui.Action() {
                public void run() {
                    try {
                        double[] sel = videoSelection(st);
                        int at = Math.max(0, Math.min(
                            st.clips.size(),
                            intNum(st.clipNumber, "Clip number")
                                - 1));
                        Clip clip = new Clip();
                        clip.uri = st.uri.toString();
                        clip.name = st.name;
                        clip.start = sel[0];
                        clip.end = sel[1];
                        clip.durationSec = st.durationSec;
                        st.clips.add(at, clip);
                        saveClips(act, st);
                        renderClips(act, st);
                        screen.announce("Selected part inserted "
                            + "at position " + (at + 1)
                            + ". Total clips "
                            + st.clips.size() + ".");
                    } catch (Exception e) {
                        screen.err(e.getMessage());
                    }
                }
            });
        dynButton(act, box,
            "Insert another video at clip number position",
            new Ui.Action() {
                public void run() {
                    final int at = Math.max(0, Math.min(
                        st.clips.size(),
                        intNum(st.clipNumber, "Clip number") - 1));
                    pickJumbo(act, new String[]{"video/*"},
                        new MainActivity.UriCallback() {
                            public void run(Uri uri) {
                                if (uri != null) {
                                    insertClipFileAt(act, st, uri,
                                        at);
                                }
                            }
                        });
                }
            });
        dynButton(act, box, "Copy clip",
            new Ui.Action() {
                public void run() {
                    try {
                        st.clipboardClip = copyClip(
                            st.clips.get(clipIndex(st)));
                        screen.announce("Clip copied. Paste it "
                            + "at any position.");
                    } catch (Exception e) {
                        screen.err(e.getMessage());
                    }
                }
            });
        dynButton(act, box, "Paste copied clip at clip number",
            new Ui.Action() {
                public void run() {
                    try {
                        if (st.clipboardClip == null) {
                            throw new IllegalArgumentException(
                                "Copy a clip first.");
                        }
                        int at = Math.max(0, Math.min(
                            st.clips.size(),
                            intNum(st.clipNumber, "Clip number")
                                - 1));
                        st.clips.add(at,
                            copyClip(st.clipboardClip));
                        saveClips(act, st);
                        renderClips(act, st);
                        screen.announce("Clip pasted at position "
                            + (at + 1) + ". Total clips "
                            + st.clips.size() + ".");
                    } catch (Exception e) {
                        screen.err(e.getMessage());
                    }
                }
            });
        dynButton(act, box, "Duplicate clip",
            new Ui.Action() {
                public void run() {
                    try {
                        int index = clipIndex(st);
                        st.clips.add(index + 1,
                            copyClip(st.clips.get(index)));
                        saveClips(act, st);
                        renderClips(act, st);
                        screen.announce("Clip " + (index + 1)
                            + " duplicated.");
                    } catch (Exception e) {
                        screen.err(e.getMessage());
                    }
                }
            });
        dynButton(act, box,
            "Move clip to destination position",
            new Ui.Action() {
                public void run() {
                    try {
                        int from = clipIndex(st);
                        int destination = intNum(
                            st.clipDestination,
                            "Destination position");
                        List<JumboCore.Part> parts =
                            clipsAsParts(st);
                        if (!JumboCore.movePart(parts, from,
                                destination)) {
                            throw new IllegalArgumentException(
                                "Destination position must be "
                                + "between 1 and "
                                + st.clips.size() + ".");
                        }
                        replaceClips(act, st, parts);
                        st.clipNumber.setText(
                            String.valueOf(destination));
                        screen.announce("Clip moved to position "
                            + destination + ".");
                    } catch (Exception e) {
                        screen.err(e.getMessage());
                    }
                }
            });
        dynButton(act, box, "Split clip at playhead inside it",
            new Ui.Action() {
                public void run() {
                    try {
                        int index = clipIndex(st);
                        Clip clip = st.clips.get(index);
                        long offset = st.markers.playheadMs
                            - Math.round(clip.start * 1000);
                        List<JumboCore.Part> parts =
                            clipsAsParts(st);
                        if (JumboCore.splitPart(parts, index,
                                offset) < 0) {
                            throw new IllegalArgumentException(
                                "Move the playhead inside this "
                                + "clip first, not at its very "
                                + "start or end. Playhead is at "
                                + JumboCore.timeWords(
                                    st.markers.playheadMs) + ".");
                        }
                        replaceClips(act, st, parts);
                        screen.announce("Clip " + (index + 1)
                            + " split at "
                            + JumboCore.timeWords(
                                st.markers.playheadMs)
                            + ". Total clips "
                            + st.clips.size() + ".");
                    } catch (Exception e) {
                        screen.err(e.getMessage());
                    }
                }
            });
        dynButton(act, box, "Merge clip with next clip",
            new Ui.Action() {
                public void run() {
                    try {
                        int index = clipIndex(st);
                        List<JumboCore.Part> parts =
                            clipsAsParts(st);
                        if (!JumboCore.mergeParts(parts, index)) {
                            throw new IllegalArgumentException(
                                "These clips cannot merge into "
                                + "one. Merge needs the same "
                                + "video, the second clip "
                                + "starting where the first "
                                + "ends, and no gap or different "
                                + "volume or speed.");
                        }
                        replaceClips(act, st, parts);
                        screen.announce("Clips merged. Total "
                            + "clips " + st.clips.size() + ".");
                    } catch (Exception e) {
                        screen.err(e.getMessage());
                    }
                }
            });
        dynButton(act, box,
            "Delete selected part and join the rest, export",
            new Ui.Action() {
                public void run() {
                    exportVideoDeleteSelected(act, st);
                }
            });
        dynButton(act, box, "Hear timeline length and clips",
            new Ui.Action() {
                public void run() {
                    screen.announce("Timeline has "
                        + st.clips.size() + " clips, total "
                        + "length " + JumboCore.timeWords(
                            JumboCore.timelineLengthMs(
                                clipsAsParts(st))) + ".");
                }
            });
    }

    private static void insertClipFileAt(final MainActivity act,
            final VideoState st, final Uri uri, final int at) {
        st.screen.info("Checking that video, please wait");
        new Thread(new Runnable() {
            public void run() {
                final Probe probe = probeFile(act, uri);
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (act.isFinishing()) return;
                        if (!probe.hasVideo) {
                            st.screen.err("No video was found "
                                + "in " + probe.name + ".");
                            return;
                        }
                        Clip clip = new Clip();
                        clip.uri = uri.toString();
                        clip.name = probe.name;
                        clip.durationSec = probe.durationSec;
                        int pos = Math.max(0, Math.min(
                            st.clips.size(), at));
                        st.clips.add(pos, clip);
                        saveClips(act, st);
                        renderClips(act, st);
                        st.screen.ok("Video inserted at position "
                            + (pos + 1) + ": " + probe.name
                            + ". Total clips "
                            + st.clips.size() + ".");
                    }
                });
            }
        }, "bcw-clip-insert").start();
    }

    private static Transport videoTransport(
            final MainActivity act, final VideoState st) {
        return new Transport() {
            public long durationMs() {
                return Math.round(st.durationSec * 1000);
            }
            public long positionMs() {
                if (st.prepared) {
                    try {
                        return Math.max(0,
                            st.videoView.getCurrentPosition());
                    } catch (Exception ignored) {}
                }
                return st.markers.playheadMs;
            }
            public boolean playing() {
                try {
                    return st.prepared
                        && st.videoView.isPlaying();
                } catch (Exception e) {
                    return false;
                }
            }
            public void playRange(long startMs, long endMs,
                    boolean loop) {
                st.loopSelection = loop;
                st.silencePreviewRanges = null;
                if (!st.prepared) {
                    st.pendingPlay = true;
                    st.pendingStart = startMs / 1000.0;
                    st.pendingEnd = endMs / 1000.0;
                    st.screen.info(
                        "Preparing playback, please wait");
                    return;
                }
                beginVideoSegment(st, startMs / 1000.0,
                    endMs / 1000.0);
            }
            public void pause() {
                pauseVideo(st);
            }
            public void resume() {
                if (st.paused && st.prepared) {
                    st.paused = false;
                    st.playingSelection = true;
                    st.videoView.start();
                    startVideoCheck(st);
                    st.screen.announce("Resumed at "
                        + JumboCore.timeWords(positionMs())
                        + ".");
                } else {
                    playRange(st.markers.playheadMs,
                        st.markers.endMs, false);
                }
            }
            public void stop() {
                long at = positionMs();
                st.markers.setPlayhead(at);
                stopVideoCheck(st);
                st.playingSelection = false;
                st.paused = false;
                st.loopSelection = false;
                st.silencePreviewRanges = null;
                try {
                    if (st.prepared) st.videoView.pause();
                } catch (Exception ignored) {}
                st.screen.announce("Stopped. Playhead stays at "
                    + JumboCore.timeWords(at) + ".");
                if (st.markerControls != null) {
                    st.markerControls.refresh();
                }
            }
            public void seek(long ms) {
                long target = JumboCore.clampMs(ms,
                    durationMs());
                st.markers.setPlayhead(target);
                if (st.prepared) {
                    try {
                        st.videoView.seekTo((int) target);
                    } catch (Exception ignored) {}
                }
                if (st.markerControls != null) {
                    st.markerControls.refresh();
                }
            }
            public void selectionChanged(long startMs,
                    long endMs) {
                st.startField.setText(String.format(
                    Locale.ENGLISH, "%.3f", startMs / 1000.0));
                st.endField.setText(String.format(
                    Locale.ENGLISH, "%.3f", endMs / 1000.0));
            }
        };
    }

    private static SoundHost videoSoundHost(
            final MainActivity act, final VideoState st) {
        return new SoundHost() {
            public long durationMs() {
                return Math.round(st.durationSec * 1000);
            }
            public long selectionStartMs() {
                return st.markers.startMs;
            }
            public long selectionEndMs() {
                return st.markers.endMs;
            }
            public void previewDraft(
                    JumboCore.MusicTrack draftTrack,
                    JumboCore.EffectRegion draftEffect,
                    boolean silence, long fromMs, long toMs) {
                if (silence) {
                    previewVideoSilence(act, st, fromMs, toMs);
                } else {
                    previewVideoDraft(act, st, draftTrack,
                        draftEffect, fromMs, toMs);
                }
            }
            public void previewRegion(long fromMs, long toMs) {
                videoTransport(act, st).playRange(fromMs, toMs,
                    false);
            }
            public void announce(String message) {
                st.screen.announce(message);
            }
            public void error(String message) {
                st.screen.err(message);
            }
        };
    }

    /** Processed-sound preview for video (sound only). */
    private static void previewVideoDraft(
            final MainActivity act, final VideoState st,
            final JumboCore.MusicTrack draftTrack,
            final JumboCore.EffectRegion draftEffect,
            long fromMs, long toMs) {
        if (st.uri == null) {
            st.screen.err("Pick a video file first.");
            return;
        }
        if (!st.hasAudio && draftTrack == null) {
            st.screen.err("This video has no sound track. "
                + "Add a music track to preview music over it.");
            return;
        }
        if (st.exporting) {
            st.screen.err("Processing is already running.");
            return;
        }
        final long from = Math.max(0, fromMs);
        long to = toMs > from ? toMs
            : Math.round(st.durationSec * 1000);
        boolean capped = false;
        if (to - from > 90000) {
            to = from + 90000;
            capped = true;
        }
        final long toFinal = to;
        final boolean cappedFinal = capped;
        stopVideo(st, false);
        stopPreviewPlayer(st.previewPlayer);
        st.previewPlayer = null;
        st.exporting = true;
        st.cancelled = false;
        st.screen.info("Preparing sound preview, please wait");
        final Uri uri = st.uri;
        final boolean hasAudio = st.hasAudio;
        final List<JumboCore.MusicTrack> tracks =
            new ArrayList<JumboCore.MusicTrack>(st.musicTracks);
        if (draftTrack != null && !tracks.contains(draftTrack)) {
            tracks.add(draftTrack);
        }
        final List<JumboCore.EffectRegion> effects =
            new ArrayList<JumboCore.EffectRegion>(
                st.effectRegions);
        if (draftEffect != null
                && !effects.contains(draftEffect)) {
            effects.add(draftEffect);
        }
        new Thread(new Runnable() {
            public void run() {
                File wav = null;
                String error = null;
                PcmInfo pcm = null;
                try {
                    if (hasAudio) {
                        pcm = decodeToPcm(act, st, uri,
                            from * 1000, toFinal * 1000, null);
                    } else {
                        pcm = silentPcm(act, toFinal - from,
                            48000, 2);
                    }
                    PcmInfo designed = applySoundDesign(act, st,
                        pcm, tracks, effects, from, null);
                    if (designed != pcm) pcm.delete();
                    pcm = designed;
                    wav = writeWavFile(act, st, pcm, "", "", "",
                        null);
                    pcm = null;
                } catch (ExportException e) {
                    error = e.getMessage();
                } catch (Exception e) {
                    error = "Sound preview could not be prepared.";
                } finally {
                    if (pcm != null) pcm.delete();
                    st.exporting = false;
                }
                final File wavFinal = wav;
                final String err = error;
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (act.isFinishing()) {
                            if (wavFinal != null) wavFinal.delete();
                            return;
                        }
                        if (err != null) {
                            st.screen.err(err);
                            return;
                        }
                        try {
                            st.previewPlayer = playPreviewFile(
                                act, wavFinal,
                                "Playing processed sound preview "
                                + "from "
                                + JumboCore.timeWords(from)
                                + " to "
                                + JumboCore.timeWords(toFinal)
                                + ". Picture is not shown in "
                                + "this sound preview."
                                + (cappedFinal
                                    ? " Preview is capped at "
                                        + "90 seconds."
                                    : ""),
                                new Runnable() {
                                    public void run() {
                                        wavFinal.delete();
                                    }
                                });
                        } catch (Exception e) {
                            wavFinal.delete();
                            st.screen.err("Preview could not "
                                + "be played.");
                        }
                    }
                });
            }
        }, "bcw-video-preview").start();
    }

    private static PcmInfo silentPcm(MainActivity act,
            long durationMs, int rate, int channels)
            throws Exception {
        File file = tempFile(act, ".pcm");
        long frames = durationMs * rate / 1000;
        RandomAccessFile raf =
            new RandomAccessFile(file, "rw");
        try {
            raf.setLength(frames * channels * 2);
        } finally {
            raf.close();
        }
        PcmInfo info = new PcmInfo();
        info.file = file;
        info.rate = rate;
        info.channels = channels;
        info.frames = frames;
        return info;
    }

    /** Silence preview: VideoView jumps through keep ranges. */
    private static void previewVideoSilence(
            final MainActivity act, final VideoState st,
            final long fromMs, final long toMs) {
        if (st.uri == null || !st.hasAudio) {
            st.screen.err("This video has no sound track, so "
                + "silence cannot be analyzed.");
            return;
        }
        if (st.exporting) {
            st.screen.err("Processing is already running.");
            return;
        }
        st.exporting = true;
        st.cancelled = false;
        st.screen.info("Analyzing silence, please wait");
        final Uri uri = st.uri;
        final double threshold =
            st.soundControls.silenceThresholdDb();
        final long gapMs = st.soundControls.silenceGapMs();
        final long padMs = st.soundControls.silencePadMs();
        final boolean edgesOnly =
            st.soundControls.silenceEdgesOnly();
        new Thread(new Runnable() {
            public void run() {
                List<long[]> ranges = null;
                String error = null;
                PcmInfo pcm = null;
                try {
                    pcm = decodeToPcm(act, st, uri,
                        fromMs * 1000, toMs * 1000, null);
                    List<long[]> local = silenceKeepRanges(st,
                        pcm, threshold, gapMs, padMs, edgesOnly);
                    ranges = new ArrayList<long[]>();
                    for (long[] range : local) {
                        ranges.add(new long[]{
                            range[0] + fromMs,
                            range[1] + fromMs});
                    }
                } catch (Exception e) {
                    error = e.getMessage();
                } finally {
                    if (pcm != null) pcm.delete();
                    st.exporting = false;
                }
                final List<long[]> result = ranges;
                final String err = error;
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (act.isFinishing()) return;
                        if (err != null || result == null
                                || result.isEmpty()) {
                            st.screen.err(err == null
                                ? "Only silence was found there."
                                : err);
                            return;
                        }
                        st.soundControls.silenceInfo.setText(
                            silenceWords(result, toMs - fromMs));
                        st.silencePreviewRanges = result;
                        st.silencePreviewIndex = 0;
                        st.loopSelection = false;
                        beginVideoSegment(st,
                            result.get(0)[0] / 1000.0,
                            result.get(0)[1] / 1000.0);
                        st.screen.announce("Playing with silence "
                            + "skipped. Total " + result.size()
                            + " kept parts.");
                    }
                });
            }
        }, "bcw-video-silence-preview").start();
    }

    private static String videoConversionWords(VideoState st) {
        if (st.uri == null) {
            throw new IllegalArgumentException(
                "Pick a video file first.");
        }
        VideoSettings s = parseVideoSettings(st);
        StringBuilder words = new StringBuilder();
        words.append("Input: ").append(st.name).append(", ")
            .append(codecWords(st.inputCodec));
        if (st.width > 0 && st.height > 0) {
            words.append(", size ").append(st.width)
                .append(" by ").append(st.height);
        }
        if (st.inputFps > 0) {
            words.append(", ").append(st.inputFps)
                .append(" frames per second");
        }
        if (st.inputBitrateKbps > 0) {
            words.append(", video about ")
                .append(st.inputBitrateKbps).append(" kbps");
        }
        if (st.inputAudioBitrateKbps > 0) {
            words.append(", sound about ")
                .append(st.inputAudioBitrateKbps).append(" kbps");
        }
        words.append(". Output with settings: MP4 H.264 video "
            + "with AAC sound");
        int outW = s.outWidth > 0 ? s.outWidth : st.width;
        int outH = s.outHeight > 0 ? s.outHeight : st.height;
        if (outW > 0 && outH > 0) {
            words.append(", size ").append(outW)
                .append(" by ").append(outH);
        }
        if (s.fps > 0) {
            words.append(", ").append(s.fps)
                .append(" frames per second");
        }
        if (s.videoBitrateKbps > 0) {
            words.append(", video ").append(s.videoBitrateKbps)
                .append(" kbps");
        } else {
            words.append(", automatic video bitrate");
        }
        words.append(", sound ").append(s.audioBitrateKbps)
            .append(" kbps. ");
        words.append(JumboCore.VIDEO_OUTPUT_WORDS).append(' ');
        String warning = JumboCore.qualityWarning(st.width,
            st.height, outW, outH, st.inputBitrateKbps,
            s.videoBitrateKbps, st.inputAudioBitrateKbps,
            s.audioBitrateKbps, true);
        words.append(warning);
        return words.toString();
    }

    private static boolean confirmVideoQuality(VideoState st,
            VideoSettings s) {
        int outW = s.outWidth > 0 ? s.outWidth : st.width;
        int outH = s.outHeight > 0 ? s.outHeight : st.height;
        String warning = JumboCore.qualityWarning(st.width,
            st.height, outW, outH, st.inputBitrateKbps,
            s.videoBitrateKbps, st.inputAudioBitrateKbps,
            s.audioBitrateKbps, false);
        if (warning.isEmpty()) {
            st.qualityConfirmPending = false;
            return true;
        }
        if (!st.qualityConfirmPending) {
            st.qualityConfirmPending = true;
            st.screen.err(warning + " Tap the same export "
                + "button again to continue, or raise quality. "
                + "Fast copy keeps original quality.");
            return false;
        }
        st.qualityConfirmPending = false;
        return true;
    }

    /**
     * Render the Jumbo soundtrack: clip timeline or selected
     * part, per-clip speed/volume/fades, effects, music with
     * ducking/automation, optional silence removal.
     * Returns AAC file; totalSecOut[0] gets its length.
     */
    private static File renderVideoSoundtrack(
            MainActivity act, VideoState st, double[] sel,
            List<Clip> clips, boolean removeSilence,
            double threshold, long gapMs, long padMs,
            boolean edgesOnly, int audioKbps,
            double[] totalSecOut, List<long[]> rangesOut,
            Progress progress)
            throws Exception {
        PcmInfo main;
        long offsetMs;
        if (!clips.isEmpty()) {
            List<JoinItem> items = new ArrayList<JoinItem>();
            for (Clip clip : clips) {
                JoinItem item = new JoinItem();
                item.uri = Uri.parse(clip.uri);
                item.name = clip.name;
                item.start = clip.start;
                item.end = clip.end;
                item.durationSec = clip.durationSec;
                item.gapBeforeMs = clip.gapBeforeMs;
                item.volumePercent = clip.volumePercent;
                item.fadeInMs = clip.fadeInMs;
                item.fadeOutMs = clip.fadeOutMs;
                item.speedPercent = clip.speedPercent;
                items.add(item);
            }
            main = assembleJoinItems(act, st, items,
                subProgress(progress, 0, 35));
            offsetMs = 0;
        } else if (st.hasAudio) {
            main = decodeToPcm(act, st, st.uri,
                Math.round(sel[0] * 1000000),
                Math.round(sel[1] * 1000000),
                subProgress(progress, 0, 35));
            offsetMs = Math.round(sel[0] * 1000);
        } else {
            main = silentPcm(act,
                Math.round((sel[1] - sel[0]) * 1000), 48000, 2);
            offsetMs = Math.round(sel[0] * 1000);
        }
        PcmInfo designed = applySoundDesign(act, st, main,
            new ArrayList<JumboCore.MusicTrack>(st.musicTracks),
            new ArrayList<JumboCore.EffectRegion>(
                st.effectRegions),
            offsetMs, subProgress(progress, 35, 70));
        if (designed != main) main.delete();
        main = designed;
        if (removeSilence) {
            List<long[]> ranges = silenceKeepRanges(st, main,
                threshold, gapMs, padMs, edgesOnly);
            if (ranges.isEmpty()) {
                main.delete();
                throw new ExportException(
                    "Only silence was found there. Lower the "
                    + "silence threshold number, for example "
                    + "minus 55.");
            }
            if (rangesOut != null) rangesOut.addAll(ranges);
            PcmInfo cut = applySilenceRanges(act, st, main,
                ranges, subProgress(progress, 70, 80));
            main.delete();
            main = cut;
            st.exportNote = silenceWords(ranges,
                Math.round(main.frames * 1000.0 / main.rate));
        }
        totalSecOut[0] = main.frames / (double) main.rate;
        AudioSettings audio = new AudioSettings();
        audio.format = 0;
        audio.bitrateKbps = audioKbps;
        return encodeAudioSettings(act, st, main, audio,
            subProgress(progress, 80, 100));
    }

    private static boolean visualSettingsChanged(
            VideoSettings s, VideoState st) {
        return s.outWidth > 0 || s.background != 0
            || s.cropLeft > 0 || s.cropRight > 0
            || s.cropTop > 0 || s.cropBottom > 0
            || s.rotation != 0 || s.flipH || s.flipV
            || !s.title.isEmpty() || s.subtitleBurn
            || st.overlayUri != null || s.filter != 0
            || Math.abs(s.brightness) > 0.01
            || Math.abs(s.contrast - 100) > 0.01
            || Math.abs(s.saturation - 100) > 0.01
            || Math.abs(s.hue) > 0.01 || s.blur || s.fps > 0
            || Math.abs(s.speed - 100) > 0.01;
    }

    private static void exportVideoJumbo(
            final MainActivity act, final VideoState st,
            final boolean removeSilence) {
        final double[] sel;
        final VideoSettings settings;
        try {
            sel = videoSelection(st);
            settings = parseVideoSettings(st);
        } catch (IllegalArgumentException e) {
            st.screen.err(e.getMessage());
            return;
        }
        boolean useClips = !removeSilence
            && !st.clips.isEmpty();
        boolean sameSource = true;
        if (useClips) {
            for (Clip clip : st.clips) {
                if (!clip.uri.equals(st.uri.toString())
                        || clipNeedsSettings(clip)) {
                    sameSource = false;
                }
            }
        }
        boolean fastPicture = sameSource
            && !visualSettingsChanged(settings, st)
            && !removeSilence;
        if (!fastPicture && ApiClient.isAdmin()) {
            st.screen.err("This Jumbo video export needs "
                + "re-encoding, which is in BCW Tools Pro. "
                + "Fast copy picture with new sound works in "
                + "Admin when no visual setting is changed.");
            return;
        }
        if (!fastPicture
                && !confirmVideoQuality(st, settings)) {
            return;
        }
        snapshotSettings(st);
        final List<Clip> clips = useClips
            ? new ArrayList<Clip>(st.clips)
            : new ArrayList<Clip>();
        final double threshold =
            st.soundControls.silenceThresholdDb();
        final long gapMs = st.soundControls.silenceGapMs();
        final long padMs = st.soundControls.silencePadMs();
        final boolean edgesOnly =
            st.soundControls.silenceEdgesOnly();
        final boolean fastFinal = fastPicture;
        String outName = sanitizeBase(st.name, "video")
            + (removeSilence ? "-silence-removed.mp4"
                : "-jumbo.mp4");
        startExport(act, st,
            removeSilence
                ? "Exporting video with silence removed as MP4"
                : "Exporting Jumbo video with music and "
                    + "effects as MP4",
            outName, "video/mp4", new ExportWork() {
                public File run(Progress progress)
                        throws Exception {
                    double[] totalSec = new double[1];
                    List<long[]> keepRanges =
                        new ArrayList<long[]>();
                    File soundtrack = renderVideoSoundtrack(
                        act, st, sel, clips, removeSilence,
                        threshold, gapMs, padMs, edgesOnly,
                        settings.audioBitrateKbps, totalSec,
                        keepRanges,
                        subProgress(progress, 0, 45));
                    try {
                        if (fastFinal) {
                            List<Clip> pictureClips = clips;
                            if (pictureClips.isEmpty()) {
                                Clip one = new Clip();
                                one.uri = st.uri.toString();
                                one.name = st.name;
                                one.start = sel[0];
                                one.end = sel[1];
                                pictureClips =
                                    new ArrayList<Clip>();
                                pictureClips.add(one);
                            }
                            st.exportNote = "Picture was fast "
                                + "copied without re-encoding, "
                                + "so picture quality is "
                                + "original. It may start at "
                                + "the nearest keyframe before "
                                + "your exact start.";
                            return remuxPictureWithSoundtrack(
                                act, st, pictureClips,
                                soundtrack, st.rotation,
                                subProgress(progress, 45, 100));
                        }
                        List<TransformItem> items =
                            new ArrayList<TransformItem>();
                        if (removeSilence
                                && !keepRanges.isEmpty()) {
                            // Picture follows the same keep
                            // ranges as the soundtrack, so
                            // sound and picture stay together.
                            for (long[] range : keepRanges) {
                                TransformItem item =
                                    new TransformItem();
                                item.uri = st.uri;
                                item.startMs = Math.round(
                                    sel[0] * 1000) + range[0];
                                item.endMs = Math.round(
                                    sel[0] * 1000) + range[1];
                                item.removeAudio = true;
                                items.add(item);
                            }
                        } else if (!clips.isEmpty()) {
                            for (Clip clip : clips) {
                                if (clip.gapBeforeMs > 0) {
                                    TransformItem gap =
                                        new TransformItem();
                                    gap.gapUs =
                                        clip.gapBeforeMs * 1000;
                                    items.add(gap);
                                }
                                TransformItem item =
                                    new TransformItem();
                                item.uri = Uri.parse(clip.uri);
                                item.startMs = Math.round(
                                    clip.start * 1000);
                                item.endMs = clip.end
                                        > clip.start
                                    ? Math.round(clip.end * 1000)
                                    : 0;
                                item.removeAudio = true;
                                item.speedPercent =
                                    clip.speedPercent;
                                items.add(item);
                            }
                        } else {
                            TransformItem item =
                                new TransformItem();
                            item.uri = st.uri;
                            item.startMs =
                                Math.round(sel[0] * 1000);
                            item.endMs =
                                Math.round(sel[1] * 1000);
                            item.removeAudio = true;
                            items.add(item);
                        }
                        VideoSettings use = settings;
                        use.mute = true;
                        use.soundMode = 0;
                        use.volume = 100;
                        use.fadeIn = 0;
                        use.fadeOut = 0;
                        TransformSound sound =
                            new TransformSound();
                        sound.uri = Uri.fromFile(soundtrack);
                        sound.volume = 100;
                        sound.repeat = false;
                        sound.durationSec = totalSec[0];
                        sound.totalSec = totalSec[0];
                        List<Cue> cues = null;
                        if (use.subtitleBurn
                                && st.subtitleUri != null) {
                            cues = parseSubtitles(readTextFile(
                                act, st.subtitleUri));
                        }
                        return TransformEngine.run(act, st, use,
                            items, sound, cues, st.overlayUri,
                            totalSec[0],
                            subProgress(progress, 45, 100));
                    } finally {
                        soundtrack.delete();
                    }
                }
            });
    }

    /**
     * Fast-copy picture segments and interleave a new AAC
     * soundtrack by presentation time. Picture quality is
     * untouched; segment starts may sit on a keyframe.
     */
    private static File remuxPictureWithSoundtrack(
            MainActivity act, VideoState st, List<Clip> clips,
            File soundtrack, int rotation, Progress progress)
            throws Exception {
        Uri uri = Uri.parse(clips.get(0).uri);
        ExtractorHandle videoHandle = openExtractor(act, uri);
        ExtractorHandle audioHandle = null;
        File temp = null;
        MediaMuxer muxer = null;
        boolean muxerStarted = false;
        try {
            MediaExtractor videoEx = videoHandle.extractor;
            int videoTrack = findTrack(videoEx, "video/");
            if (videoTrack < 0) {
                throw new ExportException(
                    "No video was found in that file.");
            }
            MediaFormat videoFormat =
                videoEx.getTrackFormat(videoTrack);
            String videoMime =
                videoFormat.getString(MediaFormat.KEY_MIME);
            if (!muxableInMp4(videoMime)) {
                throw new ExportException("This video uses "
                    + codecWords(videoMime) + ", which cannot "
                    + "be fast copied into MP4. Change a visual "
                    + "setting to force re-encoding in BCW "
                    + "Tools Pro, or use another video.");
            }
            audioHandle = openExtractor(act,
                Uri.fromFile(soundtrack));
            MediaExtractor audioEx = audioHandle.extractor;
            int audioTrack = findTrack(audioEx, "audio/");
            if (audioTrack < 0) {
                throw new ExportException(
                    "The new soundtrack could not be read.");
            }
            MediaFormat audioFormat =
                audioEx.getTrackFormat(audioTrack);
            videoEx.selectTrack(videoTrack);
            audioEx.selectTrack(audioTrack);
            temp = tempFile(act, ".mp4");
            muxer = new MediaMuxer(temp.getAbsolutePath(),
                MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int outVideo = muxer.addTrack(videoFormat);
            int outAudio = muxer.addTrack(audioFormat);
            if (rotation == 90 || rotation == 180
                    || rotation == 270) {
                try { muxer.setOrientationHint(rotation); }
                catch (Exception ignored) {}
            }
            muxer.start();
            muxerStarted = true;
            ByteBuffer buffer = ByteBuffer.allocateDirect(
                1024 * 1024);
            MediaCodec.BufferInfo info =
                new MediaCodec.BufferInfo();
            // Audio samples in order, written as their time
            // comes due against the picture timeline.
            long audioBaseUs = 0;
            boolean audioDone = false;
            long nextAudioUs = -1;
            long pictureBaseUs = 0;
            double totalSec = 0;
            for (Clip clip : clips) {
                totalSec += Math.max(0, clip.end - clip.start);
            }
            double doneSec = 0;
            for (Clip clip : clips) {
                long startUs = Math.round(clip.start * 1000000);
                long endUs = Math.round(clip.end * 1000000);
                videoEx.seekTo(startUs,
                    MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                long actualStartUs = -1;
                while (true) {
                    if (st.cancelled) {
                        throw new ExportException(
                            "Export cancelled.");
                    }
                    long sampleUs = videoEx.getSampleTime();
                    if (sampleUs < 0 || sampleUs >= endUs) break;
                    if (videoEx.getSampleTrackIndex()
                            != videoTrack) {
                        videoEx.advance();
                        continue;
                    }
                    if (actualStartUs < 0) {
                        actualStartUs = sampleUs;
                    }
                    long outUs = pictureBaseUs
                        + (sampleUs - actualStartUs);
                    // Write audio due before this picture frame.
                    while (!audioDone) {
                        if (nextAudioUs < 0) {
                            nextAudioUs = audioEx.getSampleTime();
                            if (nextAudioUs < 0) {
                                audioDone = true;
                                break;
                            }
                        }
                        long audioOutUs = audioBaseUs
                            + nextAudioUs;
                        if (audioOutUs > outUs) break;
                        buffer.clear();
                        int size = readSample(audioEx, buffer);
                        if (size < 0) {
                            audioDone = true;
                            break;
                        }
                        info.set(0, size, audioOutUs,
                            audioEx.getSampleFlags());
                        muxer.writeSampleData(outAudio, buffer,
                            info);
                        audioEx.advance();
                        nextAudioUs = -1;
                    }
                    buffer.clear();
                    int size = readSample(videoEx, buffer);
                    if (size < 0) break;
                    info.set(0, size, outUs,
                        videoEx.getSampleFlags());
                    muxer.writeSampleData(outVideo, buffer, info);
                    videoEx.advance();
                    if (progress != null && totalSec > 0) {
                        double at = doneSec
                            + (sampleUs - startUs) / 1000000.0;
                        progress.onProgress((int) Math.max(0,
                            Math.min(100, at * 100 / totalSec)));
                    }
                }
                long segmentUs = Math.max(0, endUs
                    - (actualStartUs >= 0
                        ? actualStartUs : startUs));
                pictureBaseUs += segmentUs;
                doneSec += Math.max(0, clip.end - clip.start);
            }
            // Remaining soundtrack.
            while (!audioDone) {
                long sampleUs = audioEx.getSampleTime();
                if (sampleUs < 0) break;
                buffer.clear();
                int size = readSample(audioEx, buffer);
                if (size < 0) break;
                info.set(0, size, audioBaseUs + sampleUs,
                    audioEx.getSampleFlags());
                muxer.writeSampleData(outAudio, buffer, info);
                audioEx.advance();
            }
            muxer.stop();
            muxerStarted = false;
            File done = temp;
            temp = null;
            return done;
        } finally {
            if (muxer != null) {
                if (muxerStarted) {
                    try { muxer.stop(); } catch (Exception ignored) {}
                }
                try { muxer.release(); } catch (Exception ignored) {}
            }
            if (temp != null) temp.delete();
            videoHandle.close();
            if (audioHandle != null) audioHandle.close();
        }
    }

    private static int readSample(MediaExtractor extractor,
            ByteBuffer buffer) {
        while (true) {
            try {
                buffer.clear();
                return extractor.readSampleData(buffer, 0);
            } catch (RuntimeException e) {
                throw e;
            }
        }
    }

    private static void exportVideoDeleteSelected(
            final MainActivity act, final VideoState st) {
        final double[] sel;
        final VideoSettings settings;
        try {
            sel = videoSelection(st);
            settings = parseVideoSettings(st);
        } catch (IllegalArgumentException e) {
            st.screen.err(e.getMessage());
            return;
        }
        if (st.durationSec <= 0) {
            st.screen.err("The video length is not known yet.");
            return;
        }
        if (sel[0] <= 0 && sel[1] >= st.durationSec - 0.05) {
            st.screen.err("The selected part is the whole "
                + "video, so nothing would be left.");
            return;
        }
        List<Clip> rest = new ArrayList<Clip>();
        if (sel[0] > 0.001) {
            Clip before = new Clip();
            before.uri = st.uri.toString();
            before.name = st.name;
            before.start = 0;
            before.end = sel[0];
            before.durationSec = st.durationSec;
            rest.add(before);
        }
        if (sel[1] < st.durationSec - 0.001) {
            Clip after = new Clip();
            after.uri = st.uri.toString();
            after.name = st.name;
            after.start = sel[1];
            after.end = st.durationSec;
            after.durationSec = st.durationSec;
            rest.add(after);
        }
        snapshotSettings(st);
        final List<Clip> restFinal = rest;
        String outName = sanitizeBase(st.name, "video")
            + "-cut.mp4";
        if (!settings.anyChange()
                && !ApiClient.isAdmin()) {
            // Re-encode path also works; fast copy below is
            // tried first through copyClipsToMp4.
        }
        startExport(act, st,
            "Deleting selected part and joining the rest as MP4",
            outName, "video/mp4", new ExportWork() {
                public File run(Progress progress)
                        throws Exception {
                    if (!settings.anyChange()) {
                        return copyClipsToMp4(act, st, restFinal,
                            st.rotation, progress);
                    }
                    if (ApiClient.isAdmin()) {
                        throw new ExportException(
                            "Video export with settings is in "
                            + "BCW Tools Pro, not BCW Admin.");
                    }
                    List<TransformItem> items =
                        new ArrayList<TransformItem>();
                    double total = 0;
                    for (Clip clip : restFinal) {
                        TransformItem item = new TransformItem();
                        item.uri = Uri.parse(clip.uri);
                        item.startMs =
                            Math.round(clip.start * 1000);
                        item.endMs =
                            Math.round(clip.end * 1000);
                        items.add(item);
                        total += clip.end - clip.start;
                    }
                    return runTransform(act, st, settings, items,
                        total * 100.0 / settings.speed,
                        progress);
                }
            });
    }

    private static void analyzeSilenceVideo(
            final MainActivity act, final VideoState st) {
        final double[] sel;
        try {
            sel = videoSelection(st);
        } catch (IllegalArgumentException e) {
            st.screen.err(e.getMessage());
            return;
        }
        if (!st.hasAudio) {
            st.screen.err("This video has no sound track.");
            return;
        }
        if (st.exporting) {
            st.screen.err("Processing is already running.");
            return;
        }
        st.exporting = true;
        st.cancelled = false;
        st.screen.info("Analyzing silence, please wait");
        final Uri uri = st.uri;
        final double threshold =
            st.soundControls.silenceThresholdDb();
        final long gapMs = st.soundControls.silenceGapMs();
        final long padMs = st.soundControls.silencePadMs();
        final boolean edgesOnly =
            st.soundControls.silenceEdgesOnly();
        new Thread(new Runnable() {
            public void run() {
                String words = null;
                String error = null;
                PcmInfo pcm = null;
                try {
                    pcm = decodeToPcm(act, st, uri,
                        Math.round(sel[0] * 1000000),
                        Math.round(sel[1] * 1000000), null);
                    List<long[]> ranges = silenceKeepRanges(st,
                        pcm, threshold, gapMs, padMs, edgesOnly);
                    words = silenceWords(ranges,
                        Math.round((sel[1] - sel[0]) * 1000));
                } catch (Exception e) {
                    error = e.getMessage();
                } finally {
                    if (pcm != null) pcm.delete();
                    st.exporting = false;
                }
                final String result = words;
                final String err = error;
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (act.isFinishing()) return;
                        if (result != null) {
                            st.soundControls.silenceInfo
                                .setText(result);
                            st.screen.ok(result);
                        } else {
                            st.screen.err(err == null
                                ? "Silence could not be analyzed."
                                : err);
                        }
                    }
                });
            }
        }, "bcw-video-silence-analyze").start();
    }

    // ---------- frame capture ----------

    private static void captureFrame(final MainActivity act,
            final VideoState st) {
        long positionMs = st.prepared
            ? Math.max(0, st.videoView.getCurrentPosition()) : 0;
        captureFrameAt(act, st, positionMs);
    }

    private static void captureFrameAt(final MainActivity act,
            final VideoState st, final long positionMs) {
        if (st.uri == null) {
            st.screen.err("Pick a video file first.");
            return;
        }
        final Uri uri = st.uri;
        String outName = sanitizeBase(st.name, "video") + "-frame.jpg";
        startExport(act, st,
            "Capturing frame at " + fmtSec(positionMs / 1000.0)
                + " seconds",
            outName, "image/jpeg", new ExportWork() {
                public File run(Progress progress) throws Exception {
                    MediaMetadataRetriever retriever =
                        new MediaMetadataRetriever();
                    try {
                        retriever.setDataSource(act, uri);
                        // OPTION_CLOSEST (exact frame) is Android 8+;
                        // older Android gets the nearest keyframe.
                        int option = Build.VERSION.SDK_INT >= 27
                            ? MediaMetadataRetriever.OPTION_CLOSEST
                            : MediaMetadataRetriever.OPTION_CLOSEST_SYNC;
                        Bitmap frame = retriever.getFrameAtTime(
                            positionMs * 1000, option);
                        if (frame == null) {
                            throw new ExportException(
                                "No picture could be taken from "
                                + "that part of the video. Play to "
                                + "another place and try again.");
                        }
                        File temp = tempFile(act, ".jpg");
                        OutputStream out = new FileOutputStream(temp);
                        boolean ok = frame.compress(
                            Bitmap.CompressFormat.JPEG, 92, out);
                        out.close();
                        frame.recycle();
                        if (!ok) {
                            temp.delete();
                            throw new ExportException(
                                "The frame picture could not "
                                + "be saved. Please try again.");
                        }
                        return temp;
                    } finally {
                        try { retriever.release(); }
                        catch (Exception ignored) {}
                    }
                }
            });
    }

    // ---------- MP4 export: trim and join ----------

    private static void exportVideoTrim(final MainActivity act,
            final VideoState st) {
        final double[] sel;
        try {
            sel = videoSelection(st);
        } catch (IllegalArgumentException e) {
            st.screen.err(e.getMessage());
            return;
        }
        final List<Clip> one = new ArrayList<Clip>();
        Clip clip = new Clip();
        clip.uri = st.uri.toString();
        clip.name = st.name;
        clip.start = sel[0];
        clip.end = sel[1];
        one.add(clip);
        final int rotation = st.rotation;
        String outName = sanitizeBase(st.name, "video") + "-trimmed.mp4";
        startExport(act, st, "Exporting trimmed video as MP4",
            outName, "video/mp4", new ExportWork() {
                public File run(Progress progress) throws Exception {
                    return copyClipsToMp4(act, st, one, rotation,
                        progress);
                }
            });
    }

    private static void exportJoinedClips(final MainActivity act,
            final VideoState st) {
        if (st.clips.size() < 2) {
            st.screen.err("Add at least 2 clips first, then export "
                + "them joined. Total " + st.clips.size()
                + (st.clips.size() == 1 ? " clip now." : " clips now."));
            return;
        }
        String firstUri = st.clips.get(0).uri;
        boolean sameVideo = true;
        boolean wholeClip = false;
        for (Clip clip : st.clips) {
            if (!firstUri.equals(clip.uri)) sameVideo = false;
            if (clip.end <= clip.start) wholeClip = true;
            if (clipNeedsSettings(clip)) wholeClip = true;
        }
        final VideoSettings settings;
        try {
            settings = parseVideoSettings(st);
        } catch (IllegalArgumentException e) {
            st.screen.err(e.getMessage());
            return;
        }
        // Fast copy only when it is truly the old path: one
        // source video, real clip ends, no setting changed.
        // Anything else re-encodes with the settings, which
        // also joins clips from different videos.
        if (!sameVideo || wholeClip || settings.anyChange()) {
            exportClipsWithSettings(act, st, settings);
            return;
        }
        snapshotSettings(st);
        final List<Clip> clips = new ArrayList<Clip>(st.clips);
        final int rotation = st.uri != null
            && firstUri.equals(st.uri.toString()) ? st.rotation : 0;
        String outName = sanitizeBase(clips.get(0).name, "video")
            + "-joined.mp4";
        startExport(act, st,
            "Exporting joined clips as MP4, total " + clips.size()
                + " clips",
            outName, "video/mp4", new ExportWork() {
                public File run(Progress progress) throws Exception {
                    return copyClipsToMp4(act, st, clips, rotation,
                        progress);
                }
            });
    }

    /**
     * Fast-copy one or more segments of the SAME source video into
     * one MP4, sequentially, with timestamp offsets so each clip
     * starts where the previous one ended. No re-encoding: the
     * video must be H.264/H.265/MPEG-4 and any audio AAC/AMR,
     * otherwise a plain error names the format. The first audio
     * track is used when there are several.
     */
    private static File copyClipsToMp4(MainActivity act, VideoState st,
            List<Clip> clips, int rotation, final Progress progress)
            throws Exception {
        Uri uri = Uri.parse(clips.get(0).uri);
        ExtractorHandle h = openExtractor(act, uri);
        File temp = null;
        MediaMuxer muxer = null;
        boolean muxerStarted = false;
        try {
            MediaExtractor ex = h.extractor;
            int videoTrack = findTrack(ex, "video/");
            if (videoTrack < 0) {
                throw new ExportException(
                    "No video was found in that file.");
            }
            MediaFormat videoFormat = ex.getTrackFormat(videoTrack);
            String videoMime = videoFormat.getString(MediaFormat.KEY_MIME);
            if (!muxableInMp4(videoMime)) {
                throw new ExportException("This video uses "
                    + codecWords(videoMime) + ", which cannot be "
                    + "copied into an MP4 file without re-encoding. "
                    + "MP4 export works for H.264 and H.265 "
                    + "videos. Preview, clips and frame capture "
                    + "still work.");
            }
            int audioTrack = findTrack(ex, "audio/");
            MediaFormat audioFormat = null;
            if (audioTrack >= 0) {
                audioFormat = ex.getTrackFormat(audioTrack);
                String audioMime =
                    audioFormat.getString(MediaFormat.KEY_MIME);
                if (!muxableInMp4(audioMime)) {
                    throw new ExportException("This video's sound "
                        + "uses " + codecWords(audioMime) + ", "
                        + "which cannot be copied into an MP4 "
                        + "file without re-encoding. MP4 export "
                        + "works when the sound is AAC.");
                }
            }
            ex.selectTrack(videoTrack);
            if (audioTrack >= 0) ex.selectTrack(audioTrack);
            temp = tempFile(act, ".mp4");
            muxer = new MediaMuxer(temp.getAbsolutePath(),
                MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            Map<Integer, Integer> trackMap =
                new HashMap<Integer, Integer>();
            try {
                trackMap.put(Integer.valueOf(videoTrack),
                    Integer.valueOf(muxer.addTrack(videoFormat)));
                if (audioTrack >= 0) {
                    trackMap.put(Integer.valueOf(audioTrack),
                        Integer.valueOf(muxer.addTrack(audioFormat)));
                }
            } catch (RuntimeException e) {
                throw new ExportException("This phone cannot copy "
                    + codecWords(videoMime) + " into an MP4 file "
                    + "without re-encoding. Preview, clips and "
                    + "frame capture still work.");
            }
            int useRotation = rotation;
            MediaMetadataRetriever retriever =
                new MediaMetadataRetriever();
            try {
                retriever.setDataSource(act, uri);
                String rot = retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION);
                if (rot != null) useRotation = Integer.parseInt(rot);
            } catch (Exception ignored) {
            } finally {
                try { retriever.release(); } catch (Exception ignored) {}
            }
            if (useRotation == 90 || useRotation == 180
                    || useRotation == 270) {
                try { muxer.setOrientationHint(useRotation); }
                catch (Exception ignored) {}
            }
            muxer.start();
            muxerStarted = true;
            double totalSec = 0;
            for (Clip clip : clips) totalSec += clip.end - clip.start;
            final double totalSecFinal = totalSec;
            double doneSec = 0;
            long baseUs = 0;
            int totalSamples = 0;
            for (Clip clip : clips) {
                final double clipStartDone = doneSec;
                final double clipLen = clip.end - clip.start;
                Progress segmentProgress = progress == null ? null
                    : new Progress() {
                        public void onProgress(int percent) {
                            if (totalSecFinal > 0) {
                                progress.onProgress((int) Math.max(0,
                                    Math.min(100,
                                        (clipStartDone
                                            + clipLen * percent / 100.0)
                                            * 100 / totalSecFinal)));
                            }
                        }
                    };
                long startUs = Math.round(clip.start * 1000000);
                long endUs = Math.round(clip.end * 1000000);
                SegmentResult result = copySegment(ex, muxer, trackMap,
                    startUs, endUs, baseUs, st, segmentProgress);
                if (result.samples == 0) {
                    throw new ExportException(
                        "No video was found in the part from "
                        + fmtSec(clip.start) + " to "
                        + fmtSec(clip.end) + " seconds. Check the "
                        + "trim start and end.");
                }
                totalSamples += result.samples;
                // Next clip starts where this one ended. The
                // segment may have begun at an earlier keyframe,
                // so its real length is end minus actual start.
                long actualStartUs = result.firstSampleUs >= 0
                    ? result.firstSampleUs : startUs;
                baseUs += Math.max(0, endUs - actualStartUs);
                doneSec += clipLen;
            }
            if (totalSamples == 0) {
                throw new ExportException(
                    "No video was found in that part of the file.");
            }
            muxer.stop();
            muxerStarted = false;
            File done = temp;
            temp = null;
            return done;
        } finally {
            if (muxer != null) {
                if (muxerStarted) {
                    try { muxer.stop(); } catch (Exception ignored) {}
                }
                try { muxer.release(); } catch (Exception ignored) {}
            }
            if (temp != null) temp.delete();
            h.close();
        }
    }
    // ================= video settings + actions =================

    /** Parsed video settings (plain data; TransformEngine
     *  turns these into Media3 effects). */
    private static final class VideoSettings {
        double speed = 100;
        boolean mute;
        double volume = 100;
        double fadeIn;
        double fadeOut;
        int soundMode;          // 0 none, 1 replace, 2 add
        double soundVolume = 100;
        boolean soundRepeat = true;
        int outWidth;           // 0 = original
        int outHeight;
        int background;         // 0 black, 1 blur, 2 fill, 3 stretch
        double cropLeft;
        double cropRight;
        double cropTop;
        double cropBottom;
        int rotation;           // 0/90/180/270
        boolean flipH;
        boolean flipV;
        String title = "";
        int titlePosition;
        int titleSize = 48;
        boolean subtitleBurn;
        int subtitleSize = 40;
        int overlayPosition;
        double overlaySize = 25;
        double overlayOpacity = 100;
        int filter;             // 0 none .. 6 cool
        double brightness;
        double contrast = 100;
        double saturation = 100;
        double hue;
        boolean blur;
        int fps;                // 0 = original
        int videoBitrateKbps;   // 0 = automatic
        int audioBitrateKbps = 128;

        boolean anyChange() {
            return Math.abs(speed - 100) > 0.01 || mute
                || Math.abs(volume - 100) > 0.01
                || fadeIn > 0 || fadeOut > 0 || soundMode != 0
                || outWidth > 0 || background != 0
                || cropLeft > 0 || cropRight > 0 || cropTop > 0
                || cropBottom > 0 || rotation != 0 || flipH
                || flipV || !title.isEmpty() || subtitleBurn
                || filter != 0 || Math.abs(brightness) > 0.01
                || Math.abs(contrast - 100) > 0.01
                || Math.abs(saturation - 100) > 0.01
                || Math.abs(hue) > 0.01 || blur || fps > 0
                || videoBitrateKbps > 0;
        }
    }

    private static final int[][] VIDEO_SIZES = {
        {0, 0}, {1920, 1080}, {1280, 720}, {854, 480},
        {640, 360}, {1080, 1920}, {720, 1280}, {1080, 1080},
        {-1, -1}};
    private static final int[] VIDEO_FPS = {0, 60, 30, 25, 24, 15};
    private static final int[] VIDEO_BITRATES =
        {0, 8000, 5000, 2500, 1200, 600};
    private static final int[] AUDIO_BITRATES =
        {64, 96, 128, 192, 256};

    private static VideoSettings parseVideoSettings(VideoState st)
            throws IllegalArgumentException {
        VideoSettings s = new VideoSettings();
        s.speed = fieldNum(st.speedField, "Video speed, percent");
        if (s.speed < 50 || s.speed > 200) {
            throw new IllegalArgumentException(
                "Video speed must be from 50 to 200 percent.");
        }
        s.mute = st.muteCheck.isChecked();
        s.volume = fieldNum(st.volumeField,
            "Sound volume, percent");
        if (s.volume < 0 || s.volume > 200) {
            throw new IllegalArgumentException(
                "Sound volume must be from 0 to 200 percent.");
        }
        s.fadeIn = fieldNum(st.fadeInField,
            "Sound fade in, seconds");
        s.fadeOut = fieldNum(st.fadeOutField,
            "Sound fade out, seconds");
        if (s.fadeIn < 0 || s.fadeOut < 0) {
            throw new IllegalArgumentException(
                "Fade seconds cannot be less than 0.");
        }
        s.soundMode = st.soundModeSpinner
            .getSelectedItemPosition();
        s.soundVolume = fieldNum(st.soundVolumeField,
            "Chosen sound volume, percent");
        if (s.soundVolume < 0 || s.soundVolume > 200) {
            throw new IllegalArgumentException(
                "Chosen sound volume must be from 0 to 200 "
                + "percent.");
        }
        s.soundRepeat = st.soundRepeatCheck.isChecked();
        int sizePos = st.sizeSpinner.getSelectedItemPosition();
        int[] size = VIDEO_SIZES[Math.max(0,
            Math.min(VIDEO_SIZES.length - 1, sizePos))];
        if (size[0] < 0) {
            s.outWidth = (int) Math.round(fieldNum(st.widthField,
                "Custom width, pixels"));
            s.outHeight = (int) Math.round(fieldNum(st.heightField,
                "Custom height, pixels"));
            if (s.outWidth < 160 || s.outWidth > 3840
                    || s.outHeight < 160 || s.outHeight > 3840) {
                throw new IllegalArgumentException(
                    "Custom width and height must be from 160 "
                    + "to 3840 pixels.");
            }
            s.outWidth -= s.outWidth % 2;
            s.outHeight -= s.outHeight % 2;
        } else {
            s.outWidth = size[0];
            s.outHeight = size[1];
        }
        s.background = st.backgroundSpinner
            .getSelectedItemPosition();
        s.cropLeft = fieldNum(st.cropLeftField,
            "Crop from left, percent");
        s.cropRight = fieldNum(st.cropRightField,
            "Crop from right, percent");
        s.cropTop = fieldNum(st.cropTopField,
            "Crop from top, percent");
        s.cropBottom = fieldNum(st.cropBottomField,
            "Crop from bottom, percent");
        if (s.cropLeft < 0 || s.cropRight < 0 || s.cropTop < 0
                || s.cropBottom < 0
                || s.cropLeft + s.cropRight >= 90
                || s.cropTop + s.cropBottom >= 90) {
            throw new IllegalArgumentException(
                "Crop percents must be 0 or more, and left "
                + "plus right, and top plus bottom, must each "
                + "be less than 90.");
        }
        s.rotation = st.rotateSpinner.getSelectedItemPosition()
            * 90;
        s.flipH = st.flipHorizontalCheck.isChecked();
        s.flipV = st.flipVerticalCheck.isChecked();
        s.title = NativeTools.textOf(st.titleField).trim();
        s.titlePosition = st.titlePositionSpinner
            .getSelectedItemPosition();
        s.titleSize = (int) Math.round(fieldNum(st.titleSizeField,
            "Title text size"));
        if (s.titleSize < 20 || s.titleSize > 200) {
            throw new IllegalArgumentException(
                "Title text size must be from 20 to 200.");
        }
        s.subtitleBurn = st.subtitleBurnCheck.isChecked();
        s.subtitleSize = (int) Math.round(fieldNum(
            st.subtitleSizeField, "Subtitle text size"));
        if (s.subtitleSize < 20 || s.subtitleSize > 200) {
            throw new IllegalArgumentException(
                "Subtitle text size must be from 20 to 200.");
        }
        s.overlayPosition = st.overlayPositionSpinner
            .getSelectedItemPosition();
        s.overlaySize = fieldNum(st.overlaySizeField,
            "Picture size, percent of video width");
        if (s.overlaySize < 5 || s.overlaySize > 100) {
            throw new IllegalArgumentException(
                "Picture size must be from 5 to 100 percent.");
        }
        s.overlayOpacity = fieldNum(st.overlayOpacityField,
            "Picture opacity, percent");
        if (s.overlayOpacity < 0 || s.overlayOpacity > 100) {
            throw new IllegalArgumentException(
                "Picture opacity must be from 0 to 100 percent.");
        }
        s.filter = st.filterSpinner.getSelectedItemPosition();
        s.brightness = fieldNum(st.brightnessField,
            "Brightness change, percent");
        if (s.brightness < -50 || s.brightness > 50) {
            throw new IllegalArgumentException(
                "Brightness change must be from minus 50 to 50.");
        }
        s.contrast = fieldNum(st.contrastField,
            "Contrast, percent");
        if (s.contrast < 50 || s.contrast > 150) {
            throw new IllegalArgumentException(
                "Contrast must be from 50 to 150 percent.");
        }
        s.saturation = fieldNum(st.saturationField,
            "Colour strength, percent");
        if (s.saturation < 0 || s.saturation > 200) {
            throw new IllegalArgumentException(
                "Colour strength must be from 0 to 200 percent.");
        }
        s.hue = fieldNum(st.hueField, "Hue change, degrees");
        if (s.hue < -180 || s.hue > 180) {
            throw new IllegalArgumentException(
                "Hue change must be from minus 180 to 180.");
        }
        s.blur = st.blurCheck.isChecked();
        int fpsPos = st.fpsSpinner.getSelectedItemPosition();
        s.fps = VIDEO_FPS[Math.max(0,
            Math.min(VIDEO_FPS.length - 1, fpsPos))];
        int vbPos = st.videoBitrateSpinner
            .getSelectedItemPosition();
        s.videoBitrateKbps = VIDEO_BITRATES[Math.max(0,
            Math.min(VIDEO_BITRATES.length - 1, vbPos))];
        int abPos = st.audioBitrateSpinner
            .getSelectedItemPosition();
        s.audioBitrateKbps = AUDIO_BITRATES[Math.max(0,
            Math.min(AUDIO_BITRATES.length - 1, abPos))];
        return s;
    }

    /** One video item for the transform engine (plain data). */
    private static final class TransformItem {
        Uri uri;
        String name = "";
        long startMs;
        long endMs;          // 0 = whole file
        boolean removeAudio;
        long imageDurationUs; // >0 = still picture item
        int frameRate;
        long gapUs;          // >0 = black gap, no uri
        int movement;
        double movementPercent = 8;
        int pictureFit = -1; // -1 use settings background
        double speedPercent = 100;
        double volumePercent = 100;
        long fadeInMs;
        long fadeOutMs;
    }

    /** Chosen sound track for replace/add (plain data). */
    private static final class TransformSound {
        Uri uri;
        double volume = 100;
        boolean repeat = true;
        double durationSec;
        double totalSec;
    }

    private static void exportVideoWithSettings(
            final MainActivity act, final VideoState st) {
        final double[] sel;
        final VideoSettings settings;
        try {
            sel = videoSelection(st);
            settings = parseVideoSettings(st);
        } catch (IllegalArgumentException e) {
            st.screen.err(e.getMessage());
            return;
        }
        if (!confirmVideoQuality(st, settings)) return;
        snapshotSettings(st);
        List<TransformItem> items = new ArrayList<TransformItem>();
        TransformItem item = new TransformItem();
        item.uri = st.uri;
        item.startMs = Math.round(sel[0] * 1000);
        item.endMs = Math.round(sel[1] * 1000);
        items.add(item);
        double totalSec = (sel[1] - sel[0])
            * 100.0 / settings.speed;
        startTransformExport(act, st, settings, items, totalSec,
            sanitizeBase(st.name, "video") + "-edited.mp4",
            "Exporting video with settings above as MP4");
    }

    private static void exportClipsWithSettings(
            final MainActivity act, final VideoState st,
            final VideoSettings settings) {
        snapshotSettings(st);
        List<TransformItem> items = new ArrayList<TransformItem>();
        double totalSec = 0;
        for (Clip clip : st.clips) {
            if (clip.gapBeforeMs > 0) {
                TransformItem gap = new TransformItem();
                gap.gapUs = clip.gapBeforeMs * 1000;
                items.add(gap);
                totalSec += clip.gapBeforeMs / 1000.0;
            }
            TransformItem item = new TransformItem();
            item.uri = Uri.parse(clip.uri);
            item.startMs = Math.round(clip.start * 1000);
            item.endMs = clip.end > clip.start
                ? Math.round(clip.end * 1000) : 0;
            item.speedPercent = clip.speedPercent;
            item.volumePercent = clip.volumePercent;
            item.fadeInMs = clip.fadeInMs;
            item.fadeOutMs = clip.fadeOutMs;
            items.add(item);
            if (clip.end > clip.start) {
                totalSec += (clip.end - clip.start)
                    * 100.0 / clip.speedPercent;
            }
        }
        totalSec = totalSec * 100.0 / settings.speed;
        startTransformExport(act, st, settings, items, totalSec,
            sanitizeBase(st.clips.get(0).name, "video")
                + "-joined.mp4",
            "Exporting joined clips as MP4, total "
                + items.size() + " clips");
    }

    private static void exportVideoSplit(final MainActivity act,
            final VideoState st) {
        final VideoSettings settings;
        final double split;
        try {
            if (st.uri == null) {
                throw new IllegalArgumentException(
                    "Pick a video file first.");
            }
            settings = parseVideoSettings(st);
            split = fieldNum(st.splitField,
                "Split point, seconds");
        } catch (IllegalArgumentException e) {
            st.screen.err(e.getMessage());
            return;
        }
        if (st.durationSec <= 0 || split <= 0
                || split >= st.durationSec) {
            st.screen.err("Set a split point inside the video. "
                + (st.durationSec > 0
                    ? "The video is " + fmtSec(st.durationSec)
                        + " seconds long."
                    : "The video length is not known yet."));
            return;
        }
        if (ApiClient.isAdmin()) {
            st.screen.err("Video export with settings is in "
                + "the BCW Tools Pro app, not in BCW Admin.");
            return;
        }
        snapshotSettings(st);
        final Uri uri = st.uri;
        final double duration = st.durationSec;
        String base = sanitizeBase(st.name, "video");
        List<String> names = new ArrayList<String>();
        names.add(base + "-part-1.mp4");
        names.add(base + "-part-2.mp4");
        List<String> mimes = new ArrayList<String>();
        mimes.add("video/mp4");
        mimes.add("video/mp4");
        startExportMulti(act, st,
            "Splitting into two videos as MP4", names, mimes,
            new ExportWorkMulti() {
                public List<File> run(Progress progress)
                        throws Exception {
                    List<File> out = new ArrayList<File>();
                    out.add(runTransform(act, st, settings,
                        singleItem(uri, 0,
                            Math.round(split * 1000)),
                        split * 100.0 / settings.speed,
                        subProgress(progress, 0, 50)));
                    out.add(runTransform(act, st, settings,
                        singleItem(uri,
                            Math.round(split * 1000),
                            Math.round(duration * 1000)),
                        (duration - split) * 100.0
                            / settings.speed,
                        subProgress(progress, 50, 100)));
                    return out;
                }
            });
    }

    private static List<TransformItem> singleItem(Uri uri,
            long startMs, long endMs) {
        List<TransformItem> items = new ArrayList<TransformItem>();
        TransformItem item = new TransformItem();
        item.uri = uri;
        item.startMs = startMs;
        item.endMs = endMs;
        items.add(item);
        return items;
    }

    private static void startTransformExport(
            final MainActivity act, final VideoState st,
            final VideoSettings settings,
            final List<TransformItem> items,
            final double totalSec, String outName,
            String workingWords) {
        if (ApiClient.isAdmin()) {
            st.screen.err("Video export with settings is in "
                + "the BCW Tools Pro app, not in BCW Admin.");
            return;
        }
        startExport(act, st, workingWords, outName, "video/mp4",
            new ExportWork() {
                public File run(Progress progress)
                        throws Exception {
                    return runTransform(act, st, settings, items,
                        totalSec, progress);
                }
            });
    }

    /**
     * Prepare subtitle cues / overlay picture, then run the
     * Media3 transform. The isAdmin guard above (and in
     * exportVideoSplit) is what keeps Admin from ever loading
     * TransformEngine's Media3 classes.
     */
    private static File runTransform(MainActivity act,
            VideoState st, VideoSettings settings,
            List<TransformItem> items, double totalSec,
            Progress progress) throws Exception {
        List<Cue> cues = null;
        if (settings.subtitleBurn) {
            if (st.subtitleUri == null) {
                throw new ExportException("Burn subtitles is "
                    + "ticked but no subtitle file is chosen. "
                    + "Pick an SRT or VTT file first, or untick "
                    + "it.");
            }
            cues = parseSubtitles(readTextFile(act,
                st.subtitleUri));
            if (cues.isEmpty()) {
                throw new ExportException("No subtitles were "
                    + "found in " + st.subtitleName
                    + ". Pick an SRT or VTT subtitle file.");
            }
        }
        TransformSound sound = null;
        if (settings.soundMode != 0) {
            if (st.soundUri == null) {
                throw new ExportException("Replace or add "
                    + "sound is chosen but no sound file is "
                    + "picked. Pick a sound file first.");
            }
            sound = new TransformSound();
            sound.uri = st.soundUri;
            sound.volume = settings.soundVolume;
            sound.repeat = settings.soundRepeat;
            sound.durationSec = st.soundDurationSec;
            sound.totalSec = totalSec;
        }
        return TransformEngine.run(act, st, settings, items,
            sound, cues, st.overlayUri, totalSec, progress);
    }

    private static String readTextFile(MainActivity act, Uri uri)
            throws Exception {
        InputStream in = act.getContentResolver()
            .openInputStream(uri);
        if (in == null) {
            throw new ExportException(
                "That file could not be opened.");
        }
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > 4 * 1024 * 1024) {
                    throw new ExportException(
                        "That subtitle file is too large.");
                }
            }
            return new String(out.toByteArray(),
                Charset.forName("UTF-8"));
        } finally {
            in.close();
        }
    }

    private static void loadChosenSound(final MainActivity act,
            final VideoState st, final Uri uri) {
        st.screen.info("Checking that sound file, please wait");
        new Thread(new Runnable() {
            public void run() {
                final Probe probe = probeFile(act, uri);
                double duration = 0;
                MediaMetadataRetriever retriever =
                    new MediaMetadataRetriever();
                try {
                    retriever.setDataSource(act, uri);
                    String dur = retriever.extractMetadata(
                        MediaMetadataRetriever
                            .METADATA_KEY_DURATION);
                    if (dur != null) {
                        duration = Long.parseLong(dur) / 1000.0;
                    }
                } catch (Exception ignored) {
                } finally {
                    try { retriever.release(); }
                    catch (Exception ignored) {}
                }
                final double dur = duration;
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (act.isFinishing()) return;
                        if (!probe.hasAudio) {
                            st.screen.err("No sound was found "
                                + "in " + probe.name + ".");
                            return;
                        }
                        st.soundUri = uri;
                        st.soundName = probe.name;
                        st.soundDurationSec = dur;
                        st.soundInfo.setText("Chosen sound: "
                            + probe.name
                            + (dur > 0 ? ", "
                                + durationWords(dur) : ""));
                        st.screen.ok("Sound file chosen: "
                            + probe.name
                            + ". Now choose Replace or Add "
                            + "above it, then export.");
                    }
                });
            }
        }, "bcw-sound-probe").start();
    }

    private static void addClipFile(final MainActivity act,
            final VideoState st, final Uri uri) {
        st.screen.info("Checking that video, please wait");
        new Thread(new Runnable() {
            public void run() {
                final Probe probe = probeFile(act, uri);
                double duration = 0;
                MediaMetadataRetriever retriever =
                    new MediaMetadataRetriever();
                try {
                    retriever.setDataSource(act, uri);
                    String dur = retriever.extractMetadata(
                        MediaMetadataRetriever
                            .METADATA_KEY_DURATION);
                    if (dur != null) {
                        duration = Long.parseLong(dur) / 1000.0;
                    }
                } catch (Exception ignored) {
                } finally {
                    try { retriever.release(); }
                    catch (Exception ignored) {}
                }
                final double dur = duration;
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (act.isFinishing()) return;
                        if (!probe.hasVideo) {
                            st.screen.err("No video was found "
                                + "in " + probe.name + ".");
                            return;
                        }
                        Clip clip = new Clip();
                        clip.uri = uri.toString();
                        clip.name = probe.name;
                        clip.start = 0;
                        clip.end = dur;
                        clip.durationSec = dur;
                        st.clips.add(clip);
                        saveClips(act, st);
                        renderClips(act, st);
                        st.screen.ok("Clip " + st.clips.size()
                            + " added, whole video "
                            + probe.name + ". Total "
                            + st.clips.size()
                            + (st.clips.size() == 1
                                ? " clip." : " clips."));
                    }
                });
            }
        }, "bcw-clip-probe").start();
    }

    /** Extract the selected part's sound, original quality. */
    private static void exportVideoSound(final MainActivity act,
            final VideoState st, final int format) {
        final double[] sel;
        try {
            sel = videoSelection(st);
        } catch (IllegalArgumentException e) {
            st.screen.err(e.getMessage());
            return;
        }
        snapshotSettings(st);
        final Uri uri = st.uri;
        String outName = sanitizeBase(st.name, "video")
            + "-sound" + formatExt(format);
        startExport(act, st,
            "Extracting sound as " + formatWords(format),
            outName, formatMime(format), new ExportWork() {
                public File run(Progress progress)
                        throws Exception {
                    AudioSettings audio = new AudioSettings();
                    audio.format = format;
                    audio.bitrateKbps = 192;
                    return exportSegmentWithSettings(act, st, uri,
                        Math.round(sel[0] * 1000000),
                        Math.round(sel[1] * 1000000), audio,
                        progress);
                }
            });
    }

    private static void exportSubtitleSrt(final MainActivity act,
            final VideoState st) {
        if (st.subtitleUri == null) {
            st.screen.err("Pick a subtitle file first.");
            return;
        }
        final Uri uri = st.subtitleUri;
        String outName = sanitizeBase(st.subtitleName,
            "subtitles") + ".srt";
        startExport(act, st, "Saving subtitles as SRT file",
            outName, "application/x-subrip", new ExportWork() {
                public File run(Progress progress)
                        throws Exception {
                    List<Cue> cues = parseSubtitles(
                        readTextFile(act, uri));
                    if (cues.isEmpty()) {
                        throw new ExportException(
                            "No subtitles were found in "
                            + st.subtitleName + ".");
                    }
                    File temp = tempFile(act, ".srt");
                    OutputStream out =
                        new FileOutputStream(temp);
                    try {
                        out.write(cuesToSrt(cues).getBytes(
                            Charset.forName("UTF-8")));
                    } finally {
                        out.close();
                    }
                    st.exportNote = "Total " + cues.size()
                        + " subtitle lines saved.";
                    return temp;
                }
            });
    }

    private static void exportVideoGif(final MainActivity act,
            final VideoState st) {
        final double[] sel;
        try {
            sel = videoSelection(st);
        } catch (IllegalArgumentException e) {
            st.screen.err(e.getMessage());
            return;
        }
        snapshotSettings(st);
        final Uri uri = st.uri;
        final int fps = new int[]{5, 10, 15}[Math.max(0,
            Math.min(2, st.gifFpsSpinner
                .getSelectedItemPosition()))];
        final int width = new int[]{320, 480, 640}[Math.max(0,
            Math.min(2, st.gifWidthSpinner
                .getSelectedItemPosition()))];
        final double start = sel[0];
        final double end = Math.min(sel[1], sel[0] + 30);
        final boolean cut = sel[1] > sel[0] + 30;
        String outName = sanitizeBase(st.name, "video") + ".gif";
        startExport(act, st, "Exporting GIF picture", outName,
            "image/gif", new ExportWork() {
                public File run(Progress progress)
                        throws Exception {
                    MediaMetadataRetriever retriever =
                        new MediaMetadataRetriever();
                    List<int[]> frames = new ArrayList<int[]>();
                    int height = 0;
                    try {
                        retriever.setDataSource(act, uri);
                        int count = Math.max(1, (int) Math.round(
                            (end - start) * fps));
                        for (int i = 0; i < count; i++) {
                            checkCancelled(st);
                            long atUs = Math.round(
                                (start + i / (double) fps)
                                    * 1000000);
                            Bitmap frame = retriever
                                .getFrameAtTime(atUs,
                                    MediaMetadataRetriever
                                        .OPTION_CLOSEST_SYNC);
                            if (frame == null) continue;
                            int h = height > 0 ? height
                                : Math.max(2, Math.round(
                                    width * (float) frame
                                        .getHeight()
                                        / Math.max(1,
                                            frame.getWidth())));
                            h -= h % 2;
                            Bitmap scaled = Bitmap
                                .createScaledBitmap(frame, width,
                                    h, true);
                            if (scaled != frame) frame.recycle();
                            height = h;
                            int[] pixels = new int[width * h];
                            scaled.getPixels(pixels, 0, width, 0,
                                0, width, h);
                            scaled.recycle();
                            frames.add(pixels);
                            if (progress != null) {
                                progress.onProgress(
                                    i * 80 / count);
                            }
                        }
                    } finally {
                        try { retriever.release(); }
                        catch (Exception ignored) {}
                    }
                    if (frames.isEmpty() || height <= 0) {
                        throw new ExportException(
                            "No pictures could be taken from "
                            + "that part of the video.");
                    }
                    File temp = tempFile(act, ".gif");
                    OutputStream out = new BufferedOutputStream(
                        new FileOutputStream(temp));
                    try {
                        encodeGif(frames, width, height,
                            Math.round(100f / fps), out);
                    } finally {
                        out.close();
                    }
                    if (progress != null) progress.onProgress(100);
                    st.exportNote = "GIF has total "
                        + frames.size() + " pictures at " + fps
                        + " frames per second."
                        + (cut ? " The selected part was longer "
                            + "than 30 seconds, so the GIF stops "
                            + "at 30 seconds." : "");
                    return temp;
                }
            });
    }

    /**
     * Reverse a short selected part: frames are extracted,
     * turned around, and re-encoded with the reversed sound.
     * Limited to 15 seconds so the phone is not overloaded.
     */
    private static void exportVideoReverse(
            final MainActivity act, final VideoState st) {
        final double[] sel;
        final VideoSettings settings;
        try {
            sel = videoSelection(st);
            settings = parseVideoSettings(st);
        } catch (IllegalArgumentException e) {
            st.screen.err(e.getMessage());
            return;
        }
        if (sel[1] - sel[0] > 15) {
            st.screen.err("Reverse works for a selected part "
                + "up to 15 seconds. Your selected part is "
                + fmtSec(sel[1] - sel[0])
                + " seconds. Set a shorter trim first.");
            return;
        }
        if (ApiClient.isAdmin()) {
            st.screen.err("Video export with settings is in "
                + "the BCW Tools Pro app, not in BCW Admin.");
            return;
        }
        snapshotSettings(st);
        final Uri uri = st.uri;
        final boolean hasAudio = st.hasAudio;
        String outName = sanitizeBase(st.name, "video")
            + "-reversed.mp4";
        startExport(act, st, "Reversing selected part as MP4",
            outName, "video/mp4", new ExportWork() {
                public File run(Progress progress)
                        throws Exception {
                    int fps = 12;
                    double length = sel[1] - sel[0];
                    int count = Math.max(2,
                        (int) Math.round(length * fps));
                    List<File> frameFiles =
                        new ArrayList<File>();
                    MediaMetadataRetriever retriever =
                        new MediaMetadataRetriever();
                    try {
                        retriever.setDataSource(act, uri);
                        for (int i = count - 1; i >= 0; i--) {
                            checkCancelled(st);
                            long atUs = Math.round((sel[0]
                                + i / (double) fps) * 1000000);
                            Bitmap frame = retriever
                                .getFrameAtTime(atUs,
                                    MediaMetadataRetriever
                                        .OPTION_CLOSEST_SYNC);
                            if (frame == null) continue;
                            int w = frame.getWidth();
                            int h = frame.getHeight();
                            if (w > 640) {
                                h = Math.max(2, Math.round(
                                    640f * h / w));
                                w = 640;
                                Bitmap scaled = Bitmap
                                    .createScaledBitmap(frame, w,
                                        h - h % 2, true);
                                if (scaled != frame) {
                                    frame.recycle();
                                }
                                frame = scaled;
                            }
                            File frameFile =
                                tempFile(act, ".jpg");
                            OutputStream out =
                                new FileOutputStream(frameFile);
                            boolean ok = frame.compress(
                                Bitmap.CompressFormat.JPEG, 85,
                                out);
                            out.close();
                            frame.recycle();
                            if (ok) frameFiles.add(frameFile);
                            else frameFile.delete();
                            if (progress != null) {
                                progress.onProgress(
                                    (count - i) * 40 / count);
                            }
                        }
                    } finally {
                        try { retriever.release(); }
                        catch (Exception ignored) {}
                    }
                    if (frameFiles.size() < 2) {
                        for (File f : frameFiles) f.delete();
                        throw new ExportException(
                            "No pictures could be taken from "
                            + "that part of the video.");
                    }
                    try {
                        List<TransformItem> items =
                            new ArrayList<TransformItem>();
                        for (File frameFile : frameFiles) {
                            TransformItem item =
                                new TransformItem();
                            item.uri = Uri.fromFile(frameFile);
                            item.imageDurationUs =
                                1000000L / fps;
                            item.frameRate = fps;
                            item.removeAudio = true;
                            items.add(item);
                        }
                        TransformSound sound = null;
                        File reversedWav = null;
                        if (hasAudio && !settings.mute) {
                            PcmInfo pcm = decodeToPcm(act, st,
                                uri,
                                Math.round(sel[0] * 1000000),
                                Math.round(sel[1] * 1000000),
                                subProgress(progress, 40, 50));
                            pcm = processReverse(act, st, pcm,
                                subProgress(progress, 50, 55));
                            reversedWav = writeWavFile(act, st,
                                pcm, "", "", "", null);
                            pcm.delete();
                            sound = new TransformSound();
                            sound.uri = Uri.fromFile(reversedWav);
                            sound.volume = settings.volume;
                            sound.repeat = false;
                            sound.durationSec = length;
                            sound.totalSec = length;
                        }
                        // Settings that make sense on reversed
                        // frames; speed/mute handled here.
                        VideoSettings use = settings;
                        use.speed = 100;
                        use.mute = true;
                        use.soundMode = 0;
                        use.volume = 100;
                        use.fadeIn = 0;
                        use.fadeOut = 0;
                        try {
                            File reversed = TransformEngine.run(
                                act, st, use, items, sound, null,
                                null, length,
                                subProgress(progress, 55, 100));
                            st.exportNote = "Reversed at 12 "
                                + "frames per second, width up "
                                + "to 640 pixels.";
                            return reversed;
                        } finally {
                            if (reversedWav != null) {
                                reversedWav.delete();
                            }
                        }
                    } finally {
                        for (File f : frameFiles) f.delete();
                    }
                }
            });
    }

    private static void saveVideoProject(MainActivity act,
            VideoState st) {
        if (st.uri == null) {
            st.screen.err("Pick a video file first, then save "
                + "the project.");
            return;
        }
        try {
            JSONObject root = settingsJson(st);
            root.put("uri", st.uri.toString());
            root.put("name", st.name);
            if (st.soundUri != null) {
                root.put("soundUri", st.soundUri.toString());
                root.put("soundName", st.soundName);
            }
            if (st.subtitleUri != null) {
                root.put("subtitleUri",
                    st.subtitleUri.toString());
                root.put("subtitleName", st.subtitleName);
            }
            if (st.overlayUri != null) {
                root.put("overlayUri", st.overlayUri.toString());
                root.put("overlayName", st.overlayName);
            }
            root.put("jumbo", jumboDesignJson(st));
            ApiClient.putPref(act, VIDEO_PROJECT_KEY,
                root.toString());
            st.screen.ok("Video project saved: " + st.name
                + ", with all settings. The clip list is "
                + "saved as always.");
        } catch (Exception e) {
            st.screen.err("The project could not be saved.");
        }
    }

    private static void openVideoProject(final MainActivity act,
            final VideoState st) {
        String raw = ApiClient.pref(act, VIDEO_PROJECT_KEY);
        if (raw.isEmpty()) {
            st.screen.info("No saved video project yet. "
                + "Save one first.");
            return;
        }
        try {
            JSONObject root = new JSONObject(raw);
            applySettingsJson(st, root);
            applyJumboDesignJson(st, root.optJSONObject("jumbo"));
            if (st.soundControls != null) {
                st.soundControls.refreshMusicList();
                st.soundControls.refreshEffectList();
            }
            String sound = root.optString("soundUri", "");
            if (!sound.isEmpty()) {
                st.soundUri = Uri.parse(sound);
                st.soundName = root.optString("soundName", "sound");
                st.soundInfo.setText("Chosen sound: "
                    + st.soundName);
            }
            String subtitle = root.optString("subtitleUri", "");
            if (!subtitle.isEmpty()) {
                st.subtitleUri = Uri.parse(subtitle);
                st.subtitleName =
                    root.optString("subtitleName", "subtitles");
                st.subtitleInfo.setText("Subtitle file: "
                    + st.subtitleName);
            }
            String overlay = root.optString("overlayUri", "");
            if (!overlay.isEmpty()) {
                st.overlayUri = Uri.parse(overlay);
                st.overlayName =
                    root.optString("overlayName", "picture");
                st.overlayInfo.setText("Picture on video: "
                    + st.overlayName);
            }
            String uri = root.optString("uri", "");
            if (!uri.isEmpty()) {
                st.preserveTrimOnce = true;
                loadVideo(act, st, Uri.parse(uri), null);
            }
            st.screen.ok("Saved video project opened: "
                + root.optString("name", "video")
                + ". Settings restored.");
        } catch (Exception e) {
            st.screen.err("The saved project could not be "
                + "opened. It may be damaged; save a new one.");
        }
    }

    /**
     * Media3 Transformer engine (public app only). Every
     * Media3 reference in this file lives inside this nested
     * class, and callers guard with ApiClient.isAdmin()
     * before touching it, so the light Admin app never loads
     * these classes. Runs the export on the main looper
     * (Transformer requirement) while the calling background
     * thread waits, reporting progress and honouring cancel.
     */
    private static final class TransformEngine {
        private TransformEngine() {}

        static File run(final MainActivity act,
                final VideoState st, final VideoSettings s,
                final List<TransformItem> items,
                final TransformSound sound, final List<Cue> cues,
                final Uri overlayUri, final double totalSec,
                final Progress progress) throws Exception {
            final File temp = tempFile(act, ".mp4");
            temp.delete(); // Transformer creates the file
            final java.util.concurrent.CountDownLatch done =
                new java.util.concurrent.CountDownLatch(1);
            final String[] error = {null};
            final boolean[] cancelled = {false};
            final Handler main = new Handler(Looper.getMainLooper());
            final androidx.media3.transformer.Transformer[]
                transformerBox =
                new androidx.media3.transformer.Transformer[1];
            main.post(new Runnable() {
                public void run() {
                    try {
                        androidx.media3.transformer.Composition
                            composition = buildComposition(act, st,
                                s, items, sound, cues, overlayUri,
                                totalSec);
                        androidx.media3.transformer
                            .DefaultEncoderFactory.Builder
                            encoderFactory =
                            new androidx.media3.transformer
                                .DefaultEncoderFactory.Builder(act)
                                .setEnableFallback(true);
                        if (s.videoBitrateKbps > 0) {
                            encoderFactory
                                .setRequestedVideoEncoderSettings(
                                    new androidx.media3.transformer
                                        .VideoEncoderSettings.Builder()
                                        .setBitrate(
                                            s.videoBitrateKbps
                                                * 1000)
                                        .build());
                        }
                        encoderFactory
                            .setRequestedAudioEncoderSettings(
                                new androidx.media3.transformer
                                    .AudioEncoderSettings.Builder()
                                    .setBitrate(
                                        s.audioBitrateKbps * 1000)
                                    .build());
                        androidx.media3.transformer.Transformer
                            transformer =
                            new androidx.media3.transformer
                                .Transformer.Builder(act)
                                .setVideoMimeType("video/avc")
                                .setAudioMimeType("audio/mp4a-latm")
                                .setEncoderFactory(
                                    encoderFactory.build())
                                .addListener(
                                    new androidx.media3.transformer
                                        .Transformer.Listener() {
                                        public void onCompleted(
                                                androidx.media3
                                                    .transformer
                                                    .Composition c,
                                                androidx.media3
                                                    .transformer
                                                    .ExportResult r) {
                                            done.countDown();
                                        }
                                        public void onError(
                                                androidx.media3
                                                    .transformer
                                                    .Composition c,
                                                androidx.media3
                                                    .transformer
                                                    .ExportResult r,
                                                androidx.media3
                                                    .transformer
                                                    .ExportException e) {
                                            error[0] =
                                                friendlyError(e);
                                            done.countDown();
                                        }
                                        public void onFallbackApplied(
                                                androidx.media3
                                                    .transformer
                                                    .Composition c,
                                                androidx.media3
                                                    .transformer
                                                    .TransformationRequest
                                                    original,
                                                androidx.media3
                                                    .transformer
                                                    .TransformationRequest
                                                    fallback) {
                                            st.exportNote =
                                                "This phone changed "
                                                + "the size or "
                                                + "quality a little "
                                                + "to finish the "
                                                + "export.";
                                        }
                                    })
                                .build();
                        transformerBox[0] = transformer;
                        transformer.start(composition,
                            temp.getAbsolutePath());
                        pollProgress(main, transformer, st,
                            progress, done, cancelled);
                    } catch (Exception e) {
                        Log.e(TAG, "transform start failed", e);
                        error[0] = "Export failed. This video may "
                            + "use a format this phone cannot "
                            + "re-encode. Try fast copy export, "
                            + "or a smaller size.";
                        done.countDown();
                    }
                }
            });
            done.await();
            if (cancelled[0] || st.cancelled) {
                temp.delete();
                throw new ExportException("Export cancelled.");
            }
            if (error[0] != null) {
                temp.delete();
                throw new ExportException(error[0]);
            }
            if (!temp.exists() || temp.length() == 0) {
                temp.delete();
                throw new ExportException("Export failed. "
                    + "No video file was made. Try fast copy "
                    + "export, or a smaller size.");
            }
            return temp;
        }

        private static void pollProgress(final Handler main,
                final androidx.media3.transformer.Transformer
                    transformer,
                final VideoState st, final Progress progress,
                final java.util.concurrent.CountDownLatch done,
                final boolean[] cancelled) {
            final androidx.media3.transformer.ProgressHolder
                holder = new androidx.media3.transformer
                    .ProgressHolder();
            main.postDelayed(new Runnable() {
                public void run() {
                    if (done.getCount() == 0) return;
                    if (st.cancelled) {
                        cancelled[0] = true;
                        try { transformer.cancel(); }
                        catch (Exception ignored) {}
                        done.countDown();
                        return;
                    }
                    try {
                        int state = transformer.getProgress(holder);
                        if (state == androidx.media3.transformer
                                .Transformer
                                .PROGRESS_STATE_AVAILABLE
                                && progress != null) {
                            progress.onProgress(holder.progress);
                        }
                    } catch (Exception ignored) {}
                    main.postDelayed(this, 400);
                }
            }, 400);
        }

        private static String friendlyError(
                androidx.media3.transformer.ExportException e) {
            Log.e(TAG, "transform export failed", e);
            int code = e.errorCode;
            if (code == androidx.media3.transformer
                    .ExportException
                    .ERROR_CODE_DECODING_FORMAT_UNSUPPORTED
                    || code == androidx.media3.transformer
                        .ExportException
                        .ERROR_CODE_DECODER_INIT_FAILED) {
                return "This phone cannot decode this video "
                    + "for re-encoding. Try fast copy export.";
            }
            if (code == androidx.media3.transformer
                    .ExportException
                    .ERROR_CODE_ENCODING_FORMAT_UNSUPPORTED
                    || code == androidx.media3.transformer
                        .ExportException
                        .ERROR_CODE_ENCODER_INIT_FAILED) {
                return "This phone cannot encode that size or "
                    + "quality. Try a smaller video size.";
            }
            if (code == androidx.media3.transformer
                    .ExportException
                    .ERROR_CODE_IO_NO_PERMISSION
                    || code == androidx.media3.transformer
                        .ExportException
                        .ERROR_CODE_IO_FILE_NOT_FOUND) {
                return "A chosen file could not be opened. "
                    + "Pick the files again, then export.";
            }
            return "Export failed. This video may use a "
                + "format this phone cannot re-encode. Try "
                + "fast copy export, or a smaller size.";
        }

        private static androidx.media3.transformer.Composition
                buildComposition(MainActivity act, VideoState st,
                VideoSettings s, List<TransformItem> items,
                TransformSound sound, List<Cue> cues,
                Uri overlayUri, double totalSec) throws Exception {
            List<androidx.media3.common.Effect> itemEffects =
                buildItemVideoEffects(s, st);
            androidx.media3.transformer
                .EditedMediaItemSequence.Builder sequenceBuilder =
                new androidx.media3.transformer
                    .EditedMediaItemSequence.Builder();
            for (TransformItem item : items) {
                if (item.gapUs > 0) {
                    sequenceBuilder.addGap(item.gapUs);
                    continue;
                }
                androidx.media3.common.MediaItem.Builder media =
                    new androidx.media3.common.MediaItem.Builder()
                        .setUri(item.uri);
                if (item.startMs > 0 || item.endMs > 0) {
                    androidx.media3.common.MediaItem
                        .ClippingConfiguration.Builder clip =
                        new androidx.media3.common.MediaItem
                            .ClippingConfiguration.Builder()
                            .setStartPositionMs(item.startMs);
                    if (item.endMs > item.startMs) {
                        clip.setEndPositionMs(item.endMs);
                    }
                    media.setClippingConfiguration(clip.build());
                }
                List<androidx.media3.common.audio.AudioProcessor>
                    audioProcessors =
                    new ArrayList<androidx.media3.common.audio
                        .AudioProcessor>();
                List<androidx.media3.common.Effect> videoEffects =
                    new ArrayList<androidx.media3.common.Effect>(
                        itemEffects);
                if (item.pictureFit >= 0
                        && s.outWidth > 0 && s.outHeight > 0) {
                    // Replace the settings-level presentation
                    // with this picture's own fit. Item effects
                    // were built from settings; for picture
                    // items they contain only presentation.
                    videoEffects.clear();
                    if (item.pictureFit == 1) {
                        videoEffects.add(
                            new androidx.media3.effect
                                .GaussianBlurWithFrameOverlaid(
                                    8f, 0.8f, 0.8f));
                        videoEffects.add(
                            androidx.media3.effect.Presentation
                                .createForWidthAndHeight(
                                    s.outWidth, s.outHeight,
                                    androidx.media3.effect
                                        .Presentation
                                        .LAYOUT_STRETCH_TO_FIT));
                    } else {
                        int layout = item.pictureFit == 2
                            ? androidx.media3.effect.Presentation
                                .LAYOUT_SCALE_TO_FIT_WITH_CROP
                            : item.pictureFit == 3
                                ? androidx.media3.effect
                                    .Presentation
                                    .LAYOUT_STRETCH_TO_FIT
                                : androidx.media3.effect
                                    .Presentation
                                    .LAYOUT_SCALE_TO_FIT;
                        videoEffects.add(
                            androidx.media3.effect.Presentation
                                .createForWidthAndHeight(
                                    s.outWidth, s.outHeight,
                                    layout));
                    }
                }
                if (item.imageDurationUs > 0
                        && item.movement
                            != JumboCore.MOVE_STILL) {
                    videoEffects.add(new MovementEffect(
                        item.movement, item.movementPercent,
                        item.imageDurationUs));
                }
                double itemSpeed = Math.abs(
                        item.speedPercent - 100) > 0.01
                    ? item.speedPercent : s.speed;
                if (Math.abs(itemSpeed - 100) > 0.01
                        && item.imageDurationUs <= 0) {
                    final float speed =
                        (float) (itemSpeed / 100.0);
                    android.util.Pair<androidx.media3.common
                        .audio.AudioProcessor,
                        androidx.media3.common.Effect> pair =
                        androidx.media3.transformer.Effects
                            .createExperimentalSpeedChangingEffect(
                                new androidx.media3.common.audio
                                    .SpeedProvider() {
                                    public float getSpeed(
                                            long timeUs) {
                                        return speed;
                                    }
                                    public long
                                            getNextSpeedChangeTimeUs(
                                            long timeUs) {
                                        return Long.MAX_VALUE;
                                    }
                                });
                    audioProcessors.add(pair.first);
                    videoEffects.add(pair.second);
                }
                if (Math.abs(item.volumePercent - 100) > 0.01
                        || item.fadeInMs > 0
                        || item.fadeOutMs > 0) {
                    long itemDurationUs = item.endMs
                            > item.startMs
                        ? (item.endMs - item.startMs) * 1000
                        : 0;
                    androidx.media3.common.audio
                        .DefaultGainProvider.Builder gain =
                        new androidx.media3.common.audio
                            .DefaultGainProvider.Builder(
                                (float) (item.volumePercent
                                    / 100.0));
                    if (item.fadeInMs > 0) {
                        gain.addFadeAt(0, item.fadeInMs * 1000,
                            androidx.media3.common.audio
                                .DefaultGainProvider
                                .FADE_IN_LINEAR);
                    }
                    if (item.fadeOutMs > 0
                            && itemDurationUs
                                > item.fadeOutMs * 1000) {
                        gain.addFadeAt(
                            itemDurationUs
                                - item.fadeOutMs * 1000,
                            item.fadeOutMs * 1000,
                            androidx.media3.common.audio
                                .DefaultGainProvider
                                .FADE_OUT_LINEAR);
                    }
                    audioProcessors.add(
                        new androidx.media3.common.audio
                            .GainProcessor(gain.build()));
                }
                androidx.media3.transformer.EditedMediaItem
                    .Builder edited =
                    new androidx.media3.transformer
                        .EditedMediaItem.Builder(media.build())
                        .setRemoveAudio(item.removeAudio || s.mute
                            || s.soundMode == 1)
                        .setEffects(
                            new androidx.media3.transformer.Effects(
                                audioProcessors, videoEffects));
                if (item.imageDurationUs > 0) {
                    edited.setDurationUs(item.imageDurationUs);
                    if (item.frameRate > 0) {
                        edited.setFrameRate(item.frameRate);
                    }
                } else if (s.fps > 0) {
                    edited.setFrameRate(s.fps);
                }
                sequenceBuilder.addItem(edited.build());
            }
            List<androidx.media3.transformer
                .EditedMediaItemSequence> sequences =
                new ArrayList<androidx.media3.transformer
                    .EditedMediaItemSequence>();
            sequences.add(sequenceBuilder.build());
            if (sound != null) {
                sequences.add(buildSoundSequence(sound));
            }
            // Composition-level: volume/fades over the whole
            // output, plus title/subtitle/picture overlays.
            List<androidx.media3.common.audio.AudioProcessor>
                compAudio =
                new ArrayList<androidx.media3.common.audio
                    .AudioProcessor>();
            if (Math.abs(s.volume - 100) > 0.01
                    || s.fadeIn > 0 || s.fadeOut > 0) {
                androidx.media3.common.audio.DefaultGainProvider
                    .Builder gain =
                    new androidx.media3.common.audio
                        .DefaultGainProvider.Builder(
                            (float) (s.volume / 100.0));
                if (s.fadeIn > 0) {
                    gain.addFadeAt(0,
                        Math.round(s.fadeIn * 1000000),
                        androidx.media3.common.audio
                            .DefaultGainProvider.FADE_IN_LINEAR);
                }
                if (s.fadeOut > 0 && totalSec > s.fadeOut) {
                    gain.addFadeAt(
                        Math.round((totalSec - s.fadeOut)
                            * 1000000),
                        Math.round(s.fadeOut * 1000000),
                        androidx.media3.common.audio
                            .DefaultGainProvider.FADE_OUT_LINEAR);
                }
                compAudio.add(new androidx.media3.common.audio
                    .GainProcessor(gain.build()));
            }
            List<androidx.media3.common.Effect> compVideo =
                new ArrayList<androidx.media3.common.Effect>();
            List<androidx.media3.effect.TextureOverlay> overlays =
                new ArrayList<androidx.media3.effect
                    .TextureOverlay>();
            if (!s.title.isEmpty()) {
                overlays.add(new TextCanvasOverlay(s.title,
                    s.titleSize, s.titlePosition, null, 0));
            }
            if (cues != null && !cues.isEmpty()) {
                overlays.add(new TextCanvasOverlay(null,
                    s.subtitleSize, 0, cues, 0));
            }
            if (overlayUri != null) {
                Bitmap bitmap = decodeOverlayBitmap(act,
                    overlayUri);
                if (bitmap == null) {
                    throw new ExportException("The chosen "
                        + "picture could not be opened. Pick "
                        + "another picture, or remove it.");
                }
                float[] anchor = overlayAnchor(
                    s.overlayPosition);
                float scaleX = (float) (s.overlaySize / 100.0);
                double frameAspect = st.width > 0 && st.height > 0
                    ? st.width / (double) st.height : 16.0 / 9;
                if (s.outWidth > 0 && s.outHeight > 0) {
                    frameAspect = s.outWidth
                        / (double) s.outHeight;
                }
                float scaleY = (float) (scaleX
                    * (bitmap.getHeight()
                        / (double) Math.max(1, bitmap.getWidth()))
                    * frameAspect);
                androidx.media3.effect.StaticOverlaySettings
                    settings = new androidx.media3.effect
                        .StaticOverlaySettings.Builder()
                        .setBackgroundFrameAnchor(anchor[0],
                            anchor[1])
                        .setOverlayFrameAnchor(anchor[0],
                            anchor[1])
                        .setScale(scaleX,
                            Math.min(1f, scaleY))
                        .setAlphaScale(
                            (float) (s.overlayOpacity / 100.0))
                        .build();
                overlays.add(androidx.media3.effect.BitmapOverlay
                    .createStaticBitmapOverlay(bitmap, settings));
            }
            if (!overlays.isEmpty()) {
                compVideo.add(new androidx.media3.effect
                    .OverlayEffect(overlays));
            }
            return new androidx.media3.transformer
                .Composition.Builder(sequences)
                .setEffects(new androidx.media3.transformer
                    .Effects(compAudio, compVideo))
                .build();
        }

        private static float[] overlayAnchor(int position) {
            // 0 bottom right, 1 bottom left, 2 top right,
            // 3 top left, 4 centre. NDC -1..1.
            switch (position) {
                case 1: return new float[]{-0.92f, -0.92f};
                case 2: return new float[]{0.92f, 0.92f};
                case 3: return new float[]{-0.92f, 0.92f};
                case 4: return new float[]{0f, 0f};
                default: return new float[]{0.92f, -0.92f};
            }
        }

        private static Bitmap decodeOverlayBitmap(
                MainActivity act, Uri uri) {
            InputStream in = null;
            try {
                in = act.getContentResolver().openInputStream(uri);
                if (in == null) return null;
                BitmapFactory.Options bounds =
                    new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                BitmapFactory.decodeStream(in, null, bounds);
                in.close();
                int sample = 1;
                while (bounds.outWidth / sample > 1024
                        || bounds.outHeight / sample > 1024) {
                    sample *= 2;
                }
                in = act.getContentResolver().openInputStream(uri);
                BitmapFactory.Options options =
                    new BitmapFactory.Options();
                options.inSampleSize = sample;
                return BitmapFactory.decodeStream(in, null,
                    options);
            } catch (Exception e) {
                return null;
            } finally {
                if (in != null) {
                    try { in.close(); } catch (Exception ignored) {}
                }
            }
        }

        private static androidx.media3.transformer
                .EditedMediaItemSequence buildSoundSequence(
                TransformSound sound) {
            List<androidx.media3.transformer.EditedMediaItem>
                items = new ArrayList<androidx.media3
                    .transformer.EditedMediaItem>();
            List<androidx.media3.common.audio.AudioProcessor>
                processors =
                new ArrayList<androidx.media3.common.audio
                    .AudioProcessor>();
            if (Math.abs(sound.volume - 100) > 0.01) {
                processors.add(new androidx.media3.common.audio
                    .GainProcessor(new androidx.media3.common
                        .audio.DefaultGainProvider.Builder(
                            (float) (sound.volume / 100.0))
                        .build()));
            }
            androidx.media3.transformer.Effects effects =
                new androidx.media3.transformer.Effects(
                    processors,
                    new ArrayList<androidx.media3.common
                        .Effect>());
            int repeats = 1;
            long lastEndMs = 0;
            if (sound.repeat && sound.durationSec > 0
                    && sound.totalSec > sound.durationSec) {
                repeats = (int) Math.min(50, Math.ceil(
                    sound.totalSec / sound.durationSec));
                double lastLength = sound.totalSec
                    - (repeats - 1) * sound.durationSec;
                lastEndMs = Math.round(lastLength * 1000);
            } else if (sound.totalSec > 0
                    && sound.durationSec > sound.totalSec) {
                lastEndMs = Math.round(sound.totalSec * 1000);
            }
            for (int i = 0; i < repeats; i++) {
                androidx.media3.common.MediaItem.Builder media =
                    new androidx.media3.common.MediaItem.Builder()
                        .setUri(sound.uri);
                if (i == repeats - 1 && lastEndMs > 0) {
                    media.setClippingConfiguration(
                        new androidx.media3.common.MediaItem
                            .ClippingConfiguration.Builder()
                            .setStartPositionMs(0)
                            .setEndPositionMs(lastEndMs)
                            .build());
                }
                items.add(new androidx.media3.transformer
                    .EditedMediaItem.Builder(media.build())
                    .setRemoveVideo(true)
                    .setEffects(effects)
                    .build());
            }
            return new androidx.media3.transformer
                .EditedMediaItemSequence.Builder(items).build();
        }

        private static List<androidx.media3.common.Effect>
                buildItemVideoEffects(VideoSettings s,
                VideoState st) {
            List<androidx.media3.common.Effect> effects =
                new ArrayList<androidx.media3.common.Effect>();
            if (s.cropLeft > 0 || s.cropRight > 0
                    || s.cropTop > 0 || s.cropBottom > 0) {
                float left = (float) (-1 + 2 * s.cropLeft / 100);
                float right = (float) (1 - 2 * s.cropRight / 100);
                float bottom =
                    (float) (-1 + 2 * s.cropBottom / 100);
                float top = (float) (1 - 2 * s.cropTop / 100);
                effects.add(new androidx.media3.effect.Crop(
                    left, right, bottom, top));
            }
            if (s.rotation != 0 || s.flipH || s.flipV) {
                effects.add(new androidx.media3.effect
                    .ScaleAndRotateTransformation.Builder()
                    .setRotationDegrees(s.rotation)
                    .setScale(s.flipH ? -1f : 1f,
                        s.flipV ? -1f : 1f)
                    .build());
            }
            if (s.outWidth > 0 && s.outHeight > 0) {
                if (s.background == 1) {
                    // Blurred background with the whole
                    // picture over it, then exact size.
                    double inputAspect = st.width > 0
                            && st.height > 0
                        ? st.width / (double) st.height
                        : 16.0 / 9;
                    double targetAspect = s.outWidth
                        / (double) s.outHeight;
                    float scaleX = 1f;
                    float scaleY = 1f;
                    if (inputAspect > targetAspect) {
                        scaleY = (float) (targetAspect
                            / inputAspect);
                    } else {
                        scaleX = (float) (inputAspect
                            / targetAspect);
                    }
                    effects.add(new androidx.media3.effect
                        .GaussianBlurWithFrameOverlaid(8f,
                            scaleX, scaleY));
                    effects.add(androidx.media3.effect
                        .Presentation.createForWidthAndHeight(
                            s.outWidth, s.outHeight,
                            androidx.media3.effect.Presentation
                                .LAYOUT_STRETCH_TO_FIT));
                } else {
                    int layout = s.background == 2
                        ? androidx.media3.effect.Presentation
                            .LAYOUT_SCALE_TO_FIT_WITH_CROP
                        : s.background == 3
                            ? androidx.media3.effect.Presentation
                                .LAYOUT_STRETCH_TO_FIT
                            : androidx.media3.effect.Presentation
                                .LAYOUT_SCALE_TO_FIT;
                    effects.add(androidx.media3.effect
                        .Presentation.createForWidthAndHeight(
                            s.outWidth, s.outHeight, layout));
                }
            }
            // Colour filter presets, then numeric adjustments.
            switch (s.filter) {
                case 1:
                    effects.add(androidx.media3.effect.RgbFilter
                        .createGrayscaleFilter());
                    break;
                case 2:
                    effects.add(androidx.media3.effect.RgbFilter
                        .createInvertedFilter());
                    break;
                case 3: // sepia: warm, less colour
                    effects.add(new androidx.media3.effect
                        .RgbAdjustment.Builder()
                        .setRedScale(1.07f)
                        .setGreenScale(0.74f)
                        .setBlueScale(0.43f)
                        .build());
                    effects.add(new androidx.media3.effect
                        .HslAdjustment.Builder()
                        .adjustSaturation(-0.35f)
                        .build());
                    break;
                case 4: // vivid
                    effects.add(new androidx.media3.effect
                        .HslAdjustment.Builder()
                        .adjustSaturation(0.35f)
                        .build());
                    effects.add(new androidx.media3.effect
                        .Contrast(1.1f));
                    break;
                case 5: // warm
                    effects.add(new androidx.media3.effect
                        .RgbAdjustment.Builder()
                        .setRedScale(1.12f)
                        .setBlueScale(0.85f)
                        .build());
                    break;
                case 6: // cool
                    effects.add(new androidx.media3.effect
                        .RgbAdjustment.Builder()
                        .setRedScale(0.88f)
                        .setBlueScale(1.15f)
                        .build());
                    break;
                default:
                    break;
            }
            if (Math.abs(s.brightness) > 0.01) {
                effects.add(new androidx.media3.effect.Brightness(
                    (float) (s.brightness / 100.0)));
            }
            if (Math.abs(s.contrast - 100) > 0.01) {
                effects.add(new androidx.media3.effect.Contrast(
                    (float) (s.contrast / 100.0)));
            }
            if (Math.abs(s.saturation - 100) > 0.01
                    || Math.abs(s.hue) > 0.01) {
                effects.add(new androidx.media3.effect
                    .HslAdjustment.Builder()
                    .adjustSaturation(
                        (float) ((s.saturation - 100) / 100.0))
                    .adjustHue((float) s.hue)
                    .build());
            }
            if (s.blur) {
                effects.add(new androidx.media3.effect
                    .GaussianBlur(4f));
            }
            return effects;
        }

        /**
         * Light picture movement. The first frame timestamp is
         * the base, so progress is right whether timestamps
         * are item-local or composition time.
         */
        private static final class MovementEffect
                implements androidx.media3.effect
                    .GlMatrixTransformation {
            private final int movement;
            private final double percent;
            private final long durationUs;
            private long firstUs = -1;

            MovementEffect(int movement, double percent,
                    long durationUs) {
                this.movement = movement;
                this.percent = Math.max(0,
                    Math.min(50, percent));
                this.durationUs = Math.max(1, durationUs);
            }

            public float[] getGlMatrixArray(
                    long presentationTimeUs) {
                if (firstUs < 0) firstUs = presentationTimeUs;
                double progress = (presentationTimeUs - firstUs)
                    / (double) durationUs;
                if (progress < 0) progress = 0;
                if (progress > 1) progress = 1;
                double amount = percent / 100.0;
                double scale = 1.0 + amount;
                double tx = 0;
                double ty = 0;
                double degrees = 0;
                switch (movement) {
                    case JumboCore.MOVE_ZOOM_IN:
                        scale = 1.0 + amount * progress;
                        break;
                    case JumboCore.MOVE_ZOOM_OUT:
                        scale = 1.0 + amount * (1 - progress);
                        break;
                    case JumboCore.MOVE_PAN_LEFT:
                        tx = amount * (0.5 - progress);
                        break;
                    case JumboCore.MOVE_PAN_RIGHT:
                        tx = amount * (progress - 0.5);
                        break;
                    case JumboCore.MOVE_PAN_UP:
                        ty = amount * (progress - 0.5);
                        break;
                    case JumboCore.MOVE_PAN_DOWN:
                        ty = amount * (0.5 - progress);
                        break;
                    case JumboCore.MOVE_TURN:
                        degrees = percent * 0.15
                            * (progress - 0.5) * 2;
                        break;
                    default:
                        scale = 1.0;
                        break;
                }
                double rad = Math.toRadians(degrees);
                float cos = (float) (Math.cos(rad) * scale);
                float sin = (float) (Math.sin(rad) * scale);
                // Column-major 4x4.
                return new float[]{
                    cos, sin, 0f, 0f,
                    -sin, cos, 0f, 0f,
                    0f, 0f, 1f, 0f,
                    (float) tx, (float) ty, 0f, 1f};
            }
        }

        /**
         * Title or subtitle text drawn on a full-frame canvas,
         * so size and position are predictable at any video
         * size. Subtitle text follows the presentation time.
         */
        private static final class TextCanvasOverlay
                extends androidx.media3.effect.CanvasOverlay {
            private final String fixedText;
            private final int textSize;
            private final int position; // title positions
            private final List<Cue> cues;

            TextCanvasOverlay(String fixedText, int textSize,
                    int position, List<Cue> cues, int unused) {
                super(true);
                this.fixedText = fixedText;
                this.textSize = textSize;
                this.position = position;
                this.cues = cues;
            }

            public androidx.media3.common.OverlaySettings
                    getOverlaySettings(long presentationTimeUs) {
                return new androidx.media3.effect
                    .StaticOverlaySettings.Builder()
                    .setBackgroundFrameAnchor(0f, 0f)
                    .setOverlayFrameAnchor(0f, 0f)
                    .setScale(1f, 1f)
                    .setAlphaScale(1f)
                    .build();
            }

            public void onDraw(Canvas canvas,
                    long presentationTimeUs) {
                String text = fixedText;
                if (cues != null) {
                    text = "";
                    long atMs = presentationTimeUs / 1000;
                    for (Cue cue : cues) {
                        if (atMs >= cue.startMs
                                && atMs < cue.endMs) {
                            text = cue.text;
                            break;
                        }
                    }
                }
                if (text == null || text.isEmpty()) return;
                int width = canvas.getWidth();
                int height = canvas.getHeight();
                if (width <= 0 || height <= 0) return;
                float size = textSize * height / 720f;
                Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
                paint.setColor(Color.WHITE);
                paint.setTextSize(size);
                paint.setTextAlign(Paint.Align.CENTER);
                // Wrap to at most 3 lines inside 92% width.
                List<String> lines = new ArrayList<String>();
                for (String paragraph : text.split("\n")) {
                    String rest = paragraph.trim();
                    while (!rest.isEmpty()
                            && lines.size() < 3) {
                        int count = paint.breakText(rest, true,
                            width * 0.92f, null);
                        if (count <= 0) count = rest.length();
                        int cut = count;
                        if (count < rest.length()) {
                            int space = rest.lastIndexOf(' ',
                                count);
                            if (space > 0) cut = space;
                        }
                        lines.add(rest.substring(0, cut).trim());
                        rest = rest.substring(
                            Math.min(rest.length(), cut)).trim();
                    }
                }
                if (lines.isEmpty()) return;
                float lineHeight = size * 1.25f;
                float blockHeight = lineHeight * lines.size();
                float top;
                if (cues != null || position == 0) {
                    top = height - blockHeight - height * 0.05f;
                } else if (position == 1) {
                    top = height * 0.05f;
                } else if (position == 2) {
                    top = (height - blockHeight) / 2f;
                } else {
                    top = height - blockHeight - height * 0.05f;
                }
                float maxWidth = 0;
                for (String line : lines) {
                    maxWidth = Math.max(maxWidth,
                        paint.measureText(line));
                }
                float centreX = width / 2f;
                if (cues == null && position == 3) {
                    centreX = maxWidth / 2f + width * 0.04f;
                    paint.setTextAlign(Paint.Align.CENTER);
                } else if (cues == null && position == 4) {
                    centreX = width - maxWidth / 2f
                        - width * 0.04f;
                }
                Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
                bg.setColor(Color.argb(160, 0, 0, 0));
                float pad = size * 0.35f;
                canvas.drawRoundRect(
                    centreX - maxWidth / 2f - pad, top - pad,
                    centreX + maxWidth / 2f + pad,
                    top + blockHeight + pad,
                    pad, pad, bg);
                for (int i = 0; i < lines.size(); i++) {
                    canvas.drawText(lines.get(i), centreX,
                        top + lineHeight * i + size, paint);
                }
            }
        }
    }

}
