package com.examplatform.identity.domain.importing;

import java.util.ArrayList;
import java.util.List;

/**
 * Minimal RFC 4180 reader: comma separators, double-quoted fields with {@code ""} escapes, embedded commas and
 * line breaks inside quotes, CRLF or LF line endings, an optional UTF-8 BOM. Blank lines are skipped.
 */
public final class CsvParser {

    private CsvParser() {
    }

    public static List<List<String>> parse(String content) {
        String text = content.startsWith("﻿") ? content.substring(1) : content;
        List<List<String>> records = new ArrayList<>();
        List<String> record = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean inQuotes = false;
        boolean fieldWasQuoted = false;
        int recordStartLine = 1;
        int line = 1;

        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inQuotes) {
                if (c == '"') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '"') {
                        field.append('"');
                        i++;
                    } else {
                        inQuotes = false;
                    }
                } else {
                    if (c == '\n') {
                        line++;
                    }
                    field.append(c);
                }
                continue;
            }
            switch (c) {
                case '"' -> {
                    if (field.isEmpty() && !fieldWasQuoted) {
                        inQuotes = true;
                        fieldWasQuoted = true;
                    } else {
                        throw new CsvFormatException("unexpected quote inside an unquoted field", line);
                    }
                }
                case ',' -> {
                    record.add(field.toString());
                    field.setLength(0);
                    fieldWasQuoted = false;
                }
                case '\r' -> {
                    // CR is only valid as part of CRLF; a lone CR is treated as a line break too.
                }
                case '\n' -> {
                    endRecord(records, record, field, fieldWasQuoted);
                    record = new ArrayList<>();
                    field.setLength(0);
                    fieldWasQuoted = false;
                    line++;
                    recordStartLine = line;
                }
                default -> {
                    if (fieldWasQuoted) {
                        throw new CsvFormatException("characters after a closing quote", line);
                    }
                    field.append(c);
                }
            }
        }
        if (inQuotes) {
            throw new CsvFormatException("unterminated quoted field", recordStartLine);
        }
        endRecord(records, record, field, fieldWasQuoted);
        return List.copyOf(records);
    }

    private static void endRecord(List<List<String>> records, List<String> record, StringBuilder field,
                                  boolean fieldWasQuoted) {
        record.add(field.toString());
        boolean blank = record.size() == 1 && record.getFirst().isEmpty() && !fieldWasQuoted;
        if (!blank) {
            records.add(List.copyOf(record));
        }
    }
}
