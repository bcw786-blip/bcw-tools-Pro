package __PACKAGE__;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * What's new and previous updates: the permanent version history.
 * Canonical data lives on the backend (backend/src/changelog.js,
 * GET /api/app/changelog) so history grows with every release; a
 * bundled copy below is the offline fallback. Every version is one
 * swipe stop: "Version X, date. Changes... Urdu..." Entry wording is
 * plain problem/fix language only, English + Urdu, with no internal
 * detail (owner rule 2026-12-19).
 *
 * Two different lists, never mixed:
 * - Update screen: ONLY the pending entries this installed build has
 *   not seen yet, up to the update being offered (changesSince from
 *   /api/app/apk, re-checked here by seq). A user who skipped several
 *   updates sees every missed change together, once each, newest
 *   first — never the whole history.
 * - Account: the full history, any time.
 * The two apps have separate versionCodes, so installed/target
 * versionCode -> seq is resolved per app (mirrors INSTALLED_SEQ in
 * backend/src/changelog.js; keep both in step every release).
 */
public final class Changelog {
    private Changelog() {}

    public static final String BUTTON_LABEL = "What's new and previous updates";
    public static final String PENDING_BUTTON_LABEL =
        "What's new in this update";

    /** Open the full-history screen (Account only). */
    public static void open(final MainActivity act) {
        act.navShow(new Ui.Factory() {
            public Ui.Screen create() { return screen(act); }
        });
    }

    /** Open the pending-only screen (from the update screen). */
    public static void openPending(final MainActivity act,
                                   final JSONArray pending) {
        act.navShow(new Ui.Factory() {
            public Ui.Screen create() { return pendingScreen(act, pending); }
        });
    }

    public static Ui.Screen pendingScreen(final MainActivity act,
                                          JSONArray pending) {
        final Ui.Screen screen = new Ui.Screen(act,
            "What's new in this update");
        screen.line("You have version "
            + ApiClient.installedVersionName(act) + " now. "
            + "اس وقت آپ کے پاس یہ ورژن ہے۔");
        screen.hint("Changes since your version, newest first. "
            + "آپ کے ورژن کے بعد کی تبدیلیاں، نئی پہلے۔");
        final android.widget.LinearLayout body =
            new android.widget.LinearLayout(act);
        body.setOrientation(android.widget.LinearLayout.VERTICAL);
        screen.add(body);
        render(act, body, pending == null ? new JSONArray() : pending,
            "No changes listed for this update. "
            + "اس اپڈیٹ کے لیے کوئی تبدیلی درج نہیں ہے۔");
        screen.placeStatus();
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }

    // Installed/target versionCode -> changelog seq already included,
    // per app. Admin ran behind public (public-only releases), so the
    // same versionCode is a different release in each app: Admin vc34
    // is 2.5.9 (seq 34) while public vc34 is 2.5.6 (seq 31). Reading
    // an Admin install with the public map showed already-seen
    // versions on the update screen. Gaps (Admin vc22, vc35-37) never
    // shipped for that app.
    private static final int[][] PUBLIC_SEQ = {
        {5, 1}, {6, 1}, {7, 4}, {8, 5}, {9, 6}, {10, 7}, {11, 8},
        {12, 9}, {13, 10}, {14, 11}, {15, 12}, {16, 13}, {17, 14},
        {18, 15}, {19, 16}, {20, 17}, {21, 18}, {22, 19}, {23, 20},
        {24, 21}, {25, 22}, {26, 23}, {27, 24}, {28, 25}, {29, 26},
        {30, 27}, {31, 28}, {32, 29}, {33, 30}, {34, 31}, {35, 32},
        {36, 33}, {37, 34}, {39, 36}, {40, 37}, {41, 38}, {42, 39}, {43, 40}, {44, 41}, {45, 42}, {46, 43}, {47, 44}, {48, 45}, {49, 46}, {50, 47}, {51, 48}, {52, 49}, {53, 50},
    };
    private static final int[][] ADMIN_SEQ = {
        {5, 1}, {6, 1}, {7, 4}, {8, 5}, {9, 6}, {10, 7}, {11, 8},
        {12, 9}, {13, 10}, {14, 11}, {15, 12}, {16, 13}, {17, 14},
        {18, 15}, {19, 16}, {20, 17}, {21, 18}, {23, 20}, {24, 23},
        {25, 25}, {26, 26}, {27, 27}, {28, 28}, {29, 29}, {30, 30},
        {31, 31}, {32, 32}, {33, 33}, {34, 34}, {38, 35}, {39, 36}, {40, 37}, {41, 38}, {42, 39}, {43, 40}, {44, 41}, {45, 42}, {46, 43}, {47, 44}, {48, 45}, {49, 46}, {50, 47}, {51, 48}, {52, 49}, {53, 50},
    };

    /**
     * Seq already included in a build of this app, or -1 when the
     * versionCode is unusable. Unknown versionCodes (a gap, or newer
     * than this list) use the nearest known build below them; a build
     * older than every entry has seen nothing (0).
     */
    static int seqForVersionCode(long versionCode) {
        if (versionCode <= 0) return -1;
        int[][] map = ApiClient.isAdmin() ? ADMIN_SEQ : PUBLIC_SEQ;
        int best = 0;
        for (int i = 0; i < map.length; i++) {
            if (map[i][0] == versionCode) return map[i][1];
            if (map[i][0] < versionCode && map[i][1] > best) {
                best = map[i][1];
            }
        }
        return best;
    }

    /**
     * Pending entries for the update screen, newest first: only seq
     * newer than the installed build and no newer than the update
     * being offered, each entry once. Re-checked here even though the
     * backend already filters, so an older or wrong list can never
     * show the whole history or repeat a version. Entries without a
     * seq (very old data) are kept once, deduped by version.
     */
    public static JSONArray pendingEntries(MainActivity act,
                                           JSONArray since,
                                           long targetVersionCode) {
        JSONArray out = new JSONArray();
        if (since == null) return out;
        int installedSeq = seqForVersionCode(
            ApiClient.installedVersionCode(act));
        int targetSeq = seqForVersionCode(targetVersionCode);
        java.util.HashSet<String> seen = new java.util.HashSet<String>();
        java.util.ArrayList<JSONObject> kept =
            new java.util.ArrayList<JSONObject>();
        for (int i = 0; i < since.length(); i++) {
            JSONObject e = since.optJSONObject(i);
            if (e == null) continue;
            int seq = e.optInt("seq", 0);
            if (seq > 0) {
                if (installedSeq >= 0 && seq <= installedSeq) continue;
                if (targetSeq >= 0 && seq > targetSeq) continue;
            }
            String key = seq > 0 ? "seq" + seq
                : "v" + ApiClient.s(e, "version");
            if (!seen.add(key)) continue;
            kept.add(e);
        }
        java.util.Collections.sort(kept,
            new java.util.Comparator<JSONObject>() {
                public int compare(JSONObject a, JSONObject b) {
                    return b.optInt("seq", 0) - a.optInt("seq", 0);
                }
            });
        for (int i = 0; i < kept.size(); i++) out.put(kept.get(i));
        return out;
    }

    public static Ui.Screen screen(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "What's new");
        screen.line("You have version "
            + ApiClient.installedVersionName(act) + " now. "
            + "اس وقت آپ کے پاس یہ ورژن ہے۔");
        screen.hint("Previous updates, newest first. "
            + "پچھلی اپڈیٹس، نئی پہلے۔");
        final android.widget.LinearLayout body =
            new android.widget.LinearLayout(act);
        body.setOrientation(android.widget.LinearLayout.VERTICAL);
        screen.add(body);
        body.addView(Ui.loadingText(act));
        screen.placeStatus();
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        ApiClient.get(act, "/api/app/changelog?app=" + ApiClient.APP_KIND
                + "&installed=" + ApiClient.installedVersionCode(act), false,
            new ApiClient.Callback() {
                public void onOk(JSONObject data) {
                    if (!act.isCurrent(screen)) return;
                    JSONArray entries = ApiClient.arr(data, "changelog");
                    if (entries.length() == 0) entries = bundled();
                    render(act, body, entries);
                }
                public void onError(ApiClient.ApiException e) {
                    if (!act.isCurrent(screen)) return;
                    // Offline: bundled history still answers the question.
                    render(act, body, bundled());
                    screen.info("Showing the saved list. "
                        + "Connect to the internet for the latest "
                        + "list. محفوظ فہرست دکھائی جا رہی ہے۔ تازہ "
                        + "فہرست کے لیے انٹرنیٹ سے جڑیں۔");
                }
            });
        return screen;
    }

    private static void render(MainActivity act,
                               android.widget.LinearLayout body,
                               JSONArray entries) {
        render(act, body, entries, "No update history yet.");
    }

    /** One swipe stop per version (Ui.lineText is one focus stop). */
    private static void render(MainActivity act,
                               android.widget.LinearLayout body,
                               JSONArray entries, String emptyText) {
        body.removeAllViews();
        if (entries.length() == 0) {
            body.addView(Ui.lineText(act, emptyText));
            return;
        }
        for (int i = 0; i < entries.length(); i++) {
            JSONObject e = entries.optJSONObject(i);
            if (e == null) continue;
            android.widget.TextView tv = Ui.lineText(act, entryLine(e));
            android.widget.LinearLayout.LayoutParams p =
                new android.widget.LinearLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
            p.topMargin = Math.round(14
                * act.getResources().getDisplayMetrics().density);
            body.addView(tv, p);
        }
    }

    /** One swipe stop per version: version, date, changes, Urdu. */
    public static String entryLine(JSONObject e) {
        StringBuilder sb = new StringBuilder();
        sb.append("Version ").append(ApiClient.s(e, "version"));
        String date = ApiClient.s(e, "date");
        if (!date.isEmpty()) sb.append(", ").append(date);
        sb.append(". ").append(ApiClient.s(e, "changes"));
        String ur = ApiClient.s(e, "changesUr");
        if (!ur.isEmpty()) sb.append(" ").append(ur);
        return sb.toString();
    }

    /** Offline fallback, mirrors backend/src/changelog.js seed. */
    static JSONArray bundled() {
        JSONArray a = new JSONArray();
        try {
            a.put(entry("2.9.2", 50, "21 Dec 2026",
                "Document Reader and Cash Reader problems fixed while the admin team tests them. Document Reader: a scanned Urdu page could take 3 to 4 minutes and come out badly broken. Reading is now much faster and the Urdu text is cleaner, though very small Nastaliq print can still have some mistakes. The Document Reader sounds now play properly: a sound when a page starts reading, a quiet sound while you wait, and a sound when the page is ready. A Document Reader sound volume option lets you choose Low, Medium or High. Cash Reader: it could sometimes announce 10 or 50 rupees with the recognised sound even when no note was in front of the camera. Now Cash Reader first checks that a real note is in front, and only then announces its value, once. The last result stays on the screen for about one and a half minutes for swiping, without repeating, then clears by itself. Cash Reader will ask for a small fresh one-time download, then works offline as before. Registration: on some phones the Gender choice could not be reached by swiping, and tapping Create account only said to select gender. Now tapping Create account without choosing opens the Gender choice in front of you, Male, Female or Other, on every phone. Verification code email: some people did not receive the code email even though it was sent. The code email is now clearer and easier to find, and the verification screen explains how to search for it and check Spam and All Mail. Login on another phone: logging in with the WhatsApp number written in local form, for example 0300 instead of +92 300, could wrongly say the password is wrong. Now the number is accepted in its common forms, a stray space typed with the password on another phone no longer fails the login, and login and registration have a Show password button so you can check exactly what you typed. Forgot password now has two choices: Send code to my Gmail, or Request password help from Admin team. With Admin team help, no email is sent; the Admin team contacts you and gives you a temporary password. Log in with it and you will be asked to type a new password twice before your account opens.",
                "Document Reader اور Cash Reader کے مسائل حل ہو گئے، جبکہ ایڈمن ٹیم انھیں جانچ رہی ہے۔ Document Reader: اسکین شدہ اردو صفحہ 3 سے 4 منٹ لے سکتا تھا اور بہت ٹوٹا ہوا آتا تھا۔ اب پڑھنا بہت تیز ہے اور اردو متن زیادہ صاف آئے گا، اگرچہ بہت چھوٹے نستعلیق پرنٹ میں اب بھی کچھ غلطیاں ہو سکتی ہیں۔ Document Reader کی آوازیں اب درست بجیں گی: صفحہ پڑھنا شروع ہونے پر آواز، انتظار کے دوران ہلکی آواز، اور صفحہ تیار ہونے پر آواز۔ Document Reader sound volume آپشن سے Low، Medium یا High منتخب کیا جا سکتا ہے۔ Cash Reader: کبھی کبھی کیمرے کے سامنے کوئی نوٹ نہ ہونے پر بھی یہ پہچاننے کی آواز کے ساتھ 10 یا 50 روپے بتا دیتا تھا۔ اب Cash Reader پہلے جانچے گا کہ سامنے اصل نوٹ ہے، اور تب ہی اس کی قیمت صرف ایک بار بتائے گا۔ آخری نتیجہ تقریباً ڈیڑھ منٹ اسکرین پر سوائپ کے لیے رہے گا، دہرائے بغیر، پھر خود صاف ہو جائے گا۔ Cash Reader ایک چھوٹی نئی ایک مرتبہ ڈاؤن لوڈ مانگے گا، پھر پہلے کی طرح آف لائن کام کرے گا۔ رجسٹریشن: کچھ فونز پر سوائپ سے Gender کا انتخاب نہیں ملتا تھا، اور Create account دبانے پر صرف جنس منتخب کرنے کو کہا جاتا تھا۔ اب انتخاب کیے بغیر Create account دبانے پر Gender کا انتخاب آپ کے سامنے کھل جائے گا، مرد، عورت یا دیگر، ہر فون پر۔ تصدیقی کوڈ کی ای میل: کچھ لوگوں کو کوڈ کی ای میل نہیں ملتی تھی حالانکہ بھیجی گئی ہوتی تھی۔ اب کوڈ کی ای میل زیادہ واضح اور آسانی سے ملنے والی ہے، اور تصدیق والی اسکرین بتاتی ہے کہ اسے کیسے تلاش کریں اور Spam اور All Mail کیسے دیکھیں۔ دوسرے فون پر لاگ ان: WhatsApp نمبر مقامی شکل میں لکھنے پر، مثلاً +92 300 کے بجائے 0300، غلطی سے کہا جا سکتا تھا کہ پاس ورڈ غلط ہے۔ اب نمبر اس کی عام شکلوں میں قبول ہوگا، دوسرے فون پر پاس ورڈ کے ساتھ آئی ہوئی اضافی جگہ لاگ ان ناکام نہیں کرے گی، اور لاگ ان اور رجسٹریشن میں Show password بٹن ہے تاکہ آپ جانچ سکیں کہ آپ نے بالکل کیا لکھا ہے۔ پاس ورڈ بھولنے پر اب دو انتخاب ہیں: Send code to my Gmail، یا Request password help from Admin team۔ ایڈمن ٹیم کی مدد میں کوئی ای میل نہیں بھیجی جائے گی؛ ایڈمن ٹیم آپ سے رابطہ کرے گی اور عارضی پاس ورڈ دے گی۔ اس سے لاگ ان کریں تو اکاؤنٹ کھلنے سے پہلے آپ سے نیا پاس ورڈ دو بار لکھنے کو کہا جائے گا۔"));
            a.put(entry("2.9.1", 49, "21 Dec 2026",
                "Cash Reader problem fixed while the admin team tests it: after a note was recognised and removed, moving the phone could play the recognised sound again even with no note in front. Now the recognised sound and the value are given only once, for a note that stays in front of the camera, and the last note details stay on the screen for swiping without repeating.",
                "Cash Reader کا مسئلہ حل ہو گیا، جبکہ ایڈمن ٹیم اسے جانچ رہی ہے: نوٹ پہچان کر ہٹا دینے کے بعد فون ہلانے سے پہچاننے کی آواز دوبارہ بج سکتی تھی، حالانکہ سامنے کوئی نوٹ نہیں ہوتا تھا۔ اب پہچاننے کی آواز اور قیمت صرف ایک بار دی جائے گی، اس نوٹ کے لیے جو کیمرے کے سامنے ٹھہرا رہے، اور آخری نوٹ کی تفصیل سوائپ کے لیے اسکرین پر رہے گی مگر دہرائی نہیں جائے گی۔"));
            a.put(entry("2.9.0", 48, "21 Dec 2026",
                "Cash Reader improvements while the admin team tests it: the guidance sound is softer now and stops as soon as the note is recognised, and a Cash Reader sound volume option lets you choose Low, Medium or High. The screen stays awake while Cash Reader is open. A note is counted only once, after it is read steadily, and the same note cannot be counted again until it is removed, so one note will not be counted two or three times. The result no longer repeats itself when you swipe. When the value is not certain, Cash Reader guides you instead of guessing. Serial number and printed year are read more carefully and are only shown when read clearly.",
                "Cash Reader میں بہتری، جبکہ ایڈمن ٹیم اسے جانچ رہی ہے: رہنمائی کی آواز اب ہلکی ہے اور نوٹ پہچانتے ہی رک جاتی ہے، اور Cash Reader sound volume آپشن سے Low، Medium یا High منتخب کیا جا سکتا ہے۔ Cash Reader کھلا ہونے کے دوران اسکرین جاگتی رہے گی۔ نوٹ صرف ایک بار گنا جائے گا، جب وہ مستحکم طور پر پڑھ لیا جائے، اور وہی نوٹ ہٹائے بغیر دوبارہ نہیں گنا جائے گا، تاکہ ایک نوٹ دو یا تین بار نہ گنا جائے۔ سوائپ کرنے پر نتیجہ خود کو نہیں دہرائے گا۔ جب قیمت یقینی نہ ہو تو Cash Reader اندازہ لگانے کے بجائے رہنمائی کرے گا۔ سیریل نمبر اور چھپا ہوا سال زیادہ احتیاط سے پڑھا جائے گا اور صرف واضح پڑھنے پر دکھایا جائے گا۔"));
            a.put(entry("2.8.9", 47, "21 Dec 2026",
                "Problem fixed: installing the public app update from the Admin app could finish downloading but the Android installer never appeared, so there was no Install button to tap. The installer now opens after the download, and a clear Install downloaded public app update now button is also on the same screen if it does not appear by itself.",
                "مسئلہ حل ہو گیا: ایڈمن ایپ سے پبلک ایپ کی اپڈیٹ انسٹال کرتے وقت ڈاؤن لوڈ مکمل ہو جاتا تھا مگر اینڈرائیڈ انسٹالر سامنے نہیں آتا تھا، اس لیے دبانے کے لیے کوئی Install بٹن نہیں ملتا تھا۔ اب ڈاؤن لوڈ کے بعد انسٹالر کھلے گا، اور اگر خود سامنے نہ آئے تو اسی اسکرین پر واضح Install downloaded public app update now بٹن بھی موجود ہوگا۔"));
            a.put(entry("2.8.8", 46, "20 Dec 2026",
                "Problems fixed: sending a Live Blind Cricket event request could fail with a check-your-internet message even when the internet was fine; the request now goes through properly, and if anything in the request needs fixing, the app says exactly what. Pages also refresh faster now, so counts and lists arrive sooner instead of after a long wait. The app also waits longer and tries again by itself on a weak connection, so it will not wrongly say you are offline when the internet is only slow.",
                "مسائل حل ہو گئے: Live Blind Cricket کے ایونٹ کی درخواست بھیجنا انٹرنیٹ ٹھیک ہونے کے باوجود انٹرنیٹ چیک کرنے کے پیغام کے ساتھ ناکام ہو سکتا تھا؛ اب درخواست درست طریقے سے جائے گی، اور اگر درخواست میں کچھ درست کرنا ہو تو ایپ بالکل وہی بتائے گی۔ صفحات بھی اب جلد تازہ ہوں گے، تاکہ گنتی اور فہرستیں لمبے انتظار کے بجائے جلد آ جائیں۔ ایپ کمزور کنکشن پر زیادہ انتظار کرے گی اور خود دوبارہ کوشش کرے گی، تاکہ انٹرنیٹ صرف سست ہونے پر غلطی سے آف لائن نہ کہے۔"));
            a.put(entry("2.8.7", 45, "20 Dec 2026",
                "Cash Reader, still Coming soon while the admin team tests it: Cash Reader could still say it could not start on the phone after downloading. That is fixed now, and Cash Reader will start on the phone. It will ask for a fresh one-time download of about 17 MB, then works offline. From now on, a new update is first tested by the admin team, and only reaches everyone after it is checked, so you will not be asked to update again and again.",
                "Cash Reader، جو ایڈمن ٹیم کی جانچ کے دوران ابھی Coming soon ہے: ڈاؤن لوڈ کے بعد بھی Cash Reader کہہ سکتا تھا کہ وہ فون پر شروع نہیں ہو سکا۔ اب یہ مسئلہ حل ہو گیا ہے اور Cash Reader فون پر شروع ہوگا۔ یہ تقریباً 17 MB کی نئی ایک مرتبہ ڈاؤن لوڈ مانگے گا، پھر آف لائن کام کرے گا۔ اب سے نئی اپڈیٹ پہلے ایڈمن ٹیم جانچے گی اور جانچ کے بعد ہی سب تک پہنچے گی، تاکہ آپ کو بار بار اپڈیٹ نہ کرنی پڑے۔"));
            a.put(entry("2.8.6", 44, "20 Dec 2026",
                "Cash Reader, still Coming soon while the admin team tests it: a problem is fixed where Cash Reader could say it could not start on the phone even after its download finished. Cash Reader will now ask for a fresh one-time download of about 17 MB, then works offline. Opening Cash Reader is simpler now: after a currency is downloaded and selected, Cash Reader opens straight into reading that currency. A separate Download or select currency option at the bottom is where a currency can be downloaded, selected or changed. US Dollar and Euro still show Coming soon. In Public chat, a voice message now shows properly as a voice message with its play button, instead of appearing empty. Chat now has one button only beside the writing box: Voice message with the recording instructions in its label while the box is empty, Send message as soon as you type, and Send voice note while recording. In Message Admin team there is no longer a 2-minute limit on voice notes; one voice note can be up to 1 hour.",
                "Cash Reader، جو ایڈمن ٹیم کی جانچ کے دوران ابھی Coming soon ہے: وہ مسئلہ حل ہو گیا جس میں ڈاؤن لوڈ مکمل ہونے کے بعد بھی Cash Reader کہہ سکتا تھا کہ وہ فون پر شروع نہیں ہو سکا۔ اب Cash Reader تقریباً 17 MB کی نئی ایک مرتبہ ڈاؤن لوڈ مانگے گا، پھر آف لائن کام کرے گا۔ Cash Reader کھولنا اب آسان ہے: کرنسی ڈاؤن لوڈ اور منتخب ہونے کے بعد Cash Reader سیدھا اسی کرنسی کو پڑھنے کے لیے کھلے گا۔ نیچے الگ Download or select currency آپشن سے کرنسی ڈاؤن لوڈ، منتخب یا تبدیل کی جا سکے گی۔ US Dollar اور Euro ابھی Coming soon ہی دکھیں گے۔ Public chat میں وائس پیغام اب خالی نظر آنے کے بجائے باقاعدہ وائس پیغام کے طور پر اپنے Play بٹن کے ساتھ نظر آئے گا۔ چیٹ میں لکھنے کے خانے کے ساتھ اب صرف ایک بٹن ہوگا: خانہ خالی ہو تو ریکارڈنگ کے طریقے سمیت Voice message، لکھتے ہی Send message، اور ریکارڈنگ کے دوران Send voice note۔ Message Admin team میں وائس نوٹ پر اب 2 منٹ کی حد نہیں؛ ایک وائس نوٹ 1 گھنٹے تک کا ہو سکے گا۔"));
            a.put(entry("2.8.5", 43, "20 Dec 2026",
                "New tool being prepared: Cash Reader, in Tools in the first category, right after Document Reader. Show a Pakistani or Indian banknote to the camera and it will tell the value and whether the front or back side is showing, either way up. Every value is free. Counting mode can be turned on first, then notes are shown one by one and the total is announced with each note. A check can look for visible signs of a photocopy or print and warn if a note looks suspicious, but it can never confirm a note is genuine, and a good fake may not be caught. The picture stays on your phone, is not saved, and after a one-time download of about 9 MB it works offline. For now Cash Reader stays Coming soon while the admin team tests it. Live Voice Room, still Coming soon for testing: music can now be played in the room. Owner, Admin team and event hosts can always play music; music for ordinary members is controlled by the Admin team and starts off, and tapping it while off clearly says so. Music volume can be set in percent and that exact percent is what the room hears. With ducking on, music smoothly goes quieter while you or anyone else speaks and smoothly returns to your set percent in breaks. Muting your mic does not stop your music. A new optional setting, off by default, briefly mutes only your mic voice while your screen reader speaks as you swipe in the room, so the room does not hear your reader; your seat, connection and music stay, it does not work with headphones, and if it does not suit you, turn it off. Chat is easier now: opening any chat takes you straight to the first unread message, or to the writing box at the bottom when there is nothing unread. Beside the writing box there is now one button only: where voice messages are allowed it says Voice message while the box is empty and changes to Send message as soon as you type; where voice is not allowed it is simply Send message. In Public chat, the Owner and Admin team can now also send voice messages; ordinary members still write text there and can send voice notes in Message Admin team. Voice messages from the Owner and Admin team now have no 2-minute limit and no daily limit, wherever voice messages are available; limits for ordinary members stay the same.",
                "نیا ٹول تیار کیا جا رہا ہے: Cash Reader، Tools کی پہلی کیٹیگری میں، Document Reader کے فوراً بعد۔ پاکستانی یا بھارتی نوٹ کیمرے کے سامنے رکھیں تو یہ اس کی قیمت بتائے گا اور یہ بھی کہ سامنے والی سائیڈ ہے یا الٹی سائیڈ، نوٹ سیدھا ہو یا الٹا۔ ہر قیمت مفت ہے۔ Counting mode پہلے آن کریں، پھر ایک ایک نوٹ دکھائیں، ہر نوٹ کے ساتھ مجموعہ بھی بتایا جائے گا۔ ایک جانچ فوٹو کاپی یا پرنٹ کی ظاہری نشانیاں دیکھ کر مشکوک نوٹ کی تنبیہ کر سکتی ہے، مگر یہ کبھی تصدیق نہیں کر سکتی کہ نوٹ اصلی ہے، اور اچھا جعلی نوٹ پکڑا نہ بھی جائے۔ تصویر آپ کے فون پر ہی رہتی ہے، محفوظ نہیں ہوتی، اور تقریباً 9 MB کی ایک مرتبہ ڈاؤن لوڈ کے بعد یہ آف لائن کام کرے گا۔ فی الحال Cash Reader ایڈمن ٹیم کی جانچ کے دوران Coming soon رہے گا۔ Live Voice Room، جو جانچ کے لیے ابھی Coming soon ہے: اب روم میں موسیقی چلائی جا سکے گی۔ مالک، ایڈمن ٹیم اور ایونٹ میزبان ہمیشہ موسیقی چلا سکیں گے؛ عام ممبران کے لیے موسیقی ایڈمن ٹیم کے اختیار میں ہوگی اور شروع میں بند ہوگی، اور بند حالت میں دبانے پر واضح بتایا جائے گا۔ موسیقی کی آواز فیصد میں مقرر کی جا سکے گی اور روم کو بالکل وہی فیصد سنائی دے گا۔ Ducking آن ہو تو آپ یا کوئی اور بولے تو موسیقی آہستہ کم ہو جائے گی اور وقفے میں آہستہ آپ کے مقررہ فیصد پر واپس آ جائے گی۔ اپنا مائیک بند کرنے سے آپ کی موسیقی نہیں رکے گی۔ ایک نئی اختیاری ترتیب، جو شروع میں بند ہے، روم میں سوائپ کرتے وقت جب آپ کا اسکرین ریڈر بولے تو صرف آپ کے مائیک کی آواز تھوڑی دیر بند کر دے گی تاکہ روم کو آپ کا ریڈر نہ سنائی دے؛ آپ کی سیٹ، رابطہ اور موسیقی برقرار رہیں گے، یہ ہیڈفون کے ساتھ کام نہیں کرے گی، اور اگر آپ کو مناسب نہ لگے تو اسے بند کر دیں۔ چیٹ اب آسان ہے: کوئی بھی چیٹ کھولنے پر آپ سیدھا پہلے نہ پڑھے ہوئے پیغام پر جائیں گے، اور اگر کچھ نہ پڑھا ہوا نہ ہو تو نیچے لکھنے کے خانے پر۔ لکھنے کے خانے کے ساتھ اب صرف ایک بٹن ہوگا: جہاں وائس پیغام کی اجازت ہے وہاں خانہ خالی ہو تو وہ Voice message کہے گا اور لکھتے ہی Send message بن جائے گا؛ جہاں وائس کی اجازت نہیں وہاں وہ صرف Send message ہوگا۔ Public chat میں مالک اور ایڈمن ٹیم اب وائس پیغام بھی بھیج سکیں گے؛ عام ممبران وہاں متن ہی لکھیں گے اور وائس نوٹ Message Admin team میں بھیج سکیں گے۔ مالک اور ایڈمن ٹیم کے وائس پیغامات پر اب جہاں بھی وائس پیغام کی سہولت ہے، نہ 2 منٹ کی حد ہے نہ روزانہ کی حد؛ عام ممبران کی حدیں وہی رہیں گی۔"));
            a.put(entry("2.8.4", 42, "20 Dec 2026",
                "Problems fixed: the app could say it could not connect even when the connection was only briefly weak, and pages could take long to refresh. The app now tries again by itself and refreshes faster. Document Reader page sounds now play clearly when a page starts reading, while you wait, and when the page is ready. The one-time location question could stay on screen after Allow; the app now continues straight away. Document Reader starts reading sooner in every language because the reading system stays ready and no page is read extra times; quality is unchanged. When a new language reading model downloads, and when the app update downloads, a progress line now shows the percentage growing smoothly, percent by percent. Swipe to the progress line and keep focus there to hear the percentage as it grows; it does not speak by itself from elsewhere. In Community WhatsApp Groups, sending a group now asks you to confirm it is a group link and not a Community link, and Channel links are refused with a clear message, so only group links are added.",
                "مسائل حل ہو گئے: ایپ کہہ سکتی تھی کہ رابطہ نہیں ہو سکا، حالانکہ رابطہ صرف تھوڑی دیر کمزور ہوا ہوتا تھا، اور صفحات تازہ ہونے میں دیر لگ سکتی تھی۔ اب ایپ خود دوبارہ کوشش کرے گی اور جلد تازہ ہوگی۔ Document Reader میں صفحہ پڑھنا شروع ہونے، انتظار کے دوران اور صفحہ تیار ہونے پر آوازیں اب واضح بجیں گی۔ ایک مرتبہ مقام والا سوال Allow کے بعد اسکرین پر رہ سکتا تھا؛ اب ایپ سیدھا آگے بڑھے گی۔ Document Reader ہر زبان میں جلد پڑھنا شروع کرے گا کیونکہ پڑھنے کا نظام تیار رہے گا اور کوئی صفحہ اضافی بار نہیں پڑھا جائے گا؛ معیار وہی رہے گا۔ جب نئی زبان کی پڑھائی کا نظام ڈاؤن لوڈ ہو اور جب ایپ اپڈیٹ ڈاؤن لوڈ ہو تو اب ایک پیش رفت والی سطر فیصد کو آہستہ آہستہ، فیصد بہ فیصد بڑھتا دکھائے گی۔ اس سطر پر سوائپ کر کے توجہ وہیں رکھیں تو بڑھتا ہوا فیصد سنائی دے گا؛ یہ کہیں اور سے خود نہیں بولے گی۔ Community WhatsApp Groups میں گروپ بھیجتے وقت اب تصدیق مانگی جائے گی کہ یہ گروپ کا لنک ہے، Community کا نہیں، اور Channel لنک واضح پیغام کے ساتھ قبول نہیں ہوگا، تاکہ صرف گروپ لنک شامل ہوں۔"));
            a.put(entry("2.8.3", 41, "20 Dec 2026",

                "Problem fixed: after the last update, the BCW notification sound could play as a long wrong sound instead of BCW Signature Rise. Notifications now use BCW Signature Rise again, exactly as chosen in Notification sounds. Scanned Urdu pages also start reading sooner because the same page is no longer read twice when the better Urdu reading is ready. Live Cricket, still Coming soon for testing, now asks first for Blind Cricket or Sighted Cricket, then T20, ODI or Custom overs in the request and when adding a match. Blind players are B1, B2 or B3 only, with optional role, batting hand and bowling details; sighted matches use normal cricket, player roles and bowling styles, with no blind categories or double runs. All dismissal types and no-ball reasons can be chosen from one labelled Select row, and the commentary states the reason. A manager can end an innings early for rain or another reason, add an optional description, and start the next innings with revised overs and target; points and net run rate use the adjusted match. Short and long ready commentary phrases are separate for blind and sighted cricket. Events can be International, Domestic or Local, as a Tournament or Series, with host, planned number of matches and the structure for the number of teams. International teams carry their country names. Every match is numbered, and a match update and commentary box is always available before, during, at the innings break and after the match for weather, ground, delay, postponement, rescheduling, no result or cancellation with the reason.",

                "مسئلہ حل ہو گیا: پچھلی اپڈیٹ کے بعد BCW اطلاع کی آواز BCW Signature Rise کے بجائے ایک لمبی غلط آواز میں بج سکتی تھی۔ اب اطلاع پھر BCW Signature Rise ہی بجائے گی، بالکل ویسے جیسے Notification sounds میں منتخب ہے۔ اسکین شدہ اردو صفحات بھی جلد پڑھنا شروع کریں گے کیونکہ بہتر اردو پڑھائی تیار ہو تو ایک ہی صفحہ دو بار نہیں پڑھا جائے گا۔ Live Cricket، جو جانچ کے لیے ابھی Coming soon ہے، اب درخواست اور میچ شامل کرتے وقت پہلے Blind Cricket یا Sighted Cricket، پھر T20، ODI یا Custom اوورز پوچھے گا۔ بلائنڈ کھلاڑی صرف B1، B2 یا B3 ہوں گے، اختیاری کردار، بیٹنگ ہاتھ اور بولنگ تفصیل کے ساتھ؛ سائٹڈ میچ میں معمول کی کرکٹ، کھلاڑیوں کے کردار اور بولنگ انداز ہوں گے، بلائنڈ کیٹیگری یا ڈبل رنز نہیں۔ آؤٹ کی تمام اقسام اور نو بال کی وجوہات ایک لیبل والی Select سطر سے منتخب ہوں گی اور کمنٹری وجہ بتائے گی۔ منتظم بارش یا کسی اور وجہ سے اننگز جلد ختم کر سکے گا، اختیاری تفصیل لکھ سکے گا اور اگلی اننگز بدلے ہوئے اوورز اور ہدف سے شروع کر سکے گا؛ پوائنٹس اور نیٹ رن ریٹ بدلے ہوئے میچ کے مطابق ہوں گے۔ بلائنڈ اور سائٹڈ کرکٹ کے لیے مختصر اور لمبے تیار کمنٹری جملے الگ ہوں گے۔ ایونٹ International، Domestic یا Local ہو سکے گا، Tournament یا Series کے طور پر، میزبان، میچوں کی منصوبہ بند تعداد اور ٹیموں کی تعداد کے مطابق ڈھانچے کے ساتھ۔ بین الاقوامی ٹیموں کے ملک کے نام شامل ہوں گے۔ ہر میچ کا نمبر ہوگا، اور میچ سے پہلے، دوران، اننگز وقفے میں اور بعد میں موسم، میدان، تاخیر، ملتوی، دوبارہ شیڈول، بے نتیجہ یا منسوخی کی وجہ کے ساتھ میچ اپڈیٹ اور کمنٹری خانہ ہمیشہ موجود ہوگا۔"));
            a.put(entry("2.8.2", 40, "20 Dec 2026",
                "Problem fixed: sending a chat message could feel slow because it appeared only after waiting. Now your text or voice note appears at once as Sending, the writing box clears so you can write the next message, and if sending fails the message stays with a Retry button. Voice notes can be recorded either by tapping Record and then tapping Send, or by pressing and holding Record and releasing to send; with TalkBack, double-tap and hold Record, then release. Cancel recording remains available, and the recording timer no longer speaks by itself while Send is focused; swipe to the timer line to hear it. When a new message arrives in the chat you already have open, BCW's own in-chat received sound plays and no notification for that chat appears above; other chats and the closed or background app still use the normal notification. When the message is accepted, BCW's own short message-sent sound plays, then Message sent is announced.",
                "مسئلہ حل ہو گیا: چیٹ پیغام بھیجنا سست محسوس ہو سکتا تھا کیونکہ وہ انتظار کے بعد نظر آتا تھا۔ اب آپ کا متن یا وائس نوٹ فوراً Sending کے ساتھ نظر آئے گا، لکھنے کا خانہ خالی ہو جائے گا تاکہ اگلا پیغام لکھ سکیں، اور بھیجنا ناکام ہو تو پیغام Retry بٹن کے ساتھ رہے گا۔ وائس نوٹ دو طرح ریکارڈ ہو سکے گا: Record پر ٹیپ کر کے پھر Send پر ٹیپ کریں، یا Record دبا کر رکھیں اور چھوڑتے ہی بھیج دیں؛ TalkBack کے ساتھ Record پر ڈبل ٹیپ کر کے دبائے رکھیں، پھر چھوڑ دیں۔ Cancel recording موجود رہے گا، اور Send پر توجہ ہو تو ریکارڈنگ کا وقت خود نہیں بولے گا؛ وقت سننے کے لیے ٹائمر والی سطر پر سوائپ کریں۔ جو چیٹ پہلے سے کھلی ہو اس میں نیا پیغام آئے تو BCW کی اپنی چیٹ کے اندر موصول ہونے کی آواز بجے گی اور اس چیٹ کی اطلاع اوپر نہیں آئے گی؛ دوسری چیٹ اور بند یا پس منظر والی ایپ میں معمول کی اطلاع رہے گی۔ پیغام قبول ہونے پر BCW کی اپنی مختصر پیغام بھیجنے کی آواز بجے گی، پھر Message sent سنائی دے گا۔"));
            a.put(entry("2.8.1", 39, "19 Dec 2026",
                "Live Blind Cricket Matches is easier to use while it stays Coming soon for testing. The tournament request now goes step by step: event details, managers or scorers one by one with name confirmation, teams one by one, players with B1, B2, B3 or Open category, optional matches, then a full review before sending. Managers can add a match later, change the schedule with a delay reason, and add or remove managers safely. B1 bat runs are doubled automatically, while wide, bye and leg bye runs are not. Scoring now has quick buttons for runs and extras, optional short commentary can be added or corrected later for any ball, and ready phrases can be inserted where the scorer is writing. Playing players are chosen from the squad at match start, a substitute fielder can be noted, and a match ending or abandonment can carry a description. The points table and net run rate update from completed matches, all-out teams count their full overs, abandoned or no-result matches are left out, and rain-shortened overs or a revised target can be entered with a note beside the event rules. Each match has a stage, League or Group, Semi-final, Final, or Friendly or Series, and only League or Group matches count for points and net run rate. An innings and match summary is made automatically from the score, with top batter and bowler, result, target and points effect, and it can be copied. Tournament facts show most runs and wickets, highest score, best bowling, and most fours and sixes from recorded matches. Player of the Match, and separate B1, B2 and B3 Players of the Tournament, can be suggested from the figures and then chosen officially by the manager or committee with an optional reason. During a live match the newest ball stays at the top, the score updates in place without moving your place, and a Refresh score button or pull down refreshes at most once in 30 seconds. An open chat also updates in place when a new message arrives, without moving your place.",
                "Live Blind Cricket Matches جانچ کے دوران Coming soon رہتے ہوئے استعمال میں آسان ہو گیا ہے۔ ٹورنامنٹ کی درخواست اب مرحلہ وار ہوگی: ایونٹ کی تفصیل، نام کی تصدیق کے ساتھ منتظم یا اسکورر ایک ایک کر کے، ٹیمیں ایک ایک کر کے، B1، B2، B3 یا Open کیٹیگری کے ساتھ کھلاڑی، اختیاری میچ، پھر بھیجنے سے پہلے پوری تفصیل کی جانچ۔ منتظمین بعد میں میچ شامل کر سکیں گے، تاخیر کی وجہ کے ساتھ شیڈول بدل سکیں گے، اور منتظمین کو محفوظ طریقے سے شامل یا ہٹا سکیں گے۔ B1 کے بیٹ رنز خود ڈبل ہوں گے، جبکہ وائیڈ، بائی اور لیگ بائی کے رنز ڈبل نہیں ہوں گے۔ اسکور کے لیے اب رنز اور ایکسٹرا کے فوری بٹن ہوں گے، اختیاری مختصر کمنٹری کسی بھی گیند کے لیے بعد میں شامل یا درست کی جا سکے گی، اور تیار جملے وہیں شامل کیے جا سکیں گے جہاں اسکورر لکھ رہا ہو۔ کھیلنے والے کھلاڑی میچ شروع کرتے وقت ٹیم سے منتخب ہوں گے، متبادل فیلڈر کا نوٹ لکھا جا سکے گا، اور میچ ختم یا ترک کرنے کے ساتھ تفصیل بھی دی جا سکے گی۔ پوائنٹس جدول اور نیٹ رن ریٹ مکمل میچوں سے خود تازہ ہوں گے، آل آؤٹ ٹیم کے پورے اوورز شمار ہوں گے، ترک شدہ یا بے نتیجہ میچ شامل نہیں ہوں گے، اور بارش سے کم اوورز یا بدلا ہوا ہدف نوٹ کے ساتھ درج کیا جا سکے گا، ایونٹ کے اصول بھی ساتھ نظر آئیں گے۔ ہر میچ کا مرحلہ ہوگا، لیگ یا گروپ، سیمی فائنل، فائنل، یا دوستانہ یا سیریز، اور پوائنٹس اور نیٹ رن ریٹ صرف لیگ یا گروپ میچوں سے شمار ہوں گے۔ اننگز اور میچ کا خلاصہ اسکور سے خود بنے گا، نمایاں بیٹر اور بولر، نتیجہ، ہدف اور پوائنٹس کے اثر کے ساتھ، اور اسے نقل بھی کیا جا سکے گا۔ ٹورنامنٹ کے حقائق میں درج شدہ میچوں سے سب سے زیادہ رنز اور وکٹیں، سب سے بڑا اسکور، بہترین بولنگ اور سب سے زیادہ چوکے اور چھکے نظر آئیں گے۔ میچ کے بہترین کھلاڑی اور B1، B2 اور B3 کے الگ الگ ٹورنامنٹ کے بہترین کھلاڑیوں کی تجویز اعداد سے مل سکے گی اور پھر منتظم یا کمیٹی اختیاری وجہ کے ساتھ سرکاری انتخاب کر سکے گی۔ لائیو میچ میں نئی گیند سب سے اوپر رہے گی، اسکور آپ کی جگہ ہلائے بغیر وہیں تازہ ہوگا، اور Refresh score بٹن یا نیچے کھینچنے سے 30 سیکنڈ میں ایک بار تازہ ہوگا۔ کھلی ہوئی چیٹ بھی نیا پیغام آنے پر آپ کی جگہ ہلائے بغیر وہیں تازہ ہوگی۔"));
            a.put(entry("2.8.0", 38, "19 Dec 2026",
                "New: Live Blind Cricket Matches is being prepared. Live matches will appear first, tournaments and events below, and completed matches will stay inside their event with the scorecard and ball-by-ball history. Members will be able to request a tournament, and appointed managers or scorers will enter each ball for English commentary. For now it stays Coming soon for everyone while the admin team tests it; it will open only when the owner turns it on.",
                "نیا: Live Blind Cricket Matches تیار کیا جا رہا ہے۔ لائیو میچ پہلے آئیں گے، ٹورنامنٹ اور ایونٹ نیچے ہوں گے، اور مکمل میچ اپنے ایونٹ کے اندر اسکور کارڈ اور گیند بہ گیند تفصیل کے ساتھ رہے گا۔ ممبران ٹورنامنٹ کی درخواست بھیج سکیں گے، اور مقررہ منتظمین یا اسکورر ہر گیند درج کریں گے جس سے انگریزی کمنٹری بنے گی۔ فی الحال یہ سب کے لیے Coming soon رہے گا جبکہ ایڈمن ٹیم اس کی جانچ کرے گی؛ یہ صرف اس وقت کھلے گا جب مالک اسے آن کرے گا۔"));
            a.put(entry("2.7.1", 37, "19 Dec 2026",
                "Problems fixed: BCW Admin could still say it checks about every 15 minutes even when notifications now arrive straight away on that phone; the dashboard now says what is true for that phone. Also, the owner could show with an Admin tag beside the name instead of Owner; the tag now shows the actual place: Owner for the owner and Admin for team admins, in Public chat, on profiles and in the Live Voice Room. An admin who has not opened the updated app yet now shows online status not known yet instead of a blank, and opening either app counts as seen. New for the owner: Admin activity log on the dashboard shows admin actions, newest first, and team admins cannot delete it. The Notifications are allowed line is removed when notifications are already allowed. Report wording now says actions can be checked and a false accusation or false report may lead to a ban by the owner's decision, never automatically. When a message or Live Voice Room report is seen by the admin team, the reporter is now told, and told again when a voice-room report is resolved. New Reports section in Admin Chat lists message and Live Voice Room reports together with status, and marking seen or resolved tells the reporter. Per-mic audio evidence is not available yet. Members can now request a Live Voice Room event with title, description and start and end date and time; requests wait in Approvals, Event requests, and only an approved request schedules the event and makes the requester its host. Direct event scheduling by admins is removed; admins with the event right approve or reject requests and can end an event early. Automatic recording of events is not available yet; recording stays on the Admin phone as before. The owner can clear the Admin activity log after confirmation, and the clearing itself is recorded as the first new entry; team admins still cannot clear it.",
                "مسائل حل ہو گئے: BCW Admin اب بھی کہہ سکتا تھا کہ یہ تقریباً ہر پندرہ منٹ بعد جانچ کرتا ہے، حالانکہ اس فون پر اطلاعات اب فوراً آتی ہیں؛ ڈیش بورڈ اب وہی کہے گا جو اس فون کے لیے درست ہے۔ اس کے علاوہ مالک کے نام کے ساتھ Owner کے بجائے Admin ٹیگ آ سکتا تھا؛ اب ٹیگ اصل حیثیت دکھائے گا: مالک کے لیے Owner اور ٹیم ایڈمن کے لیے Admin، Public chat، profile اور Live Voice Room میں۔ جس ایڈمن نے ابھی اپڈیٹ شدہ ایپ نہیں کھولی، اس کے لیے خالی جگہ کے بجائے اب لکھا آئے گا کہ online status ابھی معلوم نہیں، اور دونوں میں سے کوئی بھی ایپ کھولنا دیکھا جانا شمار ہوگا۔ مالک کے لیے نیا: ڈیش بورڈ پر Admin activity log ایڈمن کے کام نئے پہلے دکھائے گا، اور ٹیم ایڈمن اسے مٹا نہیں سکے گا۔ اطلاعات پہلے سے اجازت یافتہ ہوں تو Notifications are allowed والی سطر ہٹا دی گئی ہے۔ رپورٹ کے الفاظ اب بتاتے ہیں کہ کاموں کی جانچ ہو سکتی ہے اور جھوٹے الزام یا جھوٹی رپورٹ پر مالک کے فیصلے سے پابندی لگ سکتی ہے، خودکار طور پر کبھی نہیں۔ جب پیغام یا Live Voice Room کی رپورٹ ایڈمن ٹیم دیکھ لے تو رپورٹ کرنے والے کو اب بتایا جائے گا، اور voice-room رپورٹ حل ہونے پر دوبارہ بتایا جائے گا۔ Admin Chat میں نیا Reports سیکشن پیغام اور Live Voice Room رپورٹیں حالت کے ساتھ ایک ساتھ دکھائے گا، اور دیکھا یا حل شدہ نشان لگانے پر رپورٹ کرنے والے کو بتایا جائے گا۔ فی مائیک آڈیو ثبوت ابھی دستیاب نہیں ہے۔ ممبران اب Live Voice Room ایونٹ کی درخواست عنوان، تفصیل اور شروع اور اختتام کی تاریخ اور وقت کے ساتھ بھیج سکتے ہیں؛ درخواستیں Approvals کے Event requests میں انتظار کریں گی، اور صرف منظور شدہ درخواست سے ایونٹ مقرر ہوگا اور درخواست دینے والا اس کا میزبان بنے گا۔ ایڈمن کا براہِ راست ایونٹ مقرر کرنا ختم کر دیا گیا ہے؛ ایونٹ حق رکھنے والے ایڈمن درخواستیں منظور یا رد کریں گے اور ایونٹ جلد ختم کر سکیں گے۔ ایونٹ کی خودکار ریکارڈنگ ابھی دستیاب نہیں ہے؛ ریکارڈنگ پہلے کی طرح Admin فون پر رہے گی۔ مالک تصدیق کے بعد Admin activity log صاف کر سکتا ہے، اور یہ صفائی خود پہلی نئی انٹری کے طور پر درج ہوگی؛ ٹیم ایڈمن اب بھی اسے صاف نہیں کر سکے گا۔"));
            a.put(entry("2.7.0", 36, "19 Dec 2026",
                "New: names in Public chat and profiles now show Online or when the person was last seen, with a choice in My profile for who can see it. Message and update notifications can now arrive straight away with the sender name and message grouped together, using BCW Signature Rise sound or your phone sound or silent, as you choose in Notification sounds. Document Reader now plays a start sound, a soft sound while a page is being read, and a finish sound when the page is ready; this can be turned off in the reader. Problem fixed: the Admin update screen could show the whole long update history; now it shows only the changes missed since the installed version. Older update notes have also been made plain and simple.",
                "نیا: Public chat اور profile میں نام کے ساتھ اب Online یا آخری بار دیکھے جانے کا وقت نظر آئے گا، اور My profile میں انتخاب ہوگا کہ یہ کون دیکھ سکتا ہے۔ پیغام اور اپڈیٹ کی اطلاع اب فوراً آ سکتی ہے، بھیجنے والے کے نام اور پیغام کے ساتھ ایک گروپ میں، BCW Signature Rise آواز، فون کی آواز یا خاموشی کے ساتھ، جیسا آپ Notification sounds میں منتخب کریں۔ Document Reader اب صفحہ پڑھنا شروع ہونے، پڑھائی کے دوران اور صفحہ تیار ہونے پر آواز دے گا؛ یہ reader میں بند بھی کی جا سکتی ہے۔ مسئلہ حل ہو گیا: Admin update screen پوری لمبی update history دکھا سکتی تھی؛ اب صرف موجودہ ورژن کے بعد چھوٹی ہوئی تبدیلیاں نظر آئیں گی۔ پرانی update تفصیلات بھی سادہ اور آسان کر دی گئی ہیں۔"));
            a.put(entry("2.6.0", 35, "19 Dec 2026",
                "Admin improvement: if an admin's public account uses a different email, the owner can now search for that member, check the name, email and status, and link the accounts after confirming. Linking with the same email still works as before.",
                "ایڈمن بہتری: اگر کسی ایڈمن کا پبلک اکاؤنٹ الگ ای میل سے ہو تو مالک اب اس ممبر کو تلاش کر کے نام، ای میل اور حالت دیکھ کر تصدیق کے بعد دونوں اکاؤنٹ جوڑ سکتا ہے۔ ایک جیسی ای میل سے جوڑنا پہلے کی طرح رہے گا۔"));
            a.put(entry("2.5.9", 34, "18 Dec 2026",
                "Problem fixed: in the Live Voice Room, your mic seat could show but your voice did not reach others. Now the mic starts properly when you take a seat. Playing music into the room stays paused until speaking and hearing are confirmed on two phones.",
                "مسئلہ حل ہو گیا: Live Voice Room میں آپ کی مائیک سیٹ نظر آ سکتی تھی مگر آپ کی آواز دوسروں تک نہیں پہنچتی تھی۔ اب سیٹ لینے پر مائیک درست طور پر شروع ہوگا۔ روم میں موسیقی چلانا اس وقت تک بند رہے گا جب تک دو فونوں پر بولنا اور سننا ثابت نہ ہو جائے۔"));
            a.put(entry("2.5.8", 33, "18 Dec 2026",
                "Problem fixed: joining the Live Voice Room could close the app. That problem is fixed, so joining should no longer throw you out of the app. Playing music into the room stays paused until joining is confirmed steady on a real phone.",
                "مسئلہ حل ہو گیا: Live Voice Room میں شامل ہونے پر ایپ بند ہو سکتی تھی۔ یہ مسئلہ درست کر دیا گیا ہے، اب شامل ہونے پر ایپ آپ کو باہر نہیں پھینکے گی۔ روم میں موسیقی چلانا اس وقت تک بند رہے گا جب تک اصل فون پر شامل ہونا مستحکم ثابت نہ ہو جائے۔"));
            a.put(entry("2.5.7", 32, "18 Dec 2026",
                "Problem fixed: joining the Live Voice Room could close the app or stop with an error. Joining is now safer and waits longer when the connection is slow, and tries once more by itself if the connection fails. If anything still goes wrong, you stay in the app with a plain message. Playing music into the room stays paused until joining is confirmed steady on a real phone.",
                "مسئلہ حل ہو گیا: Live Voice Room میں شامل ہونے پر ایپ بند ہو سکتی تھی یا خرابی آ کر رک سکتی تھی۔ اب شامل ہونا زیادہ محفوظ ہے، رابطہ سست ہو تو زیادہ انتظار کرے گا، اور رابطہ ناکام ہو تو خود ایک بار پھر کوشش کرے گا۔ پھر بھی کچھ خراب ہو تو آپ ایپ کے اندر رہیں گے اور صاف پیغام آئے گا۔ روم میں موسیقی چلانا اس وقت تک بند رہے گا جب تک اصل فون پر شامل ہونا مستحکم ثابت نہ ہو جائے۔"));
            a.put(entry("2.5.6", 31, "18 Dec 2026",
                "Problem fixed: the required update screen could appear for a moment, then disappear and be replaced by Home, and Back did nothing. Now the update screen stays in front with its Update now button until you update. Without internet the app still opens and offline tools work, as before. If your app is stuck on the old version and the update screen disappears, install this version once from the download link given by the admin team; after that, updates inside the app will work normally again. Joining the Live Voice Room is also safer, and joining waits longer and tries once more by itself if the connection is slow.",
                "مسئلہ حل ہو گیا: لازمی اپڈیٹ کی اسکرین ایک لمحے آ کر غائب ہو سکتی تھی، اس کی جگہ Home آ جاتا تھا اور Back بھی کام نہیں کرتا تھا۔ اب اپڈیٹ کی اسکرین اپنے Update now بٹن کے ساتھ سامنے رہے گی جب تک آپ اپڈیٹ نہ کر لیں۔ انٹرنیٹ نہ ہو تو ایپ پہلے کی طرح کھلے گی اور آف لائن ٹولز چلیں گے۔ اگر آپ کی ایپ پرانے ورژن پر پھنسی ہے اور اپڈیٹ کی اسکرین غائب ہو جاتی ہے تو یہ ورژن ایک بار ایڈمن ٹیم کے دیے ہوئے ڈاؤن لوڈ لنک سے install کر لیں؛ اس کے بعد ایپ کے اندر اپڈیٹ معمول کے مطابق چلے گی۔ Live Voice Room میں شامل ہونا بھی زیادہ محفوظ ہے، اور رابطہ سست ہو تو شامل ہونا زیادہ انتظار کرے گا اور خود ایک بار پھر کوشش کرے گا۔"));
            a.put(entry("2.5.5", 30, "18 Dec 2026",
                "Problem fixed: joining the Live Voice Room or opening the mic could throw some phones out of the app. Joining is now safer, and if anything still goes wrong you stay in the app with a plain message, and the room shows a check line that helps the admin team find the problem. Please note: playing music into the room is paused in this version while voice joining is made steady; speaking, listening, seats and chat work as normal, and music will return in a later update.",
                "مسئلہ حل ہو گیا: Live Voice Room میں شامل ہوتے یا مائیک کھولتے وقت کچھ فون ایپ سے باہر پھینکے جا سکتے تھے۔ اب شامل ہونا زیادہ محفوظ ہے، اور پھر بھی کچھ خراب ہو تو آپ ایپ کے اندر رہیں گے، صاف پیغام آئے گا، اور روم میں ایک جانچ کی سطر نظر آئے گی جو ایڈمن ٹیم کو مسئلہ تلاش کرنے میں مدد دے گی۔ یاد رہے کہ روم میں موسیقی چلانا اس ورژن میں عارضی طور پر بند ہے جب تک آواز میں شامل ہونا مستحکم نہ ہو جائے؛ بولنا، سننا، سیٹیں اور چیٹ معمول کے مطابق چلیں گی، اور موسیقی بعد کی اپڈیٹ میں واپس آئے گی۔"));
            a.put(entry("2.5.4", 29, "18 Dec 2026",
                "Problems fixed: the required update screen could disappear and be replaced by Home. Now, if an update is required, the update screen stays until you update. Without internet the app still opens and offline tools work, as before. Joining the Live Voice Room is safer: a problem while joining or opening the mic no longer throws you out of the app; you stay in the app, get a plain message, and seats and chat keep working.",
                "مسائل حل ہو گئے: لازمی اپڈیٹ کی اسکرین غائب ہو کر اس کی جگہ Home آ سکتا تھا۔ اب اگر اپڈیٹ لازمی ہو تو اپڈیٹ کی اسکرین اپڈیٹ کرنے تک رہے گی۔ انٹرنیٹ نہ ہو تو ایپ پہلے کی طرح کھلے گی اور آف لائن ٹولز چلیں گے۔ Live Voice Room میں شامل ہونا زیادہ محفوظ ہے: شامل ہوتے یا مائیک کھولتے وقت مسئلہ آئے تو ایپ آپ کو باہر نہیں پھینکے گی؛ آپ ایپ کے اندر رہیں گے، صاف پیغام آئے گا، اور سیٹیں اور چیٹ چلتی رہیں گی۔"));
            a.put(entry("2.5.3", 28, "18 Dec 2026",
                "Opening speed fixed, especially BCW Admin: the dashboard now appears at once with all its sections, and fresh counts arrive quietly behind it, instead of a blank screen while you waited. The public app also opens straighter to Home. Adding a YouTube channel is now simple: only the channel link is needed, and the app fills in the channel name and description from the link itself. Name and description are optional now, and there is no member count question for channels. Adding a WhatsApp group stays as before.",
                "کھلنے کی رفتار درست ہو گئی ہے، خاص طور پر BCW Admin: ڈیش بورڈ اب تمام سیکشنوں کے ساتھ فوراً آ جاتا ہے، اور تازہ گنتی خاموشی سے پیچھے آ جاتی ہے، خالی اسکرین پر انتظار نہیں ہوتا۔ پبلک ایپ بھی سیدھا Home پر کھلتی ہے۔ YouTube چینل شامل کرنا اب آسان ہے: صرف چینل کا لنک چاہیے، نام اور تفصیل ایپ خود لنک سے بھر لیتی ہے۔ نام اور تفصیل اب اختیاری ہیں، اور چینلز کے لیے ممبر گنتی نہیں پوچھی جاتی۔ WhatsApp گروپ شامل کرنا پہلے جیسا ہے۔"));
            a.put(entry("2.5.2", 27, "18 Dec 2026",
                "The app now opens and moves faster. Pages no longer say Loading, please wait on every screen: what you saw last time appears at once, and fresh information arrives quietly behind it without moving your place. Home appears immediately when the app opens, and a required update still appears as before. Only your own basic information is kept on your phone for this speed, and it is cleared when you log out. Home is in a clean order now, Language and Dark mode sit below the main items above Latest videos, and YouTube is one clear button: Open Blind Communication World on YouTube and subscribe. In Public WhatsApp Groups and YouTube Channels, the Add button is first at the top, the list below it is 20 per page with Previous page, Next page and jump to page, and the form opens only when you tap Add.",
                "ایپ اب تیزی سے کھلتی اور چلتی ہے۔ صفحے اب ہر اسکرین پر Loading, please wait نہیں کہتے: جو آپ نے پچھلی بار دیکھا تھا وہ فوراً آ جاتا ہے، اور تازہ معلومات خاموشی سے پیچھے آ جاتی ہیں، آپ کی جگہ نہیں ہلتی۔ ایپ کھلتے ہی Home فوراً آ جاتا ہے، اور لازمی اپڈیٹ پہلے کی طرح آئے گی۔ اس تیزی کے لیے فون پر صرف آپ کی اپنی بنیادی معلومات رکھی جاتی ہیں، اور لاگ آؤٹ پر صاف ہو جاتی ہیں۔ Home اب صاف ترتیب میں ہے، Language اور Dark mode اہم چیزوں کے نیچے Latest videos سے اوپر ہیں، اور YouTube ایک ہی واضح بٹن ہے: Open Blind Communication World on YouTube and subscribe۔ Public WhatsApp Groups اور YouTube Channels میں Add بٹن سب سے اوپر ہے، اس کے نیچے فہرست ایک صفحے پر 20 ہے، Previous page، Next page اور صفحے پر جانے کا انتخاب بھی ہے، اور فارم صرف Add دبانے پر کھلتا ہے۔"));
            a.put(entry("2.5.1", 26, "18 Dec 2026",
                "New: admin members can now be shown with an Admin tag. When an admin team member is also a member here, the owner can show Admin with their name in Public chat and on their profile, or show them as an ordinary member. In Message Admin team, a reply from the owner now shows Owner, and a reply from any other admin still shows only Admin team. Email and WhatsApp are still never shown publicly.",
                "نیا: ایڈمن ممبروں کو اب Admin ٹیگ کے ساتھ دکھایا جا سکتا ہے۔ جب ایڈمن ٹیم کا کوئی رکن یہاں ممبر بھی ہو تو مالک اس کے نام کے ساتھ Public chat اور اس کی پروفائل پر Admin دکھا سکتا ہے، یا اسے عام ممبر کے طور پر دکھا سکتا ہے۔ Message Admin team میں مالک کا جواب اب Owner دکھے گا، اور کسی دوسرے ایڈمن کا جواب اب بھی صرف Admin team دکھے گا۔ ای میل اور WhatsApp اب بھی کبھی عوامی طور پر نہیں دکھائے جاتے۔"));
            a.put(entry("2.5.0", 25, "18 Dec 2026",
                "New: Live Voice Room. One public room for approved members, open any time: 10 people can hold a mic seat and talk, and everyone else can listen and use the text chat inside the room. For arranged programmes there is an event mode: only the event hosts can speak, and a host can play music or a file into the room with its own volume, lowered automatically under speech so voices stay clear. Live audio passes through BCW's own system to reach the room and is not stored; nobody can hear past audio. The only recording possible is when an admin starts one, the room is always told first, and that recording saves on the admin's phone. The app is bigger now because live voice is inside it. The room may show Coming soon until it is opened for everyone. Problem fixed: the Gender choice in registration is now always reachable by swiping, in the right order, and if you tap Register without choosing, focus lands on Gender so you can choose Male, Female or Other.",
                "نیا: Live Voice Room۔ منظور شدہ ممبروں کے لیے ایک پبلک روم، کسی بھی وقت کھلا: 10 لوگ مائیک سیٹ لے کر بات کر سکتے ہیں، اور باقی سب سن سکتے ہیں اور روم کے اندر ٹیکسٹ چیٹ استعمال کر سکتے ہیں۔ طے شدہ پروگراموں کے لیے ایونٹ موڈ ہے: صرف ایونٹ کے میزبان بول سکیں گے، اور میزبان روم میں موسیقی یا فائل چلا سکے گا، اس کی اپنی آواز کے ساتھ، جو بولنے کے دوران خود کم ہو جائے گی تاکہ آوازیں صاف رہیں۔ لائیو آواز BCW کے اپنے نظام سے گزر کر روم تک پہنچتی ہے اور محفوظ نہیں ہوتی؛ گزری ہوئی آواز کوئی نہیں سن سکتا۔ ریکارڈنگ صرف تب ممکن ہے جب ایڈمن شروع کرے، روم کو ہمیشہ پہلے بتایا جائے گا، اور وہ ریکارڈنگ ایڈمن کے فون پر محفوظ ہوگی۔ ایپ اب بڑی ہو گئی ہے کیونکہ لائیو آواز اس کے اندر ہے۔ جب تک روم سب کے لیے کھولا نہیں جاتا، یہ Coming soon دکھا سکتا ہے۔ مسئلہ حل ہو گیا: رجسٹریشن میں Gender کا انتخاب اب swipe سے ہمیشہ پہنچ میں ہوگا، درست ترتیب میں، اور اگر آپ انتخاب کیے بغیر Register دبائیں تو فوکس Gender پر آ جائے گا تاکہ آپ Male، Female یا Other چن سکیں۔"));
            a.put(entry("2.4.1", 24, "18 Dec 2026",
                "Problems fixed in Document Reader: if a scanned Urdu page is read while better Urdu reading is still downloading, that first reading is now clearly marked as temporary, and the page is read again automatically when the download finishes, instead of keeping the first weaker reading. Broken lines are now joined into complete sentences in every language, so one swipe does not stop in the middle of a sentence. Please note: small Nastaliq print in scanned books will still have mistakes; clear print and English read best. Your documents are never sent to any outside service; reading stays on your phone.",
                "Document Reader میں مسائل حل ہو گئے: اگر اسکین شدہ اردو صفحہ اس وقت پڑھا جائے جب بہتر اردو پڑھائی ابھی ڈاؤن لوڈ ہو رہی ہو، تو پہلی پڑھائی اب واضح طور پر عارضی بتائی جائے گی، اور ڈاؤن لوڈ مکمل ہوتے ہی صفحہ خود دوبارہ پڑھا جائے گا، پہلی کمزور پڑھائی باقی نہیں رہے گی۔ ٹوٹی ہوئی سطریں اب ہر زبان میں مکمل جملوں میں جوڑ دی جائیں گی، تاکہ ایک swipe جملے کے درمیان نہ رکے۔ یاد رہے کہ اسکین شدہ کتابوں کی چھوٹی نستعلیق طباعت میں غلطیاں پھر بھی ہوں گی؛ صاف طباعت اور انگریزی سب سے بہتر پڑھے جائیں گے۔ آپ کی دستاویزات کسی بیرونی سروس کو کبھی نہیں بھیجی جاتیں؛ پڑھائی آپ کے فون پر ہی ہوتی ہے۔"));
            a.put(entry("2.4.0", 23, "18 Dec 2026",
                "Better Urdu reading in Document Reader: for Urdu and Arabic-script scanned pages, better reading now downloads once, about 13 MB, into the app and then works without internet on your phone. Your documents are never sent to any outside service. Please note: small Nastaliq print in scanned books will still have mistakes, but the meaning comes through better than before; clear print and English read best. In every language, broken lines are now joined so one swipe reads a complete sentence or paragraph instead of stopping in the middle. Tasbih Counter fixed: counting stops exactly at the count you set and never goes past it. You can set the count in one tasbih and how many tasbih to complete; when one tasbih completes it is announced, and you can start the next tasbih or stop there.",
                "Document Reader میں اردو کی بہتر پڑھائی: اردو اور عربی رسم الخط کے اسکین شدہ صفحات کے لیے اب بہتر پڑھائی ایک بار، تقریباً 13 MB، ایپ میں ڈاؤن لوڈ ہوگی اور پھر آپ کے فون پر انٹرنیٹ کے بغیر چلے گی۔ آپ کی دستاویزات کسی بیرونی سروس کو کبھی نہیں بھیجی جاتیں۔ یاد رہے کہ اسکین شدہ کتابوں کی چھوٹی نستعلیق طباعت میں غلطیاں پھر بھی ہوں گی، مگر مفہوم پہلے سے بہتر سمجھ آئے گا؛ صاف طباعت اور انگریزی سب سے بہتر پڑھے جائیں گے۔ ہر زبان میں ٹوٹی ہوئی سطریں اب جوڑ دی جائیں گی تاکہ ایک swipe میں آدھا جملہ نہیں، مکمل جملہ یا پیراگراف پڑھا جائے۔ تسبیح کاؤنٹر درست ہو گیا ہے: شمار بالکل مقررہ تعداد پر رکے گا، اس سے آگے نہیں بڑھے گا۔ آپ ایک تسبیح کی تعداد اور یہ بھی مقرر کر سکتے ہیں کہ کتنی تسبیحیں مکمل کرنی ہیں؛ ایک تسبیح مکمل ہونے پر اعلان ہوگا، پھر آپ اگلی تسبیح شروع کر سکتے ہیں یا وہیں رک سکتے ہیں۔"));
            a.put(entry("2.3.2", 22, "18 Dec 2026",
                "Document Reader improvement: dense scanned pages with columns now read somewhat better, and Urdu word spacing is kept better. Please note: small Nastaliq print in scanned books can still have many mistakes; clear large print and English read best. Reading stays on your phone; your documents are not sent to any outside service.",
                "Document Reader میں بہتری: کالموں والے گھنے اسکین شدہ صفحات اب کچھ بہتر پڑھے جائیں گے، اور اردو لفظوں کے درمیان فاصلہ بہتر رہے گا۔ یاد رہے کہ اسکین شدہ کتابوں کی چھوٹی نستعلیق طباعت میں اب بھی بہت سی غلطیاں ہو سکتی ہیں؛ صاف بڑی طباعت اور انگریزی سب سے بہتر پڑھے جائیں گے۔ پڑھائی آپ کے فون پر ہی ہوتی ہے؛ آپ کی دستاویزات کسی بیرونی سروس کو نہیں بھیجی جاتیں۔"));
            a.put(entry("2.3.1", 21, "18 Dec 2026",
                "Document Reader improvement: scanned book pages with columns, and two-page spread scans, are now read column by column in the correct order, so lines from different columns no longer mix together. Urdu letters are written in their proper Urdu forms, so the screen reader pronounces them better. Inside tools, messages are now in English only; Urdu explanation stays on the important screens like registration, login and updates. Please note: very small Nastaliq print in scanned books can still have mistakes; clear large print and English read best. The app is smaller now: Urdu and English reading are inside the app, and other languages download once into the app when first needed, then work without internet.",
                "Document Reader میں بہتری: کالموں والے اسکین شدہ کتابی صفحات اور دو صفحات کے پھیلاؤ والے اسکین اب کالم بہ کالم درست ترتیب میں پڑھے جائیں گے، تاکہ مختلف کالموں کی سطریں آپس میں گڈمڈ نہ ہوں۔ اردو حروف اب اپنی درست اردو شکل میں لکھے جائیں گے، تاکہ اسکرین ریڈر انہیں بہتر بولے۔ ٹولز کے اندر پیغامات اب صرف انگریزی میں ہوں گے؛ اردو وضاحت اہم جگہوں پر رہے گی، جیسے رجسٹریشن، لاگ اِن اور اپڈیٹ۔ یاد رہے کہ اسکین شدہ کتابوں کی بہت چھوٹی نستعلیق طباعت میں غلطیاں پھر بھی ہو سکتی ہیں؛ صاف بڑی طباعت اور انگریزی سب سے بہتر پڑھے جائیں گے۔ ایپ اب چھوٹی ہو گئی ہے: اردو اور انگریزی کی پڑھائی ایپ کے اندر ہے، اور دوسری زبانیں پہلی ضرورت پر ایک بار ایپ میں ڈاؤن لوڈ ہو جائیں گی، پھر انٹرنیٹ کے بغیر چلیں گی۔"));
            a.put(entry("2.3.0", 20, "17 Dec 2026",
                "Dark mode is here: tap Dark mode next to the Language button for a beautiful black background with light text, in the whole app including tools and chat. Tap Light mode to go back. Your choice is remembered. Document Reader now reads more languages: Urdu, English, Arabic, Persian, Hindi, Bengali and Punjabi are inside the app, and Pashto, Sindhi and Turkish download once when first needed, then work without internet. The language of a document is recognised automatically. Pages are read more clearly, columns come in the right order, and meaningless stray letters are removed. A cover or picture-only page now says so plainly. Very small print can still have some mistakes.",
                "ڈارک موڈ آ گیا ہے: Language بٹن کے ساتھ Dark mode دبائیں، پوری ایپ میں خوبصورت کالا پس منظر اور ہلکی لکھائی ہو جائے گی، ٹولز اور چیٹ سمیت۔ واپس آنے کے لیے Light mode دبائیں۔ آپ کی پسند یاد رہے گی۔ Document Reader اب زیادہ زبانیں پڑھتا ہے: اردو، انگریزی، عربی، فارسی، ہندی، بنگالی اور پنجابی ایپ کے اندر ہیں، اور پشتو، سندھی اور ترکی پہلی ضرورت پر ایک بار ڈاؤن لوڈ ہوں گی، پھر انٹرنیٹ کے بغیر چلیں گی۔ دستاویز کی زبان خود پہچانی جائے گی۔ صفحات زیادہ صفائی سے پڑھے جائیں گے، کالم درست ترتیب میں آئیں گے، اور بے معنی اضافی حروف ہٹا دیے جائیں گے۔ سرورق یا صرف تصویر والا صفحہ اب صاف بتا دے گا۔ بہت چھوٹی طباعت میں کچھ غلطیاں پھر بھی ہو سکتی ہیں۔"));
            a.put(entry("2.2.7", 19, "17 Dec 2026",
                "Problem fixed: reading scanned pages in Document Reader now truly works. Before, scanned pages could say the page could not be read. Now scanned and picture pages read on your phone with no download and no internet needed. The app is a little bigger because of this.",
                "مسئلہ حل ہو گیا: Document Reader میں اسکین شدہ صفحات کی پڑھائی اب واقعی کام کرے گی۔ پہلے اسکین شدہ صفحات پر یہ آ سکتا تھا کہ صفحہ نہیں پڑھا جا سکا۔ اب اسکین شدہ اور تصویری صفحات آپ کے فون پر بغیر ڈاؤن لوڈ اور بغیر انٹرنیٹ کے پڑھے جائیں گے۔ اسی وجہ سے ایپ تھوڑی بڑی ہو گئی ہے۔"));
            a.put(entry("2.2.6", 18, "17 Dec 2026",
                "Problem fixed: Document Reader no longer closes the app on large scanned books. A big scanned PDF now opens quickly and the whole document loads quietly, one page at a time, showing pages ready, and the page you jump to is read first. You can read ready pages while the rest load, and stop the loading any time. If a page cannot be read, the app stays open and tells you plainly instead of closing.",
                "مسئلہ حل ہو گیا: Document Reader اب بڑی اسکین شدہ کتابوں پر ایپ بند نہیں کرے گا۔ بڑی اسکین شدہ PDF اب جلدی کھلے گی اور پوری دستاویز خاموشی سے لوڈ ہوگی، ایک وقت میں ایک صفحہ، تیار صفحات کی تعداد نظر آئے گی، اور جس صفحے پر آپ جائیں گے وہ پہلے پڑھا جائے گا۔ باقی لوڈ ہوتے ہوئے آپ تیار صفحات پڑھ سکتے ہیں، اور لوڈنگ کسی وقت روک بھی سکتے ہیں۔ اگر کوئی صفحہ نہ پڑھا جا سکے تو ایپ بند ہونے کے بجائے کھلی رہے گی اور صاف بتا دے گی۔"));
            a.put(entry("2.2.5", 17, "17 Dec 2026",
                "Small improvement: the app now checks for a new update in the background less often, to save battery. Opening the app still checks for an update immediately, so you will not miss an update. Document Reader now reads scanned and picture PDF pages in Urdu and English, keeping the document's own paragraphs and order. If a PDF's built-in text is broken and shows symbols instead of words, the app now reads those pages from the page picture instead of showing meaningless text. You can now copy this page, copy your selected pages, or copy the complete file text. The first time you use this reading, it downloads free once, about 13 MB, with internet; after that it works without internet.",
                "چھوٹی بہتری: ایپ اب پس منظر میں نئی اپڈیٹ کم بار دیکھے گی تاکہ بیٹری بچے۔ ایپ کھولنے پر اپڈیٹ پھر بھی فوراً نظر آئے گی، اس لیے کوئی اپڈیٹ آپ سے نہیں چھوٹے گی۔ Document Reader اب اسکین شدہ اور تصویری PDF صفحات اردو اور انگریزی میں پڑھتا ہے، دستاویز کے اپنے پیراگراف اور ترتیب کے ساتھ۔ اگر کسی PDF کا اندرونی متن خراب ہو اور لفظوں کی جگہ علامتیں آئیں تو ایپ اب وہ صفحات صفحے کی تصویر سے پڑھے گی، بے معنی متن نہیں دکھائے گی۔ اب آپ یہ صفحہ، اپنے منتخب صفحات، یا پوری فائل کا متن کاپی بھی کر سکتے ہیں۔ پہلی بار یہ پڑھائی استعمال کرنے پر یہ ایک بار مفت ڈاؤن لوڈ ہوگی، تقریباً 13 MB، انٹرنیٹ کے ساتھ؛ اس کے بعد یہ انٹرنیٹ کے بغیر چلے گی۔"));
            a.put(entry("2.2.4", 16, "17 Dec 2026",
                "Notepad is now bigger: write assignments and large notes, with text tools inside Notepad and export as TXT, PDF, Word, Excel, PowerPoint, RTF, HTML, Markdown or CSV. There is no separate Text Tools tool now. Latest videos now shows real videos from Blind Communication World. Gender is asked only once, at registration or one time for existing users, and no longer shows on Home. New My profile on Home: add your qualification, about me, city, date of birth and gender, and choose public or private for each one. Name change is now inside My profile. In Public chat you can now reply to a message and view a member profile. Your email and WhatsApp are never shown to other members. Profile changes now wait for admin approval: name, gender, qualification, about me, hobbies and your other profile details show only after the admin approves them, while public and private choices apply immediately. My profile has more optional details: occupation, country, languages, favourite book, music, food and sport, interests, skills, and yes or no questions, each with its own public or private choice. In Message Admin team you can now send voice notes up to 2 minutes, and the admin team can reply with voice notes too. Voice notes are never in public chat. Recording a voice note puts you straight on Send voice note, with Cancel recording next to it. Long press any chat message for options: reply, view profile, copy, delete for me or clear chat for me. Delete for me hides messages only on your phone; other members still see them. In Public chat, long press another member's message and choose Report message to send a private report to the admin team, with a written reason, a voice note, or both. The report appears in your Message Admin team thread, not in public chat. Choose your language from the Language button with search: English, Urdu, Arabic, Hindi, Pashto, Sindhi, Punjabi, Gujarati, Marathi, Bengali, Tamil, Telugu, Malayalam, Kannada, Persian and Turkish. Main screens change language; inside tools stays English for now. Important screens now also explain things in Urdu: registration, login, verification code, waiting for approval, profile, permissions, update and voice notes.",
                "Notepad اب بڑا ہے: اسائنمنٹ اور بڑے نوٹس لکھیں، متن کے ٹولز اب Notepad کے اندر ہیں، اور TXT، PDF، Word، Excel، PowerPoint، RTF، HTML، Markdown یا CSV میں export کریں۔ اب الگ Text Tools ٹول نہیں ہے۔ Latest videos میں اب Blind Communication World کی اصل ویڈیوز آتی ہیں۔ جنس صرف ایک بار پوچھی جاتی ہے، رجسٹریشن پر یا پرانے صارفین سے ایک بار، اور Home پر اب نظر نہیں آتی۔ Home پر نیا My profile: اپنی تعلیم، اپنے بارے میں، شہر، تاریخ پیدائش اور جنس شامل کریں، اور ہر ایک کے لیے public یا private منتخب کریں۔ نام کی تبدیلی اب My profile کے اندر ہے۔ Public chat میں اب آپ کسی پیغام کا جواب دے سکتے ہیں اور ممبر کی پروفائل دیکھ سکتے ہیں۔ آپ کا ای میل اور WhatsApp دوسرے ممبرز کو کبھی نہیں دکھایا جاتا۔ پروفائل کی تبدیلیاں اب ایڈمن کی منظوری کے بعد نظر آئیں گی، جبکہ public یا private کا انتخاب فوراً لاگو ہوگا۔ My profile میں مزید اختیاری تفصیلات شامل ہیں: پیشہ، ملک، زبانیں، پسندیدہ کتاب، موسیقی، کھانا اور کھیل، دلچسپیاں، مہارتیں اور ہاں یا نہ کے سوالات، ہر ایک کے لیے الگ public یا private انتخاب۔ Message Admin team میں اب 2 منٹ تک کے وائس نوٹس بھیج سکتے ہیں اور ایڈمن ٹیم بھی وائس نوٹ میں جواب دے سکتی ہے۔ وائس نوٹس Public chat میں کبھی نہیں ہوتے۔ وائس نوٹ ریکارڈ کرتے ہی آپ سیدھا Send voice note پر آ جاتے ہیں اور Cancel recording اس کے ساتھ ہوتا ہے۔ کسی بھی چیٹ پیغام پر long press کریں: reply، profile دیکھنا، copy، delete for me یا clear chat for me۔ Delete for me پیغام صرف آپ کے فون پر چھپاتا ہے؛ دوسرے ممبرز اسے دیکھ سکتے ہیں۔ Public chat میں کسی دوسرے ممبر کے پیغام پر long press کر کے Report message منتخب کریں اور ایڈمن ٹیم کو نجی رپورٹ بھیجیں؛ وجہ لکھ سکتے ہیں، وائس نوٹ بھیج سکتے ہیں یا دونوں۔ رپورٹ آپ کے Message Admin team میں نظر آئے گی، Public chat میں نہیں۔ Language بٹن سے تلاش کے ساتھ اپنی زبان منتخب کریں: انگریزی، اردو، عربی، ہندی، پشتو، سندھی، پنجابی، گجراتی، مراٹھی، بنگالی، تمل، تیلگو، ملیالم، کنڑ، فارسی اور ترکی۔ اہم اسکرینز کی زبان بدلے گی؛ ٹولز کے اندر فی الحال انگریزی رہے گی۔ اہم اسکرینز پر اب اردو میں بھی وضاحت ہے: رجسٹریشن، لاگ ان، تصدیقی کوڈ، منظوری کا انتظار، پروفائل، اجازتیں، اپڈیٹ اور وائس نوٹس۔"));
            a.put(entry("2.2.3", 15, "17 Dec 2026",
                "Some tools or sections may show Coming soon while they are being prepared, and open for you in a later update. Labels and messages were cleaned up so the screen reader reads them clearly, and repeated headings were removed. Small problems fixed.",
                "کچھ ٹولز یا حصے تیاری کے دوران Coming soon لکھ کر نظر آ سکتے ہیں، اور بعد کی اپڈیٹ میں آپ کے لیے کھل جائیں گے۔ نام اور پیغامات صاف کیے گئے تاکہ اسکرین ریڈر انہیں واضح پڑھے، اور دہرائے جانے والے عنوان ہٹا دیے گئے۔ چھوٹے مسائل بھی حل کیے گئے۔"));
            a.put(entry("2.2.2", 14, "17 Dec 2026",
                "Update is now required: when you are online and an update is available, please update now to keep using the app; there is no Later option. Without internet the app still opens and offline tools work. Small problems fixed, and the register screen is simpler.",
                "اب اپڈیٹ لازمی ہے: انٹرنیٹ ہو اور اپڈیٹ موجود ہو تو ایپ استعمال کرنے کے لیے ابھی اپڈیٹ کریں؛ Later کا اختیار نہیں ہے۔ انٹرنیٹ نہ ہو تو ایپ کھلے گی اور آف لائن ٹولز چلیں گے۔ چھوٹے مسائل حل کیے گئے، اور رجسٹریشن کی اسکرین آسان کی گئی۔"));
            a.put(entry("2.2.1", 13, "17 Dec 2026",
                "New sections on Home: Public WhatsApp Groups and YouTube Channels. Coming soon: very soon these will open for you, and you will be able to add your own WhatsApp group or YouTube channel after admin approval. Submissions are not open yet. Small problems fixed.",
                "Home پر نئے حصے: Public WhatsApp Groups اور YouTube Channels۔ جلد آ رہا ہے: بہت جلد یہ آپ کے لیے کھلیں گے، اور آپ ایڈمن کی منظوری کے بعد اپنا WhatsApp گروپ یا YouTube چینل شامل کر سکیں گے۔ درخواستیں ابھی کھلی نہیں ہیں۔ چھوٹے مسائل بھی حل کیے گئے۔"));
            a.put(entry("2.2.0", 12, "17 Dec 2026",
                "All 15 tools are now proper Android tools in categories with icons and search: Document Reader, Notepad, File Manager, Calculator, Audio Editor, Video Editor, Voice Recorder, Permission Centre, Reader, Tasbih, Converter, Zakat, Age, Password Generator and Stopwatch. Tools work without internet after login. Registration now needs a Gmail address and gender, Male, Female or Other; existing users are asked once. The WhatsApp number example shows your country code. Storage permission is now required so File Manager and the editors can use your files. The app does not run while a VPN is on. Home now has Join Blind Communication World with YouTube, WhatsApp Channel and WhatsApp Community. You will get a notification when an update is available. Small problems fixed.",
                "اب تمام 15 ٹولز باقاعدہ Android ٹولز ہیں، زمروں، آئیکنز اور تلاش کے ساتھ: Document Reader، Notepad، File Manager، Calculator، Audio Editor، Video Editor، Voice Recorder، Permission Centre، Reader، Tasbih، Converter، Zakat، Age، Password Generator اور Stopwatch۔ لاگ اِن کے بعد ٹولز انٹرنیٹ کے بغیر بھی چلتے ہیں۔ رجسٹریشن کے لیے اب Gmail ایڈریس اور جنس، مرد، عورت یا دیگر، لازم ہے؛ پرانے صارفین سے ایک بار پوچھا جائے گا۔ WhatsApp نمبر کی مثال میں آپ کے ملک کا کوڈ آئے گا۔ File Manager اور ایڈیٹرز کے لیے اسٹوریج اجازت اب لازم ہے تاکہ وہ آپ کی فائلیں استعمال کر سکیں۔ VPN آن ہو تو ایپ نہیں چلے گی۔ Home پر Join Blind Communication World میں YouTube، WhatsApp Channel اور WhatsApp Community شامل ہیں۔ اپڈیٹ آنے پر اطلاع ملے گی۔ چھوٹے مسائل بھی حل کیے گئے۔"));
            a.put(entry("2.1.4", 11, "17 Dec 2026",
                "Problem fixed: the click sound now works properly. Every button and clickable thing in both apps now gives the standard Android click sound when you activate it.",
                "مسئلہ حل ہو گیا: کلک کی آواز اب درست کام کرے گی۔ دونوں ایپس میں ہر بٹن اور دبانے والی چیز اب دبانے پر عام Android کلک آواز دے گی۔"));
            a.put(entry("2.1.3", 10, "17 Dec 2026",
                "Document Reader wording made clear with a book example: in Choose any pages to read, type one or more page numbers from anywhere in the book or document. Numbers shown are only an example. Chosen pages open together, like a small book of chosen pages, with Next and Previous among them.",
                "Document Reader کے الفاظ کتاب کی مثال سے صاف کیے گئے: Choose any pages to read میں کتاب یا دستاویز کے کہیں سے بھی ایک یا زیادہ صفحوں کے نمبر لکھیں۔ دکھائے گئے نمبر صرف مثال ہیں۔ منتخب صفحات اکٹھے کھلیں گے، منتخب صفحات کی چھوٹی کتاب کی طرح، ان میں Next اور Previous بھی ہوں گے۔"));
            a.put(entry("2.1.2", 9, "17 Dec 2026",
                "What's new: you can now read what changed in this update and in every previous update. If you skipped some updates, the update screen shows all the changes since your version together.",
                "نیا کیا ہے: اب آپ اس اپڈیٹ اور پچھلی تمام اپڈیٹس کی تبدیلیاں پڑھ سکتے ہیں۔ اگر آپ سے کچھ اپڈیٹس رہ گئی ہوں تو اپڈیٹ کی اسکرین آپ کے ورژن کے بعد کی ساری تبدیلیاں اکٹھی دکھائے گی۔"));
            a.put(entry("2.1.1", 8, "17 Dec 2026",
                "Full name change: you can request a new full name from Account. Your name changes only after the admin approves the request.",
                "پورا نام بدلنا: Account سے نئے پورے نام کی درخواست بھیج سکتے ہیں۔ نام تبھی بدلے گا جب ایڈمن درخواست منظور کرے گا۔"));
            a.put(entry("2.1.0", 7, "17 Dec 2026",
                "New Document Reader tool: read PDF, Word, Excel, PowerPoint, EPUB and every kind of text file page by page, with next page, previous page, jump to page, and choose any pages: type one or more page numbers from anywhere in the book or document, numbers shown are only an example. Chosen pages open together, like a small book of chosen pages. The app also appears when you open or share a document.",
                "نیا Document Reader ٹول: PDF، Word، Excel، PowerPoint، EPUB اور ہر طرح کی ٹیکسٹ فائل صفحہ بہ صفحہ پڑھیں، اگلا صفحہ، پچھلا صفحہ، صفحے پر جانا، اور کوئی بھی صفحات منتخب کرنا: کتاب یا دستاویز کے کہیں سے بھی ایک یا زیادہ صفحوں کے نمبر لکھیں، دکھائے گئے نمبر صرف مثال ہیں۔ منتخب صفحات اکٹھے کھلیں گے، منتخب صفحات کی چھوٹی کتاب کی طرح۔ دستاویز کھولنے یا شیئر کرنے پر بھی ایپ نظر آئے گی۔"));
            a.put(entry("2.0.2", 6, "17 Dec 2026",
                "Problem fixed: after installing an update, the update message does not come again. Your app version is now shown in Account.",
                "مسئلہ حل ہو گیا: اپڈیٹ install ہونے کے بعد اپڈیٹ کا پیغام دوبارہ نہیں آئے گا۔ آپ کی ایپ کا ورژن اب Account میں بھی دکھتا ہے۔"));
            a.put(entry("2.0.1", 5, "17 Dec 2026",
                "Our thinking, your future. The Blind Communication World tagline is now on every screen of both apps.",
                "ہماری سوچ، آپ کا مستقبل۔ Blind Communication World کی ٹیگ لائن اب دونوں ایپس کی ہر اسکرین پر ہے۔"));
            a.put(entry("2.0", 4, "17 Dec 2026",
                "The app is now a proper Android app, so screen reader gestures feel like other Android apps. Updates now come inside the app with an Update now button. Location permission is asked once at the start, and it is optional.",
                "ایپ اب باقاعدہ Android ایپ ہے، اس لیے اسکرین ریڈر کے اشارے دوسری Android ایپس جیسے محسوس ہوں گے۔ اپڈیٹ اب ایپ کے اندر Update now بٹن کے ساتھ آئے گی۔ لوکیشن کی اجازت شروع میں ایک بار پوچھی جائے گی، اور یہ اختیاری ہے۔"));
            a.put(entry("1.4.1", 3, "17 Dec 2026",
                "Admin visitors section made clear: every number now has a word before it, times show am and pm, and visitors can be searched like users.",
                "ایڈمن کا وزٹر سیکشن صاف کیا گیا: ہر عدد سے پہلے لفظ آئے گا، وقت am اور pm کے ساتھ آئے گا، اور وزٹر بھی صارفین کی طرح تلاش کیے جا سکیں گے۔"));
            a.put(entry("1.4.0", 2, "17 Dec 2026",
                "Text chat added: public chat for approved users under their registered name, and Message Admin team for a private message to the admin team.",
                "ٹیکسٹ چیٹ شامل: منظور شدہ صارف اپنے رجسٹریشن والے نام سے پبلک چیٹ کریں گے، اور Message Admin team سے ایڈمن ٹیم کو نجی پیغام بھیج سکیں گے۔"));
            a.put(entry("1.3", 1, "16 Dec 2026",
                "Registration with email code, waiting for admin approval, separate BCW Admin app, user categories with search and copy, visitor details, device and city details, separate rights for each admin, and updates that arrive when you open the app.",
                "ای میل کوڈ سے رجسٹریشن، ایڈمن کی منظوری کا انتظار، الگ BCW Admin ایپ، تلاش اور کاپی کے ساتھ صارفین کے سیکشن، وزٹر کی تفصیل، موبائل اور شہر کی تفصیل، ہر ایڈمن کے الگ اختیارات، اور ایپ کھولنے پر آنے والی اپڈیٹ۔"));
        } catch (Exception ignored) {}
        return a;
    }

    private static JSONObject entry(String version, int seq,
                                    String date, String changes,
                                    String changesUr) throws Exception {
        JSONObject e = new JSONObject();
        e.put("version", version);
        e.put("seq", seq);
        e.put("date", date);
        e.put("changes", changes);
        e.put("changesUr", changesUr);
        return e;
    }
}
