// i18n.js - UI strings for English, Urdu, Arabic and Hindi.
// Urdu and Arabic switch the whole page to RTL. Any missing key falls back
// to English, so a half-translated string never breaks a screen.
// Tool names/descriptions live with the tools in tools/registry.js.
// This file holds only strings the public app uses. Extra strings can be
// registered at startup via addStrings().
const STRINGS = {
  en: {
    language:"Language", back:"Back", loading:"Loading, please wait",
    login:"Log in", register:"Register", createAccount:"Create account",
    fullName:"Full name", email:"Email", whatsapp:"WhatsApp number", password:"Password",
    newPassword:"New password", forgotPassword:"Forgot password",
    noAccount:"No account yet? Register", haveAccount:"Already have an account? Log in",
    verifyTitle:"Enter verification code",
    verifyHint:"We sent a code to your email. Enter the code, then tap Verify.",
    code:"Verification code", verify:"Verify", resendCode:"Send a new code",
    waitingTitle:"Waiting for approval",
    waitingHint:"Your email is verified. Your account is waiting for approval. This page checks automatically and will open the app as soon as you are approved.",
    checkingApproval:"Checking approval, please wait",
    approvedNow:"Approved. Opening BCW Tools Pro.",
    blocked:"Your account is blocked. Please contact Blind Communication World.",
    logout:"Log out", sendResetCode:"Send reset code",
    forgotHint:"Enter your email. We will send a code to set a new password.",
    resetTitle:"Set a new password", resetHint:"Enter the code from your email and your new password.",
    setNewPassword:"Set new password",
    tools:"Tools", youtube:"YouTube channel", subscribe:"Subscribe to Blind Communication World",
    latestVideos:"Latest videos", watchOnYoutube:"Watch videos on YouTube",
    account:"Account", loggedInAs:"Logged in as", home:"Home",
    copy:"Copy", copied:"Copied", search:"Search", page:"Page", of:"of",
    previousPage:"Previous page", nextPage:"Next page", goToPage:"Go to page",
    approve:"Approve", block:"Block", unblock:"Unblock",
    save:"Save", delete:"Delete", open:"Open", download:"Download",
    errorGeneric:"Something went wrong. Please try again.",
    passwordHint:"Password must be at least 8 characters long.", yourCity:"Your city (optional)", locationWhy:"Location (optional): if you allow it once, we will know which city our members join from. You can say no and the app will work normally.", shareLocation:"Allow location", noLocation:"Not now", locationShared:"Location shared. Thank you.", locationDeclined:"No problem. The app will work normally.",
    passwordTooShort:"Password must be at least 8 characters long. Please make it longer.",
    networkError:"Could not reach the server. Check your internet and try again.",
  },
  ur: {
    language:"زبان", back:"واپس", loading:"لوڈ ہو رہا ہے، براہ کرم انتظار کریں",
    login:"لاگ اِن", register:"رجسٹر کریں", createAccount:"اکاؤنٹ بنائیں",
    fullName:"پورا نام", email:"ای میل", whatsapp:"واٹس ایپ نمبر", password:"پاس ورڈ",
    newPassword:"نیا پاس ورڈ", forgotPassword:"پاس ورڈ بھول گئے",
    noAccount:"اکاؤنٹ نہیں ہے؟ رجسٹر کریں", haveAccount:"اکاؤنٹ پہلے سے ہے؟ لاگ اِن کریں",
    verifyTitle:"تصدیقی کوڈ لکھیں",
    verifyHint:"ہم نے آپ کی ای میل پر کوڈ بھیجا ہے۔ کوڈ لکھیں، پھر تصدیق کریں دبائیں۔",
    code:"تصدیقی کوڈ", verify:"تصدیق کریں", resendCode:"نیا کوڈ بھیجیں",
    waitingTitle:"منظوری کا انتظار ہے",
    waitingHint:"آپ کی ای میل کی تصدیق ہو گئی ہے۔ آپ کا اکاؤنٹ منظوری کا انتظار کر رہا ہے۔ یہ صفحہ خود چیک کرتا رہے گا اور منظوری ملتے ہی ایپ کھل جائے گی۔",
    checkingApproval:"منظوری چیک ہو رہی ہے، براہ کرم انتظار کریں",
    approvedNow:"منظوری مل گئی۔ BCW Tools Pro کھل رہا ہے۔",
    blocked:"آپ کا اکاؤنٹ بلاک ہے۔ براہ کرم Blind Communication World سے رابطہ کریں۔",
    logout:"لاگ آؤٹ", sendResetCode:"ری سیٹ کوڈ بھیجیں",
    forgotHint:"اپنی ای میل لکھیں۔ ہم نیا پاس ورڈ بنانے کے لیے کوڈ بھیجیں گے۔",
    resetTitle:"نیا پاس ورڈ بنائیں", resetHint:"ای میل سے ملا کوڈ اور نیا پاس ورڈ لکھیں۔",
    setNewPassword:"نیا پاس ورڈ رکھیں",
    tools:"ٹولز", youtube:"یوٹیوب چینل", subscribe:"Blind Communication World کو سبسکرائب کریں",
    latestVideos:"تازہ ویڈیوز", watchOnYoutube:"یوٹیوب پر ویڈیوز دیکھیں",
    account:"اکاؤنٹ", loggedInAs:"لاگ اِن بطور", home:"ہوم",
    copy:"کاپی کریں", copied:"کاپی ہو گیا", search:"تلاش", page:"صفحہ", of:"از",
    previousPage:"پچھلا صفحہ", nextPage:"اگلا صفحہ", goToPage:"صفحے پر جائیں",
    approve:"منظور کریں", block:"بلاک کریں", unblock:"بلاک ختم کریں",
    save:"محفوظ کریں", delete:"حذف کریں", open:"کھولیں", download:"ڈاؤن لوڈ",
    errorGeneric:"کچھ غلط ہو گیا۔ براہ کرم دوبارہ کوشش کریں۔",
    passwordHint:"پاس ورڈ کم از کم 8 حروف کا ہونا چاہیے۔", yourCity:"آپ کا شہر (اختیاری)", locationWhy:"لوکیشن (اختیاری): اگر آپ ایک بار اجازت دیں تو ہمیں پتہ چلے گا ہمارے ممبر کس شہر سے شامل ہوتے ہیں۔ انکار کر دیں تو بھی ایپ معمول سے چلے گی۔", shareLocation:"لوکیشن کی اجازت دیں", noLocation:"ابھی نہیں", locationShared:"لوکیشن مل گئی، شکریہ۔", locationDeclined:"کوئی بات نہیں، ایپ معمول سے چلے گی۔",
    passwordTooShort:"پاس ورڈ کم از کم 8 حروف کا ہونا چاہیے۔ براہ کرم اسے لمبا کریں۔",
    networkError:"سرور تک رسائی نہیں ہوئی۔ انٹرنیٹ چیک کر کے دوبارہ کوشش کریں۔",
  },
  ar: {
    language:"اللغة", back:"رجوع", loading:"جارٍ التحميل، يرجى الانتظار",
    login:"تسجيل الدخول", register:"إنشاء حساب", createAccount:"إنشاء الحساب",
    fullName:"الاسم الكامل", email:"البريد الإلكتروني", whatsapp:"رقم واتساب", password:"كلمة المرور",
    newPassword:"كلمة المرور الجديدة", forgotPassword:"نسيت كلمة المرور",
    noAccount:"ليس لديك حساب؟ سجّل", haveAccount:"لديك حساب؟ سجّل الدخول",
    verifyTitle:"أدخل رمز التحقق",
    verifyHint:"أرسلنا رمزًا إلى بريدك الإلكتروني. أدخل الرمز ثم اضغط تحقق.",
    code:"رمز التحقق", verify:"تحقق", resendCode:"إرسال رمز جديد",
    waitingTitle:"بانتظار الموافقة",
    waitingHint:"تم التحقق من بريدك. حسابك بانتظار الموافقة. ستتحقق هذه الصفحة تلقائيًا وسيفتح التطبيق فور الموافقة.",
    checkingApproval:"جارٍ التحقق من الموافقة، يرجى الانتظار",
    approvedNow:"تمت الموافقة. جارٍ فتح BCW Tools Pro.",
    blocked:"حسابك محظور. يرجى التواصل مع Blind Communication World.",
    logout:"تسجيل الخروج", sendResetCode:"إرسال رمز إعادة التعيين",
    forgotHint:"أدخل بريدك الإلكتروني. سنرسل رمزًا لتعيين كلمة مرور جديدة.",
    resetTitle:"تعيين كلمة مرور جديدة", resetHint:"أدخل الرمز من بريدك وكلمة المرور الجديدة.",
    setNewPassword:"تعيين كلمة المرور الجديدة",
    tools:"الأدوات", youtube:"قناة يوتيوب", subscribe:"اشترك في Blind Communication World",
    latestVideos:"أحدث الفيديوهات", watchOnYoutube:"مشاهدة الفيديوهات على يوتيوب",
    account:"الحساب", loggedInAs:"مسجّل الدخول باسم", home:"الرئيسية",
    copy:"نسخ", copied:"تم النسخ", search:"بحث", page:"صفحة", of:"من",
    previousPage:"الصفحة السابقة", nextPage:"الصفحة التالية", goToPage:"الذهاب إلى صفحة",
    approve:"موافقة", block:"حظر", unblock:"إلغاء الحظر",
    save:"حفظ", delete:"حذف", open:"فتح", download:"تنزيل",
    errorGeneric:"حدث خطأ. يرجى المحاولة مرة أخرى.",
    passwordHint:"يجب أن تكون كلمة المرور 8 أحرف على الأقل.", yourCity:"مدينتك (اختياري)", locationWhy:"الموقع (اختياري): إذا سمحت مرة واحدة سنعرف من أي مدينة ينضم أعضاؤنا. يمكنك الرفض وسيعمل التطبيق بشكل طبيعي.", shareLocation:"السماح بالموقع", noLocation:"ليس الآن", locationShared:"تمت مشاركة الموقع، شكرا.", locationDeclined:"لا مشكلة، سيعمل التطبيق بشكل طبيعي.",
    passwordTooShort:"يجب أن تكون كلمة المرور 8 أحرف على الأقل. يرجى جعلها أطول.",
    networkError:"تعذّر الوصول إلى الخادم. تحقق من الإنترنت وحاول مرة أخرى.",
  },
  hi: {
    language:"भाषा", back:"वापस", loading:"लोड हो रहा है, कृपया प्रतीक्षा करें",
    login:"लॉग इन", register:"रजिस्टर करें", createAccount:"खाता बनाएँ",
    fullName:"पूरा नाम", email:"ईमेल", whatsapp:"WhatsApp नंबर", password:"पासवर्ड",
    newPassword:"नया पासवर्ड", forgotPassword:"पासवर्ड भूल गए",
    noAccount:"खाता नहीं है? रजिस्टर करें", haveAccount:"खाता पहले से है? लॉग इन करें",
    verifyTitle:"सत्यापन कोड लिखें",
    verifyHint:"हमने आपके ईमेल पर कोड भेजा है। कोड लिखें, फिर सत्यापित करें दबाएँ।",
    code:"सत्यापन कोड", verify:"सत्यापित करें", resendCode:"नया कोड भेजें",
    waitingTitle:"मंज़ूरी का इंतज़ार है",
    waitingHint:"आपका ईमेल सत्यापित हो गया है। आपका खाता मंज़ूरी का इंतज़ार कर रहा है। यह पेज खुद जाँच करता रहेगा और मंज़ूरी मिलते ही ऐप खुल जाएगा।",
    checkingApproval:"मंज़ूरी जाँची जा रही है, कृपया प्रतीक्षा करें",
    approvedNow:"मंज़ूरी मिल गई। BCW Tools Pro खुल रहा है।",
    blocked:"आपका खाता ब्लॉक है। कृपया Blind Communication World से संपर्क करें।",
    logout:"लॉग आउट", sendResetCode:"रीसेट कोड भेजें",
    forgotHint:"अपना ईमेल लिखें। हम नया पासवर्ड बनाने के लिए कोड भेजेंगे।",
    resetTitle:"नया पासवर्ड बनाएँ", resetHint:"ईमेल से मिला कोड और नया पासवर्ड लिखें।",
    setNewPassword:"नया पासवर्ड रखें",
    tools:"टूल्स", youtube:"YouTube चैनल", subscribe:"Blind Communication World को सब्सक्राइब करें",
    latestVideos:"ताज़ा वीडियो", watchOnYoutube:"YouTube पर वीडियो देखें",
    account:"खाता", loggedInAs:"लॉग इन", home:"होम",
    copy:"कॉपी करें", copied:"कॉपी हो गया", search:"खोजें", page:"पेज", of:"में से",
    previousPage:"पिछला पेज", nextPage:"अगला पेज", goToPage:"पेज पर जाएँ",
    approve:"मंज़ूर करें", block:"ब्लॉक करें", unblock:"ब्लॉक हटाएँ",
    save:"सहेजें", delete:"हटाएँ", open:"खोलें", download:"डाउनलोड",
    errorGeneric:"कुछ गलत हो गया। कृपया फिर कोशिश करें।",
    passwordHint:"पासवर्ड कम से कम 8 अक्षरों का होना चाहिए।", yourCity:"आपका शहर (वैकल्पिक)", locationWhy:"लोकेशन (वैकल्पिक): अगर आप एक बार अनुमति दें तो हमें पता चलेगा हमारे सदस्य किस शहर से जुड़ते हैं। मना कर दें तो भी ऐप सामान्य चलेगा।", shareLocation:"लोकेशन की अनुमति दें", noLocation:"अभी नहीं", locationShared:"लोकेशन मिल गई, धन्यवाद।", locationDeclined:"कोई बात नहीं, ऐप सामान्य चलेगा।",
    passwordTooShort:"पासवर्ड कम से कम 8 अक्षरों का होना चाहिए। कृपया इसे लंबा करें।",
    networkError:"सर्वर तक नहीं पहुँच सके। इंटरनेट जाँचकर फिर कोशिश करें।",
  },
};

const RTL = new Set(["ur", "ar"]);
let current = localStorage.getItem("bcw_language") || "en";
if (!STRINGS[current]) current = "en";

export function getLanguage() { return current; }
// Register extra strings. Merges per language; existing strings are kept.
export function addStrings(extra) {
  for (const [lang, strings] of Object.entries(extra || {})) {
    STRINGS[lang] = { ...(STRINGS[lang] || {}), ...strings };
  }
}
export function t(key) { return (STRINGS[current] && STRINGS[current][key]) || STRINGS.en[key] || key; }
export function setLanguage(lang) {
  if (!STRINGS[lang]) lang = "en";
  current = lang;
  localStorage.setItem("bcw_language", lang);
  document.documentElement.lang = lang;
  document.documentElement.dir = RTL.has(lang) ? "rtl" : "ltr";
  const sel = document.getElementById("language-select");
  if (sel) { sel.value = lang; }
  const langLabel = document.querySelector(".lang-label");
  if (langLabel) langLabel.textContent = t("language");
}
