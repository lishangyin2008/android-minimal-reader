package com.quietreader.app;

import java.util.List;

import org.json.JSONArray;
import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

/**
 * Deterministic end-to-end tests for Legado default HTML rules (class.x / id.x / tag.a chains):
 * real importer ({@code SourceRepository.parseImport}) -> stored rule -> evaluation on jsoup HTML,
 * via the same Rule paths SourceClient uses (select for lists, apply for values, extractContentText
 * for the body). No network, no Context, no disk.
 */
public final class LegadoDefaultRuleTest {
    static int checks;
    static int fails;

    static void check(boolean ok, String name) {
        checks++;
        if (!ok) {
            fails++;
            System.out.println("FAIL " + name);
        }
    }

    static void eq(String name, Object expected, Object actual) {
        check(expected == null ? actual == null : expected.equals(actual),
                name + " expected=[" + expected + "] actual=[" + actual + "]");
    }

    /** A Legado source whose rules are overridable; every other field is valid and fixed. */
    static JSONObject legado(String list, String name, String bookUrl, String chapterList, String chapterName,
            String chapterUrl, String content) throws Exception {
        return new JSONObject()
                .put("bookSourceName", "默认规则站").put("bookSourceUrl", "https://example.org")
                .put("bookSourceType", 0).put("enabled", true).put("searchUrl", "/s?q={{key}}")
                .put("ruleSearch", new JSONObject().put("bookList", list).put("name", name).put("bookUrl", bookUrl))
                .put("ruleToc", new JSONObject().put("chapterList", chapterList).put("chapterName", chapterName)
                        .put("chapterUrl", chapterUrl))
                .put("ruleContent", new JSONObject().put("content", content));
    }

    static JSONObject basic() throws Exception {
        return legado("class.item", "tag.h3@text", "tag.a@href", "class.chapters@tag.li",
                "text", "tag.a@href", "id.body");
    }

    static BookSource imp(JSONObject json) throws Exception {
        return SourceRepository.parseImport(json.toString()).get(0);
    }

    static void reject(String name, String json, String... fragments) {
        try {
            SourceRepository.parseImport(json);
            check(false, name + " 应被拒绝却被导入");
        } catch (SourceRuleException expected) {
            for (String fragment : fragments) {
                check(expected.getMessage().contains(fragment),
                        name + " 消息应包含「" + fragment + "」，实际：" + expected.getMessage());
            }
        }
    }

    static List<String> texts(Elements els) {
        List<String> out = new java.util.ArrayList<>();
        for (Element e : els) out.add(e.text());
        return out;
    }

    static String values(String rule, String html) throws Exception {
        LegadoDefaultRule r = LegadoDefaultRule.parse(rule);
        return r.values(Jsoup.parse(html).body()).toString();
    }

    static void classIdTagAndChain() throws Exception {
        String html = "<div class=\"item big\"><h3>书甲</h3><a href=\"/b/1\">甲</a></div>"
                + "<div class=\"item\"><h3>书乙</h3><a href=\"/b/2\">乙</a></div><div id=\"x\"><p>P1</p></div>";
        BookSource s = imp(basic());
        Document doc = Jsoup.parse(html, "https://example.org/s?q=1");
        Elements rows = s.search.list.select(doc);
        eq("class 多值类名匹配 2 行", 2, rows.size());
        eq("canonical 持久化", "legado:class.item", s.search.list.raw());
        eq("tag 文本", "书甲", s.search.title.apply(rows.get(0), "https://example.org/s"));
        eq("tag 链接按页面解析", "https://example.org/b/2", s.search.detailUrl.apply(rows.get(1),
                "https://example.org/s"));
        eq("id 步骤", "[P1]", values("id.x@tag.p@text", html));
        eq("两步链", "[书甲, 书乙]", values("class.item@tag.h3@text", html));
        eq("三步链 + 属性", "[/b/1, /b/2]", values("tag.body@class.item@tag.a@href", html));
        eq("属性重复被去重", "[/b/1]", values("tag.a@href",
                "<a href=\"/b/1\">1</a><a href=\"/b/1\">2</a>"));
        eq("空白属性被跳过", "[/z]", values("tag.a@href", "<a href=\" \">1</a><a href=\"/z\">2</a><a>3</a>"));
        eq("文本为空被跳过", "[b]", values("tag.p@text", "<p></p><p>b</p>"));
        // jsoup getElementsByClass includes the context element itself when it matches.
        eq("同类嵌套都命中", 2, Jsoup.parse("<div class=a><div class=a>x</div></div>").select("div").size()
                == 2 ? LegadoDefaultRule.parse("class.a").elements(
                        Jsoup.parse("<div class=a><div class=a>x</div></div>")).size() : -1);
    }

    static void indexSemantics() throws Exception {
        String html = "<div class=box><a href=/1>1</a><a href=/2>2</a><a href=/3>3</a></div>"
                + "<div class=box><a href=/4>4</a><a href=/5>5</a></div>";
        eq("子步索引按每个父元素：tag.a.0", "[/1, /4]", values("class.box@tag.a.0@href", html));
        eq("子步索引按每个父元素：tag.a.1", "[/2, /5]", values("class.box@tag.a.1@href", html));
        eq("越界只在该父元素内忽略", "[/3]", values("class.box@tag.a.2@href", html));
        eq("父步索引", "[/1, /2, /3]", values("class.box.0@tag.a@href", html));
        eq("父步 1", "[/4, /5]", values("class.box.1@tag.a@href", html));
        eq("两处索引", "[/5]", values("class.box.1@tag.a.1@href", html));
        eq("索引 0 起算", "[1]", values("tag.a.0@text", html.replace("<div class=box>", "<div>")));
        eq("全局越界为空", "[]", values("tag.a.9@href", html));
        eq("父步越界为空", "[]", values("class.box.2@tag.a@href", html));
        eq("不存在的类为空", "[]", values("class.none@tag.a@href", html));
        // The rows of a list rule honour the same per-parent rule.
        BookSource s = imp(legado("class.box@tag.a.0", "text", "href", "class.box@tag.a.1", "text", "href", "id.body"));
        Document doc = Jsoup.parse(html, "https://example.org/");
        eq("列表规则按父元素取索引", "[1, 4]", texts(s.search.list.select(doc)).toString());
        eq("目录列表同理", "[2, 5]", texts(s.toc.list.select(doc)).toString());
    }

    static void selfAndLinks() throws Exception {
        BookSource s = imp(basic());
        Document doc = Jsoup.parse("<ul class=chapters><li><a href=\"/c/1.html\">第一章</a></li>"
                + "<li><a href=\"c/2.html\">第二章</a></li><li>无链接</li></ul>", "https://example.org/book/9/");
        Elements rows = s.toc.list.select(doc);
        eq("目录行数", 3, rows.size());
        eq("text 终点取当前元素自身", "第一章", s.toc.title.apply(rows.get(0), "https://example.org/book/9/"));
        eq("绝对路径链接", "https://example.org/c/1.html", s.toc.url.apply(rows.get(0), "https://example.org/book/9/"));
        eq("相对路径链接", "https://example.org/book/9/c/2.html", s.toc.url.apply(rows.get(1),
                "https://example.org/book/9/"));
        eq("缺少链接返回空串", "", s.toc.url.apply(rows.get(2), "https://example.org/book/9/"));
        // self extraction: terminal only, applied to the row element
        BookSource self = imp(legado("class.item", "text", "href", "tag.a", "text", "href", "id.body"));
        Element a = Jsoup.parse("<a href=\"/u\">标题</a>", "https://example.org/").selectFirst("a");
        eq("自身 text", "标题", self.toc.title.apply(a, "https://example.org/"));
        eq("自身 href", "https://example.org/u", self.toc.url.apply(a, "https://example.org/"));
        eq("无匹配规则不抛错", "", s.search.title.apply(Jsoup.parse("<p>x</p>").body(), "https://example.org/"));
        eq("缺少可选规则为空", "", s.search.author.apply(Jsoup.parse("<p>x</p>").body(), "https://example.org/"));
        check(!s.search.author.isConfigured(), "缺少可选 author 仍为未配置");
    }
    static void body() throws Exception {
        String p1 = "第一段内容足够长用来通过最短正文检查。", p2 = "第二段内容同样足够长，保持独立段落。";
        BookSource s = imp(basic());
        Document doc = Jsoup.parse("<div id=body><p>" + p1 + "</p><script>bad()</script><div><p>" + p2
                + "</p></div>第三段直接文本，也要保留下来。<br>第四行在换行之后。</div>");
        String text = SourceClient.extractContentText(s.content.text, doc);
        eq("正文多行保留", p1 + "\n" + p2 + "\n第三段直接文本，也要保留下来。\n第四行在换行之后。", text);
        check(!text.contains("bad()"), "正文丢弃 script");
        BookSource multi = imp(legado("class.item", "text", "href", "class.chapters@tag.li", "text", "href",
                "class.c@tag.div"));
        Document nested = Jsoup.parse("<div class=c><div>" + p1 + "<div>" + p2 + "</div></div></div>"
                + "<div class=c><div>第三容器的段落也要进入正文。</div></div>");
        String merged = SourceClient.extractContentText(multi.content.text, nested);
        eq("嵌套容器不重复", p1 + "\n" + p2 + "\n第三容器的段落也要进入正文。", merged);
        BookSource suffix = imp(legado("class.item", "text", "href", "class.chapters@tag.li", "text", "href",
                "id.body@text"));
        eq("正文 @text 结尾被规范化", "legado:id.body", suffix.content.text.raw());
        try {
            SourceClient.extractContentText(s.content.text, Jsoup.parse("<p>" + p1 + "</p>"));
            check(false, "正文无匹配应报错");
        } catch (SourceRuleException expected) {
            check(expected.getMessage().contains("没有匹配"), "正文无匹配消息：" + expected.getMessage());
        }
    }

    static void exportReimport() throws Exception {
        JSONObject json = legado("class.item@tag.div.1", "tag.h3.0@text", "tag.a@href",
                "class.chapters@tag.li", "text", "href", "id.body");
        json.put("enabled", false);
        BookSource a = imp(json);
        check(!a.enabled, "停用状态保留");
        String exported = new JSONObject().put("sources", new JSONArray().put(a.toJson())).toString();
        check(!exported.contains("bookSourceUrl"), "导出为原生格式");
        BookSource b = SourceRepository.parseImport(exported).get(0);
        eq("id 稳定", a.id, b.id);
        check(!b.enabled, "重新导入仍停用");
        eq("导出文本一致", a.toJson().toString(), b.toJson().toString());
        eq("指纹一致", SourceClient.ruleFingerprint(a), SourceClient.ruleFingerprint(b));
        eq("重导后列表规则", "legado:class.item@tag.div.1", b.search.list.raw());
        eq("重导后 toc.url", "legado:href", b.toc.url.raw());
        BookSource other = imp(legado("class.item@tag.div.0", "tag.h3.0@text", "tag.a@href",
                "class.chapters@tag.li", "text", "href", "id.body"));
        check(!SourceClient.ruleFingerprint(a).equals(SourceClient.ruleFingerprint(other)), "改索引改指纹");
        eq("同址同 id", a.id, other.id);
    }

    static void rejections() throws Exception {
        String[][] bad = {
            {"ruleSearch.bookList", "class.item.-1", "负数"}, {"ruleSearch.bookList", "class.item@tag.a[0]", "[..]"},
            {"ruleSearch.bookList", "tag.a[0:2]", "[..]"}, {"ruleSearch.bookList", "tag.a!0", "!"},
            {"ruleSearch.bookList", "tag.a.0:2", "区间"}, {"ruleSearch.bookList", "tag.a.0.1", "tag.a.0.1"},
            {"ruleSearch.bookList", "children", "children"}, {"ruleSearch.bookList", "text.abc", "text.abc"},
            {"ruleSearch.bookList", "div.a > p", "div.a > p"}, {"ruleSearch.bookList", "class.a@@tag.b", "空步骤"},
            {"ruleSearch.bookList", "class.a@text", "列表规则"}, {"ruleSearch.bookList", "class.a.99999", "不支持的 Legado 默认规则写法"},
            {"ruleSearch.name", "class.a@tag.b", "显式的结尾"}, {"ruleSearch.name", "tag.b@ownText", "ownText"},
            {"ruleSearch.name", "tag.b@html", "html"}, {"ruleSearch.name", "tag.b@textNodes", "textNodes"},
            {"ruleSearch.name", "tag.b@Text", "Text"}, {"ruleSearch.name", "tag.b@href##x", "##"},
            {"ruleSearch.name", "tag.a@text||tag.b@text", "||"}, {"ruleSearch.name", "tag.b@href@js:1", "JavaScript"},
            {"ruleContent.content", "id.body@href", "text"}, {"ruleContent.content", "text", "步骤"},
            {"ruleContent.content", "id.body.-2", "负数"},
        };
        for (String[] c : bad) {
            JSONObject json = basic();
            String[] parts = c[0].split("\\.");
            json.getJSONObject(parts[0]).put(parts[1], c[1]);
            reject(c[0] + "=" + c[1], json.toString(), c[0], c[2]);
        }
    }

    static void atomicAndRegression() throws Exception {
        JSONObject good = basic();
        JSONObject bad = basic().put("bookSourceUrl", "https://other.example");
        bad.getJSONObject("ruleToc").put("chapterName", "tag.a.-1@text");
        eq("单个有效", 1, SourceRepository.parseImport(new JSONArray().put(good).toString()).size());
        reject("批量含坏项整体失败", new JSONArray().put(good).put(bad).toString(), "ruleToc.chapterName");
        JSONObject css = basic();
        css.getJSONObject("ruleSearch").put("bookList", "@css:div.item").put("name", "@css:h3@text");
        BookSource mixed = imp(css);
        eq("@css 仍为原生 CSS", "div.item", mixed.search.list.raw());
        check(mixed.search.list.chain == null, "@css 无 chain");
        eq("@css 取值", "书", mixed.search.title.apply(Jsoup.parse("<div class=item><h3>书</h3></div>")
                .selectFirst("div.item"), "https://example.org/"));
        eq("@css 与默认规则可混用", "legado:class.chapters@tag.li", mixed.toc.list.raw());
        BookSource nat = SourceRepository.parseImport(new String(java.nio.file.Files.readAllBytes(
                java.nio.file.Paths.get("tests/fixtures/example-source.json")), "UTF-8")).get(0);
        check(nat.search.list.chain == null && nat.toc.list.chain == null && nat.content.text.chain == null,
                "原生示例书源不含 chain");
        BookSource nativeAgain = SourceRepository.parseImport(nat.toJson().toString()).get(0);
        eq("原生往返", nat.toJson().toString(), nativeAgain.toJson().toString());
    }

    public static void main(String[] args) throws Exception {
        classIdTagAndChain();
        indexSemantics();
        selfAndLinks();
        body();
        exportReimport();
        rejections();
        atomicAndRegression();
        System.out.println("LegadoDefaultRuleTest: 检查 " + checks + " 项，失败 " + fails + " 项");
        if (fails > 0) throw new AssertionError(fails + " 项检查失败");
    }
}
