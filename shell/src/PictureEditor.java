package __PACKAGE__;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Build;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.Locale;

/**
 * BCW Jumbo Media Editor picture editor (owner orders
 * 2026-12-26, local hold): format conversion, resize, crop,
 * YouTube banner with its safe area, thumbnail presets,
 * profile/logo sizes, and accessible text/logo placement
 * with spoken warnings. Everything runs offline on the
 * phone with Android's own Bitmap tools; no library added.
 *
 * Entry points for the central worker:
 *   PictureEditor.pictureEditorScreen(act)
 *   PictureEditor.pictureEditorWith(act, uri)
 */
public final class PictureEditor {
    private PictureEditor() {}

    private static final String PREFS = "bcw_picture_editor";

    public static Ui.Screen pictureEditorScreen(
            final MainActivity act) {
        return new Editor(act, null).build();
    }
    public static Ui.Screen pictureEditorWith(
            final MainActivity act, final Uri initial) {
        return new Editor(act, initial).build();
    }

    private static final class Preset {
        final String label;
        final int w, h;
        final String note;
        Preset(String label, int w, int h, String note) {
            this.label = label; this.w = w; this.h = h;
            this.note = note;
        }
    }
    private static final Preset[] PRESETS = {
        new Preset("Custom size, type width and height below",
            0, 0, ""),
        new Preset("YouTube channel banner, 2560 by 1440",
            2560, 1440,
            "Only the centre safe area, 1546 by 423 pixels, "
            + "shows on every device. Phones crop the sides "
            + "and the top and bottom. Keep the channel name, "
            + "logo and important words inside the safe area. "
            + "The file must be 6 MB or smaller for YouTube."),
        new Preset("YouTube thumbnail, 1280 by 720",
            1280, 720,
            "Keep words big and few: thumbnails are shown "
            + "very small in lists. Keep the bottom right "
            + "corner free, YouTube puts the video length "
            + "there. The file should be 2 MB or smaller."),
        new Preset("YouTube thumbnail large, 3840 by 2160",
            3840, 2160,
            "Sharpest thumbnail size. Keep the bottom right "
            + "corner free for the video length."),
        new Preset("YouTube profile picture or channel logo, "
            + "800 by 800", 800, 800,
            "Shown as a circle, so the corners are cut off. "
            + "Keep the face or logo in the centre with space "
            + "around it. It is displayed tiny, about 98 by "
            + "98 pixels, so avoid small words."),
        new Preset("YouTube video watermark logo, 150 by 150",
            150, 150,
            "Shown tiny in the corner of videos. Use one bold "
            + "shape and no small words. PNG keeps the "
            + "background transparent."),
        new Preset("YouTube Shorts picture, 1080 by 1920",
            1080, 1920,
            "Vertical. Keep important words away from the "
            + "very top and bottom, where app buttons sit."),
        new Preset("Square post, 1080 by 1080", 1080, 1080,
            "Good for profile pictures and square posts."),
        new Preset("Story or status, 1080 by 1920",
            1080, 1920, "Vertical full-screen picture."),
        new Preset("HD picture, 1920 by 1080", 1920, 1080, ""),
        new Preset("Small picture for sharing, 800 by 600",
            800, 600, "Smaller file, faster to send."),
    };

    private static final String[] FIT_MODES = {
        "Fill and crop: picture fills the whole size, edges "
            + "may be cut",
        "Fit with background: whole picture kept, empty "
            + "space filled with the background colour",
        "Stretch: picture is stretched to the exact size, "
            + "shapes may look wrong"
    };
    private static final String[] CROP_POSITIONS = {
        "Centre", "Left", "Right", "Top", "Bottom",
        "Top left", "Top right", "Bottom left", "Bottom right"
    };
    private static final String[] FORMATS = {
        "JPEG, small file, no transparency",
        "PNG, exact quality, keeps transparency, larger file",
        "WebP, small file, keeps transparency"
    };
    private static final String[] POSITIONS = {
        "Centre", "Top left", "Top centre", "Top right",
        "Middle left", "Middle right", "Bottom left",
        "Bottom centre", "Bottom right"
    };
    private static final String[] COLOURS = {
        "White", "Black", "Yellow", "Red", "Green", "Blue",
        "Orange"
    };
    private static final int[] COLOUR_VALUES = {
        Color.WHITE, Color.BLACK, Color.YELLOW, Color.RED,
        Color.rgb(0, 160, 0), Color.BLUE, Color.rgb(255, 128, 0)
    };
    private static final String[] SAVE_PLACES = {
        "Pictures folder, BCW subfolder",
        "Downloads folder",
        "BCW app folder (private)"
    };


    /**
     * Feature tiles for the picture editor (owner order
     * 2026-12-27): picture and preview stay at the top,
     * feature tiles sit three in each row under categories,
     * and tapping a tile opens only that feature with the
     * preview and only its controls. Select rows replace
     * spinners on screen; the hidden spinner keeps the
     * value saving reads. Same model as MediaEditors.Panels.
     */
    private static final class PicturePanels {
        static final int HOME = 0;
        static final int FEATURE = 1;
        static final int SELECT = 2;

        final MainActivity act;
        final Ui.Screen screen;
        final Ui.Action preview;
        final Ui.Action undo;
        final Ui.Action snapshot;
        final LinearLayout featureHeader;
        final TextView featureTitle;
        final Button featureBack;
        final LinearLayout selectBox;
        final LinearLayout tilesBox;
        final EditText searchField;
        final TextView searchCount;
        final java.util.List<Feature> features =
            new java.util.ArrayList<Feature>();
        final java.util.List<SelectRow> selectRows =
            new java.util.ArrayList<SelectRow>();
        final java.util.List<View> categoryHeadings =
            new java.util.ArrayList<View>();
        final java.util.List<String> categoryNames =
            new java.util.ArrayList<String>();
        Feature current;
        Feature open;
        int mark;
        int mode = HOME;
        Button selectReturnButton;

        static final class Feature {
            final String category;
            final String name;
            final String keywords;
            final java.util.List<View> views =
                new java.util.ArrayList<View>();
            Button tile;
            Feature(String category, String name,
                    String keywords) {
                this.category = category;
                this.name = name;
                this.keywords = (category + " " + name + " "
                    + keywords).toLowerCase(Locale.ENGLISH);
            }
        }

        static final class SelectRow {
            final Button button;
            final String label;
            final Spinner spinner;
            SelectRow(Button button, String label,
                    Spinner spinner) {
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

        PicturePanels(final MainActivity act,
                final Ui.Screen screen, Ui.Action preview,
                Ui.Action undo, Ui.Action snapshot) {
            this.act = act;
            this.screen = screen;
            this.preview = preview;
            this.undo = undo;
            this.snapshot = snapshot;
            featureHeader = box();
            featureBack = dynButton(featureHeader,
                "Back to all features", new Ui.Action() {
                    public void run() { goHome(); }
                });
            featureTitle = line(featureHeader, "");
            featureTitle.setTypeface(Typeface.DEFAULT_BOLD);
            featureTitle.setTextSize(20);
            featureHeader.setVisibility(View.GONE);
            selectBox = box();
            selectBox.setVisibility(View.GONE);
            tilesBox = box();
            TextView searchLabel = line(tilesBox,
                "Search picture features");
            searchLabel.setTypeface(Typeface.DEFAULT_BOLD);
            searchField = new EditText(act);
            searchField.setInputType(Ui.INPUT_TEXT);
            searchField.setTextSize(18);
            searchField.setMinHeight(Ui.dp(act, 56));
            searchField.setSingleLine(true);
            searchField.setContentDescription(
                "Search picture features. Type part of a "
                + "feature name, for example size, words, "
                + "logo or save");
            searchField.setSoundEffectsEnabled(true);
            addTo(tilesBox, searchField, 4);
            searchCount = line(tilesBox,
                "Showing all features.");
            searchField.addTextChangedListener(
                new android.text.TextWatcher() {
                    public void beforeTextChanged(
                            CharSequence s, int a, int b,
                            int c) {}
                    public void onTextChanged(CharSequence s,
                            int a, int b, int c) {}
                    public void afterTextChanged(
                            android.text.Editable s) {
                        applySearch(s == null ? ""
                            : s.toString());
                    }
                });
            dynButton(tilesBox,
                "Clear feature search, show all features",
                new Ui.Action() {
                    public void run() {
                        searchField.setText("");
                        screen.announce("Search cleared. "
                            + "Showing all features.");
                    }
                });
        }

        LinearLayout box() {
            LinearLayout box = new LinearLayout(act);
            box.setOrientation(LinearLayout.VERTICAL);
            screen.add(box, 6);
            return box;
        }

        void addTo(LinearLayout parent, View view, int topDp) {
            LinearLayout.LayoutParams p =
                new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            p.topMargin = Ui.dp(act, topDp);
            parent.addView(view, p);
        }

        TextView line(LinearLayout parent, String text) {
            TextView line = Ui.lineText(act, text);
            addTo(parent, line, 8);
            return line;
        }

        Button dynButton(LinearLayout parent, String label,
                final Ui.Action action) {
            Button btn = new Button(act);
            btn.setText(label);
            btn.setAllCaps(false);
            btn.setTextSize(18);
            btn.setGravity(android.view.Gravity.START
                | android.view.Gravity.CENTER_VERTICAL);
            btn.setMinHeight(Ui.dp(act, 56));
            int pad = Ui.dp(act, 16);
            btn.setPadding(pad, Ui.dp(act, 10), pad,
                Ui.dp(act, 10));
            btn.setSoundEffectsEnabled(true);
            btn.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    Ui.activate(v, action);
                }
            });
            addTo(parent, btn, 12);
            return btn;
        }

        void begin(String category, String name,
                String keywords) {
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

        void finish() {
            closeCurrent();
            java.util.List<String> categories =
                new java.util.ArrayList<String>();
            for (Feature f : features) {
                if (!categories.contains(f.category)) {
                    categories.add(f.category);
                }
            }
            for (String category : categories) {
                TextView heading = Ui.lineText(act, category);
                heading.setTypeface(Typeface.DEFAULT_BOLD);
                heading.setTextSize(20);
                addTo(tilesBox, heading, 22);
                categoryHeadings.add(heading);
                categoryNames.add(category);
                java.util.List<Feature> inCategory =
                    new java.util.ArrayList<Feature>();
                for (Feature f : features) {
                    if (f.category.equals(category)) {
                        inCategory.add(f);
                    }
                }
                for (int i = 0; i < inCategory.size(); i += 3) {
                    LinearLayout row = new LinearLayout(act);
                    row.setOrientation(
                        LinearLayout.HORIZONTAL);
                    addTo(tilesBox, row, 8);
                    for (int j = i;
                            j < Math.min(i + 3,
                                inCategory.size()); j++) {
                        final Feature f = inCategory.get(j);
                        Button tile = new Button(act);
                        tile.setText(f.name);
                        tile.setAllCaps(false);
                        tile.setTextSize(15);
                        tile.setMinHeight(Ui.dp(act, 68));
                        tile.setMaxLines(3);
                        tile.setGravity(
                            android.view.Gravity.CENTER);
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
                                LinearLayout.LayoutParams
                                    .WRAP_CONTENT, 1f);
                        p.leftMargin = Ui.dp(act,
                            j == i ? 0 : 6);
                        row.addView(tile, p);
                        f.tile = tile;
                    }
                }
            }
            for (Feature f : features) {
                LinearLayout footer = box();
                line(footer, f.name + ", finish and check");
                dynButton(footer,
                    "Preview and check warnings",
                    new Ui.Action() {
                        public void run() { preview.run(); }
                    });
                dynButton(footer,
                    "Undo, back to settings before last action",
                    new Ui.Action() {
                        public void run() { undo.run(); }
                    });
                dynButton(footer, "Back to all features",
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

        void openFeature(Feature f) {
            open = f;
            mode = FEATURE;
            if (snapshot != null) snapshot.run();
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
            screen.announce(f.name + " opened. Only this "
                + "feature is shown below your picture. Back "
                + "to all features is at the top of this "
                + "feature and again at its end.");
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
            screen.announce("All features. Your picture is "
                + "at the top. Swipe through the feature "
                + "tiles, three in each row, and double tap "
                + "one to open only that feature.");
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

        void makeSelectRow(String label, Spinner spinner) {
            LinearLayout parent = screen.root;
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
            button.setGravity(android.view.Gravity.START
                | android.view.Gravity.CENTER_VERTICAL);
            button.setMinHeight(Ui.dp(act, 56));
            int pad = Ui.dp(act, 16);
            button.setPadding(pad, Ui.dp(act, 10), pad,
                Ui.dp(act, 10));
            button.setSoundEffectsEnabled(true);
            final String rowLabel = label;
            final Spinner rowSpinner = spinner;
            button.setOnClickListener(
                new View.OnClickListener() {
                    public void onClick(View v) {
                        Ui.activate(v, new Ui.Action() {
                            public void run() {
                                openSelect(rowLabel, rowSpinner,
                                    button);
                            }
                        });
                    }
                });
            LinearLayout.LayoutParams p =
                new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            p.topMargin = Ui.dp(act, 12);
            parent.addView(button, index + 1, p);
            SelectRow row = new SelectRow(button, label,
                spinner);
            selectRows.add(row);
            row.refresh();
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
            TextView heading = line(selectBox,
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
                dynButton(selectBox,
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
            dynButton(selectBox,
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

    private static final class Editor {
        final MainActivity act;
        final Uri initial;
        Ui.Screen screen;
        TextView infoLine;
        TextView warningLine;
        ImageView preview;
        EditText widthField, heightField, qualityField;
        EditText textField, textSizeField, logoSizeField;
        EditText nameField;
        Spinner presetSpin, fitSpin, cropSpin, formatSpin;
        Spinner textPosSpin, textColourSpin, bgColourSpin;
        Spinner logoPosSpin, placeSpin;
        CheckBox textBgBox, safeGuideBox;
        Bitmap source;
        String sourceName = "";
        Bitmap logo;
        String logoName = "";
        Bitmap rendered;
        RectF renderedTextBox;
        RectF renderedLogoBox;
        int rotateDegrees;
        boolean flipH, flipV;
        PicturePanels panels;
        final java.util.List<Object[]> undoStack =
            new java.util.ArrayList<Object[]>();
        final SharedPreferences prefs;

        Editor(MainActivity act, Uri initial) {
            this.act = act;
            this.initial = initial;
            prefs = act.getSharedPreferences(PREFS,
                Context.MODE_PRIVATE);
        }

        Ui.Screen build() {
            screen = new Ui.Screen(act, "Picture Editor");
            NativeTools.backButton(screen);
            screen.hint("Your picture and its preview stay "
                + "at the top. Below them, feature tiles sit "
                + "three in each row under their categories. "
                + "Double tap a tile to open only that "
                + "feature, with the preview and only its "
                + "controls: resize and crop for a YouTube "
                + "banner, thumbnail, profile picture or "
                + "logo, words, logo, and format and save. "
                + "Everything works offline on this phone.");
            infoLine = screen.line(initial == null
                ? "No picture chosen yet."
                : "Opening your picture, please wait.");
            warningLine = screen.line("Warnings will appear "
                + "here when you preview.");
            preview = new ImageView(act);
            preview.setAdjustViewBounds(true);
            preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
            preview.setContentDescription(
                "Picture preview for sighted helpers. "
                + "All choices are spoken in the list.");
            LinearLayout.LayoutParams pp =
                new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    Ui.dp(act, 220));
            screen.add(preview, 10);
            preview.setLayoutParams(pp);
            screen.placeStatus();

            screen.subheading("Your picture");
            screen.button("Pick a picture", new Ui.Action() {
                public void run() {
                    FileManager.pick(act, "Pick a picture",
                        new String[]{"image/*"},
                        new FileManager.PickCallback() {
                            public void picked(Uri uri) {
                                if (uri != null) load(uri);
                            }});
                }});
            panels = new PicturePanels(act, screen,
                new Ui.Action() {
                    public void run() { render(true); }
                }, new Ui.Action() {
                    public void run() { undoSettings(); }
                }, new Ui.Action() {
                    public void run() { snapshotSettings(); }
                });

            panels.begin("Picture", "Resize and crop",
                "size resize crop banner thumbnail profile "
                + "rotate flip preset");
            screen.subheading("Resize and crop");
            presetSpin = NativeTools.spinner(screen,
                "Size preset", presetLabels(),
                new android.widget.AdapterView
                    .OnItemSelectedListener() {
                    public void onItemSelected(
                            android.widget.AdapterView<?> parent,
                            View view, int position, long id) {
                        Preset p = PRESETS[position];
                        if (p.w > 0 && widthField != null) {
                            widthField.setText(
                                String.valueOf(p.w));
                            heightField.setText(
                                String.valueOf(p.h));
                        }
                    }
                    public void onNothingSelected(
                            android.widget.AdapterView<?> parent) {}
                });
            int savedPreset = prefs.getInt("preset", 0);
            if (savedPreset >= 0
                    && savedPreset < PRESETS.length) {
                presetSpin.setSelection(savedPreset);
            }
            panels.makeSelectRow("Size preset", presetSpin);
            widthField = screen.field("Width in pixels",
                Ui.INPUT_NUMBER);
            heightField = screen.field("Height in pixels",
                Ui.INPUT_NUMBER);
            widthField.setText(String.valueOf(
                prefs.getInt("width", 1280)));
            heightField.setText(String.valueOf(
                prefs.getInt("height", 720)));
            fitSpin = spinner("How the picture fits the size",
                FIT_MODES, prefs.getInt("fit", 0));
            cropSpin = spinner("Crop position, for fill and "
                + "crop", CROP_POSITIONS, prefs.getInt("crop", 0));
            bgColourSpin = spinner(
                "Background colour, for fit with background",
                COLOURS, prefs.getInt("bg", 1));
            screen.button("Rotate picture 90 degrees",
                new Ui.Action() { public void run() {
                    rotateDegrees = (rotateDegrees + 90) % 360;
                    screen.info("Rotation now "
                        + rotateDegrees + " degrees. Preview "
                        + "to check the result.");
                }});
            screen.button("Flip picture left to right",
                new Ui.Action() { public void run() {
                    flipH = !flipH;
                    screen.info(flipH
                        ? "Flipped left to right. Warning: "
                            + "words in the picture will read "
                            + "backwards."
                        : "Left to right flip removed.");
                }});
            screen.button("Flip picture top to bottom",
                new Ui.Action() { public void run() {
                    flipV = !flipV;
                    screen.info(flipV
                        ? "Flipped top to bottom."
                        : "Top to bottom flip removed.");
                }});

            panels.begin("Picture", "Words",
                "words text write position colour size");
            screen.subheading("Words on the picture");
            textField = screen.field("Words to write, or leave "
                + "empty", Ui.INPUT_TEXT);
            textPosSpin = spinner("Words position", POSITIONS,
                prefs.getInt("text_pos", 0));
            textSizeField = screen.field(
                "Word size, percent of picture height",
                Ui.INPUT_NUMBER, "For example 10 means the "
                + "letters are one tenth of the height. "
                + "Thumbnails usually need 12 or more.");
            textSizeField.setText(String.valueOf(
                prefs.getInt("text_size", 10)));
            textColourSpin = spinner("Word colour", COLOURS,
                prefs.getInt("text_colour", 0));
            textBgBox = screen.check(
                "Dark box behind the words, easier to read",
                prefs.getBoolean("text_bg", true));

            panels.begin("Picture", "Logo",
                "logo picture position size");
            screen.subheading("Logo on the picture");
            screen.button("Pick a logo picture",
                new Ui.Action() { public void run() {
                    FileManager.pick(act, "Pick a logo picture",
                        new String[]{"image/*"},
                        new FileManager.PickCallback() {
                            public void picked(Uri uri) {
                                if (uri != null) loadLogo(uri);
                            }});
                }});
            screen.button("Remove logo", new Ui.Action() {
                public void run() {
                    logo = null;
                    logoName = "";
                    screen.info("Logo removed.");
                }});
            logoPosSpin = spinner("Logo position", POSITIONS,
                prefs.getInt("logo_pos", 8));
            logoSizeField = screen.field(
                "Logo width, percent of picture width",
                Ui.INPUT_NUMBER, "For example 20 means one "
                + "fifth of the width.");
            logoSizeField.setText(String.valueOf(
                prefs.getInt("logo_size", 20)));

            panels.begin("Make and save", "Format and save",
                "format save jpeg png webp quality share");
            screen.subheading("Format and save");
            formatSpin = spinner("File format", FORMATS,
                prefs.getInt("format", 0));
            qualityField = screen.field(
                "JPEG and WebP quality, 10 to 100",
                Ui.INPUT_NUMBER,
                "90 is a good balance. Lower makes a smaller "
                + "file but the picture looks worse. PNG "
                + "ignores quality.");
            qualityField.setText(String.valueOf(
                prefs.getInt("quality", 90)));
            nameField = screen.field("File name starts with",
                Ui.INPUT_TEXT,
                "The date and time are added automatically.");
            nameField.setText(prefs.getString("prefix", "BCW"));
            placeSpin = spinner("Save picture in", SAVE_PLACES,
                prefs.getInt("place", 0));
            safeGuideBox = screen.check(
                "Draw the YouTube banner safe area frame on "
                    + "the preview (the frame is not saved)",
                true);
            screen.button("Preview and check warnings",
                new Ui.Action() { public void run() {
                    render(true);
                }});
            screen.button("Save picture", new Ui.Action() {
                public void run() { save(); }});
            screen.button("Share saved picture",
                new Ui.Action() { public void run() {
                    shareLast();
                }});
            NativeTools.backButton(screen);
            panels.finish();
            if (initial != null) {
                screen.root.post(new Runnable() {
                    public void run() { load(initial); }
                });
            }
            return screen;
        }

        String[] presetLabels() {
            String[] out = new String[PRESETS.length];
            for (int i = 0; i < PRESETS.length; i++) {
                out[i] = PRESETS[i].label;
            }
            return out;
        }

        Spinner spinner(String label, String[] options,
                int selected) {
            Spinner sp = NativeTools.spinner(screen, label,
                options);
            if (selected >= 0 && selected < options.length) {
                sp.setSelection(selected);
            }
            if (panels != null) {
                panels.makeSelectRow(label, sp);
            }
            return sp;
        }

        /** Undo: settings snapshot taken when a feature
         *  opens, restored by the Undo button in every
         *  feature footer after applying or previewing. */
        void snapshotSettings() {
            if (widthField == null) return;
            Object[] snap = new Object[]{
                textOf(widthField), textOf(heightField),
                textOf(textField), textOf(textSizeField),
                textOf(logoSizeField), textOf(qualityField),
                textOf(nameField),
                Integer.valueOf(presetSpin
                    .getSelectedItemPosition()),
                Integer.valueOf(fitSpin
                    .getSelectedItemPosition()),
                Integer.valueOf(cropSpin
                    .getSelectedItemPosition()),
                Integer.valueOf(formatSpin
                    .getSelectedItemPosition()),
                Integer.valueOf(textPosSpin
                    .getSelectedItemPosition()),
                Integer.valueOf(textColourSpin
                    .getSelectedItemPosition()),
                Integer.valueOf(bgColourSpin
                    .getSelectedItemPosition()),
                Integer.valueOf(logoPosSpin
                    .getSelectedItemPosition()),
                Integer.valueOf(placeSpin
                    .getSelectedItemPosition()),
                Boolean.valueOf(textBgBox.isChecked()),
                Boolean.valueOf(safeGuideBox.isChecked()),
                Integer.valueOf(rotateDegrees),
                Boolean.valueOf(flipH), Boolean.valueOf(flipV)};
            if (!undoStack.isEmpty()
                    && java.util.Arrays.equals(
                        undoStack.get(undoStack.size() - 1),
                        snap)) {
                return;
            }
            undoStack.add(snap);
            while (undoStack.size() > 20) undoStack.remove(0);
        }

        String textOf(EditText field) {
            return field == null || field.getText() == null
                ? "" : field.getText().toString();
        }

        void undoSettings() {
            if (undoStack.isEmpty()) {
                screen.info("Nothing to undo yet. Undo works "
                    + "after you open a feature and change "
                    + "its settings.");
                return;
            }
            Object[] snap = undoStack.remove(
                undoStack.size() - 1);
            widthField.setText((String) snap[0]);
            heightField.setText((String) snap[1]);
            textField.setText((String) snap[2]);
            textSizeField.setText((String) snap[3]);
            logoSizeField.setText((String) snap[4]);
            qualityField.setText((String) snap[5]);
            nameField.setText((String) snap[6]);
            presetSpin.setSelection(
                ((Integer) snap[7]).intValue());
            fitSpin.setSelection(
                ((Integer) snap[8]).intValue());
            cropSpin.setSelection(
                ((Integer) snap[9]).intValue());
            formatSpin.setSelection(
                ((Integer) snap[10]).intValue());
            textPosSpin.setSelection(
                ((Integer) snap[11]).intValue());
            textColourSpin.setSelection(
                ((Integer) snap[12]).intValue());
            bgColourSpin.setSelection(
                ((Integer) snap[13]).intValue());
            logoPosSpin.setSelection(
                ((Integer) snap[14]).intValue());
            placeSpin.setSelection(
                ((Integer) snap[15]).intValue());
            textBgBox.setChecked(
                ((Boolean) snap[16]).booleanValue());
            safeGuideBox.setChecked(
                ((Boolean) snap[17]).booleanValue());
            rotateDegrees = ((Integer) snap[18]).intValue();
            flipH = ((Boolean) snap[19]).booleanValue();
            flipV = ((Boolean) snap[20]).booleanValue();
            if (panels != null) panels.refreshSelectRows();
            screen.ok("Settings restored to before the last "
                + "action. Preview to check the picture. "
                + "Total " + undoStack.size()
                + (undoStack.size() == 1
                    ? " undo step left."
                    : " undo steps left."));
        }

        void load(final Uri uri) {
            screen.info("Opening picture, please wait");
            new Thread(new Runnable() {
                public void run() {
                    try {
                        Bitmap bmp = decode(act, uri, 6000);
                        String name = displayName(act, uri);
                        final Bitmap loaded = bmp;
                        final String loadedName = name;
                        act.runOnUiThread(new Runnable() {
                            public void run() {
                                if (loaded == null) {
                                    screen.err("That picture "
                                        + "could not be opened. "
                                        + "Pick a JPG, PNG or "
                                        + "WebP picture.");
                                    return;
                                }
                                source = loaded;
                                sourceName = loadedName;
                                rotateDegrees = 0;
                                flipH = flipV = false;
                                rendered = null;
                                infoLine.setText("Picture: "
                                    + sourceName + ", "
                                    + source.getWidth()
                                    + " by " + source.getHeight()
                                    + " pixels.");
                                preview.setImageBitmap(
                                    thumb(source));
                                screen.ok("Picture opened: "
                                    + sourceName + ", "
                                    + source.getWidth() + " by "
                                    + source.getHeight()
                                    + " pixels. It is at the top "
                                    + "of the screen. Open a "
                                    + "feature tile below it, for "
                                    + "example Resize and crop, "
                                    + "Words, Logo or Format "
                                    + "and save.");
                            }});
                    } catch (Exception e) {
                        act.runOnUiThread(new Runnable() {
                            public void run() {
                                screen.err("That picture could "
                                    + "not be opened.");
                            }});
                    }
                }}, "bcw-picture-load").start();
        }

        void loadLogo(final Uri uri) {
            new Thread(new Runnable() {
                public void run() {
                    Bitmap bmp = decode(act, uri, 2000);
                    String name = displayName(act, uri);
                    final Bitmap loaded = bmp;
                    final String loadedName = name;
                    act.runOnUiThread(new Runnable() {
                        public void run() {
                            if (loaded == null) {
                                screen.err("That logo picture "
                                    + "could not be opened.");
                                return;
                            }
                            logo = loaded;
                            logoName = loadedName;
                            screen.ok("Logo chosen: " + logoName
                                + ", " + logo.getWidth() + " by "
                                + logo.getHeight() + " pixels. "
                                + "Preview to check its place.");
                        }});
                }}, "bcw-logo-load").start();
        }

        /** Decode with EXIF rotation applied, bounded size so
         *  a huge photo cannot exhaust memory. */
        static Bitmap decode(MainActivity act, Uri uri,
                int maxSide) {
            try {
                BitmapFactory.Options bounds =
                    new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                InputStream in =
                    act.getContentResolver().openInputStream(uri);
                if (in == null) return null;
                BitmapFactory.decodeStream(in, null, bounds);
                in.close();
                int sample = 1;
                while (bounds.outWidth / sample > maxSide
                        || bounds.outHeight / sample > maxSide) {
                    sample *= 2;
                }
                BitmapFactory.Options opts =
                    new BitmapFactory.Options();
                opts.inSampleSize = sample;
                in = act.getContentResolver().openInputStream(uri);
                if (in == null) return null;
                Bitmap bmp = BitmapFactory.decodeStream(
                    in, null, opts);
                in.close();
                if (bmp == null) return null;
                // Apply the camera's EXIF rotation so the
                // picture is upright as taken.
                try {
                    InputStream exifIn = act.getContentResolver()
                        .openInputStream(uri);
                    if (exifIn != null) {
                        ExifInterface exif =
                            new ExifInterface(exifIn);
                        int orientation = exif.getAttributeInt(
                            ExifInterface.TAG_ORIENTATION,
                            ExifInterface.ORIENTATION_NORMAL);
                        exifIn.close();
                        Matrix m = new Matrix();
                        switch (orientation) {
                            case ExifInterface
                                    .ORIENTATION_ROTATE_90:
                                m.postRotate(90); break;
                            case ExifInterface
                                    .ORIENTATION_ROTATE_180:
                                m.postRotate(180); break;
                            case ExifInterface
                                    .ORIENTATION_ROTATE_270:
                                m.postRotate(270); break;
                            case ExifInterface
                                    .ORIENTATION_FLIP_HORIZONTAL:
                                m.postScale(-1, 1); break;
                            case ExifInterface
                                    .ORIENTATION_FLIP_VERTICAL:
                                m.postScale(1, -1); break;
                            default: break;
                        }
                        if (!m.isIdentity()) {
                            Bitmap rotated = Bitmap
                                .createBitmap(bmp, 0, 0,
                                    bmp.getWidth(),
                                    bmp.getHeight(), m, true);
                            if (rotated != bmp) {
                                bmp.recycle();
                                bmp = rotated;
                            }
                        }
                    }
                } catch (Exception ignored) {}
                return bmp;
            } catch (Exception e) {
                return null;
            }
        }

        static String displayName(MainActivity act, Uri uri) {
            String name = null;
            try {
                android.database.Cursor c = act
                    .getContentResolver().query(uri,
                        new String[]{android.provider
                            .OpenableColumns.DISPLAY_NAME},
                        null, null, null);
                if (c != null) {
                    if (c.moveToFirst()) name = c.getString(0);
                    c.close();
                }
            } catch (Exception ignored) {}
            if (name == null || name.isEmpty()) {
                name = uri.getLastPathSegment();
            }
            return name == null ? "picture" : name;
        }

        static Bitmap thumb(Bitmap bmp) {
            int max = 900;
            if (bmp.getWidth() <= max
                    && bmp.getHeight() <= max) {
                return bmp;
            }
            double scale = Math.min((double) max / bmp.getWidth(),
                (double) max / bmp.getHeight());
            return Bitmap.createScaledBitmap(bmp,
                Math.max(1, (int) (bmp.getWidth() * scale)),
                Math.max(1, (int) (bmp.getHeight() * scale)),
                true);
        }

        int parseInt(EditText field, int fallback) {
            try {
                return Integer.parseInt(
                    field.getText().toString().trim());
            } catch (Exception e) {
                return fallback;
            }
        }

        int[] targetSize() {
            Preset p = PRESETS[Math.max(0, Math.min(
                PRESETS.length - 1,
                presetSpin.getSelectedItemPosition()))];
            if (p.w > 0) return new int[]{p.w, p.h};
            int w = parseInt(widthField, 1280);
            int h = parseInt(heightField, 720);
            w = Math.max(16, Math.min(8000, w));
            h = Math.max(16, Math.min(8000, h));
            return new int[]{w, h};
        }

        void rememberSettings() {
            prefs.edit()
                .putInt("preset",
                    presetSpin.getSelectedItemPosition())
                .putInt("width", parseInt(widthField, 1280))
                .putInt("height", parseInt(heightField, 720))
                .putInt("fit", fitSpin.getSelectedItemPosition())
                .putInt("crop",
                    cropSpin.getSelectedItemPosition())
                .putInt("bg",
                    bgColourSpin.getSelectedItemPosition())
                .putInt("text_pos",
                    textPosSpin.getSelectedItemPosition())
                .putInt("text_size",
                    parseInt(textSizeField, 10))
                .putInt("text_colour",
                    textColourSpin.getSelectedItemPosition())
                .putBoolean("text_bg", textBgBox.isChecked())
                .putInt("logo_pos",
                    logoPosSpin.getSelectedItemPosition())
                .putInt("logo_size",
                    parseInt(logoSizeField, 20))
                .putInt("format",
                    formatSpin.getSelectedItemPosition())
                .putInt("quality",
                    parseInt(qualityField, 90))
                .putString("prefix", nameField.getText() == null
                    ? "BCW" : nameField.getText().toString())
                .putInt("place",
                    placeSpin.getSelectedItemPosition())
                .apply();
        }

        /** Render the result and speak every warning. Returns
         *  false when there is nothing to render. */
        boolean render(boolean announce) {
            if (source == null) {
                screen.err("Pick a picture first.");
                return false;
            }
            rememberSettings();
            int[] size = targetSize();
            int tw = size[0], th = size[1];
            Preset preset = PRESETS[Math.max(0, Math.min(
                PRESETS.length - 1,
                presetSpin.getSelectedItemPosition()))];
            StringBuilder warn = new StringBuilder();
            if (!preset.note.isEmpty()) {
                warn.append(preset.note).append(' ');
            }
            // Source after rotate/flip.
            Bitmap work = source;
            if (rotateDegrees != 0 || flipH || flipV) {
                Matrix m = new Matrix();
                if (flipH) m.postScale(-1, 1);
                if (flipV) m.postScale(1, -1);
                if (rotateDegrees != 0) {
                    m.postRotate(rotateDegrees);
                }
                work = Bitmap.createBitmap(source, 0, 0,
                    source.getWidth(), source.getHeight(),
                    m, true);
            }
            if (tw > work.getWidth() * 1.5
                    || th > work.getHeight() * 1.5) {
                warn.append("Warning: the new size is much "
                    + "bigger than your picture, so it will "
                    + "look soft or blurry. ");
            }
            Bitmap out = Bitmap.createBitmap(tw, th,
                Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(out);
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG
                | Paint.FILTER_BITMAP_FLAG);
            int fit = fitSpin.getSelectedItemPosition();
            if (fit == 1) {
                canvas.drawColor(COLOUR_VALUES[Math.max(0,
                    Math.min(COLOUR_VALUES.length - 1,
                        bgColourSpin
                            .getSelectedItemPosition()))]);
                double scale = Math.min(
                    (double) tw / work.getWidth(),
                    (double) th / work.getHeight());
                int dw = (int) Math.round(
                    work.getWidth() * scale);
                int dh = (int) Math.round(
                    work.getHeight() * scale);
                RectF dest = new RectF((tw - dw) / 2f,
                    (th - dh) / 2f, (tw + dw) / 2f,
                    (th + dh) / 2f);
                canvas.drawBitmap(work, null, dest, paint);
                if (dw < tw || dh < th) {
                    warn.append("The whole picture is kept, "
                        + "with background colour filling the "
                        + "empty space. ");
                }
            } else if (fit == 2) {
                double srcAspect = (double) work.getWidth()
                    / work.getHeight();
                double dstAspect = (double) tw / th;
                if (Math.abs(srcAspect - dstAspect)
                        / dstAspect > 0.05) {
                    warn.append("Warning: stretching changes "
                        + "the shape. Faces and circles will "
                        + "look wider or taller than real. ");
                }
                canvas.drawBitmap(work, null,
                    new RectF(0, 0, tw, th), paint);
            } else {
                // Fill and crop.
                double scale = Math.max(
                    (double) tw / work.getWidth(),
                    (double) th / work.getHeight());
                int cropW = (int) Math.round(tw / scale);
                int cropH = (int) Math.round(th / scale);
                cropW = Math.min(cropW, work.getWidth());
                cropH = Math.min(cropH, work.getHeight());
                int pos = cropSpin.getSelectedItemPosition();
                int left = (work.getWidth() - cropW) / 2;
                int top = (work.getHeight() - cropH) / 2;
                if (pos == 1 || pos == 5 || pos == 7) left = 0;
                if (pos == 2 || pos == 6 || pos == 8) {
                    left = work.getWidth() - cropW;
                }
                if (pos == 3 || pos == 5 || pos == 6) top = 0;
                if (pos == 4 || pos == 7 || pos == 8) {
                    top = work.getHeight() - cropH;
                }
                Rect srcRect = new Rect(left, top,
                    left + cropW, top + cropH);
                canvas.drawBitmap(work, srcRect,
                    new RectF(0, 0, tw, th), paint);
                int cutX = work.getWidth() - cropW;
                int cutY = work.getHeight() - cropH;
                if (cutX > work.getWidth() / 20
                        || cutY > work.getHeight() / 20) {
                    warn.append("Crop note: parts of the "
                        + "picture edges are cut off to fill "
                        + "this size. The kept part is the "
                        + CROP_POSITIONS[pos].toLowerCase(
                            Locale.US)
                        + " of your picture. ");
                }
            }
            if (work != source) work.recycle();

            renderedTextBox = drawText(canvas, tw, th, warn);
            renderedLogoBox = drawLogo(canvas, tw, th, warn);
            checkPlacementWarnings(preset, tw, th, warn);

            int format = formatSpin.getSelectedItemPosition();
            if (format == 0) {
                warn.append("JPEG note: transparency becomes "
                    + "solid, and saving again and again slowly "
                    + "lowers quality. Keep your original "
                    + "picture safe. ");
            }
            rendered = out;
            // Preview copy, optionally with the banner safe
            // area frame (never part of the saved file).
            Bitmap shown = thumb(out);
            if (preset.w == 2560 && preset.h == 1440
                    && safeGuideBox.isChecked()) {
                shown = shown.copy(Bitmap.Config.ARGB_8888,
                    true);
                Canvas c = new Canvas(shown);
                double sx = (double) shown.getWidth() / tw;
                double sy = (double) shown.getHeight() / th;
                RectF safe = bannerSafeArea(tw, th);
                Paint frame = new Paint();
                frame.setStyle(Paint.Style.STROKE);
                frame.setStrokeWidth(Math.max(3f,
                    shown.getWidth() / 200f));
                frame.setColor(Color.YELLOW);
                c.drawRect((float) (safe.left * sx),
                    (float) (safe.top * sy),
                    (float) (safe.right * sx),
                    (float) (safe.bottom * sy), frame);
            }
            preview.setImageBitmap(shown);
            String warnings = warn.toString().trim();
            warningLine.setText(warnings.isEmpty()
                ? "No warnings. The picture fits this size."
                : warnings);
            if (announce) {
                screen.ok("Preview ready. Result size " + tw
                    + " by " + th + " pixels. "
                    + (warnings.isEmpty()
                        ? "No warnings."
                        : "Warnings: " + warnings));
            }
            return true;
        }

        static RectF bannerSafeArea(int tw, int th) {
            float safeW = 1546f * tw / 2560f;
            float safeH = 423f * th / 1440f;
            return new RectF((tw - safeW) / 2f,
                (th - safeH) / 2f, (tw + safeW) / 2f,
                (th + safeH) / 2f);
        }

        RectF positionBox(int pos, float boxW, float boxH,
                int tw, int th) {
            float marginX = tw * 0.04f;
            float marginY = th * 0.04f;
            float x, y;
            switch (pos) {
                case 1: x = marginX; y = marginY; break;
                case 2: x = (tw - boxW) / 2f; y = marginY; break;
                case 3: x = tw - boxW - marginX;
                    y = marginY; break;
                case 4: x = marginX;
                    y = (th - boxH) / 2f; break;
                case 5: x = tw - boxW - marginX;
                    y = (th - boxH) / 2f; break;
                case 6: x = marginX;
                    y = th - boxH - marginY; break;
                case 7: x = (tw - boxW) / 2f;
                    y = th - boxH - marginY; break;
                case 8: x = tw - boxW - marginX;
                    y = th - boxH - marginY; break;
                default: x = (tw - boxW) / 2f;
                    y = (th - boxH) / 2f; break;
            }
            return new RectF(x, y, x + boxW, y + boxH);
        }

        RectF drawText(Canvas canvas, int tw, int th,
                StringBuilder warn) {
            String text = textField.getText() == null ? ""
                : textField.getText().toString().trim();
            if (text.isEmpty()) return null;
            int sizePct = Math.max(2, Math.min(40,
                parseInt(textSizeField, 10)));
            float textSize = th * sizePct / 100f;
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            paint.setTypeface(Typeface.DEFAULT_BOLD);
            paint.setTextSize(textSize);
            paint.setColor(COLOUR_VALUES[Math.max(0,
                Math.min(COLOUR_VALUES.length - 1,
                    textColourSpin.getSelectedItemPosition()))]);
            // Wrap into lines that fit 92 percent of width.
            float maxWidth = tw * 0.92f;
            java.util.List<String> lines =
                new java.util.ArrayList<String>();
            StringBuilder line = new StringBuilder();
            for (String word : text.split("\\s+")) {
                String trial = line.length() == 0 ? word
                    : line + " " + word;
                if (paint.measureText(trial) > maxWidth
                        && line.length() > 0) {
                    lines.add(line.toString());
                    line = new StringBuilder(word);
                } else {
                    line = new StringBuilder(trial);
                }
            }
            if (line.length() > 0) lines.add(line.toString());
            float lineHeight = textSize * 1.25f;
            float boxH = lineHeight * lines.size();
            float boxW = 0;
            for (String l : lines) {
                boxW = Math.max(boxW, paint.measureText(l));
            }
            if (boxW > maxWidth) {
                warn.append("Warning: one word is wider than "
                    + "the picture and will be cut at the "
                    + "edges. Make the word size smaller. ");
            }
            if (lines.size() > 3) {
                warn.append("Warning: the words take "
                    + lines.size() + " lines and cover much "
                    + "of the picture. Shorter words or a "
                    + "smaller size usually read better, "
                    + "especially on thumbnails. ");
            }
            if (sizePct < 6) {
                warn.append("Warning: the words are small. "
                    + "On a phone list they may be unreadable. ");
            }
            RectF box = positionBox(
                textPosSpin.getSelectedItemPosition(),
                boxW, boxH, tw, th);
            if (textBgBox.isChecked()) {
                Paint bg = new Paint();
                bg.setColor(Color.argb(170, 0, 0, 0));
                float pad = textSize * 0.25f;
                canvas.drawRect(box.left - pad, box.top - pad,
                    box.right + pad, box.bottom + pad, bg);
            }
            Paint.FontMetrics fm = paint.getFontMetrics();
            float y = box.top - fm.ascent;
            for (String l : lines) {
                float x = box.left
                    + (boxW - paint.measureText(l)) / 2f;
                canvas.drawText(l, x, y, paint);
                y += lineHeight;
            }
            return box;
        }

        RectF drawLogo(Canvas canvas, int tw, int th,
                StringBuilder warn) {
            if (logo == null) return null;
            int pct = Math.max(2, Math.min(90,
                parseInt(logoSizeField, 20)));
            float boxW = tw * pct / 100f;
            float boxH = boxW * logo.getHeight()
                / Math.max(1, logo.getWidth());
            if (boxH > th * 0.9f) {
                boxH = th * 0.9f;
                boxW = boxH * logo.getWidth()
                    / Math.max(1, logo.getHeight());
                warn.append("Logo note: the logo was made "
                    + "smaller so it fits the height. ");
            }
            RectF box = positionBox(
                logoPosSpin.getSelectedItemPosition(),
                boxW, boxH, tw, th);
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG
                | Paint.FILTER_BITMAP_FLAG);
            canvas.drawBitmap(logo, null, box, paint);
            return box;
        }

        void checkPlacementWarnings(Preset preset, int tw,
                int th, StringBuilder warn) {
            boolean banner = preset.w == 2560
                && preset.h == 1440;
            boolean thumbnail = th > 0
                && Math.abs((double) tw / th - 16.0 / 9) < 0.01
                && tw >= 1280;
            boolean profile = preset.w == 800
                && preset.h == 800;
            if (banner) {
                RectF safe = bannerSafeArea(tw, th);
                if (renderedTextBox != null
                        && !safe.contains(renderedTextBox)) {
                    warn.append("Banner warning: your words "
                        + "are partly outside the safe area, "
                        + "so phones will cut them off. Put "
                        + "words in the centre. ");
                }
                if (renderedLogoBox != null
                        && !safe.contains(renderedLogoBox)) {
                    warn.append("Banner warning: your logo "
                        + "is partly outside the safe area, "
                        + "so phones will cut it off. Put "
                        + "the logo in the centre area. ");
                }
                if (renderedTextBox != null
                        && safe.contains(renderedTextBox)
                        && (renderedLogoBox == null
                            || safe.contains(renderedLogoBox))) {
                    warn.append("Good: words and logo are "
                        + "inside the banner safe area. ");
                }
            }
            if (thumbnail) {
                RectF stamp = new RectF(tw * 0.78f,
                    th * 0.82f, tw, th);
                if ((renderedTextBox != null
                        && RectF.intersects(renderedTextBox,
                            stamp))
                        || (renderedLogoBox != null
                            && RectF.intersects(
                                renderedLogoBox, stamp))) {
                    warn.append("Thumbnail warning: words or "
                        + "logo sit in the bottom right "
                        + "corner, where YouTube shows the "
                        + "video length over them. ");
                }
            }
            if (profile) {
                float r = Math.min(tw, th) / 2f;
                RectF circleBox = new RectF(tw / 2f - r * 0.72f,
                    th / 2f - r * 0.72f, tw / 2f + r * 0.72f,
                    th / 2f + r * 0.72f);
                if ((renderedTextBox != null
                        && !circleBox.contains(renderedTextBox))
                        || (renderedLogoBox != null
                            && !circleBox.contains(
                                renderedLogoBox))) {
                    warn.append("Profile warning: words or "
                        + "logo reach toward the corners, "
                        + "which the circle display cuts off. "
                        + "Keep them near the centre. ");
                }
            }
            if (renderedTextBox != null
                    && renderedLogoBox != null
                    && RectF.intersects(renderedTextBox,
                        renderedLogoBox)) {
                warn.append("Warning: the logo overlaps the "
                    + "words. Move one of them to another "
                    + "position. ");
            }
        }

        Uri lastSavedUri;
        String lastSavedName = "";

        void save() {
            if (!render(false)) return;
            final Bitmap out = rendered;
            final int format =
                formatSpin.getSelectedItemPosition();
            final int quality = Math.max(10, Math.min(100,
                parseInt(qualityField, 90)));
            final String ext = format == 1 ? ".png"
                : format == 2 ? ".webp" : ".jpg";
            final String mime = format == 1 ? "image/png"
                : format == 2 ? "image/webp" : "image/jpeg";
            final String name = stamp(nameField.getText()
                == null ? "BCW"
                : nameField.getText().toString(), ext);
            // SAVE_PLACES order differs from MediaCapture:
            // 0 Pictures, 1 Downloads, 2 app folder.
            int chosen = placeSpin.getSelectedItemPosition();
            final int place = chosen == 0 ? 1
                : chosen == 1 ? 2 : 0;
            screen.info("Saving picture, please wait");
            new Thread(new Runnable() {
                public void run() {
                    try {
                        File temp = File.createTempFile(
                            "bcw-picture-", ext,
                            act.getCacheDir());
                        FileOutputStream os =
                            new FileOutputStream(temp);
                        Bitmap.CompressFormat cf = format == 1
                            ? Bitmap.CompressFormat.PNG
                            : format == 2
                                ? (Build.VERSION.SDK_INT >= 30
                                    ? Bitmap.CompressFormat
                                        .WEBP_LOSSY
                                    : Bitmap.CompressFormat.WEBP)
                                : Bitmap.CompressFormat.JPEG;
                        boolean ok = out.compress(cf, quality,
                            os);
                        os.close();
                        if (!ok) throw new Exception(
                            "compress failed");
                        long bytes = temp.length();
                        MediaCapture.Published pub =
                            MediaCapture.publish(act, temp, name,
                                mime, place, "photo");
                        final MediaCapture.Published done = pub;
                        final long size = bytes;
                        act.runOnUiThread(new Runnable() {
                            public void run() {
                                lastSavedUri = done.uri;
                                lastSavedName = done.name;
                                String mb = String.format(
                                    Locale.US, "%.1f",
                                    size / 1048576.0);
                                String extra = "";
                                Preset p = PRESETS[Math.max(0,
                                    Math.min(PRESETS.length - 1,
                                        presetSpin
                                            .getSelectedItemPosition()))];
                                if (p.w == 2560 && size
                                        > 6L * 1024 * 1024) {
                                    extra = " Warning: this "
                                        + "banner is over 6 MB, "
                                        + "YouTube may refuse "
                                        + "it. Save as JPEG or "
                                        + "lower the quality.";
                                }
                                if (p.w == 1280 && p.h == 720
                                        && size > 2L * 1024
                                            * 1024) {
                                    extra = " Warning: this "
                                        + "thumbnail is over "
                                        + "2 MB. Save as JPEG or "
                                        + "lower the quality.";
                                }
                                screen.ok("Picture saved. "
                                    + done.name + ", " + mb
                                    + " MB, in " + done.location
                                    + "." + extra);
                            }});
                    } catch (Exception e) {
                        act.runOnUiThread(new Runnable() {
                            public void run() {
                                screen.err("The picture could "
                                    + "not be saved. Try the "
                                    + "BCW app folder, or a "
                                    + "smaller size.");
                            }});
                    }
                }}, "bcw-picture-save").start();
        }

        void shareLast() {
            if (lastSavedUri == null) {
                screen.info("Save the picture first, then "
                    + "share it from here.");
                return;
            }
            try {
                Intent intent = new Intent(Intent.ACTION_SEND);
                intent.setType("image/*");
                intent.putExtra(Intent.EXTRA_STREAM,
                    lastSavedUri);
                intent.addFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION);
                act.startActivity(Intent.createChooser(intent,
                    "Share picture"));
            } catch (Exception e) {
                screen.err("No app found to share with.");
            }
        }

        static String stamp(String prefix, String ext) {
            String p = prefix == null ? "" : prefix.trim()
                .replaceAll("[^A-Za-z0-9 _-]", "").trim();
            if (p.isEmpty()) p = "BCW";
            String ts = new java.text.SimpleDateFormat(
                "yyyyMMdd-HHmmss", Locale.US)
                .format(new java.util.Date());
            return p + " " + ts + ext;
        }
    }
}
