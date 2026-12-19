package __PACKAGE__;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * What's new and previous updates: the permanent version history.
 * Canonical data lives on the backend (backend/src/changelog.js,
 * GET /api/app/changelog) so history grows with every release; a
 * bundled copy below is the offline fallback. Every version is one
 * swipe stop: "Version X, date. Changes... Urdu..."
 *
 * The update screen uses changesSince from /api/app/apk?installed=<vc>
 * so a user who skipped several updates sees every in-between change
 * together, newest first. Account opens this full-history screen.
 */
public final class Changelog {
    private Changelog() {}

    public static final String BUTTON_LABEL = "What's new and previous updates";

    /** Open the full-history screen (Account, update screen). */
    public static void open(final MainActivity act) {
        act.navShow(new Ui.Factory() {
            public Ui.Screen create() { return screen(act); }
        });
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
        ApiClient.get(act, "/api/app/changelog?installed="
                + ApiClient.installedVersionCode(act), false,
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
        body.removeAllViews();
        if (entries.length() == 0) {
            body.addView(Ui.lineText(act, "No update history yet."));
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
            a.put(entry("2.6.0", "19 Dec 2026",
                "Admin improvement: if an admin's public account uses a different email, the owner can now search for that member, check the name, email and status, and link the accounts after confirming. Linking with the same email still works as before.",
                "ایڈمن بہتری: اگر کسی ایڈمن کا پبلک اکاؤنٹ الگ ای میل سے ہو تو مالک اب اس ممبر کو تلاش کر کے نام، ای میل اور حالت دیکھ کر تصدیق کے بعد دونوں اکاؤنٹ جوڑ سکتا ہے۔ ایک جیسی ای میل سے جوڑنا پہلے کی طرح رہے گا۔"));
            a.put(entry("2.5.9", "18 Dec 2026",
                "Bug fix: in the Live Voice Room the mic seat could show but the mic did not actually start, so no voice went to others. The app was looking for its own mic by comparing objects that are not the same object after negotiation, so it could not find the mic address and stopped before publishing. It now keeps the mic transceiver itself and reads its address directly, checks that the server answer is accepted, and records each publish step in the Voice join check line. Music into the room stays paused until two phones hear each other both ways.",
                "خرابی کی درستگی: Live Voice Room میں مائیک سیٹ نظر آ سکتی تھی مگر مائیک اصل میں شروع نہیں ہوتا تھا، اس لیے آواز دوسروں تک نہیں جاتی تھی۔ ایپ اپنے مائیک کو ایسی چیزوں کے موازنے سے ڈھونڈ رہی تھی جو بات چیت کے بعد ایک جیسی نہیں رہتیں، اس لیے مائیک کا پتہ نہ ملتا اور نشر ہونے سے پہلے رک جاتی تھی۔ اب ایپ مائیک کا اصل حصہ اپنے پاس رکھ کر اس کا پتہ براہِ راست پڑھتی ہے، سرور کا جواب قبول ہونے کی جانچ کرتی ہے، اور ہر مرحلہ Voice join check لائن میں لکھتی ہے۔ روم میں موسیقی دو فونوں کے درمیان دونوں طرف آواز ثابت ہونے تک بند رہے گی۔"));
            a.put(entry("2.5.8", "18 Dec 2026",
                "Bug fix: Live Voice Room joining could close the app. The real cause was found in the built app itself: while shrinking the app, one internal name that the voice engine needs exactly as written was changed, so the engine could not start and the app closed. That name is now protected, and every future build is checked automatically so this cannot return silently. Music into the room stays paused until joining is proven stable on a real phone.",
                "خرابی کی درستگی: Live Voice Room میں شامل ہونے پر ایپ بند ہو سکتی تھی۔ اصل وجہ بنی ہوئی ایپ کے اندر ملی: ایپ کو چھوٹا کرتے وقت آواز کے انجن کا ایک اندرونی نام، جو بالکل اسی طرح چاہیے تھا، بدل گیا تھا، اس لیے انجن شروع نہ ہو سکا اور ایپ بند ہو گئی۔ اب وہ نام محفوظ کر دیا گیا ہے، اور ہر آنے والی build خودکار طور پر جانچی جائے گی تاکہ یہ خرابی خاموشی سے واپس نہ آئے۔ روم میں موسیقی اصل فون پر شامل ہونا مستحکم ثابت ہونے تک بند رہے گی۔"));
            a.put(entry("2.5.7", "18 Dec 2026",
                "Bug fix: Live Voice Room joining made safer after a real phone test. The server had accepted joining, but the app could close while the voice engine was starting, and joining could also stop with a server error because the app waited only 10 seconds while the server sometimes needs longer. Now the voice engine starts quietly in the background with the plainest audio settings and without the phone hardware echo settings, Admin joining settles microphone permission before the engine starts, and joining waits up to 35 seconds and tries once more by itself if the network fails. If anything still goes wrong you stay in the app with a plain message, and the Voice join check line shows the last steps. Music into the room stays paused until joining is proven stable on a real phone.",
                "خرابی کی درستگی: اصل فون ٹیسٹ کے بعد Live Voice Room میں شامل ہونا محفوظ کیا گیا ہے۔ سرور شامل ہونا قبول کر لیتا تھا، مگر آواز کا انجن شروع ہوتے وقت ایپ بند ہو سکتی تھی، اور شامل ہونا سرور ایرر پر بھی رک سکتا تھا کیونکہ ایپ صرف 10 سیکنڈ انتظار کرتی تھی جبکہ سرور کو کبھی زیادہ وقت چاہیے ہوتا ہے۔ اب آواز کا انجن خاموشی سے پس منظر میں سب سے سادہ آڈیو ترتیبات کے ساتھ شروع ہوگا اور فون کی ہارڈویئر ایکو ترتیبات استعمال نہیں ہوں گی، ایڈمن کے شامل ہونے پر مائیک کی اجازت انجن شروع ہونے سے پہلے طے ہوگی، اور شامل ہونا 35 سیکنڈ تک انتظار کرے گا اور نیٹ ورک ناکام ہو تو خود ایک بار پھر کوشش کرے گا۔ پھر بھی کچھ خراب ہو تو آپ ایپ کے اندر رہیں گے، صاف پیغام آئے گا، اور Voice join check کی سطر آخری مراحل دکھائے گی۔ روم میں موسیقی اصل فون پر شامل ہونا مستحکم ثابت ہونے تک بند رہے گی۔"));
            a.put(entry("2.5.6", "18 Dec 2026",
                "Bug fix: the required update screen truly stays now. In the last versions it could be announced once and then replaced by Home, and Back then did nothing, so the app had to be closed from Recents. That fault is fixed: if an update is required, the update screen stays in front with its Update now button until you update. Without internet the app still opens and offline tools work, as before. If your app is stuck on the old version and the update screen disappears, install this version once from the download link given by the admin team; after that, updates inside the app will work normally again. Live Voice Room joining is safer again: the voice engine now starts away from the screen, without the phone hardware echo settings that could throw some phones out of the app, and joining waits longer and tries once more by itself if the server answer is slow.",
                "خرابی کی درستگی: لازمی اپڈیٹ کی اسکرین اب واقعی سامنے رہے گی۔ پچھلے ورژنوں میں وہ ایک بار سنائی دے کر Home سے بدل سکتی تھی، اور پھر Back بھی کام نہیں کرتا تھا، ایپ Recents سے بند کرنی پڑتی تھی۔ یہ خرابی درست ہو گئی ہے: اگر اپڈیٹ لازمی ہو تو اپڈیٹ کی اسکرین اپنے Update now بٹن کے ساتھ سامنے رہے گی جب تک آپ اپڈیٹ نہ کر لیں۔ انٹرنیٹ نہ ہو تو ایپ پہلے کی طرح کھلے گی اور آف لائن ٹولز چلیں گے۔ اگر آپ کی ایپ پرانے ورژن پر پھنسی ہے اور اپڈیٹ کی اسکرین غائب ہو جاتی ہے تو یہ ورژن ایک بار ایڈمن ٹیم کے دیے ہوئے ڈاؤن لوڈ لنک سے install کر لیں؛ اس کے بعد ایپ کے اندر اپڈیٹ معمول کے مطابق چلے گی۔ Live Voice Room میں شامل ہونا پھر محفوظ کیا گیا ہے: آواز کا انجن اب اسکرین سے الگ شروع ہوگا، فون کی وہ ہارڈویئر ایکو ترتیبات استعمال نہیں ہوں گی جو کچھ فونوں کو ایپ سے باہر پھینک سکتی تھیں، اور سرور کا جواب دیر سے آئے تو شامل ہونا زیادہ انتظار کرے گا اور خود ایک بار پھر کوشش کرے گا۔"));
            a.put(entry("2.5.5", "18 Dec 2026",
                "Live Voice Room joining rebuilt safer: joining the room or opening the mic could throw some phones out of the app, so the voice engine now starts in its plain, proven way instead of custom audio settings. If anything still goes wrong, the room screen now shows a Voice join check line with the last steps, so the exact fault can be found instead of guessed. Honest note: playing music into the room is paused in this version while voice joining is made stable; speaking, listening, seats and chat work as normal, and music will return in a later update.",
                "Live Voice Room میں شامل ہونا محفوظ طریقے سے دوبارہ بنایا گیا ہے: روم میں شامل ہوتے یا مائیک کھولتے وقت کچھ فون ایپ سے باہر پھینکے جا سکتے تھے، اس لیے آواز کا انجن اب خاص آڈیو ترتیبات کے بجائے اپنے سادہ، آزمودہ طریقے سے شروع ہوگا۔ اگر پھر بھی کچھ خراب ہو تو روم کی اسکرین پر اب Voice join check کی سطر آخری مراحل دکھائے گی، تاکہ اصل خرابی اندازے کے بجائے معلوم ہو سکے۔ سچی بات یہ ہے کہ روم میں موسیقی چلانا اس ورژن میں عارضی طور پر بند ہے جب تک آواز میں شامل ہونا مستحکم نہ ہو جائے؛ بولنا، سننا، سیٹیں اور چیٹ معمول کے مطابق چلیں گی، اور موسیقی بعد کی اپڈیٹ میں واپس آئے گی۔"));
            a.put(entry("2.5.4", "18 Dec 2026",
                "Bug fixes: the required update screen no longer disappears. If an update is required, it now stays until you update, instead of appearing for a moment and then being replaced by Home. Without internet the app still opens and offline tools work, as before. Live Voice Room joining is safer: a fault while joining or opening the mic no longer throws you out of the app; you stay in the app and get a plain message, and seats and chat keep working.",
                "خرابیوں کی درستگی: لازمی اپڈیٹ کی اسکرین اب غائب نہیں ہوگی۔ اگر اپڈیٹ لازمی ہو تو وہ اپڈیٹ کرنے تک رہے گی، ایک لمحے آ کر Home سے بدل نہیں جائے گی۔ انٹرنیٹ نہ ہو تو ایپ پہلے کی طرح کھلے گی اور آف لائن ٹولز چلیں گے۔ Live Voice Room میں شامل ہونا اب محفوظ ہے: شامل ہوتے یا مائیک کھولتے وقت خرابی آئے تو ایپ سے باہر نہیں پھینکے گی؛ آپ ایپ کے اندر رہیں گے، صاف پیغام آئے گا، اور سیٹیں اور چیٹ چلتی رہیں گی۔"));
            a.put(entry("2.5.3", "18 Dec 2026",
                "Opening speed fixed, especially BCW Admin: the dashboard now appears at once with all its sections, and fresh counts arrive quietly behind it, instead of a blank screen while the app waited for the server. The public app also opens straighter to Home. Adding a YouTube channel is now simple: only the channel link is needed, and the app reads the channel name and description from the link itself. Name and description fields are optional now, and there is no member count question for channels. WhatsApp group adding stays as before.",
                "کھلنے کی رفتار درست ہو گئی ہے، خاص طور پر BCW Admin: ڈیش بورڈ اب تمام سیکشنوں کے ساتھ فوراً آ جاتا ہے، اور تازہ گنتی خاموشی سے پیچھے آ جاتی ہے، خالی اسکرین پر انتظار نہیں ہوتا۔ پبلک ایپ بھی سیدھا Home پر کھلتی ہے۔ YouTube چینل شامل کرنا اب آسان ہے: صرف چینل کا لنک چاہیے، نام اور تفصیل ایپ خود لنک سے پڑھ لیتی ہے۔ نام اور تفصیل کے خانے اب اختیاری ہیں، اور چینلز کے لیے ممبر گنتی نہیں پوچھی جاتی۔ WhatsApp گروپ شامل کرنا پہلے جیسا ہے۔"));
            a.put(entry("2.5.2", "18 Dec 2026",
                "The app now opens and moves like an app, not a web page. Pages no longer say Loading, please wait on every screen: what you saw last time appears at once, and fresh information arrives quietly behind it without moving your place. The home screen appears immediately when the app opens, while the update check runs quietly behind it; a required update still appears as before. Only your own harmless information is kept on your phone for this speed, kept locked inside the app, and it is cleared when you log out. Home is in a clean order now, Language and Dark mode sit below the main items above Latest videos, and YouTube is one clear button: Open Blind Communication World on YouTube and subscribe. In Public WhatsApp Groups and YouTube Channels, the Add button is first at the top, the list below it is 20 per page with Previous page, Next page and jump to page, and the form opens only when you tap Add.",
                "ایپ اب ایپ کی طرح کھلتی اور چلتی ہے، ویب صفحے کی طرح نہیں۔ صفحے اب ہر اسکرین پر Loading, please wait نہیں کہتے: جو آپ نے پچھلی بار دیکھا تھا وہ فوراً آ جاتا ہے، اور تازہ معلومات خاموشی سے پیچھے آ جاتی ہیں، آپ کی جگہ نہیں ہلتی۔ ایپ کھلتے ہی ہوم اسکرین فوراً آ جاتی ہے، جبکہ اپڈیٹ کی جانچ خاموشی سے پیچھے چلتی ہے؛ لازمی اپڈیٹ پہلے کی طرح آئے گی۔ اس تیزی کے لیے فون پر صرف آپ کی اپنی بے ضرر معلومات رکھی جاتی ہیں، ایپ کے اندر مقفل، اور لاگ آؤٹ پر صاف ہو جاتی ہیں۔ ہوم اب صاف ترتیب میں ہے، Language اور Dark mode اہم چیزوں کے نیچے Latest videos سے اوپر ہیں، اور YouTube ایک ہی واضح بٹن ہے۔ Public WhatsApp Groups اور YouTube Channels میں Add بٹن سب سے اوپر ہے، اس کے نیچے فہرست ایک صفحے پر 20 ہے، Previous page، Next page اور صفحے پر جانے کا انتخاب بھی ہے، اور فارم صرف Add دبانے پر کھلتا ہے۔"));
            a.put(entry("2.5.1", "18 Dec 2026",
                "New: admin members can now be shown with an Admin tag. When an admin team member is also a member here, the owner can show Admin with their name in Public chat and on their profile, or show them as an ordinary member. In Message Admin team, a reply from the owner now shows Owner, and a reply from any other admin still shows only Admin team. Email and WhatsApp are still never shown publicly.",
                "نیا: ایڈمن ممبروں کو اب Admin ٹیگ کے ساتھ دکھایا جا سکتا ہے۔ جب ایڈمن ٹیم کا کوئی رکن یہاں ممبر بھی ہو تو مالک اس کے نام کے ساتھ Public chat اور اس کی پروفائل پر Admin دکھا سکتا ہے، یا اسے عام ممبر کے طور پر دکھا سکتا ہے۔ Message Admin team میں مالک کا جواب اب Owner دکھے گا، اور کسی دوسرے ایڈمن کا جواب اب بھی صرف Admin team دکھے گا۔ ای میل اور WhatsApp اب بھی کبھی عوامی طور پر نہیں دکھائے جاتے۔"));
            a.put(entry("2.5.0", "18 Dec 2026",
                "New: Live Voice Room. One public room for approved members, open any time: 10 people can hold a mic seat and talk, and everyone else can listen and use the text chat inside the room. For arranged programmes there is an event mode: only the event hosts can speak, and a host can play music or a file into the room with its own volume, lowered automatically under speech so voices stay clear. Live audio passes through BCW's own system to reach the room and is not stored; nobody can hear past audio. The only recording possible is when an admin starts one, the room is always told first, and that recording saves on the admin's phone. The app is bigger now because the live voice engine is inside it. The room may show Coming soon until it is opened for everyone. Bug fix: the Gender choice in registration is now always reachable by swiping, in the right order, and if you tap Register without choosing, focus lands on Gender so you can choose Male, Female or Other.",
                "نیا: Live Voice Room۔ منظور شدہ ممبروں کے لیے ایک پبلک روم، کسی بھی وقت کھلا: 10 لوگ مائیک سیٹ لے کر بات کر سکتے ہیں، اور باقی سب سن سکتے ہیں اور روم کے اندر ٹیکسٹ چیٹ استعمال کر سکتے ہیں۔ طے شدہ پروگراموں کے لیے ایونٹ موڈ ہے: صرف ایونٹ کے میزبان بول سکیں گے، اور میزبان روم میں موسیقی یا فائل چلا سکے گا، اس کی اپنی آواز کے ساتھ، جو بولنے کے دوران خود کم ہو جائے گی تاکہ آوازیں صاف رہیں۔ لائیو آواز BCW کے اپنے نظام سے گزر کر روم تک پہنچتی ہے اور محفوظ نہیں ہوتی؛ گزری ہوئی آواز کوئی نہیں سن سکتا۔ ریکارڈنگ صرف تب ممکن ہے جب ایڈمن شروع کرے، روم کو ہمیشہ پہلے بتایا جائے گا، اور وہ ریکارڈنگ ایڈمن کے فون پر محفوظ ہوگی۔ ایپ اب بڑی ہو گئی ہے کیونکہ لائیو آواز کا انجن اس کے اندر ہے۔ جب تک روم سب کے لیے کھولا نہیں جاتا، یہ Coming soon دکھا سکتا ہے۔ خرابی کی درستگی: رجسٹریشن میں Gender کا انتخاب اب swipe سے ہمیشہ پہنچ میں ہوگا، درست ترتیب میں، اور اگر آپ انتخاب کیے بغیر Register دبائیں تو فوکس Gender پر آ جائے گا تاکہ آپ Male، Female یا Other چن سکیں۔"));
            a.put(entry("2.4.1", "18 Dec 2026",
                "Bug fixes in Document Reader: if a scanned Urdu page is read while the better reading model is still downloading, that first reading is now clearly marked as temporary, and the page is read again automatically with the better model as soon as the download finishes, instead of keeping the first weaker reading. Broken lines are now truly joined into complete sentences in every language, including PDFs with built-in text and scanned pages, so one swipe does not stop in the middle of a sentence. Honest note: small Nastaliq print in scanned books will still have mistakes; clear print and English read best. Your documents are never sent to any outside service; reading stays on your phone.",
                "Document Reader میں خرابیوں کی درستگی: اگر اسکین شدہ اردو صفحہ اس وقت پڑھا جائے جب بہتر پڑھائی والا ماڈل ابھی ڈاؤن لوڈ ہو رہا ہو، تو پہلی پڑھائی اب واضح طور پر عارضی بتائی جائے گی، اور ڈاؤن لوڈ مکمل ہوتے ہی صفحہ بہتر ماڈل سے خود دوبارہ پڑھا جائے گا، پہلی کمزور پڑھائی باقی نہیں رہے گی۔ ٹوٹی ہوئی سطریں اب ہر زبان میں واقعی مکمل جملوں میں جوڑ دی جائیں گی، ان PDF سمیت جن کا متن اندر موجود ہوتا ہے اور اسکین شدہ صفحات سمیت، تاکہ ایک swipe جملے کے درمیان نہ رکے۔ سچی بات یہ ہے کہ اسکین شدہ کتابوں کی چھوٹی نستعلیق طباعت میں غلطیاں پھر بھی ہوں گی؛ صاف طباعت اور انگریزی سب سے بہتر پڑھے جائیں گے۔ آپ کی دستاویزات کسی بیرونی سروس کو کبھی نہیں بھیجی جاتیں؛ پڑھائی آپ کے فون پر ہی ہوتی ہے۔"));
            a.put(entry("2.4.0", "18 Dec 2026",
                "Better Urdu reading in Document Reader: for Urdu and Arabic-script scanned pages, a better reading model now downloads once, about 13 MB, into the app and then works offline on your phone. Your documents are never sent to any outside service. Honest note: small Nastaliq print in scanned books will still have mistakes, but meaning comes through better than before; clear print and English read best. In every language, broken lines are now joined so one swipe reads a complete sentence or paragraph instead of stopping in the middle. Tasbih Counter fixed: counting stops exactly at the count you set and never goes past it. You can set the count in one tasbih and how many tasbih to complete; when one tasbih completes it is announced, and you can start the next tasbih or stop there.",
                "Document Reader میں اردو کی بہتر پڑھائی: اردو اور عربی رسم الخط کے اسکین شدہ صفحات کے لیے اب ایک بہتر پڑھائی والا ماڈل ایک بار، تقریباً 13 MB، ایپ میں ڈاؤن لوڈ ہوگا اور پھر آپ کے فون پر انٹرنیٹ کے بغیر چلے گا۔ آپ کی دستاویزات کسی بیرونی سروس کو کبھی نہیں بھیجی جاتیں۔ سچی بات یہ ہے کہ اسکین شدہ کتابوں کی چھوٹی نستعلیق طباعت میں غلطیاں پھر بھی ہوں گی، مگر مفہوم پہلے سے بہتر سمجھ آئے گا؛ صاف طباعت اور انگریزی سب سے بہتر پڑھے جائیں گے۔ ہر زبان میں ٹوٹی ہوئی سطریں اب جوڑ دی جائیں گی تاکہ ایک swipe میں آدھا جملہ نہیں، مکمل جملہ یا پیراگراف پڑھا جائے۔ تسبیح کاؤنٹر درست ہو گیا ہے: شمار بالکل مقررہ تعداد پر رکے گا، اس سے آگے نہیں بڑھے گا۔ آپ ایک تسبیح کی تعداد اور یہ بھی مقرر کر سکتے ہیں کہ کتنی تسبیحیں مکمل کرنی ہیں؛ ایک تسبیح مکمل ہونے پر اعلان ہوگا، پھر آپ اگلی تسبیح شروع کر سکتے ہیں یا وہیں رک سکتے ہیں۔"));
            a.put(entry("2.3.2", "18 Dec 2026",
                "Document Reader OCR small improvement: dense scanned pages with columns now read somewhat better, because each column is sharpened lightly before reading and Urdu word spacing is kept better. Honest note: small Nastaliq print in scanned books can still have many mistakes; clear large print and English read best. Reading stays on your phone; your documents are not sent to any outside service.",
                "Document Reader کے OCR میں چھوٹی بہتری: کالموں والے گھنے اسکین شدہ صفحات اب کچھ بہتر پڑھے جائیں گے، کیونکہ ہر کالم پڑھنے سے پہلے ہلکا سا صاف کیا جائے گا اور اردو لفظوں کے درمیان فاصلہ بہتر رہے گا۔ سچی بات یہ ہے کہ اسکین شدہ کتابوں کی چھوٹی نستعلیق طباعت میں اب بھی بہت سی غلطیاں ہو سکتی ہیں؛ صاف بڑی طباعت اور انگریزی سب سے بہتر پڑھے جائیں گے۔ پڑھائی آپ کے فون پر ہی ہوتی ہے؛ آپ کی دستاویزات کسی بیرونی سروس کو نہیں بھیجی جاتیں۔"));
            a.put(entry("2.3.1", "18 Dec 2026",
                "Document Reader OCR improvement: scanned book pages with columns, and two-page spread scans, are now read column by column in the correct order, so lines from different columns no longer mix together. Urdu letters are written in their proper Urdu forms, so the screen reader pronounces them better. Inside tools, messages are now in English only; Urdu explanation stays on the important screens like registration, login and updates. Honest note: very small Nastaliq print in scanned books can still have mistakes; clear large print and English read best. The app is smaller now: Urdu and English OCR are inside the app, and other language models download once into the app when first needed, then work offline.",
                "Document Reader کے OCR میں بہتری: کالموں والے اسکین شدہ کتابی صفحات اور دو صفحات کے پھیلاؤ والے اسکین اب کالم بہ کالم درست ترتیب میں پڑھے جائیں گے، تاکہ مختلف کالموں کی سطریں آپس میں گڈمڈ نہ ہوں۔ اردو حروف اب اپنی درست اردو شکل میں لکھے جائیں گے، تاکہ اسکرین ریڈر انہیں بہتر بولے۔ ٹولز کے اندر پیغامات اب صرف انگریزی میں ہوں گے؛ اردو وضاحت اہم جگہوں پر رہے گی، جیسے رجسٹریشن، لاگ اِن اور اپڈیٹ۔ سچی بات یہ ہے کہ اسکین شدہ کتابوں کی بہت چھوٹی نستعلیق طباعت میں غلطیاں پھر بھی ہو سکتی ہیں؛ صاف بڑی طباعت اور انگریزی سب سے بہتر پڑھے جائیں گے۔ ایپ اب چھوٹی ہو گئی ہے: اردو اور انگریزی کا OCR ایپ کے اندر ہے، اور دوسری زبانوں کے ماڈل پہلی ضرورت پر ایک بار ایپ میں ڈاؤن لوڈ ہو جائیں گے، پھر انٹرنیٹ کے بغیر چلیں گے۔"));
            a.put(entry("2.3.0", "17 Dec 2026",
                "Dark mode is here: tap Dark mode next to the Language button for a beautiful black background with light text, in the whole app including tools and chat. Tap Light mode to go back. Your choice is remembered. Document Reader OCR is better and now reads more languages: Urdu, English, Arabic, Persian, Hindi, Bengali and Punjabi are inside the app, and Pashto, Sindhi and Turkish download once in the background on first OCR use, then work offline. The language of a document is detected automatically. Pages are read more clearly, columns come in the right order, and meaningless stray letters are removed. A cover or picture-only page now says so plainly. Very small print can still have some mistakes.",
                "ڈارک موڈ آ گیا ہے: Language بٹن کے ساتھ Dark mode دبائیں، پوری ایپ میں خوبصورت کالا پس منظر اور ہلکی لکھائی ہو جائے گی، ٹولز اور چیٹ سمیت۔ واپس آنے کے لیے Light mode دبائیں۔ آپ کی پسند یاد رہے گی۔ Document Reader کا OCR بہتر ہو گیا ہے اور اب زیادہ زبانیں پڑھتا ہے: اردو، انگریزی، عربی، فارسی، ہندی، بنگالی اور پنجابی ایپ کے اندر ہیں، اور پشتو، سندھی اور ترکی پہلی بار OCR استعمال کرنے پر پس منظر میں ایک بار ڈاؤن لوڈ ہوں گی، پھر انٹرنیٹ کے بغیر چلیں گی۔ دستاویز کی زبان خود پہچانی جائے گی۔ صفحات زیادہ صفائی سے پڑھے جائیں گے، کالم درست ترتیب میں آئیں گے، اور بے معنی اضافی حروف ہٹا دیے جائیں گے۔ سرورق یا صرف تصویر والا صفحہ اب صاف بتا دے گا۔ بہت چھوٹی طباعت میں کچھ غلطیاں پھر بھی ہو سکتی ہیں۔"));
            a.put(entry("2.2.7", "17 Dec 2026",
                "Bug fix: OCR in Document Reader now truly works. Before, scanned pages could say the page could not be read, because the phone blocked the downloaded OCR engine from starting. The OCR engine and Urdu and English language models are now inside the app itself, so scanned and picture pages read on your phone with no download and no internet needed. The app is a little bigger because of this.",
                "خرابی کی درستگی: Document Reader میں OCR اب واقعی کام کرے گا۔ پہلے اسکین شدہ صفحات پر یہ آ سکتا تھا کہ صفحہ نہیں پڑھا جا سکا، کیونکہ فون ڈاؤن لوڈ شدہ OCR انجن کو چلنے سے روک دیتا تھا۔ اب OCR انجن اور اردو و انگریزی کے ماڈل ایپ کے اندر ہی ہیں، اس لیے اسکین شدہ اور تصویری صفحات آپ کے فون پر بغیر ڈاؤن لوڈ اور بغیر انٹرنیٹ کے پڑھے جائیں گے۔ اسی وجہ سے ایپ تھوڑی بڑی ہو گئی ہے۔"));
            a.put(entry("2.2.6", "17 Dec 2026",
                "Bug fix: Document Reader no longer closes the app on large scanned books. A big scanned PDF now opens quickly and the whole document loads in the background, one page at a time, showing pages ready, and the page you jump to is read first. You can read ready pages while the rest load, and stop background loading any time. If a page cannot be read, the app stays open and tells you plainly instead of closing.",
                "خرابی کی درستگی: Document Reader اب بڑی اسکین شدہ کتابوں پر ایپ بند نہیں کرے گا۔ بڑی اسکین شدہ PDF اب جلدی کھلے گی اور پوری دستاویز پس منظر میں لوڈ ہوگی، ایک وقت میں ایک صفحہ، تیار صفحات کی تعداد نظر آئے گی، اور جس صفحے پر آپ جائیں گے وہ پہلے پڑھا جائے گا۔ باقی لوڈ ہوتے ہوئے آپ تیار صفحات پڑھ سکتے ہیں، اور پس منظر لوڈنگ کسی وقت روک بھی سکتے ہیں۔ اگر کوئی صفحہ نہ پڑھا جا سکے تو ایپ بند ہونے کے بجائے کھلی رہے گی اور صاف بتا دے گی۔"));
            a.put(entry("2.2.5", "17 Dec 2026",
                "Small improvement: the app now checks in the background for a new update only every 12 hours, instead of every 15 minutes. This saves battery and keeps BCW running smoothly as more friends join. Opening the app still checks for an update immediately, so you will not miss an update. Document Reader now reads scanned and picture PDF pages with OCR in Urdu and English, keeping the document's own paragraphs and order. If a PDF's built-in text is broken and shows symbols instead of words, the app now reads those pages with OCR instead of showing gibberish. You can now copy this page, copy your selected pages, or copy the complete file text. The first time you use OCR, it downloads free once (internet needed, about 13 MB); after that OCR works without internet.",
                "چھوٹی بہتری: ایپ اب پس منظر میں نئی اپڈیٹ صرف ہر 12 گھنٹے بعد دیکھے گی، پہلے ہر 15 منٹ بعد دیکھتی تھی۔ اس سے بیٹری بچے گی اور دوست بڑھنے پر بھی BCW آسانی سے چلتا رہے گا۔ ایپ کھولنے پر اپڈیٹ پھر بھی فوراً نظر آئے گی، اس لیے کوئی اپڈیٹ آپ سے نہیں چھوٹے گی۔ Document Reader اب اسکین شدہ اور تصویری PDF صفحات کو OCR سے اردو اور انگریزی میں پڑھتا ہے، آپ کے فون پر اور انٹرنیٹ کے بغیر، دستاویز کے اپنے پیراگراف اور ترتیب کے ساتھ۔ اگر کسی PDF کا اندرونی متن خراب ہو اور لفظوں کی جگہ علامتیں آئیں تو ایپ اب وہ صفحات OCR سے پڑھے گی، بے معنی متن نہیں دکھائے گی۔ اب آپ یہ صفحہ، اپنے منتخب صفحات، یا پوری فائل کا متن کاپی بھی کر سکتے ہیں۔ پہلی بار OCR استعمال کرنے پر یہ ایک بار مفت ڈاؤن لوڈ ہوگا (انٹرنیٹ چاہیے، تقریباً 13 MB)، اس کے بعد OCR انٹرنیٹ کے بغیر چلے گا۔"));
            a.put(entry("2.2.4", "17 Dec 2026",
                "Notepad is now bigger: write assignments and large "
                + "notes, with text tools inside Notepad and export "
                + "as TXT, PDF, Word, Excel, PowerPoint, RTF, HTML, "
                + "Markdown or CSV. There is no separate Text Tools "
                + "tool now. Latest videos now shows real videos from "
                + "Blind Communication World. Gender is asked only "
                + "once, at registration or one time for existing "
                + "users, and no longer shows on Home."
                + " New My profile on Home: add your qualification, about me, "
                + "city, date of birth and gender, and choose public or "
                + "private for each one. Name change is now inside My "
                + "profile. In Public chat you can now reply to a message "
                + "and view a member profile. Your email and WhatsApp are "
                + "never shown to other members."
                + " Profile changes now wait for admin approval: name, gender, " +
                "qualification, about me, hobbies and your other profile " +
                "details show only after the admin approves them, while " +
                "public/private choices apply immediately. My profile has " +
                "more optional categories: occupation, country, languages, " +
                "favourite book, music, food and sport, interests, skills, " +
                "and yes or no questions, each with its own public or " +
                "private choice. In Message Admin team you can now send " +
                "voice notes up to 2 minutes, and the admin team can reply " +
                "with voice notes too. Voice notes are never in public chat. "
                + "Recording a voice note puts you straight on Send voice "
                + "note, with Cancel recording next to it. Long press any "
                + "chat message for options: reply, view profile, copy, "
                + "delete for me or clear chat for me. Delete for me hides "
                + "messages only on your phone; other members still see them."
                + " In Public chat, long press another member's message and "
                + "choose Report message to send a private report to the admin "
                + "team, with a written reason, a voice note, or both. The "
                + "report appears in your Message Admin team thread, not in "
                + "public chat. Choose your language from the Language button with search: English, Urdu, Arabic, Hindi, Pashto, Sindhi, Punjabi, Gujarati, Marathi, Bengali, Tamil, Telugu, Malayalam, Kannada, Persian and Turkish. Main screens change language; inside tools stays English for now. Important screens now also explain things in "
                + "Urdu: registration, login, verification code, waiting for "
                + "approval, profile, permissions, update and voice notes.",
                "Notepad اب بڑا ہے: اسائنمنٹ اور بڑے نوٹس لکھیں، متن کے "
                + "ٹولز اب Notepad کے اندر ہیں، اور TXT، PDF، Word، "
                + "Excel، PowerPoint، RTF، HTML، Markdown یا CSV میں "
                + "export کریں۔ اب الگ Text Tools ٹول نہیں ہے۔ Latest "
                + "videos میں اب Blind Communication World کی اصل "
                + "ویڈیوز آتی ہیں۔ جنس صرف ایک بار پوچھی جاتی ہے اور "
                + "Home پر اب نظر نہیں آتی۔"
                + " Home پر نیا My profile: اپنی تعلیم، اپنے بارے میں، شہر، "
                + "تاریخ پیدائش اور جنس شامل کریں، اور ہر ایک کے لیے public "
                + "یا private منتخب کریں۔ نام کی تبدیلی اب My profile کے "
                + "اندر ہے۔ Public chat میں اب آپ کسی پیغام کا جواب دے "
                + "سکتے ہیں اور ممبر کی پروفائل دیکھ سکتے ہیں۔ آپ کا ای میل "
                + "اور WhatsApp دوسرے ممبرز کو کبھی نہیں دکھایا جاتا۔"
                + " پروفائل کی تبدیلیاں اب ایڈمن کی منظوری کے بعد نظر آئیں گی، " +
                "جبکہ public یا private کا انتخاب فوراً لاگو ہوگا۔ My profile " +
                "میں مزید اختیاری تفصیلات شامل ہیں: پیشہ، ملک، زبانیں، پسندیدہ " +
                "کتاب، موسیقی، کھانا اور کھیل، دلچسپیاں، مہارتیں اور ہاں یا نہ " +
                "کے سوالات، ہر ایک کے لیے الگ public یا private انتخاب۔ " +
                "Message Admin team میں اب 2 منٹ تک کے وائس نوٹس بھیج سکتے " +
                "ہیں اور ایڈمن ٹیم بھی وائس نوٹ میں جواب دے سکتی ہے۔ وائس " +
                "نوٹس Public chat میں کبھی نہیں ہوتے۔ وائس نوٹ ریکارڈ کرتے "
                + "ہی آپ سیدھا Send voice note پر آ جاتے ہیں اور Cancel "
                + "recording اس کے ساتھ ہوتا ہے۔ کسی بھی چیٹ پیغام پر long "
                + "press کریں: reply، profile، copy، delete for me یا clear "
                + "chat for me۔ Delete for me پیغام صرف آپ کے فون پر چھپاتا "
                + "ہے؛ دوسرے ممبرز اسے دیکھ سکتے ہیں۔"
                + " Public chat میں کسی دوسرے ممبر کے پیغام پر long press کر "
                + "کے Report message منتخب کریں اور ایڈمن ٹیم کو نجی رپورٹ "
                + "بھیجیں؛ وجہ لکھ سکتے ہیں، وائس نوٹ بھیج سکتے ہیں یا دونوں۔ "
                + "رپورٹ آپ کے Message Admin team میں نظر آئے گی، Public "
                + "chat میں نہیں۔ اہم اسکرینز پر اب اردو میں بھی وضاحت ہے: "
                + "رجسٹریشن، لاگ ان، تصدیقی کوڈ، منظوری کا انتظار، پروفائل، "
                + "اجازتیں، اپڈیٹ اور وائس نوٹس۔"));
            a.put(entry("2.2.3", "17 Dec 2026",
                "Some tools or sections may show Coming soon while "
                + "they are being prepared. Labels and messages were "
                + "cleaned up for the screen reader, and repeated "
                + "headings were removed.",
                "کچھ ٹولز یا حصے Coming soon لکھ کر نظر آ سکتے ہیں۔ "
                + "نام اور پیغامات اسکرین ریڈر کے لیے صاف کیے گئے۔"));
            a.put(entry("2.2.2", "17 Dec 2026",
                "Update is now required when you are online: "
                + "please update now to keep using the app, there "
                + "is no Later option. Without internet the app "
                + "still opens and offline tools work. Bug fixes "
                + "and small improvements.",
                "اب اپڈیٹ لازمی ہے: انٹرنیٹ ہو تو ابھی اپڈیٹ کریں، "
                + "Later کا اختیار نہیں ہے۔ انٹرنیٹ نہ ہو تو ایپ "
                + "کھلے گی اور آف لائن ٹولز چلیں گے۔"));
            a.put(entry("2.2.1", "17 Dec 2026",
                "New Home sections: Public WhatsApp Groups and "
                + "YouTube Channels. Coming soon: very soon these "
                + "will open for you to add your own group or channel "
                + "after admin approval. Submissions are not open yet.",
                "Home پر نئے حصے: Public WhatsApp Groups اور YouTube "
                + "Channels۔ جلد آ رہا ہے، ابھی درخواستیں کھلی نہیں۔"));
            a.put(entry("2.2.0", "17 Dec 2026",
                "All 15 tools are now proper Android tools in "
                + "categories with icons and search, and work offline "
                + "after login. Registration needs a Gmail address "
                + "and gender; existing users are asked once. Storage "
                + "permission is required for File Manager and the "
                + "editors. The app does not run while a VPN is on. "
                + "Home has Join Blind Communication World: YouTube, "
                + "WhatsApp Channel and WhatsApp Community. "
                + "Update notifications added. Bug fixes and app "
                + "protection improved.",
                "اب تمام 15 ٹولز باقاعدہ Android ٹولز ہیں، زمروں اور "
                + "تلاش کے ساتھ، اور لاگ اِن کے بعد انٹرنیٹ کے بغیر "
                + "چلتے ہیں۔ رجسٹریشن کے لیے Gmail اور جنس لازم ہے۔ "
                + "اسٹوریج اجازت لازم ہے۔ VPN آن ہو تو ایپ نہیں چلے گی۔ "
                + "اپڈیٹ کی اطلاع شامل کی گئی۔"));
            a.put(entry("2.1.4", "17 Dec 2026",
                "Click sound fixed: every button and clickable thing "
                + "in both apps now gives the standard Android click "
                + "sound when you activate it.",
                "کلک کی آواز ٹھیک کی گئی: ہر بٹن دبانے پر اب کلک آواز آئے گی۔"));
            a.put(entry("2.1.3", "17 Dec 2026",
                "Document Reader wording made clear with a book example: "
                + "type one or more page numbers from anywhere in the "
                + "book or document. Numbers shown are only an example. "
                + "Chosen pages open together, like a small book of chosen pages.",
                "Document Reader کے الفاظ صاف کیے گئے: کوئی بھی صفحے "
                + "لکھ سکتے ہیں، نمبر صرف مثال ہیں۔"));
            a.put(entry("2.1.2", "17 Dec 2026",
                "What's new: you can now read what changed in this update "
                + "and in every previous update. If you skipped some "
                + "updates, the update screen shows all the changes "
                + "since your version together.",
                "نیا کیا ہے: اب آپ اس اپڈیٹ اور پچھلی تمام اپڈیٹس کی "
                + "تبدیلیاں پڑھ سکتے ہیں۔"));
            a.put(entry("2.1.1", "17 Dec 2026",
                "Full name change: you can request a new full name from "
                + "Account. Your name changes only after the admin "
                + "approves the request.",
                "پورا نام بدلنا: Account سے نئے نام کی درخواست بھیج سکتے "
                + "ہیں۔ نام تبھی بدلے گا جب ایڈمن منظور کرے گا۔"));
            a.put(entry("2.1.0", "17 Dec 2026",
                "New Document Reader tool: read PDF, Word, Excel, "
                + "PowerPoint, EPUB and every kind of text file page by "
                + "page, with next page, previous page, jump to page, "
                + "and choose any pages: type one or more page numbers from "
                + "anywhere in the book or document (numbers shown are only an example). Chosen pages open together, like a small book of chosen pages.",
                "نیا Document Reader ٹول: PDF، Word، Excel اور ہر طرح کی "
                + "ٹیکسٹ فائل صفحہ بہ صفحہ پڑھیں۔"));
            a.put(entry("2.0.2", "17 Dec 2026",
                "Update fix: after installing an update, the update "
                + "message does not come again. Your app version is "
                + "now shown in Account.",
                "اپڈیٹ کی اصلاح: اپڈیٹ install ہونے کے بعد پیغام دوبارہ "
                + "نہیں آئے گا۔ ورژن اب Account میں بھی دکھتا ہے۔"));
            a.put(entry("2.0.1", "17 Dec 2026",
                "Our thinking, your future. The Blind Communication "
                + "World tagline is now on every screen of both apps.",
                "ہماری سوچ، آپ کا مستقبل۔ ٹیگ لائن اب دونوں ایپس کی ہر "
                + "اسکرین پر ہے۔"));
            a.put(entry("2.0", "17 Dec 2026",
                "The app is now a real Android app with native screens. "
                + "Updates now come inside the app with an Update now "
                + "button. Location permission is asked once at the "
                + "start, and it is optional.",
                "ایپ اب اصل Android ایپ ہے۔ اپڈیٹ اب ایپ کے اندر سے "
                + "آئے گی۔ لوکیشن کی اجازت شروع میں ایک بار، اختیاری۔"));
            a.put(entry("1.4.1", "17 Dec 2026",
                "Admin visitors section made clear: every number now "
                + "has a word before it, times show am and pm, and "
                + "visitors can be searched like users.",
                "ایڈمن کا وزٹر سیکشن صاف کیا گیا: ہر عدد سے پہلے لفظ، "
                + "وقت am اور pm کے ساتھ۔"));
            a.put(entry("1.4.0", "17 Dec 2026",
                "Text chat added: public chat for approved users under "
                + "their registered name, and Message Admin team for a "
                + "private message to the admin team.",
                "ٹیکسٹ چیٹ شامل: پبلک چیٹ اور Message Admin team۔"));
            a.put(entry("1.3", "16 Dec 2026",
                "Registration with email code, waiting for admin "
                + "approval, separate BCW Admin app, user categories "
                + "with search and copy, visitor details, device and "
                + "city details, per-admin rights, and updates that "
                + "arrive on a single open.",
                "ای میل کوڈ سے رجسٹریشن، ایڈمن کی منظوری، الگ BCW "
                + "Admin ایپ، اور ایک بار کھولنے پر آنے والی اپڈیٹ۔"));
        } catch (Exception ignored) {}
        return a;
    }

    private static JSONObject entry(String version, String date,
                                    String changes, String changesUr)
            throws Exception {
        JSONObject e = new JSONObject();
        e.put("version", version);
        e.put("date", date);
        e.put("changes", changes);
        e.put("changesUr", changesUr);
        return e;
    }
}
