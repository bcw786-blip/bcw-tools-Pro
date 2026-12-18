package __PACKAGE__;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.Inflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Hand-written document text extraction (no libraries): PDF, Word
 * (docx + legacy doc best-effort), Excel (xlsx + legacy xls best-effort),
 * PowerPoint pptx, OpenDocument odt/ods/odp, EPUB, RTF, CSV/TSV, HTML,
 * XML, JSON, subtitles (srt/vtt), and every other text file (txt, md,
 * log, ini, code...) with encoding detection. Unknown files are sniffed:
 * text content opens as text, truly binary files get a plain message.
 * Pure Java (no Android imports) so it can be unit-tested on desktop.
 */
public final class DocParse {
    private DocParse() {}

    public static final class Page {
        public final String title;            // may be "" (plain page)
        public final List<String> paragraphs;
        Page(String title, List<String> paragraphs) {
            this.title = title; this.paragraphs = paragraphs;
        }
    }
    public static final class Doc {
        public String format = "";
        public String note = "";              // plain-words caveat, may be ""
        public final List<Page> pages = new ArrayList<Page>();
        /** 0-based PDF pages whose text is missing or garbled: OCR them. */
        public final List<Integer> ocrPages = new ArrayList<Integer>();
        public boolean isPdf = false;
    }
    public static final class DocException extends Exception {
        DocException(String message) { super(message); }
    }

    private static final int PAGE_CHARS = 2600;
    private static final int PAGE_LINES = 45;

    public static Doc parse(String name, String mime, byte[] data)
            throws DocException {
        return parse(name, mime, data, true);
    }

    public static Doc parse(String name, String mime, byte[] data,
            boolean reflow) throws DocException {
        if (data == null || data.length == 0) {
            throw new DocException("This file is empty, there is no text to read.");
        }
        String ext = extension(name);
        String m = mime == null ? "" : mime.toLowerCase();
        try {
            if (ext.equals("pdf") || m.equals("application/pdf")
                    || startsWith(data, "%PDF"))
                return parsePdf(data, reflow);
            if (isZip(data)) {
                Doc d = parseZip(name, ext, m, data);
                if (d != null) return d;
            }
            if (ext.equals("rtf") || m.contains("rtf")
                    || startsWith(data, "{\\rtf")) return parseRtf(data, reflow);
            if (ext.equals("doc") || m.equals("application/msword"))
                return parseLegacy(data, "Word document (old .doc format)");
            if (ext.equals("xls") || m.equals("application/vnd.ms-excel"))
                return parseLegacy(data, "Excel sheet (old .xls format)");
            if (ext.equals("ppt") || m.equals("application/vnd.ms-powerpoint"))
                return parseLegacy(data, "PowerPoint (old .ppt format)");
            // Everything else: text family + sniffing.
            return parseText(name, ext, m, data, reflow);
        } catch (DocException e) {
            throw e;
        } catch (Exception e) {
            throw new DocException("This document could not be read. "
                + "It may be damaged or in a format we do not support yet.");
        }
    }

    // ---------------- text family ----------------
    private static Doc parseText(String name, String ext, String mime,
            byte[] data, boolean reflow)
            throws DocException {
        String text = decodeText(data);
        if (text == null) {
            throw new DocException("This file does not contain readable text. "
                + "It looks like a binary file, for example a photo, audio or video, "
                + "which Document Reader does not open.");
        }
        Doc doc = new Doc();
        if (ext.equals("csv") || ext.equals("tsv") || mime.equals("text/csv")) {
            doc.format = ext.equals("tsv") ? "TSV table" : "CSV table";
            String sep = ext.equals("tsv") ? "\t" : ",";
            List<String> rows = new ArrayList<String>();
            String[] lines = text.split("\r\n|\r|\n");
            for (int i = 0; i < lines.length; i++) {
                if (lines[i].trim().isEmpty()) continue;
                List<String> cells = splitCsvLine(lines[i], sep.charAt(0));
                StringBuilder sb = new StringBuilder("Row ").append(i + 1).append(": ");
                for (int c = 0; c < cells.size(); c++) {
                    if (c > 0) sb.append(", ");
                    sb.append(cells.get(c).trim());
                }
                rows.add(sb.toString());
            }
            chunkLines(doc, rows, "");
            return finish(doc);
        }
        if (ext.equals("html") || ext.equals("htm") || ext.equals("xhtml")
                || mime.equals("text/html")) {
            doc.format = "Web page (HTML)";
            chunkParagraphs(doc, htmlToParagraphs(text, reflow), "");
            return finish(doc);
        }
        if (ext.equals("xml") || mime.contains("xml")) {
            doc.format = "XML file";
            chunkParagraphs(doc, htmlToParagraphs(text, reflow), "");
            if (doc.pages.isEmpty() || allBlank(doc)) {
                doc.pages.clear();
                chunkParagraphs(doc, splitParagraphs(text, reflow), "");
            }
            return finish(doc);
        }
        if (ext.equals("srt") || ext.equals("vtt")) {
            doc.format = "Subtitles";
            List<String> paras = new ArrayList<String>();
            for (String block : text.split("\r\n\r\n|\n\n|\r\r")) {
                StringBuilder sb = new StringBuilder();
                for (String line : block.split("\r\n|\r|\n")) {
                    String t = line.trim();
                    if (t.isEmpty() || t.matches("\\d+") || t.contains("-->")
                            || t.equals("WEBVTT")) continue;
                    if (sb.length() > 0) sb.append(' ');
                    sb.append(stripTags(t));
                }
                if (sb.length() > 0) paras.add(sb.toString());
            }
            chunkParagraphs(doc, paras, "");
            return finish(doc);
        }
        doc.format = ext.isEmpty() ? "Text file"
            : "Text file (." + ext + ")";
        chunkParagraphs(doc, splitParagraphs(text, reflow), "");
        return finish(doc);
    }

    /** Decode with BOM/encoding detection; null = looks binary. */
    static String decodeText(byte[] data) {
        try {
            if (data.length >= 3 && (data[0] & 0xFF) == 0xEF
                    && (data[1] & 0xFF) == 0xBB && (data[2] & 0xFF) == 0xBF) {
                return new String(data, 3, data.length - 3, "UTF-8");
            }
            if (data.length >= 2 && (data[0] & 0xFF) == 0xFF && (data[1] & 0xFF) == 0xFE) {
                return new String(data, 2, data.length - 2, "UTF-16LE");
            }
            if (data.length >= 2 && (data[0] & 0xFF) == 0xFE && (data[1] & 0xFF) == 0xFF) {
                return new String(data, 2, data.length - 2, "UTF-16BE");
            }
            // UTF-16 without BOM: many NULs on one side.
            int sample = Math.min(data.length, 2000);
            int evenNul = 0, oddNul = 0;
            for (int i = 0; i + 1 < sample; i += 2) {
                if (data[i] == 0) evenNul++;
                if (data[i + 1] == 0) oddNul++;
            }
            int pairs = Math.max(1, sample / 2);
            if (oddNul > pairs / 3 && evenNul < pairs / 20) {
                return new String(data, "UTF-16LE");
            }
            if (evenNul > pairs / 3 && oddNul < pairs / 20) {
                return new String(data, "UTF-16BE");
            }
            // Binary sniff: control bytes (except tab/newline/CR/FF).
            int control = 0;
            for (int i = 0; i < sample; i++) {
                int b = data[i] & 0xFF;
                if (b == 0) return null;
                if (b < 0x09 || (b > 0x0D && b < 0x20)) control++;
            }
            if (control > sample / 50) return null;
            // Strict UTF-8 first (Urdu/Arabic/Hindi), else Windows-1252.
            try {
                java.nio.charset.CharsetDecoder dec = Charset.forName("UTF-8")
                    .newDecoder()
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT);
                return dec.decode(java.nio.ByteBuffer.wrap(data)).toString();
            } catch (Exception e) {
                return new String(data, "windows-1252");
            }
        } catch (Exception e) {
            return null;
        }
    }

    private static List<String> splitCsvLine(String line, char sep) {
        List<String> out = new ArrayList<String>();
        StringBuilder cur = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (quoted) {
                if (c == '"') {
                    if (i + 1 < line.length() && line.charAt(i + 1) == '"') {
                        cur.append('"'); i++;
                    } else quoted = false;
                } else cur.append(c);
            } else if (c == '"') quoted = true;
            else if (c == sep) { out.add(cur.toString()); cur.setLength(0); }
            else cur.append(c);
        }
        out.add(cur.toString());
        return out;
    }

    static List<String> splitParagraphs(String text) {
        return splitParagraphs(text, true);
    }

    static List<String> splitParagraphs(String text, boolean reflow) {
        // Joining wrapped lines is basic correctness, not an
        // optional enhancement: it always runs, whatever the
        // Better-reading feature state (that state now gates
        // only the Kraken engine). The whole text goes through
        // Reflow.paragraphs, not block by block, because many
        // PDFs put a blank line between visual lines (one text
        // object per line) and block-by-block joining can never
        // rejoin those. The reflow parameter is kept only for
        // caller compatibility.
        List<String> paras = Reflow.paragraphs(text);
        if (paras.isEmpty() && !text.trim().isEmpty()) {
            paras.add(text.trim());
        }
        return paras;
    }

    static List<String> htmlToParagraphs(String html) {
        return htmlToParagraphs(html, true);
    }

    static List<String> htmlToParagraphs(String html,
            boolean reflow) {
        String s = html;
        s = Pattern.compile("(?is)<script.*?</script>|<style.*?</style>|<!--.*?-->")
            .matcher(s).replaceAll(" ");
        s = Pattern.compile("(?i)<br\\s*/?>").matcher(s).replaceAll("\n");
        s = Pattern.compile("(?i)</(p|div|h[1-6]|li|tr|blockquote|section|article)>")
            .matcher(s).replaceAll("\n\n");
        s = Pattern.compile("(?i)</t[dh]>").matcher(s).replaceAll(", ");
        s = stripTags(s);
        s = decodeEntities(s);
        // Whole text through Reflow.paragraphs, always (see
        // splitParagraphs): real </p> breaks end with sentence
        // punctuation and stay breaks; wrapped lines join.
        return Reflow.paragraphs(s);
    }

    static String stripTags(String s) {
        return Pattern.compile("<[^>]+>").matcher(s).replaceAll("");
    }

    static String decodeEntities(String s) {
        s = s.replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<")
             .replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'");
        Matcher m = Pattern.compile("&#(x[0-9a-fA-F]+|\\d+);").matcher(s);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String g = m.group(1);
            int code = g.startsWith("x") ? Integer.parseInt(g.substring(1), 16)
                                         : Integer.parseInt(g);
            m.appendReplacement(sb, Matcher.quoteReplacement(
                code > 0 && code < 0x110000
                    ? new String(Character.toChars(code)) : ""));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    // ---------------- RTF ----------------
    private static Doc parseRtf(byte[] data, boolean reflow) throws DocException {
        String s = new String(data, Charset.forName("windows-1252"));
        StringBuilder out = new StringBuilder();
        int depth = 0, skipDepth = -1;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '{') { depth++; continue; }
            if (c == '}') {
                if (skipDepth == depth) skipDepth = -1;
                depth--; continue;
            }
            if (c == '\\') {
                if (i + 1 >= s.length()) break;
                char n = s.charAt(i + 1);
                if (n == '\'' && i + 3 < s.length()) {
                    if (skipDepth < 0) {
                        try {
                            int b = Integer.parseInt(s.substring(i + 2, i + 4), 16);
                            out.append(new String(new byte[]{(byte) b}, "windows-1252"));
                        } catch (Exception ignored) {}
                    }
                    i += 3; continue;
                }
                if (!Character.isLetter(n)) {
                    if (skipDepth < 0 && (n == '\\' || n == '{' || n == '}')) out.append(n);
                    i++; continue;
                }
                int j = i + 1;
                while (j < s.length() && Character.isLetter(s.charAt(j))) j++;
                String word = s.substring(i + 1, j);
                int k = j;
                if (k < s.length() && s.charAt(k) == '-') k++;
                while (k < s.length() && Character.isDigit(s.charAt(k))) k++;
                String num = s.substring(j, k);
                if (k < s.length() && s.charAt(k) == ' ') k++;
                if (word.equals("fonttbl") || word.equals("colortbl")
                        || word.equals("stylesheet") || word.equals("info")
                        || word.equals("pict") || word.equals("object")) {
                    skipDepth = depth;
                } else if (skipDepth < 0) {
                    if (word.equals("par") || word.equals("sect")) out.append("\n\n");
                    else if (word.equals("line")) out.append('\n');
                    else if (word.equals("tab")) out.append('\t');
                    else if (word.equals("page")) out.append("\n\n");
                    else if (word.equals("u") && !num.isEmpty()) {
                        try {
                            int code = Integer.parseInt(num);
                            if (code < 0) code += 65536;
                            out.append((char) code);
                            // skip fallback char
                            if (k < s.length() && s.charAt(k) != '\\'
                                    && s.charAt(k) != '{' && s.charAt(k) != '}') k++;
                        } catch (Exception ignored) {}
                    }
                }
                i = k - 1; continue;
            }
            if (skipDepth < 0 && c != '\r' && c != '\n') out.append(c);
        }
        Doc doc = new Doc();
        doc.format = "RTF document";
        chunkParagraphs(doc, splitParagraphs(out.toString(), reflow), "");
        return finish(doc);
    }

    // ---------------- zip family: docx/xlsx/pptx/odt/ods/odp/epub ----------------
    private static boolean isZip(byte[] d) {
        return d.length > 4 && d[0] == 'P' && d[1] == 'K'
            && d[2] == 3 && d[3] == 4;
    }
    private static Map<String, byte[]> unzip(byte[] data) throws Exception {
        Map<String, byte[]> map = new HashMap<String, byte[]>();
        ZipInputStream zin = new ZipInputStream(new ByteArrayInputStream(data));
        ZipEntry e;
        byte[] buf = new byte[16384];
        while ((e = zin.getNextEntry()) != null) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            int n;
            while ((n = zin.read(buf)) > 0) bos.write(buf, 0, n);
            map.put(e.getName(), bos.toByteArray());
            if (map.size() > 4000) break;
        }
        zin.close();
        return map;
    }
    private static String xml(Map<String, byte[]> map, String name) {
        byte[] b = map.get(name);
        if (b == null) return null;
        String t = decodeText(b);
        return t == null ? new String(b, Charset.forName("UTF-8")) : t;
    }

    private static Doc parseZip(String name, String ext, String mime, byte[] data)
            throws Exception {
        Map<String, byte[]> map = unzip(data);
        if (map.containsKey("word/document.xml")) return parseDocx(map);
        if (map.containsKey("xl/workbook.xml")) return parseXlsx(map);
        if (hasPrefix(map, "ppt/slides/slide")) return parsePptx(map);
        if (map.containsKey("content.xml")
                && (map.containsKey("META-INF/manifest.xml")
                    || ext.startsWith("od"))) return parseOdf(map, ext);
        if (map.containsKey("META-INF/container.xml")) return parseEpub(map);
        if (ext.equals("docx") || ext.equals("xlsx") || ext.equals("pptx")
                || ext.startsWith("od") || ext.equals("epub")) {
            throw new DocException("This document could not be read. "
                + "It may be damaged.");
        }
        return null; // unknown zip: fall through to text sniffing
    }
    private static boolean hasPrefix(Map<String, byte[]> map, String prefix) {
        for (String k : map.keySet()) if (k.startsWith(prefix)) return true;
        return false;
    }

    /** Text of all <prefix:t> runs in an XML fragment, in order. */
    private static String runsText(String fragment, String tag) {
        StringBuilder sb = new StringBuilder();
        Matcher m = Pattern.compile("<" + tag + "(\\s[^>]*)?>(.*?)</" + tag + ">",
            Pattern.DOTALL).matcher(fragment);
        while (m.find()) sb.append(decodeEntities(stripTags(m.group(2))));
        return sb.toString();
    }

    private static Doc parseDocx(Map<String, byte[]> map) throws DocException {
        String xml = xml(map, "word/document.xml");
        Doc doc = new Doc();
        doc.format = "Word document";
        List<String> paras = new ArrayList<String>();
        List<List<String>> pageParas = new ArrayList<List<String>>();
        Matcher pm = Pattern.compile("<w:p(\\s[^>]*)?>(.*?)</w:p>|<w:p(\\s[^>]*)?/>",
            Pattern.DOTALL).matcher(xml);
        while (pm.find()) {
            String body = pm.group(2) == null ? "" : pm.group(2);
            boolean pageBreak = body.contains("w:type=\"page\"")
                || body.contains("lastRenderedPageBreak");
            String text = runsText(body.replaceAll("<w:tab[^>]*/>", " "), "w:t").trim();
            if (!text.isEmpty()) paras.add(text);
            if (pageBreak) {
                pageParas.add(paras);
                paras = new ArrayList<String>();
            }
        }
        pageParas.add(paras);
        if (pageParas.size() > 1) {
            for (List<String> pp : pageParas) {
                if (!pp.isEmpty()) chunkParagraphs(doc, pp, "");
            }
        } else {
            chunkParagraphs(doc, paras, "");
        }
        return finish(doc);
    }

    private static Doc parseXlsx(Map<String, byte[]> map) throws DocException {
        Doc doc = new Doc();
        doc.format = "Excel sheet";
        List<String> shared = new ArrayList<String>();
        String ss = xml(map, "xl/sharedStrings.xml");
        if (ss != null) {
            Matcher m = Pattern.compile("<si>(.*?)</si>", Pattern.DOTALL).matcher(ss);
            while (m.find()) shared.add(runsText(m.group(1), "t"));
        }
        // sheet name -> target file
        String wb = xml(map, "xl/workbook.xml");
        String rels = xml(map, "xl/_rels/workbook.xml.rels");
        Map<String, String> relMap = new HashMap<String, String>();
        if (rels != null) {
            Matcher m = Pattern.compile("Id=\"([^\"]+)\"[^>]*Target=\"([^\"]+)\"")
                .matcher(rels);
            while (m.find()) relMap.put(m.group(1), m.group(2));
        }
        List<String[]> sheets = new ArrayList<String[]>(); // name, path
        if (wb != null) {
            Matcher m = Pattern.compile("<sheet[^>]*name=\"([^\"]*)\"[^>]*r:id=\"([^\"]+)\"")
                .matcher(wb);
            while (m.find()) {
                String target = relMap.get(m.group(2));
                if (target != null) {
                    if (!target.startsWith("xl/")) target = "xl/" + target;
                    sheets.add(new String[]{decodeEntities(m.group(1)), target});
                }
            }
        }
        if (sheets.isEmpty()) {
            for (String k : map.keySet()) {
                if (k.matches("xl/worksheets/sheet\\d+\\.xml")) {
                    sheets.add(new String[]{"Sheet", k});
                }
            }
        }
        for (String[] sheet : sheets) {
            String sx = xml(map, sheet[1]);
            if (sx == null) continue;
            List<String> rows = new ArrayList<String>();
            Matcher rm = Pattern.compile("<row[^>]*>(.*?)</row>", Pattern.DOTALL)
                .matcher(sx);
            int rowNo = 0;
            while (rm.find()) {
                rowNo++;
                List<String> cells = new ArrayList<String>();
                Matcher cm = Pattern.compile("<c(\\s[^>]*)?>(.*?)</c>|<c(\\s[^>]*)?/>",
                    Pattern.DOTALL).matcher(rm.group(1));
                while (cm.find()) {
                    String attrs = cm.group(1) != null ? cm.group(1) : cm.group(3);
                    String body = cm.group(2) == null ? "" : cm.group(2);
                    String value = "";
                    if (attrs != null && attrs.contains("t=\"s\"")) {
                        Matcher vm = Pattern.compile("<v>(\\d+)</v>").matcher(body);
                        if (vm.find()) {
                            int idx = Integer.parseInt(vm.group(1));
                            if (idx >= 0 && idx < shared.size()) value = shared.get(idx);
                        }
                    } else if (attrs != null && attrs.contains("t=\"inlineStr\"")) {
                        value = runsText(body, "t");
                    } else {
                        Matcher vm = Pattern.compile("<v>(.*?)</v>", Pattern.DOTALL)
                            .matcher(body);
                        if (vm.find()) value = decodeEntities(vm.group(1)).trim();
                    }
                    cells.add(value.trim());
                }
                while (!cells.isEmpty() && cells.get(cells.size() - 1).isEmpty()) {
                    cells.remove(cells.size() - 1);
                }
                if (!cells.isEmpty()) {
                    StringBuilder sb = new StringBuilder("Row ").append(rowNo).append(": ");
                    for (int i = 0; i < cells.size(); i++) {
                        if (i > 0) sb.append(", ");
                        sb.append(cells.get(i).isEmpty() ? "blank" : cells.get(i));
                    }
                    rows.add(sb.toString());
                }
            }
            if (rows.isEmpty()) rows.add("This sheet is empty.");
            chunkLines(doc, rows, "Sheet: " + sheet[0]);
        }
        return finish(doc);
    }

    private static Doc parsePptx(Map<String, byte[]> map) throws DocException {
        Doc doc = new Doc();
        doc.format = "PowerPoint presentation";
        List<String> slides = new ArrayList<String>();
        for (String k : map.keySet()) {
            if (k.matches("ppt/slides/slide\\d+\\.xml")) slides.add(k);
        }
        java.util.Collections.sort(slides, new java.util.Comparator<String>() {
            public int compare(String a, String b) {
                return slideNo(a) - slideNo(b);
            }
        });
        int n = 0;
        for (String k : slides) {
            n++;
            String sx = xml(map, k);
            List<String> paras = new ArrayList<String>();
            Matcher pm = Pattern.compile("<a:p>(.*?)</a:p>", Pattern.DOTALL).matcher(sx);
            while (pm.find()) {
                String t = runsText(pm.group(1), "a:t").trim();
                if (!t.isEmpty()) paras.add(t);
            }
            if (paras.isEmpty()) paras.add("This slide has no text.");
            doc.pages.add(new Page("Slide " + n, paras));
        }
        return finish(doc);
    }
    private static int slideNo(String path) {
        Matcher m = Pattern.compile("(\\d+)\\.xml$").matcher(path);
        return m.find() ? Integer.parseInt(m.group(1)) : 0;
    }

    private static Doc parseOdf(Map<String, byte[]> map, String ext) throws DocException {
        String xml = xml(map, "content.xml");
        Doc doc = new Doc();
        doc.format = ext.equals("ods") ? "Excel sheet (OpenDocument)"
            : ext.equals("odp") ? "Presentation (OpenDocument)"
            : "Document (OpenDocument)";
        // Tables (ods): rows of cells.
        if (xml.contains("<table:table")) {
            Matcher tm = Pattern.compile(
                "<table:table[^>]*table:name=\"([^\"]*)\"[^>]*>(.*?)</table:table>",
                Pattern.DOTALL).matcher(xml);
            boolean any = false;
            while (tm.find()) {
                any = true;
                List<String> rows = new ArrayList<String>();
                Matcher rm = Pattern.compile("<table:table-row[^>]*>(.*?)</table:table-row>",
                    Pattern.DOTALL).matcher(tm.group(2));
                int rowNo = 0;
                while (rm.find()) {
                    rowNo++;
                    List<String> cells = new ArrayList<String>();
                    Matcher cm = Pattern.compile(
                        "<table:table-cell[^>]*>(.*?)</table:table-cell>",
                        Pattern.DOTALL).matcher(rm.group(1));
                    while (cm.find()) {
                        cells.add(odfText(cm.group(1)).trim());
                    }
                    while (!cells.isEmpty() && cells.get(cells.size() - 1).isEmpty()) {
                        cells.remove(cells.size() - 1);
                    }
                    if (!cells.isEmpty()) {
                        StringBuilder sb = new StringBuilder("Row ").append(rowNo).append(": ");
                        for (int i = 0; i < cells.size(); i++) {
                            if (i > 0) sb.append(", ");
                            sb.append(cells.get(i).isEmpty() ? "blank" : cells.get(i));
                        }
                        rows.add(sb.toString());
                    }
                }
                if (!rows.isEmpty()) {
                    chunkLines(doc, rows, "Sheet: " + decodeEntities(tm.group(1)));
                }
            }
            if (any && !doc.pages.isEmpty()) return finish(doc);
        }
        List<String> paras = new ArrayList<String>();
        Matcher pm = Pattern.compile("<text:[ph][^>]*>(.*?)</text:[ph]>",
            Pattern.DOTALL).matcher(xml);
        while (pm.find()) {
            String t = odfText(pm.group(1)).trim();
            if (!t.isEmpty()) paras.add(t);
        }
        chunkParagraphs(doc, paras, "");
        return finish(doc);
    }
    private static String odfText(String fragment) {
        String s = fragment.replaceAll("<text:s[^>]*/>", " ")
            .replaceAll("<text:tab[^>]*/>", " ")
            .replaceAll("<text:line-break[^>]*/>", "\n");
        return decodeEntities(stripTags(s));
    }

    private static Doc parseEpub(Map<String, byte[]> map) throws DocException {
        Doc doc = new Doc();
        doc.format = "Book (EPUB)";
        String container = xml(map, "META-INF/container.xml");
        String opfPath = null;
        if (container != null) {
            Matcher m = Pattern.compile("full-path=\"([^\"]+)\"").matcher(container);
            if (m.find()) opfPath = m.group(1);
        }
        List<String> chapters = new ArrayList<String>();
        if (opfPath != null && map.containsKey(opfPath)) {
            String opf = xml(map, opfPath);
            String base = opfPath.contains("/")
                ? opfPath.substring(0, opfPath.lastIndexOf('/') + 1) : "";
            Map<String, String> items = new HashMap<String, String>();
            Matcher im = Pattern.compile("<item\\s[^>]*>").matcher(opf);
            while (im.find()) {
                String tag = im.group();
                Matcher idm = Pattern.compile("id=\"([^\"]+)\"").matcher(tag);
                Matcher hrm = Pattern.compile("href=\"([^\"]+)\"").matcher(tag);
                if (idm.find() && hrm.find()) items.put(idm.group(1), hrm.group(1));
            }
            Matcher sm = Pattern.compile("<itemref\\s[^>]*idref=\"([^\"]+)\"").matcher(opf);
            while (sm.find()) {
                String href = items.get(sm.group(1));
                if (href != null) chapters.add(base + href);
            }
        }
        if (chapters.isEmpty()) {
            for (String k : map.keySet()) {
                if (k.endsWith(".xhtml") || k.endsWith(".html") || k.endsWith(".htm")) {
                    chapters.add(k);
                }
            }
            java.util.Collections.sort(chapters);
        }
        int n = 0;
        for (String ch : chapters) {
            byte[] b = map.get(ch);
            if (b == null) continue;
            String text = decodeText(b);
            if (text == null) continue;
            List<String> paras = htmlToParagraphs(text);
            if (paras.isEmpty()) continue;
            n++;
            chunkParagraphs(doc, paras, "Chapter " + n);
        }
        return finish(doc);
    }

    // ---------------- legacy doc/xls/ppt: printable-string extraction ----------------
    private static Doc parseLegacy(byte[] data, String format) throws DocException {
        List<String> paras = new ArrayList<String>();
        // UTF-16LE runs
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i + 1 < data.length; i += 2) {
            int lo = data[i] & 0xFF, hi = data[i + 1] & 0xFF;
            char c = (char) (lo | (hi << 8));
            if (isReadable(c)) cur.append(c);
            else {
                if (cur.length() >= 4) paras.add(cur.toString().trim());
                cur.setLength(0);
            }
        }
        if (cur.length() >= 4) paras.add(cur.toString().trim());
        if (paras.size() < 3) {
            paras.clear();
            cur.setLength(0);
            for (byte value : data) {
                int b = value & 0xFF;
                if (b >= 0x20 && b < 0x7F || b == '\n' || b == '\t') cur.append((char) b);
                else {
                    if (cur.length() >= 4) paras.add(cur.toString().trim());
                    cur.setLength(0);
                }
            }
            if (cur.length() >= 4) paras.add(cur.toString().trim());
        }
        List<String> clean = new ArrayList<String>();
        for (String p : paras) {
            String t = p.replaceAll("\\s+", " ").trim();
            if (t.length() >= 4 && !t.matches("^[\\W_]+$")) clean.add(t);
        }
        if (clean.isEmpty()) {
            throw new DocException("No readable text could be taken out of this "
                + "old-format file. If possible, save it again as a newer format, "
                + "for example .docx or PDF, and open that.");
        }
        Doc doc = new Doc();
        doc.format = format;
        doc.note = "This is an old format, so the text below is taken out "
            + "as best as possible. Some words or order may not be perfect.";
        chunkParagraphs(doc, clean, "");
        return finish(doc);
    }
    private static boolean isReadable(char c) {
        if (c == '\n' || c == '\t' || c == '\r') return true;
        if (c < 0x20) return false;
        Character.UnicodeBlock b = Character.UnicodeBlock.of(c);
        return b != null && b != Character.UnicodeBlock.SPECIALS
            && !Character.isISOControl(c);
    }

    // ---------------- PDF ----------------
    private static Doc parsePdf(byte[] data, boolean reflow) throws DocException {
        String raw = new String(data, Charset.forName("ISO-8859-1"));
        // Map object number -> decoded stream text (content streams).
        Map<Integer, String> streams = new HashMap<Integer, String>();
        Matcher om = Pattern.compile("(\\d+)\\s+\\d+\\s+obj\\b(.*?)endobj",
            Pattern.DOTALL).matcher(raw);
        Map<Integer, String> objects = new HashMap<Integer, String>();
        while (om.find()) {
            int num = Integer.parseInt(om.group(1));
            String body = om.group(2);
            objects.put(num, body);
            int sIdx = body.indexOf("stream");
            if (sIdx >= 0) {
                int start = sIdx + 6;
                if (start < body.length() && body.charAt(start) == '\r') start++;
                if (start < body.length() && body.charAt(start) == '\n') start++;
                int end = body.lastIndexOf("endstream");
                if (end > start) {
                    String dict = body.substring(0, sIdx);
                    byte[] streamBytes = body.substring(start, end)
                        .getBytes(Charset.forName("ISO-8859-1"));
                    byte[] decoded = dict.contains("FlateDecode")
                        ? inflate(streamBytes) : streamBytes;
                    if (decoded != null) {
                        streams.put(num, new String(decoded,
                            Charset.forName("ISO-8859-1")));
                    }
                }
            }
        }
        // Pages in document order: /Type /Page objects (not /Pages).
        List<Integer> pageObjs = new ArrayList<Integer>();
        for (Map.Entry<Integer, String> e : objects.entrySet()) {
            String b = e.getValue();
            if (Pattern.compile("/Type\\s*/Page(?![a-zA-Z])").matcher(b).find()) {
                pageObjs.add(e.getKey());
            }
        }
        java.util.Collections.sort(pageObjs);
        Doc doc = new Doc();
        doc.format = "PDF document";
        doc.isPdf = true;
        if (!pageObjs.isEmpty()) {
            for (int pageObj : pageObjs) {
                String body = objects.get(pageObj);
                List<Integer> contents = new ArrayList<Integer>();
                Matcher cm = Pattern.compile("/Contents\\s+(\\d+)\\s+\\d+\\s+R")
                    .matcher(body);
                while (cm.find()) contents.add(Integer.parseInt(cm.group(1)));
                Matcher am = Pattern.compile("/Contents\\s*\\[([^\\]]+)\\]").matcher(body);
                if (am.find()) {
                    Matcher rm = Pattern.compile("(\\d+)\\s+\\d+\\s+R").matcher(am.group(1));
                    while (rm.find()) contents.add(Integer.parseInt(rm.group(1)));
                }
                StringBuilder text = new StringBuilder();
                for (int c : contents) {
                    String s = streams.get(c);
                    if (s != null) text.append(pdfText(s)).append('\n');
                }
                List<String> paras = splitParagraphs(text.toString(), reflow);
                if (paras.isEmpty() || looksGarbled(text.toString())) {
                    // Scanned picture page, or a broken text layer
                    // (glyph codes shown as $ and symbols): OCR this
                    // page instead of showing gibberish.
                    doc.ocrPages.add(doc.pages.size());
                    paras = new ArrayList<String>();
                    paras.add("Reading this page with OCR, please wait.");
                }
                doc.pages.add(new Page("", paras));
            }
        } else {
            // Fallback: every content stream that shows text.
            StringBuilder all = new StringBuilder();
            for (String s : streams.values()) {
                if (s.contains("Tj") || s.contains("TJ")) {
                    all.append(pdfText(s)).append("\n\n");
                }
            }
            if (looksGarbled(all.toString())
                    || splitParagraphs(all.toString()).isEmpty()) {
                // No usable text layer at all: OCR every page.
                // -1 means "all pages" (reader asks PdfRenderer).
                doc.ocrPages.add(-1);
                List<String> paras = new ArrayList<String>();
                paras.add("Reading this document with OCR, please wait.");
                doc.pages.add(new Page("", paras));
            } else {
                chunkParagraphs(doc, splitParagraphs(all.toString(), reflow), "");
            }
        }
        return doc;
    }

    /**
     * True when extracted PDF text looks like broken glyph codes
     * rather than real words: many symbols/dollar signs, control or
     * private-use characters, or almost no letters in a long text.
     * Such pages go to OCR instead of being shown as gibberish.
     */
    static boolean looksGarbled(String text) {
        if (text == null) return true;
        String t = text.trim();
        if (t.length() < 20) return t.length() == 0;
        int letters = 0, symbols = 0, weird = 0, spaces = 0;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (Character.isLetter(c)) letters++;
            else if (c == ' ' || c == '\n' || c == '\t') spaces++;
            else if (c < 32 || (c >= 0xE000 && c <= 0xF8FF)
                    || c == 0xFFFD) weird++;
            else if ("$#@\\^~`|<>={}[]".indexOf(c) >= 0) symbols++;
        }
        int n = t.length();
        if (weird > n / 50) return true;
        if (symbols > n / 12) return true;
        if (letters < n / 3) return true;
        // Real text has spaces between words.
        if (n > 200 && spaces < n / 60) return true;
        return false;
    }

    private static byte[] inflate(byte[] data) {
        for (boolean nowrap : new boolean[]{false, true}) {
            try {
                Inflater inf = new Inflater(nowrap);
                inf.setInput(data);
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                while (!inf.finished()) {
                    int n = inf.inflate(buf);
                    if (n == 0) break;
                    bos.write(buf, 0, n);
                }
                inf.end();
                if (bos.size() > 0) return bos.toByteArray();
            } catch (Exception ignored) {}
        }
        return null;
    }

    /** Extract shown text from a PDF content stream. */
    static String pdfText(String content) {
        StringBuilder out = new StringBuilder();
        int i = 0, n = content.length();
        String lastString = null;
        List<String> arrayStrings = new ArrayList<String>();
        boolean inArray = false;
        while (i < n) {
            char c = content.charAt(i);
            if (c == '(') {
                StringBuilder sb = new StringBuilder();
                i++;
                int depth = 1;
                while (i < n && depth > 0) {
                    char ch = content.charAt(i);
                    if (ch == '\\' && i + 1 < n) {
                        char esc = content.charAt(i + 1);
                        if (esc == 'n') { sb.append('\n'); i += 2; }
                        else if (esc == 'r') { i += 2; }
                        else if (esc == 't') { sb.append('\t'); i += 2; }
                        else if (esc == '(' || esc == ')' || esc == '\\') {
                            sb.append(esc); i += 2;
                        } else if (esc >= '0' && esc <= '7') {
                            int val = 0, count = 0;
                            i++;
                            while (count < 3 && i < n
                                    && content.charAt(i) >= '0'
                                    && content.charAt(i) <= '7') {
                                val = val * 8 + (content.charAt(i) - '0');
                                i++; count++;
                            }
                            sb.append((char) val);
                        } else { sb.append(esc); i += 2; }
                    } else if (ch == '(') { depth++; sb.append(ch); i++; }
                    else if (ch == ')') {
                        depth--;
                        if (depth > 0) sb.append(ch);
                        i++;
                    } else { sb.append(ch); i++; }
                }
                lastString = pdfStringDecode(sb.toString());
                if (inArray) arrayStrings.add(lastString);
                continue;
            }
            if (c == '<' && i + 1 < n && content.charAt(i + 1) != '<') {
                int end = content.indexOf('>', i);
                if (end > i) {
                    String hex = content.substring(i + 1, end).replaceAll("\\s", "");
                    if (hex.matches("[0-9a-fA-F]+")) {
                        lastString = pdfHexDecode(hex);
                        if (inArray) arrayStrings.add(lastString);
                        i = end + 1;
                        continue;
                    }
                }
            }
            if (c == '[') { inArray = true; arrayStrings.clear(); i++; continue; }
            if (c == ']') { inArray = false; i++; continue; }
            if (Character.isLetter(c) || c == '\'' || c == '"') {
                int j = i;
                while (j < n && (Character.isLetter(content.charAt(j))
                        || content.charAt(j) == '\'' || content.charAt(j) == '"'
                        || content.charAt(j) == '*')) j++;
                String op = content.substring(i, j);
                if (op.equals("Tj") || op.equals("'") || op.equals("\"")) {
                    if (lastString != null) {
                        if (!op.equals("Tj")) out.append('\n');
                        out.append(lastString);
                    }
                    lastString = null;
                } else if (op.equals("TJ")) {
                    for (String s : arrayStrings) out.append(s);
                    arrayStrings.clear();
                    lastString = null;
                } else if (op.equals("Td") || op.equals("TD") || op.equals("T*")) {
                    out.append('\n');
                } else if (op.equals("ET")) {
                    out.append("\n\n");
                }
                i = j;
                continue;
            }
            i++;
        }
        return out.toString();
    }
    private static String pdfStringDecode(String s) {
        // UTF-16BE with BOM inside literal string.
        if (s.length() >= 2 && s.charAt(0) == 0xFE && s.charAt(1) == 0xFF) {
            try {
                return new String(s.getBytes("ISO-8859-1"), "UTF-16BE")
                    .replace("\uFEFF", "");
            } catch (Exception ignored) {}
        }
        return s;
    }
    private static String pdfHexDecode(String hex) {
        if (hex.length() % 2 == 1) hex += "0";
        byte[] bytes = new byte[hex.length() / 2];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        }
        try {
            if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFE
                    && (bytes[1] & 0xFF) == 0xFF) {
                return new String(bytes, "UTF-16BE").replace("\uFEFF", "");
            }
            // CID fonts often use 2-byte codes; if high bytes are zero,
            // treat low bytes as characters.
            boolean twoByte = bytes.length >= 4;
            for (int i = 0; i + 1 < bytes.length; i += 2) {
                if (bytes[i] != 0) { twoByte = false; break; }
            }
            if (twoByte) {
                StringBuilder sb = new StringBuilder();
                for (int i = 1; i < bytes.length; i += 2) sb.append((char) bytes[i]);
                return sb.toString();
            }
            return new String(bytes, "ISO-8859-1");
        } catch (Exception e) {
            return "";
        }
    }

    // ---------------- paging helpers ----------------
    static void chunkParagraphs(Doc doc, List<String> paras, String title) {
        List<String> current = new ArrayList<String>();
        int chars = 0;
        for (String p : paras) {
            String t = p.trim();
            if (t.isEmpty()) continue;
            // Very long paragraph: split into sentence-ish pieces.
            while (t.length() > PAGE_CHARS) {
                int cut = t.lastIndexOf(". ", PAGE_CHARS);
                if (cut < PAGE_CHARS / 3) cut = t.lastIndexOf(' ', PAGE_CHARS);
                if (cut < 100) cut = PAGE_CHARS;
                if (!current.isEmpty()) {
                    doc.pages.add(new Page(title, current));
                    current = new ArrayList<String>(); chars = 0;
                }
                doc.pages.add(new Page(title,
                    new ArrayList<String>(java.util.Collections.singletonList(
                        t.substring(0, cut + 1).trim()))));
                t = t.substring(cut + 1).trim();
            }
            if (chars + t.length() > PAGE_CHARS && !current.isEmpty()) {
                doc.pages.add(new Page(title, current));
                current = new ArrayList<String>(); chars = 0;
            }
            current.add(t);
            chars += t.length();
        }
        if (!current.isEmpty()) doc.pages.add(new Page(title, current));
    }
    static void chunkLines(Doc doc, List<String> lines, String title) {
        for (int i = 0; i < lines.size(); i += PAGE_LINES) {
            doc.pages.add(new Page(title, new ArrayList<String>(
                lines.subList(i, Math.min(lines.size(), i + PAGE_LINES)))));
        }
    }
    private static boolean allBlank(Doc doc) {
        for (Page p : doc.pages) {
            for (String para : p.paragraphs) if (!para.trim().isEmpty()) return false;
        }
        return true;
    }
    private static Doc finish(Doc doc) throws DocException {
        if (doc.pages.isEmpty() || allBlank(doc)) {
            throw new DocException("No readable text was found in this document.");
        }
        return doc;
    }

    static String extension(String name) {
        if (name == null) return "";
        String n = name.trim().toLowerCase();
        int q = n.indexOf('?');
        if (q >= 0) n = n.substring(0, q);
        int dot = n.lastIndexOf('.');
        if (dot < 0 || dot == n.length() - 1) return "";
        String ext = n.substring(dot + 1);
        return ext.matches("[a-z0-9]{1,10}") ? ext : "";
    }
    private static boolean startsWith(byte[] data, String prefix) {
        if (data.length < prefix.length()) return false;
        for (int i = 0; i < prefix.length(); i++) {
            if (data[i] != (byte) prefix.charAt(i)) return false;
        }
        return true;
    }

    /** Parse any page numbers the user writes, e.g. "5, 7, 13" (example only). */
    public static List<Integer> parsePageSelection(String input, int totalPages)
            throws DocException {
        List<Integer> out = new ArrayList<Integer>();
        if (input == null || input.trim().isEmpty()) {
            throw new DocException("Write any page numbers first, for example 5, 7, 13. "
                + "This is only an example; you can write any pages from this document.");
        }
        String cleaned = input.replace("،", ",").replace(";", ",")
            .replace("–", "-").replace("—", "-");
        for (String part : cleaned.split(",")) {
            String p = part.trim();
            if (p.isEmpty()) continue;
            if (p.contains("-")) {
                String[] ab = p.split("-", 2);
                int a = pageNumber(ab[0].trim(), totalPages);
                int b = pageNumber(ab[1].trim(), totalPages);
                int step = a <= b ? 1 : -1;
                for (int n = a; ; n += step) {
                    if (!out.contains(n)) out.add(n);
                    if (n == b) break;
                }
            } else {
                int n = pageNumber(p, totalPages);
                if (!out.contains(n)) out.add(n);
            }
        }
        if (out.isEmpty()) {
            throw new DocException("Write any page numbers first, for example 5, 7, 13. "
                + "This is only an example; you can write any pages from this document.");
        }
        return out;
    }
    private static int pageNumber(String s, int totalPages) throws DocException {
        int n;
        try {
            n = Integer.parseInt(s);
        } catch (Exception e) {
            throw new DocException("\"" + s + "\" is not a page number. "
                + "Write any page numbers, for example 5, 7, 13. "
                + "This is only an example; you can write any pages from this document.");
        }
        if (n < 1 || n > totalPages) {
            throw new DocException("Page " + n + " is not in this document. "
                + "It has total " + totalPages + " pages.");
        }
        return n;
    }
}
