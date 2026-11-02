package com.quietreader.app;

import java.util.List;

public final class ChapterIndexTest {
    private static int checks;
    private static void check(boolean value) {
        checks++;
        if (!value) throw new AssertionError("ChapterIndex check " + checks);
    }
    public static void main(String[] args) throws Exception {
        String text = "序章\n　　第一章 这是正文，不应进入目录\n\n第一章 风起\n　　正文😀\nChapter IV The Sea\n尾声";
        List<ChapterIndex.Entry> entries = ChapterIndex.scan(text);
        check(entries.size() == 4);
        check(entries.get(0).offset == 0);
        check(entries.get(1).offset == text.indexOf("第一章 风起"));
        check(entries.get(2).offset == text.indexOf("Chapter IV"));
        check(entries.get(3).title.equals("尾声"));
        check(ChapterIndex.scan("").isEmpty());
        check(ChapterIndex.scan("\n\n　　普通正文\n").isEmpty());
        check(ChapterIndex.scan("第１２章 海\n第二部 山").size() == 2);
        check(ChapterIndex.scan("Chapterhouse is a word\n　　序言").isEmpty());
        check(ChapterIndex.scan("第一章 " + new String(new char[100]).replace('\0', '长')).isEmpty());
        for (ChapterIndex.Entry entry : entries) check(text.startsWith(entry.title, entry.offset));
        if (args.length > 0) {
            String[] names = {"星河邮差", "雨停之前", "山海小站", "风从麦田来", "一间修理铺", "月下观测手册"};
            for (String name : names) {
                byte[] bytes = java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(args[0], name + " - 纸间示例.txt"));
                TxtBook book = TxtBook.parse(bytes, name);
                List<ChapterIndex.Entry> sample = ChapterIndex.scan(book.text);
                check(sample.size() == 6);
                for (ChapterIndex.Entry entry : sample) check(book.text.startsWith(entry.title, entry.offset));
            }
        }
        System.out.println("ChapterIndex: " + checks + " checks passed");
    }
}
