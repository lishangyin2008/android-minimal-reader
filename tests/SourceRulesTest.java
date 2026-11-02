package com.quietreader.app;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.json.JSONArray;
import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

/**
 * 书源引擎的纯 Java 单元测试：{@link BookSource} 的解析、规则求值、URL 编码与相对地址解析，
 * 以及 {@code SourceClient} / {@code SourceRepository} 里纯计算的辅助方法（正文提取、规则指纹、
 * 目录缓存上限、原子写入、导入身份冲突）。
 *
 * <p>不联网、不用真实 Android Context，只用 org.json 与 jsoup 两个 jar：</p>
 *
 * <pre>
 * javac -encoding UTF-8 -cp research/compose/jsoup-1.21.2.jar:research/compose/json-20250517.jar \
 *       -d out app/src/main/java/com/quietreader/app/BookSource.java \
 *             app/src/main/java/com/quietreader/app/SourceRuleException.java \
 *             app/src/main/java/com/quietreader/app/SourceClient.java \
 *             app/src/main/java/com/quietreader/app/SourceRepository.java \
 *             tests/SourceRulesTest.java
 * java -cp out:research/compose/jsoup-1.21.2.jar:research/compose/json-20250517.jar \
 *      com.quietreader.app.SourceRulesTest [tests/fixtures/example-source.json]
 * </pre>
 *
 * <p>{@code SourceClient} / {@code SourceRepository} 依赖 {@code android.content.Context}，编译它们
 * 需要 android.jar。若运行环境没有 android.jar，这两个类无法加载；本文用反射调用它们的纯计算方法，
 * 加载失败时明确打印 SKIP —— 这些项<b>没有</b>被验证，也不会被算作通过。</p>
 */
public final class SourceRulesTest {

    static int checks;
    static int fails;
    static int skips;
    static String fixtureText = "";

    static final Map<String, Class<?>> LOADED = new HashMap<>();
    static final Map<String, Class<?>> MISSING = new HashMap<>();

    // ------------------------------------------------------------- harness

    static void check(String name, boolean ok) {
        check(name, ok, "");
    }

    static void check(String name, boolean ok, String detail) {
        checks++;
        if (ok) {
            System.out.println("PASS  " + name);
        } else {
            fails++;
            System.out.println("FAIL  " + name + (detail == null || detail.isEmpty() ? "" : "  <-- " + vis(detail)));
        }
    }

    static void eq(String name, Object expected, Object actual) {
        boolean same = expected == null ? actual == null : expected.equals(actual);
        check(name, same, "expected=[" + vis(String.valueOf(expected)) + "] actual=[" + vis(String.valueOf(actual)) + "]");
    }

    static void skip(String reason) {
        skips++;
        System.out.println("SKIP  " + reason + "  <-- 未验证，不计为通过");
    }

    static String vis(String s) {
        if (s == null) return "null";
        String r = s.replace("\\", "\\\\").replace("\r", "\\r").replace("\n", "\\n").replace("\t", "\\t");
        return r.length() <= 160 ? r : r.substring(0, 160) + "...(len=" + r.length() + ")";
    }

    static int countOf(String haystack, String needle) {
        int found = 0;
        int from = 0;
        while (true) {
            int at = haystack.indexOf(needle, from);
            if (at < 0) return found;
            found++;
            from = at + needle.length();
        }
    }

    /** Thrown when a class / method under test cannot be reached in this environment. */
    static final class SkipCheck extends Exception {
        SkipCheck(String message) {
            super(message);
        }
    }

    static Class<?> cls(String simpleName) {
        if (LOADED.containsKey(simpleName)) return LOADED.get(simpleName);
        String fqcn = "com.quietreader.app." + simpleName;
        try {
            Class<?> loaded = Class.forName(fqcn);
            LOADED.put(simpleName, loaded);
            return loaded;
        } catch (Throwable missing) {
            LOADED.put(simpleName, null); // signals "already reported"
            MISSING.put(simpleName, null);
            System.out.println("SKIP  无法加载 " + fqcn + "（" + missing.getClass().getName()
                    + "），依赖它的检查全部跳过");
            return null;
        }
    }

    static Method method(Class<?> owner, String name, Class<?>... types) {
        try {
            Method found = owner.getDeclaredMethod(name, types);
            found.setAccessible(true);
            return found;
        } catch (Throwable missing) {
            return null;
        }
    }

    static Object callStatic(String simpleName, String methodName, Class<?>[] types, Object[] args)
            throws Exception {
        Class<?> owner = cls(simpleName);
        if (owner == null) throw new SkipCheck("缺少类 " + simpleName);
        Method found = method(owner, methodName, types);
        if (found == null) throw new SkipCheck("缺少方法 " + simpleName + "." + methodName);
        try {
            return found.invoke(null, args);
        } catch (InvocationTargetException wrapped) {
            Throwable cause = wrapped.getCause();
            if (cause instanceof Exception) throw (Exception) cause;
            throw wrapped;
        }
    }

    static int engineInt(String simpleName, String fieldName) throws SkipCheck {
        Class<?> owner = cls(simpleName);
        if (owner == null) throw new SkipCheck("缺少类 " + simpleName);
        try {
            Field field = owner.getDeclaredField(fieldName);
            field.setAccessible(true);
            return field.getInt(null);
        } catch (Throwable missing) {
            throw new SkipCheck("缺少字段 " + simpleName + "." + fieldName);
        }
    }

    // ----------------------------------------------------------------- main

    public static void main(String[] args) throws Exception {
        String fixturePath = args.length > 0 ? args[0] : "tests/fixtures/example-source.json";
        Path path = Paths.get(fixturePath);
        System.out.println("== SourceRulesTest ==");
        if (!Files.isReadable(path)) {
            throw new AssertionError("找不到测试夹具：" + path.toAbsolutePath());
        }
        fixtureText = new String(Files.readAllBytes(path), StandardCharsets.UTF_8);

        fixtureParsing();
        ruleSyntax();
        urlEncodingAndResolution();
        selectorValidation();
        schemaAndFieldValidation();
        roundTrip();
        contentExtraction();
        tocCacheLimit();
        ruleFingerprint();
        atomicWrite();
        importConflicts();

        System.out.println("== 结果：检查 " + checks + " 项，失败 " + fails + " 项，跳过 " + skips + " 项 ==");
        if (!MISSING.isEmpty()) {
            System.out.println("注意：跳过的 " + skips + " 项在本环境没有被验证（缺少类或方法），不算通过。");
        }
        if (fails > 0) throw new AssertionError(fails + " 项检查失败");
    }

    // -------------------------------------------------------------- fixture

    static BookSource fixtureSource() throws Exception {
        return BookSource.fromJson(new JSONObject(fixtureText), "示例书源");
    }

    /** Minimal but complete source JSON, used to build identity-collision scenarios. */
    static BookSource source(String id, String baseUrl, String name) throws Exception {
        JSONObject json = new JSONObject();
        json.put("schema", 1);
        json.put("id", id);
        json.put("name", name == null ? id : name);
        json.put("baseUrl", baseUrl);
        JSONObject search = new JSONObject();
        search.put("url", baseUrl + "/search?q={query}");
        search.put("list", "div.item");
        search.put("title", "a");
        json.put("search", search);
        JSONObject toc = new JSONObject();
        toc.put("list", "ul.toc > li > a");
        json.put("toc", toc);
        JSONObject content = new JSONObject();
        content.put("text", "div#content");
        json.put("content", content);
        return BookSource.fromJson(json, "构造书源");
    }

    static void fixtureParsing() throws Exception {
        BookSource source = fixtureSource();
        eq("fixture id", "example-org-demo", source.id);
        eq("fixture baseUrl", "https://example.org", source.baseUrl);
        eq("fixture enabled", Boolean.TRUE, Boolean.valueOf(source.enabled));
        eq("fixture search.list", "div.result-list > div.result-item", source.search.list.raw());
        eq("fixture search.detailUrl", "h3.result-title > a@href", source.search.detailUrl.raw());
        eq("fixture content.text", "div#chapter-content", source.content.text.raw());
        eq("fixture detail.tocUrl", "div.book-meta > a.toc-link@href", source.detail.tocUrl.raw());

        // 搜索结果行 → 标题 / 作者 / 详情链接 / 封面，链接相对搜索结果页解析。
        String page = "https://example.org/search?q=%E4%B9%A6&page=1";
        Document doc = Jsoup.parse("<div class=\"result-list\">"
                + "<div class=\"result-item\">"
                + "<h3 class=\"result-title\"><a href=\"/book/9\">书甲</a></h3>"
                + "<p class=\"result-author\">作者甲</p>"
                + "<img class=\"result-cover\" src=\"/cover/9.jpg\">"
                + "</div></div>", page);
        Elements rows = doc.select(source.search.list.selector);
        eq("fixture 搜索结果行数", 1, rows.size());
        Element row = rows.first();
        eq("fixture 标题规则", "书甲", source.search.title.apply(row, page));
        eq("fixture 作者规则", "作者甲", source.search.author.apply(row, page));
        eq("fixture 详情链接相对地址解析", "https://example.org/book/9",
                source.search.detailUrl.apply(row, page));
        eq("fixture 封面相对地址解析", "https://example.org/cover/9.jpg",
                source.search.cover.apply(row, page));

        // 目录行：list 直接指向 <a>，title / url 留空表示“自身文本 / 自身 href”。
        String tocPage = "https://example.org/book/9";
        Document tocDoc = Jsoup.parse("<ul class=\"chapter-list\">"
                + "<li><a href=\"/read/9/1.html\">第一章 起</a></li>"
                + "<li><a href=\"/read/9/2.html\">第二章 承</a></li>"
                + "</ul>", tocPage);
        Elements tocRows = tocDoc.select(source.toc.list.selector);
        eq("fixture 目录行数", 2, tocRows.size());
        eq("fixture 目录标题（自身文本）", "第一章 起", source.toc.title.apply(tocRows.first(), tocPage));
        eq("fixture 目录链接（自身 href）", "https://example.org/read/9/1.html",
                source.toc.url.apply(tocRows.first(), tocPage));
    }

    static void ruleSyntax() throws Exception {
        BookSource.Rule plain = BookSource.Rule.of("div.book h3", "标题");
        eq("Rule 纯选择器 selector", "div.book h3", plain.selector);
        eq("Rule 纯选择器 attr", "", plain.attr);
        eq("Rule 纯选择器 raw", "div.book h3", plain.raw());

        BookSource.Rule href = BookSource.Rule.of("a.next@href", "链接");
        eq("Rule @href selector", "a.next", href.selector);
        eq("Rule @href attr", "href", href.attr);
        eq("Rule @href raw", "a.next@href", href.raw());

        eq("Rule @text 归一化为取文本", "", BookSource.Rule.of("p@text", "文本").attr);
        eq("Rule @text raw 不带后缀", "p", BookSource.Rule.of("p@text", "文本").raw());

        BookSource.Rule self = BookSource.Rule.of("@href", "自身");
        eq("Rule @href 选择器为空（自身）", "", self.selector);
        eq("Rule @href 自身 attr", "href", self.attr);

        check("Rule null 表示未配置", !BookSource.Rule.of(null, "可选").isConfigured(), "isConfigured 为 true");
        eq("Rule 未配置 raw 为 null", null, BookSource.Rule.none().raw());
        eq("Rule 未配置 apply 返回空串", "",
                BookSource.Rule.none().apply(Jsoup.parse("<a href=\"/x\">甲</a>"), ""));

        Document doc = Jsoup.parse("<div class=\"wrap\"><a class=\"next\" href=\"/c/2.html\">下一章</a></div>",
                "https://site.example/read/1.html");
        Element wrap = doc.selectFirst("div.wrap");
        eq("Rule @href 相对地址按页面地址解析", "https://site.example/c/2.html",
                BookSource.Rule.of("a.next@href", "链接").apply(wrap, "https://site.example/read/1.html"));

        StringBuilder longSelector = new StringBuilder("div");
        for (int i = 0; i < BookSource.MAX_SELECTOR_CHARS; i++) longSelector.append(".a");
        boolean tooLong = false;
        try {
            BookSource.Rule.of(longSelector.toString(), "超长选择器");
        } catch (SourceRuleException expected) {
            tooLong = expected.getMessage().contains("过长");
        }
        check("Rule 选择器长度上限 400 字", tooLong, "超长选择器没有被拒绝");
    }

    static void urlEncodingAndResolution() throws Exception {
        BookSource source = fixtureSource();
        String encoded = source.searchUrl("中文 空格&x=1");
        check("搜索地址含 UTF-8 百分号编码", encoded.contains("%E4%B8%AD%E6%96%87"), encoded);
        check("关键词里的 & 不会注入新参数", encoded.contains("%26x%3D1"), encoded);
        check("搜索地址保留模板固定参数", encoded.endsWith("&page=1"), encoded);
        check("搜索地址仍为 HTTPS", encoded.startsWith("https://example.org/search?q="), encoded);

        boolean emptyRejected = false;
        try {
            source.searchUrl("   ");
        } catch (SourceRuleException expected) {
            emptyRejected = true;
        }
        check("空关键词被拒绝", emptyRejected, "空关键词没有抛异常");

        StringBuilder tooLong = new StringBuilder();
        for (int i = 0; i <= BookSource.MAX_QUERY_CHARS; i++) tooLong.append('长');
        boolean lengthRejected = false;
        try {
            source.searchUrl(tooLong.toString());
        } catch (SourceRuleException expected) {
            lengthRejected = true;
        }
        check("超长关键词被拒绝", lengthRejected, "超长关键词没有抛异常");

        // 相对地址类：BookSource 的静态辅助方法（纯 Java，可直接调用）。
        eq("同目录相对链接按页面地址解析", "https://site.example/a/b/d.html",
                BookSource.resolveUrl("https://site.example/a/b/c.html", "d.html"));
        eq("只带查询串的相对链接", "https://site.example/a/b/c.html?page=2",
                BookSource.resolveUrl("https://site.example/a/b/c.html", "?page=2"));
        eq("根相对路径解析", "https://site.example/x/y.html",
                BookSource.resolveUrl("https://site.example/a/b/c.html", "/x/y.html"));
        eq("协议相对地址补 https", "https://cdn.example/x.jpg",
                BookSource.resolveUrl("https://site.example/a", "//cdn.example/x.jpg"));
        eq("绝对地址保持原样", "https://other.example/x",
                BookSource.resolveUrl("https://site.example/a", "https://other.example/x"));
        eq("空链接解析为空串", "", BookSource.resolveUrl("https://site.example/a", "  "));
        eq("absolutize 相对路径", "https://example.org/search?q=x",
                BookSource.absolutize("https://example.org", "/search?q=x"));
        eq("normalizeBase 去掉尾部斜杠", "https://example.org",
                BookSource.normalizeBase("https://example.org/"));
        eq("cleanText 折叠空白", "甲 乙 丙", BookSource.cleanText("  甲\n\t乙\u00A0\u00A0丙 "));
    }

    static void selectorValidation() throws Exception {
        boolean cssRejected = false;
        String message = "";
        try {
            BookSource.Rule.of("div:nth-child(", "搜索列表选择器");
        } catch (SourceRuleException expected) {
            cssRejected = true;
            message = expected.getMessage();
        }
        check("非法 CSS 选择器在导入时被拒绝", cssRejected, "非法选择器没有抛异常");
        check("非法选择器错误信息带字段名与原文",
                message.contains("搜索列表选择器") && message.contains("div:nth-child("), message);

        JSONObject json = new JSONObject(fixtureText);
        json.getJSONObject("search").put("list", "div:nth-child(");
        String badListMessage = fromJsonError(json, "非法 search.list");
        check("非法 search.list 的 fromJson 报错", badListMessage.contains("不是有效的 CSS 选择器"),
                badListMessage);

        JSONObject badContent = new JSONObject(fixtureText);
        badContent.getJSONObject("content").put("text", "div#c@href");
        String attrMessage = fromJsonError(badContent, "正文规则带属性");
        check("正文规则不接受 @属性 后缀", attrMessage.contains("不支持 @属性"), attrMessage);

        JSONObject badToc = new JSONObject(fixtureText);
        badToc.getJSONObject("toc").put("list", "ul.toc > li:nth-child(");
        String tocMessage = fromJsonError(badToc, "非法 toc.list");
        check("非法 toc.list 的 fromJson 报错", tocMessage.contains("不是有效的 CSS 选择器"), tocMessage);
    }

    static String fromJsonError(JSONObject json, String label) {
        try {
            BookSource.fromJson(json, label);
            return "<没有抛异常>";
        } catch (SourceRuleException expected) {
            return expected.getMessage() == null ? "" : expected.getMessage();
        } catch (RuntimeException unexpected) {
            return "非 SourceRuleException：" + unexpected;
        }
    }

    static void schemaAndFieldValidation() throws Exception {
        JSONObject schema2 = new JSONObject(fixtureText);
        schema2.put("schema", 2);
        String schemaMessage = fromJsonError(schema2, "版本不对");
        check("schema=2 被拒绝", schemaMessage.contains("schema"), schemaMessage);

        JSONObject schemaText = new JSONObject(fixtureText);
        schemaText.put("schema", "1");
        String schemaTypeMessage = fromJsonError(schemaText, "版本类型不对");
        check("schema 不是数字被拒绝", schemaTypeMessage.contains("schema"), schemaTypeMessage);

        JSONObject noBase = new JSONObject(fixtureText);
        noBase.remove("baseUrl");
        String noBaseMessage = fromJsonError(noBase, "缺 baseUrl");
        check("缺少 baseUrl 被拒绝", noBaseMessage.contains("baseUrl"), noBaseMessage);

        JSONObject httpBase = new JSONObject(fixtureText);
        httpBase.put("baseUrl", "http://example.org");
        String httpMessage = fromJsonError(httpBase, "http");
        check("http:// 的 baseUrl 被拒绝而不升级", httpMessage.contains("HTTPS"), httpMessage);

        JSONObject noPlaceholder = new JSONObject(fixtureText);
        noPlaceholder.getJSONObject("search").put("url", "https://example.org/search?q=fix");
        String placeholderMessage = fromJsonError(noPlaceholder, "缺占位符");
        check("搜索地址缺少 {query} 被拒绝", placeholderMessage.contains("{query}"), placeholderMessage);

        JSONObject post = new JSONObject(fixtureText);
        post.getJSONObject("search").put("method", "POST");
        String postMessage = fromJsonError(post, "POST");
        check("POST 搜索被拒绝", postMessage.contains("POST"), postMessage);

        JSONObject wrongType = new JSONObject(fixtureText);
        wrongType.put("name", 123);
        String typeMessage = fromJsonError(wrongType, "类型错误");
        check("name 类型错误被拒绝", typeMessage.contains("必须是字符串"), typeMessage);

        JSONObject noToc = new JSONObject(fixtureText);
        noToc.remove("toc");
        String tocMessage = fromJsonError(noToc, "缺 toc");
        check("缺少 toc 被拒绝", tocMessage.contains("toc"), tocMessage);

        JSONObject noContent = new JSONObject(fixtureText);
        noContent.remove("content");
        String contentMessage = fromJsonError(noContent, "缺 content");
        check("缺少 content 被拒绝", contentMessage.contains("content"), contentMessage);

        JSONObject noId = new JSONObject(fixtureText);
        noId.remove("id");
        BookSource derived = BookSource.fromJson(noId, "无 id");
        check("缺省 id 由 baseUrl 派生且形如 src_xxxxxxxxxxxxxxxx",
                derived.id.startsWith("src_") && derived.id.length() == 20, derived.id);

        JSONObject noIdAgain = new JSONObject(fixtureText);
        noIdAgain.remove("id");
        eq("缺省 id 稳定（同一 baseUrl 派生同一个 id）", derived.id,
                BookSource.fromJson(noIdAgain, "再算一次").id);
    }

    static void roundTrip() throws Exception {
        BookSource source = fixtureSource();
        JSONObject json = source.toJson();
        BookSource again = BookSource.fromJson(json, "回读");

        eq("roundtrip id", source.id, again.id);
        eq("roundtrip name", source.name, again.name);
        eq("roundtrip baseUrl", source.baseUrl, again.baseUrl);
        eq("roundtrip searchUrlTemplate", source.searchUrlTemplate, again.searchUrlTemplate);
        eq("roundtrip search.list", source.search.list.raw(), again.search.list.raw());
        eq("roundtrip search.title", source.search.title.raw(), again.search.title.raw());
        eq("roundtrip search.detailUrl", source.search.detailUrl.raw(), again.search.detailUrl.raw());
        eq("roundtrip search.cover", source.search.cover.raw(), again.search.cover.raw());
        eq("roundtrip detail.tocUrl", source.detail.tocUrl.raw(), again.detail.tocUrl.raw());
        eq("roundtrip toc.list", source.toc.list.raw(), again.toc.list.raw());
        eq("roundtrip content.text", source.content.text.raw(), again.content.text.raw());
        eq("roundtrip JSON 无损", json.toString(), again.toJson().toString());

        BookSource disabled = source.withEnabled(false);
        eq("withEnabled(false) 只改 enabled", Boolean.FALSE,
                Boolean.valueOf(BookSource.fromJson(disabled.toJson(), "停用").enabled));
        eq("withEnabled(false) 保留规则", source.content.text.raw(), disabled.content.text.raw());

        BookSource renamed = BookSource.fromJson(new JSONObject(fixtureText).put("name", "改个名字"), "改名");
        eq("改名不影响 baseUrl", source.baseUrl, renamed.baseUrl);
    }

    // --------------------------------------------------- content extraction

    static String extract(String html, String selector) throws Exception {
        Object result = callStatic("SourceClient", "extractContentText",
                new Class<?>[] {String.class, Document.class},
                new Object[] {selector, Jsoup.parse(html)});
        return (String) result;
    }

    static String extractError(String html, String selector) {
        try {
            return "<没有抛异常>：" + vis(extract(html, selector));
        } catch (SourceRuleException expected) {
            return expected.getMessage() == null ? "" : expected.getMessage();
        } catch (Exception other) {
            return "非预期异常：" + other.getClass().getName() + " " + other.getMessage();
        }
    }

    /** 混合 DOM：直接文字 + div 块 + <p> 内 <br> + 行内标签 + script/style/nav，全部按 DOM 顺序。 */
    static void contentExtraction() throws Exception {
        try {
            mixedDom();
            brAndPlainText();
            nestedMatchesAreNotDuplicated();
            noiseAndRejections();
        } catch (SkipCheck skipped) {
            skip("正文提取（" + skipped.getMessage() + "）");
        }
    }

    static void mixedDom() throws Exception {
        String html = "<html><body><div id=\"content\">"
                + "开场白话直接写在容器里，没有被 p 包起来。"
                + "<div>这是一个单独的 div 块段落。</div>"
                + "<p>第一段落<span>带行内标签</span>继续，<br>换行后的第二行。</p>"
                + "<p>第二段落内容也足够长，用于通过最短长度检查。</p>"
                + "<script>var junk = '脚本文本不应出现';</script>"
                + "<style>.x { color: red }</style>"
                + "<nav>首页 目录 排行 脚注导航</nav>"
                + "<aside>侧栏广告文字</aside>"
                + "</div></body></html>";
        String body = extract(html, "div#content");
        String[] lines = body.split("\n", -1);

        eq("混合 DOM 行数（直接文字/div/p 都保留，br 断行）", 5, lines.length);
        eq("混合 DOM 第 1 行＝容器里的直接文字", "开场白话直接写在容器里，没有被 p 包起来。", lines[0]);
        eq("混合 DOM 第 2 行＝单个 div 块", "这是一个单独的 div 块段落。", lines[1]);
        eq("混合 DOM 第 3 行＝p 内 br 之前（行内标签已拼接）", "第一段落带行内标签继续，", lines[2]);
        eq("混合 DOM 第 4 行＝p 内 br 之后", "换行后的第二行。", lines[3]);
        eq("混合 DOM 第 5 行＝第二个 p", "第二段落内容也足够长，用于通过最短长度检查。", lines[4]);
        check("混合 DOM 丢弃 script 文本", !body.contains("脚本文本不应出现"), body);
        check("混合 DOM 丢弃 style 文本", !body.contains("color: red"), body);
        check("混合 DOM 丢弃 nav 文本", !body.contains("首页"), body);
        check("混合 DOM 丢弃 aside 文本", !body.contains("侧栏广告"), body);
        check("混合 DOM 不重复 p 文本", countOf(body, "第二段落内容也足够长") == 1, body);
        check("混合 DOM 旧症状（≥2 个 p 就只取 p）已消除",
                body.contains("开场白话") && body.contains("这是一个单独的 div 块段落。"), body);
    }

    static void brAndPlainText() throws Exception {
        String html = "<div id=\"content\">第一行文字足够长<br>第二行文字足够长<br><br>"
                + "第三段文字内容也足够长，用于通过最短长度检查。</div>";
        eq("没有 p 时按 br 断行",
                "第一行文字足够长\n第二行文字足够长\n第三段文字内容也足够长，用于通过最短长度检查。",
                extract(html, "div#content"));

        String blankLines = "<div id=\"content\">第一段文字内容足够长。\n\n第二段文字内容足够长。</div>";
        eq("文本节点里的空行也断段", "第一段文字内容足够长。\n第二段文字内容足够长。",
                extract(blankLines, "div#content"));

        String wrapped = "<div id=\"content\">被硬换行折断的一行文字\n在源码里换行但应合并为一行。</div>";
        eq("单换行按浏览器规则折叠为空格", "被硬换行折断的一行文字 在源码里换行但应合并为一行。",
                extract(wrapped, "div#content"));

        String pre = "<div id=\"content\"><pre>第一句足够长的文字内容\n第二句足够长的文字内容</pre></div>";
        eq("pre 内换行保留为断行", "第一句足够长的文字内容\n第二句足够长的文字内容",
                extract(pre, "div#content"));
    }

    static void nestedMatchesAreNotDuplicated() throws Exception {
        String html = "<div class=\"wrap\">外层文字内容足够长，用于通过最短长度检查。"
                + "<div class=\"inner\">内层文字内容也足够长。</div></div>";
        String body = extract(html, "div.wrap, div.wrap div.inner");
        eq("嵌套选择器只取最外层一次",
                "外层文字内容足够长，用于通过最短长度检查。\n内层文字内容也足够长。", body);
        eq("嵌套选择器未重复内层文字", 1, countOf(body, "内层文字内容"));
    }

    static void noiseAndRejections() throws Exception {
        String withNoise = "<div id=\"content\"><p>正文第一段内容足够长，可以通过最短长度检查。</p>"
                + "<p>返回目录</p><p>上一章</p></div>";
        eq("站点导航行被丢弃", "正文第一段内容足够长，可以通过最短长度检查。",
                extract(withNoise, "div#content"));

        String missing = extractError("<div id=\"content\">内容</div>", "div#absent");
        check("选择器未命中时报错", missing.contains("没有匹配到"), missing);

        String shortBody = extractError("<div id=\"content\"><p>太短</p></div>", "div#content");
        check("正文过短时报错", shortBody.contains("过短"), shortBody);

        StringBuilder links = new StringBuilder("<div id=\"content\">");
        for (int i = 0; i < 10; i++) links.append("<a href=\"/c/").append(i).append("\">章</a>");
        links.append("</div>");
        String nav = extractError(links.toString(), "div#content");
        check("链接过多的容器被判为目录或导航", nav.contains("目录或导航"), nav);

        String invalid = extractError("<div id=\"content\">内容足够长的正文文字。</div>", "div:nth-child(");
        check("正文选择器非法时给出规则错误", invalid.contains("不是有效的 CSS 选择器"), invalid);
    }

    // ------------------------------------------------------------ cache key

    static void ruleFingerprint() throws Exception {
        try {
            Class<?> owner = cls("SourceClient");
            if (owner == null) throw new SkipCheck("缺少类 SourceClient");
            Method fingerprint = method(owner, "ruleFingerprint", BookSource.class);
            if (fingerprint == null) throw new SkipCheck("缺少方法 SourceClient.ruleFingerprint");

            BookSource source = fixtureSource();
            String base = (String) fingerprint.invoke(null, source);
            check("规则指纹非空", base != null && base.length() >= 8, String.valueOf(base));

            eq("指纹与 enabled 无关", base, fingerprint.invoke(null, source.withEnabled(false)));
            BookSource renamed = BookSource.fromJson(new JSONObject(fixtureText).put("name", "换个名字"), "改名");
            eq("指纹与 name 无关", base, fingerprint.invoke(null, renamed));

            JSONObject edited = new JSONObject(fixtureText);
            edited.getJSONObject("content").put("text", "div#another-content");
            BookSource changedContent = BookSource.fromJson(edited, "改正文规则");
            check("正文规则改变会换指纹", !base.equals(fingerprint.invoke(null, changedContent)),
                    "指纹未变化：" + base);

            JSONObject editedSearch = new JSONObject(fixtureText);
            editedSearch.getJSONObject("search").put("list", "li.result");
            BookSource changedSearch = BookSource.fromJson(editedSearch, "改搜索列表");
            check("搜索规则改变会换指纹", !base.equals(fingerprint.invoke(null, changedSearch)),
                    "指纹未变化：" + base);
        } catch (SkipCheck skipped) {
            skip("规则指纹（" + skipped.getMessage() + "）");
        } catch (InvocationTargetException wrapped) {
            check("规则指纹调用", false, String.valueOf(wrapped.getCause()));
        }
    }

    // ---------------------------------------------------------- toc limits

    static void tocCacheLimit() throws Exception {
        try {
            int maxChapters = engineInt("SourceClient", "MAX_CHAPTERS");
            int tocLimit = engineInt("SourceClient", "TOC_CACHE_MAX_BYTES");
            eq("目录条数上限", 3000, maxChapters);
            check("目录缓存上限至少 1MB（够读回一个正常的长目录）", tocLimit >= 1024 * 1024,
                    "TOC_CACHE_MAX_BYTES=" + tocLimit);

            // 复刻 writeTocCache 的 JSON 形状，用 3000 条“标题 40 字 + 长 URL”的极端目录称重。
            StringBuilder longTitle = new StringBuilder();
            for (int i = 0; i < 40; i++) longTitle.append('章');
            JSONArray array = new JSONArray();
            for (int i = 0; i < maxChapters; i++) {
                JSONObject item = new JSONObject();
                item.put("title", "第" + i + "章 " + longTitle);
                item.put("url", "https://example.org/read/123456/" + i + "abcdefghij.html?page=" + i);
                array.put(item);
            }
            JSONObject root = new JSONObject();
            root.put("page", "https://example.org/book/123456/");
            root.put("fetchedAt", 1_700_000_000_000L);
            root.put("chapters", array);
            int worstCase = root.toString().getBytes(StandardCharsets.UTF_8).length;

            check("3000 章目录的 JSON 明显超过旧的 256KiB 读上限", worstCase > 256 * 1024,
                    "worstCase=" + worstCase);
            check("3000 章目录落在统一缓存上限之内", worstCase <= tocLimit,
                    "worstCase=" + worstCase + " > limit=" + tocLimit);
        } catch (SkipCheck skipped) {
            skip("目录缓存上限（" + skipped.getMessage() + "）");
        }
    }

    // --------------------------------------------------------- atomic write

    static void atomicWrite() throws Exception {
        Path temp = null;
        try {
            Class<?> owner = cls("SourceRepository");
            if (owner == null) throw new SkipCheck("缺少类 SourceRepository");
            Method write = method(owner, "writeAtomicFile", File.class, byte[].class);
            if (write == null) throw new SkipCheck("缺少方法 SourceRepository.writeAtomicFile");

            temp = Files.createTempDirectory("qrbx-atomic");
            File dir = temp.toFile();
            File target = new File(dir, "sources.json");

            write.invoke(null, target, "旧的书源列表".getBytes(StandardCharsets.UTF_8));
            eq("原子写入创建文件", "旧的书源列表", readUtf8(target));

            write.invoke(null, target, "新的书源列表".getBytes(StandardCharsets.UTF_8));
            eq("原子写入替换已有文件", "新的书源列表", readUtf8(target));
            check("原子写入不残留 .tmp", !new File(dir, "sources.json.tmp").exists(), "残留了临时文件");

            // 失败路径：目标是目录时 move 必然失败，原目标必须原样保留（旧实现会先删掉原文件）。
            File dirTarget = new File(dir, "adir");
            check("构造冲突目标目录", dirTarget.mkdirs(), "无法建目录");
            File keeper = new File(dirTarget, "keep.txt");
            Files.write(keeper.toPath(), "原有内容".getBytes(StandardCharsets.UTF_8));

            Throwable failure = null;
            try {
                write.invoke(null, dirTarget, "新内容".getBytes(StandardCharsets.UTF_8));
            } catch (InvocationTargetException wrapped) {
                failure = wrapped.getCause();
            }
            check("写入失败时抛出 IOException", failure instanceof java.io.IOException, String.valueOf(failure));
            check("写入失败后原目标仍在", dirTarget.isDirectory(), "原目标被删除或替换");
            check("写入失败后原目标内容完好", keeper.isFile() && "原有内容".equals(readUtf8(keeper)),
                    keeper.isFile() ? readUtf8(keeper) : "文件不见了");
            check("写入失败后不残留 .tmp", !new File(dir, "adir.tmp").exists(), "残留了临时文件");
        } catch (SkipCheck skipped) {
            skip("原子写入（" + skipped.getMessage() + "）");
        } finally {
            if (temp != null) deleteTree(temp.toFile());
        }
    }

    static String readUtf8(File file) throws Exception {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }

    static void deleteTree(File file) {
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) deleteTree(child);
        }
        file.delete();
    }

    // ------------------------------------------------------ import conflicts

    static void importConflicts() throws Exception {
        try {
            Class<?> owner = cls("SourceRepository");
            if (owner == null) throw new SkipCheck("缺少类 SourceRepository");
            Method checkConflicts = method(owner, "checkImportConflicts", List.class, List.class);
            if (checkConflicts == null) throw new SkipCheck("缺少方法 SourceRepository.checkImportConflicts");

            BookSource a = source("src-aaa", "https://a.example", "站点甲");
            BookSource b = source("src-bbb", "https://b.example", "站点乙");
            List<BookSource> stored = new ArrayList<>();
            stored.add(a);
            stored.add(b);

            BookSource crossed = source("src-aaa", "https://b.example", "交叉身份");
            Throwable rejected = null;
            try {
                checkConflicts.invoke(null, stored, Collections.singletonList(crossed));
            } catch (InvocationTargetException wrapped) {
                rejected = wrapped.getCause();
            }
            check("id 命中甲但地址命中乙 → 拒绝导入", rejected instanceof SourceRuleException,
                    String.valueOf(rejected));
            if (rejected instanceof SourceRuleException) {
                String message = rejected.getMessage();
                check("冲突提示说明是 id 与地址交叉冲突", message.contains("交叉冲突"), message);
            }

            BookSource movedSite = source("src-aaa", "https://a-new.example", "站点甲换域名");
            check("id 命中且地址全新 → 正常更新", noConflict(checkConflicts, stored, movedSite), "误报冲突");

            BookSource sameSource = source("src-aaa", "https://a.example", "站点甲原样");
            check("id 与地址命中同一个书源 → 正常更新", noConflict(checkConflicts, stored, sameSource), "误报冲突");

            BookSource fresh = source("src-ccc", "https://c.example", "站点丙");
            check("全新书源 → 正常新增", noConflict(checkConflicts, stored, fresh), "误报冲突");

            BookSource baseOnly = source("src-ddd", "https://b.example", "只命中地址");
            check("只命中地址（id 全新）→ 正常更新", noConflict(checkConflicts, stored, baseOnly), "误报冲突");
        } catch (SkipCheck skipped) {
            skip("导入身份冲突（" + skipped.getMessage() + "）");
        }
    }

    static boolean noConflict(Method checkConflicts, List<BookSource> stored, BookSource incoming)
            throws Exception {
        try {
            checkConflicts.invoke(null, stored, Collections.singletonList(incoming));
            return true;
        } catch (InvocationTargetException wrapped) {
            Throwable cause = wrapped.getCause();
            if (cause instanceof Exception) throw (Exception) cause;
            throw wrapped;
        }
    }
}
