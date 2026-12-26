package __PACKAGE__;

import android.Manifest;
import android.accounts.Account;
import android.accounts.AccountManager;
import android.app.AlarmManager;
import android.app.PendingIntent;
import android.app.role.RoleManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentProviderOperation;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.BlockedNumberContract;
import android.provider.CallLog;
import android.provider.ContactsContract;
import android.provider.MediaStore;
import android.provider.Telephony;
import android.telecom.PhoneAccountHandle;
import android.telecom.TelecomManager;
import android.telecom.VideoProfile;
import android.telephony.PhoneNumberUtils;
import android.telephony.SmsManager;
import android.telephony.SubscriptionInfo;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyManager;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.ScrollView;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * BCW Phone (owner order 2026-12-23): phone dialer, contacts and
 * SIM messages in one fully labelled tool. Recents opens first;
 * bottom tabs Recents, Contacts, Messages, Keypad stay fixed while
 * the middle list scrolls. Country is spoken before the
 * number, except in the Recents and SIM Messages lists
 * where it comes last (owner order 2026-12-25).
 * Call recording is only where the phone permits it, with
 * a speaker + microphone fallback; never root or interception.
 */
public final class BcwPhone {
    private BcwPhone() {}

    public static final String FEATURE = "tool:bcw-phone";
    public static final String HELP_FEATURE = "tool:help-centre";
    // Heavy phone-data work (call log, contacts) never runs on
    // the UI thread (owner phone test 2026-12-24: Call records
    // and dialpad digits froze the screen and TalkBack).
    static final java.util.concurrent.ExecutorService BG =
        java.util.concurrent.Executors.newSingleThreadExecutor();

    // Last loaded phone lists (owner freeze report 2026-12-24):
    // Contacts/Recents/Messages paint from these at once and
    // refresh on BG, instead of querying on the UI thread
    // before the screen can even appear. A refresh that finds
    // the same rows leaves the screen and TalkBack focus alone.
    private static volatile List<Contact> contactsCache;
    private static volatile List<CallRow> recentsCache;
    private static volatile List<SmsThread> threadsCache;

    static void invalidateContactsCache() {
        contactsCache = null;
        nameCache.clear();
        keypadIndex = null;
        keypadIndexAt = 0;
    }
    static void invalidateThreadsCache() { threadsCache = null; }

    // ---------- preferences ----------
    static String pref(Context ctx, String key, String def) {
        String v = ApiClient.pref(ctx, "bcw_phone_" + key);
        return v.isEmpty() ? def : v;
    }
    static void putPref(Context ctx, String key, String value) {
        ApiClient.putPref(ctx, "bcw_phone_" + key, value == null ? "" : value);
    }
    static boolean prefBool(Context ctx, String key, boolean def) {
        String v = ApiClient.pref(ctx, "bcw_phone_" + key);
        if ("1".equals(v)) return true;
        if ("0".equals(v)) return false;
        return def;
    }
    static void putBool(Context ctx, String key, boolean value) {
        putPref(ctx, key, value ? "1" : "0");
    }
    static int prefInt(Context ctx, String key, int def) {
        try { return Integer.parseInt(pref(ctx, key, "" + def)); }
        catch (Exception e) { return def; }
    }

    public static boolean allowed(Context ctx) {
        if (FeatureStates.isOn(ctx, FEATURE)) return true;
        // Safety: if the member already made BCW the default phone
        // or messages app, BCW Phone must keep working for them.
        return isDefaultDialer(ctx) || isDefaultSms(ctx);
    }
    public static boolean isDefaultDialer(Context ctx) {
        try {
            TelecomManager tm = (TelecomManager)
                ctx.getSystemService(Context.TELECOM_SERVICE);
            return tm != null && ctx.getPackageName().equals(
                tm.getDefaultDialerPackage());
        } catch (Exception e) { return false; }
    }
    public static boolean isDefaultSms(Context ctx) {
        try {
            return ctx.getPackageName().equals(
                Telephony.Sms.getDefaultSmsPackage(ctx));
        } catch (Exception e) { return false; }
    }

    // ---------- SIMs ----------
    public static final class Sim {
        public int slot;            // 1-based
        public int subscriptionId;
        public String label;        // carrier / display name
        public PhoneAccountHandle handle;
    }
    private static List<Sim> simCache;
    private static long simCacheAt;
    public static List<Sim> sims(Context ctx) {
        // Cached: slot lookup runs per call-log row and must not
        // re-query Telecom/SubscriptionManager every row.
        if (simCache != null
                && System.currentTimeMillis() - simCacheAt < 60000) {
            return simCache;
        }
        List<Sim> out = new ArrayList<Sim>();
        try {
            SubscriptionManager sm = (SubscriptionManager)
                ctx.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE);
            TelecomManager tm = (TelecomManager)
                ctx.getSystemService(Context.TELECOM_SERVICE);
            List<PhoneAccountHandle> handles = tm == null
                ? new ArrayList<PhoneAccountHandle>()
                : tm.getCallCapablePhoneAccounts();
            if (sm != null && ctx.checkSelfPermission(
                    Manifest.permission.READ_PHONE_STATE)
                    == PackageManager.PERMISSION_GRANTED) {
                List<SubscriptionInfo> subs = sm.getActiveSubscriptionInfoList();
                if (subs != null) {
                    for (SubscriptionInfo info : subs) {
                        Sim s = new Sim();
                        s.slot = info.getSimSlotIndex() + 1;
                        s.subscriptionId = info.getSubscriptionId();
                        CharSequence name = info.getDisplayName();
                        CharSequence carrier = info.getCarrierName();
                        s.label = name != null && name.length() > 0
                            ? name.toString()
                            : (carrier == null ? "" : carrier.toString());
                        for (PhoneAccountHandle h : handles) {
                            if (h.getId() != null && h.getId().contains(
                                    String.valueOf(s.subscriptionId))) {
                                s.handle = h; break;
                            }
                        }
                        out.add(s);
                    }
                }
            }
            if (out.isEmpty()) {
                for (int i = 0; i < handles.size(); i++) {
                    Sim s = new Sim();
                    s.slot = i + 1;
                    s.subscriptionId = -1;
                    s.label = "";
                    s.handle = handles.get(i);
                    out.add(s);
                }
            }
            Collections.sort(out, new Comparator<Sim>() {
                public int compare(Sim a, Sim b) { return a.slot - b.slot; }
            });
        } catch (Exception ignored) {}
        simCache = out;
        simCacheAt = System.currentTimeMillis();
        return out;
    }
    /** SIM slot (1-based) for a call-log PHONE_ACCOUNT_ID, 0 unknown. */
    public static int slotForAccountId(Context ctx, String accountId) {
        if (accountId == null || accountId.isEmpty()) return 0;
        for (Sim s : sims(ctx)) {
            if (s.subscriptionId > 0 && accountId.contains(
                    String.valueOf(s.subscriptionId))) return s.slot;
            if (s.handle != null && accountId.equals(s.handle.getId())) {
                return s.slot;
            }
        }
        return 0;
    }
    public static int slotForHandle(Context ctx, PhoneAccountHandle h) {
        if (h == null) return 0;
        return slotForAccountId(ctx, h.getId());
    }

    // ---------- country before number ----------
    private static final String[][] DIAL_CODES = {
        {"1242","Bahamas"},{"1246","Barbados"},{"1264","Anguilla"},
        {"1268","Antigua and Barbuda"},{"1284","British Virgin Islands"},
        {"1340","US Virgin Islands"},{"1345","Cayman Islands"},
        {"1441","Bermuda"},{"1473","Grenada"},{"1649","Turks and Caicos"},
        {"1664","Montserrat"},{"1670","Northern Mariana Islands"},
        {"1671","Guam"},{"1684","American Samoa"},{"1721","Sint Maarten"},
        {"1758","Saint Lucia"},{"1767","Dominica"},
        {"1784","Saint Vincent and the Grenadines"},{"1787","Puerto Rico"},
        {"1809","Dominican Republic"},{"1829","Dominican Republic"},
        {"1849","Dominican Republic"},{"1868","Trinidad and Tobago"},
        {"1869","Saint Kitts and Nevis"},{"1876","Jamaica"},
        {"1939","Puerto Rico"},{"20","Egypt"},{"211","South Sudan"},
        {"212","Morocco"},{"213","Algeria"},{"216","Tunisia"},
        {"218","Libya"},{"220","Gambia"},{"221","Senegal"},
        {"222","Mauritania"},{"223","Mali"},{"224","Guinea"},
        {"225","Ivory Coast"},{"226","Burkina Faso"},{"227","Niger"},
        {"228","Togo"},{"229","Benin"},{"230","Mauritius"},
        {"231","Liberia"},{"232","Sierra Leone"},{"233","Ghana"},
        {"234","Nigeria"},{"235","Chad"},{"236","Central African Republic"},
        {"237","Cameroon"},{"238","Cape Verde"},{"239","Sao Tome and Principe"},
        {"240","Equatorial Guinea"},{"241","Gabon"},{"242","Congo"},
        {"243","DR Congo"},{"244","Angola"},{"245","Guinea-Bissau"},
        {"246","Diego Garcia"},{"247","Ascension Island"},{"248","Seychelles"},
        {"249","Sudan"},{"250","Rwanda"},{"251","Ethiopia"},
        {"252","Somalia"},{"253","Djibouti"},{"254","Kenya"},
        {"255","Tanzania"},{"256","Uganda"},{"257","Burundi"},
        {"258","Mozambique"},{"259","Zanzibar"},{"260","Zambia"},
        {"261","Madagascar"},{"262","Reunion"},{"263","Zimbabwe"},
        {"264","Namibia"},{"265","Malawi"},{"266","Lesotho"},
        {"267","Botswana"},{"268","Eswatini"},{"269","Comoros"},
        {"27","South Africa"},{"290","Saint Helena"},{"291","Eritrea"},
        {"297","Aruba"},{"298","Faroe Islands"},{"299","Greenland"},
        {"30","Greece"},{"31","Netherlands"},{"32","Belgium"},
        {"33","France"},{"34","Spain"},{"350","Gibraltar"},
        {"351","Portugal"},{"352","Luxembourg"},{"353","Ireland"},
        {"354","Iceland"},{"355","Albania"},{"356","Malta"},
        {"357","Cyprus"},{"358","Finland"},{"359","Bulgaria"},
        {"36","Hungary"},{"370","Lithuania"},{"371","Latvia"},
        {"372","Estonia"},{"373","Moldova"},{"374","Armenia"},
        {"375","Belarus"},{"376","Andorra"},{"377","Monaco"},
        {"378","San Marino"},{"380","Ukraine"},{"381","Serbia"},
        {"382","Montenegro"},{"383","Kosovo"},{"385","Croatia"},
        {"386","Slovenia"},{"387","Bosnia and Herzegovina"},
        {"389","North Macedonia"},{"39","Italy"},{"40","Romania"},
        {"41","Switzerland"},{"420","Czech Republic"},{"421","Slovakia"},
        {"423","Liechtenstein"},{"43","Austria"},{"44","United Kingdom"},
        {"45","Denmark"},{"46","Sweden"},{"47","Norway"},
        {"48","Poland"},{"49","Germany"},{"500","Falkland Islands"},
        {"501","Belize"},{"502","Guatemala"},{"503","El Salvador"},
        {"504","Honduras"},{"505","Nicaragua"},{"506","Costa Rica"},
        {"507","Panama"},{"508","Saint Pierre and Miquelon"},
        {"509","Haiti"},{"51","Peru"},{"52","Mexico"},{"53","Cuba"},
        {"54","Argentina"},{"55","Brazil"},{"56","Chile"},
        {"57","Colombia"},{"58","Venezuela"},{"590","Guadeloupe"},
        {"591","Bolivia"},{"592","Guyana"},{"593","Ecuador"},
        {"594","French Guiana"},{"595","Paraguay"},{"596","Martinique"},
        {"597","Suriname"},{"598","Uruguay"},{"599","Curacao"},
        {"60","Malaysia"},{"61","Australia"},{"62","Indonesia"},
        {"63","Philippines"},{"64","New Zealand"},{"65","Singapore"},
        {"66","Thailand"},{"670","East Timor"},{"672","Norfolk Island"},
        {"673","Brunei"},{"674","Nauru"},{"675","Papua New Guinea"},
        {"676","Tonga"},{"677","Solomon Islands"},{"678","Vanuatu"},
        {"679","Fiji"},{"680","Palau"},{"681","Wallis and Futuna"},
        {"682","Cook Islands"},{"683","Niue"},{"685","Samoa"},
        {"686","Kiribati"},{"687","New Caledonia"},{"688","Tuvalu"},
        {"689","French Polynesia"},{"690","Tokelau"},{"691","Micronesia"},
        {"692","Marshall Islands"},{"7","Russia or Kazakhstan"},
        {"81","Japan"},{"82","South Korea"},{"84","Vietnam"},
        {"850","North Korea"},{"852","Hong Kong"},{"853","Macau"},
        {"855","Cambodia"},{"856","Laos"},{"86","China"},
        {"880","Bangladesh"},{"886","Taiwan"},{"90","Turkey"},
        {"91","India"},{"92","Pakistan"},{"93","Afghanistan"},
        {"94","Sri Lanka"},{"95","Myanmar"},{"960","Maldives"},
        {"961","Lebanon"},{"962","Jordan"},{"963","Syria"},
        {"964","Iraq"},{"965","Kuwait"},{"966","Saudi Arabia"},
        {"967","Yemen"},{"968","Oman"},{"970","Palestine"},
        {"971","United Arab Emirates"},{"972","Israel"},
        {"973","Bahrain"},{"974","Qatar"},{"975","Bhutan"},
        {"976","Mongolia"},{"977","Nepal"},{"98","Iran"},
        {"992","Tajikistan"},{"993","Turkmenistan"},{"994","Azerbaijan"},
        {"995","Georgia"},{"996","Kyrgyzstan"},{"998","Uzbekistan"},
        {"1","United States or Canada"},
    };
    public static String digitsOnly(String number) {
        if (number == null) return "";
        StringBuilder sb = new StringBuilder(number.length());
        for (int i = 0; i < number.length(); i++) {
            char ch = number.charAt(i);
            if (ch >= '0' && ch <= '9') sb.append(ch);
        }
        return sb.toString();
    }
    /** Country name for a number, or "" when it cannot be known. */
    public static String countryOf(Context ctx, String number) {
        if (number == null) return "";
        String n = number.trim();
        String digits = digitsOnly(n);
        if (digits.isEmpty()) return "";
        if (n.startsWith("+") || digits.startsWith("00")) {
            String intl = digits.startsWith("00")
                ? digits.substring(2) : digits;
            String best = ""; int bestLen = 0;
            for (String[] pair : DIAL_CODES) {
                if (intl.startsWith(pair[0])
                        && pair[0].length() > bestLen) {
                    best = pair[1]; bestLen = pair[0].length();
                }
            }
            return best;
        }
        // Local number: the SIM / phone country.
        try {
            TelephonyManager tm = (TelephonyManager)
                ctx.getSystemService(Context.TELEPHONY_SERVICE);
            String iso = tm == null ? "" : tm.getSimCountryIso();
            if (iso == null || iso.isEmpty()) {
                iso = tm == null ? "" : tm.getNetworkCountryIso();
            }
            if (iso != null && !iso.isEmpty()) {
                return new Locale("", iso.toUpperCase(Locale.ROOT))
                    .getDisplayCountry(Locale.ENGLISH);
            }
        } catch (Exception ignored) {}
        return "";
    }
    /** "Pakistan, +92 300 1234567" — country always before number. */
    public static String countryNumber(Context ctx, String number) {
        if (number == null || number.trim().isEmpty()) {
            return "Unknown number";
        }
        String country = countryOf(ctx, number);
        return country.isEmpty() ? number.trim()
            : country + ", " + number.trim();
    }
    /** Saved: name, country, number. Unsaved: country, number.
     *  Incoming call, Contacts, Keypad and detail screens
     *  keep this settled order. */
    public static String identity(Context ctx, String name, String number) {
        if (name != null && !name.trim().isEmpty()
                && !name.trim().equals(number == null ? "" : number.trim())) {
            return name.trim() + ", " + countryNumber(ctx, number);
        }
        return countryNumber(ctx, number);
    }
    /**
     * Recents / SIM Messages lists only (owner order
     * 2026-12-25): name or number first, then the item
     * detail, country at the very end -- fast swiping
     * hears who it is before repeated "Pakistan" on every
     * unsaved number. Applies saved and unsaved alike.
     * detail may be "" (identity alone, country last).
     */
    static String identityCountryLast(Context ctx, String name,
            String number, String detail) {
        StringBuilder sb = new StringBuilder();
        boolean saved = name != null && !name.trim().isEmpty()
            && !name.trim().equals(
                number == null ? "" : number.trim());
        if (saved) sb.append(name.trim()).append(", ");
        sb.append(number == null || number.trim().isEmpty()
            ? "Unknown number" : number.trim());
        if (detail != null && !detail.trim().isEmpty()) {
            sb.append(detail.startsWith(".") || detail.startsWith(",")
                ? detail : ". " + detail);
        }
        String country = countryOf(ctx, number);
        if (!country.isEmpty()) {
            sb.append(". ").append(country);
        }
        return sb.toString();
    }
    private static final java.util.Map<String, String> nameCache =
        Collections.synchronizedMap(
            new java.util.HashMap<String, String>());
    public static String contactNameFor(Context ctx, String number) {
        if (number == null || number.isEmpty()) return "";
        String cached = nameCache.get(number);
        if (cached != null) return cached;
        if (ctx.checkSelfPermission(Manifest.permission.READ_CONTACTS)
                != PackageManager.PERMISSION_GRANTED) return "";
        Cursor c = null;
        try {
            Uri uri = Uri.withAppendedPath(
                ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
                Uri.encode(number));
            c = ctx.getContentResolver().query(uri,
                new String[]{ContactsContract.PhoneLookup.DISPLAY_NAME},
                null, null, null);
            if (c != null && c.moveToFirst()) {
                String name = c.getString(0);
                name = name == null ? "" : name;
                nameCache.put(number, name);
                return name;
            }
        } catch (Exception ignored) {
        } finally { if (c != null) c.close(); }
        // Cache misses too: unsaved numbers were re-queried on
        // every pass (proven dialpad/records freeze cause).
        nameCache.put(number, "");
        return "";
    }

    // ---------- dates / durations ----------
    static String dateTime(long when) {
        return new SimpleDateFormat("d MMM yyyy, h:mm a", Locale.ENGLISH)
            .format(new Date(when));
    }
    static String timeOnly(long when) {
        return new SimpleDateFormat("h:mm a", Locale.ENGLISH)
            .format(new Date(when));
    }
    static String dayLabel(long when) {
        Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(when);
        Calendar today = Calendar.getInstance();
        Calendar yesterday = Calendar.getInstance();
        yesterday.add(Calendar.DAY_OF_YEAR, -1);
        if (sameDay(cal, today)) return "Today";
        if (sameDay(cal, yesterday)) return "Yesterday";
        return new SimpleDateFormat("EEEE, d MMMM yyyy", Locale.ENGLISH)
            .format(new Date(when));
    }
    private static boolean sameDay(Calendar a, Calendar b) {
        return a.get(Calendar.YEAR) == b.get(Calendar.YEAR)
            && a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR);
    }
    public static String durationText(long seconds) {
        if (seconds <= 0) return "0 seconds";
        long h = seconds / 3600, m = (seconds % 3600) / 60, s = seconds % 60;
        StringBuilder sb = new StringBuilder();
        if (h > 0) sb.append(h).append(h == 1 ? " hour " : " hours ");
        if (m > 0) sb.append(m).append(m == 1 ? " minute " : " minutes ");
        if (s > 0 || sb.length() == 0) {
            sb.append(s).append(s == 1 ? " second" : " seconds");
        }
        return sb.toString().trim();
    }
    static String clockText(long seconds) {
        long h = seconds / 3600, m = (seconds % 3600) / 60, s = seconds % 60;
        return h > 0
            ? String.format(Locale.ENGLISH, "%d:%02d:%02d", h, m, s)
            : String.format(Locale.ENGLISH, "%d:%02d", m, s);
    }

    // ---------- placing calls / sending SMS ----------
    public static void placeCall(final MainActivity act, String number,
            final int slot, final boolean video) {
        if (number == null || number.trim().isEmpty()) {
            act.announceCurrent("Write a number first.");
            return;
        }
        final String clean = number.trim();
        act.requestNativePermission(Manifest.permission.CALL_PHONE,
            new Runnable() {
                public void run() {
                    if (!act.hasPermission(Manifest.permission.CALL_PHONE)) {
                        // No permission: hand to the phone dialer.
                        try {
                            act.startActivity(new Intent(Intent.ACTION_DIAL,
                                Uri.parse("tel:" + Uri.encode(clean))));
                        } catch (Exception e) {
                            act.announceCurrent(
                                "Calling is not available on this phone.");
                        }
                        return;
                    }
                    try {
                        TelecomManager tm = (TelecomManager)
                            act.getSystemService(Context.TELECOM_SERVICE);
                        android.os.Bundle extras = new android.os.Bundle();
                        if (video) {
                            extras.putInt(
                                TelecomManager.EXTRA_START_CALL_WITH_VIDEO_STATE,
                                VideoProfile.STATE_BIDIRECTIONAL);
                        }
                        for (Sim s : sims(act)) {
                            if (s.slot == slot && s.handle != null) {
                                extras.putParcelable(
                                    TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE,
                                    s.handle);
                            }
                        }
                        tm.placeCall(Uri.parse("tel:" + Uri.encode(clean)),
                            extras);
                    } catch (Exception e) {
                        try {
                            act.startActivity(new Intent(Intent.ACTION_CALL,
                                Uri.parse("tel:" + Uri.encode(clean))));
                        } catch (Exception e2) {
                            act.announceCurrent("The call could not start.");
                        }
                    }
                }
            });
    }

    /** Send one SIM SMS; returns true when handed to the network. */
    public static boolean sendSms(Context ctx, String number, String body,
            int slot) {
        try {
            SmsManager sms = null;
            if (slot > 0) {
                for (Sim s : sims(ctx)) {
                    if (s.slot == slot && s.subscriptionId > 0) {
                        sms = Build.VERSION.SDK_INT >= 31
                            ? ctx.getSystemService(SmsManager.class)
                                .createForSubscriptionId(s.subscriptionId)
                            : SmsManager.getSmsManagerForSubscriptionId(
                                s.subscriptionId);
                    }
                }
            }
            if (sms == null) {
                sms = Build.VERSION.SDK_INT >= 31
                    ? ctx.getSystemService(SmsManager.class)
                    : SmsManager.getDefault();
            }
            ArrayList<String> parts = sms.divideMessage(body);
            sms.sendMultipartTextMessage(number, null, parts, null, null);
            // Keep a copy in the sent box when Android allows it
            // (only the default messages app may write there).
            try {
                ContentValues values = new ContentValues();
                values.put(Telephony.Sms.ADDRESS, number);
                values.put(Telephony.Sms.BODY, body);
                values.put(Telephony.Sms.DATE, System.currentTimeMillis());
                values.put(Telephony.Sms.READ, 1);
                values.put(Telephony.Sms.TYPE,
                    Telephony.Sms.MESSAGE_TYPE_SENT);
                ctx.getContentResolver().insert(
                    Telephony.Sms.Sent.CONTENT_URI, values);
            } catch (Exception ignored) {}
            invalidateThreadsCache();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean blockNumber(Context ctx, String number) {
        try {
            if (!BlockedNumberContract.canCurrentUserBlockNumbers(ctx)) {
                return false;
            }
            ContentValues values = new ContentValues();
            values.put(BlockedNumberContract.BlockedNumbers.COLUMN_ORIGINAL_NUMBER,
                number);
            ctx.getContentResolver().insert(
                BlockedNumberContract.BlockedNumbers.CONTENT_URI, values);
            return true;
        } catch (Exception e) { return false; }
    }
    public static boolean unblockNumber(Context ctx, String number) {
        try {
            return ctx.getContentResolver().delete(
                BlockedNumberContract.BlockedNumbers.CONTENT_URI,
                BlockedNumberContract.BlockedNumbers.COLUMN_ORIGINAL_NUMBER
                    + "=?", new String[]{number}) > 0;
        } catch (Exception e) { return false; }
    }
    public static boolean isBlocked(Context ctx, String number) {
        try {
            return BlockedNumberContract.isBlocked(ctx, number);
        } catch (Exception e) { return false; }
    }

    // ---------- recordings folder ----------
    /** Visible folder in phone storage: Music/BCW Phone recordings. */
    public static File recordingsDir(Context ctx) {
        File dir = new File(Environment.getExternalStoragePublicDirectory(
            Environment.DIRECTORY_MUSIC), "BCW Phone recordings");
        try { if (!dir.exists()) dir.mkdirs(); } catch (Exception ignored) {}
        if (!dir.isDirectory()) {
            dir = new File(ctx.getExternalFilesDir(
                Environment.DIRECTORY_MUSIC), "BCW Phone recordings");
            try { dir.mkdirs(); } catch (Exception ignored) {}
        }
        return dir;
    }
    public static String recordingFileName(String name, String number) {
        String who = name != null && !name.trim().isEmpty()
            ? name.trim() : (number == null ? "Unknown" : number.trim());
        who = who.replaceAll("[^A-Za-z0-9 +\\-\\u0600-\\u06FF]", "").trim();
        if (who.isEmpty()) who = "Unknown";
        String stamp = new SimpleDateFormat("yyyy-MM-dd HH-mm",
            Locale.ENGLISH).format(new Date());
        return who + " " + stamp + ".m4a";
    }

    // ---------- shell: fixed top bar + bottom tabs ----------
    public static final String TAB_RECENTS = "recents";
    public static final String TAB_CONTACTS = "contacts";
    public static final String TAB_MESSAGES = "messages";
    public static final String TAB_KEYPAD = "keypad";

    public static void open(final MainActivity act, final String tab,
            final String number, final String body) {
        act.navShow(new Ui.Factory() {
            public Ui.Screen create() {
                return shell(act, tab, number, body);
            }
        });
    }
    /** Standalone entry (default dialer / tel / sms / vcf intents). */
    public static Ui.Screen standalone(final MainActivity act, String tab,
            String number, String body) {
        return shell(act, tab, number, body);
    }

    private static Ui.Screen shell(final MainActivity act, String tab,
            String number, String body) {
        if (!allowed(act)) {
            Ui.Screen s = new Ui.Screen(act, "BCW Phone");
            s.line("BCW Phone is coming soon.");
            s.line("ہماری سوچ آپ کا مستقبل۔ BCW Phone جلد آ رہا ہے۔");
            return s;
        }
        String t = tab == null ? TAB_RECENTS : tab;
        if (TAB_CONTACTS.equals(t)) return contactsScreen(act, false, "");
        if (TAB_MESSAGES.equals(t)) {
            if (number != null && !number.isEmpty()) {
                return threadScreen(act, number, body == null ? "" : body);
            }
            return messagesScreen(act, "");
        }
        if (TAB_KEYPAD.equals(t)) {
            return keypadScreen(act, number == null ? "" : number, false);
        }
        return recentsScreen(act, "");
    }

    private static void addTabs(final MainActivity act, Ui.Screen screen,
            String current) {
        LinearLayout bar = new LinearLayout(act);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        String[][] tabs = {
            {TAB_RECENTS, "Recent logs"}, {TAB_CONTACTS, "Contacts"},
            {TAB_MESSAGES, "Messages"}, {TAB_KEYPAD, "Keypad"},
        };
        for (final String[] tab : tabs) {
            boolean selected = tab[0].equals(current);
            Button b = Ui.makeButton(act,
                tab[1] + (selected ? ", selected" : ""), 0,
                new Ui.Action() {
                    public void run() {
                        act.replaceCurrent(shell(act, tab[0], "", ""));
                    }
                });
            b.setText(tab[1]);
            b.setSingleLine(true);
            b.setMaxLines(1);
            b.setTextSize(15);
            b.setPadding(Ui.dp(act, 4), Ui.dp(act, 8),
                Ui.dp(act, 4), Ui.dp(act, 8));
            bar.addView(b, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        }
        screen.bottomBar = bar;
        // navPop, not navBack: navBack would run this onBack
        // again and again. From inside the app this returns to
        // the app; standalone (shortcut/default app) it leaves.
        screen.onBack = new Runnable() {
            public void run() { act.navPop(); }
        };
    }

    private static void topActions(final MainActivity act, Ui.Screen screen,
            boolean favourite, final String searchTab) {
        if (favourite) {
            Button fav = Ui.makeButton(act, "Favourite", 0, new Ui.Action() {
                public void run() {
                    act.replaceCurrent(contactsScreen(act, true, ""));
                }
            });
            fav.setText("Favourite");
            screen.setHeaderMiddle(fav);
        }
        Button search = Ui.makeButton(act, "Search", 0, new Ui.Action() {
            public void run() {
                if (TAB_CONTACTS.equals(searchTab)) {
                    act.replaceCurrent(contactsScreen(act, false, "\u0001"));
                } else if (TAB_MESSAGES.equals(searchTab)) {
                    act.replaceCurrent(messagesScreen(act, "\u0001"));
                } else {
                    act.replaceCurrent(recentsScreen(act, "\u0001"));
                }
            }
        });
        search.setText("Search");
        screen.setHeaderMiddle(search);
        Button more = Ui.makeButton(act, "More options", 0, new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() { return moreScreen(act, searchTab); }
                });
            }
        });
        more.setText("More options");
        screen.setHeaderRight(more);
    }

    private static boolean needPermission(final MainActivity act,
            Ui.Screen screen, final String permission, String why,
            final Ui.Factory rebuild) {
        if (act.hasPermission(permission)) return false;
        screen.line(why);
        screen.button("Allow permission", new Ui.Action() {
            public void run() {
                act.requestNativePermission(permission, new Runnable() {
                    public void run() {
                        act.replaceCurrent(rebuild.create());
                    }
                });
            }
        });
        return true;
    }

    // ---------- Recents ----------
    static final class CallRow {
        long id; String number; String name; int type; long date;
        long duration; int slot; boolean video;
    }
    static List<CallRow> callLog(Context ctx, int limit) {
        return callLog(ctx, limit, true);
    }
    static List<CallRow> callLog(Context ctx, int limit,
            boolean resolveNames) {
        List<CallRow> out = new ArrayList<CallRow>();
        if (ctx.checkSelfPermission(Manifest.permission.READ_CALL_LOG)
                != PackageManager.PERMISSION_GRANTED) return out;
        Cursor c = null;
        try {
            String[] cols = {CallLog.Calls._ID, CallLog.Calls.NUMBER,
                CallLog.Calls.CACHED_NAME, CallLog.Calls.TYPE,
                CallLog.Calls.DATE, CallLog.Calls.DURATION,
                CallLog.Calls.PHONE_ACCOUNT_ID, CallLog.Calls.FEATURES};
            c = ctx.getContentResolver().query(CallLog.Calls.CONTENT_URI,
                cols, null, null, CallLog.Calls.DATE + " DESC");
            while (c != null && c.moveToNext() && out.size() < limit) {
                CallRow r = new CallRow();
                r.id = c.getLong(0);
                r.number = c.getString(1) == null ? "" : c.getString(1);
                r.name = c.getString(2) == null ? "" : c.getString(2);
                r.type = c.getInt(3);
                r.date = c.getLong(4);
                r.duration = c.getLong(5);
                r.slot = slotForAccountId(ctx, c.getString(6));
                r.video = (c.getInt(7) & CallLog.Calls.FEATURES_VIDEO) != 0;
                if (resolveNames && r.name.isEmpty()) {
                    r.name = contactNameFor(ctx, r.number);
                }
                out.add(r);
            }
        } catch (Exception ignored) {
        } finally { if (c != null) c.close(); }
        return out;
    }
    static String callTypeText(int type, boolean video) {
        String base;
        switch (type) {
            case CallLog.Calls.INCOMING_TYPE: base = "Incoming call"; break;
            case CallLog.Calls.OUTGOING_TYPE: base = "Outgoing call"; break;
            case CallLog.Calls.MISSED_TYPE: base = "Missed call"; break;
            case CallLog.Calls.REJECTED_TYPE: base = "Rejected call"; break;
            case CallLog.Calls.BLOCKED_TYPE: base = "Blocked call"; break;
            case CallLog.Calls.VOICEMAIL_TYPE: base = "Voicemail"; break;
            default: base = "Call"; break;
        }
        return video ? base + ", video" : base;
    }
    private static String callRowLabel(Context ctx, CallRow r, int count) {
        // Country last in Recents (owner order 2026-12-25):
        // name/number, type, count, day, time, duration,
        // SIM, then country at the very end.
        StringBuilder detail = new StringBuilder();
        detail.append(callTypeText(r.type, r.video));
        if (count > 1) detail.append(", ").append(count)
            .append(" calls");
        detail.append(", ").append(dayLabel(r.date))
          .append(", ").append(timeOnly(r.date));
        if (r.duration > 0) {
            detail.append(", duration ")
                .append(durationText(r.duration));
        }
        if (r.slot > 0) detail.append(", SIM ").append(r.slot);
        return identityCountryLast(ctx, r.name, r.number,
            detail.toString());
    }


    private static String recentsSignature(List<CallRow> rows) {
        StringBuilder sb = new StringBuilder();
        for (CallRow r : rows) {
            sb.append(r.id).append('|').append(r.number).append('|')
              .append(r.name).append('|').append(r.type).append('|')
              .append(r.date).append('|').append(r.duration)
              .append('|').append(r.slot).append('|')
              .append(r.video ? 1 : 0).append('\n');
        }
        return sb.toString();
    }
    private static void paintRecents(final MainActivity act,
            final Ui.Screen screen, LinearLayout box,
            List<CallRow> rows, final String q,
            final String query) {
        box.removeAllViews();
        // Same person again and again, with nobody in between:
        // one row with the count, never the name repeated.
        List<CallRow> grouped = new ArrayList<CallRow>();
        List<Integer> counts = new ArrayList<Integer>();
        for (CallRow r : rows) {
            if (!q.isEmpty()
                    && !r.name.toLowerCase(Locale.ROOT).contains(q)
                    && !digitsOnly(r.number).contains(digitsOnly(q))) {
                continue;
            }
            int last = grouped.size() - 1;
            if (last >= 0 && sameNumber(grouped.get(last).number, r.number)) {
                counts.set(last, counts.get(last) + 1);
            } else {
                grouped.add(r);
                counts.add(1);
            }
        }
        if (grouped.isEmpty()) {
            TextView line = Ui.lineText(act, q.isEmpty()
                ? "No calls yet."
                : "No calls found for " + query + ".");
            box.addView(line, Ui.matchWrapParams(act, 10));
        }
        for (int i = 0; i < grouped.size(); i++) {
            final CallRow r = grouped.get(i);
            Button rowButton = Ui.compactListItem(act,
                screen.buttonIn(box,
                callRowLabel(act, r, counts.get(i)), 0,
                new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return historyScreen(act, r.number, r.name);
                            }
                        });
                    }
                }));
            // Long press: delete this call only, or clear this
            // person's whole history (owner 2026-12-24).
            rowButton.setOnLongClickListener(
                new View.OnLongClickListener() {
                public boolean onLongClick(View v) {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            Ui.Screen options = new Ui.Screen(act,
                                "Call options");
                            options.line(identity(act, r.name,
                                r.number));
                            options.button("View history",
                                new Ui.Action() {
                                public void run() {
                                    act.replaceCurrent(
                                        historyScreen(act, r.number,
                                            r.name));
                                }
                            });
                            options.button("Delete this call",
                                new Ui.Action() {
                                public void run() {
                                    act.navShow(new Ui.Factory() {
                                        public Ui.Screen create() {
                                            return confirmDeleteCallScreen(
                                                act, r,
                                                new Ui.Factory() {
                                                public Ui.Screen create() {
                                                    return recentsScreen(
                                                        act, query);
                                                }
                                            });
                                        }
                                    });
                                }
                            });
                            options.button(
                                "Clear this person's history",
                                new Ui.Action() {
                                public void run() {
                                    act.navShow(new Ui.Factory() {
                                        public Ui.Screen create() {
                                            return confirmScreen(act,
                                                "Clear this person's "
                                                    + "history?",
                                                "All calls with "
                                                    + identity(act,
                                                        r.name, r.number)
                                                    + " will be removed "
                                                    + "from Recent logs. "
                                                    + "Your total call "
                                                    + "records will not "
                                                    + "change.",
                                                "Clear history",
                                                new Ui.Action() {
                                                public void run() {
                                                    clearPersonHistory(
                                                        act, r.number);
                                                    act.navBack();
                                                    act.replaceCurrent(
                                                        recentsScreen(
                                                            act, query));
                                                    act.announceCurrent(
                                                        "History cleared.");
                                                }
                                            });
                                        }
                                    });
                                }
                            });
                            options.button("Cancel",
                                new Ui.Action() {
                                public void run() { act.navBack(); }
                            });
                            return options;
                        }
                    });
                    return true;
                }
            });
        }
        if (!grouped.isEmpty()) {
            TextView hint = Ui.lineText(act,
                "Hold a call, with TalkBack double tap and "
                + "hold, to delete that call or clear that "
                + "person's history.");
            hint.setTextSize(15);
            hint.setTag("bcw_muted");
            box.addView(hint, Ui.matchWrapParams(act, 4));
        }
    }

    private static Ui.Screen recentsScreen(final MainActivity act,
            final String query) {
        final Ui.Screen screen = new Ui.Screen(act, "BCW Phone");
        preloadKeypadIndex(act);
        topActions(act, screen, false, TAB_RECENTS);
        addTabs(act, screen, TAB_RECENTS);
        screen.subheadingStop("Recent logs").setLayoutParams(
            Ui.matchWrapParams(act, 10));
        if (needPermission(act, screen, Manifest.permission.READ_CALL_LOG,
                "BCW Phone needs the call log permission to show your "
                    + "recent calls.",
                new Ui.Factory() {
                    public Ui.Screen create() {
                        return recentsScreen(act, query);
                    }
                })) {
            return screen;
        }
        final boolean searching = query != null && !query.isEmpty();
        final EditText searchField;
        if (searching) {
            searchField = screen.field("Search recent logs by name or number",
                Ui.INPUT_TEXT);
            if (!"\u0001".equals(query)) searchField.setText(query);
            screen.searchButton(searchField, "Search", new Ui.Action() {
                public void run() {
                    act.replaceCurrent(recentsScreen(act,
                        searchField.getText().toString().trim()));
                }
            });
        } else {
            searchField = null;
        }
        final String q = searching && !"\u0001".equals(query)
            ? query.toLowerCase(Locale.ROOT) : "";
        // Instant shell + cached rows, refresh on BG and fill
        // this same box only if the call log changed (same
        // freeze pattern as Contacts: callLog ran on the UI
        // thread, with a name query per unnamed row).
        final LinearLayout listBox = new LinearLayout(act);
        listBox.setOrientation(LinearLayout.VERTICAL);
        screen.add(listBox, 4);
        final String[] shownSig = {null};
        List<CallRow> cached = recentsCache;
        if (cached != null) {
            paintRecents(act, screen, listBox, cached, q, query);
            shownSig[0] = recentsSignature(cached);
        } else {
            loadingLine(act, listBox, "Loading recent logs, please wait");
        }
        final Context app = act.getApplicationContext();
        BG.execute(new Runnable() {
            public void run() {
                final List<CallRow> fresh = callLog(app, 150);
                recentsCache = fresh;
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (!act.isCurrent(screen)) return;
                        String sig = recentsSignature(fresh);
                        if (sig.equals(shownSig[0])) return;
                        Ui.FocusKey keep =
                            focusKeyInBox(screen, listBox);
                        paintRecents(act, screen, listBox, fresh,
                            q, query);
                        shownSig[0] = sig;
                        if (keep != null) act.restoreFocus(keep);
                    }
                });
            }
        });
        return screen;
    }
    static boolean sameNumber(String a, String b) {
        if (a == null || b == null) return false;
        String da = digitsOnly(a), db = digitsOnly(b);
        if (da.isEmpty() || db.isEmpty()) return a.equals(b);
        if (da.equals(db)) return true;
        String sa = da.length() > 9 ? da.substring(da.length() - 9) : da;
        String sb = db.length() > 9 ? db.substring(db.length() - 9) : db;
        return sa.equals(sb);
    }

    // ---------- per-person history ----------
    // Instant open (owner order 2026-12-26): tapping a name
    // in Recent logs shows this screen at once, online or
    // offline. Nothing here queries the call log or the
    // contacts on the UI thread (that full 2000-row scan,
    // with a contact lookup per unnamed row, was the delay):
    // the shell paints from the name already known and the
    // rows already in recentsCache, then the full call-log
    // scan and the contact-name lookup run on BG and refresh
    // the list below in place, only if something changed,
    // keeping TalkBack focus where it is. Opening history
    // needs no network at all, so the click can never wait
    // on a connection.
    private static List<CallRow> historyRows(List<CallRow> all,
            String number) {
        List<CallRow> rows = new ArrayList<CallRow>();
        if (all != null) {
            for (CallRow r : all) {
                if (sameNumber(r.number, number)) rows.add(r);
            }
        }
        return rows;
    }
    private static void paintHistoryActions(final MainActivity act,
            final Ui.Screen screen, LinearLayout row,
            final String number, final String[] knownName) {
        row.removeAllViews();
        // Unsaved number: Add contact in the same action row,
        // opening BCW's own add-contact screen with the number
        // filled (owner 2026-12-24).
        String[] labels = knownName[0] == null
                || knownName[0].isEmpty()
            ? new String[]{"Voice call", "Video call", "Message",
                "Add contact", "More options"}
            : new String[]{"Voice call", "Video call", "Message",
                "More options"};
        for (final String label : labels) {
            Button b = Ui.makeButton(act, label, 0, new Ui.Action() {
                public void run() {
                    if ("Voice call".equals(label)) {
                        callWithSimChoice(act, number, false);
                    } else if ("Video call".equals(label)) {
                        callWithSimChoice(act, number, true);
                    } else if ("Add contact".equals(label)) {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return contactEditScreen(act, null,
                                    "", number);
                            }
                        });
                    } else if ("Message".equals(label)) {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return threadScreen(act, number, "");
                            }
                        });
                    } else {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return historyMoreScreen(act, number,
                                    knownName[0]);
                            }
                        });
                    }
                }
            });
            b.setText(label);
            row.addView(b, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        }
    }
    private static void paintHistory(final MainActivity act,
            final Ui.Screen screen, LinearLayout box,
            List<CallRow> rows, final String number,
            final String[] knownName) {
        box.removeAllViews();
        if (rows.isEmpty()) {
            TextView line = Ui.lineText(act,
                "No calls with this number yet.");
            box.addView(line, Ui.matchWrapParams(act, 10));
        }
        String lastDay = "";
        for (CallRow r : rows) {
            String day = dayLabel(r.date);
            if (!day.equals(lastDay)) {
                box.addView(Ui.headingText(act, day, 20),
                    Ui.matchWrapParams(act, 26));
                lastDay = day;
            }
            StringBuilder sb = new StringBuilder();
            sb.append(callTypeText(r.type, r.video));
            sb.append(", ").append(timeOnly(r.date));
            if (r.duration > 0) {
                sb.append(", duration ").append(durationText(r.duration));
            }
            if (r.slot > 0) sb.append(", SIM ").append(r.slot);
            final CallRow rowCopy = r;
            Button callButton = Ui.compactListItem(act,
                screen.buttonIn(box, sb.toString(), 0,
                new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return callDetailScreen(act, rowCopy);
                        }
                    });
                }
            }));
            // Stable identity so an in-place refresh returns
            // focus to this same call even when labels repeat.
            Ui.setStableKey(callButton, "call:" + rowCopy.id);
            callButton.setOnLongClickListener(
                new View.OnLongClickListener() {
                public boolean onLongClick(View v) {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return confirmDeleteCallScreen(act,
                                rowCopy, new Ui.Factory() {
                                public Ui.Screen create() {
                                    return historyScreen(act, number,
                                        knownName[0]);
                                }
                            });
                        }
                    });
                    return true;
                }
            });
        }
    }
    private static Ui.Screen historyScreen(final MainActivity act,
            final String number, final String nameIn) {
        // Name from the tapped row, else the in-memory cache
        // only: no contact query before the screen appears.
        final String[] knownName = {nameIn == null ? "" : nameIn};
        if (knownName[0].isEmpty()) {
            String cachedName = nameCache.get(number);
            if (cachedName != null) knownName[0] = cachedName;
        }
        final Ui.Screen screen = new Ui.Screen(act, "Call history");
        final TextView identityLine =
            screen.line(identity(act, knownName[0], number));
        final LinearLayout actionRow = new LinearLayout(act);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        paintHistoryActions(act, screen, actionRow, number,
            knownName);
        screen.add(actionRow, 10);
        final LinearLayout listBox = new LinearLayout(act);
        listBox.setOrientation(LinearLayout.VERTICAL);
        screen.add(listBox, 4);
        // Cached/local rows first: the calls with this person
        // already in the Recent logs cache paint at once.
        // No cached row does not yet mean no calls (older
        // calls sit beyond the cache), so that case shows the
        // quiet loading line until the background scan lands.
        final String[] shownSig = {null};
        List<CallRow> cachedRows =
            historyRows(recentsCache, number);
        if (!cachedRows.isEmpty()) {
            paintHistory(act, screen, listBox, cachedRows,
                number, knownName);
            shownSig[0] = recentsSignature(cachedRows);
        } else {
            loadingLine(act, listBox,
                "Loading call history, please wait");
        }
        final Context app = act.getApplicationContext();
        BG.execute(new Runnable() {
            public void run() {
                final String freshName = knownName[0].isEmpty()
                    ? contactNameFor(app, number) : knownName[0];
                final List<CallRow> fresh =
                    historyRows(callLog(app, 2000), number);
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (!act.isCurrent(screen)) return;
                        if (!freshName.equals(knownName[0])) {
                            knownName[0] = freshName;
                            identityLine.setText(identity(act,
                                freshName, number));
                            // Add contact follows saved/unsaved,
                            // refreshed in place like the list.
                            Ui.FocusKey keepAction =
                                focusKeyInBox(screen, actionRow);
                            paintHistoryActions(act, screen,
                                actionRow, number, knownName);
                            if (keepAction != null) {
                                act.restoreFocus(keepAction);
                            }
                        }
                        String sig = recentsSignature(fresh);
                        if (sig.equals(shownSig[0])) return;
                        Ui.FocusKey keep =
                            focusKeyInBox(screen, listBox);
                        paintHistory(act, screen, listBox, fresh,
                            number, knownName);
                        shownSig[0] = sig;
                        if (keep != null) act.restoreFocus(keep);
                    }
                });
            }
        });
        return screen;
    }
    private static Ui.Screen callDetailScreen(final MainActivity act,
            final CallRow r) {
        Ui.Screen screen = new Ui.Screen(act, "Call details");
        screen.line(identity(act, r.name, r.number));
        screen.line(callTypeText(r.type, r.video));
        screen.line(dateTime(r.date));
        if (r.duration > 0) {
            screen.line("Duration: " + durationText(r.duration));
        }
        if (r.slot > 0) screen.line("SIM " + r.slot);
        screen.button("Voice call", new Ui.Action() {
            public void run() { callWithSimChoice(act, r.number, false); }
        });
        screen.button("Message", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return threadScreen(act, r.number, "");
                    }
                });
            }
        });
        screen.button("Copy number", new Ui.Action() {
            public void run() { copyText(act, r.number, "Number copied."); }
        });
        screen.button("Delete this call", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return confirmDeleteCallScreen(act, r,
                            new Ui.Factory() {
                            public Ui.Screen create() {
                                return historyScreen(act, r.number,
                                    r.name);
                            }
                        });
                    }
                });
            }
        });
        return screen;
    }
    private static Ui.Screen historyMoreScreen(final MainActivity act,
            final String number, final String name) {
        final Ui.Screen screen = new Ui.Screen(act, "More options");
        screen.line(identity(act, name, number));
        if (name == null || name.isEmpty()) {
            screen.button("Add to contacts", new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return contactEditScreen(act, null, "", number);
                        }
                    });
                }
            });
        }
        screen.button("Copy number", new Ui.Action() {
            public void run() { copyText(act, number, "Number copied."); }
        });
        final boolean blocked = isBlocked(act, number);
        screen.button(blocked ? "Unblock this number" : "Block this number",
            new Ui.Action() {
                public void run() {
                    boolean ok = blocked ? unblockNumber(act, number)
                        : blockNumber(act, number);
                    screen.info(ok
                        ? (blocked ? "Number unblocked." : "Number blocked.")
                        : "Blocking works when BCW Phone is the default "
                            + "phone app. Set it in More options, "
                            + "Default apps.");
                }
            });
        screen.button("Clear this person's history", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return confirmScreen(act,
                            "Clear this person's history?",
                            "All calls with " + identity(act, name, number)
                                + " will be removed from Recent logs. Your "
                                + "total call records will not change.",
                            "Clear history", new Ui.Action() {
                                public void run() {
                                    clearPersonHistory(act, number);
                                    act.navBack();
                                    act.navBack();
                                }
                            });
                    }
                });
            }
        });
        return screen;
    }
    static void copyText(MainActivity act, String text, String done) {
        try {
            ClipboardManager cm = (ClipboardManager)
                act.getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("BCW Phone", text));
            act.announceCurrent(done);
        } catch (Exception e) {
            act.announceCurrent("Copy did not work on this phone.");
        }
    }
    private static Ui.Screen confirmScreen(final MainActivity act,
            String title, String body, String yesLabel,
            final Ui.Action yes) {
        Ui.Screen screen = new Ui.Screen(act, title);
        screen.line(body);
        screen.button(yesLabel, yes);
        screen.button("Cancel", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return screen;
    }

    // ---------- call records / statistics ----------
    static final class Stats {
        long total, missed, inCount, inDur, outCount, outDur,
            outUnanswered, videoInDur, videoOutDur, rejected;
        long lastDate; int lastSlot; long lastDuration;
        void addRow(CallRow r) {
            total++;
            switch (r.type) {
                case CallLog.Calls.INCOMING_TYPE:
                    inCount++; inDur += r.duration;
                    if (r.video) videoInDur += r.duration;
                    break;
                case CallLog.Calls.OUTGOING_TYPE:
                    outCount++; outDur += r.duration;
                    if (r.duration == 0) outUnanswered++;
                    if (r.video) videoOutDur += r.duration;
                    break;
                case CallLog.Calls.MISSED_TYPE: missed++; break;
                case CallLog.Calls.REJECTED_TYPE: rejected++; break;
                default: break;
            }
            if (r.date > lastDate) {
                lastDate = r.date; lastSlot = r.slot;
                lastDuration = r.duration;
            }
        }
        void addOffset(String csv) {
            if (csv == null || csv.isEmpty()) return;
            String[] p = csv.split(",");
            long[] v = new long[10];
            for (int i = 0; i < p.length && i < 10; i++) {
                try { v[i] = Long.parseLong(p[i].trim()); }
                catch (Exception ignored) {}
            }
            total += v[0]; missed += v[1]; inCount += v[2]; inDur += v[3];
            outCount += v[4]; outDur += v[5]; outUnanswered += v[6];
            videoInDur += v[7]; videoOutDur += v[8]; rejected += v[9];
        }
        String toCsv() {
            return total + "," + missed + "," + inCount + "," + inDur + ","
                + outCount + "," + outDur + "," + outUnanswered + ","
                + videoInDur + "," + videoOutDur + "," + rejected;
        }
    }
    private static Stats[] statsCache;
    private static long statsCacheAt;
    /** All/SIM1/SIM2 in ONE background pass, no name lookups
     *  (statistics never use names). Was: three 10,000-row scans
     *  on the UI thread, each row possibly a contacts query. */
    private static Stats[] statsAll(Context ctx) {
        Stats[] all = {new Stats(), new Stats(), new Stats()};
        for (CallRow r : callLog(ctx, 10000, false)) {
            all[0].addRow(r);
            if (r.slot == 1 || r.slot == 2) all[r.slot].addRow(r);
        }
        for (int slot = 0; slot <= 2; slot++) {
            all[slot].addOffset(pref(ctx, "stats_offset_" + slot, ""));
        }
        statsCache = all;
        statsCacheAt = System.currentTimeMillis();
        return all;
    }
    /** Clearing one person keeps the totals: their counts move to
     *  the saved offset before their rows are deleted. */
    private static void clearPersonHistory(Context ctx, String number) {
        List<CallRow> mine = new ArrayList<CallRow>();
        for (CallRow r : callLog(ctx, 10000)) {
            if (sameNumber(r.number, number)) mine.add(r);
        }
        for (int slot = 0; slot <= 2; slot++) {
            Stats add = new Stats();
            for (CallRow r : mine) {
                if (slot == 0 || r.slot == slot) add.addRow(r);
            }
            Stats offset = new Stats();
            offset.addOffset(pref(ctx, "stats_offset_" + slot, ""));
            offset.total += add.total; offset.missed += add.missed;
            offset.inCount += add.inCount; offset.inDur += add.inDur;
            offset.outCount += add.outCount; offset.outDur += add.outDur;
            offset.outUnanswered += add.outUnanswered;
            offset.videoInDur += add.videoInDur;
            offset.videoOutDur += add.videoOutDur;
            offset.rejected += add.rejected;
            putPref(ctx, "stats_offset_" + slot, offset.toCsv());
        }
        try {
            for (CallRow r : mine) {
                ctx.getContentResolver().delete(
                    ContentUris.withAppendedId(
                        CallLog.Calls.CONTENT_URI, r.id), null, null);
            }
            recentsCache = null;
        } catch (Exception ignored) {}
    }
    /** Delete ONE call-log entry only (owner 2026-12-24).
     *  Record totals do not change, same as clearing a person. */
    private static boolean deleteCallRow(Context ctx, CallRow r) {
        int deleted = 0;
        try {
            deleted = ctx.getContentResolver().delete(
                ContentUris.withAppendedId(
                    CallLog.Calls.CONTENT_URI, r.id), null, null);
        } catch (Exception ignored) {}
        if (deleted <= 0) return false;
        for (int slot = 0; slot <= 2; slot++) {
            if (slot != 0 && r.slot != slot) continue;
            Stats offset = new Stats();
            offset.addOffset(pref(ctx, "stats_offset_" + slot, ""));
            Stats add = new Stats();
            add.addRow(r);
            offset.total += add.total; offset.missed += add.missed;
            offset.inCount += add.inCount; offset.inDur += add.inDur;
            offset.outCount += add.outCount;
            offset.outDur += add.outDur;
            offset.outUnanswered += add.outUnanswered;
            offset.videoInDur += add.videoInDur;
            offset.videoOutDur += add.videoOutDur;
            offset.rejected += add.rejected;
            putPref(ctx, "stats_offset_" + slot, offset.toCsv());
        }
        statsCache = null;
        recentsCache = null;
        return true;
    }
    private static Ui.Screen confirmDeleteCallScreen(
            final MainActivity act, final CallRow r,
            final Ui.Factory after) {
        return confirmScreen(act, "Delete this call?",
            callTypeText(r.type, r.video) + " with "
                + identity(act, r.name, r.number) + ", "
                + dateTime(r.date)
                + " will be removed from Recent logs. Only this call "
                + "is deleted; your total call records will not "
                + "change.",
            "Delete this call", new Ui.Action() {
                public void run() {
                    boolean ok = deleteCallRow(act, r);
                    act.navBack();
                    if (ok && after != null) {
                        act.replaceCurrent(after.create());
                    }
                    act.announceCurrent(ok ? "Call deleted."
                        : "This call could not be deleted.");
                }
            });
    }
    private static void paintStats(MainActivity act,
            LinearLayout box, Stats[] all, int slot) {
        box.removeAllViews();
        Stats st = all[slot];
        String[] lines = {
            "Total calls: " + st.total,
            "Missed calls: " + st.missed,
            "Incoming calls: " + st.inCount + ", total time "
                + durationText(st.inDur),
            "Outgoing calls: " + st.outCount + ", total time "
                + durationText(st.outDur),
            "Outgoing calls not answered: " + st.outUnanswered,
            "Video calls incoming time: "
                + durationText(st.videoInDur),
            "Video calls outgoing time: "
                + durationText(st.videoOutDur),
            "Rejected calls: " + st.rejected,
        };
        for (String line : lines) {
            TextView tv = Ui.lineText(act, line);
            box.addView(tv, Ui.matchWrapParams(act, 8));
        }
        if (slot == 0) {
            TextView s1 = Ui.lineText(act, "SIM 1 total calls: "
                + all[1].total + ", time "
                + durationText(all[1].inDur + all[1].outDur));
            box.addView(s1, Ui.matchWrapParams(act, 8));
            TextView s2 = Ui.lineText(act, "SIM 2 total calls: "
                + all[2].total + ", time "
                + durationText(all[2].inDur + all[2].outDur));
            box.addView(s2, Ui.matchWrapParams(act, 8));
        }
        if (st.lastDate > 0) {
            TextView last = Ui.lineText(act, "Last call: "
                + dateTime(st.lastDate)
                + (st.lastSlot > 0 ? ", SIM " + st.lastSlot : "")
                + ", duration " + durationText(st.lastDuration));
            box.addView(last, Ui.matchWrapParams(act, 8));
        }
    }
    private static Ui.Screen callRecordsScreen(final MainActivity act,
            final int slot) {
        final Ui.Screen screen = new Ui.Screen(act, "Call records");
        LinearLayout tabs = new LinearLayout(act);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        final int[] slots = {0, 1, 2};
        final String[] names = {"All calls", "SIM 1", "SIM 2"};
        for (int i = 0; i < 3; i++) {
            final int s = slots[i];
            Button b = Ui.makeButton(act,
                names[i] + (s == slot ? ", selected" : ""), 0,
                new Ui.Action() {
                    public void run() {
                        act.replaceCurrent(callRecordsScreen(act, s));
                    }
                });
            b.setText(names[i]);
            tabs.addView(b, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        }
        Button clear = Ui.makeButton(act, "Clear call records", 0,
            new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return confirmScreen(act,
                                "Clear call records?",
                                "The whole call log and all call "
                                    + "record totals will be cleared.",
                                "Clear call records", new Ui.Action() {
                                    public void run() {
                                        BG.execute(new Runnable() {
                                            public void run() {
                                                try {
                                                    act.getContentResolver()
                                                        .delete(CallLog.Calls
                                                            .CONTENT_URI,
                                                            null, null);
                                                } catch (Exception ignored) {}
                                                for (int s2 = 0; s2 <= 2; s2++) {
                                                    putPref(act,
                                                        "stats_offset_"
                                                            + s2, "");
                                                }
                                                statsCache = null;
                                                act.runOnUiThread(
                                                    new Runnable() {
                                                    public void run() {
                                                        act.navBack();
                                                        act.replaceCurrent(
                                                            callRecordsScreen(
                                                                act, 0));
                                                    }
                                                });
                                            }
                                        });
                                    }
                                });
                        }
                    });
                }
            });
        clear.setText("Clear");
        tabs.addView(clear, new LinearLayout.LayoutParams(0,
            LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        screen.add(tabs, 8);
        final LinearLayout statsBox = new LinearLayout(act);
        statsBox.setOrientation(LinearLayout.VERTICAL);
        screen.add(statsBox, 4);
        final Stats[] cached = statsCache;
        if (cached != null
                && System.currentTimeMillis() - statsCacheAt < 30000) {
            paintStats(act, statsBox, cached, slot);
        } else {
            TextView loading = new TextView(act);
            loading.setText("Counting calls, please wait.");
            loading.setTextSize(16);
            statsBox.addView(loading);
            BG.execute(new Runnable() {
                public void run() {
                    final Stats[] all = statsAll(act);
                    act.runOnUiThread(new Runnable() {
                        public void run() {
                            if (act.isCurrent(screen)) {
                                paintStats(act, statsBox, all, slot);
                            }
                        }
                    });
                }
            });
        }
        return screen;
    }

    // ---------- Contacts ----------
    static final class Contact {
        long id; long rawId; String name = ""; String number = "";
        String email = ""; boolean starred;
        String accountName = ""; String accountType = "";
        List<String> numbers = new ArrayList<String>();
    }
    static List<Contact> loadContacts(Context ctx) {
        Map<Long, Contact> byId = new LinkedHashMap<Long, Contact>();
        if (ctx.checkSelfPermission(Manifest.permission.READ_CONTACTS)
                != PackageManager.PERMISSION_GRANTED) {
            return new ArrayList<Contact>();
        }
        Cursor c = null;
        try {
            String[] cols = {
                ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER,
                ContactsContract.CommonDataKinds.Phone.STARRED,
                ContactsContract.CommonDataKinds.Phone.RAW_CONTACT_ID,
            };
            c = ctx.getContentResolver().query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                cols, null, null,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME
                    + " COLLATE NOCASE ASC");
            while (c != null && c.moveToNext()) {
                long id = c.getLong(0);
                Contact contact = byId.get(id);
                if (contact == null) {
                    contact = new Contact();
                    contact.id = id;
                    contact.name = c.getString(1) == null ? "" : c.getString(1);
                    contact.starred = c.getInt(3) != 0;
                    contact.rawId = c.getLong(4);
                    byId.put(id, contact);
                }
                String num = c.getString(2) == null ? "" : c.getString(2);
                if (!num.isEmpty() && !contact.numbers.contains(num)) {
                    contact.numbers.add(num);
                }
                if (contact.number.isEmpty()) contact.number = num;
            }
        } catch (Exception ignored) {
        } finally { if (c != null) c.close(); }
        // Account + email for every contact in two queries
        // total (owner freeze report 2026-12-24: this used to
        // run two extra queries per contact, on the UI thread,
        // so Contacts froze before it could appear).
        if (!byId.isEmpty()) {
            Map<Long, Contact> byRawId = new HashMap<Long, Contact>();
            for (Contact contact : byId.values()) {
                if (!byRawId.containsKey(contact.rawId)) {
                    byRawId.put(contact.rawId, contact);
                }
            }
            Cursor rc = null;
            try {
                rc = ctx.getContentResolver().query(
                    ContactsContract.RawContacts.CONTENT_URI,
                    new String[]{ContactsContract.RawContacts._ID,
                        ContactsContract.RawContacts.ACCOUNT_NAME,
                        ContactsContract.RawContacts.ACCOUNT_TYPE},
                    ContactsContract.RawContacts.DELETED + "=0",
                    null, null);
                while (rc != null && rc.moveToNext()) {
                    Contact contact = byRawId.get(rc.getLong(0));
                    if (contact == null) continue;
                    contact.accountName = rc.getString(1) == null
                        ? "" : rc.getString(1);
                    contact.accountType = rc.getString(2) == null
                        ? "" : rc.getString(2);
                }
            } catch (Exception ignored) {
            } finally { if (rc != null) rc.close(); }
            Cursor ec = null;
            try {
                ec = ctx.getContentResolver().query(
                    ContactsContract.CommonDataKinds.Email.CONTENT_URI,
                    new String[]{
                        ContactsContract.CommonDataKinds.Email.CONTACT_ID,
                        ContactsContract.CommonDataKinds.Email.ADDRESS},
                    null, null, null);
                while (ec != null && ec.moveToNext()) {
                    Contact contact = byId.get(ec.getLong(0));
                    if (contact == null || !contact.email.isEmpty()) {
                        continue;
                    }
                    contact.email = ec.getString(1) == null
                        ? "" : ec.getString(1);
                }
            } catch (Exception ignored) {
            } finally { if (ec != null) ec.close(); }
        }
        List<Contact> out = new ArrayList<Contact>(byId.values());
        contactsCache = out;
        // Name lookups for Recents/Messages then hit memory,
        // not one PhoneLookup query per row.
        for (Contact contact : out) {
            for (String num : contact.numbers) {
                if (!num.isEmpty()) nameCache.put(num, contact.name);
            }
        }
        return out;
    }
    static String storageLabel(Contact c) {
        if (c.accountName.isEmpty()) return "Phone storage";
        String type = c.accountType.toLowerCase(Locale.ROOT);
        if (type.contains("sim") || type.contains("usim")) {
            return "SIM card, " + c.accountName;
        }
        return c.accountName;
    }
    private static boolean matchesDisplay(Context ctx, Contact c) {
        String display = pref(ctx, "display_contacts", "all");
        if ("all".equals(display)) return true;
        if ("phone".equals(display)) return c.accountName.isEmpty();
        if ("sim".equals(display)) {
            String type = c.accountType.toLowerCase(Locale.ROOT);
            return type.contains("sim") || type.contains("usim");
        }
        if (display.startsWith("account:")) {
            return c.accountName.equals(display.substring(8));
        }
        return true;
    }
    static List<String[]> contactAccounts(Context ctx) {
        // [accountName, accountType, count]
        Map<String, String[]> map = new LinkedHashMap<String, String[]>();
        Cursor c = null;
        try {
            c = ctx.getContentResolver().query(
                ContactsContract.RawContacts.CONTENT_URI,
                new String[]{ContactsContract.RawContacts.ACCOUNT_NAME,
                    ContactsContract.RawContacts.ACCOUNT_TYPE},
                ContactsContract.RawContacts.DELETED + "=0", null, null);
            while (c != null && c.moveToNext()) {
                String name = c.getString(0) == null ? "" : c.getString(0);
                String type = c.getString(1) == null ? "" : c.getString(1);
                String key = name + "|" + type;
                String[] entry = map.get(key);
                if (entry == null) {
                    entry = new String[]{name, type, "0"};
                    map.put(key, entry);
                }
                entry[2] = String.valueOf(Integer.parseInt(entry[2]) + 1);
            }
        } catch (Exception ignored) {
        } finally { if (c != null) c.close(); }
        // Gmail accounts with no contacts yet still show.
        try {
            AccountManager am = AccountManager.get(ctx);
            for (Account account : am.getAccountsByType("com.google")) {
                String key = account.name + "|com.google";
                if (!map.containsKey(key)) {
                    map.put(key, new String[]{account.name, "com.google", "0"});
                }
            }
        } catch (Exception ignored) {}
        return new ArrayList<String[]>(map.values());
    }

    private static Set<Long> selectedContacts = new HashSet<Long>();
    private static boolean selectingContacts;


    // ----- instant shell + background fill (2026-12-24) -----
    private static TextView loadingLine(MainActivity act,
            LinearLayout box, String text) {
        // Visible only, never a swipe stop or announcement
        // (same rule as Ui.Screen.loading()).
        TextView tv = Ui.lineText(act, text);
        tv.setFocusable(false);
        tv.setImportantForAccessibility(
            View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        box.addView(tv, Ui.matchWrapParams(act, 10));
        return tv;
    }
    private static Ui.FocusKey focusKeyInBox(Ui.Screen screen,
            LinearLayout box) {
        View focused = screen.accessibilityFocusedStop();
        if (focused == null) return null;
        View v = focused;
        while (v != null && v != box) {
            v = v.getParent() instanceof View
                ? (View) v.getParent() : null;
        }
        return v == box ? screen.captureFocusKey(focused) : null;
    }
    private static List<Contact> visibleContacts(MainActivity act,
            List<Contact> all, boolean favouritesOnly, String q) {
        List<Contact> visible = new ArrayList<Contact>();
        for (Contact c : all) {
            if (favouritesOnly && !c.starred) continue;
            if (!matchesDisplay(act, c)) continue;
            if (!q.isEmpty()
                    && !c.name.toLowerCase(Locale.ROOT).contains(q)
                    && !digitsOnly(c.number).contains(digitsOnly(q))) {
                continue;
            }
            visible.add(c);
        }
        return visible;
    }
    private static String contactsSignature(MainActivity act,
            List<Contact> visible) {
        StringBuilder sb = new StringBuilder();
        sb.append(selectingContacts ? "sel" : "list")
          .append('|').append(pref(act, "display_contacts", "all"));
        for (Contact c : visible) {
            sb.append('\n').append(c.id).append('|').append(c.name)
              .append('|').append(c.number).append('|')
              .append(c.starred ? 1 : 0).append('|')
              .append(c.accountName).append('|').append(c.email)
              .append('|').append(c.numbers.size());
        }
        return sb.toString();
    }
    // Contacts rows are painted in small chunks (owner
    // report 2026-12-24: swiping beyond the visible screen
    // delayed both ways, unlike Recents). Painting hundreds
    // of buttons in one layout pass made every scroll/focus
    // move re-measure the whole list. Now the first chunk
    // paints at once and the rest prefetch in idle chunks
    // behind it, so rows ahead of the swipe are already
    // there and no single pass is heavy. Order, labels,
    // long-press select and Select all (all visible data)
    // are unchanged. A generation counter stops a stale
    // paint when the screen/list is replaced.
    private static int contactsPaintGeneration;
    private static TextView contactsCountView;
    private static final int CONTACTS_CHUNK = 40;
    private static void paintContacts(final MainActivity act,
            final Ui.Screen screen, final LinearLayout box,
            final List<Contact> visible,
            final boolean favouritesOnly, final String query) {
        final int generation = ++contactsPaintGeneration;
        box.removeAllViews();
        if (selectingContacts) {
            TextView line = Ui.lineText(act,
                selectedContacts.size() + " selected. "
                    + "Tick or untick contacts, then open More options "
                    + "for selected contacts.");
            contactsCountView = line;
            box.addView(line, Ui.matchWrapParams(act, 10));
            screen.buttonIn(box, "Select all", 0, new Ui.Action() {
                public void run() {
                    for (Contact c : visible) selectedContacts.add(c.id);
                    act.replaceCurrentPreservingFocus(
                        contactsScreen(act, favouritesOnly, query));
                }
            });
            screen.buttonIn(box, "More options for selected contacts",
                0, new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return selectedContactsScreen(act, visible);
                            }
                        });
                    }
                });
            screen.buttonIn(box, "Stop selecting", 0, new Ui.Action() {
                public void run() {
                    selectingContacts = false;
                    selectedContacts.clear();
                    act.replaceCurrent(
                        contactsScreen(act, favouritesOnly, query));
                }
            });
        }
        if (visible.isEmpty()) {
            TextView line = Ui.lineText(act, favouritesOnly
                ? "No favourite contacts yet. Open a contact and "
                    + "choose Add to favourites."
                : "No contacts to show.");
            box.addView(line, Ui.matchWrapParams(act, 10));
            return;
        }
        final int[] next = {0};
        final Runnable[] chunk = new Runnable[1];
        chunk[0] = new Runnable() {
            public void run() {
                if (generation != contactsPaintGeneration
                        || !act.isCurrent(screen)) return;
                int end = Math.min(visible.size(),
                    next[0] + CONTACTS_CHUNK);
                for (int i = next[0]; i < end; i++) {
                    paintContactRow(act, screen, box, visible.get(i),
                        favouritesOnly, query);
                }
                next[0] = end;
                if (next[0] < visible.size()) {
                    box.postDelayed(chunk[0], 16);
                }
            }
        };
        chunk[0].run();
    }
    private static void paintContactRow(final MainActivity act,
            final Ui.Screen screen, LinearLayout box,
            final Contact c, final boolean favouritesOnly,
            final String query) {
        String label = (c.name.isEmpty() ? "No name" : c.name)
            + ", " + countryNumber(act, c.number)
            + (c.starred ? ", favourite" : "");
        if (selectingContacts) {
            final CheckBox check = new CheckBox(act);
            check.setText(label);
            check.setTextSize(17);
            check.setChecked(selectedContacts.contains(c.id));
            check.setSoundEffectsEnabled(true);
            check.setMinHeight(Ui.dp(act, 52));
            box.addView(check, Ui.matchWrapParams(act, 6));
            Ui.setStableKey(check, "contact:" + c.id);
            check.setOnCheckedChangeListener(
                new android.widget.CompoundButton
                    .OnCheckedChangeListener() {
                    public void onCheckedChanged(
                            android.widget.CompoundButton v,
                            boolean checked) {
                        if (checked) selectedContacts.add(c.id);
                        else selectedContacts.remove(c.id);
                        // Count in place, focus stays
                        // (selection audit 2026-12-25).
                        if (contactsCountView != null) {
                            contactsCountView.setText(
                                selectedContacts.size()
                                    + " selected. Tick or untick "
                                    + "contacts, then open More "
                                    + "options for selected "
                                    + "contacts.");
                        }
                    }
                });
        } else {
            Button b = Ui.compactListItem(act,
                screen.buttonIn(box, label, 0, new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return contactDetailScreen(act, c.id);
                        }
                    });
                }
            }));
            Ui.setStableKey(b, "contact:" + c.id);
            b.setOnLongClickListener(new View.OnLongClickListener() {
                public boolean onLongClick(View v) {
                    selectingContacts = true;
                    selectedContacts.clear();
                    selectedContacts.add(c.id);
                    act.replaceCurrentPreservingFocus(
                        contactsScreen(act, favouritesOnly, query));
                    act.announceCurrent("Selecting contacts. "
                        + c.name + " selected.");
                    return true;
                }
            });
        }
    }

    private static Ui.Screen contactsScreen(final MainActivity act,
            final boolean favouritesOnly, final String query) {
        final Ui.Screen screen = new Ui.Screen(act, "BCW Phone");
        topActions(act, screen, true, TAB_CONTACTS);
        addTabs(act, screen, TAB_CONTACTS);
        screen.subheading(favouritesOnly ? "Favourite contacts" : "Contacts");
        if (needPermission(act, screen, Manifest.permission.READ_CONTACTS,
                "BCW Phone needs the contacts permission to show and "
                    + "save your contacts.",
                new Ui.Factory() {
                    public Ui.Screen create() {
                        return contactsScreen(act, favouritesOnly, query);
                    }
                })) {
            return screen;
        }
        final boolean searching = query != null && !query.isEmpty();
        if (searching) {
            final EditText field = screen.field(
                "Search contacts by name or number", Ui.INPUT_TEXT);
            if (!"\u0001".equals(query)) field.setText(query);
            screen.searchButton(field, "Search", new Ui.Action() {
                public void run() {
                    act.replaceCurrent(contactsScreen(act, favouritesOnly,
                        field.getText().toString().trim()));
                }
            });
        }
        screen.button("Add contact", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return contactEditScreen(act, null, "", "");
                    }
                });
            }
        });
        final String q = searching && !"\u0001".equals(query)
            ? query.toLowerCase(Locale.ROOT) : "";
        // Instant shell: heading, tabs, search and Add contact
        // are already above; rows paint from the last loaded
        // list at once, then refresh behind the screen and
        // fill this same box only if something changed.
        final LinearLayout listBox = new LinearLayout(act);
        listBox.setOrientation(LinearLayout.VERTICAL);
        screen.add(listBox, 4);
        screen.hint("Hold a contact, with TalkBack double tap and hold, "
            + "to select it and others.");
        final String[] shownSig = {null};
        List<Contact> cached = contactsCache;
        if (cached != null) {
            List<Contact> visible =
                visibleContacts(act, cached, favouritesOnly, q);
            paintContacts(act, screen, listBox, visible,
                favouritesOnly, query);
            shownSig[0] = contactsSignature(act, visible);
        } else {
            loadingLine(act, listBox, "Loading contacts, please wait");
        }
        final Context app = act.getApplicationContext();
        BG.execute(new Runnable() {
            public void run() {
                final List<Contact> fresh = loadContacts(app);
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (!act.isCurrent(screen)) return;
                        List<Contact> visible = visibleContacts(
                            act, fresh, favouritesOnly, q);
                        String sig = contactsSignature(act, visible);
                        if (sig.equals(shownSig[0])) return;
                        Ui.FocusKey keep =
                            focusKeyInBox(screen, listBox);
                        paintContacts(act, screen, listBox, visible,
                            favouritesOnly, query);
                        shownSig[0] = sig;
                        if (keep != null) act.restoreFocus(keep);
                    }
                });
            }
        });
        return screen;
    }

    private static Contact findContact(Context ctx, long id) {
        List<Contact> cached = contactsCache;
        for (Contact c : cached != null ? cached : loadContacts(ctx)) {
            if (c.id == id) return c;
        }
        return null;
    }
    private static Ui.Screen contactDetailScreen(final MainActivity act,
            final long contactId) {
        final Contact c = findContact(act, contactId);
        final Ui.Screen screen = new Ui.Screen(act, "Contact");
        if (c == null) {
            screen.line("This contact is no longer on the phone.");
            return screen;
        }
        screen.line(c.name.isEmpty() ? "No name" : c.name);
        for (final String number : c.numbers) {
            screen.line(countryNumber(act, number));
            screen.button("Voice call " + countryNumber(act, number),
                new Ui.Action() {
                    public void run() {
                        callWithSimChoice(act, number, false);
                    }
                });
            screen.button("Video call " + countryNumber(act, number),
                new Ui.Action() {
                    public void run() {
                        callWithSimChoice(act, number, true);
                    }
                });
            screen.button("Message " + countryNumber(act, number),
                new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return threadScreen(act, number, "");
                            }
                        });
                    }
                });
            screen.button("Copy number " + number, new Ui.Action() {
                public void run() { copyText(act, number, "Number copied."); }
            });
        }
        if (!c.email.isEmpty()) screen.line("Email: " + c.email);
        screen.line("Saved in: " + storageLabel(c));
        List<String> groups = groupsOfContact(act, c.rawId);
        if (!groups.isEmpty()) {
            StringBuilder sb = new StringBuilder("Groups: ");
            for (int i = 0; i < groups.size(); i++) {
                if (i > 0) sb.append(", ");
                sb.append(groups.get(i));
            }
            screen.line(sb.toString());
        }
        screen.button(c.starred
                ? "Remove from favourites" : "Add to favourites",
            new Ui.Action() {
                public void run() {
                    try {
                        ContentValues values = new ContentValues();
                        values.put(ContactsContract.Contacts.STARRED,
                            c.starred ? 0 : 1);
                        act.getContentResolver().update(
                            ContentUris.withAppendedId(
                                ContactsContract.Contacts.CONTENT_URI, c.id),
                            values, null, null);
                        invalidateContactsCache();
                        act.replaceCurrent(contactDetailScreen(act, c.id));
                    } catch (Exception e) {
                        screen.err("Favourite could not be changed.");
                    }
                }
            });
        screen.button("Edit contact", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return contactEditScreen(act, c, c.name, c.number);
                    }
                });
            }
        });
        screen.button("Share contact", new Ui.Action() {
            public void run() { shareContact(act, c); }
        });
        final boolean blocked = isBlocked(act, c.number);
        screen.button(blocked ? "Unblock this number" : "Block this number",
            new Ui.Action() {
                public void run() {
                    boolean ok = blocked ? unblockNumber(act, c.number)
                        : blockNumber(act, c.number);
                    screen.info(ok
                        ? (blocked ? "Number unblocked." : "Number blocked.")
                        : "Blocking works when BCW Phone is the default "
                            + "phone app. Set it in More options, "
                            + "Default apps.");
                }
            });
        screen.button("Delete contact", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return confirmScreen(act, "Delete contact?",
                            c.name + ", " + countryNumber(act, c.number)
                                + " will be deleted.",
                            "Delete contact", new Ui.Action() {
                                public void run() {
                                    deleteContact(act, c);
                                    act.navBack();
                                    act.navBack();
                                }
                            });
                    }
                });
            }
        });
        return screen;
    }
    private static void shareContact(MainActivity act, Contact c) {
        try {
            String vcf = toVcf(c);
            File dir = new File(act.getCacheDir(), "shared");
            dir.mkdirs();
            File file = new File(dir,
                (c.name.isEmpty() ? "contact" : c.name) + ".vcf");
            FileOutputStream out = new FileOutputStream(file);
            out.write(vcf.getBytes("UTF-8"));
            out.close();
            Intent intent = new Intent(Intent.ACTION_SEND);
            intent.setType("text/x-vcard");
            intent.putExtra(Intent.EXTRA_TEXT, vcf);
            intent.putExtra(Intent.EXTRA_STREAM, Uri.fromFile(file));
            act.startActivity(Intent.createChooser(intent, "Share contact"));
        } catch (Exception e) {
            copyText(act, c.name + " " + c.number, "Contact copied.");
        }
    }
    static String toVcf(Contact c) {
        StringBuilder sb = new StringBuilder();
        sb.append("BEGIN:VCARD\nVERSION:3.0\n");
        sb.append("FN:").append(c.name).append("\n");
        for (String number : c.numbers) {
            sb.append("TEL;TYPE=CELL:").append(number).append("\n");
        }
        if (!c.email.isEmpty()) {
            sb.append("EMAIL:").append(c.email).append("\n");
        }
        sb.append("END:VCARD\n");
        return sb.toString();
    }
    private static void deleteContact(Context ctx, Contact c) {
        try {
            ctx.getContentResolver().delete(
                ContentUris.withAppendedId(
                    ContactsContract.Contacts.CONTENT_URI, c.id),
                null, null);
            invalidateContactsCache();
        } catch (Exception ignored) {}
    }

    // Add / edit contact. Draft survives the storage chooser.
    private static String draftName = "", draftNumber = "", draftEmail = "";
    private static String draftStorage = null; // "name|type", "" = phone
    private static Ui.Screen contactEditScreen(final MainActivity act,
            final Contact existing, String name, String number) {
        final Ui.Screen screen = new Ui.Screen(act,
            existing == null ? "Add contact" : "Edit contact");
        if (draftStorage == null) {
            draftName = name == null ? "" : name;
            draftNumber = number == null ? "" : number;
            draftEmail = existing == null ? "" : existing.email;
            draftStorage = existing == null
                ? pref(act, "default_storage", "")
                : existing.accountName + "|" + existing.accountType;
        }
        final EditText nameField = screen.field("Name", Ui.INPUT_TEXT);
        nameField.setText(draftName);
        final EditText numberField = screen.field("Phone number",
            Ui.INPUT_PHONE);
        numberField.setText(draftNumber);
        final EditText emailField = screen.field("Email, optional",
            Ui.INPUT_EMAIL);
        emailField.setText(draftEmail);
        String storageText = draftStorage.isEmpty()
            ? "Phone storage" : draftStorage.split("\\|")[0];
        if (existing == null) {
            screen.button("Save to: " + storageText
                    + ". Tap to change for this contact only",
                new Ui.Action() {
                    public void run() {
                        draftName = nameField.getText().toString();
                        draftNumber = numberField.getText().toString();
                        draftEmail = emailField.getText().toString();
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return storageChoiceScreen(act, true);
                            }
                        });
                    }
                });
        } else {
            screen.line("Saved in: " + storageLabel(existing));
        }
        screen.button(existing == null ? "Save contact" : "Save changes",
            new Ui.Action() {
                public void run() {
                    String n = nameField.getText().toString().trim();
                    String num = numberField.getText().toString().trim();
                    String email = emailField.getText().toString().trim();
                    if (n.isEmpty() && num.isEmpty()) {
                        screen.err("Write a name or a number first.");
                        return;
                    }
                    boolean ok = existing == null
                        ? insertContact(act, n, num, email, draftStorage)
                        : updateContact(act, existing, n, num, email);
                    draftStorage = null;
                    if (ok) {
                        act.announceCurrent("Contact saved.");
                        act.navBack();
                    } else {
                        screen.err("The contact could not be saved. "
                            + "Check the contacts permission.");
                    }
                }
            });
        screen.onBack = new Runnable() {
            public void run() {
                draftStorage = null;
                act.navPop();
            }
        };
        return screen;
    }
    private static Ui.Screen storageChoiceScreen(final MainActivity act,
            final boolean forDraft) {
        Ui.Screen screen = new Ui.Screen(act, "Save contacts to");
        screen.button("Phone storage", new Ui.Action() {
            public void run() {
                if (forDraft) draftStorage = "";
                else putPref(act, "default_storage", "");
                act.navBack();
            }
        });
        for (final String[] account : contactAccounts(act)) {
            if (account[0].isEmpty()) continue;
            final String value = account[0] + "|" + account[1];
            screen.button(account[0] + ", " + account[2] + " contacts",
                new Ui.Action() {
                    public void run() {
                        if (forDraft) draftStorage = value;
                        else putPref(act, "default_storage", value);
                        act.navBack();
                    }
                });
        }
        screen.hint("Contacts saved to a Gmail account also appear in "
            + "the phone contacts app and on other phones signed in "
            + "to that Gmail.");
        return screen;
    }
    static boolean insertContact(Context ctx, String name, String number,
            String email, String storage) {
        try {
            String accountName = null, accountType = null;
            if (storage != null && storage.contains("|")) {
                String[] parts = storage.split("\\|", 2);
                accountName = parts[0];
                accountType = parts.length > 1 ? parts[1] : null;
                if (accountName.isEmpty()) {
                    accountName = null; accountType = null;
                }
            }
            ArrayList<ContentProviderOperation> ops =
                new ArrayList<ContentProviderOperation>();
            ops.add(ContentProviderOperation
                .newInsert(ContactsContract.RawContacts.CONTENT_URI)
                .withValue(ContactsContract.RawContacts.ACCOUNT_NAME,
                    accountName)
                .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE,
                    accountType)
                .build());
            ops.add(ContentProviderOperation
                .newInsert(ContactsContract.Data.CONTENT_URI)
                .withValueBackReference(
                    ContactsContract.Data.RAW_CONTACT_ID, 0)
                .withValue(ContactsContract.Data.MIMETYPE,
                    ContactsContract.CommonDataKinds.StructuredName
                        .CONTENT_ITEM_TYPE)
                .withValue(ContactsContract.CommonDataKinds
                    .StructuredName.DISPLAY_NAME, name)
                .build());
            if (!number.isEmpty()) {
                ops.add(ContentProviderOperation
                    .newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValueBackReference(
                        ContactsContract.Data.RAW_CONTACT_ID, 0)
                    .withValue(ContactsContract.Data.MIMETYPE,
                        ContactsContract.CommonDataKinds.Phone
                            .CONTENT_ITEM_TYPE)
                    .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER,
                        number)
                    .withValue(ContactsContract.CommonDataKinds.Phone.TYPE,
                        ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE)
                    .build());
            }
            if (!email.isEmpty()) {
                ops.add(ContentProviderOperation
                    .newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValueBackReference(
                        ContactsContract.Data.RAW_CONTACT_ID, 0)
                    .withValue(ContactsContract.Data.MIMETYPE,
                        ContactsContract.CommonDataKinds.Email
                            .CONTENT_ITEM_TYPE)
                    .withValue(ContactsContract.CommonDataKinds.Email.ADDRESS,
                        email)
                    .withValue(ContactsContract.CommonDataKinds.Email.TYPE,
                        ContactsContract.CommonDataKinds.Email.TYPE_HOME)
                    .build());
            }
            ctx.getContentResolver().applyBatch(
                ContactsContract.AUTHORITY, ops);
            invalidateContactsCache();
            return true;
        } catch (Exception e) {
            return false;
        }
    }
    private static boolean updateContact(Context ctx, Contact c,
            String name, String number, String email) {
        try {
            ArrayList<ContentProviderOperation> ops =
                new ArrayList<ContentProviderOperation>();
            ops.add(ContentProviderOperation
                .newUpdate(ContactsContract.Data.CONTENT_URI)
                .withSelection(ContactsContract.Data.RAW_CONTACT_ID
                        + "=? AND " + ContactsContract.Data.MIMETYPE + "=?",
                    new String[]{String.valueOf(c.rawId),
                        ContactsContract.CommonDataKinds.StructuredName
                            .CONTENT_ITEM_TYPE})
                .withValue(ContactsContract.CommonDataKinds
                    .StructuredName.DISPLAY_NAME, name)
                .build());
            ops.add(ContentProviderOperation
                .newUpdate(ContactsContract.Data.CONTENT_URI)
                .withSelection(ContactsContract.Data.RAW_CONTACT_ID
                        + "=? AND " + ContactsContract.Data.MIMETYPE + "=?",
                    new String[]{String.valueOf(c.rawId),
                        ContactsContract.CommonDataKinds.Phone
                            .CONTENT_ITEM_TYPE})
                .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER,
                    number)
                .build());
            ctx.getContentResolver().applyBatch(
                ContactsContract.AUTHORITY, ops);
            if (!email.isEmpty() && c.email.isEmpty()) {
                ContentValues values = new ContentValues();
                values.put(ContactsContract.Data.RAW_CONTACT_ID, c.rawId);
                values.put(ContactsContract.Data.MIMETYPE,
                    ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE);
                values.put(ContactsContract.CommonDataKinds.Email.ADDRESS,
                    email);
                ctx.getContentResolver().insert(
                    ContactsContract.Data.CONTENT_URI, values);
            }
            invalidateContactsCache();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static Ui.Screen selectedContactsScreen(
            final MainActivity act, final List<Contact> visible) {
        final List<Contact> chosen = new ArrayList<Contact>();
        for (Contact c : visible) {
            if (selectedContacts.contains(c.id)) chosen.add(c);
        }
        final Ui.Screen screen = new Ui.Screen(act, "Selected contacts");
        screen.line(chosen.size() + " contacts selected.");
        screen.button("Copy to", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return moveCopyScreen(act, chosen, false);
                    }
                });
            }
        });
        screen.button("Move to", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return moveCopyScreen(act, chosen, true);
                    }
                });
            }
        });
        screen.button("Export selected contacts", new Ui.Action() {
            public void run() {
                String path = exportContacts(act, chosen);
                screen.info(path.isEmpty()
                    ? "Export did not work on this phone."
                    : "Exported to " + path);
            }
        });
        screen.button("Delete selected contacts", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return confirmScreen(act, "Delete contacts?",
                            chosen.size() + " contacts will be deleted.",
                            "Delete contacts", new Ui.Action() {
                                public void run() {
                                    for (Contact c : chosen) {
                                        deleteContact(act, c);
                                    }
                                    selectingContacts = false;
                                    selectedContacts.clear();
                                    act.navBack();
                                    act.navBack();
                                }
                            });
                    }
                });
            }
        });
        return screen;
    }
    private static Ui.Screen moveCopyScreen(final MainActivity act,
            final List<Contact> chosen, final boolean move) {
        final Ui.Screen screen = new Ui.Screen(act,
            move ? "Move contacts to" : "Copy contacts to");
        final Ui.Action[] actions = new Ui.Action[1];
        screen.button("Phone storage", new Ui.Action() {
            public void run() {
                finishMoveCopy(act, screen, chosen, move, "");
            }
        });
        for (final String[] account : contactAccounts(act)) {
            if (account[0].isEmpty()) continue;
            final String value = account[0] + "|" + account[1];
            screen.button(account[0], new Ui.Action() {
                public void run() {
                    finishMoveCopy(act, screen, chosen, move, value);
                }
            });
        }
        return screen;
    }
    private static void finishMoveCopy(MainActivity act, Ui.Screen screen,
            List<Contact> chosen, boolean move, String storage) {
        int done = 0;
        for (Contact c : chosen) {
            if (insertContact(act, c.name, c.number, c.email, storage)) {
                done++;
                if (move) deleteContact(act, c);
            }
        }
        selectingContacts = false;
        selectedContacts.clear();
        screen.info((move ? "Moved " : "Copied ") + done + " contacts.");
    }
    static String exportContacts(Context ctx, List<Contact> contacts) {
        try {
            StringBuilder sb = new StringBuilder();
            for (Contact c : contacts) sb.append(toVcf(c));
            String fileName = "BCW contacts.vcf";
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues values = new ContentValues();
                values.put(MediaStore.Downloads.DISPLAY_NAME, fileName);
                values.put(MediaStore.Downloads.MIME_TYPE, "text/x-vcard");
                Uri uri = ctx.getContentResolver().insert(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                OutputStream out = ctx.getContentResolver()
                    .openOutputStream(uri);
                out.write(sb.toString().getBytes("UTF-8"));
                out.close();
                return "Downloads, " + fileName;
            }
            File dir = Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOWNLOADS);
            dir.mkdirs();
            File file = new File(dir, fileName);
            FileOutputStream out = new FileOutputStream(file);
            out.write(sb.toString().getBytes("UTF-8"));
            out.close();
            return file.getAbsolutePath();
        } catch (Exception e) {
            return "";
        }
    }
    /** Import every contact in a vcf text; returns how many saved. */
    public static int importVcf(Context ctx, String text) {
        int saved = 0;
        String name = "", number = "", email = "";
        for (String rawLine : text.split("\n")) {
            String line = rawLine.trim();
            String upper = line.toUpperCase(Locale.ROOT);
            if (upper.startsWith("BEGIN:VCARD")) {
                name = ""; number = ""; email = "";
            } else if (upper.startsWith("FN:")) {
                name = line.substring(3).trim();
            } else if (upper.startsWith("FN;")) {
                int colon = line.indexOf(':');
                if (colon >= 0) name = line.substring(colon + 1).trim();
            } else if (upper.startsWith("TEL")) {
                int colon = line.indexOf(':');
                if (colon >= 0 && number.isEmpty()) {
                    number = line.substring(colon + 1).trim();
                }
            } else if (upper.startsWith("EMAIL")) {
                int colon = line.indexOf(':');
                if (colon >= 0) email = line.substring(colon + 1).trim();
            } else if (upper.startsWith("END:VCARD")) {
                if (!name.isEmpty() || !number.isEmpty()) {
                    if (insertContact(ctx, name, number, email,
                            pref(ctx, "default_storage", ""))) {
                        saved++;
                    }
                }
            }
        }
        return saved;
    }
    public static String readTextUri(Context ctx, Uri uri) {
        StringBuilder sb = new StringBuilder();
        try {
            InputStream in = ctx.getContentResolver().openInputStream(uri);
            BufferedReader reader = new BufferedReader(
                new InputStreamReader(in, "UTF-8"));
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line).append("\n");
            }
            reader.close();
        } catch (Exception ignored) {}
        return sb.toString();
    }

    // ---------- groups ----------
    static List<String[]> loadGroups(Context ctx) {
        List<String[]> out = new ArrayList<String[]>();
        Cursor c = null;
        try {
            c = ctx.getContentResolver().query(
                ContactsContract.Groups.CONTENT_URI,
                new String[]{ContactsContract.Groups._ID,
                    ContactsContract.Groups.TITLE,
                    ContactsContract.Groups.ACCOUNT_NAME,
                    ContactsContract.Groups.ACCOUNT_TYPE},
                ContactsContract.Groups.DELETED + "=0", null,
                ContactsContract.Groups.TITLE + " COLLATE NOCASE ASC");
            while (c != null && c.moveToNext()) {
                String title = c.getString(1) == null ? "" : c.getString(1);
                if (title.isEmpty()) continue;
                out.add(new String[]{String.valueOf(c.getLong(0)), title,
                    c.getString(2) == null ? "" : c.getString(2),
                    c.getString(3) == null ? "" : c.getString(3)});
            }
        } catch (Exception ignored) {
        } finally { if (c != null) c.close(); }
        return out;
    }
    static List<String> groupsOfContact(Context ctx, long rawId) {
        List<String> out = new ArrayList<String>();
        Cursor c = null;
        try {
            c = ctx.getContentResolver().query(
                ContactsContract.Data.CONTENT_URI,
                new String[]{ContactsContract.CommonDataKinds
                    .GroupMembership.GROUP_ROW_ID},
                ContactsContract.Data.RAW_CONTACT_ID + "=? AND "
                    + ContactsContract.Data.MIMETYPE + "=?",
                new String[]{String.valueOf(rawId),
                    ContactsContract.CommonDataKinds.GroupMembership
                        .CONTENT_ITEM_TYPE}, null);
            Set<Long> ids = new HashSet<Long>();
            while (c != null && c.moveToNext()) ids.add(c.getLong(0));
            for (String[] group : loadGroups(ctx)) {
                if (ids.contains(Long.parseLong(group[0]))) {
                    out.add(group[1]);
                }
            }
        } catch (Exception ignored) {
        } finally { if (c != null) c.close(); }
        return out;
    }
    private static Ui.Screen groupsScreen(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "Contact groups");
        final EditText nameField = screen.field("New group name",
            Ui.INPUT_TEXT);
        screen.button("Create group", new Ui.Action() {
            public void run() {
                String name = nameField.getText().toString().trim();
                if (name.isEmpty()) {
                    screen.err("Write the group name first.");
                    return;
                }
                try {
                    String storage = pref(act, "default_storage", "");
                    ContentValues values = new ContentValues();
                    values.put(ContactsContract.Groups.TITLE, name);
                    if (storage.contains("|")) {
                        String[] parts = storage.split("\\|", 2);
                        values.put(ContactsContract.Groups.ACCOUNT_NAME,
                            parts[0]);
                        values.put(ContactsContract.Groups.ACCOUNT_TYPE,
                            parts.length > 1 ? parts[1] : "");
                    }
                    act.getContentResolver().insert(
                        ContactsContract.Groups.CONTENT_URI, values);
                    act.replaceCurrent(groupsScreen(act));
                } catch (Exception e) {
                    screen.err("The group could not be created.");
                }
            }
        });
        List<String[]> groups = loadGroups(act);
        if (groups.isEmpty()) screen.line("No groups yet.");
        for (final String[] group : groups) {
            screen.button(group[1], new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return groupDetailScreen(act,
                                Long.parseLong(group[0]), group[1]);
                        }
                    });
                }
            });
        }
        return screen;
    }
    private static Ui.Screen groupDetailScreen(final MainActivity act,
            final long groupId, final String title) {
        final Ui.Screen screen = new Ui.Screen(act, title);
        Set<Long> memberRawIds = new HashSet<Long>();
        Cursor c = null;
        try {
            c = act.getContentResolver().query(
                ContactsContract.Data.CONTENT_URI,
                new String[]{ContactsContract.Data.RAW_CONTACT_ID},
                ContactsContract.Data.MIMETYPE + "=? AND "
                    + ContactsContract.CommonDataKinds.GroupMembership
                        .GROUP_ROW_ID + "=?",
                new String[]{ContactsContract.CommonDataKinds
                    .GroupMembership.CONTENT_ITEM_TYPE,
                    String.valueOf(groupId)}, null);
            while (c != null && c.moveToNext()) memberRawIds.add(c.getLong(0));
        } catch (Exception ignored) {
        } finally { if (c != null) c.close(); }
        List<Contact> all = loadContacts(act);
        screen.subheading("In this group");
        boolean any = false;
        for (final Contact contact : all) {
            if (!memberRawIds.contains(contact.rawId)) continue;
            any = true;
            screen.button(contact.name + ", "
                    + countryNumber(act, contact.number)
                    + ". Tap to remove from group", new Ui.Action() {
                public void run() {
                    try {
                        act.getContentResolver().delete(
                            ContactsContract.Data.CONTENT_URI,
                            ContactsContract.Data.RAW_CONTACT_ID + "=? AND "
                                + ContactsContract.Data.MIMETYPE + "=? AND "
                                + ContactsContract.CommonDataKinds
                                    .GroupMembership.GROUP_ROW_ID + "=?",
                            new String[]{String.valueOf(contact.rawId),
                                ContactsContract.CommonDataKinds
                                    .GroupMembership.CONTENT_ITEM_TYPE,
                                String.valueOf(groupId)});
                        act.replaceCurrent(
                            groupDetailScreen(act, groupId, title));
                    } catch (Exception e) {
                        screen.err("Could not remove from the group.");
                    }
                }
            });
        }
        if (!any) screen.line("Nobody in this group yet.");
        screen.subheading("Add to this group");
        for (final Contact contact : all) {
            if (memberRawIds.contains(contact.rawId)) continue;
            screen.button("Add " + contact.name + ", "
                    + countryNumber(act, contact.number), new Ui.Action() {
                public void run() {
                    try {
                        ContentValues values = new ContentValues();
                        values.put(ContactsContract.Data.RAW_CONTACT_ID,
                            contact.rawId);
                        values.put(ContactsContract.Data.MIMETYPE,
                            ContactsContract.CommonDataKinds.GroupMembership
                                .CONTENT_ITEM_TYPE);
                        values.put(ContactsContract.CommonDataKinds
                            .GroupMembership.GROUP_ROW_ID, groupId);
                        act.getContentResolver().insert(
                            ContactsContract.Data.CONTENT_URI, values);
                        act.replaceCurrent(
                            groupDetailScreen(act, groupId, title));
                    } catch (Exception e) {
                        screen.err("Could not add to the group. The "
                            + "contact and group must be in the same "
                            + "account.");
                    }
                }
            });
        }
        return screen;
    }

    // ---------- Messages (SIM SMS) ----------
    static final class SmsThread {
        String address = ""; String name = ""; String body = "";
        long date; int unread; int count;
    }
    static List<SmsThread> loadThreads(Context ctx) {
        Map<String, SmsThread> byAddress =
            new LinkedHashMap<String, SmsThread>();
        if (ctx.checkSelfPermission(Manifest.permission.READ_SMS)
                != PackageManager.PERMISSION_GRANTED) {
            return new ArrayList<SmsThread>();
        }
        Cursor c = null;
        try {
            c = ctx.getContentResolver().query(
                Telephony.Sms.CONTENT_URI,
                new String[]{Telephony.Sms.ADDRESS, Telephony.Sms.BODY,
                    Telephony.Sms.DATE, Telephony.Sms.READ,
                    Telephony.Sms.TYPE},
                null, null, Telephony.Sms.DATE + " DESC");
            int scanned = 0;
            while (c != null && c.moveToNext() && scanned < 3000) {
                scanned++;
                String address = c.getString(0) == null ? "" : c.getString(0);
                if (address.isEmpty()) continue;
                SmsThread thread = byAddress.get(address);
                if (thread == null) {
                    thread = new SmsThread();
                    thread.address = address;
                    thread.body = c.getString(1) == null ? "" : c.getString(1);
                    thread.date = c.getLong(2);
                    byAddress.put(address, thread);
                }
                thread.count++;
                if (c.getInt(3) == 0
                        && c.getInt(4) == Telephony.Sms.MESSAGE_TYPE_INBOX) {
                    thread.unread++;
                }
            }
        } catch (Exception ignored) {
        } finally { if (c != null) c.close(); }
        List<SmsThread> out = new ArrayList<SmsThread>(byAddress.values());
        for (SmsThread t : out) t.name = contactNameFor(ctx, t.address);
        threadsCache = out;
        return out;
    }
    // SIM conversation facilities (owner 2026-12-24), only
    // genuinely working ones: mute stops the BCW notification
    // (message still arrives and counts unread), archive hides
    // from the main list into Archived, spam blocks the number
    // through Android and hides into Spam and blocked.
    static Set<String> smsAddressSet(Context ctx, String key) {
        Set<String> out = new HashSet<String>();
        String raw = pref(ctx, key, "");
        if (!raw.isEmpty()) {
            for (String a : raw.split("\n")) {
                if (!a.isEmpty()) out.add(a);
            }
        }
        return out;
    }
    static void putSmsAddressSet(Context ctx, String key,
            Set<String> set) {
        StringBuilder sb = new StringBuilder();
        for (String a : set) {
            if (sb.length() > 0) sb.append("\n");
            sb.append(a);
        }
        putPref(ctx, key, sb.toString());
    }
    public static boolean isSmsMuted(Context ctx, String address) {
        return smsAddressSet(ctx, "sms_muted").contains(address);
    }
    static String smsLink(String body) {
        if (body == null) return "";
        Matcher m = Pattern.compile(
            "(https?://[^\\s]+|www\\.[^\\s]+)").matcher(body);
        return m.find() ? m.group(1) : "";
    }
    static void shareText(MainActivity act, String text) {
        try {
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("text/plain");
            send.putExtra(Intent.EXTRA_TEXT, text);
            act.startActivity(Intent.createChooser(send,
                "Share message"));
        } catch (Exception e) {
            act.announceCurrent("Sharing did not open on this phone.");
        }
    }
    /** Reminder alarm; stored so it is restored after restart. */
    static void scheduleSmsReminder(Context ctx, String address,
            String body, long when) {
        String entry = when + "\t" + address + "\t"
            + body.replace("\n", " ").replace("\t", " ");
        String raw = pref(ctx, "sms_reminders", "");
        putPref(ctx, "sms_reminders",
            raw.isEmpty() ? entry : raw + "\n" + entry);
        armSmsReminder(ctx, address, body, when);
    }
    static void armSmsReminder(Context ctx, String address,
            String body, long when) {
        try {
            Intent intent = new Intent(ctx,
                BcwSms.ReminderReceiver.class);
            intent.putExtra("address", address);
            intent.putExtra("body", body);
            intent.putExtra("when", when);
            PendingIntent pending = PendingIntent.getBroadcast(ctx,
                (address + when).hashCode(), intent,
                PendingIntent.FLAG_UPDATE_CURRENT
                    | PendingIntent.FLAG_IMMUTABLE);
            AlarmManager alarms = (AlarmManager)
                ctx.getSystemService(Context.ALARM_SERVICE);
            if (Build.VERSION.SDK_INT >= 31
                    && alarms.canScheduleExactAlarms()) {
                alarms.setExactAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP, when, pending);
            } else {
                alarms.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP, when, pending);
            }
        } catch (Exception ignored) {}
    }
    public static void restoreSmsReminders(Context ctx) {
        String raw = pref(ctx, "sms_reminders", "");
        if (raw.isEmpty()) return;
        StringBuilder keep = new StringBuilder();
        long now = System.currentTimeMillis();
        for (String line : raw.split("\n")) {
            String[] parts = line.split("\t", 3);
            if (parts.length < 3) continue;
            long when;
            try { when = Long.parseLong(parts[0]); }
            catch (Exception e) { continue; }
            if (when <= now) continue;
            if (keep.length() > 0) keep.append("\n");
            keep.append(line);
            armSmsReminder(ctx, parts[1], parts[2], when);
        }
        putPref(ctx, "sms_reminders", keep.toString());
    }
    private static Set<String> selectedThreads =
        new HashSet<String>();
    private static boolean selectingThreads;
    private static String threadsSignature(List<SmsThread> threads) {
        StringBuilder sb = new StringBuilder();
        for (SmsThread t : threads) {
            sb.append(t.address).append('|').append(t.name)
              .append('|').append(t.date).append('|')
              .append(t.unread).append('|').append(t.count)
              .append('|').append(t.body.hashCode()).append('\n');
        }
        return sb.toString();
    }
    private static Ui.Screen messagesScreen(final MainActivity act,
            final String query) {
        return messagesScreen(act, query, 0);
    }
    // folder: 0 main, 1 archived, 2 spam and blocked
    private static Ui.Screen messagesScreen(final MainActivity act,
            final String query, final int folder) {
        final Ui.Screen screen = new Ui.Screen(act, "BCW Phone");
        topActions(act, screen, false, TAB_MESSAGES);
        addTabs(act, screen, TAB_MESSAGES);
        screen.subheadingStop(folder == 1
                ? "Archived conversations"
                : folder == 2 ? "Spam and blocked" : "Messages").setLayoutParams(
            Ui.matchWrapParams(act, 10));
        if (needPermission(act, screen, Manifest.permission.READ_SMS,
                "BCW Phone needs the SMS permission to show your SIM "
                    + "messages.",
                new Ui.Factory() {
                    public Ui.Screen create() {
                        return messagesScreen(act, query);
                    }
                })) {
            return screen;
        }
        final boolean searching0 = query != null && !query.isEmpty();
        final String q0 = searching0 && !"\u0001".equals(query)
            ? query.toLowerCase(Locale.ROOT) : "";
        // Instant shell + cached conversations (same freeze
        // pattern as Contacts: loadThreads scanned up to 3000
        // messages on the UI thread, then one name query per
        // conversation). First open shows the shell and fills
        // in from BG; later opens paint the cached list at
        // once and refresh behind it, rebuilding only when
        // the conversations actually changed.
        List<SmsThread> cachedThreads = threadsCache;
        if (cachedThreads == null) {
            LinearLayout loadBox = new LinearLayout(act);
            loadBox.setOrientation(LinearLayout.VERTICAL);
            screen.add(loadBox, 4);
            loadingLine(act, loadBox,
                "Loading messages, please wait");
            screen.button("New message", new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return newMessageScreen(act);
                        }
                    });
                }
            });
            final Context app = act.getApplicationContext();
            BG.execute(new Runnable() {
                public void run() {
                    loadThreads(app);
                    act.runOnUiThread(new Runnable() {
                        public void run() {
                            if (!act.isCurrent(screen)) return;
                            act.replaceCurrentPreservingFocus(
                                messagesScreen(act, query, folder));
                        }
                    });
                }
            });
            return screen;
        }
        final List<SmsThread> allThreads = cachedThreads;
        final String shownThreadsSig = threadsSignature(allThreads);
        final Context appCtx = act.getApplicationContext();
        BG.execute(new Runnable() {
            public void run() {
                final List<SmsThread> fresh = loadThreads(appCtx);
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (!act.isCurrent(screen)) return;
                        if (selectingThreads) return;
                        if (threadsSignature(fresh)
                                .equals(shownThreadsSig)) return;
                        act.replaceCurrentPreservingFocus(
                            messagesScreen(act, query, folder));
                    }
                });
            }
        });
        final Set<String> archivedSet =
            smsAddressSet(act, "sms_archived");
        final Set<String> spamSet = smsAddressSet(act, "sms_spam");
        final Set<String> mutedSet = smsAddressSet(act, "sms_muted");
        final List<SmsThread> visibleThreads =
            new ArrayList<SmsThread>();
        for (SmsThread t : allThreads) {
            boolean inSpam = spamSet.contains(t.address);
            boolean inArchived = archivedSet.contains(t.address);
            if (folder == 0 && (inSpam || inArchived)) continue;
            if (folder == 1 && (!inArchived || inSpam)) continue;
            if (folder == 2 && !inSpam) continue;
            if (!q0.isEmpty()
                    && !t.name.toLowerCase(Locale.ROOT).contains(q0)
                    && !t.address.toLowerCase(Locale.ROOT).contains(q0)
                    && !t.body.toLowerCase(Locale.ROOT).contains(q0)) {
                continue;
            }
            visibleThreads.add(t);
        }
        // Samsung Messages-style selection (owner order
        // 2026-12-25): long-press enters selection on this
        // same list; the top line is Select all, selected
        // count, Delete, More options -- and the list
        // follows immediately, never covered by a column
        // of bulk buttons. Bulk actions and, when exactly
        // one conversation is selected, its single options
        // live in top-right More options. Toggling a
        // conversation updates the count in place: no
        // rebuild, TalkBack focus and list position stay.
        final List<CheckBox> threadBoxes =
            new ArrayList<CheckBox>();
        final TextView[] selectedCountView = {null};
        if (selectingThreads) {
            LinearLayout selectRow = new LinearLayout(act);
            selectRow.setOrientation(LinearLayout.HORIZONTAL);
            Button selectAll = Ui.makeButton(act, "Select all", 0,
                new Ui.Action() {
                public void run() {
                    for (SmsThread t : visibleThreads) {
                        selectedThreads.add(t.address);
                    }
                    for (CheckBox box : threadBoxes) {
                        if (!box.isChecked()) box.setChecked(true);
                    }
                    updateSelectedCount(selectedCountView[0]);
                    act.announceCurrent(selectedThreads.size()
                        + " conversations selected.");
                }
            });
            selectAll.setText("Select all");
            selectAll.setSingleLine(true);
            selectRow.addView(selectAll,
                new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1.1f));
            TextView countView = Ui.lineText(act,
                selectedThreads.size() + " selected");
            countView.setContentDescription(selectedThreads.size()
                + " conversations selected");
            countView.setFocusable(true);
            countView.setImportantForAccessibility(
                View.IMPORTANT_FOR_ACCESSIBILITY_YES);
            countView.setGravity(android.view.Gravity.CENTER);
            selectedCountView[0] = countView;
            selectRow.addView(countView,
                new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            Button deleteSelected = Ui.makeButton(act,
                "Delete selected conversations", 0,
                new Ui.Action() {
                public void run() {
                    if (selectedThreads.isEmpty()) {
                        screen.err("Select a conversation first.");
                        return;
                    }
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return confirmScreen(act,
                                "Delete selected conversations?",
                                selectedThreads.size()
                                    + " selected conversations and "
                                    + "all their SIM messages will "
                                    + "be deleted. This works when "
                                    + "BCW Phone is the default "
                                    + "messages app.",
                                "Delete selected",
                                new Ui.Action() {
                                public void run() {
                                    int deleted =
                                        deleteSelectedThreads(act);
                                    selectingThreads = false;
                                    selectedThreads.clear();
                                    act.navBack();
                                    act.replaceCurrent(
                                        messagesScreen(act, query,
                                            folder));
                                    act.announceCurrent(deleted > 0
                                        ? "Selected conversations "
                                            + "deleted."
                                        : "Messages could not be "
                                            + "deleted. Make BCW "
                                            + "Phone the default "
                                            + "messages app first.");
                                }
                            });
                        }
                    });
                }
            });
            deleteSelected.setText("Delete");
            deleteSelected.setSingleLine(true);
            selectRow.addView(deleteSelected,
                new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 0.9f));
            Button moreSelected = Ui.makeButton(act,
                "More options", 0, new Ui.Action() {
                public void run() {
                    if (selectedThreads.isEmpty()) {
                        screen.err("Select a conversation first.");
                        return;
                    }
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return selectionOptionsScreen(act,
                                query, folder, visibleThreads);
                        }
                    });
                }
            });
            moreSelected.setText("More options");
            moreSelected.setSingleLine(true);
            selectRow.addView(moreSelected,
                new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1.2f));
            screen.add(selectRow, 8);
            // Back leaves selection first, clearly, and
            // stays on the same conversation list.
            screen.onBack = new Runnable() {
                public void run() {
                    selectingThreads = false;
                    selectedThreads.clear();
                    act.replaceCurrentPreservingFocus(
                        messagesScreen(act, query, folder));
                    act.announceCurrent(
                        "Selection stopped. Messages.");
                }
            };
        }
        // While selecting, the conversation list follows
        // the top line immediately: no New message or
        // folder buttons in between.
        if (!selectingThreads) {
            screen.button("New message", new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return newMessageScreen(act);
                        }
                    });
                }
            });
        }
        if (selectingThreads) {
            // folder buttons hidden while selecting
        } else if (folder != 0) {
            screen.button("Back to messages", new Ui.Action() {
                public void run() {
                    selectingThreads = false;
                    selectedThreads.clear();
                    act.replaceCurrent(messagesScreen(act, ""));
                }
            });
        } else {
            int archivedCount = 0;
            int spamCount = 0;
            for (SmsThread t : allThreads) {
                if (spamSet.contains(t.address)) spamCount++;
                else if (archivedSet.contains(t.address)) {
                    archivedCount++;
                }
            }
            if (archivedCount > 0) {
                final int count = archivedCount;
                screen.button("Archived conversations, " + count,
                    new Ui.Action() {
                    public void run() {
                        act.replaceCurrent(
                            messagesScreen(act, "", 1));
                    }
                });
            }
            if (spamCount > 0) {
                final int count = spamCount;
                screen.button("Spam and blocked, " + count,
                    new Ui.Action() {
                    public void run() {
                        act.replaceCurrent(
                            messagesScreen(act, "", 2));
                    }
                });
            }
        }
        final boolean searching = query != null && !query.isEmpty();
        if (searching) {
            final EditText field = screen.field(
                "Search messages by name, number or words",
                Ui.INPUT_TEXT);
            if (!"\u0001".equals(query)) field.setText(query);
            screen.searchButton(field, "Search", new Ui.Action() {
                public void run() {
                    act.replaceCurrent(messagesScreen(act,
                        field.getText().toString().trim()));
                }
            });
        }
        String q = q0;
        int shown = 0;
        for (final SmsThread t : visibleThreads) {
            shown++;
            String preview = t.body.length() > 80
                ? t.body.substring(0, 80) + "..." : t.body;
            // Country last in SIM Messages (owner order
            // 2026-12-25): name/number, muted, unread, day,
            // time, preview, then country at the very end.
            String detail = (mutedSet.contains(t.address)
                    ? "muted" : "")
                + (t.unread > 0
                    ? (mutedSet.contains(t.address) ? ", " : "")
                        + t.unread + " unread" : "")
                + ((mutedSet.contains(t.address) || t.unread > 0)
                    ? ". " : "")
                + dayLabel(t.date) + ", " + timeOnly(t.date)
                + ". " + preview;
            String label = identityCountryLast(act, t.name,
                t.address, detail);
            if (selectingThreads) {
                final CheckBox box = screen.check(label,
                    selectedThreads.contains(t.address));
                Ui.setStableKey(box, "sms-thread:" + t.address);
                threadBoxes.add(box);
                box.setOnCheckedChangeListener(
                    new android.widget.CompoundButton
                        .OnCheckedChangeListener() {
                        public void onCheckedChanged(
                                android.widget.CompoundButton v,
                                boolean checked) {
                            if (checked) {
                                selectedThreads.add(t.address);
                            } else {
                                selectedThreads.remove(t.address);
                            }
                            // Count updates in place; the
                            // checked state itself is spoken
                            // by the screen reader, focus and
                            // position never move.
                            updateSelectedCount(
                                selectedCountView[0]);
                        }
                    });
            } else {
                Button threadButton = Ui.compactListItem(act,
                    screen.button(label, new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return threadScreen(act, t.address,
                                    "");
                            }
                        });
                    }
                }));
                Ui.setStableKey(threadButton,
                    "sms-thread:" + t.address);
                threadButton.setOnLongClickListener(
                    new View.OnLongClickListener() {
                    public boolean onLongClick(View v) {
                        selectingThreads = true;
                        selectedThreads.clear();
                        selectedThreads.add(t.address);
                        // Same list, selection mode; focus
                        // stays on this conversation, now
                        // checked (stable key above).
                        act.replaceCurrentPreservingFocus(
                            messagesScreen(act, query, folder));
                        act.announceCurrent(
                            "Selecting conversations. "
                                + identityCountryLast(act, t.name,
                                    t.address, "")
                                + " selected. Select all, "
                                + "Delete and More options are "
                                + "at the top. Back stops "
                                + "selecting.");
                        return true;
                    }
                });
            }
        }
        if (shown == 0) {
            screen.line(q.isEmpty() ? "No SIM messages yet."
                : "No messages found for " + query + ".");
        }
        if (shown > 0 && !selectingThreads) {
            screen.hint("Hold a conversation, with TalkBack "
                + "double tap and hold, to select it and others.");
        }
        if (!isDefaultSms(act)) {
            screen.hint("To receive new SIM messages inside BCW Phone "
                + "and mark them read, make BCW Phone the default "
                + "messages app in More options, Default apps.");
        }
        return screen;
    }
    private static void updateSelectedCount(TextView view) {
        if (view == null) return;
        view.setText(selectedThreads.size() + " selected");
        view.setContentDescription(selectedThreads.size()
            + " conversations selected");
    }
    private static int deleteSelectedThreads(MainActivity act) {
        int deleted = 0;
        for (String address
                : new ArrayList<String>(selectedThreads)) {
            try {
                deleted += act.getContentResolver().delete(
                    Telephony.Sms.CONTENT_URI,
                    Telephony.Sms.ADDRESS + "=?",
                    new String[]{address});
            } catch (Exception ignored) {}
        }
        invalidateThreadsCache();
        return deleted;
    }
    /** Leave selection after a More-options action: back to
     *  the same list, selection cleared, result announced. */
    private static void finishSelection(final MainActivity act,
            final String query, final int folder, String message) {
        selectingThreads = false;
        selectedThreads.clear();
        act.navBack();
        act.replaceCurrent(messagesScreen(act, query, folder));
        if (message != null && !message.isEmpty()) {
            act.announceCurrent(message);
        }
    }
    private static int markSelectedRead(MainActivity act,
            boolean read) {
        int changed = 0;
        for (String address : selectedThreads) {
            try {
                ContentValues values = new ContentValues();
                values.put(Telephony.Sms.READ, read ? 1 : 0);
                changed += act.getContentResolver().update(
                    Telephony.Sms.Inbox.CONTENT_URI, values,
                    Telephony.Sms.ADDRESS + "=?",
                    new String[]{address});
            } catch (Exception ignored) {}
        }
        invalidateThreadsCache();
        return changed;
    }
    /**
     * Top-right More options in SIM selection mode (owner
     * order 2026-12-25). Exactly one selected: that
     * conversation's own options first. Bulk actions that
     * genuinely apply to many follow. Nothing here covers
     * the list, so selection can always continue by Back.
     */
    private static Ui.Screen selectionOptionsScreen(
            final MainActivity act, final String query,
            final int folder,
            final List<SmsThread> visibleThreads) {
        final Ui.Screen options = new Ui.Screen(act,
            "More options");
        options.line(selectedThreads.size()
            + " conversations selected.");
        SmsThread single = null;
        if (selectedThreads.size() == 1) {
            String only = selectedThreads.iterator().next();
            for (SmsThread t : visibleThreads) {
                if (only.equals(t.address)) single = t;
            }
            if (single == null) {
                single = new SmsThread();
                single.address = only;
                single.name = contactNameFor(act, only);
                single.body = "";
            }
        }
        if (single != null) {
            final SmsThread one = single;
            options.subheadingStop(identityCountryLast(act,
                one.name, one.address, ""));
            options.button("Open conversation", new Ui.Action() {
                public void run() {
                    selectingThreads = false;
                    selectedThreads.clear();
                    act.replaceCurrent(
                        threadScreen(act, one.address, ""));
                }
            });
            options.button("Voice call", new Ui.Action() {
                public void run() {
                    callWithSimChoice(act, one.address, false);
                }
            });
            options.button("Copy number", new Ui.Action() {
                public void run() {
                    copyText(act, one.address, "Number copied.");
                }
            });
            final boolean muted = smsAddressSet(act, "sms_muted")
                .contains(one.address);
            options.button(muted ? "Unmute conversation"
                    : "Mute conversation", new Ui.Action() {
                public void run() {
                    Set<String> set =
                        smsAddressSet(act, "sms_muted");
                    if (muted) set.remove(one.address);
                    else set.add(one.address);
                    putSmsAddressSet(act, "sms_muted", set);
                    finishSelection(act, query, folder, muted
                        ? "Conversation unmuted. Its messages "
                            + "will notify again."
                        : "Conversation muted. Muted "
                            + "conversations give no notification.");
                }
            });
            options.button(folder == 1
                    ? "Unarchive conversation"
                    : "Archive conversation", new Ui.Action() {
                public void run() {
                    Set<String> set =
                        smsAddressSet(act, "sms_archived");
                    if (folder == 1) set.remove(one.address);
                    else set.add(one.address);
                    putSmsAddressSet(act, "sms_archived", set);
                    finishSelection(act, query, folder, folder == 1
                        ? "Conversation unarchived."
                        : "Conversation archived.");
                }
            });
            final boolean blocked = isBlocked(act, one.address);
            options.button(blocked ? "Unblock this number"
                    : "Block this number", new Ui.Action() {
                public void run() {
                    boolean ok = blocked
                        ? unblockNumber(act, one.address)
                        : blockNumber(act, one.address);
                    finishSelection(act, query, folder, ok
                        ? (blocked ? "Number unblocked."
                            : "Number blocked.")
                        : "Blocking works when BCW Phone is the "
                            + "default phone or messages app. "
                            + "Set it in More options, Default "
                            + "apps.");
                }
            });
            if (folder != 2) {
                options.button("Report spam and block",
                    new Ui.Action() {
                    public void run() {
                        Set<String> set =
                            smsAddressSet(act, "sms_spam");
                        set.add(one.address);
                        blockNumber(act, one.address);
                        putSmsAddressSet(act, "sms_spam", set);
                        finishSelection(act, query, folder,
                            "Conversation moved to Spam and "
                                + "blocked, and the number is "
                                + "blocked on this phone.");
                    }
                });
            }
            options.button("Delete this conversation",
                new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return confirmScreen(act,
                                "Delete conversation?",
                                "All SIM messages with "
                                    + identityCountryLast(act,
                                        one.name, one.address, "")
                                    + " will be deleted. This "
                                    + "works when BCW Phone is "
                                    + "the default messages app.",
                                "Delete conversation",
                                new Ui.Action() {
                                public void run() {
                                    int deleted =
                                        deleteSelectedThreads(act);
                                    selectingThreads = false;
                                    selectedThreads.clear();
                                    act.navBack();
                                    act.navBack();
                                    act.replaceCurrent(
                                        messagesScreen(act, query,
                                            folder));
                                    act.announceCurrent(deleted > 0
                                        ? "Conversation deleted."
                                        : "Messages could not be "
                                            + "deleted. Make BCW "
                                            + "Phone the default "
                                            + "messages app first.");
                                }
                            });
                        }
                    });
                }
            });
            options.subheadingStop("Selected conversations");
        }
        options.button("Mark selected as read", new Ui.Action() {
            public void run() {
                markSelectedRead(act, true);
                finishSelection(act, query, folder,
                    "Selected conversations marked as read.");
            }
        });
        options.button("Mark selected as unread", new Ui.Action() {
            public void run() {
                int changed = markSelectedRead(act, false);
                finishSelection(act, query, folder, changed > 0
                    ? "Selected conversations marked as unread."
                    : "Unread could not be marked. Make BCW "
                        + "Phone the default messages app first.");
            }
        });
        options.button(folder == 1 ? "Unarchive selected"
                : "Archive selected", new Ui.Action() {
            public void run() {
                Set<String> set =
                    smsAddressSet(act, "sms_archived");
                if (folder == 1) set.removeAll(selectedThreads);
                else set.addAll(selectedThreads);
                putSmsAddressSet(act, "sms_archived", set);
                finishSelection(act, query, folder, folder == 1
                    ? "Selected conversations unarchived."
                    : "Selected conversations archived.");
            }
        });
        options.button("Mute or unmute selected", new Ui.Action() {
            public void run() {
                Set<String> set = smsAddressSet(act, "sms_muted");
                for (String address : selectedThreads) {
                    if (set.contains(address)) set.remove(address);
                    else set.add(address);
                }
                putSmsAddressSet(act, "sms_muted", set);
                finishSelection(act, query, folder,
                    "Mute changed for the selected "
                        + "conversations. Muted conversations "
                        + "give no notification.");
            }
        });
        if (folder == 2) {
            options.button("Not spam, unblock selected",
                new Ui.Action() {
                public void run() {
                    Set<String> set =
                        smsAddressSet(act, "sms_spam");
                    for (String address : selectedThreads) {
                        set.remove(address);
                        unblockNumber(act, address);
                    }
                    putSmsAddressSet(act, "sms_spam", set);
                    finishSelection(act, query, folder,
                        "Selected conversations are no longer "
                            + "spam and are unblocked.");
                }
            });
        } else {
            options.button("Block selected numbers",
                new Ui.Action() {
                public void run() {
                    int blockedCount = 0;
                    for (String address : selectedThreads) {
                        if (blockNumber(act, address)) {
                            blockedCount++;
                        }
                    }
                    finishSelection(act, query, folder,
                        blockedCount > 0
                            ? "Selected numbers blocked."
                            : "Blocking works when BCW Phone is "
                                + "the default phone or messages "
                                + "app. Set it in More options, "
                                + "Default apps.");
                }
            });
            options.button("Report spam and block selected",
                new Ui.Action() {
                public void run() {
                    Set<String> set =
                        smsAddressSet(act, "sms_spam");
                    for (String address : selectedThreads) {
                        set.add(address);
                        blockNumber(act, address);
                    }
                    putSmsAddressSet(act, "sms_spam", set);
                    finishSelection(act, query, folder,
                        "Selected conversations moved to Spam "
                            + "and blocked, and the numbers are "
                            + "blocked on this phone.");
                }
            });
        }
        options.button("Delete selected conversations",
            new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return confirmScreen(act,
                            "Delete selected conversations?",
                            selectedThreads.size()
                                + " selected conversations and "
                                + "all their SIM messages will "
                                + "be deleted. This works when "
                                + "BCW Phone is the default "
                                + "messages app.",
                            "Delete selected", new Ui.Action() {
                            public void run() {
                                int deleted =
                                    deleteSelectedThreads(act);
                                selectingThreads = false;
                                selectedThreads.clear();
                                act.navBack();
                                act.navBack();
                                act.replaceCurrent(messagesScreen(
                                    act, query, folder));
                                act.announceCurrent(deleted > 0
                                    ? "Selected conversations "
                                        + "deleted."
                                    : "Messages could not be "
                                        + "deleted. Make BCW "
                                        + "Phone the default "
                                        + "messages app first.");
                            }
                        });
                    }
                });
            }
        });
        options.button("Stop selecting", new Ui.Action() {
            public void run() {
                finishSelection(act, query, folder,
                    "Selection stopped. Messages.");
            }
        });
        options.button("Back to selecting", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        return options;
    }
    private static Ui.Screen newMessageScreen(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "New message");
        final EditText to = screen.field("To, phone number",
            Ui.INPUT_PHONE);
        screen.button("Choose from contacts", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return pickContactScreen(act, new Ui.Action() {
                            public void run() {}
                        }, to);
                    }
                });
            }
        });
        final EditText body = screen.field("Message", Ui.INPUT_MULTILINE);
        addSendSmsButton(act, screen, to, body);
        return screen;
    }
    private static Ui.Screen pickContactScreen(final MainActivity act,
            Ui.Action unused, final EditText target) {
        Ui.Screen screen = new Ui.Screen(act, "Choose contact");
        List<Contact> cached = contactsCache;
        for (final Contact c
                : cached != null ? cached : loadContacts(act)) {
            screen.button(c.name + ", " + countryNumber(act, c.number),
                new Ui.Action() {
                    public void run() {
                        target.setText(c.number);
                        act.navBack();
                    }
                });
        }
        return screen;
    }
    // Owner design 2026-12-24: one Send button at the right of
    // the message edit box, like the other BCW chats (visible
    // "Send", spoken "Send message"; swipe order edit box then
    // Send). Tapping Send on a dual-SIM phone asks which SIM;
    // on a single-SIM phone it sends directly, no chooser.
    private static void addSendSmsButton(final MainActivity act,
            final Ui.Screen screen, final EditText to,
            final EditText body) {
        Ui.composeRow(act, screen, body,
            sendSmsButton(act, screen, to, body));
    }
    private static Button sendSmsButton(final MainActivity act,
            final Ui.Screen screen, final EditText to,
            final EditText body) {
        Button send = Ui.barButton(act, "Send message",
            new Ui.Action() {
                public void run() {
                    final String number =
                        to.getText().toString().trim();
                    final String text = body.getText().toString();
                    if (number.isEmpty()) {
                        screen.err("Write the phone number first.");
                        return;
                    }
                    if (text.trim().isEmpty()) {
                        screen.err("Write the message first.");
                        return;
                    }
                    final List<Sim> simList = sims(act);
                    if (simList.size() <= 1) {
                        int slot = prefInt(act,
                            "default_sim_messages", 0);
                        doSendSms(act, screen, number, text, slot);
                        return;
                    }
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            Ui.Screen choose = new Ui.Screen(act,
                                "Send with which SIM?");
                            for (final Sim sim : simList) {
                                choose.button("Send with SIM "
                                        + sim.slot
                                        + (sim.label.isEmpty() ? ""
                                            : ", " + sim.label),
                                    new Ui.Action() {
                                        public void run() {
                                            act.navBack();
                                            doSendSms(act, screen,
                                                number, text,
                                                sim.slot);
                                        }
                                    });
                            }
                            choose.button("Cancel", new Ui.Action() {
                                public void run() { act.navBack(); }
                            });
                            return choose;
                        }
                    });
                }
            });
        return send;
    }
    private static void doSendSms(final MainActivity act,
            final Ui.Screen screen, final String number,
            final String body, final int slot) {
        if (number.isEmpty()) {
            screen.err("Write the phone number first.");
            return;
        }
        if (body.trim().isEmpty()) {
            screen.err("Write the message first.");
            return;
        }
        act.requestNativePermission(Manifest.permission.SEND_SMS,
            new Runnable() {
                public void run() {
                    if (!act.hasPermission(Manifest.permission.SEND_SMS)) {
                        screen.err("SMS permission was not allowed, so "
                            + "the message was not sent.");
                        return;
                    }
                    boolean ok = sendSms(act, number, body, slot);
                    if (ok) {
                        screen.ok("Message sent.");
                        act.replaceCurrent(threadScreen(act, number, ""));
                    } else {
                        screen.err("The message was not sent. Check "
                            + "balance and signal, then try again.");
                    }
                }
            });
    }
    private static final Pattern CODE_PATTERN =
        Pattern.compile("\\b(\\d{4,8})\\b");
    static String verificationCode(String body) {
        if (body == null) return "";
        String lower = body.toLowerCase(Locale.ROOT);
        if (!(lower.contains("code") || lower.contains("otp")
                || lower.contains("verification")
                || lower.contains("کوڈ"))) {
            return "";
        }
        Matcher m = CODE_PATTERN.matcher(body);
        return m.find() ? m.group(1) : "";
    }
    // SIM conversation like BCW online chat (owner 2026-12-24):
    // fixed header (Back, person, More options), messages scroll
    // in the middle oldest at top and newest just above the edit
    // box, edit box fixed at the bottom with Send at its right.
    // Swipe forward goes to newer messages then the edit box;
    // swipe back goes to older. Open focus: first unread
    // message, otherwise the edit box at the latest message.
    /** SIM conversation currently open: no popup/notification
     *  for its new messages while inside it (owner 2026-12-24). */
    public static volatile String openSmsAddress = "";
    private static Ui.Screen threadScreen(final MainActivity act,
            final String address, final String draft) {
        openSmsAddress = address;
        BcwSms.clearForAddress(act, address);
        final String name = contactNameFor(act, address);
        final Ui.Screen screen = new Ui.Screen(act,
            identity(act, name, address));
        // Voice call and Delete on the same header line as the
        // name (owner 2026-12-24), no extra screen space.
        Button voiceCall = Ui.barButton(act, "Voice call",
            new Ui.Action() {
                public void run() {
                    callWithSimChoice(act, address, false);
                }
            });
        voiceCall.setText("Voice call");
        screen.setHeaderRight(voiceCall);
        Button deleteConversation = Ui.barButton(act,
            "Delete this conversation", new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return confirmScreen(act,
                                "Delete conversation?",
                                "All SIM messages with "
                                    + identity(act, name, address)
                                    + " will be deleted. This works "
                                    + "when BCW Phone is the "
                                    + "default messages app.",
                                "Delete conversation",
                                new Ui.Action() {
                                    public void run() {
                                        int deleted = 0;
                                        invalidateThreadsCache();
                                        try {
                                            deleted = act
                                                .getContentResolver()
                                                .delete(
                                                    Telephony.Sms
                                                        .CONTENT_URI,
                                                    Telephony.Sms.ADDRESS
                                                        + "=?",
                                                    new String[]{address});
                                        } catch (Exception ignored) {}
                                        act.navBack();
                                        if (deleted > 0) {
                                            act.navBack();
                                            act.announceCurrent(
                                                "Conversation deleted.");
                                        } else {
                                            act.announceCurrent(
                                                "Messages could not be "
                                                + "deleted. Make BCW "
                                                + "Phone the default "
                                                + "messages app first.");
                                        }
                                    }
                                });
                        }
                    });
                }
            });
        deleteConversation.setText("Delete");
        screen.setHeaderRight(deleteConversation);
        List<String[]> messages = new ArrayList<String[]>();
        Cursor c = null;
        try {
            c = act.getContentResolver().query(Telephony.Sms.CONTENT_URI,
                new String[]{Telephony.Sms.BODY, Telephony.Sms.DATE,
                    Telephony.Sms.TYPE, Telephony.Sms.READ,
                    Telephony.Sms._ID},
                Telephony.Sms.ADDRESS + "=?", new String[]{address},
                Telephony.Sms.DATE + " ASC");
            while (c != null && c.moveToNext()) {
                messages.add(new String[]{
                    c.getString(0) == null ? "" : c.getString(0),
                    String.valueOf(c.getLong(1)),
                    String.valueOf(c.getInt(2)),
                    String.valueOf(c.getInt(3)),
                    String.valueOf(c.getLong(4))});
            }
        } catch (Exception ignored) {
        } finally { if (c != null) c.close(); }
        if (messages.size() > 200) {
            messages = messages.subList(messages.size() - 200,
                messages.size());
        }
        // Mark read where Android allows (default messages app),
        // after the unread state above was captured for focus.
        try {
            ContentValues values = new ContentValues();
            values.put(Telephony.Sms.READ, 1);
            act.getContentResolver().update(Telephony.Sms.Inbox.CONTENT_URI,
                values, Telephony.Sms.ADDRESS + "=?",
                new String[]{address});
        } catch (Exception ignored) {}
        if (messages.isEmpty()) screen.line("No messages yet.");
        String lastDay = "";
        View firstUnread = null;
        for (final String[] message : messages) {
            long date = Long.parseLong(message[1]);
            String day = dayLabel(date);
            if (!day.equals(lastDay)) {
                screen.subheadingStop(day).setLayoutParams(
                    Ui.matchWrapParams(act, 12));
                lastDay = day;
            }
            boolean mine = Integer.parseInt(message[2])
                == Telephony.Sms.MESSAGE_TYPE_SENT;
            String label = (mine ? "You" : (name.isEmpty()
                    ? countryNumber(act, address) : name))
                + ", " + timeOnly(date) + ". " + message[0];
            Button item = Ui.compactListItem(act,
                screen.button(label, new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return smsDetailScreen(act, address,
                                    message);
                            }
                        });
                    }
                }));
            // Long press one message: Copy, Forward, Delete
            // (owner 2026-12-24).
            item.setOnLongClickListener(
                new View.OnLongClickListener() {
                public boolean onLongClick(View v) {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            Ui.Screen options = new Ui.Screen(act,
                                "Message options");
                            options.line(message[0]);
                            options.button("Copy message",
                                new Ui.Action() {
                                public void run() {
                                    copyText(act, message[0],
                                        "Message copied.");
                                    act.navBack();
                                }
                            });
                            options.button("Forward message",
                                new Ui.Action() {
                                public void run() {
                                    act.replaceCurrent(
                                        forwardSmsScreen(act,
                                            message[0]));
                                }
                            });
                            addSmsMessageActions(act, options,
                                address, message[0], message[4],
                                Long.parseLong(message[1]),
                                Integer.parseInt(message[2]),
                                Integer.parseInt(message[3]));
                            options.button("Delete this message",
                                new Ui.Action() {
                                public void run() {
                                    act.navShow(new Ui.Factory() {
                                        public Ui.Screen create() {
                                            return confirmScreen(act,
                                                "Delete this message?",
                                                "Only this SIM "
                                                    + "message will be "
                                                    + "deleted. This "
                                                    + "works when BCW "
                                                    + "Phone is the "
                                                    + "default messages "
                                                    + "app.",
                                                "Delete message",
                                                new Ui.Action() {
                                                public void run() {
                                                    int deleted = 0;
                                                    invalidateThreadsCache();
                                                    try {
                                                        deleted = act
                                                            .getContentResolver()
                                                            .delete(
                                                                Telephony.Sms.CONTENT_URI,
                                                                Telephony.Sms._ID + "=?",
                                                                new String[]{message[4]});
                                                    } catch (Exception ignored) {}
                                                    act.navBack();
                                                    act.navBack();
                                                    if (deleted > 0) {
                                                        act.replaceCurrent(
                                                            threadScreen(
                                                                act,
                                                                address,
                                                                ""));
                                                        act.announceCurrent(
                                                            "Message deleted.");
                                                    } else {
                                                        act.announceCurrent(
                                                            "Message could "
                                                            + "not be "
                                                            + "deleted. "
                                                            + "Make BCW "
                                                            + "Phone the "
                                                            + "default "
                                                            + "messages "
                                                            + "app first.");
                                                    }
                                                }
                                            });
                                        }
                                    });
                                }
                            });
                            options.button("Cancel",
                                new Ui.Action() {
                                public void run() { act.navBack(); }
                            });
                            return options;
                        }
                    });
                    return true;
                }
            });
            if (firstUnread == null && !mine
                    && "0".equals(message[3])) {
                firstUnread = item;
            }
            final String code = verificationCode(message[0]);
            if (!code.isEmpty()) {
                Ui.compactListItem(act, screen.button(
                    "Copy verification code " + code,
                    new Ui.Action() {
                        public void run() {
                            copyText(act, code, "Code copied.");
                        }
                    }));
            }
        }
        screen.placeStatus();
        // Fixed bottom bar, same pattern as Public chat: edit box
        // left, Send at its right, always just above the phone
        // navigation buttons.
        final EditText body = Ui.makeField(act, "Write a message",
            Ui.INPUT_MULTILINE);
        body.setMinLines(1);
        body.setMaxLines(4);
        if (draft != null && !draft.isEmpty()) body.setText(draft);
        final EditText to = new EditText(act);
        to.setText(address);
        LinearLayout bar = new LinearLayout(act);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setBackgroundColor(Ui.bgColor(act));
        LinearLayout composeRow = Ui.barRow(act);
        composeRow.addView(body, Ui.barParams(act, 2f));
        composeRow.addView(sendSmsButton(act, screen, to, body),
            Ui.barParams(act, 0.7f));
        bar.addView(composeRow);
        screen.bottomBar = bar;
        if (firstUnread != null) {
            Ui.focusView(firstUnread);
        } else {
            act.scrollToBottom();
            Ui.focusView(body);
        }
        screen.onHide = new Runnable() {
            public void run() {
                if (address.equals(openSmsAddress)) {
                    openSmsAddress = "";
                }
            }
        };
        screen.onResume = new Runnable() {
            public void run() {
                openSmsAddress = address;
                // Returning to the open conversation (from
                // another app, or after the process was
                // restarted) clears its shade notification
                // too, not only first opening it
                // (owner order 2026-12-26).
                BcwSms.clearForAddress(act, address);
            }
        };
        return screen;
    }
    /** One-message facilities (owner 2026-12-24): copy code,
     *  link and number, share, details, mark unread, remind. */
    private static void addSmsMessageActions(
            final MainActivity act, Ui.Screen screen,
            final String address, final String body,
            final String messageId, final long date,
            final int type, final int read) {
        final String code = verificationCode(body);
        if (!code.isEmpty()) {
            screen.button("Copy verification code " + code,
                new Ui.Action() {
                public void run() {
                    copyText(act, code, "Code copied.");
                }
            });
        }
        final String link = smsLink(body);
        if (!link.isEmpty()) {
            screen.button("Copy link", new Ui.Action() {
                public void run() {
                    copyText(act, link, "Link copied.");
                }
            });
            screen.button("Open link", new Ui.Action() {
                public void run() {
                    try {
                        String url = link.startsWith("www.")
                            ? "https://" + link : link;
                        act.startActivity(new Intent(
                            Intent.ACTION_VIEW, Uri.parse(url)));
                    } catch (Exception e) {
                        act.announceCurrent(
                            "The link did not open.");
                    }
                }
            });
        }
        screen.button("Copy number", new Ui.Action() {
            public void run() {
                copyText(act, address, "Number copied.");
            }
        });
        screen.button("Share message", new Ui.Action() {
            public void run() { shareText(act, body); }
        });
        screen.button("Message details", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        Ui.Screen d = new Ui.Screen(act,
                            "Message details");
                        boolean mine = type
                            == Telephony.Sms.MESSAGE_TYPE_SENT;
                        d.line(mine ? "Sent to "
                                + identity(act,
                                    contactNameFor(act, address),
                                    address)
                            : "From " + identity(act,
                                contactNameFor(act, address),
                                address));
                        d.line("Date: " + dateTime(date));
                        d.line(mine ? "Sent message"
                            : read == 0 ? "Received, unread"
                            : "Received, read");
                        d.line("Characters: " + body.length());
                        d.line(body);
                        return d;
                    }
                });
            }
        });
        if (type != Telephony.Sms.MESSAGE_TYPE_SENT) {
            screen.button("Mark as unread", new Ui.Action() {
                public void run() {
                    int changed = 0;
                    try {
                        ContentValues values = new ContentValues();
                        values.put(Telephony.Sms.READ, 0);
                        changed = act.getContentResolver().update(
                            Telephony.Sms.CONTENT_URI, values,
                            Telephony.Sms._ID + "=?",
                            new String[]{messageId});
                    } catch (Exception ignored) {}
                    act.announceCurrent(changed > 0
                        ? "Message marked as unread."
                        : "Unread could not be marked. Make BCW "
                            + "Phone the default messages app "
                            + "first.");
                }
            });
        }
        screen.button("Remind me about this message",
            new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        Ui.Screen r = new Ui.Screen(act,
                            "Remind me");
                        r.line("A notification will remind you "
                            + "about this message.");
                        final String[] labels = {
                            "Remind in 1 hour",
                            "Remind in 3 hours",
                            "Remind tomorrow morning"};
                        for (int i = 0; i < labels.length; i++) {
                            final int which = i;
                            r.button(labels[i], new Ui.Action() {
                                public void run() {
                                    long when;
                                    if (which == 0) {
                                        when = System
                                            .currentTimeMillis()
                                            + 3600000L;
                                    } else if (which == 1) {
                                        when = System
                                            .currentTimeMillis()
                                            + 10800000L;
                                    } else {
                                        Calendar c =
                                            Calendar.getInstance();
                                        c.add(Calendar.DAY_OF_YEAR, 1);
                                        c.set(Calendar.HOUR_OF_DAY, 9);
                                        c.set(Calendar.MINUTE, 0);
                                        c.set(Calendar.SECOND, 0);
                                        when = c.getTimeInMillis();
                                    }
                                    scheduleSmsReminder(act,
                                        address, body, when);
                                    act.navBack();
                                    act.announceCurrent(
                                        "Reminder set for "
                                            + dateTime(when) + ".");
                                }
                            });
                        }
                        r.button("Cancel", new Ui.Action() {
                            public void run() { act.navBack(); }
                        });
                        return r;
                    }
                });
            }
        });
    }
    private static Ui.Screen forwardSmsScreen(final MainActivity act,
            final String body) {
        Ui.Screen s = new Ui.Screen(act, "Forward message");
        final EditText to = s.field("To, phone number",
            Ui.INPUT_PHONE);
        final EditText text = s.field("Message",
            Ui.INPUT_MULTILINE);
        text.setText(body);
        addSendSmsButton(act, s, to, text);
        return s;
    }
    private static Ui.Screen smsDetailScreen(final MainActivity act,
            final String address, final String[] message) {
        final String body = message[0];
        final String messageId = message[4];
        Ui.Screen screen = new Ui.Screen(act, "Message");
        screen.line(body);
        addSmsMessageActions(act, screen, address, body, messageId,
            Long.parseLong(message[1]),
            Integer.parseInt(message[2]),
            Integer.parseInt(message[3]));
        screen.button("Copy message", new Ui.Action() {
            public void run() { copyText(act, body, "Message copied."); }
        });
        screen.button("Forward message", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return forwardSmsScreen(act, body);
                    }
                });
            }
        });
        screen.button("Delete this message", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return confirmScreen(act,
                            "Delete this message?",
                            "Only this SIM message will be deleted. "
                                + "This works when BCW Phone is "
                                + "the default messages app.",
                            "Delete message", new Ui.Action() {
                                public void run() {
                                    int deleted = 0;
                                    invalidateThreadsCache();
                                    try {
                                        deleted = act
                                            .getContentResolver()
                                            .delete(
                                                Telephony.Sms.CONTENT_URI,
                                                Telephony.Sms._ID + "=?",
                                                new String[]{messageId});
                                    } catch (Exception ignored) {}
                                    act.navBack();
                                    if (deleted > 0) {
                                        act.replaceCurrent(
                                            threadScreen(act, address,
                                                ""));
                                        act.announceCurrent(
                                            "Message deleted.");
                                    } else {
                                        act.announceCurrent(
                                            "Message could not be "
                                            + "deleted. Make BCW Phone "
                                            + "the default messages "
                                            + "app first.");
                                    }
                                }
                            });
                    }
                });
            }
        });
        return screen;
    }

    // ---------- Keypad ----------
    // Owner 2026-12-23 23:05: the dialer is a FIXED layout. The
    // whole screen never scrolls or moves. As digits are entered,
    // matching numbers from contacts and the call log appear in
    // one small window above the keys; only that window's results
    // move when swiping through them. Bottom row: Delete below
    // star, beside it SIM 1 call, beside it SIM 2 call.
    // Preloaded matching index: {name, number, digits, label}.
    // Built in the background when BCW Phone/keypad opens, so a
    // digit press only filters memory (owner 2026-12-24: digit
    // press froze screen + TalkBack because every keystroke ran
    // contacts + 300-row call-log queries on the UI thread).
    private static volatile List<String[]> keypadIndex;
    private static volatile long keypadIndexAt;
    private static volatile boolean keypadIndexLoading;
    private static int suggestionGeneration;

    static void preloadKeypadIndex(final Context ctx) {
        if (keypadIndexLoading) return;
        if (keypadIndex != null
                && System.currentTimeMillis() - keypadIndexAt < 60000) {
            return;
        }
        keypadIndexLoading = true;
        final Context app = ctx.getApplicationContext();
        BG.execute(new Runnable() {
            public void run() {
                try {
                    List<String[]> index = new ArrayList<String[]>();
                    java.util.HashSet<String> seen =
                        new java.util.HashSet<String>();
                    try {
                        for (Contact c : loadContacts(app)) {
                            for (String num : c.numbers) {
                                String d = digitsOnly(num);
                                if (!d.isEmpty() && seen.add(d)) {
                                    index.add(new String[]{c.name, num,
                                        d, identity(app, c.name, num)});
                                }
                            }
                        }
                    } catch (Exception ignored) {}
                    try {
                        for (CallRow r : callLog(app, 300, false)) {
                            String d = digitsOnly(r.number);
                            if (!d.isEmpty() && seen.add(d)) {
                                index.add(new String[]{r.name, r.number,
                                    d, identity(app, r.name, r.number)});
                            }
                        }
                    } catch (Exception ignored) {}
                    keypadIndex = index;
                    keypadIndexAt = System.currentTimeMillis();
                } finally {
                    keypadIndexLoading = false;
                }
            }
        });
    }

    private static void fillSuggestions(final MainActivity act,
            final LinearLayout box, final EditText number,
            final String query) {
        final int generation = ++suggestionGeneration;
        final String q = digitsOnly(query);
        if (q.isEmpty()) {
            paintSuggestionHint(act, box,
                "Matching contacts and calls will show here.");
            return;
        }
        preloadKeypadIndex(act);
        // Filter off the UI thread; stale generations dropped, so
        // fast typing coalesces and TalkBack never queues behind
        // a query. Results paint only when ready.
        BG.execute(new Runnable() {
            public void run() {
                List<String[]> index = keypadIndex;
                int waited = 0;
                while (index == null && waited < 40) {
                    try { Thread.sleep(50); }
                    catch (Exception ignored) {}
                    index = keypadIndex;
                    waited++;
                }
                final List<String[]> hits = new ArrayList<String[]>();
                if (index != null) {
                    for (String[] e : index) {
                        if (e[2].contains(q)) {
                            hits.add(e);
                            if (hits.size() >= 30) break;
                        }
                    }
                }
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (generation != suggestionGeneration) return;
                        if (!q.equals(digitsOnly(
                                number.getText().toString()))) return;
                        box.removeAllViews();
                        if (hits.isEmpty()) {
                            paintSuggestionHint(act, box,
                                "No matching contact or call.");
                            return;
                        }
                        for (final String[] hit : hits) {
                            final String label = hit[3];
                            Button b = Ui.makeButton(act, label, 0,
                                new Ui.Action() {
                                public void run() {
                                    number.setText(hit[1]);
                                    number.setSelection(
                                        number.getText().length());
                                    act.announceCurrent(label);
                                }
                            });
                            b.setSingleLine(true);
                            b.setMaxLines(1);
                            b.setTextSize(16);
                            b.setMinHeight(Ui.dp(act, 52));
                            LinearLayout.LayoutParams lp =
                                new LinearLayout.LayoutParams(
                                    LinearLayout.LayoutParams
                                        .MATCH_PARENT,
                                    LinearLayout.LayoutParams
                                        .WRAP_CONTENT);
                            lp.topMargin = Ui.dp(act, 4);
                            box.addView(b, lp);
                        }
                    }
                });
            }
        });
    }
    private static void paintSuggestionHint(MainActivity act,
            LinearLayout box, String text) {
        box.removeAllViews();
        TextView hint = new TextView(act);
        hint.setText(text);
        hint.setTextSize(14);
        hint.setFocusable(false);
        hint.setImportantForAccessibility(
            View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        box.addView(hint);
    }

    private static void switchCallMode(MainActivity act,
            boolean video, java.util.List<Button> simButtons,
            java.util.List<String> simLabels, Button switchBtn) {
        for (int i = 0; i < simButtons.size(); i++) {
            String label = simLabels.get(i);
            simButtons.get(i).setContentDescription(video
                ? "Video " + label.substring(0, 1).toLowerCase(
                    java.util.Locale.ROOT) + label.substring(1)
                : label);
        }
        if (switchBtn != null) {
            String label = video ? "Switch to audio call"
                : "Switch to video call";
            switchBtn.setText(label);
            switchBtn.setContentDescription(label);
        }
        act.announceCurrent(video
            ? "Video call. SIM buttons will make video calls."
            : "Audio call. SIM buttons will make audio calls.");
    }

    private static Ui.Screen keypadScreen(final MainActivity act,
            final String initial, final boolean addCall) {
        final Ui.Screen screen = new Ui.Screen(act, "BCW Phone");
        screen.fixedLayout = true;
        screen.root.setPadding(Ui.dp(act, 12), Ui.dp(act, 4),
            Ui.dp(act, 12), Ui.dp(act, 4));
        if (!addCall) {
            topActions(act, screen, false, TAB_KEYPAD);
            addTabs(act, screen, TAB_KEYPAD);
        }
        TextView heading = screen.subheadingStop(
            addCall ? "Add call" : "Keypad");
        heading.setTextSize(18);
        // Number field with Clear beside it (fixed row).
        TextView label = new TextView(act);
        label.setText("Phone number");
        label.setTextSize(15);
        label.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        label.setFocusable(true);
        screen.add(label, 6);
        LinearLayout numberRow = new LinearLayout(act);
        numberRow.setOrientation(LinearLayout.HORIZONTAL);
        final EditText number = new EditText(act);
        number.setInputType(Ui.INPUT_PHONE);
        number.setTextSize(20);
        number.setSingleLine(true);
        number.setContentDescription("Phone number");
        number.setSoundEffectsEnabled(true);
        numberRow.addView(number, new LinearLayout.LayoutParams(0,
            Ui.dp(act, 56), 1f));
        Button clear = Ui.makeButton(act, "Clear number", 0,
            new Ui.Action() {
                public void run() { number.setText(""); }
            });
        clear.setText("Clear");
        clear.setSingleLine(true);
        clear.setTextSize(16);
        LinearLayout.LayoutParams clearLp =
            new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                Ui.dp(act, 56));
        clearLp.leftMargin = Ui.dp(act, 6);
        numberRow.addView(clear, clearLp);
        screen.add(numberRow, 4);
        // Small fixed window for matching contacts / call log.
        // Only this window scrolls; the dialpad never moves.
        ScrollView window = new ScrollView(act);
        final LinearLayout suggestions = new LinearLayout(act);
        suggestions.setOrientation(LinearLayout.VERTICAL);
        window.addView(suggestions);
        LinearLayout.LayoutParams windowLp =
            new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                Ui.dp(act, 118));
        windowLp.topMargin = Ui.dp(act, 6);
        screen.root.addView(window, windowLp);
        preloadKeypadIndex(act);
        paintSuggestionHint(act, suggestions,
            "Matching contacts and calls will show here.");
        number.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence t, int a,
                    int b, int c) {}
            public void onTextChanged(CharSequence t, int a,
                    int b, int c) {}
            public void afterTextChanged(Editable t) {
                fillSuggestions(act, suggestions, number,
                    t == null ? "" : t.toString());
            }
        });
        String[][] keys = {
            {"1", ""}, {"2", "ABC"}, {"3", "DEF"},
            {"4", "GHI"}, {"5", "JKL"}, {"6", "MNO"},
            {"7", "PQRS"}, {"8", "TUV"}, {"9", "WXYZ"},
            {"*", ""}, {"0", "plus, hold for plus"}, {"#", ""},
        };
        for (int row = 0; row < 4; row++) {
            LinearLayout line = new LinearLayout(act);
            line.setOrientation(LinearLayout.HORIZONTAL);
            for (int col = 0; col < 3; col++) {
                final String[] key = keys[row * 3 + col];
                String keyLabel = key[1].isEmpty() ? key[0]
                    : key[0] + ", " + key[1];
                Button b = Ui.makeButton(act, keyLabel, 0,
                    new Ui.Action() {
                        public void run() {
                            // BCW dialpad tone, fixed always
                            // (owner approved 2026-12-24, no
                            // Off setting), from the protected
                            // pack. No explicit announce: the
                            // click itself speaks the key once;
                            // announcing here spoke it twice.
                            ProtectedSounds.play(act,
                                "bcw_dialpad_"
                                + ("*".equals(key[0]) ? "star"
                                    : "#".equals(key[0]) ? "hash"
                                    : key[0]));
                            number.append(key[0]);
                        }
                    });
                b.setText(key[0]);
                b.setSingleLine(true);
                b.setTextSize(20);
                if ("0".equals(key[0])) {
                    b.setOnLongClickListener(
                        new View.OnLongClickListener() {
                            public boolean onLongClick(View v) {
                                if (number.getText().length() == 0) {
                                    number.append("+");
                                }
                                return true;
                            }
                        });
                }
                LinearLayout.LayoutParams lp =
                    new LinearLayout.LayoutParams(0,
                        Ui.dp(act, 56), 1f);
                lp.leftMargin = Ui.dp(act, 3);
                lp.rightMargin = Ui.dp(act, 3);
                lp.topMargin = Ui.dp(act, 5);
                line.addView(b, lp);
            }
            screen.root.addView(line,
                new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT));
        }
        // Audio/video switch (owner 2026-12-23 23:06): SIM
        // buttons make audio calls; Switch to video call makes
        // the same SIM buttons carrier SIM video calls.
        final boolean[] videoMode = {false};
        final java.util.List<Button> simButtons =
            new java.util.ArrayList<Button>();
        final java.util.List<String> simLabels =
            new java.util.ArrayList<String>();
        // Bottom row: Delete below star, SIM 1, SIM 2.
        LinearLayout bottom = new LinearLayout(act);
        bottom.setOrientation(LinearLayout.HORIZONTAL);
        Button delete = Ui.makeButton(act, "Delete last digit", 0,
            new Ui.Action() {
                public void run() {
                    String text = number.getText().toString();
                    if (!text.isEmpty()) {
                        number.setText(
                            text.substring(0, text.length() - 1));
                        number.setSelection(
                            number.getText().length());
                    }
                }
            });
        delete.setText("Delete");
        delete.setSingleLine(true);
        delete.setTextSize(16);
        LinearLayout.LayoutParams delLp =
            new LinearLayout.LayoutParams(0, Ui.dp(act, 58), 1f);
        delLp.leftMargin = Ui.dp(act, 3);
        delLp.rightMargin = Ui.dp(act, 3);
        delLp.topMargin = Ui.dp(act, 6);
        bottom.addView(delete, delLp);
        List<Sim> simList = sims(act);
        if (simList.isEmpty()) {
            Button call = Ui.makeButton(act, "Call", 0,
                new Ui.Action() {
                    public void run() {
                        callWithSimChoice(act,
                            number.getText().toString().trim(),
                            videoMode[0]);
                    }
                });
            call.setSingleLine(true);
            LinearLayout.LayoutParams lp =
                new LinearLayout.LayoutParams(0, Ui.dp(act, 58), 2f);
            lp.leftMargin = Ui.dp(act, 3);
            lp.rightMargin = Ui.dp(act, 3);
            lp.topMargin = Ui.dp(act, 6);
            bottom.addView(call, lp);
        } else {
            for (final Sim sim : simList) {
                String callLabel = "Call with SIM " + sim.slot
                    + (sim.label.isEmpty() ? "" : ", " + sim.label);
                Button call = Ui.makeButton(act, callLabel, 0,
                    new Ui.Action() {
                        public void run() {
                            placeCall(act,
                                number.getText().toString().trim(),
                                sim.slot, videoMode[0]);
                        }
                    });
                call.setText("SIM " + sim.slot);
                call.setContentDescription(callLabel);
                simButtons.add(call);
                simLabels.add(callLabel);
                call.setSingleLine(true);
                call.setTextSize(17);
                LinearLayout.LayoutParams lp =
                    new LinearLayout.LayoutParams(0,
                        Ui.dp(act, 58), 1f);
                lp.leftMargin = Ui.dp(act, 3);
                lp.rightMargin = Ui.dp(act, 3);
                lp.topMargin = Ui.dp(act, 6);
                bottom.addView(call, lp);
            }
        }
        screen.root.addView(bottom,
            new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        final Button[] switchBtn = new Button[1];
        // Settled extra actions, one compact fixed row.
        LinearLayout extra = new LinearLayout(act);
        extra.setOrientation(LinearLayout.HORIZONTAL);
        String[][] extras = {
            {"Switch to video call", "Switch to video call"},
            {"Message this number", "Message"},
            {"Add to contacts", "Add contact"},
        };
        for (final String[] item : extras) {
            Button b = Ui.makeButton(act, item[0], 0, new Ui.Action() {
                public void run() {
                    final String num =
                        number.getText().toString().trim();
                    if ("Switch to video call".equals(item[0])) {
                        videoMode[0] = !videoMode[0];
                        // handled below via switchBtn reference
                        switchCallMode(act, videoMode[0],
                            simButtons, simLabels, switchBtn[0]);
                    } else if (false) {
                    } else if ("Message this number".equals(item[0])) {
                        if (num.isEmpty()) {
                            act.announceCurrent(
                                "Write a number first.");
                            return;
                        }
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return threadScreen(act, num, "");
                            }
                        });
                    } else {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return contactEditScreen(act, null,
                                    "", num);
                            }
                        });
                    }
                }
            });
            b.setText(item[1]);
            if ("Switch to video call".equals(item[0])) {
                switchBtn[0] = b;
            }
            b.setSingleLine(true);
            b.setMaxLines(1);
            b.setTextSize(14);
            b.setPadding(Ui.dp(act, 4), Ui.dp(act, 6),
                Ui.dp(act, 4), Ui.dp(act, 6));
            LinearLayout.LayoutParams lp =
                new LinearLayout.LayoutParams(0, Ui.dp(act, 52), 1f);
            lp.leftMargin = Ui.dp(act, 3);
            lp.rightMargin = Ui.dp(act, 3);
            lp.topMargin = Ui.dp(act, 6);
            extra.addView(b, lp);
        }
        screen.root.addView(extra,
            new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        fillSuggestions(act, suggestions, number, "");
        if (initial != null && !initial.isEmpty()) {
            number.setText(initial);
            number.setSelection(number.getText().length());
        }
        return screen;
    }
    static void callWithSimChoice(final MainActivity act,
            final String number, final boolean video) {
        if (number == null || number.trim().isEmpty()) {
            act.announceCurrent("Write a number first.");
            return;
        }
        List<Sim> simList = sims(act);
        int preferred = prefInt(act, "default_sim_calls", 0);
        if (simList.size() <= 1 || preferred > 0) {
            placeCall(act, number, preferred, video);
            return;
        }
        act.navShow(new Ui.Factory() {
            public Ui.Screen create() {
                Ui.Screen screen = new Ui.Screen(act, "Choose SIM");
                screen.line(identity(act,
                    contactNameFor(act, number), number));
                for (final Sim sim : sims(act)) {
                    screen.button("Call with SIM " + sim.slot
                            + (sim.label.isEmpty()
                                ? "" : ", " + sim.label),
                        new Ui.Action() {
                            public void run() {
                                act.navBack();
                                placeCall(act, number, sim.slot, video);
                            }
                        });
                }
                return screen;
            }
        });
    }

    // ---------- More options / settings ----------
    // More options is section-specific (owner 2026-12-24):
    // Contacts items only in Contacts, messaging only in
    // Messages, call records/settings in Recents, dialling
    // items in Keypad. Default apps stays everywhere because
    // every section may need its role set.
    private static Ui.Screen moreScreen(final MainActivity act,
            final String tab) {
        Ui.Screen screen = new Ui.Screen(act, "More options");
        boolean recents = TAB_RECENTS.equals(tab);
        boolean contacts = TAB_CONTACTS.equals(tab);
        boolean messages = TAB_MESSAGES.equals(tab);
        boolean keypad = TAB_KEYPAD.equals(tab);
        if (recents) {
            screen.button("Call records", new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return callRecordsScreen(act, 0);
                        }
                    });
                }
            });
            screen.button("Recordings", new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return recordingsScreen(act, "");
                        }
                    });
                }
            });
        }
        if (contacts) {
            screen.button("Contact groups", new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return groupsScreen(act);
                        }
                    });
                }
            });
            screen.button("Select display contacts",
                new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return displayContactsScreen(act);
                        }
                    });
                }
            });
            screen.button("Import contacts", new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return importScreen(act);
                        }
                    });
                }
            });
            screen.button("Export all contacts", new Ui.Action() {
                public void run() {
                    String path = exportContacts(act,
                        loadContacts(act));
                    act.announceCurrent(path.isEmpty()
                        ? "Export did not work on this phone."
                        : "Exported to " + path);
                }
            });
            screen.button("Contact settings", new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return phoneSettingsScreen(act,
                                "contacts");
                        }
                    });
                }
            });
        }
        if (messages) {
            screen.button("Archived conversations",
                new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return messagesScreen(act, "", 1);
                        }
                    });
                }
            });
            screen.button("Spam and blocked", new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return messagesScreen(act, "", 2);
                        }
                    });
                }
            });
            screen.button("Message settings", new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return phoneSettingsScreen(act,
                                "messages");
                        }
                    });
                }
            });
        }
        if (recents || keypad) {
            screen.button("Call settings", new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return phoneSettingsScreen(act, "calls");
                        }
                    });
                }
            });
        }
        if (recents || messages || keypad) {
            screen.button("Blocked numbers", new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return blockedScreen(act);
                        }
                    });
                }
            });
        }
        screen.button("Default apps", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return defaultAppsScreen(act);
                    }
                });
            }
        });
        if (keypad) {
            screen.button("Add BCW Phone shortcut to Home screen",
                new Ui.Action() {
                public void run() { addHomeShortcut(act); }
            });
        }
        return screen;
    }
    private static Ui.Screen displayContactsScreen(
            final MainActivity act) {
        Ui.Screen screen = new Ui.Screen(act, "Select display contacts");
        screen.line("Choose which contacts show in Contacts. "
            + "Your choice stays until you change it.");
        final String[][] choices = {
            {"all", "All contacts"}, {"phone", "Phone storage"},
            {"sim", "SIM card contacts"},
        };
        for (final String[] choice : choices) {
            screen.button(choice[1], new Ui.Action() {
                public void run() {
                    putPref(act, "display_contacts", choice[0]);
                    act.navBack();
                    act.replaceCurrent(contactsScreen(act, false, ""));
                }
            });
        }
        for (final String[] account : contactAccounts(act)) {
            if (account[0].isEmpty()) continue;
            screen.button(account[0] + ", " + account[2] + " contacts",
                new Ui.Action() {
                    public void run() {
                        putPref(act, "display_contacts",
                            "account:" + account[0]);
                        act.navBack();
                        act.replaceCurrent(contactsScreen(act, false, ""));
                    }
                });
        }
        return screen;
    }
    private static Ui.Screen importScreen(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "Import contacts");
        screen.line("Contact files, vcf, found in Downloads and "
            + "Documents. Tap one to import its contacts into "
            + "your default storage.");
        List<File> files = new ArrayList<File>();
        File[] dirs = {
            Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOWNLOADS),
            Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOCUMENTS),
        };
        for (File dir : dirs) {
            try {
                File[] found = dir.listFiles();
                if (found == null) continue;
                for (File f : found) {
                    if (f.isFile() && f.getName().toLowerCase(Locale.ROOT)
                            .endsWith(".vcf")) {
                        files.add(f);
                    }
                }
            } catch (Exception ignored) {}
        }
        if (files.isEmpty()) {
            screen.line("No vcf contact file found in Downloads or "
                + "Documents. You can also open a vcf file with "
                + "BCW Phone from File Manager.");
        }
        for (final File file : files) {
            screen.button(file.getName(), new Ui.Action() {
                public void run() {
                    String text = readTextUri(act, Uri.fromFile(file));
                    int saved = importVcf(act, text);
                    screen.info(saved + " contacts imported.");
                }
            });
        }
        return screen;
    }
    private static Ui.Screen blockedScreen(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "Blocked numbers");
        List<String> blocked = new ArrayList<String>();
        Cursor c = null;
        try {
            c = act.getContentResolver().query(
                BlockedNumberContract.BlockedNumbers.CONTENT_URI,
                new String[]{BlockedNumberContract.BlockedNumbers
                    .COLUMN_ORIGINAL_NUMBER}, null, null, null);
            while (c != null && c.moveToNext()) {
                blocked.add(c.getString(0));
            }
        } catch (Exception ignored) {
        } finally { if (c != null) c.close(); }
        if (blocked.isEmpty()) screen.line("No blocked numbers.");
        for (final String number : blocked) {
            screen.button(countryNumber(act, number)
                    + ". Tap to unblock", new Ui.Action() {
                public void run() {
                    unblockNumber(act, number);
                    act.replaceCurrent(blockedScreen(act));
                }
            });
        }
        final EditText field = screen.field("Number to block",
            Ui.INPUT_PHONE);
        screen.button("Block this number", new Ui.Action() {
            public void run() {
                String number = field.getText().toString().trim();
                if (number.isEmpty()) {
                    screen.err("Write the number first.");
                    return;
                }
                boolean ok = blockNumber(act, number);
                if (ok) act.replaceCurrent(blockedScreen(act));
                else screen.err("Blocking works when BCW Phone is the "
                    + "default phone app. Set it in Default apps.");
            }
        });
        return screen;
    }
    private static Ui.Screen defaultAppsScreen(final MainActivity act) {
        Ui.Screen screen = new Ui.Screen(act, "Default apps");
        screen.line("Default phone app: " + (isDefaultDialer(act)
            ? "BCW Phone" : "another app")
            + ". When BCW Phone is the default phone app, incoming "
            + "calls show the BCW Answer, Message and Decline screen.");
        screen.button("Make BCW Phone the default phone app",
            new Ui.Action() {
                public void run() { requestDefaultRole(act, "dialer"); }
            });
        screen.line("Default messages app: " + (isDefaultSms(act)
            ? "BCW Phone" : "another app")
            + ". When BCW Phone is the default messages app, new SIM "
            + "messages arrive inside BCW Phone.");
        screen.button("Make BCW Phone the default messages app",
            new Ui.Action() {
                public void run() { requestDefaultRole(act, "sms"); }
            });
        screen.line("BCW Phone also appears as a choice for phone "
            + "links, message links and contact files, and in the "
            + "phone Settings default apps list.");
        return screen;
    }
    static void requestDefaultRole(MainActivity act, String role) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                RoleManager rm = (RoleManager)
                    act.getSystemService(Context.ROLE_SERVICE);
                String roleName = "sms".equals(role)
                    ? RoleManager.ROLE_SMS : RoleManager.ROLE_DIALER;
                if (rm != null && rm.isRoleAvailable(roleName)
                        && !rm.isRoleHeld(roleName)) {
                    act.startActivityForResult(
                        rm.createRequestRoleIntent(roleName), 4711);
                    return;
                }
                if (rm != null && rm.isRoleHeld(roleName)) {
                    act.announceCurrent("BCW Phone is already the default.");
                    return;
                }
            }
            if ("sms".equals(role)) {
                Intent intent = new Intent(
                    Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT);
                intent.putExtra(Telephony.Sms.Intents.EXTRA_PACKAGE_NAME,
                    act.getPackageName());
                act.startActivity(intent);
            } else {
                Intent intent = new Intent(
                    TelecomManager.ACTION_CHANGE_DEFAULT_DIALER);
                intent.putExtra(
                    TelecomManager.EXTRA_CHANGE_DEFAULT_DIALER_PACKAGE_NAME,
                    act.getPackageName());
                act.startActivity(intent);
            }
        } catch (Exception e) {
            act.announceCurrent("Open phone Settings, Apps, Default "
                + "apps, and choose BCW Phone there.");
        }
    }

    private static CheckBox settingCheck(final MainActivity act,
            Ui.Screen screen, String label, final String key,
            boolean def) {
        final CheckBox box = screen.check(label, prefBool(act, key, def));
        box.setOnCheckedChangeListener(
            new android.widget.CompoundButton.OnCheckedChangeListener() {
                public void onCheckedChanged(
                        android.widget.CompoundButton v, boolean checked) {
                    putBool(act, key, checked);
                }
            });
        return box;
    }
    private static android.media.MediaPlayer previewPlayer;
    static void previewTone(MainActivity act, String rawName) {
        try {
            if (previewPlayer != null) {
                previewPlayer.stop(); previewPlayer.release();
            }
            int resId = act.getResources().getIdentifier(
                rawName, "raw", act.getPackageName());
            previewPlayer = android.media.MediaPlayer.create(act, resId);
            if (previewPlayer != null) previewPlayer.start();
        } catch (Exception ignored) {}
    }
    private static Ui.Screen phoneSettingsScreen(
            final MainActivity act) {
        return phoneSettingsScreen(act, "all");
    }
    private static Ui.Screen phoneSettingsScreen(
            final MainActivity act, final String section) {
        final boolean calls = "all".equals(section)
            || "calls".equals(section);
        final boolean messages = "all".equals(section)
            || "messages".equals(section);
        final boolean contacts = "all".equals(section)
            || "contacts".equals(section);
        final Ui.Screen screen = new Ui.Screen(act,
            "calls".equals(section) ? "Call settings"
            : "messages".equals(section) ? "Message settings"
            : "contacts".equals(section) ? "Contact settings"
            : "BCW Phone settings");
        if (calls) {
        screen.subheading("Call announcer");
        settingCheck(act, screen, "Call announcer", "announcer", true);
        settingCheck(act, screen,
            "Announce SIM information, for example Incoming call SIM 1",
            "announcer_sim", true);
        screen.line("Announcer repeats: "
            + prefInt(act, "announcer_repeat", 3) + " times");
        for (final int repeat : new int[]{2, 3, 4}) {
            screen.button("Repeat " + repeat + " times", new Ui.Action() {
                public void run() {
                    putPref(act, "announcer_repeat", String.valueOf(repeat));
                    act.replaceCurrent(phoneSettingsScreen(act, section));
                }
            });
        }
        screen.line("Gap between announcements: "
            + prefInt(act, "announcer_gap", 5) + " seconds");
        for (final int gap : new int[]{4, 5}) {
            screen.button("Gap " + gap + " seconds", new Ui.Action() {
                public void run() {
                    putPref(act, "announcer_gap", String.valueOf(gap));
                    act.replaceCurrent(phoneSettingsScreen(act, section));
                }
            });
        }
        screen.subheading("Ringtone");
        String ring = pref(act, "ringtone", "bcw");
        screen.line("Ringtone: " + ("bcw".equals(ring)
            ? "BCW ringtone" : "phone_custom".equals(ring)
            ? "Chosen phone ringtone" : "Phone ringtone"));
        screen.button("Use phone ringtone", new Ui.Action() {
            public void run() {
                putPref(act, "ringtone", "phone");
                act.replaceCurrent(phoneSettingsScreen(act, section));
            }
        });
        screen.button("Use BCW ringtone", new Ui.Action() {
            public void run() {
                putPref(act, "ringtone", "bcw");
                act.replaceCurrent(phoneSettingsScreen(act, section));
            }
        });
        screen.button("Choose phone ringtone", new Ui.Action() {
            public void run() {
                try {
                    Intent pick = new Intent(
                        android.media.RingtoneManager
                            .ACTION_RINGTONE_PICKER);
                    pick.putExtra(android.media.RingtoneManager
                        .EXTRA_RINGTONE_TYPE,
                        android.media.RingtoneManager.TYPE_RINGTONE);
                    pick.putExtra(android.media.RingtoneManager
                        .EXTRA_RINGTONE_TITLE, "Choose phone ringtone");
                    pick.putExtra(android.media.RingtoneManager
                        .EXTRA_RINGTONE_SHOW_DEFAULT, true);
                    pick.putExtra(android.media.RingtoneManager
                        .EXTRA_RINGTONE_SHOW_SILENT, false);
                    act.startActivityForResult(pick, 7711);
                } catch (Exception e) {
                    act.announceCurrent("Phone ringtone list could not open");
                }
            }
        });
        screen.button("Hear BCW ringtone", new Ui.Action() {
            public void run() { previewTone(act, "bcw_ringtone"); }
        });
        }
        if (messages) {
        screen.subheading("SIM message tone");
        String smsTone = pref(act, "sms_tone", "bcw");
        screen.line("SIM message tone: " + ("phone".equals(smsTone)
            ? "Phone tone" : "BCW tone"));
        screen.button("Use BCW SIM message tone", new Ui.Action() {
            public void run() {
                putPref(act, "sms_tone", "bcw");
                act.replaceCurrent(phoneSettingsScreen(act, section));
            }
        });
        screen.button("Use phone SIM message tone", new Ui.Action() {
            public void run() {
                putPref(act, "sms_tone", "phone");
                act.replaceCurrent(phoneSettingsScreen(act, section));
            }
        });
        screen.button("Hear BCW SIM message tone", new Ui.Action() {
            public void run() { previewTone(act, "bcw_sms_tone"); }
        });
        }
        if (calls) {
        screen.subheading("Quick reply messages");
        screen.line("Shown when you tap Message on an incoming call. "
            + "Choosing one sends it by SIM and ends the call.");
        final EditText[] replies = new EditText[QUICK_REPLY_COUNT];
        for (int i = 0; i < QUICK_REPLY_COUNT; i++) {
            replies[i] = screen.field("Quick reply " + (i + 1),
                Ui.INPUT_TEXT);
            replies[i].setText(quickReply(act, i));
        }
        screen.button("Save quick replies", new Ui.Action() {
            public void run() {
                for (int i = 0; i < QUICK_REPLY_COUNT; i++) {
                    putPref(act, "quick_reply_" + i,
                        replies[i].getText().toString().trim());
                }
                screen.ok("Quick replies saved.");
            }
        });
        screen.subheading("Call recording");
        screen.line("Recordings folder: Music, BCW Phone recordings, "
            + "in phone storage.");
        String auto = pref(act, "auto_record", "off");
        screen.line("Automatic recording: " + auto);
        for (final String[] choice : new String[][]{
                {"off", "Automatic recording off"},
                {"all", "Record every call automatically"},
                {"unknown", "Record unknown numbers automatically"}}) {
            screen.button(choice[1], new Ui.Action() {
                public void run() {
                    putPref(act, "auto_record", choice[0]);
                    act.replaceCurrent(phoneSettingsScreen(act, section));
                }
            });
        }
        settingCheck(act, screen,
            "Speaker and microphone fallback when this phone does "
                + "not allow direct call recording",
            "record_fallback", true);
        String cleanup = pref(act, "record_cleanup", "strong");
        screen.line("Recording cleanup: " + cleanup
            + ". Strong removes more room noise and lifts the call "
            + "voice; it cannot make a speaker recording exactly "
            + "like a direct recording.");
        for (final String[] choice : new String[][]{
                {"strong", "Cleanup strong"},
                {"medium", "Cleanup medium"},
                {"off", "Cleanup off"}}) {
            screen.button(choice[1], new Ui.Action() {
                public void run() {
                    putPref(act, "record_cleanup", choice[0]);
                    act.replaceCurrent(phoneSettingsScreen(act, section));
                }
            });
        }
        screen.button("Open Recordings", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return recordingsScreen(act, "");
                    }
                });
            }
        });
        }
        if (calls || messages) {
        screen.subheading("SIM choice");
        if (calls) {
        screen.line("Default SIM for calls: "
            + simChoiceText(prefInt(act, "default_sim_calls", 0)));
        for (final int slot : new int[]{0, 1, 2}) {
            screen.button("Calls: " + simChoiceText(slot),
                new Ui.Action() {
                    public void run() {
                        putPref(act, "default_sim_calls",
                            String.valueOf(slot));
                        act.replaceCurrent(phoneSettingsScreen(act, section));
                    }
                });
        }
        }
        if (messages) {
        screen.line("Default SIM for messages: "
            + simChoiceText(prefInt(act, "default_sim_messages", 0)));
        for (final int slot : new int[]{0, 1, 2}) {
            screen.button("Messages: " + simChoiceText(slot),
                new Ui.Action() {
                    public void run() {
                        putPref(act, "default_sim_messages",
                            String.valueOf(slot));
                        act.replaceCurrent(phoneSettingsScreen(act, section));
                    }
                });
        }
        }
        }
        if (contacts) {
        screen.subheading("Contacts");
        String storage = pref(act, "default_storage", "");
        screen.line("Default save storage: " + (storage.isEmpty()
            ? "Phone storage" : storage.split("\\|")[0]));
        screen.button("Change default save storage", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return storageChoiceScreen(act, false);
                    }
                });
            }
        });
        }
        return screen;
    }
    private static String simChoiceText(int slot) {
        return slot == 0 ? "Ask every time" : "SIM " + slot;
    }
    public static final int QUICK_REPLY_COUNT = 6;
    private static final String[] QUICK_REPLY_DEFAULTS = {
        "I am busy, I will call you later.",
        "Please send a message, I cannot talk now.",
        "I am in a meeting, I will call you back soon.",
        "Sorry, I cannot answer right now. Please call later.",
        "I am travelling, I will call you when I reach.",
        "Please call me after some time, thank you.",
    };
    /** English only (owner 2026-12-24): a saved Urdu-script
     *  reply is replaced by the English default. */
    public static String quickReply(Context ctx, int index) {
        String saved = pref(ctx, "quick_reply_" + index, "");
        if (!saved.isEmpty() && !hasUrduScript(saved)) return saved;
        return QUICK_REPLY_DEFAULTS[Math.min(index,
            QUICK_REPLY_DEFAULTS.length - 1)];
    }
    private static boolean hasUrduScript(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 0x0600 && c <= 0x06FF) return true;
        }
        return false;
    }

    // ---------- Recordings ----------
    private static Ui.Screen recordingsScreen(final MainActivity act,
            final String query) {
        final Ui.Screen screen = new Ui.Screen(act, "Recordings");
        screen.line("Folder: Music, BCW Phone recordings.");
        final EditText field = screen.field(
            "Search recordings by name or number", Ui.INPUT_TEXT);
        if (query != null && !query.isEmpty()) field.setText(query);
        screen.searchButton(field, "Search", new Ui.Action() {
            public void run() {
                act.replaceCurrent(recordingsScreen(act,
                    field.getText().toString().trim()));
            }
        });
        screen.button("Recording settings", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return phoneSettingsScreen(act);
                    }
                });
            }
        });
        screen.button("Favourite recordings", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return favouriteRecordingsScreen(act);
                    }
                });
            }
        });
        screen.button("Clear all recordings", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return confirmScreen(act, "Clear all recordings?",
                            "All recordings will be deleted, except "
                                + "favourite recordings, which are "
                                + "protected and cleared separately "
                                + "in Favourite recordings.",
                            "Clear all recordings", new Ui.Action() {
                                public void run() {
                                    clearRecordings(act, false);
                                    act.navBack();
                                    act.replaceCurrent(
                                        recordingsScreen(act, ""));
                                }
                            });
                    }
                });
            }
        });
        File dir = recordingsDir(act);
        File[] found = dir.listFiles();
        List<File> files = new ArrayList<File>();
        if (found != null) {
            for (File f : found) {
                if (!f.isFile()) continue;
                String lower = f.getName().toLowerCase(Locale.ROOT);
                if (!(lower.endsWith(".m4a") || lower.endsWith(".mp3")
                        || lower.endsWith(".wav") || lower.endsWith(".aac")
                        || lower.endsWith(".amr"))) continue;
                if (query != null && !query.isEmpty()
                        && !lower.contains(
                            query.toLowerCase(Locale.ROOT))) continue;
                files.add(f);
            }
        }
        Collections.sort(files, new Comparator<File>() {
            public int compare(File a, File b) {
                return Long.compare(b.lastModified(), a.lastModified());
            }
        });
        if (files.isEmpty()) {
            screen.line("No recordings yet. During a call, tap "
                + "Record. Where this phone does not allow direct "
                + "recording, BCW Phone turns the speaker on and "
                + "records with the microphone and cleanup.");
        }
        String lastDay = "";
        for (final File file : files) {
            String day = dayLabel(file.lastModified());
            if (!day.equals(lastDay)) {
                screen.subheading(day);
                lastDay = day;
            }
            Ui.compactListItem(act, screen.button(file.getName()
                    + (isFavouriteRecording(act, file)
                        ? ", favourite" : "")
                    + ", " + timeOnly(file.lastModified()) + ", "
                    + Math.max(1, file.length() / 1024) + " KB",
                new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return recordingDetailScreen(act, file);
                            }
                        });
                    }
                }));
        }
        return screen;
    }
    static boolean isFavouriteRecording(Context ctx, File file) {
        String saved = pref(ctx, "favourite_recordings", "");
        for (String name : saved.split("\n")) {
            if (name.equals(file.getName())) return true;
        }
        return false;
    }
    private static void setFavouriteRecording(Context ctx, File file,
            boolean favourite) {
        List<String> names = new ArrayList<String>();
        for (String name : pref(ctx, "favourite_recordings", "")
                .split("\n")) {
            if (!name.isEmpty() && !name.equals(file.getName())) {
                names.add(name);
            }
        }
        if (favourite) names.add(file.getName());
        StringBuilder sb = new StringBuilder();
        for (String name : names) {
            if (sb.length() > 0) sb.append("\n");
            sb.append(name);
        }
        putPref(ctx, "favourite_recordings", sb.toString());
    }
    private static void clearRecordings(Context ctx,
            boolean favouritesOnly) {
        File[] found = recordingsDir(ctx).listFiles();
        if (found == null) return;
        for (File f : found) {
            if (!f.isFile()) continue;
            boolean favourite = isFavouriteRecording(ctx, f);
            if (favouritesOnly == favourite) {
                try { f.delete(); } catch (Exception ignored) {}
                if (favourite) setFavouriteRecording(ctx, f, false);
            }
        }
    }
    private static Ui.Screen favouriteRecordingsScreen(
            final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act,
            "Favourite recordings");
        screen.line("Favourite recordings are protected when all "
            + "recordings are cleared. Clear them here separately.");
        File[] found = recordingsDir(act).listFiles();
        List<File> files = new ArrayList<File>();
        if (found != null) {
            for (File f : found) {
                if (f.isFile() && isFavouriteRecording(act, f)) {
                    files.add(f);
                }
            }
        }
        Collections.sort(files, new Comparator<File>() {
            public int compare(File a, File b) {
                return Long.compare(b.lastModified(), a.lastModified());
            }
        });
        if (files.isEmpty()) screen.line("No favourite recordings yet.");
        String lastDay = "";
        for (final File file : files) {
            String day = dayLabel(file.lastModified());
            if (!day.equals(lastDay)) {
                screen.subheading(day);
                lastDay = day;
            }
            Ui.compactListItem(act, screen.button(
                file.getName() + ", favourite, "
                    + timeOnly(file.lastModified()), new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return recordingDetailScreen(act, file);
                        }
                    });
                }
            }));
        }
        screen.button("Clear favourite recordings", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return confirmScreen(act,
                            "Clear favourite recordings?",
                            "Only favourite recordings will be deleted.",
                            "Clear favourite recordings", new Ui.Action() {
                                public void run() {
                                    clearRecordings(act, true);
                                    act.navBack();
                                    act.replaceCurrent(
                                        favouriteRecordingsScreen(act));
                                }
                            });
                    }
                });
            }
        });
        return screen;
    }
    private static Ui.Screen recordingDetailScreen(
            final MainActivity act, final File file) {
        final Ui.Screen screen = new Ui.Screen(act, "Recording");
        screen.line(file.getName()
            + (isFavouriteRecording(act, file) ? ", favourite" : ""));
        screen.line(dateTime(file.lastModified()));
        screen.button("Play", new Ui.Action() {
            public void run() {
                MediaPlayer.open(act, file, file.getName());
            }
        });
        final EditText renameField = screen.field("New name",
            Ui.INPUT_TEXT);
        String baseName = file.getName();
        int dot = baseName.lastIndexOf('.');
        renameField.setText(dot > 0
            ? baseName.substring(0, dot) : baseName);
        screen.button("Rename", new Ui.Action() {
            public void run() {
                String newBase = renameField.getText().toString().trim()
                    .replaceAll("[^A-Za-z0-9 +\\-\\u0600-\\u06FF]", "")
                    .trim();
                if (newBase.isEmpty()) {
                    screen.err("Write the new name first.");
                    return;
                }
                String name = file.getName();
                int dotAt = name.lastIndexOf('.');
                String ext = dotAt > 0 ? name.substring(dotAt) : "";
                File renamed = new File(file.getParentFile(),
                    newBase + ext);
                boolean wasFavourite = isFavouriteRecording(act, file);
                if (file.renameTo(renamed)) {
                    if (wasFavourite) {
                        setFavouriteRecording(act, file, false);
                        setFavouriteRecording(act, renamed, true);
                    }
                    act.replaceCurrent(
                        recordingDetailScreen(act, renamed));
                } else {
                    screen.err("Rename did not work.");
                }
            }
        });
        final boolean favourite = isFavouriteRecording(act, file);
        screen.button(favourite
                ? "Remove from Favourite" : "Add to Favourite",
            new Ui.Action() {
                public void run() {
                    setFavouriteRecording(act, file, !favourite);
                    act.replaceCurrent(
                        recordingDetailScreen(act, file));
                }
            });
        screen.button("Share recording", new Ui.Action() {
            public void run() {
                try {
                    Intent intent = new Intent(Intent.ACTION_SEND);
                    intent.setType("audio/*");
                    intent.putExtra(Intent.EXTRA_STREAM,
                        Uri.fromFile(file));
                    act.startActivity(Intent.createChooser(intent,
                        "Share recording"));
                } catch (Exception e) {
                    screen.err("Sharing did not work on this phone.");
                }
            }
        });
        screen.button("Delete", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return confirmScreen(act, "Delete recording?",
                            file.getName() + " will be deleted.",
                            "Delete", new Ui.Action() {
                                public void run() {
                                    setFavouriteRecording(act, file, false);
                                    try { file.delete(); }
                                    catch (Exception ignored) {}
                                    act.navBack();
                                    act.navBack();
                                }
                            });
                    }
                });
            }
        });
        return screen;
    }
    // ---------- incoming intents (tel / sms / contacts / vcf) ----------
    public static Ui.Screen intentScreen(final MainActivity act,
            Intent intent) {
        if (intent == null) return shell(act, TAB_RECENTS, "", "");
        String action = intent.getAction() == null ? "" : intent.getAction();
        Uri data = intent.getData();
        String scheme = data == null ? "" : data.getScheme();
        String type = intent.getType() == null ? "" : intent.getType();
        if ("tel".equals(scheme)) {
            String number = Uri.decode(data.getSchemeSpecificPart());
            return shell(act, TAB_KEYPAD, number, "");
        }
        if ("sms".equals(scheme) || "smsto".equals(scheme)
                || "mms".equals(scheme) || "mmsto".equals(scheme)) {
            String number = Uri.decode(data.getSchemeSpecificPart());
            String body = intent.getStringExtra("sms_body");
            if (body == null) body = intent.getStringExtra(Intent.EXTRA_TEXT);
            return shell(act, TAB_MESSAGES, number,
                body == null ? "" : body);
        }
        if (type.contains("vcard") || type.contains("x-vcard")
                || (data != null && data.toString().toLowerCase(Locale.ROOT)
                    .endsWith(".vcf"))) {
            final Uri uri = data;
            Ui.Screen screen = new Ui.Screen(act, "Import contact");
            screen.line("Import the contacts in this file into "
                + "BCW Phone?");
            screen.button("Import contacts", new Ui.Action() {
                public void run() {
                    int saved = uri == null ? 0
                        : importVcf(act, readTextUri(act, uri));
                    act.announceCurrent(saved + " contacts imported.");
                    act.replaceCurrent(shell(act, TAB_CONTACTS, "", ""));
                }
            });
            screen.button("Cancel", new Ui.Action() {
                public void run() { act.finish(); }
            });
            return screen;
        }
        if (Intent.ACTION_INSERT.equals(action)
                || type.contains("contact")) {
            String name = intent.getStringExtra("name");
            String phone = intent.getStringExtra("phone");
            if (phone == null) phone = intent.getStringExtra("phone_number");
            final String finalName = name == null ? "" : name;
            final String finalPhone = phone == null ? "" : phone;
            if (Intent.ACTION_INSERT.equals(action)) {
                draftStorage = null;
                return contactEditScreen(act, null, finalName, finalPhone);
            }
            return shell(act, TAB_CONTACTS, "", "");
        }
        if (Intent.ACTION_DIAL.equals(action)
                || Intent.ACTION_CALL.equals(action)
                || "android.intent.action.CALL_PRIVILEGED".equals(action)) {
            return shell(act, TAB_KEYPAD, "", "");
        }
        return shell(act, TAB_RECENTS, "", "");
    }

    /** Pinned Home-screen shortcut opening BCW Phone directly
     *  (standalone: Back then leaves to the phone). */
    public static void addHomeShortcut(MainActivity act) {
        NativeTools.addPinnedShortcut(act, "bcw-phone", "BCW Phone",
            android.R.drawable.sym_call_outgoing,
            new Intent(act, BcwPhoneActivity.class)
                .setAction("com.blindcommunicationworld.BCW_PHONE_HOME"));
    }

    // ---------- Help Centre ----------
    public static Ui.Screen helpCentreScreen(final MainActivity act,
            final String query) {
        final Ui.Screen screen = new Ui.Screen(act, "Help Centre");
        screen.line("Search how any BCW feature is used.");
        final EditText field = screen.field("Search help", Ui.INPUT_TEXT);
        if (query != null && !query.isEmpty()) field.setText(query);
        screen.searchButton(field, "Search", new Ui.Action() {
            public void run() {
                act.replaceCurrent(helpCentreScreen(act,
                    field.getText().toString().trim()));
            }
        });
        String q = query == null ? "" : query.toLowerCase(Locale.ROOT);
        int shown = 0;
        for (final String[] topic : HELP_TOPICS) {
            if (!q.isEmpty()
                    && !topic[0].toLowerCase(Locale.ROOT).contains(q)
                    && !topic[1].toLowerCase(Locale.ROOT).contains(q)) {
                continue;
            }
            shown++;
            Ui.compactListItem(act, screen.button(topic[0],
                new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            Ui.Screen s = new Ui.Screen(act, topic[0]);
                            s.line(topic[1]);
                            return s;
                        }
                    });
                }
            }));
        }
        if (shown == 0) screen.line("No help found for " + query + ".");
        return screen;
    }
    private static final String[][] HELP_TOPICS = {
        {"Voice messages",
            "Hold the Voice message button to record, release to send. "
            + "Swipe left while holding to cancel. Tap the button to "
            + "lock recording, then tap Send. With TalkBack, double "
            + "tap and hold to record, lift your finger to send."},
        {"BCW Phone, making calls",
            "Open Tools, BCW Phone. Recent logs shows your call log. "
            + "Contacts holds your contacts, Messages holds SIM "
            + "messages, Keypad dials a number. The Call button is "
            + "below 0. Hold 0 for plus. Back leaves BCW Phone."},
        {"BCW Phone, incoming calls",
            "Make BCW Phone the default phone app in More options, "
            + "Default apps. Then incoming calls show Decline, "
            + "Message and Answer. Swipe order: Incoming call and "
            + "SIM, name, country, number, then the buttons. Message "
            + "opens quick replies; choosing one sends a SIM message "
            + "and ends the call, and the ringtone stays low while "
            + "you choose."},
        {"BCW Phone, call announcer",
            "In BCW Phone settings you can turn the call announcer "
            + "on or off, choose whether the SIM is announced, how "
            + "many times it repeats, 2, 3 or 4, and the gap, 4 or "
            + "5 seconds. The ringtone goes quiet while the "
            + "announcer and TalkBack speak."},
        {"BCW Phone, during a call",
            "Buttons are Speaker, Mute, Keypad, Hold, Add call and "
            + "Record, three in a row, with End call at the bottom. "
            + "The call time speaks once when your focus lands on "
            + "it. With two calls, Merge calls and Swap calls appear. "
            + "With three or more, Manage calls lists them; tapping "
            + "a call in that list ends it."},
        {"BCW Phone, call recording",
            "Tap Record during a call. Where the phone allows direct "
            + "recording, BCW Phone records the call. Where the phone "
            + "does not allow it, the speaker turns on and BCW Phone "
            + "records with the microphone and strong cleanup: room "
            + "noise is reduced and the call voice is lifted. A "
            + "speaker recording cannot be exactly like a direct "
            + "recording. Recordings are in More options, Recordings, "
            + "and in phone storage, Music, BCW Phone recordings."},
        {"BCW Phone, contacts",
            "Contacts can be saved to a Gmail account or phone "
            + "storage, and appear in the phone contacts app too. "
            + "Favourite is at the top of Contacts. Hold a contact "
            + "to select it, then Select all and More options for "
            + "Move to, Copy to, Export and Delete. Select display "
            + "contacts chooses All, one Gmail, phone storage or SIM."},
        {"BCW Phone, SIM messages",
            "Messages inside BCW Phone are SIM messages, separate "
            + "from BCW online chat. Verification codes in a message "
            + "get a Copy verification code button. Make BCW Phone "
            + "the default messages app so new SIM messages arrive "
            + "inside it."},
        {"BCW Player",
            "Play audio, video and pictures. Bottom controls are "
            + "Playback speed, Rewind, Play or Pause, Forward and Go "
            + "to time. Hold Play or the time line for the position "
            + "slider."},
        {"File Manager",
            "Tap a file to open it directly in the right BCW place. "
            + "Back returns to the same file. Hold a file for more "
            + "options like Share and Open with."},
        {"Document Reader and Cash Reader",
            "Document Reader reads documents page by page, offline. "
            + "Cash Reader tells the value of Pakistani and Indian "
            + "banknotes by camera. Neither reader has a sound off "
            + "option, only volume."},
        {"Chat and voice room",
            "Public Chat is for everyone, Message Admin team is "
            + "private to the Admin team. Personal messages is "
            + "private 1-to-1 chat between accepted friends "
            + "only: tap a name in Online members or Find a "
            + "member, open the profile and send a friend "
            + "request; when they accept, you can message each "
            + "other. My friends in My profile shows Friends, "
            + "Sent and Received requests. Long press a "
            + "personal message for Reply, Copy, Delete for "
            + "me, Delete for everyone on your own message, or "
            + "Report. Live Voice Room has microphone seats; "
            + "request a mic to speak."},
        {"Tools and categories",
            "Home, Tools opens the tool categories. Search "
            + "tools finds any tool by name. All tools shows "
            + "every tool in one list. Each category button "
            + "shows its name and how many tools it holds; "
            + "open it and swipe through its tools, then "
            + "double tap a tool to open it. Holding a tool "
            + "adds or removes it from Favourite tools."},
        {"Favourite tools and Home screen shortcuts",
            "Favourite tools is on Home, just before Tools. Open "
            + "it to use your favourite tools, or Manage favourite "
            + "tools to tick the tools you want there. Holding a "
            + "tool in the tools list also adds or removes it. In "
            + "Tools, Add tool shortcut to Home screen puts any "
            + "offline tool on your phone Home screen. BCW Phone "
            + "also has this in its More options."},
        {"Settings and Help Centre",
            "Settings is on Home, before Account. Help Centre is "
            + "low in Settings, in one place only. Search there "
            + "for how any BCW feature is used."},
        {"Updating BCW",
            "When an update is ready, the app shows it and updates "
            + "inside itself. Keep the internet on until it finishes."},
    };
}
