# BCW Live Studio — مکمل اردو گائیڈ

**ہماری سوچ آپ کا مستقبل / Our thinking, your future**

یہ گائیڈ BCW Live Studio کے ہر کنٹرول کی مکمل رہنمائی ہے۔ اس میں کوئی پاس ورڈ، اسٹریم کی (stream key)، خفیہ پتہ یا اندرونی راز نہیں لکھا گیا۔ جو لیبل بیک ٹِک (backtick) میں انگریزی میں لکھا ہے، اسکرین ریڈر بالکل وہی بولتا ہے؛ اسے بدلا یا ترجمہ نہ سمجھیں۔ جہاں نام، تعداد یا قدر بدلتی ہے وہاں `<نام>` یا `<عدد>` لکھا ہے، مثلاً `Admit <نام>` کا مطلب ہے کہ اصل اسکرین پر مہمان کا اصل نام بولا جائے گا۔ Connect YouTube channel کا مکمل Owner سیٹ اپ بھی اسی گائیڈ کے باب 8 میں ہے، الگ گائیڈ بک نہیں۔ BCW کی گائیڈ بکس کل تین ہیں: مرکزی گائیڈ بک (`GUIDEBOOK-UR.md`)، یہ Live Studio گائیڈ، اور BCW Jumbo Media Editor گائیڈ (`MEDIA-EDITOR-GUIDE-UR.md`)۔

> **حالت کی صاف بات:** Live Studio پہلے Owner اور Admin ٹیم کی جانچ کے لیے ہے۔ عام ممبروں کے لیے یہ شروع میں Hidden ہے اور Testers کے لیے بھی شروع میں Off ہے، جب تک مالک خود اسے نہ کھولے۔ یہ گائیڈ کوڈ میں موجود کنٹرولز کے مطابق ہے، مگر اصل فون پر مکمل جانچ (phone test) ابھی باقی ہے؛ اس لیے کسی چیز کو فون پر ثابت شدہ نہ سمجھیں۔ آخری باب میں حدیں اور غیر آزمودہ باتیں صاف لکھی ہیں۔

---

## باب 1: Live Studio کیا ہے اور ناظر کیا دیکھتا ہے

Live Studio فون کے اندر کا ایک مکمل لائیو اسٹوڈیو ہے۔ آپ منظر (scene) بناتے ہیں، ہر منظر میں کیمرا، تصویر، ویڈیو، متن، گھڑی، ٹکر، فون اسکرین وغیرہ رکھتے ہیں، آواز ملاتے ہیں، پھر ایک ہی پروگرام ایک یا کئی جگہوں (destinations) پر بھیجتے ہیں، یا صرف فون میں ریکارڈ کرتے ہیں۔

### ناظر کیا دیکھتا اور سنتا ہے، اور کہاں

- ناظر صرف تیار شدہ مشترکہ تصویر (composed canvas) اور ملی ہوئی آواز دیکھتا/سنتا ہے: وہی منظر جو اس وقت on air ہے، اس کے دکھائے گئے ذرائع، آپ کا مائیک، چلتی ویڈیو/آڈیو فائل کی آواز، اور داخل کیے گئے مہمانوں کی آواز۔
- ناظر آپ کے کنٹرول، بٹن، اسکرین ریڈر کے لیبل، ترتیبات، اسٹریم کی، یا اسٹوڈیو کی اسکرین **نہیں** دیکھتا۔ اس کی تصدیق خود پیش منظر کے لیبل میں ہے: `Live preview picture. Viewers see exactly this picture, never these controls.`
- **ایک استثنا:** اگر منظر میں `Phone screen` ذریعہ دکھایا جا رہا ہو تو ناظر آپ کے فون کی اصل اسکرین دیکھتا ہے، بشمول نوٹیفکیشن اور جو کچھ آپ کھولیں۔ یہ سب سے بڑا خطرہ ہے؛ باب 7 اور باب 15 ضرور پڑھیں۔
- پروگرام وہاں جاتا ہے جہاں آپ نے destination آن کی ہو: YouTube، Facebook، Twitch، Kick، TikTok، X (Twitter)، یا اپنی مرضی کا RTMP/RTMPS سرور۔ ریکارڈنگ فون کی Movies میں اور snapshot تصویر Pictures میں محفوظ ہوتی ہے (باب 12)۔
- انتظار میں کھڑے مہمان کی کوئی چیز پروگرام میں نہیں جاتی۔ داخل (admit) کیے گئے مہمان کی آواز جاتی ہے؛ اس کا کیمرا تبھی جاتا ہے جب آپ خود اسے منظر میں شامل کریں (باب 11)۔
- جب اسٹوڈیو بند ہو تو کچھ نہیں چلتا۔ اسکرین پر یہ اشارہ بھی آتا ہے: `Nothing runs when this studio is closed. Camera, microphone and encoding start only for preview, live or recording, and stop with them.` یعنی کیمرا، مائیک اور انکوڈنگ صرف پیش منظر، لائیو یا ریکارڈنگ کے لیے شروع ہوتے ہیں اور انہی کے ساتھ رک جاتے ہیں۔ پس منظر میں کوئی پولنگ نہیں ہوتی۔

### اسکرین ریڈر سے چلانے کا بنیادی طریقہ

ہر اسکرین پر ایک سوائپ سے اگلی چیز پر جائیں، پچھلی چیز کے لیے الٹی سوائپ کریں، اور منتخب بٹن چلانے کے لیے ڈبل ٹیپ کریں۔ تین قسم کے کنٹرول بار بار آتے ہیں:

1. **عددی کنٹرول (stepper):** پہلے ایک سطر قدر بولتی ہے، مثلاً `Width: 100 percent`۔ اس کے بعد دو بٹن آتے ہیں: `Decrease Width, now 100 percent` اور `Increase Width, now 100 percent`۔ ڈبل ٹیپ پر قدر مقررہ قدم سے گھٹتی/بڑھتی ہے، نئی قدر فوراً بولی جاتی ہے، اور فوکس وہیں رہتا ہے تاکہ آپ بار بار ڈبل ٹیپ کر کے مطلوبہ عدد تک پہنچ سکیں۔ حد سے آگے قدر نہیں جاتی۔
2. **آن/آف کنٹرول (toggle):** لیبل اس طرح بولا جاتا ہے: `<نام>: on. Tap to change` یا `<نام>: off. Tap to change`۔ ڈبل ٹیپ سے حالت بدلتی ہے اور نتیجہ بول کر بتایا جاتا ہے۔
3. **انتخابی کنٹرول (choice):** لیبل اس طرح بولا جاتا ہے: `<نام>: <موجودہ انتخاب>. Tap to change`۔ ہر ڈبل ٹیپ پر اگلا انتخاب آتا ہے اور بولا جاتا ہے؛ آخری انتخاب کے بعد دوبارہ پہلا آ جاتا ہے۔ مطلوبہ انتخاب سن کر رک جائیں۔
4. **لکھنے کا خانہ (field):** خانے پر ڈبل ٹیپ کر کے لکھیں، پھر اس کے ساتھ والے Save بٹن پر ڈبل ٹیپ کریں۔ صرف لکھ دینے سے محفوظ نہیں ہوتا، جہاں Save بٹن موجود ہو وہاں اسے دبانا ضروری ہے۔
5. **تصدیق (confirm):** خطرناک کاموں (لائیو روکنا، حذف کرنا، reset وغیرہ) پر پہلے سوال بولا جاتا ہے؛ تصدیق کریں تو کام ہوتا ہے، ورنہ کچھ نہیں بدلتا۔

### پہلی بار کھلنے پر سادہ منظر (29 دسمبر 2026 شام)

اب پہلی بار صرف ایک سادہ منظر `My scene` ملتا ہے: پس منظر رنگ اور چھپا ہوا `Logo picture`۔ کیمرا مجبوری نہیں ہے۔ ہر شخص اپنا منظر خود بناتا ہے: `Sources` میں اپنی لوگو تصویر اور موسیقی شامل کریں، نام اپنی پسند کا رکھیں۔ تیار منظر (`Camera talk`، `Starting soon`، `Be right back` وغیرہ) صرف `Templates` میں ہیں؛ چاہیں تو وہاں سے شامل کریں، ورنہ وہ راستے میں نہیں آتے۔ آپ کے اپنے بنائے ہوئے منظر اپڈیٹ میں حذف نہیں ہوتے؛ صرف بالکل untouched پرانے تیار منظر ایک بار صاف ہوتے ہیں۔

**ذرائع کی سادہ ترتیب:** موجودہ منظر کے تمام دکھائی دینے والے ذرائع ایک ساتھ پرتوں کی طرح دکھتے ہیں؛ بعد والی پرت اوپر ہوتی ہے۔ تصویر، ویڈیو اور متن ایک ساتھ اپنی جگہ اور سائز پر رہ سکتے ہیں۔ پوری اسکرین کی غیر شفاف ویڈیو لوگو کے اوپر ہو تو لوگو چھپ جائے گا؛ متن ویڈیو کے اوپر ہو تو متن ویڈیو پر دکھے گا۔ آواز والا ذریعہ دکھائی نہیں دیتا، صرف سنائی دیتا ہے۔ صرف موجودہ/on-air منظر لائیو جاتا ہے۔

---

## باب 2: مرکزی اسکرین `BCW Live Studio` اور نئی navigation (26 دسمبر 2026، مقامی تیاری)

Live Studio اب لمبی ایک فہرست نہیں ہے۔ تین واضح صورتیں ہیں:

1. **Setup home (live نہ ہو تو):** `Preview and status`، پھر `Prepare stream`، `Search Live Studio`، categories (`Scenes and sources`، `Audio mixer`، `Destinations`، `Guests`، `Recording and health`، `Settings`) اور quick controls (`Hold to talk`، microphone، `Pre-live checklist`، `Go live`)۔
2. **`Prepare stream`:** مرحلہ وار تیاری — Destination، Scene and sources، Audio، Guests (صرف جب Guests کھلا ہو)، Check and go live۔ ہر مرحلے پر “Step X of Y” بولا جاتا ہے اور نیچے مستقل `Previous` / `Next` رہتے ہیں۔ مرحلہ یاد رہتا ہے؛ category سے Back اسی مرحلے پر آتا ہے۔ یہ مجبوری نہیں: categories براہِ راست بھی کھلتی ہیں۔
3. **Live-now (live ہو تو):** مختصر screen، صرف preview/status اور destinations کا خلاصہ، اور نیچے مستقل دو قطاریں: `Hold to talk` / Mic / `Scenes`، پھر Volume / Guests یا Mixer / `More`۔ `Stop live` یہاں نہیں؛ صرف `More` کے اندر تصدیق کے ساتھ ہے تاکہ غلطی سے نہ دبے۔
   لائیو کے دوران حالت کے ساتھ `Live duration` لائن بھی آتی ہے جس میں گزرا ہوا لائیو وقت ہر سیکنڈ تازہ ہوتا ہے۔ اسکرین ریڈر اسے بار بار نہیں بولتا، چاہے توجہ وہیں رہے؛ اس لائن پر دوبارہ توجہ لائیں تو موجودہ لائیو وقت ایک بار بولا جاتا ہے، بالکل BCW Phone کے کال وقت کی طرح۔

`More` میں `Search Live Studio`، وہی چھ categories، اور live ہو تو `Stop live`، نہ ہو تو checklist اور `Go live` آتے ہیں۔ Recording، snapshot اور health اب `Recording and health` category میں ہیں؛ templates `Scenes and sources` میں۔ Search سے scene، source، destination، guest اور ducking/reader mute جیسے controls تک سیدھا جایا جا سکتا ہے؛ Guests Hidden ہوں تو search میں بھی نہیں آتے۔

لمبی اسکرینیں حصوں میں تقسیم ہیں: Source edit کے حصے File and type، Position and size، Crop/opacity/rotation، Text and colours، Sound and playback، Layer and more؛ Mixer کے حصے Volume and microphone، Ducking، Reader mute، Sound sources، Guests؛ Guests کے حصے Invite، Waiting، Admitted، Session and monitor؛ Settings کے حصے Output quality، Battery and safety، Backup and reset۔ عددی stepper اب تین کے بجائے دو swipe stops ہیں: قیمت نظر آتی رہتی ہے اور Decrease/Increase بٹن موجودہ قیمت بولتے ہیں۔

نیچے دی گئی پرانی مرکزی فہرست کے controls ختم نہیں ہوئے؛ وہ اب انہی categories، Prepare مراحل اور Live-now quick controls میں ملتے ہیں۔ موجودہ آوازیں، visibility، ducking، reader mute اور guest منطق نہیں بدلی؛ Hold to talk کی مستقل شروع/اختتام آوازیں اوپر والے اصول سے شامل ہیں اور چھوڑنے پر click نہیں آتا۔ یہ ترتیب ابھی مقامی تیاری ہے اور فون ٹیسٹ باقی ہے۔

### حصہ: `Preview and status`

| exact label | مطلب اور کیا ہوتا ہے |
|---|---|
| `Preview and status` | سرخی۔ اس کے نیچے پیش منظر اور موجودہ حالت ہے۔ |
| `Live preview picture. Viewers see exactly this picture, never these controls.` | پیش منظر کی تصویر۔ ناظر بالکل یہی تصویر دیکھتا ہے، کنٹرول کبھی نہیں۔ یہ صرف دیکھنے والوں کے لیے ہے؛ اسکرین ریڈر استعمال کرنے والے کے لیے اصل معلومات نیچے والی حالت کی سطر اور `Scene summary, spoken` ہے۔ |
| `Preview is off to save battery. Turn it on in Settings.` | پیش منظر بند ہو تو یہ سطر آتی ہے۔ بیٹری بچتی ہے؛ ناظر کو پھر بھی پوری تصویر جاتی ہے۔ آن کرنا ہو تو `Settings` میں `Show preview picture` آن کریں۔ |
| حالت کی سطر | صاف حالت ایک سوائپ میں: موجودہ/on-air منظر، دکھائی دینے والی تصویریں، مائیک کھلا یا بند، پس منظر موسیقی کا نام، چل رہی/رکی ہوئی، عام آواز اور monitor آن/آف، اور ducking کی عام اور بولتے وقت کی آواز۔ منظر بدلنے پر بھی یہ خلاصہ بولا جاتا ہے۔ |
| انتباہ کی سطر (صرف جب ضرورت ہو) | بھاری منظر، کئی ویڈیو، یا کم بیٹری کی وارننگ، مثلاً `Warning: battery is 15 percent and not charging. Live streaming uses battery quickly.` اسے نظر انداز نہ کریں؛ باب 13 دیکھیں۔ |

### حصہ: `Scenes`

| exact label | مطلب، طریقہ، ناظر پر اثر |
|---|---|
| `Scenes` | سرخی۔ |
| `On air scene: <نام>` | یہ منظر اس وقت ناظر کو جا رہا ہے۔ |
| `Scene: <نام>. Tap to switch` | ڈبل ٹیپ کرتے ہی پورا منظر ایک ساتھ بدل جاتا ہے؛ ناظر فوراً نیا منظر دیکھتا ہے۔ لائیو کے دوران بھی بدلا جا سکتا ہے۔ |
| `Manage scenes` | `Scenes` اسکرین کھلتی ہے جہاں منظر بنانا، بدلنا، نقل، ترتیب اور حذف ہوتا ہے (باب 3)۔ |
| `Sources in <نام>` | on-air منظر کے ذرائع کی فہرست کھلتی ہے (باب 4)۔ |
| `Scene summary, spoken` | ڈبل ٹیپ پر پورا منظر بول کر سنایا جاتا ہے: ہر پرت کا نام، قسم، دکھائی دے رہا ہے یا چھپا، جگہ (مثلاً `full screen` یا `bottom left, X 3 percent, Y 86 percent`)، سائز فیصد میں، opacity، اور آواز والے ذریعے کی آواز/حالت۔ لائیو سے پہلے یہ سننا سب سے اچھا چیک ہے۔ |

### حصہ: `Live controls`

| exact label | مطلب، طریقہ، ڈیفالٹ |
|---|---|
| `Hold to talk. Press and hold to open your microphone and lower other sound. Release to return to normal.` | دبا کر رکھنے والا بٹن۔ اسکرین ریڈر کے ساتھ ڈبل ٹیپ کر کے دبائے رکھیں۔ جب تک دبائے رکھیں مائیک کھلا رہتا ہے (مائیک mute ہو تب بھی) اور موسیقی/ویڈیو کی آواز `Music level during hold to talk` تک گھٹ جاتی ہے (ڈیفالٹ 15 فیصد)۔ چھوڑتے ہی سب پہلے جیسا ہو جاتا ہے۔ صرف ایک ٹیپ سے کچھ نہیں ہوتا؛ اس وقت یہ بولتا ہے: `Press and hold to talk. Release to stop.` دبائے رکھنے پر بٹن کا متن `Talking... release to stop` ہو جاتا ہے اور ہلکی تھرتھراہٹ (haptic) بھی ہوتی ہے۔ اسکرین چھوڑنے پر مائیک خود بند ہو جاتا ہے، پھنسا نہیں رہتا۔ چھوڑنے پر گمراہ کن اسکرین ریڈر click نہیں آتا؛ شروع اور اختتام پر ہلکی haptic ہوتی ہے۔ Hold to talk کی اپنی مستقل شروع اور اختتام کی آوازیں ہیں (مالک کی منظوری، 26 دسمبر 2026؛ آئندہ کسی اپڈیٹ میں نہیں بدلیں گی): شروع کی آواز مائیک کھلنے سے پہلے مکمل بجتی ہے، پھر مائیک کھلتا ہے، تاکہ آواز لائیو یا ریکارڈنگ میں نہ جائے؛ اختتام کی آواز مائیک بند ہونے کے بعد بجتی ہے۔ یہی آوازیں Live Voice Room کے Hold to talk میں بھی ہیں۔ کوئی موجودہ آواز نہیں بدلی۔ |
| اشارہ: `Hold to talk: press and hold (with a screen reader, double-tap and hold). While held your mic is open and music or video sound lowers. Release and everything returns to how it was.` | اوپر والے بٹن کی وضاحت۔ |
| `Microphone: open. Tap to mute` / `Microphone: muted. Tap to open` | مائیک کی حالت اور اسے بدلنے کا بٹن۔ ڈیفالٹ: مائیک کھلا (open)۔ ڈبل ٹیپ پر `Microphone muted.` یا `Microphone open.` بولا جاتا ہے۔ یاد رہے: mute ہونے پر بھی `Hold to talk` دبائے رکھنے سے مائیک اسی دوران کھل جاتا ہے۔ |
| `Audio mixer` | آواز ملانے کی اسکرین (باب 6)۔ |
| `Destinations: none added yet` یا `Destinations: <کل> saved, <آن> switched on, <تیار> ready` | کتنی جگہیں محفوظ، آن اور تیار ہیں۔ ڈبل ٹیپ سے `Destinations` اسکرین کھلتی ہے (باب 8)۔ |
| `Guests: invite people into your stream` | مہمانوں کی اسکرین (باب 11)۔ یہ تبھی آتا ہے جب Guests کنٹرول آن ہو۔ |
| `Guests, coming soon` | Guests ابھی Coming soon ہو تو یہ بٹن آتا ہے؛ دبانے پر اطلاع بولی جاتی ہے، کچھ کھلتا نہیں۔ اگر Guests Hidden ہو تو یہ بٹن آتا ہی نہیں۔ |
| `Pre-live checklist` | لائیو سے پہلے کی جانچ فہرست (باب 12)۔ |
| `Go live` | لائیو شروع کرنا۔ پہلے اجازتیں چیک ہوتی ہیں، پھر (اگر `Ask before going live` آن ہو، جو ڈیفالٹ ہے) تصدیق بولی جاتی ہے: `Go live now on <نام، نام>? Scene: <منظر>. Microphone is open.` یا `...Microphone is muted.` تصدیق پر تمام آن اور تیار destinations پر ایک ساتھ پروگرام جانا شروع ہو جاتا ہے اور `Going live on <عدد> destination.` یا `destinations.` بولا جاتا ہے۔ کوئی destination تیار نہ ہو تو لائیو شروع نہیں ہوتا اور وجہ بولی جاتی ہے۔ |
| `Stop live` | لائیو کے دوران `Go live` کی جگہ یہ آتا ہے۔ ڈبل ٹیپ پر سوال: `Stop the live stream for all destinations?` تصدیق پر سب جگہوں پر پروگرام رک جاتا ہے اور `Live stopped.` بولا جاتا ہے۔ ریکارڈنگ چل رہی ہو تو وہ الگ سے چلتی رہتی ہے۔ |
| `Start recording` | فون میں ریکارڈنگ شروع۔ لائیو کے ساتھ بھی ہو سکتی ہے اور لائیو کے بغیر بھی۔ شروع ہونے پر `Recording started: <فائل نام>` بولا جاتا ہے۔ |
| `Stop recording` | ریکارڈنگ کے دوران آتا ہے۔ دبانے پر فائل محفوظ ہو کر `Recording saved: <فائل نام>` بولا جاتا ہے۔ |
| `Take snapshot picture` | اسی لمحے کی مشترکہ تصویر JPG میں محفوظ ہوتی ہے۔ کامیابی پر `Snapshot saved: <نام> in Pictures, BCW Live Studio.` بولا جاتا ہے۔ ناظر کو کچھ نہیں جاتا؛ یہ صرف آپ کی تصویر ہے۔ |
| `Stream health` | پروگرام کی صحت کی اسکرین (باب 12)۔ |
| `Templates and ready-made scenes` | تیار منظر سیٹ شامل کرنا (باب 5)۔ |
| `Settings` | معیار، بیٹری، بیک اپ وغیرہ (باب 10)۔ |
| اشارہ: `Nothing runs when this studio is closed...` | بند اسٹوڈیو میں کچھ نہیں چلتا (باب 1)۔ |

**تجویز کردہ ترتیب ہر پروگرام سے پہلے:** منظر منتخب کریں ← `Scene summary, spoken` سنیں ← `Audio mixer` میں آواز دیکھیں ← `Pre-live checklist` پڑھیں ← `Go live`۔

---

## باب 3: منظر (Scenes) — `Manage scenes`

منظر ذرائع کی پوری ترتیب ہے۔ منظر بدلنے سے سب کچھ ایک ساتھ بدل جاتا ہے، جیسے "Starting soon" سے "Camera talk" پر آنا۔

### اسکرین `Scenes`

اشارہ: `A scene is a whole arrangement of sources. One scene is enough for a simple stream. Switching scene changes everything at once.`

| exact label | مطلب اور طریقہ |
|---|---|
| `Scene <عدد>: <نام>, on air now, <عدد> sources` یا `Scene <عدد>: <نام>, <عدد> sources` | ہر منظر کا بٹن۔ ڈبل ٹیپ سے اس منظر کی ترمیمی اسکرین کھلتی ہے۔ یہ بٹن منظر کو on air **نہیں** کرتا؛ on air کرنے کے لیے مرکزی اسکرین کا `Scene: <نام>. Tap to switch` یا اندر کا `Put this scene on air` استعمال کریں۔ |
| `Add new scene` | نیا منظر بنتا ہے جس میں صرف ایک گہرا نیلا `Background colour` ذریعہ ہوتا ہے۔ پھر اس میں ذرائع شامل کریں۔ |
| `Undo last change` | آخری تبدیلی واپس۔ صرف تب آتا ہے جب واپس لینے کے لیے کچھ ہو۔ |
| `Redo change` | واپس لی گئی تبدیلی دوبارہ۔ صرف تب آتا ہے جب ممکن ہو۔ |

Undo/Redo اسی نشست (session) کی یادداشت میں رہتا ہے؛ اسکرین چھوڑنے کے بعد حذف شدہ منظر واپس نہیں آ سکتا۔

### منظر کی ترمیمی اسکرین (عنوان منظر کا نام ہوتا ہے)

اوپر منظر کا خلاصہ بولا جاتا ہے (وہی جو `Scene summary, spoken` سناتا ہے)۔ منظر موجود نہ ہو تو `This scene no longer exists.` آتا ہے۔

| exact label | مطلب، حد، ڈیفالٹ |
|---|---|
| `Put this scene on air` | یہ منظر فوراً ناظر کو جانے لگتا ہے؛ `<نام> is on air.` بولا جاتا ہے۔ |
| `Scene name` (خانہ) + `Save scene name` | نام لکھ کر Save دبائیں۔ خالی نام محفوظ نہیں ہوتا، پرانا رہتا ہے۔ نام صرف آپ کے لیے ہے، ناظر کو نہیں جاتا۔ |
| `Scene change effect: Cut, instant. Tap to change` / `Scene change effect: Fade. Tap to change` | منظر بدلنے کا انداز۔ `Cut, instant` فوراً بدلتا ہے (ڈیفالٹ)۔ `Fade` آہستہ گھل کر بدلتا ہے۔ |
| `Fade time: <عدد> milliseconds`، بٹن `Decrease Fade time, now <عدد> milliseconds` / `Increase Fade time, now <عدد> milliseconds` | Fade کا وقت: 100 سے 3000 ملی سیکنڈ، قدم 100، ڈیفالٹ 500۔ Cut پر اس کا اثر نہیں۔ بیٹری بچت کے دوسرے درجے پر Fade خود بند ہو جاتا ہے (باب 13)۔ |
| `Scene audio behaviour: Keep microphone state, default. Tap to change` | ڈیفالٹ یہی ہے: اس منظر پر آنے سے صرف تصویر/layout بدلتا ہے، میزبان مائیک اور مہمان اپنی حالت پر رہتے ہیں، `Hold to talk` بھی چلتا ہے۔ اختیاری انتخاب: `Mute host microphone in this scene`، `Duck video and music in this scene`، یا `Mute host microphone and duck video and music in this scene` — مثلاً Video منظر میں خودکار mute/duck چاہیے تو خود منتخب کریں۔ دوسرے منظر پر جاتے ہی یہ خودکار اثر ختم اور اصل طے شدہ حالت واپس آ جاتی ہے۔ |
| `Sources in this scene` | اس منظر کے ذرائع (باب 4)۔ |
| `Duplicate scene` | منظر کی پوری نقل بنتی ہے، نام کے آخر میں " copy" لگ جاتا ہے۔ اصل محفوظ رہتا ہے؛ تجربے کے لیے نقل پر کام کرنا محفوظ طریقہ ہے۔ |
| `Move scene up in list` / `Move scene down in list` | فہرست میں ترتیب بدلنا۔ صرف تب آتے ہیں جب اس سمت جگہ ہو۔ ترتیب صرف آپ کی سہولت ہے، ناظر پر اثر نہیں۔ |
| `Delete scene` | صرف تب آتا ہے جب ایک سے زیادہ منظر ہوں۔ سوال: `Delete scene <نام>? This cannot be undone after you leave, but Undo is available here.` تصدیق پر منظر حذف۔ آخری اکیلا منظر حذف نہیں ہو سکتا۔ |
| `Undo last change` / `Redo change` | اوپر جیسا۔ |

---

## باب 4: ذرائع (Sources) — `Sources in <نام>` یا `Sources in this scene`

اشارہ: `Sources are drawn in list order: later sources appear on top of earlier ones.` یعنی فہرست میں جو ذریعہ بعد میں ہے وہ اوپر دکھتا ہے۔ پس منظر سب سے پہلے (نیچے)، کیمرا اس کے اوپر، لوگو/متن/ٹکر سب سے اوپر رکھیں۔

### ذرائع کی فہرست

| exact label | مطلب |
|---|---|
| `Layer <عدد>: <نام>, <قسم>, shown` یا `Layer <عدد>: <نام>, <قسم>, hidden` | ہر ذریعہ۔ ڈبل ٹیپ سے اس کی ترمیمی اسکرین کھلتی ہے۔ `shown` یعنی ناظر کو دکھ رہا ہے، `hidden` یعنی چھپا ہے مگر محفوظ ہے۔ |
| `Add a source` | سرخی۔ اس کے نیچے شامل کرنے کے بٹن ہیں۔ |
| `Undo last change` / `Redo change` | تبدیلی واپس/دوبارہ۔ |

### ذریعہ شامل کرنا — ہر قسم، ڈیفالٹ جگہ اور ناظر کیا دیکھتا ہے

| exact label | کیا شامل ہوتا ہے | شامل ہوتے ہی ڈیفالٹ |
|---|---|---|
| `Add Front camera` | سامنے والا کیمرا۔ ناظر آپ کو دیکھتا ہے۔ | پوری اسکرین (X 0، Y 0، چوڑائی 100، اونچائی 100 فیصد)۔ کیمرا اجازت درکار۔ |
| `Add Back camera` | پیچھے والا کیمرا۔ ناظر سامنے کا منظر دیکھتا ہے۔ | پوری اسکرین۔ کیمرا اجازت درکار۔ |
| `Add Phone screen` | فون کی اسکرین۔ ناظر **سب کچھ** دیکھتا ہے، نوٹیفکیشن سمیت۔ | پوری اسکرین۔ Android اسکرین پکڑنے کی اجازت مانگتا ہے۔ Do Not Disturb آن کریں، پاس ورڈ/نجی پیغام کبھی نہ کھولیں۔ |
| `Add Picture or logo` | تصویر یا لوگو فائل۔ شامل کرتے ہی فائل چننے کی اسکرین کھلتی ہے۔ | اوپر دائیں طرف چھوٹا خانہ: X 82، Y 3، چوڑائی 15، اونچائی 15 فیصد۔ |
| `Add Video file` | ویڈیو فائل، تصویر اور آواز دونوں کے ساتھ۔ فائل چننی پڑتی ہے۔ | پوری اسکرین، آواز 80 فیصد، چلتی ہوئی حالت۔ |
| `Add Audio or music file` | صرف آواز/موسیقی فائل؛ تصویر کچھ نہیں۔ فائل چننی پڑتی ہے۔ | سائز 0×0 (تصویر نہیں)، آواز 80 فیصد، `Repeat when finished` آن (خود دہرائے گی)۔ |
| `Add Text` | لکھا ہوا متن، مثلاً نام کی پٹی۔ | متن "Your text"، نیچے کی طرف: X 5، Y 84، چوڑائی 70، اونچائی 12 فیصد۔ |
| `Add Scrolling ticker text` | نیچے چلتی ہوئی پٹی کا متن۔ | متن "Welcome to Blind Communication World"، سب سے نیچے پوری چوڑائی: X 0، Y 94، چوڑائی 100، اونچائی 6 فیصد۔ |
| `Add Clock and date` | موجودہ وقت اور تاریخ خود بخود۔ | اوپر دائیں: X 62، Y 3، چوڑائی 35، اونچائی 8 فیصد، حرف سائز 4۔ |
| `Add Countdown timer` | الٹی گنتی، مثلاً "Live in 04:59"۔ | لیبل "Live in"، درمیان میں: X 25، Y 42، چوڑائی 50، اونچائی 14 فیصد، گنتی 300 سیکنڈ۔ |
| `Add Colour background` | سادہ رنگ کا پس منظر۔ | پوری اسکرین، رنگ بعد میں بدلا جا سکتا ہے۔ |

مہمان کا کیمرا یہاں سے شامل نہیں ہوتا؛ وہ `Guests` اسکرین سے `Add <نام> camera to on-air scene` سے آتا ہے اور قسم `Guest camera` کہلاتی ہے (باب 11)۔

فائل نہ چنی گئی ہو تو وہ ذریعہ تیار نہیں سمجھا جاتا؛ checklist میں `<نام>: not ready, no file chosen.` آتا ہے۔

### ذریعے کی ترمیمی اسکرین (عنوان ذریعے کا نام)

اوپر ایک سطر قسم، حالت، جگہ اور سائز بولتی ہے، مثلاً `Front camera, shown, full screen, size 100 by 100 percent.` ذریعہ نہ ہو تو `This source no longer exists.`۔ متن/تصویر کنارے کے بہت قریب ہو تو یہ اشارہ آتا ہے: `Safe area warning: this is very close to the edge; some televisions and apps may cut it off.` یعنی کچھ ٹی وی/ایپس کنارہ کاٹ سکتی ہیں؛ متن کو کنارے سے کم از کم 3 فیصد اندر رکھیں۔

| exact label | مطلب، حد، ڈیفالٹ، ناظر پر اثر |
|---|---|
| `Source name` (خانہ) + `Save source name` | ذریعے کا نام (صرف آپ کے لیے)۔ خالی نام محفوظ نہیں ہوتا۔ اچھا نام رکھیں تاکہ خلاصہ سن کر پہچان سکیں۔ |
| `Shown in scene: on. Tap to change` / `Shown in scene: off. Tap to change` | آن ہو تو ناظر کو دکھتا ہے (`<نام> is shown.`)۔ آف ہو تو چھپ جاتا ہے مگر محفوظ رہتا ہے (`<نام> is hidden. It stays saved.`)۔ ڈیفالٹ آن۔ لوگو/ٹکر ضرورت پر آن/آف کرنے کا یہی طریقہ ہے۔ |
| `Locked against changes: on/off. Tap to change` | آن ہو تو جگہ/سائز کے کنٹرول غائب ہو جاتے ہیں تاکہ غلطی سے نہ بدلیں (`Locked. Unlock to move or resize.`)۔ آف پر `Unlocked.`۔ ڈیفالٹ آف۔ تیار شدہ ترتیب کو lock کر دینا اچھی عادت ہے۔ |
| `Choose file` / `Choose a different file` | صرف تصویر/ویڈیو/آڈیو ذریعے پر۔ فائل نہ ہو تو پہلا، ہو تو دوسرا لیبل۔ ڈبل ٹیپ سے فائل چننے کی اسکرین کھلتی ہے۔ |
| اشارہ (صرف `Phone screen` پر): `Viewers see everything on your phone screen, including notifications and anything you open. Turn on Do Not Disturb, and never open passwords or private messages while live.` | اسکرین ذریعے کی وارننگ۔ |
| `Allow screen capture again` | صرف `Phone screen` پر۔ Android سے اسکرین پکڑنے کی اجازت دوبارہ مانگتا ہے، مثلاً اجازت ختم ہو گئی ہو۔ |
| `Camera torch: on/off. Tap to change` | صرف کیمرا ذرائع پر۔ فون کی ٹارچ آن/آف (`Torch on.` / `Torch off.`)۔ بیٹری زیادہ کھاتی ہے اور فون گرم کرتی ہے؛ ضرورت پر ہی آن کریں۔ |
| `Camera zoom: <عدد> percent` + `Decrease Camera zoom, now <عدد> percent` / `Increase Camera zoom, now <عدد> percent` | صرف کیمرا پر۔ 100 سے 400 فیصد، قدم 25، ڈیفالٹ 100۔ زیادہ zoom پر تصویر دھندلی ہو سکتی ہے۔ |

### حصہ: `Position and size` — عددی جگہ اور سائز

یہ حصہ تصویر والے ذرائع پر آتا ہے جب ذریعہ locked نہ ہو۔ آڈیو فائل پر نہیں آتا (اس کی تصویر نہیں)۔ تمام عدد **فیصد** میں ہیں: پوری چوڑائی/اونچائی 100 فیصد۔ X بائیں کنارے سے فاصلہ ہے، Y اوپر سے۔ مثال: X 70، Y 2، چوڑائی 28، اونچائی 28 یعنی اوپر دائیں کونے میں چھوٹا خانہ۔

| exact label | حد، قدم، مطلب |
|---|---|
| `Position preset: <انتخاب>. Tap to change` | تیار جگہیں، ہر ڈبل ٹیپ پر اگلی: `Full screen` (0,0,100×100)، `Top half` (0,0,100×50)، `Bottom half` (0,50,100×50)، `Left half` (0,0,50×100)، `Right half` (50,0,50×100)، `Centre` (25,25,50×50)، `Top left corner` (2,2,28×28)، `Top right corner` (70,2,28×28)، `Bottom left corner` (2,70,28×28)، `Bottom right corner` (70,70,28×28)۔ پہلے preset سے موٹی جگہ رکھیں، پھر نیچے کے عددوں سے باریک درست کریں۔ |
| `X position from left: <عدد> percent` + Decrease/Increase بٹن اسی نام کے | 0–100، قدم 1۔ بائیں کنارے سے فاصلہ۔ |
| `Y position from top: <عدد> percent` + Decrease/Increase | 0–100، قدم 1۔ اوپر سے فاصلہ۔ |
| `Width: <عدد> percent` + Decrease/Increase | 1–100، قدم 1۔ چوڑائی۔ |
| `Height: <عدد> percent` + Decrease/Increase | 1–100، قدم 1۔ اونچائی۔ |

**عملی ترکیبیں:** کیمرا پوری اسکرین + لوگو اوپر دائیں (X 84، Y 3، 13×13) + نام پٹی نیچے بائیں (X 3، Y 84، 62×12) + ٹکر سب سے نیچے (X 0، Y 94، 100×6)۔ اسکرین ٹیوٹوریل میں `Phone screen` پوری اسکرین + کیمرا نیچے دائیں کونا (X 74، Y 70، 24×24)۔ دو افراد کی گفتگو میں دو کیمرے `Left half` اور `Right half`۔

### حصہ: `Crop, opacity and rotation` — کاٹنا، شفافیت، گھماؤ

Crop کا مطلب ہے ذریعے کی اپنی تصویر کے کنارے سے اتنے فیصد کاٹ دینا؛ خانہ وہی رہتا ہے، اندر کی تصویر کا کٹا ہوا حصہ دکھتا ہے۔

| exact label | حد، قدم، ڈیفالٹ، مطلب |
|---|---|
| `Crop left: <عدد> percent` + Decrease/Increase | 0–49، قدم 1، ڈیفالٹ 0۔ بائیں کنارے سے کاٹنا۔ |
| `Crop right: <عدد> percent` + Decrease/Increase | 0–49، قدم 1، ڈیفالٹ 0۔ دائیں سے کاٹنا۔ |
| `Crop top: <عدد> percent` + Decrease/Increase | 0–49، قدم 1، ڈیفالٹ 0۔ اوپر سے کاٹنا۔ |
| `Crop bottom: <عدد> percent` + Decrease/Increase | 0–49، قدم 1، ڈیفالٹ 0۔ نیچے سے کاٹنا۔ |
| `Opacity: <عدد> percent` + Decrease/Increase | 0–100، قدم 5، ڈیفالٹ 100۔ 100 پوری طرح ٹھوس، کم کرنے سے پیچھے کا منظر جھلکتا ہے۔ لوگو کے لیے 80–90 اچھا رہتا ہے۔ 0 پر ذریعہ نظر نہیں آتا۔ |
| `Rotation: <عدد> degrees` + Decrease/Increase | ‎-180 سے 180 درجے، قدم 5، ڈیفالٹ 0۔ تصویر گھمتی ہے؛ عام پروگرام میں 0 ہی رکھیں۔ |
| `Mirror left-right: on/off. Tap to change` | آئینہ الٹ۔ آن پر `Mirrored.`، آف پر `Mirror off.`۔ سامنے والے کیمرے میں لکھا ہوا متن الٹا دکھے تو اس سے درست کریں۔ ڈیفالٹ آف۔ |
| `Reset position and crop` | جگہ پوری اسکرین، چاروں crop 0، opacity 100، rotation 0، mirror آف — سب ایک ساتھ اصل حالت پر۔ نام، متن، فائل اور آواز نہیں بدلتی۔ |

### متن والے ذرائع (`Text`، `Scrolling ticker text`، `Countdown timer`)

| exact label | مطلب، حد، ڈیفالٹ |
|---|---|
| `Text to show` (خانہ) + `Save text` | دکھایا جانے والا متن۔ لکھ کر `Save text` دبائیں؛ `Text saved.` بولا جاتا ہے۔ |
| `Countdown label` (خانہ) + `Save text` | الٹی گنتی سے پہلے کا لفظ، مثلاً "Live in"۔ |
| `Text size: <عدد> percent of height` + Decrease/Increase | 2–20، قدم 1، ڈیفالٹ 6 (گھڑی 4، بڑے عنوان 9–10)۔ اونچائی کے فیصد میں حرف کا سائز۔ |
| `Text colour: <رنگ>. Tap to change` | حرف کا رنگ، ہر ڈبل ٹیپ پر اگلا: `White`، `Black`، `Yellow`، `Green`، `Cyan`، `Red`، `Blue`، `Orange`، `Pink`، `Dark blue background`، `Dark green background`، `Transparent`۔ ڈیفالٹ `White`۔ |
| `Background colour: <رنگ>. Tap to change` | متن کے پیچھے کا رنگ، وہی فہرست۔ ڈیفالٹ نیم شفاف کالا۔ `Transparent` کرنے سے پیچھے کا منظر صاف دکھتا ہے مگر متن پڑھنا مشکل ہو سکتا ہے۔ |
| `Ticker speed: <عدد> of 10` + Decrease/Increase | صرف ٹکر پر۔ 1–10، قدم 1، ڈیفالٹ 5۔ زیادہ عدد تیز چلتا ہے۔ 3–5 آرام دہ ہے۔ |
| `Countdown length: <عدد> seconds` + Decrease/Increase | صرف الٹی گنتی پر۔ 10–3600 سیکنڈ، قدم 10، ڈیفالٹ 300 (5 منٹ)۔ |
| `Restart countdown now` | گنتی دوبارہ شروع؛ `Countdown restarted at <عدد> seconds.` بولا جاتا ہے۔ پروگرام شروع کرنے سے ٹھیک پہلے دبائیں۔ |

`Colour background` ذریعے پر صرف `Background colour` آتا ہے۔ `Clock and date` پر متن/رنگ کے کنٹرول نہیں آتے، صرف جگہ، سائز، crop وغیرہ آتے ہیں۔

### حصہ: `Sound and playback` — آواز والے ذرائع (ویڈیو، آڈیو، مہمان کیمرا)

| exact label | مطلب، حد، ڈیفالٹ |
|---|---|
| `Volume: <عدد> percent` + Decrease/Increase | 0–100، قدم 5، ڈیفالٹ 80۔ اس ذریعے کی آواز ناظر تک کتنی جائے۔ 0 پر تصویر بغیر آواز کے جاتی ہے۔ |
| `Muted: on/off. Tap to change` | آن پر `<نام> muted. Picture still shows.` — آواز بند، تصویر جاری۔ آف پر `<نام> sound on.`۔ ڈیفالٹ آف۔ |
| `Playing: on/off. Tap to change` | آن پر `<نام> playing.`، آف پر `<نام> paused.` (روکا ہوا)۔ ڈیفالٹ آن۔ |
| `Repeat when finished: on/off. Tap to change` | آن پر `Will repeat.` (ختم ہو کر دوبارہ چلے گی)، آف پر `Will play once.`۔ ویڈیو ڈیفالٹ آف؛ شامل کی گئی آڈیو فائل ڈیفالٹ آن۔ |
| `Start trim: <عدد> seconds` + Decrease/Increase | 0–3600، قدم 5، ڈیفالٹ 0۔ فائل اتنے سیکنڈ چھوڑ کر شروع ہوگی۔ |
| `End trim, zero means to the end: <عدد> seconds` + Decrease/Increase | 0–7200، قدم 5، ڈیفالٹ 0۔ 0 کا مطلب فائل کے آخر تک؛ عدد رکھیں تو وہاں رک جائے گی (Repeat آن ہو تو وہیں سے دوبارہ)۔ |
| اشارہ: `Volume zero sends the picture with no sound. An audio file sends sound only.` | آواز صفر پر تصویر بغیر آواز؛ آڈیو فائل صرف آواز بھیجتی ہے۔ |

### حصہ: `Layer and more`

| exact label | مطلب |
|---|---|
| `Bring one layer forward` | ذریعہ ایک پرت اوپر (بعد والی ذرائع کے اوپر دکھے گا)۔ سب سے اوپر ہو تو یہ بٹن نہیں آتا۔ |
| `Send one layer back` | ایک پرت نیچے۔ سب سے نیچے ہو تو نہیں آتا۔ |
| `Duplicate source` | اسی ذریعے کی نقل، نام میں " copy"۔ نقل اوپر والی پرت بنتی ہے؛ اسے الگ جگہ/متن دیں۔ |
| `Delete source` | سوال `Delete source <نام>?` کے بعد حذف۔ Undo سے واپس آ سکتا ہے جب تک اسکرین پر ہوں۔ |
| `Undo last change` / `Redo change` | تبدیلی واپس/دوبارہ۔ |

---

## باب 5: تیار منظر — `Templates and ready-made scenes`

اسکرین کا عنوان `Templates` ہے۔ اشارہ: `Ready-made scene sets. Adding one never deletes your scenes; you can edit everything afterwards.` یعنی شامل کرنے سے آپ کے منظر حذف نہیں ہوتے اور بعد میں سب بدلا جا سکتا ہے۔ ہر بٹن ڈبل ٹیپ کرنے پر منظر شامل ہو جاتا ہے اور `Added. Find it in Scenes.` بولا جاتا ہے۔

| exact label | اندر کیا ملتا ہے |
|---|---|
| `Add Camera talk: camera, name banner, logo, ticker` | سامنے کیمرا پوری اسکرین، نام پٹی "Blind Communication World"، لوگو خانہ اوپر دائیں، ٹکر نیچے۔ |
| `Add Audio programme: background, title, clock, music` | گہرا نیلا پس منظر، بڑا عنوان، گھڑی، موسیقی فائل خانہ (آواز 60، دہرانا آن)۔ فائل آپ کو چننی ہے۔ |
| `Add Cricket match: camera or screen, score text, ticker` | پیچھے والا کیمرا، "Score: " متن پٹی (اسکور خود بدلتے رہیں)، ٹکر "Live blind cricket"۔ |
| `Add News: camera, headline banner, ticker, clock` | کیمرا، سرخ پس منظر والی سرخی پٹی، ٹکر، گھڑی۔ |
| `Add Religious programme: background, title, countdown, audio` | گہرا سبز پس منظر، عنوان، "Starting in" الٹی گنتی، گھڑی، آڈیو خانہ۔ |
| `Add Screen tutorial: phone screen, small camera corner` | فون اسکرین پوری + سامنے کیمرا نیچے دائیں کونے میں۔ اسکرین وارننگ یاد رکھیں۔ |
| `Add Music: background, song title, music file, clock` | پس منظر، گانے کا عنوان، موسیقی فائل خانہ، گھڑی۔ |
| `Add Interview: camera, two name banners` | کیمرا + دو نام پٹیاں (Host اور Guest)۔ مہمان کیمرا بعد میں Guests سے شامل کریں۔ |
| `Add Standard set: Starting soon, Talk, Be right back, Ending` | چار منظر ایک ساتھ: Starting soon، Camera talk، Be right back، اور Ending ("Thank you for watching")۔ نئے پروگرام کے لیے یہی سب سے اچھا آغاز ہے۔ |

شامل شدہ منظر میں تصویر/موسیقی کے خانے خالی ہوتے ہیں؛ `Sources` میں جا کر `Choose file` سے فائل دیں یا ذریعہ چھپا/حذف کر دیں۔

---

## باب 6: آواز ملانا — `Audio mixer`

یہ اسکرین طے کرتی ہے کہ ناظر کو آپ کی آواز، موسیقی، ویڈیو اور مہمان کس تناسب سے سنائی دیں۔

**آواز کا اصول (audio model):** mixer channels سارے مناظر میں ایک جیسے (global) ہیں: میزبان کا مائیک، ہر مہمان، Video channel اور Music channel۔ Talk منظر سے Guest full-screen منظر پر جانے سے مہمان کی آواز/mute نہیں بدلتا، میزبان کا مائیک اپنی طے شدہ حالت پر رہتا ہے، اور کوئی خود بخود mute نہیں ہوتا۔ منظر بدلنا صرف تصویر اور layout بدلتا ہے؛ مہمان disconnect نہیں ہوتا۔ `Hold to talk` ہر منظر میں کام کرتا ہے۔ صرف اگر آپ خود کسی منظر کی ترتیبات میں `Scene audio behaviour` بدل کر mute/duck منتخب کریں تو وہ منظر خودکار طور پر وہ کرے گا؛ ڈیفالٹ `Keep microphone state, default` ہے۔ ہیڈفون لگانے سے اسکرین ریڈر اور مہمانوں کی آواز مائیک میں واپس نہیں جاتی؛ یہ سب سے بڑی بہتری ہے۔

| exact label | مطلب، حد، ڈیفالٹ، تجویز |
|---|---|
| `Hear current levels` | ڈبل ٹیپ پر موجودہ سطح بولی جاتی ہے: `Microphone level <عدد> percent. Master level <عدد> percent.` لائیو/ریکارڈنگ نہ ہو تو ساتھ آتا ہے: `Levels move while live or recording.` بولتے ہوئے مائیک سطح تقریباً 50–85 فیصد اچھی ہے؛ مسلسل 100 پر آواز پھٹ سکتی ہے۔ |
| `Master volume: <عدد> percent` + Decrease/Increase | 0–100، قدم 5، ڈیفالٹ 100۔ ساری آواز کا آخری حجم۔ عام طور پر 100 ہی رکھیں۔ |
| `Microphone volume: <عدد> percent` + Decrease/Increase | 0–150، قدم 5، ڈیفالٹ 100۔ آپ کی آواز کا حجم۔ آواز دھیمی ہو تو 110–130، پھٹتی ہو تو 80–90۔ |
| `Microphone muted: on/off. Tap to change` | آن پر `Microphone muted. Hold to talk still opens it while held.` آف پر `Microphone open.` ڈیفالٹ آف (مائیک کھلا)۔ موسیقی والے پروگرام میں مائیک mute رکھ کر بات کے وقت `Hold to talk` استعمال کرنا صاف طریقہ ہے۔ |
| سرخی `Video and music channels, all scenes` | Video اور Music کے global channels؛ ہر منظر میں ایک جیسے۔ |
| `Video volume: <عدد> percent` + Decrease/Increase، `Video muted: on/off. Tap to change` | سارے مناظر میں ویڈیو کی آواز، 0–150 قدم 5 ڈیفالٹ 100، mute ڈیفالٹ آف۔ کسی ایک ویڈیو ذریعے کی اپنی volume اس کے اوپر مزید trim ہے۔ |
| `Music volume: <عدد> percent` + Decrease/Increase، `Music muted: on/off. Tap to change` | سارے مناظر میں موسیقی/آڈیو فائل کی آواز، 0–150 قدم 5 ڈیفالٹ 100، mute ڈیفالٹ آف۔ |
| سرخی `Guests in your stream` | داخل مہمانوں کے global channels، صرف مہمان نشست کھلی ہو تو۔ |
| `<نام> volume in stream: <عدد> percent` + Decrease/Increase، `<نام> muted: on/off. Tap to change` | ہر مہمان کی الگ آواز 0–150 قدم 10 اور mute؛ یہی کنٹرول `Guests` اسکرین پر بھی ہیں اور Talk یا Guest full-screen، ہر منظر میں ایک جیسے رہتے ہیں جب تک آپ خود نہ بدلیں۔ |
| سرخی `Ducking` اور اشارہ | Ducking بولنے کے دوران target channel کی آواز گھٹا کر بعد میں بالکل پہلی سطح پر واپس لاتا ہے۔ حفاظت: میزبان اور مہمان کی آوازیں صرف trigger ہیں، کبھی duck target نہیں؛ صرف Music، Video اور Background audio channels گھٹتے ہیں۔ عام UI میں آواز پر آواز duck کرنے کا کوئی انتخاب نہیں، اس لیے غلطی سے میزبان/مہمان ایک دوسرے کو نہیں گھٹا سکتے۔ Music، Video اور Background تینوں کی الگ ترتیبات ہیں۔ ڈیفالٹ: آن، میزبان کی آواز، مہمان کی آواز اور Hold to talk تینوں سے trigger، duck level 25 فیصد، fade down 150 ملی سیکنڈ، fade up 600 ملی سیکنڈ۔ |
| سرخی `Music ducking` / `Video ducking` / `Background ducking` | ہر target channel کا الگ حصہ؛ نیچے والے کنٹرول ہر ایک کے لیے اسی نام سے آتے ہیں۔ Background channel کے لیے کسی آڈیو/ویڈیو ذریعے کی ترتیبات میں `Background audio channel` آن کریں؛ ورنہ آڈیو فائل Music اور ویڈیو Video channel استعمال کرتی ہے۔ |
| `<Music/Video/Background> duck on: on/off. Tap to change` | ڈیفالٹ آن۔ آف ہو تو وہ channel بولنے پر نہیں گھٹتا اور اپنی طے شدہ آواز پر رہتا ہے۔ |
| `<target> duck when host speaks: on/off. Tap to change` | ڈیفالٹ آن: میزبان کے بولنے پر target گھٹتا ہے۔ |
| `<target> duck when guest speaks: on/off. Tap to change` | ڈیفالٹ آن: داخل مہمان کے بولنے پر target گھٹتا ہے۔ |
| `<target> duck during hold to talk: on/off. Tap to change` | ڈیفالٹ آن: `Hold to talk` دبائے رکھنے پر target فوراً گھٹتا ہے اور چھوڑنے پر بالکل پہلی سطح پر واپس آتا ہے۔ |
| `<target> duck level: <عدد> percent` + Decrease/Increase | 0–100، قدم 5، ڈیفالٹ 25۔ بولنے کے دوران target اتنے فیصد پر آ جاتا ہے۔ 15–30 عام تجویز ہے؛ 0 پر مکمل خاموشی۔ |
| `<target> fade down time: <عدد> milliseconds` + Decrease/Increase | 0–2000، قدم 50، ڈیفالٹ 150۔ آواز کتنی تیزی سے گھٹے۔ Hold to talk ہمیشہ فوراً (تقریباً 50 ملی سیکنڈ) گھٹاتا ہے۔ |
| `<target> fade up time: <عدد> milliseconds` + Decrease/Increase | 0–5000، قدم 100، ڈیفالٹ 600۔ بولنا ختم ہونے پر آواز کتنی آہستہ واپس بڑھے؛ بہت تیز واپسی جھٹکا لگتی ہے، 600 اچھا ہے۔ |
| `Level during hold to talk: <عدد> percent` + Decrease/Increase | 0–100، قدم 5، ڈیفالٹ 15۔ Hold to talk کے دوران target اس سطح یا اپنے duck level، جو کم ہو، وہاں جاتا ہے؛ چھوڑنے پر بالکل پہلی سطح واپس۔ |
| سرخی `Reader mute` اور اشارہ: `Reader mute is off by default. When on, your microphone is muted only while your screen reader is speaking, so viewers do not hear it. Your own voice in that same moment is muted too. With headphones the reader is already private, so no muting is needed.` | اسکرین ریڈر کی آواز ناظر تک جانے سے روکنا۔ |
| `Reader mute: on/off. Tap to change` | **ڈیفالٹ آف**، مالک کے حکم سے۔ آن کرنے پر صرف اسی لمحے مائیک بند ہوتا ہے جب اسکرین ریڈر بول رہا ہو؛ اسی لمحے آپ کی اپنی آواز بھی بند ہوگی۔ آن پر بولا جاتا ہے: `Reader mute on. Swiping will briefly mute only your microphone while the reader speaks.` آف پر: `Reader mute off. Your microphone will not mute by itself.` ہیڈفون ہوں تو اس کی ضرورت نہیں؛ بغیر ہیڈفون کے لائیو میں سوائپ کرنا ہو تو آن کرنا فائدہ مند ہے، مگر بولتے ہوئے سوائپ نہ کریں ورنہ لفظ کٹیں گے۔ |
| `No reader muting while headphones are in use: on/off. Tap to change` | ڈیفالٹ آن۔ آن ہو تو ہیڈفون لگے ہوں تو Reader mute لاگو نہیں ہوتا (`With headphones, your mic stays open.`)۔ آف ہو تو ہیڈفون کے باوجود لاگو ہوتا ہے (`Reader mute applies even with headphones.`)۔ عام طور پر آن ہی رکھیں۔ |
| سرخی `Sound sources in the on-air scene` | on-air منظر کے آواز والے ذرائع یہیں سے بھی قابو ہوتے ہیں۔ |
| `<نام> volume: <عدد> percent` + Decrease/Increase | on-air منظر کے ہر ویڈیو/آڈیو ذریعے کی اپنی آواز، 0–100، قدم 5۔ مہمان یہاں نہیں؛ مہمان اوپر `Guests in your stream` میں global ہے۔ |
| `<نام> muted: on/off. Tap to change` | اس ذریعے کی آواز بند/کھولنا۔ |
| `No video or audio sources in this scene. Add one from Sources.` | منظر میں آواز والا ذریعہ نہ ہو تو یہ سطر آتی ہے۔ |
| اشارہ: `Sound from other apps cannot be separated on Android. Only sound inside BCW Live Studio can be mixed. Headphones keep your screen reader out of the microphone.` | دوسری ایپس کی آواز Android میں الگ نہیں ہو سکتی؛ صرف Live Studio کے اندر کی آواز ملائی جا سکتی ہے۔ اس لیے موسیقی/ویڈیو ہمیشہ ذریعے کے طور پر اندر شامل کریں، دوسری ایپ میں نہ چلائیں۔ |

---

## باب 7: لائیو جانے سے پہلے اجازتیں اور اسکرین کا خطرہ

- **مائیک اجازت** ہمیشہ چاہیے۔ **کیمرا اجازت** تب چاہیے جب منظر میں دکھتا ہوا کیمرا ہو۔ اجازت نہ ہو تو Android مانگتا ہے اور ایپ بولتی ہے: `Please allow the permission, then tap again.` اجازت دے کر وہی بٹن دوبارہ دبائیں۔
- **فون اسکرین** دکھانی ہو تو Android ہر نشست میں اسکرین پکڑنے کی اجازت مانگتا ہے۔ پہلے یہ بولا جاتا ہے: `Your scene shows the phone screen. Android will ask permission to capture it. Warning: viewers will see everything on your screen, including notifications. Turn on Do Not Disturb first if you can.`
- اسکرین دکھاتے وقت: Do Not Disturb آن کریں، پاس ورڈ، نجی پیغام، بینک یا ذاتی چیزیں کبھی نہ کھولیں، اور یاد رکھیں کہ نوٹیفکیشن بھی ناظر کو دکھے گی۔
- مہمان بلانے/بننے پر بھی مائیک (اور کیمرا ہو تو کیمرا) اجازت چاہیے۔

---

## باب 8: جگہیں (Destinations) اور ایک ساتھ کئی جگہ لائیو (multistream)

اشارہ: `Each destination is saved once. A connected YouTube channel sets title, description, privacy and category in BCW. A stream-key destination keeps its key encrypted on this phone. Switch on the ones for your next stream; one Go live starts them all. The same stream is sent to each, so upload adds up per destination.`

یعنی ہر جگہ ایک بار محفوظ کریں، اگلے پروگرام کے لیے مطلوبہ جگہیں آن کریں، اور ایک `Go live` سب کو شروع کر دیتا ہے۔ وہی پروگرام ہر جگہ الگ بھیجا جاتا ہے، اس لیے اپ لوڈ ہر جگہ کے حساب سے بڑھتا ہے: ایک جگہ 720p پر تقریباً 2.6 میگا بٹ فی سیکنڈ، دو جگہوں پر تقریباً 5.2، تین پر 7.8۔ محفوظ رہنے کے لیے 720p کے لیے 4–6 میگا بٹ اپ لوڈ اور 1080p کے لیے 8–12 میگا بٹ اپ لوڈ چاہیے؛ کئی جگہوں پر یہ ضرورت اتنی ہی گنا ہو جاتی ہے۔ کمزور نیٹ پر ایک جگہ اور ہلکا معیار رکھیں۔

### اسکرین `Destinations`

| exact label | مطلب |
|---|---|
| `<نام>, YouTube connected channel, live now` / `switched off` / `ready` / `not ready` یا `<نام>, <پلیٹ فارم> stream key, ...` | محفوظ جگہ کا بٹن، اس کی قسم اور حالت۔ ڈبل ٹیپ سے ترمیم کھلتی ہے۔ |
| `Add a destination` | سرخی۔ |
| `Add YouTube connected channel` | جڑے ہوئے YouTube چینل کی جگہ بنتی ہے؛ اسٹریم کی نہیں مانگتی، عنوان/تفصیل/پرائیویسی/کیٹیگری BCW میں طے ہوتے ہیں (نیچے الگ حصہ)۔ |
| `Add YouTube stream key` | پرانا fallback راستہ: YouTube اسٹریم کی والی جگہ، سرور پتہ پہلے سے بھرا ہوتا ہے۔ |
| `Add Facebook` | Facebook جگہ، سرور پتہ بھرا ہوتا ہے۔ |
| `Add Twitch` | Twitch جگہ، سرور پتہ بھرا ہوتا ہے۔ |
| `Add Kick` | Kick جگہ، سرور پتہ بھرا ہوتا ہے۔ |
| `Add TikTok` | TikTok جگہ، سرور پتہ خالی (وجہ نیچے)۔ |
| `Add X (Twitter)` | X جگہ، سرور پتہ بھرا ہوتا ہے۔ |
| `Add Custom RTMP or RTMPS server` | اپنی مرضی کا کوئی بھی RTMP/RTMPS سرور۔ |

نئی جگہ ڈیفالٹ طور پر آن (`Use for next stream` on) بنتی ہے۔ اسٹریم کی والی جگہ سرور پتہ اور کی کے بغیر `not ready` رہتی ہے؛ جڑے ہوئے YouTube چینل والی جگہ چینل جڑنے اور عنوان لکھنے سے پہلے `not ready` رہتی ہے۔ تیار نہ ہو تو لائیو میں شامل نہیں ہوتی۔

### جگہ کی ترمیمی اسکرین (عنوان جگہ کا نام)

اوپر پلیٹ فارم کی وضاحت اور حالت بولی جاتی ہے: `Ready: server address and stream key are saved.` یا `Not ready: a server address starting with rtmp:// or rtmps:// and your stream key are needed.`

| exact label | مطلب اور سچائی |
|---|---|
| `Use for next stream: on/off. Tap to change` | آن ہو تو اگلے `Go live` میں شامل (`<نام> will start with Go live.`)، آف ہو تو نہیں (`<نام> will not start.`)۔ |
| `Name` (خانہ) | آپ کی پہچان کا نام، مثلاً "BCW YouTube"۔ ناظر کو نہیں جاتا۔ |
| `Server address, rtmp or rtmps` (خانہ) | سرور کا پتہ۔ تیار پتہ بدلا بھی جا سکتا ہے کیونکہ پلیٹ فارم سرور بدلتے رہتے ہیں؛ پلیٹ فارم نیا پتہ دے تو وہی یہاں لکھیں۔ |
| `Stream key, hidden while typing` (خانہ) | آپ کی اسٹریم کی، لکھتے وقت چھپی رہتی ہے۔ اشارہ: `Your stream key is like a password. It is stored encrypted on this phone, never shown in the preview, and never sent anywhere except to this destination when you go live. Never share it.` کی پاس ورڈ جیسی ہے: فون میں خفیہ (encrypted) محفوظ ہوتی ہے، پیش منظر میں کبھی نہیں دکھتی، صرف لائیو پر اسی جگہ کو جاتی ہے۔ کسی کو نہ دیں؛ کوئی مانگے تو وہ آپ کے چینل پر لائیو جا سکتا ہے۔ |
| `Stream title, for your record` (خانہ) | صرف آپ کے ریکارڈ کے لیے۔ **یہ عنوان پلیٹ فارم پر نہیں جاتا**؛ اصل عنوان پلیٹ فارم کی اپنی اسکرین پر لکھنا ہوتا ہے (نیچے ہر پلیٹ فارم کی بات)۔ |
| `Description, for your record` (خانہ) | صرف آپ کے ریکارڈ کے لیے؛ پلیٹ فارم پر نہیں جاتی۔ |
| `Privacy, set on the platform page: Public. Tap to change` (انتخاب: `Public`، `Unlisted`، `Private`) | نام ہی بتا رہا ہے: پرائیویسی پلیٹ فارم کے صفحے پر طے ہوتی ہے۔ یہاں کا انتخاب صرف آپ کی یادداشت ہے، پلیٹ فارم کی ترتیب نہیں بدلتا۔ ڈیفالٹ `Public`۔ |
| `Category, for your record` (خانہ) | صرف ریکارڈ کے لیے؛ پلیٹ فارم پر نہیں جاتی۔ |
| `Save destination` | سب محفوظ کرتا ہے۔ تیار ہو تو `Saved. <نام> is ready.`، نہ ہو تو `Saved, but not ready yet: check the server address and stream key.` خانے بدل کر Save نہ دبایا تو تبدیلی محفوظ نہیں ہوگی۔ |
| `Copy stream title` / `Copy description` | خانے کا عنوان/تفصیل کاپی کرتا ہے تاکہ پلیٹ فارم کے صفحے پر خود paste کر سکیں۔ BCW خود paste نہیں کرتا۔ خالی ہو تو صاف بولا جاتا ہے کہ پہلے لکھیں۔ |
| `Open platform setup` | اس پلیٹ فارم کا setup صفحہ براؤزر میں کھولتا ہے (جہاں معلوم ہو)۔ وہاں سائن ان اور عنوان/پرائیویسی آپ خود طے کرتے ہیں۔ |
| `Test connection, does not go live` | سرور سے رابطہ آزماتا ہے، لائیو **نہیں** جاتا۔ پتہ خالی ہو تو `Enter the server address first.`۔ آزمائش کے دوران `Testing connection...`، کامیابی پر `Connection works. The server accepted the connection. Your key is checked when you go live.` یعنی سرور مل گیا؛ کی کی اصل جانچ لائیو پر ہوگی۔ ناکامی پر `Connection failed: <وجہ>`۔ |
| `Start this destination now` | صرف لائیو کے دوران آتا ہے جب یہ جگہ بند ہو۔ دبانے سے یہ جگہ بھی شروع ہو جاتی ہے، باقی چلتی رہتی ہیں؛ `<نام> starting.` بولا جاتا ہے۔ |
| `Stop this destination only` | صرف لائیو کے دوران جب یہ جگہ چل رہی ہو۔ صرف یہی رکتی ہے؛ `<نام> stopped. Others continue.` اگر یہ آخری چلتی جگہ ہو تو پورا لائیو رک جاتا ہے۔ |
| `Remove destination` | سوال `Remove <نام> and its saved stream key?` کے بعد جگہ اور اس کی محفوظ کی حذف ہو جاتی ہے۔ |

### جڑا ہوا YouTube چینل — `Connect YouTube channel` (جانچ کے لیے)

یہ نیا راستہ اسٹریم کی ڈھونڈنے کے بغیر ہے۔ یہ ابھی **جانچ (Testing)** کے لیے ہے اور Live Studio کی موجودہ چھپی ہوئی حالت کے پیچھے ہے: عام ممبر اسے نہیں دیکھتا، پہلے Owner اور Admin ٹیم جانچے گی، Testers کے لیے شروع میں Off ہے۔ BCW کے اندر کوئی الگ منتخب ممبر فہرست نہیں ہے اور Connect YouTube کے لیے کوئی الگ Feature Control بھی نہیں ہے؛ یہ BCW Live Studio کا حصہ ہے اور اسی کی visibility پر چلتا ہے۔ جب Owner Live Studio عام ممبروں کے لیے کھولے گا تو سب کو `Connect YouTube channel` بٹن دکھے گا؛ اس وقت صرف وہی جڑ سکے گا جس کی Gmail Owner نے Google test users میں شامل کی ہو۔ جس کی Gmail فہرست میں نہیں ہوگی اسے صاف پیغام ملے گا کہ یہ Gmail ابھی Owner کی Google test فہرست میں نہیں، Owner سے شامل کروائیں یا `Add YouTube stream key instead` استعمال کریں۔ Google کی منظوری کے بعد یہی بٹن اور یہی کوڈ Production کے لیے چلے گا؛ بٹن بدلنے یا ایپ دوبارہ بنانے کی ضرورت نہیں، صرف Google پروجیکٹ publish/verify ہوگا، Owner Feature Control میں BCW Live Studio کے اندر `YouTube mode: Production` چنے گا (Live Studio public ہونے کے بعد بھی Testing رکھنا چاہے تو وہیں سے Testing رہ سکتا ہے) اور جب چاہے Live Studio کھولے گا۔ دوبارہ جڑنا صرف تب ہوگا جب Google خود مانگے۔

**Google Testing کی سچی حدیں، ہر بار یاد رکھیں:**
- صرف وہ لوگ جڑ سکتے ہیں جنہیں Owner نے خود Google Cloud Console میں test user شامل کیا ہو۔ BCW Admin Google کی test user فہرست شامل/حذف **نہیں** کر سکتا، اور اس کے لیے کوئی الگ حصہ نہیں بنایا گیا۔
- کنکشن رضامندی کے تقریباً **7 دن** بعد ختم ہو جاتا ہے؛ پھر `Reconnect YouTube channel` دبا کر دوبارہ اجازت دینی ہوتی ہے۔
- پورے Google پروجیکٹ کی پوری زندگی میں زیادہ سے زیادہ **100 test users** ہو سکتے ہیں۔ کسی کو ہٹانے سے جگہ خالی **نہیں** ہوتی، اس لیے ہر نیا test user سوچ کر شامل کریں۔
- چینل پر YouTube live streaming پہلے سے اہل/آن ہونا چاہیے، ورنہ Google صاف وجہ دے گا اور BCW وہی وجہ سادہ الفاظ میں بولے گا۔

#### جڑے ہوئے چینل کی ترمیمی اسکرین

اوپر حالت کی سطر آتی ہے: جڑا نہ ہو تو `Not connected yet. Tap Connect YouTube channel and choose the Google or Brand Account that owns the channel.`، جڑا ہو تو `Connected channel: <چینل نام>, <handle>. Title, description, privacy and category below are sent to YouTube when you go live.` اس کے نیچے Testing کی وارننگ سطر ہمیشہ آتی ہے جس میں 7 دن، 100 کی حد اور ہٹانے سے جگہ خالی نہ ہونا لکھا ہوتا ہے۔ اگر آپ کے BCW اکاؤنٹ کا چینل پہلے سے جڑا ہو اور یہ destination خالی ہو تو اسکرین کھلتے ہی وہ چینل خود لگ جاتا ہے؛ اگر آپ نے خانوں میں لکھنا شروع کر دیا ہو تو پہلے Save کریں، پھر `Refresh YouTube connection status` دبائیں۔

| exact label | مطلب اور سچائی |
|---|---|
| `Use for next stream: on/off. Tap to change` | آن ہو تو اگلے `Go live` میں شامل؛ آف ہو تو نہیں۔ |
| `Name` (خانہ) | آپ کی پہچان کا نام۔ چینل جڑنے پر اگر نام عام سا ہو تو چینل کا نام خود آ جاتا ہے۔ ناظر کو نہیں جاتا۔ |
| `Stream title for YouTube, maximum 100 characters` (خانہ) | یہی عنوان اصل YouTube لائیو کا عنوان بنتا ہے۔ زیادہ سے زیادہ 100 حروف؛ لمبا ہو تو Save پر اصل تعداد بول کر روک دیا جاتا ہے۔ ہر پروگرام سے پہلے بدل سکتے ہیں۔ |
| `Description for YouTube` (خانہ) | یہی تفصیل YouTube لائیو پر جاتی ہے۔ زیادہ سے زیادہ 5000 حروف۔ |
| `Privacy for YouTube: Public. Tap to change` (انتخاب: `Public`، `Unlisted`، `Private`) | یہی پرائیویسی YouTube لائیو پر لگتی ہے۔ ڈیفالٹ `Public`۔ |
| `YouTube category: <کیٹیگری>. Tap to change` | دبانے سے `YouTube category` اسکرین کھلتی ہے؛ ہر کیٹیگری ایک بٹن ہے، چنی ہوئی پر `, chosen` آتا ہے۔ ڈیفالٹ `Entertainment`۔ کیٹیگری محفوظ رہتی ہے اور اگلے پروگرام میں دوبارہ استعمال ہوتی ہے۔ |
| `Save destination` | سب محفوظ کرتا ہے۔ تیار ہو تو بولتا ہے کہ یہی کنکشن اور ترتیبات اگلے پروگرام میں دوبارہ استعمال ہوں گی اور ہر لائیو سے پہلے عنوان بدل سکتے ہیں۔ تیار نہ ہو تو کہتا ہے چینل جوڑیں اور عنوان لکھیں۔ |
| `Connect YouTube channel` / جڑا ہو تو `Reconnect YouTube channel` | پہلے خانے محفوظ ہوتے ہیں تاکہ عنوان/تفصیل ضائع نہ ہو، پھر Google کا اکاؤنٹ چننے والا صفحہ کھلتا ہے۔ وہ Google یا Brand Account چنیں جس کے پاس اصل چینل ہے، پھر YouTube اجازت Allow کریں۔ یہی چینل کا اصل انتخاب ہے: دوسرا Brand Account چاہیے تو Reconnect کر کے Google کے صفحے پر وہ اکاؤنٹ چنیں۔ اگر Google ایک اکاؤنٹ کے کئی چینل لوٹائے تو BCW ان کے نام بول کر بتاتا ہے کہ لائیو کس جڑے ہوئے چینل پر جائے گا۔ اجازت منسوخ کریں تو کچھ نہیں جڑتا اور صاف بولا جاتا ہے۔ |
| `Refresh YouTube connection status` | سرور سے تازہ حالت لاتا ہے، جڑا چینل اس destination پر لگاتا ہے، اور Testing وارننگ سمیت حالت بولتا ہے۔ توجہ اسی بٹن پر رہتی ہے۔ |
| `Disconnect YouTube channel` | صرف جڑا ہو تو آتا ہے۔ تصدیق کے بعد BCW کی اجازت ختم ہو جاتی ہے اور BCW اس چینل پر لائیو نہیں بنا سکتا جب تک دوبارہ نہ جڑیں۔ عنوان/تفصیل/پرائیویسی/کیٹیگری محفوظ رہتے ہیں، اسٹریم کی والی destinations نہیں بدلتیں۔ چلتے لائیو کے دوران disconnect نہیں ہوتا؛ پہلے یہ destination یا پورا لائیو روکیں۔ |
| `Copy stream title` / `Copy description` | عنوان/تفصیل کاپی کرتا ہے، مثلاً YouTube Studio میں خود paste کرنے کے لیے۔ |
| `Open YouTube Studio` | YouTube Studio براؤزر میں کھولتا ہے۔ |
| `Add YouTube stream key instead` | عنوان/تفصیل محفوظ کر کے YouTube اسٹریم کی والی destination بنا کر کھول دیتا ہے۔ یہ fallback ہمیشہ موجود ہے، خاص کر جب Gmail Google test فہرست میں نہ ہو۔ |
| `Start this destination now` | لائیو چل رہا ہو اور یہ destination بند ہو تو: BCW پہلے YouTube لائیو بناتا ہے (`Creating your YouTube live. Please wait.`)، پھر یہ destination شروع کرتا ہے؛ باقی چلتی رہتی ہیں۔ |
| `Stop this destination only` | صرف یہ YouTube destination رکتی ہے اور اس کا YouTube لائیو بھی ختم ہو جاتا ہے؛ باقی چلتی رہتی ہیں۔ |
| `Remove destination` | اس فون سے محفوظ destination ترتیبات حذف کرتا ہے۔ یہ Google اجازت ختم **نہیں** کرتا؛ اس کے لیے `Disconnect YouTube channel` ہے۔ چلتے لائیو کے دوران remove نہیں ہوتا۔ |

#### جڑے چینل سے لائیو کیسے ہوتا ہے

1. destination آن رکھیں، عنوان/تفصیل/پرائیویسی/کیٹیگری طے کر کے `Save destination` دبائیں۔
2. `Go live` دبائیں۔ اگر جڑی ہوئی YouTube destination آن ہے تو BCW پہلے بولتا ہے `Creating your YouTube live. Please wait.`، آپ کے عنوان/تفصیل/پرائیویسی/کیٹیگری سے YouTube لائیو بناتا اور باندھتا ہے، پھر سب آن destinations ایک ساتھ شروع کرتا ہے۔ کوئی ایک تیاری ناکام ہو تو آدھا پروگرام شروع نہیں ہوتا اور بنی ہوئی YouTube لائیو واپس بند کر دی جاتی ہے۔
3. اسٹریم YouTube تک پہنچتے ہی BCW اس لائیو کو شروع کر دیتا ہے اور کامیابی یا صاف وجہ بولتا ہے۔
4. `Stop live` یا اس destination کو الگ روکنے سے YouTube لائیو بھی ختم ہو جاتا ہے۔
5. اگلے پروگرام کے لیے کنکشن اور ترتیبات وہی رہتی ہیں؛ صرف عنوان وغیرہ بدل کر پھر `Go live` دبائیں، نیا YouTube لائیو بنے گا، پرانا نہیں بدلے گا۔

حفاظت کی سچائی: کوئی Web client، client secret یا billing نہیں چاہیے؛ Google Android ایپ کو package name اور signing certificate سے پہچانتا ہے۔ فون پر کوئی token محفوظ نہیں ہوتا۔ مختصر مدت والی Google اجازت BCW سرور پر خفیہ (encrypted) محفوظ ہوتی ہے، آپ کے BCW اکاؤنٹ سے بندھی ہوتی ہے، تقریباً ایک گھنٹے میں ختم ہو جاتی ہے، اور اجازت برقرار ہو تو فون لائیو بنانے/شروع/ختم کرنے سے پہلے خاموشی سے تازہ اجازت لے لیتا ہے۔ `Disconnect YouTube channel` اجازت منسوخ کر دیتا ہے۔ ہر لائیو کے لیے YouTube جو عارضی بھیجنے کا پتہ دیتا ہے وہ صرف اسی لائیو کی یادداشت میں رہتا ہے، فون میں محفوظ نہیں ہوتا اور دکھایا نہیں جاتا۔

#### Owner کے لیے مکمل سیٹ اپ: `Connect YouTube channel` (Google Cloud)

یہ حصہ اسی Live Studio گائیڈ کا حصہ ہے؛ Connect YouTube کی کوئی الگ گائیڈ بک نہیں ہے۔ BCW کی گائیڈ بکس کل تین ہیں: مرکزی گائیڈ بک (`GUIDEBOOK-UR.md`)، یہ Live Studio گائیڈ (`LIVE-STUDIO-GUIDE-UR.md`) جس کے اندر YouTube Connect شامل ہے، اور BCW Jumbo Media Editor گائیڈ (`MEDIA-EDITOR-GUIDE-UR.md`)۔


یہ حصہ صرف BCW کے Owner کے لیے ہے۔ اس میں کوئی پاس ورڈ، token، Android client ID یا اسٹریم کی نہیں لکھی گئی، اور token/پاس ورڈ/اسٹریم کی کبھی chat میں نہیں بھیجنیں۔ Google Cloud پروجیکٹ، رضامندی کی اسکرین (consent screen) اور test users والا کام Owner کے اپنے Google اکاؤنٹ کا کام ہے؛ یہ کسی اور کے اکاؤنٹ سے نہیں ہو سکتا اور BCW Admin Google کی test user فہرست شامل یا حذف نہیں کر سکتا۔

**موجودہ حالت (25 دسمبر 2026):** Google Cloud پروجیکٹ `BCW Tools Pro` بن چکا ہے، YouTube Data API v3 آن ہے، Audience External اور حالت Testing ہے، صرف ایک scope `https://www.googleapis.com/auth/youtube.force-ssl` ہے، صرف ایک test user شامل ہے (100 میں سے 1)، اور Android OAuth client درست package name اور SHA-1 کے ساتھ بن چکا ہے۔ کوئی Web application client، کوئی client secret اور کوئی billing نہیں ہے، اور ان کی ضرورت بھی نہیں۔ Android client ID BCW Admin میں محفوظ ہے اور mode Testing ہے؛ عام استعمال میں کچھ کرنے کی ضرورت نہیں۔ Testing/Production انتخاب Feature Control میں BCW Live Studio کے ساتھ ہے، اور technical client maintenance صرف ضرورت پر وہیں `Advanced setup details` میں ہے۔ فون جانچ باقی ہے۔

جو لیبل بیک ٹِک میں انگریزی میں لکھا ہے، اسکرین ریڈر بالکل وہی بولتا ہے۔ Google Cloud Console کے لیبل Google کبھی کبھی بدل دیتا ہے؛ اگر کوئی لیبل بالکل نہ ملے تو اسی معنی والا قریبی لیبل دیکھیں، اندازے سے کوئی اور ترتیب نہ بدل دیں۔

##### پہلے سچی بات سمجھ لیں

- BCW میں بٹن کا نام `Connect YouTube channel` ہے۔ یہی بٹن ابھی Google **Testing** میں چلے گا اور Google منظوری کے بعد یہی بٹن **Production** میں چلے گا۔ بٹن بدلنے یا ایپ دوبارہ بنانے کی ضرورت نہیں۔
- Testing میں صرف وہ لوگ جڑ سکتے ہیں جنہیں آپ خود Google Cloud Console میں test user شامل کریں گے۔
- Testing میں کنکشن رضامندی کے تقریباً **7 دن** بعد ختم ہو جاتا ہے۔ پھر BCW میں `Reconnect YouTube channel` دبا کر دوبارہ اجازت دینی ہوگی۔
- پورے Google پروجیکٹ کی پوری زندگی میں زیادہ سے زیادہ **100 test users** ہو سکتے ہیں۔ کسی test user کو ہٹانے سے جگہ خالی **نہیں** ہوتی۔ اس لیے ہر نیا نام سوچ کر شامل کریں؛ جانچ کے لیے صرف واقعی ضروری لوگ رکھیں۔
- Live Studio ابھی عام ممبروں کے لیے Hidden ہے اور Testers کے لیے Off ہے۔ Connect YouTube channel بھی اسی کے پیچھے ہے۔ عام ممبر اسے نہیں دیکھے گا جب تک آپ خود نہ کھولیں۔ BCW کے اندر کوئی الگ منتخب ممبر فہرست نہیں بنانی: جب آپ Live Studio عام ممبروں کے لیے کھولیں گے تو سب کو Connect بٹن دکھے گا، صرف Google test فہرست والی Gmail جڑے گی، باقی کو صاف پیغام ملے گا اور وہ اسٹریم کی والا راستہ استعمال کر سکیں گے۔
- اسٹریم کی والی YouTube destination fallback کے طور پر موجود رہتی ہے۔ جڑا چینل نہ چلے تو وہ راستہ ختم نہیں ہوتا۔
- کوئی Web client، client secret یا billing نہیں چاہیے۔ Google Android ایپ کو package name اور signing certificate سے پہچانتا ہے۔ فون پر کوئی token محفوظ نہیں ہوتا۔ ہر ممبر کی مختصر مدت والی Google اجازت BCW سرور پر خفیہ (encrypted) محفوظ ہوتی ہے، اسی BCW اکاؤنٹ سے بندھی ہوتی ہے، تقریباً ایک گھنٹے میں ختم ہو جاتی ہے، اور اجازت برقرار ہو تو فون اگلی ضرورت پر خاموشی سے تازہ اجازت لے لیتا ہے۔ `Disconnect YouTube channel` اجازت منسوخ کر دیتا ہے۔

##### آپ کو پہلے سے کیا چاہیے

1. وہی Google اکاؤنٹ جس سے آپ BCW کے مالک ہیں اور جس کے پاس آپ کا YouTube چینل ہے، یا وہ Brand Account جس کے پاس چینل ہے۔
2. چینل پر YouTube live streaming اہل اور آن ہونا چاہیے۔ اگر چینل لائیو کے لیے اہل نہیں تو Google اجازت کے بعد بھی لائیو بنانے سے روکے گا اور BCW وجہ سادہ الفاظ میں بولے گا۔
3. BCW Admin ایپ میں Owner کے طور پر سائن ان۔ ٹیم Admin کو YouTube mode یا `Advanced setup details` نہیں دکھتا اور وہ انہیں کھول بھی نہیں سکتا؛ یہ صرف Owner کے لیے ہیں۔

##### مرحلہ 1: BCW Admin سے تین چیزیں کاپی کرنے کے لیے تیار رکھیں

1. عام استعمال میں یہ مرحلہ نہیں کرنا؛ یہ صرف Google Cloud setup دوبارہ بنانا یا جانچنا ہو تو ہے۔ BCW Admin میں `Feature control`، پھر `Voice, Live Studio and cricket`، پھر `BCW Live Studio` کھولیں، پھر `Advanced setup details` کھولیں اور اس کے اندر والا بند حصہ کھولیں۔
2. وہاں یہ واضح بٹن ہیں:
   - `Copy package name for Google Cloud Android client`
   - `Copy signing SHA-1 for Google Cloud Android client`
   - `Copy YouTube permission scope for Google Cloud`
   - `Copy Android client ID shown in the box above`
   - `Open Google Cloud Console`
3. Android package name یہ ہے: `com.blindcommunicationworld.bcwtoolspro`
4. موجودہ BCW Tools Pro APK کی signing SHA-1 یہ ہے: `D3:D4:80:EE:5A:2A:B1:82:0E:3C:41:AF:C7:39:A4:03:C0:94:4D:55`
5. صرف ایک YouTube scope چاہیے: `https://www.googleapis.com/auth/youtube.force-ssl`
6. اگر مستقبل میں Play Store کی signing certificate مختلف ہوئی تو اسی Google پروجیکٹ میں اس نئی SHA-1 کے ساتھ ایک اور Android OAuth client شامل کرنا ہوگا۔ پرانا client حذف کرنے کی ضرورت نہیں۔

##### مرحلہ 2: Google Cloud پروجیکٹ بنائیں یا چنیں

1. براؤزر میں یہ مکمل لنک کھولیں: https://console.cloud.google.com/
2. اپنے Owner Google اکاؤنٹ سے سائن ان کریں۔
3. اوپر پروجیکٹ چننے والا حصہ کھولیں اور `New Project` یا `Create project` چنیں۔ اگر BCW کے لیے پہلے سے کوئی پروجیکٹ ہے تو وہی چنیں، نیا نہ بنائیں۔
4. پروجیکٹ کا نام صاف رکھیں، مثلاً `BCW Tools Pro`۔ نام بعد میں رضامندی اسکرین پر دکھنے والے ایپ نام سے الگ ہو سکتا ہے، مگر صاف نام آپ کو خود پہچاننے میں آسانی دے گا۔
5. `Create` دبائیں اور پروجیکٹ بننے کے بعد یہی پروجیکٹ منتخب رکھیں۔ آگے کے ہر مرحلے میں اوپر یہی پروجیکٹ دکھنا چاہیے؛ غلط پروجیکٹ میں ترتیب کرنے سے BCW نہیں جڑے گا۔
6. اگر Google `Personal mode` کی پیشکش کرے تو وہ **نہ** چنیں۔ Personal mode صرف پروجیکٹ بنانے والے اکاؤنٹ کے لیے ہوتا ہے، ایک بار چننے کے بعد واپس External نہیں ہوتا، اور پھر Admin ٹیم یا مستقبل کے ممبر اسی پروجیکٹ سے نہیں جڑ سکیں گے۔ آپ کو عام External راستہ چاہیے۔

##### مرحلہ 3: YouTube Data API v3 آن کریں

1. اسی پروجیکٹ میں `APIs & Services` کھولیں، پھر `Library` یا API Library کھولیں۔
2. تلاش میں لکھیں: `YouTube Data API v3`
3. نتیجے میں `YouTube Data API v3` کھولیں۔
4. `Enable` دبائیں۔ اگر `Manage` یا پہلے سے آن ہونے کا پیغام آئے تو یہ مرحلہ ہو چکا ہے۔
5. صرف یہی API چاہیے۔ YouTube Content ID API یا کوئی اور API آن کرنے کی ضرورت نہیں۔

##### مرحلہ 4: رضامندی اسکرین اور Audience ترتیب دیں

Google اب اس حصے کو اکثر `Google Auth Platform` کہتا ہے۔ پرانے ناموں میں یہ `OAuth consent screen` بھی آ سکتا ہے۔

1. `Google Auth Platform` کھولیں۔ اگر پہلی بار ترتیب مانگے تو `Get started` یا اسی معنی کا بٹن دبائیں۔
2. ایپ کا نام لکھیں: `BCW Tools Pro`
3. User support email میں وہی ای میل رکھیں جو آپ کے قابو میں ہے اور جس پر Google کی بات چیت آ سکے۔ یہ ای میل رضامندی اسکرین پر دکھ سکتی ہے، اس لیے ذاتی نجی ای میل سوچ کر رکھیں۔
4. Audience میں `External` چنیں۔ `Internal` نہ چنیں، کیونکہ وہ صرف ایک ہی Workspace تنظیم کے لوگوں کے لیے ہوتا ہے۔
5. رابطے کی ای میل میں بھی وہی ای میل رکھیں جسے آپ باقاعدہ دیکھتے ہیں۔ Google کی منظوری والی بات چیت انہی ای میلز پر آئے گی۔
6. شرائط قبول کر کے `Create` یا `Save` دبائیں۔
7. Publishing status یا Audience والی جگہ پر حالت `Testing` رکھیں۔ ابھی `Publish App` نہ دبائیں۔

##### مرحلہ 5: صرف ایک scope شامل کریں

1. `Google Auth Platform` میں `Data Access` کھولیں۔ پرانے نام میں یہ `Scopes` یا `Scopes for Google APIs` بھی ہو سکتا ہے۔
2. `Add or remove scopes` یا `Add scope` دبائیں۔
3. تلاش یا خانے میں بالکل یہ scope لکھیں: `https://www.googleapis.com/auth/youtube.force-ssl`
4. صرف اسی ایک scope کو چن کر `Update`، `Add` یا `Save` دبائیں، جو بٹن آئے۔
5. یہ scope شامل **نہ** کریں: `youtube`، `youtube.readonly`، `youtube.upload`، `openid`، `email`، `profile`۔ BCW کو لائیو بنانے، باندھنے، شروع اور ختم کرنے کے لیے اوپر والا ایک scope کافی ہے، اور کم سے کم اجازت ہی محفوظ راستہ ہے۔
6. اگر Google اس scope کی قسم sensitive یا restricted دکھائے تو گھبرائیں نہیں؛ یہ اسی اجازت کی نوعیت ہے۔ اصل درجہ بندی Google Console میں اسی وقت دیکھ کر نوٹ کر لیں، کیونکہ منظوری کے مرحلے میں یہی بات کام آئے گی۔

##### مرحلہ 6: Test users خود شامل کریں

1. `Google Auth Platform` میں `Audience` کھولیں۔
2. `Test users` والے حصے میں `Add users` دبائیں۔
3. صرف ان لوگوں کی Gmail لکھیں جنہیں واقعی جانچ کرنی ہے: پہلے صرف اپنی، پھر ضرورت ہو تو Admin ٹیم کی۔ ہر ای میل الگ سطر میں یا جیسا Google مانگے ویسے لکھیں۔
4. `Save` دبائیں۔
5. یاد رکھیں: پورے پروجیکٹ میں زندگی بھر 100 test users کی حد ہے اور ہٹانے سے جگہ خالی نہیں ہوتی۔ کسی کو صرف تجربے کے لیے شامل نہ کریں۔
6. BCW Admin یہ فہرست نہیں بدل سکتا۔ جب بھی نیا test user شامل کرنا ہو، یہی مرحلہ Google Cloud Console میں خود کرنا ہوگا۔

##### مرحلہ 7: Android OAuth client بنائیں

یہ client Google کو بتاتا ہے کہ اجازت مانگنے والی Android ایپ واقعی BCW Tools Pro ہے۔

1. `Google Auth Platform` میں `Clients` کھولیں۔ پرانے نام میں یہ `Credentials` بھی ہو سکتا ہے۔
2. `Create client` یا `Create credentials` دبا کر `OAuth client ID` چنیں۔
3. Application type میں `Android` چنیں۔
4. نام صاف رکھیں، مثلاً `BCW Tools Pro Android`
5. Package name میں بالکل یہ لکھیں: `com.blindcommunicationworld.bcwtoolspro`
6. SHA-1 certificate fingerprint میں بالکل یہ لکھیں: `D3:D4:80:EE:5A:2A:B1:82:0E:3C:41:AF:C7:39:A4:03:C0:94:4D:55`
7. `Create` دبائیں۔
8. اس Android client کی ID اگلے مرحلے میں BCW Admin میں خود paste کرنی ہے تاکہ BCW سرور تصدیق کر سکے کہ Google اجازت اسی BCW Android client کو ملی ہے۔ یہ secret نہیں ہے، مگر اسے عوامی جگہوں پر بلا ضرورت نہ لکھیں اور اس حصے میں بھی نہیں لکھا گیا۔

##### مرحلہ 8: Web client یا secret نہ بنائیں

BCW کا راستہ Android client-side access ہے۔ اس کے لیے:

- Web application OAuth client **نہ** بنائیں۔
- Client secret **نہ** بنائیں اور نہ کہیں لکھیں۔
- Billing آن کرنے کی ضرورت نہیں۔
- Authorized redirect URI یا JavaScript origin کی ضرورت نہیں۔

Google فون پر اپنے AuthorizationClient صفحے سے اجازت دیتا ہے اور ایپ کو package name اور SHA-1 سے پہچانتا ہے۔

##### مرحلہ 9: BCW Admin میں Android client ID اور mode محفوظ کریں

1. Google Cloud Console میں اسی پروجیکٹ کے `Clients` کھولیں اور Android client `BCW Tools Pro Android` کھول کر اس کی client ID کاپی کریں۔ Client ID یہاں نہیں لکھی گئی؛ ہمیشہ Google Console سے تازہ کاپی کریں۔
2. BCW Admin میں `Feature control`، پھر `Voice, Live Studio and cricket`، پھر `BCW Live Studio` کھولیں۔ وہاں `YouTube mode: Testing` والا بٹن selected ہونا چاہیے؛ mode چنتے ہی محفوظ ہو جاتا ہے، الگ Save نہیں۔
3. Client ID صرف تب بدلیں جب واقعی ضرورت ہو: اسی جگہ `Advanced setup details` کھولیں، اندر والا بند حصہ کھولیں، اور پہلے سادہ status سنیں۔
4. `Android OAuth client ID` خانے میں کاپی کی ہوئی Android client ID خود paste کریں۔ یہ `.apps.googleusercontent.com` پر ختم ہوتی ہے۔
5. `Save Android client ID` دبائیں۔
6. کامیابی پر سادہ status بتائے گا کہ mode کون سا ہے اور client محفوظ ہے۔
7. بعد میں صرف mode بدلنا ہو تو Advanced میں جانے کی ضرورت نہیں؛ Feature Control میں BCW Live Studio کے اندر Testing یا Production چنیں، محفوظ client ID برقرار رہے گی۔
8. اگر Android client ID بدل دیں تو پہلے سے جڑے لوگوں کو دوبارہ جڑنا پڑ سکتا ہے؛ BCW یہ وارننگ Save پر دے گا۔

##### مرحلہ 10: پہلی جانچ خود کریں

یہ جانچ staged Owner/Admin/Testers اپڈیٹ ملنے کے بعد ہوگی۔ عام ممبر کو یہ نہیں دکھے گا۔

1. BCW Tools Pro میں Live Studio کھولیں، پھر `Destinations` کھولیں۔
2. `Add YouTube connected channel` دبائیں۔
3. `Stream title for YouTube, maximum 100 characters` میں آزمائشی عنوان لکھیں۔ پہلی جانچ کے لیے پرائیویسی `Private` یا `Unlisted` رکھنا بہتر ہے۔
4. `Description for YouTube` میں مختصر تفصیل لکھیں۔
5. `Privacy for YouTube` اور `YouTube category` طے کریں۔
6. `Save destination` دبائیں۔
7. `Connect YouTube channel` دبائیں۔ Google کا اکاؤنٹ چننے والا صفحہ کھلے گا۔ وہ Google یا Brand Account چنیں جس کے پاس اصل چینل ہے۔
8. Google Testing کی وارننگ آئے تو پڑھ کر آگے بڑھیں اور YouTube اجازت Allow کریں۔
9. واپس BCW میں جڑے چینل کا نام اور handle بولا جانا چاہیے۔ اگر نام غلط چینل کا ہے تو `Reconnect YouTube channel` دبا کر Google کے صفحے پر درست Brand Account چنیں۔
10. `Refresh YouTube connection status` دبا کر حالت دوبارہ سنیں۔
11. پہلا لائیو آزمائشی رکھیں: منظر سادہ رکھیں، `Use for next stream` آن رکھیں، پھر `Go live` دبائیں۔ BCW پہلے `Creating your YouTube live. Please wait.` بولے گا، پھر لائیو شروع ہونے کی خبر دے گا۔
12. YouTube پر جا کر دیکھیں کہ عنوان، تفصیل، پرائیویسی اور کیٹیگری وہی ہیں جو BCW میں لکھی تھیں۔
13. BCW میں لائیو روکیں اور YouTube پر تصدیق کریں کہ لائیو ختم ہو گیا ہے۔
14. عنوان بدل کر دوبارہ `Go live` کریں۔ نیا YouTube لائیو بننا چاہیے اور پرانا نہیں بدلنا چاہیے۔ یہی اگلے پروگرام کا عام طریقہ ہے۔
15. آخر میں `Disconnect YouTube channel` آزمائیں، پھر `Connect YouTube channel` سے دوبارہ جوڑیں۔ اس سے معلوم ہوگا کہ منسوخی اور دوبارہ جڑنا دونوں چلتے ہیں۔
16. اسٹریم کی والی destination بھی کھول کر دیکھیں کہ وہ پہلے جیسی موجود ہے۔ جڑا چینل اسے ختم نہیں کرتا۔

##### عام خرابیاں اور ان کا مطلب

- **BCW کہے Connect YouTube channel کو Owner کی آخری ترتیب چاہیے:** مرحلہ 9 میں Android client ID Save نہیں ہوئی، یا سرور پر خفیہ محفوظ کرنے کی بنیادی ترتیب موجود نہیں۔ پہلے BCW Admin میں Save دوبارہ دیکھیں۔
- **Google کہے ایپ پہچانی نہیں گئی یا developer error:** Android OAuth client میں package name یا SHA-1 غلط ہے، یا غلط Google پروجیکٹ چنا ہوا ہے۔ مرحلہ 2 اور 7 دوبارہ دیکھیں۔
- **Google اجازت سے روکے اور test user کی بات کرے:** جس Gmail سے جڑ رہے ہیں وہ مرحلہ 6 کی فہرست میں نہیں، یا دوسرا Google اکاؤنٹ چن لیا گیا ہے۔
- **تقریباً 7 دن بعد کنکشن ختم:** یہ Testing کی حد ہے، خرابی نہیں۔ `Reconnect YouTube channel` دبائیں۔
- **چینل نہیں ملا:** چنے گئے Google اکاؤنٹ کے پاس YouTube چینل نہیں، یا چینل Brand Account کے پاس ہے اور آپ نے ذاتی اکاؤنٹ چن لیا۔ Reconnect کر کے درست اکاؤنٹ چنیں۔
- **لائیو بنانے سے Google روکے:** چینل live streaming کے لیے اہل/آن نہیں، یا چینل پر کوئی پابندی ہے۔ پہلے YouTube Studio میں چینل کی لائیو اہلیت دیکھیں۔
- **عنوان بہت لمبا:** YouTube عنوان زیادہ سے زیادہ 100 حروف کا ہوتا ہے۔ BCW اصل تعداد بولے گا؛ عنوان چھوٹا کر کے Save کریں۔
- **تفصیل بہت لمبی:** زیادہ سے زیادہ 5000 حروف۔ تفصیل چھوٹی کر کے Save کریں۔

##### بعد میں Production اور Google منظوری

یہ مرحلہ اس وقت کریں جب جانچ مکمل ہو اور آپ عام ممبروں کے لیے کھولنے کا فیصلہ کریں۔ اس سے پہلے mode Production نہ کریں اور Live Studio عام ممبروں کے لیے نہ کھولیں۔

1. اپنے domain پر BCW کی homepage بنائیں۔ Homepage صرف login صفحہ نہ ہو؛ اس پر صاف لکھا ہو کہ BCW Tools Pro کیا ہے، Live Studio کیا کرتا ہے، اور Connect YouTube channel کیوں چاہیے۔
2. اسی domain پر privacy policy رکھیں اور homepage سے اس کا لنک دیں۔ Privacy policy میں صاف لکھیں کہ BCW Google/YouTube ڈیٹا کیسے لیتا ہے، کس کام میں استعمال کرتا ہے، کہاں محفوظ رکھتا ہے، کس کے ساتھ بانٹتا ہے یا نہیں بانٹتا، اور disconnect کرنے سے اجازت کیسے ختم ہوتی ہے۔
3. Google Search Console میں domain کی ملکیت ثابت کریں۔ پروجیکٹ کے Owner یا Editor اکاؤنٹ سے یہ تصدیق ہونی چاہیے۔
4. Google Auth Platform کی branding میں ایپ نام، لوگو، support email، homepage لنک اور privacy policy لنک بالکل درست رکھیں۔ Homepage اور consent screen پر privacy policy کا لنک ایک ہی ہو۔
5. Authorized domains میں صرف وہی domain رکھیں جس کی ملکیت ثابت ہو چکی ہو۔
6. جب تیار ہوں تو Google Console میں `Publish App` دبا کر پروجیکٹ Testing سے Production میں لے جائیں، پھر `Prepare for Verification` سے منظوری کی درخواست شروع کریں۔
7. Scope کی وجہ صاف لکھیں: BCW Live Studio نابینا صارف کو اپنے چینل پر لائیو بنانے، عنوان/تفصیل/پرائیویسی/کیٹیگری طے کرنے، لائیو شروع اور ختم کرنے کے لیے یہ اجازت مانگتا ہے۔ یہ بھی لکھیں کہ اس سے کم اجازت والا scope یہ کام نہیں کرتا، اس لیے صرف یہی ایک scope مانگا گیا ہے۔
8. Demonstration video بنائیں جس میں شروع سے آخر تک دکھے: BCW میں `Connect YouTube channel`، Google رضامندی اسکرین مکمل انگریزی میں، مانگی گئی اجازت، چینل جڑنا، عنوان/تفصیل/پرائیویسی/کیٹیگری، `Go live`، YouTube پر لائیو، اور لائیو ختم کرنا۔ ایپ کا نام اور branding ویڈیو اور consent screen میں ایک جیسا ہو۔
9. Google کی ٹیم ای میل پر سوال کر سکتی ہے۔ رابطے کی ای میل باقاعدہ دیکھیں اور جواب میں کوئی secret، token یا پاس ورڈ نہ بھیجیں۔
10. منظوری ملنے کے بعد BCW Admin میں `Feature control`، پھر `Voice, Live Studio and cricket`، پھر `BCW Live Studio` کھول کر `YouTube mode: Production` چنیں؛ چنتے ہی محفوظ ہو جائے گا، الگ Save نہیں۔ Android client ID وہی رہے گی؛ کوئی secret نہیں ہے۔
11. پھر جب آپ فیصلہ کریں تو Feature Control سے صرف BCW Live Studio کھولیں؛ Connect YouTube کا الگ کنٹرول نہیں ہے۔ Live Studio public ہوتے ہی یہی `Connect YouTube channel` بٹن سب کو دکھے گا، اور Google test فہرست جڑنے کی حد رہے گی۔ پہلے سے جڑے لوگوں کو دوبارہ جڑنا صرف تب ہوگا جب Google خود مانگے۔
12. منظوری سے پہلے Production میں عام لوگوں کو بلانے سے Google unverified وارننگ دکھا سکتا ہے اور 100 نئے صارفین کی حد لگ سکتی ہے۔ اس لیے پہلے منظوری، پھر عام کھولنا۔

##### آخری یاددہانی

- Token، پاس ورڈ اور اسٹریم کی کبھی chat میں نہ بھیجیں۔ Android client ID secret نہیں، مگر اسے عوامی جگہوں پر بلا ضرورت نہ لکھیں۔
- Test user شامل کرنا ہمیشہ Google Cloud Console میں آپ کا اپنا کام رہے گا۔
- Testing میں 7 دن اور 100 کی حد ہمیشہ یاد رکھیں۔
- پہلا لائیو ہمیشہ آزمائشی اور Private یا Unlisted رکھیں۔
- کوئی مرحلہ اٹکے تو اسکرین ریڈر جو exact لیبل بول رہا ہے وہ نوٹ کر لیں؛ اسی لیبل سے اگلا قدم صاف بتایا جا سکے گا۔

### دوسرے پلیٹ فارم اور اسٹریم کی fallback کی سچی بات

YouTube کے علاوہ Facebook/Twitch/Kick/TikTok/X کے اندر اکاؤنٹ جوڑنا ابھی نہیں ہے، اور جھوٹا بٹن بھی نہیں دکھایا جاتا۔ ان کے لیے ایماندارانہ اور چلنے والا راستہ اسٹریم کی ہے: پلیٹ فارم کے اپنے صفحے سے کی لے کر یہاں لکھیں، اور عنوان/تفصیل/پرائیویسی/کیٹیگری اسی پلیٹ فارم کے صفحے پر طے کریں۔ `Copy stream title`، `Copy description` اور `Open platform setup` اسی کام کو آسان کرتے ہیں، مگر paste آپ خود کرتے ہیں۔ YouTube اسٹریم کی والی destination بھی fallback کے طور پر موجود رہتی ہے، مثلاً جب جڑا چینل Testing میں ختم ہو گیا ہو۔

### ہر پلیٹ فارم سے کی کہاں ملتی ہے

- **YouTube اسٹریم کی (fallback):** YouTube Studio میں Go Live، پھر Stream کھولیں اور اسٹریم کی کاپی کریں۔ عنوان، تفصیل اور پرائیویسی اسی YouTube صفحے پر لائیو سے پہلے طے کریں۔ سرور پتہ پہلے سے بھرا ہوتا ہے۔ جڑے ہوئے چینل کے لیے اوپر والا حصہ دیکھیں، وہاں کی نہیں چاہیے۔
- **Facebook:** Facebook پر Live video کھولیں، Use stream key چنیں، اور پروفائل یا Page کی کی کاپی کریں۔ عنوان اور پرائیویسی اسی Facebook صفحے پر طے ہوتی ہے۔
- **Twitch:** Creator Dashboard میں Settings، پھر Stream، اور primary stream key کاپی کریں۔ عنوان اور کیٹیگری Twitch Stream Manager میں طے ہوتی ہے۔
- **Kick:** Creator Dashboard میں Settings، پھر Stream، اور اسٹریم کی و stream URL کاپی کریں۔ Kick مختلف URL دے تو بھرا ہوا پتہ ہٹا کر وہی لکھیں۔
- **TikTok:** TikTok صرف کچھ اکاؤنٹس کو سرور پتہ اور کی دیتا ہے۔ آپ کے TikTok LIVE Center میں Go live with third-party software دکھے تو اس کا server URL اور کی یہاں لکھیں۔ نہ دکھے تو TikTok نے آپ کے اکاؤنٹ کے لیے یہ سہولت کھولی ہی نہیں اور کوئی ایپ آپ کے لیے وہاں اسٹریم نہیں کر سکتی۔
- **X (Twitter):** X Media Studio Producer میں live source بنائیں اور اس کا RTMP URL اور اسٹریم کی کاپی کریں۔ X مختلف URL دے تو وہی لکھیں۔ X پر لائیو کی اجازت آپ کے اکاؤنٹ پر منحصر ہے۔
- **Custom RTMP or RTMPS server:** جو سرور RTMP/RTMPS قبول کرے، اس کا پتہ اور اپنی کی لکھیں۔

کی پیسٹ کرتے وقت آگے پیچھے خالی جگہ نہ ہو؛ ایپ خود کناروں کی خالی جگہ کاٹ دیتی ہے۔ کی بدل جائے (پلیٹ فارم پر reset کر دی ہو) تو پرانی کی کام نہیں کرے گی؛ نئی لکھ کر `Save destination` دبائیں۔

---

## باب 9: معیار اور شکل — `Settings` کا پہلا حصہ

اسکرین کا عنوان `Live Studio settings` ہے۔ سب سے اوپر فون کی حالت بولی جاتی ہے، مثلاً `This phone: Android <ورژن>, RAM about <عدد> MB. Hardware video encoder up to <چوڑائی> by <اونچائی> at <عدد> frames per second. Cameras: front back. Battery <عدد> percent. Phone temperature normal.` اگر ہارڈویئر انکوڈر نہ ملے تو صاف بولا جاتا ہے: `No hardware H.264 encoder found; streaming may not work on this phone.` ایسی صورت میں اس فون پر لائیو شاید نہ چلے؛ یہ ایپ کی نہیں فون کی حد ہے۔

سرخی `Output quality` اور اشارہ: `Auto chooses from your phone. Light saves battery and data. High needs a strong phone and fast upload. Custom uses your exact numbers below.`

| exact label | انتخاب/حد اور مطلب |
|---|---|
| `Quality profile: <انتخاب>. Tap to change` | انتخاب: `Auto, from this phone` (ڈیفالٹ؛ فون کی RAM اور انکوڈر دیکھ کر خود چنتا ہے)، `Light, battery and data saver` (854 لمبی طرف، 24 fps، ویڈیو 1200، آڈیو 96 کلو بٹ)، `Balanced, 720p` (1280، 30 fps، ویڈیو 2500، آڈیو 128)، `High, 1080p` (1920، 30 fps، ویڈیو 4500، آڈیو 160)، `Custom` (آپ کے اپنے عدد)۔ فون کی حد سے اوپر قدر خود گھٹ جاتی ہے۔ |
| `Canvas shape: <انتخاب>. Tap to change` | `Landscape, wide` (ڈیفالٹ، YouTube/Facebook کے لیے)، `Portrait, tall` (TikTok/موبائل کھڑی شکل)، `Square` (مربع)۔ شکل بدلنے سے چوڑائی/اونچائی اسی حساب سے بدل جاتی ہے۔ |
| سطر `Current output: <چوڑائی> by <اونچائی>, <عدد> frames per second, video <عدد> kilobits, audio <عدد> kilobits. Needs about <عدد> megabits per second upload...` | موجودہ آؤٹ پٹ اور ایک جگہ کے لیے درکار اپ لوڈ۔ |
| اشارہ: `Exact numbers below apply when the profile is Custom. Changing quality takes effect next time you go live or record.` | نیچے کے عدد Custom میں لاگو ہوتے ہیں؛ معیار کی تبدیلی اگلے لائیو/ریکارڈنگ سے اثر کرتی ہے، چلتے پروگرام کے بیچ میں نہیں (بیٹری بچت کی خودکار کمی اس سے الگ ہے)۔ |
| `Width: <عدد> pixels` + Decrease/Increase | 320–1920، قدم 160۔ بدلتے ہی profile خود `Custom` ہو جاتا ہے۔ |
| `Height: <عدد> pixels` + Decrease/Increase | 240–1920، قدم 120۔ بدلتے ہی `Custom`۔ |
| `Frames per second: <عدد> fps` + Decrease/Increase | 15–60، قدم 5، ڈیفالٹ 30۔ بدلتے ہی `Custom`۔ عام پروگرام 30 کافی ہے؛ 60 بیٹری اور اپ لوڈ دگنا کھاتا ہے۔ |
| `Video bitrate: <عدد> kilobits` + Decrease/Increase | 400–8000، قدم 100، ڈیفالٹ 2500۔ بدلتے ہی `Custom`۔ زیادہ bitrate صاف تصویر مگر زیادہ اپ لوڈ؛ نیٹ کمزور ہو تو پہلے یہی گھٹائیں۔ |
| `Audio bitrate: <عدد> kilobits` + Decrease/Increase | 64–320، قدم 32، ڈیفالٹ 128۔ بدلتے ہی `Custom`۔ آواز کے پروگرام میں 128 کافی ہے۔ |
| `Keyframe every: <عدد> seconds` + Decrease/Increase | 1–4 سیکنڈ، قدم 1، ڈیفالٹ 2۔ زیادہ تر پلیٹ فارم 2 سیکنڈ چاہتے ہیں؛ اسے 2 ہی رکھیں۔ |

**تجویز:** عام فون اور عام نیٹ پر `Auto, from this phone` یا `Balanced, 720p`۔ نیٹ کمزور، بیٹری کم یا فون گرم ہو تو `Light, battery and data saver`۔ `High, 1080p` صرف مضبوط فون اور تیز اپ لوڈ پر۔ کھڑی شکل چاہیے تو پہلے `Canvas shape` کو `Portrait, tall` کریں، پھر profile چنیں۔

### حصہ: `Battery and safety`

| exact label | مطلب اور ڈیفالٹ |
|---|---|
| `Battery saver while live: slow preview first, then effects, then bitrate if hot: on/off. Tap to change` | ڈیفالٹ آن۔ آن ہو تو فون گرم/بیٹری کم ہونے پر درجہ بہ درجہ کمی ہوتی ہے اور ہر بار بتایا جاتا ہے (`Battery saver on. You will be told each time it steps quality down or back up.`)۔ آف ہو تو `Battery saver off. Full quality even if the phone gets hot.` — پوری کوالٹی مگر فون زیادہ گرم ہو سکتا ہے۔ آن رکھنا تجویز ہے (تفصیل باب 13)۔ |
| `Show preview picture: on/off. Tap to change` | ڈیفالٹ آن۔ آف کرنے پر `Preview off. Saves battery; viewers still see the full picture.` اسکرین ریڈر استعمال کرنے والے کے لیے پیش منظر بند رکھنا بیٹری بچاتا ہے اور ناظر کو کوئی فرق نہیں پڑتا۔ |
| `Ask before going live: on/off. Tap to change` | ڈیفالٹ آن: `You will confirm each time, with destinations and microphone state spoken.` آف ہو تو `Go live starts immediately.` غلطی سے لائیو جانے سے بچنے کے لیے آن رکھیں۔ |

### حصہ: `Backup of scenes and destinations`

اشارہ: `The backup file is encrypted with your password and contains your stream keys, so keep the password safe and do not share the file.`

| exact label | مطلب اور طریقہ |
|---|---|
| `Backup password` (خانہ) | بیک اپ کا پاس ورڈ، لکھتے وقت چھپا رہتا ہے۔ یہ آپ کا اپنا چنا ہوا پاس ورڈ ہے؛ ایپ اسے کہیں نہیں بھیجتی۔ |
| `Export encrypted backup` | پاس ورڈ کم از کم 6 حروف کا ہو، ورنہ `Choose a backup password of at least 6 characters.` فائل `bcw-live-studio-backup.bcwls` نام سے Downloads میں محفوظ ہوتی ہے (پرانے Android پر ایپ کے فائل فولڈر میں) اور `Backup saved in Downloads as bcw-live-studio-backup.bcwls.` بولا جاتا ہے۔ اس میں منظر، destinations اور اسٹریم کیز خفیہ حالت میں ہیں؛ پاس ورڈ کے بغیر فائل بیکار ہے، پھر بھی کسی کو نہ بھیجیں۔ |
| `Import encrypted backup` | پہلے `Backup password` میں وہی پاس ورڈ لکھیں، پھر یہ دبا کر فائل چنیں۔ پاس ورڈ خالی ہو تو `Type the backup password first, then import.` غلط پاس ورڈ/خراب فائل پر `Backup could not be opened. Check the password and file.` کامیاب درآمد موجودہ منظر/destinations کی جگہ لے لیتی ہے، اس لیے پہلے موجودہ حالت کا بیک اپ بنا لینا اچھا ہے۔ |
| `Reset Live Studio to starter scenes` | سوال: `Reset all scenes, destinations and stream keys? This cannot be undone.` تصدیق پر سب منظر، destinations اور کیز ختم ہو کر تیار منظر واپس آ جاتے ہیں۔ یہ واپس نہیں ہو سکتا؛ پہلے بیک اپ ضرور بنائیں۔ |

فون کے اندر بھی ساری ترتیبات اور کیز خفیہ (encrypted) فائل میں رہتی ہیں؛ فائل نقل کر لینے سے کچھ پڑھا نہیں جا سکتا۔

---

## باب 10: مہمان (Guests) — `Guests: invite people into your stream`

یہ اسی پروگرام کے لیے نجی مہمان نشست ہے، عوامی Live Voice Room سے الگ۔ اشارہ خود یہی کہتا ہے: `This is a private guest session for this programme only, separate from the public Live Voice Room. Only approved BCW members you invite by name inside BCW can enter; there is no external link and no join code. Guests wait until you admit them. Invite 3 to 4 people into your stream. Guests join with microphone and, if you allow it, camera. Audio-first is the default: it costs almost nothing and saves battery. Headphones for you and your guests stop echo.`

**بنیادی اصول:**

- مہمان صرف منظور شدہ BCW ممبر ہو سکتا ہے جسے میزبان BCW کے اندر نام سے بلائے؛ کوئی بیرونی لنک نہیں اور کوئی join code نہیں۔ داخل (admit) کرنے سے پہلے مہمان انتظار میں رہتا ہے؛ انتظار والے کی کوئی آواز/تصویر پروگرام میں نہیں جاتی۔
- دعوت پر ممبر کو BCW notification آتا ہے؛ notification دبانے سے سادہ `Live Studio guest` اسکرین کھلتی ہے، چاہے Live Studio عام ممبروں کے لیے Hidden ہی کیوں نہ ہو۔ Home پر بھی دعوت ہو تو `Live Studio guest invitation from <میزبان>, tap to accept` بٹن آ جاتا ہے۔ اس سادہ اسکرین میں صرف پروگرام/میزبان کا نام، waiting/admitted حالت، `My microphone muted`، کیمرا ہو تو `My camera on`، اور `Leave guest session` ہوتا ہے؛ میزبان کے پورے studio controls، scenes یا destinations مہمان کو نہیں ملتے۔
- زیادہ سے زیادہ داخل مہمان ڈیفالٹ 3، سخت حد 4۔ کیمرا والے مہمان ایک وقت میں زیادہ سے زیادہ 2۔
- ڈیفالٹ آڈیو پہلے (audio-first) ہے: کیمرا بند، خرچ تقریباً نہ ہونے کے برابر، بیٹری کم۔ کیمرا صرف ضرورت پر کھولیں۔
- میزبان اور مہمان دونوں ہیڈفون لگائیں، ورنہ گونج (echo) ہوگی۔

### آپ کو آئی ہوئی دعوتیں — سرخی `Your guest invitations`

یہ حصہ تب آتا ہے جب کسی نے آپ کو BCW دعوت بھیجی ہو۔ عام ممبر کے لیے یہی دعوت notification یا Home کے `Live Studio guest invitation from <میزبان>, tap to accept` بٹن سے سادہ `Live Studio guest` اسکرین میں کھلتی ہے، Live Studio Hidden ہونے کے باوجود۔ ہر دعوت کی سطر بولتی ہے: `<میزبان> invited you to join their stream as a guest, audio-only. You will wait until the host admits you.` یا کیمرا اجازت ہو تو `..., camera allowed up to <عدد>p. ...`

| exact label | مطلب |
|---|---|
| `Accept invitation from <میزبان>` | دعوت قبول، کیمرا اجازت ہو تو کیمرے کے ساتھ۔ `Accepting. You will wait until the host admits you.` |
| `Accept invitation from <میزبان>, audio-only` | صرف آواز کے ساتھ قبول۔ `Accepting audio-only. You will wait until the host admits you.` یہی تجویز ہے۔ |
| `Decline invitation from <میزبان>` | دعوت رد۔ |

### میزبان بننا — سرخی `Host a guest session`

| exact label | مطلب، حد، ڈیفالٹ |
|---|---|
| `Maximum admitted guests: <عدد> people` + Decrease/Increase | 1–4، قدم 1، ڈیفالٹ 3۔ حد پوری ہو تو نیا مہمان داخل نہیں ہوگا؛ پہلے کسی کو نکالیں۔ |
| `Allow guest cameras: on/off. Tap to change` | ڈیفالٹ آف۔ آن پر `Guests may join with camera. At most 2 cameras at once.` آف پر `Audio-only guests. Cheapest and lightest.` |
| `Guest camera quality cap: <انتخاب>. Tap to change` | انتخاب: `360p, lightest` (ڈیفالٹ)، `480p, balanced`، `720p, heaviest`۔ 360p رکھیں؛ 720p خرچ اور بیٹری بہت بڑھاتا ہے۔ |
| `Guests can hear me: on/off. Tap to change` | ڈیفالٹ آن: `Your microphone is sent to guests so you can talk with them.` آف پر `Guests hear each other but not you directly.` عام پروگرام میں آن رکھیں۔ |
| `Guest volume in my ear, monitor: <عدد> percent` + Decrease/Increase | 0–100، قدم 10، ڈیفالٹ 60۔ مہمان آپ کو اپنے کان میں کتنے سنائی دیں۔ یہ ناظر کی آواز نہیں بدلتا؛ ناظر کے لیے ہر مہمان کا الگ `<نام> volume in stream` ہے۔ |
| `Hard usage guard, stops new guest sessions before the 1000 gigabytes free allowance: <عدد> gigabytes` + Decrease/Increase | 100–950 گیگا بائٹ، قدم 50، ڈیفالٹ 800۔ اس حد پر نئی مہمان نشستیں رک جاتی ہیں تاکہ مفت الاؤنس ختم نہ ہو۔ تفصیل نیچے "خرچ اور حفاظت" میں ہے۔ |
| استعمال کی سطر | مثلاً `Shared guest usage this month about <عدد> gigabytes of the first 1000 gigabytes free. Guard at 800 gigabytes. This session estimate about <عدد> megabytes. Audio guests cost very little; camera guests cost much more, so audio-first keeps the free allowance safe.` |
| انتباہ کی سطر (ضرورت پر) | 75 فیصد پر `Warning: guest usage is over 75 percent of your hard guard. Prefer audio-only guests.`، 90 فیصد پر `...over 90 percent... New guest sessions will stop soon...`، حد پوری ہونے پر `Hard guard reached: new guest sessions are stopped. Your own stream and the Voice Room keep working.` اگر اصل بلنگ استعمال ایپ سے پڑھا نہ جا سکے تو یہ بولا جاتا ہے: `Exact billing usage cannot be read from the app. The hard guard below stops new guest sessions before the shared 1000 gigabytes free allowance is reached.` |
| اندازے کی سطر | `Estimate for your settings: <عدد> audio guests for one hour use about <عدد> megabytes of the shared allowance...` کیمرا آن ہو تو کیمروں کا اندازہ بھی آتا ہے۔ آخر میں صاف لکھا ہوتا ہے کہ یہ اندازے ہیں، اصل بلنگ ایپ سے نہیں پڑھی جا سکتی، اصل حفاظت hard guard ہے۔ |
| `Open guest session` | نشست کھلتی ہے؛ `Opening guest session...` پھر `Guest session open. Invite BCW members by name. Guests wait until you admit them. Nothing of theirs is in your stream before that.` حد پوری ہو تو نشست نہیں کھلتی اور وجہ بولی جاتی ہے؛ آپ کا اپنا پروگرام بغیر مہمان کے چلتا رہتا ہے۔ |

### مہمان بن کر شامل ہونا — صرف BCW دعوت

کوئی join code لکھنے کا خانہ نہیں اور کوئی بیرونی لنک نہیں۔ میزبان `Invite a BCW member by name` میں منظور شدہ ممبر کا نام لکھ کر `Send BCW invitation` دباتا ہے۔ ممبر کو notification آتا ہے؛ اسے دبانے سے، یا Home پر `Live Studio guest invitation from <میزبان>, tap to accept` سے، سادہ `Live Studio guest` اسکرین کھلتی ہے۔ وہاں `Accept invitation from <میزبان>` یا `Accept invitation from <میزبان>, audio-only` سے قبول کریں، یا `Decline invitation from <میزبان>` سے رد کریں۔ قبول کرنے کے بعد آپ waiting میں رہتے ہیں جب تک میزبان admit نہ کرے۔

### مہمان کی اپنی اسکرین (نشست کھلی ہو تو)

| exact label / سطر | مطلب |
|---|---|
| `Programme: <میزبان> programme. Host: <نام>.` اور `Your state: waiting.` یا `Your state: admitted.` میزبان نے بند کیا ہو تو ساتھ `The host muted you.` | پروگرام/میزبان اور آپ کی حالت۔ |
| اشارہ: `Nobody hears you yet. The host must admit you.` | انتظار میں کوئی نہیں سنتا۔ |
| اشارہ: `You are in the stream. Viewers hear you when your mic is open.` | داخل ہو چکے؛ مائیک کھلا ہو تو ناظر سنتا ہے۔ |
| `My microphone muted: on/off. Tap to change` | اپنا مائیک بند/کھولنا۔ آن پر `Your mic is muted.` آف پر `Your mic is open.` کھانسی، شور یا نجی بات کے وقت خود بند کر لیں۔ |
| `My camera on: on/off. Tap to change` | صرف تب جب آپ کیمرے کے ساتھ قبول ہوئے ہوں۔ آف کرنے سے تصویر بند اور کیمرا capture رک جاتا ہے؛ آن کرنے سے وہی کیمرا دوبارہ چلتا ہے، دوبارہ شامل ہونا نہیں پڑتا۔ آڈیو قبول ہوئے ہوں تو سطر آتی ہے: `Camera: off, audio-only.` |
| `Leave guest session` | نشست چھوڑنا۔ |

### میزبان کی اسکرین (نشست کھلی ہو تو)

اوپر سطر: `Admitted <عدد> of <عدد> maximum. Invite approved BCW members by name below; they get a BCW notification and a simple guest screen. There is no external link and no join code.` اس کے بعد استعمال کی سطر اور ضرورت پر انتباہ۔

| exact label | مطلب اور طریقہ |
|---|---|
| `Invite a BCW member by name` (خانہ) + `Send BCW invitation` | BCW ممبر کا نام لکھ کر دعوت بھیجیں۔ نام خالی ہو تو `Type the member's name first.` ممبر کو BCW notification آتا ہے اور Home پر `Live Studio guest invitation from <میزبان>, tap to accept` بٹن آتا ہے؛ دونوں سے سادہ `Live Studio guest` اسکرین کھلتی ہے جہاں `Your guest invitations` میں دعوت قبول/رد ہوتی ہے۔ صرف منظور شدہ BCW ممبر بلایا جا سکتا ہے؛ نام نہ ملے تو صاف پیغام آتا ہے۔ |
| سرخی `Invitations you sent` + سطر `<نام>: <حالت>.` | بھیجی گئی دعوتوں کی حالت۔ |
| سرخی `Waiting guests` | انتظار والے مہمان۔ کوئی نہ ہو تو `Nobody is waiting.` |
| سطر `<نام>, waiting, with camera.` یا `<نام>, waiting, audio-only.` ساتھ `Nothing of theirs is in your stream yet.` | انتظار والے کی معلومات۔ نام پہچان کر ہی داخل کریں۔ |
| `Admit <نام>` | مہمان داخل؛ اس کی آواز پروگرام میں جانے لگتی ہے۔ حد پوری ہو تو وجہ بولی جاتی ہے: `Guest limit reached: <عدد> admitted. Remove someone first, or raise the limit in guest settings (maximum 4).` کیمرا حد پوری ہو تو `Camera guest limit reached: 2 cameras at once keeps the phone and usage safe. This guest can join audio-only.` |
| `Remove <نام>` (انتظار والے کے لیے) | انتظار سے نکالنا؛ وہ پروگرام میں شامل نہیں ہوگا۔ |
| سرخی `Admitted guests, in your stream` | داخل مہمان۔ کوئی نہ ہو تو `No guests admitted yet.` |
| سطر `<نام>, admitted, camera on.` یا `audio-only.`، بند ہو تو `, muted by you`، اور `, level <عدد> percent.` | مہمان کی حالت اور آواز کی سطح۔ |
| `<نام> volume in stream: <عدد> percent` + Decrease/Increase | 0–150، قدم 10۔ ناظر کو اس مہمان کی آواز کتنی جائے۔ دھیمی آواز 110–130، تیز 70–90۔ |
| `<نام> muted: on/off. Tap to change` | آن پر `<نام> muted. Viewers no longer hear them.` آف پر `<نام> unmuted.` شور کرنے والے کو فوراً بند کریں۔ |
| `Add <نام> camera to on-air scene` | صرف کیمرا والے داخل مہمان پر۔ اس کا کیمرا on-air منظر میں نیچے کی قطار میں شامل ہو جاتا ہے (ہر مہمان 24×24 فیصد، نیچے نام کی پٹی کے ساتھ) اور بولا جاتا ہے: `<نام> camera added to the on-air scene with a name banner. Arrange it in Sources.` جگہ/سائز بعد میں `Sources` سے عددوں سے بدلیں۔ کیمرا شامل کیے بغیر مہمان صرف آواز میں رہتا ہے۔ |
| `Remove <نام>` (داخل مہمان کے لیے) | سوال `Remove <نام> from the stream?` کے بعد مہمان پروگرام سے نکل جاتا ہے۔ |
| `Guest volume in my ear, monitor: <عدد> percent` + Decrease/Increase | اپنے کان کی آواز (اوپر جیسا)۔ |
| اشارہ: `Echo warning: if guests play from your speaker, your microphone may send their voices back. Headphones stop this.` | اسپیکر پر مہمان سنیں گے تو مائیک ان کی آواز واپس بھیجے گا؛ ہیڈفون لگائیں۔ |
| `Close guest session` | سوال: `Close the guest session? All guests are removed. Your stream itself continues.` تصدیق پر سب مہمان نکل جاتے ہیں، آپ کا پروگرام چلتا رہتا ہے۔ |

**ایک مہمان، کئی منظر (reusable guest source):** داخل مہمان ایک ہی زندہ کنکشن رہتا ہے۔ اس کا کیمرا کئی مناظر میں source بن سکتا ہے: مثلاً Talk منظر میں میزبان کے ساتھ چھوٹا، اور Guest منظر میں full screen۔ ہر منظر میں جگہ اور سائز الگ محفوظ رہتے ہیں۔ طریقہ: جس منظر میں چاہیے اس کے `Sources` کھولیں؛ داخل کیمرا مہمان کے لیے `Add <نام> camera to this scene, small` یا `Add <نام> camera to this scene, full screen` دبائیں۔ آڈیو مہمان کے لیے `Add <نام> name banner to this scene` ہے۔ پھر اس source کی position/size عددوں سے اسی منظر کے حساب سے بدلیں۔ منظر بدلنے سے مہمان disconnect نہیں ہوتا اور دوبارہ دعوت نہیں بھیجنی پڑتی؛ صرف دکھائی دینے والی تصویر اس منظر کی جگہ/سائز پر آ جاتی ہے۔ مہمان کی آواز کا `<نام> volume in stream` اور `<نام> muted` `Audio mixer` میں `Guests in your stream` کے نیچے ہے اور ہر منظر میں ایک جیسا لاگو ہوتا ہے؛ کیمرے کی جگہ/سائز منظر کے حساب سے الگ ہے۔

**مہمانوں کی ترتیب (layout):** پہلا کیمرا مہمان نیچے بائیں (X 2، Y 62، 24×24)، دوسرا اس کے ساتھ (X 28)، اسی طرح آگے؛ ہر ایک کے نیچے نام پٹی (Y 87، اونچائی 7)۔ اپنے کیمرے کو اوپر/درمیان رکھیں تاکہ مہمانوں کی قطار سے نہ ٹکرائے۔ آڈیو مہمان کی کوئی تصویر نہیں ہوتی؛ چاہیں تو اس کے نام کا `Text` ذریعہ خود بنا لیں۔

### خرچ، مشترکہ 1000 GB اور حفاظت

- مہمانوں کا نظام اسی مشترکہ مفت الاؤنس سے چلتا ہے جو Live Voice Room بھی استعمال کرتا ہے: مہینے کے پہلے **1000 گیگا بائٹ مشترکہ** ہیں، ہر فیچر کے الگ نہیں۔ Voice Room اور مہمان دونوں کا خرچ اسی میں سے کٹتا ہے۔
- آڈیو مہمان کا خرچ بہت کم ہے (ایک گھنٹے میں چند میگا بائٹ کے درجے کا اندازہ اسکرین پر بولا جاتا ہے)۔ کیمرا مہمان کئی گنا زیادہ کھاتا ہے، خاص کر 720p پر۔ اس لیے ڈیفالٹ آڈیو پہلے ہے اور کیمرا حد 2 ہے۔
- `Hard usage guard...` ڈیفالٹ 800 گیگا بائٹ پر نئی مہمان نشستیں روک دیتا ہے، یعنی 1000 کی حد سے پہلے حفاظت۔ حد پر آپ کا اپنا پروگرام اور Voice Room چلتے رہتے ہیں؛ صرف نئی مہمان نشست نہیں کھلتی۔
- اسکرین پر آنے والے عدد اندازے ہیں؛ اصل بلنگ ایپ سے نہیں پڑھی جا سکتی۔ اصل حفاظت یہی guard ہے۔ اسے 950 سے اوپر نہیں رکھا جا سکتا اور 100 سے نیچے بھی نہیں۔
- تجویز: guard 800 ہی رکھیں، مہمان آڈیو رکھیں، کیمرا صرف خاص پروگرام میں 360p پر کھولیں۔

---

## باب 11: لائیو سے پہلے جانچ، صحت، ریکارڈنگ اور تصویر

### `Pre-live checklist`

یہ اسکرین اوپر سے نیچے ساری تیاری بولتی ہے۔ ہر سطر سوائپ کر کے سنیں؛ جہاں `not ready` آئے پہلے وہ درست کریں۔

| سطر کی شکل | مطلب |
|---|---|
| `Scene: ready, <نام>` یا `Scene: not ready, no scene` | on-air منظر تیار ہے یا نہیں۔ |
| `<نام>: not ready, no file chosen.` | تصویر/ویڈیو/آڈیو ذریعے کی فائل نہیں چنی گئی۔ `Sources` میں جا کر `Choose file` سے دیں یا ذریعہ چھپا دیں۔ |
| `Camera permission: ready` / `not ready` | کیمرا اجازت۔ |
| `Screen capture permission: ready, or not needed` / `not ready, Android will ask when you go live` | اسکرین اجازت؛ نہ ہو تو لائیو پر Android مانگے گا۔ |
| `Microphone: ready, currently open.` / `..., currently muted.` / `Microphone: not ready, permission needed, ...` | مائیک اجازت اور اس کی موجودہ حالت۔ mute ہو اور آپ بولنے والے ہوں تو پہلے کھولیں یا `Hold to talk` کا منصوبہ رکھیں۔ |
| `<نام>: ready.` / `<نام>: switched off.` / اسٹریم کی والی کے لیے `<نام>: not ready, server address or stream key missing.` / جڑے YouTube کے لیے `<نام>: not ready, connect the YouTube channel and write a stream title.` عنوان ہو تو ساتھ `. Title: <عنوان>` | ہر destination کی حالت۔ جڑی ہوئی تیار destination کے ساتھ یہ بھی بولا جاتا ہے کہ BCW آپ کا YouTube لائیو خود بنائے گا۔ |
| `Destinations: not ready, none added.` | کوئی جگہ شامل ہی نہیں۔ |
| `Phone load: ready.` یا بھاری منظر/بیٹری کی وارننگ | فون پر بوجھ کا اندازہ۔ وارننگ آئے تو ویڈیو کم کریں، معیار گھٹائیں یا چارج لگائیں۔ |
| `Needs about <عدد> megabits per second upload...` | تیار جگہوں کے حساب سے درکار اپ لوڈ، ساتھ یہ رہنمائی کہ 720p کے لیے تقریباً 4–6 اور 1080p کے لیے 8–12 میگا بٹ محفوظ ہے۔ |
| `Ready to go live on <عدد> destination.` / `destinations.` یا `Not ready to go live yet.` | آخری فیصلہ۔ |
| `Go live` | یہیں سے بھی لائیو شروع ہو سکتا ہے (لائیو نہ ہوں تو)۔ |

### `Stream health`

اوپر ایک سطر پوری صحت بولتی ہے، مثلاً: `Live for 600 seconds. Recording for 120 seconds. Picture 30 frames per second, about 2500 kilobits per second video. Microphone level 60 percent, master level 55 percent. Battery 70 percent, charging. Phone temperature normal. <جگہ>: live now, sent <عدد> kilobytes.`

- `Not live.` ہو تو پروگرام نہیں جا رہا۔ فریم ریٹ اور kilobits گر رہے ہوں تو نیٹ/فون دباؤ میں ہے۔
- `<عدد> frames dropped to keep up with the network.` آئے تو نیٹ اپ لوڈ پورا نہیں کر پا رہا؛ معیار یا destinations کم کریں۔
- ہر جگہ کی حالت الگ آتی ہے: `connecting`، لائیو حالت اور بھیجے گئے kilobytes، یا غلطی کی وجہ۔
- بیٹری، چارجنگ، فون کا درجہ حرارت اور بیٹری بچت کا نوٹ بھی اسی سطر میں آتا ہے۔ درجہ حرارت کی شکلیں: `Phone temperature normal.`، `Phone slightly warm.`، `Phone warm; quality may step down to protect the battery.`، `Phone hot; streaming quality is reduced and the phone may slow down.`، `Phone very hot; consider stopping to let it cool.`، اور جہاں فون بتاتا ہی نہ ہو وہاں `Phone temperature not reported.`

| exact label | مطلب |
|---|---|
| `Refresh health now` | تازہ صحت فوراً بولتا ہے۔ |
| اشارہ: `While this screen is open, health updates every 10 seconds. It does not poll in the background.` | یہ اسکرین کھلی ہو تو ہر 10 سیکنڈ میں تازہ ہوتا ہے؛ پس منظر میں کوئی پولنگ نہیں۔ |

### ریکارڈنگ

- `Start recording` سے ریکارڈنگ شروع، `Stop recording` سے بند اور محفوظ۔ لائیو اور ریکارڈنگ ساتھ بھی چل سکتی ہیں اور الگ الگ بھی؛ ایک روکنے سے دوسری نہیں رکتی۔
- فائل کا نام اس شکل میں ہوتا ہے: `BCW Live <تاریخ-وقت>.mp4` اور Android 10 یا اوپر پر Movies کے اندر `BCW Live Studio` فولڈر میں جاتی ہے؛ پرانے Android پر ایپ کے Movies فولڈر میں۔ شروع/بند پر نام بولا جاتا ہے: `Recording started: <نام>` / `Recording saved: <نام>`۔
- ریکارڈنگ میں وہی مشترکہ تصویر اور ملی آواز جاتی ہے جو ناظر دیکھتا ہے۔ لمبی ریکارڈنگ سے پہلے فون میں جگہ دیکھ لیں؛ جگہ ختم ہو تو ریکارڈنگ رک سکتی ہے۔
- پہلے سے ریکارڈنگ چل رہی ہو تو دوبارہ شروع کرنے پر `Already recording.` آتا ہے۔

### Snapshot تصویر

- `Take snapshot picture` اسی لمحے کی مشترکہ تصویر محفوظ کرتا ہے۔ نام: `BCW Live snapshot <تاریخ-وقت>.jpg`، جگہ Pictures کے اندر `BCW Live Studio` فولڈر (پرانے Android پر ایپ کے Pictures فولڈر میں)۔ کامیابی: `Snapshot saved: <نام> in Pictures, BCW Live Studio.` ناکامی: `Snapshot could not be saved: <وجہ>`۔
- یہ تھمب نیل یا اعلان کی تصویر کے لیے مفید ہے۔ ناظر کو کچھ نہیں جاتا۔

---

## باب 12: بیٹری، گرمی اور فون کا بوجھ

لائیو اسٹریمنگ فون کا سب سے بھاری کام ہے: کیمرا، انکوڈنگ، نیٹ اور اسکرین سب ساتھ چلتے ہیں۔ بیٹری تیزی سے گرے گی اور فون گرم ہوگا؛ یہ معمول ہے، مگر حفاظت کے درجے بنے ہوئے ہیں۔

### خودکار بیٹری بچت کے درجے (`Battery saver while live...` آن ہو تو)

چلتے لائیو/ریکارڈنگ کے دوران ہر چند سیکنڈ میں گرمی اور بیٹری دیکھی جاتی ہے۔ درجہ بدلنے پر فوراً بتایا جاتا ہے:

1. **درجہ 1** (فون ہلکا گرم، یا بیٹری 30 فیصد سے نیچے اور چارج نہ ہو رہا ہو): پیش منظر سست۔ اعلان: `Battery saver: preview slowed because the phone is slightly warm. Stream quality unchanged.` یا `...because battery is getting low...` ناظر کی کوالٹی نہیں بدلتی۔
2. **درجہ 2** (فون گرم، یا بیٹری 15 فیصد سے نیچے): پیش منظر مزید سست اور منظر کا Fade بند۔ اعلان: `Battery saver: preview slowed and scene fade turned off because the phone is warm. Stream quality unchanged.`
3. **درجہ 3** (فون گرم/بہت گرم): اسٹریم bitrate گھٹا کر تقریباً 70 فیصد کر دیا جاتا ہے (کم از کم 600 کلو بٹ)۔ اعلان: `Battery saver: stream bitrate lowered to <عدد> kilobits because the phone is hot. Consider stopping to let the phone cool.`
4. ٹھنڈا ہونے پر سب واپس: `Phone cooled down. Full quality restored.`

بیٹری بچت آف ہو تو یہ درجے نہیں لگیں گے اور فون زیادہ گرم ہو سکتا ہے؛ آف کرنا تجویز نہیں۔

### بیٹری بچانے کی عملی باتیں

- چارجر لگا کر لائیو کریں، مگر فون گرم ہو تو چارجر بھی گرمی بڑھاتا ہے؛ ہوا دار جگہ رکھیں، دھوپ اور بند جیب/کپڑے سے بچائیں، کور اتارنے سے بھی مدد ملتی ہے۔
- `Show preview picture` آف رکھیں (اسکرین ریڈر کے لیے پیش منظر ضروری نہیں)۔
- `Quality profile` میں `Light, battery and data saver` یا `Balanced, 720p` رکھیں؛ 1080p اور 60 fps سب سے زیادہ کھاتے ہیں۔
- ایک وقت میں ایک ہی ویڈیو چلائیں؛ دو ویڈیو پر ایپ خود وارننگ دیتی ہے: `Warning: <عدد> videos playing at once is heavy for a phone. The stream may stutter and the battery will drain fast.`
- کیمرا ٹارچ صرف ضرورت پر؛ مہمان آڈیو رکھیں؛ destinations کم رکھیں (ہر جگہ الگ اپ لوڈ)۔
- پروگرام سے پہلے بیٹری کم از کم 50 فیصد رکھیں۔ بیٹری 20 فیصد سے نیچے اور چارج نہ ہو رہا ہو تو ایپ پہلے ہی وارننگ دیتی ہے۔
- `Phone very hot; consider stopping to let it cool.` آئے تو پروگرام روک کر فون ٹھنڈا ہونے دیں؛ زبردستی جاری رکھنے سے فون خود بند یا ایپ بند ہو سکتی ہے۔

### بھاری منظر کی وارننگ

کیمرا + اسکرین + ویڈیو + کئی destinations + بڑا سائز مل کر بھاری ہو جائیں تو مرکزی اسکرین اور checklist میں وارننگ آتی ہے کہ منظر بھاری ہے اور گرم ہونے پر کوالٹی درجہ بہ درجہ گھٹے گی۔ حل: ذرائع کم کریں، ویڈیو ایک رکھیں، معیار گھٹائیں، destinations کم کریں۔

---

## باب 13: ڈیفالٹ اقدار اور تجویز کردہ ترتیب ایک نظر میں

| چیز | ڈیفالٹ | تجویز |
|---|---|---|
| `Quality profile` | `Auto, from this phone` | یہی، یا کمزور نیٹ پر `Light, battery and data saver` |
| `Canvas shape` | `Landscape, wide` | YouTube/Facebook کے لیے یہی؛ TikTok کے لیے `Portrait, tall` |
| آؤٹ پٹ | 1280×720، 30 fps، ویڈیو 2500، آڈیو 128 کلو بٹ | عام پروگرام کے لیے یہی |
| `Keyframe every` | 2 سیکنڈ | 2 ہی رکھیں |
| مائیک | کھلا، آواز 100 فیصد | سطح 50–85 فیصد دیکھ کر درست کریں |
| `Master volume` | 100 فیصد | 100 |
| Ducking (Music/Video/Background) | ہر target آن، host+guest+Hold trigger، level 25 فیصد، fade down 150، fade up 600 ملی سیکنڈ | آن، level 15–30 |
| `Music level during hold to talk` | 15 فیصد | 10–20 |
| `Reader mute` | **آف** | ہیڈفون ہوں تو آف؛ بغیر ہیڈفون سوائپ کرنا ہو تو آن |
| `No reader muting while headphones are in use` | آن | آن |
| `Ask before going live` | آن | آن |
| `Show preview picture` | آن | اسکرین ریڈر کے لیے آف کر کے بیٹری بچائیں |
| `Battery saver while live...` | آن | آن |
| منظر تبدیلی | `Cut, instant`، Fade 500 ملی سیکنڈ | Cut سادہ اور محفوظ |
| ذریعہ | دکھایا ہوا، lock آف، opacity 100، crop 0، rotation 0، mirror آف، آواز 80 | تیار ترتیب lock کر دیں |
| متن | حرف سفید، پس منظر نیم شفاف کالا، سائز 6 | کنارے سے 3 فیصد اندر |
| ٹکر رفتار / الٹی گنتی | 5 / 300 سیکنڈ | 3–5 / پروگرام کے حساب سے |
| نئی اسٹریم کی destination | آن، مگر کی کے بغیر not ready | کی لکھ کر Save، پھر Test connection |
| نئی جڑی ہوئی YouTube destination | آن، `Public`، کیٹیگری `Entertainment`، مگر چینل/عنوان کے بغیر not ready | `Connect YouTube channel`، عنوان لکھ کر Save |
| `Privacy, set on the platform page` | `Public` (صرف ریکارڈ) | اصل پرائیویسی پلیٹ فارم پر طے کریں |
| مہمان | زیادہ سے زیادہ 3 (حد 4)، کیمرا آف، cap 360p، monitor 60، `Guests can hear me` آن | آڈیو پہلے؛ کیمرا خاص موقع پر 360p |
| usage guard | 800 گیگا بائٹ | 800 ہی رکھیں |

---

## باب 14: خرابی ہو تو کیا کریں (troubleshooting)

**`Go live` دبانے پر کچھ نہیں ہوتا / اجازت مانگتا ہے**
`Please allow the permission, then tap again.` آئے تو اجازت دے کر دوبارہ دبائیں۔ اسکرین ذریعہ ہو تو Android کی اسکرین اجازت بھی دینی ہوگی۔

**کوئی destination تیار نہیں**
کوئی جگہ آن اور تیار نہیں۔ اسٹریم کی والی جگہ کے لیے سرور پتہ `rtmp://` یا `rtmps://` سے شروع ہو، کی لکھی ہو، `Save destination` دبایا ہو، اور `Use for next stream` آن ہو۔ جڑی ہوئی YouTube جگہ کے لیے چینل جڑا ہو، عنوان لکھا ہو، Save ہوا ہو اور `Use for next stream` آن ہو۔

**`Test connection, does not go live` ناکام**
سرور پتہ غلط ہے، نیٹ بند ہے، یا پلیٹ فارم نے پتہ بدل دیا ہے۔ پلیٹ فارم کے صفحے سے تازہ پتہ لے کر لکھیں، Save کریں، دوبارہ آزمائیں۔ یاد رہے کامیاب test بھی کی کی جانچ نہیں کرتا؛ کی غلط ہو تو لائیو پر جگہ ناکام ہوگی اور صحت میں وجہ آئے گی۔

**ایک جگہ لائیو نہیں ہوئی، باقی چل رہی ہیں**
`Stream health` میں اس جگہ کی وجہ پڑھیں۔ عام وجوہات: کی غلط/بدلی ہوئی، پلیٹ فارم پر پروگرام بنایا ہی نہیں، اکاؤنٹ کو لائیو اجازت نہیں (خاص کر TikTok/X)، یا اپ لوڈ کم۔ کی درست کر کے اس جگہ پر `Start this destination now` دبائیں؛ پورا پروگرام روکنے کی ضرورت نہیں۔

**تصویر رک رک کر آتی ہے / frames dropped**
اپ لوڈ کم ہے یا destinations زیادہ ہیں۔ `Quality profile` گھٹائیں (`Light, battery and data saver`)، ایک جگہ بند کریں، ویڈیو ذرائع کم کریں، مضبوط Wi-Fi کے قریب جائیں۔

**ناظر کو آواز نہیں آتی**
مائیک mute چیک کریں (`Microphone: open...`)، `Audio mixer` میں `Master volume` اور `Microphone volume` دیکھیں، ذریعے کا `Muted` اور `Volume` دیکھیں، اور `Hear current levels` سے سطح سنیں۔ موسیقی دوسری ایپ میں چل رہی ہو تو وہ نہیں جائے گی؛ فائل ذریعے کے طور پر شامل کریں۔

**اسکرین ریڈر کی آواز ناظر کو جاتی ہے**
ہیڈفون لگائیں (بہترین حل)، یا `Audio mixer` میں `Reader mute` آن کریں۔ یاد رہے اس لمحے آپ کی آواز بھی کٹے گی، اس لیے بولتے ہوئے سوائپ نہ کریں۔

**گونج (echo) آتی ہے**
مہمان/موسیقی اسپیکر سے نکل کر مائیک میں واپس جا رہی ہے۔ آپ اور مہمان ہیڈفون لگائیں، `Guest volume in my ear, monitor` گھٹائیں۔

**مہمان داخل نہیں ہو رہا**
حد پوری ہو سکتی ہے (ڈیفالٹ 3، زیادہ سے زیادہ 4) یا کیمرا حد 2 پوری ہے؛ وجہ بولی جاتی ہے۔ کسی کو نکالیں، حد بڑھائیں، یا مہمان کو آڈیو آنے کو کہیں۔ دعوت نہ پہنچے تو ممبر کا درست منظور شدہ نام دوبارہ لکھ کر `Send BCW invitation` بھیجیں؛ ممبر notification یا Home کے guest invitation بٹن سے سادہ اسکرین کھولے۔

**مہمان نشست کھلتی ہی نہیں**
usage guard پورا ہو سکتا ہے؛ وجہ بولی جاتی ہے۔ اس صورت میں اپنا پروگرام بغیر مہمان کے چلائیں۔ guard سوچ سمجھ کر ہی بڑھائیں کیونکہ 1000 گیگا بائٹ Voice Room کے ساتھ مشترکہ ہے۔

**کیمرا کالا/خالی آتا ہے**
کیمرا اجازت، ذریعے کا `Shown in scene` آن ہونا، اور opacity 0 نہ ہونا چیک کریں۔ دوسری ایپ کیمرا استعمال کر رہی ہو تو اسے بند کریں۔ `Scene summary, spoken` سے ترتیب سن لیں۔

**متن کنارے سے کٹا دکھتا ہے**
`Safe area warning` آئے تو X/Y بڑھا کر متن اندر لائیں اور چوڑائی گھٹائیں؛ کنارے سے کم از کم 3 فیصد فاصلہ رکھیں۔

**فون بہت گرم / بیٹری تیزی سے گرتی ہے**
باب 12 دیکھیں: معیار گھٹائیں، پیش منظر بند، ٹارچ بند، ویڈیو ایک، destinations کم، ہوا دار جگہ۔ `Phone very hot...` آئے تو روک کر ٹھنڈا کریں۔

**بیک اپ نہیں کھلتا**
`Backup could not be opened. Check the password and file.` پاس ورڈ وہی ہونا چاہیے جو بناتے وقت رکھا تھا؛ پاس ورڈ بھول جائیں تو بیک اپ واپس نہیں کھل سکتا، کوئی پچھلا راستہ نہیں۔

**غلطی سے کچھ حذف/بدل گیا**
اسی اسکرین پر `Undo last change` دبائیں۔ اسکرین چھوڑنے کے بعد Undo نہیں رہتا؛ اسی لیے اہم ترتیب کا بیک اپ بنا کر رکھیں۔

---

## باب 15: حدیں اور غیر آزمودہ باتیں — صاف سچ

- **فون پر مکمل جانچ باقی ہے۔** یہ گائیڈ کوڈ کے کنٹرولز اور لیبلز کے مطابق لکھی گئی ہے، مگر اصل فون پر لائیو، مہمان، ریکارڈنگ اور ہر پلیٹ فارم کی جانچ ابھی مکمل نہیں ہوئی۔ پہلا پروگرام آزمائشی رکھیں، اہم اعلان پہلے پروگرام میں نہ کریں۔
- **عام ممبروں کے لیے ابھی نہیں کھلا۔** Live Studio شروع میں Hidden ہے اور Testers کے لیے Off۔ Connect YouTube اسی Live Studio کے اندر ہے، اس کا الگ Feature Control نہیں۔ Guests بھی Live Studio کے اندر `Guests: invite people into your stream` حصہ ہے اور داخل مہمان منظر میں source/name banner بنتا ہے؛ یہ کوئی الگ منقطع سیکشن نہیں۔ خرچ کی حفاظت کے لیے Guests کا حفاظتی کنٹرول شروع میں بند ہے۔ مالک کے کھولنے سے پہلے عام ممبر Live Studio نہیں دیکھے گا۔
- **صرف YouTube چینل جڑتا ہے، وہ بھی ابھی Testing میں۔** صرف Owner کے شامل کیے test users جڑ سکتے ہیں، کنکشن تقریباً 7 دن بعد ختم ہوتا ہے، اور پورے پروجیکٹ میں 100 test users کی زندگی بھر حد ہے؛ ہٹانے سے جگہ خالی نہیں ہوتی۔ Google منظوری کے بعد یہی بٹن Production میں چلے گا۔ Facebook/Twitch/Kick/TikTok/X کے لیے اکاؤنٹ جوڑنا نہیں ہے؛ وہاں اسٹریم کی اور پلیٹ فارم کا اپنا صفحہ ہے۔ چیٹ پڑھنا/جواب دینا Live Studio کے اندر نہیں ہوتا۔
- **TikTok اور X ہر اکاؤنٹ کو کی نہیں دیتے۔** ان کے صفحے پر server URL اور کی نہ دکھے تو BCW کچھ نہیں کر سکتا۔
- **دوسری ایپس کی آواز الگ نہیں ہو سکتی۔** صرف Live Studio کے اندر شامل فائل/مہمان/مائیک کی آواز ملتی ہے۔
- **فون اسکرین دکھانا خطرناک ہے۔** نوٹیفکیشن اور کھولی گئی ہر چیز ناظر کو دکھتی ہے۔
- **ہر فون لائیو نہیں کر سکتا۔** ہارڈویئر H.264 انکوڈر نہ ہو یا فون بہت کمزور ہو تو اسٹریم نہیں چلے گی یا رکے گی؛ ایپ یہ بات `Settings` میں صاف بولتی ہے۔
- **اپ لوڈ اصل حد ہے۔** ہر destination الگ اپ لوڈ کھاتی ہے۔ کمزور نیٹ پر کئی جگہیں اور 1080p ایک ساتھ نہیں چلیں گے۔
- **مہمانوں کا خرچ اندازہ ہے۔** اصل بلنگ ایپ سے نہیں پڑھی جا سکتی؛ حفاظت hard guard سے ہے، اور 1000 گیگا بائٹ Voice Room سمیت مشترکہ ہے۔
- **مہمان حدیں سخت ہیں:** داخل مہمان زیادہ سے زیادہ 4، کیمرا مہمان زیادہ سے زیادہ 2۔ اس سے زیادہ لوگ چاہییں تو وہ ناظر بن کر دیکھیں، مہمان نہیں بن سکتے۔
- **اسٹریم کی کی حفاظت آپ کی ذمہ داری ہے۔** کی مل جائے تو کوئی بھی آپ کے چینل پر لائیو جا سکتا ہے۔ شک ہو تو پلیٹ فارم پر کی reset کر کے نئی یہاں لکھیں۔
- **بیک اپ پاس ورڈ بھولنے کا کوئی حل نہیں۔** پاس ورڈ محفوظ جگہ لکھ کر رکھیں، فائل کسی کو نہ بھیجیں۔
- **ریکارڈنگ کی جگہ فون میں ہونی چاہیے۔** لمبی ریکارڈنگ جگہ ختم ہونے پر رک سکتی ہے۔
- معیار کی تبدیلی اگلے لائیو/ریکارڈنگ سے لاگو ہوتی ہے؛ چلتے پروگرام میں صرف بیٹری بچت خود کوالٹی گھٹا سکتی ہے۔

---

## آخری چیک لسٹ — ہر پروگرام سے پہلے

1. چارجر/بیٹری، ہیڈفون، مضبوط نیٹ۔
2. منظر منتخب، `Scene summary, spoken` سنا۔
3. مائیک حالت اور `Hear current levels` ٹھیک؛ موسیقی کی سطح اور ducking ٹھیک۔
4. destinations آن اور ready؛ عنوان/پرائیویسی پلیٹ فارم پر طے۔
5. اسکرین دکھانی ہو تو Do Not Disturb آن، نجی چیزیں بند۔
6. مہمان ہوں تو نشست کھلی، کوڈ بھیجا، داخل کرنے کی تیاری، آڈیو پہلے۔
7. `Pre-live checklist` میں سب ready۔
8. `Go live`، تصدیق سن کر آگے بڑھیں، پھر `Stream health` ایک بار دیکھ لیں۔
9. اختتام پر `Stop live`، ریکارڈنگ ہو تو `Stop recording`، مہمان ہوں تو `Close guest session`۔

## ریکارڈنگ کا نیا طریقہ (26 دسمبر 2026)

**Live Studio ایک ہی جگہ اور ریکارڈنگ (26 دسمبر 2026):** BCW Live Studio اب صرف Home پر ہے، Tools کے اندر دوبارہ نہیں۔ پرانا Tools shortcut بھی اسی Home والے Live Studio کو کھولتا ہے۔ Recording and health میں live سے پہلے **Record this live, On/Off. Recording starts when live starts** ہے: آن کرنے سے preview میں کچھ ریکارڈ نہیں ہوتا، ریکارڈنگ بالکل live شروع ہوتے ہی شروع ہوتی ہے۔ Live کے دوران **Start recording from now** اسی لمحے سے شروع کرتا ہے، **Stop recording and save** روک کر محفوظ کرتا ہے، اور Stop live بھی ریکارڈنگ روک کر محفوظ کر دیتا ہے۔ ریکارڈنگ بالکل وہی منظر، sources اور mixer آواز ہے جو دیکھنے والے دیکھتے اور سنتے ہیں؛ کنٹرول اسکرین یا stream سے باہر کی آوازیں ریکارڈ نہیں ہوتیں۔

## تازہ کاری 29 دسمبر 2026 (staged، فون ٹیسٹ باقی)

- **Hide:** live کے دوران Hide کرنے سے stream چلتی رہتی ہے، فون دوسرے کام کے لیے آزاد، notification shade سے واپسی۔ اوپر floating لائن میں صرف ضروری بٹن: Hold، Mute، Screen، Comments، Stop، Open۔ اس کے لیے Android کی floating controls اجازت درکار ہے؛ اجازت نہ ہو تو shade سے کام چلتا ہے۔
- **Show screen:** floating Screen یا Live now سے فون کی اسکرین stream میں آتی ہے؛ Remove کرنے سے منتخب scene واپس آتا ہے۔ اسکرین پر جو کچھ ہے، notifications سمیت، دیکھنے والوں کو دکھے گا۔
- **Stop:** Live now کے اوپر اور More میں سب سے پہلے، تصدیق کے ساتھ؛ floating لائن اور shade میں بھی۔
- **Internal audio:** دوسری ایپس کی آواز stream میں، mic بند ہو تو صرف internal آواز۔ حد: Android 10+، ہر session اجازت، کچھ ایپس اور کالز آواز روکتی ہیں، اسکرین ریڈر عام طور پر نہیں آتا۔
- **Live comments:** connected YouTube اکاؤنٹ کے comments Live now کے اندر اور الگ comments اسکرین میں، پرانے اوپر نئے نیچے؛ phone Back صرف comments بند کرتا ہے، stream نہیں روکتا۔ صرف stream key سے comments نہیں آ سکتے۔
- **Scene summary اور موسیقی:** scene بدلنے پر بولا جاتا ہے کہ اب کیا دکھ رہا ہے، mic، موسیقی اور guest کی حالت۔ پس منظر موسیقی کا monitor آن/آف اور status (چل رہی/رکی، نام، باقی وقت، volume) بولا جاتا ہے۔

---

## آسان سبق: لوگو اور موسیقی کے ساتھ لائیو (کیمرا کے بغیر)

1. `Scenes and sources` میں اپنا منظر کھولیں یا `Add new scene` سے نیا بنائیں اور نام رکھیں، مثلاً BCW۔
2. `Sources` میں پہلے پس منظر رنگ، پھر اپنی لوگو تصویر شامل کریں۔ تصویر والی پرت بعد میں ہوگی تو پس منظر کے اوپر دکھے گی۔
3. موسیقی کی فائل آواز والے ذریعے کے طور پر شامل کریں۔ یہ دکھائی نہیں دے گی، صرف سنائی دے گی۔
4. `Put this scene on air` دبائیں۔ حالت کی سطر سنیں: موجودہ منظر، لوگو، مائیک، موسیقی چل رہی ہے یا رکی ہے، monitor آن ہے یا آف، اور ducking کی عام/بولتے وقت کی آواز۔
5. `Audio mixer` میں `Music normal volume` عام موسیقی کی آواز ہے۔ `Ducking` میں `Music volume while speaking, percent of normal volume` بولتے وقت کی آواز ہے؛ مثلاً عام 100 فیصد اور بولتے وقت 25 فیصد کا مطلب ہے بولتے وقت موسیقی تقریباً 25 فیصد رہ جائے گی۔ یہ عام بولنے پر بھی کام کرتا ہے، صرف Hold to talk پر نہیں۔
6. لائیو کے دوران اوپر مدت، دیکھنے والے، `Stop live`، `Hide Live Studio, keep streaming in the background`، Comments اور `Show phone screen in the stream` مقرر رہتے ہیں۔ درمیان میں comments خود تازہ ہوتے ہیں؛ refresh دبانے کی ضرورت نہیں۔ نیچے `Hold to talk` ہمیشہ مقرر رہتا ہے۔ Comments بند کریں تو درمیان میں scene بدلنے کے کنٹرول واپس آ جاتے ہیں۔ فون کا Back صرف comments بند کرتا ہے، لائیو نہیں روکتا؛ لائیو صرف `Stop live` کی تصدیق سے رکتا ہے۔
7. `Hide Live Studio, keep streaming in the background` سے لائیو اسکرین چھپ جاتی ہے اور اوپر ایک لائن میں ضروری کنٹرول رہتے ہیں؛ باقی فون استعمال ہو سکتا ہے۔ واپس آنے کے لیے اسی لائن/اطلاع سے کھولیں۔
8. Stream key سے comments اور دیکھنے والوں کی تعداد نہیں ملتی؛ اس کے لیے connected YouTube اکاؤنٹ چاہیے۔ یہ بات لائیو اسکرین پر صاف بولی جاتی ہے۔
