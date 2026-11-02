package com.quietreader.app;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.json.JSONObject;

/**
 * SourceLibrary 的纯 Java 测试：换源锚点、本地章节数、待恢复更新日志。不用 Context，不碰磁盘。
 *
 * <pre>
 * javac -encoding UTF-8 -cp research/compose/json-20250517.jar:research/compose/jsoup-1.21.2.jar:&lt;android.jar&gt; \
 *       -d out app/src/main/java/com/quietreader/app/SourceLibrary.java \
 *             app/src/main/java/com/quietreader/app/SourceRuleException.java \
 *             app/src/main/java/com/quietreader/app/BookSource.java \
 *             app/src/main/java/com/quietreader/app/SourceClient.java tests/SourceLibraryTest.java
 * java -cp out:research/compose/json-20250517.jar:research/compose/jsoup-1.21.2.jar:&lt;android.jar&gt; \
 *      com.quietreader.app.SourceLibraryTest
 * </pre>
 */
public final class SourceLibraryTest {
    static int checks;
    static int fails;

    static void check(boolean ok, String name) {
        checks++;
        if (!ok) {
            fails++;
            System.out.println("FAIL " + name);
        }
    }

    static SourceClient.Chapter ch(String title, String url) {
        return new SourceClient.Chapter(title, url);
    }

    static List<SourceClient.Chapter> toc(String prefix, int from, int to) {
        List<SourceClient.Chapter> out = new ArrayList<>();
        for (int i = from; i <= to; i++) out.add(ch("第" + i + "章 标题" + i, prefix + i));
        return out;
    }

    static SourceLibrary.NetBook book(List<SourceClient.Chapter> imported) {
        return new SourceLibrary.NetBook(7L, "a", "https://a/book", "书", "作者", imported,
                imported.size(), SourceLibrary.lastTitleOf(imported), null, 1L);
    }

    public static void main(String[] args) throws Exception {
        // ---- switch anchor: last really imported chapter must exist exactly once
        SourceLibrary.NetBook b = book(toc("a/", 1, 10));
        SourceLibrary.SwitchPlan ok = SourceLibrary.planSwitch(b, toc("b/", 1, 15));
        check(ok.ok, "switch ok when tail matches");
        check(ok.pending.size() == 5, "pending after anchor = 5");
        check(ok.importedAfter.size() == 10, "importedAfter = prefix through anchor");

        // tail missing in new toc but earlier chapters match: must refuse, not fall back
        SourceLibrary.SwitchPlan miss = SourceLibrary.planSwitch(b, toc("b/", 1, 9));
        check(!miss.ok, "refuse when last imported chapter is absent");
        check(miss.message.contains("第10章"), "refusal names the missing tail");
        check(miss.pending.isEmpty() && miss.importedAfter.isEmpty(), "refused plan carries no chapters");

        // ambiguous tail
        List<SourceClient.Chapter> dup = toc("b/", 1, 12);
        dup.add(ch("第10章 标题10", "b/dup"));
        check(!SourceLibrary.planSwitch(b, dup).ok, "refuse ambiguous duplicate tail");

        // ---- local count survives a switch, even when the new catalog prefix is shorter / longer
        SourceLibrary.NetBook shortPrefix = book(toc("a/", 1, 10));
        List<SourceClient.Chapter> newToc = new ArrayList<>(toc("b/", 1, 3)); // anchor at index 3 only
        newToc.add(ch("第10章 标题10", "b/x10"));
        newToc.addAll(toc("b/", 11, 12));
        SourceLibrary.SwitchPlan p2 = SourceLibrary.planSwitch(shortPrefix, newToc);
        check(p2.ok, "switch to shorter-prefix toc ok");
        check(p2.importedAfter.size() == 4, "catalog prefix is 4 long");
        SourceLibrary.NetBook switched = new SourceLibrary.NetBook(7L, "b", "https://b/book", "书", "作者",
                p2.importedAfter, shortPrefix.localCount, shortPrefix.lastLocalTitle, null, 2L);
        check(switched.chapters.size() == 4, "chapters list is the new prefix");
        check(switched.localCount == 10, "localCount unchanged by switch");
        check(switched.lastLocalTitle.equals("第10章 标题10"), "anchor title unchanged by switch");
        // switching again still anchors on the real last chapter, not on the 4-long prefix
        check(SourceLibrary.planSwitch(switched, newToc).ok, "second switch anchors on real tail");
        check(SourceLibrary.newChapters(switched, newToc).size() == 2, "newChapters = toc minus known urls");

        // ---- pending journal
        List<SourceClient.Chapter> got = Arrays.asList(ch("第11章 标题11", "a/11"), ch("第12章 标题12", "a/12"));
        SourceLibrary.NetBook staged = b.withPending(got, "\n\n第11章 标题11\nx\n\n第12章 标题12\ny\n\n");
        check(staged.pending != null && staged.localCount == 10 && staged.chapters.size() == 10,
                "staging changes neither count nor chapters");
        check(!SourceLibrary.planSwitch(staged, toc("b/", 1, 15)).ok, "no switch while pending");
        boolean second = false;
        try {
            staged.withPending(got, "z");
        } catch (SourceRuleException expected) {
            second = true;
        }
        check(second, "second batch refused while one is pending");

        // round trip through JSON keeps the exact payload (restart / reopen)
        SourceLibrary.NetBook reread = SourceLibrary.fromJson(new JSONObject(SourceLibrary.toJson(staged).toString()));
        check(reread != null && reread.pending != null, "pending survives JSON");
        check(reread.pending.text.equals(staged.pending.text), "pending text byte-identical after reload");
        check(reread.pending.titles().equals(Arrays.asList("第11章 标题11", "第12章 标题12")), "pending titles survive");

        // replaying twice yields the same payload; commit is what changes the count
        SourceLibrary.NetBook done = reread.committed();
        check(done.pending == null, "commit clears journal");
        check(done.localCount == 12 && done.chapters.size() == 12, "commit adds actual appended count");
        check(done.lastLocalTitle.equals("第12章 标题12"), "commit moves tail");
        check(done.committed() == done, "commit with nothing pending is a no-op");

        // after a switch, commit grows localCount by the batch, not by catalog size
        SourceLibrary.NetBook stagedAfterSwitch = switched.withPending(got, "t");
        SourceLibrary.NetBook c2 = stagedAfterSwitch.committed();
        check(c2.localCount == 12, "localCount 10 + 2 after switch");

        // size guard
        boolean tooBig = false;
        try {
            b.withPending(got, new String(new char[SourceLibrary.MAX_PENDING_CHARS + 1]).replace('\0', 'x'));
        } catch (SourceRuleException expected) {
            tooBig = true;
        }
        check(tooBig, "oversized pending refused");

        // malformed pending must not be dropped silently
        JSONObject bad = SourceLibrary.toJson(staged);
        bad.getJSONObject("pending").remove("text");
        boolean threw = false;
        try {
            SourceLibrary.fromJson(bad);
        } catch (org.json.JSONException expected) {
            threw = true;
        }
        check(threw, "malformed pending makes the record unreadable instead of dropping it");

        // ---- legacy JSON (no localCount / lastLocalTitle / pending)
        JSONObject legacy = SourceLibrary.toJson(b);
        legacy.remove("localCount");
        legacy.remove("lastLocalTitle");
        SourceLibrary.NetBook old = SourceLibrary.fromJson(legacy);
        check(old.localCount == 10, "legacy localCount defaults to chapters.size");
        check(old.lastLocalTitle.equals("第10章 标题10"), "legacy tail defaults to last chapter");
        check(old.pending == null, "legacy has no pending");

        System.out.println(checks + " checks, " + fails + " failed");
        if (fails > 0) System.exit(1);
    }
}
