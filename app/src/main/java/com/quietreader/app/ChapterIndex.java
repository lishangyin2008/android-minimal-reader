package com.quietreader.app;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Chapter locations refer to the normalized reading text, never the original source bytes. */
final class ChapterIndex {
    private static final Pattern HEADING = Pattern.compile(
            "^(第[零〇一二两三四五六七八九十百千万0-9０-９]{1,9}[部章卷篇回节集幕].{0,45}"
            + "|序章|序言|序|前言|引子|楔子|尾声|后记|(?i:chapter\\s+[0-9ivxlc]+\\b.{0,40}))$");
    static final class Entry {
        final String title;
        final int offset;
        Entry(String title, int offset) { this.title = title; this.offset = offset; }
    }
    static List<Entry> scan(String text) {
        List<Entry> result = new ArrayList<>();
        for (int start = 0; start < text.length();) {
            int end = text.indexOf('\n', start);
            if (end < 0) end = text.length();
            // Normalized body paragraphs have full-width indentation. Do not mistake dialogue for headings.
            if (end - start <= 80 && text.charAt(start) != '　') {
                String line = text.substring(start, end).trim();
                if (HEADING.matcher(line).matches()) result.add(new Entry(line, start));
            }
            start = end + 1;
        }
        return result;
    }
}
