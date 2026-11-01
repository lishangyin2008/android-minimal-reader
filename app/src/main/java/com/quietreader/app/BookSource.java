package com.quietreader.app;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Decoded TXT content and the small amount of presentation metadata needed by the app. */
final class BookSource {
    static final BookSource LOADING = new BookSource("正在读取", "本地 TXT", "", 0, true);
    static final BookSource ERROR = new BookSource("无法打开书籍", "请稍后重试", "", 0, true);

    private static final Pattern PART_MARKER = Pattern.compile(
            "(?m)^[\\t \\u3000]*(?:第[0-9一二三四五六七八九十百千万零〇两]+"
                    + "[卷部篇章回节]|序章|楔子|引子|前言)[\\t \\u3000]+[^\\r\\n]+$");
    private static final Pattern COUNTRY_TAG = Pattern.compile(
            "^[\\t \\u3000]*[\\[【(（][^\\]】)）]{1,12}[\\]】)）][\\t \\u3000]*");

    final String title;
    final String author;
    final String text;
    final int readableCharacterCount;
    final boolean placeholder;

    private BookSource(String title, String author, String text, int readableCharacterCount,
                       boolean placeholder) {
        this.title = title;
        this.author = author;
        this.text = text;
        this.readableCharacterCount = readableCharacterCount;
        this.placeholder = placeholder;
    }

    static BookSource decode(byte[] bytes, String sourceName) {
        String raw = decodeText(bytes);
        String title = leadingField(raw, "书名");
        String author = leadingField(raw, "作者");
        String[] fallback = metadataFromFilename(sourceName);
        if (title.length() == 0) title = fallback[0];
        if (author.length() == 0) author = fallback[1];
        if (title.length() == 0) title = "未命名书籍";
        if (author.length() == 0) author = "未知作者";
        author = COUNTRY_TAG.matcher(author).replaceFirst("").trim();

        String readable = stripPreamble(raw);
        return new BookSource(title, author, readable, countReadableCharacters(readable), false);
    }

    float thicknessDp() {
        if (readableCharacterCount <= 0) return 8f;
        double size = Math.log1p(readableCharacterCount) / Math.log1p(1_000_000d);
        double shaped = Math.sqrt(Math.max(0d, Math.min(1d, size)));
        return (float)(8d + 26d * shaped);
    }

    private static String decodeText(byte[] bytes) {
        if (bytes == null || bytes.length == 0) return "";
        int start = bytes.length >= 3
                && (bytes[0] & 0xff) == 0xef
                && (bytes[1] & 0xff) == 0xbb
                && (bytes[2] & 0xff) == 0xbf ? 3 : 0;
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes, start, bytes.length - start))
                    .toString();
        } catch (CharacterCodingException ignored) {
            return new String(bytes, start, bytes.length - start, Charset.forName("GB18030"));
        }
    }

    private static String leadingField(String text, String name) {
        int limit = Math.min(text.length(), 32_768);
        String header = text.substring(0, limit);
        Matcher matcher = Pattern.compile("(?m)^[\\t \\u3000]*" + name
                + "[\\t \\u3000]*[：:][\\t \\u3000]*(.+?)[\\t \\u3000]*\\r?$").matcher(header);
        return matcher.find() ? matcher.group(1).trim() : "";
    }

    private static String[] metadataFromFilename(String sourceName) {
        if (sourceName == null) return new String[]{"", ""};
        String name = sourceName;
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        if (slash >= 0) name = name.substring(slash + 1);
        int dot = name.lastIndexOf('.');
        if (dot > 0) name = name.substring(0, dot);
        int separator = name.indexOf(" - ");
        if (separator <= 0 || separator + 3 >= name.length()) return new String[]{"", ""};
        return new String[]{name.substring(0, separator).trim(),
                name.substring(separator + 3).trim()};
    }

    private static String stripPreamble(String text) {
        int start = text.startsWith("\ufeff") ? 1 : 0;
        Matcher marker = PART_MARKER.matcher(text);
        if (marker.find(start)) start = marker.start();
        return text.substring(start).trim();
    }

    private static int countReadableCharacters(String text) {
        int count = 0;
        for (int i = 0; i < text.length();) {
            int codePoint = text.codePointAt(i);
            if (!Character.isWhitespace(codePoint) && !Character.isISOControl(codePoint)) count++;
            i += Character.charCount(codePoint);
        }
        return count;
    }
}
