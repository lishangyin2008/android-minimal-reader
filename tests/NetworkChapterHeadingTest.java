package com.quietreader.app;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Run at project root, using the real parser and chapter index (no Android stubs):
 * .tools/jdk/bin/javac.exe -encoding UTF-8 -d out tests/NetworkChapterHeadingTest.java app/src/main/java/com/quietreader/app/NetworkChapterHeading.java app/src/main/java/com/quietreader/app/TxtBook.java app/src/main/java/com/quietreader/app/ChapterIndex.java
 * .tools/jdk/bin/java.exe -Dfile.encoding=UTF-8 -cp out com.quietreader.app.NetworkChapterHeadingTest
 */
public final class NetworkChapterHeadingTest {
    private static int checks;

    private static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        check(NetworkChapterHeading.format("第一章标题", 1).equals("第一章 标题"), "Separate existing chapter number");
        check(NetworkChapterHeading.format("普通标题", 3).equals("第3章 普通标题"), "Add chapter number");
        check(NetworkChapterHeading.format(" \n\t　", 4).equals("第4章"), "Blank title");
        check(NetworkChapterHeading.format(null, 5).equals("第5章"), "Null title");
        check(NetworkChapterHeading.format("第一章\r\n标题\t续篇", 1).equals("第一章 标题 续篇"), "Single-line heading");
        check(NetworkChapterHeading.format("第１２卷标题", 1).equals("第１２卷 标题"), "Preserve recognized number and unit");
        String longTitle = repeat("长", 100);
        check(NetworkChapterHeading.format(longTitle, 2).equals("第2章 " + repeat("长", 38)), "Limit suffix to 38 code points");
        String[] originals = {"第一章标题", "第二章" + longTitle, "普通标题", "", "第五章\n跨行\t标题", repeat("😀", 60), "第九千九百九十九章" + longTitle};
        String[] bodies = {"甲章正文完整保留。", "乙章正文完整保留。", "丙章正文完整保留。", "丁章正文完整保留。", "戊章正文完整保留。", "己章正文完整保留。", "庚章正文完整保留。"};
        StringBuilder full = new StringBuilder("书名：网络标题测试\n作者：测试作者\n\n");
        String[] headings = new String[originals.length];
        for (int i = 0; i < originals.length; i++) {
            String original = originals[i];
            headings[i] = NetworkChapterHeading.format(original, i + 1);
            check(original.equals(originals[i]), "Original metadata preserved");
            check(headings[i].length() <= 50, "TxtBook UTF-16 heading bound");
            int space = headings[i].indexOf(' ');
            String tail = space < 0 ? "" : headings[i].substring(space + 1);
            check(tail.codePointCount(0, tail.length()) <= 38, "Suffix code-point bound");
            for (int p = 0; p < headings[i].length(); p++) {
                char c = headings[i].charAt(p);
                if (Character.isHighSurrogate(c)) {
                    check(p + 1 < headings[i].length() && Character.isLowSurrogate(headings[i].charAt(++p)), "No split surrogate");
                } else check(!Character.isLowSurrogate(c), "No lone low surrogate");
            }
            full.append(headings[i]).append('\n').append(bodies[i]).append("\n\n");
        }
        TxtBook book = TxtBook.parse(full.toString().getBytes(StandardCharsets.UTF_8), "fallback.txt");
        check(book.title.equals("网络标题测试"), "Parsed book title");
        check(book.author.equals("测试作者"), "Parsed author");
        List<ChapterIndex.Entry> chapters = ChapterIndex.scan(book.text);
        check(chapters.size() == headings.length, "Every chapter indexed: " + chapters.size());
        StringBuilder expected = new StringBuilder();
        for (int i = 0; i < headings.length; i++) {
            check(chapters.get(i).title.equals(headings[i]), "Heading unchanged through parser");
            check(book.text.startsWith(headings[i], chapters.get(i).offset), "Index offset points at heading");
            if (i > 0) expected.append('\n');
            expected.append(headings[i]).append("\n　　").append(bodies[i]);
        }
        check(book.text.equals(expected.toString()), "All body text survives with expected indentation and order");
        System.out.println("PASS NetworkChapterHeadingTest: " + checks + " checks; real TxtBook.parse + ChapterIndex.scan, " + chapters.size() + " chapters");
    }

    private static String repeat(String value, int count) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < count; i++) out.append(value);
        return out.toString();
    }
}