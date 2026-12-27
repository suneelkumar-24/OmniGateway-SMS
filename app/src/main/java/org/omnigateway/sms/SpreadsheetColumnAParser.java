package org.omnigateway.sms;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import javax.xml.parsers.DocumentBuilderFactory;

/**
 * Zero-dependency parser for Excel (.xlsx) and CSV/TXT contact lists.
 * Always extracts phone numbers from Column A (index 0) and auto-detects
 * whether Row 1 is a header or already a phone number.
 */
public class SpreadsheetColumnAParser {

    public static class ParsedRow {
        public final String phone;
        public final Map<String, String> data;

        public ParsedRow(String phone, Map<String, String> data) {
            this.phone = phone;
            this.data = data;
        }
    }

    public static class ParseResult {
        public final List<ParsedRow> rows;
        public final List<String> headers;
        public final int skippedEmptyRows;

        public ParseResult(List<ParsedRow> rows, List<String> headers, int skippedEmptyRows) {
            this.rows = rows;
            this.headers = headers;
            this.skippedEmptyRows = skippedEmptyRows;
        }
    }

    public static ParseResult parse(InputStream inputStream, String displayName) throws Exception {
        if (inputStream == null) {
            throw new IllegalArgumentException("Could not open selected file.");
        }

        byte[] headerBytes = new byte[4];
        BufferedInputStream bis = new BufferedInputStream(inputStream);
        bis.mark(8);
        int read = bis.read(headerBytes, 0, 4);
        bis.reset();

        if (read >= 2 && (headerBytes[0] & 0xFF) == 0xD0 && (headerBytes[1] & 0xFF) == 0xCF) {
            throw new IllegalArgumentException("Legacy .xls files are not supported. Please save as Excel (.xlsx) or CSV (.csv).");
        }

        boolean isZip = read >= 2 && (headerBytes[0] & 0xFF) == 0x50 && (headerBytes[1] & 0xFF) == 0x4B;
        if (isZip || (displayName != null && displayName.toLowerCase(Locale.ROOT).endsWith(".xlsx"))) {
            return parseXlsx(bis);
        }
        return parseDelimitedText(bis);
    }

    private static ParseResult parseXlsx(InputStream inputStream) throws Exception {
        byte[] sharedStringsXml = null;
        TreeMap<String, byte[]> sheets = new TreeMap<>();

        try (ZipInputStream zis = new ZipInputStream(inputStream)) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                String name = entry.getName().replace('\\', '/').toLowerCase(Locale.ROOT);
                if (name.equals("xl/sharedstrings.xml")) {
                    sharedStringsXml = readAllBytes(zis);
                } else if (name.startsWith("xl/worksheets/sheet") && name.endsWith(".xml")) {
                    sheets.put(name, readAllBytes(zis));
                }
                zis.closeEntry();
            }
        }

        if (sheets.isEmpty()) {
            throw new IllegalArgumentException("No worksheet found inside Excel (.xlsx) file.");
        }

        // Pick first worksheet numerically (sheet1.xml before sheet10.xml)
        List<String> sheetNames = new ArrayList<>(sheets.keySet());
        Collections.sort(sheetNames, Comparator.comparingInt(SpreadsheetColumnAParser::extractSheetNumber));
        byte[] firstSheetXml = sheets.get(sheetNames.get(0));

        List<String> sharedStrings = sharedStringsXml != null
                ? parseSharedStrings(sharedStringsXml)
                : new ArrayList<>();

        Document doc = newDocumentBuilderFactory().newDocumentBuilder()
                .parse(new ByteArrayInputStream(firstSheetXml));
        NodeList rowNodes = doc.getElementsByTagName("row");

        List<Map<Integer, String>> allGridRows = new ArrayList<>();
        int maxCol = 0;

        for (int r = 0; r < rowNodes.getLength(); r++) {
            Element rowEl = (Element) rowNodes.item(r);
            NodeList cellNodes = rowEl.getElementsByTagName("c");
            Map<Integer, String> rowCells = new HashMap<>();
            int fallbackCol = 0;

            for (int c = 0; c < cellNodes.getLength(); c++) {
                Element cellEl = (Element) cellNodes.item(c);
                String ref = cellEl.getAttribute("r");
                int colIndex = (ref != null && !ref.isEmpty()) ? cellRefToColIndex(ref) : fallbackCol;
                fallbackCol = colIndex + 1;
                if (colIndex > maxCol) maxCol = colIndex;

                String value = extractCellValue(cellEl, sharedStrings);
                if (value != null) {
                    rowCells.put(colIndex, value.trim());
                }
            }
            allGridRows.add(rowCells);
        }

        return buildResultFromGrid(allGridRows, maxCol);
    }

    private static ParseResult parseDelimitedText(InputStream inputStream) throws Exception {
        List<Map<Integer, String>> allGridRows = new ArrayList<>();
        int maxCol = 0;
        String delimiter = ",";

        try (BufferedReader reader = new BufferedReader(new InputStreamReader(inputStream, StandardCharsets.UTF_8))) {
            String line;
            boolean firstNonEmpty = true;
            while ((line = reader.readLine()) != null) {
                if (firstNonEmpty) {
                    // Strip UTF-8 BOM if present
                    if (line.startsWith("\uFEFF")) {
                        line = line.substring(1);
                    }
                    if (line.trim().isEmpty()) continue;
                    if (line.contains("\t")) delimiter = "\t";
                    else if (line.contains(";") && !line.contains(",")) delimiter = ";";
                    else delimiter = ",";
                    firstNonEmpty = false;
                }
                if (line.trim().isEmpty()) continue;

                String[] cols = splitDelimitedLine(line, delimiter);
                Map<Integer, String> rowCells = new HashMap<>();
                for (int i = 0; i < cols.length; i++) {
                    rowCells.put(i, cols[i].trim());
                    if (i > maxCol) maxCol = i;
                }
                allGridRows.add(rowCells);
            }
        }

        return buildResultFromGrid(allGridRows, maxCol);
    }

    private static ParseResult buildResultFromGrid(List<Map<Integer, String>> gridRows, int maxCol) {
        List<ParsedRow> parsedRows = new ArrayList<>();
        List<String> headers = new ArrayList<>();
        int skipped = 0;

        if (gridRows.isEmpty()) {
            return new ParseResult(parsedRows, headers, 0);
        }

        // Find first row that has content in Column A
        int startIndex = 0;
        while (startIndex < gridRows.size()) {
            String aVal = gridRows.get(startIndex).get(0);
            if (aVal != null && !aVal.trim().isEmpty()) {
                break;
            }
            skipped++;
            startIndex++;
        }

        if (startIndex >= gridRows.size()) {
            return new ParseResult(parsedRows, headers, skipped);
        }

        // Auto-detect whether first non-empty row's Column A is a header or a phone number
        Map<Integer, String> firstRow = gridRows.get(startIndex);
        String firstColA = firstRow.get(0);
        boolean firstRowIsHeader = normalizePhone(firstColA).replace("+", "").length() < 7;

        int dataStart = startIndex;
        if (firstRowIsHeader) {
            for (int c = 0; c <= maxCol; c++) {
                String h = firstRow.get(c);
                String cleaned = (h == null || h.trim().isEmpty())
                        ? ("col" + (c + 1))
                        : h.trim().toLowerCase(Locale.ROOT).replaceAll("^[\"']|[\"']$", "");
                headers.add(cleaned);
            }
            dataStart = startIndex + 1;
        } else {
            headers.add("phone");
            for (int c = 1; c <= maxCol; c++) {
                headers.add("col" + (c + 1));
            }
        }

        for (int r = dataStart; r < gridRows.size(); r++) {
            Map<Integer, String> rowCells = gridRows.get(r);
            String rawColA = rowCells.get(0);
            if (rawColA == null || rawColA.trim().isEmpty()) {
                skipped++;
                continue;
            }

            String phone = normalizePhone(rawColA);
            String digitsOnly = phone.replace("+", "");
            if (digitsOnly.length() < 7) {
                skipped++;
                continue;
            }

            Map<String, String> rowMap = new HashMap<>();
            rowMap.put("phone", phone);
            for (int c = 0; c <= maxCol; c++) {
                String val = rowCells.get(c);
                if (val == null) continue;
                String key = c < headers.size() ? headers.get(c) : ("col" + (c + 1));
                rowMap.put(key, c == 0 ? phone : val);
            }
            parsedRows.add(new ParsedRow(phone, rowMap));
        }

        return new ParseResult(parsedRows, headers, skipped);
    }

    /**
     * Cleans phone numbers from Column A:
     * - Handles Excel numeric scientific notation (e.g. 9.23001234567E11 -> 923001234567)
     * - Strips spaces, dashes, brackets, and trailing .0
     * - Leaves country rules (missing 0, country code) to PhoneFormat, which knows the user's country
     */
    public static String normalizePhone(String raw) {
        if (raw == null) return "";
        String trimmed = raw.trim().replaceAll("^[\"']|[\"']$", "").trim();
        if (trimmed.isEmpty()) return "";

        // Handle scientific notation or decimal numeric string from Excel
        if (trimmed.matches("^[0-9]+(\\.[0-9]+)?([eE][+-]?[0-9]+)?$")) {
            try {
                BigDecimal bd = new BigDecimal(trimmed).stripTrailingZeros();
                trimmed = bd.toPlainString();
            } catch (Exception ignored) {}
        }

        boolean hasPlus = trimmed.startsWith("+");
        String digits = trimmed.replaceAll("[^0-9]", "");
        if (digits.isEmpty()) return "";

        if (hasPlus) {
            return "+" + digits;
        }
        return digits;
    }

    private static List<String> parseSharedStrings(byte[] xmlBytes) throws Exception {
        List<String> list = new ArrayList<>();
        Document doc = newDocumentBuilderFactory().newDocumentBuilder()
                .parse(new ByteArrayInputStream(xmlBytes));
        NodeList siNodes = doc.getElementsByTagName("si");
        for (int i = 0; i < siNodes.getLength(); i++) {
            Element si = (Element) siNodes.item(i);
            NodeList tNodes = si.getElementsByTagName("t");
            StringBuilder sb = new StringBuilder();
            for (int j = 0; j < tNodes.getLength(); j++) {
                Node t = tNodes.item(j);
                if (t.getTextContent() != null) {
                    sb.append(t.getTextContent());
                }
            }
            list.add(sb.toString());
        }
        return list;
    }

    private static String extractCellValue(Element cellEl, List<String> sharedStrings) {
        String type = cellEl.getAttribute("t");
        if ("inlineStr".equals(type)) {
            NodeList tNodes = cellEl.getElementsByTagName("t");
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < tNodes.getLength(); i++) {
                sb.append(tNodes.item(i).getTextContent());
            }
            return sb.toString();
        }

        NodeList vNodes = cellEl.getElementsByTagName("v");
        if (vNodes.getLength() == 0) return null;
        String raw = vNodes.item(0).getTextContent();
        if (raw == null) return null;

        if ("s".equals(type)) {
            try {
                int idx = Integer.parseInt(raw.trim());
                if (idx >= 0 && idx < sharedStrings.size()) {
                    return sharedStrings.get(idx);
                }
            } catch (Exception ignored) {}
            return "";
        }

        if ("str".equals(type) || "b".equals(type)) {
            return raw;
        }

        // Numeric cell: use BigDecimal to avoid scientific notation and trailing .0
        try {
            return new BigDecimal(raw.trim()).stripTrailingZeros().toPlainString();
        } catch (Exception e) {
            return raw;
        }
    }

    private static int cellRefToColIndex(String ref) {
        int col = 0;
        for (int i = 0; i < ref.length(); i++) {
            char ch = ref.charAt(i);
            if (ch >= 'A' && ch <= 'Z') {
                col = col * 26 + (ch - 'A' + 1);
            } else if (ch >= 'a' && ch <= 'z') {
                col = col * 26 + (ch - 'a' + 1);
            } else {
                break;
            }
        }
        return Math.max(0, col - 1);
    }

    private static int extractSheetNumber(String name) {
        String digits = name.replaceAll("[^0-9]", "");
        try {
            return Integer.parseInt(digits);
        } catch (Exception e) {
            return Integer.MAX_VALUE;
        }
    }

    private static String[] splitDelimitedLine(String line, String delimiter) {
        if (!",".equals(delimiter) && !";".equals(delimiter)) {
            return line.split(delimiter, -1);
        }
        char delimChar = delimiter.charAt(0);
        List<String> fields = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inQuotes = false;

        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (ch == '"') {
                if (inQuotes && i + 1 < line.length() && line.charAt(i + 1) == '"') {
                    current.append('"');
                    i++;
                } else {
                    inQuotes = !inQuotes;
                }
            } else if (ch == delimChar && !inQuotes) {
                fields.add(current.toString());
                current.setLength(0);
            } else {
                current.append(ch);
            }
        }
        fields.add(current.toString());
        return fields.toArray(new String[0]);
    }

    private static DocumentBuilderFactory newDocumentBuilderFactory() {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(false);
        try {
            factory.setExpandEntityReferences(false);
        } catch (Throwable ignored) {}
        try {
            factory.setXIncludeAware(false);
        } catch (Throwable ignored) {}
        try {
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        } catch (Throwable ignored) {}
        try {
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
        } catch (Throwable ignored) {}
        try {
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        } catch (Throwable ignored) {}
        return factory;
    }

    private static byte[] readAllBytes(InputStream is) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        int n;
        while ((n = is.read(buffer)) != -1) {
            out.write(buffer, 0, n);
        }
        return out.toByteArray();
    }
}
