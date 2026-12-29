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
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.WeakHashMap;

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
        // Default accent is BCW green in both themes (was
        // blue in dark, green in light: sighted users saw
        // two different brands).
        return dark ? Color.rgb(126, 226, 160)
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
                e.setHintTextColor(Color.rgb(95, 95, 95));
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

    /** Accessible confirmation for dangerous actions: message
     *  first, then Confirm and Cancel buttons. */
    public static void confirm(android.app.Activity act,
                               String message,
                               final Action onConfirm) {
        new android.app.AlertDialog.Builder(act)
            .setMessage(message)
            .setPositiveButton("Confirm",
                new android.content.DialogInterface
                    .OnClickListener() {
                    public void onClick(
                            android.content.DialogInterface d,
                            int which) {
                        onConfirm.run();
                    }
                })
            .setNegativeButton("Cancel", null)
            .show();
    }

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
        // Remember exactly which option was clicked, before the
        // action runs: if it opens a new screen, MainActivity
        // stores this on the navigation stack and Back returns
        // TalkBack focus to this same option, not to the top of
        // the screen (owner order 2026-12-22). Every button made
        // by makeButton/barButton/screen.button passes through
        // here, so no screen needs its own return-focus code.
        if (v != null && v.getContext() instanceof MainActivity) {
            ((MainActivity) v.getContext()).noteActivatedView(v);
        }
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

    /** Pin explicit swipe order: `view` is traversed right
     *  BEFORE `before` (one swipe back from `before` reaches
     *  `view`), whatever the geometry. Used for Cancel
     *  recording, which sits left of Send in swipe order
     *  (owner order 2026-12-24). */
    public static void traversalBefore(View view, View before) {
        if (view == null || before == null || view == before) return;
        if (before.getId() == View.NO_ID) {
            before.setId(View.generateViewId());
        }
        if (view.getId() == View.NO_ID) {
            view.setId(View.generateViewId());
        }
        view.setImportantForAccessibility(
            View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        if (Build.VERSION.SDK_INT >= 22) {
            view.setAccessibilityTraversalBefore(before.getId());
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

    // ---------- Return focus (Back goes back to the same option) ----------
    // A FocusKey identifies one swipe stop well enough to find it
    // again after the screen underneath has been redisplayed or
    // its list rebuilt in place (counts changed, rows recreated):
    // a caller-set stable key wins, then the exact spoken label
    // (with its place among identical labels), then the label
    // with numbers blanked out (unread counts change while the
    // member is away), then the same position in the swipe list.
    public static final class FocusKey {
        public final String stableKey;
        public final String label;
        public final String normalizedLabel;
        public final int labelOrdinal;
        public final int normalizedOrdinal;
        public final int index;
        public final String viewClass;
        FocusKey(String stableKey, String label, int labelOrdinal,
                int normalizedOrdinal, int index, String viewClass) {
            this.stableKey = stableKey == null ? "" : stableKey;
            this.label = label == null ? "" : label;
            this.normalizedLabel = normalizeLabel(this.label);
            this.labelOrdinal = labelOrdinal;
            this.normalizedOrdinal = normalizedOrdinal;
            this.index = index;
            this.viewClass = viewClass == null ? "" : viewClass;
        }
        /** Key for a caller-named stop, e.g. a chat message id. */
        public static FocusKey stable(String stableKey) {
            return new FocusKey(stableKey, "", 0, 0, -1, "");
        }
    }

    private static final WeakHashMap<View, String> STABLE_KEYS =
        new WeakHashMap<View, String>();

    /**
     * Give a view a stable identity for return focus, for lists
     * whose labels repeat or change (file rows, chat messages,
     * mic seats): Ui.setStableKey(row, "file:" + path). When the
     * list is rebuilt, tag the recreated row with the same key
     * and Back/refresh focus lands on it again. Optional: plain
     * buttons are found by their spoken label without this.
     */
    public static void setStableKey(View view, String key) {
        if (view == null) return;
        if (key == null || key.isEmpty()) STABLE_KEYS.remove(view);
        else STABLE_KEYS.put(view, key);
    }
    public static String stableKeyOf(View view) {
        String key = view == null ? null : STABLE_KEYS.get(view);
        return key == null ? "" : key;
    }

    /** Spoken label of a view: content description, else text. */
    public static String labelOf(View view) {
        if (view == null) return "";
        CharSequence desc = view.getContentDescription();
        if (desc != null && desc.toString().trim().length() > 0) {
            return desc.toString().trim();
        }
        if (view instanceof TextView) {
            CharSequence text = ((TextView) view).getText();
            if (text != null) return text.toString().trim();
        }
        return "";
    }

    /** Label with every number blanked, so a count that changed
     *  while the member was on another screen still matches. */
    static String normalizeLabel(String label) {
        if (label == null) return "";
        return label.toLowerCase(java.util.Locale.ROOT)
            .replaceAll("[0-9\u06f0-\u06f9\u0660-\u0669]+", "#")
            .replaceAll("\\s+", " ").trim();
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
        /** Fixed, non-scrolling content (owner 2026-12-23 keypad):
         *  MainActivity shows root directly, no ScrollView. */
        public boolean fixedLayout;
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

        static boolean showTagline(String title) {
            if (title == null) return false;
            String t = title.trim();
            return t.equals("BCW Tools Pro")
                || t.equals("BCW Admin")
                || t.equals("BCW Phone")
                || t.equals("Tools")
                || t.equals("Chat")
                || t.equals("Community")
                || t.equals("Settings")
                || t.equals("My profile")
                || t.equals("Account")
                || t.equals("Live Voice Rooms")
                || t.equals("BCW Live Studio")
                || t.equals("BCW Jumbo Media Editor")
                || t.equals("BCW Player")
                || t.equals("BCW File Manager")
                || t.equals("Messages")
                || t.equals("Contacts")
                || t.equals("Recent")
                || t.equals("Recent logs");
        }

        public Screen(MainActivity act, String title) {
            this.act = act;
            root = new LinearLayout(act);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setSoundEffectsEnabled(true);
            root.setBackgroundColor(bgColor(act));
            int pad = dp(act, 20);
            root.setPadding(pad, pad, pad, dp(act, 40));
            headingView = headingText(act, title, 22);
            // Long titles (Admin team messages) must wrap to a
            // second line beside Back / More options, never
            // clip (owner screenshot 2026-12-24).
            headingView.setMaxLines(2);
            headingView.setSingleLine(false);
            headingView.setEllipsize(null);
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
            topBackButton.setTextSize(16);
            topBackButton.setSingleLine(true);
            topBackButton.setPadding(dp(act, 10), dp(act, 6),
                dp(act, 10), dp(act, 6));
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
            // Tagline on main screens/sections only (owner
            // 2026-12-29 evening): not on Public chat, small
            // screens or history. BCW Phone top sections
            // (Messages, Contacts, Recent) keep it: their
            // screen title is BCW Phone.
            taglineView = lineText(act, TAGLINE);
            if (!showTagline(title)) {
                taglineView.setVisibility(View.GONE);
            }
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
            compactHeaderButton(v);
            headerRow.addView(v, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        /** Right-side header view (Public chat More options). */
        public void setHeaderRight(View v) {
            compactHeaderButton(v);
            LinearLayout.LayoutParams lp =
                new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.leftMargin = dp(act, 8);
            headerRow.addView(v, lp);
        }

        /** Header buttons stay compact and one line so the
         *  heading (e.g. BCW Phone) is never hidden behind
         *  Search / More options (owner screenshot 2026-12-23). */
        private void compactHeaderButton(View v) {
            if (v instanceof Button) {
                Button b = (Button) v;
                b.setSingleLine(true);
                b.setMaxLines(1);
                b.setTextSize(15);
                b.setMinHeight(dp(act, 48));
                b.setPadding(dp(act, 8), dp(act, 6),
                    dp(act, 8), dp(act, 6));
            }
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
            // An anchor that left the screen must never
            // crash a send: the item lands at the end.
            if (index < 0 || index > root.getChildCount()) {
                index = root.getChildCount();
            }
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

        /**
         * Decorative BCW logo (held design, owner 2026-12-21).
         * The heading and permanent tagline already carry the
         * spoken identity, so the picture is never a swipe stop
         * and never steals TalkBack focus from real controls.
         */
        public ImageView brandLogo(int sizeDp) {
            ImageView logo = new ImageView(act);
            final int resId = act.getResources().getIdentifier(
                "bcw_logo_full", "drawable", act.getPackageName());
            // Decode after first paint: the logo must never
            // delay Home appearing (instant-open rule).
            if (resId != 0) {
                logo.post(new Runnable() {
                    public void run() {
                        logo.setImageResource(resId);
                    }
                });
            }
            logo.setAdjustViewBounds(true);
            logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
            logo.setBackgroundColor(Color.WHITE);
            // Rounded white card: the logo picture has a
            // white background, so in dark mode it reads as
            // one neat card instead of a sharp white square.
            // Corners are white in the picture, nothing of
            // the design is cut.
            if (android.os.Build.VERSION.SDK_INT >= 21) {
                final int radius = dp(act, 18);
                logo.setClipToOutline(true);
                logo.setOutlineProvider(
                    new android.view.ViewOutlineProvider() {
                    public void getOutline(View v,
                            android.graphics.Outline outline) {
                        outline.setRoundRect(0, 0,
                            v.getWidth(), v.getHeight(),
                            radius);
                    }
                });
            }
            logo.setContentDescription(null);
            logo.setFocusable(false);
            logo.setImportantForAccessibility(
                View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            LinearLayout.LayoutParams p =
                new LinearLayout.LayoutParams(
                    dp(act, sizeDp), dp(act, sizeDp));
            p.gravity = Gravity.CENTER_HORIZONTAL;
            p.topMargin = dp(act, 6);
            root.addView(logo, p);
            return logo;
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

        /** Compact search at the TOP of a list screen (owner
         *  2026-12-23 23:08): one row, input + Search + Clear,
         *  hint spoken in the input label, no big empty search
         *  area pushing the list below half the screen. */
        public EditText searchRow(String label, String hint,
                final Action onSearch, final Action onClear) {
            LinearLayout row = new LinearLayout(act);
            row.setOrientation(LinearLayout.HORIZONTAL);
            final EditText input = new EditText(act);
            input.setInputType(INPUT_TEXT);
            input.setTextSize(17);
            input.setSingleLine(true);
            input.setContentDescription(hint == null
                || hint.isEmpty() ? label : label + ". " + hint);
            input.setHint(label);
            input.setSoundEffectsEnabled(true);
            row.addView(input, new LinearLayout.LayoutParams(0,
                dp(act, 54), 1f));
            Button search = makeButton(act, "Search", 0, onSearch);
            search.setSingleLine(true);
            search.setTextSize(15);
            search.setPadding(dp(act, 10), dp(act, 6),
                dp(act, 10), dp(act, 6));
            LinearLayout.LayoutParams slp =
                new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    dp(act, 54));
            slp.leftMargin = dp(act, 6);
            row.addView(search, slp);
            if (onClear != null) {
                Button clear = makeButton(act, "Clear search", 0,
                    new Action() {
                        public void run() {
                            input.setText("");
                            onClear.run();
                        }
                    });
                clear.setText("Clear");
                clear.setSingleLine(true);
                clear.setTextSize(15);
                clear.setPadding(dp(act, 10), dp(act, 6),
                    dp(act, 10), dp(act, 6));
                LinearLayout.LayoutParams clp =
                    new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        dp(act, 54));
                clp.leftMargin = dp(act, 6);
                row.addView(clear, clp);
            }
            add(row, 6);
            return input;
        }

        /** Search button at the RIGHT of its edit box, same row
         *  (owner 2026-12-24, every search screen in both apps):
         *  visible "Search", spoken full label, swipe order edit
         *  box then Search, never a full-width button below the
         *  box pushing the list down. */
        public Button searchButton(EditText field, String label,
                final Action action) {
            Button btn = barButton(act, label, action);
            btn.setText("Search");
            btn.setContentDescription(label);
            btn.setTextSize(15);
            btn.setPadding(dp(act, 10), dp(act, 6),
                dp(act, 10), dp(act, 6));
            btn.setMinHeight(dp(act, 54));
            composeRow(act, this, field, btn);
            return btn;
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
        /** Clear the status line only if it starts with prefix
         *  (Player: 'Opening ..., please wait' must disappear
         *  once playing; owner screenshot 2026-12-23). */
        public void clearStatusStartingWith(String prefix) {
            if (statusView != null && statusView.getText() != null
                    && statusView.getText().toString()
                        .startsWith(prefix)) {
                statusView.setText("");
                statusView.setVisibility(View.GONE);
            }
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

        /** Explicit return-focus stop for this screen, set with
         *  setReturnFocus when the option that opens the next
         *  screen is not a normal button (a long-press, a row
         *  with its own click listener). Null = automatic: the
         *  clicked button, else the TalkBack-focused stop. */
        public FocusKey explicitReturnFocus;

        /** Remember this view as where Back must return to. */
        public void setReturnFocus(View view) {
            explicitReturnFocus = captureFocusKey(view);
        }
        /** Remember a stable key as where Back must return to. */
        public void setReturnFocusKey(String stableKey) {
            explicitReturnFocus = FocusKey.stable(stableKey);
        }

        /**
         * Every swipe stop of this screen in speaking order:
         * fixed header, fixed top area, scrolling content, fixed
         * bottom bar. The header/tagline live inside root on
         * ordinary screens and in the fixed header on chat-like
         * screens; each view is listed once either way.
         */
        public List<View> swipeStops() {
            List<View> out = new ArrayList<View>();
            IdentityHashMap<View, Boolean> seen =
                new IdentityHashMap<View, Boolean>();
            collectStops(headerRow, out, seen);
            collectStops(taglineView, out, seen);
            collectStops(fixedTop, out, seen);
            collectStops(root, out, seen);
            collectStops(bottomBar, out, seen);
            return out;
        }
        private void collectStops(View view, List<View> out,
                IdentityHashMap<View, Boolean> seen) {
            if (view == null || seen.containsKey(view)) return;
            seen.put(view, Boolean.TRUE);
            if (view.getVisibility() != View.VISIBLE) return;
            if (view.getImportantForAccessibility()
                    == View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    || view.getImportantForAccessibility()
                    == View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS) {
                return;
            }
            boolean stop = view.isFocusable() || view.isClickable()
                || labelOf(view).length() > 0;
            if (stop && !(view instanceof ViewGroup
                    && ((ViewGroup) view).getChildCount() > 0
                    && labelOf(view).length() == 0)) {
                out.add(view);
            }
            if (view instanceof ViewGroup) {
                ViewGroup group = (ViewGroup) view;
                for (int i = 0; i < group.getChildCount(); i++) {
                    collectStops(group.getChildAt(i), out, seen);
                }
            }
        }

        /** True when the view belongs to this screen right now. */
        public boolean containsView(View view) {
            if (view == null) return false;
            for (View stop : swipeStops()) {
                if (stop == view) return true;
            }
            // A clicked view need not itself be a swipe stop
            // (an icon inside a row): walk up to a known root.
            View v = view;
            while (v != null) {
                if (v == root || v == headerRow || v == fixedTop
                        || v == bottomBar
                        || (fixedHeader != null && v == fixedHeader)) {
                    return true;
                }
                android.view.ViewParent parent = v.getParent();
                v = parent instanceof View ? (View) parent : null;
            }
            return false;
        }

        /** The stop TalkBack focus is on now, or null. */
        public View accessibilityFocusedStop() {
            for (View stop : swipeStops()) {
                if (stop.isAccessibilityFocused()) return stop;
            }
            return null;
        }

        /** Identity of one stop, for finding it again later. */
        public FocusKey captureFocusKey(View view) {
            if (view == null) return null;
            List<View> stops = swipeStops();
            String label = labelOf(view);
            String normalized = normalizeLabel(label);
            int index = -1, labelOrdinal = 0, normalizedOrdinal = 0;
            int seenLabel = 0, seenNormalized = 0;
            for (int i = 0; i < stops.size(); i++) {
                View stop = stops.get(i);
                if (stop == view) {
                    index = i;
                    labelOrdinal = seenLabel;
                    normalizedOrdinal = seenNormalized;
                    break;
                }
                String other = labelOf(stop);
                if (label.length() > 0 && label.equals(other)) {
                    seenLabel++;
                }
                if (normalized.length() > 0
                        && normalized.equals(normalizeLabel(other))) {
                    seenNormalized++;
                }
            }
            return new FocusKey(stableKeyOf(view), label,
                labelOrdinal, normalizedOrdinal, index,
                view.getClass().getSimpleName());
        }

        /**
         * Find the stop a FocusKey names in the screen as it is
         * now (it may have been rebuilt since capture). Null
         * when nothing matches; the caller then keeps heading
         * focus, exactly as a fresh open.
         */
        public View findFocusTarget(FocusKey key) {
            if (key == null) return null;
            List<View> stops = swipeStops();
            if (key.stableKey.length() > 0) {
                for (View stop : stops) {
                    if (key.stableKey.equals(stableKeyOf(stop))) {
                        return stop;
                    }
                }
            }
            View found = pickByLabel(stops, key.label,
                key.labelOrdinal, false);
            if (found != null) return found;
            found = pickByLabel(stops, key.normalizedLabel,
                key.normalizedOrdinal, true);
            if (found != null) return found;
            // Last resort: same place in the list, same kind of
            // control (the label was rewritten while away).
            if (key.index >= 0 && key.index < stops.size()) {
                View at = stops.get(key.index);
                if (key.viewClass.length() == 0
                        || key.viewClass.equals(
                            at.getClass().getSimpleName())) {
                    return at;
                }
            }
            return null;
        }
        private View pickByLabel(List<View> stops, String wanted,
                int ordinal, boolean normalized) {
            if (wanted == null || wanted.length() == 0) return null;
            View last = null;
            int seen = 0;
            for (View stop : stops) {
                String label = normalized
                    ? normalizeLabel(labelOf(stop)) : labelOf(stop);
                if (!wanted.equals(label)) continue;
                if (seen == ordinal) return stop;
                seen++;
                last = stop;
            }
            // The list shrank: nearest same-label stop still
            // beats dropping the member at the top.
            return last;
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

    /** Compact list item (owner 2026-12-24): one swipe still
     *  speaks the whole item, but visually it takes at most two
     *  lines with a small top gap, so many items are visible and
     *  the list starts near the top. Order and labels unchanged. */
    public static Button compactListItem(MainActivity act, Button btn) {
        if (btn == null) return btn;
        btn.setMaxLines(2);
        btn.setEllipsize(android.text.TextUtils.TruncateAt.END);
        btn.setMinHeight(dp(act, 50));
        btn.setPadding(dp(act, 16), dp(act, 6),
            dp(act, 16), dp(act, 6));
        ViewGroup.LayoutParams lp = btn.getLayoutParams();
        if (lp instanceof LinearLayout.LayoutParams) {
            ((LinearLayout.LayoutParams) lp).topMargin = dp(act, 6);
        }
        return btn;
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
        // Default button padding + minimum width clipped
        // "Attach" in its narrow share of the compose row
        // (owner screenshot 2026-12-24): bar buttons are
        // compact, text centred, no wasted side padding.
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setPadding(dp(act, 4), dp(act, 6),
            dp(act, 4), dp(act, 6));
        b.setGravity(Gravity.CENTER);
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
