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
 * across a heading/label line (for example "Result:" or "Man of
 * the Match:") or into a list item. A blank line is normally a
 * real paragraph break and is kept, BUT a blank line is not
 * always a paragraph break: many PDFs emit one text object per
 * visual line (DocParse.pdfText turns each ET into a blank
 * line) and Tesseract hOCR often emits one ocr_par per visual
 * line (Ocr.orderParagraphs joins those with blank lines), so
 * on such pages every wrapped line arrives blank-line
 * separated ("In reply, Gilgit" / "-" / "Baltistan managed",
 * "total of 1" / "29/8"). Treating those blank lines as
 * paragraph breaks was the v2.4.0 bug: the joining below never
 * saw two lines together. So paragraphs() also joins across a
 * blank line when the break is clearly mid-sentence (hyphen or
 * fragment, lowercase continuation, comma/function-word ending,
 * split number/score), and when most entries on the page end
 * without sentence-ending punctuation the blank lines are
 * really line breaks, so entries join until a sentence ends.
 * A previous entry ending in . ! ? or the Urdu/Hindi full stop
 * still breaks, as do headings and list items.
 * Broken words are rejoined only in clear cases:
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

    /**
     * Whole text -> paragraphs. Blank lines are paragraph
     * breaks, except clear mid-sentence breaks (see class doc):
     * those join, so one swipe reads a complete sentence or
     * paragraph on every path (embedded PDF text, Tesseract
     * OCR, Kraken lines, plain text, HTML), every language.
     */
    public static List<String> paragraphs(String text) {
        List<String> out = new ArrayList<String>();
        if (text == null) return out;
        String norm = text.replace("\r\n", "\n").replace('\r', '\n')
            .replace("\f", "\n\n");
        List<String> entries = new ArrayList<String>();
        List<Boolean> blankBefore = new ArrayList<Boolean>();
        for (String block : norm.split("\n[ \t]*\n")) {
            List<String> blockEntries = block(block);
            for (int i = 0; i < blockEntries.size(); i++) {
                // Only the first entry of a block had a blank
                // line before it (and not the very first entry).
                blankBefore.add(Boolean.valueOf(
                    i == 0 && !entries.isEmpty()));
                entries.add(blockEntries.get(i));
            }
        }
        boolean fragmented = isFragmented(entries);
        for (int i = 0; i < entries.size(); i++) {
            String entry = entries.get(i);
            if (!out.isEmpty() && blankBefore.get(i).booleanValue()
                    && mergeAcrossBlank(out.get(out.size() - 1),
                        entry, fragmented)) {
                int last = out.size() - 1;
                if (isLoneHyphen(entry)) {
                    // "Gilgit" / "-" / "Baltistan": park the
                    // hyphen on the previous entry; the next
                    // entry then joins by the hyphen rule.
                    out.set(last, out.get(last) + "-");
                } else {
                    StringBuilder cur =
                        new StringBuilder(out.get(last));
                    appendJoined(cur, out.get(last), entry);
                    out.set(last, repairJoined(cur.toString()));
                }
            } else {
                out.add(entry);
            }
        }
        return out;
    }

    /**
     * True when blank lines on this page are really visual line
     * breaks (one PDF text object or one hOCR paragraph per
     * line): most prose entries end without sentence-ending
     * punctuation. Headings, labels and list items do not
     * count. A normal document, whose paragraphs end with a
     * full stop, is not fragmented, so its blank lines stay
     * paragraph breaks unless a break is clearly mid-sentence.
     */
    private static boolean isFragmented(List<String> entries) {
        int prose = 0, noTerminal = 0;
        for (String e : entries) {
            if (isHeading(e) || isListItem(e)) continue;
            prose++;
            if (!endsTerminal(e)) noTerminal++;
        }
        return prose >= 3 && noTerminal >= 2
            && noTerminal * 5 >= prose * 2;
    }

    /**
     * May next join prev across a blank line? Only a clear
     * mid-sentence break, or any non-terminal break on a
     * fragmented (line-per-blank-line) page. Never into a
     * heading or list item, never out of a heading without a
     * value, and never past sentence-ending punctuation
     * (abbreviations and initials excepted).
     */
    private static boolean mergeAcrossBlank(String prev,
            String next, boolean fragmented) {
        if (prev.isEmpty() || next.isEmpty()) return false;
        if (isLoneHyphen(next)) return endsWithWordChar(prev);
        if (isHeading(next) || isListItem(next)) return false;
        // Fragment continuations, clear in any context.
        if (endsWithHyphen(prev) && startsWithWordChar(next)) {
            return true;
        }
        if (glueNoSpace(prev, next)) return true;
        if (next.length() == 1 && isLowerLatin(next.charAt(0))
                && next.charAt(0) != 'a' && next.charAt(0) != 'i'
                && endsWithWordChar(prev)) return true;
        if (prev.length() == 1 && isLowerLatin(prev.charAt(0))
                && prev.charAt(0) != 'a' && prev.charAt(0) != 'i'
                && startsWithLowerLatin(next)) return true;
        if (endsTerminal(prev)) return endsAbbreviation(prev);
        boolean prevHeading = isHeading(prev);
        if (prevHeading) {
            // "Result: Pakistan won by five" / "wickets ...":
            // a label value may wrap; a bare label may not.
            return headingHasValue(prev)
                && (startsLower(next) || fragmented);
        }
        if (isListItem(prev)) {
            return startsLower(next) || fragmented
                || endsFunctionWord(prev) || endsMidSentence(prev);
        }
        if (startsLower(next)) return true;
        if (endsMidSentence(prev)) return true;
        if (endsFunctionWord(prev)) return true;
        // Next entry opens with a conjunction/function word
        // ("... " / "and ...", Urdu/Hindi "and ..."): a
        // sentence does not start a paragraph that way here.
        if (startsFunctionWord(next)) return true;
        // "... in their allotted" / "20 overs.": a number
        // continuing a prose line, not a heading.
        if (startsDigit(next) && wordCount(prev) >= 2
                && !isTitleCase(prev)) return true;
        if (fragmented) return true;
        // Caseless scripts (Urdu, Arabic, Hindi, Bengali,
        // Punjabi) have no capital letter to signal a new
        // paragraph: a long prose line ending without the
        // full stop is a wrapped line. Short lines may be
        // headings and stay separate.
        if (wordCount(prev) >= 6 && isCaselessScript(prev)
                && isCaselessScript(next)) return true;
        // Sparse page: a short prose fragment that is not a
        // title-case heading line ("The match ended" / "In a
        // draw.") still joins; a short title-case line
        // ("Match Summary", one name) stays its own entry.
        return wordCount(prev) <= 5 && !isTitleCase(prev)
            && endsLowerWord(prev);
    }

    /** Ends with sentence-ending punctuation (any language). */
    private static boolean endsTerminal(String s) {
        String t = stripClosers(s);
        if (t.isEmpty()) return false;
        char c = t.charAt(t.length() - 1);
        return ".!?\u2026\u0964\u0965\u06d4\u061f"
            .indexOf(c) >= 0
            || c == '\u3002' || c == '\uff01' || c == '\uff1f'
            || c == '\u0589' || c == '\u1362';
    }

    /** Ends mid-sentence: comma, semicolon or prose colon. */
    private static boolean endsMidSentence(String s) {
        String t = stripClosers(s);
        if (t.isEmpty()) return false;
        char c = t.charAt(t.length() - 1);
        return c == ',' || c == ';' || c == ':' || c == '\u060c'
            || c == '\u061b';
    }

    private static String stripClosers(String s) {
        String t = s.trim();
        while (!t.isEmpty()) {
            char c = t.charAt(t.length() - 1);
            if ("\"'\u201d\u2019\u00bb)]}".indexOf(c) < 0) break;
            t = t.substring(0, t.length() - 1).trim();
        }
        return t;
    }

    /** "Mr." / "Dr." / "U.S." / initial "A." is not a break. */
    private static boolean endsAbbreviation(String s) {
        String t = stripClosers(s);
        if (!t.endsWith(".")) return false;
        String w = lastWord(t);
        if (w.length() == 2
                && Character.isUpperCase(w.charAt(0))) return true;
        if (w.matches("([A-Za-z]\\.)+")) return true;
        return ABBREVIATIONS.contains(
            stripPunct(w).toLowerCase());
    }

    private static boolean endsFunctionWord(String s) {
        String w = stripPunct(lastWord(stripClosers(s)));
        return FUNCTION_WORDS.contains(w.toLowerCase())
            || FUNCTION_WORDS.contains(w);
    }

    private static boolean startsFunctionWord(String s) {
        String w = stripPunct(firstWord(s.trim()));
        return FUNCTION_WORDS.contains(w.toLowerCase())
            || FUNCTION_WORDS.contains(w);
    }

    private static boolean startsDigit(String s) {
        String t = s.trim();
        return !t.isEmpty() && Character.isDigit(t.charAt(0));
    }

    /** Mostly letters from a script without letter case. */
    private static boolean isCaselessScript(String s) {
        int caseless = 0, cased = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!Character.isLetter(c)) continue;
            if ((c >= 0x0590 && c <= 0x08FF)      // Hebrew/Arabic
                    || (c >= 0x0900 && c <= 0x0D7F) // Indic scripts
                    || (c >= 0x4E00 && c <= 0x9FFF)) { // CJK
                caseless++;
            } else {
                cased++;
            }
        }
        return caseless > 0 && caseless >= cased;
    }

    private static boolean startsLower(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isLetter(c)) {
                return Character.isLowerCase(c);
            }
            if (Character.isDigit(c)) return false;
        }
        return false;
    }

    private static boolean endsLowerWord(String s) {
        String w = stripPunct(lastWord(stripClosers(s)));
        return !w.isEmpty() && Character.isLowerCase(w.charAt(0));
    }

    private static int wordCount(String s) {
        String t = s.trim();
        return t.isEmpty() ? 0 : t.split("\\s+").length;
    }

    /** Short line where every word is capitalised: heading-like. */
    private static boolean isTitleCase(String s) {
        String[] words = s.trim().split("\\s+");
        if (words.length > 6) return false;
        boolean anyUpper = false;
        for (String w : words) {
            String t = stripPunct(w);
            if (t.isEmpty()) continue;
            char c = t.charAt(0);
            if (Character.isDigit(c)) continue;
            if (Character.isUpperCase(c)) { anyUpper = true; continue; }
            String lw = t.toLowerCase();
            if (lw.equals("of") || lw.equals("the")
                    || lw.equals("and") || lw.equals("in")
                    || lw.equals("on") || lw.equals("for")
                    || lw.equals("a") || lw.equals("an")) continue;
            return false;
        }
        return anyUpper;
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
            || line.equals("\u2011") || line.equals("\u00ad");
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
        if (endsWithHyphen(prev) && startsWithWordChar(next)) {
            String left = lastWord(prev.substring(0, prev.length() - 1));
            String right = firstWord(next);
            char hyphen = prev.charAt(prev.length() - 1);
            cur.setLength(cur.length() - 1); // drop the hyphen
            // Soft hyphen is always a break mark, never kept.
            // Arabic-script compounds keep their hyphen and
            // glue with no space, like Latin compounds.
            if (hyphen != '\u00ad' && (isArabicScript(prev)
                    || keepHyphen(left, right))) cur.append('-');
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
        return c == '-' || c == '\u2010' || c == '\u2011'
            || c == '\u00ad';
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
    /** Abbreviations whose full stop is not a sentence end. */
    private static final Set<String> ABBREVIATIONS = set(
        "mr mrs ms dr st prof sr jr vs etc approx dept fig figs "
        + "no nos vol vols pp ed eds al inc ltd co gen sen govt "
        + "capt lt col sgt");
    /**
     * Words a sentence cannot end with: a blank line after one
     * of these is a wrapped line, not a paragraph break.
     * English, Turkish and Urdu (Arabic script, escaped).
     */
    private static final Set<String> FUNCTION_WORDS = set(
        "a an the of in on at to for with by from and or but as "
        + "into over under after before between through during "
        + "per via is are was were be been being has have had "
        + "will would can could should may might must not than "
        + "that this these those it its he she they we you his "
        + "her their our your my him them us who whom which "
        + "what when where while if so such more most other "
        + "another each any all both few many much own same too "
        + "very just also only even still already yet ve bir de "
        + "da ile i\u00e7in gibi \u00e7ok "
        + "\u06a9\u0627 \u06a9\u06cc \u06a9\u06d2 "
        + "\u0645\u06cc\u06ba \u0646\u06d2 \u06a9\u0648 "
        + "\u0633\u06d2 \u0627\u0648\u0631 \u067e\u0631 "
        + "\u0628\u06be\u06cc \u062a\u06be\u0627 "
        + "\u062a\u06be\u06cc \u062a\u06be\u06d2 "
        + "\u06c1\u06d2 \u06c1\u06cc\u06ba \u06c1\u0648 "
        + "\u06af\u0627 \u06af\u06cc \u06af\u06d2 "
        + "\u0648\u0627\u0644\u0627 \u0648\u0627\u0644\u06cc "
        + "\u0648\u0627\u0644\u06d2 \u06cc\u06c1 "
        + "\u0648\u06c1 \u0627\u0633 \u0627\u0646 "
        + "\u062c\u0648 \u06a9\u06c1 \u0646\u06c1 "
        + "\u0646\u06c1\u06cc\u06ba \u0627\u06af\u0631 "
        + "\u0645\u06af\u0631 \u0644\u06cc\u06a9\u0646 "
        + "\u067e\u06be\u0631 \u0627\u0628 \u062c\u0628 "
        + "\u062a\u0628 \u062a\u06a9 \u0644\u06cc\u06d2 "
        + "\u0628\u0639\u062f \u067e\u06c1\u0644\u06d2 "
        + "\u0633\u0627\u062a\u06be \u0628\u063a\u06cc\u0631 "
        + "\u0914\u0930 \u092d\u0940 \u0915\u093e \u0915\u0940 "
        + "\u0915\u0947 \u092e\u0947\u0902 \u0928\u0947 "
        + "\u0915\u094b \u0938\u0947 \u092a\u0930 \u0925\u093e "
        + "\u0925\u0940 \u0925\u0947 \u0939\u0948 \u0939\u0948\u0902 "
        + "\u092f\u0939 \u0935\u0939 \u0907\u0938 \u0907\u0928 "
        + "\u091c\u094b \u0915\u093f \u0928\u0939\u0940\u0902 "
        + "\u0905\u0917\u0930 \u0932\u0947\u0915\u093f\u0928 "
        + "\u092b\u093f\u0930 \u0905\u092c \u091c\u092c "
        + "\u0924\u092c \u0924\u0915 \u0932\u093f\u090f "
        + "\u092c\u093e\u0926 \u092a\u0939\u0932\u0947 "
        + "\u0938\u093e\u0925 \u092c\u093f\u0928\u093e "
        + "\u098f\u09ac\u0982 \u0993 \u0995\u09bf\u09a8\u09cd\u09a4\u09c1 "
        + "\u09a4\u09ac\u09c7 \u09af\u09a6\u09bf \u09af\u0996\u09a8 "
        + "\u09a4\u0996\u09a8 \u09aa\u09b0\u09cd\u09af\u09a8\u09cd\u09a4 "
        + "\u099c\u09a8\u09cd\u09af \u09aa\u09b0\u09c7 "
        + "\u0986\u0997\u09c7 \u09b8\u0999\u09cd\u0997\u09c7 "
        + "\u099b\u09be\u09a1\u09bc\u09be "
        + "\u0a05\u0a24\u0a47 \u0a35\u0a40 \u0a26\u0a3e "
        + "\u0a26\u0a40 \u0a26\u0a47 \u0a35\u0a3f\u0a71\u0a1a "
        + "\u0a28\u0a47 \u0a28\u0a42\u0a70 \u0a24\u0a4b\u0a02 "
        + "\u0a2a\u0a30 \u0a38\u0a40 \u0a39\u0a48 \u0a39\u0a28 "
        + "\u0a07\u0a39 \u0a09\u0a39 \u0a1c\u0a4b \u0a15\u0a3f "
        + "\u0a28\u0a39\u0a40\u0a02 \u0a1c\u0a47 \u0a2b\u0a3f\u0a30 "
        + "\u0a39\u0a41\u0a23 \u0a1c\u0a26\u0a4b\u0a02 "
        + "\u0a24\u0a71\u0a15 \u0a32\u0a08 \u0a2c\u0a3e\u0a05\u0a26 "
        + "\u0a2a\u0a39\u0a3f\u0a32\u0a3e\u0a02 \u0a28\u0a3e\u0a32");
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
