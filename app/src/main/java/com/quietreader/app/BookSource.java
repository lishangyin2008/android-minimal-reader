package com.quietreader.app;

import java.io.UnsupportedEncodingException;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;
import java.util.regex.Pattern;

import org.json.JSONException;
import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

/**
 * One user-supplied HTML book source: where to search, which CSS selectors describe a search hit,
 * the table of contents and the chapter body.
 *
 * <p>Pure data plus rule evaluation: construction never touches the network, and the instance is
 * immutable. Serialisation round-trips through {@link #toJson()} / {@link #fromJson(JSONObject, String)}
 * so {@link SourceRepository} can store it as user data inside the app.</p>
 *
 * <p>Supported rule syntax is deliberately small: {@code "css selector"} or
 * {@code "css selector@attr"}. {@code @text} means {@code Element.text()}, {@code @html} means
 * {@code Element.html()}, {@code @ownText} means {@code Element.ownText()}, any other suffix is read
 * by {@code Element.attr(...)}; {@code href}/{@code src}-like attributes are resolved against the
 * page URL. A limited Legado JSON adapter accepts explicit {@code @css:} rules; there is no
 * JavaScript or XPath execution — see {@code docs/书源格式.md}.</p>
 */
public final class BookSource {

    /** Version written into exported files; other values are refused on import. */
    public static final int SCHEMA_VERSION = 1;
    public static final int MAX_NAME_CHARS = 80;
    public static final int MAX_SELECTOR_CHARS = 400;
    public static final int MAX_QUERY_CHARS = 120;
    /** The only placeholder a search URL may contain. */
    public static final String QUERY_PLACEHOLDER = "{query}";

    private static final String PROBE = "qrbxqueryprobe";
    private static final Pattern ID_PATTERN = Pattern.compile("[A-Za-z0-9_-]{3,64}");
    private static final Pattern ATTR_PATTERN = Pattern.compile("[A-Za-z_][A-Za-z0-9_:.-]{0,31}");
    private static final Pattern URL_ATTR = Pattern.compile(
            "action|abs:href|abs:src|data-original|data-src|href|src", Pattern.CASE_INSENSITIVE);
    private static final Pattern SCHEME = Pattern.compile("[A-Za-z][A-Za-z0-9+.\\-]*://");

    /** Stable identifier: never derived from a book title, safe to use as a file name fragment. */
    public final String id;
    public final String name;
    /** Normalised origin (and optional path) of the site, always HTTPS, no trailing slash. */
    public final String baseUrl;
    /** Absolute search URL containing {@value #QUERY_PLACEHOLDER}. */
    public final String searchUrlTemplate;
    public final boolean enabled;
    /** auto, UTF-8, GBK or GB18030; applies to query encoding and page decoding. */
    public final String charset;
    /** Optional HTTPS login page on the source host. */
    public final String loginUrl;
    public final SearchRules search;
    public final DetailRules detail;
    public final TocRules toc;
    public final ContentRules content;

    private BookSource(String id, String name, String baseUrl, String searchUrlTemplate, boolean enabled, String charset, String loginUrl,
                       SearchRules search, DetailRules detail, TocRules toc, ContentRules content) {
        this.id = id;
        this.name = name;
        this.baseUrl = baseUrl;
        this.searchUrlTemplate = searchUrlTemplate;
        this.enabled = enabled;
        this.charset = charset;
        this.loginUrl = loginUrl;
        this.search = search;
        this.detail = detail;
        this.toc = toc;
        this.content = content;
    }

    /** Same rules, different enabled flag. */
    public BookSource withEnabled(boolean newEnabled) {
        if (newEnabled == enabled) return this;
        return new BookSource(id, name, baseUrl, searchUrlTemplate, newEnabled, charset, loginUrl, search, detail, toc, content);
    }

    /** Same rules, different stable id / enabled flag. Used when the repository merges duplicates. */
    BookSource withIdentity(String newId, boolean newEnabled) {
        if (newId.equals(id) && newEnabled == enabled) return this;
        return new BookSource(newId, name, baseUrl, searchUrlTemplate, newEnabled, charset, loginUrl, search, detail, toc, content);
    }

    /**
     * Builds the concrete search URL for {@code query}. The keyword is percent-encoded using the configured charset (UTF-8 by default), so a
     * keyword can never inject extra query parameters.
     *
     * @throws SourceRuleException when the keyword is empty or too long
     */
    public String searchUrl(String query) throws SourceRuleException {
        String keyword = query == null ? "" : query.trim();
        if (keyword.isEmpty()) throw new SourceRuleException("搜索关键词不能为空");
        if (keyword.length() > MAX_QUERY_CHARS) {
            throw new SourceRuleException("搜索关键词过长（最多 " + MAX_QUERY_CHARS + " 字）");
        }
        String queryCharset = charset.equals("auto") ? "UTF-8" : charset;
        if (!java.nio.charset.Charset.forName(queryCharset).newEncoder().canEncode(keyword)) {
            throw new SourceRuleException("搜索关键词含 " + queryCharset + " 无法编码的字符");
        }
        String encoded;
        try {
            encoded = URLEncoder.encode(keyword, queryCharset);
        } catch (UnsupportedEncodingException impossible) {
            throw new IllegalStateException("平台缺少 UTF-8 编码器", impossible);
        }
        String url = searchUrlTemplate.replace(QUERY_PLACEHOLDER, encoded);
        requireHttps(url, "搜索地址");
        return url;
    }

    /** Serialises the whole source, including its {@code enabled} state, for export. */
    public JSONObject toJson() {
        try {
            JSONObject json = new JSONObject();
            json.put("schema", SCHEMA_VERSION);
            json.put("id", id);
            json.put("name", name);
            json.put("baseUrl", baseUrl);
            json.put("enabled", enabled);
            json.put("charset", charset);
            if (!loginUrl.isEmpty()) json.put("loginUrl", loginUrl);

            JSONObject searchJson = new JSONObject();
            searchJson.put("url", searchUrlTemplate);
            putRule(searchJson, "list", search.list);
            putRule(searchJson, "title", search.title);
            putRule(searchJson, "author", search.author);
            putRule(searchJson, "detailUrl", search.detailUrl);
            putRule(searchJson, "cover", search.cover);
            json.put("search", searchJson);

            JSONObject detailJson = new JSONObject();
            putRule(detailJson, "tocUrl", detail.tocUrl);
            json.put("detail", detailJson);

            JSONObject tocJson = new JSONObject();
            putRule(tocJson, "list", toc.list);
            putRule(tocJson, "title", toc.title);
            putRule(tocJson, "url", toc.url);
            json.put("toc", tocJson);

            JSONObject contentJson = new JSONObject();
            putRule(contentJson, "text", content.text);
            json.put("content", contentJson);
            return json;
        } catch (JSONException impossible) {
            // All keys and values here are non-null Strings / Booleans / JSONObjects.
            throw new IllegalStateException("书源无法序列化", impossible);
        }
    }

    /**
     * Parses and validates one source definition. Nothing here performs network I/O, so importing a
     * file or a downloaded string can never surprise the user with a request.
     *
     * @param fallbackLabel short hint (for example the file name) used in error messages
     * @throws SourceRuleException with a specific reason when a field is missing, malformed or
     *     unsupported — never a bare "导入失败"
     */
    public static BookSource fromJson(JSONObject json, String fallbackLabel) throws SourceRuleException {
        if (json == null) throw new SourceRuleException(label(fallbackLabel) + "不是有效的 JSON 对象");

        // Legado sources are converted to this format first (or rejected with a field-specific reason).
        if (LegadoSourceMapper.looksLikeLegado(json)) {
            return fromJson(LegadoSourceMapper.toNative(json), fallbackLabel);
        }

        if (json.has("schema") && !json.isNull("schema")) {
            Object schema = json.opt("schema");
            if (!(schema instanceof Number) || ((Number) schema).intValue() != SCHEMA_VERSION) {
                throw new SourceRuleException(label(fallbackLabel) + "的 schema 版本不受支持（当前仅支持 "
                        + SCHEMA_VERSION + "）");
            }
        }

        String name = string(json, "name");
        String baseRaw = string(json, "baseUrl");
        if (baseRaw == null || baseRaw.isEmpty()) {
            throw new SourceRuleException(label(fallbackLabel) + "缺少基础地址 baseUrl");
        }
        String baseUrl = normalizeBase(baseRaw);
        if (name == null || name.isEmpty()) name = hostOf(baseUrl);
        if (name.length() > MAX_NAME_CHARS) name = name.substring(0, MAX_NAME_CHARS);

        boolean enabled = true;
        if (json.has("enabled") && !json.isNull("enabled")) {
            Object flag = json.opt("enabled");
            if (!(flag instanceof Boolean)) throw new SourceRuleException("字段 enabled 必须是 true 或 false");
            enabled = (Boolean) flag;
        }

        String charset = string(json, "charset");
        charset = charset == null || charset.trim().isEmpty() ? "auto" : charset.trim();
        if (charset.equalsIgnoreCase("auto")) charset = "auto";
        else if (charset.equalsIgnoreCase("UTF-8")) charset = "UTF-8";
        else if (charset.equalsIgnoreCase("GBK")) charset = "GBK";
        else if (charset.equalsIgnoreCase("GB18030")) charset = "GB18030";
        else throw new SourceRuleException("charset 仅支持 auto、UTF-8、GBK、GB18030");
        String loginUrl = string(json, "loginUrl");
        loginUrl = loginUrl == null ? "" : loginUrl.trim();
        if (!loginUrl.isEmpty()) {
            loginUrl = resolveUrl(baseUrl + "/", loginUrl);
            requireHttps(loginUrl, "登录地址");
            try {
                URL login = new URL(loginUrl);
                URL base = new URL(baseUrl);
                if (!login.getHost().equalsIgnoreCase(base.getHost())
                        || (login.getPort() < 0 ? 443 : login.getPort()) != (base.getPort() < 0 ? 443 : base.getPort())
                        || login.getUserInfo() != null) {
                    throw new SourceRuleException("loginUrl 必须与 baseUrl 同源且不能包含账号密码");
                }
            } catch (MalformedURLException bad) {
                throw new SourceRuleException("loginUrl 不是合法的网址");
            }
        }

        JSONObject searchJson = object(json, "search");
        if (searchJson == null) throw new SourceRuleException("缺少 search 搜索规则对象");
        rejectPost(searchJson);
        String template = buildSearchTemplate(baseUrl, firstNonNull(
                string(searchJson, "url"), string(searchJson, "searchUrl"), string(json, "searchUrl")));

        SearchRules search = new SearchRules(
                Rule.of(required(string(searchJson, "list"), "搜索列表选择器 search.list"),
                        "搜索列表选择器 search.list"),
                Rule.of(firstNonNull(string(searchJson, "title"), ""), "搜索标题选择器 search.title"),
                Rule.of(string(searchJson, "author"), "搜索作者选择器 search.author"),
                linkRule(string(searchJson, "detailUrl"), "搜索详情链接选择器 search.detailUrl"),
                Rule.of(string(searchJson, "cover"), "搜索封面选择器 search.cover"));

        JSONObject detailJson = object(json, "detail");
        DetailRules detail = new DetailRules(detailJson == null
                ? Rule.none()
                : optionalLinkRule(string(detailJson, "tocUrl"), "详情页目录链接选择器 detail.tocUrl"));

        JSONObject tocJson = object(json, "toc");
        if (tocJson == null && detailJson != null) tocJson = object(detailJson, "toc");
        if (tocJson == null) throw new SourceRuleException("缺少 toc 目录规则对象");
        TocRules toc = new TocRules(
                Rule.of(required(string(tocJson, "list"), "目录列表选择器 toc.list"), "目录列表选择器 toc.list"),
                Rule.of(firstNonNull(string(tocJson, "title"), ""), "目录标题选择器 toc.title"),
                linkRule(string(tocJson, "url"), "目录链接选择器 toc.url"));

        JSONObject contentJson = object(json, "content");
        if (contentJson == null) throw new SourceRuleException("缺少 content 正文规则对象");
        String nextPage = string(contentJson, "nextPage");
        if (nextPage != null && !nextPage.isEmpty()) {
            throw new SourceRuleException("暂不支持正文分页规则 content.nextPage，请只保留单页正文规则");
        }
        Rule contentRule = Rule.of(required(firstNonNull(string(contentJson, "text"),
                string(contentJson, "selector")), "正文选择器 content.text"), "正文选择器 content.text");
        if (contentRule.chain != null && !(contentRule.chain.terminal() == null
                || contentRule.chain.terminal().equals("text"))) {
            throw new SourceRuleException("正文选择器 content.text 的 Legado 规则只能以 text 结尾或不写结尾");
        }
        if (!contentRule.attr.isEmpty()) {
            throw new SourceRuleException("正文选择器 content.text 不支持 @属性 后缀，只填写 CSS 选择器");
        }
        ContentRules content = new ContentRules(contentRule);
        requireElements(search.list, "搜索列表选择器 search.list");
        requireElements(toc.list, "目录列表选择器 toc.list");
        requireValue(search.title, "搜索标题选择器 search.title");
        requireValue(search.author, "搜索作者选择器 search.author");
        requireValue(search.detailUrl, "搜索详情链接选择器 search.detailUrl");
        requireValue(search.cover, "搜索封面选择器 search.cover");
        requireValue(detail.tocUrl, "详情页目录链接选择器 detail.tocUrl");
        requireValue(toc.title, "目录标题选择器 toc.title");
        requireValue(toc.url, "目录链接选择器 toc.url");

        String rawId = string(json, "id");
        String id;
        if (rawId != null && !rawId.isEmpty()) {
            if (!ID_PATTERN.matcher(rawId).matches()) {
                throw new SourceRuleException("书源 id 只能包含字母、数字、下划线和短横线，长度 3–64");
            }
            id = rawId;
        } else {
            id = derivedId(baseUrl);
        }
        return new BookSource(id, name, baseUrl, template, enabled, charset, loginUrl, search, detail, toc, content);
    }

    /** SHA-256 hex of the UTF-8 bytes of {@code text}; used for ids and cache file names. */
    static String sha256Hex(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest((text == null ? "" : text).getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte value : digest) {
                hex.append(Character.forDigit((value >> 4) & 0xf, 16));
                hex.append(Character.forDigit(value & 0xf, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException impossible) {
            return Integer.toHexString(String.valueOf(text).hashCode());
        }
    }

    /** {@code https} origin without a trailing slash; {@code http://} is refused, not upgraded. */
    static String normalizeBase(String raw) throws SourceRuleException {
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty()) throw new SourceRuleException("基础地址 baseUrl 不能为空");
        if (value.startsWith("//")) value = "https:" + value;
        if (!SCHEME.matcher(value).lookingAt()) value = "https://" + value;
        if (value.regionMatches(true, 0, "http://", 0, "http://".length())) {
            throw new SourceRuleException("仅支持 HTTPS 站点，baseUrl 不能使用 http://");
        }
        URL url;
        try {
            url = new URL(value);
        } catch (MalformedURLException bad) {
            throw new SourceRuleException("baseUrl 不是合法的网址");
        }
        if (!"https".equalsIgnoreCase(url.getProtocol())) {
            throw new SourceRuleException("baseUrl 必须以 https:// 开头");
        }
        String host = url.getHost();
        if (host == null || host.isEmpty()) throw new SourceRuleException("baseUrl 缺少主机名");
        String path = url.getPath() == null ? "" : url.getPath();
        while (path.endsWith("/")) path = path.substring(0, path.length() - 1);
        int port = url.getPort();
        String portPart = port > 0 && port != 443 ? ":" + port : "";
        return "https://" + host.toLowerCase(Locale.ROOT) + portPart + path;
    }

    /** Resolves {@code raw} against {@code baseUrl}; keeps absolute URLs as written. */
    static String absolutize(String baseUrl, String raw) throws SourceRuleException {
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty()) throw new SourceRuleException("链接不能为空");
        if (value.startsWith("//")) value = "https:" + value;
        if (SCHEME.matcher(value).lookingAt()) return value;
        String base = baseUrl.endsWith("/") ? baseUrl : baseUrl + "/";
        try {
            return new URL(new URL(base), value).toString();
        } catch (MalformedURLException bad) {
            throw new SourceRuleException("无法与 baseUrl 拼接出合法地址");
        }
    }

    static void requireHttps(String url, String label) throws SourceRuleException {
        URL parsed;
        try {
            parsed = new URL(url == null ? "" : url);
        } catch (MalformedURLException bad) {
            throw new SourceRuleException(label + "不是合法网址");
        }
        if (!"https".equalsIgnoreCase(parsed.getProtocol())) {
            throw new SourceRuleException(label + "必须使用 https://（当前为 " + parsed.getProtocol() + "://）");
        }
        String host = parsed.getHost();
        if (host == null || host.isEmpty()) throw new SourceRuleException(label + "缺少主机名");
    }

    /** Resolves a possibly relative link found in a page against that page's URL. */
    static String resolveUrl(String pageUrl, String value) {
        if (value == null) return "";
        String link = value.trim();
        if (link.isEmpty()) return "";
        if (link.startsWith("//")) return "https:" + link;
        if (SCHEME.matcher(link).lookingAt()) return link;
        if (pageUrl == null || pageUrl.isEmpty()) return link;
        try {
            URL base = new URL(pageUrl);
            // URL's query-only resolution drops the final path segment. Preserve the page path;
            // fragment-only references also retain its existing query, but replace the fragment.
            if (link.startsWith("?")) {
                return new URL(base.getProtocol(), base.getAuthority(), base.getPath() + link).toString();
            }
            if (link.startsWith("#")) {
                return new URL(base.getProtocol(), base.getAuthority(), base.getFile() + link).toString();
            }
            return new URL(base, link).toString();
        } catch (MalformedURLException bad) {
            return link;
        }
    }

    /** Trims, drops zero-width characters and collapses whitespace runs into single spaces. */
    static String cleanText(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String text = raw.replace('\u00A0', ' ').replace("\u200B", "").replace("\uFEFF", "");
        StringBuilder out = new StringBuilder(text.length());
        boolean pendingSpace = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\n' || c == '\r' || c == '\t' || c == ' ') {
                if (out.length() > 0) pendingSpace = true;
                continue;
            }
            if (pendingSpace) {
                out.append(' ');
                pendingSpace = false;
            }
            out.append(c);
        }
        return out.toString().trim();
    }

    private static String buildSearchTemplate(String baseUrl, String rawTemplate) throws SourceRuleException {
        String value = rawTemplate == null ? "" : rawTemplate.trim();
        if (value.isEmpty()) throw new SourceRuleException("缺少搜索地址 search.url");
        if (!value.contains(QUERY_PLACEHOLDER)) {
            throw new SourceRuleException("搜索地址必须包含 " + QUERY_PLACEHOLDER + " 占位符");
        }
        String probe = value.replace(QUERY_PLACEHOLDER, PROBE);
        if (probe.indexOf('{') >= 0 || probe.indexOf('}') >= 0) {
            throw new SourceRuleException("搜索地址包含不支持的占位符，目前仅支持 " + QUERY_PLACEHOLDER);
        }
        String absolute = absolutize(baseUrl, probe);
        requireHttps(absolute, "搜索地址");
        if (!absolute.contains(PROBE)) {
            throw new SourceRuleException("搜索地址在拼接后丢失了 " + QUERY_PLACEHOLDER + " 占位符");
        }
        return absolute.replace(PROBE, QUERY_PLACEHOLDER);
    }

    private static void rejectPost(JSONObject searchJson) throws SourceRuleException {
        if (!searchJson.has("method") || searchJson.isNull("method")) return;
        Object method = searchJson.opt("method");
        if (method instanceof String && "post".equalsIgnoreCase(((String) method).trim())) {
            throw new SourceRuleException("暂不支持 POST 搜索请求，目前只支持 GET");
        }
    }

    /** A list rule written in Legado default syntax must select elements, not end in text / attribute. */
    private static void requireElements(Rule rule, String fieldLabel) throws SourceRuleException {
        if (rule.chain != null && rule.chain.hasTerminal()) {
            throw new SourceRuleException(fieldLabel + "是列表规则，不能以 text 或属性结尾：" + rule.raw());
        }
    }

    /** A value rule written in Legado default syntax must end in an explicit text / attribute. */
    private static void requireValue(Rule rule, String fieldLabel) throws SourceRuleException {
        if (rule.chain != null && !rule.chain.hasTerminal()) {
            throw new SourceRuleException(fieldLabel + "需要以 text、href、src 或属性名结尾：" + rule.raw());
        }
    }

    /** A link rule: absent or empty means "the href of the matched element itself". */
    private static Rule linkRule(String raw, String fieldLabel) throws SourceRuleException {
        if (raw == null || raw.isEmpty()) return Rule.of("@href", fieldLabel);
        return Rule.of(raw, fieldLabel);
    }

    /** A link rule that may be switched off entirely: absent means "not configured". */
    private static Rule optionalLinkRule(String raw, String fieldLabel) throws SourceRuleException {
        if (raw == null) return Rule.none();
        return linkRule(raw, fieldLabel);
    }

    private static String derivedId(String baseUrl) {
        return "src_" + sha256Hex(baseUrl.toLowerCase(Locale.ROOT)).substring(0, 16);
    }

    private static String hostOf(String baseUrl) {
        try {
            String host = new URL(baseUrl).getHost();
            return host == null || host.isEmpty() ? "未命名书源" : host;
        } catch (MalformedURLException bad) {
            return "未命名书源";
        }
    }

    private static String label(String fallbackLabel) {
        return fallbackLabel == null || fallbackLabel.trim().isEmpty() ? "书源" : fallbackLabel.trim();
    }

    private static String required(String value, String fieldLabel) throws SourceRuleException {
        if (value == null || value.trim().isEmpty()) throw new SourceRuleException("缺少必填字段 " + fieldLabel);
        return value.trim();
    }

    private static String firstNonNull(String a, String b) {
        return a != null ? a : b;
    }

    private static String firstNonNull(String a, String b, String c) {
        return a != null ? a : (b != null ? b : c);
    }

    /** Reads an optional string field; returns null when absent, throws on a wrong type. */
    private static String string(JSONObject json, String key) throws SourceRuleException {
        if (json == null || !json.has(key) || json.isNull(key)) return null;
        Object value = json.opt(key);
        if (!(value instanceof String)) throw new SourceRuleException("字段 " + key + " 必须是字符串");
        return ((String) value).trim();
    }

    private static JSONObject object(JSONObject json, String key) throws SourceRuleException {
        if (json == null || !json.has(key) || json.isNull(key)) return null;
        Object value = json.opt(key);
        if (!(value instanceof JSONObject)) throw new SourceRuleException("字段 " + key + " 必须是 JSON 对象");
        return (JSONObject) value;
    }

    private static void putRule(JSONObject target, String key, Rule rule) throws JSONException {
        if (rule == null || !rule.isConfigured()) return;
        target.put(key, rule.raw());
    }

    /** Search-hit rules: one row per hit, then title / author / detail link / cover inside it. */
    public static final class SearchRules {
        public final Rule list;
        public final Rule title;
        public final Rule author;
        public final Rule detailUrl;
        public final Rule cover;

        SearchRules(Rule list, Rule title, Rule author, Rule detailUrl, Rule cover) {
            this.list = list;
            this.title = title;
            this.author = author;
            this.detailUrl = detailUrl;
            this.cover = cover;
        }
    }

    /** Detail-page rules; only the optional "jump to the table of contents" link. */
    public static final class DetailRules {
        public final Rule tocUrl;

        DetailRules(Rule tocUrl) {
            this.tocUrl = tocUrl;
        }
    }

    /** Table-of-contents rules: one row per chapter, then its title and URL. */
    public static final class TocRules {
        public final Rule list;
        public final Rule title;
        public final Rule url;

        TocRules(Rule list, Rule title, Rule url) {
            this.list = list;
            this.title = title;
            this.url = url;
        }
    }

    /** Chapter-body rules. */
    public static final class ContentRules {
        public final Rule text;

        ContentRules(Rule text) {
            this.text = text;
        }
    }

    /**
     * A single {@code selector@attr} rule. Immutable; missing rules ({@link #none()}) yield an empty
     * string instead of throwing, so optional fields stay optional.
     */
    public static final class Rule {
        private static final Rule NONE = new Rule(null, "", null);

        /** CSS selector; "" means "the element itself", null when the rule is not configured. */
        public final String selector;
        /** Normalised attribute name; "" means text. */
        public final String attr;
        /**
         * Compiled Legado default rule ({@code legado:class.x@tag.a.0@href}), or null for a native
         * CSS rule. For such a rule {@link #selector} holds the canonical text and {@link #attr} the
         * terminal ("" for text or for an element-only rule).
         */
        final LegadoDefaultRule chain;

        private Rule(String selector, String attr, LegadoDefaultRule chain) {
            this.selector = selector;
            this.attr = attr == null ? "" : attr;
            this.chain = chain;
        }

        /** True for a Legado default rule that ends in a value (text / attribute). */
        boolean isChainValue() {
            return chain != null && chain.hasTerminal();
        }

        /** True for a Legado default rule that selects elements only. */
        boolean isChainElements() {
            return chain != null && !chain.hasTerminal();
        }

        /** Elements matched inside {@code context}: CSS select for native rules, the chain for Legado ones. */
        public Elements select(Element context) {
            if (context == null || selector == null) return new Elements();
            if (chain != null) return chain.elements(context);
            return context.select(selector);
        }

        public static Rule none() {
            return NONE;
        }

        /**
         * Parses {@code "css"}, {@code "css@attr"} or {@code "@attr"} (attribute of the element
         * itself). A missing rule is returned as {@link #none()}; an empty string means "the matched
         * element itself", which is how a table-of-contents link list is usually described.
         */
        public static Rule of(String raw, String fieldLabel) throws SourceRuleException {
            if (raw == null) return NONE;
            String text = raw.trim();
            if (LegadoDefaultRule.isPersisted(text)) {
                if (text.length() > MAX_SELECTOR_CHARS) {
                    throw new SourceRuleException(fieldLabel + "过长（最多 " + MAX_SELECTOR_CHARS + " 字符）");
                }
                LegadoDefaultRule compiled;
                try {
                    compiled = LegadoDefaultRule.parse(text);
                } catch (SourceRuleException invalid) {
                    throw new SourceRuleException(fieldLabel + "：" + invalid.getMessage());
                }
                String terminal = compiled.terminal();
                return new Rule(compiled.canonical(), terminal == null || terminal.equals("text") ? "" : terminal,
                        compiled);
            }
            String selector = text;
            String attr = "";
            if (!text.isEmpty()) {
                int at = text.lastIndexOf('@');
                if (at >= 0) {
                    String candidate = text.substring(at + 1).trim();
                    if (ATTR_PATTERN.matcher(candidate).matches()) {
                        selector = text.substring(0, at).trim();
                        attr = candidate;
                    }
                }
            }
            if (selector.length() > MAX_SELECTOR_CHARS) {
                throw new SourceRuleException(fieldLabel + "过长（最多 " + MAX_SELECTOR_CHARS + " 字符）");
            }
            if (!selector.isEmpty()) validateSelector(selector, fieldLabel);
            if (attr.equalsIgnoreCase("text")) attr = "";
            return new Rule(selector, attr, null);
        }

        public boolean isConfigured() {
            return selector != null;
        }

        /** Raw rule text as the user wrote it, or null when the rule is not configured. */
        public String raw() {
            if (selector == null) return null;
            if (chain != null) return selector;
            return attr.isEmpty() ? selector : selector + "@" + attr;
        }

        /** First matching element inside {@code context}, or null when nothing matches. */
        public Element first(Element context) {
            if (context == null || selector == null) return null;
            if (chain != null) {
                Elements found = chain.elements(context);
                return found.isEmpty() ? null : found.get(0);
            }
            if (selector.isEmpty()) return context;
            return context.selectFirst(selector);
        }

        /**
         * Extracts the configured value from the first match inside {@code context}.
         * Returns "" — never null — when the rule is unconfigured or nothing matches.
         */
        public String apply(Element context, String pageUrl) {
            if (chain != null) return applyChain(context, pageUrl);
            Element target = first(context);
            if (target == null) return "";
            String mode = attr;
            String value;
            if (mode.isEmpty()) value = target.text();
            else if (mode.equalsIgnoreCase("ownText")) value = target.ownText();
            else if (mode.equalsIgnoreCase("html")) return target.html().trim();
            else if (mode.equalsIgnoreCase("outerHtml")) return target.outerHtml().trim();
            else if (mode.equalsIgnoreCase("abs:href")) value = target.absUrl("href");
            else if (mode.equalsIgnoreCase("abs:src")) value = target.absUrl("src");
            else value = target.attr(mode);
            String cleaned = cleanText(value);
            if (!cleaned.isEmpty() && URL_ATTR.matcher(mode).matches()) {
                cleaned = resolveUrl(pageUrl, cleaned);
            }
            return cleaned;
        }

        /** First non-empty value of the chain; same cleaning and URL resolution as native rules. */
        private String applyChain(Element context, String pageUrl) {
            if (context == null) return "";
            String terminal = chain.terminal();
            for (String value : chain.values(context)) {
                String cleaned = cleanText(value);
                if (cleaned.isEmpty()) continue;
                if (terminal != null && URL_ATTR.matcher(terminal).matches()) {
                    cleaned = resolveUrl(pageUrl, cleaned);
                }
                return cleaned;
            }
            return "";
        }

        private static void validateSelector(String selector, String fieldLabel) throws SourceRuleException {
            try {
                Jsoup.parse("").select(selector);
            } catch (RuntimeException invalid) {
                throw new SourceRuleException(fieldLabel + "不是有效的 CSS 选择器：" + selector);
            }
        }
    }
}
