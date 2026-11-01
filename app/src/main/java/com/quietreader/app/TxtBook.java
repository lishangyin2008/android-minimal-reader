package com.quietreader.app;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A parsed plain-text book: decoded, with metadata and the reading text separated from the site preamble.
 * Pure Java (no Android types) so it can be unit tested on a desktop JVM. File contents are data only.
 */
final class TxtBook {
    private static final int HEAD_CHARS = 6000;
    private static final String NUMERALS = "零〇一二两三四五六七八九十百千万0-9０-９";
    private static final Pattern HEADING = Pattern.compile(
            "^(第[" + NUMERALS + "]{1,9}[部章卷篇回节集幕]([ \\t\\u3000：:·、.．\\-].{0,40})?"
            + "|序章|序言|序|前言|引子|楔子|尾声|后记|(?i:chapter\\s+[0-9ivxlc]+\\b.{0,40}))$");
    private static final Pattern COUNTRY_TAG = Pattern.compile(
            "^[\\[［【(（〔][^\\]］】)）〕]{1,10}[\\]］】)）〕][ \\t\\u3000]*");
    private static final String INDENT = "　　";
    /** How far into the file metadata and the first chapter heading may appear. */
    private static final int SCAN_CHARS = 200_000;
    private static final Pattern TOC_PAGE_NOISE = Pattern.compile("^[\\s.·…\\-—]*\\d{1,4}[\\s.·…\\-—]*$");
    private static final Pattern TOC_TRAILING_PAGE = Pattern.compile("[\\s.·…\\-—]*\\d{1,5}$");
    private static final Pattern TOC_NUMBERED = Pattern.compile(
            "^([0-9]{1,4}|[一二三四五六七八九十百]{1,6})[.、,．]\\s*\\S.{0,40}$");
    private static final Pattern INFO_LINE = Pattern.compile(
            "^(书名|作者|译者|出版社|连载状态|字数|章节数|书籍\\s*ID|书籍编号|来源|更新时间|下载时间|分类|标签|状态|简介|内容简介|最新章节|最后更新)[ \\t\\u3000]*[：:].*$");

    final String title, author;
    /** Paragraphs separated by a single '\n'; headings are unindented, body paragraphs start with a full-width indent. */
    final String text;
    /** Non-whitespace characters of {@link #text}. */
    final int readableChars;

    TxtBook(String title, String author, String text) {
        this.title = title; this.author = author; this.text = text;
        int count = 0;
        for (int i = 0; i < text.length(); i++) if (!isBlank(text.charAt(i))) count++;
        readableChars = count;
    }

    static TxtBook error(String message) { return new TxtBook("未找到书籍", "", message); }

    static TxtBook parse(byte[] data, String sourceName) {
        String all = normalize(decode(data));
        String head = all.substring(0, Math.min(all.length(), HEAD_CHARS));
        String[] fromName = fromFileName(sourceName);
        String title = field(head, "书名");
        if (title.isEmpty()) title = fromName[0];
        if (title.isEmpty()) title = "未命名";
        String author = stripCountryTag(field(head, "作者"));
        if (author.isEmpty()) author = stripCountryTag(fromName[1]);
        if (author.isEmpty()) author = "未知作者";
        String[] lines = all.split("\n", -1);
        return new TxtBook(title, author, buildText(lines, findReadingStart(lines)));
    }

    /** Visible stack thickness in dp: grows quickly for short books, saturates for long ones; clamped to 8..34. */
    static float thicknessDp(int readableChars) {
        double fill = 1 - Math.exp(-Math.max(0, readableChars) / 150000.0);
        return (float) Math.max(8, Math.min(34, 8 + 26 * fill));
    }

    static String decode(byte[] data) {
        int n = data.length;
        if (n >= 2 && (data[0] & 0xff) == 0xFF && (data[1] & 0xff) == 0xFE) return new String(data, 2, n - 2, StandardCharsets.UTF_16LE);
        if (n >= 2 && (data[0] & 0xff) == 0xFE && (data[1] & 0xff) == 0xFF) return new String(data, 2, n - 2, StandardCharsets.UTF_16BE);
        int offset = (n >= 3 && (data[0] & 0xff) == 0xEF && (data[1] & 0xff) == 0xBB && (data[2] & 0xff) == 0xBF) ? 3 : 0;
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(data, offset, n - offset)).toString();
        } catch (CharacterCodingException notUtf8) {
            return new String(data, offset, n - offset, fallbackCharset());
        }
    }

    /** GB18030 when the platform provides it, GBK otherwise; a few Android builds omit the former. */
    private static Charset fallbackCharset() {
        for (String name : new String[]{"GB18030", "GBK"}) {
            try {
                if (Charset.isSupported(name)) return Charset.forName(name);
            } catch (IllegalArgumentException ignored) {
                // Fall through to the next candidate.
            }
        }
        return StandardCharsets.ISO_8859_1;
    }

    private static String normalize(String s) {
        return s.replace("\r\n", "\n").replace('\r', '\n').replace("\u0000", "");
    }

    private static String field(String head, String label) {
        Matcher m = Pattern.compile("(?m)^[ \\t\\u3000]*" + label + "[ \\t\\u3000]*[：:][ \\t\\u3000]*(.*)$").matcher(head);
        return m.find() ? strip(m.group(1)) : "";
    }

    private static String stripCountryTag(String author) {
        return strip(COUNTRY_TAG.matcher(author).replaceFirst(""));
    }

    /** Parses "title - author.txt"; the title falls back to the bare file name. */
    private static String[] fromFileName(String sourceName) {
        String name = sourceName == null ? "" : sourceName;
        name = name.substring(Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\')) + 1);
        int dot = name.lastIndexOf('.');
        if (dot > 0) name = name.substring(0, dot);
        int separator = name.indexOf(" - ");
        if (separator > 0) return new String[]{strip(name.substring(0, separator)), strip(name.substring(separator + 3))};
        return new String[]{strip(name), ""};
    }

    /**
     * First standalone part/chapter marker that is not part of a table of contents; otherwise the
     * line after the leading book-info block. Scans further than the metadata window so a long
     * site preamble does not swallow the first chapter.
     */
    private static int findReadingStart(String[] lines) {
        int seen = 0;
        int afterInfo = 0;
        boolean inInfo = true;
        for (int i = 0; i < lines.length && seen < SCAN_CHARS; i++) {
            String line = strip(lines[i]);
            seen += lines[i].length() + 1;
            if (line.isEmpty()) continue;
            if (isTocMarker(line)) {
                int j = i + 1;
                while (j < lines.length && isTocEntry(strip(lines[j]))) j++;
                return j < lines.length ? j : afterInfo;
            }
            if (line.length() <= 50 && HEADING.matcher(line).matches()) return i;
            if (inInfo) {
                if (isInfoLine(line)) afterInfo = i + 1;
                else inInfo = false;
            }
        }
        return afterInfo;
    }

    private static boolean isTocMarker(String line) {
        String compact = line.replace(" ", "").replace("\u3000", "").toLowerCase(Locale.ROOT);
        return compact.equals("目录") || compact.equals("contents") || compact.equals("目次");
    }

    /** A table-of-contents row: blank, a bare page number, a trailing-page-numbered heading, or "1. 标题". */
    private static boolean isTocEntry(String line) {
        if (line.isEmpty()) return true;
        if (TOC_PAGE_NOISE.matcher(line).matches()) return true;
        String withoutPage = TOC_TRAILING_PAGE.matcher(line).replaceFirst("").trim();
        if (!withoutPage.isEmpty() && withoutPage.length() <= 50 && HEADING.matcher(withoutPage).matches()) return true;
        return TOC_NUMBERED.matcher(line).matches();
    }

    private static boolean isInfoLine(String line) {
        if (line.startsWith("版权所有") || line.startsWith("侵权") || line.startsWith("免责声明")) return true;
        if (line.length() > 60) return false;
        return INFO_LINE.matcher(line).matches();
    }

    private static String buildText(String[] lines, int first) {
        StringBuilder out = new StringBuilder();
        for (int i = first; i < lines.length; i++) {
            String line = strip(lines[i]);
            if (line.isEmpty()) continue;
            if (out.length() > 0) out.append('\n');
            if (line.length() > 50 || !HEADING.matcher(line).matches()) out.append(INDENT);
            out.append(line);
        }
        return out.toString();
    }

    private static boolean isBlank(char c) {
        return Character.isWhitespace(c) || Character.isSpaceChar(c)
                || c == '\uFEFF' || c == '\u200B';
    }

    private static String strip(String s) {
        int a = 0, b = s.length();
        while (a < b && isBlank(s.charAt(a))) a++;
        while (b > a && isBlank(s.charAt(b - 1))) b--;
        return s.substring(a, b);
    }
}
