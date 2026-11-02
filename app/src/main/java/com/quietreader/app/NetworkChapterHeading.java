package com.quietreader.app;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Shapes only the reading-text heading; remote chapter metadata stays unchanged. */
final class NetworkChapterHeading {
    private static final Pattern NUMBERED = Pattern.compile(
            "^(第[零〇一二两三四五六七八九十百千万0-9０-９]{1,9}[部章卷篇回节集幕])(.*)$");
    private static final int MAX_TAIL_CODE_POINTS = 38;

    static String format(String title, int number) {
        String clean = singleLine(title == null ? "" : title);
        Matcher numbered = NUMBERED.matcher(clean);
        String prefix;
        String tail;
        if (numbered.matches()) {
            prefix = numbered.group(1);
            tail = numbered.group(2).trim();
        } else {
            prefix = "第" + Math.max(1, Math.min(number, 999999999)) + "章";
            tail = clean;
        }
        // TxtBook also limits the entire heading to 50 UTF-16 units. Keep supplementary
        // characters intact while satisfying both that bound and the suffix code-point bound.
        int end = 0;
        int count = 0;
        int budget = 50 - prefix.length() - 1;
        while (end < tail.length() && count < MAX_TAIL_CODE_POINTS) {
            int next = end + Character.charCount(tail.codePointAt(end));
            if (next > budget) break;
            end = next;
            count++;
        }
        tail = tail.substring(0, end).trim();
        return tail.isEmpty() ? prefix : prefix + " " + tail;
    }

    private static String singleLine(String text) {
        StringBuilder out = new StringBuilder();
        boolean space = false;
        for (int i = 0; i < text.length();) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isWhitespace(cp) || Character.isSpaceChar(cp)
                    || cp == 0 || cp == 0xFEFF || cp == 0x200B) {
                space = out.length() > 0;
            } else {
                if (space) out.append(' ');
                out.appendCodePoint(cp);
                space = false;
            }
        }
        return out.toString();
    }
}