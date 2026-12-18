package __PACKAGE__;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Paragraph reflow for Document Reader: joins lines that were only
 * wrapped by the page (OCR lines, PDF text-layer lines, plain-text
 * line breaks) back into whole paragraphs, so one swipe reads one
 * paragraph and copied text has no broken lines or broken words.
 *
 * Conservative by design: it never invents text and never joins
 * across a blank line (a real paragraph break), a heading/label
 * line (for example "Result:" or "Man of the Match:") or a list
 * item. Broken words are rejoined only in clear cases:
 *   "top-" + "scored"      -> "top-scored"  (compound keeps hyphen)
 *   "informa-" + "tion"    -> "information" (typeset hyphen dropped)
 *   "top" + "-" + "scored" -> "top-scored"  (hyphen on its own line)
 *   "e" + "ach."           -> "each."       (one-letter fragment)
 *   "total of 1" + "29/8"  -> "total of 129/8" (split number/score)
 * Urdu/Arabic-script lines join with a space like other prose;
 * Urdu words are never glued together, except a lone split-off
 * letter, mirroring Ocr.normalize.
 *
 * Pure Java (no Android imports) so it can be unit-tested on
 * desktop, like DocParse. Used by Ocr.chunks (OCR pages) and by
 * DocParse.splitParagraphs / htmlToParagraphs (extracted text).
 * Table rows (CSV/XLSX) never pass through here.
 */
public final class Reflow {
    private Reflow() {}

    /** Whole text -> paragraphs (blank line = paragraph break). */
    public static List<String> paragraphs(String text) {
        List<String> out = new ArrayList<String>();
        if (text == null) return out;
        String norm = text.replace("\r\n", "\n").replace('\r', '\n')
            .replace("\f", "\n\n");
        for (String block : norm.split("\n[ \t]*\n")) {
            out.addAll(block(block));
        }
        return out;
    }

    /**
     * One blank-line block -> one or more paragraphs. Heading and
     * list lines become their own entries; wrapped prose lines
     * join into the paragraph (or list item) they belong to.
     */
    public static List<String> block(String block) {
        List<String> lines = new ArrayList<String>();
        for (String raw : block.split("\n")) {
            String line = raw.trim().replaceAll("[ \t]+", " ");
            if (!line.isEmpty()) lines.add(line);
        }
        lines = mergeFragmentLines(lines);
        List<String> out = new ArrayList<String>();
        StringBuilder cur = new StringBuilder();
        String lastLine = "";
        boolean headingOpen = false;
        for (String line : lines) {
            // Wrapped continuation of a label line with a value,
            // e.g. "Result: Pakistan won by five" / "wickets ...":
            // a lowercase start continues the heading entry.
            if (headingOpen && startsWithLowerLatin(line)) {
                appendJoined(cur, lastLine, line);
                lastLine = line;
                headingOpen = false;
                flush(out, cur);
                lastLine = "";
                continue;
            }
            if (headingOpen) {
                flush(out, cur);
                lastLine = "";
                headingOpen = false;
            }
            if (isHeading(line) || isListItem(line)) {
                flush(out, cur);
                cur.append(line);
                lastLine = line;
                // A heading stands alone; a list item may still
                // collect its wrapped continuation lines.
                if (isHeading(line) && !headingHasValue(line)) {
                    flush(out, cur);
                    lastLine = "";
                } else if (isHeading(line)) {
                    headingOpen = true;
                }
                continue;
            }
            if (cur.length() == 0) {
                cur.append(line);
            } else {
                appendJoined(cur, lastLine, line);
            }
            lastLine = line;
        }
        flush(out, cur);
        List<String> repaired = new ArrayList<String>();
        for (String p : out) repaired.add(repairJoined(p));
        return repaired;
    }

    private static void flush(List<String> out, StringBuilder cur) {
        if (cur.length() > 0) {
            out.add(cur.toString().trim());
            cur.setLength(0);
        }
    }

    // ---------- fragment lines (OCR split a word/number) ----------

    /**
     * Merge lines that are only a fragment of a word before the
     * main join: a lone "-" between two word parts, and a lone
     * lowercase letter whose word continues on the next line
     * ("e" / "ach."). Real one-letter words ("a", "I") and a lone
     * Urdu word are never merged this way.
     */
    private static List<String> mergeFragmentLines(List<String> lines) {
        List<String> out = new ArrayList<String>();
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            // "top" / "-" / "scored" -> "top-" then "scored",
            // which the hyphen rule joins as a compound.
            if (isLoneHyphen(line) && !out.isEmpty()
                    && i + 1 < lines.size()
                    && endsWithWordChar(out.get(out.size() - 1))
                    && startsWithWordChar(lines.get(i + 1))) {
                int last = out.size() - 1;
                out.set(last, out.get(last) + "-");
                continue;
            }
            // "e" / "ach." -> "each." as one line, so the main
            // join only has to add the space before it.
            if (line.length() == 1 && isLowerLatin(line.charAt(0))
                    && line.charAt(0) != 'a' && line.charAt(0) != 'i'
                    && i + 1 < lines.size()
                    && startsWithLowerLatin(lines.get(i + 1))
                    && fragmentJoins(line, firstWord(lines.get(i + 1)))) {
                out.add(line + lines.get(i + 1));
                i++;
                continue;
            }
            out.add(line);
        }
        return out;
    }

    private static boolean isLoneHyphen(String line) {
        return line.equals("-") || line.equals("\u2010")
            || line.equals("\u2011");
    }

    /**
     * Is "x" + nextWord a split word rather than two words?
     * Yes when the joined word is a common word, or the next
     * fragment is not itself a common word and is short
     * ("ach", "tion"). "x" + "team" stays two words.
     */
    private static boolean fragmentJoins(String letter, String next) {
        String frag = stripPunct(next).toLowerCase();
        if (frag.length() < 2) return false;
        if (COMMON.contains(letter + frag)) return true;
        return frag.length() <= 4 && !COMMON.contains(frag);
    }

    // ---------- joining two wrapped lines ----------

    /** Append next line to cur, choosing glue or a space. */
    private static void appendJoined(StringBuilder cur, String prev,
            String next) {
        // Typeset hyphen at the end of the line: rejoin the word.
        if (endsWithHyphen(prev) && startsWithWordChar(next)
                && !isArabicScript(prev)) {
            String left = lastWord(prev.substring(0, prev.length() - 1));
            String right = firstWord(next);
            cur.setLength(cur.length() - 1); // drop the hyphen
            if (keepHyphen(left, right)) cur.append('-');
            cur.append(next);
            return;
        }
        if (glueNoSpace(prev, next)) {
            cur.append(next);
        } else {
            cur.append(' ').append(next);
        }
    }

    /** Cases where the wrap split inside a token: no space. */
    private static boolean glueNoSpace(String prev, String next) {
        if (prev.isEmpty() || next.isEmpty()) return false;
        char p = prev.charAt(prev.length() - 1);
        char n = next.charAt(0);
        // Wrapped punctuation belongs to the word before it.
        if (".,!?;:%)]}".indexOf(n) >= 0) return true;
        if (n == '\u06d4' || n == '\u060c' || n == '\u061f'
                || n == '\u061b') return true; // Urdu . , ? ;
        // Opening bracket/quote at line end.
        if ("([{".indexOf(p) >= 0) return true;
        // Split number or score: "total of 1" / "29/8 ...",
        // "129/" / "8", "19" / ".5 overs". A plain year followed
        // by a plain number sentence is NOT glued.
        if (Character.isDigit(p) && Character.isDigit(n)) {
            String a = lastWord(prev);
            String b = firstWord(next);
            if (a.length() == 1 && stripPunct(b).length() >= 2) return true;
            if (b.indexOf('/') >= 0 || b.indexOf('.') >= 0
                    || b.indexOf(',') >= 0) return true;
            return false;
        }
        if (Character.isDigit(p) && n == '.'
                && next.length() > 1
                && Character.isDigit(next.charAt(1))) return true;
        // "129/" / "8" and "and/" / "or": slash inside a token.
        if (p == '/' && prev.length() > 1
                && Character.isLetterOrDigit(
                    prev.charAt(prev.length() - 2))
                && Character.isLetterOrDigit(n)) return true;
        // Split web address: "www.example." / "com/page".
        String a = lastWord(prev);
        if (p == '.' && a.indexOf('.') < a.length() - 1
                && (isLowerLatin(n) || Character.isDigit(n))) {
            return true;
        }
        // Lone Arabic-script letter split off the word before it
        // (never the word "و"), mirroring Ocr.normalize.
        if (next.length() == 1 && isArabicLetter(n) && n != '\u0648'
                && isArabicScript(prev)) return true;
        return false;
    }

    /**
     * Compound hyphen ("top-scored", "well-known", "five-wicket")
     * or typeset word-break hyphen ("informa-tion")? Keep the
     * hyphen for known compound parts, number words, a capitalised
     * second part (names) and digit ranges; otherwise drop it.
     */
    static boolean keepHyphen(String left, String right) {
        String l = stripPunct(left).toLowerCase();
        String r = stripPunct(right).toLowerCase();
        if (l.isEmpty() || r.isEmpty()) return true;
        if (COMPOUND_LEFT.contains(l) || COMPOUND_RIGHT.contains(r)) {
            return true;
        }
        if (NUMBER_WORDS.contains(l)) return true;
        if (Character.isDigit(l.charAt(l.length() - 1))
                && Character.isDigit(r.charAt(0))) return true;
        String rawRight = stripPunct(right);
        if (!rawRight.isEmpty()
                && Character.isUpperCase(rawRight.charAt(0))) {
            return true;
        }
        return false;
    }

    // ---------- repairs inside already-joined text ----------

    private static final Pattern SPACED_HYPHEN = Pattern.compile(
        "([A-Za-z]+) - ([A-Za-z]+)");
    private static final Pattern HYPHEN_SPACE = Pattern.compile(
        "([A-Za-z]+)- ([a-z]+)");
    private static final Pattern SPLIT_SCORE = Pattern.compile(
        "\\b(\\d) (\\d+/\\d+)");
    private static final Pattern LONE_LETTER = Pattern.compile(
        "\\b([bcdefghjklmnpqrstvwxyz]) ([a-z]{2,})([.,!?;:]?)");
    private static final Pattern SPACE_BEFORE_PUNCT = Pattern.compile(
        " +([.,!?;:%\u06d4\u060c\u061f\u061b])");

    /**
     * Fix the same breaks when line ends were already lost (the
     * hOCR paragraph path joins lines with spaces first, giving
     * "top - scored", "total of 1 29/8", "one wicket e ach.").
     * Only clear cases; a spaced dash between ordinary words
     * ("Pakistan - India") is left alone.
     */
    public static String repairJoined(String text) {
        String s = text.replaceAll("[ \t]+", " ").trim();
        s = SPACE_BEFORE_PUNCT.matcher(s).replaceAll("$1");
        s = SPLIT_SCORE.matcher(s).replaceAll("$1$2");
        Matcher m = SPACED_HYPHEN.matcher(s);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String l = m.group(1).toLowerCase();
            String r = m.group(2).toLowerCase();
            boolean compound = COMPOUND_LEFT.contains(l)
                || COMPOUND_RIGHT.contains(r)
                || NUMBER_WORDS.contains(l);
            String rep = compound
                ? m.group(1) + "-" + m.group(2) : m.group(0);
            m.appendReplacement(sb, Matcher.quoteReplacement(rep));
        }
        m.appendTail(sb);
        s = sb.toString();
        m = HYPHEN_SPACE.matcher(s);
        sb = new StringBuffer();
        while (m.find()) {
            String rep = m.group(1)
                + (keepHyphen(m.group(1), m.group(2)) ? "-" : "")
                + m.group(2);
            m.appendReplacement(sb, Matcher.quoteReplacement(rep));
        }
        m.appendTail(sb);
        s = sb.toString();
        m = LONE_LETTER.matcher(s);
        sb = new StringBuffer();
        while (m.find()) {
            String rep = fragmentJoins(m.group(1), m.group(2))
                ? m.group(1) + m.group(2) + m.group(3) : m.group(0);
            m.appendReplacement(sb, Matcher.quoteReplacement(rep));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    // ---------- heading / list detection ----------

    private static final Pattern LABEL = Pattern.compile(
        "^([^:]{1,45}):(\\s.*)?$");
    private static final Pattern LIST_ITEM = Pattern.compile(
        "^([-*\\u2022\\u00b7]|\\d{1,3}[.)]|[A-Za-z][.)]"
        + "|[\\u0660-\\u0669\\u06f0-\\u06f9]{1,3}[\\u06d4.)])\\s+\\S.*");
    private static final Pattern MARKDOWN_HEADING = Pattern.compile(
        "^#{1,6}\\s+\\S.*");
    private static final Pattern CHAPTER = Pattern.compile(
        "^(Chapter|CHAPTER|Part|PART|\\u0628\\u0627\\u0628"
        + "|\\u062d\\u0635\\u06c1)\\s+\\S{1,30}$");

    /**
     * A line that stands alone: "Match 12:", "Result: ...",
     * "Man of the Match: ...", "Venue: ...", an Urdu label ending
     * in ":", a markdown heading, a chapter line, or a short
     * ALL-CAPS line. A wrapped prose line that merely contains a
     * colon later in the sentence is not a heading.
     */
    static boolean isHeading(String line) {
        if (MARKDOWN_HEADING.matcher(line).matches()) return true;
        if (CHAPTER.matcher(line).matches()) return true;
        Matcher m = LABEL.matcher(line);
        if (m.matches()) {
            String label = m.group(1).trim();
            String[] words = label.split("\\s+");
            if (words.length <= 5 && line.length() <= 90
                    && labelWordsLookLikeLabel(words)) {
                return true;
            }
        }
        // Short ALL-CAPS line with no sentence ending.
        if (line.length() <= 60 && !line.endsWith(".")
                && !line.endsWith(",") && !line.endsWith("\u06d4")) {
            int letters = 0, upper = 0;
            for (int i = 0; i < line.length(); i++) {
                char c = line.charAt(i);
                if (Character.isLetter(c)) {
                    letters++;
                    if (Character.isUpperCase(c)) upper++;
                }
            }
            if (letters >= 4 && upper == letters) return true;
        }
        return false;
    }

    /**
     * Label words are capitalised ("Man of the Match"), a number
     * ("Match 12"), or Arabic script ("نتیجہ"). A lowercase prose
     * start ("he said: ...") is not a label.
     */
    private static boolean labelWordsLookLikeLabel(String[] words) {
        for (String w : words) {
            if (w.isEmpty()) return false;
            char c = w.charAt(0);
            if (Character.isDigit(c) || isArabicLetter(c)) continue;
            if (Character.isUpperCase(c)) continue;
            String lw = w.toLowerCase();
            if (lw.equals("of") || lw.equals("the") || lw.equals("and")
                    || lw.equals("in") || lw.equals("on")
                    || lw.equals("for")) continue;
            return false;
        }
        return true;
    }

    private static boolean headingHasValue(String line) {
        Matcher m = LABEL.matcher(line);
        return m.matches() && m.group(2) != null
            && !m.group(2).trim().isEmpty();
    }

    static boolean isListItem(String line) {
        return LIST_ITEM.matcher(line).matches();
    }

    // ---------- small helpers ----------

    private static boolean endsWithHyphen(String s) {
        if (s.isEmpty()) return false;
        char c = s.charAt(s.length() - 1);
        return c == '-' || c == '\u2010' || c == '\u2011';
    }

    private static boolean endsWithWordChar(String s) {
        return !s.isEmpty() && Character.isLetterOrDigit(
            s.charAt(s.length() - 1));
    }

    private static boolean startsWithWordChar(String s) {
        return !s.isEmpty() && Character.isLetterOrDigit(s.charAt(0));
    }

    private static boolean startsWithLowerLatin(String s) {
        return !s.isEmpty() && isLowerLatin(s.charAt(0));
    }

    private static boolean isLowerLatin(char c) {
        return c >= 'a' && c <= 'z';
    }

    private static boolean isArabicLetter(char c) {
        return c >= 0x0600 && c <= 0x06FF && Character.isLetter(c);
    }

    private static boolean isArabicScript(String s) {
        int arabic = 0, latin = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 0x0600 && c <= 0x06FF) arabic++;
            else if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) {
                latin++;
            }
        }
        return arabic > latin;
    }

    private static String firstWord(String s) {
        String t = s.trim();
        int sp = t.indexOf(' ');
        return sp < 0 ? t : t.substring(0, sp);
    }

    private static String lastWord(String s) {
        String t = s.trim();
        int sp = t.lastIndexOf(' ');
        return sp < 0 ? t : t.substring(sp + 1);
    }

    private static String stripPunct(String s) {
        int a = 0, b = s.length();
        while (a < b && !Character.isLetterOrDigit(s.charAt(a))) a++;
        while (b > a && !Character.isLetterOrDigit(s.charAt(b - 1))) b--;
        return s.substring(a, b);
    }

    private static Set<String> set(String words) {
        Set<String> s = new HashSet<String>();
        for (String w : words.split(" ")) s.add(w);
        return s;
    }

    /** Left parts that form hyphenated compounds when wrapped. */
    private static final Set<String> COMPOUND_LEFT = set(
        "top well high low full half long short first second third "
        + "man match run mother father brother sister self cross "
        + "mid pre post non all out over under up down left right "
        + "hard fast slow quick ready free open close");
    /** Right parts that form hyphenated compounds when wrapped. */
    private static final Set<String> COMPOUND_RIGHT = set(
        "scored known made time class rate side line going looking "
        + "wicket run runs over overs ball balls man men woman "
        + "handed arm leg length term day night year old new born "
        + "free proof tight wide deep high low level order");
    private static final Set<String> NUMBER_WORDS = set(
        "one two three four five six seven eight nine ten eleven "
        + "twelve thirteen fourteen fifteen sixteen seventeen "
        + "eighteen nineteen twenty thirty forty fifty hundred");
    /**
     * Common words, only to tell a split fragment ("e"+"ach")
     * from two real words ("x"+"team"). Not a dictionary and
     * never used to change a word's spelling.
     */
    private static final Set<String> COMMON = set(
        "the and for with from that this was were are has have had "
        + "not but all can her his its one our out you your they "
        + "them then than into over under after before each other "
        + "more most many much such only also just like when what "
        + "where which while about would there their these those "
        + "being been will shall should could team runs run over "
        + "overs ball balls wicket wickets match innings total "
        + "score scored player players captain won win lost draw "
        + "day night year time first second third last next new "
        + "good well back down off per via");
}
