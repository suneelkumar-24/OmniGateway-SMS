package org.omnigateway.sms;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Fills messages such as "Hello {name}, your order is ready" from the columns of an Excel row. */
public class MessageTemplate {
    // {name}, {{name}} and {$name} all work
    private static final Pattern FIELD = Pattern.compile("\\{\\{\\s*([^{}]+?)\\s*\\}\\}|\\{\\s*\\$?([^{}]+?)\\s*\\}");

    /** "First Name", "first_name" and "FIRST NAME" are the same column. Works in every script. */
    static String key(String name) {
        return name.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{M}\\p{N}]+", "_").replaceAll("^_|_$", "");
    }

    static String fill(String template, Map<String, String> row) {
        Matcher m = FIELD.matcher(template);
        StringBuffer out = new StringBuffer();
        while (m.find()) {
            String value = find(row, fieldName(m));
            m.appendReplacement(out, Matcher.quoteReplacement(value == null ? "" : value.trim()));
        }
        return m.appendTail(out).toString();
    }

    /** Fields used in the message that the file has no column for. */
    static Set<String> unknownFields(String template, Iterable<String> columns) {
        Set<String> known = new LinkedHashSet<>();
        for (String column : columns) known.add(key(column));
        Set<String> unknown = new LinkedHashSet<>();
        Matcher m = FIELD.matcher(template);
        while (m.find()) {
            if (!known.contains(key(fieldName(m)))) unknown.add(fieldName(m));
        }
        return unknown;
    }

    /** Fields used in the message that are empty in this row. */
    static boolean hasBlank(String template, Map<String, String> row) {
        Matcher m = FIELD.matcher(template);
        while (m.find()) {
            String value = find(row, fieldName(m));
            if (value == null || value.trim().isEmpty()) return true;
        }
        return false;
    }

    private static String fieldName(Matcher m) {
        return m.group(1) != null ? m.group(1) : m.group(2);
    }

    private static String find(Map<String, String> row, String field) {
        String wanted = key(field);
        for (Map.Entry<String, String> cell : row.entrySet()) {
            if (key(cell.getKey()).equals(wanted)) return cell.getValue();
        }
        return null;
    }
}
