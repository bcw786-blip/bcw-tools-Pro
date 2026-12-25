# Connect YouTube channel — Owner کے لیے مکمل اردو سیٹ اپ گائیڈ

یہ گائیڈ صرف BCW کے Owner کے لیے ہے۔ اس میں کوئی پاس ورڈ، token، Android client ID یا اسٹریم کی نہیں لکھی گئی، اور token/پاس ورڈ/اسٹریم کی کبھی chat میں نہیں بھیجنیں۔ Google Cloud پروجیکٹ، رضامندی کی اسکرین (consent screen) اور test users والا کام Owner کے اپنے Google اکاؤنٹ کا کام ہے؛ یہ کسی اور کے اکاؤنٹ سے نہیں ہو سکتا اور BCW Admin Google کی test user فہرست شامل یا حذف نہیں کر سکتا۔

**موجودہ حالت (25 دسمبر 2026):** Google Cloud پروجیکٹ `BCW Tools Pro` بن چکا ہے، YouTube Data API v3 آن ہے، Audience External اور حالت Testing ہے، صرف ایک scope `https://www.googleapis.com/auth/youtube.force-ssl` ہے، صرف ایک test user شامل ہے (100 میں سے 1)، اور Android OAuth client درست package name اور SHA-1 کے ساتھ بن چکا ہے۔ کوئی Web application client، کوئی client secret اور کوئی billing نہیں ہے، اور ان کی ضرورت بھی نہیں۔ باقی صرف یہ ہے: Android client ID Google Cloud Console سے کاپی کر کے BCW Admin کے `YouTube Connect settings` میں خود paste کر کے Save کرنا، mode Testing رکھنا، اور staged اپڈیٹ پر فون جانچ کرنا۔

جو لیبل بیک ٹِک میں انگریزی میں لکھا ہے، اسکرین ریڈر بالکل وہی بولتا ہے۔ Google Cloud Console کے لیبل Google کبھی کبھی بدل دیتا ہے؛ اگر کوئی لیبل بالکل نہ ملے تو اسی معنی والا قریبی لیبل دیکھیں، اندازے سے کوئی اور ترتیب نہ بدل دیں۔

## پہلے سچی بات سمجھ لیں

- BCW میں بٹن کا نام `Connect YouTube channel` ہے۔ یہی بٹن ابھی Google **Testing** میں چلے گا اور Google منظوری کے بعد یہی بٹن **Production** میں چلے گا۔ بٹن بدلنے یا ایپ دوبارہ بنانے کی ضرورت نہیں۔
- Testing میں صرف وہ لوگ جڑ سکتے ہیں جنہیں آپ خود Google Cloud Console میں test user شامل کریں گے۔
- Testing میں کنکشن رضامندی کے تقریباً **7 دن** بعد ختم ہو جاتا ہے۔ پھر BCW میں `Reconnect YouTube channel` دبا کر دوبارہ اجازت دینی ہوگی۔
- پورے Google پروجیکٹ کی پوری زندگی میں زیادہ سے زیادہ **100 test users** ہو سکتے ہیں۔ کسی test user کو ہٹانے سے جگہ خالی **نہیں** ہوتی۔ اس لیے ہر نیا نام سوچ کر شامل کریں؛ جانچ کے لیے صرف واقعی ضروری لوگ رکھیں۔
- Live Studio ابھی عام ممبروں کے لیے Hidden ہے اور Testers کے لیے Off ہے۔ Connect YouTube channel بھی اسی کے پیچھے ہے۔ عام ممبر اسے نہیں دیکھے گا جب تک آپ خود نہ کھولیں۔ BCW کے اندر کوئی الگ منتخب ممبر فہرست نہیں بنانی: جب آپ Live Studio عام ممبروں کے لیے کھولیں گے تو سب کو Connect بٹن دکھے گا، صرف Google test فہرست والی Gmail جڑے گی، باقی کو صاف پیغام ملے گا اور وہ اسٹریم کی والا راستہ استعمال کر سکیں گے۔
- اسٹریم کی والی YouTube destination fallback کے طور پر موجود رہتی ہے۔ جڑا چینل نہ چلے تو وہ راستہ ختم نہیں ہوتا۔
- کوئی Web client، client secret یا billing نہیں چاہیے۔ Google Android ایپ کو package name اور signing certificate سے پہچانتا ہے۔ فون پر کوئی token محفوظ نہیں ہوتا۔ ہر ممبر کی مختصر مدت والی Google اجازت BCW سرور پر خفیہ (encrypted) محفوظ ہوتی ہے، اسی BCW اکاؤنٹ سے بندھی ہوتی ہے، تقریباً ایک گھنٹے میں ختم ہو جاتی ہے، اور اجازت برقرار ہو تو فون اگلی ضرورت پر خاموشی سے تازہ اجازت لے لیتا ہے۔ `Disconnect YouTube channel` اجازت منسوخ کر دیتا ہے۔

## آپ کو پہلے سے کیا چاہیے

1. وہی Google اکاؤنٹ جس سے آپ BCW کے مالک ہیں اور جس کے پاس آپ کا YouTube چینل ہے، یا وہ Brand Account جس کے پاس چینل ہے۔
2. چینل پر YouTube live streaming اہل اور آن ہونا چاہیے۔ اگر چینل لائیو کے لیے اہل نہیں تو Google اجازت کے بعد بھی لائیو بنانے سے روکے گا اور BCW وجہ سادہ الفاظ میں بولے گا۔
3. BCW Admin ایپ میں Owner کے طور پر سائن ان۔ ٹیم Admin کو `YouTube Connect settings` نہیں دکھتا اور وہ اسے کھول بھی نہیں سکتا۔

## مرحلہ 1: BCW Admin سے تین چیزیں کاپی کرنے کے لیے تیار رکھیں

1. BCW Admin کھولیں اور `YouTube Connect settings` دبائیں۔
2. یہاں یہ بٹن ہیں:
   - `Copy Android package name`
   - `Copy signing SHA-1`
   - `Copy YouTube scope`
   - `Open Google Cloud Console`
3. Android package name یہ ہے: `com.blindcommunicationworld.bcwtoolspro`
4. موجودہ BCW Tools Pro APK کی signing SHA-1 یہ ہے: `D3:D4:80:EE:5A:2A:B1:82:0E:3C:41:AF:C7:39:A4:03:C0:94:4D:55`
5. صرف ایک YouTube scope چاہیے: `https://www.googleapis.com/auth/youtube.force-ssl`
6. اگر مستقبل میں Play Store کی signing certificate مختلف ہوئی تو اسی Google پروجیکٹ میں اس نئی SHA-1 کے ساتھ ایک اور Android OAuth client شامل کرنا ہوگا۔ پرانا client حذف کرنے کی ضرورت نہیں۔

## مرحلہ 2: Google Cloud پروجیکٹ بنائیں یا چنیں

1. براؤزر میں یہ مکمل لنک کھولیں: https://console.cloud.google.com/
2. اپنے Owner Google اکاؤنٹ سے سائن ان کریں۔
3. اوپر پروجیکٹ چننے والا حصہ کھولیں اور `New Project` یا `Create project` چنیں۔ اگر BCW کے لیے پہلے سے کوئی پروجیکٹ ہے تو وہی چنیں، نیا نہ بنائیں۔
4. پروجیکٹ کا نام صاف رکھیں، مثلاً `BCW Tools Pro`۔ نام بعد میں رضامندی اسکرین پر دکھنے والے ایپ نام سے الگ ہو سکتا ہے، مگر صاف نام آپ کو خود پہچاننے میں آسانی دے گا۔
5. `Create` دبائیں اور پروجیکٹ بننے کے بعد یہی پروجیکٹ منتخب رکھیں۔ آگے کے ہر مرحلے میں اوپر یہی پروجیکٹ دکھنا چاہیے؛ غلط پروجیکٹ میں ترتیب کرنے سے BCW نہیں جڑے گا۔
6. اگر Google `Personal mode` کی پیشکش کرے تو وہ **نہ** چنیں۔ Personal mode صرف پروجیکٹ بنانے والے اکاؤنٹ کے لیے ہوتا ہے، ایک بار چننے کے بعد واپس External نہیں ہوتا، اور پھر Admin ٹیم یا مستقبل کے ممبر اسی پروجیکٹ سے نہیں جڑ سکیں گے۔ آپ کو عام External راستہ چاہیے۔

## مرحلہ 3: YouTube Data API v3 آن کریں

1. اسی پروجیکٹ میں `APIs & Services` کھولیں، پھر `Library` یا API Library کھولیں۔
2. تلاش میں لکھیں: `YouTube Data API v3`
3. نتیجے میں `YouTube Data API v3` کھولیں۔
4. `Enable` دبائیں۔ اگر `Manage` یا پہلے سے آن ہونے کا پیغام آئے تو یہ مرحلہ ہو چکا ہے۔
5. صرف یہی API چاہیے۔ YouTube Content ID API یا کوئی اور API آن کرنے کی ضرورت نہیں۔

## مرحلہ 4: رضامندی اسکرین اور Audience ترتیب دیں

Google اب اس حصے کو اکثر `Google Auth Platform` کہتا ہے۔ پرانے ناموں میں یہ `OAuth consent screen` بھی آ سکتا ہے۔

1. `Google Auth Platform` کھولیں۔ اگر پہلی بار ترتیب مانگے تو `Get started` یا اسی معنی کا بٹن دبائیں۔
2. ایپ کا نام لکھیں: `BCW Tools Pro`
3. User support email میں وہی ای میل رکھیں جو آپ کے قابو میں ہے اور جس پر Google کی بات چیت آ سکے۔ یہ ای میل رضامندی اسکرین پر دکھ سکتی ہے، اس لیے ذاتی نجی ای میل سوچ کر رکھیں۔
4. Audience میں `External` چنیں۔ `Internal` نہ چنیں، کیونکہ وہ صرف ایک ہی Workspace تنظیم کے لوگوں کے لیے ہوتا ہے۔
5. رابطے کی ای میل میں بھی وہی ای میل رکھیں جسے آپ باقاعدہ دیکھتے ہیں۔ Google کی منظوری والی بات چیت انہی ای میلز پر آئے گی۔
6. شرائط قبول کر کے `Create` یا `Save` دبائیں۔
7. Publishing status یا Audience والی جگہ پر حالت `Testing` رکھیں۔ ابھی `Publish App` نہ دبائیں۔

## مرحلہ 5: صرف ایک scope شامل کریں

1. `Google Auth Platform` میں `Data Access` کھولیں۔ پرانے نام میں یہ `Scopes` یا `Scopes for Google APIs` بھی ہو سکتا ہے۔
2. `Add or remove scopes` یا `Add scope` دبائیں۔
3. تلاش یا خانے میں بالکل یہ scope لکھیں: `https://www.googleapis.com/auth/youtube.force-ssl`
4. صرف اسی ایک scope کو چن کر `Update`، `Add` یا `Save` دبائیں، جو بٹن آئے۔
5. یہ scope شامل **نہ** کریں: `youtube`، `youtube.readonly`، `youtube.upload`، `openid`، `email`، `profile`۔ BCW کو لائیو بنانے، باندھنے، شروع اور ختم کرنے کے لیے اوپر والا ایک scope کافی ہے، اور کم سے کم اجازت ہی محفوظ راستہ ہے۔
6. اگر Google اس scope کی قسم sensitive یا restricted دکھائے تو گھبرائیں نہیں؛ یہ اسی اجازت کی نوعیت ہے۔ اصل درجہ بندی Google Console میں اسی وقت دیکھ کر نوٹ کر لیں، کیونکہ منظوری کے مرحلے میں یہی بات کام آئے گی۔

## مرحلہ 6: Test users خود شامل کریں

1. `Google Auth Platform` میں `Audience` کھولیں۔
2. `Test users` والے حصے میں `Add users` دبائیں۔
3. صرف ان لوگوں کی Gmail لکھیں جنہیں واقعی جانچ کرنی ہے: پہلے صرف اپنی، پھر ضرورت ہو تو Admin ٹیم کی۔ ہر ای میل الگ سطر میں یا جیسا Google مانگے ویسے لکھیں۔
4. `Save` دبائیں۔
5. یاد رکھیں: پورے پروجیکٹ میں زندگی بھر 100 test users کی حد ہے اور ہٹانے سے جگہ خالی نہیں ہوتی۔ کسی کو صرف تجربے کے لیے شامل نہ کریں۔
6. BCW Admin یہ فہرست نہیں بدل سکتا۔ جب بھی نیا test user شامل کرنا ہو، یہی مرحلہ Google Cloud Console میں خود کرنا ہوگا۔

## مرحلہ 7: Android OAuth client بنائیں

یہ client Google کو بتاتا ہے کہ اجازت مانگنے والی Android ایپ واقعی BCW Tools Pro ہے۔

1. `Google Auth Platform` میں `Clients` کھولیں۔ پرانے نام میں یہ `Credentials` بھی ہو سکتا ہے۔
2. `Create client` یا `Create credentials` دبا کر `OAuth client ID` چنیں۔
3. Application type میں `Android` چنیں۔
4. نام صاف رکھیں، مثلاً `BCW Tools Pro Android`
5. Package name میں بالکل یہ لکھیں: `com.blindcommunicationworld.bcwtoolspro`
6. SHA-1 certificate fingerprint میں بالکل یہ لکھیں: `D3:D4:80:EE:5A:2A:B1:82:0E:3C:41:AF:C7:39:A4:03:C0:94:4D:55`
7. `Create` دبائیں۔
8. اس Android client کی ID اگلے مرحلے میں BCW Admin میں خود paste کرنی ہے تاکہ BCW سرور تصدیق کر سکے کہ Google اجازت اسی BCW Android client کو ملی ہے۔ یہ secret نہیں ہے، مگر اسے عوامی جگہوں پر بلا ضرورت نہ لکھیں اور اس گائیڈ میں بھی نہیں لکھا گیا۔

## مرحلہ 8: Web client یا secret نہ بنائیں

BCW کا راستہ Android client-side access ہے۔ اس کے لیے:

- Web application OAuth client **نہ** بنائیں۔
- Client secret **نہ** بنائیں اور نہ کہیں لکھیں۔
- Billing آن کرنے کی ضرورت نہیں۔
- Authorized redirect URI یا JavaScript origin کی ضرورت نہیں۔

Google فون پر اپنے AuthorizationClient صفحے سے اجازت دیتا ہے اور ایپ کو package name اور SHA-1 سے پہچانتا ہے۔

## مرحلہ 9: BCW Admin میں Android client ID اور mode محفوظ کریں

1. Google Cloud Console میں اسی پروجیکٹ کے `Clients` کھولیں اور Android client `BCW Tools Pro Android` کھول کر اس کی client ID کاپی کریں۔ Client ID یہاں گائیڈ میں نہیں لکھی گئی؛ ہمیشہ Google Console سے تازہ کاپی کریں۔
2. BCW Admin کھولیں اور `YouTube Connect settings` دبائیں۔
3. Mode والا بٹن پڑھیں۔ شروع میں یہ بولے گا: `Google mode: Testing. Tap to change to Production`۔ اسے Testing ہی رہنے دیں۔
4. `Android OAuth client ID` خانے میں کاپی کی ہوئی Android client ID خود paste کریں۔ یہ `.apps.googleusercontent.com` پر ختم ہوتی ہے۔
5. `Save` دبائیں۔
6. کامیابی پر BCW بتائے گا کہ YouTube Connect Testing mode میں ترتیب ہو گیا ہے اور کوئی client secret محفوظ نہیں ہوا۔
7. بعد میں صرف mode بدلنا ہو تو client ID والا خانہ ویسا ہی رہنے دیں اور Save کریں؛ محفوظ client ID برقرار رہے گی۔
8. اگر Android client ID بدل دیں تو پہلے سے جڑے لوگوں کو دوبارہ جڑنا پڑ سکتا ہے؛ BCW یہ وارننگ Save پر دے گا۔

## مرحلہ 10: پہلی جانچ خود کریں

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

## عام خرابیاں اور ان کا مطلب

- **BCW کہے Connect YouTube channel کو Owner کی آخری ترتیب چاہیے:** مرحلہ 9 میں Android client ID Save نہیں ہوئی، یا سرور پر خفیہ محفوظ کرنے کی بنیادی ترتیب موجود نہیں۔ پہلے BCW Admin میں Save دوبارہ دیکھیں۔
- **Google کہے ایپ پہچانی نہیں گئی یا developer error:** Android OAuth client میں package name یا SHA-1 غلط ہے، یا غلط Google پروجیکٹ چنا ہوا ہے۔ مرحلہ 2 اور 7 دوبارہ دیکھیں۔
- **Google اجازت سے روکے اور test user کی بات کرے:** جس Gmail سے جڑ رہے ہیں وہ مرحلہ 6 کی فہرست میں نہیں، یا دوسرا Google اکاؤنٹ چن لیا گیا ہے۔
- **تقریباً 7 دن بعد کنکشن ختم:** یہ Testing کی حد ہے، خرابی نہیں۔ `Reconnect YouTube channel` دبائیں۔
- **چینل نہیں ملا:** چنے گئے Google اکاؤنٹ کے پاس YouTube چینل نہیں، یا چینل Brand Account کے پاس ہے اور آپ نے ذاتی اکاؤنٹ چن لیا۔ Reconnect کر کے درست اکاؤنٹ چنیں۔
- **لائیو بنانے سے Google روکے:** چینل live streaming کے لیے اہل/آن نہیں، یا چینل پر کوئی پابندی ہے۔ پہلے YouTube Studio میں چینل کی لائیو اہلیت دیکھیں۔
- **عنوان بہت لمبا:** YouTube عنوان زیادہ سے زیادہ 100 حروف کا ہوتا ہے۔ BCW اصل تعداد بولے گا؛ عنوان چھوٹا کر کے Save کریں۔
- **تفصیل بہت لمبی:** زیادہ سے زیادہ 5000 حروف۔ تفصیل چھوٹی کر کے Save کریں۔

## بعد میں Production اور Google منظوری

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
10. منظوری ملنے کے بعد BCW Admin میں `YouTube Connect settings` کھولیں، mode والے بٹن سے `Production` چنیں اور `Save` دبائیں۔ Android client ID وہی رہے گی؛ کوئی secret نہیں ہے۔
11. پھر جب آپ فیصلہ کریں تو Feature Control سے صرف BCW Live Studio کھولیں؛ Connect YouTube کا الگ کنٹرول نہیں ہے۔ Live Studio public ہوتے ہی یہی `Connect YouTube channel` بٹن سب کو دکھے گا، اور Google test فہرست جڑنے کی حد رہے گی۔ پہلے سے جڑے لوگوں کو دوبارہ جڑنا صرف تب ہوگا جب Google خود مانگے۔
12. منظوری سے پہلے Production میں عام لوگوں کو بلانے سے Google unverified وارننگ دکھا سکتا ہے اور 100 نئے صارفین کی حد لگ سکتی ہے۔ اس لیے پہلے منظوری، پھر عام کھولنا۔

## آخری یاددہانی

- Token، پاس ورڈ اور اسٹریم کی کبھی chat میں نہ بھیجیں۔ Android client ID secret نہیں، مگر اسے عوامی جگہوں پر بلا ضرورت نہ لکھیں۔
- Test user شامل کرنا ہمیشہ Google Cloud Console میں آپ کا اپنا کام رہے گا۔
- Testing میں 7 دن اور 100 کی حد ہمیشہ یاد رکھیں۔
- پہلا لائیو ہمیشہ آزمائشی اور Private یا Unlisted رکھیں۔
- کوئی مرحلہ اٹکے تو اسکرین ریڈر جو exact لیبل بول رہا ہے وہ نوٹ کر لیں؛ اسی لیبل سے اگلا قدم صاف بتایا جا سکے گا۔
