// registry.js - the 16 tools, in Home order. Each tool is its own file;
// add a tool by adding one file and one entry here.
// Names/descriptions: en + ur + ar + hi (missing text falls back to English).
import { notepadTool } from "./notepad.js";
import { fileManagerTool } from "./file-manager.js";
import { calculatorTool } from "./calculator.js";
import { audioEditorTool } from "./audio-editor.js";
import { videoEditorTool } from "./video-editor.js";
import { voiceRecorderTool } from "./voice-recorder.js";
import { permissionCentreTool } from "./permission-centre.js";
import { readerTool } from "./reader.js";
import { whatsappLinkTool } from "./whatsapp-link.js";
import { tasbihTool } from "./tasbih.js";
import { converterTool } from "./converter.js";
import { zakatTool } from "./zakat.js";
import { ageTool } from "./age.js";
import { textToolsTool } from "./text-tools.js";
import { passwordGeneratorTool } from "./password-generator.js";
import { stopwatchTool } from "./stopwatch.js";

export const TOOLS = [
  { id: "notepad", render: notepadTool,
    name: { en: "Notepad", ur: "نوٹ پیڈ", ar: "المفكرة", hi: "नोटपैड" },
    desc: { en: "Write and save very large notes", ur: "بہت بڑے نوٹس لکھیں اور محفوظ کریں",
            ar: "اكتب واحفظ ملاحظات كبيرة جدًا", hi: "बहुत बड़े नोट लिखें और सहेजें" } },
  { id: "file-manager", render: fileManagerTool,
    name: { en: "File Manager", ur: "فائل مینیجر", ar: "مدير الملفات", hi: "फ़ाइल मैनेजर" },
    desc: { en: "Pick files and open account files", ur: "فائلیں منتخب کریں اور اکاؤنٹ فائلیں کھولیں",
            ar: "اختر الملفات وافتح ملفات الحساب", hi: "फ़ाइलें चुनें और खाता फ़ाइलें खोलें" } },
  { id: "calculator", render: calculatorTool,
    name: { en: "Calculator", ur: "کیلکولیٹر", ar: "الآلة الحاسبة", hi: "कैलकुलेटर" },
    desc: { en: "Labelled calculator with history", ur: "لیبل والا کیلکولیٹر، ہسٹری کے ساتھ",
            ar: "آلة حاسبة مع السجل", hi: "इतिहास के साथ लेबल वाला कैलकुलेटर" } },
  { id: "audio-editor", render: audioEditorTool,
    name: { en: "Audio Editor", ur: "آڈیو ایڈیٹر", ar: "محرر الصوت", hi: "ऑडियो एडिटर" },
    desc: { en: "Trim audio and export WAV", ur: "آڈیو کاٹیں اور WAV بنائیں",
            ar: "قصّ الصوت وتصدير WAV", hi: "ऑडियो काटें और WAV बनाएँ" } },
  { id: "video-editor", render: videoEditorTool,
    name: { en: "Video Editor", ur: "ویڈیو ایڈیٹر", ar: "محرر الفيديو", hi: "वीडियो एडिटर" },
    desc: { en: "Trim video, clips and frames", ur: "ویڈیو کاٹیں، کلپس اور فریم",
            ar: "قصّ الفيديو والمقاطع واللقطات", hi: "वीडियो काटें, क्लिप और फ़्रेम" } },
  { id: "voice-recorder", render: voiceRecorderTool,
    name: { en: "Voice Recorder", ur: "وائس ریکارڈر", ar: "مسجل الصوت", hi: "वॉइस रिकॉर्डर" },
    desc: { en: "Record, play and download voice", ur: "آواز ریکارڈ کریں، سنیں اور ڈاؤن لوڈ کریں",
            ar: "سجّل واستمع ونزّل الصوت", hi: "आवाज़ रिकॉर्ड करें, सुनें और डाउनलोड करें" } },
  { id: "permission-centre", render: permissionCentreTool,
    name: { en: "Permission Centre", ur: "اجازت مرکز", ar: "مركز الأذونات", hi: "अनुमति केंद्र" },
    desc: { en: "See and allow app permissions", ur: "ایپ کی اجازتیں دیکھیں اور دیں",
            ar: "اعرض أذونات التطبيق واسمح بها", hi: "ऐप अनुमतियाँ देखें और दें" } },
  { id: "reader", render: readerTool,
    name: { en: "Reader", ur: "ریڈر", ar: "القارئ", hi: "रीडर" },
    desc: { en: "Read text aloud with voices", ur: "متن آواز میں پڑھیں",
            ar: "اقرأ النص بصوت عالٍ", hi: "पाठ आवाज़ में पढ़ें" } },
  { id: "whatsapp-link", render: whatsappLinkTool,
    name: { en: "WhatsApp Link Maker", ur: "واٹس ایپ لنک میکر", ar: "صانع رابط واتساب", hi: "WhatsApp लिंक मेकर" },
    desc: { en: "Make a wa.me chat link", ur: "wa.me چیٹ لنک بنائیں",
            ar: "اصنع رابط محادثة wa.me", hi: "wa.me चैट लिंक बनाएँ" } },
  { id: "tasbih", render: tasbihTool,
    name: { en: "Tasbih Counter", ur: "تسبیح کاؤنٹر", ar: "عداد التسبيح", hi: "तसबीह काउंटर" },
    desc: { en: "Count with target and vibration", ur: "ہدف اور وائبریشن کے ساتھ گنتی",
            ar: "عدّ مع الهدف والاهتزاز", hi: "लक्ष्य और कंपन के साथ गिनती" } },
  { id: "converter", render: converterTool,
    name: { en: "Unit and Currency Converter", ur: "یونٹ اور کرنسی کنورٹر", ar: "محول الوحدات والعملات", hi: "इकाई और मुद्रा कन्वर्टर" },
    desc: { en: "Length, weight, temperature, currency", ur: "لمبائی، وزن، درجہ حرارت، کرنسی",
            ar: "الطول والوزن والحرارة والعملات", hi: "लंबाई, वज़न, तापमान, मुद्रा" } },
  { id: "zakat", render: zakatTool,
    name: { en: "Zakat and Percent Calculator", ur: "زکوٰۃ اور فیصد کیلکولیٹر", ar: "حاسبة الزكاة والنسبة", hi: "ज़कात और प्रतिशत कैलकुलेटर" },
    desc: { en: "Zakat 2.5 percent and percent sums", ur: "زکوٰۃ ڈھائی فیصد اور فیصد حساب",
            ar: "زكاة 2.5 بالمئة وحساب النسب", hi: "ज़कात 2.5 प्रतिशत और प्रतिशत हिसाब" } },
  { id: "age", render: ageTool,
    name: { en: "Age Calculator", ur: "عمر کیلکولیٹر", ar: "حاسبة العمر", hi: "आयु कैलकुलेटर" },
    desc: { en: "Age and next birthday", ur: "عمر اور اگلی سالگرہ",
            ar: "العمر وعيد الميلاد القادم", hi: "आयु और अगला जन्मदिन" } },
  { id: "text-tools", render: textToolsTool,
    name: { en: "Text Tools", ur: "متن ٹولز", ar: "أدوات النص", hi: "पाठ टूल्स" },
    desc: { en: "Count, case and clean text", ur: "گنتی، کیس اور متن صاف کریں",
            ar: "العدّ والحالة وتنظيف النص", hi: "गिनती, केस और पाठ साफ़ करें" } },
  { id: "password-generator", render: passwordGeneratorTool,
    name: { en: "Password Generator", ur: "پاس ورڈ جنریٹر", ar: "مولّد كلمات المرور", hi: "पासवर्ड जनरेटर" },
    desc: { en: "Strong passwords on this device", ur: "اسی ڈیوائس پر مضبوط پاس ورڈ",
            ar: "كلمات مرور قوية على هذا الجهاز", hi: "इसी डिवाइस पर मज़बूत पासवर्ड" } },
  { id: "stopwatch", render: stopwatchTool,
    name: { en: "Stopwatch", ur: "اسٹاپ واچ", ar: "ساعة الإيقاف", hi: "स्टॉपवॉच" },
    desc: { en: "Timer with laps", ur: "لیپس کے ساتھ ٹائمر",
            ar: "مؤقّت مع اللفات", hi: "लैप के साथ टाइमर" } },
];

export function toolName(tool, lang) { return tool.name[lang] || tool.name.en; }
export function toolDescription(tool, lang) { return tool.desc[lang] || tool.desc.en; }
