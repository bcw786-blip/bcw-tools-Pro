package __PACKAGE__;

import android.app.DatePickerDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.net.Uri;
import android.content.Intent;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.graphics.drawable.Icon;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.DatePicker;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;

/**
 * BCW Tools Pro native tools, phase 1 (simple tools): the tools list
 * plus Calculator, Tasbih Counter, Stopwatch, Password Generator, Age
 * Calculator, Zakat and Percent Calculator and Unit and Currency
 * Converter. Text tools live inside Notepad (NativeTools2).
 *
 * Labels and behaviour match the web tools in frontend/js/tools/*.js
 * exactly, so users hear the same words as before: every control is
 * one swipe stop with its full label, every result is announced and
 * also left on a status/result line, and state the web tools saved
 * (tasbih count/target) is saved in the same preference keys,
 * plus new keys for the tasbih session (goal, completed, phase).
 * Pure calculations live in ToolLogic; Notepad, Voice Recorder,
 * Permission Centre and Reader live in
 * NativeTools2, File Manager in FileManager, audio/video editors
 * in MediaEditors. All 15 tools are native; no tool opens WebView.
 */
public final class NativeTools {
    private NativeTools() {}

    /** Decimal number field (amounts, temperature, percent...). */
    static final int INPUT_DECIMAL = InputType.TYPE_CLASS_NUMBER
        | InputType.TYPE_NUMBER_FLAG_DECIMAL
        | InputType.TYPE_NUMBER_FLAG_SIGNED;

    private static int dp(MainActivity act, int value) {
        return Math.round(value
            * act.getResources().getDisplayMetrics().density);
    }

    // ---------- shared helpers (also used by NativeTools2) ----------

    /** Back button: returns to the previous screen. */
    public static void backButton(final Ui.Screen screen) {
        screen.button("Back", new Ui.Action() {
            public void run() { screen.act.navBack(); }
        });
    }

    /** Copy text to the clipboard and announce it on this screen. */
    public static void copyText(MainActivity act, String text,
            String announceMsg, Ui.Screen screen) {
        if (text == null || text.isEmpty()) {
            if (screen != null) screen.err("Nothing to copy.");
            else act.announceCurrent("Nothing to copy.");
            return;
        }
        ClipboardManager cm = (ClipboardManager)
            act.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("BCW", text));
        if (screen != null) screen.ok(announceMsg);
        else act.announceCurrent(announceMsg);
    }

    /** Share text through the Android share sheet. */
    public static void shareText(MainActivity act, String text, String title) {
        try {
            Intent intent = new Intent(Intent.ACTION_SEND);
            intent.setType("text/plain");
            if (title != null && !title.isEmpty()) {
                intent.putExtra(Intent.EXTRA_SUBJECT, title);
            }
            intent.putExtra(Intent.EXTRA_TEXT, text == null ? "" : text);
            act.startActivity(Intent.createChooser(intent,
                title == null || title.isEmpty() ? "Share" : title));
        } catch (Exception e) {
            act.announceCurrent("No app found to share with.");
        }
    }

    /**
     * Labelled spinner, one swipe stop: a bold label line, then the
     * spinner whose content description always speaks
     * "Label, selected value" together. The optional extra listener
     * is called after the label is updated (it also fires once for
     * the initial selection, so callers should ignore a selection
     * equal to their current value).
     */
    public static Spinner spinner(Ui.Screen screen, String label,
            String[] options) {
        return spinner(screen, label, options, null);
    }

    public static Spinner spinner(final Ui.Screen screen, final String label,
            String[] options,
            final AdapterView.OnItemSelectedListener extra) {
        MainActivity act = screen.act;
        TextView labelView = Ui.lineText(act, label);
        labelView.setTypeface(Typeface.DEFAULT_BOLD);
        labelView.setTextSize(16);
        screen.add(labelView, 18);
        final Spinner spinner = new Spinner(act);
        ArrayAdapter<String> adapter = new ArrayAdapter<String>(act,
            android.R.layout.simple_spinner_item, options);
        adapter.setDropDownViewResource(
            android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        spinner.setPrompt(label);
        spinner.setMinimumHeight(dp(act, 56));
        spinner.setSoundEffectsEnabled(true);
        spinner.setContentDescription(label + (options.length > 0
            ? ", " + options[0] : ""));
        spinner.setOnItemSelectedListener(
            new AdapterView.OnItemSelectedListener() {
                public void onItemSelected(AdapterView<?> parent, View view,
                        int position, long id) {
                    Object item = parent.getItemAtPosition(position);
                    spinner.setContentDescription(
                        label + ", " + (item == null ? "" : item.toString()));
                    if (extra != null) {
                        extra.onItemSelected(parent, view, position, id);
                    }
                }
                public void onNothingSelected(AdapterView<?> parent) {
                    spinner.setContentDescription(label);
                    if (extra != null) extra.onNothingSelected(parent);
                }
            });
        screen.add(spinner, 4);
        return spinner;
    }

    /** Field text, never null (not trimmed). */
    public static String textOf(EditText field) {
        if (field == null || field.getText() == null) return "";
        return field.getText().toString();
    }

    /**
     * Parse a number field. Commas and spaces are ignored so
     * "1,000" works. Throws IllegalArgumentException with a plain
     * message when the field is empty or not a number.
     */
    public static double parseNum(EditText field)
            throws IllegalArgumentException {
        String raw = textOf(field).trim()
            .replace(",", "").replace(" ", "");
        if (raw.isEmpty()) {
            throw new IllegalArgumentException("Enter a number.");
        }
        double value;
        try {
            value = Double.parseDouble(raw);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Enter a number.");
        }
        if (Double.isNaN(value) || Double.isInfinite(value)) {
            throw new IllegalArgumentException("Enter a number.");
        }
        return value;
    }

    /** Add one plain line to a dynamic box (history, laps, results). */
    private static void boxLine(MainActivity act, LinearLayout box,
            String text) {
        TextView tv = Ui.lineText(act, text);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(act, 6);
        box.addView(tv, p);
    }

    private static LinearLayout box(Ui.Screen screen) {
        LinearLayout box = new LinearLayout(screen.act);
        box.setOrientation(LinearLayout.VERTICAL);
        screen.add(box, 4);
        return box;
    }

    private static int prefInt(MainActivity act, String key, int fallback) {
        try {
            return Integer.parseInt(ApiClient.pref(act, key).trim());
        } catch (Exception e) {
            return fallback;
        }
    }

    // ---------- tools list: categories, search, icons ----------

    /**
     * Tool registry, built for growth (50-70 tools): add one row to
     * TOOLS with its category name and it appears in that category,
     * in All tools and in search automatically. Category counts are
     * counted from the rows, never written by hand. Icons are Android
     * system drawables, decorative only (Ui.button with icon): the
     * spoken label stays "Name. Description" in one swipe.
     */
    private interface Opener { void open(MainActivity act); }

    private static final class Category {
        final String name; final String description; final int icon;
        Category(String name, String description, int icon) {
            this.name = name; this.description = description;
            this.icon = icon;
        }
    }

    private static final class ToolEntry {
        final String id; final String name; final String description;
        final String category; final int icon; final Opener opener;
        ToolEntry(String id, String name, String description,
                String category, int icon, Opener opener) {
            this.id = id; this.name = name; this.description = description;
            this.category = category; this.icon = icon;
            this.opener = opener;
        }
        String label() { return name + ". " + description; }
    }

    private static Opener nativeTool(final Ui.Factory factory) {
        return new Opener() {
            public void open(MainActivity act) { act.navShow(factory); }
        };
    }
    private static Opener webTool(final String toolId) {
        return new Opener() {
            public void open(MainActivity act) { act.openWebTool(toolId); }
        };
    }

    private static final Category[] CATEGORIES = {
        new Category("Text and documents",
            "Read documents, write notes and work with text",
            android.R.drawable.ic_menu_edit),
        new Category("Files and media",
            "File manager, audio, video and voice recording",
            android.R.drawable.ic_menu_gallery),
        new Category("Calculator and converters",
            "Calculator, unit, currency, zakat and percent sums",
            android.R.drawable.ic_menu_sort_by_size),
        new Category("Daily and Islamic",
            "Tasbih counter, stopwatch and age calculator",
            android.R.drawable.ic_menu_today),
        new Category("Phone and messages",
            "BCW Phone calls, contacts, SIM messages and help",
            android.R.drawable.sym_call_outgoing),
        new Category("Device, security and permissions",
            "App permissions and strong passwords",
            android.R.drawable.ic_menu_preferences),
    };

    /** All tools, in the original Home order. */
    private static ToolEntry[] tools(final MainActivity act) {
        return new ToolEntry[] {
            new ToolEntry("tool:document-reader", "BCW Document Reader",
                "Read PDF, Word, Excel and text files page by page",
                "Text and documents", android.R.drawable.ic_menu_view,
                nativeTool(new Ui.Factory() {
                    public Ui.Screen create() { return DocReader.intro(act); }
                })),
            new ToolEntry("tool:cash-reader", "BCW Cash Reader",
                "Pakistani and Indian banknote value by camera, "
                    + "front or back side, counting mode, every "
                    + "value free",
                "Text and documents",
                android.R.drawable.ic_menu_camera,
                nativeTool(new Ui.Factory() {
                    public Ui.Screen create() {
                        return CashReader.intro(act);
                    }
                })),
            new ToolEntry("tool:notepad", "BCW Notepad",
                "Write assignments and large notes, text tools and export inside",
                "Text and documents", android.R.drawable.ic_menu_edit,
                nativeTool(new Ui.Factory() {
                    public Ui.Screen create() {
                        return NativeTools2.notepad(act);
                    }
                })),
            new ToolEntry("tool:file-manager", "BCW File Manager",
                "Browse this phone, open files and account files",
                "Files and media", android.R.drawable.ic_menu_myplaces,
                new Opener() {
                    public void open(MainActivity a) { FileManager.open(a); }
                }),
            new ToolEntry("tool:media-player", "BCW Player",
                "Audio, video and picture folders, playlists, "
                    + "Recent and Player Settings",
                "Files and media", android.R.drawable.ic_media_play,
                new Opener() {
                    public void open(MainActivity a) {
                        PlayerHome.open(a);
                    }
                }),
            new ToolEntry("tool:package-installer",
                "BCW Package Installer",
                "Install APK, XAPK, APKS and APKM app files "
                    + "from this phone",
                "Files and media",
                android.R.drawable.ic_menu_add,
                new Opener() {
                    public void open(MainActivity a) {
                        PackageInstaller.open(a);
                    }
                }),
            new ToolEntry("tool:calculator", "BCW Calculator",
                "Labelled calculator with history",
                "Calculator and converters",
                android.R.drawable.ic_menu_sort_by_size,
                nativeTool(new Ui.Factory() {
                    public Ui.Screen create() { return calculator(act); }
                })),
            // One Media Editor entry (owner order 2026-12-26):
            // picking a file opens the audio interface for
            // audio and the video interface for video. The
            // description keeps the old Audio Editor / Video
            // Editor words so search still finds it by them.
            // Feature state derives from the two old editor
            // keys (FeatureStates.MEDIA_EDITOR).
            new ToolEntry(FeatureStates.MEDIA_EDITOR, "BCW Jumbo Media Editor",
                "Record audio, record video, camera and selfie "
                    + "photo, and edit audio, video and pictures "
                    + "in one place, Audio Editor, Video Editor "
                    + "and Voice Recorder together: trim, cut, join, "
                    + "volume, speed, effects, convert and export",
                "Files and media", android.R.drawable.ic_menu_slideshow,
                nativeTool(new Ui.Factory() {
                    public Ui.Screen create() {
                        return MediaEditors.mediaEditor(act);
                    }
                })),
            new ToolEntry("tool:permission-centre", "BCW Permission Centre",
                "See and allow app permissions",
                "Device, security and permissions",
                android.R.drawable.ic_menu_preferences,
                nativeTool(new Ui.Factory() {
                    public Ui.Screen create() {
                        return NativeTools2.permissionCentre(act);
                    }
                })),
            new ToolEntry("tool:reader", "BCW Reader", "Read text aloud with voices",
                "Text and documents", android.R.drawable.ic_btn_speak_now,
                nativeTool(new Ui.Factory() {
                    public Ui.Screen create() {
                        return NativeTools2.reader(act);
                    }
                })),
            new ToolEntry("tool:tasbih-counter", "BCW Tasbih Counter",
                "Count one tasbih or a full session, with vibration",
                "Daily and Islamic", android.R.drawable.ic_menu_today,
                nativeTool(new Ui.Factory() {
                    public Ui.Screen create() { return tasbih(act); }
                })),
            new ToolEntry("tool:unit-currency-converter", "BCW Unit and Currency Converter",
                "Length, weight, temperature, currency",
                "Calculator and converters",
                android.R.drawable.ic_menu_directions,
                nativeTool(new Ui.Factory() {
                    public Ui.Screen create() { return converter(act); }
                })),
            new ToolEntry("tool:zakat-percent-calculator", "BCW Zakat and Percent Calculator",
                "Zakat 2.5 percent and percent sums",
                "Calculator and converters",
                android.R.drawable.ic_menu_agenda,
                nativeTool(new Ui.Factory() {
                    public Ui.Screen create() { return zakat(act); }
                })),
            new ToolEntry("tool:age-calculator", "BCW Age Calculator", "Age and next birthday",
                "Daily and Islamic", android.R.drawable.ic_menu_my_calendar,
                nativeTool(new Ui.Factory() {
                    public Ui.Screen create() { return age(act); }
                })),
            new ToolEntry("tool:password-generator", "BCW Password Generator",
                "Strong passwords on this device",
                "Device, security and permissions",
                android.R.drawable.ic_lock_idle_lock,
                nativeTool(new Ui.Factory() {
                    public Ui.Screen create() {
                        return passwordGenerator(act);
                    }
                })),
            new ToolEntry("tool:bcw-phone", "BCW Phone",
                "Calls, contacts and SIM messages in one place, "
                    + "with call announcer and recordings",
                "Phone and messages",
                android.R.drawable.sym_call_outgoing,
                new Opener() {
                    public void open(MainActivity a) {
                        BcwPhone.open(a, BcwPhone.TAB_RECENTS, "", "");
                    }
                }),
            new ToolEntry("tool:stopwatch", "BCW Stopwatch", "Timer with laps",
                "Daily and Islamic", android.R.drawable.ic_lock_idle_alarm,
                nativeTool(new Ui.Factory() {
                    public Ui.Screen create() { return stopwatch(act); }
                })),
            new ToolEntry(FeatureStates.BCW_MAP, "BCW Map",
                "Find places, saved places, where am I and spoken directions",
                "Phone and messages", android.R.drawable.ic_menu_mapmode,
                nativeTool(new Ui.Factory() {
                    public Ui.Screen create() { return BcwMap.screen(act); }
                })),
            new ToolEntry(FeatureStates.SCREEN_RECORDER, "BCW Screen Recorder",
                "Record screen with microphone or internal audio",
                "Files and media", android.R.drawable.ic_menu_slideshow,
                nativeTool(new Ui.Factory() {
                    public Ui.Screen create() { return BcwScreenRecorder.screen(act); }
                })),
            new ToolEntry(FeatureStates.APP_MANAGER, "BCW App Manager",
                "Installed and system apps, make and share APK files",
                "Device, security and permissions", android.R.drawable.ic_menu_manage,
                nativeTool(new Ui.Factory() {
                    public Ui.Screen create() { return BcwAppManager.screen(act); }
                })),
        };
    }

    /** Tools the user can see: hidden tools are left out completely. */
    private static ToolEntry[] visibleTools(MainActivity act) {
        ToolEntry[] all = tools(act);
        java.util.List<ToolEntry> out = new java.util.ArrayList<ToolEntry>();
        for (ToolEntry t : all) {
            if (!FeatureStates.isHidden(act, t.id)) out.add(t);
        }
        return out.toArray(new ToolEntry[0]);
    }

    /** Visible tool count for the Home label (hidden tools not counted). */
    public static int toolCount(MainActivity act) {
        return visibleTools(act).length;
    }

    private static int countIn(ToolEntry[] tools, String category) {
        int n = 0;
        for (ToolEntry t : tools) if (t.category.equals(category)) n++;
        return n;
    }

    private static void addToolButton(final Ui.Screen screen,
            LinearLayout box, final ToolEntry tool) {
        final boolean off = !FeatureStates.isOn(screen.act, tool.id);
        Ui.Action action = new Ui.Action() {
            public void run() {
                if (off) {
                    screen.info(FeatureStates.comingSoonNotice(tool.name));
                } else {
                    tool.opener.open(screen.act);
                }
            }
        };
        // Name only, one swipe (owner order 2026-12-24):
        // descriptions live in Help Centre, not on every
        // button. Search still matches descriptions.
        String label = off
            ? tool.name + ", coming soon" : tool.name;
        Button btn = Ui.compactListItem(screen.act, box == null
            ? screen.button(label, tool.icon, action)
            : screen.buttonIn(box, label, tool.icon, action));
        btn.setOnLongClickListener(new View.OnLongClickListener() {
            public boolean onLongClick(View v) {
                boolean now = toggleFavourite(screen.act, tool.id);
                screen.act.announceCurrent(tool.name + (now
                    ? " added to Favourite tools."
                    : " removed from Favourite tools."));
                return true;
            }
        });
    }

    /**
     * Tools home: search field first (type to filter every tool by
     * name, description or category), then All tools, then the
     * categories. Each category button is one swipe:
     * "Name, N tools. Description". Tapping opens that category's
     * tools, one swipe each; Back returns here.
     */
    /** Back button with the chosen language (tools list level only;
     *  inside each tool the labels stay English). */
    private static void langBackButton(final Ui.Screen screen) {
        screen.button(Lang.t(screen.act, "back"), new Ui.Action() {
            public void run() { screen.act.navBack(); }
        });
    }

    // ---------- Favourite tools ----------
    private static java.util.List<String> favouriteIds(Context ctx) {
        java.util.List<String> out = new java.util.ArrayList<String>();
        for (String id : ApiClient.pref(ctx, "bcw_favourite_tools")
                .split(",")) {
            String clean = id.trim();
            if (clean.isEmpty()) continue;
            // Audio Editor / Video Editor favourites from
            // before the one Media Editor entry (2026-12-26)
            // become the Media Editor favourite, once.
            // Live Studio lives on Home only (2026-12-26
            // duplicate removed); an old Tools favourite for
            // it is dropped, the Home entry remains.
            if (FeatureStates.LIVE_STUDIO.equals(clean)) continue;
            if (FeatureStates.AUDIO_EDITOR.equals(clean)
                    || FeatureStates.VIDEO_EDITOR.equals(clean)
                    || FeatureStates.LEGACY_MEDIA_EDITOR.equals(clean)
                    || "tool:voice-recorder".equals(clean)) {
                clean = FeatureStates.MEDIA_EDITOR;
            }
            if (!out.contains(clean)) out.add(clean);
        }
        return out;
    }
    public static int favouriteCount(MainActivity act) {
        int n = 0;
        for (ToolEntry t : visibleTools(act)) {
            if (favouriteIds(act).contains(t.id)) n++;
        }
        return n;
    }
    static boolean toggleFavourite(Context ctx, String id) {
        java.util.List<String> ids = favouriteIds(ctx);
        boolean now;
        if (ids.contains(id)) { ids.remove(id); now = false; }
        else { ids.add(id); now = true; }
        StringBuilder sb = new StringBuilder();
        for (String s : ids) {
            if (sb.length() > 0) sb.append(",");
            sb.append(s);
        }
        ApiClient.putPref(ctx, "bcw_favourite_tools", sb.toString());
        return now;
    }
    public static Ui.Screen favouriteScreen(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "Favourite tools");
        langBackButton(screen);
        java.util.List<String> ids = favouriteIds(act);
        int shown = 0;
        for (ToolEntry t : visibleTools(act)) {
            if (ids.contains(t.id)) { addToolButton(screen, null, t); shown++; }
        }
        if (shown == 0) {
            screen.line("No favourite tools yet. Open Manage "
                + "favourite tools and tick the tools you use most.");
        }
        screen.button("Manage favourite tools", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return manageFavouritesScreen(act);
                    }
                });
            }
        });
        screen.button("Add tool shortcut to Home screen",
            new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return shortcutScreen(act);
                    }
                });
            }
        });
        langBackButton(screen);
        return screen;
    }
    private static Ui.Screen manageFavouritesScreen(
            final MainActivity act) {
        final Ui.Screen screen =
            new Ui.Screen(act, "Manage favourite tools");
        screen.hint("Tick a tool to keep it in Favourite tools "
            + "on Home. Untick to remove it.");
        langBackButton(screen);
        for (final ToolEntry t : visibleTools(act)) {
            final CheckBox box = screen.check(t.name,
                favouriteIds(act).contains(t.id));
            box.setOnCheckedChangeListener(
                new android.widget.CompoundButton
                    .OnCheckedChangeListener() {
                public void onCheckedChanged(
                        android.widget.CompoundButton v,
                        boolean checked) {
                    if (checked != favouriteIds(act).contains(t.id)) {
                        toggleFavourite(act, t.id);
                    }
                    act.announceCurrent(t.name + (checked
                        ? " added to Favourite tools."
                        : " removed from Favourite tools."));
                }
            });
        }
        langBackButton(screen);
        return screen;
    }

    // ---------- Home screen shortcuts (offline tools) ----------
    public static void addPinnedShortcut(MainActivity act, String id,
            String label, int iconRes, Intent intent) {
        try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            if (Build.VERSION.SDK_INT >= 26) {
                ShortcutManager sm = (ShortcutManager)
                    act.getSystemService(Context.SHORTCUT_SERVICE);
                if (sm != null && sm.isRequestPinShortcutSupported()) {
                    ShortcutInfo info = new ShortcutInfo.Builder(act, id)
                        .setShortLabel(label)
                        .setLongLabel(label)
                        .setIcon(Icon.createWithResource(act, iconRes))
                        .setIntent(intent)
                        .build();
                    if (sm.requestPinShortcut(info, null)) {
                        act.announceCurrent("Shortcut requested. "
                            + "Your phone may ask you to confirm "
                            + "adding " + label
                            + " to the Home screen.");
                        return;
                    }
                }
            }
            Intent legacy = new Intent(
                "com.android.launcher.action.INSTALL_SHORTCUT");
            legacy.putExtra(Intent.EXTRA_SHORTCUT_NAME, label);
            legacy.putExtra(Intent.EXTRA_SHORTCUT_INTENT, intent);
            legacy.putExtra("duplicate", false);
            act.sendBroadcast(legacy);
            act.announceCurrent(label
                + " shortcut added to the Home screen.");
        } catch (Exception e) {
            act.announceCurrent("This phone did not allow adding "
                + "the shortcut. You can add it from the phone "
                + "Home screen widgets and shortcuts list.");
        }
    }
    private static Ui.Screen shortcutScreen(final MainActivity act) {
        final Ui.Screen screen =
            new Ui.Screen(act, "Add tool shortcut to Home screen");
        langBackButton(screen);
        for (final ToolEntry t : visibleTools(act)) {
            Ui.compactListItem(act, screen.button(
                "Add shortcut: " + t.name, t.icon,
                new Ui.Action() {
                public void run() {
                    if ("tool:bcw-phone".equals(t.id)) {
                        BcwPhone.addHomeShortcut(act);
                        return;
                    }
                    Intent intent = new Intent(act,
                        MainActivity.class);
                    intent.setAction(Intent.ACTION_VIEW);
                    intent.putExtra(BcwNotifications.EXTRA_SECTION,
                        "tool:" + t.id);
                    addPinnedShortcut(act, "bcw-" + t.id, t.name,
                        t.icon, intent);
                }
            }));
        }
        langBackButton(screen);
        return screen;
    }
    public static boolean openToolById(MainActivity act, String id) {
        // Home-screen shortcuts made for the old Audio Editor
        // / Video Editor entries open the Media Editor now.
        if (FeatureStates.AUDIO_EDITOR.equals(id)
                || FeatureStates.VIDEO_EDITOR.equals(id)
                || FeatureStates.LEGACY_MEDIA_EDITOR.equals(id)
                || "tool:voice-recorder".equals(id)) {
            id = FeatureStates.MEDIA_EDITOR;
        }
        // Old Live Studio Tools shortcut opens the one Home
        // Live Studio entry.
        if (FeatureStates.LIVE_STUDIO.equals(id)) {
            if (!FeatureStates.isOn(act, id)) return false;
            act.navShow(new Ui.Factory() {
                public Ui.Screen create() {
                    return LiveStudio.screen(act);
                }
            });
            return true;
        }
        for (ToolEntry t : visibleTools(act)) {
            if (t.id.equals(id)) {
                if (!FeatureStates.isOn(act, t.id)) return false;
                t.opener.open(act);
                return true;
            }
        }
        return false;
    }

    public static Ui.Screen list(final MainActivity act) {
        final ToolEntry[] all = visibleTools(act);
        final Ui.Screen screen =
            new Ui.Screen(act, Lang.t(act, "tools"));
        final String toolsSig = FeatureStates.signature(act);
        FeatureStates.refresh(act, new Runnable() {
            public void run() {
                if (!act.isCurrent(screen)) return;
                if (FeatureStates.signature(act)
                        .equals(toolsSig)) return;
                act.replaceCurrentPreservingFocus(list(act));
            }
        });
        langBackButton(screen);

        final EditText search = screen.field(
            Lang.t(act, "searchTools"), Ui.INPUT_TEXT,
            Lang.t(act, "searchToolsHint"));
        final LinearLayout results = new LinearLayout(act);
        results.setOrientation(LinearLayout.VERTICAL);
        screen.add(results, 4);
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b,
                    int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) {}
            public void afterTextChanged(Editable s) {
                String query = s == null ? ""
                    : s.toString().trim().toLowerCase(Locale.ENGLISH);
                results.removeAllViews();
                if (query.isEmpty()) return;
                int found = 0;
                for (ToolEntry t : all) {
                    String hay = (t.name + " " + t.description + " "
                        + t.category).toLowerCase(Locale.ENGLISH);
                    if (hay.contains(query)) found++;
                }
                TextView countLine = Ui.lineText(act, found == 0
                    ? Lang.fmt(act, "noToolMatches", query)
                    : Lang.t(act, "searchResults") + ", "
                        + Lang.totalTools(act, found));
                LinearLayout.LayoutParams p =
                    new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
                p.topMargin = dp(act, 10);
                results.addView(countLine, p);
                for (final ToolEntry t : all) {
                    String hay = (t.name + " " + t.description + " "
                        + t.category).toLowerCase(Locale.ENGLISH);
                    if (hay.contains(query)) {
                        addToolButton(screen, results, t);
                    }
                }
            }
        });

        // No Favourite tools button here (owner order
        // 2026-12-24): it lives on Home only, not duplicated
        // inside Tools. Favourites themselves are unchanged.
        Ui.compactListItem(act, screen.button(
            "Add tool shortcut to Home screen",
            new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return shortcutScreen(act);
                    }
                });
            }
        }));
        screen.subheadingStop(Lang.t(act, "categories"))
            .setLayoutParams(Ui.matchWrapParams(act, 12));
        Ui.compactListItem(act, screen.button(
            Lang.t(act, "allTools") + ", "
                + Lang.totalTools(act, all.length),
            android.R.drawable.ic_menu_search, new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return categoryScreen(act, null);
                        }
                    });
                }
            }));
        for (final Category cat : CATEGORIES) {
            int n = countIn(all, cat.name);
            if (n == 0) continue;
            Ui.compactListItem(act, screen.button(
                Lang.categoryName(act, cat.name) + ", "
                    + Lang.countTools(act, n),
                cat.icon, new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return categoryScreen(act, cat);
                            }
                        });
                    }
                }));
        }
        langBackButton(screen);
        return screen;
    }

    /** One category's tools (cat == null means All tools). */
    private static Ui.Screen categoryScreen(final MainActivity act,
            Category cat) {
        ToolEntry[] all = visibleTools(act);
        String title = cat == null ? Lang.t(act, "allTools")
            : Lang.categoryName(act, cat.name);
        int n = cat == null ? all.length : countIn(all, cat.name);
        final Ui.Screen screen = new Ui.Screen(act, title);
        langBackButton(screen);
        for (ToolEntry t : all) {
            if (cat == null || t.category.equals(cat.name)) {
                addToolButton(screen, null, t);
            }
        }
        langBackButton(screen);
        return screen;
    }

    // ---------- Calculator ----------

    /**
     * Fully labelled calculator, keys in the web order. The display
     * line speaks the current expression, history lines stay below,
     * and the last expression + history are remembered in prefs.
     */
    public static Ui.Screen calculator(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "Calculator");
        backButton(screen);

        final String[] expr = { ApiClient.pref(act, "bcw_calc_expr") };
        final List<String> history = new ArrayList<String>();
        String savedHistory = ApiClient.pref(act, "bcw_calc_history");
        if (!savedHistory.isEmpty()) {
            for (String entry : savedHistory.split("\n")) {
                if (!entry.trim().isEmpty()) history.add(entry);
            }
        }

        final TextView display = screen.line(
            expr[0].isEmpty() ? "0" : expr[0]);
        display.setTextSize(28);
        display.setTypeface(Typeface.DEFAULT_BOLD);
        screen.placeStatus();

        final LinearLayout historyBox = new LinearLayout(act);
        historyBox.setOrientation(LinearLayout.VERTICAL);

        final Runnable show = new Runnable() {
            public void run() {
                display.setText(expr[0].isEmpty() ? "0" : expr[0]);
                ApiClient.putPref(act, "bcw_calc_expr", expr[0]);
            }
        };
        final Runnable showHistory = new Runnable() {
            public void run() {
                historyBox.removeAllViews();
                if (history.isEmpty()) {
                    boxLine(act, historyBox, "No calculations yet.");
                } else {
                    boxLine(act, historyBox, "History, " + history.size());
                    for (int i = 0; i < history.size() && i < 20; i++) {
                        boxLine(act, historyBox, history.get(i));
                    }
                }
                StringBuilder sb = new StringBuilder();
                for (String entry : history) {
                    if (sb.length() > 0) sb.append('\n');
                    sb.append(entry);
                }
                ApiClient.putPref(act, "bcw_calc_history", sb.toString());
            }
        };

        // Keys: label, what it types (null = special), spoken name.
        final String[][] keys = {
            { "Clear all", null, "Cleared" },
            { "Backspace", null, null },
            { "Open bracket", "(", "Open bracket" },
            { "Close bracket", ")", "Close bracket" },
            { "7", "7", "7" }, { "8", "8", "8" }, { "9", "9", "9" },
            { "Divide", "/", "Divide" },
            { "4", "4", "4" }, { "5", "5", "5" }, { "6", "6", "6" },
            { "Multiply", "*", "Multiply" },
            { "1", "1", "1" }, { "2", "2", "2" }, { "3", "3", "3" },
            { "Minus", "-", "Minus" },
            { "0", "0", "0" },
            { "Decimal point", ".", "Decimal point" },
            { "Percent, remainder", "%", "Percent" },
            { "Plus", "+", "Plus" },
            { "Square root", null, "Square root" },
            { "Square", null, "Square" },
            { "Plus or minus, change sign", null, "Change sign" },
            { "Equals", null, null },
        };
        for (final String[] key : keys) {
            screen.button(key[0], new Ui.Action() {
                public void run() {
                    String label = key[0];
                    if (key[1] != null) {
                        expr[0] += key[1];
                        show.run();
                        screen.announce(key[2]);
                    } else if (label.equals("Clear all")) {
                        expr[0] = "";
                        show.run();
                        screen.announce("Cleared");
                    } else if (label.equals("Backspace")) {
                        if (!expr[0].isEmpty()) {
                            expr[0] = expr[0].substring(0,
                                expr[0].length() - 1);
                        }
                        show.run();
                        screen.announce(expr[0].isEmpty() ? "0" : expr[0]);
                    } else if (label.equals("Equals")) {
                        if (expr[0].isEmpty()) {
                            screen.err("Enter a calculation first.");
                            return;
                        }
                        try {
                            double result = ToolLogic.evaluate(expr[0]);
                            String resultText = ToolLogic.fmt(result);
                            history.add(0, expr[0] + " = " + resultText);
                            while (history.size() > 20) {
                                history.remove(history.size() - 1);
                            }
                            showHistory.run();
                            screen.ok(expr[0] + " equals " + resultText);
                            expr[0] = resultText;
                            show.run();
                        } catch (IllegalArgumentException e) {
                            screen.err(e.getMessage());
                        }
                    } else {
                        // Square root / Square / Change sign.
                        try {
                            double value = ToolLogic.evaluate(
                                expr[0].isEmpty() ? "0" : expr[0]);
                            double result;
                            if (label.equals("Square root")) {
                                result = Math.sqrt(value);
                            } else if (label.equals("Square")) {
                                result = value * value;
                            } else {
                                result = -value;
                            }
                            if (Double.isNaN(result)
                                    || Double.isInfinite(result)) {
                                throw new IllegalArgumentException(
                                    "Result is not a number");
                            }
                            screen.ok(key[2] + " of " + ToolLogic.fmt(value)
                                + " equals " + ToolLogic.fmt(result));
                            expr[0] = ToolLogic.fmt(result);
                            show.run();
                        } catch (IllegalArgumentException e) {
                            screen.err(e.getMessage());
                        }
                    }
                }
            });
        }

        screen.subheading("History");
        screen.add(historyBox, 4);
        showHistory.run();
        screen.button("Clear history", new Ui.Action() {
            public void run() {
                history.clear();
                showHistory.run();
                screen.ok("History cleared");
            }
        });
        return screen;
    }

    // ---------- Tasbih Counter ----------

    private static void vibrate(MainActivity act, long[] pattern) {
        try {
            Vibrator vibrator = (Vibrator)
                act.getSystemService(Context.VIBRATOR_SERVICE);
            if (vibrator == null || !vibrator.hasVibrator()) return;
            if (Build.VERSION.SDK_INT >= 26) {
                vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1));
            } else {
                vibrator.vibrate(pattern, -1);
            }
        } catch (Exception ignored) {
            // Vibration is a bonus; never break counting for it.
        }
    }

    /**
     * Counter with a set count in one tasbih and a set number of
     * tasbih to complete in the session (owner requirement
     * 2026-12-18). Counting stops exactly at the set count and never
     * runs past it: completing a tasbih announces "1 tasbih
     * completed" (the completed number), and the user then starts
     * the next tasbih with its own button or stops there. When the
     * chosen number of tasbih is done, the session completion is
     * announced. All state changes and spoken labels live in
     * ToolLogic.Tasbih (unit-tested); this screen renders them,
     * announces through the status line (screen.ok/info, which call
     * announceForAccessibility), vibrates like the old counter, and
     * saves state in the old bcw_tasbih_count / bcw_tasbih_target
     * keys plus bcw_tasbih_goal / bcw_tasbih_done / bcw_tasbih_phase.
     * No sound of our own is added, matching the app pattern: the
     * screen reader's own click sound plus vibration.
     */
    public static Ui.Screen tasbih(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "Tasbih Counter");
        backButton(screen);

        final boolean hasNewState = !ApiClient.pref(act,
            "bcw_tasbih_phase").trim().isEmpty();
        final ToolLogic.Tasbih state = ToolLogic.Tasbih.restore(
            prefInt(act, "bcw_tasbih_count", 0),
            prefInt(act, "bcw_tasbih_target", 33),
            prefInt(act, "bcw_tasbih_goal", 1),
            prefInt(act, "bcw_tasbih_done", 0),
            prefInt(act, "bcw_tasbih_phase", ToolLogic.Tasbih.COUNTING),
            hasNewState);

        final Runnable save = new Runnable() {
            public void run() {
                ApiClient.putPref(act, "bcw_tasbih_count",
                    String.valueOf(state.count));
                ApiClient.putPref(act, "bcw_tasbih_target",
                    String.valueOf(state.target));
                ApiClient.putPref(act, "bcw_tasbih_goal",
                    String.valueOf(state.goal));
                ApiClient.putPref(act, "bcw_tasbih_done",
                    String.valueOf(state.done));
                ApiClient.putPref(act, "bcw_tasbih_phase",
                    String.valueOf(state.phase));
            }
        };
        save.run(); // persist migration / repaired state at once

        final TextView display = screen.line(state.displayLine());
        display.setTextSize(28);
        display.setTypeface(Typeface.DEFAULT_BOLD);
        final TextView sessionLine = screen.line(state.sessionLine());
        screen.hint("Set the count in one tasbih and how many tasbih"
            + " to complete. Counting stops at the set count.");
        screen.placeStatus();

        final Button[] countBtn = new Button[1];
        final Button[] nextBtn = new Button[1];
        final Button[] sessionBtn = new Button[1];
        final Button[] resetBtn = new Button[1];
        final Runnable show = new Runnable() {
            public void run() {
                display.setText(state.displayLine());
                sessionLine.setText(state.sessionLine());
                if (countBtn[0] != null) {
                    countBtn[0].setText(state.countButtonLabel());
                }
                if (nextBtn[0] != null) {
                    nextBtn[0].setText(state.nextButtonLabel());
                }
                if (sessionBtn[0] != null) {
                    sessionBtn[0].setText(state.sessionButtonLabel());
                }
                if (resetBtn[0] != null) {
                    resetBtn[0].setText(state.resetCurrentLabel());
                }
            }
        };

        countBtn[0] = screen.button(state.countButtonLabel(),
            new Ui.Action() {
                public void run() {
                    int event = state.tap();
                    save.run();
                    show.run();
                    if (event == ToolLogic.Tasbih.ROUND_COMPLETED) {
                        screen.ok(state.completionMessage());
                        vibrate(act, new long[] { 0, 200, 100, 200 });
                    } else if (event
                            == ToolLogic.Tasbih.SESSION_COMPLETED) {
                        screen.ok(state.completionMessage());
                        vibrate(act,
                            new long[] { 0, 200, 100, 200, 100, 400 });
                    } else if (event == ToolLogic.Tasbih.MILESTONE) {
                        screen.info(state.count + " of " + state.target
                            + ", tasbih " + state.currentRound()
                            + " of " + state.goal + ".");
                        vibrate(act, new long[] { 0, 40 });
                    } else if (event == ToolLogic.Tasbih.BLOCKED) {
                        // Counting is stopped at the set count; say so
                        // again instead of counting past it.
                        screen.info(state.blockedMessage());
                        vibrate(act, new long[] { 0, 40, 60, 40 });
                    }
                }
            });

        nextBtn[0] = screen.button(state.nextButtonLabel(),
            new Ui.Action() {
                public void run() {
                    if (state.startNext()) {
                        save.run();
                        show.run();
                        screen.ok("Tasbih " + state.currentRound()
                            + " of " + state.goal + " started. Count 0"
                            + " of " + state.target + ".");
                    } else {
                        screen.info(state.nextButtonLabel());
                    }
                }
            });

        sessionBtn[0] = screen.button(state.sessionButtonLabel(),
            new Ui.Action() {
                public void run() {
                    int phaseBefore = state.phase;
                    int completed = state.stopOrResetSession();
                    save.run();
                    show.run();
                    if (phaseBefore == ToolLogic.Tasbih.ROUND_DONE) {
                        screen.ok("Stopped here. " + completed
                            + " tasbih completed. Session reset and"
                            + " ready to start again.");
                    } else if (phaseBefore
                            == ToolLogic.Tasbih.SESSION_DONE) {
                        screen.ok("New session started. Tasbih 1 of "
                            + state.goal + ", count 0 of "
                            + state.target + ".");
                    } else {
                        screen.ok("Session reset. Tasbih 1 of "
                            + state.goal + ", count 0 of "
                            + state.target + ".");
                    }
                }
            });

        // Settings. Presets are the old target choices plus session
        // sizes; a saved custom value is included first so each
        // spinner always speaks the real current setting. After a
        // custom value is set, its spinner is rebuilt so it speaks
        // the new value too (the old screen left it stale).
        final int[] targetPresets = { 33, 99, 100, 500, 1000 };
        final int[] goalPresets = { 1, 3, 5, 10, 33, 100 };
        final Spinner[] targetSpinner = new Spinner[1];
        final Spinner[] goalSpinner = new Spinner[1];
        final List<String> targetOptions = new ArrayList<String>();
        final List<String> goalOptions = new ArrayList<String>();

        final Runnable refreshTargetSpinner = new Runnable() {
            public void run() {
                if (targetSpinner[0] == null) return;
                targetOptions.clear();
                targetOptions.addAll(tasbihOptions(state.target,
                    targetPresets));
                refreshTasbihSpinner(act, targetSpinner[0],
                    "Count in one tasbih", targetOptions,
                    state.target);
            }
        };
        final Runnable refreshGoalSpinner = new Runnable() {
            public void run() {
                if (goalSpinner[0] == null) return;
                goalOptions.clear();
                goalOptions.addAll(tasbihOptions(state.goal,
                    goalPresets));
                refreshTasbihSpinner(act, goalSpinner[0],
                    "Number of tasbih in the session", goalOptions,
                    state.goal);
            }
        };

        targetOptions.addAll(tasbihOptions(state.target,
            targetPresets));
        targetSpinner[0] = spinner(screen, "Count in one tasbih",
            targetOptions.toArray(new String[targetOptions.size()]),
            new AdapterView.OnItemSelectedListener() {
                public void onItemSelected(AdapterView<?> parent,
                        View view, int position, long id) {
                    int chosen = tasbihChosen(parent, position);
                    if (chosen < 1 || chosen == state.target) return;
                    int event = state.setTarget(chosen);
                    save.run();
                    show.run();
                    announceTasbihTarget(act, screen, state, event);
                }
                public void onNothingSelected(AdapterView<?> parent) {}
            });
        targetSpinner[0].setSelection(targetOptions.indexOf(
            String.valueOf(state.target)));

        final EditText customTarget = screen.field(
            "Custom count in one tasbih", Ui.INPUT_NUMBER);
        screen.button("Set custom count in one tasbih",
            new Ui.Action() {
                public void run() {
                    int value = tasbihFieldValue(customTarget);
                    if (value < 1
                            || value > ToolLogic.Tasbih.MAX_TARGET) {
                        screen.err("Enter a count in one tasbih from 1"
                            + " to " + ToolLogic.Tasbih.MAX_TARGET
                            + ".");
                        return;
                    }
                    int event = state.setTarget(value);
                    save.run();
                    show.run();
                    refreshTargetSpinner.run();
                    announceTasbihTarget(act, screen, state, event);
                }
            });

        goalOptions.addAll(tasbihOptions(state.goal, goalPresets));
        goalSpinner[0] = spinner(screen,
            "Number of tasbih in the session",
            goalOptions.toArray(new String[goalOptions.size()]),
            new AdapterView.OnItemSelectedListener() {
                public void onItemSelected(AdapterView<?> parent,
                        View view, int position, long id) {
                    int chosen = tasbihChosen(parent, position);
                    if (chosen < 1 || chosen == state.goal) return;
                    int event = state.setGoal(chosen);
                    if (event == ToolLogic.Tasbih.REFUSED) {
                        // Put the spinner back on the real setting.
                        goalSpinner[0].setSelection(
                            goalOptions.indexOf(
                                String.valueOf(state.goal)));
                        announceTasbihGoalRefused(screen, state);
                        return;
                    }
                    save.run();
                    show.run();
                    announceTasbihGoal(act, screen, state, event);
                }
                public void onNothingSelected(AdapterView<?> parent) {}
            });
        goalSpinner[0].setSelection(goalOptions.indexOf(
            String.valueOf(state.goal)));

        final EditText customGoal = screen.field(
            "Custom number of tasbih", Ui.INPUT_NUMBER);
        screen.button("Set custom number of tasbih", new Ui.Action() {
            public void run() {
                int value = tasbihFieldValue(customGoal);
                if (value < 1 || value > ToolLogic.Tasbih.MAX_GOAL) {
                    screen.err("Enter a number of tasbih from 1 to "
                        + ToolLogic.Tasbih.MAX_GOAL + ".");
                    return;
                }
                int event = state.setGoal(value);
                if (event == ToolLogic.Tasbih.REFUSED) {
                    announceTasbihGoalRefused(screen, state);
                    return;
                }
                save.run();
                show.run();
                refreshGoalSpinner.run();
                announceTasbihGoal(act, screen, state, event);
            }
        });

        resetBtn[0] = screen.button(state.resetCurrentLabel(),
            new Ui.Action() {
                public void run() {
                    if (state.resetCurrent()) {
                        save.run();
                        show.run();
                        screen.ok("Current tasbih count reset to zero."
                            + " Tasbih " + state.currentRound()
                            + " of " + state.goal + ".");
                    } else {
                        screen.info(state.resetCurrentLabel());
                    }
                }
            });
        show.run();
        return screen;
    }

    /** Spinner options: current value first when it is not a preset. */
    private static List<String> tasbihOptions(int current,
            int[] presets) {
        List<String> options = new ArrayList<String>();
        boolean known = false;
        for (int preset : presets) if (preset == current) known = true;
        if (!known) options.add(String.valueOf(current));
        for (int preset : presets) options.add(String.valueOf(preset));
        return options;
    }

    /** Rebuild a tasbih spinner so it speaks the current setting. */
    private static void refreshTasbihSpinner(MainActivity act,
            Spinner spinner, String label, List<String> options,
            int current) {
        ArrayAdapter<String> adapter = new ArrayAdapter<String>(act,
            android.R.layout.simple_spinner_item,
            options.toArray(new String[options.size()]));
        adapter.setDropDownViewResource(
            android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        spinner.setSelection(options.indexOf(String.valueOf(current)));
        spinner.setContentDescription(label + ", " + current);
    }

    private static int tasbihChosen(AdapterView<?> parent,
            int position) {
        try {
            return Integer.parseInt(String.valueOf(
                parent.getItemAtPosition(position)));
        } catch (Exception e) {
            return -1;
        }
    }

    private static int tasbihFieldValue(EditText field) {
        try {
            return Integer.parseInt(textOf(field).trim());
        } catch (Exception e) {
            return 0;
        }
    }

    /** Announce a count-in-one-tasbih change, in phase words. */
    private static void announceTasbihTarget(MainActivity act,
            Ui.Screen screen, ToolLogic.Tasbih state, int event) {
        if (event == ToolLogic.Tasbih.ROUND_COMPLETED
                || event == ToolLogic.Tasbih.SESSION_COMPLETED) {
            screen.ok("Count in one tasbih set to " + state.target
                + ". " + state.completionMessage());
            vibrate(act, event == ToolLogic.Tasbih.SESSION_COMPLETED
                ? new long[] { 0, 200, 100, 200, 100, 400 }
                : new long[] { 0, 200, 100, 200 });
        } else if (state.phase == ToolLogic.Tasbih.ROUND_DONE) {
            screen.ok("Count in one tasbih set to " + state.target
                + " for the next tasbih. " + state.done
                + " tasbih completed.");
        } else if (state.phase == ToolLogic.Tasbih.SESSION_DONE) {
            screen.ok("Count in one tasbih set to " + state.target
                + " for the next session. Session completed.");
        } else {
            screen.ok("Count in one tasbih set to " + state.target
                + ". Count " + state.count + " of " + state.target
                + ", tasbih " + state.currentRound() + " of "
                + state.goal + ".");
        }
    }

    /** Announce a number-of-tasbih change, in phase words. */
    private static void announceTasbihGoal(MainActivity act,
            Ui.Screen screen, ToolLogic.Tasbih state, int event) {
        String set = "Number of tasbih in the session set to "
            + state.goal + ". ";
        if (event == ToolLogic.Tasbih.SESSION_COMPLETED) {
            screen.ok(set + state.completionMessage());
            vibrate(act, new long[] { 0, 200, 100, 200, 100, 400 });
        } else if (event == ToolLogic.Tasbih.REOPENED) {
            screen.ok(set + "Session opened again. Completed "
                + state.done + " of " + state.goal
                + " tasbih. Start the next tasbih, or stop here.");
        } else if (state.phase == ToolLogic.Tasbih.ROUND_DONE) {
            screen.ok(set + "Completed " + state.done + " of "
                + state.goal + " tasbih. Start the next tasbih, or"
                + " stop here.");
        } else {
            screen.ok(set + "Tasbih " + state.currentRound()
                + " of " + state.goal + ", count " + state.count
                + " of " + state.target + ".");
        }
    }

    private static void announceTasbihGoalRefused(Ui.Screen screen,
            ToolLogic.Tasbih state) {
        screen.err("You have already completed " + state.done
            + " tasbih and are counting tasbih "
            + state.currentRound() + ". Set the number of tasbih to "
            + state.currentRound() + " or more, or reset the whole"
            + " session first.");
    }

    // ---------- Stopwatch ----------

    /**
     * Start/pause/resume/lap/reset. The display text updates while
     * running but is never announced per tick; time is announced on
     * lap, pause and reset only, like the web tool.
     */
    public static Ui.Screen stopwatch(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "Stopwatch");
        backButton(screen);

        final TextView display = screen.line(
            "Stopwatch, " + ToolLogic.spokenTime(0));
        display.setTextSize(28);
        display.setTypeface(Typeface.DEFAULT_BOLD);
        screen.placeStatus();

        final long[] startedAt = { 0 };
        final long[] elapsedBefore = { 0 };
        final boolean[] running = { false };
        final List<Long> laps = new ArrayList<Long>();
        final Handler handler = new Handler(Looper.getMainLooper());
        final LinearLayout lapsBox = new LinearLayout(act);
        lapsBox.setOrientation(LinearLayout.VERTICAL);

        final Runnable[] tick = new Runnable[1];
        final Runnable show = new Runnable() {
            public void run() {
                long elapsed = elapsedBefore[0] + (running[0]
                    ? SystemClock.elapsedRealtime() - startedAt[0] : 0);
                String text = "Stopwatch, " + ToolLogic.spokenTime(elapsed);
                if (!text.equals(display.getText().toString())) {
                    display.setText(text);
                }
            }
        };
        tick[0] = new Runnable() {
            public void run() {
                if (!running[0]) return;
                show.run();
                handler.postDelayed(tick[0], 100);
            }
        };
        final Runnable showLaps = new Runnable() {
            public void run() {
                lapsBox.removeAllViews();
                if (laps.isEmpty()) {
                    boxLine(act, lapsBox, "No laps yet.");
                } else {
                    boxLine(act, lapsBox, "Laps, " + laps.size());
                    for (int i = 0; i < laps.size(); i++) {
                        boxLine(act, lapsBox, "Lap " + (i + 1) + ": "
                            + ToolLogic.clockTime(laps.get(i)));
                    }
                }
            }
        };

        final Button[] startBtn = new Button[1];
        startBtn[0] = screen.button("Start stopwatch", new Ui.Action() {
            public void run() {
                if (running[0]) {
                    screen.info("Stopwatch already running.");
                    return;
                }
                boolean resuming = elapsedBefore[0] > 0;
                startedAt[0] = SystemClock.elapsedRealtime();
                running[0] = true;
                handler.removeCallbacks(tick[0]);
                handler.post(tick[0]);
                startBtn[0].setText("Stopwatch running");
                screen.ok(resuming
                    ? "Stopwatch resumed." : "Stopwatch started.");
            }
        });
        screen.button("Pause stopwatch", new Ui.Action() {
            public void run() {
                if (!running[0]) {
                    screen.info("Stopwatch is not running.");
                    return;
                }
                elapsedBefore[0] +=
                    SystemClock.elapsedRealtime() - startedAt[0];
                running[0] = false;
                handler.removeCallbacks(tick[0]);
                startBtn[0].setText("Resume stopwatch");
                show.run();
                screen.ok("Paused at "
                    + ToolLogic.spokenTime(elapsedBefore[0]) + ".");
            }
        });
        screen.button("Lap", new Ui.Action() {
            public void run() {
                long lapMs = elapsedBefore[0] + (running[0]
                    ? SystemClock.elapsedRealtime() - startedAt[0] : 0);
                laps.add(lapMs);
                showLaps.run();
                screen.ok("Lap " + laps.size() + ", "
                    + ToolLogic.spokenTime(lapMs) + ".");
            }
        });
        screen.button("Reset stopwatch", new Ui.Action() {
            public void run() {
                running[0] = false;
                handler.removeCallbacks(tick[0]);
                elapsedBefore[0] = 0;
                laps.clear();
                showLaps.run();
                startBtn[0].setText("Start stopwatch");
                show.run();
                screen.ok("Stopwatch reset to zero.");
            }
        });
        screen.subheading("Laps");
        screen.add(lapsBox, 4);
        showLaps.run();
        show.run();

        // Leaving the screen stops the ticking; coming back to a
        // still-running stopwatch restarts the display updates.
        screen.onHide = new Runnable() {
            public void run() { handler.removeCallbacks(tick[0]); }
        };
        screen.onResume = new Runnable() {
            public void run() {
                if (running[0]) {
                    handler.removeCallbacks(tick[0]);
                    handler.post(tick[0]);
                }
                show.run();
            }
        };
        return screen;
    }

    // ---------- Password Generator ----------

    /**
     * Strong passwords made on this device only: never sent
     * anywhere, never saved. Same labels and strength wording as
     * the web tool.
     */
    public static Ui.Screen passwordGenerator(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "Password Generator");
        backButton(screen);
        screen.hint("Passwords are made on this device only. "
            + "They are not sent anywhere or saved.");

        final EditText length = screen.field("Password length",
            Ui.INPUT_NUMBER, "Between 8 and 64 characters.");
        length.setText("16");
        length.setSelection(length.getText().length());
        final CheckBox lower = screen.check("Lowercase letters", true);
        final CheckBox upper = screen.check("Uppercase letters", true);
        final CheckBox digits = screen.check("Numbers", true);
        final CheckBox symbols = screen.check("Symbols", true);
        screen.placeStatus();

        final EditText[] output = new EditText[1];
        final TextView[] strength = new TextView[1];
        screen.button("Generate password", new Ui.Action() {
            public void run() {
                boolean useLower = lower.isChecked();
                boolean useUpper = upper.isChecked();
                boolean useDigits = digits.isChecked();
                boolean useSymbols = symbols.isChecked();
                if (!useLower && !useUpper && !useDigits && !useSymbols) {
                    screen.err("Turn on at least one kind of character.");
                    return;
                }
                int len;
                try {
                    len = Integer.parseInt(textOf(length).trim());
                } catch (Exception e) {
                    len = 16;
                }
                len = Math.min(64, Math.max(8, len));
                length.setText(String.valueOf(len));
                String password = ToolLogic.generatePassword(len,
                    useLower, useUpper, useDigits, useSymbols);
                output[0].setText(password);
                output[0].setSelection(password.length());
                int pool = ToolLogic.poolSize(useLower, useUpper,
                    useDigits, useSymbols);
                int bits = ToolLogic.passwordBits(len, pool);
                String message = "Password ready, " + len
                    + " characters, about " + bits
                    + " bits of strength. "
                    + (bits >= 80 ? "Very strong."
                        : bits >= 60 ? "Strong."
                        : "Use a longer password for important accounts.");
                strength[0].setText(message);
                screen.ok(message);
            }
        });
        output[0] = screen.field("Generated password", Ui.INPUT_TEXT);
        output[0].setKeyListener(null); // read-only, like the web tool
        strength[0] = screen.line("No password generated yet.");
        screen.button("Copy password", new Ui.Action() {
            public void run() {
                if (textOf(output[0]).isEmpty()) {
                    screen.err("Generate a password first.");
                    return;
                }
                copyText(act, textOf(output[0]), "Password copied.", screen);
            }
        });
        final boolean[] hidden = { false };
        screen.button("Show or hide password", new Ui.Action() {
            public void run() {
                hidden[0] = !hidden[0];
                String password = textOf(output[0]);
                output[0].setInputType(hidden[0]
                    ? Ui.INPUT_PASSWORD : Ui.INPUT_TEXT);
                output[0].setKeyListener(null);
                output[0].setText(password);
                output[0].setSelection(password.length());
                screen.info(hidden[0]
                    ? "Password hidden." : "Password shown.");
            }
        });
        return screen;
    }

    // ---------- Age Calculator ----------

    private static final String[] MONTHS = {
        "January", "February", "March", "April", "May", "June",
        "July", "August", "September", "October", "November", "December",
    };

    /**
     * Age from date of birth: years/months/days, total days, next
     * birthday. A native date picker fills the year/month/day
     * fields, which can also be typed directly.
     */
    public static Ui.Screen age(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "Age Calculator");
        backButton(screen);

        final EditText year = screen.field("Date of birth, year",
            Ui.INPUT_NUMBER, "For example 1990.");
        final EditText month = screen.field("Date of birth, month",
            Ui.INPUT_NUMBER, "Month number, 1 to 12.");
        final EditText day = screen.field("Date of birth, day",
            Ui.INPUT_NUMBER, "Day number, 1 to 31.");
        screen.placeStatus();

        screen.button("Choose date of birth", new Ui.Action() {
            public void run() {
                Calendar now = Calendar.getInstance();
                int y = now.get(Calendar.YEAR);
                int m = now.get(Calendar.MONTH);
                int d = now.get(Calendar.DAY_OF_MONTH);
                try {
                    int fy = Integer.parseInt(textOf(year).trim());
                    int fm = Integer.parseInt(textOf(month).trim());
                    int fd = Integer.parseInt(textOf(day).trim());
                    if (fy >= 1 && fm >= 1 && fm <= 12
                            && fd >= 1 && fd <= 31) {
                        y = fy; m = fm - 1; d = fd;
                    }
                } catch (Exception ignored) {
                    // Start from today when the fields are not filled yet.
                }
                DatePickerDialog dialog = new DatePickerDialog(act,
                    new DatePickerDialog.OnDateSetListener() {
                        public void onDateSet(DatePicker view,
                                int chosenYear, int chosenMonth,
                                int chosenDay) {
                            year.setText(String.valueOf(chosenYear));
                            month.setText(String.valueOf(chosenMonth + 1));
                            day.setText(String.valueOf(chosenDay));
                            screen.ok("Date of birth set to " + chosenDay
                                + " " + MONTHS[chosenMonth]
                                + " " + chosenYear + ".");
                        }
                    }, y, m, d);
                dialog.setTitle("Date of birth");
                dialog.show();
            }
        });

        final LinearLayout resultBox = new LinearLayout(act);
        resultBox.setOrientation(LinearLayout.VERTICAL);
        screen.button("Calculate age", new Ui.Action() {
            public void run() {
                int y, m, d;
                try {
                    y = Integer.parseInt(textOf(year).trim());
                    m = Integer.parseInt(textOf(month).trim());
                    d = Integer.parseInt(textOf(day).trim());
                } catch (Exception e) {
                    screen.err("Choose a date of birth.");
                    return;
                }
                try {
                    String[] lines = ToolLogic.ageLines(y, m, d,
                        Calendar.getInstance());
                    resultBox.removeAllViews();
                    StringBuilder spoken = new StringBuilder();
                    for (String line : lines) {
                        if (line == null || line.isEmpty()) continue;
                        boxLine(act, resultBox, line);
                        if (spoken.length() > 0) spoken.append(". ");
                        spoken.append(line);
                    }
                    screen.ok(spoken.toString());
                } catch (IllegalArgumentException e) {
                    screen.err(e.getMessage());
                }
            }
        });
        screen.add(resultBox, 4);
        return screen;
    }

    // ---------- Zakat and Percent Calculator ----------

    /**
     * Zakat (2.5 percent above nisab) and everyday percent sums,
     * same labels and result wording as the web tool.
     */
    public static Ui.Screen zakat(final MainActivity act) {
        final Ui.Screen screen =
            new Ui.Screen(act, "Zakat and Percent Calculator");
        backButton(screen);

        screen.subheading("Zakat");
        screen.hint("Zakat is 2.5 percent of zakatable wealth when it "
            + "reaches the nisab. Enter the nisab value in your "
            + "currency; this tool does not fetch gold or silver prices.");
        final EditText wealth = screen.field("Zakatable wealth",
            INPUT_DECIMAL);
        final EditText nisab = screen.field("Nisab threshold",
            INPUT_DECIMAL, "Leave empty if you do not use a nisab.");
        screen.placeStatus();
        final TextView[] zakatResult = new TextView[1];
        screen.button("Calculate zakat", new Ui.Action() {
            public void run() {
                double w;
                try {
                    w = parseNum(wealth);
                } catch (IllegalArgumentException e) {
                    screen.err("Enter zakatable wealth.");
                    return;
                }
                if (w < 0) {
                    screen.err("Enter zakatable wealth.");
                    return;
                }
                boolean hasNisab = !textOf(nisab).trim().isEmpty();
                double n = 0;
                if (hasNisab) {
                    try {
                        n = parseNum(nisab);
                    } catch (IllegalArgumentException e) {
                        screen.err("Enter nisab threshold as a number.");
                        return;
                    }
                }
                double due = ToolLogic.zakat(w, n, hasNisab);
                String message;
                if (hasNisab && w < n) {
                    message = "Wealth " + ToolLogic.fmt(w)
                        + " is below nisab " + ToolLogic.fmt(n)
                        + ". Zakat due: 0.";
                } else {
                    message = "Zakat due: " + ToolLogic.fmt(ToolLogic.money(due))
                        + " (2.5 percent of " + ToolLogic.fmt(w) + ").";
                }
                zakatResult[0].setText(message);
                screen.ok(message);
            }
        });
        zakatResult[0] = screen.line("Zakat result will appear here.");

        screen.subheading("Percent");
        final EditText percent = screen.field("Percent", INPUT_DECIMAL);
        final EditText ofAmount = screen.field("Of amount", INPUT_DECIMAL);
        final TextView[] percentResult = new TextView[1];
        screen.button("Calculate percent", new Ui.Action() {
            public void run() {
                double p, a;
                try {
                    p = parseNum(percent);
                    a = parseNum(ofAmount);
                } catch (IllegalArgumentException e) {
                    screen.err("Enter percent and amount.");
                    return;
                }
                double part = ToolLogic.percentOf(p, a);
                String message = ToolLogic.fmt(p) + " percent of "
                    + ToolLogic.fmt(a) + " = " + ToolLogic.fmt(ToolLogic.money(part))
                    + ". After increase: " + ToolLogic.fmt(ToolLogic.money(a + part))
                    + ". After decrease or discount: "
                    + ToolLogic.fmt(ToolLogic.money(a - part)) + ".";
                percentResult[0].setText(message);
                screen.ok(message);
            }
        });
        percentResult[0] = screen.line("Percent result will appear here.");
        return screen;
    }

    // ---------- Unit and Currency Converter ----------

    private static void setSpinnerOptions(MainActivity act, Spinner spinner,
            String[] options, int selection) {
        ArrayAdapter<String> adapter = new ArrayAdapter<String>(act,
            android.R.layout.simple_spinner_item, options);
        adapter.setDropDownViewResource(
            android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        if (options.length > 0) {
            spinner.setSelection(
                Math.min(selection, options.length - 1));
        }
    }

    private static String selectedOf(Spinner spinner) {
        Object item = spinner.getSelectedItem();
        return item == null ? "" : item.toString();
    }

    /**
     * Unit conversion (length, weight, temperature, volume) plus
     * currency conversion with a rate the user enters. No live
     * currency rates are fetched; the rate field says so plainly,
     * exactly like the web tool.
     */
    public static Ui.Screen converter(final MainActivity act) {
        final Ui.Screen screen =
            new Ui.Screen(act, "Unit and Currency Converter");
        backButton(screen);

        screen.subheading("Units");
        final String[] categories = ToolLogic.CONV_CATEGORIES;
        final String[] category = {
            categories.length > 0 ? categories[0] : "" };
        final Spinner[] fromUnit = new Spinner[1];
        final Spinner[] toUnit = new Spinner[1];

        spinner(screen, "Conversion type", categories,
            new AdapterView.OnItemSelectedListener() {
                public void onItemSelected(AdapterView<?> parent, View view,
                        int position, long id) {
                    String chosen = String.valueOf(
                        parent.getItemAtPosition(position));
                    if (chosen.equals(category[0])) return; // initial
                    category[0] = chosen;
                    String[] units = ToolLogic.unitsFor(category[0]);
                    setSpinnerOptions(act, fromUnit[0], units, 0);
                    setSpinnerOptions(act, toUnit[0], units, 1);
                }
                public void onNothingSelected(AdapterView<?> parent) {}
            });
        final EditText amount = screen.field("Amount", INPUT_DECIMAL);
        String[] units = ToolLogic.unitsFor(category[0]);
        fromUnit[0] = spinner(screen, "From unit", units);
        toUnit[0] = spinner(screen, "To unit", units);
        toUnit[0].setSelection(Math.min(1, Math.max(0, units.length - 1)));
        screen.placeStatus();
        final TextView[] result = new TextView[1];
        screen.button("Convert", new Ui.Action() {
            public void run() {
                double value;
                try {
                    value = parseNum(amount);
                } catch (IllegalArgumentException e) {
                    screen.err("Enter an amount.");
                    return;
                }
                String from = selectedOf(fromUnit[0]);
                String to = selectedOf(toUnit[0]);
                double out = ToolLogic.convert(category[0], value, from, to);
                String message = ToolLogic.fmt(value) + " " + from
                    + " = " + ToolLogic.fmt(out) + " " + to;
                result[0].setText(message);
                screen.ok(message);
            }
        });
        result[0] = screen.line("Result will appear here.");

        screen.subheading("Currency");
        screen.hint("Enter today's rate yourself; "
            + "this tool does not fetch live rates.");
        final EditText curAmount = screen.field("Currency amount",
            INPUT_DECIMAL);
        final EditText curFrom = screen.field("From currency code",
            Ui.INPUT_TEXT, "For example USD.");
        final EditText curTo = screen.field("To currency code",
            Ui.INPUT_TEXT, "For example PKR.");
        final EditText curRate = screen.field(
            "Rate: 1 unit of from-currency equals how many to-currency",
            INPUT_DECIMAL);
        final TextView[] curResult = new TextView[1];
        screen.button("Convert currency", new Ui.Action() {
            public void run() {
                double value, rate;
                try {
                    value = parseNum(curAmount);
                    rate = parseNum(curRate);
                } catch (IllegalArgumentException e) {
                    screen.err("Enter amount and rate.");
                    return;
                }
                if (value == 0 || rate == 0) {
                    screen.err("Enter amount and rate.");
                    return;
                }
                String fromCode = textOf(curFrom).trim()
                    .toUpperCase(Locale.ENGLISH);
                String toCode = textOf(curTo).trim()
                    .toUpperCase(Locale.ENGLISH);
                String message = ToolLogic.fmt(value) + " "
                    + (fromCode.isEmpty() ? "from" : fromCode)
                    + " = " + ToolLogic.fmt(ToolLogic.money(value * rate)) + " "
                    + (toCode.isEmpty() ? "to" : toCode)
                    + " at rate " + ToolLogic.fmt(rate);
                curResult[0].setText(message);
                screen.ok(message);
            }
        });
        curResult[0] = screen.line("Currency result will appear here.");
        return screen;
    }

}
