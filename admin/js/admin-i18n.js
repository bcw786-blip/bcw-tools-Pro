// admin-i18n.js - strings used only by the private BCW Admin app.
// Registered into the shared i18n at startup, so none of this wording
// ships in the public BCW Tools Pro bundle.
import { addStrings } from "../../frontend/js/i18n.js";

addStrings({
  en: {
    adminPanel: "BCW Admin", adminLogin: "Admin log in",
    adminEmail: "Admin email", adminPassword: "Admin password",
    adminRecovery: "Admin password recovery", recoveryKey: "Recovery key",
    recoverHint: "Enter your recovery key and a new admin password.",
    setAdminPassword: "Set new admin password",
  },
  ur: {
    adminPanel: "BCW ایڈمن", adminLogin: "ایڈمن لاگ اِن",
    adminEmail: "ایڈمن ای میل", adminPassword: "ایڈمن پاس ورڈ",
    adminRecovery: "ایڈمن پاس ورڈ کی بحالی", recoveryKey: "ریکوری کی",
    recoverHint: "اپنی ریکوری کی اور نیا ایڈمن پاس ورڈ لکھیں۔",
    setAdminPassword: "نیا ایڈمن پاس ورڈ رکھیں",
  },
  ar: {
    adminPanel: "إدارة BCW", adminLogin: "دخول الإدارة",
    adminEmail: "بريد الإدارة", adminPassword: "كلمة مرور الإدارة",
    adminRecovery: "استعادة كلمة مرور الإدارة", recoveryKey: "مفتاح الاستعادة",
    recoverHint: "أدخل مفتاح الاستعادة وكلمة مرور إدارة جديدة.",
    setAdminPassword: "تعيين كلمة مرور إدارة جديدة",
  },
  hi: {
    adminPanel: "BCW एडमिन", adminLogin: "एडमिन लॉग इन",
    adminEmail: "एडमिन ईमेल", adminPassword: "एडमिन पासवर्ड",
    adminRecovery: "एडमिन पासवर्ड रिकवरी", recoveryKey: "रिकवरी की",
    recoverHint: "अपनी रिकवरी की और नया एडमिन पासवर्ड लिखें।",
    setAdminPassword: "नया एडमिन पासवर्ड रखें",
  },
});
