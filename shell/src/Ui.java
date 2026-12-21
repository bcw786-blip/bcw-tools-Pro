package __PACKAGE__;

import android.graphics.Color;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.Typeface;
import android.os.Build;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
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


    // ---------- Dark mode (owner request 2026-12-17) ----------
    // Beautiful near-black background with light text for sighted
    // users; the default light theme is unchanged. Choice is
    // remembered in bcw_dark_mode and applies to every native
    // screen (tools, chat, reader, admin) because display()
    // re-colours the whole view tree each time a screen shows.
    public static boolean dark(Context ctx) {
        return ctx.getSharedPreferences("bcw_native", Context.MODE_PRIVATE)
            .getBoolean("bcw_dark_mode", false);
    }
    public static void setDark(Context ctx, boolean on) {
        ctx.getSharedPreferences("bcw_native", Context.MODE_PRIVATE).edit()
            .putBoolean("bcw_dark_mode", on).apply();
    }
    public static int bgColor(Context ctx) {
        return dark(ctx) ? Color.rgb(5, 7, 10) : Color.WHITE;
    }
    private static int textColor(Context ctx) {
        return dark(ctx) ? Color.rgb(245, 247, 250) : Color.BLACK;
    }
    private static int mutedColor(Context ctx) {
        return dark(ctx) ? Color.rgb(174, 185, 198) : Color.DKGRAY;
    }
    /** Safe remote accent colour (Extra controls). */
    public static int accentColor(Context ctx) {
        String accent = InterfaceConfig.interfaceAccent(ctx);
        boolean dark = dark(ctx);
        if ("green".equals(accent)) {
            return dark ? Color.rgb(126, 226, 160)
                : Color.rgb(0, 110, 0);
        }
        if ("blue".equals(accent)) {
            return dark ? Color.rgb(122, 184, 255)
                : Color.rgb(0, 70, 160);
        }
        if ("purple".equals(accent)) {
            return dark ? Color.rgb(210, 170, 255)
                : Color.rgb(105, 45, 160);
        }
        if ("orange".equals(accent)) {
            return dark ? Color.rgb(255, 190, 120)
                : Color.rgb(170, 80, 0);
        }
        return dark ? Color.rgb(122, 184, 255)
            : Color.rgb(0, 110, 0);
    }
    private static int cornerDp(Context ctx) {
        String corners = InterfaceConfig.buttonCorners(ctx);
        if ("square".equals(corners)) return 2;
        if ("pill".equals(corners)) return 32;
        return 14;
    }
    private static GradientDrawable surface(Context ctx, int fill,
            int stroke) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp((MainActivity) ctx, cornerDp(ctx)));
        d.setStroke(dp((MainActivity) ctx, 1), stroke);
        return d;
    }
    /** Re-colour a whole screen tree for the current theme. */
    public static void applyTheme(View v) {
        if (v == null) return;
        Context ctx = v.getContext();
        boolean dark = dark(ctx);
        Object tag = v.getTag();
        if (v instanceof Button) {
            Button b = (Button) v;
            if (dark) {
                b.setBackground(surface(ctx, Color.rgb(23, 29, 38),
                    accentColor(ctx)));
                b.setTextColor(Color.rgb(245, 247, 250));
            } else if ("default".equals(
                    InterfaceConfig.interfaceAccent(ctx))
                    && "rounded".equals(
                        InterfaceConfig.buttonCorners(ctx))) {
                b.setBackgroundResource(android.R.drawable.btn_default);
                b.setTextColor(Color.BLACK);
            } else {
                b.setBackground(surface(ctx, Color.WHITE,
                    accentColor(ctx)));
                b.setTextColor(Color.BLACK);
            }
        } else if (v instanceof EditText) {
            EditText e = (EditText) v;
            if (dark) {
                e.setBackground(surface(ctx, Color.rgb(16, 21, 29),
                    Color.rgb(46, 58, 74)));
                e.setTextColor(Color.rgb(245, 247, 250));
                e.setHintTextColor(Color.rgb(138, 150, 165));
            } else {
                e.setBackgroundResource(android.R.drawable.edit_text);
                e.setTextColor(Color.BLACK);
                e.setHintTextColor(Color.GRAY);
            }
        } else if (v instanceof CheckBox) {
            CheckBox c = (CheckBox) v;
            c.setTextColor(textColor(ctx));
            if (android.os.Build.VERSION.SDK_INT >= 21) {
                c.setButtonTintList(ColorStateList.valueOf(
                    accentColor(ctx)));
            }
        } else if (v instanceof TextView) {
            TextView t = (TextView) v;
            if ("bcw_ok".equals(tag)) {
                t.setTextColor(dark ? Color.rgb(126, 226, 160)
                    : Color.rgb(0, 110, 0));
            } else if ("bcw_err".equals(tag)) {
                t.setTextColor(dark ? Color.rgb(255, 154, 154)
                    : Color.rgb(180, 0, 0));
            } else if ("bcw_muted".equals(tag)) {
                t.setTextColor(mutedColor(ctx));
            } else if ("bcw_heading".equals(tag)) {
                t.setTextColor(accentColor(ctx));
            } else {
                t.setTextColor(textColor(ctx));
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                applyTheme(g.getChildAt(i));
            }
        }
    }
    /**
     * "Dark mode" / "Light mode" toggle button, placed next to the
     * Language button. Tapping flips the theme, remembers it, and
     * re-renders the same screen in the new theme.
     */
    public static void addThemeButton(final Screen screen,
                                      final Factory rerender) {
        final MainActivity act = screen.act;
        boolean on = dark(act);
        screen.button(on ? "Light mode" : "Dark mode", new Action() {
            public void run() { toggleTheme(act, rerender); }
        });
    }

    public static void toggleTheme(final MainActivity act,
                                   final Factory rerender) {
        setDark(act, !dark(act));
        act.replaceCurrent(rerender.create());
        act.announceCurrent(dark(act) ? "Dark mode on." : "Light mode on.");
    }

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
        // A fault in one button must never throw the member out
        // of the app (owner voice-room crash 2026-12-18): log it
        // and stay on the screen.
        Runnable safe = new Runnable() {
            public void run() {
                try { action.run(); }
                catch (Throwable t) {
                    android.util.Log.e("BCW", "button action failed", t);
                }
            }
        };
        if (!v.post(safe)) safe.run();
    }

    /**
     * Pin explicit swipe order: `view` is traversed right after
     * `after`, whatever the geometry. Without this, screen readers
     * (TalkBack, Jieshuo, CSR, Samsung) infer order from on-screen
     * positions inside the ScrollView; on small screens, large
     * font/display scaling, or with the keyboard open, a section
     * below the fold can be paged over entirely and never reached
     * by swiping (the registration gender selector, 2026-12-18).
     * Views here are programmatic and start with NO_ID, and the
     * traversal APIs key on view id, so assign ids first.
     */
    public static void traversalAfter(View view, View after) {
        if (view == null || after == null || view == after) return;
        if (after.getId() == View.NO_ID) {
            after.setId(View.generateViewId());
        }
        if (view.getId() == View.NO_ID) {
            view.setId(View.generateViewId());
        }
        view.setImportantForAccessibility(
            View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        if (Build.VERSION.SDK_INT >= 22) {
            view.setAccessibilityTraversalAfter(after.getId());
        }
    }

    /**
     * Move accessibility (screen-reader) focus to a view and scroll
     * it into sight, hiding the keyboard first so the target is not
     * covered and the swipe area is the full screen again. Plain
     * requestFocus() alone moves only input focus, which several
     * screen readers do not follow. delayMs lets a just-announced
     * error finish speaking before the focus change speaks the
     * target's label over it.
     */
    public static void focusForAccessibility(final View view,
                                             long delayMs) {
        if (view == null) return;
        view.setFocusable(true);
        view.setImportantForAccessibility(
            View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        try {
            InputMethodManager imm = (InputMethodManager)
                view.getContext().getSystemService(
                    Context.INPUT_METHOD_SERVICE);
            if (imm != null && view.getWindowToken() != null) {
                imm.hideSoftInputFromWindow(view.getWindowToken(), 0);
            }
        } catch (Exception ignored) {}
        Runnable move = new Runnable() {
            public void run() {
                view.requestFocus();
                view.performAccessibilityAction(
                    AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS,
                    null);
            }
        };
        if (delayMs > 0) view.postDelayed(move, delayMs);
        else view.post(move);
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

    public static int dp(MainActivity act, int value) {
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
        /** Fixed bottom bar (owner 2026-12-21): when set, the
         *  screen content scrolls above it and this bar stays at
         *  the bottom, just above the phone navigation buttons,
         *  like WhatsApp. Used by Public chat and the Voice Room
         *  (edit box + control line). Null on ordinary screens. */
        public View bottomBar;
        /** Fixed area under the header (Voice Room mic seats). */
        public View fixedTop;
        /** Top-left Back button (owner 2026-12-21): every
         *  screen's Back sits at the top left corner like a
         *  navigate button, never at the bottom. Plain
         *  screen.button("Back", ...) calls are folded into
         *  this button instead of adding a bottom button. */
        public final Button topBackButton;
        private final LinearLayout headerRow;
        private final TextView taglineView;
        private LinearLayout fixedHeader;
        private Action topBackAction;
        private TextView statusView;

        public Screen(MainActivity act, String title) {
            this.act = act;
            root = new LinearLayout(act);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setSoundEffectsEnabled(true);
            root.setBackgroundColor(bgColor(act));
            int pad = dp(act, 20);
            root.setPadding(pad, pad, pad, dp(act, 40));
            headingView = headingText(act, title, 22);
            headingView.setMaxLines(1);
            headingView.setSingleLine(true);
            headerRow = new LinearLayout(act);
            headerRow.setOrientation(LinearLayout.HORIZONTAL);
            headerRow.setGravity(Gravity.CENTER_VERTICAL);
            topBackButton = makeButton(act, "\u2039 Back", 0,
                new Action() {
                    public void run() {
                        if (topBackAction != null) {
                            topBackAction.run();
                        } else {
                            act.navBack();
                        }
                    }
                });
            topBackButton.setContentDescription("Back");
            topBackButton.setTextSize(17);
            headerRow.addView(topBackButton,
                new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            LinearLayout.LayoutParams headingParams =
                new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            headingParams.leftMargin = dp(act, 10);
            headerRow.addView(headingView, headingParams);
            root.addView(headerRow, matchWrap(act, 0));
            // Blind Communication World tagline: permanent on every
            // screen, one swipe stop under the heading (heading keeps
            // first focus), small muted centred text.
            taglineView = lineText(act, TAGLINE);
            taglineView.setTextSize(14);
            taglineView.setTag("bcw_muted");
            taglineView.setTextColor(mutedColor(act));
            taglineView.setGravity(Gravity.CENTER);
            root.addView(taglineView, matchWrap(act, 2));
        }

        /**
         * Fixed header for chat-like screens (owner phone test
         * 2026-12-21): Back, heading, online count and More
         * options must NOT scroll away with the messages.
         * MainActivity puts this above the ScrollView whenever
         * the screen has a fixed bottom bar, so the layout is
         * fixed header / scrolling messages / fixed edit box.
         * Ordinary screens keep the header inside the scroll.
         */
        public LinearLayout fixedHeader() {
            if (fixedHeader == null) {
                fixedHeader = new LinearLayout(act);
                fixedHeader.setOrientation(LinearLayout.VERTICAL);
                fixedHeader.setBackgroundColor(bgColor(act));
                int pad = dp(act, 20);
                fixedHeader.setPadding(pad, pad, pad, dp(act, 4));
            }
            if (headerRow.getParent() != fixedHeader) {
                if (headerRow.getParent() != null) {
                    ((ViewGroup) headerRow.getParent())
                        .removeView(headerRow);
                }
                fixedHeader.addView(headerRow, matchWrap(act, 0));
            }
            if (taglineView.getParent() != fixedHeader) {
                if (taglineView.getParent() != null) {
                    ((ViewGroup) taglineView.getParent())
                        .removeView(taglineView);
                }
                fixedHeader.addView(taglineView, matchWrap(act, 2));
            }
            return fixedHeader;
        }
        /** Put the header back into the scrolling root (ordinary
         *  screens, and a chat screen redisplayed without a
         *  bottom bar). */
        public void restoreHeaderToRoot() {
            if (headerRow.getParent() != root) {
                if (headerRow.getParent() != null) {
                    ((ViewGroup) headerRow.getParent())
                        .removeView(headerRow);
                }
                root.addView(headerRow, 0, matchWrap(act, 0));
            }
            if (taglineView.getParent() != root) {
                if (taglineView.getParent() != null) {
                    ((ViewGroup) taglineView.getParent())
                        .removeView(taglineView);
                }
                root.addView(taglineView, 1, matchWrap(act, 2));
            }
        }

        /** Extra view in the header row, between the heading
         *  and the right side (Public chat online count). */
        public void setHeaderMiddle(View v) {
            headerRow.addView(v, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        /** Right-side header view (Public chat More options). */
        public void setHeaderRight(View v) {
            LinearLayout.LayoutParams lp =
                new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.leftMargin = dp(act, 8);
            headerRow.addView(v, lp);
        }

        public Screen add(View v) {
            root.addView(v, matchWrap(act, 10));
            return this;
        }
        public Screen add(View v, int topDp) {
            int margin = "compact".equals(
                    InterfaceConfig.buttonDensity(act))
                ? Math.max(2, topDp * 2 / 3) : topDp;
            root.addView(v, matchWrap(act, margin));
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
            subheadingStop(text);
            return this;
        }
        /** Same heading, returning the view so callers can pin its
         *  swipe order and move accessibility focus to it. */
        public TextView subheadingStop(String text) {
            TextView tv = headingText(act, text, 20);
            add(tv, 26);
            return tv;
        }
        /** Loading placeholder: visible for sighted users but NOT a
         *  swipe stop and never announced (owner complaint
         *  2026-12-18: "Loading. Please wait." on every page felt
         *  like a web page, not an app). Real content replaces it. */
        public TextView loading() {
            TextView tv = loadingText(act);
            add(tv);
            return tv;
        }
        /** Plain line, own swipe stop (detail fields, hints, messages). */
        public TextView line(String text) {
            TextView tv = lineText(act, text);
            add(tv);
            return tv;
        }
        public Screen hint(String text) {
            hintStop(text);
            return this;
        }
        /** Same hint, returning the view (swipe-order pinning). */
        public TextView hintStop(String text) {
            TextView tv = lineText(act, text);
            tv.setTextSize(15);
            tv.setTag("bcw_muted");
            tv.setTextColor(mutedColor(act));
            add(tv, 4);
            return tv;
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
            // Plain Back buttons fold into the top-left Back
            // button (owner 2026-12-21); their action is kept,
            // so special Back behaviour still runs. Choice
            // buttons like "Back, do not delete" stay in place.
            if ("Back".equals(label)
                    || (label != null
                        && label.startsWith("Back. "))) {
                topBackAction = action;
                topBackButton.setContentDescription(label);
                return topBackButton;
            }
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
        public void ok(String message) { placeStatus(); statusView.setTag("bcw_ok"); showStatus(message, dark(act) ? Color.rgb(126,226,160) : Color.rgb(0,110,0)); }
        public void info(String message) { placeStatus(); statusView.setTag("bcw_muted"); showStatus(message, mutedColor(act)); }
        public void err(String message) { placeStatus(); statusView.setTag("bcw_err"); showStatus(message, dark(act) ? Color.rgb(255,154,154) : Color.rgb(180,0,0)); }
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
            if (message.startsWith("Loading")) {
                // Loading is never an extra swipe or announcement.
                statusView.setFocusable(false);
                statusView.setImportantForAccessibility(
                    View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            } else {
                statusView.setFocusable(true);
                statusView.setImportantForAccessibility(
                    View.IMPORTANT_FOR_ACCESSIBILITY_YES);
                announce(message);
            }
        }
        /** Set status text without announcing (initial screen state). */
        public void statusQuiet(String message) {
            if (message == null || message.isEmpty()) return;
            placeStatus();
            statusView.setText(message);
            statusView.setTag("bcw_muted");
            statusView.setTextColor(mutedColor(act));
            statusView.setVisibility(View.VISIBLE);
        }
        public void announce(String message) {
            if (message != null && !message.isEmpty()) {
                root.announceForAccessibility(message);
            }
        }
        /**
         * Live download progress: a visible bar plus a percentage
         * line that is one swipe stop. The percentage updates on
         * every digit change (no 25-percent jumps). It never
         * announces by itself; only while TalkBack focus stays on
         * this line does each new percentage speak.
         */
        public ProgressLine progressLine(String label) {
            ProgressLine pl = new ProgressLine(act, label);
            add(pl.box, 10);
            return pl;
        }
        /** Disable a button while its request runs; always re-enable. */
        public void busy(final Button btn, boolean busy) {
            btn.setEnabled(!busy);
        }
    }

    public static final class ProgressLine {
        final LinearLayout box;
        private final ProgressBar bar;
        private final TextView text;
        private final String label;
        private int percent = -1;
        ProgressLine(MainActivity act, String label) {
            this.label = label;
            box = new LinearLayout(act);
            box.setOrientation(LinearLayout.VERTICAL);
            text = lineText(act, label + ": 0 percent");
            text.setContentDescription(label + ": 0 percent");
            box.addView(text, matchWrap(act, 0));
            bar = new ProgressBar(act, null,
                android.R.attr.progressBarStyleHorizontal);
            bar.setMax(100);
            bar.setProgress(0);
            bar.setImportantForAccessibility(
                View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            box.addView(bar, matchWrap(act, 6));
        }
        public void setPercent(int pct) {
            pct = Math.max(0, Math.min(100, pct));
            if (pct == percent) return;
            percent = pct;
            bar.setProgress(pct);
            String line = label + ": " + pct + " percent";
            text.setText(line);
            text.setContentDescription(line);
            // Speak only while the user's TalkBack focus is on
            // this line; never interrupt from elsewhere.
            if (text.isAccessibilityFocused()) {
                text.announceForAccessibility(line);
            }
        }
        public int percent() { return percent; }
        public void setVisible(boolean visible) {
            box.setVisibility(visible ? View.VISIBLE : View.GONE);
        }
    }

    /** WhatsApp-style compose row: edit box left, ONE button at
     *  its right in the same row (owner 2026-12-20). Swipe order
     *  stays messages, edit box, then that single button. */
    public static void composeRow(MainActivity act, Screen screen,
                                  EditText compose, Button btn) {
        int at = screen.root.indexOfChild(compose);
        screen.root.removeView(compose);
        screen.root.removeView(btn);
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.BOTTOM);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        row.addView(compose, cp);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
        bp.leftMargin = dp(act, 8);
        row.addView(btn, bp);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
        rp.topMargin = dp(act, 4);
        screen.root.addView(row, Math.max(0, at), rp);
    }

    /** A labelled edit box not added to a screen root (poll
     *  options are added one by one as the member writes). */
    public static EditText makeField(MainActivity act, String label,
            int inputType) {
        EditText input = new EditText(act);
        input.setInputType(inputType);
        input.setTextSize(18);
        input.setMinHeight(dp(act, 56));
        input.setContentDescription(label);
        input.setHint(label);
        input.setSoundEffectsEnabled(true);
        input.setSingleLine(inputType != INPUT_MULTILINE);
        return input;
    }

    /** Full-width layout params with a top margin, for dynamic
     *  boxes (poll options). */
    public static LinearLayout.LayoutParams matchWrapParams(
            MainActivity act, int topDp) {
        return matchWrap(act, topDp);
    }

    /** A button for a fixed bottom-bar row (not added to the
     *  scrolling root). Same look and label rules as makeButton. */
    public static Button barButton(final MainActivity act,
            String label, final Action action) {
        Button b = makeButton(act, label, 0, action);
        // Short visible text, full spoken label: a long label
        // (voice instructions) in a narrow bar button wrapped
        // into a full-height column and pushed the edit box up
        // (owner screenshot 2026-12-21, v2.9.5).
        b.setMaxLines(1);
        b.setSingleLine(true);
        b.setTextSize(16);
        if (label != null && label.startsWith("Voice message")) {
            b.setText("Voice");
            b.setContentDescription(label);
        } else if ("Send message".equals(label)
                || "Send reply".equals(label)
                || "Send voice note".equals(label)) {
            b.setText("Send");
            b.setContentDescription(label);
        } else if ("More options".equals(label)) {
            b.setText("More");
            b.setContentDescription(label);
        }
        return b;
    }
    /** Keep a bar button's short visible text after a label
     *  change, with the full label spoken. */
    public static void setBarLabel(Button b, String label) {
        if (b == null) return;
        b.setMaxLines(1);
        b.setSingleLine(true);
        if (label != null && label.startsWith("Voice message")) {
            b.setText("Voice");
        } else if ("Send message".equals(label)
                || "Send reply".equals(label)
                || "Send voice note".equals(label)) {
            b.setText("Send");
        } else if ("More options".equals(label)) {
            b.setText("More");
        } else {
            b.setText(label);
        }
        b.setContentDescription(label);
    }

    /** Horizontal row for a fixed bottom bar / control line.
     *  Children keep their left-to-right order for TalkBack
     *  swiping; callers add controls in speaking order and the
     *  last control sits at the far right end. */
    public static LinearLayout barRow(MainActivity act) {
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(act, 8), dp(act, 4), dp(act, 8),
            dp(act, 4));
        row.setBackgroundColor(bgColor(act));
        return row;
    }

    /** Layout params for a bar-row child: fixed width share. */
    public static LinearLayout.LayoutParams barParams(
            MainActivity act, float weight) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            0, dp(act, 56), weight);
        lp.leftMargin = dp(act, 4);
        lp.rightMargin = dp(act, 4);
        return lp;
    }

    /** Move TalkBack focus to a view (chat open: first unread). */
    public static void focusView(final View v) {
        if (v == null) return;
        v.post(new Runnable() {
            public void run() {
                v.requestFocus();
                v.performAccessibilityAction(
                    android.view.accessibility.AccessibilityNodeInfo
                        .ACTION_ACCESSIBILITY_FOCUS, null);
            }
        });
    }

    public static Button makeButton(final MainActivity act, String label,
            int iconRes, final Action action) {
        Button btn = new Button(act);
        btn.setText(label);
        // Only icon buttons pin the content description to the label
        // (icon stays decorative). Plain buttons keep speaking their
        // text, so later setText label changes (unread counts,
        // selected state) are always heard correctly.
        if (iconRes != 0) btn.setContentDescription(label);
        btn.setAllCaps(false);
        btn.setTextSize("large".equals(InterfaceConfig.textSize(act))
            ? 20 : 18);
        btn.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        btn.setMinHeight(dp(act, "compact".equals(
            InterfaceConfig.buttonDensity(act)) ? 50 : 56));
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
        tv.setTag("bcw_heading");
        tv.setTextColor(accentColor(act));
        tv.setTextSize(sizeSp + ("large".equals(
            InterfaceConfig.textSize(act)) ? 2 : 0));
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        if (Build.VERSION.SDK_INT >= 28) tv.setAccessibilityHeading(true);
        return tv;
    }
    /** Non-focusable, non-announced loading placeholder. */
    public static TextView loadingText(MainActivity act) {
        TextView tv = new TextView(act);
        tv.setText("Loading\u2026");
        tv.setTextSize(17);
        tv.setTag("bcw_muted");
        tv.setTextColor(mutedColor(act));
        tv.setFocusable(false);
        tv.setImportantForAccessibility(
            View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return tv;
    }
    static TextView lineText(MainActivity act, String text) {
        TextView tv = new TextView(act);
        tv.setText(text == null ? "" : text);
        tv.setTextSize("large".equals(InterfaceConfig.textSize(act))
            ? 19 : 17);
        tv.setTextColor(textColor(act));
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
