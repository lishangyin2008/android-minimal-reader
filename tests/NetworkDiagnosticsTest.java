package com.quietreader.app;

import java.nio.file.Files;
import java.nio.file.Paths;
import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import java.net.URLDecoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

/** Deterministic tests for redirect traces, safe URLs, cookies, and character encodings. */
public final class NetworkDiagnosticsTest {
    private static int checks;

    private static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }

    private static void eq(Object expected, Object actual, String message) {
        check(expected.equals(actual), message + "，expected=" + expected + " actual=" + actual);
    }

    public static void main(String[] args) throws Exception {
        redactedUrls();
        redirectTrace();
        applicationResolvedLink();
        cookies();
        charsets();
        cookieAttributes();
        nestedRedaction();
        retryTrace();
        strictGbkEncoding();
        wenku8ExactSource();
        NetworkDiagnostics.Trace parsed = NetworkDiagnostics.Trace.builder("https://example.org/search")
                .finish("https://example.org/search", 200, "")
                .withAppResolution("https://example.org/search", "http://example.org/book?token=secret", "http://example.org/book?token=secret");
        check(parsed.describe().contains("app-resolved"), "解析链接记录接入网络链");
        check(parsed.describe().contains("status=200"), "解析链接保留真实网络状态");
        check(!parsed.describe().contains("secret"), "解析链接脱敏");
        System.out.println("PASS NetworkDiagnosticsTest: " + checks + " checks");
    }

    private static void redactedUrls() {
        String input = "https://reader:secret@example.org/a?searchkey=%E4%B8%AD%E6%96%87&token=abc"
                + "&jumpurl=http%3A%2F%2Fwww.wenku8.net%2Flogin.php%3Fpassword%3Dhunter2";
        String safe = NetworkDiagnostics.safeUrl(input);
        check(!safe.contains("reader:"), "删除 URL userinfo");
        check(!safe.contains("secret") && !safe.contains("hunter2"), "删除 URL 凭据值");
        check(safe.contains("searchkey=%E4%B8%AD%E6%96%87"), "保留普通查询参数");
        check(safe.contains("token=[redacted]"), "脱敏 token");
        check(safe.contains("jumpurl=http"), "保留完整嵌套重定向以便诊断");
        check(!safe.contains("\r") && !safe.contains("\n"), "删除控制字符");
        eq("", NetworkDiagnostics.safeUrl(null), "null URL");
    }

    private static void redirectTrace() throws Exception {
        String original = "https://www.wenku8.com/index.php";
        String first = "https://www.wenku8.net/index.php";
        String raw = "http://www.wenku8.net/login.php?jumpurl=http%3A%2F%2Fwww.wenku8.net%2Findex.php";
        String resolved = BookSource.resolveUrl(first, raw);
        NetworkDiagnostics.Builder builder = NetworkDiagnostics.Trace.builder(original);
        builder.websiteRedirect(original, 301, first, first);
        builder.websiteRedirect(first, 302, raw, resolved);
        NetworkDiagnostics.Trace trace = builder.finish(resolved, 302, "仅允许访问 HTTPS 地址");
        check(trace.isHttpsViolation(), "识别网站重定向到 HTTP");
        String description = trace.describe();
        check(description.contains("requested: https://www.wenku8.com/index.php"),
                "保留原始 URL");
        check(description.contains("website-redirect 301") && description.contains(
                "website-redirect 302"), "保留完整重定向链");
        check(description.contains("website-redirect 302"), "标记为网站重定向");
        check(description.contains("raw Location: http://www.wenku8.net/login.php"), "保留完整 Location");
        eq("http", new java.net.URL(resolved).getProtocol(), "Location 按原协议解析");
    }

    private static void applicationResolvedLink() {
        String page = "https://example.org/book/one/index.html";
        String raw = "../chapter/2.html?token=hidden";
        String resolved = BookSource.resolveUrl(page, raw);
        NetworkDiagnostics.Builder builder = NetworkDiagnostics.Trace.builder(page);
        builder.appResolved(page, raw, resolved);
        NetworkDiagnostics.Trace trace = builder.finish(resolved, 200, "");
        String description = trace.describe();
        check(description.contains("app-resolved:"), "标记应用解析的相对链接");
        check(description.contains("https://example.org/book/chapter/2.html?token=[redacted]"),
                "应用解析链接仍脱敏");
        check(!trace.isHttpsViolation(), "正常相对链接不误报");
    }

    private static void cookies() {
        eq("sid=abc", NetworkCookieBridge.cookiePair("sid=abc; Path=/; Secure; HttpOnly"),
                "保留 cookie name/value，不导出属性");
        eq("", NetworkCookieBridge.cookiePair("bad name=value"), "拒绝空格 cookie 名");
        eq("", NetworkCookieBridge.cookiePair("NoEquals"), "拒绝非 name=value");
        eq("", NetworkCookieBridge.cookiePair("sid=a\r\nInjected: yes"), "拒绝换行注入");
    }

    private static void charsets() throws Exception {
        String gbkQuery = NetworkDiagnostics.encodeFormComponent("斗罗 大陆", "GBK");
        eq("%B6%B7%C2%DE+%B4%F3%C2%BD", gbkQuery, "GBK 查询编码");
        eq("%E6%96%97%E7%BD%97", NetworkDiagnostics.encodeFormComponent("斗罗", null),
                "空编码配置回退 UTF-8");

        byte[] gbk = "第一章 中文".getBytes(Charset.forName("GBK"));
        eq("第一章 中文", NetworkDiagnostics.decodeResponse(gbk, "text/html", "gbk"),
                "配置 GBK 覆盖缺失响应头");
        eq("第一章 中文", NetworkDiagnostics.decodeResponse(gbk, "text/html; charset=gbk", "auto"),
                "响应头 GBK");
        eq("第一章 中文", NetworkDiagnostics.decodeResponse(gbk, "text/html", "auto"),
                "自动 GB18030 回退");
        byte[] actual = ("<meta charset=\"gbk\">" + "第一章").getBytes(Charset.forName("GBK"));
        check(NetworkDiagnostics.decodeResponse(actual, "text/html", "auto").contains("第一章"),
                "HTML meta GBK");

        byte[] bom = "第二章".getBytes(StandardCharsets.UTF_8);
        byte[] withBom = new byte[bom.length + 3];
        withBom[0] = (byte) 0xef;
        withBom[1] = (byte) 0xbb;
        withBom[2] = (byte) 0xbf;
        System.arraycopy(bom, 0, withBom, 3, bom.length);
        eq("第二章", NetworkDiagnostics.decodeResponse(withBom, "text/html", "gbk"),
                "UTF-8 BOM 优先于错误配置");
    }

    private static void cookieAttributes() {
        String u = "https://www.wenku8.net/login.php";
        String c = NetworkCookieBridge.sanitizeSetCookie(u,
                "sid=abc; Domain=.wenku8.net; Path=/; Expires=Wed, 09 Jun 2027 10:18:14 GMT;"
                        + " Max-Age=3600; Secure; HttpOnly; SameSite=Lax; Priority=High");
        check(c.startsWith("sid=abc"), "保留 name=value");
        check(c.contains("Domain=wenku8.net") && c.contains("Path=/"), "保留 Domain/Path");
        check(c.contains("Expires=Wed, 09 Jun 2027 10:18:14 GMT") && c.contains("Max-Age=3600"),
                "保留过期时间");
        check(c.contains("; Secure") && c.contains("; HttpOnly") && c.contains("SameSite=Lax"),
                "保留 Secure/HttpOnly/SameSite");
        check(!c.contains("Priority"), "丢弃未知属性");
        eq("", NetworkCookieBridge.sanitizeSetCookie(u, "sid=a; Domain=evil.com"), "拒绝跨站 Domain");
        eq("", NetworkCookieBridge.sanitizeSetCookie(u, "sid=a; Domain=net"), "拒绝顶级后缀 Domain");
        eq("", NetworkCookieBridge.sanitizeSetCookie(u, "sid=a; Domain=ww.wenku8.net"),
                "拒绝兄弟/非父级 Domain");
        eq("", NetworkCookieBridge.sanitizeSetCookie(u, "sid=a; Domain=notwenku8.net"),
                "Domain 必须按点边界匹配");
        eq("", NetworkCookieBridge.sanitizeSetCookie("http://www.wenku8.net/", "sid=a"),
                "不接受 HTTP 响应的 cookie");
        eq("", NetworkCookieBridge.sanitizeSetCookie(u, "sid=a; Path=evil"), "拒绝相对 Path");
        eq("", NetworkCookieBridge.sanitizeSetCookie(u, "__Secure-x=1; Path=/"),
                "__Secure- 需要 Secure");
        eq("", NetworkCookieBridge.sanitizeSetCookie(u, "__Host-x=1; Secure; Path=/; Domain=wenku8.net"),
                "__Host- 不能带 Domain");
        check(!NetworkCookieBridge.sanitizeSetCookie(u, "__Host-x=1; Secure; Path=/").isEmpty(),
                "合法 __Host- cookie");
        eq("", NetworkCookieBridge.sanitizeSetCookie("https://127.0.0.1/", "a=1; Domain=0.0.1"),
                "IP 主机不接受后缀 Domain");
        eq("", NetworkCookieBridge.sanitizeSetCookie(u, "sid=a\r\nSet-Cookie: x=y"), "拒绝换行注入");
    }

    private static void nestedRedaction() {
        String safe = NetworkDiagnostics.safeUrl("https://a.example/login.php?jumpurl="
                + "%2Fnext%3Fpassword%3Dhunter2%26ok%3D1&x=1#access_token=zzz");
        check(!safe.contains("hunter2") && !safe.contains("zzz"), "相对嵌套 jumpurl 与 fragment 脱敏: " + safe);
        check(safe.contains("x=1"), "保留普通参数");
        String deep = NetworkDiagnostics.safeUrl("https://a.example/?u=" + java.net.URLEncoder.encode(
                "https://b.example/?v=" + java.net.URLEncoder.encode(
                "https://c.example/?token=deep", StandardCharsets.UTF_8), StandardCharsets.UTF_8));
        check(!deep.contains("deep"), "多层嵌套凭据脱敏: " + deep);
        String nestedUser = NetworkDiagnostics.safeUrl("https://a.example/?u="
                + java.net.URLEncoder.encode("https://me:pw@b.example/p", StandardCharsets.UTF_8));
        check(!nestedUser.contains("pw"), "嵌套 userinfo 脱敏: " + nestedUser);
    }

    private static void retryTrace() {
        String url = "https://www.wenku8.net/x";
        NetworkDiagnostics.Builder b = NetworkDiagnostics.Trace.builder(url);
        b.websiteRedirect(url, 302, "/y", "https://www.wenku8.net/y");
        b.httpStatus("https://www.wenku8.net/y", 503);
        b.retry(2, "HTTP 503");
        b.websiteRedirect(url, 302, "http://www.wenku8.net/login.php?token=t",
                "http://www.wenku8.net/login.php?token=t");
        String d = b.finish("http://www.wenku8.net/login.php?token=t", 302, "refused").describe();
        check(d.indexOf("302: https://www.wenku8.net/x -> https://www.wenku8.net/y")
                < d.indexOf("retry attempt 2"), "重试前的链保留在重试标记之前");
        check(d.contains("retry attempt 2 after: HTTP 503") && d.contains("website-status 503"),
                "完整记录首次尝试");
        check(!d.contains("token=t"), "重试链也脱敏");
    }

    private static void strictGbkEncoding() throws Exception {
        eq("%CE%D2", NetworkDiagnostics.encodeFormComponent("我", "GBK"), "关键词“我” GBK 编码");
        eq("%E6%88%91", NetworkDiagnostics.encodeFormComponent("我", "UTF-8"), "关键词“我” UTF-8 编码");
        boolean refused = false;
        try {
            NetworkDiagnostics.encodeFormComponent("我😀", "GBK");
        } catch (SourceRuleException expected) {
            refused = true;
        }
        check(refused, "GBK 无法表示的字符必须报错而非替换为 ?");
    }

    /** The user-supplied schema-1 Wenku8 source against local HTML fixtures (no network). */
    private static void wenku8ExactSource() throws Exception {
        String json = new String(Files.readAllBytes(Paths.get("tests/fixtures/wenku8-user.json")),
                StandardCharsets.UTF_8);
        BookSource source = BookSource.fromJson(new JSONObject(json), "wenku8");
        eq("https://www.wenku8.net/modules/article/search.php?searchtype=articlename&searchkey={query}",
                source.searchUrlTemplate, "搜索 URL 模板与用户 JSON 一致");
        eq("auto", source.charset, "用户 JSON 未声明 charset，当前为 auto");
        eq("https://www.wenku8.net/modules/article/search.php?searchtype=articlename&searchkey=%E6%88%91",
                source.searchUrl("我"), "auto 时 BookSource 回退 UTF-8");
        BookSource gbk = BookSource.fromJson(new JSONObject(json).put("charset", "GBK"), "wenku8");
        eq("GBK", gbk.charset, "显式 GBK 可通过校验");

        byte[] page = ("<html><head><meta charset=\"gbk\"></head><body><div id=\"centerm\"><table><tr>"
                + "<td><b><a href=\"/book/2580.htm\" title=\"x\">我的青春恋爱喜剧</a></b>"
                + "<p>作者:渡航</p></td><td><p>没有链接</p></td></tr></table></div></body></html>")
                .getBytes(Charset.forName("GBK"));
        String html = NetworkDiagnostics.decodeResponse(page, "text/html", "auto");
        Document doc = Jsoup.parse(html, "https://www.wenku8.net/modules/article/search.php");
        java.util.List<Element> rows = source.search.list.select(doc);
        check(rows.size() >= 1, "search.list 命中 #centerm td");
        Element row = rows.get(0);
        eq("我的青春恋爱喜剧", source.search.title.apply(row, doc.location()), "标题");
        eq("https://www.wenku8.net/book/2580.htm", source.search.detailUrl.apply(row, doc.location()),
                "详情链接");
        check(source.search.author.apply(row, doc.location()).contains("渡航"), "作者");

        Document detail = Jsoup.parse(
                "<fieldset><a href=\"/novel/2/2580/index.htm\">目录</a></fieldset>",
                "https://www.wenku8.net/book/2580.htm");
        eq("https://www.wenku8.net/novel/2/2580/index.htm",
                source.detail.tocUrl.apply(detail, detail.location()), "目录链接");
        Document toc = Jsoup.parse(
                "<table><tr><td class=\"ccss\"><a href=\"1.htm\">第一章</a></td></tr></table>",
                "https://www.wenku8.net/novel/2/2580/index.htm");
        java.util.List<Element> chapters = source.toc.list.select(toc);
        eq(1, chapters.size(), "目录章节数");
        Document content = Jsoup.parse("<div id=\"content\">第一段，这是用于测试正文提取的一段足够长的文字内容。<br>第二段，同样需要超过最小长度限制才能通过检查。</div>",
                "https://www.wenku8.net/novel/2/2580/1.htm");
        String text = SourceClient.extractContentText(source.content.text, content);
        check(text.contains("第一段") && text.contains("第二段"), "正文提取");
    }
}
