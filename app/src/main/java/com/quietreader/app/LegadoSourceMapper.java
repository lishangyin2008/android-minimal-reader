package com.quietreader.app;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * Maps a deliberately small, safely representable subset of a Legado ("阅读") book source onto this
 * app's native source JSON. The result is then validated by the normal {@link BookSource} parser, so
 * an imported Legado source is stored and exported as a native source.
 *
 * <p>Nothing here evaluates Legado rules. A rule is converted only when its meaning is identical in
 * the native engine: either {@code @css:selector@attr} (list rules have no {@code @attr}; content
 * may use {@code @text}) or the bounded default syntax {@code class.x@tag.a.0@href} compiled by
 * {@link LegadoDefaultRule} (class./id./tag. steps, one non-negative index each, explicit terminal). Everything else — JavaScript, XPath, JSONPath,
 * bare CSS in default syntax, regex replacement, rule combinators, POST or
 * other URL options, login, custom headers, paging — is rejected with a message naming the Legado
 * field, instead of being imported and failing (or worse, behaving differently) later.</p>
 *
 * <p>Source identity: Legado sources carry no id, so none is written and {@link BookSource} derives
 * it from the normalised {@code bookSourceUrl}. Re-importing the same Legado file therefore always
 * hits the same stored source; {@link SourceRepository} also matches by base URL, so a source whose
 * id was set by hand keeps it.</p>
 */
final class LegadoSourceMapper {

    /** Rule kinds: how the trailing {@code @attr} of an {@code @css:} rule is treated. */
    private enum Kind { LIST, TEXT, LINK, CONTENT }

    private static final Pattern ATTR = Pattern.compile("[A-Za-z_][A-Za-z0-9_:.-]{0,31}");
    private static final Pattern URL_OPTIONS = Pattern.compile(",\\s*\\{\\s*[\"']");
    private static final Pattern TEMPLATE = Pattern.compile("\\{\\{\\s*(key|page)\\s*\\}\\}");
    private static final int PREVIEW_CHARS = 80;

    private LegadoSourceMapper() {
    }

    /** True for a JSON object that has Legado's keys and none of the native source's top-level keys. */
    static boolean looksLikeLegado(JSONObject json) {
        if (json == null) return false;
        if (json.has("baseUrl") || json.has("search")) return false;
        return json.has("bookSourceUrl") || json.has("bookSourceName") || json.has("ruleSearch");
    }

    /** Display name used in error messages: the source name, else its URL. */
    static String displayName(JSONObject src) {
        Object name = src.opt("bookSourceName");
        if (name instanceof String && !((String) name).trim().isEmpty()) return ((String) name).trim();
        Object url = src.opt("bookSourceUrl");
        if (url instanceof String && !((String) url).trim().isEmpty()) return ((String) url).trim();
        return "未命名";
    }

    /**
     * Converts one Legado source to native source JSON.
     *
     * @throws SourceRuleException naming the Legado field that cannot be represented
     */
    static JSONObject toNative(JSONObject src) throws SourceRuleException {
        String who = displayName(src);

        String url = str(who, src, "bookSourceUrl", "bookSourceUrl");
        if (url == null || url.isEmpty()) throw problem(who, "bookSourceUrl", "缺少书源地址", "");
        if (url.indexOf('#') >= 0) {
            throw problem(who, "bookSourceUrl", "含 # 标记或注释，会改变站点地址的含义，请去掉后再导入", url);
        }
        if (URL_OPTIONS.matcher(url).find()) {
            throw problem(who, "bookSourceUrl", "含 JSON 请求选项，暂不支持", url);
        }

        if (!src.isNull("bookSourceType") && src.has("bookSourceType")) {
            Object type = src.opt("bookSourceType");
            if (!(type instanceof Number) || ((Number) type).intValue() != 0) {
                throw problem(who, "bookSourceType", "只支持文本书源（0），音频、图片、文件书源无法阅读", "");
            }
        }
        rejectIfSet(who, src, "loginUrl", "登录");
        rejectIfSet(who, src, "loginUi", "登录界面");
        rejectIfSet(who, src, "loginCheckJs", "JavaScript 登录检查");
        rejectIfSet(who, src, "jsLib", "JavaScript 公共库");
        rejectIfSet(who, src, "coverDecodeJs", "JavaScript 封面解密");
        rejectIfSet(who, src, "header", "自定义请求头");

        boolean enabled = true;
        if (src.has("enabled") && !src.isNull("enabled")) {
            Object flag = src.opt("enabled");
            if (!(flag instanceof Boolean)) throw problem(who, "enabled", "必须是 true 或 false", "");
            enabled = (Boolean) flag;
        }

        String searchUrl = convertSearchUrl(who, str(who, src, "searchUrl", "searchUrl"));

        JSONObject ruleSearch = obj(who, src, "ruleSearch");
        if (ruleSearch == null) throw problem(who, "ruleSearch", "缺少搜索规则", "");
        JSONObject ruleToc = obj(who, src, "ruleToc");
        if (ruleToc == null) throw problem(who, "ruleToc", "缺少目录规则", "");
        JSONObject ruleContent = obj(who, src, "ruleContent");
        if (ruleContent == null) throw problem(who, "ruleContent", "缺少正文规则", "");
        JSONObject ruleBookInfo = obj(who, src, "ruleBookInfo");

        String list = need(who, "ruleSearch.bookList",
                rule(who, "ruleSearch.bookList", str(who, ruleSearch, "bookList", "ruleSearch.bookList"), Kind.LIST));
        String title = need(who, "ruleSearch.name",
                rule(who, "ruleSearch.name", str(who, ruleSearch, "name", "ruleSearch.name"), Kind.TEXT));
        String detailUrl = need(who, "ruleSearch.bookUrl",
                rule(who, "ruleSearch.bookUrl", str(who, ruleSearch, "bookUrl", "ruleSearch.bookUrl"), Kind.LINK));
        String author = rule(who, "ruleSearch.author", str(who, ruleSearch, "author", "ruleSearch.author"), Kind.TEXT);
        String cover = rule(who, "ruleSearch.coverUrl", str(who, ruleSearch, "coverUrl", "ruleSearch.coverUrl"), Kind.LINK);

        String tocUrl = null;
        if (ruleBookInfo != null) {
            rejectIfSet(who, ruleBookInfo, "init", "详情预处理规则", "ruleBookInfo.init");
            tocUrl = rule(who, "ruleBookInfo.tocUrl", str(who, ruleBookInfo, "tocUrl", "ruleBookInfo.tocUrl"), Kind.LINK);
        }

        rejectIfSet(who, ruleToc, "nextTocUrl", "目录分页", "ruleToc.nextTocUrl");
        rejectIfSet(who, ruleToc, "preUpdateJs", "JavaScript", "ruleToc.preUpdateJs");
        rejectIfSet(who, ruleToc, "formatJs", "JavaScript", "ruleToc.formatJs");
        String chapterList = need(who, "ruleToc.chapterList",
                rule(who, "ruleToc.chapterList", str(who, ruleToc, "chapterList", "ruleToc.chapterList"), Kind.LIST));
        String chapterName = need(who, "ruleToc.chapterName",
                rule(who, "ruleToc.chapterName", str(who, ruleToc, "chapterName", "ruleToc.chapterName"), Kind.TEXT));
        String chapterUrl = need(who, "ruleToc.chapterUrl",
                rule(who, "ruleToc.chapterUrl", str(who, ruleToc, "chapterUrl", "ruleToc.chapterUrl"), Kind.LINK));

        rejectIfSet(who, ruleContent, "nextContentUrl", "正文分页", "ruleContent.nextContentUrl");
        rejectIfSet(who, ruleContent, "webJs", "JavaScript", "ruleContent.webJs");
        rejectIfSet(who, ruleContent, "sourceRegex", "资源正则", "ruleContent.sourceRegex");
        rejectIfSet(who, ruleContent, "replaceRegex", "正则替换（会改变正文）", "ruleContent.replaceRegex");
        rejectIfSet(who, ruleContent, "payAction", "付费动作", "ruleContent.payAction");
        String content = need(who, "ruleContent.content",
                rule(who, "ruleContent.content", str(who, ruleContent, "content", "ruleContent.content"), Kind.CONTENT));

        try {
            JSONObject out = new JSONObject();
            out.put("schema", BookSource.SCHEMA_VERSION);
            String name = str(who, src, "bookSourceName", "bookSourceName");
            if (name != null && !name.isEmpty()) out.put("name", name);
            out.put("baseUrl", url);
            out.put("enabled", enabled);

            JSONObject search = new JSONObject();
            search.put("url", searchUrl);
            search.put("list", list);
            search.put("title", title);
            search.put("detailUrl", detailUrl);
            if (author != null) search.put("author", author);
            if (cover != null) search.put("cover", cover);
            out.put("search", search);

            if (tocUrl != null) {
                JSONObject detail = new JSONObject();
                detail.put("tocUrl", tocUrl);
                out.put("detail", detail);
            }

            JSONObject toc = new JSONObject();
            toc.put("list", chapterList);
            toc.put("title", chapterName);
            toc.put("url", chapterUrl);
            out.put("toc", toc);

            JSONObject contentJson = new JSONObject();
            contentJson.put("text", content);
            out.put("content", contentJson);
            return out;
        } catch (JSONException impossible) {
            throw new IllegalStateException("书源无法序列化", impossible);
        }
    }

    /**
     * {@code {{key}}} becomes {@code {query}}, {@code {{page}}} becomes {@code 1} (only the first
     * result page is ever requested). Anything else — other expressions, JSON options such as
     * {@code {"method":"POST"}}, {@code <...>} page lists, scripts — is refused.
     */
    private static String convertSearchUrl(String who, String raw) throws SourceRuleException {
        if (raw == null || raw.isEmpty()) throw problem(who, "searchUrl", "缺少搜索地址", "");
        String lower = raw.toLowerCase(Locale.ROOT);
        if (lower.contains("@js:") || lower.contains("<js>") || lower.startsWith("js:")) {
            throw problem(who, "searchUrl", "含 JavaScript，本应用不会执行脚本", raw);
        }
        if (URL_OPTIONS.matcher(raw).find()) {
            throw problem(who, "searchUrl", "含 JSON 请求选项（POST、body、headers、charset、webView 等），"
                    + "暂不支持；只支持纯 GET 地址", raw);
        }
        if (raw.indexOf('<') >= 0) {
            throw problem(who, "searchUrl", "含 <...> 分页或脚本语法，暂不支持", raw);
        }
        Matcher matcher = TEMPLATE.matcher(raw);
        StringBuffer converted = new StringBuffer();
        while (matcher.find()) {
            String replacement = "key".equals(matcher.group(1)) ? BookSource.QUERY_PLACEHOLDER : "1";
            matcher.appendReplacement(converted, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(converted);
        String result = converted.toString();
        if (result.contains("{{") || result.contains("}}")) {
            throw problem(who, "searchUrl", "含不支持的 {{表达式}}，只支持 {{key}} 和 {{page}}", raw);
        }
        return result;
    }

    /**
     * Converts one Legado rule. Returns null when the rule is absent or blank, the native selector
     * (with {@code @attr} for TEXT / LINK) otherwise.
     */
    private static String rule(String who, String field, String raw, Kind kind) throws SourceRuleException {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.isEmpty()) return null;
        String lower = s.toLowerCase(Locale.ROOT);

        if (lower.contains("@js:") || lower.contains("<js>") || lower.startsWith("js:") || s.contains("{{")) {
            throw problem(who, field, "含 JavaScript（@js: / <js> / {{表达式}}），本应用不会执行脚本", s);
        }
        if (lower.startsWith("@xpath:") || s.startsWith("/") || s.startsWith("(/")) {
            throw problem(who, field, "XPath 规则暂不支持，请改写为 @css:选择器@属性", s);
        }
        if (lower.startsWith("@json:") || s.startsWith("$.") || s.startsWith("$[")) {
            throw problem(who, field, "JSONPath / JSON 接口规则暂不支持（只处理 HTML 页面）", s);
        }
        if (s.contains("##")) {
            throw problem(who, field, "含 ## 正则替换，不会被执行，导入会改变结果", s);
        }
        if (s.contains("&&") || s.contains("||") || s.contains("%%")) {
            throw problem(who, field, "含 && / || / %% 规则组合，暂不支持", s);
        }
        if (!lower.startsWith("@css:")) return defaultRule(who, field, s, kind);

        String body = s.substring("@css:".length()).trim();
        String attr = "";
        int at = body.lastIndexOf('@');
        if (at >= 0) {
            String candidate = body.substring(at + 1).trim();
            if (ATTR.matcher(candidate).matches()) {
                attr = candidate;
                body = body.substring(0, at).trim();
            }
        }
        if (body.isEmpty()) throw problem(who, field, "@css: 后缺少选择器", s);
        if (body.indexOf('@') >= 0 || attr.indexOf('.') >= 0) {
            throw problem(who, field, "含 @ 链式步骤（如 @tag.a、@class.x），暂不支持，"
                    + "请把整条规则写成一个 CSS 选择器", s);
        }
        String attrLower = attr.toLowerCase(Locale.ROOT);
        if (attrLower.equals("textnodes") || attrLower.equals("all") || attrLower.startsWith("abs:")) {
            throw problem(who, field, "@" + attr + " 暂不支持，可用 @text、@html、@ownText 或具体属性名", s);
        }

        switch (kind) {
            case LIST:
                if (!attr.isEmpty()) throw problem(who, field, "列表规则不能带 @属性后缀", s);
                return body;
            case CONTENT:
                // The native engine always normalises the body to plain text, so @html would change meaning.
                if (!attr.isEmpty() && !attrLower.equals("text")) {
                    throw problem(who, field, "正文规则只支持 @text（或不写后缀），@html 等会改变结果", s);
                }
                return body;
            default:
                if (attr.isEmpty()) {
                    throw problem(who, field, "需要显式的 @属性后缀（如 @text、@href），"
                            + "避免含义被猜测", s);
                }
                return body + "@" + attr;
        }
    }

    /**
     * Legado default syntax ({@code class.x@tag.a.0@href}), compiled by {@link LegadoDefaultRule} and
     * stored in its canonical {@code legado:} form so the native engine evaluates it with Legado's
     * per-parent index semantics. Anything outside the bounded grammar is refused here.
     */
    private static String defaultRule(String who, String field, String s, Kind kind) throws SourceRuleException {
        LegadoDefaultRule compiled;
        try {
            compiled = LegadoDefaultRule.parse(s);
        } catch (SourceRuleException unsupported) {
            throw problem(who, field, unsupported.getMessage(), s);
        }
        switch (kind) {
            case LIST:
                if (compiled.hasTerminal()) throw problem(who, field, "列表规则不能以 text 或属性结尾", s);
                return compiled.canonical();
            case CONTENT:
                if (compiled.hasTerminal() && !"text".equals(compiled.terminal())) {
                    throw problem(who, field, "正文规则只支持以 text 结尾（或不写结尾），其他结尾会改变结果", s);
                }
                if (!compiled.hasSteps()) throw problem(who, field, "正文规则需要至少一个 class./id./tag. 步骤", s);
                return compiled.withoutTerminal().canonical();
            default:
                if (!compiled.hasTerminal()) {
                    throw problem(who, field, "需要显式的结尾（如 text、href、src 或属性名），避免含义被猜测", s);
                }
                return compiled.canonical();
        }
    }

    private static String need(String who, String field, String converted) throws SourceRuleException {
        if (converted == null) throw problem(who, field, "缺少必填规则", "");
        return converted;
    }

    private static void rejectIfSet(String who, JSONObject o, String key, String what) throws SourceRuleException {
        rejectIfSet(who, o, key, what, key);
    }

    private static void rejectIfSet(String who, JSONObject o, String key, String what, String field)
            throws SourceRuleException {
        if (o == null || !o.has(key) || o.isNull(key)) return;
        String value = String.valueOf(o.opt(key)).trim();
        if (value.isEmpty() || value.equals("{}") || value.equals("[]") || value.equalsIgnoreCase("false")) return;
        throw problem(who, field, what + "暂不支持，请先移除该字段", value);
    }

    private static String str(String who, JSONObject o, String key, String field) throws SourceRuleException {
        if (o == null || !o.has(key) || o.isNull(key)) return null;
        Object value = o.opt(key);
        if (!(value instanceof String)) throw problem(who, field, "必须是字符串", "");
        return ((String) value).trim();
    }

    private static JSONObject obj(String who, JSONObject o, String key) throws SourceRuleException {
        if (!o.has(key) || o.isNull(key)) return null;
        Object value = o.opt(key);
        if (!(value instanceof JSONObject)) throw problem(who, key, "必须是 JSON 对象", "");
        return (JSONObject) value;
    }

    private static SourceRuleException problem(String who, String field, String reason, String preview) {
        String shown = preview == null ? "" : preview.trim();
        if (shown.length() > PREVIEW_CHARS) shown = shown.substring(0, PREVIEW_CHARS) + "…";
        return new SourceRuleException("Legado 书源「" + who + "」的 " + field + " 无法导入：" + reason
                + (shown.isEmpty() ? "" : "。规则：" + shown));
    }
}
