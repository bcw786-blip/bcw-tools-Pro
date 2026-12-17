package __PACKAGE__;

import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.Typeface;
import android.os.Build;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Native accessible UI framework: programmatic views only, no libraries.
 * Every screen is a vertical list inside a ScrollView. TalkBack rules
 * (the owner's specification, same as the web screens):
 *  - heading is an accessibility heading and takes focus on open
 *  - one button = one swipe stop, label speaks name + count together
 *  - detail fields are separate swipe stops (no per-field copy buttons)
 *  - every result is announced on the same screen, in plain words
 *  - a word before every number ("total 45 visits", "Page 1 of 3")
 */
public final class Ui {
    private Ui() {}

    /** Owner's permanent tagline, English + Urdu together. */
    public static final String TAGLINE =
        "Our thinking, your future \u00b7 \u06c1\u0645\u0627\u0631\u06cc \u0633\u0648\u0686\u060c \u0622\u067e \u06a9\u0627 \u0645\u0633\u062a\u0642\u0628\u0644";

    public interface Action { void run(); }

    /**
     * Run a click action AFTER Android reports the click.
     *
     * Root cause of the missing screen-reader click sound: Android's
     * View.performClick() runs the OnClickListener FIRST and only then
     * sends the TYPE_VIEW_CLICKED accessibility event. Our listeners
     * usually swap the whole screen immediately, removing the clicked
     * button from the window, so that click event was sent from a
     * detached view and dropped - the screen reader never learned a
     * click happened and never played its own click sound. Focus /
     * identification sounds were fine because those events fire while
     * the view is still attached.
     *
     * Posting the action to the next frame lets performClick() finish
     * and deliver TYPE_VIEW_CLICKED while the button is still attached;
     * the screen reader then plays its OWN click sound. No sound of
     * our own is added. soundEffectsEnabled stays true (the Android
     * default) so the system click preference is respected as usual.
     */
    public static void activate(final View v, final Action action) {
        if (!v.post(new Runnable() {
            public void run() { action.run(); }
        })) {
            action.run();
        }
    }

    public interface Factory { Screen create(); }

    public static final int INPUT_TEXT = InputType.TYPE_CLASS_TEXT;
    public static final int INPUT_EMAIL =
        InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS;
    public static final int INPUT_PHONE = InputType.TYPE_CLASS_PHONE;
    public static final int INPUT_PASSWORD =
        InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD;
    public static final int INPUT_NUMBER = InputType.TYPE_CLASS_NUMBER;
    public static final int INPUT_MULTILINE =
        InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
            | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES;

    private static int dp(MainActivity act, int value) {
        return Math.round(value * act.getResources().getDisplayMetrics().density);
    }
    private static LinearLayout.LayoutParams matchWrap(MainActivity act, int topDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(act, topDp);
        return p;
    }

    /** One native screen: heading + vertical list of controls. */
    public static final class Screen {
        public final MainActivity act;
        public final LinearLayout root;
        public final TextView headingView;
        /** Run when this screen is replaced/popped (stop polling). */
        public Runnable onHide;
        /** Run when Back returns to this screen (refresh counts/lists). */
        public Runnable onResume;
        /** If set, Back runs this instead of popping (e.g. location ask
         *  Back = "Not now", update screen Back = "Later"). */
        public Runnable onBack;
        private TextView statusView;

        public Screen(MainActivity act, String title) {
            this.act = act;
            root = new LinearLayout(act);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setSoundEffectsEnabled(true);
            int pad = dp(act, 20);
            root.setPadding(pad, pad, pad, dp(act, 40));
            headingView = headingText(act, title, 26);
            root.addView(headingView, matchWrap(act, 0));
            // Blind Communication World tagline: permanent on every
            // screen, one swipe stop under the heading (heading keeps
            // first focus), small muted centred text.
            TextView tagline = lineText(act, TAGLINE);
            tagline.setTextSize(14);
            tagline.setTextColor(Color.DKGRAY);
            tagline.setGravity(Gravity.CENTER);
            root.addView(tagline, matchWrap(act, 2));
        }

        public Screen add(View v) {
            root.addView(v, matchWrap(act, 10));
            return this;
        }
        public Screen add(View v, int topDp) {
            root.addView(v, matchWrap(act, topDp));
            return this;
        }
        /** Insert a view at a position (chat older messages, diag lists). */
        public void insertAt(int index, View v) {
            root.addView(v, index, matchWrap(act, 10));
        }
        public int childCount() { return root.getChildCount(); }
        public void remove(View v) { root.removeView(v); }

        /** Section heading (accessibility heading, own swipe stop). */
        public Screen subheading(String text) {
            return add(headingText(act, text, 20), 26);
        }
        /** Plain line, own swipe stop (detail fields, hints, messages). */
        public TextView line(String text) {
            TextView tv = lineText(act, text);
            add(tv);
            return tv;
        }
        public Screen hint(String text) {
            TextView tv = lineText(act, text);
            tv.setTextSize(15);
            tv.setTextColor(Color.DKGRAY);
            return add(tv, 4);
        }

        /** One-swipe button. Label must carry name + count/state together. */
        public Button button(String label, final Action action) {
            return button(label, 0, action);
        }

        /**
         * One-swipe button with a decorative system icon
         * (android.R.drawable.*) at the start, about 28dp. The icon
         * is a compound drawable, never its own swipe stop; the
         * content description stays exactly the label, so TalkBack
         * speaks name + count/description together, once.
         */
        public Button button(String label, int iconRes, final Action action) {
            Button btn = makeButton(act, label, iconRes, action);
            add(btn, 12);
            return btn;
        }

        /** Same button inside a dynamic box (search results, file
         *  lists) that is rebuilt without recreating the screen. */
        public Button buttonIn(LinearLayout parent, String label,
                int iconRes, final Action action) {
            Button btn = makeButton(act, label, iconRes, action);
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
            p.topMargin = dp(act, 12);
            parent.addView(btn, p);
            return btn;
        }

        /** Labelled field: label line, optional hint line, then the input.
         *  The input's content description is the label, so one swipe on
         *  the field speaks what to type. */
        public EditText field(String label, int inputType, String hint) {
            TextView labelView = lineText(act, label);
            labelView.setTypeface(Typeface.DEFAULT_BOLD);
            labelView.setTextSize(16);
            add(labelView, 18);
            if (hint != null && !hint.isEmpty()) hint(hint);
            EditText input = new EditText(act);
            input.setInputType(inputType);
            input.setTextSize(18);
            input.setMinHeight(dp(act, 56));
            input.setContentDescription(label);
            input.setSoundEffectsEnabled(true);
            input.setSingleLine(inputType != INPUT_MULTILINE);
            if (inputType == INPUT_MULTILINE) input.setMinLines(3);
            add(input, 4);
            return input;
        }
        public EditText field(String label, int inputType) {
            return field(label, inputType, null);
        }

        /** Checkbox with its full label; native checked state is spoken. */
        public CheckBox check(String label, boolean checked) {
            CheckBox box = new CheckBox(act);
            box.setText(label);
            box.setTextSize(17);
            box.setChecked(checked);
            box.setSoundEffectsEnabled(true);
            box.setMinHeight(dp(act, 52));
            add(box, 6);
            return box;
        }

        /** Put the status line here (near the buttons it reports on). */
        public Screen placeStatus() {
            if (statusView == null) {
                statusView = lineText(act, "");
                statusView.setVisibility(View.GONE);
                add(statusView, 14);
            }
            return this;
        }
        public void ok(String message) { showStatus(message, Color.rgb(0, 110, 0)); }
        public void info(String message) { showStatus(message, Color.DKGRAY); }
        public void err(String message) { showStatus(message, Color.rgb(180, 0, 0)); }
        private void showStatus(String message, int color) {
            if (message == null || message.isEmpty()) {
                if (statusView != null) {
                    statusView.setText("");
                    statusView.setVisibility(View.GONE);
                }
                return;
            }
            placeStatus();
            statusView.setText(message);
            statusView.setTextColor(color);
            statusView.setVisibility(View.VISIBLE);
            announce(message);
        }
        /** Set status text without announcing (initial screen state). */
        public void statusQuiet(String message) {
            if (message == null || message.isEmpty()) return;
            placeStatus();
            statusView.setText(message);
            statusView.setTextColor(Color.DKGRAY);
            statusView.setVisibility(View.VISIBLE);
        }
        public void announce(String message) {
            if (message != null && !message.isEmpty()) {
                root.announceForAccessibility(message);
            }
        }
        /** Disable a button while its request runs; always re-enable. */
        public void busy(final Button btn, boolean busy) {
            btn.setEnabled(!busy);
        }
    }

    private static Button makeButton(final MainActivity act, String label,
            int iconRes, final Action action) {
        Button btn = new Button(act);
        btn.setText(label);
        // Only icon buttons pin the content description to the label
        // (icon stays decorative). Plain buttons keep speaking their
        // text, so later setText label changes (unread counts,
        // selected state) are always heard correctly.
        if (iconRes != 0) btn.setContentDescription(label);
        btn.setAllCaps(false);
        btn.setTextSize(18);
        btn.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        btn.setMinHeight(dp(act, 56));
        int pad = dp(act, 16);
        btn.setPadding(pad, dp(act, 10), pad, dp(act, 10));
        btn.setSoundEffectsEnabled(true);
        applyIcon(act, btn, iconRes);
        btn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { activate(v, action); }
        });
        return btn;
    }

    /** Decorative ~28dp start icon; 0 = none. Never a swipe stop. */
    public static void applyIcon(MainActivity act, Button btn, int iconRes) {
        if (iconRes == 0) return;
        try {
            Drawable icon = act.getResources().getDrawable(iconRes, null);
            if (icon == null) return;
            int size = dp(act, 28);
            icon.setBounds(0, 0, size, size);
            btn.setCompoundDrawables(icon, null, null, null);
            btn.setCompoundDrawablePadding(dp(act, 12));
        } catch (Exception ignored) {
            // Icon is decoration only; the label still speaks.
        }
    }

    /** Keep text + content description in step after a label change. */
    public static void relabel(Button btn, String label) {
        btn.setText(label);
        btn.setContentDescription(label);
    }

    static TextView headingText(MainActivity act, String text, int sizeSp) {
        TextView tv = lineText(act, text);
        tv.setTextSize(sizeSp);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        if (Build.VERSION.SDK_INT >= 28) tv.setAccessibilityHeading(true);
        return tv;
    }
    static TextView lineText(MainActivity act, String text) {
        TextView tv = new TextView(act);
        tv.setText(text == null ? "" : text);
        tv.setTextSize(17);
        tv.setTextColor(Color.BLACK);
        tv.setFocusable(true);
        tv.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        return tv;
    }

    /** "total 45 visits" / "today 3 visits" — word before every number. */
    public static String count(String word, int n, String unit) {
        return word + " " + n + " " + unit;
    }
    public static String pageLine(int page, int totalPages, int total, String unit) {
        return "Page " + page + " of " + totalPages + ", total " + total + " " + unit;
    }
}
