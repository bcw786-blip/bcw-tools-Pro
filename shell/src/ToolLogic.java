package __PACKAGE__;

import java.io.UnsupportedEncodingException;
import java.math.BigDecimal;
import java.net.URLEncoder;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;

/**
 * Pure logic for the built-in tools (calculator, converter, zakat/percent,
 * age, password generator, text tools, stopwatch).
 * No platform imports and no libraries, so it can be unit-tested on a JVM.
 * Behaviour and error messages mirror the web tools.
 */
public final class ToolLogic {

    private ToolLogic() {
    }

    // ------------------------------------------------------------------
    // Calculator
    // ------------------------------------------------------------------

    /**
     * Safe expression parser: numbers, + - * / %, parentheses and unary
     * plus/minus. Never evaluates code. Throws IllegalArgumentException with
     * one of: "Cannot divide by zero", "Incomplete expression",
     * "Missing closing bracket", "Invalid expression", "Invalid number".
     */
    public static double evaluate(String expr) throws IllegalArgumentException {
        if (expr == null) {
            throw new IllegalArgumentException("Invalid expression");
        }
        List<String> tokens = tokenize(expr);
        Parser parser = new Parser(tokens);
        double result = parser.parseExpr();
        if (parser.pos != tokens.size()) {
            throw new IllegalArgumentException("Invalid expression");
        }
        return result;
    }

    // Tokenizes exactly like the web regex /\d*\.?\d+|[+\-*/%()]/g, and
    // rejects up front if any character is left over (so "1/0a" is an
    // invalid expression, not a divide by zero).
    private static List<String> tokenize(String expr) {
        List<String> tokens = new ArrayList<String>();
        int i = 0;
        int n = expr.length();
        while (i < n) {
            char c = expr.charAt(i);
            if (isSpace(c)) {
                i++;
            } else if (c >= '0' && c <= '9') {
                int start = i;
                while (i < n && expr.charAt(i) >= '0' && expr.charAt(i) <= '9') {
                    i++;
                }
                // A decimal point only joins the number when a digit
                // follows it, so "1." leaves a stray "." and is invalid.
                if (i + 1 < n && expr.charAt(i) == '.'
                        && expr.charAt(i + 1) >= '0' && expr.charAt(i + 1) <= '9') {
                    i++;
                    while (i < n && expr.charAt(i) >= '0' && expr.charAt(i) <= '9') {
                        i++;
                    }
                }
                tokens.add(expr.substring(start, i));
            } else if (c == '.') {
                if (i + 1 < n && expr.charAt(i + 1) >= '0' && expr.charAt(i + 1) <= '9') {
                    int start = i;
                    i++;
                    while (i < n && expr.charAt(i) >= '0' && expr.charAt(i) <= '9') {
                        i++;
                    }
                    tokens.add(expr.substring(start, i));
                } else {
                    throw new IllegalArgumentException("Invalid expression");
                }
            } else if (c == '+' || c == '-' || c == '*' || c == '/' || c == '%'
                    || c == '(' || c == ')') {
                tokens.add(String.valueOf(c));
                i++;
            } else {
                throw new IllegalArgumentException("Invalid expression");
            }
        }
        return tokens;
    }

    private static boolean isSpace(char c) {
        return c <= ' ' || Character.isWhitespace(c) || c == '\u00A0' || c == '\uFEFF';
    }

    private static final class Parser {
        private final List<String> tokens;
        private int pos;

        Parser(List<String> tokens) {
            this.tokens = tokens;
        }

        private String peek() {
            return pos < tokens.size() ? tokens.get(pos) : null;
        }

        double parseExpr() {
            double v = parseTerm();
            while ("+".equals(peek()) || "-".equals(peek())) {
                String op = tokens.get(pos++);
                double r = parseTerm();
                v = "+".equals(op) ? v + r : v - r;
            }
            return v;
        }

        private double parseTerm() {
            double v = parseFactor();
            while ("*".equals(peek()) || "/".equals(peek()) || "%".equals(peek())) {
                String op = tokens.get(pos++);
                double r = parseFactor();
                if (("/".equals(op) || "%".equals(op)) && r == 0) {
                    throw new IllegalArgumentException("Cannot divide by zero");
                }
                v = "*".equals(op) ? v * r : "/".equals(op) ? v / r : v % r;
            }
            return v;
        }

        private double parseFactor() {
            if (pos >= tokens.size()) {
                throw new IllegalArgumentException("Incomplete expression");
            }
            String tok = tokens.get(pos++);
            if ("-".equals(tok)) {
                return -parseFactor();
            }
            if ("+".equals(tok)) {
                return parseFactor();
            }
            if ("(".equals(tok)) {
                double v = parseExpr();
                if (pos >= tokens.size() || !")".equals(tokens.get(pos++))) {
                    throw new IllegalArgumentException("Missing closing bracket");
                }
                return v;
            }
            try {
                return Double.parseDouble(tok);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Invalid number");
            }
        }
    }

    /**
     * Formats a number for display/speech: rounded to 10 decimal places,
     * trailing zeros trimmed, integers without ".0", and -0 shown as 0.
     */
    public static String fmt(double v) {
        if (Double.isNaN(v) || Double.isInfinite(v)) {
            return String.valueOf(v);
        }
        double r = v;
        if (Math.abs(v) < 9.0e8) {
            r = Math.round(v * 1e10) / 1e10;
        }
        if (r == 0) {
            return "0";
        }
        return BigDecimal.valueOf(r).stripTrailingZeros().toPlainString();
    }

    // ------------------------------------------------------------------
    // Unit converter
    // ------------------------------------------------------------------

    public static final String[] CONV_CATEGORIES = {
            "Length", "Weight", "Volume", "Temperature"
    };

    private static final String[] LENGTH_UNITS = {
            "metre", "kilometre", "centimetre", "millimetre",
            "mile", "yard", "foot", "inch"
    };
    private static final double[] LENGTH_FACTORS = {
            1, 1000, 0.01, 0.001, 1609.344, 0.9144, 0.3048, 0.0254
    };

    private static final String[] WEIGHT_UNITS = {
            "kilogram", "gram", "milligram", "pound", "ounce", "tonne"
    };
    private static final double[] WEIGHT_FACTORS = {
            1, 0.001, 0.000001, 0.45359237, 0.028349523125, 1000
    };

    private static final String[] VOLUME_UNITS = {
            "litre", "millilitre", "gallon", "cup"
    };
    private static final double[] VOLUME_FACTORS = {
            1, 0.001, 3.785411784, 0.2365882365
    };

    private static final String[] TEMPERATURE_UNITS = {
            "celsius", "fahrenheit", "kelvin"
    };

    /** Unit names for a category ("Length", "Weight", "Volume", "Temperature"). */
    public static String[] unitsFor(String category) {
        String[] units = unitsArray(category);
        String[] copy = new String[units.length];
        System.arraycopy(units, 0, copy, 0, units.length);
        return copy;
    }

    private static String[] unitsArray(String category) {
        String c = normalize(category);
        if ("length".equals(c)) {
            return LENGTH_UNITS;
        }
        if ("weight".equals(c)) {
            return WEIGHT_UNITS;
        }
        if ("volume".equals(c)) {
            return VOLUME_UNITS;
        }
        if ("temperature".equals(c)) {
            return TEMPERATURE_UNITS;
        }
        throw new IllegalArgumentException("Unknown category: " + category);
    }

    private static double[] factorsArray(String category) {
        String c = normalize(category);
        if ("length".equals(c)) {
            return LENGTH_FACTORS;
        }
        if ("weight".equals(c)) {
            return WEIGHT_FACTORS;
        }
        if ("volume".equals(c)) {
            return VOLUME_FACTORS;
        }
        return null; // temperature uses a formula, not factors
    }

    private static String normalize(String s) {
        return s == null ? "" : s.trim().toLowerCase(Locale.ROOT);
    }

    private static int unitIndex(String category, String unit) {
        String[] units = unitsArray(category);
        String u = normalize(unit);
        for (int i = 0; i < units.length; i++) {
            if (units[i].equals(u)) {
                return i;
            }
        }
        throw new IllegalArgumentException("Unknown unit: " + unit);
    }

    /** Converts value between two units of the same category. */
    public static double convert(String category, double value, String from, String to) {
        int fromIdx = unitIndex(category, from);
        int toIdx = unitIndex(category, to);
        if ("temperature".equals(normalize(category))) {
            return convertTemp(value, TEMPERATURE_UNITS[fromIdx], TEMPERATURE_UNITS[toIdx]);
        }
        double[] factors = factorsArray(category);
        return value * factors[fromIdx] / factors[toIdx];
    }

    private static double convertTemp(double value, String from, String to) {
        double c = "celsius".equals(from) ? value
                : "fahrenheit".equals(from) ? (value - 32) * 5 / 9
                : value - 273.15;
        return "celsius".equals(to) ? c
                : "fahrenheit".equals(to) ? c * 9 / 5 + 32
                : c + 273.15;
    }

    // ------------------------------------------------------------------
    // Zakat and percent
    // ------------------------------------------------------------------

    /** Rounds to 2 decimal places (money). */
    public static double money(double v) {
        if (Double.isNaN(v) || Double.isInfinite(v) || Math.abs(v) >= 9.0e16) {
            return v;
        }
        double r = Math.round(v * 100) / 100.0;
        return r == 0 ? 0 : r;
    }

    /**
     * Zakat due: 0 when a nisab is given and wealth is below it,
     * otherwise 2.5% of wealth rounded to 2 decimal places.
     */
    public static double zakat(double wealth, double nisab, boolean hasNisab) {
        if (hasNisab && wealth < nisab) {
            return 0;
        }
        return money(wealth * 0.025);
    }

    /** p percent of amount, rounded to 2 decimal places. */
    public static double percentOf(double p, double amount) {
        return money(amount * p / 100);
    }

    // ------------------------------------------------------------------
    // Age calculator
    // ------------------------------------------------------------------

    private static final String[] MONTHS = {
            "Jan", "Feb", "Mar", "Apr", "May", "Jun",
            "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"
    };

    private static boolean isLeap(int year) {
        return (year % 4 == 0 && year % 100 != 0) || year % 400 == 0;
    }

    private static int daysInMonth(int year, int month) {
        switch (month) {
            case 2:
                return isLeap(year) ? 29 : 28;
            case 4:
            case 6:
            case 9:
            case 11:
                return 30;
            default:
                return 31;
        }
    }

    // Days since 1970-01-01 for a civil date (Howard Hinnant's algorithm);
    // avoids time-zone and daylight-saving effects entirely.
    private static long daysFromCivil(int y, int m, int d) {
        int yy = m <= 2 ? y - 1 : y;
        int era = (yy >= 0 ? yy : yy - 399) / 400;
        int yoe = yy - era * 400;
        int mp = m > 2 ? m - 3 : m + 9;
        int doy = (153 * mp + 2) / 5 + d - 1;
        int doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
        return era * 146097L + doe - 719468L;
    }

    /**
     * Three lines: age in years/months/days, total days lived, and the next
     * birthday with days until it and the age turned. A 29 February birthday
     * falls on 1 March in non-leap years. bm is 1-12.
     */
    public static String[] ageLines(int by, int bm, int bd, Calendar now)
            throws IllegalArgumentException {
        if (bm < 1 || bm > 12 || bd < 1 || bd > daysInMonth(by, bm)) {
            throw new IllegalArgumentException("Invalid date of birth.");
        }
        Calendar cal = now == null ? Calendar.getInstance() : now;
        int ty = cal.get(Calendar.YEAR);
        int tm = cal.get(Calendar.MONTH) + 1;
        int td = cal.get(Calendar.DAY_OF_MONTH);

        long birthDays = daysFromCivil(by, bm, bd);
        long todayDays = daysFromCivil(ty, tm, td);
        if (birthDays > todayDays) {
            throw new IllegalArgumentException("Date of birth is in the future.");
        }

        int years = ty - by;
        int months = tm - bm;
        int days = td - bd;
        // Borrow whole months when the day count goes negative; the cursor
        // walks backwards from the month before today. Looping (rather than
        // borrowing once, as the web version does) keeps month-end birthdays
        // such as 31 January correct in short months.
        int borrowYear = ty;
        int borrowMonth = tm;
        while (days < 0) {
            months -= 1;
            borrowMonth -= 1;
            if (borrowMonth < 1) {
                borrowMonth = 12;
                borrowYear -= 1;
            }
            days += daysInMonth(borrowYear, borrowMonth);
        }
        while (months < 0) {
            years -= 1;
            months += 12;
        }

        long totalDays = todayDays - birthDays;

        // Next birthday strictly after today (on the birthday itself the
        // next one is next year's, as on the web). 29 Feb -> 1 Mar when
        // the year has no 29 Feb.
        int nextYear = ty;
        int nextMonth = bm;
        int nextDay = bd;
        if (bm == 2 && bd == 29 && !isLeap(nextYear)) {
            nextMonth = 3;
            nextDay = 1;
        }
        if (daysFromCivil(nextYear, nextMonth, nextDay) <= todayDays) {
            nextYear += 1;
            nextMonth = bm;
            nextDay = bd;
            if (bm == 2 && bd == 29 && !isLeap(nextYear)) {
                nextMonth = 3;
                nextDay = 1;
            }
        }
        long untilNext = daysFromCivil(nextYear, nextMonth, nextDay) - todayDays;
        int turning = nextYear - by;

        return new String[]{
                "Age: " + years + " years, " + months + " months, " + days + " days",
                "Total days lived: " + totalDays,
                "Next birthday: " + nextDay + " " + MONTHS[nextMonth - 1] + " " + nextYear
                        + ", in " + untilNext + " days, turning " + turning
        };
    }

    // ------------------------------------------------------------------
    // Password generator
    // ------------------------------------------------------------------

    private static final String PW_LOWER = "abcdefghijkmnopqrstuvwxyz";
    private static final String PW_UPPER = "ABCDEFGHJKLMNPQRSTUVWXYZ";
    private static final String PW_DIGITS = "23456789";
    private static final String PW_SYMBOLS = "!@#$%^&*()-_=+[]{}<>?";
    private static final SecureRandom RANDOM = new SecureRandom();

    /** Number of characters in the pool for the chosen kinds. */
    public static int poolSize(boolean lower, boolean upper, boolean digits, boolean symbols) {
        int size = 0;
        if (lower) {
            size += PW_LOWER.length();
        }
        if (upper) {
            size += PW_UPPER.length();
        }
        if (digits) {
            size += PW_DIGITS.length();
        }
        if (symbols) {
            size += PW_SYMBOLS.length();
        }
        return size;
    }

    /** Approximate strength in bits: length * log2(pool size), rounded. */
    public static int passwordBits(int len, int poolSize) {
        if (len <= 0 || poolSize <= 1) {
            return 0;
        }
        return (int) Math.round(len * (Math.log(poolSize) / Math.log(2)));
    }

    /**
     * Generates a password with SecureRandom. Length is clamped to 8..64,
     * at least one character of each chosen kind is guaranteed, and the
     * result is shuffled. Throws if no kind is chosen.
     */
    public static String generatePassword(int len, boolean lower, boolean upper,
                                          boolean digits, boolean symbols) {
        List<String> chosen = new ArrayList<String>();
        if (lower) {
            chosen.add(PW_LOWER);
        }
        if (upper) {
            chosen.add(PW_UPPER);
        }
        if (digits) {
            chosen.add(PW_DIGITS);
        }
        if (symbols) {
            chosen.add(PW_SYMBOLS);
        }
        if (chosen.isEmpty()) {
            throw new IllegalArgumentException("Turn on at least one kind of character.");
        }
        int length = Math.min(64, Math.max(8, len));
        StringBuilder pool = new StringBuilder();
        for (String set : chosen) {
            pool.append(set);
        }
        char[] chars = new char[length];
        int i = 0;
        for (String set : chosen) {
            chars[i++] = set.charAt(RANDOM.nextInt(set.length()));
        }
        while (i < length) {
            chars[i++] = pool.charAt(RANDOM.nextInt(pool.length()));
        }
        for (int j = length - 1; j > 0; j--) {
            int k = RANDOM.nextInt(j + 1);
            char tmp = chars[j];
            chars[j] = chars[k];
            chars[k] = tmp;
        }
        return new String(chars);
    }

    // ------------------------------------------------------------------
    // Text tools
    // ------------------------------------------------------------------

    private static String safe(String s) {
        return s == null ? "" : s;
    }

    /** Returns {characters, words, lines}. Empty text gives {0, 0, 0}. */
    public static int[] counts(String s) {
        String v = safe(s);
        int words = 0;
        boolean inWord = false;
        for (int i = 0; i < v.length(); i++) {
            if (isSpace(v.charAt(i))) {
                inWord = false;
            } else if (!inWord) {
                inWord = true;
                words++;
            }
        }
        int lines = 0;
        if (v.length() > 0) {
            lines = 1;
            for (int i = 0; i < v.length(); i++) {
                if (v.charAt(i) == '\n') {
                    lines++;
                }
            }
        }
        return new int[]{v.length(), words, lines};
    }

    public static String upper(String s) {
        return safe(s).toUpperCase(Locale.ROOT);
    }

    public static String lower(String s) {
        return safe(s).toLowerCase(Locale.ROOT);
    }

    /** Title Case Every Word (first character after whitespace is raised). */
    public static String titleCase(String s) {
        String v = lower(s);
        StringBuilder out = new StringBuilder(v.length());
        boolean raiseNext = true;
        for (int i = 0; i < v.length();) {
            int cp = v.codePointAt(i);
            int count = Character.charCount(cp);
            if (raiseNext && !isSpaceCodePoint(cp)) {
                out.append(new String(Character.toChars(cp)).toUpperCase(Locale.ROOT));
                raiseNext = false;
            } else {
                out.appendCodePoint(cp);
                raiseNext = isSpaceCodePoint(cp);
            }
            i += count;
        }
        return out.toString();
    }

    /** Sentence case. Only the first letter of each sentence is raised. */
    public static String sentenceCase(String s) {
        String v = lower(s);
        StringBuilder out = new StringBuilder(v.length());
        boolean raiseNext = true;
        boolean afterPunct = false;
        for (int i = 0; i < v.length();) {
            int cp = v.codePointAt(i);
            int count = Character.charCount(cp);
            if (raiseNext && !isSpaceCodePoint(cp)) {
                out.append(new String(Character.toChars(cp)).toUpperCase(Locale.ROOT));
                raiseNext = false;
                afterPunct = isSentencePunct(cp);
            } else {
                out.appendCodePoint(cp);
                if (isSentencePunct(cp)) {
                    afterPunct = true;
                } else if (isSpaceCodePoint(cp)) {
                    if (afterPunct) {
                        raiseNext = true;
                        afterPunct = false;
                    }
                } else {
                    afterPunct = false;
                }
            }
            i += count;
        }
        return out.toString();
    }

    private static boolean isSentencePunct(int cp) {
        return cp == '.' || cp == '!' || cp == '?';
    }

    private static boolean isSpaceCodePoint(int cp) {
        return cp <= ' ' || Character.isWhitespace(cp) || cp == 0x00A0 || cp == 0xFEFF;
    }

    /** Collapses runs of spaces/tabs to one space; spaces before a newline go. */
    public static String removeExtraSpaces(String s) {
        return safe(s).replaceAll("[ \\t]+", " ").replaceAll(" +\\n", "\n");
    }

    /** Drops lines that are empty or only whitespace. */
    public static String removeEmptyLines(String s) {
        String[] lines = safe(s).split("\n", -1);
        StringBuilder out = new StringBuilder();
        boolean first = true;
        for (String line : lines) {
            if (line.trim().length() == 0) {
                continue;
            }
            if (!first) {
                out.append('\n');
            }
            out.append(line);
            first = false;
        }
        return out.toString();
    }

    /** Reverses by code point, so emoji and other astral characters stay whole. */
    public static String reverse(String s) {
        String v = safe(s);
        int[] codePoints = new int[v.length()];
        int count = 0;
        for (int i = 0; i < v.length();) {
            int cp = v.codePointAt(i);
            codePoints[count++] = cp;
            i += Character.charCount(cp);
        }
        StringBuilder out = new StringBuilder(v.length());
        for (int i = count - 1; i >= 0; i--) {
            out.appendCodePoint(codePoints[i]);
        }
        return out.toString();
    }

    // ------------------------------------------------------------------
    // Stopwatch formatting
    // ------------------------------------------------------------------

    /** Spoken form, e.g. "2 minutes 5 seconds" (rounded to whole seconds). */
    public static String spokenTime(long ms) {
        long clamped = Math.max(0, ms);
        long sec = Math.round(clamped / 1000.0);
        return (sec / 60) + " minutes " + (sec % 60) + " seconds";
    }

    /** Clock form "M:SS.d", e.g. "2:05.3". */
    public static String clockTime(long ms) {
        long clamped = Math.max(0, ms);
        long tenths = Math.round(clamped / 100.0);
        long minutes = tenths / 600;
        long rem = tenths % 600;
        long seconds = rem / 10;
        long tenth = rem % 10;
        return minutes + ":" + (seconds < 10 ? "0" : "") + seconds + "." + tenth;
    }

    // ------------------------------------------------------------------
    // Tasbih Counter (owner requirement 2026-12-18)
    // ------------------------------------------------------------------

    /**
     * Tasbih session state machine. The user sets the count in one
     * tasbih (target) and how many tasbih to complete in the session
     * (goal). Counting stops exactly at the target: a tap can never
     * take the count past it. Completing a tasbih moves to ROUND_DONE
     * (or SESSION_DONE when the goal is reached) and further taps do
     * nothing until the user explicitly starts the next tasbih or
     * stops / resets the session.
     *
     * Pure logic, no platform imports, so every transition and every
     * spoken label can be unit-tested on a JVM. The screen
     * (NativeTools.tasbih) only renders these labels, announces the
     * messages, vibrates and saves the five state values.
     */
    public static final class Tasbih {
        // Phases.
        public static final int COUNTING = 0;
        public static final int ROUND_DONE = 1;
        public static final int SESSION_DONE = 2;

        // Events returned by tap() / setTarget() / setGoal(), so the
        // screen knows what to announce and how to vibrate.
        public static final int COUNTED = 0;
        public static final int MILESTONE = 1;        // every 10 counts
        public static final int ROUND_COMPLETED = 2;
        public static final int SESSION_COMPLETED = 3;
        public static final int BLOCKED = 4;          // tap after a stop
        public static final int SET = 5;              // setting applied
        public static final int REFUSED = 6;          // setting not allowed
        public static final int REOPENED = 7;         // goal raised again

        public static final int MAX_TARGET = 1000000;
        public static final int MAX_GOAL = 100000;

        public int count;   // count in the current tasbih, 0..target
        public int target;  // count that completes one tasbih
        public int goal;    // tasbih to complete in this session
        public int done;    // tasbih completed in this session
        public int phase;   // COUNTING / ROUND_DONE / SESSION_DONE

        public Tasbih(int count, int target, int goal, int done,
                int phase) {
            this.count = Math.max(0, count);
            this.target = target < 1 ? 33
                : Math.min(target, MAX_TARGET);
            this.goal = goal < 1 ? 1 : Math.min(goal, MAX_GOAL);
            this.done = Math.max(0, done);
            this.phase = phase == ROUND_DONE || phase == SESSION_DONE
                ? phase : COUNTING;
            repair();
        }

        /**
         * Restore saved state. hasNewState is false for users of the
         * old counter, which saved only count/target and let the count
         * run past the target. Their saved count is converted without
         * losing any of it: whole tasbih already counted become
         * completed tasbih, the remainder is the current count, and
         * the goal is set to cover what they have already done (the
         * old counter had no goal to respect). Examples, target 33:
         * count 12 stays 12 of 33, goal 1; count 33 becomes
         * 1 tasbih completed, session completed; count 40 becomes
         * 1 tasbih completed and count 7 in tasbih 2 of 2.
         */
        public static Tasbih restore(int count, int target, int goal,
                int done, int phase, boolean hasNewState) {
            if (hasNewState) {
                return new Tasbih(count, target, goal, done, phase);
            }
            int safeTarget = target < 1 ? 33 : target;
            int safeCount = Math.max(0, count);
            int whole = safeCount / safeTarget;
            int remainder = safeCount % safeTarget;
            if (remainder == 0 && whole > 0) {
                // Ended exactly on a tasbih: it is completed and the
                // session (goal = those tasbih) is completed too.
                return new Tasbih(safeTarget, safeTarget, whole, whole,
                    SESSION_DONE);
            }
            // Mid-tasbih: goal covers the finished tasbih plus the
            // one in progress, so the display never says "tasbih 2
            // of 1".
            return new Tasbih(remainder, safeTarget, whole + 1, whole,
                COUNTING);
        }

        /** Make any inconsistent restored state safe and countable. */
        private void repair() {
            if (phase == COUNTING && count >= target) {
                // Saved mid-count at or past the target (should not
                // happen with this state machine): that tasbih is
                // complete; never resume counting past the limit.
                count = target;
                done += 1;
                phase = done >= goal ? SESSION_DONE : ROUND_DONE;
            } else if (phase == ROUND_DONE && done >= goal) {
                phase = SESSION_DONE;
            } else if (phase == SESSION_DONE && done < goal) {
                phase = ROUND_DONE;
            }
        }

        /** Number of the tasbih being counted / next to count. */
        public int currentRound() {
            return Math.min(done + 1, Math.max(goal, done + 1));
        }

        /**
         * One tap on the count button. In ROUND_DONE / SESSION_DONE
         * the tap changes nothing (BLOCKED): the count can never run
         * past the target, and a fast extra tap cannot silently start
         * the next tasbih before the completion is heard.
         */
        public int tap() {
            if (phase != COUNTING) return BLOCKED;
            count += 1;
            if (count >= target) {
                count = target;
                done += 1;
                phase = done >= goal ? SESSION_DONE : ROUND_DONE;
                return phase == SESSION_DONE
                    ? SESSION_COMPLETED : ROUND_COMPLETED;
            }
            return count % 10 == 0 ? MILESTONE : COUNTED;
        }

        /** Start the next tasbih; only from ROUND_DONE. */
        public boolean startNext() {
            if (phase != ROUND_DONE) return false;
            count = 0;
            phase = COUNTING;
            return true;
        }

        /**
         * Stop here (ROUND_DONE), reset the whole session (COUNTING)
         * or start a new session (SESSION_DONE): same state change,
         * the screen announces it in the words for the phase it was
         * in. Target and goal settings are kept. Returns how many
         * tasbih had been completed, for the announcement.
         */
        public int stopOrResetSession() {
            int completed = done;
            count = 0;
            done = 0;
            phase = COUNTING;
            return completed;
        }

        /** Reset only the current tasbih count; not after a stop. */
        public boolean resetCurrent() {
            if (phase != COUNTING) return false;
            count = 0;
            return true;
        }

        /**
         * Change the count in one tasbih. While counting, a new
         * target at or below the current count completes this tasbih
         * at once (the user has already counted that many); the
         * excess above the new target is not carried over. After a
         * tasbih or session is complete, the new target applies to
         * the next tasbih / session.
         */
        public int setTarget(int value) {
            if (value < 1 || value > MAX_TARGET) return REFUSED;
            target = value;
            if (phase == COUNTING && count >= target) {
                count = target;
                done += 1;
                phase = done >= goal ? SESSION_DONE : ROUND_DONE;
                return phase == SESSION_DONE
                    ? SESSION_COMPLETED : ROUND_COMPLETED;
            }
            return SET;
        }

        /**
         * Change how many tasbih to complete. While counting, the
         * goal cannot be set at or below the tasbih already
         * completed, because the tasbih in progress would be beyond
         * the goal (REFUSED, nothing changes). In ROUND_DONE a goal
         * at or below the completed number completes the session.
         * In SESSION_DONE a higher goal reopens the session so the
         * user can continue with the next tasbih.
         */
        public int setGoal(int value) {
            if (value < 1 || value > MAX_GOAL) return REFUSED;
            if (phase == COUNTING && value <= done) return REFUSED;
            goal = value;
            if (phase == ROUND_DONE && done >= goal) {
                phase = SESSION_DONE;
                return SESSION_COMPLETED;
            }
            if (phase == SESSION_DONE && done < goal) {
                phase = ROUND_DONE;
                return REOPENED;
            }
            return SET;
        }

        // ----- spoken labels and messages (English, one swipe each)

        /** Big display line. */
        public String displayLine() {
            if (phase == ROUND_DONE) return done + " tasbih completed";
            if (phase == SESSION_DONE) return "Session completed";
            return "Count " + count + " of " + target;
        }

        /** Session progress line under the display. */
        public String sessionLine() {
            if (phase == ROUND_DONE) {
                return "Completed " + done + " of " + goal
                    + " tasbih. Next is tasbih " + (done + 1)
                    + " of " + goal + ".";
            }
            if (phase == SESSION_DONE) {
                return done == goal
                    ? "Completed " + done + " of " + goal + " tasbih."
                    : "Completed tasbih " + done + ". Goal was "
                        + goal + " tasbih.";
            }
            return "Tasbih " + currentRound() + " of " + goal
                + ". Completed tasbih " + done + ".";
        }

        /** Count button label: name + count + session together. */
        public String countButtonLabel() {
            if (phase == ROUND_DONE) {
                return "Count stopped. " + done
                    + " tasbih completed, " + done + " of " + goal
                    + ". Use the Start next tasbih button to continue,"
                    + " or the Stop here button to finish.";
            }
            if (phase == SESSION_DONE) {
                return "Count stopped. Session completed, " + done
                    + " of " + goal + " tasbih. Use the Start new"
                    + " session button to begin again.";
            }
            return "Count, " + count + " of " + target + ", tasbih "
                + currentRound() + " of " + goal
                + ". Tap to add one.";
        }

        public String nextButtonLabel() {
            if (phase == ROUND_DONE) {
                return "Start next tasbih, tasbih " + (done + 1)
                    + " of " + goal + ". Count 0 of " + target + ".";
            }
            if (phase == SESSION_DONE) {
                return "Start next tasbih, session already completed."
                    + " Use the Start new session button to begin"
                    + " again.";
            }
            return "Start next tasbih, not yet. Finish the current"
                + " tasbih first. Count " + count + " of " + target
                + ".";
        }

        /**
         * The stop / reset / start-new button: one button whose label
         * and action follow the phase, always saying exactly what a
         * tap will do.
         */
        public String sessionButtonLabel() {
            if (phase == ROUND_DONE) {
                return "Stop here. Finish the session with " + done
                    + " tasbih completed.";
            }
            if (phase == SESSION_DONE) {
                return "Start new session. Goal " + goal
                    + " tasbih, count 0 of " + target
                    + " in each tasbih.";
            }
            return "Reset whole session. Completed tasbih " + done
                + " of " + goal + ", count " + count + " of "
                + target + ".";
        }

        public String resetCurrentLabel() {
            if (phase != COUNTING) {
                return "Reset current tasbih count, not available."
                    + (phase == ROUND_DONE
                        ? " This tasbih is already completed. Use the"
                            + " Stop here button to finish the session."
                        : " The session is already completed. Use the"
                            + " Start new session button to begin again.");
            }
            return "Reset current tasbih count to zero. Count "
                + count + " of " + target + ".";
        }

        /**
         * Announcement when a tasbih or the whole session completes.
         * Starts with the owner's words: "1 tasbih completed".
         */
        public String completionMessage() {
            if (phase == SESSION_DONE) {
                return done + " tasbih completed. Session completed."
                    + (done == goal ? ""
                        : " Goal was " + goal + " tasbih.");
            }
            return done + " tasbih completed. Completed " + done
                + " of " + goal + " tasbih. Start the next tasbih,"
                + " or stop here.";
        }

        /** Announcement for a tap while counting is stopped. */
        public String blockedMessage() {
            if (phase == SESSION_DONE) {
                return "Session completed. Count is stopped. Start a"
                    + " new session to begin again.";
            }
            return done + " tasbih completed. Count is stopped."
                + " Start the next tasbih, or stop here.";
        }
    }
}
