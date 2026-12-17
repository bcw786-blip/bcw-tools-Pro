package __PACKAGE__;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.pdf.PdfDocument;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Real on-device note export for Notepad. No library and no network:
 * TXT / RTF / HTML / Markdown / CSV are plain text, PDF is drawn with
 * android.graphics.pdf.PdfDocument, and Word (.docx), Excel (.xlsx)
 * and PowerPoint (.pptx) are the standard Office Open XML zip packages
 * written directly with java.util.zip. The note title is included in
 * every format. Light Markdown typed in Notepad (# heading, - bullet,
 * > quote, **bold**, --- line) is honoured in the rich formats.
 * Excel/CSV: one note line is one row; tab-separated parts of a line
 * become separate columns (commas stay inside the text, so ordinary
 * sentences are never split by accident).
 */
public final class NoteExport {
    private NoteExport() {}

    public static final class Result {
        public final byte[] bytes;
        public final String mime;
        public final String ext;
        Result(byte[] bytes, String mime, String ext) {
            this.bytes = bytes;
            this.mime = mime;
            this.ext = ext;
        }
    }

    /** format: txt, pdf, docx, xlsx, pptx, rtf, html, md, csv. */
    public static Result export(String format, String title, String body)
            throws Exception {
        String t = title == null ? "" : title.trim();
        if (t.isEmpty()) t = "Untitled";
        String b = body == null ? "" : body.replace("\r\n", "\n").replace('\r', '\n');
        if ("pdf".equals(format)) {
            return new Result(pdf(t, b), "application/pdf", "pdf");
        }
        if ("docx".equals(format)) {
            return new Result(docx(t, b),
                "application/vnd.openxmlformats-officedocument"
                    + ".wordprocessingml.document", "docx");
        }
        if ("xlsx".equals(format)) {
            return new Result(xlsx(t, b),
                "application/vnd.openxmlformats-officedocument"
                    + ".spreadsheetml.sheet", "xlsx");
        }
        if ("pptx".equals(format)) {
            return new Result(pptx(t, b),
                "application/vnd.openxmlformats-officedocument"
                    + ".presentationml.presentation", "pptx");
        }
        if ("rtf".equals(format)) {
            return new Result(rtf(t, b).getBytes(StandardCharsets.UTF_8),
                "application/rtf", "rtf");
        }
        if ("html".equals(format)) {
            return new Result(html(t, b).getBytes(StandardCharsets.UTF_8),
                "text/html", "html");
        }
        if ("md".equals(format)) {
            return new Result(("# " + t + "\n\n" + b + "\n")
                .getBytes(StandardCharsets.UTF_8), "text/markdown", "md");
        }
        if ("csv".equals(format)) {
            return new Result(csv(t, b).getBytes(StandardCharsets.UTF_8),
                "text/csv", "csv");
        }
        // txt (default)
        return new Result((t + "\n\n" + b + "\n")
            .getBytes(StandardCharsets.UTF_8), "text/plain", "txt");
    }

    // ================= shared line helpers =================

    private static String[] lines(String body) {
        return body.split("\n", -1);
    }

    private static boolean isHeading(String line) {
        String s = line.trim();
        return s.startsWith("# ") || s.startsWith("## ")
            || s.startsWith("### ") || s.equals("#");
    }

    private static int headingLevel(String line) {
        String s = line.trim();
        if (s.startsWith("###")) return 3;
        if (s.startsWith("##")) return 2;
        return 1;
    }

    private static String headingText(String line) {
        return line.trim().replaceFirst("^#{1,3}\\s*", "");
    }

    private static boolean isBullet(String line) {
        String s = line.trim();
        return s.startsWith("- ") || s.startsWith("* ")
            || s.startsWith("\u2022 ");
    }

    private static String bulletText(String line) {
        return line.trim().substring(2).trim();
    }

    private static boolean isQuote(String line) {
        return line.trim().startsWith("> ");
    }

    private static boolean isRule(String line) {
        String s = line.trim();
        return s.equals("---") || s.equals("***") || s.equals("___");
    }

    /** Plain text of a line: Markdown markers removed, words kept. */
    private static String plain(String line) {
        if (isHeading(line)) return stripBold(headingText(line));
        if (isBullet(line)) return stripBold(bulletText(line));
        if (isQuote(line)) return stripBold(line.trim().substring(2).trim());
        return stripBold(line);
    }

    private static String stripBold(String s) {
        return s.replace("**", "");
    }

    /** Segments of **bold** parsing: each entry {text, "1" bold / "0"}. */
    private static List<String[]> segments(String s) {
        List<String[]> out = new ArrayList<String[]>();
        boolean bold = false;
        int i = 0;
        while (i < s.length()) {
            int j = s.indexOf("**", i);
            if (j < 0) {
                out.add(new String[]{s.substring(i), bold ? "1" : "0"});
                break;
            }
            if (j > i) out.add(new String[]{s.substring(i, j), bold ? "1" : "0"});
            bold = !bold;
            i = j + 2;
        }
        if (out.isEmpty()) out.add(new String[]{"", "0"});
        return out;
    }

    private static String xml(String s) {
        StringBuilder out = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '&') out.append("&amp;");
            else if (c == '<') out.append("&lt;");
            else if (c == '>') out.append("&gt;");
            else if (c == '"') out.append("&quot;");
            else if (c == '\'') out.append("&apos;");
            else if (c == '\t' || c == '\n' || c >= 0x20) out.append(c);
            // other control characters are not valid XML: dropped
        }
        return out.toString();
    }

    private static byte[] zip(Map<String, String> parts) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        ZipOutputStream z = new ZipOutputStream(bos);
        for (Map.Entry<String, String> e : parts.entrySet()) {
            z.putNextEntry(new ZipEntry(e.getKey()));
            z.write(e.getValue().getBytes(StandardCharsets.UTF_8));
            z.closeEntry();
        }
        z.close();
        return bos.toByteArray();
    }

    private static final String XML_DECL =
        "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n";

    // ================= Word (.docx) =================

    private static byte[] docx(String title, String body) throws Exception {
        StringBuilder doc = new StringBuilder();
        doc.append(XML_DECL);
        doc.append("<w:document xmlns:w=\"http://schemas.openxmlformats.org"
            + "/wordprocessingml/2006/main\"><w:body>");
        doc.append(paragraph(title, "Title", true, 0));
        for (String line : lines(body)) {
            if (isRule(line)) {
                doc.append("<w:p><w:pPr><w:pBdr><w:bottom w:val=\"single\""
                    + " w:sz=\"8\" w:space=\"1\" w:color=\"999999\"/>"
                    + "</w:pBdr></w:pPr></w:p>");
            } else if (isHeading(line)) {
                doc.append(paragraph(headingText(line),
                    headingLevel(line) <= 1 ? "Heading1" : "Heading2",
                    true, 0));
            } else if (isBullet(line)) {
                doc.append(paragraph("\u2022  " + bulletText(line),
                    null, false, 360));
            } else if (isQuote(line)) {
                doc.append(paragraph(line.trim().substring(2).trim(),
                    null, false, 720));
            } else {
                doc.append(paragraph(line, null, false, 0));
            }
        }
        doc.append("<w:sectPr><w:pgSz w:w=\"11906\" w:h=\"16838\"/>"
            + "<w:pgMar w:top=\"1134\" w:bottom=\"1134\" w:left=\"1134\""
            + " w:right=\"1134\"/></w:sectPr>");
        doc.append("</w:body></w:document>");

        String styles = XML_DECL
            + "<w:styles xmlns:w=\"http://schemas.openxmlformats.org"
            + "/wordprocessingml/2006/main\">"
            + "<w:docDefaults><w:rPrDefault><w:rPr>"
            + "<w:rFonts w:ascii=\"Calibri\" w:hAnsi=\"Calibri\"/>"
            + "<w:sz w:val=\"24\"/></w:rPr></w:rPrDefault></w:docDefaults>"
            + style("Normal", "Normal", 24, false, 0)
            + style("Title", "Title", 52, true, 240)
            + style("Heading1", "heading 1", 36, true, 240)
            + style("Heading2", "heading 2", 30, true, 200)
            + "</w:styles>";

        Map<String, String> parts = new LinkedHashMap<String, String>();
        parts.put("[Content_Types].xml", XML_DECL
            + "<Types xmlns=\"http://schemas.openxmlformats.org/package"
            + "/2006/content-types\">"
            + "<Default Extension=\"rels\" ContentType=\"application/vnd"
            + ".openxmlformats-package.relationships+xml\"/>"
            + "<Default Extension=\"xml\" ContentType=\"application/xml\"/>"
            + "<Override PartName=\"/word/document.xml\" ContentType="
            + "\"application/vnd.openxmlformats-officedocument"
            + ".wordprocessingml.document.main+xml\"/>"
            + "<Override PartName=\"/word/styles.xml\" ContentType="
            + "\"application/vnd.openxmlformats-officedocument"
            + ".wordprocessingml.styles+xml\"/></Types>");
        parts.put("_rels/.rels", XML_DECL
            + "<Relationships xmlns=\"http://schemas.openxmlformats.org"
            + "/package/2006/relationships\">"
            + "<Relationship Id=\"rId1\" Type=\"http://schemas"
            + ".openxmlformats.org/officeDocument/2006/relationships"
            + "/officeDocument\" Target=\"word/document.xml\"/>"
            + "</Relationships>");
        parts.put("word/_rels/document.xml.rels", XML_DECL
            + "<Relationships xmlns=\"http://schemas.openxmlformats.org"
            + "/package/2006/relationships\">"
            + "<Relationship Id=\"rId1\" Type=\"http://schemas"
            + ".openxmlformats.org/officeDocument/2006/relationships"
            + "/styles\" Target=\"styles.xml\"/></Relationships>");
        parts.put("word/document.xml", doc.toString());
        parts.put("word/styles.xml", styles);
        return zip(parts);
    }

    private static String style(String id, String name, int halfPoints,
                                boolean bold, int spaceAfter) {
        return "<w:style w:type=\"paragraph\" w:styleId=\"" + id + "\">"
            + "<w:name w:val=\"" + name + "\"/>"
            + (spaceAfter > 0
                ? "<w:pPr><w:spacing w:after=\"" + spaceAfter + "\"/></w:pPr>"
                : "")
            + "<w:rPr>" + (bold ? "<w:b/>" : "")
            + "<w:sz w:val=\"" + halfPoints + "\"/></w:rPr></w:style>";
    }

    private static String paragraph(String text, String styleId,
                                    boolean forceBold, int indentTwips) {
        StringBuilder p = new StringBuilder("<w:p>");
        if (styleId != null || indentTwips > 0) {
            p.append("<w:pPr>");
            if (styleId != null) {
                p.append("<w:pStyle w:val=\"").append(styleId).append("\"/>");
            }
            if (indentTwips > 0) {
                p.append("<w:ind w:left=\"").append(indentTwips).append("\"/>");
            }
            p.append("</w:pPr>");
        }
        for (String[] seg : segments(text)) {
            if (seg[0].isEmpty()) continue;
            boolean bold = forceBold || "1".equals(seg[1]);
            p.append("<w:r>");
            if (bold) p.append("<w:rPr><w:b/></w:rPr>");
            p.append("<w:t xml:space=\"preserve\">")
                .append(xml(seg[0])).append("</w:t></w:r>");
        }
        p.append("</w:p>");
        return p.toString();
    }

    // ================= Excel (.xlsx) =================

    private static String colName(int col) {
        StringBuilder s = new StringBuilder();
        int c = col;
        do {
            s.insert(0, (char) ('A' + (c % 26)));
            c = c / 26 - 1;
        } while (c >= 0);
        return s.toString();
    }

    private static byte[] xlsx(String title, String body) throws Exception {
        StringBuilder sheet = new StringBuilder();
        sheet.append(XML_DECL);
        sheet.append("<worksheet xmlns=\"http://schemas.openxmlformats.org"
            + "/spreadsheetml/2006/main\">"
            + "<sheetViews><sheetView workbookViewId=\"0\"/></sheetViews>"
            + "<cols><col min=\"1\" max=\"1\" width=\"80\" customWidth=\"1\"/>"
            + "<col min=\"2\" max=\"26\" width=\"24\" customWidth=\"1\"/>"
            + "</cols><sheetData>");
        int row = 1;
        sheet.append(sheetRow(row++, new String[]{title}, true));
        sheet.append(sheetRow(row++, new String[]{""}, false));
        for (String line : lines(body)) {
            String[] cells = plain(line).split("\t", -1);
            sheet.append(sheetRow(row++, cells, false));
        }
        sheet.append("</sheetData></worksheet>");

        String styles = XML_DECL
            + "<styleSheet xmlns=\"http://schemas.openxmlformats.org"
            + "/spreadsheetml/2006/main\">"
            + "<fonts count=\"2\">"
            + "<font><sz val=\"12\"/><name val=\"Calibri\"/></font>"
            + "<font><b/><sz val=\"16\"/><name val=\"Calibri\"/></font>"
            + "</fonts>"
            + "<fills count=\"2\"><fill><patternFill patternType=\"none\"/>"
            + "</fill><fill><patternFill patternType=\"gray125\"/></fill>"
            + "</fills>"
            + "<borders count=\"1\"><border/></borders>"
            + "<cellStyleXfs count=\"1\"><xf numFmtId=\"0\" fontId=\"0\""
            + " fillId=\"0\" borderId=\"0\"/></cellStyleXfs>"
            + "<cellXfs count=\"2\">"
            + "<xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\""
            + " xfId=\"0\" applyAlignment=\"1\">"
            + "<alignment vertical=\"top\" wrapText=\"1\"/></xf>"
            + "<xf numFmtId=\"0\" fontId=\"1\" fillId=\"0\" borderId=\"0\""
            + " xfId=\"0\" applyFont=\"1\"/></cellXfs>"
            + "</styleSheet>";

        Map<String, String> parts = new LinkedHashMap<String, String>();
        parts.put("[Content_Types].xml", XML_DECL
            + "<Types xmlns=\"http://schemas.openxmlformats.org/package"
            + "/2006/content-types\">"
            + "<Default Extension=\"rels\" ContentType=\"application/vnd"
            + ".openxmlformats-package.relationships+xml\"/>"
            + "<Default Extension=\"xml\" ContentType=\"application/xml\"/>"
            + "<Override PartName=\"/xl/workbook.xml\" ContentType="
            + "\"application/vnd.openxmlformats-officedocument"
            + ".spreadsheetml.sheet.main+xml\"/>"
            + "<Override PartName=\"/xl/worksheets/sheet1.xml\" ContentType="
            + "\"application/vnd.openxmlformats-officedocument"
            + ".spreadsheetml.worksheet+xml\"/>"
            + "<Override PartName=\"/xl/styles.xml\" ContentType="
            + "\"application/vnd.openxmlformats-officedocument"
            + ".spreadsheetml.styles+xml\"/></Types>");
        parts.put("_rels/.rels", XML_DECL
            + "<Relationships xmlns=\"http://schemas.openxmlformats.org"
            + "/package/2006/relationships\">"
            + "<Relationship Id=\"rId1\" Type=\"http://schemas"
            + ".openxmlformats.org/officeDocument/2006/relationships"
            + "/officeDocument\" Target=\"xl/workbook.xml\"/>"
            + "</Relationships>");
        parts.put("xl/workbook.xml", XML_DECL
            + "<workbook xmlns=\"http://schemas.openxmlformats.org"
            + "/spreadsheetml/2006/main\" xmlns:r=\"http://schemas"
            + ".openxmlformats.org/officeDocument/2006/relationships\">"
            + "<sheets><sheet name=\"Note\" sheetId=\"1\" r:id=\"rId1\"/>"
            + "</sheets></workbook>");
        parts.put("xl/_rels/workbook.xml.rels", XML_DECL
            + "<Relationships xmlns=\"http://schemas.openxmlformats.org"
            + "/package/2006/relationships\">"
            + "<Relationship Id=\"rId1\" Type=\"http://schemas"
            + ".openxmlformats.org/officeDocument/2006/relationships"
            + "/worksheet\" Target=\"worksheets/sheet1.xml\"/>"
            + "<Relationship Id=\"rId2\" Type=\"http://schemas"
            + ".openxmlformats.org/officeDocument/2006/relationships"
            + "/styles\" Target=\"styles.xml\"/></Relationships>");
        parts.put("xl/worksheets/sheet1.xml", sheet.toString());
        parts.put("xl/styles.xml", styles);
        return zip(parts);
    }

    private static String sheetRow(int row, String[] cells, boolean titleRow) {
        StringBuilder r = new StringBuilder();
        r.append("<row r=\"").append(row).append("\">");
        for (int c = 0; c < cells.length; c++) {
            String v = cells[c] == null ? "" : cells[c];
            r.append("<c r=\"").append(colName(c)).append(row)
                .append("\" t=\"inlineStr\" s=\"")
                .append(titleRow ? 1 : 0)
                .append("\"><is><t xml:space=\"preserve\">")
                .append(xml(v)).append("</t></is></c>");
        }
        r.append("</row>");
        return r.toString();
    }

    // ================= PowerPoint (.pptx) =================

    private static final String P_NS =
        "xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\""
        + " xmlns:r=\"http://schemas.openxmlformats.org/officeDocument"
        + "/2006/relationships\""
        + " xmlns:p=\"http://schemas.openxmlformats.org/presentationml"
        + "/2006/main\"";
    private static final String REL_NS =
        "xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"";

    private static byte[] pptx(String title, String body) throws Exception {
        // Chunk body lines into content slides (about 12 visual lines).
        List<List<String>> chunks = new ArrayList<List<String>>();
        List<String> current = new ArrayList<String>();
        int visual = 0;
        for (String line : lines(body)) {
            if (body.trim().isEmpty()) break;
            int cost = Math.max(1, (plain(line).length() + 89) / 90);
            if (visual + cost > 12 && !current.isEmpty()) {
                chunks.add(current);
                current = new ArrayList<String>();
                visual = 0;
            }
            current.add(line);
            visual += cost;
        }
        if (!current.isEmpty()) chunks.add(current);
        int slideCount = 1 + chunks.size();

        String date = new SimpleDateFormat("d MMMM yyyy", Locale.ENGLISH)
            .format(new Date());

        StringBuilder contentTypes = new StringBuilder(XML_DECL);
        contentTypes.append("<Types xmlns=\"http://schemas.openxmlformats"
            + ".org/package/2006/content-types\">"
            + "<Default Extension=\"rels\" ContentType=\"application/vnd"
            + ".openxmlformats-package.relationships+xml\"/>"
            + "<Default Extension=\"xml\" ContentType=\"application/xml\"/>"
            + "<Override PartName=\"/ppt/presentation.xml\" ContentType="
            + "\"application/vnd.openxmlformats-officedocument"
            + ".presentationml.presentation.main+xml\"/>"
            + "<Override PartName=\"/ppt/slideMasters/slideMaster1.xml\""
            + " ContentType=\"application/vnd.openxmlformats-officedocument"
            + ".presentationml.slideMaster+xml\"/>"
            + "<Override PartName=\"/ppt/slideLayouts/slideLayout1.xml\""
            + " ContentType=\"application/vnd.openxmlformats-officedocument"
            + ".presentationml.slideLayout+xml\"/>"
            + "<Override PartName=\"/ppt/theme/theme1.xml\" ContentType="
            + "\"application/vnd.openxmlformats-officedocument.theme+xml\"/>");
        for (int i = 1; i <= slideCount; i++) {
            contentTypes.append("<Override PartName=\"/ppt/slides/slide")
                .append(i).append(".xml\" ContentType=\"application/vnd"
                + ".openxmlformats-officedocument.presentationml.slide+xml\"/>");
        }
        contentTypes.append("</Types>");

        StringBuilder pres = new StringBuilder(XML_DECL);
        pres.append("<p:presentation ").append(P_NS).append(">")
            .append("<p:sldMasterIdLst><p:sldMasterId id=\"2147483648\""
                + " r:id=\"rId1\"/></p:sldMasterIdLst><p:sldIdLst>");
        for (int i = 1; i <= slideCount; i++) {
            pres.append("<p:sldId id=\"").append(255 + i)
                .append("\" r:id=\"rId").append(i + 1).append("\"/>");
        }
        pres.append("</p:sldIdLst>")
            .append("<p:sldSz cx=\"12192000\" cy=\"6858000\" type=\"screen16x9\"/>")
            .append("<p:notesSz cx=\"6858000\" cy=\"9144000\"/>")
            .append("</p:presentation>");

        StringBuilder presRels = new StringBuilder(XML_DECL);
        presRels.append("<Relationships ").append(REL_NS).append(">")
            .append("<Relationship Id=\"rId1\" Type=\"http://schemas"
                + ".openxmlformats.org/officeDocument/2006/relationships"
                + "/slideMaster\" Target=\"slideMasters/slideMaster1.xml\"/>");
        for (int i = 1; i <= slideCount; i++) {
            presRels.append("<Relationship Id=\"rId").append(i + 1)
                .append("\" Type=\"http://schemas.openxmlformats.org"
                + "/officeDocument/2006/relationships/slide\" Target=\"slides"
                + "/slide").append(i).append(".xml\"/>");
        }
        presRels.append("<Relationship Id=\"rId").append(slideCount + 2)
            .append("\" Type=\"http://schemas.openxmlformats.org"
            + "/officeDocument/2006/relationships/theme\" Target=\"theme"
            + "/theme1.xml\"/></Relationships>");

        Map<String, String> parts = new LinkedHashMap<String, String>();
        parts.put("[Content_Types].xml", contentTypes.toString());
        parts.put("_rels/.rels", XML_DECL + "<Relationships " + REL_NS + ">"
            + "<Relationship Id=\"rId1\" Type=\"http://schemas"
            + ".openxmlformats.org/officeDocument/2006/relationships"
            + "/officeDocument\" Target=\"ppt/presentation.xml\"/>"
            + "</Relationships>");
        parts.put("ppt/presentation.xml", pres.toString());
        parts.put("ppt/_rels/presentation.xml.rels", presRels.toString());
        parts.put("ppt/slideMasters/slideMaster1.xml", slideMaster());
        parts.put("ppt/slideMasters/_rels/slideMaster1.xml.rels",
            XML_DECL + "<Relationships " + REL_NS + ">"
            + "<Relationship Id=\"rId1\" Type=\"http://schemas"
            + ".openxmlformats.org/officeDocument/2006/relationships"
            + "/slideLayout\" Target=\"../slideLayouts/slideLayout1.xml\"/>"
            + "<Relationship Id=\"rId2\" Type=\"http://schemas"
            + ".openxmlformats.org/officeDocument/2006/relationships/theme\""
            + " Target=\"../theme/theme1.xml\"/></Relationships>");
        parts.put("ppt/slideLayouts/slideLayout1.xml", XML_DECL
            + "<p:sldLayout " + P_NS + " type=\"blank\" preserve=\"1\">"
            + "<p:cSld name=\"Blank\"><p:spTree>" + groupProps()
            + "</p:spTree></p:cSld>"
            + "<p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr>"
            + "</p:sldLayout>");
        parts.put("ppt/slideLayouts/_rels/slideLayout1.xml.rels",
            XML_DECL + "<Relationships " + REL_NS + ">"
            + "<Relationship Id=\"rId1\" Type=\"http://schemas"
            + ".openxmlformats.org/officeDocument/2006/relationships"
            + "/slideMaster\" Target=\"../slideMasters/slideMaster1.xml\"/>"
            + "</Relationships>");
        parts.put("ppt/theme/theme1.xml", theme());

        // Slide 1: title slide. Then one slide per chunk.
        parts.put("ppt/slides/slide1.xml",
            slide(title, new String[]{date}, true));
        parts.put("ppt/slides/_rels/slide1.xml.rels", slideRels());
        for (int i = 0; i < chunks.size(); i++) {
            String slideTitle = chunks.size() > 1
                ? title + " (" + (i + 1) + " of " + chunks.size() + ")"
                : title;
            parts.put("ppt/slides/slide" + (i + 2) + ".xml",
                slide(slideTitle,
                    chunks.get(i).toArray(new String[0]), false));
            parts.put("ppt/slides/_rels/slide" + (i + 2) + ".xml.rels",
                slideRels());
        }
        return zip(parts);
    }

    private static String slideRels() {
        return XML_DECL + "<Relationships " + REL_NS + ">"
            + "<Relationship Id=\"rId1\" Type=\"http://schemas"
            + ".openxmlformats.org/officeDocument/2006/relationships"
            + "/slideLayout\" Target=\"../slideLayouts/slideLayout1.xml\"/>"
            + "</Relationships>";
    }

    private static String groupProps() {
        return "<p:nvGrpSpPr><p:cNvPr id=\"1\" name=\"\"/><p:cNvGrpSpPr/>"
            + "<p:nvPr/></p:nvGrpSpPr><p:grpSpPr><a:xfrm>"
            + "<a:off x=\"0\" y=\"0\"/><a:ext cx=\"0\" cy=\"0\"/>"
            + "<a:chOff x=\"0\" y=\"0\"/><a:chExt cx=\"0\" cy=\"0\"/>"
            + "</a:xfrm></p:grpSpPr>";
    }

    private static String textBox(int id, String name, int x, int y,
                                  int cx, int cy, String paragraphs) {
        return "<p:sp><p:nvSpPr><p:cNvPr id=\"" + id + "\" name=\"" + name
            + "\"/><p:cNvSpPr txBox=\"1\"/><p:nvPr/></p:nvSpPr>"
            + "<p:spPr><a:xfrm><a:off x=\"" + x + "\" y=\"" + y + "\"/>"
            + "<a:ext cx=\"" + cx + "\" cy=\"" + cy + "\"/></a:xfrm>"
            + "<a:prstGeom prst=\"rect\"><a:avLst/></a:prstGeom></p:spPr>"
            + "<p:txBody><a:bodyPr wrap=\"square\"><a:normAutofit/>"
            + "</a:bodyPr><a:lstStyle/>" + paragraphs
            + "</p:txBody></p:sp>";
    }

    private static String slideParagraph(String text, int size,
                                         boolean bold, boolean bullet) {
        StringBuilder p = new StringBuilder("<a:p><a:pPr");
        if (bullet) p.append(" marL=\"228600\" indent=\"-228600\"");
        p.append("><a:lnSpc><a:spcPct val=\"110000\"/></a:lnSpc>"
            + "<a:spcAft><a:spcPts val=\"600\"/></a:spcAft>");
        if (bullet) {
            p.append("<a:buFont typeface=\"Arial\"/>"
                + "<a:buChar char=\"\u2022\"/>");
        } else {
            p.append("<a:buNone/>");
        }
        p.append("</a:pPr>");
        for (String[] seg : segments(text)) {
            if (seg[0].isEmpty()) continue;
            boolean b = bold || "1".equals(seg[1]);
            p.append("<a:r><a:rPr lang=\"en-GB\" sz=\"").append(size)
                .append("\"").append(b ? " b=\"1\"" : "")
                .append("><a:solidFill><a:srgbClr val=\"1A1A1A\"/>"
                + "</a:solidFill><a:latin typeface=\"Calibri\"/></a:rPr>"
                + "<a:t>").append(xml(seg[0])).append("</a:t></a:r>");
        }
        p.append("<a:endParaRPr lang=\"en-GB\" sz=\"").append(size)
            .append("\"/></a:p>");
        return p.toString();
    }

    private static String slide(String title, String[] bodyLines,
                                boolean titleSlide) {
        StringBuilder body = new StringBuilder();
        for (String line : bodyLines) {
            if (isRule(line)) {
                body.append(slideParagraph("", 1200, false, false));
            } else if (isHeading(line)) {
                body.append(slideParagraph(headingText(line), 2400,
                    true, false));
            } else if (isBullet(line)) {
                body.append(slideParagraph(bulletText(line), 2000,
                    false, true));
            } else if (isQuote(line)) {
                body.append(slideParagraph(
                    line.trim().substring(2).trim(), 2000, false, false));
            } else {
                body.append(slideParagraph(line, titleSlide ? 2400 : 2000,
                    false, false));
            }
        }
        if (body.length() == 0) {
            body.append(slideParagraph("", 2000, false, false));
        }
        int titleY = titleSlide ? 2286000 : 457200;
        int titleSize = titleSlide ? 4400 : 3200;
        int bodyY = titleSlide ? 3657600 : 1600200;
        return XML_DECL + "<p:sld " + P_NS + "><p:cSld><p:bg><p:bgPr>"
            + "<a:solidFill><a:srgbClr val=\"FFFFFF\"/></a:solidFill>"
            + "<a:effectLst/></p:bgPr></p:bg><p:spTree>" + groupProps()
            + textBox(2, "Title", 685800, titleY, 10820400, 1143000,
                slideParagraph(title, titleSize, true, false))
            + textBox(3, "Content", 685800, bodyY, 10820400, 4572000,
                body.toString())
            + "</p:spTree></p:cSld>"
            + "<p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr></p:sld>";
    }

    private static String slideMaster() {
        return XML_DECL + "<p:sldMaster " + P_NS + ">"
            + "<p:cSld><p:bg><p:bgPr><a:solidFill>"
            + "<a:srgbClr val=\"FFFFFF\"/></a:solidFill><a:effectLst/>"
            + "</p:bgPr></p:bg><p:spTree>" + groupProps() + "</p:spTree>"
            + "</p:cSld>"
            + "<p:clrMap bg1=\"lt1\" tx1=\"dk1\" bg2=\"lt2\" tx2=\"dk2\""
            + " accent1=\"accent1\" accent2=\"accent2\" accent3=\"accent3\""
            + " accent4=\"accent4\" accent5=\"accent5\" accent6=\"accent6\""
            + " hlink=\"hlink\" folHlink=\"folHlink\"/>"
            + "<p:sldLayoutIdLst><p:sldLayoutId id=\"2147483649\""
            + " r:id=\"rId1\"/></p:sldLayoutIdLst>"
            + "<p:txStyles>"
            + "<p:titleStyle><a:lvl1pPr><a:defRPr sz=\"3200\" b=\"1\">"
            + "<a:latin typeface=\"Calibri\"/></a:defRPr></a:lvl1pPr>"
            + "</p:titleStyle>"
            + "<p:bodyStyle><a:lvl1pPr><a:defRPr sz=\"2000\">"
            + "<a:latin typeface=\"Calibri\"/></a:defRPr></a:lvl1pPr>"
            + "</p:bodyStyle>"
            + "<p:otherStyle><a:lvl1pPr><a:defRPr sz=\"1800\">"
            + "<a:latin typeface=\"Calibri\"/></a:defRPr></a:lvl1pPr>"
            + "</p:otherStyle></p:txStyles></p:sldMaster>";
    }

    private static String theme() {
        String fill = "<a:solidFill><a:schemeClr val=\"phClr\"/>"
            + "</a:solidFill>";
        String line = "<a:ln w=\"9525\"><a:solidFill>"
            + "<a:schemeClr val=\"phClr\"/></a:solidFill></a:ln>";
        return XML_DECL
            + "<a:theme xmlns:a=\"http://schemas.openxmlformats.org"
            + "/drawingml/2006/main\" name=\"BCW Note\">"
            + "<a:themeElements>"
            + "<a:clrScheme name=\"BCW\">"
            + "<a:dk1><a:sysClr val=\"windowText\" lastClr=\"000000\"/></a:dk1>"
            + "<a:lt1><a:sysClr val=\"window\" lastClr=\"FFFFFF\"/></a:lt1>"
            + "<a:dk2><a:srgbClr val=\"1F3864\"/></a:dk2>"
            + "<a:lt2><a:srgbClr val=\"D9E2F3\"/></a:lt2>"
            + "<a:accent1><a:srgbClr val=\"2E75B6\"/></a:accent1>"
            + "<a:accent2><a:srgbClr val=\"548235\"/></a:accent2>"
            + "<a:accent3><a:srgbClr val=\"BF8F00\"/></a:accent3>"
            + "<a:accent4><a:srgbClr val=\"833C00\"/></a:accent4>"
            + "<a:accent5><a:srgbClr val=\"385723\"/></a:accent5>"
            + "<a:accent6><a:srgbClr val=\"595959\"/></a:accent6>"
            + "<a:hlink><a:srgbClr val=\"0563C1\"/></a:hlink>"
            + "<a:folHlink><a:srgbClr val=\"954F72\"/></a:folHlink>"
            + "</a:clrScheme>"
            + "<a:fontScheme name=\"BCW\">"
            + "<a:majorFont><a:latin typeface=\"Calibri\"/>"
            + "<a:ea typeface=\"\"/><a:cs typeface=\"\"/></a:majorFont>"
            + "<a:minorFont><a:latin typeface=\"Calibri\"/>"
            + "<a:ea typeface=\"\"/><a:cs typeface=\"\"/></a:minorFont>"
            + "</a:fontScheme>"
            + "<a:fmtScheme name=\"BCW\">"
            + "<a:fillStyleLst>" + fill + fill + fill + "</a:fillStyleLst>"
            + "<a:lnStyleLst>" + line + line + line + "</a:lnStyleLst>"
            + "<a:effectStyleLst>"
            + "<a:effectStyle><a:effectLst/></a:effectStyle>"
            + "<a:effectStyle><a:effectLst/></a:effectStyle>"
            + "<a:effectStyle><a:effectLst/></a:effectStyle>"
            + "</a:effectStyleLst>"
            + "<a:bgFillStyleLst>" + fill + fill + fill
            + "</a:bgFillStyleLst>"
            + "</a:fmtScheme></a:themeElements>"
            + "<a:objectDefaults/><a:extraClrSchemeLst/></a:theme>";
    }

    // ================= RTF / HTML / CSV =================

    private static String rtfEscape(String s) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' || c == '{' || c == '}') {
                out.append('\\').append(c);
            } else if (c >= 32 && c < 127) {
                out.append(c);
            } else {
                out.append("\\u").append((int) (short) c).append('?');
            }
        }
        return out.toString();
    }

    private static String rtfRuns(String text, boolean forceBold) {
        StringBuilder out = new StringBuilder();
        for (String[] seg : segments(text)) {
            if (seg[0].isEmpty()) continue;
            boolean bold = forceBold || "1".equals(seg[1]);
            if (bold) out.append("\\b ");
            out.append(rtfEscape(seg[0]));
            if (bold) out.append("\\b0 ");
        }
        return out.toString();
    }

    private static String rtf(String title, String body) {
        StringBuilder out = new StringBuilder();
        out.append("{\\rtf1\\ansi\\ansicpg1252\\deff0\n");
        out.append("{\\fonttbl{\\f0 Calibri;}}\n");
        out.append("\\f0\\fs24\n");
        out.append("\\b\\fs40 ").append(rtfEscape(title))
            .append("\\b0\\fs24\\par\\par\n");
        for (String line : lines(body)) {
            if (isRule(line)) {
                out.append("________________________________\\par\n");
            } else if (isHeading(line)) {
                out.append("\\b\\fs32 ")
                    .append(rtfRuns(headingText(line), true))
                    .append("\\b0\\fs24\\par\n");
            } else if (isBullet(line)) {
                out.append("\\bullet  ")
                    .append(rtfRuns(bulletText(line), false))
                    .append("\\par\n");
            } else if (isQuote(line)) {
                out.append("\\i ")
                    .append(rtfRuns(line.trim().substring(2).trim(), false))
                    .append("\\i0\\par\n");
            } else {
                out.append(rtfRuns(line, false)).append("\\par\n");
            }
        }
        out.append("}\n");
        return out.toString();
    }

    private static String htmlRuns(String text) {
        StringBuilder out = new StringBuilder();
        for (String[] seg : segments(text)) {
            if (seg[0].isEmpty()) continue;
            if ("1".equals(seg[1])) out.append("<strong>");
            out.append(xml(seg[0]));
            if ("1".equals(seg[1])) out.append("</strong>");
        }
        return out.toString();
    }

    private static String html(String title, String body) {
        StringBuilder out = new StringBuilder();
        out.append("<!DOCTYPE html>\n<html lang=\"en\">\n<head>\n")
            .append("<meta charset=\"utf-8\">\n")
            .append("<meta name=\"viewport\" content=\"width=device-width,"
                + " initial-scale=1\">\n<title>").append(xml(title))
            .append("</title>\n<style>body{font-family:sans-serif;"
                + "line-height:1.6;margin:2em auto;max-width:44em;"
                + "padding:0 1em}blockquote{border-left:4px solid #999;"
                + "margin-left:0;padding-left:1em;color:#444}</style>\n"
                + "</head>\n<body>\n<h1>").append(xml(title)).append("</h1>\n");
        String list = null; // "ul" or "ol" while a list is open
        for (String line : lines(body)) {
            String trimmed = line.trim();
            boolean bullet = isBullet(line);
            boolean numbered = trimmed.matches("^\\d+[.)]\\s+.*");
            if (bullet || numbered) {
                String want = bullet ? "ul" : "ol";
                if (!want.equals(list)) {
                    if (list != null) out.append("</").append(list).append(">\n");
                    out.append("<").append(want).append(">\n");
                    list = want;
                }
                String item = bullet ? bulletText(line)
                    : trimmed.replaceFirst("^\\d+[.)]\\s+", "");
                out.append("<li>").append(htmlRuns(item)).append("</li>\n");
                continue;
            }
            if (list != null) {
                out.append("</").append(list).append(">\n");
                list = null;
            }
            if (trimmed.isEmpty()) {
                // blank line: paragraph break only
            } else if (isRule(line)) {
                out.append("<hr>\n");
            } else if (isHeading(line)) {
                int lvl = headingLevel(line) + 1;
                out.append("<h").append(lvl).append(">")
                    .append(htmlRuns(headingText(line)))
                    .append("</h").append(lvl).append(">\n");
            } else if (isQuote(line)) {
                out.append("<blockquote>")
                    .append(htmlRuns(trimmed.substring(2).trim()))
                    .append("</blockquote>\n");
            } else {
                out.append("<p>").append(htmlRuns(line)).append("</p>\n");
            }
        }
        if (list != null) out.append("</").append(list).append(">\n");
        out.append("</body>\n</html>\n");
        return out.toString();
    }

    private static String csvCell(String v) {
        if (v.contains(",") || v.contains("\"") || v.contains("\n")) {
            return "\"" + v.replace("\"", "\"\"") + "\"";
        }
        return v;
    }

    private static String csv(String title, String body) {
        StringBuilder out = new StringBuilder();
        out.append(csvCell(title)).append("\r\n\r\n");
        for (String line : lines(body)) {
            String[] cells = plain(line).split("\t", -1);
            for (int i = 0; i < cells.length; i++) {
                if (i > 0) out.append(',');
                out.append(csvCell(cells[i]));
            }
            out.append("\r\n");
        }
        return out.toString();
    }

    // ================= PDF =================

    private static final class PdfWriter {
        final PdfDocument doc = new PdfDocument();
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        PdfDocument.Page page;
        Canvas canvas;
        int pageNumber = 0;
        float y;
        static final int PAGE_W = 595;   // A4 points
        static final int PAGE_H = 842;
        static final float MARGIN = 48f;
        static final float BOTTOM = PAGE_H - 56f;

        PdfWriter() { newPage(); }

        void newPage() {
            if (page != null) {
                paint.setTypeface(Typeface.DEFAULT);
                paint.setTextSize(10f);
                paint.setColor(Color.GRAY);
                String label = "Page " + pageNumber;
                canvas.drawText(label,
                    (PAGE_W - paint.measureText(label)) / 2f,
                    PAGE_H - 32f, paint);
                doc.finishPage(page);
            }
            pageNumber++;
            PdfDocument.PageInfo info = new PdfDocument.PageInfo
                .Builder(PAGE_W, PAGE_H, pageNumber).create();
            page = doc.startPage(info);
            canvas = page.getCanvas();
            canvas.drawColor(Color.WHITE);
            y = MARGIN + 14f;
        }

        /** Draw wrapped text; returns after advancing y. */
        void text(String text, float size, boolean bold, boolean italic,
                  float indent, float spaceAfter) {
            paint.setTypeface(Typeface.create(Typeface.DEFAULT,
                bold && italic ? Typeface.BOLD_ITALIC
                    : bold ? Typeface.BOLD
                    : italic ? Typeface.ITALIC : Typeface.NORMAL));
            paint.setTextSize(size);
            paint.setColor(Color.rgb(26, 26, 26));
            float lineHeight = size * 1.45f;
            float maxWidth = PAGE_W - 2 * MARGIN - indent;
            if (text.trim().isEmpty()) {
                y += lineHeight * 0.7f + spaceAfter;
                if (y > BOTTOM) newPage();
                return;
            }
            for (String visual : wrap(text, maxWidth)) {
                if (y + lineHeight > BOTTOM) newPage();
                canvas.drawText(visual, MARGIN + indent, y, paint);
                y += lineHeight;
            }
            y += spaceAfter;
        }

        void rule() {
            if (y + 14f > BOTTOM) newPage();
            paint.setColor(Color.GRAY);
            paint.setStrokeWidth(1f);
            canvas.drawLine(MARGIN, y, PAGE_W - MARGIN, y, paint);
            y += 18f;
        }

        private List<String> wrap(String text, float maxWidth) {
            List<String> out = new ArrayList<String>();
            StringBuilder current = new StringBuilder();
            for (String word : text.split(" ")) {
                String trial = current.length() == 0
                    ? word : current + " " + word;
                if (paint.measureText(trial) <= maxWidth
                        || current.length() == 0) {
                    if (paint.measureText(trial) > maxWidth) {
                        // One very long word: break it by characters.
                        String rest = trial;
                        while (paint.measureText(rest) > maxWidth
                                && rest.length() > 1) {
                            int fit = paint.breakText(rest, true,
                                maxWidth, null);
                            if (fit <= 0) fit = 1;
                            out.add(rest.substring(0, fit));
                            rest = rest.substring(fit);
                        }
                        current = new StringBuilder(rest);
                    } else {
                        current = new StringBuilder(trial);
                    }
                } else {
                    out.add(current.toString());
                    current = new StringBuilder(word);
                }
            }
            out.add(current.toString());
            return out;
        }

        byte[] finish() throws Exception {
            // Stamp the last page number the same way newPage does.
            paint.setTypeface(Typeface.DEFAULT);
            paint.setTextSize(10f);
            paint.setColor(Color.GRAY);
            String label = "Page " + pageNumber;
            canvas.drawText(label,
                (PAGE_W - paint.measureText(label)) / 2f,
                PAGE_H - 32f, paint);
            doc.finishPage(page);
            page = null;
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            doc.writeTo(bos);
            doc.close();
            return bos.toByteArray();
        }
    }

    private static byte[] pdf(String title, String body) throws Exception {
        PdfWriter w = new PdfWriter();
        w.text(title, 22f, true, false, 0f, 10f);
        String date = new SimpleDateFormat("d MMMM yyyy", Locale.ENGLISH)
            .format(new Date());
        w.paint.setColor(Color.GRAY);
        w.text(date, 11f, false, false, 0f, 14f);
        for (String line : lines(body)) {
            if (isRule(line)) {
                w.rule();
            } else if (isHeading(line)) {
                w.text(plain(line), headingLevel(line) <= 1 ? 16f : 14f,
                    true, false, 0f, 6f);
            } else if (isBullet(line)) {
                w.text("\u2022  " + plain(line), 12f, false, false, 18f, 2f);
            } else if (isQuote(line)) {
                w.text(plain(line), 12f, false, true, 24f, 4f);
            } else {
                w.text(stripBold(line), 12f, false, false, 0f, 2f);
            }
        }
        return w.finish();
    }
}
