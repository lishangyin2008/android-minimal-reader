package com.quietreader.app;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.List;

import org.json.JSONArray;
import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

/**
 * Legado 基础兼容的本地确定性测试：走真实导入解析路径 {@code SourceRepository.parseImport}
 * （与 {@code importJson} 共用），不联网、不用 Context、不碰磁盘。
 *
 * <p>覆盖：Legado 对象/数组/信封导入与字段映射、模板转换、身份稳定、导出再导入、
 * 不支持语法的字段级拒绝、批量全有或全无，以及旧原生格式回归。</p>
 *
 * <pre>
 * javac -encoding UTF-8 -cp research/compose/json-20250517.jar:research/compose/jsoup-1.21.2.jar:&lt;android.jar&gt; \
 *       -d out app/src/main/java/com/quietreader/app/{BookSource,LegadoSourceMapper,SourceRepository,SourceRuleException}.java \
 *       tests/LegadoCompatTest.java
 * java -cp out:research/compose/json-20250517.jar:research/compose/jsoup-1.21.2.jar:&lt;android.jar&gt; \
 *      com.quietreader.app.LegadoCompatTest
 * </pre>
 */
public final class LegadoCompatTest {
    static int checks;
    static int fails;
    static String legadoText;
    static String nativeText;

    static void check(boolean ok, String name) {
        checks++;
        if (!ok) {
            fails++;
            System.out.println("FAIL " + name);
        }
    }

    static void eq(String name, Object expected, Object actual) {
        boolean same = expected == null ? actual == null : expected.equals(actual);
        check(same, name + " expected=[" + expected + "] actual=[" + actual + "]");
    }

    static JSONObject legadoObject() throws Exception {
        return new JSONArray(legadoText).getJSONObject(0);
    }

    /** Expects the import to be refused with a message containing every fragment. */
    static void reject(String name, String json, String... fragments) {
        try {
            SourceRepository.parseImport(json);
            check(false, name + " 应被拒绝却被导入");
        } catch (SourceRuleException expected) {
            String message = expected.getMessage();
            for (String fragment : fragments) {
                check(message.contains(fragment), name + " 消息应包含「" + fragment + "」，实际：" + message);
            }
        }
    }

    static void rejectField(String name, String path, Object value, String... fragments) throws Exception {
        JSONObject source = legadoObject();
        String[] parts = path.split("\\.");
        JSONObject holder = source;
        for (int i = 0; i < parts.length - 1; i++) holder = holder.getJSONObject(parts[i]);
        holder.put(parts[parts.length - 1], value);
        reject(name, source.toString(), fragments);
    }

    public static void main(String[] args) throws Exception {
        legadoText = new String(Files.readAllBytes(Paths.get(
                args.length > 0 ? args[0] : "tests/fixtures/legado-basic.json")), StandardCharsets.UTF_8);
        nativeText = new String(Files.readAllBytes(Paths.get("tests/fixtures/example-source.json")),
                StandardCharsets.UTF_8);

        mapping();
        parsePathAgainstHtml();
        shapesAndIdentity();
        rejections();
        batchAtomicity();
        nativeRegression();

        System.out.println("LegadoCompatTest: 检查 " + checks + " 项，失败 " + fails + " 项");
        if (fails > 0) throw new AssertionError(fails + " 项检查失败");
    }

    static void mapping() throws Exception {
        List<BookSource> parsed = SourceRepository.parseImport(legadoText);
        eq("数组导入数量", 1, parsed.size());
        BookSource s = parsed.get(0);
        eq("名称", "示例 Legado 站点（example.org 演示规则）", s.name);
        eq("baseUrl", "https://example.org", s.baseUrl);
        check(s.enabled, "enabled 映射");
        eq("searchUrl 的 {{key}}/{{page}} 转换", "https://example.org/search?q={query}&page=1", s.searchUrlTemplate);
        eq("search.list", "div.result-list > div.result-item", s.search.list.raw());
        eq("search.title", "h3.result-title > a", s.search.title.raw());
        eq("search.author", "p.result-author", s.search.author.raw());
        eq("search.detailUrl", "h3.result-title > a@href", s.search.detailUrl.raw());
        eq("search.cover", "img.result-cover@src", s.search.cover.raw());
        eq("detail.tocUrl", "div.book-meta > a.toc-link@href", s.detail.tocUrl.raw());
        eq("toc.list", "ul.chapter-list > li", s.toc.list.raw());
        eq("toc.title", "a", s.toc.title.raw());
        eq("toc.url", "a@href", s.toc.url.raw());
        eq("content.text", "div#chapter-content", s.content.text.raw());
        check(s.searchUrl("中文 & x").contains("q=%E4%B8%AD%E6%96%87+%26+x"), "关键词仍按 UTF-8 编码");

        JSONObject disabled = legadoObject();
        disabled.put("enabled", false);
        check(!SourceRepository.parseImport(disabled.toString()).get(0).enabled, "enabled=false 映射");
    }

    static void parsePathAgainstHtml() throws Exception {
        BookSource s = SourceRepository.parseImport(legadoText).get(0);
        String page = "https://example.org/search?q=x&page=1";
        Document doc = Jsoup.parse("<div class=\"result-list\"><div class=\"result-item\">"
                + "<h3 class=\"result-title\"><a href=\"/book/9\">书甲</a></h3>"
                + "<p class=\"result-author\">作者甲</p><img class=\"result-cover\" src=\"/c/9.jpg\">"
                + "</div></div>", page);
        Element row = doc.select(s.search.list.selector).first();
        eq("导入后的搜索标题", "书甲", s.search.title.apply(row, page));
        eq("导入后的作者", "作者甲", s.search.author.apply(row, page));
        eq("导入后的详情链接", "https://example.org/book/9", s.search.detailUrl.apply(row, page));
        eq("导入后的封面", "https://example.org/c/9.jpg", s.search.cover.apply(row, page));

        String tocPage = "https://example.org/book/9";
        Document toc = Jsoup.parse("<ul class=\"chapter-list\"><li><a href=\"/r/1.html\">第一章</a></li>"
                + "<li><a href=\"/r/2.html\">第二章</a></li></ul>", tocPage);
        eq("目录行数", 2, toc.select(s.toc.list.selector).size());
        Element first = toc.select(s.toc.list.selector).first();
        eq("目录标题", "第一章", s.toc.title.apply(first, tocPage));
        eq("目录链接", "https://example.org/r/1.html", s.toc.url.apply(first, tocPage));
    }

    static void shapesAndIdentity() throws Exception {
        String single = legadoObject().toString();
        eq("单对象导入", 1, SourceRepository.parseImport(single).size());
        String envelope = new JSONObject().put("sources", new JSONArray(legadoText)).toString();
        eq("信封导入", 1, SourceRepository.parseImport(envelope).size());

        BookSource a = SourceRepository.parseImport(legadoText).get(0);
        BookSource b = SourceRepository.parseImport(single).get(0);
        eq("重复导入 id 稳定", a.id, b.id);

        // 导出（native 格式）再导入：id、地址、规则不变。
        String exported = new JSONObject().put("schema", 1)
                .put("sources", new JSONArray().put(a.toJson())).toString();
        BookSource again = SourceRepository.parseImport(exported).get(0);
        eq("导出再导入 id", a.id, again.id);
        eq("导出再导入 baseUrl", a.baseUrl, again.baseUrl);
        eq("导出再导入 搜索模板", a.searchUrlTemplate, again.searchUrlTemplate);
        eq("导出再导入 正文规则", a.content.text.raw(), again.content.text.raw());
        check(!a.toJson().toString().contains("bookSourceUrl"), "存储格式是原生格式，不保留 Legado 键");

        // 两个 Legado 书源（不同站点）同批导入，id 不同。
        JSONObject other = legadoObject();
        other.put("bookSourceUrl", "https://other.example.net");
        JSONArray two = new JSONArray().put(legadoObject()).put(other);
        List<BookSource> both = SourceRepository.parseImport(two.toString());
        eq("两个书源", 2, both.size());
        check(!both.get(0).id.equals(both.get(1).id), "不同站点 id 不同");
    }

    static void rejections() throws Exception {
        rejectField("search 列表 JS", "ruleSearch.bookList", "@js:result", "ruleSearch.bookList", "JavaScript");
        rejectField("search 标题 XPath", "ruleSearch.name", "//div[@class='a']/a/text()",
                "ruleSearch.name", "XPath");
        rejectField("search 列表 JSONPath", "ruleSearch.bookList", "$.data[*]", "ruleSearch.bookList", "JSONPath");
        rejectField("默认规则负数索引暂不支持", "ruleSearch.name", "class.item@tag.a.-1@text", "ruleSearch.name", "负数索引");
        rejectField("规则含 ## 正则", "ruleToc.chapterName", "@css:a@text##第|章", "ruleToc.chapterName", "##");
        rejectField("规则组合 &&", "ruleToc.chapterName", "@css:a@text&&@css:b@text", "ruleToc.chapterName", "&&");
        rejectField("规则内 {{}} 表达式", "ruleToc.chapterUrl", "@css:a@{{key}}", "ruleToc.chapterUrl", "JavaScript");
        rejectField("@ 链式步骤", "ruleToc.chapterUrl", "@css:li@tag.a@href", "ruleToc.chapterUrl", "@");
        rejectField("链接规则缺少显式属性", "ruleSearch.bookUrl", "@css:h3 > a", "ruleSearch.bookUrl", "@属性");
        rejectField("textNodes 不支持", "ruleSearch.name", "@css:h3@textNodes", "ruleSearch.name", "textNodes");
        rejectField("正文 @html 会改变含义", "ruleContent.content", "@css:div#c@html", "ruleContent.content", "@html");
        rejectField("正文分页", "ruleContent.nextContentUrl", "@css:a.next@href", "ruleContent.nextContentUrl");
        rejectField("正文 replaceRegex", "ruleContent.replaceRegex", "广告##", "ruleContent.replaceRegex");
        rejectField("目录分页", "ruleToc.nextTocUrl", "@css:a.more@href", "ruleToc.nextTocUrl");
        rejectField("目录 formatJs", "ruleToc.formatJs", "java.log(1)", "ruleToc.formatJs");
        rejectField("搜索 POST 选项", "searchUrl", "/s,{\"method\":\"POST\",\"body\":\"k={{key}}\"}",
                "searchUrl", "POST");
        rejectField("搜索 URL 脚本表达式", "searchUrl", "/s?q={{java.encodeURI(key)}}", "searchUrl", "{{");
        rejectField("搜索 URL <js>", "searchUrl", "/s?q={{key}}<js>1</js>", "searchUrl", "JavaScript");
        rejectField("登录", "loginUrl", "https://example.org/login", "loginUrl");
        rejectField("自定义请求头", "header", "{\"User-Agent\":\"x\"}", "header");
        rejectField("jsLib", "jsLib", "var a=1;", "jsLib");
        rejectField("非文本书源", "bookSourceType", 1, "bookSourceType");
        rejectField("http 站点不静默升级", "bookSourceUrl", "http://example.org", "HTTPS");
        rejectField("地址含 # 注释", "bookSourceUrl", "https://example.org#note", "bookSourceUrl", "#");
        rejectField("字段类型错误", "ruleSearch.name", 5, "ruleSearch.name", "字符串");

        JSONObject noToc = legadoObject();
        noToc.remove("ruleToc");
        reject("缺少目录规则", noToc.toString(), "ruleToc");
    }

    static void batchAtomicity() throws Exception {
        JSONObject bad = legadoObject();
        bad.put("bookSourceUrl", "https://bad.example.net");
        bad.put("bookSourceName", "bad.example.net");
        bad.getJSONObject("ruleSearch").put("bookList", "@js:1");
        JSONArray batch = new JSONArray().put(legadoObject()).put(bad);
        reject("批量中有一个不支持则整批拒绝", batch.toString(), "bad.example.net");
    }

    static void nativeRegression() throws Exception {
        BookSource s = SourceRepository.parseImport(nativeText).get(0);
        eq("原生 fixture id", "example-org-demo", s.id);
        eq("原生 search.list", "div.result-list > div.result-item", s.search.list.raw());
        eq("原生搜索地址", "https://example.org/search?q={query}&page=1", s.searchUrlTemplate);

        String exported = new JSONObject().put("schema", 1)
                .put("sources", new JSONArray().put(s.toJson())).toString();
        BookSource again = SourceRepository.parseImport(exported).get(0);
        eq("原生导出再导入 id", s.id, again.id);

        JSONObject post = new JSONObject(nativeText);
        post.getJSONObject("search").put("method", "POST");
        reject("原生 POST 仍被拒绝", post.toString(), "POST");

        JSONObject noBase = new JSONObject(nativeText);
        noBase.remove("baseUrl");
        reject("原生缺 baseUrl 仍报原错误", noBase.toString(), "baseUrl");

        JSONObject nativeWithLegadoLookalike = new JSONObject(nativeText);
        nativeWithLegadoLookalike.put("bookSourceName", "附带的无关键");
        check(SourceRepository.parseImport(nativeWithLegadoLookalike.toString()).get(0).id.equals("example-org-demo"),
                "含 baseUrl/search 的对象始终按原生格式解析");
    }
}
